package com.vkpdeveloper.ftw.ui.compose.widgets

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.glass.GlassScaffold
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass

/**
 * Root of a full-screen page hosted by MainActivity (settings and its
 * sub-pages). The activity draws edge to edge, so the page paints its own
 * solid background and keeps its content above the navigation bar and
 * keyboard. The top is left alone: these screens already carry their own top
 * spacing for the status bar.
 *
 * In the Glass style the page sits on a [GlassScaffold] instead: the
 * wallpaper shows behind it, dimmed for reading.
 */
@Composable
fun FtwPage(content: @Composable () -> Unit) {
    FtwTheme {
        if (isGlass) {
            GlassScaffold(Modifier.fillMaxSize(), reading = true) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars)),
                ) {
                    content()
                }
            }
            return@FtwTheme
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(FtwTheme.colors.primaryInverse)
                .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars)),
        ) {
            content()
        }
    }
}
