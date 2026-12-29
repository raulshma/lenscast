package com.raulshma.lenscast.streaming.web

import android.app.Application
import com.raulshma.lenscast.capture.ml.DownloadedModelStore
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.data.SettingPref
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.data.overlaySettingsPref
import com.raulshma.lenscast.data.rtspBasicAuthCompatPref
import com.raulshma.lenscast.data.rtspEnabledPref
import com.raulshma.lenscast.data.rtspPortPref
import com.raulshma.lenscast.data.streamingPortPref
import com.raulshma.lenscast.streaming.model.CameraSettingsDto
import com.raulshma.lenscast.streaming.model.SettingsExportDto
import com.raulshma.lenscast.streaming.model.SettingsResponseDto
import com.raulshma.lenscast.streaming.model.SettingsUpdateRequestDto
import com.raulshma.lenscast.streaming.model.StreamingSettingsDto
import com.raulshma.lenscast.streaming.model.SuccessResponse
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The settings PUT's section-level merge and the response's fresh-disk
 * answer. A section that omits a field keeps the stored value — the old
 * wholesale replace silently reset every omitted sibling to its DTO default
 * (a curl `{"streaming":{"rtspBasicAuthCompat":true}}` switched RTSP off),
 * while the dashboard's GET-merge-PUT full sections behave exactly as
 * before. An explicit JSON null still overlays as null and resets an
 * optional field. And because GET and PUT answer from one fresh file pass
 * ([SettingsDataStore.readFresh]) instead of the shared flows' lagging
 * collector beat, a read landing right after a save never echoes pre-write
 * state — no await-until dance anywhere in this file on purpose.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SettingsWebHandlerMergeTest.PlainApplication::class)
class SettingsWebHandlerMergeTest {

    class PlainApplication : Application()

    private lateinit var store: SettingsDataStore

    // Tracked share-in scope (cancelled in tearDown): an untracked scope
    // leaks this store's eager collectors onto the singleton DataStore
    // for the whole JVM run.
    private lateinit var shareScope: CoroutineScope

    private lateinit var handler: SettingsWebHandler

    private val detectionModelStore = mockk<DownloadedModelStore>(relaxed = true) {
        every { state } returns MutableStateFlow(DownloadedModelStore.State.NotDownloaded)
    }

    private val audioModelStore = mockk<DownloadedModelStore>(relaxed = true) {
        every { state } returns MutableStateFlow(DownloadedModelStore.State.NotDownloaded)
    }

    /** The committed disk value of one setting — the same seam the handler answers from. */
    private suspend fun <T> stored(pref: SettingPref<T>): T = store.readFresh(pref.decode)

    private val responseAdapter = AppJson.moshi.adapter(SettingsResponseDto::class.java)
    private val updateAdapter = AppJson.moshi.adapter(SettingsUpdateRequestDto::class.java)

    @Before
    fun setUp() {
        val application = RuntimeEnvironment.getApplication()
        shareScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        store = SettingsDataStore(application, shareScope)
        handler = SettingsWebHandler(
            settingsDataStore = store,
            detectionModelStore = detectionModelStore,
            audioModelStore = audioModelStore,
        )
    }

    @After
    fun tearDown() {
        shareScope.cancel()
    }

    @Test
    fun `partial streaming put keeps stored siblings`() = runBlocking {
        store.saveRtspEnabled(true)
        store.saveStreamingPort(8081)

        handler.put("""{"streaming":{"rtspBasicAuthCompat":true}}""")

        assertEquals(true, stored(rtspEnabledPref))
        assertEquals(8081, stored(streamingPortPref))
        assertEquals(true, stored(rtspBasicAuthCompatPref))
    }

    @Test
    fun `partial camera put applies only the sent field`() = runBlocking {
        store.saveSettings(
            store.settingsFromDisk().copy(iso = 100, exposureTime = 250_000_000L, torchStrength = 3),
        )

        handler.put("""{"camera":{"iso":800}}""")

        val saved = store.settingsFromDisk()
        assertEquals(800, saved.iso)
        assertEquals(250_000_000L, saved.exposureTime)
        assertEquals(3, saved.torchStrength)
    }

    @Test
    fun `explicit null iso resets to auto while siblings hold`() = runBlocking {
        store.saveSettings(store.settingsFromDisk().copy(iso = 800, exposureTime = 250_000_000L))

        handler.put("""{"camera":{"iso":null}}""")

        val saved = store.settingsFromDisk()
        assertNull(saved.iso)
        assertEquals(250_000_000L, saved.exposureTime)
    }

    @Test
    fun `get answers from disk right after a put`() = runBlocking {
        handler.put("""{"camera":{"iso":1234}}""")
        handler.put("""{"streaming":{"rtspPort":8555}}""")

        val doc = responseAdapter.fromJson(handler.get())
        assertEquals(1234, doc?.camera?.iso)
        assertEquals(8555, doc?.streaming?.rtspPort)
    }

