package com.raulshma.lenscast.capture

import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.raulshma.lenscast.R
import com.raulshma.lenscast.core.EventKind
import com.raulshma.lenscast.ui.components.LensCastTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The navigation route for this screen (the detection alerts' tap-through target). */
const val DETECTION_EVENTS_ROUTE = "detection-events"

/**
 * The error line's localized form: coded messages ([EventErrorCodes]) map to
 * resources here at the UI boundary; anything else (a system exception
 * message) rides verbatim.
 */
@Composable
private fun localizedEventError(error: String?): String? = when (error) {
    EventErrorCodes.PAGE_CHANGED -> stringResource(R.string.detection_error_page_changed)
    EventErrorCodes.CLEAR_REFUSED -> stringResource(R.string.detection_error_clear_refused)
    else -> error
}

/** Read-state filter values (the saveable route/screen state vocabulary). */
private const val READ_ALL = "all"
private const val READ_UNREAD = "unread"
private const val READ_READ = "read"

/**
 * The detection-event log — the app-side twin of the dashboard's event feed:
 * tabbed Events | Suppressed over the [EventsSource]/[SuppressedSource]
 * seams. The Events tab is a filterable, cursor-paged, newest-first list
 * (type/read-state/search/zone/label facets, all saveable across recreation;
 * pull-to-refresh; load-older behind "showing X of Y"; long-press selection
 * with bulk ack/delete; unread dot + acked dimming; the detector's value and
 * gate/duration diagnostics per row; clip/photo lines that open the viewer).
 * A row tap lands on the event's detail route. The Suppressed tab lists the
 * gate's rolling record with enlarging snapshots and a confirmed clear.
 * [presetUnread] (the notification deep link) lands the read-state filter on
 * Unread.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DetectionEventsScreen(
    source: EventsSource,
    suppressedSource: SuppressedSource? = null,
    presetUnread: Boolean = false,
    onNavigateBack: () -> Unit,
    onOpenEvent: (String) -> Unit = {},
    onOpenMedia: (String) -> Unit = {},
) {
    var tab by rememberSaveable { mutableStateOf(0) }
    var typeFilter by rememberSaveable { mutableStateOf("") }
    var readState by rememberSaveable { mutableStateOf(if (presetUnread) READ_UNREAD else READ_ALL) }
    var search by rememberSaveable { mutableStateOf("") }
    var zoneFilterCsv by rememberSaveable { mutableStateOf("") }
    var labelFilterCsv by rememberSaveable { mutableStateOf("") }
    var gateFilter by rememberSaveable { mutableStateOf("") }
    var actionFilterCsv by rememberSaveable { mutableStateOf("") }
    var hasClipOnly by rememberSaveable { mutableStateOf(false) }
    var hasPhotoOnly by rememberSaveable { mutableStateOf(false) }
    var dayPreset by rememberSaveable { mutableStateOf("") }
    var fromDay by rememberSaveable { mutableStateOf("") }
    var toDay by rememberSaveable { mutableStateOf("") }
    var newestFirst by rememberSaveable { mutableStateOf(true) }

    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }

    // The export flow (fetch first, then the document picker — the settings
    // export pattern: a failed fetch never opens the saver): the fetched
    // text survives the picker's round-trip in saveable state.
    val exportContext = LocalContext.current
    val exportScope = rememberCoroutineScope()
    var exportMenuOpen by remember { mutableStateOf(false) }
    var pendingExportText by rememberSaveable { mutableStateOf<String?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*"),
    ) { uri ->
        val text = pendingExportText
        pendingExportText = null
        if (uri != null && text != null) {
            exportScope.launch(Dispatchers.IO) {
                runCatching {
                    exportContext.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                }
            }
        }
    }
    fun startEventExport(format: String) {
        exportScope.launch {
            val text = source.exportEvents(format) ?: return@launch
            pendingExportText = text
            val stampFormat = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
            stampFormat.timeZone = java.util.TimeZone.getTimeZone("UTC")
            exportLauncher.launch("lenscast-events-${stampFormat.format(Date(System.currentTimeMillis()))}.$format")
        }
    }

    var pendingClearConfirm by remember { mutableStateOf(false) }
    var pendingDeleteConfirm by remember { mutableStateOf(false) }
    var pendingSuppressedClear by remember { mutableStateOf(false) }

    val events by source.events.collectAsState()
    val total by source.totalCount.collectAsState()
    val unread by source.unreadCount.collectAsState()
    val loading by source.isLoading.collectAsState()
    val error by source.error.collectAsState()

    // The filter facet set: saveable screen state folded into the store's one
    // predicate, pushed to the source (which owns paging) debounced so a
    // search keystroke burst re-reads once, not per character.
    val selectedZones = remember(zoneFilterCsv) { parseCsvFacet(zoneFilterCsv) }
    val selectedLabels = remember(labelFilterCsv) { parseCsvFacet(labelFilterCsv) }
    val selectedActions = remember(actionFilterCsv) { parseCsvFacet(actionFilterCsv) }
    // The date range: an explicit From/To wins over the day presets; presets
    // are device-local days ([from, to) at local midnights, DST-honoring).
    val dateRange = remember(dayPreset, fromDay, toDay) {
        if (fromDay.isNotEmpty() || toDay.isNotEmpty()) {
            val from = fromDay.takeIf { it.isNotEmpty() }?.let { dayStartMs(it) }
            val to = toDay.takeIf { it.isNotEmpty() }?.let { dayStartMs(it, plusDays = 1) }
            from to to
        } else when (dayPreset) {
            "today" -> startOfTodayMs() to startOfTodayPlusMs(1)
            "yesterday" -> startOfTodayPlusMs(-1) to startOfTodayMs()
            else -> null to null
        }
    }
    val query = remember(
        typeFilter, readState, search, selectedZones, selectedLabels, selectedActions,
        gateFilter, hasClipOnly, hasPhotoOnly, dateRange,
    ) {
        DetectionEventQuery(
            type = typeFilter.ifEmpty { null },
            zones = selectedZones,
            labels = selectedLabels,
            actions = selectedActions,
            gateOutcome = gateFilter.ifEmpty { null },
            hasClip = if (hasClipOnly) true else null,
            hasPhoto = if (hasPhotoOnly) true else null,
            acknowledged = when (readState) {
                READ_UNREAD -> false
                READ_READ -> true
                else -> null
            },
            query = search.trim().ifEmpty { null },
            fromMs = dateRange.first,
            toMs = dateRange.second,
        )
    }
    LaunchedEffect(query, newestFirst) {
        delay(FILTER_DEBOUNCE_MS)
        source.applyFilter(query, newestFirst)
    }

    val selectionMode = selectedIds.isNotEmpty()
    val hasActiveFilters = typeFilter.isNotEmpty() || readState != READ_ALL ||
        search.isNotBlank() || selectedZones.isNotEmpty() || selectedLabels.isNotEmpty() ||
        selectedActions.isNotEmpty() || gateFilter.isNotEmpty() || hasClipOnly || hasPhotoOnly ||
        dayPreset.isNotEmpty() || fromDay.isNotEmpty() || toDay.isNotEmpty()

    if (pendingClearConfirm) {
        AlertDialog(
            onDismissRequest = { pendingClearConfirm = false },
            title = { Text(stringResource(R.string.companion_events_clear_confirm_title)) },
            text = { Text(stringResource(R.string.companion_events_clear_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingClearConfirm = false
                    source.clear()
                }) {
                    Text(
                        stringResource(R.string.companion_events_clear_confirm_action),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingClearConfirm = false }) {
                    Text(stringResource(R.string.gallery_cancel))
                }
            },
        )
    }

    if (pendingDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { pendingDeleteConfirm = false },
            title = { Text(stringResource(R.string.detection_delete_selected_confirm_title)) },
            text = {
                Text(stringResource(R.string.detection_delete_selected_confirm_body, selectedIds.size))
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDeleteConfirm = false
                    source.deleteEvents(selectedIds.toList())
                    selectedIds = emptySet()
                }) {
                    Text(
                        stringResource(R.string.gallery_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteConfirm = false }) {
                    Text(stringResource(R.string.gallery_cancel))
                }
            },
        )
    }

    if (pendingSuppressedClear && suppressedSource != null) {
        AlertDialog(
            onDismissRequest = { pendingSuppressedClear = false },
            title = { Text(stringResource(R.string.detection_suppressed_clear_confirm_title)) },
            text = { Text(stringResource(R.string.detection_suppressed_clear_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingSuppressedClear = false
                    suppressedSource.clear()
                }) {
                    Text(
                        stringResource(R.string.detection_suppressed_clear),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingSuppressedClear = false }) {
                    Text(stringResource(R.string.gallery_cancel))
                }
            },
        )
    }

    Scaffold(
        topBar = {
            if (selectionMode) {
                LensCastTopBar(
                    title = stringResource(R.string.detection_selected_count, selectedIds.size),
                    onNavigateBack = { selectedIds = emptySet() },
                    actions = {
                        // Mark-read/unread live in the bulk row under the bar
                        // (below): crowded into the top bar beside the count
                        // title they wrapped it mid-word on narrow screens.
                        if (source.canDelete) {
                            TextButton(onClick = { pendingDeleteConfirm = true }) {
                                Text(
                                    stringResource(R.string.gallery_delete),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        IconButton(onClick = { selectedIds = emptySet() }) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.detection_selection_close_cd),
                            )
                        }
                    },
                )
            } else {
                LensCastTopBar(
                    title = stringResource(R.string.detection_title),
                    onNavigateBack = onNavigateBack,
                    actions = {
                        if (tab == 0) {
                            Box {
                                IconButton(onClick = { exportMenuOpen = true }) {
                                    Icon(
                                        Icons.Filled.Share,
                                        contentDescription = stringResource(R.string.gallery_share_cd),
                                    )
                                }
                                DropdownMenu(
                                    expanded = exportMenuOpen,
                                    onDismissRequest = { exportMenuOpen = false },
                                ) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.detection_export_csv)) },
                                        onClick = {
                                            exportMenuOpen = false
                                            startEventExport("csv")
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.detection_export_json)) },
                                        onClick = {
                                            exportMenuOpen = false
                                            startEventExport("json")
                                        },
                                    )
                                }
                            }
                        }
                        IconButton(onClick = {
                            if (tab == 1) suppressedSource?.refresh() else source.refresh()
                        }) {
                            Icon(
                                Icons.Filled.Refresh,
                                contentDescription = stringResource(R.string.detection_refresh),
                            )
                        }
                        if (tab == 0 && source.canClear) {
                            TextButton(onClick = {
                                if (source.clearNeedsConfirm) pendingClearConfirm = true else source.clear()
                            }) {
                                Text(stringResource(R.string.detection_clear))
                            }
                        }
                    },
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (selectionMode && source.canAck) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(onClick = {
                        source.setAcknowledged(selectedIds.toList(), acknowledged = true)
                        selectedIds = emptySet()
                    }) {
                        Text(stringResource(R.string.detection_mark_read))
                    }
                    TextButton(onClick = {
                        source.setAcknowledged(selectedIds.toList(), acknowledged = false)
                        selectedIds = emptySet()
                    }) {
                        Text(stringResource(R.string.detection_mark_unread))
                    }
                }
            }
            if (suppressedSource != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TabChip(
                        label = stringResource(R.string.detection_tab_events),
                        selected = tab == 0,
                        onClick = { tab = 0 },
                    )
                    TabChip(
                        label = stringResource(R.string.detection_tab_suppressed),
                        selected = tab == 1,
                        onClick = { tab = 1 },
                    )
                }
            }

            if (tab == 1 && suppressedSource != null) {
                SuppressedTab(
                    source = suppressedSource,
                    onClearRequest = { pendingSuppressedClear = true },
                )
            } else {
                EventsTab(
                    source = source,
                    events = events,
                    total = total,
                    unread = unread,
                    loading = loading,
                    error = error,
                    hasActiveFilters = hasActiveFilters,
                    typeFilter = typeFilter,
                    onTypeFilter = { typeFilter = it },
                    readState = readState,
                    onReadState = { readState = it },
                    search = search,
                    onSearch = { search = it },
                    selectedZones = selectedZones,
                    onToggleZone = { zone ->
                        zoneFilterCsv = toggleCsvFacet(zoneFilterCsv, zone)
                    },
                    selectedLabels = selectedLabels,
                    onToggleLabel = { label ->
                        labelFilterCsv = toggleCsvFacet(labelFilterCsv, label)
                    },
                    gateFilter = gateFilter,
                    onGateFilter = { gateFilter = it },
                    selectedActions = selectedActions,
                    onToggleAction = { action ->
                        actionFilterCsv = toggleCsvFacet(actionFilterCsv, action)
                    },
                    hasClipOnly = hasClipOnly,
                    onHasClipOnly = { hasClipOnly = it },
                    hasPhotoOnly = hasPhotoOnly,
                    onHasPhotoOnly = { hasPhotoOnly = it },
                    dayPreset = dayPreset,
                    onDayPreset = { dayPreset = it },
                    fromDay = fromDay,
                    onFromDay = { fromDay = it },
                    toDay = toDay,
                    onToDay = { toDay = it },
                    newestFirst = newestFirst,
                    onNewestFirst = { newestFirst = it },
                    onAckMatching = {
                        source.setAcknowledgedMatching(query.copy(acknowledged = false), acknowledged = true)
                    },
                    selectedIds = selectedIds,
                    onToggleSelected = { id ->
                        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
                    },
                    onEnterSelection = { id -> selectedIds = setOf(id) },
                    onOpenEvent = onOpenEvent,
                    onOpenMedia = onOpenMedia,
                    onLoadOlder = { source.loadOlder() },
                    onRefresh = { source.refresh() },
                )
            }
        }
    }
}

private const val FILTER_DEBOUNCE_MS = 250L

internal fun parseCsvFacet(csv: String): List<String> =
    csv.split(",").map { it.trim() }.filter { it.isNotEmpty() }

internal fun toggleCsvFacet(csv: String, value: String): String {
    val parts = parseCsvFacet(csv).toMutableList()
    if (value in parts) parts.remove(value) else parts += value
    return parts.joinToString(",")
}

/** Epoch ms of a `yyyy-MM-dd` day's local midnight (plus [plusDays] days); null when unparseable. */
internal fun dayStartMs(day: String, plusDays: Long = 0): Long? =
    runCatching {
        val format = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        format.isLenient = false
        val parsed = format.parse(day) ?: return@runCatching null
        val calendar = java.util.Calendar.getInstance().apply {
            timeInMillis = parsed.time
            add(java.util.Calendar.DAY_OF_YEAR, plusDays.toInt())
        }
        startOfDayMs(calendar)
    }.getOrNull()

/** The Material date picker's UTC-midnight millis for a `yyyy-MM-dd` day (its internal day encoding). */
private fun dayToPickerMillis(day: String): Long? = runCatching {
    val format = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    format.isLenient = false
    format.timeZone = java.util.TimeZone.getTimeZone("UTC")
    format.parse(day)?.time
}.getOrNull()

/** Inverse of [dayToPickerMillis]. */
private fun pickerMillisToDay(millis: Long): String {
    val format = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    format.timeZone = java.util.TimeZone.getTimeZone("UTC")
    return format.format(Date(millis))
}

/** Epoch ms at the local midnight starting [calendar]'s day. */
private fun startOfDayMs(calendar: java.util.Calendar): Long =
    (calendar.clone() as java.util.Calendar).apply {
        set(java.util.Calendar.HOUR_OF_DAY, 0)
        set(java.util.Calendar.MINUTE, 0)
        set(java.util.Calendar.SECOND, 0)
        set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis

private fun startOfTodayMs(): Long? = startOfDayMs(java.util.Calendar.getInstance())

/** Local midnight [days] from today (Calendar day arithmetic, DST-honoring). */
private fun startOfTodayPlusMs(days: Int): Long? = startOfDayMs(
    java.util.Calendar.getInstance().apply { add(java.util.Calendar.DAY_OF_YEAR, days) },
)

@Composable
private fun TabChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        shape = MaterialTheme.shapes.medium,
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) {
                MaterialTheme.colorScheme.onPrimaryContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun EventsTab(
    source: EventsSource,
    events: List<DetectionEvent>,
    total: Int,
    unread: Int,
    loading: Boolean,
    error: String?,
    hasActiveFilters: Boolean,
    typeFilter: String,
    onTypeFilter: (String) -> Unit,
    readState: String,
    onReadState: (String) -> Unit,
    search: String,
    onSearch: (String) -> Unit,
    selectedZones: List<String>,
    onToggleZone: (String) -> Unit,
    selectedLabels: List<String>,
    onToggleLabel: (String) -> Unit,
    gateFilter: String,
    onGateFilter: (String) -> Unit,
    selectedActions: List<String>,
    onToggleAction: (String) -> Unit,
    hasClipOnly: Boolean,
    onHasClipOnly: (Boolean) -> Unit,
    hasPhotoOnly: Boolean,
    onHasPhotoOnly: (Boolean) -> Unit,
    dayPreset: String,
    onDayPreset: (String) -> Unit,
    fromDay: String,
    onFromDay: (String) -> Unit,
    toDay: String,
    onToDay: (String) -> Unit,
    newestFirst: Boolean,
    onNewestFirst: (Boolean) -> Unit,
    onAckMatching: () -> Unit,
    selectedIds: Set<String>,
    onToggleSelected: (String) -> Unit,
    onEnterSelection: (String) -> Unit,
    onOpenEvent: (String) -> Unit,
    onOpenMedia: (String) -> Unit,
    onLoadOlder: () -> Unit,
    onRefresh: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        // Type chips (the original client-side filter, now saveable state
        // pushed to the source's query).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            listOf(
                stringResource(R.string.detection_filter_all) to "",
                stringResource(R.string.detection_filter_motion) to EventKind.MOTION.wireName,
                stringResource(R.string.detection_filter_sound) to EventKind.SOUND.wireName,
                stringResource(R.string.detection_filter_tamper) to EventKind.TAMPER.wireName,
            ).forEach { (label, wireName) ->
                TabChip(label = label, selected = typeFilter == wireName) { onTypeFilter(wireName) }
            }
        }
        // Read-state chips: the triage facet (the unread count rides along).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TabChip(
                label = stringResource(R.string.detection_read_all),
                selected = readState == READ_ALL,
            ) { onReadState(READ_ALL) }
            TabChip(
                label = stringResource(R.string.detection_read_unread) + " · $unread",
                selected = readState == READ_UNREAD,
            ) { onReadState(READ_UNREAD) }
            TabChip(
                label = stringResource(R.string.detection_read_read),
                selected = readState == READ_READ,
            ) { onReadState(READ_READ) }
        }
        OutlinedTextField(
            value = search,
            onValueChange = onSearch,
            placeholder = { Text(stringResource(R.string.detection_search_hint)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )

        // Zone/label chips from the loaded rows' union (the facets a page
        // can actually offer; older pages widen the union as they load).
        val zoneUnion = remember(events) {
            events.flatMap { it.zones }.distinct().sorted()
        }
        if (zoneUnion.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                zoneUnion.forEach { zone ->
                    FilterChip(
                        selected = zone in selectedZones,
                        onClick = { onToggleZone(zone) },
                        label = { Text(zone) },
                    )
                }
            }
        }
        val labelUnion = remember(events) {
            events.flatMap { it.labels }.distinct().sorted()
        }
        if (labelUnion.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                labelUnion.forEach { label ->
                    FilterChip(
                        selected = label in selectedLabels,
                        onClick = { onToggleLabel(label) },
                        label = { Text(label) },
                    )
                }
            }
        }

        // Sort direction + ML-gate verdict facets.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TabChip(
                label = stringResource(R.string.detection_sort_newest),
                selected = newestFirst,
            ) { onNewestFirst(true) }
            TabChip(
                label = stringResource(R.string.detection_sort_oldest),
                selected = !newestFirst,
            ) { onNewestFirst(false) }
            listOf(
                stringResource(R.string.detection_gate_all) to "",
                stringResource(R.string.detection_gate_passed) to "passed",
                stringResource(R.string.detection_gate_no_verdict) to "no_verdict",
                stringResource(R.string.detection_gate_off) to "off",
            ).forEach { (label, value) ->
                TabChip(label = label, selected = gateFilter == value) { onGateFilter(value) }
            }
        }
        // Media-presence toggles + day presets / custom range.
        var pickingFrom by remember { mutableStateOf(false) }
        var pickingTo by remember { mutableStateOf(false) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = hasClipOnly,
                onClick = { onHasClipOnly(!hasClipOnly) },
                label = { Text(stringResource(R.string.detection_has_clip)) },
            )
            FilterChip(
                selected = hasPhotoOnly,
                onClick = { onHasPhotoOnly(!hasPhotoOnly) },
                label = { Text(stringResource(R.string.detection_has_photo)) },
            )
            listOf(
                stringResource(R.string.detection_day_all) to "",
                stringResource(R.string.detection_day_today) to "today",
                stringResource(R.string.detection_day_yesterday) to "yesterday",
            ).forEach { (label, value) ->
                TabChip(label = label, selected = dayPreset == value) { onDayPreset(value) }
            }
            TextButton(onClick = { pickingFrom = true }) {
                Text(if (fromDay.isNotEmpty()) fromDay else stringResource(R.string.detection_date_from))
            }
            TextButton(onClick = { pickingTo = true }) {
                Text(if (toDay.isNotEmpty()) toDay else stringResource(R.string.detection_date_to))
            }
        }
        if (pickingFrom || pickingTo) {
            val isFrom = pickingFrom
            val currentDay = if (isFrom) fromDay else toDay
            val pickerState = rememberDatePickerState(
                initialSelectedDateMillis = currentDay.takeIf { it.isNotEmpty() }?.let { dayToPickerMillis(it) },
            )
            DatePickerDialog(
                onDismissRequest = {
                    pickingFrom = false
                    pickingTo = false
                },
                confirmButton = {
                    TextButton(onClick = {
                        pickerState.selectedDateMillis?.let { millis ->
                            val day = pickerMillisToDay(millis)
                            if (isFrom) onFromDay(day) else onToDay(day)
                        }
                        pickingFrom = false
                        pickingTo = false
                    }) {
                        Text(stringResource(android.R.string.ok))
                    }
                },
            ) {
                DatePicker(state = pickerState)
            }
        }
        // Dispatched-action chips from the loaded rows' union.
        val actionUnion = remember(events) {
            events.flatMap { it.dispatchedActions }.distinct().sorted()
        }
        if (actionUnion.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                actionUnion.forEach { action ->
                    FilterChip(
                        selected = action in selectedActions,
                        onClick = { onToggleAction(action) },
                        label = { Text(action) },
                    )
                }
            }
        }
        if (unread > 0) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onAckMatching) {
                    Text(stringResource(R.string.detection_ack_matching))
                }
            }
        }

        if (error != null) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.detection_error_title),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            text = localizedEventError(error) ?: error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                    TextButton(onClick = onRefresh) {
                        Text(stringResource(R.string.detection_retry))
                    }
                }
            }
        }

        PullToRefreshBox(
            isRefreshing = loading,
            onRefresh = onRefresh,
            modifier = Modifier.fillMaxSize(),
        ) {
            when {
                loading && events.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = stringResource(R.string.detection_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                events.isEmpty() -> {
                    Text(
                        text = stringResource(
                            if (hasActiveFilters) R.string.detection_no_match else R.string.detection_empty,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(events, key = { it.id }) { event ->
                            DetectionEventRow(
                                event = event,
                                selected = event.id in selectedIds,
                                selectionMode = selectedIds.isNotEmpty(),
                                onClick = {
                                    if (selectedIds.isNotEmpty()) {
                                        onToggleSelected(event.id)
                                    } else {
                                        onOpenEvent(event.id)
                                    }
                                },
                                onLongClick = {
                                    if (event.id in selectedIds) onToggleSelected(event.id) else onEnterSelection(event.id)
                                },
                                onOpenMedia = onOpenMedia,
                            )
                        }
                        item {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.detection_showing_of,
                                        events.size,
                                        total,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (events.size < total) {
                                    TextButton(onClick = onLoadOlder, enabled = !loading) {
                                        Text(stringResource(R.string.detection_load_older))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** One event: snapshot thumbnail, kind, time, value/gate diagnostics, zone/ML labels, actions, linked media. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DetectionEventRow(
    event: DetectionEvent,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onOpenMedia: (String) -> Unit,
) {
    val timestampFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
    val acknowledged = event.acknowledgedAtMs != null
    Surface(
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val bitmap = remember(event.id, event.snapshotJpegBase64) {
                event.snapshotJpegBase64?.let { decodeSnapshot(it) }
            }
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.detection_snapshot_cd, event.type),
                    modifier = Modifier
                        .size(width = 84.dp, height = 64.dp)
                        .clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.size(width = 84.dp, height = 64.dp),
                ) {}
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .alpha(if (acknowledged && !selected) 0.55f else 1f),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!acknowledged) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape),
                        ) {
                            Surface(
                                color = MaterialTheme.colorScheme.primary,
                                shape = CircleShape,
                                modifier = Modifier.size(8.dp),
                            ) {}
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(
                        text = event.type.replaceFirstChar { it.uppercase(Locale.getDefault()) },
                        style = MaterialTheme.typography.titleSmallEmphasized,
                    )
                }
                Text(
                    text = timestampFormat.format(Date(event.timestampMs)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                event.value?.let { value ->
                    Text(
                        text = stringResource(
                            R.string.detection_value_line,
                            formatEventValue(event.type, value),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (event.zones.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.detection_zones, event.zones.joinToString(", ")),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (event.labels.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.detection_ml_labels, event.labels.joinToString(", ")),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (event.dispatchedActions.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.detection_actions, event.dispatchedActions.joinToString(", ")),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // Diagnostics worth a line of their own: a gate that had no
                // verdict (or was off), and the session's duration when known.
                val gateOutcome = event.gateOutcome
                if (gateOutcome == "no_verdict" || gateOutcome == "off") {
                    Text(
                        text = stringResource(R.string.detection_gate_line, gateOutcome),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                event.durationMs?.let { duration ->
                    Text(
                        text = stringResource(
                            R.string.detection_duration_line,
                            formatDurationSeconds(duration),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                // One line per clip: a session that kept going recorded several.
                // Each line opens the viewer (the clip's number in the media
                // id space the viewer route resolves).
                val clips = event.everyClip()
                clips.forEachIndexed { index, clip ->
                    val label = if (clips.size > 1) {
                        stringResource(R.string.detection_clip_n, index + 1, clip.clipFileName)
                    } else {
                        stringResource(R.string.detection_clip, clip.clipFileName)
                    }
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickableMedia { onOpenMedia(clip.clipMediaId.toString()) },
                    )
                }
                // The photo the event took, once it has saved and linked back.
                val photoId = event.photoId
                val photoFileName = event.photoFileName
                if (photoId != null && photoFileName != null) {
                    Text(
                        text = stringResource(R.string.detection_photo, photoFileName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickableMedia { onOpenMedia(photoId) },
                    )
                }
            }
        }
    }
}

/** A tappable media line inside an already-clickable row (consumes its own tap). */
private fun Modifier.clickableMedia(onClick: () -> Unit): Modifier = clickable(onClick = onClick)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SuppressedTab(
    source: SuppressedSource,
    onClearRequest: () -> Unit,
) {
    val episodes by source.episodes.collectAsState()
    val loading by source.isLoading.collectAsState()
    val error by source.error.collectAsState()
    var enlargedEpisode by remember { mutableStateOf<SuppressedEpisode?>(null) }

    enlargedEpisode?.let { episode ->
        SuppressedSnapshotDialog(source = source, episode = episode) { enlargedEpisode = null }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        if (source.canClear) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = onClearRequest) {
                    Text(stringResource(R.string.detection_suppressed_clear))
                }
            }
        }
        if (error != null) {
            Text(
                text = localizedEventError(error) ?: "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        PullToRefreshBox(
            isRefreshing = loading,
            onRefresh = { source.refresh() },
            modifier = Modifier.fillMaxSize(),
        ) {
            when {
                loading && episodes.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = stringResource(R.string.detection_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                episodes.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.detection_suppressed_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(episodes, key = { it.id }) { episode ->
                            SuppressedEpisodeRow(
                                source = source,
                                episode = episode,
                                onClick = { enlargedEpisode = episode },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SuppressedEpisodeRow(
    source: SuppressedSource,
    episode: SuppressedEpisode,
    onClick: () -> Unit,
) {
    val timestampFormat = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }
    var snapshotBase64 by remember(episode.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(episode.id) { snapshotBase64 = source.snapshotBase64(episode.id) }
    val bitmap = remember(episode.id, snapshotBase64) {
        snapshotBase64?.let { decodeSnapshot(it) }
    }
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.detection_snapshot_cd, "suppressed"),
                    modifier = Modifier
                        .size(width = 84.dp, height = 64.dp)
                        .clip(RoundedCornerShape(8.dp)),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.size(width = 84.dp, height = 64.dp),
                ) {}
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = timestampFormat.format(Date(episode.timestampMs)),
                    style = MaterialTheme.typography.titleSmallEmphasized,
                )
                if (episode.labels.isNotEmpty()) {
                    Text(
                        text = stringResource(
                            R.string.detection_suppressed_labels,
                            episode.labels.entries.joinToString(", ") { (label, score) ->
                                "$label ${formatScore(score)}"
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (episode.zones.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.detection_zones, episode.zones.joinToString(", ")),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val changed = episode.changedCells
                val threshold = episode.threshold
                if (changed != null && threshold != null) {
                    Text(
                        text = stringResource(
                            R.string.detection_suppressed_changed,
                            changed,
                            formatScore(threshold),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/** The tapped suppressed episode's snapshot at full width; tap to dismiss. */
@Composable
private fun SuppressedSnapshotDialog(
    source: SuppressedSource,
    episode: SuppressedEpisode,
    onDismiss: () -> Unit,
) {
    var snapshotBase64 by remember(episode.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(episode.id) { snapshotBase64 = source.snapshotBase64(episode.id) }
    val bitmap = remember(episode.id, snapshotBase64) {
        snapshotBase64?.let { decodeSnapshot(it) }
    }
    if (bitmap == null) return
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(12.dp)) {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = stringResource(R.string.detection_snapshot_enlarge_cd),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickableMedia(onClick = onDismiss),
                contentScale = ContentScale.FillWidth,
            )
        }
    }
}

private fun decodeSnapshot(base64: String): Bitmap? = runCatching {
    val bytes = Base64.decode(base64, Base64.DEFAULT)
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}.getOrNull()
