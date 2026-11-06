package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import android.text.format.DateFormat
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.chatgpt.ChatHistoryUiState
import com.vkpdeveloper.ftw.chatgpt.history.ChatHistoryMeta
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_BOTTOM_MARGIN
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_HEIGHT
import com.vkpdeveloper.ftw.ui.compose.screens.home.dockSurface
import com.vkpdeveloper.ftw.ui.compose.screens.settings.EditValueSheet
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsCard
import com.vkpdeveloper.ftw.ui.compose.screens.settings.rowStyle
import com.vkpdeveloper.ftw.ui.compose.screens.settings.subStyle
import com.vkpdeveloper.ftw.ui.compose.screens.settings.TrailingValue
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetAction
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun ChatHistoryScreen(
    state: ChatHistoryUiState,
    onBack: () -> Unit,
    onQueryChange: (String) -> Unit,
    onNewChat: () -> Unit,
    onSelectChat: (String) -> Unit,
    onLoadMore: () -> Unit,
    onRenameChat: (String, String) -> Unit,
    onDeleteChat: (String) -> Unit,
) {
    var options by remember { mutableStateOf<ChatHistoryMeta?>(null) }
    var renaming by remember { mutableStateOf<ChatHistoryMeta?>(null) }

    Box(modifier = Modifier.fillMaxSize()) {
        when {
            state.items.isEmpty() && state.query.isNotBlank() && !state.isSearching ->
                CenteredHistoryState("Nothing found", onBack)

            state.items.isEmpty() && !state.isLoading && !state.isSearching ->
                CenteredHistoryState("No chats yet", onBack)

            else -> ChatList(
                state = state,
                onBack = onBack,
                onSelectChat = onSelectChat,
                onLongPressChat = { options = it },
                onLoadMore = onLoadMore,
            )
        }
        HistoryDock(
            query = state.query,
            onQueryChange = onQueryChange,
            onNewChat = onNewChat,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    options?.let { chat ->
        FtwSheet(onDismiss = { options = null }, title = chat.title.ifBlank { "Untitled chat" }) {
            SheetAction(label = "Rename", icon = R.drawable.ic_hi_rename, onClick = {
                options = null
                renaming = chat
            })
            SheetAction(label = "Delete", icon = R.drawable.ic_hi_delete, onClick = {
                options = null
                onDeleteChat(chat.id)
            })
        }
    }
    renaming?.let { chat ->
        EditValueSheet(
            title = "Rename chat",
            initial = chat.title,
            onDismiss = { renaming = null },
            onSave = {
                onRenameChat(chat.id, it)
                renaming = null
            },
        )
    }
}

@Composable
private fun ChatList(
    state: ChatHistoryUiState,
    onBack: () -> Unit,
    onSelectChat: (String) -> Unit,
    onLongPressChat: (ChatHistoryMeta) -> Unit,
    onLoadMore: () -> Unit,
) {
    val context = LocalContext.current
    val groups = remember(state.items) { groupByAge(state.items) }
    val listState = rememberLazyListState()
    val nearEnd by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= listState.layoutInfo.totalItemsCount - 2
        }
    }
    LaunchedEffect(nearEnd, state.canLoadMore, state.items.size) {
        if (nearEnd && state.canLoadMore) onLoadMore()
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 18.dp,
            end = 18.dp,
            top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 12.dp,
            bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() +
                DOCK_HEIGHT + DOCK_BOTTOM_MARGIN + 24.dp,
        ),
    ) {
        item(key = "title") {
            ChatTopBar(onBack = onBack) {
                FtwText(text = "Chats", style = FtwTheme.typography.textSmallBold, textAlign = TextAlign.Center)
            }
        }
        groups.forEach { (label, chats) ->
            item(key = "group:$label:${chats.first().id}") {
                SettingsCard(label = label) {
                    chats.forEach { chat ->
                        HistoryRow(
                            chat = chat,
                            time = shortTime(context, chat.updatedAt),
                            onClick = { onSelectChat(chat.id) },
                            onLongClick = { onLongPressChat(chat) },
                        )
                    }
                }
            }
        }
    }
}