    // The mlModel* wire fields are response-only copies from the model
    // store's live state (streamingDtoFrom): stubbing NotDownloaded — the
    // DTO defaults — would let deleting any of those copies pass silently.
    // Downloading and Failed each carry a field the defaults don't.
    @Test
    fun `get carries a downloading model's state and progress`() = runBlocking {
        every { detectionModelStore.state } returns
            MutableStateFlow(DownloadedModelStore.State.Downloading(0.5f))

        val streaming = responseAdapter.fromJson(handler.get())?.streaming
            ?: throw AssertionError("GET returned no streaming section")

        assertEquals("downloading", streaming.mlModelState)
        assertEquals(0.5, streaming.mlModelProgress, 0.0)
        assertEquals("", streaming.mlModelError)
    }

    @Test
    fun `get carries a failed model's state, no-progress sentinel, and error`() = runBlocking {
        every { detectionModelStore.state } returns
            MutableStateFlow(DownloadedModelStore.State.Failed("boom"))

        val streaming = responseAdapter.fromJson(handler.get())?.streaming
            ?: throw AssertionError("GET returned no streaming section")

        assertEquals("failed", streaming.mlModelState)
        // Literal -1.0 on the wire (the const's own value is pinned in
        // DownloadedModelStoreTest); asserting the symbolic const here
        // would be tautological with the DTO default that carries it.
        assertEquals(-1.0, streaming.mlModelProgress, 0.0)
        assertEquals("boom", streaming.mlModelError)
    }

    @Test
    fun `overlay blank fallbacks rebuild from the fresh snapshot right after a save`() = runBlocking {
        store.saveOverlaySettings(
            store.readFresh(overlaySettingsPref.decode).copy(enabled = false, timestampFormat = "HH:mm:ss"),
        )

        // No propagation wait: the PUT's overlay fallback base must come from
        // the same fresh disk pass as its merge base, not the lagging flow
        // (which on a fresh process answers the descriptor default format).
        handler.put("""{"streaming":{"overlayEnabled":true,"timestampFormat":""}}""")

        val overlay = stored(overlaySettingsPref)
        assertEquals(true, overlay.enabled)
        assertEquals("HH:mm:ss", overlay.timestampFormat)
    }

    @Test
    fun `dashboard full-section round trip still applies wholesale`() = runBlocking {
        store.saveRtspEnabled(true)
        store.saveRtspBasicAuthCompat(true)

        // The dashboard's GET-merge-PUT: read the full document, flip one
        // field, send both sections back complete.
        val doc = responseAdapter.fromJson(handler.get()) ?: throw AssertionError("GET returned no document")
        val update = SettingsUpdateRequestDto(
            camera = doc.camera,
            streaming = doc.streaming?.copy(rtspEnabled = false),
        )
        handler.put(updateAdapter.toJson(update))

        assertEquals(false, stored(rtspEnabledPref))
        // The full section round-tripped verbatim: every carried value —
        // here the compat toggle — survives the save.
        assertEquals(true, stored(rtspBasicAuthCompatPref))
        val carriedPort = doc.streaming?.port ?: throw AssertionError("GET document carried no port")
        assertEquals(carriedPort, stored(streamingPortPref))
    }

    @Test
    fun `downloadModel requests the detection store only`() = runBlocking {
        val json = handler.downloadModel()

        assertTrue(AppJson.moshi.adapter(SuccessResponse::class.java).fromJson(json)!!.success)
        verify(exactly = 1) { detectionModelStore.requestDownload() }
        verify(exactly = 0) { audioModelStore.requestDownload() }
    }

    @Test
    fun `downloadAudioModel requests the audio store only`() = runBlocking {
        val json = handler.downloadAudioModel()

        assertTrue(AppJson.moshi.adapter(SuccessResponse::class.java).fromJson(json)!!.success)
        verify(exactly = 1) { audioModelStore.requestDownload() }
        verify(exactly = 0) { detectionModelStore.requestDownload() }
    }

    @Test
    fun `import envelope applies both camera and streaming sections`() = runBlocking {
        // Pin distinct pre-import state (this class shares one DataStore
        // file) so a dropped section cannot pass on leftover values.
        store.saveSettings(store.settingsFromDisk().copy(frameRate = 24))
        store.saveRtspPort(8554)

        val envelope = SettingsExportDto(
            schemaVersion = SettingsExportDto.SETTINGS_SCHEMA_VERSION,
            exportedAtMs = 1_788_825_600_000L,
            app = SettingsExportDto.APP_IDENTITY,
            settings = SettingsResponseDto(
                camera = CameraSettingsDto(frameRate = 17),
                streaming = StreamingSettingsDto(rtspPort = 18554),
            ),
        )
        val envelopeJson = AppJson.moshi.adapter(SettingsExportDto::class.java).toJson(envelope)

        val json = handler.import(envelopeJson)

        assertTrue(AppJson.moshi.adapter(SuccessResponse::class.java).fromJson(json)!!.success)
        val doc = responseAdapter.fromJson(handler.get())!!
        assertEquals(17, doc.camera.frameRate)
        assertEquals(18554, doc.streaming.rtspPort)
        assertEquals(17, store.settingsFromDisk().frameRate)
        assertEquals(18554, stored(rtspPortPref))
    }
}
