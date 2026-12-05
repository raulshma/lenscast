import { createSignal } from 'solid-js'
import { zoneEditKindIs } from './maskEditStore'
import { motionZoneEditKind } from './zoneEditKind'

/**
 * Module-level store — the pipStore and maskEditStore pattern — for "the
 * motion overlay is up on the Live stage": what the detector sees right now,
 * its changed cells and the gate's boxes, drawn over the picture. The stage
 * bar's button turns it on from wherever the player sits; the stream host,
 * which owns the picture, reads it here instead of through props.
 *
 * Two hands ask for it. The user's switch stays until turned off. And a
 * motion-zone edit has it on its own, for as long as it runs: the cells are
 * what the zones are drawn against — whether the minimum area clears inside
 * them is the question that edit asks — so the editor needs no switch.
 */

const [requested, setRequested] = createSignal(false)

/** The user's own switch, from the stage bar; on from the click until the next one. */
export function motionOverlayRequested(): boolean {
  return requested()
}

export function setMotionOverlay(on: boolean): void {
  setRequested(on)
}

export function toggleMotionOverlay(): void {
  setRequested((on) => !on)
}

/** True while a motion-zone edit has the overlay on: for the edit's length, and no hand's doing. */
export function motionOverlayHeld(): boolean {
  return zoneEditKindIs(motionZoneEditKind)
}

/** True while the overlay is to be drawn: asked for, or a motion-zone edit under way. */
export function motionOverlayShown(): boolean {
  return requested() || motionOverlayHeld()
}

/** Reset the module singleton between tests. */
export function resetMotionOverlayStoreForTests(): void {
  setRequested(false)
}
