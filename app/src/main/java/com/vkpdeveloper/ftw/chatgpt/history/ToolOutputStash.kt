package com.vkpdeveloper.ftw.chatgpt.history

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Raw tool outputs (spend totals, merchants, amounts) never go into the chat
 * files, which live in the FTW root and may sync (C20). Saved chats carry
 * [STUB] instead; the real outputs wait here, in app-private no-backup
 * storage, for [KEEP_MS], so a chat resumed within the hour rebuilds the exact
 * prompt it was using. After that the prompt cache is cold anyway and the
 * model calls the tool again for fresh numbers.
 */
internal class ToolOutputStash(context: Context, private val now: () -> Long = System::currentTimeMillis) {
    private val dir = File(context.noBackupFilesDir, "chat_tool_outputs")

    /** Replaces every tool output in [transcript] with [STUB]; returns callId to raw output. */
    fun strip(transcript: JSONArray): Map<String, String> {
        val outputs = mutableMapOf<String, String>()
        for (i in 0 until transcript.length()) {
            val item = transcript.optJSONObject(i) ?: continue
            if (item.optString("type") != OUTPUT_TYPE) continue
            val output = item.optString("output")
            if (output == STUB) continue
            outputs[item.optString("call_id")] = output
            item.put("output", STUB)
        }
        return outputs
    }

    fun put(chatId: String, outputs: Map<String, String>) {
        prune()
        val file = AtomicFile(File(dir, "$chatId.json"))
        if (outputs.isEmpty()) {
            file.delete()
            return
        }
        dir.mkdirs()
        val json = JSONObject().apply { outputs.forEach { (callId, output) -> put(callId, output) } }
        val stream = file.startWrite()
        try {
            stream.write(json.toString().toByteArray())
            file.finishWrite(stream)
        } catch (error: Throwable) {
            file.failWrite(stream)
            throw error
        }
    }

    /** Puts the stashed outputs back into [transcript] while they are fresh. */
    fun restore(chatId: String, transcript: JSONArray) {
        prune()
        val file = File(dir, "$chatId.json").takeIf { it.isFile } ?: return
        val outputs = runCatching { JSONObject(AtomicFile(file).readFully().decodeToString()) }.getOrNull() ?: return
        for (i in 0 until transcript.length()) {
            val item = transcript.optJSONObject(i) ?: continue
            if (item.optString("type") != OUTPUT_TYPE) continue
            outputs.optString(item.optString("call_id")).takeIf(String::isNotEmpty)?.let { item.put("output", it) }
        }
    }

    fun delete(chatId: String) {
        AtomicFile(File(dir, "$chatId.json")).delete()
    }

    private fun prune() {
        val cutoff = now() - KEEP_MS
        dir.listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
    }

    companion object {
        const val KEEP_MS = 60 * 60_000L
        private const val OUTPUT_TYPE = "function_call_output"
        const val STUB = """{"ok":true,"note":"Output removed from the saved chat. Call the tool again if you need it."}"""
    }
}
