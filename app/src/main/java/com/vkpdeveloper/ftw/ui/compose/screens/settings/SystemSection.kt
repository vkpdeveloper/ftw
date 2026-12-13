package com.vkpdeveloper.ftw.ui.compose.screens.settings

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.finance.MoneyLogDirectoryPickerActivity
import com.vkpdeveloper.ftw.habits.HabitsRepository
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.storage.FtwRoot
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupButtons
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import kotlinx.coroutines.launch

/** What the Advanced page asks before it runs. */
private enum class AdvancedConfirm { RELOAD, REBUILD }

/**
 * Settings > Advanced (the pane is still SYSTEM): the storage folder and the
 * two repair tools. Each tool asks first, since both re-read files and
 * replace what the app holds.
 */
@Composable
fun AdvancedPage(
    applyLoadedLock: (loaded: AppConfig?, then: () -> Unit) -> Unit,
    onBack: () -> Unit,
    onRebuildMoney: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var customRoot by remember { mutableStateOf(FtwRoot.isCustom(context)) }
    // The picker is a translucent proxy activity, so this page never sees
    // ON_RESUME. Read the root again when the picker finishes.
    val rootPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        customRoot = FtwRoot.isCustom(context)
    }
    var confirm by remember { mutableStateOf<AdvancedConfirm?>(null) }

    SettingsPage(title = "Advanced", onBack = onBack) {
        SettingsCard(label = "Files") {
            NavRow(
                "Storage folder",
                value = if (customRoot) "Your folder" else "Inside the app",
                subtitle = "Where config, habits and money files live",
            ) {
                rootPicker.launch(Intent(context, MoneyLogDirectoryPickerActivity::class.java))
            }
            ActionRow("Reload settings file", "Reload", subtitle = "Files win over what's in the app") {
                confirm = AdvancedConfirm.RELOAD
            }
            ActionRow("Rebuild money history", "Rebuild", subtitle = "Reads every money file again") {
                confirm = AdvancedConfirm.REBUILD
            }
        }
    }

    when (confirm) {
        AdvancedConfirm.RELOAD -> FtwSheet(onDismiss = { confirm = null }, title = "Reload settings file?") {
            SheetText("This reads config.json and your habits file again. What they hold replaces what's in the app.")
            PopupButtons(ghost = "Cancel", solid = "Reload", onGhost = { confirm = null }) {
                confirm = null
                scope.launch {
                    val loaded = AppConfigStore.refresh(context)
                    val ok = HabitsRepository(context).importFromDisk()
                    context.showToast(if (ok) "Loaded from files" else "Loaded from files. No habits file found, so habit check-ins were not imported.")
                    applyLoadedLock(loaded) { (context as? Activity)?.recreate() }
                }
            }
        }
        AdvancedConfirm.REBUILD -> FtwSheet(onDismiss = { confirm = null }, title = "Rebuild money history?") {
            SheetText("This re-reads every file and can take a minute.")
            PopupButtons(ghost = "Cancel", solid = "Rebuild", onGhost = { confirm = null }) {
                confirm = null
                onRebuildMoney()
                context.showToast("Rebuilding")
            }
        }
        null -> Unit
    }
}
