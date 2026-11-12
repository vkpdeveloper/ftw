package com.vkpdeveloper.ftw.ui.compose.screens.home

import android.app.Activity
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.RemoteViews
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.ui.compose.screens.settings.GroupLabel
import com.vkpdeveloper.ftw.ui.compose.screens.settings.PillButton
import com.vkpdeveloper.ftw.ui.compose.screens.settings.Segmented
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsCard
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsItem
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SettingsNote
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SheetField
import com.vkpdeveloper.ftw.ui.compose.screens.settings.SwitchRow
import com.vkpdeveloper.ftw.ui.compose.screens.settings.cardColor
import com.vkpdeveloper.ftw.ui.compose.screens.settings.dimColor
import com.vkpdeveloper.ftw.ui.compose.screens.settings.rowStyle
import com.vkpdeveloper.ftw.ui.compose.screens.settings.subStyle
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetAction
import com.vkpdeveloper.ftw.widgets.InkFilter
import com.vkpdeveloper.ftw.widgets.WidgetColors
import com.vkpdeveloper.ftw.widgets.WidgetLook
import com.vkpdeveloper.ftw.widgets.WidgetPlacement
import com.vkpdeveloper.ftw.widgets.WidgetViewLook
import com.vkpdeveloper.ftw.widgets.WidgetsLab
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.glass.glassPress
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val PAGE_PADDING = 16.dp
private val WIDGET_SHAPE = RoundedCornerShape(20.dp)
private val WIDGET_PADDING = 12.dp
/** Glass widgets: iOS-style big continuous corners. */
private val GLASS_WIDGET_RADIUS = 30.dp
private val GLASS_WIDGET_SHAPE = RoundedCornerShape(GLASS_WIDGET_RADIUS)
private const val PREVIEW_SCALE = 0.7f
/** The sheet's own height above and below the picker's list: gap, handle, title, search field and padding. */
private val PICKER_CHROME = 200.dp
private val PICKER_MIN_LIST = 240.dp

/**
 * The Widgets view (Settings > Labs). Says so until widgets are added; while
 * [editing], widgets drag into a new order and a tap opens one's look, size
 * and Remove. Widgets are real app widgets hosted by [WidgetsLab].
 * A page long enough to scroll owns vertical drags, so pulling up past its
 * end calls [onPullUpAtBottom] in place of home's swipe up.
 */
