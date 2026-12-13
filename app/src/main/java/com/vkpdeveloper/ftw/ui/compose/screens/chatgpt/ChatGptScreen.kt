package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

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
import androidx.compose.animation.core.tween
import android.content.Intent
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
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
import com.vkpdeveloper.ftw.assistant.AssistantHandoff
import com.vkpdeveloper.ftw.chatgpt.canReadLine
import com.vkpdeveloper.ftw.ui.compose.screens.settings.FtwChip
import com.vkpdeveloper.ftw.ui.compose.screens.settings.GhostButton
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
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.rememberUpdatedState
import com.vkpdeveloper.ftw.chatgpt.memory.MemorySuggestion
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.text.style.TextDecoration
import com.vkpdeveloper.ftw.ai.WebSearch
import com.vkpdeveloper.ftw.helper.openUrl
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
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.chatgpt.BlockedCapabilityUi
import com.vkpdeveloper.ftw.chatgpt.attachments.ChatAttachments
import com.vkpdeveloper.ftw.onboarding.CapabilityEnabler
import com.vkpdeveloper.ftw.onboarding.PermissionStatus
import com.vkpdeveloper.ftw.onboarding.PermissionStatus.Capability
import com.vkpdeveloper.ftw.chatgpt.voice.Dictation
import com.vkpdeveloper.ftw.chatgpt.voice.VoiceText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.vkpdeveloper.ftw.chatgpt.ChatGptAccountState
import com.vkpdeveloper.ftw.chatgpt.ChatGptMessageUi
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersona
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersonaPreset
import com.vkpdeveloper.ftw.chatgpt.ChatGptResponsePhase
import com.vkpdeveloper.ftw.chatgpt.ChatGptUiState
import com.vkpdeveloper.ftw.chatgpt.MeetYourBotStage
import com.vkpdeveloper.ftw.chatgpt.PendingAttachmentUi
import com.vkpdeveloper.ftw.chatgpt.lowUsageLabel
import com.vkpdeveloper.ftw.helper.hapticAlert
import com.vkpdeveloper.ftw.helper.hapticConfirm
import com.vkpdeveloper.ftw.helper.hapticTick
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetAction
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableLongStateOf
import com.vkpdeveloper.ftw.chatgpt.composerBackLabel
import com.vkpdeveloper.ftw.chatgpt.history.ChatHistoryMeta
import com.vkpdeveloper.ftw.ui.compose.screens.settings.GroupLabel
import com.vkpdeveloper.ftw.ui.compose.screens.settings.subStyle
import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.glass.glassPress
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass


