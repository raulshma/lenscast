package com.raulshma.lenscast.automation

import com.raulshma.lenscast.automation.schedule.AutomationSensorSnapshot
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.camera.LightSensorMonitor
import com.raulshma.lenscast.capture.RecordingController
import com.raulshma.lenscast.core.ConnectivityMonitor
import com.raulshma.lenscast.core.PowerManager
import com.raulshma.lenscast.core.ThermalMonitor
import com.raulshma.lenscast.core.ThermalState
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.streaming.StreamingManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The production [AutomationSnapshotProvider] assembly (in
 * AutomationEventWiring.kt) over mockk collaborators — the same stance as
 * StatusWebHandlerTest: every collaborator property/function the provider
 * reads is stubbed to a test-held [MutableStateFlow] (or a backed holder
 * for the two function reads, `isChargingNow()`/`isTorchOn()`), so each
 * snapshot() call re-reads the current stubbed world.
 *
 * `fromCalendar` itself is pinned by AutomationSensorSnapshotTest; here the
 * wall-clock triple is NOT asserted exactly (the provider stamps
 * `Calendar.getInstance()` and the scheduler re-stamps it at evaluation —
 * only its sanity ranges are checked), because what this suite pins is
 * which live source feeds each sensor field.
 *
 * No source swap can hide: the eight boolean sensor slots carry
 * pairwise-distinct truth patterns across the four vectors —
 *   charging 1010 · powerSave 1100 · wifiConnected 1001 ·
 *   streamingActive 0110 · torchOn 0101 · recordingActive 0011 ·
 *   thermalNormal 1110 · motionDetectionEnabled 0001
 * — and battery/viewer/illuminance carry distinct values from each other,
 * so e.g. wifiConnected fed from the streaming flow, or torchOn from the
 * recording flow, changes an expected field in at least one vector. The
 * thermal slot additionally walks every [ThermalState]: only NORMAL reads
 * thermalNormal (the LIGHT vector in the table already separates
 * `== NORMAL` from `!= SEVERE`).
 */
class AutomationSnapshotProviderTest {

    private val chargingNow = MutableStateFlow(false)
    private val batteryLevelFlow = MutableStateFlow<Int?>(null)
    private val powerSaveFlow = MutableStateFlow(false)
    private val wifiConnectedFlow = MutableStateFlow(false)
    private val thermalStateFlow = MutableStateFlow(ThermalState.NORMAL)
    private val streamingFlow = MutableStateFlow(false)
    private val clientCountFlow = MutableStateFlow(0)
    private val torchOnNow = MutableStateFlow(false)
    private val recordingFlow = MutableStateFlow(false)
    private val motionDetectionFlow = MutableStateFlow(false)
    private val illuminanceFlow = MutableStateFlow<Int?>(null)

    private val powerManager: PowerManager = mockk<PowerManager>(relaxed = true).also { stub ->
        every { stub.isChargingNow() } answers { chargingNow.value }
        every { stub.batteryLevel } returns batteryLevelFlow
        every { stub.isPowerSaveMode } returns powerSaveFlow
    }
    private val connectivityMonitor: ConnectivityMonitor =
        mockk<ConnectivityMonitor>(relaxed = true).also { stub ->
            every { stub.isWifiConnected } returns wifiConnectedFlow
        }
    private val thermalMonitor: ThermalMonitor = mockk<ThermalMonitor>(relaxed = true).also { stub ->
        every { stub.thermalState } returns thermalStateFlow
    }
    private val streamingManager: StreamingManager = mockk<StreamingManager>(relaxed = true).also { stub ->
        every { stub.isStreaming } returns streamingFlow
        every { stub.clientCount } returns clientCountFlow
    }
    private val cameraService: CameraService = mockk<CameraService>(relaxed = true).also { stub ->
        every { stub.isTorchOn() } answers { torchOnNow.value }
    }
    private val recordingController: RecordingController =
        mockk<RecordingController>(relaxed = true).also { stub ->
            every { stub.isRecording } returns recordingFlow
        }
    private val settingsDataStore: SettingsDataStore = mockk<SettingsDataStore>(relaxed = true).also { stub ->
        every { stub.motionDetectionEnabled } returns motionDetectionFlow
    }
    private val lightSensorMonitor: LightSensorMonitor =
        mockk<LightSensorMonitor>(relaxed = true).also { stub ->
            every { stub.illuminanceLux } returns illuminanceFlow
        }

    private fun provider() = AutomationSnapshotProvider(
        powerManager = powerManager,
        connectivityMonitor = connectivityMonitor,
        thermalMonitor = thermalMonitor,
        streamingManager = streamingManager,
        cameraService = cameraService,
        recordingController = recordingController,
        settingsDataStore = settingsDataStore,
        lightSensorMonitor = lightSensorMonitor,
    )

