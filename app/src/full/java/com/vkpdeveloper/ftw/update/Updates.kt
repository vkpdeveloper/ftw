package com.vkpdeveloper.ftw.update

import android.content.Context

/**
 * The full build (what GitHub releases ship) updates itself from the latest
 * GitHub release; see [AppUpdater]. The Play build has a stub.
 */
object Updates {
    const val SUPPORTED = true

    fun onAppStart(context: Context) = AppUpdater.onAppStart(context)

    fun onForeground(context: Context) = AppUpdater.onForeground(context)
}
