package com.vkpdeveloper.ftw.ui.compose.screens.home


import androidx.annotation.DrawableRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.ui.compose.screens.fadingEdge
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/** Vertical padding around each app name; with [FtwTypography.appName] it
 * spaces rows about 60dp apart. */
val APP_ROW_PADDING = 14.dp

/**
 * A scrolling list of app names, used by Library and Notifications. Short
 * lists sit centred (or at the bottom, following the home setting) the same
 * way Essentials does, so switching views doesn't make the names jump around.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppNameList(
    apps: List<AppModel>,
    horizontalAlignment: Alignment.Horizontal,
    textAlign: TextAlign,
    bottomAligned: Boolean,
    topInset: Dp,
    bottomInset: Dp,
    onOpen: (AppModel) -> Unit,
    onLongPress: (AppModel) -> Unit,
    onPullDownAtTop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val pullThresholdPx = with(LocalDensity.current) { PULL_DOWN_THRESHOLD.toPx() }
    val pullDown = rememberUpdatedState(onPullDownAtTop)
    val pullConnection = remember(listState, pullThresholdPx) {
        PullDownAtTop(listState::canScrollBackward, pullThresholdPx) { pullDown.value() }
    }
    // No stretch overscroll: it soaks up a pull at the top after the first
    // frame, so the pull would never reach the shade.
    CompositionLocalProvider(LocalOverscrollConfiguration provides null) {
        LazyColumn(
            state = listState,
            modifier = modifier
                .fillMaxSize()
                .padding(top = topInset, bottom = bottomInset)
                .nestedScroll(pullConnection)
                .fadingEdge(),
            contentPadding = PaddingValues(vertical = 24.dp),
            verticalArrangement = if (bottomAligned) Arrangement.Bottom else Arrangement.Center,
            horizontalAlignment = horizontalAlignment,
        ) {
            items(apps, key = { "${it.appPackage}|${it.activityClassName}|${it.user}" }) { app ->
                FtwText(
                    text = app.appLabel,
                    glow = true,
                    style = FtwTheme.typography.appName,
                    textAlign = textAlign,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .animateItem()
                        .padding(horizontal = 20.dp)
                        .combinedClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onOpen(app) },
                            onLongClick = { onLongPress(app) },
                        )
                        .padding(vertical = APP_ROW_PADDING),
                )
            }
        }
    }
}

private val PULL_DOWN_THRESHOLD = 48.dp

/**
 * Fires once when a drag that began with the list already at its top keeps
 * pulling down. A drag that scrolls up to the top and carries on does not
 * count, so reaching the top of a long list never drops the shade by itself.
 */
private class PullDownAtTop(
    private val canScrollBackward: () -> Boolean,
    private val thresholdPx: Float,
    private val onPull: () -> Unit,
) : NestedScrollConnection {
    private var dragging = false
    private var startedAtTop = false
    private var pulled = 0f

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput && !dragging) {
            dragging = true
            startedAtTop = !canScrollBackward()
            pulled = 0f
        }
        return Offset.Zero
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (source == NestedScrollSource.UserInput && startedAtTop && available.y > 0f) {
            pulled += available.y
            if (pulled >= thresholdPx) {
                startedAtTop = false
                onPull()
            }
        }
        return Offset.Zero
    }

    override suspend fun onPreFling(available: Velocity): Velocity {
        dragging = false
        return Velocity.Zero
    }
}

/** Centred icon, one line and an optional action, for the empty views. */
@Composable
fun HomeEmptyState(
    @DrawableRes icon: Int,
    title: String,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: () -> Unit = {},
    actionModifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            tint = FtwTheme.colors.primary.copy(alpha = 0.7f),
            modifier = Modifier.size(32.dp),
        )
        Spacer(Modifier.height(16.dp))
        FtwText(
            text = title,
            glow = true,
            style = FtwTheme.typography.textMedium,
            textAlign = TextAlign.Center,
        )
        if (action != null) {
            Spacer(Modifier.height(20.dp))
            val press = remember { MutableInteractionSource() }
            Box(
                modifier = actionModifier
                    .homePress(press)
                    .homeSurface()
                    .clickable(interactionSource = press, indication = homeIndication(), onClick = onAction)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                FtwText(text = action, style = FtwTheme.typography.textSmallBold)
            }
        }
    }
}

/** Small dot hung before an Essentials name whose app has a notification waiting. */
@Composable
fun NotificationDot(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(6.dp)
            .clip(CircleShape)
            .background(FtwTheme.colors.primary.copy(alpha = 0.85f)),
    )
}
