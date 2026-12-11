import { describe, expect, it } from 'vitest'
import {
  DOUBLE_TAP_INTERVAL_MS,
  DOUBLE_TAP_MAX_PRESS_MS,
  DOUBLE_TAP_SLOP_PX,
  createTapWindow,
  doubleTapVerdict,
  type TapWindow,
} from './doubleTap'

// The tap window's truth table, in clock time — the same machine
// useZoomable drives from real touch events (its wiring is pinned in
// hooks/useZoomable.test.tsx).

/** A press at (x, y) at `at`, lifted in place `pressMs` later. */
function tap(w: TapWindow, x: number, y: number, at: number, pressMs = 80): boolean {
  w.start(x, y, at)
  return w.end(x, y, at + pressMs)
}

describe('createTapWindow — the pair', () => {
  it('two quick taps in place: only the second one reports a double tap', () => {
    const w = createTapWindow()
    expect(tap(w, 100, 200, 0)).toBe(false)
    expect(tap(w, 100, 200, 180)).toBe(true)
  })

  it('the second press may begin exactly at the interval after the first tap ended', () => {
    const w = createTapWindow()
    tap(w, 100, 200, 0, 80)
    expect(tap(w, 100, 200, 80 + DOUBLE_TAP_INTERVAL_MS)).toBe(true)
  })

  it('a slow second tap is no pair — and it opens the next one', () => {
    const w = createTapWindow()
    tap(w, 100, 200, 0, 80)
    const late = 80 + DOUBLE_TAP_INTERVAL_MS + 1
    expect(tap(w, 100, 200, late)).toBe(false)
    // It now waits for a pair of its own.
    expect(tap(w, 100, 200, late + 180)).toBe(true)
  })

  it('a completed pair is consumed: a third tap opens a new pair instead of chaining', () => {
    const w = createTapWindow()
    tap(w, 100, 200, 0)
    expect(tap(w, 100, 200, 180)).toBe(true)
    expect(tap(w, 100, 200, 360)).toBe(false)
    expect(tap(w, 100, 200, 540)).toBe(true)
  })

  it('the second tap may land within the slop of the first, but not beyond it', () => {
    const w = createTapWindow()
    const edge = DOUBLE_TAP_SLOP_PX
    tap(w, 100, 200, 0)
    expect(tap(w, 100 + edge, 200 + edge, 180)).toBe(false) // ~45px apart
    tap(w, 100, 200, 900)
    expect(tap(w, 100 + edge, 200, 1080)).toBe(true)
  })

  it('a finger wiggling inside the slop during a tap is still a tap', () => {
    const w = createTapWindow()
    tap(w, 100, 200, 0)
    w.start(100, 200, 180)
    expect(w.move(100 + DOUBLE_TAP_SLOP_PX, 200)).toBe(true)
    expect(w.end(130, 200, 260)).toBe(true)
  })
})

describe('createTapWindow — what is not a tap', () => {
  it('a press held past the long-press limit is no tap, and it breaks the pair', () => {
    const w = createTapWindow()
    tap(w, 100, 200, 0)
    expect(tap(w, 100, 200, 180, DOUBLE_TAP_MAX_PRESS_MS + 1)).toBe(false) // lifts at 431
    expect(tap(w, 100, 200, 500)).toBe(false)
    expect(tap(w, 100, 200, 680)).toBe(true)
  })

  it('a drag is no tap, and it breaks the pair', () => {
    const w = createTapWindow()
    tap(w, 100, 200, 0)
    w.start(100, 200, 180)
    expect(w.move(100 + DOUBLE_TAP_SLOP_PX + 1, 200)).toBe(false)
    // Drags back to where it began — a drag all the same.
    expect(w.move(100, 200)).toBe(false)
    expect(w.end(100, 200, 240)).toBe(false)
    expect(tap(w, 100, 200, 400)).toBe(false)
    expect(tap(w, 100, 200, 580)).toBe(true)
  })

  it('a move without a press in flight is inert', () => {
    const w = createTapWindow()
    expect(w.move(500, 500)).toBe(true)
    expect(tap(w, 100, 200, 0)).toBe(false)
    expect(tap(w, 100, 200, 180)).toBe(true)
  })

  it('cancel forgets the press in flight and the tap waiting for its pair', () => {
    const w = createTapWindow()
    tap(w, 100, 200, 0)
    w.start(100, 200, 180)
    w.cancel()
    expect(w.end(100, 200, 260)).toBe(false)
    // The tap before the cancel is gone too: this one starts over.
    expect(tap(w, 100, 200, 400)).toBe(false)
    expect(tap(w, 100, 200, 580)).toBe(true)
  })

  it('a press begun before a pinch is not judged when the leftover finger lifts', () => {
    const w = createTapWindow()
    w.start(100, 200, 0)
    // A second finger lands: the pinch cancels the window, and neither
    // finger's touchend completes anything.
    w.cancel()
    expect(w.end(100, 200, 300)).toBe(false)
    expect(w.end(140, 240, 320)).toBe(false)
    expect(tap(w, 100, 200, 1000)).toBe(false)
  })
})

describe('doubleTapVerdict', () => {
  it('a magnified picture is unwound before anything else happens', () => {
    expect(doubleTapVerdict(true, false)).toBe('reset-zoom')
    expect(doubleTapVerdict(true, true)).toBe('reset-zoom')
  })

  it('at the full frame the gesture is the full-screen toggle', () => {
    expect(doubleTapVerdict(false, false)).toBe('enter-fullscreen')
    expect(doubleTapVerdict(false, true)).toBe('exit-fullscreen')
  })
})
