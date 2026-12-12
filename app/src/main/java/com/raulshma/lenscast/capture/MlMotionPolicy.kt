package com.raulshma.lenscast.capture

/**
 * How object detection (ML) stands with motion detection — the one rule the
 * settings screen writes by, on the device and in the remote console alike
 * (issue #42; `web/src/lib/mlMotionPolicy.ts` is this file's twin, the
 * dashboard skins' rule).
 *
 * The gate is a filter on motion: it rules on the episodes the motion
 * detector reports ([DetectionCoordinator]'s `gateAppliesNow`), and with
 * motion detection off the detector reports none. A gate left on over a
 * stopped detector does nothing while its switch still reads "on" — how the
 * settings came to promise detection over a camera standing idle.
 *
 * The rule, in the two moves a hand can make:
 * - Object detection switched on, motion off: motion comes on with it. The
 *   user asked for detection, and motion is what detection runs on.
 * - Motion switched off, object detection on: the object-detection
 *   preference stands — a pause does not withdraw it — and the screen says
 *   the gate is on but inactive, with the way to turn motion back on.
 *
 * Pure like the rest of this package: the screen words it.
 */
object MlMotionPolicy {

    /** The gate rules on motion: switched on, with motion to rule on. */
    fun isActive(mlEnabled: Boolean, motionEnabled: Boolean): Boolean =
        mlEnabled && motionEnabled

    /**
     * Setting the object-detection switch to [mlWanted] brings motion on
     * with it — only "on, over motion off"; every other move writes the
     * switch alone.
     */
    fun bringsMotion(mlWanted: Boolean, motionEnabled: Boolean): Boolean =
        mlWanted && !motionEnabled
}
