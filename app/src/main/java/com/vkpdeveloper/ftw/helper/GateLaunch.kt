package com.vkpdeveloper.ftw.helper

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.Process
import android.os.UserHandle
import android.os.UserManager

/*
 * Shared by the full-screen gates (paused apps, app lock) that stand between
 * a tap and an app: carry the user through an Intent, open the app once the
 * gate lets it through, or leave for home.
 */

/** Serial for [user] so it fits in an Intent extra; -1 means this user. */
fun Context.userSerial(user: UserHandle?): Long {
    if (user == null) return -1L
    return (getSystemService(Context.USER_SERVICE) as UserManager).getSerialNumberForUser(user)
}

fun Context.userForSerial(serial: Long): UserHandle {
    if (serial < 0L) return Process.myUserHandle()
    val userManager = getSystemService(Context.USER_SERVICE) as UserManager
    return userManager.getUserForSerialNumber(serial) ?: Process.myUserHandle()
}

/** Opens [packageName]'s launcher activity, [className] when given, else its last one. */
fun Context.openAppMain(packageName: String, userSerial: Long, className: String? = null) {
    val launcher = getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
    val user = userForSerial(userSerial)
    val component = className?.takeIf { it.isNotBlank() }?.let { ComponentName(packageName, it) }
        ?: launcher.getActivityList(packageName, user).lastOrNull()?.componentName
        ?: return
    runCatching { launcher.startMainActivity(component, user, null, null) }
}

/** Goes home, so the app behind a gate is left too, not just the gate. */
fun Context.goHome() {
    startActivity(
        Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}
