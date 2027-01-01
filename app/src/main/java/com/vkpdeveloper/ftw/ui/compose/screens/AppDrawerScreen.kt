package com.vkpdeveloper.ftw.ui.compose.screens

import android.content.res.Configuration
import android.os.Process
import android.view.Gravity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.togetherWith
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.ui.platform.LocalContext
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.ComposerAction
import com.vkpdeveloper.ftw.ui.compose.screens.chatgpt.ComposerButton
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_BOTTOM_MARGIN
import com.vkpdeveloper.ftw.ui.compose.screens.home.DOCK_HEIGHT
import com.vkpdeveloper.ftw.ui.compose.screens.home.SEARCH_ICON_SIZE
import com.vkpdeveloper.ftw.ui.compose.screens.home.searchLabelStyle
import com.vkpdeveloper.ftw.ui.compose.screens.home.dockSurface
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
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
import androidx.compose.ui.unit.offset
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.AppModel
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.ui.compose.gesture.FtwGestures
import com.vkpdeveloper.ftw.ui.compose.gesture.ftwGestures
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.AppDrawerState
import com.vkpdeveloper.ftw.ui.compose.screens.home.AppSheet
import com.vkpdeveloper.ftw.ui.compose.screens.home.AppSheetTarget
import com.vkpdeveloper.ftw.ui.compose.screens.home.SearchMarks
import com.vkpdeveloper.ftw.ui.compose.screens.home.LinkSheet
import com.vkpdeveloper.ftw.ui.compose.screens.home.ShortcutSheet
import com.vkpdeveloper.ftw.ui.compose.screens.home.SaveLinkSheet
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.LinkRow
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.ShortcutRow
import com.vkpdeveloper.ftw.links.SavedLink
import com.vkpdeveloper.ftw.shortcuts.PinnedShortcut
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.AppRow
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.AskAiRow
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.CalculatorRow
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.ContactRow
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.CurrencyRow
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.SettingsRow
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.ClipboardImageRow
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.TwoLineRow
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.formatRelative
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.backBeforeKeyboard
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.rememberKeyboardMotion
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.Role
import com.vkpdeveloper.ftw.ui.compose.glass.GlassScaffold
import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.glass.glassPress
import com.vkpdeveloper.ftw.ui.compose.screens.appdrawer.glassLight
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppDrawerScreen(
    state: AppDrawerState,
    flag: Int,
    appLabelGravity: Int,
    canRename: Boolean,
    autoShowKeyboard: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onQuerySubmit: (String) -> Unit,
    onRenameClick: (String) -> Unit,
    onAppClick: (AppModel) -> Unit,
    essentialSlotOf: (AppModel) -> Int?,
    onAppToggleEssential: (AppSheetTarget) -> Unit,
    searchMarksOf: (AppModel) -> SearchMarks?,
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
    onChatGptNewChatClick: () -> Unit,
    onChatGptHistoryClick: () -> Unit,
    onSubscriptionsClick: (SearchResult.SubscriptionsList) -> Unit,
    onSubscriptionsBackClick: () -> Unit,
    onPhoneCallClick: (SearchResult.PhoneCall) -> Unit,
    onWhatsAppClick: (SearchResult.WhatsApp) -> Unit,
    onQuickLogClick: (SearchResult.QuickLog) -> Unit,
    onWorkoutSuggestionClick: (SearchResult.WorkoutSuggestion) -> Unit,
    onLinkClick: (SavedLink) -> Unit,
    onShortcutClick: (PinnedShortcut) -> Unit,
    /** A link or shortcut was saved, edited, removed or moved on or off home. */
    onHomeChanged: () -> Unit,
    onOverScrollExit: () -> Unit,
    onKeyboardHidden: () -> Unit,
    onAiSend: (String) -> Unit,
    onWebSearch: (String) -> Unit,
    /** What Enter does for this query and these results ("↵ Open Maps"), shown at the end of the field. Null hides it. */
    enterLabelOf: (String, List<SearchResult>) -> String?,
    /** The empty field's placeholder in launch search: "Search", or a "Try: …" example for new installs. */
    launchHint: String,
    // Set once a message was sent to the AI: the chat takes over the page.
    chat: (@Composable () -> Unit)?,
) {
    val results by state.searchResults.collectAsState()
    // Final safety net: drop any item whose composite LazyColumn key has
    // already been seen. The individual sources (apps, shortcuts, deeplinks,
    // system commands, ...) build their own ids, but the drawer merges them
    // all and a single collision would crash the whole screen on draw.
    // Cheaper to filter here than to chase every upstream producer. Keys are
    // built once per result list, not again on every layout pass.
    val keyedResults = remember(results) {
        val seenKeys = HashSet<Any>(results.size)
        results.mapNotNull { item -> itemKey(item).takeIf(seenKeys::add)?.let { it to item } }
    }
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    val horizontalPadding = if (isLandscape) 56.dp else 0.dp
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    var sheetTarget by remember { mutableStateOf<AppSheetTarget?>(null) }
    var linkSheet by remember { mutableStateOf<SavedLink?>(null) }
    var shortcutSheet by remember { mutableStateOf<PinnedShortcut?>(null) }
    var saveLinkUrl by remember { mutableStateOf<String?>(null) }
    val sheetOpen = sheetTarget != null || linkSheet != null || shortcutSheet != null || saveLinkUrl != null
    BackHandler(enabled = sheetOpen) {
        sheetTarget = null
        linkSheet = null
        shortcutSheet = null
        saveLinkUrl = null
    }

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

    // Results fade in and rise on the first frame, never waiting on the
    // keyboard: it can take anywhere from a few frames to seconds (a cold
    // start). Whenever it does come, the bar rides up on it and the list's top
    // rows slide away under the top edge (see the column below).
    val density = LocalDensity.current
    val keyboard = rememberKeyboardMotion()
    val reveal = remember { Animatable(0f) }
    // The keyboard's lift when closing began; null while search is open.
    var closingFrom by remember { mutableStateOf<Int?>(null) }
    // 0..1, how much of the results show. Read only in draw lambdas.
    val shown: () -> Float = {
        val from = closingFrom
        // Share of the keyboard's ride down still to go. With no keyboard to
        // ride (or still open) it stays 1 and the page crossfades to home.
        val rideLeft = if (from == null || from == 0) 1f else keyboard.lift(density).toFloat() / from
        (reveal.value * rideLeft).coerceIn(0f, 1f)
    }

    LaunchedEffect(Unit) {
        if (autoShowKeyboard) focusRequester.requestFocus()
        reveal.animateTo(1f, REVEAL_SPEC)
    }

    // Closing rides the keyboard down: it carries the bar back to where the
    // home pill sits while the results fade, and only then does the page
    // leave, crossfading into home around the bar.
    val currentOnExit by rememberUpdatedState(onOverScrollExit)
    val close: () -> Unit = {
        if (closingFrom == null) {
            closingFrom = keyboard.lift(density)
            if (keyboard.isUp(density)) keyboardController?.hide()
        }
    }
    // The keyboard would take Back for itself and leave search open behind
    // it. While it's up (or riding down), Back closes search in one go.
    val keyboardHeadingUp by remember(keyboard, density) {
        derivedStateOf { keyboard.isUp(density) }
    }
    val backClosesSearch = chat == null && !sheetOpen && (keyboardHeadingUp || closingFrom != null)
    LaunchedEffect(closingFrom) {
        if (closingFrom == null) return@LaunchedEffect
        withTimeoutOrNull(KEYBOARD_HIDE_WAIT_MS) {
            snapshotFlow { keyboard.lift(density) == 0 }.first { it }
        }
        currentOnExit()
    }

    // Best match sits at index 0, which the reversed list draws right above
    // the search bar; keep it in view as results change.
    LaunchedEffect(results) {
        if (results.isNotEmpty()) {
            listState.scrollToItem(0)
        }
    }

    // Dragging the results means the user is browsing, not typing: make room.
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) keyboardController?.hide()
        }
    }

    // Pulling down once the list has nothing more above closes search. The
    // list is reversed, so "more above" is the forward direction.
    val nestedScrollConnection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput &&
                    available.y > 10f &&
                    !listState.canScrollForward
                ) {
                    close()
                }
                return Offset.Zero
            }
        }
    }

    val glass = isGlass
    Box(
        modifier = Modifier
            .fillMaxSize()
            // Plain black, same as home; search no longer shows the wallpaper.
            // Glass: the wallpaper shows through instead.
            .then(if (glass) Modifier else Modifier.background(Color.Black))
            // Swipe-down-to-close from anywhere the list doesn't consume:
            // the search bar and, when results are short, the empty space
            // above them. ftwGestures only counts unconsumed motion, so list
            // scrolls never reach this; the nested-scroll connection above
            // covers pulls that start inside the list. Off in a chat, where
            // a pull at the top of a reply would throw it away mid-read.
            .ftwGestures(FtwGestures(onSwipeDown = if (chat == null) close else null))
            .backBeforeKeyboard(enabled = backClosesSearch, onBack = close)
    ) {
        // The chat's composer sits exactly where the search bar was, so the
        // swap reads as the same bar staying put while the page changes.
        AnimatedContent(
            targetState = chat,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { fadeIn(tween(CHAT_SWAP_MS)) togetherWith fadeOut(tween(CHAT_SWAP_MS)) using null },
            contentKey = { it != null },
            label = "searchToChat",
        ) { chatContent ->
            if (chatContent != null) {
                chatContent()
                return@AnimatedContent
            }
            val chatSwap = transition
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    // Edge-to-edge window: the search bar sits on the
                    // keyboard, or above the navigation bar without one. Laid
                    // out where the keyboard is this frame, so the list is
                    // always exactly as tall as the room left: the best match
                    // stays on the bar and the top rows slide under the top
                    // fade as the keyboard rises, however late it starts.
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .layout { measurable, constraints ->
                        val lift = keyboard.lift(this)
                        val placeable = measurable.measure(constraints.offset(vertical = -lift))
                        layout(placeable.width, placeable.height + lift) { placeable.place(0, 0) }
                    },
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(top = statusTop + 16.dp)
                        .padding(horizontal = horizontalPadding)
                        .fadingEdge(
                            // While search and chat swap, the other page shows behind the list.
                            onBlack = { !glass && chatSwap.currentState == chatSwap.targetState },
                        ) {
                            alpha = shown()
                            translationY = (1f - alpha) * RESULTS_RISE.toPx()
                        }
                ) {
                    LazyColumn(
                        state = listState,
                        reverseLayout = true,
                        contentPadding = PaddingValues(vertical = 12.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .nestedScroll(nestedScrollConnection),
                    ) {
                        items(
                            count = keyedResults.size,
                            key = { keyedResults[it].first },
                            // Row layouts differ by result type; reuse only like with like.
                            contentType = { keyedResults[it].second.javaClass },
                        ) { index ->
                            val item = keyedResults[index].second
                            Box(
                                modifier = Modifier.animateItem(
                                    fadeInSpec = null,
                                    fadeOutSpec = null,
                                    // Stiff enough that rows track list changes
                                    // quickly, instead of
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
                                    glass = glass,
                                    appLabelGravity = appLabelGravity,
                                    flag = flag,
                                    onAppClick = onAppClick,
                                    onAppLongClick = { app ->
                                        keyboardController?.hide()
                                        sheetTarget = AppSheetTarget(app, essentialSlotOf(app), fromEssentials = false)
                                    },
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
                                    onChatGptNewChatClick = onChatGptNewChatClick,
                                    onChatGptHistoryClick = onChatGptHistoryClick,
                                    onSubscriptionsClick = onSubscriptionsClick,
                                    onSubscriptionsBackClick = onSubscriptionsBackClick,
                                    onPhoneCallClick = onPhoneCallClick,
                                    onWhatsAppClick = onWhatsAppClick,
                                    onQuickLogClick = onQuickLogClick,
                                    onWorkoutSuggestionClick = onWorkoutSuggestionClick,
                                    onLinkClick = onLinkClick,
                                    onLinkLongClick = {
                                        keyboardController?.hide()
                                        linkSheet = it
                                    },
                                    onShortcutClick = onShortcutClick,
                                    onShortcutLongClick = {
                                        keyboardController?.hide()
                                        shortcutSheet = it
                                    },
                                    onSaveLinkClick = { saveLinkUrl = it.url },
                                    onAskAiClick = { ask ->
                                        if (ask.prompt.isBlank()) onChatGptNewChatClick() else onAiSend(ask.prompt)
                                    },
                                )
                            }
                        }
                    }
                    // Nothing matched and Ponshi isn't offered: say so, rather than a blank page.
                    val typed = textFieldValue.text
                    if (keyedResults.isEmpty() && typed.isNotBlank() &&
                        flag == com.vkpdeveloper.ftw.data.Constants.FLAG_LAUNCH_APP &&
                        !state.clipboardMode && !state.subscriptionsMode
                    ) {
                        NoMatch(onWebSearch = { onWebSearch(typed.trim()) }, glass = glass, modifier = Modifier.align(Alignment.BottomCenter))
                    }
                }

                SearchBar(
                    value = textFieldValue,
                    onValueChange = { newValue ->
                        textFieldValue = newValue
                        if (newValue.text != query) {
                            onQueryChange(newValue.text)
                        }
                    },
                    hint = if (flag == com.vkpdeveloper.ftw.data.Constants.FLAG_LAUNCH_APP) launchHint else "Choose an app",
                    focusRequester = focusRequester,
                    onFocusRequest = {
                        if (closingFrom == null) {
                            focusRequester.requestFocus()
                            keyboardController?.show()
                        }
                    },
                    onSubmit = { onQuerySubmit(textFieldValue.text) },
                    renameLabel = if (canRename && textFieldValue.text.isNotBlank()) stringResource(R.string.rename) else null,
                    onRename = { onRenameClick(textFieldValue.text) },
                    onClose = close,
                    enterLabel = if (flag == com.vkpdeveloper.ftw.data.Constants.FLAG_LAUNCH_APP && !state.clipboardMode && !state.subscriptionsMode) {
                        // Recomputed as the query and its results change.
                        val typedNow = textFieldValue.text
                        remember(typedNow, results) { enterLabelOf(typedNow, results) }
                    } else null,
                    glass = glass,
                    modifier = Modifier
                        .padding(horizontal = 20.dp + horizontalPadding)
                        .padding(top = 8.dp, bottom = DOCK_BOTTOM_MARGIN),
                )
            }

        }

        // Same long-press sheet as home. Drawn last so it covers the results
        // and the search bar.
        AnimatedContent(
            targetState = sheetTarget,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { EnterTransition.None togetherWith ExitTransition.None using null },
            label = "appSheet",
        ) { target ->
            target?.let { current ->
                val app = current.app
                AppSheet(
                    target = current,
                    onDismiss = { sheetTarget = null },
                    onToggleEssential = {
                        onAppToggleEssential(current)
                        sheetTarget = null
                    },
                    onRename = {
                        onAppLongClickRename(app, it)
                        sheetTarget = null
                    },
                    onInfo = {
                        sheetTarget = null
                        onAppLongClickInfo(app)
                    },
                    onUninstall = {
                        sheetTarget = null
                        onAppLongClickDelete(app)
                    },
                    onSetAliases = {
                        onAppLongClickSetAlias(app, it)
                        sheetTarget = null
                    },
                    search = searchMarksOf(app)?.let { marks ->
                        SearchMarks(
                            pinned = marks.pinned,
                            neverSuggest = marks.neverSuggest,
                            onTogglePin = {
                                marks.onTogglePin()
                                sheetTarget = null
                            },
                            onToggleNeverSuggest = {
                                marks.onToggleNeverSuggest()
                                sheetTarget = null
                            },
                        )
                    },
                )
            }
        }

        AnimatedContent(
            targetState = linkSheet,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { EnterTransition.None togetherWith ExitTransition.None using null },
            label = "linkSheet",
        ) { target ->
            target?.let { link ->
                LinkSheet(link = link, onDismiss = { linkSheet = null }, onHomeChanged = onHomeChanged)
            }
        }

        AnimatedContent(
            targetState = shortcutSheet,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { EnterTransition.None togetherWith ExitTransition.None using null },
            label = "shortcutSheet",
        ) { target ->
            target?.let { shortcut ->
                ShortcutSheet(shortcut = shortcut, onDismiss = { shortcutSheet = null }, onHomeChanged = onHomeChanged)
            }
        }

        AnimatedContent(
            targetState = saveLinkUrl,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { EnterTransition.None togetherWith ExitTransition.None using null },
            label = "saveLinkSheet",
        ) { target ->
            target?.let { url ->
                val context = LocalContext.current
                SaveLinkSheet(
                    url = url,
                    onDismiss = { saveLinkUrl = null },
                    onSaved = { link ->
                        saveLinkUrl = null
                        // The pasted URL has done its job: start the next search empty.
                        textFieldValue = TextFieldValue("")
                        onQueryChange("")
                        onHomeChanged()
                        // The search is cleared, so say it worked.
                        context.showToast("${link.name} saved")
                    },
                )
            }
        }
    }
}

