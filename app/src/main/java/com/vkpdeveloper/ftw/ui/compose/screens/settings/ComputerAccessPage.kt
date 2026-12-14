package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.vkpdeveloper.ftw.link.Link
import com.vkpdeveloper.ftw.link.LinkAccess
import com.vkpdeveloper.ftw.link.LinkAgent
import com.vkpdeveloper.ftw.link.LinkControl
import com.vkpdeveloper.ftw.link.LinkPeer
import com.vkpdeveloper.ftw.link.LinkPermissions
import com.vkpdeveloper.ftw.link.LinkQrCode
import com.vkpdeveloper.ftw.link.LinkQrPairing
import com.vkpdeveloper.ftw.link.LinkQrState
import com.vkpdeveloper.ftw.link.LinkSecrets
import com.vkpdeveloper.ftw.link.LinkUnlock
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupButtons
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText

/**
 * Settings > Computers > (a computer): what that one computer may use. The
 * switches on Computers still apply to every computer; these narrow it for
 * one. Turning one off drops the computer for a moment, so it reconnects
 * without anything it already showed from that feature. Unpair sits at the
 * bottom and asks first, since the computer has to pair again after it.
 */
@Composable
fun ComputerAccessPage(peer: LinkPeer, onBack: () -> Unit) {
    val context = LocalContext.current
    LinkPermissions.ensureLoaded(context)
    val choices by LinkPermissions.choices.collectAsStateWithLifecycle()
    val mine = choices[peer.fingerprint].orEmpty()
    var confirmUnpair by remember { mutableStateOf(false) }

    SettingsPage(title = peer.name, onBack = onBack) {
        SettingsCard(label = "This computer can use") {
            LinkPermissions.shown.forEach { access ->
                key(access.key) {
                    SwitchRow(access.title, mine[access.key] ?: access.defaultOn, subtitle = accessNote(context, access)) { on ->
                        LinkPermissions.set(context, peer.fingerprint, access, on)
                    }
                }
            }
        }
        SettingsNote("The switches on Computers still apply to every computer. Things this list doesn't name stay on.")
        if (LinkPermissions.shown.any { it.key == LinkAgent.ACCESS }) {
            SettingsNote(
                "AI agents set up in CalmOS on this computer can read this phone's screen and use it as you would. A " +
                    "notification names them, with Stop. Payment and banking apps, apps behind App lock and password " +
                    "fields stay out of their reach.",
            )
        }
        SettingsCard {
            SettingsItem("Unpair this computer", titleColor = DangerColor, onClick = { confirmUnpair = true })
        }
    }

    if (confirmUnpair) {
        FtwSheet(onDismiss = { confirmUnpair = false }, title = "Unpair ${peer.name}?") {
            SheetText("It has to pair again to connect to this phone.")
            PopupButtons(ghost = "Cancel", solid = "Unpair", danger = true, onGhost = { confirmUnpair = false }) {
                confirmUnpair = false
                Link.unpair(context, peer.fingerprint)
                onBack()
            }
        }
    }
}

/** A line under a switch that needs saying: what AI agents may do, or what they still need. */
private fun accessNote(context: android.content.Context, access: LinkAccess): String? = when (access.key) {
    LinkAgent.ACCESS ->
        if (!LinkControl.available(context)) "Also needs Control from computers, in Settings > Computers."
        else "Read the screen, tap, type, send and open apps for you. Installs, payments, card numbers and security settings stay with you."
    LinkUnlock.UNLOCK_ACCESS ->
        if (!LinkUnlock.unlockAvailable(context)) "Needs a screen lock on this phone."
        else "Unlocks it when you sit down with this phone close by, over USB or the same Wi-Fi. On a Mac it can also answer admin prompts with your fingerprint. Set it up on the computer."
    LinkUnlock.SUDO_ACCESS ->
        if (!LinkUnlock.sudoAvailable(context)) "Needs a fingerprint set up on this phone."
        else "Shows each sudo command in Terminal here, to approve with your fingerprint. Set it up on the computer."
    LinkSecrets.ACCESS ->
        if (!LinkSecrets.available(context)) "Needs a fingerprint set up on this phone."
        else "Asks for your fingerprint here before the computer uses a password you saved with CalmOS, or signs in with your phone's SSH key."
    else -> null
}

/**
 * The QR part of Pair a computer: Scan QR code reads the code CalmOS shows
 * on the computer, then waits for that computer to reach the phone.
 */
@Composable
fun QrPairSection() {
    val context = LocalContext.current
    val state by LinkQrPairing.state.collectAsStateWithLifecycle()
    var problem by remember { mutableStateOf<String?>(null) }
    DisposableEffect(Unit) {
        LinkQrPairing.reset()
        onDispose { }
    }
    when (val now = state) {
        is LinkQrState.Waiting -> {
            SettingsCard {
                ValueRow("Pairing with", now.name)
            }
            SettingsNote("Keep CalmOS open on the computer. It finds this phone on the same Wi-Fi or Tailscale.")
        }
        else -> {
            SettingsNote("Or scan the QR code CalmOS shows on your computer, under Settings > Add a phone.")
            Spacer(Modifier.height(8.dp))
            SolidButton("Scan QR code") {
                problem = null
                val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
                GmsBarcodeScanning.getClient(context, options).startScan()
                    .addOnSuccessListener { barcode ->
                        val code = LinkQrCode.parse(barcode.rawValue)
                        if (code == null) problem = "That is not a CalmOS pairing code." else LinkQrPairing.start(code)
                    }
                    .addOnFailureListener {
                        problem = "The scanner didn't open. It needs Google Play services, and the first time it may still be downloading. You can pick this phone on the computer instead."
                    }
            }
            problem?.let { SettingsNote(it) }
        }
    }
}
