package com.raulshma.lenscast.onboarding

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.raulshma.lenscast.AppGraph
import com.raulshma.lenscast.R
import com.raulshma.lenscast.camera.findActivity
import com.raulshma.lenscast.navigation.AppSettingsSection
import com.raulshma.lenscast.ui.components.LensCastSectionCard
import com.raulshma.lenscast.ui.components.LensCastTopBar

/**
 * The checklist's configuration rows: the setting group's name, which
 * settings screen holds it — and, on the app-settings one, which section.
 */
enum class SetupConfigRow(
    /** The app-settings section the row opens; null for the camera-settings screen. */
    val section: AppSettingsSection?,
    @StringRes val titleRes: Int,
    @StringRes val bodyRes: Int,
) {
    STREAMS(AppSettingsSection.STREAMING, R.string.setup_config_streams_title, R.string.setup_config_streams_body),
    SECURITY(AppSettingsSection.SECURITY, R.string.setup_config_security_title, R.string.setup_config_security_body),
    BACKGROUND(AppSettingsSection.BACKGROUND, R.string.setup_config_background_title, R.string.setup_config_background_body),
    GEOTAG(null, R.string.setup_config_geotag_title, R.string.setup_config_geotag_body),
    ;

    /** True for the camera-settings screen; false for the app-settings one. */
    val opensCameraSettings: Boolean
        get() = section == null
}

/**
 * Setup & permissions — the first-run guide's persistent checklist. Every
 * access is info (what it unlocks), ask (one button, on the user's tap)
 * and validate (the live verdict chip); the configuration the guide
 * introduced follows as tap-through rows. Local-only: a paired device's
 * permissions are its own.
 *
 * The screen holds no state of its own — [SetupStatus] is the one live
 * status, so nothing here survives a configuration change by accident.
 */
@Composable
fun SetupChecklistScreen(
    onNavigateBack: () -> Unit,
    /** Opens the app-settings screen on the section a configuration row names. */
    onOpenAppSettings: (AppSettingsSection) -> Unit,
    onOpenCameraSettings: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as AppGraph
    val probes = remember(context) { AndroidSetupProbes(context, app.powerManager) }

    // One launcher for every runtime permission: the result callback only
    // re-probes — a verdict never comes from the dialog's answer.
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        app.setupStatus.refresh(probes)
    }

    // Every resume re-probes: this is what validates a grant made in
    // system Settings and the battery-exemption dialog's answer.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) app.setupStatus.refresh(probes)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) { app.setupStatus.refresh(probes) }

    val items by app.setupStatus.items.collectAsState()

    SetupChecklistContent(
        items = items,
        onNavigateBack = onNavigateBack,
        onAction = { runSetupAction(context, it, permissionLauncher) },
        onConfigure = { row ->
            val section = row.section
            if (section == null) onOpenCameraSettings() else onOpenAppSettings(section)
        },
    )
}

/**
 * Runs the row's one allowed action. Nothing here decides a verdict — the
 * launcher's result and every resume re-probe the platform.
 */
private fun runSetupAction(
    context: Context,
    item: SetupItemState,
    permissionLauncher: ActivityResultLauncher<String>,
) {
    val app = context.applicationContext as AppGraph
    if (item.action == SetupAction.OPEN_APP_SETTINGS) {
        SetupRemediation.openAppSettings(context)
    } else if (item.action == SetupAction.OPEN_NOTIFICATION_SETTINGS) {
        SetupRemediation.openNotificationSettings(context)
    } else if (item.action == SetupAction.ALLOW || item.action == SetupAction.TRY_AGAIN) {
        if (item.access == SetupAccess.BATTERY_OPTIMIZATION) {
            // A special access: the system's own dialog, every time.
            context.findActivity()?.let { app.powerManager.requestIgnoreBatteryOptimization(it) }
        } else {
            // Record the ask the moment it launches — the marker is what
            // later tells "never asked" from "don't ask again".
            app.setupStatus.markAsked(item.access)
            item.access.runtimePermission?.let { permissionLauncher.launch(it) }
        }
    }
}

/** The checklist, rendered from the live items so the tests compose it without a graph. */
@Composable
internal fun SetupChecklistContent(
    items: List<SetupItemState>?,
    onNavigateBack: () -> Unit,
    onAction: (SetupItemState) -> Unit,
    onConfigure: (SetupConfigRow) -> Unit,
) {
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            LensCastTopBar(title = stringResource(R.string.setup_entry_title), onNavigateBack = onNavigateBack)
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Text(
                    text = stringResource(R.string.setup_entry_summary),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val probed = items
            if (probed == null) {
                // No probe pass yet: a progress line, never a guessed verdict.
                item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
            } else {
                if (probed.none { it.pending }) {
                    item {
                        SetupStatusLine(
                            text = stringResource(R.string.setup_all_done),
                            icon = Icons.Default.CheckCircle,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                accessSection(R.string.setup_required_header, probed.filter { it.required }, onAction)
                accessSection(R.string.setup_optional_header, probed.filter { !it.required }, onAction)
                item { ConfigCard(onConfigure = onConfigure) }
            }
        }
    }
}

private fun LazyListScope.accessSection(
    @StringRes header: Int,
    rows: List<SetupItemState>,
    onAction: (SetupItemState) -> Unit,
) {
    // An empty group renders nothing: the optional header must not hang
    // over an empty list on an API level with nothing optional.
    if (rows.isEmpty()) return
    item {
        Text(
            text = stringResource(header),
            style = MaterialTheme.typography.titleMediumEmphasized,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
    items(rows) { SetupAccessRow(it, onAction) }
}

/** One access: what it unlocks, the live verdict, and the one action the verdict allows. */
@Composable
private fun SetupAccessRow(item: SetupItemState, onAction: (SetupItemState) -> Unit) {
    val (titleRes, bodyRes) = when (item.access) {
        SetupAccess.CAMERA -> R.string.setup_camera_title to R.string.setup_camera_body
        SetupAccess.LOCAL_NETWORK -> R.string.setup_local_network_title to R.string.setup_local_network_body
        SetupAccess.NOTIFICATIONS -> R.string.setup_notifications_title to R.string.setup_notifications_body
        SetupAccess.MICROPHONE -> R.string.setup_microphone_title to R.string.setup_microphone_body
        SetupAccess.BATTERY_OPTIMIZATION -> R.string.setup_battery_title to R.string.setup_battery_body
    }
    LensCastSectionCard(title = stringResource(titleRes), description = stringResource(bodyRes)) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SetupStatusChip(verdict = item.verdict)
            Spacer(modifier = Modifier.weight(1f))
            setupActionLabel(item.action)?.let { label ->
                Button(onClick = { onAction(item) }) { Text(label) }
            }
        }
    }
}

/** "Make it yours": the configuration the guide introduced, one tap-through row per setting group. */
@Composable
private fun ConfigCard(onConfigure: (SetupConfigRow) -> Unit) {
    LensCastSectionCard(title = stringResource(R.string.setup_config_header)) {
        SetupConfigRow.entries.forEachIndexed { index, row ->
            if (index > 0) {
                HorizontalDivider(modifier = Modifier.padding(bottom = 8.dp))
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClickLabel = stringResource(R.string.setup_configure)) { onConfigure(row) }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(text = stringResource(row.titleRes), style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = stringResource(row.bodyRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
