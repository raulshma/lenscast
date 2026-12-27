package com.raulshma.lenscast.onboarding

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.raulshma.lenscast.R
import com.raulshma.lenscast.camera.UrlClipboard
import com.raulshma.lenscast.ui.theme.RecordingRed
import kotlinx.coroutines.delay

internal typealias CameraPreviewSlot = @Composable (retryKey: Any?) -> Unit

@Composable
internal fun WelcomePage(onNext: () -> Unit, onViewer: (() -> Unit)? = null) {
    val scheme = MaterialTheme.colorScheme
    OnboardingPageScaffold(
        title = stringResource(if (onViewer == null) R.string.onboarding_welcome_title else R.string.viewer_welcome_title),
        subtitle = stringResource(if (onViewer == null) R.string.onboarding_welcome_body else R.string.viewer_welcome_body),
        emblem = { StepEmblem(Icons.Default.PhotoCamera) },
        primaryButton = {
            val label = if (onViewer == null) R.string.onboarding_get_started else R.string.viewer_use_camera
            WideButton(stringResource(label), onNext)
        },
        secondaryButton = {
            if (onViewer != null) WideOutlinedButton(stringResource(R.string.viewer_use), onViewer)
        },
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(containerColor = scheme.surfaceContainerLow),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.onboarding_how_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = scheme.onSurfaceVariant,
                )
                HowStep(1, stringResource(R.string.onboarding_how_server))
                HowStep(2, stringResource(R.string.onboarding_how_browser))
                HowStep(3, stringResource(R.string.onboarding_how_control))
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = null,
                tint = scheme.primary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.onboarding_privacy_note),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

private enum class HighlightCard(
    val titleRes: Int,
    val bodyRes: Int,
    val icon: ImageVector,
    val useSecondaryTone: Boolean = false,
    val useTertiaryTone: Boolean = false,
) {
    STREAM(R.string.onboarding_feature_stream_title, R.string.onboarding_feature_stream_body, Icons.Default.Videocam),
    CAPTURE(R.string.onboarding_feature_capture_title, R.string.onboarding_feature_capture_body, Icons.Default.PhotoCamera, useSecondaryTone = true),
    MONITOR(R.string.onboarding_feature_monitor_title, R.string.onboarding_feature_monitor_body, Icons.Default.Visibility, useTertiaryTone = true),
    CONFIGURE(R.string.onboarding_feature_configure_title, R.string.onboarding_feature_configure_body, Icons.Default.Tune),
}

