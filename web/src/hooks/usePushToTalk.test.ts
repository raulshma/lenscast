// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createRoot } from 'solid-js'
import {
  TalkUnavailableError,
  createPushToTalk,
  type PushToTalk,
  type PushToTalkAudioContextLike,
  type PushToTalkDeps,
  type PushToTalkSocketLike,
  type PushToTalkUplinkLike,
} from './usePushToTalk'
import { t } from '../lib/i18n'
import type { PttPhase } from '../lib/pttPhase'

/**
 * The push-to-talk engine against injected fakes — no StreamPreview mount:
 * the browser primitives (mic, AudioContext, WebSocket, HTTP uplink) are
 * all seams, so the hold lifecycle, the CONNECTING-window pending spill,
 * the drain serialization, and the unavailable paths pin here the way
 * LiveAudioPlayer's framing/reconnect pins in its own test. The fake
 * context has no audioWorklet, driving the ScriptProcessor tap path (the
 * worklet branch is the same code the component test leaves unexercised).
 */

class FakeSocket implements PushToTalkSocketLike {
  static OPEN = 1
  static CONNECTING = 0
  static CLOSED = 3
  readonly OPEN = 1
  readonly CONNECTING = 0
  binaryType = 'blob'
  readyState = FakeSocket.CONNECTING
  onopen: (() => void) | null = null
  onclose: (() => void) | null = null
  send = vi.fn<(data: ArrayBuffer | string) => void>()
  close = vi.fn(() => { this.readyState = FakeSocket.CLOSED })

  open(): void {
    this.readyState = FakeSocket.OPEN
    this.onopen?.()
  }

  drop(): void {
    this.readyState = FakeSocket.CLOSED
    this.onclose?.()
  }
}

interface FakeProcessor {
  connect: (destination: unknown) => void
  onaudioprocess: ((event: { inputBuffer: { getChannelData(channel: number): Float32Array } }) => void) | null
  fire(samples: number[]): void
}

class FakeAudioContext implements PushToTalkAudioContextLike {
  state = 'running'
  readonly destination = {}
  processors: FakeProcessor[] = []
  closeError: (() => Promise<void>) | null = null
  close = vi.fn(async () => {
    if (this.closeError) await this.closeError()
    this.state = 'closed'
  })
  createGain = vi.fn(() => ({ gain: { value: 1 }, connect: vi.fn() }))
  createMediaStreamSource = vi.fn(() => ({ connect: vi.fn() }))
  createScriptProcessor = vi.fn(() => {
    const proc: FakeProcessor = {
      connect: vi.fn<(destination: unknown) => void>(),
      onaudioprocess: null,
      fire: (samples) => {
        proc.onaudioprocess?.({ inputBuffer: { getChannelData: () => Float32Array.from(samples) } })
      },
    }
    this.processors.push(proc)
    return proc
  })
}

function fakeStream(trackStops: Array<ReturnType<typeof vi.fn>>) {
  return {
    getTracks: () => trackStops.map((stop) => ({ stop })),
  } as unknown as MediaStream
}

function harness(overrides: Partial<PushToTalkDeps> = {}) {
  const socket = new FakeSocket()
  const ctx = new FakeAudioContext()
  const trackStops = [vi.fn(), vi.fn()]
  const getUserMedia = vi.fn(async () => fakeStream(trackStops))
  const uplink: PushToTalkUplinkLike = { send: vi.fn(), drain: vi.fn(async () => {}) }
  const phases: PttPhase[] = []
  const deps: PushToTalkDeps = {
    secureContext: true,
    getUserMedia,
    createAudioContext: vi.fn(() => ctx),
    createSocket: vi.fn(() => socket),
    uplink,
    onPhase: (phase) => phases.push(phase),
    ...overrides,
  }
  let ptt!: PushToTalk
  const disposeRoot = createRoot((done) => {
    ptt = createPushToTalk(deps)
    return done
  })
  return { ptt, socket, ctx, trackStops, getUserMedia, uplink, phases, disposeRoot, deps }
}

const pcmSamples = (data: ArrayBuffer | string): number[] =>
  data instanceof ArrayBuffer ? Array.from(new Int16Array(data)) : []

afterEach(() => {
  vi.restoreAllMocks()
})

