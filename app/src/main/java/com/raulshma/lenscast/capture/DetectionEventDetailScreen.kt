package com.raulshma.lenscast.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.raulshma.lenscast.R
import com.raulshma.lenscast.ui.components.LensCastTopBar
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One detection event in full — the row tap's destination: the trigger
 * snapshot (tap to enlarge), every diagnostic the log persisted (the
 * detector's value, the ML gate's verdict and per-label scores, the motion
 * session's changed/peak/threshold/duration, zones, actions, the triage
 * stamp), the linked clips and photo as viewer-bound lines, and the
 * ack/delete verbs gated by the source's capabilities. The event itself is
 * fetched through [EventsSource.fetchEvent] (the detail route may land on an
 * event no loaded page holds) and then kept live off the source's list, so
 * an ack/delete from any surface lands here too.
 */
@Composable
fun DetectionEventDetailScreen(
    source: EventsSource,
    eventId: String,
    onNavigateBack: () -> Unit,
    /** Opens the gallery viewer for a history media id (photo) or a clip's MediaStore number (clip). */
    onOpenMedia: (String) -> Unit = {},
) {
    var fetched by remember(eventId) { mutableStateOf<DetectionEvent?>(null) }
    var resolved by remember(eventId) { mutableStateOf(false) }
    LaunchedEffect(eventId) {
        fetched = source.fetchEvent(eventId)
        resolved = true
    }
    val live by source.events.collectAsState()
    val event = live.firstOrNull { it.id == eventId } ?: fetched

    var snapshotEnlarged by remember { mutableStateOf(false) }
    var deleteConfirm by remember { mutableStateOf(false) }

    val current = event
    if (snapshotEnlarged && current?.snapshotJpegBase64 != null) {
        SnapshotEnlargeDialog(base64 = current.snapshotJpegBase64) { snapshotEnlarged = false }
    }
    if (deleteConfirm && current != null) {
        AlertDialog(
            onDismissRequest = { deleteConfirm = false },
            title = { Text(stringResource(R.string.detection_delete_one_confirm_title)) },
            text = { Text(stringResource(R.string.detection_delete_one_confirm_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteConfirm = false
                        source.deleteEvents(listOf(current.id))
                        onNavigateBack()
                    },
                ) {
                    Text(
                        stringResource(R.string.gallery_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirm = false }) {
                    Text(stringResource(R.string.gallery_cancel))
                }
            },
        )
    }

    Scaffold(
        topBar = {
            LensCastTopBar(
                title = stringResource(R.string.detection_detail_title),
                onNavigateBack = onNavigateBack,
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                !resolved -> {
                    CircularProgressIndicator()
                    Text(
                        text = stringResource(R.string.detection_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                current == null -> {
                    Text(
                        text = stringResource(R.string.detection_detail_unavailable),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> EventDetailBody(
                    event = current,
                    source = source,
                    onSnapshotTap = { snapshotEnlarged = true },
                    onOpenMedia = onOpenMedia,
                    onDelete = { deleteConfirm = true },
                )
            }
        }
    }
}

@Composable
private fun EventDetailBody(
    event: DetectionEvent,
    source: EventsSource,
    onSnapshotTap: () -> Unit,
    onOpenMedia: (String) -> Unit,
    onDelete: () -> Unit,
) {
    val timestampFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
    val bitmap = remember(event.id, event.snapshotJpegBase64) {
        event.snapshotJpegBase64?.let { decodeSnapshotBitmap(it) }
    }

    Text(
        text = event.type.replaceFirstChar { it.uppercase() },
        style = MaterialTheme.typography.titleLargeEmphasized,
    )
    Text(
        text = timestampFormat.format(Date(event.timestampMs)),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        text = stringResource(R.string.detection_detail_source, event.source),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        text = stringResource(R.string.detection_detail_id, event.id),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )

    event.value?.let { value ->
        Text(
            text = stringResource(R.string.detection_detail_value, formatEventValue(event.type, value)),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    event.gateOutcome?.let { outcome ->
        Text(
            text = stringResource(R.string.detection_detail_gate, outcome),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    event.gateReason?.let { reason ->
        Text(
            text = stringResource(R.string.detection_detail_gate_reason, reason),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    event.labelScores?.takeIf { it.isNotEmpty() }?.let { scores ->
        Text(
            text = stringResource(
                R.string.detection_detail_label_scores,
                scores.entries.joinToString(", ") { (label, score) -> "$label ${formatScore(score)}" },
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    event.changedCells?.let { changed ->
        Text(
            text = stringResource(R.string.detection_detail_changed, changed),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    event.peakChangedCells?.let { peak ->
        Text(
            text = stringResource(R.string.detection_detail_peak, peak),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    event.threshold?.let { threshold ->
        Text(
            text = stringResource(R.string.detection_detail_threshold, formatScore(threshold)),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    event.durationMs?.let { duration ->
        Text(
            text = stringResource(
                R.string.detection_detail_duration,
                formatDurationSeconds(duration),
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (event.zones.isNotEmpty()) {
        Text(
            text = stringResource(R.string.detection_zones, event.zones.joinToString(", ")),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (event.labels.isNotEmpty()) {
        Text(
            text = stringResource(R.string.detection_ml_labels, event.labels.joinToString(", ")),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (event.dispatchedActions.isNotEmpty()) {
        Text(
            text = stringResource(R.string.detection_actions, event.dispatchedActions.joinToString(", ")),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    Text(
        text = event.acknowledgedAtMs?.let { ackedAt ->
            stringResource(R.string.detection_detail_acknowledged, timestampFormat.format(Date(ackedAt)))
        } ?: stringResource(R.string.detection_detail_unread_state),
        style = MaterialTheme.typography.bodyMedium,
        color = if (event.acknowledgedAtMs == null) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    )

    if (bitmap != null) {
        Spacer(modifier = Modifier.height(4.dp))
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = stringResource(R.string.detection_snapshot_enlarge_cd),
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onSnapshotTap),
            contentScale = ContentScale.Crop,
        )
    }

    // Linked media: each clip (and the photo) opens the gallery viewer.
    val clips = event.everyClip()
    clips.forEachIndexed { index, clip ->
        val label = if (clips.size > 1) {
            stringResource(R.string.detection_clip_n, index + 1, clip.clipFileName)
        } else {
            stringResource(R.string.detection_clip, clip.clipFileName)
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenMedia(clip.clipMediaId.toString()) }
                .padding(vertical = 4.dp),
        )
    }
    val photoId = event.photoId
    val photoFileName = event.photoFileName
    if (photoId != null && photoFileName != null) {
        Text(
            text = stringResource(R.string.detection_photo, photoFileName),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenMedia(photoId) }
                .padding(vertical = 4.dp),
        )
    }

    Spacer(modifier = Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (source.canAck) {
            val acknowledged = event.acknowledgedAtMs != null
            Button(
                onClick = { source.setAcknowledged(listOf(event.id), !acknowledged) },
            ) {
                Text(
                    stringResource(
                        if (acknowledged) R.string.detection_mark_unread else R.string.detection_mark_read,
                    ),
                )
            }
        }
        if (source.canDelete) {
            OutlinedButton(onClick = onDelete) {
                Text(
                    stringResource(R.string.gallery_delete),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/** The enlarged snapshot dialog: the trigger frame at full width, tap anywhere to dismiss. */
@Composable
private fun SnapshotEnlargeDialog(base64: String, onDismiss: () -> Unit) {
    val bitmap = remember(base64) { decodeSnapshotBitmap(base64) }
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(12.dp)) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.detection_snapshot_enlarge_cd),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onDismiss),
                    contentScale = ContentScale.FillWidth,
                )
            }
        }
    }
}

private fun decodeSnapshotBitmap(base64: String): Bitmap? = runCatching {
    val bytes = Base64.decode(base64, Base64.DEFAULT)
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}.getOrNull()

/** The per-type value wording: motion peak luma, sound RMS percent, tamper battery percent. */
internal fun formatEventValue(type: String, value: Double): String = when (type) {
    "motion" -> "peak ${trimNumber(value)}"
    else -> trimNumber(value)
}

internal fun formatScore(score: Float): String = trimNumber(score.toDouble())

internal fun formatDurationSeconds(durationMs: Long): String {
    val seconds = durationMs / 1000.0
    return if (seconds >= 60.0) {
        "${trimNumber(durationMs / 60_000.0)}m"
    } else {
        "${trimNumber(seconds)}s"
    }
}

private fun trimNumber(value: Double): String =
    if (value == value.toLong().toDouble()) value.toLong().toString() else "%.1f".format(Locale.US, value)