@Composable
fun ChatGptScreen(
    state: ChatGptUiState,
    onBack: () -> Unit,
    onConnect: () -> Unit,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
    onApproveTool: () -> Unit,
    onDenyTool: () -> Unit,
    onNewChat: () -> Unit,
    onKeepBotName: () -> Unit,
    onSelectPersona: (ChatGptPersonaPreset) -> Unit,
    onSkipMeetYourBotStep: () -> Unit,
    onRetry: () -> Unit,
    onContinue: () -> Unit = {},
    onAnswerMemory: (Boolean) -> Unit = {},
    // Back from granting an access, the chat checks if a blocked step can run now (C04).
    onRecheckBlocked: () -> Unit = {},
    onRenameChat: (String) -> Unit,
    onStarterSelected: (String) -> Unit,
    // Asks again for the latest answer (the redo icon under it).
    onRegenerate: () -> Unit = {},
    onDeleteChat: () -> Unit = {},
    // "All chats" in the title menu and on an empty chat; hidden when null.
    onOpenHistory: (() -> Unit)? = null,
    // Opens a recent chat from the empty chat; recent chats are hidden when null.
    onOpenChat: ((String) -> Unit)? = null,
    horizontalPadding: Dp = 18.dp,
    // Opened by sending from search: the message that was just sent flies up
    // from the composer and the keyboard stays where it was.
    fromSearch: Boolean = false,
    // When set, an empty composer's button closes instead of sitting disabled.
    onClose: (() -> Unit)? = null,
    // Photos and files from the + in the composer; it is hidden when null.
    onAddAttachments: ((List<Uri>) -> Unit)? = null,
    onRemoveAttachment: (String) -> Unit = {},
    // Cancel while the chat waits for sign in.
    onCancelConnect: () -> Unit = {},
) {
    var renaming by remember { mutableStateOf(false) }
    var titleMenu by remember { mutableStateOf(false) }
    val canRename = state.meetYourBotStage == null && state.messages.isNotEmpty()
    val emptyChat = state.messages.isEmpty() && state.responsePhase == null && state.meetYourBotStage == null
    ChatGlassRoot {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = horizontalPadding)
            .padding(top = 12.dp, bottom = DOCK_BOTTOM_MARGIN),
    ) {
        // An empty chat is already new, so it has no new-chat button.
        ChatTopBar(
            onBack = onBack,
            trailing = if (emptyChat) null else {
                { RoundIconButton(R.drawable.ic_hi_plus, "New chat", inBar = true, onClick = onNewChat) }
            },
            centerTitle = false,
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
                FtwText(
                    text = chatHeaderTitle(
                        title = state.chatTitle,
                        meetYourBot = state.meetYourBotStage != null,
                        botName = state.persona.botName,
                    ),
                    style = FtwTheme.typography.textSmallBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(
                            enabled = canRename,
                            onClickLabel = "Chat options",
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { titleMenu = true }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (titleMenu) {
            FtwSheet(onDismiss = { titleMenu = false }, title = chatHeaderTitle(state.chatTitle)) {
                SheetAction(label = "Rename", icon = R.drawable.ic_hi_rename, onClick = {
                    titleMenu = false
                    renaming = true
                })
                SheetAction(label = "Delete chat", icon = R.drawable.ic_hi_delete, onClick = {
                    titleMenu = false
                    onDeleteChat()
                })
                onOpenHistory?.let { open ->
                    SheetAction(label = "All chats", icon = R.drawable.ic_hi_search, onClick = {
                        titleMenu = false
                        open()
                    })
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        // A chat that lost its sign-in stays on screen with a Connect line (C29).
        val keepsChat = state.messages.isNotEmpty() && state.accountState != ChatGptAccountState.DISABLED
        when (if (keepsChat) ChatGptAccountState.READY else state.accountState) {
            ChatGptAccountState.READY -> if (state.loadingChat) LoadingConversation() else Conversation(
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
                onContinue = onContinue,
                onAnswerMemory = onAnswerMemory,
                onRecheckBlocked = onRecheckBlocked,
                onConnect = onConnect,
                onStarterSelected = onStarterSelected,
                onRegenerate = onRegenerate,
                onOpenHistory = onOpenHistory,
                onOpenChat = onOpenChat,
                fromSearch = fromSearch,
                onClose = onClose,
                onAddAttachments = onAddAttachments,
                onRemoveAttachment = onRemoveAttachment,
            )

            ChatGptAccountState.DISABLED -> ChatOffState(state.persona.botName)
            ChatGptAccountState.CONNECTING -> ConnectingState(state.statusMessage ?: "Waiting for sign in", onCancelConnect)
            ChatGptAccountState.SIGNED_OUT,
            ChatGptAccountState.ERROR,
            -> SignedOutState(state.statusMessage, onConnect)
        }
    }
    }
}

/**
 * Back on the left, the title, an optional round button on the right. A
 * left title starts right after back and runs to the button, so long chat
 * titles keep most of the row.
 */
@Composable
internal fun ChatTopBar(
    onBack: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
    centerTitle: Boolean = true,
    title: @Composable () -> Unit,
) {
    val glass = isGlass
    // Glass: the whole bar floats as one capsule, back and the button inside it.
    val backSource = remember { MutableInteractionSource() }
    Box(
        modifier = if (glass) {
            Modifier.fillMaxWidth().glass(cornerRadius = 24.dp).height(48.dp).padding(horizontal = 2.dp)
        } else {
            Modifier.fillMaxWidth().height(44.dp)
        },
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .then(if (glass) Modifier.glassPress(backSource, pressedScale = 1.12f) else Modifier)
                .size(44.dp)
                .clip(CircleShape)
                .then(
                    if (glass) {
                        Modifier.clickable(backSource, indication = null, onClickLabel = "Back", role = Role.Button, onClick = onBack)
                    } else {
                        Modifier.clickable(onClickLabel = "Back", role = Role.Button, onClick = onBack)
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_hi_back),
                contentDescription = "Back",
                tint = FtwTheme.colors.primary.copy(alpha = 0.7f),
                modifier = Modifier.size(22.dp),
            )
        }
        if (centerTitle) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 56.dp),
            ) { title() }
        } else {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxWidth()
                    .padding(start = 44.dp, end = if (trailing != null) 48.dp else 0.dp),
            ) { title() }
        }
        trailing?.let {
            Box(modifier = Modifier.align(Alignment.CenterEnd).padding(end = if (glass) 2.dp else 0.dp)) { it() }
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
    // Sits inside a glass bar: in Glass it only swells, the bar is its glass.
    inBar: Boolean = false,
    onClick: () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val modifier = if (!isGlass) {
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(if (filled) FtwTheme.colors.primary else dockSurface())
            .clickable(enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onClick)
    } else {
        val surface = when {
            filled -> Modifier.glassPress(source).clip(CircleShape).background(FtwTheme.colors.primary)
            inBar -> Modifier.glassPress(source, pressedScale = 1.12f).clip(CircleShape)
            else -> Modifier.glassPress(source).glass(cornerRadius = size / 2, tint = pressedTint(source)).clip(CircleShape)
        }
        Modifier
            .size(size)
            .then(surface)
            .clickable(source, indication = null, enabled = enabled, onClickLabel = label, role = Role.Button, onClick = onClick)
    }
    Box(
        modifier = modifier,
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
                .padding(horizontal = 6.dp)
                .focusRequester(focusRequester)
                // Tapping away keeps the old title rather than committing a
                // half-typed one.
                .onFocusChanged { if (!it.isFocused) onDismiss() },
            textStyle = FtwTheme.typography.textSmallBold.copy(color = FtwTheme.colors.primary),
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

internal fun chatHeaderTitle(title: String?, meetYourBot: Boolean = false, botName: String = ChatGptPersona.DEFAULT_BOT_NAME): String =
    if (meetYourBot) "Meet $botName"
    // An empty chat has no title yet; the first message gives it one (C25).
    else title?.trim().orEmpty()

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.Conversation(
    state: ChatGptUiState,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
    onApproveTool: () -> Unit,
    onDenyTool: () -> Unit,
    onKeepBotName: () -> Unit,
    onSelectPersona: (ChatGptPersonaPreset) -> Unit,
    onSkipMeetYourBotStep: () -> Unit,
    onRetry: () -> Unit,
    onContinue: () -> Unit = {},
    onAnswerMemory: (Boolean) -> Unit = {},
    // Back from granting an access, the chat checks if a blocked step can run now (C04).
    onRecheckBlocked: () -> Unit = {},
    onConnect: () -> Unit = {},
    onStarterSelected: (String) -> Unit,
    onRegenerate: () -> Unit,
    onOpenHistory: (() -> Unit)?,
    onOpenChat: ((String) -> Unit)?,
    fromSearch: Boolean,
    onClose: (() -> Unit)?,
    onAddAttachments: ((List<Uri>) -> Unit)?,
    onRemoveAttachment: (String) -> Unit,
) {
    val rows = remember(state.messages, state.isResponding, state.pendingApproval) { chatRows(state) }
    // A chat opened with messages starts at its end instead of scrolling there.
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (rows.size - 1).coerceAtLeast(0))
    var opened by remember { mutableStateOf(false) }
    // Where the composer sits on screen, so a sent message can start there.
    var composerTop by remember { mutableFloatStateOf(0f) }
    var followLatest by remember { mutableStateOf(true) }
    var composerFocusTick by remember { mutableIntStateOf(0) }
    // Dragging back through the chat stops following new text...
    val userScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f) followLatest = false
                return Offset.Zero
            }
        }
    }
    // ...and coming to rest near the end, however it got there, starts it again.
    val nearEndPx = with(LocalDensity.current) { FOLLOW_AGAIN_WITHIN.toPx() }
    val belowEnd by remember { derivedStateOf { listState.distanceBelowEnd() } }
    LaunchedEffect(listState) {
        snapshotFlow { !listState.isScrollInProgress && belowEnd <= nearEndPx }
            .collect { atEnd -> if (atEnd) followLatest = true }
    }
    // The jump button only when there is real content to reach: at least half
    // a screen below, held for a moment so a short scroll never flashes it.
    val wantsJump by remember {
        derivedStateOf { !followLatest && belowEnd >= listState.layoutInfo.viewportSize.height / 2 }
    }
    var showJump by remember { mutableStateOf(false) }
    LaunchedEffect(wantsJump) {
        if (wantsJump) delay(JUMP_SHOW_DELAY_MS)
        showJump = wantsJump
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        // Back from granting an access: the blocked step may run now (C04).
        if (state.blockedCapability != null && !state.isResponding) onRecheckBlocked()
    }
    val context = LocalContext.current
    val sendWithHaptic = {
        if (state.canSendDraft) context.hapticTick()
        onSend()
    }
    ChatHaptics(state)
    var optionsFor by remember { mutableStateOf<ChatGptMessageUi?>(null) }
    var selecting by remember { mutableStateOf<ChatGptMessageUi?>(null) }
    val latestUserMessageId = state.messages.lastOrNull { it.role == ChatGptMessageUi.Role.USER }?.id
    // Errors, Continue and the like sit under the last message, as part of the chat.
    val notices = state.notices()
    val hasNotices = notices != null
    val visibleItemCount = rows.size + if (hasNotices) 1 else 0
    // Copy, share and redo show under the newest finished answer only.
    val lastAnswerId = state.messages.lastOrNull()
        ?.takeIf { it.role == ChatGptMessageUi.Role.ASSISTANT && it.text.isNotBlank() && !state.isResponding && state.meetYourBotStage == null }
        ?.id
    // Rows already on screen when the chat opens appear as they are; only
    // what arrives afterwards rises in, once. The list drops rows scrolled out
    // of view, so this set, not the row, remembers which ones already played.
    // From search everything is new.
    val shown = remember { if (fromSearch) HashSet() else rows.mapTo(HashSet()) { it.key } }
    // Any character anywhere changes the content height, not just a new item:
    // a streaming reply grows the item that is already last.
    val renderedTextLength = state.messages.sumOf { it.text.length }

    LaunchedEffect(latestUserMessageId) {
        if (latestUserMessageId != null) followLatest = true
    }
    LaunchedEffect(
        visibleItemCount,
        state.responsePhase,
        state.pendingApproval,
        state.statusMessage,
        state.meetYourBotStage,
        state.cutShort,
        state.memorySuggestion,
        state.blockedCapability,
        followLatest,
    ) {
        if (followLatest) listState.scrollToBottom(visibleItemCount, animate = opened)
        opened = true
    }
    // Text streaming into the last row follows without animation: restarting an
    // animated scroll on every token never lets one finish. A jump already
    // running (above) is left to land.
    LaunchedEffect(renderedTextLength) {
        if (opened && followLatest && !listState.isScrollInProgress) {
            listState.scrollToBottom(visibleItemCount, animate = false)
        }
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
            recent = if (onOpenChat != null) state.recentChats else emptyList(),
            starters = state.starters,
            botName = state.persona.botName,
            onOpenChat = { id -> onOpenChat?.invoke(id) },
            onOpenHistory = onOpenHistory,
            onStarter = { starter ->
                context.hapticTick()
                onStarterSelected(starter)
            },
            modifier = Modifier.weight(1f),
        )
        notices?.let { ChatNotices(it, onConnect, onRetry, onContinue, onAnswerMemory) }
    } else {
        // Callbacks read through state so the list below sees the same lambdas
        // every time and skips while only the draft changes.
        val currentRegenerate by rememberUpdatedState(onRegenerate)
        val currentConnect by rememberUpdatedState(onConnect)
        val currentRetry by rememberUpdatedState(onRetry)
        val currentContinue by rememberUpdatedState(onContinue)
        val currentAnswerMemory by rememberUpdatedState(onAnswerMemory)
        Box(modifier = Modifier.weight(1f)) {
            ConversationList(
                rows = rows,
                listState = listState,
                userScrollConnection = userScrollConnection,
                shown = shown,
                composerTop = remember { { composerTop } },
                lastAnswerId = lastAnswerId,
                canRegenerate = state.canRegenerate,
                notices = notices,
                onLongPress = remember { { message: ChatGptMessageUi -> optionsFor = message } },
                onRegenerate = remember(context) {
                    {
                        context.hapticTick()
                        currentRegenerate()
                    }
                },
                onConnect = remember { { currentConnect() } },
                onRetry = remember { { currentRetry() } },
                onContinue = remember { { currentContinue() } },
                onAnswerMemory = remember { { keep: Boolean -> currentAnswerMemory(keep) } },
            )
            JumpToLatest(
                visible = showJump,
                onClick = {
                    context.hapticTick()
                    followLatest = true
                },
            )
        }
    }

    optionsFor?.let { message ->
        MessageOptions(
            message = message,
            onSelectText = { selecting = message },
            onDismiss = { optionsFor = null },
        )
    }
    selecting?.let { message -> SelectTextSheet(message.text, onDismiss = { selecting = null }) }

    Spacer(Modifier.height(12.dp))
    state.pendingApproval?.let { approval ->
        ToolApproval(
            text = approval.text,
            onApprove = onApproveTool,
            onDeny = onDenyTool,
        )
        Spacer(Modifier.height(10.dp))
    }
    val is24Hour = android.text.format.DateFormat.is24HourFormat(context)
    // Small and lined up with the composer text; out of the way while typing.
    if (state.statusMessage == null && state.meetYourBotStage == null && !WindowInsets.isImeVisible) {
        lowUsageLabel(state.usageRemainingPercent, state.usageResetsAtMs, is24Hour = is24Hour)?.let { line ->
            FtwText(
                text = line,
                style = subStyle(),
                color = FtwTheme.colors.primary.copy(alpha = 0.45f),
                maxLines = 1,
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, bottom = 8.dp),
            )
        }
    }
    // A photo or file that could not be added says why, right above where it would have sat.
    state.attachmentNotice?.takeIf { state.meetYourBotStage == null }?.let { notice ->
        FtwText(
            text = notice,
            style = subStyle(),
            color = FtwTheme.colors.primary.copy(alpha = 0.6f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
        )
    }
    // Used up: the composer says when it comes back, and Send waits until then.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val blockedUntil = state.usageResetsAtMs?.takeIf { state.usageRemainingPercent == 0 && it > now }
    LaunchedEffect(blockedUntil) {
        val until = blockedUntil ?: return@LaunchedEffect
        delay((until - System.currentTimeMillis()).coerceAtLeast(0))
        now = System.currentTimeMillis()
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
                placeholder = "Rename ${state.persona.botName}",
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
            // Why it asks for an age, and where the answer goes.
            FtwText(
                text = "Optional. Helps ${state.persona.botName} pitch answers at the right level. " +
                    "Saved on this phone and sent with your chats.",
                style = subStyle(),
                color = FtwTheme.colors.primary.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 8.dp),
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
        null -> MessageComposer(
            value = state.input,
            placeholder = blockedUntil?.let { composerBackLabel(it, is24Hour = is24Hour) } ?: "Message ${state.persona.botName}",
            sendBlocked = blockedUntil != null,
            isResponding = state.isResponding,
            onValueChange = onInputChange,
            onSend = sendWithHaptic,
            onCancel = onCancel,
            onFocused = { composerFocusTick++ },
            autoFocus = fromSearch,
            onClose = onClose,
            onPlaced = { composerTop = it },
            hasDraft = state.canSendDraft,
            attachments = state.pendingAttachments,
            onAddAttachments = onAddAttachments,
            onRemoveAttachment = onRemoveAttachment,
        )
    }
}

