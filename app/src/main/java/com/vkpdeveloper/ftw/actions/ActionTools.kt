package com.vkpdeveloper.ftw.actions

import com.vkpdeveloper.ftw.ranker.UsageIds
import com.vkpdeveloper.ftw.ranker.UsageStore
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.os.Build
import android.os.Process
import android.provider.ContactsContract
import android.provider.Telephony
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.assistant.VoiceMatcher
import com.vkpdeveloper.ftw.chatgpt.tools.ChatGptToolSpec
import com.vkpdeveloper.ftw.chatgpt.tools.ToolApprovalPolicy
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInput
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInputException
import com.vkpdeveloper.ftw.chatgpt.tools.optionalFiniteDouble
import com.vkpdeveloper.ftw.chatgpt.tools.optionalString
import com.vkpdeveloper.ftw.chatgpt.tools.requiredString
import com.vkpdeveloper.ftw.helper.AppActionHelper
import com.vkpdeveloper.ftw.helper.AppAliasController
import com.vkpdeveloper.ftw.helper.ContactsHelper
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.helper.Person
import com.vkpdeveloper.ftw.helper.PhoneLine
import com.vkpdeveloper.ftw.helper.PhoneNumberHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** What an action did, or the question it needs answered first. */
sealed interface ActionResult {
    data class Done(val data: JSONObject) : ActionResult

    /**
     * One option is a confirmation ("Open WhatsApp"); several are a pick. [prompt]
     * is said aloud, so it is a question a person would ask, with the options in it.
     * A [guess] offers something that was not asked for: only a clear yes runs it.
     */
    data class Choose(val prompt: String, val options: List<Option>, val guess: Boolean = false) : ActionResult {
        data class Option(val label: String, val detail: String = "", val run: suspend () -> ActionResult)
    }
}

/**
 * Finishing jobs in other apps the allowed way (N61, N62, N44): intents and
 * app shortcuts that open the right screen with the details filled in. The
 * user always does the last step in that app. Android's chooser never shows:
 * one capable app opens, a named app is used, several are offered by name.
 * Shared by Chats and the assistant.
 */
class ActionTools(context: Context, private val canRun: () -> Boolean = { true }) {
    private val app = context.applicationContext

    suspend fun execute(name: String, args: JSONObject): ActionResult = when (name) {
        MESSAGE_CONTACT -> messageContact(args)
        NAVIGATE -> {
            ToolInput.requireOnlyKeys(args, "destination", "mode", "app")
            val place = args.requiredString("destination", 160)
            openIn(AppIntents.navigate(place, args.optionalString("mode", 12)), args.optionalString("app", 60), "There's no maps app on this phone.") {
                "Opening directions to $place in ${it.label}."
            }
        }
        BOOK_RIDE -> {
            ToolInput.requireOnlyKeys(args, "drop", "app")
            val drop = args.requiredString("drop", 160)
            openIn(AppIntents.rides(drop), args.optionalString("app", 60), "You need Uber or Ola to book a ride.") {
                "Opening ${it.label} for a ride to $drop. Confirm it there."
            }
        }
        PAY_UPI -> payUpi(args)
        PLAY_MEDIA -> {
            ToolInput.requireOnlyKeys(args, "query", "app")
            val query = args.requiredString("query", 160)
            openIn(listOf(AppIntents.playFromSearch(query)), args.optionalString("app", 60), "None of your music apps can play a song by name.") {
                "Asking ${it.label} to play $query."
            }
        }
        COMPOSE_EMAIL -> {
            ToolInput.requireOnlyKeys(args, "to", "subject", "body", "app")
            val intent = AppIntents.email(args.optionalString("to", 200), args.optionalString("subject", 200), args.optionalString("body", 4000))
            openIn(listOf(intent), args.optionalString("app", 60), "There's no email app on this phone.") {
                "Your email is ready in ${it.label}. Tap Send there."
            }
        }
        SHARE_TEXT -> {
            ToolInput.requireOnlyKeys(args, "text", "app")
            openIn(listOf(AppIntents.shareText(args.requiredString("text", 4000))), args.optionalString("app", 60), "There's no app here that can share text.") {
                "Your text is ready in ${it.label}. Finish sharing there."
            }
        }
        FIND_SHORTCUTS -> findShortcuts(args)
        RUN_SHORTCUT -> runShortcut(args)
        else -> throw ToolInputException("unknown_tool", "This tool is not available.")
    }

