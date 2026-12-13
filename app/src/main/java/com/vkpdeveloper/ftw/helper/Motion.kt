package com.vkpdeveloper.ftw.helper

import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/** True when the phone's "Remove animations" is on, so moving things should stand still. */
fun Context.animationsOff(): Boolean = runCatching {
    Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
}.getOrDefault(false)

/** [animationsOff], read once for the screen. */
@Composable
fun rememberAnimationsOff(): Boolean {
    val context = LocalContext.current
    return remember(context) { context.animationsOff() }
}
