package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.Manifest
import android.annotation.SuppressLint
import android.app.TimePickerDialog
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.habits.HabitsRegistry
import com.vkpdeveloper.ftw.profiles.Dnd
import com.vkpdeveloper.ftw.profiles.Profile
import com.vkpdeveloper.ftw.profiles.ProfileAuto
import com.vkpdeveloper.ftw.profiles.ProfileEffects
import com.vkpdeveloper.ftw.profiles.ProfileGeofences
import com.vkpdeveloper.ftw.profiles.ProfileRule
import com.vkpdeveloper.ftw.profiles.ProfileRules
import com.vkpdeveloper.ftw.profiles.ProfileStarter
import com.vkpdeveloper.ftw.profiles.ProfileStore
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInk
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.Calendar
import java.util.Locale

// ── list ─────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfilesPage(onBack: () -> Unit, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    val snap by ProfileStore.state.collectAsStateWithLifecycle()
    var creating by remember { mutableStateOf(false) }

    SettingsPage(title = "Profiles", onBack = onBack) {
        SettingsCard {
            snap.profiles.forEach { profile ->
                NavRow(profile.name, value = if (profile.id == snap.activeId) "On" else null) { onOpen(profile.id) }
            }
            AddRow("New profile") { creating = true }
        }
        if (snap.multiple) SettingsNote("Swipe sideways on home to switch. When two profiles' rules match, the higher one wins.")
    }

    if (creating) {
        var starter by remember { mutableStateOf(ProfileStarter.BLANK) }
        EditValueSheet(
            title = "New profile",
            initial = "",
            hint = "Name",
            saveLabel = "Create",
            onDismiss = { creating = false },
            onSave = { name ->
                creating = false
                onOpen(ProfileStore.create(context, starter, name.ifBlank { starter.label }).id)
            },
            extra = {
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProfileStarter.entries.forEach { FtwChip(it.label, it == starter) { starter = it } }
                }
                Spacer(Modifier.height(12.dp))
            },
        )
    }
}

// ── one profile ──────────────────────────────────────────────────────────────

