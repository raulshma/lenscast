// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import { SYNTHETIC_DBLCLICK_GRACE_MS } from '../lib/doubleTap'
import { useZoomable, type VerticalSwipeDrag } from './useZoomable'

// The zoom gesture lock (`enabled`): while another surface owns the picture
// — the masking-zone editor draws on it — every gesture handler returns
// before its preventDefault, so the wheel and a touch scroll the page as if
// the listeners were not there, and nothing pans or zooms. The option is
// read at event time, so flipping it is enough; absent, nothing changes (the
// classic shell's contract). jsdom lays nothing out, so the box's rect is
// the usual 0 × 0: the zoom math runs on it, which is all these need.
//
// The double tap (`onDoubleTap`, issue #40): the hook counts taps itself
// from the touch events it already handles (lib/doubleTap's window — its
// truth table is pinned in lib/doubleTap.test.ts) and fires on the second
// tap's touchend; the dblclick a browser synthesizes behind a touch double
// tap is ignored. The clock is the injected seam, so time is a variable here.

afterEach(() => cleanup())

type Zoom = ReturnType<typeof useZoomable>

/** A box wired to the hook exactly as the preview container is. */
function mountZoom(
  options: {
    enabled?: () => boolean
    onDoubleTap?: () => void
    now?: () => number
    onVerticalSwipe?: (drag: VerticalSwipeDrag) => void
    verticalSwipeEnabled?: () => boolean
  } = {},
) {
  let zoom!: Zoom
  const view = render(() => {
    zoom = useZoomable({ wheelZoomFactor: 0.1, ...options })
    return <div data-testid="box" ref={zoom.containerRef} />
  })
  const box = view.getByTestId('box') as HTMLElement
  // The pan clamp reads the box's client size, which jsdom never lays out:
  // at scale 1.1 a 200 × 100 box has 10px / 5px of travel per axis.
  Object.defineProperty(box, 'clientWidth', { value: 200, configurable: true })
  Object.defineProperty(box, 'clientHeight', { value: 100, configurable: true })
  return { zoom: () => zoom, box: () => box }
}

/** A cancelable event dispatched on the box; `defaultPrevented` is the observable. */
function fire<T extends Event>(target: Element, event: T): T {
  target.dispatchEvent(event)
  return event
}

const wheel = (target: Element) => wheelAt(target, 0, 0)
const wheelAt = (target: Element, clientX: number, clientY: number) =>
  fire(target, new WheelEvent('wheel', { deltaY: -100, clientX, clientY, bubbles: true, cancelable: true }))
const mouse = (target: Element, type: string, init: MouseEventInit = {}) =>
  fire(target, new MouseEvent(type, { button: 0, bubbles: true, cancelable: true, ...init }))

type Finger = [number, number]
const fingers = (list: Finger[]) => list.map(([clientX, clientY]) => ({ clientX, clientY }))

/** jsdom has no Touch constructor: a bare event carrying the two lists the hook reads. */
function touch(target: Element, type: string, active: Finger[], changed: Finger[] = active) {
  const event = new Event(type, { bubbles: true, cancelable: true }) as TouchEvent
  Object.defineProperty(event, 'touches', { value: fingers(active) })
  Object.defineProperty(event, 'changedTouches', { value: fingers(changed) })
  return fire(target, event)
}

