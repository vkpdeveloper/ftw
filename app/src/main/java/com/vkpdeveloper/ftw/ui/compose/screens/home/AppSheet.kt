package com.vkpdeveloper.ftw.ui.compose.screens.home

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import android.graphics.drawable.Drawable
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.AppModel
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.AppAliasController
import com.vkpdeveloper.ftw.helper.UrlTitleHelper
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.links.LinkController
import com.vkpdeveloper.ftw.links.LinkNames
import com.vkpdeveloper.ftw.links.LinkUrls
import com.vkpdeveloper.ftw.links.SavedLink
import com.vkpdeveloper.ftw.shortcuts.PinnedShortcut
import com.vkpdeveloper.ftw.shortcuts.PinnedShortcuts
import com.vkpdeveloper.ftw.tasks.TaskItem
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/**
 * What a long-press opened the sheet on. [essentialSlot] is set when the app
 * is in Essentials; [fromEssentials] decides whether rename changes that
 * slot's label or the app's name everywhere.
 */
data class AppSheetTarget(
    val app: AppModel,
    val essentialSlot: Int?,
    val fromEssentials: Boolean,
)

/** Long-press sheet for an app. */
@Composable
fun AnimatedVisibilityScope.AppSheet(
    target: AppSheetTarget,
    onDismiss: () -> Unit,
    onToggleEssential: () -> Unit,
    onRename: (String) -> Unit,
    onInfo: () -> Unit,
    onUninstall: () -> Unit,
    onSetAliases: (List<String>) -> Unit,
) {
    var editing by remember(target) { mutableStateOf<Editing?>(null) }
    SheetScaffold(title = target.app.appLabel, titleMaxLines = 1, onDismiss = onDismiss) {
        when (editing) {
            Editing.RENAME -> EditRow(
                initial = target.app.appLabel,
                maxLength = 30,
                capitalization = KeyboardCapitalization.Words,
                onSave = { it.takeIf(String::isNotEmpty)?.let(onRename) },
            )
            Editing.ALIAS -> {
                val initial = remember(target) { AppAliasController.aliasesFor(target.app.appPackage).joinToString(", ") }
                EditRow(
                    initial = initial,
                    hint = "Other names, comma separated",
                    capitalization = KeyboardCapitalization.None,
                    onSave = { text -> onSetAliases(text.split(",").map(String::trim).filter(String::isNotEmpty)) },
                )
            }
            Editing.LINK, null -> {
                SheetAction(
                    icon = R.drawable.ic_hi_essentials,
                    label = if (target.essentialSlot != null) "Remove from Essentials" else "Add to Essentials",
                    onClick = onToggleEssential,
                )
                SheetAction(icon = R.drawable.ic_hi_rename, label = "Rename", onClick = { editing = Editing.RENAME })
                SheetAction(icon = R.drawable.ic_hi_search, label = "Other names", onClick = { editing = Editing.ALIAS })
                SheetAction(icon = R.drawable.ic_hi_info, label = "App info", onClick = onInfo)
                SheetAction(icon = R.drawable.ic_hi_delete, label = "Uninstall", onClick = onUninstall)
            }
        }
    }
}

/**
 * Long-press sheet for a saved link, from the drawer or from home. It does
 * the work itself; [onHomeChanged] lets the host refresh Essentials.
 */
@Composable
fun AnimatedVisibilityScope.LinkSheet(
    link: SavedLink,
    onDismiss: () -> Unit,
    onHomeChanged: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    var editing by remember(link) { mutableStateOf<Editing?>(null) }
    val homeSlot = remember(link) { Essentials.slotOfLink(prefs, link.id) }
    SheetScaffold(title = link.name, titleMaxLines = 1, onDismiss = onDismiss) {
        when (editing) {
            Editing.RENAME -> EditRow(
                initial = link.name,
                maxLength = LinkNames.MAX_LENGTH,
                capitalization = KeyboardCapitalization.Words,
                onSave = { name ->
                    if (name.isNotEmpty()) {
                        LinkController.update(context, link.copy(name = name))
                        onHomeChanged()
                        onDismiss()
                    }
                },
            )
            Editing.LINK -> EditRow(
                initial = link.url,
                capitalization = KeyboardCapitalization.None,
                keyboardType = KeyboardType.Uri,
                onSave = { url ->
                    if (LinkUrls.isUrl(url)) {
                        LinkController.update(context, link.copy(url = url))
                        onDismiss()
                    } else {
                        context.showToast("That's not a link")
                    }
                },
            )
            Editing.ALIAS, null -> {
                SheetAction(
                    icon = R.drawable.ic_hi_essentials,
                    label = if (homeSlot != null) "Remove from home" else "Add to home",
                    onClick = {
                        when {
                            homeSlot != null -> {
                                Essentials.remove(prefs, homeSlot)
                                context.showToast("${link.name} removed from home")
                            }
                            Essentials.addLink(prefs, link) -> context.showToast("${link.name} added to home")
                            else -> context.showToast("Home holds ${Essentials.MAX} apps and links")
                        }
                        onHomeChanged()
                        onDismiss()
                    },
                )
                SheetAction(icon = R.drawable.ic_hi_rename, label = "Rename", onClick = { editing = Editing.RENAME })
                SheetAction(icon = R.drawable.ic_link, label = "Edit link", onClick = { editing = Editing.LINK })
                SheetAction(
                    icon = R.drawable.ic_hi_delete,
                    label = "Delete",
                    onClick = {
                        LinkController.delete(context, link.id)
                        homeSlot?.let { Essentials.remove(prefs, it) }
                        context.showToast("${link.name} deleted")
                        onHomeChanged()
                        onDismiss()
                    },
                )
            }
        }
    }
}

