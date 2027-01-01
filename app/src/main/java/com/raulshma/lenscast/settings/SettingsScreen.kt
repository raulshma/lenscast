package com.raulshma.lenscast.settings

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.raulshma.lenscast.R
import com.raulshma.lenscast.camera.CameraSettingsEditor
import com.raulshma.lenscast.camera.model.CameraDashboardPolicy
import com.raulshma.lenscast.camera.model.CameraSettings
import com.raulshma.lenscast.camera.model.FocusMode
import com.raulshma.lenscast.camera.model.GridStyle
import com.raulshma.lenscast.camera.model.PhotoAspectRatio
import com.raulshma.lenscast.camera.model.PhotoCapturePlan
import com.raulshma.lenscast.camera.model.PhotoResolution
import com.raulshma.lenscast.camera.model.QuickSettingCatalog
import com.raulshma.lenscast.camera.model.QuickSettingEditor
import com.raulshma.lenscast.camera.model.QuickSettingRanges
import com.raulshma.lenscast.camera.model.QuickSettingType
import com.raulshma.lenscast.camera.model.SelfTimerMode
import com.raulshma.lenscast.camera.model.WhiteBalance
import com.raulshma.lenscast.camera.model.chipLabel
import com.raulshma.lenscast.data.cameraSettingsPref
import com.raulshma.lenscast.data.geotagEnabledPref
import com.raulshma.lenscast.data.gridStylePref
import com.raulshma.lenscast.data.histogramEnabledPref
import com.raulshma.lenscast.data.mediaEncryptionEnabledPref
import com.raulshma.lenscast.data.peakingEnabledPref
import com.raulshma.lenscast.data.photoAspectRatioPref
import com.raulshma.lenscast.data.photoJpegQualityPref
import com.raulshma.lenscast.data.skinSmoothingPercentPref
import com.raulshma.lenscast.data.photoMaximizeQualityPref
import com.raulshma.lenscast.data.photoResolutionPref
import com.raulshma.lenscast.data.rawCaptureEnabledPref
import com.raulshma.lenscast.data.selfTimerPref
import com.raulshma.lenscast.data.showPreviewPref
import com.raulshma.lenscast.data.spiritLevelEnabledPref
import com.raulshma.lenscast.data.zebrasEnabledPref
import com.raulshma.lenscast.ui.components.LensCastSectionCard

/**
 * The settings screen's dropdown wiring, read off the Quick Setting Catalog's
 * chips editors: the exact option list (and the exact selected-name string
 * the catalog's write transform parses back) that the camera screen's sheet
 * offers, resolved against the device's live ranges. Labels render through
 * the catalog's default chip-label rule — the sheet's night-vision display
 * names stay the camera screen's.
 */
internal fun chipOptions(type: QuickSettingType, ranges: QuickSettingRanges): List<String> =
    chipsEditor(type).options(ranges)

/** The catalog's selected-name for the current settings — what the write path parses back. */
internal fun chipSelected(type: QuickSettingType, settings: CameraSettings): String =
    chipsEditor(type).selected(settings)

private fun chipsEditor(type: QuickSettingType): QuickSettingEditor.Chips =
    QuickSettingCatalog.descriptorFor(type).editor as QuickSettingEditor.Chips