describe('useZoomable gesture lock', () => {
  it('a locked wheel neither zooms nor prevents default', () => {
    const { zoom, box } = mountZoom({ enabled: () => false })
    const event = wheel(box())
    expect(zoom().scale()).toBe(1)
    expect(zoom().isZoomed()).toBe(false)
    expect(event.defaultPrevented).toBe(false)
  })

  it('the lock is read at event time: unlocking lets the same wheel zoom, re-locking makes it inert', () => {
    const [enabled, setEnabled] = createSignal(false)
    const { zoom, box } = mountZoom({ enabled })
    setEnabled(true)
    expect(wheel(box()).defaultPrevented).toBe(true)
    expect(zoom().scale()).toBeCloseTo(1.1, 12)
    // Re-locking does not touch the scale: the caller owns resetting it.
    setEnabled(false)
    const locked = wheel(box())
    expect(locked.defaultPrevented).toBe(false)
    expect(zoom().scale()).toBeCloseTo(1.1, 12)
  })

  it('a lock that falls mid-drag drops the pan: the drag stops, and after unlocking the pointer does not drag on', () => {
    const [enabled, setEnabled] = createSignal(true)
    const { zoom, box } = mountZoom({ enabled })
    wheel(box()) // zoomed in, so a drag pans
    mouse(box(), 'mousedown', { clientX: 10, clientY: 10 })
    mouse(box(), 'mousemove', { clientX: 15, clientY: 12 })
    expect(zoom().translateX()).toBe(5)
    expect(zoom().translateY()).toBe(2)

    // Locked mid-drag: the drag stops where it was and its events are left alone.
    setEnabled(false)
    expect(mouse(box(), 'mousemove', { clientX: 60, clientY: 50 }).defaultPrevented).toBe(false)
    mouse(box(), 'mouseup', { clientX: 60, clientY: 50 })
    expect(zoom().translateX()).toBe(5)
    expect(zoom().translateY()).toBe(2)

    // Unlocked again, the pointer moves with no button held: the press the
    // lock swallowed must not come back to life as a drag.
    setEnabled(true)
    mouse(box(), 'mousemove', { clientX: 0, clientY: 0 })
    expect(zoom().translateX()).toBe(5)
    expect(zoom().translateY()).toBe(2)

    // And a locked double-click is left to the browser too.
    setEnabled(false)
    expect(mouse(box(), 'dblclick').defaultPrevented).toBe(false)
    expect(zoom().scale()).toBeCloseTo(1.1, 12)
  })

  it('without the option the wheel zooms and prevents default, as it always has', () => {
    const { zoom, box } = mountZoom()
    expect(wheel(box()).defaultPrevented).toBe(true)
    expect(zoom().scale()).toBeCloseTo(1.1, 12)
    expect(zoom().isZoomed()).toBe(true)
  })
})

