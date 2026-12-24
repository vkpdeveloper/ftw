package com.vkpdeveloper.ftw.onboarding

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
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
import com.vkpdeveloper.ftw.applock.AppLock
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.MoneyLogDirectoryPickerActivity
import com.vkpdeveloper.ftw.helper.openHomeSettings
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.link.PhoneControlSetup
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupButtons
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText

/**
 * Asks for [capability] on behalf of a feature the user just turned on.
 * [why] is one plain sentence on what that feature needs it for.
 */
typealias EnableCapability = (capability: Capability, why: String) -> Unit

/**
 * Gives [content] an [EnableCapability] that explains the ask in a sheet,
 * then sends the user off to grant it: a runtime permission dialog, the
 * right system settings page, or the folder picker. Already granted does
 * nothing. Works on any screen, so Setup can live inside home. [onNotNow] is
 * told when the sheet is closed without going on.
 *
 * While a grant is in flight [PermissionFlowGuard] stops MainActivity (and
 * home) from snapping back to Essentials when Android hands control back.
 */
@Composable
fun CapabilityEnabler(prefs: Prefs, onNotNow: () -> Unit = {}, content: @Composable (enable: EnableCapability) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var asking by remember { mutableStateOf<Ask?>(null) }
    var asked by remember { mutableStateOf<RuntimeAsk?>(null) }
    var refused by remember { mutableStateOf<Capability?>(null) }

    val runtimeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        val ask = asked
        asked = null
        if (results.values.all { it }) return@rememberLauncherForActivityResult
        // A partial grant some capabilities accept (selected photos) is not a refusal.
        if (ask != null && PermissionStatus.isGranted(context, prefs, ask.capability)) return@rememberLauncherForActivityResult
        val denied = results.filterValues { !it }.keys
        val activity = context.findActivity()
        val forGood = ask != null && activity != null && PermissionDenials.wontAskAgain(
            rationaleBefore = ask.rationale,
            rationaleAfter = denied.any { activity.shouldShowRequestPermissionRationale(it) },
            askedBefore = ask.askedBefore,
        )
        if (forGood && ask != null) {
            refused = ask.capability
        } else {
            FtwToast.show(
                context,
                ToastMessage(
                    "Not allowed. You can allow it in Android settings.",
                    action = "Open",
                    long = true,
                    onAction = { PhoneControlSetup.openAppInfo(context) },
                ),
            )
        }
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
            val activity = context.findActivity()
            asked = RuntimeAsk(
                capability = capability,
                rationale = activity != null && runtime.any { activity.shouldShowRequestPermissionRationale(it) },
                askedBefore = prefs.permissionAskedAt(capability.key) > 0,
            )
            prefs.setPermissionAskedAt(capability.key, System.currentTimeMillis())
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
                    context.showToast("This phone has no shortcut to that page. Look for it in Android settings.")
                } else {
                    runCatching { settingsLauncher.launch(intent) }.onFailure { context.startActivity(intent) }
                }
            }
        }
    }

    content { capability, why ->
        if (!PermissionStatus.isGranted(context, prefs, capability)) asking = Ask(capability, why)
    }

    asking?.let { ask ->
        val name = context.getString(R.string.app_name)
        PermissionSheet(
            title = ask.capability.title(),
            lines = listOfNotNull(
                ask.why,
                ask.capability.disclosure(),
                ask.capability.nextStep(name, context.getString(R.string.accessibility_service_label)),
                ask.capability.restrictedHint(name, PhoneControlSetup.restrictedSettingsApply(context)),
            ),
            onContinue = {
                asking = null
                launch(ask.capability)
            },
            onDismiss = {
                asking = null
                onNotNow()
            },
        )
    }

    refused?.let { capability ->
        PermissionSheet(
            title = "Android won't ask again",
            lines = listOf(PermissionDenials.appInfoLine(capability, context.getString(R.string.app_name))),
            action = "Open App info",
            onContinue = {
                refused = null
                PermissionFlowGuard.begin()
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION)
                runCatching { settingsLauncher.launch(intent) }.onFailure {
                    runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            },
            onDismiss = { refused = null },
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Only Android can turn the accessibility service off, so turning off a
 * feature that needs it explains that and opens the system page.
 */
@Composable
fun AccessibilityOffSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val service = context.getString(R.string.accessibility_service_label)
    PermissionSheet(
        title = "Turn off accessibility",
        lines = listOf(
            "Only Android can turn it off. Double-tap to lock stops, and apps that are paused, locked or blocked in deep mode can be opened from outside CalmOS again.",
            "On the next screen, choose $service and turn it off.",
        ),
        action = "Open settings",
        onContinue = {
            onDismiss()
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        },
        onDismiss = onDismiss,
    )
}

/** App lock checks the fingerprint or screen lock, so a phone with neither can't turn it on. */
@Composable
fun ScreenLockNeededSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    PermissionSheet(
        title = "App lock needs a screen lock",
        lines = listOf("Set a PIN, pattern or password on the phone first, then come back."),
        action = "Set screen lock",
        onContinue = {
            onDismiss()
            AppLock.openScreenLockSettings(context)
        },
        onDismiss = onDismiss,
    )
}

