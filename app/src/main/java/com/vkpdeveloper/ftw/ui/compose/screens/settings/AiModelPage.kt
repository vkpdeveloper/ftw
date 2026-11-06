package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ai.AiProviderId
import com.vkpdeveloper.ftw.ai.AiRoute
import com.vkpdeveloper.ftw.ai.AiSettings
import com.vkpdeveloper.ftw.ai.AiTier
import com.vkpdeveloper.ftw.ai.providers.AiKeyStore
import com.vkpdeveloper.ftw.ai.providers.AiProviders
import com.vkpdeveloper.ftw.ai.providers.OnDeviceProvider
import com.vkpdeveloper.ftw.ai.providers.OnDeviceState
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheet
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import kotlinx.coroutines.launch

private val KEY_PROVIDERS = listOf(
    AiProviderId.OPENAI,
    AiProviderId.ANTHROPIC,
    AiProviderId.GOOGLE,
    AiProviderId.OPENROUTER,
    AiProviderId.CUSTOM,
)

/** "Anthropic key" -> "Anthropic", for route rows. */
private val AiProviderId.shortLabel: String
    get() = label.removeSuffix(" key").removeSuffix(" account")

/**
 * Settings > AI > Model: which provider and model Quick and Thinking use
 * (N11), and the keys that make providers available (N09). Keys go to
 * [AiKeyStore]; only the routes and the home server address reach config.json.
 */
@Composable
fun AiModelPage(local: Boolean, chatConnected: Boolean, onOpenChat: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { AiSettings(context) }
    val store = remember { AiKeyStore(context) }
    var ready by remember { mutableStateOf<Set<AiProviderId>>(emptySet()) }
    var reload by remember { mutableStateOf(0) }
    var quick by remember { mutableStateOf(settings.quickRoute) }
    var thinking by remember { mutableStateOf(settings.thinkingRoute) }
    var editing by remember { mutableStateOf<AiProviderId?>(null) }
    var picking by remember { mutableStateOf<AiTier?>(null) }
    var models by remember { mutableStateOf<Pair<AiTier, AiProviderId>?>(null) }
    val scope = rememberCoroutineScope()
    val device = remember { OnDeviceProvider() }
    var deviceState by remember { mutableStateOf<OnDeviceState?>(null) }
    var downloading by remember { mutableStateOf(false) }
    LaunchedEffect(reload) {
        ready = KEY_PROVIDERS.filter { AiProviders.get(context, it).isReady() }.toSet()
        deviceState = device.state()
    }

    fun setRoute(tier: AiTier, route: AiRoute?) {
        when (tier) {
            AiTier.QUICK -> {
                settings.quickRoute = route
                quick = route
            }
            AiTier.THINKING -> {
                settings.thinkingRoute = route
                thinking = route
            }
        }
    }

    fun routeLabel(route: AiRoute?): String = when {
        route == null || route.provider == AiProviderId.CHATGPT -> "ChatGPT"
        route.model.isBlank() -> route.provider.shortLabel
        else -> "${route.provider.shortLabel} · ${route.model}"
    }

    SettingsPage(title = "Model", onBack = onBack) {
        SettingsCard(label = "On this phone") {
            val state = if (downloading) OnDeviceState.DOWNLOADING else deviceState
            ValueRow(
                "Gemini Nano",
                when (state) {
                    null -> ""
                    OnDeviceState.READY -> "Ready"
                    OnDeviceState.DOWNLOADABLE -> "Download"
                    OnDeviceState.DOWNLOADING -> "Downloading..."
                    OnDeviceState.NOT_SUPPORTED -> "Not on this phone"
                },
            ) {
                if (state != OnDeviceState.DOWNLOADABLE) return@ValueRow
                downloading = true
                scope.launch {
                    runCatching { device.download().collect {} }
                    downloading = false
                    reload++
                }
            }
        }
        if (local) return@SettingsPage
        SettingsCard {
            NavRow("Quick", value = routeLabel(quick)) { picking = AiTier.QUICK }
            NavRow("Thinking", value = routeLabel(thinking)) { picking = AiTier.THINKING }
        }
        SettingsCard(label = "Keys") {
            NavRow("ChatGPT account", value = if (chatConnected) "Connected" else "Connect", onClick = onOpenChat)
            KEY_PROVIDERS.forEach { provider ->
                NavRow(provider.label, value = if (provider in ready) "Added" else "Add") { editing = provider }
            }
        }
    }

    picking?.let { tier ->
        FtwSheet(onDismiss = { picking = null }, title = if (tier == AiTier.QUICK) "Quick" else "Thinking") {
            SheetAction("ChatGPT account") {
                setRoute(tier, null)
                picking = null
            }
            if (deviceState == OnDeviceState.READY) {
                SheetAction("On this phone") {
                    setRoute(tier, AiRoute(AiProviderId.ON_DEVICE))
                    picking = null
                }
            }
            KEY_PROVIDERS.filter { it in ready }.forEach { provider ->
                SheetAction(provider.shortLabel) {
                    picking = null
                    models = tier to provider
                }
            }
            if (ready.isEmpty()) SheetText("Add a key below to use another provider.")
        }
    }

    models?.let { (tier, provider) ->
        var list by remember(provider) { mutableStateOf<List<String>?>(null) }
        var failed by remember(provider) { mutableStateOf<String?>(null) }
        LaunchedEffect(provider) {
            runCatching { AiProviders.get(context, provider).models() }
                .onSuccess { list = it }
                .onFailure { failed = it.message ?: "Couldn't list models." }
        }
        FtwSheet(onDismiss = { models = null }, title = provider.shortLabel) {
            val shown = list
            when {
                failed != null -> SheetText(failed.orEmpty())
                shown == null -> SheetText("Loading models...")
                shown.isEmpty() -> SheetText("No models came back.")
                else -> shown.forEach { model ->
                    SheetAction(model) {
                        setRoute(tier, AiRoute(provider, model))
                        models = null
                    }
                }
            }
        }
    }

    editing?.let { provider ->
        KeySheet(
            provider = provider,
            saved = provider in ready,
            settings = settings,
            store = store,
            onRemoved = {
                if (quick?.provider == provider) setRoute(AiTier.QUICK, null)
                if (thinking?.provider == provider) setRoute(AiTier.THINKING, null)
            },
            onDismiss = {
                editing = null
                reload++
            },
        )
    }
}

