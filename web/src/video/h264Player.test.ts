// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createRoot } from 'solid-js'
import { createH264Player, h264Supported, wsUrl } from './h264Player'
import type { H264TuningProfile } from './h264Tuning'

// The h264 rung's use-time WebCodecs guards: jsdom has no VideoDecoder, so
// this is also the exact environment of a browser where WebCodecs is absent
// — the rung must report an error (the caller demotes to MJPEG) instead of
// opening a socket and throwing `VideoDecoder is not a constructor` inside
// the WS onmessage handler (the black-canvas wedge).

describe('h264Player without WebCodecs support', () => {
  it('h264Supported is false', () => {
    expect(h264Supported()).toBe(false)
  })

  it('start() reports an error and never opens a WebSocket', () => {
    createRoot((dispose) => {
      const statuses: string[] = []
      const opened: string[] = []
      const RealWebSocket = globalThis.WebSocket
      class RecordingWebSocket {
        constructor(url: string) { opened.push(url) }
      }
      ;(globalThis as any).WebSocket = RecordingWebSocket
      try {
        const player = createH264Player({ onStatus: (s) => statuses.push(s) })
        const canvas = document.createElement('canvas')
        player.start(canvas)
        expect(statuses).toEqual(['error'])
        expect(opened).toEqual([])
        player.stop()
      } finally {
        ;(globalThis as any).WebSocket = RealWebSocket
        dispose()
      }
    })
  })
})

// The socket lifecycle: a server-initiated close while playing must surface
// as an error (the caller demotes or retries). Reporting 'idle' left the
// canvas on its last frame forever — the frozen H.264 preview of issue #23.
// stop() flips to idle first, so a deliberate teardown still never errors.
describe('h264Player socket lifecycle', () => {
  it('an unexpected close while playing reports an error', () => {
    createRoot((dispose) => {
      const statuses: string[] = []
      const RealWebSocket = globalThis.WebSocket
      const RealDecoder = (globalThis as any).VideoDecoder
      let socket: any = null
      class FakeWebSocket {
        onopen: (() => void) | null = null
        onclose: (() => void) | null = null
        onerror: (() => void) | null = null
        onmessage: ((event: any) => void) | null = null
        binaryType = ''
        constructor(public url: string) { socket = this }
        close() { }
      }
      class FakeDecoder {
        state = 'configured'
        constructor(_init: any) { }
        configure(_config: any) { }
        decode(_chunk: any) { }
        close() { }
      }
      ;(globalThis as any).WebSocket = FakeWebSocket
      ;(globalThis as any).VideoDecoder = FakeDecoder
      try {
        const player = createH264Player({ onStatus: (s) => statuses.push(s) })
        player.start(document.createElement('canvas'))
        socket.onopen?.()
        expect(player.status()).toBe('playing')
        socket.onclose?.()
        expect(statuses).toEqual(['playing', 'error'])
        expect(player.status()).toBe('error')
        player.stop()
      } finally {
        ;(globalThis as any).WebSocket = RealWebSocket
        if (RealDecoder === undefined) delete (globalThis as any).VideoDecoder
        else (globalThis as any).VideoDecoder = RealDecoder
        dispose()
      }
    })
  })
})

// Same-origin WS URLs: the socket rides the page's own origin (host + port
// included) under /ws/, so a reverse proxy on any port forwards one hop and
// an https page upgrades the scheme to wss. The location is injectable —
// jsdom's origin is fixed per file.

describe('wsUrl same-origin construction', () => {
  const loc = (protocol: string, host: string): Location =>
    ({ protocol, host }) as unknown as Location

  it('plain LAN http with explicit port', () => {
    expect(wsUrl('video', loc('http:', '192.168.1.23:8080'))).toBe('ws://192.168.1.23:8080/ws/video')
  })

  it('https on the default port (empty location.port) — the reverse-proxy case', () => {
    expect(wsUrl('video', loc('https:', 'example.org'))).toBe('wss://example.org/ws/video')
  })

  it('https on a non-default port keeps the port and upgrades the scheme', () => {
    expect(wsUrl('video', loc('https:', 'example.org:8443'))).toBe('wss://example.org:8443/ws/video')
  })

  it('talkback path rides the same construction', () => {
    expect(wsUrl('talkback', loc('http:', '192.168.1.23:8080'))).toBe('ws://192.168.1.23:8080/ws/talkback')
  })
})

