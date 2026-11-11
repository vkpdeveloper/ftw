package com.vkpdeveloper.ftw.assistant

import android.content.Context
import android.content.Intent
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.ui.compose.screens.home.HomeView
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsPane

import android.os.SystemClock
import androidx.annotation.DrawableRes
import kotlinx.coroutines.flow.MutableStateFlow

/** What the home dock shows, so the assistant bar can start as the same two shapes. */
data class DockFace(val label: String, @DrawableRes val pillIcon: Int, @DrawableRes val viewIcon: Int)

/**
 * Over home the assistant bar takes the dock's place: it opens drawn as the
 * dock, the dock hides under it, and the bar turns into the assistant. On the
 * way out it turns back into the dock before the dock shows again.
 */
object DockHandoff {
    /** Home's own page is MainActivity's page (not search or chat). */
    @Volatile var homePage = false

    /**
     * Where a Home press (or a "View" from outside) wants home to land, until
     * home's page handles it. Set while search or chat was on top, it is read
     * when home comes back instead of the view it saved.
     */
    @Volatile var pendingHomeView: HomeView? = null

    /** Extra on a MainActivity intent naming the [HomeView] to open, e.g. "NOTIFICATIONS". */
    const val EXTRA_HOME_VIEW = "com.vkpdeveloper.ftw.extra.HOME_VIEW"

    /**
     * Extra naming a Settings page to open, from another app (CalmOS Link's
     * Computers row). Only [OPENABLE_PANES] are honoured, so no outside app
     * can land on a page that must ask for the screen lock first.
     */
    const val EXTRA_SETTINGS_PANE = "com.vkpdeveloper.ftw.extra.SETTINGS_PANE"
    private val OPENABLE_PANES = setOf(SettingsPane.COMPUTERS)

    /** The Settings page [intent] asks for, when it is one an outside app may open. */
    fun requestedPane(intent: Intent?): SettingsPane? {
        val asked = intent?.getStringExtra(EXTRA_SETTINGS_PANE) ?: return null
        return OPENABLE_PANES.firstOrNull { it.name == asked }
    }

    /** Brings home to the front on [view], from anywhere. */
    fun openHome(context: Context, view: HomeView) {
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_HOME_VIEW, view.name),
        )
    }

    /** Whether home's page is started, and when it last stopped. */
    @Volatile var homeStarted = false
    @Volatile var homeStoppedAt = 0L

    /**
     * For when the screen didn't say which app was in front. The corner swipe
     * itself stops home for a moment before the assistant opens, so a stop
     * just now still counts as home in front.
     */
    fun homeWasInFront(): Boolean =
        homePage && (homeStarted || SystemClock.elapsedRealtime() - homeStoppedAt < 2_500)

    /** The dock as it looks right now; null while it is hidden, open or typing. */
    @Volatile var face: DockFace? = null

    /** True while the bar stands where the dock is; the dock hides meanwhile. */
    val barOverDock = MutableStateFlow(false)
}
