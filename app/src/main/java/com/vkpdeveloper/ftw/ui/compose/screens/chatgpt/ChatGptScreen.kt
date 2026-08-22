package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.chatgpt.ChatGptAccountState
import com.vkpdeveloper.ftw.chatgpt.ChatGptMessageUi
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersonaPreset
import com.vkpdeveloper.ftw.chatgpt.ChatGptResponsePhase
import com.vkpdeveloper.ftw.chatgpt.ChatGptUiState
import com.vkpdeveloper.ftw.chatgpt.DeviceAuthUi
import com.vkpdeveloper.ftw.chatgpt.MeetYourBotStage
import com.vkpdeveloper.ftw.helper.hapticAlert
import com.vkpdeveloper.ftw.helper.hapticConfirm
import com.vkpdeveloper.ftw.helper.hapticTick
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.delay

import androidx.compose.material3.Text as M3Text

@Composable
fun ChatGptScreen(
    state: ChatGptUiState,
    onConnect: () -> Unit,
    onConnectWithDeviceCode: () -> Unit,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
    onApproveTool: () -> Unit,
    onDenyTool: () -> Unit,
    onNewChat: () -> Unit,
    onOpenVerificationLink: () -> Unit,
    onKeepBotName: () -> Unit,
    onSelectPersona: (ChatGptPersonaPreset) -> Unit,
    onSkipMeetYourBotStep: () -> Unit,
    onRetry: () -> Unit,
    onRenameChat: (String) -> Unit,
    onStarterSelected: (String) -> Unit,
) {
    var headerVisible by remember { mutableStateOf(true) }
    var renaming by remember { mutableStateOf(false) }
    val canRename = state.meetYourBotStage == null && state.messages.isNotEmpty()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Only the title collapses on scroll. "new" used to live inside the
            // same AnimatedVisibility, which removed the sole new-chat control
            // the moment you scrolled down.
            AnimatedVisibility(
                visible = headerVisible,
                modifier = Modifier.weight(4f),
                enter = slideInVertically { -it } + fadeIn(),
                exit = slideOutVertically { -it } + fadeOut(),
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
                        ),
                        style = FtwTheme.typography.textSmallBold,
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(
                                enabled = canRename,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { renaming = true },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onNewChat,
                    )
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                FtwText(
                    text = "new",
                    style = FtwTheme.typography.textSmall,
                    color = FtwTheme.colors.primaryTrans50,
                    maxLines = 1,
                )
            }
        }
        Spacer(Modifier.height(22.dp))

        when (state.accountState) {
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
                onHeaderVisibilityChange = { headerVisible = it },
                onRetry = onRetry,
                onStarterSelected = onStarterSelected,
            )

            ChatGptAccountState.DISABLED -> CenteredState("Enable AI from Settings to start a conversation")
            ChatGptAccountState.CONNECTING -> state.deviceAuth?.let { auth ->
                DeviceAuthState(auth = auth, onOpenLink = onOpenVerificationLink)
            } ?: CenteredState(state.statusMessage ?: "Waiting for sign in")
            ChatGptAccountState.SIGNED_OUT,
            ChatGptAccountState.ERROR,
            -> SignedOutState(state.statusMessage, onConnect, onConnectWithDeviceCode)
        }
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
                .padding(end = 8.dp)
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