@Composable
fun WidgetsPage(editing: Boolean, topInset: Dp, bottomInset: Dp, onPullUpAtBottom: (() -> Unit)?) {
    val context = LocalContext.current
    val placements by WidgetsLab.placements.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf(false) }
    var openId by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(editing) {
        if (!editing) {
            picking = false
            openId = null
        }
    }
    val dark = isDarkInk()
    val ink = FtwTheme.colors.primary.toArgb()
    val background = FtwTheme.colors.primaryInverse.toArgb()
    val typeface = rememberFtwTypeface()
    val glass = isGlass

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val cell = (maxWidth - PAGE_PADDING * 2) / WidgetLook.COLUMNS
        if (placements.isEmpty()) {
            HomeEmptyState(
                icon = R.drawable.ic_hi_widgets,
                title = "No widgets yet",
                action = "Add widget",
                onAction = { picking = true },
                modifier = Modifier.align(Alignment.Center),
                actionModifier = if (glass) Modifier.glass(cornerRadius = 100.dp) else Modifier,
            )
        } else {
            val scroll = rememberScrollState()
            val pullUp = rememberPullPastEnds(scroll, onPullDown = null, onPullUp = onPullUpAtBottom)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(pullUp)
                    // Only when it overflows, so home's swipes still work on a short page.
                    .verticalScroll(scroll, enabled = scroll.maxValue > 0)
                    .padding(top = topInset, bottom = bottomInset)
                    .padding(horizontal = PAGE_PADDING),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ReorderableColumn(
                    items = placements,
                    keyOf = { it.id },
                    editing = editing,
                    onReorder = { WidgetsLab.reorder(context, it) },
                    verticalArrangement = Arrangement.Top,
                    horizontalAlignment = Alignment.CenterHorizontally,
                    rowSpacing = if (glass) 8.dp else 6.dp,
                    rowShape = if (glass) GLASS_WIDGET_SHAPE else WIDGET_SHAPE,
                    modifier = Modifier.fillMaxWidth(),
                ) { placement, _, rowModifier ->
                    val look = remember(placement.colors, placement.font, dark, ink, background, typeface) {
                        WidgetViewLook(
                            colorResources = if (placement.colors == WidgetColors.MATCH) {
                                WidgetLook.colorResources(context, dark, ink, background)
                            } else null,
                            inkFilter = if (placement.colors == WidgetColors.INK) InkFilter(ink, background) else null,
                            typeface = if (placement.font) typeface else null,
                        )
                    }
                    WidgetCell(
                        placement = placement,
                        cell = cell,
                        dark = dark,
                        look = look,
                        editing = editing,
                        onOpen = { openId = placement.id },
                        modifier = rowModifier,
                    )
                }
                if (editing) {
                    Spacer(Modifier.height(18.dp))
                    if (glass) {
                        GlassCapsuleButton(text = "Add widget", onClick = { picking = true })
                    } else {
                        EditHomePrompt(onClick = { picking = true }, text = "Add widget")
                    }
                }
            }
        }
        if (picking) {
            WidgetPicker(
                cell = cell,
                dark = dark,
                onDismiss = { picking = false },
                onPick = { info, spanX, spanY ->
                    picking = false
                    context.activity()?.let { WidgetsLab.startAdd(it, info, spanX, spanY) }
                },
            )
        }
        val open = placements.firstOrNull { it.id == openId }
        if (open != null) WidgetSheet(open, cell, onDismiss = { openId = null })
    }
}

@Composable
private fun WidgetCell(
    placement: WidgetPlacement,
    cell: Dp,
    dark: Boolean,
    look: WidgetViewLook,
    editing: Boolean,
    onOpen: () -> Unit,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val info = remember(placement.id) { AppWidgetManager.getInstance(context).getAppWidgetInfo(placement.id) }
    val spans = remember(info, cell) { info?.let { WidgetLook.spans(it, density, cell.value) } }
    val spanX = spans?.first?.clamp(placement.spanX) ?: placement.spanX
    val spanY = spans?.second?.clamp(placement.spanY) ?: placement.spanY
    val inset = if (placement.padding) WIDGET_PADDING else 0.dp
    val width = cell * spanX
    val height = cell * spanY
    val glass = isGlass
    val press = remember { MutableInteractionSource() }
    // Glass: the widget sits in a glass frame, clipped to big corners, with
    // the rim light drawn over the widget so opaque widgets still get it.
    val frame = if (glass) {
        Modifier
            .then(if (editing) Modifier.glassPress(press, pressedScale = 1.03f) else Modifier)
            .glass(cornerRadius = GLASS_WIDGET_RADIUS)
            .clip(GLASS_WIDGET_SHAPE)
            .glassRim(GLASS_WIDGET_RADIUS, isDarkInk())
    } else {
        Modifier
    }

    Box(modifier = modifier.size(width, height).then(frame)) {
        if (info == null) {
            FtwText(
                text = "Can't load this widget",
                style = rowStyle(),
                color = dimColor(),
                modifier = Modifier.align(Alignment.Center),
            )
        } else {
            // A new look means a fresh view: color tokens and the filter are set before the first update.
            key(look) {
                AndroidView(
                    factory = { ctx ->
                        WidgetsLab.host(ctx).createView(WidgetContext(ctx, dark), placement.id, info, look)
                    },
                    update = { view -> view.reportSize((width - inset * 2).value, (height - inset * 2).value) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(inset),
                )
            }
        }
        // While editing the widget takes no touches; a tap opens its sheet.
        if (editing) {
            Box(
                Modifier
                    .matchParentSize()
                    .clickable(
                        interactionSource = press,
                        indication = if (glass) null else LocalIndication.current,
                        onClickLabel = "Edit widget",
                        onClick = onOpen,
                    ),
            )
            // Glass: a small capsule grip that swells with the press, so the
            // card reads as something to pick up and move.
            if (glass) {
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 8.dp)
                        .glassPress(press, pressedScale = 1.25f)
                        .size(width = 40.dp, height = 6.dp)
                        .glass(cornerRadius = 3.dp, blur = 6.dp, lensDepth = 0.dp, tint = Color.White.copy(alpha = 0.7f)),
                )
            }
        }
    }
}