/**
 * Long-press sheet for a pinned shortcut, from the drawer or from home. Like
 * [LinkSheet] it does the work itself; [onHomeChanged] refreshes Essentials.
 */
@Composable
fun AnimatedVisibilityScope.ShortcutSheet(
    shortcut: PinnedShortcut,
    onDismiss: () -> Unit,
    onHomeChanged: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val homeSlot = remember(shortcut) { Essentials.slotOfShortcut(prefs, shortcut) }
    SheetScaffold(title = shortcut.label, titleMaxLines = 1, onDismiss = onDismiss) {
        SheetAction(
            icon = R.drawable.ic_hi_essentials,
            label = if (homeSlot != null) "Remove from home" else "Add to home",
            onClick = {
                when {
                    homeSlot != null -> {
                        Essentials.remove(prefs, homeSlot)
                        context.showToast("${shortcut.label} removed from home")
                    }
                    Essentials.addShortcut(prefs, shortcut) -> context.showToast("${shortcut.label} added to home")
                    else -> context.showToast("Home holds ${Essentials.MAX} apps and links")
                }
                onHomeChanged()
                onDismiss()
            },
        )
        SheetAction(
            icon = R.drawable.ic_hi_delete,
            label = "Remove",
            onClick = {
                if (PinnedShortcuts.remove(context, shortcut)) {
                    homeSlot?.let { Essentials.remove(prefs, it) }
                    context.showToast("${shortcut.label} removed")
                } else {
                    context.showToast("Couldn't remove ${shortcut.label}")
                }
                onHomeChanged()
                onDismiss()
            },
        )
    }
}

/**
 * Asks before another app's "Add to home screen" shortcut joins FTW. Shown by
 * [com.vkpdeveloper.ftw.shortcuts.PinShortcutActivity] over that app.
 */
@Composable
fun AnimatedVisibilityScope.PinShortcutSheet(
    label: String,
    icon: Drawable?,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sizePx = with(LocalDensity.current) { TITLE_ICON_SIZE.roundToPx() }
    val bitmap = remember(icon, sizePx) { icon?.let { runCatching { it.toBitmap(sizePx, sizePx).asImageBitmap() }.getOrNull() } }
    SheetScaffold(title = label, titleMaxLines = 2, titleIcon = bitmap, onDismiss = onDismiss) {
        SheetAction(icon = R.drawable.ic_hi_plus, label = "Add", onClick = onAdd)
        SheetAction(icon = R.drawable.ic_hi_close, label = "Cancel", onClick = onDismiss)
    }
}

/**
 * The name step of "Save as link". Starts from a name read off the URL, then
 * swaps in the page's title once it loads, unless the user already typed.
 */
@Composable
fun AnimatedVisibilityScope.SaveLinkSheet(
    url: String,
    onDismiss: () -> Unit,
    onSaved: (SavedLink) -> Unit,
) {
    val context = LocalContext.current
    var name by remember(url) { mutableStateOf(selectAll(LinkNames.detect(url, null))) }
    var typed by remember(url) { mutableStateOf(false) }
    LaunchedEffect(url) {
        val title = UrlTitleHelper(context.applicationContext).fetchTitle(url)
        if (!typed) name = selectAll(LinkNames.detect(url, title))
    }
    SheetScaffold(title = url.substringAfter("://"), titleMaxLines = 2, onDismiss = onDismiss) {
        EditField(
            value = name,
            onValueChange = {
                if (it.text != name.text) typed = true
                if (it.text.length <= LinkNames.MAX_LENGTH) name = it
            },
            capitalization = KeyboardCapitalization.Words,
            hint = "Name",
            onSave = {
                val trimmed = name.text.trim()
                if (trimmed.isNotEmpty()) onSaved(LinkController.add(context, trimmed, url))
            },
        )
    }
}

private fun selectAll(text: String) = TextFieldValue(text, selection = TextRange(0, text.length))

/**
 * Long-press sheet for a task on the Tasks view, titled with the task itself.
 * [moveLabel] is "Move to tomorrow" for today's tasks, "Move to today" for later ones.
 */