internal fun chatHeaderTitle(title: String?, meetYourBot: Boolean = false): String =
    if (meetYourBot) "Meet your bot"
    else title?.trim()?.takeIf(String::isNotEmpty) ?: "Untitled Chat"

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
    onHeaderVisibilityChange: (Boolean) -> Unit,
    onRetry: () -> Unit,
    onStarterSelected: (String) -> Unit,
) {
    val listState = rememberLazyListState()
    var followLatest by remember { mutableStateOf(true) }
    var composerFocusTick by remember { mutableIntStateOf(0) }
    val userScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    followLatest = false
                    onHeaderVisibilityChange(available.y > 0f)
                }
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
    val latestUserMessageId = state.messages.lastOrNull { it.role == ChatGptMessageUi.Role.USER }?.id
    val visibleItemCount = state.messages.size + if (state.responsePhase != null) 1 else 0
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
        onHeaderVisibilityChange(false)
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
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(state.messages, key = { it.id }) { message ->
                    when (message.role) {
                        ChatGptMessageUi.Role.TOOL -> ToolMessage(message)
                        else -> ConversationMessage(message, state.persona.botName)
                    }
                }
                state.responsePhase?.let { phase ->
                    item(key = "response-phase") { ResponsePhase(phase, state.persona.botName) }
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

    Spacer(Modifier.height(12.dp))
    state.pendingApproval?.let { approval ->
        ToolApproval(
            title = approval.summary,
            onApprove = onApproveTool,
            onDeny = onDenyTool,
        )
        Spacer(Modifier.height(10.dp))
    }
    state.statusMessage?.let { message ->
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
                ChatAction("Retry") {
                    context.hapticTick()
                    onRetry()
                }
            }
        }
        Spacer(Modifier.height(8.dp))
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
            placeholder = "Message ${state.persona.botName}",
            isResponding = state.isResponding,
            onValueChange = onInputChange,
            onSend = sendWithHaptic,
            onCancel = onCancel,
            onFocused = { composerFocusTick++ },
        )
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
            text = "Start a Conversation",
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
                starters.forEach { starter ->
                    FtwText(
                        text = starter,
                        style = FtwTheme.typography.textSmall,
                        color = FtwTheme.colors.primaryTrans80,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(FtwTheme.colors.primaryShade)
                            .clickable { onStarter(starter) }
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                    )
                }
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
                .clip(RoundedCornerShape(999.dp))
                .background(FtwTheme.colors.primaryShade)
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

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ConversationMessage(message: ChatGptMessageUi, botName: String) {
    val isUser = message.role == ChatGptMessageUi.Role.USER
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // Text selection inside the bubble handles a partial copy; this is
            // the whole-message copy, which is what people actually reach for.
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { },
                onLongClick = {
                    if (message.text.isNotBlank()) {
                        clipboard.setText(AnnotatedString(message.text))
                        context.hapticConfirm()
                        // Android 13+ shows its own copy confirmation, so a
                        // second toast here would be a duplicate.
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                            Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
            ),
    ) {
        FtwText(
            text = if (isUser) "you" else botName.lowercase(),
            style = FtwTheme.typography.textSmallBold.copy(
                fontSize = FtwTheme.typography.textSmall.fontSize * 0.76f,
            ),
            color = FtwTheme.colors.primaryTrans50,
        )
        Spacer(Modifier.height(3.dp))
        MarkdownText(
            markdown = message.text,
            color = FtwTheme.colors.primary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ResponsePhase(phase: ChatGptResponsePhase, botName: String) {
    var dotCount by remember { mutableIntStateOf(0) }
    // Elapsed time is counted across the whole wait, not per phase: a WAITING to
    // THINKING flip mid-request must not restart the clock.
    var elapsedSeconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(380)
            dotCount = (dotCount + 1) % 4
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            elapsedSeconds++
        }
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        FtwText(
            text = botName.lowercase(),
            style = FtwTheme.typography.textSmallBold.copy(
                fontSize = FtwTheme.typography.textSmall.fontSize * 0.76f,
            ),
            color = FtwTheme.colors.primaryTrans50,
        )
        Spacer(Modifier.height(3.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            ShimmerText(
                text = (if (phase == ChatGptResponsePhase.THINKING) "Thinking" else "Waiting") +
                    ".".repeat(dotCount),
                style = FtwTheme.typography.textSmall,
            )
            // Only once the wait is long enough to feel like a hang. Shimmer and
            // dots look identical at 2s and 40s, so this is the only signal that
            // separates "working" from "stuck".
            if (elapsedSeconds >= ELAPSED_VISIBLE_AFTER_SECONDS) {
                Spacer(Modifier.width(8.dp))
                FtwText(
                    text = "${elapsedSeconds}s",
                    style = FtwTheme.typography.textSmall.copy(
                        fontSize = FtwTheme.typography.textSmall.fontSize * 0.76f,
                    ),
                    color = FtwTheme.colors.primaryTrans50,
                )
            }
        }
    }
}

private const val ELAPSED_VISIBLE_AFTER_SECONDS = 5

@Composable
private fun ToolMessage(message: ChatGptMessageUi) {
    val text = buildString {
        append(toolTitle(message.toolName))
        when (message.toolStatus) {
            ChatGptMessageUi.ToolStatus.FAILED -> append(" · Failed")
            ChatGptMessageUi.ToolStatus.DENIED -> append(" · Declined")
            else -> Unit
        }
    }
    val style = FtwTheme.typography.textSmall.copy(
        fontSize = FtwTheme.typography.textSmall.fontSize * 0.74f,
        fontWeight = FontWeight.Normal,
    )
    AnimatedVisibility(
        visible = !message.isCollapsing,
        exit = slideOutVertically(
            animationSpec = tween(durationMillis = 380),
            targetOffsetY = { -it },
        ) + shrinkVertically(
            animationSpec = tween(durationMillis = 380),
            shrinkTowards = Alignment.Top,
        ) + fadeOut(animationSpec = tween(durationMillis = 300)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp),
        ) {
            if (message.toolStatus == ChatGptMessageUi.ToolStatus.RUNNING) {
                ShimmerText(text = text, style = style)
            } else {
                FtwText(
                    text = text,
                    style = style,
                    color = FtwTheme.colors.primaryTrans50,
                )
            }
        }
    }
}

@Composable
private fun ShimmerText(text: String, style: TextStyle) {
    val transition = rememberInfiniteTransition(label = "chat shimmer")
    val offset by transition.animateFloat(
        initialValue = -240f,
        targetValue = 720f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_820),
            repeatMode = RepeatMode.Restart,
        ),
        label = "chat shimmer offset",
    )
    M3Text(
        text = text,
        style = style.copy(
            brush = Brush.linearGradient(
                colors = listOf(
                    FtwTheme.colors.primaryTrans50,
                    FtwTheme.colors.primary,
                    FtwTheme.colors.primaryTrans50,
                ),
                start = Offset(offset, 0f),
                end = Offset(offset + 180f, 0f),
            ),
        ),
    )
}

