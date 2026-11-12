package com.vkpdeveloper.ftw.ui.compose.dialogs

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.AppConfigStore
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.CurrencyController
import com.vkpdeveloper.ftw.finance.MoneyLogRepository
import com.vkpdeveloper.ftw.finance.PendingMoneyTransaction
import com.vkpdeveloper.ftw.finance.accountLabel
import com.vkpdeveloper.ftw.finance.amountInputText
import com.vkpdeveloper.ftw.finance.isDayEndCheck
import com.vkpdeveloper.ftw.finance.metaLine
import com.vkpdeveloper.ftw.finance.whenLabel
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.assistant.DockHandoff
import com.vkpdeveloper.ftw.ui.compose.screens.home.HomeView
import com.vkpdeveloper.ftw.ui.compose.screens.settings.Chevron
import com.vkpdeveloper.ftw.ui.compose.screens.settings.DangerColor
import com.vkpdeveloper.ftw.ui.compose.screens.settings.EditValueSheet
import com.vkpdeveloper.ftw.ui.compose.screens.settings.FtwChip
import com.vkpdeveloper.ftw.ui.compose.screens.settings.GhostButton
import com.vkpdeveloper.ftw.ui.compose.screens.settings.NavRow
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsCard
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsItem
import com.vkpdeveloper.ftw.ui.compose.screens.settings.bigNumberStyle
import com.vkpdeveloper.ftw.ui.compose.screens.settings.cardColor
import com.vkpdeveloper.ftw.ui.compose.screens.settings.dimColor
import com.vkpdeveloper.ftw.ui.compose.screens.settings.rowStyle
import com.vkpdeveloper.ftw.ui.compose.screens.settings.subStyle
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwToast
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastMessage
import androidx.compose.foundation.interaction.MutableInteractionSource
import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.glass.glassPress
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pops up the waiting spends one at a time. Later, Back or a tap outside
 * leaves a spend in Notifications; [onEmpty] runs once nothing is left to show.
 */
@Composable
fun SpendQueue(onEmpty: () -> Unit, onCardShown: (Boolean) -> Unit = {}) {
    val context = LocalContext.current
    val repo = remember { MoneyLogRepository(context.applicationContext) }
    val version by MoneyLogRepository.changes.collectAsState()
    val current = remember(version) { repo.firstPending() }
    LaunchedEffect(current == null) {
        onCardShown(current != null)
        if (current != null) return@LaunchedEffect
        // Stay up while "Saved to Food · Undo" shows; an undo brings the card back.
        // The toast is posted just after the spend leaves the queue, so give it a beat.
        delay(400)
        FtwToast.current.first { it == null }
        delay(500)
        if (repo.firstPending() == null) onEmpty()
    }
    current?.let { pending ->
        key(pending.id) {
            PopupCard(onDismiss = { leaveForLater(context, pending) }) {
                SpendCard(pending, onLater = { leaveForLater(context, pending) })
            }
        }
    }
}

/** Leaves the showing spend for later, for hosts that catch Back themselves. */
fun leaveFirstSpendForLater(context: Context) {
    MoneyLogRepository(context.applicationContext).firstPending()?.let { leaveForLater(context, it) }
}

/** Parks [pending] in Notifications and says so, or the card just seems to vanish. */
private fun leaveForLater(context: Context, pending: PendingMoneyTransaction) {
    val app = context.applicationContext
    MoneyLogRepository(app).leaveForLater(pending)
    FtwToast.show(app, ToastMessage("Saved for later in ", "Notifications", action = "View", onAction = {
        DockHandoff.openHome(app, HomeView.NOTIFICATIONS)
    }))
}

/** Everything the user can change about a spend before saving it. */
@Stable
private class SpendDraft(val pending: PendingMoneyTransaction) {
    var amount by mutableStateOf(
        if (pending.isDayEndCheck) TextFieldValue("") else pending.amountInputText().let { TextFieldValue(it, TextRange(it.length)) },
    )
    var categories by mutableStateOf(AppConfig.DEFAULT_CATEGORIES)
    var category by mutableStateOf<String?>(null)
    var account by mutableStateOf(pending.accountId)
    var note by mutableStateOf("")
    var confirmDiscard by mutableStateOf(false)
}

@Composable
private fun rememberSpendDraft(pending: PendingMoneyTransaction): SpendDraft {
    val context = LocalContext.current
    val draft = remember(pending.id) { SpendDraft(pending) }
    LaunchedEffect(pending.id) {
        val loaded = AppConfigStore.loadCategories(context).ifEmpty { AppConfig.DEFAULT_CATEGORIES }
        val mapped = AppConfigStore.loadMerchantCategory(context, pending.merchant)
        draft.categories = loaded
        draft.category = suggestedCategory(loaded, mapped, pending.merchant)
    }
    return draft
}