@Composable
fun CameraSettingsScreen(
    onNavigateBack: () -> Unit,
    onNavigateToAppSettings: () -> Unit = {},
    source: SettingsSource,
) {
    val context = LocalContext.current
    // Re-read on every resume: returning from the system battery-optimization
    // dialog changes the switch's truth without recomposing this screen. The
    // same ON_RESUME refresh the app-settings screen runs — both screens
    // mirror _isIgnoringBatteryOptimizations, so both refresh it the same way
    // through the source's refreshBatteryOptimizationStatus().
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) source.refreshBatteryOptimizationStatus()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val settings by source.settings.collectAsState()
    val capabilities = source.capabilities
    val zoomRange by source.availableZoomRange.collectAsState()
    val exposureRange by source.availableExposureRange.collectAsState()
    val isoRange by source.availableIsoRange.collectAsState()
    val deviceRanges = remember(isoRange, zoomRange, exposureRange) {
        QuickSettingRanges(iso = isoRange, zoom = zoomRange, exposure = exposureRange)
    }
    val showPreview = source.rememberSetting(showPreviewPref)
    val gridStyle = source.rememberSetting(gridStylePref)
    val selfTimer = source.rememberSetting(selfTimerPref)
    val spiritLevelEnabled = source.rememberSetting(spiritLevelEnabledPref)
    val histogramEnabled = source.rememberSetting(histogramEnabledPref)
    val zebrasEnabled = source.rememberSetting(zebrasEnabledPref)
    val peakingEnabled = source.rememberSetting(peakingEnabledPref)
    val photoJpegQuality = source.rememberSetting(photoJpegQualityPref)
    val skinSmoothingPercent = source.rememberSetting(skinSmoothingPercentPref)
    val photoMaximizeQuality = source.rememberSetting(photoMaximizeQualityPref)
    val rawCaptureEnabled = source.rememberSetting(rawCaptureEnabledPref)
    val photoAspectRatio = source.rememberSetting(photoAspectRatioPref)
    val photoResolution = source.rememberSetting(photoResolutionPref)
    val rawCaptureSupported by source.isRawCaptureSupported.collectAsState()
    val mediaEncryptionEnabled = source.rememberSetting(mediaEncryptionEnabledPref)
    val geotagEnabled = source.rememberSetting(geotagEnabledPref)

    // Opt-in GPS geotag: the runtime ask happens only on the setting's
    // enable transition, never at launch — the same point-of-need pattern
    // as the camera screen's first-launch POST_NOTIFICATIONS pass. The
    // enable persists only on the launcher's grant; a denial leaves the
    // setting off, so the degraded credit-only EXIF mode stays an explicit
    // legacy state (flagged by the caption below) instead of something the
    // toggle can silently fall into.
    var locationGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.ACCESS_COARSE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        locationGranted = granted
        if (granted) geotagEnabled.set(true)
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        snackbarHost = { SettingsWriteFeedback(source) },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            MediumFlexibleTopAppBar(
                title = { Text(stringResource(R.string.settings_camera_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.nav_back),
                        )
                    }
                },
                actions = {
                    TextButton(onClick = onNavigateToAppSettings) {
                        Text(stringResource(R.string.settings_app_title))
                    }
                    // The Reset is a device-side write: viewer pairings hide
                    // it (the P4/P5 hide-write decision).
                    if (capabilities.canEdit) {
                        TextButton(onClick = { source.resetToDefaults() }) {
                            Text(stringResource(R.string.settings_reset), color = MaterialTheme.colorScheme.error)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface,
                    actionIconContentColor = MaterialTheme.colorScheme.onSurface,
                ),
                scrollBehavior = scrollBehavior,
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // The viewer-role banner: the device-side sections below render
            // their controls disabled (values still shown) and their writes
            // are gated at the source (they no-op) — the banner says why —
            // the companion System tab's single-homed copy. Viewer-local
            // lanes (display, viewfinder aids) stay interactive.
            if (!capabilities.canEdit) {
                item {
                    Text(
                        text = stringResource(R.string.companion_system_settings_read_only),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item {
                DisplaySettingsSection(
                    showPreview = showPreview,
                )
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_section_exposure)) {
                    // Device-side editing: the controls below carry the
                    // camera section's wire values, so a viewer renders them
                    // disabled (values still shown); interactive only when
                    // capabilities.canEdit.
                    val canEdit = capabilities.canEdit
                    SliderSetting(
                        commitOnRelease = source.writeStatus != null,
                        title = stringResource(R.string.settings_exposure_compensation),
                        value = settings.exposureCompensation.toFloat(),
                        range = exposureRange.start.toFloat()..exposureRange.endInclusive.toFloat(),
                        onValueChange = { source.updateQuickSetting(QuickSettingType.EXPOSURE, it) },
                        enabled = canEdit,
                    )
                    DropdownSetting(
                        title = stringResource(R.string.settings_iso),
                        options = chipOptions(QuickSettingType.ISO, deviceRanges),
                        selected = chipSelected(QuickSettingType.ISO, settings),
                        onSelect = { source.updateQuickSetting(QuickSettingType.ISO, it) },
                        enabled = canEdit,
                    )
                }
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_section_focus)) {
                    val canEdit = capabilities.canEdit
                    DropdownSetting(
                        title = stringResource(R.string.settings_focus_mode),
                        options = chipOptions(QuickSettingType.FOCUS, deviceRanges),
                        selected = chipSelected(QuickSettingType.FOCUS, settings),
                        onSelect = { source.updateQuickSetting(QuickSettingType.FOCUS, it) },
                        enabled = canEdit,
                    )
                    if (settings.focusMode == FocusMode.MANUAL) {
                        SliderSetting(
                            commitOnRelease = source.writeStatus != null,
                            title = stringResource(R.string.settings_focus_distance),
                            value = settings.focusDistance ?: 0f,
                            range = QuickSettingCatalog.focusDistanceRange(),
                            onValueChange = { source.edit(cameraSettingsPref) { s -> s.copy(focusDistance = it) } },
                            enabled = canEdit,
                        )
                    }
                }
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_white_balance)) {
                    val canEdit = capabilities.canEdit
                    DropdownSetting(
                        title = stringResource(R.string.settings_white_balance),
                        options = chipOptions(QuickSettingType.WHITE_BALANCE, deviceRanges),
                        selected = chipSelected(QuickSettingType.WHITE_BALANCE, settings),
                        onSelect = { source.updateQuickSetting(QuickSettingType.WHITE_BALANCE, it) },
                        enabled = canEdit,
                    )
                    if (settings.whiteBalance == WhiteBalance.MANUAL) {
                        SliderSetting(
                            commitOnRelease = source.writeStatus != null,
                            title = stringResource(R.string.settings_color_temperature),
                            value = (settings.colorTemperature ?: CameraSettings.DEFAULT_COLOR_TEMPERATURE_K).toFloat(),
                            range = QuickSettingCatalog.colorTemperatureRange(),
                            onValueChange = { source.edit(cameraSettingsPref) { s -> s.copy(colorTemperature = it.toInt()) } },
                            enabled = canEdit,
                        )
                    }
                }
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_section_lens)) {
                    SliderSetting(
                        commitOnRelease = source.writeStatus != null,
                        title = stringResource(R.string.settings_zoom),
                        value = settings.zoomRatio,
                        range = zoomRange,
                        onValueChange = { source.updateQuickSetting(QuickSettingType.ZOOM, it) },
                        enabled = capabilities.canEdit,
                    )
                }
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_section_capture)) {
                    val canEdit = capabilities.canEdit
                    DropdownSetting(
                        title = stringResource(R.string.settings_resolution),
                        options = chipOptions(QuickSettingType.RESOLUTION, deviceRanges),
                        selected = chipSelected(QuickSettingType.RESOLUTION, settings),
                        onSelect = { source.updateQuickSetting(QuickSettingType.RESOLUTION, it) },
                        enabled = canEdit,
                    )
                    SliderSetting(
                        commitOnRelease = source.writeStatus != null,
                        title = stringResource(R.string.settings_frame_rate),
                        value = settings.frameRate.toFloat(),
                        range = QuickSettingCatalog.frameRateRange(),
                        onValueChange = { source.updateQuickSetting(QuickSettingType.FRAME_RATE, it) },
                        enabled = canEdit,
                    )
                    DropdownSetting(
                        title = stringResource(R.string.settings_hdr),
                        options = chipOptions(QuickSettingType.HDR, deviceRanges),
                        selected = chipSelected(QuickSettingType.HDR, settings),
                        onSelect = { source.updateQuickSetting(QuickSettingType.HDR, it) },
                        enabled = canEdit,
                    )
                }
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_section_video)) {
                    SwitchSetting(
                        title = stringResource(R.string.settings_image_stabilization),
                        checked = settings.stabilization,
                        onCheckedChange = { source.updateQuickSetting(QuickSettingType.STABILIZATION, it) },
                        enabled = capabilities.canEdit,
                    )
                    // Skin smoothing (issue #49): one shared strength for
                    // live streams, recordings, and photos; 0 is off.
                    SmoothingSetting(source, skinSmoothingPercent)
                }
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_section_viewfinder_aids)) {
                    DropdownSetting(
                        title = stringResource(R.string.settings_grid_overlay),
                        options = GridStyle.entries.map { it.name },
                        selected = gridStyle.value.name,
                        onSelect = { source.updateGridStyle(it) }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    DropdownSetting(
                        title = stringResource(R.string.settings_self_timer),
                        options = SelfTimerMode.entries.map { it.name },
                        selected = selfTimer.value.name,
                        onSelect = { source.updateSelfTimer(it) }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SwitchSetting(
                        title = stringResource(R.string.settings_spirit_level),
                        checked = spiritLevelEnabled.value,
                        onCheckedChange = { spiritLevelEnabled.set(it) }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SwitchSetting(
                        title = stringResource(R.string.settings_histogram),
                        checked = histogramEnabled.value,
                        onCheckedChange = { histogramEnabled.set(it) }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SwitchSetting(
                        title = stringResource(R.string.settings_exposure_zebras),
                        checked = zebrasEnabled.value,
                        onCheckedChange = { zebrasEnabled.set(it) }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SwitchSetting(
                        title = stringResource(R.string.settings_focus_peaking),
                        checked = peakingEnabled.value,
                        onCheckedChange = { peakingEnabled.set(it) }
                    )
                }
            }

            if (capabilities.photoCaptureSection) item {
                val canEdit = capabilities.canEdit
                SettingsSection(title = stringResource(R.string.settings_section_photo_capture)) {
                    SliderSetting(
                        commitOnRelease = source.writeStatus != null,
                        title = stringResource(R.string.settings_jpeg_quality),
                        value = photoJpegQuality.value.toFloat(),
                        range = PhotoCapturePlan.PHOTO_JPEG_QUALITY_MIN.toFloat()..
                                PhotoCapturePlan.PHOTO_JPEG_QUALITY_MAX.toFloat(),
                        onValueChange = { photoJpegQuality.set(it.toInt()) },
                        enabled = canEdit,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.settings_photo_resolution),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PhotoResolution.entries.forEach { resolution ->
                            FilterChip(
                                label = photoResolutionChipLabel(resolution),
                                selected = resolution == photoResolution.value,
                                onClick = { photoResolution.set(resolution) },
                                enabled = canEdit,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.settings_photo_aspect_ratio),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PhotoAspectRatio.entries.forEach { aspect ->
                            FilterChip(
                                label = photoAspectChipLabel(aspect),
                                selected = aspect == photoAspectRatio.value,
                                onClick = { photoAspectRatio.set(aspect) },
                                enabled = canEdit,
                            )
                        }
                    }
                    // "Full sensor" at 16:9 is the sensor's widest crop, not
                    // the whole sensor: only 4:3 keeps every row. Said here
                    // so the default pair doesn't read as more than it is.
                    if (photoResolution.value == PhotoResolution.MAX && photoAspectRatio.value == PhotoAspectRatio.R16_9) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.settings_photo_full_sensor_crop),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    SwitchSetting(
                        title = stringResource(R.string.settings_maximize_quality),
                        checked = photoMaximizeQuality.value,
                        onCheckedChange = { photoMaximizeQuality.set(it) },
                        enabled = canEdit,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SwitchSetting(
                        title = stringResource(R.string.settings_raw_jpeg),
                        checked = rawCaptureEnabled.value,
                        onCheckedChange = { rawCaptureEnabled.set(it) },
                        enabled = canEdit,
                    )
                    if (rawCaptureEnabled.value && !rawCaptureSupported) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.settings_raw_unsupported),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else if (rawCaptureEnabled.value && mediaEncryptionEnabled.value) {
                        // The encrypted destination promotes only the JPEG
                        // and drops the DNG it just captured, so a RAW
                        // request under encryption yields no RAW file —
                        // says so instead of degrading silently.
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.settings_raw_encrypted),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (capabilities.geotagRow) {
                        Spacer(modifier = Modifier.height(8.dp))
                        SwitchSetting(
                            title = stringResource(R.string.settings_gps_geotag),
                            checked = geotagEnabled.value,
                            onCheckedChange = { enabled ->
                                // Enabling without the location permission asks
                                // first and persists only on grant; a denial
                                // leaves the setting off. Disabling (and enabling
                                // with the permission already in hand) persists
                                // immediately.
                                if (enabled && !locationGranted) {
                                    locationPermissionLauncher.launch(
                                        Manifest.permission.ACCESS_COARSE_LOCATION
                                    )
                                } else {
                                    geotagEnabled.set(enabled)
                                }
                            }
                        )
                        // The legacy degraded state: geotag persisted on but the
                        // permission never granted (or since revoked) — captures
                        // fall back to credit-only EXIF. Says so instead of
                        // degrading silently.
                        if (geotagEnabled.value && !locationGranted) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.settings_gps_geotag_degraded),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_section_night_vision)) {
                    DropdownSetting(
                        title = stringResource(R.string.settings_mode),
                        options = chipOptions(QuickSettingType.NIGHT_VISION, deviceRanges),
                        selected = chipSelected(QuickSettingType.NIGHT_VISION, settings),
                        onSelect = { source.updateQuickSetting(QuickSettingType.NIGHT_VISION, it) },
                        enabled = capabilities.canEdit,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(QuickSettingCatalog.nightVisionDescriptionRes(settings.nightVisionMode)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_section_scene)) {
                    val selectedScene = settings.sceneMode?.let {
                        com.raulshma.lenscast.camera.CameraSettingsEditor.parseSceneMode(it)
                    } ?: "OFF"
                    DropdownSetting(
                        title = stringResource(R.string.settings_scene_mode),
                        options = QuickSettingCatalog.sceneModeOptions,
                        selected = selectedScene,
                        onSelect = { scene -> source.edit(cameraSettingsPref) { s -> s.copy(sceneMode = CameraSettingsEditor.parseSceneMode(scene)) } },
                        enabled = capabilities.canEdit,
                    )
                }
            }
        }
    }
}

