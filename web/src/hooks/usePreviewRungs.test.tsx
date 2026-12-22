// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createRoot, createSignal } from 'solid-js'
import { usePreviewRungs, type PreviewRungs } from './usePreviewRungs'
import type { PlayerMode } from '../video/playerLadder'

/**
 * The preview rungs' mode gating in isolation: the hook mounted in a
 * createRoot over signal deps, with the whep/h264 player factories and the
 * MJPEG reader stubbed (the StreamPreview.mjpeg.test.tsx mock shape — the
 * rungs' start/stop verbs and the feed's transport are the spies). Pins:
 * webActive/previewVisible/blockedByLock gate every rung (start only while
 * wanted), a mode switch tears the old rung down and starts the new one,
 * the MJPEG fetch feed aborts on switch-away, the native-HLS source is
 * cleared on switch-away, `activeMedia` follows the rung on stage, and a
 * WHEP fatal error demotes down the ladder.
 */

const players = vi.hoisted(() => ({
  whepStart: vi.fn(),
  whepStop: vi.fn(),
  h264Start: vi.fn(),
  h264Stop: vi.fn(),
  whepOnStatus: null as ((s: string) => void) | null,
  h264OnStatus: null as ((s: string) => void) | null,
  mjpegFetchSupported: true,
  streamMjpegFrames: vi.fn(
    (_url: string, _signal: AbortSignal, _onFrame: (frame: Blob) => void) =>
      new Promise<void>(() => {}),
  ),
}))

vi.mock('../lib/whepClient', () => ({
  createWhepPlayer: (deps: { onStatus: (s: string) => void }) => {
    players.whepOnStatus = deps.onStatus
    return { start: players.whepStart, stop: players.whepStop }
  },
}))
vi.mock('../video/h264Player', () => ({
  createH264Player: (deps: { onStatus: (s: string) => void }) => {
    players.h264OnStatus = deps.onStatus
    return { start: players.h264Start, stop: players.h264Stop }
  },
  h264Supported: () => true,
}))
vi.mock('../lib/mjpegReader', () => ({
  mjpegFetchSupported: () => players.mjpegFetchSupported,
  streamMjpegFrames: players.streamMjpegFrames,
}))

const disposers: Array<() => void> = []

function mount(initial: { mode?: PlayerMode; webActive?: boolean } = {}) {
  const [playerMode, setPlayerModeSignal] = createSignal<PlayerMode>(initial.mode ?? 'whep')
  const setPlayerModeSpy = vi.fn((mode: PlayerMode) => setPlayerModeSignal(mode))
  const [previewVisible, setPreviewVisibleSignal] = createSignal(true)
  const [webActive, setWebActiveSignal] = createSignal(initial.webActive ?? true)
  const [blockedByLock, setBlockedByLockSignal] = createSignal(false)
  const [streamNonce] = createSignal(0)
  const [isActive] = createSignal(true)
  const setPreviewVisibleSpy = vi.fn((v: boolean) => setPreviewVisibleSignal(v))

  let rungs!: PreviewRungs
  const dispose = createRoot((dispose) => {
    rungs = usePreviewRungs({
      playerMode,
      setPlayerMode: setPlayerModeSpy,
      previewVisible,
      webActive,
      blockedByLock,
      streamNonce,
      setPreviewVisible: setPreviewVisibleSpy,
      isActive,
    })
    return dispose
  })
  disposers.push(dispose)

  return {
    rungs: () => rungs,
    playerMode,
    setPlayerMode: setPlayerModeSignal,
    setPlayerModeSpy,
    setPreviewVisible: setPreviewVisibleSignal,
    setWebActive: setWebActiveSignal,
    setBlockedByLock: setBlockedByLockSignal,
    dispose,
  }
}

beforeEach(() => {
  vi.clearAllMocks()
  players.whepOnStatus = null
  players.h264OnStatus = null
  players.mjpegFetchSupported = true
})

afterEach(() => {
  while (disposers.length) disposers.pop()!()
})

function videoEl(): HTMLVideoElement {
  return document.createElement('video')
}

