package com.vkpdeveloper.ftw.ui.compose.screens.home

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.MainViewModel
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.analytics.Analytics
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Constants
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.expandNotificationDrawer
import com.vkpdeveloper.ftw.helper.getUserHandleFromString
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.links.LinkOpener
import com.vkpdeveloper.ftw.links.SavedLink
import com.vkpdeveloper.ftw.shortcuts.PinnedShortcuts
import com.vkpdeveloper.ftw.ui.compose.gesture.FtwGestures
import com.vkpdeveloper.ftw.ui.compose.gesture.GestureLabels
import com.vkpdeveloper.ftw.ui.compose.gesture.ftwGestures
import com.vkpdeveloper.ftw.ui.compose.screens.HomeUiState
import com.vkpdeveloper.ftw.ui.compose.screens.fadeAlpha
import com.vkpdeveloper.ftw.ui.compose.screens.padBottom
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/** The app names on home, and the same list while it is being edited. */
@Composable
internal fun BoxScope.HomeEssentials(
    ui: HomeUiState,
    prefs: Prefs,
    viewModel: MainViewModel,
    essentials: List<EssentialApp>,
    savedLinks: List<SavedLink>,
    notified: State<Map<String, Long>>,
    editingHome: Boolean,
    dockTop: Dp,
    nowPlayingRoom: State<Dp>,
    appsAlpha: State<Float>,
    homeContentAlpha: State<Float>,
    bottomAlignment: Boolean,
    horizontalAlignment: Alignment.Horizontal,
    textAlign: TextAlign,
) {
    val context = LocalContext.current
    if (essentials.isEmpty()) {
        HomeEmptyState(
            icon = R.drawable.ic_hi_essentials,
            title = "Nothing on Home yet",
            action = "Find apps",
            onAction = { ui.pickingApps = true },
            actionModifier = Modifier.onGloballyPositioned { ui.findAppsBounds = it.boundsInRoot() },
            modifier = Modifier
                .align(Alignment.Center)
                .fadeAlpha { appsAlpha.value * homeContentAlpha.value },
        )
    } else {
        ReorderableColumn(
            items = essentials,
            keyOf = { it.pkg to it.user },
            editing = editingHome,
            onReorder = { order ->
                Essentials.reorder(prefs, order)
                viewModel.refreshHome(false)
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp)
                .padding(top = 112.dp, bottom = dockTop + 48.dp)
                .padBottom { nowPlayingRoom.value }
                .fadeAlpha { appsAlpha.value * homeContentAlpha.value },
            verticalArrangement = if (bottomAlignment) Arrangement.Bottom else Arrangement.Center,
            horizontalAlignment = horizontalAlignment,
            // The pill drawn while editing takes 6dp of the gap above and below each name.
            rowSpacing = APP_ROW_PADDING - 6.dp,
            header = {
                if (editingHome) {
                    FtwText(
                        text = "Drag to reorder",
                        style = FtwTheme.typography.textSmall,
                        alpha = 0.55f,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
            },
            footer = {
                if (editingHome && essentials.size < Essentials.MAX) {
                    val addPress = remember { MutableInteractionSource() }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .padding(vertical = APP_ROW_PADDING - 6.dp)
                            .homePress(addPress)
                            .homeSurface()
                            .clickable(interactionSource = addPress, indication = homeIndication(), role = Role.Button) { ui.pickingApps = true }
                            .padding(horizontal = 18.dp, vertical = 12.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_hi_plus),
                            contentDescription = null,
                            tint = FtwTheme.colors.primary.copy(alpha = 0.7f),
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        FtwText(text = "Add app", style = FtwTheme.typography.textSmallBold)
                    }
                }
            },
        ) { app, index, rowModifier ->
            Box(
                modifier = rowModifier
                    .then(
                        if (index == 0) Modifier.onGloballyPositioned { ui.firstNameBounds = it.boundsInRoot() }
                        else Modifier,
                    )
                    .then(if (editingHome) Modifier else Modifier.ftwGestures(
                        FtwGestures(
                            onClick = {
                                val link = app.linkId?.let { id -> savedLinks.firstOrNull { it.id == id } }
                                Analytics.use(
                                    context,
                                    when {
                                        link != null -> Analytics.Feature.LINK
                                        app.isShortcut -> Analytics.Feature.PINNED_SHORTCUT
                                        else -> Analytics.Feature.APP_OPEN
                                    },
                                    Analytics.Source.HOME,
                                )
                                when {
                                    link != null -> LinkOpener.open(context, link)
                                    app.isShortcut -> PinnedShortcuts.find(app.pkg, app.user)
                                        ?.let { PinnedShortcuts.open(context, it) }
                                        ?: context.showToast("Couldn't open ${app.label}")
                                    else -> homeAppClicked(context, viewModel, prefs, app.slot)
                                }
                            },
                            onLongClick = {
                                val link = app.linkId?.let { id -> savedLinks.firstOrNull { it.id == id } }
                                val shortcut = if (app.isShortcut) PinnedShortcuts.find(app.pkg, app.user) else null
                                if (link != null) {
                                    ui.linkSheet = link
                                } else if (shortcut != null) {
                                    ui.shortcutSheet = shortcut
                                } else if (app.isShortcut) {
                                    context.showToast("Make CalmOS your home app first")
                                } else {
                                    ui.sheetTarget = AppSheetTarget(
                                        app = AppModel(
                                            app.label,
                                            null,
                                            app.pkg,
                                            app.className,
                                            false,
                                            getUserHandleFromString(context, app.user),
                                        ),
                                        essentialSlot = app.slot,
                                        fromEssentials = true,
                                    )
                                }
                            },
                            onSwipeDown = { expandNotificationDrawer(context) },
                            labels = GestureLabels(click = "Open", longClick = "Options"),
                        )
                    ))
                    .padding(horizontal = 18.dp, vertical = 6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FtwText(
                        text = app.label,
                        glow = true,
                        style = FtwTheme.typography.appName,
                        textAlign = textAlign,
                    )
                    if (editingHome) {
                        Icon(
                            painter = painterResource(R.drawable.ic_hi_close),
                            contentDescription = "Remove ${app.label}",
                            tint = FtwTheme.colors.primary.copy(alpha = 0.6f),
                            // 48dp to touch around the same 18dp mark, about as far from the name as before.
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable(role = Role.Button) {
                                    Essentials.remove(prefs, app.slot)
                                    viewModel.refreshHome(false)
                                }
                                .padding(15.dp)
                                .size(18.dp),
                        )
                    }
                }
                // Hangs left of the name, out in the row's 18dp side padding
                // with an 8dp gap, so the name stays lined up with the rows
                // that have no dot. Alignment alone would put it on the first letter.
                if (!editingHome) {
                    NotifiedDot(app.pkg, notified, Modifier.align(Alignment.CenterStart).offset(x = (-14).dp))
                }
            }
        }
    }
}

/** [NotificationDot] while [pkg] has a notification waiting. Recomposes only when that changes. */
@Composable
private fun NotifiedDot(pkg: String, notified: State<Map<String, Long>>, modifier: Modifier) {
    val waiting by remember(pkg, notified) { derivedStateOf { pkg in notified.value } }
    if (waiting) NotificationDot(modifier)
}

private fun homeAppClicked(ctx: Context, viewModel: MainViewModel, prefs: Prefs, location: Int) {
    val name = prefs.getAppName(location)
    if (name.isEmpty()) {
        ctx.showToast(ctx.getString(R.string.long_press_to_select_app))
        return
    }
    viewModel.selectedApp(
        AppModel(
            name,
            null,
            prefs.getAppPackage(location),
            prefs.getAppActivityClassName(location),
            false,
            getUserHandleFromString(ctx, prefs.getAppUser(location)),
        ),
        Constants.FLAG_LAUNCH_APP,
    )
}
