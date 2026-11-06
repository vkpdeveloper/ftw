package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import androidx.compose.ui.text.style.TextDecoration
import com.vkpdeveloper.ftw.ai.QuickAi
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ui.compose.widgets.ReportAnswerSheet
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import kotlinx.coroutines.flow.first
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.tween
import android.content.Intent
import android.content.Context
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.PickVisualMediaRequest
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.width
import com.vkpdeveloper.ftw.chatgpt.MAX_CHAT_PHOTOS
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_BOTTOM_MARGIN
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_HEIGHT
import com.vkpdeveloper.ftw.ui.compose.screens.home.dockSurface
import com.vkpdeveloper.ftw.ui.compose.screens.home.isDarkInk
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.dialogs.PopupButtons
import com.vkpdeveloper.ftw.ui.compose.screens.settings.FtwChip
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SolidButton
import com.vkpdeveloper.ftw.ui.compose.screens.settings.dimColor
import com.vkpdeveloper.ftw.ui.compose.screens.settings.rowStyle
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import com.vkpdeveloper.ftw.ai.AiPermissionAsk
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import com.vkpdeveloper.ftw.onboarding.CapabilityEnabler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.chatgpt.ApprovalText
import com.vkpdeveloper.ftw.chatgpt.BlockedCapabilityUi
import com.vkpdeveloper.ftw.onboarding.CapabilityEnabler
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.vkpdeveloper.ftw.assistant.AssistantOverlayService
import com.vkpdeveloper.ftw.chatgpt.ChatGptAccountState
import com.vkpdeveloper.ftw.chatgpt.ChatGptMessageUi
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersonaPreset
import com.vkpdeveloper.ftw.chatgpt.ChatGptResponsePhase
import com.vkpdeveloper.ftw.chatgpt.ChatGptUiState
import com.vkpdeveloper.ftw.chatgpt.MeetYourBotStage
import com.vkpdeveloper.ftw.chatgpt.lowUsageLabel
import com.vkpdeveloper.ftw.helper.hapticAlert
import com.vkpdeveloper.ftw.helper.hapticConfirm
import com.vkpdeveloper.ftw.helper.hapticTick
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetAction
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.helper.openUrl
import kotlinx.coroutines.delay