describe('usePreviewRungs mode gating', () => {
  it('starts the WHEP rung only while webActive, visible and unlocked; the lock tears it down and clearing re-starts it', async () => {
    const h = mount({ mode: 'whep', webActive: false })
    const el = videoEl()
    h.rungs().setWhepVideo(el)
    // Let the effects settle: not wanted while the web stream is inactive.
    await Promise.resolve()
    expect(players.whepStart).not.toHaveBeenCalled()

    h.setWebActive(true)
    await vi.waitFor(() => expect(players.whepStart).toHaveBeenCalledWith(el))
    expect(players.h264Start).not.toHaveBeenCalled()

    players.whepStop.mockClear()
    h.setBlockedByLock(true)
    await vi.waitFor(() => expect(players.whepStop).toHaveBeenCalled())
    const starts = players.whepStart.mock.calls.length

    h.setBlockedByLock(false)
    await vi.waitFor(() => expect(players.whepStart.mock.calls.length).toBe(starts + 1))
  })

  it('a mode switch tears the old rung down and starts the new one (whep → h264 → mjpeg fetch → whep)', async () => {
    const h = mount({ mode: 'whep' })
    const whepEl = videoEl()
    const canvas = document.createElement('canvas')
    h.rungs().setWhepVideo(whepEl)
    h.rungs().setH264Canvas(canvas)
    await vi.waitFor(() => expect(players.whepStart).toHaveBeenCalledWith(whepEl))

    players.whepStop.mockClear()
    h.setPlayerMode('h264')
    await vi.waitFor(() => expect(players.h264Start).toHaveBeenCalledWith(canvas))
    expect(players.whepStop).toHaveBeenCalled()

    players.h264Stop.mockClear()
    h.setPlayerMode('mjpeg')
    await vi.waitFor(() =>
      expect(players.streamMjpegFrames).toHaveBeenCalledWith(
        '/stream?t=0',
        expect.any(AbortSignal),
        expect.any(Function),
        expect.any(Function),
      ),
    )
    expect(players.h264Stop).toHaveBeenCalled()
    const mjpegSignal = players.streamMjpegFrames.mock.calls[0][1] as AbortSignal

    players.whepStart.mockClear()
    h.setPlayerMode('whep')
    await vi.waitFor(() => expect(players.whepStart).toHaveBeenCalledWith(whepEl))
    // Switching away aborts the fetch reader (its own stop, not a termination).
    expect(mjpegSignal.aborted).toBe(true)
  })

  it('Firefox reload closes H.264 before pagehide without starting MJPEG, but a real drop still falls back', () => {
    const h = mount({ mode: 'h264' })
    h.rungs().setH264Canvas(document.createElement('canvas'))
    expect(players.h264Start).toHaveBeenCalledTimes(1)
    window.dispatchEvent(new Event('beforeunload'))
    expect(players.h264Stop).toHaveBeenCalled()
    players.h264OnStatus?.('error')
    window.dispatchEvent(new Event('pagehide'))
    expect(h.playerMode()).toBe('h264')
    expect(players.streamMjpegFrames).not.toHaveBeenCalled()

    window.dispatchEvent(new Event('pageshow'))
    expect(players.h264Start).toHaveBeenCalledTimes(2)
    players.h264OnStatus?.('error')
    expect(h.playerMode()).toBe('mjpeg')
    expect(players.streamMjpegFrames).toHaveBeenCalledTimes(1)
  })

  it('resumes H.264 if navigation is cancelled and never revives a discarded player', () => {
    vi.useFakeTimers()
    try {
      const h = mount({ mode: 'h264' })
      h.rungs().setH264Canvas(document.createElement('canvas'))
      window.dispatchEvent(new Event('beforeunload'))
      vi.advanceTimersByTime(2000)
      expect(players.h264Start).toHaveBeenCalledTimes(2)
      window.dispatchEvent(new Event('beforeunload'))
      h.dispose()
      vi.advanceTimersByTime(2000)
      window.dispatchEvent(new Event('pageshow'))
      expect(players.h264Start).toHaveBeenCalledTimes(2)
    } finally {
      vi.useRealTimers()
    }
  })

  it('teardown on unmount stops the live rungs', async () => {
    const h = mount({ mode: 'h264' })
    const canvas = document.createElement('canvas')
    h.rungs().setH264Canvas(canvas)
    await vi.waitFor(() => expect(players.h264Start).toHaveBeenCalledWith(canvas))

    players.h264Stop.mockClear()
    players.whepStop.mockClear()
    h.dispose()
    expect(players.h264Stop).toHaveBeenCalled()
    expect(players.whepStop).toHaveBeenCalled()
  })

  it('activeMedia follows the rung on stage, and is undefined while the stage is not live', async () => {
    const h = mount({ mode: 'whep' })
    const whepEl = videoEl()
    const canvas = document.createElement('canvas')
    const img = document.createElement('img')
    h.rungs().setWhepVideo(whepEl)
    h.rungs().setH264Canvas(canvas)
    h.rungs().setMjpegImg(img)

    await vi.waitFor(() => expect(h.rungs().activeMedia()).toBe(whepEl))
    h.setPlayerMode('h264')
    await vi.waitFor(() => expect(h.rungs().activeMedia()).toBe(canvas))
    h.setPlayerMode('mjpeg')
    await vi.waitFor(() => expect(h.rungs().activeMedia()).toBe(img))

    h.setBlockedByLock(true)
    await vi.waitFor(() => expect(h.rungs().activeMedia()).toBeUndefined())
  })

  it('a WHEP fatal error demotes down the ladder to h264', async () => {
    const h = mount({ mode: 'whep' })
    expect(players.whepOnStatus).not.toBeNull()
    players.whepOnStatus!('error')
    expect(h.setPlayerModeSpy).toHaveBeenCalledWith('h264')
    expect(h.playerMode()).toBe('h264')
  })

  it('hiding the preview tears the wanted rung down', async () => {
    const h = mount({ mode: 'whep' })
    const el = videoEl()
    h.rungs().setWhepVideo(el)
    await vi.waitFor(() => expect(players.whepStart).toHaveBeenCalledWith(el))

    players.whepStop.mockClear()
    h.setPreviewVisible(false)
    await vi.waitFor(() => expect(players.whepStop).toHaveBeenCalled())
  })

  it('keeps the HLS join target near live even when a long segment raises TARGETDURATION', async () => {
    const { default: Hls } = await import('hls.js')
    vi.stubGlobal('MediaSource', class {})
    const attach = vi.spyOn(Hls.prototype, 'attachMedia').mockImplementation(() => {})
    const load = vi.spyOn(Hls.prototype, 'loadSource').mockImplementation(() => {})
    try {
      const h = mount({ mode: 'hls' })
      h.rungs().setHlsVideo(videoEl())
      await vi.waitFor(() => expect(load).toHaveBeenCalled())
      const player = load.mock.contexts[0]
      if (!(player instanceof Hls)) throw new Error('HLS player did not load the playlist')
      const details = { targetduration: 2, holdBack: 0, edge: 10, totalduration: 10, age: 0 }
      Object.defineProperty(player, 'latestLevelDetails', { get: () => details })
      expect(player.targetLatency).toBe(2.5)
      expect(player.liveSyncPosition).toBe(7.5)
      details.targetduration = 3
      expect(player.targetLatency).toBe(2.5)
      expect(player.liveSyncPosition).toBe(7) // hls.js keeps one full target duration
    } finally {
      load.mockRestore()
      attach.mockRestore()
      vi.unstubAllGlobals()
    }
  })

  it('the native-HLS rung sets its source while wanted and clears it (load abort) on switch-away', async () => {
    const h = mount({ mode: 'hls' })
    const el = videoEl()
    // Native path: no MSE in jsdom, a canPlayType answer, a resolving play().
    el.canPlayType = () => 'maybe'
    el.play = vi.fn(() => Promise.resolve())
    const loadSpy = vi.fn()
    el.load = loadSpy
    h.rungs().setHlsVideo(el)

    await vi.waitFor(() => expect(el.src).toContain('/hls/playlist.m3u8'))

    h.setPlayerMode('whep')
    await vi.waitFor(() => expect(el.getAttribute('src')).toBeNull())
    expect(loadSpy).toHaveBeenCalled()
  })

  it('legacy MJPEG (no fetch streams): switching away clears the img src, the detached-node abort', async () => {
    players.mjpegFetchSupported = false
    const h = mount({ mode: 'mjpeg' })
    const img = document.createElement('img')
    img.setAttribute('src', '/stream?t=0')
    h.rungs().setMjpegImg(img)
    await Promise.resolve()
    expect(img.getAttribute('src')).toBe('/stream?t=0')

    h.setPlayerMode('whep')
    await vi.waitFor(() => expect(img.getAttribute('src')).toBeNull())
  })
})
