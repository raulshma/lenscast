import { Show, createSignal, createEffect, on, onCleanup } from 'solid-js'
import type { JSX } from 'solid-js'
import type { DeviceStatus } from '../types'
import type { LiveAudioStatus } from '../audio/LiveAudioPlayer'
import { useZoomable, type VerticalSwipeDrag } from '../hooks/useZoomable'
import { useFullscreen } from '../hooks/useFullscreen'
import { createPushToTalk } from '../hooks/usePushToTalk'
import { flashLater } from '../lib/flashLater'
import ConnectionQualityIndicator from './ConnectionQualityIndicator'
import StreamToggleNotice from './StreamToggleNotice'
import { fullscreenRequests, previewFullscreenActive, setPreviewFullscreenActive } from '../lib/fullscreenBridge'
import { higherOverlayOpen } from '../lib/viewerStore'
import { previewAdjustStore } from '../lib/previewAdjustStore'
import { GAMMA_FILTER_ID, gammaCssFilter, gammaExponent } from '../lib/previewAdjust'
import { gammaForSwipe, volumeForSwipe } from '../lib/previewSwipe'
import { pickPreviewLane } from '../lib/streamStats'
import {
  nextStreamStatsOverlayMode,
  streamStatsOverlayMounted,
  streamStatsOverlayStore,
  streamStatsOverlayVisible,
  type StreamStatsGate,
  type StreamStatsOverlayMode,
} from '../lib/streamStatsOverlay'
import { tapToFocus as apiTapToFocus } from '../api/client'
import { API_DEFAULTS } from '../api/defaults'
import { h264Supported } from '../video/h264Player'
import { cyclePlayerMode, hlsSupported, nextPlayerMode, type PlayerMode } from '../video/playerLadder'
import { h264TuningStore } from '../lib/h264TuningStore'
import { nextH264Preset, type H264Preset } from '../video/h264Tuning'
import { H264_PROFILE_KEYS } from '../lib/labelKeys'
import { usePreviewRungs, type PreviewMedia } from '../hooks/usePreviewRungs'
import { useCopyText } from '../hooks/useCopyText'
import { downloadBlob, snapshotUrl } from '../lib/download'
import { doubleTapVerdict } from '../lib/doubleTap'
import { canShareFiles, shareSnapshotImage, snapshotFileName } from '../lib/share'
import { previewActionsModeStore } from '../lib/previewActionsMode'
import { motionOverlayHeld, motionOverlayRequested, motionOverlayShown, setMotionOverlay } from '../lib/motionOverlayStore'
import { t, type MessageKey } from '../lib/i18n'

/** A rung's own media element — the box a picture overlay maps onto. Defined with the rungs in hooks/usePreviewRungs; re-exported here for the overlays that import it from this component. */
export type { PreviewMedia } from '../hooks/usePreviewRungs'

interface Props {
  status: () => DeviceStatus | null
  previewVisible: () => boolean
  streamNonce: () => number
  streamActionLoading: () => boolean
  isRecording: () => boolean
  captureMsg: () => string
  liveAudioStatus: () => LiveAudioStatus
  recordingTimer: { formatElapsed: () => string }
  /** The live preview's player rung, owned by useAppState so the P shortcut cycles it. */
  playerNotice?: () => string
  playerMode: () => PlayerMode
  /** Moves the rung without remembering it — the ladder's own demotions and recoveries. */
  setPlayerMode: (mode: PlayerMode) => void
  /**
   * The operator's own choice (the player button): shown now and remembered
   * for the next visit (issue #41). Absent, the button falls back to
   * [setPlayerMode] and nothing is remembered.
   */
  choosePlayerMode?: (mode: PlayerMode) => void
  handleCapture: () => void
  handleStartWebStream: () => void
  handleStopWebStream: () => void
  handleStartRtspStream: () => void
  handleStopRtspStream: () => void
  setPreviewVisible: (v: boolean) => void
  /** True once both telemetry lanes are dead — the LIVE badge must not lie. */
  connectionLost: () => boolean
  /**
   * The camera controls strip as a slot: each shell passes its own skin
   * (classic markup or the nx kit renderer); this component owns only the
   * host geometry — pinned to the container's bottom edge, over live video
   * only, reachable in fullscreen, with taps kept off the focus surface.
   */
  stripOverlay?: () => JSX.Element
  /** Lifts the fullscreen active bit to App so higher-overlay Escape coordination includes it. */
  onFullscreenChange?: (active: boolean) => void
  /**
   * False while the host has parked the preview where the user cannot see
   * or interact with it (the persistent shell's hidden holding pen):
   * distinct from [previewVisible], which stays true across that re-parent —
   * an active push-to-talk hold must stop without waiting for a pointer
   * release the hidden element may never see. Absent or true = interactive.
   */
  interactionVisible?: () => boolean
  /**
   * A layer over the picture, as a slot (the masking-zone editor, the motion
   * overlay): it receives the accessor for the mounted media element of the
   * rung on stage — the box zones are mapped onto — and renders as the
   * container's last child, above its overlays. Absent: nothing is rendered.
   */
  pictureOverlay?: (media: () => PreviewMedia | undefined) => JSX.Element
  /**
   * True while the picture's gestures (wheel zoom, pinch, pan, double-click)
   * are locked because another surface owns the pointer. A lock always
   * starts from an unzoomed picture. Absent or false: gestures run as ever.
   */
  gesturesLocked?: () => boolean
  /**
   * Enables the beta UI's compact icon-first action bar with styled tooltips
   * and a persisted toggle to switch back to full-text buttons.
   */
  compactActions?: boolean
  /**
   * The monitoring deck (issue #40): what a read-only viewer session gets.
   * Only the actions a viewer can use — player rung, stats, full screen,
   * snap, share, talk — each with its text label beside the icon, the bar
   * leading the section above the picture, no tap-to-focus, and a Snap that
   * never asks the device to save. Read once at mount: the deck is a
   * property of the shell that mounts the player, not a state that flips.
   * Absent: the operator deck as ever. On both decks a double tap or a
   * double-click toggles full screen instead of zooming (issue #41).
   */
  monitor?: boolean
}

/**
 * One stream URL row's copy affordance: a one-tap clipboard button that
 * flips to a checkmark for a moment (the caller owns the `copied` state, so
 * the web and RTSP rows share one reset timer). The tooltip text follows the
 * copy→copied flip; beta speaks data-tooltip (the gates come in as props),
 * classic keeps the native title.
 */
function UrlCopyButton(props: {
  copied: () => boolean
  onCopy: () => void
  tipAttr: (text: string) => string | undefined
  titleAttr: (text: string) => string | undefined
}) {
  const label = () => (props.copied() ? t('preview.copied') : t('preview.copy'))
  return (
    <button
      type="button"
      class="url-copy-btn"
      classList={{ 'url-copy-btn-copied': props.copied() }}
      onClick={props.onCopy}
      aria-label={label()}
      data-tooltip={props.tipAttr(label())}
      title={props.titleAttr(label())}
    >
      <Show when={props.copied()} fallback={
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
          <rect x="9" y="9" width="13" height="13" rx="2" />
          <path d="M5 15H4a2 2 0 01-2-2V4a2 2 0 012-2h9a2 2 0 012 2v1" />
        </svg>
      }>
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
          <path d="M20 6L9 17l-5-5" />
        </svg>
      </Show>
    </button>
  )
}

