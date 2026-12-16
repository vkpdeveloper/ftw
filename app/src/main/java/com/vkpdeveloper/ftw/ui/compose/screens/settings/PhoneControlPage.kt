package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.AgentActivity
import com.vkpdeveloper.ftw.link.AgentNotices
import com.vkpdeveloper.ftw.link.Link
import com.vkpdeveloper.ftw.link.LinkControl
import com.vkpdeveloper.ftw.link.LinkPeers
import com.vkpdeveloper.ftw.link.LinkPermissions
import com.vkpdeveloper.ftw.link.PhoneControlService
import com.vkpdeveloper.ftw.link.PhoneControlSetup
import com.vkpdeveloper.ftw.link.PhoneControlSetup.State
import com.vkpdeveloper.ftw.link.PhoneControlSetup.Step
import com.vkpdeveloper.ftw.link.ScreenMirror
import com.vkpdeveloper.ftw.onboarding.PermissionFlowGuard
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/** The row on Settings > Computers: Off, On, or what is still missing. */
fun phoneControlValue(context: android.content.Context): String = when {
    !LinkControl.switchedOn(context) -> "Off"
    !PhoneControlService.enabledInSettings(context) -> "Needs access"
    else -> "On"
}

/**
 * Settings > Computers > Control from computers. Until it works, the page is
 * a list of steps that tick as they get done: accept the disclosure Google
 * Play asks for (nothing opens Android's settings before that), turn on
 * CalmOS's one entry in Accessibility, shown in a picture, and
 * for apps installed outside a store, allow restricted settings. Once it
 * works, it is a switch, the computers allowed to control, and the details.
 */
