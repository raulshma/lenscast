// Double-tap recognition for the picture (issue #40 — the viewer's deck
// toggles full screen with it, the gesture a phone reaches for). A browser
// cannot simply be asked: `dblclick` from touch is a synthesis, and whether
// and when it happens is the engine's business — it depends on the page's
// viewport setup and on anything listening for it. So the stage counts the
// taps itself, off the touch events it already handles, and fires on the
// second tap's touchend — inside that tap's user activation, the window
// `requestFullscreen` is allowed in. Pure state machine: no DOM and no
// clock of its own (the caller stamps every event), so the truth table is
// pinned here instead of argued over on devices.

/** The second press must begin this soon after the first tap ends (a platform norm — Android's own double-tap timeout is 300 ms). */
export const DOUBLE_TAP_INTERVAL_MS = 300
/** Both taps land within this distance of each other: a finger's wiggle is a tap, a drag is not. */
export const DOUBLE_TAP_SLOP_PX = 32
/** A press held longer than this is a long press — never half of a double tap. */
export const DOUBLE_TAP_MAX_PRESS_MS = 250
/**
 * A `dblclick` arriving this soon after a touch double tap is the browser
 * re-reporting that same gesture: it is ignored, the gesture already fired.
 */
export const SYNTHETIC_DBLCLICK_GRACE_MS = 700

export interface TapWindow {
  /** A press began at (x, y). */
  start(x: number, y: number, now: number): void
  /** The press is at (x, y): false once it has left the slop — a drag, not a tap. */
  move(x: number, y: number): boolean
  /** Forgets the press in flight and the tap waiting for its pair. */
  cancel(): void
  /** The press ended at (x, y): true exactly when it completes a double tap. */
  end(x: number, y: number, now: number): boolean
}

interface Tap {
  x: number
  y: number
  /** When the tap ended (the one waiting for its pair) or when the press began (the one in flight). */
  t: number
}

function apart(tap: Tap, x: number, y: number): boolean {
  return Math.hypot(tap.x - x, tap.y - y) > DOUBLE_TAP_SLOP_PX
}

export function createTapWindow(): TapWindow {
  let first: Tap | null = null // the tap waiting for its pair
  let press: Tap | null = null // the press in flight
  let moved = false // the press left the slop: a drag

  return {
    start(x, y, now) {
      press = { x, y, t: now }
      moved = false
    },
    move(x, y) {
      if (press && apart(press, x, y)) moved = true
      return !moved
    },
    cancel() {
      first = null
      press = null
      moved = false
    },
    end(x, y, now) {
      const held = press
      press = null
      // Nothing pressed (a finger left over from a pinch) — nothing to judge.
      if (!held) return false
      // A drag or a long press is no tap — and it breaks the pair, so the
      // next tap starts over instead of closing a window a drag held open.
      if (moved || now - held.t > DOUBLE_TAP_MAX_PRESS_MS) {
        first = null
        return false
      }
      if (first && held.t - first.t <= DOUBLE_TAP_INTERVAL_MS && !apart(first, held.x, held.y)) {
        // The pair is complete and consumed: a third tap opens a new one.
        first = null
        return true
      }
      first = { x, y, t: now }
      return false
    },
  }
}

/**
 * What a double tap on the monitoring deck does. Zoom is unwound first: a
 * magnified picture comes back to the full frame before the frame around
 * it changes, and the next double tap goes full screen.
 */
export type DoubleTapVerdict = 'reset-zoom' | 'enter-fullscreen' | 'exit-fullscreen'

export function doubleTapVerdict(isZoomed: boolean, fullscreenActive: boolean): DoubleTapVerdict {
  if (isZoomed) return 'reset-zoom'
  return fullscreenActive ? 'exit-fullscreen' : 'enter-fullscreen'
}
