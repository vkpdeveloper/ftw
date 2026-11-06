package com.vkpdeveloper.ftw.actions

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.location.Geocoder
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Process
import androidx.core.content.ContextCompat
import com.vkpdeveloper.ftw.ai.AiRisk
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.ai.AiToolInfo
import com.vkpdeveloper.ftw.ai.AiTools
import com.vkpdeveloper.ftw.assistant.VoiceMatcher
import com.vkpdeveloper.ftw.chatgpt.tools.ChatGptToolSpec
import com.vkpdeveloper.ftw.chatgpt.tools.ToolApprovalPolicy
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInput
import com.vkpdeveloper.ftw.chatgpt.tools.ToolInputException
import com.vkpdeveloper.ftw.chatgpt.tools.optionalFiniteDouble
import com.vkpdeveloper.ftw.chatgpt.tools.optionalInt
import com.vkpdeveloper.ftw.chatgpt.tools.optionalString
import com.vkpdeveloper.ftw.chatgpt.tools.requiredString
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.finance.MoneyLogNotificationListenerService
import com.vkpdeveloper.ftw.helper.AppActionHelper
import com.vkpdeveloper.ftw.helper.AppAliasController
import com.vkpdeveloper.ftw.helper.AppIndex
import com.vkpdeveloper.ftw.helper.ContactsHelper
import com.vkpdeveloper.ftw.helper.DeepModeManager
import com.vkpdeveloper.ftw.helper.isDefaultLauncher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Finishing jobs in other apps the allowed way (N61, N62, N44): intents and
 * app shortcuts that open the right screen with the details filled in. The
 * user always does the last step in that app, so nothing here sends, pays or
 * taps for them. Shared by Chats and the assistant.
 */
class ActionTools(context: Context, private val canRun: () -> Boolean = { true }) {
    private val appContext = context.applicationContext

    suspend fun execute(name: String, args: JSONObject): JSONObject = when (name) {
        NAVIGATE -> navigate(args)
        BOOK_RIDE -> bookRide(args, null)
        PLAY_MEDIA -> playMedia(args)
        OPEN_WEB_SEARCH -> webSearch(args)
        OPEN_URL -> openUrl(args)
        COMPOSE_EMAIL -> composeEmail(args)
        SHARE_TEXT -> shareText(args)
        PAY_UPI -> payUpi(args)
        DRAFT_MESSAGE -> {
            val draft = prepareMessage(args)
            openMessage(draft)
        }
        LIST_APP_SHORTCUTS -> listShortcuts(args)
        OPEN_SHORTCUT -> openShortcut(args, choose = null)
        else -> throw ToolInputException("unknown_tool", "This tool is not available.")
    }

    // ---- N61: through the right app ----

