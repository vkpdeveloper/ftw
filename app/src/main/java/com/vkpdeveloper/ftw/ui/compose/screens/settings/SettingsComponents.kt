package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.privacy.LocalPrivacyMode
import com.vkpdeveloper.ftw.ui.compose.privacy.privacyBlur
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/**
 * One panel of related settings rows under a small caps label — the same
 * shape the Setup hub uses, so the two screens read as one system.
 */
@Composable
fun MenuGroup(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(FtwTheme.colors.primaryShade)
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        FtwText(
            text = title.uppercase(),
            style = FtwTheme.typography.textSmallBold,
            color = FtwTheme.colors.primaryTrans80,
            modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
        )
        content()
    }
}

@Composable
fun MenuDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(FtwTheme.colors.primaryShadeDark)
    )
}

@Composable
fun MenuRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            FtwText(text = title, style = FtwTheme.typography.textMedium)
            Spacer(Modifier.height(2.dp))
            FtwText(
                text = subtitle,
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans50,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        FtwText(
            text = "›",
            style = FtwTheme.typography.textLarge,
            color = FtwTheme.colors.primaryTrans50,
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}

@Composable
fun HiddenSubScreenTitleSpace(title: String) {
    FtwText(
        text = title,
        style = FtwTheme.typography.textLarge,
        modifier = Modifier
            .alpha(0f)
            .clearAndSetSemantics {},
    )
    Spacer(Modifier.height(20.dp))
}

@Composable
fun SettingsRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color? = null,
    valueIsAmount: Boolean = false,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
) {
    val privacyOn by LocalPrivacyMode.current
    // A Row, not a Box: overlaying the two at opposite edges let a long value
    // (an email address, say) draw straight over its own label. Here the label
    // keeps its intrinsic width, the value takes the rest and ellipsizes.
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        FtwText(
            text = label,
            style = FtwTheme.typography.textSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 8.dp),
        )
        Spacer(Modifier.width(12.dp))
        FtwText(
            text = value,
            style = FtwTheme.typography.textSmallBold,
            color = valueColor ?: FtwTheme.colors.primary,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(end = 8.dp)
                .privacyBlur(valueIsAmount && privacyOn),
        )
    }
}

@Composable
fun AccordionSection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(FtwTheme.colors.primaryShade)
            .padding(12.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggle() }
                .padding(vertical = 4.dp)
        ) {
            FtwText(
                text = title,
                style = FtwTheme.typography.textLarge,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            )
            PlusMinus(
                expanded = expanded,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 10.dp),
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(ACCORDION_MS, easing = FastOutSlowInEasing), expandFrom = Alignment.Top) +
                fadeIn(tween(ACCORDION_MS - 80, delayMillis = 80)),
            exit = shrinkVertically(tween(ACCORDION_MS - 40, easing = FastOutSlowInEasing), shrinkTowards = Alignment.Top) +
                fadeOut(tween(120)),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

private const val ACCORDION_MS = 260

/** The accordion's + spins a half turn and drops its upright stroke to become −, in step with the content. */
@Composable
private fun PlusMinus(expanded: Boolean, modifier: Modifier = Modifier) {
    val progress by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = tween(ACCORDION_MS, easing = FastOutSlowInEasing),
        label = "plusMinus",
    )
    val color = FtwTheme.colors.primary
    Canvas(modifier = modifier.size(14.dp).rotate(180f * progress)) {
        val stroke = 1.4.dp.toPx()
        val half = size.minDimension / 2
        drawLine(color, Offset(center.x - half, center.y), Offset(center.x + half, center.y), stroke, StrokeCap.Round)
        val upright = half * (1f - progress)
        if (upright > 0f) {
            drawLine(color, Offset(center.x, center.y - upright), Offset(center.x, center.y + upright), stroke, StrokeCap.Round)
        }
    }
}

@Composable
fun SectionDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 12.dp)
            .height(1.dp)
            .background(FtwTheme.colors.primaryShadeDark)
    )
}

@Composable
fun OptionSelector(
    options: List<String>,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    selectedIndex: Int = -1,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(FtwTheme.colors.primaryShadeDark)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEachIndexed { index, option ->
            val selected = index == selectedIndex
            FtwText(
                text = option,
                style = FtwTheme.typography.textSmallBold,
                color = if (selected || selectedIndex < 0) FtwTheme.colors.primary else FtwTheme.colors.primaryTrans80,
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .then(
                        if (selected) Modifier.background(FtwTheme.colors.primary.copy(alpha = 0.18f))
                        else Modifier
                    )
                    .clickable { onSelect(index) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
fun NumberSelector(
    range: IntRange,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(FtwTheme.colors.primaryShadeDark)
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        range.forEach { num ->
            FtwText(
                text = num.toString(),
                style = FtwTheme.typography.textSmall,
                modifier = Modifier
                    .clickable { onSelect(num) }
                    .padding(vertical = 8.dp, horizontal = 4.dp),
            )
        }
    }
}