/** Title and time, then the last answer (or the search match, bold) on one dim line (C32). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryRow(chat: ChatHistoryMeta, time: String, onClick: () -> Unit, onLongClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            FtwText(
                text = chat.title.ifBlank { "Untitled chat" },
                style = rowStyle(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (chat.preview.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = previewText(chat),
                    style = subStyle().copy(color = FtwTheme.colors.primary.copy(alpha = 0.45f)),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        TrailingValue(time)
    }
}

private fun previewText(chat: ChatHistoryMeta) = buildAnnotatedString {
    append(chat.preview)
    chat.match?.let { addStyle(SpanStyle(fontWeight = FontWeight.Bold), it.first, it.last + 1) }
}

/** Search pill plus a new-chat circle, in the same spot as the home dock. */
@Composable
private fun HistoryDock(
    query: String,
    onQueryChange: (String) -> Unit,
    onNewChat: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectionColors = TextSelectionColors(
        handleColor = FtwTheme.colors.primary,
        backgroundColor = FtwTheme.colors.primaryTrans50,
    )
    val textStyle = FtwTheme.typography.textSmall.copy(fontSize = FtwTheme.typography.textSmall.fontSize * 0.9f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .padding(start = 20.dp, end = 20.dp, bottom = DOCK_BOTTOM_MARGIN),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(DOCK_HEIGHT)
                .clip(CircleShape)
                .background(dockSurface())
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_hi_search),
                contentDescription = null,
                tint = FtwTheme.colors.primary.copy(alpha = 0.6f),
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            CompositionLocalProvider(LocalTextSelectionColors provides selectionColors) {
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = textStyle.copy(color = FtwTheme.colors.primary),
                    cursorBrush = SolidColor(FtwTheme.colors.primary),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None),
                    decorationBox = { inner ->
                        if (query.isEmpty()) {
                            FtwText(text = "Search chats", style = textStyle, alpha = 0.55f, maxLines = 1)
                        }
                        inner()
                    },
                )
            }
        }
        RoundIconButton(R.drawable.ic_hi_plus, "New chat", size = DOCK_HEIGHT, onClick = onNewChat)
    }
}

@Composable
private fun CenteredHistoryState(message: String, onBack: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp)
            .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 12.dp),
    ) {
        ChatTopBar(onBack = onBack) {
            FtwText(text = "Chats", style = FtwTheme.typography.textSmallBold, textAlign = TextAlign.Center)
        }
        FtwText(
            text = message,
            style = FtwTheme.typography.textMedium,
            color = FtwTheme.colors.primaryTrans50,
            textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.Center),
        )
    }
}

/** Today, This week, then one group per month ("October", "March 2025"). Input is newest first. */
private fun groupByAge(chats: List<ChatHistoryMeta>, now: Long = System.currentTimeMillis()): List<Pair<String, List<ChatHistoryMeta>>> {
    val today = startOfDay(now)
    val weekAgo = today - 6 * DAY_MS
    val thisYear = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.YEAR)
    val month = SimpleDateFormat("MMMM", Locale.getDefault())
    val monthYear = SimpleDateFormat("MMMM yyyy", Locale.getDefault())
    return chats.groupBy { chat ->
        when {
            chat.updatedAt >= today -> "Today"
            chat.updatedAt >= weekAgo -> "This week"
            else -> {
                val year = Calendar.getInstance().apply { timeInMillis = chat.updatedAt }.get(Calendar.YEAR)
                (if (year == thisYear) month else monthYear).format(Date(chat.updatedAt))
            }
        }
    }.toList()
}

private fun shortTime(context: android.content.Context, then: Long, now: Long = System.currentTimeMillis()): String {
    val today = startOfDay(now)
    return when {
        then >= today -> DateFormat.getTimeFormat(context).format(Date(then))
        then >= today - 6 * DAY_MS -> SimpleDateFormat("EEE", Locale.getDefault()).format(Date(then))
        else -> SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(then))
    }
}

private fun startOfDay(time: Long): Long = Calendar.getInstance().apply {
    timeInMillis = time
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
}.timeInMillis

private const val DAY_MS = 24 * 60 * 60 * 1000L
