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
    Column(
        horizontalAlignment = gravityToAlignment(appLabelGravity),
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = {})
            .padding(horizontal = 20.dp, vertical = FtwTheme.dimens.appPaddingVertical),
    ) {
        IconTitle(title = settings.settingsLabel, iconRes = iconRes, appLabelGravity = appLabelGravity)
    }
}

private fun gravityToAlignment(gravity: Int): Alignment.Horizontal = when (gravity) {
    Gravity.END, Gravity.RIGHT -> Alignment.End
    Gravity.CENTER, Gravity.CENTER_HORIZONTAL -> Alignment.CenterHorizontally
    else -> Alignment.Start
}

/** Secondary lines recede so the eye lands on the title first. */
private const val SUBTITLE_ALPHA = 0.6f

/**
 * Title with its type icon sitting right next to it. The icon used to be pinned
 * to the row's start edge, which with right-aligned labels left it a whole
 * screen-width away from the text it described. Placed just before the label,
 * the label's own edge still lines up with plain app rows.
 */
@Composable
private fun IconTitle(title: String, iconRes: Int, appLabelGravity: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (iconRes != 0) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = FtwTheme.colors.primary.copy(alpha = SUBTITLE_ALPHA),
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(10.dp))
        }
        FtwText(
            text = title,
            style = FtwTheme.typography.textLarge,
            textAlign = gravityToTextAlign(appLabelGravity),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

@Composable
private fun Subtitle(text: String, appLabelGravity: Int) {
    FtwText(
        text = text,
        style = FtwTheme.typography.textSmall,
        textAlign = gravityToTextAlign(appLabelGravity),
        alpha = SUBTITLE_ALPHA,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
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
    Column(
        horizontalAlignment = gravityToAlignment(appLabelGravity),
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = {})
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        IconTitle(title = contact.name, iconRes = iconRes, appLabelGravity = appLabelGravity)
        Subtitle(text = contact.phoneNumber, appLabelGravity = appLabelGravity)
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
    Column(
        horizontalAlignment = gravityToAlignment(appLabelGravity),
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        IconTitle(title = title, iconRes = iconRes, appLabelGravity = appLabelGravity)
        if (subtitle.isNotBlank()) {
            Subtitle(text = subtitle, appLabelGravity = appLabelGravity)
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
