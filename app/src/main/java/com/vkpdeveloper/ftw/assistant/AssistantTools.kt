package com.vkpdeveloper.ftw.assistant

import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.actions.ActionResult
import com.vkpdeveloper.ftw.actions.ActionTools
import com.vkpdeveloper.ftw.actions.PeopleMatch
import com.vkpdeveloper.ftw.actions.PhoneControls
import com.vkpdeveloper.ftw.actions.ScreenPullTool
import com.vkpdeveloper.ftw.actions.WhichPerson
import com.vkpdeveloper.ftw.actions.Who
import com.vkpdeveloper.ftw.actions.Wording
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.UserManager
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.chatgpt.BlockedCapabilities
import com.vkpdeveloper.ftw.chatgpt.tools.AppLaunchTools
import com.vkpdeveloper.ftw.chatgpt.tools.ChatGptToolExecutor
import com.vkpdeveloper.ftw.chatgpt.tools.ClockRequest
import com.vkpdeveloper.ftw.chatgpt.tools.ClockTools
import com.vkpdeveloper.ftw.chatgpt.tools.RecordTools
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInput
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInputException
import com.vkpdeveloper.ftw.chatgpt.tools.optionalString
import com.vkpdeveloper.ftw.chatgpt.tools.requiredBoolean
import com.vkpdeveloper.ftw.chatgpt.tools.requiredString
import com.vkpdeveloper.ftw.finance.MoneyLogNotificationListenerService
import com.vkpdeveloper.ftw.tasks.TaskItem
import com.vkpdeveloper.ftw.tasks.TasksRepository
import com.vkpdeveloper.ftw.habits.HabitsRegistry
import com.vkpdeveloper.ftw.helper.AppAliasController
import com.vkpdeveloper.ftw.helper.AppIndex
import com.vkpdeveloper.ftw.helper.ContactsHelper
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.helper.Person
import com.vkpdeveloper.ftw.helper.PhoneLine
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import com.vkpdeveloper.ftw.link.Link
import com.vkpdeveloper.ftw.link.LinkClipboard

