import { createEffect, createMemo, createSignal, onCleanup } from 'solid-js'
import * as api from '../api/client'
import type { SettingsPatch } from '../api/client'
import { createRecordingTimer } from '../RecordingTimer'
import { createLiveAudioPlayer, type LiveAudioStatus } from '../audio/LiveAudioPlayer'
import { createPollLadder } from './pollLadder'
import { sseLaneHealthy } from './sseHealth'
import { hashRouter, type RouteName } from '../lib/router'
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
import { sessionPhase } from '../lib/sessionPhase'
import { transportSwitchUrl } from '../lib/transportSwitch'
import { closeMedia, openMedia, viewerTarget } from '../lib/viewerStore'
import { hlsSupported, nextPlayerMode, whepSupported, type PlayerMode } from '../video/playerLadder'
import { h264Supported } from '../video/h264Player'
import { t } from '../lib/i18n'
import type {
  AllSettings, DeviceStatus, LensInfo, CameraSettings,
  FocusMode, WhiteBalance, Resolution, HdrMode,
  IntervalCaptureConfig, RecordingConfig,
  FlashMode, RecordingQuality, SessionRole,
} from '../types'

/** Consecutive status-lane failures before the dashboard shows the connection-lost banner. */
const CONNECTION_LOST_FAILURES = 3
// The server announces an HTTP/HTTPS switch just before it restarts the
// listener, then rebinds within a couple hundred milliseconds. Waiting a
// little longer before navigating keeps the reload from landing on the closed
// port (the browser would show a connection error page with no JS to retry).
const TRANSPORT_SWITCH_DELAY_MS = 1_500

