import { createSignal, onCleanup } from 'solid-js'
import {
  BALANCED_H264_PROFILE,
  clampH264TuningProfile,
  type H264BenchmarkHandle,
  type H264PlayerStats,
  type H264TuningProfile,
} from './h264Tuning'

/**
 * H.264-over-WebSocket decoder for the dashboard (WebCodecs `VideoDecoder`),
 * the low-latency replacement for the MJPEG `<img>`: sub-second glass-to-glass
 * at a fraction of MJPEG's bandwidth. Server protocol (see WsVideoProtocol.kt):
 *   'LCCF' + avcC bytes  → decoder configuration
 *   'LCV1' (delta) or 'LCK1' (key) + AVCC AU     → one decodable access unit
 * WebCodecs requires a secure context. Probe the decoder itself so trusted
 * loopback origins work too, and let the caller skip unsupported browsers.
 */

export function h264Supported(): boolean {
  return typeof window !== 'undefined' &&
    'VideoDecoder' in window &&
    typeof (window as any).VideoDecoder === 'function'
}

// WebSockets ride the main HTTP server as same-origin paths (`/ws/video`,
// `/ws/talkback`) — the dashboard and its sockets share one port, so a
// reverse proxy needs a single forwarded hop and the URL is always the page
// origin: no port math to get wrong behind a proxy on a non-default port.
export function wsUrl(path: string, loc: Location = window.location): string {
  const scheme = loc.protocol === 'https:' ? 'wss:' : 'ws:'
  return `${scheme}//${loc.host}/ws/${path}`
}

interface FrameEnvelope {
  magic: string
  payload: ArrayBuffer
}

function parseEnvelope(buffer: ArrayBuffer): FrameEnvelope | null {
  if (buffer.byteLength < 8) return null
  const view = new DataView(buffer)
  const bytes = new Uint8Array(buffer, 0, 4)
  const magic = String.fromCharCode(bytes[0], bytes[1], bytes[2], bytes[3])
  const length = view.getUint32(4)
  if (buffer.byteLength < 8 + length) return null
  return { magic, payload: buffer.slice(8, 8 + length) }
}

/** The server answers an open socket with the cached avcC config at once;
 *  silence past this window means the H.264 path is not producing (e.g. the
 *  RTSP output is off) — reported as an error so the caller can fall back. */
const CONFIG_TIMEOUT_MS = 5_000

