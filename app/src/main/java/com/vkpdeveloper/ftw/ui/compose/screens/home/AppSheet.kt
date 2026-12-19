package com.vkpdeveloper.ftw.ui.compose.screens.home

import android.graphics.drawable.Drawable
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.key
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.applock.AppLock
import com.vkpdeveloper.ftw.pausedapps.PausedAppsStore
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.AppAliasController
import com.vkpdeveloper.ftw.helper.UrlTitleHelper
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.link.DevInspector
import com.vkpdeveloper.ftw.link.DevMode
import com.vkpdeveloper.ftw.link.DevRecorder
import com.vkpdeveloper.ftw.links.LinkController
import com.vkpdeveloper.ftw.links.LinkNames
import com.vkpdeveloper.ftw.links.LinkUrls
import com.vkpdeveloper.ftw.links.SavedLink
import com.vkpdeveloper.ftw.shortcuts.PinnedShortcut
import com.vkpdeveloper.ftw.shortcuts.PinnedShortcuts
import com.vkpdeveloper.ftw.tasks.TaskItem
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheetInPlace
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SHEET_TITLE_ICON_SIZE
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetAction
import androidx.compose.foundation.interaction.MutableInteractionSource
import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.glass.glassPress
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass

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

/** How search treats an app, set from its drawer sheet. */
class SearchMarks(
    val pinned: Boolean,
    val neverSuggest: Boolean,
    val onTogglePin: () -> Unit,
    val onToggleNeverSuggest: () -> Unit,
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
    search: SearchMarks? = null,
    /** Set when the sheet came from the Notifications view: dismisses what that app has waiting. */
    onClearNotifications: (() -> Unit)? = null,
) {
    var editing by remember(target) { mutableStateOf<Editing?>(null) }
    val aliases = remember(target) { AppAliasController.aliasesFor(target.app.appPackage) }
    FtwSheetInPlace(title = target.app.appLabel, titleMaxLines = 1, onDismiss = onDismiss) {
        when (editing) {
            Editing.RENAME -> EditRow(
                initial = target.app.appLabel,
                maxLength = 30,
                capitalization = KeyboardCapitalization.Words,
                onSave = { it.takeIf(String::isNotEmpty)?.let(onRename) },
            )
            Editing.ALIAS -> AliasEditor(appLabel = target.app.appLabel, initial = aliases, onSave = onSetAliases)
            Editing.LINK, null -> {
                SheetAction(
                    icon = R.drawable.ic_hi_essentials,
                    label = if (target.essentialSlot != null) "Remove from Home" else "Add to Home",
                    onClick = onToggleEssential,
                )
                onClearNotifications?.let {
                    SheetAction(icon = R.drawable.ic_hi_notifications_off, label = "Clear notifications", onClick = it)
                }
                SheetAction(icon = R.drawable.ic_hi_rename, label = "Rename", onClick = { editing = Editing.RENAME })
                PauseAndLockActions(app = target.app, onDone = onDismiss)
                SheetAction(
                    icon = R.drawable.ic_hi_search,
                    label = "Alias",
                    detail = aliases.joinToString(", ").ifEmpty { null },
                    onClick = { editing = Editing.ALIAS },
                )
                search?.let {
                    SheetAction(
                        icon = R.drawable.ic_hi_arrow_up,
                        label = if (it.pinned) "Unpin from top of search" else "Pin to top of search",
                        onClick = it.onTogglePin,
                    )
                    SheetAction(
                        icon = if (it.neverSuggest) R.drawable.ic_hi_check_circle else R.drawable.ic_hi_cancel_circle,
                        label = if (it.neverSuggest) "Suggest again" else "Never suggest",
                        onClick = it.onToggleNeverSuggest,
                    )
                }
                DevInspectAction(app = target.app, onDone = onDismiss)
                DevRecordAction(app = target.app, onDone = onDismiss)
                SheetAction(icon = R.drawable.ic_hi_info, label = "App info", onClick = onInfo)
                SheetAction(icon = R.drawable.ic_hi_delete, label = "Uninstall", onClick = onUninstall)
            }
        }
    }
}