@Composable
fun ChatGptScreen(
    state: ChatGptUiState,
    onBack: () -> Unit,
    onConnect: () -> Unit,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
    onApproveTool: (always: Boolean) -> Unit,
    onDenyTool: () -> Unit,
    onNewChat: () -> Unit,
    onKeepBotName: () -> Unit,
    onSelectPersona: (ChatGptPersonaPreset) -> Unit,
    onSkipMeetYourBotStep: () -> Unit,
    onRetry: () -> Unit,
    // Back from a system settings page, the chat checks if a blocked step can run now (C04).
    onRecheckBlocked: () -> Unit = {},
    onContinue: () -> Unit = {},
    onAnswerMemory: (Boolean) -> Unit = {},
    onTryAgain: () -> Unit = {},
    onEditLast: () -> Unit = {},
    onRenameChat: (String) -> Unit,
    onStarterSelected: (String) -> Unit,
    horizontalPadding: Dp = 18.dp,
    // Opened by sending from search: the message that was just sent flies up
    // from the composer and the keyboard stays where it was.
    fromSearch: Boolean = false,
    // When set, an empty composer's button closes instead of sitting disabled.
    onClose: (() -> Unit)? = null,
    onOpenHistory: (() -> Unit)? = null,
    onAttachPhotos: (List<Uri>) -> Unit = {},
    onRemovePhoto: (Int) -> Unit = {},
) {
    var renaming by remember { mutableStateOf(false) }
    var titleOptions by remember { mutableStateOf(false) }
    // A private chat is never saved, so there's nothing to rename (N16, C21).
    val canRename = state.meetYourBotStage == null && state.messages.isNotEmpty() && !state.privateChat
    val context = LocalContext.current
    LifecycleResumeEffect(Unit) {
        AssistantOverlayService.setChatOpen(context, true)
        onPauseOrDispose { AssistantOverlayService.setChatOpen(context, false) }
    }
    // A tool that needs a permission (calendar, say) asks here, at first use.
    CapabilityEnabler(remember { Prefs(context) }) { enable ->
        val ask by AiPermissionAsk.asks.collectAsState()
        LaunchedEffect(ask) { AiPermissionAsk.handTo(enable) }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = horizontalPadding)
            .padding(top = 12.dp, bottom = DOCK_BOTTOM_MARGIN),
    ) {
        ChatTopBar(
            onBack = onBack,
            trailing = { RoundIconButton(R.drawable.ic_hi_plus, "New chat", onClick = onNewChat) },
        ) {
            if (renaming) {
                ChatTitleField(
                    initial = chatHeaderTitle(state.chatTitle),
                    onCommit = { title ->
                        onRenameChat(title)
                        renaming = false
                    },
                    onDismiss = { renaming = false },
                )
            } else {
                val title = if (state.privateChat) PRIVATE_CHAT_TITLE else chatHeaderTitle(
                    title = state.chatTitle,
                    meetYourBot = state.meetYourBotStage != null,
                )
                // An untitled chat's header is the way to the list (C09).
                val listLink = title.isEmpty() && onOpenHistory != null
                FtwText(
                    text = if (listLink) "All chats" else title,
                    style = FtwTheme.typography.textSmallBold,
                    alpha = if (listLink) 0.5f else 1f,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(
                            enabled = canRename || onOpenHistory != null,
                            onClickLabel = if (listLink) "All chats" else "Chat options",
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            when {
                                listLink -> onOpenHistory?.invoke()
                                onOpenHistory == null -> renaming = true
                                else -> titleOptions = true
                            }
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(12.dp))

        // A chat that lost its sign-in stays on screen with a Connect line (C29).
        val keepsChat = state.messages.isNotEmpty() && state.accountState != ChatGptAccountState.DISABLED
        when (if (keepsChat) ChatGptAccountState.READY else state.accountState) {
            ChatGptAccountState.READY -> Conversation(
                state = state,
                onInputChange = onInputChange,
                onSend = onSend,
                onCancel = onCancel,
                onApproveTool = onApproveTool,
                onDenyTool = onDenyTool,
                onKeepBotName = onKeepBotName,
                onSelectPersona = onSelectPersona,
                onSkipMeetYourBotStep = onSkipMeetYourBotStep,
                onRetry = onRetry,
                onRecheckBlocked = onRecheckBlocked,
                onContinue = onContinue,
                onAnswerMemory = onAnswerMemory,
                onTryAgain = onTryAgain,
                onEditLast = onEditLast,
                onConnect = onConnect,
                onStarterSelected = onStarterSelected,
                fromSearch = fromSearch,
                onClose = onClose,
                onAttachPhotos = onAttachPhotos,
                onRemovePhoto = onRemovePhoto,
            )

            ChatGptAccountState.DISABLED -> CenteredState("Turn on chat in Settings > AI")
            ChatGptAccountState.CONNECTING -> CenteredState(state.statusMessage ?: "Waiting for sign in")
            ChatGptAccountState.SIGNED_OUT,
            ChatGptAccountState.ERROR,
            -> SignedOutState(state.statusMessage, onConnect)
        }
    }
    if (titleOptions && onOpenHistory != null) {
        val close = { titleOptions = false }
        val sheetTitle = if (state.privateChat) PRIVATE_CHAT_TITLE else chatHeaderTitle(state.chatTitle, state.meetYourBotStage != null)
        FtwSheet(onDismiss = close, title = sheetTitle) {
            if (state.privateChat) SheetText("Not saved to your chats. Memory is off.")
            SheetAction(label = "All chats", onClick = {
                close()
                onOpenHistory()
            })
            if (canRename) {
                SheetAction(label = "Rename", onClick = {
                    close()
                    renaming = true
                })
            }
        }
    }
}

private const val PRIVATE_CHAT_TITLE = "Private chat"

/** Back on the left, a centred title, an optional round button on the right. */
@Composable
internal fun ChatTopBar(
    onBack: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
    title: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .size(44.dp)
                .clip(CircleShape)
                .clickable(onClickLabel = "Back", role = Role.Button, onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_hi_back),
                contentDescription = "Back",
                tint = FtwTheme.colors.primary.copy(alpha = 0.7f),
                modifier = Modifier.size(22.dp),
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 56.dp),
        ) { title() }
        trailing?.let {
            Box(modifier = Modifier.align(Alignment.CenterEnd)) { it() }
        }
    }
}

@Composable
internal fun RoundIconButton(
    @DrawableRes icon: Int,
    label: String,
    size: Dp = 40.dp,
    filled: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(if (filled) FtwTheme.colors.primary else dockSurface())
            .clickable(enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = label,
            tint = if (filled) FtwTheme.colors.primaryInverse else FtwTheme.colors.primary.copy(alpha = if (enabled) 0.85f else 0.4f),
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun ChatTitleField(
    initial: String,
    onCommit: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember {
        mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length)))
    }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    val selectionColors = TextSelectionColors(
        handleColor = FtwTheme.colors.primary,
        backgroundColor = FtwTheme.colors.primaryTrans50,
    )
    CompositionLocalProvider(LocalTextSelectionColors provides selectionColors) {
        BasicTextField(
            value = value,
            onValueChange = { value = it },
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
                // Tapping away keeps the old title rather than committing a
                // half-typed one.
                .onFocusChanged { if (!it.isFocused) onDismiss() },
            textStyle = FtwTheme.typography.textSmallBold.copy(color = FtwTheme.colors.primary, textAlign = TextAlign.Center),
            cursorBrush = SolidColor(FtwTheme.colors.primary),
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(
                onDone = {
                    val cleaned = value.text.trim()
                    if (cleaned.isEmpty()) onDismiss() else onCommit(cleaned)
                },
            ),
        )
    }
}

internal fun chatHeaderTitle(title: String?, meetYourBot: Boolean = false): String =
    if (meetYourBot) "Meet your bot"
    // An empty chat has no title yet; the first message gives it one (C25).
    else title?.trim().orEmpty()