    // ---- N61, A47, A50: through the right app ----

    private suspend fun payUpi(args: JSONObject): ActionResult {
        ToolInput.requireOnlyKeys(args, "upi_id", "payee", "amount", "note", "app")
        val amount = args.optionalFiniteDouble("amount")
        if (amount != null && (amount <= 0.0 || amount > 100_000.0))
            throw ToolInputException("invalid_argument", "I can only fill in amounts up to 1,00,000 rupees.")
        val payee = args.optionalString("payee", 80)
        val intent = AppIntents.upi(args.requiredString("upi_id", 120), payee, amount, args.optionalString("note", 80))
            ?: throw ToolInputException("invalid_argument", "That UPI ID doesn't look right.")
        return openIn(listOf(intent), args.optionalString("app", 60), "There's no UPI app on this phone.") {
            "Your payment${payee?.let { name -> " to $name" }.orEmpty()} is ready in ${it.label}. Check it and enter your PIN there."
        }
    }

    /**
     * The first of [intents] each app can take, picked by [AppPicker]. A named
     * app that can't do this is an error, never a silent swap.
     */
    internal suspend fun openIn(
        intents: List<Intent>,
        named: String?,
        missing: String,
        done: (AppOption) -> String,
    ): ActionResult {
        // Labels come from the package manager, not AppIndex: the index keeps the launcher icon's name
        // with the user's rename on top, so the same spoken name could pick another app.
        val (handlers, options) = withContext(Dispatchers.IO) {
            val found = handlers(intents)
            found to found.keys.map(::label)
        }
        fun open(option: AppOption): ActionResult.Done {
            val (component, intent) = handlers.getValue(option.packageName)
            return ActionResult.Done(launched(Intent(intent).setComponent(component), option, done(option)))
        }
        val opens = HashMap<String, Double>()
        UsageStore.recent(app).first.forEach { row ->
            UsageIds.packageOf(row.itemId)?.let { opens.merge(it, row.opens, Double::plus) }
        }
        // Tenths of an open, so two lightly used apps still rank apart.
        return when (val pick = AppPicker.pick(options, named) { ((opens[it.packageName] ?: 0.0) * 10).toInt() }) {
            AppPick.None -> throw ToolInputException("app_not_found", missing)
            is AppPick.NotFound -> throw ToolInputException("app_not_found", "${pick.named} can't do that on this phone.")
            is AppPick.One -> openLaunched(pick.app, ::open)
            is AppPick.Several -> ActionResult.Choose(
                whichApp(pick.apps),
                pick.apps.map { option -> ActionResult.Choose.Option(option.label) { openLaunched(option, ::open) } },
            )
        }
    }

    private fun whichApp(apps: List<AppOption>) = "Which app should I use, ${Wording.either(apps.map { it.label })}?"

    private suspend fun openLaunched(option: AppOption, open: (AppOption) -> ActionResult.Done): ActionResult =
        withContext(Dispatchers.Main.immediate) { open(option) }

