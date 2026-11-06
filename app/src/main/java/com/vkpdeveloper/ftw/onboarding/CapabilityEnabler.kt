package com.vkpdeveloper.ftw.onboarding

import android.app.Activity
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.MoneyLogDirectoryPickerActivity
import com.vkpdeveloper.ftw.helper.openHomeSettings
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import com.vkpdeveloper.ftw.ui.compose.screens.settings.FtwBottomSheet
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsNote
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SolidButton
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Gives [content] a function that sends the user off to grant a
 * capability: a runtime permission dialog, the right system settings page,
 * or the folder picker. Works on any screen, so Setup can live inside home.
 *
 * While a grant is in flight [PermissionFlowGuard] stops MainActivity (and
 * home) from snapping back to Essentials when Android hands control back.
 */
@Composable
fun CapabilityEnabler(prefs: Prefs, content: @Composable (enable: (Capability) -> Unit) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var disclosure by remember { mutableStateOf(false) }

    val runtimeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        if (!results.values.all { it }) context.showToast("Permission denied")
    }
    // Results are read back from the system when the screen resumes.
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK && result.resultCode != Activity.RESULT_CANCELED) {
            context.showToast("Folder selection failed")
        }
    }

    // End the guard a beat after we're back: late enough to swallow the HOME
    // intent Android redelivers after a default-launcher grant.
    DisposableEffect(lifecycleOwner) {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val end = Runnable { PermissionFlowGuard.end() }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                handler.removeCallbacks(end)
                handler.postDelayed(end, 3_000)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            handler.removeCallbacks(end)
        }
    }

    fun launch(capability: Capability) {
        PermissionFlowGuard.begin()
        val runtime = PermissionStatus.runtimePermissions(capability)
        if (runtime.isNotEmpty()) {
            runtimeLauncher.launch(runtime)
            return
        }
        // NO_USER_ACTION keeps onUserLeaveHint from firing on the way out.
        when (capability) {
            Capability.DEFAULT_LAUNCHER -> {
                val intent = (context as? Activity)?.let { PermissionStatus.homeRoleIntent(it) }
                    ?.addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION)
                if (intent == null || runCatching { settingsLauncher.launch(intent) }.isFailure) context.openHomeSettings()
            }
            Capability.FINANCE_FOLDER -> {
                val intent = Intent(context, MoneyLogDirectoryPickerActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION)
                runCatching { folderLauncher.launch(intent) }.onFailure { context.startActivity(intent) }
            }
            else -> {
                val intent = PermissionStatus.systemSettingsIntent(context, capability)
                    ?.addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION)
                if (intent == null) {
                    context.showToast("Not available on this device")
                } else {
                    runCatching { settingsLauncher.launch(intent) }.onFailure { context.startActivity(intent) }
                }
            }
        }
    }

    content { capability ->
        when {
            PermissionStatus.isGranted(context, prefs, capability) -> Unit
            // Play policy: accessibility needs a clear disclosure and consent
            // before we send the user to the system page.
            capability == Capability.ACCESSIBILITY -> disclosure = true
            else -> launch(capability)
        }
    }

    if (disclosure) {
        FtwBottomSheet(onDismiss = { disclosure = false }, title = "Accessibility access") {
            val name = context.getString(R.string.app_name)
            // Android 13+ greys out the switch for apps installed outside a store.
            val restricted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                "\n\nSwitch greyed out? Open App info for $name, tap ⋮, choose Allow restricted settings, then try again."
            } else {
                ""
            }
            SettingsNote(
                "FTW uses Android's Accessibility API only for features you turn on: double-tap to lock, paused apps, app lock, plus lock and screenshot commands from search.\n\n" +
                    "It never reads your screen, collects nothing, and nothing leaves your device.\n\n" +
                    "On the next screen, choose $name and turn it on." + restricted,
            )
            Spacer(Modifier.height(12.dp))
            SolidButton("Continue") {
                disclosure = false
                launch(Capability.ACCESSIBILITY)
            }
        }
    }
}