/**
 * The messages and steps. Kept apart from the composer so typing a draft, which
 * changes the screen's state on every key, leaves the conversation untouched.
 */
@Composable
private fun ConversationList(
    rows: List<ChatRow>,
    listState: LazyListState,
    userScrollConnection: NestedScrollConnection,
    shown: MutableSet<String>,
    composerTop: () -> Float,
    lastAnswerId: String?,
    canRegenerate: Boolean,
    notices: ChatNoticesUi?,
    onLongPress: (ChatGptMessageUi) -> Unit,
    onRegenerate: () -> Unit,
    onConnect: () -> Unit,
    onRetry: () -> Unit,
    onContinue: () -> Unit,
    onAnswerMemory: (Boolean) -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(userScrollConnection),
        state = listState,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(rows, key = { it.key }) { row ->
            val isNew = remember(row.key) { row.key !in shown }
            SideEffect { shown += row.key }
            val sent = isNew && row is ChatRow.Message && row.message.role == ChatGptMessageUi.Role.USER
            Box(modifier = if (sent) Modifier.flyUpFrom(composerTop) else Modifier.riseIn(isNew)) {
                when (row) {
                    is ChatRow.Message -> Column {
                        ConversationMessage(row.message, onLongPress = onLongPress)
                        if (row.message.id == lastAnswerId) {
                            AnswerActions(
                                text = row.message.text,
                                canRegenerate = canRegenerate,
                                onRegenerate = onRegenerate,
                            )
                        }
                    }
                    is ChatRow.Work -> WorkBlock(row)
                }
            }
        }
        if (notices != null) {
            item(key = "notices") {
                ChatNotices(notices, onConnect, onRetry, onContinue, onAnswerMemory)
            }
        }
    }
}