@Composable
private fun ColumnScope.Conversation(
    state: ChatGptUiState,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
    onApproveTool: (always: Boolean) -> Unit,
    onDenyTool: () -> Unit,
    onKeepBotName: () -> Unit,
    onSelectPersona: (ChatGptPersonaPreset) -> Unit,
    onSkipMeetYourBotStep: () -> Unit,
    onRetry: () -> Unit,
    // Back from a system settings page, the chat checks if a blocked step can run now (C04).
    onRecheckBlocked: () -> Unit = {},
    onContinue: () -> Unit = {},
    onAnswerMemory: (Boolean) -> Unit = {},
    onTryAgain: () -> Unit = {},
    onEditLast: () -> Unit = {},
    onConnect: () -> Unit = {},
    onStarterSelected: (String) -> Unit,
    fromSearch: Boolean,
    onClose: (() -> Unit)?,
    onAttachPhotos: (List<Uri>) -> Unit,
    onRemovePhoto: (Int) -> Unit,
) {
    val listState = rememberLazyListState()
    // Where the composer sits on screen, so a sent message can start there.
    var composerTop by remember { mutableFloatStateOf(0f) }
    var followLatest by remember { mutableStateOf(true) }
    var composerFocusTick by remember { mutableIntStateOf(0) }
    val userScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) followLatest = false
                return Offset.Zero
            }
        }
    }
    val context = LocalContext.current
    val sendWithHaptic = {
        if (state.input.isNotBlank()) context.hapticTick()
        onSend()
    }
    ChatHaptics(state)
    var optionsFor by remember { mutableStateOf<ChatGptMessageUi?>(null) }
    var reporting by remember { mutableStateOf<ChatGptMessageUi?>(null) }
    var selecting by remember { mutableStateOf<ChatGptMessageUi?>(null) }
    val latestUserMessageId = state.messages.lastOrNull { it.role == ChatGptMessageUi.Role.USER }?.id
    val rows = chatRows(state)
    val visibleItemCount = rows.size
    // Rows already on screen when the chat opens appear as they are; only
    // what arrives afterwards rises in. From search everything is new.
    val shownAtOpen = remember { if (fromSearch) HashSet() else rows.mapTo(HashSet()) { it.key } }
    // Any character anywhere changes the content height, not just a new item:
    // a streaming reply grows the item that is already last.
    val renderedTextLength = state.messages.sumOf { it.text.length }

    LaunchedEffect(latestUserMessageId) {
        if (latestUserMessageId != null) followLatest = true
    }
    LaunchedEffect(
        visibleItemCount,
        renderedTextLength,
        state.responsePhase,
        state.pendingApproval,
        state.statusMessage,
        state.meetYourBotStage,
        followLatest,
    ) {
        if (followLatest) listState.scrollToBottom(visibleItemCount)
    }
    // Tapping the composer means "I want to be at the end", and the keyboard then
    // animates the viewport shorter under us, so the bottom has to be re-taken
    // for the length of that animation rather than once.
    LaunchedEffect(composerFocusTick) {
        if (composerFocusTick == 0) return@LaunchedEffect
        followLatest = true
        repeat(IME_SETTLE_FRAMES) {
            listState.scrollToBottom(visibleItemCount, animate = false)
            delay(IME_SETTLE_STEP_MS)
        }
    }

    if (state.messages.isEmpty() && state.responsePhase == null) {
        EmptyConversation(
            starters = state.starters,
            onStarter = { starter ->
                context.hapticTick()
                onStarterSelected(starter)
            },
            modifier = Modifier.weight(1f),
        )
    } else {
        Box(modifier = Modifier.weight(1f)) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(userScrollConnection),
                state = listState,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                items(rows, key = { it.key }) { row ->
                    val isNew = row.key !in shownAtOpen
                    val sent = isNew && row is ChatRow.Message && row.message.role == ChatGptMessageUi.Role.USER
                    Box(modifier = if (sent) Modifier.flyUpFrom { composerTop } else Modifier.riseIn(isNew)) {
                        when (row) {
                            is ChatRow.Message -> ConversationMessage(row.message, onLongPress = { optionsFor = it })
                            is ChatRow.Work -> WorkBlock(row)
                        }
                    }
                }
            }
            // Once following is off there is no way back to the live end of the
            // chat except scrolling by hand, which is hopeless in a long one.
            JumpToLatest(
                visible = !followLatest,
                isStreaming = state.isResponding,
                onClick = {
                    context.hapticTick()
                    followLatest = true
                },
            )
        }
    }

    optionsFor?.let { message ->
        // Only the last turn can be answered again or taken back (C16).
        val idle = !state.isResponding && state.pendingApproval == null && state.meetYourBotStage == null
        val lastAnswer = state.messages.lastOrNull { it.role == ChatGptMessageUi.Role.ASSISTANT }
        val lastQuestion = state.messages.lastOrNull { it.role == ChatGptMessageUi.Role.USER }
        val turn = state.messages.takeLastWhile { it.role != ChatGptMessageUi.Role.USER }
        MessageOptions(
            message = message,
            onSelectText = { selecting = message },
            onReport = { reporting = message }.takeIf { message.role == ChatGptMessageUi.Role.ASSISTANT },
            // An answer to an older question can't be tried again: the last question has none yet.
            onTryAgain = onTryAgain.takeIf {
                idle && message == lastAnswer && lastQuestion != null &&
                    state.messages.indexOf(lastAnswer) > state.messages.indexOf(lastQuestion)
            },
            onEdit = onEditLast.takeIf { idle && message == lastQuestion },
            madeChanges = turn.any { it.toolStatus == ChatGptMessageUi.ToolStatus.APPROVED },
            onDismiss = { optionsFor = null },
        )
    }
    selecting?.let { message -> SelectTextSheet(message.text, onDismiss = { selecting = null }) }
    reporting?.let { answer ->
        // The question this answer replied to goes with the report.
        val question = state.messages.take(state.messages.indexOf(answer))
            .lastOrNull { it.role == ChatGptMessageUi.Role.USER }?.text.orEmpty()
        ReportAnswerSheet(AiSurface.CHAT, question, answer.text, onDone = { reporting = null })
    }

    Spacer(Modifier.height(12.dp))
    state.pendingApproval?.let { approval ->
        ToolApproval(
            text = approval.text,
            alwaysLabel = approval.trust?.let { "Always allow ${it.label.lowercase()}" },
            onApprove = onApproveTool,
            onDeny = onDenyTool,
        )
        Spacer(Modifier.height(10.dp))
    }
    if (state.cutShort && !state.isResponding && state.statusMessage == null) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FtwText(
                text = "Answer cut short",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
                modifier = Modifier.weight(1f),
            )
            FtwChip("Continue") {
                context.hapticTick()
                onContinue()
            }
        }
        Spacer(Modifier.height(8.dp))
    }
    state.blockedCapability?.let { blocked ->
        BlockedCapabilityRow(blocked, onRecheck = onRecheckBlocked)
        Spacer(Modifier.height(8.dp))
    }
    state.memorySuggestion?.takeIf { !state.isResponding }?.let { suggestion ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FtwText(
                text = "Remember: ${suggestion.answer}?",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
                modifier = Modifier.weight(1f),
            )
            FtwChip("Yes") {
                context.hapticTick()
                onAnswerMemory(true)
            }
            FtwChip("No", dim = true) { onAnswerMemory(false) }
        }
        Spacer(Modifier.height(8.dp))
    }
    if (state.accountState != ChatGptAccountState.READY) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val connecting = state.accountState == ChatGptAccountState.CONNECTING
            FtwText(
                text = state.statusMessage ?: if (connecting) "Waiting for sign in" else "Signed out. Connect to keep going.",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
                modifier = Modifier.weight(1f),
            )
            if (!connecting) FtwChip("Connect", onClick = onConnect)
        }
        Spacer(Modifier.height(8.dp))
    } else state.statusMessage?.let { message ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FtwText(
                text = message,
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
                modifier = Modifier.weight(1f),
            )
            // A failure that swallowed the message and offers no way forward is
            // the worst moment in the flow; retry re-sends the same message.
            if (state.canRetry) {
                FtwChip("Retry") {
                    context.hapticTick()
                    onRetry()
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
    if (state.statusMessage == null && state.meetYourBotStage == null) {
        val is24Hour = android.text.format.DateFormat.is24HourFormat(context)
        lowUsageLabel(state.usageRemainingPercent, state.usageResetsAtMs, is24Hour = is24Hour)?.let { line ->
            FtwText(
                text = line,
                style = FtwTheme.typography.textSmall,
                color = dimColor(),
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 8.dp),
            )
        }
    }
    when (state.meetYourBotStage) {
        MeetYourBotStage.VOICE -> {
            PersonaChoices(
                enabled = !state.isResponding,
                onSelect = onSelectPersona,
                onSkip = onSkipMeetYourBotStep,
            )
            Spacer(Modifier.height(8.dp))
            MessageComposer(
                value = state.input,
                placeholder = "Choose or describe a voice",
                isResponding = state.isResponding,
                onValueChange = onInputChange,
                onSend = sendWithHaptic,
                onCancel = onCancel,
                onFocused = { composerFocusTick++ },
                autoFocus = fromSearch,
                onClose = onClose,
                onPlaced = { composerTop = it },
            )
        }
        MeetYourBotStage.BOT_NAME -> {
            OnboardingActions(
                primary = "Keep ${state.persona.botName}" to onKeepBotName,
                secondary = "Skip setup" to onSkipMeetYourBotStep,
            )
            Spacer(Modifier.height(8.dp))
            MessageComposer(
                value = state.input,
                placeholder = "Name your bot",
                isResponding = state.isResponding,
                onValueChange = onInputChange,
                onSend = sendWithHaptic,
                onCancel = onCancel,
                onFocused = { composerFocusTick++ },
                autoFocus = fromSearch,
                onClose = onClose,
                onPlaced = { composerTop = it },
            )
        }
        MeetYourBotStage.USER_NAME -> {
            OnboardingActions(
                primary = "Skip" to onSkipMeetYourBotStep,
                secondary = null,
            )
            Spacer(Modifier.height(8.dp))
            MessageComposer(
                value = state.input,
                placeholder = "Your name",
                isResponding = state.isResponding,
                onValueChange = onInputChange,
                onSend = sendWithHaptic,
                onCancel = onCancel,
                onFocused = { composerFocusTick++ },
                autoFocus = fromSearch,
                onClose = onClose,
                onPlaced = { composerTop = it },
            )
        }
        MeetYourBotStage.USER_AGE -> {
            OnboardingActions(
                primary = "Skip" to onSkipMeetYourBotStep,
                secondary = null,
            )
            Spacer(Modifier.height(8.dp))
            MessageComposer(
                value = state.input,
                placeholder = "Birth year or age",
                isResponding = state.isResponding,
                onValueChange = onInputChange,
                onSend = sendWithHaptic,
                onCancel = onCancel,
                onFocused = { composerFocusTick++ },
                autoFocus = fromSearch,
                onClose = onClose,
                onPlaced = { composerTop = it },
            )
        }
        MeetYourBotStage.INTRO,
        MeetYourBotStage.HANDOFF,
        -> if (!state.isResponding) {
            OnboardingActions(
                primary = "Skip setup" to onSkipMeetYourBotStep,
                secondary = null,
            )
        }
        null -> {
            // The system photo picker needs no permission (C19).
            val pickPhotos = rememberLauncherForActivityResult(
                ActivityResultContracts.PickMultipleVisualMedia(MAX_CHAT_PHOTOS),
            ) { uris -> onAttachPhotos(uris) }
            MessageComposer(
                value = state.input,
                placeholder = "Message ${state.persona.botName}",
                isResponding = state.isResponding,
                onValueChange = onInputChange,
                onSend = sendWithHaptic,
                onCancel = onCancel,
                onFocused = { composerFocusTick++ },
                autoFocus = fromSearch,
                onClose = onClose,
                onPlaced = { composerTop = it },
                photos = state.photos.map { it.thumb },
                onAddPhoto = if (state.acceptsPhotos && state.photos.size < MAX_CHAT_PHOTOS) {
                    { pickPhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                } else {
                    null
                },
                onRemovePhoto = onRemovePhoto,
            )
        }
    }
}

/**
 * An empty chat otherwise gives no hint that the assistant can read the
 * launcher's own spend, habits, and screen time, so the one screen with room to
 * show it does. Starters come from features the user actually configured.
 */
@Composable
private fun EmptyConversation(
    starters: List<String>,
    onStarter: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        FtwText(
            text = "Start a conversation",
            style = FtwTheme.typography.textMedium,
            textAlign = TextAlign.Center,
        )
        if (starters.isNotEmpty()) {
            Spacer(Modifier.height(18.dp))
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                starters.forEach { starter -> FtwChip(starter) { onStarter(starter) } }
            }
        }
    }
}

