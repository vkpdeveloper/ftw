package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Intent
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.BuildConfig
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.analytics.Analytics
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.Link
import com.vkpdeveloper.ftw.link.LinkPeer
import com.vkpdeveloper.ftw.link.LinkPeers
import com.vkpdeveloper.ftw.link.LinkQrPairing
import com.vkpdeveloper.ftw.link.LinkQrState
import com.vkpdeveloper.ftw.link.LinkRelay
import com.vkpdeveloper.ftw.link.LinkRelayAuth
import com.vkpdeveloper.ftw.link.LinkWire
import com.vkpdeveloper.ftw.link.RelayDevice
import com.vkpdeveloper.ftw.onboarding.EnableCapability
import com.vkpdeveloper.ftw.onboarding.PermissionFlowGuard
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import com.vkpdeveloper.ftw.ui.compose.screens.home.DockSearch
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSwitch
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.delay

/** The value on the Settings row: Off, On, or who is connected. */
fun computersValue(prefs: Prefs): String = when {
    !prefs.companionEnabled -> "Off"
    Link.hasReady -> "Connected"
    else -> "On"
}

/** Settings > Computers: the switch, paired computers, and what they may use. */
@Composable
fun ComputersPage(
    prefs: Prefs,
    onEnable: EnableCapability,
    onBack: () -> Unit,
    onPair: () -> Unit,
    onOpenNotificationApps: () -> Unit,
    onOpenControl: () -> Unit,
    onOpenComputer: (fingerprint: String) -> Unit,
) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(prefs.companionEnabled) }
    LinkPeers.ensureLoaded(context)
    val peers by LinkPeers.peers.collectAsStateWithLifecycle()
    val state by Link.state.collectAsStateWithLifecycle()
    val devices by LinkRelay.devices.collectAsStateWithLifecycle()
    val onAccount = remember(devices, peers) { unpairedComputers(devices, peers) }
    // Kept when the activity is recreated, such as on a rotation: Link still holds the window it opened.
    var asking by rememberSaveable(stateSaver = askingSaver) { mutableStateOf<RelayDevice?>(null) }
    val askToPair = { computer: RelayDevice ->
        if (LinkRelay.askToPair(computer)) asking = computer
        else Toast.makeText(context, "Can't reach the relay right now", Toast.LENGTH_SHORT).show()
    }
    asking?.let { computer -> RelayPairSheet(computer, paired = peers.any { it.publicKey == computer.key }, onClose = { asking = null }) }

    SettingsPage(title = "Computers", onBack = onBack) {
        SettingsCard {
            SwitchRow("Connect to computers", enabled) { on ->
                prefs.companionEnabled = on
                enabled = on
                Link.sync(context)
                Analytics.companionSetting(Analytics.CompanionSetting.ENABLED, on)
            }
        }
        // Before the first pairing: what it is for and how to start, nothing to set yet.
        if (peers.isEmpty()) {
            SettingsNote(
                if (BuildConfig.PHONE_SYNC_FULL) "Use your phone's texts, calls, photos and screen from your computer."
                else "Use your phone's calls, photos and screen from your computer.",
            )
            if (!enabled) return@SettingsPage
            AccountComputersCard(onAccount, onPair = askToPair)
            Spacer(Modifier.height(8.dp))
            SolidButton("Pair a computer", onClick = onPair)
            RelayCard()
            GetComputerAppCard()
            OldLinkNote()
            return@SettingsPage
        }
        if (!enabled) return@SettingsPage
        SettingsCard(label = "Paired") {
            peers.forEach { peer ->
                key(peer.fingerprint) {
                    PeerRow(peer, state.connected[peer.fingerprint], onOpen = { onOpenComputer(peer.fingerprint) })
                }
            }
            AddRow("Pair a computer", onPair)
        }
        AccountComputersCard(onAccount, onPair = askToPair)
        RelayCard()
        ThisPhoneCard(prefs)
        var canUseOpen by remember { mutableStateOf(canUseShown) }
        var onCount by remember { mutableIntStateOf(computersCanUseOn(context, prefs)) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { onCount = computersCanUseOn(context, prefs) }
        SettingsCard {
            ValueRow("What computers can use", if (canUseOpen) "Less" else "$onCount on") {
                canUseOpen = !canUseOpen
                canUseShown = canUseOpen
                onCount = computersCanUseOn(context, prefs)
            }
        }
        if (canUseOpen) SettingsCard {
            var clipboard by remember { mutableStateOf(prefs.companionClipboard) }
            SwitchRow("Clipboard", clipboard) { on ->
                prefs.companionClipboard = on
                clipboard = on
                Link.sync(context)
                Analytics.companionSetting(Analytics.CompanionSetting.CLIPBOARD, on)
            }
            FeatureSwitch(
                title = "Notifications",
                setting = Analytics.CompanionSetting.NOTIFICATIONS,
                capability = Capability.NOTIFICATION_LISTENER,
                why = "To show your phone's notifications on your computer, CalmOS needs to see them as they arrive.",
                onEnable = onEnable,
                read = { prefs.companionNotifications },
                write = { prefs.companionNotifications = it },
                onOpen = onOpenNotificationApps,
            )
            FeatureSwitch(
                title = "Calls",
                setting = Analytics.CompanionSetting.CALLS,
                capability = Capability.PHONE_CALLS,
                why = "To show who is calling and answer from your computer.",
                onEnable = onEnable,
                read = { prefs.companionCalls },
                write = { prefs.companionCalls = it },
            )
            TextsAndCallHistoryRows(prefs, onEnable)
            PhotosRow(prefs, onEnable)
            PhoneFilesRow(prefs, onEnable)
            FeatureSwitch(
                title = "Screen time",
                setting = Analytics.CompanionSetting.SCREEN_TIME,
                capability = Capability.USAGE_STATS,
                why = "To show your screen time on your computer.",
                onEnable = onEnable,
                read = { prefs.companionScreenTime },
                write = { prefs.companionScreenTime = it },
            )
            var camera by remember { mutableStateOf(prefs.companionCamera) }
            SwitchRow(
                "Camera",
                camera,
                subtitle = "Let computers ask to use this phone's camera for photos, scans and as a webcam. You still tap on the phone each time.",
            ) { on ->
                prefs.companionCamera = on
                camera = on
                Link.sync(context)
                Analytics.companionSetting(Analytics.CompanionSetting.CAMERA, on)
            }
            NavRow("Control from computers", value = phoneControlValue(context), onClick = onOpenControl)
            if (BuildConfig.PHONE_SYNC_FULL) ShareWithoutTapRow()
        }
        SettingsNote("Paired computers can always see deep mode, what's playing, your apps, tasks and Ponshi chats. Tap a computer to limit it.")
        OldLinkNote()
    }
}

