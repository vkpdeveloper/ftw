package com.vkpdeveloper.ftw.link

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.profiles.Profile
import com.vkpdeveloper.ftw.profiles.ProfileStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * `launcher`: the computer opens the launcher's own pages on the phone, from
 * the buttons under its mirror: Notifications, Tasks and Settings on home,
 * the app list and search. These are the launcher's pages, not the system's
 * shade or quick settings, so they show in the mirror like any screen.
 *
 * Opening a page is what Open apps (`app.open`) already lets a computer do,
 * so it sits behind the same per-computer switch and needs no control: a
 * view-only share can open them too. Nothing is tapped for the person; the
 * page opens as if they had pressed its dock button.
 */
object LinkLauncher {
    const val FEATURE = "launcher"

    val REQUESTS = setOf("launcher.caps", "launcher.open")

    private const val LOCKED = "Unlock the phone to open it"

    /**
     * What `launcher.open` can open. [homeView] names the home page it is
     * (a `HomeView`), [keyboard] whether the app list opens with the
     * keyboard up (search) or down (all apps).
     */
    enum class Screen(val wire: String, val homeView: String? = null, val keyboard: Boolean? = null) {
        NOTIFICATIONS("notifications", homeView = "NOTIFICATIONS"),
        APPS("apps", keyboard = false),
        SEARCH("search", keyboard = true),
        TASKS("tasks", homeView = "TASKS"),
        SETTINGS("settings", homeView = "SETTINGS"),

        /** Android's Do Not Disturb access page, to allow `dnd.set`. Never listed in [screens]. */
        DND_ACCESS("dnd_access"),
    }

    /** Extra on a MainActivity intent naming the [Screen] to open, by its [Screen.wire] name. */
    const val EXTRA_OPEN = "com.vkpdeveloper.ftw.extra.OPEN"

    fun parse(name: String?): Screen? = Screen.entries.firstOrNull { it.wire == name }

    /** The launcher's pages that open now, for a profile that shows [views] on its dock. */
    fun screens(views: List<String>): List<Screen> = Screen.entries.filter { screen ->
        when (screen) {
            Screen.NOTIFICATIONS -> Profile.VIEW_NOTIFICATIONS in views
            Screen.TASKS -> Profile.VIEW_TASKS in views
            Screen.DND_ACCESS -> false
            else -> true
        }
    }

    /** Why [screen] can't open with [views] on the dock, or null when it can. */
    fun offReason(screen: Screen, views: List<String>): String? = when {
        screen == Screen.DND_ACCESS || screen in screens(views) -> null
        screen == Screen.NOTIFICATIONS -> "Notifications are off in this profile on the phone"
        screen == Screen.TASKS -> "Tasks are off in this profile on the phone"
        else -> "The phone can't open that"
    }

    /** The `launcher.caps` reply. */
    fun caps(screens: List<Screen>, dndAccess: Boolean): JSONObject = JSONObject()
        .put("screens", JSONArray(screens.map { it.wire }))
        .put("dndAccess", dndAccess)

    fun handle(context: Context, type: String, m: JSONObject): JSONObject = when (type) {
        "launcher.caps" -> caps(screens(activeViews(context)), dndAccess(context))
        "launcher.open" -> {
            val screen = parse(m.optString("screen")) ?: throw LinkError.unsupported("This phone can't open ${m.optString("screen")}")
            open(context, screen)
            JSONObject()
        }
        else -> throw LinkError.unsupported()
    }

    private fun activeViews(context: Context): List<String> = ProfileStore.snapshot(context).active.views

    private fun dndAccess(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true

    /** Brings the launcher to the front on [screen], or Android's Do Not Disturb access page. */
    fun open(context: Context, screen: Screen) {
        offReason(screen, activeViews(context))?.let { throw LinkError.failed(it) }
        // The lock screen stays the phone's own; a page opened behind it would wait there unseen.
        if (context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked != false) throw LinkError.failed(LOCKED)
        val intent = when (screen) {
            Screen.DND_ACCESS -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
            else -> Intent(context, MainActivity::class.java).putExtra(EXTRA_OPEN, screen.wire)
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            throw LinkError.failed("Android did not open it")
        }
    }
}
