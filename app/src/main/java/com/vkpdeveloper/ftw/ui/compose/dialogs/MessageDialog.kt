package com.vkpdeveloper.ftw.ui.compose.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/**
 * Mirrors the XML messageLayout in activity_main.xml.
 * Full screen translucent overlay with a centered rounded card.
 */
@Immutable
data class MessageDialogState(
    val title: String,
    val message: String,
    val actionLabel: String,
    val onAction: () -> Unit,
    val onDismiss: () -> Unit,
)

@Composable
fun MessageDialog(state: MessageDialogState) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.dialogShade)
            // Block clicks behind
            .pointerInput(Unit) { /* swallow */ }
            .padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(elevation = 8.dp, shape = RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(FtwTheme.colors.primaryInverse)
                .padding(start = 24.dp, end = 16.dp, top = 24.dp, bottom = 24.dp),
        ) {
            // Title row with close button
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
                IconButton(onClick = state.onDismiss) {
                    Icon(
                        painter = painterResource(R.drawable.ic_close),
                        contentDescription = "Close",
                        modifier = Modifier.alpha(0.5f),
                        tint = FtwTheme.colors.primary,
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
            FtwText(
                text = state.message,
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primary,
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(modifier = Modifier.height(20.dp))
            Box(
                modifier = Modifier
                    .align(Alignment.End)
                    .clip(RoundedCornerShape(4.dp))
                    .clickable {
                        state.onAction()
                        state.onDismiss()
                    }
                    .padding(8.dp),
            ) {
                FtwText(
                    text = state.actionLabel,
                    style = FtwTheme.typography.textSmallBold.copy(fontSize = 18.sp),
                    color = FtwTheme.colors.primary,
                )
            }
        }
    }
}