/**
 * Settings > Computers > (a computer), by its [fingerprint]. Once the
 * computer is gone (unpaired here or from the computer), back to Computers.
 */
@Composable
fun ComputerPage(fingerprint: String, onBack: () -> Unit) {
    val context = LocalContext.current
    LinkPeers.ensureLoaded(context)
    val peers by LinkPeers.peers.collectAsStateWithLifecycle()
    val peer = peers.firstOrNull { it.fingerprint == fingerprint }
    if (peer == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    ComputerAccessPage(peer, onBack = onBack)
}

/** Whether "What computers can use" was last left open, so a visit to Notifications and back keeps it. */
private var canUseShown = false

/**
 * How many of the switches under "What computers can use" are on, each
 * counted the way its row shows it: on, and with the Android access it needs.
 */
internal fun computersCanUseOn(context: android.content.Context, prefs: Prefs): Int = computersCanUseOn(
    prefs = prefs,
    granted = { PermissionStatus.isGranted(context, prefs, it) },
    controlOn = phoneControlValue(context) == "On",
)

internal fun computersCanUseOn(
    prefs: Prefs,
    granted: (Capability) -> Boolean,
    controlOn: Boolean,
    fullBuild: Boolean = BuildConfig.PHONE_SYNC_FULL,
): Int = listOf(
    prefs.companionClipboard,
    prefs.companionNotifications && granted(Capability.NOTIFICATION_LISTENER),
    prefs.companionCalls && granted(Capability.PHONE_CALLS),
    fullBuild && prefs.companionCallLog && granted(Capability.CALL_LOG),
    fullBuild && prefs.companionTexts && granted(Capability.TEXTS),
    prefs.companionPhotos && granted(Capability.PHOTOS),
    fullBuild && prefs.companionFiles && granted(Capability.PHONE_FILES),
    prefs.companionScreenTime && granted(Capability.USAGE_STATS),
    prefs.companionCamera,
    controlOn,
).count { it }

/** Computers signed in to the relay with the same Google account that this phone is not paired with. */
internal fun unpairedComputers(devices: List<RelayDevice>, peers: List<LinkPeer>): List<RelayDevice> =
    devices.filter { device -> device.isComputer && peers.none { it.publicKey == device.key } }.distinctBy { it.key }

/** Computers on the relay account, each with Pair; the computer then asks the person ([RelayPairSheet]). */
@Composable
private fun AccountComputersCard(computers: List<RelayDevice>, onPair: (RelayDevice) -> Unit) {
    if (computers.isEmpty()) return
    SettingsCard(label = "On your account") {
        computers.forEach { computer ->
            key(computer.key) {
                SettingsItem(title = computer.name, subtitle = computer.platformLabel.ifBlank { null }) {
                    Spacer(Modifier.width(12.dp))
                    PillButton("Pair") { onPair(computer) }
                }
            }
        }
    }
}

/**
 * After Pair on a computer on the account: waiting for it, then the code
 * to confirm there. Closes itself once [paired]; says so when the computer
 * turned it down or did not answer in the two minutes.
 */
private val askingSaver = listSaver<RelayDevice?, Any>(
    save = { d -> if (d == null) emptyList() else listOf(d.key, d.name, d.platform, d.role, d.since) },
    restore = { l -> if (l.isEmpty()) null else RelayDevice(l[0] as String, l[1] as String, l[2] as String, l[3] as String, l[4] as Long) },
)

@Composable
private fun RelayPairSheet(computer: RelayDevice, paired: Boolean, onClose: () -> Unit) {
    val state by Link.state.collectAsStateWithLifecycle()
    LaunchedEffect(paired) { if (paired) onClose() }
    if (paired) return
    val window = state.relayPairing?.takeIf { it.computerKey == computer.key }
    val offer = state.offer?.takeIf { it.relay && window != null }
    // When this window would run out, to tell no answer from a no.
    val until = remember { window?.until ?: 0L }
    val cancel = {
        if (window != null) Link.endRelayPairing()
        onClose()
    }
    val title = when {
        offer != null -> "Confirm on ${computer.name}"
        window != null -> "Waiting for ${computer.name}"
        System.currentTimeMillis() >= until -> "${computer.name} did not answer"
        else -> "Not paired with ${computer.name}"
    }
    FtwSheet(onDismiss = cancel, title = title) {
        if (offer != null) {
            FtwText(
                text = offer.code.chunked(3).joinToString(" "),
                style = bigNumberStyle().copy(fontSize = 40.sp, letterSpacing = 2.sp),
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        if (window != null) GhostButton("Cancel", modifier = Modifier.fillMaxWidth(), onClick = cancel)
        else SolidButton("OK", modifier = Modifier.fillMaxWidth(), onClick = onClose)
    }
}

/** The relay: signed in with Google, a paired computer reaches this phone from anywhere, and computers on the account show here. */
@Composable
private fun RelayCard() {
    val context = LocalContext.current
    val account by LinkRelayAuth.account(context).collectAsStateWithLifecycle()
    SettingsCard {
        val signedIn = account
        if (signedIn == null) {
            ActionRow(title = "Relay", action = "Sign in with Google") {
                val page = Intent(Intent.ACTION_VIEW, LinkRelayAuth.start(context)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(page) }
            }
        } else {
            ActionRow(title = "Relay", action = "Sign out", subtitle = signedIn.email.ifBlank { null }) {
                LinkRelayAuth.signOut(context)
            }
        }
    }
}

/** A paired computer; tapping it opens what it can use, and Unpair at the bottom. */
@Composable
private fun PeerRow(peer: LinkPeer, path: LinkWire.Path?, onOpen: () -> Unit) {
    val where = when {
        path != null -> "Connected now via ${path.label}"
        else -> "Last seen " + DateUtils.getRelativeTimeSpanString(
            peer.lastSeen.takeIf { it > 0 } ?: peer.pairedAt,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS,
        )
    }
    NavRow(peer.name, subtitle = "${peer.platformLabel} · $where", onClick = onOpen)
}

/** The site to get CalmOS for a computer, sent from the share sheet so people can open it there. */
internal const val COMPUTER_APP_URL = "https://calmos.app"

internal fun computerAppShareIntent(): Intent {
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, "CalmOS for your computer")
        .putExtra(Intent.EXTRA_TEXT, "CalmOS for your computer: $COMPUTER_APP_URL")
    return Intent.createChooser(send, "Share download link").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/** "Don't have CalmOS on your computer?": shares the download link, so people can send it to themselves. */
@Composable
private fun GetComputerAppCard() {
    val context = LocalContext.current
    SettingsCard {
        ActionRow(
            title = "Don't have CalmOS on your computer?",
            action = "Share link",
            subtitle = "Send yourself the download link",
        ) {
            runCatching { context.startActivity(computerAppShareIntent()) }
        }
    }
}

/**
 * A switch that also needs an Android grant: on only while both hold. Turning
 * it on without the grant asks first, and flips on when the person returns
 * with it. With [onOpen], tapping the row outside the switch opens a page
 * for the feature's details instead of toggling.
 */
@Composable
private fun FeatureSwitch(
    title: String,
    setting: Analytics.CompanionSetting,
    capability: Capability,
    why: String,
    onEnable: EnableCapability,
    read: () -> Boolean,
    write: (Boolean) -> Unit,
    onOpen: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    var granted by remember { mutableStateOf(PermissionStatus.isGranted(context, prefs, capability)) }
    var on by remember { mutableStateOf(read()) }
    var waiting by remember { mutableStateOf(false) }
    fun set(value: Boolean) {
        write(value)
        on = value
        Link.sync(context)
        Analytics.companionSetting(setting, value)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val now = PermissionStatus.isGranted(context, prefs, capability)
        val changed = now != granted
        granted = now
        if (waiting && now) set(true) else if (changed) Link.sync(context)
        waiting = false
    }
    val toggle = { value: Boolean ->
        when {
            !value -> set(false)
            granted -> set(true)
            else -> {
                waiting = true
                onEnable(capability, why)
            }
        }
    }
    if (onOpen == null) {
        SwitchRow(title, on && granted, onCheckedChange = toggle)
        return
    }
    SettingsItem(title = title, onClick = onOpen) {
        Spacer(Modifier.width(12.dp))
        // Keeps the row as tall as a plain switch row; touches near the switch still reach it.
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
            FtwSwitch(checked = on && granted, onCheckedChange = toggle)
        }
        Chevron()
    }
}

/**
 * Settings > Computers > Notifications: what computers do while the phone is
 * on Do Not Disturb, then which apps' notifications reach computers, all of
 * them until turned off. The dock's pill searches the apps, and Select all and
 * Deselect all act on the apps it shows.
 */
@Composable
fun NotificationAppsPage(viewModel: MainViewModel, prefs: Prefs, onBack: () -> Unit) {
    val context = LocalContext.current
    var off by remember { mutableStateOf(prefs.companionNotificationsOff) }
    val query by DockSearch.remember("Search apps")
    // CalmOS's own notifications never go to computers, so it is not listed.
    val apps = rememberSwitchApps(rememberAppList(viewModel), selected = off, exclude = setOf(context.packageName))
    val shown = remember(apps, query) {
        val text = query.trim()
        apps?.filter { text.isEmpty() || it.appLabel.contains(text, ignoreCase = true) }
    }
    val on = remember(apps, off) { apps.orEmpty().map { it.appPackage }.filterNot { it in off }.toSet() }
    fun save(next: Set<String>) {
        off = next
        prefs.companionNotificationsOff = next
        Link.sync(context)
    }

    LazySettingsPage(title = "Notifications", onBack = onBack) {
        if (query.isBlank()) {
            item(key = "dnd") {
                Column {
                    DndCard(prefs)
                    Spacer(Modifier.height(14.dp))
                }
            }
        }
        if (!shown.isNullOrEmpty()) {
            item(key = "all") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val packages = shown.map { it.appPackage }
                    PillButton("Select all") { save(off - packages.toSet()) }
                    PillButton("Deselect all") { save(off + packages) }
                }
            }
        }
        if (shown != null && shown.isEmpty()) {
            item(key = "none") { SettingsNote("No apps match") }
        }
        appSwitchItems(
            apps = shown,
            selected = on,
            onToggle = { app ->
                val pkg = app.appPackage
                save(if (pkg in off) off - pkg else off + pkg)
            },
        )
    }
}

