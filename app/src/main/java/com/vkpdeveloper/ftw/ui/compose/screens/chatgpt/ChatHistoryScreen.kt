package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import com.vkpdeveloper.ftw.ui.compose.screens.settings.GroupLabel
import android.text.format.DateFormat
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.vkpdeveloper.ftw.ui.compose.screens.home.isDarkInk
import com.vkpdeveloper.ftw.ui.compose.screens.settings.rowStyle
import com.vkpdeveloper.ftw.ui.compose.screens.settings.subStyle
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.Icon
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import com.vkpdeveloper.ftw.ui.compose.screens.settings.EditValueSheet
import com.vkpdeveloper.ftw.ui.compose.screens.settings.settingsCardItems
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
    onRenameChat: (String, String) -> Unit,
    onDeleteChat: (String) -> Unit,
    // Held by the caller so coming back from a chat keeps the scroll.
    listState: LazyListState = rememberLazyListState(),
) {
    var options by remember { mutableStateOf<ChatHistoryMeta?>(null) }
    var renaming by remember { mutableStateOf<ChatHistoryMeta?>(null) }

    ChatGlassRoot {
    Box(modifier = Modifier.fillMaxSize()) {
        when {
            state.items.isEmpty() && state.query.isNotBlank() && !state.isSearching ->
                CenteredHistoryState("No chats with \"${state.query.trim()}\"", onBack)

            state.items.isEmpty() && !state.isLoading && !state.isSearching ->
                CenteredHistoryState("No chats yet", onBack)

            else -> ChatList(
                state = state,
                onBack = onBack,
                onSelectChat = onSelectChat,
                onLongPressChat = { options = it },
                listState = listState,
            )
        }
        HistoryDock(
            query = state.query,
            onQueryChange = onQueryChange,
            onNewChat = onNewChat,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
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
    listState: LazyListState,
) {
    val context = LocalContext.current
    val searching = state.query.isNotBlank()
    val groups = remember(state.items, searching) {
        if (searching) listOf(chatCount(state.items.size) to state.items) else groupByAge(state.items)
    }
    val times = remember(state.items) { ChatTimes(context) }
    val glass = isGlass
    // The theme has no ripple, and the default press overlay is black: on the
    // dark card a tapped row showed nothing at all.
    CompositionLocalProvider(LocalIndication provides ripple(color = FtwTheme.colors.primary)) {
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
            if (state.items.isEmpty()) {
                item(key = "loading") { LoadingRows() }
            }
            if (glass) {
                // Glass: one glass card per group, like iOS grouped lists.
                groups.forEach { (label, chats) ->
                    item(key = "group:$label") {
                        Column {
                            GroupLabel(label)
                            Column(Modifier.fillMaxWidth().glass(cornerRadius = 26.dp).clip(RoundedCornerShape(26.dp))) {
                                chats.forEachIndexed { index, chat ->
                                    if (index > 0) {
                                        Box(
                                            Modifier
                                                .padding(start = 18.dp)
                                                .fillMaxWidth()
                                                .height(1.dp)
                                                .background(FtwTheme.colors.primary.copy(alpha = 0.08f)),
                                        )
                                    }
                                    HistoryRow(
                                        chat = chat,
                                        time = times.label(chat.updatedAt),
                                        onClick = { onSelectChat(chat.id) },
                                        onLongClick = { onLongPressChat(chat) },
                                    )
                                }
                            }
                        }
                    }
                }
            } else groups.forEach { (label, chats) ->
                settingsCardItems(chats, key = { it.id }, label = label) { chat ->
                    HistoryRow(
                        chat = chat,
                        time = times.label(chat.updatedAt),
                        onClick = { onSelectChat(chat.id) },
                        onLongClick = { onLongPressChat(chat) },
                    )
                }
            }
        }
    }
}

/**
 * Title and time, then the first line of the last answer, so chats with the
 * same title can be told apart. In search the second line is the line that
 * matched, with the match in bold.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryRow(chat: ChatHistoryMeta, time: String, onClick: () -> Unit, onLongClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 18.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FtwText(
                text = chat.title.ifBlank { "Untitled chat" },
                style = rowStyle(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            FtwText(
                text = time,
                style = subStyle(),
                color = FtwTheme.colors.primary.copy(alpha = 0.45f),
                maxLines = 1,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
        if (chat.preview.isNotBlank()) {
            Spacer(Modifier.height(3.dp))
            BasicText(
                text = previewText(chat, FtwTheme.colors.primary.copy(alpha = 0.85f)),
                style = subStyle().copy(color = FtwTheme.colors.primary.copy(alpha = 0.45f)),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun previewText(chat: ChatHistoryMeta, matchColor: Color): AnnotatedString = buildAnnotatedString {
    append(chat.preview)
    val match = chat.highlight ?: return@buildAnnotatedString
    if (match.first >= 0 && match.last < chat.preview.length) {
        addStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = matchColor), match.first, match.last + 1)
    }
}

/** Still shapes where the rows will be, while the folder is read. Nothing moves. */
@Composable
private fun LoadingRows() {
    val shape = RoundedCornerShape(8.dp)
    val color = FtwTheme.colors.primary.copy(alpha = 0.06f)
    Column(modifier = Modifier.padding(top = 38.dp)) {
        repeat(LOADING_ROWS) { index ->
            Column(
                modifier = Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            ) {
                Box(Modifier.fillMaxWidth(if (index % 2 == 0) 0.55f else 0.4f).height(14.dp).clip(shape).background(color))
                Box(Modifier.fillMaxWidth(0.8f).height(11.dp).clip(shape).background(color))
            }
        }
    }
}

private const val LOADING_ROWS = 6

private fun chatCount(count: Int): String = if (count == 1) "1 chat" else "$count chats"

/**
 * Search pill plus a new-chat circle, in the same spot as the home dock. It
 * sits on a solid band and the pill is opaque, so rows scrolling under it
 * never read through.
 */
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
    val glass = isGlass
    Row(
        modifier = modifier
            .fillMaxWidth()
            // Glass: no solid band; the pill and the button float on the wallpaper.
            .then(if (glass) Modifier else Modifier.background(FtwTheme.colors.primaryInverse))
            .navigationBarsPadding()
            .imePadding()
            .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = DOCK_BOTTOM_MARGIN),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(DOCK_HEIGHT)
                .then(
                    if (glass) Modifier.glass(cornerRadius = DOCK_HEIGHT / 2).clip(CircleShape)
                    else Modifier.clip(CircleShape).background(solidDockSurface()),
                )
                .padding(start = 16.dp, end = 6.dp),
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
                    modifier = Modifier.weight(1f),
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
            if (query.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(onClickLabel = "Clear search", role = Role.Button) { onQueryChange("") },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_hi_close),
                        contentDescription = "Clear search",
                        tint = FtwTheme.colors.primary.copy(alpha = 0.6f),
                        modifier = Modifier.size(18.dp),
                    )
                }
            } else {
                Spacer(Modifier.width(10.dp))
            }
        }
        RoundIconButton(R.drawable.ic_hi_plus, "New chat", size = DOCK_HEIGHT, onClick = onNewChat)
    }
}

