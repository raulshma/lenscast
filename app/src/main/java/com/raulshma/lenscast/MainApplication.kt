package com.raulshma.lenscast

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.Log
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.request.crossfade
import coil3.video.VideoFrameDecoder
import com.raulshma.lenscast.automation.AutomationActionExecutor
import com.raulshma.lenscast.automation.AutomationEventWiring
import com.raulshma.lenscast.automation.AutomationSnapshotProvider
import com.raulshma.lenscast.automation.AutomationTestController
import com.raulshma.lenscast.automation.schedule.AutomationFireJournal
import com.raulshma.lenscast.automation.schedule.AutomationScheduler
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.camera.LightSensorMonitor
import com.raulshma.lenscast.camera.model.LightSensorPolicy
import com.raulshma.lenscast.camera.model.StreamToggle
import com.raulshma.lenscast.capture.BackupWorker
import com.raulshma.lenscast.capture.DecryptedPhotoCache
import com.raulshma.lenscast.capture.CaptureMediaResolver
import com.raulshma.lenscast.capture.DetectionCoordinator
import com.raulshma.lenscast.capture.DetectionEventStore
import com.raulshma.lenscast.capture.DetectionStatsStore
import com.raulshma.lenscast.capture.DetectionNotifier
import com.raulshma.lenscast.capture.EventsSource
import com.raulshma.lenscast.capture.LocalEventsSource
import com.raulshma.lenscast.capture.PhotoCaptureManager
import com.raulshma.lenscast.capture.RetainedMarkerIndex
import com.raulshma.lenscast.capture.RecordingController
import com.raulshma.lenscast.capture.RecordingHost
import com.raulshma.lenscast.capture.SuppressedEpisodeStore
import com.raulshma.lenscast.capture.TamperMonitor
import com.raulshma.lenscast.capture.TamperResponsePolicy
import com.raulshma.lenscast.capture.TimelapseComposer
import com.raulshma.lenscast.capture.ml.AudioModelSpec
import com.raulshma.lenscast.capture.ml.DetectionModelSpec
import com.raulshma.lenscast.capture.ml.DownloadedModelStore
import com.raulshma.lenscast.companion.di.CompanionGraph
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.AppRelaunch
import com.raulshma.lenscast.core.ConnectivityMonitor
import com.raulshma.lenscast.core.CrashMarkerJournal
import com.raulshma.lenscast.core.CrashRelaunchPolicy
import com.raulshma.lenscast.core.FsiResumeController
import com.raulshma.lenscast.core.HeartbeatController
import com.raulshma.lenscast.core.KeepAwakeController
import com.raulshma.lenscast.core.KeyguardMonitor
import com.raulshma.lenscast.core.KeystoreMediaKeyProvider
import com.raulshma.lenscast.core.LockBypassController
import com.raulshma.lenscast.core.GraceWindowedArming
import com.raulshma.lenscast.core.LoopbackServerProbe
import com.raulshma.lenscast.core.MediaCrypto
import com.raulshma.lenscast.core.PowerManager
import com.raulshma.lenscast.core.ReliabilityRelay
import com.raulshma.lenscast.core.SirenAutoStop
import com.raulshma.lenscast.core.SoftRestartLadder
import com.raulshma.lenscast.core.StreamWatchdog
import com.raulshma.lenscast.core.ThermalMonitor
import com.raulshma.lenscast.core.TlsCertManager
import com.raulshma.lenscast.core.WebhookNotifier
import com.raulshma.lenscast.core.mqtt.MqttAlertPublisher
import com.raulshma.lenscast.core.mqtt.MqttTopics
import com.raulshma.lenscast.data.CaptureHistoryStore
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.data.keepAwakeEnabledPref
import com.raulshma.lenscast.gallery.GallerySession
import com.raulshma.lenscast.gallery.GallerySource
import com.raulshma.lenscast.gallery.LocalGallerySource
import com.raulshma.lenscast.core.NetworkUtils
import com.raulshma.lenscast.onboarding.OnboardingGate
import com.raulshma.lenscast.onboarding.SetupEnv
import com.raulshma.lenscast.onboarding.SetupStatus
import com.raulshma.lenscast.settings.CameraApplier
import com.raulshma.lenscast.settings.SettingsApplier
import com.raulshma.lenscast.streaming.BootReceiverGate
import com.raulshma.lenscast.streaming.BootResumePolicy
import com.raulshma.lenscast.streaming.OutputId
import com.raulshma.lenscast.streaming.ResumeController
import com.raulshma.lenscast.streaming.ServerBindPolicy
import com.raulshma.lenscast.streaming.ServerForegroundController
import com.raulshma.lenscast.streaming.StreamStateJournal
import com.raulshma.lenscast.streaming.StreamStateJournalWriter
import com.raulshma.lenscast.streaming.StreamWidgetProvider
import com.raulshma.lenscast.streaming.StreamingManager
import com.raulshma.lenscast.streaming.StreamingSession
import com.raulshma.lenscast.streaming.StreamingTransports
import com.raulshma.lenscast.streaming.onvif.OnvifServer
import com.raulshma.lenscast.update.UpdateChecker
import com.raulshma.lenscast.update.UpdateCheckPipeline
import com.raulshma.lenscast.update.UpdateDownloader
import com.raulshma.lenscast.update.UpdateInstaller
import com.raulshma.lenscast.update.UpdateNotifier
import com.raulshma.lenscast.update.UpdatePolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import android.os.SystemClock
import kotlin.system.exitProcess

class MainApplication : Application(), SingletonImageLoader.Factory, AppGraph, ReliabilityRelay, RecordingHost {
    override val cameraService: CameraService by lazy { CameraService(this) }
    override val lightSensorMonitor: LightSensorMonitor by lazy { LightSensorMonitor(this, scope = appScope) }

    // The light sensor's dashboard-demand facts, owned here so exactly one
    // collector writes the monitor's flag: the SSE transport's client count
    // (join/leave) and the monotonic stamp of the last served plain status
    // GET (a poller holds no SSE session — LightSensorPolicy.dashboardDemand
    // is the verdict over the pair). elapsedRealtime, not the wall clock:
    // a clock correction must neither stretch nor cut the pulse's TTL.
    private val lightSensorSseClients = MutableStateFlow(0)
    private val lightSensorStatusPollMs = MutableStateFlow(0L)

    /** Called by the SSE transport on every dashboard client join/leave. */
    override fun onLightSensorSseClients(count: Int) {
        lightSensorSseClients.value = count
    }

    /** Called per served /api/status — arms the poller's demand pulse. */
    override fun onLightSensorStatusServed() {
        lightSensorStatusPollMs.value = SystemClock.elapsedRealtime()
    }