/**
 * Sync Do Not Disturb, and with it off, Show during Do Not Disturb. The
 * second only means something while the first is off, so it shows only then.
 */
@Composable
private fun DndCard(prefs: Prefs) {
    val context = LocalContext.current
    var sync by remember { mutableStateOf(prefs.companionDndSync) }
    var show by remember { mutableStateOf(prefs.companionNotifyDuringDnd) }
    SettingsCard(label = "Do Not Disturb") {
        SwitchRow("Sync Do Not Disturb", sync, subtitle = "Your computer goes quiet when your phone does") { on ->
            prefs.companionDndSync = on
            sync = on
            Link.sync(context)
            Analytics.companionSetting(Analytics.CompanionSetting.DND_SYNC, on)
        }
        if (!sync) {
            SwitchRow("Show during Do Not Disturb", show, subtitle = "Notifications still pop up on your computer") { on ->
                prefs.companionNotifyDuringDnd = on
                show = on
                Link.sync(context)
                Analytics.companionSetting(Analytics.CompanionSetting.NOTIFY_DURING_DND, on)
            }
        }
    }
}

/**
 * Photos, which also lists videos. Turning it on asks for both; someone who
 * allowed photos before videos came gets one more row to allow videos too.
 */
@Composable
private fun PhotosRow(prefs: Prefs, onEnable: EnableCapability) {
    val context = LocalContext.current
    var on by remember { mutableStateOf(prefs.companionPhotos) }
    var videos by remember { mutableStateOf(PermissionStatus.isVideosGranted(context)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val now = PermissionStatus.isVideosGranted(context)
        if (now != videos) Link.sync(context)
        videos = now
    }
    FeatureSwitch(
        title = "Photos",
        setting = Analytics.CompanionSetting.PHOTOS,
        capability = Capability.PHOTOS,
        why = "To browse your recent photos and videos from your computer.",
        onEnable = onEnable,
        read = { prefs.companionPhotos },
        write = {
            prefs.companionPhotos = it
            on = it
        },
    )
    if (on && !videos && PermissionStatus.isPhotosGranted(context)) {
        SettingsItem(title = "Videos") {
            Spacer(Modifier.width(12.dp))
            PillButton("Allow") {
                PermissionFlowGuard.begin()
                ask.launch(PermissionStatus.runtimePermissions(Capability.PHOTOS))
            }
        }
    }
}

/** Phone files: ftw's own All files access. The Play build leaves it out. */
@Composable
private fun PhoneFilesRow(prefs: Prefs, onEnable: EnableCapability) {
    if (!BuildConfig.PHONE_SYNC_FULL) return
    FeatureSwitch(
        title = "Phone files",
        setting = Analytics.CompanionSetting.PHONE_FILES,
        capability = Capability.PHONE_FILES,
        why = "To browse, download and add files on your phone from your computer.",
        onEnable = onEnable,
        read = { prefs.companionFiles },
        write = { prefs.companionFiles = it },
    )
}

/**
 * Text messages (picture texts too) and call history, each with its own
 * switch and Android permissions. Call history stays off until turned on.
 * The Play build leaves both out.
 */
@Composable
private fun TextsAndCallHistoryRows(prefs: Prefs, onEnable: EnableCapability) {
    if (!BuildConfig.PHONE_SYNC_FULL) return
    FeatureSwitch(
        title = "Call history",
        setting = Analytics.CompanionSetting.CALL_LOG,
        capability = Capability.CALL_LOG,
        why = "To see your recent calls on your computer and call back from there.",
        onEnable = onEnable,
        read = { prefs.companionCallLog },
        write = { prefs.companionCallLog = it },
    )
    FeatureSwitch(
        title = "Text messages",
        setting = Analytics.CompanionSetting.TEXTS,
        capability = Capability.TEXTS,
        why = "To read and send your texts, picture and group texts included, from your computer.",
        onEnable = onEnable,
        read = { prefs.companionTexts },
        write = { prefs.companionTexts = it },
    )
}

/** Texts, call history and phone files used to need the separate CalmOS Link app; ftw does them itself now. */
@Composable
private fun OldLinkNote() {
    if (!BuildConfig.PHONE_SYNC_FULL) return
    val context = LocalContext.current
    var installed by remember { mutableStateOf(oldLinkInstalled(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { installed = oldLinkInstalled(context) }
    if (installed) SettingsNote("CalmOS shares texts, call history and phone files itself now, so you can uninstall the CalmOS Link app.")
}

private val OLD_LINK_PACKAGES = listOf("com.vkpdeveloper.ftw.link", "com.vkpdeveloper.ftw.link.debug")

private fun oldLinkInstalled(context: android.content.Context): Boolean =
    OLD_LINK_PACKAGES.any { runCatching { context.packageManager.getPackageInfo(it, 0) }.isSuccess }

/**
 * Pair a computer: open for two minutes while this page shows. A computer
 * that dials in shows its name and a code; Pair only if both screens match.
 * Once paired, the page says so and offers the three switches most people
 * want first.
 */
@Composable
fun PairComputerPage(onEnable: EnableCapability, onBack: () -> Unit) {
    val context = LocalContext.current
    val state by Link.state.collectAsStateWithLifecycle()
    var pairedWith by remember { mutableStateOf<String?>(null) }
    pairedWith?.let { name ->
        PairedPage(name, onEnable, onDone = onBack)
        return
    }
    DisposableEffect(Unit) {
        Link.openPairing()
        onDispose { Link.closePairing() }
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.pairingUntil) {
        while (state.pairingUntil != null) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }
    // An offer over the relay has its own prompt.
    val offer = state.offer?.takeUnless { it.relay }
    val until = state.pairingUntil
    val qr by LinkQrPairing.state.collectAsStateWithLifecycle()
    LaunchedEffect(qr) {
        val paired = qr
        if (paired is LinkQrState.Paired) {
            LinkQrPairing.reset()
            pairedWith = paired.name
        }
    }

    SettingsPage(title = "Pair a computer", onBack = onBack) {
        when {
            offer != null -> {
                SettingsCard {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 26.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        FtwText(text = offer.name, style = rowStyle(), textAlign = TextAlign.Center, maxLines = 2)
                        FtwText(
                            text = offer.code.chunked(3).joinToString(" "),
                            style = bigNumberStyle().copy(fontSize = 40.sp, letterSpacing = 2.sp),
                            maxLines = 1,
                        )
                    }
                }
                if (offer.confirmOnComputer) {
                    // The person confirms on the computer; this page moves on once it does.
                    SettingsNote("Check that your computer shows the same code, then click Pair there.")
                    Spacer(Modifier.height(8.dp))
                } else {
                    SettingsNote("Pair only if your computer shows the same code.")
                    Spacer(Modifier.height(8.dp))
                    SolidButton("Pair") {
                        Link.acceptPairing()
                        pairedWith = offer.name
                    }
                    Spacer(Modifier.height(10.dp))
                }
                GhostButton("Cancel", onClick = onBack)
            }
            until != null -> {
                val left = ((until - now).coerceAtLeast(0) / 1000).toInt()
                GetComputerAppCard()
                SettingsCard {
                    ValueRow("This phone", Link.phoneName(context))
                    ValueRow("Open for", "%d:%02d".format(left / 60, left % 60))
                }
                SettingsNote("In CalmOS on your computer, pick this phone. It has to be on the same Wi-Fi or Tailscale.")
                QrPairSection()
            }
            else -> {
                SettingsNote("Pairing closed.")
                Spacer(Modifier.height(8.dp))
                SolidButton("Open again") { Link.openPairing() }
            }
        }
    }
}

/** After pairing: who this phone paired with, then Notifications, Text messages and Clipboard, then Done. */
@Composable
private fun PairedPage(name: String, onEnable: EnableCapability, onDone: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    SettingsPage(title = "Paired", onBack = onDone) {
        SettingsCard {
            FtwText(
                text = "Paired with $name",
                style = rowStyle(),
                textAlign = TextAlign.Center,
                maxLines = 2,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 26.dp),
            )
        }
        SettingsCard(label = "Your computer can use") {
            FeatureSwitch(
                title = "Notifications",
                setting = Analytics.CompanionSetting.NOTIFICATIONS,
                capability = Capability.NOTIFICATION_LISTENER,
                why = "To show your phone's notifications on your computer, CalmOS needs to see them as they arrive.",
                onEnable = onEnable,
                read = { prefs.companionNotifications },
                write = { prefs.companionNotifications = it },
            )
            if (BuildConfig.PHONE_SYNC_FULL) {
                FeatureSwitch(
                    title = "Text messages",
                    setting = Analytics.CompanionSetting.TEXTS,
                    capability = Capability.TEXTS,
                    why = "To read and send your texts, picture and group texts included, from your computer.",
                    onEnable = onEnable,
                    read = { prefs.companionTexts },
                    write = { prefs.companionTexts = it },
                )
            }
            var clipboard by remember { mutableStateOf(prefs.companionClipboard) }
            SwitchRow("Clipboard", clipboard) { on ->
                prefs.companionClipboard = on
                clipboard = on
                Link.sync(context)
                Analytics.companionSetting(Analytics.CompanionSetting.CLIPBOARD, on)
            }
        }
        SettingsNote("You can change these and more in Settings > Computers.")
        Spacer(Modifier.height(8.dp))
        SolidButton("Done", onClick = onDone)
    }
}

/**
 * Full build: CalmOS's accessibility service presses "Share screen" on CalmOS's own share
 * dialog, so a computer's share starts without a tap. While the service is off, this row says so
 * and opens its switch in Android's Accessibility settings.
 */
@Composable
private fun ShareWithoutTapRow() {
    val context = LocalContext.current
    val connected by com.vkpdeveloper.ftw.link.PhoneControlService.connected.collectAsStateWithLifecycle()
    var on by remember { mutableStateOf(com.vkpdeveloper.ftw.link.PhoneControlService.enabledInSettings(context)) }
    LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        on = com.vkpdeveloper.ftw.link.PhoneControlService.enabledInSettings(context)
    }
    if (on || connected) return
    NavRow(
        "Start shares without a tap",
        value = "Off",
        subtitle = "Turn on CalmOS in Accessibility, and a computer you paired can share this screen without you tapping Share screen.",
    ) {
        PermissionFlowGuard.begin()
        com.vkpdeveloper.ftw.link.PhoneControlSetup.openAccessibility(context)
    }
}
