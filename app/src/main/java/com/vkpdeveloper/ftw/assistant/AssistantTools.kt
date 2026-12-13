package com.vkpdeveloper.ftw.assistant

import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.actions.ActionResult
import com.vkpdeveloper.ftw.actions.ActionTools
import com.vkpdeveloper.ftw.actions.ScreenPullTool
import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Process
import android.os.UserManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.chatgpt.tools.AppLaunchTools
import com.vkpdeveloper.ftw.chatgpt.tools.ChatGptToolExecutor
import com.vkpdeveloper.ftw.chatgpt.tools.RecordTools
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInput
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInputException
import com.vkpdeveloper.ftw.chatgpt.tools.optionalString
import com.vkpdeveloper.ftw.chatgpt.tools.requiredBoolean
import com.vkpdeveloper.ftw.chatgpt.tools.requiredString
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.finance.CurrencyController
import com.vkpdeveloper.ftw.finance.MoneyLogNotificationListenerService
import com.vkpdeveloper.ftw.finance.MoneyLogOverlayService
import com.vkpdeveloper.ftw.finance.MoneyLogRepository
import com.vkpdeveloper.ftw.finance.SmsTransactionParser
import com.vkpdeveloper.ftw.tasks.TaskItem
import com.vkpdeveloper.ftw.tasks.TasksRepository
import com.vkpdeveloper.ftw.habits.HabitsRegistry
import com.vkpdeveloper.ftw.helper.AppAliasController
import com.vkpdeveloper.ftw.helper.AppIndex
import com.vkpdeveloper.ftw.helper.ContactsHelper
import com.vkpdeveloper.ftw.helper.DeepModeManager
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import com.vkpdeveloper.ftw.link.Link
import com.vkpdeveloper.ftw.link.LinkClipboard

internal class AssistantTools(private val context: Context, private val available: () -> Boolean) {
    private val executor = ChatGptToolExecutor(context, available)
    private val actions = ActionTools(context, available)
    private val screenPull = ScreenPullTool(context, actions)

    private data class Pending(
        val id: String,
        val label: String,
        val detail: String = "",
        val run: suspend () -> JSONObject,
    )

    private var pending = emptyList<Pending>()
    private var pendingTool = ""
    private var alternatives = emptyList<AssistantCommand>()

    fun prepare(transcripts: List<String>) {
        clearPending()
        alternatives = transcripts.take(4).mapNotNull(AssistantCommandRouter::parse)
    }

    fun clearPending() {
        pending = emptyList()
        pendingTool = ""
        alternatives = emptyList()
    }

    suspend fun confirm(id: String): JSONObject {
        val name = pendingTool
        val choice = pending.singleOrNull { it.id == id }
        clearPending()
        return result(name) {
            requireAvailable()
            choice?.run?.invoke()
                ?: throw ToolInputException(
                    "expired_choice",
                    "That choice expired. Please speak again.",
                )
        }
    }

    suspend fun execute(name: String, args: JSONObject): JSONObject {
        if (!AiGate.toolAllowed(context, name))
            return result(name) { throw ToolInputException("scope_off", "Turned off in What Ponshi can use.") }
        // Ending early is a deliberate hold and confirm, which only home offers.
        if (name == "set_deep_mode" && !args.optBoolean("active") && DeepModeManager.isActive(context))
            return result(name) {
                throw ToolInputException("end_on_home", "Hold End on home to end deep mode.")
            }
        if (name in ActionTools.names || name == AssistantToolDefinitions.SAVE_FROM_SCREEN)
            return result(name) {
                requireAvailable()
                val done = if (name in ActionTools.names) actions.execute(name, args) else screenPull.save(args)
                toJson(name, done)
            }
        if (name !in AssistantToolDefinitions.definitions && name != "open_app") {
            withContext(Dispatchers.Main.immediate) { requireAvailable() }
            return executor.execute(name, args, userApproved = name in AssistantSession.actionTools)
        }
        return result(name) {
            requireAvailable()
            when (name) {
                "open_app" -> openApp(args)
                "call_contact" -> callContact(args)
                "control_media" -> controlMedia(args)
                "set_flashlight" -> flashlight(args)
                "open_settings" -> settings(args)
                "set_habit_done" -> habit(args)
                "finish_task" -> finishTask(args)
                "log_spend" -> logSpend(args)
                AssistantToolDefinitions.SEND_TO_COMPUTER -> sendToComputer(args)
                else -> error("Unsupported assistant tool")
            }
        }
    }