@Composable
fun PhoneControlPage(prefs: Prefs, onBack: () -> Unit) {
    val context = LocalContext.current
    var consent by remember { mutableStateOf(prefs.companionControlConsent) }
    var on by remember { mutableStateOf(prefs.companionControl) }
    var serviceOn by remember { mutableStateOf(PhoneControlService.enabledInSettings(context)) }
    var notifies by remember { mutableStateOf(ScreenMirror.canNotify(context)) }
    val connected by PhoneControlService.connected.collectAsStateWithLifecycle()
    val restricted = remember { PhoneControlSetup.restrictedSettingsApply(context) }
    var restrictedMarked by rememberSaveable { mutableStateOf(false) }
    // Steps stay up for the whole visit that started them, so the last ticks are seen.
    var guided by rememberSaveable { mutableStateOf(!PhoneControlSetup.complete(consent, serviceOn, on)) }
    val name = context.getString(R.string.app_name)
    val controlLabel = context.getString(R.string.accessibility_service_label)

    // Android connects the service a moment after its switch goes on, often after this page is back.
    LaunchedEffect(connected) {
        serviceOn = PhoneControlService.enabledInSettings(context)
        on = prefs.companionControl
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        serviceOn = PhoneControlService.enabledInSettings(context)
        on = prefs.companionControl
        consent = prefs.companionControlConsent
        notifies = ScreenMirror.canNotify(context)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ PermissionFlowGuard.end() }, 3_000)
        Link.featuresChanged()
    }

    fun switchOn() {
        prefs.companionControl = true
        on = true
        Link.featuresChanged()
    }

    fun openAccessibility() {
        if (!prefs.companionControlConsent) return
        switchOn()
        PermissionFlowGuard.begin()
        PhoneControlSetup.openAccessibility(context)
    }

    fun withdraw() {
        LinkControl.turnOff(context)
        prefs.companionControlConsent = false
        on = false
        consent = false
        guided = true
    }

    if (!guided) {
        SettingsPage(title = "Control from computers", onBack = onBack) {
            SettingsCard {
                SwitchRow("Control from computers", on && serviceOn) { value ->
                    if (value) {
                        switchOn()
                        if (!PhoneControlService.enabledInSettings(context)) guided = true
                    } else {
                        LinkControl.turnOff(context)
                        on = false
                    }
                }
            }
            if (on && serviceOn && !notifies) NotificationsOff()
            if (on && serviceOn) ComputersThatControl()
            HowToUse()
            if (BuildConfig.PHONE_SYNC_FULL) {
                AgentsNote()
                AgentActivityCard(prefs)
            }
            DetailsCard(name, controlLabel)
            Spacer(Modifier.height(8.dp))
            GhostButton("Withdraw consent", onClick = ::withdraw)
        }
        return
    }

    val steps = PhoneControlSetup.steps(consent, serviceOn, on, restricted, restrictedMarked)
    val accessibilityStep = steps.indexOfFirst { it.step == Step.ACCESSIBILITY } + 1
    SettingsPage(title = "Control from computers", onBack = onBack) {
        SettingsCard {
            steps.forEachIndexed { index, item ->
                key(item.step) {
                    when (item.step) {
                        Step.ACCEPT -> StepRow(index + 1, if (item.state == State.DONE) "Accepted" else "Read and accept", item.state) {
                            if (item.state == State.ACTIVE) {
                                ShortDisclosure(name, controlLabel)
                                Spacer(Modifier.height(12.dp))
                                SolidButton("Accept") {
                                    prefs.companionControlConsent = true
                                    consent = true
                                }
                                Spacer(Modifier.height(8.dp))
                                GhostButton("Not now", onClick = onBack)
                            }
                        }
                        Step.ACCESSIBILITY -> StepRow(index + 1, "Turn on “$controlLabel”", item.state) {
                            if (item.state == State.ACTIVE) {
                                AccessibilityListPicture(pick = controlLabel)
                                StepNote("It's the same switch as app lock and app limits. If it's already on, you're done here.")
                                StepNote("Android then asks to allow full control. Tap Allow.")
                                Spacer(Modifier.height(4.dp))
                                SolidButton("Open Accessibility", onClick = ::openAccessibility)
                            }
                        }
                        Step.RESTRICTED -> StepRow(index + 1, "Switch greyed out?", item.state, optional = true) {
                            if (item.state == State.ACTIVE) {
                                StepNote("Android blocks it for apps installed outside a store. Tap the grey switch once, then allow it here:")
                                RestrictedSettingsPicture(name)
                                StepNote("Then go back to step $accessibilityStep.")
                                Spacer(Modifier.height(4.dp))
                                SolidButton("Open App info") {
                                    PermissionFlowGuard.begin()
                                    PhoneControlSetup.openAppInfo(context)
                                }
                                Spacer(Modifier.height(8.dp))
                                GhostButton("Done") { restrictedMarked = true }
                            }
                        }
                        Step.READY -> StepRow(index + 1, readyTitle(item.state), item.state) {
                            if (item.state == State.ACTIVE) SolidButton("Turn on", onClick = ::switchOn)
                            if (item.state == State.DONE) StepNote("Share the phone's screen from your computer. You can tap and type on it from there.")
                        }
                    }
                }
            }
        }
        if (PhoneControlSetup.complete(consent, serviceOn, on)) {
            ComputersThatControl()
            Spacer(Modifier.height(16.dp))
            SolidButton("Done", onClick = onBack)
        } else if (consent) {
            Spacer(Modifier.height(16.dp))
            GhostButton("Withdraw consent", onClick = ::withdraw)
        }
    }
}

private fun readyTitle(state: State): String = when (state) {
    State.DONE -> "Control is on"
    State.ACTIVE -> "Turn control on"
    State.WAITING -> "Use it from your computer"
}