@Composable
fun SettingsSection(
    title: String,
    content: @Composable () -> Unit,
) {
    LensCastSectionCard(title = title) {
        content()
    }
}

@Composable
internal fun SmoothingSetting(source: SettingsSource, skinSmoothingPercent: SettingHandle<Int>) {
    SliderSetting(
        commitOnRelease = source.writeStatus != null,
        title = stringResource(QuickSettingCatalog.smoothingTitle),
        value = skinSmoothingPercent.value.toFloat(),
        range = QuickSettingCatalog.smoothingRange,
        steps = QuickSettingCatalog.smoothingSteps,
        onValueChange = { skinSmoothingPercent.set(it.toInt()) },
        enabled = source.capabilities.canEdit,
    )
    Text(
        text = stringResource(R.string.settings_skin_smoothing_desc),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
fun SliderSetting(
    title: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    steps: Int = 0,
    enabled: Boolean = true,
    commitOnRelease: Boolean = false,
    zeroLabel: String? = null,
) {
    // Each remote write takes a serialized GET + PUT. Keep a drag responsive
    // without queueing a network round trip for every pointer move.
    var draft by remember(range, enabled, commitOnRelease) { mutableStateOf<Float?>(null) }
    val displayed = draft ?: value
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = if (displayed == 0f && zeroLabel != null) zeroLabel else CameraDashboardPolicy.sliderValueLabel(displayed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                fontFamily = FontFamily.Monospace,
            )
        }
        Slider(
            value = displayed,
            onValueChange = { if (commitOnRelease) draft = it else onValueChange(it) },
            onValueChangeFinished = {
                draft?.let { if (it != value) onValueChange(it) }
                draft = null
            },
            valueRange = range,
            steps = steps,
            enabled = enabled,
            colors = SliderDefaults.colors(
                activeTrackColor = MaterialTheme.colorScheme.primary
            )
        )
    }
}