    /** Names that help the speech service hear app and contact names right. */
    internal data class SpeechHints(val apps: List<String>, val contacts: List<String>) {
        /** Contact names stay on the phone: only on-device recognition gets them. */
        fun forRecognizer(onDevice: Boolean): List<String> =
            (apps.take(180) + if (onDevice) contacts.take(180) else emptyList())
                .filter { it.length in 1..80 }
                .distinct()
                .take(360)
    }

    suspend fun speechHints(): SpeechHints =
        withContext(Dispatchers.IO) {
            AppAliasController.ensureLoaded(context)
            val apps = AppIndex.apps(context)
            val names = apps.flatMap {
                listOf(it.appLabel.toString()) + AppAliasController.aliasesFor(it.appPackage)
            }
            // Names stay with the selected speech service, never appended to the AI prompt.
            val contacts =
                if (hasPermission(Manifest.permission.READ_CONTACTS))
                    ContactsHelper.getAllContacts(context).map { it.name }
                else emptyList()
            SpeechHints(names, contacts)
        }

    private suspend fun openApp(args: JSONObject): JSONObject =
        withContext(Dispatchers.IO) {
            ToolInput.requireOnlyKeys(args, "query", "profile")
            val query = args.requiredString("query", 80)
            val profile = args.optionalString("profile", 8)
            if (profile != null && profile !in listOf("personal", "work"))
                throw ToolInputException("invalid_argument", "Choose personal or work.")
            AppAliasController.ensureLoaded(context)
            AppIndex.apps(context)
            val apps =
                AppIndex.snapshot()
                    .map { it.model }
                    .filter {
                        profile == null ||
                            (profile == "personal") == (it.user == Process.myUserHandle())
                    }
            val queries = queries("open_app", query, profile)
            val shortlist =
                VoiceMatcher.shortlist(
                    apps.map { app ->
                        val names =
                            listOf(app.appLabel.toString()) +
                                AppAliasController.aliasesFor(app.appPackage)
                        app to queries.maxOf { q -> names.maxOf { VoiceMatcher.score(q, it) } }
                    }
                )
            if (shortlist.isEmpty())
                throw ToolInputException("app_not_found", "No app named $query.")
            VoiceMatcher.confident(shortlist)?.let {
                return@withContext AppLaunchTools.launch(context, it, available)
            }
            // A profile is only worth naming when the same app is in both.
            val profiles = context.getSystemService(UserManager::class.java).userProfiles.size
            val choices =
                shortlist.map { (app, _) ->
                    val twin =
                        profiles > 1 &&
                            apps.any { it.appLabel == app.appLabel && it.user != app.user }
                    val work = app.user != Process.myUserHandle()
                    Pending(
                        UUID.randomUUID().toString(),
                        app.appLabel.toString(),
                        if (twin) (if (work) "work" else "personal") else "",
                    ) {
                        AppLaunchTools.launch(context, app, available)
                    }
                }
            requestChoice("open_app", "Open which app?", choices)
        }

