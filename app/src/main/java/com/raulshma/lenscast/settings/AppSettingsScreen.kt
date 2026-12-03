package com.raulshma.lenscast.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.DisposableEffect
import com.raulshma.lenscast.AppGraph
import com.raulshma.lenscast.R
import com.raulshma.lenscast.streaming.rtsp.RtspInputFormat
import com.raulshma.lenscast.streaming.rtmp.RtmpStatus
import com.raulshma.lenscast.streaming.rtmp.RtmpUrl
import com.raulshma.lenscast.streaming.srt.SrtStats
import com.raulshma.lenscast.streaming.srt.SrtStatus
import com.raulshma.lenscast.streaming.srt.SrtUrl
import com.raulshma.lenscast.streaming.whip.WhipStatus
import com.raulshma.lenscast.streaming.whip.WhipUrl
import com.raulshma.lenscast.update.UpdateViewModel
import com.raulshma.lenscast.update.model.UpdateState
import android.text.format.DateUtils
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.navigation.AppSettingsSection
import com.raulshma.lenscast.ui.components.LensCastSectionCard

// Slider spans built FROM the Settings Store's StreamDefaults clamps — the
// one home — so the UI always offers the full persisted range and can never
// drift from the store's coercion (parity-pinned by AppSettingsRangesTest).
// The web port is typed, not a slider; its bounds are StreamDefaults directly.
internal val jpegQualitySliderRange: ClosedFloatingPointRange<Float> =
    StreamDefaults.JPEG_QUALITY_MIN.toFloat()..StreamDefaults.JPEG_QUALITY_MAX.toFloat()

internal val rtspPortSliderRange: ClosedFloatingPointRange<Float> =
    StreamDefaults.RTSP_PORT_MIN.toFloat()..StreamDefaults.RTSP_PORT_MAX.toFloat()

internal val audioBitrateSliderRange: ClosedFloatingPointRange<Float> =
    StreamDefaults.AUDIO_BITRATE_MIN_KBPS.toFloat()..StreamDefaults.AUDIO_BITRATE_MAX_KBPS.toFloat()

internal val storageQuotaSliderRange: ClosedFloatingPointRange<Float> =
    StreamDefaults.STORAGE_QUOTA_MB_MIN.toFloat()..StreamDefaults.STORAGE_QUOTA_MB_MAX.toFloat()

