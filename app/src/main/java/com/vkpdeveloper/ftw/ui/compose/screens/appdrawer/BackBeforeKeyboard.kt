package com.vkpdeveloper.ftw.ui.compose.screens.appdrawer

import android.os.Build
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalView

/**
 * While [enabled], Back goes to [onBack] before the software keyboard sees it,
 * so one press can close the whole page instead of only hiding the keyboard.
 *
 * Back reaches the app one of two ways and the keyboard is ahead of the app's
 * handlers in both: as a key event, which is caught here before the keyboard's
 * turn; or, where the new back dispatch is on (Android 16 with targetSdk 36),
 * as a callback, where the keyboard's comes first because it registers after
 * the app's at the same priority, so this one registers as an overlay.
 *
 * Put it on the focused text field or one of its parents: key events only
 * travel the focused path.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Modifier.backBeforeKeyboard(enabled: Boolean, onBack: () -> Unit): Modifier {
    val currentOnBack by rememberUpdatedState(onBack)
    val view = LocalView.current
    DisposableEffect(view, enabled) {
        if (!enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return@DisposableEffect onDispose {}
        val dispatcher = view.findOnBackInvokedDispatcher() ?: return@DisposableEffect onDispose {}
        val callback = OnBackInvokedCallback { currentOnBack() }
        dispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
        onDispose { dispatcher.unregisterOnBackInvokedCallback(callback) }
    }
    return onInterceptKeyBeforeSoftKeyboard { event ->
        if (!enabled || event.key != Key.Back) return@onInterceptKeyBeforeSoftKeyboard false
        // Take the press as well as the release, or the keyboard still
        // tracks the press and hides itself on its own.
        if (event.type == KeyEventType.KeyUp) currentOnBack()
        true
    }
}
