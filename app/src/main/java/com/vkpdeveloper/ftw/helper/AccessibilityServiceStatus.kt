package com.vkpdeveloper.ftw.helper

import android.content.ComponentName
import android.content.Context
import android.provider.Settings

fun isAccessServiceEnabled(context: Context): Boolean {
    val enabledServices = Settings.Secure.getString(
        context.contentResolver,
        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
    ) ?: return false
    val expected = ComponentName(context, MyAccessibilityService::class.java)

    return enabledServices
        .split(':')
        .mapNotNull(ComponentName::unflattenFromString)
        .any { it == expected }
}