describe('live H.264 backlog', () => {
  afterEach(() => vi.unstubAllGlobals())

  function setup(tuningProfile?: H264TuningProfile) {
    let socket!: WebSocket
    vi.stubGlobal('WebSocket', class {
      constructor() { socket = this as unknown as WebSocket }
      close() {}
    })
    const drawImage = vi.fn()
    const canvas = document.createElement('canvas')
    canvas.getContext = vi.fn(() => ({ drawImage })) as unknown as HTMLCanvasElement['getContext']
    const paint = vi.fn<(callback: FrameRequestCallback) => number>(() => 42)
    const cancel = vi.fn()
    vi.stubGlobal('requestAnimationFrame', paint)
    vi.stubGlobal('cancelAnimationFrame', cancel)
    const decoders: FakeDecoder[] = []
    class FakeDecoder {
      state = 'configured'
      configure = vi.fn()
      decode = vi.fn()
      close = vi.fn()
      constructor(readonly init: VideoDecoderInit) { decoders.push(this) }
      output() {
        const frame = { displayWidth: 16, displayHeight: 16, close: vi.fn() }
        this.init.output(frame as unknown as VideoFrame)
        return frame
      }
    }
    vi.stubGlobal('VideoDecoder', FakeDecoder)
    vi.stubGlobal('EncodedVideoChunk', class {
      constructor(readonly init: EncodedVideoChunkInit) {}
    })
    function send(magic: string) {
      const bytes = new Uint8Array(9)
      bytes.set(new TextEncoder().encode(magic))
      bytes[7] = 1
      bytes[8] = 7
      socket.onmessage?.call(socket, new MessageEvent('message', { data: bytes.buffer }))
    }
    const player = createRoot(() => createH264Player(tuningProfile ? { tuning: () => tuningProfile } : {}))
    player.start(canvas)
    send('LCCF')
    return { player, send, decoders, drawImage, paint, cancel }
  }

  it('holds only the latest decoded frame until paint and releases it after drawing', () => {
    const { send, decoders, paint, drawImage, player } = setup()
    send('LCK1')
    const old = decoders[0].output()
    send('LCV1')
    const latest = decoders[0].output()
    expect(old.close).toHaveBeenCalledOnce()
    expect(latest.close).not.toHaveBeenCalled()
    expect(drawImage).not.toHaveBeenCalled()
    expect(paint).toHaveBeenCalledOnce()
    paint.mock.calls[0][0](0)
    expect(drawImage).toHaveBeenCalledWith(latest, 0, 0, 16, 16)
    expect(latest.close).toHaveBeenCalledOnce()
    player.stop()
  })

  it('gives queued outputs time to replace a stale frame without starving paint', () => {
    const { send, decoders, paint, drawImage, player } = setup()
    const clock = vi.spyOn(performance, 'now').mockReturnValue(100)
    try {
      send('LCK1')
      for (let i = 0; i < 6; i++) send('LCV1')
      const old = decoders[0].output()
      paint.mock.calls[0][0](116)
      expect(drawImage).not.toHaveBeenCalled()
      clock.mockReturnValue(180)
      const latest = decoders[0].output()
      expect(old.close).toHaveBeenCalledOnce()
      paint.mock.calls[1][0](180)
      expect(drawImage).toHaveBeenCalledWith(latest, 0, 0, 16, 16)
    } finally {
      clock.mockRestore()
      player.stop()
    }
  })

  it('bounds submissions even when the decoder accepts input without producing output', () => {
    const { send, decoders, player } = setup()
    send('LCV1')
    expect(decoders).toHaveLength(0)
    send('LCK1')
    for (let i = 0; i < 500; i++) send('LCV1')
    expect(decoders[0].decode).toHaveBeenCalledTimes(16)
    expect(decoders[0].close).toHaveBeenCalledOnce()
    send('LCK1')
    expect(decoders[1].configure.mock.calls).toEqual(decoders[0].configure.mock.calls)
    expect(decoders[1].decode).toHaveBeenCalledOnce()
    expect(decoders[1].decode.mock.calls[0][0].init.type).toBe('key')
    player.stop()
  })

  it('uses a keyframe arriving exactly at the limit for immediate recovery', () => {
    const { send, decoders, player } = setup()
    send('LCK1')
    for (let i = 1; i < 16; i++) send('LCV1')
    send('LCK1')
    expect(decoders[0].close).toHaveBeenCalledOnce()
    expect(decoders[1].decode).toHaveBeenCalledOnce()
    expect(decoders[0].output().close).toHaveBeenCalledOnce()
    player.stop()
  })

  it('releases a frame even when canvas drawing throws', () => {
    const { send, decoders, player, drawImage, paint } = setup()
    send('LCK1')
    const frame = decoders[0].output()
    drawImage.mockImplementationOnce(() => { throw new Error('canvas unavailable') })
    expect(() => paint.mock.calls[0][0](0)).toThrow('canvas unavailable')
    expect(frame.close).toHaveBeenCalledOnce()
    player.stop()
  })

  it('honours a custom tuning profile in-flight cap', () => {
    const { send, decoders, player } = setup({ maxInFlight: 4, deferThreshold: 0, maxPaintWaitMs: 0 })
    send('LCK1')
    send('LCV1')
    send('LCV1')
    send('LCV1')
    expect(decoders[0].decode).toHaveBeenCalledTimes(4)
    send('LCV1')
    expect(decoders[0].close).toHaveBeenCalledOnce()
    expect(decoders[0].decode).toHaveBeenCalledTimes(4)
    expect(player.snapshotStats().resyncs).toBe(1)
    send('LCK1')
    expect(decoders[1].decode).toHaveBeenCalledOnce()
    player.stop()
  })

  it('paints immediately under a no-defer tuning profile even with a deep queue', () => {
    const { send, decoders, paint, drawImage, player } = setup({ maxInFlight: 16, deferThreshold: 0, maxPaintWaitMs: 0 })
    send('LCK1')
    for (let i = 0; i < 5; i++) send('LCV1')
    decoders[0].output()
    paint.mock.calls[0][0](0)
    expect(drawImage).toHaveBeenCalledOnce()
    player.stop()
  })

  it('counts benchmark stats and zeroes them on reset', () => {
    const { send, decoders, paint, player } = setup()
    send('LCK1')
    decoders[0].output()
    send('LCV1')
    decoders[0].output()
    paint.mock.calls[0][0](0)
    const snapshot = player.snapshotStats()
    expect(snapshot.submits).toBe(2)
    expect(snapshot.outputs).toBe(2)
    expect(snapshot.draws).toBe(1)
    expect(snapshot.coalesced).toBe(1)
    expect(snapshot.resyncs).toBe(0)
    expect(snapshot.maxInFlight).toBe(1)
    expect(snapshot.decodeLatencyAvgMs).toBeGreaterThanOrEqual(0)
    player.resetStats()
    expect(player.snapshotStats().draws).toBe(0)
    expect(player.snapshotStats().submits).toBe(0)
    player.stop()
  })

  it('drops pre-reset latency samples so a trial never scores the previous candidate', () => {
    const { send, decoders, player } = setup()
    const clock = vi.spyOn(performance, 'now').mockReturnValue(100)
    try {
      send('LCK1')
      player.resetStats()
      clock.mockReturnValue(300)
      decoders[0].output()
      const snapshot = player.snapshotStats()
      expect(snapshot.decodeLatencyAvgMs).toBe(0)
      expect(snapshot.decodeLatencyMaxMs).toBe(0)
      expect(snapshot.outputs).toBe(1)
      expect(snapshot.submits).toBe(0)
    } finally {
      clock.mockRestore()
      player.stop()
    }
  })

  it('still releases pending, paint and decoder state when decoder close throws', () => {
    const { send, decoders, player, cancel } = setup()
    send('LCK1')
    const frame = decoders[0].output()
    decoders[0].close.mockImplementationOnce(() => { throw new Error('close refused') })
    expect(() => send('LCCF')).not.toThrow()
    expect(frame.close).toHaveBeenCalledOnce()
    expect(cancel).toHaveBeenCalledWith(42)
    send('LCK1')
    expect(decoders[1].decode).toHaveBeenCalledOnce()
    decoders[1].close.mockImplementationOnce(() => { throw new Error('close refused') })
    expect(() => player.stop()).not.toThrow()
  })

  it('reports an error and resyncs when decode throws synchronously', () => {
    const { send, decoders, player } = setup()
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => {})
    try {
      send('LCK1')
      decoders[0].decode.mockImplementationOnce(() => { throw new Error('bad chunk') })
      send('LCV1')
      expect(player.status()).toBe('error')
      expect(decoders[0].close).toHaveBeenCalledOnce()
      send('LCK1')
      expect(decoders[1].decode).toHaveBeenCalledOnce()
    } finally {
      errorSpy.mockRestore()
      player.stop()
    }
  })

  it('releases the decoder and reports an error on a decoder error', () => {
    const { send, decoders, drawImage, player } = setup()
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => {})
    try {
      send('LCK1')
      const frame = decoders[0].output()
      decoders[0].init.error(new Error('corrupt stream') as unknown as DOMException)
      expect(player.status()).toBe('error')
      expect(decoders[0].close).toHaveBeenCalledOnce()
      expect(frame.close).toHaveBeenCalledOnce()
      expect(drawImage).not.toHaveBeenCalled()
      send('LCK1')
      expect(decoders[1].decode).toHaveBeenCalledOnce()
    } finally {
      errorSpy.mockRestore()
      player.stop()
    }
  })

  it('discards pending and late output on config changes and teardown', () => {
    const { send, decoders, player, cancel, drawImage } = setup()
    send('LCK1')
    const first = decoders[0].output()
    send('LCCF')
    expect(first.close).toHaveBeenCalledOnce()
    expect(cancel).toHaveBeenCalledWith(42)
    expect(decoders[0].output().close).toHaveBeenCalledOnce()
    send('LCK1')
    const second = decoders[1].output()
    player.stop()
    expect(second.close).toHaveBeenCalledOnce()
    expect(cancel).toHaveBeenCalledTimes(2)
    expect(drawImage).not.toHaveBeenCalled()
  })
})