/** Every home screen widget installed, grouped by app, searchable. */
@Composable
private fun WidgetPicker(cell: Dp, dark: Boolean, onDismiss: () -> Unit, onPick: (AppWidgetProviderInfo, Int, Int) -> Unit) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val groups by produceState<List<ProviderGroup>?>(null) {
        value = withContext(Dispatchers.IO) { loadProviders(context) }
    }
    var query by remember { mutableStateOf("") }
    // The sheet scrolls as a whole; the list scrolls inside it, in the room
    // left under the title and search field.
    val windowHeight = LocalConfiguration.current.screenHeightDp.dp
    val bars = WindowInsets.systemBars.asPaddingValues()
    val listHeight = (windowHeight - bars.calculateTopPadding() - bars.calculateBottomPadding() - PICKER_CHROME).coerceAtLeast(PICKER_MIN_LIST)
    FtwSheet(onDismiss = onDismiss, title = "Add widget") {
        SheetField(value = query, onValueChange = { query = it }, hint = "Search")
        val all = groups ?: return@FtwSheet
        val needle = query.trim().lowercase()
        val shown = if (needle.isEmpty()) all else all.mapNotNull { group ->
            if (needle in group.app.lowercase()) group
            else group.widgets.filter { needle in it.label.lowercase() }.takeIf { it.isNotEmpty() }?.let { ProviderGroup(group.pkg, group.app, it) }
        }
        if (shown.isEmpty()) SettingsNote("No widgets found")
        // Lazy, so only the cards on screen inflate a live preview or decode a picture.
        LazyColumn(
            modifier = Modifier.fillMaxWidth().heightIn(max = listHeight),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            shown.forEach { group ->
                item(key = "app:${group.pkg}") { GroupLabel(group.app) }
                // Keyed, so a filtered list never hands one widget's live preview to another.
                items(group.widgets, key = { "${it.info.provider.flattenToString()}:${it.info.profile}" }) { choice ->
                    val (x, y) = remember(choice.info, cell) { WidgetLook.spans(choice.info, density, cell.value) }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(cardColor())
                            .padding(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box {
                            ProviderPreview(choice.info, cell * x.default, cell * y.default, dark)
                            // Previews are pictures; the whole card is the button.
                            Box(Modifier.matchParentSize().clickable(onClickLabel = "Add ${choice.label}") { onPick(choice.info, x.default, y.default) })
                        }
                        Spacer(Modifier.height(10.dp))
                        FtwText(text = choice.label, style = rowStyle(), maxLines = 2, textAlign = TextAlign.Center)
                        FtwText(text = "${x.default} × ${y.default}", style = subStyle(), color = dimColor())
                    }
                }
            }
        }
    }
}

/**
 * The provider's live preview layout (Android 12+) or its preview image, at [PREVIEW_SCALE].
 * A layout that still fails to inflate falls back to the image.
 */