/**
 * The gamma filter's SVG definitions (issue #45), built imperatively — the
 * camel-cased feFunc tags are not in every JSX runtime's SVG vocabulary, and
 * createElementNS leaves nothing to chance. One filter rides the container;
 * every rung's media element references it by `url(#…)` while the gamma is
 * off-neutral (lib/previewAdjust's gammaCssFilter), and the exponent effect
 * below keeps its three channel functions at `1/γ`. The defs carry no size
 * and never paint.
 */
function buildGammaDefs(host: HTMLElement) {
  if (host.querySelector('svg.preview-gamma-defs')) return
  const NS = 'http://www.w3.org/2000/svg'
  const svg = document.createElementNS(NS, 'svg')
  svg.setAttribute('class', 'preview-gamma-defs')
  svg.setAttribute('aria-hidden', 'true')
  svg.setAttribute('focusable', 'false')
  const defs = document.createElementNS(NS, 'defs')
  const filter = document.createElementNS(NS, 'filter')
  filter.setAttribute('id', GAMMA_FILTER_ID)
  filter.setAttribute('color-interpolation-filters', 'sRGB')
  const transfer = document.createElementNS(NS, 'feComponentTransfer')
  for (const tag of ['feFuncR', 'feFuncG', 'feFuncB']) {
    const fn = document.createElementNS(NS, tag)
    fn.setAttribute('type', 'gamma')
    fn.setAttribute('exponent', '1')
    fn.setAttribute('amplitude', '1')
    fn.setAttribute('offset', '0')
    transfer.appendChild(fn)
  }
  filter.appendChild(transfer)
  defs.appendChild(filter)
  svg.appendChild(defs)
  host.appendChild(svg)
}

const STATS_STATE_KEYS: Record<StreamStatsOverlayMode, MessageKey> = {
  auto: 'stats.state.auto',
  on: 'stats.state.on',
  off: 'stats.state.off',
}

/** The Stats button's label parts: the current and the next cycle state. */
function statsStateLabel(mode: StreamStatsOverlayMode): { state: string; next: string } {
  const next = nextStreamStatsOverlayMode(mode)
  return { state: t(STATS_STATE_KEYS[mode]).toUpperCase(), next: t(STATS_STATE_KEYS[next]).toUpperCase() }
}

const H264_PRESET_LABEL_KEYS: Record<H264Preset, MessageKey> = {
  auto: 'preview.h264Auto',
  low: 'preview.h264LowLatency',
  balanced: 'preview.h264Balanced',
}

/** The H.264 tuning button's label parts: the current and the next preset.
 *  Named for preview.h264Title's {preset}/{next} placeholders — unlike the
 *  stats label above, whose template takes {state}. */
function h264PresetLabel(preset: H264Preset): { preset: string; next: string } {
  const next = nextH264Preset(preset)
  return { preset: t(H264_PRESET_LABEL_KEYS[preset]).toUpperCase(), next: t(H264_PRESET_LABEL_KEYS[next]).toUpperCase() }
}