/**
 * A BoxScope extension rather than a plain Composable: the caller is
 * ColumnScope, so an unqualified AnimatedVisibility there resolves to the
 * Column overload and animates the wrong axis.
 */
@Composable
private fun BoxScope.JumpToLatest(visible: Boolean, isStreaming: Boolean, onClick: () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.align(Alignment.BottomCenter),
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 },
    ) {
        FtwText(
            text = if (isStreaming) "New reply ↓" else "Jump to latest ↓",
            style = FtwTheme.typography.textSmallBold,
            color = FtwTheme.colors.primary,
            modifier = Modifier
                .padding(bottom = 6.dp)
                .clip(CircleShape)
                .background(raisedSurface())
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick,
                )
                .padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

/**
 * The two moments worth feeling: a tool starting (the assistant just went off to
 * do something on the device) and a reply finishing (the thing being waited on
 * is done). Tool *completion* is deliberately silent, since a multi-tool round
 * would otherwise buzz continuously.
 */
@Composable
private fun ChatHaptics(state: ChatGptUiState) {
    val context = LocalContext.current
    val runningToolId = state.messages
        .lastOrNull { it.toolStatus == ChatGptMessageUi.ToolStatus.RUNNING }
        ?.id
    LaunchedEffect(runningToolId) {
        if (runningToolId != null) context.hapticTick()
    }
    // The approval card is the one thing that blocks on the user, so it gets a
    // pattern they can tell apart from "something arrived".
    LaunchedEffect(state.pendingApproval) {
        if (state.pendingApproval != null) context.hapticAlert()
    }
    // Only after a turn actually ran: entering the screen already idle, or a
    // cancel that never produced text, should not buzz.
    var wasResponding by remember { mutableStateOf(false) }
    LaunchedEffect(state.isResponding) {
        if (state.isResponding) {
            wasResponding = true
        } else if (wasResponding) {
            wasResponding = false
            if (state.pendingApproval == null) context.hapticConfirm()
        }
    }
}

/**
 * Scroll so the *end* of the last item is visible, not its top. A long reply is
 * taller than the viewport, so `scrollToItem(last)` alone parks the user at the
 * start of it and looks like the chat stopped following. The large offset is
 * clamped to the real maximum scroll by the list.
 */
private suspend fun LazyListState.scrollToBottom(itemCount: Int, animate: Boolean = true) {
    if (itemCount <= 0) return
    val last = itemCount - 1
    if (animate) animateScrollToItem(last, SCROLL_TO_END_OFFSET)
    else scrollToItem(last, SCROLL_TO_END_OFFSET)
}

private const val SCROLL_TO_END_OFFSET = 100_000
private const val IME_SETTLE_FRAMES = 8
private const val IME_SETTLE_STEP_MS = 40L

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun ConversationMessage(message: ChatGptMessageUi, onLongPress: (ChatGptMessageUi) -> Unit) {
    val isUser = message.role == ChatGptMessageUi.Role.USER
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    // Long-press opens Copy, Share, Select text and, on answers, Report (C08).
    // Paragraphs are not selectable on their own, so one press never does two things.
    // A screen reader gets the message as one node, paragraphs in order, with
    // Copy and Share as actions (C24).
    val copyOnLongPress = Modifier
        .semantics(mergeDescendants = true) {
            if (message.text.isNotBlank()) {
                customActions = listOf(
                    CustomAccessibilityAction("Copy") {
                        copyMessage(context, clipboard, markdownPlainText(message.text))
                        true
                    },
                    CustomAccessibilityAction("Share") {
                        shareMessage(context, markdownPlainText(message.text))
                        true
                    },
                )
            }
        }
        .combinedClickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = { },
            onLongClickLabel = "Message options",
            onLongClick = {
                if (message.text.isNotBlank()) {
                    context.hapticTick()
                    onLongPress(message)
                }
            },
        )
    if (isUser) {
        if (message.photos.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = if (message.text.isBlank()) 0.dp else 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
            ) {
                message.photos.forEach { PhotoThumb(it, Modifier.size(96.dp)) }
            }
        }
        // Only as wide as the text, up to most of the row.
        if (message.text.isNotBlank()) BoxWithConstraints(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            MarkdownText(
                markdown = message.text,
                color = FtwTheme.colors.primary,
                modifier = Modifier
                    .widthIn(max = maxWidth * USER_BUBBLE_MAX_WIDTH)
                    .clip(RoundedCornerShape(22.dp))
                    .background(dockSurface())
                    .then(copyOnLongPress)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    } else {
        Column(modifier = Modifier.fillMaxWidth()) {
            MarkdownText(
                markdown = message.text,
                color = FtwTheme.colors.primary,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(copyOnLongPress)
                    .padding(horizontal = 4.dp),
            )
            if (message.sources.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.padding(start = 4.dp, top = 8.dp),
                ) {
                    message.sources.forEach { url ->
                        FtwText(
                            text = QuickAi.domain(url),
                            style = FtwTheme.typography.textSmall.copy(textDecoration = TextDecoration.Underline),
                            alpha = 0.6f,
                            maxLines = 1,
                            modifier = Modifier.clickable { context.openUrl(url) },
                        )
                    }
                }
            }
        }
    }
}

