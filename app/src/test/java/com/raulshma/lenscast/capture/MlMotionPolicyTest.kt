package com.raulshma.lenscast.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MlMotionPolicyTest {

    @Test
    fun `the gate is active only with both switches on`() {
        assertFalse(MlMotionPolicy.isActive(mlEnabled = false, motionEnabled = false))
        assertFalse(MlMotionPolicy.isActive(mlEnabled = true, motionEnabled = false))
        assertFalse(MlMotionPolicy.isActive(mlEnabled = false, motionEnabled = true))
        assertTrue(MlMotionPolicy.isActive(mlEnabled = true, motionEnabled = true))
    }

    @Test
    fun `switching object detection on brings motion on only while motion is off`() {
        assertTrue(MlMotionPolicy.bringsMotion(mlWanted = true, motionEnabled = false))
        assertFalse(MlMotionPolicy.bringsMotion(mlWanted = true, motionEnabled = true))
    }

    @Test
    fun `switching object detection off never touches motion`() {
        assertFalse(MlMotionPolicy.bringsMotion(mlWanted = false, motionEnabled = false))
        assertFalse(MlMotionPolicy.bringsMotion(mlWanted = false, motionEnabled = true))
    }
}