export default function StreamPreview(props: Props) {
  const st = () => props.status()
  const isActive = () => !!st()?.streaming?.isActive
  const webStreamingEnabled = () => st()?.streaming?.webStreamingEnabled ?? API_DEFAULTS.webStreamingEnabled
  const webActive = () => st()?.streaming?.webStreamingActive ?? API_DEFAULTS.webStreamingActive
  const rtspEnabled = () => st()?.streaming?.rtspEnabled ?? API_DEFAULTS.rtspEnabled
  const rtspActive = () => st()?.streaming?.rtspStreamingActive ?? API_DEFAULTS.rtspStreamingActive
  // The locked-mount truth: the device says a live stream's camera bind is
  // denied under lock. The stage swaps to the placeholder (players unmount —
  // the futile ladder churn stops with them) and says so, instead of staging
  // a black screen no error can explain. Absent on older firmware → never
  // blocked, the old behavior exactly.
  const blockedByLock = () => st()?.cameraBlockedByLock === true
  const stageLive = () => props.previewVisible() && webActive() && !blockedByLock()

  // Stream-stats overlay (issue #25): the indicator follows the preview's
  // own lane (MJPEG rung → the MJPEG clients' measured lane, WHEP rung →
  // libwebrtc's, H264/HLS rung → the encoded encoder-output lane) and the
  // persisted auto/on/off toggle, cycled from the action bar's Stats button
  // and the T shortcut. auto = the legacy gate — live + visible + Adaptive
  // Bitrate on + lane data; on drops the adaptive condition; off never
  // shows.
  // The preview adjustment (issue #45): gamma for this picture (the filter
  // below) and volume for the live-audio lane (applied in useAppState). Both
  // are this browser's view preferences — the store is the one truth the
  // keys, the swipe, and the OSD all read.
  const previewAdjust = previewAdjustStore()
  const gammaFilterCss = () => gammaCssFilter(previewAdjust.gamma())
  // The H.264 tuning preference (issue #46): this browser's preset and its
  // benchmark winner, read by the H.264 rung per frame and cycled/measured
  // from the action bar below. A view preference like gamma/volume — the
  // store is the one truth the buttons and the player both read.
  const h264Tuning = h264TuningStore()

  const statsOverlay = streamStatsOverlayStore()
  const statsGate = (): StreamStatsGate => ({
    previewLive: isActive() && props.previewVisible(),
    adaptiveEnabled: st()?.adaptiveBitrate?.enabled === true,
    laneAvailable: pickPreviewLane(playerMode(), st()) !== null,
  })
  // Mount and visibility are two verdicts over one gate. The toggle (and
  // auto's adaptive term) decide whether the indicator exists; the lane's
  // data only hides it. A lane switch lands here as "the new lane has not
  // reported yet" — unmounting on that collapsed the panel the operator had
  // opened and emptied its sparkline history on every switch.
  const statsMounted = () => streamStatsOverlayMounted(statsOverlay.mode(), statsGate())
  const statsVisible = () => streamStatsOverlayVisible(statsOverlay.mode(), statsGate())
  const statsLabel = () => statsStateLabel(statsOverlay.mode())

  const actionsMode = previewActionsModeStore()
  const monitor = props.monitor === true
  // The monitoring deck always speaks in labels, so the icon-first skin and
  // its label-mode toggle stand down for it; it keeps the styled tooltips
  // (they say more than a label fits) and, like the compact skin, no native title.
  const isCompactActions = () => !!props.compactActions && !monitor && actionsMode.mode() === 'compact'
  const speaksTooltips = () => !!props.compactActions || monitor
  const tipAttr = (text: string) => (speaksTooltips() ? text : undefined)
  const titleAttr = (text: string) => (speaksTooltips() ? undefined : text)

  // Double tap or double-click on the picture, on either deck (the
  // monitoring deck since issue #40, the operator's since #41): full screen,
  // the gesture a hand reaches for on a phone — and zoom comes back to the
  // full frame first (lib/doubleTap's verdict). The tap itself is recognized
  // in useZoomable, off the touch events, and fires on the second tap's
  // touchend, where requestFullscreen is allowed. Pinch, wheel and pan stay
  // the way in to a magnified picture.
  function handleDoubleTap() {
    const verdict = doubleTapVerdict(zoom.isZoomed(), fullscreen.active())
    if (verdict === 'reset-zoom') zoom.resetZoom()
    else fullscreen.toggle()
  }

  // The motion overlay's switch (motionOverlayStore). Its label and tip
  // say whether the overlay is drawn and what the click does; a motion-zone
  // edit holds it on, and says so, for the edit's length.
  const motionLabel = () =>
    motionOverlayHeld()
      ? t('motion.overlay.label')
      : t('motion.overlay.labelState', { state: t(motionOverlayShown() ? 'motion.overlay.stateOn' : 'motion.overlay.stateOff') })
  const motionTitle = () =>
    motionOverlayHeld()
      ? t('motion.overlay.titleHeld')
      : t(motionOverlayShown() ? 'motion.overlay.titleOn' : 'motion.overlay.titleOff')

  const [focusIndicator, setFocusIndicator] = createSignal<{ x: number; y: number; visible: boolean }>({
    x: 0,
    y: 0,
    visible: false,
  })

  // The player rung is owned by useAppState (so the P shortcut and this
  // component's ladder fall-down drive the same signal); these two one-line
  // adapters adapt the props to the accessor/setter shape the rung hook takes.
  const playerMode = () => props.playerMode()
  const setPlayerMode = (mode: PlayerMode) => props.setPlayerMode(mode)
  // The player button is the operator choosing: it goes through the
  // remembering setter, where the ladder's moves above never do.
  const choosePlayerMode = (mode: PlayerMode) =>
    (props.choosePlayerMode ? props.choosePlayerMode(mode) : setPlayerMode(mode))

  // ── Preview rungs (hooks/usePreviewRungs — the WHEP/H264/HLS/MJPEG
  // players, their memo gates and teardowns, and the MJPEG error ladder,
  // extracted verbatim from this component). Called here, in the component
  // body at the rungs' original position, so Solid ownership and effect
  // creation order are unchanged — the gates move with the effects.
  const {
    whepVideo, setWhepVideo, h264Canvas, setH264Canvas,
    hlsVideo, setHlsVideo, mjpegImg, setMjpegImg,
    useMjpegFetch, mjpegFrameUrl, handleMjpegError,
    activeMedia, setPreviewErrorCount,
  } = usePreviewRungs({
    playerMode,
    setPlayerMode,
    previewVisible: props.previewVisible,
    webActive,
    blockedByLock,
    streamNonce: props.streamNonce,
    setPreviewVisible: props.setPreviewVisible,
    isActive,
  })

  // The push-to-talk hold (hooks/usePushToTalk — the engine extracted from
  // this component: the mic tap, the WS/fallback chunk routing, the hold
  // phase machine from lib/pttPhase, and the transient status line). The
  // component keeps only the button and the stage-loss effect below;
  // unmount teardown is the engine's dispose(). Known wart, deliberately
  // kept: the phantom "Talking…" label while the mic-permission dialog is
  // up (arming is busy) — the label doubles as press feedback, and the
  // honest fix is a third locale key across the i18n files, deferred to a
  // UX wave.
  const ptt = createPushToTalk()
  const talking = ptt.talking
  const talkMsg = ptt.message
  onCleanup(() => ptt.dispose())

  // ── URL copy: the bars exist to hand the stream link to another device,
  // so a one-tap clipboard affordance with a brief "copied" state. The
  // shared useCopyText ladder (Clipboard API → execCommand, so plain-HTTP
  // LAN users still get one-tap copy) flashes the row's key ONLY on a
  // successful copy — the old inline ladder flashed "copied"
  // unconditionally, ignoring the execCommand result. ──
  const urlCopy = useCopyText({ ms: 2000 })
  const copiedUrl = urlCopy.value

  async function copyUrl(which: 'web' | 'rtsp', url: string) {
    await urlCopy.copy(url, which)
  }

  // One tap on the picture focuses the camera there. The second click of a
  // double-click is not a tap but half of the full-screen gesture (which
  // fires on the dblclick that follows): the first click already focused.
  const handleStreamClick = async (e: MouseEvent) => {
    if (e.detail > 1) return
    const container = e.currentTarget as HTMLElement
    const rect = container.getBoundingClientRect()
    const x = (e.clientX - rect.left) / rect.width
    const y = (e.clientY - rect.top) / rect.height

    setFocusIndicator({ x, y, visible: true })
    setTimeout(() => setFocusIndicator((prev) => ({ ...prev, visible: false })), 1500)

    try {
      await apiTapToFocus(x, y)
    } catch (err) {
      console.error('Tap to focus failed:', err)
    }
  }

  // The fullscreen swipe's anchor (issue #45): the values at touch-down,
  // re-captured whenever the hook mints a new swipe id (each gesture, and
  // after any lock/pinch takeover). The map itself is lib/previewSwipe's.
  let swipeAnchorId = -1
  let swipeAnchorGamma = 1
  let swipeAnchorVolume = 1
  function handleVerticalSwipe(drag: VerticalSwipeDrag) {
    if (drag.phase === 'end') {
      swipeAnchorId = -1
      return
    }
    if (drag.id !== swipeAnchorId) {
      swipeAnchorId = drag.id
      swipeAnchorGamma = previewAdjust.gamma()
      swipeAnchorVolume = previewAdjust.volume()
    }
    if (drag.target === 'gamma') {
      previewAdjust.setGamma(gammaForSwipe(swipeAnchorGamma, drag.dyPx, drag.heightPx))
    } else {
      previewAdjust.setVolume(volumeForSwipe(swipeAnchorVolume, drag.dyPx, drag.heightPx))
    }
  }

  const zoom = useZoomable({
    minScale: 1,
    maxScale: 10,
    wheelZoomFactor: 0.15,
    enabled: () => !props.gesturesLocked?.() && stageLive(),
    onDoubleTap: handleDoubleTap,
    onVerticalSwipe: handleVerticalSwipe,
    // Fullscreen only (issue #45): the dashboard picture is small and ringed
    // by controls, so a swipe there would fight every surface around it. The
    // bridge bit covers the CSS-overlay fallback too — it is set from the
    // same active verdict, native or not.
    verticalSwipeEnabled: () => previewFullscreenActive(),
  })
  // Zoom belongs to one picture: locks, mode changes (manual or fallback),
  // stage loss and stream replacements all start from the full frame again.
  // The tracked reads fire on every status refresh too (stageLive walks to
  // the status signal), so the reset is change-gated: only an actual mode /
  // nonce flip, a lock, or a stage that died resets — a refresh that keeps
  // the stage live preserves the operator's zoom.
  let lastZoomedMode: PlayerMode | undefined
  let lastZoomedNonce: number | undefined
  createEffect(() => {
    const mode = playerMode()
    const nonce = props.streamNonce()
    const locked = props.gesturesLocked?.() === true
    const live = stageLive()
    if (locked || !live || mode !== lastZoomedMode || nonce !== lastZoomedNonce) zoom.resetZoom()
    lastZoomedMode = mode
    lastZoomedNonce = nonce
  })
  // The one transform string every zoomable surface carries (image, WHEP,
  // HLS and WebCodecs elements alike) — the hook's own spelling of "how the
  // stage is magnified" (useZoomable's zoomTransform), so a future transform
  // change cannot leave a player behind.
  const zoomTransform = zoom.transform

  // ── Fullscreen preview + screen wake lock (issue #17) ──
  // The container is shared with useZoomable (same geometry-aware clamps); a
  // second ref captures the element for the fullscreen hook. The wake lock is
  // fullscreen-scoped: it holds the screen only while the preview is
  // fullscreen AND showing a live stream, and releases on exit/stop/unmount.
  const [previewContainer, setPreviewContainer] = createSignal<HTMLElement | null>(null)
  const [fullscreenMsg, setFullscreenMsg] = createSignal('')
  const flashFullscreenMsg = flashLater(setFullscreenMsg, 4000)
  const fullscreen = useFullscreen({
    container: previewContainer,
    streamActive: () => webActive() && props.previewVisible(),
    higherOverlayActive: higherOverlayOpen,
    onActiveChange: (active) => {
      // The bridge's other half: the app asks for a toggle from the F key
      // (lib/fullscreenBridge), and reads the state back here.
      setPreviewFullscreenActive(active)
      props.onFullscreenChange?.(active)
    },
    onHint: (key) => flashFullscreenMsg(t(key)),
  })
  // The F key (issue #41): each request the bridge counts is one toggle,
  // answered here where the full-screen hook lives. Deferred, so mounting
  // the preview never answers requests made before it existed.
  createEffect(on(fullscreenRequests, () => fullscreen.toggle(), { defer: true }))
  onCleanup(() => setPreviewFullscreenActive(false))

  // The adjustment OSD (issue #45): the answer to a key or a swipe, drawn
  // inside the container (the only place visible in native fullscreen) at
  // the corner the gesture came from — gamma bottom-left, volume
  // bottom-right. Deferred effects: mounting never announces the stored
  // values, only a change made here does.
  const [gammaMsg, setGammaMsg] = createSignal('')
  const [volumeMsg, setVolumeMsg] = createSignal('')
  const [tuningMsg, setTuningMsg] = createSignal('')
  const flashGammaMsg = flashLater(setGammaMsg, 1500)
  const flashVolumeMsg = flashLater(setVolumeMsg, 1500)
  const flashTuningMsg = flashLater(setTuningMsg, 2500)
  // The tuning buttons' answers (issue #46): a preset cycle confirms itself
  // in the bottom-center pill; the benchmark announces its start there and
  // its winner (or why nothing was applied) when the trials finish. The
  // run itself is the store's — this handler only talks to the pill.
  function cycleH264Preset() {
    h264Tuning.cyclePreset()
    flashTuningMsg(t('preview.h264Label', { preset: t(H264_PRESET_LABEL_KEYS[h264Tuning.preset()]) }))
  }
  async function runH264Benchmark() {
    flashTuningMsg(t('preview.h264BenchmarkRunning'))
    const winner = await h264Tuning.runBenchmark()
    flashTuningMsg(winner !== null
      ? t('preview.h264BenchmarkResult', { preset: t(H264_PROFILE_KEYS[winner.id]) })
      : t('preview.h264BenchmarkUnavailable'))
  }
  createEffect(on(() => previewAdjust.gamma(), (gamma) => {
    flashGammaMsg(t('preview.gammaValue', { value: gamma.toFixed(2) }))
  }, { defer: true }))
  createEffect(on(() => previewAdjust.volume(), (volume) => {
    flashVolumeMsg(volume === 0
      ? t('preview.volumeMuted')
      : t('preview.volumeValue', { value: String(Math.round(volume * 100)) }))
  }, { defer: true }))
  // The filter's exponent follows the store: `out = in^(1/γ)` per channel.
  createEffect(() => {
    const exponent = String(gammaExponent(previewAdjust.gamma()))
    previewContainer()?.querySelectorAll('feFuncR, feFuncG, feFuncB').forEach((fn) => {
      fn.setAttribute('exponent', exponent)
    })
  })

  // Stage loss mid-hold while this component stays mounted (the persistent
  // next-shell host re-parents the player and an error retry hid the stage,
  // the camera went blocked-by-lock, or the host parked the preview in its
  // hidden holding pen on dismissal): the uplink must not outlive the stage
  // it started on. The persistent host keeps the button element alive
  // across re-parents — pointer capture already lands the release on it —
  // so this covers the states the element's own handlers cannot see, the
  // parked-in-holding one included: previewVisible stays true across that
  // re-parent, which is exactly why the interaction signal is separate.
  createEffect(() => {
    if (
      (!props.previewVisible() || blockedByLock() || props.interactionVisible?.() === false) &&
      talking()
    ) {
      void ptt.stop()
    }
  })

  // ── Snapshot share: Web Share with a File payload when the browser can,
  // otherwise the same programmatic download the Snap button does. ──
  const [sharingSnapshot, setSharingSnapshot] = createSignal(false)
  const [shareMsg, setShareMsg] = createSignal('')
  const flashShareMsg = flashLater(setShareMsg, 4000)

  async function handleShareSnapshot() {
    if (sharingSnapshot()) return
    setSharingSnapshot(true)
    try {
      const res = await fetch(snapshotUrl(false))
      if (!res.ok) throw new Error(`HTTP ${res.status}`)
      const blob = await res.blob()
      const fileName = snapshotFileName(new Date())
      const outcome = await shareSnapshotImage(blob, fileName, {
        shareFiles: canShareFiles(navigator)
          ? (data) => navigator.share(data as unknown as ShareData)
          : undefined,
        download: (b, name) => downloadBlob(b, name),
      })
      if (outcome === 'downloaded') flashShareMsg(t('preview.snapshotDownloaded'))
      else if (outcome === 'shared') flashShareMsg(t('preview.snapshotShared'))
    } catch {
      flashShareMsg(t('preview.snapshotFailed'))
    } finally {
      setSharingSnapshot(false)
    }
  }

  // The strip floats over live video only — never over the boot placeholder —
  // and the container class lifts the bottom-corner overlays (digital-zoom
  // pill, fullscreen hint) clear of it.
  const stripVisible = () => !!props.stripOverlay && props.previewVisible() && webActive() && !!st() && !blockedByLock()

  // The deck's Snap downloads, as the key's tooltip says. The device sends
  // the capture inline, so the link itself names the file — stamped like a
  // shared snapshot, at the moment the key is pressed — and a browser
  // honours `download` on a same-origin link. One that does not opens the
  // capture in a new tab, as the operator's key does.
  function nameSnap(e: MouseEvent & { currentTarget: HTMLAnchorElement }) {
    e.currentTarget.download = snapshotFileName(new Date())
  }

  return (
    <section class="preview-section" id="preview-section" classList={{ 'preview-section-monitor': monitor }}>
      <div
        class="preview-container zoomable-container"
        classList={{
          'preview-active': webActive() && props.previewVisible() && !blockedByLock(),
          'preview-container-fullscreen': fullscreen.cssOverlay(),
          'has-cam-strip': stripVisible(),
        }}
        ref={(el) => { zoom.containerRef(el); setPreviewContainer(el); buildGammaDefs(el) }}
      >
        {props.previewVisible() && webActive() && !blockedByLock() ? (
          <Show when={playerMode() !== 'mjpeg'} fallback={
          <img
            ref={setMjpegImg}
            class="preview-img zoomable-content"
            src={useMjpegFetch ? mjpegFrameUrl() : `/stream?t=${props.streamNonce()}`}
            alt={t('preview.liveAlt')}
            draggable={false}
            loading="eager"
            decoding={useMjpegFetch ? 'sync' : 'async'}
            onClick={monitor ? undefined : handleStreamClick}
            onLoad={() => {
              // A successful load clears the error budget; the count must
              // never accumulate across recovery windows.
              setPreviewErrorCount(0)
            }}
            onError={useMjpegFetch ? undefined : handleMjpegError}
            style={{
              transform: zoomTransform(),
              filter: gammaFilterCss(),
            }}
          />
          }>
          <Show when={playerMode() === 'whep'} fallback={
            <Show when={playerMode() === 'h264'} fallback={
              /* No native `controls` (issue #27): the zoom transform scales
                 and translates the element wholesale, so a native control bar
                 would magnify and drift with the picture — the one rung that
                 had it drops it, making all four transports the same bare
                 surface the wheel zooms. */
              <video
                ref={(el) => setHlsVideo(el)}
                class="preview-img zoomable-content"
                autoplay
                muted
                playsinline
                style={{
                  width: '100%',
                  'background-color': '#000',
                  transform: zoomTransform(),
                  filter: gammaFilterCss(),
                }}
              />
            }>
            <canvas
              ref={(el) => setH264Canvas(el)}
              class="preview-img zoomable-content"
              style={{
                width: '100%',
                'background-color': '#000',
                transform: zoomTransform(),
                filter: gammaFilterCss(),
              }}
            />
            </Show>
          }>
          <video
            ref={(el) => setWhepVideo(el)}
            class="preview-img zoomable-content"
            autoplay
            muted
            playsinline
            onError={() => {
              // Backstop for the player's own element-error watch (which
              // releases the session and reports the verdict): if this
              // fires, demote here too — idempotent with the player's
              // demotion, and it covers a player that somehow missed it.
              if (playerMode() === 'whep') {
                setPlayerMode(nextPlayerMode('whep', true, !h264Supported(), false, hlsSupported()))
              }
            }}
            style={{
              width: '100%',
              'background-color': '#000',
              transform: zoomTransform(),
              filter: gammaFilterCss(),
            }}
          />
          </Show>
          </Show>
        ) : (
          <div class="preview-placeholder">
            <div class="preview-placeholder-icon">
              <svg width="48" height="48" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1">
                <Show
                  when={blockedByLock()}
                  fallback={
                    <>
                      <path d="M23 19a2 2 0 0 1-2 2H3a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h4l2-3h6l2 3h4a2 2 0 0 1 2 2z" />
                      <circle cx="12" cy="13" r="4" />
                    </>
                  }
                >
                  {/* Locked padlock — the blocked-by-lock stage's glyph */}
                  <rect x="5" y="11" width="14" height="10" rx="2" />
                  <path d="M8 11V7a4 4 0 0 1 8 0v4" />
                </Show>
              </svg>
            </div>
            <span class="preview-placeholder-text">
              {blockedByLock()
                ? t('preview.blockedByLock')
                : webActive()
                  ? t('preview.connecting')
                  : rtspActive()
                    ? t('preview.rtspLive')
                    : isActive() ? t('preview.streamError') : t('preview.noStream')}
            </span>
            <span class="preview-placeholder-sub">
              {blockedByLock()
                ? t('preview.hint.blockedByLock')
                : monitor
                  ? t('viewer.streamOffHint')
                  : !webStreamingEnabled() && !rtspEnabled()
                    ? t('preview.hint.disabled')
                    : webStreamingEnabled() ? t('preview.hint.web') : t('preview.hint.webOff')}
            </span>
          </div>
        )}

        {/* Recording overlay */}
        <Show when={props.isRecording()}>
          <div class="recording-timer-overlay">
            <span class="recording-dot" />
            <span class="recording-time">{props.recordingTimer.formatElapsed()}</span>
          </div>
        </Show>

        {/* Live badge — hidden once telemetry is confirmed dead: a stale
            status snapshot would otherwise keep it lit while the device is
            unreachable (the App-level connection-lost banner explains why).
            Also hidden while blocked-by-lock: the stage below says the
            truth, the badge must not contradict it. */}
        <Show when={webActive() && props.previewVisible() && !props.connectionLost() && !blockedByLock()}>
          <div class="live-badge">
            <span class="live-badge-dot" />
            LIVE
          </div>
        </Show>

        {/* Stream-stats indicator — stacked below the LIVE badge when that
            badge occupies the same top-right corner. Mounted by the stats
            overlay toggle (auto/on/off, never by Adaptive Bitrate alone —
            issue #25); hidden, not unmounted, while the preview's lane has
            no data, so an open panel and its history survive a lane switch.
            The sparklines are attribute-sized SVGs — nothing measures layout
            — so `hidden` cannot strand them at zero width. */}
        <Show when={statsMounted()}>
          <div
            class="preview-stats"
            hidden={!statsVisible()}
            style={{
              position: 'absolute',
              top: webActive() && props.previewVisible() ? '46px' : '12px',
              right: '12px',
              'z-index': '13',
            }}
          >
            <ConnectionQualityIndicator status={() => st() ?? undefined} previewMode={playerMode} />
          </div>
        </Show>

        <Show when={focusIndicator().visible}>
          <div
            class="focus-indicator"
            style={{
              position: 'absolute',
              left: `${focusIndicator().x * 100}%`,
              top: `${focusIndicator().y * 100}%`,
              transform: 'translate(-50%, -50%)',
              width: '60px',
              height: '60px',
              border: '2px solid #4ade80',
              'border-radius': '4px',
              'z-index': '15',
              'pointer-events': 'none',
              animation: 'focusPulse 1.5s ease-out forwards',
            }}
          />
        </Show>

        {/* In-container exit — the action bar lives outside the container and
            is invisible in native fullscreen, so the exit affordance must ride
            inside it (top-left, clear of the LIVE badge's top-right corner). */}
        <Show when={fullscreen.active()}>
          <button
            type="button"
            class="preview-fullscreen-exit"
            onClick={fullscreen.exit}
            data-tooltip={tipAttr(t('preview.exitFullscreenTitle'))}
            data-tooltip-edge={tipAttr('below')}
            title={titleAttr(t('preview.exitFullscreenTitle'))}
            aria-label={t('preview.exitFullscreen')}
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <path d="M8 3v3a2 2 0 0 1-2 2H3" />
              <path d="M21 8h-3a2 2 0 0 1-2-2V3" />
              <path d="M3 16h3a2 2 0 0 1 2 2v3" />
              <path d="M16 21v-3a2 2 0 0 1 2-2h3" />
            </svg>
            <span>{t('preview.exitFullscreen')}</span>
          </button>
        </Show>

        {/* Degradation hint — in-container so it is visible in native
            fullscreen too (the action bar's message slots are not). */}
        <Show when={props.playerNotice?.() || fullscreenMsg()}>
          {(message) => <div class="preview-fullscreen-hint" role="status">{message()}</div>}
        </Show>

        {/* The adjustment answer (issue #45) — gamma bottom-left, volume
            bottom-right, the corners their swipes came from; each flashes
            briefly on a change made by key or swipe. */}
        <Show when={gammaMsg()}>
          <div class="preview-adjust-pill preview-adjust-gamma" role="status">{gammaMsg()}</div>
        </Show>
        <Show when={volumeMsg()}>
          <div class="preview-adjust-pill preview-adjust-volume" role="status">{volumeMsg()}</div>
        </Show>
        <Show when={tuningMsg()}>
          <div class="preview-adjust-pill preview-adjust-tuning" role="status">{tuningMsg()}</div>
        </Show>

        {/* The answer to a stream toggle made by key (issue #41) — inside the
            container for the same reason: in native full screen nothing
            outside it is visible, and that is where a keyboard is used. */}
        <StreamToggleNotice variant="overlay" hidden={!fullscreen.active()} />

        {/* Camera controls strip — the per-skin renderer (classic markup or
            the nx kit) arrives through the slot; the host owns only the
            geometry (container bottom edge, inside native fullscreen too) and
            stops clicks from reaching the tap-to-focus surface underneath. */}
        <Show when={stripVisible()}>
          <div class="cam-strip-host" onClick={(e) => e.stopPropagation()}>
            {props.stripOverlay?.()}
          </div>
        </Show>

        {/* Picture overlay — the slot's layer rides above the stats
            indicator, the strip and the focus ring, and below the fullscreen
            exit and hint, so those stay reachable while it is up. */}
        {props.pictureOverlay?.(activeMedia)}
      </div>

      {/* Action Bar */}
      <div
        class="preview-actions"
        classList={{
          'preview-actions-compact': isCompactActions(),
          'preview-actions-full': !!props.compactActions && !isCompactActions(),
          'preview-actions-monitor': monitor,
        }}
      >
        <div class="preview-actions-left">
          {/* The rung stands still while the picture's gestures are locked
              (the masking-zone editor maps zones onto the MJPEG frame, which
              the other rungs crop): the key that would cycle it is stopped
              upstream, and this button stands down. */}
          <button
            type="button"
            class="action-btn action-btn-ghost action-btn-icon"
            onClick={() => choosePlayerMode(cyclePlayerMode(playerMode()))}
            disabled={props.gesturesLocked?.() === true}
            data-tooltip={tipAttr(t('preview.playerTitle', { mode: playerMode().toUpperCase(), next: cyclePlayerMode(playerMode()).toUpperCase() }))}
            data-tooltip-edge={tipAttr('left')}
            aria-label={tipAttr(t('preview.playerTitle', { mode: playerMode().toUpperCase(), next: cyclePlayerMode(playerMode()).toUpperCase() }))}
            title={titleAttr(t('preview.playerTitle', { mode: playerMode().toUpperCase(), next: cyclePlayerMode(playerMode()).toUpperCase() }))}
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <rect x="2" y="3" width="20" height="14" rx="2" />
              <line x1="8" y1="21" x2="16" y2="21" />
              <line x1="12" y1="17" x2="12" y2="21" />
              <polygon points="10 7.5 15 10 10 12.5 10 7.5" fill="currentColor" stroke="none" />
            </svg>
            <span>{t('preview.playerLabel', { mode: playerMode().toUpperCase() })}</span>
          </button>
          {/* The H.264 tuning pair (issue #46) — only meaningful while the
              H.264 rung is on stage: the preset cycle (auto/low/balanced,
              remembered per browser) and the manual benchmark that measures
              this device on the live stream and keeps the winning profile
              as `auto`. The benchmark stands down while it runs; the store
              refuses preset changes mid-trial for the same reason. */}
          <Show when={playerMode() === 'h264'}>
            <button
              type="button"
              class="action-btn action-btn-ghost action-btn-icon"
              onClick={cycleH264Preset}
              disabled={h264Tuning.benchmarking()}
              data-tooltip={tipAttr(t('preview.h264Title', h264PresetLabel(h264Tuning.preset())))}
              data-tooltip-edge={tipAttr('left')}
              aria-label={tipAttr(t('preview.h264Title', h264PresetLabel(h264Tuning.preset())))}
              title={titleAttr(t('preview.h264Title', h264PresetLabel(h264Tuning.preset())))}
            >
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <line x1="21" y1="6" x2="11" y2="6" />
                <line x1="13" y1="12" x2="3" y2="12" />
                <line x1="21" y1="18" x2="9" y2="18" />
                <circle cx="8" cy="6" r="2" fill="currentColor" stroke="none" />
                <circle cx="16" cy="12" r="2" fill="currentColor" stroke="none" />
                <circle cx="6" cy="18" r="2" fill="currentColor" stroke="none" />
              </svg>
              <span>{t('preview.h264Label', h264PresetLabel(h264Tuning.preset()))}</span>
            </button>
            <button
              type="button"
              class="action-btn action-btn-ghost action-btn-icon"
              onClick={() => void runH264Benchmark()}
              disabled={h264Tuning.benchmarking()}
              data-tooltip={tipAttr(t('preview.h264BenchmarkTitle'))}
              data-tooltip-edge={tipAttr('left')}
              aria-label={tipAttr(t('preview.h264BenchmarkTitle'))}
              title={titleAttr(t('preview.h264BenchmarkTitle'))}
            >
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <line x1="9" y1="2" x2="15" y2="2" />
                <line x1="12" y1="2" x2="12" y2="6" />
                <circle cx="12" cy="13" r="7" />
                <polyline points="12 9.5 12 13 15 15" />
              </svg>
              <span>{h264Tuning.benchmarking() ? t('preview.h264BenchmarkRunning') : t('preview.h264Benchmark')}</span>
            </button>
          </Show>
          <button
            type="button"
            class="action-btn action-btn-ghost action-btn-icon"
            classList={{
              'action-btn-toggled': statsOverlay.mode() === 'on',
              'action-btn-muted': statsOverlay.mode() === 'off',
            }}
            onClick={() => statsOverlay.cycle()}
            data-tooltip={tipAttr(t('preview.statsTitle', statsLabel()))}
            data-tooltip-edge={tipAttr('left')}
            aria-label={tipAttr(t('preview.statsTitle', statsLabel()))}
            title={titleAttr(t('preview.statsTitle', statsLabel()))}
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <line x1="18" y1="20" x2="18" y2="10" />
              <line x1="12" y1="20" x2="12" y2="4" />
              <line x1="6" y1="20" x2="6" y2="14" />
            </svg>
            <span>{t('preview.statsLabel', { state: statsLabel().state })}</span>
          </button>
          {/* The motion overlay's switch: what the detector sees, drawn over
              the picture by whichever shell mounts this preview (both do —
              MotionOverlayPicture reads motionOverlayStore in the console and
              the classic dashboard alike). A motion-zone edit has the overlay
              on its own, so the switch stands down until the edit ends: a
              click that could change nothing is no click to offer. */}
          <Show when={!monitor}>
            <button
              type="button"
              class="action-btn action-btn-ghost action-btn-icon"
              classList={{ 'action-btn-cool': motionOverlayShown() }}
              onClick={() => setMotionOverlay(!motionOverlayRequested())}
              disabled={motionOverlayHeld()}
              aria-pressed={motionOverlayShown()}
              data-tooltip={tipAttr(motionTitle())}
              data-tooltip-edge={tipAttr('left')}
              aria-label={tipAttr(motionTitle())}
              title={titleAttr(motionTitle())}
            >
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <rect x="3" y="3" width="8" height="8" rx="1" />
                <rect x="13" y="3" width="8" height="8" rx="1" fill="currentColor" />
                <rect x="3" y="13" width="8" height="8" rx="1" />
                <rect x="13" y="13" width="8" height="8" rx="1" />
              </svg>
              <span>{motionLabel()}</span>
            </button>
          </Show>
          <button
            type="button"
            class="action-btn action-btn-ghost action-btn-icon"
            classList={{ 'action-btn-toggled': fullscreen.active() }}
            onClick={fullscreen.toggle}
            data-tooltip={tipAttr(t('preview.fullscreenTitle'))}
            aria-label={tipAttr(t('preview.fullscreenTitle'))}
            title={titleAttr(t('preview.fullscreenTitle'))}
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M8 3H5a2 2 0 0 0-2 2v3" />
              <path d="M21 8V5a2 2 0 0 0-2-2h-3" />
              <path d="M3 16v3a2 2 0 0 0 2 2h3" />
              <path d="M16 21h3a2 2 0 0 0 2-2v-3" />
            </svg>
            <span>{t('preview.fullscreen')}</span>
          </button>

          {/* The operator's keys — the shutter and the two stream lanes:
              writes a viewer session is refused, so the monitoring deck
              does not offer them. */}
          <Show when={!monitor}>
            <span class="preview-actions-divider" aria-hidden="true" />

            <button
              id="capture-btn"
              type="button"
              class="action-btn action-btn-primary"
              onClick={props.handleCapture}
              disabled={!isActive()}
              data-tooltip={tipAttr(t('preview.captureTitle'))}
              aria-label={tipAttr(t('preview.captureTitle'))}
              title={titleAttr(t('preview.captureTitle'))}
            >
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
                <circle cx="12" cy="12" r="10" />
                <circle cx="12" cy="12" r="4" />
              </svg>
              <span>{t('preview.capture')}</span>
            </button>

            <span class="preview-actions-divider" aria-hidden="true" />

            {webActive() ? (
              <button
                type="button"
                class="action-btn action-btn-warning"
                onClick={props.handleStopWebStream}
                disabled={props.streamActionLoading()}
                data-tooltip={tipAttr(t('preview.webStreamStopTitle'))}
                aria-label={tipAttr(t('preview.webStreamStopTitle'))}
                title={titleAttr(t('preview.webStreamStopTitle'))}
              >
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
                  <rect x="6" y="6" width="12" height="12" rx="2" />
                </svg>
                <span>{t('preview.stopWeb')}</span>
              </button>
            ) : (
              <button
                type="button"
                class="action-btn action-btn-success"
                onClick={props.handleStartWebStream}
                disabled={props.streamActionLoading() || !webStreamingEnabled()}
                data-tooltip={tipAttr(t('preview.webStreamStartTitle'))}
                aria-label={tipAttr(t('preview.webStreamStartTitle'))}
                title={titleAttr(t('preview.webStreamStartTitle'))}
              >
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
                  <polygon points="5 3 19 12 5 21 5 3" />
                </svg>
                <span>{t('preview.webStream')}</span>
              </button>
            )}

            {rtspActive() ? (
              <button
                type="button"
                class="action-btn action-btn-warning"
                onClick={props.handleStopRtspStream}
                disabled={props.streamActionLoading()}
                data-tooltip={tipAttr(t('preview.rtspStreamStopTitle'))}
                aria-label={tipAttr(t('preview.rtspStreamStopTitle'))}
                title={titleAttr(t('preview.rtspStreamStopTitle'))}
              >
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
                  <rect x="6" y="6" width="12" height="12" rx="2" />
                </svg>
                <span>{t('preview.stopRtsp')}</span>
              </button>
            ) : (
              <button
                type="button"
                class="action-btn action-btn-success"
                onClick={props.handleStartRtspStream}
                disabled={props.streamActionLoading() || !rtspEnabled()}
                data-tooltip={tipAttr(t('preview.rtspStreamStartTitle'))}
                aria-label={tipAttr(t('preview.rtspStreamStartTitle'))}
                title={titleAttr(t('preview.rtspStreamStartTitle'))}
              >
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
                  <polygon points="5 3 19 12 5 21 5 3" />
                </svg>
                <span>{t('preview.rtspStream')}</span>
              </button>
            )}

            <span class="preview-actions-divider" aria-hidden="true" />
          </Show>

          <a
            id="snapshot-btn"
            class="action-btn action-btn-ghost action-btn-icon"
            href={snapshotUrl(!monitor)}
            target="_blank"
            rel="noopener noreferrer"
            onClick={monitor ? nameSnap : undefined}
            data-tooltip={tipAttr(t('preview.snapTitle'))}
            aria-label={tipAttr(t('preview.snapTitle'))}
            title={titleAttr(t('preview.snapTitle'))}
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M21 15v4a2 2 0 01-2 2H5a2 2 0 01-2-2v-4" />
              <polyline points="7 10 12 15 17 10" />
              <line x1="12" y1="15" x2="12" y2="3" />
            </svg>
            <span>{t('preview.snap')}</span>
          </a>

          <button
            id="share-snapshot-btn"
            type="button"
            class="action-btn action-btn-ghost action-btn-icon"
            onClick={() => void handleShareSnapshot()}
            disabled={sharingSnapshot()}
            data-tooltip={tipAttr(t('preview.shareTitle'))}
            aria-label={tipAttr(t('preview.shareTitle'))}
            title={titleAttr(t('preview.shareTitle'))}
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <circle cx="18" cy="5" r="3" />
              <circle cx="6" cy="12" r="3" />
              <circle cx="18" cy="19" r="3" />
              <line x1="8.59" y1="13.51" x2="15.42" y2="17.49" />
              <line x1="15.41" y1="6.51" x2="8.59" y2="10.49" />
            </svg>
            <span>{sharingSnapshot() ? t('preview.sharing') : t('preview.share')}</span>
          </button>

          <button
            id="talk-btn"
            type="button"
            class="action-btn action-btn-ghost action-btn-icon"
            classList={{ 'action-btn-talking': talking() }}
            aria-pressed={talking()}
            onPointerDown={(e) => {
              // One hold at a time: a second finger on the button must not
              // overwrite the first hold's socket mid-setup (it would leak
              // that WebSocket and flash a spurious "link lost").
              if (talking()) return
              // Capture the pointer so a slight finger drift mid-hold can't
              // cancel the talk (release anywhere still fires pointerup).
              try { e.currentTarget.setPointerCapture(e.pointerId) } catch { }
              // start() presses the hold and flashes its own failure line;
              // the catch only logs and stops, as the button always did.
              ptt.start().catch((err) => {
                console.error('Talkback failed:', err)
                void ptt.stop()
              })
            }}
            onPointerUp={() => { void ptt.stop() }}
            onPointerCancel={() => { void ptt.stop() }}
            onKeyDown={(e) => {
              // Keyboard parity for the push-to-talk hold: Space or Enter
              // holds the talk open until the matching keyup, the same
              // press-and-hold contract the pointer path implements. The
              // auto-repeat keydowns must not re-trigger mid-hold.
              if (e.key !== ' ' && e.key !== 'Enter') return
              e.preventDefault()
              if (e.repeat || talking()) return
              ptt.start().catch((err) => {
                console.error('Talkback failed:', err)
                void ptt.stop()
              })
            }}
            onKeyUp={(e) => {
              if (e.key !== ' ' && e.key !== 'Enter') return
              e.preventDefault()
              void ptt.stop()
            }}
            onBlur={() => {
              // A keyboard hold whose focus was taken mid-hold (a click
              // elsewhere) never sees its keyup — the orphaned uplink would
              // hold the mic open until teardown.
              void ptt.stop()
            }}
            onContextMenu={(e) => e.preventDefault()}
            data-tooltip={tipAttr(t('preview.talkTitle'))}
            aria-label={tipAttr(t('preview.talkTitle'))}
            title={titleAttr(t('preview.talkTitle'))}
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M12 1a3 3 0 00-3 3v8a3 3 0 006 0V4a3 3 0 00-3-3z" />
              <path d="M19 10v2a7 7 0 01-14 0v-2" />
              <line x1="12" y1="19" x2="12" y2="23" />
              <line x1="8" y1="23" x2="16" y2="23" />
            </svg>
            <span>{talking() ? t('preview.talking') : t('preview.talk')}</span>
          </button>
        </div>

        <div class="preview-actions-right">
          <Show when={props.captureMsg()}>
            <span class="capture-msg">{props.captureMsg()}</span>
          </Show>
          <Show when={shareMsg()}>
            <span class="capture-msg">{shareMsg()}</span>
          </Show>
          <Show when={talkMsg()}>
            <span class="capture-msg">{talkMsg()}</span>
          </Show>
          <Show when={!!props.compactActions && !monitor}>
            <span class="preview-actions-divider" aria-hidden="true" />
            <button
              type="button"
              class="action-btn action-btn-ghost action-btn-icon preview-actions-toggle"
              classList={{ 'action-btn-toggled': !isCompactActions() }}
              aria-pressed={!isCompactActions()}
              onClick={() => actionsMode.toggle()}
              data-tooltip={isCompactActions() ? t('preview.actions.showLabels') : t('preview.actions.compactButtons')}
              data-tooltip-edge={tipAttr('right')}
              aria-label={isCompactActions() ? t('preview.actions.showLabels') : t('preview.actions.compactButtons')}
            >
              <Show
                when={isCompactActions()}
                fallback={
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                    <rect x="4" y="4" width="6" height="6" rx="1.5" />
                    <rect x="14" y="4" width="6" height="6" rx="1.5" />
                    <rect x="4" y="14" width="6" height="6" rx="1.5" />
                    <rect x="14" y="14" width="6" height="6" rx="1.5" />
                  </svg>
                }
              >
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                  <rect x="3" y="5" width="18" height="14" rx="3" />
                  <circle cx="8" cy="12" r="1.5" fill="currentColor" stroke="none" />
                  <line x1="12" y1="12" x2="17" y2="12" />
                </svg>
              </Show>
            </button>
          </Show>
        </div>
      </div>

      <div class="preview-output">
        {/* Audio status */}
        <Show when={webActive() && st()?.streaming?.audioEnabled}>
          <div class="audio-status-bar">
            <div class="audio-status-indicator" classList={{
              'audio-live': props.liveAudioStatus() === 'live',
              'audio-connecting': props.liveAudioStatus() === 'connecting',
              'audio-blocked': props.liveAudioStatus() === 'blocked',
              'audio-error': props.liveAudioStatus() === 'error',
            }}>
              <svg class="audio-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <path d="M12 1a3 3 0 00-3 3v8a3 3 0 006 0V4a3 3 0 00-3-3z" />
                <path d="M19 10v2a7 7 0 01-14 0v-2" />
                <line x1="12" y1="19" x2="12" y2="23" />
                <line x1="8" y1="23" x2="16" y2="23" />
              </svg>
              <span>
                {props.liveAudioStatus() === 'live' ? t('preview.audioLive') :
                  props.liveAudioStatus() === 'blocked' ? t('preview.audioBlocked') :
                    props.liveAudioStatus() === 'connecting' ? t('preview.audioConnecting') :
                      props.liveAudioStatus() === 'error' ? t('preview.audioError') :
                        t('preview.audioIdle')}
              </span>
            </div>
          </div>
        </Show>

        {/* Stream URL — the operator's hand-off to another player; the monitoring
            deck is the viewer's player already, so its bars are not rendered. */}
        <Show when={!monitor && webActive() && st()?.streaming?.url}>
          <div class="stream-url-bar">
            <code>{st()!.streaming.url}</code>
            <UrlCopyButton
              copied={() => copiedUrl() === 'web'}
              onCopy={() => void copyUrl('web', st()!.streaming.url!)}
              tipAttr={tipAttr}
              titleAttr={titleAttr}
            />
          </div>
        </Show>
      </div>

      {/* RTSP URL */}
      <Show when={!monitor && rtspActive() && st()?.streaming?.rtspUrl}>
        <div class="stream-url-bar">
          <code>{st()!.streaming.rtspUrl}</code>
          <UrlCopyButton
            copied={() => copiedUrl() === 'rtsp'}
            onCopy={() => void copyUrl('rtsp', st()!.streaming.rtspUrl!)}
            tipAttr={tipAttr}
            titleAttr={titleAttr}
          />
        </div>
      </Show>
    </section>
  )
}
