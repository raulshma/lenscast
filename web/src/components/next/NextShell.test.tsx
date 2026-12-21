// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import type { DeviceStatus } from '../../types'
import type { PlayerMode } from '../../video/playerLadder'
import { streamStatsOverlayStore } from '../../lib/streamStatsOverlay'
import { h264TuningStore, resetH264TuningStoreForTests, H264_TUNING_STORAGE_KEY } from '../../lib/h264TuningStore'
import { STEADY_H264_PROFILE } from '../../video/h264Tuning'
import { clearToasts, toastList } from './ui/toast'
import { hashRouter } from '../../lib/router'
import { closeGalleryRoute } from '../../lib/galleryReturn'
import { fireEvent, screen } from '@solidjs/testing-library'
import type { NextState } from './NextState'
import NextShell from './NextShell'

// The statusline's TX/FPS chips, through the real shell (issue #25): they
// follow the preview's own lane and the stats toggle. The view outlet and
// the overlays are stubbed out — the chips live in the shell's own strip and
// depend on nothing those mount — so the shell needs only the few state
// accessors it reads itself.

vi.mock('./views/LiveView', () => ({ default: () => null }))
vi.mock('./views/MediaView', () => ({
  default: () => {
    const g = globalThis as { __mediaMounts?: number }
    g.__mediaMounts = (g.__mediaMounts ?? 0) + 1
    return <div data-testid="media-stub">MEDIA-STUB</div>
  },
}))
vi.mock('./views/DetectionView', () => ({ default: () => null }))
vi.mock('./views/LogsView', () => ({ default: () => null }))
vi.mock('./views/SystemView', () => ({ default: () => null }))
vi.mock('../ShortcutsOverlay', () => ({ default: () => null }))
vi.mock('../MediaViewer', () => ({ MediaViewerOverlay: () => null }))
vi.mock('./StreamPipHost', () => ({ default: () => null }))

// All three measured lanes at once (web/contract/status.json's shapes), so
// a chip reading another lane's numbers cannot hide behind an absent block.
const allLanes = {
  connectionQuality: {
    qualityLevel: 'GOOD',
    estimatedBandwidthKbps: 4200,
    avgThroughputKbps: 3900,
    minThroughputKbps: 3500,
    worstLatencyMs: 12,
    avgFrameSizeBytes: 45000,
    totalBytesSent: 0,
    activeClients: 1,
    framesPerSecond: 23.5,
    clientDetails: {},
  },
  encodedStream: { measuredBitrateKbps: 1890, fps: 23.5, targetBitrateKbps: 2000, codec: 'h264' },
  whepStream: { measuredBitrateKbps: 1700, fps: 24, codec: 'vp8' },
}
/** Adaptive Bitrate on, live with a positive congestion estimate (main's chip gate). */
const adaptiveOn = { adaptiveBitrate: { enabled: true, estimatedBandwidthKbps: 4200 } }

function renderShell(status: Record<string, unknown>) {
  const [statusSignal, setStatus] = createSignal<DeviceStatus | undefined>(status as unknown as DeviceStatus)
  const [playerMode, setPlayerMode] = createSignal<PlayerMode>('whep')
  const state = {
    status: statusSignal,
    playerMode,
    error: () => '',
    errorReport: () => null,
    captureMsg: () => '',
    authRequired: () => false,
    isRecording: () => false,
    isViewer: () => false,
    saving: () => false,
    showShortcuts: () => false,
    setShowShortcuts: () => {},
    connectionLost: () => false,
    handleLogout: () => {},
    recordingTimer: { formatElapsed: () => '00:00' },
    choosePlayerMode: (mode: PlayerMode) => setPlayerMode(mode),
  } as unknown as NextState
  render(() => <NextShell state={state} theme={() => 'dark'} toggleTheme={() => {}} />)
  return { setStatus, setPlayerMode, playerMode }
}

/** The strip's TX/FPS chip texts in DOM order; the rest of the strip is other telemetry. */
function streamChips(): string[] {
  return [...document.querySelectorAll('.nx-strip-chips .nx-chip')]
    .map((el) => el.textContent?.trim() ?? '')
    .filter((text) => text.startsWith('TX ') || text.endsWith('FPS'))
}

