package com.raulshma.lenscast.companion.console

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
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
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
 * - the write-funnel table: EVERY `update*` funnel PUTs its sentinel under
 *   its own key with its same-type neighbor guarded (adjacent-swap pin),
 *   the write-only secrets ride the PUT but never publish, the auth funnels
 *   ride `/api/auth/config`, the no-carrier/empty-secret funnels dial
 *   nothing, and the viewer-local funnels flip only the local store.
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
        settingsStore = SettingsDataStore(RuntimeEnvironment.getApplication())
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
     * The maximal-projection document: EVERY streaming-projected field carries
     * a sentinel distinct from its wire/stateIn default AND from every other
     * same-type sentinel, so an adjacent same-type projection swap (preRoll↔
     * postRoll, quietHours start↔end, an rtmp↔srt URL, …) cannot pass by
     * coincidence. Booleans alternate strictly in source-file order (each
     * adjacent boolean pair differs); where a sentinel necessarily equals its
     * `stateIn` initial (an alternating pattern cannot differ from every
     * initial), the maximal test holds a collector on that flow and re-asserts
     * its settled `.value` after the beat has processed the document.
     * Ranges stay plausible minutes-of-day / percents / masks.
     */
    private fun maximalSettingsDocJson(): String {
        val streaming = StreamingSettings(
            port = 8911,
            webStreamingEnabled = false,
            jpegQuality = 83,
            // The doc's own showPreview must NOT leak into the viewer-local
            // lane (the maximal test seeds the local store differently).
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
        timeoutMs: Long = 5_000,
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
        timeoutMs: Long = 5_000,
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
        withTimeout(5_000) { flow.first { it == expected } }

    // ── the document poll + the device-side mapping ──

    @Test
    fun `the document poll lands and every device-side lane maps from the doc`() = runBlocking {
        val parent = Job()
        val src = source(parent)
        try {
            assertEquals(9100, awaitFlow(9100, src.streamingPort))
            assertEquals(88, awaitFlow(88, src.jpegQuality))
            assertEquals(true, awaitFlow(true, src.motionDetectionEnabled))
            assertEquals(61, awaitFlow(61, src.motionSensitivityPercent))
            assertEquals(true, awaitFlow(true, src.mlDetectionEnabled))
            assertEquals(72, awaitFlow(72, src.mlMinScorePercent))
            assertEquals(false, awaitFlow(false, src.mlIncludePerson))
            assertEquals(true, awaitFlow(true, src.tamperDetectionEnabled))
            assertEquals(true, awaitFlow(true, src.watchdogEnabled))
            assertEquals(9, awaitFlow(9, src.watchdogMaxRetries))
            assertEquals(true, awaitFlow(true, src.rtspEnabled))
            assertEquals(9554, awaitFlow(9554, src.rtspPort))
            assertEquals(false, awaitFlow(false, src.mdnsEnabled))
            assertEquals(true, awaitFlow(true, src.httpsEnabled))
            assertEquals(false, awaitFlow(false, src.keepAwakeEnabled))
            assertEquals(true, awaitFlow(true, src.soundDetectionEnabled))
            assertEquals(44, awaitFlow(44, src.soundThresholdPercent))
            assertEquals(8192, awaitFlow(8192, src.storageQuotaMb))
            assertEquals(true, awaitFlow(true, src.continuousRecording))
            assertEquals(22, awaitFlow(22, src.continuousSegmentMinutes))
            assertEquals(60, awaitFlow(60, src.hlsDvrSegments))
            assertEquals(true, awaitFlow(true, src.ecoIdleFpsEnabled))
            // The camera section maps through the shared mapper.
            val settings = withTimeout(5_000) { src.settings.first { it.iso == 1600 } }
            assertEquals(30, settings.frameRate)
            // The status lane mapped the live ranges (the shared mappers).
            assertEquals(
                100..1600,
                withTimeout(5_000) { src.availableIsoRange.first { it == 100..1600 } },
            )
            assertEquals(1f..6f, src.availableZoomRange.first().start..src.availableZoomRange.first().endInclusive)
            assertEquals(-6..6, src.availableExposureRange.first())
            // The redacted auth read mapped (its flow drives the same beat).
            val auth = withTimeout(5_000) { src.authSettings.first { it.enabled } }
            assertEquals("admin", auth.username)
            Unit
        } finally {
            parent.cancel()
        }
    }

    /**
     * The maximal read projection: the [maximalSettingsDocJson] document
     * lands and EVERY public flow of the source — all streaming-projected
     * lanes, the pinned no-carrier lanes, the camera/status/auth lanes and
     * the viewer-local lanes — reads its sentinel. The discriminating
     * sentinels await via [awaitFlow]; the boolean sentinels that equal
     * their `stateIn` initial are re-asserted from `.value` after a settle
     * delay while a holder collector keeps their projection subscribed
     * (otherwise their `first {}` would pass on the initial value before
     * the document's projection lands, and a swapped projection would
     * survive unseen).
     */
    @Test
    fun `every public flow maps its maximal sentinel field-for-field`() = runBlocking {
        docJson.set(maximalSettingsDocJson())
        statusJson.set(statusFixtureJson(rawCaptureSupported = false))
        val parent = Job()
        val src = source(parent)
        // The beat polls only while a document reader is subscribed.
        val beatKeeper = launch { src.settings.collect() }
        // Holders for the flows whose sentinel equals their stateIn initial:
        // subscription keeps their upstream projection live past the beat.
        val holders = listOf(
            launch { src.photoMaximizeQuality.collect() },
            launch { src.adaptiveEncodedBitrateEnabled.collect() },
            launch { src.rtspBasicAuthCompat.collect() },
            launch { src.rtmpEnabled.collect() },
            launch { src.srtEnabled.collect() },
            launch { src.streamAudioEnabled.collect() },
            launch { src.recordingAudioEnabled.collect() },
            launch { src.motionDetectionEnabled.collect() },
            launch { src.motionArmScheduleEnabled.collect() },
            launch { src.soundAdaptiveNoiseFloor.collect() },
            launch { src.soundClassificationEnabled.collect() },
            launch { src.mlDetectionEnabled.collect() },
            launch { src.mlIncludePerson.collect() },
            launch { src.mlIncludeVehicles.collect() },
            launch { src.tamperDetectionEnabled.collect() },
            launch { src.detectionNotificationsEnabled.collect() },
            launch { src.alertQuietHoursEnabled.collect() },
            launch { src.unifiedPushEnabled.collect() },
            launch { src.continuousRecording.collect() },
            launch { src.mjpegStaleReapEnabled.collect() },
        )
        try {
            assertTrue(src.canEdit)
            assertEquals(SettingsCapabilities.remote(canEdit = true), src.capabilities.value)
            assertFalse(src.isIgnoringBatteryOptimizations.value)

            // Photo capture (wire-carried; geotag is pinned no-carrier).
            assertEquals(81, awaitFlow(81, src.photoJpegQuality))
            assertEquals(false, awaitFlow(false, src.photoMaximizeQuality))
            assertEquals(true, awaitFlow(true, src.rawCaptureEnabled))
            assertEquals(PhotoAspectRatio.R4_3, awaitFlow(PhotoAspectRatio.R4_3, src.photoAspectRatio))
            assertEquals(PhotoResolution.MATCH_STREAM, awaitFlow(PhotoResolution.MATCH_STREAM, src.photoResolution))
            assertFalse(src.geotagEnabled.value)
            assertFalse(src.fsiCameraResume.value)
            assertFalse(src.resumeStreamsOnBoot.value)

            // Transport & outputs.
            assertEquals(8911, awaitFlow(8911, src.streamingPort))
            assertEquals(false, awaitFlow(false, src.webStreamingEnabled))
            assertEquals(83, awaitFlow(83, src.jpegQuality))
            assertEquals(true, awaitFlow(true, src.adaptiveBitrateEnabled))
            assertEquals(false, awaitFlow(false, src.adaptiveEncodedBitrateEnabled))
            assertEquals(7, awaitFlow(7, src.hlsDvrSegments))
            assertEquals(true, awaitFlow(true, src.ecoIdleFpsEnabled))
            assertEquals(false, awaitFlow(false, src.mdnsEnabled))
            assertEquals(true, awaitFlow(true, src.rtspEnabled))
            assertEquals(9654, awaitFlow(9654, src.rtspPort))
            assertEquals(false, awaitFlow(false, src.rtspBasicAuthCompat))
            assertEquals(RtspInputFormat.NV12, awaitFlow(RtspInputFormat.NV12, src.rtspInputFormat))
            assertEquals(true, awaitFlow(true, src.rtspSubStreamEnabled))
            assertEquals(false, awaitFlow(false, src.rtmpEnabled))
            assertEquals(
                "rtmps://rtmp-sentinel.example/live/key-rtmp",
                awaitFlow("rtmps://rtmp-sentinel.example/live/key-rtmp", src.rtmpUrl),
            )
            assertEquals(true, awaitFlow(true, src.whipEnabled))
            assertEquals(
                "https://whip-sentinel.example/whip/session",
                awaitFlow("https://whip-sentinel.example/whip/session", src.whipUrl),
            )
            assertEquals(
                "stun:stun-sentinel.example:3478",
                awaitFlow("stun:stun-sentinel.example:3478", src.whipStunServer),
            )
            assertEquals(false, awaitFlow(false, src.srtEnabled))
            assertEquals(
                "srt://srt-sentinel.example:9000?streamid=publish:sentinel",
                awaitFlow("srt://srt-sentinel.example:9000?streamid=publish:sentinel", src.srtUrl),
            )

            // Audio.
            assertEquals(true, awaitFlow(true, src.streamAudioEnabled))
            assertEquals(64, awaitFlow(64, src.streamAudioBitrateKbps))
            assertEquals(2, awaitFlow(2, src.streamAudioChannels))
            assertEquals(false, awaitFlow(false, src.streamAudioEchoCancellation))
            assertEquals(true, awaitFlow(true, src.recordingAudioEnabled))
            assertEquals(
                "mic-sentinel-device-7",
                awaitFlow("mic-sentinel-device-7", src.audioDeviceId),
            )

            // Detection & alerts.
            assertEquals(false, awaitFlow(false, src.motionDetectionEnabled))
            assertEquals(63, awaitFlow(63, src.motionSensitivityPercent))
            assertEquals(true, awaitFlow(true, src.motionRecordingEnabled))
            assertEquals(17, awaitFlow(17, src.motionPostRollSeconds))
            assertEquals(3, awaitFlow(3, src.motionPreRollSeconds))
            assertEquals(false, awaitFlow(false, src.motionArmScheduleEnabled))
            assertEquals(480, awaitFlow(480, src.motionArmStartMinute))
            assertEquals(1080, awaitFlow(1080, src.motionArmEndMinute))
            assertEquals(62, awaitFlow(62, src.motionArmDaysMask))
            assertEquals(31, awaitFlow(31, src.motionCooldownSeconds))
            assertEquals(true, awaitFlow(true, src.soundDetectionEnabled))
            assertEquals(47, awaitFlow(47, src.soundThresholdPercent))
            assertEquals(false, awaitFlow(false, src.soundAdaptiveNoiseFloor))
            assertEquals(true, awaitFlow(true, src.soundRecordingEnabled))
            assertEquals(19, awaitFlow(19, src.soundCooldownSeconds))
            assertEquals(false, awaitFlow(false, src.soundClassificationEnabled))
            assertEquals(77, awaitFlow(77, src.soundClassificationConfidencePercent))
            assertEquals(
                setOf("SpeechSentinel", "DogSentinel"),
                awaitFlow(setOf("SpeechSentinel", "DogSentinel"), src.soundClassificationAllowedClasses),
            )
            assertEquals(true, awaitFlow(true, src.soundTriggerEnabled))
            assertEquals(
                setOf("AlarmSentinel", "GlassSentinel"),
                awaitFlow(setOf("AlarmSentinel", "GlassSentinel"), src.soundTriggerClasses),
            )
            assertEquals(false, awaitFlow(false, src.mlDetectionEnabled))
            assertEquals(71, awaitFlow(71, src.mlMinScorePercent))
            assertEquals(true, awaitFlow(true, src.mlIncludePerson))
            assertEquals(false, awaitFlow(false, src.mlIncludePets))
            assertEquals(true, awaitFlow(true, src.mlIncludeVehicles))
            assertEquals(false, awaitFlow(false, src.tamperDetectionEnabled))
            assertEquals(true, awaitFlow(true, src.detectionNotificationsEnabled))
            assertEquals(false, awaitFlow(false, src.alertQuietHoursEnabled))
            assertEquals(120, awaitFlow(120, src.alertQuietHoursStartMinute))
            assertEquals(1320, awaitFlow(1320, src.alertQuietHoursEndMinute))
            assertEquals(true, awaitFlow(true, src.pushEnabled))
            assertEquals(false, awaitFlow(false, src.unifiedPushEnabled))
            assertEquals("", src.pushVapidSubject.value)
            assertEquals(
                DownloadedModelStore.State.Downloading(0.37f),
                awaitFlow(DownloadedModelStore.State.Downloading(0.37f), src.detectionModelState),
            )
            assertNull(src.audioModelState.value)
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
                withTimeout(5_000) { src.motionCounters.first { it != null } },
            )

            // Storage, recording, reliability, integrations.
            assertEquals(4097, awaitFlow(4097, src.storageQuotaMb))
            assertEquals(true, awaitFlow(true, src.mediaEncryptionEnabled))
            assertEquals(false, awaitFlow(false, src.continuousRecording))
            assertEquals(23, awaitFlow(23, src.continuousSegmentMinutes))
            assertEquals(true, awaitFlow(true, src.watchdogEnabled))
            assertEquals(false, awaitFlow(false, src.mjpegStaleReapEnabled))
            assertEquals(9, awaitFlow(9, src.watchdogMaxRetries))
            assertEquals(14, awaitFlow(14, src.watchdogCheckIntervalSeconds))
            assertEquals(true, awaitFlow(true, src.backupEnabled))
            assertEquals(false, awaitFlow(false, src.backupWifiOnly))
            assertEquals(
                "https://dav-sentinel.example/backups",
                awaitFlow("https://dav-sentinel.example/backups", src.backupWebdavUrl),
            )
            assertEquals(
                "dav-user-sentinel",
                awaitFlow("dav-user-sentinel", src.backupWebdavUsername),
            )
            assertEquals(true, awaitFlow(true, src.httpsEnabled))
            assertEquals(false, awaitFlow(false, src.keepAwakeEnabled))

            // The camera section maps through the shared mapper.
            val cameraSettings = withTimeout(5_000) { src.settings.first { it.iso == 1600 } }
            assertEquals(30, cameraSettings.frameRate)
            assertEquals(Resolution.UHD_4K, cameraSettings.resolution)

            // The status lane mapped the live ranges + the RAW verdict.
            assertEquals(100..1600, awaitFlow(100..1600, src.availableIsoRange))
            assertEquals(-6..6, awaitFlow(-6..6, src.availableExposureRange))
            val zoomRange = withTimeout(5_000) {
                src.availableZoomRange.first { it.start == 1f && it.endInclusive == 6f }
            }
            assertEquals(1f, zoomRange.start)
            assertEquals(6f, zoomRange.endInclusive)
            assertEquals(false, awaitFlow(false, src.isRawCaptureSupported))

            // The redacted auth read mapped field-for-field.
            val auth = withTimeout(5_000) { src.authSettings.first { it.username == "admin" } }
            assertTrue(auth.enabled)
            assertEquals("admin", auth.username)
            assertEquals("", auth.passwordHash)
            assertEquals("", auth.rtspDigestHa1)
            assertEquals("viewer", auth.viewerUsername)
            assertNull(auth.viewerPasswordHash)

            // Settle: every holder-backed projection has now necessarily
            // processed the landed document (several 50ms beats), so the
            // sentinel==initial booleans can be re-asserted from `.value`
            // without racing their `stateIn` initial.
            delay(300)
            assertEquals(false, src.photoMaximizeQuality.value)
            assertEquals(false, src.adaptiveEncodedBitrateEnabled.value)
            assertEquals(false, src.rtspBasicAuthCompat.value)
            assertEquals(false, src.rtmpEnabled.value)
            assertEquals(false, src.srtEnabled.value)
            assertEquals(true, src.streamAudioEnabled.value)
            assertEquals(true, src.recordingAudioEnabled.value)
            assertEquals(false, src.motionDetectionEnabled.value)
            assertEquals(false, src.motionArmScheduleEnabled.value)
            assertEquals(false, src.soundAdaptiveNoiseFloor.value)
            assertEquals(false, src.soundClassificationEnabled.value)
            assertEquals(false, src.mlDetectionEnabled.value)
            assertEquals(true, src.mlIncludePerson.value)
            assertEquals(true, src.mlIncludeVehicles.value)
            assertEquals(false, src.tamperDetectionEnabled.value)
            assertEquals(true, src.detectionNotificationsEnabled.value)
            assertEquals(false, src.alertQuietHoursEnabled.value)
            assertEquals(false, src.unifiedPushEnabled.value)
            assertEquals(false, src.continuousRecording.value)
            assertEquals(false, src.mjpegStaleReapEnabled.value)

            // Viewer-local lanes ride THIS phone's store (never the doc —
            // the doc above carries showPreview=false while the store seeds
            // true), and their update fns flip them there. The seeded
            // pattern alternates across adjacent booleans; the flip phase
            // is discriminating for every lane.
            settingsStore.saveShowPreview(true)
            settingsStore.saveDynamicThemingEnabled(false)
            settingsStore.saveGridStyle(GridStyle.GRID_4X4)
            settingsStore.saveSelfTimer(SelfTimerMode.S10)
            settingsStore.saveSpiritLevelEnabled(true)
            settingsStore.saveHistogramEnabled(false)
            settingsStore.saveZebrasEnabled(true)
            settingsStore.savePeakingEnabled(false)
            assertEquals(true, awaitFlow(true, src.showPreview))
            assertEquals(false, awaitFlow(false, src.dynamicThemingEnabled))
            assertEquals(GridStyle.GRID_4X4, awaitFlow(GridStyle.GRID_4X4, src.gridStyle))
            assertEquals(SelfTimerMode.S10, awaitFlow(SelfTimerMode.S10, src.selfTimer))
            assertEquals(true, awaitFlow(true, src.spiritLevelEnabled))
            assertEquals(false, awaitFlow(false, src.histogramEnabled))
            assertEquals(true, awaitFlow(true, src.zebrasEnabled))
            assertEquals(false, awaitFlow(false, src.peakingEnabled))

            src.updateShowPreview(false)
            src.updateDynamicThemingEnabled(true)
            src.updateGridStyle("GOLDEN_RATIO")
            src.updateSelfTimer("S3")
            src.updateSpiritLevelEnabled(false)
            src.updateHistogramEnabled(true)
            src.updateZebrasEnabled(false)
            src.updatePeakingEnabled(true)
            assertEquals(false, awaitFlow(false, src.showPreview))
            assertEquals(true, awaitFlow(true, src.dynamicThemingEnabled))
            assertEquals(GridStyle.GOLDEN_RATIO, awaitFlow(GridStyle.GOLDEN_RATIO, src.gridStyle))
            assertEquals(SelfTimerMode.S3, awaitFlow(SelfTimerMode.S3, src.selfTimer))
            assertEquals(false, awaitFlow(false, src.spiritLevelEnabled))
            assertEquals(true, awaitFlow(true, src.histogramEnabled))
            assertEquals(false, awaitFlow(false, src.zebrasEnabled))
            assertEquals(true, awaitFlow(true, src.peakingEnabled))
            Unit
        } finally {
            holders.forEach { it.cancel() }
            beatKeeper.cancel()
            parent.cancel()
        }
    }

    @Test
    fun `a streaming write GET-merge-PUTs the whole section and adopts the merged answer`() =
        runBlocking {
            val parent = Job()
            val src = source(parent)
            try {
                withTimeout(5_000) { src.jpegQuality.first { it == 88 } }
                src.updateMotionDetectionEnabled(false)
                val put = awaitBody("settings PUT") { it.contains("\"port\":9100") }
                // The edited field rode the fresh document's siblings — a
                // wholesale section, not a hand-built partial.
                assertTrue(put.contains("\"jpegQuality\":88"))
                assertTrue(put.contains("\"motionDetectionEnabled\":false"))
                assertTrue(put.contains("\"mlMinScorePercent\":72"))
                // The merged doc became confirmed state without waiting a beat.
                assertFalse(withTimeout(5_000) { src.motionDetectionEnabled.first { !it } })
                // The device kept the write: a subsequent GET reads it back —
                // persistence, not just this write's own adoption.
                assertFalse(readBackClient().getSettings().streaming.motionDetectionEnabled)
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
                withTimeout(5_000) { src.settings.first { it.iso == 1600 } }
                src.updateQuickSetting(QuickSettingType.ISO, "3200")
                val put = awaitBody("camera-section PUT") { it.contains("\"camera\"") }
                assertTrue(put.contains("\"iso\":3200"))
                assertTrue(put.contains("\"resolution\":\"UHD_4K\""))
                // The streaming section is null on the update (omitted from
                // the wire) — the device's streaming config is untouched.
                assertFalse(put.contains("\"streaming\""))
                assertEquals(
                    3200,
                    withTimeout(5_000) { src.settings.first { it.iso == 3200 } }.iso,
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
            withTimeout(5_000) { src.settings.first { it.iso == 1600 } }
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
            withTimeout(5_000) { src.settings.first { it.iso == 1600 } }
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
            withTimeout(5_000) { src.jpegQuality.first { it == 88 } }
            assertFalse(src.canEdit)
            src.updateMotionDetectionEnabled(false)
            src.updateJpegQuality(10)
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
            assertFalse(withTimeout(5_000) { src.dynamicThemingEnabled.first { !it } })
            assertTrue(withTimeout(5_000) { src.peakingEnabled.first { it } })
            assertTrue(requests.isEmpty())
            // Their writes flip the local store and dial nothing.
            requests.clear()
            src.updateDynamicThemingEnabled(true)
            src.updatePeakingEnabled(false)
            src.updateShowPreview(false)
            src.updateGridStyle("GRID_3X3")
            withTimeout(5_000) { src.dynamicThemingEnabled.first { it } }
            withTimeout(5_000) { src.peakingEnabled.first { !it } }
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
            withTimeout(5_000) { src.jpegQuality.first { it == 88 } }
            // Serve motion OFF first, so the final assertion cannot pass
            // merely because the document already carried it enabled.
            docJson.set(
                settingsDocJson().replace(
                    "\"motionDetectionEnabled\":true",
                    "\"motionDetectionEnabled\":false",
                ),
            )
            withTimeout(5_000) { src.motionDetectionEnabled.first { !it } }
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
            src.updateMotionDetectionEnabled(true)
            // The attempted write really left, carrying the edit (and its 403
            // answer is what the gate is withholding below).
            awaitBody("settings PUT with the edit") {
                it.contains("\"motionDetectionEnabled\":true")
            }
            // The optimistic echo renders while the write is in flight —
            // gated, so this observation cannot race the 403's arrival.
            assertTrue(withTimeout(5_000) { src.motionDetectionEnabled.first { it } })
            release403.countDown()
            // Only the failure handling — the catch dropping the failed edit
            // from the optimistic overlay and re-reading the device — can
            // publish motion=false again: while the edit is pending, the
            // overlay renders true no matter how many polls land.
            assertFalse(withTimeout(5_000) { src.motionDetectionEnabled.first { !it } })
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
            withTimeout(5_000) { src.jpegQuality.first { it == 88 } }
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
                withTimeout(5_000) {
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
            withTimeout(5_000) { src.jpegQuality.first { it == 88 } }
            delay(200)
            assertTrue(
                "the document beat must not poll the stats route; saw: $requests",
                requests.none { it.startsWith("GET /api/detection/stats") },
            )
            // Subscribing is what starts it, and the counters land field for field.
            val landed = withTimeout(5_000) { src.motionCounters.first { it != null } }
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
                val landed = withTimeout(5_000) { src.motionCounters.first { it != null } }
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
                assertNull(withTimeout(5_000) { src.motionCounters.first { it == null } })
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
            assertEquals(8080, src.streamingPort.first())
            assertEquals(70, src.jpegQuality.first())
            assertNull(src.authSettings.first().takeIf { it.enabled })
            src.updateMotionDetectionEnabled(true)
            src.updateJpegQuality(10)
            src.resetToDefaults()
            src.updateDynamicThemingEnabled(true) // viewer-local: still works
            withTimeout(5_000) { src.dynamicThemingEnabled.first { it } }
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
            withTimeout(5_000) { src.authSettings.first { it.enabled } }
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
            withTimeout(5_000) { src.authSettings.first { it.username == "newadmin" } }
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
            withTimeout(5_000) { src.settings.first { it.iso == 1600 } }
            // The device stores a manual focus distance…
            docJson.set(settingsDocJson().replace("\"iso\":1600", "\"iso\":1600,\"focusDistance\":5.5"))
            withTimeout(5_000) { src.settings.first { it.focusDistance == 5.5f } }
            // …and a null update must CLEAR it: the key rides as an explicit
            // JSON null — the server merges a section at the sent-key level,
            // so an omitted key would keep the stored distance — while the
            // untouched camera siblings travel whole.
            src.updateFocusDistance(null)
            val put = awaitBody("focus-distance clear PUT") { it.contains("\"focusDistance\":null") }
            assertTrue(put.contains("\"iso\":1600"))
            assertTrue(put.contains("\"frameRate\":30"))
            // The device accepted: its next GET answers the cleared distance,
            // and the confirmed document adopted it.
            docJson.set(docJson.get().replace("\"focusDistance\":5.5", "\"focusDistance\":null"))
            assertNull(withTimeout(5_000) { src.settings.first { it.focusDistance == null } }.focusDistance)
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
            assertEquals(PhotoResolution.MAX, src.photoResolution.value)
            assertEquals(PhotoAspectRatio.R16_9, src.photoAspectRatio.value)
            // No answer yet makes no unsupported claim…
            assertTrue(src.isRawCaptureSupported.value)

            // …the status answer does when the camera says so…
            statusJson.set(statusFixtureJson(rawCaptureSupported = false))
            awaitFlow(expected = false, flow = src.isRawCaptureSupported)

            // …and neither does a device on firmware that predates the field.
            statusJson.set(statusFixtureJson(rawCaptureSupported = null))
            awaitFlow(expected = true, flow = src.isRawCaptureSupported)

            src.updatePhotoResolution(PhotoResolution.MATCH_STREAM)
            src.updatePhotoAspectRatio(PhotoAspectRatio.R4_3)
            src.updatePhotoJpegQuality(96)
            src.updatePhotoMaximizeQuality(true)
            src.updateRawCaptureEnabled(true)

            awaitBody("photo capture PUTs") { it.contains("\"rawCaptureEnabled\":true") }
            // One wait covers the readback: the five knobs ride one document.
            withTimeout(5_000) {
                combine(
                    src.photoResolution,
                    src.photoAspectRatio,
                    src.photoJpegQuality,
                    src.photoMaximizeQuality,
                    src.rawCaptureEnabled,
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

    // ── The write-funnel table: every update* fn in RemoteSettingsSource ──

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
     * Every `putStreaming` funnel (79): each update PUTs its sentinel under
     * its own key, leaves the guard neighbor at its current document value,
     * and the flow adopts the sentinel. The four write-only secrets
     * (rtmpUrl/srtUrl/whipToken/backupWebdavPassword) assert the PUT + guard
     * here and carry empty flow checks — their publication redaction is
     * pinned deterministically in the secret test below (a flow must NEVER
     * show their sentinels, so "adopts the sentinel" is the wrong check).
     * Holder collectors keep the boolean/enum projections whose sentinel
     * equals their `stateIn` initial live and settled at the maximal value
     * before their row runs (the maximal read test's discipline), so an
     * `awaitFlow(sentinel)` cannot pass on the initial value unseen.
     */
    @Test
    fun `every streaming write funnel PUTs its sentinel under its own key and leaves its neighbor`() =
        runBlocking {
            docJson.set(maximalSettingsDocJson())
            val parent = Job()
            val src = source(parent)
            val beatKeeper = launch { src.settings.collect() }
            val holders = listOf(
                launch { src.webStreamingEnabled.collect() },
                launch { src.adaptiveBitrateEnabled.collect() },
                launch { src.rtspSubStreamEnabled.collect() },
                launch { src.ecoIdleFpsEnabled.collect() },
                launch { src.mdnsEnabled.collect() },
                launch { src.rtspEnabled.collect() },
                launch { src.whipEnabled.collect() },
                launch { src.streamAudioEchoCancellation.collect() },
                launch { src.motionRecordingEnabled.collect() },
                launch { src.soundDetectionEnabled.collect() },
                launch { src.soundRecordingEnabled.collect() },
                launch { src.soundTriggerEnabled.collect() },
                launch { src.mlIncludePets.collect() },
                launch { src.pushEnabled.collect() },
                launch { src.mediaEncryptionEnabled.collect() },
                launch { src.watchdogEnabled.collect() },
                launch { src.backupEnabled.collect() },
                launch { src.backupWifiOnly.collect() },
                launch { src.httpsEnabled.collect() },
                launch { src.keepAwakeEnabled.collect() },
                launch { src.rawCaptureEnabled.collect() },
                launch { src.photoAspectRatio.collect() },
                launch { src.photoResolution.collect() },
            )
            try {
                // The maximal document has settled on every held projection.
                assertEquals(83, awaitFlow(83, src.jpegQuality))
                delay(300)

                val rows = listOf(
                    WriteRow("updateStreamingPort", "\"port\":8977", "\"jpegQuality\":83", { it.updateStreamingPort(8977) }) { s -> assertEquals(8977, awaitFlow(8977, s.streamingPort)) },
                    WriteRow("updateWebStreamingEnabled", "\"webStreamingEnabled\":true", "\"mdnsEnabled\":false", { it.updateWebStreamingEnabled(true) }) { s -> assertEquals(true, awaitFlow(true, s.webStreamingEnabled)) },
                    WriteRow("updateJpegQuality", "\"jpegQuality\":91", "\"port\":8977", { it.updateJpegQuality(91) }) { s -> assertEquals(91, awaitFlow(91, s.jpegQuality)) },
                    WriteRow("updateAdaptiveBitrateEnabled", "\"adaptiveBitrateEnabled\":false", "\"adaptiveEncodedBitrateEnabled\":false", { it.updateAdaptiveBitrateEnabled(false) }) { s -> assertEquals(false, awaitFlow(false, s.adaptiveBitrateEnabled)) },
                    WriteRow("updateAdaptiveEncodedBitrateEnabled", "\"adaptiveEncodedBitrateEnabled\":true", "\"adaptiveBitrateEnabled\":false", { it.updateAdaptiveEncodedBitrateEnabled(true) }) { s -> assertEquals(true, awaitFlow(true, s.adaptiveEncodedBitrateEnabled)) },
                    WriteRow("updateRtspSubStreamEnabled", "\"rtspSubStreamEnabled\":false", "\"adaptiveEncodedBitrateEnabled\":true", { it.updateRtspSubStreamEnabled(false) }) { s -> assertEquals(false, awaitFlow(false, s.rtspSubStreamEnabled)) },
                    WriteRow("updateHlsDvrSegments", "\"hlsDvrSegments\":11", "\"continuousSegmentMinutes\":23", { it.updateHlsDvrSegments(11) }) { s -> assertEquals(11, awaitFlow(11, s.hlsDvrSegments)) },
                    WriteRow("updateEcoIdleFpsEnabled", "\"ecoIdleFpsEnabled\":false", "\"mdnsEnabled\":false", { it.updateEcoIdleFpsEnabled(false) }) { s -> assertEquals(false, awaitFlow(false, s.ecoIdleFpsEnabled)) },
                    WriteRow("updateMdnsEnabled", "\"mdnsEnabled\":true", "\"webStreamingEnabled\":true", { it.updateMdnsEnabled(true) }) { s -> assertEquals(true, awaitFlow(true, s.mdnsEnabled)) },
                    WriteRow("updateRtspEnabled", "\"rtspEnabled\":false", "\"rtspBasicAuthCompat\":false", { it.updateRtspEnabled(false) }) { s -> assertEquals(false, awaitFlow(false, s.rtspEnabled)) },
                    WriteRow("updateRtspPort", "\"rtspPort\":8678", "\"port\":8977", { it.updateRtspPort(8678) }) { s -> assertEquals(8678, awaitFlow(8678, s.rtspPort)) },
                    WriteRow("updateRtspBasicAuthCompat", "\"rtspBasicAuthCompat\":true", "\"rtspEnabled\":false", { it.updateRtspBasicAuthCompat(true) }) { s -> assertEquals(true, awaitFlow(true, s.rtspBasicAuthCompat)) },
                    WriteRow("updateRtspInputFormat", "\"rtspInputFormat\":\"I420\"", "\"rtmpUrl\":\"rtmps://rtmp-sentinel.example/live/key-rtmp\"", { it.updateRtspInputFormat("I420") }) { s -> assertEquals(RtspInputFormat.I420, awaitFlow(RtspInputFormat.I420, s.rtspInputFormat)) },
                    WriteRow("updateRtmpEnabled", "\"rtmpEnabled\":true", "\"srtEnabled\":false", { it.updateRtmpEnabled(true) }) { s -> assertEquals(true, awaitFlow(true, s.rtmpEnabled)) },
                    // Write-only secret: PUT + guard here; publication pin in the secret test.
                    WriteRow("updateRtmpUrl", "\"rtmpUrl\":\"rtmps://write-sentinel.example/live/w\"", "\"srtUrl\":\"srt://srt-sentinel.example:9000?streamid=publish:sentinel\"", { it.updateRtmpUrl("rtmps://write-sentinel.example/live/w") }) {},
                    WriteRow("updateWhipEnabled", "\"whipEnabled\":false", "\"rtmpEnabled\":true", { it.updateWhipEnabled(false) }) { s -> assertEquals(false, awaitFlow(false, s.whipEnabled)) },
                    WriteRow("updateWhipUrl", "\"whipUrl\":\"https://whip-write.example/session2\"", "\"whipStunServer\":\"stun:stun-sentinel.example:3478\"", { it.updateWhipUrl("https://whip-write.example/session2") }) { s -> assertEquals("https://whip-write.example/session2", awaitFlow("https://whip-write.example/session2", s.whipUrl)) },
                    WriteRow("updateWhipToken", "\"whipToken\":\"whip-token-write-sentinel\"", "\"whipUrl\":\"https://whip-write.example/session2\"", { it.updateWhipToken("whip-token-write-sentinel") }) {},
                    WriteRow("updateWhipStunServer", "\"whipStunServer\":\"stun:stun-write.example:3479\"", "\"whipToken\":\"whip-token-write-sentinel\"", { it.updateWhipStunServer("stun:stun-write.example:3479") }) { s -> assertEquals("stun:stun-write.example:3479", awaitFlow("stun:stun-write.example:3479", s.whipStunServer)) },
                    WriteRow("updateSrtEnabled", "\"srtEnabled\":true", "\"whipEnabled\":false", { it.updateSrtEnabled(true) }) { s -> assertEquals(true, awaitFlow(true, s.srtEnabled)) },
                    WriteRow("updateSrtUrl", "\"srtUrl\":\"srt://srt-write.example:9001?streamid=publish:w\"", "\"rtmpUrl\":\"rtmps://write-sentinel.example/live/w\"", { it.updateSrtUrl("srt://srt-write.example:9001?streamid=publish:w") }) {},
                    WriteRow("updateStreamAudioEnabled", "\"streamAudioEnabled\":false", "\"recordingAudioEnabled\":true", { it.updateStreamAudioEnabled(false) }) { s -> assertEquals(false, awaitFlow(false, s.streamAudioEnabled)) },
                    WriteRow("updateStreamAudioBitrateKbps", "\"streamAudioBitrateKbps\":96", "\"streamAudioChannels\":2", { it.updateStreamAudioBitrateKbps(96) }) { s -> assertEquals(96, awaitFlow(96, s.streamAudioBitrateKbps)) },
                    WriteRow("updateStreamAudioChannels", "\"streamAudioChannels\":4", "\"streamAudioBitrateKbps\":96", { it.updateStreamAudioChannels(4) }) { s -> assertEquals(4, awaitFlow(4, s.streamAudioChannels)) },
                    WriteRow("updateStreamAudioEchoCancellation", "\"streamAudioEchoCancellation\":true", "\"streamAudioEnabled\":false", { it.updateStreamAudioEchoCancellation(true) }) { s -> assertEquals(true, awaitFlow(true, s.streamAudioEchoCancellation)) },
                    WriteRow("updateRecordingAudioEnabled", "\"recordingAudioEnabled\":false", "\"streamAudioEchoCancellation\":true", { it.updateRecordingAudioEnabled(false) }) { s -> assertEquals(false, awaitFlow(false, s.recordingAudioEnabled)) },
                    WriteRow("updateAudioDeviceId", "\"audioDeviceId\":\"mic-write-device-9\"", "\"whipStunServer\":\"stun:stun-write.example:3479\"", { it.updateAudioDeviceId("mic-write-device-9") }) { s -> assertEquals("mic-write-device-9", awaitFlow("mic-write-device-9", s.audioDeviceId)) },
                    WriteRow("updateMotionDetectionEnabled", "\"motionDetectionEnabled\":true", "\"motionRecordingEnabled\":true", { it.updateMotionDetectionEnabled(true) }) { s -> assertEquals(true, awaitFlow(true, s.motionDetectionEnabled)) },
                    WriteRow("updateMotionSensitivity", "\"motionSensitivityPercent\":37", "\"soundThresholdPercent\":47", { it.updateMotionSensitivity(37) }) { s -> assertEquals(37, awaitFlow(37, s.motionSensitivityPercent)) },
                    WriteRow("updateMotionRecordingEnabled", "\"motionRecordingEnabled\":false", "\"motionDetectionEnabled\":true", { it.updateMotionRecordingEnabled(false) }) { s -> assertEquals(false, awaitFlow(false, s.motionRecordingEnabled)) },
                    WriteRow("updateMotionPostRollSeconds", "\"motionPostRollSeconds\":29", "\"motionPreRollSeconds\":3", { it.updateMotionPostRollSeconds(29) }) { s -> assertEquals(29, awaitFlow(29, s.motionPostRollSeconds)) },
                    WriteRow("updateMotionPreRollSeconds", "\"motionPreRollSeconds\":8", "\"motionPostRollSeconds\":29", { it.updateMotionPreRollSeconds(8) }) { s -> assertEquals(8, awaitFlow(8, s.motionPreRollSeconds)) },
                    WriteRow("updateMotionArmScheduleEnabled", "\"motionArmScheduleEnabled\":true", "\"soundDetectionEnabled\":true", { it.updateMotionArmScheduleEnabled(true) }) { s -> assertEquals(true, awaitFlow(true, s.motionArmScheduleEnabled)) },
                    WriteRow("updateMotionArmStartMinute", "\"motionArmStartMinute\":541", "\"motionArmEndMinute\":1080", { it.updateMotionArmStartMinute(541) }) { s -> assertEquals(541, awaitFlow(541, s.motionArmStartMinute)) },
                    WriteRow("updateMotionArmEndMinute", "\"motionArmEndMinute\":1199", "\"motionArmStartMinute\":541", { it.updateMotionArmEndMinute(1199) }) { s -> assertEquals(1199, awaitFlow(1199, s.motionArmEndMinute)) },
                    WriteRow("updateMotionArmDaysMask", "\"motionArmDaysMask\":85", "\"alertQuietHoursStartMinute\":120", { it.updateMotionArmDaysMask(85) }) { s -> assertEquals(85, awaitFlow(85, s.motionArmDaysMask)) },
                    WriteRow("updateMotionCooldownSeconds", "\"motionCooldownSeconds\":43", "\"soundCooldownSeconds\":19", { it.updateMotionCooldownSeconds(43) }) { s -> assertEquals(43, awaitFlow(43, s.motionCooldownSeconds)) },
                    WriteRow("updateSoundDetectionEnabled", "\"soundDetectionEnabled\":false", "\"soundAdaptiveNoiseFloor\":false", { it.updateSoundDetectionEnabled(false) }) { s -> assertEquals(false, awaitFlow(false, s.soundDetectionEnabled)) },
                    WriteRow("updateSoundThresholdPercent", "\"soundThresholdPercent\":58", "\"motionSensitivityPercent\":37", { it.updateSoundThresholdPercent(58) }) { s -> assertEquals(58, awaitFlow(58, s.soundThresholdPercent)) },
                    WriteRow("updateSoundAdaptiveNoiseFloor", "\"soundAdaptiveNoiseFloor\":true", "\"soundDetectionEnabled\":false", { it.updateSoundAdaptiveNoiseFloor(true) }) { s -> assertEquals(true, awaitFlow(true, s.soundAdaptiveNoiseFloor)) },
                    WriteRow("updateSoundRecordingEnabled", "\"soundRecordingEnabled\":false", "\"soundAdaptiveNoiseFloor\":true", { it.updateSoundRecordingEnabled(false) }) { s -> assertEquals(false, awaitFlow(false, s.soundRecordingEnabled)) },
                    WriteRow("updateSoundCooldownSeconds", "\"soundCooldownSeconds\":26", "\"motionCooldownSeconds\":43", { it.updateSoundCooldownSeconds(26) }) { s -> assertEquals(26, awaitFlow(26, s.soundCooldownSeconds)) },
                    WriteRow("updateSoundClassificationEnabled", "\"soundClassificationEnabled\":true", "\"soundTriggerEnabled\":true", { it.updateSoundClassificationEnabled(true) }) { s -> assertEquals(true, awaitFlow(true, s.soundClassificationEnabled)) },
                    WriteRow("updateSoundClassificationConfidencePercent", "\"soundClassificationConfidencePercent\":66", "\"mlMinScorePercent\":71", { it.updateSoundClassificationConfidencePercent(66) }) { s -> assertEquals(66, awaitFlow(66, s.soundClassificationConfidencePercent)) },
                    WriteRow("updateSoundClassificationAllowedClasses", "\"soundClassificationAllowedClasses\":[\"CatWriteSentinel\",\"BirdWriteSentinel\"]", "\"soundTriggerClasses\":[\"AlarmSentinel\",\"GlassSentinel\"]", { it.updateSoundClassificationAllowedClasses(linkedSetOf("CatWriteSentinel", "BirdWriteSentinel")) }) { s -> assertEquals(setOf("CatWriteSentinel", "BirdWriteSentinel"), awaitFlow(setOf("CatWriteSentinel", "BirdWriteSentinel"), s.soundClassificationAllowedClasses)) },
                    WriteRow("updateSoundTriggerEnabled", "\"soundTriggerEnabled\":false", "\"soundClassificationEnabled\":true", { it.updateSoundTriggerEnabled(false) }) { s -> assertEquals(false, awaitFlow(false, s.soundTriggerEnabled)) },
                    WriteRow("updateSoundTriggerClasses", "\"soundTriggerClasses\":[\"SirenWriteSentinel\",\"GlassWriteSentinel\"]", "\"soundClassificationAllowedClasses\":[\"CatWriteSentinel\",\"BirdWriteSentinel\"]", { it.updateSoundTriggerClasses(linkedSetOf("SirenWriteSentinel", "GlassWriteSentinel")) }) { s -> assertEquals(setOf("SirenWriteSentinel", "GlassWriteSentinel"), awaitFlow(setOf("SirenWriteSentinel", "GlassWriteSentinel"), s.soundTriggerClasses)) },
                    WriteRow("updateMlDetectionEnabled", "\"mlDetectionEnabled\":true", "\"tamperDetectionEnabled\":false", { it.updateMlDetectionEnabled(true) }) { s -> assertEquals(true, awaitFlow(true, s.mlDetectionEnabled)) },
                    WriteRow("updateMlMinScorePercent", "\"mlMinScorePercent\":54", "\"motionSensitivityPercent\":37", { it.updateMlMinScorePercent(54) }) { s -> assertEquals(54, awaitFlow(54, s.mlMinScorePercent)) },
                    WriteRow("updateMlIncludePerson", "\"mlIncludePerson\":false", "\"mlIncludePets\":false", { it.updateMlIncludePerson(false) }) { s -> assertEquals(false, awaitFlow(false, s.mlIncludePerson)) },
                    WriteRow("updateMlIncludePets", "\"mlIncludePets\":true", "\"mlIncludePerson\":false", { it.updateMlIncludePets(true) }) { s -> assertEquals(true, awaitFlow(true, s.mlIncludePets)) },
                    WriteRow("updateMlIncludeVehicles", "\"mlIncludeVehicles\":false", "\"mlIncludePets\":true", { it.updateMlIncludeVehicles(false) }) { s -> assertEquals(false, awaitFlow(false, s.mlIncludeVehicles)) },
                    WriteRow("updateTamperDetectionEnabled", "\"tamperDetectionEnabled\":true", "\"detectionNotificationsEnabled\":true", { it.updateTamperDetectionEnabled(true) }) { s -> assertEquals(true, awaitFlow(true, s.tamperDetectionEnabled)) },
                    WriteRow("updateDetectionNotificationsEnabled", "\"detectionNotificationsEnabled\":false", "\"tamperDetectionEnabled\":true", { it.updateDetectionNotificationsEnabled(false) }) { s -> assertEquals(false, awaitFlow(false, s.detectionNotificationsEnabled)) },
                    WriteRow("updateAlertQuietHoursEnabled", "\"alertQuietHoursEnabled\":true", "\"pushEnabled\":true", { it.updateAlertQuietHoursEnabled(true) }) { s -> assertEquals(true, awaitFlow(true, s.alertQuietHoursEnabled)) },
                    WriteRow("updateAlertQuietHoursStartMinute", "\"alertQuietHoursStartMinute\":222", "\"alertQuietHoursEndMinute\":1320", { it.updateAlertQuietHoursStartMinute(222) }) { s -> assertEquals(222, awaitFlow(222, s.alertQuietHoursStartMinute)) },
                    WriteRow("updateAlertQuietHoursEndMinute", "\"alertQuietHoursEndMinute\":333", "\"alertQuietHoursStartMinute\":222", { it.updateAlertQuietHoursEndMinute(333) }) { s -> assertEquals(333, awaitFlow(333, s.alertQuietHoursEndMinute)) },
                    WriteRow("updatePushEnabled", "\"pushEnabled\":false", "\"unifiedPushEnabled\":false", { it.updatePushEnabled(false) }) { s -> assertEquals(false, awaitFlow(false, s.pushEnabled)) },
                    WriteRow("updateUnifiedPushEnabled", "\"unifiedPushEnabled\":true", "\"pushEnabled\":false", { it.updateUnifiedPushEnabled(true) }) { s -> assertEquals(true, awaitFlow(true, s.unifiedPushEnabled)) },
                    WriteRow("updateStorageQuotaMb", "\"storageQuotaMb\":6001", "\"watchdogMaxRetries\":9", { it.updateStorageQuotaMb(6001) }) { s -> assertEquals(6001, awaitFlow(6001, s.storageQuotaMb)) },
                    WriteRow("updateMediaEncryptionEnabled", "\"mediaEncryptionEnabled\":false", "\"backupEnabled\":true", { it.updateMediaEncryptionEnabled(false) }) { s -> assertEquals(false, awaitFlow(false, s.mediaEncryptionEnabled)) },
                    WriteRow("updateContinuousRecording", "\"continuousRecording\":true", "\"mediaEncryptionEnabled\":false", { it.updateContinuousRecording(true) }) { s -> assertEquals(true, awaitFlow(true, s.continuousRecording)) },
                    WriteRow("updateContinuousSegmentMinutes", "\"continuousSegmentMinutes\":31", "\"hlsDvrSegments\":11", { it.updateContinuousSegmentMinutes(31) }) { s -> assertEquals(31, awaitFlow(31, s.continuousSegmentMinutes)) },
                    WriteRow("updateWatchdogEnabled", "\"watchdogEnabled\":false", "\"mjpegStaleReapEnabled\":false", { it.updateWatchdogEnabled(false) }) { s -> assertEquals(false, awaitFlow(false, s.watchdogEnabled)) },
                    WriteRow("updateMjpegStaleReapEnabled", "\"mjpegStaleReapEnabled\":true", "\"watchdogEnabled\":false", { it.updateMjpegStaleReapEnabled(true) }) { s -> assertEquals(true, awaitFlow(true, s.mjpegStaleReapEnabled)) },
                    WriteRow("updateWatchdogMaxRetries", "\"watchdogMaxRetries\":13", "\"watchdogCheckIntervalSeconds\":14", { it.updateWatchdogMaxRetries(13) }) { s -> assertEquals(13, awaitFlow(13, s.watchdogMaxRetries)) },
                    WriteRow("updateWatchdogCheckIntervalSeconds", "\"watchdogCheckIntervalSeconds\":21", "\"watchdogMaxRetries\":13", { it.updateWatchdogCheckIntervalSeconds(21) }) { s -> assertEquals(21, awaitFlow(21, s.watchdogCheckIntervalSeconds)) },
                    WriteRow("updateBackupEnabled", "\"backupEnabled\":false", "\"backupWifiOnly\":false", { it.updateBackupEnabled(false) }) { s -> assertEquals(false, awaitFlow(false, s.backupEnabled)) },
                    WriteRow("updateBackupWifiOnly", "\"backupWifiOnly\":true", "\"backupEnabled\":false", { it.updateBackupWifiOnly(true) }) { s -> assertEquals(true, awaitFlow(true, s.backupWifiOnly)) },
                    WriteRow("updateBackupWebdavUrl", "\"backupWebdavUrl\":\"https://dav-write.example/vault\"", "\"backupWebdavUsername\":\"dav-user-sentinel\"", { it.updateBackupWebdavUrl("https://dav-write.example/vault") }) { s -> assertEquals("https://dav-write.example/vault", awaitFlow("https://dav-write.example/vault", s.backupWebdavUrl)) },
                    WriteRow("updateBackupWebdavUsername", "\"backupWebdavUsername\":\"dav-write-user\"", "\"backupWebdavUrl\":\"https://dav-write.example/vault\"", { it.updateBackupWebdavUsername("dav-write-user") }) { s -> assertEquals("dav-write-user", awaitFlow("dav-write-user", s.backupWebdavUsername)) },
                    WriteRow("updateBackupWebdavPassword", "\"backupWebdavPassword\":\"dav-password-write-sentinel\"", "\"backupWebdavUsername\":\"dav-write-user\"", { it.updateBackupWebdavPassword("dav-password-write-sentinel") }) {},
                    WriteRow("updateHttpsEnabled", "\"httpsEnabled\":false", "\"keepAwakeEnabled\":false", { it.updateHttpsEnabled(false) }) { s -> assertEquals(false, awaitFlow(false, s.httpsEnabled)) },
                    WriteRow("updateKeepAwakeEnabled", "\"keepAwakeEnabled\":true", "\"httpsEnabled\":false", { it.updateKeepAwakeEnabled(true) }) { s -> assertEquals(true, awaitFlow(true, s.keepAwakeEnabled)) },
                    WriteRow("updatePhotoJpegQuality", "\"photoJpegQuality\":94", "\"jpegQuality\":91", { it.updatePhotoJpegQuality(94) }) { s -> assertEquals(94, awaitFlow(94, s.photoJpegQuality)) },
                    WriteRow("updatePhotoMaximizeQuality", "\"photoMaximizeQuality\":true", "\"rawCaptureEnabled\":true", { it.updatePhotoMaximizeQuality(true) }) { s -> assertEquals(true, awaitFlow(true, s.photoMaximizeQuality)) },
                    WriteRow("updateRawCaptureEnabled", "\"rawCaptureEnabled\":false", "\"photoMaximizeQuality\":true", { it.updateRawCaptureEnabled(false) }) { s -> assertEquals(false, awaitFlow(false, s.rawCaptureEnabled)) },
                    WriteRow("updatePhotoAspectRatio", "\"photoAspectRatio\":\"R16_9\"", "\"photoResolution\":\"MATCH_STREAM\"", { it.updatePhotoAspectRatio(PhotoAspectRatio.R16_9) }) { s -> assertEquals(PhotoAspectRatio.R16_9, awaitFlow(PhotoAspectRatio.R16_9, s.photoAspectRatio)) },
                    WriteRow("updatePhotoResolution", "\"photoResolution\":\"MAX\"", "\"photoAspectRatio\":\"R16_9\"", { it.updatePhotoResolution(PhotoResolution.MAX) }) { s -> assertEquals(PhotoResolution.MAX, awaitFlow(PhotoResolution.MAX, s.photoResolution)) },
                )

                for (row in rows) {
                    row.call(src)
                    val put = awaitBody("${row.name} PUT") { it.contains(row.keyFragment) }
                    assertTrue(
                        "${row.name}: guard ${row.guardFragment} missing in PUT: $put",
                        put.contains(row.guardFragment),
                    )
                    row.flowCheck(src)
                }
                Unit
            } finally {
                holders.forEach { it.cancel() }
                beatKeeper.cancel()
                parent.cancel()
            }
        }

    /**
     * Every camera funnel (`putCamera`): focus distance, color temperature,
     * scene mode and one quick-setting axis PUT the camera section whole
     * with the sentinel under its wire key and a camera sibling untouched;
     * the zoom quick-setting rides its own endpoint and never PUTs (the
     * mapper's exclusion contract, already pinned singly above).
     */
    @Test
    fun `every camera write funnel PUTs its sentinel under its own wire key`() = runBlocking {
        docJson.set(maximalSettingsDocJson())
        val parent = Job()
        val src = source(parent)
        val beatKeeper = launch { src.settings.collect() }
        try {
            withTimeout(5_000) { src.settings.first { it.iso == 1600 } }
            val rows = listOf(
                WriteRow("updateFocusDistance", "\"focusDistance\":7.5", "\"iso\":1600", { it.updateFocusDistance(7.5f) }) { s -> assertEquals(7.5f, withTimeout(5_000) { s.settings.first { it.focusDistance == 7.5f } }.focusDistance) },
                WriteRow("updateColorTemperature", "\"colorTemperature\":4500", "\"iso\":1600", { it.updateColorTemperature(4500) }) { s -> assertEquals(4500, withTimeout(5_000) { s.settings.first { it.colorTemperature == 4500 } }.colorTemperature) },
                WriteRow("updateSceneMode", "\"sceneMode\":\"NIGHT\"", "\"iso\":1600", { it.updateSceneMode("NIGHT") }) { s -> assertEquals("NIGHT", withTimeout(5_000) { s.settings.first { it.sceneMode == "NIGHT" } }.sceneMode) },
                WriteRow("updateQuickSetting(ISO)", "\"iso\":3200", "\"resolution\":\"UHD_4K\"", { it.updateQuickSetting(QuickSettingType.ISO, "3200") }) { s -> assertEquals(3200, withTimeout(5_000) { s.settings.first { it.iso == 3200 } }.iso) },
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
     * answers write-only secrets blank (here: the maximal doc's sentinels
     * ride as the confirmed values). whipToken / backupWebdavPassword have
     * no public flow, so their rows pin the PUT carrying the secret (and no
     * neighboring flow ever showing it); the rtmpUrl/srtUrl pins cover the
     * redaction copy block those fields share.
     */
    @Test
    fun `write-only secrets ride the PUT but never publish into any flow`() = runBlocking {
        docJson.set(maximalSettingsDocJson())
        val maximalRtmp = "rtmps://rtmp-sentinel.example/live/key-rtmp"
        val maximalSrt = "srt://srt-sentinel.example:9000?streamid=publish:sentinel"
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
            launch { src.rtmpUrl.collect() },
            launch { src.srtUrl.collect() },
        )
        try {
            assertEquals(maximalRtmp, awaitFlow(maximalRtmp, src.rtmpUrl))
            assertEquals(maximalSrt, awaitFlow(maximalSrt, src.srtUrl))
            delay(200)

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

            secretUrlPhase("rtmpUrl", "rtmpUrl", rtmpSentinel, maximalRtmp, src.rtmpUrl) {
                it.updateRtmpUrl(rtmpSentinel)
            }
            secretUrlPhase("srtUrl", "srtUrl", srtSentinel, maximalSrt, src.srtUrl) {
                it.updateSrtUrl(srtSentinel)
            }

            // whipToken / backupWebdavPassword: no public flow exposes them —
            // the PUT carries each secret, its guard sibling rides whole, and
            // no neighboring flow ever shows the submitted value.
            src.updateWhipToken("whip-token-never-publish")
            val whipPut = awaitBody("whipToken PUT") { it.contains("\"whipToken\":\"whip-token-never-publish\"") }
            assertTrue(whipPut.contains("\"whipUrl\":\"https://whip-sentinel.example/whip/session\""))
            delay(300)
            assertEquals(maximalRtmp, src.rtmpUrl.value)
            assertEquals(maximalSrt, src.srtUrl.value)

            src.updateBackupWebdavPassword("dav-password-never-publish")
            val davPut = awaitBody("dav password PUT") { it.contains("\"backupWebdavPassword\":\"dav-password-never-publish\"") }
            assertTrue(davPut.contains("\"backupWebdavUsername\":\"dav-user-sentinel\""))
            delay(300)
            assertEquals(maximalRtmp, src.rtmpUrl.value)
            assertEquals(maximalSrt, src.srtUrl.value)
            assertFalse(src.rtmpUrl.value.contains("never-publish"))
            assertFalse(src.srtUrl.value.contains("never-publish"))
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
                withTimeout(5_000) { src.authSettings.first { it.enabled && it.username == "admin" } }
                delay(200)

                authConfigJson.set(authConfigFixtureJson())
                src.updateAuthEnabled(false)
                val enabledPut = awaitBody("auth enabled PUT") { it.contains("\"enabled\":false") }
                assertTrue(enabledPut.contains("\"viewerEnabled\":true"))
                assertTrue(enabledPut.contains("\"viewerUsername\":\"viewer\""))
                assertFalse(withTimeout(5_000) { src.authSettings.first { !it.enabled } }.enabled)

                authConfigJson.set(authConfigFixtureJson())
                src.updateAuthUsername("sentinel-admin")
                val usernamePut = awaitBody("auth username PUT") { it.contains("\"username\":\"sentinel-admin\"") }
                assertTrue(usernamePut.contains("\"viewerEnabled\":true"))
                assertFalse(usernamePut.contains("\"password\""))
                assertEquals(
                    "sentinel-admin",
                    withTimeout(5_000) { src.authSettings.first { it.username == "sentinel-admin" } }.username,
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
                withTimeout(5_000) { src.authSettings.first { it.enabled && it.username == "admin" } }
                delay(200)

                authConfigJson.set(
                    authConfigFixtureJson().dropLast(1) + ",\"sessionsExpire\":false,\"viewerSessionsExpire\":true}",
                )
                src.updateAuthUsername("sentinel-admin")
                val put = awaitBody("auth username PUT") { it.contains("\"username\":\"sentinel-admin\"") }

                assertFalse(put.contains("\"sessionsExpire\""))
                assertFalse(put.contains("\"viewerSessionsExpire\""))
                val mapped = withTimeout(5_000) { src.authSettings.first { it.username == "sentinel-admin" } }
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
            withTimeout(5_000) { src.jpegQuality.first { it == 88 } }
            val writesBefore = requests.count { it.startsWith("PUT") || it.startsWith("POST") }
            src.updatePushVapidSubject("vapid-subject-sentinel")
            src.updateResumeStreamsOnBoot(true)
            src.updateFsiCameraResume(true)
            src.updateGeotagEnabled(true)
            src.updateWhipToken("")
            src.updateBackupWebdavPassword("")
            delay(300)
            assertEquals(
                writesBefore,
                requests.count { it.startsWith("PUT") || it.startsWith("POST") },
            )
            assertEquals("", src.pushVapidSubject.value)
            assertFalse(src.resumeStreamsOnBoot.value)
            assertFalse(src.fsiCameraResume.value)
            assertFalse(src.geotagEnabled.value)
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
            assertEquals(true, awaitFlow(true, src.showPreview))
            assertEquals(false, awaitFlow(false, src.dynamicThemingEnabled))
            assertEquals(GridStyle.GRID_4X4, awaitFlow(GridStyle.GRID_4X4, src.gridStyle))
            assertEquals(SelfTimerMode.S10, awaitFlow(SelfTimerMode.S10, src.selfTimer))
            assertEquals(true, awaitFlow(true, src.spiritLevelEnabled))
            assertEquals(false, awaitFlow(false, src.histogramEnabled))
            assertEquals(true, awaitFlow(true, src.zebrasEnabled))
            assertEquals(false, awaitFlow(false, src.peakingEnabled))

            requests.clear()
            bodies.clear()
            src.updateShowPreview(false)
            assertEquals(false, awaitFlow(false, src.showPreview))
            src.updateDynamicThemingEnabled(true)
            assertEquals(true, awaitFlow(true, src.dynamicThemingEnabled))
            src.updateGridStyle("GOLDEN_RATIO")
            assertEquals(GridStyle.GOLDEN_RATIO, awaitFlow(GridStyle.GOLDEN_RATIO, src.gridStyle))
            src.updateSelfTimer("S3")
            assertEquals(SelfTimerMode.S3, awaitFlow(SelfTimerMode.S3, src.selfTimer))
            src.updateSpiritLevelEnabled(false)
            assertEquals(false, awaitFlow(false, src.spiritLevelEnabled))
            src.updateHistogramEnabled(true)
            assertEquals(true, awaitFlow(true, src.histogramEnabled))
            src.updateZebrasEnabled(false)
            assertEquals(false, awaitFlow(false, src.zebrasEnabled))
            src.updatePeakingEnabled(true)
            assertEquals(true, awaitFlow(true, src.peakingEnabled))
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
