package com.vkpdeveloper.ftw.ui.compose.screens.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.helper.rememberAnimationsOff
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.delay

/** How long a one-line moment stays before it fades. */
private const val LINE_SHOWN_MS = 5_000L

/** "Focus" on the Tasks view: starts deep mode from where the day's work is. */
@Composable
fun FocusPill(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val ink = FtwTheme.colors.primary
    // 48dp to tap; the outline inside stays as small as a habit pill.
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .clickable(onClickLabel = "Start deep mode", role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        FtwText(
            text = "Focus",
            style = FtwTheme.typography.textSmallBold.let { it.copy(fontSize = it.fontSize * 0.85f) },
            color = ink.copy(alpha = 0.85f),
            maxLines = 1,
            modifier = Modifier
                .border(1.5.dp, ink.copy(alpha = 0.28f), CircleShape)
                .padding(horizontal = 15.dp, vertical = 9.dp),
        )
    }
}

/**
 * One quiet line, such as this week's focus total, that shows for five
 * seconds and fades. TalkBack reads it once as it appears. With animations
 * removed it appears and goes without fading. [onGone] runs once it has gone.
 */
@Composable
fun FadingLine(text: String, onGone: () -> Unit, modifier: Modifier = Modifier) {
    val still = rememberAnimationsOff()
    val gone by rememberUpdatedState(onGone)
    val fade = remember(text) { Animatable(0f) }
    LaunchedEffect(text) {
        if (still) fade.snapTo(1f) else fade.animateTo(1f, tween(400))
        delay(LINE_SHOWN_MS)
        if (still) fade.snapTo(0f) else fade.animateTo(0f, tween(900))
        gone()
    }
    FtwText(
        text = text,
        style = FtwTheme.typography.textSmall.let { it.copy(fontSize = it.fontSize * 0.85f) },
        alpha = 0.6f,
        maxLines = 1,
        modifier = modifier
            .graphicsLayer { alpha = fade.value }
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}
