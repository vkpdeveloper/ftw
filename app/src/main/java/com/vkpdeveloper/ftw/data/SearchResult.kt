package com.vkpdeveloper.ftw.data

import android.graphics.drawable.Drawable

sealed class SearchResult {
    abstract val label: String

    data class App(
        val appLabel: String,
        val appPackage: String,
        val activityClassName: String?,
        val icon: Drawable?,
        val user: android.os.UserHandle
    ) : SearchResult() {
        override val label: String = appLabel
    }

    data class Link(
        val link: com.vkpdeveloper.ftw.links.SavedLink,
    ) : SearchResult() {
        override val label: String = link.name
    }

    /** A shortcut pinned to FTW, listed like an app. */
    data class Shortcut(
        val shortcut: com.vkpdeveloper.ftw.shortcuts.PinnedShortcut,
    ) : SearchResult() {
        override val label: String = shortcut.label
    }

    /** The query is a URL that isn't saved yet: offer to save it. */
    data class SaveLink(
        val url: String,
    ) : SearchResult() {
        override val label: String = "Save as link"
    }

    data class Contact(
        val name: String,
        val phoneNumber: String,
        val photoUri: String?,
        /** "mobile", "work" or a custom label; the assistant shows it before a call. */
        val phoneType: String? = null,
    ) : SearchResult() {
        override val label: String = name
    }

    data class Settings(
        val settingsLabel: String,
        val intent: android.content.Intent,
        val place: String? = null,
    ) : SearchResult() {
        override val label: String = settingsLabel
    }

    data class Calculator(
        val expression: String,
        val result: String
    ) : SearchResult() {
        override val label: String = "$expression = $result"
    }

    data class Currency(
        val fromAmount: Double,
        val fromCurrency: String,
        val toCurrency: String,
        val result: String
    ) : SearchResult() {
        override val label: String = "${formatAmount(fromAmount)} $fromCurrency = $result ${toCurrency.uppercase()}"

        companion object {
            private fun formatAmount(amount: Double): String =
                if (amount == amount.toLong().toDouble()) amount.toLong().toString()
                else String.format("%.2f", amount)
        }
    }

    data class TimeZone(
        val inputTime: String,
        val fromTz: String,
        val toTz: String,
        val result: String,
        val isFromLocal: Boolean
    ) : SearchResult() {
        override val label: String = "$inputTime $fromTz → $result $toTz"
    }

    /**
     * Date math: "in 3 weeks", "next friday", "3 weeks from monday".
     * Treated as a deterministic answer (pinned, suppresses apps).
     */
    data class DateMath(
        val expression: String,
        val result: String,
        val hint: String
    ) : SearchResult() {
        override val label: String = "$expression → $result"
    }

    /**
     * Action that toggles or invokes a system surface — torch, lock, screenshot,
     * notification shade, quick settings, DND, Wi-Fi panel, etc.
     */
    data class SystemCommand(
        val id: String,
        val title: String,
        val subtitle: String,
        val keywords: List<String> = emptyList()
    ) : SearchResult() {
        override val label: String = title
    }

    /**
     * Per-app shortcut or curated deeplink. The intent is launched on click.
     * `subtitle` may show the parent app label or argument context.
     */
    data class AppAction(
        val title: String,
        val subtitle: String,
        val packageName: String,
        val intent: android.content.Intent,
        val source: Source
    ) : SearchResult() {
        override val label: String = title

        enum class Source { SHORTCUT, DEEPLINK }
    }

    /** Smart entry that switches the drawer into clipboard-history mode. */
    data class ClipboardHistory(
        val count: Int,
    ) : SearchResult() {
        override val label: String = "Clipboard history"
    }

    /** Back row pinned at the top while in clipboard-history mode. */
    object ClipboardBack : SearchResult() {
        override val label: String = "← Apps"
    }

    /** One clipboard history entry. */
    data class ClipboardItem(
        val id: Long,
        val text: String,
        val timestamp: Long,
        /** File name in ClipImages for an image, null for text. */
        val image: String? = null,
    ) : SearchResult() {
        override val label: String = text
    }

    /** Opens a clean AI conversation. */
    object ChatGptNewChat : SearchResult() {
        override val label: String = "New Chat"
    }

    /** Opens the AI conversation history. */
    object ChatGptHistory : SearchResult() {
        override val label: String = "History"
    }

    /** Smart entry that switches the drawer into subscriptions mode. */
    data class SubscriptionsList(
        val count: Int,
    ) : SearchResult() {
        override val label: String = "Subscriptions"
    }

    /** Back row pinned at the top while in subscriptions mode. */
    object SubscriptionsBack : SearchResult() {
        override val label: String = "← Apps"
    }

    /** One subscription entry shown in subscriptions mode. */
    data class SubscriptionItem(
        val name: String,
        val amount: Double,
        val nextDue: String,
    ) : SearchResult() {
        override val label: String = name
    }

    /**
     * Universal "log anything" capture. Tap to confirm; writes a timestamped
     * line to `<root>/logs/<kind>/YYYY-Www.jsonl`.
     */
    data class QuickLog(
        val kind: String,
        val value: Double?,
        val note: String?,
        val preview: String,
        val exercise: String? = null,
    ) : SearchResult() {
        override val label: String = preview
    }

    /**
     * Tappable exercise suggestion shown while typing a workout. Clicking it
     * replaces the query with [newQuery] (which ends in a space) so the user
     * can keep typing weight/details.
     */
    data class WorkoutSuggestion(
        val exercise: String,
        val newQuery: String,
    ) : SearchResult() {
        override val label: String = exercise
    }

    /**
     * The query parsed to a dialable phone number — offer to place a call.
     * [e164] is the canonical dial string; [display] is the pretty, country
     * formatted number shown in the row subtitle.
     */
    data class PhoneCall(
        val e164: String,
        val display: String,
    ) : SearchResult() {
        override val label: String = "Call"
    }

    /**
     * The query parsed to a dialable phone number — offer to open it in
     * WhatsApp (via an app chooser so WhatsApp / WhatsApp Business both show).
     */
    data class WhatsApp(
        val e164: String,
        val display: String,
    ) : SearchResult() {
        override val label: String = "WhatsApp"
    }

    /**
     * Ask Ponshi. With an empty [prompt] it is the fixed first row of the
     * empty search, opening a new chat; otherwise it sends the query and sits
     * below every other result.
     */
    data class AskAi(
        val prompt: String,
    ) : SearchResult() {
        override val label: String = "Ask Ponshi"
    }
}
