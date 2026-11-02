package com.vkpdeveloper.ftw.ui.compose.screens.home

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/** The three surfaces of the home screen. */
enum class HomeView(@DrawableRes val icon: Int, val label: String) {
    ESSENTIALS(R.drawable.ic_hi_essentials, "Essentials"),
    NOTIFICATIONS(R.drawable.ic_hi_notifications, "Notifications"),
    LIBRARY(R.drawable.ic_hi_library, "Library"),
    SETTINGS(R.drawable.ic_hi_settings, "Settings"),
}

val DOCK_HEIGHT = 52.dp
val DOCK_BOTTOM_MARGIN = 12.dp

/** Pill and button fill. */
@Composable
internal fun dockSurface(): Color =
    if (isDarkInk()) Color.White.copy(alpha = 0.11f) else Color.Black.copy(alpha = 0.07f)

@Composable
private fun dockSelected(): Color =
    if (isDarkInk()) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.09f)

@Composable
internal fun isDarkInk(): Boolean = FtwTheme.colors.primaryInverse == Color.Black

private val DOCK_GAP = 10.dp
private val DOCK_SIDE_PADDING = 20.dp

/**
 * Bottom bar of the home screen. Collapsed, it is a search pill plus a round
 * button showing the current view. Tapping that button morphs the two: the
 * search pill shrinks into a circle and the button stretches into a pill
 * holding every view.
 */
@Composable
fun HomeDock(
    current: HomeView,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (HomeView) -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 0 = search pill + view circle, 1 = search circle + switcher pill.
    val progress by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow),
        label = "homeDockMorph",
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = DOCK_SIDE_PADDING),
    ) {
        // The spring may overshoot; clamp so the circles never squash into ovals.
        val shape = progress.coerceIn(0f, 1f)
        val wideWidth = maxWidth - DOCK_HEIGHT - DOCK_GAP
        val switcherWidth = lerp(DOCK_HEIGHT, wideWidth, shape)
        val searchWidth = lerp(wideWidth, DOCK_HEIGHT, shape)

        Row(verticalAlignment = Alignment.CenterVertically) {
            SearchShape(
                progress = shape,
                expanded = expanded,
                onClick = { if (expanded) onExpandedChange(false) else onSearch() },
                modifier = Modifier.width(searchWidth),
            )
            Spacer(Modifier.width(DOCK_GAP))
            SwitcherShape(
                current = current,
                expanded = expanded,
                progress = shape,
                contentWidth = wideWidth,
                onExpand = { onExpandedChange(true) },
                onSelect = { onSelect(it); onExpandedChange(false) },
                modifier = Modifier.width(switcherWidth),
            )
        }
    }
}

/** Search pill when collapsed; a close button once the switcher is open. */
@Composable
private fun SearchShape(progress: Float, expanded: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .height(DOCK_HEIGHT)
            .clip(CircleShape)
            .background(dockSurface())
            .clickable(
                onClickLabel = if (expanded) "Close" else "Search apps",
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        // Laid out at its natural width so the label is clipped by the
        // shrinking shape instead of being re-wrapped every frame. The start
        // padding centres the icon once the shape is a circle.
        Row(
            modifier = Modifier
                .wrapContentWidth(align = Alignment.Start, unbounded = true)
                .padding(start = (DOCK_HEIGHT - SEARCH_ICON_SIZE) / 2),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Search turns into close: one fades and turns out as the other
            // fades and turns in.
            Box(modifier = Modifier.size(SEARCH_ICON_SIZE)) {
                Icon(
                    painter = painterResource(R.drawable.ic_hi_search),
                    contentDescription = if (expanded) null else "Search",
                    tint = FtwTheme.colors.primary.copy(alpha = 0.6f),
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            alpha = 1f - progress
                            rotationZ = 90f * progress
                        },
                )
                Icon(
                    painter = painterResource(R.drawable.ic_hi_close),
                    contentDescription = if (expanded) "Close" else null,
                    tint = FtwTheme.colors.primary.copy(alpha = 0.85f),
                    modifier = Modifier
                        .matchParentSize()
                        .graphicsLayer {
                            alpha = progress
                            rotationZ = -90f * (1f - progress)
                        },
                )
            }
            Spacer(Modifier.width(10.dp))
            FtwText(
                text = "Search apps",
                style = FtwTheme.typography.textSmall.copy(fontSize = FtwTheme.typography.textSmall.fontSize * 0.9f),
                alpha = 0.55f * (1f - progress),
                maxLines = 1,
            )
        }
    }
}

private val SEARCH_ICON_SIZE = 20.dp
private val SWITCHER_BUBBLE = 44.dp

@Composable
private fun SwitcherShape(
    current: HomeView,
    expanded: Boolean,
    progress: Float,
    contentWidth: Dp,
    onExpand: () -> Unit,
    onSelect: (HomeView) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .height(DOCK_HEIGHT)
            .clip(CircleShape)
            .background(dockSurface()),
        contentAlignment = Alignment.Center,
    ) {
        // Collapsed face: just the current view. Gone within the first third
        // so it never ghosts over the icons fading in.
        if (progress < 1f) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = (1f - progress * 3f).coerceAtLeast(0f) }
                    .then(
                        if (expanded) Modifier
                        else Modifier.clickable(onClickLabel = current.label, role = Role.Button, onClick = onExpand),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(current.icon),
                    contentDescription = current.label,
                    tint = FtwTheme.colors.primary.copy(alpha = 0.85f),
                    modifier = Modifier.size(22.dp),
                )
            }
        }
        // Open face: laid out at the full pill width and revealed by the
        // growing clip, so the icons never squash mid-animation. It fades in
        // only after the collapsed face is gone, so the two never overlap.
        if (progress > 0f) {
            Row(
                modifier = Modifier
                    .requiredWidth(contentWidth)
                    .padding(horizontal = 4.dp)
                    .graphicsLayer { alpha = ((progress * 3f - 1f) / 2f).coerceIn(0f, 1f) },
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HomeView.entries.forEach { view ->
                    SwitcherIcon(view.icon, view.label, selected = view == current, enabled = expanded, onClick = { onSelect(view) })
                }
            }
        }
    }
}

@Composable
private fun SwitcherIcon(
    @DrawableRes icon: Int,
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val selectedAlpha by animateFloatAsState(if (selected) 1f else 0f, tween(200), label = "switcherSelected")
    Box(
        modifier = Modifier
            .size(SWITCHER_BUBBLE)
            .clip(CircleShape)
            .background(dockSelected().copy(alpha = dockSelected().alpha * selectedAlpha))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                onClickLabel = label,
                role = Role.Tab,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = label,
            tint = FtwTheme.colors.primary,
            modifier = Modifier
                .size(22.dp)
                .graphicsLayer { alpha = 0.6f + 0.4f * selectedAlpha },
        )
    }
}