    /** Package -> the activity and intent it takes, in [intents] order. Never the chooser or FTW. */
    private fun handlers(intents: List<Intent>): Map<String, Pair<ComponentName, Intent>> {
        val found = LinkedHashMap<String, Pair<ComponentName, Intent>>()
        intents.forEach { intent ->
            app.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).forEach { info ->
                val pkg = info.activityInfo.packageName
                if (pkg != "android" && pkg != app.packageName && pkg !in found)
                    found[pkg] = ComponentName(pkg, info.activityInfo.name) to intent
            }
        }
        return found
    }

    private fun label(pkg: String): AppOption {
        val label = runCatching {
            app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
        return AppOption(pkg, label, listOf(label) + AppAliasController.aliasesFor(pkg))
    }

    private fun launched(intent: Intent, option: AppOption, message: String): JSONObject {
        if (!canRun()) throw ToolInputException("assistant_closed", "Assistant closed. Nothing was opened.")
        if (DeepModeManager.isActive(app) && DeepModeManager.isBlockedApp(option.packageName))
            throw ToolInputException("app_blocked", "${option.label} is blocked while deep mode is on.")
        try {
            app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            throw ToolInputException("app_unavailable", "I couldn't open ${option.label}.")
        } catch (_: SecurityException) {
            throw ToolInputException("app_unavailable", "I couldn't open ${option.label}.")
        }
        return JSONObject().put("message", message).put("app", option.label)
    }

    // ---- N44, A45: message someone in one line ----

    private suspend fun messageContact(args: JSONObject): ActionResult {
        ToolInput.requireOnlyKeys(args, "contact", "text", "app")
        val name = args.requiredString("contact", 80)
        val text = args.requiredString("text", 1000)
        val named = args.optionalString("app", 40)
        val apps = withContext(Dispatchers.IO) { messageApps() }
        // A wrong app name fails before any contact is read.
        val pick = AppPicker.pick(apps.keys.toList(), named)
        if (pick is AppPick.NotFound) throw ToolInputException("app_not_found", "$named isn't installed.")
        if (pick is AppPick.None) throw ToolInputException("app_not_found", "There's no messaging app on this phone.")
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED)
            throw ToolInputException(CONTACTS_PERMISSION, "I need to see your contacts to find ${Wording.asked(name)}.")
        val who = withContext(Dispatchers.IO) { PeopleMatch.find(ContactsHelper.people(app), name) }
        return WhichPerson.settle(who, name, "message", sure = { person ->
            // Without a likely number they pick one themselves, and that question already says what is missing.
            val missing = if (PeopleMatch.line(person, name) == null) "" else Wording.missing(person, name)
            WhichPerson.number(person, name, "message") { line -> messageVia(person, line, text, pick, apps, missing) }
        })
    }

    /**
     * Shows who it goes to before anything opens: one app to confirm, or several
     * to pick from. [missing] says that [line] isn't the number asked for.
     */
    private fun messageVia(
        person: Person,
        line: PhoneLine,
        text: String,
        pick: AppPick,
        apps: Map<AppOption, MessageApp>,
        missing: String,
    ): ActionResult {
        val name = Wording.name(person.name)
        val to = if (missing.isEmpty()) name else name + Wording.on(person, line, asked = true)
        val quoted = "\"${text.take(120)}\""
        return when (pick) {
            is AppPick.One -> ActionResult.Choose(
                "${missing}Do you want me to write $quoted to $to in ${pick.app.label}?",
                listOf(ActionResult.Choose.Option("Open ${pick.app.label}", Wording.detail(line)) { openMessage(name, line, text, pick.app, apps.getValue(pick.app)) }),
                guess = missing.isNotEmpty(),
            )
            is AppPick.Several -> ActionResult.Choose(
                "${missing}Writing $quoted to $to. ${whichApp(pick.apps)}",
                pick.apps.map { option ->
                    ActionResult.Choose.Option(option.label) { openMessage(name, line, text, option, apps.getValue(option)) }
                },
            )
            else -> error("No app to message with")
        }
    }

    private suspend fun openMessage(
        name: String,
        line: PhoneLine,
        text: String,
        option: AppOption,
        via: MessageApp,
    ): ActionResult {
        val number = line.number.replace(Regex("[ ().-]"), "")
        if (!Regex("\\+?[0-9]{3,20}").matches(number))
            throw ToolInputException("invalid_number", "$name's number won't work in ${option.label}.")
        val intent = withContext(Dispatchers.IO) {
            val international = PhoneNumberHelper.detect(number, app)?.e164 ?: number
            AppIntents.message(via, if (via == MessageApp.WHATSAPP) international else number, text)
                .map { Intent(it).setPackage(option.packageName) }
                .firstOrNull { app.packageManager.resolveActivity(it, PackageManager.MATCH_DEFAULT_ONLY) != null }
        } ?: throw ToolInputException("app_unavailable", "I couldn't open a chat in ${option.label}.")
        val shared = intent.action == Intent.ACTION_SEND
        val message =
            if (shared) "Your message is ready in ${option.label}. Pick $name, then tap Send."
            else "Your message to $name is ready in ${option.label}. Tap Send there."
        return withContext(Dispatchers.Main.immediate) {
            ActionResult.Done(launched(intent, option, message).put("contact", name).put("sent", false))
        }
    }

    /** Installed messaging apps, with the phone's SMS app shown as "SMS". */
    private fun messageApps(): Map<AppOption, MessageApp> = buildMap {
        MessageApp.entries.forEach { via ->
            val pkg = if (via == MessageApp.SMS) smsPackage() else via.packages.firstOrNull(::installed)
            if (pkg != null) put(AppOption(pkg, via.label, via.spoken + label(pkg).names), via)
        }
    }

    private fun smsPackage(): String? =
        Telephony.Sms.getDefaultSmsPackage(app)
            ?: app.packageManager.resolveActivity(
                Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("smsto:1")),
                PackageManager.MATCH_DEFAULT_ONLY,
            )?.activityInfo?.packageName?.takeIf { it != "android" }

    private fun installed(pkg: String) =
        runCatching { app.packageManager.getApplicationInfo(pkg, 0).enabled }.getOrDefault(false)

    // ---- N62: app shortcuts as tools ----

    private data class Found(val info: ShortcutInfo, val label: String, val app: AppOption, val score: Int)

    private suspend fun findShortcuts(args: JSONObject): ActionResult {
        ToolInput.requireOnlyKeys(args, "query", "app")
        val found = shortcuts(args.optionalString("query", 80), args.optionalString("app", 60))
        return ActionResult.Done(
            JSONObject().put("shortcuts", JSONArray().apply {
                found.take(FIND_LIMIT).forEach { put(JSONObject().put("app", it.app.label).put("label", it.label)) }
            }),
        )
    }

    /** The best shortcut runs; two apps tied for it are offered by name, never guessed. */
    private suspend fun runShortcut(args: JSONObject): ActionResult {
        ToolInput.requireOnlyKeys(args, "query", "app")
        val query = args.requiredString("query", 80)
        val found = shortcuts(query, args.optionalString("app", 60))
        val best = found.firstOrNull() ?: throw ToolInputException("shortcut_not_found", "None of your apps has a shortcut for \"$query\".")
        val tied = found.filter { it.score == best.score }.distinctBy { it.app.packageName }
        if (tied.size == 1) return start(best)
        return ActionResult.Choose(
            whichApp(tied.take(AppPicker.MAX_CHOICES).map { it.app }),
            tied.take(AppPicker.MAX_CHOICES).map { ActionResult.Choose.Option(it.app.label, it.label) { start(it) } },
        )
    }

    private suspend fun start(found: Found): ActionResult = withContext(Dispatchers.Main.immediate) {
        if (!canRun()) throw ToolInputException("assistant_closed", "Assistant closed. Nothing was opened.")
        if (DeepModeManager.isActive(app) && DeepModeManager.isBlockedApp(found.app.packageName))
            throw ToolInputException("app_blocked", "${found.app.label} is blocked while deep mode is on.")
        if (!AppActionHelper.startShortcut(app, found.info.`package`, found.info.id, found.info.userHandle))
            throw ToolInputException("app_unavailable", "I couldn't open that in ${found.app.label}.")
        ActionResult.Done(JSONObject().put("message", "Opening ${found.label} in ${found.app.label}.").put("app", found.app.label))
    }

    private suspend fun shortcuts(query: String?, appName: String?): List<Found> = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1)
            throw ToolInputException("shortcuts_unavailable", "App shortcuts need Android 7.1 or newer.")
        val launcher = app.getSystemService(LauncherApps::class.java)
        if (!launcher.hasShortcutHostPermission())
            throw ToolInputException(NOT_HOME_APP, "Only the home app can open app shortcuts.")
        var flags = LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
            LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
            LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) flags = flags or LauncherApps.ShortcutQuery.FLAG_MATCH_CACHED
        val users = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) launcher.profiles else listOf(Process.myUserHandle())
        val all = users.flatMap { user ->
            runCatching { launcher.getShortcuts(LauncherApps.ShortcutQuery().setQueryFlags(flags), user).orEmpty() }
                .getOrDefault(emptyList())
        }
        val apps = all.map { it.`package` }.distinct().associateWith(::label)
        val wanted = appName?.let { name ->
            when (val pick = AppPicker.pick(apps.values.toList(), name)) {
                is AppPick.One -> pick.app.packageName
                else -> throw ToolInputException("app_not_found", "$name has no shortcuts here.")
            }
        }
        val phoneApps = phoneApps()
        all.asSequence()
            .filter { it.isEnabled && (wanted == null || it.`package` == wanted) }
            // A person pinned from Contacts can dial the moment it opens, and Android won't say
            // which ones do. Calls go through call_contact, which asks first.
            .filterNot { it.isPinned && !it.isDynamic && !it.isDeclaredInManifest && it.`package` in phoneApps }
            .mapNotNull { info ->
                val labels = listOfNotNull(info.shortLabel?.toString(), info.longLabel?.toString()).filter(String::isNotBlank)
                val label = labels.firstOrNull() ?: return@mapNotNull null
                val score = if (query == null) 1 else labels.maxOf { ShortcutMatch.score(query, it) }
                if (score <= 0) return@mapNotNull null
                Found(info, label, apps.getValue(info.`package`), score)
            }
            .distinctBy { "${it.info.`package`}|${it.info.id}|${it.info.userHandle}" }
            .sortedByDescending { it.score }
            .toList()
    }

    /** The phone app and whatever shows contacts here. */
    private fun phoneApps(): Set<String> {
        val dialer = app.getSystemService(TelecomManager::class.java)?.defaultDialerPackage
        val contacts = Intent(Intent.ACTION_VIEW, ContactsContract.Contacts.CONTENT_URI)
        return app.packageManager.queryIntentActivities(contacts, 0).map { it.activityInfo.packageName }.toSet() + setOfNotNull(dialer)
    }

    companion object {
        const val MESSAGE_CONTACT = "message_contact"
        const val NAVIGATE = "navigate"
        const val BOOK_RIDE = "book_ride"
        const val PAY_UPI = "pay_upi"
        const val PLAY_MEDIA = "play_media"
        const val COMPOSE_EMAIL = "compose_email"
        const val SHARE_TEXT = "share_text"
        const val FIND_SHORTCUTS = "find_app_shortcuts"
        const val RUN_SHORTCUT = "run_app_shortcut"

        const val CONTACTS_PERMISSION = "contacts_permission"
        const val NOT_HOME_APP = "not_home_app"
        private const val FIND_LIMIT = 5

        private fun appArg() = ToolSpecs.nullableString("App the user named, or null.", 60)

        val specs: List<ChatGptToolSpec> = listOf(
            ToolSpecs.spec(
                MESSAGE_CONTACT,
                "Open a chat with a saved contact with a message typed in (WhatsApp, SMS, Telegram, Signal). Never sends: the user taps Send in that app. Requires user approval in chat.",
                "contact" to ToolSpecs.string("Contact name as said, plus mobile, work or the last four digits when the user picked one of their numbers. Never a whole phone number.", 80),
                "text" to ToolSpecs.string("The message, as the user would write it.", 1000),
                "app" to ToolSpecs.nullableString("App the user named; 'text' or 'SMS' means SMS. Else null.", 40),
                approval = ToolApprovalPolicy.REQUIRE_USER_APPROVAL,
            ),
            ToolSpecs.spec(
                NAVIGATE,
                "Open directions to a place in a maps app.",
                "destination" to ToolSpecs.string("Place or address.", 160),
                "mode" to ToolSpecs.nullableEnum("Travel mode, null for driving.", listOf("walk", "bike", "two_wheeler")),
                "app" to appArg(),
            ),
            ToolSpecs.spec(
                BOOK_RIDE,
                "Open a ride app with the drop set. The user confirms the ride there.",
                "drop" to ToolSpecs.string("Drop place or address.", 160),
                "app" to appArg(),
            ),
            ToolSpecs.spec(
                PAY_UPI,
                "Open a UPI app with a payment filled in. Nothing is paid until the user enters their PIN. Requires user approval in chat.",
                "upi_id" to ToolSpecs.string("Payee UPI ID, like name@bank. Never guessed.", 120),
                "payee" to ToolSpecs.nullableString("Payee name, or null.", 80),
                "amount" to ToolSpecs.nullableNumber("Rupees, or null."),
                "note" to ToolSpecs.nullableString("Note, or null.", 80),
                "app" to appArg(),
            ),
            ToolSpecs.spec(
                PLAY_MEDIA,
                "Play a song, artist, album or podcast by name in a music app. For play, pause or skip of what is playing, use control_media.",
                "query" to ToolSpecs.string("What to play.", 160),
                "app" to appArg(),
            ),
            ToolSpecs.spec(
                COMPOSE_EMAIL,
                "Open an email app with an email drafted. The user sends it. Requires user approval in chat.",
                "to" to ToolSpecs.nullableString("Email address, or null.", 200),
                "subject" to ToolSpecs.nullableString("Subject, or null.", 200),
                "body" to ToolSpecs.nullableString("Body, or null.", 4000),
                "app" to appArg(),
            ),
            ToolSpecs.spec(
                SHARE_TEXT,
                "Share text into an app. The user finishes sharing there.",
                "text" to ToolSpecs.string("Text to share.", 4000),
                "app" to appArg(),
            ),
            ToolSpecs.spec(
                FIND_SHORTCUTS,
                "List up to 5 app shortcuts matching words, like New event or Scan.",
                "query" to ToolSpecs.nullableString("Words to match, or null for any.", 80),
                "app" to appArg(),
            ),
            ToolSpecs.spec(
                RUN_SHORTCUT,
                "Run an app's own shortcut by what it does, like 'new event' or 'scan document'. The phone matches it and asks which app when two fit.",
                "query" to ToolSpecs.string("What the shortcut does.", 80),
                "app" to appArg(),
            ),
        )

        val names: Set<String> = specs.map { it.name }.toSet()

        /** Tools that open another app: the assistant's one action for the request. */
        val opening: Set<String> = names - FIND_SHORTCUTS

        /**
         * Chat has no choice chips: a one-option confirmation already passed its
         * approval card, and a real choice or a guess goes back to the model to ask.
         */
        suspend fun forChat(result: ActionResult): JSONObject = when (result) {
            is ActionResult.Done -> result.data
            is ActionResult.Choose ->
                if (result.options.size == 1 && !result.guess) forChat(result.options.single().run())
                else JSONObject()
                    .put("needs_choice", true)
                    .put("question", result.prompt)
                    .put("options", JSONArray(result.options.map { it.label }))
                    .put("instruction", "Ask the user which one, then call this tool again with their pick.")
        }
    }
}