private const val USER_BUBBLE_MAX_WIDTH = 0.8f

/** "Needs Usage access  Turn on": the grant the failed step was missing, one tap away. */
@Composable
private fun BlockedCapabilityRow(blocked: BlockedCapabilityUi, onRecheck: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { onRecheck() }
    CapabilityEnabler(prefs) { enable ->
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FtwText(
                text = "Needs ${blocked.label}",
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
                modifier = Modifier.weight(1f),
            )
            FtwChip("Turn on") {
                context.hapticTick()
                enable(blocked.capability, blocked.why)
            }
        }
    }
}

/** Copy and Share give plain text, never the markdown source. */
@Composable
private fun MessageOptions(
    message: ChatGptMessageUi,
    onSelectText: () -> Unit,
    onReport: (() -> Unit)?,
    onDismiss: () -> Unit,
    onTryAgain: (() -> Unit)? = null,
    onEdit: (() -> Unit)? = null,
    madeChanges: Boolean = false,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val plain = remember(message.text) { markdownPlainText(message.text) }
    FtwSheet(onDismiss = onDismiss, title = plain.lineSequence().first().take(80)) {
        SheetAction(label = "Copy", onClick = {
            copyMessage(context, clipboard, plain)
            onDismiss()
        })
        SheetAction(label = "Share", onClick = {
            shareMessage(context, plain)
            onDismiss()
        })
        SheetAction(label = "Select text", onClick = {
            onDismiss()
            onSelectText()
        })
        if (onTryAgain != null) {
            SheetAction(label = "Try again", onClick = {
                onDismiss()
                onTryAgain()
            })
        }
        if (onEdit != null) {
            SheetAction(label = "Edit", onClick = {
                onDismiss()
                onEdit()
            })
        }
        // Answering again never undoes a step that was allowed.
        if (madeChanges && (onTryAgain != null || onEdit != null)) SheetText("Changes already made stay")
        if (onReport != null) {
            SheetAction(label = "Report answer", onClick = {
                onDismiss()
                onReport()
            })
        }
    }
}

