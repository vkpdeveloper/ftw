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
    private val hdfcReferenceRegex = Regex("""Ref\s+(\d+)""", RegexOption.IGNORE_CASE)

    fun parse(message: String, receivedAt: Long): PendingMoneyTransaction? {
        val normalized = message.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .joinToString("\n")

        return parseAxis(normalized, receivedAt, "sms") ?: parseHdfc(normalized, receivedAt, "sms")
    }

    /** Any bank's debit message, by [GenericBankSms] rules. Used with AI on (N84). */
    fun parseGeneric(message: String, receivedAt: Long): PendingMoneyTransaction? {
        val normalized = message.lines().map { it.trim() }.filter { it.isNotBlank() }.joinToString("\n")
        return GenericBankSms.parse(normalized)?.let { fromParts(it, normalized, receivedAt) }
    }

    /** A spend from parts read elsewhere: the generic rules or the AI fallback. */
    fun fromParts(parts: DebitParts, message: String, receivedAt: Long): PendingMoneyTransaction = transaction(
        amount = parts.amount,
        bankName = parts.bank,
        accountLast4 = parts.accountLast4,
        merchant = parts.merchant,
        paymentRail = if (message.contains("UPI", ignoreCase = true)) "UPI" else "",
        upiMode = "",
        reference = parts.reference,
        bankReportedAt = "",
        receivedAt = receivedAt,
        rawMessage = message,
        source = "sms",
    )

    /** A cash spend read from a receipt photo (N87). */
    fun fromReceipt(parts: DebitParts, text: String, receivedAt: Long): PendingMoneyTransaction = transaction(
        amount = parts.amount,
        bankName = "CASH",
        accountLast4 = "",
        merchant = parts.merchant,
        paymentRail = "CASH",
        upiMode = "",
        reference = "",
        bankReportedAt = "",
        receivedAt = receivedAt,
        rawMessage = text,
        source = "receipt",
    )

    fun parseGmailNotification(message: String, receivedAt: Long): PendingMoneyTransaction? {
        val normalized = message.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .joinToString("\n")

        return parseAxisEmail(normalized, receivedAt)
    }

    fun parseManualSpend(query: String, receivedAt: Long): PendingMoneyTransaction? {
        val match = Regex("""^(?:spent|spend|s)\s+([\d,]+(?:\.\d{1,2})?)(?:\s+(.+))?$""", RegexOption.IGNORE_CASE)
            .find(query.trim())
            ?: Regex("""^([\d,]+(?:\.\d{1,2})?)\s+(.+)$""", RegexOption.IGNORE_CASE).find(query.trim())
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
        val merchant = upiMatch?.groupValues?.getOrNull(3)?.trim().orEmpty()
        val paymentRail = when {
            upiMatch != null -> "UPI"
            remittanceMatch != null -> "REMITTANCE"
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
        val sourceHash = rawMessage.sha256()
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
