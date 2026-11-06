package com.vkpdeveloper.ftw.wellbeing

import android.app.KeyguardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInkController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/** A word on the pill and what it does. */
data class PillAction(val label: String, val onClick: () -> Unit)

/**
 * One quiet line over the app in front, for "Done with ...?" and "Still on
 * purpose?". Never blocks: it is only as big as its words, never takes focus,
 * and goes away on its own after [SHOW_FOR_MS]. Needs "Display over other
 * apps"; without it nothing shows. Never over the lock screen.
 */
object WellbeingPill {
    const val SHOW_FOR_MS = 6_000L

    private val handler = Handler(Looper.getMainLooper())
    private val timeUp = Runnable { hide() }
    private var window: PillWindow? = null

    /** Main thread only. False when it couldn't show. */
    fun show(context: Context, text: String, actions: List<PillAction>): Boolean {
        hide()
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) return false
        if (app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != false) return false
        if (app.getSystemService(PowerManager::class.java)?.isInteractive != true) return false
        val wrapped = actions.map { action -> PillAction(action.label) { hide(); action.onClick() } }
        window = runCatching { PillWindow(app, text, wrapped) }.onFailure { it.printStackTrace() }.getOrNull() ?: return false
        handler.postDelayed(timeUp, SHOW_FOR_MS)
        return true
    }

    fun hide() {
        handler.removeCallbacks(timeUp)
        window?.remove()
        window = null
    }
}

@Composable
private fun Pill(text: String, actions: List<PillAction>) {
    val ink = FtwTheme.colors.primary
    val base = FtwTheme.typography.textSmall
    val style = base.copy(fontSize = base.fontSize * 0.85f)
    Row(
        modifier = Modifier
            .widthIn(max = LocalConfiguration.current.screenWidthDp.dp - 32.dp)
            .height(44.dp)
            .clip(CircleShape)
            .background(FtwTheme.colors.primaryInverse)
            .border(1.dp, ink.copy(alpha = 0.2f), CircleShape)
            .padding(start = 18.dp, end = 6.dp),
        horizontalArrangement = Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FtwText(
            text = text,
            style = style,
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        actions.forEachIndexed { index, action ->
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = action.onClick)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                FtwText(
                    text = action.label,
                    style = if (index == 0) style.copy(fontWeight = FontWeight.SemiBold) else style,
                    color = ink,
                    alpha = if (index == 0) 1f else 0.6f,
                    maxLines = 1,
                )
            }
        }
    }
}

private class PillWindow(context: Context, text: String, actions: List<PillAction>) : LifecycleOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val view = FrameLayout(context)
    private var removed = false

    init {
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        val prefs = Prefs(context)
        FtwFontController.init(prefs)
        FtwInkController.init(prefs)
        val dark = prefs.appTheme != AppCompatDelegate.MODE_NIGHT_NO
        val sized = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { fontScale = prefs.textSizeScale },
        )
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.addView(ComposeView(sized).apply {
            setContent { FtwTheme(darkTheme = dark) { Pill(text, actions) } }
        })
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (40 * context.resources.displayMetrics.density).toInt()
            windowAnimations = android.R.style.Animation_Toast
        }
        windowManager.addView(view, params)
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }

    fun remove() {
        if (removed) return
        removed = true
        runCatching { windowManager.removeView(view) }
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
    }
}
