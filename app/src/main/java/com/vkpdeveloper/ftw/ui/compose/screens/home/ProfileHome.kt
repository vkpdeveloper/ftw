package com.vkpdeveloper.ftw.ui.compose.screens.home

import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.helper.hapticTick
import com.vkpdeveloper.ftw.profiles.Profile
import com.vkpdeveloper.ftw.profiles.ProfileAuto
import com.vkpdeveloper.ftw.profiles.ProfileStore
import com.vkpdeveloper.ftw.tasks.TaskItem
import com.vkpdeveloper.ftw.tasks.TasksRepository
import com.vkpdeveloper.ftw.ui.compose.screens.settings.OptionLine
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.delay

/** Dock views this profile shows. Essentials and Settings are always there; Widgets only while its Labs switch is on. */
fun Profile.dockViews(widgets: Boolean): List<HomeView> = HomeView.entries.filter { view ->
    when (view) {
        HomeView.NOTIFICATIONS -> Profile.VIEW_NOTIFICATIONS in views
        HomeView.TASKS -> Profile.VIEW_TASKS in views
        HomeView.WIDGETS -> widgets
        else -> true
    }
}

/** Today's open tasks of every other profile, labelled by profile name, in list order. */
suspend fun otherProfileTasks(context: Context, repo: TasksRepository): List<Pair<String, List<TaskItem>>> {
    val byOwner = runCatching { repo.otherProfilesToday() }.getOrDefault(emptyMap())
    if (byOwner.isEmpty()) return emptyList()
    return ProfileStore.snapshot(context).profiles.mapNotNull { profile ->
        val owner = profile.id.takeIf { !profile.isPersonal }
        byOwner[owner]?.let { profile.name to it }
    }
}

/** The profile [step] places away from the active one, wrapping around. */
fun ProfileStore.Snapshot.neighbour(step: Int): Profile {
    val index = profiles.indexOfFirst { it.id == activeId }.coerceAtLeast(0)
    return profiles[Math.floorMod(index + step, profiles.size)]
}

/**
 * Profile bits drawn over home: the name that shows for a moment after a
 * switch, and the profile list opened by holding the view button or the
 * Quick Settings tile.
 */
@Composable
fun ProfileOverlays(sheetOpen: Boolean, onSheetOpenChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val switch by ProfileStore.switches.collectAsStateWithLifecycle()
    val request by ProfileAuto.openListRequests.collectAsStateWithLifecycle()

    // Only switches and requests after home first appeared count; a recreated
    // home must not replay an old one.
    var seenSwitch by rememberSaveable { mutableLongStateOf(switch?.at ?: 0L) }
    var seenRequest by rememberSaveable { mutableLongStateOf(request) }
    var name by remember { mutableStateOf("") }
    var flashing by remember { mutableStateOf(false) }

    LaunchedEffect(switch?.at) {
        val next = switch ?: return@LaunchedEffect
        if (next.at <= seenSwitch) return@LaunchedEffect
        seenSwitch = next.at
        name = ProfileStore.find(context, next.profileId)?.name ?: return@LaunchedEffect
        flashing = true
        delay(FLASH_MS)
        flashing = false
    }
    LaunchedEffect(request) {
        if (request <= seenRequest) return@LaunchedEffect
        seenRequest = request
        onSheetOpenChange(true)
    }

    AnimatedVisibility(
        visible = flashing,
        enter = fadeIn(tween(220)) +
            slideInVertically(spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow)) { -it / 2 },
        exit = fadeOut(tween(500)),
        modifier = modifier,
    ) {
        if (isGlass) {
            FtwText(
                text = name,
                style = FtwTheme.typography.appName,
                maxLines = 1,
                modifier = Modifier.homeSurface().padding(horizontal = 24.dp, vertical = 12.dp),
            )
        } else {
            FtwText(text = name, style = FtwTheme.typography.appName, maxLines = 1)
        }
    }

    if (sheetOpen) ProfileListSheet(onDismiss = { onSheetOpenChange(false) })
}

@Composable
private fun ProfileListSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val snap by ProfileStore.state.collectAsStateWithLifecycle()
    FtwSheet(onDismiss = onDismiss, title = "Profiles") {
        snap.profiles.forEach { profile ->
            OptionLine(text = profile.name, selected = profile.id == snap.activeId) {
                if (profile.id != snap.activeId) {
                    context.hapticTick()
                    ProfileAuto.switchManually(context, profile.id, com.vkpdeveloper.ftw.analytics.Analytics.Source.HOME)
                }
                onDismiss()
            }
        }
    }
}

private const val FLASH_MS = 1400L
