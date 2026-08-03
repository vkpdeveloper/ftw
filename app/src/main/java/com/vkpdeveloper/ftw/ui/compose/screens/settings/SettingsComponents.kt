package com.vkpdeveloper.ftw.ui.compose.screens.settings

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.privacy.LocalPrivacyMode
import com.vkpdeveloper.ftw.ui.compose.privacy.privacyBlur
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

@Composable
fun MenuRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(FtwTheme.colors.primaryShade)
            .clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 18.dp)
    ) {
        FtwText(text = title, style = FtwTheme.typography.textLarge)
        Spacer(Modifier.height(4.dp))
        FtwText(
            text = subtitle,
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans50,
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
            FtwText(
                text = if (expanded) "−" else "+",
                style = FtwTheme.typography.textLarge,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
            )
        }
        if (expanded) {
            content()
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
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(FtwTheme.colors.primaryShadeDark)
            .padding(horizontal = 12.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEachIndexed { index, option ->
            if (index > 0) Spacer(Modifier.width(24.dp))
            FtwText(
                text = option,
                style = FtwTheme.typography.textSmallBold,
                modifier = Modifier
                    .clickable { onSelect(index) }
                    .padding(vertical = 6.dp),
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
