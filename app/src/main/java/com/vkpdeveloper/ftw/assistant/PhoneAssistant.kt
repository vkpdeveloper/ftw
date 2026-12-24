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
 * FTW as the phone's assistant (N02, A29): the corner swipe or holding home
 * opens the assistant bar. The voice interaction service is what Android
 * picks, because only it is shown the screen; the ASSIST alias covers phones
 * that open the assistant as a plain activity.
 *
 * Choosing a voice interaction service also makes its speech recognizer the
 * phone's default. [FtwRecognitionService] forwards to the phone's own
 * recognizer, so voice typing in other apps keeps working.
 */
object PhoneAssistant {
    private val COMPONENTS = listOf(
        "com.vkpdeveloper.ftw.assistant.PhoneAssistantEntry",
        FtwVoiceInteractionService::class.java.name,
        FtwVoiceSessionService::class.java.name,
    )
    private const val HEADSET = "com.vkpdeveloper.ftw.assistant.HeadsetEntry"

    /**
     * Only offered while AI isn't Off. Turning it off also drops FTW as the assistant.
     * One at a time: the app looks as it starts, and may be told of a change meanwhile.
     */
    @Synchronized
    fun sync(context: Context) {
        val enabled = AiGate.isOn(context)
        PhoneRecognizer.remember(context)
        COMPONENTS.forEach { offer(context, it, enabled) }
        // For anyone else, the button would start asking which app to use.
        offer(context, HEADSET, enabled && isFtw(context))
    }

    private fun offer(context: Context, name: String, on: Boolean) {
        val state =
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val component = ComponentName(context.packageName, name)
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
        PhoneRecognizer.remember(context)
        val pages = listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
        for (action in pages) {
            val opened = runCatching {
                context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            if (opened.isSuccess) return
        }
    }
}