describe('useZoomable double tap', () => {
  const spot: Finger = [100, 100]

  /** A box with a counting handler and a clock the test moves by hand. */
  function mountTaps(extra: { enabled?: () => boolean } = {}) {
    let clock = 0
    const onDoubleTap = vi.fn()
    const mounted = mountZoom({ onDoubleTap, now: () => clock, ...extra })
    return { ...mounted, onDoubleTap, at: (now: number) => { clock = now } }
  }

  it('fires once, on the second tap — and not before its touchend', () => {
    const { box, onDoubleTap, at } = mountTaps()
    touch(box(), 'touchstart', [spot])
    at(80)
    touch(box(), 'touchend', [], [spot])
    at(180)
    touch(box(), 'touchstart', [spot])
    // Second tap down: the gesture is still one tap old.
    expect(onDoubleTap).not.toHaveBeenCalled()
    at(260)
    touch(box(), 'touchend', [], [spot])
    expect(onDoubleTap).toHaveBeenCalledTimes(1)
  })

  it('a slow second tap never fires', () => {
    const { box, onDoubleTap, at } = mountTaps()
    touch(box(), 'touchstart', [spot])
    at(80)
    touch(box(), 'touchend', [], [spot])
    at(80 + 301)
    touch(box(), 'touchstart', [spot])
    at(80 + 301 + 80)
    touch(box(), 'touchend', [], [spot])
    expect(onDoubleTap).not.toHaveBeenCalled()
  })

  it('the dblclick a browser synthesizes behind the double tap is swallowed', () => {
    const { box, onDoubleTap, at } = mountTaps()
    touch(box(), 'touchstart', [spot])
    at(80)
    touch(box(), 'touchend', [], [spot])
    at(180)
    touch(box(), 'touchstart', [spot])
    at(260)
    touch(box(), 'touchend', [], [spot])
    // The browser re-reports the same gesture, up to a click delay later.
    at(260 + SYNTHETIC_DBLCLICK_GRACE_MS)
    mouse(box(), 'dblclick')
    expect(onDoubleTap).toHaveBeenCalledTimes(1)
  })

  it('once the grace has passed, a double-click is the gesture again', () => {
    const { box, onDoubleTap, at } = mountTaps()
    touch(box(), 'touchstart', [spot])
    at(80)
    touch(box(), 'touchend', [], [spot])
    at(180)
    touch(box(), 'touchstart', [spot])
    at(260)
    touch(box(), 'touchend', [], [spot])
    at(260 + SYNTHETIC_DBLCLICK_GRACE_MS + 1)
    mouse(box(), 'dblclick')
    expect(onDoubleTap).toHaveBeenCalledTimes(2)
  })

  it('a mouse double-click fires the handler instead of zooming', () => {
    const { zoom, box, onDoubleTap } = mountTaps()
    mouse(box(), 'dblclick', { clientX: 100, clientY: 50 })
    expect(onDoubleTap).toHaveBeenCalledTimes(1)
    expect(zoom().scale()).toBe(1)
  })

  it('without the handler a double tap is inert and the double-click zooms, as it always did', () => {
    const { zoom, box } = mountZoom()
    touch(box(), 'touchstart', [spot])
    touch(box(), 'touchend', [], [spot])
    touch(box(), 'touchstart', [spot])
    touch(box(), 'touchend', [], [spot])
    expect(zoom().scale()).toBe(1)
    mouse(box(), 'dblclick', { clientX: 100, clientY: 50 })
    expect(zoom().scale()).toBe(2.5)
  })

  it('a drag is no tap', () => {
    const { box, onDoubleTap } = mountTaps()
    touch(box(), 'touchstart', [spot])
    touch(box(), 'touchend', [], [spot])
    touch(box(), 'touchstart', [spot])
    touch(box(), 'touchmove', [[100, 180]])
    touch(box(), 'touchend', [], [[100, 180]])
    expect(onDoubleTap).not.toHaveBeenCalled()
  })

  it('a pinch is no tap pair: the second finger cancels the window', () => {
    const { box, onDoubleTap } = mountTaps()
    touch(box(), 'touchstart', [spot])
    touch(box(), 'touchend', [], [spot])
    touch(box(), 'touchstart', [spot])
    touch(box(), 'touchstart', [spot, [160, 100]])
    touch(box(), 'touchend', [spot], [[160, 100]])
    touch(box(), 'touchend', [], [spot])
    expect(onDoubleTap).not.toHaveBeenCalled()
  })

  it('on a zoomed picture a still finger is a tap and a pan is not', () => {
    const { zoom, box, onDoubleTap } = mountTaps()
    wheel(box()) // zoomed in: a one-finger touch pans
    touch(box(), 'touchstart', [spot])
    touch(box(), 'touchend', [], [spot])
    touch(box(), 'touchstart', [spot])
    touch(box(), 'touchend', [], [spot])
    expect(onDoubleTap).toHaveBeenCalledTimes(1)

    touch(box(), 'touchstart', [spot])
    touch(box(), 'touchmove', [[100, 160]])
    expect(zoom().translateY()).not.toBe(0) // the pan ran
    touch(box(), 'touchend', [], [[100, 160]])
    touch(box(), 'touchstart', [[100, 160]])
    touch(box(), 'touchend', [], [[100, 160]])
    expect(onDoubleTap).toHaveBeenCalledTimes(1)
  })

  it('a locked picture never counts a tap', () => {
    const { box, onDoubleTap } = mountTaps({ enabled: () => false })
    touch(box(), 'touchstart', [spot])
    touch(box(), 'touchend', [], [spot])
    touch(box(), 'touchstart', [spot])
    touch(box(), 'touchend', [], [spot])
    expect(onDoubleTap).not.toHaveBeenCalled()
  })

  it('only the touchend that fires the gesture cancels its click — an ordinary tap still clicks', () => {
    // The operator deck's single tap focuses the camera there; the click
    // behind the second tap of the gesture would focus it a second time.
    const { box, onDoubleTap } = mountTaps()
    touch(box(), 'touchstart', [spot])
    expect(touch(box(), 'touchend', [], [spot]).defaultPrevented).toBe(false)
    touch(box(), 'touchstart', [spot])
    expect(touch(box(), 'touchend', [], [spot]).defaultPrevented).toBe(true)
    expect(onDoubleTap).toHaveBeenCalledTimes(1)
  })

  it('a slow pair is two taps — both of them keep their click', () => {
    const { box, onDoubleTap, at } = mountTaps()
    touch(box(), 'touchstart', [spot])
    touch(box(), 'touchend', [], [spot])
    at(400)
    touch(box(), 'touchstart', [spot])
    expect(touch(box(), 'touchend', [], [spot]).defaultPrevented).toBe(false)
    expect(onDoubleTap).not.toHaveBeenCalled()
  })
})

