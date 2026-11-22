package com.vkpdeveloper.ftw.tasks

import android.content.Context
import com.vkpdeveloper.ftw.chatgpt.auth.CodexAuthRepository
import com.vkpdeveloper.ftw.chatgpt.auth.CodexCredentialStore
import com.vkpdeveloper.ftw.chatgpt.network.CodexAuthenticatedClient
import com.vkpdeveloper.ftw.chatgpt.network.CodexInputItem
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponseRequest
import com.vkpdeveloper.ftw.chatgpt.network.CodexResponsesRepository
import com.vkpdeveloper.ftw.chatgpt.network.CodexStreamEvent
import com.vkpdeveloper.ftw.data.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.json.JSONArray
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * One-shot "describe your day, get tasks" call.
 *
 * Deliberately separate from the chat feature: it owns its own client stack and
 * never touches the chat transcript, history, or view model. The request is a
 * cheap mechanical transform, so it runs at low reasoning effort with no tools,
 * and pins a constant [PROMPT_CACHE_KEY] so the instructions prefix is served
 * from the prompt cache on every call after the first.
 */
class TaskPlanner(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = Prefs(appContext)

    // Built on first use, off the main thread: home creates a planner up front,
    // and most people never plan a day.
    private val httpClient by lazy {
        OkHttpClient.Builder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }
    private val auth by lazy { CodexAuthRepository(CodexCredentialStore(appContext), httpClient) }
    private val responses by lazy { CodexResponsesRepository(CodexAuthenticatedClient(httpClient, auth)) }

    /** True only when the integration is switched on and an account is actually signed in. */
    suspend fun isAvailable(): Boolean = try {
        prefs.chatGptEnabled && withContext(Dispatchers.IO) { auth.currentAccount() } != null
    } catch (error: CancellationException) {
        throw error
    } catch (_: Throwable) {
        false
    }

    suspend fun plan(
        description: String,
        limit: Int = TasksRepository.MAX_TASKS_PER_DAY,
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            // Bounded: the user is watching a spinner where a text field was, so
            // a stalled request has to fail fast enough for the local comma
            // split to take over while they still remember typing it.
            withTimeout(PLAN_TIMEOUT_MS) {
                val buffer = StringBuilder()
                responses.stream(
                    CodexResponseRequest(
                        model = prefs.chatGptModel,
                        instructions = INSTRUCTIONS,
                        input = listOf(CodexInputItem.Message("user", description)),
                        toolDefinitions = JSONArray(),
                        reasoningEffort = "low",
                        promptCacheKey = PROMPT_CACHE_KEY,
                    ),
                ).collect { event ->
                    when (event) {
                        is CodexStreamEvent.TextDelta -> buffer.append(event.text)
                        is CodexStreamEvent.Failed -> throw IOException(event.message)
                        else -> Unit
                    }
                }
                TaskPlanParser.parse(buffer.toString(), limit)
            }
        }
    }

    private companion object {
        /** Constant on purpose: every call shares one prompt-cache shard. */
        const val PROMPT_CACHE_KEY = "ftw-task-planner"

        /** Past this the local split is better than a longer wait. */
        const val PLAN_TIMEOUT_MS = 25_000L

        /**
         * Must never vary — any interpolated value (date, limit, user text)
         * would change the head of the prompt and cost a fresh prefix.
         */
        const val INSTRUCTIONS =
            "You convert a description of someone's day into a short task list.\n\n" +
                "Output ONLY a JSON array of strings and nothing else. No prose, no code fences, " +
                "no explanation, no numbering, no trailing punctuation. The entire response must " +
                "parse as JSON: start with [ and end with ]. Nothing you write is shown to the " +
                "user — it is parsed straight into their task list — so a question, an apology, " +
                "or a preamble becomes a broken task rather than a message they can read.\n\n" +
                "Rules:\n" +
                "- Return at most 8 tasks.\n" +
                "- Each task is under 10 words, imperative, and names the specific action: " +
                "\"Email Priya the Q3 numbers\", not \"follow up\".\n" +
                "- Do not invent detail that isn't in the description. If something is vague, " +
                "keep it as the user phrased it rather than inventing specifics.\n" +
                "- Preserve the user's own wording where possible.\n" +
                "- If the description contains only one task, return an array with one element."
    }
}
