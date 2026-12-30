package com.raulshma.lenscast.settings

import android.app.Activity
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModel
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.camera.CameraSettingsEditor
import com.raulshma.lenscast.camera.model.CameraSettings
import com.raulshma.lenscast.camera.model.GridStyle
import com.raulshma.lenscast.camera.model.PhotoAspectRatio
import com.raulshma.lenscast.camera.model.PhotoResolution
import com.raulshma.lenscast.camera.model.QuickSettingCatalog
import com.raulshma.lenscast.camera.model.QuickSettingType
import com.raulshma.lenscast.camera.model.SelfTimerMode
import com.raulshma.lenscast.capture.ml.DownloadedModelStore
import com.raulshma.lenscast.capture.motion.MotionCounters
import com.raulshma.lenscast.core.PowerManager
import com.raulshma.lenscast.core.SecretUpdate
import com.raulshma.lenscast.core.StreamAuthCrypto
import com.raulshma.lenscast.core.parseEnum
import com.raulshma.lenscast.data.SettingPref
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.data.StreamAuthSettings
import com.raulshma.lenscast.data.adaptiveBitrateEnabledPref
import com.raulshma.lenscast.data.alertQuietHoursEnabledPref
import com.raulshma.lenscast.data.alertQuietHoursEndMinutePref
import com.raulshma.lenscast.data.alertQuietHoursStartMinutePref
import com.raulshma.lenscast.data.audioDeviceIdPref
import com.raulshma.lenscast.data.authSettingsPref
import com.raulshma.lenscast.data.backupEnabledPref
import com.raulshma.lenscast.data.backupWebdavPasswordPref
import com.raulshma.lenscast.data.backupWebdavUrlPref
import com.raulshma.lenscast.data.backupWebdavUsernamePref
import com.raulshma.lenscast.data.backupWifiOnlyPref
import com.raulshma.lenscast.data.cameraSettingsPref
import com.raulshma.lenscast.data.continuousRecordingPref
import com.raulshma.lenscast.data.continuousSegmentMinutesPref
import com.raulshma.lenscast.data.detectionNotificationsEnabledPref
import com.raulshma.lenscast.data.dynamicThemingEnabledPref
import com.raulshma.lenscast.data.ecoIdleFpsEnabledPref
import com.raulshma.lenscast.data.encodedAdaptiveBitrateEnabledPref
import com.raulshma.lenscast.data.fsiCameraResumePref
import com.raulshma.lenscast.data.geotagEnabledPref
import com.raulshma.lenscast.data.gridStylePref
import com.raulshma.lenscast.data.histogramEnabledPref
import com.raulshma.lenscast.data.hlsDvrSegmentsPref
import com.raulshma.lenscast.data.httpsEnabledPref
import com.raulshma.lenscast.data.jpegQualityPref
import com.raulshma.lenscast.data.keepAwakeEnabledPref
import com.raulshma.lenscast.data.mdnsEnabledPref
import com.raulshma.lenscast.data.mediaEncryptionEnabledPref
import com.raulshma.lenscast.data.mjpegStaleReapEnabledPref
import com.raulshma.lenscast.data.mlDetectionEnabledPref
import com.raulshma.lenscast.data.mlIncludePersonPref
import com.raulshma.lenscast.data.mlIncludePetsPref
import com.raulshma.lenscast.data.mlIncludeVehiclesPref
import com.raulshma.lenscast.data.mlMinScorePercentPref
import com.raulshma.lenscast.data.motionArmDaysMaskPref
import com.raulshma.lenscast.data.motionArmEndMinutePref
import com.raulshma.lenscast.data.motionArmScheduleEnabledPref
import com.raulshma.lenscast.data.motionArmStartMinutePref
import com.raulshma.lenscast.data.motionCooldownSecondsPref
import com.raulshma.lenscast.data.motionDetectionEnabledPref
import com.raulshma.lenscast.data.motionPostRollSecondsPref
import com.raulshma.lenscast.data.motionPreRollSecondsPref
import com.raulshma.lenscast.data.motionRecordingEnabledPref
import com.raulshma.lenscast.data.motionSensitivityPref
import com.raulshma.lenscast.data.peakingEnabledPref
import com.raulshma.lenscast.data.photoAspectRatioPref
import com.raulshma.lenscast.data.photoJpegQualityPref
import com.raulshma.lenscast.data.photoMaximizeQualityPref
import com.raulshma.lenscast.data.photoResolutionPref
import com.raulshma.lenscast.data.pushEnabledPref
import com.raulshma.lenscast.data.pushVapidSubjectPref
import com.raulshma.lenscast.data.rawCaptureEnabledPref
import com.raulshma.lenscast.data.recordingAudioEnabledPref
import com.raulshma.lenscast.data.resumeStreamsOnBootPref
import com.raulshma.lenscast.data.rtmpEnabledPref
import com.raulshma.lenscast.data.rtmpUrlPref
import com.raulshma.lenscast.data.rtspBasicAuthCompatPref
import com.raulshma.lenscast.data.rtspEnabledPref
import com.raulshma.lenscast.data.rtspInputFormatPref
import com.raulshma.lenscast.data.rtspPortPref
import com.raulshma.lenscast.data.rtspSubStreamEnabledPref
import com.raulshma.lenscast.data.selfTimerPref
import com.raulshma.lenscast.data.showPreviewPref
import com.raulshma.lenscast.data.soundAdaptiveNoiseFloorPref
import com.raulshma.lenscast.data.soundClassificationAllowedClassesPref
import com.raulshma.lenscast.data.soundClassificationConfidencePercentPref
import com.raulshma.lenscast.data.soundClassificationEnabledPref
import com.raulshma.lenscast.data.soundCooldownSecondsPref
import com.raulshma.lenscast.data.soundDetectionEnabledPref
import com.raulshma.lenscast.data.soundRecordingEnabledPref
import com.raulshma.lenscast.data.soundThresholdPercentPref
import com.raulshma.lenscast.data.soundTriggerClassesPref
import com.raulshma.lenscast.data.soundTriggerEnabledPref
import com.raulshma.lenscast.data.spiritLevelEnabledPref
import com.raulshma.lenscast.data.srtEnabledPref
import com.raulshma.lenscast.data.srtUrlPref
import com.raulshma.lenscast.data.storageQuotaMbPref
import com.raulshma.lenscast.data.streamAudioBitrateKbpsPref
import com.raulshma.lenscast.data.streamAudioChannelsPref
import com.raulshma.lenscast.data.streamAudioEchoCancellationPref
import com.raulshma.lenscast.data.streamAudioEnabledPref
import com.raulshma.lenscast.data.streamingPortPref
import com.raulshma.lenscast.data.tamperDetectionEnabledPref
import com.raulshma.lenscast.data.unifiedPushEnabledPref
import com.raulshma.lenscast.data.watchdogCheckIntervalSecondsPref
import com.raulshma.lenscast.data.watchdogEnabledPref
import com.raulshma.lenscast.data.watchdogMaxRetriesPref
import com.raulshma.lenscast.data.webStreamingEnabledPref
import com.raulshma.lenscast.data.whipEnabledPref
import com.raulshma.lenscast.data.whipStunServerPref
import com.raulshma.lenscast.data.whipTokenPref
import com.raulshma.lenscast.data.whipUrlPref
import com.raulshma.lenscast.data.zebrasEnabledPref
import com.raulshma.lenscast.streaming.WebAuthGate
import com.raulshma.lenscast.streaming.rtsp.RtspInputFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The settings screens' one seam, as a descriptor core plus the named
 * members that carry real depth. One interface, two backends (the
 * [CameraConsole] / [AutomationSource] pattern): the local DataStore
 * backend ([LocalSettingsSource]) and the paired device's HTTP backend
 * ([com.raulshma.lenscast.companion.console.RemoteSettingsSource]).
 *
 * **The core** — [flow]/[set]/[edit] over a [SettingPref] descriptor plus
 * [withSettingsWrite] — is the whole per-setting surface: a new persisted
 * setting needs its descriptor line (and, remotely, its lane — see
 * [SettingsLanes]), never a new read/write member pair. Screens bind one
 * control with one [rememberSetting] call.
 *
 * **Kept by name** are the live facts no single pref carries (the camera
 * control ranges, the RAW verdict, the model-download states, the motion
 * counters, the battery-optimization state), the two whole-document
 * reads ([settings] is the camera document; [authSettings] the credential
 * document), and the writes whose semantics a bare descriptor write
 * cannot express: [updateQuickSetting] (the catalog write table),
 * [resetToDefaults], the three auth updates (their ordered chains/routes),
 * the two secret-guarded updates (an empty value keeps the stored
 * secret), the two model downloads, the two battery operations, and the
 * three string-typed enum writes (their dropdowns speak names).
 *
 * A viewer-role pairing pins [canEdit] false; every device-side write is
 * a no-op at the remote source (the screens render the read-only banner).
 * Viewer-local lanes ignore the verdict (a viewer still themes their own
 * app) — see [SettingsLanes] for the partition.
 */
