package com.raulshma.lenscast.streaming.web

import android.app.Application
import androidx.camera.core.CameraSelector
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.camera.model.CameraLensInfo
import com.raulshma.lenscast.camera.model.CameraSettings
import com.raulshma.lenscast.camera.model.LensLabelKind
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.streaming.model.LensDto
import com.raulshma.lenscast.streaming.model.LensesResponseDto
import com.squareup.moshi.JsonEncodingException
import com.raulshma.lenscast.data.parkedDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The `/api/camera/torch` body contract (the drift half of issue #21): the
 * handler has always required an explicit body and an explicit `enabled` —
 * an omitted or `{}` body throws rather than toggling — but the OpenAPI
 * schema used to document an optional field with an "omitted toggles"
 * promise no code ever implemented. The schema now marks the field required
 * and the summary says so; these tests pin the handler side so the
 * documented contract and the wire behavior cannot drift apart again.
 *
 * The zoom persist tests share the file: issue #25's second whole-document
 * write. `setZoom` used to copy the shared flow's `.value` — the
 * placeholder default until DataStore's first read lands (the
 * default-first race) — so a remote zoom landing inside that window saved
 * the DEFAULTS over every stored camera setting. The copy base is now
 * `settingsFromDisk()`, and the tests hold the race open deterministically
 * with the shared `parkedDispatcher()` fixture (real DataStore, real file;
 * the share-in collectors never run, so the flow stays at its default while
 * the disk holds truth).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = LensWebHandlerTest.PlainApplication::class)
class LensWebHandlerTest {

    class PlainApplication : Application()

    private val cameraService: CameraService = mockk()
    private val handler = LensWebHandler(cameraService)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // ── getLenses: every DTO field mapped from its own lens fact ──
    //
    // Three heterogeneous lenses with every mapped value distinct — ids,
    // labels, kinds, focals, zoom ratios, facing and selection never
    // coincide — so any field swap (label↔kind, id↔label), a dropped
    // `zoomRatio`, an inverted `selected`, or a negated `isFront` changes
    // the decoded payload. Focals/ratios are binary-exact Floats (4.5,
    // 11.25, 2.75, 2.5) so the Float→Double widening survives the JSON
    // round-trip with delta 0.0. The wide and front lenses carry a null
    // zoomRatio to pin the null pass-through beside the telephoto's 2.5.

    @Test
    fun `getLenses maps id label kind focal zoom facing and selection per lens`() {
        val lenses = listOf(
            CameraLensInfo(
                id = "back-wide",
                labelKind = LensLabelKind.WIDE,
                lensFacing = CameraSelector.LENS_FACING_BACK,
                focalLength = 4.5f,
                cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA,
                zoomRatio = null,
            ),
            CameraLensInfo(
                id = "back-tele",
                labelKind = LensLabelKind.ZOOM,
                lensFacing = CameraSelector.LENS_FACING_BACK,
                focalLength = 11.25f,
                cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA,
                zoomRatio = 2.5f,
            ),
            CameraLensInfo(
                id = "front-main",
                labelKind = LensLabelKind.FRONT,
                lensFacing = CameraSelector.LENS_FACING_FRONT,
                focalLength = 2.75f,
                cameraSelector = CameraSelector.DEFAULT_FRONT_CAMERA,
                zoomRatio = null,
            ),
        )
        every { cameraService.availableLenses } returns MutableStateFlow(lenses)
        every { cameraService.selectedLensIndex } returns MutableStateFlow(1)

        val decoded = AppJson.moshi.adapter(LensesResponseDto::class.java)
            .fromJson(handler.getLenses())!!

        // Whole-object equality first…
        assertEquals(
            LensesResponseDto(
                lenses = listOf(
                    LensDto(
                        index = 0,
                        id = "back-wide",
                        label = "Wide",
                        kind = "WIDE",
                        focalLength = 4.5,
                        zoomRatio = null,
                        isFront = false,
                        selected = false,
                    ),
                    LensDto(
                        index = 1,
                        id = "back-tele",
                        label = "2.5x",
                        kind = "ZOOM",
                        focalLength = 11.25,
                        zoomRatio = 2.5,
                        isFront = false,
                        selected = true,
                    ),
                    LensDto(
                        index = 2,
                        id = "front-main",
                        label = "Front",
                        kind = "FRONT",
                        focalLength = 2.75,
                        zoomRatio = null,
                        isFront = true,
                        selected = false,
                    ),
                ),
                selectedIndex = 1,
            ),
            decoded,
        )

        // …then per-field, so a failure names the exact swapped source.
        assertEquals(1, decoded.selectedIndex)
        assertEquals(3, decoded.lenses.size)

        val wide = decoded.lenses[0]
        assertEquals(0, wide.index)
        assertEquals("back-wide", wide.id)
        assertEquals("Wide", wide.label)
        assertEquals("WIDE", wide.kind)
        assertEquals(4.5, wide.focalLength, 0.0)
        assertNull(wide.zoomRatio)
        assertFalse(wide.isFront)
        assertFalse(wide.selected)

        val tele = decoded.lenses[1]
        assertEquals(1, tele.index)
        assertEquals("back-tele", tele.id)
        assertEquals("2.5x", tele.label)
        assertEquals("ZOOM", tele.kind)
        assertEquals(11.25, tele.focalLength, 0.0)
        assertEquals(2.5, tele.zoomRatio!!, 0.0)
        assertFalse(tele.isFront)
        assertTrue(tele.selected)

        val front = decoded.lenses[2]
        assertEquals(2, front.index)
        assertEquals("front-main", front.id)
        assertEquals("Front", front.label)
        assertEquals("FRONT", front.kind)
        assertEquals(2.75, front.focalLength, 0.0)
        assertNull(front.zoomRatio)
        assertTrue(front.isFront)
        assertFalse(front.selected)
    }