private fun copyMessage(context: Context, clipboard: ClipboardManager, plain: String) {
    clipboard.setText(AnnotatedString(plain))
    context.hapticConfirm()
    // Android 13+ shows its own copy confirmation.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) context.showToast("Copied")
}

private fun shareMessage(context: Context, plain: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, plain)
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** The whole message, selectable across paragraphs. */
@Composable
private fun SelectTextSheet(markdown: String, onDismiss: () -> Unit) {
    FtwSheet(onDismiss = onDismiss, title = "Select text") {
        SelectionContainer {
            // Lines up with the sheet title above it.
            MarkdownText(
                markdown = markdown,
                color = FtwTheme.colors.primary,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonaChoices(
    enabled: Boolean,
    onSelect: (ChatGptPersonaPreset) -> Unit,
    onSkip: () -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ChatGptPersonaPreset.liveChoices.forEach { preset ->
            FtwChip(preset.label, enabled = enabled) { onSelect(preset) }
        }
        FtwChip("Skip setup", dim = true, enabled = enabled, onClick = onSkip)
    }
}

@Composable
private fun OnboardingActions(
    primary: Pair<String, () -> Unit>,
    secondary: Pair<String, () -> Unit>?,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FtwChip(primary.first, onClick = primary.second)
        secondary?.let { FtwChip(it.first, dim = true, onClick = it.second) }
    }
}

/**
 * The chat's dock: the same pill and circle as home, with the pill as the
 * message field and the circle as send (or stop while a reply streams).
 */
@Composable
private fun MessageComposer(
    value: String,
    placeholder: String,
    isResponding: Boolean,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
    onFocused: () -> Unit,
    autoFocus: Boolean,
    onClose: (() -> Unit)?,
    onPlaced: (Float) -> Unit,
    photos: List<String> = emptyList(),
    onAddPhoto: (() -> Unit)? = null,
    onRemovePhoto: (Int) -> Unit = {},
) {
    val focusRequester = remember { FocusRequester() }
    // Takes focus over from the search field in the same frame it goes away,
    // so the keyboard never drops and comes back.
    LaunchedEffect(Unit) { if (autoFocus) runCatching { focusRequester.requestFocus() } }
    var fieldValue by remember {
        mutableStateOf(TextFieldValue(value, TextRange(value.length)))
    }
    LaunchedEffect(value) {
        if (fieldValue.text != value) fieldValue = TextFieldValue(value, TextRange(value.length))
    }
    val selectionColors = TextSelectionColors(
        handleColor = FtwTheme.colors.primary,
        backgroundColor = FtwTheme.colors.primaryTrans50,
    )
    val textStyle = FtwTheme.typography.textSmall.copy(fontSize = FtwTheme.typography.textSmall.fontSize * 0.95f)

    // The photo button shows only in an empty composer (C19).
    val showPhotoButton = onAddPhoto != null && value.isEmpty()
    if (photos.isNotEmpty()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            photos.forEachIndexed { index, thumb ->
                Box {
                    PhotoThumb(thumb, Modifier.size(64.dp))
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp)
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(dockSurface())
                            .clickable(role = Role.Button, onClickLabel = "Remove photo") { onRemovePhoto(index) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_hi_close),
                            contentDescription = "Remove photo",
                            tint = FtwTheme.colors.primary,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
            }
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { onPlaced(it.positionInRoot().y) },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        CompositionLocalProvider(LocalTextSelectionColors provides selectionColors) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = DOCK_HEIGHT)
                    .clip(RoundedCornerShape(DOCK_HEIGHT / 2))
                    .background(dockSurface())
                    .padding(start = if (showPhotoButton) 8.dp else 20.dp, end = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showPhotoButton) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClickLabel = "Add a photo") { onAddPhoto?.invoke() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_hi_image),
                            contentDescription = "Add a photo",
                            tint = FtwTheme.colors.primary.copy(alpha = 0.55f),
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                }
                BasicTextField(
                    value = fieldValue,
                    onValueChange = { updated ->
                        fieldValue = updated
                        if (updated.text != value) onValueChange(updated.text)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 14.dp)
                        .heightIn(max = 144.dp)
                        .focusRequester(focusRequester)
                        .onFocusChanged { if (it.isFocused) onFocused() }
                        // Hardware keyboards keep the familiar contract: Enter
                        // sends, Shift+Enter breaks the line.
                        .onPreviewKeyEvent { event ->
                            val isEnter = event.key == Key.Enter || event.key == Key.NumPadEnter
                            if (event.type == KeyEventType.KeyDown && isEnter && !event.isShiftPressed) {
                                if (!isResponding && (value.isNotBlank() || photos.isNotEmpty())) onSend()
                                true
                            } else {
                                false
                            }
                        },
                    // Typing stays available while a reply streams: the send
                    // button is what waits, not the user's train of thought.
                    textStyle = textStyle.copy(color = FtwTheme.colors.primary),
                    cursorBrush = SolidColor(FtwTheme.colors.primary),
                    minLines = 1,
                    maxLines = 6,
                    // Enter inserts a newline; the send button sends. With
                    // ImeAction.Send a multi-line message could only be pasted.
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Default,
                    ),
                    decorationBox = { innerTextField ->
                        if (fieldValue.text.isEmpty()) {
                            FtwText(
                                text = placeholder,
                                style = textStyle,
                                color = FtwTheme.colors.primary.copy(alpha = 0.55f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        innerTextField()
                    },
                )
            }
        }
        val context = LocalContext.current
        val latestOnValueChange by rememberUpdatedState(onValueChange)
        val speech = remember { ComposerSpeech(context) { latestOnValueChange(it) } }
        DisposableEffect(speech) { onDispose { speech.stop() } }
        val canSend = value.isNotBlank() || photos.isNotEmpty()
        val action = when {
            speech.listening -> ComposerAction.LISTENING
            isResponding -> ComposerAction.STOP
            !canSend && onClose != null -> ComposerAction.CLOSE
            // The chat page's empty composer speaks instead (C17).
            !canSend -> ComposerAction.MIC
            else -> ComposerAction.SEND
        }
        ComposerButton(action = action, enabled = isResponding || canSend || action != ComposerAction.SEND) {
            when (action) {
                ComposerAction.STOP -> {
                    context.hapticTick()
                    onCancel()
                }
                ComposerAction.CLOSE -> onClose?.invoke()
                ComposerAction.SEND -> onSend()
                ComposerAction.LISTENING -> speech.stop()
                ComposerAction.MIC ->
                    if (PermissionStatus.isGranted(context, Prefs(context), PermissionStatus.Capability.MICROPHONE)) {
                        speech.start(value)
                    } else {
                        AiPermissionAsk.ask(PermissionStatus.Capability.MICROPHONE, "To type what you say into the message.")
                    }
            }
        }
    }
}