    private suspend fun callContact(args: JSONObject): JSONObject =
        withContext(Dispatchers.IO) {
            ToolInput.requireOnlyKeys(args, "query")
            val query = args.requiredString("query", 80)
            if (!hasPermission(Manifest.permission.READ_CONTACTS))
                throw ToolInputException(
                    ActionTools.CONTACTS_PERMISSION,
                    "Allow Contacts access so I can find $query.",
                )
            ContactsHelper.clearCache()
            val contacts = ContactsHelper.getAllContacts(context)
            val queries = queries("call_contact", query)
            val shortlist =
                VoiceMatcher.shortlist(
                    contacts.map { contact ->
                        contact to queries.maxOf { VoiceMatcher.score(it, contact.name) }
                    }
                )
            if (shortlist.isEmpty())
                throw ToolInputException("contact_not_found", "No contact named $query.")
            suspend fun call(contact: com.vkpdeveloper.ftw.data.SearchResult.Contact): JSONObject {
                ContactsHelper.clearCache()
                if (
                    !hasPermission(Manifest.permission.READ_CONTACTS) ||
                        ContactsHelper.getAllContacts(context).none {
                            it.name == contact.name && it.phoneNumber == contact.phoneNumber
                        }
                )
                    throw ToolInputException(
                        "contact_changed",
                        "That contact changed. Please speak again.",
                    )
                // Never interpret USSD or service codes as a contact call.
                val number = contact.phoneNumber.replace(Regex("[ () .-]"), "")
                if (!Regex("\\+?[0-9]{3,20}").matches(number))
                    throw ToolInputException(
                        "invalid_number",
                        "Open this contact in your phone app to call.",
                    )
                return withContext(Dispatchers.Main.immediate) {
                    requireAvailable()
                    val direct = hasPermission(Manifest.permission.CALL_PHONE)
                    context.startActivity(
                        Intent(
                                if (direct) Intent.ACTION_CALL else Intent.ACTION_DIAL,
                                Uri.fromParts("tel", number, null),
                            )
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    message(
                        if (direct) "Calling ${contact.name}."
                        else "Opened dialer for ${contact.name}. Tap Call to continue."
                    )
                }
            }
            fun detail(contact: com.vkpdeveloper.ftw.data.SearchResult.Contact) =
                listOfNotNull(
                        contact.phoneType,
                        "··" + contact.phoneNumber.filter(Char::isDigit).takeLast(4),
                    )
                    .joinToString(" ")
            val single = VoiceMatcher.confident(shortlist)
            if (single != null) {
                // The dialer still waits for a tap; a direct call never goes out unseen.
                if (!hasPermission(Manifest.permission.CALL_PHONE)) return@withContext call(single)
                val ending =
                    listOfNotNull(
                            single.phoneType,
                            "ending " + single.phoneNumber.filter(Char::isDigit).takeLast(4),
                        )
                        .joinToString(" ")
                return@withContext requestChoice(
                    "call_contact",
                    "Call ${single.name}, $ending?",
                    listOf(Pending(UUID.randomUUID().toString(), "Call") { call(single) }),
                )
            }
            requestChoice(
                "call_contact",
                "Call which $query?",
                shortlist.map { (contact, _) ->
                    Pending(UUID.randomUUID().toString(), contact.name, detail(contact)) {
                        call(contact)
                    }
                },
            )
        }

    private fun queries(name: String, query: String, profile: String? = null): List<String> {
        val base = VoiceMatcher.normalize(query)
        // Alternatives may repair a name, never turn a different utterance into a new action.
        return listOf(query) +
            alternatives
                .filter {
                    it.name == name &&
                        VoiceMatcher.score(base, it.arguments.optString("query")) >= 50 &&
                        (name != "open_app" ||
                            it.arguments.optString("profile").takeUnless { p -> p == "null" } ==
                                profile)
                }
                .map { it.arguments.getString("query") }
    }

    private suspend fun controlMedia(args: JSONObject): JSONObject =
        withContext(Dispatchers.Main.immediate) {
            ToolInput.requireOnlyKeys(args, "action")
            val action = args.requiredString("action", 10)
            val required =
                when (action) {
                    "play" -> PlaybackState.ACTION_PLAY
                    "pause" -> PlaybackState.ACTION_PAUSE
                    "next" -> PlaybackState.ACTION_SKIP_TO_NEXT
                    "previous" -> PlaybackState.ACTION_SKIP_TO_PREVIOUS
                    else ->
                        throw ToolInputException(
                            "invalid_argument",
                            "Choose play, pause, next or previous.",
                        )
                }
            val manager = context.getSystemService(MediaSessionManager::class.java)
            val sessions =
                try {
                    manager.getActiveSessions(
                        ComponentName(context, MoneyLogNotificationListenerService::class.java)
                    )
                } catch (_: SecurityException) {
                    throw ToolInputException(
                        "media_permission",
                        "Allow CalmOS notification access to control media.",
                    )
                }
            val playing = sessions.filter { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            val candidates = playing.ifEmpty { sessions }
            if (candidates.isEmpty())
                throw ToolInputException("media_unavailable", "Start music in a media app first.")
            suspend fun send(controller: android.media.session.MediaController): JSONObject {
                requireAvailable()
                val state =
                    controller.playbackState
                        ?: throw ToolInputException(
                            "media_unavailable",
                            "This player is no longer available.",
                        )
                if (state.actions and required == 0L)
                    throw ToolInputException(
                        "media_unsupported",
                        "This player doesn't support $action.",
                    )
                when (action) {
                    "play" -> controller.transportControls.play()
                    "pause" -> controller.transportControls.pause()
                    "next" -> controller.transportControls.skipToNext()
                    "previous" -> controller.transportControls.skipToPrevious()
                }
                return message(
                    when (action) {
                        "next" -> "Next song requested."
                        "previous" -> "Previous song requested."
                        "pause" -> "Pause requested."
                        else -> "Play requested."
                    }
                )
            }
            if (candidates.size == 1) return@withContext send(candidates.single())
            requestChoice(
                "control_media",
                "Which player?",
                candidates.take(3).map { controller ->
                    val label =
                        runCatching {
                                context.packageManager
                                    .getApplicationLabel(
                                        context.packageManager.getApplicationInfo(
                                            controller.packageName,
                                            0,
                                        )
                                    )
                                    .toString()
                            }
                            .getOrDefault(controller.packageName)
                    Pending(UUID.randomUUID().toString(), label) {
                        withContext(Dispatchers.Main.immediate) { send(controller) }
                    }
                },
            )
        }

    private suspend fun flashlight(args: JSONObject): JSONObject =
        withContext(Dispatchers.Main.immediate) {
            ToolInput.requireOnlyKeys(args, "enabled")
            val enabled = args.requiredBoolean("enabled")
            val manager = context.getSystemService(CameraManager::class.java)
            val camera =
                manager.cameraIdList.firstOrNull {
                    manager
                        .getCameraCharacteristics(it)
                        .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                }
                    ?: throw ToolInputException(
                        "flashlight_unavailable",
                        "This device has no flashlight.",
                    )
            requireAvailable()
            manager.setTorchMode(camera, enabled)
            message(if (enabled) "Flashlight on." else "Flashlight off.")
        }

    private suspend fun settings(args: JSONObject): JSONObject =
        withContext(Dispatchers.Main.immediate) {
            ToolInput.requireOnlyKeys(args, "page")
            val page = args.requiredString("page", 30)
            val (action, label) =
                when (page) {
                    "developer" ->
                        Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS to "Developer options"
                    "general" -> Settings.ACTION_SETTINGS to "Settings"
                    "wifi" -> Settings.ACTION_WIFI_SETTINGS to "Wi-Fi settings"
                    "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS to "Bluetooth settings"
                    "notification_access" ->
                        Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS to "Notification access"
                    else ->
                        throw ToolInputException(
                            "invalid_argument",
                            "That settings shortcut isn't available.",
                        )
                }
            requireAvailable()
            try {
                context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: android.content.ActivityNotFoundException) {
                throw ToolInputException(
                    "settings_unavailable",
                    "Enable developer options in Android settings first.",
                )
            }
            message("Opening $label.")
        }

    private suspend fun habit(args: JSONObject): JSONObject =
        withContext(Dispatchers.IO) {
            ToolInput.requireOnlyKeys(args, "query", "done")
            val query = args.requiredString("query", 80)
            val done = args.requiredBoolean("done")
            HabitsRegistry.reload(context)
            val habits = HabitsRegistry.enabledOrdered()
            val exact = habits.filter {
                VoiceMatcher.normalize(it.name) == VoiceMatcher.normalize(query)
            }
            suspend fun mark(id: String, label: String): JSONObject {
                requireAvailable()
                RecordTools(context)
                    .markHabit(
                        JSONObject()
                            .put("habit_id", id)
                            .put("action", if (done) "mark" else "unmark")
                            .put("note", JSONObject.NULL)
                    )
                return message(if (done) "$label marked done." else "$label unmarked.")
            }
            if (exact.size == 1) return@withContext mark(exact.single().id, exact.single().name)
            if (habits.isEmpty())
                throw ToolInputException("habit_not_found", "Add a habit in CalmOS first.")
            requestChoice(
                "set_habit_done",
                "Which habit?",
                habits
                    .sortedByDescending { VoiceMatcher.score(query, it.name) }
                    .take(3)
                    .map { h ->
                        Pending(UUID.randomUUID().toString(), h.name) { mark(h.id, h.name) }
                    },
            )
        }

    private suspend fun finishTask(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "query")
        val query = args.requiredString("query", 80)
        val repo = TasksRepository(context)
        val open = repo.todayTasks().filterNot { it.done }
        if (open.isEmpty()) throw ToolInputException("task_not_found", "No open tasks today.")
        suspend fun finish(task: TaskItem): JSONObject {
            requireAvailable()
            if (!repo.setDone(task.id, true)) throw ToolInputException("task_not_found", "That task is gone.")
            return message("Marked ${task.text} done.")
        }
        val shortlist = VoiceMatcher.shortlist(open.map { it to VoiceMatcher.score(query, it.text) })
        VoiceMatcher.confident(shortlist)?.let { return finish(it) }
        if (shortlist.isEmpty()) throw ToolInputException("task_not_found", "No task like \"$query\" today.")
        // The same words twice: finishing either one is what was asked.
        if (shortlist.map { VoiceMatcher.normalize(it.first.text) }.distinct().size == 1)
            return finish(shortlist.first().first)
        return requestChoice(
            "finish_task",
            "Which task?",
            shortlist.map { (task, _) -> Pending(UUID.randomUUID().toString(), task.text) { finish(task) } },
        )
    }

    /** Like the drawer's "spent 250 food": the spend card opens prefilled, the user saves it. */
    private fun logSpend(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "amount", "note")
        val amount = args.optDouble("amount").takeIf { it > 0 && it < 100_000_000 }
            ?: throw ToolInputException("invalid_argument", "Say an amount above zero.")
        val note = args.optionalString("note", maxLength = 80).orEmpty()
        val repo = MoneyLogRepository(context)
        if (repo.ensureFinanceDirectory().isFailure)
            throw ToolInputException("spend_not_set_up", "Set up spending in Settings first.")
        val transaction =
            SmsTransactionParser.parseManualSpend("spent $amount $note".trim(), System.currentTimeMillis())
                ?: throw ToolInputException("invalid_argument", "Say an amount above zero.")
        requireAvailable()
        repo.addPending(transaction)
        context.startService(Intent(context, MoneyLogOverlayService::class.java))
        val shown = CurrencyController.format(Prefs(context), amount, if (amount % 1.0 == 0.0) 0 else 2)
        return message(if (note.isBlank()) "Spend card open for $shown." else "Spend card open for $shown, $note.")
    }