interface SettingsSource {
    /** Only a remote backend queues writes across network round trips. */
    data class WriteStatus(val pending: Int = 0, val failed: Boolean = false)
    val writeStatus: StateFlow<WriteStatus>? get() = null
    fun dismissWriteFailure() = Unit

    /** This backend's [SettingsCapabilities] verdict table (constant per backend instance). */
    val capabilities: SettingsCapabilities

    /** The device-side config-write verdict (the roster role's): device-side writes no-op when false. */
    val canEdit: Boolean

    // ── The descriptor core ──

    /** The one shared flow for [pref] (the store's instance locally; memoized remotely). */
    fun <T> flow(pref: SettingPref<T>): StateFlow<T>

    /** One setting's whole-value write through its descriptor (the camera pref rides the camera chain). */
    fun <T> set(pref: SettingPref<T>, value: T)

    /** One setting's transform write (the camera pref rides the local chain / the remote camera PUT). */
    fun <T> edit(pref: SettingPref<T>, transform: (T) -> T)

    /**
     * Runs [block] inside this backend's settings-write serialization: the
     * remote backend's write mutex (the console's whole-section GET-merge-PUT
     * rides the SAME mutex as the source's writers — never re-enter from
     * inside). The local backend needs no gate (DataStore serializes edits),
     * so the block runs directly.
     */
    suspend fun <R> withSettingsWrite(block: suspend () -> R): R