@Composable
fun AnimatedVisibilityScope.TaskSheet(
    task: TaskItem,
    moveLabel: String,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit,
) {
    SheetScaffold(title = task.text, titleMaxLines = 3, onDismiss = onDismiss) {
        SheetAction(icon = R.drawable.ic_hi_rename, label = "Edit", onClick = onEdit)
        SheetAction(icon = R.drawable.ic_hi_arrow_right, label = moveLabel, onClick = onMove)
        SheetAction(icon = R.drawable.ic_hi_delete, label = "Delete", onClick = onDelete)
    }
}

/**
 * The floating sheet itself: scrim, panel and drag to dismiss. Called inside
 * the host's AnimatedContent so the scrim can fade while the panel slides up
 * from the bottom edge. Dragging anywhere pulls the panel down; let go past
 * [DISMISS_DRAG] or with a downward flick and it closes.
 */
@Composable
private fun AnimatedVisibilityScope.SheetScaffold(
    title: String,
    titleMaxLines: Int,
    onDismiss: () -> Unit,
    titleIcon: ImageBitmap? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val dragOffset = remember { Animatable(0f) }
    val density = LocalDensity.current
    val dismissDragPx = with(density) { DISMISS_DRAG.toPx() }
    val dismissVelocityPx = with(density) { DISMISS_VELOCITY.toPx() }
    val dragState = rememberDraggableState { delta ->
        scope.launch { dragOffset.snapTo((dragOffset.value + delta).coerceAtLeast(0f)) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .draggable(
                state = dragState,
                orientation = Orientation.Vertical,
                onDragStopped = { velocity ->
                    if (dragOffset.value > dismissDragPx || velocity > dismissVelocityPx) onDismiss()
                    else dragOffset.animateTo(0f)
                },
            ),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .animateEnterExit(enter = fadeIn(tween(200)), exit = fadeOut(tween(200)))
                .background(FtwTheme.colors.dialogShade)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
        Column(
            modifier = Modifier
                .animateEnterExit(
                    enter = slideInVertically(spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)) { it },
                    exit = slideOutVertically(tween(220)) { it },
                )
                .offset { IntOffset(0, dragOffset.value.roundToInt()) }
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(sheetColor())
                // Swallow taps so they don't reach the scrim and dismiss.
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(top = 12.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(FtwTheme.colors.primary.copy(alpha = 0.25f)),
            )
            Row(
                modifier = Modifier.padding(top = 12.dp, bottom = 8.dp, start = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (titleIcon != null) {
                    Image(
                        bitmap = titleIcon,
                        contentDescription = null,
                        modifier = Modifier.size(TITLE_ICON_SIZE),
                    )
                    Spacer(Modifier.width(14.dp))
                }
                FtwText(
                    text = title,
                    style = FtwTheme.typography.textLarge,
                    maxLines = titleMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            content()
        }
    }
}

@Composable
private fun SheetAction(@DrawableRes icon: Int, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(dockSurface())
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = FtwTheme.colors.primary.copy(alpha = 0.8f),
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(14.dp))
        FtwText(text = label, style = FtwTheme.typography.textSmall, maxLines = 1)
    }
}

private enum class Editing { RENAME, ALIAS, LINK }

/** Inline text field with Save, used for rename and other names. Empty input saves as empty. */
@Composable
private fun EditRow(
    initial: String,
    capitalization: KeyboardCapitalization,
    onSave: (String) -> Unit,
    hint: String? = null,
    maxLength: Int = Int.MAX_VALUE,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    var value by remember { mutableStateOf(selectAll(initial)) }
    EditField(
        value = value,
        onValueChange = { if (it.text.length <= maxLength) value = it },
        capitalization = capitalization,
        onSave = { onSave(value.text.trim()) },
        hint = hint,
        keyboardType = keyboardType,
    )
}

/** The field and Save button behind [EditRow], for callers that own the text. */
@Composable
private fun EditField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    capitalization: KeyboardCapitalization,
    onSave: () -> Unit,
    hint: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    val save = onSave
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(dockSurface())
            .padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = FtwTheme.typography.textSmall.copy(color = FtwTheme.colors.primary),
            cursorBrush = SolidColor(FtwTheme.colors.primary),
            keyboardOptions = KeyboardOptions(
                capitalization = capitalization,
                keyboardType = keyboardType,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { save() }),
            decorationBox = { inner ->
                if (value.text.isEmpty() && hint != null) {
                    FtwText(
                        text = hint,
                        style = FtwTheme.typography.textSmall,
                        color = FtwTheme.colors.primary.copy(alpha = 0.4f),
                        maxLines = 1,
                    )
                }
                inner()
            },
            modifier = Modifier
                .weight(1f)
                .focusRequester(focusRequester),
        )
        Box(
            modifier = Modifier
                .clickable { save() }
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            FtwText(text = "Save", style = FtwTheme.typography.textSmallBold)
        }
    }
}

private val TITLE_ICON_SIZE = 32.dp
private val DISMISS_DRAG = 96.dp
private val DISMISS_VELOCITY = 900.dp

@Composable
private fun sheetColor(): Color = if (isDarkInk()) Color(0xFF141414) else Color(0xFFF3F3F3)