// The picture's gestures belong to the picture (issue #41): the container
// carries overlays — a camera strip, the stats panel, the full-screen exit —
// and what lands on one of them is that control's business. A tap pair or a
// double-click on an overlay is neither counted nor zoomed; the container's
// own ground is still picture.
describe('the gesture belongs to the picture', () => {
  const spot: Finger = [100, 100]

  /** A box built as the preview is: the picture in its zoomable wrapper, a control riding above it. */
  function mountWithOverlay(handler: boolean) {
    let clock = 0
    const onDoubleTap = vi.fn()
    const mounted = mountZoom(handler ? { onDoubleTap, now: () => clock } : {})
    mounted.box().innerHTML = '<div class="zoomable-content"><img class="pic" /></div><div class="cam-strip"><button class="cam">1</button></div>'
    return {
      ...mounted,
      onDoubleTap,
      at: (now: number) => { clock = now },
      pic: () => mounted.box().querySelector('.pic')!,
      control: () => mounted.box().querySelector('.cam')!,
    }
  }

  it('the picture, inside its wrapper, is the picture', () => {
    const { pic, onDoubleTap, at } = mountWithOverlay(true)
    touch(pic(), 'touchstart', [spot])
    touch(pic(), 'touchend', [], [spot])
    touch(pic(), 'touchstart', [spot])
    touch(pic(), 'touchend', [], [spot])
    expect(onDoubleTap).toHaveBeenCalledTimes(1)
    at(SYNTHETIC_DBLCLICK_GRACE_MS + 1)
    mouse(pic(), 'dblclick', { clientX: 100, clientY: 50 })
    expect(onDoubleTap).toHaveBeenCalledTimes(2)
  })

  it('a double tap on a control riding above the picture belongs to the control', () => {
    const { control, onDoubleTap } = mountWithOverlay(true)
    touch(control(), 'touchstart', [spot])
    expect(touch(control(), 'touchend', [], [spot]).defaultPrevented).toBe(false)
    touch(control(), 'touchstart', [spot])
    expect(touch(control(), 'touchend', [], [spot]).defaultPrevented).toBe(false)
    expect(onDoubleTap).not.toHaveBeenCalled()
  })

  it('a tap on a control breaks a pair in the making', () => {
    const { pic, control, onDoubleTap } = mountWithOverlay(true)
    touch(pic(), 'touchstart', [spot])
    touch(pic(), 'touchend', [], [spot])
    touch(control(), 'touchstart', [spot])
    touch(control(), 'touchend', [], [spot])
    touch(pic(), 'touchstart', [spot])
    touch(pic(), 'touchend', [], [spot])
    expect(onDoubleTap).not.toHaveBeenCalled()
  })

  it('a double-click on a control neither fires the gesture nor zooms — and is left to the control', () => {
    const withHandler = mountWithOverlay(true)
    const event = mouse(withHandler.control(), 'dblclick', { clientX: 100, clientY: 50 })
    expect(event.defaultPrevented).toBe(false)
    expect(withHandler.onDoubleTap).not.toHaveBeenCalled()
    cleanup()

    // A double-click on the picture in the same breath is a gesture: it was
    // the target that kept the one above out.
    const onPicture = mountWithOverlay(true)
    mouse(onPicture.pic(), 'dblclick', { clientX: 100, clientY: 50 })
    expect(onPicture.onDoubleTap).toHaveBeenCalledTimes(1)
    cleanup()

    const { zoom, control } = mountWithOverlay(false)
    expect(mouse(control(), 'dblclick', { clientX: 100, clientY: 50 }).defaultPrevented).toBe(false)
    expect(zoom().scale()).toBe(1)
  })
})

