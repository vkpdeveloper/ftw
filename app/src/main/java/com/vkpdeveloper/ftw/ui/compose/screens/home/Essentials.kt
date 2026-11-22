package com.vkpdeveloper.ftw.ui.compose.screens.home

import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.links.LinkController
import com.vkpdeveloper.ftw.links.SavedLink
import com.vkpdeveloper.ftw.shortcuts.PinnedShortcut
import com.vkpdeveloper.ftw.shortcuts.ShortcutKeys

/** One filled Essentials slot. */
data class EssentialApp(
    val slot: Int,
    val label: String,
    val pkg: String,
    val className: String,
    val user: String,
) {
    /** Set when this slot holds a saved link rather than an app. */
    val linkId: String? get() = LinkController.idFromEssentialKey(pkg)

    /** True when this slot holds a pinned shortcut; [pkg] is then its key. */
    val isShortcut: Boolean get() = ShortcutKeys.decode(pkg) != null
}

/**
 * Essentials are the existing eight home-app slots, so settings, config.json
 * and backups keep working unchanged. Only filled slots are shown; the
 * "number of home apps" setting is the cap on how many slots count.
 */
object Essentials {
    const val MAX = 8

    fun list(prefs: Prefs): List<EssentialApp> = (1..prefs.homeAppsNum.coerceIn(0, MAX)).mapNotNull { slot ->
        val pkg = prefs.getAppPackage(slot)
        val label = prefs.getAppName(slot)
        if (pkg.isEmpty() || label.isEmpty()) return@mapNotNull null
        EssentialApp(slot, label, pkg, prefs.getAppActivityClassName(slot), prefs.getAppUser(slot))
    }

    fun contains(prefs: Prefs, app: AppModel): Boolean =
        list(prefs).any { it.pkg == app.appPackage && it.user == app.user.toString() }

    /**
     * Puts [app] in the first free slot, growing the slot count when every
     * counted slot is taken. Returns false when all [MAX] slots are full.
     */
    fun add(prefs: Prefs, app: AppModel): Boolean =
        add(prefs, app.appLabel, app.appPackage, app.activityClassName.orEmpty(), app.user.toString())

    fun addLink(prefs: Prefs, link: SavedLink): Boolean =
        add(prefs, link.name, LinkController.essentialKey(link.id), "", "")

    fun slotOfLink(prefs: Prefs, linkId: String): Int? = list(prefs).firstOrNull { it.linkId == linkId }?.slot

    fun addShortcut(prefs: Prefs, shortcut: PinnedShortcut): Boolean =
        add(prefs, shortcut.label, shortcut.key, "", shortcut.user.toString())

    fun slotOfShortcut(prefs: Prefs, shortcut: PinnedShortcut): Int? =
        list(prefs).firstOrNull { it.pkg == shortcut.key && it.user == shortcut.user.toString() }?.slot

    private fun add(prefs: Prefs, label: String, pkg: String, className: String, user: String): Boolean {
        val counted = prefs.homeAppsNum.coerceIn(0, MAX)
        val slot = (1..MAX).firstOrNull { it > counted || prefs.getAppPackage(it).isEmpty() } ?: return false
        prefs.setHomeApp(slot, label, pkg, className, user)
        if (slot > counted) prefs.homeAppsNum = slot
        return true
    }

    /** Clears [slot] and shifts the later slots up so the order stays intact. */
    fun remove(prefs: Prefs, slot: Int) {
        val counted = prefs.homeAppsNum.coerceIn(0, MAX)
        for (i in slot until counted) {
            prefs.setHomeApp(
                i,
                prefs.getAppName(i + 1),
                prefs.getAppPackage(i + 1),
                prefs.getAppActivityClassName(i + 1),
                prefs.getAppUser(i + 1),
            )
        }
        prefs.setHomeApp(counted.coerceAtLeast(slot), "", "", "", "")
    }

    /** Writes [apps] into slots 1..n in that order and clears any counted slot after them. */
    fun reorder(prefs: Prefs, apps: List<EssentialApp>) {
        apps.forEachIndexed { i, app -> prefs.setHomeApp(i + 1, app.label, app.pkg, app.className, app.user) }
        for (slot in apps.size + 1..prefs.homeAppsNum.coerceIn(0, MAX)) prefs.setHomeApp(slot, "", "", "", "")
    }

    /**
     * Whether [app]'s package has a launchable activity in [apps], the loaded
     * app list. Read from memory so home never asks the system per slot. A
     * user no longer on the phone falls back to the phone's own user, as
     * launching does.
     */
    fun isInstalled(app: EssentialApp, apps: List<AppModel>, ownUser: String): Boolean {
        val user = if (apps.any { it.user.toString() == app.user }) app.user else ownUser
        return apps.any { it.appPackage == app.pkg && it.user.toString() == user }
    }

    fun rename(prefs: Prefs, slot: Int, label: String) {
        val app = list(prefs).firstOrNull { it.slot == slot } ?: return
        prefs.setHomeApp(slot, label, app.pkg, app.className, app.user)
    }
}
