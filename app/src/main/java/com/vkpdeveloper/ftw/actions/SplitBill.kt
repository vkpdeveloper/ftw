package com.vkpdeveloper.ftw.actions

import android.content.Context
import android.content.Intent
import com.vkpdeveloper.ftw.data.SearchResult
import com.vkpdeveloper.ftw.finance.CurrencyController

/**
 * N86: "split 2400 rahul ana" in the drawer. Plain math, the user counted in:
 * one row per named contact that opens a text asking for their share, and
 * one row that shares the whole split. Nothing is sent without the last tap.
 */
object SplitBill {
    data class Split(val total: Double, val names: List<String>) {
        val people: Int get() = names.size + 1
        val share: Double get() = Math.round(total / people * 100) / 100.0
    }

    private val PATTERN = Regex(
        """^split\s+(?:₹|rs\.?\s*|inr\s*)?(\d[\d,]*(?:\.\d{1,2})?)\s+(?:with\s+|between\s+|among\s+)?(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val FILLER = setOf("and", "me", "i", "myself", "with", "&")

    fun parse(query: String): Split? {
        val match = PATTERN.find(query.trim()) ?: return null
        val total = match.groupValues[1].replace(",", "").toDoubleOrNull()?.takeIf { it > 0 } ?: return null
        val names = match.groupValues[2].split(Regex("""[\s,&]+"""))
            .filter { it.isNotBlank() && it.lowercase() !in FILLER && it.none(Char::isDigit) }
            .map { it.replaceFirstChar(Char::uppercase) }
            .distinctBy { it.lowercase() }
        if (names.isEmpty() || names.size > 10) return null
        return Split(total, names)
    }

    fun ask(split: Split): String =
        "Your share of ${money(split.total)} is ${money(split.share)} (split ${split.people} ways)."

    fun summary(split: Split): String =
        "${money(split.total)} split ${split.people} ways: ${money(split.share)} each (me, ${split.names.joinToString(", ")})."

    fun rows(context: Context, query: String, contacts: List<SearchResult.Contact>): List<SearchResult.AppAction> {
        val split = parse(query) ?: return emptyList()
        val asks = split.names.mapNotNull { name ->
            val contact = DrawerActions.bestContact(name, contacts) ?: return@mapNotNull null
            val intent = AppIntents.message(AppIntents.MessageChannel.SMS, contact.phoneNumber, ask(split))
                ?: return@mapNotNull null
            val handler = context.packageManager.resolveActivity(intent, 0)?.activityInfo?.packageName
                ?: return@mapNotNull null
            SearchResult.AppAction(
                "Ask ${contact.name.substringBefore(' ')} for ${money(split.share)}",
                "SMS · ${money(split.total)} split ${split.people} ways",
                handler,
                intent,
                SearchResult.AppAction.Source.DEEPLINK,
            )
        }
        val share = Intent.createChooser(
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, summary(split)),
            null,
        )
        return asks + SearchResult.AppAction(
            "Split ${money(split.total)}: ${money(split.share)} each",
            "Share the split",
            context.packageName,
            share,
            SearchResult.AppAction.Source.DEEPLINK,
        )
    }

    private fun money(amount: Double) = CurrencyController.format(amount, if (amount % 1.0 == 0.0) 0 else 2)
}