/** How well a shortcut label fits a request: whole label best, then words in common. */
internal object ShortcutMatch {
    fun score(query: String, label: String): Int {
        val q = VoiceMatcher.normalize(query)
        val l = VoiceMatcher.normalize(label)
        if (q.isEmpty() || l.isEmpty()) return 0
        if (q == l) return 100
        if (l.contains(q)) return 85
        if (q.contains(l) && l.length >= 3) return 80
        val qWords = q.split(' ').filter { it.length > 1 && it !in STOP }.toSet()
        val lWords = l.split(' ').filter { it.length > 1 && it !in STOP }.toSet()
        if (qWords.isEmpty() || lWords.isEmpty()) return 0
        val common = lWords.count { lw -> qWords.any { qw -> wordsMatch(qw, lw) } }
        if (common == 0) return 0
        return (60 * common / lWords.size).coerceAtMost(75)
    }

    /** Same word, a plural, or a compound ending in it ("checklist" fits "list"). */
    private fun wordsMatch(a: String, b: String): Boolean =
        a == b ||
            (b.length > 3 && a.startsWith(b.dropLast(1))) ||
            (a.length > 3 && b.startsWith(a.dropLast(1))) ||
            (b.length >= 4 && a.endsWith(b)) ||
            (a.length >= 4 && b.endsWith(a))

    private val STOP = setOf("a", "an", "the", "my", "to", "with", "on", "in", "of", "open", "start", "new")
}
