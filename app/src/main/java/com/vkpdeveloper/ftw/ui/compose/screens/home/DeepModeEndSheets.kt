package com.vkpdeveloper.ftw.ui.compose.screens.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.helper.DeepModeTime
import com.vkpdeveloper.ftw.helper.DeepModeTimeUp
import com.vkpdeveloper.ftw.helper.FocusWeek
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Ends a focus session: early while [deepEndSheet] asks to, or once its time is up. */
@Composable
internal fun DeepModeEndSheets(
    prefs: Prefs,
    coroutineScope: CoroutineScope,
    deepModeActive: Boolean,
    deepModeTick: Int,
    deepModeTimeUp: DeepModeTimeUp?,
    deepEndSheet: Boolean,
    onCloseEndSheet: () -> Unit,
    deepNoteDraft: () -> String,
    onNoteDraftChange: (String) -> Unit,
    onFocusNote: (String?) -> Unit,
) {
    val context = LocalContext.current
    fun deepModeSaved(minutes: Int?) {
        onNoteDraftChange("")
        FtwToast.show(
            context,
            if (minutes != null && minutes > 0) ToastMessage(text = "Saved ", bold = "$minutes min of deep work")
            else ToastMessage(text = "Session saved"),
        )
        if (minutes != null && minutes > 0) {
            coroutineScope.launch {
                onFocusNote(FocusWeek.line(runCatching { DeepModeManager.minutesThisWeek(context) }.getOrDefault(0)))
            }
        }
    }

    if (deepEndSheet && deepModeActive) {
        val endsAt = remember(deepModeTick) { DeepModeManager.endsAt(context) ?: 0L }
        val early = DeepModeTime.minutesLeft(endsAt, System.currentTimeMillis())
        DeepModeEndSheet(
            title = "End $early min early?",
            goal = prefs.deepModeGoal,
            note = deepNoteDraft(),
            onNoteChange = onNoteDraftChange,
            // Keeping on is the easy tap; ending early is the quiet one.
            ghost = "End",
            solid = "Keep going",
            onGhost = {
                onCloseEndSheet()
                deepModeSaved(DeepModeManager.endNow(context, deepNoteDraft()))
            },
            onSolid = onCloseEndSheet,
            onDismiss = onCloseEndSheet,
        )
    } else if (deepModeTimeUp != null && !deepModeActive) {
        DeepModeEndSheet(
            title = "Time's up",
            goal = deepModeTimeUp.goal,
            note = deepNoteDraft(),
            onNoteChange = onNoteDraftChange,
            ghost = "10 more minutes",
            solid = "Finish",
            onGhost = { DeepModeManager.extend(context) },
            onSolid = { deepModeSaved(DeepModeManager.finishTimeUp(context, deepNoteDraft())) },
            // The session is saved already; closing finishes it and keeps any note.
            onDismiss = { deepModeSaved(DeepModeManager.finishTimeUp(context, deepNoteDraft())) },
        )
    }
}
