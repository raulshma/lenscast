// @vitest-environment jsdom
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import type { PreviewMedia } from '../../../../StreamPreview'
import type { MotionLive } from '../../../../../types'
import type { PixelSize } from '../../../../../lib/maskingZonePolicy'
import { en } from '../../../../../i18n/en'
import MotionOverlayLayer from './MotionOverlayLayer'

// The motion overlay's layer, in jsdom: what it draws over the picture — the
// grid's canvas, the gate's boxes, the readout — and what it says when there
// is nothing to draw.
//
// jsdom lays nothing out: every getBoundingClientRect() is 0 × 0 and there is
// no ResizeObserver. So the boxes are scripted per element (the media <img>
// gets one; everything else reports the container's — the layer root
// included, which is what the picture's offset is taken from), and the
// observer is a stand-in a test fires by hand.

type Box = { left: number; top: number; width: number; height: number }

/** The preview container's box on the page — what every element without a box of its own reports. */
const CONTAINER: Box = { left: 100, top: 100, width: 400, height: 300 }
/** The MJPEG <img>'s box: the container with 50px letterbox bars above and below. */
const MEDIA: Box = { left: 100, top: 150, width: 400, height: 200 }
/** A 2:1 frame fills the media box exactly, so the picture is the whole box (clean numbers). */
const FRAME: PixelSize = { width: 800, height: 400 }

const sample = (overrides: Partial<MotionLive> = {}): MotionLive => ({
  stale: false,
  cols: 160,
  rows: 90,
  changedCells: 1280,
  threshold: 40,
  minAreaCells: 614,
  hit: true,
  active: true,
  detections: [],
  ...overrides,
})

/** An en string with its placeholders filled, the way t() fills them. */
const text = (key: string, params: Record<string, string | number> = {}): string =>
  Object.entries(params).reduce((out, [name, value]) => out.replace(`{${name}}`, String(value)), en[key])

// ── The DOM jsdom does not provide ──

let boxes: WeakMap<Element, Box>
let observers: FakeResizeObserver[] = []

class FakeResizeObserver {
  observe = vi.fn()
  unobserve = vi.fn()
  disconnect = vi.fn()
  constructor(readonly callback: ResizeObserverCallback) {
    observers.push(this)
  }
}

/** What the browser does after a layout change: every observer reports its entries. */
function layoutChange(): void {
  for (const observer of observers) observer.callback([], observer as unknown as ResizeObserver)
}

/** An element reporting a new box (a resize, a rotation) — without notifying anyone. */
function rebox(el: Element, box: Box): void {
  boxes.set(el, box)
}

/** The <img> reporting a frame of this size. */
function setFrame(img: HTMLImageElement, frame: PixelSize): void {
  Object.defineProperty(img, 'naturalWidth', { value: frame.width, configurable: true })
  Object.defineProperty(img, 'naturalHeight', { value: frame.height, configurable: true })
}

// ── Queries ──

const layer = () => document.querySelector<HTMLElement>('.nx-motion-layer')
const picture = () => document.querySelector<HTMLElement>('.nx-motion-picture')
const canvas = () => document.querySelector<HTMLCanvasElement>('.nx-motion-cells')
const readout = () => document.querySelector<HTMLElement>('.nx-motion-readout')
const notes = () => [...document.querySelectorAll<HTMLElement>('.nx-motion-note')]
const boxElements = () => [...document.querySelectorAll<HTMLElement>('.nx-motion-box')]

/** The one note on the stage, and where it sits: the layer's own, or inside the picture. */
function note(): { text: string; inPicture: boolean } | null {
  const found = notes()
  if (found.length === 0) return null
  expect(found.length, 'one note at a time').toBe(1)
  const el = found[0]
  expect(el.getAttribute('role')).toBe('status')
  return { text: el.textContent ?? '', inPicture: el.parentElement === picture() }
}

/** The picture element's box in the layer's own coordinates, in px. */
function pictureBox(): Box {
  const el = picture()!
  const px = (value: string) => Number.parseFloat(value)
  return { left: px(el.style.left), top: px(el.style.top), width: px(el.style.width), height: px(el.style.height) }
}

