import type { AllSettings } from '../types'

/**
 * How object detection (ML) stands with motion detection — the one rule both
 * dashboard skins and the device's settings screen write by (issue #42;
 * `capture/MlMotionPolicy.kt` is this file's twin).
 *
 * The ML gate is a filter on motion: it rules on the episodes the motion
 * detector reports, and with motion detection off the detector reports none.
 * A gate left on over a stopped detector does nothing — no look, no alert —
 * while its switch still reads "on", which is how the settings came to
 * promise detection over a camera that was standing idle.
 *
 * The rule, in the two moves a hand can make:
 * - Object detection switched on, motion off: motion comes on with it, in
 *   the same write. The user asked for detection, and motion is what
 *   detection runs on.
 * - Motion switched off, object detection on: the object-detection
 *   preference stands — a pause does not withdraw it — and the settings say
 *   the gate is on but inactive, with the way to turn motion back on.
 *
 * Pure arithmetic over the two flags and no DOM: the skins word it.
 */

export interface MlMotionState {
  /** The object-detection switch as stored: the preference. */
  mlOn: boolean
  /** Whether the motion detector reports episodes. */
  motionOn: boolean
  /** The gate rules on motion: switched on, with motion to rule on. */
  active: boolean
  /** Switched on with nothing to rule on. */
  inactive: boolean
}

export function mlMotionState(mlOn: boolean, motionOn: boolean): MlMotionState {
  return { mlOn, motionOn, active: mlOn && motionOn, inactive: mlOn && !motionOn }
}

/**
 * The write that follows the object-detection switch being set to
 * [mlWanted], with motion detection as it stands. Only "on, over motion
 * off" carries a second flag; every other move writes the switch alone.
 */
export function mlSwitchPatch(mlWanted: boolean, motionOn: boolean): Partial<AllSettings['streaming']> {
  return mlWanted && !motionOn
    ? { mlDetectionEnabled: true, motionDetectionEnabled: true }
    : { mlDetectionEnabled: mlWanted }
}
