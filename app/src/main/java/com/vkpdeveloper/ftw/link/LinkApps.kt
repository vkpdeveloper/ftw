package com.vkpdeveloper.ftw.link

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.Process
import com.vkpdeveloper.ftw.helper.DeepModeManager
import org.json.JSONArray
import org.json.JSONObject

/** `apps`: the drawer's apps, opened on the phone the way the drawer opens them. */
object LinkApps {
    fun list(context: Context): JSONObject {
        val launcher = context.getSystemService(LauncherApps::class.java)
        val apps = launcher.getActivityList(null, Process.myUserHandle())
            .filter { it.applicationInfo.packageName != context.packageName }
            .distinctBy { it.applicationInfo.packageName }
            .map { it.applicationInfo.packageName to it.label.toString() }
            .sortedBy { it.second.lowercase() }
        val items = JSONArray()
        apps.forEach { (pkg, label) -> items.put(JSONObject().put("pkg", pkg).put("label", label)) }
        return JSONObject().put("apps", items)
    }

    /**
     * Opens [pkg] as the drawer does, or with [fresh] at its first screen: its
     * launcher activity started with its task cleared, so what was left open
     * there is closed. An app that saves its own state may still show it.
     */
    fun open(context: Context, pkg: String, shortcutId: String?, fresh: Boolean = false) {
        if (DeepModeManager.isActive(context) && DeepModeManager.isBlockedApp(pkg)) {
            throw LinkError.denied("Deep mode is on")
        }
        val launcher = context.getSystemService(LauncherApps::class.java)
        val user = Process.myUserHandle()
        try {
            if (shortcutId != null) {
                launcher.startShortcut(pkg, shortcutId, null, null, user)
                return
            }
            val activity = launcher.getActivityList(pkg, user).firstOrNull() ?: throw LinkError.notFound("That app is gone")
            if (fresh) {
                val intent = Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(activity.componentName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                context.startActivity(intent)
                return
            }
            launcher.startMainActivity(activity.componentName, user, null, null)
        } catch (e: LinkError) {
            throw e
        } catch (e: Exception) {
            throw LinkError.failed("Android did not open it")
        }
    }

    fun shortcuts(context: Context, pkg: String): JSONObject {
        val launcher = context.getSystemService(LauncherApps::class.java)
        if (!launcher.hasShortcutHostPermission()) throw LinkError.denied("Make CalmOS your home app")
        val query = LauncherApps.ShortcutQuery()
            .setPackage(pkg)
            .setQueryFlags(
                LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED,
            )
        val found = runCatching { launcher.getShortcuts(query, Process.myUserHandle()) }.getOrNull().orEmpty()
        val items = JSONArray()
        found.filter { it.isEnabled }
            .sortedBy(ShortcutInfo::getRank)
            .forEach { shortcut ->
                val label = (shortcut.shortLabel ?: shortcut.longLabel)?.toString() ?: return@forEach
                items.put(JSONObject().put("id", shortcut.id).put("label", label))
            }
        return JSONObject().put("shortcuts", items)
    }

    /** Opens [intent] as a new task. Used for links and files from a computer. */
    fun start(context: Context, intent: Intent) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            throw LinkError.failed("Nothing on the phone opens it")
        }
    }
}