@Composable
private fun PersonaChoices(
    enabled: Boolean,
    onSelect: (ChatGptPersonaPreset) -> Unit,
    onSkip: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChatGptPersonaPreset.liveChoices.chunked(2).forEach { presets ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                presets.forEach { preset ->
                    FtwText(
                        text = preset.label,
                        style = FtwTheme.typography.textSmallBold,
                        color = FtwTheme.colors.primaryTrans80,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(FtwTheme.colors.primaryShade)
                            .clickable(enabled = enabled) { onSelect(preset) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
        ChatAction("Skip setup") { if (enabled) onSkip() }
    }
}

@Composable
private fun OnboardingActions(
    primary: Pair<String, () -> Unit>,
    secondary: Pair<String, () -> Unit>?,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChatAction(primary.first, primary.second)
        secondary?.let { ChatAction(it.first, it.second) }
    }
}

@Composable
private fun MessageComposer(
    value: String,
    placeholder: String,
    isResponding: Boolean,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
    onFocused: () -> Unit,
) {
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

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        CompositionLocalProvider(LocalTextSelectionColors provides selectionColors) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(FtwTheme.colors.primaryShade)
                    .padding(horizontal = 12.dp, vertical = 11.dp),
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
                        .onFocusChanged { if (it.isFocused) onFocused() }
                        // Hardware keyboards keep the familiar contract: Enter
                        // sends, Shift+Enter breaks the line.
                        .onPreviewKeyEvent { event ->
                            val isEnter = event.key == Key.Enter || event.key == Key.NumPadEnter
                            if (event.type == KeyEventType.KeyDown && isEnter && !event.isShiftPressed) {
                                if (!isResponding && value.isNotBlank()) onSend()
                                true
                            } else {
                                false
                            }
                        },
                    // Typing stays available while a reply streams: the send
                    // button is what waits, not the user's train of thought.
                    textStyle = FtwTheme.typography.textSmall.copy(color = FtwTheme.colors.primary),
                    cursorBrush = SolidColor(FtwTheme.colors.primary),
                    minLines = 1,
                    maxLines = 6,
                    // Enter inserts a newline instead of sending. With ImeAction.Send
                    // the 6-line box was unreachable: every Enter submitted, so a
                    // multi-line message could only be pasted. The arrow sends.
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Default,
                    ),
                    decorationBox = { innerTextField ->
                        if (fieldValue.text.isEmpty()) {
                            FtwText(
                                text = placeholder,
                                style = FtwTheme.typography.textSmall,
                                color = FtwTheme.colors.primaryTrans50,
                            )
                        }
                        innerTextField()
                    },
                )
            }
        }
        val context = LocalContext.current
        Box(
            modifier = Modifier
                .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(FtwTheme.colors.primaryShade)
                .clickable(enabled = isResponding || value.isNotBlank()) {
                    if (isResponding) {
                        context.hapticTick()
                        onCancel()
                    } else {
                        onSend()
                    }
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            FtwText(
                text = if (isResponding) "■" else "↑",
                style = FtwTheme.typography.textSmallBold,
                color = if (isResponding || value.isNotBlank()) {
                    FtwTheme.colors.primary
                } else {
                    FtwTheme.colors.primaryTrans50
                },
            )
        }
    }
}

