package com.vkpdeveloper.ftw.ui.compose.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/**
 * State for the once-a-day launcher tip dialog. The host composable owns
 * `currentIndex` so the user can step through tips with "Next" while the
 * dialog stays open.
 */
@Immutable
data class TipDialogState(
    val title: String,
    val body: String,
    /** 1-based position of the currently displayed tip. */
    val position: Int,
    val total: Int,
    val onNext: () -> Unit,
    val onClose: () -> Unit,
    val onDontShowAgain: () -> Unit,
)

/**
 * Full-screen modal showing one tip at a time. Visually mirrors
 * [MessageDialog] but exposes three actions: "Don't show again" (mute the
 * feature), "Next" (advance through the tip catalogue without dismissing),
 * and a close icon / explicit Close button.
 */
@Composable
fun TipDialog(state: TipDialogState) {
    // Block all clicks behind the scrim so taps can't reach the home screen.
    val backdropInteraction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.dialogShade)
            .clickable(
                interactionSource = backdropInteraction,
                indication = null,
                onClick = {},
            )
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(elevation = 8.dp, shape = RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(FtwTheme.colors.primaryInverse)
                .padding(start = 24.dp, end = 16.dp, top = 24.dp, bottom = 20.dp),
        ) {
            // Header: tip title + close icon
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FtwText(
                    text = state.title,
                    style = FtwTheme.typography.textLarge,
                    color = FtwTheme.colors.primary,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = state.onClose) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = "Close",
                        modifier = Modifier.alpha(0.5f),
                        tint = FtwTheme.colors.primary,
                    )
                }
            }

            // Counter line: "Tip 3 / 12"
            FtwText(
                text = "Tip ${state.position} / ${state.total}",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primary,
                alpha = 0.5f,
            )

            Spacer(modifier = Modifier.height(16.dp))
            FtwText(
                text = state.body,
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primary,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(modifier = Modifier.height(24.dp))

            // Footer: "Don't show again" on the left, Next + Close on the right.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable(onClick = state.onDontShowAgain)
                        .padding(8.dp),
                ) {
                    FtwText(
                        text = "Don't show again",
                        style = FtwTheme.typography.textSmall,
                        color = FtwTheme.colors.primary,
                        alpha = 0.55f,
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable(onClick = state.onNext)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    FtwText(
                        text = "Next",
                        style = FtwTheme.typography.textSmallBold.copy(fontSize = 18.sp),
                        color = FtwTheme.colors.primary,
                    )
                }

                Spacer(modifier = Modifier.width(4.dp))

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable(onClick = state.onClose)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    FtwText(
                        text = "Close",
                        style = FtwTheme.typography.textSmallBold.copy(fontSize = 18.sp),
                        color = FtwTheme.colors.primary,
                    )
                }
            }
        }
    }
}
