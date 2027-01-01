package com.vkpdeveloper.ftw.chatgpt

import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import org.json.JSONObject

/**
 * The one rule the Responses API enforces on a transcript that the chat can
 * break by itself: every `function_call` needs a `function_call_output` before
 * the next request, or every later message fails with "No tool output found".
 * Stop, a new message over an approval card, a failed round and a chat closed
 * mid-turn all leave calls open, so they all close them here.
 */
internal object ChatTranscript {

    data class Call(val callId: String, val name: String, val arguments: String)

    /** Calls with no output yet, in transcript order. */
    fun unansweredCalls(transcript: List<CodexInputItem>): List<Call> {
        val calls = linkedMapOf<String, Call>()
        val answered = mutableSetOf<String>()
        transcript.forEach { item ->
            when (item) {
                is CodexInputItem.ToolResult -> answered += item.callId
                is CodexInputItem.Message -> Unit
                is CodexInputItem.Raw -> {
                    // This goes over the whole chat on the main thread, so long messages and
                    // encrypted reasoning, which are never calls, are not worth parsing.
                    if ("\"call_id\"" !in item.json) return@forEach
                    val json = runCatching { JSONObject(item.json) }.getOrNull() ?: return@forEach
                    val callId = json.optString("call_id")
                    if (callId.isBlank()) return@forEach
                    when (json.optString("type")) {
                        "function_call", "custom_tool_call" -> calls[callId] = Call(
                            callId = callId,
                            name = json.optString("name"),
                            arguments = json.optString("arguments").ifBlank { json.optString("input", "{}") },
                        )
                        "function_call_output", "custom_tool_call_output" -> answered += callId
                    }
                }
            }
        }
        return calls.values.filter { it.callId !in answered }
    }

    /** One output per open call, saying why it never ran. */
    fun closingOutputs(
        transcript: List<CodexInputItem>,
        code: String,
        message: String,
    ): List<CodexInputItem.ToolResult> = unansweredCalls(transcript).map { call ->
        CodexInputItem.ToolResult(call.callId, toolErrorOutput(call.name, code, message))
    }

    fun toolErrorOutput(tool: String, code: String, message: String): String = JSONObject()
        .put("ok", false)
        .put("tool", tool)
        .put("error", JSONObject().put("code", code).put("message", message))
        .toString()

    const val CANCELLED = "cancelled"
    const val CANCELLED_MESSAGE = "The user stopped the response before this step finished."
    const val USER_DENIED = "user_denied"
    const val USER_DENIED_MESSAGE = "The user denied this write."
    const val SKIPPED = "skipped"
    const val SKIPPED_MESSAGE = "Not run: the user sent a new message instead."
    const val INTERRUPTED = "interrupted"
    const val INTERRUPTED_MESSAGE = "Not run: the chat was closed before this step finished."
}
