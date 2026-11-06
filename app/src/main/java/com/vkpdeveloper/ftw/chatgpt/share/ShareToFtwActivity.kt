package com.vkpdeveloper.ftw.chatgpt.share

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import com.vkpdeveloper.ftw.MainActivity
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ai.QuickAi
import com.vkpdeveloper.ftw.ai.QuickEvent
import com.vkpdeveloper.ftw.ai.SendField
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.helper.UrlTitleHelper
import com.vkpdeveloper.ftw.index.PageText
import com.vkpdeveloper.ftw.links.LinkController
import com.vkpdeveloper.ftw.links.LinkNames
import com.vkpdeveloper.ftw.links.LinkUrls
import com.vkpdeveloper.ftw.tasks.TasksRepository
import com.vkpdeveloper.ftw.ui.compose.screens.settings.PillButton
import com.vkpdeveloper.ftw.ui.compose.screens.settings.dimColor
import com.vkpdeveloper.ftw.ui.compose.screens.settings.rowStyle
import com.vkpdeveloper.ftw.ui.compose.theme.FtwFontController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwInkController
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwSheetInPlace
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetAction
import com.vkpdeveloper.ftw.ui.compose.widgets.SheetText
import com.vkpdeveloper.ftw.ui.compose.widgets.ToastHost
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * FTW in the system share sheet (N21, C18). A link can be summarised, saved
 * to links, added as a task or asked about; text the same; photos can be
 * described, have their text pulled out, or be asked about. Photos stay in
 * memory. The entry only exists while AI is on.
 */
class ShareToFtwActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val item = sharedItem(intent)
        if (item == null) {
            finish()
            return
        }
        val prefs = Prefs(this)
        FtwFontController.init(prefs)
        FtwInkController.init(prefs)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        val ai = QuickAi(this, AiSurface.SHARE)

        setContent {
            FtwTheme(darkTheme = true) {
                val shown = remember { MutableTransitionState(false).apply { targetState = true } }
                LaunchedEffect(shown.isIdle, shown.currentState) {
                    if (shown.isIdle && !shown.currentState) finish()
                }
                BackHandler { shown.targetState = false }
                AnimatedVisibility(visibleState = shown, enter = EnterTransition.None, exit = ExitTransition.None) {
                    ShareSheet(
                        item = item,
                        ai = ai,
                        onChat = { prompt ->
                            startActivity(MainActivity.chatIntent(this@ShareToFtwActivity, prompt))
                            shown.targetState = false
                        },
                        onDismiss = { shown.targetState = false },
                    )
                }
                ToastHost()
            }
        }
    }

    private fun sharedItem(intent: Intent): SharedItem? {
        val streams = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return null
        }
        return SharedItem.from(
            mimeType = intent.type,
            text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString(),
            subject = intent.getStringExtra(Intent.EXTRA_SUBJECT),
            streams = streams,
        )
    }

    companion object {
        private const val ALIAS = "com.vkpdeveloper.ftw.chatgpt.share.ShareToFtw"

        /** FTW is only in the share sheet while AI is on. */
        fun sync(context: Context, enabled: Boolean) {
            val state = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            val component = ComponentName(context.packageName, ALIAS)
            runCatching {
                if (context.packageManager.getComponentEnabledSetting(component) != state) {
                    context.packageManager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
                }
            }
        }
    }
}

private sealed interface Phase {
    data object Choose : Phase
    data object Type : Phase
    data class Answer(val ask: ShareAsk, val question: String?) : Phase
    data class Done(val message: String) : Phase
}

private val pageClient by lazy {
    OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).followRedirects(true).build()
}

