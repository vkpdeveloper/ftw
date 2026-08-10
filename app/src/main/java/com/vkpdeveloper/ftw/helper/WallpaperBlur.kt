package com.vkpdeveloper.ftw.helper

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.util.function.Consumer

/**
 * Installs the wallpaper backdrop used by full-screen utility activities.
 *
 * The wallpaper is supplied by the system through [WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER],
 * so it remains present even when wallpaper pixels cannot be read by the app. Android 12+ gets a
 * small cross-window blur when that feature is available; when it is disabled by the system, the
 * same wallpaper stays visible without blur instead of being replaced by a solid fallback.
 *
 * A translucent, theme-aware gradient is the window background. Because it belongs to the window,
 * it also sits behind the transparent status and navigation bars and keeps the whole screen on one
 * continuous surface.
 */
object WallpaperBlur {

    private const val BLUR_RADIUS_DP = 6

    @Suppress("DEPRECATION")
    fun install(activity: AppCompatActivity) {
        val window = activity.window
        val night = isNight(activity.resources.configuration)

        window.addFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER or
                WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS,
        )
        window.clearFlags(
            WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or
                WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION,
        )
        window.setBackgroundDrawable(scrim(night))
        syncSystemBars(activity, night)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return

        val blurRadius = (BLUR_RADIUS_DP * activity.resources.displayMetrics.density).toInt()
        val blurListener = Consumer<Boolean> { enabled ->
            window.setBackgroundBlurRadius(if (enabled) blurRadius else 0)
        }
        window.windowManager.addCrossWindowBlurEnabledListener(blurListener)
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                window.windowManager.removeCrossWindowBlurEnabledListener(blurListener)
            }
        })
    }

    private fun isNight(configuration: Configuration): Boolean =
        (configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun scrim(night: Boolean): LayerDrawable {
        val calmBase = ColorDrawable(
            if (night) 0x18000000 else 0x8CFFFFFF.toInt(),
        )
        val darkGradient = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            if (night) {
                intArrayOf(0x52000000, 0x68000000, 0x80000000.toInt())
            } else {
                intArrayOf(0x14000000, 0x1F000000, 0x2E000000)
            },
        )
        return LayerDrawable(arrayOf(calmBase, darkGradient))
    }

    @Suppress("DEPRECATION")
    private fun syncSystemBars(activity: AppCompatActivity, night: Boolean) {
        val window = activity.window
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
    }
}
