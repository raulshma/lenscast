package com.raulshma.lenscast.onboarding

import android.content.Context
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.raulshma.lenscast.AppGraph
import com.raulshma.lenscast.R
import com.raulshma.lenscast.camera.findActivity
import com.raulshma.lenscast.settings.SwitchSetting

/** The resume-on-boot card, for the tests to find its switch by. */
internal const val RESUME_ON_BOOT_TAG = "setup-resume-on-boot"

/** Visual and copy metadata for a [SetupAccess], shared by the checklist and onboarding pages. */
internal data class SetupAccessVisual(
    @param:StringRes val titleRes: Int,
    @param:StringRes val bodyRes: Int,
    val icon: ImageVector,
)

internal fun SetupAccess.visual(): SetupAccessVisual = when (this) {
    SetupAccess.CAMERA -> SetupAccessVisual(
        titleRes = R.string.setup_camera_title,
        bodyRes = R.string.setup_camera_body,
        icon = Icons.Default.PhotoCamera,
    )
    SetupAccess.LOCAL_NETWORK -> SetupAccessVisual(
        titleRes = R.string.setup_local_network_title,
        bodyRes = R.string.setup_local_network_body,
        icon = Icons.Default.Wifi,
    )
    SetupAccess.NOTIFICATIONS -> SetupAccessVisual(
        titleRes = R.string.setup_notifications_title,
        bodyRes = R.string.setup_notifications_body,
        icon = Icons.Default.Notifications,
    )
    SetupAccess.MICROPHONE -> SetupAccessVisual(
        titleRes = R.string.setup_microphone_title,
        bodyRes = R.string.setup_microphone_body,
        icon = Icons.Default.Mic,
    )
    SetupAccess.BATTERY_OPTIMIZATION -> SetupAccessVisual(
        titleRes = R.string.setup_battery_title,
        bodyRes = R.string.setup_battery_body,
        icon = Icons.Default.BatterySaver,
    )
}

/**
 * Runs a single setup item's allowed action. Nothing here decides a verdict —
 * the launcher's result and every resume re-probe the platform.
 */
