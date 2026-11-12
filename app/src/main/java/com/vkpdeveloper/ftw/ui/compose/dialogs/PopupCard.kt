package com.vkpdeveloper.ftw.ui.compose.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.screens.settings.DangerColor
import com.vkpdeveloper.ftw.ui.compose.screens.settings.GhostButton
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SolidButton
import com.vkpdeveloper.ftw.ui.compose.screens.settings.dimColor
import com.vkpdeveloper.ftw.ui.compose.screens.settings.subStyle
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.sheetSurface
import androidx.compose.ui.graphics.TransformOrigin
import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.glass.glassPress
import com.vkpdeveloper.ftw.ui.compose.screens.home.isDarkInk
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import com.vkpdeveloper.ftw.ui.compose.widgets.OverlayBackdrop
import com.vkpdeveloper.ftw.ui.compose.widgets.glassPanelTint
import com.vkpdeveloper.ftw.ui.compose.widgets.glassSpringIn
import androidx.compose.ui.unit.Dp

/**
 * The app's pop-up: a dimmed backdrop with one rounded card in the middle.
 * Tapping the backdrop calls [onDismiss]; taps on the card stay on the card.
 */
@Composable
fun PopupCard(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss)
            .systemBarsPadding()
            .imePadding()
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (isGlass) {
            GlassCard(content)
            return@Box
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .background(sheetSurface())
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 18.dp),
            content = content,
        )
    }
}

/** Small dim line above a pop-up's title: "Tip 3 of 12", "Axis 4821 · 1:24 pm". */
@Composable
fun PopupMeta(text: String) {
    FtwText(text = text, style = subStyle(), color = dimColor())
}

/** Two buttons side by side; [ghost] is the quiet one on the left. */
@Composable
fun PopupButtons(
    ghost: String?,
    solid: String,
    onGhost: () -> Unit = {},
    solidEnabled: Boolean = true,
    danger: Boolean = false,
    onSolid: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val glass = isGlass
        if (ghost != null) {
            if (glass) GlassCapsuleButton(ghost, modifier = Modifier.weight(1f), onClick = onGhost)
            else GhostButton(ghost, modifier = Modifier.weight(1f), onClick = onGhost)
        }
        if (danger) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(52.dp)
                    .clip(CircleShape)
                    .background(DangerColor)
                    .clickable(role = Role.Button, onClick = onSolid),
                contentAlignment = Alignment.Center,
            ) {
                FtwText(text = solid, style = FtwTheme.typography.textSmallBold, color = Color.Black)
            }
        } else if (glass) {
            GlassCapsuleButton(solid, modifier = Modifier.weight(1f), bright = true, enabled = solidEnabled, onClick = onSolid)
        } else {
            SolidButton(solid, modifier = Modifier.weight(1f), enabled = solidEnabled, onClick = onSolid)
        }
    }
}

/** A quiet text action under the buttons ("Discard", "Don't show again"). */
@Composable
fun PopupLink(text: String, color: Color = dimColor(), onClick: () -> Unit) {
    Box(modifier = Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.Center) {
        FtwText(
            text = text,
            style = subStyle(),
            color = color,
            modifier = Modifier
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 10.dp),
        )
    }
}

/** The pop-up card in the Glass style: a glass card that springs up from the middle. */
@Composable
private fun GlassCard(content: @Composable ColumnScope.() -> Unit) {
    OverlayBackdrop(ownWindow = false) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .glassSpringIn(origin = TransformOrigin.Center, from = 0.9f)
                .glass(cornerRadius = 28.dp, tint = glassPanelTint())
                .clip(RoundedCornerShape(28.dp))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {})
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 18.dp),
            content = content,
        )
    }
}

/** Fill of a resting glass control; [bright] is the main one, a clearer, lighter lens. */
@Composable
internal fun glassControlTint(bright: Boolean): Color = when {
    bright && isDarkInk() -> Color.White.copy(alpha = 0.24f)
    bright -> Color.White.copy(alpha = 0.92f)
    isDarkInk() -> Color.White.copy(alpha = 0.1f)
    else -> Color.White.copy(alpha = 0.45f)
}

/** A glass capsule button that swells while pressed. [bright] marks the main action. */
@Composable
internal fun GlassCapsuleButton(
    text: String,
    modifier: Modifier = Modifier,
    bright: Boolean = false,
    enabled: Boolean = true,
    height: Dp = 52.dp,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .glassPress(source)
            .glass(cornerRadius = height, tint = glassControlTint(bright && enabled))
            .clip(CircleShape)
            .clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        FtwText(
            text = text,
            style = FtwTheme.typography.textSmallBold,
            color = if (enabled) FtwTheme.colors.primary else FtwTheme.colors.primary.copy(alpha = 0.35f),
        )
    }
}
