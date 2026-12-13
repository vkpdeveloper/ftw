package com.vkpdeveloper.ftw.link

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.vkpdeveloper.ftw.BuildConfig

/**
 * The steps on Settings > Computers > Control from computers, and the
 * Android pages they open. The page draws them; what is done and what is
 * next is worked out here so it can be tested without a screen.
 */
object PhoneControlSetup {
    const val PLAY_STORE = "com.android.vending"

    enum class Step { ACCEPT, ACCESSIBILITY, RESTRICTED, READY }

    enum class State { DONE, ACTIVE, WAITING }

    data class Item(val step: Step, val state: State)

    /**
     * Each step and where it stands. [restricted] adds the restricted settings step, which
     * nothing on the phone can read back: it counts as done once the service is on, or once
     * the person said it is ([restrictedMarked]).
     */
    fun steps(
        consent: Boolean,
        serviceOn: Boolean,
        switchOn: Boolean,
        restricted: Boolean,
        restrictedMarked: Boolean = false,
    ): List<Item> {
        val accepted = consent
        val running = accepted && serviceOn
        return buildList {
            add(Item(Step.ACCEPT, if (accepted) State.DONE else State.ACTIVE))
            add(Item(Step.ACCESSIBILITY, stateOf(done = running, ready = accepted)))
            if (restricted) {
                add(Item(Step.RESTRICTED, stateOf(done = accepted && (serviceOn || restrictedMarked), ready = accepted)))
            }
            add(Item(Step.READY, stateOf(done = running && switchOn, ready = running)))
        }
    }

    private fun stateOf(done: Boolean, ready: Boolean): State = when {
        done -> State.DONE
        ready -> State.ACTIVE
        else -> State.WAITING
    }

    fun complete(consent: Boolean, serviceOn: Boolean, switchOn: Boolean): Boolean = consent && serviceOn && switchOn

    fun fromPlay(installer: String?): Boolean = installer == PLAY_STORE

    /**
     * Android 13 and newer grey out the accessibility and notification access
     * switches for apps installed outside a store until the person allows
     * restricted settings in App info. The Play build only comes from the
     * store, so it never needs that step.
     */
    fun restrictedSettingsApply(sdk: Int, installer: String?, fullBuild: Boolean = BuildConfig.PHONE_SYNC_FULL): Boolean =
        fullBuild && sdk >= Build.VERSION_CODES.TIRAMISU && !fromPlay(installer)

    fun restrictedSettingsApply(context: Context): Boolean =
        restrictedSettingsApply(Build.VERSION.SDK_INT, installer(context))

    /** The app that installed this one, or null when Android doesn't say (an install from a computer). */
    fun installer(context: Context): String? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
        } else {
            legacyInstaller(context)
        }
    }.getOrNull()

    @Suppress("DEPRECATION")
    private fun legacyInstaller(context: Context): String? =
        context.packageManager.getInstallerPackageName(context.packageName)

    /** CalmOS's one accessibility service, which control from computers is part of. */
    fun component(context: Context): ComponentName =
        ComponentName(context, com.vkpdeveloper.ftw.helper.MyAccessibilityService::class.java)

    /** Android Settings' page for one accessibility service. Not in the public SDK, so phones without it fall back to the list. */
    const val ACTION_ACCESSIBILITY_DETAILS = "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"

    /** The service's own page in Accessibility (Android 12+), or null where Android has none. */
    fun detailsIntent(context: Context): Intent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(ACTION_ACCESSIBILITY_DETAILS)
                .putExtra(Intent.EXTRA_COMPONENT_NAME, component(context).flattenToString())
        } else {
            null
        }

    fun appInfoIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))

    /** Opens the service's own page where Android allows it, else the Accessibility list. */
    fun openAccessibility(context: Context) {
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION
        val details = detailsIntent(context)?.addFlags(flags)
        if (details != null && runCatching { context.startActivity(details) }.isSuccess) return
        runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(flags)) }
    }

    fun openAppInfo(context: Context) {
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION
        runCatching { context.startActivity(appInfoIntent(context).addFlags(flags)) }
    }
}