/** A box compared at 3 decimals: the CSSOM keeps 4 digits of an inline length. */
function expectBox(box: Box, expected: Box): void {
  for (const field of ['left', 'top', 'width', 'height'] as const) {
    expect(box[field], field).toBeCloseTo(expected[field], 3)
  }
}

// ── Mounting ──

function mount(
  opts: { media?: PreviewMedia | 'none'; frame?: PixelSize | null; sample?: MotionLive | null; failing?: boolean } = {},
) {
  const img = document.createElement('img')
  rebox(img, MEDIA)
  if (opts.frame) setFrame(img, opts.frame)
  const [media, setMedia] = createSignal<PreviewMedia | undefined>(opts.media === 'none' ? undefined : (opts.media ?? img))
  const [sample, setSample] = createSignal<MotionLive | null>(opts.sample ?? null)
  const [failing, setFailing] = createSignal(opts.failing ?? false)
  render(() => <MotionOverlayLayer media={media} sample={sample} failing={failing} />)
  return { img, setMedia, setSample, setFailing }
}

beforeEach(() => {
  boxes = new WeakMap()
  observers = []
  vi.spyOn(Element.prototype, 'getBoundingClientRect').mockImplementation(function (this: Element) {
    const { left, top, width, height } = boxes.get(this) ?? CONTAINER
    return { left, top, width, height, x: left, y: top, right: left + width, bottom: top + height, toJSON: () => ({}) } as DOMRect
  })
  vi.stubGlobal('ResizeObserver', FakeResizeObserver)
  // jsdom's canvas has no context to paint on; say so quietly instead of its own log line.
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null)
})

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('the picture', () => {
  it('has only its layer, saying it waits for the picture, while no media is on stage', () => {
    mount({ media: 'none', failing: true })
    expect(layer()).not.toBeNull()
    expect(picture()).toBeNull()
    // Nothing to line up with comes before any word of a sample.
    expect(note()).toEqual({ text: en['motion.overlay.waiting'], inPicture: false })
    expect(boxElements()).toHaveLength(0)
  })

  it('waits while the <img> has no frame yet, and draws the picture once the frame lands', () => {
    const { img } = mount()
    expect(picture()).toBeNull()
    expect(note()).toEqual({ text: en['motion.overlay.waiting'], inPicture: false })

    setFrame(img, FRAME)
    fireEvent.load(img)
    expect(picture()).not.toBeNull()
    expect(note()?.inPicture).toBe(true)
  })

  it('draws the picture once the media element arrives', () => {
    const { img, setMedia } = mount({ media: 'none', frame: FRAME })
    expect(picture()).toBeNull()

    setMedia(img)
    expect(picture()).not.toBeNull()
  })

  it('is the contain-fit frame inside the media box, offset into the layer', () => {
    // A 4:3 frame in the 400 × 200 media box: 266.67 × 200, pillarboxed 66.67px
    // from each side; the media box sits 50px below the layer's top edge.
    mount({ frame: { width: 800, height: 600 } })
    expectBox(pictureBox(), { left: 200 / 3, top: 50, width: 800 / 3, height: 200 })
  })

  it('follows the picture: a new box on an observer’s word, a frame of a new size on its load', () => {
    const { img } = mount({ frame: { width: 800, height: 600 } })
    expectBox(pictureBox(), { left: 200 / 3, top: 50, width: 800 / 3, height: 200 })

    // The preview narrows to a 200 × 200 media box: a 4:3 frame in it is
    // 200 × 150, 25px below the box's top.
    rebox(img, { left: 200, top: 150, width: 200, height: 200 })
    layoutChange()
    expectBox(pictureBox(), { left: 100, top: 75, width: 200, height: 150 })

    // A 4:1 frame arrives: 200 × 50, 75px below the box's top.
    setFrame(img, { width: 1600, height: 400 })
    fireEvent.load(img)
    expectBox(pictureBox(), { left: 100, top: 125, width: 200, height: 50 })
  })

  it('lets its observers and listeners go with it', () => {
    const removed = vi.spyOn(window, 'removeEventListener')
    mount({ frame: FRAME })
    expect(observers.length).toBe(1)

    cleanup()
    expect(observers[0].disconnect).toHaveBeenCalledTimes(1)
    expect(removed.mock.calls.map((call) => call[0])).toContain('resize')
  })
})