    override val streamingManager: StreamingManager by lazy {
        StreamingManager(
            this,
            thermalMonitor,
            // The Web API stack is composed in the app tier (WebApiStackBuilder
            // — the builder pulls ~15 graph collaborators the manager must not
            // reach into the composition root for). The manager hands itself
            // to the factory at the stack's first request (today, the
            // transport's eager initial server build, mid-construction) — so
            // the builder must take the manager as a value; reading
            // `streamingManager` here would re-enter this lazy and recurse.
            webApiStackFactory = { manager -> buildWebApiStack(manager, this) },
            illuminance = { lightSensorMonitor.illuminanceLux.value },
        )
    }
    override val settingsDataStore: SettingsDataStore by lazy { SettingsDataStore(this) }
    // The single media-at-rest key (Android Keystore, generated once) behind
    // the opt-in capture encryption; every encrypt/decrypt site resolves
    // through this one provider.
    override val mediaKeyProvider: MediaCrypto.KeyProvider by lazy { KeystoreMediaKeyProvider() }
    // The decrypted-photo cache the gallery's Coil loading rides when media
    // encryption is on (photos only — videos play through the decrypting
    // stream and preview as a placeholder).
    override val decryptedPhotoCache: DecryptedPhotoCache by lazy {
        DecryptedPhotoCache(this, CaptureMediaResolver(contentResolver, mediaKeyProvider))
    }
    override val captureHistoryStore: CaptureHistoryStore by lazy {
        CaptureHistoryStore(
            this,
            retentionDays = { settingsDataStore.captureRetentionDays.value },
            quotaMb = { settingsDataStore.storageQuotaMb.value },
            // CaptureHistoryStore has a synchronous append contract. Only a deletion
            // pass waits for disk truth. The gallery and status API render the shared flow.
            evictionQuotaMb = { kotlinx.coroutines.runBlocking { settingsDataStore.storageQuotaMbFromDisk() } },
            // Nothing outlives the capture, whatever removed it (manual,
            // batch, retention, quota): its decrypted-photo cache file, and
            // a detection event's link into it — the event keeps its row
            // picture, and loses the key that would open a file that is gone.
            onEntriesDeleted = { deleted ->
                decryptedPhotoCache.deleteAll(deleted)
                detectionEventStore.unlinkPhotos(deleted.map { it.id })
            },
        )
    }
    // The gallery package's one session (undo staging + decryption warm
    // loop) — the AppGraph member the gallery screens read instead of
    // reaching into the store and cache separately.
    override val gallerySession: GallerySession by lazy {
        GallerySession(
            captureHistoryStore = captureHistoryStore,
            photoCache = decryptedPhotoCache,
            appScope = appScope,
        )
    }
    // The gallery's LOCAL backend (the source seam's this-phone half): wraps
    // the same store + session the screens have always read, process-scoped
    // like them.
    override val localGallerySource: GallerySource by lazy {
        // The timeline review's local resolver (issue #50): the camera's
        // own sessions handler answer, shared with the web route — one
        // resolver, so the native day view and the dashboard can never
        // disagree about coverage.
        val recordingSessionsHandler =
            com.raulshma.lenscast.streaming.web.RecordingSessionsWebHandler(
                captureHistoryStore = captureHistoryStore,
                eventStore = detectionEventStore,
            )
        LocalGallerySource(
            store = captureHistoryStore,
            session = gallerySession,
            mediaKeyProvider = mediaKeyProvider,
            scope = appScope,
            timelineJsonProvider = { day -> recordingSessionsHandler.sessions(day) },
        )
    }
    // The one audit trail: built here (not in the web stack) so the
    // on-device sources record local actions into the same file the
    // router audits web writes into — one instance, never two logs.
    override val auditLog: com.raulshma.lenscast.streaming.web.AuditLog by lazy {
        // The retention prune gates on disk truth, never the shared flow's
        // placeholder default (0 = forever would silently disarm a
        // configured window — the default-first race). The first prune
        // resolves the persisted window once (a bounded DataStore read) and
        // caches it; later appends re-read only if the cache is somehow
        // still empty.
        val resolvedRetention = java.util.concurrent.atomic.AtomicReference<Int?>(null)
        com.raulshma.lenscast.streaming.web.AuditLog(
            file = java.io.File(filesDir, "audit_log.json"),
            retentionDays = {
                resolvedRetention.get()
                    ?: kotlinx.coroutines.runBlocking { settingsDataStore.auditRetentionDaysFromDisk() }
                        .also { resolvedRetention.set(it) }
            },
        )
    }
    // The event log's LOCAL backend: the detection screen's old inline
    // store tail, lifted into a source over the same singleton store.
    override val localEventsSource: EventsSource by lazy {
        LocalEventsSource(
            store = detectionEventStore,
            scope = appScope,
            auditLog = auditLog,
        )
    }
    // The suppressed record's LOCAL backend: the store instance the
    // coordinator owns (resolved lazily so the coordinator builds first).
    override val localSuppressedSource: com.raulshma.lenscast.capture.SuppressedSource by lazy {
        com.raulshma.lenscast.capture.LocalSuppressedSource(
            storeProvider = { detectionCoordinator.suppressedEpisodes() },
            scope = appScope,
        )
    }
    // The LOCAL audit section's backend: cursor pages + clear + CSV export
    // over the one audit log above.
    override val localAuditSource: com.raulshma.lenscast.settings.AuditSource by lazy {
        com.raulshma.lenscast.settings.LocalAuditSource(
            auditLog = auditLog,
            scope = appScope,
        )
    }
    // The capture screen's LOCAL backend: the CaptureViewModel's old
    // collaborator set (controller, photo manager, composer, settings,
    // scheduler context, mic gate), lifted into a source over the same
    // singletons.
    override val localCaptureSource: com.raulshma.lenscast.capture.CaptureSource by lazy {
        com.raulshma.lenscast.capture.LocalCaptureSource(
            context = this,
            recordingController = recordingController,
            photoCaptureManager = photoCaptureManager,
            settingsDataStore = settingsDataStore,
            timelapseComposer = timelapseComposer,
            scope = appScope,
            auditLog = auditLog,
        )
    }
    // The automation screen's LOCAL backend: the settings store's automation
    // surface, the fire journal's polled read, the test controller, the
    // camera's flash verdict, and the light sensor behind the editor's lux
    // readout — the AutomationViewModel's old collaborators.
    override val localAutomationSource: com.raulshma.lenscast.automation.AutomationSource by lazy {
        com.raulshma.lenscast.automation.LocalAutomationSource(
            settingsDataStore = settingsDataStore,
            testController = automationTestController,
            fireJournal = automationFireJournal,
            torchMaxLevel = cameraService.torchStrengthMaxLevel,
            lightSensorMonitor = lightSensorMonitor,
            scope = appScope,
            auditLog = auditLog,
        )
    }
    // The settings screens' LOCAL backend: the settings store's passthrough
    // plus the camera/power/model/auth collaborators — the settings screens'
    // old graph members, lifted into a source (P6's settings wave).
    override val localSettingsSource: com.raulshma.lenscast.settings.SettingsSource by lazy {
        com.raulshma.lenscast.settings.LocalSettingsSource(
            settingsDataStore = settingsDataStore,
            cameraService = cameraService,
            powerManager = powerManager,
            detectionModelStore = detectionModelStore,
            audioModelStore = audioModelStore,
            readMotionCounters = { detectionCoordinator.motionCounters() },
            webAuthGate = streamingManager.webAuthGate,
            scope = appScope,
            auditLog = auditLog,
        )
    }
    override val recordingController: RecordingController by lazy {
        RecordingController(
            context = this,
            preRollBackendFactory = { callbacks ->
                com.raulshma.lenscast.capture.PreRollMuxerRecorder(
                    context = this,
                    cameraService = { cameraService },
                    streamingManager = { streamingManager },
                    settingsDataStore = settingsDataStore,
                    captureHistoryStore = captureHistoryStore,
                    mediaKeyProvider = { mediaKeyProvider },
                    callbacks = callbacks,
                )
            },
            hostedBackendFactory = { callbacks ->
                com.raulshma.lenscast.capture.HostedRecordingBackend(
                    context = this,
                    scope = appScope,
                    cameraService = cameraService,
                    streamingManager = { streamingManager },
                    settingsDataStore = settingsDataStore,
                    captureHistoryStore = captureHistoryStore,
                    mediaKeyProvider = { mediaKeyProvider },
                    ensureHostMicrophoneStanding = ::ensureHostMicrophoneStanding,
                    callbacks = callbacks,
                )
            },
            tryHoldRecordingForeground = { streamingSession.tryHoldRecordingForeground() },
            releaseRecordingForeground = { streamingSession.releaseRecordingForeground() },
        )
    }
    // The one timelapse pipeline, shared by the capture screen's manual
    // assembly and the interval worker's on-completion auto-assembly — one
    // place owns the MediaStore + encryption publish seam.
    override val timelapseComposer: TimelapseComposer by lazy {
        TimelapseComposer(
            this,
            captureHistoryStore,
            encryptionEnabled = { settingsDataStore.mediaEncryptionEnabled.value },
            mediaKeyProvider = mediaKeyProvider,
        )
    }
    override val photoCaptureManager: PhotoCaptureManager by lazy {
        PhotoCaptureManager(
            this,
            cameraService,
            captureHistoryStore,
            encryptionEnabled = { settingsDataStore.mediaEncryptionEnabled.value },
            mediaKeyProvider = mediaKeyProvider,
            rawRequested = { cameraService.isRawPhotoOutput() },
            smoothingStrengthPercent = { settingsDataStore.skinSmoothingPercent.value },
        )
    }
    override val powerManager: PowerManager by lazy { PowerManager(this) }

    override val onboardingGate: OnboardingGate by lazy {
        OnboardingGate(
            settingsDataStore = settingsDataStore,
            isNewInstall = ::isFreshInstall,
            scope = appScope,
        )
    }

    override val setupStatus: SetupStatus by lazy {
        SetupStatus(
            settingsDataStore = settingsDataStore,
            env = SetupEnv(sdkInt = Build.VERSION.SDK_INT, targetSdk = applicationInfo.targetSdkVersion),
            scope = appScope,
        )
    }

