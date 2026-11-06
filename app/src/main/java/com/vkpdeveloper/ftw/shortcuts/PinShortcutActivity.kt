package com.vkpdeveloper.ftw.shortcuts

import android.content.pm.LauncherApps
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.screens.home.PinShortcutSheet
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInkController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme

/**
 * Android opens this when an app asks to pin a shortcut ("Add to home screen"
 * in Chrome, a chat, a place). Having it is what makes
 * `ShortcutManager.isRequestPinShortcutSupported()` true while FTW is home.
 * It shows FTW's sheet over the asking app; Add pins the shortcut, which then
 * lists in the drawer through [PinnedShortcuts].
 */
class PinShortcutActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            finish()
            return
        }
        val request = getSystemService(LauncherApps::class.java)?.getPinItemRequest(intent)
        // FTW has no widgets and never claims to pin them, but a widget request
        // that arrives anyway is declined by leaving it unanswered.
        if (request == null || !request.isValid || request.requestType != LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT) {
            finish()
            return
        }
        val info = request.shortcutInfo
        val label = info?.let(PinnedShortcuts::labelOf)
        if (info == null || label == null) {
            finish()
            return
        }
        val icon = iconOf(request)

        val prefs = Prefs(this)
        FtwFontController.init(prefs)
        FtwInkController.init(prefs)
        // The sheet sits on a dark scrim over the asking app, so bar icons stay light.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        setContent {
            FtwTheme(darkTheme = true) {
                val shown = remember { MutableTransitionState(false).apply { targetState = true } }
                // Finish once the sheet has slid away, so it never just vanishes.
                LaunchedEffect(shown.isIdle, shown.currentState) {
                    if (shown.isIdle && !shown.currentState) finish()
                }
                BackHandler { shown.targetState = false }
                AnimatedVisibility(visibleState = shown, enter = EnterTransition.None, exit = ExitTransition.None) {
                    PinShortcutSheet(
                        label = label,
                        icon = icon,
                        onAdd = {
                            if (runCatching { request.accept() }.getOrDefault(false)) PinnedShortcuts.reload(this@PinShortcutActivity)
                            shown.targetState = false
                        },
                        onDismiss = { shown.targetState = false },
                    )
                }
            }
        }
    }

    /** The shortcut's own icon, or its app's when it has none. */
    @RequiresApi(Build.VERSION_CODES.O)
    private fun iconOf(request: LauncherApps.PinItemRequest): Drawable? {
        val info = request.shortcutInfo ?: return null
        val launcher = getSystemService(LauncherApps::class.java)
        return runCatching { launcher?.getShortcutIconDrawable(info, resources.displayMetrics.densityDpi) }.getOrNull()
            ?: runCatching { packageManager.getApplicationIcon(info.`package`) }.getOrNull()
    }
}
