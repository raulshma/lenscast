import { createEffect, createMemo, createSignal, onCleanup } from 'solid-js'
import * as api from '../api/client'
import type { SettingsPatch } from '../api/client'
import { createRecordingTimer } from '../RecordingTimer'
import { createLiveAudioPlayer, type LiveAudioStatus } from '../audio/LiveAudioPlayer'
import { createPollLadder } from './pollLadder'
import { createAuthSession, type AuthSession } from './createAuthSession'
import { createStatusFeed } from './createStatusFeed'
import { createHashRouteSync } from './createHashRouteSync'
import { createSectionedDebouncer } from '../lib/sectionedDebounce'
import { createPendingPatch } from '../lib/touchedPatch'
import { recordingPhaseKind } from '../lib/recordingPhase'
import { recordingFailureDisplay } from '../lib/recordingFailure'
import {
  PENDING_POLL_MS,
  PENDING_TIMEOUT_MS,
  settleIntervalStatus,
  settleRecordingStatus,
  type PendingAction,
} from '../lib/recordingSettle'
import { recordingStartRefusalDisplay } from '../lib/recordingStartRefusal'
import { hlsSupported, whepSupported, type PlayerMode } from '../video/playerLadder'
import { flashLater } from '../lib/flashLater'
import { h264Supported } from '../video/h264Player'
import { initialPlayerMode, playerModeStore } from '../lib/playerModeStore'
import { previewAdjustStore } from '../lib/previewAdjustStore'
import { t } from '../lib/i18n'
import type {
  AllSettings, LensInfo, CameraSettings, StreamingSettings,
  FocusMode, WhiteBalance, Resolution, HdrMode,
  IntervalCaptureConfig, RecordingConfig,
  FlashMode, RecordingQuality,
} from '../types'