internal fun runSetupItemAction(
    context: Context,
    item: SetupItemState,
    permissionLauncher: ActivityResultLauncher<String>,
) {
    val app = context.applicationContext as AppGraph
    when (item.action) {
        SetupAction.OPEN_APP_SETTINGS -> SetupRemediation.openAppSettings(context)
        SetupAction.OPEN_NOTIFICATION_SETTINGS -> SetupRemediation.openNotificationSettings(context)
        SetupAction.ALLOW, SetupAction.TRY_AGAIN -> {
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
        SetupAction.NONE -> Unit
    }
}

/** The verdict's chip text — one vocabulary for the guide, the checklist and the card. */
@Composable
internal fun setupStatusLabel(verdict: SetupVerdict): String = when (verdict) {
    SetupVerdict.GRANTED -> stringResource(R.string.setup_status_granted)
    SetupVerdict.NOT_ASKED -> stringResource(R.string.setup_status_not_asked)
    SetupVerdict.DENIED -> stringResource(R.string.setup_status_denied)
    SetupVerdict.PERMANENTLY_DENIED -> stringResource(R.string.setup_status_blocked)
    SetupVerdict.DISABLED -> stringResource(R.string.setup_status_disabled)
}

/** The action's button text; null for [SetupAction.NONE] (a granted row has no button). */
@Composable
internal fun setupActionLabel(action: SetupAction): String? = when (action) {
    SetupAction.NONE -> null
    SetupAction.ALLOW -> stringResource(R.string.setup_action_allow)
    SetupAction.TRY_AGAIN -> stringResource(R.string.setup_action_try_again)
    SetupAction.OPEN_APP_SETTINGS, SetupAction.OPEN_NOTIFICATION_SETTINGS ->
        stringResource(R.string.setup_action_open_settings)
}

/**
 * A verdict as a tonal chip. Only the two states whose way back runs
 * through system Settings carry the error tint; "not set up" and a
 * plain decline are still one tap away from the dialog.
 */
@Composable
internal fun SetupStatusChip(verdict: SetupVerdict, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val (container, content) = when (verdict) {
        SetupVerdict.GRANTED -> scheme.secondaryContainer to scheme.onSecondaryContainer
        SetupVerdict.PERMANENTLY_DENIED, SetupVerdict.DISABLED -> scheme.errorContainer to scheme.onErrorContainer
        else -> scheme.surfaceContainerHigh to scheme.onSurfaceVariant
    }
    // The resolved states carry their own tonal weight; the neutral ones
    // are a single tonal step from the card around them, too quiet to
    // carry the pill's boundary — the outline keeps a neutral chip
    // legible as a chip.
    val outline = when (verdict) {
        SetupVerdict.GRANTED, SetupVerdict.PERMANENTLY_DENIED, SetupVerdict.DISABLED -> null
        else -> BorderStroke(1.dp, scheme.outline)
    }
    Surface(
        modifier = modifier,
        color = container,
        contentColor = content,
        shape = RoundedCornerShape(8.dp),
        border = outline,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (verdict == SetupVerdict.GRANTED) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = setupStatusLabel(verdict),
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

/**
 * Shared card for one [SetupItemState]: leading tonal icon, what it unlocks,
 * the live verdict chip, and the single action the verdict allows.
 */
@Composable
internal fun SetupAccessCard(
    item: SetupItemState,
    onAction: (SetupItemState) -> Unit,
    modifier: Modifier = Modifier,
) {
    val visual = item.access.visual()
    val scheme = MaterialTheme.colorScheme
    val (iconBg, iconTint) = when (item.verdict) {
        SetupVerdict.GRANTED -> scheme.secondaryContainer to scheme.onSecondaryContainer
        SetupVerdict.PERMANENTLY_DENIED, SetupVerdict.DISABLED -> scheme.errorContainer to scheme.onErrorContainer
        else -> scheme.primaryContainer to scheme.onPrimaryContainer
    }
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = scheme.surfaceContainer),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Surface(
                    modifier = Modifier.size(40.dp),
                    color = iconBg,
                    contentColor = iconTint,
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = visual.icon,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(visual.titleRes),
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        color = scheme.onSurface,
                    )
                    Text(
                        text = stringResource(visual.bodyRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SetupStatusChip(verdict = item.verdict)
                Spacer(modifier = Modifier.weight(1f))
                setupActionLabel(item.action)?.let { label ->
                    // Tonal, not filled: this is one row's action among
                    // several, and the page's exit (Continue, Start) stays
                    // the only filled button — the finish card's Review is
                    // tonal for the same reason.
                    FilledTonalButton(onClick = { onAction(item) }) { Text(label) }
                }
            }
        }
    }
}

/** One finding under a page or a row: an icon and the sentence. The icon carries the tint; the text stays readable. */
@Composable
internal fun SetupStatusLine(
    text: String,
    icon: ImageVector?,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * The resume-on-boot setting beside the optional accesses, on the guide's
 * optional page and the checklist's optional group alike — the same
 * switch Settings › Background & display carries, in [SetupAccessCard]'s
 * chrome so the group reads as one. Unlike an access it is a plain
 * preference: nothing to probe, no verdict, so no status chip and no
 * action button.
 */
@Composable
internal fun ResumeOnBootCard(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    @StringRes descriptionRes: Int = R.string.setup_resume_on_boot_description,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    titleStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodyMedium,
) {
    val scheme = MaterialTheme.colorScheme
    Card(
        modifier = Modifier.fillMaxWidth().testTag(RESUME_ON_BOOT_TAG),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = containerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Surface(
                modifier = Modifier.size(40.dp),
                color = scheme.primaryContainer,
                contentColor = scheme.onPrimaryContainer,
                shape = RoundedCornerShape(12.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.RestartAlt,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                SwitchSetting(
                    title = stringResource(R.string.settings_resume_on_boot),
                    description = stringResource(descriptionRes),
                    checked = checked,
                    onCheckedChange = onCheckedChange,
                    titleStyle = titleStyle,
                )
            }
        }
    }
}