/** One step: its number or a tick, its title, and while it is the one to do, what to do. */
@Composable
private fun StepRow(
    number: Int,
    title: String,
    state: State,
    optional: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val ink = FtwTheme.colors.primary
    val said = when (state) {
        State.DONE -> "done"
        State.ACTIVE -> if (optional) "only if needed" else "to do"
        State.WAITING -> "later"
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .semantics { contentDescription = "Step $number, $said" }
                    .then(
                        when (state) {
                            State.DONE -> Modifier.background(ink, CircleShape)
                            State.ACTIVE -> Modifier.border(1.5.dp, ink, CircleShape)
                            State.WAITING -> Modifier.border(1.dp, ink.copy(alpha = 0.25f), CircleShape)
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                FtwText(
                    text = if (state == State.DONE) "✓" else number.toString(),
                    style = subStyle(),
                    color = when (state) {
                        State.DONE -> FtwTheme.colors.primaryInverse
                        State.ACTIVE -> ink
                        State.WAITING -> ink.copy(alpha = 0.35f)
                    },
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                FtwText(
                    text = title,
                    style = rowStyle(),
                    color = if (state == State.WAITING) dimColor() else ink,
                )
                if (optional && state != State.DONE) {
                    FtwText(text = "Only if needed", style = subStyle(), color = dimInk(0.45f, 0.7f))
                }
            }
        }
        Column(Modifier.padding(start = 36.dp)) {
            content()
        }
    }
}

@Composable
private fun StepNote(text: String) {
    FtwText(
        text = text,
        style = subStyle(),
        color = dimInk(0.6f, 0.8f),
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
    )
}

/** The disclosure in two lines, the rest a tap away. Accept stays below it either way. */
@Composable
private fun ShortDisclosure(name: String, controlLabel: String) {
    var more by rememberSaveable { mutableStateOf(false) }
    StepNote("Lets a computer you paired tap, swipe and type on this phone, only during a screen share where you allow it.")
    if (BuildConfig.PHONE_SYNC_FULL) {
        StepNote("Uses Android's Accessibility API. It reads the screen only for AI agents you turn on for a computer and to press Share screen on CalmOS's own share dialog, never acts on its own, and nothing goes anywhere but your own computer.")
    } else {
        StepNote("Uses Android's Accessibility API. It never reads your screen or acts on its own, and nothing goes anywhere but your own computer.")
    }
    if (more) {
        DisclosureLines(name, controlLabel)
    }
    FtwText(
        text = if (more) "Less" else "More",
        style = subStyle(),
        color = FtwTheme.colors.primary,
        modifier = Modifier
            .padding(top = 4.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = if (more) "Show less" else "Show the full details") { more = !more }
            .padding(vertical = 6.dp, horizontal = 2.dp),
    )
}

/** Settings > Computers > (a computer) > Control the phone, for each paired computer, right here. */
@Composable
private fun ComputersThatControl() {
    val context = LocalContext.current
    LinkPeers.ensureLoaded(context)
    LinkPermissions.ensureLoaded(context)
    val peers by LinkPeers.peers.collectAsStateWithLifecycle()
    val choices by LinkPermissions.choices.collectAsStateWithLifecycle()
    val access = LinkPermissions.all.firstOrNull { it.key == LinkControl.ACCESS } ?: return
    if (peers.isEmpty()) {
        SettingsNote("Pair a computer in Settings > Computers, then share this phone's screen from it.")
        return
    }
    SettingsCard(label = "Computers that can control") {
        peers.forEach { peer ->
            key(peer.fingerprint) {
                SwitchRow(peer.name, choices[peer.fingerprint]?.get(access.key) ?: access.defaultOn) { allowed ->
                    LinkPermissions.set(context, peer.fingerprint, access, allowed)
                }
            }
        }
    }
}

/** Control shows only in the share's notification, so with notifications off a share stays view only. */
@Composable
private fun NotificationsOff() {
    val context = LocalContext.current
    SettingsCard {
        ActionRow(
            "Notifications are off",
            "Turn on",
            subtitle = "Shares stay view only until the notification that says a computer is controlling this phone can show.",
        ) {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
            } else {
                android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(android.net.Uri.fromParts("package", context.packageName, null))
            }
            runCatching { context.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
}

@Composable
private fun HowToUse() {
    SettingsNote(
        "Share the phone's screen from your computer and you can control it from there. Turn a computer's " +
            "switch off to only show it the screen. While a computer controls the phone, a notification says which " +
            "one; tap Stop control or Stop sharing there to end it.",
    )
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        SettingsNote("Typing from the computer's keyboard needs Android 13 or newer. Taps and swipes work here.")
    }
}

/**
 * Show agent activity: on (the default), the agents' notification says what
 * they do, and on Android 16 a status bar chip shows the agent's mark and one
 * word. Off, the quiet notification with Stop stays. Full build only.
 */
@Composable
private fun AgentActivityCard(prefs: Prefs) {
    val context = LocalContext.current
    var shown by remember { mutableStateOf(prefs.agentActivity) }
    var liveOff by remember { mutableStateOf(AgentActivity.liveUpdatesOff(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        shown = prefs.agentActivity
        liveOff = AgentActivity.liveUpdatesOff(context)
        if (!liveOff) AgentNotices.cancelLivePrompt(context)
    }
    SettingsCard {
        SwitchRow(
            "Show agent activity",
            shown,
            subtitle = if (shown && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.BAKLAVA) {
                "While an agent uses the phone, the status bar shows its mark and what it's doing: Tapping, Typing, Needs you."
            } else if (shown) {
                "While an agent uses the phone, its notification shows its mark and what it's doing. The status bar chip needs Android 16."
            } else {
                "The notification with Stop still shows while an agent uses the phone."
            },
        ) { value ->
            prefs.agentActivity = value
            shown = value
            AgentActivity.settingChanged(context)
        }
        if (shown && liveOff) LiveUpdatesOffRow { liveOff = false }
    }
}

/**
 * "Live updates are off", with Turn on: Android, or the phone's own switch,
 * keeps the agent's status bar chip hidden. Turn on opens the page with the
 * switch (Android 16's Live updates page, or CalmOS's notification settings,
 * where OxygenOS puts "Show Live Updates on Live Alerts").
 */
@Composable
internal fun LiveUpdatesOffRow(onOpened: () -> Unit) {
    val context = LocalContext.current
    ActionRow(
        "Live updates are off",
        "Turn on",
        subtitle = "The status bar chip that shows what an agent is doing stays hidden until Live updates are on for " +
            "CalmOS. On OnePlus phones the switch is called Show Live Updates on Live Alerts.",
    ) {
        AgentActivity.openLiveUpdatesSettings(context)
        onOpened()
    }
}

/**
 * The Live updates step where AI agents are set up for a computer: a card
 * with [LiveUpdatesOffRow] while Show agent activity is on and the chip is
 * kept off, and nothing otherwise.
 */
@Composable
internal fun LiveUpdatesStep() {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    var needed by remember { mutableStateOf(prefs.agentActivity && AgentActivity.liveUpdatesOff(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val off = AgentActivity.liveUpdatesOff(context)
        needed = prefs.agentActivity && off
        if (!off) AgentNotices.cancelLivePrompt(context)
    }
    if (needed) SettingsCard { LiveUpdatesOffRow { needed = false } }
}

/** What AI agents can do here, and what still waits for the person. Full build only. */
@Composable
private fun AgentsNote() {
    SettingsNote(
        "AI agents: turn them on for a computer in Settings > Computers > (that computer) > AI agents. Agents set up " +
            "in CalmOS on it can then read the screen, tap, type and open apps, and a notification names them, with Stop. " +
            "What you ask them for just happens. Installs, payments, card numbers and security settings stay with you, " +
            "and payment and banking apps stay off-limits.",
    )
}

@Composable
private fun DetailsCard(name: String, controlLabel: String) {
    var open by rememberSaveable { mutableStateOf(false) }
    SettingsCard {
        ValueRow("What it does", if (open) "Less" else "More") { open = !open }
    }
    if (open) DisclosureLines(name, controlLabel)
}

@Composable
private fun DisclosureLines(name: String, controlLabel: String) {
    SettingsNote(
        "$name uses Android's Accessibility API (its accessibility service, “$controlLabel”, also used for app lock and app limits) to let a " +
            "computer you paired tap, swipe, scroll, type, press back, home and recents, open notifications and quick " +
            "settings, change the volume and lock this phone. It never works while the phone is locked.",
    )
    SettingsNote(
        "It only replays what you do with the mouse and keyboard on that computer, and only during a screen share " +
            "you allowed on this phone. Android asks every time. Each computer has its own switch to turn control off. " +
            if (BuildConfig.PHONE_SYNC_FULL) {
                "It never acts on its own. It reads what is on your screen only for AI agents you turn on for a computer, " +
                    "and to press Share screen on CalmOS's own share dialog when a computer you paired asks to see this screen."
            } else {
                "It never acts on its own and never reads what is on your screen."
            },
    )
    if (BuildConfig.PHONE_SYNC_FULL) {
        SettingsNote(
            "With AI agents turned on for a computer in Settings > Computers, agents set up in CalmOS on that computer " +
                "can read what is on the screen, take screenshots, and tap, type and open apps. A notification names them " +
                "while they do, with Stop. What you ask them for just happens. Installing apps, paying, card numbers, PINs " +
                "and passwords, and security settings stay with you, and payment and banking apps and apps behind App lock " +
                "stay out of their reach.",
        )
    }
    SettingsNote(
        "The picture of your screen goes straight to your own computer over your Wi-Fi or Tailscale, encrypted. " +
            "Nothing is collected, stored or sent to us or anyone else.",
    )
    SettingsNote(
        "While a computer controls this phone, a notification names that computer and stays until control ends, and " +
            "Android shows that the screen is being shared. Nothing is drawn over your apps.",
    )
    SettingsNote("Stop any time: tap Stop control or Stop sharing in that notification, or turn this off here.")
}