/** The dock grey, made opaque: the same colour on the page, but nothing shows through. */
@Composable
private fun solidDockSurface(): Color = if (isDarkInk()) Color(0xFF1C1C1C) else Color(0xFFEDEDED)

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
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
        )
    }
}

/** Today, Yesterday, Previous 7 days, then one group per month ("October", "March 2025"). Input is newest first. */
internal fun groupByAge(chats: List<ChatHistoryMeta>, now: Long = System.currentTimeMillis()): List<Pair<String, List<ChatHistoryMeta>>> {
    val today = startOfDay(now)
    val yesterday = startOfDay(today - 1)
    val weekAgo = startOfDay(today - 6 * DAY_MS)
    val thisYear = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.YEAR)
    val month = SimpleDateFormat("MMMM", Locale.getDefault())
    val monthYear = SimpleDateFormat("MMMM yyyy", Locale.getDefault())
    return chats.groupBy { chat ->
        when {
            chat.updatedAt >= today -> "Today"
            chat.updatedAt >= yesterday -> "Yesterday"
            chat.updatedAt >= weekAgo -> "Previous 7 days"
            else -> {
                val year = Calendar.getInstance().apply { timeInMillis = chat.updatedAt }.get(Calendar.YEAR)
                (if (year == thisYear) month else monthYear).format(Date(chat.updatedAt))
            }
        }
    }.toList()
}

/**
 * A row's time: today and yesterday show the time (the group already says
 * which day); older rows the weekday or date. Day bounds and formats are built
 * once per list, not per row.
 */
internal class ChatTimes(context: android.content.Context, now: Long = System.currentTimeMillis()) {
    private val yesterday = startOfDay(startOfDay(now) - 1)
    private val weekAgo = startOfDay(startOfDay(now) - 6 * DAY_MS)
    private val time = DateFormat.getTimeFormat(context)
    private val weekday = SimpleDateFormat("EEE", Locale.getDefault())
    private val date = SimpleDateFormat("d MMM", Locale.getDefault())

    fun label(then: Long): String = when {
        then >= yesterday -> time.format(Date(then))
        then >= weekAgo -> weekday.format(Date(then))
        else -> date.format(Date(then))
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