/**
 * The category to start a spend on, or null when there is no real guess:
 * a pre-filled first chip made an unknown shop look already sorted.
 * A typed-in spend's "merchant" is the word typed after the amount, often a category.
 */
internal fun suggestedCategory(categories: List<String>, mapped: String?, merchant: String): String? =
    mapped?.takeIf { it in categories }
        ?: categories.firstOrNull { it.equals(merchant.trim(), ignoreCase = true) }

/** Saves the draft. [amountOverride] is the day-end check's "Nothing" (0). */
private suspend fun SpendDraft.save(context: Context, amountOverride: Double? = null): Boolean {
    val amount = amountOverride ?: amount.text.trim().ifEmpty { if (pending.isDayEndCheck) "0" else "" }.toDoubleOrNull()
    if (amount == null || (amount <= 0.0 && !pending.isDayEndCheck)) {
        context.showToast("Check the amount")
        return false
    }
    if (account.isBlank()) {
        context.showToast("Add the bank account")
        return false
    }
    // "Nothing" on the day-end check saves no money, so any category will do.
    val chosen = category
        ?: if (amount == 0.0) categories.lastOrNull { it.equals("Other", ignoreCase = true) } ?: categories.first() else null
    if (chosen == null) {
        context.showToast("Pick a category")
        return false
    }
    // Saving removes the spend, which takes this card (and its scope) off screen.
    // Finish regardless, or the category memory and the toast are lost.
    return withContext(NonCancellable) { finishSave(context, amount, chosen) }
}

private suspend fun SpendDraft.finishSave(context: Context, amount: Double, chosen: String): Boolean {
    val result = withContext(Dispatchers.IO) {
        MoneyLogRepository(context.applicationContext).finalizePending(pending, amount, chosen, account.trim(), note.trim())
    }
    result.onFailure { context.showToast(it.message ?: "Could not save the spend") }
    if (result.isSuccess && !pending.isDayEndCheck && pending.source != "manual" && pending.merchant.isNotBlank()) {
        // Next payment to this shop starts on the same category.
        AppConfigStore.saveMerchantCategory(context, pending.merchant, chosen)
    }
    if (result.isSuccess && amount > 0.0) {
        val app = context.applicationContext
        FtwToast.show(app, ToastMessage("Saved to ", chosen, action = "Undo", onAction = {
            undoScope.launch {
                MoneyLogRepository(app).undoFinalize(pending).onFailure { app.showToast(it.message ?: "Could not undo") }
            }
        }))
    }
    return result.isSuccess
}

/** Outlives the pop-up, which is gone by the time Undo is tapped. */
private val undoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** Where the money went, when the spend came from the bank. */
private fun PendingMoneyTransaction.place(): String =
    if (source == "manual" || isDayEndCheck) "" else merchant.trim()

private fun money(context: Context, amount: Double): String =
    CurrencyController.format(Prefs(context), amount, decimals = if (amount % 1.0 == 0.0) 0 else 2)