/**
 * Glass: search draws over the wallpaper instead of black. Search is always
 * dark ink (see AppDrawerFragment), so the glass is told it is night too,
 * whatever the system theme, or light glass would sit under white text.
 */
@Composable
fun AppDrawerBackdrop(content: @Composable () -> Unit) {
    if (isGlass) {
        val base = LocalConfiguration.current
        val night = remember(base) {
            Configuration(base).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
            }
        }
        CompositionLocalProvider(LocalConfiguration provides night) {
            GlassScaffold(Modifier.fillMaxSize()) { content() }
        }
    } else {
        content()
    }
}

/**
 * Same shape as the home dock's search pill, so opening search reads as the
 * pill coming alive: search field on the left, a round close button beside it.
 * Icon, hint and sizes match the pill exactly, so the two can crossfade in
 * place without a visible shift.
 */
@Composable
private fun SearchBar(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    hint: String,
    focusRequester: FocusRequester,
    onFocusRequest: () -> Unit,
    onSubmit: () -> Unit,
    renameLabel: String?,
    onRename: () -> Unit,
    onClose: () -> Unit,
    enterLabel: String?,
    glass: Boolean,
    modifier: Modifier = Modifier,
) {
    val textStyle = searchLabelStyle()
    val fieldSource = remember { MutableInteractionSource() }
    var focused by remember { mutableStateOf(false) }
    // Glass: a focused field grows a touch and lights up, like iOS search.
    val focusScale by animateFloatAsState(
        targetValue = if (glass && focused) 1.025f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow),
        label = "searchFocusScale",
    )
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .height(DOCK_HEIGHT)
                .then(
                    if (glass) {
                        Modifier
                            .graphicsLayer {
                                scaleX = focusScale
                                scaleY = focusScale
                            }
                            .glassPress(fieldSource, pressedScale = 1.04f)
                            .glass(
                                cornerRadius = DOCK_HEIGHT,
                                tint = glassLight(fieldSource, rest = 0.08f, lit = 0.16f, forceLit = focused),
                            )
                    } else {
                        Modifier
                            .clip(CircleShape)
                            .background(dockSurface())
                    },
                )
                .clickable(
                    interactionSource = fieldSource,
                    indication = null,
                    onClick = onFocusRequest,
                )
                .padding(start = (DOCK_HEIGHT - SEARCH_ICON_SIZE) / 2, end = if (renameLabel != null) 4.dp else 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_hi_search),
                contentDescription = null,
                tint = FtwTheme.colors.primary.copy(alpha = 0.6f),
                modifier = Modifier.size(SEARCH_ICON_SIZE),
            )
            Spacer(Modifier.width(10.dp))
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = textStyle.copy(color = FtwTheme.colors.primary),
                cursorBrush = SolidColor(FtwTheme.colors.primary),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Search,
                ),
                keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                modifier = Modifier
                    .weight(1f)
                    .focusRequester(focusRequester)
                    .then(if (glass) Modifier.onFocusChanged { focused = it.isFocused } else Modifier),
                decorationBox = { innerTextField ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (value.text.isEmpty()) {
                            FtwText(text = hint, style = textStyle, alpha = 0.55f, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        innerTextField()
                    }
                },
            )
            // What Enter will do, before it does it (S-01).
            if (enterLabel != null && value.text.isNotEmpty()) {
                FtwText(
                    text = enterLabel,
                    style = FtwTheme.typography.textSmall,
                    alpha = 0.55f,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .widthIn(max = 150.dp),
                )
            }
            if (renameLabel != null) {
                val renameSource = remember { MutableInteractionSource() }
                Box(
                    modifier = if (glass) {
                        Modifier
                            .glassPress(renameSource)
                            .glass(cornerRadius = 22.dp, tint = glassLight(renameSource, rest = 0.10f, lit = 0.20f))
                            .clickable(interactionSource = renameSource, indication = null, onClick = onRename)
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    } else {
                        Modifier
                            .clip(CircleShape)
                            .clickable(onClick = onRename)
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    },
                ) {
                    FtwText(text = renameLabel, style = FtwTheme.typography.textSmallBold, maxLines = 1)
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        if (glass) GlassComposerButton(ComposerAction.CLOSE, onClose) else ComposerButton(ComposerAction.CLOSE, onClick = onClose)
    }
}