/** One masked key field with Test (Works or the plain error), Save and Remove. */
@Composable
private fun KeySheet(
    provider: AiProviderId,
    saved: Boolean,
    settings: AiSettings,
    store: AiKeyStore,
    onRemoved: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val custom = provider == AiProviderId.CUSTOM
    var url by remember { mutableStateOf(settings.customUrl) }
    var key by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }

    /** Stores what was typed; a blank key field keeps the saved key. Returns why it can't, or null. */
    suspend fun saveTyped(): String? {
        if (custom) {
            val address = url.trim()
            if (!address.startsWith("https://")) return "Use an https address, like https://home.example.com/v1"
            settings.customUrl = address
        }
        if (key.isNotBlank()) store.set(provider, key)
        return null
    }

    FtwSheet(onDismiss = onDismiss, title = provider.label) {
        if (custom) KeyField(url, "https://.../v1", masked = false) { url = it }
        KeyField(key, if (saved) "Saved key" else if (custom) "Key (optional)" else "Paste your key", masked = true) { key = it }
        status?.let { SheetText(it) }
        Row(modifier = Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GhostButton("Test", modifier = Modifier.weight(1f)) {
                scope.launch {
                    status = "Checking..."
                    val previousKey = store.get(provider)
                    val previousUrl = settings.customUrl
                    saveTyped()?.let {
                        status = it
                        return@launch
                    }
                    runCatching { AiProviders.get(context, provider).models() }
                        .onSuccess { status = "Works" }
                        .onFailure {
                            // A key that fails isn't kept.
                            store.set(provider, previousKey)
                            settings.customUrl = previousUrl
                            status = it.message ?: "Didn't work."
                        }
                }
            }
            SolidButton("Save", modifier = Modifier.weight(1f)) {
                scope.launch {
                    val problem = saveTyped()
                    if (problem == null) onDismiss() else status = problem
                }
            }
        }
        if (saved) {
            SheetAction("Remove") {
                scope.launch {
                    store.set(provider, null)
                    if (custom) settings.customUrl = ""
                    onRemoved()
                    onDismiss()
                }
            }
        }
    }
}

@Composable
private fun KeyField(value: String, hint: String, masked: Boolean, onChange: (String) -> Unit) {
    val style = FtwTheme.typography.textSmall.copy(color = FtwTheme.colors.primary)
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = style,
        cursorBrush = SolidColor(FtwTheme.colors.primary),
        visualTransformation = if (masked) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (masked) KeyboardType.Password else KeyboardType.Uri),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(cardColor())
            .padding(16.dp),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) FtwText(text = hint, style = style, color = dimColor())
                inner()
            }
        },
    )
}
