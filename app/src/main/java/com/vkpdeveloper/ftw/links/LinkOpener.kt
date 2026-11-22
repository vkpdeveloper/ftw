package com.vkpdeveloper.ftw.links

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Browser
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ranker.SearchPick
import com.vkpdeveloper.ftw.ranker.UsageIds
import com.vkpdeveloper.ftw.ranker.UsageStore

/**
 * Opens a saved link in the app that owns it (GitHub, YouTube, installed
 * web apps, ... through their intent filters), otherwise in the default
 * browser.
 */
object LinkOpener {
    /** [pick] is set when the link was found by searching. */
    fun open(context: Context, link: SavedLink, pick: SearchPick? = null) {
        // Learned like apps, so often-opened links rise in the drawer.
        UsageStore.recordOpen(context, UsageIds.link(link.id), pick)
        val view = viewIntent(link)
        if (openInApp(context, view)) return
        if (!tryStart(context, view)) context.showToast("No app can open this link")
    }

    /**
     * Each link sends its own application id. Chrome (and Chromium browsers)
     * then replace the tab that id opened last time instead of adding a new
     * one, so reopening a link never piles up tabs.
     */
    internal fun viewIntent(link: SavedLink): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse(link.url))
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(Browser.EXTRA_APPLICATION_ID, "com.vkpdeveloper.ftw.link.${link.id}")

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
