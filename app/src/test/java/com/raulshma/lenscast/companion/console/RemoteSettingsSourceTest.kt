package com.raulshma.lenscast.companion.console

import com.raulshma.lenscast.camera.CameraSettingsEditor
import com.raulshma.lenscast.camera.model.GridStyle
import com.raulshma.lenscast.camera.model.PhotoAspectRatio
import com.raulshma.lenscast.camera.model.PhotoResolution
import com.raulshma.lenscast.camera.model.QuickSettingType
import com.raulshma.lenscast.camera.model.Resolution
import com.raulshma.lenscast.camera.model.SelfTimerMode
import com.raulshma.lenscast.capture.ml.DownloadedModelStore
import com.raulshma.lenscast.capture.motion.MotionCounters
import com.raulshma.lenscast.companion.client.LenscastApiClient
import com.raulshma.lenscast.companion.client.dto.AllSettings
import com.raulshma.lenscast.companion.client.dto.AuthConfigInfo
import com.raulshma.lenscast.companion.client.dto.RemoteCameraSettings
import com.raulshma.lenscast.companion.client.dto.StreamingSettings
import com.raulshma.lenscast.companion.model.CompanionAuthKind
import com.raulshma.lenscast.companion.model.CompanionDevice
import com.raulshma.lenscast.companion.model.StoredCredentials
import com.raulshma.lenscast.companion.roster.CompanionCredentialCipher
import com.raulshma.lenscast.companion.roster.CompanionCredentialStore
import com.raulshma.lenscast.companion.roster.DeviceRosterStore
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.data.cameraSettingsPref
import com.raulshma.lenscast.data.continuousRecordingPref
import com.raulshma.lenscast.data.continuousSegmentMinutesPref
import com.raulshma.lenscast.data.dynamicThemingEnabledPref
import com.raulshma.lenscast.data.ecoIdleFpsEnabledPref
import com.raulshma.lenscast.data.fsiCameraResumePref
import com.raulshma.lenscast.data.geotagEnabledPref
import com.raulshma.lenscast.data.gridStylePref
import com.raulshma.lenscast.data.histogramEnabledPref
import com.raulshma.lenscast.data.hlsDvrSegmentsPref
import com.raulshma.lenscast.data.httpsEnabledPref
import com.raulshma.lenscast.data.jpegQualityPref
import com.raulshma.lenscast.data.keepAwakeEnabledPref
import com.raulshma.lenscast.data.mdnsEnabledPref
import com.raulshma.lenscast.data.mlDetectionEnabledPref
import com.raulshma.lenscast.data.mlIncludePersonPref
import com.raulshma.lenscast.data.mlMinScorePercentPref
import com.raulshma.lenscast.data.motionDetectionEnabledPref
import com.raulshma.lenscast.data.motionSensitivityPref
import com.raulshma.lenscast.data.peakingEnabledPref
import com.raulshma.lenscast.data.photoAspectRatioPref
import com.raulshma.lenscast.data.photoJpegQualityPref
import com.raulshma.lenscast.data.photoMaximizeQualityPref
import com.raulshma.lenscast.data.photoResolutionPref
import com.raulshma.lenscast.data.pushVapidSubjectPref
import com.raulshma.lenscast.data.rawCaptureEnabledPref
import com.raulshma.lenscast.data.resumeStreamsOnBootPref
import com.raulshma.lenscast.data.rtmpUrlPref
import com.raulshma.lenscast.data.rtspEnabledPref
import com.raulshma.lenscast.data.rtspPortPref
import com.raulshma.lenscast.data.selfTimerPref
import com.raulshma.lenscast.data.showPreviewPref
import com.raulshma.lenscast.data.soundDetectionEnabledPref
import com.raulshma.lenscast.data.soundThresholdPercentPref
import com.raulshma.lenscast.data.spiritLevelEnabledPref
import com.raulshma.lenscast.data.srtUrlPref
import com.raulshma.lenscast.data.authSettingsPref
import com.raulshma.lenscast.data.storageQuotaMbPref
import com.raulshma.lenscast.data.streamingPortPref
import com.raulshma.lenscast.data.tamperDetectionEnabledPref
import com.raulshma.lenscast.data.watchdogEnabledPref
import com.raulshma.lenscast.data.watchdogMaxRetriesPref
import com.raulshma.lenscast.data.zebrasEnabledPref
import com.raulshma.lenscast.settings.SettingsCapabilities
import com.raulshma.lenscast.streaming.rtsp.RtspInputFormat
import com.squareup.moshi.JsonAdapter
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The settings screens' remote backend's rules, one MockWebServer round trip
 * per verdict — real threads (`runBlocking`, the RemoteAutomationSourceTest
 * convention; Robolectric is here only for [SettingsDataStore], the
 * viewer-local lanes' store — the DeviceConsoleViewModelTest pattern):
 *
 * - the document poll lands and every DEVICE-side lane maps from the doc
 *   (the streaming section field-for-field, the camera section through the
 *   RemoteSettingsMapper, the status ranges through the shared mappers);
 * - a streaming write is the whole-section GET-merge-PUT (the untouched
 *   siblings ride the fresh doc, the PUT's merged answer becomes confirmed
 *   state, and a failed write leaves the doc for the beat);
 * - a camera write PUTs the camera section whole with the streaming section
 *   OMITTED (null = untouched server-side), and a zoom-only change rides
 *   /api/camera/zoom instead (the mapper's exclusion contract);
 * - Reset PUTs the default camera section, streaming untouched;
 * - a viewer pairing's device writes fire no write request at all;
 * - the PARTITION: the viewer-local lanes (theming, viewfinder aids) read
 *   and write the LOCAL store only — their writes dial nothing and the
 *   device document never moves them;
 * - the auth section rides /api/auth/config (enabled + username mapped off
 *   the redacted read);
 * - the detection-model fetch rides the ml-model route and refreshes the doc;
 * - the per-field sentinel tables are REPLACED by
 *   [RemoteSettingsSourceDescriptorTest]'s loop over the streaming catalog
 *   (one read + write round trip per entry through the lens); what stays
 *   here pins the HTTP discipline the loop cannot see — the camera edit
 *   funnels PUT their sentinels under their own keys, the write-only
 *   secrets ride the PUT but never publish, the auth funnels ride
 *   `/api/auth/config`, the no-carrier/empty-secret writes dial nothing,
 *   and the viewer-local writes flip only the local store. Flows are
 *   read through the descriptor core (`flow(pref)`), writes through
 *   `set(pref, …)` / `edit(cameraSettingsPref) { … }`.
 */
@RunWith(RobolectricTestRunner::class)
class RemoteSettingsSourceTest {

    private lateinit var server: MockWebServer
    private lateinit var filesDir: File
    private lateinit var roster: DeviceRosterStore
    private lateinit var credentials: CompanionCredentialStore
    private lateinit var device: CompanionDevice
    private lateinit var settingsStore: SettingsDataStore

    private val requests = CopyOnWriteArrayList<String>()
    private val bodies = CopyOnWriteArrayList<String>()
    private val parentScopes = mutableListOf<CoroutineScope>()

    /** The document the dispatcher serves for GET (accepted PUTs merge into it). */
    private val docJson = AtomicReference(settingsDocJson())

    /** The device's redacted auth-config read (accepted auth PUTs merge into it). */
    private val authConfigJson = AtomicReference(authConfigFixtureJson())

    /** The detection stats the object-detection row reads its counters from. */
    private val statsJson = AtomicReference(detectionStatsJson())

    /** The status the dispatcher serves for GET (the ranges lane's source). */
    private val statusJson = AtomicReference(statusFixtureJson())

    /** Set to make the stats route fail — a read must never blank a shown value. */
    private val statsFails = AtomicBoolean(false)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = settingsDispatcher()
        server.start()
        filesDir = createTempDir("settings-src")
        roster = DeviceRosterStore(filesDir, AppJson)
        credentials = CompanionCredentialStore(filesDir, plaintextCipher())
        device = CompanionDevice(
            id = "dev-settings",
            name = "Settings",
            host = "127.0.0.1",
            port = server.port,
            auth = CompanionAuthKind.TOKEN,
            role = "admin",
            addedAtMs = 0L,
        ).also { roster.upsert(it) }
        credentials.put(device.id, StoredCredentials(CompanionAuthKind.TOKEN, token = "t"))
        // One tracked share-in scope per test (cancelled in tearDown via
        // parentScopes): a store launches ~143 eager collectors on
        // Dispatchers.Default, and an untracked scope leaks every test's
        // collectors onto the singleton DataStore for the whole JVM run —
        // late tests then starve their wall-clock waits under load.
        val settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        parentScopes += settingsScope
        settingsStore = SettingsDataStore(RuntimeEnvironment.getApplication(), settingsScope)
    }

    @After
    fun tearDown() {
        parentScopes.forEach { it.cancel() }
        requests.clear()
        bodies.clear()
        runCatching { server.shutdown() }
        filesDir.deleteRecursively()
    }

    private fun plaintextCipher() = object : CompanionCredentialCipher {
        override fun encrypt(plaintext: ByteArray): ByteArray = plaintext
        override fun decrypt(ciphertext: ByteArray): ByteArray = ciphertext
    }

    private fun ok(json: String): MockResponse =
        MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(json)

    /**
     * The device's settings document: a NON-default streaming section (so a
     * wholesale PUT that dropped siblings would fail the test loudly) and a
     * non-default camera section.
     */
    private fun settingsDocJson(): String {
        val streaming = StreamingSettings(
            port = 9100,
            jpegQuality = 88,
            motionDetectionEnabled = true,
            motionSensitivityPercent = 61,
            mlDetectionEnabled = true,
            mlMinScorePercent = 72,
            mlIncludePerson = false,
            tamperDetectionEnabled = true,
            watchdogEnabled = true,
            watchdogMaxRetries = 9,
            rtspEnabled = true,
            rtspPort = 9554,
            mdnsEnabled = false,
            httpsEnabled = true,
            keepAwakeEnabled = false,
            soundDetectionEnabled = true,
            soundThresholdPercent = 44,
            storageQuotaMb = 8_192,
            continuousRecording = true,
            continuousSegmentMinutes = 22,
            hlsDvrSegments = 60,
            ecoIdleFpsEnabled = true,
        )
        val camera = RemoteCameraSettings(iso = 1600, resolution = "UHD_4K", frameRate = 30)
        return AppJson.moshi.adapter(AllSettings::class.java).toJson(
            AllSettings(camera = camera, streaming = streaming),
        )
    }

    /**
     * The maximal-projection document: streaming fields carry sentinels
     * distinct from their defaults, so a wholesale PUT that dropped or
     * swapped siblings fails loudly. It backs the secret-redaction and
     * camera-edit pins (its rtmpUrl/srtUrl sentinels ride UNDER the lens,
     * whose secret reads stay blank — see the secret test). Ranges stay
     * plausible minutes-of-day / percents / masks.
     */
    private fun maximalSettingsDocJson(): String {
        val streaming = StreamingSettings(
            port = 8911,
            webStreamingEnabled = false,
            jpegQuality = 83,
            // The doc's own showPreview must NOT leak into the viewer-local
            // lane (the viewer-local tests seed the local store differently).
            showPreview = false,
            streamAudioEnabled = true,
            streamAudioBitrateKbps = 64,
            streamAudioChannels = 2,
            streamAudioEchoCancellation = false,
            recordingAudioEnabled = true,
            rtspEnabled = true,
            rtspPort = 9654,
            rtspBasicAuthCompat = false,
            rtspInputFormat = "NV12",
            rtmpEnabled = false,
            rtmpUrl = "rtmps://rtmp-sentinel.example/live/key-rtmp",
            whipEnabled = true,
            whipUrl = "https://whip-sentinel.example/whip/session",
            whipStunServer = "stun:stun-sentinel.example:3478",
            srtEnabled = false,
            srtUrl = "srt://srt-sentinel.example:9000?streamid=publish:sentinel",
            adaptiveBitrateEnabled = true,
            adaptiveEncodedBitrateEnabled = false,
            rtspSubStreamEnabled = true,
            hlsDvrSegments = 7,
            watchdogEnabled = true,
            mjpegStaleReapEnabled = false,
            watchdogMaxRetries = 9,
            watchdogCheckIntervalSeconds = 14,
            mdnsEnabled = false,
            motionDetectionEnabled = false,
            motionSensitivityPercent = 63,
            motionRecordingEnabled = true,
            motionPreRollSeconds = 3,
            motionPostRollSeconds = 17,
            motionArmScheduleEnabled = false,
            motionArmStartMinute = 480,
            motionArmEndMinute = 1080,
            motionArmDaysMask = 62,
            soundDetectionEnabled = true,
            soundThresholdPercent = 47,
            soundAdaptiveNoiseFloor = false,
            soundRecordingEnabled = true,
            motionCooldownSeconds = 31,
            soundCooldownSeconds = 19,
            soundClassificationEnabled = false,
            soundClassificationConfidencePercent = 77,
            soundClassificationAllowedClasses = listOf("SpeechSentinel", "DogSentinel"),
            soundTriggerEnabled = true,
            soundTriggerClasses = listOf("AlarmSentinel", "GlassSentinel"),
            backupEnabled = true,
            backupWifiOnly = false,
            backupWebdavUrl = "https://dav-sentinel.example/backups",
            backupWebdavUsername = "dav-user-sentinel",
            httpsEnabled = true,
            audioDeviceId = "mic-sentinel-device-7",
            detectionNotificationsEnabled = true,
            alertQuietHoursEnabled = false,
            alertQuietHoursStartMinute = 120,
            alertQuietHoursEndMinute = 1320,
            keepAwakeEnabled = false,
            tamperDetectionEnabled = false,
            pushEnabled = true,
            unifiedPushEnabled = false,
            storageQuotaMb = 4097,
            mediaEncryptionEnabled = true,
            mlDetectionEnabled = false,
            mlMinScorePercent = 71,
            mlIncludePerson = true,
            mlIncludePets = false,
            mlIncludeVehicles = true,
            mlModelState = "downloading",
            mlModelProgress = 0.37,
            mlModelError = "sentinel-model-error",
            continuousRecording = false,
            continuousSegmentMinutes = 23,
            ecoIdleFpsEnabled = true,
            photoResolution = "MATCH_STREAM",
            photoAspectRatio = "R4_3",
            photoJpegQuality = 81,
            photoMaximizeQuality = false,
            rawCaptureEnabled = true,
        )
        val camera = RemoteCameraSettings(iso = 1600, resolution = "UHD_4K", frameRate = 30)
        return AppJson.moshi.adapter(AllSettings::class.java).toJson(
            AllSettings(camera = camera, streaming = streaming),
        )
    }

    /** The device's auth-config GET answer (the redacted read, the viewer pair on). */
    private fun authConfigFixtureJson(): String =
        "{\"enabled\":true,\"username\":\"admin\",\"password\":\"\",\"viewerEnabled\":true," +
            "\"viewerUsername\":\"viewer\"}"

    /**
     * The device's detection stats: empty event aggregates and the motion
     * counters (the contract fixture's numbers) — or, with [motion] off, no
     * `motion` block at all, the answer of a device that predates them.
     */
    private fun detectionStatsJson(motion: Boolean = true): String = "{" +
        "\"last24h\":{},\"last7d\":{},\"allTime\":{},\"perDay\":[],\"totalEvents\":0," +
        "\"topZones\":[],\"topLabels\":[]" +
        (if (motion) {
            ",\"motion\":{\"sinceMs\":1788825600000,\"episodes\":14,\"gatePassed\":6," +
                "\"gateSuppressed\":5,\"gateNoVerdict\":1,\"sessions\":4,\"rebaselines\":2}"
        } else {
            ""
        }) +
        "}"

    /**
     * The device lane: GETs answer the doc; an accepted PUT PERSISTS — the
     * sent sections merge into [docJson] / [authConfigJson] (the device's
     * sent-key merge) before the answer leaves — so the beat's next GET
     * reads the write back; status carries the ranges.
     */
    private fun settingsDispatcher(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            requests.add("${request.method} ${request.path.orEmpty()}")
            val body = request.body?.readUtf8().orEmpty()
            val path = request.path.orEmpty().substringBefore('?')
            val response = when {
                request.method == "GET" && path == "/api/settings" -> ok(docJson.get())
                request.method == "PUT" && path == "/api/settings" -> ok(persistSettingsPut(body))
                request.method == "POST" && path == "/api/settings/ml-model/download" ->
                    ok("""{"success":true}""")
                request.method == "POST" && path == "/api/settings/audio-model/download" ->
                    ok("""{"success":true}""")
                request.method == "POST" && path == "/api/camera/zoom" -> ok("""{"success":true}""")
                request.method == "GET" && path == "/api/status" -> ok(statusJson.get())
                request.method == "GET" && path == "/api/auth/config" -> ok(authConfigJson.get())
                request.method == "GET" && path == "/api/detection/stats" ->
                    if (statsFails.get()) MockResponse().setResponseCode(500) else ok(statsJson.get())
                request.method == "PUT" && path == "/api/auth/config" ->
                    ok(persistAuthConfigPut(body))
                else -> MockResponse().setResponseCode(404)
            }
            // Recorded only once this PUT's persistence (if any) has landed:
            // an observed body means a subsequent GET already serves the
            // merged document.
            bodies.add(body)
            return response
        }
    }

    /**
     * The accepted settings PUT persists (the device's section merge —
     * [SettingsWebHandler.mergeSection] mirrored onto the companion's own
     * wire adapters): each present section's raw JSON keys overlay the
     * stored section, so the beat's next GET answers the merged document
     * instead of the pre-PUT fixture. A malformed body keeps the stored
     * document (the verdict is success either way — the tests only ever
     * send what the typed client builds).
     */
    private fun persistSettingsPut(body: String): String {
        runCatching {
            val raw = AppJson.moshi.adapter(Any::class.java).fromJson(body) as? Map<*, *>
                ?: return@runCatching
            val all = AppJson.moshi.adapter(AllSettings::class.java)
            val stored = all.fromJson(docJson.get()) ?: return@runCatching
            docJson.set(
                all.toJson(
                    AllSettings(
                        camera = mergeSection(
                            AppJson.moshi.adapter(RemoteCameraSettings::class.java),
                            stored.camera,
                            raw["camera"],
                        ),
                        streaming = mergeSection(
                            AppJson.moshi.adapter(StreamingSettings::class.java),
                            stored.streaming,
                            raw["streaming"],
                        ),
                    ),
                ),
            )
        }
        return """{"success":true}"""
    }

    /**
     * The accepted auth-config PUT persists: the sent admin pair and the
     * sent viewer pair (a null field = keep the stored one) merge into the
     * served config, so the beat's next GET reads the write back. The stored
     * hashes never echo — the GET keeps answering the blank password.
     */
    private fun persistAuthConfigPut(body: String): String {
        runCatching {
            val adapter = AppJson.moshi.adapter(AuthConfigInfo::class.java)
            val sent = adapter.fromJson(body) ?: return@runCatching
            val stored = adapter.fromJson(authConfigJson.get()) ?: return@runCatching
            authConfigJson.set(
                adapter.toJson(
                    stored.copy(
                        enabled = sent.enabled,
                        username = sent.username ?: stored.username,
                        viewerEnabled = sent.viewerEnabled ?: stored.viewerEnabled,
                        viewerUsername = sent.viewerUsername ?: stored.viewerUsername,
                    ),
                ),
            )
        }
        return """{"success":true}"""
    }

    /**
     * The device's section merge ([SettingsWebHandler.mergeSection]): the
     * incoming section's raw JSON keys overlay the stored section's value
     * tree — omitted keys keep the stored value, an explicit null overlays
     * as null — then the section's own adapter re-decodes the tree.
     */
    private fun <T : Any> mergeSection(adapter: JsonAdapter<T>, stored: T, incoming: Any?): T {
        if (incoming !is Map<*, *>) return stored
        val merged = adapter.toJsonValue(stored) as MutableMap<Any?, Any?>
        for ((key, value) in incoming) merged[key] = value
        return adapter.fromJsonValue(merged) ?: stored
    }

    /**
     * The status read the ranges lane maps (DeviceStatus's required fields +
     * ranges) — with [rawCaptureSupported] null, no such field at all, the
     * answer of a device on firmware that predates it.
     */
    private fun statusFixtureJson(rawCaptureSupported: Boolean? = true): String = "{" +
        "\"streaming\":{\"isActive\":true,\"url\":\"http://x/stream\",\"webStreamingEnabled\":true," +
        "\"webStreamingActive\":true,\"clientCount\":0,\"audioEnabled\":true,\"audioUrl\":\"/audio\"," +
        "\"rtspEnabled\":false,\"rtspStreamingActive\":false,\"rtspUrl\":\"\"}," +
        "\"thermal\":\"NORMAL\"," +
        "\"battery\":{\"level\":80,\"isCharging\":false,\"isPowerSaveMode\":false}," +
        "\"camera\":\"ready\",\"torchOn\":false,\"sirenActive\":false,\"zoomRatio\":1.0," +
        "\"zoomRange\":{\"min\":1.0,\"max\":6.0}," +
        "\"isoRange\":{\"min\":100.0,\"max\":1600.0}," +
        "\"exposureCompensationRange\":{\"min\":-6.0,\"max\":6.0}" +
        (if (rawCaptureSupported != null) ",\"rawCaptureSupported\":$rawCaptureSupported" else "") +
        "}"

    private fun newScope(parent: Job): CoroutineScope =
        CoroutineScope(SupervisorJob(parent) + Dispatchers.IO).also { parentScopes.add(it) }

    /** The shrunken beat: the document poll lands in milliseconds. */
    private val timings = ConsoleTimings(settingsPollMs = 50)

    private fun source(
        parent: Job,
        api: LenscastApiClient? = LenscastApiClient(device) { credentials.get(device.id) },
        canEdit: Boolean = true,
    ) = RemoteSettingsSource(
        api = api,
        canEdit = canEdit,
        localSettings = settingsStore,
        timings = timings,
        scope = newScope(parent),
    )

    /** A fresh client for the device — the read-back GETs the writes must survive. */
    private fun readBackClient(): LenscastApiClient =
        LenscastApiClient(device) { credentials.get(device.id) }

    private suspend fun awaitRequest(
        what: String,
        timeoutMs: Long = 30_000,
        predicate: (String) -> Boolean,
    ): String {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            requests.firstOrNull(predicate)?.let { return it }
            delay(20)
        }
        throw AssertionError("no $what request within ${timeoutMs}ms; saw: $requests")
    }

    private suspend fun awaitBody(
        what: String,
        timeoutMs: Long = 30_000,
        predicate: (String) -> Boolean,
    ): String {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            bodies.lastOrNull(predicate)?.let { return it }
            delay(20)
        }
        throw AssertionError("no $what body within ${timeoutMs}ms; saw: $bodies")
    }

    /**
     * Waits for a document-derived flow to reach [expected] — the stateIn
     * chains start at the wire defaults, so a plain `first()` would race the
     * doc's map landing (the conflation trap; the value only ever moves
     * toward the doc here, so the predicate always terminates).
     */
    private suspend fun <T> awaitFlow(expected: T, flow: StateFlow<T>): T =
        withTimeout(30_000) { flow.first { it == expected } }

    // ── the document poll + the device-side mapping ──

    @Test
    fun `the document poll lands and every device-side lane maps from the doc`() = runBlocking {
        val parent = Job()
        val src = source(parent)
        try {
            assertEquals(9100, awaitFlow(9100, src.flow(streamingPortPref)))
            assertEquals(88, awaitFlow(88, src.flow(jpegQualityPref)))
            assertEquals(true, awaitFlow(true, src.flow(motionDetectionEnabledPref)))
            assertEquals(61, awaitFlow(61, src.flow(motionSensitivityPref)))
            assertEquals(true, awaitFlow(true, src.flow(mlDetectionEnabledPref)))
            assertEquals(72, awaitFlow(72, src.flow(mlMinScorePercentPref)))
            assertEquals(false, awaitFlow(false, src.flow(mlIncludePersonPref)))
            assertEquals(true, awaitFlow(true, src.flow(tamperDetectionEnabledPref)))
            assertEquals(true, awaitFlow(true, src.flow(watchdogEnabledPref)))
            assertEquals(9, awaitFlow(9, src.flow(watchdogMaxRetriesPref)))
            assertEquals(true, awaitFlow(true, src.flow(rtspEnabledPref)))
            assertEquals(9554, awaitFlow(9554, src.flow(rtspPortPref)))
            assertEquals(false, awaitFlow(false, src.flow(mdnsEnabledPref)))
            assertEquals(true, awaitFlow(true, src.flow(httpsEnabledPref)))
            assertEquals(false, awaitFlow(false, src.flow(keepAwakeEnabledPref)))
            assertEquals(true, awaitFlow(true, src.flow(soundDetectionEnabledPref)))
            assertEquals(44, awaitFlow(44, src.flow(soundThresholdPercentPref)))
            assertEquals(8192, awaitFlow(8192, src.flow(storageQuotaMbPref)))
            assertEquals(true, awaitFlow(true, src.flow(continuousRecordingPref)))
            assertEquals(22, awaitFlow(22, src.flow(continuousSegmentMinutesPref)))
            assertEquals(60, awaitFlow(60, src.flow(hlsDvrSegmentsPref)))
            assertEquals(true, awaitFlow(true, src.flow(ecoIdleFpsEnabledPref)))
            // The camera section maps through the shared mapper.
            val settings = withTimeout(30_000) { src.settings.first { it.iso == 1600 } }
            assertEquals(30, settings.frameRate)
            // The status lane mapped the live ranges (the shared mappers).
            assertEquals(
                100..1600,
                withTimeout(30_000) { src.availableIsoRange.first { it == 100..1600 } },
            )
            assertEquals(1f..6f, src.availableZoomRange.first().start..src.availableZoomRange.first().endInclusive)
            assertEquals(-6..6, src.availableExposureRange.first())
            // The redacted auth read mapped (its flow drives the same beat).
            val auth = withTimeout(30_000) { src.authSettings.first { it.enabled } }
            assertEquals("admin", auth.username)
            Unit
        } finally {
            parent.cancel()
        }
    }

    @Test
    fun `a streaming write GET-merge-PUTs the whole section and adopts the merged answer`() =
        runBlocking {
            val parent = Job()
            val src = source(parent)
            try {
                withTimeout(30_000) { src.flow(jpegQualityPref).first { it == 88 } }
                src.set(motionDetectionEnabledPref, false)
                val put = awaitBody("settings PUT") { it.contains("\"port\":9100") }
                // The edited field rode the fresh document's siblings — a
                // wholesale section, not a hand-built partial.
                assertTrue(put.contains("\"jpegQuality\":88"))
                assertTrue(put.contains("\"motionDetectionEnabled\":false"))
                assertTrue(put.contains("\"mlMinScorePercent\":72"))
                // The merged doc became confirmed state without waiting a beat.
                assertFalse(withTimeout(30_000) { src.flow(motionDetectionEnabledPref).first { !it } })
                // The device kept the write: a subsequent GET reads it back —
                // persistence, not just this write's own adoption.
                assertFalse(readBackClient().getSettings().streaming.motionDetectionEnabled)
            } finally {
                parent.cancel()
            }
        }

    @Test
    fun `a refused camera edit is visible and a later write still lands`() = runBlocking {
        val parent = Job()
        val src = source(parent)
        val normal = settingsDispatcher()
        val reject = AtomicBoolean(true)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "PUT" && reject.getAndSet(false)) return ok("""{"success":false}""")
                return normal.dispatch(request)
            }
        }
        try {
            withTimeout(30_000) { src.settings.first { it.iso == 1600 } }
            src.updateQuickSetting(QuickSettingType.ISO, "3200")
            withTimeout(30_000) { src.writeStatus.first { it.failed && it.pending == 0 } }
            assertEquals(1600, readBackClient().getSettings().camera.iso)
            src.dismissWriteFailure()
            src.updateQuickSetting(QuickSettingType.ISO, "800")
            withTimeout(30_000) { src.writeStatus.first { it.pending == 0 } }
            assertFalse(src.writeStatus.value.failed)
            assertEquals(800, readBackClient().getSettings().camera.iso)
        } finally {
            parent.cancel()
        }
    }

    @Test
    fun `a camera write PUTs the camera section whole and omits the streaming section`() =
        runBlocking {
            val parent = Job()
            val src = source(parent)
            try {
                withTimeout(30_000) { src.settings.first { it.iso == 1600 } }
                src.updateQuickSetting(QuickSettingType.ISO, "3200")
                val put = awaitBody("camera-section PUT") { it.contains("\"camera\"") }
                assertTrue(put.contains("\"iso\":3200"))
                assertTrue(put.contains("\"resolution\":\"UHD_4K\""))
                // The streaming section is null on the update (omitted from
                // the wire) — the device's streaming config is untouched.
                assertFalse(put.contains("\"streaming\""))
                assertEquals(
                    3200,
                    withTimeout(30_000) { src.settings.first { it.iso == 3200 } }.iso,
                )
                // The device kept the camera section: a subsequent GET reads
                // it back — persistence, not just this write's own adoption.
                assertEquals(3200, readBackClient().getSettings().camera.iso)
            } finally {
                parent.cancel()
            }
        }

    @Test
    fun `a zoom-only change rides the zoom endpoint and never PUTs settings`() = runBlocking {
        val parent = Job()
        val src = source(parent)
        try {
            withTimeout(30_000) { src.settings.first { it.iso == 1600 } }
            bodies.clear()
            requests.clear()
            src.updateQuickSetting(QuickSettingType.ZOOM, 3.0f)
            awaitRequest("zoom POST") { it.startsWith("POST /api/camera/zoom") }
            delay(200)
            assertTrue(
                "a zoom-only edit must not emit a settings PUT; saw: $requests",
                requests.none { it.startsWith("PUT /api/settings") },
            )
        } finally {
            parent.cancel()
        }
    }

    @Test
    fun `reset PUTs the default camera section with streaming untouched`() = runBlocking {
        val parent = Job()
        val src = source(parent)
        try {
            withTimeout(30_000) { src.settings.first { it.iso == 1600 } }
            src.resetToDefaults()
            val put = awaitBody("reset PUT") { it.contains("\"camera\"") }
            // The app defaults came through (the doc's non-defaults gone).
            assertTrue(put.contains("\"resolution\":\"FHD_1080P\""))
            assertFalse(put.contains("\"iso\":1600"))
            // The cleared ISO rides as an EXPLICIT JSON null — the camera
            // section is written with serializeNulls ON and the server merges
            // at the sent-key level, so an omitted key would keep the stored
            // iso=1600 instead of resetting it.
            assertTrue(put.contains("\"iso\":null"))
            // The streaming section is null on the update — untouched.
            assertFalse(put.contains("\"streaming\""))
            // The device kept the reset: a subsequent GET reads the defaults
            // back (and the streaming section it never received stays).
            val readBack = readBackClient().getSettings()
            assertEquals("FHD_1080P", readBack.camera.resolution)
            assertNull(readBack.camera.iso)
            assertEquals(9100, readBack.streaming.port)
            Unit
        } finally {
            parent.cancel()
        }
    }

    @Test
    fun `a viewer pairing's device writes fire no write request`() = runBlocking {
        val parent = Job()
        val src = source(parent, canEdit = false)
        try {
            // Reads still land — the screen renders the device's truth.
            withTimeout(30_000) { src.flow(jpegQualityPref).first { it == 88 } }
            assertFalse(src.canEdit)
            src.set(motionDetectionEnabledPref, false)
            src.set(jpegQualityPref, 10)
            src.updateQuickSetting(QuickSettingType.ISO, "3200")
            src.resetToDefaults()
            src.downloadDetectionModel()
            src.updateAuthEnabled(false)
            delay(250)
            // The beats keep GETting; the verdict is by verb.
            assertTrue(requests.none { it.startsWith("PUT") || it.startsWith("POST") })
        } finally {
            parent.cancel()
        }
    }

    @Test
    fun `viewer-local lanes ride the local store and never dial the device`() = runBlocking {
        val parent = Job()
        val src = source(parent)
        try {
            // The viewer-local flows read THIS phone's store (never the doc).
            settingsStore.saveDynamicThemingEnabled(false)
            settingsStore.savePeakingEnabled(true)
            assertFalse(withTimeout(30_000) { src.flow(dynamicThemingEnabledPref).first { !it } })
            assertTrue(withTimeout(30_000) { src.flow(peakingEnabledPref).first { it } })
            assertTrue(requests.isEmpty())
            // Their writes flip the local store and dial nothing.
            requests.clear()
            src.set(dynamicThemingEnabledPref, true)
            src.set(peakingEnabledPref, false)
            src.set(showPreviewPref, false)
            src.updateGridStyle("GRID_3X3")
            withTimeout(30_000) { src.flow(dynamicThemingEnabledPref).first { it } }
            withTimeout(30_000) { src.flow(peakingEnabledPref).first { !it } }
            delay(150)
            assertTrue(
                "viewer-local writes must never dial; saw: $requests",
                requests.isEmpty(),
            )
            // …and the device document never carried these lanes' writes.
            assertTrue(bodies.none { it.contains("dynamicTheming") })
            Unit
        } finally {
            parent.cancel()
        }
    }

    @Test
    fun `a failed streaming write leaves the last known document for the beat`() = runBlocking {
        val parent = Job()
        val src = source(parent)
        // The gate that parks the 403 until the test has observed the
        // optimistic echo; released again in the finally so a failed
        // assertion cannot hang the write (or the server shutdown).
        val release403 = CountDownLatch(1)
        try {
            withTimeout(30_000) { src.flow(jpegQualityPref).first { it == 88 } }
            // Serve motion OFF first, so the final assertion cannot pass
            // merely because the document already carried it enabled.
            docJson.set(
                settingsDocJson().replace(
                    "\"motionDetectionEnabled\":true",
                    "\"motionDetectionEnabled\":false",
                ),
            )
            withTimeout(30_000) { src.flow(motionDetectionEnabledPref).first { !it } }
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    requests.add("${request.method} ${request.path.orEmpty()}")
                    request.body?.let { bodies.add(it.readUtf8()) }
                    val path = request.path.orEmpty().substringBefore('?')
                    return if (request.method == "PUT" && path == "/api/settings") {
                        // The 403 stays parked on the gate until the test has
                        // observed the optimistic echo — the write is still in
                        // flight, so the failure handling cannot outrun the
                        // assertions, and the release below is what actually
                        // delivers the failure. (The timeout only bounds a
                        // failed run's wait; the finally releases regardless.)
                        release403.await(10, TimeUnit.SECONDS)
                        MockResponse().setResponseCode(403)
                    } else {
                        ok(docJson.get())
                    }
                }
            }
            src.set(motionDetectionEnabledPref, true)
            // The attempted write really left, carrying the edit (and its 403
            // answer is what the gate is withholding below).
            awaitBody("settings PUT with the edit") {
                it.contains("\"motionDetectionEnabled\":true")
            }
            // The optimistic echo renders while the write is in flight —
            // gated, so this observation cannot race the 403's arrival.
            assertTrue(withTimeout(30_000) { src.flow(motionDetectionEnabledPref).first { it } })
            assertEquals(1, src.writeStatus.value.pending)
            release403.countDown()
            // Only the failure handling — the catch dropping the failed edit
            // from the optimistic overlay and re-reading the device — can
            // publish motion=false again: while the edit is pending, the
            // overlay renders true no matter how many polls land.
            assertFalse(withTimeout(30_000) { src.flow(motionDetectionEnabledPref).first { !it } })
            withTimeout(30_000) { src.writeStatus.first { it.failed && it.pending == 0 } }
            src.dismissWriteFailure()
            assertFalse(src.writeStatus.value.failed)
        } finally {
            release403.countDown()
            parent.cancel()
        }
    }

    @Test
    fun `the detection-model fetch rides the ml-model route and refreshes the doc`() = runBlocking {
        val parent = Job()
        val src = source(parent)
        try {
            withTimeout(30_000) { src.flow(jpegQualityPref).first { it == 88 } }
            src.downloadDetectionModel()
            awaitRequest("ml-model POST") { it.startsWith("POST /api/settings/ml-model/download") }
            // The response-only model state maps off the doc's fields —
            // flip the served doc's own mlModelState token.
            docJson.set(
                settingsDocJson().replace(
                    "\"mlModelState\":\"not_downloaded\"",
                    "\"mlModelState\":\"ready\"",
                ),
            )
            assertEquals(
                com.raulshma.lenscast.capture.ml.DownloadedModelStore.State.Ready::class,
                withTimeout(30_000) {
                    src.detectionModelState.first { it is com.raulshma.lenscast.capture.ml.DownloadedModelStore.State.Ready }
                }::class,
            )
            Unit
        } finally {
            parent.cancel()
        }
    }

    @Test
    fun `the motion counters ride the stats route on their own beat`() = runBlocking {
        val parent = Job()
        val src = source(parent)
        try {
            // The document beat alone never asks for the stats: only the
            // object-detection row's subscription starts that poll.
            withTimeout(30_000) { src.flow(jpegQualityPref).first { it == 88 } }
            delay(200)
            assertTrue(
                "the document beat must not poll the stats route; saw: $requests",
                requests.none { it.startsWith("GET /api/detection/stats") },
            )
            // Subscribing is what starts it, and the counters land field for field.
            val landed = withTimeout(30_000) { src.motionCounters.first { it != null } }
            assertEquals(
                MotionCounters(
                    sinceMs = 1788825600000L,
                    episodes = 14L,
                    gatePassed = 6L,
                    gateSuppressed = 5L,
                    gateNoVerdict = 1L,
                    sessions = 4L,
                    rebaselines = 2L,
                ),
                landed,
            )
            awaitRequest("detection stats GET") { it.startsWith("GET /api/detection/stats") }
            // A test method must be void: the wait's answer is not the test's.
            Unit
        } finally {
            parent.cancel()
        }
    }

    @Test
    fun `a failed stats read keeps the last counters and a device without them reads as null`() =
        runBlocking {
            val parent = Job()
            val src = source(parent)
            try {
                val landed = withTimeout(30_000) { src.motionCounters.first { it != null } }
                assertEquals(5L, landed?.gateSuppressed)
                // The route fails: the row keeps the counters it is showing…
                statsFails.set(true)
                awaitRequest("failed detection stats GET") {
                    requests.count { it.startsWith("GET /api/detection/stats") } >= 3
                }
                assertEquals(landed, src.motionCounters.value)
                // …until a device that carries none answers: then there is
                // nothing to say, and the row goes off rather than keep a
                // verdict that is no longer the device's.
                statsFails.set(false)
                statsJson.set(detectionStatsJson(motion = false))
                assertNull(withTimeout(30_000) { src.motionCounters.first { it == null } })
            } finally {
                parent.cancel()
            }
        }

    @Test
    fun `a roster-lost source settles at the wire defaults and no-ops every write`() = runBlocking {
        val parent = Job()
        val src = source(parent, api = null)
        try {
            delay(150) // the beat has nowhere to dial
            assertEquals(8080, src.flow(streamingPortPref).first())
            assertEquals(70, src.flow(jpegQualityPref).first())
            assertNull(src.authSettings.first().takeIf { it.enabled })
            src.set(motionDetectionEnabledPref, true)
            src.set(jpegQualityPref, 10)
            src.resetToDefaults()
            src.set(dynamicThemingEnabledPref, true) // viewer-local: still works
            withTimeout(30_000) { src.flow(dynamicThemingEnabledPref).first { it } }
            delay(150)
            assertTrue(requests.isEmpty())
        } finally {
            parent.cancel()
        }
    }

    @Test
    fun `the auth writes ride the auth-config route with the viewer pair preserved`() = runBlocking {
        val parent = Job()
        val src = source(parent)
        try {
            withTimeout(30_000) { src.authSettings.first { it.enabled } }
            src.updateAuthUsername("newadmin")
            awaitRequest("auth-config PUT") { it.startsWith("PUT /api/auth/config") }
            val body = awaitBody("auth-config PUT") { it.contains("newadmin") }
            // The unchanged passwords stay out (null = keep the stored hashes)
            // and the ENABLED viewer pair is echoed whole (omitting it would
            // disable it server-side — the typed client's contract): both the
            // enabled bit and the username the redacted read reported ride.
            assertFalse(body.contains("\"password\""))
            assertTrue(body.contains("\"viewerEnabled\":true"))
            assertTrue(body.contains("\"viewerUsername\":\"viewer\""))
            withTimeout(30_000) { src.authSettings.first { it.username == "newadmin" } }
            // The device kept the credentials: a subsequent GET reads them
            // back — the admin username AND the preserved viewer pair.
            val readBack = readBackClient().authConfig()
            assertEquals("newadmin", readBack.username)
            assertEquals("viewer", readBack.viewerUsername)
            Unit
        } finally {
            parent.cancel()
        }
    }

    @Test
    fun `a focus-distance clear rides the PUT as an explicit null`() = runBlocking {
        val parent = Job()
        val src = source(parent)
        try {
            withTimeout(30_000) { src.settings.first { it.iso == 1600 } }
            // The device stores a manual focus distance…
            docJson.set(settingsDocJson().replace("\"iso\":1600", "\"iso\":1600,\"focusDistance\":5.5"))
            withTimeout(30_000) { src.settings.first { it.focusDistance == 5.5f } }
            // …and a null update must CLEAR it: the key rides as an explicit
            // JSON null — the server merges a section at the sent-key level,
            // so an omitted key would keep the stored distance — while the
            // untouched camera siblings travel whole.
            src.edit(cameraSettingsPref) { it.copy(focusDistance = null) }
            val put = awaitBody("focus-distance clear PUT") { it.contains("\"focusDistance\":null") }
            assertTrue(put.contains("\"iso\":1600"))
            assertTrue(put.contains("\"frameRate\":30"))
            // The device accepted: its next GET answers the cleared distance,
            // and the confirmed document adopted it.
            docJson.set(docJson.get().replace("\"focusDistance\":5.5", "\"focusDistance\":null"))
            assertNull(withTimeout(30_000) { src.settings.first { it.focusDistance == null } }.focusDistance)
        } finally {
            parent.cancel()
        }
    }

    @Test
    fun `photo capture settings and raw capability sync across the wire`() = runBlocking {
        val parent = Job()
        val src = source(parent)
        // The status lane rides the poll beat, and the beat polls only while
        // a document reader is subscribed — a settings screen always has one.
        val beatKeeper = launch { src.settings.collect() }
        try {
            assertEquals(PhotoResolution.MAX, src.flow(photoResolutionPref).value)
            assertEquals(PhotoAspectRatio.R16_9, src.flow(photoAspectRatioPref).value)
            // No answer yet makes no unsupported claim…
            assertTrue(src.isRawCaptureSupported.value)

            // …the status answer does when the camera says so…
            statusJson.set(statusFixtureJson(rawCaptureSupported = false))
            awaitFlow(expected = false, flow = src.isRawCaptureSupported)

            // …and neither does a device on firmware that predates the field.
            statusJson.set(statusFixtureJson(rawCaptureSupported = null))
            awaitFlow(expected = true, flow = src.isRawCaptureSupported)

            src.set(photoResolutionPref, PhotoResolution.MATCH_STREAM)
            src.set(photoAspectRatioPref, PhotoAspectRatio.R4_3)
            src.set(photoJpegQualityPref, 96)
            src.set(photoMaximizeQualityPref, true)
            src.set(rawCaptureEnabledPref, true)

            awaitBody("photo capture PUTs") { it.contains("\"rawCaptureEnabled\":true") }
            // One wait covers the readback: the five knobs ride one document.
            withTimeout(30_000) {
                combine(
                    src.flow(photoResolutionPref),
                    src.flow(photoAspectRatioPref),
                    src.flow(photoJpegQualityPref),
                    src.flow(photoMaximizeQualityPref),
                    src.flow(rawCaptureEnabledPref),
                ) { resolution, aspect, quality, maximize, raw ->
                    listOf(resolution, aspect, quality, maximize, raw)
                }.first {
                    it == listOf(PhotoResolution.MATCH_STREAM, PhotoAspectRatio.R4_3, 96, true, true)
                }
            }

            val readBack = readBackClient().getSettings().streaming
            assertEquals("MATCH_STREAM", readBack.photoResolution)
            assertEquals("R4_3", readBack.photoAspectRatio)
            assertEquals(96, readBack.photoJpegQuality)
            assertTrue(readBack.photoMaximizeQuality)
            assertTrue(readBack.rawCaptureEnabled)
        } finally {
            beatKeeper.cancel()
            parent.cancel()
        }
    }

    @Test
    fun `an edit on a streaming pref folds its transform through the lens`() = runBlocking {
        val parent = Job()
        val src = source(parent)
        try {
            withTimeout(30_000) { src.flow(jpegQualityPref).first { it == 88 } }
            // The transform runs on the FRESH document's value (port 9100),
            // its result patches the fresh tree, and the whole section PUTs.
            src.edit(streamingPortPref) { it + 1 }
            val put = awaitBody("streaming edit PUT") { it.contains("\"port\":9101") }
            assertTrue(put.contains("\"jpegQuality\":88"))
            assertEquals(9101, awaitFlow(9101, src.flow(streamingPortPref)))
            // The device kept it: a subsequent GET reads it back.
            assertEquals(9101, readBackClient().getSettings().streaming.port)
            Unit
        } finally {
            parent.cancel()
        }
    }

    @Test
    fun `a whole-document auth set rides the auth-config merge`() = runBlocking {
        val parent = Job()
        val src = source(parent)
        try {
            val current = withTimeout(30_000) { src.authSettings.first { it.enabled } }
            src.set(authSettingsPref, current.copy(enabled = false))
            val put = awaitBody("auth document PUT") { it.contains("\"enabled\":false") }
            // The viewer pair rides preserved (the config merge's contract)
            // and no password field rides a document write.
            assertTrue(put.contains("\"viewerEnabled\":true"))
            assertTrue(put.contains("\"viewerUsername\":\"viewer\""))
            assertFalse(put.contains("\"password\""))
            assertFalse(withTimeout(30_000) { src.authSettings.first { !it.enabled } }.enabled)
            Unit
        } finally {
            parent.cancel()
        }
    }

    // ── The camera edit table: every camera funnel in RemoteSettingsSource ──

    /**
     * One write-funnel row: [call] drives the update with a sentinel,
     * [keyFragment] is the exact `"key":sentinel` JSON the PUT body must
     * carry under the CORRECT key, [guardFragment] is a neighboring
     * same-type field's exact JSON (its maximal-doc value, or its sentinel
     * when the neighbor's row already ran — rows run sequentially against
     * one persisted document, so the guard pins the copy-target against an
     * adjacent-field swap: a postRoll←→preRoll-style mutation PUTs the
     * sentinel under the guard's key and fails BOTH fragments), and
     * [flowCheck] asserts the public flow adopts the sentinel.
     */
    private data class WriteRow(
        val name: String,
        val keyFragment: String,
        val guardFragment: String,
        val call: (RemoteSettingsSource) -> Unit,
        val flowCheck: suspend (RemoteSettingsSource) -> Unit,
    )

    /**
     * Every camera funnel (`putCamera`): focus distance, color temperature,
     * scene mode and one quick-setting axis PUT the camera section whole
     * with the sentinel under its wire key and a camera sibling untouched;
     * the zoom quick-setting rides its own endpoint and never PUTs (the
     * mapper's exclusion contract, already pinned singly above).
     */
    @Test
    fun `every camera edit PUTs its sentinel under its own wire key`() = runBlocking {
        docJson.set(maximalSettingsDocJson())
        val parent = Job()
        val src = source(parent)
        val beatKeeper = launch { src.settings.collect() }
        try {
            withTimeout(30_000) { src.settings.first { it.iso == 1600 } }
            val rows = listOf(
                WriteRow("edit(focusDistance)", "\"focusDistance\":7.5", "\"iso\":1600", { it.edit(cameraSettingsPref) { s -> s.copy(focusDistance = 7.5f) } }) { s -> assertEquals(7.5f, withTimeout(30_000) { s.settings.first { it.focusDistance == 7.5f } }.focusDistance) },
                WriteRow("edit(colorTemperature)", "\"colorTemperature\":4500", "\"iso\":1600", { it.edit(cameraSettingsPref) { s -> s.copy(colorTemperature = 4500) } }) { s -> assertEquals(4500, withTimeout(30_000) { s.settings.first { it.colorTemperature == 4500 } }.colorTemperature) },
                WriteRow("edit(sceneMode)", "\"sceneMode\":\"NIGHT\"", "\"iso\":1600", { it.edit(cameraSettingsPref) { s -> s.copy(sceneMode = CameraSettingsEditor.parseSceneMode("NIGHT")) } }) { s -> assertEquals("NIGHT", withTimeout(30_000) { s.settings.first { it.sceneMode == "NIGHT" } }.sceneMode) },
                WriteRow("updateQuickSetting(ISO)", "\"iso\":3200", "\"resolution\":\"UHD_4K\"", { it.updateQuickSetting(QuickSettingType.ISO, "3200") }) { s -> assertEquals(3200, withTimeout(30_000) { s.settings.first { it.iso == 3200 } }.iso) },
            )
            for (row in rows) {
                row.call(src)
                val put = awaitBody("${row.name} PUT") { it.contains(row.keyFragment) }
                assertTrue(
                    "${row.name}: guard ${row.guardFragment} missing in PUT: $put",
                    put.contains(row.guardFragment),
                )
                assertFalse("${row.name} must not PUT a streaming section: $put", put.contains("\"streaming\""))
                row.flowCheck(src)
            }
            // The zoom axis rides POST /api/camera/zoom and never PUTs settings.
            requests.clear()
            bodies.clear()
            src.updateQuickSetting(QuickSettingType.ZOOM, 3.0f)
            awaitRequest("zoom POST") { it.startsWith("POST /api/camera/zoom") }
            delay(250)
            assertTrue(
                "a zoom-only edit must not emit a settings PUT; saw: $requests",
                requests.none { it.startsWith("PUT /api/settings") },
            )
            Unit
        } finally {
            beatKeeper.cancel()
            parent.cancel()
        }
    }

    /**
     * The write-only secrets' publication redaction, pinned deterministically
     * with parked gates (the failed-write test's discipline): while the PUT
     * is in flight the optimistic overlay must NOT publish the submitted
     * rtmpUrl/srtUrl (`publishedDoc` re-blanks them to the confirmed values),
     * and after the PUT lands the confirmed adoption must NOT publish them
     * either (`putStreaming` redacts the merged answer back to the fresh
     * GET's values) — beat GETs are parked after the PUT so no later poll
     * can mask a dropped redaction copy by overwriting the flow. The served
     * document never persists PUTs here, mirroring a device whose GET
     * answers write-only secrets blank — and the descriptor lens reads
     * `SecretOverwrite` fields blank regardless, so the confirmed value
     * every phase pins is the empty string even though the maximal doc's
     * companion section carries sentinel URLs underneath. whipToken /
     * backupWebdavPassword have no public flow, so their rows pin the PUT
     * carrying the secret (and no neighboring flow ever showing it); the
     * rtmpUrl/srtUrl pins cover the redaction copy block those fields share.
     */
    @Test
    fun `write-only secrets ride the PUT but never publish into any flow`() = runBlocking {
        docJson.set(maximalSettingsDocJson())
        val rtmpSentinel = "rtmps://write-secret.example/live/never-publish"
        val srtSentinel = "srt://write-secret.example:9001?streamid=publish:never"
        val parkPut = AtomicBoolean(false)
        val parkGets = AtomicBoolean(false)
        val putGate = AtomicReference(CountDownLatch(1))
        val getGate = AtomicReference(CountDownLatch(1))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.add("${request.method} ${request.path.orEmpty()}")
                val body = request.body?.readUtf8().orEmpty()
                bodies.add(body)
                val path = request.path.orEmpty().substringBefore('?')
                return when {
                    request.method == "GET" && path == "/api/settings" -> {
                        if (parkGets.get()) getGate.get().await(10, TimeUnit.SECONDS)
                        ok(docJson.get())
                    }
                    request.method == "PUT" && path == "/api/settings" -> {
                        // Recorded before the park, so the test observes the
                        // attempted write while it is still in flight.
                        if (parkPut.get()) putGate.get().await(10, TimeUnit.SECONDS)
                        ok("""{"success":true}""")
                    }
                    request.method == "GET" && path == "/api/status" -> ok(statusJson.get())
                    request.method == "GET" && path == "/api/auth/config" -> ok(authConfigJson.get())
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val parent = Job()
        val src = source(parent)
        val beatKeeper = launch { src.settings.collect() }
        val holders = listOf(
            launch { src.flow(rtmpUrlPref).collect() },
            launch { src.flow(srtUrlPref).collect() },
        )
        try {
            // The holders keep the projections live past the beat; after the
            // document lands the secret reads stay blank (the lens never
            // publishes a write-only credential, confirmed value or not).
            delay(200)
            assertEquals("", src.flow(rtmpUrlPref).value)
            assertEquals("", src.flow(srtUrlPref).value)

            suspend fun secretUrlPhase(
                label: String,
                key: String,
                sentinel: String,
                confirmed: String,
                flow: StateFlow<String>,
                call: (RemoteSettingsSource) -> Unit,
            ) {
                // Optimistic window: the PUT is parked in flight.
                putGate.set(CountDownLatch(1))
                parkPut.set(true)
                parkGets.set(false)
                call(src)
                awaitBody("$label secret PUT") { it.contains("\"$key\":\"$sentinel\"") }
                delay(300)
                assertEquals(
                    "$label: the optimistic publication must stay redacted to the confirmed value",
                    confirmed,
                    flow.value,
                )
                // Confirmed window: park the beat's GETs BEFORE releasing
                // the PUT, so no poll can overwrite a leaked sentinel.
                getGate.set(CountDownLatch(1))
                parkGets.set(true)
                parkPut.set(false)
                putGate.get().countDown()
                delay(400)
                assertEquals(
                    "$label: the confirmed adoption must stay redacted to the fresh value",
                    confirmed,
                    flow.value,
                )
                // Release the parked beat (it holds the write mutex) and let
                // it finish before the next phase's write needs the mutex.
                parkGets.set(false)
                getGate.get().countDown()
                delay(250)
            }

            secretUrlPhase("rtmpUrl", "rtmpUrl", rtmpSentinel, "", src.flow(rtmpUrlPref)) {
                it.set(rtmpUrlPref, rtmpSentinel)
            }
            secretUrlPhase("srtUrl", "srtUrl", srtSentinel, "", src.flow(srtUrlPref)) {
                it.set(srtUrlPref, srtSentinel)
            }

            // whipToken / backupWebdavPassword: no public flow exposes them —
            // the PUT carries each secret, its guard sibling rides whole, and
            // no neighboring flow ever shows the submitted value.
            src.updateWhipToken("whip-token-never-publish")
            val whipPut = awaitBody("whipToken PUT") { it.contains("\"whipToken\":\"whip-token-never-publish\"") }
            assertTrue(whipPut.contains("\"whipUrl\":\"https://whip-sentinel.example/whip/session\""))
            delay(300)
            assertEquals("", src.flow(rtmpUrlPref).value)
            assertEquals("", src.flow(srtUrlPref).value)

            src.updateBackupWebdavPassword("dav-password-never-publish")
            val davPut = awaitBody("dav password PUT") { it.contains("\"backupWebdavPassword\":\"dav-password-never-publish\"") }
            assertTrue(davPut.contains("\"backupWebdavUsername\":\"dav-user-sentinel\""))
            delay(300)
            assertEquals("", src.flow(rtmpUrlPref).value)
            assertEquals("", src.flow(srtUrlPref).value)
            assertFalse(src.flow(rtmpUrlPref).value.contains("never-publish"))
            assertFalse(src.flow(srtUrlPref).value.contains("never-publish"))
            Unit
        } finally {
            parkPut.set(false)
            parkGets.set(false)
            putGate.get().countDown()
            getGate.get().countDown()
            holders.forEach { it.cancel() }
            beatKeeper.cancel()
            parent.cancel()
        }
    }

    /**
     * Every auth funnel rides `/api/auth/config` with the viewer pair
     * preserved: enabled and username PUT their sentinels (the password
     * fields stay omitted = keep), and the password rotation PUT carries the
     * plaintext once while the published auth settings keep the blank hash.
     */
    @Test
    fun `every auth write funnel rides the auth-config route with the viewer pair preserved`() =
        runBlocking {
            val parent = Job()
            val src = source(parent)
            val holder = launch { src.authSettings.collect() }
            try {
                withTimeout(30_000) { src.authSettings.first { it.enabled && it.username == "admin" } }
                delay(200)

                authConfigJson.set(authConfigFixtureJson())
                src.updateAuthEnabled(false)
                val enabledPut = awaitBody("auth enabled PUT") { it.contains("\"enabled\":false") }
                assertTrue(enabledPut.contains("\"viewerEnabled\":true"))
                assertTrue(enabledPut.contains("\"viewerUsername\":\"viewer\""))
                assertFalse(withTimeout(30_000) { src.authSettings.first { !it.enabled } }.enabled)

                authConfigJson.set(authConfigFixtureJson())
                src.updateAuthUsername("sentinel-admin")
                val usernamePut = awaitBody("auth username PUT") { it.contains("\"username\":\"sentinel-admin\"") }
                assertTrue(usernamePut.contains("\"viewerEnabled\":true"))
                assertFalse(usernamePut.contains("\"password\""))
                assertEquals(
                    "sentinel-admin",
                    withTimeout(30_000) { src.authSettings.first { it.username == "sentinel-admin" } }.username,
                )

                authConfigJson.set(authConfigFixtureJson())
                src.updateAuthPassword("sentinel-password")
                val passwordPut = awaitBody("auth password PUT") { it.contains("\"password\":\"sentinel-password\"") }
                assertTrue(passwordPut.contains("\"viewerEnabled\":true"))
                assertTrue(passwordPut.contains("\"viewerUsername\":\"viewer\""))
                // The rotation is admin-only (putAuthPassword): the current
                // admin username rides preserved and viewerPassword stays
                // null/omitted (= keep the stored viewer hash) — a
                // password↔viewerPassword swap would land the sentinel
                // under viewerPassword and fail both fragments.
                assertTrue(passwordPut.contains("\"username\":\"admin\""))
                assertFalse(passwordPut.contains("\"viewerPassword\""))
                delay(300)
                // The rotation rode the PUT; the published hash stays blank.
                assertEquals("", src.authSettings.value.passwordHash)
                assertFalse(src.authSettings.value.username.contains("sentinel-password"))
                Unit
            } finally {
                holder.cancel()
                parent.cancel()
            }
        }

    /**
     * The expiry flags are read, never written (issue #41): the published
     * settings carry what the device said for each account, and no auth
     * funnel's PUT names one — the server keeps the stored value for a flag
     * left out, whereas an echo would be the GET's copy, stale the moment a
     * dashboard flips the switch between the two requests.
     */
    @Test
    fun `auth writes never carry the expiry flags though the read maps them`() =
        runBlocking {
            val parent = Job()
            val src = source(parent)
            val holder = launch { src.authSettings.collect() }
            try {
                withTimeout(30_000) { src.authSettings.first { it.enabled && it.username == "admin" } }
                delay(200)

                authConfigJson.set(
                    authConfigFixtureJson().dropLast(1) + ",\"sessionsExpire\":false,\"viewerSessionsExpire\":true}",
                )
                src.updateAuthUsername("sentinel-admin")
                val put = awaitBody("auth username PUT") { it.contains("\"username\":\"sentinel-admin\"") }

                assertFalse(put.contains("\"sessionsExpire\""))
                assertFalse(put.contains("\"viewerSessionsExpire\""))
                val mapped = withTimeout(30_000) { src.authSettings.first { it.username == "sentinel-admin" } }
                assertEquals(false, mapped.sessionsExpire)
                assertEquals(true, mapped.viewerSessionsExpire)
                Unit
            } finally {
                holder.cancel()
                parent.cancel()
            }
        }

    /**
     * The no-carrier funnels (pinned flows, writes are no-ops) and the
     * empty-secret contract (`SecretUpdate.overwrites`): none of them fires
     * a write request, and the pinned flows never move.
     */
    @Test
    fun `no-carrier and empty-secret writes fire no write request`() = runBlocking {
        val parent = Job()
        val src = source(parent)
        try {
            withTimeout(30_000) { src.flow(jpegQualityPref).first { it == 88 } }
            val writesBefore = requests.count { it.startsWith("PUT") || it.startsWith("POST") }
            src.set(pushVapidSubjectPref, "vapid-subject-sentinel")
            src.set(resumeStreamsOnBootPref, true)
            src.set(fsiCameraResumePref, true)
            src.set(geotagEnabledPref, true)
            src.updateWhipToken("")
            src.updateBackupWebdavPassword("")
            delay(300)
            assertEquals(
                writesBefore,
                requests.count { it.startsWith("PUT") || it.startsWith("POST") },
            )
            assertEquals(pushVapidSubjectPref.default, src.flow(pushVapidSubjectPref).value)
            assertFalse(src.flow(resumeStreamsOnBootPref).value)
            assertFalse(src.flow(fsiCameraResumePref).value)
            assertFalse(src.flow(geotagEnabledPref).value)
            Unit
        } finally {
            parent.cancel()
        }
    }

    /**
     * Every viewer-local funnel flips THIS phone's store (seeded opposite,
     * then flipped through the source) and dials nothing — the device
     * document never carries these lanes.
     */
    @Test
    fun `every viewer-local write funnel flips the local store and dials nothing`() = runBlocking {
        val parent = Job()
        val src = source(parent)
        try {
            settingsStore.saveShowPreview(true)
            settingsStore.saveDynamicThemingEnabled(false)
            settingsStore.saveGridStyle(GridStyle.GRID_4X4)
            settingsStore.saveSelfTimer(SelfTimerMode.S10)
            settingsStore.saveSpiritLevelEnabled(true)
            settingsStore.saveHistogramEnabled(false)
            settingsStore.saveZebrasEnabled(true)
            settingsStore.savePeakingEnabled(false)
            assertEquals(true, awaitFlow(true, src.flow(showPreviewPref)))
            assertEquals(false, awaitFlow(false, src.flow(dynamicThemingEnabledPref)))
            assertEquals(GridStyle.GRID_4X4, awaitFlow(GridStyle.GRID_4X4, src.flow(gridStylePref)))
            assertEquals(SelfTimerMode.S10, awaitFlow(SelfTimerMode.S10, src.flow(selfTimerPref)))
            assertEquals(true, awaitFlow(true, src.flow(spiritLevelEnabledPref)))
            assertEquals(false, awaitFlow(false, src.flow(histogramEnabledPref)))
            assertEquals(true, awaitFlow(true, src.flow(zebrasEnabledPref)))
            assertEquals(false, awaitFlow(false, src.flow(peakingEnabledPref)))

            requests.clear()
            bodies.clear()
            src.set(showPreviewPref, false)
            assertEquals(false, awaitFlow(false, src.flow(showPreviewPref)))
            src.set(dynamicThemingEnabledPref, true)
            assertEquals(true, awaitFlow(true, src.flow(dynamicThemingEnabledPref)))
            src.updateGridStyle("GOLDEN_RATIO")
            assertEquals(GridStyle.GOLDEN_RATIO, awaitFlow(GridStyle.GOLDEN_RATIO, src.flow(gridStylePref)))
            src.updateSelfTimer("S3")
            assertEquals(SelfTimerMode.S3, awaitFlow(SelfTimerMode.S3, src.flow(selfTimerPref)))
            src.set(spiritLevelEnabledPref, false)
            assertEquals(false, awaitFlow(false, src.flow(spiritLevelEnabledPref)))
            src.set(histogramEnabledPref, true)
            assertEquals(true, awaitFlow(true, src.flow(histogramEnabledPref)))
            src.set(zebrasEnabledPref, false)
            assertEquals(false, awaitFlow(false, src.flow(zebrasEnabledPref)))
            src.set(peakingEnabledPref, true)
            assertEquals(true, awaitFlow(true, src.flow(peakingEnabledPref)))
            delay(200)
            assertTrue(
                "viewer-local writes must never dial a write; saw: $requests",
                requests.none { it.startsWith("PUT") || it.startsWith("POST") },
            )
            Unit
        } finally {
            parent.cancel()
        }
    }
}
