// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import type { PreviewMedia } from '../../../StreamPreview'
import type { PixelSize } from '../../../../lib/maskingZonePolicy'
import {
  FakeResizeObserver,
  fakeResizeObservers as observers,
  layoutChange,
  resetFakeResizeObservers,
} from '../../../../testing/fakeResizeObserver'
import { observePictureMeasure, type ObservePictureMeasureOptions } from './pictureMeasure'

/**
 * The shared re-measure wiring behind both picture layers (the zone editor
 * and the motion overlay): element listeners, the load-size guard, the
 * ResizeObserver over element + host, and the window-resize placement.
 * Each layer's own measure/publish stays its `onRemeasure`; what is pinned
 * here is the wiring and the two parameterized divergences — load-guard
 * seeding and where the window listener lives.
 */

const FRAME: PixelSize = { width: 800, height: 400 }

function setFrame(img: HTMLImageElement, frame: PixelSize): void {
  Object.defineProperty(img, 'naturalWidth', { value: frame.width, configurable: true })
  Object.defineProperty(img, 'naturalHeight', { value: frame.height, configurable: true })
}

function mount(
  options: Pick<ObservePictureMeasureOptions, 'seedLoadedSize' | 'windowResize'> & {
    media?: PreviewMedia | 'none'
    frame?: PixelSize
  } = {},
) {
  const img = document.createElement('img')
  if (options.frame) setFrame(img, options.frame)
  const [media, setMedia] = createSignal<PreviewMedia | undefined>(
    options.media === 'none' ? undefined : (options.media ?? img),
  )
  const [hostEl, setHostEl] = createSignal<HTMLElement | null>(null)
  const onRemeasure = vi.fn()
  const onNoPicture = vi.fn()
  const view = render(() => {
    observePictureMeasure(media, hostEl, { onRemeasure, onNoPicture, ...options })
    return <div ref={setHostEl} />
  })
  return { img, setMedia, onRemeasure, onNoPicture, view, host: () => view.container.firstElementChild as HTMLElement }
}

beforeEach(() => {
  resetFakeResizeObservers()
  vi.stubGlobal('ResizeObserver', FakeResizeObserver)
})

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('on setup', () => {
  it('measures once, and observes the element and its host', () => {
    const { img, onRemeasure, onNoPicture, host } = mount({ frame: FRAME })
    expect(onRemeasure).toHaveBeenCalledTimes(1)
    expect(onNoPicture).not.toHaveBeenCalled()
    expect(observers).toHaveLength(1)
    expect(observers[0].observe.mock.calls.map((call) => call[0])).toEqual([img, host()])
  })

  it('with no media, or a non-MJPEG rung, there is no picture and nothing is observed', () => {
    const none = mount({ media: 'none' })
    expect(none.onNoPicture).toHaveBeenCalledTimes(1)
    expect(none.onRemeasure).not.toHaveBeenCalled()
    expect(observers).toHaveLength(0)
    cleanup()

    const video = mount({ media: document.createElement('video') })
    expect(video.onNoPicture).toHaveBeenCalledTimes(1)
    expect(video.onRemeasure).not.toHaveBeenCalled()
    expect(observers).toHaveLength(0)
  })
})

describe('the triggers', () => {
  it('every element event and the observer re-measure', () => {
    const { img, onRemeasure } = mount({ frame: FRAME })
    onRemeasure.mockClear()

    fireEvent(img, new Event('loadedmetadata'))
    fireEvent(img, new Event('resize'))
    fireEvent(img, new Event('transitionend'))
    layoutChange()
    expect(onRemeasure).toHaveBeenCalledTimes(4)
  })

  it('seeded: a load for the size the element already has is turned away; a new size measures', () => {
    const { img, onRemeasure } = mount({ frame: FRAME, seedLoadedSize: true })
    onRemeasure.mockClear()

    fireEvent.load(img)
    expect(onRemeasure).not.toHaveBeenCalled()

    setFrame(img, { width: 600, height: 400 })
    fireEvent.load(img)
    expect(onRemeasure).toHaveBeenCalledTimes(1)

    fireEvent.load(img)
    expect(onRemeasure).toHaveBeenCalledTimes(1)
  })

  it('unseeded: the first load always measures, later same-size loads do not', () => {
    const { img, onRemeasure } = mount({ frame: FRAME, seedLoadedSize: false })
    onRemeasure.mockClear()

    fireEvent.load(img)
    expect(onRemeasure).toHaveBeenCalledTimes(1)

    fireEvent.load(img)
    expect(onRemeasure).toHaveBeenCalledTimes(1)
  })
})

describe('the window listener, where it lives', () => {
  it("'always': registered once with the component — through picture-less stretches and media changes", () => {
    const { img, setMedia, onRemeasure, onNoPicture } = mount({ media: 'none', frame: FRAME, windowResize: 'always' })
    expect(onNoPicture).toHaveBeenCalledTimes(1)

    fireEvent(window, new Event('resize'))
    expect(onRemeasure).toHaveBeenCalledTimes(1)

    setMedia(img)
    expect(onRemeasure).toHaveBeenCalledTimes(2) // the setup measurement
    onRemeasure.mockClear()

    setMedia(undefined)
    expect(onNoPicture).toHaveBeenCalledTimes(2)
    fireEvent(window, new Event('resize'))
    expect(onRemeasure).toHaveBeenCalledTimes(1) // still exactly one listener
  })

  it("'withElement': only while an MJPEG element is on stage", () => {
    const { img, setMedia, onRemeasure, onNoPicture } = mount({ frame: FRAME, windowResize: 'withElement' })
    onRemeasure.mockClear()

    fireEvent(window, new Event('resize'))
    expect(onRemeasure).toHaveBeenCalledTimes(1)
    onRemeasure.mockClear()

    setMedia(undefined)
    expect(onNoPicture).toHaveBeenCalledTimes(1)
    fireEvent(window, new Event('resize'))
    expect(onRemeasure).not.toHaveBeenCalled()

    // The old element's listeners went with it, too.
    setFrame(img, { width: 640, height: 400 })
    fireEvent.load(img)
    expect(onRemeasure).not.toHaveBeenCalled()

    setMedia(img)
    expect(onRemeasure).toHaveBeenCalledTimes(1) // setup measurement for the returning element
  })
})

describe('cleanup', () => {
  it('unmounting disconnects the observer and takes every listener with it', () => {
    const { img, onRemeasure, view } = mount({ frame: FRAME, windowResize: 'always' })
    expect(observers).toHaveLength(1)
    onRemeasure.mockClear()

    view.unmount()
    expect(observers[0].disconnect).toHaveBeenCalledTimes(1)

    setFrame(img, { width: 640, height: 400 })
    fireEvent.load(img)
    fireEvent(img, new Event('resize'))
    fireEvent(window, new Event('resize'))
    // The fake is disconnected now, so a layout change no longer reaches
    // it — the fidelity a real ResizeObserver keeps after disconnect().
    layoutChange()
    expect(onRemeasure).not.toHaveBeenCalled()
  })
})
