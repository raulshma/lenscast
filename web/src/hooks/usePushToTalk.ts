import { createSignal, getOwner, onCleanup } from 'solid-js'
import { pushTalkback } from '../api/client'
import { floatChunkToPcm16, PttFallbackUplink } from '../lib/pttFallback'
import { pttBusy, pttTransition, type PttPhase } from '../lib/pttPhase'
import { t } from '../lib/i18n'
import { wsUrl } from '../video/h264Player'

/**
 * The push-to-talk engine: mic → PCM16 chunks → WS /ws/talkback, with the
 * HTTP one-shot uplink as the detour when the socket is down (see
 * lib/pttFallback). Extracted from StreamPreview (the LiveAudioPlayer
 * precedent: browser primitives injectable, the hold lifecycle unit-tested
 * against fakes) — the component keeps only the button and the stage-loss
 * effect that calls stop().
 *
 * Lifecycle (lib/pttPhase): press → arming (socket created, getUserMedia
 * awaited) → holding (audio graph up) → draining (released, cleanup
 * awaited) → idle; dispose() lands idle from anywhere. The hold generation
 * stays the async-liveness guard for in-flight continuations — a hold
 * released mid-prompt must not resurrect the graph or touch the next hold.
 * The WS-vs-fallback transport is deliberately NOT a phase: sendPcm
 * re-decides it per chunk from the socket's readyState, and onclose flips
 * it mid-hold.
 */

/**
 * Why a talk hold cannot start: the browser context is insecure (no mic API)
 * or the mic permission was denied. start() flashes the matching status
 * line (see below) and still throws, so the button handler can log + stop.
 */
export class TalkUnavailableError extends Error {
  constructor(public readonly reason: 'insecure' | 'mic') { super(reason) }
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

/** Structural subset of AudioContext the tap touches (real AudioContext satisfies it). */
export interface PushToTalkAudioContextLike {
  state: string
  destination: unknown
  audioWorklet?: { addModule(url: string): Promise<void> } | null
  createGain(): { gain: { value: number }; connect(destination: unknown): void }
  createMediaStreamSource(stream: MediaStream): { connect(destination: unknown): void }
  createScriptProcessor(bufferSize: number, inputChannels: number, outputChannels: number): {
    connect(destination: unknown): void
    onaudioprocess: ((event: { inputBuffer: { getChannelData(channel: number): Float32Array } }) => void) | null
  }
  close(): Promise<void>
}

/** Structural subset of WebSocket the hold touches (the real WebSocket satisfies it). */
export interface PushToTalkSocketLike {
  binaryType: string
  readyState: number
  onopen: (() => void) | null
  onclose: (() => void) | null
  send(data: ArrayBuffer | string): void
  close(): void
  /** The spec readyState constants, when the socket publishes them (real sockets and fakes do). */
  OPEN?: number
  CONNECTING?: number
}

/** The HTTP fallback's surface: queue one chunk, flush + wait out the chain. */
export interface PushToTalkUplinkLike {
  send(chunk: ArrayBuffer): void
  drain(): Promise<void>
}

export interface PushToTalkDeps {
  /** Secure-context verdict, or a probe read at press time. Defaults to window.isSecureContext. */
  secureContext?: boolean | (() => boolean)
  /**
   * Mic acquisition. Null = no mic API (the insecure verdict); undefined =
   * resolve navigator.mediaDevices.getUserMedia at press time.
   */
  getUserMedia?: ((constraints: MediaStreamConstraints) => Promise<MediaStream>) | null
  /** Constructs a fresh AudioContext; defaults to the global constructor at press time. */
  createAudioContext?: (sampleRate: number) => PushToTalkAudioContextLike
  /** Constructs the talkback socket for a URL; defaults to the global WebSocket at press time. */
  createSocket?: (url: string) => PushToTalkSocketLike
  /**
   * Where chunks detour when the socket is down: a ready uplink, or the
   * raw one-shot POST the engine wraps in the batching/serializing
   * PttFallbackUplink. Defaults to pushTalkback behind that uplink.
   */
  uplink?: PushToTalkUplinkLike | ((batch: ArrayBuffer) => Promise<unknown>)
  /** Receives every phase change (the signal already moved when it fires). */
  onPhase?: (phase: PttPhase) => void
}

export interface PushToTalk {
  phase: () => PttPhase
  /** The press latch: true exactly on {arming, holding, draining}. */
  talking: () => boolean
  /** The transient status line (every silent failure mode surfaces here); self-clears after 4 s. */
  message: () => string
  /**
   * Press-and-hold start. A busy hold ignores a second press. Rejects with
   * TalkUnavailableError ('insecure' | 'mic') when the hold cannot start —
   * or with the raw tap failure — after flashing the matching line; the
   * caller logs and calls stop(), exactly as the button always did.
   */
  start: () => Promise<void>
  /** Release: 'stop' on the socket, drain the uplink, land idle only after the drain. */
  stop: () => Promise<void>
  /** Unmount teardown: bump the hold, land idle, tear the graph down without awaiting. */
  dispose: () => void
}

async function tapPcm16(
  ctx: PushToTalkAudioContextLike,
  source: { connect(destination: unknown): void },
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
    const node = new AudioWorkletNode(ctx as unknown as BaseAudioContext, 'pcm-tap')
    node.port.onmessage = (ev) => onChunk(ev.data as Float32Array)
    source.connect(node)
    node.connect(sink as unknown as AudioNode)
    return
  }
  const proc = ctx.createScriptProcessor(2048, 1, 1)
  proc.onaudioprocess = (ev) => onChunk(ev.inputBuffer.getChannelData(0))
  source.connect(proc)
  proc.connect(sink)
}

