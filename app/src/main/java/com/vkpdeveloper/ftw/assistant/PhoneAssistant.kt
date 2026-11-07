package com.vkpdeveloper.ftw.assistant

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import com.vkpdeveloper.ftw.ai.AiGate

/**
 * FTW as the phone's assistant (N02, A29): holding home or power opens the
 * capsule. Android lists any app with an ASSIST activity as a digital
 * assistant app, so that alias is the whole entry. A voice interaction
 * service would also work, but it has to name its own speech recognizer, and
 * choosing FTW would make that the recognizer for every app on the phone.
 */
object PhoneAssistant {
    private const val ENTRY = "com.vkpdeveloper.ftw.assistant.PhoneAssistantEntry"

    /** Only offered while AI isn't Off. Turning it off also drops FTW as the assistant. */
    fun sync(context: Context, enabled: Boolean = AiGate.isOn(context)) {
        val state =
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val component = ComponentName(context.packageName, ENTRY)
        runCatching {
            if (context.packageManager.getComponentEnabledSetting(component) != state) {
                context.packageManager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
            }
        }
    }

    fun isFtw(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 29) {
            context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        } else {
            // Before roles, the chosen assistant is a flattened component name.
            Settings.Secure.getString(context.contentResolver, "assistant")
                ?.startsWith("${context.packageName}/") == true
        }

    /** Apps can't ask for the assistant role, so this opens the phone's own picker. */
    fun openSettings(context: Context) {
        val pages = listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
        for (action in pages) {
            val opened = runCatching {
                context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            if (opened.isSuccess) return
        }
    }
}
