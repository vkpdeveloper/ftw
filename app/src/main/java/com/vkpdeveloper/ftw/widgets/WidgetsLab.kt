package com.vkpdeveloper.ftw.widgets

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Settings > Labs > Widgets. The switch is config ([Prefs.widgetsEnabled],
 * mirrored to config.json); the placed widgets are app state in their own
 * prefs file, because an appWidgetId only means something on the device
 * that bound it. That file is left out of every backup.
 *
 * Turning the switch off deletes every widget id and the host itself, so
 * turning it back on starts from an empty page.
 */
object WidgetsLab {
    /** Fixed so the system keeps one host for FTW across restarts. */
    const val HOST_ID = 0x0F7A

    private const val FILE = "widgets_lab"
    private const val KEY_PLACEMENTS = "placements"
    private const val REQUEST_BIND = 0x7A01
    private const val REQUEST_CONFIGURE = 0x7A02
    private const val TAG = "WidgetsLab"

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _placements = MutableStateFlow<List<WidgetPlacement>>(emptyList())
    val placements: StateFlow<List<WidgetPlacement>> = _placements.asStateFlow()

    @Volatile private var loaded = false
    @Volatile private var host: FtwWidgetHost? = null

    /** A widget between allocation and landing on the page (bind prompt, configure screen). */
    private class PendingAdd(val placement: WidgetPlacement, val info: AppWidgetProviderInfo)
    private var pending: PendingAdd? = null

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            _enabled.value = Prefs(context).widgetsEnabled
            _placements.value = WidgetPlacement.listFromJson(file(context).getString(KEY_PLACEMENTS, null))
            loaded = true
        }
    }

    fun host(context: Context): FtwWidgetHost =
        host ?: synchronized(this) { host ?: FtwWidgetHost(context.applicationContext).also { host = it } }

    fun setEnabled(context: Context, on: Boolean) {
        ensureLoaded(context)
        val wasOn = _enabled.value
        Prefs(context).widgetsEnabled = on
        if (!on && (wasOn || _placements.value.isNotEmpty())) clear(context)
        _enabled.value = on
    }

    fun update(context: Context, placement: WidgetPlacement) =
        save(context, _placements.value.map { if (it.id == placement.id) placement else it })

    fun reorder(context: Context, order: List<WidgetPlacement>) = save(context, order)

    fun remove(context: Context, id: Int) {
        runCatching { host(context).deleteAppWidgetId(id) }.onFailure { Log.w(TAG, "deleteAppWidgetId failed", it) }
        save(context, _placements.value.filterNot { it.id == id })
    }

    /**
     * Allocates an id and binds [info] to it: silently when FTW is allowed,
     * else through the system's bind prompt. Then the provider's configure
     * screen, if it has one. The result lands in [onActivityResult].
     */
    fun startAdd(activity: Activity, info: AppWidgetProviderInfo, spanX: Int, spanY: Int) {
        val host = host(activity)
        val id = host.allocateAppWidgetId()
        // Match needs Android 12's color tokens; before that the widget starts as it is.
        val colors = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) WidgetColors.MATCH else WidgetColors.ORIGINAL
        pending = PendingAdd(WidgetPlacement(id, spanX, spanY, colors), info)
        val bound = runCatching {
            AppWidgetManager.getInstance(activity).bindAppWidgetIdIfAllowed(id, info.profile, info.provider, null)
        }.getOrDefault(false)
        if (bound) {
            configure(activity)
            return
        }
        val ask = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile)
        try {
            @Suppress("DEPRECATION")
            activity.startActivityForResult(ask, REQUEST_BIND)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No bind prompt", e)
            cancelPending(activity)
        }
    }

    /** True when the result was one of ours. */
    fun onActivityResult(activity: Activity, requestCode: Int, resultCode: Int): Boolean {
        when (requestCode) {
            REQUEST_BIND -> if (resultCode == Activity.RESULT_OK) configure(activity) else cancelPending(activity)
            REQUEST_CONFIGURE -> if (resultCode == Activity.RESULT_OK) finishPending(activity) else cancelPending(activity)
            else -> return false
        }
        return true
    }

    private fun configure(activity: Activity) {
        val add = pending ?: return
        val optional = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            add.info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL != 0
        if (add.info.configure == null || optional) {
            finishPending(activity)
            return
        }
        try {
            host(activity).startAppWidgetConfigureActivityForResult(activity, add.placement.id, 0, REQUEST_CONFIGURE, null)
        } catch (e: Exception) {
            // Not exported or gone: the widget usually works unconfigured.
            Log.w(TAG, "Configure screen failed", e)
            finishPending(activity)
        }
    }

    private fun finishPending(context: Context) {
        val add = pending ?: return
        pending = null
        if (!_enabled.value) {
            runCatching { host(context).deleteAppWidgetId(add.placement.id) }
            return
        }
        save(context, _placements.value + add.placement)
    }

    private fun cancelPending(context: Context) {
        val add = pending ?: return
        pending = null
        runCatching { host(context).deleteAppWidgetId(add.placement.id) }
    }

    private fun clear(context: Context) {
        val host = host(context)
        val ids = _placements.value.map { it.id }.toMutableSet()
        // Ids allocated but never placed (a prompt left open) go too.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ids += runCatching { host.appWidgetIds.toList() }.getOrDefault(emptyList())
        ids.forEach { id -> runCatching { host.deleteAppWidgetId(id) }.onFailure { Log.w(TAG, "deleteAppWidgetId failed", it) } }
        runCatching { host.deleteHost() }.onFailure { Log.w(TAG, "deleteHost failed", it) }
        pending = null
        save(context, emptyList())
    }

    private fun save(context: Context, list: List<WidgetPlacement>) {
        _placements.value = list
        file(context).edit().putString(KEY_PLACEMENTS, WidgetPlacement.listToJson(list)).apply()
    }

    private fun file(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
