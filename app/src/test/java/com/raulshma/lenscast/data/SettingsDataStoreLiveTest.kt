package com.raulshma.lenscast.data

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.raulshma.lenscast.capture.ContinuousRecordingController
import com.raulshma.lenscast.capture.RecordingController
import com.raulshma.lenscast.capture.RecordingStart
import com.raulshma.lenscast.capture.RecordingState
import com.raulshma.lenscast.capture.model.RecordingConfig
import com.raulshma.lenscast.core.StreamDefaults
import io.mockk.every
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import com.raulshma.lenscast.streaming.rtsp.RtspInputFormat
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The store's placeholder-free reads ([SettingsDataStore.live] and
 * [SettingsDataStore.read]) and its per-descriptor shared flow
 * ([SettingsDataStore.shared]) over a real DataStore on a private file: the
 * store takes the DataStore in its constructor, so this test never touches
 * the process-wide delegate and never shares a file with another test.
 *
 * The share-in scope is parked (ParkedDispatcher.kt) for the same reason the
 * disk-read tests park it: every shared StateFlow stays at its descriptor
 * default for the whole test, which is exactly the state a fresh process
 * serves until the disk read lands. Anything that comes back from under
 * there and is not the default had to come from the file. Every seed is
 * derived from its descriptor's default, so it discriminates whatever the
 * default is.
 */
class SettingsDataStoreLiveTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var store: SettingsDataStore

    // Every scope a test hands a store (share-in and the DataStore's own),
    // cancelled in tearDown: a store launches ~143 eager collectors, and
    // leaking scopes piles them onto the shared dispatchers for the whole
    // JVM run, where later tests' wall-clock waits starve under the load.
    private val scopes = mutableListOf<CoroutineScope>()

    @Before
    fun setUp() {
        store = newStore(shareInScope = CoroutineScope(SupervisorJob() + parkedDispatcher()))
    }

    @Test
    fun `eviction reads the saved quota while the gallery still shows the placeholder`() = runBlocking {
        store.saveStorageQuotaMb(StreamDefaults.STORAGE_QUOTA_MB_MAX)
        assertEquals(StreamDefaults.STORAGE_QUOTA_MB_DEFAULT, store.storageQuotaMb.value)
        assertEquals(StreamDefaults.STORAGE_QUOTA_MB_MAX, store.storageQuotaMbFromDisk())
    }

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        scopes.clear()
    }

    private fun newStore(shareInScope: CoroutineScope): SettingsDataStore {
        scopes += shareInScope
        val file = File(temporaryFolder.newFolder(), "live.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it },
            produceFile = { file },
        )
        // The context is never read once a DataStore is handed in.
        return SettingsDataStore(mockk<Context>(), shareInScope, dataStore)
    }

    private val seededEnabled: Boolean = !webStreamingEnabledPref.default
    private val seededPort: Int =
        if (rtspPortPref.default == StreamDefaults.RTSP_PORT_MAX) StreamDefaults.RTSP_PORT_MIN else StreamDefaults.RTSP_PORT_MAX
    private val seededUrl: String = "rtmp://edge/live"
    private val seededFormat: RtspInputFormat = RtspInputFormat.values().first { it != rtspInputFormatPref.default }

    private data class Projection(
        val webStreamingEnabled: Boolean,
        val rtspPort: Int,
        val rtmpUrl: String,
        val rtspInputFormat: RtspInputFormat,
    )

    private fun seedAll() = runBlocking {
        store.set(webStreamingEnabledPref, seededEnabled)
        store.set(rtspPortPref, seededPort)
        store.set(rtmpUrlPref, seededUrl)
        store.set(rtspInputFormatPref, seededFormat)
    }

    @Test
    fun `first continuous segment uses the saved duration and audio together even before shared flows hydrate`() = runBlocking {
        val request = CompletableDeferred<RecordingConfig>()
        val recorder = mockk<RecordingController>()
        every { recorder.state } returns MutableStateFlow(RecordingState.Idle)
        every { recorder.start(any()) } answers {
            request.complete(firstArg())
            RecordingStart.StartDenied
        }
        store.saveEntries(
            listOf(
                SettingEntry(continuousRecordingPref, true),
                SettingEntry(continuousSegmentMinutesPref, 1),
                SettingEntry(recordingAudioEnabledPref, false),
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        ContinuousRecordingController(store, recorder, scope).start()
        val first = withTimeout(10_000) { request.await() }
        assertEquals(StreamDefaults.CONTINUOUS_SEGMENT_MIN_MINUTES * 60L, first.durationSeconds)
        assertEquals(false, first.includeAudio)
    }

    @Test
    fun `live's first emission is the disk truth while the shared flows still hold their defaults`() = runBlocking {
        seedAll()

        // The parked share-in: every shared flow is still at its default.
        assertEquals(webStreamingEnabledPref.default, store.webStreamingEnabled.value)
        assertEquals(rtspPortPref.default, store.rtspPort.value)
        assertEquals(rtmpUrlPref.default, store.rtmpUrl.value)
        assertEquals(rtspInputFormatPref.default, store.rtspInputFormat.value)

        // live answers from the file, one setting at a time.
        assertEquals(seededEnabled, store.live { it[webStreamingEnabledPref] }.first())
        assertEquals(seededPort, store.live { it[rtspPortPref] }.first())
        assertEquals(seededUrl, store.live { it[rtmpUrlPref] }.first())
        assertEquals(seededFormat, store.live { it[rtspInputFormatPref] }.first())

        // ... and as one projection: the block indexes a whole document.
        assertEquals(
            Projection(seededEnabled, seededPort, seededUrl, seededFormat),
            store.live {
                Projection(
                    webStreamingEnabled = it[webStreamingEnabledPref],
                    rtspPort = it[rtspPortPref],
                    rtmpUrl = it[rtmpUrlPref],
                    rtspInputFormat = it[rtspInputFormatPref],
                )
            }.first(),
        )

        // No reopened store over the same file: two live DataStore instances
        // over one file are unsupported — the second reads the file before
        // the first's writes are visible in it. The parked share-in above
        // already models the fresh process: defaults in the shared flows,
        // the persisted truth in the file, and `live` answering from it.
    }

    @Test
    fun `read answers from the file while the shared flows still hold their defaults`() = runBlocking {
        seedAll()

        assertEquals(seededEnabled, store.read { it[webStreamingEnabledPref] })
        assertEquals(
            Projection(seededEnabled, seededPort, seededUrl, seededFormat),
            store.read {
                Projection(
                    webStreamingEnabled = it[webStreamingEnabledPref],
                    rtspPort = it[rtspPortPref],
                    rtmpUrl = it[rtmpUrlPref],
                    rtspInputFormat = it[rtspInputFormatPref],
                )
            },
        )
        // The disk twins ride on the same read.
        assertEquals(seededEnabled, store.webStreamingEnabledFromDisk())
        assertEquals(seededPort, store.disk(rtspPortPref))
    }

    @Test
    fun `live follows later writes and stays quiet when a save leaves its projection unchanged`() = runBlocking {
        store.set(webStreamingEnabledPref, seededEnabled)

        val seen = Channel<Boolean>(Channel.UNLIMITED)
        val collector = launch(Dispatchers.Default) {
            store.live { it[webStreamingEnabledPref] }.collect { seen.send(it) }
        }
        try {
            // The first value is the seed, not the default.
            assertEquals(seededEnabled, withTimeout(TIMEOUT_MS) { seen.receive() })

            // A real change to the setting: one emission.
            store.set(webStreamingEnabledPref, !seededEnabled)
            assertEquals(!seededEnabled, withTimeout(TIMEOUT_MS) { seen.receive() })

            // A save elsewhere in the document: the document changes, this
            // projection does not — nothing may wake the collector.
            store.set(rtspPortPref, seededPort)
            assertEquals(seededPort, store.read { it[rtspPortPref] })
            // The collector runs on its own dispatcher, so the document's new
            // version can still be in flight here; give it time to arrive,
            // then the channel must still be empty.
            delay(SETTLE_MS)
            assertTrue("an unrelated save woke the projection", seen.tryReceive().isFailure)

            // And it is still live: the next real change arrives.
            store.set(webStreamingEnabledPref, seededEnabled)
            assertEquals(seededEnabled, withTimeout(TIMEOUT_MS) { seen.receive() })
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun `read hands its block one snapshot, so a concurrent section save is never seen half-applied`() = runBlocking {
        // Two test-only descriptors, always saved together with matching values.
        val countKey = intPreferencesKey("live_test_count")
        val labelKey = stringPreferencesKey("live_test_label")
        val count = SettingPref(
            default = 0,
            decode = { prefs -> prefs[countKey] ?: 0 },
            encode = { prefs, value -> prefs[countKey] = value },
        )
        val label = SettingPref(
            default = "0",
            decode = { prefs -> prefs[labelKey] ?: "0" },
            encode = { prefs, value -> prefs[labelKey] = value },
        )

        val writer = launch(Dispatchers.Default) {
            for (n in 1..SAVES) {
                store.saveEntries(listOf(SettingEntry(count, n), SettingEntry(label, n.toString())))
            }
        }
        repeat(READS) {
            val (n, name) = store.read { it[count] to it[label] }
            assertEquals("torn snapshot: count=$n label=$name", n.toString(), name)
        }
        writer.join()
        val (n, name) = store.read { it[count] to it[label] }
        assertEquals(SAVES, n)
        assertEquals(SAVES.toString(), name)
    }

    @Test
    fun `shared hands back the one StateFlow per descriptor`() {
        // The public properties are the memoized flows.
        assertSame(store.webStreamingEnabled, store.shared(webStreamingEnabledPref))
        assertSame(store.settings, store.shared(cameraSettingsPref))
        assertSame(store.shared(webStreamingEnabledPref), store.shared(webStreamingEnabledPref))
        // And one descriptor's flow is not another's.
        assertNotSame(store.shared(webStreamingEnabledPref), store.shared(rtspEnabledPref))
    }

    @Test
    fun `the shared flow follows the file once its share-in collector runs`() = runBlocking {
        // A live share-in scope this time: the collector runs, so the flow
        // converges on the file.
        val live = newStore(shareInScope = CoroutineScope(SupervisorJob() + Dispatchers.Default))
        live.set(webStreamingEnabledPref, seededEnabled)

        assertEquals(seededEnabled, withTimeout(TIMEOUT_MS) { live.webStreamingEnabled.first { it == seededEnabled } })
    }

    @Test
    fun `set and update go through the descriptor, so its clamp and normalize apply`() = runBlocking {
        store.set(rtspPortPref, Int.MAX_VALUE)
        assertEquals(StreamDefaults.RTSP_PORT_MAX, store.read { it[rtspPortPref] })
        store.set(rtmpUrlPref, "  rtmp://edge/live  ")
        assertEquals(seededUrl, store.read { it[rtmpUrlPref] })
        store.set(rtspInputFormatPref, seededFormat)
        assertEquals(seededFormat, store.live { it[rtspInputFormatPref] }.first())

        // Overlapping increments all land: each reads inside its own edit.
        val counterKey = intPreferencesKey("live_test_counter")
        val counter = SettingPref(
            default = 0,
            decode = { prefs -> prefs[counterKey] ?: 0 },
            encode = { prefs, value -> prefs[counterKey] = value },
        )
        (1..INCREMENTS).map { async(Dispatchers.Default) { store.update(counter) { it + 1 } } }.awaitAll()
        assertEquals(INCREMENTS, store.read { it[counter] })
    }

    private companion object {
        // Wall-clock waits on real disk + dispatcher hops (migration edit →
        // first read → share-in collect → write → re-emit): 5s starved on
        // loaded CI runners. 30s matches the DeviceConsole harness's
        // awaitStore/awaitFlow deadlines; a hang that long is a real break.
        const val TIMEOUT_MS = 30_000L
        const val SETTLE_MS = 250L
        const val SAVES = 40
        const val READS = 300
        const val INCREMENTS = 24
    }
}
