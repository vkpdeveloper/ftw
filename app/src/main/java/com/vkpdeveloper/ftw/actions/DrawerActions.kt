package com.vkpdeveloper.ftw.actions

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.vkpdeveloper.ftw.assistant.VoiceMatcher
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.helper.AppIndex
import com.vkpdeveloper.ftw.helper.DeepModeManager

/**
 * Drawer rows for typed requests (N61, N44): "navigate to office",
 * "ride to airport", "text ana running late", "play lo-fi on spotify".
 * Each row opens the right app with the details filled in; the user does
 * the last tap there.
 */
object DrawerActions {

    fun rows(context: Context, query: String, contacts: List<SearchResult.Contact>): List<SearchResult.AppAction> {
        val request = DrawerActionGrammar.parse(query) ?: return emptyList()
        val rows = when (request) {
            is DrawerActionGrammar.Request.Navigate -> listOfNotNull(
                navigateRow(context, request.place),
                rideRow(context, request.place),
                webRow(context, request.place),
            )
            is DrawerActionGrammar.Request.Ride -> listOfNotNull(
                rideRow(context, request.place),
                navigateRow(context, request.place),
            )
            is DrawerActionGrammar.Request.Message -> messageRows(context, request, contacts)
            is DrawerActionGrammar.Request.Play -> listOfNotNull(playRow(context, request))
            is DrawerActionGrammar.Request.Remind -> listOfNotNull(remindRow(context, request))
        }
        val deepMode = DeepModeManager.isActive(context)
        return rows.filterNot { deepMode && DeepModeManager.isBlockedApp(it.packageName) }
    }

    private fun navigateRow(context: Context, asked: String): SearchResult.AppAction? {
        val place = SavedPlaces.cached(asked)
        val (intent, pkg) = firstResolvable(context, AppIntents.navigate(place.address)) ?: return null
        val detail = if (place.address != place.spoken) " · ${place.address}" else ""
        return action("Navigate to ${place.spoken}", "${label(context, pkg)}$detail", pkg, intent)
    }

    /** Uber first, Ola when Uber isn't there. Coordinates aren't known here, so Uber gets the address. */
    private fun rideRow(context: Context, asked: String): SearchResult.AppAction? {
        val place = SavedPlaces.cached(asked)
        val installed = listOf(AppIntents.UBER, AppIntents.OLA).filter { installed(context, it) }
        val app = installed.firstOrNull() ?: return null
        val intent = AppIntents.ride(app, place.address, null, null) ?: return null
        val subtitle = if (app == AppIntents.UBER) "Uber" else "Ola"
        return action("Ride to ${place.spoken}", subtitle, app, intent)
    }

    private fun webRow(context: Context, query: String): SearchResult.AppAction? {
        val (intent, pkg) = firstResolvable(context, AppIntents.webSearch(query)) ?: return null
        return action("Search the web", "In your browser", pkg, intent)
    }

    private fun messageRows(
        context: Context,
        request: DrawerActionGrammar.Request.Message,
        contacts: List<SearchResult.Contact>,
    ): List<SearchResult.AppAction> {
        val contact = bestContact(request.name, contacts) ?: return emptyList()
        val first = contact.name.substringBefore(' ')
        val channels = request.channel?.let { listOf(it) }
            ?: listOf(AppIntents.MessageChannel.WHATSAPP, AppIntents.MessageChannel.SMS)
        return channels.mapNotNull { channel ->
            val whatsApp = channel == AppIntents.MessageChannel.WHATSAPP
            val pkg = when {
                !whatsApp -> null
                installed(context, AppIntents.WHATSAPP) -> AppIntents.WHATSAPP
                installed(context, AppIntents.WHATSAPP_BUSINESS) -> AppIntents.WHATSAPP_BUSINESS
                else -> return@mapNotNull null
            }
            val intent = AppIntents.message(channel, contact.phoneNumber, request.text) ?: return@mapNotNull null
            if (pkg != null) intent.setPackage(pkg)
            val handler = pkg ?: resolve(context, intent) ?: return@mapNotNull null
            if (whatsApp) action("WhatsApp $first", request.text, handler, intent)
            else action("Message $first", "SMS · ${request.text}", handler, intent)
        }
    }

    /** Same bar as call_contact: a clear, single best match or nothing. */
    internal fun bestContact(name: String, contacts: List<SearchResult.Contact>): SearchResult.Contact? {
        val scored = contacts.map { it to VoiceMatcher.score(name, it.name) }.filter { it.second > 50 }
        val top = scored.maxOfOrNull { it.second } ?: return null
        val best = scored.filter { it.second == top }.distinctBy { it.first.name }
        return best.singleOrNull()?.first
    }

    private fun playRow(context: Context, request: DrawerActionGrammar.Request.Play): SearchResult.AppAction? {
        val players = context.packageManager.queryIntentActivities(AppIntents.playFromSearch("x", null), 0)
            .map { it.activityInfo.packageName }
            .distinct()
        if (players.isEmpty()) return null
        val pkg = request.app?.let { app ->
            AppIndex.snapshot()
                .filter { it.model.appPackage in players }
                .maxByOrNull { AppIndex.matchScore(it, app) }
                ?.takeIf { AppIndex.matchScore(it, app) > 0 }
                ?.model?.appPackage ?: return null
        } ?: players.first()
        return action("Play ${request.query}", label(context, pkg), pkg, AppIntents.playFromSearch(request.query, pkg))
    }

    /** A time read the same way as typed tasks, or a place saved on a profile. */
    private fun remindRow(context: Context, request: DrawerActionGrammar.Request.Remind): SearchResult.AppAction? {
        val args = ReminderTools.drawerArgs(context, request) ?: return null
        val subtitle = args.optString("label")
        args.remove("label")
        return action(
            "Remind me: ${args.getString("text")}",
            subtitle,
            context.packageName,
            Intent(ReminderTools.ACTION_DRAWER).setPackage(context.packageName).putExtra(ReminderTools.EXTRA_ARGS, args.toString()),
        )
    }

    private fun action(title: String, subtitle: String, pkg: String, intent: Intent) =
        SearchResult.AppAction(title, subtitle, pkg, intent, SearchResult.AppAction.Source.DEEPLINK)

    private fun firstResolvable(context: Context, intents: List<Intent>): Pair<Intent, String>? =
        intents.firstNotNullOfOrNull { intent -> resolve(context, intent)?.let { intent to it } }

    private fun resolve(context: Context, intent: Intent): String? =
        context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName

    private fun installed(context: Context, pkg: String) = runCatching {
        context.packageManager.getApplicationInfo(pkg, 0).enabled
    }.getOrDefault(false)

    private fun label(context: Context, pkg: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault("Maps")
}
