package com.raulshma.lenscast.gallery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.raulshma.lenscast.capture.model.RecordingSessionIndex
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * What tapping a marker or a session bar asks the viewer to open: the
 * original recording's media id, the exact millisecond offset to seek to
 * (null = play from the top), and the wall-clock origin the viewer's
 * synchronized playback clock anchors on — plus whether that origin is
 * measured (`verified`) or approximate, and the session's known audio
 * presence. One request type for both taps so the route plumbing has a
 * single shape.
 */
data class TimelineOpenRequest(
    val mediaId: String,
    val seekOffsetMs: Long? = null,
    val playbackOriginMs: Long? = null,
    val verified: Boolean = false,
    val hasAudio: Boolean? = null,
    val zoneId: String? = null,
)

/** The review screen's render state: one loaded day plus its filter selections. */
data class RecordingTimelineUiState(
    val dayKey: String,
    val loading: Boolean = true,
    val dayStartMs: Long? = null,
    val dayEndMs: Long? = null,
    val zoneId: String? = null,
    val sessions: List<TimelineSession> = emptyList(),
    /** Markers after the kind/label filters (coverage itself is never filtered away server-side). */
    val markers: List<TimelineMarker> = emptyList(),
    val allMarkers: List<TimelineMarker> = emptyList(),
    val availableKinds: List<String> = emptyList(),
    val availableLabels: List<String> = emptyList(),
    val selectedKinds: Set<String> = emptySet(),
    val selectedLabels: Set<String> = emptySet(),
    val selectedMarkerId: String? = null,
    /** The camera's retained-history bound verdict (older markers may be evicted). */
    val markersTruncated: Boolean = false,
)

/**
 * The day timeline's state owner (issue #50): loads one camera day at a
 * time through [GallerySource.loadTimeline] — the local handler's answer
 * on this phone, the paired device's sessions route remotely — and owns
 * the kind/label filter selections and the marker tap verdicts. The
 * jump decision itself stays in [RecordingTimelinePolicy]: this
 * ViewModel only turns a ready marker into a [TimelineOpenRequest] and
 * refuses (null) every non-ready one, so the screen can render the
 * marker's coverage status instead of a misleading jump.
 */
