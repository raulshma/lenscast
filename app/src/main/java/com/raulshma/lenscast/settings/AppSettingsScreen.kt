package com.raulshma.lenscast.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MediumFlexibleTopAppBar
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.raulshma.lenscast.AppGraph
import com.raulshma.lenscast.R
import com.raulshma.lenscast.core.NetworkUtils
import com.raulshma.lenscast.camera.StreamOutcomeReporter
import com.raulshma.lenscast.camera.model.StreamStartOutcome
import com.raulshma.lenscast.camera.model.StreamToggle
import com.raulshma.lenscast.core.AuditActions
import com.raulshma.lenscast.data.rtspResolutionPref
import com.raulshma.lenscast.streaming.StreamingTransports
import com.raulshma.lenscast.streaming.rtsp.RtspResolution
import kotlinx.coroutines.launch
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.data.adaptiveBitrateEnabledPref
import com.raulshma.lenscast.data.auditRetentionDaysPref
import com.raulshma.lenscast.data.audioDeviceIdPref
import com.raulshma.lenscast.data.eventRetentionDaysPref
import com.raulshma.lenscast.data.continuousRecordingPref
import com.raulshma.lenscast.data.continuousSegmentMinutesPref
import com.raulshma.lenscast.data.dynamicThemingEnabledPref
import com.raulshma.lenscast.data.ecoIdleFpsEnabledPref
import com.raulshma.lenscast.data.encodedAdaptiveBitrateEnabledPref
import com.raulshma.lenscast.data.fsiCameraResumePref
import com.raulshma.lenscast.data.hlsDvrSegmentsPref
import com.raulshma.lenscast.data.httpsEnabledPref
import com.raulshma.lenscast.data.jpegQualityPref
import com.raulshma.lenscast.data.keepAwakeEnabledPref
import com.raulshma.lenscast.data.mdnsEnabledPref
import com.raulshma.lenscast.data.mediaEncryptionEnabledPref
import com.raulshma.lenscast.data.recordingAudioEnabledPref
import com.raulshma.lenscast.data.resumeStreamsOnBootPref
import com.raulshma.lenscast.data.rtmpEnabledPref
import com.raulshma.lenscast.data.rtmpUrlPref
import com.raulshma.lenscast.data.rtspBasicAuthCompatPref
import com.raulshma.lenscast.data.rtspBindAddressPref
import com.raulshma.lenscast.data.recordingBitrateKbpsPref
import com.raulshma.lenscast.data.videoBitrateKbpsPref
import com.raulshma.lenscast.data.rtspEnabledPref
import com.raulshma.lenscast.data.rtspInputFormatPref
import com.raulshma.lenscast.data.rtspPortPref
import com.raulshma.lenscast.data.rtspSubStreamEnabledPref
import com.raulshma.lenscast.data.showPreviewPref
import com.raulshma.lenscast.data.srtEnabledPref
import com.raulshma.lenscast.data.srtUrlPref
import com.raulshma.lenscast.data.storageQuotaMbPref
import com.raulshma.lenscast.data.streamAudioBitrateKbpsPref
import com.raulshma.lenscast.data.streamAudioChannelsPref
import com.raulshma.lenscast.data.streamAudioEchoCancellationPref
import com.raulshma.lenscast.data.streamAudioGainBoostPref
import com.raulshma.lenscast.data.streamAudioEnabledPref
import com.raulshma.lenscast.data.streamingPortPref
import com.raulshma.lenscast.data.webBindAddressPref
import com.raulshma.lenscast.data.webStreamingEnabledPref
import com.raulshma.lenscast.data.whipEnabledPref
import com.raulshma.lenscast.data.whipStunServerPref
import com.raulshma.lenscast.data.whipUrlPref
import com.raulshma.lenscast.navigation.AppSettingsSection
import com.raulshma.lenscast.streaming.rtmp.RtmpStatus
import com.raulshma.lenscast.streaming.rtmp.RtmpUrl
import com.raulshma.lenscast.streaming.rtsp.RtspInputFormat
import com.raulshma.lenscast.streaming.srt.SrtStats
import com.raulshma.lenscast.streaming.srt.SrtStatus
import com.raulshma.lenscast.streaming.srt.SrtUrl
import com.raulshma.lenscast.streaming.whip.WhipStatus
import com.raulshma.lenscast.streaming.whip.WhipUrl
import com.raulshma.lenscast.ui.components.LensCastSectionCard
import com.raulshma.lenscast.update.UpdateViewModel
import com.raulshma.lenscast.update.model.UpdateState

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
    /**
     * This phone's LOCAL audit trail seam — non-null ONLY on the local
     * backend (the route's null device argument built it). Its section
     * renders beside the settings on this phone, reversing the former
     * remote-only placement: the on-device trail is this phone's own record.
     */
    audit: AuditSource? = null,
    /**
     * The event log's retained unread count for the detection section's
     * entry badge — wired by the route (local store or the paired device's
     * events source). Null hides the badge.
     */
    eventUnreadCount: kotlinx.coroutines.flow.StateFlow<Int>? = null,
) {
    val context = LocalContext.current
    val activity = context as ComponentActivity
    val app = context.applicationContext as AppGraph
    val updateViewModel: UpdateViewModel = viewModel(
        factory = UpdateViewModel.Factory(
            app.updateChecker,
            app.updateDownloader,
            app.updateInstaller,
            app.updateNotifier,
            app.settingsDataStore,
        )
    )

    // Camera Resume Prompt prerequisites, probed live: the prompt cannot
    // post without POST_NOTIFICATIONS (API 33+) and cannot auto-launch
    // without the full-screen intent permission — a toggle enabled without
    // either silently does nothing after a death. The onCheckedChange below
    // asks for them at enable time; these probes only drive the warning.
    var postNotificationsGranted by remember {
        mutableStateOf(probePostNotificationsGranted(context))
    }
    var fullScreenIntentAllowed by remember {
        mutableStateOf(NotificationManagerCompat.from(context).canUseFullScreenIntent())
    }

    // Re-read on every resume: returning from the system battery-optimization
    // dialog changes the switch's truth without recomposing this screen —
    // the same for the permission ask and the full-screen intent settings.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                source.refreshBatteryOptimizationStatus()
                postNotificationsGranted = probePostNotificationsGranted(context)
                fullScreenIntentAllowed = NotificationManagerCompat.from(context).canUseFullScreenIntent()
            }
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

    val authSettings by source.authSettings.collectAsState()
    val capabilities = source.capabilities
    val httpsEnabled = source.rememberSetting(httpsEnabledPref)
    val streamingPort = source.rememberSetting(streamingPortPref)
    val webBindAddress = source.rememberSetting(webBindAddressPref)
    // This phone's live bind/start failures (issue #44) — the recovery
    // surface when a narrow bind keeps the listener down. Local backend
    // only: remotely these flows would describe THIS phone, not the
    // paired device the rows edit.
    val webServerError = if (capabilities.bindErrorDisplay) {
        app.streamingManager.webServerError.collectAsState().value
    } else {
        null
    }
    val rtspServerError = if (capabilities.bindErrorDisplay) {
        app.streamingManager.rtspServerError.collectAsState().value
    } else {
        null
    }
    val bindSeedSuggestion = remember(capabilities.bindErrorDisplay) {
        if (capabilities.bindErrorDisplay) NetworkUtils.getLocalIpAddress() else null
    }
    val webStreamingEnabled = source.rememberSetting(webStreamingEnabledPref)
    val jpegQuality = source.rememberSetting(jpegQualityPref)
    val showPreview = source.rememberSetting(showPreviewPref)
    val dynamicTheming = source.rememberSetting(dynamicThemingEnabledPref)
    val streamAudioEnabled = source.rememberSetting(streamAudioEnabledPref)
    val streamAudioBitrateKbps = source.rememberSetting(streamAudioBitrateKbpsPref)
    val streamAudioChannels = source.rememberSetting(streamAudioChannelsPref)
    val streamAudioEchoCancellation = source.rememberSetting(streamAudioEchoCancellationPref)
    val streamAudioGainBoost = source.rememberSetting(streamAudioGainBoostPref)
    val recordingAudioEnabled = source.rememberSetting(recordingAudioEnabledPref)
    val rtspEnabled = source.rememberSetting(rtspEnabledPref)
    val streamSize = source.rememberSetting(rtspResolutionPref)
    val videoRate = source.rememberSetting(videoBitrateKbpsPref)
    val recordingRate = source.rememberSetting(recordingBitrateKbpsPref)
    val rtspPort = source.rememberSetting(rtspPortPref)
    val rtspBindAddress = source.rememberSetting(rtspBindAddressPref)
    val rtspBasicAuthCompat = source.rememberSetting(rtspBasicAuthCompatPref)
    val rtspInputFormat = source.rememberSetting(rtspInputFormatPref)
    val rtmpEnabled = source.rememberSetting(rtmpEnabledPref)
    val rtmpUrl = source.rememberSetting(rtmpUrlPref)
    val whipEnabled = source.rememberSetting(whipEnabledPref)
    val whipUrl = source.rememberSetting(whipUrlPref)
    val srtEnabled = source.rememberSetting(srtEnabledPref)
    val srtUrl = source.rememberSetting(srtUrlPref)
    val whipStunServer = source.rememberSetting(whipStunServerPref)
    val adaptiveBitrateEnabled = source.rememberSetting(adaptiveBitrateEnabledPref)
    val adaptiveEncodedBitrateEnabled = source.rememberSetting(encodedAdaptiveBitrateEnabledPref)
    val hlsDvrSegments = source.rememberSetting(hlsDvrSegmentsPref)
    val rtspSubStreamEnabled = source.rememberSetting(rtspSubStreamEnabledPref)
    val mdnsEnabled = source.rememberSetting(mdnsEnabledPref)
    val isIgnoringBatteryOptimizations by source.isIgnoringBatteryOptimizations
    val resumeStreamsOnBoot = source.rememberSetting(resumeStreamsOnBootPref)
    val keepAwakeEnabled = source.rememberSetting(keepAwakeEnabledPref)
    val fsiCameraResume = source.rememberSetting(fsiCameraResumePref)
    // Enabling the prompt asks for notifications first (the geotag switch's
    // point-of-need pattern): without the grant nothing can post after a
    // death, so the setting persists only once the grant lands — a denial
    // leaves it off instead of silently dead. Once granted, a missing
    // full-screen intent permission opens its system settings page;
    // declining there still leaves the notification tap fallback working.
    val fsiNotificationsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        postNotificationsGranted = granted
        if (granted) {
            fsiCameraResume.set(true)
            if (!fullScreenIntentAllowed) openFullScreenIntentSettings(context)
        }
    }
    val continuousRecording = source.rememberSetting(continuousRecordingPref)
    val continuousSegmentMinutes = source.rememberSetting(continuousSegmentMinutesPref)
    val ecoIdleFpsEnabled = source.rememberSetting(ecoIdleFpsEnabledPref)
    val storageQuotaMb = source.rememberSetting(storageQuotaMbPref)
    val mediaEncryptionEnabled = source.rememberSetting(mediaEncryptionEnabledPref)
    val eventRetentionDays = source.rememberSetting(eventRetentionDaysPref)
    val auditRetentionDays = source.rememberSetting(auditRetentionDaysPref)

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
    // The audit exports are held here too (destination-level, see
    // RemoteSettingsExport): the local and remote trails' CSV flows both
    // survive LazyColumn-item disposal mid-scroll.
    val remoteAuditExport = diagnostics?.let { rememberRemoteAuditExport(it) }
    val localAuditExport = audit?.let { rememberLocalAuditExport(it) }

    var showAudit by rememberSaveable { mutableStateOf(false) }
    if (showAudit) AuditWindow(close = { showAudit = false }) {
        if (audit != null && localAuditExport != null) LocalAuditSection(audit, localAuditExport)
        if (diagnostics?.canManage == true && remoteAuditExport != null) RemoteAuditSection(diagnostics, remoteAuditExport)
    }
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
        snackbarHost = { SettingsWriteFeedback(source) },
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
                    previewDescription = if (!capabilities.livePublisherStatus) {
                        stringResource(R.string.settings_show_preview_local_note)
                    } else {
                        null
                    },
                    dynamicTheming = dynamicTheming,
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

            item {
                SettingsSection(title = stringResource(R.string.settings_section_video)) {
                    val canEdit = capabilities.canEdit
                    val sizes = RtspResolution.entries.associateBy {
                        it.wireName.removeSuffix("43") + if (it.width * 3 == it.height * 4) " (4:3)" else " (16:9)"
                    }
                    DropdownSetting(
                        title = stringResource(R.string.settings_stream_size),
                        options = sizes.keys.toList(),
                        selected = sizes.entries.first { it.value == streamSize.value }.key,
                        onSelect = { streamSize.set(sizes.getValue(it)) },
                        enabled = canEdit,
                    )
                    BitrateSetting(videoRate, R.string.settings_video_bitrate, R.string.settings_video_bitrate_help,
                        StreamDefaults.VIDEO_BITRATE_MAX_KBPS, canEdit)
                    SwitchSetting(
                        title = stringResource(R.string.settings_adaptive_encoded_bitrate),
                        checked = adaptiveEncodedBitrateEnabled.value,
                        onCheckedChange = { adaptiveEncodedBitrateEnabled.set(it) },
                        enabled = canEdit,
                    )
                    if (adaptiveEncodedBitrateEnabled.value) {
                        Text(
                            text = stringResource(R.string.settings_adaptive_encoded_bitrate_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    BitrateSetting(recordingRate, R.string.settings_recording_bitrate, R.string.settings_recording_bitrate_help,
                        StreamDefaults.RECORDING_BITRATE_MAX_KBPS, canEdit)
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
                        checked = webStreamingEnabled.value,
                        onCheckedChange = { webStreamingEnabled.set(it) },
                        enabled = canEdit,
                    )
                    PortTextField(
                        port = streamingPort.value,
                        range = StreamDefaults.WEB_PORT_MIN..StreamDefaults.WEB_PORT_MAX,
                        onPort = streamingPort::set,
                        labelRes = R.string.settings_streaming_port,
                        invalidRes = R.string.settings_streaming_port_invalid,
                        enabled = canEdit,
                    )
                    BindAddressSetting(
                        title = stringResource(R.string.settings_bind_address),
                        setting = webBindAddress.value,
                        onSetting = webBindAddress::set,
                        enabled = canEdit,
                        seedSuggestion = bindSeedSuggestion,
                        error = webServerError,
                        isRemote = !capabilities.bindErrorDisplay,
                    )
                    SliderSetting(
                        commitOnRelease = source.writeStatus != null,
                        title = stringResource(R.string.settings_jpeg_quality),
                        value = jpegQuality.value.toFloat(),
                        range = jpegQualitySliderRange,
                        onValueChange = { jpegQuality.set(it.toInt()) },
                        enabled = canEdit && webStreamingEnabled.value,
                    )
                    SwitchSetting(
                        title = stringResource(R.string.settings_adaptive_bitrate),
                        checked = adaptiveBitrateEnabled.value,
                        onCheckedChange = { adaptiveBitrateEnabled.set(it) },
                        enabled = canEdit && webStreamingEnabled.value,
                    )
                    SliderSetting(
                        commitOnRelease = source.writeStatus != null,
                        title = stringResource(R.string.settings_hls_dvr),
                        value = hlsDvrSegments.value.toFloat(),
                        range = StreamDefaultsRange.HLS_DVR_SEGMENTS,
                        steps = StreamDefaultsRange.HLS_DVR_STEPS,
                        onValueChange = { hlsDvrSegments.set(it.toInt()) },
                        enabled = canEdit,
                    )
                    Text(
                        text = stringResource(R.string.settings_hls_dvr_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SwitchSetting(
                        title = stringResource(R.string.settings_eco_idle),
                        checked = ecoIdleFpsEnabled.value,
                        onCheckedChange = { ecoIdleFpsEnabled.set(it) },
                        enabled = canEdit,
                    )
                    if (ecoIdleFpsEnabled.value) {
                        Text(
                            text = stringResource(R.string.settings_eco_idle_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    SwitchSetting(
                        title = stringResource(R.string.settings_mdns),
                        checked = mdnsEnabled.value,
                        onCheckedChange = { mdnsEnabled.set(it) },
                        enabled = canEdit,
                    )
                }
            }

            item {
                DetectionSettingsSection(
                    source,
                    onOpenEventLog = onOpenEventLog,
                    unreadEvents = eventUnreadCount,
                )
            }

            if (audit != null || diagnostics?.canManage == true) {
                item {
                    TextButton(onClick = { showAudit = true }) {
                        Text(stringResource(R.string.companion_system_audit_title))
                    }
                }
            }
            if (audit != null) item { com.raulshma.lenscast.companion.ui.DiagnosticExport() }

            // The folded diagnostics section: remote-only (the route's device
            // argument built the seam), rendered beneath the settings so the
            // legacy System tab's cards retire into this surface (P7).
            if (diagnostics != null && export != null && remoteAuditExport != null) {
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
                        checked = continuousRecording.value,
                        onCheckedChange = { continuousRecording.set(it) },
                        enabled = canEdit,
                    )
                    if (continuousRecording.value) {
                        Text(
                            text = stringResource(R.string.settings_continuous_recording_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SliderSetting(
                            commitOnRelease = source.writeStatus != null,
                            title = stringResource(R.string.settings_segment_length),
                            value = continuousSegmentMinutes.value.toFloat(),
                            range = StreamDefaultsRange.CONTINUOUS_SEGMENT_MINUTES,
                            steps = StreamDefaultsRange.CONTINUOUS_SEGMENT_STEPS,
                            onValueChange = { continuousSegmentMinutes.set(it.toInt()) },
                            enabled = canEdit,
                        )
                    }
                }
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_section_storage)) {
                    val canEdit = capabilities.canEdit
                    SliderSetting(
                        commitOnRelease = true,
                        title = stringResource(R.string.settings_storage_quota),
                        value = storageQuotaMb.value.toFloat(),
                        range = storageQuotaSliderRange,
                        steps = StreamDefaultsRange.STORAGE_QUOTA_STEPS,
                        onValueChange = { storageQuotaMb.set(it.toInt()) },
                        enabled = canEdit,
                    )
                    val presetFormat = stringResource(R.string.settings_storage_gib)
                    val presets = generateSequence(1) { it * 2 }
                        .takeWhile { it <= StreamDefaults.STORAGE_QUOTA_MB_MAX / 1024 }
                        .associateBy { presetFormat.format(it) }
                    DropdownSetting(
                        title = stringResource(R.string.settings_section_storage),
                        options = presets.keys.toList(),
                        selected = presets.entries.firstOrNull { it.value * 1024 == storageQuotaMb.value }?.key ?: stringResource(R.string.option_bind_custom),
                        onSelect = { storageQuotaMb.set(presets.getValue(it) * 1024) },
                        enabled = canEdit,
                    )
                    Text(
                        text = stringResource(R.string.settings_storage_quota_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    // Retention windows (descriptor-bound like every other
                    // row here; both ride the streaming settings document
                    // remotely): 0 days = keep forever.
                    SliderSetting(
                        commitOnRelease = source.writeStatus != null,
                        title = stringResource(R.string.settings_event_retention),
                        value = eventRetentionDays.value.toFloat(),
                        range = StreamDefaults.RETENTION_DAYS_MIN.toFloat()..StreamDefaults.RETENTION_DAYS_MAX.toFloat(),
                        steps = StreamDefaults.RETENTION_DAYS_MAX - StreamDefaults.RETENTION_DAYS_MIN - 1,
                        onValueChange = { eventRetentionDays.set(it.toInt()) },
                        enabled = canEdit,
                    )
                    SliderSetting(
                        commitOnRelease = source.writeStatus != null,
                        title = stringResource(R.string.settings_audit_retention),
                        value = auditRetentionDays.value.toFloat(),
                        range = StreamDefaults.RETENTION_DAYS_MIN.toFloat()..StreamDefaults.RETENTION_DAYS_MAX.toFloat(),
                        steps = StreamDefaults.RETENTION_DAYS_MAX - StreamDefaults.RETENTION_DAYS_MIN - 1,
                        onValueChange = { auditRetentionDays.set(it.toInt()) },
                        enabled = canEdit,
                    )
                    Text(
                        text = stringResource(R.string.settings_retention_days_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    SwitchSetting(
                        title = stringResource(R.string.settings_encrypt_captures),
                        checked = mediaEncryptionEnabled.value,
                        onCheckedChange = { mediaEncryptionEnabled.set(it) },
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
                            onCheckedChange = { source.requestIgnoreBatteryOptimization(activity) }
                        )
                    }
                    SwitchSetting(
                        title = stringResource(R.string.settings_keep_awake),
                        description = stringResource(R.string.settings_keep_awake_description),
                        checked = keepAwakeEnabled.value,
                        onCheckedChange = { keepAwakeEnabled.set(it) },
                        enabled = capabilities.canEdit,
                    )
                    // Resume-on-boot / FSI-resume are phone-local levers with
                    // no wire carrier — hidden against a paired device.
                    if (capabilities.resumeOnBootRow) {
                        SwitchSetting(
                            title = stringResource(R.string.settings_resume_on_boot),
                            description = stringResource(R.string.settings_resume_on_boot_description),
                            checked = resumeStreamsOnBoot.value,
                            onCheckedChange = { resumeStreamsOnBoot.set(it) }
                        )
                    }
                    if (capabilities.fsiResumeRow) {
                        SwitchSetting(
                            title = stringResource(R.string.settings_fsi_camera_resume),
                            description = stringResource(
                                if (fsiCameraResume.value && (!postNotificationsGranted || !fullScreenIntentAllowed)) {
                                    R.string.settings_fsi_camera_resume_warning
                                } else {
                                    R.string.settings_fsi_camera_resume_description
                                }
                            ),
                            checked = fsiCameraResume.value,
                            onCheckedChange = { enabled ->
                                if (!enabled) {
                                    fsiCameraResume.set(false)
                                } else if (postNotificationsGranted) {
                                    fsiCameraResume.set(true)
                                    if (!fullScreenIntentAllowed) openFullScreenIntentSettings(context)
                                } else {
                                    fsiNotificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            }
                        )
                    }
                }
            }

            item {
                WatchdogSettingsSection(source)
            }

            item {
                BackupSettingsSection(source)
            }

            item {
                SettingsSection(title = stringResource(R.string.settings_section_rtsp)) {
                    val canEdit = capabilities.canEdit
                    SwitchSetting(
                        title = stringResource(R.string.settings_enable_rtsp),
                        checked = rtspEnabled.value,
                        onCheckedChange = { rtspEnabled.set(it) },
                        enabled = canEdit,
                    )
                    if (rtspEnabled.value) {
                        if (capabilities.bindErrorDisplay) {
                            RtspListenerControls(app, canEdit)
                        }
                        PortTextField(
                            port = rtspPort.value,
                            range = StreamDefaults.RTSP_PORT_MIN..StreamDefaults.RTSP_PORT_MAX,
                            onPort = rtspPort::set,
                            labelRes = R.string.settings_rtsp_port,
                            invalidRes = R.string.settings_rtsp_port_invalid,
                            enabled = canEdit,
                        )
                        BindAddressSetting(
                            title = stringResource(R.string.settings_rtsp_bind_address),
                            setting = rtspBindAddress.value,
                            onSetting = rtspBindAddress::set,
                            enabled = canEdit,
                            seedSuggestion = bindSeedSuggestion,
                            error = rtspServerError,
                            isRemote = !capabilities.bindErrorDisplay,
                        )
                        DropdownSetting(
                            title = stringResource(R.string.settings_rtsp_input_format),
                            options = RtspInputFormat.entries.map { it.name },
                            selected = rtspInputFormat.value.name,
                            onSelect = { source.updateRtspInputFormat(it) },
                            enabled = canEdit,
                        )
                        SwitchSetting(
                            title = stringResource(R.string.settings_rtsp_basic_auth),
                            checked = rtspBasicAuthCompat.value,
                            onCheckedChange = { rtspBasicAuthCompat.set(it) },
                            enabled = canEdit,
                        )
                        Text(
                            text = stringResource(R.string.settings_rtsp_basic_auth_description),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SwitchSetting(
                            title = stringResource(R.string.settings_rtsp_sub_stream),
                            checked = rtspSubStreamEnabled.value,
                            onCheckedChange = { rtspSubStreamEnabled.set(it) },
                            enabled = canEdit,
                        )
                        if (rtspSubStreamEnabled.value) {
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
                        checked = rtmpEnabled.value,
                        onCheckedChange = { rtmpEnabled.set(it) },
                        enabled = canEdit,
                    )
                    if (rtmpEnabled.value) {
                        OutlinedTextField(
                            value = rtmpUrl.value,
                            onValueChange = { rtmpUrl.set(it) },
                            label = { Text(stringResource(R.string.settings_rtmp_push_url)) },
                            placeholder = { Text(stringResource(R.string.settings_rtmp_url_hint)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            enabled = canEdit,
                        )
                        if (rtmpUrl.value.isNotBlank() && RtmpUrl.parse(rtmpUrl.value) == null) {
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
                        checked = whipEnabled.value,
                        onCheckedChange = { whipEnabled.set(it) },
                        enabled = canEdit,
                    )
                    if (whipEnabled.value) {
                        OutlinedTextField(
                            value = whipUrl.value,
                            onValueChange = { whipUrl.set(it) },
                            label = { Text(stringResource(R.string.settings_whip_url)) },
                            placeholder = { Text(stringResource(R.string.settings_whip_url_hint)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            enabled = canEdit,
                        )
                        if (whipUrl.value.isNotBlank() && WhipUrl.parse(whipUrl.value) == null) {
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
                                        source.updateWhipToken(whipTokenText)
                                        whipTokenText = ""
                                    }
                                    keyboardController?.hide()
                                }
                            ),
                            enabled = canEdit,
                        )
                        OutlinedTextField(
                            value = whipStunServer.value,
                            onValueChange = { whipStunServer.set(it) },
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
                        checked = srtEnabled.value,
                        onCheckedChange = { srtEnabled.set(it) },
                        enabled = canEdit,
                    )
                    if (srtEnabled.value) {
                        OutlinedTextField(
                            value = srtUrl.value,
                            onValueChange = { srtUrl.set(it) },
                            label = { Text(stringResource(R.string.settings_srt_url)) },
                            placeholder = { Text(stringResource(R.string.settings_srt_url_hint)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            enabled = canEdit,
                        )
                        if (srtUrl.value.isNotBlank() && SrtUrl.parse(srtUrl.value) == null) {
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
                        description = stringResource(R.string.settings_stream_audio_desc),
                        checked = streamAudioEnabled.value,
                        onCheckedChange = { streamAudioEnabled.set(it) },
                        enabled = canEdit,
                    )
                    // Preferred microphone: blank = platform default. The
                    // OPTIONS enumerate THIS phone's mics, so the picker
                    // renders only on the local backend (the setting value
                    // itself stays device-side and rides the document).
                    val selectedAudioDevice = source.rememberSetting(audioDeviceIdPref)
                    val defaultAudioLabel = stringResource(R.string.settings_audio_default)
                    if (capabilities.microphonePicker) {
                        val app = context.applicationContext as AppGraph
                        val audioDevices = remember { app.streamingManager.audioInputDevices() }
                        DropdownSetting(
                            title = stringResource(R.string.settings_microphone),
                            options = listOf(defaultAudioLabel) + audioDevices.map { it.second },
                            selected = audioDevices.firstOrNull { it.first.toString() == selectedAudioDevice.value }?.second
                                ?: defaultAudioLabel,
                            onSelect = { label ->
                                selectedAudioDevice.set(
                                    audioDevices.firstOrNull { it.second == label }?.first?.toString() ?: ""
                                )
                            }
                        )
                    }
                    SwitchSetting(
                        title = stringResource(R.string.settings_echo_cancellation),
                        checked = streamAudioEchoCancellation.value,
                        onCheckedChange = { streamAudioEchoCancellation.set(it) },
                        enabled = canEdit,
                    )
                    SwitchSetting(
                        title = stringResource(R.string.settings_audio_gain_boost),
                        description = stringResource(R.string.settings_audio_gain_boost_desc),
                        checked = streamAudioGainBoost.value,
                        onCheckedChange = { streamAudioGainBoost.set(it) },
                        enabled = canEdit,
                    )
                    SliderSetting(
                        commitOnRelease = source.writeStatus != null,
                        title = stringResource(R.string.settings_audio_bitrate),
                        value = streamAudioBitrateKbps.value.toFloat(),
                        range = audioBitrateSliderRange,
                        onValueChange = { streamAudioBitrateKbps.set(it.toInt()) },
                        enabled = canEdit,
                    )
                    val monoLabel = stringResource(R.string.settings_mono)
                    val stereoLabel = stringResource(R.string.settings_stereo)
                    DropdownSetting(
                        title = stringResource(R.string.settings_audio_channels),
                        options = listOf(monoLabel, stereoLabel),
                        selected = if (streamAudioChannels.value == 2) stereoLabel else monoLabel,
                        onSelect = { streamAudioChannels.set(if (it == stereoLabel) 2 else 1) },
                        enabled = canEdit,
                    )
                    SwitchSetting(
                        title = stringResource(R.string.settings_recording_audio),
                        checked = recordingAudioEnabled.value,
                        onCheckedChange = { recordingAudioEnabled.set(it) },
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
                        checked = httpsEnabled.value,
                        onCheckedChange = { httpsEnabled.set(it) }
                    )
                    SwitchSetting(
                        title = stringResource(R.string.settings_stream_auth),
                        checked = authSettings.enabled,
                        onCheckedChange = { source.updateAuthEnabled(it) }
                    )
                    if (authSettings.enabled) {
                        OutlinedTextField(
                            value = authSettings.username,
                            onValueChange = { source.updateAuthUsername(it) },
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
                                        source.updateAuthPassword(passwordText)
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

/** POST_NOTIFICATIONS is a runtime permission only from API 33; below it, posting needs no grant. */
private fun probePostNotificationsGranted(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

/**
 * The system page where the user grants this app's full-screen intent
 * permission (special app access; revoked by default for Play installs on
 * Android 14+). Declining there is survivable — the camera-resume prompt
 * falls back to a tappable notification — so this only ever opens the
 * page; it never gates the setting.
 */
private fun openFullScreenIntentSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}"))
        )
    }
}

@Composable
private fun BitrateSetting(
    setting: SettingHandle<Int>,
    title: Int,
    help: Int,
    max: Int,
    enabled: Boolean,
) {
    SliderSetting(
        title = stringResource(title),
        value = setting.value.toFloat(),
        range = StreamDefaults.BITRATE_AUTO_KBPS.toFloat()..max.toFloat(),
        steps = max / StreamDefaults.VIDEO_BITRATE_MIN_KBPS - 1,
        zeroLabel = stringResource(R.string.option_auto),
        onValueChange = { setting.set(it.toInt()) },
        enabled = enabled,
        commitOnRelease = true,
    )
    Text(stringResource(help), style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun RtspListenerControls(app: AppGraph, canEdit: Boolean) {
    val manager = app.streamingManager
    val running by manager.isRtspRunning.collectAsState()
    val enabled by manager.isRtspEnabled.collectAsState()
    val url by manager.rtspUrl.collectAsState()
    val context = LocalContext.current
    var busy by remember { mutableStateOf(false) }
    val toggle = remember(app) { StreamToggle(StreamingTransports(manager, app.streamingSession)) }
    Text(stringResource(if (running) R.string.settings_rtsp_listening else R.string.settings_rtsp_stopped))
    if (running && url.isNotBlank()) {
        androidx.compose.foundation.text.selection.SelectionContainer { Text(url) }
    }
    OutlinedButton(
        enabled = canEdit && enabled && !busy,
        onClick = {
            val stop = running
            busy = true
            app.appScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                try {
                    val result = if (stop) toggle.stopRtsp() else toggle.startRtsp()
                    StreamOutcomeReporter({}, {
                        val message = if (result is StreamStartOutcome.Disabled) R.string.settings_rtsp_disabled
                            else R.string.settings_rtsp_start_failed
                        android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_SHORT).show()
                    }).handleStreamOutcome(result)
                    if (result == StreamStartOutcome.Started || result == StreamStartOutcome.Stopped) {
                        runCatching { app.auditLog.recordLocal(if (stop) AuditActions.STREAM_STOP else AuditActions.STREAM_START, "rtsp") }
                    }
                } finally {
                    busy = false
                }
            }
        },
    ) {
        Text(if (running) stringResource(R.string.camera_stream_stop_cd, stringResource(R.string.camera_badge_rtsp))
             else stringResource(R.string.settings_start_rtsp))
    }
}