describe('NextShell — the TX/FPS chips', () => {
  beforeEach(() => {
    // The app-wide singleton persists across a file's tests.
    streamStatsOverlayStore().set('auto')
  })
  afterEach(cleanup)

  const live = (over: Record<string, unknown> = {}) => ({ streaming: { isActive: true }, ...allLanes, ...over })

  it("auto keeps main's gate: no chips while Adaptive Bitrate is off, even with lane data", () => {
    renderShell(live())
    expect(streamChips()).toEqual([])
  })

  it('auto shows them once Adaptive Bitrate is live — the WHEP preview reads its own lane, not the encoded block', () => {
    renderShell(live(adaptiveOn))
    expect(streamChips()).toEqual(['TX 1.7M', '24FPS'])
  })

  it('follows the preview rung: the same status reads MJPEG, then H264, then WHEP', () => {
    const { setPlayerMode } = renderShell(live(adaptiveOn))
    setPlayerMode('mjpeg')
    expect(streamChips()).toEqual(['TX 3.9M', '23.5FPS'])
    setPlayerMode('h264')
    expect(streamChips()).toEqual(['TX 1.9M', '23.5FPS'])
    setPlayerMode('whep')
    expect(streamChips()).toEqual(['TX 1.7M', '24FPS'])
  })

  it('never borrows: a WHEP preview with no viewer report shows no chips, encoded block or not', () => {
    renderShell(live({ ...adaptiveOn, whepStream: undefined }))
    expect(streamChips()).toEqual([])
  })

  it('caps the chip at two decimals — a window-measured fps prints clean', () => {
    const fractional = {
      ...adaptiveOn,
      connectionQuality: { ...allLanes.connectionQuality, framesPerSecond: 23.416666666666668 },
    }
    const { setPlayerMode } = renderShell(live(fractional))
    setPlayerMode('mjpeg')
    expect(streamChips()).toEqual(['TX 3.9M', '23.42FPS'])
  })

  it('on shows the lane without Adaptive Bitrate and while the stream is down; off hides', () => {
    const overlay = streamStatsOverlayStore()
    const down = { streaming: { isActive: false }, ...allLanes }
    overlay.set('on')
    renderShell(down)
    expect(streamChips()).toEqual(['TX 1.7M', '24FPS'])
    overlay.set('off')
    expect(streamChips()).toEqual([])
  })
})

// An action that fails twice with the same words (issue #31: a retried
// recording start the device refuses again) must answer twice. The error
// text does not change between the two, so the shell toasts the report.
describe('NextShell — action failures', () => {
  afterEach(() => {
    cleanup()
    clearToasts()
  })

  it('toasts the same failure twice — a retried action is never silent', async () => {
    const [error, setError] = createSignal('')
    const [errorReport, setErrorReport] = createSignal<{ message: string } | null>(null)
    const state = {
      status: () => undefined,
      playerMode: () => 'whep',
      error,
      errorReport,
      captureMsg: () => '',
      authRequired: () => false,
      isRecording: () => false,
      isViewer: () => false,
      saving: () => false,
      showShortcuts: () => false,
      setShowShortcuts: () => {},
      connectionLost: () => false,
      handleLogout: () => {},
      recordingTimer: { formatElapsed: () => '00:00' },
    } as unknown as NextState
    render(() => <NextShell state={state} theme={() => 'dark'} toggleTheme={() => {}} />)
    const report = (message: string) => {
      setError(message)
      setErrorReport({ message })
    }
    const messages = () => toastList().map((toast) => toast.message)

    report('The device did not allow the recording to start.')
    await vi.waitFor(() => expect(messages()).toHaveLength(1))
    // The toast is gone; the action is retried; the device says the same thing.
    clearToasts()
    report('The device did not allow the recording to start.')
    await vi.waitFor(() => expect(messages()).toEqual(['The device did not allow the recording to start.']))
    expect(error()).toBe('The device did not allow the recording to start.')
  })
})