/**
 * An empty chat is the way back in: the latest chats, then starters drawn
 * from features the user actually configured, which also hint that the
 * assistant can read the launcher's own spend, habits and screen time. Both
 * sit at the bottom, near the thumb.
 */
@Composable
private fun EmptyConversation(
    recent: List<ChatHistoryMeta>,
    starters: List<String>,
    botName: String,
    onOpenChat: (String) -> Unit,
    onOpenHistory: (() -> Unit)?,
    onStarter: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val times = remember(recent) { ChatTimes(context) }
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.BottomStart) {
        Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            if (recent.isNotEmpty()) {
                GroupLabel("Recent")
                recent.forEach { chat ->
                    EmptyChatRow(
                        text = chat.title.ifBlank { "Untitled chat" },
                        trailing = times.label(chat.updatedAt),
                        onClick = { onOpenChat(chat.id) },
                    )
                }
                onOpenHistory?.let { open ->
                    EmptyChatRow(text = "All chats", dim = true, onClick = open)
                }
            }
            if (starters.isNotEmpty()) {
                GroupLabel("Try asking")
                starters.forEach { starter -> EmptyChatRow(text = starter, onClick = { onStarter(starter) }) }
            }
            // What it can read lives in Settings; say it here too, with the way there.
            val scopesOff = remember { Prefs(context).aiScopesOff }
            FtwText(
                text = canReadLine(botName, scopesOff),
                style = subStyle(),
                color = FtwTheme.colors.primary.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 12.dp),
            )
            EmptyChatRow(
                text = "Change what it can use",
                dim = true,
                onClick = { openPonshiSettings(context, AssistantHandoff.AI_SCOPES) },
            )
        }
    }
}