    // ── tapFocus: x and y reach the camera seam unswapped, clamped to 0..1 ──

    @Test
    fun `tapFocus forwards distinct x and y to the camera in order`() = runBlocking {
        every { cameraService.tapToFocus(any(), any()) } returns Unit

        val response = handler.tapFocus("""{"x":0.25,"y":0.75}""")

        assertTrue(response.contains("\"success\":true"))
        // x≠y on purpose: an x/y swap in the handler fails this verify.
        verify(exactly = 1) { cameraService.tapToFocus(0.25f, 0.75f) }
    }

    @Test
    fun `tapFocus clamps out-of-range coordinates into the unit square`() = runBlocking {
        every { cameraService.tapToFocus(any(), any()) } returns Unit

        handler.tapFocus("""{"x":1.5,"y":-0.25}""")

        verify(exactly = 1) { cameraService.tapToFocus(1f, 0f) }
    }

    // ── selectLens: the decoded index reaches the camera seam verbatim ──

    @Test
    fun `selectLens forwards the body's index to the camera exactly once`() = runBlocking {
        every { cameraService.selectLens(any()) } returns Unit

        val response = handler.selectLens("""{"index":2}""")

        assertTrue(response.contains("\"success\":true"))
        verify(exactly = 1) { cameraService.selectLens(2) }
    }

    @Test
    fun `a malformed lens selection body throws and never touches the camera`() = runBlocking {
        try {
            handler.selectLens("not json")
            fail("a malformed lens selection body must throw")
        } catch (expected: JsonEncodingException) {
        }
        verify(exactly = 0) { cameraService.selectLens(any()) }
    }

    @Test
    fun `setTorch drives the explicit enabled verdict through the live seam`() = runBlocking {
        every { cameraService.setTorchEnabled(true) } returns true

        val response = handler.setTorch("""{"enabled":true}""")

        assertTrue(response.contains("\"success\":true"))
        verify(exactly = 1) { cameraService.setTorchEnabled(true) }
    }

    @Test
    fun `an omitted torch body throws and never touches the torch`() = runBlocking {
        // The omitted body arrives as the empty string (StreamingServer
        // builds ApiRequest with a default empty body).
        expectTorchError { handler.setTorch("") }
        verify(exactly = 0) { cameraService.setTorchEnabled(any()) }
    }

    @Test
    fun `an empty-object torch body throws and never touches the torch`() = runBlocking {
        expectTorchError { handler.setTorch("{}") }
        verify(exactly = 0) { cameraService.setTorchEnabled(any()) }
    }