function defaultCreateSocket(url: string): PushToTalkSocketLike {
  return new WebSocket(url) as unknown as PushToTalkSocketLike
}

function defaultCreateAudioContext(sampleRate: number): PushToTalkAudioContextLike {
  return new AudioContext({ sampleRate }) as unknown as PushToTalkAudioContextLike
}

function talkbackUrl(): string {
  return typeof window !== 'undefined' ? wsUrl('talkback') : 'ws://localhost/ws/talkback'
}

export function createPushToTalk(deps: PushToTalkDeps = {}): PushToTalk {
  const [phaseSignal, setPhaseSignal] = createSignal<PttPhase>('idle')
  // Transient talkback status line — every silent failure mode this feature
  // used to have (no mic API, denied permission, dead WS link) surfaces here.
  const [message, setMessage] = createSignal('')
  let messageTimer: ReturnType<typeof setTimeout> | null = null
  function flashMessage(msg: string) {
    setMessage(msg)
    if (messageTimer) clearTimeout(messageTimer)
    messageTimer = setTimeout(() => setMessage((current) => (current === msg ? '' : current)), 4000)
  }
  if (getOwner()) {
    onCleanup(() => { if (messageTimer) clearTimeout(messageTimer) })
  }

  function setPhase(next: PttPhase) {
    if (phaseSignal() === next) return
    setPhaseSignal(next)
    deps.onPhase?.(next)
  }
  const phase = () => phaseSignal()
  const talking = () => pttBusy(phaseSignal())

  function resolveSecureContext(): boolean {
    const secureContext = deps.secureContext
    if (typeof secureContext === 'function') return secureContext()
    if (typeof secureContext === 'boolean') return secureContext
    return typeof window !== 'undefined' && !!window.isSecureContext
  }

  function resolveGetUserMedia(): ((constraints: MediaStreamConstraints) => Promise<MediaStream>) | null {
    if (deps.getUserMedia !== undefined) return deps.getUserMedia
    if (typeof navigator === 'undefined') return null
    const mediaDevices = navigator.mediaDevices
    return mediaDevices?.getUserMedia ? mediaDevices.getUserMedia.bind(mediaDevices) : null
  }

  // ── Continuous push-to-talk: mic → PCM16 chunks → WS /ws/talkback. ──
  // getUserMedia is secure-context-only, so on a plain-HTTP LAN origin the
  // mic API does not exist at all — that failure (and mic-permission denial)
  // throws TalkUnavailableError, which start() turns into a visible status
  // line instead of the old silent no-op. With the mic up but the WebSocket
  // unreachable, chunks detour to the HTTP one-shot uplink in serialized
  // ~600 ms batches (see lib/pttFallback), so talkback keeps working through
  // a dead socket.
  let pttCtx: PushToTalkAudioContextLike | null = null
  let pttSocket: PushToTalkSocketLike | null = null
  let pttStream: MediaStream | null = null
  // Chunks captured while the WS handshake is still in flight (the socket
  // is created before getUserMedia, so a slow WS answer races the
  // first audio): held for the WS, flushed in order on open, spilled to
  // the fallback when the link dies instead.
  let pttPending: ArrayBuffer[] = []
  const pttFallback: PushToTalkUplinkLike = typeof deps.uplink === 'function'
    ? new PttFallbackUplink(deps.uplink)
    : deps.uplink ?? new PttFallbackUplink((batch) => pushTalkback(batch))
  // Hold generation: released mid-prompt (permission dialogs can outlive the
  // hold), a stale start must not resurrect the graph or touch the next
  // hold's state — it bails at every await boundary.
  let pttHold = 0

  async function startHold() {
    const hold = ++pttHold
    const getUserMedia = resolveGetUserMedia()
    if (!resolveSecureContext() || !getUserMedia) {
      throw new TalkUnavailableError('insecure')
    }
    pttSocket = (deps.createSocket ?? defaultCreateSocket)(talkbackUrl())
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
      if (talking()) flashMessage(t('preview.talkWsLost'))
    }
    try {
      const stream = await getUserMedia({ audio: { sampleRate: 16000, channelCount: 1 } })
      if (hold !== pttHold) {
        stream.getTracks().forEach((track) => track.stop())
        return
      }
      pttStream = stream
    } catch {
      if (hold !== pttHold) return
      throw new TalkUnavailableError('mic')
    }
    if (hold !== pttHold) return
    pttCtx = (deps.createAudioContext ?? defaultCreateAudioContext)(16000)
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
    if (hold === pttHold) setPhase(pttTransition(phaseSignal(), 'audioUp'))
  }

  function sendPcm(chunk: Float32Array) {
    const bytes = floatChunkToPcm16(chunk)
    // The readyState constants are spec-fixed (OPEN=1, CONNECTING=0); read
    // them off the socket when it publishes them, so an injected socket
    // needs no WebSocket global to be judged.
    if (pttSocket && pttSocket.readyState === (pttSocket.OPEN ?? 1)) {
      pttSocket.send(bytes)
      return
    }
    if (pttSocket && pttSocket.readyState === (pttSocket.CONNECTING ?? 0)) {
      // Handshake still in flight: the fallback is for a socket that's
      // down, not one that's still answering — hold the chunk for the WS.
      pttPending.push(bytes)
      return
    }
    // WS dead (socket down, handshake refused): batch onto the one-shot
    // HTTP uplink — POSTs serialize inside the uplink.
    pttFallback.send(bytes)
  }

  async function stop() {
    pttHold++
    try {
      pttSocket?.send('stop')
    } catch { }
    setPhase(pttTransition(phaseSignal(), 'release'))
    await stopCleanup()
    // The idle write stays AFTER the drain, same statement position as the
    // old latch-clear: the busy phase must hold through the whole cleanup
    // so a second press cannot re-enter mid-drain (the drain serialization
    // in stopCleanup is load-bearing).
    setPhase(pttTransition(phaseSignal(), 'drained'))
  }

  async function stopCleanup() {
    pttStream?.getTracks().forEach((track) => track.stop())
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

  async function start() {
    // One hold at a time: a second finger on the button must not overwrite
    // the first hold's socket mid-setup (it would leak that WebSocket and
    // flash a spurious "link lost").
    if (talking()) return
    setPhase(pttTransition(phaseSignal(), 'press'))
    try {
      await startHold()
    } catch (err) {
      flashMessage(
        err instanceof TalkUnavailableError
          ? err.reason === 'insecure' ? t('preview.talkNeedsHttps') : t('preview.talkMicDenied')
          : t('preview.talkFailed'),
      )
      throw err
    }
  }

  function dispose() {
    // Unmount mid-hold (session demoted or logged out while the button is
    // held): the audio graph must not outlive the UI — bump the hold
    // generation so a stale start bails at its next await, tear the
    // graph down, and land the phase on idle (teardown reaches it from
    // anywhere; the button is going away with us).
    pttHold++
    setPhase(pttTransition(phaseSignal(), 'teardown'))
    void stopCleanup()
  }

  return { phase, talking, message, start, stop, dispose }
}
