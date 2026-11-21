package com.vkpdeveloper.ftw.onboarding

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.glass.glassPress
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import androidx.compose.foundation.layout.Arrangement

/**
 * A Glass style capsule button: swells on press and lights up a little.
 * [prominent] gives it a brighter tint, for the one main action on a screen.
 */
@Composable
internal fun GlassCapsuleButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 56.dp,
    prominent: Boolean = false,
    leading: @Composable RowScope.() -> Unit = {},
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val ink = FtwTheme.colors.primary
    val tint = when {
        pressed -> ink.copy(alpha = if (prominent) 0.26f else 0.16f)
        prominent -> ink.copy(alpha = 0.16f)
        else -> Color.Unspecified
    }
    Box(
        modifier
            .glassPress(source)
            .height(height)
            .glass(cornerRadius = height / 2, tint = tint)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            leading()
            FtwText(text = label, style = FtwTheme.typography.textSmallBold)
        }
    }
}

/** Glass take on PopupButtons: Not now and the action as two capsules. */
@Composable
internal fun GlassCapsuleButtons(ghost: String?, solid: String, onGhost: () -> Unit, onSolid: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (ghost != null) GlassCapsuleButton(ghost, onGhost, Modifier.weight(1f), height = 52.dp)
        GlassCapsuleButton(solid, onSolid, Modifier.weight(1f), height = 52.dp, prominent = true)
    }
}
