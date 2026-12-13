package com.vkpdeveloper.ftw.ui.compose.screens.home

import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import com.vkpdeveloper.ftw.ui.compose.glass.glassDark
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SolidButton
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/**
 * Every app not on home yet, as names to tick. One button then puts all the
 * ticked ones on home, so filling an empty home isn't a long-press per app.
 * [room] is how many more home can hold.
 */
@Composable
fun PickApps(apps: List<AppModel>, room: Int, onAdd: (List<AppModel>) -> Unit, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    var picked by remember { mutableStateOf(emptyList<AppModel>()) }
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val glass = isGlass
    // Glass: a dense veil over the wallpaper hides home, so the list reads on its own.
    val cover = when {
        !glass -> Color.Black
        glassDark() -> Color.Black.copy(alpha = 0.82f)
        else -> Color.White.copy(alpha = 0.85f)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(cover)
            // Nothing under the page reacts while it is up.
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = top + 20.dp, bottom = bottom + DOCK_HEIGHT + 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            item(key = "hint") {
                FtwText(
                    text = "Tap the apps you want on Home",
                    style = FtwTheme.typography.textSmall,
                    alpha = 0.55f,
                    modifier = Modifier.padding(bottom = 14.dp),
                )
            }
            items(apps, key = { "${it.appPackage}|${it.activityClassName}|${it.user}" }) { app ->
                val on = app in picked
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .padding(vertical = 5.dp)
                        .then(
                            if (glass && on) Modifier.homeSurface()
                            else Modifier.clip(CircleShape).background(if (on) dockSurface() else Color.Transparent),
                        )
                        .clickable(role = Role.Checkbox) {
                            picked = when {
                                on -> picked - app
                                picked.size >= room -> {
                                    context.showToast(if (room == 0) context.getString(R.string.home_full, Essentials.MAX) else "Home has room for $room more")
                                    picked
                                }
                                else -> picked + app
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    if (on) {
                        Icon(
                            painter = painterResource(R.drawable.ic_hi_tick),
                            contentDescription = null,
                            tint = FtwTheme.colors.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    FtwText(text = app.appLabel, style = FtwTheme.typography.appName)
                }
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .then(if (glass) Modifier else Modifier.background(Color.Black))
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            SolidButton(
                text = if (picked.isEmpty()) "Add to Home" else "Add ${picked.size} to Home",
                enabled = picked.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
                onClick = { onAdd(picked) },
            )
        }
    }
}