@Composable
fun AppSettingsScreen(
    onNavigateBack: () -> Unit,
    onOpenEventLog: (() -> Unit)? = null,
    onOpenAutomation: (() -> Unit)? = null,
    /**
     * The Setup & permissions checklist's entry row — non-null only on the
     * local screen (the route is local-only; a paired device's permissions
     * are its own).
     */
    onOpenSetup: (() -> Unit)? = null,
    /**
     * The section to open the list on — the route's `section` argument,
     * which the checklist's configuration rows name. Null opens the top.
     */
    initialSection: AppSettingsSection? = null,
    source: SettingsSource,
    /**
     * The paired device's diagnostics seam — non-null ONLY on the remote
     * backend (the route's device argument built it). This is the folded
     * remote-only section's carrier: the local surface renders nothing for
     * it (parity = the local screen), the remote surface renders the legacy
     * System tab's cards beneath the settings sections.
     */
    diagnostics: com.raulshma.lenscast.companion.console.SettingsDiagnostics? = null,
) {
    val context = LocalContext.current
    val activity = context as ComponentActivity
    val app = context.applicationContext as AppGraph
    val viewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.Factory(source)
    )
    val updateViewModel: UpdateViewModel = viewModel(
        factory = UpdateViewModel.Factory(
            app.updateChecker,
            app.updateDownloader,
            app.updateInstaller,
            app.updateNotifier,
            app.settingsDataStore,
        )
    )

    // Re-read on every resume: returning from the system battery-optimization
    // dialog changes the switch's truth without recomposing this screen.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshBatteryOptimizationStatus()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val currentVersion = remember {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "unknown"
        } catch (_: Exception) {
            "unknown"
        }
    }

    val authSettings by viewModel.authSettings.collectAsState()
    val capabilities by viewModel.capabilities.collectAsState()
    val httpsEnabled by viewModel.httpsEnabled.collectAsState()
    val streamingPort by viewModel.streamingPort.collectAsState()
    val webStreamingEnabled by viewModel.webStreamingEnabled.collectAsState()
    val jpegQuality by viewModel.jpegQuality.collectAsState()
    val showPreview by viewModel.showPreview.collectAsState()
    val dynamicTheming by viewModel.dynamicThemingEnabled.collectAsState()
    val streamAudioEnabled by viewModel.streamAudioEnabled.collectAsState()
    val streamAudioBitrateKbps by viewModel.streamAudioBitrateKbps.collectAsState()
    val streamAudioChannels by viewModel.streamAudioChannels.collectAsState()
    val streamAudioEchoCancellation by viewModel.streamAudioEchoCancellation.collectAsState()
    val recordingAudioEnabled by viewModel.recordingAudioEnabled.collectAsState()
    val rtspEnabled by viewModel.rtspEnabled.collectAsState()
    val rtspPort by viewModel.rtspPort.collectAsState()
    val rtspBasicAuthCompat by viewModel.rtspBasicAuthCompat.collectAsState()
    val rtspInputFormat by viewModel.rtspInputFormat.collectAsState()
    val rtmpEnabled by viewModel.rtmpEnabled.collectAsState()
    val rtmpUrl by viewModel.rtmpUrl.collectAsState()
    val whipEnabled by viewModel.whipEnabled.collectAsState()
    val whipUrl by viewModel.whipUrl.collectAsState()
    val srtEnabled by viewModel.srtEnabled.collectAsState()
    val srtUrl by viewModel.srtUrl.collectAsState()
    val whipStunServer by viewModel.whipStunServer.collectAsState()
    val adaptiveBitrateEnabled by viewModel.adaptiveBitrateEnabled.collectAsState()
    val adaptiveEncodedBitrateEnabled by viewModel.adaptiveEncodedBitrateEnabled.collectAsState()
    val hlsDvrSegments by viewModel.hlsDvrSegments.collectAsState()
    val rtspSubStreamEnabled by viewModel.rtspSubStreamEnabled.collectAsState()
    val mdnsEnabled by viewModel.mdnsEnabled.collectAsState()
    val isIgnoringBatteryOptimizations by viewModel.isIgnoringBatteryOptimizations
    val resumeStreamsOnBoot by viewModel.resumeStreamsOnBoot.collectAsState()
    val keepAwakeEnabled by viewModel.keepAwakeEnabled.collectAsState()
    val fsiCameraResume by viewModel.fsiCameraResume.collectAsState()
    val continuousRecording by viewModel.continuousRecording.collectAsState()
    val continuousSegmentMinutes by viewModel.continuousSegmentMinutes.collectAsState()
    val ecoIdleFpsEnabled by viewModel.ecoIdleFpsEnabled.collectAsState()
    val storageQuotaMb by viewModel.storageQuotaMb.collectAsState()
    val mediaEncryptionEnabled by viewModel.mediaEncryptionEnabled.collectAsState()

    val updateState by updateViewModel.updateState.collectAsState()
    val autoCheckEnabled by updateViewModel.autoCheckEnabled.collectAsState()
    val includeBeta by updateViewModel.includeBeta.collectAsState()
    val lastCheckTime by updateViewModel.lastCheckTime.collectAsState()

    // The diagnostics export flow lives HERE — the screen destination, not
    // the diagnostics card: the card is a LazyColumn item whose disposal
    // during scrolling would cancel a card-scoped fetch and unregister the
    // picker's result callback mid-flow. Null on the local surface (the
    // section itself is remote-only).
    val export = diagnostics?.let { rememberRemoteSettingsExport(it) }

    val listState = rememberLazyListState()
    // The landing happens once per visit and is saved across recreation:
    // a rotation must not undo the user's own scrolling by landing again.
    var sectionLanded by rememberSaveable { mutableStateOf(initialSection == null) }
    LaunchedEffect(initialSection) {
        val section = initialSection ?: return@LaunchedEffect
        if (sectionLanded) return@LaunchedEffect
        listState.scrollToItemKey(section)
        sectionLanded = true
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            MediumFlexibleTopAppBar(
                title = { Text(stringResource(R.string.settings_app_title)) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.nav_back),
                        )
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
            state = listState,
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
            // lanes (display) and navigation rows stay available.
            if (!capabilities.canEdit) {
                item {
                    Text(
                        text = stringResource(R.string.companion_system_settings_read_only),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (com.raulshma.lenscast.BuildConfig.SELF_UPDATE && capabilities.selfUpdate) item {
                SettingsSection(title = stringResource(R.string.settings_section_updates)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.settings_current_version),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = currentVersion,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    if (lastCheckTime > 0) {
                        Text(
                            text = stringResource(
                                R.string.settings_last_check,
                                DateUtils.getRelativeTimeSpanString(lastCheckTime, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    SwitchSetting(
                        title = stringResource(R.string.settings_auto_check),
                        checked = autoCheckEnabled,
                        onCheckedChange = { updateViewModel.setAutoCheckEnabled(it) }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SwitchSetting(
                        title = stringResource(R.string.settings_include_beta),
                        description = stringResource(R.string.settings_include_beta_description),
                        checked = includeBeta,
                        onCheckedChange = { updateViewModel.setIncludeBeta(it) }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    when (val state = updateState) {
                        is UpdateState.Idle, is UpdateState.UpToDate -> {
                            OutlinedButton(
                                onClick = { updateViewModel.checkForUpdate() },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(stringResource(R.string.settings_check_updates))
                            }
                            if (state is UpdateState.UpToDate) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = stringResource(R.string.settings_up_to_date, state.remoteVersion),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        is UpdateState.Checking -> {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(stringResource(R.string.settings_checking), style = MaterialTheme.typography.bodySmall)
                        }
                        is UpdateState.UpdateAvailable -> {
                            Text(
                                text = stringResource(R.string.settings_update_available, state.version),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            if (state.releaseNotes.isNotBlank()) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = state.releaseNotes.take(200),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 3,
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { updateViewModel.downloadUpdate() },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(stringResource(R.string.settings_download))
                                }
                                OutlinedButton(
                                    onClick = { updateViewModel.dismissUpdate() },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(stringResource(R.string.settings_dismiss))
                                }
                            }
                        }
                        is UpdateState.Downloading -> {
                            LinearProgressIndicator(
                                progress = { state.progress },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.settings_downloading, (state.progress * 100).toInt()),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        is UpdateState.ReadyToInstall -> {
                            Button(
                                onClick = { updateViewModel.installUpdate(activity) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(stringResource(R.string.settings_install_update))
                            }
                        }
                        is UpdateState.Error -> {
                            Surface(
                                color = MaterialTheme.colorScheme.errorContainer,
                                shape = MaterialTheme.shapes.small
                            ) {
                                Text(
                                    text = state.message,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = { updateViewModel.clearError(); updateViewModel.checkForUpdate() },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(stringResource(R.string.settings_retry))
                            }
                        }
                    }
                }
            }

            item {
                DisplaySettingsSection(
                    showPreview = showPreview,
                    onTogglePreview = { viewModel.updateShowPreview(it) },
                    previewDescription = if (!capabilities.livePublisherStatus) {
                        stringResource(R.string.settings_show_preview_local_note)
                    } else {
                        null
                    },
                    dynamicTheming = dynamicTheming,
                    onToggleDynamicTheming = { viewModel.updateDynamicThemingEnabled(it) },
                )
            }

            item {
                // Setup & permissions — the first-run guide's persistent
                // checklist, one nav hop like the automation row below.
                // Local-only and null-gated: a paired device's permissions
                // are its own.
                if (onOpenSetup != null) {
                    SettingsSection(title = stringResource(R.string.setup_entry_title)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    onClickLabel = stringResource(R.string.setup_configure),
                                    onClick = onOpenSetup,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.setup_entry_summary),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            // Decorative: the row's own text and click label
                            // already say where it goes.
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item {
                // The automation screen's entry row — one nav hop like the
                // event log above; the callback is null-gated so preview
                // surfaces can omit the row.
                if (onOpenAutomation != null) {
                    SettingsSection(title = stringResource(R.string.automation_entry_title)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onOpenAutomation),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.automation_entry_description),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            Icon(
                                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = stringResource(R.string.automation_open_cd),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // The keys are the landing points of [initialSection].
            item(key = AppSettingsSection.STREAMING) {
                SettingsSection(title = stringResource(R.string.settings_section_streaming)) {
                    // Device-side editing: these controls carry the streaming
                    // section's wire values, so a viewer renders them
                    // disabled (values still shown); interactive only when
                    // capabilities.canEdit.
                    val canEdit = capabilities.canEdit
                    SwitchSetting(
                        title = stringResource(R.string.settings_enable_web_streaming),
                        checked = webStreamingEnabled,
                        onCheckedChange = { viewModel.updateWebStreamingEnabled(it) },
                        enabled = canEdit,
                    )
                    // Typed entry alongside the drag slider's range:
                    // a phone slider cannot express 8080 precisely. The
                    // draft survives out-of-range prefixes while typing
                    // ("8" → "80" → "808" → "8080").
                    var streamingPortText by remember { mutableStateOf(streamingPort.toString()) }
                    LaunchedEffect(streamingPort) {
                        if (streamingPortText.toIntOrNull() != streamingPort) {
                            streamingPortText = streamingPort.toString()
                        }
                    }
                    val typedStreamingPort = streamingPortText.toIntOrNull()
                    val streamingPortInRange = typedStreamingPort != null &&
                        typedStreamingPort in StreamDefaults.WEB_PORT_MIN..StreamDefaults.WEB_PORT_MAX
                    OutlinedTextField(
                        value = streamingPortText,
                        onValueChange = { text ->
                            if (text.length <= 5 && text.all(Char::isDigit)) {
                                streamingPortText = text
                                text.toIntOrNull()
                                    ?.takeIf {
                                        it in StreamDefaults.WEB_PORT_MIN..StreamDefaults.WEB_PORT_MAX
                                    }
                                    ?.let(viewModel::updateStreamingPort)
                            }
                        },
                        label = { Text(stringResource(R.string.settings_streaming_port)) },
                        isError = streamingPortText.isNotEmpty() && !streamingPortInRange,
                        supportingText = {
                            if (streamingPortText.isNotEmpty() && !streamingPortInRange) {
                                Text(
                                    stringResource(
                                        R.string.settings_streaming_port_invalid,
                                        StreamDefaults.WEB_PORT_MIN,
                                        StreamDefaults.WEB_PORT_MAX,
                                    )
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = canEdit,
                    )
                    SliderSetting(
                        title = stringResource(R.string.settings_jpeg_quality),
                        value = jpegQuality.toFloat(),
                        range = jpegQualitySliderRange,
                        onValueChange = { viewModel.updateJpegQuality(it.toInt()) },
                        enabled = canEdit,
                    )
                    SwitchSetting(
                        title = stringResource(R.string.settings_adaptive_bitrate),
                        checked = adaptiveBitrateEnabled,
                        onCheckedChange = { viewModel.updateAdaptiveBitrateEnabled(it) },
                        enabled = canEdit,
                    )
                    SwitchSetting(
                        title = stringResource(R.string.settings_adaptive_encoded_bitrate),
                        checked = adaptiveEncodedBitrateEnabled,
                        onCheckedChange = { viewModel.updateAdaptiveEncodedBitrateEnabled(it) },
                        enabled = canEdit,
                    )
                    if (adaptiveEncodedBitrateEnabled) {
                        Text(
                            text = stringResource(R.string.settings_adaptive_encoded_bitrate_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    SliderSetting(
                        title = stringResource(R.string.settings_hls_dvr),
                        value = hlsDvrSegments.toFloat(),
                        range = StreamDefaultsRange.HLS_DVR_SEGMENTS,
                        steps = StreamDefaultsRange.HLS_DVR_STEPS,
                        onValueChange = { viewModel.updateHlsDvrSegments(it.toInt()) },
                        enabled = canEdit,
                    )
                    Text(
                        text = stringResource(R.string.settings_hls_dvr_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SwitchSetting(
                        title = stringResource(R.string.settings_eco_idle),
                        checked = ecoIdleFpsEnabled,
                        onCheckedChange = { viewModel.updateEcoIdleFpsEnabled(it) },
                        enabled = canEdit,
                    )
                    if (ecoIdleFpsEnabled) {
                        Text(
                            text = stringResource(R.string.settings_eco_idle_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    SwitchSetting(
                        title = stringResource(R.string.settings_mdns),
                        checked = mdnsEnabled,
                        onCheckedChange = { viewModel.updateMdnsEnabled(it) },
                        enabled = canEdit,
                    )
                }
            }

            item {
                DetectionSettingsSection(
                    viewModel,
                    onOpenEventLog = onOpenEventLog,
                )
            }

            // The folded diagnostics section: remote-only (the route's device
            // argument built the seam), rendered beneath the settings so the
            // legacy System tab's cards retire into this surface (P7).
            if (diagnostics != null && export != null) {
                item {
                    RemoteDiagnosticsSection(
                        diagnostics = diagnostics,
                        export = export,
                    )
                }
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_section_recording)) {
                    val canEdit = capabilities.canEdit
                    SwitchSetting(
                        title = stringResource(R.string.settings_continuous_recording),
                        checked = continuousRecording,
                        onCheckedChange = { viewModel.updateContinuousRecording(it) },
                        enabled = canEdit,
                    )
                    if (continuousRecording) {
                        Text(
                            text = stringResource(R.string.settings_continuous_recording_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SliderSetting(
                            title = stringResource(R.string.settings_segment_length),
                            value = continuousSegmentMinutes.toFloat(),
                            range = StreamDefaultsRange.CONTINUOUS_SEGMENT_MINUTES,
                            steps = StreamDefaultsRange.CONTINUOUS_SEGMENT_STEPS,
                            onValueChange = { viewModel.updateContinuousSegmentMinutes(it.toInt()) },
                            enabled = canEdit,
                        )
                    }
                }
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_section_storage)) {
                    val canEdit = capabilities.canEdit
                    SliderSetting(
                        title = stringResource(R.string.settings_storage_quota),
                        value = storageQuotaMb.toFloat(),
                        range = storageQuotaSliderRange,
                        steps = StreamDefaultsRange.STORAGE_QUOTA_STEPS,
                        onValueChange = { viewModel.updateStorageQuotaMb(it.toInt()) },
                        enabled = canEdit,
                    )
                    Text(
                        text = stringResource(R.string.settings_storage_quota_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SwitchSetting(
                        title = stringResource(R.string.settings_encrypt_captures),
                        checked = mediaEncryptionEnabled,
                        onCheckedChange = { viewModel.updateMediaEncryptionEnabled(it) },
                        enabled = canEdit,
                    )
                    Text(
                        text = stringResource(R.string.settings_encrypt_captures_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item(key = AppSettingsSection.BACKGROUND) {
                SettingsSection(title = stringResource(R.string.settings_section_background)) {
                    // The battery row is an intent on THIS phone only — the
                    // capability hides it against a paired device.
                    if (capabilities.batteryOptimizationRow) {
                        SwitchSetting(
                            title = stringResource(R.string.settings_disable_battery_opt),
                            description = stringResource(R.string.settings_disable_battery_opt_description),
                            checked = isIgnoringBatteryOptimizations,
                            onCheckedChange = { viewModel.requestIgnoreBatteryOptimization(activity) }
                        )
                    }
                    SwitchSetting(
                        title = stringResource(R.string.settings_keep_awake),
                        description = stringResource(R.string.settings_keep_awake_description),
                        checked = keepAwakeEnabled,
                        onCheckedChange = { viewModel.updateKeepAwakeEnabled(it) },
                        enabled = capabilities.canEdit,
                    )
                    // Resume-on-boot / FSI-resume are phone-local levers with
                    // no wire carrier — hidden against a paired device.
                    if (capabilities.resumeOnBootRow) {
                        SwitchSetting(
                            title = stringResource(R.string.settings_resume_on_boot),
                            description = stringResource(R.string.settings_resume_on_boot_description),
                            checked = resumeStreamsOnBoot,
                            onCheckedChange = { viewModel.updateResumeStreamsOnBoot(it) }
                        )
                    }
                    if (capabilities.fsiResumeRow) {
                        SwitchSetting(
                            title = stringResource(R.string.settings_fsi_camera_resume),
                            description = stringResource(R.string.settings_fsi_camera_resume_description),
                            checked = fsiCameraResume,
                            onCheckedChange = { viewModel.updateFsiCameraResume(it) }
                        )
                    }
                }
            }

            item {
                WatchdogSettingsSection(viewModel)
            }

            item {
                BackupSettingsSection(viewModel)
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_section_rtsp)) {
                    val canEdit = capabilities.canEdit
                    SwitchSetting(
                        title = stringResource(R.string.settings_enable_rtsp),
                        checked = rtspEnabled,
                        onCheckedChange = { viewModel.updateRtspEnabled(it) },
                        enabled = canEdit,
                    )
                    if (rtspEnabled) {
                        // Typed entry alongside the drag slider's range:
                        // a phone slider cannot express 8554 precisely. The
                        // draft survives out-of-range prefixes while typing
                        // ("8" → "85" → "855" → "8554").
                        var rtspPortText by remember { mutableStateOf(rtspPort.toString()) }
                        LaunchedEffect(rtspPort) {
                            if (rtspPortText.toIntOrNull() != rtspPort) {
                                rtspPortText = rtspPort.toString()
                            }
                        }
                        val typedPort = rtspPortText.toIntOrNull()
                        val portInRange = typedPort != null &&
                            typedPort in StreamDefaults.RTSP_PORT_MIN..StreamDefaults.RTSP_PORT_MAX
                        OutlinedTextField(
                            value = rtspPortText,
                            onValueChange = { text ->
                                if (text.length <= 5 && text.all(Char::isDigit)) {
                                    rtspPortText = text
                                    text.toIntOrNull()
                                        ?.takeIf {
                                            it in StreamDefaults.RTSP_PORT_MIN..StreamDefaults.RTSP_PORT_MAX
                                        }
                                        ?.let(viewModel::updateRtspPort)
                                }
                            },
                            label = { Text(stringResource(R.string.settings_rtsp_port)) },
                            isError = rtspPortText.isNotEmpty() && !portInRange,
                            supportingText = {
                                if (rtspPortText.isNotEmpty() && !portInRange) {
                                    Text(
                                        stringResource(
                                            R.string.settings_rtsp_port_invalid,
                                            StreamDefaults.RTSP_PORT_MIN,
                                            StreamDefaults.RTSP_PORT_MAX,
                                        )
                                    )
                                }
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Number,
                                imeAction = ImeAction.Done,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            enabled = canEdit,
                        )
                        DropdownSetting(
                            title = stringResource(R.string.settings_rtsp_input_format),
                            options = RtspInputFormat.entries.map { it.name },
                            selected = rtspInputFormat.name,
                            onSelect = { viewModel.updateRtspInputFormat(it) },
                            enabled = canEdit,
                        )
                        SwitchSetting(
                            title = stringResource(R.string.settings_rtsp_basic_auth),
                            checked = rtspBasicAuthCompat,
                            onCheckedChange = { viewModel.updateRtspBasicAuthCompat(it) },
                            enabled = canEdit,
                        )
                        Text(
                            text = stringResource(R.string.settings_rtsp_basic_auth_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SwitchSetting(
                            title = stringResource(R.string.settings_rtsp_sub_stream),
                            checked = rtspSubStreamEnabled,
                            onCheckedChange = { viewModel.updateRtspSubStreamEnabled(it) },
                            enabled = canEdit,
                        )
                        if (rtspSubStreamEnabled) {
                            Text(
                                text = stringResource(R.string.settings_rtsp_sub_stream_description),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item {
                // The RTMP push output: the enable gate arms it, the URL is the
                // push target (rtmp[s]://host/app/stream-key — the stream key
                // rides the URL and is never displayed back), and the status
                // line mirrors the publisher's live lifecycle, including the
                // readable refusal/error text. The status line rides THIS
                // phone's publisher, so it renders only on the local backend.
                val rtmpStatus = if (capabilities.livePublisherStatus) {
                    app.streamingManager.rtmpStatus.collectAsState().value
                } else {
                    null
                }
                SettingsSection(title = stringResource(R.string.settings_section_rtmp)) {
                    val canEdit = capabilities.canEdit
                    SwitchSetting(
                        title = stringResource(R.string.settings_enable_rtmp),
                        checked = rtmpEnabled,
                        onCheckedChange = { viewModel.updateRtmpEnabled(it) },
                        enabled = canEdit,
                    )
                    if (rtmpEnabled) {
                        OutlinedTextField(
                            value = rtmpUrl,
                            onValueChange = { viewModel.updateRtmpUrl(it) },
                            label = { Text(stringResource(R.string.settings_rtmp_push_url)) },
                            placeholder = { Text(stringResource(R.string.settings_rtmp_url_hint)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            enabled = canEdit,
                        )
                        if (rtmpUrl.isNotBlank() && RtmpUrl.parse(rtmpUrl) == null) {
                            Text(
                                stringResource(R.string.settings_rtmp_url_invalid),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        // The wireName stays the state key; the display name
                        // routes through resources (the error state carries
                        // its own readable message and keeps its string).
                        val statusName = when (val s = rtmpStatus) {
                            is RtmpStatus.Error -> stringResource(R.string.settings_rtmp_status_error, s.message)
                            RtmpStatus.Idle -> stringResource(R.string.settings_rtmp_status_idle)
                            RtmpStatus.Connecting -> stringResource(R.string.settings_rtmp_status_connecting)
                            RtmpStatus.Connected -> stringResource(R.string.settings_rtmp_status_connected)
                            null -> null
                        }
                        if (statusName != null) {
                            val statusText = stringResource(R.string.settings_rtmp_status, statusName)
                            Text(
                                statusText,
                                color = if (rtmpStatus is RtmpStatus.Error) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Text(
                            stringResource(R.string.settings_rtmp_h264_note),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            item {
                // The WHIP push output: the RTMP section's twin with one
                // difference — the endpoint carries no embedded secret, so it
                // round-trips; the bearer token is the write-only field (type
                // once, never displayed back), and the STUN setting may be
                // blanked for LAN-only ICE. Status line: local backend only.
                val whipStatus = if (capabilities.livePublisherStatus) {
                    app.streamingManager.whipStatus.collectAsState().value
                } else {
                    null
                }
                SettingsSection(title = stringResource(R.string.settings_section_whip)) {
                    val canEdit = capabilities.canEdit
                    SwitchSetting(
                        title = stringResource(R.string.settings_enable_whip),
                        checked = whipEnabled,
                        onCheckedChange = { viewModel.updateWhipEnabled(it) },
                        enabled = canEdit,
                    )
                    if (whipEnabled) {
                        OutlinedTextField(
                            value = whipUrl,
                            onValueChange = { viewModel.updateWhipUrl(it) },
                            label = { Text(stringResource(R.string.settings_whip_url)) },
                            placeholder = { Text(stringResource(R.string.settings_whip_url_hint)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            enabled = canEdit,
                        )
                        if (whipUrl.isNotBlank() && WhipUrl.parse(whipUrl) == null) {
                            Text(
                                stringResource(R.string.settings_whip_url_invalid),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        val keyboardController = LocalSoftwareKeyboardController.current
                        var whipTokenText by remember { mutableStateOf("") }
                        OutlinedTextField(
                            value = whipTokenText,
                            onValueChange = { whipTokenText = it },
                            label = { Text(stringResource(R.string.settings_whip_token)) },
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    if (whipTokenText.isNotEmpty()) {
                                        viewModel.updateWhipToken(whipTokenText)
                                        whipTokenText = ""
                                    }
                                    keyboardController?.hide()
                                }
                            ),
                            enabled = canEdit,
                        )
                        OutlinedTextField(
                            value = whipStunServer,
                            onValueChange = { viewModel.updateWhipStunServer(it) },
                            label = { Text(stringResource(R.string.settings_whip_stun)) },
                            placeholder = { Text(stringResource(R.string.settings_whip_stun_hint)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            enabled = canEdit,
                        )
                        // The wireName stays the state key; the display name
                        // routes through resources (the error state carries
                        // its own readable message and keeps its string).
                        val whipStatusName = when (val s = whipStatus) {
                            is WhipStatus.Error -> stringResource(R.string.settings_whip_status_error, s.message)
                            WhipStatus.Idle -> stringResource(R.string.settings_whip_status_idle)
                            WhipStatus.Connecting -> stringResource(R.string.settings_whip_status_connecting)
                            WhipStatus.Connected -> stringResource(R.string.settings_whip_status_connected)
                            null -> null
                        }
                        if (whipStatusName != null) {
                            val whipStatusText = stringResource(R.string.settings_whip_status, whipStatusName)
                            Text(
                                whipStatusText,
                                color = if (whipStatus is WhipStatus.Error) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Text(
                            stringResource(R.string.settings_whip_note),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            item {
                // The SRT push output: the RTMP section's twin — the enable
                // gate arms it, the URL is the push target (srt://host:port
                // ?streamid=... — the stream id never displays back on the
                // web API), and the status line mirrors the publisher's live
                // lifecycle with the measured RTT while connected. Status:
                // local backend only.
                val srtStatus = if (capabilities.livePublisherStatus) {
                    app.streamingManager.srtStatus.collectAsState().value
                } else {
                    null
                }
                val srtStats = if (capabilities.livePublisherStatus) {
                    app.streamingManager.srtStats()
                } else {
                    SrtStats()
                }
                SettingsSection(title = stringResource(R.string.settings_section_srt)) {
                    val canEdit = capabilities.canEdit
                    SwitchSetting(
                        title = stringResource(R.string.settings_enable_srt),
                        checked = srtEnabled,
                        onCheckedChange = { viewModel.updateSrtEnabled(it) },
                        enabled = canEdit,
                    )
                    if (srtEnabled) {
                        OutlinedTextField(
                            value = srtUrl,
                            onValueChange = { viewModel.updateSrtUrl(it) },
                            label = { Text(stringResource(R.string.settings_srt_url)) },
                            placeholder = { Text(stringResource(R.string.settings_srt_url_hint)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            enabled = canEdit,
                        )
                        if (srtUrl.isNotBlank() && SrtUrl.parse(srtUrl) == null) {
                            Text(
                                stringResource(R.string.settings_srt_url_invalid),
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        val srtStatusName = when (val s = srtStatus) {
                            is SrtStatus.Error -> stringResource(R.string.settings_srt_status_error, s.message)
                            SrtStatus.Idle -> stringResource(R.string.settings_srt_status_idle)
                            SrtStatus.Connecting -> stringResource(R.string.settings_srt_status_connecting)
                            SrtStatus.Connected -> stringResource(R.string.settings_srt_status_connected)
                            null -> null
                        }
                        if (srtStatusName != null) {
                            val srtStatusText = stringResource(R.string.settings_srt_status, srtStatusName)
                            Text(
                                srtStatusText,
                                color = if (srtStatus is SrtStatus.Error) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        if (srtStats.rttMs > 0.0) {
                            Text(
                                stringResource(R.string.settings_srt_rtt, String.format(java.util.Locale.US, "%.0f", srtStats.rttMs)),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Text(
                            stringResource(R.string.settings_srt_note),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_section_audio)) {
                    val canEdit = capabilities.canEdit
                    SwitchSetting(
                        title = stringResource(R.string.settings_stream_audio),
                        checked = streamAudioEnabled,
                        onCheckedChange = { viewModel.updateStreamAudioEnabled(it) },
                        enabled = canEdit,
                    )
                    // Preferred microphone: blank = platform default. The
                    // OPTIONS enumerate THIS phone's mics, so the picker
                    // renders only on the local backend (the setting value
                    // itself stays device-side and rides the document).
                    val selectedAudioDevice by viewModel.audioDeviceId.collectAsState()
                    val defaultAudioLabel = stringResource(R.string.settings_audio_default)
                    if (capabilities.microphonePicker) {
                        val app = context.applicationContext as AppGraph
                        val audioDevices = remember { app.streamingManager.audioInputDevices() }
                        DropdownSetting(
                            title = stringResource(R.string.settings_microphone),
                            options = listOf(defaultAudioLabel) + audioDevices.map { it.second },
                            selected = audioDevices.firstOrNull { it.first.toString() == selectedAudioDevice }?.second
                                ?: defaultAudioLabel,
                            onSelect = { label ->
                                viewModel.updateAudioDeviceId(
                                    audioDevices.firstOrNull { it.second == label }?.first?.toString() ?: ""
                                )
                            }
                        )
                    }
                    SwitchSetting(
                        title = stringResource(R.string.settings_echo_cancellation),
                        checked = streamAudioEchoCancellation,
                        onCheckedChange = { viewModel.updateStreamAudioEchoCancellation(it) },
                        enabled = canEdit,
                    )
                    SliderSetting(
                        title = stringResource(R.string.settings_audio_bitrate),
                        value = streamAudioBitrateKbps.toFloat(),
                        range = audioBitrateSliderRange,
                        onValueChange = { viewModel.updateStreamAudioBitrateKbps(it.toInt()) },
                        enabled = canEdit,
                    )
                    val monoLabel = stringResource(R.string.settings_mono)
                    val stereoLabel = stringResource(R.string.settings_stereo)
                    DropdownSetting(
                        title = stringResource(R.string.settings_audio_channels),
                        options = listOf(monoLabel, stereoLabel),
                        selected = if (streamAudioChannels == 2) stereoLabel else monoLabel,
                        onSelect = { viewModel.updateStreamAudioChannels(if (it == stereoLabel) 2 else 1) },
                        enabled = canEdit,
                    )
                    SwitchSetting(
                        title = stringResource(R.string.settings_recording_audio),
                        checked = recordingAudioEnabled,
                        onCheckedChange = { viewModel.updateRecordingAudioEnabled(it) },
                        enabled = canEdit,
                    )
                }
            }

            // The credential section rides /api/auth/config — an admin-only
            // read (the RoleGatePolicy set), so a viewer pairing hides it.
            if (capabilities.securitySection) item(key = AppSettingsSection.SECURITY) {
                SettingsSection(title = stringResource(R.string.settings_section_security)) {
                    SwitchSetting(
                        title = stringResource(R.string.settings_https),
                        checked = httpsEnabled,
                        onCheckedChange = { viewModel.updateHttpsEnabled(it) }
                    )
                    SwitchSetting(
                        title = stringResource(R.string.settings_stream_auth),
                        checked = authSettings.enabled,
                        onCheckedChange = { viewModel.updateAuthEnabled(it) }
                    )
                    if (authSettings.enabled) {
                        OutlinedTextField(
                            value = authSettings.username,
                            onValueChange = { viewModel.updateAuthUsername(it) },
                            label = { Text(stringResource(R.string.settings_username)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        var passwordText by remember { mutableStateOf("") }
                        val keyboardController = LocalSoftwareKeyboardController.current
                        OutlinedTextField(
                            value = passwordText,
                            onValueChange = { passwordText = it },
                            label = { Text(stringResource(R.string.settings_password)) },
                            placeholder = { Text(stringResource(R.string.settings_password_hint)) },
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    if (passwordText.isNotEmpty()) {
                                        viewModel.updateAuthPassword(passwordText)
                                        passwordText = ""
                                    }
                                    keyboardController?.hide()
                                }
                            )
                        )
                    }
                }
            }
        }
    }
}