    // ── Kept live facts (no single pref carries them) ──

    val availableZoomRange: StateFlow<ClosedFloatingPointRange<Float>>
    val availableIsoRange: StateFlow<ClosedRange<Int>>
    val availableExposureRange: StateFlow<ClosedRange<Int>>
    val isRawCaptureSupported: StateFlow<Boolean>
    val detectionModelState: StateFlow<DownloadedModelStore.State>
    val audioModelState: StateFlow<DownloadedModelStore.State?>
    val motionCounters: StateFlow<MotionCounters?>
    val isIgnoringBatteryOptimizations: State<Boolean>

    /** The bound camera's persisted settings (the wire camera section remotely). */
    val settings: StateFlow<CameraSettings> get() = flow(cameraSettingsPref)

    /** The device's web-auth credential state (redacted remotely; see the auth updates). */
    val authSettings: StateFlow<StreamAuthSettings> get() = flow(authSettingsPref)

    fun resetToDefaults()
    fun updateAuthEnabled(enabled: Boolean)
    fun updateAuthUsername(username: String)
    fun updateAuthPassword(password: String)
    fun downloadDetectionModel()
    fun downloadAudioModel()
    fun refreshBatteryOptimizationStatus()
    fun requestIgnoreBatteryOptimization(activity: Activity)

    fun updateQuickSetting(type: QuickSettingType, value: Any) {
        val editorValue = QuickSettingCatalog.editorValueFor(type, value) ?: return
        edit(cameraSettingsPref) { current ->
            QuickSettingCatalog.descriptorFor(type).write(current, editorValue)
        }
    }

    fun updateRtspInputFormat(name: String) =
        set(rtspInputFormatPref, parseEnum(name, RtspInputFormat.AUTO))

    fun updateGridStyle(name: String) = set(gridStylePref, parseEnum(name, GridStyle.OFF))

    fun updateSelfTimer(name: String) = set(selfTimerPref, parseEnum(name, SelfTimerMode.OFF))

    fun updateWhipToken(token: String) {
        if (SecretUpdate.overwrites(token)) set(whipTokenPref, token)
    }

    fun updateBackupWebdavPassword(password: String) {
        if (SecretUpdate.overwrites(password)) set(backupWebdavPasswordPref, password)
    }

}

/**
 * One screen control's bound setting: the [State] a `rememberSetting`
 * collects from [SettingsSource.flow], plus its descriptor write. Screens
 * read [value] and write [set] — one `rememberSetting(xPref)` line per
 * control replaces the old read-member/update-member pair. The
 * [getValue]/[setValue] operators also let a handle back a delegated
 * property (`val x by source.rememberSetting(xPref)`).
 */
class SettingHandle<T>(
    private val state: State<T>,
    private val onSet: (T) -> Unit,
) {
    /** The setting's current value (the flow's placeholder until the backend answers). */
    val value: T get() = state.value

    /** Writes through the descriptor core ([SettingsSource.set]). */
    fun set(newValue: T) = onSet(newValue)

    operator fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>): T = state.value

    operator fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, newValue: T) =
        onSet(newValue)
}

