package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.chatgpt.ChatHistoryUiState
import com.vkpdeveloper.ftw.chatgpt.history.ChatHistoryMeta
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

@Composable
fun ChatHistoryScreen(
    state: ChatHistoryUiState,
    onQueryChange: (String) -> Unit,
    onNewChat: () -> Unit,
    onSelectChat: (String) -> Unit,
    onLoadMore: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(FtwTheme.colors.primaryShadeDark)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SearchField(
                value = state.query,
                onValueChange = onQueryChange,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(FtwTheme.colors.primaryShade)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onNewChat,
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                FtwText(text = "+", style = FtwTheme.typography.textSmallBold)
            }
        }

        Spacer(Modifier.height(16.dp))

        when {
            state.items.isEmpty() && state.query.isNotBlank() && !state.isSearching ->
                CenteredHistoryState("Nothing found")

            state.items.isEmpty() && !state.isLoading && !state.isSearching ->
                CenteredHistoryState("No conversations yet")

            else -> ChatList(state = state, onSelectChat = onSelectChat, onLoadMore = onLoadMore)
        }
    }
}

@Composable
private fun ChatList(
    state: ChatHistoryUiState,
    onSelectChat: (String) -> Unit,
    onLoadMore: () -> Unit,
) {
    val listState = rememberLazyListState()
    LaunchedEffect(listState, state.items.size, state.canLoadMore) {
        if (!state.canLoadMore) return@LaunchedEffect
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: return@LaunchedEffect
        if (lastVisible >= state.items.size - 3) onLoadMore()
    }
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .fillMaxWidth(),
        state = listState,
    ) {
        items(state.items, key = { it.id }) { chat ->
            ChatRow(chat = chat, onClick = { onSelectChat(chat.id) })
        }
    }
}

@Composable
private fun ChatRow(chat: ChatHistoryMeta, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(vertical = 11.dp),
    ) {
        FtwText(
            text = chat.title.ifBlank { "Untitled" },
            style = FtwTheme.typography.textSmall,
            color = FtwTheme.colors.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(3.dp))
        FtwText(
            text = relativeTime(chat.updatedAt),
            style = FtwTheme.typography.textSmall.copy(
                fontSize = FtwTheme.typography.textSmall.fontSize * 0.76f,
            ),
            color = FtwTheme.colors.primaryTrans50,
        )
    }
}

@Composable
private fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectionColors = TextSelectionColors(
        handleColor = FtwTheme.colors.primary,
        backgroundColor = FtwTheme.colors.primaryTrans50,
    )
    CompositionLocalProvider(LocalTextSelectionColors provides selectionColors) {
        Box(
            modifier = modifier
                .clip(RoundedCornerShape(10.dp))
                .background(FtwTheme.colors.primaryShade)
                .padding(horizontal = 12.dp, vertical = 11.dp),
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth(),
                textStyle = FtwTheme.typography.textSmall.copy(color = FtwTheme.colors.primary),
                cursorBrush = SolidColor(FtwTheme.colors.primary),
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None),
                decorationBox = { innerTextField ->
                    if (value.isEmpty()) {
                        FtwText(
                            text = "Search anything",
                            style = FtwTheme.typography.textSmall,
                            color = FtwTheme.colors.primaryTrans50,
                        )
                    }
                    innerTextField()
                },
            )
        }
    }
}

@Composable
private fun CenteredHistoryState(message: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        FtwText(
            text = message,
            style = FtwTheme.typography.textMedium,
            color = FtwTheme.colors.primaryTrans50,
            textAlign = TextAlign.Center,
        )
    }
}

/** Compact relative label: "just now", "5 minutes ago", "2 weeks ago". */
internal fun relativeTime(then: Long, now: Long = System.currentTimeMillis()): String {
    val delta = (now - then).coerceAtLeast(0L)
    val minute = 60_000L
    val hour = 60 * minute
    val day = 24 * hour
    val week = 7 * day
    val month = 30 * day
    val year = 365 * day
    fun plural(n: Long, unit: String) = "$n $unit${if (n == 1L) "" else "s"} ago"
    return when {
        delta < minute -> "just now"
        delta < hour -> plural(delta / minute, "minute")
        delta < day -> plural(delta / hour, "hour")
        delta < week -> plural(delta / day, "day")
        delta < month -> plural(delta / week, "week")
        delta < year -> plural(delta / month, "month")
        else -> plural(delta / year, "year")
    }
}