@Composable
private fun ToolApproval(text: ApprovalText, alwaysLabel: String?, onApprove: (always: Boolean) -> Unit, onDeny: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(dockSurface())
            .padding(18.dp),
    ) {
        FtwText(text = "Allow this change?", style = FtwTheme.typography.textMedium)
        FtwText(text = text.action, style = rowStyle(), modifier = Modifier.padding(top = 10.dp))
        text.detail?.let { detail ->
            FtwText(text = detail, style = rowStyle(), color = dimColor(), modifier = Modifier.padding(top = 2.dp))
        }
        PopupButtons(ghost = "Don't allow", solid = "Allow", onGhost = onDeny, onSolid = { onApprove(false) })
        alwaysLabel?.let { label ->
            FtwText(
                text = label,
                style = FtwTheme.typography.textSmall,
                color = dimColor(),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button) { onApprove(true) }
                    .padding(vertical = 12.dp),
            )
        }
    }
}

@Composable
private fun SignedOutState(
    message: String?,
    onConnect: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        FtwText(
            text = message ?: "Sign in to start a conversation",
            style = FtwTheme.typography.textMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        SolidButton("Connect ChatGPT", modifier = Modifier.widthIn(max = 280.dp), onClick = onConnect)
    }
}

@Composable
private fun CenteredState(message: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        FtwText(
            text = message,
            style = FtwTheme.typography.textMedium,
            textAlign = TextAlign.Center,
        )
    }
}

