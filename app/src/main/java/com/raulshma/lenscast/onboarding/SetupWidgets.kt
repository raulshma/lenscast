package com.raulshma.lenscast.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.raulshma.lenscast.R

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
    Surface(modifier = modifier, color = container, contentColor = content, shape = RoundedCornerShape(8.dp)) {
        Text(
            text = setupStatusLabel(verdict),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
        )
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