private enum class ProfileSheet { NAME, ADD_RULE, TIME, WIFI, BLUETOOTH, PLACE, HABITS, PAUSED, DELETE }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfilePage(profileId: String, viewModel: MainViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snap by ProfileStore.state.collectAsStateWithLifecycle()
    val profile = snap.profiles.firstOrNull { it.id == profileId }
    if (profile == null) {
        SettingsPage(title = "Profile", onBack = onBack) {}
        return
    }
    val save: (Profile) -> Unit = { ProfileStore.update(context, it) }
    var sheet by remember { mutableStateOf<ProfileSheet?>(null) }
    // The rule a sheet edits, or null for a new one.
    var editingRule by remember { mutableStateOf<ProfileRule?>(null) }
    var policyAccess by remember { mutableStateOf(ProfileEffects.hasPolicyAccess(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { policyAccess = ProfileEffects.hasPolicyAccess(context) }
    val needsPolicy = { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

    fun replaceRule(old: ProfileRule?, new: ProfileRule?) {
        val rules = profile.switchWhen.toMutableList()
        val at = old?.let { rules.indexOf(it) } ?: -1
        when {
            new == null -> if (at >= 0) rules.removeAt(at)
            at >= 0 -> rules[at] = new
            new !in rules -> rules += new
        }
        save(profile.copy(switchWhen = rules))
        sheet = null
        editingRule = null
    }

    SettingsPage(title = profile.name, onBack = onBack) {
        SettingsCard {
            ValueRow("Name", profile.name) { sheet = ProfileSheet.NAME }
            if (profile.id != snap.activeId) {
                ActionRow("Not on now", "Switch") { ProfileAuto.switchManually(context, profile.id) }
            }
            val others = snap.profiles.filterNot { it.isPersonal }
            val rank = others.indexOfFirst { it.id == profile.id }
            if (!profile.isPersonal && others.size > 1 && rank > 0) {
                ActionRow("Priority ${rank + 1} of ${others.size}", "Move up") {
                    val ids = others.map { it.id }.toMutableList()
                    ids.removeAt(rank)
                    ids.add(rank - 1, profile.id)
                    ProfileStore.reorder(context, ids)
                }
            }
        }

        if (profile.isPersonal) {
            SettingsNote("Personal is on when no other profile's rule matches.")
        } else {
            SettingsCard(label = "Switch when") {
                profile.switchWhen.forEach { rule ->
                    ValueRow(ruleTitle(rule), ruleValue(context, rule)) {
                        editingRule = rule
                        sheet = when (rule) {
                            is ProfileRule.Time -> ProfileSheet.TIME
                            is ProfileRule.Wifi -> ProfileSheet.WIFI
                            is ProfileRule.Bluetooth -> ProfileSheet.BLUETOOTH
                            is ProfileRule.Place -> ProfileSheet.PLACE
                            ProfileRule.Headphones -> null.also { replaceRule(rule, null) }
                        }
                    }
                }
                AddRow("Add a rule") { sheet = ProfileSheet.ADD_RULE }
            }
        }

        SettingsCard(label = "Home") {
            val ink = ProfileStore.inkOf(context, profile.id)
            ChoiceRow(
                title = "Ink",
                options = FtwInk.entries.map { it.displayName },
                selected = FtwInk.entries.indexOf(ink),
                onSelect = { ProfileStore.setInk(context, profile.id, FtwInk.entries[it]) },
            )
            val essentials = ProfileStore.essentialsOf(context, profile.id)
            ValueRow("Essentials", if (essentials.isEmpty()) "None" else essentials.joinToString { it.label })
            SwitchRow("Notifications view", Profile.VIEW_NOTIFICATIONS in profile.views) { on ->
                save(profile.copy(views = Profile.ALL_VIEWS.filter { if (it == Profile.VIEW_NOTIFICATIONS) on else it in profile.views }))
            }
            SwitchRow("Tasks view", Profile.VIEW_TASKS in profile.views) { on ->
                save(profile.copy(views = Profile.ALL_VIEWS.filter { if (it == Profile.VIEW_TASKS) on else it in profile.views }))
            }
            if (!profile.isPersonal) {
                val habits = profile.habits
                NavRow("Habits on home", value = habits?.size?.toString() ?: "Same as Personal") { sheet = ProfileSheet.HABITS }
            }
            ChoiceRow(
                title = "Notifications",
                options = listOf("All apps", "Essentials only"),
                selected = if (profile.notifications == Profile.NOTIFICATIONS_ESSENTIALS) 1 else 0,
                onSelect = {
                    save(profile.copy(notifications = if (it == 1) Profile.NOTIFICATIONS_ESSENTIALS else Profile.NOTIFICATIONS_ALL))
                },
            )
        }
        if (!profile.isPersonal) {
            SettingsNote("Essentials change on home while this profile is on.")
        }

        SettingsCard(label = "Phone") {
            SwitchRow("Do Not Disturb", profile.dnd != null) { on ->
                if (on && !policyAccess) needsPolicy() else save(profile.copy(dnd = if (on) Dnd() else null))
            }
            val dnd = profile.dnd
            if (dnd != null && Build.VERSION.SDK_INT >= ProfileEffects.ZEN_RULE_SDK) {
                ChoiceRow(
                    title = "Who gets through",
                    options = listOf("Starred contacts", "Contacts", "Anyone", "No one"),
                    selected = Dnd.CALLS.indexOf(dnd.calls).coerceAtLeast(0),
                    onSelect = { save(profile.copy(dnd = dnd.copy(calls = Dnd.CALLS[it]))) },
                )
                SwitchRow("Repeat callers", dnd.repeatCallers) { save(profile.copy(dnd = dnd.copy(repeatCallers = it))) }
            }
            ChoiceRow(
                title = "Ringer",
                options = listOf("Leave as is", "Ring", "Vibrate", "Silent"),
                selected = Profile.RINGERS.indexOf(profile.ringer) + 1,
                onSelect = {
                    if (it > 0 && !policyAccess) needsPolicy()
                    else save(profile.copy(ringer = Profile.RINGERS.getOrNull(it - 1)))
                },
            )
            if (Build.VERSION.SDK_INT >= ProfileEffects.GRAYSCALE_SDK) {
                SwitchRow("Grayscale", profile.grayscale) { on ->
                    if (on && !policyAccess) needsPolicy() else save(profile.copy(grayscale = on))
                }
            }
            if (ProfileEffects.hasWorkProfile(context)) {
                ChoiceRow(
                    title = "Work apps",
                    options = listOf("Leave as is", "On", "Off"),
                    selected = when (profile.workApps) { null -> 0; true -> 1; false -> 2 },
                    onSelect = { save(profile.copy(workApps = when (it) { 1 -> true; 2 -> false; else -> null })) },
                )
            }
            if (!profile.isPersonal) {
                NavRow("Paused apps", value = profile.pausedApps.size.takeIf { it > 0 }?.toString()) {
                    viewModel.getAppList()
                    sheet = ProfileSheet.PAUSED
                }
            }
        }

        if (!profile.isPersonal) {
            Spacer(Modifier.height(18.dp))
            GhostButton("Delete profile") { sheet = ProfileSheet.DELETE }
        }
    }

    when (sheet) {
        ProfileSheet.NAME -> EditValueSheet(
            title = "Name",
            initial = profile.name,
            onDismiss = { sheet = null },
            onSave = {
                save(profile.copy(name = it))
                sheet = null
            },
        )
        ProfileSheet.ADD_RULE -> FtwBottomSheet(onDismiss = { sheet = null }, title = "Switch when") {
            SheetAction("Time and days", onClick = { editingRule = null; sheet = ProfileSheet.TIME })
            SheetAction("Wi-Fi", onClick = { editingRule = null; sheet = ProfileSheet.WIFI })
            SheetAction("Bluetooth device", onClick = { editingRule = null; sheet = ProfileSheet.BLUETOOTH })
            if (ProfileRule.Headphones !in profile.switchWhen) {
                SheetAction("Wired headphones", onClick = { replaceRule(null, ProfileRule.Headphones) })
            }
            SheetAction("Place", onClick = { editingRule = null; sheet = ProfileSheet.PLACE })
        }
        ProfileSheet.TIME -> TimeRuleSheet(
            initial = editingRule as? ProfileRule.Time,
            onDismiss = { sheet = null },
            onSave = { replaceRule(editingRule, it) },
        )
        ProfileSheet.WIFI -> WifiRuleSheet(
            initial = editingRule as? ProfileRule.Wifi,
            onDismiss = { sheet = null },
            onSave = { replaceRule(editingRule, it) },
        )
        ProfileSheet.BLUETOOTH -> BluetoothRuleSheet(
            initial = editingRule as? ProfileRule.Bluetooth,
            onDismiss = { sheet = null },
            onSave = { replaceRule(editingRule, it) },
        )
        ProfileSheet.PLACE -> PlaceRuleSheet(
            initial = editingRule as? ProfileRule.Place,
            onDismiss = { sheet = null },
            onSave = { replaceRule(editingRule, it) },
        )
        ProfileSheet.HABITS -> HabitsOnHomeSheet(
            initial = profile.habits,
            onDismiss = { sheet = null },
            onSave = {
                save(profile.copy(habits = it))
                sheet = null
            },
        )
        ProfileSheet.PAUSED -> PausedAppsSheet(
            viewModel = viewModel,
            initial = profile.pausedApps.toSet(),
            onDismiss = { sheet = null },
            onSave = {
                save(profile.copy(pausedApps = it.sorted()))
                sheet = null
            },
        )
        ProfileSheet.DELETE -> FtwBottomSheet(onDismiss = { sheet = null }, title = "Delete ${profile.name}?") {
            SettingsNote("Its tasks move to Personal.")
            Spacer(Modifier.height(10.dp))
            SolidButton("Delete") {
                sheet = null
                onBack()
                scope.launch { ProfileStore.delete(context, profile.id) }
            }
        }
        null -> Unit
    }
}

// ── rule sheets ──────────────────────────────────────────────────────────────

/** Remove for an existing rule, beside Save. */
@Composable
private fun RuleButtons(canSave: Boolean, existing: Boolean, onRemove: () -> Unit, onSave: () -> Unit) {
    Spacer(Modifier.height(16.dp))
    SolidButton("Save", enabled = canSave, onClick = onSave)
    if (existing) {
        Spacer(Modifier.height(8.dp))
        GhostButton("Remove rule", onClick = onRemove)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimeRuleSheet(initial: ProfileRule.Time?, onDismiss: () -> Unit, onSave: (ProfileRule.Time?) -> Unit) {
    val context = LocalContext.current
    var days by remember { mutableStateOf(initial?.days ?: (1..5).toSet()) }
    var from by remember { mutableStateOf(initial?.from ?: "09:00") }
    var to by remember { mutableStateOf(initial?.to ?: "18:00") }
    fun pick(current: String, set: (String) -> Unit) {
        val (h, m) = current.split(":").map { it.toInt() }
        TimePickerDialog(
            context,
            { _, hour, minute -> set("%02d:%02d".format(Locale.US, hour, minute)) },
            h, m,
            android.text.format.DateFormat.is24HourFormat(context),
        ).show()
    }
    FtwBottomSheet(onDismiss = onDismiss, title = "Time and days") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DAY_LETTERS.forEachIndexed { i, letter ->
                val day = i + 1
                FtwChip(letter, day in days, Modifier.weight(1f)) { days = if (day in days) days - day else days + day }
            }
        }
        Spacer(Modifier.height(14.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FtwChip("From ${clock(context, from)}", selected = true) { pick(from) { from = it } }
            FtwChip("To ${clock(context, to)}", selected = true) { pick(to) { to = it } }
        }
        if (ProfileRules.minutes(to) < ProfileRules.minutes(from)) SettingsNote("Ends the next morning.")
        RuleButtons(
            canSave = days.isNotEmpty(),
            existing = initial != null,
            onRemove = { onSave(null) },
            onSave = { onSave(ProfileRule.Time(days, from, to)) },
        )
    }
}

@Composable
private fun WifiRuleSheet(initial: ProfileRule.Wifi?, onDismiss: () -> Unit, onSave: (ProfileRule.Wifi?) -> Unit) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(ProfileAuto.hasLocation(context)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    var ssid by remember { mutableStateOf(initial?.ssid ?: "") }
    val current = remember(granted) { if (granted) ProfileAuto.currentSsid(context) else null }
    FtwBottomSheet(onDismiss = onDismiss, title = "Wi-Fi") {
        if (!granted) {
            SettingsNote("Android only tells apps the Wi-Fi name when they have location access. FTW uses it to see which network you're on, nothing else.")
            Spacer(Modifier.height(12.dp))
            SolidButton("Allow location") { ask.launch(Manifest.permission.ACCESS_FINE_LOCATION) }
            return@FtwBottomSheet
        }
        if (current != null && current != ssid) {
            FtwChip("Use $current", selected = false) { ssid = current }
            Spacer(Modifier.height(8.dp))
        }
        SheetField(value = ssid, onValueChange = { ssid = it }, hint = "Network name")
        RuleButtons(
            canSave = ssid.isNotBlank(),
            existing = initial != null,
            onRemove = { onSave(null) },
            onSave = { onSave(ProfileRule.Wifi(ssid.trim())) },
        )
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun BluetoothRuleSheet(initial: ProfileRule.Bluetooth?, onDismiss: () -> Unit, onSave: (ProfileRule.Bluetooth?) -> Unit) {
    val context = LocalContext.current
    val needsPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    var granted by remember {
        mutableStateOf(!needsPermission || granted(context, Manifest.permission.BLUETOOTH_CONNECT))
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    FtwBottomSheet(onDismiss = onDismiss, title = "Bluetooth device") {
        if (!granted) {
            SettingsNote("FTW needs to see your paired devices to know when one connects.")
            Spacer(Modifier.height(12.dp))
            SolidButton("Allow nearby devices") { ask.launch(Manifest.permission.BLUETOOTH_CONNECT) }
            return@FtwBottomSheet
        }
        val devices = remember {
            runCatching {
                (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter?.bondedDevices
                    ?.map { (it.name ?: it.address) to it.address }
                    ?.sortedBy { it.first.lowercase() }
            }.getOrNull().orEmpty()
        }
        if (devices.isEmpty()) SettingsNote("No paired devices. Pair one in Android's Bluetooth settings first.")
        devices.forEach { (name, address) ->
            OptionLine(name, selected = initial?.address == address) { onSave(ProfileRule.Bluetooth(address, name)) }
        }
        if (initial != null) {
            Spacer(Modifier.height(12.dp))
            GhostButton("Remove rule") { onSave(null) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@SuppressLint("MissingPermission")
@Composable
private fun PlaceRuleSheet(initial: ProfileRule.Place?, onDismiss: () -> Unit, onSave: (ProfileRule.Place?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var fine by remember { mutableStateOf(ProfileAuto.hasLocation(context)) }
    var background by remember { mutableStateOf(ProfileGeofences.hasBackground(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        fine = ProfileAuto.hasLocation(context)
        background = ProfileGeofences.hasBackground(context)
    }
    val askFine = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { fine = it }
    val askBackground = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { background = it }
    var lat by remember { mutableStateOf(initial?.lat) }
    var lng by remember { mutableStateOf(initial?.lng) }
    var radius by remember { mutableStateOf(initial?.radius ?: ProfileRules.RADII[1]) }
    var label by remember { mutableStateOf(initial?.label ?: "") }
    var locating by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    FtwBottomSheet(onDismiss = onDismiss, title = "Place") {
        when {
            !fine -> {
                SettingsNote("To switch when you arrive somewhere, FTW needs your location. It stays on this phone.")
                Spacer(Modifier.height(12.dp))
                SolidButton("Allow location") { askFine.launch(Manifest.permission.ACCESS_FINE_LOCATION) }
                return@FtwBottomSheet
            }
            !background && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                SettingsNote("FTW also needs location while it's closed, so it can switch when you arrive. Choose \"Allow all the time\".")
                Spacer(Modifier.height(12.dp))
                SolidButton("Allow all the time") {
                    // Android 11+ only grants this from the app's settings page.
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    } else {
                        askBackground.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    }
                }
                return@FtwBottomSheet
            }
        }
        val placeLat = lat
        val placeLng = lng
        if (placeLat == null || placeLng == null) {
            SolidButton(if (locating) "Finding you" else "Use where I am now", enabled = !locating) {
                locating = true
                failed = false
                scope.launch {
                    val location = runCatching {
                        LocationServices.getFusedLocationProviderClient(context)
                            .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null).await()
                    }.getOrNull()
                    locating = false
                    if (location == null) failed = true
                    else {
                        lat = location.latitude
                        lng = location.longitude
                    }
                }
            }
            if (failed) SettingsNote("Couldn't find you. Check that location is on and try again.")
            if (initial != null) {
                Spacer(Modifier.height(8.dp))
                GhostButton("Remove rule") { onSave(null) }
            }
            return@FtwBottomSheet
        }
        SettingsNote("%.5f, %.5f".format(Locale.US, placeLat, placeLng))
        Spacer(Modifier.height(10.dp))
        SheetField(value = label, onValueChange = { label = it.take(24) }, hint = "Name, like Home")
        Spacer(Modifier.height(10.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ProfileRules.RADII.forEach { r -> FtwChip("$r m", r == radius) { radius = r } }
        }
        RuleButtons(
            canSave = true,
            existing = initial != null,
            onRemove = { onSave(null) },
            onSave = {
                val place = ProfileRule.Place(placeLat, placeLng, radius, label.trim())
                // Picked from where the phone is, so it starts inside.
                ProfileAuto.setInside(context, ProfileRules.placeKey(place), true)
                onSave(place)
            },
        )
    }
}

@Composable
private fun HabitsOnHomeSheet(initial: List<String>?, onDismiss: () -> Unit, onSave: (List<String>?) -> Unit) {
    val habits = remember { HabitsRegistry.snapshot() }
    var same by remember { mutableStateOf(initial == null) }
    var chosen by remember { mutableStateOf(initial.orEmpty().toSet()) }
    FtwBottomSheet(onDismiss = onDismiss, title = "Habits on home") {
        OptionLine("Same as Personal", selected = same) { same = true }
        habits.forEach { habit ->
            OptionLine(habit.name, selected = !same && habit.id in chosen) {
                same = false
                chosen = if (habit.id in chosen) chosen - habit.id else chosen + habit.id
            }
        }
        Spacer(Modifier.height(14.dp))
        SolidButton("Save") { onSave(if (same) null else habits.map { it.id }.filter { it in chosen }) }
    }
}

@Composable
private fun PausedAppsSheet(viewModel: MainViewModel, initial: Set<String>, onDismiss: () -> Unit, onSave: (Set<String>) -> Unit) {
    var apps by remember { mutableStateOf(viewModel.appList.value) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(viewModel, owner) {
        val observer = androidx.lifecycle.Observer<List<AppModel>?> { apps = it }
        viewModel.appList.observe(owner, observer)
        onDispose { viewModel.appList.removeObserver(observer) }
    }
    var chosen by remember { mutableStateOf(initial) }
    FtwBottomSheet(onDismiss = onDismiss, title = "Paused apps") {
        SettingsNote("Opening one of these starts the wait set in Paused apps.")
        Spacer(Modifier.height(8.dp))
        apps.orEmpty().distinctBy { it.appPackage }.forEach { app ->
            OptionLine(app.appLabel, selected = app.appPackage in chosen) {
                chosen = if (app.appPackage in chosen) chosen - app.appPackage else chosen + app.appPackage
            }
        }
        Spacer(Modifier.height(14.dp))
        SolidButton("Save") { onSave(chosen) }
    }
}

// ── helpers ──────────────────────────────────────────────────────────────────

private val DAY_LETTERS = listOf("M", "T", "W", "T", "F", "S", "S")
private val DAY_NAMES = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

private fun granted(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun clock(context: Context, time: String): String {
    val (h, m) = time.split(":").map { it.toInt() }
    val at = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, h)
        set(Calendar.MINUTE, m)
    }
    return android.text.format.DateFormat.getTimeFormat(context).format(at.time)
}

private fun ruleTitle(rule: ProfileRule): String = when (rule) {
    is ProfileRule.Time -> days(rule.days)
    is ProfileRule.Wifi -> "Wi-Fi"
    is ProfileRule.Bluetooth -> "Bluetooth"
    ProfileRule.Headphones -> "Wired headphones"
    is ProfileRule.Place -> "Place"
}

private fun ruleValue(context: Context, rule: ProfileRule): String = when (rule) {
    is ProfileRule.Time -> if (rule.from == rule.to) "All day" else "${clock(context, rule.from)} - ${clock(context, rule.to)}"
    is ProfileRule.Wifi -> rule.ssid
    is ProfileRule.Bluetooth -> rule.name
    ProfileRule.Headphones -> "Tap to remove"
    is ProfileRule.Place -> rule.label.ifBlank { "${rule.radius} m" }
}

private fun days(days: Set<Int>): String = when (days) {
    (1..7).toSet() -> "Every day"
    (1..5).toSet() -> "Weekdays"
    setOf(6, 7) -> "Weekends"
    else -> days.sorted().joinToString { DAY_NAMES[it - 1] }
}
