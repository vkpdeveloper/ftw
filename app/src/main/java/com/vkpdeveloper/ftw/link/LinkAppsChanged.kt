package com.vkpdeveloper.ftw.link

import android.content.Context
import android.content.pm.LauncherApps
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * `appsChanged`: while a computer is connected, an app installed, removed,
 * updated or changed (a new label comes with an update) sends `apps.changed`,
 * so a computer that keeps the app list asks `apps.list` again. Several
 * changes in a row (an update is a removal and an add) send one.
 */
object LinkAppsChanged {
    const val FEATURE = "appsChanged"

    private const val DEBOUNCE_MS = 1_500L

    private var callback: LauncherApps.Callback? = null
    private var pending: Job? = null

    @Synchronized
    fun start(context: Context) {
        if (callback != null) return
        val launcher = context.applicationContext.getSystemService(LauncherApps::class.java) ?: return
        val watcher = object : LauncherApps.Callback() {
            override fun onPackageRemoved(packageName: String, user: UserHandle) = changed(user)
            override fun onPackageAdded(packageName: String, user: UserHandle) = changed(user)
            override fun onPackageChanged(packageName: String, user: UserHandle) = changed(user)
            override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = changed(user)
            override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = changed(user)
        }
        runCatching { launcher.registerCallback(watcher, Handler(Looper.getMainLooper())) }.onSuccess { callback = watcher }
    }

    @Synchronized
    fun stop(context: Context) {
        callback?.let { watcher ->
            runCatching { context.applicationContext.getSystemService(LauncherApps::class.java)?.unregisterCallback(watcher) }
        }
        callback = null
        pending?.cancel()
        pending = null
    }

    /** `apps.list` lists this user's apps only, so a work profile's changes don't count. */
    @Synchronized
    private fun changed(user: UserHandle) {
        if (callback == null || user != Process.myUserHandle()) return
        pending?.cancel()
        pending = Link.scope.launch {
            delay(DEBOUNCE_MS)
            Link.broadcast(JSONObject().put("t", "apps.changed"))
        }
    }
}