class RecordingTimelineViewModel(
    private val source: GallerySource,
) : ViewModel() {

    private val _state = MutableStateFlow(
        RecordingTimelineUiState(dayKey = todayKey()),
    )
    val state: StateFlow<RecordingTimelineUiState> = _state.asStateFlow()

    private var loadJob: kotlinx.coroutines.Job? = null

    init {
        load(_state.value.dayKey, cameraToday = true)
    }

    /** Loads (or reloads) [dayKey]'s timeline; a stale in-flight load never lands. */
    fun load(dayKey: String, cameraToday: Boolean = false) {
        loadJob?.cancel()
        _state.update { it.copy(dayKey = dayKey, loading = true) }
        loadJob = viewModelScope.launch {
            val data = source.loadTimeline(if (cameraToday) null else dayKey)
            // Prune filter selections the new day does not offer, so a
            // label selected yesterday cannot blank today's list with no
            // visible reason (the chips re-render from the pruned sets).
            val kinds = RecordingTimelinePolicy.availableKinds(data.markers)
            val labels = RecordingTimelinePolicy.availableLabels(data.markers)
            _state.update { current ->
                if (current.dayKey != dayKey) {
                    current
                } else {
                    val selectedKinds = current.selectedKinds.intersect(kinds.toSet())
                    val selectedLabels = current.selectedLabels.intersect(labels.toSet())
                    current.copy(
                        dayKey = if (cameraToday) cameraDay(data.zoneId) else dayKey,
                        loading = false,
                        dayStartMs = data.dayStartMs,
                        dayEndMs = data.dayEndMs,
                        zoneId = data.zoneId,
                        sessions = data.sessions,
                        markersTruncated = data.markersTruncated,
                        allMarkers = data.markers,
                        availableKinds = kinds,
                        availableLabels = labels,
                        selectedKinds = selectedKinds,
                        selectedLabels = selectedLabels,
                        markers = RecordingTimelinePolicy.filterMarkers(
                            data.markers,
                            selectedKinds,
                            selectedLabels,
                        ),
                        selectedMarkerId = current.selectedMarkerId
                            ?.takeIf { id -> data.markers.any { it.id == id } },
                    )
                }
            }
        }
    }

    /** Steps to the previous/next calendar day (camera-local day keys). */
    fun stepDay(deltaDays: Int) {
        load(addDays(_state.value.dayKey, deltaDays))
    }

    fun goToday() {
        load(todayKey(), cameraToday = true)
    }

    /** Whether the loaded day is today (the Next step disables there). */
    fun isToday(dayKey: String = _state.value.dayKey): Boolean = dayKey == cameraDay(_state.value.zoneId)

    private fun cameraDay(zoneId: String?): String =
        RecordingSessionIndex.dayKeyFor(
            System.currentTimeMillis(),
            zoneId?.let { java.util.TimeZone.getTimeZone(it) } ?: java.util.TimeZone.getDefault(),
        )

    fun toggleKind(kind: String) {
        _state.update { current ->
            val selected = current.selectedKinds.toMutableSet()
            if (kind in selected) selected.remove(kind) else selected.add(kind)
            current.copy(
                selectedKinds = selected,
                markers = RecordingTimelinePolicy.filterMarkers(
                    current.allMarkers,
                    selected,
                    current.selectedLabels,
                ),
            )
        }
    }

    fun toggleLabel(label: String) {
        _state.update { current ->
            val selected = current.selectedLabels.toMutableSet()
            if (label in selected) selected.remove(label) else selected.add(label)
            current.copy(
                selectedLabels = selected,
                markers = RecordingTimelinePolicy.filterMarkers(
                    current.allMarkers,
                    current.selectedKinds,
                    selected,
                ),
            )
        }
    }

    fun clearFilters() {
        _state.update { current ->
            current.copy(
                selectedKinds = emptySet(),
                selectedLabels = emptySet(),
                markers = current.allMarkers,
            )
        }
    }

    /**
     * The tap verdict for [marker]: marks it selected, then returns the
     * viewer request only when the marker is ready to jump (see
     * [RecordingTimelinePolicy.seekTarget]). A non-ready marker returns
     * null and the screen shows its coverage status in place.
     */
    fun onMarkerTapped(marker: TimelineMarker): TimelineOpenRequest? {
        _state.update { it.copy(selectedMarkerId = marker.id) }
        val target = RecordingTimelinePolicy.seekTarget(marker) ?: return null
        val session = RecordingTimelinePolicy.sessionForMarker(marker, _state.value.sessions)
        return TimelineOpenRequest(
            zoneId = _state.value.zoneId,
            mediaId = target.mediaId,
            seekOffsetMs = target.offsetMs,
            playbackOriginMs = session?.originMs,
            verified = session?.let { RecordingTimelinePolicy.isVerified(it) } ?: false,
            hasAudio = session?.hasAudio,
        )
    }

    /** The tap verdict for a session bar/row: open its file from the top. */
    fun onSessionTapped(session: TimelineSession): TimelineOpenRequest? {
        val mediaId = session.mediaId ?: session.id
        return TimelineOpenRequest(
            zoneId = _state.value.zoneId,
            mediaId = mediaId,
            seekOffsetMs = 0L,
            playbackOriginMs = session.originMs,
            verified = RecordingTimelinePolicy.isVerified(session),
            hasAudio = session.hasAudio,
        )
    }

    class Factory(
        private val source: GallerySource,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return RecordingTimelineViewModel(source) as T
        }
    }

    companion object {
        fun todayKey(nowMs: Long = System.currentTimeMillis()): String =
            RecordingSessionIndex.dayKeyFor(nowMs)

        /** The `YYYY-MM-DD` day key [deltaDays] from [dayKey] (calendar arithmetic in the local zone). */
        fun addDays(dayKey: String, deltaDays: Int): String {
            val window = RecordingSessionIndex.dayWindow(dayKey, System.currentTimeMillis())
            val calendar = Calendar.getInstance().apply {
                timeInMillis = window.startMs
                add(Calendar.DAY_OF_YEAR, deltaDays)
            }
            return RecordingSessionIndex.dayKeyFor(calendar.timeInMillis)
        }
    }
}
