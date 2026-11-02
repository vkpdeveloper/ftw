package com.vkpdeveloper.ftw.ui.compose.dialogs

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.screens.settings.rowStyle
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/**
 * State for the once-a-day launcher tip dialog. The host composable owns
 * `currentIndex` so the user can step through tips with "Next" while the
 * dialog stays open.
 */
@Immutable
data class TipDialogState(
    val title: String,
    val body: String,
    /** 1-based position of the currently displayed tip. */
    val position: Int,
    val total: Int,
    val onNext: () -> Unit,
    val onClose: () -> Unit,
    val onDontShowAgain: () -> Unit,
)

/** One tip at a time in the app's pop-up card. "Next tip" steps through without closing. */
@Composable
fun TipDialog(state: TipDialogState) {
    PopupCard(onDismiss = state.onClose) {
        PopupMeta("Tip ${state.position} of ${state.total}")
        FtwText(
            text = state.title,
            style = FtwTheme.typography.textMedium,
            modifier = Modifier.padding(top = 4.dp),
        )
        FtwText(
            text = state.body,
            style = rowStyle(),
            color = FtwTheme.colors.primary.copy(alpha = 0.7f),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        PopupButtons(ghost = "Next tip", solid = "Done", onGhost = state.onNext, onSolid = state.onClose)
        PopupLink("Don't show again", onClick = state.onDontShowAgain)
    }
}