@Composable
private fun ProviderPreview(info: AppWidgetProviderInfo, width: Dp, height: Dp, dark: Boolean) {
    val context = LocalContext.current
    var layoutFailed by remember(info) { mutableStateOf(false) }
    Box(Modifier.size(width * PREVIEW_SCALE, height * PREVIEW_SCALE), contentAlignment = Alignment.Center) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.previewLayout != 0 && !layoutFailed) {
            AndroidView(
                factory = { ctx ->
                    val themed = WidgetContext(ctx, dark)
                    object : AppWidgetHostView(themed) {
                        override fun getErrorView(): View {
                            post { layoutFailed = true }
                            return View(themed)
                        }
                    }.apply {
                        setAppWidget(-1, info)
                        runCatching { updateAppWidget(RemoteViews(info.provider.packageName, info.previewLayout)) }
                            .onFailure { layoutFailed = true }
                    }
                },
                modifier = Modifier
                    .requiredSize(width, height)
                    .graphicsLayer {
                        scaleX = PREVIEW_SCALE
                        scaleY = PREVIEW_SCALE
                    },
            )
        } else {
            // Decoded off the main thread, no bigger than the box it is drawn in.
            val density = LocalDensity.current
            val maxWidth = with(density) { (width * PREVIEW_SCALE).roundToPx() }
            val maxHeight = with(density) { (height * PREVIEW_SCALE).roundToPx() }
            val image by produceState<ImageBitmap?>(null, info, maxWidth, maxHeight) {
                value = withContext(Dispatchers.IO) {
                    runCatching {
                        (info.loadPreviewImage(context, 0) ?: info.loadIcon(context, 0))
                            ?.toBitmapWithin(maxWidth, maxHeight)?.asImageBitmap()
                    }.getOrNull()
                }
            }
            image?.let { Image(bitmap = it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
        }
    }
}

/** One widget's look, size and Remove, opened by tapping it while editing. */
@Composable
private fun WidgetSheet(placement: WidgetPlacement, cell: Dp, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val info = remember(placement.id) { AppWidgetManager.getInstance(context).getAppWidgetInfo(placement.id) }
    val title = remember(info) { info?.loadLabel(context.packageManager) ?: "Widget" }
    val update = { next: WidgetPlacement -> WidgetsLab.update(context, next) }
    FtwSheet(onDismiss = onDismiss, title = title) {
        val colors = WidgetColors.entries.filter { it != WidgetColors.MATCH || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S }
        val selected = colors.indexOf(placement.colors).takeIf { it >= 0 } ?: colors.indexOf(WidgetColors.ORIGINAL)
        Segmented(colors.map { it.label }, selected) { update(placement.copy(colors = colors[it])) }
        SettingsCard {
            if (info != null) {
                val (x, y) = remember(info, cell) { WidgetLook.spans(info, density, cell.value) }
                if (x.min < x.max) StepRow("Width", x.clamp(placement.spanX), x) { update(placement.copy(spanX = it)) }
                if (y.min < y.max) StepRow("Height", y.clamp(placement.spanY), y) { update(placement.copy(spanY = it)) }
            }
            SwitchRow("ftw font", placement.font) { update(placement.copy(font = it)) }
            SwitchRow("Padding", placement.padding) { update(placement.copy(padding = it)) }
        }
        Spacer(Modifier.height(12.dp))
        SheetAction(label = "Remove", icon = R.drawable.ic_hi_delete, onClick = {
            WidgetsLab.remove(context, placement.id)
            onDismiss()
        })
    }
}

@Composable
private fun StepRow(title: String, value: Int, range: WidgetLook.SpanRange, onChange: (Int) -> Unit) {
    SettingsItem(title = title) {
        PillButton("-", modifier = Modifier.alpha(if (value > range.min) 1f else 0.35f)) {
            if (value > range.min) onChange(value - 1)
        }
        FtwText(
            text = "$value",
            style = rowStyle(),
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(min = 40.dp),
        )
        PillButton("+", modifier = Modifier.alpha(if (value < range.max) 1f else 0.35f)) {
            if (value < range.max) onChange(value + 1)
        }
    }
}

/** The ftw font at a TextView's weight and slant, cached per pair. */
@Composable
private fun rememberFtwTypeface(): (Int, Boolean) -> Typeface {
    val font = FtwFontController.selected
    val resolver = LocalFontFamilyResolver.current
    return remember(font, resolver) {
        val cache = HashMap<Pair<Int, Boolean>, Typeface>()
        val pick: (Int, Boolean) -> Typeface = { weight, italic ->
            cache.getOrPut(weight to italic) {
                val resolved = resolver.resolve(
                    fontFamily = font.family,
                    fontWeight = FontWeight(weight.coerceIn(1, 1000)),
                    fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
                ).value
                resolved as? Typeface ?: Typeface.DEFAULT
            }
        }
        pick
    }
}

