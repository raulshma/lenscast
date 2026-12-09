import { Show, createSignal, createMemo, createEffect, onCleanup } from 'solid-js'
import type { JSX } from 'solid-js'
import type { DeviceStatus } from '../types'
import type { LiveAudioStatus } from '../audio/LiveAudioPlayer'
import { MAX_PREVIEW_ERRORS, NO_HLS_RETRY_MS, previewRetryDelayMs, shouldDemoteToHls } from '../hooks/previewRetryPolicy'
import { useZoomable } from '../hooks/useZoomable'
import { useFullscreen } from '../hooks/useFullscreen'
import { pttBusy, pttTransition, type PttPhase } from '../lib/pttPhase'
import { flashLater } from '../lib/flashLater'
import ConnectionQualityIndicator from './ConnectionQualityIndicator'
import { pickPreviewLane } from '../lib/streamStats'
import {
  nextStreamStatsOverlayMode,
  streamStatsOverlayMounted,
  streamStatsOverlayStore,
  streamStatsOverlayVisible,
  type StreamStatsGate,
  type StreamStatsOverlayMode,
} from '../lib/streamStatsOverlay'
import { tapToFocus as apiTapToFocus, pushTalkback } from '../api/client'
import { API_DEFAULTS } from '../api/defaults'
import { createH264Player, h264Supported, wsUrl } from '../video/h264Player'
import { cyclePlayerMode, hlsPlaybackKind, hlsSupported, nextPlayerMode, type PlayerMode } from '../video/playerLadder'
import { createWhepPlayer } from '../lib/whepClient'
import { mjpegFetchSupported, streamMjpegFrames } from '../lib/mjpegReader'
import { canShareFiles, shareSnapshotImage, snapshotFileName } from '../lib/share'
import { PttFallbackUplink, floatChunkToPcm16 } from '../lib/pttFallback'
import { previewActionsModeStore } from '../lib/previewActionsMode'
import { motionOverlayHeld, motionOverlayRequested, motionOverlayShown, setMotionOverlay } from '../lib/motionOverlayStore'
import { t } from '../lib/i18n'
import type Hls from 'hls.js'

/** A rung's own media element — the box a picture overlay maps onto. */
export type PreviewMedia = HTMLImageElement | HTMLVideoElement | HTMLCanvasElement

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
  playerMode: () => PlayerMode
  setPlayerMode: (mode: PlayerMode) => void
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
   * A layer over the picture, as a slot (the masking-zone editor): it
   * receives the accessor for the mounted media element of the rung on
   * stage — the box zones are mapped onto — and renders as the container's
   * last child, above its overlays. Absent: nothing is rendered.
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
}

// The talkback mic tap. AudioWorklet (the modern replacement for the
// deprecated ScriptProcessorNode) is served from a blob so the dashboard
// needs no extra asset; browsers without worklet support take the legacy
// processor. Either way the graph dead-ends in a zero-gain node — the mic
// must never be monitored out loud.
const PCM_TAP_WORKLET = `
class PcmTap extends AudioWorkletProcessor {
  process(inputs) {
    const input = inputs[0]
    if (input && input[0]) this.port.postMessage(input[0].slice(0))
    return true
  }
}
registerProcessor('pcm-tap', PcmTap)
`