export function useAppState() {
  // ── Auth ──
  const [authChecked, setAuthChecked] = createSignal(false)
  const [authRequired, setAuthRequired] = createSignal(false)
  const [authenticated, setAuthenticated] = createSignal(false)
  // The signed-in session's role: admin by default (auth off, pre-role
  // servers), viewer for the read-only pair. Server-derived on every
  // load/login — auth state itself is never persisted client-side (the
  // httpOnly cookie is the store), so the role follows the same pattern.
  const [sessionRole, setSessionRole] = createSignal<SessionRole>('admin')
  const isViewer = createMemo(() => authenticated() && sessionRole() === 'viewer')
  // The auth lifecycle as one derived verdict (lib/sessionPhase): booting →
  // open/locked → signedIn. Demotion is a transition (signOut below), not a
  // resting variant — see the lib module's doc.
  const sessionPhaseMemo = createMemo(() => sessionPhase(authChecked(), authRequired(), authenticated()))
  const [loginUser, setLoginUser] = createSignal('')
  const [loginPass, setLoginPass] = createSignal('')
  const [loginError, setLoginError] = createSignal('')
  const [loginLoading, setLoginLoading] = createSignal(false)

  // ── Core state ──
  const [settings, setSettings] = createSignal<AllSettings | null>(null)
  const [status, setStatus] = createSignal<DeviceStatus | null>(null)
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
  const [playerMode, setPlayerMode] = createSignal<PlayerMode>(
    nextPlayerMode('mjpeg', !whepSupported(), !h264Supported(), false, hlsSupported()),
  )

  // ── Connection health ──
  // The status lane fails when fetchStatus errors; the SSE lane reports its
  // own openness. connectionLost is only true once the poll lane has failed
  // several times in a row AND the SSE channel is not open — a single
  // success (or a reopened stream) clears it again.
  const [statusFailures, setStatusFailures] = createSignal(0)
  const [sseConnected, setSseConnected] = createSignal(false)
  const connectionLost = createMemo(() => statusFailures() >= CONNECTION_LOST_FAILURES && !sseConnected())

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

  // ── Settings Tabs ──
  const [activeTab, setActiveTab] = createSignal<'camera' | 'app'>('camera')

  // Per-section debounce slots (lib/sectionedDebounce): the camera and app
  // tabs save disjoint sections, so one shared timer would let the
  // last-edited tab silently replace the other tab's pending PUT (and the
  // 30 s poll would revert it).
  const debounceSave = createSectionedDebouncer()

  function isAuthError(e: any): boolean {
    if (e?.status === 401) return true
    const msg = e?.message ?? ''
    return msg.includes('401') || msg.includes('Authentication required')
  }

  // Auth turning on mid-session (enabled from another device, a revoked or
  // expired session) lands every API call in the 401 path. Demote to the
  // sign-in screen, not just the authenticated flag: authRequired was set
  // false at load (auth was off then), and the login screen renders only
  // when authRequired && !authenticated.
  function demoteToLogin() {
    signOut({ demoted: true })
  }

  // The one session wipe, shared by the deliberate logout and the 401
  // demotion: same six resets either way, and `demoted` additionally arms
  // authRequired (the demotion's whole point). The recording/interval lanes
  // and their generation counters are deliberately NOT reset — an in-flight
  // poll's guarded write landing after a sign-out is today's behavior.
  function signOut(opts: { demoted: boolean }) {
    if (opts.demoted) setAuthRequired(true)
    setAuthenticated(false)
    setSessionRole('admin')
    setSettings(null)
    // A camera edit still inside its debounce window dies with the session.
    // The staged patch holds values THIS session's user set, and the tracker
    // lives as long as the app — left alone, its keys would ride along with
    // the next session's first camera PUT.
    pendingCamera.clear()
    setStatus(null)
    setStatusFailures(0)
    setSseConnected(false)
    setRecordingPending(null)
    setIntervalPending(null)
    seenRecordingFailureAtMs = null
  }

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

  // ── Auth handlers ──
  async function checkAuth() {
    try {
      const authStatus = await api.getAuthStatus()
      if (!authStatus.required) {
        setAuthRequired(false)
        setAuthenticated(true)
        setSessionRole('admin')
      } else {
        setAuthRequired(true)
        try {
          const session = await api.getSessionStatus()
          setAuthenticated(session.authenticated)
          setSessionRole(session.role ?? 'admin')
        } catch {
          setAuthenticated(false)
          setSessionRole('admin')
        }
      }
    } catch {
      // Fail-open, deliberate: a probe failure renders the admin-implied
      // dashboard instead of bricking it. If auth is actually armed, the
      // next authenticated fetch 401s and demoteToLogin() lands the login
      // screen — the wrong window is one round trip and self-heals. The
      // alternative (failing closed) would lock the owner out of the no-auth
      // LAN dashboard on any transient probe error.
      setAuthRequired(false)
      setAuthenticated(true)
      setSessionRole('admin')
    } finally {
      setAuthChecked(true)
    }
  }

  async function handleLogin(e: Event) {
    e.preventDefault()
    if (loginLoading()) return
    setLoginLoading(true)
    setLoginError('')
    try {
      const result = await api.login(loginUser(), loginPass())
      setAuthenticated(true)
      setSessionRole(result.role ?? 'admin')
    } catch (e: any) {
      setLoginError(e.message || t('error.loginFailed'))
    } finally {
      setLoginLoading(false)
    }
  }

  async function handleLogout() {
    try { await api.logout() } catch { }
    signOut({ demoted: false })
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

  async function fetchStatus() {
    try {
      const s = await api.getStatus()
      setStatus(s)
      setStatusFailures(0)
    } catch (e: any) {
      if (isAuthError(e)) {
        demoteToLogin()
        return
      }
      setStatusFailures((n) => n + 1)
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

  function updateStreaming(patch: Partial<AllSettings['streaming']>) {
    const current = settings()
    if (!current) return
    const nextStreaming = { ...current.streaming, ...patch }
    setSettings({ ...current, streaming: nextStreaming })
    return nextStreaming
  }

  function updateStreamingAndSave(patch: Partial<AllSettings['streaming']>) {
    const nextStreaming = updateStreaming(patch)
    if (nextStreaming) saveSettings({ streaming: nextStreaming })
  }

  function updateStreamingDebounced(patch: Partial<AllSettings['streaming']>) {
    const nextStreaming = updateStreaming(patch)
    if (nextStreaming) debounceSave('streaming', () => saveSettings({ streaming: nextStreaming }))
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
  // hash → state: every hash source (deep links, back/forward, the service
  // worker's notification click) lands here once and maps onto the existing
  // tab/gallery signals; the viewer deep link additionally opens the shared
  // media overlay. The previous-route bookkeeping closes that deep-linked
  // viewer when the route leaves it — without reading the viewer store, so
  // ordinary openMedia() calls (event feed, timeline) never bounce off this
  // effect.
  const router = hashRouter()
  createEffect((prev?: { name: RouteName; mediaId?: string }) => {
    const route = router.route()
    // Media-viewer deep links: #/gallery/<id> (classic) and #/media/<id>
    // (next UI) both open the shared viewer, and leaving either closes it.
    const prevOnMedia = prev?.mediaId != null && (prev.name === 'gallery' || prev.name === 'media')
    const stillSameMedia = route.mediaId != null && route.mediaId === prev?.mediaId &&
      (route.name === 'gallery' || route.name === 'media')
    if (prevOnMedia && !stillSameMedia) {
      closeMedia()
    }
    if ((route.name === 'gallery' || route.name === 'media') && route.mediaId &&
        viewerTarget()?.id !== route.mediaId) {
      openMedia(route.mediaId)
    }
    if (route.name === 'gallery') {
      if (!showGallery()) setShowGallery(true)
    } else {
      if (showGallery()) setShowGallery(false)
      if (route.name === 'settings' || route.name === 'events') {
        if (activeTab() !== 'app') setActiveTab('app')
        if (route.name === 'events') {
          queueMicrotask(() => {
            document.getElementById('event-feed-anchor')?.scrollIntoView({ behavior: 'smooth', block: 'start' })
          })
        }
      }
    }
    return { name: route.name, mediaId: route.mediaId }
  })

  // state → hash: user-driven tab/gallery changes rewrite the hash only when
  // it contradicts the state (the '#/' default is compatible with either
  // tab), so the pair settles in one hop instead of oscillating.
  createEffect(() => {
    const open = showGallery()
    const tab = activeTab()
    const route = router.route()
    if (open && route.name !== 'gallery') {
      router.navigate({ name: 'gallery' })
    } else if (!open && route.name === 'gallery') {
      router.navigate({ name: tab === 'app' ? 'settings' : 'dashboard' })
    } else if (!open && tab !== 'app' && (route.name === 'settings' || route.name === 'events')) {
      router.navigate({ name: 'dashboard' })
    }
  })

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
    // browsers or clients where the stream is capped (503).
    let eventSource: EventSource | null = null
    try {
      eventSource = new EventSource('/api/events')
      eventSource.addEventListener('status', (ev) => {
        try {
          const parsed = JSON.parse((ev as MessageEvent).data)
          setStatus(parsed)
        } catch { }
      })
      // Feed the connection-lost banner: the stream counts as connected from
      // open until its next error (EventSource reconnects on its own) — and,
      // critically, only while events actually arrive. A half-open socket
      // (device yanked off the network without a TCP reset) keeps readyState
      // OPEN forever; without the freshness check the push lane would stay
      // "connected", the poll lane stay disarmed, and the dashboard sit on
      // stale telemetry behind a stale LIVE badge. The server pushes a
      // status event every second, so silence past SSE_STALE_MS means dead.
      eventSource.onopen = () => { lastSseEventAt = Date.now(); setSseConnected(true) }
      eventSource.onerror = () => setSseConnected(false)
      eventSource.addEventListener('status', () => { lastSseEventAt = Date.now() })
      // The TLS toggle restarts the listener under the other scheme. Follow
      // it: the page reloads onto the same host/port/path once the new
      // listener has had time to bind. A page already on the announced
      // scheme (the event raced its own reload) stays put.
      let transportSwitchTimer: number | undefined
      eventSource.addEventListener('transport', (ev) => {
        let scheme: unknown
        try {
          scheme = (JSON.parse((ev as MessageEvent).data) as { scheme?: unknown }).scheme
        } catch {
          return
        }
        const target = transportSwitchUrl(window.location.href, scheme)
        if (!target) return
        // A second notice supersedes the pending navigation (a rapid toggle
        // back and forth), so the tab follows the newest scheme instead of
        // landing on the one a stale timer captured.
        if (transportSwitchTimer !== undefined) window.clearTimeout(transportSwitchTimer)
        transportSwitchTimer = window.setTimeout(
          () => window.location.replace(target),
          TRANSPORT_SWITCH_DELAY_MS,
        )
      })
      onCleanup(() => {
        eventSource?.close()
        if (transportSwitchTimer !== undefined) window.clearTimeout(transportSwitchTimer)
      })
    } catch {
      eventSource = null
    }

    const ladder = createPollLadder({
      status: { everyTicks: 3, enabled: () => !sseHealthChecker() },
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

    // Track SSE liveness with a small grace: a closed stream re-arms the
    // lane, and so does an open-but-silent one. Evaluated whenever the
    // status lane's gate is consulted — every 3rd tick (~3 s) while the
    // verdict is dead (the lane fires and resets its counter), every tick
    // (~1 s) while healthy (the closed gate leaves the counter saturated,
    // so it is consulted each tick). The onopen/onerror writes make visible
    // transitions instant; this checker is the backstop for the half-open
    // socket no event ever reports (corrected within SSE_STALE_MS). It
    // publishes the verdict into sseConnected so the poll-lane gate and the
    // connection-lost banner can never disagree.
    let sseAliveAt = 0
    let lastSseEventAt = 0
    function sseHealthChecker(): boolean {
      if (eventSource && eventSource.readyState === EventSource.OPEN) sseAliveAt = Date.now()
      const healthy = sseLaneHealthy(Date.now(), eventSource?.readyState === EventSource.OPEN, sseAliveAt, lastSseEventAt)
      setSseConnected(healthy)
      return healthy
    }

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
    playerMode, setPlayerMode,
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
