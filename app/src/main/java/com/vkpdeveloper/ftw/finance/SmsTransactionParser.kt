package com.vkpdeveloper.ftw.finance

import java.security.MessageDigest
import java.util.Locale

object SmsTransactionParser {
    private val axisAmountRegex = Regex("""INR\s*([\d,]+(?:\.\d{1,2})?)\s+debited""", RegexOption.IGNORE_CASE)
    private val axisAccountRegex = Regex("""A/c\s+no\.\s+X+(\d{4})""", RegexOption.IGNORE_CASE)
    private val axisDateRegex = Regex("""(\d{2})-(\d{2})-(\d{2}),\s*(\d{2}:\d{2}:\d{2})""")
    private val axisUpiRegex = Regex("""UPI/(P2A|P2M)/(\d+)/(.+)""", RegexOption.IGNORE_CASE)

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

        return parseAxis(normalized, receivedAt) ?: parseHdfc(normalized, receivedAt)
    }

    private fun parseAxis(message: String, receivedAt: Long): PendingMoneyTransaction? {
        if (!message.contains("Axis Bank", ignoreCase = true)) return null
        val amount = axisAmountRegex.find(message)?.groupValues?.getOrNull(1)?.toAmount() ?: return null
        val accountLast4 = axisAccountRegex.find(message)?.groupValues?.getOrNull(1).orEmpty()
        val upiMatch = axisUpiRegex.find(message)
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
            bankReportedAt = axisDateRegex.find(message)?.value.orEmpty(),
            receivedAt = receivedAt,
            rawMessage = message,
        )
    }

    private fun parseHdfc(message: String, receivedAt: Long): PendingMoneyTransaction? {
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
    ): PendingMoneyTransaction {
        val smsHash = rawMessage.sha256()
        val accountId = listOf(bankName.lowercase(Locale.US), accountLast4)
            .filter { it.isNotBlank() }
            .joinToString("_")

        return PendingMoneyTransaction(
            id = "sms_${receivedAt}_$smsHash".take(28),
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
            smsHash = smsHash,
        )
    }

    private fun String.toAmount(): Double = replace(",", "").toDouble()

    private fun String.sha256(): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(toByteArray())
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
