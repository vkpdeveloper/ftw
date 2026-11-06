package com.vkpdeveloper.ftw.offers

import org.json.JSONArray
import org.json.JSONObject

/** The parts of a notification the offers filter looks at. */
data class OfferNotice(
    val pkg: String,
    val channelId: String?,
    val category: String?,
    val title: String,
    val text: String,
)

/** How an app got onto the phone, as far as the offers filter cares. */
enum class AppKind { USER, UPDATED_SYSTEM, SYSTEM, UNKNOWN }

/**
 * One thing the user taught from the Today list. [channelId] set means the
 * whole channel; otherwise [titlePattern] names one kind of notification.
 */
data class OfferCorrection(
    val pkg: String,
    val hold: Boolean,
    val channelId: String? = null,
    val titlePattern: String? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("package", pkg)
        .put("hold", hold)
        .apply {
            channelId?.let { put("channel", it) }
            titlePattern?.let { put("title", it) }
        }

    companion object {
        fun fromJson(json: JSONObject): OfferCorrection? {
            val pkg = json.optString("package").trim()
            val channel = json.optString("channel").takeIf { it.isNotBlank() }
            val title = json.optString("title").takeIf { it.isNotBlank() }
            if (pkg.isBlank() || (channel == null && title == null)) return null
            return OfferCorrection(pkg, json.optBoolean("hold", false), channel, title)
        }

        fun listToJson(list: List<OfferCorrection>): JSONArray = JSONArray().apply { list.forEach { put(it.toJson()) } }

        fun listFromJson(array: JSONArray?): List<OfferCorrection> {
            if (array == null) return emptyList()
            return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let(::fromJson) }
        }
    }
}

/**
 * Decides whether a notification is an ad. Runs on the phone only, with
 * plain word lists, so every decision can be explained.
 *
 * Order, first match wins:
 * 1. The user's correction for this kind of notification (app + title pattern).
 * 2. Order, delivery, payment, OTP, refund and tracking words: always shown.
 * 3. The user's correction for the whole channel.
 * 4. Promo category, a promo-looking channel id, or sale words: held.
 * 5. Anything else: shown.
 *
 * Channel corrections sit below the order words so holding a channel that
 * also carries order updates never hides those updates.
 */
object OfferClassifier {

    /** Calls, chats, alarms and the like are never held, whatever they say. */
    private val UNTOUCHED_CATEGORIES = setOf(
        "call", "msg", "email", "alarm", "event", "reminder", "navigation", "transport",
        "service", "progress", "sys", "err", "stopwatch", "missed_call", "location_sharing", "status",
    )

    private val PROMO_CATEGORIES = setOf("promo", "recommendation")

    private val PROMO_CHANNEL = Regex(
        "promo|offer|marketing|deal|recommend|campaign|discount|coupon|newsletter|advert|sale",
        RegexOption.IGNORE_CASE,
    )

    private val PROMO_TEXT = Regex(
        listOf(
            "\\d+\\s?% off", "% cashback", "\\bsale\\b", "\\boffers?\\b", "\\bcoupons?\\b", "\\bcashback\\b",
            "\\bdeals?\\b", "\\bflat (₹|rs\\.?|inr|\\$)", "ends? soon", "ending soon", "\\bdiscounts?\\b",
            "free delivery", "use code", "promo code", "limited time", "last chance", "\\bhurry\\b",
            "buy 1 get 1", "\\bbogo\\b", "lowest price", "price drop", "save up to", "\\bup ?to \\d+\\s?%",
            "just for you", "don'?t miss",
        ).joinToString("|"),
        RegexOption.IGNORE_CASE,
    )

    private val ALWAYS_SHOW = Regex(
        listOf(
            "your order", "\\border (#|no\\b|id\\b|number)", "\\border (placed|confirmed|is|has|was)\\b", "\\bdelivered\\b",
            "out for delivery", "on the way", "\\barriving\\b", "has arrived", "\\bshipped\\b", "\\bdispatched\\b",
            "picked up", "\\botp\\b", "one time password", "verification code", "\\bpayments?\\b", "\\bpaid\\b",
            "\\brefund(ed)?\\b", "\\btrack(ing)?\\b", "\\binvoice\\b", "\\breceipt\\b", "booking confirmed",
        ).joinToString("|"),
        RegexOption.IGNORE_CASE,
    )

    /** The OS itself, always left alone whatever its flags say. */
    private val NEVER_PACKAGES = setOf("android", "com.android.systemui")

    /**
     * Apps whose notifications may be held: anything installed by the user,
     * plus preinstalled apps updated from the store (Amazon, Flipkart and the
     * like often ship that way). Never the OS, FTW, or the phone and SMS
     * apps, passed in [never]. An app that can't be looked up is left alone.
     */
    fun appEligible(pkg: String, kind: AppKind, never: Set<String>): Boolean =
        pkg !in NEVER_PACKAGES && pkg !in never && (kind == AppKind.USER || kind == AppKind.UPDATED_SYSTEM)

