package com.vkpdeveloper.ftw.ui.compose.screens.home

import android.content.Context
import android.content.Intent
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsPane
import kotlinx.coroutines.flow.MutableStateFlow

/** A place on home that something outside it (a gate page, a home line, a notification) can open. */
sealed interface HomeTarget {
    data object Tasks : HomeTarget
    data class Settings(val pane: SettingsPane) : HomeTarget
}

/**
 * Asks home to show a view. Home applies it on its next new intent (which
 * would otherwise reset it to Essentials) and while it is composed; Settings
 * takes [settingsPane] from there.
 */
object HomeRequests {
    private const val FRESH_MS = 3_000L

    private data class Request(val target: HomeTarget, val at: Long)

    private val request = MutableStateFlow<Request?>(null)
    val pending = MutableStateFlow<HomeTarget?>(null)
    val settingsPane = MutableStateFlow<SettingsPane?>(null)

    /** From inside home (a home line, a settings row): no activity start. */
    fun show(target: HomeTarget) {
        pending.value = target
        if (target is HomeTarget.Settings) settingsPane.value = target.pane
    }

    fun open(context: Context, target: HomeTarget) {
        request.value = Request(target, System.currentTimeMillis())
        show(target)
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** The target asked for in the last few seconds, for home's new-intent reset. */
    fun fresh(now: Long = System.currentTimeMillis()): HomeTarget? =
        request.value?.takeIf { now - it.at < FRESH_MS }?.target
}
