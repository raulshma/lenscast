package com.raulshma.lenscast.capture.ml

import android.util.Log
import com.raulshma.lenscast.update.UpdateHttp
import com.raulshma.lenscast.update.UpdateIntegrity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The on-demand home of a downloaded ML model: the tflite is *not* bundled in
 * the APK — this store downloads it once, on request, into app-private storage
 * and hands the resolved file to its engine. One owner of the model file's
 * whole lifecycle: resolve, download, integrity-verify, and the published
 * [state]. The two models ([DetectionModelSpec] for the object detector,
 * [AudioModelSpec] for the YAMNet sound classifier) run this exact lifecycle;
 * the composition root holds one store instance per model so each keeps its
 * own independent [state] — the only per-model variation is the [Spec].
 *
 * Integrity is fail-closed: the download lands in a `.part` file, is hashed
 * streaming (SHA-256 through the update stack's [UpdateIntegrity]) and must
 * match both the pinned digest and the exact byte length in the [Spec] before
 * an atomic same-directory rename installs it. The digest is pinned at build
 * time because the model — unlike a release APK — has no upstream manifest to
 * read it from; the URL is versionless and the bytes are stable, so any
 * mismatch means a corrupted or substituted response and the partial file is
 * discarded. The same gate re-runs at [resolveModelFile] time: an installed
 * file that no longer matches is quarantined and the state demoted, so a model
 * corrupted at rest re-downloads instead of wedging on Ready with an engine
 * that cannot load it.
 *
 * [requestDownload] is the one entry point and it is idempotent: a Ready or
 * in-flight model is never re-downloaded, a Failed one always may be. The
 * state machine is deliberately simple — [State.Failed] keeps the reason for
 * the settings surface and resets on the next request.
 */
class DownloadedModelStore(
    /** App-private directory holding the model file (created on demand). */
    private val modelsDir: File,
    /** The model's identity: file name, source URL, pinned integrity, log tag. */
    private val spec: Spec,
    private val connectionFactory: (String) -> HttpURLConnection = {
        UpdateHttp.openConnection(it, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS)
    },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {

    /**
     * One downloadable model's pinned identity. [displaySizeMb] defaults to
     * the [expectedBytes] length rendered in MiB so a spec built for tests
     * (tiny fake expectations) needs no display copy; the production specs
     * pin the exact user-facing strings.
     */
    data class Spec(
        val fileName: String,
        val url: String,
        val expectedSha256Hex: String,
        val expectedBytes: Long,
        val logTag: String,
        val displaySizeMb: String = String.format(
            Locale.US,
            "%.1f MB",
            expectedBytes.toDouble() / (1024.0 * 1024.0),
        ),
    )

    /** The model file's lifecycle, published for the settings surface. */
    sealed interface State {
        /** No usable model on disk; nothing in flight. */
        data object NotDownloaded : State

        /** A download is running; [progress] is 0..1 (negative when unknown). */
        data class Downloading(val progress: Float) : State

        /** The verified model is installed at [file]. */
        data class Ready(val file: File) : State

        /** The last attempt failed; the reason is display-ready. */
        data class Failed(val reason: String) : State
    }

    private val _state = MutableStateFlow<State>(State.NotDownloaded)
    val state: StateFlow<State> = _state.asStateFlow()

    /** Guards one download at a time; [requestDownload] is a no-op while set. */
    private val downloadInFlight = AtomicBoolean(false)

    /**
     * Serializes the resolve-time gate's hash-then-quarantine with the
     * installer's delete-and-rename, so a verdict can never land on a file
     * swapped in mid-hash. Held across the resolve's digest read — short
     * enough (one streaming SHA-256) to be no burden on a background
     * download's final step.
     */
    private val gateLock = Any()

    init {
        // A model installed by a previous run starts the lifecycle at Ready;
        // a corrupt-at-rest one is quarantined by the resolve below, which
        // leaves the NotDownloaded default standing. Off the calling thread:
        // the resolve's integrity re-check hashes the full model.
        scope.launch {
            resolveModelFile()?.let { ready -> _state.value = State.Ready(ready) }
        }
    }

    /**
     * The installed model file for the engine, or null while it is missing or
     * corrupt. Reads the disk, not [state] — the file outlives the process and
     * the engine must find a model downloaded by a previous run even if no
     * collector ever observed the Ready state. The size-then-digest re-check
     * is what keeps a corrupt install (disk damage, an interrupted legacy
     * write) from wedging the lifecycle: any mismatch is quarantined and the
     * state demoted off Ready, so the next [requestDownload] re-fetches
     * instead of early-returning forever. Called only on init attempts and
     * download starts, never per frame / per window — the digest read is fine
     * at that rate.
     */
    fun resolveModelFile(): File? {
        val file = installedFile()
        if (!file.isFile) return null
        // The hash and the verdict's delete/demote are one gate-locked step:
        // a download completing in mid-hash must not leave the verdict staring
        // at (and deleting) the replacement instead of the file it hashed.
        synchronized(gateLock) {
            if (file.length() != spec.expectedBytes) {
                quarantineLocked(file, "wrong size (${file.length()} bytes)")
                return null
            }
            val verdict = UpdateIntegrity.verdictFor(
                UpdateIntegrity.sha256Hex(file.inputStream()),
                expectedDigest(),
            )
            if (verdict == UpdateIntegrity.Verdict.Verified) return file
            quarantineLocked(file, "failed the integrity re-check")
            return null
        }
    }

    /**
     * Applies a resolve-time verdict: deletes the file that failed the gate
     * and demotes the state off Ready. Must run under [gateLock] (so the
     * installer's replace cannot interleave) and skipped while a download is
     * in flight — the in-flight download's own [verifyAndInstall] gate is
     * authoritative for the file it puts in place.
     */
    private fun quarantineLocked(file: File, why: String) {
        if (downloadInFlight.get()) return
        Log.w(spec.logTag, "Installed model $why; quarantining")
        file.delete()
        if (_state.value is State.Ready) {
            _state.value = State.Failed(QUARANTINE_REASON)
        }
    }

    /**
     * Requests the model download; idempotent. Ready models and in-flight
     * downloads are never restarted; a Failed state always retries. Fire and
     * forget — progress lands on [state], failures on [State.Failed], never a
     * thrown exception to the caller.
     */
    fun requestDownload() {
        if (_state.value is State.Ready || _state.value is State.Downloading) return
        if (!downloadInFlight.compareAndSet(false, true)) return
        scope.launch {
            try {
                downloadNow()
            } catch (e: Exception) {
                Log.w(spec.logTag, "Model download failed: ${e.message}")
                _state.value = State.Failed(e.message ?: "download failed")
            } finally {
                downloadInFlight.set(false)
            }
        }
    }

    /** The download body, run on the store scope with the single-flight claim held. */
    private fun downloadNow() {
        // Re-checked under the claim: a download that landed while this
        // request was being made must not re-download over a Ready model.
        resolveModelFile()?.let { ready ->
            _state.value = State.Ready(ready)
            return
        }
        modelsDir.mkdirs()
        val partFile = File(modelsDir, "${spec.fileName}.part")
        partFile.delete()
        _state.value = State.Downloading(PROGRESS_UNKNOWN)

        val connection = connectionFactory(spec.url)
        try {
            connection.inputStream.buffered().use { input ->
                partFile.outputStream().buffered().use { output ->
                    val contentLength = connection.contentLength.toLong()
                    val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                    var totalRead = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        totalRead += read
                        if (contentLength > 0) {
                            _state.value = State.Downloading(
                                (totalRead.toFloat() / contentLength.toFloat()).coerceIn(0f, 1f),
                            )
                        }
                    }
                }
            }
            when (val installed = verifyAndInstall(partFile)) {
                is State.Ready -> {
                    Log.i(spec.logTag, "Model installed (${installed.file.length()} bytes)")
                    _state.value = installed
                }
                is State.Failed -> _state.value = installed
                else -> _state.value = State.Failed("unexpected install state")
            }
        } catch (e: Exception) {
            // An exception mid-stream leaves a partial file behind; the gate
            // below never ran, so discard it here — "anything else discards
            // the partial file".
            partFile.delete()
            throw e
        } finally {
            connection.disconnect()
        }
    }

    /**
     * The integrity gate between the bytes arriving and the model existing:
     * exact size, then streaming SHA-256 against the pinned digest, then the
     * atomic same-directory rename. Any failure deletes the `.part` file and
     * comes back as [State.Failed] — a partial model is never installed.
     * Internal + the spec's injected expectations so the ladder is JVM-testable.
     */
    internal fun verifyAndInstall(partFile: File): State {
        if (!partFile.isFile || partFile.length() != spec.expectedBytes) {
            partFile.delete()
            return State.Failed("downloaded size ${partFile.length()} bytes, expected ${spec.expectedBytes}")
        }
        val verdict = UpdateIntegrity.verdictFor(
            UpdateIntegrity.sha256Hex(partFile.inputStream()),
            expectedDigest(),
        )
        if (verdict != UpdateIntegrity.Verdict.Verified) {
            partFile.delete()
            return State.Failed("SHA-256 mismatch; download discarded")
        }
        // Replace, don't overwrite: renameTo onto an existing file fails on
        // some filesystems, and a still-installed (corrupt) model must not
        // wedge the install. Under the gate lock so a resolver can neither
        // hash the file during this swap nor quarantine the fresh result.
        synchronized(gateLock) {
            val installed = installedFile()
            if (installed.exists() && !installed.delete()) {
                partFile.delete()
                return State.Failed("could not replace the installed model")
            }
            if (!partFile.renameTo(installed)) {
                partFile.delete()
                return State.Failed("could not move model into place")
            }
            return State.Ready(installed)
        }
    }

    private fun installedFile(): File = File(modelsDir, spec.fileName)

    /** The pinned expectation, composed in the update stack's `[scheme]+hex` digest format. */
    private fun expectedDigest(): String = UpdateIntegrity.DIGEST_SCHEME + spec.expectedSha256Hex

    /** The response-only wire fields the settings DTO carries for [State]. */
    data class ModelWireFields(
        /** One of the `STATE_*` wire names. */
        val state: String,
        /** Download progress 0..1; [PROGRESS_NONE] when none is running. */
        val progress: Double,
        /** The failure reason when [state] is `failed`, else blank. */
        val error: String,
    )

    companion object {
        // The wire names the settings DTO serializes for [State] — the
        // dashboard's model-status row reads exactly these.
        const val STATE_NOT_DOWNLOADED = "not_downloaded"
        const val STATE_DOWNLOADING = "downloading"
        const val STATE_READY = "ready"
        const val STATE_FAILED = "failed"

        /**
         * The settings DTO's response-only wire fields for [state]: the
         * [ModelWireFields.state] name, download progress 0..1 with
         * [PROGRESS_NONE] for none, and the failure reason. One mapping so
         * the DTO, the fixture, and the web client cannot drift apart; both
         * models share it (their lifecycles are the same [State] machine).
         */
        fun wireFields(state: State): ModelWireFields = when (state) {
            State.NotDownloaded -> ModelWireFields(STATE_NOT_DOWNLOADED, PROGRESS_NONE, "")
            is State.Downloading -> ModelWireFields(STATE_DOWNLOADING, state.progress.toDouble(), "")
            is State.Ready -> ModelWireFields(STATE_READY, PROGRESS_NONE, "")
            is State.Failed -> ModelWireFields(STATE_FAILED, PROGRESS_NONE, state.reason)
        }

        /** The wire value for "no download running" — the DTO's and handler's one home. */
        const val PROGRESS_NONE = -1.0

        /** Progress emitted while the server sent no content length — [PROGRESS_NONE] as a [State] Float. */
        const val PROGRESS_UNKNOWN = PROGRESS_NONE.toFloat()

        /** [State.Failed] reason after a corrupt install was quarantined by [resolveModelFile]. */
        internal const val QUARANTINE_REASON = "installed model failed verification; download again"

        /** The app-private directory name under filesDir the models install into. */
        const val DEFAULT_DIR_NAME = "models"

        private const val CONNECT_TIMEOUT_MS = 30_000
        private const val READ_TIMEOUT_MS = 60_000
        private const val DOWNLOAD_BUFFER_BYTES = 8 * 1024
    }
}

/**
 * The ML object-detection model's pinned identity (the bundled-era
 * `assets/models/README.md` facts, kept here now that the asset is gone):
 * - File: `lite-model_efficientdet_lite0_detection_metadata_1.tflite`
 *   (~4.4 MB), EfficientDet-Lite0 **int8** with COCO-2017 metadata for the
 *   LiteRT task-vision `ObjectDetector`; 320x320 RGB input; Apache-2.0.
 * - Source: https://storage.googleapis.com/download.tensorflow.org/models/tflite/task_library/object_detection/android/lite-model_efficientdet_lite0_detection_metadata_1.tflite
 *   (TensorFlow Hub "lite-model" collection, published by the TensorFlow team).
 *
 * The SHA-256 is the digest of the exact bytes at the source URL — the
 * bundled APK asset's digest, pinned here when the model stopped shipping in
 * the APK; the byte count is the exact size at the URL, and a size mismatch
 * fails before hashing.
 */
val DetectionModelSpec: DownloadedModelStore.Spec = DownloadedModelStore.Spec(
    fileName = "lite-model_efficientdet_lite0_detection_metadata_1.tflite",
    url = "https://storage.googleapis.com/download.tensorflow.org/models/tflite/task_library/object_detection/android/lite-model_efficientdet_lite0_detection_metadata_1.tflite",
    expectedSha256Hex = "2e04c53bfeac0ac2a30c057c7e2a777594ce39baaac35a92f74fb1e8c4fc4e0b",
    expectedBytes = 4_563_519L,
    logTag = "DetectionModelStore",
    displaySizeMb = "4.4 MB",
)

/**
 * The YAMNet sound-classification model's pinned identity:
 * - File: `lite-model_yamnet_classification_tflite_1.tflite` (~3.9 MB), the
 *   TF Hub `lite-model/yamnet/classification/tflite/1` int8-float YAMNet
 *   classifier (MobileNetV1 embedding, 521 AudioSet classes, 16 kHz mono
 *   waveform input, 0.96 s windows); Apache-2.0. The class names are *not* in
 *   the tflite — [YamnetLabels] is the single index→name mapping.
 * - Source: https://storage.googleapis.com/download.tensorflow.org/models/tflite/task_library/audio_classification/android/lite-model_yamnet_classification_tflite_1.tflite
 *   (the TensorFlow team's task-library mirror of the TF Hub artifact — the
 *   same download host the object-detection model pins).
 *
 * The SHA-256 is the digest of the exact bytes at the source URL — the TF Hub
 * `lite-model/yamnet/classification/tflite/1` artifact, pinned so a corrupted
 * or substituted response can never install; the byte count is the exact size
 * at the URL, and a size mismatch fails before hashing. The two models share
 * the `models` directory by design; the file names never collide.
 */
val AudioModelSpec: DownloadedModelStore.Spec = DownloadedModelStore.Spec(
    fileName = "lite-model_yamnet_classification_tflite_1.tflite",
    url = "https://storage.googleapis.com/download.tensorflow.org/models/tflite/task_library/audio_classification/android/lite-model_yamnet_classification_tflite_1.tflite",
    expectedSha256Hex = "10c95ea3eb9a7bb4cb8bddf6feb023250381008177ac162ce169694d05c317de",
    expectedBytes = 4_126_810L,
    logTag = "AudioModelStore",
    displaySizeMb = "3.9 MB",
)