describe('the sample', () => {
  it('with none yet, draws the picture and says there is no recent sample', () => {
    mount({ frame: FRAME })
    expect(picture()).not.toBeNull()
    expect(canvas()!.hidden).toBe(true)
    expect(readout()!.classList.contains('nx-motion-hidden')).toBe(true)
    expect(note()).toEqual({ text: en['motion.overlay.stale'], inPicture: true })
    expect(boxElements()).toHaveLength(0)
  })

  it('a current sample sets the canvas to the grid’s own size and reads out its numbers', () => {
    mount({ frame: FRAME, sample: sample() })
    const el = canvas()!
    expect(el.width).toBe(160)
    expect(el.height).toBe(90)
    expect(el.hidden).toBe(false)
    expect(el.getAttribute('aria-hidden')).toBe('true')
    expect(readout()!.classList.contains('nx-motion-hidden')).toBe(false)
    expect(readout()!.textContent).toBe(
      text('motion.overlay.readout', { cells: 1280, min: 614, threshold: '40.0', state: en['motion.overlay.hit'] }),
    )
    expect(note()).toBeNull()
  })

  it('keeps the canvas across samples, and re-sizes it only when the grid changes', () => {
    const { setSample } = mount({ frame: FRAME, sample: sample() })
    const first = canvas()!

    setSample(sample({ changedCells: 7 }))
    expect(canvas()).toBe(first)
    expect(first.width).toBe(160)
    expect(first.height).toBe(90)

    setSample(sample({ cols: 80, rows: 45 }))
    expect(canvas()).toBe(first)
    expect(first.width).toBe(80)
    expect(first.height).toBe(45)
  })

  it('the readout’s word is the sample’s state: a hit, an open episode, or quiet', () => {
    const { setSample } = mount({ frame: FRAME, sample: sample({ hit: true, active: true }) })
    const word = () => readout()!.textContent!.split('·').pop()!.trim()

    expect(word()).toBe(en['motion.overlay.hit'])

    // Under the minimum area, but an episode is open.
    setSample(sample({ hit: false, active: true }))
    expect(word()).toBe(en['motion.overlay.active'])

    setSample(sample({ hit: false, active: false }))
    expect(word()).toBe(en['motion.overlay.quiet'])
  })

  it('a sample the device marks stale is no look at the scene: no cell of it is drawn', () => {
    const { setSample } = mount({ frame: FRAME, sample: sample() })
    expect(canvas()!.hidden).toBe(false)

    setSample(sample({ stale: true, detections: [{ label: 'person', score: 0.9, box: { left: 0, top: 0, right: 1, bottom: 1 } }] }))
    expect(canvas()!.hidden).toBe(true)
    expect(boxElements()).toHaveLength(0)
    expect(readout()!.classList.contains('nx-motion-hidden')).toBe(true)
    expect(note()).toEqual({ text: en['motion.overlay.stale'], inPicture: true })
  })

  it('says the sample could not be read while the reads fail, and draws again once they land', () => {
    const { setFailing } = mount({ frame: FRAME })
    setFailing(true)
    expect(note()).toEqual({ text: en['motion.overlay.unavailable'], inPicture: true })

    // A sample that is not stale is drawn whatever became of the read after it.
    setFailing(false)
    expect(note()).toEqual({ text: en['motion.overlay.stale'], inPicture: true })
  })
})

describe('the gate’s boxes', () => {
  it('sit in percentages of the picture, each with its label and score on a plate', () => {
    mount({
      frame: FRAME,
      sample: sample({
        detections: [
          { label: 'person', score: 0.87, box: { left: 0.1, top: 0.2, right: 0.5, bottom: 0.8 } },
          { label: 'dog', score: 0.62 }, // no box from the model: nothing to draw
        ],
      }),
    })
    const [box] = boxElements()
    expect(boxElements()).toHaveLength(1)
    expect(box!.style.left).toBe('10%')
    expect(box!.style.top).toBe('20%')
    expect(box!.style.width).toBe('40%')
    expect(box!.style.height).toBe('60%')
    expect(box!.textContent?.trim()).toBe('person 87%')
  })

  it('go with the sample that named them', () => {
    const { setSample } = mount({ frame: FRAME, sample: sample({ detections: [{ label: 'dog', score: 0.62, box: { left: 0, top: 0, right: 0.2, bottom: 0.2 } }] }) })
    expect(boxElements()).toHaveLength(1)

    setSample(sample())
    expect(boxElements()).toHaveLength(0)
  })
})