describe('NextShell — Media keep-alive and sidebar origin', () => {
  beforeEach(() => {
    ;(globalThis as { __mediaMounts?: number }).__mediaMounts = 0
    hashRouter().navigate({ name: 'live' })
  })
  afterEach(() => {
    cleanup()
    hashRouter().navigate({ name: 'live' })
  })

  const mounts = () => (globalThis as { __mediaMounts?: number }).__mediaMounts ?? 0

  it('mounts Media lazily on first visit, then keeps it mounted (hidden) across view switches', async () => {
    renderShell({})
    expect(screen.queryByTestId('media-stub')).toBeNull()
    expect(mounts()).toBe(0)

    hashRouter().navigate({ name: 'media' })
    await vi.waitFor(() => expect(screen.getByTestId('media-stub')).toBeTruthy())
    expect(mounts()).toBe(1)

    hashRouter().navigate({ name: 'logs', tab: 'events' })
    // Still mounted, just hidden — the same instance survives the switch.
    const stub = await screen.findByTestId('media-stub')
    expect(stub.closest('.nx-media-hidden')).toBeTruthy()

    hashRouter().navigate({ name: 'media' })
    await vi.waitFor(() => expect(stub.closest('.nx-media-hidden')).toBeNull())
    expect(mounts()).toBe(1)
  })

  it('the sidebar remembers the origin screen when opening Media, so closing the gallery returns there', async () => {
    // A non-default tab survives the hash round-trip (bare #/logs parses
    // tab-less); 'audit' pins that the full origin shape is remembered.
    hashRouter().navigate({ name: 'logs', tab: 'audit' })
    renderShell({})

    fireEvent.click(screen.getByText('Media'))
    expect(hashRouter().route().name).toBe('media')
    await screen.findByTestId('media-stub')

    closeGalleryRoute()
    expect(hashRouter().route()).toEqual({ name: 'logs', tab: 'audit' })
  })
})

describe('NextShell — the H.264 tuning badge (issue #46)', () => {
  beforeEach(() => {
    localStorage.removeItem(H264_TUNING_STORAGE_KEY)
    resetH264TuningStoreForTests()
    hashRouter().navigate({ name: 'live' })
  })
  afterEach(() => {
    cleanup()
    localStorage.removeItem(H264_TUNING_STORAGE_KEY)
    resetH264TuningStoreForTests()
    hashRouter().navigate({ name: 'live' })
  })

  const badge = (): string | undefined =>
    [...document.querySelectorAll('.nx-strip-chips .nx-chip')]
      .map((el) => el.textContent?.trim() ?? '')
      .find((text) => text.startsWith('H264'))

  it('shows the stored tuning on any rung of the live preview, starting from the whep default', async () => {
    const { setPlayerMode, playerMode } = renderShell({ streaming: { isActive: true } })
    await vi.waitFor(() => expect(badge()).toBe('H264 · Auto · Balanced'))
    setPlayerMode('mjpeg')
    expect(badge()).toBe('H264 · Auto · Balanced')
    const badgeButton = ([...document.querySelectorAll('.nx-strip-chips .nx-chip')] as HTMLElement[]).find((el) => el.textContent?.trim() === 'H264 · Auto · Balanced')
    expect(badgeButton?.dataset.tooltip).toBe('View H.264 tuning')
    // The badge is the way in from another rung: clicking it stages H.264.
    badgeButton?.click()
    expect(playerMode()).toBe('h264')
  })

  it('names a manual preset, then a stored benchmark winner under auto', async () => {
    const { setPlayerMode } = renderShell({ streaming: { isActive: true } })
    setPlayerMode('h264')
    await vi.waitFor(() => expect(badge()).toBe('H264 · Auto · Balanced'))

    h264TuningStore().setPreset('low')
    await vi.waitFor(() => expect(badge()).toBe('H264 · Low latency'))

    cleanup()
    localStorage.setItem(
      H264_TUNING_STORAGE_KEY,
      JSON.stringify({ preset: 'auto', autoProfile: STEADY_H264_PROFILE }),
    )
    resetH264TuningStoreForTests()
    const again = renderShell({ streaming: { isActive: true } })
    again.setPlayerMode('h264')
    await vi.waitFor(() => expect(badge()).toBe('H264 · Auto · Steady'))
  })

  it('shows a stored non-candidate profile as custom instead of balanced', async () => {
    localStorage.setItem(
      H264_TUNING_STORAGE_KEY,
      JSON.stringify({ preset: 'auto', autoProfile: { maxInFlight: 32, deferThreshold: 6, maxPaintWaitMs: 120 } }),
    )
    resetH264TuningStoreForTests()
    const { setPlayerMode } = renderShell({ streaming: { isActive: true } })
    setPlayerMode('h264')
    await vi.waitFor(() => expect(badge()).toBe('H264 · Auto · Custom'))
  })
})
