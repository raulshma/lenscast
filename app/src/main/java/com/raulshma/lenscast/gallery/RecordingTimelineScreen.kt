package com.raulshma.lenscast.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.raulshma.lenscast.R
import com.raulshma.lenscast.ui.components.LensCastTopBar

/**
 * The native recording-timeline review (issue #50): one camera day's
 * sessions drawn on the returned day interval, detection markers on the
 * same scale, kind/label filter chips preserving coverage, and a marker
 * list whose ready rows jump into the original recording at the exact
 * event offset. Non-ready markers stay visible with their coverage
 * status and never seek. One screen over the [GallerySource] seam:
 * locally the camera's own sessions resolver, remotely the paired
 * device's sessions route — the day interval and zone come from the
 * camera's answer, never from this phone's clock.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordingTimelineScreen(
    source: GallerySource,
    onNavigateBack: () -> Unit,
    onOpenMedia: (TimelineOpenRequest) -> Unit,
) {
    val viewModel: RecordingTimelineViewModel = viewModel(
        factory = RecordingTimelineViewModel.Factory(source),
    )
    val state by viewModel.state.collectAsState()

    Scaffold(
        topBar = {
            LensCastTopBar(
                title = stringResource(R.string.gallery_timeline_title),
                onNavigateBack = onNavigateBack,
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TimelineDayRow(
                dayStartMs = state.dayStartMs,
                dayKey = state.dayKey,
                zoneId = state.zoneId,
                isToday = viewModel.isToday(state.dayKey),
                onPrevious = { viewModel.stepDay(-1) },
                onNext = { viewModel.stepDay(1) },
                onToday = { viewModel.goToday() },
            )
            if (state.loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                return@Column
            }
            if (state.sessions.isEmpty() && state.allMarkers.isEmpty()) {
                Text(
                    stringResource(R.string.gallery_timeline_no_recordings),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 24.dp),
                )
                return@Column
            }
            TimelineBar(
                state = state,
                onMarkerTapped = { marker ->
                    viewModel.onMarkerTapped(marker)?.let(onOpenMedia)
                },
                onSessionTapped = { session ->
                    viewModel.onSessionTapped(session)?.let(onOpenMedia)
                },
            )
            if (state.markersTruncated) {
                Text(
                    stringResource(R.string.gallery_timeline_markers_truncated),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TimelineFilters(
                state = state,
                onToggleKind = viewModel::toggleKind,
                onToggleLabel = viewModel::toggleLabel,
                onClear = viewModel::clearFilters,
            )
            TimelineMarkerList(
                state = state,
                onMarkerTapped = { marker ->
                    viewModel.onMarkerTapped(marker)?.let(onOpenMedia)
                },
                onSessionTapped = { session ->
                    viewModel.onSessionTapped(session)?.let(onOpenMedia)
                },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun TimelineDayRow(
    dayStartMs: Long?,
    dayKey: String,
    zoneId: String?,
    isToday: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onToday: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        IconButton(onClick = onPrevious) {
            Icon(
                Icons.Default.ChevronLeft,
                contentDescription = stringResource(R.string.gallery_timeline_previous_day_cd),
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val dayFormat = remember(zoneId) {
                java.text.SimpleDateFormat("EEE, MMM d, yyyy", java.util.Locale.getDefault()).apply {
                    if (zoneId != null) timeZone = java.util.TimeZone.getTimeZone(zoneId)
                }
            }
            Text(
                text = dayStartMs?.let { dayFormat.format(java.util.Date(it)) } ?: dayKey,
                style = MaterialTheme.typography.titleMedium,
            )
            TextButton(onClick = onToday, enabled = !isToday) {
                Text(stringResource(R.string.gallery_timeline_today))
            }
        }
        IconButton(onClick = onNext, enabled = !isToday) {
            Icon(
                Icons.Default.ChevronRight,
                contentDescription = stringResource(R.string.gallery_timeline_next_day_cd),
            )
        }
    }
}

@Composable
private fun TimelineBar(
    state: RecordingTimelineUiState,
    onMarkerTapped: (TimelineMarker) -> Unit,
    onSessionTapped: (TimelineSession) -> Unit,
) {
    // The drawing window: the camera's returned day interval when it
    // reported one, else the requested day's local window. Sessions and
    // markers outside it clip to the edges instead of stretching the bar.
    val window = remember(state.dayStartMs, state.dayEndMs, state.dayKey) {
        val start = state.dayStartMs
        val end = state.dayEndMs
        if (start != null && end != null && end > start) {
            start to end
        } else {
            com.raulshma.lenscast.capture.model.RecordingSessionIndex
                .dayWindow(state.dayKey, System.currentTimeMillis())
                .let { it.startMs to it.endExclusiveMs }
        }
    }
    val (windowStart, windowEnd) = window
    val spanMs = (windowEnd - windowStart).coerceAtLeast(1L)

    fun fractionOf(timestampMs: Long): Float =
        ((timestampMs - windowStart).toFloat() / spanMs.toFloat()).coerceIn(0f, 1f)

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val barWidth = maxWidth
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                state.sessions.forEach { session ->
                    val startFraction = fractionOf(session.startMs)
                    val endFraction = fractionOf(session.endMs).coerceAtLeast(startFraction)
                    val widthFraction = (endFraction - startFraction).coerceAtLeast(0.004f)
                    Box(
                        modifier = Modifier
                            .offset(x = barWidth * startFraction)
                            .width(barWidth * widthFraction)
                            .height(44.dp)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.55f))
                            .clickable { onSessionTapped(session) },
                    )
                }
                state.markers.forEach { marker ->
                    val ready = RecordingTimelinePolicy.seekTarget(marker) != null
                    Box(
                        modifier = Modifier
                            .offset(x = barWidth * fractionOf(marker.timestampMs) - 5.dp)
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(markerColor(marker.type))
                            .then(
                                if (ready) {
                                    Modifier.clickable { onMarkerTapped(marker) }
                                } else {
                                    Modifier
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {}
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    timelineTime(windowStart, state.zoneId),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    timelineTime(windowEnd - 1, state.zoneId),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun markerColor(type: String): Color = when (type) {
    "sound" -> MaterialTheme.colorScheme.tertiary
    "tamper" -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.primary
}

@Composable
private fun TimelineFilters(
    state: RecordingTimelineUiState,
    onToggleKind: (String) -> Unit,
    onToggleLabel: (String) -> Unit,
    onClear: () -> Unit,
) {
    if (state.availableKinds.isEmpty() && state.availableLabels.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (state.availableKinds.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.gallery_timeline_filter_kinds),
                    style = MaterialTheme.typography.labelLarge,
                )
                state.availableKinds.forEach { kind ->
                    FilterChip(
                        selected = kind in state.selectedKinds,
                        onClick = { onToggleKind(kind) },
                        label = { Text(timelineKindLabel(kind)) },
                    )
                }
            }
        }
        if (state.availableLabels.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.gallery_timeline_filter_labels),
                    style = MaterialTheme.typography.labelLarge,
                )
                // Labels are camera data (person, car, dog…), shown verbatim.
                state.availableLabels.take(8).forEach { label ->
                    FilterChip(
                        selected = label in state.selectedLabels,
                        onClick = { onToggleLabel(label) },
                        label = { Text(label) },
                    )
                }
            }
        }
        if (state.selectedKinds.isNotEmpty() || state.selectedLabels.isNotEmpty()) {
            TextButton(onClick = onClear) {
                Text(stringResource(R.string.gallery_timeline_clear_filters))
            }
        }
    }
}

@Composable
private fun timelineKindLabel(type: String): String = when (type) {
    "motion" -> stringResource(R.string.detection_filter_motion)
    "sound" -> stringResource(R.string.detection_filter_sound)
    "tamper" -> stringResource(R.string.detection_filter_tamper)
    else -> type.replaceFirstChar { it.uppercaseChar() }
}

@Composable
private fun TimelineMarkerList(
    state: RecordingTimelineUiState,
    onMarkerTapped: (TimelineMarker) -> Unit,
    onSessionTapped: (TimelineSession) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.gallery_timeline_events_heading),
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                stringResource(R.string.gallery_timeline_event_count, state.markers.size),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        if (state.allMarkers.isEmpty()) {
            Text(
                stringResource(R.string.gallery_timeline_no_events),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }
        if (state.markers.isEmpty()) {
            Text(
                stringResource(R.string.gallery_timeline_no_matching_events),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(state.markers, key = { it.id }) { marker ->
                TimelineMarkerRow(
                    zoneId = state.zoneId,
                    marker = marker,
                    selected = marker.id == state.selectedMarkerId,
                    onClick = { onMarkerTapped(marker) },
                )
            }
            if (state.sessions.isNotEmpty()) {
                item(key = "sessions-heading") {
                    Text(
                        stringResource(R.string.gallery_timeline_recordings_heading),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
                items(state.sessions, key = { "session-${it.id}" }) { session ->
                    TimelineSessionRow(
                        zoneId = state.zoneId,
                        session = session,
                        onClick = { onSessionTapped(session) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TimelineMarkerRow(
    zoneId: String?,
    marker: TimelineMarker,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val seekable = RecordingTimelinePolicy.seekTarget(marker) != null
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (selected) {
                    Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp))
                } else {
                    Modifier
                },
            ),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(markerColor(marker.type)),
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        timelineTime(marker.timestampMs, zoneId),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        timelineKindLabel(marker.type),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    marker.durationMs?.takeIf { it > 0 }?.let { duration ->
                        Text(
                            formatDuration(duration),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (marker.labels.isNotEmpty()) {
                    Text(
                        marker.labels.joinToString(", "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = if (seekable) {
                        stringResource(R.string.gallery_timeline_status_ready)
                    } else {
                        timelineStatusLabel(marker.status)
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (seekable) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            if (seekable) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = stringResource(R.string.gallery_timeline_play_from_here_cd),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun timelineStatusLabel(status: String): String = when (status.lowercase()) {
    RecordingTimelinePolicy.STATUS_READY -> stringResource(R.string.gallery_timeline_status_ready)
    "pending" -> stringResource(R.string.gallery_timeline_status_pending)
    "unresolved" -> stringResource(R.string.gallery_timeline_status_gap)
    "gap" -> stringResource(R.string.gallery_timeline_status_gap)
    "ambiguous" -> stringResource(R.string.gallery_timeline_status_ambiguous)
    "missing" -> stringResource(R.string.gallery_timeline_status_missing)
    else -> stringResource(R.string.gallery_timeline_status_unavailable)
}

@Composable
private fun TimelineSessionRow(
    zoneId: String?,
    session: TimelineSession,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(
                    R.string.gallery_timeline_session_range,
                    timelineTime(session.startMs, zoneId),
                    timelineTime(session.endMs, zoneId),
                ),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            session.hasAudio?.let { hasAudio ->
                AssistChip(
                    onClick = onClick,
                    label = {
                        Text(
                            stringResource(
                                if (hasAudio) {
                                    R.string.gallery_timeline_audio_yes
                                } else {
                                    R.string.gallery_timeline_audio_no
                                },
                            ),
                        )
                    },
                    colors = AssistChipDefaults.assistChipColors(),
                )
            }
            Text(
                text = stringResource(
                    if (RecordingTimelinePolicy.isVerified(session)) {
                        R.string.gallery_timeline_timing_verified
                    } else {
                        R.string.gallery_timeline_timing_approx
                    },
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun timelineTime(timestampMs: Long, zoneId: String?): String {
    val formatter = remember(zoneId) {
        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).apply {
            if (zoneId != null) timeZone = java.util.TimeZone.getTimeZone(zoneId)
        }
    }
    return formatter.format(java.util.Date(timestampMs))
}