/** Dev Mode's Inspect, on a test app's sheet (full build, Dev Mode on): opens the app with its elements outlined. */
@Composable
private fun DevInspectAction(app: AppModel, onDone: () -> Unit) {
    if (!com.vkpdeveloper.ftw.BuildConfig.PHONE_SYNC_FULL) return
    val context = LocalContext.current
    // Test apps are this profile's: a work copy of the same app isn't one.
    val testApp = remember(app.appPackage, app.user) {
        app.user == android.os.Process.myUserHandle() && DevMode.enabled(context) && app.appPackage in Prefs(context).devApps
    }
    if (!testApp) return
    SheetAction(
        icon = R.drawable.ic_hi_wrench,
        label = "Inspect",
        detail = "Outlines its elements and checks accessibility",
        onClick = {
            DevInspector.start(context, app.appPackage)
            onDone()
        },
    )
}

/**
 * Dev Mode's Record while testing, on a test app's sheet (full build, Dev Mode on): Android asks the person to
 * allow the recording, then the app opens and its screen is recorded to a video on the phone. While one runs,
 * Stop recording saves it.
 */
@Composable
private fun DevRecordAction(app: AppModel, onDone: () -> Unit) {
    if (!com.vkpdeveloper.ftw.BuildConfig.PHONE_SYNC_FULL) return
    val context = LocalContext.current
    val testApp = remember(app.appPackage, app.user) {
        app.user == android.os.Process.myUserHandle() && DevMode.enabled(context) && app.appPackage in Prefs(context).devApps
    }
    if (!testApp) return
    // Follows a recording that starts or ends while the sheet is open.
    val recording = DevRecorder.version.collectAsState().value.let { DevRecorder.recording() }
    if (recording) {
        SheetAction(
            icon = R.drawable.ic_hi_stop,
            label = "Stop recording",
            detail = "Saves the video on this phone",
            onClick = {
                DevRecorder.stop(context)
                onDone()
            },
        )
        return
    }
    SheetAction(
        icon = R.drawable.ic_hi_camera,
        label = "Record while testing",
        detail = "Records the screen to a video on this phone. Android asks you first",
        onClick = {
            DevRecorder.start(context, app.appPackage, app.appLabel)?.let { context.showToast(it, android.widget.Toast.LENGTH_LONG) }
            onDone()
        },
    )
}

/**
 * Pause and Lock, right where an app is held. Both use the same lists as
 * Settings > System: Pause starts at once and unpausing waits, as on the
 * Paused apps page, and shows only while that page's list is the one in use. Lock asks for the fingerprint or screen lock first, as
 * App lock does, and turns App lock on if it was off.
 */
