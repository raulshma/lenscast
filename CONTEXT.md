# CONTEXT.md — LensCast Domain Glossary

Domain language for LensCast: an Android app that turns a phone into a streaming
camera, serving video/audio to browsers (HTTP/MJPEG + Web API) and RTSP clients.

## Terms

### Streaming Session
**`streaming/StreamingSession.kt`** — the single owner of the live-stream
choreography: wake lock, thermal monitoring, battery optimization, camera
keep-alive, foreground service, and watchdog. Interface is `begin()` (call once
the stream started; idempotent), `end()` (tears down only when no stream is
live), and `recover(tier)` (watchdog recovery for every tier — SOFT rebinds,
MEDIUM re-rolls the attach choreography, HARD does the full refresh — all
through the session's bounded Main seams; the watchdog keeps only the tier
decision, backoff, verification, and state publishing). `softRestart(steps)`
owns the soft-restart ladder's assembly the same way: the caller supplies
only the recording-stop/server-stop/re-arm steps (`SoftRestartSteps`), and
the session itself holds the choreography lock across the whole run, sets
the in-progress flag that keeps an idle server transition from dropping the
foreground service mid-ladder, and runs the camera rebind as its own SOFT
mechanics inside that hold (the locking `recover` from inside the ladder
would deadlock, so the lock's non-locking half and the lock itself are
private — no caller assembles the protocol by hand anymore; the heartbeat's
SOFT_RESTART tier and the dashboard route are one-call clients supplying
the same steps). `begin()` also carries
the foreground-service microphone verdict — `StreamingManager.microphoneTypeNeeded()`,
the one MICROPHONE-type fact (the shared mic capture, which covers SRT
indirectly through the encoded hub, *or* RTSP/RTMP/WHIP audio live — a capture
without the MICROPHONE type is silenced by the OS) — and re-asserts it when a
second output starts late.
On first stream attach, a ready, open foreground preview with analysis
and no pending resolution change can transfer to the keep-alive lifecycle
without reopening the camera. This still acquires the stream ref and starts
the foreground service. Recovery, exclusive sessions, and headless starts
keep the existing bind ladder.

The same foreground service has a server-only CONNECTED_DEVICE mode:
`ensureServerForeground()` / `stopServerForegroundIfIdle()` keep the running
web server (and its outbound alert delivery) out of the background-network
firewall between streams; `end()` hands the one notification slot back to
that mode when the server survives, or stops the service when it does not.
The session also owns armed detection's **camera hold** —
`holdCameraForDetection()` / `releaseDetectionHold()` take one keep-alive ref
of the detector's own plus the camera-typed **surveillance** promotion
(`StreamingService.ACTION_SURVEILLANCE`) that keeps that camera lawful once the
app is no longer visible (issue #30). The hold is independent of `active`: a
session ending hands the slot to surveillance instead of server-only, an idle
server transition never stops the service while it stands, and
`reassertDetectionForegroundIfHeld()` is the visible-resume retry for a
promotion the while-in-use policy denied in the background. Only a promotion
Android refused in the background is tolerated — the hold still stands, and
the ref keeps the camera bound the moment anything makes the app eligible.
Every idle foreground handoff goes through `idleForegroundAction()`, so a
detection hold can never be downgraded to CONNECTED_DEVICE (that re-typing is
what severs while-in-use camera access).
A hosted or pre-roll take also retains the camera-typed foreground
promotion through finalization. The recording owns its own camera binding.
Ending streaming or disarming detection cannot downgrade that promotion
until the recorder releases it. A refused microphone upgrade leaves the
existing camera grant intact so the take can proceed silently.
Web API Stream
Handler, CameraViewModel, and StreamWatchdog are one-call clients — none of
them hand-roll the choreography anymore.

### Server Foreground Controller
**`streaming/ServerForegroundController.kt`** - maps
`StreamingManager.isServerRunning` to the session's server-only foreground
mode and provides the visible-resume `sync()` retry when Android denies a
background foreground-service start. It owns only that runtime-state bridge;
the session still owns every foreground intent and stream-mode transition.
It is separate from Settings Applier because server state is runtime state,
not a persisted setting.

### Settings Applier
**`settings/SettingsApplier.kt`** — the single owner of "persisted settings →
runtime" application. It collects the store's placeholder-free `live { … }`
projections (Store Hydration below) and applies their values to the
StreamingManager, CameraService, Stream Watchdog, and the MQTT
alert publisher's connection lifecycle. Every other
module (ViewModels, Web API Settings Handler) only *writes* settings to the
store; nobody else applies persisted settings. Direct runtime calls that are
*not* settings changes (session begin/end via the Streaming Session, mic
arbitration in RecordingService, camera rebinding) are allowed to bypass it.
Two persisted values are deliberately not pushed at all: the motion cooldown
and the motion post-roll are consumed per step (a motion session's quiet time
and its clip's run-on), so the Detection Coordinator reads them off the store
at every step — there is no runtime copy to keep in step.
The torch convergence's persistence rides a narrowed torch-fact seam
(`setTorchFactPersister`, wired at start): the CameraService hands over only
the converged `Boolean` LED fact and the Applier folds it into the store's
field-level write (`updateCameraSettings`) — the old whole-document save of
the collector's snapshot could overwrite a second camera write landing
milliseconds later (issue #25).
One documented second application path exists for camera controls: gesture /
quick-setting updates apply to the CameraService *before* persisting (for
responsiveness) and the Applier re-applies after persistence — camera-control
application is idempotent, so the overlap is harmless and intended. The
Automation Test's restore is the third: after persisting the rewind it JOINS
the applier's in-flight camera apply (`flushCameraApply`) and then applies the
restored settings itself (`applyCameraSettingsNow`) — a restore that only
persists leaves the live camera at the fired state until an async emission
happens to reach it, so restore drives the live session in the same call,
through the applier's own mutex. Its arm-time snapshot reads the store from
disk (`settingsFromDisk`), not the shared flows' lagging `.value`, so a test
armed right after another restore snapshots the restored world — with one
deliberate exception: the torch toggle comes from the live CameraService
fact (`isTorchOn`), because live-only writers (deterrence coordinator,
`SET_TORCH`) diverge from the stored intent by design, and a
store-answering snapshot rewound the LED to the wrong state (the 0.2.2
on-device repro); torch strength stays the stored intent, which no live
flip ever carries. The RTSP
group is one `live` projection — the independent `rtspTlsEnabled` flag
(issue #18's decoupled RTSPS) applies through its own single-projection
collector onto `StreamingManager.setRtspTlsEnabled` (an early-return
no-op when unchanged). The
Boot Receiver Gate (issue #29) is a rule of the same single-flow shape:
the resume-on-boot setting owns the manifest-registered `BOOT_COMPLETED`
receiver's component state through `streaming/BootReceiverGate`, and the
applier is that gate's only writer. Its rule collects `live { it[resumeStreamsOnBootPref] }`: the first
emission is the DISK truth, so an opted-in user's receiver is never
flipped off and on again by the descriptor default (off) on every cold
start — one apply, and nothing skipped, neither positionally (`drop(1)`,
which discards a toggle landing between a disk read and a subscription)
nor by value (`dropWhile`, which re-applies the default when two reads
interleave). That first apply is also what an upgrade lands, since the
receiver shipped manifest-enabled before the gate and a user with the
setting off must have the explicit DISABLED state written once. Emission
position and value are never hydration signals; the disk read behind
`live` is.
The push outputs' apply-now seam (issue #41) is the fourth application
path: the RTMP/WHIP/SRT collectors' bodies live in three private named
applies (`applyRtmp`/`applyWhip`/`applySrt` — the target, and WHIP's token
and STUN, land first and the enable after), and
`applyPushSettingsNow(id)` runs the same function over ONE untorn
`read { … }` pass (the output's enable and its target fields together). It is the resume's push landing: a push start is refused unless the
output's enable AND its target are already on the manager, and in a fresh
process neither is (see Stream State Journal). The light sensor's two
settings-driven inputs are applier rules too (the automation demand and
the overlay-while-streaming pair, moved from the composition root); its
dashboard pulse loop stays with the host — each monitor input has exactly
one writer. The automation executor and the Automation Test drive the
camera through the `CameraApplier` seam (`AppGraph.cameraApplier`): the
intent-honored apply, the flush join and the direct apply — never the
concrete applier, whose push landing (`applyPushSettingsNow`) stays
host-only for the resume re-arm.

### Settings Store
**`data/SettingsDataStore.kt`** — persistence for camera, streaming, watchdog,
auth, and update settings. The only writer-facing surface for configuration:
change a setting by saving it; the Settings Applier reacts. Every setting is
one `SettingPref` descriptor declaration (key, encode, decode, clamp; the
descriptor factories stay internal, while the descriptor class itself is
public because the settings screens' descriptor core names it in its
signatures) — the
encode/decode conventions (including the default-true vs default-false
boolean reads) and every numeric clamp through `StreamDefaults` live in the
descriptor mechanism, JVM-tested for round-trip and bounds; saver clamping is
the one home (watchdog setters no longer re-clamp). The four boolean/string
defaults the wire document publishes — `rtspBasicAuthCompat`,
`watchdogEnabled`, `mjpegStaleReapEnabled` and `rtspInputFormat` —
are named constants in `StreamDefaults` (`RTSP_BASIC_AUTH_COMPAT_DEFAULT`,
`WATCHDOG_ENABLED_DEFAULT`, `MJPEG_STALE_REAP_ENABLED_DEFAULT`,
`RTSP_INPUT_FORMAT_AUTO`) referenced by BOTH the descriptor here (the last
via `RtspInputFormat.AUTO`, whose name a test pins to the constant) and the
`StreamingSettingsDto` default argument — a documented default must equal
the store default, because PUT writes only touched keys and GET is built
from prefs, so the DTO default is the published truth, never a write
fallback; `StoreDefaultsTest` pins every `Plain` catalog entry's descriptor
default to the `StreamingSettingsDto()` default. One descriptor per key:
the composite `cameraSettingsPref` owns frame rate and night-vision mode, and
no second descriptor or dead pref trio survives over the same keys. The
camera composite's encode clamps the same way — focus distance, color
temperature, zoom ratio, and frame rate coerce into their `CameraSettings`
persistence bounds and a non-positive manual ISO/exposure time persists as
auto, whatever the writer (in-app editor, automation merge, or the web
rebuild through `streaming/web/CameraFieldCatalog`, the camera twin of
`StreamingFieldCatalog`) — with exposure compensation the one deliberate
exception: the store persists it verbatim because the in-app slider spans
the device's live AE range (the Camera Control Plan clamps to that range at
apply), while the web catalog keeps the ±12 clamp at its boundary. The
catalog also declares the torch pair its one exclusion: no torch fields
ride the camera DTO, so a web rebuild carries the stored pair verbatim and
convergence stays the applier-side verdict.
Overlay/masking saves go
through the pure
`OverlaySettings.normalized` / `MaskingZone.normalized` — "persist a valid
value" is the store's invariant, so ViewModels and the Web API Settings
Handler write raw values and no caller pre-guards. One field-level write
seam exists beside the whole-document savers: `updateCameraSettings(transform)`
runs the transform against the DISK truth inside ONE `dataStore.edit {}`
pass and encodes through the same `cameraSettingsPref` descriptor — the
write seam for writers that hold one field's fact instead of a document
(the torch convergence's `Boolean` fact, issue #25), where a
whole-snapshot write would clobber a concurrent camera write landing
milliseconds later. Masking-zone lists
serialize through App Json (a Moshi codec with the legacy org.json field
names kept decode-compatible), not a second JSON stack. Enum strings parse
through the one `core/EnumParsing.parseEnum(name, fallback)` with each
site's fallback an explicit argument. Each setting is share-in'd exactly
once, inside the store — memoized per descriptor behind `shared(pref)` —
and exposed as a `StateFlow` for rendering: the settings screens'
`SettingsSource` (`flow(pref)` over the same memoized instance), and
Web API handlers, read those flows directly, no
re-wrapping and no re-typed defaults. Beside the shared flows the store
is the placeholder-free read/write capability acting code rides:
`live { … }` (a deduplicated projection of one `SettingsDocument`),
`read { … }` (one untorn pass), and descriptor `set`/`update` writes —
every `*FromDisk()` twin is a one-line delegate to them. The DataStore
itself is a constructor parameter (production keeps the process-wide
delegate; a test hands in a private file), so tests never share the
delegate's singleton file. The screens hold no mirror state
(and no pass-through ViewModel): the source is a graph-scoped singleton
passthrough, so it needs no lifecycle. Auth settings are a plain value type; hashing/verification lives in
Stream Auth Crypto. RTSP TLS is its own `rtsp_tls` flag, not a derived read:
at first store construction a pure one-time migration seeds it from the HTTPS
flag's stored value (existing installs keep their scheme; new installs start
plaintext), and from then on the two toggles are independent (issue #18).

### Camera Field Catalog
**`streaming/web/CameraFieldCatalog.kt`** — the camera settings section's
wire↔domain mapping, the camera twin of `StreamingFieldCatalog`: each of
the camera DTO's sixteen fields is one `Convention` entry (wire key,
domain field, DTO accessor, per-field convention), folded generically by
`decode` (stored document → DTO through the production adapter) and
`rebuild` (merged DTO over the stored document, so omitted or unparseable
fields keep their stored values and only sent fields move). The
conventions mirror the hand ladder they replaced: tolerant enums fall
back to the stored value, the nullable manual axes (iso / exposureTime)
copy raw with the store encode folding non-positive to auto, and the
other bounded numerics copy raw to the store encode clamp on save (see
Settings Store). The torch pair (`torchEnabled` / `torchStrength`) is the
one declared exclusion (`excludedDomainFields`): the DTO carries no torch
fields, so a rebuild carries the stored pair verbatim and convergence
stays `CameraService.applySettings`' job. Exposure compensation is the
one clamp exception: its ±12 clamp stays at this web boundary because the
store persists verbatim for the in-app slider's device-range span (see the
EV entry's KDoc; the web slider in turn offers the device∩±12 intersection
until the bound widens — see Custom Section Fields). Completeness is
gated by `CameraFieldCatalogTest`, which derives both key sets (the DTO
adapter's wire keys and `CameraSettings`' fields) and fails on a field
added on either side without an entry or a declared exclusion.

### Recording Controller
**`capture/RecordingController.kt`** — the single owner of recording state and
start/stop/schedule choreography *and* of the bounded-recording policy: a
config with `durationSeconds` auto-stops and optionally repeats, no matter
which client started it (camera screen, capture screen, Web API) and
independent of any screen's lifetime. The policy's verdicts (arm, auto-stop,
repeat re-arm and fire, stop-survival) are the pure Recording Duration
Policy, event-sequence-tested; the controller keeps the lock, jobs, epochs,
and intent construction. Its `RecordingState` flow (Idle /
Scheduled / Recording with startedAtMs, config, finalizing) is the only public
truth about recording: CameraViewModel, CaptureViewModel, and the Web API
Recording Handler all observe it, and none keep optimistic copies. The
Continuous Recording Controller is one more client of the same public
surface — it watches the state flow and starts/stops the loop through
`start`/`stop` like any screen would. The
RecordingService is the truth source — it reports transitions through
`RecordingBackend.Callbacks`, which the controller itself implements (its
overrides delegate to the `onService*` bodies), and the controller owns
intent construction and delay-until scheduling. `RecordingConfig`'s companion owns the
capture-screen bounds (`MAX_DURATION_SECONDS` / `MAX_REPEAT_SECONDS`) and the
pure `scheduledStartFor` wall-clock rollover (today, else tomorrow) the
capture screen schedules through. `extendTo(stopAtMs)` is a motion session's
moving deadline: a live bounded recording's armed auto-stop is re-aimed to
it, a start still on its way takes it as the deadline its confirmation arms
to (`pendingStopAtMs`), and a deadline already passed stops the recording
through the same policy path as a natural end — it reads as an auto-stop
everywhere, so the continuous loop does not mistake it for a user's stop.
`start` answers with a `RecordingStart` verdict rather than Unit (issue
#31): `Accepted` (launched, or armed for its scheduled time),
`AlreadyActive` (a recording is live, or another start or a fired schedule
is already on its way), `StillFinalizing` (a live recording or an unconfirmed
start has had `stop` requested, or its drain is reported), or `StartDenied`
(the system refused the service launch — nothing is on its way). Verdict,
bookkeeping, and launch are one lock turn, and a refused start cancels
nothing: a start over a live recording used to cancel that recording's own
auto-stop and repeat (a bounded take turned unbounded) while the Web API
answered `success:true` for a start the service then dropped. `startInFlight`
and `stopRequested` both retire only at `onServiceStopped()` (and `stop()`
marks `stopRequested` for a start still on its way too, refusing `start`
with `StillFinalizing` and `extendTo` with `false` until the service drains
or stops); a scheduled fire or repeat launch the system refuses returns the
controller to Idle (for a schedule) and writes `lastFailure` instead of sitting
silent. `lastFailure: StateFlow<RecordingFailure?>` records post-accept
failures (`onServiceFailed` from the service, or refused schedule/repeat
launches) with monotonic `atMs` timestamps and is never cleared.
`RecordingBackend` abstracts the active take's transport between the default
`RecordingService` intent backend, an optional `preRollBackendFactory`
(used when `RecordingConfig.usePreRollMuxer` is true, issue #35), and an
optional `hostedBackendFactory` (each factory receives the controller itself
as its `RecordingBackend.Callbacks`): all three report through
`onStarted`/`onFinalizing`/`onFailed`/`onStopped` and obey the same lock,
state, `extendTo`, `stop`, and `ContinuousRecordingController` arbitration.
`launchStartLocked` picks between them per start — pre-roll first (only it can
prepend the buffered seconds), then the hosted backend while
`tryHoldRecordingForeground()` reads true, else the service. The standing is read
per start, never latched, so a host that promotes mid-session (an armed
detector taking its camera standing) routes the very next take through it.
The host standing comes from Runtime Foreground Standing; see Hosted Recording
Backend for why the selection is not optional on stock Android.

### Pre-Roll Muxer Recorder
**`capture/PreRollMuxerRecorder.kt`** — in-process `RecordingBackend` for
pre-event + post-event motion/sound clips (`motionPreRollSeconds > 0`):
captures an atomic pre-roll snapshot and live AU tap from `EncodedPreRollBuffer`,
writes Annex-B H.264/H.265 video + AAC audio via `MediaMuxer` on a dedicated
`PreRollMuxer` writer thread (never stalling encoder drain threads on disk I/O),
rebases A/V timestamps via `MuxerPtsTimeline` from the first video IDR, rolls
cleanly at mid-clip encoder config changes, and publishes via
`CaptureVideoPublisher` before reporting `onStopped` so `linkClip` always
finds the history entry.

### Hosted Recording Backend
**`capture/HostedRecordingBackend.kt`** — the `RecordingBackend` that runs a
take *inside the runtime host's own foreground promotion* instead of promoting
a service of its own. It exists because of issue #30: on stock Android a
while-in-use `startForeground` is refused for a **newly started** service while
the app is in the background — the service start is allowed (the UID is already
in FGS state) but its while-in-use allowance is not (`allowWiu:-1`), so
`RecordingService`'s CAMERA promotion threw `SecurityException` and the clip
was lost. An already-foreground service may be re-typed freely. Measured on
Android 17 / SDK 37 (Galaxy S24 FE, `user` build): a new service's CAMERA and
CAMERA|MICROPHONE promotions were both refused from the background, while the
host re-typed to CAMERA and then CAMERA|MICROPHONE from the same state without
trouble. "An FGS of that type is already running" is *not* an exemption.

So this backend takes no Intent and calls no `startForeground` at all: it runs
in-process on the app scope, posts an ordinary (non-foreground) notification on
the recording slot, and drives the shared Recording Take Session (below) —
the same `holds` ledger, the same order, the same
give-back-only-what-was-taken rule, so a start that fails partway never tears
down what was holding the camera before it. The write seam is the session's:
plaintext rides MediaStore directly, encryption rides a temp file promoted
through `EncryptedMediaSink` on Finalize. Camera work marshals to Main
through a `Handler`, matching the service's threading. What this backend
still owns is only the hosted shell around the session: the two-hop start
below, the microphone claim, and the ordinary-notification hooks (the
channel created per start, notification posted instead of promoting,
cancelled at teardown).

The one behaviour that differs is audio: a hosted take can only capture the
microphone when the host's promotion carries the MICROPHONE type. The
**claim precedes the ask** — `claimHostMicrophone` sets
`setRecordingAudioCaptureActive(true)` *before* awaiting
`ensureHostMicrophoneStanding()`, because the host's `microphoneTypeNeeded()`
verdict is what decides whether its next typed promotion carries MICROPHONE;
a claim taken after the ask leaves the host camera-only and every hosted clip
silent. MainApplication's seam refreshes the session's mic verdict and awaits
the standing past a 2 s timeout; a claim the host could not honour is
released there and the take degrades to a silent clip. A lost clip is the
failure this whole path exists to remove; a silent one still records the
event.

`start` is two hops — `beginStart` on Main runs the phase guard first (a start
landing on a draining take claims nothing), then the mic claim and host
re-promotion off-main, then the session back on Main. `startPending` /
`stopBeforeStart` close the window that opens between them: a stop landing
while the mic standing resolves has already reported `onStopped`, so the take
must never come live behind it. The session's stop-while-idle hook records
that verdict (`stopBeforeStart = startPending`), and a start dropped behind
it hands a pre-claimed mic back through the session unless the live take
holds the claim.

### Runtime Foreground Standing
**`streaming/RuntimeForegroundStanding.kt`** — the runtime host's typed
foreground promotion as one process-level truth: `ForegroundStanding(mode,
includeAudio)` with `cameraTyped` true only for `Streaming`/`Surveillance`
(`ServerOnly` is CONNECTED_DEVICE and carries no while-in-use grant), held in
`RuntimeForegroundStanding`'s `StateFlow` with a `holdsCameraTypedForeground`
shortcut. It is process state, not object state, because the platform grants
the standing to the UID and `StreamingService` is OS-instantiated — the
app-scoped recording path owns no reference to it, so the promotion it landed
is only observable through a shared holder. The single writer is
`StreamingService`: `promote()` records only what the typed `startForeground`
actually landed (and `includeAudio` is gated on `MicAccess.isGranted`, so the
standing names the platform's grant, not the request), and `onDestroy` clears
it — the same funnel that removes the notification, so the two can never
disagree about whether a grant is live. Its reader is Recording Controller's
`tryHoldRecordingForeground`, which decides whether a recording may promote a
service of its own at all.

### Capture Video Publisher
**`capture/CaptureVideoPublisher.kt`** — shared temp-MP4 publish ladder for
`TimelapseComposer` and `PreRollMuxerRecorder`: promotes assembled `.mp4` files
through `EncryptedMediaSink` when media encryption is enabled, plain MediaStore
`Movies/LensCast/` on API 29+, or the legacy public Movies directory pre-Q,
deleting partial MediaStore rows on write failure.

### ClipRecorder
**`capture/ClipRecorder.kt`** — the slice of the Recording Controller that
runs a bounded clip: its `state` flow, a `start`, and `extendTo`, the re-aim
of a running clip's end to a moving deadline. `RecordingController` is the
one implementation; the Detection Coordinator is typed against this so its
motion-session tests drive a fake instead of a service, and so nothing in
the session choreography can reach a stop, a schedule, or a repeat — a
session only ever starts a clip and moves its end. `start` returns the
controller's `RecordingStart` verdict, and the coordinator opens a clip
session only for `Accepted`: a refused start (another recording is live,
the previous one is draining) claims no clip, no "recording" action in the
event log, and no extension on a later episode.

### Recording Take Session
**`capture/RecordingTakeSession.kt`** — the one take lifecycle behind
Recording Service and Hosted Recording Backend, which were ~290-line
copy-paste twins before this extraction (issue #30's ledger rules existed in
both copies). The session owns the phase shadow (Idle/Recording/Finalizing —
never Scheduled; scheduling stays in the controller), the `holds` ledger in
take order (mic, keep-alive, exclusive session, recording bind), the write
seam (plaintext to MediaStore; encryption via a cache-dir temp promoted
through `EncryptedMediaSink` on Finalize), and every ladder: the start
ladder with the bind on the ledger *before* `bindRecording()`, the stop
drain (including the report-anyway wedge-avoidance for a stop aimed at a
stale take), the finalize/publish ladder (encrypted-temp promotion, history
entry with the config's trigger stamped at creation, `BackupWorker.enqueue`,
failed-row delete), and the teardown tail (ordered give-back — audio,
exclusive session, keep-alive, binding — each release best-effort, a re-run
a no-op). `retire()` is the destroy ladder (retired flag first, recorder
stop unless already draining, temp cleanup, hold release, single stopped
report; no epilogue), and a late Finalize after it returns without touching
holds, files, or the controller. Threading is the contract both transports
already had: entry points are main-thread-written (service intents and
lifecycle arrive on Main; the hosted backend marshals through its Main
`Handler`), only the encrypted promotion runs on the injected scope and
hops back to Main. Transitions report through `RecordingBackend.Callbacks`;
collaborators are constructor-explicit (the streaming manager as a
resolve-on-use lambda, for the composition root's lazy cycle) — the session
never casts a context to a graph. Everything genuinely different between
the transports enters through its `Hooks`, each with a real service adapter
and a real hosted adapter: notification build, promotion (typed
`startForeground` vs an ordinary post inside the host's standing), teardown
epilogue (`stopForeground` + `stopSelf` vs notification cancel),
start-failure cause mapping (`foreground_start_refused` vs the simple
name), the stop-while-idle window (the service has none; the hosted backend
records `stopBeforeStart`), and the log tag. The shared behaviour is pinned
once by `RecordingTakeSessionTest`; each adapter's suite pins only its own
differences.

### Recording Service
**`capture/RecordingService.kt`** — the foreground service holding the live
recording. Stateless to consumers: every transition is reported to the
Recording Controller. Camera binding goes through CameraService's
`bindRecording()` seam — it never touches the provider or the use-case
getters. It resolves its collaborators through Recording Host and hands them
explicitly to the shared Recording Take Session (above), which keeps a
ledger (`holds`) of what the current recording took — the mic, the
keep-alive, the exclusive session, the recording bind — and the one
teardown ladder (a normal finish, a failed start, a destroy mid-recording or
mid-drain) gives back exactly what is on it, each release best-effort, so a
re-run is a no-op. Issue #30: a start whose foreground promotion Android
refused ran the whole ladder anyway, before it had touched the camera at all —
it dropped the live stream's keep-alive, ended a session it never began, and
rebound the stream's camera, so the camera closed the moment a background
start was refused. The bind goes on the ledger *before* `bindRecording()`
because the seam's own ladder unbinds the standard session before each
attempt: a refused bind owes the `unbindRecording()` rebind. `onDestroy`
calls the session's `retire()`, which sets a `retired` flag first and runs
the same hold-release + temp-cleanup + single `onServiceStopped()` ladder
for both `Phase.Recording` (stopping the recorder first) and
`Phase.Finalizing` (leaving the camera holds no longer leaked); the CameraX
`Finalize` handler delegates to `onFinalized`, which returns early without
touching holds, files, or the controller once `retired`. Late failures are
reported through `onServiceFailed` at three sites: `cleanupFailedStart(cause)`
(`start_failed`), errored Finalize (`recording_error`), and the busy
`startRecording` return (`start_dropped`). The service's own remainder is
the adapter shell around the session: the intent surface, the typed
CAMERA `startForeground` promotion hook, the `foreground_start_refused`
cause mapping, and the `stopForeground` + `stopSelf` teardown epilogue.

### Recording Failure
**`capture/model/RecordingFailure.kt`** — pure value types and CameraX error
mapping for post-accept recording failures: `RecordingFailureReason`
(`start_failed`, `recording_error`, `start_dropped`), `RecordingFailure(reason,
detail, atMs)`, and `RecordingFailurePolicy` (mapping CameraX
`VideoRecordEvent.Finalize` error codes to wire names alongside detail tokens
`foreground_start_refused`, `camera_bind_refused`, and `launch_refused`).
Pure JVM with no Android/CameraX dependencies; `RecordingFailurePolicyTest`
pins the integer error codes against CameraX.

### Recording Host
**`capture/RecordingHost.kt`** — the application as the Recording Service
sees it: the six app-scoped collaborators one recording reads
(CameraService, StreamingManager, SettingsDataStore, the media key
provider, CaptureHistoryStore, RecordingController), and nothing wider.
The service casts its application context to this — never the full AppGraph
— the same narrowing the runtime service gets from its relay seam, so what
a start depends on is spelled in one interface and a Robolectric
application can implement it. MainApplication satisfies it with the graph
`val`s it already has; `RecordingServiceTest`'s harness application is the
test twin, with the camera seam keeping the real ref-count arithmetic so
"what is still held" reads off the numbers issue #30 corrupted.

### Capture Media Resolver
**`capture/CaptureMediaResolver.kt`** — the one scheme ladder behind a
history `filePath`: content:// vs file:// vs a plain existing path, for
`openStream` / `displayModel` / `exists` / `delete`, with the
contentResolver injected so the classification is JVM-tested. GalleryMedia,
the Web API Gallery Handler, PhotoCaptureManager, and CaptureHistoryStore's
delete/exists all delegate instead of re-rolling the ladder.
`CaptureMediaFormat`'s rooted relative-path accessors are the single
derivation of `Pictures/LensCast/` / `Movies/LensCast/`, so the MediaStore
writes and the store's queries can no longer drift.

### Scheduled Recording UI
**`capture/ScheduledRecordingUi.kt`** — the pure state→UI mapping for the
capture screen's schedule surface, in two shapes: `scheduledUiModel(state)`
(the controller's `RecordingState` → startAtMs / canCancel / isScheduled) and
`scheduleRowUi(state, draftStartMs)` — the whole schedule row in one verdict:
the "Start: HH:mm" label (the screen keeps no `SimpleDateFormat`), the
armed-vs-draft merge (armed wins), trash-button canCancel, and the
Schedule-vs-Start-Now button verdict. The screen renders the model's answers
and its trash button cancels through the Recording Controller — the old draft
copy of the schedule (which let an armed job fire after "clear") is gone.

### Recording Duration Policy
**`capture/model/RecordingDurationPolicy.kt`** — the pure decision core of
the bounded-recording cycle: whether a config arms the policy at all
(`shouldArm`), the auto-stop timing and its post-delay fire gate (composed
off one stop deadline, `stopAtMs`: the config's own duration, unless an
extension arrived while the start was still on its way), the
repeat re-arm verdict after an auto-stop, the repeat fire triple-check
(superseded job / bumped epoch / not-Idle never restarts over a live
recording), and `doesRepeatSurviveStop(cause)` — a stop report survives the
armed repeat only when it is the policy's own AUTO stop, never a
USER-initiated or externally-reported one. Recording Controller keeps the
lock, the coroutine jobs, the epoch bookkeeping, and intent construction;
every non-obvious conditional in its arm/stop paths consults this policy, so
the user-stop vs auto-stop vs repeat-fire races are pinned by event-sequence
JVM tests instead of living only in comments.

### Continuous Recording Policy
**`capture/model/ContinuousRecordingPolicy.kt`** — the pure decisions behind
NVR-style loop recording. Chaining is deliberately not re-implemented: the
segment config (`segmentConfig`) sets `repeatIntervalSeconds > 0`, so the
Recording Duration Policy's bounded+repeat machinery re-starts each segment,
and this policy only decides the initial arm (feature on, controller Idle),
the disable-time teardown (only a loop the controller armed goes down with
the toggle — a user's own recording is never stopped by a setting flip), the
5 s idle grace that separates a broken chain from the healthy one-second
repeat gap, and the user-stop suppression model — a stop sets a
suppressed-until stamp and arming stays blocked for the 60 s cooldown.

### Continuous Recording Controller
**`capture/ContinuousRecordingController.kt`** — keeps the loop alive over
the Recording Controller's public API (no new service, no RecordingService
contact), hosted at the Streaming Manager but owned by the capture module.
The enable flag, segment length and audio preference come from one
`SettingsDataStore.live` projection so the first segment uses the complete
saved edit, including on cold start. It combines that projection with the
controller's `RecordingState` flow, treats any live recording as the loop
(never double-starts over a user's own start), stops the loop when the
toggle goes off, and repairs the chain when an Idle outlives the grace
window — respecting the suppression cooldown before re-arming, with the
re-arm verdicts re-read at fire time so a toggle flip or user start landing
during the wait wins. The `ours` flag follows the controller's start
verdict: it is written only when `start` answered `RecordingStart.Accepted`,
so a refused arm — a user's recording went live first — never makes that
recording the loop's to stop.

### Detection Coordinator
**`capture/DetectionCoordinator.kt`** — the single owner of the
detection-event choreography: arm-schedule verdict, then dispatch — the
motion session's clip (started only from Idle) or the legacy auto-photo,
the webhook/MQTT/Web-Push/UnifiedPush/local-notification fan-out, the auto-siren/auto-torch
deterrence behind its cooldown, and the persisted event-log entry, all
reading one event-moment stamp and id so every sink reports the same
identity. Sound events ride the same choreography behind their own persisted
cooldown, with an opt-in bounded recording (`soundRecordingEnabled`, riding
the motion post-roll duration). Motion is not an event per episode, though:
the detector reports episode starts only (see Motion Detection), and
`onMotion` runs them through a *motion session* — the span in which
recurring motion is one event, alerted once and closed after the quiet time
(`motionCooldownSeconds`) has run out without motion. The decisions are
`MotionSessionTracker`'s (see Motion Session Tracker). With no session open,
an episode is an event only if the quiet time since the last one has passed:
one arriving inside it is dropped and never starts the clock over, and one
that is admitted spends the gap whether or not the gate takes it. With a
session open, every episode is that event's own motion — it holds the
session and runs its clip on, with no second alert and no second log entry.
Motion events additionally pass through the ML
object-detection gate when `mlDetectionEnabled` is on and the arm schedule is
armed. The gate only ever sees the motion detector's episodes, so with motion
detection off it never runs however its switch reads — the settings surfaces
keep that state from standing unsaid (see ML ↔ Motion Policy). The decisions
are `MotionGateTracker`'s (see Motion Gate Tracker);
the coordinator runs the ladder around them: a frame is classified off-path
(one worker thread, at most one classification per second) — the streaming
manager's retained analysis frame, which the frame path allocates fresh per
frame and never writes again, so a look's second frame and a re-check read
it off the gate's own timer and ML threads, and the ladder copies it before
inference; the gate's
second frame and its re-check are booked through a scheduler seam
(`gateScheduler` — a delayed launch on the dispatch scope by default), and a
re-check asks whether the motion is still under way (`motionEpisodeActive`,
the streaming manager's detector by default) before it spends an inference.
The gate is re-read at every step: switched off, or the schedule disarmed,
while it holds an episode — mid-look, or as a suppressed scene awaiting its
re-check — the episode passes ungated.

An open session bends the gate's verdicts to it. A pass holds it — there is
no second alert — and a suppression closes it: the scene the gate has now
twice called nuisance ends the session there, with the gate's re-check armed
as always and free to open a new session on a later pass. With the gate on
only a pass is trusted: an episode arriving inside the session is unverified
motion, and it moves the clip but not the close deadline. At that deadline
the scene gets its one look (`MotionGateTracker.onCheck`, down the same
ladder — one inference a second, two frames to a miss). A pass holds the
session a whole new quiet time; a miss closes it, and the next gap counts
from that close. The admission stamp moves with the look, so the close never
invites a second look at one scene, and a gate with no look to give — one
already under way there — holds the session until that verdict lands. So
the gate is consulted at most once per quiet time while motion goes on, and
a person arriving during lasting nuisance motion is still an alert.

An episode is reported once and may then run for minutes: while it is still
being sampled (`motionEpisodeActive`) a once-a-second heartbeat holds the
session and its clip as motion going on, and the first tick that finds the
episode over — or the session closed — stops it, so a brief episode costs
one tick and a quiet scene none. A session ends when its precondition
leaves: motion detection switched off closes it at once (a settings
collector — the detector stops with the setting, so no episode will come in
to end it), the arm schedule ending closes it at its next timer
(`sessionEndedMeanwhile`), and a stopping camera at the deadline, when the
frames stop coming. Each close publishes MQTT OFF; only a forced one ends
the clip, the rest let it run out the post-roll it has. The session's
timers — the close deadline, the sensor state's refresh, the heartbeat — go
through a scheduler seam of their own (`sessionScheduler`, a delayed launch
on the dispatch scope by default), each stamped with a generation: one that
fires after the session it was booked for has moved on does nothing.

The clip follows the motion, not the event: it starts when the session
opens (only from Idle, and only while motion recording is on and armed),
runs while motion recurs within the post-roll (`motionPostRollSeconds`), and
is cut into segments of three minutes that roll over while motion goes on. A
start the recorder never confirms — the continuous loop or a user's
recording holds it — leaves the event without a clip, and the next episode
asks again; while the loop holds the recorder the link fields stay null.
The coordinator assigns each segment a unique detectionClipId. CameraX and
pre-roll carry it from RecordingConfig into CaptureHistory. Sound uses the
event ID directly. Motion uses one ID per segment because it can roll over
or span multiple events. Only an exact match can claim a saved clip.
Each finalized segment is linked (`clipMediaId`/`clipFileName`) back into
every event it belongs to, and the event carries them all as `clips` — one
line per segment in the feed, the first still in the two old fields for a
consumer that reads one. The linkage is also what claims the event's
`recording` action (`DetectionEvent.withClip`): an accepted recording
start alone claims nothing on the log — the sinks hear of it only as
their `clipAvailable` hint (`recordingStarted` at dispatch) — so the
feed's "Recorded" reads only for a clip that actually finalized and
linked, never for a start that went nowhere (issue #30). Surviving
events carry the class labels into every sink.

An armed event's auto-photo is linked back to it the same way, once it
saves (issue #42): `photoId` is the photo's gallery entry — the history id
the capture recorded just before its save callback, found by the path it
saved to; the gallery's own id space, which `/api/media/<id>` and the
gallery page resolve directly, unlike a clip's MediaStore number — with
`photoFileName` beside it (`DetectionEvent.withPhoto`: one event, one
photo). The same update backfills the snapshot: an event the stream had no
frame for — the camera is closed, as on a sound event, or has not produced
a frame yet — takes its own photo, read back through the transparent
decrypt and down the ladder a frame goes down (see Capture Thumbnail
Reader), as the picture on its row (`withSnapshotIfMissing`; a frame the
event already has is the picture at the trigger, and stays). The capture
stays fire-and-forget, and the log line still claims `photo` when the
capture call returns, as it did before the link existed — so a photo that
never saves links nothing, and an event can carry the claim with no photo
behind it. An event recorded without a snapshot either way logs which
fact explains it (`DetectionEventLogPolicy.snapshotAbsenceReason`: no
streaming manager wired, no camera frame retained, or a frame that would
not encode) — a thumbnail-less row on a device reads straight back to one
of these. The link rides the store's post-event update path
(`DetectionEventStore.updateEvent`, parked for an event still on its way
to the log) and so out over the SSE stream; the composition root shares
one `CaptureHistoryStore` between the photo manager and the coordinator
for it. Pinned by `DetectionCoordinatorTest` against a camera whose save
the test fires by hand, and the pure pair by
`DetectionEventPhotoLinkTest`.

The link goes when the photo does. The gallery removes a capture at one
point only — `CaptureHistoryStore.deleteAll`, after the undo window, and
for the batch, retention and quota sweeps — and its `onEntriesDeleted`
hook drops the link from every event naming one of the removed entries
(`DetectionEventStore.unlinkPhotos`; `withoutPhoto` on the event), then
publishes each like any update, so a feed already showing the row loses
its "View photo" key without a reload. The row keeps its picture: the
snapshot the link backfilled is the event's own. A clip's link is not
dropped the same way — it names a MediaStore number, and predates the
hook's second use. Pinned by `DetectionEventPhotoUnlinkTest`.

The fan-out itself is a `DetectionSink` list
(see Detection Sinks) dispatched in order after the photo half (`recording`'s
claim rides the clip linkage above, not the dispatch) —
a new sink is a list entry in the constructor default, not an edit to the
dispatch — and the claimed actions ride the log as the
`DetectionEventAction` enum's wire names, byte-identical to the old
`ACTION_*` strings the feed has always persisted. The gate's classifier
side is seamed the same way: the coordinator holds `ObjectClassifier` /
`SoundClassifier` (capture/ml) with the MediaPipe engines as constructor
defaults, and the ladder (two-strike suppression, the throttle's wait,
takeover, re-check cadence, release, fail-open) is pinned by
`DetectionCoordinatorTest` against fakes — a fake classifier, a timer queue
the tests fire by hand, and a switch for whether motion is under way — and
the session choreography the same way, with a second queue for the session's
own timers, a fake recorder, and a fake MQTT publisher.
`latestGateDetections()` is the last classified frame as the gate accepted
it — labels with boxes in upright picture fractions (see Motion Zone
Space) — kept for the live overlay, which draws them beside the detector's
cells (see Motion Overlay).
It also keeps what the detector saw for the diagnostics: the latest sample
(`motionLive()`, the live overlay's read) and the pipeline's counters
(`motionCounters()`, atomics its own threads bump — polled by the settings
row and the stats route), and it records every suppression on the
Suppressed Episode Store (see Motion Diagnostics).

### Motion Zone Space
**`camera/model/MotionZone.kt` + `camera/model/ZoneShapes.kt` +
`capture/motion/MotionZoneMask.kt`** — the coordinate space a detection
zone's sub-regions are written in: the upright picture the stream shows,
normalized 0..1 from its top-left corner — the same space as a `MaskingZone`,
so the web console's one zone editor (see Masking Zone Editor) draws both
kinds without knowing anything about the device's mounting, and a zone is
always where it is drawn on the picture. A main zone (issue #36) is a label
and an enabled flag over one or more disconnected sub-region polygons
(`ZonePolygon` rings; a rectangle is its 4-corner ring, so pre-polygon zones
decode unchanged). The detector's luma grid is upright too — rotation is
applied while the sensor buffer is sampled (see Motion Detection) — so a
zone addresses the grid directly and nothing is remapped at evaluation time:
`MotionZoneMask.cellsInside` marks the cells whose centers lie inside any of
the zone's rings (accurate to one cell, 8 px at the production grid; a ring
thinner than a cell still watches the cell its centroid falls in),
`StreamingManager.setMotionZones` hands the detector the enabled zones
normalized, and the pipeline rebuilds its masks on the first sample that
sees a new list or a new grid shape. With no zone the whole grid counts;
with zones, a sample is a hit only when ONE main zone's sub-regions together
reach the minimum area — main zones are judged independently and never sum
across each other, and an episode names every zone holding at least a
quarter of that area — or the largest, when the change is spread thinner
than that. The legacy rectangle fields (`x`/`y`/`width`/`height`) ride the
wire and the store as the first sub-region's bounds mirror, so a downgraded
build still watches the main area. Pinned by `MotionZoneMaskTest`
(including ring and multi-ring cases), end to end with zone writes mid-stream
in `MotionDetectorTest`, and by the committed `outside-zones` fixture. Zones
saved before this space was adopted were sensor-frame rects: the two spaces
coincide at effective rotation 0, and elsewhere such a zone now reads
rotated on the picture. Nothing rewrites them automatically — the rotation
a zone was calibrated under is recorded nowhere — so the zone editor is the
way to re-place them.

### Zone Shapes
**`camera/model/ZoneShapes.kt`** — the shape vocabulary both editable zone
kinds share (issue #36): `ZonePoint` (a normalized picture point), `ZoneRect`
(an axis-aligned bounds box) and `ZonePolygon` (one sub-region: an ordered
ring of points, carrying no closing duplicate — the last point connects back
to the first). A rectangle is exactly the 4-point ring its corners spell, so
`ZonePolygon.rect` is the bridge the legacy rectangle fields decode through
and a pre-polygon zone needs no migration beyond decoding. `bbox()` reports a
ring's bounds (what the legacy rectangle mirror reads), `area()` is the
shoelace area in normalized units², and `centroid()` the area-weighted
centre, falling back to the bbox centre for a degenerate ring.

`ZonePolygonPolicy` is the one clamp/validity policy for rings, applied by
each zone kind's `normalized` at the persistence and wire boundaries: points
clamp to `MotionZone.COORD_MIN..COORD_MAX`, non-finite points drop,
consecutive duplicates (and a closing repeat of the first point) collapse,
and a ring survives only with at least 3 distinct points, non-zero area
(`MIN_AREA`) and no self-intersection (`isSimple`, pairwise segment tests —
rings are capped at `MAX_POINTS_PER_POLYGON`, so this stays trivial).
`normalizedPolygons` caps the list at `MAX_POLYGONS_PER_ZONE` so a
pathological payload cannot bloat the stored document, and makes ids unique
within a zone so an editor can address each sub-region unambiguously. Pinned
by `ZonePolygonPolicyTest`.

Both zone kinds (`MaskingZone`, `MotionZone`) carry a `color`: the editor's
paint for the main zone, a `#rrggbb` string the web console assigns when the
zone is drawn, so a zone keeps its colour when neighbours are added or
deleted. It is blank on anything saved before colours were stored — the
editor then falls back to its palette by list position. The colour is
metadata, not geometry: `normalized` passes it through untouched, and the
editor's equality comparisons ignore it.

### Motion Detection
**`capture/MotionDetector.kt` + `capture/motion/`** — the first-stage
detector: is something moving, and where. `MotionDetector` sits on the frame
path (`StreamingManager.pushFrame` hands it the newest analysis frame) and
samples at most every 100 ms, whatever the stream fps: `LumaGridSampler`
reduces the NV21 Y plane to an upright `LumaGrid` straight from the sensor
buffer — 160×90 cells for 16:9-or-wider pictures, 120×90 for 4:3, each the
mean of a sparse 4×4 box, rotation applied by indexing so no rotated copy is
ever made — and hands it to `MotionGridPipeline`, the pure single-threaded
decision the JVM replays (see Motion Capture). Per sample
`MotionChangeDetector` compares every cell against two exponential
backgrounds, a slow one (20 s time constant) that learns the scene and a fast
one (2 s) that forgets a person who stood still; a cell is *changed* when it
stands at least the sample's threshold away from BOTH after the frame-wide
median shift is removed (a cloud or auto-exposure moves the whole frame
together, and that is not motion). The threshold is the larger of
12 luma and four robust deviations of the frame's noise (4 × 1.4826 × the
median absolute deviation), capped at 40. More than 60 % of the grid changed
at once — a bumped camera, a light switched on — re-seeds both backgrounds
and reports nothing. The sample is a *hit* when the changed cells inside
ONE main zone reach the sensitivity's minimum area (its disconnected
sub-regions sum as a unit; main zones never sum across each other — issue
#36) — 60 / 6 / 2 cells at 0 / 0.5 / 1,
piecewise linear, the only knob the user has — and `MotionEpisodeTracker`
turns hits into edges: 2 hits in 3 samples open an episode, 3 quiet samples
close it. `onMotion(peakDelta, zones)` fires once per episode,
synchronously on the frame thread, with the strongest changed cell's luma
distance from the slow background and the names of the zones the episode
started in. The detector reports starts only — the gap between two alerts is
the Detection Coordinator's — and with a capture sink installed it keeps
sampling while detection is off (a capture of a scene is useful before the
switch is on), reporting nothing while it is off. `episodeActive` publishes
whether an episode is open and still being sampled — already true when
`onMotion` fires, false with detection off, after `reset()`, and once no
sample has landed for 2 s (`GAP_RESEED_MS`: a stopped camera); it is what
the ML gate's re-check asks before it looks again at a suppressed scene, and
what the motion session's heartbeat asks to keep a long episode's session
alive (see Detection Coordinator), and
`StreamingManager.motionEpisodeActive()` forwards it. A sampling gap over 2 s or
a clock that runs backwards re-seeds the backgrounds on the next sample; a
new frame size or rotation, `reset()`, and the way in from disabled forget
an open episode as well — `enabled` re-seeds on its false→true edge only,
because the Settings Applier re-applies `true` for every sensitivity or
zones write, and that must not blind the detector. `onCameraRebind()`
(triggered via `CameraService.setCameraRebindListener` on session teardown
and bind) clears any open episode immediately and keeps backgrounds
re-seeding across `MotionDetectorPolicy.REBIND_SETTLE_MS` (1.5 s from the
first post-rebind sample, without inflating `rebaseCount`) so Camera2
AE/AWB startup transients cannot cause an infinite trigger loop when
`motionCooldownSeconds <= motionPostRollSeconds` (issue #34). Every constant lives in
`MotionDetectorPolicy` — none is a setting — and that is the file to edit
before replaying the fixtures. The committed fixtures measure what the first
stage admits: a lamp switched on (one half-second episode) and a small
camera nudge (one five-second episode — the brightest edges stay changed
until the fast background learns it) each open an episode, and a person who
stands still is reported afresh when they move again. Both of the former are
the ML gate's to drop; with the gate off they alert. Sensor noise,
compression, and light flicker are not in any fixture yet — they wait on
device captures.

### Motion Capture
**`capture/motion/MotionCaptureFile.kt`, `MotionCaptureRecorder.kt`** — what
the detector saw, recorded so a scene can be replayed off the phone. The
file ("LCMO", version 1) carries a header and, per sample, the detector's
monotonic timestamp, the sensor size and rotation, the grid's shape, flags
(raw plane follows / re-baselined / episode opened), the peak, the rounded
luma grid, and — device captures only — the raw Y plane; the reader takes it
gzipped or not, so a device capture (`.lcmo`, raw planes — about 9 MB per
second on a 16:9 camera, 7 on 4:3) and a committed fixture (`.lcmf`, grids
only, deflated) are one format. `MotionCaptureRecorder` owns the writing: the
frame thread only reaches `offer`, which copies the sample and queues it
(16 deep — a full queue drops the frame and counts it) for a writer thread,
so no disk work lands on the frame path; a capture ends by its length
limit, by `stop`, or two seconds after its frames stop coming, and answers
a `Summary` — the file and its counts, or why there is none. Files land in
`cache/motion-capture/`, the newest five within 256 MiB, the newest kept
whatever its size. The route over it is `MotionCaptureWebHandler` (Web API
Handlers). The replay side lives with the unit tests: `MotionReplay` feeds
every sample's grid through a real `MotionGridPipeline` on the sample's own
clock and reads off the episodes, the re-baselines, and the verdicts the
phone itself recorded; a sample carrying its raw plane is re-sampled and must
give back the grid recorded over it. A fixture is committed as `<name>.lcmf`
beside a sidecar `<name>.json` (`MotionExpectation`: the scene, the light,
the slider position, the zones, and exact expectations — how many episodes,
how soon, how long, quiet from when, re-baselines, and the slider positions
at which nothing may open), and `MotionFixtureReplayTest` replays the ten
synthetic scenes against theirs on every test run, so a detector change that
alters an answer fails until its sidecar is amended.
`SyntheticMotionScenes` holds the recipes and a second test pins the
committed files to them. Gradle exposes the harness on the unit-test classes
for people: `:app:replayMotionFixtures` (`-Preport` prints each fixture's
verdict), `:app:replayMotionCapture -PmotionCapture=… [-Psensitivity=]`,
`:app:deriveMotionFixture` (a device capture's grids over a stretch, as a
fixture plus a sidecar draft), and `:app:writeMotionFixtures`. The recipe is
docs/motion-detection.md.

### Detection Sinks
**`capture/DetectionSinks.kt`** — the alert fan-out seam:
`DetectionSink` is one dispatch destination for a detection event's alert
(`suspend fun dispatch(alert, eventId, clipAvailable): Boolean` plus the
`DetectionEventAction` it claims on a `true` verdict), and the file holds
the four adapters over the coordinator's existing dependencies:
`WebhookDetectionSink` (the notifier's JSON POST with the settings'
custom headers), `MqttDetectionSink` (the publisher's event publish),
`WebPushDetectionSink` (the only sink consuming `eventId` and the
`clipAvailable` hint), and `NotificationDetectionSink` (the heads-up
post, gated by the notifications toggle and — sink-private — the
QuietHoursPolicy window: quiet hours silence the phone, not the
integrations). The contract: every sink gets the same `DetectionAlert`
(one snapshot encode feeds the whole fan-out), answers its own go/no-go at
dispatch time (a `false` claims nothing on the log; the settings can flip
while the snapshot encodes), and must not throw — a throw aborts the
coordinator's remaining fan-out AND the event-log write (pinned by test;
the real sinks are fail-open by contract). The coordinator builds the four
adapters as its constructor default in the historical order — webhook,
MQTT, Web Push, local notification — so the composition root's wiring is
untouched; the dashboard's "send test alert" deliberately bypasses the
list (it posts even inside a quiet window and never logs).

### Detection Model Store
**`capture/ml/DownloadedModelStore.kt`** — the on-demand home of the
downloaded ML models (one class, two instances — see Sound Classification):
the EfficientDet-Lite0 int8 tflite is *not* bundled in the APK; this store
downloads it once on request into app-private `filesDir/models/`,
hands the resolved file to the Object Detection Engine, and publishes the
lifecycle (`NotDownloaded` / `Downloading(progress)` / `Ready(file)` /
`Failed(reason)`) as a StateFlow for the settings screen's status row. One
`DownloadedModelStore` class serves both models — all variation is the pinned
`Spec` (file name, source URL, SHA-256, byte length, log tag, display size;
`DetectionModelSpec` / `AudioModelSpec`) — and the composition root holds two
instances, `DownloadedModelStore(modelsDir, DetectionModelSpec)` and
`DownloadedModelStore(modelsDir, AudioModelSpec)`, because separate instances
keep independent StateFlows (each engine, settings row, and download route
reads its own model's state). One
entry point, `requestDownload()`, is idempotent — Ready and in-flight models
are never re-fetched, Failed always retries — and the integrity gate is
fail-closed: the download lands in a `.part` file and must match both the
exact expected byte length and the build-time-pinned SHA-256 digest (the
update stack's `UpdateIntegrity` does the hashing and the constant-time
compare) before an atomic same-directory rename installs it; anything else
discards the partial file. The same gate re-runs at resolve time: an
installed file that no longer matches is quarantined and the state demoted
off Ready, so a model corrupted at rest re-downloads instead of wedging with
an engine that cannot load it. Each model's provenance (TensorFlow Hub source URL,
Apache-2.0, 320x320 input) lives in its spec's KDoc now that the bundled
asset README is gone. Consumers: the coordinator's gate auto-requests the
download on every gated motion event (idempotent in the store, so the first
request after launch or failure is the one that fetches), the App Settings
detection section renders the state and the manual Download/Retry button, and the engine reads
`resolveModelFile()` per init attempt (disk, not state — the file outlives
the process). The dashboard rides the same store: the settings DTO carries
the response-only `mlModelState`/`mlModelProgress`/`mlModelError` fields
(mapped through the store's `wireFields` into the named `ModelWireFields`,
mirrored through the contract fixtures into types.ts and API_DEFAULTS), and
`POST /api/settings/ml-model/download` — token-writable, in the siren/torch
maintenance-action class — fires the same idempotent request; the
SecurityCard renders the status row and the Download/Retry button. Because
the download rides the settings payload with no SSE push of its own, the
dashboard's settings poll runs at the slow cadence always (a download can
also be auto-requested by the device, so it must be discoverable at any
time) and a fast `modelDownload` lane takes the settings fetch over — the
slow lane backs off — while the wire state is `downloading`, so the progress
row moves even mid-stream.

### Sound Classification
**`capture/ml/DownloadedModelStore.kt` (`AudioModelSpec`) + the sound-classification engine** —
YAMNet, the audio twin of the object gate: its store instance runs the exact
`DownloadedModelStore` lifecycle for the ~3.9 MB tflite (on-demand download
with a digest gate and quarantine-at-resolve, idempotent requestDownload —
one instance per model, `DownloadedModelStore(modelsDir, AudioModelSpec)`, so
each engine, settings row, and download route reads its own state flow), and
the engine annotates each RMS sound event with class
labels (521 AudioSet classes, 16 kHz mono input, 0.96 s windows;
`YamnetLabels` is the single index→name mapping). Annotate-only by design:
classification never suppresses or delays the RMS event — a missing model,
an API-24- device, or a failed window ships the event unlabeled — with a
confidence threshold, a user-narrowable allow-list of security-relevant
classes, and label-stability/cooldown logic; the labels ride the
webhook/MQTT payloads, the event log, and the dashboard feed like the ML
object labels. Remotely the audio model's state still has no settings-wire
carrier (only the detection model's `mlModel*` fields ride the DTO), so the
remote backend pins `audioModelState` null and the in-app row hides there —
the shared store's `wireFields` covers either instance's state if a carrier
is ever added.

### Motion Gate Tracker
**`capture/model/MotionGateTracker.kt`** — the ML motion gate's decisions,
one motion episode at a time, pure and single-threaded by contract (the
Detection Coordinator runs every transition under its lock; the classifier,
the clocks, and the timers stay with the coordinator). An episode admitted to
the gate gets a *look*: its frame is classified, and an allowed class at or
above the confidence floor lets it through at once. An empty verdict is one
strike, not the verdict — the look books a second frame about a second later
(`Step.SubmitLater`) — and only two misses in a row suppress the episode
(`Step.Suppressed`). A look with no verdict — model missing, inference
failed, no frame to classify — passes unlabelled from either frame, so only
a real "nothing allowed" ever holds an alert. A suppressed episode is not
forgotten while its motion lasts: one cooldown later the coordinator asks
whether motion is still under way, and only then does a new look answer for
the scene as it is then (`onRecheckDue`); a pass from a re-check is a pass
like any other (`Step.Pass.byRecheck`) — to the coordinator, a new session
when none is open — and every suppressed re-check arms the next. An open
motion session asks for its own look the same way (`onCheck`): ruled like a
re-check — a pass counts as one, a miss arms the next — and a look already
under way answers for the scene instead (`Step.None`), so one scene is never
inferred twice (see Motion Session Tracker). The newest episode always owns the look: admitted while one is
booked or in flight, it takes the look over as its own first frame
(`onEpisode` replaces the episode and resets the strike count) rather than
passing blind beside it or queueing a second inference of the same scene —
so a burst on a slow phone is one labelled alert, not one labelled and one
unlabelled. A look the once-a-second interval turns away is booked, not
failed open (`onDeferred`, then `onSubmitDue`), which is what keeps the
gate's own second frame from pushing the next episode through ungated at a
one-second cooldown. `release` is the way out when the gate stops applying
while it holds an episode. Every step carries the token of its look, so a
frame result or a timer that comes due after that look was settled or taken
over does nothing. Pinned step by step by `MotionGateTrackerTest`, and
through the coordinator's real ladder by `DetectionCoordinatorTest`.

### Motion Session Tracker
**`capture/model/MotionSessionTracker.kt`** — the motion session's
decisions, pure and single-threaded by contract (the Detection Coordinator
owns one and runs every transition under its lock, with the clip commands
that follow; the clocks, the timers, the recorder, and the dispatch stay
with it). The terms: an *episode* is the detector's (see Motion Detection),
a *session* the coordinator's, and an *event* is logged and alerted once per
session. A session opens on the first motion that becomes an event — a
passed episode, or any with the gate off — alerting once and starting its
clip, and closes when the quiet time has passed since the last motion it
trusts. With the gate off every arrival is trusted, so each one starts the
quiet time over; with the gate on only a pass is, so an unverified arrival
moves the clip but not the close deadline, and at the deadline the scene
gets one look (`Step.Check`, the verdict back through `onChecked`): a pass
holds the session a whole quiet time, a miss closes it. A deadline handed
over while its look is under way asks for nothing twice (`checkOutstanding`).
Every transition returns a `Step` — what the coordinator does next — with
the clip command asked for first, under the same lock: `Opened` (alert, and
start or adopt the clip), `Held` (nothing to alert; the clip runs on, or
starts one it lost), `Closed` (MQTT OFF; stop the clip only when forced —
detection off, or the schedule ended), `Check`, `Refresh` (the sensor state
again every `ON_REFRESH_MS`, 20 s, so the broker's side of the session does
not time out), or `None`. The clip follows the motion rather than the
session: a recorder can only be one recording, so the tracker keeps one clip
and lists it on every event it belongs to — a session that opens while the
previous one's clip still runs adopts it. It caps every deadline it moves at
`startedAtMs + CLIP_SEGMENT_MAX_MS` (3 minutes; the coordinator's watcher
rolls a segment over instead, `onClipEnded`, only when it ended on time and
motion is still being seen) and never makes one shorter than `MIN_CLIP_MS`
(5 s). Every timer it books carries a generation (`Due`), so one that fires
after it was superseded does nothing. Pinned transition by transition by
`MotionSessionTrackerTest`, and through the coordinator's real choreography
by `DetectionCoordinatorTest`.

### Motion Diagnostics
**`capture/motion/MotionDiagnostics.kt`** — what the detector saw, kept
for everything that reads it after the frame thread has moved on: pure
data with no Android imports, like the rest of the package.
`MotionSampleView` is the latest sample as the live overlay draws it — the
upright grid, a private copy of the changed-cell mask (the pipeline's own
mask is borrowed and lives only until the next sample), the counts an
episode is judged by (`changedCells` inside the zones,
`totalChangedCells` on the whole grid), the threshold and minimum area it
was judged against, and whether an episode is open after it.
`MotionEpisodeFacts` is what an episode was as it opened (`changedCells`,
`threshold`): the detector reports it with the episode, the gate's own
episode carries it, and every event the episode becomes is tagged with it.
`MotionCounters` is the pipeline's tally since the process started —
episodes, the gate's three outcomes (passed, suppressed, no verdict),
sessions and re-baselines — "what never became an event" included, where
the event log counts only events. `MotionLiveView` is the live overlay's
read: the sample beside the gate's last accepted detections. The Detection
Coordinator owns the live ones — the latest sample and the counters'
atomics (`motionLive()`, `motionCounters()`) — `MotionDiagnosticsWebHandler`
puts them on the wire, and the settings row's `MotionSuggestionPolicy`
reads the counters.

### Motion Suggestion Policy
**`capture/motion/MotionSuggestionPolicy.kt`** — the rule over
`MotionCounters` that says what is worth acting on, worst first: episodes
the gate passed with no verdict (motion went out as an alert unchecked —
check the model is ready), then episodes it suppressed (the gate is
rejecting the motion; what it saw is in the suppressed record), and only
with neither, a pass count that says there is nothing to change. A
pipeline that has judged nothing says that and no more. It is the device
twin of the web dashboard's `motionSuggestion.ts` — one rule written
twice, neither reading the other, so a change to one is a change to both.
It feeds the one-line read under the object-detection settings
(`DetectionSettingsSection.MotionSuggestionRow`) through
`SettingsSource.motionCounters`, polled only while the row's screen is
subscribed: the local backend reads the coordinator's counters once a
second; the remote backend polls `GET /api/detection/stats` on its own
WhileSubscribed beat and keeps the last counters across a failed read.
Null is "no answer to give" — until the first read lands, and on a device
whose build predates the counters — and keeps the row off.

### ML ↔ Motion Policy
**`capture/MlMotionPolicy.kt`** and **`web/src/lib/mlMotionPolicy.ts`** —
how object detection stands with motion detection: the one rule every
settings surface writes the gate's switch by (issue #42). The gate is a
filter on motion — it rules on the detector's episodes (the Detection
Coordinator's `gateAppliesNow`), and with motion detection off the detector
reports none — so a gate left on over a stopped detector does nothing while
its switch still reads "on". Two moves: object detection switched on with
motion off brings motion on in the same write (`bringsMotion` /
`mlSwitchPatch` — the patch names both flags, motion written first on the
device); motion switched off under it leaves the preference standing, and
the surface says the gate is on but inactive with a one-tap way to turn
motion back on (`isActive`; the web form's `mlActive` / `mlInactive`). One
rule written twice, neither reading the other, so a change to one is a
change to both. Who words it: the settings section
(`DetectionSettingsSection` — the remote console's too, the same screen
over `SettingsSource`), the classic `SecurityCard`, and the console's
`SecurityPanel` (the banner carrying the way out; a custom-pinned
`MlDetectionField` stands alone, so its own hint says it there). What
stands under the switch — the confidence floor, the class toggles, the
motion diagnostics — keys on the gate running, not on its switch; the
model download stays open either way. The rule lives in the surfaces, not
the settings wire: a raw `PATCH /api/settings` writes exactly what it
names.

### Suppressed Episode Store
**`capture/SuppressedEpisodeStore.kt`** — the rolling record of episodes
the ML gate suppressed (`SuppressedEpisode`): the answer to "why did
nothing fire", on a day the event log says nothing. A suppression never
alerts and never reaches the event log, so without it a user cannot tell
a deaf detector from a gate doing its job on the wrong things. It lives in
the cache directory, never the event log's home: `MAX_ENTRIES` (50) at
most, one JSON index newest first (`suppressed_episodes.json`) and one
JPEG snapshot beside it per entry, and the system may reclaim the lot. A
corrupt or missing index starts the record clean, and a snapshot the index
no longer names (a crashed prune, an older cap) is deleted at start. The
Detection Coordinator records one on every suppression
(`recordSuppressed`): when, every label the gate's last frame found with
its score whatever the confidence floor, the zones, how much of the frame
moved, and a snapshot — the streaming manager's latest frame, downscaled.
`MotionDiagnosticsWebHandler` serves it: the list, each entry's snapshot,
and DELETE to clear.

### Motion Diagnostics Web Handler
**`streaming/web/MotionDiagnosticsWebHandler.kt`** — the reads behind the
tuning panel: `GET /api/detection/motion/live` (what the detector and the
gate see right now), `GET /api/detection/suppressed` and
`/api/detection/suppressed/{id}/snapshot` (the suppressed record, read on
IO), and `DELETE /api/detection/suppressed`. The live read is cheap by
construction — a sample the detector already keeps, no work on the frame
path — because it is meant to be polled about five times a second for as
long as the Live stage is open. A sample older than the detector's own
gap (`MotionDetectorPolicy.GAP_RESEED_MS`: a stopped camera, detection
off) is stale, and answers `stale` with nothing of the sample, so no
overlay draws motion that is no longer there. The changed-cell mask rides
`MotionLiveMask` — bit-packed, row-major from the upright picture's
top-left, the leftmost cell of each byte in its highest bit, base64;
1,800 bytes for a 160×90 grid — which the web's `motionLiveMask.ts`
decodes. The counters' wire home is the stats route's `motion` block (see
Detection Stats Policy). Pinned in lockstep by the contract fixtures
`web/contract/motion-live.json`, `suppressed-episodes.json` and
`suppressed-snapshot.json` (`DtoContractFixtureTest`,
`web/src/contract.test.ts`).

### Object Detection Engine
**`capture/ml/ObjectDetectionEngine.kt`**,
**`capture/model/DetectionClassPolicy.kt`** — the model and policy halves of
the ML motion gate. The engine is the LiteRT task-vision `ObjectDetector`
over the EfficientDet-Lite0 int8 model (resolved per init attempt from the
Detection Model Store — the model file is downloaded, not bundled), loaded
lazily on first gated motion event: the NV21 frame takes the
YuvImage→JPEG round-trip and a power-of-two downscale before the task
library's own 320 px resize, and is then turned upright by
`AnalysisFrame.rotation` — the clockwise quarter turns `UprightBitmap` gives
the downscaled bitmap, the same ones `YuvConverter.rotateNv21` gives the
stream (pinned against it by `UprightBitmapTest`; the engine's own JPEG hop
cannot run under Robolectric, which has no YUV encoder) — so the model sees
the scene a viewer does and the boxes it reports land in upright picture
space. Every failure mode (missing model, broken
init, undecodable frame, inference error) maps to `Unavailable` — the
engine never decides suppression, the caller owns the fail-open semantics.
The init latch is the pure `DetectorInitGate`, and the missing-vs-broken
distinction its API forces on the call sites is load-bearing: only
`onInitFailure` latches (a present-but-broken model, a task-library rejection
— process lifetime), and a *missing* model file never reaches it, so the
download can land at any moment and the next classify retries. The policy is the pure
COCO allow-list (person, common pets/livestock, road
vehicles): `Detection` carries a label, its 0..1 confidence, and — from the
engine — a `Box` in upright picture fractions (0..1 from the top-left, the
same space as a `MotionZone`, built by `Box.normalized` from the detector's
pixel box over the bitmap it saw). The gate is category-only and never reads
the box; the boxes are kept for the live overlay. `accepted` returns, for
each allowed class, its best-scoring detection at or above
`mlMinScorePercent`, in allow-list order (person first) so the wire
`labels` array is deterministic regardless of the detector's result
ordering; `filter` takes the labels from it, and an empty result is the
only suppression verdict — one strike of two (see Motion Gate Tracker). The persisted
per-group toggles (`mlIncludePerson`/`mlIncludePets`/`mlIncludeVehicles`)
narrow the same list through `DetectionClassPolicy.allowList` — the
person/pet/vehicle groups are the one source `ALLOWED_CLASSES` is built
from, so every label belongs to a group and no un-grouped label can slip
past a toggle.

### Photo Capture
**`capture/PhotoCaptureManager.kt`** — owns the photo choreography (acquire
use case → take photo → record in history → release). Interface: `captureToGallery()`
(callback-based for UI/automation callers), `captureToGalleryAwait()` (suspend,
returns `GalleryCaptureResult` only once `takePicture` lands or fails, bounded
under `StreamingServer`'s 10 s dispatch cap at `GALLERY_CAPTURE_TIMEOUT_MS = 7_500L`),
and `captureSnapshot(saveToDisk)` (suspend, returns JPEG bytes). CameraViewModel,
CaptureViewModel, and the Web API Capture Handler are one-call clients (`CaptureWebHandler`
uses `captureToGalleryAwait()`, so `POST /api/capture` never reports success if an
in-flight `takePicture` fails mid-rebind with `Camera is closed`). The save destinations
(MediaStore vs legacy file) live behind one internal `PhotoDestination` seam, one
shared `withAcquiredUseCase` acquire/release seam (`NonCancellable` release), and one
`takePictureAwait` primitive serving disk and memory; a single bounded Main-hop acquire
seam serves all entry points. Whether a photo's acquire/release rebuilds the
camera session or rides the standing one is the Photo Capture Session
verdict; snapshots never fire the flash (`SNAPSHOT_TIMEOUT_MS = 15_000L` to
cover full-sensor `MAXIMIZE_QUALITY` / `RAW+JPEG` shots). Still-photo
resolution and aspect (`PhotoResolution.MAX` default via
`HIGHEST_AVAILABLE_STRATEGY` vs `MATCH_STREAM` bounded to the video tier,
both with explicit `AspectRatioStrategy`) live in the pure
`PhotoCapturePlan` + `PhotoAspectRatioPolicy` (issue #33). The selector's
allowed-resolution mode is the plan's call too
(`ResolutionPlan.highResolutionSizes`): on most cameras the full-sensor
outputs are listed only as the HAL's high-resolution sizes, which CameraX
offers a still use case only in `PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE`
— the default capture-rate mode left `HIGHEST_AVAILABLE_STRATEGY` at
1440×1080. So MAX takes the higher-resolution mode (a capture on one of
those sizes can slow the session's other use cases) and MATCH_STREAM keeps
the default. "Full sensor" at the 16:9 default is still the sensor's widest
crop; every settings surface says so, and only 4:3 keeps every row.
SettingsApplier folds the five persisted photo knobs into one config and
applies it on `Dispatchers.Main` — a changed config rebinds CameraX, and
binds (including `PreviewView.getSurfaceProvider`) are main-thread-only.
RAW+JPEG is a take-picture-time decision:
`CameraService.isRawPhotoOutput()` reports the effective config to
PhotoCaptureManager, which selects the two-output-options overload so
CameraX gets a separate DNG sink per destination (the encrypted
destination keeps its RAW temp in cacheDir and discards it — the settings
surfaces warn that an encrypted RAW capture keeps the JPEG only). A HAL
that advertises RAW but rejects CameraX's RAW stream config falls back once
per RAW request: the failed bind — judged on the config the bound
ImageCapture was built with, not the current request — retracts
`rawCaptureSupported` and rebinds plain JPEG instead of retrying forever;
turning RAW+JPEG off and on re-arms the fallback
(`PhotoCapturePlan.rearmsRaw`). `rawCaptureSupported` is a positive fact
only: an omitted field (older firmware) or no status yet is unknown, never
"unsupported" — `RemoteSettingsSource` and the web's
`rawCaptureUnsupported` (lib/photoCapture.ts) treat a known false as the
one unsupported claim.

### Capture Thumbnail Reader
**`capture/CaptureThumbnailReader.kt`** — one function,
`readDownscaledCapture(mediaResolver, filePath, recordedSizeBytes,
targetMaxPx, quality, accepts)`: a saved capture read back through the
transparent-decrypt `CaptureMediaResolver` and sent down the shared JPEG
downscale ladder (see Jpeg Downscaler); null when the capture cannot be
opened, read, or decoded. It is the read behind the two places a stored
photo becomes a small picture, which each carried it separately: the
gallery's photo thumbnails (`GalleryWebHandler.resolvePhotoThumbnail`, at
`PHOTO_THUMBNAIL_MAX_PX`) and the snapshot an event's auto-photo stands in
as (`PhotoCaptureManager.readEventSnapshot`, at `SNAPSHOT_TARGET_WIDTH_PX`
under the event log's size cap — see Detection Coordinator). Blocking:
callers read off their own thread — the thumbnail route on the server's
dispatch, and the coordinator on IO, since the photo's save callback
arrives on the main thread.

### Capture Media Format
**`capture/model/CaptureMediaFormat.kt`** — the capture-media identity
literals in one home: mime per capture type (`image/jpeg` / `video/mp4`),
the `LensCast` folder and its `Pictures/LensCast/` / `Movies/LensCast/`
relative paths, and the `content://` sniff. Producers (PhotoCaptureManager,
RecordingService), the MediaStore queries (CaptureHistoryStore), and the
gallery/web consumers (GalleryMedia, GalleryWebHandler) all reference the
same symbols — a folder rename or new format is one edit.

### Media File Naming
**`capture/MediaFileNaming.kt`** — one shared `yyyyMMdd_HHmmss` stamp behind
`photoName(now)` / `videoName(now)`; the capture manager and the recording
service both delegate, so the `IMG_`/`VID_` patterns stay in lockstep with
CaptureHistoryStore's path-based merge.

### Capture History Store
**`data/CaptureHistoryStore.kt`** — the persisted capture history plus its
MediaStore reconciliation. One merge policy, `mergeFields(existing,
incoming)`, backs both the single-entry `mergeEntry` and the pure
`mergeWithDeviceMedia(current, deviceMedia)` that the MediaStore cursor
adapter feeds: dedupe by normalized path, `maxOf` timestamps, richer-field
fallbacks — including keeping the existing fileName when an incoming one is
blank (no producer creates blank names, so the unified rule is strictly
safer than the old unconditional overwrite). The playback-origin fields
(`playbackStartMs`/`hasAudio`/`timingQuality`, issue #50) merge the same
way — first stamp wins either order, `verified` never downgrades — while
the entry timestamp stays the max/save-finish stamp ordering and
retention read. Deletion is one `deleteAll(ids)`
with `deleteMedia(id)` as its single-id form. Folder queries reference
Capture Media Format's constants; persistence goes through App Json.

The refresh (`refreshFromMediaStore()`, on open and on every gallery
reopen) queries first and then merges into the list **as it stands once
the query is back**, swapping the result in with one atomic
`updateAndGet` — never into the list as it stood before the query. The
older read-merge-write wrote a merge of the stale list back over the
store, dropping any capture recorded while the query was out: the photo
an event's `photoId` names, or a recording that finished under a gallery
reopen. `CaptureHistoryStoreRefreshTest` pins it with the photo query
held on a latch; `CaptureHistoryStoreMergeTest` covers the pure merge.
The other list writers (`add`, `deleteAll`, `setFavorite`) remain plain
read-modify-write on their caller's thread. A capture added while a
refresh lands can overwrite only the device entries that refresh had
just adopted — the next one adopts them again; the capture itself is
never lost.

### Retention Policy
**`data/RetentionPolicy.kt`** — the pure time-based retention verdicts for
the capture history and the detection-event log: `cutoffMs` / `shouldDelete`
/ `pruneEntries` over a window in days where 0 (and any negative) means
"keep forever" and every verdict answers conservatively. `pruneEntries`
returns null for "nothing changes" so a no-op sweep skips the persistence
rewrite, and callers supply `nowMs`, so the ladder is JVM-tested.
CaptureHistoryStore sweeps on open, after each append, and on every
MediaStore refresh (victims through `StorageManager.retentionVictims`, so
the files go with the entries); DetectionEventStore sweeps on open and after
each append; DetectionStatsStore prunes on open and after every counted
event (see Detection Stats Store); AuditLog prunes on open and after every
append (see Audit Log). All four windows live in the Settings
Store (`captureRetentionDays` / `eventRetentionDays` / `statsRetentionDays` /
`auditRetentionDays`);
no caller re-derives a cutoff.

### Media Encryption at Rest
**`core/MediaCrypto.kt` + `capture/EncryptedMediaSink.kt`** — opt-in
(default-off), migration-free per-file encryption: one AES-256-GCM blob per
capture under a single hardware-backed Keystore key, at-rest format
`"LCE1" | nonce(12) | ciphertext+tag`, with the real `.jpg`/`.mp4` names
kept. `EncryptedMediaSink` is the one encrypt-on-write seam (both
producers — photos and recordings — funnel through it, and a failed write
deletes the row so MediaStore never holds a half-written capture), and the
Capture Media Resolver's header sniff is the one decrypt-on-read path, so
plaintext and ciphertext coexist forever and the toggle never migrates
anything. Documented trade-offs while enabled: video thumbnails show a
placeholder (the thumbnail decoder needs real mp4 bytes at rest), photos
are served from a decrypted cache file for Coil, and backups upload the
*decrypted* capture so the remote copy is readable evidence.

### NEON Rotation
**`core/NeonRotation.kt` and `app/src/main/jni/rotation.c`** implement
the arm64 NV21 → NV12 quarter-turn used by `YuvConverter.rotateNv21ToNv12`.
Each 8×8 luma tile corresponds to 4×4 chroma pairs. Both frame dimensions
must be divisible by eight. The JNI boundary checks lengths and rejects
aliased buffers. Unsupported layouts and missing native libraries use the
Kotlin implementation. Native quarter-turns visit 128-row bands to limit
the working set. At 3840×2160 pixels or more, one helper thread processes
the second strip of source columns while the caller handles the first.
Each writes separate destination rows in both planes. The caller joins
the helper before releasing either JNI buffer and processes the entire
frame itself if thread creation fails.

For exact 4/3 enlargement on both axes (1080p to
1440p), the native path rotates 24×24 tiles before expanding each to
32×32 with nearest-neighbor sampling on the separate Y and UV grids.
Both input dimensions must be multiples of 24. The hub keeps NV21 for
other scaling ratios, privacy masks, text and sub-streams. Run `scripts/device/check-neon.sh`
to verify the library from an APK with synthetic frames.

The same library packs chroma directly into the pending NV21 frame when
luma is packed, dimensions are even and the two direct chroma planes
have pixel stride two and equal row strides. CameraService passes cropped
slices while the ImageProxy is open. The packer reads each plane separately,
so it also works when U and V do not share storage. The conversion worker
detaches the completed frame before dispatch just as it does for Kotlin
conversion. Other layouts keep the raw-plane copy and conversion path.

### Frame Timing Probe
**`core/FrameTimingProbe.kt`** — opt-in debug timing for the camera, frame
lanes, encoded hub and codec input. Each serial stage owns a separate
two-second window of monotonic elapsed times. Queue wait covers consumed
frames only. The codec stages are nested inside encoded submit. The hub
separately logs gaps of 150 ms or more between video output callbacks. See
`docs/device-testing.md` for activation and interpretation.

### Encoded Stream Hub
**`streaming/EncodedStreamHub.kt`** — the shared video/AAC encode pipeline:
camera YUV in, encoded access units out to every registered sink — the RTSP
server (RTP), the HLS ring, the WS video path, the muxed HTTP TS pump, and
the RTMP and SRT pushes —
with its
start/stop decision the pure `EncodedStreamPolicy` verdict over sink
activity. The
codec seam is `RtspVideoCodec`: the hub lazily instantiates the H.264 or
H.265 encoder (one per codec, cached across flips), reconfigures
stop → new encoder → start on a codec change, and implements the
codec-aware `EncodedSource` seam the RTSP server reads for its SDP and PLAY
sync-frame requests (SPS/PPS of the active codec, VPS H.265-only, so an
H.264 SDP can never see a stale VPS). The fan-out feeds every sink the same
access units except under H.265, where the RTMP and SRT pushes are gated
off (they have no usable H.265 mapping and their start ladders refuse the
codec outright); HLS, WS and the muxed-TS pump are codec-aware — the TS
muxers' PMT stream type flips with the codec (manager-owned, alongside a
ring/muxer reset), and the
WS sidecar opens with a self-describing config message (`LCCF` + avcC for
H.264, `LCHC` + hvcC for HEVC) so legacy WS clients fail cleanly instead of
misconfiguring a decoder (the shipped web player reads `LCCF` only; a
Chromium-side hvcC path is future work).

For even frames with tightly packed luma, `CameraService` copies the Y
plane straight into the eventual NV21 array. The conversion worker fills
in the chroma and detaches the array from its raw slot before any listener
can retain it. Padded or strided luma still takes the packing path.

The serial encoded frame lane reuses a private rotation buffer through
synchronous main and sub encoder input, releasing it on stop. Quarter-turns
at 2560×1440 and above split source columns at a VU pair boundary and join
both halves before compositing. Encoders must copy any input they retain.
For a single quarter-turn (unscaled or with native 4/3 enlargement)
with an active NV12 codec input and
no text or privacy pass, the rotation writes UV pairs directly into that
buffer. The codec accepts it in one bulk copy, rechecking the configured
format in case the session changed during rotation. All other paths keep
NV21 through the compositor and any sub-stream scaling.

The frame path also applies privacy masks and stamps the configured text
overlay just before encode. `EncodedOverlayCompositor` paints zones in list
order in the final output dimensions (after rotation and aspect-fill), then
blends the same text lines the MJPEG path renders, so RTSP and every output
riding this shared encode (HLS, WS video, RTMP, SRT, muxed TS) carry both. WHIP and WHEP
encode separately but each owns a compositor fed by the same current settings.
Masking never mutates the camera's own analysis array — when the target aliases
it, the compositor paints into a per-size reusable copy, because the MJPEG
pipeline and the WHIP/WHEP taps still read that array after the fan-out. The
encode dimensions (main and `/sub`) also follow the frame's upright orientation
through the Encoded Orientation Policy: `90°`/`270°` frames swap the landscape
tier (`1280×720` → `720×1280`, `/sub` `640×480` → `480×640`) and reconfigure the
encoders rather than aspect-fill center-cropping portrait into landscape; an
orientation or parameter-set change notifies `HlsVideoSink.onStreamReconfigured`
(marking `#EXT-X-DISCONTINUITY`) and re-emits `LCCF`/`LCHC` config frames on
`/ws/video`. The sub-stream scales the ROTATED frame, not the
possibly re-scaled main frame: its dimensions move under `frameData`, and
feeding the sub scale the stale source dims corrupted `/sub` whenever the
encode resolution differed from the analysis resolution. The encoder
instantiation is a constructor seam (`encoderFactory`), so the frame path —
including the overlay stamping — is JVM-tested with fake encoders. The
fan-out records every AU's (timestamp, bytes) into the encoded lane's
`SlidingRateWindow` before delivery, and `encodedStreamStatus()` reads the
encoder output's measured bitrate/fps from it (see Stream Stats) — so
`/api/status`'s `encodedStream` block is what the encoder produced, not
what it was configured to produce. When `preRecordingArmed` is true in
`EncodedStreamPolicy.Inputs`, the hub encodes into `EncodedPreRollBuffer`
(sharing `elapsedRealtimeNanos / 1000` timestamps across video and audio),
while keeping live stream audio fan-out (`streamAudioWanted`) isolated from
pre-roll recording audio (`preRollAudioWanted`) so `recordingAudioEnabled`
never leaks mic audio onto RTSP/HLS/RTMP/SRT/`/stream.ts` when stream audio is off.

### Muxed TS HTTP Stream
**`streaming/TsStreamPump.kt`** — the `/stream.ts` sink: the encoded hub's
per-viewer HTTP fan-out for clients that want one URL with sound (NVRs,
VLC/ffmpeg) where MJPEG's containerless multipart cannot carry an audio
track. It packetizes each AU once through `LiveTsMuxer` — one continuity
sequence, one shared-epoch PTS timeline (the RTSP clocks at 90 kHz / sample
rate) — and fans TS chunks into per-client bounded queues with a
limit on both chunk count and bytes. Each admitted viewer requests a
keyframe from the shared encoder and starts at its PAT/PMT burst. Joins
share an outstanding request for up to 500 ms or until a keyframe arrives.
On overflow only the affected viewer discards its backlog, finishes any
partially read chunk and resumes at the next keyframe. Client bookkeeping
mirrors the MJPEG pump (enabled flag on the web
toggle, viewer cap, `ts_N` roster ids the kick path dispatches by prefix,
quality-monitor registration — each video AU is one "frame" for its window
and audio bytes ride the throughput only, so a TS viewer's fps reads its
video rate — and the stale-source reap behind the same persisted toggle;
the server's stop ends every viewer itself, since a parked reader never
attempts the write the socket release would fail). The route mirrors
`/stream`'s demand ladder, and the pump's client count is an
`EncodedStreamPolicy` input gated on the live web output like the WS term,
so a lone TS viewer runs the encoders while a stopped web output starves
both HTTP lanes alike. TS viewers are roster-visible (`httpCount`,
`tsClients`, the quality monitor's per-client list) but stay out of
`clientCount` — the MJPEG-scoped flow behind the navbar/CL chips, the
on-device viewer line, the `viewers_changed` trigger, the MQTT MJPEG client
events and the watchdog's MJPEG stall check, none of which a second pull
lane belongs in (the WHEP precedent in `DeviceStatusMappers`). Audio is
held until the first keyframe burst declares the
program, and the manager's codec flip resets the muxer through the same
seam as the HLS ring reset (`WebTransport.resetTsStream` beside
`HlsManager.reset()`), re-arming that hold so no AU of the old codec
packetizes under the new PMT declaration.
**`streaming/LiveTsMuxer.kt`** — the per-pump TS muxer (the SRT muxer's
pattern): own continuity counters, PAT/PMT before the first AU, every
keyframe, and periodically (500 ms) inside a GOP, with the PSI
pointer_field the HLS muxer writes, PCR on each video AU's first packet,
ADTS AAC from the shared `TsPacketizer` primitives (PSI sections, the
payload→packets loop and Annex-B framing are the shared builders there —
the framing leads every H.264 VCL access unit with an AUD NAL, without
which media3's H.264 reader never delimits samples and a live join parks
in BUFFERING forever;
only the SRT muxer's PMT — PCR_PID naming its own PMT PID, no PCR packets
emitted — stays local to it), the PMT video stream type read from the
manager-owned codec state at PSI time with a version bump when the
declared type or AAC presence flips, and the AAC entry declared only
while stream audio is wanted (`streamAudioWantedNow`, the hub's feed
gate — not merely the mic running, which pre-roll-only capture also
does) — with HLS and WS, one of the sinks that takes both codecs' AUs,
because its PMT can declare either. Its ADTS format is the hub's latch
(`EncodedSink.setAudioFormat`, the HLS sink's seam — forwarded manager →
`WebTransport` → server pump and retained across transport replaces),
falling back to the audio manager's live read only where no latch has
landed.

### Encoded Pre-Roll Buffer
**`streaming/EncodedPreRollBuffer.kt`** — pure GOP-aligned ring buffer for
`EncodedStreamHub`: retains complete IDR-anchored GOPs (and aligned AAC frames)
within both `motionPreRollSeconds` (0..15 s) and a 32 MiB byte cap, resets
incompatible epochs on codec/dimension/CSD flips, provides an atomic
`startCapture(sink)` snapshot + live tap under one lock (zero dropped or
duplicated frames at the pre-roll → live boundary), and houses Annex-B packing
(`packVideoAccessUnitAnnexB`), CSD builders, and `MuxerPtsTimeline` PTS
rebasing/monotonicity.

### Encoded Orientation Policy
**`streaming/EncodedOrientationPolicy.kt`** — the pure orientation mapper
behind the Encoded Stream Hub: `isPortraitRotation(rotation)` detects `90°` and
`270°` quarter-turns (normalized across negative/wrapped angles) and
`orientedDimensions(tierWidth, tierHeight, rotation)` swaps landscape tiers to
portrait (`720×1280`, `480×640`) so the encoded outputs (RTSP, HLS, `/ws/video`,
RTMP, SRT, muxed TS) preserve the same upright full field of view as MJPEG, WHEP, WHIP,
and snapshots.

### H264 Stream Assembler
**`streaming/rtsp/H264StreamAssembler.kt`** — the wire-format core of the
H.264 encoder path: holds the latest SPS/PPS from both MediaCodec CSD
sources (codec-config buffers and the output format's csd-0/csd-1) and owns
the keyframe prepend decision in `assemble(nalUnits, isKeyFrame)`. Pure over
ByteBuffers, so both CSD paths and the assembly are JVM-tested. The
keyframe verdict fed in is the encoder's `BUFFER_FLAG_KEY_FRAME` flag ORed
with `H264NalParser.containsIdr` (NAL type 5, in the parser — not here),
because the flag alone is vendor-unreliable.

### Media Codec Encoder Harness
**`streaming/rtsp/MediaCodecEncoderHarness.kt`** — the one MediaCodec
lifecycle behind both RTSP encoders: the running guard, the
create→configure→start ladder, the output-drain thread (10 ms dequeue,
format-changed and output callbacks), and the teardown (join, stop/release)
with the exact exception ladder — all behind a thin `CodecLike` seam (the
production adapter wraps MediaCodec), so the invariants — start idempotence,
stop-after-failed-start safety, drain-exit classification, the original
timings — are JVM-tested with a fake codec. `H264Encoder`/`H265Encoder`
keep only their codec knowledge (CSD interpretation, keyframe NAL verdict)
behind the shared `MediaCodecVideoEncoder`, which rides this harness.
Its input path writes luma straight to the codec buffer, staging only
chroma for NV12 and I420. NV21 goes through in one bulk transfer.
`AacEncoder` keeps its format construction and input feeding;
`RtspServer`'s call sites are unchanged.

### Video Packetizers
**`streaming/rtsp/RtpPacketizer.kt`** (RFC 6184),
**`streaming/rtsp/H265RtpPacketizer.kt`** (RFC 7798 single NAL + FU) — the
codec-neutral `VideoPacketizer` seam `RtspServer` fans access units through,
over a shared `AbstractVideoRtpPacketizer` skeleton in `RtpPacketizer.kt`:
per-start instances over the shared `RtpStreamState` header writer, the
single-NAL/fragmentation dispatch and loop, and `packetizeAccessUnit`
stamping every NAL unit of one frame with the same RTP timestamp and setting
the marker bit on exactly the last packet of the access unit (per-NAL
markers announce frame ends mid-AU, which strict depacketizers surface as
corrupted frame boundaries). Each subclass supplies only its NAL header
size and its FU header bytes (H.264 FU indicator/header; H.265
PayloadHdr/FU header) — the fragmentation overhead derives from the header
size. The server picks the implementation at start from the configured
codec, so the fan-out and the RTCP counters stay codec-blind.

### HTTP Viewer Registry
**`streaming/HttpViewerRegistry.kt`** — each HTTP pump owns a registry with
its own viewer cap and id sequence. It registers viewers with the quality
monitor before publishing them. The shared viewer stream distinguishes an
ordinary close from a kick or stale reap, which aborts the socket and makes
reads throw. Both paths release the viewer slot exactly once.

### Transport Responders
**`streaming/HttpAuthFilter.kt`**, **`streaming/StaticAssetStore.kt`**,
**`streaming/MjpegStreamPump.kt`**, **`streaming/MediaResponder.kt`** — the
deep responders behind the Streaming Server's dispatch table. Each answers
as `HttpResult` data (status, mime, headers, payload — with `jsonError` /
`plainText` factories for the common shapes); the server only
translates values onto NanoHTTPD responses and applies the security headers.
The Auth Filter translates the four `/api/auth/` routes plus the
authenticate-then-CSRF gate onto the Web Auth Gate; its media-route 401s
(`/stream`, `/stream.ts`, `/audio`, `/snapshot`, `/hls/`, WHEP) additionally carry a
`WWW-Authenticate: Basic realm="LensCast"` challenge so challenge-driven
camera clients (FFmpeg under Agent DVR, tinyCam) can answer them — FFmpeg
never sends credentials preemptively and retries a 401 only after a parseable
challenge (issue #37) — while `/api/*` 401s stay bare so the dashboard's
fetch login/demotion flow never grows a browser-native auth prompt; the
Asset Store owns the
LRU cache, `..`/NUL path rejection, mime table, and index-then-control-page
fallback; the MJPEG Pump owns frame state, client bookkeeping, the enabled
flag, and the multipart stream; the Media Responder owns gallery files with
video ranges, snapshots, and the PCM audio stream. Two issue-#38
additions: the pump's kick (and its stale reap) terminates a client
*abruptly* — reads throw `IOException` instead of returning -1, so
NanoHTTPD abandons the chunked body without its terminating chunk — and,
since the TS benchmark, also closes the viewer's accepted socket
abortively (SO_LINGER 0 via the plain socket retained for the full NanoHTTPD
client handler lifetime and handed to each pump as its `onTerminate` hook): the
read-side flag alone only fires on the writer loop's next read, so a
viewer that stopped draining kept its NanoHTTPD thread — and the stream
after an admin kick — until its kernel buffer drained. Both pumps share
the hook; TLS sockets skip tracking and keep the read-flag
only. Viewers parked on a dead frame source are reaped after
`StreamDefaults.HTTP_STALE_CLIENT_TIMEOUT_MS` with no new frame version
(grace floored at each stream's open time; the persisted
`mjpegStaleReapEnabled` setting, default on, disables it). The Media
Responder stamps each HLS playlist/segment serve with the viewer key
(remote IP + user-agent) the ring counts inside its demand window — the
roster's HLS lane, an address-window estimate, not a session registry.

### Transport Scheme Switch
**`streaming/SseStatusStream.kt`**, **`web/src/lib/transportSwitch.ts`** - the
HTTPS toggle's cross-client handoff. Before the listener is replaced under
the other scheme, the status stream broadcasts a one-shot `transport` event
naming the scheme the replacement will really speak (resolved after the TLS
identity build, so an identity fallback announces plain HTTP). An open
dashboard reloads the same host, port, path and hash under that scheme
instead of reconnecting to the dead listener. The broadcast is bounded and
best-effort: a tab beyond the SSE client cap or with a stalled queue falls
back to its own reconnect. The announcement is sent only when the scheme
actually changes; a port-only apply stays silent.

### IP Address Policy
**`core/IpAddressPolicy.kt`** - the literal codec shared by the TLS identity:
`toBytes` supplies the SAN address bytes, `canonical` supplies the comparison
spelling. Zone suffixes are link-scope metadata and are stripped from both
forms; malformed interface strings answer null instead of throwing. It is a
codec, not a decision policy, despite the repo's policy naming convention -
the two TLS call sites must agree on addressing, so the parsing lives once.

### ONVIF Device Service
**`streaming/onvif/OnvifServer.kt`**, **`streaming/onvif/WsDiscoveryResponder.kt`**,
**`streaming/onvif/OnvifResponses.kt`** — the ONVIF Profile S surface: SOAP
over HTTP at `/onvif/device_service` on the web port (a StreamingServer
dispatch branch ahead of the auth gate — unauthenticated by design, since
LAN ONVIF clients cannot hold the web session cookie; the endpoint answers
only static device metadata plus the stream/snapshot URIs, while RTSP keeps
its own Digest/Basic and the snapshot route stays behind the web gate), plus
the WS-Discovery UDP responder (239.255.255.250:3702, owning the app's one
multicast lock, answering Probes with a rate-limited ProbeMatch). The XML
builders are pure and JVM-tested; configuration arrives as live provider
lambdas, so a port or resolution change needs no restart. The
`onvifEnabled` toggle runs the responder lifecycle through the Settings
Applier; the HTTP side is stateless. Its dispatch resolves
`OnvifServer.shared` per request unless a test injects an instance, so
building the streaming server before MainApplication's lazy compose cannot
freeze the pre-composition fallback (pinned by
`StreamingServerEmbeddedTest`'s late-compose case). The responder additionally gates on
the web bind being `"all"` (issue #44): LAN multicast discovery under a
loopback/custom bind would advertise a device-service URL no LAN client
can reach, so the applier's ONVIF rule reads the bind beside the toggle.

### SSE Detection Event Stream
**`streaming/SseDetectionEventStream.kt`** — the GET
`/api/detection/events/stream` channel: replays the latest 50 events as
`data:` frames on connect (the same per-event JSON the polling GET returns),
then pushes every log mutation live off the store's `mutationsFlow` —
upserts as the same unnamed `data:` frames (a clip linked, a photo linked
with its backfilled snapshot, a motion session's closing facts, an
acknowledge stamp), deletions as `event: deleted` frames carrying
`{"ids":[…]}`, and a clear as `event: cleared` — emitting a `: ping`
comment after each silent 15 s. Ack and delete deliberately ride the
mutations flow only, never `eventsFlow`: that flow is the automation
trigger source, and triaging a row must never re-fire a rule. Served by the StreamingServer
outside the JSON router — the never-ending chunked shape of the `/api/events`
status stream (`SseStatusStream`); both channels ride the shared SSE Client
Pump (`streaming/SseClientPump.kt`): one writer thread per client, a
whole-chunk queue, close on disconnect, a bounded lifetime and client cap
(the transport answers 503 when full), and the retry/bye EventSource
framing. The dashboard's `useEventStream` hook consumes it with a
polling fallback; a client predating the named frames simply misses a
live deletion until its next refetch.

### Detection Events Screen
**`capture/DetectionEventsScreen.kt`** — the on-device detection-event log,
the app-side twin of the dashboard's event feed, over the `EventsSource`
seam (local store backend + companion remote backend behind one interface:
cursor paging at 50/page with load-older and "showing X of Y", saveable
type/read-state/search/zone/label facets pushed through
`DetectionEventQuery`, pull-to-refresh, long-press selection with bulk
ack/delete, unread dot + acked dimming, per-row value/gate/duration
diagnostics, loading/error-with-retry states, and an Events | Suppressed
tab pair — the Suppressed tab is the gate's rolling record with enlarging
snapshots and a confirmed clear). Rows open the detail route
(`detection-event/{id}`, `capture/DetectionEventDetailScreen.kt`: every
diagnostic, ack/delete role-gated, clip/photo into the gallery viewer —
locally a clip's MediaStore number resolves to its history entry at the
nav wiring, the server route's own dual-id-space fallback). Clear-all is
confirmed on every backend. The export verb (CSV/JSON through the system
document picker, fetch-first) honours the active filter exactly like the
server route; locally the bytes are built in the server's own shapes and
audited `local.events.export`. It is the notification tap-through target
(`DETECTION_EVENTS_ROUTE`, landing pre-filtered to Unread) and owns no
copy of the event data. The local audit trail is visible on-device too:
App settings carries a local diagnostics section (`LocalAuditSection` over
`LocalAuditSource`, the remote `AuditCard` component with a local backend —
cursor paging, row detail incl. the address, confirmed clear that reopens
with its own `local.audit.clear` entry, SAF CSV/JSON export) — the earlier
"local surface never gains this section" decision is reversed now that
on-device actions record local audit entries worth seeing where they
happened.

### Detection Event Log
**`capture/DetectionEventStore.kt`** — the retained log behind the feed
above, now a queryable, triageable surface rather than a newest-first
dump. The model gained the detector's own metric (`value`, the same
`Double` the alert sinks always carried — motion peak luma distance,
sound RMS %, tamper battery %) and the triage stamp
(`acknowledgedAtMs`, null while unread; who acked rides the audit
trail, never the row). Severity stays derived, never stored: tamper is
the fault styling, a `no_verdict` gate outcome reads as unverified.
`DetectionEventQuery` is the one filter predicate (type, zones, labels,
actions, gate outcome, has-clip/has-photo, acknowledged, free-text `q`,
`[from, to)` range; AND-across facets, OR-within multi-value facets)
shared by `queryEvents`' cursor paging (`beforeId` anchor, `total`
filtered pre-paging, retained `unread`, `nextBeforeId`; an unknown
anchor answers null so the handler can error instead of silently
restarting), the on-device list, and both exports. `setAcknowledged` /
`acknowledgeMatching` stamp rows; `deleteEvents` removes rows only
(media files stay in the gallery, which owns their deletion and the
photo unlink). Every mutation publishes on `mutationsFlow`
(`Upsert`/`Deleted`/`Cleared`) — the SSE tail and the on-device list's
refresh signal — while `eventsFlow` keeps its automation-trigger
semantics untouched: an ack or a delete never re-fires a rule. The cap
stays 200 (snapshots ride the log; lifetime stats outlive it in their
own store), retention stays `eventRetentionDays`, and the whole-log
`allEvents` read still backs the aggregates. Every record/update also
mirrors a compact row into the Retained Marker Index (issue #50) —
explicit deletes and clears remove it there too, the cap eviction does
not. Pinned by
`DetectionEventStoreQueryTest` (facets, cursor, ack/delete flow
discipline), `DetectionEventMarkerMirrorTest` (the mirror), and the
handler suites.

### App Graph
**`AppGraph.kt`** — the app's dependency seam: the process-lifetime
collaborators the composition root owns, declared as an interface so screens,
ViewModel factories, services, workers, and streaming components resolve them
without reaching into the composition-root class. Before it, every consumer
did `context.applicationContext as MainApplication`, pulling its
collaborators off the Application at runtime — the dependency direction
inverted; now consumers cast to `AppGraph` and depend on the graph's types.
`MainApplication` implements the interface directly — its existing lazy
`val`s are the overrides, so singleton identity and lazy-init timing are
unchanged — and the Application class is only the graph's Android host (the
class the OS instantiates). The surface is exactly the members consumers
pull; composition-only wiring no consumer reads (the concrete Settings
Applier, the push sender, the update pipeline) stays off it and private
to the host — the applier's `CameraApplier` seam and the one
`SirenAutoStop` timer are graph members because the automation executor
and the Automation Test pull them. The
deliberate `as? MainApplication` cold-start guards in the boot/tile/widget
receivers keep their Application-class cast: those guards exist to fail
early in a process that has no composition root yet (or a Robolectric
minimal application), which an interface cast would silently weaken.

### Web API Stack Builder
**`WebApiStackBuilder.kt`** — the Web API stack's composition root: builds
the `WebApiStack` (one handler module per domain — see Web API Handlers) by
pulling the app-tier collaborators off the App Graph and the manager-owned
pieces (the siren player, the Web Auth Gate, the context, via the manager's
`appContext()`) off the Streaming Manager. It used to be a private
`buildWebApiStack()` inside StreamingManager, which made the streaming class
a second composition root carrying ~15 app-tier dependencies and a
self-reference through the status handler. The manager now receives the
builder as a required `webApiStackFactory: (StreamingManager) -> WebApiStack`
constructor parameter and keeps the lazy `webApiStack` property — built
once, at the stack's first request (today the transport's eager initial
server build, mid-manager-construction), with the manager handed in as the
status/stream handlers' self-reference, the `this` capture the builder
always relied on. Passing the manager as a value is not a nicety: the first
request lands while the manager's construction is still on the stack, so a
builder that resolved the manager through the graph's
`streamingManager` lazy would re-enter it mid-initialization and recurse
until the heap dies. No default factory — one living in StreamingManager
would re-create the app-tier coupling this move retires.

### Streaming Manager
**`streaming/StreamingManager.kt`** — owns live streaming runtime state (web
MJPEG stream, RTSP server, audio streaming, mDNS). Its thermal monitor is
constructor-owned and its Web API stack is a constructor-injected factory
(see Web API Stack Builder) held in the manager's lazy `webApiStack`;
`StreamingServer` instances *receive* the
`WebApiStack` and the `NetworkQualityMonitor` at construction — the transport
layer never grows its own handlers. The web transport itself — the HTTP/HTTPS
listener and its replace cycle — is delegated to the Web Transport module (see
Web Transport); the manager keeps the public setters and the status mirror. Its setters are its applied interface; the
Settings Applier is their intended caller. One user-facing frame rate fans out
internally via `setFrameRate()` (M-JPEG interval, adaptive default, RTSP), and
one camera frame fans out internally via `pushFrame()` (web pipeline, RTSP
encoder, motion detector) — the frame listener is wired once at the
composition root (`MainApplication.wireFramePump()`), never in a screen
ViewModel. Stream-audio changes funnel through one internal policy:
live-update when the running server supports it, restart when it doesn't.
Auth settings are read live wherever they're consumed — the Web Auth Gate
reference and the RTSP auth-spec provider both read the applied value
directly, so server recreation re-applies nothing. Its
`microphoneTypeNeeded()` verdict decides whether the host's next typed
promotion carries MICROPHONE, and it counts a *hosted* recording that owns the
mic alongside the stream's own audio paths — a take running inside the host's
promotion (see Hosted Recording Backend) can only capture audio if that
promotion already carries the type. The five outputs' lifecycle fan-outs
(start/stop/pause, snapshot/restore, the enable gates, roster counts, the
any-live flow) delegate to the Output Set (below); the manager keeps the
public surface and the transport couplings behind its thin adapters. The
app-graph facts it needs (settings store, camera state, charging bit, TLS
identity, continuous-recording controller) arrive through the
constructor-injected `StreamingGraph` (default: the `AppGraphStreamingGraph`
adapter, the one remaining `as AppGraph` cast in this file's stead) — the
manager no longer names `AppGraph`. Its push flows (`rtmpStatus`/`srtStatus`/
`whipStatus`, the three `isXEnabled`) delegate to the deep `PushOutput`
modules' own mirrors (see Push Transport Outputs).

### Streaming Graph
**`streaming/StreamingGraph.kt`** — the internal seam between
`StreamingManager` and the app graph: the app-graph facts the manager needs
(settings store, camera state, charging bit, TLS identity,
continuous-recording controller) arrive through it instead of
`(applicationContext as AppGraph)` casts. `AppGraphStreamingGraph` is the
one adapter holding that single lazy cast; all six former cast sites read
`graph`. The manager's primary constructor is internal (the graph
defaulted there) behind a public secondary constructor carrying the exact
pre-seam signature, because a public constructor cannot expose the
internal seam type.

### Mic Arbiter
**`streaming/MicArbiter.kt`** — the deep module behind the manager's mic
application protocol: the pure `MicArbitrationPolicy` verdicts were always
one place, but applying them (before/after snapshots around a flag write, the
direction-dependent refresh/hub ordering, the WHIP re-arm, the capture
handle and flows) was repeated at every setter. The arbiter now owns the
mutable flags (`streamAudioEnabled`, `recordingAudioCaptureActive`), the
shared capture behind the narrow `SharedMicCapture` seam over
`AudioStreamingManager`, and the `_isAudioStreaming` / `_audioStreamUrl` /
`_isDetectionMicActive` flows (the manager's public vals delegate to the same
instances). Its one protocol, `update {}`: snapshot the verdicts + WHIP
verdict + audio config, run the mutate, then settle rise-first (refresh the
capture, then the hub — the hub taps a running recorder), fall-first (hub,
then capture), or config-change-first, and re-arm a live WHIP push last on a
verdict flip. The setters are one-line delegations over it — pre-roll active
and config (whose `preRollBuffer.configure` rides the mutate), sound
detection, the recording claim/release (the claim still lands synchronously
inside the mutate, before any `microphoneTypeNeeded` ask), and the two
audio-config setters, whose RTSP restart routes after `update` returns so it
rides the settled capture as it did inline, wrapped around the manager-kept
`AppliedAudioConfig` dedupe (a bare `return` in the mutate skips the whole
post-pass). Two deviations the unification fixed, pinned by `MicArbiterTest`:
`setSoundDetection` previously refreshed with no before/after at all (and no
hub settle or WHIP re-arm) — it now rides the direction protocol like every
other setter, so a threshold-only write no longer restarts the capture; and
the recording claim previously stopped the capture by hand, leaving
`_isDetectionMicActive` stale-true — the claim now settles through
`refresh()`, which clears it (the MICROPHONE type stays asserted through the
recording term of `microphoneTypeNeeded`). The eco-idle Drop's stop-or-keep
audio half is the arbiter's `dropWebAudioForEcoIdle()`; the hub refresh after
it stays the manager's, under the eco lock as always. `microphoneTypeNeeded`
reads five output-active provider lambdas plus the recording flag — the
output terms now read through the OutputSet's `isActive` (see Output Set),
each conjoined with its lane's audio condition, which stays manager-side —
with the SRT-indirect chain documented at that one site. Threading is
unchanged: flags stay atomic/volatile for the per-frame hub reads, and
`update` holds no lock across the hub refresh.

### Output Set
**`streaming/OutputSet.kt`** — the five-output inventory behind the manager:
`OutputId` (WEB/RTSP/RTMP/SRT/WHIP), the narrow `LiveOutput` seam (enabled
flip answering whether it changed, the live bit and its mirror flow, the
gated start/stop, the roster count), and `OutputSet` owning the fan-outs
that used to be re-assembled by hand at every site — start-all, stop-all,
pause-all, the recovery snapshot/restore pair, the enable-gate
suspend/resume matrix, the roster counts (`getConnectInfo` reads the five
output lanes by id through `connectedCount(id)`; WHEP/WS/HLS are hub
adjuncts, not outputs, and stay assembled locally), the `activeStates` flow
(`StateFlow<Map<OutputId, Boolean>>` — the single per-output liveness
inventory, combined from the same mirrors), and the derived any-live flow
(`StreamingManager.isStreaming` is its `anyLive`, derived from
`activeStates` so the two cannot disagree, and `isLiveStreaming()` its
synchronous twin). The manager forwards the inventory as
`outputActiveStates`; liveness consumers read that one flow and never
re-derive liveness from a transport status — a push `Error` is
reconnecting-live while active and refused while inactive
(`PushOutput.phase()`), so status alone cannot name it. The Settings
Applier maps `OutputId`s onto `MqttTopics.StreamOutput` and diffs retained
ON/OFF off it, and the home-screen widget refresh merely collects it as a
trigger. That fixed a live misreport: a refused push (its `Error` lands
after `stopQuietly()` flips active off) now publishes retained OFF, where
the applier's old `status != Idle` derivation published it ON. The raw
status/active flows stay exposed — the settings screen, status snapshot,
watchdog facts and camera screen still consume them — but no liveness
consumer re-assembles them by hand anymore. The manager's adapters are thin
wrappers over the existing lifecycle methods — web over
`startWebStreaming`/`stopWebStreaming`
(the server bring-up coupling inside), RTSP over its hub-refreshing pair,
and one `PushLiveOutput` per push output over its deep PushOutput module —
so no transport coupling moved. Registration pins the historical matrix verbatim: WEB is decisive
(a failed web start short-circuits start-all before any other output runs,
as the old ladder did; every other output's failure is absorbed, the
verdict stays true, and restore was never decisive); WEB/RTSP/RTMP resume
on enable — from a while-live disable-suspend (consumed on enable, cleared
wholesale by stop/pause), or when any other output is live at enable time,
with RTMP's branch additionally requiring its configured URL, supplied as a
gate-input provider lambda. **SRT and WHIP never resume on enable** —
disabling stops them, enabling starts nothing. That asymmetry is preserved
deliberately (possibly drift from when the push setters were written;
flagged here rather than silently unified — see OutputSetTest's two
asymmetry pins). `LiveOutputSnapshot` is opaque: StreamingSession holds it
across a recovery tier and hands it back without naming outputs, and
restore replays only snapshot-live + enabled + currently-dark outputs
through the same gated starts. Iteration order is the historical start/stop
order (WHIP before SRT). Pinned by `OutputSetTest` over fake outputs
(including per-output `activeStates` flips with `anyLive` as their OR), and
the Refused→OFF retained publish by `SettingsApplierTest`'s MQTT
stream-state sequence. `OutputId.PUSH` (RTMP, WHIP, SRT — the lifecycle
order above) is the list the push restore ladders iterate (`executePush`,
the soft restart's re-arm); a push output's enable gate here only arms it,
which is why a restore is keyed on the journal and not on this matrix
(Stream State Journal). Outputs are addressed by id for lifecycle, liveness,
enabled and roster count: `start(id)`/`stop(id)`/`connectedCount(id)` are the
one start path — the set's own fan-outs (start-all, restore, the resume
branch of the enable setter) call them, and the manager's by-id push seam
and frozen-name start/stop verbs route through them. Push outputs adapt
through the one `PushLiveOutput`; transport-typed facts (status type, SRT
stats, URLs, RTSP clients) stay typed reads on the manager.

### Web Transport
**`streaming/WebTransport.kt`** — the web transport: the phone's HTTP/HTTPS
listener (MJPEG, muxed TS, Web API, WS sidecar, WHEP, HLS) and its replace cycle,
pulled out of Streaming Manager as the last transport without an output
module (the Rtsp Output/Push Transport Outputs pattern). It retains the
(port, bind, TLS) config — settings land here even while stopped, so the next
start picks them all up — and owns the stop → swap → start-if-was-running
cycle, the scheme derivation, and the server state mirror; the manager keeps
its public surface (setters, ensureServerRunning, the URL builders) and its
fan-out. The bind host is retained concrete (resolved manager-side by the
Server Bind Policy): a bind change is a full replace like a port change,
never a silent widening. The replace cycle's bug-prevention choreography is the module's
contract: everything runs under one lock (an unsynchronized create-then-start
race once failed an HTTPS toggle with EADDRINUSE); the replacement is
resolved — including the TLS fallback-to-plain verdict — before the old
listener is stopped, so the transport-switch announcement names the scheme
the new listener will really speak; the announcement goes to the live
instance *before* teardown (the SSE frames must reach the socket first) and
only on an actual scheme change; every stop releases the port even after a
failed start (NanoHTTPD binds before it reports, so a failed candidate holds
its socket), and a stop that only cleans up after a failed start is WHEP-silent — WHEP
sessions arm only with a serving transport and die with every stop of one.
The server itself sits behind the **Web Server Handle**
(`streaming/WebServerHandle.kt`) — the narrow start/stop/port interface the
real `StreamingServer` adapter implements; the JVM suite drives the replace
cycle through a fake handle, two adapters justifying the seam.

### Server Bind Policy
**`streaming/ServerBindPolicy.kt`** — the pure bind-address grammar both
listeners share (issue #44): a persisted setting is `"all"`, `"loopback"`, or
a custom IP literal (hostnames and IPv6 zone ids rejected; every wildcard
spelling folds to `"all"`). `canonicalSetting` is the write side (store
descriptor encode + wire catalog normalize — an unparseable write folds to
`"all"`, the persist-a-valid-value guard), while `resolve` is the runtime
side: presets resolve without an assignment check (`"all"` → the dual-stack
`::` of `RtspAddressing.BIND_HOST`, `"loopback"` → `127.0.0.1`; `::1` stays
reachable as a custom literal), an assigned literal resolves Ready, and
anything else is Unavailable/Invalid — attempted as itself so the start
fails closed with a clear error, never a widening to every interface.
Canonicalization is platform-independent (bytes from `IpAddressPolicy`, our
own IPv6 compression — `InetAddress` spells expanded on desktop, compressed
on Android). The manager resolves both settings against every up
interface's addresses (loopback included, via
`NetworkUtils.getAllLocalIpAddressesIncludingLoopback`) and hands concrete
hosts to the Web Transport (retained triple, deferred while streaming like
the port) and the RTSP Output (retained beside the port, restart-on-change
like the port). Everything that advertises follows the bind: stream/audio/
HLS/RTSP URLs carry the bound host, the watchdog probe asks the bound
address (`StreamingManager.serverProbeUrl`), mDNS adverts publish only for
all-interfaces listeners, ONVIF WS-Discovery runs only under web `all`, and
the TLS identity always carries loopback SANs. Start failures land on the
manager's `webServerError`/`rtspServerError` flows — the phone's own
settings screen is the recovery surface when the dashboard is the thing
that is down. Pinned by `ServerBindPolicyTest`, the transport/output suites,
and real-socket cases in `StreamingServerEmbeddedTest`.

### Web Push
**`core/push/`** — the phone-as-publisher half of Web Push, all
javax.crypto/java.security (no new dependencies). `VapidKeys` owns the
persistent P-256 identity (a load-once app-private key file — Keystore-backed
EC keys can't do ECDH below API 31); `PushEncryption` is the pure RFC 8291
`aes128gcm` payload ladder (ephemeral ECDH + HKDF-SHA256, 0x02 padding
delimiter, the ephemeral public key riding the header's keyid) plus the RFC
8292 VAPID signer (compact JWT, ES256 raw r‖s, `vapid t=…,k=…`);
`PushSubscriptionStore` persists one shared subscription file to
`filesDir/push_subscriptions.json` (cloud-backup/device-transfer excluded,
like the auth sessions) with endpoint keys, per-row `browser`/`unifiedpush`
kinds, endpoint dedupe, atomic `replacedEndpoint` rotation, and 404/410
pruning that only removes a row whose key material still matches;
`WebPushSender` is the fail-open sink beside the webhook/MQTT publishers —
one daemon worker, one encrypted POST per subscription (`TTL`/`Urgency`/`Topic`
headers, one ephemeral sender key per fan-out, a VAPID JWT cached per
origin+subject, a 5 s transport timeout, a three-consecutive-transport-failure
abort, and a 3993-byte cleartext cap that shortens only the body), the live
`pushEnabled`/`unifiedPushEnabled` + `pushVapidSubject` settings read per
dispatch, failures logged (origin only — an endpoint is a capability URL) and
never thrown. `streaming/web/UnifiedPushWebHandler` is the receiver-facing
registration surface (`GET /api/push/unifiedpush`, token-writable `POST` and
`/remove`), while `PushWebHandler` stays session-only and kind-scoped to
browser rows.

### Secret Wire Type
**`core/Secret.kt`** — the write-only-credential convention owned in ONE
place: `Secret` is a plain identity class riding the settings DTO's
secret fields (rtmpUrl, whipToken, srtUrl, mqttPassword, backupWebdavPassword,
telegramBotToken, apiToken — the TS mirror's unchanged `string`), and
`SecretWireAdapter` (registered once on App Json, the single Moshi
instance) serializes every one of them blank, so GET — and with it the
settings export envelope — can copy the stored values straight into the
response and still never emit a credential. The update half is
`SecretUpdate`: `resolve(incoming, stored)` is the keep-or-overwrite rule
(empty/absent keeps, a presented value overwrites, whitespace is content),
`overwrites` is the write-side guard, and the settings PUT loop, the import
path that reuses it, and the in-app settings screens' source all decide through it
instead of hand-rolled `isNotEmpty` guards. Serialization through a Moshi
instance that did not register the adapter fails closed (adapter-not-found),
never leaks. Two shapes were evaluated and rejected: a Moshi
`@JsonQualifier` annotation cannot work — KSP2 cannot run
moshi-kotlin-codegen's qualifier path at all (square/moshi#1874) — and a
`@JvmInline value class` breaks the codegen decode path, because the
generated adapter resolves the DTO constructor reflectively with the
declared parameter types while a value-class parameter erases to its
underlying `String` on the JVM (NoSuchMethodException on the first decode
of any DTO carrying a secret field). The identity class is the shape whose
JVM constructor signature equals its declared one. The one layered
exception is the **apiToken**: the store holds only the SHA-256 hash of the
plaintext, and the enable flag is hash-and-gated —
`SecretUpdate.willHaveSecret` arms it only when a usable credential would
exist after the update (fails closed on a blank hash) — documented at its
site in the Web API Settings Handler. The auth-config route's password pair
predates the type and keeps its own handler-side contract (Web Auth Gate).

### Web API Handlers
**`streaming/web/`** — the JSON-in/JSON-out surface behind the streaming
server's `/api/*` routes, split one handler per domain: `SettingsWebHandler`
(DTO mapping, plus the detection model's response-only status fields and its
download route, and the settings export/import pair — GET
`/api/settings/export` wraps the GET shape in a versioned
`SettingsExportDto` envelope, POST `/api/settings/import` validates the
envelope through the pure `SettingsImportParser` and applies it through the
same `put` path a dashboard save uses; the parser also accepts a bare
settings update document with full PUT semantics — a present section
persists wholesale, so the envelope remains the lossless path; the
camera-section rebuild carries the persisted torch pair
(`torchEnabled`/`torchStrength`) verbatim — the web camera section never
edits torch, and defaulting them here turned a dashboard save into a
persisted torch=false that killed a scheduled LED, issue #16a), `StatusWebHandler` (status
aggregation, plus the live camera-control truth — torch, zoom, selected
lens, and the device's real control ranges — so the dashboard mirrors the
device instead of hardcoding bounds — plus `rawCaptureSupported` for the
photo RAW+JPEG fallback note), `StreamWebHandler`
(lifecycle, plus the clients roster: `GET /api/stream/clients` publishes
the HTTP ids/count (MJPEG `mjpeg_*` + muxed-TS `ts_*`) and the RTSP sessions alongside every other lane's
count — WHEP sessions, `/ws/video` sockets, HLS viewer addresses, and the
push lanes' connected-phase 0/1 — additive fields with 0 defaults, issue
#38), `CaptureWebHandler`, `AutomationWebHandler`
(GET/PUT `/api/automation` — the rule's ONE declaration: the state
document embeds the domain `AutomationRule`s directly, decorated only
with the fire-journal-derived `lastFiredAt`; PUT mints blank wire ids
and sanitizes before saving, and both routes answer from a fresh disk
read so the client sees the persisted truth, not what it sent; the
read-only catalogs publish their picker `group`/`icon` kinds and the
`limits` block publishes StreamDefaults' editor bounds — see
Automation Limits), `AutomationTestWebHandler` (POST
`/api/automation/test`(+`/restore`) — the Automation Test's arm/restore
pair backed by the app's `AutomationTestController`; the automation state
document publishes `testArmedRuleId` so a reload re-learns the armed rule),
`LensWebHandler`,
`IntervalCaptureWebHandler`, `RecordingWebHandler` (observes the Recording
Controller; `GET /api/recording/status` reports `isRecording`/`isScheduled`
plus `lastFailure` as `RecordingFailureDto` across all three state branches;
POST `/api/recording/start` maps the controller's `RecordingStart` verdict
onto `RecordingStartResponse` — accepted starts stay the byte-identical
`{"success":true}`, a refusal is `success:false` with a typed `reason`
(`recording_active` / `recording_finalizing` / `start_denied`) and an English
`hint`, the additive-extension convention the restart and reset-camera
refusals use; the spellings are pinned on the wire by the handler test's
exact-JSON assertions, `DtoContractFixtureTest`, `WireDocumentTest`, and
`web/src/contract.test.ts`), `GalleryWebHandler` (media resolution/thumbnails),
`DeterrenceWebHandler` (the siren route), `DetectionEventsWebHandler` (the
event log's filtered cursor list, get-one, row-only delete/batch-delete,
ack verbs, full-filter export, stats, and the per-event JSON the SSE stream
reuses — see Detection Event Log),
`DetectionTestWebHandler` (POST `/api/detection/test` — one synthetic
`EventKind.TEST` alert through the webhook/MQTT/Web-Push/UnifiedPush/notification sinks
only;
never logged to the event store, never armed against the schedule, the ML
gate, deterrence, or quiet hours — the test exists to prove the sinks fire,
so it posts even inside a quiet window; MQTT publishes the event JSON
without a binary-sensor pulse since the test has no entity),
`MotionCaptureWebHandler` (the POST `/api/detection/capture` and
`/capture/stop` pair — records what the motion detector sees to the cache
for an off-phone replay, see Motion Capture; `capture?seconds=1–30&rawPlanes=`
replaces a running capture and answers at once with `started`, `stop` answers
`stopped` with the file that landed or why none did — or the last capture,
when none is running; both routes take one lock, and the sink comes off
before any start so a capture's start, end, and sink each belong to one
call), `MotionDiagnosticsWebHandler` (the tuning panel's motion reads — the
live sample, the suppressed record and its snapshots; see Motion
Diagnostics Web Handler), and
`AuthWebHandler` (the config/session-management JSON), and
`PushWebHandler` (the browser `/api/push` trio — the public VAPID key,
the session-cookie-only endpoint list with `p256dh`/`auth` redacted, and
subscribe/unsubscribe; deliberately absent from the token allow-list because
a browser subscription is browser-session state, not an automation API), and
`UnifiedPushWebHandler` (the receiver-facing `/api/push/unifiedpush` GET plus
token-writable register and remove — the one push exception, because a
headless receiver has no session cookie and the routes are kind-scoped to
receiver rows). The
The `AuditLog` (see Audit Log below) is written from the ApiRouter (every
POST/PUT/DELETE it answers, dispatched or unknown-route, success or error,
as `"$method $path"`, plus the sensitive-read allow-list — `/api/audit`,
`/api/audit/export`, `/api/detection/events/export`, `/api/settings/export`,
`/api/auth/sessions`), the StreamingServer
(`login.success`/`login.failed` with the remote address, only while auth is
armed), the HttpAuthFilter (`access.denied` for viewer-role Role Gate
refusals and for CSRF refusals with a `csrf` reason, throttled
`auth.failed` for Basic/token-lane 401s, and `logout`), and the on-device
UI sources (settings saves and stream/record/log actions at their UI
sites, actor `local`) — and read through
`AuditWebHandler` (filtered cursor GET, server-side export, DELETE
`/api/audit`; the
router audits the clear itself, so a wiped trail reopens with
`DELETE /api/audit` as its first entry — a cleared log reads as cleared);
the audit never breaks the audited path. The seam
is `ApiRouter.dispatch(request): ApiResponse` — I/O-bound handlers suspend and
`StreamingServer` awaits the router from its worker threads. Dispatch walks
`ApiRouter.ROUTE_TABLE` and nothing else (see Route Table below). Handler errors
are encoded in the 200 payload (the web client's contract); non-200 is
reserved for routing/transport. Binary payloads (media streams, thumbnails,
snapshots) bypass the JSON router deliberately: the server serves them
straight from `GalleryWebHandler`/PhotoCaptureManager. The login/logout/
session routes (`/api/auth/login`, `/api/auth/logout`, `/api/auth/status`,
`/api/auth/session`) are the one deliberate exception to the router seam:
their cookie/non-200 contract differs from the JSON handlers, so
`StreamingServer` translates them onto the Web Auth Gate directly. The
config/session-management routes (`/api/auth/config`, `/api/auth/sessions`)
stay behind the router like every other JSON handler, as do the four deliberate
binary-style bypasses `/api/events` (the SSE status stream's never-ending
chunked response), `/api/detection/events/stream` (the detection-event SSE
twin), `/api/audio/uplink` (raw PCM16 body), and the HEAD method (mapped onto
the GET route, headers only, CSRF-safe like GET). The WS sidecar
(`streaming/ws/WsMediaServer`)
handshakes through the same Web Auth Gate — auth on requires the session
cookie, and a rejected handshake aborts the upgrade. The
`web/src/types.ts` mirror of the DTO surface is no longer hand-maintained:
it re-exports the generated interfaces in `web/src/api/generated/wire.ts`
(emitted by `npm run gen` from the committed `web/contract/openapi.json`
golden) plus the hand UI vocabularies a generator cannot know, so its
importers are untouched and a deleted Kotlin field deletes the client type
with it (the web UI ships no control with no runtime effect). The
plaintext-password / hashed-at-rest contract rides along on the generated
descriptions. Lockstep is enforced, not just disciplined: the wire samples
serialize through App Json into the checked-in `web/contract/*.json`
fixtures — `DtoContractFixtureTest` fails when a Kotlin DTO drifts from its
fixture, `WireDocumentTest` pins `OpenApiSpec.json()` byte-for-byte to the
golden, probes every documented route against the stubbed router, and
checks every `$ref` resolves — and the web contract test plus
`wire.test.ts` fail when the generated types or the client's `API_DEFAULTS`
(built on the generated `WIRE`/`WIRE_BOUNDS` with its commented
`WEB_OVERRIDES` for deliberate web-only divergences) drift from the same
document — and `buildWebUi` runs `tsc --noEmit` + vitest before vite, so type
errors and contract drift stop shipping inside the APK.

### Audit Log
**`streaming/web/AuditLog.kt`** — the one trail of *who did what*: a
capped (1000), atomically-persisted `filesDir/audit_log.json` ring,
newest-first, owned by the graph (`AppGraph.auditLog`) so the web stack
and the on-device sources record into the same file. Each `AuditEntry`
carries its own `id` (UUID minted at record, minted at load for
pre-id entries — the cursor paging anchor), the actor lane
(`actorKind`: `session` | `basic` | `token` | `local`), the caller's
`role`, and the session token's public 12-hex `sessionPrefix` (session
lane only — a name, never a credential), beside the original
action/detail/outcome/remoteIp. Writers: the ApiRouter (every
non-GET dispatch plus the sensitive-read allow-list, actor resolved by
the transport's `HttpAuthFilter.auditActor` ladder), the StreamingServer
(login outcomes), the HttpAuthFilter (viewer/CSRF `access.denied`,
`logout`, `auth.failed`), and the on-device UI sources (settings saves
via the settings source, stream/record toggles, and log
clear/delete/ack — actor `local`; DataStore-internal writes and
automation-executor fires are deliberately not audited, they are not a
person acting). Failed-auth entries (`auth.failed`, `login.failed`)
record through `recordAuthFailure`, throttled to one per IP per minute
so a credential run cannot flood the cap and evict its own evidence;
successes never throttle. `auditRetentionDays` (0 = forever,
0–365) prunes on open and after append like the sibling stores; the
read side (`AuditWebHandler`) is the filtered cursor list plus the
server-side export (`GET /api/audit/export`, the same facets), and the
trail is admin-only on the wire (viewers are denied `/api/audit` and
`/api/audit/export`; tokens may read, never clear). The audit never
breaks the audited path, and clearing the trail audits itself so a
wiped log reopens with its own clear as the first entry. Pinned by
`AuditLogTest` (ids/actor/retention/throttle/cursor), `AuditWebHandlerTest`,
`ApiRouterTest` (router writers), and `HttpAuthFilterTest` (logout /
auth-failed / CSRF writers).

### Route Table
**`streaming/web/ApiRouter.kt`** — the one declaration of the wire's routes.
`ApiRouter.ROUTE_TABLE` holds one `Route` row per (method, path): the
literal [path] the walk matches (a trailing `/` marks a prefix row whose
handle digs the id out itself), the [specPath] template the document names
it by, the operation facts ([summary], [tags], [result]/[body] schema
names, [parameters], or a spelled-out [responses] map for non-JSON answers),
and the [handle] lambda itself. `dispatch` walks the table in order — the
first row whose `answers(method)` holds (a PUT is also offered the POST
rows, the write paths' historical alias, UI layout excepted as the one
PUT-only path) and whose path matches exactly or by prefix wins; a handle
answering null declines and the walk goes on. There is no 405 branch: a
method mismatch against a known path is simply no row. Authentication is
never written on a row: `OpenApiSpec` derives each operation's `security`
from `TokenWritePolicy.allows(method, path)` over the row — `[sessionCookie,
bearerToken]` iff the gate admits it, else `[sessionCookie]` alone — the
same verdict `WebAuthGate.authorizeApiToken` enforces. To add a route: add
one row. It is dispatched, documented, and probed (a row that 404s fails
`WireDocumentTest`'s stub-router probe) from that alone; the constructor and
`dispatch` signature are unchanged, so `WebApiStackBuilder` is untouched.

### Wire Shape
**`streaming/web/WireShape.kt`** — the one registry of maximal wire
instances. One `Sample` per named schema: its fixture-pinned (or maximal)
instance, [variants] whose keys no single answer carries together, the
`file.json#/pointer` fixture pin, its Moshi, and [neverSent] for declared
properties the device never puts on the wire (e.g.
`SystemRestartResponse.step`). Hand-written inputs are only the samples,
the prose [descriptions] map (hand text wins over the mapper's generic
line) and the constant-referenced [numericBounds] / [vocabularies] tables —
never a re-typed literal. Everything else about a schema is DERIVED from
the wire bytes (no reflection, so it behaves identically minified):
property set = union of the demonstrated instances' wire keys in wire
order; wire type from the demonstrated value; `default` = the no-arg
instance's value (via decoding `{}` and supplying each key Moshi names
missing, which also yields decode-truth `required`); `nullable` = present
in the maximal wire, absent in the default wire; `minimum`/`maximum`/
`enum` only from the constant tables; `x-fixture` from the pin.
`OpenApiSpec.document` is composition only — `paths` from the route table,
`schemas` from `WireShape.schemas()`, which fails construction loudly on a
row naming an undocumented schema or a table entry naming a property no
sample carries. Companion leniency is declared once on the shared server
types: every field the old companion mirrors read as
nullable-with-null-default (`StatusResponseDto.lightSensorAvailable`/
`rawCaptureSupported`, `LensDto.kind`, the system battery-optimization
trio and battery-detail facts, watchdog's `lastFailureReason`, and the
encoded/WHEP lane facts) is `? = null` there, so an older device's
payload missing those keys decodes to "no answer" through the same alias
the companion now uses — while fields the server defaults (the push
trio, `whepClients`, `isScheduled`) fold to the server default, the one
shared reading. The companion's status-family twins are
`typealias`es to the server DTOs in `companion/client/dto/CoreDtos.kt`
(same package, names and members, so `companion/console/**` compiles
untouched); the settings family stays its own mirror — the companion reads
secrets as plain strings and `focusDistance` as `Double?` where the server
declares `Secret`/`Float?` — gated by the fixture-map tests in
`SettingsDtosTest`. Add a DTO field = extend one sample, regenerate the
golden under `web/contract/openapi.json` from `OpenApiSpec.json()` (a
one-off JVM dump, never a test that writes on a normal run), then
`npm run gen`: `WireDocumentTest` (JVM) and
`web/src/api/generated/wire.test.ts` (a bare `npm test`) both fail if
regeneration is skipped.

### Contract Fixture Test Support
**`app/src/test/java/com/raulshma/lenscast/contracttest/ContractFixtures.kt`** —
the one home for the test-side primitives every `web/contract/*.json`
lockstep test shares, so no package keeps a divergent copy (the companion
client's former `FixtureMaps` included): `fixtureFile(name)` is the sole
fixture locator (it tries `../web/contract/<name>` then
`web/contract/<name>` — unit tests run from the app module dir — and errors
naming both tried paths), `withoutNullObjectMembers` recursively drops
null-valued object members before a wire comparison (Moshi omits nulls on
encode, so fixture-only nulls would otherwise read as drift), and
`stringAnyMapAdapter` is the `Map<String, Any?>` adapter over
`AppJson.moshi` (parameterized `Map`/`String`/`Any`) every fixture wire
comparison parses through. Consumers: `DtoContractFixtureTest`
(streaming.model), `WireDocumentTest` (streaming.web), the companion
client's `CoreDtosFixtureTest`/`SettingsDtosTest` (companion.client.dto),
`DetectionClassPolicyTest` (capture.model) and the motion sidecars in
`MotionReplay` (capture.motion).

### Web UI Layout Policy
**`streaming/web/WebUiLayoutPolicy.kt`** — the pure sanitizer and default
provider for the console's persisted inspector document
(`WebUiLayoutDto`: schema version, server timestamp, active preset, column
width/collapse, ordered built-in/custom sections, and custom presets). It
clamps the column to 260–560px, caps sections/presets/items/titles, trims and
deduplicates identities, preserves explicit empty arrays, and retains
unknown nonblank built-in section ids for forward compatibility. Kotlin and
`web/src/lib/inspectorLayout.ts` implement the same bounds and immutable
transitions; contract fixtures and tests pin the two sides to one wire shape.

### Web UI Layout Handler
**`streaming/web/WebUiLayoutWebHandler.kt`** — GET/PUT/DELETE
`/api/ui/layout`, persisted as one composite `SettingsDataStore` preference.
GET reads `webUiLayoutFromDisk()` so a replayed default-first shared-flow
placeholder can never answer as device truth. PUT owns `updatedAtMs` and
sanitizes before saving; DELETE saves the exact default document. Viewers
may GET the operator layout, while PUT/DELETE require admin and remain
unavailable to API tokens. The configurator's JSON export/import uses this
resource; `/api/settings/export` remains the camera-settings backup contract.

### Inspector Layout Store
**`web/src/hooks/useInspectorLayout.ts`** — the one controller instantiated
by `NextShell` and passed into `LiveView`. `localStorage` is only an
instant-paint cache and legacy/offline fallback; device GET hydration is
canonical, an HTTP 404 latches browser-only mode, and other failures remain
retryable. Optimistic edits carry a revision and session epoch: stale GETs
are discarded, PUTs serialize with one trailing save, and DELETE reset waits
behind any in-flight PUT without overwriting edits made while it runs.
Saves debounce for 350ms; refresh runs every 30s and on visibility resume
only when clean. Viewer mutation, import and reset are no-ops in the client
as well as denied by the server. Every write (edit, save echo, refresh,
hydrate, reset) passes through `preserveInspectorLayoutIdentity`
(`web/src/lib/inspectorLayout.ts`), which re-unites the freshly sanitized
document with the previous objects it was derived from — sanitizing rebuilds
every section, and the inspector's keyed rendering would otherwise remount
the whole column on a one-section edit.

### Inspector Section Stack
**`web/src/components/next/ui/AnimatedInspectorStack.tsx`** and
**`web/src/components/next/lib/animateList.ts`** — the Live inspector column's
section list, and the keeper of its stability contract: frames are keyed by
placement id (never by the placement object), so an edit rewriting one section's
document re-dresses that frame in place via the live placement accessor (cached
across removal so downstream memos never throw during unmount) instead of
remounting panels that fetch on mount. Membership and order changes animate:
kept frames FLIP from their previous `offsetTop` (layout truth, transform-only),
added frames fade-and-settle, removed frames leave as a fading static clone
(ghost) pinned in the fieldset while the kept frames and container height
settle smoothly into the freed space. Same-order updates (in-place collapse,
hidden items, save-echo `updatedAtMs`) never trigger FLIP, and `ResizeObserver`
/ `transitionend` keep snapshots synced once CSS accordion folds
(`grid-template-rows` 1fr↔0fr on the panel body's clip, `layout.css`) finish.
Inside expanded panel bodies, client/event/audit lists, and the configurator's
order list, `observeChildTransitions` provides the same WAAPI entrance, FLIP,
exit-ghost, and height transitions for added/removed items and async data.
Degrades to the plain keyed list without WAAPI, under `prefers-reduced-motion`,
or in jsdom.

### Custom Section Fields
Video registers resolution, both bitrates, encoded adaptation and skin
smoothing separately. A saved inspector with Web Streaming alone keeps
its resolution and encoded adaptation controls until Video is added.

**`web/src/components/next/views/system/cards/fields.tsx`** +
**`web/src/components/next/views/live/controlItemCatalog.ts`** — the one home
of every custom-pinnable control's rendering and write: a field component per
control id (`ExposureIsoField`, `WebEnabledField`, `RecordingStartStopField`,
`SirenField`, …) over the grouped prop bundles its panel already receives
(`CameraFieldProps` = settings/status/updateCamera/readOnly,
`StreamingFieldProps` = settings (+ the overlay/privacy panels' real
streaming-section accessor + `onUpdate`), `ActionFieldProps` = the
recording/interval/snapshot accessors and handlers). `CONTROL_FIELDS` binds
id → field once; `ControlItemDefinition` carries
`{id, sectionId, labelKey, keywords, custom, field}` with `custom`/`field`
derived from that record, and `CustomSectionPanel` is a thin registry
renderer (`For` over the pinned ids → `Dynamic` field) — the old
45-case `renderControl` switch is gone. Builtin panels compose the same
fields (Exposure/Focus/WhiteBalance/ZoomFrame/PhotoCapture `For` over their
section's `itemIds`; Effects/StreamingCards/Security/Recording/Interval/
Overlay/Privacy/MaskingQuick/Whip/Rtmp compose them explicitly where panel
order or interleaved extras — scene mode, adaptive-encoded/mDNS toggles,
zone lists, schedules, diagnostics — make registry order unclean, and
`ChannelMatrix` injects its start/stop verb into the shared `ChannelRow`).
`variant` (`'builtin' | 'custom'`) is presentation only — row vs stacked
layout, panel-only hint lines, focus/WB sliders hidden vs
disabled-visible, night-vision segmented vs select; numeric verdicts never
vary by variant. Catalog ids with no field are declared in
`FIELD_EXCLUSIONS` with reasons (the `CameraFieldCatalog` exclusion
pattern): whole panels, status banners, and sibling-gated fields
(`overlay.*` beyond the master switch, `recording.duration`,
`interval.config`, watchdog/support blocks). `controlItemCatalog.test.ts`
is the completeness gate: every inspector item resolves, `CONTROL_FIELDS`
keys are exactly the custom ids, and every catalog id has a field xor a
declared exclusion. Adding a setting is one field + one record entry.

The four camera numeric verdicts below (EV span, ISO clamp, exposure-time
ms clamp + ns conversion, zoom ceiling) are homed in
**`web/src/lib/cameraControlsPolicy.ts`** (`effectiveEvRange`, `isoRange` /
`clampIso`, `clampExposureMs` / `clampExposureTimeNs` / `exposureTimeMs`,
`zoomMax`), consumed verbatim by both shells from the lib directly: the
fields here and the classic shell's `ExposureCard` / `ZoomFrameCard`.
There is no `fields.tsx` re-export shim for the historical
`ISO_FALLBACK_RANGE` / `EXPOSURE_TIME_MIN_MS` / `_MAX_MS` / `clampIso` /
`clampExposureMs` names — grep-verified zero importers took those names
from `fields` (the zero-consumer precedent in Web Client Core below:
grep-verified, deleted rather than staged).
Classic threading mirrors the next panels' optional-status pattern:
`SettingsPanel` passes its `status` accessor to both cards, each card's
`status` prop is optional, and an absent/null status (or an absent device
range) takes exactly the next shell's fallbacks (±12 EV, the
`API_DEFAULTS` ISO span, the 10x zoom ceiling). The classic exposure-time
input therefore reads and writes in ms like the fields (it previously
edited raw ns with an unclamped `parseInt(...) || null` write).

Divergences resolved here (device/catalog truth wins; each pinned by
`cards/fields.test.tsx` against the builtin panels, and by the unchanged
`CustomSectionPanel.test.tsx` verdicts in custom context) — old custom
verdict → new single verdict, with the builtin panel's previous behavior
noted:

- EV: panel hardcoded −12..12 and wrote the raw slider value → slider span
  and writes clamp to the device's `exposureCompensationRange` from
  /api/status (fallback ±12, the old span). The server's web PUT boundary
  still clamps ±12 in `CameraFieldCatalog` (Kotlin untouched), so the
  offered span is the half-applied intersection the reviewer pinned: the
  device range intersected with ±12 (fallback ±12 when the device
  publishes none) — every value the slider offers persists, until the
  server bound is widened to meet the device range.
- ISO: panel's 100..32000 input wrote `parseInt(...) || null` unclamped and
  showed the raw stored value → display and writes clamp to the device's
  `isoRange` (fallback 100..32000); empty still means auto. Manual-select
  now writes the clamped value instead of the raw stored one.
- Exposure time: panel accepted any `> 0` (999 ms persisted;
  0/invalid reset the input without writing) → writes clamp to the
  0.1–500 ms both panels always declared (999 → 500 ms, 0 → 0.1 ms). The
  store itself requires only `> 0` and the Camera Control Plan clamps to
  the sensor range at apply; the web sliders' declared bounds are the
  write verdict. Both bounds live in `API_DEFAULTS` (`cameraIsoMin` /
  `cameraIsoMax`, `cameraExposureTimeMinMs` / `cameraExposureTimeMaxMs` in
  `web/src/api/defaults.ts` — the single home; `cameraControlsPolicy.ts`'s
  `ISO_FALLBACK_RANGE` / `EXPOSURE_TIME_MIN_MS` / `_MAX_MS` read from there,
  no literal re-typed beside a field and no `fields.tsx` re-export shim).
  The classic card took the same verdict third: its raw-ns input became
  the ms input above (999 ms → 500 ms written as 500,000,000 ns).
- Zoom: panel hardcoded slider max 10 and wrote raw → ceiling is the
  device's `zoomRange.max` clamped ratio (fallback 10,
  `CameraSettings.ZOOM_RATIO_MAX`). The classic `ZoomFrameCard` took the
  same verdict third (device max, display/write clamped, fallback 10).
- Classic shell parity (numeric verdicts only): the classic
  `ExposureCard` / `ZoomFrameCard` once re-derived the pre-fix verdicts
  (raw ±12 EV span and writes, unclamped `parseInt(...) || null` ISO,
  raw-ns exposure time, hardcoded zoom max 10) because their `Props`
  carried no `status`. They now consume the lib verdicts above through
  the optional `status` prop `SettingsPanel` threads to them — pinned by
  `ExposureCard.test.tsx` / `ZoomFrameCard.test.tsx` (wider-than-±12
  device range → ±12 bounds, ISO clamped to the device range with
  empty = auto, 999 ms → 500 ms, device zoom max; absent/null status →
  the same fallbacks as the next shell), with
  `cameraControlsPolicy.test.ts` pinning the pure verdicts and the
  unchanged `fields.test.tsx` pins as the parity proof (numeric verdicts)
  that the next shell's behavior did not move. Scoped explicitly to
  numeric verdicts: the classic cards still lack `fields.tsx`'
  `cameraDisabled` hydration/readOnly gate and its localized
  exposure-time hint (`t('exposure.timeHint', …)`) — presentation, not
  verdicts, so outside this parity claim.
- Hydration stand-down: builtin camera/streaming fields now render
  disabled while settings are absent (the custom surface's verdict;
  ungated mounts previously showed enabled defaults pre-hydration). Hosts
  that `Show`-gate on settings see no change.
- Settled equivalences (no observable change): toggle writes are
  value-based everywhere (panels flipped the stored flag ignoring the
  toggle's value, the custom surface flipped via `streamToggle` — same
  verdict through `ToggleField`); the builtin siren button gains the
  custom surface's `aria-pressed`.
- Deterrence dedup (no observable change): `SirenField` / `TorchField` /
  `TestAlertField` no longer each own signals, a status-mirror effect, a
  busy guard and the test-alert strings. `ActionFieldProps.deterrence` is
  REQUIRED and carries the host's one bundle from
  `web/src/hooks/createDeterrence.ts`
  (`createDeterrence({status, readOnly, setSiren/setTorch/sendTestAlert})`
  — one mirror effect settling both siren/torch per snapshot, null leaving
  them, busy latch and readOnly gate and the exact result strings); the
  fields are purely presentational over the supplied bundle and run no
  mirror of their own — there is no per-field fallback bundle (the former
  standalone-mount fallback broke the one-mirror contract). Every host
  wires one bundle: `CustomSectionPanel` creates it once per host and
  passes it down (never one effect per field), `SecurityPanel` passes
  `form.deterrence` (see Security below), and the section panels that
  render through `CONTROL_FIELDS` carry one inert bundle of their own
  (their ids never resolve to a deterrence field). Action fields that
  never render deterrence take `NonDeterrenceActionFieldProps` and supply
  none.

### Web Client Core
**`web/src/hooks/useAppState.ts`** — the one state hook over the Web API,
composition only: signals, settings/save handlers, and the action pipeline
(`runStreamAction` — one guarded call → error → nonce/preview/fetchStatus
choreography behind all ten stream/interval/recording handlers, the RTSP
pair's differences explicit options rather than omissions). The deep modules
behind it: `web/src/hooks/pollLadder.ts` (the multi-rate, visibility-gated
fetch scheduler as tested tick math), `web/src/audio/LiveAudioPlayer.ts`
(the PCM live-audio engine: int16 framing, jitter scheduling, 3-attempt
reconnect — browser primitives injected, the pure parts
vitest-tested), and `web/src/hooks/usePushToTalk.ts` (the push-to-talk
engine: mic tap → PCM16 chunks → WS /ws/talkback with the HTTP fallback
uplink — same injected-primitives shape, vitest-tested against fakes; see
Push-to-Talk Engine). Inside the hook, three internal lanes are now
factories composed by `useAppState`, with the flat 67-field return (and
`NextState = ReturnType<typeof useAppState>` for its ~20 consumers)
unchanged: `web/src/hooks/createAuthSession.ts` owns the auth signals,
login form and `checkAuth`, and the sign-out wipe's auth half — its
`onSignOut` callback performs the settings-mirror, staged touched-patch
(`pendingCamera`/`pendingStreaming`, the streaming writer stays in this
core lane), status-feed and recording/interval-pending resets in the
original order; `web/src/hooks/createStatusFeed.ts` owns the status
mirror, `fetchStatus` (a 401 is handed to the composition root's
`onUnauthorized`, which demotes through the auth lane), the `/api/events`
EventSource, the transport-switch reload timer and the `sseLaneHealthy`
checker the poll lane's gate consults — the authenticated effect still
calls `startTransport()`/`transportCleanup()` at its original points;
`web/src/hooks/createHashRouteSync.ts` owns the one hash-router sync effect
(prev-snapshot arbitration: whichever of hash/state moved since the last run
wins, so the pair settles deterministically instead of by effect-observer
order — the two-effect split it replaced raced the next/viewer shells'
legacy-hash normalization hop into a gallery↔media loop on rapid in-page
hash cycling; `createHashRouteSync.test.tsx` pins tab→gallery,
gallery→tab restore, deep links, the media-viewer prev-tracking, the
no-loop settle and that normalization race under both effect orders,
against an injected router).
Panels still consume the flat `NextState`; the earlier staged narrow slice
types exported from `useAppState.ts` (`AppState`, `SettingsWriter`,
`RecordingControls`, `PreviewState`) had zero consumers (grep-verified) and
were deleted rather than staged. Deliberately left in the core: the
poll-ladder wiring (inseparable from the authenticated effect's
refresh/visibility choreography — the scheduler itself is already
`pollLadder.ts`), the audio-autostart effect (a thin effect over the
already-extracted `LiveAudioPlayer`), and the recording/interval pending
lanes (they share the action pipeline's error reporting, generation
counters and the `fetchSettings`→`recordingConfig` write). Lane tests:
`createAuthSession.test.ts` (demotion/logout wipe) and
`createStatusFeed.test.ts` (failure counting, 401 handoff, SSE-stale
checker). `StreamPreview`'s rungs likewise moved verbatim to
`web/src/hooks/usePreviewRungs.ts` (`usePreviewRungs(deps)` — the
WHEP/H264/HLS/MJPEG players, their per-tick memo gates and teardowns, and
the MJPEG error ladder), called from the component body at the rungs'
original position so Solid ownership, effect order and gate timing are
unchanged; the component keeps the JSX, zoom, stats overlay, the PTT
button/stage-loss effect and snapshot share. `PreviewMedia` originates in
the hook and is re-exported by `StreamPreview`. `web/src/api/defaults.ts` (`API_DEFAULTS`) is the single TS
home for the Kotlin-default fallbacks every component used to re-type (a
shipped `?? 80` vs the real JPEG default 70 was the drift class this
deletes); the dead `StreamingCard.tsx` is deleted. The detection feed rides
`web/src/hooks/eventStreamCore.ts` (the SSE-with-polling-fallback reducer
the EventFeed and the connection-lost banner consume, vitest-tested), with
its presentation helpers — `TYPE_FILTERS`, `openClip`, `openPhoto`,
`eventLabels`, `timeLabel`, `actionLabel`, `exportFilter` (plus `eventTypeLabel`, the
`TYPE_FILTERS` lookup the stats rows reuse) — homed in
`web/src/lib/eventPresentation.ts` for both skins' journals (and
MotionDiagnostics' timestamps), separate from the pure core above; the
stream-mode wording deliberately stays per-skin (classic `modeLabel` text
vs next `MODE_LEDS`), and the trend sparklines ride
`web/src/hooks/useSignalHistory.ts` (a bounded
sample window pushed from status payloads) behind `Sparkline.tsx`. Two
small mirrors keep client verdicts from drifting server-side:
`web/src/armDays.ts` re-states Motion Arming's day-mask bits and
never-clear-last-day toggle (pinned by test against the Kotlin policy), and
`web/src/format.ts` is the one byte formatter the connection panel and the
diagnostics/system cards share. The newer dashboard cards — AuditCard (the
audit trail), SystemPanel (the /api/system triage view), and ConfigBackupCard
(the settings export/import pair) — are one-card clients of the same client
API surface. Typed refusals and late failures (issue #31 + follow-up): `runResultAction`
takes an optional `describeRefusal`, so an answer that says why it failed is
worded by the caller — `web/src/lib/recordingStartRefusal.ts` maps the
device's `reason` to a localized `recording.startDenied.*` key (the device
hint for a reason the dashboard does not know yet, a generic sentence when
neither rides the refusal), and the recording-start describer re-reads the
status so the verb follows the device instead of the optimistic start a
refusal never earned. Recording and interval start/stop actions no longer
write live flags optimistically: instead they set `recordingPending` /
`intervalPending` (`'start' | 'stop' | null`), poll status every 500 ms (with
a 15 s timeout), and settle through `web/src/lib/recordingSettle.ts` when the
device confirms the target state or surfaces a newer `lastFailure` (mapped by
`web/src/lib/recordingFailure.ts`, with `foreground_start_refused` reusing
`recording.startDenied.blocked`). The first status read seeds
`seenRecordingFailureAtMs` so pre-existing failures do not toast on load, and
each new failure toasts once per `atMs`. Every non-empty `setError` also
publishes a fresh `errorReport` object beside the text: classic shows `error`
until the next action clears it, while the console's toast (`NextShell`) keys
on the report — the same failure twice is two toasts, so a start the device
refuses again after the hint said "try again" is never silent.

### Modal Focus Trap
**`web/src/components/next/ui/useModalTrap.ts`** — the one focus-trap/scroll-lock
hook behind the next-skin `Drawer` and `ConfirmDialog`: while active it locks
body overflow (restoring the previous inline value after), focuses the
container's first focusable element, wraps Tab/Shift+Tab at the ends, routes
Escape, and refocuses the element captured on activation when it tears down.
The two callers' preserved divergences are options, not copies: `Drawer`
(deferring every key to a `.nx-modal-scrim` above it, `preventDefault`ing its
Escape, `document` listener) vs `ConfirmDialog` (Escape blocked while `busy`,
no preventDefault, `window` listener). Behaviour is locked by
`useModalTrap.test.tsx`, `Drawer.test.tsx` and `ConfirmDialog.test.tsx`.

### Escape To Close
**`web/src/hooks/useEscapeToClose.ts`** — the document-level Escape listener
the gallery media viewer (`MediaViewer`) and the shortcuts help
(`ShortcutsOverlay`) each registered verbatim: Escape `preventDefault`s and
closes, every other key passes through, and the listener lives exactly as
long as the (open-only) component. Callers whose Escape is guarded (the
gallery's higher-overlay deferral, the automation editor's picker/discard
steps) keep their own listeners. Behaviour is locked by
`useEscapeToClose.test.tsx`.

### Event Presentation
**`web/src/lib/eventPresentation.ts`** — the i18n-aware presentation helpers
the two detection-event journals share: `TYPE_FILTERS`, `eventTypeLabel`,
`openClip`, `openPhoto`, `eventLabels`, `timeLabel`, `actionLabel` and
`exportFilter`, consumed by the classic `EventFeed` and the next-skin
`EventLog` (plus `StatsPanel`'s type labels and `MotionDiagnostics'`
timestamps). `openClip` opens a linked clip in the shared viewer (see
Shared Media Viewer); `openPhoto` the same for an event's photo —
`eventPhoto` maps the link (`photoId`, a gallery entry id, plus
`photoFileName`) to the viewer's typed target, and is null where the event
links none. It is the
counterpart to `web/src/hooks/eventStreamCore.ts`, which stays pure and
no-i18n (only injected primitives, vitest-driven transitions) — all wording
and viewer-opening lives here instead. The stream mode's own wording
deliberately stays per-skin and is not homed here: classic `EventFeed`'s
`modeLabel` text vs next `EventLog`'s `MODE_LEDS`.

The event's photo (issue #42) reaches both journals the same way. A row's
snapshot is a way into the photo once the event links one: the thumbnail is
a button named `events.viewPhoto` (classic `event-thumb-btn`, next
`nx-log-thumb-btn` — a class of its own, so the rows the motion
diagnostics read by `nx-log-thumb` are untouched), and the row gains a
"View photo" key beside its clip keys, its tooltip the photo's file name.
With no photo linked the snapshot stays a plain picture and no key is
drawn; a linked photo with no snapshot still gets the key, over an empty
frame. The link and the backfilled snapshot arrive after the event — the
photo has to save first — so the rows must follow a later push:
`eventStreamCore`'s `mergeEvents` lets an incoming event replace the held
row of the same id (it used to keep the held copy), which is what makes
the live backfill show. The classic rows are keyed by the event object and
the next rows read through `cachedByKey`, so both take the replacement.
The merge is pinned in `eventStreamCore.test.ts`, the opening in
`eventPresentation.test.ts`, and the rows of both skins in
`components/EventPhoto.test.tsx`.

### Shared Media Viewer
**`web/src/components/MediaViewer.tsx` + `web/src/lib/viewerStore.ts`** —
the one full-screen viewer a surface opens without leaving its view:
`openMedia(id, hint)` writes the module-level target, and the store-driven
`MediaViewerOverlay` — mounted once per shell (`LegacyShell`, `NextShell`,
`ViewerShell`) — renders it for whatever called: the event journals' "View
clip" and "View photo", the recording timeline's segments, the next
grid's tiles, and the `#/gallery/<id>` / `#/media/<id>` deep links. The
classic gallery overlay keeps a local `MediaViewer` of its own for its
tiles. A target with a type hint renders at once; a bare one resolves its
row from the gallery list first.

"Open in Gallery" (issue #42) is the viewer's way from a photo or a clip
to the tile it came from, so an event's photo is one step from the gallery
around it. It is offered only where a shell says where its gallery lives
(`MediaViewerOverlay`'s `galleryRoute`: `'gallery'` for the classic
overlay, `'media'` for the next and viewer shells), and only while that
gallery is not already the screen underneath. The press closes the
viewer, hands the media's file name to the gallery's search
(`handGallerySearch`, a module-level slot in
`web/src/hooks/useGalleryPager.ts`), and navigates to the route. The
gallery takes the handed search on arrival — at pager creation
(`createGalleryPager` seeds the box and the mount fetch's `q=`, once) or,
for the next shell's keep-alive Media view, on every activation
(`consumeHandedSearch` in its route effect; see Gallery Search Focus). It lands on that one tile whatever page it sits on,
because the search is the server's own (`GalleryPage` filters on `q=`
before it pages). The slot is the only thing the two sides share: the
viewer knows nothing of the pager (none exists yet when it closes), and
the shell that navigates knows nothing of the file. Pinned by
`MediaViewer.test.tsx` and `useGalleryPager.test.tsx`.

The viewer also carries the gallery's snapshot navigation and writes. A
grid tile opens via `openMediaList` (full rows, ordered; the store's
context), and the overlay renders chevrons, a clamped "n of m" pill, and
←/→/j/k/Home/End keys over that snapshot (keys yield to form fields and
native video seeking; singleton opens draw no chevrons). `ViewerMedia`
carries the row's timestamp/size/duration/favorite for the metadata line
and star. The star writes through `POST /api/media/batch-favorite`
(overlay: API + context patch + a registered change handler the owning
pager listens to; classic local viewer: the pager's optimistic
`setFavorite`). Delete differs by mounting: classic's local viewer keeps
its immediate pager delete; the overlay arms its own kit confirm only
where the shell passes `confirmDelete` (next shell), then advances the
snapshot (`removeViewerContextItem`) and notifies the grid handler — the
kit dialog's z-tier sits under the viewer's, so the confirm cannot live in
the grid underneath. Bare deep links resolve by walking gallery pages
until the id turns up (the old first-100 lookup mis-typed the rest as
videos). Pinned by `MediaViewer.test.tsx`, `viewerStore.test.ts`, and
`MediaView.test.tsx`.

### Gallery Search Focus
**`web/src/lib/galleryFocus.ts` + `web/src/lib/galleryReturn.ts` +
`web/src/hooks/useReturnFocus.ts`** — the keyboard rules shared by the
classic Gallery overlay and the next Media view (issue #41). The two entry
keys split the jobs: G only opens and closes the gallery for browsing, `/`
opens it and lands in `#gallery-search-input` (`focusGallerySearch`, after
App's one-macrotask render wait); the classic navbar gallery icon opens like
G. Opening never focuses the box by itself: the global shortcut listener
stands down while a field has focus, so a G that landed in the box would be
typed as a character and leave the gallery open. Escape is the way out of a
focused box: the classic overlay already closed on it, and the next Media
view carries the same chain — a dialog scrim or the shortcuts help above
owns the key first, then the open lightbox (its own listener closes it),
then select mode is left, then a non-empty search box is cleared immediately
(`pager.clearSearch()`, restoring the full list and keeping focus in the
box for a new query), and only when the search box is empty does the gallery
close. Because the
next gallery is a route and not an overlay, the screen it was opened from is
remembered on every open (`rememberGalleryOrigin`, limited to the next-route
space; legacy hashes and deep links fall back to Live), so closing it — G or
Escape — lands back there instead of always on Live. The media viewer hands
focus back to the tile that opened it (the `useModalTrap` previousFocus
rule: capture at mount, restore in cleanup while still connected); when a
search is under way — the box non-empty — both galleries give the closed
lightbox's focus to the box instead (`restoreGallerySearchFocus`), so the
next query can be typed without a click. An empty box keeps the tile, which
is what keeps G a toggle rather than a keystroke. Pinned by
`App.test.tsx`, `Gallery.test.tsx`,
`components/next/views/MediaView.test.tsx` and `MediaViewer.test.tsx`.

### MJPEG Fetch Reader
**`web/src/lib/mjpegReader.ts`** — the dashboard MJPEG rung's transport
(issue #38). A plain multipart `<img>` has no termination signal: Chromium
fires no load/error event when the server ends the stream (clean chunked
EOF or abrupt alike — verified on device), and removing the element
without clearing `src` doesn't even cancel the load. Where fetch
streaming exists (`mjpegFetchSupported`, a window-realm feature check),
the MJPEG rung (`hooks/usePreviewRungs.ts`, called by `StreamPreview`) reads the same `/stream` body through fetch instead: the
pure `extractJpegFrames` parser splits parts by `Content-Length` off the
buffered tail, each read batch emits only its newest frame as a `Blob`,
and the `<img>` is fed per-frame object URLs (its own error event is
ignored in this mode — superseded loads fire one; the reader is the
health signal). Those per-frame `src` swaps need the `<img>` at
`decoding="sync"`: the 0.2.6-beta.1 flicker was `async`, carried over
from the multipart `<img>` — under it a swapped-in frame paints nothing
until its off-thread decode lands, so every frame blanked the picture
(91% of composited frames empty at 1080p on Chromium 156; none with
`sync`). The legacy multipart `<img>` keeps `async` as in 0.2.5. Body
end or rejection while wanted is the termination event the existing
error ladder (`handleMjpegError`: hide, back off, remount, demote after
the budget) retries on; our own abort (rung switch, stage hide) is
distinguished by the controller's signal and never counts. A body that
opens (200 + headers) but delivers no first frame within
`MJPEG_FIRST_FRAME_TIMEOUT_MS` is the same termination verdict: the
transparent placeholder over a black stage cannot sit there forever while
HLS works, so the feed aborts and lets the ladder retry and demote.
Engines without fetch streams keep the legacy direct-`<img>` path, whose
teardown clears `src` on the detached node — the abort — whenever the rung
leaves the stage. The MultiCam tile img clears `src` on unmount for the
same reason.

### Recording Start Refusal
**`web/src/lib/recordingStartRefusal.ts`** — pure vitest-pinned display
mapping for synchronous `POST /api/recording/start` refusals (issue #31):
`recordingStartRefusalDisplay` maps `recording_active`, `recording_finalizing`,
and `start_denied` to localized `recording.startDenied.*` keys, falling back
to the device's `hint` for unknown reasons and `recording.startDenied.generic`
when neither rides the refusal.

### Recording Settle
**`web/src/lib/recordingSettle.ts`** — pure vitest-pinned status-settlement
and pending-verb decisions behind `useAppState` and the recording/interval
cards and panels. `settleRecordingStatus` and `settleIntervalStatus` decide
whether an incoming status read confirms a pending `'start'`/`'stop'` action,
raises a newly seen `lastFailure` (`atMs > seenFailureAtMs`, seeded on the
first read), or is held (`applyFlags: false`) while the device is still
transitioning; `pendingVerbState` resolves button polarity, disabled state,
and localized label keys uniformly across every verb surface.
`recordingVerbState` and `intervalVerbState` are its two named
specializations: `recordingVerbState` treats recording OR scheduled as
active, splits the stop label between `recording.stop` (a live recording)
and `recording.stopScheduled` (a merely armed schedule), and takes the
caller's start label (a non-empty schedule draft passes
`recording.schedule`; hosts without a draft get `recording.start`);
`intervalVerbState` supplies the `interval.*` keys. Every
recording/interval verb surface — the classic cards, the next panels and
the `cards/fields.tsx` start/stop fields — rides one of the two instead of
hand-rolling its keys. The same file's `scheduledStartMs` is the shared
`HH:mm` materialization (today, else tomorrow) the schedule-start
choreography writes into `startTimeMs` (see Recording Schedule Start).

### Recording Schedule Start
**`web/src/hooks/createRecordingScheduleStart.ts`** — the one
schedule-draft + start choreography behind the classic `RecordingCard`
and the next `RecordingPanel`: the `scheduleTimeStr` draft signal for the
`<input type="time">`, the `recordingStartLabelKey` it switches
(`recording.schedule` for a non-empty draft, `recording.start` otherwise),
and `handleStartAction`, which materializes a non-empty draft via
`scheduledStartMs` (today, else tomorrow — see Recording Settle), or
clears `startTimeMs` to null for an immediate start, writes the config
through `deps.setConfig`, and only then calls `onStartRecording`. The
`readOnly` dependency is optional: the classic card has no read-only gate
and passes none; the next panel passes its `useGuardedWriter` verdict and
the RAW `props.setRecordingConfig`, so the hook's early return is the
single guard layer for this write path (the hook writes only via
`deps.setConfig` inside the gated `handleStartAction`) — the panel's
sliders keep the guarded writer for their own path. One layer per write
path (see Console Setting Rows); `createRecordingScheduleStart.test.ts`
pins the draft/start/read-only verdicts with an injected clock.

### Recording Failure Display
**`web/src/lib/recordingFailure.ts`** — pure vitest-pinned display mapping for
late recording failures arriving on `GET /api/recording/status` (`lastFailure`):
`recordingFailureDisplay` maps `start_failed` / `recording_error` /
`start_dropped` (with `foreground_start_refused` reusing
`recording.startDenied.blocked`) to localized `recording.failed.*` i18n keys.

### Console Setting Rows
**`web/src/components/next/ui/SettingItem.tsx`** — the console kit's one
row of a configurable section, with the `InspectorSectionContext` a panel
reads beside it (in the inspector a placement can hide a row by id; in a
rack there is no provider and every row shows). Both paths go through a
`<Show>`: a bare `return props.children` reads as the cheap equivalent
outside the inspector, but Solid runs every component body untracked
(`createComponent`), so a conditional written directly under a
SettingItem evaluated its children once with no subscriber and froze on
its mount-time branch while the components nested deeper inside kept
reacting — issue #32: the capture rack's recording verb never flipped to
Stop (reported against Vanadium; not browser-specific). The rule for
anything rendered directly under a row: read reactive props in JSX or a
scope, never in the body. `RecordingPanel.test.tsx` and
`IntervalCapturePanel.test.tsx` pin the verbs by flipping the state after
mount. The file also owns the read-only writer guards:
`useInspectorReadOnly` (extra accessor OR inspector context, live) and
`useGuardedWriter` (one writer passed as an accessor — `() => props.xxx` —
resolved at call time so a replaced prop closure is never called stale,
no-op while read-only, absent writer a no-op) — `useGuardedStreamingSave`
is its named-pair adapter for the streaming `save`/`saveDebounced`
writers, both taking the same extra verdict directly (the debounced
writer never chains off the first writer's derived `readOnly`). One guard
layer per write path: a panel's direct writes take the guarded writer, while registry
field writes (`cards/fields.tsx`'s `useFields`) guard themselves over
the `readOnly` prop — hydration block included — so a panel that writes
only through the fields passes its writer raw and takes only the
verdict.

### Web Id Mint
**`web/src/lib/ids.ts`** — the one client-side id mint (`newId()`): the
engine's UUID (`crypto.randomUUID`) when the origin allows it, otherwise a
hand-rolled non-empty token — because the browser exposes the UUID mint only
in secure contexts and the dashboard is routinely opened over plain HTTP on
a LAN, where a bare call throws before the entity is ever created (issue
#28: both Detection Add zone buttons died this way and the phone kept
`motionZones: []`). Every id the dashboard creates — detection zones,
privacy masks, duplicated automation rules, multi-cam tiles, inspector
placements and presets — goes through it (prefixed consumers wrap it:
`rule-${newId()}`, `cam-${newId()}`, `mintedId(prefix)` in
inspectorLayout.ts). The device treats all these ids as opaque strings — it
mints a UUID only for a blank one — so the fallback's shape is free; it only
has to be non-empty and unique enough within a list. The ids.test.ts source
scan keeps the UUID-mint token in exactly one production file — it walks all
of `web/`, the TypeScript and the files Vite ships verbatim alike — so a new
bare call is a recorded decision, not a silent regression.

### Web Busy Guard
**`web/src/lib/runGuarded.ts`** — the one busy-guard choreography behind every
guarded dashboard verb (the deterrence siren/torch toggles and test alert in
`createDeterrence`, the security model download in `useSecurityForm`, the push
enable/disable pair in `usePushSubscription`, the auth token generate/toggle
and admin/viewer saves in `useAuthForm`, the audit refresh and clear in
`useAuditLog`, the config download and import in `useConfigBackup`, the
suppressed-record clear in `MotionDiagnostics`, and — included because it fits
without contortion — the client kick in `useClientsList`, whose string latch
adapts as `busy: () => kicking() !== ''` with the setter mapping true→the
call's row id / false→`''`): refuse while `readOnly?.()` or
`busy()` (read in that order, short-circuiting — a refused call touches
neither the latch setter, the start hook, nor the action), latch
`setBusy(true)`, run `onStart`, await the action, route any failure to
`onError`, and release the latch in `finally`. It is deliberately
wording-free: callers that surface failures pass hooks (push pre-clears its
message slot in `onStart` and maps the error onto it in `onError`; the test
alert clears its verdict in `onStart` and sets the failed verdict in
`onError`, its success mapping riding the action as data rather than a
failure), while callers whose failure verdict arrives elsewhere pass no
`onError` and the failure swallows (the siren/torch toggles leave their
mirrors to the next status snapshot; the model download's verdict is the
polled `mlModelState`). Three migrated verbs needed a small adapter around
the void result and keep their prior contracts exactly: the audit clear
(behind both `clear()` and `confirmClearLog()`) flips a local `ok` only on
full success (clear plus refetch) and closes its dialog on both the success
and `onError` paths, so `Promise<boolean>` — and refusal leaving the dialog
untouched — are unchanged; the backup import clears its file input in an
action-internal `finally`, so a busy/read-only refusal (the action never
runs) clears nothing while a settled attempt always does; and the
motion-diagnostics clear bumps its generation counter in `onStart`
(post-latch, as before) and closes the dialog on both paths. Per-factory
error wording is deliberately not unified: auth (and the client kick) keep
`e?.message || t(...)`, audit and backup keep
`e instanceof Error ? e.message : t(...)`. The helper is a superset of the
hand-rolled `.then(...).catch(...).finally(...)` ladder the test alert carried
before its
migration in one respect: the action is invoked inside the `try`, so a
SYNCHRONOUS throw from the seam is routed to `onError` (or swallowed) and
still releases the latch, where a chain built on the seam's returned promise
let that throw escape to the click handler and stranded the latch busy
forever. `runGuarded.test.ts` pins the latch order, the refusal
short-circuits, and the swallow-vs-`onError` routing (including non-Error
and synchronous failures).

### Web Row Cache
**`web/src/lib/cachedByKey.ts`** — the per-row accessor behind a `<For>` row
whose key was minted from a changing list (`NextShell`'s channels, the event
log rows, `ChannelMatrix`, the inspector sections, the auth sessions): the
`For` key snapshot and the list can disagree for one update pass (a removal
transition, a filter swapping the list under a still-mounted row), and a plain
`list().find(...)` then misses and the row's next dereference throws. Called
once per row inside the `<For>` children function, the accessor closes over
that row's key and its own last-seen-entry cache, compares keys with strict
`===` on `keyOf(entry)` (no coercion between key types), and reads `list()`
inside the getter so a memo reading the row still tracks the list signal. It
returns `undefined` only until the key has been seen once (an initial miss —
the pre-helper sites resolved that case identically at runtime); callers
whose contract already assumes the row is present assert that once where they
create the accessor, with the one `as Accessor<T>` pattern every site shares
(`cachedByKey(...) as Accessor<ChannelState>` and kin) — the assertion is at
creation, not per read. `cachedByKey.test.ts` pins the hit, the
initial-undefined, retention after removal, per-accessor caches, strict-key
matching and the in-getter list read.

### Web Test Support
**`web/src/testing/`** — the one home for vitest support code shared
between test files; production code never imports it, so the bundler never
sees it (and the ids source scan exempts it, as it exempts `*.test.*`).
`sourceWalk.ts` is the sorted file walk behind both dialect tests
(noNativeTitle's JSX scan and the ids source scan; test files are never
yielded — they name what those tests police). `addZone.ts` states the
issue-#28 Add zone contract once for both Detection surfaces
(`describeAddZoneOverInsecureOrigin`): the classic `SecurityCard` and the
default console's `SecurityPanel` speak it identically, so each test file
supplies only its JSX wiring and owns the jsdom docblock and the afterEach that cleans
up and unstubs the global.

### Fake Resize Observer
**`web/src/testing/fakeResizeObserver.ts`** — the `ResizeObserver` stand-in
for jsdom (which has none): a picture layer's observer is registered here
and fired by hand (`layoutChange`) when a test reboxes an element; shared
by the masking and motion layer tests and `pictureMeasure.test.tsx`. The
fidelity contract mirrors a real observer: `disconnect()` marks the fake
disconnected and it never reports again — `layoutChange()` fires only
still-connected observers.

### Touched-Key Settings Save
**`web/src/lib/touchedPatch.ts`** — the client half of issue #25's
touched-fields save: `createPendingPatch` is the staged patch behind
`useAppState.updateCamera` (`pendingCamera`) and, on the same discipline,
behind `updateStreamingAndSave` / `updateStreamingDebounced`
(`pendingStreaming`). Every patch the hook receives across the 400 ms
sectioned-debounce window is `stage`d as *touched key → the value the user
set at touch time* (a later write to the same key wins; an explicit `null`
is a value — the ISO / exposure-time reset), and `take` hands that patch to
the flush and resets it. The flush PUTs exactly `{ camera: values }` (resp.
`{ streaming: values }`); no other source is ever read for the wire body.
Streaming's immediate entry point flushes without the debounce but draws on
the same staged patch, so keys staged by either entry point leave together
at the next flush and an empty patch stages (and sends) nothing. The local
mirror still updates
wholesale and optimistically, exactly as before; only the wire body narrows,
because the old whole-mirror PUT let a stale iso/exposure sitting in one tab
overwrite what an automation rule or another client had just written on the
device — the "applies, then reverts a few seconds later" repro. A keys-only
tracker was the interim shape and was refuted: it re-read the values from
the LATEST mirror at flush time, and every settings GET replaces the mirror
wholesale (the 30 s poll, the 3 s model-download lane, the visibility
refresh), so a response landing inside the window — even one that started
AFTER the edit — put the pre-edit value back on the wire, or an empty body
where the server omits null keys (per the issue's reproduction: about 1 in
75 camera gestures, 1 in 8 during a model download).

A take also carries `settle(section)`. Once the PUT succeeds the sent values
are the device's truth for those keys, so the hook writes them back over a
stale GET that flipped the control meanwhile — but only for keys no newer
edit has claimed since the take. Every staged key takes a tick of an edit
clock and the take remembers its keys' ticks, so a key re-touched while the
PUT was in flight is left alone whether it is still staged or has already
gone out with a newer flush: an older PUT answering late never pulls the
mirror back off a newer edit. `settle` returns the same object when the
mirror already agrees, and the hook skips its write on that. PUT failure is
unchanged (keys dropped, `setError`, no retry).

The staged patches never outlive what they were staged for. The flush
takes BEFORE any early return, so a flush that finds the session gone
drains the patch instead of leaving its keys for a later one (the trackers
live as long as the app — `App`'s single `useAppState`), and `signOut`
clears both outright, so a next session's first edit re-arming the
still-pending timer inherits nothing. `handleResetDefaults` clears the
camera patch too: the reset is a whole-document camera write and
supersedes a camera edit still inside its window, or the flush would
re-assert the just-reset keys a moment later.

Nested streaming values stage by reference under the same contract the
camera scalars rely on: the overlay settings are flat scalars (there is no
nested overlay object), and the zone/class lists are always handed in
wholesale — callers build a fresh array (`[...current, next]`, `.map` /
`.filter`, `final.slice()`) and never mutate a staged list in place — so
the staged reference still carries the value the user set at flush time.
Touched keys are simply the patch's own keys: a caller handing in a whole
streaming object stages (and sends) all of it, exactly as it did when the
hook PUT the whole mirror, so no caller shape changes.

The server already merges each present section per raw key
(`SettingsWebHandler.put` → `mergeSection` — the TS `SettingsPatch` in
`api/client.ts` is `Partial` per section for exactly this), and the TS
`CameraSettings` keys are exactly the `CameraSettingsDto` property names
the merge consumes — one key space, no translation. Whole-document camera
writes keep their whole-document shape by contract: the reset-defaults
handler and the import envelope never pass through `updateCamera`. Pure
and store-free (the uiMode shape), so the stage/take/clear/settle rules
vitest-pin without a Solid render; `web/src/hooks/useAppState.test.tsx`
mounts the real hook against a scripted fake server to pin the wire
bodies themselves, for both sections.

Known and deliberately not closed here (the wire body is right in both, so
neither is this path's to fix): a settings GET whose request predates the
PUT but whose response lands after it still replaces the mirror until the
next poll, and the stale flip inside the window stays on screen until the
flush — both need `fetchSettings` to defer to pending or just-sent keys,
and it still writes the mirror unconditionally. Settings PUTs are not
serialized either: a key touched while one is in flight leaves with the
next flush without waiting for it.

### Camera Controls Strip
Both web strips expose skin smoothing when the device advertises it. The
shortcut writes the same streaming preference as Video, with zero as off.
On Android, the local and paired camera controls share the setting through
their settings source. Viewer pairings cannot write it.

**`web/src/hooks/useCameraControls.ts`** — the floating camera strip's
behavior, one factory consumed by two thin skins: the classic
`web/src/components/CameraControlsStrip.tsx` (inline SVGs, glass-pill CSS)
and the next kit renderer `web/src/components/next/views/live/CameraStrip.tsx`
(nx buttons/slider/selects). The skins arrive inside `StreamPreview` through
its `stripOverlay` slot — the component owns only the host geometry
(`.cam-strip-host`, bottom edge of the preview container, live-video-only,
taps stopped from reaching the focus surface), so fullscreen and the two
skins need no per-skin positioning logic. Zoom/torch/EV mirror rules and the
send throttle are covered in the state-machine table below; the numeric
verdicts are pure in `web/src/lib/cameraControlsPolicy.ts` (the
previewRetryPolicy shape) — including the strip's `zoomMax`, now the lib
verdict verbatim. The strip's `deviceEvRange` is deliberately not that
lib verdict: it stays the raw device-published range (null while
unknown) for the EV stepper, distinct from `effectiveEvRange`'s
±12-intersected span the settings fields offer (locally `evSpan()` in
`fields.tsx` / `ExposureCard.tsx`). The lens chips, focus/WB quick-selects reuse the
shared label maps in `web/src/lib/cameraLabels.ts` (formerly duplicated in
LensSelector, LensPanel, FocusCard, WhiteBalanceCard) — which now also owns
the scene/HDR/night-vision/flash maps (`SCENE_KEYS`/`HDR_KEYS`/
`NIGHT_VISION_KEYS`/`FLASH_KEYS`), consolidated there from the local copies
the effects, night-vision and interval-capture surfaces in both skins each
carried; the non-camera overlay/masking/recording-quality maps split the
other way into `labelKeys.ts` (see Web Label Keys). Every write is
admin-only on the device (RoleGatePolicy), so the viewer pair gets a disabled
strip with a hint instead of silent 403s.

### Web Label Keys
**`web/src/lib/labelKeys.ts`** — the non-camera wire→i18n label-key maps
every streaming/recording surface shares in both skins: `POS_KEYS`
(`Record<OverlayPosition, MessageKey>`, the overlay-position options),
`MASK_KEYS` (`Record<MaskingType, MessageKey>`, the masking-type options),
`QUALITY_KEYS` (`Record<RecordingQuality, MessageKey>`, the recording-quality
options) and `PHOTO_RESOLUTION_KEYS` (`Record<PhotoResolution, MessageKey>`)
+ `PHOTO_ASPECT_KEYS` (`Record<PhotoAspectRatio, MessageKey>`), the
still-photo resolution/aspect options both photo-capture surfaces
enumerate (`PhotoCaptureCard`, and `PhotoResolutionField`/
`PhotoAspectRatioField` in `cards/fields.tsx` behind
`PhotoCapturePanel`). Consumers span the classic cards (`OverlayCard`,
`PrivacyMaskingCard`, `RecordingCard`), the next panels
(`OverlayPanel`, `PrivacyMaskingPanel`, `MaskZoneInspector`) and the
recording-quality registry field in `cards/fields.tsx`, so a renamed wire
value or catalog key lands everywhere at once. Every map's values are
`MessageKey` — the literal key union `en` declares as a const object
(`web/src/i18n/en.ts`); the six other catalogs are complete
`Record<MessageKey, string>`, `t()` takes `MessageKey`, and
`catalogs.test.ts` mirrors the key-set equality and placeholder parity
at runtime. The split from
`web/src/lib/cameraLabels.ts` is the camera/non-camera boundary both
files' headers state: the camera-capture maps (lens chips, focus/WB, and
the scene/HDR/night-vision/flash maps consolidated there) stay in
`cameraLabels.ts`; overlay position, masking type, recording quality and
the still-photo options are streaming/recording concerns, not camera
capture, and live here. The one gallery-shaped exception:
`GALLERY_FILTER_KEYS` (`Record<GalleryFilter, MessageKey>`) is homed beside
the factory that owns the filter state (`createGalleryPager` in
`web/src/hooks/useGalleryPager.ts`), not here — both gallery skins
(classic `Gallery`, next `MediaView`) enumerate that Record with
`Object.keys` and call `t()` at render. The render-time `t()` timing
follows the `TYPE_FILTERS` precedent (`web/src/lib/eventPresentation.ts`:
a thunk array whose `label()` defers `t()` to render, enumerated there
by array map, not `Object.keys`), so the classic skin's
`[key, () => t(...)]` thunk timing is preserved.

### Twin-Surface Dedup Pilot (MultiCam + Gallery + Security + Auth + Automation/Clients/Timeline + Push/UnifiedPush/System)
**`web/src/hooks/useMultiCam.ts`** (`createCameraTile` / `createMultiCamDeck`),
**`web/src/hooks/useGalleryPager.ts`** (`createGalleryPager`),
**`web/src/hooks/useSecurityForm.ts`** (`createSecurityForm`),
**`web/src/hooks/useAuthForm.ts`** (`createAuthForm`),
**`web/src/hooks/useAutomationRules.ts`** (`createAutomationRules`),
**`web/src/hooks/useClientsList.ts`** (`createClientsList`),
**`web/src/hooks/useRecordingTimeline.ts`** (`createRecordingTimeline`),
**`web/src/hooks/usePushSubscription.ts`** (`createPushSubscription`),
**`web/src/hooks/useUnifiedPushTargets.ts`** (`createUnifiedPushTargets`) and
**`web/src/hooks/useSystemActions.ts`** (`createSystemActions`) — the
Camera Controls Strip precedent extended to the classic/next twin pairs
that had duplicated behavior and diverged: `MultiCamCard` /
`MultiCamPanel`, `Gallery` / `MediaView`, `SecurityCard` /
`SecurityPanel`, `AuthCard` / `AuthPanel`, `AutomationCard` /
`AutomationPanel`, `ClientsCard` / `ClientsPanel` and
`RecordingTimeline` / `RecordingTimelinePanel`, `PushCard` / `PushPanel`,
`UnifiedPushCard` / `UnifiedPushPanel` and the restart/reset actions of
`SystemPanel` / `SystemInfoPanel` are now thin skins (markup only) over
these factories.
Where the twins conflicted, the classic (fixed) behavior
wins, with two recorded exceptions:

- MultiCam (known divergence, fixed): the classic tile cleared its
  `<img>` `src` on unmount (issue #38 zombie multipart load); the next
  panel had dropped `tileImg` entirely, so the shipped default shell
  carried the bug. Both skins now wire `tile.tileImgRef`, and
  `dispose()`/unmount clears `src` and revokes any held auth frame.
  Beyond that the twins were behaviorally identical: readOnly gating
  (next-only, now a factory option classic simply doesn't pass), the
  next tile's `multicam-tile-live` faceplate class and `data-tooltip`
  (skin markup), and kit-vs-classic chrome all stay in the skins.
- Gallery (two known divergences, fixed): the fetch-generation guard
  (a superseded fetch drops its result instead of writing the grid —
  MediaView raced on filter/search flips) and the per-item batch-delete
  fallback (the batch endpoint's failure retries each id through
  `deleteMedia`, reporting `gallery.batchPartial`) now exist once, with
  classic semantics. Divergences found beyond those two, and how the
  factory settles them: a fetch clears `error` up front (classic; the
  next skin cleared only on success); `loading` stays the page-0 signal
  and `loadingMore` the append signal (each skin's markup keys off the
  one it always used); the mount fetch is the filter effect alone (the
  query effect skips its first run — MediaView used to fire twice on
  mount); a batch delete snapshots its ids up front (MediaView's success
  path re-read the live selection), clears the selection, and stays in
  select mode (classic; MediaView exited it) — including the classic
  quirk that a fully-recovered fallback still shows `gallery.batchFailed`.
  The one place the next skin's semantics win: a successful delete
  decrements `total` by the number actually deleted (classic left
  `totalItems` stale, inflating its load-more remaining count; the next
  header count is the server total, so both skins now count alike).
  The delete dialogs stay skin presentation over one confirm pair:
  classic gates on native `confirm()` then arms `confirmDeleteOne`,
  MediaView arms the same verb from its `ConfirmDialog` snapshot;
  classic's local viewer closes via the pager's `onItemDeleted`, while the
  next shell's shared-overlay viewer confirms in the overlay itself and
  syncs the grid through the viewer store's change handler (see Shared
  Media Viewer). The former classic-only extras (day jump, select-all,
  batch download) are now read by MediaView too, joined by favorites,
  order, density, and sentinel paging in the factory; the next skin's
  remaining divergences are presentation (kit controls, skeleton loading,
  keep-alive mount) over the same verbs. The Media view is keep-alive in
  both next shells after its first visit (hidden, route-gated listeners,
  handed search consumed on activation), and the sidebar/tab entries
  remember the origin screen like G/`/` always did.
  Tile keyboard activation converged the same way: both skins route a
  tile's keydown through the shared `galleryTileKeyDown` helper beside
  the factory (Enter/Space press the tile itself, the
  `target === currentTarget` guard runs first so inner controls keep
  their native activation, and Space `preventDefault`s to stop the
  page scroll). `useMultiCam.test.tsx` pins tile dispose/src-clear,
  rung/badge and deck hydrate/persist/capture;
  `useGalleryPager.test.tsx` pins the
  generation guard (out-of-order and stale-failure drops), the batch
  fallback, the delete total, and the viewer's search hand-off (a handed
  query seeds the box and the mount fetch, and is taken once — see Shared
  Media Viewer); `MultiCamPanel.test.tsx` /
  `Gallery.test.tsx` / `MediaView.test.tsx` are the skin smokes.
- Security (one known divergence, unified on the next approach): zone
  creation. Classic hand-built the added zone (`rectPolygonOf` +
  `nextZoneColor` + `newId`); the next panel called
  `motionZoneEditKind.createZone`. Verified equivalent field for field —
  same canned stepped rect, `Zone {n}` label one past the list, enabled,
  rectangle mirror, one rect-corner polygon, `nextZoneColor(list)` —
  except the polygon sub-id: classic derived `${zoneId}#0`, createZone
  mints a fresh id. The sub-id is opaque (the server's
  `normalizedPolygons` only makes ids unique within a zone, the editor
  addresses rings by whatever id they carry, no consumer parses the
  suffix), so both skins now add zones through `createZone` in
  `createSecurityForm.addZone`. Everything else was verbatim-identical
  logic modulo the next panel's readOnly gate (now a factory option
  classic doesn't pass: guarded save/saveDebounced, zone mutators,
  arm-day toggle, test alert, model download, siren/torch verbs) — the
  status-mirror effect, busy-guarded deterrence verbs, test-alert bundle
  and `mlModelView` discriminate live once in the factory. That bundle
  since moved verbatim to `web/src/hooks/createDeterrence.ts`
  (`createDeterrence`): `createSecurityForm` delegates to it and re-exposes
  the same signals/verbs flattened (classic `SecurityCard` and its tests
  unchanged) plus nested as `form.deterrence`, which `SecurityPanel` now
  passes to its siren/torch/test-alert fields — previously the panel
  created the form (a dead deterrence set there) and the fields each ran a
  second live mirror/busy/result set in the same panel; now there is one
  bundle per host (`CustomSectionPanel` likewise creates one and passes it
  down; see Custom Section Fields). Next-only
  presentation stays in the skin: the Live-editor entry (`openEditor`,
  stream-availability hint/tooltip), the arm-schedule prose sentence, and
  the slider hints classic never had; the factory carries the next-only
  `mlGate` read the diagnostics consume, and the object-detection ↔ motion
  rule's reads and verbs (`mlActive` / `mlInactive`, `setMlDetection`,
  `setMotionDetection`, `turnMotionOn` — see ML ↔ Motion Policy), so the
  two skins cannot drift on it. `useSecurityForm.test.tsx` pins
  the mirror, toggles (busy/rejection/readOnly), zone mutators (shape,
  stepping, the issue-#28 insecure-origin mint), the test-alert verdicts,
  the model view and that rule; `SecurityCard.test.tsx` /
  `SecurityPanel.test.tsx` (the shared `testing/addZone` contract, and each
  skin's wording of the rule) are the skin smokes.
- Auth (no behavioral divergence beyond readOnly): the twins were
  verbatim-identical logic — the refresh mirror with per-group dirty
  bits, both saves' payloads (the admin save re-logins after a rotation;
  the viewer save always rides the admin section with an empty admin
  password and never re-logins), session revoke, and the token surface
  (`saveStreamingPatch` partial saves preserved exactly: generate PUTs
  `{apiToken, apiTokenEnabled: true}` and shows the token once, the
  pairing JSON only in a secure context after a best-effort VAPID read;
  the toggle PUTs `{apiTokenEnabled}`). Each account's "Sessions expire"
  switch (issue #41) belongs to its own group — `sessionsExpire` rides the
  admin save, `viewerSessionsExpire` the viewer save alone, so one save
  never speaks for the other account — a wire without the flags reads as
  expiring (the device's default), and the hint under the roster says the
  rule applies to new sign-ins. The forwarded-client-IP trust (issue #41
follow-up) rides the admin save alone — its switch lives in the admin
section but outside the credentials block, with a hint saying when to turn
it on — and a wire without it reads as off (the device's default).
`createAuthForm` owns all of it,
  including the 10 s visible poll and the dirty-marking field mutators
  (a skin can no longer forget the dirty bit and let the poll revert a
  mid-keystroke edit); the next panel's readOnly gate is a factory
  option gating every write verb and mutator — `refresh` and the copy
  verbs were ungated in both twins and stay ungated. The next skin's
  animated, prefix-keyed session list stays skin presentation.
  `useAuthForm.test.tsx` pins the dirty mirror, both save payloads, the
  token/pairing/copy verbs and the readOnly freeze; neither skin had a
  test file, so the factory tests are the first coverage of the pair.
- Automation (editor already shared; divergences unified on the next
  panel's guards): `AutomationRuleEditor` + `useAutomationRuleDraft` were
  already one component — `createAutomationRules` is the list/rule
  management around it (60 s visible poll, whole-document PUTs adopting
  the sanitized response, editor open/save seam, Automation Test). Three
  divergences, all settled for the next panel's fixed shape: readOnly is
  enforced inside the factory — `persist`, `handleEditorSave` and
  `restoreTest` refuse while read-only, and a flip to viewer clears the
  armed dialogs and closes the editor (classic checked only its buttons,
  and neither its editor-save nor its restore path at all; its restore
  button now disables on readOnly too). Delete/test-run are arm + confirm
  pairs (`removeRule`/`runTest` snapshot, `confirmRemoveRule`/
  `confirmRunTest` act) with the classic skin's native `confirm()` as
  presentation in front of them (the GalleryPager pattern; the next skin
  arms from its `ConfirmDialog`). The summary derivations live in the
  factory in both shapes the skins' markup keys off: classic `whenText`
  (time rules "HH:mm · days") and its one-string `onlyWhenText`, beside
  next's `daysText`/`conditionJoiner` fragments. `useAutomationRules.test.tsx`
  pins poll gating (hidden ticks skip), the whole-document CRUD wiring,
  failed-save-keeps-editor, the arm/confirm verbs and the readOnly
  barrier + flip-clear; `AutomationCard.test.tsx` is green unchanged and
  the draft tests are untouched.
- Clients (poll seam unified): both skins hand-rolled the identical 3 s
  poll with the hidden check inside `refresh`; `createClientsList` now
  rides the shared `createVisiblePoll` — the intended change (flagged):
  classic gains the poll's tick gate through the one seam (same cadence),
  while the mount fetch and the post-kick refresh now run unconditionally
  instead of being swallowed whole when the tab is hidden. The kick is
  readOnly-gated in the handler (next; classic relied on `disabled`
  alone), the slot line withholds itself on non-finite counts (next;
  classic printed the fields verbatim), and the kicked-flash timer is
  superseded on a re-kick and cleared on unmount (both skins leaked it
  and could clear a newer flash early). `previewTotal` (the next header
  badge) is a factory read classic simply never renders.
  `useClientsList.test.tsx` pins the gating, kick/readOnly and the flash
  supersede; `ClientsCard.test.tsx` is green unchanged.
- RecordingTimeline (no behavioral divergence): the day-guarded
  session/marker fetches, day stepping and derived layout were verbatim
  identical in both copies; `createRecordingTimeline` owns them (the
  failed-sessions degrade and the day-scoped → unscoped marker fallback
  preserved exactly) plus the shared legend/ticks/`segmentStyle`/
  `openSegment` helpers. The one drift was presentation: the segment and
  marker titles now use the classic " · " separator in both skins (next
  had " — "). The next panel's now-line stays additive — its
  `withNowLine` option starts the 30 s clock behind `nowMs`/`nowPct`/
  `isToday`; classic never passes it and is unchanged. The day-picker
  glyphs and tooltips stay skin markup. `useRecordingTimeline.test.tsx`
  pins the stale-day drop, the degrade/fallback ladders, the today clamp
  and the now-line percent.
- Push (no behavioral divergence beyond readOnly): `refreshSubscription`
  (the mount tri-state + permission re-read), `enable`/`disable` behind
  `runGuarded`, the support verdict and `SUPPORT_HINTS`/`localizedPermissionLabel`
  were verbatim-identical in both copies; `createPushSubscription` owns
  them once, with the next panel's readOnly gate in `runGuarded` as a
  factory option classic simply doesn't pass. Key sourcing is unchanged:
  enable still subscribes under the server's VAPID public key from
  `getVapidPublicKey()` (/api/push/vapid-public) — never a status- or
  settings-derived key. `usePushSubscription.test.tsx` pins the mount
  refresh, the enable busy/message ladder (granted/denied/rejected, the
  subscribe options carrying that server key), disable's best-effort
  server delete, and the readOnly refusal.
- UnifiedPush (no behavioral divergence beyond readOnly):
  `refresh`/`remove` (remove→refresh→message)/`copyVapid`/the mount read
  were verbatim-identical; `createUnifiedPushTargets` owns them once,
  with the next panel's readOnly gate at the top of `remove` as a factory
  option classic simply doesn't pass — `refresh` and `copyVapid` were
  ungated in both twins and stay ungated. Presentation drift stays in
  the skins: the distributor separator (classic ` · `, next ` — `), the
  empty-state markup, and next's remove-button `disabled` (loading or
  readOnly; classic's button was never disabled). `useUnifiedPushTargets.test.tsx`
  pins the mount load, remove→refresh order, copy success/failure and
  the readOnly-gates-remove-only shape.
- System actions (restart/reset only — the diagnostics rows and their
  `formatUptime`/`batteryTempLabel` helpers stay per-skin display):
  `onRestart`/`onResetCamera` were verbatim-identical in their typed-
  refusal handling, the dead-connection-is-happy-path restart semantics
  (`restarting` stands on success or a dropped connection; only a typed
  refusal replaces it with the localized failure) and the
  reset→status-refetch choreography. `createSystemActions` owns them
  once, sans confirm: classic wraps `restart(mode)` in its native
  `window.confirm` (with its `restarting()` pre-guard), next keeps its
  `ConfirmDialog` and closes it before calling `restart` — exactly where
  its old handler closed it. Two divergences beyond the confirm settled
  here, both unreachable-change: the factory adopts classic's
  `restarting()` re-entry guard (next's handler had none; its dialog
  busy state and the restarting-note swap already prevented re-entry),
  and next's readOnly gates at both handlers' heads are now a factory
  option classic simply doesn't pass. `useSystemActions.test.tsx` pins
  the refusal/dead-connection happy paths, the re-entry guard, the
  reset refetch and the readOnly refusal.

### Push-to-Talk Engine
**`web/src/hooks/usePushToTalk.ts`** — the preview's continuous talk hold,
extracted from `StreamPreview.tsx` (the LiveAudioPlayer precedent: browser
primitives injected — secure-context verdict, getUserMedia, AudioContext
factory, socket factory, fallback uplink — so the lifecycle is
vitest-tested against fakes without mounting the preview). The engine owns
the mic tap (AudioWorklet blob, ScriptProcessor fallback, dead-ending in a
zero-gain node), the socket created before getUserMedia (CONNECTING-window
chunks held pending and flushed in order on open, spilled to the fallback
when the link dies), the per-chunk `readyState` verdict between WS and the
serialized HTTP uplink (`lib/pttFallback`), and the hold generation that
bails stale continuations at every await. `start()` flashes the localized
unavailable line (insecure / mic-denied / generic, plus the mid-hold
link-lost line) and still throws `TalkUnavailableError`; `stop()` holds the
busy phase through the drain so no press re-enters mid-cleanup; `dispose()`
is the unmount teardown. `StreamPreview` keeps only the button (pointer +
keyboard press-and-hold, logging + stopping a failed start), the
stage-loss effect calling `stop()`, and the `onCleanup(() => ptt.dispose())`
registration. The phase machine itself stays `lib/pttPhase.ts` (see the
`PttPhase` row below).

### Talkback Hold and Camera Gain
**`streaming/AudioStreamingManager.kt`** + **`streaming/TalkbackPolicy.kt`** +
**`streaming/PcmGain.kt`** — the half-duplex speaker/mic split (issue #48).
The socket token from `WsMediaRoutes` owns a continuous hold. The speaker
lock serializes HTTP and WebSocket writes, stop and expiry. Each chunk,
including silence, extends a monotonic deadline by three seconds. A
competing sender cannot renew that deadline. The owner's stop starts a
150 ms drain tail. A second stop or unrelated close leaves that tail
and the HTTP clip gate alone. The expiry job follows the latest deadline
even when WebRTC owns the only live mic. While the gate holds,
the shared mic fan-out substitutes equal-length silence for the
camera microphone samples (detection still taps the raw chunk first), so encoders,
TS/HLS, and the shared pre-roll keep capture cadence through a long hold
with pauses instead of starving. The gate propagates to the independent
WebRTC captures as `setMicrophoneMute` on WHIP/WHEP (`WhipPublisher`/
`WhepServer`, retained verdict applied to every newly built device
module, restored when the gate opens; the persisted stream-audio
preference and CameraX recording are never touched). The +6 dB camera
gain switch (`streamAudioGainBoost`, off by default) applies in
`publish()` after the detection tap and only to unmuted outgoing PCM —
`PcmGainBoost` soft-limits above −6 dBFS and ramps over 100 ms at the negotiated sample rate and channel count.
Settled unity passes through the captured bytes verbatim. The gain leg is the shared capture only
(MJPEG audio, RTSP, TS/HLS, pre-roll inherits it); WebRTC capture is
deliberately not boosted. Companion side: `DeviceConsoleViewModel`'s
talkback hold is generation-scoped — a mic flow that ends on its own
(read failure / permission loss) fails the hold honestly exactly once
instead of transmitting silence behind a stuck active flag, and local
playback ducks for the hold's duration (`ViewerFeed`). The PTT button
(`PushToTalkButton`, 72 dp/36 dp icon in portrait, compact in landscape)
is hosted outside the playback-controls conditional at a stable
bottom-center anchor, so buffering/reflow cannot unmount the gesture
mid-hold; pause/stop/exit end the hold, never auto-resume.

### Companion Grid Immersive
**`companion/ui/ViewerControls.kt` (`CameraGrid`)** + **`DevicesScreen.kt`**
— the paired-device grid gains an immersive mode (issue #48): the header's
expand action hides the header, tile labels, speaker buttons, gutters,
and system bars; a tile tap reveals a transient restore control (2.5 s),
tile opening works in both states, and Back steps immersive → chrome →
Devices. Mode, page anchor, and speaker id are hoisted into the Devices
navigation entry's saveable state, so opening a tile and returning
restores the originating grid on Back. The single view’s grid action
selects the other mode when returning from a tile and opens the standard
grid from the roster. The Devices entry consumes each `openGridSignal`
once, including across recreation. Toggling immersive never re-keys a tile, so grid players are
not restarted by a visibility change; a removed speaker device clears
the stale audible pick.

### Skin Smoothing
The camera controls shortcut and the settings slider share
`skinSmoothingPercentPref` through the local or paired SettingsSource.
The web Video card writes the same field.

**`camera/SkinSmoothing.kt`** (engine) + **`camera/SkinSmoothingEffect.kt`**
(CameraEffect) + the StreamingManager smoothing lane + the
`PhotoCaptureManager` post-step — one adjustable, on-device, edge-
preserving blend (issue #49; strength 0..100, off by default, zero a true
bypass) shared by every output: a blur copy blended back where the picture
is locally flat (GPUPixel's shape, source-built; no face mask in this
release, so flat backgrounds soften too). Live: `pushFrame` sends a
private copy down a conflated smoothing lane that fans out to web,
encoded (RTSP/HLS/pre-roll, filtered once), WHIP, and WHEP before privacy
masks/overlays — motion, ML, and event snapshots keep the original frame.
The arm64 implementation in `app/src/main/jni/smoothing.c` operates on
the private NV21 bytes directly with reduced horizontal scratch. Other
ABIs use the Kotlin implementation. Both round up partial blocks and use
the same integer weights and radius.

Preview and recordings use a CameraEffect that preserves the camera
timestamps. Crossing zero changes the surface graph on a safe bind.
Strength changes above zero update shader uniforms. The session arbiter
protects an active recording, so enabling a previously absent effect
during a take requires the next bind. Effect bind failure retries without
the effect to preserve capture.

Photo destinations freeze strength at capture. A nonzero setting stages
the JPEG, filters it in 64-row strips, and renames a completed replacement
with the original EXIF orientation over the staged file. A filter timeout
keeps the entire original JPEG. MediaStore publication uses a pending row
and the encrypted destination filters before encryption. RAW is unchanged.

### Fullscreen Policy
**`web/src/lib/fullscreenPolicy.ts`** — the full-screen preview's decisions,
pure and vitest-pinned (the previewRetryPolicy / transportSwitch shape): the
browser primitives stay in `web/src/hooks/useFullscreen.ts`, the verdicts live
here. `chooseMode` takes native `requestFullscreen` on the shared
`.preview-container` (every player rung — MJPEG img, HLS/WHEP video, H264
canvas — rides inside it) and falls back to a CSS fixed-overlay when the API
is absent or its request was rejected (iOS Safari rejects every time, so the
rejection is sticky and later toggles go straight to the overlay).
`wakeLockVerdict` acquires a screen wake lock only while fullscreen AND the
stream is live AND the API + secure context allow it — the fullscreen-scoped
rule is the load-bearing pin (an active stream alone never holds the screen),
and `shouldReacquire` re-requests it on visibility regain (the browser drops
the lock when the tab hides). `escapeVerdict` splits ownership: native
fullscreen leaves Escape to the browser, the CSS overlay exits unless a higher
overlay (the media viewer, the shortcuts help) owns Escape first. `hintKey`
flashes the one subtle degradation hint (insecure context with the wake-lock
API present → needs-HTTPS; no fullscreen at all → unavailable) and stays silent
for a simply-missing wake-lock API. The hook lifts the active bit to App
(`onFullscreenChange`) so `overlayActive()` includes it and the gallery defers
Escape while fullscreen; the in-container exit button and hint ride inside the
container because the action bar is invisible in native fullscreen. On the
Monitoring Deck the gesture that enters is a double tap or a double-click
instead of a zoom (see Double Tap): the stage carries `touch-action: none`,
so the browser's own double-tap zoom stands down, and the request is made
from the second tap's `touchend`, where user activation still allows it.

### Masking Zone Editor
**`web/src/lib/maskingZonePolicy.ts`** — the default console's draw-to-edit mode
for privacy masking zones: an editing state on the Live stage (next UI only;
the classic `PrivacyMaskingCard.tsx` keeps its percent sliders). While it
runs, the stage's persistent `StreamPreview` is switched to the MJPEG feed —
the exact frame the device paints masks on — and a zone layer maps gestures
onto the picture with a contain-fit rect computed from the media element's
own box (`pictureMeasure.ts`, the measuring surface the motion overlay
shares too — see Picture Measure), so coordinates are normalized to the PICTURE, never the letterboxed
container. The split: `maskingZonePolicy.ts` is the pure geometry (frame
rule, drag/resize/move verdicts, vitest-pinned), `web/src/lib/
maskEditStore.ts` is the module-level "an edit is running" shared state
(arm-then-own: entry points arm, the Live view mounts the session),
`web/src/components/next/views/live/masking/zoneEditSession.ts` is the
controller factory (signals, targeted `saveStreamingPatch` per gesture end
— one in flight, latest wins — and the debounced publish on "Done"), bound
to the masking kind by `maskEditSession.ts` beside it, and the components
there (`MaskEditLayer`, `MaskEditBar`, `MaskZoneInspector`,
`MaskingQuickPanel`) are the picture and chrome skins. The draft lives
locally so the settings poll cannot clobber it; a failed save toasts and
the next commit retries. The editor mounts only after streaming settings have
hydrated, so a default-first empty value cannot replace saved zones, and an
armed draw owns presses over existing zones. (The store, the controller, the
layer and the bar are the motion-zone editor's too — see Motion Zone
Editor.) Zones paint on MJPEG and every
live encoded output (RTSP, HLS, WS video, RTMP, SRT, muxed TS, WHIP, WHEP and `/sub`),
plus the retained detection-snapshot fallback. Native recordings, saved photos,
on-device Preview and direct high-resolution captures use separate CameraX
paths and remain unmasked. Manual percent entry survives as a collapsed
fine-tune row in the inspector. Since issue #36 a masking zone is one
treatment over disconnected sub-region polygons: the Bitmap painter clips
pixelate/blur to the ring's Path (an axis-aligned ring keeps the plain
rectangle paint), and the NV21 compositor paints through `PolygonScanline`
spans (conservative coverage — a touched edge pixel is painted, never
leaked), resampling only inside the ring.

### Polygon Scanline
**`streaming/PolygonScanline.kt`** — `spans(pointsPx, top, bottom)` returns,
for each row in `[top, bottom)`, the x-ranges a pixel-space ring covers.
Pure math (no Android types), so the NV21 compositor's polygon painting is
JVM-tested without a Canvas (`PolygonScanlineTest`).

Coverage is deliberately conservative: a span starts at the floor of its
left crossing and ends at the ceil of its right crossing (exclusive), so a
pixel the polygon merely touches is still covered. For privacy masking that
is the safe direction — an edge pixel is painted rather than leaked. Motion
detection does **not** use this: there a touched cell is not motion, so
`MotionZoneMask` samples cell centres instead. Crossings are half-open on
the row centre, so a vertex sitting on a scanline toggles exactly once, and
rows with no crossing are absent from the map.

### Motion Zone Editor
**`web/src/lib/zoneEditKind.ts`** — what differs between the two zone
editors the Live stage hosts, written down once. The Masking Zone Editor's
machinery — the store, the controller, the picture layer, the bar, the
inspector — is one implementation over a `ZoneEditKind`: the settings key the
list lives under (`maskingZones` / `motionZones`), the master switch that
gates it (`maskingEnabled` / `motionDetectionEnabled`), what a freshly added
zone starts life as (a blackout with the standard parameters / an enabled
zone named "Zone {n}", one past the list — the Security panel's Add zone
makes one through the same `createZone`), the kind's own equality, the
inspector-section items its editor answers to (`itemIds`: the entry
control's, the master switch's, the zone list's), and every word the shared
chrome speaks (`messages`: the bar's hints, the layer's readout, the
inspector's fields, the refusal and the save failure). Everything geometric
is shared because it is the same operation. The split: `maskEditStore.ts`
holds whichever kind of edit is in progress (`zoneEditActive`,
`zoneEditKind`, `startMotionEdit` beside the masking names; a focus zone is
readable only by its own kind's editor),
`web/src/components/next/views/live/masking/zoneEditSession.ts` is the
generic controller (`createZoneEditSession`; `maskEditSession.ts` and
`motionEditSession.ts` bind it to a kind and keep each editor's names),
every commit is a targeted `saveStreamingPatch` of the kind's one list key
so a motion edit never carries a mask, and `MaskEditLayer` / `MaskEditBar` /
`ZoneInspector` are kind-agnostic skins that keep their `Mask` names (the
bar registers under the kind's entry item, `masking.edit` / `security.edit`,
so a host that hides one kind's entry control does not take the other
kind's bar with it). `MaskZoneInspector` and `MotionZoneInspector` bind
`ZoneInspector` to a kind and add only what that kind's zone carries beyond
a name, a flag and a rectangle — the masking kind, the type badge and the
type/parameter fields — over the geometry fields in
`zoneInspectorFields.tsx`; both lead with a warning row while the master
switch is off, since the switch is the device's gate, and its action turns
it on through the streaming mirror. The Live view answers an armed edit of
either kind with the same contract, and the store holds one edit: an edit of
the other kind armed while one runs ends the running one the way its own
Done does, then is answered in its place. Entry points, both in the
Security panel: "Edit zones" opens the editor with no zone selected, and
each zone row's key — the zone's name — opens it on that zone; both arm the
edit and route to Live, and stand down while the web stream is off (the
reason printed on the row as text, and carried as the disabled control's
tooltip) and for a viewer, since the Detection view hands the panel its
read-only verdict through the inspector-section context the way the Live
view does for its decks. The zones block keeps its place under the motion
detection switch, as the Privacy panel's keeps its under the masking switch.

Since issue #36 both kinds' zones are main zones over sub-region polygons:
the editor draws them with two tools (the rectangle rubber band, or clicked
polygon points closed on the first point), selection runs zone → sub-region
→ vertex (vertex handles drag points, a ring drag moves the ring, the
fine-tune numbers re-fit the selected ring's bounds), and each main zone
wears a colour derived from its list position (`zoneColorAt` in
`lib/maskingZonePolicy.ts`) — same colour, same main zone, by construction,
never stored. A draw arms into the selected zone as another sub-region
("Add area"), or starts a new main zone when none is targeted. The legacy
rectangle fields mirror the first ring's bounds on every save.

### Picture Measure
**`web/src/components/next/views/live/pictureMeasure.ts`** — the one
measuring surface every layer that draws on the Live stage's picture
shares: the masking zone editor's layer and the motion overlay.
`measurePicture` anchors to the contain-fit rectangle of the frame inside
the media element's box, so a mark at 50% of the picture is at 50% of the
device's own frame, letterboxing or not. It measures the MJPEG rung's
`<img>` only (`isMjpegImage`, `intrinsicSize`) — the one rung that paints
the whole frame the device sees; the videos (whep, hls) and the canvas
(h264) centre-crop it, so anything measured against them would sit wrong
on the stream. A layer on another rung is the no-picture case, waiting
chip and all. `observePictureMeasure` is the shared re-measure wiring
(element `load`/`loadedmetadata`/`resize`/`transitionend` listeners, a
ResizeObserver over element + host, the window) behind both layers, with
their two divergences as options: `seedLoadedSize` seeds the load guard
with the element's current frame size, so a same-size `load` is turned
away unmeasured (the zone editor; unseeded, the first `load` always
re-measures — the motion overlay), and `windowResize: 'always'` registers
the window listener once with the component across media changes (the
zone editor) while the default `'withElement'` registers it per element,
only while an MJPEG `<img>` is on stage (the motion overlay).

### Motion Overlay
**`web/src/components/MotionOverlayPicture.tsx`**,
**`web/src/components/next/views/live/motion/MotionOverlayLayer.tsx`**,
**`web/src/lib/motionOverlayStore.ts`**,
**`web/src/hooks/useMotionLive.ts`**, **`web/src/lib/motionLiveMask.ts`** —
the Live stage's picture of what the motion detector sees right now: every
changed cell of its latest sample, the gate's boxes, and a readout of the
sample's own numbers (the cells it counts, the minimum they are judged by,
the threshold). It is the tuning panel's eye: whether a zone takes the
motion it was drawn for, where the minimum area is clearing, how noisy the
sensor is tonight. `createMotionLivePoll` polls `GET
/api/detection/motion/live` at a fixed `MOTION_LIVE_POLL_MS` (200 ms — the
rate the read is built for) for exactly as long as it is active, and no
longer: an overlay turned off, a stage not on screen, or motion detection
switched off asks nothing — the layer still stands on its stale note while
`detectionOn` (the hosts' settings read) rests the poll (TC-42-FIX-04's
fix). A
tick never stacks on a read still in flight, a hidden tab skips its ticks,
and a failed read clears the sample rather than leave the last thing it
happened to see. `decodeMotionMask` unpacks the device's bit-packed mask
(`MotionLiveMask.encode`) and `paintMotionMask` paints it onto a canvas of
exactly one pixel a cell, which CSS scales pixelated to the picture — the
colour and the opacity are the stylesheet's. `motionOverlayStore` is the
module store the picture's host reads instead of props (the pipStore and
maskEditStore pattern), and two hands ask for the overlay: the user's
switch on the stage bar, which stays until turned off
(`motionOverlayRequested`), and a motion-zone edit, which holds it on for
its own length (`motionOverlayHeld`) because the cells are what the zones
are drawn against — whether the minimum area clears inside them is the
question that edit asks — so the editor needs no switch.
`motionOverlayShown` is either.

Both shells mount the layer through `MotionOverlayPicture`, the one wiring
behind StreamPreview's `pictureOverlay` slot: the poll and the layer,
standing for exactly as long as its `active` verdict holds. Only the
verdict is each host's own. The console's passes a memo — the Live stage
alone, never the dock (its picture is too small to read) and never the
monitoring deck (which takes no picture overlay, so no poll exists there) —
and the classic shell passes `motionOverlayShown` itself, its one picture
always being the stage (issue #42: the classic action bar had the switch,
and nothing was behind it). In the console the layer rides the slot beside
the zone editor's layer, under it, so zones draw over the cells. It takes
no pointer (the picture's own gestures go on underneath), says so on
another rung instead of drawing cells in the wrong place, and draws no cell
of a sample the device marks stale (see Motion Diagnostics Web Handler).

Its rules are written twice, on purpose. Once in
`web/src/styles/next/views/motion-overlay.css`, strictly under
`[data-ui='next']` — a test there keeps the console's rules from reaching
the classic shell — and once as the classic twin in `web/src/App.css`
("THE MOTION OVERLAY — CLASSIC SKIN": `:root:not([data-ui='next'])` onto
`--lc-*` tokens, the info blue where the console has cool, the same
z-index rung of 14 in the container's shared ladder).
`components/legacy/LegacyShell.test` pins the twin's coverage by its set of
selectors: a rule added to one stylesheet is a rule owed to the other. The
switch's on colour (`.action-btn-cool`) is written in both dialects too —
`live.css` for the console, `App.css` beside the latched keys for classic.

### Motion Suggestion
**`web/src/lib/motionSuggestion.ts`** — what the object-detection gate has
been doing with the motion it saw, and what to do about it, read from the
device's two diagnostics: the pipeline's counters (the stats route's
`motion` block) and the suppressed record. Pure arithmetic over the wire
shapes and no DOM, so the rules are tested without a panel. It is the web
twin of the device's `MotionSuggestionPolicy` (see Motion Suggestion
Policy): `motionSuggestions` is the same rule, worst first, so a change to
one is a change to both. `suppressedWhy` reads one recorded episode off
the log against the settings as they stand now — the entry does not carry
the floor or the groups it was judged by — and answers `unknown`,
`unclassed`, `classOff`, `belowFloor`, or `passesNow` (the settings have
moved since, and this one would now alert). The gate's own classes come
first: of the labels in a group the best scoring one explains the entry,
whatever else the frame held — a chair at 90% does not explain a miss
when a cat sits under the floor. The class groups are the checked-in
`web/contract/ml-classes.json`, which the app's `DetectionClassPolicyTest`
pins to the real groups, so the dashboard judges by the gate's own list
with no hand copy to rot; `scorePercent` floors a confidence, so a reading
never shows a score at the floor it fell under.

### Motion Diagnostics Panel
**`web/src/components/next/views/detection/MotionDiagnostics.tsx`** — the
Security panel's read of what object detection has done with the motion it
saw: a banner saying the one thing worth acting on (the rule above; amber
for the state that lets alerts out unchecked, cool for the gate at work),
the six counters under it — the tally, the gate's verdicts, the pipeline —
and the record of what was kept back, `ROWS_SHOWN` (5) rows before "Show
All", each with its why, its snapshot and its time. One read for both
diagnostics, since they explain each other (a suppression count over an
empty record would read as a fault of the panel, not of the gate); it
rides the visible poll (`POLL_MS`, a minute), a failed read leaves the
last good reading standing under a notice, and only the newest read may
land, so a poll in flight across a clear cannot refill the record.
Snapshots are read per entry — cached by id, a UUID, and only for the rows
on screen. Clear is behind a confirm and closed to a viewer.

### Gallery Page
**`streaming/web/GalleryPage.kt`** — the pure `/api/gallery` pagination:
`of(items, type, page, pageSize, query, favoriteOnly, order)` narrows by
type, then favorites, then by the file-name search (`query`: a
case-insensitive contains through `GallerySearchPolicy`, blank matching
everything) before it pages, so a searched-for file is found whatever page
it sits on — which the dashboard viewer's "Open in Gallery" relies on
(see Shared Media Viewer). `order` is lenient like `type`: anything but
`oldest` serves the snapshot as-is (the store's newest-first invariant);
`oldest` sorts ascending by timestamp with an id tie-break, before the
window — a client-side sort could only order loaded pages. `total` always
reflects the filtered count. `GalleryWebHandler` parses query params,
delegates, and serializes; it serves the store's current snapshot honestly
(no token fire-and-forget refresh inside the request). The favorites write
is `POST /api/media/batch-favorite {ids, favorite}` (explicit value,
partial-tolerant, reports only changed ids via
`CaptureHistoryStore.setFavorites`; admin-only like every media write).
Freshness for the web gallery rides the status lane: `StatusResponseDto`'s
`mediaCount`/`latestMediaTimestamp` pair (one store read per snapshot in
`StatusWebHandler`) lets the Media view pill/auto-merge new captures
without a second streaming surface.

### Web Auth Gate
**`streaming/WebAuthGate.kt`** — the auth policy for the web client: session
tokens, rate-limited PBKDF2 login (`login`), request authorization
(`authenticate`), CSRF origin checks (`isCsrfSafe`), and the stateless
API-token verdict (`authorizeApiToken` — GET/HEAD on protected routes except
the auth routes and the browser push subscription list, POST
only on the exact routes Token Write Policy allows, never an `/api/auth/`
route; while the token setting is off the verdict fails closed and the
headers are inert). Owned by the Streaming
Manager so sessions survive a server recreation (e.g. a port change), and
mirrored through the `SessionPersistence` hook (`AuthSessionStore`, an
atomic-write file in app-private `filesDir`) so they also survive an app
restart — the gate reloads and re-prunes the map at construction;
`StreamingServer` only translates HTTP requests onto its interface. Time
flows through the injected `clock: () -> Long` (the Rtsp Session Authorizer's
pattern), so the 60 s lockout and 24 h session expiry are JVM-tested;
login failures carry a typed `LoginFailure` (NotConfigured / RateLimited /
InvalidCredentials) and the Auth Filter maps reason → status — it never
string-matches the human-readable message. Credentials are read live through
the gate (the manager-owned reference *is* the provider); no auth snapshot is
re-applied when the server is recreated.

**Per-account expiry (issue #41).** `StreamAuthSettings.sessionsExpire` /
`viewerSessionsExpire` — switches only the dashboard offers, both default
on — reach the gate through `StreamingManager.updateAuthSettings` →
`setSessionExpiryPolicy`. On, a sign-in lives `SESSION_DURATION_MS` and its
cookie carries `Max-Age=SESSION_MAX_AGE_SEC`. Off, the session is minted
with `expiresAtMs = null` — no date at all, never a far one that could come
due — and the cookie asks for `SESSION_PERSISTENT_MAX_AGE_SEC` (400 days,
the ceiling every browser shares; a longer Max-Age is cut to it, not
refused — once the browser forgets the cookie the record stands, harmless,
until revoked). The nullable expiry is what `isExpiredAt` judges everywhere
a record is read, the restore included; `AuthSessionStore` persists it as
an absent `e`, whose default is load-bearing (the writer omits nulls, so a
required `e` would fail the whole file on the next start). The roster and
the cap's eviction read one order, `sessionOrder`: soonest end first — the
sign-in order while every session lived a day — then the sessions that
never run out, oldest sign-in first (`createdAtMs`, the `c` field). A flip
back to expiry is heard at once: that account's live no-expiry sessions get
a day from now, persisted with the flip. A flip to never-expire waits for
the next sign-in, because an expiring session's cookie was minted to die
with it. **The first policy a gate hears is its baseline, never a change:**
`authSettings` is a shared flow, so the Settings Applier hands the gate the
store's placeholder (expiry on) before the saved flag follows it — read as
a change, that placeholder would cut every never-expiring session restored
from disk down to a day at each start. Nothing is left behind by skipping
it: a session the saved flag forbids cannot be on disk, since the tightening
persisted before that flag could be saved. Writes fold flag-wise — the
handler (`AuthWebHandler`) keeps the stored value for a flag a write leaves
out, so a client that predates the flags and a save speaking for the other
account cannot clear one, and the companion's PUT never names either.

**Forwarded client IP (issue #41 follow-up).**
`StreamAuthSettings.trustForwardedClientIp` — default off, a dashboard-only
switch like the expiry flags — reaches `StreamingServer` as a live provider
lambda (`StreamingManager.trustForwardedClientIp`, hot-swapped by
`updateAuthSettings`, handed in at `createServer` like the encoded/HLS
providers, so a server recreation keeps it and the auth flow's placeholder —
also off — tightens nothing at start). `StreamingServer` resolves the
caller's address once per request through **`ClientAddressResolver`**
(`streaming/ClientAddressResolver.kt`, pure) and every recorded-address
surface reads that verdict: the login's rate-limit key and session record,
the authorize/login audits, the `/stream` and `/stream.ts` clients rosters, the HLS viewer
identity, and `ApiRequest.remoteIp` into the audit log. Untrusted, the
verdict is the socket peer and no header can forge it — the same address
keys the login lockout, so trust is never inferred from the peer. Trusted,
the rightmost valid `X-Forwarded-For` entry speaks (the hop the nearest
proxy appended; client-forged chain prefixes sit left of it), then
`X-Real-IP`, then the peer; tokens are shape-validated only (brackets/ports
stripped, `unknown` skipped, never DNS-resolved). The wire mirrors the
expiry flags: `AuthConfigDto.trustForwardedClientIp` is always sent on GET
and nullable on PUT (omitted keeps the stored value — the viewer and
companion saves never name it; the companion's read model maps an absent
field to off). A session's recorded address is minted at sign-in, so
toggling trust changes new sign-ins' records at once but existing sessions
keep the address they were minted with.

### Viewer Role Gate
**`streaming/web/RoleGatePolicy.kt`** — the pure viewer-verdict matrix
behind `HttpAuthFilter`'s role gate: ADMIN (and the API token, and
auth-off) allows everything; a VIEWER session reads everything except the
admin-only GETs (`/api/auth/config`, `/api/auth/sessions`,
`/api/audit` + `/api/audit/export`, `/api/settings/export`) and writes
nothing except its own logout, the talkback
uplink (`/api/audio/uplink` — the doorbell-intercom use; the WS twin
`/ws/talkback` rides the sidecar's cookie gate with no role by the same
decision), and the detection-event ack verbs (`POST
/api/detection/events/ack` and `…/{id}/ack` — read-triage state, a
reader's act; deletes and clears stay admin-side). Every denial the filter answers 403 is audited as
`access.denied` (the CSRF refusal folds in with a `csrf` reason) — the
audited paths outside the router seam. Credentials
are the optional second pair on the Web Auth Gate (`setViewerCredentials`);
sessions carry their role, and the token path never mints sessions so it
has no viewer form. The web client's answer to the role is the Viewer Shell:
a viewer session is handed that screen instead of the operator console, so
the keys the gate would refuse are never on screen to be pressed (the gate
stays the enforcement — the shell is only what the session is shown).

### Token Write Policy
**`streaming/web/TokenWritePolicy.kt`** — the exact POST routes a valid API
token may write (stream/web/RTSP/RTMP/WHIP/SRT start and stop, `/api/capture`,
recording start and stop, siren, torch, the live lens controls, the
interval-capture loop, the model downloads, the detection-test alert, the
motion-capture pair, the detection-event ack routes (bulk exact-match plus
the `/{id}/ack` suffix rule — ack is read-state), `/api/system/restart`, the automation test's
arm/restore pair, and the UnifiedPush receiver pairing routes). Every path
outside the list stays read-only for tokens. The list deliberately contains
no `/api/auth/` route; under `/api/push/` it contains only the two
receiver-facing UnifiedPush routes, so a bearer token never mints sessions,
rotates credentials, logs out, or registers a browser push subscription.
The UnifiedPush routes are the one deliberate persisted-state exception:
a token holder can enroll a receiver and therefore route future detection
alerts to it, so treat the token as a push-enrollment credential; the
browser subscription list is session-only (GET/HEAD included) and
invisible to tokens. The whole method-and-path verdict is
`TokenWritePolicy.allows(method, path)`: GET/HEAD anywhere outside the
session-only prefixes (`/api/auth/`, `/api/push/subscriptions`), POST on
exactly the allow-list above, and nothing else — a PUT or DELETE is never a
token's to send. The Web Auth Gate's `authorizeApiToken` calls it (then
compares the token itself), and `OpenApiSpec` derives each operation's
`security` from it, so the document cannot promise a bearer token the gate
refuses. The list is a deliberate subset of the ApiRouter's POST rows —
every listed route is one the router declares, and a route the router does
not register has no business being token-writable (the negative space —
persisted configuration, credential control, destructive media actions,
browser subscriptions — is pinned as exactly the POST rows left off).

### Frame Pipeline
The MJPEG pump expires its snapshot cache after one second. When the
last viewer leaves and JPEG encoding stops, the next snapshot can use
the live capture fallback.

**`streaming/FramePipeline.kt`** — the web frame path: YUV in, overlaid JPEG
out. Owns the frame-interval throttle (thermal + adaptive), JPEG quality
resolution, YUV→JPEG conversion with reusable buffers, the conflated queue,
and the processed/dropped counters. Its single worker reuses a private NV21
rotation buffer through synchronous JPEG compression. StreamingManager gates activity and feeds
`server.updateFrame` through the pipeline's listener; the pixel work sits
behind `push()` without dragging in lifecycle. The accept/reject tick itself
is the shared `FramePacer`, and the fps→interval derivation is
`streaming/FrameTiming` (`effectiveFps` falls back to
`StreamDefaults.STREAM_FPS`) — one home each for the web and RTSP push
paths. The overlay/masking pass is gated by
`OverlayLayoutPolicy.overlayPassNeeded` — text overlay on, or masking with
at least one enabled zone — not by the text overlay's `enabled` flag alone,
so privacy-only masks still burn in with the clock/name box switched off.

### RTSP Server
**`streaming/rtsp/RtspServer.kt`** — the RTSP output. Its interface is
`start(initial: RtspConfig)` / `apply(config)` / `feedVideo` / `feedAudio` /
`stop`: `RtspConfig` is one immutable value (video, audio, auth), so the old
order-sensitive setter bag is gone, and both entry points clamp the config to
its `StreamDefaults` bounds (`normalize`). What `apply` does live vs what
restarts is a pure verdict — `RtspConfig.diff(old, new)` classifies each
changed field HotSwap or NeedsRestart (video bitrate genuinely hot-swaps in
the encoder; audio bitrate does not, so it restarts) — the code, not a
comment, owns the promise. Structural changes restart the server (StreamingManager's
call). RTP sequence/SSRC state lives
in per-start `RtpPacketizer`/`AacRtpPacketizer` instances — no global reset
ritual — over the shared `RtpStreamState` header writer. RTP timestamps are
wall-clock anchored (`RtpTimestampClock` — one shared `RtpEpoch` for video,
sub, and audio, so A/V stays aligned; the fixed per-delivered-frame increment
froze players during delivery gaps and fast-forwarded the bursts that
followed). The video fan-out
is keyframe-gated per client: every PLAY (re)arms a per-client wait and
requests a sync frame from the encoded source, and `acceptVideoAu` passes a
client's first bytes only on the next keyframe AU — a mid-GOP join never
receives P-frames it cannot decode. Sending is decoupled from the drain
thread: each ClientSession owns one bounded queue of whole `$`-framed AUs
(video RTP + RTCP, audio, sub — one typed queue preserves the
interleaved-channel ordering) and one daemon writer thread that does the
blocking socket writes; the drain thread only offers, and a congested client
drops its oldest AUs under `RtspSendPolicy` instead of stalling the encoder
and every other sink. YUV rotation and
conversion live in `core/YuvConverter`, encoder color-format selection in
`EncoderFormatPolicy`; the session/track state machine stays here, but the
protocol knowledge behind it is pure: `RtspRequest` (wire parsing),
`RtspSessionAuthorizer` (Digest/Basic ladder + the nonce store it owns; the
challenge advertises Basic by default since issue #37 — the persisted
`rtspBasicAuthCompat` flag is default-on at read and a one-time
marker-gated store migration flips installs whose stored `false` was the
old default materialized by a settings save, while Digest verification
itself is accepted in either mode; every rejection carries a stable
reason token — `no-header`, `basic-bad-password`, `digest-bad-response`,
`digest-uri-mismatch`, the nonce verdicts — which the server logs per
request with method, normalized path, and scheme word (never the header
value), and the advertised scheme rides the start/apply log lines, so a
field handshake failure names its exact ladder rung from logcat alone;
the FFmpeg-shaped DESCRIBE→401→retry→SETUP→PLAY sequence is pinned at
socket level by `RtspServerLoopbackTest` in both advertised modes),
`RtspUriPolicy` (track-id grammar, path normalization, method allow-list),
`RtspSessionProtocol` (the SETUP transport verdict, the CSeq monotonicity
ladder, the Session-header parse, PLAY's RTP-Info, the RTCP sender-report
bytes, and the `$`-interleaved framing — all byte-pinned by test),
and `SdpBuilder`. AAC, like video, is packetized once per access unit across
all listeners so a second viewer cannot introduce sequence gaps (#48).
Audio sender reports map its sample clock to the same wall clock as video
on each listener's negotiated RTCP channel.
ClientSession only reads requests, asks the authorizer,
consults the policies, and enqueues frames (its writer thread delivers them)
— the security surface is JVM-tested without a socket.

### RTP Timestamp Clock
**`streaming/rtsp/RtpTimestampClock.kt`** — the RTSP media clock as pure,
injectable math: `RtpEpoch` anchors lazily on the first `elapsedMs()` over a
`nowMs` source (RtspServer passes `SystemClock.elapsedRealtime()`), and
`RtpTimestampClock(clockHz, epoch)` maps elapsed milliseconds to ticks
(`elapsed * clockHz / 1000`), clamped strictly increasing (`computed <= last`
⇒ `last + 1` — the HlsManager anchor shape, so a backwards or stalled clock
never rewinds or repeats a timestamp). One shared epoch with three clocks —
video and sub at 90 kHz, audio at the configured AAC sample rate — keeps A/V
aligned while each stream's tick rate stays its own; `reset()` re-anchors on
server start. `peekNext()` is the non-anchoring lower bound PLAY's RTP-Info
reports (a DESCRIBE/PLAY exchange must not start the media clock); `current`
is the last emitted tick. Timestamps grow unbounded as Longs — the wire
writers already mask to 32 bits (`RtspSessionProtocol.senderReport`,
`RtpStreamState`). The retired fixed `90000/fps` per-delivered-AU increment
(`FrameTiming.rtpClockIncrement`) was the freeze-then-catch-up bug: irregular
delivery (throttle, lag gate, thermal) made the media clock stop during gaps
and jump during bursts, so players froze and then fast-forwarded. JVM-pinned
including the 500 ms-stall regression (a ~45 000-tick jump, not 3 000).

### RTSP Send Policy
**`streaming/rtsp/RtspSendPolicy.kt`** — the per-client congestion verdict at
the queue offer, pure and JVM-tested: `onOffer(queueSize, capacity,
isKeyframeAu, nowMs, lastKeyframeRequestMs)` returns drop count (oldest whole
AUs, `maxOf(0, size + 1 - capacity)`, capacity clamped ≥1 — the incoming AU
is never dropped), keyframe-gate re-arm, and keyframe request. Two load-bearing
rules: a drop re-arms the keyframe gate **unless the incoming AU is itself a
keyframe** (it is the fresh sync point — rearming past it would stall a whole
GOP), and keyframe requests ride a 1000 ms cooldown (without it, sustained
congestion requests a sync frame per drop and the encoder goes all-intra —
bitrate explosion). The accepted tradeoff: a congested client gets
GOP-cadence refreshes, not growing latency. The queue bound is 8 AUs
(~330 ms at 24 fps). Beside it, **`RtspSendTap.kt`** windows the writers'
real send-time samples (≥100 ms before emitting): per-AU LAN writes finish
sub-millisecond, and `NetworkQualityMonitor.recordEncodedSend` drops
`durationMs <= 0` samples — an unwindowed tap at the writer would silently
disable adaptive encoded bitrate. The tap fires only from the writer threads
measuring blocking writes, never from the drain thread's offers.

### RTSP Output
The RTSP settings action runs through StreamToggle. The running status
and URL describe the listener, independent of the persisted enable flag.

**`streaming/RtspOutput.kt`** — the manager-side RTSP owner: retained
`RtspConfig` while stopped, server lifecycle, the audio `InputStream` handle,
URL building, and the audio-wanted/mic-arbitration decision. The
restart-vs-apply choice has one routing point: an internal
`update(trigger, transform)` lands the config change, diffs old vs new
through `RtspConfigDiff`, and routes — any NeedsRestart field restarts,
HotSwap-only changes go to `server.apply(config)` — with explicit triggers
for the audio-track ladder (audio config restarts whenever the track is
wanted) and for audio-wanted flips. The per-setting setters are one-line
delegates over `update`, plus the coalesced `setAudioConfig(wanted, bitrate)`
single-restart entry the manager's audio snapshot routes through; the bind
host is retained beside the port (`setBindHost`, restart-if-live like
`setPort`, resolved manager-side by the Server Bind Policy — issue #44);
`StreamingManager` keeps its public surface (the
Settings Applier's audio write is one coalesced call) and delegates — the manager retains fan-out and
web/mDNS concerns the way `FramePipeline` absorbed the web frame path. TLS
is an `rtspTlsActive` verdict the manager owns (`secure = { rtspTlsActive }`):
`setRtspTlsEnabled` bounces the output only while it is active, the HTTPS
toggle no longer bounces RTSP, and the connect-info scheme reads the same
verdict (`rtsps` only when TLS is active AND the TLS factory is present).

### RTSP Resolution
**`streaming/rtsp/RtspResolution.kt`** — the RTSP output's resolution choices
as the one pure wire-name → (width, height, aspect) mapper: 480p (4:3),
720p (the default), 720p43, 1080p, 1080p43, 1440p and 2160p, with the tolerant
`fromWireName` fallback-to-default decode. Persisted as `rtsp_resolution`
and applied by the Settings Applier onto the encoded-stream hub's retained
dimensions and main video bitrate. The RTSP config supplies the hub target
and the adaptive ceiling even when only HTTP viewers are connected. Tiers
through 1080p use 2 Mbps, 1440p uses 4 Mbps and 2160p uses 8 Mbps. Switching
back resets the ceiling. The separate sub-stream and WebRTC retain their
own bitrate policies. A width/height change is NEEDS_RESTART because MediaCodec
dimensions are set at `configure`. The entries deliberately do not use the
camera `Resolution` enum — the RTSP output encodes a fixed-size stream of
its own choosing, independent of the preview's capture resolution. The
*whole tier* (width, height, aspect) does cross into the camera, though: a
dedicated Settings Applier collector lands it on CameraService's
`setStreamTarget` seam, and the streaming analysis window follows it
(`analysisSizeFor`) — the historical 960×720 (4:3) / 1280×720 (16:9)
windows are floors, a 1080p tier raises the window to 1440×1080 /
1920×1080 (issue #23: MJPEG and WHEP were pinned at the 720p window while
the encode tier said 1080p), and the capture size caps it. Because the
preview rungs consume the same analysis frames, a 1080p encode setting
raises MJPEG/WHEP with the hub instead of leaving them behind. Incoming
frames are aspect-filled onto the configured size
(`YuvConverter.scaleNv21`), so the stream is exactly that size whatever
the camera analysis produces. The CameraX selector prioritizes 16:9 for
wide targets before applying the size fallback. The status snapshot exposes
the bound analysis size before scaling (`analysisSize`) and the upper end
of the session target range (`sessionMaxFps`) when known. These can differ
from the encoded dimensions and measured `encodedStream.fps`.
Two accepted crops: a sensor without a 4:3
analysis mode falls back (CameraX closest-lower-then-higher) to a 16:9
frame that aspect-fills with a centered horizontal crop, and a small
capture (SD_480P's 720×480) passes through unchanged and aspect-fills the
same way — no distortion either way.

A live resize closes the listener and its sessions, resizes the shared
encoder through the output callback, then reopens the listener. The same
callback sets the hub target while RTSP is off. Every MediaCodec creation
starts with a fresh AVC or HEVC assembler. DESCRIBE takes a video parameter
snapshot under the hub lifecycle lock, independently for main and sub.
The client thread retries missing parameters for up to 40 intervals of
25 ms and returns 503 with Retry-After if the format is still missing.

### Video bitrate settings
**`settings/SettingsApplier.kt`** reads `videoBitrateKbps` and resolution
together. Zero selects the tier default. A manual value sets the shared
encoder target and adaptive ceiling. Only a size change restarts RTSP.
`recordingBitrateKbps` is independent. The next CameraX recorder samples
that target at construction, with zero leaving bitrate selection to CameraX.
Pre-roll uses the shared encoder. Sub remains a fixed 500 kbps stream.

### RTSP Video Codec
**`streaming/rtsp/RtspVideoCodec.kt`** — the wire name → codec mapper
(`h264` default, `h265`) behind the encoded-stream hub's encoder selection,
the server's packetizer choice, and the SDP's media line. The H.265 side is
the HEVC stack: `streaming/rtsp/H265NalParser.kt` (the 2-byte-header NAL
decode; IDR is types 19/20, CRA deliberately not a keyframe verdict),
`streaming/rtsp/H265StreamAssembler.kt` (VPS/SPS/PPS from either CSD shape,
the keyframe prepend decision),
`streaming/rtsp/H265Encoder.kt` (the H264Encoder sibling over the shared
`MediaCodecVideoEncoder` — intra-refresh suppressed for the same
no-IDR-to-join reason), and
the RFC 7798 packetizer under Video Packetizers. Persisted as
`rtsp_video_codec`; the swap is NEEDS_RESTART. Under H.265 the fan-out is
codec-aware: RTSP always receives, the HLS TS muxer flips its PMT stream
type and the WS sidecar sends the `LCHC` hvcC config (see Encoded Stream
Hub), while the RTMP and SRT pushes are gated off at the hub's fan-out.

### Push Url Authority
**`streaming/PushUrlAuthority.kt`** — the one pure `[user:pass@]host[:port]`
authority decode behind the three push URL parsers (`RtmpUrl`, `SrtUrl`,
`WhipUrl`): each transport delegates its `scheme://authority/...` head here
and keeps only scheme matching, path/query/streamid semantics, and result
construction. Strict where silence would lie: a null return means "no
usable authority" — a blank authority, a blank host after userinfo, or a
host-port starting with `:` (`rtmp://:1935/...`, `srt://user@:9000`) is
refused for every transport. Userinfo splits on the last `@` and its
credentials on the first `:` (a password may contain colons; empty
user/pass parts fold to null), and host/port split on the last `:` only
when the tail parses as a port in 1..65535 — otherwise the default port
applies and bracketed IPv6 literals keep their colons. Pure Kotlin, no
Android; JVM-pinned by `PushUrlAuthorityTest`.

### Push Live Output
**`streaming/PushLiveOutput.kt`** — the one `LiveOutput` adapter for all
three push transports, over the `PushOutput` core each transport exposes
as `core`. It owns the push family's enabled gate (`start()` logs and
refuses when disabled, maps `PushOutput`'s Started result to the set's
Boolean, and reproduces the manager's historical log lines), the dark-stop
no-op, and the phase-based connected count. It replaces the manager's
private `PushLiveAdapter`; the manager's frozen public push verbs guard
`PUSH` and route through `OutputSet`'s by-id verbs (`start`/`stop`/
`connectedCount`), so one start path exists. Pinned by
`PushLiveOutputTest` over a real `RtmpOutput` with a fake handle.

### Push Transport Outputs
**`streaming/PushOutput.kt`** — the deep module the three push transports
are configurations of (the `RtspOutput` pattern collapsed across the
twins). `PushOutput<C, P, H, S>` owns everything "a push output" means:
the retained connect config (`RtmpPushConfig`/`SrtPushConfig`/
`WhipPushConfig` — small value classes over `PushConnectConfig`; settings
land even while stopped, so the next start picks them all up), the enabled
gate, the start-time validation ladder (enabled → URL parse → optional
H.264 codec gate), the publisher lifecycle with restart-on-config-change
through one `update(trigger, transform)` entry, and the status/active/
enabled flow mirrors it owns. The
per-transport configuration points: `parse` (the pure `RtmpUrl`/`SrtUrl`/
`WhipUrl` decode — all three delegate the `[user:pass@]host[:port]`
authority head to the shared pure `PushUrlAuthority` parser (see Push Url
Authority); each keeps only its scheme matching, path/query/streamid
semantics, and result type),
`videoCodec` (the H.264 gate — RTMP and SRT gate, WHIP
passes null), `publisherFactory` + `startPublisher`/`stopPublisher` (the
per-transport handle seams, untouched), `describeTarget` (the log
redaction seam — SRT's `SrtUrl.redacted`), `idleStatus`/`errorStatus` (the
transport status constructors), and `beforeStart` (WHIP's frame-rate
handoff). The manager-driven `start`/`stop` run an injected `settle`
epilogue (the encoded-hub refresh + streaming-state mirror; WHIP settles
the streaming state only) — internal restarts and disable-stops settle
quietly, exactly the pre-collapse ordering. A live H.265 codec flip also
settles the push: the manager notifies `onCodecChanged` after the hub lands
the flip, and a live H.264-pinned output stops with its readable Error
published *before* the settle (WHIP's null codec seam no-ops). The WHIP
mic-arbitration restart rides `PushRestartTrigger.WHILE_ACTIVE`: the verdict is a
publisher-construction input, so `onMicVerdictChanged` restarts a live
output without a config field moving. The `RtmpStatus`/`SrtStatus`/
`WhipStatus` wire contracts are unchanged; they extend the shared
`PushStatus` base. `PushOutput` owns `statusState`/`activeState`/
`enabledState`, written at the transition where the underlying bits move
(the enabled mirror lands after the disable-stop, as the manager's adapter
used to write it); the constructor callbacks remain transition hooks, and
the manager's named push flows delegate to these instances. Each thin
transport exposes its deep module as `core` for the one `PushLiveOutput`
adapter. `StreamingManager`'s push setters keep their names and
semantics; the JVM suites are `PushOutputTest` (the shared lifecycle run
against all three configurations) plus the per-transport suites
(transport-distinct wiring only) and `PushLiveOutputTest` (the adapter
over a real `RtmpOutput`).

### RTMP Push Output
**`streaming/rtmp/`** — the RTMP configuration of the shared
`PushOutput` module (see Push Transport Outputs): `RtmpOutput` supplies the
retained URL (settings land even while the output is stopped, so the next
start picks them up), the enabled gate, the start-time validation ladder
(a usable URL parsed by the pure `RtmpUrl`, plus the H.264 codec — H.265
has no standard RTMP mapping, so a push under it is refused with a
readable error), and the publisher lifecycle with restart-on-URL-change;
`RtmpPublisher` speaks the wire protocol (handshake, AMF0 connect with
tcUrl/userinfo credentials, FLV-tagged audio/video chunks, the
FCUnpublish + deleteStream clean close) with a capped-backoff
auto-reconnect while enabled. The URL is a write-only credential over the
Web API (the stream key is its last path segment), and a portless
authority defaults to 1935 for `rtmp` and 443 for `rtmps`. StreamingManager
keeps the public surface and the hub fan-out.

### SRT Push Output
**`streaming/srt/`** — the SRT configuration of the shared `PushOutput`
module, the RTMP twin over MPEG-TS/UDP: `SrtOutput` supplies the retained
`srt://` URL (parsed by the pure `SrtUrl`, port defaulting to 9710), the
same H.264 codec gate (the shared TS muxing is H.264-pinned even though
MPEG-TS itself carries HEVC), and the publisher lifecycle with
restart-on-URL-change; `SrtPublisher` handshakes and streams with a
capped-backoff auto-reconnect. The wire layouts in `SrtPacket` follow
libsrt's own headers (`packet.h`/`handshake.h` — the stack every
ffmpeg/GStreamer listener runs), validated on-device against libsrt 1.5.3
listeners: 48-byte handshake body, request types `URQ_INDUCTION = 1` /
`URQ_CONCLUSION = -1`, `HS_EXT_HSREQ` as `BIT(0)` of the type word's low
half, solo (`11`) packet-boundary bits on single-datagram messages, the
header destination-id word 0 on handshake requests and the peer's socket
id once established, the URL's stream id carried in its extension block (libsrt's
per-word byte-swap), and API-mode negotiation: the publisher declares
message API first (the ffmpeg/GStreamer ingest default) and flips to
stream API only when a listener answers `SRT_REJ_MESSAGEAPI` — libsrt
hard-rejects mode mismatches in either direction, and both modes exist
in the wild. (An earlier draft-derived layout —
type 2, flag `0x8000`, 52-byte body — was self-consistent between builder
and parser, passed its JVM pins, and was silently dropped by every real
listener; the golden tests now pin the libsrt literals.) The URL is a write-only credential over the
Web API — userinfo and streamid never echo; `SrtUrl.redacted` is the only
rendering that reaches a log, handed to the deep module as its
`describeTarget` redaction seam. `SrtOutput.stats()` is the wire-stats
read seam (RTT, loss counts) for the status surfaces.

### WHIP Push Output
**`streaming/whip/`** — the WHIP configuration of the shared `PushOutput`
module (see Push Transport Outputs), the WebRTC push (RFC 9725):
`WhipOutput` supplies the retained endpoint/token/STUN settings, the
enabled gate, and the start-time validation ladder (enabled + a usable URL
parsed by the pure `WhipUrl` — no codec gate, because libwebrtc encodes
its own H.264 from the NV21 analysis tap, independent of the RTSP codec),
plus the mic-arbitration verdict: evaluated at publisher-construction
time, with `onMicVerdictChanged` routing the verdict flip through the deep
module's WHILE_ACTIVE restart (a live push rebuilds with the fresh
verdict; a stopped one only remembers it). The publisher is one WHIP
session: ICE one-shot with a ~3 s gather cap (blank STUN = host candidates
only, LAN reach), SDP offer/answer against the endpoint with the optional
bearer token, a DELETE teardown of the session resource, and the status
mirrored onto the snapshot exactly like RTMP's. The endpoint carries no
embedded secret so it round-trips; the token is write-only like every
other credential.

### WHEP Viewer Endpoint
**`streaming/whep/`** — the WHIP push's egress twin: browsers POST an SDP
offer to `POST /whep` on the main HTTP server and watch the live camera
sub-second over WebRTC. `WhepServer` owns the sessions: one shared
libwebrtc environment (factory + `VideoSource` tapping the same NV21
analysis frames WHIP consumes, plus one shared 16 kHz mono
`JavaAudioDeviceModule` when WHIP's mic-arbitration verdict allows audio)
under per-viewer `PeerConnection`s, each with its own libwebrtc encoder —
the wire codec is whatever libwebrtc negotiates per viewer (VP8 or H.264,
device-dependent; H.265 is not offered), independent of the RTSP codec.
Each peer starts with a 2 Mbps bitrate hint and adapts without a forced
minimum or maximum. The
handshake is one-shot ICE like WHIP (answer after the ~3 s capped gather,
candidates inline, no trickle), answered `201` with `Location:
/whep/{id}`; `DELETE /whep/{id}` (or endpoint stop) disposes the session,
and the pure `WhepSessionRegistry` GCs the rest — never-connected offers
past the 10 s window and sessions DISCONNECTED past a 30 s grace — so a
dead tab can never hold an encoder slot; `WHEP_MAX_VIEWERS` (the RTSP
max-4 convention) caps concurrency at 503. The pure `WhepSdp` gate is the
only code that touches a viewer's offer before libwebrtc (bounded bytes,
line count, printable ASCII, `v=0` first, an `m=` video section required),
so hostile bodies answer a readable 400 without reaching the native parser.
The routes are transport branches served by `StreamingServer` outside the
JSON router (SDP is not the JSON-handler contract, like ONVIF), gated by
the Web Auth Filter as media egress: session cookie, or the API token's
GET verdict for POST/DELETE (curl viewers need no session cookie), and the
Role Gate allows a viewer session's WHEP verbs as reads. The status
snapshot's `whepClients` mirrors the live count; the dashboard's player
ladder rides WHEP as the top rung (`web/src/lib/whepClient.ts`).
The lane's measured stats (issue #25) also live here: each 2 s reap tick
asks every live session's `getStats` (this lane never crosses the
encoded-stream hub — libwebrtc encodes each viewer's stream itself), the
pure modules below turn the reports into a rate, and
`whepStreamStatus()` publishes the snapshot `/api/status`'s `whepStream`
block carries. A session joins the lane's stats when it is created and
leaves them at teardown, BEFORE its peer connection is disposed, so a
report still in flight finds an unknown id and is dropped. The endpoint
is the only place the lane's threading is decided — the bundled
stream-webrtc-android gives no handle to libwebrtc's signaling thread, so
the poll is issued from the loop thread under a per-session lock that
teardown shares (never on a disposed connection), at the cadence
[Whep Stats Poll Guard](#whep-stats-poll-guard) grants.

### WHEP Stream Stats
**`streaming/whep/WhepStreamStats.kt`** — the WHEP lane's measured-stream
stats (issue #25), the pure rate accounting behind `whepStreamStatus()`.
The input is libwebrtc's CUMULATIVE counters per viewer session
(`onStats(sessionId, atMs, bytesSent, framesEncoded, codec?, width?,
height?, packetsSent?, packetsLost?, roundTripTimeMs?)`), so the rate is a
delta against that session's previous totals:
the first observation only stores a baseline, and a delta that did not
advance (a stalled send) or went backwards (libwebrtc replaced the
outbound stream) is accounted as silence and re-baselines — never a
negative sample, never an inflated next interval.
**Why the delta is spread over cells:** the endpoint polls every 2 s into
a 5 s window, so each poll's delta is spread over the
`StreamDefaults.STATS_SUB_SAMPLE_MS` (250 ms) cells its interval crossed,
on one time lattice (cell `k` spans `[k·250, (k+1)·250)`, stamped at its
centre), each cell carrying the poll's average rate; the window holds
exactly 20 cells (`STATS_WINDOW_MS / STATS_SUB_SAMPLE_MS` — the pair is
refused otherwise), and each cell is one sub-sample in the session's own
[SlidingRateWindow](#stream-stats) (frames may be fractional). **The
not-yet-polled tail is held at the last poll's rate:** cells only land
when a poll does, so between polls up to one interval of elapsed cells
are unobserved — without the hold the reading would still swing 100%→60%
with the 2 s cadence; with it a steady stream reads its true rate at
every instant, whatever the poll phase. A stalled send records silence at
its next poll and polls that stop arriving release the hold after one
interval: the reading decays to 0, never freezes. **Sessions are summed**
(`onSessionAdmitted` / `onSessionRemoved`), and the session moving the
most bytes describes the lane — the last-known codec and frame size, null
until a report carried them (libwebrtc omits them until a frame was
encoded). `snapshot()` is null until a session has reported, which is
exactly when the wire block appears.
**The path's verdict (issue #41):** a report also carries what the
viewer's own receiver reported back. The round trip is a last-known fact
like the codec — a report without one, or with an unusable one, leaves the
previous value standing. The packet counters are differenced like the
bytes: each accounted interval adds one loss sample (what it sent, and
what the viewer reported lost on top) to a window of
`StreamDefaults.WHEP_LOSS_WINDOW_MS` (10 s — five polls), and the loss is the
window's lost total over its sent total. No sample is recorded when either
counter is unknown at either end of the interval (the first receiver report
lands after the stream began: what was lost before it was never sampled and
is not charged to the first interval), when a counter went backwards (the
send was replaced), or when the interval sent nothing. `snapshot()` reports
the describing session's `roundTripTimeMs`, `packetLossPercent` and the
`qualityLevel` that [WHEP Quality Policy](#whep-quality-policy) grades them
to — each null until a report established it. Pure, injected clock,
thread-safe; JVM-tested (`WhepStreamStatsTest`).

### WHEP Stats Report Parser
**`streaming/whep/WhepStatsReportParser.kt`** — the pure reading of a
libwebrtc stats report: which row describes a viewer's video, and what it
says. `videoOutbound(rows)` picks the `kind == "video"` `outbound-rtp` row
(the largest by `bytesSent` if a build ever reports several; a build
without `kind` is recognized by the codec's mime type), reads
`bytesSent`/`framesEncoded` (a row without both is no observation) and
`packetsSent`, the nullable `frameWidth`/`frameHeight` (absent or 0 =
unknown), and resolves `codecId` to the codec's `mimeType`, lowered to the
wire name (`video/VP8` → `vp8`, the encoded lane's `h264`/`h265`
vocabulary). **What the receiver reported (issue #41):** the
`remote-inbound-rtp` row describing that send — found by `localId`, else by
ssrc, since a build may carry only one — supplies `roundTripTime` (seconds
on the wire, answered as `roundTripTimeMs`; the send row's own member is
the fallback where no receiver report is in the report) and the cumulative
`packetsLost`; each null until a report carried it. The members arrive
boxed as Integer/Long/Double exactly as the JNI glue builds them, so every
numeric member is read as any `Number` — usable only as a finite,
non-negative one, and the round trip only where its milliseconds are finite
too. JVM-tested (`WhepStatsReportParserTest`, and under seeded hostile
reports by `WhepStatsReportParserFuzzTest`) without libwebrtc; the endpoint
logs each
session's first report as a type census with the send rows' and the
receiver reports' member names, and every report as the delta it accounted
with its path facts, so a parser mismatch is visible in logcat.

### WHEP Quality Policy
**`streaming/whep/WhepQualityPolicy.kt`** — the WHEP lane's network
verdict, pure and JVM-tested (`WhepQualityPolicyTest`).
`levelFor(roundTripTimeMs, packetLossPercent)` grades each known fact on
its own ladder — round trip 100/200/350/600 ms, loss 1/3/5/10 %, each rung
inclusive at its top — and answers the worse of the two rungs, in the
`NetworkQualityLevel` vocabulary every other lane's level uses. A fact that
was not reported, or is unusable (not finite, negative), is skipped rather
than assumed good; with neither there is no verdict (null), which the wire
omits. Sibling of `NetworkAdaptationPolicy`, which grades throughput for
the MJPEG and encoded lanes: the WebRTC preview has no throughput sample of
its own (libwebrtc paces its own sends), so its ladder runs on the two
facts only the viewer's receiver can tell the sender. `WhepStreamStats`
calls it per snapshot; `/api/status`'s `whepStream.qualityLevel` carries
the name.

### WHEP Stats Poll Guard
**`streaming/whep/WhepStatsPollGuard.kt`** — one viewer session's
stats-poll protocol, pure and JVM-tested (`WhepStatsPollGuardTest`). The
reap tick calls `arm(nowMs)` and acts on the verdict: `ISSUE` and
`REISSUE` each grant exactly one `getStats` request, `WAIT` leaves the
session alone this tick; the report callback answers with
`onDelivered(nowMs)`, a request libwebrtc refused with `onFailed()`.
Three rules, each answering a way the naive "poll every tick" breaks:
one request owed at a time; a 250 ms quiet gap (`QUIET_MS`) after every
report callback before the next request — libwebrtc settles a request's
own bookkeeping in its signaling thread around the moment it hands the
report over, and the app holds no lock over that; and a request whose
report never arrives is declared lost after
`STALE_MS` (6 s, three polls) and asked again, so a dropped report cannot
silence a session forever.

### AAC Format
**`streaming/rtsp/AacFormat.kt`** — one home for the AAC stream's format
literals and pure capture math: samples-per-AU (1024), PCM bytes per
sample, the mic probe ladder with default from `StreamDefaults`,
`resolveBuffers` (frame-aligned read chunk and record buffer sizing, the
former `AudioStreamingManager` inline math), the AudioSpecificConfig bytes,
and the SDP fallback hex derived per call from the actual rate/channel count
(`fallbackAscHex` — never a single historical literal, which advertised stereo
for the mono default). Encoder, RTP clock,
SDP, and mic capture reference the same symbols. The audio RTP clock is
wall-clock anchored at the configured sample rate (`RtpTimestampClock`) —
the old per-AU fixed-increment contract against RtspServer was retired with
the freeze-then-catch-up fix (at a steady 48 kHz the two agree: one AU per
~21.3 ms ≈ 1024 ticks).

### Audio Subscriber Pipe
**`streaming/AudioSubscriberPipe.kt`** — the RTSP audio track's backpressure
contract as a pure module: `enqueue` (drop-oldest at the bounded capacity,
default 6), a blocking `InputStream` read that hands chunks across, EOF after
`shutdown`, and idempotent `close` (which runs the owner's deregister hook).
AudioStreamingManager keeps AudioRecord construction, effect attach, and the
reader thread; the drop-oldest / block-until-chunk / EOF semantics are
JVM-tested instead of being device-only behavior.

### Camera Binding Seam
**`camera/CameraService.kt` `bindRecording()` / `unbindRecording()`** — the
recording entry point on the camera module. Both producers run one
`SessionBindPlan` through the Session Bind Executor (below), so they fall
back identically on constraint-limited devices; callers never pull
use-case getters or call the provider directly.
`BindChoreography.recordingBindAttempts`
orders `ImageAnalysis` ahead of `ImageCapture` so fallback on stream-limited
devices keeps Web/RTSP streaming and motion detection alive during recording
(issue #34). Callers bracket a recording
with `acquireKeepAlive()` / `beginExclusiveSession()` and restore with
`unbindRecording()`. The ladder unbinds the standard session before each
attempt, so a refused `bindRecording()` leaves that session down too — the
caller owes the `unbindRecording()` rebind after a failed bind as much as
after a finished recording (Recording Service keeps it on its ledger), and
the rebind is skipped while an exclusive session is active, so the session
ends before the binding is restored. `startPreview` consults the arbiter
(RebindCheck) like every other entry: under an exclusive session it records
the demand and the view and binds nothing — re-entering the camera screen
mid-recording no longer unbinds the recording's `VideoCapture`; the
viewfinder stays dark until the recording's owed `unbindRecording()` rebind
attaches it (deliberate change, pinned by `CameraServiceLifecycleTest`; the
old path's on-device symptom was never verified).

A standard preview bound to a started activity uses CameraService's
`PreviewLifecycle`. It mirrors the activity until the first stream takes
over, then follows the keep-alive owner. The handoff mirrors the new
owner's current state so replayed lifecycle events never stop CameraX
between two started owners. Detaching the session removes the observer
and destroys the relay. Recording and headless binds use their owners directly.
When the activity stops after handoff, CameraService detaches the preview
surface. On resume the arbiter still checks exclusive use and pending
resolution first. The same activity can reconnect its surface to the same
open streaming session. A change of owner invalidates a retained view.
If Compose disposes the view, `stopPreview` drops the reference and demand
but leaves the surface-less Preview bound to the open streaming session.
Removing that use case can reduce the negotiated analysis size. A new
owner may supply a replacement view, attached only in the foreground.
Reinitializing the camera screen during this gap preserves the active
lens. Exclusive use, last keep-alive release or session teardown ends reuse.

### Session Bind Executor
**`camera/SessionBindExecutor.kt` + `BindChoreography.sessionBindPlan`** —
the one interpretation of a session bind plan: the rung order and the
standard-vs-recording differences are pure data (`BindStep` list), the
executor runs them synchronously in plan order over `CameraBinding` (the
only CameraX surface: unbind / bind with optional session-fps range /
camera presence; production `CameraXBinding`, tests a recording fake) and
`BindEffects` (the service's own mutations: build, detach, bound
write-back, observe, capability reads, schedule, publish). Invariants:
`DetachOutgoingSession` is `sessionDetaching()` then `unbindAll()`; the
bind rung walks combinations × passes (session-fps first, legacy second),
unbinding before every attempt; `IllegalArgumentException("No available
camera…")` aborts the ladder at once; a failed bind ends in
`sessionUnbound()` and false with no later rung; only `PublishOutcome`
writes camera state, through the effects' publish. A capability read that
owes a corrective rebind aborts the remaining rungs with the session still
bound — the corrective bind supersedes schedule/publish and publishes its
own outcome. This is an executor, not a lease: who may bind when stays
caller-owned (the recording bracket), and the deferred structural lease
stays deferred. The five differences (D1–D5) are `BindSession` data plus
the standard-only rungs:

| Difference | STANDARD | RECORDING |
|---|---|---|
| D1 session-fps passes | SessionConfig pass, then legacy | legacy only |
| D2 field write-back | bound combo + bound fps range written back | fields untouched (`unbindRecording()` restores) |
| D3 capability reads | `ReadBoundCapabilities` rung (ranges, capture support, RAW fold, corrective abort) | none |
| D4 lens retry | failed ladder re-enumerates once when cameras exist | none |
| D5 publication | Ready on success, Error on failure | nothing either way (a stale Ready may stand) |

Add-a-rung day one: add a `BindStep`, list it in `sessionBindPlan`, pin the
order in `BindChoreographyTest` and `SessionBindExecutorTest`, implement
one arm and its effect. Verdicts funnel through the same shape:
`CameraService.runVerdict` (caller-thread consult-and-execute) and
`runVerdictMainRechecked` (consult off-main, hop to Main, re-check
exclusive, execute) are the only `CameraSessionArbiter.decide` call sites'
executors; camera-state writes have one syntactic owner,
`publishCameraState(state, claim)` (`StateClaim` = provider / bind claim /
observed / recovery / lifecycle).

### Camera Control Plan
**`camera/model/CameraControlPlan.kt`** — the CaptureRequest *decisions*
(fps range, exposure, scene mode, white balance, focus, color temperature) as
pure data built from `CameraSettings` plus the device's live ranges, in two
stages: what the settings ask for, then what the bound camera advertises
(Capture Support) — an unadvertised value is neutralised to the camera2
default every device honours and named in `plan.unsupported`, so one
unsupported control never costs its neighbours. The `support` parameter
defaults to unknown/unrestricted: a caller that does not know the capability
lists gets the plan exactly as requested. `CameraService` only translates
the plan into `CaptureRequestOptions` — the ISO/fps/night-vision math and
the capability fold are unit-tested on the JVM instead of hiding in the
service. The plan also owns the exposure-index decision
(`exposureIndex`: clamp to the live range, skip when unchanged) and the
metering ladder (`meteringOnApply` / `meteringOnTap` returning a
`MeteringDecision` — auto-cancel, plain, or none — with the 5-second
auto-cancel constant named here); the service deduplicates all
`FocusMeteringAction` construction behind that one translation.
`colorTemperatureKelvin` carries the clamped MANUAL-WB decision
(`COLOR_TEMPERATURE_MIN..MAX`, null unless white balance is MANUAL); manual
mode is conveyed by AWB OFF and the Kelvin value is logged at apply time —
per-sensor gains/matrix mapping stays device-default until a calibrated
Kelvin→gains table exists. `controlMode` is the scene switch, always
derived from `sceneMode`: aside from FACE_PRIORITY — the documented
exception that works under AUTO — a scene mode only takes effect while
`CONTROL_MODE` is USE_SCENE_MODE, so DISABLED and FACE_PRIORITY stay at
AUTO, every other scene arms USE_SCENE_MODE, and the fold retires the
switch together with a retired scene. Two invariants hold on every folded plan, pin as
data in the fold: **the sensor pair rides only an AE OFF plan** — the HAL
ignores `SENSOR_*` under automatic exposure, so when AE OFF is not
advertised the ISO/shutter are retired with the AE mode, or the bundle would
claim a manual exposure the device never runs and the read-back would chase
it; and **manual white balance rides only a camera that can apply it** — it
is AWB OFF driven by the color-correction gains, which need
`MANUAL_POST_PROCESSING`, so without that capability the whole request falls
back to AWB AUTO (Kelvin null), never bare AWB OFF at the default gains.
`aeMode` is the plan's Camera2 AE mode — ON, ON_AUTO_FLASH (night vision
AUTO) or OFF (manual exposure) — and `sessionAeMode` is the part of it the
session-wide bundle may carry: everything but plain ON, which is null (the
rule and its reason are under Capture Options Submit).

### Camera Apply Plan Policy
**`camera/model/CameraApplyPlanPolicy.kt`** — the pure three-axis rebind
matrix behind `CameraService.applySettings`' tail (the torch half of the same
apply rides Torch Convergence Policy): rotation (the output-rotation pair
moved), frame rate (the fps axis moved AND the resolved range moved — with no
bound range on record only a raw `frameRate` move counts, the legacy fallback
a night-vision-only flip rides; with one, the range `CameraControlPlan.from`
resolves for the effective settings decides, so a settings move the fold
already landed on the bound range skips the rebind), and resolution (the
effective size differs from the service's `currentResolution` field). The
verdict is an ordered step list — rotation, fps, resolution — executed
sequentially with a FRESH `CameraSessionArbiter` consult per step (demand
freshness survives each step's Main hop; no up-front verdict), so a combined
apply still pays up to three rebinds in the historical order. The resolution
step's quirks are plan flags, not executor improvisation:
`updateCurrentResolution` assigns the field BEFORE its consult (a denied
consult still leaves the field on the new size and parks the change), and
`resolutionRebindAppliesControlsAndReturns` applies controls and returns from
the apply on a binding verdict instead of falling through to the trailing
apply. `applyPendingResolution`'s flush is the same policy's one-step
`pendingResolutionPlan`, executed by the same per-step consult core — the
only difference is the binding performance, which stays caller-threaded (the
apply loop hops to Main behind the exclusive-session recheck; the flush runs
on its resume thread straight through `executeBinding`, consult-then-clear
included). Pinned by `CameraApplyPlanPolicyTest` on the plain JVM (sizes
ride the plan as `ResSize` width/height, converted at the service boundary,
so no stubbed `android.util.Size` equality is ever read) and
by `CameraServiceLifecycleTest` end to end.

### Focus Apply Policy
**`camera/model/FocusApplyPolicy.kt`** — the pure verdict on whether a
settings apply must re-fire the center AF/AE metering: only a first apply, a
focus-mode change, or a focus-distance change counts. `CameraService` keeps
the last focus-applied settings, consults the policy (forcing on a fresh
bind), and skips the metering otherwise — so the settings-apply path that
runs on every slider tick (twice, editor + Applier) can no longer cancel a
deliberate tap-to-focus.

### Controls Apply Policy
**`camera/model/ControlsApplyPolicy.kt` + `CameraService.liveCamera`** —
the post-bind controls choreography and the mid-recording apply target
(issue #18 item 1's two mechanisms). The policy is the pure retry ladder: a
deferred controls apply is scheduled at 400 ms (the empirically-settled
first rung — CameraX drops control calls issued synchronously inside the
bind window) and again at 1500 ms, bounded by the settle budget; applies
are idempotent, so rungs are cheap. A third, event-driven rung re-asserts on
the observed OPEN's rising edge on the LIVE camera
(`BindChoreography.openStatePlan`'s `reassertControls`, computed from the
`cameraIsLive` fact the observer passes in like every other identity guard,
executed inline in `observeCameraOpenState`): both timed
rungs count from the bind and fire before a camera that opens late can take
controls, and the observed open is the first receipt that it can. An edge,
not an emission — LiveData re-delivers OPEN on every attach — because a
re-assert carries a force-focus apply that would cancel a deliberate
tap-to-focus. `bindRecording` rebinds with
`writeBack=false` (`BindStep.BindSession` data on the shared
`SessionBindPlan`) — the fresh session starts at platform defaults — so the
same protocol runs for the recording session, and the bound Camera is
tracked in `liveCamera` (the camera of the LIVE session): every remote,
gesture, and settings-apply seam (controls, torch, zoom, focus, the
observer identity guards) targets `liveCamera` first, so mid-recording
dashboard changes land on the live session instead of silently targeting
the closed one. `clearBoundUseCases` clears the seam and cancels pending
applies.

### Capture Options Submit
**`camera/CameraService.kt` `CaptureOptionsSubmitter` + the tail of
`applyCameraControls`** — the device write of the CaptureRequest bundle:
ONE `CaptureRequestOptions` carrying every non-null plan field, submitted
exactly once per controls apply through a `fun interface` seam. Production
rides `Camera2CameraControl.setCaptureRequestOptions`; a recording submitter
is injected through the internal constructor so the bundle a settings apply
submits is JVM-assertable (`CameraServiceCaptureBundleTest`). The scene
mode rides with its `CONTROL_MODE` switch in that same bundle: aside from
FACE_PRIORITY, a scene mode only takes effect while the control mode itself
is USE_SCENE_MODE, so a `CONTROL_SCENE_MODE` submitted with the control
mode left at AUTO is ignored by every device — the night-vision branch did
exactly that and the read-back chased the `scene=DISABLED` mismatch it
produced (issue #25).

**Replace semantics — the lesson of issue #25.** `setCaptureRequestOptions`
first clears every option already set, then applies what it is given (the
merging variant is `addCaptureRequestOptions`). 0.2.3 submitted its controls
in five to eight per-group calls so one unsupported key would not drop every
other control (1794645) — and each call wiped the one before it, so only the
last group, white balance, reached the device. Manual ISO/exposure and night
vision silently stopped working from every writer (dashboard, automation,
the Run-now test) while exposure compensation, zoom and torch carried on:
those ride CameraX's native APIs, not the bundle. Replace semantics are also
what the fix relies on — a manual → auto apply simply omits the sensor keys,
and AE and the scene mode return to defaults in the same write.

**The AE key rides only off plain ON.** The bundle is session-wide, and on
the CameraX 1.6 pipe it is merged onto EVERY capture after the capture's own
parameters — the last write wins. So the explicit `CONTROL_AE_MODE = ON`
every default plan sent overrode the AE mode each still capture brings for
its flash mode (ON_ALWAYS_FLASH / ON_AUTO_FLASH): the flash chip changed
nothing a photo could see, while the read-back still said ok (the repeating
request really was ON). The bundle now carries the AE mode only when the
plan is off plain ON (`CameraControlPlan.sessionAeMode`: manual exposure's
OFF, night AUTO's ON_AUTO_FLASH) and says nothing otherwise — unsaid, the
session keeps CameraX's own ON default and a still capture keeps its flash
AE mode; replace semantics drop a previous OFF in the very submit that
returns to automatic. Known limit: those two modes still rule still
captures — no flash under manual exposure (there is no auto exposure for it
to ride), and night AUTO fires by its own AE verdict whatever the chip says.

**Validate, never split.** Isolation against unsupported keys belongs on the
VALUES — the Camera Control Plan retires what the camera does not advertise
(Capture Support) — never on the submit. A per-group `setCaptureRequestOptions`
here is the regression, whatever its rationale. The future the submit returns
is watched: a cancel (superseded by a newer submit, or the session closed
under it) logs at debug, anything else at warn with the cause. Device-side
log lines: `Capture options not supported by this camera: …` (one per apply
that retired something) and `Capture options submit failed`. What the
device then reports it is running is the Capture Read-back's.

### Capture Support
**`camera/model/CaptureSupport.kt`** — the values the bound camera
advertises for the capture-request keys the plan sets: nullable sets of
camera2 constants (`CONTROL_AVAILABLE_SCENE_MODES`,
`CONTROL_AE_AVAILABLE_MODES`, `CONTROL_AWB_AVAILABLE_MODES`,
`CONTROL_AF_AVAILABLE_MODES`, `LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION`,
`CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES`) plus the
`MANUAL_POST_PROCESSING` capability flag. **Null = unknown =
unrestricted**: the key keeps being sent exactly as before the type existed
— an unreadable capability must never read as "unsupported" and neutralise
a control that works. `CameraService.bindUseCases` reads the lists beside
the sensor ranges, from the logical camera's `CameraCharacteristics`
intersected (`intersect`) with the selected physical lens's when one drives
the use cases: a logical multi-camera can advertise what only one of its
physical lenses has (optical stabilization on the zoom lens, none on the
wide one), so only the intersection is what the selected lens can honour. A
missing list on either side leaves that set unrestricted; a failed query
keeps the previous value.

### Capture Read-back
**`camera/model/CaptureReadbackPolicy.kt` + `camera/model/CaptureReadbackTracker.kt`
+ `CameraService.onCaptureResult`** — the on-device oracle for the Capture
Options Submit: what the device *reports it is running*, against what the
last submit asked for. CameraX accepting a bundle is no proof — the HAL can
clamp, rewrite or drop a control without an error — so every submit arms the
read-back with the plan's submitted values (after the capability fold and
the clamps), and the line it concludes with is what the issue #25
verification greps logcat for.

**Where the frames come from.** CameraX 1.6.2 has no `Camera2CameraCaptureResult`
and `ImageInfo` exposes no capture-result values. The hook is the public
interop one: `Camera2Interop.Extender(analysisBuilder).setSessionCaptureCallback`,
registered where the analysis use case is built. Camera2Interop stores the
callback as a config option of the use case and re-reads it on every bind, so
it belongs to the built `ImageAnalysis` instance and outlives rebinds — the
recording bind re-binds that same instance and keeps the read-back. Each
frame it receives the framework's real `TotalCaptureResult`, on CameraX's
callback executor. The only alternative was restricted
`androidx.camera.core.impl` API, deliberately not used.

**Per frame, forever.** While nothing is armed the hook is two volatile
reads and a return — nothing allocated, the capture result not opened. A
hook that throws switches the read-back off for the process with one line
rather than risk CameraX's executor thread.

**The policy** is the verdict and the lines: the sensor pair (ISO, shutter)
is compared only when AE is expected OFF — under automatic exposure the
device varies both by design — and a missing value is `Unknown`, never a
match or a mismatch. The AE and scene modes compare exactly (there is no
"near" mode); ISO and shutter are accepted within
`SENSOR_TOLERANCE_PERCENT` (10) of the request, because HALs quantise both —
shutter to line times, gain to their own steps — and an exact comparison
would report every manual exposure on such a device as a mismatch. **The
tracker** is the
sampling state machine, clock-free (every call takes the time in ms): at
most one sample per `SAMPLE_INTERVAL_MS`, concluded exactly once — on the
first match, or when the window closes after `TIMEOUT_MS` with the last
state seen. A first-sample mismatch is not reported at once; the results
right behind a submit can still carry the previous request, so it keeps
sampling and only a device still disagreeing at the end is a mismatch. A
submit that lands while an apply is pending re-arms the tracker, and the
superseded apply owes no line. The tracker owns no thread: a stalled stream
is concluded, as unknown, by the next frame whenever it arrives. Submit and
arm are one step under CameraService's `captureSubmitLock` — applies arrive
from several threads the applier's mutex does not cover, and the armed
expectation must always belong to the last submitted bundle.

Lines, tag `CameraService`, exact prefix `Camera controls readback: ` — all
four: `ok (AE=OFF ISO=3200 exp=100000000ns scene=NIGHT)` at info;
`MISMATCH requested … | device …`, `UNKNOWN requested … | device …` and
`disabled — the capture-result hook failed` at warn.

### Quick Setting Catalog
**`camera/model/QuickSettingCatalog.kt`** — one pure descriptor per
camera-screen quick setting: pill label code, sheet title resource, icon selector, editor
shape (Toggle | Chips | Slider as functions of `CameraSettings` plus the
device's `QuickSettingRanges`), and the write transform — a typed
`QuickSettingEditorValue` in, updated `CameraSettings` out — so the catalog
owns both the reads and the writes of every setting it describes — for both
screens: the settings screens' source camera-settings half has no per-field writers,
it routes one `updateQuickSetting(type, value)` through the same
`editorValueFor` + `descriptor.write` table, and SettingsScreen derives its
dropdown options and labels from the descriptors (`dropdownOptionLabel` in
SettingsScreen is the one wire-value→localized-word map, with `chipLabel` as
its underscore→space fallback; the camera sheet chips and pill words resolve
through the same map). The horizontal bar and the sheet render from the
catalog — CameraScreen keeps no per-control branches — SettingsScreen reuses
the catalog's night-vision copy resources, slider ranges, and scene-mode options (the
persistence bounds stay the one home; a parity test pins UI range == clamp),
and `ZoomIndicator` calls the catalog's `zoomLabel` (Locale.US-pinned).
Writes funnel through the one `CameraSettingsEditor` path; no second write
table and no `Any`-cast dispatch survives.

### Camera Dashboard Policy
**`camera/model/CameraDashboardPolicy.kt`** — the pure dashboard
verdicts/formats the camera screen renders: the WiFi-banner message, server
status tint/text ladders, the stream-shutter button verdict
(`StreamShutterVisual.of` — container tier, tint, icon-gating
content-description, and click gate for the web/RTSP buttons, rendered by
one `StreamShutterButton`), thermal banner, network-quality badge, client
pluralization, byte formatting, the slider-endpoint trim, and the connection
panel (`qualityIndicatorVisible`, `qualitySummary`, `connectionStatRows`,
per-client header/rows — the panel renders policy-produced strings, so the
KB-vs-formatBytes split is gone). Since issue #25 the panel's kbps readouts
are measured facts picked here, never the ladders' drain-rate estimate:
`measuredBandwidthKbps` picks the Bandwidth row's value — the encoded lane's
window bitrate (fed in as the public `EncodedLaneStatus` pair, the screen's
version of /api/status's encodedStream block) while that lane runs, else the
MJPEG clients' measured window average when that is the lane serving the
viewers (the phone panel has no lane switcher, so one row follows the lane
actually carrying bytes — no cross-lane borrowing), else the honest 0 idle —
and `clientSummaryKbps` reads the collapsed "N clients · kbps" line off the
clients' measured window minimum — both fall to the honest 0 idle when no
measured source exists. CameraScreen only maps the policy's
answers onto composables — every ladder is JVM-tested, and no
`String.format` without an explicit locale survives.

### Stream Toggle
**`camera/model/StreamToggle.kt`** — the single gate → start → session-begin
→ rollback ladder for turning the web stream, RTSP, or the whole server
on/off. Returns a sealed `StreamStartOutcome` (Started | Disabled |
StartFailed | BeginFailedRolledBack) so both clients — CameraViewModel
(toasts) and the Web API Stream Handler (DTO mapping) — consume one set of
failure semantics; a session-begin failure after a successful start rolls
the stream back everywhere, not just on the web path. Its one `Transports`
adapter is `streaming/StreamingTransports.kt`, built once over
(StreamingManager, StreamingSession) with gate getters reading the manager's
live flows — no client re-types the adapter and no gate reads a derived
snapshot; the Stream Handler's start-all runs web+RTSP through the toggle's
`startBoth` so the rollback discipline is single-homed, and `startServer`
extends the same ladder to the whole-server toggle — CameraViewModel's server
entry is one outcome-mapped call (a null-kind outcome is the server), and the
old inline begin→rollback tail with its bespoke error string is gone. The
push ladder (`startPush(start, stop)`, issue #41) is the same start →
session-begin → rollback shape with the gate stripped off: a push output's
enabled flag is its gate and its caller has checked it, and no `StreamKind`
names a push, so both failure outcomes carry a null kind. The Web API
Stream Handler's RTMP/WHIP/SRT starts and the resume's push restore
(`BootResumePolicy.executePush`) both run it — a restored push attaches to
the session through the same begin that re-asserts the foreground type an
audio-carrying output needs, which the Output Set's `restore` alone would
skip. The record button's sibling verdict is Recording Toggle.

### Recording Toggle
**`camera/model/RecordingToggle.kt`** — the record button's verdict, the
Stream Toggle's twin: `decide(currentState, startConfig, onBeforeStart)`
returns Start(the caller's config, includeAudio resolved by the pre-start
hook) or Stop over the Recording Controller's state — the start payload is the
caller's full `RecordingConfig`, so the camera screen passes its default and
the capture screen its draft and both route through this one verdict (the
capture screen's inline copy of the stop-vs-start rule is gone); stop never
consults the hook. CameraViewModel and CaptureViewModel execute the decision
and keep the wiring; the same file
holds the two other camera-screen decisions as pure code — `stickyCameraState`
(the never-regress-to-Idle filter over the service's camera-state flow, which
also keeps a service Error from displacing the permission card) and
`CameraInitRetry` (the bounded init retry budget).

### Resolution Apply Policy
**`camera/model/ResolutionApplyPolicy.kt`** — the pure verdict on whether a
resolution change rebinds now or defers to the next active session
(`decide(demandActive, exclusiveActive, resolutionChanged)`), and the
freedom predicate beneath it: `isCameraFree(demandActive, exclusiveActive)`
is the one "camera is not busy" ladder, consulted by lens select, camera
switch, and auto-recovery alike. CameraService keeps only the pending field,
the rebind call, and the resume hook — no site re-derives the predicate.

### Camera Session Arbiter
**`camera/model/CameraSessionArbiter.kt`** — the pure precedence verdict over
the camera module's demand state: one immutable `CameraDemandState` snapshot
(preview requested, keep-alive/exclusive refcounts, activity foreground,
surface attached, pending resolution, trigger) in, one `CameraSessionAction`
(Rebind / Unbind / DetachSurface / ApplyPendingResolution / Noop) out. Every
CameraService lifecycle entry point mutates its fields as before, builds the
snapshot, consults the arbiter once, and executes against CameraX — the gates
that used to be re-derived per caller (and the exclusivity pre-check that ran
outside the Resolution Apply Policy) are gone; `isCameraFree` still comes
from ResolutionApplyPolicy. The resume path's known asymmetry (resume gates
on `previewRequested` alone, so a keep-alive-only session with a pending
resolution waits for the next flush) is preserved and pinned by test, not
silently "fixed".

### Photo Capture Session
**`camera/model/PhotoCaptureSessionPolicy.kt` + `CameraService.acquirePhotoCapture`
/ `releasePhotoCapture`** — the verdict on whether a photo's acquire or
release REBUILDS the camera session or rides the one standing. A rebuild is
`unbindAll` plus a fresh bind: it closes the camera under any capture still
in flight (CameraX fails it with "Camera is closed") and restarts the
preview, the torch and every control. The photo choreography is a keep-alive
span: the first photo to acquire with no other holder still rebuilds — that
bind takes the session onto the keep-alive lifecycle, so the capture
survives the activity stopping under it — and the release that drops the
last ref rebuilds back. Every other photo of the span (a motion auto-photo
under the user's shutter press, a Web snapshot beside a running stream) and
every release that leaves a holder behind rides the standing session:
CameraX queues overlapping `takePicture` calls on one photo use case itself,
its flash lock carrying each capture's own flash mode. The invariant: **a
photo rebuilds the session only while no photo, stream or recording holds
the camera** — every photo used to rebuild twice, so a second photo arriving
mid-capture tore the first one down. A photo still rebuilds when it cannot
ride: a recording's exclusive hold (the arbiter's Noop, as before), a
session without the photo use case, or a camera that is not pending,
opening or open. Two states ride a reused use case and are reset per
capture: the target rotation (`captureTargetRotation` is otherwise read only
at a bind, so the acquire writes it on the ridden use case) and the flash
mode (the use case keeps its last capture's mode, so `captureSnapshot`
states FLASH_MODE_OFF explicitly; the gallery path always did).

### Frame Error Policy
**`camera/model/FrameErrorPolicy.kt`** — the pure verdict on whether a
consecutive frame-error streak (threshold + reset window) triggers the
auto-recovery rebind; the service keeps only counting and the call.

### Preview Gestures
**`camera/model/PreviewGestures.kt`** — the pure preview-gesture math: pinch
scale → null-below-deadband (`SCALE_DEADBAND = 0.01f`) or clamped zoom, tap
recognition (identity zoom, minimal pan), and the zoom-indicator hide delay
(800 ms). `CameraPreview`'s transform handler only normalizes coordinates
and delegates; a recognized tap becomes a normalized (0..1)
`CameraService.tapToFocus` call through the ViewModel — the UI twin of the
LensWebHandler entry point.

### Lens Inventory
**`camera/LensInventory.kt`** — the pure lens-inventory knowledge: focal
bands to labels (`Ultrawide`/`Wide`/`2x`…), OEM-duplicate removal, back-first
ordering, the main-logical-back default index, the enumeration-failure
fallback pair, and the switch math (`nextIndex` cycle, `fallbackSelector`
front/back fallback). `CameraService` keeps the provider iteration and the
Camera2 reads and delegates every decision here. The combination ladder
(`orderedCombinations`) and the 4:3-vs-16:9 analysis sizing stay in the
service file as internal pure functions with their own tests — device-bound
binding keeps no other home.

### Camera Settings Editor
**`camera/CameraSettingsEditor.kt`** — the single camera-settings writer.
`edit(transform)` applies immediately then persists (camera screen, for
responsiveness — the Settings Applier re-applies idempotently) or persists
only (settings screens — the Applier applies). Both ViewModels delegate;
the `Auto`-ISO and `OFF`-scene-mode parsing lives here once. Wiring
arrives as lambdas so the module never touches Android.

### Recording Clock
**`capture/RecordingClock.kt`** — the single recording clock. Derives
millisecond and second flows from the Recording Controller's state (one
ticker, configurable rate) for both screens; the Web API Recording Handler
reads the same pure `elapsedMsSince` for its one-shot status. No screen
keeps its own ticker anymore.

### Stream Status Snapshot
**`camera/model/StreamStatusSnapshot.kt`** — the pure dashboard snapshot:
typed video/audio input groups in, one `StreamStatus` out (`build` is the
pure field mapping, testable without a manager). The camera screen's
combines feed it; the `List<Any>`-plus-casts mapping is gone. Which
manager flows feed its input slots is the assembly's job (next section) —
the snapshot itself only builds.

### Stream Status Snapshot Assembly
**`camera/StreamStatusSnapshotAssembly.kt`** — the combines behind the
Stream Status Snapshot (previous section): the one place choosing which
`StreamingManager` flow feeds which input slot — the typed video/audio
combines plus the two enable flags, mapped through
`StreamStatusSnapshot.build` (extracted verbatim from `CameraViewModel`,
which now only collects it): a stubbed-manager JVM test drives the real
assembly over heterogeneous per-slot vectors, so a video/audio/enable
slot swap fails there instead of compiling silently.

### Adaptive Bitrate Controller
**`streaming/AdaptiveBitrateController.kt`** — the single adaptive-bitrate
brain. The frame path (`getAdaptiveQuality`, `getAdaptiveFrameInterval`)
drives it and publishes the *driven* `AdaptiveState` that `/api/status`
carries and the app dashboard renders — its verdict/applied fields and
client count only: since issue #25 the dashboard's kbps readouts read the
measured windows through CameraDashboardPolicy, never this state's
bandwidth numbers. Its bandwidth numbers are the DRAIN-RATE
congestion estimate (see Stream Stats — bytes over how long a frame took to
drain into the viewer's buffer), 0 when no client is connected — never an
invented constant, and deliberately not the window-measured stream bitrate
the display blocks show.

### Stream Stats
**`streaming/SlidingRateWindow.kt`** (+ the consumers) — the measured-stream
stats surface behind every DISPLAYED rate (issue #25). The vocabulary: the
*drain rate* is per-frame bytes over how long the frame took to DRAIN into
the HTTP server's buffer — a congestion signal (a 50 KB frame draining in
1 ms reads 400 000 "kbps"), and the adaptation ladders' only throughput
input; *measured stream stats* are what the dashboard shows, computed from
(timestamp, bytes, frames) samples in a sliding
[StreamDefaults.STATS_WINDOW_MS] window so they are rates of actual frame
production — a sample is one frame (frame count 1) everywhere except the
WHEP lane, whose samples are counter deltas spread over quarter-second
cells. The window divides by the full window span — a steady stream reads
its true rate, a partial window reads LOW (never the drain spike), and
silence decays the reading to 0 as samples slide out; nothing is summed
forever. Four consumers: the NetworkQualityMonitor keeps one window per
MJPEG and muxed-TS client (display accessors keep the "throughput" names; the drain
signal is renamed to `drainRateSamples`/`*DrainRateKbps*` and stays the
ladders' input, with the default-aware idle view applied inside the level
verdicts so the 5000 kbps default can never reach a display accessor), the
EncodedStreamHub records its encoder-output AUs into one window and
answers `encodedStreamStatus()`, the WHEP endpoint keeps one window per
viewer session in [WHEP Stream Stats](#whep-stream-stats) (fed with
libwebrtc's `getStats` counter deltas — that lane never crosses the hub),
and `/api/status` carries them — `connectionQuality`'s
throughput/fps/`framesPerSecond`, the nullable `encodedStream` block
(measured encoder-output bitrate/fps, target bitrate, codec, geometry;
null while no encoded stream runs), and the nullable `whepStream` block
(the WHEP lane's measured bitrate/fps summed over the viewers, the codec
and geometry of the busiest viewer's session; null while no viewer has
reported — independent of `encodedStream`, both may be present). The MJPEG
chips freeze when the last viewer leaves no more: clients unregister and
windows age out. The on-phone camera panel reads the same facts (issue #25):
its Bandwidth row and "N clients · kbps" line pick the encoded lane's window
while that lane runs, else the MJPEG windows, through CameraDashboardPolicy —
the phone's mapping of the lane picker, with 0 as the honest idle and no
cross-lane borrowing. Contract
pinned through `web/contract/status.json` on all three sides.

### Stream Stats Lane Picker
**`web/src/lib/streamStats.ts`** — what the dashboard's stats blocks do with
the three measured lanes (issue #25): they follow the preview's OWN lane,
strictly. `laneForMode`/`pickPreviewLane` map the MJPEG player rung to the
MJPEG lane (`connectionQuality`'s window-measured throughput/fps), the WHEP
rung to the WHEP lane (`whepStream`'s measured bitrate/fps, plus codec and
geometry once a viewer session reported them — `whepLane` carries no
target, because the wire block has none), and the H264/HLS rungs to the
encoded lane (`encodedStream`'s measured-vs-target, codec, geometry). The
WHEP rung is a lane of its own because libwebrtc encodes the WebRTC preview
per viewer and those bytes never cross the encoded-stream hub — the old
"WHEP/H264/HLS → encoded" mapping read a lane that preview does not use.
An absent lane block picks null (the UI hides or idles), never another
lane's numbers in either direction: there is no cross-lane fallback, and
the lane-agnostic `pickMeasuredRates` read (encoded whenever that block
was present, else MJPEG) is gone. A block that reads 0 is data (the honest
idle — a viewer connected but not encoding yet); only a non-finite wire
value reads as absence, never NaN. The consumer is the lane-aware
`ConnectionQualityIndicator`: the badge shows the selected stream's name
and the picked lane's measured numbers under the lane's own network verdict
where it has one (see Stream Network Verdict), and the detail panel is
three sections — "Preview" (the
selected stream's name and its verdict, then the active lane's rows: the
MJPEG set, the WHEP set — bitrate, fps, round-trip time and packet loss once
measured, codec and resolution only while known, no Target row — or the
encoded set),
"Encoded stream" (measured vs target, fps, codec, resolution, shown only
while `encodedStream` exists — presence is the running fact), and "MJPEG
viewers" (the per-client rows); both places the encoded lane renders share
one row helper. The old duplicate "Bandwidth" row is gone (it displayed the
ladders' drain-based congestion estimate), the "Latency" row is renamed
"Send time" (what still backs it is the worst client's last frame-send
duration, `worstLatencyMs`/`lastSendDurationMs` — a stopwatch on the send
loop, not network latency), and the trend sparkline rides the picked lane's
measured bitrate instead of the congestion estimate, resetting when the
picked lane CHANGES so samples never mix lanes (H264 ↔ HLS is one lane, so
that switch keeps the series); the battery series is lane-less and never
resets.

### Stream Stats Overlay Toggle
**`web/src/lib/streamStatsOverlay.ts`** — the stats blocks' visibility
switch, the uiMode store shape exactly (createStore/deps + localStorage
singleton, `lenscast.streamStats`): `auto | on | off`, cycled by the Stats
button in the preview action bar (beside "Preview: MODE") and the T
shortcut (the lib/shortcuts key map, so the help overlay lists it). The
toggle gates BOTH the preview indicator and the TX/FPS chips and decides
VISIBILITY only — what they display is always the preview's own lane's
measured numbers (the lane picker).
The indicator is two pure verdicts over one gate.
`streamStatsOverlayMounted` decides whether its tree EXISTS — `off` never
mounts, `on` mounts with a live preview, `auto` adds Adaptive Bitrate
enabled (the pre-toggle gate's terms) — and is deliberately blind to the
lane's data. `streamStatsOverlayVisible` is that verdict AND "the preview's
lane has data" (for MJPEG, `connectionQuality` present), which StreamPreview
applies as the host's `hidden` attribute, never an unmount. A lane switch
reaches the gate as "the new lane has not reported yet": the indicator
hides and comes back with an expanded panel still expanded and its
sparkline histories intact, where the old `<Show when={gate}>` tore all of
it down on every switch. (`hidden` cannot strand the sparklines: they are
attribute-sized SVGs, nothing measures layout.) One deliberate narrowing is
pinned by test: on an encoded rung with Adaptive Bitrate enabled but no
`encodedStream` block, auto hides where the old gate showed wrong-lane MJPEG
numbers.
The chips are `pickStreamStatsChips` — the whole decision, values included,
pure; the next shell only renders its result. The values are the preview
lane's measured bitrate/fps, picked by the rung→lane map from the ONE
preview-mode signal (`useAppState`'s `playerMode` — `StreamPreview` consumes
it as props, `NextShell` reads it off the same state instance; no second
copy, not persisted). Visibility: `off` hides both; `on` shows a chip
whenever the lane measured it (the stream's liveness is not asked); `auto`
first requires main's exact legacy gate — the stream live and Adaptive
Bitrate on with a positive congestion estimate (`enabled` is read
explicitly where main inferred it from the block's absence) — then the
same measured data. A null/0 value hides its chip in every mode (the
honest idle convention — nothing fake, nothing frozen); the CL chip stays
the honest client count (`clientCount + whepClients`, untouched by the
stats work).

### Monitoring Deck
**`web/src/components/StreamPreview.tsx`** (the `monitor` prop),
**`web/src/components/next/StreamPipHost.tsx`** (the same prop, passed
through), **`web/src/styles/next/views/monitor.css`** — the read-only
session's player: the one shared `StreamPreview`, mounted once by the stream
host as ever, rendered as a touch-first deck instead of the operator's
ledge. `monitor` is read once at mount — the deck is a property of the shell
that mounts the player, never a state that flips. The bar becomes six keys a
viewer can use (Preview rung, Stats, Full Screen, Snap, Share, Talk), each
with its text label beside the icon whatever the stored label mode or the
phone-width label strip says, and none of the operator's (no shutter, no
stream lanes, no motion switch, no URL bars, no tap-to-focus); the keys paint
above the picture (`order: -1` — the DOM keeps the container first) and the
section takes all the room its shell leaves. Snap is a link to
`snapshotUrl(false)` that downloads: the device sends the capture inline, so
the link names the file as it is pressed (`snapshotFileName`, the stamp a
shared snapshot gets) and a browser honours `download` on a same-origin
link; one that does not opens the capture in a tab, as the operator's key
does. The deck never asks the device to keep the capture in its gallery — a
write. The host takes none of what rides an operator's picture: no camera
strip, no motion overlay (and so no detector poll), no zone-editor gesture
lock; the mini-player dock drops the stop key.
`monitor` outranks `compactActions` when a host passes both. The keys sit in
full rows — the row is a grid with content-sized columns, six on a wide
stage, three up to 959px, two up to 599px, so no row ends in a lonely key —
and a label too long for its column folds at its spaces instead of pushing a
neighbour off the stage (the long catalogs on a phone); a column never
narrows below a word, so words hold together on every real stage. The two
edges are the seven catalogs as rendered (Portuguese holds the record at
both) with room for other platforms' fonts. The styles live in monitor.css,
every rule scoped under `[data-ui='next']`.

### Zoomable Picture
**`web/src/hooks/useZoomable.ts`** — the one zoom engine under the live
preview (`StreamPreview`, both decks) and the gallery's `MediaViewer`: wheel,
pinch and a one-finger / one-button pan, clamped to the frame. Its convention
is the whole contract: a picture point `p`, measured from the element's
center, lands at `s·p + t` on screen — so the pan `t` is in *screen* pixels
and is written **outside** the scale. `zoomTransform(scale, tx, ty)` spells
the one style value both consumers carry (`translate(tx, ty) scale(s)`);
spelled the other way round the browser multiplies the pan by the scale, and
a picture zoomed at a corner slides away from under the cursor. Every gesture
is solved against that one line: the wheel and the pinch keep the point under
the cursor there (`t' = c − r·(c − t)`), the double-click anchor is
`t = c·(1 − s)` (issue #41 fixed its mirrored sign), and `clampTranslate`
bounds the pan to `W(s−1)/2`, `H(s−1)/2` so the frame never leaves the
element. `enabled` is the gesture lock, read at event time: false means
another surface owns the pointer (the masking-zone editor), every handler
returns before its `preventDefault`, and the page scrolls as if the listeners
were not there. The gestures belong to the picture: a tap or a double-click
counts only when it began on the container or inside `.zoomable-content`,
never on something riding above it (the camera strip, the stats panel, the
full-screen exit). Behaviour is locked by `useZoomable.test.tsx` (the anchor
tests lay a box out at a known rect and assert `s·p + t` per gesture) and the
`StreamPreview.zoom` / `MediaViewer` tests.

### Double Tap
**`web/src/lib/doubleTap.ts`**, **`web/src/hooks/useZoomable.ts`** (the
`onDoubleTap` option) — a double tap recognized off the touch events, never
off `dblclick`, whose synthesis from touch is unreliable across browsers
(Android Chrome fires it only under some conditions, iOS only when a listener
exists). `createTapWindow` holds the tap waiting for its pair: the second
press must begin within `DOUBLE_TAP_INTERVAL_MS` of the first tap's end and
within `DOUBLE_TAP_SLOP_PX` of it, and each press must lift within
`DOUBLE_TAP_MAX_PRESS_MS`; the pair fires on the second tap's `touchend`,
inside that tap's user activation — which is what lets `requestFullscreen`
through. A drag or a long press is no tap and breaks the pair; a completed
pair is consumed, so a third tap opens a new one. The `dblclick` the browser
synthesizes afterwards is the same gesture re-reported and is ignored for
`SYNTHETIC_DBLCLICK_GRACE_MS`. `doubleTapVerdict` says what the gesture
means: zoom is unwound first, and the next double tap toggles full screen —
for a viewer on the monitoring deck since issue #40, and since issue #41 for
the operator too, whose double-click used to zoom. A mouse double-click is
the same gesture on either deck. The `touchend` that fires the pair cancels
its default, so no click follows it — the operator deck's single tap focuses
the camera there, and the gesture must not focus a second time; an ordinary
tap keeps its click. With no `onDoubleTap` — the gallery's `MediaViewer` —
the hook is what it always was: a double-click zooms about the clicked point,
and the next one restores the frame.

### Shortcut Keymap
**`web/src/lib/shortcuts.ts`** (the pure rules), **`web/src/lib/shortcutStore.ts`**
(the persisted state), **`web/src/hooks/useKeyboardShortcuts.ts`** (the one
listener), **`web/src/components/ShortcutsOverlay.tsx`** (the help list and
the editor) — the dashboard's keyboard shortcuts, remappable since issue #41.
Eighteen actions (`SHORTCUT_ACTIONS`, the help overlay's display order) with
`DEFAULT_KEYMAP` `C S W R M P F T 1 2 \` - = 0 G / U ?` (the six preview-adjustment
keys of issue #45 sit between `stats` and `gallery`). A bindable key is one character
above space: every letter of every layout, and no chords — Ctrl/Alt/Meta
never fire (they are the browser's) and Shift is no part of a binding ('?' is
shift+/). Storage `lenscast.shortcuts` holds only the differences
(`KeymapOverrides`): an absent action keeps its default, `null` is unbound.
`help` can move but never lose its key, and has no remove button — the
overlay is the way back to the list. A rebind onto a taken key is a trade
(`applyRebind`): the key's previous owner takes the key the action is giving
up, or loses its own if there was none. Help is the one owner that never
loses its key: with nothing to hand over it takes the key the action was
unbound from, and where even that is taken the rebind is refused (null —
the wait stands) rather than leaving two actions on one key.
`sanitizeKeymap` makes whatever was read injective — explicit claims in
display order, the first keeps a key, an untouched action whose default was
just claimed gets no key at all, and a claim on help's default from a map
that leaves help standing on it is dropped (one that moves help first may
give that key away). The
listener reads the map at each keypress (`keymap`), so a rebind lands on the
very next key, and `suspended` stands it down while the overlay waits for
one: the overlay's capture-phase `window` listener swallows that key first,
and its Escape cancels the wait instead of closing (`useEscapeToClose` never
hears it). App owns the handlers: the stream toggles go through Stream
Toggle Notice, `toggle-fullscreen` through the Fullscreen Bridge (a viewer's
key too), `toggle-ui` through `otherUiMode` (an operator's key only), and
LiveView's zone-edit capture listener consults the same map for
`cycle-player`. Behaviour is locked by `shortcuts.test.ts`,
`shortcutStore.test.ts`, `useKeyboardShortcuts.test.tsx`,
`ShortcutsOverlay.test.tsx` and the catalogs parity test.

### Preview Adjustment
**`web/src/lib/previewAdjust.ts`** (the pure rules), **`web/src/lib/previewAdjustStore.ts`**
(the persisted state), **`web/src/lib/previewSwipe.ts`** (the swipe map),
**`web/src/components/StreamPreview.tsx`** (the filter, the swipe wiring and the
pills), **`web/src/audio/LiveAudioPlayer.ts`** (the gain stage) — the live
preview's client-side gamma and live-audio volume (issue #45), a view
preference of this browser only: nothing here writes to the camera, so
snapshots, recordings and RTSP are untouched and a read-only viewer adjusts
freely. Gamma's direction is pinned once: a higher gamma lifts the shadows,
applied curve `out = in^(1/γ)` (γ 0.50–2.00 in 0.05 steps, neutral 1.00); the web
renders it as an SVG `feComponentTransfer` gamma filter (`url(#lenscast-gamma)`
on the four rung media elements beside their zoom transform, overlays never
filtered) and as `filter: none` at neutral, so the default path costs exactly
zero. Volume is 0–100% in 5% steps through a `GainNode` in the PCM engine
(`source → gain → destination`, applied at context creation and live with a
short ramp); the preview `<video>` elements stay `muted` forever, so the
WHEP/HLS tracks never double-play against the PCM lane. Mute remembers the
level it silenced (`toggledMute`); a sounding level becomes the new memory.
The store (`lenscast.previewAdjust`, the `uiMode` shape) is the one truth the
keys, the swipe and the pills read; `useAppState`'s one effect is the one
writer onto the player. Six remappable shortcut actions (`1`/`2`/`` ` ``,
`-`/`+`/`0`) inherit the Shortcut Keymap machinery whole; a held key
auto-repeats into a ramp (`event.repeat` rides the handler) while the mute
toggle ignores repeats. The fullscreen vertical swipe lives inside
`useZoomable` (the one touch owner): left half gamma, right half volume,
anchored at touch-down over the full range per stage-height, only at scale 1
in fullscreen — a zoomed picture's one-finger drag stays the pan. The Android
companion twin (`camera/model/PreviewAdjustPolicy.kt` + `PreviewAdjustIndicatorState.kt`,
the same grid in integer hundredths/percent, persisted in the phone's local
`SettingsDataStore` lanes — viewer-local in `SettingsLanes`) renders gamma as a
RuntimeShader `pow()` RenderEffect over TextureView surfaces
(`companion/playback/GammaRenderEffect.kt`, `GammaTextureRenderer.kt`; no-op
below API 33) and volume through `AudioListener.setVolume` plus the HLS
`ExoPlayer` volume, both driven from `DeviceConsoleViewModel`'s
`observePreviewAdjust`. The texture renderer mirrors upstream
`SurfaceViewRenderer` exactly (`EglBase.CONFIG_PLAIN`, a non-null
`releaseEglSurface` completion runnable — both pinned by on-device crashes:
an ES1 context and a null callback each killed the EglThread), and the
console's `playbackController` is declared above its init block so the
Main.immediate collectors never touch it uninitialized. Behaviour is locked by
`previewAdjust.test.ts`, `previewAdjustStore.test.ts`,
`StreamPreview.adjust.test.tsx`, `LiveAudioPlayer.test.ts`,
`useZoomable.test.tsx` (the swipe block) and `PreviewAdjustPolicyTest` on
Android.

### H.264 Preview Tuning
On reload Firefox closes the video socket before `pagehide` (#46).
`usePreviewRungs` stops the active H.264 player on `beforeunload` so the
outgoing page cannot start a fallback MJPEG fetch. A cancelled navigation
resumes after 1.5 s, and `pageshow` resumes a restored page. Ordinary socket
failures still fall back immediately. The player button, P shortcut and
header badge keep H.264 selectable. If WebCodecs is unavailable,
`choosePlayerMode` switches to MJPEG for this session and explains why
in the preview for five seconds, including in fullscreen.

**`web/src/video/h264Tuning.ts`** (the pure rules), **`web/src/lib/h264TuningStore.ts`**
(the persisted state + benchmark orchestration), **`web/src/video/h264Player.ts`**
(the consumed profile + counters), **`web/src/hooks/usePreviewRungs.ts`** (the
wiring), **`web/src/components/StreamPreview.tsx`** (the preset + benchmark
buttons and the bottom-center pill), **`web/src/components/next/NextShell.tsx`**
(the header-strip badge mirroring the stored profile in force while the
live preview is up, via `h264HeaderBadge`) — this browser's H.264 backlog-bound knobs
(issue #46): the in-flight cap at which the decoder is discarded and restarted
at a keyframe, and the paint-deferral threshold/wait that lets a burst of
outputs coalesce to the newest frame instead of drawing every one. The right
values are the viewer's device's, so the profile is a view preference like
gamma/volume (`lenscast.h264Tuning`, the `uiMode` shape): preset `auto` (the
stored benchmark winner, the shipped Phase 3 balanced profile — cap 16,
threshold 3, wait 80 ms — until a benchmark runs), `low` (paint everything,
cap 16) or `balanced` (the Phase 3 constants), cycled from the action bar,
which shows the pair only while the H.264 rung is on stage. The Benchmark
button measures the live player: each candidate (`low`, `balanced`, and the
internal-only `steady` — cap 24, threshold 6, wait 120 ms) gets a 4 s trial
with fresh counters, scored in the pure policy (a resync outweighs
everything, then stall gaps past 150 ms, frame age, coalescing, paints/sec;
a trial that painted nothing scores Infinity and can never win), and the
winner is stored as `auto`. Trials run on the real stream — there is no
synthetic video to measure against — so the run aborts untouched when the
rung tears down mid-benchmark or no candidate paints. The player reads the
resolved profile per frame (clamped to cap 4–32, threshold 0–8 with 0 =
never defer, wait 0–160 ms), so preset cycles and trial switches apply live
with no socket or decoder restart; its counters (submits, outputs, draws,
coalesced, resyncs, latency/draw averages and maxima, max paint gap) ride
the same paths and are registered with the store only while the rung is up.
A synchronous decode/configure throw and a decoder error both release the
decoder and report `error` (the ladder demotes), and every teardown step
runs even if a `close()` refuses, and a trial reset drops pre-boundary latency
samples so no candidate scores another's decode time; a stored profile
matching no candidate reads as Custom in the badge, never as Balanced.
Behaviour is locked by
`h264Tuning.test.ts`, `h264TuningStore.test.ts`, the backlog block of
`h264Player.test.ts`, the tuning block of `StreamPreview.adjust.test.tsx` and
the badge block of `NextShell.test.tsx`.

### Fullscreen Bridge
**`web/src/lib/fullscreenBridge.ts`** — where the F key meets the preview
(issue #41). The key's handler runs in App, where no preview is in scope, and
the full-screen hook lives inside `StreamPreview`. `requestFullscreenToggle()`
counts the asks (`fullscreenRequests()`) and the mounted preview toggles once
per ask, off a change-gated effect on the counter — a counter rather than a
flag, so two presses are two toggles and nobody has to remember to put a flag
back; with no preview mounted an ask simply goes unanswered. The preview
reports back through `setPreviewFullscreenActive`, which is how the rest of
the app knows that only what is inside the container is on screen (App's edge
toast stands down for it), and it clears its report as it unmounts.

### Stream Toggle Notice
**`web/src/lib/streamToggleNotice.ts`**, **`web/src/components/StreamToggleNotice.tsx`**
— the answer to a stream toggle made by key (issue #41): a key has no button
to change under the hand, so the toggle is confirmed out loud. The ask is
`toggleVerdict(lane, flags)` — a live lane stops, an armed one starts, a lane
that is neither ignores the key, reading the six flags exactly as the
Start/Stop buttons do; the confirmation is `toggleConfirmed(wait, flags)` —
the lane's active flag has moved off the one the keypress remembered, while
a status that merely repeats it (every poll in between) is no answer. The
wait forgets itself after `TOGGLE_WAIT_MS`, so a lane changing later is a
change of its own and is not announced. `announceStreamToggle(lane, on)`
puts a new object in the module-level store each time (the same verdict twice
is still news) and clears it after `STREAM_TOGGLE_NOTICE_MS`. The component
draws that one store in two always-mounted `role="status"` regions: the toast
at App's edge (`.stream-toggle-notice`, hidden while the preview is in full
screen) and the answer inside the preview container
(`.stream-toggle-notice-overlay`, wearing `.preview-fullscreen-hint` so each
skin seats it the same way, shown only in full screen — outside it nothing
else is visible). App's wiring skips viewer sessions and a busy device.
Behaviour is locked by `streamToggleNotice.test.ts`, `App.test.tsx` and the
notice block of `StreamPreview.monitor.test.tsx`.

### Remembered Preview Stream
**`web/src/lib/playerModeStore.ts`**, **`web/src/hooks/useAppState.ts`**
(`choosePlayerMode`), **`web/src/components/StreamPreview.tsx`** (the
`choosePlayerMode` prop) — the preview rung a visit starts on, since
issue #41. `useAppState` still owns the one preview-mode signal, and it is
created from `initialPlayerMode(remembered, support)`: the rung remembered
for this browser (`localStorage` key `lenscast.playerMode`) when the browser
can still run it, else `bestPlayerMode(support)` — the ladder's own first
choice, as before. Only an explicit choice is remembered, through
`choosePlayerMode` (the P key and the player button): the ladder's own moves
— a rung giving up in `usePreviewRungs` and StreamPreview's element
backstop, the HLS recovery, the zone editor's switch to MJPEG and back — keep
calling `setPlayerMode` and are forgotten with the session, so one bad
evening for WebRTC does not demote every visit after it. A preference is not
a promise: a remembered rung this browser cannot run gives way to the best
one, and the stored choice stands for a browser that can. `streamPreviewProps`
hands both setters to the preview; a host that passes no `choosePlayerMode`
gets the old button (plain `setPlayerMode`, nothing remembered). Behaviour is
locked by `playerModeStore.test.ts`, the player-mode block of
`useAppState.test.tsx` and `StreamPreview.player.test.tsx`.

### WHEP Client
**`web/src/lib/whepClient.ts`** — the dashboard preview's top ladder rung:
one SDP offer POSTed to `/whep`, the answer set on an `RTCPeerConnection`,
tracks folded into the `<video>` element, and the server session DELETEd on
teardown. The device's answer carries each track with its own msid
(`a=msid:- <track>`), so the browser reports each `ontrack` with no shared
stream: the client accumulates every track into one element `MediaStream`
instead of replacing `srcObject` per event (a later audio track used to
overwrite the video track, leaving a black stage while the peer sent VP8
frames). The media-arrival watchdog is "answer ≠ media": a starved stream
fires no element `error`, so past `MEDIA_TIMEOUT_MS` the rung tears down and
reports `error` for the ladder to demote. Only non-zero `videoWidth` cancels
the watchdog — an audio-only stream also fires `loadeddata`/`playing`, which
otherwise cancelled the window on a black picture.

### Stream Network Verdict
**`web/src/lib/streamStats.ts`** (`previewQualityLevel`; the WHEP lane's
`roundTripTimeMs`/`packetLossPercent`), **`web/src/components/ConnectionQualityIndicator.tsx`**
— the stats overlay's answer to "which stream am I on, and how is its
network" for every rung (issue #41). The collapsed badge carries the rung's
name, `playerMode().toUpperCase()` (issue #41 follow-up: glanceable in
fullscreen without expanding — and no name on a host that passes no rung),
above the lane's numbers and beside its verdict where it has one. The
Preview section opens with two rows that stay even while the lane has
nothing measured: `Stream` — the same name — and `Quality`.
`previewQualityLevel(mode, status)` is the verdict, pure and on the
preview's own lane like every number here: the MJPEG rung reads
`connectionQuality.qualityLevel` (the network monitor's), the WHEP rung
`whepStream.qualityLevel` (the device's [WHEP Quality
Policy](#whep-quality-policy) over the round-trip time and the packet loss
its busiest viewer session reported — `RTT` and `Packet loss` are rows
beside it once measured), and the H264 and HLS rungs
`encodedStream.qualityLevel` (the encoded sinks' send-side level —
`StreamingManager.encodedQualityLevel()`, the same default-aware rung the
encoded adaptive ladder adapts through). The HLS rung rides the encoded
lane for its numbers already; since the issue #41 follow-up it reads that
lane's verdict on the same basis — the encoder/sink side, not a measurement
of the client's segment fetches, the trade-off the follow-up accepted over
the earlier honest dash. Null is an honest "no verdict" — a lane not
measured yet, an older device's wire — and renders as the panel's dash and
a name-and-numbers badge: never a default level, never another lane's. The
device writes the three fields, so the contract is pinned through
`web/contract/status.json` on all three sides. Locked by
`streamStats.test.ts` and the verdict block of
`ConnectionQualityIndicator.test.tsx`.

### Audit Trail File
**`web/src/lib/auditCsv.ts`**, **`web/src/lib/download.ts`**
(`downloadCsv`), **`web/src/hooks/useAuditLog.ts`** (`download`),
**`web/src/lib/format.ts`** (`formatMoment`) — the audit trail as issue #41
asked to read it: exactly when, from where, and all of it in a file.
`formatMoment` gives the day down to the second (a bare `formatDateTime` is
date-only, so the old rows showed no time at all). `auditCsv(entries)` is the
trail as pure text: a header row, one row per entry, RFC 4180 quoting, CRLF
line ends, the moment as ISO 8601 in UTC, and the requesting address in its
own `ip` column. A cell that a spreadsheet would open as a formula (`=`,
`+`, `-`, `@`, a leading tab or return) gets a quote in front, because the
trail records text other people sent. `createAuditLog().download()` fetches
with NO limit — the page on screen stays capped at `AUDIT_LOG_LIMIT` — and
hands the document to `saveCsv` under `auditCsvFileName(now)`
(`lenscast-audit-20261213-140509.csv`); it is a read, so a viewer session may
use it as far as the device allows one, and a failure answers false with the
reason in `error`. `downloadCsv` is `downloadBlob` with `text/csv` and a
byte-order mark in front, so a spreadsheet reads the file as UTF-8 instead of
the system's legacy code page. Both skins (`AuditCard`, `AuditPanel`) show
`formatMoment`, the address and a Download button. The device caps what it
keeps, so "the whole trail" is everything it has. Locked by
`auditCsv.test.ts`, the download block of `useAuditLog.test.tsx` and the CSV
case of `download.test.ts`.

The download is now the server-side export (`GET /api/audit/export`)
honouring the panel's active filters — the client-synthesized CSV over a
whole-trail fetch survives only as the old-firmware fallback when that
route 404s. The trail list itself is server-filtered (`q`, outcome,
actor lane, role, date range) and cursor-paged past the first 50
(`useAuditLog`'s `loadOlder`), rows expand to the full entry
(id/actor/role/session/address/detail), and the Download verb hides for
viewer sessions: the device denies viewers `/api/audit` outright, so
inviting the click would only earn a 403 (itself audited) — the panel
no longer pretends otherwise.

### Session Rows
**`web/src/lib/sessionPresentation.ts`** (`sessionLabel`),
**`web/src/lib/format.ts`** (`formatExpiry`), **`web/src/lib/cachedByKey.ts`**
(`withRowKeys`) — what one active session says in either skin (issue #41):
its name, ` · viewer` for the read-only role, when it runs out, and where it
signed in from. `formatExpiry` is the day and the minute — a session outlives
the night it was minted in, and the old row showed a bare clock — with the
year only when it is not this year's. The address (`remoteIp`) is optional on
the wire: an older device sends none, and the row then reads exactly as it
did. `expiresAtMs` is optional the same way, for the opposite reason: a
session minted while its account's "Sessions expire" switch was off carries
none, and the row reads `no expiry` where a time would stand (Web Auth
Gate). The device (`WebAuthGate`) names a session by the first twelve hex
characters of its token (`SESSION_TOKEN_PREFIX_CHARS`), and `DELETE
/api/auth/sessions/{sessionId}` revokes every live session whose token
starts with that id — so what the row names is what the button ends. The
next panel's list keys its rows by prefix so they survive a refresh
and their own removal transition; `withRowKeys` keeps that true where the
device reports one prefix twice — the first of a kind keeps the key, each
later one carries its rank (`#1`, `#2`) — where a bare key resolved every
repeat to the first entry. `keyOf` must not yield a key holding `#` (a
session prefix is hex). Locked by `sessionPresentation.test.ts`,
`format.test.ts` and `cachedByKey.test.ts`.

### Client Address
**`web/src/lib/clientAddress.ts`** — the address beside each viewer on the
connected-clients roster (issue #41). The wire adds
`httpClientAddresses`, each listed viewer's address by its id
(`web/contract/stream-clients.json`); it is optional, so an older device's
roster lists ids as before. The address is bare — no port — because the
device's HTTP server (`MjpegStreamPump` and `TsStreamPump`, fed the server
session's remote address) reports none, unlike the RTSP roster's `host:port`
`remoteAddress`; `clientHost` accepts either shape and drops a port where
one rides along (the browser's ephemeral one — two tabs of one device differ
by it and nobody looks for it), keeping an IPv6 address's own colons and
unbracketing its bracketed form; `clientLabel` joins it to the id with
` · `. Both skins (`ClientsCard`, `ClientsPanel`) render the label and keep
the bare id as the row's `title`. Locked by `clientAddress.test.ts` and the
host block of `ClientsCard.test.tsx`.

### Viewer Shell
**`web/src/components/next/ViewerShell.tsx`**,
**`web/src/lib/uiMode.ts`** (`shellFor`), **`web/src/lib/router.ts`**
(`VIEWER_ROUTE_NAMES`, `isViewerRoute`, `toViewerRoute`) — the screen a
read-only session gets instead of the operator console with its keys refused
one by one (issue #40). The role outranks the stored UI mode: `shellFor`
answers `'viewer'` whenever `isViewer()` is true, so neither console can be
reached from a viewer session and the stored `lenscast.ui` choice stands
untouched for the next operator on that browser. The dispatcher keeps the
next skin on `<html>` while the shell is mounted (it has no classic form) and
the classic theme does not write over it. Known wart: index.html's pre-paint
snippet keys `data-ui` on the stored mode, because the role only arrives
with the session probe — a viewer on a browser that stores `'classic'` sees
the classic loading screen until the dispatcher flips the skin. The shell is
one chrome row — the tabs, a quiet tag naming the role (`auth.viewer`, never
the read-only warning band), a labelled Logout when a sign-in was required —
over the Monitoring Deck. The way out says its name because the console's
utility keys are icons under a hover bubble and a viewer's screen is used on
touch, where no bubble shows; its visible text is its accessible name. It
holds three routes: `#/live` (the picture) and the console's own
`#/media[/<id>]` and `#/detection`, already read-only for the role. Every
other hash folds onto a tab one hop after it arrives:
`toViewerRoute` goes through the next-UI mapping first, so an operator's old
bookmark lands where it would for an operator, and the System settings fold
onto the picture. The global write shortcuts sit the session out (capture,
the stream toggles, the UI switch, the shortcuts overlay) and Snap only
downloads; the
viewer's own keys work as ever (the player ladder, the stats overlay,
full screen, and
gallery/search, which reach the Media tab). The clip viewer mounts without a
delete key. The row reuses the console's own vocabulary (`.nx-side-item`,
`.nx-util-btn`, `.nx-banner-bar`) — whose base rules are global, so the
shell undoes what the console's responsive rules do to its tabs: between
768 and 1023px layout.css narrows the sidebar to an icon rail, and there the
shell's tabs keep their labels (the range is pinned to layout.css's own); up
to 767px it gives them the bottom tab bar's form (the icon over its label, an
equal share of the row each), and there no tab shrinks below its own label,
since a share of what is left beside the way out can be narrower than one.
The row breaks rather than squeezing the tabs: a line is decided on their
natural widths, so the way out takes a line of its own only where it cannot
share theirs (the seven catalogs as rendered stay on one line from 320px up)
and holds the end of whichever line it lands on. The row's geometry is in
monitor.css under `.nx-monitor*`. Action failures toast through
`toastFailures` (`ui/toast.ts`), the one effect both shells share.

### Logs View
**`web/src/components/next/views/LogsView.tsx`** — Web Next's single home
for records (`#/logs[/<tab>]` in `web/src/lib/router.ts`): Detection
Events, Audit Log, and Suppressed Episodes as three tabs mirroring the
System view's sub-tabs, over three separate stores, queries, and
permissions — Logs is the container, never a merged stream (see GLOSSARY
"Logs"). The Detection view is configure-only (its journal moved
here): armed strip, then stats beside automation in one column each
≥1100px (`.nx-detection-top` in `layout.css`; stacked stats →
automation → security under it), then Security & Detection below with
its sections in two balanced columns in that view only (scoped by the
view root class — the Live inspector's copy keeps one column). The
audit trail left System → Admin, whose Backup rack is `single` so it
pairs with Access in the right column the audit rack vacated. The
Live inspector's journal/audit sections deep-link here
instead of mounting second copies, and `MotionDiagnostics` kept only
the gate counters — the episode record is `SuppressedPanel` in the
third tab, read against the saved ML gate settings. The audit tab is
hidden for non-admins (the wire denies viewers the trail; a viewer's
`#/logs/audit` folds to the events tab, including in `ViewerShell`,
whose top tabs gained Logs without an audit tab or a badge). The
operator sidebar's unread badge rides the Logs item and counts unread
detection events only. Tabs stay mounted-but-hidden while the view is
open, so cross-tab checks keep each list's place. Classic web and
Android are unchanged — this consolidation is Web Next only. The Logs
chrome docks while a list scrolls: panel headers under the chapter
bar, filter bars under the headers, and each panel's footer (its
showing count and way to more) at the scrollport's bottom edge
(`.nx-logs-view` in `web/src/styles/next/layout.css`; the on-screen
header's height is measured into `--nx-logs-header-h`). The filter bar
and footer persist at zero matches and through refetches: neither
gates on the filtered total (a zero-match filter otherwise strands the
user with no way to clear it), both footers sit outside their panels'
non-empty branch ("Showing 0 of 0"), and the empty state reads
no-match — not empty-log — while any filter is active
(`hasActiveFilters` in `EventLog.tsx`/`AuditPanel.tsx`). A filter
change never blanks the journal into its loading state either: the
event hook's refetch keeps the previous page (events + total) mounted
until the new first page lands and replaces it atomically
(`fetchPage(..., replace)` in `useEventStream.ts`), so the Loading
empty shows only in the empty slot, never over the header, filters,
footer or a populated table. Every asset a
row carries opens in place: event clips and photos in the shared
media viewer (whose bar goes to the gallery), the event detail
drawer's snapshot likewise when a saved photo stands behind it, and a
suppressed episode's snapshot — no gallery entry exists for it, the
gate having kept the episode back — full-size in its own drawer from
the row's thumbnail or View key.

### Web UI Mode
**`web/src/lib/uiMode.ts`** — the one persisted switch between the two dashboard shells: `'next'` (the operator console, the shipped default) and `'classic'` (the legacy dashboard, still switchable). Stored `lenscast.ui` values are honored — `'classic'` opts out, `'next'` is already home, no stored value takes the default — so promoting the console needed no migration marker: `DEFAULT_UI_MODE` and the `parseUiMode` predicate ("anything but `'classic'` is the default") flipped together. The pre-paint snippet in `web/index.html` mirrors that predicate so `data-ui`/`data-theme` land before first paint; `uiMode.boot.test.ts` pins both halves against a future half-flip. Each shell offers a switch into the other (`nav.newUi` = "Default UI" in the classic navbar, `nav.exitNewUi` = "Classic UI (deprecated)" in the console's utility row) on the same storage key; theme storage stays disjoint (`lenscast.theme` vs `lenscast.nextTheme`), and App's dispatcher applies only the active shell's theme while keeping the browser's `theme-color` in step. The mode is a preference and the session's role outranks it: `Shell` is the two modes plus `'viewer'`, and `shellFor` is the dispatcher's whole decision (see Viewer Shell).

The classic dashboard is in maintenance (issue #42): kept working, given
no new work, and due to be removed in a future release — and it says so
itself. `LegacyShell` renders `classic-deprecated-banner`, a standing
`role="note"` row directly under its navbar (`classic.deprecated`) holding
one key, the way back to the default UI (`classic.switchDefault`, the same
`uiModeStore().set('next')` the navbar's pill makes). It is a row of the
layout, not a fixed strip over the header, and nothing dismisses it: the
fact stays true until the shell is removed, so it takes no storage. A
viewer session never meets it — the role outranks the mode and hands it
the viewer shell.

### Preview Action-Bar Label Mode
**`web/src/lib/previewActionsMode.ts`** — the default console's action-bar
compactness switch (the uiMode store shape, `localStorage` key
`lenscast.previewActions`): `'compact'` (default) renders secondary stream
controls (Preview player, Stats, Full Screen, Snap, Share, Talk) as 32 px icon
buttons with styled `data-tooltip` popovers while keeping important actions
(`Capture`, `Web Stream` / `Stop Web`, `RTSP Stream` / `Stop RTSP`) as
full-text buttons so the command ledge fits on one row; `'full'` expands all
labels. Enabled via `compactActions` on `StreamPreview` from `StreamPipHost`
so the classic shell and existing unit tests stay untouched. The Monitoring
Deck is always labelled: `monitor` beats `compactActions` and the label-mode
toggle is not rendered on it.

### Web UI Tooltip (data-tooltip)
**`web/src/styles/next/tooltip.css`** — the default console's one tooltip
dialect, promoted from a preview-action-bar-only rule to every `[data-ui='next']`
surface: a control speaks through the `data-tooltip` attribute and the bubble
is the host's own `::after` (no DOM node, no JS), revealed on hover (pointer
devices only, `:hover:not(:active)`) and on `:focus-visible` so a keyboard
pass sees what the hand sees. The accessible name still comes from the
`aria-label` the call site pairs with it. `data-tooltip-edge="below|left|right"`
re-anchors the bubble where centered-above would clip — `below` for hosts at a
clipping container's top (PiP chrome row, inspector column toggle, fullscreen
exit), `left` for the preview bar's two start keys (player mode and the
stats toggle, which carries the bar's longest bubble and clips in a narrow
frame), `right` for the inspector section header's collapse/hide pair —
the rightmost hosts in a column that clips horizontally — and the preview
bar's trailing key. The kit's `Button`/`IconButton`
carry it through `tooltip`/`tooltipEdge` (`IconButton` defaults the bubble to
its required `label`); the kit never emits a native `title`. Native `title`
survives only where a bubble physically cannot render: the language
`<select>` (form controls have no `::after`), self-clipping truncation hints
on non-interactive text (ellipsis filenames, ids, timers), and the
status-strip chips (`.nx-strip-chips` clips both ways). The machine-readable
form of that exception list — and the JSX scan policing the plain-element
half the compiler can't see — lives in
`web/src/components/next/noNativeTitle.test.ts`. The host must be a
containing block for the absolute `::after` — positioned classes already are,
static ones add `position: relative` in their own rule, and tooltip.css
deliberately forces no position so absolutely-placed hosts (zone rects, tile
deletes, timeline segments) keep their placement. `StreamPreview`, shared
with the classic shell, keeps both dialects through its `tipAttr`/`titleAttr`
gates: the console gets `data-tooltip`, classic keeps the native `title`.

### Stream Watchdog
**`core/StreamWatchdog.kt`** — monitors a live stream and performs recovery
(hard restart choreography) when it stalls. Recovery re-attaches the environment
through the Streaming Session's `refreshAfterRecovery()`. The decisions are
the pure `WatchdogPolicy`: the SOFT/MEDIUM/HARD escalation ladder
(`tierFor`), the stall verdict over a `HealthSnapshot` (`evaluate` — the
viewer-independent camera-tap stall check runs before the client-gated
one, so a locked headless mount still trips it), the per-tier
recovery-verification verdict (`verificationSuccess` — SOFT's
frames-advanced, measured on the viewer-independent camera counter so a
headless stream verifies honestly with no zero-clients escape; MEDIUM's
isLive, HARD's isLive+cameraReady), and the named verification windows. The loop itself executes a tested plan:
`verificationSpecFor(tier)` (delay + whether frames are measured) collapses
`verifyRecovery` into one parameterized pass, and `nextTick` is the one
verdict (action, status, backoff) per health tick — backoff before the
attempt, verification after, by construction — so the coroutine keeps only
timing, the reads, and the recovery calls. Two arming seams feed one loop
(blueprint P0 item 2, resolved tension 3): the session seam
(`startMonitoring`/`stopMonitoring`, called by StreamingSession) runs the
full analysis and is gated by the user-facing `enabled` setting; the
server-liveness seam (`startServerLivenessWatch`/`stopServerLivenessWatch`,
driven by Server Watchdog Arming) watches the post-relaunch server-only
state and is deliberately NOT gated by `enabled` — the old KDoc's
"enabled by default" was false (the field defaults off, wired from
SettingsApplier), so the split is the honest resolution: the setting gates
the session/stall analysis only, server liveness never depends on a
settings screen nobody opened. `HealthSnapshot.serverOnlyMode` skips the
session-scoped branches while camera-error and the loopback probe stay
active; a session end hands the loop to the server baseline when the
server survives, so the post-stream state stays watched by construction.

### Server Watchdog Arming
**`core/ServerWatchdogArming.kt`** — the server-lifecycle bridge onto the
watchdog's process-wide baseline: collects
`StreamingManager.isServerRunning` (the same flow Server Foreground
Controller bridges, so every server start/stop path — StreamToggle, boot
resume, watchdog recovery, port/TLS restarts — arms and disarms through one
observation) and drives `startServerLivenessWatch`/`stopServerLivenessWatch`.
The stop leg carries the same grace window as Server Foreground
Controller's (issue #14's race class): a server *restart* bounces the flow
false→true with the watchdog's own MEDIUM recovery as the bouncer, and
stopping the loop mid-recovery would kill the thing performing the
recovery — a promote inside the window cancels the pending stop.

### Loopback Server Probe
**`core/LoopbackServerProbe.kt`** — the watchdog's one bounded
`HttpURLConnection` GET to the server's own `/api/system` (blueprint P0
item 5, self-healing §6): its own connection, ~2 s connect + ~2 s read
timeouts, any status below 500 counts as answered (a 401 with auth on is a
living server), timeout/refused/5xx/throw counts as not. It exists for the
failure class the `isServerRunning` flag cannot see — a wedged accept loop
or API executor keeps the flag true while nothing answers. The watchdog
takes it as a plain lambda seam (`loopbackProbe`), so JVM tests inject a
fake and no real HTTP rides the policy tests; the production instance gets
its URL per probe from `StreamingManager.serverProbeUrl()`, so a port,
TLS, or bind change moves the probe with the listener it probes — under a
custom bind the probe asks that address itself, since loopback would
report a healthy narrow-bound server dead forever (issue #44). A `false`
verdict becomes `WatchdogPolicy.StallReason.SERVER_UNANSWERING` and rides
the existing recovery ladder — in server-only mode that escalates through
the session-less MEDIUM (server restart) since the camera rebind has no
session to serve (the out-of-process tier is wave 2's heartbeat).

### Camera Error Policy
**`camera/model/CameraErrorPolicy.kt`** — the pure CameraX
`CameraState.StateError` recovery verdict (blueprint P0 item 4, self-healing
§5's taxonomy): `decide(errorCode, rebindAttempts)` returns
`CAMERAX_HANDLES` (recoverable codes, DISABLED, DND — CameraX/device
policy/user own the fix), `REBIND` (STREAM_CONFIG and unknown codes, while
the bounded lever has attempts left — `MAX_REBIND_ATTEMPTS`, then
report-only), `WAIT_CAMERA_ADDED` (REMOVED — CameraX has torn the dead
session down; wait for the platform's `onCameraAvailable`), or
`REBOOT_REQUIRED` (FATAL — camera2's `ERROR_CAMERA_SERVICE`; no sanctioned
in-process recovery, the dashboard must say "reboot the phone"). The
CameraService's open-state observer consults it on every observed error,
spends the rebind lever through the existing `rebindUseCases` (posted to
main — a bind inside the LiveData dispatch would re-enter the observer
mid-transition), registers the availability-callback wait for REMOVED
(API 28+ Executor variant, Handler variant below), and resets the attempt
counter on an observed OPEN. The verdict rides the published error as
`CameraState.Error(message, recovery)` — the status wire's
`cameraStateName` (the data-class toString) gains exactly the
`recovery=…` suffix, so "will self-heal" is distinguishable from "reboot
required" without string-matching (wave 3 consumes it); errors raised
outside the taxonomy path carry a null verdict and render unchanged.

### Stream State Journal
**`streaming/StreamStateJournal.kt`** — the persisted record of which
outputs the user last left intentionally running (atomic-write JSON in
`filesDir/streaming/stream_state.json`), and the single source of *intent*
for the recovery tiers: `State.userStopped` records the user's swipe-kill
(`StreamingService.onTaskRemoved` — record only; stock Android keeps the
service through a swipe, but an OEM kill follows and nothing may resurrect
a stream the user explicitly killed). The flag's lifetime rule: it blocks
exactly one boot (`BootResumePolicy.decide` returns NONE for it and the
boot receiver spends it with `clearUserStopped` after reading) and is
cleared the moment any output goes live again (`recordLiveOutputs` — the
next explicit start supersedes the kill intent, which is why a stop
transition preserves rather than erases it). It can never block resume
forever and never gates a manual request (the tile's `tileStart` ignores
it). Wave 2's WatchdogAlarmPolicy reads the same flag for its
stand-down decision. `State.fsiResumePrompted` is the same flag family for
the FSI Resume Prompt but deliberately NOT the same lifetime rule: set when
that prompt posts, it is preserved through every `recordLiveOutputs`
transition and cleared only when the camera is observed open again
(`clearFsiResumePrompted`, driven by the writer's camera-access collector)
— a relaunched output goes live while its camera bind is policy-denied, and
the marker clearing on that liveness spent the once-per-death debounce on
exactly the denied bind the prompt exists to recover. The writer
(`StreamStateJournalWriter`) observes the Output Set's per-output liveness
inventory (`StreamingManager.outputActiveStates`, keyed by `OutputId`) and
persists through `recordLiveOutputs` so the user-stopped flag's clearing
lives in exactly one method; the prompted marker's clearing lives in the
writer's observed-access collector, beside it.

**The push outputs (issue #41).** `State` carries RTMP, WHIP and SRT beside
web/RTSP (`rtmp`/`whip`/`srt`), because the journal is the one record that
a push output was live: a push output's enable only arms it (`PushOutput`
defaults disabled, and SRT/WHIP never resume on enable), unlike web/RTSP,
whose persisted enables the relaunch verdict keys on. `pushLive` names the
recorded-live push outputs and `anyOutputLive` is the OR over all five;
`anyLive` stays web/RTSP — the terms the Toggle kinds and `tileStart`
judge. The QS tile's own tap branch keys on the same pair
(`OutputSet.isToggleLive`, through `StreamingManager.isToggleStreaming`):
a push-only session is not toggle-live, so the tap runs the manual start
beside the running push instead of stopping everything (TC-41-REG-16). A push-only record decides NONE on both verdict entries (no Toggle
kind was live — never a fall-through to RTSP) and is restored by
`pushToRestore` alone, under the boot variant's resume setting
(`bootPushToRestore`); both honor `userStopped`. `executePush` then runs
each restored output through the Toggle's push ladder (Stream Toggle) in
`OutputId.PUSH` order, and a refused or rolled-back push stands alone —
the next one still goes up. The restore's precondition is the Settings
Applier's `applyPushSettingsNow`, landed while nothing is live and read
from the store's disk twins like every resume read (Store Hydration). The
soft restart re-arms the same way inside one process: its `stopServer` step
notes the live push outputs (`StreamingManager.livePushOutputs`) and its
`startServer` step runs them back through the push ladder, ahead of the
ladder's nothing-live check. `cameraBearing` is true for a push-only record
too — a push output binds the camera through the session like the others.

**The restart hold.** An in-app restart (the dashboard's App-Restart) used
to lose every push output: the quit ladder took the outputs down, the
writer recorded the all-off transition, and the relaunch landed on a
journal that said nothing was live. `hold()` freezes the record for the
rest of the process — called once the relaunch is registered, never
released — so what the relaunch reads is the record as the user left it.
Web/RTSP never noticed the loss because their relaunch verdict reads the
persisted enables, not the journal.

**The soft restart's hold.** The soft restart ladder
(`StreamingSession.softRestart`) is a restart too: its stop step darkens
every output on the way to the start step that runs them back up, and
recorded plainly that is the same all-off transition. The process is
meant to survive it, so this hold is scoped: `holdAcross(ladder)` stands
over the ladder alone and is released however the ladder ends — the
user's later stops go on being recorded — and the record it leaves
standing is the one the ladder began on. Both entries run the ladder
through it (`MainApplication.runSoftRestartLadder`): the heartbeat's
SOFT_RESTART tier and the dashboard's `?mode=soft` route. The steps
re-arm the pushes in-process, but a process that dies inside the ladder,
or a failed ladder that escalates to the relaunch tier, lands the resume
on the journal alone.

### Boot Receiver Gate
**`streaming/BootReceiverGate.kt`** — the one writer of the manifest-
registered `BootCompletedReceiver`'s component state (issue #29). The
manifest declares the receiver **disabled**: a manifest-enabled receiver
made `BOOT_COMPLETED` launch this process on every reboot, whose
`MainApplication.onCreate` → Settings Applier → `ensureServerRunning`
brought the web interface up with no opt-in and no way to turn it off.
With the setting off (the default) Android never starts LensCast at
boot — no background process, no web interface; the app starts only when
the user opens it. With the setting on, the applier lands
`COMPONENT_ENABLED_STATE_ENABLED` and boot behaves as before: the process
starts, the web server comes up, and `BootResumePolicy` resumes the
journal's outputs. The gate lands explicit states only (never `DEFAULT`,
which defers to the manifest), reads back before writing so a matching
state costs no PackageManager write, and always passes `DONT_KILL_APP` so
a toggle never tears down a live session. `isEnabled` trusts only the
explicit `ENABLED` state — `DEFAULT` resolves to the manifest's disabled.
Two tests pin it: the Robolectric pass (`BootReceiverGateTest`) the
manifest default and the state round trips through the framework's own
component store, the JVM pass (`BootReceiverGateProtocolTest`) the
read-back guard and the flags.

### Crash Relaunch Handler
**`MainApplication.kt` + `core/CrashRelaunchPolicy.kt` +
`core/CrashMarkerJournal.kt`** — the crash-triggered deterministic relaunch
(blueprint P0 item 1, ACRA `ReportExecutor`'s shape): the default
uncaught-exception handler installed first thing in `onCreate` persists the
crash marker, arms `AppRelaunch` (the existing restart alarm, now with a
`delayMs` parameter — the schedule-before-the-process-dies ordering the
dashboard restart already uses), then CHAINS to the previous handler so the
platform still records the crash — the handler's own work can never
suppress the chain. The loop guard is the pure `CrashRelaunchPolicy`: a
crash after 5 minutes (`CLEAN_UPTIME_WINDOW_MS`) of process uptime starts a
fresh series; a crash inside the window increments the persisted counter;
one fresh crash arms at the 2-second restart delay, loop crashes 2..3 arm
at the doubled `relaunchDelayMs` (the watchdog's own backoff rhythm), and
past `MAX_CONSECUTIVE_CRASHES` (3) the verdict is GIVE_UP — sticky-only
(blueprint resolved tension 1 keeps `START_STICKY` as the zero-grant
fallback), until clean uptime or the app-start reset (a process start that
survives the window zeroes the counter — `initializeCrashLoopReset`, whose
coroutine's own survival IS the proof) or a manual `CrashMarkerJournal.reset`
for the telemetry surface. The counter lives in `filesDir/crash/crash_marker.json`
(the Stream State Journal shape: atomic write, corrupt-falls-back-to-zero);
`State.gaveUp` is derived from the counter, so the give-up fact for
`GET /api/system` (wave 3) has one source of truth.

### Alarm Heartbeat
**`core/HeartbeatController.kt` + `core/WatchdogAlarmPolicy.kt` +
`streaming/HeartbeatReceiver.kt`** — the out-of-process liveness tier
(blueprint P0 item 3, self-healing §3): a 15-minute (`INTERVAL_MS` — the
doze floor, the largest interval that still promises doze delivery, 4/hour
inside the ~7/hour while-idle budget) allow-while-idle alarm, one-shot and
re-armed at each fire by the receiver. Exactness re-evaluates per arm:
`setExactAndAllowWhileIdle` only when the exact grant is held
(`canScheduleExactAlarms()` on API 31+, unconditional below — the
AppRelaunch precedent), plain `setAndAllowWhileIdle` otherwise (no
permission, still doze-delivered; honestly documented: without the grant or
the battery allowlist an inexact fire into a dead process may fail the FGS
start — caught in the receiver, sticky restart remains the fallback). The
alarm targets the manifest-registered HeartbeatReceiver (never a listener
alarm), which re-arms FIRST and then `startForegroundService`s the runtime
service with `ACTION_HEARTBEAT` — the start recreates a dead process, and
the service lands the server-only promotion before delegating to the
controller. Arming rides wave 1's server seam: the same
`isServerRunning` flow Server Watchdog Arming bridges, grace-windowed on
the stop leg (a pending disarm re-reads the flow at fire time, so a
restart bounce can never drop the cadence), and there is deliberately no
session-scope arming. The verdict is the pure `WatchdogAlarmPolicy`, one
escalation per consecutive miss over an ordered tier enum — SOFT
(`StreamingSession.recover(SOFT)`) → MEDIUM (`recover(MEDIUM)`) → RELAUNCH
(the quit ladder + `AppRelaunch`, the top tier that holds until the miss
budget, then STAND_DOWN); wave 4's soft-restart tier inserts between MEDIUM
and RELAUNCH with no decision-logic change (RELAUNCH stays the last entry,
pinned by test), and the journal's user-stopped flag stands down at every
miss count. The health verdict is wave 1's seam reused:
`StreamWatchdog.evaluateOnce` (the monitor loop's snapshot, loopback probe
included, deliberately side-effect-free so a heartbeat read cannot mask the
loop's stall baselines). `HeartbeatState` (armed, misses, last verdict) is
the wave 3 telemetry surface.

### Battery Quality Policy
**`core/BatteryQualityPolicy.kt`** — the pure battery→quality ladder:
`resolve(level, isPowerSave, isCharging, inDoze)` returns the
`BatteryOptimizationResult` (a suggested JPEG-quality **ceiling** +
user-facing message) with charging beating doze beating low battery.
The two unconstrained tiers (charging, normal operation) report
`JPEG_QUALITY_MAX` — no reduction — so the ladder never rewinds a user
setting the constrained tiers would allow. `PowerManager` keeps the
receivers, wake lock, and battery reads and delegates; the thresholds and
tier qualities live here as named constants — this ladder's own knowledge,
not cross-module config — locked by test.

### Foreground Notifications
**`core/ForegroundNotifications.kt`** — the one foreground-notification
registry: named, distinct IDs (recording 1001, runtime service 1002 for both
server and streaming modes, update 1003, interval capture 1004 — the interval
worker's old private 1002 collided with streaming's), the localized message builders
(`streamingMessage`, `surveillanceMessage`, `serverMessage`,
`intervalCaptureMessage` — resource-resolved from the caller's Context,
never baked-in copy), and the promotion variants — camera and
connected-device `Service.startForeground` paths (microphone only when the
permission is actually held) plus the camera-typed WorkManager
`ForegroundInfo` builder. StreamingService, RecordingService,
IntervalCaptureWorker, and UpdateNotifier reference the registry; no private
ID constant survives, so a new foreground owner cannot silently collide.
The recording slot (1001) is also posted *plainly* — no `startForeground` —
by the Hosted Recording Backend, whose take runs inside the host's promotion.

### Interval Capture Policy
**`capture/IntervalCapturePolicy.kt`** — the pure interval-capture policy:
bounds (1–3600s), tick validation, first-vs-next delays, completion,
flash mapping, progress data, the bounded retry verdict
(`retryVerdict(attempt, cause)` — at most `MAX_CAPTURE_ATTEMPTS` tries per
tick, then the tick is skipped and the series continues), and WorkManager
status snapshots. The Scheduler only enqueues (with the linear backoff
criteria) and the Worker only executes ticks; the Web API handler passes
requests through untouched because the Scheduler clamps through the policy.
The 3600s ceiling now covers the app screen too (it previously clamped only
the Web API path).

### Stream Quality Policy
**`streaming/StreamQualityPolicy.kt`** — the single quality-resolution
order for the frame path: the user's persisted JPEG quality is the base,
the battery ladder clamps it (a ceiling, never a replacement — its 30s
poll must not rewind the setting), thermal clamps the result, and the
network ladder scales it, one `resolve()` per push. Thermal's NORMAL tier
is no ceiling (`JPEG_QUALITY_MAX`); only the throttled tiers cap. The
sensor seams (`ThermalAdjustmentSource`, `NetworkAdjustmentSource`) are
implemented by the Thermal Monitor and the Adaptive Bitrate Controller in
production and by fakes in tests; the Frame Pipeline takes the policy
instead of the two sensors. Display bandwidth stays 0-while-idle while the
adaptation ladder keeps its default-aware view — the split is documented
and locked by test.

### Connectivity Monitor
**`core/ConnectivityMonitor.kt`** — a single network callback tracks Wi-Fi
and Ethernet independently. The camera banner uses `isLanConnected`.
Wi-Fi automations still read `isWifiConnected`. At upload time BackupWorker
reads one disk settings document. Restricted uploads use the network
selected by `NetworkUtils.activeLanNetwork` for every request, including
WebDAV directory creation. A lost route causes a retry. The existing `backupWifiOnly` key permits
Wi-Fi and Ethernet and rejects cellular. Expedited tamper uploads retain
their explicit bypass.

### Keyguard Monitor
**`core/KeyguardMonitor.kt`** — app-scoped observer of the device's keyguard
state, the locked-mount story's state source. Exposes `isKeyguardLocked: StateFlow`
and an `unlockEvents` cue (ACTION_USER_PRESENT — the earliest heal moment, before
the app-visible resume seam). Both directions are tracked: USER_PRESENT clears the
flag, SCREEN_ON/SCREEN_OFF re-read the manager. Decision sites call `refresh()`
before reading — broadcast delivery to a backgrounded process is not a contract
the wake depends on. Callers observe the flow; nobody else touches KeyguardManager.

### Lock Bypass
**`core/LockBypassController.kt`** (+ the pure `core/LockBypassPolicy.kt` and the
over-keyguard shim `streaming/LockBypassActivity.kt`) — the locked-mount camera
wake. The vocabulary: *locked-mount* (a stream started while the device is locked,
so the while-in-use policy denies the camera open and the CAMERA-typed foreground
promotion), the *wake notification* (a high-importance full-screen intent that
launches LockBypassActivity over the keyguard for the few seconds promotion and
bind need — visible is the one legitimate state), and *blocked-by-lock* (the
status-wire flag the session sets when a bind is denied under lock, so preview,
telemetry, and the channel matrix report the truth instead of claiming to be on
air). Two triggers call `requestWake()` — the service's denied-promotion fallback
and the session's denied bind under lock; the pure policy owns the verdict ladder
(keyguard up, POST_NOTIFICATIONS, full-screen-intent permission, the 30 s re-arm
floor) and is JVM-tested; the controller keeps the Android reads, the attempt
bookkeeping, and the posting.

### FSI Resume Prompt
**`core/FsiResumeController.kt`** (+ the pure `core/FsiResumePolicy.kt`) — the
post-death camera bring-up prompt (blueprint P1 item 11, the tier ladder's T6
row): the ONLY unattended path that restores CAMERA after a process death or
reboot, opt-in (`fsi_camera_resume`, default OFF) because it buys visibility by
lighting the screen — a full-screen intent auto-launches over locked/off
screens, directly against AppRelaunch's service-first headless promise, so a
fresh install must never wake its owner's phone unasked. The trigger is the
runtime service's server-only promotion funnel (`startServerForeground` — the
relaunch alarm, the sticky restart, and the heartbeat all land there), and the
decision is pure: `FsiResumePolicy.decide(opt-in flag, journal-says-was-live,
user-stopped, camera-held, already-prompted, FSI-granted)` returns
POST_FULL_SCREEN (FSI granted — the off-Play default on 14+),
POST_TAP_FALLBACK (Play-revoked: the same notification as a high-priority
heads-up whose content tap still lands the visible start — a notification
interaction is a documented while-in-use exemption), or a SUPPRESS reason.
The camera-held input is ACTUAL camera access (`CameraService`'s
`cameraAccessObservedOpen` — claimed Ready AND observed open), never
session liveness: a relaunched output is live while its bind is
policy-denied, and keying on liveness suppressed the prompt for exactly
the deaths in progress. The debounce is the Stream State Journal's
`fsiResumePrompted` marker: set when the prompt posts, cleared only when
the camera is observed open again (the journal writer's camera-access
collector, `clearFsiResumePrompted` — not `recordLiveOutputs`) or at the
next death event's own landing (the relaunch/sticky branch clears it
before evaluating, so a previous death whose recovery never came cannot
mute the new death's prompt), so the heartbeat's 15-minute landings can
never re-prompt the same death event, a failed recovery stays honestly
silent within its episode, and a recovery that lands without any later
evaluation still resets the marker.
The notification targets LockBypassActivity with `EXTRA_FSI_RESUME`: the shim
starts the journal-recorded outputs through the Stream Toggle ladder
(`BootResumePolicy.execute` over `tileStart` — a prompt tap is a manual
request exactly like the tile's) *while visible*, then its existing readiness
watch dismisses it; teardown rides the shim's dismissal epilogue and
MainActivity's resume. Settings flow through the applier's dedicated
single-flow rule (`onSettingApplied`) so the fresh-process landings never
race DataStore's first read.

### Stream Defaults
**`core/StreamDefaults.kt`** — the single home for stream configuration
defaults *and* validation bounds (ports, JPEG quality, fps, audio config,
watchdog limits, video bitrate, RTSP fps ceiling), including the boolean/
string setting defaults (`RTSP_BASIC_AUTH_COMPAT_DEFAULT`,
`WATCHDOG_ENABLED_DEFAULT`, `MJPEG_STALE_REAP_ENABLED_DEFAULT`,
`RTSP_INPUT_FORMAT_AUTO`) that both the wire DTO and the store descriptor
name, so a default is declared once and never re-typed on either side (see
Settings Store). The store, manager,
encoders, Web API DTOs, and quality monitors all reference it; default
literals and (min,max) bounds are never re-copied. `OverlaySettings.DEFAULT` /
`MaskingZone.DEFAULT` play the same role for overlay and masking fallbacks,
and the `CameraSettings` companion holds the camera-side bounds (exposure,
ISO span, zoom, color temperature, frame rate) plus
`effectiveZoomRange(deviceMaxZoom)` — the one clamp where the device's live
zoom ceiling meets the persistence ceiling, so pinch and settings re-apply
agree; the device's live ranges from CameraService always win at apply time.

### Port Draft Policy
**`settings/PortDraftPolicy.kt`** + **`settings/PortTextField.kt`** — the
typed port-entry ladder the streaming (web) and RTSP port fields in
`AppSettingsScreen` share verbatim, replacing their two inline copies so
they can never diverge again. The policy owns only the draft mechanics —
the bounds stay the caller's (`StreamDefaults.WEB_PORT_*` /
`RTSP_PORT_*`): an accept-filter (at most five digits, `Char.isDigit`,
empty passes as a mid-edit state; a rejected keystroke leaves the draft
untouched), a parse+range `Verdict` (`Valid` live-applies on every
accepted keystroke; `Empty` applies nothing and never errors; any other
non-empty draft — including a typed prefix like "8" still heading for a
valid port — paints the error state), and the external-sync verdict. Sync
overwrites the draft only when it does not already parse to the external
port (`draft.toIntOrNull() != externalPort`, the range deliberately not
consulted): a draft equal to the external value — leading zeros and all
("08080" against 8080) — is left alone, while a differing draft (typed
prefix, empty field) yields. `PortTextField` is the composable half: the
draft seeded from the current port beside a slider's range (a slider
cannot express 8080/8554 precisely), folded back on external change,
live-applying every valid value, with the range-error text formatted from
the caller's bounds. Pinned by `PortDraftPolicyTest`.

### Jpeg Downscaler
**`core/JpegDownscaler.kt`** — the one JPEG downscale ladder behind every
consumer that re-encodes a JPEG smaller: decode at the largest power-of-two
sample still reaching the target, encode, and — while the caller's size gate
fails — halve the decode and retry, so a busy frame ships a smaller image
instead of no image; null on missing or undecodable input. Consumers: the
detection-event snapshot encoder (the 40,000-character webhook/log cap —
a stream frame, or an event's auto-photo standing in as its snapshot) and
the gallery photo thumbnails (512 px); where the input is a saved file,
both go in through `capture/CaptureThumbnailReader` (see Capture Thumbnail
Reader).

### Stream Auth Crypto
**`core/StreamAuthCrypto.kt`** — the single home for the stream-auth
primitives: `md5Hex`, `constantTimeEquals`, `RTSP_DIGEST_REALM`, and the
password crypto — PBKDF2-SHA256 `hashPassword`/`verifyPassword` (with the
legacy bare-SHA-256 migration branch), `computeRtspDigestHa1`, all over
`java.util.Base64` so the security path is JVM-tested. `StreamAuthSettings`
is a plain value type; the Settings ViewModel hashes at save, the Web Auth
Gate verifies at login, and the RTSP server's `RtspSessionAuthorizer`
verifies Digest/Basic through the same symbols — one literal, no drift.

### Mic Access
**`core/MicAccess.kt`** — the one adapter for microphone availability:
`isGranted(context)` plus the shared warn-and-degrade policy. Every module
that wants audio but can't get it (CameraViewModel, CaptureViewModel,
RecordingService, AudioStreamingManager) asks here instead of hand-rolling
`checkSelfPermission` and re-copying the toast text. Stream/record starts
refresh their permission state and then consult the pure
`startDecision(featureEnabled, granted, label)` — Proceed, or
`Degrade(warning)` with the shared message. Nothing prompts for the
microphone on its own any more: the retired `shouldAutoRequest` ask-once
(the mic dialog the camera screen fired once the camera was ready) is gone,
and the ask is the user's tap — the first-run guide's optional checklist,
Setup & permissions (see Setup Status), or the camera screen's talkback
hold, the one point-of-use ask. The consult rides one
`core/MicGate` adapter (refresh-then-consult plus the one toast sink) shared
by CameraViewModel, CaptureViewModel, and the Stream Toggle's pre-start hook —
one implementation of "refresh, decide, warn-and-degrade", one wording home.

### Gallery Pager Math
**`gallery/GalleryPagerMath.kt`** — the media viewer pager's math as pure
functions: `indexAfterDelete(currentIndex, sizeAfterDelete)` → the next
page, the previous page at the end of the list, or null (pop back);
`initialIndexFor(items, mediaId)` for opening on a tapped item; and
`viewerResyncTarget(items, mediaId, currentPage)` — the single resync
verdict (known id pins its index, unknown id falls back to the
indexAfterDelete neighbor rather than 0, empty list pops) that folds
initial placement, list-shrink clamping, and the post-delete landing into
one tested answer. The choreography *around* that effect — the placed
one-shot, jump-vs-animate, pop-when-empty — is `gallery/ViewerSync.kt`, a
pure state machine (`reduce` → JumpTo / AnimateTo / Pop) that NavigationGraph
executes effect-by-effect; the delete-while-paging transitions are
JVM-tested, not composable-embedded.

### Viewer Zoom Policy
**`gallery/ViewerZoomPolicy.kt`** — the media viewer's gesture policy, pure:
double-tap zoom-in/reset verdict (1.2f threshold, 2.5f target), pinch scale
clamped to 1..5, pan clamped to half the scaled overflow per axis, center
pin at fit scale — the PreviewGestures twin. MediaViewerScreen normalizes
the gesture and delegates.

### App Json
**`core/AppJson.kt`** — the one Moshi instance (KotlinJsonAdapterFactory)
behind every JSON serializer: the web DTO layer, CaptureHistoryStore's
persistence, the RecordingController intent shuttle, and UpdateChecker. No
private Moshi stacks left to drift.

### JSON String Escaping
**`core/JsonStringEscaping.kt`** — the one `escapeJsonString(value)`: quotes,
backslashes, and every control character become their `\uXXXX` (or short)
escape, so a value interpolated into a hand-built JSON string can never
break out of the string it lives in. It returns the escaped contents
WITHOUT the surrounding quotes — callers add those (`HttpResult.jsonError`,
whose internal `escapeJsonString` delegates here, and the `PushEncryption`
claims builder, the two former homes of this rule). No other hand-rolled
escaper survives.

### Network Adaptation Policy
**`core/NetworkAdaptationPolicy.kt`** — the pure network ladders the monitor
renders: threshold→level, level→quality factor, level→fps factor, and the
display rule (measured throughput, 0 while idle, default-aware for
adaptation) stated once. `NetworkQualityMonitor` keeps the sampling and
bookkeeping and delegates — the display-vs-adaptation split is one locked
implementation, not copy-paste.

### Release Versioning
**`scripts/release/versions.py`** — shared by the stable and beta workflows.
The last stable tag's Gradle `versionCode` literal is the x86_64 code L.
Each new stable advances L by 100, independent of its semantic version.
Beta n ends at L + 3n and keeps the previous stable's literals for F-Droid.
Both channels assign the two preceding codes to armeabi-v7a and arm64-v8a.
The highest beta code must stay below the next stable's lowest code,
so 32 betas fit. `scripts/release/test_versions.py` checks the workflows'
version outputs against a temporary Git history.

### Update Policy
**`update/UpdatePolicy.kt`** — the pure update-check decisions: version
`normalize`, `isNewer` (numeric core with SemVer-style pre-release
precedence: `0.2.3-beta.1` > `0.2.2`, stable `0.2.3` > its own beta), 24h
`shouldAutoCheck` gate, `shouldNotify` dismissal check,
`shouldNotifyAfterCheck(result, dismissedVersion)` — the one verdict on
notify/saveLastCheck that both the startup auto-check and the manual
ViewModel check consume — `selectRelease` (the highest-versioned release,
skipping GitHub pre-releases unless the beta opt-in is on), and
`selectApkAsset` (the APK for the device's best supported ABI, else the
universal APK, else any APK), the release-asset ladder the network checker
delegates to. The checker's 403 path produces the real
`UpdateCheckResult.RateLimited` (silent, like Error); no caller re-types
the outcome choreography.

### Update Check Pipeline
**`update/UpdateCheckPipeline.kt`** — the check choreography the policy
decides for: check → `shouldNotifyAfterCheck` → conditionally persist the
last-check time → notify, with constructor-injected checker/store/notifier so
the whole ladder is JVM-tested. Both callers — the startup auto-check
(MainApplication keeps only the delay + `shouldAutoCheck` gate) and the
settings-screen ViewModel — run the one pipeline instead of hand-rolling
divergent copies.

### Update Http
**`update/UpdateHttp.kt`** — the update stack's transport seam:
`mapCheckOutcome(statusCode, errorBody, parsed)` is the pure HTTP-outcome →
`UpdateCheckResult` mapping (403 → RateLimited, other non-200 → Error,
200-without-parse → Error), so the GitHub rate-limit path — the most likely
real-world failure — is JVM-tested without a socket; `openConnection` /
`applyDefaults` are the one connection factory (LensCast User-Agent,
redirects, caller timeouts) that both the checker and the downloader build
on, so the connection config cannot drift between them.

### Overlay Layout Policy
**`streaming/OverlayLayoutPolicy.kt`** — the pure overlay/masking math:
`zoneToPixels` clipping, pixelate/blur downscale sizes, hex color parsing,
the overlay line selection (`buildOverlayLines` — timestamp, branding,
status, illuminance, and the overlay-side viewer pluralization), and the text-overlay
position rect (`computeOverlayPosition` over the named
`OVERLAY_MARGIN_PX`), plus `REFERENCE_WIDTH` — the width both outputs scale
font sizes against, so identical settings render proportionally identical
text on the MJPEG canvas and the encoded frames.
`StreamOverlayRenderer` keeps the Bitmap/Canvas adapter work
(`renderTextOverlayBitmap` rasterizes the overlay box standalone — the one
styling source the MJPEG canvas draws and the encoded path converts) and
delegates every number — and every line decision — to the policy, so the
privacy-critical rect math and the overlay text are JVM-tested without a
device.

### Encoded Overlay Compositor
**`streaming/EncodedOverlayCompositor.kt`** — the encoded path's twin of the
MJPEG overlay pass: blends the configured overlay lines into the NV21 frames
`EncodedStreamHub` feeds its encoders, so RTSP (and every output riding the
shared encode) shows the same timestamp/branding/custom text the web stream
does. The cost split keeps the frame path cheap: rasterization and ARGB→
YUVA conversion (BT.601 studio swing, `YuvConverter.argbToYuvaStrip`) run
only when the rendered content can have changed — a new timestamp second, a
settings swap, a different encode size (the MJPEG web viewer count is
deliberately NOT rendered on this path); between renders the per-size cached
strip alpha-blends into the frame via the pure
`YuvConverter.blendNv21Overlay`, and a disabled overlay is one volatile
read. The rasterization seam (the shared text-box bitmap in production,
fakes in tests) and the blend math are both JVM-tested; the visual parity
between the two paths is the reason the text-box bitmap is shared.

### Upright Stamped Frame
**`streaming/UprightStampedFrame.kt`** — the one upright-rotate + overlay-stamp
frame prep for the raw-NV21 outputs that bypass the encoded hub: the WHEP tap,
the WHIP publisher, and the detection snapshot fallback (`SnapshotFrameStore`).
`prepare(nv21, width, height, rotation, compositor, nowMs)` rotates via
`YuvConverter.rotateNv21` (90°/270° swap the dimensions), copies exactly when
that rotation aliases the caller's array (every other rotation returns the
input itself), and stamps with `frameShared = false` — sound because the
result is already privately owned, so the caller's shared analysis frame (or
the snapshot store's retained frame, across encodes and settings changes)
stays clean. `nowMs` stays caller-supplied (the wall clock at all three call
sites). Pinned by `UprightStampedFrameTest`.

### Status Snapshot Builder
The streaming block reports the camera’s Sub encoder state and the last
RTSP listener error while enabled and stopped. A successful restart
clears that error.

**`streaming/web/StatusSnapshotBuilder.kt`** — the pure `/api/status`
aggregation: typed `StreamingInputs`/`ThermalInputs`/`BatteryInputs`/
`WatchdogInputs`/`AdaptiveInputs`/`NetworkInputs`/`EncodedStreamInputs`/
`WhepStreamInputs` in,
one `StatusResponseDto` out (adaptive null-when-disabled, connectionQuality
null-when-idle, encodedStream null-while-not-encoding, whepStream
null-while-no-viewer-has-reported — the two measured blocks do not gate
each other — first-client fps, `illuminanceLux` null-while-unsampled next
to the boolean `lightSensorAvailable` — the Light Sensor Monitor's facts,
read at snapshot time, with every served status arming the poller demand
pulse through `onStatusServed`).
`StatusWebHandler` only collects flows and
delegates — the dashboard/API mapping is tested without a manager.

### Light Sensor Monitor
**`camera/LightSensorMonitor.kt`** — the device's one ambient-light
listener, following the Spirit Level Monitor's shape (`SensorManager`,
`TYPE_LIGHT`, availability as a property) with a different lifecycle:
sampling is DEMAND-GATED, because lux chips on many devices light the
screen logic on every sample. Four demand sources — automation
(the master toggle with at least one enabled rule using the illuminance
trigger or condition, set by `MainApplication.initializeLightSensorDemand`
through the pure `AutomationSchedulePolicy.lightSensorDemand` predicate),
the stream overlay (`showIlluminance` while streaming or previewing), the
dashboard gate (one collector owned by `MainApplication` folds the SSE
transport's `onDashboardClientsChanged` count and the per-served-status
poll pulse — see the Light Sensor Policy — into the single flag, so the
SSE callback never races a poller's pulse), and the automation editor
(`setEditorOpen`, driven by `AutomationSource.illuminance`'s collection —
see Screen Source Seams) — any one registers the listener; the last close
unregisters AND resets the published reading to null and the smoother's
state, so a stale lux value never lingers and the next reading is always
a first sample.
Smoothing is delegated wholesale to the Light Sensor Policy (this class
owns no numbers, only gates); events are serialized by the monitor's lock
so a gate flip racing a sensor event cannot interleave state swaps.

### Light Sensor Policy
**`camera/model/LightSensorPolicy.kt`** — the pure smoothing/hysteresis
half of the monitor, JVM-tested with no Android imports: exponential
smoothing (alpha 0.25) over bounded raw floats (0..100000 lux, the
StreamDefaults range the catalogs and the OpenAPI schema pin), then an
integer publish gate that must clear BOTH a relative hysteresis
(`max(1 lux, 1% of the published value)`) and a 400 ms same-direction
debounce before the published integer moves — sensor jitter and brief
flickers around an automation threshold cost one event instead of a
chatter storm. The FIRST reading after a registration is debounced the
same way through `establish`: the opening sample only seeds a candidate
(never published on its own, however plausible it reads), and the level
must hold inside the candidate's hysteresis band for the 400 ms window
before it goes live — a single raw sample reaches neither the overlay,
the status API, nor an automation trigger. The state record
(`smoothedLux`/`publishedLux`/`candidateLux`/`candidateSinceMs`) is
immutable and returned per sample,
so the monitor swaps it atomically and the whole pipeline is a fold. The
same object also owns the dashboard gate's pure verdict
(`dashboardDemand`): SSE client count > 0, or a plain `GET /api/status`
served within `STATUS_PULSE_TTL_MS` (15 s) — every served status re-arms
the window (`StatusWebHandler.get` → `onStatusServed`, stamped on the
monotonic `SystemClock.elapsedRealtime`), so a poll cadence
faster than the TTL reads live lux while a slower one reads null between
windows; the expiry loop lives in `MainApplication`'s collector, the one
writer the monitor's flag has.

### Quiet Hours Policy
**`capture/QuietHoursPolicy.kt`** — the pure quiet-hours verdict for local
detection alerts: when the persisted window is enabled, the Detection
Coordinator holds the heads-up notification for events inside it (the same
midnight-wrapping minute-of-day semantics the arm schedule uses). Webhook,
MQTT, recordings, and the event log are untouched — quiet hours silence the
phone, not the integrations. The `notify` action only lands in the event log
when a notification actually posted, so a quiet-held alert reads honestly.
The dashboard's test alert is deliberately exempt — it exists to verify the
notification sink, so it posts even inside the window.

### Adaptive Noise Floor
**`capture/SoundDetectionPolicy.kt` (`AdaptiveNoiseFloor`)** — the optional
sound-trigger ladder: a slow asymmetric EMA of the measured RMS (rises at
α=0.15, falls at α=0.02) and `effectiveThreshold` = max(user threshold,
floor + 10%). A constant ambient neither masks real events nor trips the
detector on its own; the slow fall keeps a sustained loud event from walking
the floor up to self-suppression within its own duration, and the first
sample anchors the floor outright (ramping from zero would trip the detector
on any ambient louder than the user threshold while the floor converges).
The toggle is persisted as `sound_adaptive_noise_floor` and
applied by the Settings Applier alongside the threshold and the sound
cooldown (motion and sound carry their own persisted cooldown settings).

### Recording Session Index
**`capture/model/RecordingSessionIndex.kt`** — the pure grouping/classification
behind GET `GET /api/recordings/sessions?day=YYYY-MM-DD`: the video captures
whose span intersects the requested local day as NVR timeline sessions —
a segment that started yesterday and runs past midnight carries in (the
client clips the drawing), where before only captures *starting* that day
counted. Ends are exact for verified playback spans (origin + measured
duration, see Recording Playback Timing) and inferred otherwise (persisted
duration → next capture's span start, capped → 60 s fallback); the bar
starts at the playback origin when the capture carries one, never at the
save-finish timestamp. Triggers ride the persisted provenance stamp when
known and reconstruct from the persisted detection events otherwise —
`motion`/`sound` when an event overlaps the capture window (small lead
tolerance), `manual` otherwise. The handler
(`streaming/web/RecordingSessionsWebHandler`) only joins
CaptureHistoryStore + DetectionEventStore and serializes; day parsing
degrades a missing/invalid `day` to today. The response additively carries
the day's half-open bounds and zone id (`dayStartMs`/`dayEndMs`/`zoneId` —
23/25 h across a DST change, so clients draw on the camera's clock) and the
day's resolved markers (see Recording Marker Resolver); each session
additively carries `playbackStartMs`/`hasAudio`/`timingQuality`. All
additions are optional on the wire, so older clients read `[sessions]`
alone. JVM-tested; contract-pinned by `web/contract/recording-sessions.json`.

### Recording Playback Timing
**`capture/model/RecordingPlaybackTiming.kt`** — the pure estimate behind a
finished recording's playback origin (issue #50): which wall-clock instant
the file's first frame belongs to, the measured duration paired with it,
and whether that mapping can be trusted (`verified`/`approx`). The shared
Recording Take Session samples both clocks (wall + elapsed realtime) at the
CameraX Start event and again at Finalize — before any encrypted-promotion
IO can stretch the span — and passes the recorder's
`getRecordedDurationNanos()` through; the policy folds them so the
arithmetic is JVM-tested instead of spread through the finalize ladder.
`verified` requires an origin, a non-zero duration, a wall span matching
the elapsed span (a wall step, stall, or backward jump mid-take breaks
the event→offset mapping), and recorder/elapsed agreement within the
finalize-lag tolerance; any disagreement downgrades to `approx` — the
segment still draws, but no marker resolves a jump into it. The verdict
rides `CaptureHistory.playbackStartMs`/`hasAudio`/`timingQuality`,
preserved across both merge orders, MediaStore refresh, and encrypted
promotion (`CaptureHistoryStore.mergeFields` keeps the first stamp and
never downgrades `verified`); the entry's own `timestamp` stays the
save-finish stamp gallery ordering and retention read. Legacy, adopted,
timelapse, and pre-roll rows carry no origin and keep the approximate
bars. Device-frame accuracy of the Start-event origin remains for the
device study in `docs/research/issue-50.md` to confirm.

### Recording Marker Resolver
**`capture/model/RecordingMarkerResolver.kt`** — the pure mapping from
detection markers to playable footage offsets (issue #50), shared by the
sessions handler and the native timeline review so a jump offered on any
surface means the same thing. Containment is strict over verified spans
only (`RecordingSessionIndex.isReliableSpan`: stamped origin + measured
duration + `verified` timing): `start <= event < end`, offset
`eventMs - playbackStartMs`, the later file winning a shared boundary
instant. Time-lapse spans are excluded (not real-time footage), and the
trigger-attribution tolerance is deliberately not borrowed — it names who
started a clip, never a jump target. Exactly one containing span resolves
`ready` with media id + offset; none (a gap, an approximate/legacy span,
deleted media — coverage links are recomputed from the capture history at
read time, never stored) resolves `unresolved`; overlapping verified
spans resolve `ambiguous`. Only `ready` carries a target; every marker
stays visible regardless.

### Retained Marker Index
**`capture/RetainedMarkerIndex.kt`** — the compact marker history behind
the day timeline (`filesDir/detection_markers.json`, atomic writes, one
lock): snapshot-free rows keyed by event id (kind, detection instant,
labels, event duration) kept apart from the snapshot-heavy event log,
whose 200-row cap across all days covers only ~3 h 20 min at one event a
minute. [DetectionEventStore] mirrors every recorded/updated event into
it (closing labels/duration refresh the same row) and reconciles on open
from whatever the log still holds; explicit event deletes and clears
remove rows from both stores and the shared `eventRetentionDays` window
prunes both — but the log's automatic cap eviction deliberately does not
reach the index, which keeps its own `MAX_MARKERS` (5,000) bound, oldest
dropping first. Past the bound the sessions route answers
`markersTruncated` instead of pretending the day is complete. No backfill
exists for events the log already evicted before the index existed.

### Recording Timeline Review
**`gallery/RecordingTimeline.kt` + `RecordingTimelineViewModel.kt` +
`RecordingTimelineScreen.kt`** — the native day-timeline review (issue
#50): one camera day's sessions on the camera-returned day interval,
detection markers on the same scale, kind/label chips over the markers,
and a tap that opens the ORIGINAL recording at the marker's exact offset.
`RecordingTimelinePolicy` is the pure verdict core: only a `ready`
marker with media id + non-negative offset may seek (`unresolved`/
`ambiguous` stay listed without a jump), the playback clock is
`origin + player position` from the same mapping, and `verified` needs a
measured `playbackStartMs` with the `verified` timing verdict. The
parser is UI-side and tolerant (all #50 fields optional) so an older
camera degrades to browse-only bars. Loading rides `GallerySource.loadTimeline`:
locally the composed `RecordingSessionsWebHandler.sessions(day)` answer
(wired in MainApplication, one resolver with the web route), remotely the
typed `LenscastApiClient.recordingsSessions` read mapped onto the same
models. A truncated retained marker history surfaces as an incomplete-day
note, never as missing coverage.
The viewer plumbing is the source `video(item, modifier, seekOffsetMs,
onPositionMs)` overload (local ExoPlayer + remote `RemoteVideoPlayer`
both seek with `SeekParameters.EXACT` once READY and report position);
the route carries seek/origin/verified/audio only on timeline opens, so
plain gallery opens keep their pre-#50 route and start position.

### Eco Idle Policy
**`core/EcoIdlePolicy.kt`** — the pure decision core behind the eco idle-fps
mode (`ecoIdleFpsEnabled`, default off): when the toggle is on, the device is
off charger, no stream consumer is connected (MJPEG/TS/RTSP/WS clients, HLS
fetches, RTMP push), and thermal is NORMAL, the effective frame rate drops to
`StreamDefaults.ECO_IDLE_FPS` and live-audio encoding pauses; any consumer,
charger, or thermal event restores the full rate immediately. Priority is
explicit — eco applies only while thermal is NORMAL, so the ladders never
stack. Anti-thrash: the idle conditions must hold `IDLE_STABLE_MS` before the
first drop and a `RESTORE_COOLDOWN_MS` window after each restore blocks the
next one. StreamingManager hosts the poll loop and applied side effects
(frame-rate fan-out re-applied over the remembered user rate, audio refresh);
verdicts are JVM-tested.

### Detection Stats Policy
**`capture/DetectionStatsPolicy.kt`** — the pure aggregation behind GET
`/api/detection/stats`: per-type counts over the 24 h / 7 d / all-time
windows, a seven-day per-UTC-day series (zero days included, oldest first),
and the top zone/ML labels, summed from the Detection Stats Store's snapshot
— never from the event log, whose retention and size cap do not reach the
statistics. Counts are kept per UTC clock hour, so a window is a sum of whole
hours back to the hour holding its boundary: it covers at least its own
length, never less (the far edge may carry up to one hour more). The same
pass prunes (`retentionDays`, 0 = keep forever) and folds hours older than
`HOUR_TIER_DAYS` — one more than the widest window, so a fold can never take
an hour the 7 d window still sums — onto their day; it answers null when
there was nothing to do, so a quiet store skips its rewrite. Caller-supplied
clock, JVM-tested; the handler (`DetectionEventsWebHandler.stats`) only maps
to the DTO. The event log's
`limit`-style read gained a `type` filter at the same time
(`GET /api/detection/events?type=` and the export route, with the feed's
`total` counting the filtered set; the name decodes through
`EventKind.fromWireNameOrNull` — an unknown `type` answers with the
handler-error payload, never a silently empty feed), and `GET
/api/detection/events/export` downloads the log as RFC-4180 CSV (default) or
a bare JSON array — snapshots deliberately omitted; the CSV's
`clipFileName` cell lists every clip of the event, a motion session's
segments joined by `; `, where the JSON carries them as `clips`. The export
honours the list read's full filter (see Detection Event Log), validates
`format` strictly (garbage no longer silently downloads as CSV), sets its
own `Content-Disposition` filename, and appends the diagnostics columns
(`value`, gate fields, label scores, motion cells, photo/clip ids,
acknowledged stamp) after the nine historical ones. CSV cells that begin
with a formula trigger (`=`, `+`, `-`, `@`, TAB) carry an apostrophe guard,
so a user-authored zone or label like `=SUM(A1)` never executes as a
formula when the export opens in a spreadsheet app.
The same route carries the motion pipeline's own counters in a `motion`
block (`MotionCounters` — see Motion Diagnostics): episodes, the gate's
three outcomes, sessions and re-baselines since the app process started.
They are not derived from the event log — they count what never became an
event — so the handler takes them from a caller-supplied read (the stack
builder hands it the coordinator's atomics) rather than from the policy,
and omits the block when there is none to give.

### Detection Stats Store
**`capture/DetectionStatsStore.kt`** — the lifetime detection statistics
(issue #42: the counts were summed from the event log's default 50-event
page, so the card could never say more than 50). A file-backed store
(`filesDir/detection_stats.json`, atomic writes, one lock) holding a
`DetectionStatsSnapshot` of two tiers: `hours`, the counts per UTC clock
hour (`yyyy-MM-dd'T'HH`) kept exact for `DetectionStatsPolicy.HOUR_TIER_DAYS`
days, and `days`, everything older folded onto its UTC day. The zero-padded
keys order chronologically as plain strings, which is what both the windows
and the housekeeping rely on.

- **Counting** — `record(event)` adds one to its type, each of its zones and
  each of its ML labels, in the clock hour it fired in. Nothing else counts:
  the event log's cap and its `eventRetentionDays` do not reach the
  statistics, and a suppressed episode (which never becomes an event) stays
  out of them, in the Suppressed Episode Store instead.
- **Wiring** — the event store depends on the statistics store, never the
  reverse. `DetectionEventStore` hands its whole log to `seed` once on open
  and calls `record` after every persisted event (a failure is logged, never
  fatal: the event is already in the log). Seeding is a no-op once the
  statistics file has been read back, so a store that survived a restart is
  never counted twice, and a reset — which persists the empty snapshot — is
  never undone by the log beside it. That direction also keeps the lazy graph
  free of a cycle: `MainApplication.detectionEventStore` resolves
  `detectionStatsStore` first.
- **Reset** — `DELETE /api/detection/stats` zeroes the snapshot and persists
  it; the event log keeps its events and counting resumes from zero. A
  viewer session is refused by the role gate like any other write.
- **Retention** — `statsRetentionDays` (Settings Store; 0 = forever, the
  default; 0–365 like the other retention windows) ages counts out of both
  tiers on open and after every write. A window narrowed later takes effect
  on the next open or event.
- **The whole-log read** — `DetectionEventStore.allEvents(type)` reads the
  whole log (up to its `MAX_EVENTS` cap) and is what the feed's `total`, the
  export route, and `RecordingSessionsWebHandler` read; `events(limit =
  null)` stays the default page (`DetectionEventLogPolicy.DEFAULT_LIST_LIMIT`),
  never "everything". The dashboard's own feed still shows the newest 200.

The store is JVM-tested against a fixed clock (`DetectionStatsStoreTest`):
seed-once, reset, retention, the fold, and statistics outliving the log's
cap. The dashboard reads the route once per mount and resets through one
factory shared by both skins (`web/src/hooks/useDetectionStats.ts`, the
createAuditLog pattern): the classic card asks through the native confirm,
the next `StatsPanel` through its ConfirmDialog, both hide the verb for a
viewer session, and both refetch after a reset.

### System Info Endpoint
**`streaming/web/SystemWebHandler.kt`** — the read-only GET `/api/system`
triage snapshot: app version, device model/manufacturer, Android
version/SDK, OS and process uptimes, extended battery facts (temperature,
voltage, health off the sticky BATTERY_CHANGED intent; level/charging from
the same PowerManager the status endpoint uses, so the two never disagree),
and storage (capture bytes vs the configured quota plus StatFs volume
free/total), plus `torchStrengthMaxLevel` — the bound camera's
`FLASH_INFO_STRENGTH_MAXIMUM_LEVEL` (null when unknown), the issue #16b
triage fact whose in-process twin is CameraService's INFO bind log pairing
device max with the requested level. Every read degrades to a safe value —
a headless triage page must never 500. The one write is POST
`/api/system/restart` (issue #18's dashboard App-Restart button — see App
Relaunch).

### Storage Quota Input
**`web/src/components/StorageQuotaInput.tsx`** keeps a quota edit local
in both dashboards. Blur or Enter submits a valid whole MiB value once.
Escape, blank input and out-of-range values keep the previous quota.
A typing pause cannot inadvertently lower the eviction threshold.

### Storage Quota
**`data/CaptureHistoryStore.kt` (`quotaMb` provider)** — the once-hard-coded
2 GB quota is now the persisted `storage_quota_mb` setting (100 MiB–256 GiB,
clamped by its descriptor). An append samples `storageQuotaMbFromDisk()`
once for both quota and low-space eviction. Manual cleanup uses the same
disk read. A read failure defers eviction. The storage bar and `/api/system`
render the shared flow. Both paths use `StorageManager.quotaBytes` — the default stays 2 GB, so existing installs behave
identically until the knob is turned (in-app Storage section, web
StorageCard).
The low-space pass counts the app volume once. When less than 200 MiB
remains, it targets half the quota or the amount that recovers the
shortfall, whichever leaves more free space. This works even with a
quota larger than the device.

### Wear Companion
**`wear/`** — the Wear OS remote, deliberately zero-coupled from `:app`: it
talks to the phone over the same Web API (`WearApiClient` with the pure
`WearRequestUrls` path builder, org.json for its own decoding — no App Json
or any app-module dependency by design, keeping the wear APK minimal and
its manifest INTERNET-only), `WearRemoteController` drives the
stream/recording lifecycle actions, and `WearSettingsStore` holds the phone
base URL and credentials locally on the watch.

### Viewer Mode
**`companion/ui/LiveViewerScreen.kt` + `companion/playback/LiveViewerPlayer.kt`** —
the viewing phone's optional launch mode. It is independent of the paired
account's permissions (Viewer Role Gate). MainActivity waits for
`viewerModeFromDisk()` before mounting a navigation graph. The first-run
choice writes the mode and onboarding completion in one edit. Settings
Applier reads that same document for the HTTP and ONVIF startup decision.
A fresh install waits for the guide, an upgrade keeps camera mode by
default, and switching to Viewer leaves any live broadcast alone. Explicit
automation, detection and boot-resume settings still apply.

The Devices roster is the viewer root. Once per new task the graph reads
`viewerDeviceFromDisk()` and opens the saved id only if it is still paired.
Back returns to Devices. Discovery and manual pairing require no camera
access. The dashboard action opens the existing remote console with its
own role checks. In Automatic mode the fullscreen viewer owns one Media3 player only while
resumed. MPEG-TS video and audio share a timeline and a single authenticated
`/stream.ts` request. An older camera without this endpoint can fall back
to muxed HLS. Both use the paired engine, reject cross-origin media, and
keep finite read timeouts. A stall, disconnect or end reopens at the live
edge with capped backoff. Credential and certificate failures require
user action. The speaker starts muted on each new visit.
TS starts with a 125 ms playback threshold. Fullscreen HLS, including
fallback, targets five seconds behind live to cover two whole segments
and playlist refresh jitter. The dashboard retains its own HLS offsets.
Debug builds log first-frame timing, rebuffer duration, buffered media
at stall and recovery, and decoder counts.
Fullscreen keeps the existing controls and system bar visibility for up
to 650 ms of buffering on the same Media3 player. Initial connections,
new players and failures bypass this grace period.

If a TS join has no audio track while the camera reports live audio for
three playback samples, the viewer rejoins once. The next audio outage
or a confirmed audio track resets this guard.

For RTSP and Sub, each Media3 attempt resolves status again and uses only
the advertised plain RTSP port on the paired host. Inactive or blank status
gets four delayed rechecks before manual Retry. Transient I/O uses the
playback backoff. Each failed attempt releases its listener and player
before reconnecting. Three consecutive samples with rendered frames reset
the delay. A 15-second gap in rendered video triggers recovery even when
the audio clock advances.

### Viewer Controls
**`companion/ui/ViewerControls.kt`** — the fullscreen view and each visible
grid tile share ViewerFeed. A composition-scoped console supplies role-aware
commands, status and talkback. Its activation starts a fixed console player
only for MJPEG or WHEP. Other playback modes belong to LiveViewerPlayer.
Automatic mode alone falls back from TS to HLS. The RTSP modes require an
active plain RTSP endpoint and use the paired host with the advertised port.
Grid pages own three portrait or four landscape tiles, and one speaker id.
Stream details sample the receiving player and show the remote analysis
size and requested/session FPS pair from existing settings and status
feeds when available. A codec choice after a pairing
test is an explicit camera-wide settings write, separate from local playback
preferences. Editing preserves the device id and creation time. Saved secrets
stay out of the form and are reused only for an unchanged connection.

### Viewer Export
For each RTSP attempt, the viewer records the paired camera’s Sub
readiness from `/api/status`. An unknown or missing value stays unknown.
The export labels the handset’s own Sub state separately and includes
only validated RTSP response codes. A retrying Sub viewer can explicitly switch to main
for this visit without writing a new device preference.

**`companion/ui/ViewerExport.kt`** — diagnostic export builds a bounded
in-memory history of typed viewer events plus app, OS and local stream facts.
The audit CSV remains separate. Remote gallery copies stream the selected
media id over the paired same-origin client. Downloads use pending MediaStore
rows on API 29+ and the system document picker on earlier Android versions.
App Settings opens local and authorized remote audit cards in dedicated
dialogs. Only observing the remote audit flow starts its activation fetch.

The per-process attempt number ties Media3 source, first frame, rebuffer
and recovery timing, stalls and final decoder counts together. Exported
events omit camera identifiers, network addresses and exception text.

### Companion Mode
**`companion/`** — the phone-app remote that VIEWs and CONTROLs other
LensCast devices by serving them the MAIN UI over the device's HTTP API:
a paired device opens the same camera dashboard, gallery, event log,
capture, automation, and settings screens the phone's own camera gets
(see Camera Console Seam, Device Console Backend, and Remote Source
Family) — the bespoke per-device tab shell is gone. One
`CompanionGraph` under AppGraph owns the collaborators: `DeviceRosterStore`
(paired devices; `CompanionDevice` snapshots), `CompanionCredentialStore`
(credentials AES-GCM-encrypted via the Android Keystore — no plaintext
fallback, never logged or exported), `DeviceSessionManager` (one cached
`DeviceSession` per device id — the connection state machine + the conflated
status SSE/poll ladder + the detection-event feed), and
`LenscastApiClient` (JSON + SSE over a shared engine; `CertificateFingerprintProbe`
is the ONLY trust-all TLS path — user-confirmed TOFU at pairing; pinned
fingerprints ride `DevicePinning` thereafter). The pairing probe records the
original handshake leaf before chain cleaning, ignores the HEAD status
and never follows redirects. `DevicesScreen` is the shared roster. In camera
mode a row opens `Routes.camera(deviceId)` and the header offers capture-all.
In Viewer mode a row opens `Routes.liveViewer(deviceId)`. Pairing runs over the
probe chain (TLS → auth → sign-in). Playback is the ladder `PlayerLadder`
(WHEP → HLS → MJPEG) in `playback/`, driven by the console backend.

### Companion Add Device Sheet
Editing opens fully expanded so a swipe scrolls the form without requiring
keyboard focus. Adding a device retains its original sheet behavior.

**`companion/ui/AddDeviceSheet.kt` + `companion/ui/AddDeviceViewModel.kt`** —
the add-device modal's mode surface: a two-segment selector, **Discover** →
**Add manually**, with the QR scan mode parked behind the icon-only toggle at
the row's end (its `companion_scan_qr_cd` string is a content description,
not a label — the least-used path gets the least chrome). DISCOVER is the
opening mode (`AddDeviceViewModel.DEFAULT_MODE`): discovery needs nothing
from the user, so the sheet opens with the mDNS radar already pending
(`freshDraft()` ships `scanning = true`, so the first frame reads
"Scanning…" and never flashes the empty-network verdict). One private
`freshDraft()` backs both openings — the ViewModel's `init` and the
Saved-reset in `onSheetOpened` — so a completed pairing followed by a
reopen lands in a fresh DISCOVER draft AND restarts the radar the dismissal
stopped (the fall-through is deliberate: the reset no longer skips the
start). A half-typed manual draft survives dismissal and reopens as it was.
SCAN stays a full mode — its decode → prefill → jump-to-MANUAL flow is
untouched — and every mode still funnels into the one confirm-and-test
probe chain with the TOFU step. The successful test keeps the exact
`PairingInput` used for the connection, including the certificate pin
approved during the test. Save uses that input and the observed role.
Reparsing a manual form or pasted HTTPS link would lose the approved pin.
Editing connection details requires a new test. A local rename keeps the pin.
Steps 1–3 of that chain ride the one
`probeStep` verdict ladder in the ViewModel (the pairing twin of the
console's `runCommand`): pin-mismatch, cancellation, and plain-IO failures
are fixed there, and each step's Auth and generic-API verdicts are
parameters — including the TOKEN session step's `authFailure = null`, the
deliberate 401 swallow that lets the status read exercise the token.
Sheet hygiene is idempotent: a normal
dismiss runs `onDismissRequested` twice (the sheet's `onDismissRequest`
and the `DisposableEffect` disposal).

Switching authentication methods preserves both drafts. Only the selected
method's fields count toward connection changes or enter a test request.
Cancel restores the current draft. A cancelled probe must check cancellation
before publishing a late result. If a test failed, an unchanged connection
still permits a local rename or playback choice without contacting the
camera or replacing credentials.

### Camera Console Seam
**`camera/CameraConsole.kt` + `camera/model/ConsoleCapabilities.kt`** — the
camera dashboard's render contract, "one interface, two backends": the
screen binds to the [CameraConsole] interface (the state flows and actions
`CameraViewModel` already served locally) and reads the [ConsoleCapabilities]
boolean verdicts to hide what a backend can't honor, so no composable
carries an `if (remote)` branch. The LOCAL backend is CameraViewModel
verbatim; the REMOTE backend is the Device Console Backend. Every
hide/disable decision on the dashboard is a capability read
(`canControl`, `flashControl`, `serverPanel`, `talkback`, `liveAudio`,
`pip`, …), with the local backend pinning the server chrome true and the
remote backend deriving all of them from the paired device's status and
roster role. `ConsoleCapabilities.local()` keeps one invariant: **it is
exactly what the local dashboard renders**, not what the phone could do.
Hence `pip`, `talkback` and `liveAudio` are false there — the dashboard has
no PiP affordance, and talk/listen are companion lanes whose callbacks only
reach a paired device — so the once-true flags rendered a mic and an ear
button that did nothing.

### Camera Top Overlay
**`camera/CameraScreen.kt` → `CameraTopOverlay`** — the dashboard's two-row
header over the viewfinder, one composable shared by both backends of the
Camera Console Seam. **Row 1 is the actions**: the row carries
`fillMaxWidth()` — a weighted `fill = false` child only wraps its parent,
so an unfilled row shrank to the clusters' sum and drifted the More menu
off the trailing edge (the dead space past the local dashboard's eight
underflowing icons) — and then `SpaceBetween` pins the
camera controls (at most two 40dp scrim buttons) to the start and the
right cluster — the scrolling secondary actions plus the More menu, one
nested unit — to the end, so the More menu stays pinned outside the scroll
even when the row underflows (the cluster is the row's only weighted
child, the scroll row the cluster's own `weight(1f, fill = false)`).
**Row 2 is the status row** (`CameraDashboardPolicy.statusRowVisible` —
rendered only when at least one element exists): the device-name chip
(ellipsis-capped at 160dp), the LIVE/WEB/RTSP stream badges and the
recording timer CENTER in the row inside a bounded scroll, and the
`statusTrailing` slot hugs the end (the remote rung chip lives there; the
chips center within the space left of it). **Row 3 is the `band` slot**
(null — the row absent — when neither element would render): the wifi
banner (extracted `WifiBanner`) rides a filling `Box(Modifier.weight(1f))`
so it hugs the start and yields width to the connection-quality card,
which hugs the row's END whether it is alone (streaming over healthy wifi
— the banner is a wifi-down alert) or sharing the row — the old layout's
`TopEnd` pinning, minus the hardcoded offset. The band lambda owns that
geometry; the overlay row just flows it under whatever rows exist. The
layout contract this exists for:
nothing in the file may position itself against this header with a literal
offset — the old band elements hardcoded `padding(top = 56.dp)` against the
one-row header, which a second row would have overwritten. Chips state what
the camera is doing; buttons state what you can do; they no longer share a
row. Geometry is pinned by `CameraTopOverlayTest` (Robolectric bounds).

### Device Console Backend
**`companion/console/DeviceConsoleViewModel.kt`** — the paired device's
CameraConsole backend: a DeviceSession's HTTP API mapped onto the
dashboard's state flows. `DeviceStatusMappers` projects the conflated
status SSE onto camera/stream/thermal state; `RemoteSettingsMapper` maps
the device's settings document; the viewer-local preference lanes (grid,
self-timer mode, preview toggle, flash chip) stay in this phone's
`SettingsDataStore` — a viewer preference with no device carrier. Writes
keep the optimistic discipline (mirror flips first, POST follows, ANY
failure reverts, per-field in-flight flags guard against status stomps) and
failures publish one-shot notices on `consoleEvents` (the dashboard renders
them as toasts). Playback is the `ConsolePlaybackController` over a
`PlayerLadder` (WHEP → HLS → MJPEG), delegated from the CONCRETE class;
`RemotePreviewStage` renders it inside the dashboard's preview box (one
AndroidView per rung, overlays as corner chips that never block the
preview's gestures). The console does NOT own the session: it starts it
once if IDLE, mirrors its flows, and `dispose` follows the device shell's
freeze-then-stop contract; composition visibility rides `setActive`. Its
settings-section quick-edits serialize through the cached settings
source's `withSettingsWrite` gate (wired in the console Factory off the
interface, no cast to the remote class), so whole-section PUTs from the
dashboard and the settings screens share the one remote write mutex.

### Coalescing Confirmed Writer
**`companion/console/CoalescingConfirmedWriter.kt`** — one control's
single coalescing optimistic-write train, generic over the target type:
`submit` owns the claim (the rollback anchor is pinned at claim, before
the first optimistic stick), the optimistic mirror stick, and the pending
slot; the drain loop attempts one POST at a time so intermediate targets
coalesce, releases ownership only once the latest target completes (with
the re-claim check at the exit so a racing entry is never orphaned), and
splits the train's ending three ways — TOTAL failure rolls the mirror
back to the pinned pre-train anchor and republishes with no demand read,
ANY success (or a role demote re-read per dequeue landing mid-train)
ends in the owner's demand confirmation
(`DeviceConsoleViewModel.refreshLiveStatus` on its `ConfirmedLane`),
never a partial rollback past a value the device already accepted, and a
null client at dequeue releases ownership + the in-flight flag with a
republish so a post-reconnect edit starts a clean writer. The zoom and
torch lanes are two wirings of this one module (anchor = the
device-reported ratio/fact, mirror field, `setZoom`/`setTorch`, confirm
lane, in-flight flag); the ViewModel keeps only each lane's
command-generation fence, and `CoalescingConfirmedWriterTest` pins the
train against a gated send on real threads.

### Console Playback Controller
**`companion/console/ConsolePlaybackController.kt`** — the remote
console's playback choreography extracted from the ViewModel: it owns
the `PlayerLadder`, the three rung sessions (WHEP/HLS/MJPEG factories
ctor-injected with their production signatures), the demote gate, the
playback generation, and the published `ConsolePlayback` / `hlsPlayer` /
`whepViewer` flows `RemotePreviewStage` binds. `start()` is the session
(re)start — `ladder.reset(WHEP)` then the active rung — called from
`setActive(true)` and the CONNECTED edge; `stopAll()` is the verbatim
`stopRungs` release (observation/frame jobs, WHEP stop, HLS
listener-remove + release, MJPEG stop) called from `setActive(false)` /
`onCleared` at exactly the old points, so the ordering against dispose
is unchanged; `cycle()` is the manual cooldown-blind toggle. The
generation/demote interleavings moved verbatim: a demote restart carries
the failed rung's reason across the replacement (only LIVE or an
independent attempt clears it), the restart runs with the demote gate
open so a synchronous HLS factory failure demotes onward, a clean HLS
`STATE_ENDED` demotes like any failure, and the terminal rung's slow
auto-retry is stamped with the playback generation so a retry firing
after a mid-pause cycle/reconnect stands down. The listen/talkback
lanes stay on the ViewModel (mic gate + audio scope are its own);
`ConsolePlaybackControllerTest` drives the chains against fake rung
sessions.

### Lane
**`companion/console/Lane.kt`** (`Lane<S>`, internal) — one polled status
lane's stale-read discipline, extracted from the two copies
`RemoteCaptureSource` used to carry (interval + recording) so the machine
exists exactly once; not `PollLadderPolicy.Lane`, the SSE poll ladder's
enum. The lane owns the write generation and the publish mutex; the
caller supplies only the `publishValue` lambda (construction-time,
invoked under the mutex — the recording lane's writes its snapshot +
elapsed pair together). `fetchStaleGuarded` stamps the generation BEFORE
dialing outside the lock and publishes only if no command bumped while
the poll was in flight; `publishNow` bumps FIRST, then dials its status
refresh while still holding the mutex and publishes unconditionally —
load-bearing, so a late pre-command poll can never land behind the
command's refreshed truth; `command` runs the write call outside the
lock (a successful return earns the bump) and then refreshes through
`publishNow`. A failed read keeps the last truth, a failed command bumps
nothing, and `CancellationException` always propagates. `beat` is the
shared WhileSubscribed poll loop (fetch, monotonic tick, delay) whose
tick callers merge with their value flow(s). `currentGeneration()` is a
test seam only (production's sole reader is the stamp check itself).
`RemoteAutomationSource.fetchDoc` deliberately does not ride a Lane: its
whole-document PUT and test round trips dial inside its write mutex,
bump after the in-lock dial, and merge against in-memory document state
(with `needsReconcile` re-reads under the caller-held lock) — the
call-outside-the-lock shape above would change that sequencing. The
lane-level race pins are `RemoteCaptureLaneTest`'s; the MockWebServer
pin through `RemoteCaptureSource` is `RemoteCaptureSourceTest`'s.

### Remote Source Family
**`companion/console/Remote*Source.kt`** — the per-screen seams' REMOTE
backends: `RemoteGallerySource` (`/api/gallery` paging + wire delete),
`RemoteEventsSource` (the device's detection feed), `RemoteCaptureSource`
(interval/scheduled capture routes), `RemoteAutomationSource`
(`GET/PUT /api/automation`), `RemoteSettingsSource` (the settings document
on a WhileSubscribed poll beat — every streaming pref derives from the
document through the `StreamingFieldCatalog` lens over the wire value
tree, memoized per descriptor with `pref.default` as the placeholder —
and the motion counters on a beat of their
own — see Motion Suggestion Policy) and `RemoteDiagnosticsSource` (the folded
App-settings diagnostics: `/api/system` + lenses + stream clients + kick,
restart/reset-camera maintenance, settings export/import, and the paged
`AuditBlock` audit trail — re-homed from the retired System tab with the
settings screen's cards). All poll beats ride the injectable
`ConsoleTimings` record (MockWebServer tests shrink it — never a virtual
clock); every write is gated by the roster role (`canDelete`/`canEdit`/
`canManage` — a viewer pairing hides the affordance instead of waiting for
the device's 403), and `CompanionGraph` caches one instance per device so
two routes over the same seam (gallery grid + viewer) read one item list.
`RemoteCaptureSource`'s two polled lanes (interval + recording) run on
`Lane` (see Lane).

Remote settings track the number of outstanding writes and retain a
failure notice until dismissed. The camera and app settings screens show
progress and share the notice. Remote sliders keep the gesture local and
submit on release to avoid queuing a GET and PUT for every pointer move.

### Screen Source Seams
**`gallery/GallerySource.kt`, `capture/EventsSource.kt`,
`capture/CaptureSource.kt`, `automation/AutomationSource.kt`,
`settings/SettingsSource.kt`** — one plain interface per main screen, the
same "one interface, two backends" pattern as the Camera Console Seam: the
screen binds to the interface, reads its boolean verdicts
(`canDelete`, `canFavorite`, `canEdit`, `canShareExternally`, …) to hide
what the current backend can't honor, and never branches on which backend
it got. The LOCAL implementations wrap today's graph singletons unchanged
(`LocalGallerySource` over `CaptureHistoryStore` + `GallerySession`, the
local settings/automation/capture stores); the REMOTE implementations are
the Remote Source Family. The remote App-settings surface additionally
folds in `settings/DiagnosticsSection.kt`, rendered only when the route
carries a paired device (parity is the local surface; diagnostics is the
remote-only addition).

The AutomationSource pair publishes the rule editor's live lux readout
(`illuminance: StateFlow<AutomationIlluminance>`, the lux + sensor-verdict
record whose `UNKNOWN` is the pre-answer value): collection IS the sensor's
demand on both backends — locally the flow's `onStart`/`onCompletion` drive
the monitor's editor gate (the initial value carries the sensor verdict, so
a phone without the sensor reads "no sensor" from the first frame, never a
flash of "waiting"); remotely a `GET /api/status` poll beat rides
`ConsoleTimings.luxPollMs` (5 s, inside the status pulse TTL) and keeps the
paired device's dashboard gate armed, holding the last reading through a
failed poll. Only a rule editor whose draft reads light
(`RuleDraft.readsIlluminance` — trigger or condition is the illuminance id)
collects it; the ViewModel's `illuminanceReadout` maps the record onto the
value/waiting/unavailable lines, and “no sensor” is claimed only on a known
false verdict — silence waits.

The settings pair (`settings/SettingsSource.kt`) is a **descriptor core
plus named depth**, not a member-per-setting mirror: `flow(pref)` /
`set(pref, value)` / `edit(pref, transform)` over the store's `SettingPref`
descriptors, plus `withSettingsWrite` (the remote write mutex; a no-op
gate locally). Screens bind one control per line with
`rememberSetting(pref)` — a `SettingHandle` (collected `State` + its
`set`) — so day one for a persisted setting is: descriptor line +
catalog entry (streaming) + one `live` rule (core half), and day one for
its screen control is the one `rememberSetting` line. Kept by name are
only the live facts no single pref carries (camera ranges/RAW verdict,
model-download states, motion counters, battery-optimization state), the
camera/auth document reads, and the writes a bare descriptor write cannot
express (`updateQuickSetting`, `resetToDefaults`, the three auth updates,
the two secret-guarded updates, the model downloads, the battery
operations, the three string-typed enum writes). Camera leaves read
`settings` and write `edit(cameraSettingsPref) { … }`. The two ordered
chains never moved: locally the camera/auth submission-ordered drains in
`LocalSettingsSource` (now behind `edit`/`set` for those two prefs, with
ordering tests), remotely `launchWrite`/`writeTail` + the optimistic
overlay in `RemoteSettingsSource`.

`settings/SettingsLanes.kt` partitions prefs for the remote adapter —
viewer-local (bound to this phone's store even remotely) checked first
because `showPreviewPref` is also a streaming catalog entry, phone-only
(geotag, VAPID subject, the resume levers) checked next because
`fsiCameraResumePref` is likewise catalog-carried but remotely pinned,
then streaming (a `StreamingFieldCatalog` entry), camera, auth, else
`error("no lane")` — gated by `SettingsLanesTest` for every catalog and
viewer-local pref. The remote adapter derives each streaming pref
through the catalog's additive lens at the tail of
`StreamingFieldCatalog.kt`, typed on the wire JSON value tree
(`Map<String, Any?>`, never the server DTO — the companion's settings
DTOs stay their own declaration): `value(pref, tree)` interprets the
tree through the owning convention (tolerant enum parse falling back to
the descriptor default, blank reads for write-only secrets, the enabled
flag for the hash gate, `toOverlaySettings` for the composite), and
`wireValue(pref, value)` encodes the descriptor into scratch prefs and
reads the entry's wire shape back out — except `SecretOverwrite`, whose
decode is blank by design, so its patch carries the presented plaintext
once (the server's keep-or-overwrite still owns the outcome). Remote
per-pref flows are memoized projections of the one published tree with
`pref.default` placeholders (the old bare-literal initials are gone);
`RemoteSettingsSourceDescriptorTest` loops every catalog entry through
both directions of the lens, replacing the old per-field sentinel
tables.

### Settings Lanes
**`settings/SettingsLanes.kt`** — `laneOf(pref)` partitions every
persisted pref into the lane a `SettingsSource` adapter must serve it
from, checked in this order: viewer-local first (bound to this phone's
store even remotely, and checked ahead of streaming because
`showPreviewPref` is also a catalog entry), phone-only next (geotag,
VAPID subject, the resume levers — remotely pinned to the descriptor
default), then streaming (a `StreamingFieldCatalog` entry), camera, and
auth; anything else is `error("no lane")`. Gated by `SettingsLanesTest`
for every catalog and viewer-local pref, so a new catalog or viewer-local
pref without a lane verdict fails loudly; a plain non-catalog pref needs
an explicit lane decision (and a test entry) of its own.

### Self-Timer Runner
**`camera/SelfTimerRunner.kt`** — the self-timer countdown's shared holder:
the job + `CountdownState` machinery BOTH console backends run, extracted
verbatim from CameraViewModel so the remote dashboard's countdown is
bit-identical to the local one (same tick loop, same synchronous initial
`Counting` write, same `SelfTimerPolicy.TICK_MS` cadence). Every verdict
stays in `SelfTimerPolicy` — the runner only owns the coroutine walking the
policy's answers plus the shutter dispatch (a now-capture delegates to the
caller's lambda, a countdown fires the shared `onFire` at the policy's Fire
boundary) and the mode-OFF observation (`observeSelfTimerModes` — flipping
the persisted mode to OFF mid-countdown cancels, launched in the owner's
scope and tracked so `dispose` cancels it explicitly). Injectable clock +
pacing keep it JVM-testable without virtual
time; `dispose` cancels the countdown and observation jobs.

### Stream Outcome Reporter
**`camera/StreamOutcomeReporter.kt`** — the `StreamStartOutcome` → surface
mapping BOTH console backends run, extracted from their duplicated copies
(the SelfTimerRunner precedent): a successful start clears the server
panel's failure line, a stop leaves it alone, a gate rejection toasts the
disabled wording, and a start failure reports through the one failure
surface (outputs toast; the whole-server start fills `lastServerError`),
with a rolled-back session begin logging first. The verdicts and wording
stay in `StreamStartOutcome`; each backend supplies only its sinks
(failure-line setter, toast mechanism, log tag). The remote backend's
writes all ride its one `runCommand` verdict ladder (403/401 notices
always; the generic notice except on the whole-server toggle, whose
generic failures already report through the failure line).

### Automation Rule
**`automation/schedule/AutomationRule.kt`** — one if/then rule as the user
configured it (WHEN a trigger, ONLY WHEN optional conditions, THEN
actions): a stable `id` (the Fire Journal's key; the writers mint it — the
web handler and the in-app ViewModel at save, the store's serializer
persisting one for any writer that sent none, so a null id never lands on
disk, and the store decode mints for legacy payloads without one — because
an id-less rule could never be journaled and would re-fire, and an id that
re-minted on every decode would orphan its journal entries just the same),
a free-form `name`, a per-rule `enabled`
kill switch independent of the master toggle, a `triggerType` discriminator
out of the Automation Trigger Catalog (`time_of_day` is the default, so old
time-only payloads decode unchanged; the sanitize step resets anything else
to it, so an unknown future trigger degrades to a time trigger instead of
firing on the wrong cue), the trigger's own `triggerParams` string map
(time_of_day ignores it — its "params" stay the top-level local
`minuteOfDay` 0..1439 and `daysMask` in the Motion Arming Policy bit
convention: bit 0 = Monday … bit 6 = Sunday, 127 = every day, one mask
semantics, not two), the ordered `conditions` list of
`AutomationConditionSpec`s (an EMPTY list is unconditional) with a
`conditionMode` of `"all"` (default) or `"any"`, a `cooldownSeconds` floor
for event triggers (0..86400, default
`StreamDefaults.AUTOMATION_COOLDOWN_DEFAULT_SECONDS` = 60), a
`missedRunPolicy` for time triggers — what happens when the scheduled
moment passes without a firing (`"catch_up"` = the historical catch-up
behavior and the fold target for anything unknown; `"skip"` = at the
scheduled time or not at all; `"window"` = fire within
`missedWindowMinutes` 1..1440 of the scheduled minute with every action
riding, the rule window overriding the per-action ONESHOT grace; only
time rules can miss, events fire in the present) — and the ordered
action list — and `lastFiredAt`, a read-only TRANSPORT decoration: the GET
response builder (`AutomationWebHandler.buildState`'s
`copy(lastFiredAt = …)`) decodes it from the Fire Journal for the
dashboard's "Last ran" line; `sanitizeRules` resets it to null, so a
client echoing a response rule back in a PUT body cannot smuggle a claimed
fire instant into persistence, and the field never lands on disk.
Deliberately a plain wire/persistence shape: every decision (when a rule is
due, what its entries mean) lives in the Automation Schedule Policy and the
three catalogs, keeping the scheduling surface JVM-testable. ONE
declaration: the domain class (@JsonClass) IS both the persistence shape
and the wire shape — the Settings Store serializes it directly through the
shared Moshi codec and GET/PUT `/api/automation` embeds it in the state and
update documents; the former `AutomationRuleDto`/`AutomationRuleJson`
clones are gone. The store codec still guarantees a total decode (a
malformed payload degrades to an empty list; a pre-if/then payload's new
fields fold to their defaults) and hands every rule through `sanitizeRules`
before it is trusted — the data-class defaults are decode-fallbacks, not
trusted wire values.

### Automation Action Spec
**`automation/schedule/AutomationRule.kt` (`AutomationActionSpec`)** — one
step inside an Automation Rule: a catalog action id plus its parameters,
all serialized as strings so the persisted shape never needs schema
versioning when an action gains a parameter. Validity and typing are the
Automation Action Catalog's job at sanitize time: an id outside the catalog
drops the whole action, and so does an unknown param key (a schema
violation, not a value problem — a writer that believed in a parameter this
build has never heard of cannot be trusted on the others); present values
are parsed and clamped to the param's documented bounds, absent optional
params stay absent (the executor's "leave unchanged" semantics), and
absent or invalid required values fold to the documented default.

### Automation Action Catalog
**`automation/schedule/AutomationActionCatalog.kt`** — ids, param schemas
(names/kinds/bounds/defaults/autoAtZero) and catch-up classes are
single-sourced here; per-type EXECUTION and pretty labels dispatch at the
executor/UI seams by design (exhaustive `when`s over a closed set), so
adding an action touches the catalog plus those seams. Eleven action types
(`camera_exposure`, `camera_ev`, `camera_zoom`, `camera_fps`, `camera_lens`,
`torch`, `stream`, `capture_photo`, `recording`, `siren`, `detection`),
each with its parameter schema (wire name, BOOL/INT/FLOAT kind, bounds,
optionality, default, and the `autoAtZero` pin — true exactly on
`camera_exposure.iso`/`exposure_time_ms`, whose "0" means auto, so clients
may render an Auto toggle for them; the duration params' "0" means "no
limit", an ordinary value), its catch-up class (STATEFUL converges on a
setting so it always rides the catch-up; ONESHOT — only `capture_photo` —
is a moment effect and fires only inside the one-shot grace), and an
`interruptsStream` flag (only `camera_lens`) that is a UI warning flag
only: the executor does NOT force a teardown — the lens switch goes through
`CameraService.selectLens`, whose `CameraSessionArbiter` rebinds
immediately when the camera is free (a brief preview/stream interruption)
and defers to the next natural rebind while an exclusive session
(recording) is active.
Additive-only by contract: ids and param names are persisted forever and
pinned by a JVM test, so a typo fails a test instead of silently disabling
a feature. Documented sentinels: `iso`/`exposure_time_ms` "0" mean auto,
`recording.duration_seconds` "0" means unbounded, and
`siren.duration_seconds` absent means run-until-stopped while "0" means an
explicit no-limit. `sanitizeAction` is the one validate-and-canonicalize
ladder (the Settings Store's codec, the Web API PUT, and the schedule
policy's filter all ride it) — its unknown-key/schema-order/null-skip fold
is the shared `AutomationParamValues.sanitizeParams` all three catalogs
ride, each keeping only its id lookup and verdict (action drops, trigger
degrades at the rule layer, condition never-met) — and GET `/api/automation` publishes the
catalog read-only as device truth (alongside the trigger and condition
catalogs) — now carrying each entry's picker `group` (semantic ids:
`camera`/`light_sound`/`stream_capture`/`detection`) and `icon` kind, so
both editors group and badge the entries from this one source and never
send them back.

### Automation Trigger Catalog
**`automation/schedule/AutomationTriggerCatalog.kt`** — the WHEN side's
closed vocabulary, mirroring the Automation Action Catalog's shape (same
`AutomationParamSpec` schema type, additive-only ids pinned by a JVM test,
per-type label dispatch at the UI seams). Ten trigger ids: `time_of_day`
(the default; special-cased — its "params" are the rule's top-level
`minuteOfDay`/`daysMask`, so old payloads decode unchanged),
`motion_detected`, `sound_detected`, `tamper_detected` (the three
parameterless detection events), `charging_changed` (`charging` BOOL,
default true = on the connect edge), `battery_level` (`level` INT 1..99
default 20, `when_below` BOOL default true — the threshold-CROSSING
verdict, not a level poll: fires when the previous level was on one side
and the current is on the other; the first level after process start has
no previous and never fires), `illuminance` (`lux` INT 0..100000 default
100, `when_below` BOOL default true — the same crossing verdict shared
with the battery trigger through one `thresholdCrossed` fold, over the
Light Sensor Monitor's smoothed integer lux, EXCEPT the first read of
the process: a null previous cannot establish a crossing for the battery
trigger, but the illuminance trigger evaluates its first sample on its
own and fires when the app woke up already past the threshold — the
boot-into-darkness dusk edge is exactly the scenario the trigger exists
for), `streaming_changed`
(`streaming` BOOL), `viewers_changed` (`connected` BOOL — the viewer
0↔≥1 edge), and `app_started` (no params). It also defines the sealed
`AutomationEvent` hierarchy the wiring hands the scheduler (`AppStarted`,
`MotionDetected`, `SoundDetected`, `TamperDetected`,
`ChargingChanged(charging)`, `BatteryLevelChanged(previous, current)`,
`IlluminanceChanged(previous, current)`, `StreamingChanged(streaming)`,
`ViewersChanged(connected)`) and `triggerMatches`' raw material:
`sanitizeParams(triggerId, raw)` returns null for an unknown id or an
unknown param key — a writer that believed in a parameter this build has
never heard of cannot be trusted, so the whole params map degrades to the
schema defaults (required params fold in) and the rule survives. Like the
other two catalogs, every entry carries a picker `group`
(`schedule`/`device_events`/`power`/`stream_app`) and an
Automation Icon Vocabulary `icon` kind, published on the wire.

### Automation Condition Catalog
**`automation/schedule/AutomationConditionCatalog.kt`** — the ONLY WHEN
side's closed vocabulary, same catalog discipline as the trigger catalog:
twelve condition ids with param schemas, additive-only and test-pinned.
`time_window` (`start_minute` 0..1439 default 0, `end_minute` default 1439,
`days_mask` 1..127 default 127 — a start > end window wraps across
midnight via the same `MinuteWindow.covers` the arm schedule uses, while
start == end covers nothing), `charging`/`wifi_connected` (BOOL state
matches), `battery_level`/`illuminance`/`viewers` (optional inclusive
`min_`/`max_` ranges — one-sided when only one bound is present; an
unknown battery level or an unsampled lux reading is never met rather
than guessed), `power_save`, `streaming`,
`torch`, `recording`, `thermal` (normal vs throttling), and
`motion_detection` (the toggle state). `sanitizeCondition` drops an
unknown id or unknown param key entirely — an unknown condition is
*never met*, the safe direction (a rule with degraded conditions asks
for less firing, not more). Like the other two catalogs, every entry
carries a picker `group` (`time`/`power`/`connectivity`/`device_state`)
and an Automation Icon Vocabulary `icon` kind, published on the wire.

### Automation Limits
**`streaming/model/WebApiDtos.kt` (`AutomationLimitsDto`), sourced from
`core/StreamDefaults`** — the editor contract's bounds/defaults/presets as
ONE Kotlin source: GET `/api/automation`'s `limits` block projects the
StreamDefaults automation constants onto the wire (`maxRules` 16,
`maxActionsPerRule`/`maxConditionsPerRule` 8, the cooldown clamp
0..86400 with default 60 and the preset chips
`AUTOMATION_COOLDOWN_PRESET_SECONDS` = 30/60/300/900/1800/3600, the
missed-run window clamp 1..1440 with default 30 and the preset chips
`AUTOMATION_MISSED_WINDOW_PRESET_MINUTES` = 5/15/30/60/180). Only what the
sanitizer actually enforces is published — no invented caps. Read-only:
the catalogs and limits are never accepted back on the wire. The web
dashboard's pre-fetch fallbacks (`web/src/api/defaults.ts`) are pinned to
this block by the three-way contract fixtures
(`DtoContractFixtureTest` ↔ `web/contract/automation.json` ↔
`web/src/contract.test.ts`), which is the fence that retired the old
hand-mirror. The icon KINDS and picker GROUPS ride the same principle:
`automation/schedule/AutomationIconVocabulary.kt` is the closed 31-kind
set every catalog entry publishes (the app's `AutomationVisuals` maps
kind → drawable, the web's `automationIcons.tsx` maps kind → glyph), and
the `group` ids (`AutomationTriggerCatalog.GROUP_*` and friends) are the
one grouping both editors render from — `AutomationVisuals` derives its
member lists by filtering the catalogs, no hand lists.

### Automation Sensor Snapshot
**`automation/schedule/AutomationSensorSnapshot.kt`** — the pure data
class both rule families evaluate conditions against: the clock triple
(`minuteOfDay`/`epochDay`/`isoDayIndex`, the same wall-clock space the
schedule policy keys occurrences in) plus the live-state fields —
`charging`, `batteryLevel: Int?` (null = unknown), `illuminanceLux: Int?`
(null = unsampled), `powerSave`,
`wifiConnected`, `streamingActive`, `viewerCount`, `torchOn`,
`recordingActive`, `thermalNormal`, `motionDetectionEnabled`. Built by the
`AutomationSensorSnapshotProvider` fun interface, whose production
implementation lives in the Automation Event Wiring (it reads the app's
existing flows/pulls — PowerManager, ConnectivityMonitor, ThermalMonitor,
StreamingManager, CameraService, RecordingController, the Settings Store,
the Light Sensor Monitor)
and whose tests substitute a fixed snapshot, keeping the condition policy
JVM-testable with no Android imports.

### Keep Awake
**`core/KeepAwakeController.kt`** — the keep-awake setting's runtime arm and
the app's awake posture: while `keepAwakeEnabled` (on by default — the
security-phone posture is the default and quitting is the explicit act) the
controller holds a `PARTIAL_WAKE_LOCK` (`"LensCast::KeepAwake"`, no timeout,
its own slot in `core/PowerManager.kt`) for the process's whole life, so the
automation engine's 30-second poll and every in-process event stream keep
running with the screen locked. Process death is the release guarantee; the
startup reconcile is a two-phase machine — the disk read seeds the hold (a
stale-default flow value never produces one), then every emission reconciles
against the seed INCLUDING the first, which is trusted only when a fresh
disk read taken at collect time agrees (the old blanket `drop(1)` discarded
a real toggle that landed in the startup gap — a StateFlow never re-emits
it — and stranded the hold until the next toggle). Deliberately a second
slot beside the streaming session's own wake lock — a session end releases
only its own hold, and the streaming lock is re-armed by the session's
30-second poll (`renewWakeLock`) before its 60-minute budget lapses,
independent of this hold.

### App Relaunch
**`core/AppRelaunch.kt` + `AppGraph.restartApplication`** — the dashboard
App-Restart's relaunch half (issue #18 item 4b): one AlarmManager
`setAndAllowWhileIdle` on `ELAPSED_REALTIME_WAKEUP` two seconds out, firing
the package's launch intent through an immutable `PendingIntent` — the only
mechanism that survives `quitApplication`'s process exit.
`MainApplication.restartApplication` schedules, holds the Stream State
Journal's writer (its "restart hold" — the quit ladder's all-off transition
must not read as "nothing was live"), waits a fixed 300 ms response-flush
settle, then reuses the existing quit ladder; the handler
answers OK first, and the dashboard swaps its button for a "restarting"
note while the server comes back with reset uptime.

### Automation Condition Policy
**`automation/schedule/AutomationConditionPolicy.kt`** — the pure verdict
over a snapshot: `isMet(condition, snapshot)` per condition (the catalog
schema resolved through the shared AutomationParamValues codec; unknown
condition id → false) and `conditionsMet(rule, snapshot)` (empty list →
true; `"any"` → at least one; else every one). Both rule families gate on
it — the schedule policy's `dueRules`/`eventDue` call it before any action
runs, so conditions are always evaluated against a FRESH snapshot at the
moment of firing, never a cached one.

### Automation Schedule Policy
**`automation/schedule/AutomationSchedulePolicy.kt`** — the pure decision
half of the engine, no Android imports (the scheduler owns the clock, the
journal, and the runtime seams; the snapshot arrives as a parameter). Its
verdicts: `occurrenceKey` = `epochDay * 1440 + minuteOfDay`, one monotonic
minute counter that makes "did today's occurrence already fire?" one
integer comparison instead of a date+time dance — each local day's minute
is its own occurrence, so midnight wrap is implicit; `dueRules` for time
rules (master toggle on, rule enabled, day mask covers the ISO day index
via Motion Arming Policy, occurrence key strictly newer than the journaled
one, occurrence time actually arrived, Automation Condition Policy met —
an unmet-condition rule stays DUE and unjournaled, firing on a later tick
the same day once conditions turn true; the rule's missed-run policy gates
both late boots and deferred fires the same way — SKIP fires only in the
scheduled minute itself, WINDOW only within its missedWindowMinutes, and
the default CATCH_UP keeps the per-action split: STATEFUL actions ride any
lateness while ONESHOT ones must be within the grace (inside a WINDOW the
rule window is the authority and every action rides), all measured in the
same wall-clock minute space as the keys because a real-epoch comparison
would smear the window by the zone offset); `eventDue` + `triggerMatches` for
event rules (the trigger matches the AutomationEvent — including the
threshold-crossing verdict computed purely from
`BatteryLevelChanged(previous, current)` /
`IlluminanceChanged(previous, current)` — the Automation Condition Policy
holds on the snapshot taken at event time, and the per-rule cooldown has
elapsed: the journal is consulted with the dual-value convention below, a
time-occurrence key never suppresses an event fire); `sanitizeRule`/
`sanitizeRules` (minute clamped, a zero day mask refused because the
enabled toggle already expresses disarm, name trimmed, unknown trigger
reset to `time_of_day`, trigger params sanitized against the trigger
catalog, conditions sanitized against the condition catalog and capped at
`AUTOMATION_MAX_CONDITIONS_PER_RULE`, `conditionMode` defaulted to "all",
`cooldownSeconds` clamped to 0..86400, `missedRunPolicy` folded to
"catch_up" unless it is exactly "skip" or "window" with
`missedWindowMinutes` clamped to 1..1440, unknown actions dropped, and the
caps applied to the *sanitized* list so a rule keeps its max executable
entries rather than losing valid ones to unknown noise ahead of them); and
`mergeCameraSettings` (one catalog action folded into CameraSettings: the
"0" auto sentinels fold to null, milliseconds convert to nanoseconds, and
an absent optional param leaves its field unchanged). A rule whose whole
action list is filtered away never fires partially and is not journaled,
so its one-shot can still catch up on a later tick within grace. Event
rules have no catch-up filter: an event is NOW, so all actions run —
including ONESHOT ones. The demand gate's boolean half is pure here too:
`readsIlluminance(rule)` and `lightSensorDemand(automationEnabled, rules)`
(the engine-on + at-least-one-illuminance-reading-rule verdict
`MainApplication.initializeLightSensorDemand` feeds the monitor) are
catalog-reading folds with no scheduler state, so the automation side of
the sensor's demand is JVM-tested like every other verdict.

### EVENT_JOURNAL_THRESHOLD (journal dual-value convention)
**`AutomationSchedulePolicy.EVENT_JOURNAL_THRESHOLD` (10⁹)** — one journal
file (`Map<String, Long>` per rule id), two value spaces: time fires store
occurrence keys (`epochDay * 1440 + minuteOfDay`, values under ~3×10⁷),
event fires store wall-clock epoch-ms timestamps (values ≥ ~10¹²). The
magnitude split is the discriminator, so the journal keeps its on-disk
shape and schema forever: `eventDue` reads only entries at-or-above the
threshold as cooldown timestamps (anything below is ancient history —
"long expired"), and `dueRules` reads only entries below it as occurrence
keys. The payoff: switching a rule's trigger kind between the two families
can never wedge it — an old time occurrence can't suppress an event fire
and an event timestamp can't block a scheduled minute.

### Automation Scheduler
**`automation/schedule/AutomationScheduler.kt`** — the shell around the
Automation Schedule Policy, owning the clock, the poll loop, the event
entry point, and the Fire Journal (the same pure-policy/thin-shell split
as StreamingManager's eco-idle monitor over Eco Idle Policy). It
re-evaluates every `StreamDefaults.AUTOMATION_POLL_SECONDS` (30 s) on its
own SupervisorJob scope for the process lifetime — started once from
MainApplication, never cancelled, exactly like Stream Watchdog — and
restarts the tick loop immediately whenever the persisted rules or the
master toggle change. The first evaluation is immediate: it IS the boot
catch-up (process start → DataStore rules survive → the first pass fires
everything the process missed), which is why no boot receiver is needed.
Live events arrive on `onEvent(event)` and evaluate `eventDue` against the
cached rules; both paths serialize through one evaluation Mutex so a time
tick and an event fire (or two events) can never interleave their
rule runs — actions from different rules execute in a defined order. The
AutomationSensorSnapshotProvider seam is a constructor parameter (tests
pin a fixed snapshot); the wall-clock snapshot is re-taken per evaluation
with runCatching→skip per rule so one failing provider read never kills
the pass. `app_started` fires exactly ONCE per process: a one-shot flag
inside the rules collector guards it, because any rules edit restarts the
inner `collectLatest` loop and would otherwise re-fire the trigger. Each
fired rule runs through the Automation Action Runner one at a time (one
failing rule never loses the others), and every attempt is journaled after
the run regardless of failure — a persistently failing action must not
tight-loop the poll cadence re-running it every tick. The local epochDay
derivation is DST-safe (zone + DST offsets, floorDiv).

### Automation Action Runner
**`automation/schedule/AutomationScheduler.kt`
(`fun interface AutomationActionRunner`)** — the scheduler's execution seam:
`run(fired)` hands one fired rule at a time from the evaluation loop to the
runtime, and the scheduler knows nothing about what the actions do. The
Automation Action Executor is the production implementation (by delegation,
so the receiver-facing methods stay its primary surface); tests substitute
a fake.

### Automation Fire Journal
**`automation/schedule/AutomationFireJournal.kt`** — the persisted half of
the scheduler's dedup: an atomic-write file in
`filesDir/automation/fire_journal.json` (the Stream State Journal shape)
recording, per rule id, the last thing that actually fired — the
occurrence key for time rules, the wall-clock epoch-ms timestamp for event
rules (the dual-value convention is EVENT_JOURNAL_THRESHOLD above; the
file shape stays `Map<String, Long>` either way). The rules themselves
live in the Settings Store and survive every process start, so without the
journal the boot-time first pass would replay every rule whose minute had
already passed (a reboot, a crash, or the user swiping the app away would
re-run the whole day) and event rules would re-fire on every restart
inside their cooldown. Keyed on the stable rule id, it covers rule edits
the same way — renaming or re-timing a rule never erases the fact that it
fired — which is what lets the scheduler need no boot receiver: the
catch-up IS the first poll evaluation, and the journal keeps it honest.
`load` is a deliberate per-tick disk read (the file is tiny — one small
long per rule id) and `record` merges over the freshly-read disk state
under a lock; a missing or malformed file means "nothing has fired", so a
corrupt journal costs at most one re-fire, never a lost one.

### Automation Event Wiring
**`automation/AutomationEventWiring.kt`** — the live-event half of the
engine's inputs, started from MainApplication next to the scheduler: six
collectors that translate the app's existing streams into
`AutomationEvent`s for `scheduler.onEvent`. Detection events ride the
Detection Event Store's flow, decoded by wire name into motion/sound/
tamper (unknown kinds dropped); power arrives from PowerManager as
charger connect/disconnect EDGES (seeded from the live state once at
start, so the current state never replays as a spurious edge) and
battery-percentage changes (the crossing verdict stays in the policy —
the wiring only forwards previous/current); illuminance changes come
from the Light Sensor Monitor's published lux flow, likewise
previous/current — with the deliberate asymmetry that a null published
reading RESETS the baseline: the sensor is demand-gated and publishes
null whenever its last gate closes, so the next reading is always a
first sample and reaches the scheduler as unknown→current (restarting
into darkness, or switching automation back on in darkness, fires
"light drops below" once with no crossing); the battery flow never
publishes null after its first level, so it keeps the last level as
the baseline; streaming start/stop edges
and the viewer 0↔≥1 edge come from StreamingManager's flows, likewise
seed-suppressed. The wiring also owns the production
AutomationSensorSnapshotProvider (see Automation Sensor Snapshot), so
the engine's entire Android surface is this one file plus the scheduler
hook — everything else in `automation/schedule/` stays pure and
JVM-tested.

### Automation Action Executor
**`automation/AutomationActionExecutor.kt`** — the one execution seam for
automation commands, shared by two front-ends so a broadcast command and a
scheduled rule can never drift apart: the AutomationReceiver (the external
broadcast surface) and the Automation Scheduler (which implements the
Automation Action Runner by delegation). Every action id resolves through
the Automation Action Catalog and routes through the app's shared seams —
Stream Toggle (via `BootResumePolicy`, the QS-tile verdict), Recording
Controller, Photo Capture Manager, CameraService, SirenPlayer with the
app's one SirenAutoStop timer — never a second implementation. no stream interruption; Camera-valued actions (`camera_*`, `torch`) merge
into the persisted CameraSettings via `mergeCameraSettings`, reading the
merge base from disk (`settingsDataStore.settingsFromDisk`), never the
shared flows' lagging `.value` — a save's share-in hop has no completion
edge, so the rule's next action would otherwise build on a stale base and
its persisted document would revert the rule's own earlier writes (the
issue #18 evening revert) — and the Settings Applier applies them in
place with
no stream interruption; `camera_lens` switches on Main, clamped into the
live lens inventory (empty inventory and a missing index skip silently);
`detection` writes the motion/sound toggles to the Settings Store; unknown
ids skip silently as the last gate. A public `runActions` runs this same
seam for the Automation Test — never journaled (no `lastFiredAt`, no
cooldown write), so a test fire leaves no schedule trace. Deliberately stateless and cheap to
construct — a front-end builds an instance per command against
MainApplication's lazy seam graph, so the composition root gains no new
member. The torch mode split is deliberate: see Torch (LIVE vs PERSISTED).

### Automation Test Controller
**`automation/AutomationTestController.kt` +
`automation/schedule/AutomationRestorePolicy.kt`** — the apply/restore
toggle behind the automation screens' "Run now" (issue #18 item 3). Arming
a rule is Mutex-serialized: restore whatever was armed before, snapshot the
restorable axes (persisted camera settings, the LIVE torch toggle from
`CameraService.isTorchOn` — the stored intent is stale whenever a live-only
writer moved the LED — with torch strength as the stored intent, stream and
detection toggles, stream state, recording-idle), run the rule's
actions through the Automation Action Executor's `runActions` — the shared
seam, so a test fire exercises exactly what a scheduled fire runs — and
publish the armed rule id (a StateFlow the app screen and the dashboard
mirror as `testArmedRuleId`). Restore is the pure policy's verdict: only
the axes the rule touched wind back, `siren` restores as a stop,
`recording` stops only if the controller was idle at arm time (a recording
the user started mid-test is the user's), `capture_photo` and unknown ids
restore nothing, and torch strength restores only when the rule drove it.
The restored camera settings the controller drives onto the live session
fold over `settingsFromDisk()` like the arm-time snapshot — the same
lagging-`.value` trap that would steer the just-rewound camera back to the
fired world.
Arming rule B restores rule A first — one armed test at a time — and the
armed state is deliberately in-memory only: the restore list exists to wind
back state this process changed, so a process restart simply leaves the
state where the test put it.

### Automation Rule Editor State
**`automation/RuleDraft.kt`, `automation/RuleDraftSaver.kt`,
`automation/RuleEditorState.kt`** — the automation rule editor's non-UI
half, extracted out of AutomationScreen so it is JVM-tested like the
Automation ViewModel's companion instead of stranded in composition. The
`RuleDraft` is the screen-local editing shape, a field-for-field mirror of
the Automation Rule (a third copy of the rule shape on purpose: the editor
mutates the draft freely and only the committed save projects to a rule,
which the sanitize pass then clamps); `new()` starts a fresh rule at 08:00
every day with the StreamDefaults cooldown/missed-window defaults (the web
editor's twin picks the same 08:00), `from`/`toRule` are the only
conversions. The Saver is the editor's rotation/process-death proof: the
draft serializes through the store's own Automation Rule Moshi codec —
same adapter, same persisted field names, so an in-flight snapshot written
by an older build still restores — and a corrupt snapshot degrades to
"editor closed", never a half-valid draft (`encodeRuleDraftJson` /
`decodeRuleDraftJson` are the testable pure halves; the Compose `Saver` is
the thin wrapper). `isAutoSentinelParam` decides whether a param row
renders the Auto toggle ("0" = the sentinel): the Automation Action
Catalog's `autoAtZero` flag is the sole authority — the screen's old
hardcoded fallback name-set is gone because the catalog fully covers it
(ISO and exposure time are exactly the two `autoAtZero` specs), unlike the
web client, which keeps a name-set fallback for its fetched-catalog
misses. `conditionWindowDaysMask` reads a time-window condition's
persisted day mask in the Motion Arming Policy bit convention, folding an
absent or unparseable value to the every-day default the catalog
documents. The cooldown and missed-window preset chips and the cooldown
display ceiling (the persisted bound allows a day; the slider stops at an
hour, a wider persisted value renders pinned at the ceiling) live here as
named constants instead of inline literals — the web client pins the same
preset lists, and each list's default rides the StreamDefaults constant
rather than a second literal. `moved` is the one spec-list reorder step
the editor's ↑/↓ buttons use. The web twin's half of this state lives in
`web/src/hooks/useAutomationRuleDraft.ts` (`createAutomationRuleDraft`):
the draft signals, catalog lookups, capped mutators with catalog defaults
on trigger switch / spec add, the dirty-by-structural-compare memo, the
WHEN/ONLY WHEN/THEN preview sentences, and `buildRule()` (the projection
that strips the per-dialog spec `key`) — extracted from
`AutomationRuleEditor.tsx`, which keeps the picker/Escape/save wiring, the
JSX, and the sub-renderers. The editor's live lux readout is
`web/src/hooks/useLuxReadout.ts` (`createLuxReadout(active)` over
`createVisiblePoll`: hidden-tab ticks skip, activation reads at once,
deactivation resets to the waiting verdict).

### Torch Strength Policy
**`camera/model/TorchStrengthPolicy.kt`** — the pure decisions for the API
33+ per-level torch: `CameraManager.turnOnTorchWithStrengthLevel` plus the
`FLASH_INFO_STRENGTH_MAXIMUM_LEVEL` characteristic (both Android 13 — not
CameraX's API-35-only `setTorchStrengthLevel` wrapper, which rides the
different `CaptureRequest.FLASH_STRENGTH_LEVEL` key) let a multi-level flash
run below full power, where `CameraControl.enableTorch` is binary.
`effectiveLevel` is the no-op ladder — every rung returns null, "don't call
the strength API; plain enableTorch already gives the user everything the
device can do": SDK < 33, no requested strength (the persisted default),
an unknown device max level, or a single-level flash (max ≤ 1); otherwise
the request clamped into 1..deviceMax. The device's real max always wins at
apply time — the catalog/persistence bound 1..8 (`MAX_REQUESTED_LEVEL`) is
what the settings layer may store, not an apply-time ceiling.
CameraService queries the bound camera's max level into a
`torchStrengthMaxLevel` StateFlow, drives the strength only while the torch
should be ON (the strength API switches the torch on as a side effect when
it was off), and re-asserts it on the same `applyCameraControls` seam that
keeps the binary torch alive across rebinds; `CameraSettings.torchStrength`
(null = device default) carries the persisted request, and the automation
editor caps its strength slider at the live device verdict. The verdict is
externally visible: `torchStrengthMaxLevel` rides `GET /api/system` (a
reported max of 1 is the binary-torch fallback — issue #16b's triage fact).
The camera-open strength call is the pinned residual: the API is CTS-exercised
camera-closed and documented `CAMERA_IN_USE` when the camera is in use, so
a reporter device with max > 1 whose logcat shows the "Torch strength
failed" line is a distinct in-session strength bug, not a max=1 HAL.

### Torch (LIVE vs PERSISTED)
**`automation/AutomationActionExecutor.kt` (`setTorchLive` vs the
scheduler's camera-settings path)** — two torch modes on purpose. The
receiver's SET_TORCH is LIVE deterrence: drive
`CameraService.setTorchEnabled` on Main, persist nothing — the persisted
setting may disagree with reality, which is exactly why a toggle computes
its target from the live `isTorchOn()` read, never the setting. A scheduler
`torch` action is PERSISTED: it converges
`CameraSettings.torchEnabled`/`torchStrength` through the Settings Store so
the Settings Applier applies it and a device restart or a settings
re-apply restores what the rule asked for. Detection deterrence stays LIVE
like the receiver; neither mode touches the other's semantics, and manual
LED control is unchanged.

### Notification Permission Policy
**`camera/model/NotificationPermissionPolicy.kt`** — the POST_NOTIFICATIONS
facts the setup checklist rides: `PERMISSION` and `REQUIRED_API_LEVEL`
(Android 13), with `isRequired(apiLevel)` deciding whether a notifications
item exists at all — below it notifications are implicitly granted and
onboarding's `SetupPolicy` omits the row. The old ask-once ladder (a budget
spent on the camera screen's first composition, a once-flag in
CameraViewModel, a launcher result ignored) is retired with the
`MicAccess.shouldAutoRequest` prompt it mirrored: the notification ask is
the user's tap in the guide or the Setup & permissions checklist, and its
verdict is a live probe in `SetupStatus` (not set up / declined / turned
off / switched off). `SetupAccess.NOTIFICATIONS` borrows the constant here;
see Setup Status.

### Connect Info Policy
**`camera/model/ConnectInfoPolicy.kt`** — the pure derivations the connect
sheet's composition used to inline: `currentPort(httpUrl)` (the port the
sheet's USB `adb forward` instruction quotes) and `isSecureHttp(httpUrl)`
(the case-sensitive `https://` gate for showing the TLS fingerprint). This
is a truth seam, not idealized URL parsing: the port slice is text after the
FIRST colon up to the FIRST slash, `toIntOrNull`-parsed (signs survive, no
range check) with `StreamDefaults.WEB_PORT` as the fallthrough — which means
every schemed URL (`scheme://host:port/path`, the only shape the Streaming
Manager builds, IPv4 or bracketed IPv6) resolves to the DEFAULT port, since
the slice starts at `//` and ends at its own leading slash. A custom server
port is quoted only from a scheme-less `host:port(/path)` string. The TLS
fingerprint itself flows through CameraViewModel (`tlsCertificateFingerprint`
— read once per sheet open); the screen no longer reaches around the
ViewModel into the app-scoped manager.

Two derivations for the guide's all-set page ride beside them.
`dashboardUrl(httpUrl)` is the same scheme and authority with the path
dropped (`scheme://host:port/`), null without both — a scheme-less
`host:port` string has no dashboard form and must never print as an address.
`isLoopbackUrl(httpUrl)` names the device itself (`localhost` in any case,
a `127.*` literal, `[::1]` or `0.0.0.0`, matched on the whole host and never
a substring), the placeholder the URL builders fall back to without a
network address: the page shows no address at all rather than that one
(see Onboarding).

### Gallery Session
**`gallery/GallerySession.kt`** — the app-scoped owner of the gallery's
soft-delete staging and warm decryption: the DeleteStagingPolicy instance,
the pending `stagedIds` flow, the undo, the one commit poller, and the
`decryptedPhotos`/`encryptedVideoIds` warm-decryption maps — the state the
gallery and viewer routes used to keep in two separate
NavBackStackEntry-scoped GalleryViewModels, where a stage done in the
viewer stayed invisible to the grid until commit and the sniff/decrypt pass
ran once per gallery route. One session shared by both routes' ViewModels
is the single staging truth; the ViewModels delegate to it and keep only
their own per-route UI state (selection, filter, search).
Commit-on-exit contract: leaving the GALLERY AREA is not an undo — the
gallery ViewModel's `onCleared` calls `flush`, committing whatever is still
staged immediately — while leaving the VIEWER deliberately does not flush,
so its staged ids stay pending with a live undo affordance in the grid. The
expiry poller (a 250 ms tick, one at a time, restarted per stage) is the
safety net for every staged id either way, and the pending set is
republished only after the store delete lands, so a committed item stays
hidden until its media is really gone. Threading: the mutators run on the
UI thread (via the ViewModels) while the poller and warm loop run on the app
scope — every policy access is serialized under one lock, replacing the old
Main-thread confinement.

### Session Demand
**`camera/model/SessionDemand.kt`** — one immutable record of what the camera
session is being asked to do: `previewRequested`, `exclusiveSessionRefCount`,
`keepAliveRefCount`, `isActivityForeground`, `currentPreviewView`. Before it
the five facts lived in five loose CameraService fields written one
statement at a time — a multi-fact writer (startPreview, stopPreview,
release) could be observed half-applied by the auto-recovery thread's
cross-thread arbiter consults. Every writer goes through the service's
`updateDemand` seam on Main, swapping the whole record copy-on-write;
`demandState()` maps a snapshot onto the arbiter's `CameraDemandState`. The
five named demand states are overlaps of the facts, not an enum — Unbound,
Preview-bound foreground, Preview-bound surface-detached, Headless
keep-alive, Exclusive-held — and a session sits in several at once (a
recording is Exclusive-held AND Headless keep-alive AND backgrounded).
Ownership is strict: RecordingService alone writes
`exclusiveSessionRefCount`; StreamingSession, PhotoCaptureManager, and
RecordingService share `keepAliveRefCount`; MainActivity's lifecycle
observer writes `isActivityForeground` (default `true` before the first
lifecycle event); the UI writes `previewRequested` and
`currentPreviewView` together. The preserved, documented decision:
`CameraService.release()` does NOT reset `keepAliveRefCount` — the stale
keep-alive after release is today's behavior on purpose.

### Selected Lens
**`camera/model/SelectedLens.kt`** — the one selected-lens fact: the
`CameraSelector` the next bind uses, whether it faces front, and its index
into the published lens inventory, published as one immutable value. The
three must move together because they describe one lens from three angles —
the former three-store version (a plain selector var plus two flows) could
half-update: the enumeration-failure fallback reset only the index, leaving
the selector and the facing stale. CameraService is the only writer (lens
selection, the switch fallback, both enumeration outcomes — each a single
atomic update); the lens row, the Web API's lens status, and the facing
mirror read the published flow. `isFrontCamera` and `selectedLensIndex`
are derived projections off the one fact — they can never disagree with
the selector.

### Torch State
**`camera/model/TorchState.kt`** — the LIVE torch fact as a sealed machine:
`Off` (also the state while no camera is bound — the live fact dies with
the camera session), `On(null)` lit at the device default brightness, and
`On(level)` lit at a strength the service actually drove through the API
33+ ladder. Distinct from the persisted
`CameraSettings.torchEnabled`/`torchStrength` pair, which is INTENT: remote
writers (the deterrence coordinator, `SET_TORCH`, and tests) flip the
live torch through `CameraService.setTorchEnabled` without persisting
(the Web API's `/api/camera/torch` persists `torchEnabled` after driving
the live torch, matching `/api/camera/zoom`),
so a settings read must not be mistaken for the torch's state.
CameraService is the only writer, fed from the bound camera's cameraInfo
torchState observation plus the strength it last drove; the pure
`TorchState.from` mapping keeps the machine JVM-testable, and
`isTorchOn()` derives from the same flow. The automation side's
LIVE/PERSISTED split (see Torch (LIVE vs PERSISTED)) rides this line.

### Torch Convergence Policy
**`camera/model/TorchConvergencePolicy.kt`** — the pure convergence and
rebind control-target verdicts behind `CameraService.applySettings`,
`setTorchEnabled`, and `applyCameraControls`:
- `resolveApply` decides whether an incoming `CameraSettings` apply touched
  the torch pair (`torchEnabled`/`torchStrength`, cold start, or an explicit
  `torchIntent`) and, when untouched, leaves any active `liveTorchOverride`
  ephemeral without promoting it to disk (keeping the live LED intact via
  `resolveControlTarget` while never turning temporary deterrence into a
  persisted startup state), or skips dark-side convergence while no camera is
  bound, while a bind settle window (`torchSettlePending`, cleared only by a
  `forceFocusReapply = true` post-bind rung / `OPEN` edge or an observed `ON`)
  is open, or while an async hardware drive (`pendingHardwareTorchTarget`) is
  still in flight.
- `resolveControlTarget` lets live-only `setTorchEnabled` flips survive
  camera rebinds (stream start/stop, recovery, lens/resolution/FPS changes)
  at device-default brightness (`strength = null`), while clearing the
  override on explicit persisted torch writes or full session unbind.

### Rule Vocabulary
**`automation/schedule/AutomationRuleEnums.kt`** — the typed forms of the
rule graph's stringly fields: `AutomationTriggerKind` (one constant per
Automation Trigger Catalog id; unknown wire ids fold to `TIME_OF_DAY`),
`ConditionMode` (`ALL`/`ANY` — anything not exactly `"any"` folds to `ALL`,
the stricter semantics), and `MissedRunPolicy` (`CATCH_UP`/`SKIP`/`WINDOW`;
unknown folds to `CATCH_UP`, the historical behavior). Each enum carries
its exact canonical wire id (`id`), a tolerant parse, and a `WIRE_ADAPTER`
that writes `enum.id` — the same string the String fields held, so the
persisted-rule JSON and the web API stay byte-compatible across the
stringly→typed conversion. `AutomationRuleJson` (same file) is the one
Moshi instance for the rule graph: AppJson plus the three wire adapters;
adapters built from plain `AppJson.moshi` would fall through to Moshi's
name-based enum encoding and emit `"TIME_OF_DAY"` — a wire break — so no
rule-graph surface (the store codec, the draft saver, the
`/api/automation` handler) may serialize through the bare instance. Name
note: the former `AutomationRuleJson` DTO clones are gone (see Automation
Rule); the object is the Moshi instance, not a data clone. RuleDraft keeps
wire strings and converts at the boundary; the catalogs stay the
parameter-schema authority — the enums are the decode/compare form.

### Store Hydration (the default-first race)
**`data/SettingsDataStore.kt`** — cross-cutting rule for every consumer of
the store's flows. The shared flows (one per descriptor, memoized by the
store's `shared(pref)`) are `stateIn(Eagerly, default)`: the eager
collector STARTS immediately, but the flow's VALUE holds the descriptor
default — the empty/zero placeholder — until DataStore's first disk read
lands (the store's KDocs call this the default-first race). Subscribing
replays that current value, so a first emission — and any `.value` read —
is never a hydration signal; the shared flows are for rendering (the
settings screens' source, Web API handlers), not for acting.

Acting consumers read through the store's placeholder-free capability:
`live { … }` collects a deduplicated projection of one
`SettingsDocument` over DataStore's `data` flow, which suspends until
the first disk read lands and then emits the cached document — so a
`live` rule's first value is the persisted truth and it can never act
on a default nobody persisted (the Settings Applier's rules,
`KeepAwakeController`, and `CaptureSource`'s audio seed all ride it).
Whole-document acts take one untorn `read { … }` pass, or a one-line
`*FromDisk()` twin over it: the Automation Test Controller's arm-time
snapshot, the Automation Action Runner's merge base, the boot receivers'
startup-critical reads, the onboarding gate's first-run decision.
`SettingsDataStoreLiveTest` pins the DataStore behavior this rests on —
first `live` emission is disk truth under a parked share-in, `read {}`
is untorn, `shared(pref)` identity — so a DataStore upgrade cannot
silently break it. Everything else is still forbidden, and review rejects it: a flow's
first value, a positional or value skip, a `hydrated` flag that only
orders the read, and content heuristics — equality with an earlier
snapshot mis-classifies any write landing inside the window (a wholesale
deletion can empty the shared flow while the snapshot read a nonempty
list, and the StateFlow's dedupe never re-fires the check, wedging the
latch shut forever), and non-emptiness cannot classify the empty cases
— exactly the placeholder/truth ambiguity. The worked example stays the
rules mirror's readiness latch: `LocalAutomationSource.rulesReady` is
anchored on the disk twin (wake-up flow plus disk re-read — correct
there, because the mirror is a StateFlow other code reads `.value`
from); `LocalAutomationSourceTest` pins the value contract (a
placeholder replay never arms; an empty persisted list is a hydrated
verdict; the deletion window arms through the disk re-consult). Where a consumer's only
harmful act on a value is a *change*, the baseline is the cheaper anchor:
the Web Auth Gate's expiry policy takes the first value it is handed as
its starting point and tightens sessions only on a later off → on flip —
sound there because a session the saved flag forbids cannot be on disk
(Web Auth Gate, "Per-account expiry").

### Onboarding
**`onboarding/` (OnboardingGate, OnboardingPolicy, OnboardingViewModel,
OnboardingScreen, OnboardingComponents, OnboardingPages,
LocalNetworkPermission)** — the first-run guide: what LensCast is, what it
can do, and the required and optional permissions asked in context and
validated live. Every ask follows info → ask → validate, and nothing blocks —
Skip on every page except the last (its Start button already is the exit, so
a Skip beside it would offer the same action twice; the hidden Skip is
mirrored by a spacer so the step counter stays centered), Back from the
second (the system back on the first leaves too), a "continue without" exit
under every required ask, and the actions pinned below a width-bounded
scrolling column (`widthIn(max = 560.dp)` — the cap must precede
`fillMaxSize()` in the modifier order or it can never narrow, and the whole
guide, chrome included, centers inside it) so an exit is on screen at any
font scale or screen width. Users can also replay
the guide anytime from Setup & permissions via `Routes.ONBOARDING` without
altering `OnboardingGate`.

The gate decides once per process. `OnboardingGate.pending` is null while
the decision is in flight (MainActivity composes the themed surface and
nothing else — the frame is held rather than flashing either surface), true
while the guide shows, false once the app is the surface. The decision is
"not completed off the DISK twin, and a fresh install" — never the shared
flow (Store Hydration: the replayed default would show the guide to every
upgrade for the length of the race). Fresh means
`lastUpdateTime − firstInstallTime ≤ FRESH_INSTALL_WINDOW_MS` (10 minutes —
a store build's auto-update landing minutes into a fresh install is still
that new user); an upgrade owes nothing and is marked complete on the spot,
so the decision never runs for it again. `MainApplication`'s package-info
read fails OPEN to the skippable guide. `complete()` flips the surface at
once and persists second. New installs only: an upgrade gets the
Finish-setup card and the Settings entry, never the guide.

The walk (`OnboardingPolicy.kt`'s `CameraValidationPolicy.pages(env)`) is
Welcome → Highlights → Camera → Local network → Optional → All set, the
local-network page only while `LocalNetworkPermission.isRequired` holds (API
level and targetSdk both 37 or later — built now and inert until the
targetSdk bump, with the permission itself deliberately absent from the
manifest until that same bump: declaring it below target 37 opts into
Android 16+'s Local Network Protection enforcement and silently
blackholes LAN traffic while loopback stays up — issue #39), and the
optional page whenever `SetupPolicy.optional(env)`
is non-empty. `OnboardingScreen` owns the wiring (the launchers, the
lifecycle re-probes, the ViewModel) and respects `rememberReducedMotion()` on
page transitions; `OnboardingComponents` and `OnboardingPages` hold the
reusable chrome/scaffold and individual pages; `OnboardingContent` is the
stateless rendering the tests compose. `OnboardingViewModel` owns only the
page index, the camera validation, lens-switch availability, and the all-set
page's address line (refreshed on entry, resume, and when advancing to
All set) — every verdict is Setup Status's. An ask fires on the user's tap
alone (`request` records the asked marker, then launches), and the dialog's
answer is never the verdict: each launcher result and every ON_RESUME
re-probes, so a grant made in system Settings after a permanent denial starts
the camera validation by itself. An ask page offers exactly the one action
its verdict still allows (Allow, Try again, or Open settings) beside its exit.
The optional page groups Notifications, Microphone, and Background streaming inside
one card via `OptionalAccessRow` and `runSetupItemAction` (showing an Allowed
badge once granted and inline status hints only when an item needs attention) so
they can be enabled in place or skipped freely. Under that card it carries the
resume-on-boot switch (`ResumeOnBootCard` with concise onboarding copy: the
Settings row's `SwitchSetting` in the access cards' chrome, the store's
`resumeStreamsOnBoot` through the ViewModel) — a plain preference, not a
`SetupAccess`: nothing to probe, no verdict chip, no ask count, and it stays
out of the readiness counts; `SettingsApplier`'s boot receiver gate collector
folds the write into the component state exactly as a toggle from Settings
would.

The camera page validates the grant with a real preview: the page's
preview slot is bound for exactly as long as it is composed (a
`DisposableEffect` keyed on the retry). `openCamera` initializes
`CameraService`, starts the preview and folds `cameraOpenObserved` with
`cameraState` into `CameraValidation`; `releaseCamera` drops the preview
demand, and only for the binding's own token — a stale release from a
superseded binding is ignored, so a fast leave-and-return cannot cancel the
live validation. While opening, the preview frame shows a progress overlay;
once `Open`, it displays a `LIVE` badge and an optional camera-switch button
(`switchCamera()`). The grant the guide wins is the camera screen's: nothing
asks again. A user who skipped the ask lands on the camera screen's
`CameraPermissionRequest`, which is verdict-aware off the same Setup Status
(the rationale + Grant permission, the consequence + Try again, or Open
settings) and re-probes on resume. The all-set page prints the dashboard
address (`ConnectInfoPolicy.dashboardUrl`, never a loopback one) with
one-tap clipboard copy (`UrlClipboard`), shows an offline Wi-Fi hint when no
address exists, summarizes core/optional readiness via `SetupPolicy.readiness`,
warns while the dashboard answers anyone (no password and no API token), and
names where optional steps wait.

Follow-ups, deliberately outside the change that introduced the guide:
device validation of the local-network page at the targetSdk 37 bump (it
has unit and Robolectric coverage only — the permission cannot be exercised
on a device before then), and a point-of-use microphone ask when an audio
feature starts without the permission (today that path is warn-and-degrade,
see Mic Access).

### Setup Status
**`onboarding/` (SetupPolicy, SetupStatus, SetupRemediation,
SetupChecklistScreen, FinishSetupCard)** — the one permission model every
setup surface reads: the guide, the Setup & permissions screen, and the
camera screen's Finish-setup card and request surface. Each access is info
(what it unlocks) → ask (one button, on the user's tap) → validate (the
live verdict). One vocabulary and one truth on purpose — the guide, the
card and the camera screen would otherwise keep separate once-flags and a
dead "Grant permission" button after a permanent denial.

`SetupAccess` is a line of the checklist — CAMERA, LOCAL_NETWORK,
NOTIFICATIONS (API 33+ only, `NotificationPermissionPolicy.isRequired`),
MICROPHONE, BATTERY_OPTIMIZATION. Required: the camera, plus local network
where it is enforced; optional: the rest. `SetupVerdict` is where a line
stands: GRANTED / NOT_ASKED / DENIED / PERMANENTLY_DENIED / DISABLED. The
runtime ladder reads three facts in order — granted; else a rationale
showing → DENIED (the dialog still shows); else two asks without a grant
between them → PERMANENTLY_DENIED (the platform never shows the dialog
again — only Settings can grant); else NOT_ASKED. The platform cannot tell
"don't ask again" from a dismissed request or an expired one-time grant
(`shouldShowRequestPermissionRationale` is false for all of them), so the
ask COUNT is the ONE persisted fact of the model — incremented the moment a
request launches, one per access, never for the battery exemption (a
special access: the system's dialog shows every time, so it is GRANTED or
NOT_ASKED with no ladder) — and it resets to zero whenever a probe sees a
grant, because a grant ("while using the app" or a one-time one) clears the
history it leaves behind: an expiry must reopen the dialog, not read as a
double denial. Both counter moves go through the store's atomic seam — the
increment is a read-modify-write inside ONE `dataStore.edit` pass
(`incrementCameraPermissionAsked` and siblings), and the reset guard reads
disk truth (`...PermissionAskedNow()`), never the shared flows' `.value`:
two asks can overlap on one scope and a resume can land before a write
propagates, and either stale read would lose the count the ladder reads
(device-observed: two declines once persisted a single ask and the surface
fell back to the plain request). A held
notification permission with notifications switched off is DISABLED, fixed
only in the notification settings. Everything else is re-probed: a grant
expires, Settings revokes, the notification toggle flips. Each verdict maps
to exactly one `SetupAction` (ALLOW, TRY_AGAIN, OPEN_APP_SETTINGS,
OPEN_NOTIFICATION_SETTINGS — NONE when granted, so a granted row carries no
button), and `SetupItemState` derives both it and `pending` from the
verdict, so no surface can pair a verdict with the wrong action.

`SetupStatus` is app-scoped (on `AppGraph`): `items` is the pure
`SetupPolicy.items(env, snapshot, askedFlags)` fold over the latest
`SetupProbeSnapshot` and the four asked flows, re-emitted when either side
moves. The snapshot is never seeded — `items` is null until the first
`refresh(probes)`, because a probe pass without an Activity reads every
rationale as false and would misread a one-time decline as a permanent
denial. MainActivity runs the first pass in onCreate, before any
composition, and again on every resume — the one refresh point that covers
a return from system Settings, an expired one-time grant and an auto-reset
— and every launcher result re-probes as well. `SetupProbes` is the
interface (`AndroidSetupProbes` is the app's; the Compose tests inject
their own facts) and `SetupRemediation` builds the two Settings intents.

The surfaces hold no state of their own. `SetupChecklistScreen`
(`Routes.SETUP`, local-only) renders a top `SetupReadinessCard` (progress
and readiness summary from `SetupPolicy.readiness`), then the guide's
replay card (`ReplayGuideCard` → `Routes.ONBOARDING`, named "Replay setup
guide" so it reads as what it does, placed under the summary where it is
seen without scrolling, and null-gated like the nav graph's entry so a
paired device's settings render none), followed by the live
items via shared `SetupAccessCard` — the required rows under their header,
the optional ones under theirs, an empty group prints no header — then the
optional group's `ResumeOnBootCard` (the guide's optional page's card,
`SetupWidgets`: the Settings › Background & display switch in the access
cards' chrome — a plain preference over the store's `resumeStreamsOnBoot`,
so no chip, no action and no part in the readiness counts; the screen
writes the store from a composition scope and the Settings Applier folds
it into the boot receiver gate), and runs a
row's one action through shared `runSetupItemAction`: a Settings intent, the
battery exemption dialog, or the permission launcher right after `markAsked`.
Below the accesses, "Make it yours" lists the configuration the guide
introduced as tap-through rows (`SetupConfigRow`: each app-settings row
names the section its setting lives in — an `AppSettingsSection`, carried on
`Routes.APP_SETTINGS`' optional `section` query argument — except the geotag
row, which opens the camera settings). `AppSettingsScreen` lands its list on the named
section once per visit (saved across recreation, so a rotation never lands
again over the user's own scrolling): the sections carry their enum as the
lazy item `key`, and `LazyListLanding`'s `scrollToItemKey` finds the item's
index by paging — it cannot be known ahead of time, since the items above a
section come and go with the build flavor and the paired device's
capabilities. `FinishSetupCard` sits on the camera screen under the top
overlay, in local mode only, while `SetupPolicy.shouldShowCard(items,
dismissed)` holds (something pending and not dismissed): the count, required-
pending emphasis (`hasRequiredPending`), Review as the way in, and a
labelled dismissal that persists for good.

## State Machines

Every state machine below has a named owner type — the type that alone
writes it; pure verdicts over raw facts live in `*Policy`/`*State` files
with JVM tests. Flows publish single truths — mirrors are derived, never a
second hand-written copy — and wire/persistence formats are byte-compatible
contracts.

### Camera

| Machine | Owner (type) | File | States | Invariant / notes |
| --- | --- | --- | --- | --- |
| `CameraState` | `CameraViewModel._cameraState` — sticky overlay over `CameraService`'s flow | `camera/model/CameraState.kt` | Idle / Initializing / RequestPermission / Ready / Error | sticky filter drops an incoming Idle, and a service Error while RequestPermission stands (see Deliberately implicit) |
| `StreamStatus` | `CameraViewModel._streamStatus`, built by the Status Snapshot Builder | `camera/model/CameraState.kt` | 7 booleans (isActive, isWebActive, isServerRunning, isAudioActive, isRtspActive, isWebEnabled, isRtspEnabled) + urls, clientCount | the boolean cluster as one typed snapshot; folded by the dashboard verdicts |
| `ServerStatusTier` / `StreamShutterContainer` / `WifiBannerVariant` | `CameraDashboardPolicy` verdicts | `camera/model/CameraDashboardPolicy.kt` | LIVE/READY/OFFLINE; RECORDING/ENABLED/DISABLED; STREAM_ACTIVE/STREAM_IDLE | pure folds over the StreamStatus cluster; the screen maps tiers onto colors and strings |
| `RecordButtonTier` | `CameraDashboardPolicy.recordButtonTier(RecordingState)` | `camera/model/CameraDashboardPolicy.kt` | IDLE / SCHEDULED / RECORDING | visuals only — the tap verdict stays `RecordingToggle.decide`'s |
| `CountdownState` | the CameraViewModel countdown job (only writer) | `camera/model/CountdownState.kt` | Idle / Counting(secondsRemaining) / Firing | self-timer; the initial Counting is written synchronously before the job launches (immediate-cancel race fixed); the settings mode flipping OFF cancels |
| `SelectedLens` | `CameraService` (only writer) | `camera/model/SelectedLens.kt` | selector / isFront / index as one fact | the enumerate-failure fallback resets all three; `isFrontCamera`/`selectedLensIndex` are derived projections |
| `TorchState` | `CameraService` (only writer) | `camera/model/TorchState.kt` | Off / On(strengthLevel?) | LIVE truth — persisted settings are intent, remote writers drive live only; unbound ⇒ Off |
| `QuickSettingsUiState` | CameraScreen (`remember`, the three transitions) | `camera/model/QuickSettingsUiState.kt` | Collapsed / Expanded / Sheet(setting) | sheet-open ⇒ bar-expanded structurally; intentionally does not survive rotation |
| `ZoomIndicatorState` | CameraScreen `zoomIndicator` (the gesture writes and the retire timer both land here) | `camera/model/ZoomIndicatorState.kt` | Hidden / Visible(ratio) | the whole state is the retire effect's key, so every pinch write re-arms the hide deadline — the retired flag+float pair's exit transition was dead and the pill never left the viewfinder |
| `SessionDemand` | `CameraService` via `updateDemand` (Main only) | `camera/model/SessionDemand.kt` | previewRequested / exclusiveSessionRefCount / keepAliveRefCount / isActivityForeground / currentPreviewView | ONE immutable record swapped copy-on-write; `demandState()` maps it to the arbiter's `CameraDemandState`; `release()` intentionally does NOT reset keepAliveRefCount (documented decision); `startPreview` is the arbiter's Noop too |
| `SpiritLevelMonitor.Registration` | `SpiritLevelMonitor` (private) | `camera/SpiritLevelMonitor.kt` | Attached(sensor) / NoSensor / Detached | "registered" is derived from the two gates, not stored; the no-accelerometer verdict is memoized |
| `LightSensorMonitor.registered` | `LightSensorMonitor` (lock-confined Boolean) | `camera/LightSensorMonitor.kt` | Registered / Unregistered over the demand gates (automation / overlay+stream/preview / dashboard — SSE count or status-poll pulse / editor open) | registration re-derives from the gate booleans per flip, one register/unregister per edge; the last close resets the published lux AND the smoother state — a stale reading never survives a gate close, so the next reading is always a first sample |
| `StreamStartOutcome` | `StreamToggle` | `camera/model/StreamToggle.kt` | Started / Stopped / Disabled / StartFailed / BeginFailedRolledBack | the gate→start→begin→rollback ladder, exactly once; a failed session begin rolls back the just-started output |

### Capture

| Machine | Owner (type) | File | States | Invariant / notes |
| --- | --- | --- | --- | --- |
| `RecordingState` | `RecordingController.state`; RecordingService reports via `onService*` | `capture/RecordingController.kt` | Idle / Scheduled(startAtMs, config) / Recording(startedAtMs, config, finalizing) | the only public truth about recording (see Recording Controller); no optimistic copies anywhere |
| Recording start verdict | `RecordingController.start` — verdict, bookkeeping, and launch in one lock turn | `capture/RecordingController.kt` | `RecordingStart`: Accepted / AlreadyActive / StillFinalizing / StartDenied | reads the state and two lock-confined marks: `startInFlight` (a start on its way to the service → AlreadyActive) and `stopRequested` (set by `stop()` over a live Recording OR an unconfirmed `startInFlight` → StillFinalizing, and `extendTo` returns false, until `onServiceStopped()` retires both); a refused start cancels nothing; StartDenied leaves nothing in flight, and a scheduled fire or repeat launch whose launch is refused returns to Idle (for schedule) and records `lastFailure` (issue #31 + follow-up) |
| `RecordingController.lastFailure` | `RecordingController` (`onServiceFailed` + refused schedule/repeat launch) | `capture/RecordingController.kt` | `null` / `RecordingFailure(reason, detail, atMs)` | monotonically increasing `atMs`, never cleared across later recordings; clients detect new failures by comparing `atMs` |
| `TimelapseState` | `CaptureViewModel` (only writer) | `capture/model/TimelapseState.kt` | Idle / Running / Done(TimelapseComposer.Result) | Running is re-asserted per run, so a previous run's Done never leaks |
| `IntervalCaptureState` | `CaptureViewModel` (only writer) | `capture/model/IntervalCaptureState.kt` | Unknown / Running(snapshot) / Stopped | Unknown = the WorkManager snapshot not yet observed; the Start button renders disabled-with-progress until observed |
| `DownloadedModelStore.State` | `DownloadedModelStore` (`requestDownload`, idempotent; one instance per model — `DetectionModelSpec` / `AudioModelSpec` — held by `MainApplication`, so each model's flow is independent) | `capture/ml/DownloadedModelStore.kt` | NotDownloaded / Downloading(progress) / Ready(file) / Failed(reason) | a Ready that fails its size-then-digest re-check is demoted, never wedged; both instances share the `models` directory under distinct file names, and the shared `wireFields` maps either instance's state |
| Continuous-loop rearm discipline | `ContinuousRecordingController.decideIdle`/`tryArm` | `capture/ContinuousRecordingController.kt` | a live suppression always keeps exactly one wake-up scheduled | a second chain break inside a suppression window retargets the pending job (`scheduleRearm` cancels+replaces) — the old `rearmJob == null ? ScheduleRearm : Noop` left the stale job aimed at the old deadline; its fire failed `canArm` and the loop sat Idle with no flow emission ever coming, silently dead |
| Photo capture completion invariant | `PhotoCaptureManager.takePictureCallback` wrappers | `capture/PhotoCaptureManager.kt` | — | history is best-effort; the use-case release and the caller's completion signal are unconditional — a history throw used to leak the photo use-case slot and hold AutomationReceiver's goAsync window until the OS timeout |
| Photo session rebuild invariant | `PhotoCaptureSessionPolicy` (consulted by `CameraService.acquirePhotoCapture` / `releasePhotoCapture`) | `camera/model/PhotoCaptureSessionPolicy.kt` | — | a photo rebuilds the camera session only while no photo, stream or recording holds it — the first acquire of a keep-alive span and the release that ends it; a photo joining a held, live session rides it (CameraX queues overlapping captures itself) — every photo rebuilding twice is how a background auto-photo used to fail the user's in-flight shutter press |
| RecordingService destroy rescue | `onDestroy` | `capture/RecordingService.kt` | — | sets `retired = true` first, then `Phase.Recording` and `Phase.Finalizing` share one teardown ladder (stop recorder only when not already stopping, delete temp, `releaseHolds()`, report `onServiceStopped` once); any late `onFinalized` while `retired` logs and returns without touching holds, files, or controller (clip history still unwritten, as today) |
| `LoopState` | `ContinuousRecordingController` (lock-confined, the only writer) | `capture/ContinuousRecordingController.kt` | Dormant / Maintaining(ours, graceIdleSinceMs) / Suppressing(untilMs) | the armed/armedByUs/suppressedUntilMs/idleSinceMs cluster as one machine; the `ours` update formula keeps its deliberate `\|\|` (a foreign takeover over an ours-chain still reads ours — the disable-time teardown then stops the foreign recording — and a config-equal recording adopts the loop's own late repeat re-start); entering Maintaining drops a suppression stamp, provably decision-identical (post-wave-6 a pending rearm always targets the current stamp, so the only armed-side stamp read — tryArm's rider — sees ≤0 remaining); `rearmJob`/`graceJob` stay beside it (`rearmJob` deliberately outlives Suppressing: its fire over a live user recording is the quiet no-op that keeps exactly one wake-up); `ours` is claimed only on an accepted start — the start commit and `tryArm` write it after `start` answered `RecordingStart.Accepted`, so a refused arm never makes a user's recording the loop's to stop |
| RecordingService `Phase` | `RecordingService` (private, main-thread-written) | `capture/RecordingService.kt` | Idle / Recording / Finalizing | the boolean cluster's shadow of `RecordingController.state` (the service never holds Scheduled); (Recording ∧ Finalizing) is unreachable by construction, so the onDestroy rescue and the stopRecording guard are exhaustive `when`s with exactly the old predicates — stop during Finalizing still re-reports `onServiceStopped` (the idempotent no-op that keeps a stale stop from wedging the controller); `pendingTempFile` stays a plain field (its IO-coroutine writes are deliberate, not machine state) |
| Recording hold ledger | `RecordingService.holds` (private `EnumSet`, main-thread-written) | `capture/RecordingService.kt` | a subset of RECORDING_AUDIO / KEEP_ALIVE / EXCLUSIVE_SESSION / RECORDING_BIND | what this recording took and has not given back: each hold is recorded as it is taken (the bind BEFORE `bindRecording()`, because a refused bind leaves the standard session unbound), and `releaseHolds()` — the one ladder a finish, a failed start, and a destroy mid-recording or mid-drain share — gives back exactly the ledger, each step best-effort, so a re-run is a no-op; Idle means an empty ledger. Issue #30: the unconditional ladder dropped the live stream's keep-alive, ended a session it never began, and rebound the stream's camera on a start that never touched the camera |
| `MotionEpisodeTracker` | `MotionGridPipeline` (single-threaded by contract: the detector's frame thread, or the replay harness) | `capture/motion/MotionEpisodeTracker.kt` | inactive / active (`active`) | opened by 2 hits in the last 3 samples, closed by 3 quiet samples in a row; `reset()` clears the hit history too, so a re-seed — a new frame shape, `reset()`, or the detector's way in from disabled — never opens on stale hits. A START edge is the only moment motion is reported to the coordinator (see Motion Detection), which folds the episodes of one visit into a session — the former detector fired on every frame whose tile delta breached the threshold outside the cooldown, so a continuous mover re-fired once per cooldown window |
| `MotionGateTracker` | `MotionGateTracker` (single-threaded by contract: every transition under the Detection Coordinator's `mlLock`) | `capture/model/MotionGateTracker.kt` | idle / a look (booked or in flight, 0–1 strikes), optionally with a re-check armed beside it | two misses in a row suppress and arm a re-check, and every suppressed re-check arms the next; a look with no verdict passes unlabelled; a newly admitted episode takes a booked or in-flight look over; `onCheck` lends an open motion session that same look, or none when one is already under way; every step carries its look's token, so a stale frame result or timer does nothing (see Motion Gate Tracker) |
| `MotionSessionTracker` | `MotionSessionTracker` (single-threaded by contract: every transition under the Detection Coordinator's `sessionLock`) | `capture/model/MotionSessionTracker.kt` | closed / open, with or without its deadline's look under way; one clip at a time (none, starting, live), outliving the session that started it | opens on the first motion that becomes an event and alerts once; a trusted arrival (gate off, or a pass) restarts the quiet time, an unverified one moves the clip only; at the deadline unverified motion gets one look — a pass starts a new quiet time, a miss closes — and the deadline is handed over once; a suppression closes; `closeNow` is the forced close, clip with it; a segment that ended on time rolls over while motion is still being seen; every timer carries a generation (see Motion Session Tracker) |

### Gallery

| Machine | Owner (type) | File | States | Invariant / notes |
| --- | --- | --- | --- | --- |
| `GallerySession` | app-scoped `GallerySession` | `gallery/GallerySession.kt` | DeleteStagingPolicy + stagedIds + commit poller; decryptedPhotos / encryptedVideoIds warm maps | one truth shared by the gallery and viewer routes; commit-on-exit lives in the gallery VM's onCleared, the viewer never flushes |
| `SelectionState` | `GalleryViewModel.selection` (private) | `gallery/GalleryViewModel.kt` | active / ids | `selectMode`/`selectedIds` are derived maps; zero-selected-with-mode-on is kept behavior |
| `UndoSnackbarState` | `GalleryViewModel.undoSnackbar` (derived from stagedIds) | `gallery/GalleryViewModel.kt` | stagedIds snapshot at snackbar show | Undo unstages exactly the snapshot, never the live set |
| `ResolvedMedia` | `resolveViewerMedia(filePath, encryptedAtRest)` | `gallery/GalleryMedia.kt` | PlainFile / SchemeUri / EncryptedVideo / Missing | encrypted wins by TYPE — ciphertext never surfaces as a plain model |
| `ViewerSyncEffect` | `ViewerSync.reduce` / `onDelete` | `gallery/ViewerSync.kt` | JumpTo(index) / AnimateTo(index) / Pop | the first resync of a fresh viewer jumps, later ones animate; NavigationGraph executes it |

### Streaming

| Machine | Owner (type) | File | States | Invariant / notes |
| --- | --- | --- | --- | --- |
| `RunState` | `StreamingServer` (private) | `streaming/StreamingServer.kt` | NeverTried / FailedStart / Running | dirty-stopped retryability: a throwing stop leaves FailedStart so the next stop runs and the release is retried |
| `MediaCodecEncoderHarness.Phase` | the harness (behind `AacEncoder`/`H264Encoder`) | `streaming/rtsp/MediaCodecEncoderHarness.kt` | Idle / Running / Draining | Draining = the AAC EOF path's stop: loops exited, codec still live until the next stop/start releases it — the phase the old boolean could not represent, which leaked one codec per mic restart |
| `WsMediaRoutes.CachedVideoConfig` | `feedVideo` (encode thread) swaps one volatile record | `streaming/ws/WsMediaRoutes.kt` | no-config / AvcConfig / HevcConfig as one immutable record | a WS handshake reads either the whole AVC or the whole HEVC config — the retired four-field cluster could be read torn mid codec flip and hand the client a config its decoder rejects |
| `ForegroundMode` | `StreamingService.foregroundMode` (@Volatile) | `streaming/StreamingService.kt` | None / ServerOnly / Streaming | bookkeeping of the last successful typed foreground start; the failed-reassert stopSelf sharp edge is documented and unchanged |
| `Credentials` | `WebAuthGate` (private) | `streaming/WebAuthGate.kt` | nullable admin / viewer pairs | a blank half clears the whole pair (the blanking convention, now structural) |
| `SessionPhase` | `WhepSessionRegistry` (per entry) | `streaming/whep/WhepSessionRegistry.kt` | Awaiting / Connected / Disconnected | the per-phase reap deadlines are byte-identical to the old thresholds |
| `PushPhase` | `PushOutput.phase()` (derived) | `streaming/PushOutput.kt` | Idle / Connecting / Reconnecting / Connected / Refused | derived from wireName × active — distinguishes refused vs reconnecting; the /api/status wire strings are unchanged (OpenApiSpec-pinned); the lifecycle transitions serialize on one `transitionLock` (concurrent starts used to leak a live publisher nobody could stop; a stop between a restart's legs resurrected the output) and a superseded handle's statuses are dropped at the sink |
| `TalkbackPhase` | `AudioStreamingManager.talkbackPhase` (one @Volatile write per entry point) | `streaming/TalkbackPolicy.kt` | Idle / Clip(untilMs) / Held(owner, untilMs) | the half-duplex silence verdict, read once per chunk — the retired isTalking/talkUntilMs/uplinkStreaming trio raced both ways: one chunk leaked past a PTT open, and a lost update un-muted the mic for a whole clip and echoed the talker's voice to every audio subscriber |
| `DiscoveryRegistrationPolicy` verdicts | `ServiceDiscoveryManager` (@Volatile listeners, `rtspAdvert` change detection) | `streaming/DiscoveryRegistrationPolicy.kt` | no-advert / advert(port, path, auth) | unregister keys on the listener, not a flag — a stop landing before the async registration confirmed used to ghost the advert until process death and mint a duplicate on the next start; a re-invocation with changed params re-registers, so the TXT auth attribute follows the truth |
| WhepServer reap loop | `reapJob: Job?` (start/stop own it) | `streaming/whep/WhepServer.kt` | armed / cancelled | a start after a stop relaunches — the old once-only flag over an immortal loop was correct only by accident |
| `EncodedStreamPolicy.needsEncoderBuild` | `EncodedStreamHub.startLocked` guard | `streaming/EncodedStreamPolicy.kt` | Stopped / Running / Running·encoderless (retryable) | a permanent reconfigure failure nulls `activeEncoder` (and so does `stopLocked`), so the ≤500ms frame-path refresh rebuilds — the old wedge left a black pipeline that `isRunning()` reported live, unrecoverable until every sink deactivated |
| `LatestFrame` | `MjpegStreamPump` (private) | `streaming/MjpegStreamPump.kt` | (jpeg, version) | swapped atomically on every `updateFrame`; readers compare versions |
| `isStreaming` | `StreamingManager` — derived combine of five active mirrors | `streaming/StreamingManager.kt` | Boolean | mirrors written by their owners at the transition itself (`onActiveChanged` seams); `updateStreamingState` deleted; `isLiveStreaming()` is the same predicate |
| `applyEcoIdleState` | `StreamingManager` (single writer) | `streaming/StreamingManager.kt` | `EcoIdlePolicy.State` + lock-free `ecoIdleActive` volatile | the only writer of the pairing; the volatile write is the publish step (see Eco Idle Policy) |
| ClientSession `isPlaying` | `RtspServer.ClientSession` (private `SessionState`) | `streaming/rtsp/RtspServer.kt` | INIT / READY / PLAYING | `isPlaying` is derived (`state == PLAYING`); teardown and write failure drop to INIT so the send gates stop; the sub SETUP write is demote-safe (INIT→READY only — a SETUP during PLAYING used to demote it and freeze the main stream until a re-PLAY) and TEARDOWN clears the sub SETUP gate, so describe() stops advertising a torn-down /sub |
| `RtspSendPolicy.OfferVerdict` | `RtspServer.ClientSession.enqueueAu` (drain thread, per offer) | `streaming/rtsp/RtspSendPolicy.kt` | (dropCount, rearmKeyframe, requestKeyframe) | drop-oldest whole AUs at the 8-AU bound, never the incoming AU; re-arm on drop except when the incoming AU is the keyframe itself; keyframe requests under the 1000 ms cooldown (sustained congestion must not drive the encoder all-intra) |
| ClientSession writer lifecycle | `RtspServer.ClientSession.writerThread` (@Volatile `Thread?`) | `streaming/rtsp/RtspServer.kt` | absent / alive / dead-until-re-PLAY | `ensureWriter` (both PLAY paths) replaces a dead writer via `isAlive`; `stopWriter` (TEARDOWN/close) nulls + clears + interrupts; a write failure drops the session to INIT and exits the loop — the socket stays for the read loop's timeout/EOF to close (see Deliberately implicit) |
| `BootResumePolicy.Verdict` | `BootResumePolicy.decide` | `streaming/StreamStateJournal.kt` | NONE / WEB / RTSP / BOTH | boot resume over the persisted journal's web/rtsp flags; `userStopped` forces NONE for exactly one boot (the flag is consumed by the receiver after the read) and is cleared by the next live-output record; a push-only record decides NONE — the push outputs are restored beside the verdict (`pushToRestore`); tileStart ignores both |
| `State.userStopped` | `StreamStateJournal` (persisted flag) | `streaming/StreamStateJournal.kt` | false / true (written by `markUserStopped`, spent by `clearUserStopped`, superseded by any live-output record) | the swipe-kill intent (`onTaskRemoved`, record only): gates boot resume one boot and wave 2's heartbeat stand-down; never blocks forever, never gates a manual start |
| `StreamWatchdog.LoopOwner` | `StreamWatchdog.loopOwner` (@Volatile, lifecycle-lock guarded) | `core/StreamWatchdog.kt` | NONE / SESSION / SERVER | one loop, two arming seams; the owner decides what a stop may tear down (session end hands off to SERVER when the server survives) and sets `HealthSnapshot.serverOnlyMode` |
| `CameraErrorPolicy.Verdict` | `CameraService.observeCameraOpenState`'s error branch (attempts on `errorRebindAttempts`, reset on observed OPEN) | `camera/model/CameraErrorPolicy.kt` | CAMERAX_HANDLES / REBIND / WAIT_CAMERA_ADDED / REBOOT_REQUIRED | bounded lever (≤3) spent through `rebindUseCases`, posted off the LiveData dispatch; REMOVED waits on `CameraManager.onCameraAvailable`; FATAL never rebinds and publishes `CameraState.Error(message, recovery)` so the wire can tell reboot-required from self-healing |
| `PublisherSession<S>` | `RtmpPublisher`/`SrtPublisher`/`WhipPublisher` delegate start/stop/status to one instance | `streaming/PublisherSession.kt` | started/wanted CAS pair + one supervised reconnect loop + 1 s→30 s capped backoff (reset to 1 s on a clean attempt end) | the skeleton was character-identical in all three publishers (only the status type, the null-message fallback, the log line, and RTMP's compute/increment/delay textual order differed — canonicalized on delay-then-increment, documented identical); the three stop choreographies are opaque per-transport `onStop` hooks (RTMP channel-close-drives-clean-close + 2 s force-close; SRT shutdown-packet + 2 s grace; WHIP `videoSource = null` watch-beat self-teardown) and must not be decomposed further; the scope stays publisher-owned (the hooks launch cleanup on it) and a loop's completion cancels it — a stopped instance stays inert, which is why `PushOutput.startQuietly`'s fresh-publisher-every-start invariant stays unenforced by the type |
| `RtspSubStreamState` | `RtspServer.ClientSession.sub` (one per connection) | `streaming/rtsp/RtspSubStreamState.kt` | SETUP gate (isSetup) / PLAY gate (isWanted) / keyframe wait / negotiated channel pair | the /sub twin of the aggregate SessionState machine, named and JVM-tested beside `RtspSessionProtocol` — the first JVM pin on the sub session decisions; plain mutable fields on purpose (the session thread and the encoder drain thread race them benignly, exactly as the fields this replaced — volatile/immutable would change which access unit is first delivered after a mid-GOP PLAY); `onPlayArmed` stays adjacent to the caller's `requestSubKeyFrame`, `onDropRearm` re-arms the wait when the send queue drops queued AUs, and the demote-safe INIT→READY write stays server-side (the holder has no aggregate knowledge) |

### Automation

| Machine | Owner (type) | File | States | Invariant / notes |
| --- | --- | --- | --- | --- |
| `JournalEntry` | `AutomationFireJournal` | `automation/schedule/AutomationFireJournal.kt` | Occurrence(epochDay, minute) / EventFired(atMs) | total decode split by EVENT_JOURNAL_THRESHOLD; refutable garbage is sanitized on load |
| Rule vocabulary | `AutomationTriggerKind` / `ConditionMode` / `MissedRunPolicy` | `automation/schedule/AutomationRuleEnums.kt` | TIME_OF_DAY + 8 triggers; ALL/ANY; CATCH_UP/SKIP/WINDOW | exact wire ids; `AutomationRuleJson` = AppJson + the three wire adapters is the one Moshi for the rule graph (plain AppJson.moshi would emit enum names); RuleDraft keeps wire strings, converts at the boundary |
| `Picker` | AutomationScreen (private, `activePicker`) | `automation/AutomationScreen.kt` | Action / Trigger / Condition | editor pickers mutually exclusive structurally |
| Rule-editor dirty pair | AutomationScreen `modified`/`showDiscardConfirm` (rememberSaveable — the draft's shadow) | `automation/AutomationScreen.kt` | Closed / Open·clean / Open·dirty / ConfirmingDiscard | saveable together with the saveable draft, so a configuration change can never split truth from dirtiness (the old plain-remember dirty flag let rotation dismiss edits silently) |
| Wiring start guard | `AutomationEventWiring` (`@Volatile started`) | `automation/AutomationEventWiring.kt` | set-once | matches `AutomationScheduler.start`'s idempotence contract — a second start would double-launch the collectors and re-run every event trigger |

### Onboarding

| Machine | Owner (type) | File | States | Invariant / notes |
| --- | --- | --- | --- | --- |
| `OnboardingGate.pending` | `OnboardingGate` (one decision per process) | `onboarding/OnboardingGate.kt` | null / true / false | read off the store's disk twin, never the shared flow (Store Hydration); an upgrade writes completed and answers false; `complete()` flips first and persists second; never returns to null |
| Onboarding page index | `OnboardingViewModel._page` (only writer) | `onboarding/OnboardingViewModel.kt` | `0..pages.lastIndex` over `CameraValidationPolicy.pages(env)` | `nextPage()`/`previousPage()` answer false at either end and the caller finishes or leaves; not persisted — a killed process re-asks the gate |
| `CameraValidation` | `OnboardingViewModel._cameraValidation` (only writer, through `CameraValidationPolicy`) | `onboarding/OnboardingViewModel.kt` | Idle / Opening / Open / Failed / Unconfirmed | only the camera's two facts move it — an open outranks an error, and their absence never does (`cameraOpenObserved` drops on the unbind after a page change, which is not a failure); the 8 s timeout turns only a pending Opening unconfirmed; a validation starts from Idle on a live grant alone, and a lost grant resets any; Open is kept across a page change so a return re-binds without an "opening" flash; releases are token-guarded, so a stale release cannot cancel a newer binding |
| `SetupStatus.items` | `SetupStatus.refresh` (the snapshot's only writer) | `onboarding/SetupStatus.kt` | null → `List<SetupItemState>` | never seeded: null until the first probe pass, so no surface renders a rationale-less snapshot as verdicts; `SetupVerdict` is a pure `SetupPolicy` fold re-derived per pass — only the asked markers are stored (see Setup Status) |

### Core

| Machine | Owner (type) | File | States | Invariant / notes |
| --- | --- | --- | --- | --- |
| `UpdateState` | `UpdateViewModel` | `update/model/UpdateInfo.kt` | Idle / Checking / UpdateAvailable / UpToDate / Downloading / ReadyToInstall / Error | the update screen's full lifecycle as one explicit machine |
| `MicStartDecision` | `MicAccess.startDecision` (consulted through MicGate) | `core/MicAccess.kt` | Proceed / Degrade(warning) | warn-and-degrade: the caller starts either way (see Mic Access) |
| Keep-awake startup reconcile | `KeepAwakeController` collector (single writer) | `core/KeepAwakeController.kt` | DiskSeeded → FlowFollowing | the first emission is disk-confirmed at collect time — a stale default never holds and a gap write is never lost (see Keep Awake) |
| Wake-slot renewal gate | `PowerManager` (`wakeLockLock` monitor + `wakeRenewalArmed`) | `core/PowerManager.kt` | armed (session live) / disarmed (released) | the renew ladder can never outlive the session that armed it — a post-release tick is a no-op, not a resurrection (`resolve(!held)` reads a released slot as "lost lock, re-acquire"); the streaming and keep-awake slots synchronize on independent monitors |
| `TrackingSnapshot` | `StreamWatchdog` (swapped via copy) | `core/WatchdogPolicy.kt` | five last* tracking facts (frame baselines, last check, last recovery, last failure reason) | one immutable snapshot per update; the runtime's Atomic counters stay separate on purpose |
| `isQuitting` latch | `MainApplication` (@Volatile flag) | `MainApplication.kt` | set-once flag | guards the quitApplication teardown ladder — the first invocation runs it, later ones no-op |
| GeoTag ask-once + degraded caption | SettingsScreen + its permission launcher | `settings/SettingsScreen.kt` | off / on-with-permission / on-but-denied (degraded) | persist-on-grant — a denial leaves the setting off; enabled-but-denied shows the credit-only EXIF caption |
| Nav Routes | `Routes` (object) | `navigation/Routes.kt` | the one route vocabulary | MainActivity navigation events use extraBufferCapacity=8 + DROP_OLDEST (freshest intent wins) |
| MQTT announce `Connection` | `MqttAlertPublisher` (executor-confined; one immutable record swapped whole) | `core/mqtt/MqttAlertPublisher.kt` | (config, announced, announcedTelemetry, publishedStreamStates) | the lastConfig + three-flag cluster as one record; five swap points at the exact legacy write sites keep the load-bearing asymmetries byte-identical — `announced` flips only AFTER a full announce (a mid-announce throw retries the whole announce), the optional-entity flags flip BEFORE their publishes (set-before-publish: a throw records "these went out", so close/cleanup stays conservative and clears exactly what went out); `clearDiscoveryConfigs` takes the flags explicitly so the old-truth read provably precedes the changed-config swap |

### Wear

| Machine | Owner (type) | File | States | Invariant / notes |
| --- | --- | --- | --- | --- |
| `RequestState<T>` | the wear module's async surfaces | `wear/WearModels.kt` | Idle / Loading / Success / Error | the wear module's request lifecycle; Loading replaces content only on user-initiated actions |
| `WearTileModels.StateLine` | `WearTileModels.stateLine(status)` | `wear/WearTileModels.kt` | UNKNOWN / IDLE / WEB / RTSP / WEB_AND_RTSP | derived from the cached status's live flags |
| `PermissionState` | `SettingsActivity` (activity-local) | `wear/SettingsActivity.kt` | Unknown / Granted / Denied | replaces the nullable `notificationGranted` tri-state; pre-33 devices write Granted unconditionally |
| `WearTileStatusCache` holder | `WearTileStatusCache` (@Volatile holder swap) | `wear/WearTileService.kt` | (latest, publishedLine) in one immutable holder | the publisher skips a re-render when the line did not change; process death → "Phone status unknown" |

### Web Client

| Machine | Owner (type) | File | States | Invariant / notes |
| --- | --- | --- | --- | --- |
| AuthCard config mirror | `AuthCard` (`adminDirty`/`viewerDirty`) | `web/src/components/AuthCard.tsx` | Synced-with-server / Locally-dirty, per group | the 10 s poll overwrites a group only while synced — Save clears the bit and re-bases from server truth; the password fields are write-only drafts the poll never touches |
| Gallery fetch generation | `Gallery.tsx` `fetchGallery` (generation counter) | `web/src/Gallery.tsx` | one fetch owner at a time | a superseded fetch drops its result — the filter/query/page trigger effects cannot race the grid into showing the abandoned request's items (RecordingTimeline's day-guard, generalized) |
| Rule-editor dirty | `createAutomationRuleDraft` derived memo (the editor component is the thin shell over it) | `web/src/hooks/useAutomationRuleDraft.ts` | clean / dirty = structural compare against the rule the editor opened with | dirty is derived, never tracked — a new mutator needs no bookkeeping; the memo reads `specsVersion` because the param records mutate in place |
| Recording/interval status generations & pending settlement | `useAppState` per-lane counters + `recordingPending` / `intervalPending` (`lib/recordingSettle.ts`) | `web/src/hooks/useAppState.ts` | idle-settled / pending `'start'` / pending `'stop'` | accepted starts/stops set pending instead of writing flags optimistically, poll every 500 ms with a 15 s timeout, hold non-confirming reads, and settle on device confirmation or a newer `lastFailure.atMs` (first read seeds `seenRecordingFailureAtMs`); generation counters still discard stale in-flight GETs |
| `sseLaneHealthy` | `web/src/hooks/sseHealth.ts` (pure); `sseHealthChecker` publishes it | `web/src/hooks/sseHealth.ts` | Fresh / alive-grace / Dead | open AND alive < 5 s AND events < SSE_STALE_MS — a closed socket is dead immediately (the old inline checker could overwrite onerror's false with its grace-window true for up to 5 s); its real cadence is two-sided (a closed poll-ladder gate leaves the counter saturated): ~1 s while healthy (consulted every tick), ~3 s while dead (the lane fires and resets) — the wave-6 note claimed ~3 s flat; the onopen/onerror writes make visible transitions instant and the checker is the half-open-socket backstop, so it was deliberately NOT made the only `sseConnected` writer (see Deliberately implicit) |
| MJPEG retry ladder | `StreamPreview.previewRetryTimer` + `previewErrorCount` | `web/src/components/StreamPreview.tsx` | at most one pending retry timer; error budget resets on load | unmount cancels the timer and a successful load clears the budget — five lifetime transient errors used to permanently demote MJPEG to the ~10 s-latency HLS rung (or pin the 8 s backoff forever without HLS) |
| PTT unmount teardown | `createPushToTalk.dispose` (hold generation + cleanup; registered by `StreamPreview`'s onCleanup) | `web/src/hooks/usePushToTalk.ts` | — | an unmount mid-hold (session demoted or logged out) tears the mic/context/WS down — the hold used to leave a hot mic and an open socket behind the login screen |
| Multicam tile fetch generation | `CameraTile` `requestTick` guard + `captureResetTimer` | `web/src/components/MultiCamCard.tsx` | one fetch owner per tick; one pending volley reset | a superseded or disposed response revokes its own blob URL and walks away (it used to revoke the newer tick's URL, or store one nothing would ever revoke); a newer volley cancels the previous one's pending badge wipe |
| `PttPhase` | `createPushToTalk` (phase signal in `web/src/hooks/usePushToTalk.ts`; `talking` is `pttBusy` over it — every reader site untouched) | `web/src/lib/pttPhase.ts` | idle / arming / holding / draining (+ `teardown` → idle from anywhere) | the hold lifecycle as a closed transition table; Ws/Fallback were refuted as phases — `sendPcm` re-decides the transport per chunk from `readyState` and `onclose` flips it mid-hold, so transport stays the per-chunk verdict it always was; busy = {arming, holding, draining} is exactly the old boolean latch's true-set including the drain (the idle write stays after the cleanup drain); `pttHold` stays beside the phase as the async-liveness guard; the audioUp write is hold-guarded so a stale continuation cannot stomp a newer hold |
| `SessionPhase` | `useAppState` (derived memo over the untouched auth signals) | `web/src/lib/sessionPhase.ts` | booting / open / locked / signedIn | Demoted was refuted as a resting variant — its resting field state is field-identical to an auth-on-no-session load and no consumer distinguishes them; demotion is the transition (`signOut({ demoted: true })`); one `signOut` reset merges the two hand-maintained ladders (both were six resets; the flagged list's "handleLogout four" was stale) with `demoted` additionally arming authRequired; `checkAuth`'s fail-open catch is documented, not changed; App's render gates still read the raw signals |
| `RecordingPhaseKind` | `useAppState` (derived memo over `isRecording`/`isScheduled`) | `web/src/lib/recordingPhase.ts` | idle / scheduled / recording | recording wins (the same priority the stop-button label encodes); payloads stay in their own signals (`recordingElapsed`, `scheduledStartTimeMs`) and the three generation-guarded write sites are untouched — a signal-of-object refactor was evaluated and rejected: it would rewrite the wave-6 guards for zero render win and silently "fix" the stop branch's deliberate stale-elapsed quirk |
| `errorReport` | `useAppState` (every non-empty `setError` publishes a new `{ message }`) | `web/src/hooks/useAppState.ts` | null / { message } | the banner text `error` is unchanged (classic shows it until the next action clears it); the console's toast keys on the report object, so the same failure twice is two toasts — a retried start the device refuses again after the hint said "try again" is never silent (issue #31) |
| `PreviewRetryPolicy` | `StreamPreview`'s MJPEG `onError` (pure module; the `<img>` and the timer stay at the call site) | `web/src/hooks/previewRetryPolicy.ts` | budget `MAX_PREVIEW_ERRORS = 5`; backoff `previewRetryDelayMs` = 2 s·count capped at 8 s; demote `shouldDemoteToHls(count, hls)` | the ladder's constants byte-identical (`NO_HLS_RETRY_MS = 15_000` fixed arm vs the ~10 s HLS latency); the verdict replaces the old `nextPlayerMode('mjpeg', …) !== 'mjpeg'` probe — verdict-identical given playerLadder's ladder; the reset-at-exhaustion and the `playerMode() === 'mjpeg'` guard stay at the call site |
| `TileRung` / `tileBadgeKind` | `CameraTile` (derived memos; the five primitives stay the written truth) | `web/src/lib/tileRung.ts` | auth-frame / live / snapshot; badge live / online / offline / loading | derived, never stored — the fetch/toggle/demotion writers keep writing the primitives under the wave-6 revoke/stale discipline, and the rung only reads them (revocation invalidates the browser resource, not the string); the persisted-vs-local `mode` divergence is deliberate (a silent MJPEG demotion lasts the session only and must not destroy the persisted preference; credential tiles are snapshot-locked); a loading tile still carries the offline badge styling — the stylesheet has no `-loading` rule, and the class map keeps that byte-identical |
| Fullscreen mode | `useFullscreen` (`active`/`mode` signals; `cssOverlay` derived) | `web/src/hooks/useFullscreen.ts` | inactive / native / css-overlay | native `requestFullscreen` on the shared container; a rejected request sticks `nativeRejected` and falls back to the CSS fixed-overlay (iOS Safari); the active bit lifts to App's `overlayActive()` so higher overlays defer Escape; unmount releases the wake lock and exits native fullscreen |
| Screen wake-lock verdict | `useFullscreen` effect over `wakeLockVerdict` (pure) | `web/src/lib/fullscreenPolicy.ts` | acquire / release / noop | fullscreen-scoped only — acquire while fullscreen AND live AND API+secure-context, release when either ends, noop when wanted-but-unsupported; re-acquires on visibility regain; a release landing mid-request is honored so no lock is stranded |
| Camera-strip mirrors (zoom/torch/EV) | `createCameraControls` (one instance per skin renderer; only one shell is mounted) | `web/src/hooks/useCameraControls.ts` | device truth authoritative; optimistic flips bridge the round-trip | torch/zoom resync from every status push — the focused slider holds the zoom mirror via the `remote-zoom-slider` activeElement guard (the old preview-bar contract carried over) and a recent stepper press holds it for `ZOOM_MIRROR_HOLD_MS = 600` (its echo can land before the device applied), EV resyncs from the settings mirror once `evPressGuard`'s 800 ms post-press window closes; a failed POST reverts the optimistic flip and flashes the strip's message slot, and the next snapshot settles the truth anyway — the failure self-corrects through the same channel |
| Zoom send throttle | `useCameraControls.setZoom` over the pure verdicts | `web/src/lib/cameraControlsPolicy.ts` | leading send + one trailing flush per `ZOOM_SEND_THROTTLE_MS = 150` | a slider drag lands as a handful of POSTs instead of one per input event (the old bar fired one per input); the flush carries the newest optimistic ratio and re-arms `lastZoomSentAt`; cleanup cancels a pending flush so an unmounted strip never POSTs |
| Strip collapse | `useCameraControls` `collapsed` signal over `parseStripCollapsed` (pure) | `web/src/lib/cameraControlsPolicy.ts` | open / collapsed | persisted under `lenscast.camStrip`; anything but `'collapsed'` is open — an unknown value can never wedge the strip shut (uiMode's parse rule); the collapsed handle is also the HLS rung's escape hatch, since the expanded strip overlaps that rung's native seek bar |
| Settings staged patches (touched-key save) | `useAppState` `pendingCamera` / `pendingStreaming` over `createPendingPatch` (pure) | `web/src/lib/touchedPatch.ts` | empty / accumulating / taken (a take may be in flight while the next accumulates) | touched key → the value set at touch time, across the 400 ms section debounce (streaming's immediate entry point flushes at once from the same patch); the flush takes it first (an abandoned flush drains it), PUTs exactly it, and on success `settle`s its keys back over the mirror unless a newer edit claimed one; `signOut` clears both patches and reset-defaults the camera one — a whole-mirror PUT let a stale iso overwrite an automation rule's just-written value, and a keys-only PUT re-read from the mirror re-sent the pre-edit value when a settings GET landed in the window (issue #25, see Touched-Key Settings Save) |
| Inspector layout synchronization | `useInspectorLayout` (revision + epoch + dirty/reset queue) | `web/src/hooks/useInspectorLayout.ts` | cache-painted / hydrating / clean / dirty-saving / local-only | canonical device document, browser cache only for instant paint and fallback; 350ms serialized PUTs plus trailing save, DELETE reset serialized after PUT, 30s/visibility refresh only while clean; viewers read but never mutate (see Inspector Layout Store) |

### Deliberately implicit

Machines that stay implicit on purpose — do not re-flag them:

- The `CameraState` stickiness overlay: two holders (`CameraService._cameraState` → `CameraViewModel._cameraState`) whose collector applies `stickyCameraState` (`camera/model/RecordingToggle.kt`) to drop an incoming Idle — the screen never regresses to Idle from a state it already reached — and, while the screen stands on RequestPermission, to drop a service Error: without the camera permission every service camera path fails its permission gate and publishes one (a stream that auto-starts at launch takes its keep-alive before the screen does), and shown it would replace the ask with a Retry that cannot succeed; only a probe that finds the grant moves past the card. Both pinned by RecordingToggleTest. Stays implicit because the verdict is one pure function over plain flows.
- Capability sentinels ship plausible defaults until the first bind: the zoom/ISO/exposure ranges start at the `CameraSettings` persistence bounds, RAW support and `torchStrengthMaxLevel` start null — "null/default until proven" is documented at each field in `camera/CameraService.kt`; the device's live ranges replace them at bind time.
- Night-vision per-branch precedence in `CameraControlPlan.from` (`camera/model/CameraControlPlan.kt`): the ON branch clamps fps to 10..≤15 and forces the NIGHT scene mode ahead of the frameRate/sceneMode settings — per-branch by design, not a global precedence table.
- The eco-idle monitor's `Job?` null-sentinel (`StreamingManager.ecoIdleMonitorJob`): null = the loop is not running; each toggle flip restarts or cancels it, so a poll loop exists only while its mode is on.
- SirenAutoStop's armed-timer overlap: an already-armed stop stays armed across a null-delay start ("run until stopped" must not touch the timer) — documented in `automation/AutomationActionExecutor.kt`'s siren path.
- `AutomationScheduler`'s `rulesCache`/`enabledCache` and the startup event-loss window: an event arriving before the first rules emission evaluates against empty caches — documented in its KDoc (`automation/schedule/AutomationScheduler.kt`).
- `StreamStateJournalWriter`'s `drop(1)` first-emission gap (`streaming/StreamStateJournalWriter.kt`): the liveness inventory's initial value is skipped — a fresh process's first emission is its all-off startup snapshot, which must not erase the record the previous run left (a state equal to the journal's pre-existing contents is likewise never re-saved: the journal already holds it).
- ForegroundNotifications' runtime mic re-checks (`core/ForegroundNotifications.kt`): the typed startForeground re-checks RECORD_AUDIO at promote time, alongside MicGate's consult-time check — two checks on purpose (notification type vs feature start).
- The wear PhotoButton's confirming timer (`wear/WearRemoteScreen.kt`): a `LaunchedEffect` retires the green "Captured" phase after an auto-clear delay — display-only, no persistence.
- `UpdateViewModel`'s `downloadJob: Job?` sentinel (`update/UpdateViewModel.kt`): null vs an in-flight job gates download re-entry; the machine states themselves live in UpdateState.
- `StreamingManager`'s `isRtspRunning` (mirrors `server != null`) vs `RtspOutput.isActive()` after a failed bind: both are published, intentionally different facts — a failed bind leaves the server "running" while the output is inactive; the derived `isStreaming` reads `isActive`, the exact bit `isLiveStreaming()` probes.
- `CameraViewModel`'s dead `isFrontCamera` mirror flow (`camera/CameraViewModel.kt`): no consumer since SelectedLens; kept as public API.
- `bindRecording` discards the recording session's `Camera` object (`camera/CameraService.kt`, `writeBack = false`): the torch/zoom/focus seams keep tracking the pre-recording session during recording — pre-existing behavior, preserved.
- `StreamWatchdog.updateState()`'s re-derive-IDLE-over-FAILED quirk (`core/StreamWatchdog.kt`): a null-status refresh can re-derive IDLE over FAILED — flagged in a comment, behavior preserved.
- PushOutput's benign cross-thread status reads (`streaming/PushOutput.kt`): `statusValue` is @Volatile, written from connect/disconnect threads and read from /api/status threads — a torn read is impossible, a stale one is benign.
- DetectionNotifier posting silently no-ops when POST_NOTIFICATIONS is denied (`capture/DetectionNotifier.kt`): the persisted toggle and the runtime permission are two truths; the degrade happens at post time (`notify` returns false and the coordinator records no notify action).
- The wear first-run door (`wear/MainActivity.kt` `firstRunDoorOpened` × `WearRemoteController` `UiState.configured`): a once-per-activity-instance bounce memory held in two classes on purpose — the door belongs to the instance (a resume without a save stays on the remote screen); the wave-6 hunt refuted the suspected bug.
- AutomationReceiver's goAsync completion ladder (`automation/AutomationReceiver.kt`): finish-once via `finished` + `completionOwnedByCallbacks`; every non-capture path finishes in finally and the capture path's feeder (PhotoCaptureManager) now guarantees the completion signal unconditionally — the ladder is correct as written.
- The SSE health backstop's redundant writers (`web/src/hooks/useAppState.ts`): `onopen`/`onerror` write `sseConnected` AND the checker republishes the same verdict — deliberate layering, not drift. The event writes make visible transitions instant; removing them to make the checker the only writer was evaluated and rejected (1–2 extra post-reconnect status fetches and up to ~3 s of connection-lost-banner linger — slower truth in exactly the windows the banner exists for). The checker earns its keep for the half-open socket no event ever reports.
- The PTT phantom label (`web/src/components/StreamPreview.tsx` button; the phase itself is owned by `web/src/hooks/usePushToTalk.ts`): during `arming` (the mic-permission dialog window) the button reads "Talking…" with no audio captured — deliberately kept: the busy label doubles as press feedback (a reverting button invites re-presses the latch silently drops), and the honest fix is a third locale key across the seven i18n files — UX work for a future wave, now a one-line change now that `PttPhase` exists.
- Native fullscreen's Escape (`web/src/hooks/useFullscreen.ts`): in native mode the browser exits fullscreen on Escape itself, so `escapeVerdict` returns noop and the hook neither preventDefaults nor exits — only the CSS overlay owns Escape (and defers to a higher overlay that owns it first). Handling Escape in native mode too would double-exit and fight the browser.
- RtspServer's write-failure INIT without a socket close (`streaming/rtsp/RtspServer.kt` `writeLoop`): a failed AU write drops the session to INIT (the old inline `isPlaying = false` verdict) and exits the writer, but leaves the socket to the session read loop's timeout/EOF — exactly the old failure shape; `ensureWriter`'s `isAlive` check replaces the dead writer on the next PLAY.
- The RTSP send queue's lock-free `size` read at the offer (`RtspServer.ClientSession.enqueueAu`): the 8-AU bound is soft by one AU under a drain/writer race — the policy's room-making (`size + 1 - capacity`) absorbs it; a lock to make the bound hard would re-couple the drain thread to the writer, the exact stall the decoupling removes. The cooldown stamps (`lastKeyframeRequestMs`/`lastSubKeyframeRequestMs`) are drain-thread-only writes, so they stay plain fields.

### Flagged, not named — closed (wave 7 landed the list)

The wave-5/6 flag list (the eleven naming-only remainders) landed in
wave 7, every one as a named type with its equivalence argument in the
index rows above: `PublisherSession` (the three push publishers' shared
CAS/loop/backoff skeleton, stop choreographies as opaque hooks),
`RtspSubStreamState` (the /sub twin, plain fields on purpose),
`LoopState` (the continuous loop's Dormant/Maintaining/Suppressing
machine), RecordingService's private `Phase` (the guards are exhaustive
`when`s now), MqttAlertPublisher's `Connection` record (five swap points
preserving the retry-vs-cleanup asymmetry), `PttPhase`,
`SessionPhase` + `signOut`, `RecordingPhaseKind`, `TileRung` +
`tileBadgeKind`, and `PreviewRetryPolicy`. Two candidates were evaluated
and rejected, both documented in Deliberately implicit: making the SSE
health checker the only `sseConnected` writer (slower truth in exactly
the windows the banner exists for) and fixing the PTT phantom "Talking…"
label (press feedback; the honest fix is a third locale key — a UX
wave, and a one-liner now that the phase machine exists). There is no
open flag list; new machines get named when next touched, per the
program's standing rule.