@Composable
internal fun HighlightsPage(onNext: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    OnboardingPageScaffold(
        title = stringResource(R.string.onboarding_highlights_title),
        subtitle = stringResource(R.string.onboarding_highlights_subtitle),
        primaryButton = {
            WideButton(stringResource(R.string.onboarding_continue), onNext)
        },
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            colors = CardDefaults.cardColors(containerColor = scheme.surfaceContainerLow),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                HighlightCard.entries.forEachIndexed { index, card ->
                    if (index > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 70.dp, end = 16.dp),
                            color = scheme.outlineVariant.copy(alpha = 0.45f),
                        )
                    }
                    val (iconBg, iconTint) = when {
                        card.useSecondaryTone -> scheme.secondaryContainer to scheme.onSecondaryContainer
                        card.useTertiaryTone -> scheme.tertiaryContainer to scheme.onTertiaryContainer
                        else -> scheme.primaryContainer to scheme.onPrimaryContainer
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Surface(
                            modifier = Modifier.size(40.dp),
                            shape = RoundedCornerShape(12.dp),
                            color = iconBg,
                            contentColor = iconTint,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = card.icon,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = stringResource(card.titleRes),
                                style = MaterialTheme.typography.titleSmall,
                                color = scheme.onSurface,
                            )
                            Text(
                                text = stringResource(card.bodyRes),
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CameraPage(
    items: List<SetupItemState>?,
    validation: CameraValidation,
    onAllow: () -> Unit,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    onNext: () -> Unit,
    cameraRetryKey: Any?,
    cameraPreview: CameraPreviewSlot,
    onSwitchCamera: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val verdict = items?.firstOrNull { it.access == SetupAccess.CAMERA }?.verdict ?: SetupVerdict.NOT_ASKED
    val deniedText = when (verdict) {
        SetupVerdict.DENIED -> stringResource(R.string.onboarding_camera_denied)
        SetupVerdict.PERMANENTLY_DENIED -> stringResource(R.string.camera_permission_blocked)
        else -> null
    }
    OnboardingPageScaffold(
        title = stringResource(R.string.onboarding_camera_title),
        subtitle = stringResource(R.string.onboarding_camera_body),
        badge = { RequiredBadge() },
        primaryButton = {
            when (validation) {
                CameraValidation.Idle -> AskButton(verdict, stringResource(R.string.onboarding_allow_camera), onAllow, onOpenSettings)
                CameraValidation.Opening -> Unit
                CameraValidation.Open -> WideButton(stringResource(R.string.onboarding_continue), onNext)
                CameraValidation.Failed, CameraValidation.Unconfirmed ->
                    WideButton(stringResource(R.string.onboarding_retry), onRetry)
            }
        },
        secondaryButton = {
            // The exit stays on screen while the camera opens too: the page
            // never holds the user hostage to a device.
            if (validation != CameraValidation.Open) {
                WideOutlinedButton(stringResource(R.string.onboarding_continue_without_camera), onNext)
            }
        },
    ) {
        // Anchored 16:9 stage: swapping from the idle placeholder into the live
        // viewfinder keeps the title and buttons in place without a jump.
        if (validation == CameraValidation.Idle) {
            Surface(
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                shape = RoundedCornerShape(20.dp),
                color = scheme.surfaceContainerLow,
                border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.6f)),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Surface(
                        modifier = Modifier.size(56.dp),
                        shape = CircleShape,
                        color = scheme.primaryContainer,
                        contentColor = scheme.onPrimaryContainer,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.PhotoCamera,
                                contentDescription = null,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.Black),
            ) {
                cameraPreview(cameraRetryKey)
                when (validation) {
                    CameraValidation.Opening -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.45f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                color = Color.White,
                                modifier = Modifier.size(32.dp),
                                strokeWidth = 3.dp,
                            )
                        }
                    }
                    CameraValidation.Open -> {
                        // The camera screen's StreamIndicator, verbatim style:
                        // one LIVE vocabulary for the whole app, legible over
                        // any feed.
                        Surface(
                            modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
                            color = RecordingRed.copy(alpha = 0.9f),
                            contentColor = Color.White,
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Surface(
                                    modifier = Modifier.size(8.dp),
                                    shape = CircleShape,
                                    color = Color.White,
                                ) {}
                                Text(
                                    text = stringResource(R.string.onboarding_camera_live_badge),
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                )
                            }
                        }
                        if (onSwitchCamera != null) {
                            IconButton(
                                onClick = onSwitchCamera,
                                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                                colors = IconButtonDefaults.iconButtonColors(
                                    containerColor = Color.Black.copy(alpha = 0.55f),
                                    contentColor = Color.White,
                                ),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Cameraswitch,
                                    contentDescription = stringResource(R.string.onboarding_camera_switch),
                                )
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }
        if (validation != CameraValidation.Idle) {
            CameraValidationLine(validation)
        } else {
            deniedText?.let {
                SetupStatusLine(text = it, icon = Icons.Default.ErrorOutline, tint = scheme.error)
            }
        }
    }
}

@Composable
private fun CameraValidationLine(validation: CameraValidation) {
    val scheme = MaterialTheme.colorScheme
    when (validation) {
        CameraValidation.Open ->
            SetupStatusLine(stringResource(R.string.onboarding_camera_ready), Icons.Default.CheckCircle, scheme.primary)
        CameraValidation.Failed ->
            SetupStatusLine(stringResource(R.string.onboarding_camera_failed), Icons.Default.ErrorOutline, scheme.error)
        CameraValidation.Unconfirmed ->
            SetupStatusLine(stringResource(R.string.onboarding_camera_unconfirmed), Icons.AutoMirrored.Filled.HelpOutline, scheme.onSurfaceVariant)
        CameraValidation.Opening -> SetupStatusLine(
            text = stringResource(R.string.onboarding_camera_opening),
            icon = null,
            tint = scheme.primary,
        )
        CameraValidation.Idle -> Unit
    }
}

@Composable
internal fun LocalNetworkPage(
    items: List<SetupItemState>?,
    onAllow: () -> Unit,
    onOpenSettings: () -> Unit,
    onNext: () -> Unit,
) {
    val verdict = items?.firstOrNull { it.access == SetupAccess.LOCAL_NETWORK }?.verdict ?: SetupVerdict.NOT_ASKED
    val granted = verdict == SetupVerdict.GRANTED
    val scheme = MaterialTheme.colorScheme
    OnboardingPageScaffold(
        title = stringResource(R.string.onboarding_local_network_title),
        subtitle = stringResource(R.string.onboarding_local_network_body),
        badge = { RequiredBadge() },
        emblem = { StepEmblem(Icons.Default.Wifi) },
        primaryButton = {
            if (granted) {
                WideButton(stringResource(R.string.onboarding_continue), onNext)
            } else {
                AskButton(verdict, stringResource(R.string.onboarding_allow_local_network), onAllow, onOpenSettings)
            }
        },
        secondaryButton = {
            if (!granted) {
                WideOutlinedButton(stringResource(R.string.onboarding_continue_without_local_network), onNext)
            }
        },
    ) {
        when (verdict) {
            SetupVerdict.GRANTED ->
                SetupStatusLine(stringResource(R.string.onboarding_local_network_ready), Icons.Default.CheckCircle, scheme.primary)
            SetupVerdict.DENIED ->
                SetupStatusLine(stringResource(R.string.onboarding_local_network_denied), Icons.Default.ErrorOutline, scheme.error)
            SetupVerdict.PERMANENTLY_DENIED ->
                SetupStatusLine(stringResource(R.string.onboarding_local_network_blocked), Icons.Default.ErrorOutline, scheme.error)
            else -> Unit
        }
    }
}

@Composable
internal fun OptionalPermissionsPage(
    items: List<SetupItemState>?,
    onSetupAction: (SetupItemState) -> Unit,
    resumeStreamsOnBoot: Boolean,
    onResumeStreamsOnBootChange: (Boolean) -> Unit,
    onNext: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val optionalItems = items?.filterNot { it.required }.orEmpty()
    OnboardingPageScaffold(
        title = stringResource(R.string.onboarding_optional_title),
        subtitle = stringResource(R.string.onboarding_optional_body),
        primaryButton = {
            WideButton(stringResource(R.string.onboarding_continue), onNext)
        },
    ) {
        if (optionalItems.isNotEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(containerColor = scheme.surfaceContainerLow),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    optionalItems.forEachIndexed { index, item ->
                        if (index > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 70.dp, end = 16.dp),
                                color = scheme.outlineVariant.copy(alpha = 0.45f),
                            )
                        }
                        OptionalAccessRow(item = item, onAction = onSetupAction)
                    }
                }
            }
        }
        ResumeOnBootCard(
            checked = resumeStreamsOnBoot,
            onCheckedChange = onResumeStreamsOnBootChange,
            descriptionRes = R.string.onboarding_resume_on_boot_body,
            containerColor = scheme.surfaceContainerLow,
            titleStyle = MaterialTheme.typography.titleSmall,
        )
    }
}