/** "₹250 at Swiggy" with the amount editable in place; [fieldModifier] goes on the amount. */
@Composable
private fun SpendHeadline(draft: SpendDraft, fieldModifier: Modifier = Modifier) {
    val context = LocalContext.current
    val style = bigNumberStyle()
    val symbol = remember { CurrencyController.symbolFor(Prefs(context)) }
    if (draft.pending.isDayEndCheck) {
        FtwText(
            text = "Anything you didn't log today?",
            style = FtwTheme.typography.textMedium,
            modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
        )
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
        FtwText(text = symbol, style = style, color = FtwTheme.colors.primary, modifier = Modifier.padding(end = 4.dp))
        BasicTextField(
            value = draft.amount,
            onValueChange = { value -> draft.amount = value.copy(text = value.text.filter { it.isDigit() || it == '.' }) },
            singleLine = true,
            textStyle = style.copy(color = FtwTheme.colors.primary),
            cursorBrush = SolidColor(FtwTheme.colors.primary),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = fieldModifier.width(IntrinsicSize.Min).widthIn(min = 20.dp),
            decorationBox = { inner ->
                Box {
                    if (draft.amount.text.isEmpty()) FtwText(text = "0", style = style, color = dimColor())
                    inner()
                }
            },
        )
        val place = draft.pending.place()
        if (place.isNotEmpty()) {
            FtwText(
                text = " at $place",
                style = style.copy(fontWeight = FtwTheme.typography.textMedium.fontWeight),
                color = dimColor(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The categories as chips; the chosen (or suggested) one is filled. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CategoryChips(draft: SpendDraft, onPick: (String) -> Unit = { draft.category = it }) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val glass = isGlass
        draft.categories.forEach { category ->
            if (glass) GlassTile(category, selected = category == draft.category) { onPick(category) }
            else FtwChip(category, selected = category == draft.category) { onPick(category) }
        }
    }
}

@Composable
private fun NoteField(draft: SpendDraft, modifier: Modifier = Modifier) {
    val style = rowStyle().copy(color = FtwTheme.colors.primary)
    BasicTextField(
        value = draft.note,
        onValueChange = { draft.note = it },
        singleLine = true,
        textStyle = style,
        cursorBrush = SolidColor(FtwTheme.colors.primary),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(cardColor())
            .padding(horizontal = 16.dp, vertical = 15.dp),
        decorationBox = { inner ->
            Box {
                if (draft.note.isEmpty()) FtwText(text = "Add a note", style = style, color = dimColor())
                inner()
            }
        },
    )
}

/** Asked before a discard, because a discarded spend never comes back. */
@Composable
private fun DiscardQuestion(draft: SpendDraft, onDiscarded: () -> Unit) {
    val context = LocalContext.current
    val place = draft.pending.place()
    val amount = money(context, draft.pending.detectedAmount)
    FtwText(
        text = if (place.isEmpty()) "Discard $amount?" else "Discard $amount at $place?",
        style = FtwTheme.typography.textMedium,
    )
    Spacer(Modifier.height(6.dp))
    FtwText(text = "It won't show up again.", style = rowStyle(), color = dimColor())
    PopupButtons(ghost = "Keep", solid = "Discard", danger = true, onGhost = { draft.confirmDiscard = false }) {
        MoneyLogRepository(context.applicationContext).discardPending(draft.pending)
        onDiscarded()
    }
}

/** A row of quiet text actions under the pop-up's button. */
@Composable
private fun PopupLinks(vararg links: Pair<String, () -> Unit>) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        links.forEach { (label, onClick) ->
            FtwText(
                text = label,
                style = subStyle(),
                color = dimColor(),
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onClick)
                    .padding(horizontal = 10.dp, vertical = 12.dp),
            )
        }
    }
}

/**
 * The spend pop-up's card: shown over any app when a payment comes in.
 * Tapping a category saves straight away; the toast after it can undo.
 */
@Composable
fun SpendCard(pending: PendingMoneyTransaction, onLater: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val draft = rememberSpendDraft(pending)
    val amountFocus = remember { FocusRequester() }
    val noteFocus = remember { FocusRequester() }
    var noteOpen by remember { mutableStateOf(false) }
    if (draft.confirmDiscard) {
        DiscardQuestion(draft, onDiscarded = {})
        return
    }
    PopupMeta(pending.metaLine())
    SpendHeadline(draft, Modifier.focusRequester(amountFocus))
    if (noteOpen) {
        NoteField(draft, Modifier.focusRequester(noteFocus))
        LaunchedEffect(Unit) { noteFocus.requestFocus() }
    }
    if (pending.isDayEndCheck) LaunchedEffect(Unit) { amountFocus.requestFocus() }
    CategoryChips(draft) { category ->
        draft.category = category
        if (pending.isDayEndCheck && (draft.amount.text.toDoubleOrNull() ?: 0.0) <= 0.0) {
            context.showToast("Type the amount first")
            amountFocus.requestFocus()
        } else {
            scope.launch { draft.save(context) }
        }
    }
    FtwText(
        text = if (pending.isDayEndCheck) "Type the amount, then tap a category" else "Tap a category to save",
        style = subStyle(),
        color = dimColor(),
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
    )
    val glass = isGlass
    if (pending.isDayEndCheck) {
        val nothingMissed = { scope.launch { draft.save(context, 0.0) }; Unit }
        if (glass) GlassCapsuleButton("Nothing missed", modifier = Modifier.padding(top = 14.dp), onClick = nothingMissed)
        else GhostButton("Nothing missed", modifier = Modifier.fillMaxWidth().padding(top = 14.dp), onClick = nothingMissed)
    } else {
        if (glass) GlassCapsuleButton("Later", modifier = Modifier.padding(top = 14.dp), onClick = onLater)
        else GhostButton("Later", modifier = Modifier.fillMaxWidth().padding(top = 14.dp), onClick = onLater)
        PopupLinks(
            "Edit amount" to { amountFocus.requestFocus() },
            "Add note" to { if (noteOpen) noteFocus.requestFocus() else noteOpen = true },
            "Discard" to { draft.confirmDiscard = true },
        )
    }
}

/** How many spends are waiting to be logged; refreshes as they change. */
@Composable
fun waitingSpendCount(): Int {
    val context = LocalContext.current
    val version by MoneyLogRepository.changes.collectAsState()
    return remember(version) { MoneyLogRepository(context.applicationContext).allPending().size }
}

