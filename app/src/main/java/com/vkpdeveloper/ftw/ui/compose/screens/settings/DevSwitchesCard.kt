package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.DevMode
import com.vkpdeveloper.ftw.link.DevShell
import com.vkpdeveloper.ftw.link.DevSwitchRules
import com.vkpdeveloper.ftw.link.DevSwitches
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwLazySheet
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText

/**
 * Dev Mode's test switches (Settings > Labs > Dev Mode): dark mode, text and
 * display size, a test app's language, animations and the developer options
 * testers flip, set through the debugging lane ([DevSwitches]). What they show
 * comes from the kept list, not the screen, so it holds when a display size
 * change recreates CalmOS. The header puts everything back. With Dev Mode
 * off it shows only while something couldn't be put back.
 */
@Composable
internal fun DevSwitchesCard(prefs: Prefs, devOn: Boolean) {
    val context = LocalContext.current
    val version by DevSwitches.version.collectAsStateWithLifecycle()
    val notes by DevSwitches.notes.collectAsStateWithLifecycle()
    val busy by DevSwitches.busy.collectAsStateWithLifecycle()
    val cantRestore by DevSwitches.cantRestore.collectAsStateWithLifecycle()
    // Read each time Labs redraws, since test apps are added and removed in the card above.
    val apps = prefs.devApps
    var picking by remember { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumed++ }
    // Read each time the page redraws (Dev Mode, the lane or pairing may have just changed above), and on return.
    val usable = remember(devOn, resumed, prefs.devShell, prefs.devShellPaired) { devOn && DevShell.usable(context) }
    val paired = remember(devOn, resumed, prefs.devShell, prefs.devShellPaired) { DevShell.paired(context) }
    val entries = remember(version) { DevSwitches.entries(context) }
    val physical = remember { DevSwitches.physicalDensity() }
    // The on/off switches as the phone has them, read through the lane when the card opens, on return and after
    // each change, so one CalmOS hasn't changed shows the phone's own value. Empty until read, or without the lane.
    var phone by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(usable, version, resumed) {
        phone = if (usable) DevSwitches.readToggles(context) else emptyMap()
    }
    if (!devOn && entries.isEmpty()) return
    fun set(setting: String, value: String, pkg: String?) {
        if (busy == null) DevSwitches.setFromCard(context, setting, value, pkg)
    }

    if (picking) {
        AppLanguageSheet(apps.sorted(), onDismiss = { picking = false }) { pkg, tag ->
            picking = false
            set(DevSwitchRules.APP_LOCALE, tag, pkg)
        }
    }
    SettingsCard(label = "Test switches") {
        if (entries.isEmpty()) {
            ValueRow(DevSwitchRules.header(0), "", subtitle = notes[""] ?: "These change the whole phone. Restore puts them all back, and so does turning Dev Mode off.")
        } else {
            ActionRow(
                DevSwitchRules.header(entries.size),
                if (busy == "") "…" else "Restore",
                subtitle = notes[""] ?: entries.joinToString(", ") { DevSwitches.labelOf(context, it, physical) },
            ) { if (busy == null) DevSwitches.restoreFromCard(context) }
        }
        // Shown while CalmOS can't put the list back: no lane, or Restore left some it couldn't undo.
        val forget = DevSwitchRules.mayForget(entries.isNotEmpty(), paired, cantRestore)
        val forgetWhy = if (paired) "CalmOS couldn't put some of these back." else "Without the lane CalmOS can't put these back."
        if (!usable) {
            ValueRow("Test switches", "Off", subtitle = DevSwitches.NEEDS_LANE)
        }
        if (forget) {
            val forgetNote = "$forgetWhy This leaves the settings as they are now and takes the notification away."
            if (busy != null) {
                // Not while a change or Restore runs: it would drop what that is about to keep.
                ValueRow("Forget the list", "…", subtitle = forgetNote)
            } else {
                ActionRow("Forget the list", "Forget", subtitle = forgetNote) {
                    if (DevSwitches.busy.value == null) DevSwitches.forgetList(context)
                }
            }
        }
        if (usable) {
            SwitchRows(entries.associate { it.key to it.now }, phone, entries, physical, notes, busy, apps, ::set) { picking = true }
        }
    }
}