describe('createPushToTalk hold lifecycle', () => {
  it('start presses synchronously, then holds once the graph is up; stop drains to idle', async () => {
    const h = harness()
    try {
      expect(h.ptt.phase()).toBe('idle')
      expect(h.ptt.talking()).toBe(false)

      const starting = h.ptt.start()
      // The press lands before the first await (the button latch).
      expect(h.ptt.phase()).toBe('arming')
      expect(h.ptt.talking()).toBe(true)

      await starting
      expect(h.ptt.phase()).toBe('holding')
      expect(h.getUserMedia).toHaveBeenCalledWith({ audio: { sampleRate: 16000, channelCount: 1 } })
      expect(h.deps.createSocket).toHaveBeenCalledWith(expect.stringContaining('/ws/talkback'))
      expect(h.socket.binaryType).toBe('arraybuffer')

      await h.ptt.stop()
      expect(h.ptt.phase()).toBe('idle')
      expect(h.ptt.talking()).toBe(false)
      expect(h.socket.send).toHaveBeenCalledWith('stop')
      for (const stop of h.trackStops) expect(stop).toHaveBeenCalledTimes(1)
      expect(h.ctx.close).toHaveBeenCalledTimes(1)
      expect(h.socket.close).toHaveBeenCalledTimes(1)
      expect(h.socket.onclose).toBeNull()
      expect(h.uplink.drain).toHaveBeenCalledTimes(1)
      expect(h.phases).toEqual(['arming', 'holding', 'draining', 'idle'])
    } finally {
      h.disposeRoot()
    }
  })

  it('ignores a second start while busy (one hold at a time)', async () => {
    const h = harness()
    try {
      const starting = h.ptt.start()
      await h.ptt.start() // busy: no-op, resolves immediately
      await starting
      expect(h.getUserMedia).toHaveBeenCalledTimes(1)
      expect(h.deps.createSocket).toHaveBeenCalledTimes(1)
      expect(h.ptt.phase()).toBe('holding')
    } finally {
      h.disposeRoot()
    }
  })

  it('holds the busy phase through the drain so a mid-drain press cannot re-enter', async () => {
    const h = harness()
    try {
      await h.ptt.start()
      let releaseClose!: () => void
      h.ctx.closeError = () => new Promise<void>((resolve) => { releaseClose = resolve })

      const stopping = h.ptt.stop()
      expect(h.ptt.phase()).toBe('draining')
      expect(h.ptt.talking()).toBe(true)
      await h.ptt.start() // mid-drain: still busy, ignored
      expect(h.getUserMedia).toHaveBeenCalledTimes(1)

      releaseClose()
      await stopping
      expect(h.ptt.phase()).toBe('idle')
    } finally {
      h.disposeRoot()
    }
  })

  it('dispose lands idle synchronously and tears the graph down', async () => {
    const h = harness()
    try {
      await h.ptt.start()
      h.ptt.dispose()
      expect(h.ptt.phase()).toBe('idle')
      // The cleanup is fire-and-forget from dispose: it lands a microtask on.
      await Promise.resolve()
      await Promise.resolve()
      for (const stop of h.trackStops) expect(stop).toHaveBeenCalledTimes(1)
      expect(h.ctx.close).toHaveBeenCalledTimes(1)
      expect(h.socket.close).toHaveBeenCalledTimes(1)
      expect(h.socket.onclose).toBeNull()
    } finally {
      h.disposeRoot()
    }
  })

  it('a hold released mid-prompt bails at the await and restarts nothing', async () => {
    let releaseMic!: (stream: MediaStream) => void
    const mic = new Promise<MediaStream>((resolve) => { releaseMic = resolve })
    const trackStops = [vi.fn()]
    const h = harness({ getUserMedia: vi.fn(() => mic) })
    try {
      const starting = h.ptt.start()
      await h.ptt.stop()
      expect(h.ptt.phase()).toBe('idle')

      releaseMic(fakeStream(trackStops))
      await starting // stale continuation: stops the late tracks, resurrects nothing

      expect(trackStops[0]).toHaveBeenCalledTimes(1)
      expect(h.deps.createAudioContext).not.toHaveBeenCalled()
      expect(h.ptt.phase()).toBe('idle')
      expect(h.ptt.message()).toBe('')
    } finally {
      h.disposeRoot()
    }
  })
})

