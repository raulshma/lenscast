// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import StreamPreview from './StreamPreview'
import type { DeviceStatus } from '../types'
import type { PlayerMode } from '../video/playerLadder'
import { previewAdjustStore, resetPreviewAdjustStoreForTests } from '../lib/previewAdjustStore'
import { resetH264TuningStoreForTests, H264_TUNING_STORAGE_KEY } from '../lib/h264TuningStore'
import { setPreviewFullscreenActive } from '../lib/fullscreenBridge'

vi.mock('../lib/whepClient', () => ({
  createWhepPlayer: () => ({ start: vi.fn(), stop: vi.fn() }),
}))
vi.mock('../video/h264Player', () => ({
  createH264Player: () => ({ start: vi.fn(), stop: vi.fn() }),
  h264Supported: () => true,
  wsUrl: (path: string) => `ws://localhost/ws/${path}`,
}))
vi.mock('../lib/mjpegReader', () => ({
  mjpegFetchSupported: () => false,
  streamMjpegFrames: vi.fn(),
}))

type Finger = [number, number]
const fingers = (list: Finger[]) => list.map(([clientX, clientY]) => ({ clientX, clientY }))
function touch(target: Element, type: string, active: Finger[], changed: Finger[] = active) {
  const event = new Event(type, { bubbles: true, cancelable: true }) as TouchEvent
  Object.defineProperty(event, 'touches', { value: fingers(active) })
  Object.defineProperty(event, 'changedTouches', { value: fingers(changed) })
  target.dispatchEvent(event)
  return event
}

function mountPreview(initialMode: PlayerMode = 'mjpeg') {
  const [playerMode, setPlayerMode] = createSignal<PlayerMode>(initialMode)
  const [status] = createSignal<DeviceStatus>({
    streaming: { webStreamingActive: true },
  } as DeviceStatus)
  const [previewVisible] = createSignal(true)
  const [streamNonce] = createSignal(0)
  const view = render(() => (
    <StreamPreview
      status={status}
      previewVisible={previewVisible}
      streamNonce={streamNonce}
      streamActionLoading={() => false}
      isRecording={() => false}
      captureMsg={() => ''}
      liveAudioStatus={() => 'idle'}
      recordingTimer={{ formatElapsed: () => '00:00' }}
      playerMode={playerMode}
      setPlayerMode={setPlayerMode}
      handleCapture={() => {}}
      handleStartWebStream={() => {}}
      handleStopWebStream={() => {}}
      handleStartRtspStream={() => {}}
      handleStopRtspStream={() => {}}
      setPreviewVisible={() => {}}
      connectionLost={() => false}
    />
  ))
  const container = () => view.container.querySelector('.zoomable-container') as HTMLElement
  const media = () => view.container.querySelector('.zoomable-content') as HTMLElement
  container().getBoundingClientRect = () => ({ left: 0, top: 0, width: 200, height: 100 }) as DOMRect
  Object.defineProperty(container(), 'clientHeight', { value: 100, configurable: true })
  return { view, container, media }
}

beforeEach(() => {
  localStorage.removeItem('lenscast.previewAdjust')
  resetPreviewAdjustStoreForTests()
})

afterEach(() => {
  cleanup()
  setPreviewFullscreenActive(false)
  localStorage.removeItem('lenscast.previewAdjust')
  resetPreviewAdjustStoreForTests()
})

describe('StreamPreview gamma (issue #45)', () => {
  it.each([
    ['mjpeg', 'img'],
    ['hls', 'video'],
    ['h264', 'canvas'],
    ['whep', 'video'],
  ] as const)('the %s rung composites unfiltered at neutral and filters off-neutral', (mode, tag) => {
    const preview = mountPreview(mode)
    expect(preview.media().tagName.toLowerCase()).toBe(tag)
    // Neutral: no filter — the picture composites exactly as before.
    expect(preview.media().style.filter).toBe('none')

    previewAdjustStore().adjustGamma(8) // 1.00 -> 1.40
    expect(preview.media().style.filter).toBe('url("#lenscast-gamma")')
    const exponent = preview.container().querySelector('feFuncR')?.getAttribute('exponent')
    expect(Number(exponent)).toBeCloseTo(1 / 1.4, 10)

    previewAdjustStore().resetGamma()
    expect(preview.media().style.filter).toBe('none')
  })

  it('mounts the gamma definitions inside the container, once', () => {
    const preview = mountPreview()
    const defs = preview.container().querySelectorAll('svg.preview-gamma-defs')
    expect(defs).toHaveLength(1)
    expect(preview.container().querySelector('#lenscast-gamma')).not.toBeNull()
  })
})

