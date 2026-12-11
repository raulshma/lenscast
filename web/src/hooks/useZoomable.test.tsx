// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import { SYNTHETIC_DBLCLICK_GRACE_MS } from '../lib/doubleTap'
import { useZoomable } from './useZoomable'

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
  options: { enabled?: () => boolean; onDoubleTap?: () => void; now?: () => number } = {},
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

const wheel = (target: Element) => fire(target, new WheelEvent('wheel', { deltaY: -100, bubbles: true, cancelable: true }))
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
})
