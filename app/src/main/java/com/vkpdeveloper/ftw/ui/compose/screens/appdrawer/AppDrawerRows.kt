package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import android.view.Gravity
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.vkpdeveloper.ftw.clipboard.ClipImages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.links.LinkPlatforms
import com.vkpdeveloper.ftw.links.SavedLink
import com.vkpdeveloper.ftw.shortcuts.PinnedShortcut
import com.vkpdeveloper.ftw.ui.compose.screens.home.APP_ROW_PADDING
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.delay
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.glass.glassPress
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass

private fun gravityToTextAlign(gravity: Int): TextAlign = when (gravity) {
    Gravity.END, Gravity.RIGHT -> TextAlign.End
    Gravity.CENTER, Gravity.CENTER_HORIZONTAL -> TextAlign.Center
    else -> TextAlign.Start
}

private const val COPIED_HINT_MS = 1400L

/** Brief "copied" flag for result rows that copy on tap; clears itself. */
@Composable
private fun rememberCopiedFlag(): MutableState<Boolean> {
    val flag = remember { mutableStateOf(false) }
    LaunchedEffect(flag.value) {
        if (flag.value) {
            delay(COPIED_HINT_MS)
            flag.value = false
        }
    }
    return flag
}

@Composable
private fun CopiedHint(visible: Boolean, modifier: Modifier = Modifier) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(tween(120)),
        exit = fadeOut(tween(250)),
    ) {
        FtwText(text = "copied", style = FtwTheme.typography.textSmall, alpha = 0.6f, glow = true)
    }
}