/**
 * The display name for a dropdown's wire option — the one resource map from
 * wire value to localized chip text, replacing the raw uppercase enum
 * spellings the dropdowns used to show. The wire value itself is untouched:
 * it stays the storage key, the `selected` comparison, and the value the
 * write path parses back, so only the DISPLAY routes through resources.
 * Anything without a mapping (numeric ISO stops, the NV* pixel formats,
 * audio device names, already-localized labels) falls back to the catalog's
 * underscore-to-space rule, exactly as before.
 */
@Composable
internal fun dropdownOptionLabel(option: String): String = when (option) {
    // Shared mode verdicts
    "Auto", "AUTO" -> stringResource(R.string.option_auto)
    // BindAddressSetting modes (issue #44) — the wire values are the
    // ServerBindPolicy preset spellings plus the "custom" UI mode word.
    "all" -> stringResource(R.string.option_bind_all)
    "loopback" -> stringResource(R.string.option_bind_loopback)
    "custom" -> stringResource(R.string.option_bind_custom)
    "OFF" -> stringResource(R.string.option_off)
    "ON" -> stringResource(R.string.option_on)
    // FocusMode
    "MANUAL" -> stringResource(R.string.option_manual)
    "MACRO" -> stringResource(R.string.option_macro)
    "CONTINUOUS_PICTURE" -> stringResource(R.string.option_continuous_picture)
    "CONTINUOUS_VIDEO" -> stringResource(R.string.option_continuous_video)
    // WhiteBalance
    "DAYLIGHT" -> stringResource(R.string.option_daylight)
    "CLOUDY" -> stringResource(R.string.option_cloudy)
    "INDOOR" -> stringResource(R.string.option_indoor)
    "FLUORESCENT" -> stringResource(R.string.option_fluorescent)
    // Resolution
    "SD_480P" -> stringResource(R.string.option_sd_480p)
    "HD_720P" -> stringResource(R.string.option_hd_720p)
    "FHD_1080P" -> stringResource(R.string.option_fhd_1080p)
    "QHD_1440P" -> stringResource(R.string.option_qhd_1440p)
    "UHD_4K" -> stringResource(R.string.option_uhd_4k)
    // GridStyle
    "GRID_3X3" -> stringResource(R.string.option_grid_3x3)
    "GRID_4X4" -> stringResource(R.string.option_grid_4x4)
    "GOLDEN_RATIO" -> stringResource(R.string.option_golden_ratio)
    // SelfTimerMode
    "S3" -> stringResource(R.string.option_s3)
    "S10" -> stringResource(R.string.option_s10)
    // Scene modes
    "ACTION" -> stringResource(R.string.option_action)
    "BARCODE" -> stringResource(R.string.option_barcode)
    "BEACH" -> stringResource(R.string.option_beach)
    "CANDLELIGHT" -> stringResource(R.string.option_candlelight)
    "FACE_PRIORITY" -> stringResource(R.string.option_face_priority)
    "HIGH_SPEED_VIDEO" -> stringResource(R.string.option_high_speed_video)
    "LANDSCAPE" -> stringResource(R.string.option_landscape)
    "NIGHT" -> stringResource(R.string.option_night)
    "NIGHT_PORTRAIT" -> stringResource(R.string.option_night_portrait)
    "PARTY" -> stringResource(R.string.option_party)
    "PORTRAIT" -> stringResource(R.string.option_portrait)
    "SNOW" -> stringResource(R.string.option_snow)
    "SPORTS" -> stringResource(R.string.option_sports)
    "THEATRE" -> stringResource(R.string.option_theatre)
    "HDR" -> stringResource(R.string.option_hdr)
    "SUNSET" -> stringResource(R.string.option_sunset)
    "FIREWORKS" -> stringResource(R.string.option_fireworks)
    "STEADYPHOTO" -> stringResource(R.string.option_steady_photo)
    else -> chipLabel(option)
}