/**
 * Notifications' folded row: "3 spends to log". Opens the list of waiting
 * spends, and each of those opens as a sheet. Draws nothing when none wait.
 */
@Composable
fun WaitingSpendsRow(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val repo = remember { MoneyLogRepository(context.applicationContext) }
    val version by MoneyLogRepository.changes.collectAsState()
    val spends = remember(version) { repo.allPending() }
    var listOpen by remember { mutableStateOf(false) }
    var openId by remember { mutableStateOf<String?>(null) }
    val none = spends.isEmpty()
    // Called unconditionally so its slots don't shift when spends come back.
    LaunchedEffect(none) {
        if (none) {
            listOpen = false
            openId = null
        }
    }
    if (none) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(CircleShape)
            .background(cardColor())
            .clickable(role = Role.Button) { listOpen = true }
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(FtwTheme.colors.primary))
        Spacer(Modifier.width(12.dp))
        FtwText(
            text = if (spends.size == 1) "1 spend to log" else "${spends.size} spends to log",
            style = rowStyle(),
            modifier = Modifier.weight(1f),
        )
        Chevron()
    }

    if (listOpen) {
        FtwSheet(onDismiss = { listOpen = false }, title = "To log") {
            SettingsCard {
                spends.forEach { spend ->
                    val title = if (spend.isDayEndCheck) "Day-end check" else {
                        listOf(money(context, spend.detectedAmount), spend.merchant.trim()).filter { it.isNotEmpty() }.joinToString(" · ")
                    }
                    val sub = listOf(spend.accountLabel(), spend.whenLabel()).filter { it.isNotEmpty() }.joinToString(" · ")
                    SettingsItem(title = title, subtitle = sub, onClick = { openId = spend.id }) { Chevron() }
                }
            }
        }
    }
    spends.firstOrNull { it.id == openId }?.let { spend ->
        key(spend.id) { SpendSheet(spend, onClose = { openId = null }) }
    }
}

/** A waiting spend opened from Notifications: the pop-up's fields, with account and note as rows. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SpendSheet(pending: PendingMoneyTransaction, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val draft = rememberSpendDraft(pending)
    var editing by remember { mutableStateOf<String?>(null) }
    FtwSheet(onDismiss = onClose) {
        Indented {
            if (draft.confirmDiscard) {
                DiscardQuestion(draft, onDiscarded = onClose)
                return@Indented
            }
            PopupMeta(pending.metaLine())
            SpendHeadline(draft)
            CategoryChips(draft)
        }
        if (!draft.confirmDiscard) SettingsCard {
            if (!pending.isDayEndCheck && pending.source != "manual") {
                NavRow("Account", value = pending.accountLabel().ifBlank { draft.account }) { editing = "account" }
            }
            NavRow("Note", value = draft.note.ifBlank { "Add" }) { editing = "note" }
        }
        if (!draft.confirmDiscard) {
            Indented {
                if (pending.isDayEndCheck) {
                    PopupButtons(ghost = "Nothing", solid = "Save", onGhost = {
                        scope.launch { if (draft.save(context, 0.0)) onClose() }
                    }) { scope.launch { if (draft.save(context)) onClose() } }
                } else {
                    PopupButtons(ghost = "Later", solid = "Save", onGhost = onClose) {
                        scope.launch { if (draft.save(context)) onClose() }
                    }
                    PopupLink("Discard", color = DangerColor) { draft.confirmDiscard = true }
                }
            }
        }
    }
    when (editing) {
        "account" -> EditValueSheet(
            title = "Account",
            initial = draft.account,
            onDismiss = { editing = null },
            onSave = { draft.account = it; editing = null },
        )
        "note" -> EditValueSheet(
            title = "Note",
            initial = draft.note,
            hint = "Add a note",
            onDismiss = { editing = null },
            onSave = { draft.note = it; editing = null },
        )
    }
}

/** Lines the sheet's own content up with its title. */
@Composable
private fun Indented(content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.Column(modifier = Modifier.padding(horizontal = 4.dp)) { content() }
}

/** A category in the Glass style: a glass tile that swells while pressed; the picked one is brighter. */
@Composable
private fun GlassTile(label: String, selected: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .glassPress(source, pressedScale = 1.08f)
            .glass(cornerRadius = 18.dp, lensDepth = 10.dp, tint = glassControlTint(bright = selected))
            .clip(RoundedCornerShape(18.dp))
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 13.dp),
        contentAlignment = Alignment.Center,
    ) {
        FtwText(text = label, style = rowStyle(), maxLines = 1)
    }
}