internal class AssistantTools(
    private val context: Context,
    /** Says a line and returns once it has been heard, or at once when nothing is spoken. */
    private val announce: suspend (String) -> Unit = {},
    /** False when a computer is asking: nobody at the phone has said yes, so no call starts. */
    private val onPhone: Boolean = true,
    private val available: () -> Boolean,
) {
    private val executor = ChatGptToolExecutor(context, available)
    private val actions = ActionTools(context, available)
    private val screenPull = ScreenPullTool(context, actions)
    private val controls = PhoneControls(context, announce, ::requireAvailable)

    private data class Pending(
        val id: String,
        val label: String,
        val detail: String = "",
        val run: suspend () -> JSONObject,
    )

    private var pending = emptyList<Pending>()
    private var pendingTool = ""
    private var alternatives = emptyList<AssistantCommand>()

    fun ringing() = controls.ringing()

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
                    "That question is gone. Ask me again.",
                )
        }
    }

    suspend fun execute(name: String, args: JSONObject): JSONObject {
        if (!AiGate.toolAllowed(context, name))
            return result(name) { throw ToolInputException("scope_off", "That's turned off in your AI settings.") }
        // Ending early is a deliberate hold and confirm, which only home offers.
        if (name == "set_deep_mode" && !args.optBoolean("active") && DeepModeManager.isActive(context))
            return result(name) {
                throw ToolInputException("end_on_home", "To end deep mode, hold End on home.")
            }
        if (name in ActionTools.names || name == AssistantToolDefinitions.SAVE_FROM_SCREEN)
            return result(name) {
                requireAvailable()
                val done = if (name in ActionTools.names) actions.execute(name, args) else screenPull.save(args)
                toJson(name, done)
            }
        if (name == "set_alarm" || name == "start_timer") return result(name) { clock(name, args) }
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
                "open_settings" -> message(onMain { controls.openSettings(args) })
                "set_volume" -> message(onMain { controls.volume(args) })
                "set_do_not_disturb" -> toJson(name, onMain { controls.doNotDisturb(args) })
                "turn_off_alarm" -> toJson(name, controls.turnOffAlarm(args))
                "show_clock" -> message(onMain { controls.showClock(args) })
                "show_recent_calls" -> message(onMain { controls.recentCalls(args) })
                "set_habit_done" -> habit(args)
                "finish_task" -> finishTask(args)
                "log_spend" -> toJson(name, logSpend(args))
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
                throw ToolInputException("app_not_found", "I can't find an app called $query.")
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
            requestChoice(
                "open_app",
                if (choices.size == 1) "Do you mean ${choices.single().label}?"
                else "Which app should I open, ${Wording.either(choices.map { listOf(it.detail, it.label).filter(String::isNotEmpty).joinToString(" ") })}?",
                choices,
            )
        }

    /** Said first: the Clock app comes in front for a moment to do it, which would cut the words off. */
    private suspend fun clock(name: String, args: JSONObject): JSONObject = onMain {
        val request = ClockRequest.parse(name, args)
        requireAvailable()
        controls.sayFirst(ClockTools.words(context, request))
        requireAvailable()
        ClockTools.handOff(context, request)
    }

    /** Nothing is dialled before the user says yes or picks who and which number. */
    private suspend fun callContact(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "query")
        val query = args.requiredString("query", 80).trim()
        if (!onPhone)
            throw ToolInputException("phone_only", "I can only start a call from the phone itself. Ask me there.")
        if (query.none(Char::isLetter) && query.count(Char::isDigit) >= 3) return dial(dialable(query, "that number"), query)
        val emergency = emergencies.matches(query)
        if (!hasPermission(Manifest.permission.READ_CONTACTS)) {
            if (emergency) return dialEmergency()
            throw ToolInputException(
                ActionTools.CONTACTS_PERMISSION,
                "I need to see your contacts to find ${Wording.asked(query)}.",
            )
        }
        val who = withContext(Dispatchers.IO) {
            PeopleMatch.find(ContactsHelper.people(context), query, queries("call_contact", query).drop(1))
        }
        if (emergency && (who is Who.Near || who is Who.Nobody)) return dialEmergency()
        val direct = hasPermission(Manifest.permission.CALL_PHONE)
        val ask: suspend (Person) -> ActionResult = { person ->
            val line = PeopleMatch.line(person, query)
            val name = Wording.name(person.name)
            val missing = Wording.missing(person, query)
            when {
                line == null -> WhichPerson.number(person, query, "call") { call(person, it, direct) }
                direct -> ActionResult.Choose(
                    if (missing.isEmpty()) "Do you want me to call $name${Wording.on(person, line, asked = PeopleMatch.askedLine(person, query) != null)}?"
                    else "${missing}Do you want me to call ${Wording.instead(person, line)}?",
                    listOf(ActionResult.Choose.Option("Call", Wording.detail(line)) { call(person, line, direct) }),
                )
                else -> ActionResult.Choose(
                    "I need phone access to call $name for you. Do you want me to open the dialer instead?",
                    listOf(ActionResult.Choose.Option("Open dialer", Wording.detail(line)) { call(person, line, direct) }),
                )
            }
        }
        val answer = WhichPerson.settle(
            who,
            query,
            "call",
            sure = ask,
            // Who is settled, but not that it's another number than the one asked for.
            picked = { person ->
                if (PeopleMatch.missingLine(person, query) != null) ask(person)
                else WhichPerson.number(person, query, "call") { call(person, it, direct) }
            },
        )
        return toJson("call_contact", answer).apply {
            if (!direct) put(BlockedCapabilities.NEEDS, BlockedCapabilities.CALL_PERMISSION)
        }
    }

    /**
     * Calls after the words are over, because the phone app takes the sound.
     * Closing the bar or tapping Cancel while it talks means there is no call.
     * Without [direct] the user only agreed to the dialer, even if phone access
     * was turned on since.
     */
    private suspend fun call(person: Person, line: PhoneLine, direct: Boolean): ActionResult {
        val name = Wording.name(person.name)
        val saved = hasPermission(Manifest.permission.READ_CONTACTS) &&
            ContactsHelper.people(context).any { it.name == person.name && it.lines.any { l -> l.number == line.number } }
        if (!saved)
            throw ToolInputException("contact_changed", "That contact just changed, so I didn't call. Ask me again.")
        val number = dialable(line.number, "$name's number")
        // Android only lets its own phone app call these.
        if (!direct || !hasPermission(Manifest.permission.CALL_PHONE) || isEmergency(number))
            return ActionResult.Done(dial(number, "$name's number"))
        return withContext(Dispatchers.Main.immediate) {
            val intent = Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent.resolveActivity(context.packageManager) == null) throw noPhoneApp()
            val words = "Okay, calling $name."
            requireAvailable()
            announce(words)
            requireAvailable()
            context.startActivity(intent)
            ActionResult.Done(message(words))
        }
    }

    private suspend fun dial(number: String, what: String): JSONObject = onMain {
        requireAvailable()
        try {
            context.startActivity(
                Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: ActivityNotFoundException) {
            throw noPhoneApp()
        }
        message("${what.replaceFirstChar(Char::uppercaseChar)} is ready in the dialer. Tap Call there.")
    }

    private val emergencies = Regex("(?:an? |the )?(?:${AssistantCommandRouter.EMERGENCY})", RegexOption.IGNORE_CASE)

    /** Every mobile phone takes 112 to the local emergency line, whatever that is dialled as at home. */
    private suspend fun dialEmergency() = dial("112", "112, the emergency number,")

    /** Service codes can change how the phone works, so they are never dialled from here. */
    private fun dialable(number: String, what: String): String =
        number.replace(Regex("[\\p{Z}\\p{Cf}().-]"), "").takeIf(Regex("\\+?[0-9]{3,20}")::matches)
            ?: throw ToolInputException("invalid_number", "I can't call $what from here. Dial it in your phone app.")

    private fun noPhoneApp() = ToolInputException("calls_unavailable", "This device can't make calls.")

    /** Three digits are emergency and service lines somewhere, even when this SIM doesn't list them. */
    private fun isEmergency(number: String): Boolean =
        number.length <= 3 ||
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    context.getSystemService(TelephonyManager::class.java).isEmergencyNumber(number)
                else @Suppress("DEPRECATION") PhoneNumberUtils.isEmergencyNumber(number)
            }.getOrDefault(false)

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
                    "play" -> PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE
                    "pause" -> PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE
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
                        "I need notification access to control what's playing.",
                    )
                }
            if (sessions.isEmpty())
                throw ToolInputException("media_unavailable", "Nothing is playing. Start something in your music app first.")
            // Android lists the most recent player first. The one playing is meant, and while the
            // microphone holds the sound even that one can be on pause.
            val meant = sessions.filter { it.playbackState?.state == PlaybackState.STATE_PLAYING }.ifEmpty { sessions }
            val player = meant.firstOrNull { (it.playbackState?.actions ?: 0L) and required != 0L }
            val app = appLabel((player ?: meant.first()).packageName)
            if (player == null)
                throw ToolInputException(
                    "media_unsupported",
                    when (action) {
                        "next" -> "$app can't skip ahead right now."
                        "previous" -> "$app can't go back right now."
                        else -> "$app won't let me $action it right now."
                    },
                )
            requireAvailable()
            when (action) {
                "play" -> player.transportControls.play()
                "pause" -> player.transportControls.pause()
                "next" -> player.transportControls.skipToNext()
                "previous" -> player.transportControls.skipToPrevious()
            }
            message(
                when (action) {
                    "next" -> "Skipping to the next one."
                    "previous" -> "Going back one."
                    "pause" -> "Pausing $app."
                    else -> "Resuming $app."
                }
            )
        }

    private fun appLabel(pkg: String): String =
        runCatching {
            context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault("That app")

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
                        "This phone has no flashlight.",
                    )
            requireAvailable()
            try {
                manager.setTorchMode(camera, enabled)
            } catch (_: CameraAccessException) {
                throw ToolInputException("flashlight_busy", "The camera is in use, so the flashlight won't switch.")
            }
            message(if (enabled) "The flashlight is on." else "The flashlight is off.")
        }

    private suspend fun habit(args: JSONObject): JSONObject =
        withContext(Dispatchers.IO) {
            ToolInput.requireOnlyKeys(args, "query", "done")
            val query = args.requiredString("query", 80)
            val done = args.requiredBoolean("done")
            HabitsRegistry.reload(context)
            val habits = HabitsRegistry.enabledOrdered()
            suspend fun mark(id: String, label: String): JSONObject {
                requireAvailable()
                RecordTools(context)
                    .markHabit(
                        JSONObject()
                            .put("habit_id", id)
                            .put("action", if (done) "mark" else "unmark")
                            .put("note", JSONObject.NULL)
                    )
                return message(if (done) "I've marked $label done for today." else "$label is no longer marked done for today.")
            }
            if (habits.isEmpty())
                throw ToolInputException("habit_not_found", "You don't have any habits yet. Add one in CalmOS first.")
            val shortlist = VoiceMatcher.shortlist(habits.map { it to VoiceMatcher.score(query, it.name) })
            VoiceMatcher.confident(shortlist)?.let { return@withContext mark(it.id, it.name) }
            if (shortlist.isEmpty())
                throw ToolInputException("habit_not_found", "I can't find a habit called $query.")
            requestChoice(
                "set_habit_done",
                if (shortlist.size == 1) "Do you mean ${shortlist.single().first.name}?"
                else "Which habit do you mean, ${Wording.either(shortlist.map { it.first.name })}?",
                shortlist.map { (habit, _) -> Pending(UUID.randomUUID().toString(), habit.name) { mark(habit.id, habit.name) } },
            )
        }

    private suspend fun finishTask(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "query")
        val query = args.requiredString("query", 80)
        val repo = TasksRepository(context)
        val open = repo.todayTasks().filterNot { it.done }
        if (open.isEmpty()) throw ToolInputException("task_not_found", "You have no open tasks today.")
        suspend fun finish(task: TaskItem): JSONObject {
            requireAvailable()
            if (!repo.setDone(task.id, true)) throw ToolInputException("task_not_found", "That task is gone.")
            return message("I've ticked off \"${task.text}\".")
        }
        val shortlist = VoiceMatcher.shortlist(open.map { it to VoiceMatcher.score(query, it.text) })
        VoiceMatcher.confident(shortlist)?.let { return finish(it) }
        if (shortlist.isEmpty()) throw ToolInputException("task_not_found", "I can't find \"$query\" in today's tasks.")
        // The same words twice: finishing either one is what was asked.
        if (shortlist.map { VoiceMatcher.normalize(it.first.text) }.distinct().size == 1)
            return finish(shortlist.first().first)
        return requestChoice(
            "finish_task",
            if (shortlist.size == 1) "Do you mean \"${shortlist.single().first.text}\"?"
            else "Which task did you finish, ${Wording.either(shortlist.map { "\"${it.first.text}\"" })}?",
            shortlist.map { (task, _) -> Pending(UUID.randomUUID().toString(), task.text) { finish(task) } },
        )
    }

    /** Like the drawer's "spent 250 food": the spend card opens prefilled, the user saves it. */
    private fun logSpend(args: JSONObject): ActionResult {
        ToolInput.requireOnlyKeys(args, "amount", "note")
        val amount = args.optDouble("amount").takeIf { it > 0 && it < 100_000_000 }
            ?: throw ToolInputException("invalid_argument", "Say an amount above zero.")
        val note = args.optionalString("note", maxLength = 80).orEmpty()
        requireAvailable()
        return screenPull.spendCard(amount, note)
    }

    /** Settings > Computers: a link opens in the computer's browser, anything else goes to its clipboard. */
    private fun sendToComputer(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "text")
        val text = args.requiredString("text", 4000).trim()
        val names = Link.readyConnections.map { it.peerName }.distinct()
        if (names.isEmpty()) throw ToolInputException("no_computer", "None of your computers is connected right now.")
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
            throw ToolInputException("assistant_closed", "You closed me, so I didn't do that.")
    }

    private suspend fun <T> onMain(run: suspend () -> T): T = withContext(Dispatchers.Main.immediate) { run() }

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
                                ?: "Something went wrong. Check if it worked before asking again.",
                        ),
                )
        }
}
