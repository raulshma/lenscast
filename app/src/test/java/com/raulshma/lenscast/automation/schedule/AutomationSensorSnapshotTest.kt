package com.raulshma.lenscast.automation.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * [AutomationSensorSnapshot.fromCalendar]: the wall-clock triple derived
 * from the calendar plus every sensor input landed on its own field —
 * the assembly `AutomationConditionPolicy` reads (its verdicts are pinned
 * separately by AutomationConditionPolicyTest, over hand-built snapshots,
 * so they never executed this derivation).
 *
 * The eight boolean sensor slots carry pairwise-distinct truth patterns
 * across the four vectors —
 *   charging 1010 · powerSave 1100 · wifiConnected 1001 ·
 *   streamingActive 0110 · torchOn 0101 · recordingActive 0011 ·
 *   thermalNormal 1110 · motionDetectionEnabled 0001
 * — and battery/viewer/illuminance carry distinct values from each other,
 * so any sensor source swap (wifiConnected = streamingActive,
 * torchOn = recordingActive, …) changes an expected field in at least one
 * vector. Each vector also uses a different calendar instant (a Monday,
 * a Sunday, a leap-day Thursday), pinning minuteOfDay/epochDay/isoDayIndex
 * against literals — in UTC, so the literals are timezone-independent.
 */
class AutomationSensorSnapshotTest {

    private fun utcCalendar(
        year: Int,
        month: Int,
        day: Int,
        hourOfDay: Int,
        minute: Int,
    ): Calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        clear()
        set(Calendar.YEAR, year)
        set(Calendar.MONTH, month)
        set(Calendar.DAY_OF_MONTH, day)
        set(Calendar.HOUR_OF_DAY, hourOfDay)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }

    /** Every snapshot field asserted by name — a source swap names its field here. */
    private fun assertSnapshot(expected: AutomationSensorSnapshot, actual: AutomationSensorSnapshot) {
        assertEquals("minuteOfDay", expected.minuteOfDay, actual.minuteOfDay)
        assertEquals("epochDay", expected.epochDay, actual.epochDay)
        assertEquals("isoDayIndex", expected.isoDayIndex, actual.isoDayIndex)
        assertEquals("charging", expected.charging, actual.charging)
        assertEquals("batteryLevel", expected.batteryLevel, actual.batteryLevel)
        assertEquals("powerSave", expected.powerSave, actual.powerSave)
        assertEquals("wifiConnected", expected.wifiConnected, actual.wifiConnected)
        assertEquals("streamingActive", expected.streamingActive, actual.streamingActive)
        assertEquals("viewerCount", expected.viewerCount, actual.viewerCount)
        assertEquals("torchOn", expected.torchOn, actual.torchOn)
        assertEquals("recordingActive", expected.recordingActive, actual.recordingActive)
        assertEquals("thermalNormal", expected.thermalNormal, actual.thermalNormal)
        assertEquals("motionDetectionEnabled", expected.motionDetectionEnabled, actual.motionDetectionEnabled)
        assertEquals("illuminanceLux", expected.illuminanceLux, actual.illuminanceLux)
        assertEquals(expected, actual)
    }

    @Test
    fun `every calendar vector lands the wall-clock triple and each sensor on its own field`() {
        // Monday 2026-01-05, 12:30 UTC.
        assertSnapshot(
            AutomationSensorSnapshot(
                minuteOfDay = 750, epochDay = 20458L, isoDayIndex = 0,
                charging = true, batteryLevel = 37, powerSave = true,
                wifiConnected = true, streamingActive = false, viewerCount = 7,
                torchOn = false, recordingActive = false, thermalNormal = true,
                motionDetectionEnabled = false, illuminanceLux = 1234,
            ),
            AutomationSensorSnapshot.fromCalendar(
                calendar = utcCalendar(2026, Calendar.JANUARY, 5, 12, 30),
                charging = true, batteryLevel = 37, powerSave = true,
                wifiConnected = true, streamingActive = false, viewerCount = 7,
                torchOn = false, recordingActive = false, thermalNormal = true,
                motionDetectionEnabled = false, illuminanceLux = 1234,
            ),
        )

        // Tuesday 2026-01-06, 00:05 UTC — just past midnight.
        assertSnapshot(
            AutomationSensorSnapshot(
                minuteOfDay = 5, epochDay = 20459L, isoDayIndex = 1,
                charging = false, batteryLevel = 91, powerSave = true,
                wifiConnected = false, streamingActive = true, viewerCount = 2,
                torchOn = true, recordingActive = false, thermalNormal = true,
                motionDetectionEnabled = false, illuminanceLux = 45,
            ),
            AutomationSensorSnapshot.fromCalendar(
                calendar = utcCalendar(2026, Calendar.JANUARY, 6, 0, 5),
                charging = false, batteryLevel = 91, powerSave = true,
                wifiConnected = false, streamingActive = true, viewerCount = 2,
                torchOn = true, recordingActive = false, thermalNormal = true,
                motionDetectionEnabled = false, illuminanceLux = 45,
            ),
        )

        // Sunday 2026-01-04, 23:59 UTC — last minute of the ISO week; the
        // unknown battery/illuminance read as null, never a guessed number.
        assertSnapshot(
            AutomationSensorSnapshot(
                minuteOfDay = 1439, epochDay = 20457L, isoDayIndex = 6,
                charging = true, batteryLevel = null, powerSave = false,
                wifiConnected = false, streamingActive = true, viewerCount = 0,
                torchOn = false, recordingActive = true, thermalNormal = true,
                motionDetectionEnabled = false, illuminanceLux = null,
            ),
            AutomationSensorSnapshot.fromCalendar(
                calendar = utcCalendar(2026, Calendar.JANUARY, 4, 23, 59),
                charging = true, batteryLevel = null, powerSave = false,
                wifiConnected = false, streamingActive = true, viewerCount = 0,
                torchOn = false, recordingActive = true, thermalNormal = true,
                motionDetectionEnabled = false, illuminanceLux = null,
            ),
        )

        // Thursday 2024-02-29 (leap day), 08:15 UTC.
        assertSnapshot(
            AutomationSensorSnapshot(
                minuteOfDay = 495, epochDay = 19782L, isoDayIndex = 3,
                charging = false, batteryLevel = 12, powerSave = false,
                wifiConnected = true, streamingActive = false, viewerCount = 19,
                torchOn = true, recordingActive = true, thermalNormal = false,
                motionDetectionEnabled = true, illuminanceLux = 864,
            ),
            AutomationSensorSnapshot.fromCalendar(
                calendar = utcCalendar(2024, Calendar.FEBRUARY, 29, 8, 15),
                charging = false, batteryLevel = 12, powerSave = false,
                wifiConnected = true, streamingActive = false, viewerCount = 19,
                torchOn = true, recordingActive = true, thermalNormal = false,
                motionDetectionEnabled = true, illuminanceLux = 864,
            ),
        )
    }

    @Test
    fun `omitted illuminance defaults to unknown`() {
        val snapshot = AutomationSensorSnapshot.fromCalendar(
            calendar = utcCalendar(2026, Calendar.JANUARY, 5, 12, 30),
            charging = false, batteryLevel = 50, powerSave = false,
            wifiConnected = false, streamingActive = false, viewerCount = 0,
            torchOn = false, recordingActive = false, thermalNormal = true,
            motionDetectionEnabled = false,
        )
        assertNull(snapshot.illuminanceLux)
        assertEquals(750, snapshot.minuteOfDay)
    }
}