@Composable
private fun PauseAndLockActions(app: AppModel, onDone: () -> Unit) {
    val context = LocalContext.current
    val pkg = app.appPackage
    val label = app.appLabel
    // CalmOS itself can be neither: it is the way back to the switches.
    if (pkg == context.packageName) return
    val prefs = remember { Prefs(context) }
    val paused = remember { PausedAppsStore(context).also { it.applyDueChanges() } }
    val isPaused = remember(pkg) { pkg in paused.packages }
    val unpausesIn = remember(pkg) { paused.unpauseRemaining(pkg)?.let { ((it + 59_999L) / 60_000L).coerceAtLeast(1L) } }
    val unpausing = unpausesIn != null
    val wait = remember { paused.waitMinutes }
    // A profile other than Personal keeps its own paused list, set on its page.
    val personalList = remember { com.vkpdeveloper.ftw.profiles.ProfileStore.pausedApps(context) == null }
    if (personalList) SheetAction(
        icon = if (isPaused && !unpausing) R.drawable.ic_hi_check_circle else R.drawable.ic_hi_pause,
        label = "Pause",
        detail = when {
            unpausesIn != null -> "Unpauses in $unpausesIn min"
            isPaused -> "On, $wait min wait"
            else -> "Opens after a $wait min wait"
        },
        onClick = {
            when {
                !isPaused -> {
                    paused.pause(pkg)
                    context.showToast("$label paused")
                }
                unpausing -> {
                    paused.cancelUnpause(pkg)
                    context.showToast("$label stays paused")
                }
                else -> {
                    paused.requestUnpause(pkg)
                    context.showToast("$label unpauses in $wait min")
                }
            }
            onDone()
        },
    )

    val lockable = remember(pkg) { pkg !in AppLock.alwaysOpen(context) }
    if (!lockable) return
    val changes = remember(context) { AppLock.changes(context) }
    val locked = remember(pkg) { prefs.appLockEnabled && pkg in prefs.appLockPackages }
    SheetAction(
        icon = if (locked) R.drawable.ic_hi_check_circle else R.drawable.ic_hi_lock,
        label = "Lock",
        detail = if (locked) "On" else "Asks for your fingerprint",
        onClick = {
            val lock = !locked
            changes.ask(if (lock) "Lock $label" else "Stop locking $label") {
                val live = prefs.appLockPackages
                prefs.appLockPackages = if (lock) live + pkg else live - pkg
                if (lock && !prefs.appLockEnabled) prefs.appLockEnabled = true
                context.showToast(if (lock) "$label locked" else "$label unlocked")
                onDone()
            }
        },
    )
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
    FtwSheetInPlace(title = link.name, titleMaxLines = 1, onDismiss = onDismiss) {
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
                    label = if (homeSlot != null) "Remove from Home" else "Add to Home",
                    onClick = {
                        when {
                            homeSlot != null -> {
                                Essentials.remove(prefs, homeSlot)
                                context.showToast("${link.name} removed from Home")
                            }
                            Essentials.addLink(prefs, link) -> context.showToast("${link.name} added to Home")
                            else -> context.showToast(context.getString(R.string.home_full, Essentials.MAX))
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
    FtwSheetInPlace(title = shortcut.label, titleMaxLines = 1, onDismiss = onDismiss) {
        SheetAction(
            icon = R.drawable.ic_hi_essentials,
            label = if (homeSlot != null) "Remove from Home" else "Add to Home",
            onClick = {
                when {
                    homeSlot != null -> {
                        Essentials.remove(prefs, homeSlot)
                        context.showToast("${shortcut.label} removed from Home")
                    }
                    Essentials.addShortcut(prefs, shortcut) -> context.showToast("${shortcut.label} added to Home")
                    else -> context.showToast(context.getString(R.string.home_full, Essentials.MAX))
                }
                onHomeChanged()
                onDismiss()
            },
        )
        SheetAction(
            icon = R.drawable.ic_hi_delete,
            label = "Delete",
            onClick = {
                if (PinnedShortcuts.remove(context, shortcut)) {
                    homeSlot?.let { Essentials.remove(prefs, it) }
                    context.showToast("${shortcut.label} deleted")
                } else {
                    context.showToast("Couldn't delete ${shortcut.label}")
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
    val sizePx = with(LocalDensity.current) { SHEET_TITLE_ICON_SIZE.roundToPx() }
    val bitmap = remember(icon, sizePx) { icon?.let { runCatching { it.toBitmap(sizePx, sizePx).asImageBitmap() }.getOrNull() } }
    FtwSheetInPlace(title = label, titleMaxLines = 2, titleIcon = bitmap, onDismiss = onDismiss) {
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
    FtwSheetInPlace(title = url.substringAfter("://"), titleMaxLines = 2, onDismiss = onDismiss) {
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
    FtwSheetInPlace(title = task.text, titleMaxLines = 3, onDismiss = onDismiss) {
        SheetAction(icon = R.drawable.ic_hi_rename, label = "Edit", onClick = onEdit)
        SheetAction(icon = R.drawable.ic_hi_arrow_right, label = moveLabel, onClick = onMove)
        SheetAction(icon = R.drawable.ic_hi_delete, label = "Delete", onClick = onDelete)
    }
}

private enum class Editing { RENAME, ALIAS, LINK }

/**
 * Aliases as chips. Enter or a comma turns the typed text into a chip, × removes
 * one, Done saves. Repeats and the app's own name are skipped: search already
 * finds the app by its name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AliasEditor(appLabel: String, initial: List<String>, onSave: (List<String>) -> Unit) {
    val aliases = remember { initial.toMutableStateList() }
    var field by remember { mutableStateOf(TextFieldValue("")) }
    fun add(raw: String) {
        val alias = raw.trim().take(AppAliasController.MAX_ALIAS_LENGTH)
        if (alias.isEmpty() || alias.equals(appLabel.trim(), ignoreCase = true)) return
        if (aliases.size >= AppAliasController.MAX_ALIASES_PER_APP) return
        if (aliases.none { it.equals(alias, ignoreCase = true) }) aliases += alias
    }
    if (aliases.isNotEmpty()) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
        ) {
            aliases.forEach { alias -> key(alias) { AliasChip(alias) { aliases.remove(alias) } } }
        }
    }
    EditField(
        value = field,
        onValueChange = { next ->
            if (',' in next.text) {
                val parts = next.text.split(',')
                parts.dropLast(1).forEach(::add)
                val rest = parts.last().trimStart()
                field = TextFieldValue(rest, selection = TextRange(rest.length))
            } else {
                field = next
            }
        },
        capitalization = KeyboardCapitalization.None,
        hint = if (aliases.size >= AppAliasController.MAX_ALIASES_PER_APP) "That's the most aliases" else "Add alias, like \"mail\"",
        actionLabel = "Done",
        onImeDone = {
            if (field.text.isBlank()) {
                onSave(aliases.toList())
            } else {
                add(field.text)
                field = TextFieldValue("")
            }
        },
        onSave = {
            add(field.text)
            onSave(aliases.toList())
        },
    )
}

@Composable
private fun AliasChip(alias: String, onRemove: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .height(36.dp)
            .then(
                if (isGlass) {
                    Modifier
                        .glassPress(source, pressedScale = 1.08f)
                        .glass(cornerRadius = 18.dp)
                        .clip(CircleShape)
                        .clickable(interactionSource = source, indication = null, onClickLabel = "Remove $alias", onClick = onRemove)
                } else {
                    Modifier
                        .clip(CircleShape)
                        .background(dockSurface())
                        .clickable(onClickLabel = "Remove $alias", onClick = onRemove)
                },
            )
            .padding(start = 14.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FtwText(text = alias, style = FtwTheme.typography.textSmall, maxLines = 1)
        Spacer(Modifier.width(6.dp))
        Icon(
            painter = painterResource(R.drawable.ic_hi_close),
            contentDescription = null,
            tint = FtwTheme.colors.primary.copy(alpha = 0.6f),
            modifier = Modifier.size(14.dp),
        )
    }
}

/** Inline text field with Save, used for rename and links. Empty input saves as empty. */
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
    actionLabel: String = "Save",
    /** What the keyboard's Done key does, when it shouldn't just save. */
    onImeDone: (() -> Unit)? = null,
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    val save = onSave
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .then(
                // Glass: the field is a glass capsule, like iOS 26 search fields.
                if (isGlass) Modifier.glass(cornerRadius = 26.dp).clip(CircleShape)
                else Modifier.clip(RoundedCornerShape(16.dp)).background(dockSurface()),
            )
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
            keyboardActions = KeyboardActions(onDone = { (onImeDone ?: save)() }),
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
            FtwText(text = actionLabel, style = FtwTheme.typography.textSmallBold)
        }
    }
}
