package com.vkpdeveloper.ftw.shortcuts

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.os.UserManager
import androidx.annotation.RequiresApi
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.AppActionHelper
import com.vkpdeveloper.ftw.helper.showToast
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A shortcut another app pinned to FTW ("Add to home screen", an installed site). */
data class PinnedShortcut(
    val pkg: String,
    val id: String,
    val label: String,
    val user: UserHandle,
) {
    /** Essentials slot value and open-count key. */
    val key: String get() = ShortcutKeys.encode(pkg, id)
}

/**
 * The shortcuts pinned to FTW. Android keeps this list for the default
 * launcher, so FTW stores none of it: it reads the system's list and
 * re-reads it whenever an app's shortcuts change.
 */
object PinnedShortcuts {
    private val state = MutableStateFlow<List<PinnedShortcut>?>(null)

    /**
     * Null until the list has been read. Only the default launcher can read
     * it, so it stays null (not empty) when FTW isn't home; callers must not
     * drop an Essentials slot on a null list.
     */
    val shortcuts: StateFlow<List<PinnedShortcut>?> = state

    @Volatile
    private var watching = false

    /** Starts watching for changes once, and reads the list if it hasn't been read yet. */
    fun ensureLoaded(context: Context) {
        val app = context.applicationContext
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return
        if (!watching) {
            synchronized(this) {
                if (!watching) {
                    launcherApps(app)?.registerCallback(Watcher(app), Handler(Looper.getMainLooper()))
                    watching = true
                }
            }
        }
        if (state.value == null) reload(app)
    }

    fun reload(context: Context) {
        read(context.applicationContext)?.let { state.value = it }
    }

    fun find(key: String, user: String): PinnedShortcut? =
        state.value?.firstOrNull { it.key == key && it.user.toString() == user }

    fun open(context: Context, shortcut: PinnedShortcut) {
        // Same counter apps and links use, so often-opened shortcuts rise in the drawer.
        Prefs(context).incrementAppOpenCount(shortcut.key)
        if (!AppActionHelper.startShortcut(context, shortcut.pkg, shortcut.id, shortcut.user)) {
            context.showToast("Couldn't open ${shortcut.label}")
        }
    }

    /** Unpins [shortcut]. Android only takes the full list of ids to keep for its app. */
    fun remove(context: Context, shortcut: PinnedShortcut): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return false
        val launcher = launcherApps(context) ?: return false
        val removed = try {
            val query = LauncherApps.ShortcutQuery()
                .setPackage(shortcut.pkg)
                .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
            val keep = launcher.getShortcuts(query, shortcut.user).orEmpty().map { it.id }.filter { it != shortcut.id }
            launcher.pinShortcuts(shortcut.pkg, keep, shortcut.user)
            true
        } catch (e: Exception) {
            // SecurityException when FTW stopped being home, IllegalStateException for a locked profile.
            e.printStackTrace()
            false
        }
        reload(context)
        return removed
    }

    private fun read(context: Context): List<PinnedShortcut>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return emptyList()
        val launcher = launcherApps(context) ?: return null
        val canRead = try {
            launcher.hasShortcutHostPermission()
        } catch (_: Exception) {
            false
        }
        if (!canRead) return null
        val users = (context.getSystemService(Context.USER_SERVICE) as UserManager).userProfiles
        val query = LauncherApps.ShortcutQuery().setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
        return users.flatMap { user ->
            // A locked or paused work profile can't be read; its shortcuts just don't show.
            val pinned = try {
                launcher.getShortcuts(query, user).orEmpty()
            } catch (_: Exception) {
                emptyList()
            }
            // Disabled ones (a deleted chat, say) can't open, so they stay out of sight.
            pinned.filter { it.isEnabled }.mapNotNull { info ->
                labelOf(info)?.let { PinnedShortcut(info.`package`, info.id, it, user) }
            }
        }
    }

    /**
     * The long label first: rows have the full width, and apps such as Contacts
     * cut their short label off themselves ("Alex Starre…").
     */
    @RequiresApi(Build.VERSION_CODES.N_MR1)
    fun labelOf(info: ShortcutInfo): String? =
        (info.longLabel?.toString()?.takeIf { it.isNotBlank() } ?: info.shortLabel?.toString())
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    private fun launcherApps(context: Context): LauncherApps? =
        context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps

    @RequiresApi(Build.VERSION_CODES.N_MR1)
    private class Watcher(private val context: Context) : LauncherApps.Callback() {
        override fun onShortcutsChanged(packageName: String, shortcuts: MutableList<ShortcutInfo>, user: UserHandle) = reload(context)
        override fun onPackageRemoved(packageName: String, user: UserHandle) = reload(context)
        override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = reload(context)
        override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = reload(context)
        override fun onPackageAdded(packageName: String, user: UserHandle) = Unit
        override fun onPackageChanged(packageName: String, user: UserHandle) = Unit
    }
}
