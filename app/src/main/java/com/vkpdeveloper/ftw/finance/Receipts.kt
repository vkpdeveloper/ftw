package com.vkpdeveloper.ftw.finance

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.vkpdeveloper.ftw.ai.AiGate
import com.vkpdeveloper.ftw.ai.AiScope
import com.vkpdeveloper.ftw.ai.AiSurface
import com.vkpdeveloper.ftw.ai.AiTier
import com.vkpdeveloper.ftw.briefs.LifeAi
import com.vkpdeveloper.ftw.finance.insights.AiTxnReader
import com.vkpdeveloper.ftw.helper.showToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * N87: the total and the shop from a receipt's text. Plain rules first; the
 * model only when they find no total, and its amount must appear on the
 * receipt. The result goes through the usual spend pop-up for a category.
 */
object ReceiptRules {
    private val TOTAL = Regex("""\b(grand\s*total|net\s*(?:amount|payable|total)|amount\s*(?:due|payable|paid)|to\s*pay|total)\b""", RegexOption.IGNORE_CASE)
    private val NOT_TOTAL = Regex("""\b(sub\s*-?\s*total|total\s*(?:qty|quantity|items?|savings?|discount|tax|gst))\b""", RegexOption.IGNORE_CASE)
    private val AMOUNT = Regex("""(?<![\d.])(\d{1,3}(?:,\d{2,3})+|\d+)(?:\.(\d{1,2}))?(?![\d])""")
    private val NOT_MERCHANT = Regex("""\b(tax|invoice|receipt|bill|gst|gstin|cash|memo|date|time|phone|tel|order|table|token)\b""", RegexOption.IGNORE_CASE)

    fun read(text: String): DebitParts? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val amount = total(lines) ?: return null
        return DebitParts(amount, "CASH", "", merchant(lines), reference = "")
    }

    /** The amount on the strongest total line (grand total beats total); the next line when it's alone. */
    fun total(lines: List<String>): Double? {
        val candidates = lines.mapIndexedNotNull { i, line ->
            val match = TOTAL.find(line) ?: return@mapIndexedNotNull null
            if (NOT_TOTAL.containsMatchIn(line)) return@mapIndexedNotNull null
            val after = line.substring(match.range.last + 1)
            val amount = lastAmount(after) ?: lines.getOrNull(i + 1)?.let(::lastAmount) ?: return@mapIndexedNotNull null
            val strength = if (match.value.lowercase().replace(Regex("\\s"), "") == "total") 0 else 1
            Triple(strength, i, amount)
        }
        return candidates.maxWithOrNull(compareBy({ it.first }, { it.second }))?.third
    }

    fun merchant(lines: List<String>): String =
        lines.take(5).firstOrNull { line ->
            line.count(Char::isLetter) >= 3 && line.count(Char::isDigit) < 3 && !NOT_MERCHANT.containsMatchIn(line)
        }?.take(30)?.let(MerchantNames::clean).orEmpty()

    private fun lastAmount(text: String): Double? =
        AMOUNT.findAll(text).lastOrNull()?.let { m ->
            val whole = m.groupValues[1].replace(",", "")
            val paise = m.groupValues[2]
            "$whole${if (paise.isNotEmpty()) ".$paise" else ""}".toDoubleOrNull()
        }?.takeIf { it > 0 && it < 10_000_000 }
}

/**
 * Text recognition reads a receipt's names and prices as separate columns.
 * Pieces whose vertical middles sit within half a line of each other are put
 * back on one row, left to right, so "Grand Total" and "567.00" meet again.
 */
object ReceiptRows {
    data class Piece(val text: String, val left: Int, val top: Int, val bottom: Int) {
        val middle: Int get() = (top + bottom) / 2
        val height: Int get() = bottom - top
    }

    fun join(pieces: List<Piece>): String {
        val rows = mutableListOf<MutableList<Piece>>()
        pieces.sortedBy { it.middle }.forEach { piece ->
            val row = rows.lastOrNull()
            val anchor = row?.first()
            if (anchor != null && kotlin.math.abs(piece.middle - anchor.middle) <= maxOf(anchor.height, piece.height) / 2) {
                row.add(piece)
            } else {
                rows.add(mutableListOf(piece))
            }
        }
        return rows.joinToString("\n") { row -> row.sortedBy { it.left }.joinToString(" ") { it.text } }
    }
}

object Receipts {
    private const val INSTRUCTIONS =
        "This is text read from a shop receipt. Reply with strict JSON only: " +
            """{"direction":"debit","amount":<total paid as a number>,"merchant":"<shop name>","account_tail":"","bank":"CASH"}"""

    suspend fun parts(context: Context, text: String): DebitParts? {
        ReceiptRules.read(text)?.let { return it }
        if (!AiGate.allows(context, AiScope.MONEY)) return null
        val answer = LifeAi.text(context, "receipt", INSTRUCTIONS, text.take(3_000), AiSurface.BACKGROUND, AiTier.QUICK, timeoutMs = 15_000L)
            ?: return null
        return AiTxnReader.validate(answer, text)?.copy(bank = "CASH")
    }

    suspend fun recognize(context: Context, uri: Uri): String? = runCatching {
        val image = InputImage.fromFilePath(context, uri)
        val result = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(image).await()
        ReceiptRows.join(
            result.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                line.boundingBox?.let { ReceiptRows.Piece(line.text, it.left, it.top, it.bottom) }
            },
        )
    }.getOrNull()?.takeIf { it.isNotBlank() }

    fun intent(context: Context): Intent = Intent(context, ReceiptActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/** Picks a receipt photo, reads it on the phone and leaves a spend waiting for its category. */
class ReceiptActivity : ComponentActivity() {
    private val picker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) finish() else read(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
    }

    private fun read(uri: Uri) {
        lifecycleScope.launch {
            val context = applicationContext
            val text = withContext(Dispatchers.IO) { Receipts.recognize(context, uri) }
            val parts = text?.let { Receipts.parts(context, it) }
            if (parts == null) {
                showToast(if (text == null) "Couldn't read that photo" else "Couldn't find a total on that receipt")
            } else {
                val transaction = SmsTransactionParser.fromReceipt(parts, text, System.currentTimeMillis())
                withContext(Dispatchers.IO) { MoneyLogRepository(context).addPending(transaction) }
                startService(Intent(context, MoneyLogOverlayService::class.java))
            }
            finish()
        }
    }
}
