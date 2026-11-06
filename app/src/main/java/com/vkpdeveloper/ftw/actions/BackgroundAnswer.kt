package com.vkpdeveloper.ftw.actions

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ai.QuickAi
import com.vkpdeveloper.ftw.ai.QuickEvent
import com.vkpdeveloper.ftw.ai.answer.DrawerAnswers
import com.vkpdeveloper.ftw.assistant.AssistantHandoff
import com.vkpdeveloper.ftw.chatgpt.ChatGptMessageUi
import com.vkpdeveloper.ftw.chatgpt.ChatGptPersona
import com.vkpdeveloper.ftw.chatgpt.history.ChatHistoryRecord
import com.vkpdeveloper.ftw.chatgpt.history.ChatHistoryRepository
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import com.vkpdeveloper.ftw.chatgpt.tools.ChatGptToolCatalog
import com.vkpdeveloper.ftw.chatgpt.tools.ChatGptToolExecutor
import com.vkpdeveloper.ftw.data.Prefs
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * An answer worked out with nobody watching (scheduled asks, errands): a
 * read-only tool loop with web search, saved as a chat and posted as one
 * notification that opens it.
 */
internal object BackgroundAnswer {
    /** Read-only tools a background answer may use, on top of the drawer's. */
    private val READ_TOOLS = DrawerAnswers.READ_TOOLS + setOf("list_events", "find_free_time", NotificationTools.SEARCH_NOTIFICATIONS)

    /** The answer and up to three source links, or null when the model gave none within [rounds]. */
    suspend fun answer(
        context: Context,
        ai: QuickAi,
        prompt: String,
        instructions: String,
        cacheKey: String,
        sent: String,
        rounds: Int,
    ): Pair<String, List<String>>? {
        val tools = ChatGptToolExecutor(context, canRunDeviceAction = { false }, surface = AiSurface.BACKGROUND)
        val transcript = mutableListOf<CodexInputItem>(CodexInputItem.Message("user", prompt))
        val sources = mutableListOf<String>()
        repeat(rounds) {
            val calls = mutableListOf<CodexStreamEvent.ToolCall>()
            val text = StringBuilder()
            ai.ask(instructions, transcript.toList(), web = true, tools = definitions(), cacheKey = cacheKey, sent = listOf(sent))
                .collect { event ->
                    when (event) {
                        is QuickEvent.Text -> text.append(event.delta)
                        is QuickEvent.Sources -> sources += event.urls
                        is QuickEvent.Call -> calls += event.call
                        is QuickEvent.Item -> transcript += CodexInputItem.Raw(event.rawJson)
                        QuickEvent.Searched -> Unit
                    }
                }
            if (calls.isEmpty()) return text.toString().trim().takeIf { it.isNotEmpty() }?.let { it to sources.distinct().take(3) }
            calls.forEach { call ->
                transcript += CodexInputItem.Raw(
                    JSONObject().put("type", "function_call").put("call_id", call.callId)
                        .put("name", call.name).put("arguments", call.arguments).toString(),
                )
                val output = if (call.name in READ_TOOLS) tools.executeOutput(call.name, call.arguments)
                else JSONObject().put("ok", false).put("error", JSONObject().put("code", "unknown_tool")).toString()
                transcript += CodexInputItem.ToolResult(call.callId, output)
            }
        }
        return null
    }

    private fun definitions() = JSONArray().apply {
        READ_TOOLS.forEach { name -> ChatGptToolCatalog.find(name)?.let { put(JSONObject(it.definition.toString())) } }
    }

    /** Saves the prompt and its answer as a chat that continues like any other. */
    suspend fun save(context: Context, prompt: String, text: String, sources: List<String>): String? {
        val prefs = Prefs(context)
        val now = System.currentTimeMillis()
        val record = ChatHistoryRecord(
            id = UUID.randomUUID().toString(),
            title = prompt.take(60),
            createdAt = now,
            updatedAt = now,
            model = prefs.chatGptModel,
            reasoningEffort = "medium",
            persona = ChatGptPersona.fromPrefs(prefs),
            transcript = listOf(CodexInputItem.Message("user", prompt), CodexInputItem.Message("assistant", text)),
            messages = listOf(
                ChatGptMessageUi(UUID.randomUUID().toString(), ChatGptMessageUi.Role.USER, prompt, createdAt = now),
                ChatGptMessageUi(UUID.randomUUID().toString(), ChatGptMessageUi.Role.ASSISTANT, text, sources = sources, createdAt = now),
            ),
        )
        return record.id.takeIf { ChatHistoryRepository(context).save(record) }
    }

    fun post(context: Context, channel: String, channelName: String, id: Int, title: String, text: String, chatId: String?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(channel) == null) {
            manager.createNotificationChannel(NotificationChannel(channel, channelName, NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = chatId?.let {
            PendingIntent.getActivity(
                context, id, AssistantHandoff.chatIntent(context, it),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(id, notification) }
    }

    fun notificationsAllowed(context: Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}
