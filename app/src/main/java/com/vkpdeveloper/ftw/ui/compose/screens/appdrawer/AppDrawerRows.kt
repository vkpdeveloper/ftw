package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import android.view.Gravity
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

private fun gravityToTextAlign(gravity: Int): TextAlign = when (gravity) {
    Gravity.END, Gravity.RIGHT -> TextAlign.End
    Gravity.CENTER, Gravity.CENTER_HORIZONTAL -> TextAlign.Center
    else -> TextAlign.Start
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppRow(
    app: SearchResult.App,
    appLabelGravity: Int,
    isOtherProfile: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxWidth()) {
        val dotColor = FtwTheme.colors.primary
        FtwText(
            text = app.appLabel,
            style = FtwTheme.typography.textLarge,
            textAlign = gravityToTextAlign(appLabelGravity),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (onLongClick == null) Modifier.clickable(onClick = onClick)
                    else Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
                )
                .padding(horizontal = 20.dp, vertical = FtwTheme.dimens.appPaddingVertical),
        )
        if (isOtherProfile) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 8.dp)
                    .size(4.dp)
                    .clip(CircleShape)
                    .drawBehind { drawCircle(dotColor) }
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SettingsRow(
    settings: SearchResult.Settings,
    appLabelGravity: Int,
    onClick: () -> Unit,
    iconRes: Int = 0,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = {})
            .padding(horizontal = 20.dp, vertical = FtwTheme.dimens.appPaddingVertical),
    ) {
        if (iconRes != 0) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = FtwTheme.colors.primary,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        FtwText(
            text = settings.settingsLabel,
            style = FtwTheme.typography.textLarge,
            textAlign = gravityToTextAlign(appLabelGravity),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ContactRow(
    contact: SearchResult.Contact,
    appLabelGravity: Int,
    onClick: () -> Unit,
    iconRes: Int = 0,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = {})
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        if (iconRes != 0) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = FtwTheme.colors.primary,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            FtwText(
                text = contact.name,
                style = FtwTheme.typography.textLarge,
                textAlign = gravityToTextAlign(appLabelGravity),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            FtwText(
                text = contact.phoneNumber,
                style = FtwTheme.typography.textSmall,
                textAlign = gravityToTextAlign(appLabelGravity),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CalculatorRow(
    calculator: SearchResult.Calculator,
    appLabelGravity: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FtwText(
        text = "= ${calculator.result}",
        style = FtwTheme.typography.textLarge,
        textAlign = gravityToTextAlign(appLabelGravity),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = {})
            .padding(horizontal = 20.dp, vertical = 12.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CurrencyRow(
    currency: SearchResult.Currency,
    appLabelGravity: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FtwText(
        text = "= ${currency.result} ${currency.toCurrency.uppercase()}",
        style = FtwTheme.typography.textLarge,
        textAlign = gravityToTextAlign(appLabelGravity),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = {})
            .padding(horizontal = 20.dp, vertical = 12.dp),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TwoLineRow(
    title: String,
    subtitle: String,
    appLabelGravity: Int,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {},
    iconRes: Int = 0,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        if (iconRes != 0) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = FtwTheme.colors.primary,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            FtwText(
                text = title,
                style = FtwTheme.typography.textLarge,
                textAlign = gravityToTextAlign(appLabelGravity),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
            if (subtitle.isNotBlank()) {
                FtwText(
                    text = subtitle,
                    style = FtwTheme.typography.textSmall,
                    textAlign = gravityToTextAlign(appLabelGravity),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

fun formatRelative(timestamp: Long): String {
    val diff = System.currentTimeMillis() - timestamp
    val mins = diff / 60_000
    return when {
        mins < 1 -> "just now"
        mins < 60 -> "${mins}m ago"
        mins < 1440 -> "${mins / 60}h ago"
        else -> "${mins / 1440}d ago"
    }
}