    private suspend fun navigate(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "destination", "mode")
        val asked = args.requiredString("destination", 160)
        val mode = args.optionalString("mode", 12)
        val place = resolvePlace(asked)
        val handler = launchFirst(AppIntents.navigate(place.address, mode), "No maps app can show directions.")
        return message("Opening ${handler.label} to ${place.spoken}.", handler)
    }

    /** Also used by the assistant's "Use Ola instead" choice. */
    suspend fun bookRide(args: JSONObject, forceApp: String?): JSONObject {
        ToolInput.requireOnlyKeys(args, "drop", "app")
        val asked = args.requiredString("drop", 160)
        val wanted = forceApp ?: when (args.optionalString("app", 10)?.lowercase()) {
            "uber" -> AppIntents.UBER
            "ola" -> AppIntents.OLA
            null -> null
            else -> throw ToolInputException("invalid_arguments", "Choose uber or ola.")
        }
        val installed = RIDE_APPS.filter { isInstalled(it) }
        val app = wanted?.also {
            if (it !in installed) throw ToolInputException("app_not_installed", "${rideLabel(it)} isn't installed.")
        } ?: installed.firstOrNull()
            ?: throw ToolInputException("app_not_installed", "Install Uber or Ola to book a ride.")
        val place = resolvePlace(asked)
        val coords = geocode(place.address)
        val intent = AppIntents.ride(app, place.address, coords?.first, coords?.second)
            ?: throw ToolInputException("app_unavailable", "That ride app can't be opened.")
        launch(intent, "${rideLabel(app)} couldn't be opened.")
        val other = installed.firstOrNull { it != app }
        return JSONObject()
            .put("message", "Opening ${rideLabel(app)} with drop: ${place.spoken}.")
            .put("app", rideLabel(app))
            .put("note", "The ride is only booked when the user confirms in ${rideLabel(app)}.")
            .apply { if (other != null) put("other_app", rideLabel(other)) }
    }

    private suspend fun playMedia(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "query", "app")
        val query = args.requiredString("query", 160)
        val appQuery = args.optionalString("app", 60)
        val pkg = appQuery?.let { resolveAppPackage(it) }
        // A player that is already running takes the search directly (A47).
        val session = withContext(Dispatchers.Main.immediate) { mediaSessionFor(pkg) }
        if (session != null) {
            withContext(Dispatchers.Main.immediate) {
                requireRunnable()
                session.transportControls.playFromSearch(query, Bundle())
            }
            return JSONObject().put("message", "Playing $query on ${appLabel(session.packageName)}.")
        }
        val candidates = if (pkg != null) listOf(pkg) else listOfNotNull(playersInstalled().firstOrNull())
        val target = candidates.firstOrNull()
            ?: throw ToolInputException("app_not_found", "No music app here can play by name.")
        val intent = AppIntents.playFromSearch(query, target)
        if (resolve(intent) == null) {
            throw ToolInputException("media_unsupported", "${appLabel(target)} can't play by name. Open it and search there.")
        }
        launch(intent, "${appLabel(target)} couldn't be opened.")
        return JSONObject().put("message", "Playing $query on ${appLabel(target)}.")
    }

    private suspend fun webSearch(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "query")
        val query = args.requiredString("query", 200)
        val handler = launchFirst(AppIntents.webSearch(query), "No browser can search the web.")
        return message("Searching the web for $query.", handler)
    }

    private suspend fun openUrl(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "url")
        val intent = AppIntents.openUrl(args.requiredString("url", 2000))
            ?: throw ToolInputException("invalid_arguments", "Only web links can be opened.")
        val handler = launchFirst(listOf(intent), "No browser can open that link.")
        return message("Opening the link in ${handler.label}.", handler)
    }

    private suspend fun composeEmail(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "to", "subject", "body")
        val intent = AppIntents.email(
            args.optionalString("to", 200),
            args.optionalString("subject", 200),
            args.optionalString("body", 4000),
        )
        val handler = launchFirst(listOf(intent), "No email app is set up.")
        return message("Opened ${handler.label} with the email filled in. You send it.", handler)
    }

    private suspend fun shareText(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "text")
        launch(AppIntents.share(args.requiredString("text", 4000)), "Sharing isn't available.")
        return JSONObject().put("message", "Pick where to share it.")
    }

    private suspend fun payUpi(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "upi_id", "payee", "amount", "note")
        val amount = args.optionalFiniteDouble("amount")
        if (amount != null && (amount <= 0.0 || amount > 100_000.0)) {
            throw ToolInputException("invalid_arguments", "Amount must be between 1 and 1,00,000.")
        }
        val intent = AppIntents.upi(
            args.requiredString("upi_id", 120),
            args.optionalString("payee", 80),
            amount,
            args.optionalString("note", 80),
        ) ?: throw ToolInputException("invalid_arguments", "That UPI ID doesn't look right.")
        val handler = launchFirst(listOf(intent), "No UPI app is installed.")
        return message("Opened ${handler.label}. Check the details and enter your PIN there.", handler)
    }

    // ---- N44 + A45: message someone in one line ----

    data class MessageDraft(
        val contactName: String,
        val number: String,
        val text: String,
        val channel: AppIntents.MessageChannel,
        /** Other channels that would also work, for "Send by SMS" style choices. */
        val alternatives: List<AppIntents.MessageChannel>,
    ) {
        val target: String get() = "${channel.label} to $contactName"
    }

    /** Resolves the contact like call_contact and picks a channel. Opens nothing. */
    suspend fun prepareMessage(args: JSONObject): MessageDraft {
        ToolInput.requireOnlyKeys(args, "contact", "text", "channel")
        val name = args.requiredString("contact", 80)
        val text = args.requiredString("text", 1000)
        val asked = args.optionalString("channel", 10)?.let {
            AppIntents.MessageChannel.from(it) ?: throw ToolInputException("invalid_arguments", "Choose whatsapp, sms or telegram.")
        }
        val contact = resolveContact(name)
        val available = AppIntents.MessageChannel.entries.filter { channelAvailable(it) }
        val channel = asked?.also {
            if (it !in available) throw ToolInputException("app_not_installed", "${it.label} isn't installed.")
        } ?: available.firstOrNull { it == AppIntents.MessageChannel.WHATSAPP } ?: AppIntents.MessageChannel.SMS
        return MessageDraft(contact.name, contact.phoneNumber, text, channel, available - channel)
    }

    suspend fun openMessage(draft: MessageDraft): JSONObject {
        val intent = AppIntents.message(draft.channel, draft.number, draft.text)
            ?: throw ToolInputException("invalid_number", "That contact has no number ${draft.channel.label} can use.")
        if (draft.channel == AppIntents.MessageChannel.WHATSAPP && !isInstalled(AppIntents.WHATSAPP)) {
            intent.setPackage(AppIntents.WHATSAPP_BUSINESS)
        }
        launch(intent, "${draft.channel.label} couldn't be opened.")
        return JSONObject()
            .put("message", "${draft.target}: \"${draft.text}\". Tap send in ${draft.channel.label}.")
            .put("contact", draft.contactName)
            .put("channel", draft.channel.id)
            .put("sent", false)
    }

    private suspend fun resolveContact(name: String): SearchResult.Contact = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            throw ToolInputException("contacts_permission", "Allow Contacts access for FTW, then try again.")
        }
        val contacts = ContactsHelper.getAllContacts(appContext)
        val scored = contacts.map { it to VoiceMatcher.score(name, it.name) }.sortedByDescending { it.second }
        val best = scored.firstOrNull()?.takeIf { it.second > 50 }
            ?: throw ToolInputException("contact_not_found", "No contact named $name.")
        val tied = scored.filter { it.second == best.second && it.first.name != best.first.name }
        if (tied.isNotEmpty()) {
            val names = (listOf(best) + tied).take(3).joinToString(" or ") { it.first.name }
            throw ToolInputException("contact_ambiguous", "Which one: $names?")
        }
        best.first
    }

    // ---- N62: app shortcuts as tools ----

    data class FoundShortcut(val info: ShortcutInfo, val label: String, val appLabel: String, val score: Int)

    private suspend fun listShortcuts(args: JSONObject): JSONObject {
        ToolInput.requireOnlyKeys(args, "query", "app", "limit")
        val limit = args.optionalInt("limit", 1, 30) ?: 15
        val found = findShortcuts(args.optionalString("query", 80), args.optionalString("app", 60))
        return JSONObject().put("shortcuts", JSONArray().apply {
            found.take(limit).forEach {
                put(JSONObject()
                    .put("app", it.appLabel)
                    .put("label", it.label)
                    .put("kind", kindOf(it.info)))
            }
        })
    }

    /**
     * Opens the best shortcut for [args]. When two apps fit equally, [choose]
     * gets them (the assistant shows two text choices); without it the call
     * fails with the names so the model can ask.
     */
    suspend fun openShortcut(
        args: JSONObject,
        choose: (suspend (List<FoundShortcut>) -> JSONObject)?,
    ): JSONObject {
        ToolInput.requireOnlyKeys(args, "query", "app")
        val query = args.requiredString("query", 80)
        val found = findShortcuts(query, args.optionalString("app", 60))
        val best = found.firstOrNull()
            ?: throw ToolInputException("shortcut_not_found", "No app here offers \"$query\".")
        val rivals = found.filter { it.score == best.score && it.info.`package` != best.info.`package` }
        if (rivals.isNotEmpty()) {
            val options = (listOf(best) + rivals).distinctBy { it.info.`package` }.take(3)
            choose?.let { return it(options) }
            throw ToolInputException(
                "shortcut_ambiguous",
                "Which app: ${options.joinToString(" or ") { "${it.appLabel} (${it.label})" }}?",
            )
        }
        return startShortcut(best)
    }

    suspend fun startShortcut(shortcut: FoundShortcut): JSONObject = withContext(Dispatchers.Main.immediate) {
        requireRunnable()
        if (DeepModeManager.isActive(appContext) && DeepModeManager.isBlockedApp(shortcut.info.`package`)) {
            throw ToolInputException("app_blocked", "That app is blocked while deep mode is on.")
        }
        if (!AppActionHelper.startShortcut(appContext, shortcut.info.`package`, shortcut.info.id, shortcut.info.userHandle)) {
            throw ToolInputException("shortcut_unavailable", "${shortcut.appLabel} couldn't open that.")
        }
        JSONObject().put("message", "Opening ${shortcut.appLabel}: ${shortcut.label}.")
    }

    suspend fun findShortcuts(query: String?, app: String?): List<FoundShortcut> = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) {
            throw ToolInputException("shortcuts_unavailable", "App shortcuts need Android 7.1 or newer.")
        }
        if (!runCatching { appContext.isDefaultLauncher() }.getOrDefault(false)) {
            throw ToolInputException("not_default_launcher", "Only the home app can open app shortcuts. Set FTW as your home app.")
        }
        val launcher = appContext.getSystemService(LauncherApps::class.java)
        val pkg = app?.let { resolveAppPackage(it) }
        val flags = LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
            LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
            LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
        val all = launcher.profiles.flatMap { user ->
            runCatching {
                launcher.getShortcuts(
                    LauncherApps.ShortcutQuery().setQueryFlags(flags).apply { if (pkg != null) setPackage(pkg) },
                    user,
                ).orEmpty()
            }.getOrDefault(emptyList())
        }
        all.asSequence()
            .filter { it.isEnabled }
            .mapNotNull { info ->
                val labels = listOfNotNull(info.shortLabel?.toString(), info.longLabel?.toString()).filter { it.isNotBlank() }
                val label = labels.firstOrNull() ?: return@mapNotNull null
                val score = if (query == null) 1 else labels.maxOf { ShortcutMatch.score(query, it) }
                if (score <= 0) return@mapNotNull null
                FoundShortcut(info, label, appLabel(info.`package`), score)
            }
            .distinctBy { "${it.info.`package`}|${it.info.id}|${it.info.userHandle}" }
            .sortedByDescending { it.score }
            .toList()
    }

    private fun kindOf(info: ShortcutInfo): String = when {
        info.isPinned -> "pinned"
        info.isDynamic -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && info.isCached) "conversation" else "dynamic"
        else -> "app"
    }

    // ---- shared ----

    private suspend fun resolvePlace(asked: String) = SavedPlaces.resolve(appContext, asked)

    @Suppress("DEPRECATION")
    private suspend fun geocode(address: String): Pair<Double, Double>? = withContext(Dispatchers.IO) {
        if (!Geocoder.isPresent()) return@withContext null
        runCatching {
            Geocoder(appContext).getFromLocationName(address, 1)?.firstOrNull()?.let { it.latitude to it.longitude }
        }.getOrNull()
    }

    private fun mediaSessionFor(pkg: String?): android.media.session.MediaController? {
        val manager = appContext.getSystemService(MediaSessionManager::class.java) ?: return null
        val sessions = runCatching {
            manager.getActiveSessions(ComponentName(appContext, MoneyLogNotificationListenerService::class.java))
        }.getOrNull().orEmpty()
        // Only real music players: other apps (the Google app) keep idle
        // sessions that accept the call and play nothing.
        val players = playersInstalled().toSet()
        val canSearch = sessions.filter {
            it.packageName in players && (it.playbackState?.actions ?: 0L) and PlaybackState.ACTION_PLAY_FROM_SEARCH != 0L
        }
        return if (pkg != null) canSearch.firstOrNull { it.packageName == pkg } else canSearch.firstOrNull()
    }

    private fun playersInstalled(): List<String> {
        val handlers = appContext.packageManager.queryIntentActivities(AppIntents.playFromSearch("x", null), 0)
            .map { it.activityInfo.packageName }
        return PREFERRED_PLAYERS.filter { it in handlers } + handlers.filter { it !in PREFERRED_PLAYERS }
    }

    private suspend fun resolveAppPackage(name: String): String = withContext(Dispatchers.IO) {
        AppAliasController.ensureLoaded(appContext)
        AppIndex.apps(appContext)
        val scored = AppIndex.snapshot().map { it to AppIndex.matchScore(it, name) }.filter { it.second > 0 }
        val best = scored.maxByOrNull { it.second }
            ?: throw ToolInputException("app_not_found", "Couldn't find an app named $name.")
        best.first.model.appPackage
    }

    private data class Handler(val packageName: String, val label: String)

    private fun resolve(intent: Intent): Handler? {
        val info = appContext.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) ?: return null
        val pkg = info.activityInfo.packageName
        // The chooser ("android") is fine for share and web search.
        return Handler(pkg, if (pkg == "android") "your apps" else appLabel(pkg))
    }

    private suspend fun launchFirst(intents: List<Intent>, missing: String): Handler {
        for (intent in intents) {
            val handler = resolve(intent) ?: continue
            launch(intent, missing)
            return handler
        }
        throw ToolInputException("app_not_found", missing)
    }

    private suspend fun launch(intent: Intent, failure: String) = withContext(Dispatchers.Main.immediate) {
        requireRunnable()
        val target = intent.`package` ?: resolve(intent)?.packageName
        if (target != null && DeepModeManager.isActive(appContext) && DeepModeManager.isBlockedApp(target)) {
            throw ToolInputException("app_blocked", "That app is blocked while deep mode is on.")
        }
        try {
            appContext.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            throw ToolInputException("app_not_found", failure)
        } catch (_: SecurityException) {
            throw ToolInputException("app_unavailable", failure)
        }
    }

    private fun requireRunnable() {
        if (!canRun()) throw ToolInputException("assistant_closed", "Assistant closed. Nothing was opened.")
    }

    private fun channelAvailable(channel: AppIntents.MessageChannel) = when (channel) {
        AppIntents.MessageChannel.WHATSAPP -> isInstalled(AppIntents.WHATSAPP) || isInstalled(AppIntents.WHATSAPP_BUSINESS)
        AppIntents.MessageChannel.TELEGRAM -> isInstalled(AppIntents.TELEGRAM)
        AppIntents.MessageChannel.SMS -> true
    }

    private fun isInstalled(pkg: String) = runCatching {
        appContext.packageManager.getApplicationInfo(pkg, 0).enabled
    }.getOrDefault(false)

    private fun appLabel(pkg: String): String = runCatching {
        val pm = appContext.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun rideLabel(pkg: String) = if (pkg == AppIntents.OLA) "Ola" else "Uber"

    private fun message(text: String, handler: Handler) = JSONObject().put("message", text).put("app", handler.label)

    companion object {
        const val NAVIGATE = "navigate"
        const val BOOK_RIDE = "book_ride"
        const val PLAY_MEDIA = "play_media"
        const val OPEN_WEB_SEARCH = "open_web_search"
        const val OPEN_URL = "open_url"
        const val COMPOSE_EMAIL = "compose_email"
        const val SHARE_TEXT = "share_text"
        const val PAY_UPI = "pay_upi"
        const val DRAFT_MESSAGE = "draft_message"
        const val LIST_APP_SHORTCUTS = "list_app_shortcuts"
        const val OPEN_SHORTCUT = "open_shortcut"

        private val RIDE_APPS = listOf(AppIntents.UBER, AppIntents.OLA)
        private val PREFERRED_PLAYERS = listOf(
            "com.spotify.music",
            "com.google.android.apps.youtube.music",
            "com.jio.media.jiobeats",
            "com.gaana",
            "com.amazon.mp3",
        )

        /** Tools that open another app; the assistant treats them as its one action. */
        val OPENING_TOOLS = setOf(
            NAVIGATE, BOOK_RIDE, PLAY_MEDIA, OPEN_WEB_SEARCH, OPEN_URL, COMPOSE_EMAIL,
            SHARE_TEXT, PAY_UPI, DRAFT_MESSAGE, OPEN_SHORTCUT,
        )

        val specs: List<ChatGptToolSpec> = listOf(
            ToolSpecs.spec(
                NAVIGATE,
                "Open turn-by-turn directions in the maps app. 'home', 'office' and 'work' use the user's saved address when there is one.",
                "destination" to ToolSpecs.string("Place name or address, as the user said it.", 160),
                "mode" to ToolSpecs.nullableEnum("Travel mode, or null for driving.", listOf("drive", "walk", "bike", "two_wheeler")),
            ),
            ToolSpecs.spec(
                BOOK_RIDE,
                "Open Uber or Ola with the drop already set. Never books: the user confirms the ride and price in the app.",
                "drop" to ToolSpecs.string("Drop place name or address.", 160),
                "app" to ToolSpecs.nullableEnum("uber or ola only if the user named one; otherwise null.", listOf("uber", "ola")),
            ),
            ToolSpecs.spec(
                PLAY_MEDIA,
                "Start playing a song, artist, album, playlist or podcast by name in a music app. Use control_media for play, pause, next and previous of what is already playing.",
                "query" to ToolSpecs.string("What to play, as the user said it.", 160),
                "app" to ToolSpecs.nullableString("App name such as Spotify if the user named one; otherwise null.", 60),
            ),
            ToolSpecs.spec(
                OPEN_WEB_SEARCH,
                "Open a web search for the query in the user's browser or search app.",
                "query" to ToolSpecs.string("Search words.", 200),
            ),
            ToolSpecs.spec(
                OPEN_URL,
                "Open an http or https link in the browser. Requires user approval in chat.",
                "url" to ToolSpecs.string("Full http or https URL.", 2000),
                approval = ToolApprovalPolicy.REQUIRE_USER_APPROVAL,
            ),
            ToolSpecs.spec(
                COMPOSE_EMAIL,
                "Open the email app with a drafted email. The user sends it. Requires user approval in chat.",
                "to" to ToolSpecs.nullableString("Recipient email address, or null.", 200),
                "subject" to ToolSpecs.nullableString("Subject, or null.", 200),
                "body" to ToolSpecs.nullableString("Body text, or null.", 4000),
                approval = ToolApprovalPolicy.REQUIRE_USER_APPROVAL,
            ),
            ToolSpecs.spec(
                SHARE_TEXT,
                "Open the share sheet with text so the user picks an app. Requires user approval in chat.",
                "text" to ToolSpecs.string("Text to share.", 4000),
                approval = ToolApprovalPolicy.REQUIRE_USER_APPROVAL,
            ),
            ToolSpecs.spec(
                PAY_UPI,
                "Open the user's UPI app with a payment filled in. Nothing is paid until the user enters their UPI PIN there. Requires user approval in chat.",
                "upi_id" to ToolSpecs.string("Payee UPI ID such as name@bank.", 120),
                "payee" to ToolSpecs.nullableString("Payee name, or null.", 80),
                "amount" to ToolSpecs.nullableNumber("Amount in rupees, or null to let the user type it."),
                "note" to ToolSpecs.nullableString("Payment note, or null.", 80),
                approval = ToolApprovalPolicy.REQUIRE_USER_APPROVAL,
            ),
            ToolSpecs.spec(
                DRAFT_MESSAGE,
                "Open a chat with a saved contact with the message typed in, in WhatsApp, SMS or Telegram. Never sends: the user taps send. Write the text as the user would, short and natural. Requires user approval in chat.",
                "contact" to ToolSpecs.string("Contact name as the user said it. Never a guessed number.", 80),
                "text" to ToolSpecs.string("The message to type in.", 1000),
                "channel" to ToolSpecs.nullableEnum("whatsapp, sms or telegram if the user said; otherwise null.", listOf("whatsapp", "sms", "telegram")),
                approval = ToolApprovalPolicy.REQUIRE_USER_APPROVAL,
            ),
            ToolSpecs.spec(
                LIST_APP_SHORTCUTS,
                "List the shortcuts installed apps offer, such as New note, Scan document or a chat with one person. Only works while FTW is the home app.",
                "query" to ToolSpecs.nullableString("Words to match, or null for all.", 80),
                "app" to ToolSpecs.nullableString("App name to limit to, or null.", 60),
                "limit" to ToolSpecs.nullableInteger("Maximum rows, or null for 15.", 1, 30),
            ),
            ToolSpecs.spec(
                OPEN_SHORTCUT,
                "Open an app's own shortcut by what it does, such as 'new checklist' in Keep or 'Mom' in WhatsApp. FTW matches it locally; if two apps fit it says which.",
                "query" to ToolSpecs.string("What the shortcut does or who it opens a chat with.", 80),
                "app" to ToolSpecs.nullableString("App name if the user named one; otherwise null.", 60),
            ),
        )

        val names: Set<String> = specs.map { it.name }.toSet()

        init {
            // Opening an app with details filled in changes nothing by itself;
            // anything that sends, pays or shares is confirmed first.
            specs.forEach { spec ->
                val risk = if (spec.approvalPolicy == ToolApprovalPolicy.AUTOMATIC) AiRisk.READ else AiRisk.CONFIRM
                val scopes = if (spec.name == DRAFT_MESSAGE) setOf(AiScope.CONTACTS) else emptySet()
                AiTools.register(spec.name, AiToolInfo(risk, scopes))
            }
        }

        /** One line for the chat approval card, so the user sees exactly what opens. */
        fun approvalSummary(name: String, args: JSONObject): String? = when (name) {
            DRAFT_MESSAGE -> {
                val channel = AppIntents.MessageChannel.from(args.optString("channel"))?.label ?: "Message"
                "$channel to ${args.optString("contact")}: \"${args.optString("text").take(160)}\". You tap send."
            }
            OPEN_URL -> "Open ${args.optString("url").take(120)}"
            COMPOSE_EMAIL -> "Draft an email" + args.optString("to").takeIf { it.isNotBlank() && it != "null" }?.let { " to $it" }.orEmpty() + ". You send it."
            SHARE_TEXT -> "Share: \"${args.optString("text").take(120)}\""
            PAY_UPI -> buildString {
                append("Open UPI to pay ")
                append(args.optString("payee").takeIf { it.isNotBlank() && it != "null" } ?: args.optString("upi_id"))
                if (!args.isNull("amount") && args.has("amount")) append(", ₹${args.optDouble("amount")}")
                append(". You enter the PIN.")
            }
            else -> null
        }
    }
}

/** How well a shortcut label fits a request: words in common, whole label best. */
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