    /**
     * The onboarding gate's fresh-install reading. Unreadable package info
     * fails OPEN to the skippable guide: a wrongly-shown guide costs one
     * tap, a wrongly-skipped one costs the introduction.
     */
    private fun isFreshInstall(): Boolean = runCatching {
        val info = packageManager.getPackageInfo(packageName, 0)
        OnboardingGate.isFreshInstall(info.firstInstallTime, info.lastUpdateTime)
    }.getOrDefault(true)

    override val thermalMonitor: ThermalMonitor by lazy { ThermalMonitor(this) }
    override val connectivityMonitor: ConnectivityMonitor by lazy { ConnectivityMonitor(this) }
    // Watchdog and session reference the manager and each other; every such
    // edge is a provider resolved on first use. A direct reference would
    // re-enter streamingManager's lazy initializer mid-construction (the
    // manager builds the Web API stack, which builds the watchdog) and
    // recurse until the heap dies at launch.
    override val streamWatchdog: StreamWatchdog by lazy {
        StreamWatchdog(
            // The watchdog's reads resolve on first use — this lazy runs
            // inside the manager's in-flight initializer (the web stack
            // builds the watchdog), so a direct manager reference here
            // would recurse into that lazy until the heap dies.
            streamFacts = { streamingManager },
            // The recovery lever: the session performs the tier's mechanics.
            // Lambda, not the instance, so the session's own lazy resolves
            // at first recovery instead of mid-manager-build.
            recover = { tier -> streamingSession.recover(tier) },
            // The loopback /api/system liveness probe (blueprint item 5): the
            // URL is resolved per probe so a port/TLS change moves it with
            // the listener.
            loopbackProbe = LoopbackServerProbe(urlProvider = { streamingManager.serverProbeUrl() }),
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
    }
    override val streamingSession: StreamingSession by lazy {
        StreamingSession(
            this, cameraService, { streamingManager }, powerManager, thermalMonitor,
            keyguardMonitor, lockBypassController,
        ) { streamWatchdog }
    }
    // The locked-mount story's state source: is the keyguard up, and when did
    // the user unlock — plus the wake that makes a locked-mount bind
    // legitimate. Plain Android over the application context — no cycle with
    // the streaming graph (the session reads the monitor during begin; the
    // controller reads it before posting the wake, and the session asks it to
    // post on a denied bind). Both lazies depend only on the context and each
    // other's already-declared pieces, so the reference order is free.
    override val keyguardMonitor: KeyguardMonitor by lazy { KeyguardMonitor(this) }
    override val lockBypassController: LockBypassController by lazy {
        LockBypassController(this, keyguardMonitor)
    }
    // The post-death camera bring-up prompt (blueprint P1 item 11): the
    // journal is the trigger's input source (the same pre-death record
    // BootResumePolicy reads) and its once-per-death-event marker lives
    // there; the held-camera read is ACTUAL camera access (Ready AND
    // observed open) — a relaunched session is live while its bind is
    // policy-denied, and keying the prompt on liveness suppressed it for
    // exactly the deaths it exists to recover. The opt-in setting rides
    // the Settings Applier (onSettingApplied) like every streaming flag.
    override val fsiResumeController: FsiResumeController by lazy {
        FsiResumeController(
            context = this,
            journal = streamStateJournal,
            cameraAccessHeld = { cameraService.cameraAccessObservedOpen.value },
        )
    }
    // Server state -> runtime service server mode. The session still owns the
    // FGS intents; this is the app-lifetime bridge that keeps the server-only
    // mode in sync with every server start/stop path (launch, port/TLS
    // restart, StreamToggle.stopServer, watchdog recovery).
    val serverForegroundController: ServerForegroundController by lazy {
        ServerForegroundController(streamingSession, streamingManager.isServerRunning)
    }
    // Server state -> the watchdog's server-liveness arming (blueprint item 2):
    // the same flow the controller above bridges, driving the process-wide
    // baseline so the post-relaunch server-only state is watched by
    // construction — independent of the user-facing watchdog setting. The
    // server lifecycle — not the streaming session — is what keys on: the
    // server-only state is precisely what every recovery tier's relaunch
    // lands in, and this is the same `StreamingManager.isServerRunning` flow
    // ServerForegroundController bridges, so every server start/stop path
    // (StreamToggle, boot resume, watchdog recovery, port/TLS restarts) arms
    // and disarms through one observation. Mapping: server up →
    // StreamWatchdog.startServerLivenessWatch; a stop that survives the grace
    // window and the bridge's fire-time re-check → stopServerLivenessWatch
    // (the mechanics are GraceWindowedArming's one implementation, shared
    // with the foreground and heartbeat legs).
    val serverWatchdogArming: GraceWindowedArming by lazy {
        GraceWindowedArming(
            isServerRunning = streamingManager.isServerRunning,
            arm = streamWatchdog::startServerLivenessWatch,
            disarm = streamWatchdog::stopServerLivenessWatch,
        )
    }
    // Server state -> the alarm heartbeat's arming (blueprint item 3): the
    // same isServerRunning flow drives the out-of-process liveness alarm —
    // armed while the server is up, disarmed on stop (grace-windowed like
    // the bridges above). The fired-alarm verdict path reuses wave 1's
    // seams: the health verdict is StreamWatchdog.evaluateOnce (loopback
    // probe included) and the SAME read supplies the snapshot's server-only
    // mode — the decision input that keeps the escalation's first tier one
    // that does real work without a session (a server-only SOFT would be a
    // camera rebind with no camera bound, an interval wasted). The
    // in-process tiers are StreamingSession.recover, the relaunch tier is
    // the quit ladder + AppRelaunch, and the user-stopped flag is the
    // journal's.
    override val heartbeatController: HeartbeatController by lazy {
        HeartbeatController(
            context = this,
            isServerRunning = streamingManager.isServerRunning,
            healthCheck = {
                val once = streamWatchdog.evaluateOnce()
                HeartbeatController.HealthRead(
                    healthy = once.stall == null,
                    serverOnlyMode = once.serverOnlyMode,
                )
            },
            recover = { tier -> streamingSession.recover(tier) },
            // The session owns the ladder's choreography lock and rebind
            // step internally — this tier is the ladder's second entry
            // point and supplies only the steps (see runSoftRestartLadder),
            // exactly like the dashboard's launchSoftRestart.
            softRestart = { runSoftRestartLadder() },
            relaunch = { restartApplication() },
            userStopped = { streamStateJournal.peekUserStopped() },
        )
    }
    // The in-process soft-restart ladder's composition-root steps
    // (blueprint P1 item 9): the quit ladder minus exitProcess, over the
    // seams that already exist. The session assembles and runs the ladder
    // itself (StreamingSession.softRestart) — the camera rebind is NOT a
    // step here, because it must run as the session's SOFT recovery
    // mechanics inside the ladder's choreography-lock hold. ONE steps
    // instance serves both entry points: the dashboard's `?mode=soft`
    // route (via launchSoftRestart) and the heartbeat's SOFT_RESTART tier
    // (above). The re-arm step is startServerWithOutputs, not the bare
    // startServer: restarting only the server shell + session left the
    // persisted-enabled outputs (web + RTSP) down after the ladder — the
    // re-arm must restore them, exactly as a fresh start's enabled outputs
    // would serve.
    //
    // The push outputs ride the same re-arm (issue #41): an enabled push is
    // only armed, so the ladder keeps its own record of which were live —
    // taken by the stop step before it darkens them — and the start step
    // runs those back up through the Toggle's push ladder after the Toggle's
    // kinds. In-process, the settings are already applied: nothing to land.
    @Volatile
    private var softRestartPushToRearm: Set<OutputId> = emptySet()
    override val softRestartSteps: StreamingSession.SoftRestartSteps by lazy {
        StreamingSession.SoftRestartSteps(
            stopRecording = { recordingController.stop() },
            // Stop outputs and bounce the transport without ending
            // StreamingSession mid-ladder: calling streamToggle.stopServer()
            // tears down StreamingService while the server is down, which
            // makes startServer() fail with ForegroundServiceStartNotAllowedException
            // when the camera device is backgrounded (issue #26 item 7).
            stopServer = {
                softRestartPushToRearm = streamingManager.livePushOutputs()
                streamingManager.stopStreaming()
            },
            startServer = {
                val outcome = streamToggle.startServerWithOutputs()
                // Before the nothing-live check below: a restored push IS
                // something live, and its ladder's session attach is the
                // type re-assert an audio-carrying push needs.
                if (!outcome.isStartFailure) {
                    BootResumePolicy.executePush(
                        toggle = streamToggle,
                        live = softRestartPushToRearm,
                        start = streamingManager::startPushOutput,
                        stop = streamingManager::stopPushOutput,
                    )
                }
                if (!outcome.isStartFailure && !streamingManager.isLiveStreaming()) {
                    streamingSession.end()
                }
                outcome
            },
        )
    }
    /**
     * The soft-restart ladder with the stream-state journal held across it.
     * Both entries run it — the heartbeat's SOFT_RESTART tier and the
     * dashboard's `?mode=soft` route — because a soft restart is a restart
     * too: its stop step darkens every output, and recorded that is the same
     * all-off transition that lost the push outputs on an in-app restart
     * (issue #41). The steps re-arm the pushes in-process, but a process
     * that dies inside the ladder, or a failed ladder that escalates to the
     * relaunch tier, lands the resume on the journal alone — so the record
     * must still say what the user left live. The hold is released however
     * the ladder ends: the process goes on, and the user's later stops are
     * recorded as before.
     */
    private suspend fun runSoftRestartLadder(): SoftRestartLadder.Result =
        streamStateJournalWriter.holdAcross { streamingSession.softRestart(softRestartSteps) }

    // The crash handler's loop-guard counter (blueprint item 1): persisted
    // beside the crash itself so the give-up decision survives the process
    // death the handler chains into. Wave 3's telemetry reads it for
    // GET /api/system.
    override val crashMarkerJournal: CrashMarkerJournal by lazy {
        CrashMarkerJournal(this)
    }
    // Every setting→runtime rule lives here, started first in [onCreate] so
    // the store's disk read is the process's first settings touch. Each rule
    // collects the store's placeholder-free `live` view: it sees nothing
    // until that read lands, and its first value is the persisted one — no
    // rule can act on a default.
    val settingsApplier: SettingsApplier by lazy {
        SettingsApplier(
            settingsDataStore, cameraService, streamingManager, streamWatchdog,
            mqttAlertPublisher, onvifServer, fsiResumeController,
            BootReceiverGate.create(this),
            lightSensorMonitor,
            deferServerUntilOnboarded = isFreshInstall(),
        )
    }
    // The graph's view of the applier: the automation executor and the
    // Automation Test drive the camera through this seam ([CameraApplier])
    // instead of reaching the host class for the concrete applier. The
    // push landing (`applyPushSettingsNow`) stays off the graph — the resume
    // re-arm is host composition.
    override val cameraApplier: CameraApplier
        get() = settingsApplier
    // The ONVIF device service reads its advertised values live per request
    // (the same IP/URL sources the mDNS registration and the RTSP URL builder
    // use), so only the firmware version and serial are fixed at construction.
    // Composed before the applier runs and registered as the process default
    // the streaming server's dispatch resolves.
    val onvifServer: OnvifServer by lazy {
        OnvifServer(
            // Advertised hosts follow each listener's bind (issue #44): a
            // narrow bind advertises itself, "all" keeps the LAN pick.
            ipAddress = {
                ServerBindPolicy.advertisedHost(settingsDataStore.webBindAddress.value)
                    ?: NetworkUtils.getLocalIpAddress()
            },
            rtspIpAddress = {
                ServerBindPolicy.advertisedHost(settingsDataStore.rtspBindAddress.value)
                    ?: NetworkUtils.getLocalIpAddress()
            },
            rtspPort = { settingsDataStore.rtspPort.value },
            webPort = { settingsDataStore.streamingPort.value },
            audioEnabled = { settingsDataStore.streamAudioEnabled.value },
            enabled = { settingsDataStore.onvifEnabled.value },
            httpsEnabled = { settingsDataStore.httpsEnabled.value },
            rtspTlsEnabled = { settingsDataStore.rtspTlsEnabled.value },
            videoWidth = { streamingManager.currentVideoWidth() },
            videoHeight = { streamingManager.currentVideoHeight() },
            videoBitrate = { streamingManager.currentVideoBitrate() },
            videoFps = { settingsDataStore.settings.value.frameRate },
            videoCodec = { settingsDataStore.rtspVideoCodec.value },
            firmwareVersion = com.raulshma.lenscast.BuildConfig.VERSION_NAME,
            model = android.os.Build.MODEL?.ifBlank { null } ?: "LensCast",
            serialNumber = deviceId(),
            context = this,
        ).also { OnvifServer.compose(it) }
    }
    val webhookNotifier: WebhookNotifier by lazy {
        WebhookNotifier(configProvider = {
            settingsDataStore.webhookEnabled.value to settingsDataStore.webhookUrl.value
        })
    }
    // The MQTT alert publisher reads its config live per dispatch (the same
    // live-read contract as the webhook above); the device id derives once
    // per process — it is stable for the installation's lifetime. The
    // telemetry half reads the push outputs' live flags and the sensor
    // snapshot (battery/thermal/bitrate/clients) live per announce/tick.
    val mqttAlertPublisher: MqttAlertPublisher by lazy {
        MqttAlertPublisher(
            configProvider = {
                MqttAlertPublisher.Config(
                    enabled = settingsDataStore.mqttEnabled.value,
                    broker = MqttAlertPublisher.Broker(
                        host = settingsDataStore.mqttBrokerHost.value,
                        port = settingsDataStore.mqttBrokerPort.value,
                        username = settingsDataStore.mqttUsername.value,
                        password = settingsDataStore.mqttPassword.value,
                        tls = settingsDataStore.mqttTls.value,
                    ),
                    discoveryPrefix = settingsDataStore.mqttDiscoveryPrefix.value,
                    telemetryEnabled = settingsDataStore.mqttTelemetryEnabled.value,
                )
            },
            deviceId = deviceId(),
            deviceName = android.os.Build.MODEL?.ifBlank { null } ?: "LensCast",
            streamStatesProvider = {
                mapOf(
                    MqttTopics.StreamOutput.WEB to
                        streamingManager.isWebStreamingActive.value,
                    MqttTopics.StreamOutput.RTSP to
                        streamingManager.isRtspRunning.value,
                    MqttTopics.StreamOutput.RTMP to
                        streamingManager.isRtmpActive(),
                    MqttTopics.StreamOutput.WHIP to
                        streamingManager.isWhipActive(),
                    MqttTopics.StreamOutput.SRT to
                        streamingManager.isSrtActive(),
                )
            },
            telemetrySnapshotProvider = {
                MqttAlertPublisher.TelemetrySnapshot(
                    batteryPercent = powerManager.batteryLevel.value,
                    thermal = thermalMonitor.thermalState.value.name,
                    encodedBitrateBps = streamingManager.currentVideoBitrate(),
                    activeClients = streamingManager.telemetryActiveClientCount(),
                )
            },
        )
    }
    val detectionNotifier: DetectionNotifier by lazy {
        DetectionNotifier(this)
    }
    // The VAPID identity for Web Push: one persistent P-256 pair, load-once
    // like the TLS identity — a rotated key silently orphans every browser
    // subscription bound to the old public key.
    override val vapidKeys: com.raulshma.lenscast.core.push.VapidKeys by lazy {
        com.raulshma.lenscast.core.push.VapidKeys.loadOrCreate(
            com.raulshma.lenscast.core.push.VapidKeys.keyFile(this),
        )
    }
    override val pushSubscriptionStore: com.raulshma.lenscast.core.push.PushSubscriptionStore by lazy {
        com.raulshma.lenscast.core.push.PushSubscriptionStore(this)
    }
    // The Web Push alert sink reads its config live per dispatch (the same
    // live-read contract as the webhook and MQTT above).
    val webPushSender: com.raulshma.lenscast.core.push.WebPushSender by lazy {
        com.raulshma.lenscast.core.push.WebPushSender(
            configProvider = {
                com.raulshma.lenscast.core.push.WebPushSender.Config(
                    browserEnabled = settingsDataStore.pushEnabled.value,
                    unifiedPushEnabled = settingsDataStore.unifiedPushEnabled.value,
                    // An invalid sub makes every push service reject the JWT at
                    // dispatch — fall open to the default contact instead of
                    // failing silently (the settings field flags it live).
                    subject = com.raulshma.lenscast.core.push.VapidSubjectPolicy.orDefault(
                        settingsDataStore.pushVapidSubject.value,
                        com.raulshma.lenscast.core.StreamDefaults.PUSH_VAPID_SUBJECT_DEFAULT,
                    ),
                )
            },
            store = pushSubscriptionStore,
            vapidKeys = vapidKeys,
        )
    }
    // The ML detection model lives in app-private storage, not the APK; one
    // store owns the download + integrity so the coordinator's gate and the
    // settings screen share one state.
    override val detectionModelStore: DownloadedModelStore by lazy {
        DownloadedModelStore(java.io.File(filesDir, DownloadedModelStore.DEFAULT_DIR_NAME), DetectionModelSpec)
    }
    // The YAMNet audio-classification model: the same on-demand contract, one
    // store per model — the coordinator's classifier and the settings row
    // share this state.
    override val audioModelStore: DownloadedModelStore by lazy {
        DownloadedModelStore(java.io.File(filesDir, DownloadedModelStore.DEFAULT_DIR_NAME), AudioModelSpec)
    }
    override val detectionCoordinator: DetectionCoordinator by lazy {
        DetectionCoordinator(
            appContext = this,
            settingsDataStore = settingsDataStore,
            recordingController = recordingController,
            photoCaptureManager = photoCaptureManager,
            webhookNotifier = webhookNotifier,
            eventStore = detectionEventStore,
            captureHistoryStore = captureHistoryStore,
            suppressedStore = SuppressedEpisodeStore(java.io.File(cacheDir, "suppressed")),
            detectionModelStore = detectionModelStore,
            audioModelStore = audioModelStore,
            streamingManager = { streamingManager },
            cameraService = { cameraService },
            mqttPublisher = { mqttAlertPublisher },
            webPushSender = { webPushSender },
            detectionNotifier = { detectionNotifier },
            batteryPercent = { powerManager.batteryLevel.value },
            sirenAutoStop = sirenAutoStop,
        )
    }
    override val tlsCertManager: TlsCertManager by lazy { TlsCertManager(this) }
    override val updateChecker: UpdateChecker by lazy { UpdateChecker(this) }
    override val updateNotifier: UpdateNotifier by lazy { UpdateNotifier(this) }
    // The companion mode's sub-graph (roster, credentials, discovery,
    // sessions) — lazy like every collaborator, so the pairing and device
    // screens pay for it only when first entered.
    override val companion: CompanionGraph by lazy {
        CompanionGraph(this, appScope, AppJson)
    }
    val updateCheckPipeline: UpdateCheckPipeline by lazy {
        UpdateCheckPipeline.production(updateChecker, updateNotifier, settingsDataStore)
    }
    // App-owned like the checker and notifier above, so the settings screen's
    // ViewModel factory pulls every update collaborator off the Application
    // instead of constructing per-composition adapters.
    override val updateDownloader: UpdateDownloader by lazy { UpdateDownloader(this) }
    override val updateInstaller: UpdateInstaller by lazy { UpdateInstaller(this) }
    override val streamStateJournal: StreamStateJournal by lazy { StreamStateJournal(this) }
    // The automation scheduler's once-per-day dedup journal: the rules live
    // in DataStore and survive every process start, so the journal is the
    // half that records which occurrences already ran — the boot-time
    // catch-up reads it and never double-fires them. Values carry both
    // record kinds (time occurrence keys and event-fire timestamps); the
    // schedule policy separates them by magnitude.
    override val automationFireJournal: AutomationFireJournal by lazy { AutomationFireJournal(this) }
    // The in-app automation scheduler (time rules on the 30 s poll, event
    // rules on the wiring's cues): the second front-end over the executor's
    // seams (the receiver is the first, constructing one per broadcast; the
    // scheduler owns one for its lifetime — both are stateless routes onto
    // the same seam graph).
    val automationScheduler: AutomationScheduler by lazy {
        AutomationScheduler(
            settingsDataStore,
            automationFireJournal,
            AutomationActionExecutor(this),
            AutomationSnapshotProvider(
                powerManager,
                connectivityMonitor,
                thermalMonitor,
                streamingManager,
                cameraService,
                recordingController,
                settingsDataStore,
                lightSensorMonitor,
            ),
        )
    }
    // The scheduler's event plumbing: detection events, charger edges,
    // battery level changes, stream start/stop and viewer join/leave —
    // started in onCreate alongside the loop so event rules fire headless.
    val automationEventWiring: AutomationEventWiring by lazy {
        AutomationEventWiring(
            scheduler = automationScheduler,
            detectionEventStore = detectionEventStore,
            powerManager = powerManager,
            streamingManager = streamingManager,
            lightSensorMonitor = lightSensorMonitor,
            scope = appScope,
        )
    }
    // The one siren auto-stop timer for the whole process: the detection
    // coordinator's deterrence and the automation receiver's SET_SIREN must
    // land on the same timer, or a stale one owner's timer could cut the
    // other's siren short and a manual stop could not cancel a pending one.
    override val sirenAutoStop: SirenAutoStop by lazy {
        SirenAutoStop(appScope)
    }
    // Lifetime detection statistics (issue #42): one file-backed tally per
    // process, counting every recorded event for as long as the statistics
    // retention keeps them. The retention provider is read per pass, like the
    // log's.
    override val detectionStatsStore: DetectionStatsStore by lazy {
        DetectionStatsStore.get(this, retentionDays = { settingsDataStore.statsRetentionDays.value })
    }
    // Process-singleton via [DetectionEventStore.get] — the writer (the
    // coordinator) and the reader (the Web API handler) must share one
    // in-memory list — owned here like every other collaborator. The
    // retention provider is read per sweep, so a settings change takes
    // effect on the next open/append without re-creating the store. The log
    // counts each recorded event into the statistics, and seeds them from
    // what it still holds when they have no file of their own.
    override val detectionEventStore: DetectionEventStore by lazy {
        DetectionEventStore.get(
            this,
            statsStore = detectionStatsStore,
            retentionDays = { settingsDataStore.eventRetentionDays.value },
            // The compact retained marker index the day timeline reads
            // (issue #50): same retention provider as the log it mirrors,
            // so one window ages both stores out together.
            markerIndex = RetainedMarkerIndex.get(
                this,
                retentionDays = { settingsDataStore.eventRetentionDays.value },
            ),
        )
    }
    // One toggle over one transports adapter — the boot receiver and the
    // quick-settings tile start/stop through the same ladder the camera
    // screen and the Web API use, without re-typing the adapter.
    override val streamToggle: StreamToggle by lazy {
        StreamToggle(StreamingTransports(streamingManager, streamingSession))
    }
    // The one resume owner for BOTH variants (the BOOT_COMPLETED receiver
    // and the post-death relaunch re-arm): the read → land-on-gates →
    // execute ordering lives in [ResumeController] once — the seam across
    // which drift shipped once (the soft-restart re-arm bug) is structurally
    // ordered there and tested once. The disk reads and the manager gates
    // are lambdas the controller calls at the moment it needs each one —
    // each read suspends on the store's disk read, so it answers the
    // persisted truth and never a placeholder; the failure-tolerance guards
    // stay with the callers, per the relay contract.
    //
    // The push outputs (issue #41) take the same shape one level wider: a
    // push re-arm lands the output's enable AND its target before its start,
    // so the landing seam is the applier's own apply-from-disk (one `read`
    // pass over the document) rather than a bare gate — a bare gate would be
    // opened onto a target the applier's collectors might not have landed
    // yet in a fresh process.
    val resumeController: ResumeController by lazy {
        ResumeController(
            journal = streamStateJournal,
            bootSettingEnabled = { settingsDataStore.resumeStreamsOnBootNow() },
            webEnabledFromDisk = { settingsDataStore.webStreamingEnabledFromDisk() },
            rtspEnabledFromDisk = { settingsDataStore.rtspEnabledFromDisk() },
            setWebGate = streamingManager::setWebStreamingEnabled,
            setRtspGate = streamingManager::setRtspEnabled,
            armPush = { id -> settingsApplier.applyPushSettingsNow(id) },
            pushStart = streamingManager::startPushOutput,
            pushStop = streamingManager::stopPushOutput,
            toggle = streamToggle,
        )
    }
    /** App-lifetime scope for work that must outlive a ViewModel or screen. */
    override val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The Automation Test's arm/restore owner (the automation screen + the web test routes). */
    override val automationTestController: AutomationTestController by lazy {
        AutomationTestController(this)
    }

    /**
     * The single-owner guard for the quit ladder ([quitApplication]): the
     * first invocation flips it and owns the teardown; every re-invocation
     * while the ladder runs or after it returns (exitProcess pending) is a
     * no-op. @Volatile: quit calls can arrive from any thread (main UI, a
     * broadcast receiver, a web handler), and the flag must be visible
     * across them without a lock the ladder would then hold.
     */
    @Volatile
    private var isQuitting = false

    override fun onCreate() {
        super.onCreate()
        // The crash handler installs FIRST: a crash later in onCreate (or in
        // any lazy this method touches) must still land the deterministic
        // relaunch instead of the OS's escalating-backoff sticky restart
        // (blueprint P0 item 1).
        installCrashRelaunchHandler()
        connectivityMonitor.start()
        keyguardMonitor.start()
        settingsApplier.start(appScope)
        serverForegroundController.start(appScope)
        serverWatchdogArming.start(appScope)
        heartbeatController.start(appScope)
        wireFramePump()
        initializeStreamStateJournal()
        initializeLightSensorDemand()
        initializeAutomationScheduler()
        initializeCrashLoopReset()
        initializeKeepAwake()
        initializeTamperMonitor()
        initializeDetectionMicWatch()
        initializeDetectionCameraWatch()
        initializeWidgetRefresh()
        initializeAutoUpdateCheck()
        initializeUnlockHeal()
    }

    /**
     * Retry the server-only foreground promotion from a visible Activity.
     * Android can deny a start issued while the process is in the background
     * (for example a boot-time or broadcast-start server); the server keeps
     * running and the next user visit restores guaranteed alert delivery.
     */
    override fun ensureServerForeground() {
        // The detection hold's surveillance promotion is denied by the same
        // policy and heals on the same visit — the server may be down while
        // detection still holds the camera, so this cannot ride sync() alone.
        streamingSession.reassertDetectionForegroundIfHeld()
        serverForegroundController.sync()
    }

    /**
     * The user quit (the camera screen's overflow menu — the only caller
     * today, though the web/automation surfaces could call it): the
     * best-effort graceful teardown before the process kill — a live
     * recording stops first (its finalize must not be cut short mid-write),
     * then the one server stop ladder ([StreamToggle.stopServer] — every
     * output, the transport, mDNS and the session, dropping the foreground
     * service, wake lock and monitors while the journal and widget
     * collectors observe the transitions) — then [exitProcess], which is the
     * point of the menu item: the death is deliberate, so nothing here can
     * postpone it beyond the teardown's grace window.
     *
     * Single-owner guard: [isQuitting] is set by the FIRST invocation and
     * every later one no-ops, so a re-entry while the ladder runs (a second
     * menu tap, a broadcast racing the menu) cannot run the stop ladder
     * twice — a double stop would re-enter the recording finalize and the
     * server teardown mid-flight — nor queue a second [exitProcess] behind
     * the pending one.
     */
    override fun quitApplication() {
        if (isQuitting) return
        isQuitting = true
        appScope.launch {
            runCatching { recordingController.stop() }
            runCatching { streamToggle.stopServer() }
            delay(AppRelaunch.QUIT_TEARDOWN_GRACE_MS)
            exitProcess(0)
        }
    }

    /**
     * The restart (the dashboard's App-Restart button — POST /api/system/restart,
     * issue #18): register the relaunch on AlarmManager first — the process
     * death the quit ladder causes clears every in-memory way back, so the
     * OS alarm is the only survivor — then run the quit ladder past a short
     * settle so the triggering request's OK response flushes to the client
     * before the teardown begins. The [quitApplication] single-owner guard
     * makes a racing second restart (a double button tap, the alarm firing
     * into a still-alive process) a no-op.
     */
    override fun restartApplication() {
        AppRelaunch.schedule(this)
        // The restart's own teardown must not read as a stop in the journal:
        // once the relaunch is registered, the record freezes at what the
        // user left live, and the re-arm restores the push outputs from it
        // (issue #41) — recorded plainly, the quit ladder's all-off
        // transition says the user stopped everything.
        streamStateJournalWriter.hold()
        appScope.launch {
            delay(AppRelaunch.RESTART_RESPONSE_FLUSH_MS)
            quitApplication()
        }
    }

    /**
     * The dashboard's soft restart (POST /api/system/restart?mode=soft):
     * launch the ladder OFF the request thread, past the response flush, and
     * log the verdict when it lands. The response-drop race is structural —
     * the HTTP request rides a connection accepted by the web listener, and
     * the ladder's `stopServer` step tears that listener (and every open
     * connection on it) down; a ladder run inline inside the handler would
     * close the socket before NanoHTTPD could write the answer, and the
     * dashboard would read an empty reply on every soft restart. The deep
     * restart already answers before its teardown for exactly this reason
     * ([restartApplication]'s flush settle) — the soft path matches it: the
     * handler acknowledges the request (the dashboard's poll loop re-syncs on
     * the re-armed server either way), and the verdict — success or the
     * failed step — lands in the log where the heartbeat tier's verdicts land
     * too. The settle mirrors [AppRelaunch.RESTART_RESPONSE_FLUSH_MS]: enough
     * for the response bytes to reach the socket before the teardown begins.
     */
    override fun launchSoftRestart() {
        appScope.launch {
            delay(AppRelaunch.RESTART_RESPONSE_FLUSH_MS)
            // The WHOLE ladder holds the session's choreography lock
            // (inside StreamingSession.softRestart): a watchdog/heartbeat
            // recovery in flight finishes (or waits) around the run
            // instead of interleaving its stop/start legs with the
            // ladder's — the interleave restarted the server behind the
            // ladder's back and the ladder's startServer then failed on
            // the held port, leaving the server dead on every port with
            // later starts killed by the stale stop leg (the 0.2.3-beta.1
            // on-device repro). A cancelled watchdog loop's in-flight
            // recovery still dies at its next suspension point
            // mid-lock-hold, releasing the lock exactly when the ladder
            // needs it; its partial legs are undone by the ladder's own
            // stop/start steps.
            val result = runSoftRestartLadder()
            Log.d(TAG, "Soft restart verdict: $result")
        }
    }

    /**
     * The crash-triggered relaunch (blueprint P0 item 1, ACRA
     * `ReportExecutor`'s shape): persist the crash marker, arm the
     * deterministic relaunch, then CHAIN to the previous handler so the
     * platform still records the crash and kills the process — the
     * handler's own work must never suppress the chain (every failure in
     * the block below is caught, and the chain call is outside it).
     *
     * The loop guard is [CrashRelaunchPolicy]'s: the counter persists in
     * [crashMarkerJournal] (written BEFORE the chained handler ends the
     * process), a crash after sustained clean uptime starts a fresh
     * series, loop crashes arm at [CrashRelaunchPolicy.relaunchDelayMs]'s
     * backoff, and past the max the handler stops arming entirely — the
     * OS sticky restart (blueprint resolved tension 1) is the remaining
     * tier until clean uptime or the app-start reset clears the counter.
     *
     * Ordering mirrors [restartApplication]'s schedule-before-quit: the
     * marker and the alarm are both on disk/in the AlarmManager before the
     * chained handler ends the process. An ungranted exact alarm throws
     * here — caught — and the sticky restart remains the fallback; the
     * crash chain itself is never skipped either way.
     */
    private fun installCrashRelaunchHandler() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        // Measured from install time (a few ms into onCreate): noise
        // against the 5-minute clean-uptime window, and the only clock the
        // handler can trust across process generations (elapsedRealtime
        // does not run during process death, only device sleep-off).
        val installElapsedMs = SystemClock.elapsedRealtime()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val previous = crashMarkerJournal.load()
                val uptimeMs = SystemClock.elapsedRealtime() - installElapsedMs
                val crashCount = CrashRelaunchPolicy.nextCrashCount(previous.consecutiveCrashes, uptimeMs)
                crashMarkerJournal.recordCrash(crashCount)
                val verdict = CrashRelaunchPolicy.decide(crashCount)
                if (verdict == CrashRelaunchPolicy.Verdict.GIVE_UP_STICKY_ONLY) {
                    Log.w(TAG, "Crash loop ($crashCount consecutive crashes); relaunch not armed, sticky restart only")
                } else {
                    runCatching {
                        AppRelaunch.schedule(this, CrashRelaunchPolicy.relaunchDelayMs(crashCount))
                    }.onFailure {
                        Log.w(TAG, "Relaunch schedule failed (${it.javaClass.simpleName}); sticky restart is the fallback")
                    }
                }
            } catch (e: Throwable) {
                Log.w(TAG, "Crash relaunch handling failed", e)
            }
            previousHandler?.uncaughtException(thread, throwable)
        }
    }

    /**
     * The crash counter's app-start reset (blueprint P0 item 1): a process
     * start that survives [CrashRelaunchPolicy.CLEAN_UPTIME_WINDOW_MS] is a
     * sustained clean run by construction — the coroutine's own survival is
     * the proof — so its counter and give-up state zero out and the next
     * crash starts a fresh series. A crash inside the window cancels this
     * coroutine with the process: the persisted counter keeps building,
     * which is the loop guard working.
     */
    private fun initializeCrashLoopReset() {
        appScope.launch {
            delay(CrashRelaunchPolicy.CLEAN_UPTIME_WINDOW_MS)
            crashMarkerJournal.reset()
            Log.d(TAG, "Crash counter reset after a clean uptime window")
        }
    }

    /**
     * The installation-scoped MQTT client id / HA unique-id stem. ANDROID_ID
     * is stable per app install; a read failure falls back to a persisted
     * random id — a constant would give every such install the same MQTT
     * client id, and the broker would keep kicking them off each other.
     */
    private fun deviceId(): String {
        val androidId = runCatching {
            android.provider.Settings.Secure.getString(contentResolver, android.provider.Settings.Secure.ANDROID_ID)
        }.getOrNull()?.takeIf { it.isNotBlank() }
        if (androidId != null) return androidId
        val prefs = getSharedPreferences(DEVICE_ID_PREFS, Context.MODE_PRIVATE)
        return prefs.getString(DEVICE_ID_KEY, null)
            ?: java.util.UUID.randomUUID().toString().also {
                prefs.edit().putString(DEVICE_ID_KEY, it).apply()
            }
    }

    /**
     * Boot-resume journaling is app-runtime composition, not screen state: the
     * journal must track the manager's live output flows even when no camera
     * screen has composed (headless start via the Web API or the tile), so the
     * boot receiver always reads the last observed stream state — all five
     * outputs, read off the one liveness inventory.
     */
    private val streamStateJournalWriter: StreamStateJournalWriter by lazy {
        StreamStateJournalWriter(
            journal = streamStateJournal,
            outputStates = streamingManager.outputActiveStates,
            scope = appScope,
            cameraAccessObservedOpen = cameraService.cameraAccessObservedOpen,
        )
    }

    private fun initializeStreamStateJournal() {
        streamStateJournalWriter.start()
    }

    /**
     * The dashboard gate's single writer. The setting-driven demands — the
     * automation rules', and the overlay's while streaming — are the settings
     * applier's rules, started with the rest of them in [onCreate]; the
     * monitor's inputs are therefore each owned by exactly one place.
     *
     * The gate is demanded by SSE client count, or a plain status GET inside
     * the pulse TTL. The loop is what expires the pulse — combine only
     * re-fires on value changes, so when the gate is held by the pulse alone
     * this sleeps out the remainder, re-runs the verdict at the deadline, and
     * releases the sensor; a fresh poll or an SSE join/leave re-fires the
     * combine and cancels the sleep.
     */
    private fun initializeLightSensorDemand() {
        appScope.launch {
            combine(lightSensorSseClients, lightSensorStatusPollMs) { clients, lastPoll ->
                clients to lastPoll
            }.collectLatest { (clients, lastPoll) ->
                while (true) {
                    val now = SystemClock.elapsedRealtime()
                    val demanded = LightSensorPolicy.dashboardDemand(clients, lastPoll, now)
                    lightSensorMonitor.setDashboardDemand(demanded)
                    if (clients > 0 || !demanded) break
                    delay((lastPoll + LightSensorPolicy.STATUS_PULSE_TTL_MS - now).coerceAtLeast(50))
                }
            }
        }
    }

    /**
     * The time-of-day scheduler is app-runtime composition, not screen state:
     * rules must fire even when no screen has composed (headless start via
     * the tile or the Web API). start() is idempotent and its immediate first
     * evaluation IS the boot catch-up — the persisted rules plus the fire
     * journal mean a process restart never replays an occurrence.
     */
    private fun initializeAutomationScheduler() {
        automationScheduler.start()
        automationEventWiring.start()
    }

    /**
     * Keep-awake is app-runtime composition, not screen state: the
     * security-phone use case needs the CPU awake while the screen is locked
     * — the automation engine is a 30-second poll loop with no alarms, and
     * without the hold a suspended CPU silently stops every rule, detection
     * path and stream at once. The hold rides the keep-awake setting (on by
     * default); quitting is the exit ladder's process death, which releases
     * every wakelock — the controller needs no teardown.
     */
    private fun initializeKeepAwake() {
        KeepAwakeController(powerManager, appScope)
            .start(settingsDataStore.live { it[keepAwakeEnabledPref] })
    }

    /**
     * The frame pump is app-runtime composition, not screen state: camera
     * frames must reach the streaming outputs even when no camera screen has
     * composed (headless start via the Web API).
     */
    private fun wireFramePump() {
        cameraService.setTimestampedFrameListener { yuvData, width, height, rotation, timestampNs ->
            streamingManager.pushFrame(yuvData, width, height, rotation, timestampNs)
        }
        cameraService.setCameraRebindListener {
            streamingManager.onCameraRebind()
        }
        // Detection events (motion + sound) dispatch through the coordinator:
        // schedule arming, bounded motion recording or the legacy auto-photo,
        // and the alert fan-out (webhook, MQTT, Web Push, local notification)
        // — never a screen's lifetime.
        streamingManager.setMotionListener { delta, zones, facts ->
            detectionCoordinator.onMotion(delta, zones, facts)
        }
        streamingManager.setSoundListener { rms -> detectionCoordinator.onSound(rms) }
        // Sound classification rides the same audio chunks: the coordinator
        // gates the feed on its own settings (feature + sound detection on)
        // and the classifier runs off the audio path — annotate-only, never
        // suppressing the RMS events above.
        streamingManager.setSoundClassificationTap { pcm16 ->
            detectionCoordinator.feedSoundClassification(
                pcm16,
                streamingManager.audioCaptureSampleRateHz(),
                streamingManager.audioCaptureChannelCount(),
            )
        }
    }

    /**
     * Tamper detection is app-runtime composition, not screen state: a power
     * cut must raise an event even when no screen has composed (headless
     * streaming via the tile or the Web API). The monitor only fires when the
     * setting is on and a stream is live — those gates read live, so the
     * collect runs for the process lifetime and stays inert otherwise.
     *
     * The response beyond the alert fan-out is [TamperResponsePolicy]'s,
     * executed here: flush the detection-event log to disk, and (when backup
     * is armed) cancel-and-re-enqueue every pending capture backup as an
     * expedited request that skips the LAN-only gate — the priority ladder
     * for a camera that may never see power again.
     */
    private fun initializeTamperMonitor() {
        TamperMonitor(
            isCharging = powerManager.isCharging,
            batteryPercent = { powerManager.batteryLevel.value },
            enabled = { settingsDataStore.tamperDetectionEnabled.value },
            isStreamActive = { streamingManager.isLiveStreaming() },
            onTamper = { batteryPercentValue -> runTamperResponse(batteryPercentValue) },
            scope = appScope,
        ).start()
    }

    /**
     * The sound-detection mic hold is app-runtime composition, not screen
     * state: arming detection from the Web API (or a settings sync) starts a
     * headless capture, and the foreground service must re-assert its
     * MICROPHONE type or the OS silences the capture. The manager's flow
     * flips only when the detection-only hold starts or stops, so the
     * re-assert runs exactly on those transitions.
     */
    private fun initializeDetectionMicWatch() {
        appScope.launch {
            streamingManager.isDetectionMicActive.collect {
                runCatching { streamingSession.refreshForegroundMicVerdict() }
                    .onFailure { android.util.Log.w("MainApplication", "Mic verdict re-assert failed: ${it.message}") }
            }
        }
    }

    /**
     * The detection camera hold is app-runtime composition, not screen state:
     * armed motion detection samples analysis frames, so it takes a camera
     * keep-alive and the camera-typed foreground promotion of its own instead
     * of depending on a live stream, a recording, or a visible activity to
     * keep the camera open. The manager's flow flips only when the persisted
     * toggle is applied, so the hold follows exactly those transitions — and
     * both ends are idempotent, so the placeholder-first emission a cold
     * start can carry is harmless.
     */
    private fun initializeDetectionCameraWatch() {
        appScope.launch {
            streamingManager.motionDetectionArmed.collect { armed ->
                runCatching {
                    if (armed) {
                        streamingSession.holdCameraForDetection()
                    } else {
                        streamingSession.releaseDetectionHold()
                    }
                }.onFailure {
                    android.util.Log.w("MainApplication", "Detection camera hold failed: ${it.message}")
                }
            }
        }
    }

    /**
     * The unlock heal is app-runtime composition, not screen state: a stream
     * started while the device was locked (dashboard, tile, boot resume) may
     * have had its camera bind denied, and the earliest retry cue is the
     * keyguard dismissal — not the next app-visible resume, which may never
     * come on a headless mount. Best-effort and idempotent: a still-denied
     * bind leaves the blocked-by-lock flag standing for the resume seam or
     * the lock-bypass shim, and the streaming promotion re-assert rides
     * along.
     */
    private fun initializeUnlockHeal() {
        appScope.launch {
            keyguardMonitor.unlockEvents.collect {
                runCatching { streamingSession.reassertStreamingForegroundIfActive() }
                runCatching { streamingSession.rebindOnUnlock() }
            }
        }
    }

    private fun runTamperResponse(batteryPercentValue: Int?) {
        val verdict = TamperResponsePolicy.decide(
            backupEnabled = settingsDataStore.backupEnabled.value,
        )
        // The alert fan-out (webhook/MQTT/notification/deterrence + the event
        // log entry) first — the response below preserves what it produces.
        detectionCoordinator.onTamper(batteryPercentValue)
        appScope.launch {
            // The tamper event's own record persists inline; the flush is the
            // guarantee that the log's whole current state is on disk before
            // the power can die.
            if (verdict.flushEventLog) {
                runCatching { detectionEventStore.flush() }
                    .onFailure { android.util.Log.w("MainApplication", "Event-log flush failed: ${it.message}") }
            }
            if (verdict.expediteBackup) {
                runCatching {
                    BackupWorker.expeditePending(
                        this@MainApplication,
                        captureHistoryStore.history.value.map { it.filePath },
                    )
                }.onFailure {
                    android.util.Log.w("MainApplication", "Tamper backup expedite failed: ${it.message}")
                }
            }
        }
    }

    /**
     * Widget state honesty beyond its own taps: a stream toggled from the
     * Quick Settings tile or the Web API must not leave the home-screen
     * widget's label stale, so the manager's per-output liveness inventory
     * re-renders the widget on every transition. The refresh is idempotent
     * and cheap, and the inventory covers all five live outputs — a
     * push-only stream must not leave the widget reading "Idle" while
     * [StreamingManager.isLiveStreaming] is true. The values are ignored
     * here: any liveness change is only the trigger.
     */
    private fun initializeWidgetRefresh() {
        appScope.launch {
            streamingManager.outputActiveStates
                .collect {
                    // A widget re-render must never take the process down
                    // (an appWidgetHost in a dead state must not crash a live
                    // stream); the next transition re-renders anyway.
                    runCatching { StreamWidgetProvider.refresh(this@MainApplication) }
                        .onFailure {
                            android.util.Log.w(
                                "MainApplication",
                                "Widget refresh failed: ${it.message}",
                            )
                        }
                }
        }
    }

    override fun newImageLoader(context: Context): ImageLoader {
        return ImageLoader.Builder(context)
            .components {
                add(VideoFrameDecoder.Factory())
            }
            .crossfade(true)
            .build()
    }

    /**
     * Startup auto-check: only the gating (24h clock + enabled flag) and the
     * delay live here — the check itself is [UpdateCheckPipeline]'s, shared
     * with the manual check, and its outcome needs no UI on startup.
     */
    private fun initializeAutoUpdateCheck() {
        // The fdroid flavor ships without the self-updater (F-Droid policy);
        // its update surfaces are disabled at the composition root.
        if (!com.raulshma.lenscast.BuildConfig.SELF_UPDATE) return
        appScope.launch {
            delay(3_000)
            val enabled = settingsDataStore.updateAutoCheckEnabled.first()
            val lastCheck = settingsDataStore.updateLastCheckTime.first()
            if (!UpdatePolicy.shouldAutoCheck(lastCheck, enabled)) return@launch
            updateCheckPipeline.runCheck()
        }
    }

    // ── the reliability relay ([ReliabilityRelay], the runtime service's
    // narrow entry): each delivery routes ONE fired recovery event to the
    // lever that answers it — which controller runs and what the re-arm
    // reads are composition-root decisions, and the failure tolerance the
    // service used to wrap per call lives here, keeping the service's
    // dispatches bare and the log messages where the levers are owned.

    override fun onHeartbeatDelivered() {
        heartbeatController.onHeartbeatFired()
    }

    override fun onDeathRecoveryLanded(rearmPersistedOutputs: Boolean) {
        // rearmPersistedOutputs marks the restart-recovery landings
        // (relaunch alarm / sticky restart) — a new death event for the
        // FSI prompt's once-per-death debounce; heartbeat and server-start
        // landings continue the current episode.
        runCatching { fsiResumeController.onServerOnlyLanded(newDeathEvent = rearmPersistedOutputs) }
            .onFailure { Log.w(TAG, "FSI resume evaluation failed: ${it.javaClass.simpleName}") }
        if (rearmPersistedOutputs) rearmPersistedOutputs()
    }

    override fun onStreamingPromotionDenied() {
        runCatching { lockBypassController.requestWake() }
            .onFailure { Log.w(TAG, "Lock bypass dispatch failed: ${it.javaClass.simpleName}") }
    }

    override fun onUserSwipedAway() {
        runCatching { streamStateJournal.markUserStopped() }
            .onFailure { Log.w(TAG, "Failed to record user-stopped intent: ${it.javaClass.simpleName}") }
    }

    /**
     * The post-death output re-arm (the dashboard's App-Restart promise:
     * "streams re-arm from their persisted settings"). The foreground
     * promotion in the runtime service brings the PROCESS back; the whole
     * re-arm ordering — disk-read enables, journal guard, verdict,
     * land-on-gates, execute — is [ResumeController]'s
     * ([ResumeController.Source.Relaunch]; its class KDoc carries the
     * land-before-execute contract this seam shipped a bug across once).
     * This wrapper owns only the failure tolerance the relay contract
     * puts on the implementation: a throw anywhere in the re-arm is caught
     * and logged, leaving the server-only recovery the promotion already
     * landed — and the ordering itself is untouched by it.
     */
    private fun rearmPersistedOutputs() {
        appScope.launch {
            runCatching { resumeController.resume(ResumeController.Source.Relaunch) }
                .onFailure {
                    Log.w(TAG, "Relaunch re-arm failed: ${it.javaClass.simpleName}")
                }
        }
    }

    /**
     * The hosted recording's one ask of the runtime host: gain the MICROPHONE
     * type on the promotion the take runs inside, and answer whether it landed.
     *
     * A hosted take cannot promote anything itself — it exists precisely
     * because a while-in-use `startForeground` on a newly started service is
     * refused from the background. The host, already foreground, may be
     * re-typed freely, so the path is: the backend takes the mic lever (which
     * [StreamingManager.microphoneTypeNeeded] now counts), this re-asserts the
     * host's promotion so the next typed start carries MICROPHONE, and the
     * published standing is awaited as the confirmation. A false answer means
     * the re-type did not land in time and the take records silently rather
     * than opening the mic with no while-in-use grant.
     */
    private suspend fun ensureHostMicrophoneStanding(): Boolean =
        withTimeoutOrNull(HOST_MIC_STANDING_TIMEOUT_MS) {
            streamingSession.refreshForegroundMicVerdict()
            com.raulshma.lenscast.streaming.RuntimeForegroundStanding.standing
                .first { it.cameraTyped && it.includeAudio }
        } != null

    companion object {
        private const val TAG = "MainApplication"
        private const val DEVICE_ID_PREFS = "lenscast_device_id"
        private const val DEVICE_ID_KEY = "fallback_device_id"
        private const val HOST_MIC_STANDING_TIMEOUT_MS = 2_000L
    }
}