/** The sheet before FTW sends someone to Android: a title, a few short lines, then Not now and [action]. */
@Composable
private fun PermissionSheet(
    title: String,
    lines: List<String>,
    onContinue: () -> Unit,
    onDismiss: () -> Unit,
    action: String = "Continue",
) {
    FtwSheet(onDismiss = onDismiss, title = title) {
        lines.forEach { SheetText(it) }
        if (isGlass) GlassCapsuleButtons(ghost = "Not now", solid = action, onGhost = onDismiss, onSolid = onContinue)
        else PopupButtons(ghost = "Not now", solid = action, onGhost = onDismiss, onSolid = onContinue)
    }
}

private data class Ask(val capability: Capability, val why: String)

/** A runtime ask in flight: whether Android showed a rationale before it, and whether CalmOS had asked before. */
private data class RuntimeAsk(val capability: Capability, val rationale: Boolean, val askedBefore: Boolean)

private fun Capability.title(): String = when (this) {
    Capability.DEFAULT_LAUNCHER -> "Make CalmOS your home"
    Capability.FINANCE_FOLDER -> "Your own folder"
    Capability.SMS -> "Read bank texts"
    Capability.OVERLAY -> "Show over other apps"
    Capability.NOTIFICATION_LISTENER -> "Notification access"
    Capability.BATTERY_OPTIMIZATION -> "Run in the background"
    Capability.CONTACTS -> "Contacts"
    Capability.CALL_PHONE -> "Phone calls"
    Capability.USAGE_STATS -> "Usage access"
    Capability.ACCESSIBILITY -> "Accessibility access"
    Capability.POST_NOTIFICATIONS -> "Notifications"
    Capability.DND_ACCESS -> "Do Not Disturb access"
    Capability.CALENDAR -> "Calendar"
    Capability.MICROPHONE -> "Microphone"
    Capability.PHONE_CALLS -> "Calls"
    Capability.PHOTOS -> "Photos"
    Capability.PHONE_FILES -> "Phone files"
    Capability.TEXTS -> "Texts on your computer"
    Capability.CALL_LOG -> "Call history"
}

// Play policy: accessibility needs a clear disclosure and consent before we
// send the user to the system page.
private fun Capability.disclosure(): String? = when (this) {
    Capability.ACCESSIBILITY ->
        "CalmOS uses Android's Accessibility API only for features you turn on: double-tap to lock, paused apps, " +
            "app lock, deep mode, plus lock and screenshot commands from search. The same switch lets computers you pair " +
            "control this phone, but only after you accept that separately in Settings > Computers. For these features " +
            "it never reads your screen, collects nothing, and nothing leaves your device."
    else -> null
}

/** [name] is this build's app label, so debug builds say "CalmOS debug"; [service] is the accessibility entry's own label. */
private fun Capability.nextStep(name: String, service: String): String = when (this) {
    Capability.DEFAULT_LAUNCHER -> "On the next screen, pick $name."
    Capability.FINANCE_FOLDER -> "On the next screen, pick or make a folder."
    Capability.SMS, Capability.CONTACTS, Capability.CALL_PHONE, Capability.POST_NOTIFICATIONS, Capability.CALENDAR,
    Capability.MICROPHONE, Capability.PHONE_CALLS, Capability.PHOTOS, Capability.TEXTS, Capability.CALL_LOG -> "Android asks you next."
    Capability.BATTERY_OPTIMIZATION -> "On the next screen, choose Allow."
    Capability.OVERLAY -> "On the next screen, turn it on for $name."
    Capability.ACCESSIBILITY -> "On the next screen, choose $service and turn it on."
    Capability.NOTIFICATION_LISTENER, Capability.USAGE_STATS, Capability.DND_ACCESS ->
        "On the next screen, choose $name and turn it on."
    Capability.PHONE_FILES ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "On the next screen, turn on Allow access to manage all files."
        else "Android asks you next."
}

// Android 13+ greys out these switches for apps installed outside a store; [applies] says this install is one.
private fun Capability.restrictedHint(name: String, applies: Boolean): String? =
    if (applies && (this == Capability.ACCESSIBILITY || this == Capability.NOTIFICATION_LISTENER)) {
        "Switch greyed out? Open App info for $name, tap ⋮, choose Allow restricted settings, then try again."
    } else {
        null
    }