/** The page's readable text for a summary, or null when it can't be read. */
private suspend fun readPage(url: String): String? = withContext(Dispatchers.IO) {
    runCatching {
        pageClient.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Android) FTW").build()).execute().use { response ->
            val body = response.body ?: return@use null
            if (!response.isSuccessful || body.contentType()?.subtype?.contains("html") == false) return@use null
            val html = body.source().apply { request(1_000_000L) }.buffer.clone().readUtf8()
            PageText.read(html).let { listOf(it.description, it.text).filter(String::isNotBlank).joinToString("\n") }
        }
    }.getOrNull()?.takeIf { it.length > 80 }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnimatedVisibilityScope.ShareSheet(
    item: SharedItem,
    ai: QuickAi,
    onChat: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var phase by remember { mutableStateOf<Phase>(Phase.Choose) }
    var shown by remember { mutableStateOf(item) }
    var typed by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }

    // Apps like Chrome send the title; for the rest, read it from the page.
    LaunchedEffect(item) {
        if (item is SharedItem.Link && item.title == null) {
            val title = UrlTitleHelper(context).fetchTitle(item.url).trim()
            if (title.isNotEmpty() && !LinkUrls.same(title, item.url)) shown = item.copy(title = title)
        }
    }
    LaunchedEffect(phase) {
        if (phase is Phase.Done) {
            delay(1_200)
            onDismiss()
        }
    }

    fun run(ask: ShareAsk, question: String? = null) {
        phase = Phase.Answer(ask, question)
        answer = ""
        failure = null
        working = true
        job?.cancel()
        job = scope.launch {
            try {
                ai.unavailable()?.let {
                    failure = it
                    return@launch
                }
                val current = shown
                val input = when (current) {
                    is SharedItem.Photos -> {
                        val images = withContext(Dispatchers.IO) { SharedPhotos.dataUrls(context.contentResolver, current.uris) }
                        if (images.isEmpty()) {
                            failure = "Couldn't read the photo."
                            return@launch
                        }
                        photoMessage(SharePrompts.input(current, ask, question, null), images)
                    }
                    is SharedItem.Link -> {
                        val page = if (ask == ShareAsk.SUMMARISE) readPage(current.url) else null
                        CodexInputItem.Message("user", SharePrompts.input(current, ask, question, page))
                    }
                    is SharedItem.Text -> CodexInputItem.Message("user", SharePrompts.input(current, ask, question, null))
                }
                ai.ask(
                    instructions = ask.instructions,
                    input = listOf(input),
                    web = current is SharedItem.Link,
                    cacheKey = "ftw-share",
                    sent = if (current is SharedItem.Photos) listOf("Shared photo") else emptyList(),
                ).collect { event -> if (event is QuickEvent.Text) answer += event.delta }
                if (answer.isBlank()) failure = "No answer came back. Try again."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failure = if (shown is SharedItem.Photos) {
                    "Couldn't read the photo. Check your connection and try again."
                } else {
                    "Couldn't reach AI. Check your connection and try again."
                }
            } finally {
                working = false
            }
        }
    }

    fun saveLink(link: SharedItem.Link) {
        phase = if (LinkController.findByUrl(context, link.url) != null) {
            Phase.Done("Already in your links")
        } else {
            LinkController.add(context, link.title ?: LinkNames.siteName(link.url), link.url)
            Phase.Done("Saved to links")
        }
    }

    fun addTask() {
        scope.launch {
            val added = TasksRepository(context).add(SharePrompts.task(shown))
            phase = Phase.Done(if (added != null) "Added to today's tasks" else "Couldn't add the task")
        }
    }

    val title = when (val current = shown) {
        is SharedItem.Link -> "Shared link"
        is SharedItem.Text -> "Shared text"
        is SharedItem.Photos -> if (current.uris.size == 1) "Shared photo" else "Shared ${current.uris.size} photos"
    }
    FtwSheetInPlace(title = title, onDismiss = onDismiss) {
        SharedPreview(shown)
        when (val current = phase) {
            Phase.Choose -> when (val shared = shown) {
                is SharedItem.Link -> {
                    SheetAction(ShareAsk.SUMMARISE.label, { run(ShareAsk.SUMMARISE) })
                    SheetAction("Save to links", { saveLink(shared) })
                    SheetAction("Add as task", ::addTask)
                    SheetAction(ShareAsk.QUESTION.label, { phase = Phase.Type })
                }
                is SharedItem.Text -> {
                    if (shared.text.length > SUMMARY_WORTHY) SheetAction(ShareAsk.SUMMARISE.label, { run(ShareAsk.SUMMARISE) })
                    if (shared.text.length <= TASK_SIZED) SheetAction("Add as task", ::addTask)
                    SheetAction(ShareAsk.QUESTION.label, { phase = Phase.Type })
                }
                is SharedItem.Photos -> {
                    SheetAction(ShareAsk.DESCRIBE.label, { run(ShareAsk.DESCRIBE) })
                    SheetAction(ShareAsk.PULL_OUT_TEXT.label, { run(ShareAsk.PULL_OUT_TEXT) })
                    SheetAction(ShareAsk.QUESTION.label, { phase = Phase.Type })
                }
            }
            Phase.Type -> SendField(
                value = typed,
                hint = "Ask about this",
                onValueChange = { typed = it.take(500) },
                onSend = {
                    val question = typed.trim()
                    if (question.isEmpty()) return@SendField
                    // Chat can't see photos, so those are answered here; links and text go to chat.
                    if (shown is SharedItem.Photos) run(ShareAsk.QUESTION, question)
                    else onChat(SharePrompts.chat(shown, null, question, null))
                },
            )
            is Phase.Answer -> {
                val error = failure
                when {
                    error != null -> {
                        SheetText(error)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PillButton("Try again") { run(current.ask, current.question) }
                        }
                    }
                    answer.isBlank() -> SheetText("Working...")
                    else -> {
                        FtwText(
                            text = answer,
                            style = FtwTheme.typography.textSmall,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                        )
                        if (!working) FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(top = 4.dp),
                        ) {
                            val link = shown as? SharedItem.Link
                            if (link != null) PillButton("Save to links") { saveLink(link) }
                            else PillButton("Copy") {
                                context.getSystemService(ClipboardManager::class.java)
                                    ?.setPrimaryClip(ClipData.newPlainText("FTW", answer))
                            }
                            PillButton("Continue in chat") { onChat(SharePrompts.chat(shown, current.ask, current.question, answer)) }
                        }
                    }
                }
            }
            is Phase.Done -> SheetText(current.message)
        }
    }
}