@Composable
private fun ToolApproval(title: String, onApprove: () -> Unit, onDeny: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(FtwTheme.colors.primaryShade)
            .padding(12.dp),
    ) {
        FtwText(text = "Allow this local write?", style = FtwTheme.typography.textSmallBold)
        Spacer(Modifier.height(4.dp))
        FtwText(text = title, style = FtwTheme.typography.textSmall)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChatAction("Allow", onApprove)
            ChatAction("Deny", onDeny)
        }
    }
}

@Composable
private fun SignedOutState(
    message: String?,
    onConnect: () -> Unit,
    onConnectWithDeviceCode: () -> Unit,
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
        Spacer(Modifier.height(16.dp))
        ChatAction("Connect your ChatGPT Account", onConnect)
        Spacer(Modifier.height(10.dp))
        FtwText(
            text = "Use device code",
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans50,
            modifier = Modifier.clickable(onClick = onConnectWithDeviceCode).padding(8.dp),
        )
    }
}

/**
 * The device-code step. The code is shown large and stays on screen for the
 * whole sign-in: the browser is opened by the user, not for them, and this
 * screen is never dismissed — so switching to the browser and back (or pressing
 * home to check) always returns to a readable copy of the code.
 */
@Composable
private fun DeviceAuthState(auth: DeviceAuthUi, onOpenLink: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        FtwText(
            text = "Your sign-in code",
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans50,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        FtwText(
            text = auth.userCode,
            style = FtwTheme.typography.textLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        FtwText(
            text = "Copied to your clipboard",
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primaryTrans50,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(28.dp))
        FtwText(
            text = if (auth.opened) {
                "Enter the code in the browser, then come back here. This screen keeps waiting."
            } else {
                "Open the link, enter the code, then come back here."
            },
            style = FtwTheme.typography.textSmall,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        ChatAction(if (auth.opened) "Open link again" else "Open link", onOpenLink)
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

@Composable
private fun ChatAction(text: String, onClick: () -> Unit) {
    FtwText(
        text = text,
        style = FtwTheme.typography.textSmallBold,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(FtwTheme.colors.primaryShade)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
    )
}

private fun toolTitle(name: String?): String = when (name) {
    "get_spend_summary" -> "Spend summary"
    "list_transactions" -> "Transactions"
    "get_budget_overview" -> "Budget"
    "list_subscriptions" -> "Subscriptions"
    "list_log_kinds", "read_logs" -> "Logs"
    "list_habits", "get_habit_history" -> "Habits"
    "append_log" -> "Write log"
    null -> "FTW tool"
    else -> name.replace('_', ' ').replaceFirstChar(Char::uppercase)
}
