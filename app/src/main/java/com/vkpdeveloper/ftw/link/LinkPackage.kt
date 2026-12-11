package com.vkpdeveloper.ftw.link

import android.content.Context
import android.content.pm.PackageManager
import com.vkpdeveloper.ftw.BuildConfig

/**
 * CalmOS Link, the helper app that holds the SMS and all files permissions.
 * It only counts as installed when it is signed with this app's key, so an
 * app that takes Link's package name never gets bound or sent intents.
 */
object LinkPackage {
    fun trusted(context: Context): Boolean = runCatching {
        context.packageManager.checkSignatures(context.packageName, BuildConfig.LINK_PACKAGE) == PackageManager.SIGNATURE_MATCH
    }.getOrDefault(false)
}
