package com.vkpdeveloper.ftw.ui.compose.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.commit
import androidx.fragment.app.commitNow
import androidx.compose.ui.platform.LocalView

/**
 * Bridge composable that hosts a legacy Fragment inside Compose using a
 * FragmentContainerView. We use this to incrementally migrate screens —
 * each fragment can be replaced with a real Compose screen later without
 * touching navigation wiring.
 */
@Composable
fun LegacyFragmentHost(
    fragmentTag: String,
    arguments: android.os.Bundle? = null,
    fragmentFactory: () -> Fragment,
) {
    val context = LocalContext.current
    val activity = context as? FragmentActivity ?: error("LegacyFragmentHost requires a FragmentActivity")

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            androidx.fragment.app.FragmentContainerView(ctx).apply {
                id = android.view.View.generateViewId()
            }
        },
        update = { container ->
            val existing = activity.supportFragmentManager.findFragmentByTag(fragmentTag)
            if (existing == null) {
                val fragment = fragmentFactory().apply {
                    if (arguments != null) this.arguments = arguments
                }
                activity.supportFragmentManager.commitNow {
                    replace(container.id, fragment, fragmentTag)
                }
            }
        },
    )
}
