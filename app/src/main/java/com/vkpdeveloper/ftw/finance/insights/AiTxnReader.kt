package com.vkpdeveloper.ftw.finance.insights

import android.content.Context
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ai.AiTier
import com.vkpdeveloper.ftw.briefs.LifeAi
import com.vkpdeveloper.ftw.finance.DebitParts
import com.vkpdeveloper.ftw.finance.MerchantNames
import com.vkpdeveloper.ftw.finance.PendingMoneyTransaction
import com.vkpdeveloper.ftw.finance.SmsTransactionParser
import java.util.Locale
import org.json.JSONObject

/**
 * N84 fallback: a bank message the rules couldn't read goes to the model,
 * which may only answer strict JSON. Code checks every field against the
 * message itself (the amount must appear in it), so a wrong answer is
 * dropped, never saved. Only with AI allowed to use money.
 */
object AiTxnReader {
    private val MONEY = Regex("""(?:rs\.?|inr|₹)\s*[\d,]+""", RegexOption.IGNORE_CASE)
    private val MOVED = Regex("""\b(debit|debited|dr|spent|paid|sent|withdrawn|purchase|txn|transaction)\b""", RegexOption.IGNORE_CASE)
    private val CODE = Regex("""\b(otp|one time password|verification code)\b""", RegexOption.IGNORE_CASE)

    private const val INSTRUCTIONS =
        "Read one bank text message. Reply with JSON only, no other words: " +
            "{\"direction\":\"debit\"|\"credit\"|\"none\",\"amount\":number,\"merchant\":string,\"account_tail\":string,\"bank\":string}. " +
            "direction is debit only when money already left the account. merchant is the shop or person paid, short. " +
            "account_tail is the last 3 or 4 digits of the account or card, or empty."

    fun looksLikeMoney(body: String): Boolean = MONEY.containsMatchIn(body) && MOVED.containsMatchIn(body) && !CODE.containsMatchIn(body)

    suspend fun read(context: Context, body: String, receivedAt: Long): PendingMoneyTransaction? {
        if (!looksLikeMoney(body) || !AiGate.allows(context, AiScope.MONEY)) return null
        val answer = LifeAi.text(context, "txn", INSTRUCTIONS, body, AiSurface.BACKGROUND, AiTier.QUICK, timeoutMs = 8_000L)
            ?: return null
        val parts = validate(answer, body) ?: return null
        return SmsTransactionParser.fromParts(parts, body, receivedAt)
    }

    /** The model's answer, only if it is a debit whose amount and account appear in [body]. */
    fun validate(answer: String, body: String): DebitParts? {
        val json = runCatching { JSONObject(answer.substring(answer.indexOf('{'), answer.lastIndexOf('}') + 1)) }.getOrNull() ?: return null
        if (json.optString("direction") != "debit") return null
        val amount = json.optDouble("amount", Double.NaN).takeIf { it.isFinite() && it > 0 && it < 10_000_000 } ?: return null
        val digits = body.replace(",", "")
        val whole = if (amount % 1.0 == 0.0) amount.toLong().toString() else null
        val shown = listOfNotNull(whole, String.format(Locale.US, "%.2f", amount), String.format(Locale.US, "%.1f", amount))
        if (shown.none { Regex("""(?<![\d.])${Regex.escape(it)}(?![\d])""").containsMatchIn(digits) }) return null
        val tail = json.optString("account_tail").filter(Char::isDigit).takeIf { it.length in 3..4 && body.contains(it) }.orEmpty()
        val merchant = json.optString("merchant").trim().take(40).let { if (it.isBlank()) "" else MerchantNames.clean(it) }
        val bank = json.optString("bank").trim().take(20).uppercase(Locale.US).ifBlank { "BANK" }
        return DebitParts(amount, bank, tail, merchant, reference = "")
    }
}
