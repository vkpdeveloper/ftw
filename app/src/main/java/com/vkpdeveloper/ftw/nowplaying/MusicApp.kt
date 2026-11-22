package com.vkpdeveloper.ftw.nowplaying

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import java.util.concurrent.ConcurrentHashMap

/** What the system says about an app that owns a media session. */
data class PackageFacts(
    val isBrowser: Boolean,
    val isVideoApp: Boolean,
    val isAudioApp: Boolean,
    /** Exports a media browser service, the hook headsets and car screens use to find audio apps. */
    val hasMediaBrowser: Boolean,
)

object MusicAppRule {
    /** Music, podcast and audiobook players only: never browsers, video or other apps that happen to hold a session. */
    fun isMusicApp(packageName: String, facts: PackageFacts): Boolean = when {
        packageName in NOT_MUSIC || facts.isBrowser || facts.isVideoApp -> false
        else -> facts.hasMediaBrowser || facts.isAudioApp
    }

    /**
     * Video apps that export a media browser service but declare no category,
     * so nothing else tells them apart from a music player. YouTube Music
     * declares the audio category and still counts.
     */
    private val NOT_MUSIC = setOf(
        "com.google.android.youtube",
        "com.google.android.apps.youtube.kids",
        "com.google.android.googlequicksearchbox",
    )
}

/**
 * Reads [PackageFacts] once per package; installs and removals are rare next
 * to session changes. [isMusicApp] makes several package manager calls the
 * first time it meets a package, so call it off the main thread; [known] only
 * looks at what is already read.
 */
class MusicAppDetector(context: Context) {
    private val packages = context.packageManager
    private val cache = ConcurrentHashMap<String, Boolean>()

    fun known(packageName: String): Boolean? = cache[packageName]

    // Apps that open any web address are browsers. A music app only claims its own hosts,
    // so an arbitrary host leaves it out.
    private val browsers: Set<String> by lazy {
        val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        packages.queryIntentActivities(web, PackageManager.MATCH_ALL)
            .mapTo(HashSet()) { it.activityInfo.packageName }
    }

    fun isMusicApp(packageName: String): Boolean =
        cache.getOrPut(packageName) { MusicAppRule.isMusicApp(packageName, factsOf(packageName)) }

    private fun factsOf(packageName: String): PackageFacts {
        val category = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                packages.getApplicationInfo(packageName, 0).category
            } catch (_: PackageManager.NameNotFoundException) {
                ApplicationInfo.CATEGORY_UNDEFINED
            }
        } else {
            ApplicationInfo.CATEGORY_UNDEFINED
        }
        return PackageFacts(
            isBrowser = packageName in browsers,
            isVideoApp = category == ApplicationInfo.CATEGORY_VIDEO,
            isAudioApp = category == ApplicationInfo.CATEGORY_AUDIO,
            hasMediaBrowser = MEDIA_BROWSER_ACTIONS.any { action ->
                packages.resolveService(Intent(action).setPackage(packageName), 0) != null
            },
        )
    }

    private companion object {
        val MEDIA_BROWSER_ACTIONS = listOf(
            "android.media.browse.MediaBrowserService",
            "androidx.media3.session.MediaLibraryService",
        )
    }
}
