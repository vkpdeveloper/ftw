package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.link.Link
import com.vkpdeveloper.ftw.link.LinkProximity
import com.vkpdeveloper.ftw.link.RemoteActivity
import com.vkpdeveloper.ftw.onboarding.PermissionFlowGuard

/** Settings > Computers > This phone: the remote, and Nearby (off until turned on). */
@Composable
internal fun ThisPhoneCard(prefs: Prefs) {
    val context = LocalContext.current
    SettingsCard(label = "This phone") {
        NavRow("Remote", subtitle = "Media, volume, slides and lock") { RemoteActivity.open(context) }
        NearbyRow(prefs)
    }
}

/**
 * Nearby asks Android for Nearby devices only when it is turned on, after
 * the row has said what it is for. It is Bluetooth only: no location.
 */
@Composable
private fun NearbyRow(prefs: Prefs) {
    val context = LocalContext.current
    val supported = remember { LinkProximity.supported(context) }
    var on by remember { mutableStateOf(prefs.companionNearby) }
    var permitted by remember { mutableStateOf(LinkProximity.permitted(context)) }
    var bluetooth by remember { mutableStateOf(LinkProximity.bluetoothOn(context)) }
    var refused by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        PermissionFlowGuard.end()
        permitted = granted
        refused = !granted
        if (granted) {
            LinkProximity.setEnabled(context, true)
            on = true
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val now = LinkProximity.permitted(context)
        if (now != permitted) {
            permitted = now
            Link.sync(context)
        }
        if (now) refused = false
        bluetooth = LinkProximity.bluetoothOn(context)
    }
    fun set(value: Boolean) {
        val permission = LinkProximity.permission
        if (value && permission != null && !permitted) {
            PermissionFlowGuard.begin()
            ask.launch(permission)
            return
        }
        LinkProximity.setEnabled(context, value)
        on = value
    }
    when {
        !supported -> SettingsItem(title = "Nearby", subtitle = "This phone has no Bluetooth Low Energy")
        refused && !permitted -> ActionRow(
            title = "Nearby",
            action = "Allow",
            subtitle = "Allow Nearby devices for CalmOS in Android settings to use this",
        ) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
        else -> {
            val active = on && permitted
            val subtitle = when {
                active && !bluetooth -> "Turn on Bluetooth to use this"
                active -> "On. To lock the computer when you walk away, turn that on in CalmOS on the computer, under Settings > Your phone"
                else -> "Lets a paired computer lock when you walk away and reconnect sooner when you are back. Uses Bluetooth, not your location"
            }
            SwitchRow("Nearby", active, subtitle) { set(it) }
        }
    }
}
