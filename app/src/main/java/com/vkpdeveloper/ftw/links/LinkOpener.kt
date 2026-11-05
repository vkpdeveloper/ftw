package com.vkpdeveloper.ftw.links

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.showToast

/**
 * Opens a saved link in the app that owns it (GitHub, YouTube, ... through
 * App Links), otherwise straight in Chrome, otherwise in the default browser.
 */
object LinkOpener {
    private const val CHROME = "com.android.chrome"

    fun open(context: Context, link: SavedLink) {
        // Same counter apps use, so often-opened links rise in the drawer.
        Prefs(context).incrementAppOpenCount(LinkController.essentialKey(link.id))
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(link.url))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (openInApp(context, view)) return
        if (tryStart(context, Intent(view).setPackage(CHROME))) return
        if (!tryStart(context, view)) context.showToast("No app can open this link")
    }

    private fun openInApp(context: Context, view: Intent): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Throws when only browsers handle the URL.
            return tryStart(context, Intent(view).addFlags(Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER))
        }
        val pm = context.packageManager
        val browsers = handlers(pm, Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE))
        val app = handlers(pm, view).firstOrNull { it !in browsers } ?: return false
        return tryStart(context, Intent(view).setPackage(app))
    }

    private fun handlers(pm: PackageManager, intent: Intent): Set<String> =
        pm.queryIntentActivities(intent, 0).mapTo(mutableSetOf()) { it.activityInfo.packageName }

    private fun tryStart(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}