export function useAppState() {
  // ── Core state ──
  // The auth and status-feed lanes (createAuthSession / createStatusFeed)
  // are composed below, after the signals their sign-out wipe resets; the
  // flat return shape at the bottom is unchanged.
  const [settings, setSettings] = createSignal<AllSettings | null>(null)
  const [lenses, setLenses] = createSignal<LensInfo[]>([])
  // `error` is the banner's text (classic shows it until the next action
  // clears it). `errorReport` is the event of a failure being reported — a
  // new object every time, so two identical failures in a row stay two
  // reports. The console's toast keys on it: a retried action that fails
  // again with the same words must not pass in silence.
  const [error, setErrorText] = createSignal('')
  const [errorReport, setErrorReport] = createSignal<{ message: string } | null>(null)
  function setError(message: string) {
    setErrorText(message)
    if (message) setErrorReport({ message })
  }
  const [captureMsg, setCaptureMsg] = createSignal('')
  const [saving, setSaving] = createSignal(false)
  const [previewVisible, setPreviewVisible] = createSignal(true)
  const [streamActionLoading, setStreamActionLoading] = createSignal(false)
  const [streamNonce, setStreamNonce] = createSignal(0)
  const [showGallery, setShowGallery] = createSignal(false)
  // The '?' shortcut overlay (ShortcutsOverlay in App).
  const [showShortcuts, setShowShortcuts] = createSignal(false)
  // The live preview's player rung, lifted here so the P shortcut can cycle
  // it — StreamPreview consumes it as props and keeps its ladder fall-down
  // logic untouched. It is the ONE preview-mode signal: NextShell's TX/FPS
  // chips read the same one, so they always follow the rung being shown.
  // A visit starts on the rung remembered for this browser (issue #41), or
  // the best one it can run when nothing is or it no longer can.
  const [playerMode, setPlayerMode] = createSignal<PlayerMode>(
    initialPlayerMode(playerModeStore().remembered(), {
      whep: whepSupported(), h264: h264Supported(), hls: hlsSupported(),
    }),
  )
  // The operator's own choice — the P key, the player button — is shown now
  // and remembered for the next visit. The ladder's own moves go straight to
  // setPlayerMode and are forgotten with the session.
  const [playerNotice, setPlayerNotice] = createSignal('')
  const flashPlayerNotice = flashLater(setPlayerNotice, 5000)
  function choosePlayerMode(mode: PlayerMode) {
    if (mode === 'h264' && !h264Supported()) {
      // The button, P key and tuning badge all land here. Don't overwrite
      // the viewer's saved choice with an automatic fallback.
      setPlayerMode('mjpeg')
      flashPlayerNotice(t(window.isSecureContext ? 'preview.h264Unsupported' : 'preview.h264Https'))
      return
    }
    setPlayerNotice('')
    setPlayerMode(mode)
    playerModeStore().remember(mode)
  }

  // ── Interval capture ──
  const [intervalConfig, setIntervalConfig] = createSignal<IntervalCaptureConfig>({
    intervalSeconds: 5, totalCaptures: 100, flashMode: 'OFF',
  })
  const [intervalRunning, setIntervalRunning] = createSignal(false)
  const [intervalCompleted, setIntervalCompleted] = createSignal(0)
  const [intervalPending, setIntervalPending] = createSignal<PendingAction | null>(null)

  // ── Recording ──
  const [recordingConfig, setRecordingConfig] = createSignal<RecordingConfig>({
    durationSeconds: 0, repeatIntervalSeconds: 0,
    quality: 'HIGH', includeAudio: true,
  })
  const [isRecording, setIsRecording] = createSignal(false)
  const [recordingElapsed, setRecordingElapsed] = createSignal(0)
  const [isScheduled, setIsScheduled] = createSignal(false)
  const [scheduledStartTimeMs, setScheduledStartTimeMs] = createSignal<number | null>(null)
  const [recordingPending, setRecordingPending] = createSignal<PendingAction | null>(null)
  const recordingTimer = createRecordingTimer(isRecording, recordingElapsed)
  // The lane's phase as one derived verdict (lib/recordingPhase): recording
  // wins over scheduled, payloads stay in their own signals below.
  const recordingPhase = createMemo(() => recordingPhaseKind(isRecording(), isScheduled()))

  // ── Live Audio ──
  const [liveAudioStatus, setLiveAudioStatus] = createSignal<LiveAudioStatus>('idle')
  const liveAudioPlayer = createLiveAudioPlayer({ onStatus: (s) => setLiveAudioStatus(s) })
  // The preview volume (issue #45) rides the gain stage: this effect is the
  // one writer, so a key/swipe/store write lands on the running lane (and on
  // the next context the player builds) without the key handlers knowing
  // the player exists. The player remembers it across its own restarts.
  const previewAdjust = previewAdjustStore()
  createEffect(() => {
    liveAudioPlayer.setVolume(previewAdjust.volume())
  })

  // ── Settings Tabs ──
  const [activeTab, setActiveTab] = createSignal<'camera' | 'app'>('camera')

  // Per-section debounce slots (lib/sectionedDebounce): the camera and app
  // tabs save disjoint sections, so one shared timer would let the
  // last-edited tab silently replace the other tab's pending PUT (and the
  // 30 s poll would revert it).
  const debounceSave = createSectionedDebouncer()

  // ── Auth + status-feed lanes ──
  // hooks/createAuthSession owns the auth lifecycle and login form;
  // hooks/createStatusFeed owns the status mirror, fetchStatus and the SSE
  // transport. They compose in a small cycle, mediated here: the feed hands
  // a 401 to onUnauthorized (which demotes through the auth lane), and the
  // auth lane's signOut runs this wipe — the settings mirror, both staged
  // touched patches, the feed's status slice, the recording/interval
  // pendings and the seen-failure seed — in the order the old inline
  // signOut wrote them. `auth` is assigned below before either lane can
  // fire (both callbacks run only from async handlers/fetches).
  let auth: AuthSession
  const statusFeed = createStatusFeed({
    onUnauthorized: (e) => {
      if (!auth.isAuthError(e)) return false
      auth.demoteToLogin()
      return true
    },
  })
  auth = createAuthSession({
    onSignOut: () => {
      setSettings(null)
      // A camera or streaming edit still inside its debounce window dies with
      // the session. The staged patches hold values THIS session's user set,
      // and the trackers live as long as the app — left alone, their keys would
      // ride along with the next session's first PUT in that section.
      pendingCamera.clear()
      pendingStreaming.clear()
      statusFeed.resetForSignOut()
      setRecordingPending(null)
      setIntervalPending(null)
      seenRecordingFailureAtMs = null
    },
  })
  const {
    authChecked, authRequired, authenticated, sessionRole, isViewer,
    sessionPhase: sessionPhaseMemo,
    loginUser, setLoginUser, loginPass, setLoginPass,
    loginError, loginLoading, handleLogin, handleLogout,
    isAuthError, demoteToLogin, checkAuth,
  } = auth
  const { status, statusFailures, sseConnected, connectionLost, fetchStatus } = statusFeed

  function isPageHidden() {
    return typeof document !== 'undefined' && document.hidden
  }

  // ── Action pipeline ──
  // Every device action answers the same shape: run the api call, translate
  // failure into setError(fallback), clear the error and run success
  // side effects otherwise. Stream actions additionally guard a shared
  // busy flag and refresh status after a successful state change; the
  // RTSP pair opts out of preview/nonce handling explicitly. A typed
  // refusal — an answer that says why it failed — can word its own error.
  async function runResultAction(
    action: () => Promise<{ success: boolean; error?: string }>,
    fallbackError: string,
    onSuccess?: () => void | Promise<void>,
    describeRefusal?: (result: { success: boolean; error?: string }) => string,
  ) {
    try {
      const result = await action()
      if (!result.success) {
        setError(describeRefusal?.(result) ?? result.error ?? fallbackError)
      } else {
        setError('')
        await onSuccess?.()
      }
    } catch (e: any) {
      setError(e.message || fallbackError)
    }
  }

  async function runStreamAction(
    action: () => Promise<{ success: boolean; error?: string }>,
    options: { fallbackError: string; previewTo: boolean | null; bumpNonce: boolean },
  ) {
    if (streamActionLoading()) return
    setStreamActionLoading(true)
    try {
      await runResultAction(action, options.fallbackError, async () => {
        if (options.previewTo !== null) setPreviewVisible(options.previewTo)
        if (options.bumpNonce) setStreamNonce((v) => v + 1)
        await fetchStatus()
      })
    } finally {
      setStreamActionLoading(false)
    }
  }

  // ── Data fetching ──
  async function fetchSettings() {
    try {
      const s = await api.getSettings()
      setSettings(s)
      setRecordingConfig((current) => ({
        ...current,
        includeAudio: s.streaming?.recordingAudioEnabled ?? current.includeAudio,
      }))
      setError('')
    } catch (e: any) {
      if (isAuthError(e)) {
        demoteToLogin()
        return
      }
      setError(e.message)
    }
  }

  async function fetchLenses() {
    try {
      const r = await api.getLenses()
      setLenses(r.lenses)
    } catch (e: any) {
      if (isAuthError(e)) demoteToLogin()
    }
  }

  // One poll owner at a time (the Gallery.tsx fetch-generation shape): each
  // status poll takes a generation number, and a superseded poll drops its
  // result instead of writing it. Without the guard, a poll response that
  // was already in flight when an optimistic action landed (start/stop
  // recording, start/stop interval capture) would overwrite that verdict —
  // a stopped recording's REC overlay could resurrect for up to one poll
  // interval.
  let recordingStatusGeneration = 0
  let intervalStatusGeneration = 0
  // Null until the first GET /api/recording/status lands, so an old failure
  // sitting on the device at load time seeds without re-toasting.
  let seenRecordingFailureAtMs: number | null = null

  async function fetchIntervalStatus() {
    const generation = ++intervalStatusGeneration
    try {
      const s = await api.getIntervalCaptureStatus()
      if (generation !== intervalStatusGeneration) return
      const outcome = settleIntervalStatus(s, intervalPending())
      if (outcome.nextPending !== intervalPending()) {
        setIntervalPending(outcome.nextPending)
      }
      if (outcome.applyFlags) {
        setIntervalRunning(s.isRunning)
        setIntervalCompleted(s.completedCaptures)
      }
    } catch (e) {
      console.warn('Failed to fetch interval status:', e)
    }
  }

  async function fetchRecordingStatus() {
    const generation = ++recordingStatusGeneration
    try {
      const s = await api.getRecordingStatus()
      if (generation !== recordingStatusGeneration) return
      const outcome = settleRecordingStatus(s, recordingPending(), seenRecordingFailureAtMs)
      seenRecordingFailureAtMs = outcome.seenFailureAtMs
      if (outcome.nextPending !== recordingPending()) {
        setRecordingPending(outcome.nextPending)
      }
      if (outcome.applyFlags) {
        setIsRecording(s.isRecording)
        setRecordingElapsed(s.elapsedSeconds)
        setIsScheduled(s.isScheduled ?? false)
        setScheduledStartTimeMs(s.scheduledStartTimeMs ?? null)
      }
      if (outcome.failure) {
        const display = recordingFailureDisplay(outcome.failure)
        setError(t(display.messageKey))
      }
    } catch (e) {
      console.warn('Failed to fetch recording status:', e)
    }
  }

  // ── Settings ──
  // Resolves true when the device took the write — the camera flush's
  // mirror repair keys on it (lib/touchedPatch's `settle`).
  async function saveSettings(partial: SettingsPatch): Promise<boolean> {
    setSaving(true)
    try {
      await api.updateSettings(partial)
      setError('')
      return true
    } catch (e: any) {
      setError(e.message)
      return false
    } finally {
      setSaving(false)
    }
  }

  // Issue #25: the debounced camera save PUTs only the keys touched inside
  // the debounce window — each with the value the user set, staged at touch
  // time (lib/touchedPatch) — never what the settings mirror holds at flush
  // time. Two races made the mirror the wrong source: (1) the old whole-
  // mirror PUT let a stale iso/exposure sitting in this tab overwrite what an
  // automation rule (or another client) had just written on the device — the
  // "applies, then reverts a few seconds later" repro; (2) a keys-only PUT
  // that re-read the mirror at flush time sent whatever the last settings GET
  // had put there, and every GET replaces the mirror wholesale (the 30 s
  // poll, the 3 s model-download lane, the visibility refresh). A response
  // landing inside the 400 ms window — even one that STARTED after the edit
  // — put the pre-edit value back on the wire, or an empty body where the
  // server omits null keys. The mirror still updates optimistically and
  // wholesale, exactly as before; only the wire body is the staged patch.
  const pendingCamera = createPendingPatch<CameraSettings>()

  function updateCamera(patch: Partial<CameraSettings>) {
    const current = settings()
    if (!current) return
    const newCam = { ...current.camera, ...patch }
    setSettings({ ...current, camera: newCam })
    pendingCamera.stage(patch)
    debounceSave('camera', flushCamera)
  }

  async function flushCamera() {
    // Taken before any early return: a flush with nothing left to save for
    // (the session ended inside the window) must still empty the patch, or
    // its keys would wait here for the next session's first PUT. signOut
    // clears it too; taking first keeps the flush itself safe, whatever
    // ends a session.
    const flush = pendingCamera.take()
    // Nothing staged (only empty patches armed this timer): nothing to persist.
    if (Object.keys(flush.values).length === 0 || !settings()) return
    if (!(await saveSettings({ camera: flush.values }))) return
    // The device now holds the sent values for these keys. Put them back over
    // a stale GET that flipped the control meanwhile, unless a newer edit has
    // claimed a key — that edit owns the screen until its own flush lands.
    const current = settings()
    if (!current) return
    const camera = flush.settle(current.camera)
    if (camera !== current.camera) setSettings({ ...current, camera })
  }

  // Streaming saves ride the same staged patch as camera (issue #25's
  // discipline, lib/touchedPatch): both entry points stage the patch the
  // caller handed in — touched key → value at touch time — and the flush
  // PUTs exactly that, never the mirror at flush time. The old whole-mirror
  // PUT let a stale value sitting in this tab overwrite what an automation
  // rule or another client had just written, and a settings GET landing
  // inside the debounce window could put the pre-edit value back on the
  // wire. Nested streaming values (the zone lists) are staged by reference
  // under the same contract camera scalars already rely on: callers replace
  // a nested value wholesale ([...current, next], .map/.filter) and never
  // mutate it in place, so the staged reference is still the value the user
  // set at flush time. A
  // whole-object patch stages all of its keys, exactly as it sent before.
  const pendingStreaming = createPendingPatch<StreamingSettings>()

  function updateStreaming(patch: Partial<AllSettings['streaming']>) {
    const current = settings()
    if (!current) return
    const nextStreaming = { ...current.streaming, ...patch }
    setSettings({ ...current, streaming: nextStreaming })
    return nextStreaming
  }

  function updateStreamingAndSave(patch: Partial<AllSettings['streaming']>) {
    if (!updateStreaming(patch)) return
    pendingStreaming.stage(patch)
    void flushStreaming()
  }

  function updateStreamingDebounced(patch: Partial<AllSettings['streaming']>) {
    if (!updateStreaming(patch)) return
    pendingStreaming.stage(patch)
    debounceSave('streaming', flushStreaming)
  }

  async function flushStreaming() {
    // Taken before any early return, exactly as flushCamera: a flush with
    // nothing left to save for (the session ended inside the window) must
    // still empty the patch. signOut clears it too.
    const flush = pendingStreaming.take()
    if (Object.keys(flush.values).length === 0 || !settings()) return
    if (!(await saveSettings({ streaming: flush.values }))) return
    // The device now holds the sent values for these keys. Put them back over
    // a stale GET that flipped the control meanwhile, unless a newer edit has
    // claimed a key — that edit owns the screen until its own flush lands.
    const current = settings()
    if (!current) return
    const streaming = flush.settle(current.streaming)
    if (streaming !== current.streaming) setSettings({ ...current, streaming })
  }

  // ── Actions ──
  async function handleCapture() {
    setCaptureMsg(t('error.capturing'))
    try {
      const result = await api.capturePhoto()
      setCaptureMsg(result.success ? t('error.captured', { name: result.fileName ?? '' }) : t('error.actionFailedMsg', { message: result.error ?? '' }))
    } catch (e: any) {
      setCaptureMsg(t('error.actionFailedMsg', { message: e?.message ?? t('error.captureFailed') }))
    }
    setTimeout(() => setCaptureMsg(''), 4000)
  }

  async function handleSelectLens(index: number) {
    await api.selectLens(index)
    // The switch rebinds the camera: re-read the lens inventory (the `selected`
    // flags the picker chips render from) and the status push (lensId/lensLabel,
    // live zoom of the new lens) — without this the strip's chips go stale.
    void fetchLenses()
    void fetchStatus()
  }

  async function handleResetDefaults() {
    const defaults: CameraSettings = {
      exposureCompensation: 0, iso: null, exposureTime: null,
      focusMode: 'AUTO', focusDistance: null, whiteBalance: 'AUTO',
      colorTemperature: null, zoomRatio: 1.0, frameRate: 30,
      resolution: 'FHD_1080P', stabilization: true, hdrMode: 'OFF', sceneMode: null,
      nightVisionMode: 'OFF', outputRotation: 0, orientationLocked: false,
    }
    // The reset is a whole-document write: it supersedes any camera edit
    // still inside its debounce window. Drop that staged patch, or its flush
    // would re-assert the just-reset keys a moment later.
    pendingCamera.clear()
    await saveSettings({ camera: defaults })
    fetchSettings()
  }

  // ── Stream actions ──
  function handleStartWebStream() {
    return runStreamAction(api.startWebStream, {
      fallbackError: t('error.startWeb'), previewTo: true, bumpNonce: true,
    })
  }

  function handleStopWebStream() {
    return runStreamAction(api.stopWebStream, {
      fallbackError: t('error.stopWeb'), previewTo: false, bumpNonce: true,
    })
  }

  function handleStartRtspStream() {
    return runStreamAction(api.startRtspStream, {
      fallbackError: t('error.startRtsp'), previewTo: null, bumpNonce: false,
    })
  }

  function handleStopRtspStream() {
    return runStreamAction(api.stopRtspStream, {
      fallbackError: t('error.stopRtsp'), previewTo: null, bumpNonce: false,
    })
  }

  // WHIP push opts out of preview/nonce handling exactly like the RTSP pair:
  // the push egress never touches the local preview player.
  function handleStartWhip() {
    return runStreamAction(api.startWhip, {
      fallbackError: t('error.startWhip'), previewTo: null, bumpNonce: false,
    })
  }

  function handleStopWhip() {
    return runStreamAction(api.stopWhip, {
      fallbackError: t('error.stopWhip'), previewTo: null, bumpNonce: false,
    })
  }

  // RTMP push opts out of preview/nonce handling exactly like the WHIP pair:
  // the push egress never touches the local preview player.
  function handleStartRtmp() {
    return runStreamAction(api.startRtmp, {
      fallbackError: t('error.startRtmp'), previewTo: null, bumpNonce: false,
    })
  }

  function handleStopRtmp() {
    return runStreamAction(api.stopRtmp, {
      fallbackError: t('error.stopRtmp'), previewTo: null, bumpNonce: false,
    })
  }

  // ── Interval capture / recording actions ──
  function handleStartIntervalCapture() {
    if (intervalPending() !== null) return Promise.resolve()
    return runResultAction(
      () => api.startIntervalCapture(intervalConfig()),
      t('error.startInterval'),
      () => {
        // Invalidate any in-flight status poll and wait for device confirmation.
        intervalStatusGeneration++
        setIntervalPending('start')
      },
    )
  }

  function handleStopIntervalCapture() {
    if (intervalPending() !== null) return Promise.resolve()
    return runResultAction(api.stopIntervalCapture, t('error.stopInterval'), () => {
      // Invalidate any in-flight status poll and wait for device confirmation.
      intervalStatusGeneration++
      setIntervalPending('stop')
    })
  }

  function handleStartRecording() {
    if (recordingPending() !== null) return Promise.resolve()
    return runResultAction(
      () => api.startRecording(recordingConfig()),
      t('error.startRecording'),
      () => {
        // Invalidate any in-flight status poll and wait for device confirmation
        // instead of flipping flags optimistically (double-click safety).
        recordingStatusGeneration++
        setRecordingPending('start')
      },
      (result) => {
        // A refused start (issue #31: a recording was already live, draining,
        // or on its way) never happened, so there is no pending action — and
        // the status is re-read so the verb follows the device: a recording
        // the dashboard did not know about shows as Stop instead of inviting
        // another start.
        void fetchRecordingStatus()
        const display = recordingStartRefusalDisplay(result)
        return result.error?.trim() || ('messageKey' in display ? t(display.messageKey) : display.deviceHint)
      },
    )
  }

  function handleStopRecording() {
    if (recordingPending() !== null) return Promise.resolve()
    return runResultAction(api.stopRecording, t('error.stopRecording'), () => {
      // Invalidate any in-flight status poll and wait for device confirmation.
      recordingStatusGeneration++
      setRecordingPending('stop')
    })
  }

  // Fast confirmation polling while a start or stop is awaiting the device,
  // bounded by PENDING_TIMEOUT_MS so a silent miss unlocks the verb.
  function watchPendingPoll(
    pending: () => PendingAction | null,
    clearPending: () => void,
    poll: () => Promise<void>,
  ) {
    createEffect(() => {
      if (!pending()) return
      const pollId = window.setInterval(() => {
        if (!isPageHidden()) void poll()
      }, PENDING_POLL_MS)
      const timeoutId = window.setTimeout(() => {
        clearPending()
        void poll()
      }, PENDING_TIMEOUT_MS)
      onCleanup(() => {
        window.clearInterval(pollId)
        window.clearTimeout(timeoutId)
      })
    })
  }

  watchPendingPoll(recordingPending, () => setRecordingPending(null), fetchRecordingStatus)
  watchPendingPoll(intervalPending, () => setIntervalPending(null), fetchIntervalStatus)

  // ── Effects ──
  createEffect(() => { checkAuth() })

  // ── Hash router sync (bidirectional, loop-free) ──
  // hooks/createHashRouteSync owns the single prev-snapshot effect
  // arbitrating hash → state vs state → hash; called here, at the position
  // the pair it replaced always occupied.
  createHashRouteSync({ showGallery, setShowGallery, activeTab, setActiveTab })

  createEffect(() => {
    if (!authenticated()) return

    const refreshDashboard = (force = false) => {
      if (!force && isPageHidden()) return
      void fetchStatus()
      if (force || !status()?.streaming?.isActive) {
        void fetchSettings()
        void fetchLenses()
      }
      void fetchIntervalStatus()
      void fetchRecordingStatus()
    }

    refreshDashboard(true)

    const streamingInactive = () => !status()?.streaming?.isActive
    // The model download rides the settings payload with no SSE push of its
    // own, and a download can also be auto-requested by the device itself
    // (the detection coordinator fetches on the first gated motion event).
    // The settings lane therefore always polls at the slow cadence — so a
    // download the dashboard never saw start still gets discovered — and
    // once the wire state says `downloading`, the fast modelDownload lane
    // takes the settings fetch over and the slow lane backs off.
    const modelDownloading = () => settings()?.streaming?.mlModelState === 'downloading'

    // SSE status push: when the channel is live it replaces the status poll
    // lane entirely; the ladder lane stays armed as automatic fallback for
    // browsers or clients where the stream is capped (503). The channel
    // itself (EventSource, freshness stamps, transport-switch timer) is
    // owned by the status-feed lane; this effect starts it and registers
    // its cleanup at the same points the inline setup always did.
    statusFeed.startTransport()
    onCleanup(() => statusFeed.transportCleanup())

    const ladder = createPollLadder({
      status: { everyTicks: 3, enabled: () => !statusFeed.sseHealthChecker() },
      recording: { everyTicks: 3 },
      intervalCapture: { everyTicks: 5 },
      settings: { everyTicks: 30, enabled: () => !modelDownloading() },
      modelDownload: { everyTicks: 3, enabled: modelDownloading },
      lenses: { everyTicks: 30, enabled: streamingInactive },
    }, (key) => {
      switch (key) {
        case 'status': void fetchStatus(); break
        case 'recording': void fetchRecordingStatus(); break
        case 'intervalCapture': void fetchIntervalStatus(); break
        case 'settings': void fetchSettings(); break
        case 'modelDownload': void fetchSettings(); break
        case 'lenses': void fetchLenses(); break
      }
    }, {
      isVisible: () => !isPageHidden(),
      tickMs: 1000,
    })

    // The SSE freshness checker behind the status lane's gate lives in the
    // status-feed lane (statusFeed.sseHealthChecker above) — evaluated
    // whenever the gate is consulted, per its doc there.

    ladder.start()

    const handleVisibility = () => {
      if (!document.hidden) refreshDashboard(true)
    }
    document.addEventListener('visibilitychange', handleVisibility)
    onCleanup(() => {
      ladder.stop()
      document.removeEventListener('visibilitychange', handleVisibility)
    })
  })

  createEffect(() => {
    if (status()?.streaming?.webStreamingActive) setPreviewVisible(true)
  })

  createEffect(() => {
    const streaming = status()?.streaming
    const nonce = streamNonce()
    if (!streaming?.isActive || !streaming.audioEnabled) {
      void liveAudioPlayer.stop()
      return
    }
    const nextKey = `${streaming.isActive}:${streaming.audioEnabled}:${nonce}`
    if (nextKey === liveAudioPlayer.key) return
    void liveAudioPlayer.start(`/audio?t=${nonce}`, nextKey)
  })

  onCleanup(() => { void liveAudioPlayer.stop() })

  return {
    // Auth
    authChecked, authRequired, authenticated, sessionRole, isViewer,
    sessionPhase: sessionPhaseMemo,
    loginUser, setLoginUser, loginPass, setLoginPass,
    loginError, loginLoading, handleLogin, handleLogout,
    // Core
    settings, status, lenses, error, errorReport, captureMsg, saving,
    previewVisible, setPreviewVisible, streamActionLoading, streamNonce, showGallery, setShowGallery,
    showShortcuts, setShowShortcuts,
    playerMode, setPlayerMode, choosePlayerMode, playerNotice,
    connectionLost,
    // Camera
    updateCamera,
    // Streaming
    updateStreamingAndSave, updateStreamingDebounced,
    // Interval
    intervalConfig, setIntervalConfig, intervalRunning, intervalCompleted, intervalPending,
    // Recording
    recordingConfig, setRecordingConfig, isRecording, recordingElapsed, recordingTimer,
    isScheduled, scheduledStartTimeMs, recordingPhase, recordingPending,
    // Audio
    liveAudioStatus,
    // Actions
    handleCapture, handleSelectLens, handleResetDefaults,
    handleStartWebStream, handleStopWebStream,
    handleStartRtspStream, handleStopRtspStream,
    handleStartWhip, handleStopWhip,
    handleStartRtmp, handleStopRtmp,
    handleStartIntervalCapture, handleStopIntervalCapture,
    handleStartRecording, handleStopRecording,
    // Tabs
    activeTab, setActiveTab,
  }
}
