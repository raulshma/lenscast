package com.raulshma.lenscast.onboarding

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SettingsApplications
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.raulshma.lenscast.AppGraph
import com.raulshma.lenscast.R
import com.raulshma.lenscast.navigation.AppSettingsSection
import com.raulshma.lenscast.ui.components.LensCastSectionCard
import com.raulshma.lenscast.ui.components.LensCastTopBar
import kotlinx.coroutines.launch

/**
 * The checklist's configuration rows: the setting group's name, icon, which
 * settings screen holds it — and, on the app-settings one, which section.
 */
enum class SetupConfigRow(
    /** The app-settings section the row opens; null for the camera-settings screen. */
    val section: AppSettingsSection?,
    @param:StringRes val titleRes: Int,
    @param:StringRes val bodyRes: Int,
    val icon: ImageVector,
) {
    STREAMS(
        AppSettingsSection.STREAMING,
        R.string.setup_config_streams_title,
        R.string.setup_config_streams_body,
        Icons.Default.WifiTethering,
    ),
    SECURITY(
        AppSettingsSection.SECURITY,
        R.string.setup_config_security_title,
        R.string.setup_config_security_body,
        Icons.Default.Security,
    ),
    BACKGROUND(
        AppSettingsSection.BACKGROUND,
        R.string.setup_config_background_title,
        R.string.setup_config_background_body,
        Icons.Default.SettingsApplications,
    ),
    GEOTAG(
        null,
        R.string.setup_config_geotag_title,
        R.string.setup_config_geotag_body,
        Icons.Default.LocationOn,
    ),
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
    onOpenWelcomeGuide: (() -> Unit)? = null,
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
    // The settings store's value, the same flow the Settings › Background &
    // display row reads; the Settings Applier folds the write into the boot
    // receiver gate.
    val resumeStreamsOnBoot by app.settingsDataStore.resumeStreamsOnBoot.collectAsState()
    val scope = rememberCoroutineScope()

    SetupChecklistContent(
        items = items,
        onNavigateBack = onNavigateBack,
        onAction = { runSetupItemAction(context, it, permissionLauncher) },
        onConfigure = { row ->
            val section = row.section
            if (section == null) onOpenCameraSettings() else onOpenAppSettings(section)
        },
        onOpenWelcomeGuide = onOpenWelcomeGuide,
        resumeStreamsOnBoot = resumeStreamsOnBoot,
        onResumeStreamsOnBootChange = { enabled ->
            scope.launch { app.settingsDataStore.saveResumeStreamsOnBoot(enabled) }
        },
    )
}

/** The checklist, rendered from the live items so the tests compose it without a graph. */
@Composable
internal fun SetupChecklistContent(
    items: List<SetupItemState>?,
    onNavigateBack: () -> Unit,
    onAction: (SetupItemState) -> Unit,
    onConfigure: (SetupConfigRow) -> Unit,
    resumeStreamsOnBoot: Boolean,
    onOpenWelcomeGuide: (() -> Unit)? = null,
    onResumeStreamsOnBootChange: (Boolean) -> Unit = {},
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
            verticalArrangement = Arrangement.spacedBy(14.dp),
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
                item { SetupReadinessCard(readiness = SetupPolicy.readiness(probed)) }
                // The guide's replay sits where it is seen without
                // scrolling: a fresh route entry starts the tour at its
                // first page, and nothing the user has set up changes.
                if (onOpenWelcomeGuide != null) {
                    item { ReplayGuideCard(onOpenWelcomeGuide) }
                }
                accessSection(R.string.setup_required_header, probed.filter { it.required }, onAction)
                accessSection(R.string.setup_optional_header, probed.filter { !it.required }, onAction)
                // The same card the guide's optional page carries: a plain
                // preference, so it follows the access rows rather than
                // counting as one.
                item { ResumeOnBootCard(checked = resumeStreamsOnBoot, onCheckedChange = onResumeStreamsOnBootChange) }
                item { ConfigCard(onConfigure = onConfigure) }
            }
        }
    }
}

@Composable
private fun SetupReadinessCard(readiness: SetupReadiness) {
    val scheme = MaterialTheme.colorScheme
    val animatedProgress by animateFloatAsState(
        targetValue = readiness.progress,
        label = "setup-readiness-progress",
    )
    val (container, iconBg, iconTint, icon, headline) = when {
        readiness.allGranted -> ReadinessStyle(
            container = scheme.secondaryContainer.copy(alpha = 0.55f),
            iconBg = scheme.secondaryContainer,
            iconTint = scheme.onSecondaryContainer,
            icon = Icons.Default.CheckCircle,
            headline = stringResource(R.string.setup_all_done),
        )
        readiness.allRequiredGranted -> ReadinessStyle(
            container = scheme.surfaceContainerHigh,
            iconBg = scheme.primaryContainer,
            iconTint = scheme.onPrimaryContainer,
            icon = Icons.Default.Tune,
            headline = stringResource(R.string.setup_readiness_optional_pending),
        )
        else -> ReadinessStyle(
            container = scheme.errorContainer.copy(alpha = 0.35f),
            iconBg = scheme.errorContainer,
            iconTint = scheme.onErrorContainer,
            icon = Icons.Default.WarningAmber,
            headline = stringResource(R.string.setup_readiness_required_pending),
        )
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = container),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    modifier = Modifier.size(40.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = iconBg,
                    contentColor = iconTint,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(22.dp))
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.titleSmall,
                        color = scheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.setup_progress_summary, readiness.granted, readiness.total),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            LinearProgressIndicator(
                progress = { animatedProgress },
                modifier = Modifier.fillMaxWidth(),
                strokeCap = StrokeCap.Round,
            )
        }
    }
}

private data class ReadinessStyle(
    val container: androidx.compose.ui.graphics.Color,
    val iconBg: androidx.compose.ui.graphics.Color,
    val iconTint: androidx.compose.ui.graphics.Color,
    val icon: ImageVector,
    val headline: String,
)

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
            modifier = Modifier.padding(top = 6.dp),
        )
    }
    items(rows, key = { it.access.name }) { SetupAccessCard(it, onAction) }
}

/** "Make it yours": the configuration the guide introduced, as tap-through rows. */
@Composable
private fun ConfigCard(onConfigure: (SetupConfigRow) -> Unit) {
    LensCastSectionCard(title = stringResource(R.string.setup_config_header)) {
        SetupConfigRow.entries.forEachIndexed { index, row ->
            if (index > 0) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            }
            ConfigNavigationRow(
                icon = row.icon,
                title = stringResource(row.titleRes),
                body = stringResource(row.bodyRes),
                onClick = { onConfigure(row) },
            )
        }
    }
}

/** The guide's replay: one row, named for what it does, right under the readiness summary. */
@Composable
private fun ReplayGuideCard(onOpenWelcomeGuide: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        ConfigNavigationRow(
            icon = Icons.Default.Replay,
            title = stringResource(R.string.setup_replay_guide_title),
            body = stringResource(R.string.setup_replay_guide_body),
            onClick = onOpenWelcomeGuide,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

@Composable
private fun ConfigNavigationRow(
    icon: ImageVector,
    title: String,
    body: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClickLabel = stringResource(R.string.setup_configure), onClick = onClick)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            modifier = Modifier.size(36.dp),
            shape = RoundedCornerShape(10.dp),
            color = scheme.surfaceContainerHigh,
            contentColor = scheme.onSurfaceVariant,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(20.dp))
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface)
            Text(text = body, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = scheme.onSurfaceVariant,
        )
    }
}