// The fullscreen vertical swipe (issue #45): a one-finger vertical drag at
// scale 1 reports anchored drags (lib/previewSwipe owns the map); a zoomed
// picture's drag stays the pan, a horizontal drag is nothing, and a landed
// swipe takes its click with it. The box is laid out 200 × 100 so the left /
// right halves and the height are real numbers.
describe('useZoomable vertical swipe', () => {
  function mountSwipe(extra: { verticalSwipeEnabled?: () => boolean } = {}) {
    const onVerticalSwipe = vi.fn()
    const mounted = mountZoom({ onVerticalSwipe, ...extra })
    mounted.box().getBoundingClientRect = () => ({ left: 0, top: 0, width: 200, height: 100 }) as DOMRect
    return { ...mounted, onVerticalSwipe }
  }

  it('a left-half upward drag reports gamma moves anchored at touch-down, then one end', () => {
    const { box, onVerticalSwipe } = mountSwipe()
    touch(box(), 'touchstart', [[50, 90]])
    const move = touch(box(), 'touchmove', [[50, 40]])
    expect(move.defaultPrevented).toBe(true)
    expect(onVerticalSwipe).toHaveBeenCalledWith({ id: 1, target: 'gamma', dyPx: -50, heightPx: 100, phase: 'move' })
    touch(box(), 'touchmove', [[50, 20]])
    expect(onVerticalSwipe).toHaveBeenLastCalledWith({ id: 1, target: 'gamma', dyPx: -70, heightPx: 100, phase: 'move' })
    const end = touch(box(), 'touchend', [], [[50, 20]])
    expect(onVerticalSwipe).toHaveBeenLastCalledWith({ id: 1, target: 'gamma', dyPx: -70, heightPx: 100, phase: 'end' })
    // The lift's click is cancelled: no tap-to-focus behind an adjustment.
    expect(end.defaultPrevented).toBe(true)
  })

  it('the right half is volume, and the next swipe mints a fresh id', () => {
    const { box, onVerticalSwipe } = mountSwipe()
    touch(box(), 'touchstart', [[150, 90]])
    touch(box(), 'touchmove', [[150, 60]])
    expect(onVerticalSwipe).toHaveBeenCalledWith(expect.objectContaining({ id: 1, target: 'volume' }))
    touch(box(), 'touchend', [], [[150, 60]])
    touch(box(), 'touchstart', [[150, 50]])
    touch(box(), 'touchmove', [[150, 80]])
    expect(onVerticalSwipe).toHaveBeenLastCalledWith(expect.objectContaining({ id: 2, target: 'volume', dyPx: 30 }))
    touch(box(), 'touchend', [], [[150, 80]])
  })

  it('travel inside the slop, or horizontal-dominant, never activates', () => {
    const { box, onVerticalSwipe } = mountSwipe()
    touch(box(), 'touchstart', [[50, 90]])
    expect(touch(box(), 'touchmove', [[50, 85]]).defaultPrevented).toBe(false)
    expect(touch(box(), 'touchmove', [[110, 40]]).defaultPrevented).toBe(false)
    expect(onVerticalSwipe).not.toHaveBeenCalled()
    touch(box(), 'touchend', [], [[110, 40]])
  })

  it('a zoomed picture pans — the swipe stands down', () => {
    const { zoom, box, onVerticalSwipe } = mountSwipe()
    wheel(box())
    expect(zoom().isZoomed()).toBe(true)
    touch(box(), 'touchstart', [[50, 90]])
    touch(box(), 'touchmove', [[50, 40]])
    expect(zoom().translateY()).not.toBe(0)
    expect(onVerticalSwipe).not.toHaveBeenCalled()
    touch(box(), 'touchend', [], [[50, 40]])
  })

  it('the gate stands the swipe down completely (the dashboard, not fullscreen)', () => {
    const { box, onVerticalSwipe } = mountSwipe({ verticalSwipeEnabled: () => false })
    touch(box(), 'touchstart', [[50, 90]])
    expect(touch(box(), 'touchmove', [[50, 40]]).defaultPrevented).toBe(false)
    expect(onVerticalSwipe).not.toHaveBeenCalled()
    touch(box(), 'touchend', [], [[50, 40]])
  })

  it('a pinch mid-swipe ends the swipe and cancels the pair', () => {
    const { box, onVerticalSwipe } = mountSwipe()
    touch(box(), 'touchstart', [[50, 90]])
    touch(box(), 'touchmove', [[50, 40]])
    touch(box(), 'touchstart', [[50, 40], [120, 40]])
    expect(onVerticalSwipe).toHaveBeenLastCalledWith(expect.objectContaining({ phase: 'end' }))
    touch(box(), 'touchend', [], [[50, 40]])
  })
})

