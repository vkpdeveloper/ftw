package com.vkpdeveloper.ftw.helper

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import java.util.function.Consumer

/**
 * Frosted-glass window background for full-screen "screen" activities
 * (Settings, ChatGPT): the wallpaper shows through, heavily blurred, with a
 * translucent scrim on top so content stays readable.
 *
 * Reading the wallpaper bitmap ourselves is not an option — WallpaperManager
 * .getDrawable needs storage permission since API 27 and is fully locked down
 * on 33+ — so this rides on window background blur, which the system can turn
 * off at any moment (battery saver, "reduce transparency") and which doesn't
 * exist before S. Both cases fall back to a solid black/white background, so
 * nothing depends on the blur actually being there.
 */
object WallpaperBlur {

    // ~40dp: heavy enough that the wallpaper reads as texture, not content.
    private const val BLUR_RADIUS_DP = 40

    // 70% scrim over the blur; screens add their own ~25% shade on top, which
    // together keeps text at roughly the contrast of the solid background.
    private const val SCRIM_NIGHT = 0xB3000000.toInt()
    private const val SCRIM_DAY = 0xB3FFFFFF.toInt()

    fun install(activity: AppCompatActivity) {
        val window = activity.window
        val night = (activity.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val scrim = if (night) SCRIM_NIGHT else SCRIM_DAY
        val fallback = if (night) Color.BLACK else Color.WHITE

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            window.setBackgroundDrawable(ColorDrawable(fallback))
            return
        }

        val radius = (BLUR_RADIUS_DP * activity.resources.displayMetrics.density).toInt()

        val listener = Consumer<Boolean> { blurEnabled ->
            if (blurEnabled) {
                // The wallpaper must be drawn behind the window for the blur to
                // have something to sample; the flag alone shows it sharp, so
                // only set it together with the blur.
                window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
                window.setBackgroundDrawable(ColorDrawable(scrim))
                window.setBackgroundBlurRadius(radius)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
                window.setBackgroundDrawable(ColorDrawable(fallback))
                window.setBackgroundBlurRadius(0)
            }
        }
        // Fires immediately with the current state, then on every toggle.
        window.windowManager.addCrossWindowBlurEnabledListener(listener)
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                window.windowManager.removeCrossWindowBlurEnabledListener(listener)
            }
        })
    }
}
