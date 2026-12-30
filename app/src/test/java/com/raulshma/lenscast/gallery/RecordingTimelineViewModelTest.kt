package com.raulshma.lenscast.gallery

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.raulshma.lenscast.capture.model.CaptureHistory
import com.raulshma.lenscast.capture.model.CaptureType
import com.raulshma.lenscast.data.CaptureHistoryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The timeline ViewModel's tap/filter verdicts (issue #50): a ready
 * marker opens its original recording at the exact offset with the
 * session's clock origin; a non-ready marker selects without opening;
 * filter toggles narrow the list and day loads prune stale selections.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingTimelineViewModelTest {

    private class FakeTimelineSource(
        var timeline: RecordingTimelineData,
    ) : GallerySource {
        override val items: StateFlow<List<CaptureHistory>> = MutableStateFlow(emptyList())
        override val hasMore: StateFlow<Boolean> = MutableStateFlow(false)
        override val confirmedDeletedIds: StateFlow<Set<String>> = MutableStateFlow(emptySet())
        override val stagedIds: StateFlow<Set<String>> = MutableStateFlow(emptySet())
        override val storageBar: StateFlow<CaptureHistoryStore.StorageBar?> = MutableStateFlow(null)
        override val canDelete: Boolean = true
        override val canFavorite: Boolean = true
        override val canShareExternally: Boolean = true
        override val deleteIsUndoable: Boolean = true
        override fun refresh() = Unit
        override fun loadMore() = Unit
        override fun setMediaTypeFilter(type: CaptureType?) = Unit
        override fun toggleFavorite(id: String) = Unit
        override fun delete(ids: List<String>) = Unit
        override fun undoStaged(ids: List<String>) = Unit
        override fun enforceQuota() = Unit
        override fun flush() = Unit

        @Composable
        override fun thumbnail(item: CaptureHistory, modifier: Modifier) = Unit

        @Composable
        override fun photo(item: CaptureHistory, modifier: Modifier) = Unit

        @Composable
        override fun video(item: CaptureHistory, modifier: Modifier) = Unit

        override suspend fun loadTimeline(day: String?): RecordingTimelineData = timeline
    }

    private val session = TimelineSession(
        id = "seg-a",
        startMs = 1_700_000_010_000L,
        endMs = 1_700_000_310_000L,
        trigger = "continuous",
        mediaId = "seg-a",
        playbackStartMs = 1_700_000_000_000L,
        hasAudio = true,
        timingQuality = "verified",
    )
    private val readyMarker = TimelineMarker(
        id = "e-ready",
        type = "motion",
        timestampMs = 1_700_000_120_000L,
        labels = listOf("person"),
        status = "ready",
        mediaId = "seg-a",
        offsetMs = 120_000L,
    )
    private val gapMarker = TimelineMarker(
        id = "e-gap",
        type = "sound",
        timestampMs = 1_700_000_200_000L,
        labels = listOf("dog"),
        status = "gap",
    )

    private fun data() = RecordingTimelineData(
        dayStartMs = 1_699_920_000_000L,
        dayEndMs = 1_700_006_400_000L,
        zoneId = "Europe/Berlin",
        sessions = listOf(session),
        markers = listOf(readyMarker, gapMarker),
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `init loads today and offers the day's kinds and labels`() {
        val viewModel = RecordingTimelineViewModel(FakeTimelineSource(data()))
        val state = viewModel.state.value
        assertEquals(true, viewModel.isToday(state.dayKey))
        assertEquals(false, state.loading)
        assertEquals(listOf("motion", "sound"), state.availableKinds)
        assertEquals(listOf("dog", "person"), state.availableLabels)
        assertEquals(2, state.markers.size)
    }

    @Test
    fun `a ready marker tap opens the original at its offset with the session origin`() {
        val viewModel = RecordingTimelineViewModel(FakeTimelineSource(data()))
        val request = viewModel.onMarkerTapped(readyMarker)
        assertEquals(
            TimelineOpenRequest(
                zoneId = "Europe/Berlin",
                mediaId = "seg-a",
                seekOffsetMs = 120_000L,
                playbackOriginMs = 1_700_000_000_000L,
                verified = true,
                hasAudio = true,
            ),
            request,
        )
        assertEquals("e-ready", viewModel.state.value.selectedMarkerId)
    }

    @Test
    fun `a gap marker tap selects without opening anything`() {
        val viewModel = RecordingTimelineViewModel(FakeTimelineSource(data()))
        assertNull(viewModel.onMarkerTapped(gapMarker))
        assertEquals("e-gap", viewModel.state.value.selectedMarkerId)
    }

    @Test
    fun `a session tap opens its file from the top with its origin`() {
        val viewModel = RecordingTimelineViewModel(FakeTimelineSource(data()))
        assertEquals(
            TimelineOpenRequest(
                zoneId = "Europe/Berlin",
                mediaId = "seg-a",
                seekOffsetMs = 0L,
                playbackOriginMs = 1_700_000_000_000L,
                verified = true,
                hasAudio = true,
            ),
            viewModel.onSessionTapped(session),
        )
    }

    @Test
    fun `kind and label toggles narrow the list and clear restores it`() {
        val viewModel = RecordingTimelineViewModel(FakeTimelineSource(data()))
        viewModel.toggleKind("motion")
        assertEquals(listOf("e-ready"), viewModel.state.value.markers.map { it.id })
        viewModel.toggleKind("motion")
        assertEquals(2, viewModel.state.value.markers.size)
        viewModel.toggleLabel("dog")
        assertEquals(listOf("e-gap"), viewModel.state.value.markers.map { it.id })
        viewModel.clearFilters()
        assertEquals(2, viewModel.state.value.markers.size)
        assertTrue(viewModel.state.value.selectedKinds.isEmpty())
        assertTrue(viewModel.state.value.selectedLabels.isEmpty())
    }

    @Test
    fun `stepping a day prunes filter selections the new day does not offer`() {
        val source = FakeTimelineSource(data())
        val viewModel = RecordingTimelineViewModel(source)
        viewModel.toggleLabel("person")
        // The next day carries only the dog/sound marker.
        source.timeline = data().copy(markers = listOf(gapMarker))
        val before = viewModel.state.value.dayKey
        viewModel.stepDay(1)
        val state = viewModel.state.value
        assertEquals(RecordingTimelineViewModel.addDays(before, 1), state.dayKey)
        assertTrue(state.selectedLabels.isEmpty())
        assertEquals(listOf("e-gap"), state.markers.map { it.id })
    }

    @Test
    fun `day stepping is calendar arithmetic across month ends`() {
        assertEquals("2024-02-29", RecordingTimelineViewModel.addDays("2024-02-28", 1))
        assertEquals("2024-03-01", RecordingTimelineViewModel.addDays("2024-02-29", 1))
        assertEquals("2023-12-31", RecordingTimelineViewModel.addDays("2024-01-01", -1))
    }
}