/**
 * Compact optional-access row for the onboarding tour: single-line action
 * trailing beside the description, and an inline status hint only when the
 * permission needs attention rather than stamping every untouched item.
 */
@Composable
private fun OptionalAccessRow(
    item: SetupItemState,
    onAction: (SetupItemState) -> Unit,
) {
    val visual = item.access.visual()
    val scheme = MaterialTheme.colorScheme
    val (iconBg, iconTint) = when (item.verdict) {
        SetupVerdict.GRANTED -> scheme.secondaryContainer to scheme.onSecondaryContainer
        SetupVerdict.PERMANENTLY_DENIED, SetupVerdict.DISABLED -> scheme.errorContainer to scheme.onErrorContainer
        else -> scheme.primaryContainer to scheme.onPrimaryContainer
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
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
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(visual.titleRes),
                style = MaterialTheme.typography.titleSmall,
                color = scheme.onSurface,
            )
            Text(
                text = stringResource(visual.bodyRes),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
            if (item.verdict == SetupVerdict.DENIED ||
                item.verdict == SetupVerdict.PERMANENTLY_DENIED ||
                item.verdict == SetupVerdict.DISABLED
            ) {
                Text(
                    text = setupStatusLabel(item.verdict),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (item.verdict == SetupVerdict.DENIED) scheme.onSurfaceVariant else scheme.error,
                )
            }
        }
        if (item.verdict == SetupVerdict.GRANTED) {
            Surface(
                color = scheme.secondaryContainer,
                contentColor = scheme.onSecondaryContainer,
                shape = CircleShape,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = setupStatusLabel(item.verdict),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        } else {
            setupActionLabel(item.action)?.let { label ->
                FilledTonalButton(
                    onClick = { onAction(item) },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text(label)
                }
            }
        }
    }
}

