import { createSignal, onCleanup } from 'solid-js'

/**
 * H.264-over-WebSocket decoder for the dashboard (WebCodecs `VideoDecoder`),
 * the low-latency replacement for the MJPEG `<img>`: sub-second glass-to-glass
 * at a fraction of MJPEG's bandwidth. Server protocol (see WsVideoProtocol.kt):
 *   'LCCF' + avcC bytes  → decoder configuration
 *   'LCV1' (delta) or 'LCK1' (key) + AVCC AU     → one decodable access unit
 * WebCodecs is not secure-context-gated, so it works on the plain-HTTP LAN
 * origin; browsers without support fall back to MJPEG (caller decides).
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

// Allow short bursts (~0.5 s at 30 fps). decodeQueueSize alone misses
// chunks already accepted by the codec but still waiting for output.
const MAX_IN_FLIGHT = 16
const MAX_PAINT_WAIT_MS = 80

export function createH264Player(options: { onStatus?: (s: 'idle' | 'playing' | 'error') => void } = {}) {
  const [status, setStatus] = createSignal<'idle' | 'playing' | 'error'>('idle')
  let socket: WebSocket | null = null
  let decoder: VideoDecoder | null = null
  let description: ArrayBuffer | null = null
  let inFlight = 0
  let pending: VideoFrame | null = null
  let paint: number | null = null
  let paintDeadline = 0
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
    if (old && old.state !== 'closed') old.close()
    inFlight = 0
    if (paint !== null) cancelAnimationFrame(paint)
    paint = null
    pending?.close()
    pending = null
  }

  function drawLatest() {
    // Expensive canvas draws can starve the decoder's output callbacks.
    // Give a burst time to drain, but keep painting on a slow decoder.
    if (inFlight >= 3 && performance.now() < paintDeadline) {
      paint = requestAnimationFrame(drawLatest)
      return
    }
    paint = null
    const frame = pending
    pending = null
    if (!frame) return
    try {
      renderFrame(frame)
    } finally {
      frame.close()
    }
  }

  function configureDecoder(config: ArrayBuffer) {
    const current: VideoDecoder = new VideoDecoder({
      output(frame) {
        if (decoder !== current) {
          frame.close()
          return
        }
        inFlight--
        pending?.close()
        pending = frame
        if (paint === null) {
          paintDeadline = performance.now() + MAX_PAINT_WAIT_MS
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
    if (inFlight >= MAX_IN_FLIGHT) releaseDecoder()
    if (!decoder && !isKey) return
    try {
      const current = decoder ?? configureDecoder(description)
      current.decode(new EncodedVideoChunk({
        type: isKey ? 'key' : 'delta',
        timestamp: performance.now() * 1000,
        data: avcc,
      }))
      inFlight++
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
  }

  function stop() {
    clearConfigTimer()
    if (socket) {
      socket.onmessage = socket.onopen = socket.onerror = socket.onclose = null
      socket.close()
      socket = null
    }
    releaseDecoder()
    description = null
    setStatus('idle')
    options.onStatus?.('idle')
  }

  onCleanup(stop)

  return { status, start, stop }
}