    /** False for notifications the filter must leave alone entirely. */
    fun eligible(category: String?, fromPerson: Boolean): Boolean =
        !fromPerson && category !in UNTOUCHED_CATEGORIES

    fun shouldHold(notice: OfferNotice, corrections: List<OfferCorrection>): Boolean = decide(notice, corrections) ?: false

    /** True to hold, false to show, null when no rule matched (step 5: shown, but unsure). */
    fun decide(notice: OfferNotice, corrections: List<OfferCorrection>): Boolean? {
        val mine = corrections.filter { it.pkg == notice.pkg }
        val pattern = titlePattern(notice)
        mine.firstOrNull { it.titlePattern != null && it.titlePattern == pattern }?.let { return it.hold }

        val words = "${notice.title}\n${notice.text}"
        if (ALWAYS_SHOW.containsMatchIn(words)) return false

        val channel = notice.channelId
        if (!channel.isNullOrBlank()) {
            mine.firstOrNull { it.titlePattern == null && it.channelId == channel }?.let { return it.hold }
        }

        val promo = notice.category in PROMO_CATEGORIES ||
            (!channel.isNullOrBlank() && PROMO_CHANNEL.containsMatchIn(channel)) ||
            PROMO_TEXT.containsMatchIn(words)
        return if (promo) true else null
    }

    const val AI_INSTRUCTIONS =
        "You sort phone notifications. An ad is a promotion, sale, offer, recommendation or nudge to buy or open the app. " +
            "Orders, payments, deliveries, codes, messages and account alerts are not ads. Answer with one word: ad or not."

    /**
     * The question for the on-device model when the rules are unsure (N39).
     * The person's corrections become examples, so it learns their taste.
     */
    fun aiPrompt(notice: OfferNotice, appLabel: String, corrections: List<OfferCorrection>): String = buildString {
        val examples = corrections.filter { it.titlePattern != null }.takeLast(MAX_EXAMPLES)
        if (examples.isNotEmpty()) {
            append("Examples from this person:\n")
            examples.forEach { append("- \"${it.titlePattern}\": ${if (it.hold) "ad" else "not"}\n") }
            append('\n')
        }
        append("App: $appLabel\nTitle: ${notice.title.take(120)}\nText: ${notice.text.take(400)}")
    }

    /** "ad" -> true, "not" -> false, anything else -> null (leave it shown). */
    fun aiVerdict(answer: String?): Boolean? {
        val word = answer.orEmpty().trim().lowercase().trimStart('*', '"').substringBefore('\n')
        return when {
            word.startsWith("not") || word.startsWith("no") -> false
            word.startsWith("ad") || word.startsWith("yes") -> true
            else -> null
        }
    }

    private const val MAX_EXAMPLES = 8

    /**
     * The correction to save when the user flips [notice] to [hold]. Holding
     * teaches the whole channel (order words still show); showing teaches
     * only this title, so one wanted offer doesn't let the rest through. A
     * title with order words is taught on its own, since a channel
     * correction can't beat those words.
     */
    fun correctionFor(notice: OfferNotice, hold: Boolean): OfferCorrection {
        val channel = notice.channelId?.takeIf { it.isNotBlank() && it !in GENERIC_CHANNELS }
        val orderWords = ALWAYS_SHOW.containsMatchIn("${notice.title}\n${notice.text}")
        return if (hold && channel != null && !orderWords) {
            OfferCorrection(notice.pkg, hold = true, channelId = channel)
        } else {
            OfferCorrection(notice.pkg, hold = hold, titlePattern = titlePattern(notice))
        }
    }

    /** Adds [correction], replacing an older one with the same key. */
    fun withCorrection(list: List<OfferCorrection>, correction: OfferCorrection): List<OfferCorrection> =
        list.filterNot {
            it.pkg == correction.pkg && it.channelId == correction.channelId && it.titlePattern == correction.titlePattern
        } + correction

    /**
     * A title with its numbers and punctuation taken out, so "Order #4821 is
     * on the way" and "Order #9310 is on the way" are the same kind.
     */
    fun titlePattern(notice: OfferNotice): String {
        val source = notice.title.ifBlank { notice.text.take(60) }
        return source.lowercase()
            .replace(Regex("\\d+([.,]\\d+)*"), "#")
            .replace(Regex("[^\\p{L}#\\s]"), " ")
            .replace(Regex("#+"), "#")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /** Channels too broad to stand for one kind of notification. */
    private val GENERIC_CHANNELS = setOf(
        "miscellaneous", "default", "general", "fcm_fallback_notification_channel", "notifications",
    )
}