describe('createPushToTalk chunk routing', () => {
  it('holds CONNECTING-window chunks and flushes them on open, before live chunks', async () => {
    const h = harness()
    try {
      await h.ptt.start()
      const proc = h.ctx.processors[0]

      proc.fire([0.5])
      proc.fire([-0.5])
      // Handshake still in flight: nothing on the wire, nothing spilled.
      expect(h.socket.send).not.toHaveBeenCalled()
      expect(h.uplink.send).not.toHaveBeenCalled()

      h.socket.open()
      expect(h.socket.send.mock.calls.map(([data]) => pcmSamples(data))).toEqual([[16384], [-16384]])

      proc.fire([0.25])
      expect(h.socket.send.mock.calls.map(([data]) => pcmSamples(data))).toEqual([[16384], [-16384], [8192]])
      expect(h.uplink.send).not.toHaveBeenCalled()
    } finally {
      h.disposeRoot()
    }
  })

  it('spills the pending chunks to the uplink when the link dies mid-hold', async () => {
    const h = harness()
    try {
      await h.ptt.start()
      h.ctx.processors[0].fire([0.5])

      h.socket.drop()
      expect(h.uplink.send).toHaveBeenCalledTimes(1)
      expect(pcmSamples((h.uplink.send as ReturnType<typeof vi.fn>).mock.calls[0][0] as ArrayBuffer)).toEqual([16384])
      expect(h.ptt.message()).toBe(t('preview.talkWsLost'))

      // And later chunks detour directly: the socket is down, not answering.
      h.ctx.processors[0].fire([-0.25])
      expect(h.uplink.send).toHaveBeenCalledTimes(2)
      expect(h.socket.send).not.toHaveBeenCalledWith(expect.any(ArrayBuffer))
    } finally {
      h.disposeRoot()
    }
  })

  it('spills CONNECTING-window chunks on stop and waits out the drain', async () => {
    const h = harness()
    try {
      await h.ptt.start()
      h.ctx.processors[0].fire([0.5])
      expect(h.uplink.send).not.toHaveBeenCalled()

      await h.ptt.stop()
      expect(h.uplink.send).toHaveBeenCalledTimes(1)
      expect(pcmSamples((h.uplink.send as ReturnType<typeof vi.fn>).mock.calls[0][0] as ArrayBuffer)).toEqual([16384])
      expect(h.uplink.drain).toHaveBeenCalledTimes(1)
      expect(h.ptt.phase()).toBe('idle')
    } finally {
      h.disposeRoot()
    }
  })
})

describe('createPushToTalk unavailable paths', () => {
  it('insecure context: throws TalkUnavailableError(insecure), flashes the HTTPS line, opens no socket', async () => {
    const h = harness({ secureContext: false })
    try {
      const error = await h.ptt.start().catch((err: unknown) => err)
      expect(error).toBeInstanceOf(TalkUnavailableError)
      expect((error as TalkUnavailableError).reason).toBe('insecure')
      expect(h.ptt.message()).toBe(t('preview.talkNeedsHttps'))
      expect(h.deps.createSocket).not.toHaveBeenCalled()
      expect(h.getUserMedia).not.toHaveBeenCalled()

      await h.ptt.stop()
      expect(h.ptt.phase()).toBe('idle')
    } finally {
      h.disposeRoot()
    }
  })

  it('missing mic API (getUserMedia null) reads as the insecure verdict', async () => {
    const h = harness({ getUserMedia: null })
    try {
      const error = await h.ptt.start().catch((err: unknown) => err)
      expect(error).toBeInstanceOf(TalkUnavailableError)
      expect((error as TalkUnavailableError).reason).toBe('insecure')
      expect(h.ptt.message()).toBe(t('preview.talkNeedsHttps'))
      expect(h.deps.createSocket).not.toHaveBeenCalled()
    } finally {
      h.disposeRoot()
    }
  })

  it('denied mic: throws TalkUnavailableError(mic) after the socket exists; stop closes it', async () => {
    const denied = vi.fn(async () => { throw new Error('permission denied') })
    const h = harness({ getUserMedia: denied })
    try {
      const error = await h.ptt.start().catch((err: unknown) => err)
      expect(error).toBeInstanceOf(TalkUnavailableError)
      expect((error as TalkUnavailableError).reason).toBe('mic')
      expect(h.ptt.message()).toBe(t('preview.talkMicDenied'))
      expect(h.deps.createSocket).toHaveBeenCalledTimes(1)

      await h.ptt.stop()
      expect(h.socket.close).toHaveBeenCalledTimes(1)
      expect(h.socket.onclose).toBeNull()
      expect(h.ptt.phase()).toBe('idle')
    } finally {
      h.disposeRoot()
    }
  })
})