@Composable
private fun EmptyChatRow(text: String, trailing: String? = null, dim: Boolean = false, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FtwText(
            text = text,
            style = rowStyle(),
            color = if (dim) dimColor() else FtwTheme.colors.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        trailing?.let {
            FtwText(
                text = it,
                style = subStyle(),
                color = FtwTheme.colors.primary.copy(alpha = 0.45f),
                maxLines = 1,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
    }
}

/**
 * What needs the user after an answer, in the chat under the last message:
 * the error with Retry, Continue, a memory to keep, a missing access, a lost
 * sign-in.
 */
@Immutable
private data class ChatNoticesUi(
    val cutShort: Boolean,
    val isResponding: Boolean,
    val statusMessage: String?,
    val blockedCapability: BlockedCapabilityUi?,
    val memorySuggestion: MemorySuggestion?,
    val accountState: ChatGptAccountState,
    val canRetry: Boolean,
)

/** Just what the notices read, or null when there are none. */
private fun ChatGptUiState.notices(): ChatNoticesUi? {
    val any = (cutShort && !isResponding && statusMessage == null) ||
        (blockedCapability != null && !isResponding) ||
        (memorySuggestion != null && !isResponding) ||
        accountState != ChatGptAccountState.READY ||
        statusMessage != null
    if (!any) return null
    return ChatNoticesUi(cutShort, isResponding, statusMessage, blockedCapability, memorySuggestion, accountState, canRetry)
}

@Composable
private fun ChatNotices(
    state: ChatNoticesUi,
    onConnect: () -> Unit,
    onRetry: () -> Unit,
    onContinue: () -> Unit,
    onAnswerMemory: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.cutShort && !state.isResponding && state.statusMessage == null) {
            NoticeRow("Answer cut short") {
                FtwChip("Continue") {
                    context.hapticTick()
                    onContinue()
                }
            }
        }
        state.blockedCapability?.takeIf { !state.isResponding }?.let { blocked -> BlockedCapabilityRow(blocked) }
        state.memorySuggestion?.takeIf { !state.isResponding }?.let { suggestion ->
            NoticeRow("Remember: ${suggestion.answer}?") {
                FtwChip("Yes") {
                    context.hapticTick()
                    onAnswerMemory(true)
                }
                FtwChip("No", dim = true) { onAnswerMemory(false) }
            }
        }
        if (state.accountState != ChatGptAccountState.READY) {
            val connecting = state.accountState == ChatGptAccountState.CONNECTING
            NoticeRow(state.statusMessage ?: if (connecting) "Waiting for sign in" else "Signed out. Connect to keep going.") {
                if (!connecting) FtwChip("Connect", onClick = onConnect)
            }
        } else state.statusMessage?.let { message ->
            NoticeRow(message) {
                // A failure that swallowed the message and offers no way forward is
                // the worst moment in the flow; retry re-sends the same message.
                if (state.canRetry) {
                    FtwChip("Retry") {
                        context.hapticTick()
                        onRetry()
                    }
                }
            }
        }
    }
}