// The backlog bound's knobs — the in-flight cap (short bursts only:
// decodeQueueSize alone misses chunks already accepted by the codec but
// still waiting for output), the paint-deferral threshold, and its wait —
// come from the resolved tuning profile (lib/h264TuningStore over
// video/h264Tuning), read per frame so preset cycles and benchmark trials
// apply live with no restart. Without an accessor the player runs the
// balanced preset: exactly the fixed Phase 3 constants.
export function createH264Player(options: {
  onStatus?: (s: 'idle' | 'playing' | 'error') => void
  tuning?: () => H264TuningProfile
  onHandle?: (handle: H264BenchmarkHandle | null) => void
} = {}) {
  function profile(): H264TuningProfile {
    return clampH264TuningProfile(options.tuning?.() ?? BALANCED_H264_PROFILE)
  }
  const [status, setStatus] = createSignal<'idle' | 'playing' | 'error'>('idle')
  let socket: WebSocket | null = null
  let decoder: VideoDecoder | null = null
  let description: ArrayBuffer | null = null
  let inFlight = 0
  let pending: VideoFrame | null = null
  let paint: number | null = null
  let paintDeadline = 0
  // The benchmark's counters (video/h264Tuning): plain numbers, updated in
  // the submit/output/paint paths the player already walks. Latency is
  // submit→output per chunk FIFO, and the submit-times queue is
  // trial-scoped: resetStats drops pre-boundary samples so a trial never
  // scores latency measured under the previous candidate.
  function emptyCounters() {
    return {
      submits: 0,
      outputs: 0,
      draws: 0,
      coalesced: 0,
      resyncs: 0,
      maxInFlight: 0,
      latencySumMs: 0,
      latencyCount: 0,
      latencyMaxMs: 0,
      drawSumMs: 0,
      drawMaxMs: 0,
      maxPaintGapMs: 0,
    }
  }
  const counters = emptyCounters()
  const submitTimes: number[] = []
  let lastDrawAt: number | null = null
  const benchmarkHandle: H264BenchmarkHandle = {
    snapshotStats: () => snapshotStats(),
    resetStats: () => resetStats(),
  }
  let canvas: HTMLCanvasElement | null = null
  let renderCtx: CanvasRenderingContext2D | null = null
  let configTimer: ReturnType<typeof setTimeout> | null = null

  function clearConfigTimer() {
    if (configTimer !== null) {
      clearTimeout(configTimer)
      configTimer = null
    }
  }

  function handle(buffer: ArrayBuffer) {
    const envelope = parseEnvelope(buffer)
    if (!envelope) return
    if (envelope.magic === 'LCCF') {
      clearConfigTimer()
      releaseDecoder()
      description = envelope.payload
    } else if (envelope.magic === 'LCV1' || envelope.magic === 'LCK1') {
      decodeFrame(envelope.payload, envelope.magic === 'LCK1')
    }
  }

  function releaseDecoder() {
    const old = decoder
    decoder = null
    // Every teardown step after the close must run even if the browser
    // refuses it (a close racing its own error callback): the guards keep
    // the specified throw out, and the catches keep any other from
    // stranding inFlight, a scheduled paint, or the pending frame.
    try {
      if (old && old.state !== 'closed') old.close()
    } catch { }
    inFlight = 0
    submitTimes.length = 0
    if (paint !== null) cancelAnimationFrame(paint)
    paint = null
    const stale = pending
    pending = null
    try {
      stale?.close()
    } catch { }
  }

  function drawLatest() {
    // Expensive canvas draws can starve the decoder's output callbacks.
    // Give a burst time to drain, but keep painting on a slow decoder:
    // the deferral threshold and its deadline are the tuning profile's.
    const tuning = profile()
    if (tuning.deferThreshold > 0 && inFlight >= tuning.deferThreshold && performance.now() < paintDeadline) {
      paint = requestAnimationFrame(drawLatest)
      return
    }
    paint = null
    const frame = pending
    pending = null
    if (!frame) return
    const drawStart = performance.now()
    if (lastDrawAt !== null) {
      counters.maxPaintGapMs = Math.max(counters.maxPaintGapMs, drawStart - lastDrawAt)
    }
    lastDrawAt = drawStart
    counters.draws++
    try {
      renderFrame(frame)
    } finally {
      const drawMs = performance.now() - drawStart
      counters.drawSumMs += drawMs
      counters.drawMaxMs = Math.max(counters.drawMaxMs, drawMs)
      frame.close()
    }
  }

  function configureDecoder(config: ArrayBuffer) {
    const current: VideoDecoder = new VideoDecoder({
      output(frame) {
        if (decoder !== current) {
          try { frame.close() } catch { }
          return
        }
        inFlight--
        counters.outputs++
        const submittedAt = submitTimes.shift()
        if (submittedAt !== undefined) {
          const latencyMs = performance.now() - submittedAt
          counters.latencySumMs += latencyMs
          counters.latencyCount++
          counters.latencyMaxMs = Math.max(counters.latencyMaxMs, latencyMs)
        }
        if (pending !== null) counters.coalesced++
        const replaced = pending
        pending = frame
        try {
          replaced?.close()
        } catch { }
        if (paint === null) {
          paintDeadline = performance.now() + profile().maxPaintWaitMs
          paint = requestAnimationFrame(drawLatest)
        }
      },
      error(e) {
        if (decoder !== current) return
        releaseDecoder()
        console.error('H264 decoder error:', e)
        setStatus('error')
        options.onStatus?.('error')
      },
    })
    decoder = current
    current.configure({
      codec: 'avc1.640028',
      description: config,
      optimizeForLatency: true,
    })
    return current
  }

  function decodeFrame(avcc: ArrayBuffer, isKey: boolean) {
    if (!description) return
    // Dropping individual deltas breaks reference chains. On overload,
    // discard the entire backlog and restart at the next independent frame.
    if (inFlight >= profile().maxInFlight) {
      counters.resyncs++
      releaseDecoder()
    }
    if (!decoder && !isKey) return
    try {
      const current = decoder ?? configureDecoder(description)
      const submittedAt = performance.now()
      current.decode(new EncodedVideoChunk({
        type: isKey ? 'key' : 'delta',
        timestamp: submittedAt * 1000,
        data: avcc,
      }))
      inFlight++
      counters.submits++
      counters.maxInFlight = Math.max(counters.maxInFlight, inFlight)
      submitTimes.push(submittedAt)
    } catch (e) {
      releaseDecoder()
      console.error('H264 decoder setup or decode failed:', e)
      setStatus('error')
      options.onStatus?.('error')
    }
  }

  function renderFrame(frame: VideoFrame) {
    if (!canvas) return
    const width = frame.displayWidth || frame.codedWidth
    const height = frame.displayHeight || frame.codedHeight
    if (canvas.width !== width || canvas.height !== height) {
      canvas.width = width
      canvas.height = height
    }
    renderCtx?.drawImage(frame, 0, 0, width, height)
  }

  function start(targetCanvas: HTMLCanvasElement) {
    // Same use-time guard at the rung's entry: without WebCodecs this rung
    // can never play, so report the error immediately (caller demotes to
    // MJPEG) instead of opening a socket that only delivers a black canvas.
    if (!h264Supported()) {
      setStatus('error')
      options.onStatus?.('error')
      return
    }
    canvas = targetCanvas
    renderCtx = canvas.getContext('2d')
    const url = wsUrl('video')
    try {
      socket = new WebSocket(url)
    } catch (e) {
      setStatus('error')
      options.onStatus?.('error')
      return
    }
    socket.binaryType = 'arraybuffer'
    socket.onopen = () => {
      setStatus('playing')
      options.onStatus?.('playing')
      // Open ≠ media: arm the config watchdog so a connected-but-silent
      // stream surfaces as an error (caller falls back to MJPEG) instead of
      // an endlessly black canvas.
      clearConfigTimer()
      configTimer = setTimeout(() => {
        if (!description) {
          setStatus('error')
          options.onStatus?.('error')
          try { socket?.close() } catch { }
        }
      }, CONFIG_TIMEOUT_MS)
    }
    socket.onmessage = (event) => {
      if (event.data instanceof ArrayBuffer) handle(event.data)
    }
    socket.onerror = () => {
      clearConfigTimer()
      setStatus('error')
      options.onStatus?.('error')
    }
    socket.onclose = () => {
      clearConfigTimer()
      // A close while playing is never ours (stop() flips to idle first):
      // the server dropped the socket, and the canvas would keep the last
      // frame forever. Report it as an error so the caller's ladder
      // demotes/retries instead of freezing on a stale image
      // (issue #23: the server's 5s idle timeout closed the WS mid-play).
      if (status() === 'playing') {
        setStatus('error')
        options.onStatus?.('error')
      }
    }
    // The benchmark drives this player's counters while the rung is up;
    // stop() unregisters before anything else can snapshot a dead player.
    options.onHandle?.(benchmarkHandle)
  }

  function stop() {
    options.onHandle?.(null)
    clearConfigTimer()
    if (socket) {
      const closing = socket
      socket = null
      closing.onmessage = closing.onopen = closing.onerror = closing.onclose = null
      try {
        closing.close()
      } catch { }
    }
    releaseDecoder()
    description = null
    setStatus('idle')
    options.onStatus?.('idle')
  }

  function snapshotStats(): H264PlayerStats {
    return {
      submits: counters.submits,
      outputs: counters.outputs,
      draws: counters.draws,
      coalesced: counters.coalesced,
      resyncs: counters.resyncs,
      maxInFlight: counters.maxInFlight,
      decodeLatencyAvgMs: counters.latencyCount > 0 ? counters.latencySumMs / counters.latencyCount : 0,
      decodeLatencyMaxMs: counters.latencyMaxMs,
      drawAvgMs: counters.draws > 0 ? counters.drawSumMs / counters.draws : 0,
      drawMaxMs: counters.drawMaxMs,
      maxPaintGapMs: counters.maxPaintGapMs,
    }
  }

  function resetStats() {
    Object.assign(counters, emptyCounters())
    submitTimes.length = 0
    lastDrawAt = null
  }

  onCleanup(stop)

  return { status, start, stop, snapshotStats, resetStats }
}