// The anchor (issue #41): a picture point sits `p` from the box's center and
// lands at `s·p + t` on screen — the convention zoomTransform spells and
// every gesture here is solved for. So "the point under the cursor stays
// there" is one line of arithmetic per gesture, and a pan spelled inside the
// scale, or an anchor with its sign flipped, cannot hide behind it.
describe('useZoomable keeps its anchor', () => {
  /** A box laid out at (100, 50), 200 × 100: its center is the page point (200, 100). */
  function mountLaidOut() {
    const mounted = mountZoom()
    mounted.box().getBoundingClientRect = () => ({ left: 100, top: 50, width: 200, height: 100 }) as DOMRect
    return mounted
  }
  /** Where picture point `p` lands on screen, relative to the box's center. */
  const landsAt = (zoom: Zoom, point: number) => zoom.scale() * point + zoom.translateX()

  it('the transform spells the pan outside the scale', () => {
    const { zoom, box } = mountLaidOut()
    expect(zoom().transform()).toBe('translate(0px, 0px) scale(1)')
    wheelAt(box(), 150, 100)
    const parts = /^translate\((.+)px, (.+)px\) scale\((.+)\)$/.exec(zoom().transform())
    expect(parts, zoom().transform()).not.toBeNull()
    const [, tx, ty, s] = parts!.map(Number)
    expect(s).toBeCloseTo(1.1, 12)
    expect(tx).toBeCloseTo(5, 9)
    expect(ty).toBe(0)
  })

  it('the wheel keeps the point under the cursor there, tick after tick', () => {
    const { zoom, box } = mountLaidOut()
    // A quarter of the way in from the left edge: picture point −50.
    const under = -50
    for (let tick = 1; tick <= 6; tick++) {
      wheelAt(box(), 150, 100)
      expect(landsAt(zoom(), under), `tick ${tick}`).toBeCloseTo(under, 9)
    }
    expect(zoom().scale()).toBeGreaterThan(1.5)
  })

  it('a double-click magnifies about the clicked point — not the mirrored one across the center', () => {
    const { zoom, box } = mountLaidOut()
    mouse(box(), 'dblclick', { clientX: 150, clientY: 75 })
    expect(zoom().scale()).toBe(2.5)
    // (150, 75) is (−50, −25) from the center, and stays exactly there.
    expect(zoom().translateX()).toBe(75)
    expect(zoom().translateY()).toBe(37.5)
    expect(landsAt(zoom(), -50)).toBeCloseTo(-50, 9)
    expect(zoom().scale() * -25 + zoom().translateY()).toBeCloseTo(-25, 9)
  })

  it('a double-click on the very corner keeps its point too — the anchor never needs the clamp', () => {
    const { zoom, box } = mountLaidOut()
    // The top-left corner itself: (−100, −50) from the center.
    mouse(box(), 'dblclick', { clientX: 100, clientY: 50 })
    expect(zoom().translateX()).toBe(150)
    expect(zoom().translateY()).toBe(75)
    expect(landsAt(zoom(), -100)).toBeCloseTo(-100, 9)
    expect(zoom().scale() * -50 + zoom().translateY()).toBeCloseTo(-50, 9)
  })
})