@Composable
private fun NoticeRow(text: String, actions: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FtwText(
            text = text,
            style = rowStyle(),
            color = FtwTheme.colors.primaryTrans80,
            modifier = Modifier.weight(1f),
        )
        actions()
    }
}

/**
 * Copy, share and redo as quiet icons under the newest answer. Copy turns
 * into a tick for a moment. Redo only shows when the turn ran no tools.
 */
@Composable
private fun AnswerActions(text: String, canRegenerate: Boolean, onRegenerate: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(COPIED_MS)
            copied = false
        }
    }
    // Pulled left so the first icon lines up with the answer text.
    Row(modifier = Modifier.padding(top = 2.dp).offset(x = (-6).dp)) {
        AnswerAction(if (copied) R.drawable.ic_hi_tick else R.drawable.ic_hi_copy, if (copied) "Copied" else "Copy") {
            copyMessage(context, clipboard, markdownPlainText(text))
            copied = true
        }
        AnswerAction(R.drawable.ic_hi_share, "Share") { shareMessage(context, markdownPlainText(text)) }
        if (canRegenerate) AnswerAction(R.drawable.ic_hi_refresh, "Ask again", onClick = onRegenerate)
    }
}

@Composable
private fun AnswerAction(@DrawableRes icon: Int, label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .clickable(onClickLabel = label, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = label,
            tint = FtwTheme.colors.primary.copy(alpha = 0.5f),
            modifier = Modifier.size(18.dp),
        )
    }
}

private const val COPIED_MS = 1_500L

/**
 * A BoxScope extension rather than a plain Composable: the caller is
 * ColumnScope, so an unqualified AnimatedVisibility there resolves to the
 * Column overload and animates the wrong axis.
 */
