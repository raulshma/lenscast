// Fullscreen vertical-swipe adjustment (issue #45): pure geometry over the
// touch stream, the lib/doubleTap shape — the caller stamps every event and
// this module answers which adjustment a drag drives and where the drag
// puts it. The touch plumbing (when a drag may start, pan precedence,
// click suppression) lives in hooks/useZoomable; what a drag MEANS lives
// here, anchored at the touch-down value like a slider thumb: the value
// moves with the finger from where the gesture began, never incrementally
// (an incremental map would drift against the finger on every jitter).

import { clampGamma, clampVolume, GAMMA_MAX, GAMMA_MIN } from './previewAdjust'

/** Which adjustment a swipe drives: left half gamma, right half volume (issue #45). */
export type SwipeTarget = 'gamma' | 'volume'

/** Finger travel before a one-finger touch counts as a swipe rather than a tap-in-the-making. */
export const SWIPE_SLOP_PX = 10

/** The screen half a touch x falls in. The midline itself belongs to the right (volume). */
export function swipeTargetForX(x: number, width: number): SwipeTarget {
  return width > 0 && x < width / 2 ? 'gamma' : 'volume'
}

/**
 * The gamma a swipe puts the picture at: the start value plus the dragged
 * fraction of the stage height across the WHOLE gamma range — a full-height
 * swipe spans 0.50–2.00, up is higher gamma (brighter shadows), down lower.
 */
export function gammaForSwipe(startGamma: number, dyPx: number, heightPx: number): number {
  if (!(heightPx > 0)) return clampGamma(startGamma)
  return clampGamma(startGamma + (-dyPx / heightPx) * (GAMMA_MAX - GAMMA_MIN))
}

/** The volume a swipe puts the lane at: the same anchored map over 0–100%. */
export function volumeForSwipe(startVolume: number, dyPx: number, heightPx: number): number {
  if (!(heightPx > 0)) return clampVolume(startVolume)
  return clampVolume(startVolume - dyPx / heightPx)
}
