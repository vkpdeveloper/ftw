package com.vkpdeveloper.ftw.finance

import java.security.MessageDigest
import java.util.Locale

object SmsTransactionParser {
    private val axisAmountRegex = Regex("""(?:INR\s*([\d,]+(?:\.\d{1,2})?)\s+debited|Debit(?:ed)?\s+INR\s*([\d,]+(?:\.\d{1,2})?))""", RegexOption.IGNORE_CASE)
    private val axisAccountRegex = Regex("""A/c\s+(?:no\.\s+)?X+(\d{4})""", RegexOption.IGNORE_CASE)
    private val axisDateRegex = Regex("""(\d{2})-(\d{2})-(\d{2})[,\s]+(\d{2}:\d{2}:\d{2})""")
    private val axisUpiRegex = Regex("""UPI/(P2A|P2M)/(\d+)/(.+)""", RegexOption.IGNORE_CASE)
    private val axisRemittanceRegex = Regex("""OUTWARD\s+REM\s+NO\.?\s+(\S+)""", RegexOption.IGNORE_CASE)
    private val axisEmailAmountRegex = Regex("""Amount\s+Debited:\s*INR\s*([\d,]+(?:\.\d{1,2})?)""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val axisEmailAccountRegex = Regex("""Account\s+Number:\s*X+(\d{4})""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val axisEmailDateRegex = Regex("""Date\s+&\s+Time:\s*(\d{2}-\d{2}-\d{2},\s*\d{2}:\d{2}:\d{2})(?:\s*IST)?""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val axisEmailUpiRegex = Regex("""Transaction\s+Info:\s*UPI/(P2A|P2M)/(\d+)/([^\n\r]+)""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    private val hdfcAmountRegex = Regex("""Sent\s+Rs\.?\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val hdfcAccountRegex = Regex("""From\s+HDFC\s+Bank\s+A/C\s+\*(\d{4})""", RegexOption.IGNORE_CASE)
    private val hdfcDateRegex = Regex("""On\s+(\d{2})/(\d{2})/(\d{2})""", RegexOption.IGNORE_CASE)
    private val hdfcMerchantRegex = Regex("""To\s+(.+)""", RegexOption.IGNORE_CASE)
    // Manual spends are parsed on every search keystroke.
    private val manualSpendRegex = Regex("""^(?:spent|spend|s)\s+([\d,]+(?:\.\d{1,2})?)(?:\s+(.+))?$""", RegexOption.IGNORE_CASE)
    private val manualAmountFirstRegex = Regex("""^([\d,]+(?:\.\d{1,2})?)\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val hdfcReferenceRegex = Regex("""Ref\s+(\d+)""", RegexOption.IGNORE_CASE)

    // Any bank's card or account spend: "Spent Rs.1,250.00 On HDFC Bank Card 1234 At SWIGGY",
    // "INR 499.00 spent using ICICI Bank Card XX1234 on 10-Nov-24 on AMAZON.", "debited ... at SWIGGY".
    private val spendWordRegex = Regex("""\b(?:spent|debited|purchase|paid|used for|for using|withdrawn|sent)\b""", RegexOption.IGNORE_CASE)
    private val notSpendRegex = Regex(
        """\b(?:otp|one[ -]time password|verification code|credited to (?:your )?(?:a/?c|acct|account)|received|refund(?:ed)?|revers(?:ed|al)|declined|failed|is due|due (?:on|date|by)|amount due|min(?:imum)?\.? amt|will be debited|to be debited|mandate|requested|request)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val bankNameRegex = Regex(
        """\b(?:(HDFC|ICICI|SBI|Axis|Kotak|IDFC(?: FIRST)?|IndusInd|RBL|BOB|PNB|IDBI|HSBC|AmEx|American Express|OneCard)\b|(Yes|AU|Federal|Canara|Union|Citi|Standard Chartered)\s+Bank\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val sbiSignatureRegex = Regex("""-\s*SBI\b|\bSBI\s*Card\b""", RegexOption.IGNORE_CASE)
    private val currencyAmountRegex = Regex("""(?:Rs\.?|INR|₹)\s?([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val debitedByRegex = Regex("""debited (?:by|for|with)\s+(?:Rs\.?|INR|₹)?\s?([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val cardWordRegex = Regex("""\b(?:card|cc)\b""", RegexOption.IGNORE_CASE)
    private val accountTailRegex = Regex(
        """\b(?:card|a/?c|acct|account|ac)\b\.?\s*(?:no\.?\s*)?(?:ending\s*(?:with\s*)?|ending in\s*)?[Xx*.]*(\d{3,4})\b""",
        RegexOption.IGNORE_CASE,
    )
    private val shopAtRegex = Regex("""\bat\s+([A-Za-z][^\n]*?)(?=\s+on\s|\s*\.(?:\s|$)|\s+avl|\s+via|\s*,|\s*\n|\s*\(|$)""", RegexOption.IGNORE_CASE)
    private val shopAfterDateRegex = Regex("""\d{2,4}\s+on\s+([A-Za-z][^\n]*?)(?=\s*\.(?:\s|$)|\s+avl|\s*,|\s*\n|$)""", RegexOption.IGNORE_CASE)
    private val shopCreditedRegex = Regex(""";\s*([A-Za-z][^;\n]*?)\s+credited\b""", RegexOption.IGNORE_CASE)
    private val shopTransferRegex = Regex("""\btrf to\s+([A-Za-z][^\n]*?)(?=\s+ref|\s*\.(?:\s|$)|\s*,|$)""", RegexOption.IGNORE_CASE)
    private val vpaRegex = Regex("""\bto\s+(?:VPA\s+)?([\w.\-]+)@[\w.\-]+""", RegexOption.IGNORE_CASE)
    /** Axis card texts put the shop on its own line, under the date. */
    private val shopLineRegex = Regex("""^\d{2}[-/]\d{2}[-/]\d{2,4}[^\n]*\n([A-Za-z][A-Za-z0-9 &.'*\-]*)$""", RegexOption.MULTILINE)
    private val dateTimeRegex = Regex("""\d{2,4}[-/][A-Za-z0-9]{2,3}[-/]\d{2,4}[\s,:T]+\d{2}:\d{2}(?::\d{2})?""")

    fun parse(message: String, receivedAt: Long): PendingMoneyTransaction? {
        val normalized = message.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .joinToString("\n")

        return parseAxis(normalized, receivedAt, "sms")
            ?: parseHdfc(normalized, receivedAt, "sms")
            ?: parseSpend(normalized, receivedAt, "sms")
    }

    fun parseGmailNotification(message: String, receivedAt: Long): PendingMoneyTransaction? {
        val normalized = message.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .joinToString("\n")

        return parseAxisEmail(normalized, receivedAt)
    }

    fun parseManualSpend(query: String, receivedAt: Long): PendingMoneyTransaction? {
        val match = manualSpendRegex.find(query.trim())
            ?: manualAmountFirstRegex.find(query.trim())
            ?: return null
        val amount = match.groupValues.getOrNull(1)?.toAmount() ?: return null
        if (amount <= 0.0) return null
        val category = match.groupValues.getOrNull(2)?.trim().orEmpty()
        return transaction(
            amount = amount,
            bankName = "MANUAL",
            accountLast4 = "",
            merchant = category,
            paymentRail = "MANUAL",
            upiMode = "",
            reference = "",
            bankReportedAt = "",
            receivedAt = receivedAt,
            rawMessage = query,
            source = "manual",
        )
    }

    fun reconciliation(receivedAt: Long): PendingMoneyTransaction = transaction(
        amount = 0.0,
        bankName = "RECONCILIATION",
        accountLast4 = "",
        merchant = "Day-end check",
        paymentRail = "CHECK",
        upiMode = "",
        reference = "reconciliation_$receivedAt",
        bankReportedAt = "",
        receivedAt = receivedAt,
        rawMessage = "day_end_reconciliation_$receivedAt",
        source = "reconciliation",
    )

    private fun parseAxis(message: String, receivedAt: Long, source: String): PendingMoneyTransaction? {
        if (!message.contains("Axis Bank", ignoreCase = true)) return null
        val amountMatch = axisAmountRegex.find(message) ?: return null
        val amount = (amountMatch.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() }
            ?: amountMatch.groupValues.getOrNull(2))?.toAmount() ?: return null
        val accountLast4 = axisAccountRegex.find(message)?.groupValues?.getOrNull(1).orEmpty()
        val upiMatch = axisUpiRegex.find(message)
        val remittanceMatch = if (upiMatch == null) axisRemittanceRegex.find(message) else null
        val upiMode = upiMatch?.groupValues?.getOrNull(1).orEmpty().uppercase(Locale.US)
        val reference = upiMatch?.groupValues?.getOrNull(2).orEmpty()
            .ifBlank { remittanceMatch?.groupValues?.getOrNull(1).orEmpty() }
        // A card spend has no UPI handle; its shop follows "at".
        val merchant = upiMatch?.groupValues?.getOrNull(3)?.trim()
            ?: if (remittanceMatch == null) shopName(message) else ""
        val paymentRail = when {
            upiMatch != null -> "UPI"
            remittanceMatch != null -> "REMITTANCE"
            merchant.isNotEmpty() && cardWordRegex.containsMatchIn(message) -> "CARD"
            else -> ""
        }

        return transaction(
            amount = amount,
            bankName = "AXIS",
            accountLast4 = accountLast4,
            merchant = merchant,
            paymentRail = paymentRail,
            upiMode = upiMode,
            reference = reference,
            bankReportedAt = axisDateRegex.find(message)?.value.orEmpty(),
            receivedAt = receivedAt,
            rawMessage = message,
            source = source,
        )
    }

    private fun parseAxisEmail(message: String, receivedAt: Long): PendingMoneyTransaction? {
        if (!message.contains("Axis Bank", ignoreCase = true)) return null
        val amount = axisEmailAmountRegex.find(message)?.groupValues?.getOrNull(1)?.toAmount() ?: return null
        val accountLast4 = axisEmailAccountRegex.find(message)?.groupValues?.getOrNull(1).orEmpty()
        val upiMatch = axisEmailUpiRegex.find(message)
        val upiMode = upiMatch?.groupValues?.getOrNull(1).orEmpty().uppercase(Locale.US)
        val reference = upiMatch?.groupValues?.getOrNull(2).orEmpty()
        val merchant = upiMatch?.groupValues?.getOrNull(3)?.trim().orEmpty()

        return transaction(
            amount = amount,
            bankName = "AXIS",
            accountLast4 = accountLast4,
            merchant = merchant,
            paymentRail = if (upiMatch == null) "" else "UPI",
            upiMode = upiMode,
            reference = reference,
            bankReportedAt = axisEmailDateRegex.find(message)?.groupValues?.getOrNull(1).orEmpty(),
            receivedAt = receivedAt,
            rawMessage = message,
            source = "gmail",
        )
    }

    private fun parseHdfc(message: String, receivedAt: Long, source: String): PendingMoneyTransaction? {
        if (!message.contains("HDFC Bank", ignoreCase = true)) return null
        val amount = hdfcAmountRegex.find(message)?.groupValues?.getOrNull(1)?.toAmount() ?: return null
        val accountLast4 = hdfcAccountRegex.find(message)?.groupValues?.getOrNull(1).orEmpty()
        val merchant = hdfcMerchantRegex.find(message)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        val reference = hdfcReferenceRegex.find(message)?.groupValues?.getOrNull(1).orEmpty()

        return transaction(
            amount = amount,
            bankName = "HDFC",
            accountLast4 = accountLast4,
            merchant = merchant,
            paymentRail = "UPI",
            upiMode = "",
            reference = reference,
            bankReportedAt = hdfcDateRegex.find(message)?.value.orEmpty(),
            receivedAt = receivedAt,
            rawMessage = message,
            source = source,
        )
    }

    /**
     * Any other bank's spend text: a card swipe, a debit at a shop, or a UPI
     * payment. Credits, refunds, OTPs and bill reminders are not spends.
     */
    private fun parseSpend(message: String, receivedAt: Long, source: String): PendingMoneyTransaction? {
        if (!spendWordRegex.containsMatchIn(message) || notSpendRegex.containsMatchIn(message)) return null
        val bank = bankNameRegex.find(message)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
            ?: if (sbiSignatureRegex.containsMatchIn(message)) "SBI" else return null
        val amount = (currencyAmountRegex.find(message) ?: debitedByRegex.find(message))
            ?.groupValues?.getOrNull(1)?.toAmount() ?: return null
        if (amount <= 0.0) return null
        val vpa = vpaRegex.find(message)
        val merchant = shopName(message)
            .ifEmpty { vpa?.groupValues?.getOrNull(1)?.let(::prettyShop).orEmpty() }
        val upi = vpa != null || message.contains("UPI", ignoreCase = true)
        val card = cardWordRegex.containsMatchIn(message)

        return transaction(
            amount = amount,
            bankName = bank.uppercase(Locale.US).replace(' ', '_'),
            accountLast4 = accountTailRegex.find(message)?.groupValues?.getOrNull(1).orEmpty(),
            merchant = merchant,
            paymentRail = when {
                card && !upi -> "CARD"
                upi -> "UPI"
                else -> ""
            },
            upiMode = "",
            reference = hdfcReferenceRegex.find(message)?.groupValues?.getOrNull(1).orEmpty(),
            // Only a date with a time tells two same-day spends of one amount apart.
            bankReportedAt = dateTimeRegex.find(message)?.value.orEmpty(),
            receivedAt = receivedAt,
            rawMessage = message,
            source = source,
        )
    }

    /** The shop a card or account spend went to, cleaned up for display; empty when the text has none. */
    private fun shopName(message: String): String {
        val raw = listOf(shopAtRegex, shopAfterDateRegex, shopCreditedRegex, shopTransferRegex, shopLineRegex)
            .firstNotNullOfOrNull { regex ->
                regex.findAll(message).map { it.groupValues[1].trim() }.firstOrNull { it.isShop() }
            }
            ?: return ""
        return prettyShop(raw)
    }

    private fun String.isShop(): Boolean =
        any { it.isLetter() } && !NOT_SHOPS.containsMatchIn(this)

    private val NOT_SHOPS = Regex("""^(?:(?:your|a/?c|acct|account|card|avl|not you|sms|hdfc|icici|sbi|axis|kotak|bank)\b|\d)""", RegexOption.IGNORE_CASE)

    /** "SWIGGY" -> "Swiggy", "AMAZON PAY INDIA" -> "Amazon Pay India"; mixed case is left alone. */
    private fun prettyShop(raw: String): String {
        val name = raw.replace(Regex("""\s+"""), " ").trim().trimEnd('.', ',', ';', ':')
        if (name.any { it.isLowerCase() } && name.any { it.isUpperCase() }) return name
        return name.lowercase(Locale.US).split(' ').joinToString(" ") { word ->
            word.replaceFirstChar { it.titlecase(Locale.US) }
        }
    }

    private fun transaction(
        amount: Double,
        bankName: String,
        accountLast4: String,
        merchant: String,
        paymentRail: String,
        upiMode: String,
        reference: String,
        bankReportedAt: String,
        receivedAt: Long,
        rawMessage: String,
        source: String,
    ): PendingMoneyTransaction {
        // A typed spend has no SMS behind it: the same words later are a new spend, not a repeat.
        val sourceHash = if (source == "manual") "$rawMessage|$receivedAt".sha256() else rawMessage.sha256()
        val identityTime = if (source == "manual" || source == "reconciliation" || (reference.isBlank() && bankReportedAt.isBlank())) {
            receivedAt.toString()
        } else {
            bankReportedAt
        }
        val transactionHash = listOf(bankName, accountLast4, amount.toString(), reference, identityTime)
            .joinToString("|") { it.trim().lowercase(Locale.US) }
            .sha256()
        val accountId = listOf(bankName.lowercase(Locale.US), accountLast4)
            .filter { it.isNotBlank() }
            .joinToString("_")

        return PendingMoneyTransaction(
            id = "${source}_${receivedAt}_$sourceHash".take(28),
            amount = amount,
            detectedAmount = amount,
            currency = "INR",
            type = "debit",
            bankName = bankName,
            accountLast4 = accountLast4,
            accountId = accountId,
            merchant = merchant,
            paymentRail = paymentRail,
            upiMode = upiMode,
            reference = reference,
            smsReceivedAt = receivedAt,
            bankReportedAt = bankReportedAt,
            smsHash = sourceHash,
            source = source,
            sourceHash = sourceHash,
            transactionHash = transactionHash,
        )
    }

    private fun String.toAmount(): Double = replace(",", "").toDouble()

    private fun String.sha256(): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