describe('another rung on stage', () => {
  it('says there is nothing to line up with, and draws no picture', () => {
    mount({ media: document.createElement('video'), sample: sample() })
    expect(picture()).toBeNull()
    expect(canvas()).toBeNull()
    expect(note()).toEqual({ text: en['motion.overlay.otherRung'], inPicture: false })
  })
})

// ══ The overlay, as written ════════════════════════════════════════════
// jsdom lays nothing out, so the overlay's place — which cannot be read off
// the DOM — is pinned where it is written: styles/next/views/motion-overlay.css.

interface CssRule {
  selector: string
  body: string
}

/** Every rule of a stylesheet, with its comments stripped. */
function rules(css: string): CssRule[] {
  return [...css.replace(/\/\*[\s\S]*?\*\//g, '').matchAll(/([^{}]+)\{([^{}]*)\}/g)].map((match) => ({
    selector: match[1].trim(),
    body: match[2],
  }))
}

describe('the overlay, as written in motion-overlay.css', () => {
  const read = (file: string) => readFileSync(resolve(process.cwd(), file), 'utf8')
  const overlay = rules(read('src/styles/next/views/motion-overlay.css'))
  const rule = (selector: string): string => {
    const found = overlay.find((candidate) => candidate.selector === selector)
    expect(found, `no rule for ${selector} in motion-overlay.css`).toBeDefined()
    return found!.body
  }
  const zIndexOf = (body: string): number => Number(/z-index:\s*(\d+)/.exec(body)?.[1])

  it('is bundled with the dashboard’s stylesheets', () => {
    expect(read('src/App.css')).toContain('@import "./styles/next/views/motion-overlay.css";')
  })

  it('every rule stays inside the beta shell: nothing can reach the classic UI', () => {
    expect(overlay.length).toBeGreaterThanOrEqual(9)
    for (const { selector } of overlay) {
      expect(selector.split(',').every((part) => part.trim().startsWith("[data-ui='next']")), selector).toBe(true)
    }
  })

  it('every class the layer renders has a rule there, and every rule’s class is rendered', () => {
    const styled = new Set(overlay.flatMap(({ selector }) => [...selector.matchAll(/\.(nx-motion-[a-z0-9-]+)/g)].map((match) => match[1])))
    const rendered = new Set([...read('src/components/next/views/live/motion/MotionOverlayLayer.tsx').matchAll(/\bnx-motion-[a-z0-9-]+/g)].map((match) => match[0]))
    expect([...rendered].sort()).toEqual([...styled].sort())
  })

  it('never takes the pointer, and sits above the camera strip and below the zone editor', () => {
    const own = rule("[data-ui='next'] .nx-motion-layer")
    expect(own).toMatch(/pointer-events:\s*none/)
    expect(own).toMatch(/position:\s*absolute/)

    const strip = rules(read('src/styles/next/views/live.css')).find(({ selector }) => selector === "[data-ui='next'] .cam-strip-host")
    const zones = rules(read('src/styles/next/views/masking.css')).find(({ selector }) => selector === "[data-ui='next'] .nx-mask-layer")
    expect(strip).toBeDefined()
    expect(zones).toBeDefined()
    // The zones draw over the cells, and both stay under the picture's own
    // overlays' reachability.
    expect(zIndexOf(own)).toBeGreaterThan(zIndexOf(strip!.body))
    expect(zIndexOf(own)).toBeLessThan(zIndexOf(zones!.body))
  })

  it('paints the cells in the instrument’s cool, see-through, and unscaled-smooth', () => {
    const cells = rule("[data-ui='next'] .nx-motion-cells")
    expect(cells).toMatch(/color:\s*var\(--color-cool\)/)
    expect(cells).toMatch(/opacity:\s*0?\.\d+/)
    expect(cells).toMatch(/image-rendering:\s*pixelated/)
    expect(rule("[data-ui='next'] .nx-motion-cells[hidden]")).toMatch(/display:\s*none/)
  })
})