async function tapPcm16(
  ctx: AudioContext,
  source: MediaStreamAudioSourceNode,
  onChunk: (chunk: Float32Array) => void,
): Promise<void> {
  const sink = ctx.createGain()
  sink.gain.value = 0
  sink.connect(ctx.destination)
  if (ctx.audioWorklet) {
    const blobUrl = URL.createObjectURL(new Blob([PCM_TAP_WORKLET], { type: 'application/javascript' }))
    try {
      await ctx.audioWorklet.addModule(blobUrl)
    } finally {
      URL.revokeObjectURL(blobUrl)
    }
    const node = new AudioWorkletNode(ctx, 'pcm-tap')
    node.port.onmessage = (ev) => onChunk(ev.data as Float32Array)
    source.connect(node)
    node.connect(sink)
    return
  }
  const proc = ctx.createScriptProcessor(2048, 1, 1)
  proc.onaudioprocess = (ev) => onChunk(ev.inputBuffer.getChannelData(0))
  source.connect(proc)
  proc.connect(sink)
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
 * Why a talk hold cannot start: the browser context is insecure (no mic API)
 * or the mic permission was denied. The button handler turns it into the
 * visible status line instead of the old silent no-op.
 */
class TalkUnavailableError extends Error {
  constructor(public readonly reason: 'insecure' | 'mic') { super(reason) }
}

const STATS_STATE_KEYS: Record<StreamStatsOverlayMode, string> = {
  auto: 'stats.state.auto',
  on: 'stats.state.on',
  off: 'stats.state.off',
}

/** The Stats button's label parts: the current and the next cycle state. */
function statsStateLabel(mode: StreamStatsOverlayMode): { state: string; next: string } {
  const next = nextStreamStatsOverlayMode(mode)
  return { state: t(STATS_STATE_KEYS[mode]).toUpperCase(), next: t(STATS_STATE_KEYS[next]).toUpperCase() }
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
  const isCompactActions = () => !!props.compactActions && actionsMode.mode() === 'compact'
  const tipAttr = (text: string) => (props.compactActions ? text : undefined)
  const titleAttr = (text: string) => (props.compactActions ? undefined : text)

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

  const [previewErrorCount, setPreviewErrorCount] = createSignal(0)
  // The MJPEG retry ladder owns exactly one pending auto-retry timer: a
  // newer error supersedes an older wait (clear-then-arm in onError), and
  // unmount cancels it — stale timers must not fire setPreviewVisible after
  // the component is gone, and the no-HLS branch must not stack one
  // NO_HLS_RETRY_MS timer per error. The budget, the backoff, and the
  // demotion verdict live in hooks/previewRetryPolicy.
  let previewRetryTimer: ReturnType<typeof setTimeout> | null = null
  onCleanup(() => { if (previewRetryTimer) clearTimeout(previewRetryTimer) })
  // The player rung is owned by useAppState (so the P shortcut and this
  // component's ladder fall-down drive the same signal); these two one-line
  // adapters keep the whole ladder logic below untouched.
  const playerMode = () => props.playerMode()
  const setPlayerMode = (mode: PlayerMode) => props.setPlayerMode(mode)
  const [h264Canvas, setH264Canvas] = createSignal<HTMLCanvasElement | null>(null)

  // ── WHEP rung: WebRTC over the same-origin POST /whep, top of the ladder. ──
  // One <video> element fed by the negotiated track; a fatal error (refused
  // offer, dead ICE) demotes to the h264 rung exactly like the h264 rung's
  // own demotion below. stop() fires on rung change and on dispose, DELETEing
  // the device-side session resource.
  const [whepVideo, setWhepVideo] = createSignal<HTMLVideoElement | null>(null)
  const whep = createWhepPlayer({
    onStatus: (s) => {
      if (s === 'error' && playerMode() === 'whep') {
        setPlayerMode(nextPlayerMode('whep', true, !h264Supported(), false, hlsSupported()))
      }
    },
  })
  // The rung verdict must be a memo, not an inline read: webActive() tracks
  // the whole status signal, which the SSE push replaces every second — an
  // ungated effect would re-run start() on each tick, and start()'s
  // leading stop() would tear down the handshake before it can ever play.
  // The memo absorbs the per-tick re-evaluation and only propagates flips.
  // blockedByLock gates too: a camera denied under lock produces no frames,
  // so the WHEP/H264 transports must not negotiate (and churn reconnects)
  // behind the padlock placeholder.
  const modeWanted = (mode: PlayerMode) =>
    createMemo(() => playerMode() === mode && props.previewVisible() && webActive() && !blockedByLock())
  const whepWanted = modeWanted('whep')
  createEffect(() => {
    const el = whepVideo()
    if (whepWanted() && el) {
      void whep.start(el)
    } else {
      whep.stop()
    }
  })
  onCleanup(() => whep.stop())

  const h264 = createH264Player({
    onStatus: (s) => {
      // Fall down the ladder when the WebSocket or decoder gives up:
      // MJPEG next, HLS beyond it if MJPEG is also out of play.
      if (s === 'error' && playerMode() === 'h264') {
        setPlayerMode(nextPlayerMode('h264', true, true, false, hlsSupported()))
      }
    },
  })
  // The same memo gate: an ungated effect opened a fresh WebSocket per
  // status tick (the old one kept feeding the canvas, so it only leaked
  // sockets instead of killing the rung — still wrong).
  const h264Wanted = modeWanted('h264')
  createEffect(() => {
    const target = h264Canvas()
    if (h264Wanted() && target) {
      h264.start(target)
    } else {
      h264.stop()
    }
  })
  onCleanup(() => h264.stop())

  // ── HLS rung: native `<video>` on Safari/iOS, hls.js everywhere else. ──
  const [hlsVideo, setHlsVideo] = createSignal<HTMLVideoElement | null>(null)
  let hlsPlayer: Hls | null = null
  function teardownHls() {
    if (hlsPlayer) {
      hlsPlayer.destroy()
      hlsPlayer = null
    }
  }
  // The same memo gate as the WHEP/H264 rungs above: an inline read of
  // blockedByLock() tracks the whole status signal the SSE push replaces
  // every second, so the ungated effect re-ran per tick — each pass rode
  // the import to a fresh Hls instance that orphaned the one before it.
  // blockedByLock in the gate (not just the render): a lock-blocked camera
  // has no frames for HLS to pull, so the rung tears down with the rest.
  const hlsWanted = modeWanted('hls')
  createEffect(() => {
    const el = hlsVideo()
    if (!hlsWanted() || !el) {
      teardownHls()
      // Native-HLS teardown must also drop the source: a detached <video>
      // keeps polling its playlist in Chromium (the MJPEG zombie class,
      // issue #38) — clearing src is what aborts the load.
      const stale = el ?? hlsVideo()
      if (stale?.getAttribute('src')) {
        stale.removeAttribute('src')
        stale.load()
      }
      return
    }
    // Chromium answers canPlayType() with "maybe" but cannot demux MPEG-TS,
    // so native-first strands the preview at 0:00. hls.js wins whenever MSE
    // exists; native only for MSE-less Safari/iOS where it actually decodes.
    const kind = hlsPlaybackKind(
      'MediaSource' in window,
      !!el.canPlayType('application/vnd.apple.mpegurl'),
    )
    if (kind === 'native') {
      el.src = '/hls/playlist.m3u8'
      void el.play().catch(() => { })
      return
    }
    if (kind === 'none') return
    void import('hls.js').then(({ default: Hls }) => {
      // The import raced the gate: re-check before starting transport — the
      // lock can flip while the module was in flight.
      if (hlsVideo() !== el || !hlsWanted()) return
      // A second import resolving over a live player must not orphan the
      // first Hls instance: destroy before the replacement takes the field.
      teardownHls()
      hlsPlayer = new Hls({
        lowLatencyMode: true,
        enableWorker: true,
        backBufferLength: 10,
        // The server playlist is a 5x2s sliding window (~10s behind live,
        // no LL-HLS parts): join 2 segments from the live edge and cap
        // forward buffering instead of piling up the full window.
        liveSyncDurationCount: 2,
        maxBufferLength: 6,
      })
      hlsPlayer.on(Hls.Events.ERROR, (_event, data) => {
        if (!data.fatal) return
        teardownHls()
        // Fatal: destroy and wrap to the top of the ladder (h264), which
        // may well have recovered since it was skipped.
        if (playerMode() === 'hls') setPlayerMode(cyclePlayerMode('hls'))
      })
      hlsPlayer.attachMedia(el)
      hlsPlayer.loadSource('/hls/playlist.m3u8')
    })
  })
  onCleanup(() => teardownHls())

  // ── The element on stage ──────────────────────────────────────────
  // The MJPEG rung's <img> is the fourth media element; its ref exists for
  // the memo below, the same way the other three rungs' refs exist for
  // their players.
  //
  // Transport (issue #38): where fetch streaming exists, the rung reads the
  // multipart body itself (lib/mjpegReader) and feeds the <img> per-frame
  // object URLs — the body ending is then an event the error ladder below
  // retries on, which a plain <img> never surfaces (Chromium fires no
  // error on stream termination, clean or abrupt). The <img>'s own error
  // event is ignored in this mode: swapping its src between frame URLs
  // fires one per superseded load, and the reader is the health signal.
  // The legacy direct-src
  // <img> remains the fallback for engines without fetch streams, with the
  // src-clear teardown that aborts its load (removing the element alone
  // does not — verified against the device).
  const useMjpegFetch = mjpegFetchSupported()
  const [mjpegImg, setMjpegImg] = createSignal<HTMLImageElement | null>(null)
  const MJPEG_PLACEHOLDER = 'data:image/gif;base64,R0lGODlhAQABAAAAACw='
  const [mjpegFrameUrl, setMjpegFrameUrl] = createSignal(MJPEG_PLACEHOLDER)
  let mjpegAbort: AbortController | null = null
  let mjpegFetchNonce = -1
  let mjpegRun = 0

  // The MJPEG error ladder, shared by the <img> error event (legacy path)
  // and the fetch reader's termination event: hide the stage, back off,
  // remount — and after the budget, demote down the ladder to HLS.
  const handleMjpegError = () => {
    // A stale img's error must not hide the stage another rung now owns
    // (stopMjpeg clearing src on rung switch can surface one).
    if (playerMode() !== 'mjpeg') return
    // A newer error supersedes an older wait: at most one retry
    // timer may be pending, so the previous one dies here.
    if (previewRetryTimer) clearTimeout(previewRetryTimer)
    const count = previewErrorCount() + 1
    setPreviewErrorCount(count)
    if (count >= MAX_PREVIEW_ERRORS) {
      // MJPEG used up its retries: drop down the ladder to HLS
      // (muxed A/V). With no HLS rung available, keep the slow
      // MJPEG auto-retry so the stream isn't permanently stuck.
      setPreviewErrorCount(0)
      if (shouldDemoteToHls(count, hlsSupported())) {
        if (playerMode() === 'mjpeg') {
          setPlayerMode('hls')
          if (isActive()) {
            props.setPreviewVisible(true)
          }
        }
      } else {
        previewRetryTimer = setTimeout(() => {
          if (isActive()) {
            props.setPreviewVisible(true)
          }
        }, NO_HLS_RETRY_MS)
      }
      return
    }
    props.setPreviewVisible(false)
    previewRetryTimer = setTimeout(() => {
      if (isActive()) {
        props.setPreviewVisible(true)
      }
    }, previewRetryDelayMs(count))
  }

  const stopMjpeg = () => {
    mjpegRun++
    mjpegAbort?.abort()
    mjpegAbort = null
    mjpegFetchNonce = -1
    const url = mjpegFrameUrl()
    if (url.startsWith('blob:')) URL.revokeObjectURL(url)
    if (url !== MJPEG_PLACEHOLDER) setMjpegFrameUrl(MJPEG_PLACEHOLDER)
    if (!useMjpegFetch) {
      // The ref signal keeps the last element after unmount, so this runs
      // against the detached node whenever the rung leaves the stage.
      const img = mjpegImg()
      if (img?.getAttribute('src')) img.removeAttribute('src')
    }
  }

  const startMjpegFetch = (nonce: number) => {
    if (!useMjpegFetch) return
    if (mjpegAbort && !mjpegAbort.signal.aborted && mjpegFetchNonce === nonce) return
    mjpegAbort?.abort()
    const abort = new AbortController()
    mjpegAbort = abort
    mjpegFetchNonce = nonce
    const run = ++mjpegRun
    void (async () => {
      let terminated = false
      try {
        await streamMjpegFrames(`/stream?t=${nonce}`, abort.signal, (frame) => {
          if (run !== mjpegRun || abort.signal.aborted) return
          const url = URL.createObjectURL(frame)
          const prev = mjpegFrameUrl()
          if (prev.startsWith('blob:')) URL.revokeObjectURL(prev)
          setMjpegFrameUrl(url)
        })
        terminated = true
      } catch {
        terminated = !abort.signal.aborted
      }
      if (run !== mjpegRun) return
      // This run is over either way (ended, failed, or superseded-and-
      // guarded above): clear the handle so the retry's wanted-flip can
      // start a fresh reader instead of seeing a stale live one.
      if (mjpegAbort === abort) {
        mjpegAbort = null
        mjpegFetchNonce = -1
      }
      // A body that ends or fails while wanted is a server termination
      // (kick, stale reap, restart) — the event the retry ladder eats.
      // An abort we issued ourselves (rung switch, stage hide) is not.
      if (terminated && !abort.signal.aborted) handleMjpegError()
    })()
  }

  const mjpegWanted = modeWanted('mjpeg')
  createEffect(() => {
    const nonce = props.streamNonce()
    if (mjpegWanted()) startMjpegFetch(nonce)
    else stopMjpeg()
  })
  onCleanup(stopMjpeg)
  // The mounted media element of the rung on stage — what a picture overlay
  // maps its zones onto. undefined while the stage shows the boot
  // placeholder. The refs are plain setters that Solid does not clear on
  // unmount, so the stage's own verdict — the condition the elements are
  // rendered under — decides, never the ref alone. One limit: a rung that
  // re-mounts reports its previous element for the instant before the new
  // one's ref lands; that element has no box, and the overlay treats a
  // boxless element as no picture.
  const activeMedia = createMemo<PreviewMedia | undefined>(() => {
    if (!stageLive()) return undefined
    switch (playerMode()) {
      case 'whep': return whepVideo() ?? undefined
      case 'h264': return h264Canvas() ?? undefined
      case 'mjpeg': return mjpegImg() ?? undefined
      case 'hls': return hlsVideo() ?? undefined
    }
  })

  // The push-to-talk hold lifecycle (lib/pttPhase: idle → arming → holding
  // → draining; pttHold below stays the async-liveness guard for in-flight
  // continuations — the phase is the UI/latch verdict). The derived memo
  // keeps every reader site untouched: busy = {arming, holding, draining},
  // exactly the old boolean latch's true-set. Known wart, deliberately
  // kept: the phantom "Talking…" label while the mic-permission dialog is
  // up (Arming is busy) — the label doubles as press feedback, and the
  // honest fix is a third locale key across the i18n files, deferred to a
  // UX wave.
  const [pttPhase, setPttPhase] = createSignal<PttPhase>('idle')
  const talking = createMemo(() => pttBusy(pttPhase()))

  // Transient talkback status line — every silent failure mode this feature
  // used to have (no mic API, denied permission, dead WS link) surfaces here.
  const [talkMsg, setTalkMsg] = createSignal('')
  const flashTalkMsg = flashLater(setTalkMsg, 4000)

  // ── URL copy: the bars exist to hand the stream link to another device,
  // so a one-tap clipboard affordance with a brief "copied" state. ──
  const [copiedUrl, setCopiedUrl] = createSignal('')
  const flashCopied = flashLater(setCopiedUrl, 2000)

  async function copyUrl(which: 'web' | 'rtsp', url: string) {
    try {
      await navigator.clipboard.writeText(url)
    } catch {
      // Clipboard API needs a secure context; fall back to the hidden-input
      // execCommand path so plain-HTTP LAN users still get one-tap copy.
      const scratch = document.createElement('textarea')
      scratch.value = url
      scratch.style.position = 'fixed'
      scratch.style.opacity = '0'
      document.body.appendChild(scratch)
      scratch.select()
      try { document.execCommand('copy') } catch { }
      document.body.removeChild(scratch)
    }
    flashCopied(which)
  }

  const handleStreamClick = async (e: MouseEvent) => {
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

  const zoom = useZoomable({
    minScale: 1,
    maxScale: 10,
    wheelZoomFactor: 0.15,
    enabled: () => !props.gesturesLocked?.() && stageLive(),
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
  // HLS and WebCodecs elements alike) — one spelling of "how the stage is
  // magnified" instead of four, so a future transform change cannot leave a
  // player behind.
  const zoomTransform = () =>
    `scale(${zoom.scale()}) translate(${zoom.translateX()}px, ${zoom.translateY()}px)`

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
    onActiveChange: (active) => props.onFullscreenChange?.(active),
    onHint: (key) => flashFullscreenMsg(t(key)),
  })

  // ── Continuous push-to-talk: mic → PCM16 chunks → WS /ws/talkback. ──
  // getUserMedia is secure-context-only, so on a plain-HTTP LAN origin the
  // mic API does not exist at all — that failure (and mic-permission denial)
  // throws a typed error the button handler turns into a visible status line
  // instead of the old silent no-op. With the mic up but the WebSocket
  // unreachable, chunks detour to the HTTP one-shot uplink in serialized
  // ~600 ms batches (see lib/pttFallback), so talkback keeps working through
  // a dead socket.
  let pttCtx: AudioContext | null = null
  let pttSocket: WebSocket | null = null
  let pttStream: MediaStream | null = null
  // Chunks captured while the WS handshake is still in flight (the socket
  // is created before getUserMedia, so a slow WS answer races the
  // first audio): held for the WS, flushed in order on open, spilled to
  // the fallback when the link dies instead.
  let pttPending: ArrayBuffer[] = []
  const pttFallback = new PttFallbackUplink((batch) => pushTalkback(batch))
  // Hold generation: released mid-prompt (permission dialogs can outlive the
  // hold), a stale startPtt must not resurrect the graph or touch the next
  // hold's state — it bails at every await boundary.
  let pttHold = 0

  async function startPtt() {
    const hold = ++pttHold
    if (!window.isSecureContext || !navigator.mediaDevices?.getUserMedia) {
      throw new TalkUnavailableError('insecure')
    }
    pttSocket = new WebSocket(wsUrl('talkback'))
    pttSocket.binaryType = 'arraybuffer'
    pttSocket.onopen = () => {
      // The handshake landed after audio started: the CONNECTING-window
      // chunks go out on the WS they were held for, before any live chunk.
      for (const bytes of pttPending.splice(0)) {
        try {
          pttSocket?.send(bytes)
        } catch {
          pttFallback.send(bytes)
        }
      }
    }
    pttSocket.onclose = () => {
      // Sidecar refused or dropped the link mid-hold: chunks now detour to
      // the HTTP uplink via sendPcm's readyState check — say so once.
      for (const bytes of pttPending.splice(0)) pttFallback.send(bytes)
      if (talking()) flashTalkMsg(t('preview.talkWsLost'))
    }
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ audio: { sampleRate: 16000, channelCount: 1 } })
      if (hold !== pttHold) {
        stream.getTracks().forEach((t) => t.stop())
        return
      }
      pttStream = stream
    } catch (err) {
      if (hold !== pttHold) return
      throw new TalkUnavailableError('mic')
    }
    if (hold !== pttHold) return
    pttCtx = new AudioContext({ sampleRate: 16000 })
    const source = pttCtx.createMediaStreamSource(pttStream)
    try {
      await tapPcm16(pttCtx, source, sendPcm)
    } catch (err) {
      if (hold !== pttHold) return
      throw err
    }
    // Audio graph is up: arming → holding. The hold guard is mandatory — a
    // hold bumped during the awaits reaches here too, and an unguarded
    // write would stomp a newer hold's (or a drain's) phase.
    if (hold === pttHold) setPttPhase(pttTransition(pttPhase(), 'audioUp'))
  }

  function sendPcm(chunk: Float32Array) {
    const bytes = floatChunkToPcm16(chunk)
    if (pttSocket?.readyState === WebSocket.OPEN) {
      pttSocket.send(bytes)
      return
    }
    if (pttSocket?.readyState === WebSocket.CONNECTING) {
      // Handshake still in flight: the fallback is for a socket that's
      // down, not one that's still answering — hold the chunk for the WS.
      pttPending.push(bytes)
      return
    }
    // WS dead (socket down, handshake refused): batch onto the one-shot
    // HTTP uplink — POSTs serialize inside the uplink.
    pttFallback.send(bytes)
  }

  async function stopPtt() {
    pttHold++
    try {
      pttSocket?.send('stop')
    } catch { }
    setPttPhase(pttTransition(pttPhase(), 'release'))
    await stopPttCleanup()
    // The idle write stays AFTER the drain, same statement position as the
    // old latch-clear: the busy phase must hold through the whole cleanup
    // so a second press cannot re-enter mid-drain (the drain serialization
    // in stopPttCleanup is load-bearing).
    setPttPhase(pttTransition(pttPhase(), 'drained'))
  }

  async function stopPttCleanup() {
    pttStream?.getTracks().forEach((t) => t.stop())
    pttStream = null
    if (pttCtx && pttCtx.state !== 'closed') await pttCtx.close().catch(() => {})
    pttCtx = null
    if (pttSocket) {
      pttSocket.onclose = null
      try { pttSocket.close() } catch { }
    }
    pttSocket = null
    // A hold released mid-handshake strands its CONNECTING-window chunks in
    // the pending buffer (onclose is gone) — spill them so they drain with
    // the rest, then let the last POST land before the next hold reuses
    // the uplink.
    for (const bytes of pttPending.splice(0)) pttFallback.send(bytes)
    await pttFallback.drain()
  }

  // Unmount mid-hold (session demoted or logged out while the button is
  // held): the audio graph must not outlive the UI — bump the hold
  // generation so a stale startPtt bails at its next await, tear the
  // graph down, and land the phase on idle (teardown reaches it from
  // anywhere; the button is going away with us).
  onCleanup(() => {
    pttHold++
    setPttPhase('idle')
    void stopPttCleanup()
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
      void stopPtt()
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
      const res = await fetch('/snapshot?highres=1')
      if (!res.ok) throw new Error(`HTTP ${res.status}`)
      const blob = await res.blob()
      const fileName = snapshotFileName(new Date())
      const outcome = await shareSnapshotImage(blob, fileName, {
        shareFiles: canShareFiles(navigator)
          ? (data) => navigator.share(data as unknown as ShareData)
          : undefined,
        download: (b, name) => {
          const objectUrl = URL.createObjectURL(b)
          const a = document.createElement('a')
          a.href = objectUrl
          a.download = name
          document.body.appendChild(a)
          a.click()
          document.body.removeChild(a)
          setTimeout(() => URL.revokeObjectURL(objectUrl), 10_000)
        },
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

  return (
    <section class="preview-section" id="preview-section">
      <div
        class="preview-container zoomable-container"
        classList={{
          'preview-active': webActive() && props.previewVisible() && !blockedByLock(),
          'preview-container-fullscreen': fullscreen.cssOverlay(),
          'has-cam-strip': stripVisible(),
        }}
        ref={(el) => { zoom.containerRef(el); setPreviewContainer(el) }}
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
            decoding="async"
            onClick={handleStreamClick}
            onLoad={() => {
              // A successful load clears the error budget; the count must
              // never accumulate across recovery windows.
              setPreviewErrorCount(0)
            }}
            onError={useMjpegFetch ? undefined : handleMjpegError}
            style={{
              transform: zoomTransform(),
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
                : webActive() ? t('preview.connecting') : isActive() ? t('preview.streamError') : t('preview.noStream')}
            </span>
            <span class="preview-placeholder-sub">
              {blockedByLock()
                ? t('preview.hint.blockedByLock')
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
            hidden={!statsVisible()}
            style={{
              position: 'absolute',
              top: webActive() && props.previewVisible() ? '46px' : '12px',
              right: '12px',
              'z-index': '10',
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
        <Show when={fullscreenMsg()}>
          <div class="preview-fullscreen-hint" role="status">{fullscreenMsg()}</div>
        </Show>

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
            onClick={() => setPlayerMode(cyclePlayerMode(playerMode()))}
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
              the picture (motionOverlayStore — the stream host owns the
              picture and reads it there). A motion-zone edit has the overlay
              on its own, so the switch stands down until the edit ends: a
              click that could change nothing is no click to offer. */}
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

          <a
            id="snapshot-btn"
            class="action-btn action-btn-ghost action-btn-icon"
            href="/snapshot?highres=1&save=1"
            target="_blank"
            rel="noopener noreferrer"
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
              setPttPhase(pttTransition(pttPhase(), 'press'))
              startPtt().catch((err) => {
                console.error('Talkback failed:', err)
                void stopPtt()
                flashTalkMsg(
                  err instanceof TalkUnavailableError
                    ? err.reason === 'insecure' ? t('preview.talkNeedsHttps') : t('preview.talkMicDenied')
                    : t('preview.talkFailed'),
                )
              })
            }}
            onPointerUp={() => { void stopPtt() }}
            onPointerCancel={() => { void stopPtt() }}
            onKeyDown={(e) => {
              // Keyboard parity for the push-to-talk hold: Space or Enter
              // holds the talk open until the matching keyup, the same
              // press-and-hold contract the pointer path implements. The
              // auto-repeat keydowns must not re-trigger mid-hold.
              if (e.key !== ' ' && e.key !== 'Enter') return
              e.preventDefault()
              if (e.repeat || talking()) return
              setPttPhase(pttTransition(pttPhase(), 'press'))
              startPtt().catch((err) => {
                console.error('Talkback failed:', err)
                void stopPtt()
                flashTalkMsg(
                  err instanceof TalkUnavailableError
                    ? err.reason === 'insecure' ? t('preview.talkNeedsHttps') : t('preview.talkMicDenied')
                    : t('preview.talkFailed'),
                )
              })
            }}
            onKeyUp={(e) => {
              if (e.key !== ' ' && e.key !== 'Enter') return
              e.preventDefault()
              void stopPtt()
            }}
            onBlur={() => {
              // A keyboard hold whose focus was taken mid-hold (a click
              // elsewhere) never sees its keyup — the orphaned uplink would
              // hold the mic open until teardown.
              void stopPtt()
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
          <Show when={props.compactActions}>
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

      {/* Stream URL */}
      <Show when={webActive() && st()?.streaming?.url}>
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

      {/* RTSP URL */}
      <Show when={rtspActive() && st()?.streaming?.rtspUrl}>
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