/**
 * Glass twin of [ComposerButton] for search: a round glass lens beside the
 * field. Close is clear glass; Send fills with ink, so the one thing ready
 * to act on still stands out.
 */
@Composable
private fun GlassComposerButton(action: ComposerAction, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val filled = action == ComposerAction.SEND
    val light = glassLight(source, rest = 0.08f, lit = 0.18f)
    val tint by animateColorAsState(
        if (filled) FtwTheme.colors.primary.copy(alpha = 0.92f) else light,
        tween(GLASS_MORPH_MS),
        label = "glassComposerTint",
    )
    val iconTint by animateColorAsState(
        if (filled) FtwTheme.colors.primaryInverse else FtwTheme.colors.primary.copy(alpha = 0.85f),
        tween(GLASS_MORPH_MS),
        label = "glassComposerIcon",
    )
    Box(
        modifier = Modifier
            .size(DOCK_HEIGHT)
            .glassPress(source, pressedScale = 1.1f)
            .glass(cornerRadius = DOCK_HEIGHT, tint = tint)
            .clickable(
                interactionSource = source,
                indication = null,
                onClickLabel = action.label,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = action,
            transitionSpec = {
                (fadeIn(tween(GLASS_MORPH_MS)) + scaleIn(spring(dampingRatio = 0.6f), initialScale = 0.6f)) togetherWith
                    (fadeOut(tween(GLASS_MORPH_MS / 2)) + scaleOut(tween(GLASS_MORPH_MS), targetScale = 0.6f)) using
                    SizeTransform(clip = false)
            },
            label = "glassComposerIcon",
        ) { shown ->
            Icon(
                painter = painterResource(shown.icon),
                contentDescription = shown.label,
                tint = iconTint,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private const val GLASS_MORPH_MS = 220

@Composable
private fun ResultRow(
    item: SearchResult,
    index: Int,
    glass: Boolean,
    appLabelGravity: Int,
    flag: Int,
    onAppClick: (AppModel) -> Unit,
    onAppLongClick: (AppModel) -> Unit,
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
    onChatGptNewChatClick: () -> Unit,
    onChatGptHistoryClick: () -> Unit,
    onSubscriptionsClick: (SearchResult.SubscriptionsList) -> Unit,
    onSubscriptionsBackClick: () -> Unit,
    onPhoneCallClick: (SearchResult.PhoneCall) -> Unit,
    onWhatsAppClick: (SearchResult.WhatsApp) -> Unit,
    onQuickLogClick: (SearchResult.QuickLog) -> Unit,
    onWorkoutSuggestionClick: (SearchResult.WorkoutSuggestion) -> Unit,
    onLinkClick: (SavedLink) -> Unit,
    onLinkLongClick: (SavedLink) -> Unit,
    onShortcutClick: (PinnedShortcut) -> Unit,
    onShortcutLongClick: (PinnedShortcut) -> Unit,
    onSaveLinkClick: (SearchResult.SaveLink) -> Unit,
    onAskAiClick: (SearchResult.AskAi) -> Unit,
) {
    when (item) {
        is SearchResult.Shortcut -> ShortcutRow(
            shortcut = item.shortcut,
            appLabelGravity = appLabelGravity,
            onClick = { onShortcutClick(item.shortcut) },
            onLongClick = { onShortcutLongClick(item.shortcut) },
        )
        is SearchResult.Link -> LinkRow(
            link = item.link,
            appLabelGravity = appLabelGravity,
            onClick = { onLinkClick(item.link) },
            onLongClick = { onLinkLongClick(item.link) },
        )
        is SearchResult.SaveLink -> TwoLineRow(
            title = "Save as link",
            subtitle = item.url.substringAfter("://"),
            appLabelGravity = appLabelGravity,
            onClick = { onSaveLinkClick(item) },
            iconRes = R.drawable.ic_link,
        )
        is SearchResult.App -> {
            val appModel = AppModel(
                appLabel = item.appLabel,
                key = null,
                appPackage = item.appPackage,
                activityClassName = item.activityClassName,
                isNew = false,
                user = item.user
            )
            AppRow(
                app = item,
                appLabelGravity = appLabelGravity,
                isOtherProfile = item.user != Process.myUserHandle(),
                onClick = { onAppClick(appModel) },
                onLongClick = { onAppLongClick(appModel) },
                highlight = glass && index == 0,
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
        is SearchResult.ClipboardItem -> if (item.image != null) {
            ClipboardImageRow(
                item = item,
                appLabelGravity = appLabelGravity,
                onClick = { onClipboardItemClick(item) },
                onLongClick = { onClipboardItemDelete(item) },
            )
        } else {
            TwoLineRow(
                title = item.text.replace('\n', ' ').trim().take(120),
                subtitle = formatRelative(item.timestamp),
                appLabelGravity = appLabelGravity,
                onClick = { onClipboardItemClick(item) },
                onLongClick = { onClipboardItemDelete(item) },
            )
        }
        is SearchResult.ChatGptNewChat -> TwoLineRow(
            title = "New chat with ${Prefs(LocalContext.current).chatGptBotName}",
            subtitle = "AI assistant",
            appLabelGravity = appLabelGravity,
            onClick = onChatGptNewChatClick,
        )
        is SearchResult.ChatGptHistory -> TwoLineRow(
            title = "${Prefs(LocalContext.current).chatGptBotName} chats",
            subtitle = "Past conversations",
            appLabelGravity = appLabelGravity,
            onClick = onChatGptHistoryClick,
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
        is SearchResult.AskAi -> AskAiRow(
            prompt = item.prompt,
            appLabelGravity = appLabelGravity,
            onClick = { onAskAiClick(item) },
            onOpenHistory = onChatGptHistoryClick,
        )
    }
}

private fun itemKey(item: SearchResult): Any = when (item) {
    is SearchResult.App -> "app:${item.appPackage}|${item.user}"
    is SearchResult.Contact -> "contact:${item.phoneNumber}"
    is SearchResult.Link -> "link:${item.link.id}"
    is SearchResult.Shortcut -> "${item.shortcut.key}|${item.shortcut.user}"
    is SearchResult.SaveLink -> "savelink"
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
    is SearchResult.ChatGptNewChat -> "chatgpt:new"
    is SearchResult.ChatGptHistory -> "chatgpt:history"
    is SearchResult.SubscriptionsList -> "subs:list"
    is SearchResult.SubscriptionsBack -> "subs:back"
    is SearchResult.SubscriptionItem -> "subs:item:${item.name}"
    is SearchResult.PhoneCall -> "phonecall:${item.e164}"
    is SearchResult.WhatsApp -> "whatsapp:${item.e164}"
    is SearchResult.QuickLog -> "quicklog:${item.kind}"
    is SearchResult.WorkoutSuggestion -> "workoutsug:${item.exercise}"
    is SearchResult.AskAi -> "askai"
}

private const val CHAT_SWAP_MS = 180

/** Results fade in and rise over this as search opens. */
private val REVEAL_SPEC = tween<Float>(durationMillis = 220, easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f))

/** How far results rise as they fade in, and sink as they fade out. */
private val RESULTS_RISE = 24.dp

/** Longest wait for the keyboard to finish going down before search closes anyway. */
private const val KEYBOARD_HIDE_WAIT_MS = 1000L

/**
 * Fades the list out at its top and bottom edges. Over the wallpaper or another
 * page, painting a background-coloured gradient can't work; there the content's
 * own alpha is masked (DstIn) inside an offscreen layer. While [onBlack] says
 * there is only black behind the list, black gradients over it look the same and
 * need no offscreen layer. It is read while drawing, so a change never recomposes.
 * [layer] can set more properties on that same layer, such as an alpha, which
 * then costs no second offscreen pass.
 */
internal fun Modifier.fadingEdge(
    onBlack: () -> Boolean = { false },
    layer: GraphicsLayerScope.() -> Unit = {},
): Modifier = this
    .graphicsLayer {
        layer()
        if (onBlack()) {
            // An offscreen layer cuts its content to these bounds by itself.
            clip = true
        } else {
            compositingStrategy = CompositingStrategy.Offscreen
        }
    }
    .drawWithCache {
        val covers = onBlack()
        val edge = if (covers) Color.Black else Color.Transparent
        val inner = if (covers) Color.Transparent else Color.Black
        val blendMode = if (covers) BlendMode.SrcOver else BlendMode.DstIn
        val fadeHeight = 32.dp.toPx()
        val fadeSize = Size(size.width, fadeHeight)
        val bottomStart = size.height - fadeHeight
        val top = Brush.verticalGradient(listOf(edge, inner), startY = 0f, endY = fadeHeight)
        val bottom = Brush.verticalGradient(listOf(inner, edge), startY = bottomStart, endY = size.height)
        onDrawWithContent {
            drawContent()
            drawRect(top, topLeft = Offset.Zero, size = fadeSize, blendMode = blendMode)
            drawRect(bottom, topLeft = Offset(0f, bottomStart), size = fadeSize, blendMode = blendMode)
        }
    }

@Composable
private fun NoMatch(onWebSearch: () -> Unit, glass: Boolean, modifier: Modifier = Modifier) {
    val source = remember { MutableInteractionSource() }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.fillMaxWidth().padding(bottom = 24.dp),
    ) {
        FtwText(text = "Nothing on this phone", style = FtwTheme.typography.textSmall, alpha = 0.5f)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = if (glass) {
                Modifier
                    .padding(top = 10.dp)
                    .glassPress(source)
                    .glass(cornerRadius = 24.dp, tint = glassLight(source, rest = 0.08f, lit = 0.18f))
                    .clickable(interactionSource = source, indication = null, onClick = onWebSearch)
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            } else {
                Modifier
                    .padding(top = 6.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onWebSearch)
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            },
        ) {
            FtwText(text = "Search the web", style = FtwTheme.typography.appName)
            Icon(
                painter = painterResource(R.drawable.ic_arrow_up_right),
                contentDescription = null,
                tint = FtwTheme.colors.primary,
                modifier = Modifier.padding(start = 6.dp).size(20.dp),
            )
        }
    }
}
