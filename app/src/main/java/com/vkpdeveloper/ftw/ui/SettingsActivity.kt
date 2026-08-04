package com.vkpdeveloper.ftw.ui

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.WallpaperBlur

/**
 * Host for Settings and everything reachable from it.
 *
 * Settings used to be a destination inside `MainActivity`'s nav graph, which
 * made it inherit launcher behaviour it should never have had: `MainActivity`
 * pops back to the home screen on `onUserLeaveHint`, because a launcher must
 * return home when the user leaves. That fires for *any* system UI that takes
 * focus — the Google account picker, a permission dialog — so opening the Drive
 * consent sheet silently threw the user out of Settings.
 *
 * `SetupFragment` papered over this with `PermissionFlowGuard`, a timed window
 * that suppresses the pop. That works, but every new screen has to remember to
 * opt in, and forgetting is invisible until someone hits it. Living in a
 * separate activity removes the hazard instead of guarding against it — the
 * same reason `ChatGptActivity` is separate.
 */
class SettingsActivity : AppCompatActivity() {

    override fun attachBaseContext(context: Context) {
        // Match MainActivity: the user's text-size preference is a font scale
        // baked into the Configuration, not a per-screen style.
        val newConfig = Configuration(context.resources.configuration)
        newConfig.fontScale = Prefs(context).textSizeScale
        applyOverrideConfiguration(newConfig)
        super.attachBaseContext(context)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(Prefs(this).appTheme)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        WallpaperBlur.install(this)
    }

    companion object {
        /**
         * Opened with no transition animation, matching how the launcher moves
         * between its own screens — a cross-activity slide would read as leaving
         * the app rather than going deeper into it.
         */
        fun launch(context: Context) {
            val options = ActivityOptions.makeCustomAnimation(context, 0, 0)
            context.startActivity(Intent(context, SettingsActivity::class.java), options.toBundle())
        }
    }
}
