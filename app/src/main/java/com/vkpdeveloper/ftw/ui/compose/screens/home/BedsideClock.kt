package com.vkpdeveloper.ftw.ui.compose.screens.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vkpdeveloper.ftw.ui.compose.screens.CountUpClock
import com.vkpdeveloper.ftw.ui.compose.screens.HomeUiState
import com.vkpdeveloper.ftw.ui.compose.screens.fadeAlpha
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/** The clock over home while the phone stands on its side on a charger. */
@Composable
internal fun BoxScope.BedsideClock(
    ui: HomeUiState,
    dockActive: Boolean,
    dockFaceShown: Boolean,
    dockAlpha: State<Float>,
    dockClockRotation: Float,
) {
    // Dock mode overlay: transparent so the wallpaper shows through; the
    // home content underneath fades out via homeContentAlpha. Dimmed and
    // stacked (time + date/battery) so it reads as an ambient nightstand
    // clock. Stays composed through the fade (dockAlpha > 0f); only blocks
    // gestures once fully docked so a fading-out dock can't eat home taps.
    if (dockFaceShown) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (dockActive) Modifier.bedsideClockTouches { ui.dockHideOffered = true } else Modifier
                )
                .fadeAlpha { dockAlpha.value * DOCK_FACE_ALPHA },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.rotate(dockClockRotation),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CountUpClock(
                    time = ui.timeText,
                    style = FtwTheme.typography.timeText.copy(fontSize = DOCK_CLOCK_FONT_SIZE),
                )
                FtwText(
                    text = ui.dockSubtitle,
                    glow = true,
                    style = FtwTheme.typography.dateText,
                    alpha = DOCK_SUBTITLE_ALPHA,
                    modifier = Modifier.padding(top = 8.dp),
                )
                // Turns the right way up with the clock, so it reads beside it.
                BedsideHideCapsule(
                    visible = ui.dockHideOffered && dockActive,
                    onHide = {
                        ui.dockHideOffered = false
                        ui.dockSessionDisabled = true
                    },
                    onTimeout = { ui.dockHideOffered = false },
                    modifier = Modifier.padding(top = 24.dp),
                )
            }
        }
    }

    // Session-disable dot: a small circular tap target at the top of the
    // dock face. Tapping it opts out of dock mode for this charging
    // session only (until the charger is unplugged and replugged). Only
    // tappable while fully docked.
    if (dockActive) {
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 6.dp)
                .size(48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button) { ui.dockSessionDisabled = true }
                .semantics { contentDescription = "Hide clock until unplugged" },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.35f)),
            )
        }
    }
}

private val DOCK_CLOCK_FONT_SIZE = 120.sp
/** The docked face sits dimmed so it reads as an ambient nightstand clock. */
private const val DOCK_FACE_ALPHA = 0.7f
private const val DOCK_SUBTITLE_ALPHA = 0.55f