@Composable
private fun SharedPreview(item: SharedItem) {
    when (item) {
        is SharedItem.Link -> {
            FtwText(
                text = item.title ?: LinkNames.siteName(item.url),
                style = rowStyle(),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            FtwText(
                text = LinkUrls.host(item.url),
                style = rowStyle(),
                color = dimColor(),
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 4.dp).padding(bottom = 4.dp),
            )
        }
        is SharedItem.Text -> FtwText(
            text = item.text,
            style = rowStyle(),
            color = dimColor(),
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 4.dp).padding(bottom = 4.dp),
        )
        is SharedItem.Photos -> Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 4.dp).padding(bottom = 8.dp),
        ) {
            item.uris.forEach { uri -> Thumbnail(uri) }
        }
    }
}

@Composable
private fun Thumbnail(uri: Uri) {
    val context = LocalContext.current
    val image by produceState<ImageBitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val options = BitmapFactory.Options().apply { inSampleSize = 8 }
                context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }?.asImageBitmap()
            }.getOrNull()
        }
    }
    image?.let {
        Image(
            bitmap = it,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(64.dp).clip(RoundedCornerShape(8.dp)),
        )
    }
}

/** A user turn with the prompt and each photo as an `input_image`. */
private fun photoMessage(text: String, images: List<String>): CodexInputItem {
    val content = JSONArray().put(JSONObject().put("type", "input_text").put("text", text))
    images.forEach { content.put(JSONObject().put("type", "input_image").put("image_url", it)) }
    return CodexInputItem.Raw(JSONObject().put("type", "message").put("role", "user").put("content", content).toString())
}

private const val SUMMARY_WORTHY = 280
private const val TASK_SIZED = 200