    private data class Input(
        val charging: Boolean,
        val batteryLevel: Int?,
        val powerSave: Boolean,
        val wifiConnected: Boolean,
        val streamingActive: Boolean,
        val viewerCount: Int,
        val torchOn: Boolean,
        val recordingActive: Boolean,
        val thermalState: ThermalState,
        val motionDetectionEnabled: Boolean,
        val illuminanceLux: Int?,
    )

    private fun set(input: Input) {
        chargingNow.value = input.charging
        batteryLevelFlow.value = input.batteryLevel
        powerSaveFlow.value = input.powerSave
        wifiConnectedFlow.value = input.wifiConnected
        streamingFlow.value = input.streamingActive
        clientCountFlow.value = input.viewerCount
        torchOnNow.value = input.torchOn
        recordingFlow.value = input.recordingActive
        thermalStateFlow.value = input.thermalState
        motionDetectionFlow.value = input.motionDetectionEnabled
        illuminanceFlow.value = input.illuminanceLux
    }

    /** Every sensor field asserted by name; the wall-clock triple only range-checked. */
    private fun assertSensors(input: Input, actual: AutomationSensorSnapshot) {
        assertEquals("charging", input.charging, actual.charging)
        assertEquals("batteryLevel", input.batteryLevel, actual.batteryLevel)
        assertEquals("powerSave", input.powerSave, actual.powerSave)
        assertEquals("wifiConnected", input.wifiConnected, actual.wifiConnected)
        assertEquals("streamingActive", input.streamingActive, actual.streamingActive)
        assertEquals("viewerCount", input.viewerCount, actual.viewerCount)
        assertEquals("torchOn", input.torchOn, actual.torchOn)
        assertEquals("recordingActive", input.recordingActive, actual.recordingActive)
        assertEquals(
            "thermalNormal",
            input.thermalState == ThermalState.NORMAL,
            actual.thermalNormal,
        )
        assertEquals("motionDetectionEnabled", input.motionDetectionEnabled, actual.motionDetectionEnabled)
        assertEquals("illuminanceLux", input.illuminanceLux, actual.illuminanceLux)
        assertTrue("minuteOfDay in range", actual.minuteOfDay in 0..1439)
        assertTrue("isoDayIndex in range", actual.isoDayIndex in 0..6)
        assertTrue("epochDay sane", actual.epochDay > 0)
    }

    @Test
    fun `each vector reads every sensor from its own live source`() = runBlocking {
        val vectors = listOf(
            Input(
                charging = true, batteryLevel = 84, powerSave = true,
                wifiConnected = true, streamingActive = false, viewerCount = 5,
                torchOn = false, recordingActive = false,
                thermalState = ThermalState.NORMAL, motionDetectionEnabled = false,
                illuminanceLux = 640,
            ),
            Input(
                charging = false, batteryLevel = 23, powerSave = true,
                wifiConnected = false, streamingActive = true, viewerCount = 11,
                torchOn = true, recordingActive = false,
                thermalState = ThermalState.NORMAL, motionDetectionEnabled = false,
                illuminanceLux = 18,
            ),
            Input(
                charging = true, batteryLevel = null, powerSave = false,
                wifiConnected = false, streamingActive = true, viewerCount = 0,
                torchOn = false, recordingActive = true,
                thermalState = ThermalState.NORMAL, motionDetectionEnabled = false,
                illuminanceLux = null,
            ),
            Input(
                charging = false, batteryLevel = 67, powerSave = false,
                wifiConnected = true, streamingActive = false, viewerCount = 29,
                torchOn = true, recordingActive = true,
                thermalState = ThermalState.LIGHT, motionDetectionEnabled = true,
                illuminanceLux = 902,
            ),
        )

        val provider = provider()
        for (input in vectors) {
            set(input)
            assertSensors(input, provider.snapshot())
        }
    }

    @Test
    fun `thermalNormal is true only for the NORMAL thermal state`() = runBlocking {
        set(
            Input(
                charging = false, batteryLevel = 50, powerSave = false,
                wifiConnected = true, streamingActive = false, viewerCount = 1,
                torchOn = false, recordingActive = false,
                thermalState = ThermalState.NORMAL, motionDetectionEnabled = true,
                illuminanceLux = 300,
            ),
        )
        val provider = provider()
        for (state in ThermalState.entries) {
            thermalStateFlow.value = state
            val snapshot = provider.snapshot()
            assertEquals("thermalNormal for $state", state == ThermalState.NORMAL, snapshot.thermalNormal)
            // The thermal walk moves no other sensor field.
            assertEquals("charging for $state", false, snapshot.charging)
            assertEquals("wifiConnected for $state", true, snapshot.wifiConnected)
            assertEquals("motionDetectionEnabled for $state", true, snapshot.motionDetectionEnabled)
        }
    }
}
