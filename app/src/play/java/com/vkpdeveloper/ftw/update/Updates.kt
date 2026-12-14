package com.vkpdeveloper.ftw.update

import android.content.Context

/**
 * The Play build: Google Play updates the app, so it has no updater, never
 * downloads an APK and never asks to install apps.
 */
object Updates {
    const val SUPPORTED = false

    @Suppress("UNUSED_PARAMETER")
    fun onAppStart(context: Context) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun onForeground(context: Context) = Unit
}