/**
 * Binds one persisted setting in a screen: collects [SettingsSource.flow]
 * for [pref] as Compose state and returns its handle (state + write). One
 * line per control — the day-one screen workflow. The handle is remembered
 * per descriptor; the write routes through [SettingsSource.set], so the
 * camera/auth chains and the remote lane discipline ride along unchanged.
 */
@Composable
fun <T> SettingsSource.rememberSetting(pref: SettingPref<T>): SettingHandle<T> {
    val state = flow(pref).collectAsState()
    return remember(pref) { SettingHandle(state) { value -> set(pref, value) } }
}

/**
 * What the current settings backend can honor — the screens' render verdict
 * table (the [com.raulshma.lenscast.camera.model.ConsoleCapabilities]
 * pattern): the UI hides what the backend's flags don't cover, so neither
 * backend needs an `if (remote)` branch. Pure immutable data; the backends
 * own the verdicts.
 */
data class SettingsCapabilities(

    /**
     * The roster role's config-write verdict: every DEVICE-side write the
     * screens offer is presented only when true (viewer pairings render the
     * read-only banner and their writes no-op at the source). Viewer-local
     * writes ignore this — a viewer still themes their own app.
     */
    val canEdit: Boolean,

    /**
     * The photo-capture knob section (photo JPEG quality, resolution, aspect
     * ratio, maximize-quality, RAW+JPEG): carried over the settings wire so
     * both local and remote backends render it.
     */
    val photoCaptureSection: Boolean,

    /**
     * The EXIF GPS geotag row inside Photo Capture: triggers Android's
     * runtime location permission prompt on THIS phone only, so it stays
     * local-only (`false` remotely).
     */
    val geotagRow: Boolean,

    /** This app's self-update section: phone-only, hidden against a device. */
    val selfUpdate: Boolean,

    /** The battery-optimization row: an intent on THIS phone only. */
    val batteryOptimizationRow: Boolean,

    /** The resume-on-boot row: a phone-local boot intent, no wire carrier. */
    val resumeOnBootRow: Boolean,

    /** The FSI camera-resume row: a phone-local resume lever, no wire carrier. */
    val fsiResumeRow: Boolean,

    /**
     * The microphone picker dropdown: enumerates THIS phone's mics, so it
     * renders only on the local backend (the `audioDeviceId` VALUE stays
     * device-side and rides the document).
     */
    val microphonePicker: Boolean,

    /**
     * The RTMP/WHIP/SRT live publisher status lines: mirror THIS phone's
     * publisher lifecycle, so they render only on the local backend (the
     * enable/URL settings themselves stay device-side).
     */
    val livePublisherStatus: Boolean,

    /**
     * The Web Push VAPID subject field: the settings wire carries the push
     * toggles but not the subject, so the field renders only on the local
     * backend (the toggles stay device-side).
     */
    val pushVapidSubjectField: Boolean,

    /**
     * The web-auth credential section: rides `/api/auth/config`, an
     * admin-only read ([com.raulshma.lenscast.streaming.web.RoleGatePolicy]) —
     * local true; remote pinned to [canEdit].
     */
    val securitySection: Boolean,

    /**
     * This phone's live bind/start error lines and bind-address seed
     * suggestions (issue #44): both describe THIS phone's listeners and
     * interfaces, so they render only on the local backend. Its absence is
     * also the screens' remote verdict for the bind rows' disconnect
     * warning (the values themselves stay device-side and editable).
     */
    val bindErrorDisplay: Boolean,
) {
    companion object {

        /**
         * The local phone's set: everything the screens render today stays
         * rendered — the behavior-neutral invariant (the ConsoleCapabilities
         * rule that `local()` is what the local screens ACTUALLY render).
         */
        fun local(): SettingsCapabilities = SettingsCapabilities(
            canEdit = true,
            photoCaptureSection = true,
            geotagRow = true,
            selfUpdate = true,
            batteryOptimizationRow = true,
            resumeOnBootRow = true,
            fsiResumeRow = true,
            microphonePicker = true,
            livePublisherStatus = true,
            pushVapidSubjectField = true,
            securitySection = true,
            bindErrorDisplay = true,
        )

        /**
         * The remote paired-device set: the wire-carried sections render,
         * every phone-only affordance hides, and the write gate is the
         * roster role's verdict.
         */
        fun remote(canEdit: Boolean): SettingsCapabilities = SettingsCapabilities(
            canEdit = canEdit,
            photoCaptureSection = true,
            geotagRow = false,
            selfUpdate = false,
            batteryOptimizationRow = false,
            resumeOnBootRow = false,
            fsiResumeRow = false,
            microphonePicker = false,
            livePublisherStatus = false,
            pushVapidSubjectField = false,
            securitySection = canEdit,
            bindErrorDisplay = false,
        )
    }
}

