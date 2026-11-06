package com.vkpdeveloper.ftw.ai.screen

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.text.SpannableString
import android.text.style.URLSpan
import android.text.util.Linkify
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextClassifier
import android.view.textclassifier.TextLinks
import androidx.annotation.RequiresApi

/** Something on screen FTW can act on, with the action that does it. */
class ScreenFind(val text: String, val action: String, private val open: (Context) -> Unit) {
    val label get() = "$action: $text"

    fun open(context: Context) = runCatching { open.invoke(context) }.isSuccess
}

/**
 * Pull things out of the screen (N19) on the phone, with no model: dates,
 * phone numbers, addresses, emails and links. Android's text classifier finds
 * them and supplies the matching action (add to calendar, call, map); before
 * Android 9, links, emails and phone numbers come from Linkify.
 *
 * Call off the main thread: the classifier may load a model.
 */
object ScreenFinds {
    private const val MAX = 5
    private const val MIN_PHONE_DIGITS = 8
    private const val CALL = "Call"

    fun find(context: Context, text: String): List<ScreenFind> {
        if (text.isBlank()) return emptyList()
        val classified = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { classify(context, text) }.getOrDefault(emptyList())
        } else emptyList()
        // The classifier can skip a number it can't place; Linkify fills those in.
        return (classified + linkify(text))
            .filter { it.action != CALL || isPhone(it.text) }
            .distinctBy { key(it.text) }
            .take(MAX)
    }

    /** Pin codes, OTPs and amounts look like numbers to a classifier, never like phones. */
    internal fun isPhone(text: String) = text.count(Char::isDigit) >= MIN_PHONE_DIGITS

    private fun key(text: String) = text.filter(Char::isLetterOrDigit).lowercase()

    @RequiresApi(Build.VERSION_CODES.P)
    private fun classify(context: Context, text: String): List<ScreenFind> {
        val classifier = context.getSystemService(TextClassificationManager::class.java)?.textClassifier
            ?: return linkify(text)
        val input = text.take(classifier.maxGenerateLinksTextLength)
        val request = TextLinks.Request.Builder(input)
            .setEntityConfig(TextClassifier.EntityConfig.createWithExplicitEntityList(ENTITIES))
            .build()
        return classifier.generateLinks(request).links.asSequence()
            .filter { link -> (0 until link.entityCount).any { link.getEntity(it) in ENTITIES } }
            .take(MAX * 2)
            .mapNotNull { link ->
                val span = input.substring(link.start, link.end).trim()
                val classification = classifier.classifyText(
                    android.view.textclassifier.TextClassification.Request.Builder(input, link.start, link.end).build(),
                )
                val action = classification.actions.firstOrNull() ?: return@mapNotNull null
                val isPhone = (0 until link.entityCount).any { link.getEntity(it) == TextClassifier.TYPE_PHONE }
                ScreenFind(span, if (isPhone) CALL else action.title.toString()) { ctx -> send(ctx, action.actionIntent) }
            }
            .toList()
    }

    private fun send(context: Context, intent: PendingIntent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            // The classifier made this intent; we're the visible app that lets it start.
            val options = ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            intent.send(context, 0, null, null, null, null, options.toBundle())
        } else {
            intent.send()
        }
    }

    internal fun linkify(text: String): List<ScreenFind> {
        val spannable = SpannableString(text)
        Linkify.addLinks(spannable, Linkify.WEB_URLS or Linkify.EMAIL_ADDRESSES or Linkify.PHONE_NUMBERS)
        return spannable.getSpans(0, spannable.length, URLSpan::class.java)
            .sortedBy(spannable::getSpanStart)
            .map { span ->
                val shown = spannable.substring(spannable.getSpanStart(span), spannable.getSpanEnd(span))
                val url = span.url
                val action = when {
                    url.startsWith("tel:") -> CALL
                    url.startsWith("mailto:") -> "Email"
                    else -> "Open"
                }
                ScreenFind(shown, action) { ctx ->
                    val intent = Intent(if (url.startsWith("tel:")) Intent.ACTION_DIAL else Intent.ACTION_VIEW, Uri.parse(url))
                    ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
    }

    private val ENTITIES = listOf(
        TextClassifier.TYPE_DATE_TIME,
        TextClassifier.TYPE_DATE,
        TextClassifier.TYPE_PHONE,
        TextClassifier.TYPE_ADDRESS,
        TextClassifier.TYPE_EMAIL,
        TextClassifier.TYPE_URL,
        TextClassifier.TYPE_FLIGHT_NUMBER,
    )
}