/**
 * A single-line result that copies on tap (calculator, currency). "copied"
 * fades in on the side away from the label's edge so the value never moves.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CopyResultRow(
    text: String,
    appLabelGravity: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var copied by rememberCopiedFlag()
    val align = gravityToTextAlign(appLabelGravity)
    val click = { onClick(); copied = true }
    Row(
        modifier = if (isGlass) {
            modifier.glassResultCard(onClick = click, onLongClick = {})
        } else {
            modifier
                .fillMaxWidth()
                .combinedClickable(onClick = click, onLongClick = {})
                .padding(horizontal = 20.dp, vertical = 12.dp)
        },
        horizontalArrangement = when (align) {
            TextAlign.End -> Arrangement.End
            TextAlign.Center -> Arrangement.Center
            else -> Arrangement.Start
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (align == TextAlign.End) CopiedHint(copied, Modifier.padding(end = 12.dp))
        FtwText(
            text = text,
            glow = true,
            style = FtwTheme.typography.appName,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (align != TextAlign.End) CopiedHint(copied, Modifier.padding(start = 12.dp))
    }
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
    /** Glass only: the best match sits on a faint lens, so the eye finds what Enter opens. */
    highlight: Boolean = false,
) {
    val lens = if (highlight) {
        Modifier
            .padding(horizontal = GLASS_CARD_MARGIN)
            .glass(cornerRadius = 100.dp, tint = Color.White.copy(alpha = 0.04f))
    } else {
        Modifier
    }
    Box(modifier = modifier.fillMaxWidth().then(lens)) {
        val dotColor = FtwTheme.colors.primary
        FtwText(
            text = app.appLabel,
            glow = true,
            style = FtwTheme.typography.appName,
            textAlign = gravityToTextAlign(appLabelGravity),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (onLongClick == null) Modifier.clickable(onClick = onClick)
                    else Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
                )
                .padding(horizontal = 20.dp, vertical = APP_ROW_PADDING),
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

/**
 * A saved link among the apps: same text and height as [AppRow], with the
 * platform's icon (or a plain link glyph) just before the name.
 */
@Composable
fun LinkRow(
    link: SavedLink,
    appLabelGravity: Int,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val icon = remember(link.url) { LinkPlatforms.forUrl(link.url)?.icon ?: R.drawable.ic_link }
    GlyphNameRow(icon, link.name, appLabelGravity, onClick, onLongClick, modifier)
}

/** A pinned shortcut among the apps, marked with the same glyph app shortcuts use in search. */
@Composable
fun ShortcutRow(
    shortcut: PinnedShortcut,
    appLabelGravity: Int,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlyphNameRow(R.drawable.ic_arrow_up_right, shortcut.label, appLabelGravity, onClick, onLongClick, modifier)
}

/**
 * Same text and height as [AppRow], with a small glyph just before the name.
 * A matching gap after a centred name keeps the name itself centred.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GlyphNameRow(
    @DrawableRes icon: Int,
    name: String,
    appLabelGravity: Int,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier,
) {
    val align = gravityToTextAlign(appLabelGravity)
    Row(
        modifier = if (isGlass) {
            modifier.glassResultCard(onClick = onClick, onLongClick = onLongClick, vertical = APP_ROW_PADDING / 2)
        } else {
            modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = 20.dp, vertical = APP_ROW_PADDING)
        },
        horizontalArrangement = when (align) {
            TextAlign.End -> Arrangement.End
            TextAlign.Center -> Arrangement.Center
            else -> Arrangement.Start
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = FtwTheme.colors.primary.copy(alpha = SUBTITLE_ALPHA),
            modifier = Modifier.size(LINK_ICON_SIZE),
        )
        Spacer(Modifier.width(LINK_ICON_GAP))
        FtwText(
            text = name,
            glow = true,
            style = FtwTheme.typography.appName,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (align == TextAlign.Center) Spacer(Modifier.width(LINK_ICON_SIZE + LINK_ICON_GAP))
    }
}

private val LINK_ICON_SIZE = 16.dp
private val LINK_ICON_GAP = 10.dp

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
        modifier = if (isGlass) {
            modifier.glassResultCard(onClick = onClick, onLongClick = {})
        } else {
            modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = {})
                .padding(horizontal = 20.dp, vertical = FtwTheme.dimens.appPaddingVertical)
        },
    ) {
        IconTitle(title = settings.settingsLabel, iconRes = iconRes, appLabelGravity = appLabelGravity)
        settings.place?.let { Subtitle(text = it, appLabelGravity = appLabelGravity) }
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
            glow = true,
            style = FtwTheme.typography.appName,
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
        glow = true,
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
        modifier = if (isGlass) {
            modifier.glassResultCard(onClick = onClick, onLongClick = {})
        } else {
            modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = {})
                .padding(horizontal = 20.dp, vertical = 12.dp)
        },
    ) {
        IconTitle(title = contact.name, iconRes = iconRes, appLabelGravity = appLabelGravity)
        Subtitle(text = contact.phoneNumber, appLabelGravity = appLabelGravity)
    }
}

@Composable
fun CalculatorRow(
    calculator: SearchResult.Calculator,
    appLabelGravity: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    CopyResultRow(
        text = "= ${calculator.result}",
        appLabelGravity = appLabelGravity,
        onClick = onClick,
        modifier = modifier,
    )
}

@Composable
fun CurrencyRow(
    currency: SearchResult.Currency,
    appLabelGravity: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    CopyResultRow(
        text = "= ${currency.result} ${currency.toCurrency.uppercase()}",
        appLabelGravity = appLabelGravity,
        onClick = onClick,
        modifier = modifier,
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
    copiesOnTap: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var copied by rememberCopiedFlag()
    val click = { onClick(); if (copiesOnTap) copied = true }
    Column(
        horizontalAlignment = gravityToAlignment(appLabelGravity),
        modifier = if (isGlass) {
            modifier.glassResultCard(onClick = click, onLongClick = onLongClick)
        } else {
            modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = click,
                    onLongClick = onLongClick,
                )
                .padding(horizontal = 20.dp, vertical = 12.dp)
        },
    ) {
        IconTitle(title = title, iconRes = iconRes, appLabelGravity = appLabelGravity)
        if (subtitle.isNotBlank()) {
            Subtitle(text = if (copied) "copied" else subtitle, appLabelGravity = appLabelGravity)
        }
    }
}

/**
 * "Ask Ponshi". In the empty search it is the fixed first row: a tap opens a
 * new chat and the clock on its right opens past chats. Under a typed query
 * it is the last row, and a tap sends the query.
 */
@Composable
fun AskAiRow(
    prompt: String,
    appLabelGravity: Int,
    onClick: () -> Unit,
    onOpenHistory: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (prompt.isNotBlank()) {
        TwoLineRow(
            title = "Ask Ponshi",
            subtitle = "“$prompt”",
            appLabelGravity = appLabelGravity,
            onClick = onClick,
            modifier = modifier,
        )
        return
    }
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        TwoLineRow(title = "Ask Ponshi", subtitle = "New chat", appLabelGravity = appLabelGravity, onClick = onClick)
        Box(
            modifier = Modifier
                .padding(end = if (isGlass) GLASS_CARD_MARGIN + 4.dp else 8.dp)
                .size(48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onOpenHistory),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_hi_history),
                contentDescription = "Past chats",
                tint = FtwTheme.colors.primary.copy(alpha = SUBTITLE_ALPHA),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** A copied image in clipboard history: its thumbnail just before the label, like an icon. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ClipboardImageRow(
    item: SearchResult.ClipboardItem,
    appLabelGravity: Int,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val name = item.image.orEmpty()
    val thumb by produceState<ImageBitmap?>(null, name) {
        value = withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(ClipImages.thumb(context, name).path)?.asImageBitmap() }.getOrNull()
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = when (gravityToAlignment(appLabelGravity)) {
            Alignment.End -> Arrangement.End
            Alignment.CenterHorizontally -> Arrangement.Center
            else -> Arrangement.Start
        },
        modifier = if (isGlass) {
            modifier.glassResultCard(onClick = onClick, onLongClick = onLongClick, vertical = 8.dp)
        } else {
            modifier
                .fillMaxWidth()
                .combinedClickable(onClick = onClick, onLongClick = onLongClick)
                .padding(horizontal = 20.dp, vertical = 10.dp)
        },
    ) {
        // The tile shows through transparent and dark images, and stands in while loading.
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(FtwTheme.colors.primary.copy(alpha = 0.12f))) {
            thumb?.let { Image(bitmap = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize()) }
        }
        Spacer(Modifier.width(14.dp))
        Column(horizontalAlignment = gravityToAlignment(appLabelGravity), modifier = Modifier.weight(1f, fill = false)) {
            IconTitle(title = item.text, iconRes = 0, appLabelGravity = appLabelGravity)
            Subtitle(text = formatRelative(item.timestamp), appLabelGravity = appLabelGravity)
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

/** Inset of glass cards and capsules from the screen edges, so they float. */
internal val GLASS_CARD_MARGIN = 16.dp
private val GLASS_CARD_RADIUS = 24.dp

/**
 * Glass fill that brightens while [source] is pressed (or [lit] is set), on
 * the same soft spring as the swell. Search is always dark ink, so the fill
 * is white light at low alpha.
 */
@Composable
internal fun glassLight(source: InteractionSource, rest: Float, lit: Float, forceLit: Boolean = false): Color {
    val pressed by source.collectIsPressedAsState()
    val alpha by animateFloatAsState(
        targetValue = if (pressed || forceLit) lit else rest,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessMediumLow),
        label = "glassLight",
    )
    return Color.White.copy(alpha = alpha)
}

/**
 * Glass only: a smart result as a row straight on the wallpaper, like an app
 * row, that swells and lights up under the finger. No card at rest: a box
 * around every contact and setting buried the one lens that marks the top
 * match. Paper rows never use this.
 */
@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.glassResultCard(
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    vertical: Dp = 12.dp,
): Modifier = this.then(
    composed {
        val source = remember { MutableInteractionSource() }
        Modifier
            .fillMaxWidth()
            .padding(horizontal = GLASS_CARD_MARGIN, vertical = 4.dp)
            .glassPress(source, pressedScale = 1.03f)
            .clip(RoundedCornerShape(GLASS_CARD_RADIUS))
            .background(glassLight(source, rest = 0f, lit = 0.12f))
            .combinedClickable(interactionSource = source, indication = null, onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 18.dp, vertical = vertical)
    },
)