/**
 * The settings screens' LOCAL backend: [SettingsSource] over this phone's
 * graph singletons — the settings screens' old collaborators, lifted
 * verbatim into a source. The settings store stays the single source of
 * truth (every flow reads straight through, no mirror state), the camera
 * writes funnel through the persist-only camera write pass (the editor's
 * normalize; runtime application is the Settings Applier's), and the auth
 * writes keep the exact pre-source logic (the blank-pair refusal, the
 * session revocation on credential changes — fired when the save commits —
 * the RTSP HA1 recomputation).
 */
class LocalSettingsSource(
    private val settingsDataStore: SettingsDataStore,
    /** The bound camera: live control ranges + the RAW verdict. */
    private val cameraService: CameraService,
    /** THIS phone's battery-optimization gate. */
    private val powerManager: PowerManager?,
    /** The on-demand ML model store; its download is the one non-setting write. */
    private val detectionModelStore: DownloadedModelStore,
    /** The on-demand YAMNet model store; same one non-setting write. */
    private val audioModelStore: DownloadedModelStore,
    /** The detection coordinator's counter read — a lambda, so the graph can resolve it lazily. */
    private val readMotionCounters: () -> MotionCounters? = { null },
    /** The counters' poll beat while a screen is subscribed. */
    private val motionCountersPollMs: Long = 1_000L,
    /** Optional: revokes live web sessions when credentials rotate in-app. */
    private val webAuthGate: WebAuthGate? = null,
    /** The scope the writes launch on (the graph's app scope). */
    private val scope: CoroutineScope,
    /** The one audit trail; plain descriptor saves record `local.settings.save` into it. */
    private val auditLog: com.raulshma.lenscast.streaming.web.AuditLog? = null,
) : SettingsSource {

    override val capabilities: SettingsCapabilities = SettingsCapabilities.local()

    override val canEdit: Boolean = true

    // ── The descriptor core ──

    override fun <T> flow(pref: SettingPref<T>): StateFlow<T> = settingsDataStore.shared(pref)

    @Suppress("UNCHECKED_CAST")
    override fun <T> set(pref: SettingPref<T>, value: T) {
        when (pref) {
            cameraSettingsPref -> enqueueCameraEdit { value as CameraSettings }
            authSettingsPref -> enqueueAuthEdit(
                PendingAuthEdit(
                    apply = { value as StreamAuthSettings },
                    revokeWhen = { before, after -> authRevoked(before, after) },
                ),
            )
            else -> save {
                settingsDataStore.set(pref, value)
                // Audited AFTER the save lands, at this source seam (never in
                // the store): the phone's own settings writes read back in
                // the local trail beside the web's, detail = the pref's key.
                // The camera/auth funnels above keep their own paths and are
                // not double-recorded here.
                auditLog?.let { log ->
                    runCatching {
                        log.recordLocal(
                            com.raulshma.lenscast.core.AuditActions.SETTINGS_SAVE,
                            prefKeyName(pref),
                        )
                    }
                }
            }
        }
    }

    /** Resolved audit-detail names per descriptor (the probe below runs once per pref). */
    private val prefKeyNames = java.util.concurrent.ConcurrentHashMap<SettingPref<*>, String>()

    /**
     * The pref's storage key name for the audit detail: the descriptor's
     * declared [SettingPref.keyName] when it has one (every factory-made
     * pref does); otherwise a one-time probe encode into an empty map,
     * honoured only when it writes exactly one key — a composite
     * descriptor's key set has no single name to claim, and guessing
     * `firstOrNull()` from a multi-key encode would mislabel the trail.
     */
    @Suppress("UNCHECKED_CAST")
    private fun prefKeyName(pref: SettingPref<*>): String {
        pref.keyName?.let { return it }
        // No computeIfAbsent: it needs API 24 and the app's min is 23.
        prefKeyNames[pref]?.let { return it }
        return synchronized(prefKeyNames) {
            prefKeyNames[pref] ?: runCatching {
                val probe = androidx.datastore.preferences.core.emptyPreferences().toMutablePreferences()
                (pref as SettingPref<Any?>).encode(probe, pref.default)
                val keys = probe.asMap().keys
                if (keys.size == 1) keys.single().name else null
            }.getOrNull()?.also { prefKeyNames[pref] = it } ?: "unknown"
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T> edit(pref: SettingPref<T>, transform: (T) -> T) {
        when (pref) {
            cameraSettingsPref -> enqueueCameraEdit { transform(it as T) as CameraSettings }
            authSettingsPref -> enqueueAuthEdit(
                PendingAuthEdit(
                    apply = { state -> transform(state as T) as StreamAuthSettings },
                    revokeWhen = { before, after -> authRevoked(before, after) },
                ),
            )
            else -> save { settingsDataStore.update(pref, transform) }
        }
    }

    /** No cross-process gate locally: DataStore serializes its own edits. */
    override suspend fun <R> withSettingsWrite(block: suspend () -> R): R = block()

    /** The whole-document auth verdict: any named transition's revocation, combined. */
    private fun authRevoked(before: StreamAuthSettings, after: StreamAuthSettings): Boolean =
        (before.enabled && !after.enabled) ||
            before.username != after.username ||
            before.passwordHash != after.passwordHash

    // The kept live facts: read straight through their owners — no pref
    // carries them, and no per-source stateIn/retyped default wraps them
    // (the ViewModel's old rule, kept).

    override val availableZoomRange = cameraService.availableZoomRange
    override val availableIsoRange = cameraService.availableIsoRange
    override val availableExposureRange = cameraService.availableExposureRange
    override val isRawCaptureSupported = cameraService.isRawCaptureSupported

    override val detectionModelState: StateFlow<DownloadedModelStore.State> = detectionModelStore.state
    override val audioModelState: StateFlow<DownloadedModelStore.State?> = audioModelStore.state

    // The one read here that is not a setting's: the motion counters are
    // atomics the detection coordinator bumps on its own threads, with no
    // flow to read straight through, so they are polled — one cheap read a
    // second, and only while a screen is subscribed.
    override val motionCounters: StateFlow<MotionCounters?> =
        flow {
            while (true) {
                emit(readMotionCounters())
                delay(motionCountersPollMs)
            }
        }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    // The battery-optimization mirror state, verbatim from the old ViewModel.
    private val _isIgnoringBatteryOptimizations =
        androidx.compose.runtime.mutableStateOf(false)
    override val isIgnoringBatteryOptimizations: State<Boolean> = _isIgnoringBatteryOptimizations

    init {
        refreshBatteryOptimizationStatus()
    }

    // The camera-settings write funnel's serialization. Persist-only
    // (runtime application is the Settings Applier's), but the merge base is
    // the disk truth under a mutex — never the shared flow's `.value` —
    // because the flow holds the placeholder until DataStore's first read
    // lands and lags the disk by a collector beat after each save (the
    // store's default-first race): a second edit landing inside that window
    // would fold onto a stale base and silently drop the first edit's field,
    // and a pre-hydration edit would persist the placeholder document.
    private val cameraWriteMutex = Mutex()

    override fun refreshBatteryOptimizationStatus() {
        _isIgnoringBatteryOptimizations.value = powerManager?.isIgnoringBatteryOptimizations() == true
    }

    override fun requestIgnoreBatteryOptimization(activity: Activity) {
        powerManager?.requestIgnoreBatteryOptimization(activity)
    }

    // Reset rides the incremental edits' ordered write path: a bare save
    // could land inside an edit's read-modify-write window and be folded
    // away by its stale merge base (and vice versa — an edit queued after
    // the Reset would survive as a write onto the defaults).
    override fun resetToDefaults() = enqueueCameraEdit { CameraSettings() }

    override fun downloadDetectionModel() {
        detectionModelStore.requestDownload()
    }

    override fun downloadAudioModel() {
        audioModelStore.requestDownload()
    }

    override fun updateAuthEnabled(enabled: Boolean) {
        enqueueAuthEdit(
            PendingAuthEdit(
                apply = { current ->
                    // The gate folds a blank pair to auth-off, which would
                    // leave the switch looking enabled while the device is
                    // open. The refusal evaluates INSIDE the queued edit —
                    // against the state the drain lands with, after any
                    // earlier queued edits have folded — so an enable queued
                    // behind a credential edit reads the post-fold pair, not
                    // this call's (lagging) flow snapshot. Refuse to enable
                    // until both halves exist.
                    if (enabled && (current.username.isBlank() || current.passwordHash.isBlank())) {
                        current
                    } else {
                        current.copy(enabled = enabled)
                    }
                },
                // The disable transition on the folded states: a revocation
                // verdict over (before, after), not an eager side effect.
                revokeWhen = { before, after -> before.enabled && !after.enabled },
            ),
        )
    }

    override fun updateAuthUsername(username: String) {
        enqueueAuthEdit(
            PendingAuthEdit(
                // The RTSP HA1 cannot be recomputed without the password, so
                // a rename drops it (the authorizer falls back to Basic
                // until the password is re-entered). Resubmitting the
                // current username is a no-op — the digest survives.
                apply = { current ->
                    if (current.username == username) {
                        current
                    } else {
                        current.copy(username = username, rtspDigestHa1 = "")
                    }
                },
                revokeWhen = { before, after -> before.username != after.username },
            ),
        )
    }

    override fun updateAuthPassword(password: String) {
        val hash = StreamAuthCrypto.hashPassword(password)
        // The digest HA1 must bind the username the save lands with: a rapid
        // username edit can still be in flight when this update runs, so the
        // digest is computed inside the write pass, not from this call's
        // (lagging) flow snapshot.
        enqueueAuthEdit(
            PendingAuthEdit(
                apply = {
                    it.copy(
                        passwordHash = hash,
                        rtspDigestHa1 = StreamAuthCrypto.computeRtspDigestHa1(it.username, password),
                    )
                },
                revokeWhen = { before, after -> before.passwordHash != after.passwordHash },
            ),
        )
    }

    /** The one persist seam: every plain store write launches through here. */
    private fun save(block: suspend () -> Unit) {
        scope.launch { block() }
    }

    // The camera-edit chain's ordering monitor. The screens' callbacks are
    // main-thread, so appends carry the call order; the drain's extraction
    // is atomic under it — a racing later pass finds an empty chain (the
    // auth chain's discipline, below).
    private val cameraEditMonitor = Any()
    private val pendingCameraEdits = mutableListOf<(CameraSettings) -> CameraSettings>()

    /**
     * The camera-settings funnel: persist-only (the Settings Applier
     * applies). Each edit publishes its transform onto the pending chain
     * BEFORE the writer coroutine launches, and the write pass drains the
     * whole chain — submission order — onto
     * [SettingsDataStore.settingsFromDisk] under [cameraWriteMutex], the
     * read-your-write seam. The queue is load-bearing: the app scope runs
     * a multi-threaded dispatcher, so two bare save passes could take the
     * mutex in either order and the earlier edit would land last, winning
     * the disk with a stale fold — draining the chain under the mutex pins
     * the last-submitted edit as the last write.
     */
    private fun enqueueCameraEdit(transform: (CameraSettings) -> CameraSettings) {
        synchronized(cameraEditMonitor) { pendingCameraEdits += transform }
        save { drainCameraEdits() }
    }

    private suspend fun drainCameraEdits() {
        cameraWriteMutex.withLock {
            // Take the whole chain under the monitor — no suspension inside,
            // so each edit is drained exactly once even when two save passes
            // race: the later one finds an empty chain and returns.
            val edits = synchronized(cameraEditMonitor) {
                if (pendingCameraEdits.isEmpty()) return@withLock
                val drained = pendingCameraEdits.toList()
                pendingCameraEdits.clear()
                drained
            }
            // Per-edit normalize inside the fold: the batch's end state is
            // exactly the sequential per-edit writes' (each transform sees
            // the previous one's normalized output), landed in one
            // DataStore write.
            settingsDataStore.saveSettings(
                edits.fold(settingsDataStore.settingsFromDisk()) { state, edit ->
                    CameraSettingsEditor.normalizeManualDefaults(edit(state))
                },
            )
        }
    }

    /**
     * One queued auth edit: the field transform, plus the session-revocation
     * verdict the drained save carries. The revocation rides the drain as a
     * verdict over the folded save's (before, after) — fired only when the
     * save COMMITS, the AuthWebHandler config route's order (save, then
     * revoke on the transition) — instead of a side effect fired at enqueue
     * time: revoking before the save leaves a window where sessions minted
     * under the old credentials stay valid across the new config's
     * application, and revoking for a save that then fails locks browsers
     * out of a device whose credentials never changed.
     */
    private class PendingAuthEdit(
        val apply: (StreamAuthSettings) -> StreamAuthSettings,
        val revokeWhen: ((before: StreamAuthSettings, after: StreamAuthSettings) -> Boolean)? = null,
    )

    /**
     * The auth writes' persist seam. Each update publishes its field change
     * — as a [PendingAuthEdit] carrying its post-commit revocation verdict —
     * onto a pending-edit chain (monitor-protected; the screens' callbacks
     * are main-thread, so the appends carry the call order), and the write
     * pass folds the whole chain onto the store's disk truth in one
     * serialized read-modify-write. Rapid edits must compose onto the latest
     * auth state: a write of an eagerly-built `current.copy(...)` snapshot
     * races both itself (two snapshots built before either save lands — the
     * second overwrites the first edit's fields with stale values) and the
     * shared flow (it lags the disk by a collector beat — the
     * [SettingsDataStore.editAuthSettings] discipline). Folding at write
     * time — inside the store's [SettingsDataStore.editAuthSettings]
     * transaction, passes serialized by [authWriteMutex] — gives both: every
     * pass folds onto the disk truth DataStore hands the transform, so
     * whichever pass takes the mutex, no edit is dropped. The transaction is
     * also what shields the drain against the other auth writer:
     * [com.raulshma.lenscast.streaming.web.AuthWebHandler]'s rotation folds
     * onto the same record inside its own transaction, and DataStore's lock
     * serializes the two — neither side can clobber the other's fold. The
     * scope runs this on a multi-threaded dispatcher (the graph's
     * `Dispatchers.Default` app scope), so two drain passes CAN race — the
     * chain is therefore extracted INSIDE the mutex: extraction order is
     * mutex order is disk order, and a drain always takes the whole pending
     * chain in enqueue order (a racing later pass finds an empty chain).
     *
     * Failure keeps the batch: a drain whose editAuthSettings
     * throws restores the drained edits at the FRONT of the chain (enqueue
     * order preserved ahead of anything that arrived mid-pass) — nothing is
     * dropped. The failure is one warning line plus a delayed retry pass,
     * not an app-scope rethrow: the scope carries no exception handler, so
     * the old rethrow killed the process, and its only retry trigger was
     * the next enqueue (or a restart) — the scheduled pass retries the
     * restored chain without either. A committed save returns normally —
     * DataStore's edit only throws before its write lands — so a restored
     * batch can never reapply an edit that already committed.
     */
    private val authEditMonitor = Any()
    private val pendingAuthEdits = mutableListOf<PendingAuthEdit>()
    private val authWriteMutex = Mutex()

    private fun enqueueAuthEdit(edit: PendingAuthEdit) {
        synchronized(authEditMonitor) { pendingAuthEdits += edit }
        save { drainAuthEdits() }
    }

    private suspend fun drainAuthEdits() {
        authWriteMutex.withLock {
            // Take the whole pending chain under the monitor — no suspension
            // inside, so each edit is drained exactly once even when two save
            // passes race: the later one finds an empty chain and returns.
            val edits = synchronized(authEditMonitor) {
                if (pendingAuthEdits.isEmpty()) return@withLock
                val drained = pendingAuthEdits.toList()
                pendingAuthEdits.clear()
                drained
            }
            try {
                // The fold runs inside the store's edit transaction — its
                // lock, not this mutex, is what keeps the web rotation's
                // writer out of the read-modify-write.
                var revoke = false
                settingsDataStore.editAuthSettings { current ->
                    val next = edits.fold(current) { state, edit -> edit.apply(state) }
                    // The verdict is computed against the states this pass
                    // actually folded; it only fires once the edit commits.
                    revoke = edits.any { it.revokeWhen?.invoke(current, next) == true }
                    next
                }
                if (revoke) {
                    webAuthGate?.revokeAllSessions()
                }
            } catch (e: CancellationException) {
                // The scope is going down — the batch is unapplied, so it
                // stays queued; no retry pass survives a dead scope.
                synchronized(authEditMonitor) { pendingAuthEdits.addAll(0, edits) }
                throw e
            } catch (t: Throwable) {
                // The drain failed before committing, so the batch is
                // unapplied: restore it at the FRONT of the chain (enqueue
                // order ahead of anything that arrived mid-pass), report the
                // failure (the Applier's one-warning-line convention) and
                // schedule a retry — the restored batch re-drains without
                // waiting for the next enqueue.
                synchronized(authEditMonitor) { pendingAuthEdits.addAll(0, edits) }
                Log.w(TAG, "Auth settings save failed; the batch stays queued", t)
                save {
                    delay(AUTH_SAVE_RETRY_MILLIS)
                    drainAuthEdits()
                }
            }
        }
    }

    private companion object {
        private const val TAG = "LocalSettingsSource"

        /** The auth drain's retry interval — a slow heartbeat, not a hot loop. */
        private const val AUTH_SAVE_RETRY_MILLIS = 30_000L
    }
}