    /** Settings > Computers: a link opens in the computer's browser, anything else goes to its clipboard. */
    private fun sendToComputer(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "text")
        val text = args.requiredString("text", 4000).trim()
        val names = Link.readyConnections.map { it.peerName }.distinct()
        if (names.isEmpty()) throw ToolInputException("no_computer", "No computer is connected.")
        val isLink = Regex("^https?://\\S+$", RegexOption.IGNORE_CASE).matches(text)
        if (isLink) LinkClipboard.sendLink(text) else LinkClipboard.send(text)
        return message("Sent to ${names.joinToString(" and ")}.")
    }

    /** A question from [ActionTools] becomes the bar's own choice chips. */
    private suspend fun toJson(name: String, result: ActionResult): JSONObject = when (result) {
        is ActionResult.Done -> result.data
        is ActionResult.Choose -> requestChoice(
            name,
            result.prompt,
            result.options.map { option ->
                Pending(UUID.randomUUID().toString(), option.label, option.detail) { toJson(name, option.run()) }
            },
        )
    }

    private suspend fun requestChoice(
        name: String,
        prompt: String,
        choices: List<Pending>,
    ): JSONObject =
        withContext(Dispatchers.Main.immediate) {
            requireAvailable()
            pending = choices
            pendingTool = name
            JSONObject()
                .put("confirmation", true)
                .put("message", prompt)
                .put(
                    "choices",
                    JSONArray().apply {
                        choices.forEach {
                            put(
                                JSONObject()
                                    .put("id", it.id)
                                    .put("label", it.label)
                                    .put("detail", it.detail)
                            )
                        }
                    },
                )
        }

    private fun requireAvailable() {
        if (!available())
            throw ToolInputException("assistant_closed", "Assistant closed. No action was sent.")
    }

    private fun hasPermission(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun message(text: String) = JSONObject().put("message", AssistantSession.compact(text))

    private suspend fun result(name: String, run: suspend () -> JSONObject): JSONObject =
        try {
            JSONObject().put("ok", true).put("tool", name).put("data", run())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            JSONObject()
                .put("ok", false)
                .put("tool", name)
                .put(
                    "error",
                    JSONObject()
                        .put("code", (e as? ToolInputException)?.code ?: "tool_failed")
                        .put(
                            "message",
                            (e as? ToolInputException)?.message
                                ?: "Couldn't complete that action. Check the device before retrying.",
                        ),
                )
        }
}