describe('StreamPreview adjustment OSD (issue #45)', () => {
  it('answers a gamma change in the bottom-left pill and a volume change bottom-right', async () => {
    const preview = mountPreview()
    const store = previewAdjustStore()
    store.adjustGamma(4)
    store.adjustVolume(-6)
    const gammaPill = await preview.view.findByText('Gamma 1.20')
    expect(gammaPill.classList.contains('preview-adjust-gamma')).toBe(true)
    const volumePill = await preview.view.findByText('Volume 70%')
    expect(volumePill.classList.contains('preview-adjust-volume')).toBe(true)
  })

  it('a muted volume answers with the muted word, not 0%', async () => {
    const preview = mountPreview()
    previewAdjustStore().toggleMute()
    const pill = await preview.view.findByText('Volume muted')
    expect(pill.classList.contains('preview-adjust-volume')).toBe(true)
  })

  it('mounting with stored adjustments announces nothing', async () => {
    localStorage.setItem('lenscast.previewAdjust', '{"gamma":1.5,"volume":0.5,"lastVolume":0.5}')
    const preview = mountPreview()
    // Let deferred effects settle: the pills stay dark until a change here.
    await Promise.resolve()
    expect(preview.container().querySelector('.preview-adjust-pill')).toBeNull()
    expect(preview.media().style.filter).toBe('url("#lenscast-gamma")')
  })
})

describe('StreamPreview fullscreen swipe (issue #45)', () => {
  it('a left-half upward drag raises gamma from its anchor; the right half raises volume', () => {
    const preview = mountPreview()
    const store = previewAdjustStore()
    setPreviewFullscreenActive(true)

    touch(preview.media(), 'touchstart', [[50, 90]])
    touch(preview.media(), 'touchmove', [[50, 40]])
    // Half the stage height up = half the 0.50–2.00 range: 1.00 -> 1.75.
    expect(store.gamma()).toBe(1.75)
    touch(preview.media(), 'touchmove', [[50, 90]])
    expect(store.gamma()).toBe(1) // back at the anchor, not accumulated drift
    touch(preview.media(), 'touchend', [], [[50, 90]])

    store.setVolume(0.5)
    touch(preview.media(), 'touchstart', [[150, 90]])
    touch(preview.media(), 'touchmove', [[150, 65]])
    // A quarter height up = +25% from the 50% anchor.
    expect(store.volume()).toBe(0.75)
    touch(preview.media(), 'touchend', [], [[150, 65]])
  })

  it('outside fullscreen the same drags adjust nothing', () => {
    const preview = mountPreview()
    const store = previewAdjustStore()
    touch(preview.media(), 'touchstart', [[50, 90]])
    touch(preview.media(), 'touchmove', [[50, 20]])
    touch(preview.media(), 'touchend', [], [[50, 20]])
    expect(store.gamma()).toBe(1)
    expect(store.volume()).toBe(1)
  })
})

describe('StreamPreview H.264 tuning (issue #46)', () => {
  beforeEach(() => {
    localStorage.removeItem(H264_TUNING_STORAGE_KEY)
    resetH264TuningStoreForTests()
  })

  afterEach(() => {
    localStorage.removeItem(H264_TUNING_STORAGE_KEY)
    resetH264TuningStoreForTests()
  })

  // The default deck carries these strings in the native title (the compact
  // skin swaps title for aria-label via tipAttr/titleAttr), so match either.
  function tuningButton(container: HTMLElement, titlePrefix: string, textPrefix: string) {
    return [...container.querySelectorAll('button')].find(
      (b) => b.title.startsWith(titlePrefix) || (b.textContent?.trim() ?? '').startsWith(textPrefix),
    )
  }
  const presetButton = (c: HTMLElement) => tuningButton(c, 'H.264 tuning:', 'H.264:')
  const benchmarkButton = (c: HTMLElement) => tuningButton(c, 'Measure this device', 'Benchmark')

  it('labels the preset button with the current and next preset, no raw placeholders', () => {
    const preview = mountPreview('h264')
    const button = presetButton(preview.view.container)
    expect(button?.title).toBe('H.264 tuning: AUTO · click to switch to LOW LATENCY')
    expect(button?.title).not.toContain('{')
    expect(button?.textContent).toContain('H.264: AUTO')
    expect(benchmarkButton(preview.view.container)?.textContent).toContain('Benchmark')
  })

  it('shows the tuning pair only while the H.264 rung is on stage', () => {
    const preview = mountPreview('mjpeg')
    expect(presetButton(preview.view.container)).toBeUndefined()
    expect(benchmarkButton(preview.view.container)).toBeUndefined()
  })

  it('cycles presets on click: pill confirms, choice persists, label follows', async () => {
    const preview = mountPreview('h264')
    const button = presetButton(preview.view.container)!

    button.click()
    await preview.view.findByText('H.264: Low latency')
    expect(JSON.parse(localStorage.getItem(H264_TUNING_STORAGE_KEY)!).preset).toBe('low')
    expect(button.textContent).toContain('H.264: LOW LATENCY')

    button.click()
    await preview.view.findByText('H.264: Balanced')
    expect(JSON.parse(localStorage.getItem(H264_TUNING_STORAGE_KEY)!).preset).toBe('balanced')
  })

  it('answers a benchmark click with no live player as unavailable and stores nothing', async () => {
    const preview = mountPreview('h264')
    // The mocked player never registers a benchmark handle, so the run
    // refuses and the previous (empty) tuning stands untouched.
    benchmarkButton(preview.view.container)!.click()
    await preview.view.findByText('Benchmark unavailable — play H.264 first')
    expect(localStorage.getItem(H264_TUNING_STORAGE_KEY)).toBeNull()
  })
})
