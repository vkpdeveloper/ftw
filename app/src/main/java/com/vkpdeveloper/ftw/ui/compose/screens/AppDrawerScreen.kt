package com.vkpdeveloper.ftw.ui.compose.screens

import android.content.res.Configuration
import android.os.Process
import android.view.Gravity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.ui.compose.gesture.FtwGestures
import com.vkpdeveloper.ftw.ui.compose.gesture.ftwGestures
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.AppDrawerState
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.AppHideMenu
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.AppRow
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.CalculatorRow
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.ContactRow
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.CurrencyRow
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.SettingsRow
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.TwoLineRow
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.formatRelative
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppDrawerScreen(
    state: AppDrawerState,
    flag: Int,
    appLabelGravity: Int,
    canRename: Boolean,
    showTip: Boolean,
    autoShowKeyboard: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onQuerySubmit: (String) -> Unit,
    onRenameClick: (String) -> Unit,
    onAppClick: (AppModel) -> Unit,
    onAppLongClickInfo: (AppModel) -> Unit,
    onAppLongClickDelete: (AppModel) -> Unit,
    onAppLongClickRename: (AppModel, String) -> Unit,
    onAppLongClickSetAlias: (AppModel, List<String>) -> Unit,
    onContactClick: (SearchResult.Contact) -> Unit,
    onCalculatorClick: (SearchResult.Calculator) -> Unit,
    onCurrencyClick: (SearchResult.Currency) -> Unit,
    onTimezoneClick: (SearchResult.TimeZone) -> Unit,
    onSettingsClick: (SearchResult.Settings) -> Unit,
    onDateMathClick: (SearchResult.DateMath) -> Unit,
    onSystemCommandClick: (SearchResult.SystemCommand) -> Unit,
    onAppActionClick: (SearchResult.AppAction) -> Unit,
    onClipboardHistoryClick: (SearchResult.ClipboardHistory) -> Unit,
    onClipboardBackClick: () -> Unit,
    onClipboardItemClick: (SearchResult.ClipboardItem) -> Unit,
    onClipboardItemDelete: (SearchResult.ClipboardItem) -> Unit,
    onAskAiClick: (SearchResult.AskAi) -> Unit,
    onChatGptNewChatClick: () -> Unit,
    onChatGptPromptClick: (SearchResult.ChatGptPrompt) -> Unit,
    onChatGptHistoryClick: () -> Unit,
    onAiBackClick: () -> Unit,
    onAiFileClick: (SearchResult.AiFileItem) -> Unit,
    onSubscriptionsClick: (SearchResult.SubscriptionsList) -> Unit,
    onSubscriptionsBackClick: () -> Unit,
    onPhoneCallClick: (SearchResult.PhoneCall) -> Unit,
    onWhatsAppClick: (SearchResult.WhatsApp) -> Unit,
    onQuickLogClick: (SearchResult.QuickLog) -> Unit,
    onWorkoutSuggestionClick: (SearchResult.WorkoutSuggestion) -> Unit,
    onOverScrollExit: () -> Unit,
    onKeyboardHidden: () -> Unit,
) {
    val results by state.searchResults.collectAsState()
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    val topMargin = if (isLandscape) 24.dp else 88.dp
    val listTopMargin = if (isLandscape) 80.dp else 180.dp
    val horizontalPadding = if (isLandscape) 56.dp else 0.dp

    var expandedMenuIndex by remember { mutableIntStateOf(-1) }
    var appRowHeight by remember { mutableStateOf<Dp?>(null) }

    // TextFieldValue local state — mirrors the external `query` but keeps
    // the cursor at the end. Without this, the cursor resets to position 0
    // on each recomposition and backspace appears not to work at the end
    // of the text.
    var textFieldValue by remember {
        mutableStateOf(
            TextFieldValue(text = query, selection = androidx.compose.ui.text.TextRange(query.length))
        )
    }
    // Sync external query → local TextFieldValue when the parent resets
    // the query (e.g. enter/exit clipboard mode), keeping cursor at end.
    LaunchedEffect(query) {
        if (textFieldValue.text != query) {
            textFieldValue = TextFieldValue(
                text = query,
                selection = androidx.compose.ui.text.TextRange(query.length),
            )
        }
    }

    // Auto-show keyboard on first composition
    LaunchedEffect(Unit) {
        if (autoShowKeyboard) {
            focusRequester.requestFocus()
        }
    }

    // Scroll to top when results change
    LaunchedEffect(results) {
        if (results.isNotEmpty()) {
            listState.scrollToItem(0)
        }
        expandedMenuIndex = -1
    }

    // Keyboard hide on scroll to top, show on scroll to bottom
    LaunchedEffect(listState) {
        snapshotFlow {
            Triple(
                listState.isScrollInProgress,
                listState.canScrollBackward,
                listState.canScrollForward
            )
        }.distinctUntilChanged().collectLatest { (scrolling, canScrollBack, canScrollForward) ->
            if (scrolling && !canScrollBack) {
                keyboardController?.hide()
            } else if (!scrolling && !canScrollForward && canScrollBack) {
                keyboardController?.hide()
            }
        }
    }

    // Over-scroll-up to exit via NestedScrollConnection
    val nestedScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput &&
                    available.y > 10f &&
                    !listState.canScrollBackward
                ) {
                    onOverScrollExit()
                }
                return Offset.Zero
            }
        }
    }

    // The drawer floats over the live wallpaper, so a light wallpaper under
    // white ink (or a dark one under black ink) used to leave labels unreadable.
    // Same layered dim as Settings' WallpaperBlur window background, drawn
    // here because the drawer shares MainActivity's window with home.
    val darkTheme = FtwTheme.colors.primaryInverse == Color.Black

    // Match search text alignment to the app label alignment so search and
    // results are visually anchored to the same edge.
    val searchTextAlign = when (appLabelGravity) {
        Gravity.START -> androidx.compose.ui.text.style.TextAlign.Start
        Gravity.END -> androidx.compose.ui.text.style.TextAlign.End
        else -> androidx.compose.ui.text.style.TextAlign.Center
    }
    val searchContentAlignment = when (appLabelGravity) {
        Gravity.START -> Alignment.CenterStart
        Gravity.END -> Alignment.CenterEnd
        else -> Alignment.Center
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawerScrim(darkTheme)
            // Swipe-down-to-close from anywhere in the drawer, including
            // the search bar and the empty area above the list.  The
            // gesture detector skips PointerInputChanges that the
            // LazyColumn below has consumed, so list scrolls do not fire
            // a spurious close on release.  The nested-scroll connection
            // on the LazyColumn still handles the over-scroll-up case
            // for in-list pulls.
            //
            // This modifier is applied unconditionally — it must NOT be
            // gated on `listState.canScrollBackward` at the modifier level.
            // Toggling a pointerInput modifier on/off as the list scrolls
            // past the top edge tears down and rebuilds the gesture
            // detector mid-drag, which cancels the in-progress scroll.
            // That was the cause of the "first scroll is tiny, second
            // scroll works" / "two scrollbars" feel.  Instead we keep the
            // detector always on and gate the close action inside the
            // callback: the swipe-down only closes when the list is at the
            // top (cannot scroll up further), so a normal scroll-up never
            // closes the drawer.  ftwGestures also only counts unconsumed
            // motion, so active list scrolls don't reach this callback.
            .ftwGestures(
                FtwGestures(
                    onSwipeDown = {
                        // This callback only receives swipes whose motion was
                        // NOT consumed by the LazyColumn (search bar / empty
                        // header region). Active list scrolls are consumed and
                        // never reach here, so close unconditionally — gating
                        // on listState.canScrollBackward used to wrongly block
                        // dismissal whenever the list was scrolled off the top.
                        onOverScrollExit()
                    }
                )
            )
    ) {
        // Search bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = topMargin)
                .padding(horizontal = if (isLandscape) horizontalPadding else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                value = textFieldValue,
                onValueChange = { newValue ->
                    textFieldValue = newValue
                    if (newValue.text != query) {
                        onQueryChange(newValue.text)
                    }
                },
                singleLine = true,
                textStyle = FtwTheme.typography.textLarge.copy(
                    color = FtwTheme.colors.primary,
                    textAlign = searchTextAlign,
                ),
                // Hide the cursor entirely — the drawer is meant to feel
                // like floating text, not an input field.
                cursorBrush = SolidColor(Color.Transparent),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Search,
                ),
                keyboardActions = KeyboardActions(onSearch = {
                    onQuerySubmit(textFieldValue.text)
                }),
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 20.dp, end = 32.dp)
                    .padding(vertical = 0.dp)
                    .focusRequester(focusRequester),
                decorationBox = { innerTextField ->
                    // contentAlignment anchors both the hint and the inner
                    // text rendering to the chosen edge. Without this, the
                    // typed text always grows from the left even though
                    // textStyle.textAlign is End — because BasicTextField's
                    // inner layout sizes to content, leaving the alignment
                    // with nothing to align against.
                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = searchContentAlignment,
                    ) {
                        if (textFieldValue.text.isEmpty()) {
                            val hint = when {
                                flag in com.vkpdeveloper.ftw.data.Constants.FLAG_SET_HOME_APP_1..com.vkpdeveloper.ftw.data.Constants.FLAG_SET_CALENDAR_APP ->
                                    "Please select an app"
                                else -> "___"
                            }
                            FtwText(
                                text = hint,
                                style = FtwTheme.typography.textLarge,
                                color = FtwTheme.colors.primaryTrans50,
                            )
                        }
                        innerTextField()
                    }
                },
            )
            if (canRename && textFieldValue.text.isNotBlank()) {
                FtwText(
                    text = stringResource(R.string.rename).uppercase(),
                    style = FtwTheme.typography.textSmall,
                    modifier = Modifier
                        .clickable { onRenameClick(textFieldValue.text) }
                        .padding(end = 20.dp, top = FtwTheme.dimens.appPaddingVertical, bottom = FtwTheme.dimens.appPaddingVertical),
                )
            }
        }

        // Tip text with marquee
        if (showTip) {
            FtwText(
                text = stringResource(R.string.app_drawer_tips),
                style = FtwTheme.typography.textSmall,
                color = FtwTheme.colors.primaryTrans80,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(start = 20.dp, top = 52.dp, end = 4.dp)
                    .basicMarquee(iterations = Int.MAX_VALUE),
            )
        }

        // Results list with fading edges
        Box(
            modifier = Modifier
                .fillMaxSize()
                // The window is edge-to-edge, so adjustResize no longer shrinks
                // it; without this the list (and its bottom fade) runs on under
                // the keyboard and rows are cut off by the IME's top edge.
                .imePadding()
                .padding(top = listTopMargin, bottom = 24.dp)
                .padding(horizontal = horizontalPadding)
                .fadingEdge()
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(nestedScrollConnection),
            ) {
                // Final safety net: drop any item whose composite LazyColumn
                // key has already been seen. The individual sources (apps,
                // shortcuts, deeplinks, system commands, ...) build their
                // own ids, but the drawer merges them all and a single
                // collision would crash the whole screen on draw. Cheaper
                // to filter here than to chase every upstream producer.
                val seenKeys = HashSet<Any>(results.size)
                val uniqueResults = results.filterIndexed { i, item ->
                    seenKeys.add(itemKey(item, i))
                }
                itemsIndexed(
                    items = uniqueResults,
                    key = { index, item -> itemKey(item, index) },
                ) { index, item ->
                    val isMenuExpanded = expandedMenuIndex == index

                    if (isMenuExpanded && item is SearchResult.App) {
                        AppHideMenu(
                            app = item,
                            menuHeight = appRowHeight,
                            appLabelGravity = appLabelGravity,
                            onDelete = onAppLongClickDelete,
                            onRename = onAppLongClickRename,
                            onInfo = onAppLongClickInfo,
                            onSetAlias = onAppLongClickSetAlias,
                            onClose = { expandedMenuIndex = -1 },
                        )
                    } else {
                        AnimatedVisibility(
                            visible = true,
                            enter = slideInVertically { it },
                            modifier = Modifier.animateItem(
                                fadeInSpec = null,
                                fadeOutSpec = null,
                                // Stiff enough that rows below an opening app menu
                                // track its height as it expands, instead of
                                // trailing behind and sliding under its actions.
                                placementSpec = spring(
                                    stiffness = Spring.StiffnessHigh,
                                    visibilityThreshold = IntOffset.VisibilityThreshold,
                                ),
                            ),
                        ) {
                            ResultRow(
                                item = item,
                                index = index,
                                appLabelGravity = appLabelGravity,
                                flag = flag,
                                onAppClick = onAppClick,
                                onAppLongClick = { expandedMenuIndex = index },
                                onAppRowMeasured = { if (appRowHeight != it) appRowHeight = it },
                                onContactClick = onContactClick,
                                onCalculatorClick = onCalculatorClick,
                                onCurrencyClick = onCurrencyClick,
                                onTimezoneClick = onTimezoneClick,
                                onSettingsClick = onSettingsClick,
                                onDateMathClick = onDateMathClick,
                                onSystemCommandClick = onSystemCommandClick,
                                onAppActionClick = onAppActionClick,
                                onClipboardHistoryClick = onClipboardHistoryClick,
                                onClipboardBackClick = onClipboardBackClick,
                                onClipboardItemClick = onClipboardItemClick,
                                onClipboardItemDelete = onClipboardItemDelete,
                                onAskAiClick = onAskAiClick,
                                onChatGptNewChatClick = onChatGptNewChatClick,
                                onChatGptPromptClick = onChatGptPromptClick,
                                onChatGptHistoryClick = onChatGptHistoryClick,
                                onAiBackClick = onAiBackClick,
                                onAiFileClick = onAiFileClick,
                                onSubscriptionsClick = onSubscriptionsClick,
                                onSubscriptionsBackClick = onSubscriptionsBackClick,
                                onPhoneCallClick = onPhoneCallClick,
                                onWhatsAppClick = onWhatsAppClick,
                                onQuickLogClick = onQuickLogClick,
                                onWorkoutSuggestionClick = onWorkoutSuggestionClick,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ResultRow(
    item: SearchResult,
    index: Int,
    appLabelGravity: Int,
    flag: Int,
    onAppClick: (AppModel) -> Unit,
    onAppLongClick: () -> Unit,
    onAppRowMeasured: (Dp) -> Unit = {},
    onContactClick: (SearchResult.Contact) -> Unit,
    onCalculatorClick: (SearchResult.Calculator) -> Unit,
    onCurrencyClick: (SearchResult.Currency) -> Unit,
    onTimezoneClick: (SearchResult.TimeZone) -> Unit,
    onSettingsClick: (SearchResult.Settings) -> Unit,
    onDateMathClick: (SearchResult.DateMath) -> Unit,
    onSystemCommandClick: (SearchResult.SystemCommand) -> Unit,
    onAppActionClick: (SearchResult.AppAction) -> Unit,
    onClipboardHistoryClick: (SearchResult.ClipboardHistory) -> Unit,
    onClipboardBackClick: () -> Unit,
    onClipboardItemClick: (SearchResult.ClipboardItem) -> Unit,
    onClipboardItemDelete: (SearchResult.ClipboardItem) -> Unit,
    onAskAiClick: (SearchResult.AskAi) -> Unit,
    onChatGptNewChatClick: () -> Unit,
    onChatGptPromptClick: (SearchResult.ChatGptPrompt) -> Unit,
    onChatGptHistoryClick: () -> Unit,
    onAiBackClick: () -> Unit,
    onAiFileClick: (SearchResult.AiFileItem) -> Unit,
    onSubscriptionsClick: (SearchResult.SubscriptionsList) -> Unit,
    onSubscriptionsBackClick: () -> Unit,
    onPhoneCallClick: (SearchResult.PhoneCall) -> Unit,
    onWhatsAppClick: (SearchResult.WhatsApp) -> Unit,
    onQuickLogClick: (SearchResult.QuickLog) -> Unit,
    onWorkoutSuggestionClick: (SearchResult.WorkoutSuggestion) -> Unit,
) {
    when (item) {
        is SearchResult.App -> {
            val appModel = AppModel(
                appLabel = item.appLabel,
                key = null,
                appPackage = item.appPackage,
                activityClassName = item.activityClassName,
                isNew = false,
                user = item.user
            )
            val density = LocalDensity.current
            AppRow(
                app = item,
                appLabelGravity = appLabelGravity,
                isOtherProfile = item.user != Process.myUserHandle(),
                onClick = { onAppClick(appModel) },
                onLongClick = onAppLongClick,
                modifier = Modifier.onSizeChanged {
                    onAppRowMeasured(with(density) { it.height.toDp() })
                },
            )
        }
        is SearchResult.Contact -> ContactRow(
            contact = item,
            appLabelGravity = appLabelGravity,
            onClick = { onContactClick(item) },
            iconRes = R.drawable.ic_phone,
        )
        is SearchResult.Calculator -> CalculatorRow(
            calculator = item,
            appLabelGravity = appLabelGravity,
            onClick = { onCalculatorClick(item) },
        )
        is SearchResult.Currency -> CurrencyRow(
            currency = item,
            appLabelGravity = appLabelGravity,
            onClick = { onCurrencyClick(item) },
        )
        is SearchResult.Settings -> SettingsRow(
            settings = item,
            appLabelGravity = appLabelGravity,
            onClick = { onSettingsClick(item) },
            iconRes = R.drawable.ic_settings_gear,
        )
        is SearchResult.TimeZone -> TwoLineRow(
            title = "${item.result} ${item.toTz}",
            subtitle = "${item.inputTime} ${item.fromTz}",
            appLabelGravity = appLabelGravity,
            onClick = { onTimezoneClick(item) },
            copiesOnTap = true,
        )
        is SearchResult.DateMath -> TwoLineRow(
            title = item.result,
            subtitle = if (item.hint.isNotBlank()) "${item.expression} · ${item.hint}" else item.expression,
            appLabelGravity = appLabelGravity,
            onClick = { onDateMathClick(item) },
            copiesOnTap = true,
        )
        is SearchResult.SystemCommand -> TwoLineRow(
            title = item.title,
            subtitle = item.subtitle,
            appLabelGravity = appLabelGravity,
            onClick = { onSystemCommandClick(item) },
            iconRes = R.drawable.ic_bolt,
        )
        is SearchResult.AppAction -> TwoLineRow(
            title = item.title,
            subtitle = item.subtitle,
            appLabelGravity = appLabelGravity,
            onClick = { onAppActionClick(item) },
            iconRes = R.drawable.ic_arrow_up_right,
        )
        is SearchResult.ClipboardHistory -> TwoLineRow(
            title = "Clipboard history",
            subtitle = if (item.count == 0) "empty" else "${item.count} item${if (item.count == 1) "" else "s"}",
            appLabelGravity = appLabelGravity,
            onClick = { onClipboardHistoryClick(item) },
        )
        is SearchResult.ClipboardBack -> TwoLineRow(
            title = "← Apps",
            subtitle = "",
            appLabelGravity = appLabelGravity,
            onClick = { onClipboardBackClick() },
        )
        is SearchResult.ClipboardItem -> TwoLineRow(
            title = item.text.replace('\n', ' ').trim().take(120),
            subtitle = formatRelative(item.timestamp),
            appLabelGravity = appLabelGravity,
            onClick = { onClipboardItemClick(item) },
            onLongClick = { onClipboardItemDelete(item) },
        )
        is SearchResult.AskAi -> TwoLineRow(
            title = "Ask AI",
            subtitle = "Habits, budget & deep work",
            appLabelGravity = appLabelGravity,
            onClick = { onAskAiClick(item) },
        )
        is SearchResult.ChatGptNewChat -> TwoLineRow(
            title = "New Chat",
            subtitle = "AI · start a clean conversation",
            appLabelGravity = appLabelGravity,
            onClick = onChatGptNewChatClick,
        )
        is SearchResult.ChatGptPrompt -> TwoLineRow(
            title = "Start a chat",
            subtitle = "AI · send this message",
            appLabelGravity = appLabelGravity,
            onClick = { onChatGptPromptClick(item) },
        )
        is SearchResult.ChatGptHistory -> TwoLineRow(
            title = "History",
            subtitle = "AI · past conversations",
            appLabelGravity = appLabelGravity,
            onClick = onChatGptHistoryClick,
        )
        is SearchResult.AiBack -> TwoLineRow(
            title = item.title,
            subtitle = "",
            appLabelGravity = appLabelGravity,
            onClick = { onAiBackClick() },
        )
        is SearchResult.AiFileItem -> TwoLineRow(
            title = item.fileLabel,
            subtitle = "",
            appLabelGravity = appLabelGravity,
            onClick = { onAiFileClick(item) },
        )
        is SearchResult.SubscriptionsList -> TwoLineRow(
            title = "Subscriptions",
            subtitle = "${item.count} active",
            appLabelGravity = appLabelGravity,
            onClick = { onSubscriptionsClick(item) },
        )
        is SearchResult.SubscriptionsBack -> TwoLineRow(
            title = "← Apps",
            subtitle = "",
            appLabelGravity = appLabelGravity,
            onClick = { onSubscriptionsBackClick() },
        )
        is SearchResult.SubscriptionItem -> TwoLineRow(
            title = item.name,
            subtitle = "${com.vkpdeveloper.ftw.finance.CurrencyController.selected.symbol}${item.amount.toLong()} · ${item.nextDue}",
            appLabelGravity = appLabelGravity,
            onClick = {},
        )
        is SearchResult.PhoneCall -> TwoLineRow(
            title = "Call",
            subtitle = item.display,
            appLabelGravity = appLabelGravity,
            onClick = { onPhoneCallClick(item) },
            iconRes = R.drawable.ic_phone,
        )
        is SearchResult.WhatsApp -> TwoLineRow(
            title = "WhatsApp",
            subtitle = item.display,
            appLabelGravity = appLabelGravity,
            onClick = { onWhatsAppClick(item) },
            iconRes = R.drawable.ic_whatsapp,
        )
        is SearchResult.QuickLog -> TwoLineRow(
            title = item.preview,
            subtitle = "Tap to log",
            appLabelGravity = appLabelGravity,
            onClick = { onQuickLogClick(item) },
            iconRes = R.drawable.ic_check,
        )
        is SearchResult.WorkoutSuggestion -> TwoLineRow(
            title = item.exercise,
            subtitle = "Tap to fill",
            appLabelGravity = appLabelGravity,
            onClick = { onWorkoutSuggestionClick(item) },
        )
    }
}

private fun itemKey(item: SearchResult, index: Int): Any = when (item) {
    is SearchResult.App -> "app:${item.appPackage}|${item.user}"
    is SearchResult.Contact -> "contact:${item.phoneNumber}"
    is SearchResult.Calculator -> "calc:${item.expression}"
    is SearchResult.Currency -> "curr:${item.fromCurrency}:${item.toCurrency}:${item.fromAmount}"
    is SearchResult.Settings -> "settings:${item.settingsLabel}"
    is SearchResult.TimeZone -> "tz:${item.inputTime}:${item.fromTz}:${item.toTz}"
    is SearchResult.DateMath -> "datemath:${item.expression}"
    is SearchResult.SystemCommand -> "syscmd:${item.id}"
    is SearchResult.AppAction -> {
        // Dialer / messaging apps can surface multiple shortcuts with the
        // same shortLabel (e.g. several "Mummy" entries — call, message,
        // video). Use the shortcut id when present so each row gets a
        // distinct key. Source is mixed in so a deeplink with the same
        // title/package can't collide with a shortcut.
        val shortcutId = item.intent.getStringExtra("ftw_shortcut_id")
        if (!shortcutId.isNullOrEmpty()) {
            "appaction:${item.source}:${item.packageName}:id:$shortcutId"
        } else {
            "appaction:${item.source}:${item.packageName}:${item.title}"
        }
    }
    is SearchResult.ClipboardHistory -> "clipboard:history"
    is SearchResult.ClipboardBack -> "clipboard:back"
    is SearchResult.ClipboardItem -> "clipboard:item:${item.id}"
    is SearchResult.AskAi -> "ai:ask"
    is SearchResult.ChatGptNewChat -> "chatgpt:new"
    is SearchResult.ChatGptPrompt -> "chatgpt:prompt:${item.query}"
    is SearchResult.ChatGptHistory -> "chatgpt:history"
    is SearchResult.AiBack -> "ai:back"
    is SearchResult.AiFileItem -> "ai:file:${item.fileLabel}"
    is SearchResult.SubscriptionsList -> "subs:list"
    is SearchResult.SubscriptionsBack -> "subs:back"
    is SearchResult.SubscriptionItem -> "subs:item:${item.name}"
    is SearchResult.PhoneCall -> "phonecall:${item.e164}"
    is SearchResult.WhatsApp -> "whatsapp:${item.e164}"
    is SearchResult.QuickLog -> "quicklog:${item.kind}"
    is SearchResult.WorkoutSuggestion -> "workoutsug:${item.exercise}"
}

private fun Modifier.drawerScrim(darkTheme: Boolean): Modifier = this.drawBehind {
    if (darkTheme) {
        drawRect(Color.Black.copy(alpha = 0.10f))
        drawRect(
            Brush.verticalGradient(
                listOf(
                    Color.Black.copy(alpha = 0.32f),
                    Color.Black.copy(alpha = 0.41f),
                    Color.Black.copy(alpha = 0.50f),
                )
            )
        )
    } else {
        drawRect(Color.White.copy(alpha = 0.55f))
        drawRect(
            Brush.verticalGradient(
                listOf(
                    Color.Black.copy(alpha = 0.08f),
                    Color.Black.copy(alpha = 0.12f),
                    Color.Black.copy(alpha = 0.18f),
                )
            )
        )
    }
}

/**
 * Fades the list out at its top and bottom edges. The list sits over the
 * wallpaper, so painting a background-coloured gradient over it can't work;
 * instead the content's own alpha is masked (DstIn) inside an offscreen layer.
 */
private fun Modifier.fadingEdge(): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val fadeHeight = 32.dp.toPx()
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Transparent, Color.Black),
                startY = 0f,
                endY = fadeHeight,
            ),
            topLeft = Offset.Zero,
            size = Size(size.width, fadeHeight),
            blendMode = BlendMode.DstIn,
        )
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Black, Color.Transparent),
                startY = size.height - fadeHeight,
                endY = size.height,
            ),
            topLeft = Offset(0f, size.height - fadeHeight),
            size = Size(size.width, fadeHeight),
            blendMode = BlendMode.DstIn,
        )
    }