@Composable
private fun BoxScope.JumpToLatest(visible: Boolean, onClick: () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
        enter = fadeIn(tween(JUMP_IN_MS)) + scaleIn(tween(JUMP_IN_MS), initialScale = 0.85f),
        exit = fadeOut(tween(JUMP_OUT_MS)) + scaleOut(tween(JUMP_OUT_MS), targetScale = 0.85f),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .then(if (isGlass) Modifier.glass(cornerRadius = 20.dp) else Modifier)
                .clip(CircleShape)
                .background(if (isGlass) Color.Transparent else raisedSurface())
                .clickable(onClickLabel = "Jump to latest", role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_hi_arrow_down),
                contentDescription = "Jump to latest",
                tint = FtwTheme.colors.primary.copy(alpha = 0.85f),
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private val FOLLOW_AGAIN_WITHIN = 48.dp
private const val JUMP_SHOW_DELAY_MS = 200L
private const val JUMP_IN_MS = 150
private const val JUMP_OUT_MS = 100

/** Pixels of chat below the visible end; MAX when the last row is not on screen at all. */
private fun LazyListState.distanceBelowEnd(): Int {
    val info = layoutInfo
    val last = info.visibleItemsInfo.lastOrNull() ?: return 0
    if (last.index < info.totalItemsCount - 1) return Int.MAX_VALUE
    return (last.offset + last.size - info.viewportEndOffset).coerceAtLeast(0)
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ConversationMessage(message: ChatGptMessageUi, onLongPress: (ChatGptMessageUi) -> Unit) {
    val isUser = message.role == ChatGptMessageUi.Role.USER
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    // Long-press opens Copy, Share and Select text (C08).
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
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (message.attachments.isNotEmpty()) MessageAttachments(message.attachments, USER_BUBBLE_MAX_WIDTH)
            // Only as wide as the text, up to most of the row.
            if (message.text.isNotBlank() || message.attachments.isEmpty()) {
                val bubble = if (isGlass) {
                    Modifier.glass(cornerRadius = 22.dp, tint = chatGlassTint(lighter = true)).clip(RoundedCornerShape(22.dp))
                } else {
                    Modifier.clip(RoundedCornerShape(22.dp)).background(dockSurface())
                }
                BoxWithConstraints(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                    MarkdownText(
                        markdown = message.text,
                        color = FtwTheme.colors.primary,
                        modifier = Modifier
                            .widthIn(max = maxWidth * USER_BUBBLE_MAX_WIDTH)
                            .then(bubble)
                            .then(copyOnLongPress)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }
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
            if (message.sources.isNotEmpty()) SourceLinks(message.sources, Modifier.padding(start = 4.dp, top = 8.dp))
        }
    }
}

/** The pages a web answer cited, as underlined domains that open in the browser (C06). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SourceLinks(urls: List<String>, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = modifier) {
        urls.forEach { url ->
            FtwText(
                text = WebSearch.domain(url),
                style = FtwTheme.typography.textSmall.copy(textDecoration = TextDecoration.Underline),
                alpha = 0.6f,
                maxLines = 1,
                modifier = Modifier.clickable { context.openUrl(url) },
            )
        }
    }
}

private const val USER_BUBBLE_MAX_WIDTH = 0.8f

/** Copy and Share give plain text, never the markdown source. */
@Composable
private fun MessageOptions(message: ChatGptMessageUi, onSelectText: () -> Unit, onDismiss: () -> Unit) {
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
            MarkdownText(markdown = markdown, color = FtwTheme.colors.primary, modifier = Modifier.fillMaxWidth())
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
 * message field and the circle as the mic until there is something to send,
 * then send (or stop while a reply streams). While recording the pill shows
 * the voice and the circle is Done; the words then land at the end of
 * whatever was already typed.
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
    // Typing still works, so a thought is not lost; only Send waits.
    sendBlocked: Boolean = false,
    // Something to send: words, or attachments that are ready.
    hasDraft: Boolean = value.isNotBlank(),
    attachments: List<PendingAttachmentUi> = emptyList(),
    onAddAttachments: ((List<Uri>) -> Unit)? = null,
    onRemoveAttachment: (String) -> Unit = {},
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
    val context = LocalContext.current
    // Set when a transcript lands, so the field takes focus with the cursor at its end.
    var focusAfterVoice by remember { mutableStateOf(false) }
    val dictation = rememberDictation { transcript ->
        onValueChange(VoiceText.appendTo(value, transcript))
        focusAfterVoice = true
    }
    val voicePhase = dictation?.phase
    val talking = voicePhase != null && voicePhase != Dictation.Phase.IDLE
    val glass = isGlass
    // Glass: the capsule brightens while it has focus, like iOS Messages.
    var focused by remember { mutableStateOf(false) }
    val pill = if (glass) {
        Modifier.glass(cornerRadius = DOCK_HEIGHT / 2, tint = chatGlassTint(lighter = focused)).clip(RoundedCornerShape(DOCK_HEIGHT / 2))
    } else {
        Modifier.clip(RoundedCornerShape(DOCK_HEIGHT / 2)).background(dockSurface())
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { onPlaced(it.positionInRoot().y) },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        CompositionLocalProvider(LocalTextSelectionColors provides selectionColors) {
            // Attachments sit inside the pill above the text, like the draft they belong to.
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = DOCK_HEIGHT)
                    .then(pill),
            ) {
                if (attachments.isNotEmpty()) {
                    ComposerAttachments(
                        pending = attachments,
                        onRemove = onRemoveAttachment,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                AnimatedContent(
                    targetState = talking,
                    transitionSpec = {
                        fadeIn(tween(MORPH_MS)) togetherWith fadeOut(tween(MORPH_MS / 2)) using SizeTransform(clip = false)
                    },
                    label = "composerVoice",
                ) { recording ->
                    if (recording && dictation != null) {
                        RecordingPill(dictation, onCancel = dictation::cancel)
                    } else Row(verticalAlignment = Alignment.Bottom) {
                        LaunchedEffect(focusAfterVoice) {
                            if (!focusAfterVoice) return@LaunchedEffect
                            focusAfterVoice = false
                            runCatching { focusRequester.requestFocus() }
                        }
                        if (onAddAttachments != null) {
                            Box(modifier = Modifier.padding(start = 4.dp, bottom = (DOCK_HEIGHT - 44.dp) / 2)) {
                                AttachButton(room = ChatAttachments.MAX_PER_MESSAGE - attachments.size, onAdd = onAddAttachments)
                            }
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = DOCK_HEIGHT)
                                .padding(start = if (onAddAttachments != null) 2.dp else 20.dp, end = 20.dp, top = 14.dp, bottom = 14.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            BasicTextField(
                                value = fieldValue,
                                onValueChange = { updated ->
                                    fieldValue = updated
                                    if (updated.text != value) onValueChange(updated.text)
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 144.dp)
                                    .focusRequester(focusRequester)
                                    .onFocusChanged {
                                        focused = it.isFocused
                                        if (it.isFocused) onFocused()
                                    }
                                    // Hardware keyboards keep the familiar contract: Enter
                                    // sends, Shift+Enter breaks the line.
                                    .onPreviewKeyEvent { event ->
                                        val isEnter = event.key == Key.Enter || event.key == Key.NumPadEnter
                                        if (event.type == KeyEventType.KeyDown && isEnter && !event.isShiftPressed) {
                                            if (!isResponding && !sendBlocked && hasDraft) onSend()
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
                }
            }
        }
        val prefs = remember { Prefs(context) }
        var waitingForMic by remember { mutableStateOf(false) }
        // Back from Android's microphone question: start if it was allowed.
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            if (!waitingForMic) return@LifecycleEventEffect
            waitingForMic = false
            if (PermissionStatus.isGranted(context, prefs, Capability.MICROPHONE)) dictation?.start()
        }
        val (action, enabled) = composerAction(
            voice = voicePhase,
            isResponding = isResponding,
            hasDraft = hasDraft,
            sendBlocked = sendBlocked,
            canClose = onClose != null,
        )
        CapabilityEnabler(prefs) { enable ->
            ComposerButton(action = action, enabled = enabled, glass = glass) {
                when (action) {
                    ComposerAction.STOP -> {
                        context.hapticTick()
                        onCancel()
                    }
                    ComposerAction.CLOSE -> onClose?.invoke()
                    ComposerAction.SEND -> onSend()
                    ComposerAction.MIC -> {
                        context.hapticTick()
                        if (PermissionStatus.isGranted(context, prefs, Capability.MICROPHONE)) {
                            dictation?.start()
                        } else {
                            waitingForMic = true
                            enable(Capability.MICROPHONE, "Talk instead of typing. What you say is written into the message box for you to check and send.")
                        }
                    }
                    ComposerAction.DONE -> {
                        context.hapticTick()
                        dictation?.stop()
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolApproval(text: ApprovalText, onApprove: () -> Unit, onDeny: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (isGlass) Modifier.glass(cornerRadius = 28.dp) else Modifier.clip(RoundedCornerShape(28.dp)).background(dockSurface()),
            )
            .padding(18.dp),
    ) {
        FtwText(text = "Allow this change?", style = FtwTheme.typography.textMedium)
        FtwText(text = text.action, style = rowStyle(), modifier = Modifier.padding(top = 10.dp))
        text.detail?.let { detail ->
            FtwText(text = detail, style = rowStyle(), color = dimColor(), modifier = Modifier.padding(top = 2.dp))
        }
        PopupButtons(ghost = "Don't allow", solid = "Allow", onGhost = onDeny, onSolid = onApprove)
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
        SolidButton("Connect your AI account", modifier = Modifier.widthIn(max = 280.dp), onClick = onConnect)
        FtwText(
            text = "Signs in with your ChatGPT account",
            style = subStyle(),
            color = FtwTheme.colors.primary.copy(alpha = 0.45f),
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 10.dp),
        )
    }
}

/** AI isn't fully on: the way to turn it on, right here. */
@Composable
private fun ChatOffState(botName: String) {
    val context = LocalContext.current
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        FtwText(
            text = "Chat with $botName is off",
            style = FtwTheme.typography.textMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        SolidButton("Open $botName settings", modifier = Modifier.widthIn(max = 280.dp)) {
            openPonshiSettings(context, AssistantHandoff.AI_SETTINGS)
        }
    }
}

/** Waiting for the browser sign in, with a way to stop waiting. */
@Composable
private fun ConnectingState(message: String, onCancel: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        FtwText(
            text = message,
            style = FtwTheme.typography.textMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        GhostButton("Cancel", modifier = Modifier.widthIn(max = 280.dp), onClick = onCancel)
    }
}

/**
 * A Settings page from inside the chat. MainActivity takes it like the
 * assistant bar's: home comes back and Settings opens on [page].
 */
private fun openPonshiSettings(context: Context, page: AssistantHandoff) {
    context.startActivity(AssistantHandoff.intent(context, page))
}

/**
 * A chat from history while its file is read: still, faint shapes where the
 * messages will be. Nothing moves, so nothing repaints while it waits.
 */
@Composable
private fun LoadingConversation() {
    val shape = RoundedCornerShape(16.dp)
    val color = FtwTheme.colors.primary.copy(alpha = 0.06f)
    Column(
        modifier = Modifier.fillMaxSize().padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.align(Alignment.End).fillMaxWidth(0.55f).height(44.dp).clip(shape).background(color))
        Box(Modifier.fillMaxWidth(0.9f).height(16.dp).clip(shape).background(color))
        Box(Modifier.fillMaxWidth(0.75f).height(16.dp).clip(shape).background(color))
        Box(Modifier.fillMaxWidth(0.82f).height(16.dp).clip(shape).background(color))
    }
}

/** Solid, so the pill stays readable over the messages scrolling under it. */
@Composable
private fun raisedSurface(): Color = if (isDarkInk()) Color(0xFF242424) else Color(0xFFE4E4E4)

enum class ComposerAction(@DrawableRes val icon: Int, val label: String) {
    CLOSE(R.drawable.ic_hi_close, "Close"),
    SEND(R.drawable.ic_hi_arrow_up, "Send"),
    STOP(R.drawable.ic_hi_stop, "Stop"),
    MIC(R.drawable.ic_hi_mic, "Talk"),
    DONE(R.drawable.ic_hi_tick, "Done"),
}

/**
 * The circle beside a composer, shared by search and chat. Close, mic, send,
 * done and stop are one button: the fill fades between grey and white while the old
 * icon turns away and the new one turns in, so a change of role never reads
 * as a different control.
 */
@Composable
fun ComposerButton(
    action: ComposerAction,
    enabled: Boolean = true,
    // Glass: a glass circle that swells on press; Send and Stop fill it with ink.
    glass: Boolean = false,
    onClick: () -> Unit,
) {
    // Close and the mic stay quiet grey; only something ready to act on is filled.
    val filled = enabled && action != ComposerAction.CLOSE && action != ComposerAction.MIC
    val source = remember { MutableInteractionSource() }
    val fill by animateColorAsState(
        when {
            filled -> FtwTheme.colors.primary
            glass -> Color.Transparent
            else -> dockSurface()
        },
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
    val modifier = if (glass) {
        Modifier
            .size(DOCK_HEIGHT)
            .glassPress(source)
            .glass(cornerRadius = DOCK_HEIGHT / 2, tint = pressedTint(source))
            .clip(CircleShape)
            .background(fill)
            .clickable(source, indication = null, enabled = enabled, onClickLabel = action.label, role = Role.Button, onClick = onClick)
    } else {
        Modifier
            .size(DOCK_HEIGHT)
            .clip(CircleShape)
            .background(fill)
            .clickable(enabled = enabled, onClickLabel = action.label, role = Role.Button, onClick = onClick)
    }
    Box(
        modifier = modifier,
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

/** "Needs Contacts access  Turn on": the grant the failed step was missing, one tap away (C04). */
@Composable
private fun BlockedCapabilityRow(blocked: BlockedCapabilityUi) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    // Runtime dialogs and settings pages both hand back through a resume,
    // which the conversation watches.
    CapabilityEnabler(prefs) { enable ->
        NoticeRow("Needs ${blocked.label}") {
            FtwChip("Turn on") {
                context.hapticTick()
                enable(blocked.capability, blocked.why)
            }
        }
    }
}