    @Test
    fun `an explicit-null enabled throws the same way`() = runBlocking {
        expectTorchError { handler.setTorch("""{"enabled":null}""") }
        verify(exactly = 0) { cameraService.setTorchEnabled(any()) }
    }

    // ── setZoom: the persist reads disk truth, not the lagging flow ──

    @Test
    fun `setZoom persists the accepted ratio onto disk truth and keeps every sibling field`() = runBlocking {
        val store = SettingsDataStore(
            RuntimeEnvironment.getApplication(),
            CoroutineScope(SupervisorJob() + parkedDispatcher()),
        )
        // Disk truth that discriminates from the descriptor default: a zoom
        // a previous session stored, plus a non-default camera field an
        // automation rule wrote.
        store.saveSettings(CameraSettings(zoomRatio = 2.5f, iso = 3200))
        // The flow is still at the placeholder default — the parked
        // dispatcher guarantees it, and the assertion proves the persist
        // below cannot be answering from it.
        assertEquals(
            CameraSettings(),
            store.settings.value,
        )

        every { cameraService.setZoomRatio(3.0f) } returns true
        every { cameraService.availableZoomRange } returns
            MutableStateFlow(1f..8f)
        val zoomHandler = LensWebHandler(cameraService, store)

        val response = zoomHandler.setZoom("""{"zoomRatio":3.0}""")

        assertTrue(response.contains("\"success\":true"))
        // The zoom landed, and the sibling field the flow never saw is intact.
        val persisted = store.settingsFromDisk()
        assertEquals(3.0f, persisted.zoomRatio)
        assertEquals(3200, persisted.iso)
    }

    @Test
    fun `setZoom clamps the persisted ratio to the device range`() = runBlocking {
        val store = SettingsDataStore(
            RuntimeEnvironment.getApplication(),
            CoroutineScope(SupervisorJob() + parkedDispatcher()),
        )
        every { cameraService.setZoomRatio(50f) } returns true
        every { cameraService.availableZoomRange } returns
            MutableStateFlow(1f..8f)
        val zoomHandler = LensWebHandler(cameraService, store)

        zoomHandler.setZoom("""{"zoomRatio":50.0}""")

        assertEquals(8f, store.settingsFromDisk().zoomRatio)
    }

    @Test
    fun `setTorch persists enabled state onto disk truth and preserves sibling fields`() = runBlocking {
        val store = SettingsDataStore(
            RuntimeEnvironment.getApplication(),
            CoroutineScope(SupervisorJob() + parkedDispatcher()),
        )
        store.saveSettings(CameraSettings(torchEnabled = true, iso = 1600, zoomRatio = 2.0f))
        // Flow is still at default (torchEnabled = false) under parkedDispatcher.
        assertEquals(CameraSettings(), store.settings.value)

        every { cameraService.setTorchEnabled(false) } returns true
        val torchHandler = LensWebHandler(cameraService, store)

        val response = torchHandler.setTorch("""{"enabled":false}""")

        assertTrue(response.contains("\"success\":true"))
        val persisted = store.settingsFromDisk()
        assertEquals(false, persisted.torchEnabled)
        assertEquals(1600, persisted.iso)
        assertEquals(2.0f, persisted.zoomRatio)
    }

    @Test
    fun `setTorch true persists onto disk truth and false clears it again`() = runBlocking {
        val store = SettingsDataStore(
            RuntimeEnvironment.getApplication(),
            CoroutineScope(SupervisorJob() + parkedDispatcher()),
        )
        store.saveSettings(CameraSettings(torchEnabled = false, iso = 800))
        every { cameraService.setTorchEnabled(any()) } returns true
        val torchHandler = LensWebHandler(cameraService, store)

        torchHandler.setTorch("""{"enabled":true}""")
        assertEquals(true, store.settingsFromDisk().torchEnabled)
        assertEquals(800, store.settingsFromDisk().iso)

        torchHandler.setTorch("""{"enabled":false}""")
        assertEquals(false, store.settingsFromDisk().torchEnabled)
        assertEquals(800, store.settingsFromDisk().iso)
    }

    /** The one body-parse shape: a rejected body throws, the LED never moves. */
    private inline fun expectTorchError(body: () -> Unit) {
        try {
            body()
            fail("a rejected torch body must throw the documented error")
        } catch (expected: IllegalArgumentException) {
        }
    }
}