@Composable
internal fun AllSetPage(
    dashboardUrl: String?,
    dashboardUnprotected: Boolean,
    items: List<SetupItemState>?,
    onStart: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val context = LocalContext.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000)
            copied = false
        }
    }

    OnboardingPageScaffold(
        title = stringResource(R.string.onboarding_all_set_title),
        subtitle = stringResource(R.string.onboarding_all_set_body),
        emblem = {
            StepEmblem(
                icon = Icons.Default.CheckCircle,
                containerColor = scheme.secondaryContainer,
                contentColor = scheme.onSecondaryContainer,
            )
        },
        primaryButton = {
            WideButton(stringResource(R.string.onboarding_start), onStart)
        },
    ) {
        if (dashboardUrl != null) {
            val clipLabel = stringResource(R.string.onboarding_dashboard_address_label)
            val copiedMsg = stringResource(R.string.onboarding_address_copied)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = scheme.surfaceContainerHigh,
                shape = MaterialTheme.shapes.large,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = clipLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant,
                        )
                        SelectionContainer {
                            Text(
                                text = dashboardUrl,
                                style = MaterialTheme.typography.bodyLarge,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            UrlClipboard.copy(
                                context = context,
                                url = dashboardUrl,
                                fallback = dashboardUrl,
                                clipLabel = clipLabel,
                                copiedMessage = copiedMsg,
                            )
                            copied = true
                        },
                    ) {
                        Icon(
                            imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                            // The check confirms to eyes and screen readers
                            // alike — a copied state must not announce "copy".
                            contentDescription = stringResource(
                                if (copied) R.string.onboarding_address_copied else R.string.onboarding_copy_address,
                            ),
                            tint = if (copied) scheme.primary else scheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            InfoCalloutCard(
                icon = Icons.Default.Wifi,
                text = stringResource(R.string.onboarding_dashboard_offline_note),
            )
        }

        if (dashboardUnprotected) {
            InfoCalloutCard(
                icon = Icons.Default.Security,
                text = stringResource(R.string.onboarding_dashboard_security_note),
                // Full-strength container: this is the page's one warning, and
                // a muted tint let it read as a skip-me footnote.
                containerColor = scheme.tertiaryContainer,
                iconTint = scheme.onTertiaryContainer,
            )
        }

        items?.let { probed ->
            val readiness = SetupPolicy.readiness(probed)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = scheme.surfaceContainerLow,
                shape = MaterialTheme.shapes.medium,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = if (readiness.allRequiredGranted) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                        contentDescription = null,
                        tint = if (readiness.allRequiredGranted) scheme.primary else scheme.error,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = if (readiness.allRequiredGranted) {
                                stringResource(R.string.onboarding_summary_required_ready)
                            } else {
                                stringResource(R.string.onboarding_summary_camera_pending)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (readiness.allRequiredGranted) scheme.onSurface else scheme.error,
                        )
                        if (readiness.optionalTotal > 0) {
                            Text(
                                text = stringResource(
                                    R.string.onboarding_summary_optional_count,
                                    readiness.optionalGranted,
                                    readiness.optionalTotal,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        Text(
            text = stringResource(R.string.onboarding_optional_later),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
    }
}