/** Solid, so the pill stays readable over the messages scrolling under it. */
@Composable
private fun raisedSurface(): Color = if (isDarkInk()) Color(0xFF242424) else Color(0xFFE4E4E4)

enum class ComposerAction(@DrawableRes val icon: Int, val label: String) {
    CLOSE(R.drawable.ic_hi_close, "Close"),
    SEND(R.drawable.ic_hi_arrow_up, "Send"),
    STOP(R.drawable.ic_hi_stop, "Stop"),
    MIC(R.drawable.ic_assistant_mic, "Speak"),
    LISTENING(R.drawable.ic_assistant_mic, "Stop listening"),
}

/**
 * The circle beside a composer, shared by search and chat. Close, send and
 * stop are one button: the fill fades between grey and white while the old
 * icon turns away and the new one turns in, so a change of role never reads
 * as a different control.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ComposerButton(
    action: ComposerAction,
    enabled: Boolean = true,
    longClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val filled = enabled && action != ComposerAction.CLOSE && action != ComposerAction.MIC
    val fill by animateColorAsState(
        if (filled) FtwTheme.colors.primary else dockSurface(),
        tween(MORPH_MS),
        label = "composerFill",
    )
    val tint by animateColorAsState(
        when {
            filled -> FtwTheme.colors.primaryInverse
            enabled -> FtwTheme.colors.primary.copy(alpha = 0.85f)
            else -> FtwTheme.colors.primary.copy(alpha = 0.4f)
        },
        tween(MORPH_MS),
        label = "composerTint",
    )
    Box(
        modifier = Modifier
            .size(DOCK_HEIGHT)
            .clip(CircleShape)
            .background(fill)
            .combinedClickable(
                enabled = enabled,
                onClickLabel = action.label,
                role = Role.Button,
                onLongClickLabel = longClickLabel,
                onLongClick = onLongClick,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = action,
            transitionSpec = {
                (fadeIn(tween(MORPH_MS)) + scaleIn(tween(MORPH_MS), initialScale = 0.6f)) togetherWith
                    (fadeOut(tween(MORPH_MS / 2)) + scaleOut(tween(MORPH_MS), targetScale = 0.6f)) using
                    SizeTransform(clip = false)
            },
            label = "composerIcon",
        ) { shown ->
            val turn by transition.animateFloat(transitionSpec = { tween(MORPH_MS) }, label = "composerTurn") {
                when (it) {
                    EnterExitState.PreEnter -> -90f
                    EnterExitState.Visible -> 0f
                    EnterExitState.PostExit -> 90f
                }
            }
            Icon(
                painter = painterResource(shown.icon),
                contentDescription = shown.label,
                tint = tint,
                modifier = Modifier
                    .size(20.dp)
                    .graphicsLayer { rotationZ = turn },
            )
        }
    }
}

private const val MORPH_MS = 220

/**
 * A just-sent message starts where the composer is and settles into its
 * place in the list. [composerTop] is read every frame, so the list scrolling
 * under it during the flight doesn't make it jump. Position is taken outside
 * the layer, so the flight itself never feeds back into it.
 */
private fun Modifier.flyUpFrom(composerTop: () -> Float): Modifier = composed {
    val progress = remember { Animatable(0f) }
    var top by remember { mutableStateOf<Float?>(null) }
    val fallback = with(LocalDensity.current) { 12.dp.toPx() }
    LaunchedEffect(Unit) {
        snapshotFlow { top }.first { it != null }
        progress.animateTo(1f, spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow))
    }
    onGloballyPositioned { top = it.positionInRoot().y }
        .graphicsLayer {
            val start = top
            if (start == null) {
                alpha = 0f
            } else {
                val from = composerTop()
                val distance = if (from > start) from - start else fallback
                translationY = (1f - progress.value) * distance
            }
        }
}

/** A `data:` image thumbnail, decoded once. */
@Composable
private fun PhotoThumb(dataUrl: String, modifier: Modifier) {
    val bitmap = remember(dataUrl) {
        runCatching {
            val bytes = android.util.Base64.decode(dataUrl.substringAfter(","), android.util.Base64.DEFAULT)
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }.getOrNull()
    }
    Box(modifier.clip(RoundedCornerShape(14.dp)).background(dockSurface())) {
        bitmap?.let {
            Image(bitmap = it, contentDescription = "Photo", contentScale = ContentScale.Crop, modifier = Modifier.matchParentSize())
        }
    }
}