/** The switches themselves, while the lane can set them. */
@Composable
private fun SwitchRows(
    now: Map<String, String>,
    phone: Map<String, String>,
    entries: List<DevSwitchRules.Entry>,
    physical: Int,
    notes: Map<String, String>,
    busy: String?,
    apps: Set<String>,
    onSet: (setting: String, value: String, pkg: String?) -> Unit,
    onPickLanguage: () -> Unit,
) {
    val context = LocalContext.current
    val sdk = Build.VERSION.SDK_INT
    fun set(setting: String, value: String) = onSet(setting, value, null)
    // An on/off switch CalmOS hasn't changed shows the phone's own value once read. Unread, it shows off whatever
    // the phone has, so a press turns it the other way.
    fun shown(setting: String): String? = now[setting] ?: phone[setting]
    fun toggle(setting: String, on: Boolean) = set(setting, if (shown(setting) == null) DevSwitches.TOGGLE else if (on) "on" else "off")
    fun note(key: String): String? = if (busy == key) "Changing…" else notes[key]
    ChipsRow(
        "Dark mode",
        listOf("System" to "auto", "Light" to "no", "Dark" to "yes"),
        now[DevSwitchRules.DARK],
        note(DevSwitchRules.DARK),
    ) { set(DevSwitchRules.DARK, it) }
    ChipsRow(
        "Text size",
        DevSwitchRules.fontScales(sdk).map { "$it×" to it },
        now[DevSwitchRules.FONT_SCALE],
        note(DevSwitchRules.FONT_SCALE),
    ) { set(DevSwitchRules.FONT_SCALE, it) }
    ChipsRow(
        "Display size",
        DevSwitchRules.DENSITY_NAMES.keys.map { name -> name.replaceFirstChar { it.uppercase() } to name },
        now[DevSwitchRules.DENSITY]?.let { DevSwitchRules.densityName(it, physical) ?: it },
        note(DevSwitchRules.DENSITY) ?: "CalmOS's own screens redraw at the new size too.",
    ) { set(DevSwitchRules.DENSITY, it) }
    if (sdk >= DevSwitchRules.APP_LOCALE_SDK) {
        val languages = entries.filter { it.setting == DevSwitchRules.APP_LOCALE }
        val shown = languages.joinToString(", ") { DevSwitches.labelOf(context, it, physical) }
        val failed = languages.firstNotNullOfOrNull { notes[it.key] } ?: notes.entries.firstOrNull { it.key.startsWith(DevSwitchRules.APP_LOCALE) }?.value
        ActionRow(
            "App language",
            "Pick",
            subtitle = when {
                busy?.startsWith(DevSwitchRules.APP_LOCALE) == true -> "Changing…"
                failed != null -> failed
                shown.isNotEmpty() -> shown
                apps.isEmpty() -> "Add a test app first."
                else -> "A test app's own language; only that app changes."
            },
        ) { if (apps.isNotEmpty()) onPickLanguage() }
    } else {
        ValueRow("App language", "Android 13+", subtitle = "This phone doesn't allow per-app language (Android ${Build.VERSION.RELEASE}).")
    }
    ChipsRow(
        "Animations",
        DevSwitchRules.ANIMATION_SCALES.map { (if (it == "0") "Off" else "$it×") to it },
        now[DevSwitchRules.ANIMATIONS]?.substringBefore(','),
        note(DevSwitchRules.ANIMATIONS),
    ) { set(DevSwitchRules.ANIMATIONS, it) }
    SwitchRow("Show taps", shown(DevSwitchRules.SHOW_TAPS) == "1", subtitle = note(DevSwitchRules.SHOW_TAPS)) {
        toggle(DevSwitchRules.SHOW_TAPS, it)
    }
    SwitchRow("Pointer location", shown(DevSwitchRules.POINTER_LOCATION) == "1", subtitle = note(DevSwitchRules.POINTER_LOCATION)) {
        toggle(DevSwitchRules.POINTER_LOCATION, it)
    }
    SwitchRow(
        "Don't keep activities",
        shown(DevSwitchRules.DONT_KEEP_ACTIVITIES) == "1",
        subtitle = note(DevSwitchRules.DONT_KEEP_ACTIVITIES) ?: "Apps lose each screen as soon as you leave it.",
    ) { toggle(DevSwitchRules.DONT_KEEP_ACTIVITIES, it) }
    SwitchRow(
        "Layout bounds",
        shown(DevSwitchRules.LAYOUT_BOUNDS) == "true",
        subtitle = note(DevSwitchRules.LAYOUT_BOUNDS) ?: "Restart the app to see bounds. Gone again after the phone restarts.",
    ) { toggle(DevSwitchRules.LAYOUT_BOUNDS, it) }
}

/** A title, its note, and one chip per choice; the chosen one is filled. Nothing is filled while it's as the phone had it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChipsRow(title: String, choices: List<Pair<String, String>>, chosen: String?, note: String?, onPick: (String) -> Unit) {
    Column {
        SettingsItem(title = title, subtitle = note ?: if (chosen == null) "As the phone has it" else null)
        FlowRow(
            modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for ((label, value) in choices) {
                FtwChip(label, selected = chosen != null && DevSwitchRules.number(value)?.let { it == DevSwitchRules.number(chosen) } ?: (value == chosen)) { onPick(value) }
            }
        }
    }
}

/** A test app, then one of the languages it lists (Android 13's locale_config), or the phone's own. */
@Composable
private fun AppLanguageSheet(apps: List<String>, onDismiss: () -> Unit, onPick: (pkg: String, tag: String) -> Unit) {
    val context = LocalContext.current
    var app by remember { mutableStateOf(apps.singleOrNull()) }
    val pkg = app
    if (pkg == null) {
        FtwLazySheet(onDismiss = onDismiss, title = "Which test app?") {
            item(key = "note") { SheetText("Only that app's language changes. Android forgets it when the app is uninstalled.") }
            items(apps, key = { it }) { candidate ->
                OptionLine(DevMode.labelOf(context, candidate), selected = false, sub = candidate) { app = candidate }
            }
        }
        return
    }
    val tags = remember(pkg) { DevSwitches.languagesOf(context, pkg) }
    FtwLazySheet(onDismiss = onDismiss, title = DevMode.labelOf(context, pkg)) {
        item(key = "system") { OptionLine("Phone's language", selected = false) { onPick(pkg, "system") } }
        items(tags, key = { it }) { tag ->
            OptionLine(DevSwitches.languageName(tag), selected = false, sub = tag) { onPick(pkg, tag) }
        }
    }
}
