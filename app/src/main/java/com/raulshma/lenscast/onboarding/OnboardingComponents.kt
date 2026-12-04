package com.raulshma.lenscast.onboarding

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import com.raulshma.lenscast.R

/**
 * Skip on every page except the last — there it would sit beside a Start
 * button that already is the exit; Back appears from the second page (the
 * first page's Back is the system's, and it leaves). The counter overlays
 * the row's center rather than sharing it with the side buttons: a Skip
 * wider than Back's 48dp would otherwise drag the label off screen-center.
 */
@Composable
internal fun OnboardingChrome(
    page: Int,
    pageCount: Int,
    onBack: () -> Unit,
    onSkip: () -> Unit,
    showSkip: Boolean,
) {
    val progress by animateFloatAsState(
        targetValue = (page + 1) / pageCount.toFloat(),
        label = "onboarding-progress",
    )
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(48.dp)) {
            if (page > 0) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.align(Alignment.TopStart).padding(start = 4.dp),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.nav_back),
                    )
                }
            }
            Text(
                text = stringResource(R.string.onboarding_step_counter, page + 1, pageCount),
                modifier = Modifier.align(Alignment.Center),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (showSkip) {
                TextButton(
                    onClick = onSkip,
                    modifier = Modifier.align(Alignment.TopEnd).padding(end = 8.dp),
                ) { Text(stringResource(R.string.onboarding_skip)) }
            }
        }
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
            strokeCap = StrokeCap.Round,
        )
    }
}

/**
 * One page: the heading and its content scroll inside a centered readable
 * column (`widthIn(max = 560.dp)`); the actions stay pinned under them,
 * so an exit is on screen whatever the font scale or screen width.
 */
@Composable
internal fun OnboardingPageScaffold(
    title: String,
    primaryButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    badge: (@Composable () -> Unit)? = null,
    hero: (@Composable () -> Unit)? = null,
    secondaryButton: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                // widthIn before fillMaxSize: after fillMaxSize the incoming
                // min is pinned to max, and the cap can never narrow.
                .widthIn(max = 560.dp)
                .fillMaxSize(),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                hero?.invoke()
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // An eyebrow, not a trailing pill: inline, a two-line
                    // heading centers a trailing badge between its lines,
                    // where it reads loose and starts to feel part of the
                    // second line instead of the heading's label.
                    badge?.invoke()
                    // A polite live region: a page change composes a new heading,
                    // and TalkBack reads it without a focus grab.
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineMedium,
                        modifier = Modifier
                            .semantics {
                                heading()
                                liveRegion = LiveRegionMode.Polite
                            },
                    )
                }
                content()
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                primaryButton()
                secondaryButton()
            }
        }
    }
}

@Composable
internal fun WideButton(label: String, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(label) }
}

@Composable
internal fun WideOutlinedButton(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(label) }
}

/** The ask page's one primary action, by verdict: the dialog while it still shows, Settings once it never will. */
@Composable
internal fun AskButton(
    verdict: SetupVerdict,
    allowLabel: String,
    onAllow: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    when (SetupPolicy.action(verdict)) {
        SetupAction.TRY_AGAIN -> WideButton(stringResource(R.string.setup_action_try_again), onAllow)
        SetupAction.OPEN_APP_SETTINGS -> WideButton(stringResource(R.string.setup_action_open_settings), onOpenSettings)
        else -> WideButton(allowLabel, onAllow)
    }
}

@Composable
internal fun RequiredBadge() {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(
            text = stringResource(R.string.onboarding_required),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

/**
 * The page's hero: a full-width tonal band with the icon centred over a
 * soft glow. A 68dp tile at the column's start left two thirds of the row
 * empty beside it; the band makes the column's width the hero's own. It
 * is 80dp tall on a phone's column — short enough for the welcome page to
 * fit without scrolling — and grows with the column, up to a cap, so a
 * landscape's or tablet's wider column is not handed a slab.
 */
@Composable
internal fun HeroIcon(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.primaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
) {
    Surface(
        modifier = modifier.fillMaxWidth().heroBandHeight(),
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(28.dp),
    ) {
        // The tile keeps its share of the band as the band grows: fixed
        // at its phone size, it would be lost in a landscape's band.
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            val tileSize = maxHeight * HeroTileShare
            // A circle as tall as the band: the glow is spent exactly on
            // the band's edge, so no rim of it is ever cut off.
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .aspectRatio(1f)
                    .background(
                        // The same hue, faded only in alpha: a transparent
                        // black would grey the glow's rim.
                        Brush.radialGradient(listOf(contentColor.copy(alpha = 0.18f), contentColor.copy(alpha = 0f))),
                        CircleShape,
                    ),
            )
            Box(
                modifier = Modifier
                    .size(tileSize)
                    .background(contentColor.copy(alpha = 0.12f), RoundedCornerShape(tileSize / 3)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(tileSize / 2),
                )
            }
        }
    }
}

private val HeroBandHeight = 80.dp
private val HeroBandMaxHeight = 112.dp
private val HeroBandPhoneColumnWidth = 345.dp
private const val HeroTileShare = 0.6f

/** The band's height at the measured width: [HeroBandHeight] on a phone's column, in proportion beyond it, capped at [HeroBandMaxHeight]. */
private fun Modifier.heroBandHeight(): Modifier = layout { measurable, constraints ->
    val width = constraints.maxWidth
    val height = (width.toDp() * (HeroBandHeight / HeroBandPhoneColumnWidth))
        .coerceIn(HeroBandHeight, HeroBandMaxHeight)
        .roundToPx()
    val placeable = measurable.measure(Constraints.fixed(width, height))
    layout(width, height) { placeable.place(0, 0) }
}

/** One numbered step of the welcome page's "how it works". */
@Composable
internal fun HowStep(number: Int, text: String) {
    Row(
        // Top, not center: a step can wrap to a second line, and a badge
        // centered on the whole block would float in the gap between the
        // lines instead of leading the step.
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            modifier = Modifier.size(26.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            shape = CircleShape,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(text = number.toString(), style = MaterialTheme.typography.labelMedium)
            }
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** Tonal callout box for privacy, security, or offline guidance. */
@Composable
internal fun InfoCalloutCard(
    icon: ImageVector,
    text: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer,
    iconTint: Color = MaterialTheme.colorScheme.primary,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = containerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