private class ProviderGroup(val pkg: String, val app: String, val widgets: List<ProviderChoice>)
private class ProviderChoice(val info: AppWidgetProviderInfo, val label: String)

private fun loadProviders(context: Context): List<ProviderGroup> {
    val pm = context.packageManager
    return AppWidgetManager.getInstance(context).installedProviders
        .filter { it.widgetCategory and AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN != 0 }
        .groupBy { it.provider.packageName }
        .map { (pkg, infos) ->
            val app = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
            val widgets = infos.map { ProviderChoice(it, it.loadLabel(pm) ?: app) }.sortedBy { it.label.lowercase() }
            ProviderGroup(pkg, app, widgets)
        }
        .sortedBy { it.app.lowercase() }
}

/**
 * The context widgets inflate in. RemoteViews clones this context's inflater,
 * and the activity's one carries AppCompat's view factory, which reads a
 * provider's text styles against ftw's resources and fails ("Couldn't add
 * widget"). The application's inflater has no factory. A plain framework
 * theme keeps ftw's theme attributes out too, and the night override lets
 * DayNight widgets follow ftw's dark or light mode.
 */
private class WidgetContext(base: Context, dark: Boolean) : ContextThemeWrapper(base, frameworkTheme(dark)) {
    private val themeRes = frameworkTheme(dark)

    init {
        val config = Configuration(base.resources.configuration)
        val night = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        applyOverrideConfiguration(config)
    }

    private val plainTheme by lazy { resources.newTheme().apply { applyStyle(themeRes, true) } }
    private val plainInflater by lazy { LayoutInflater.from(applicationContext).cloneInContext(this) }

    override fun getTheme(): Resources.Theme = plainTheme

    override fun getSystemService(name: String): Any? =
        if (name == Context.LAYOUT_INFLATER_SERVICE) plainInflater else super.getSystemService(name)
}

/** This drawable as a bitmap that fits in [maxWidth] x [maxHeight], keeping its shape and never scaling up. */
private fun Drawable.toBitmapWithin(maxWidth: Int, maxHeight: Int): Bitmap {
    val width = intrinsicWidth.takeIf { it > 0 } ?: maxWidth
    val height = intrinsicHeight.takeIf { it > 0 } ?: maxHeight
    val scale = minOf(1f, maxWidth.toFloat() / width, maxHeight.toFloat() / height)
    return toBitmap((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
}

private fun frameworkTheme(dark: Boolean) =
    if (dark) android.R.style.Theme_DeviceDefault else android.R.style.Theme_DeviceDefault_Light

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/** Light along the top edge, fading round the sides, drawn above the content. */
private fun Modifier.glassRim(radius: Dp, dark: Boolean): Modifier = drawWithContent {
    drawContent()
    val top = if (dark) Color.White.copy(alpha = 0.5f) else Color.White.copy(alpha = 0.95f)
    val stroke = 1.dp.toPx()
    drawRoundRect(
        brush = Brush.linearGradient(
            listOf(top, Color.White.copy(alpha = 0.04f), top.copy(alpha = top.alpha * 0.35f)),
            Offset.Zero,
            Offset(size.width, size.height),
        ),
        topLeft = Offset(stroke / 2f, stroke / 2f),
        size = Size(size.width - stroke, size.height - stroke),
        cornerRadius = CornerRadius(radius.toPx().coerceAtMost(size.minDimension / 2f)),
        style = Stroke(stroke),
    )
}

/** Glass capsule button that swells on press. */
@Composable
private fun GlassCapsuleButton(text: String, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    FtwText(
        text = text,
        style = FtwTheme.typography.textSmall.copy(fontWeight = FontWeight.SemiBold),
        modifier = Modifier
            .glassPress(source)
            .glass(cornerRadius = 100.dp)
            .clip(CircleShape)
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 15.dp),
    )
}