@Composable
fun DropdownSetting(
    title: String,
    options: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    enabled: Boolean = true,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(bottom = 6.dp)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            options.forEach { option ->
                FilterChip(
                    label = dropdownOptionLabel(option),
                    selected = option == selected,
                    onClick = { onSelect(option) },
                    enabled = enabled,
                )
            }
        }
    }
}

@Composable
fun SwitchSetting(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    description: String? = null,
    enabled: Boolean = true,
    titleStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyMedium,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = titleStyle,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (description != null) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

/** The aspect chips' labels: the two ratios are universal camera shorthand — "4:3", "16:9". */
@Composable
internal fun photoAspectChipLabel(aspect: PhotoAspectRatio): String = when (aspect) {
    PhotoAspectRatio.R4_3 -> stringResource(R.string.settings_photo_aspect_4_3)
    PhotoAspectRatio.R16_9 -> stringResource(R.string.settings_photo_aspect_16_9)
}

@Composable
internal fun photoResolutionChipLabel(resolution: PhotoResolution): String = when (resolution) {
    PhotoResolution.MAX -> stringResource(R.string.settings_photo_resolution_max)
    PhotoResolution.MATCH_STREAM -> stringResource(R.string.settings_photo_resolution_match_stream)
}

@Composable
fun FilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.medium
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
            else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun SettingsWriteFeedback(source: SettingsSource) {
    val status by (source.writeStatus ?: return).collectAsState()
    if (status.failed) {
        androidx.compose.material3.Snackbar(
            modifier = Modifier.padding(12.dp),
            action = {
                TextButton(onClick = source::dismissWriteFailure) {
                    Text(stringResource(android.R.string.ok))
                }
            },
        ) { Text(stringResource(R.string.companion_write_failed)) }
    } else if (status.pending > 0) {
        androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
