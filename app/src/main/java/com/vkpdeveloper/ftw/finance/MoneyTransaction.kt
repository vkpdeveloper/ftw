package com.vkpdeveloper.ftw.finance

import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONObject

data class PendingMoneyTransaction(
    val id: String,
    val amount: Double,
    val detectedAmount: Double,
    val currency: String,
    val type: String,
    val bankName: String,
    val accountLast4: String,
    val accountId: String,
    val merchant: String,
    val paymentRail: String,
    val upiMode: String,
    val reference: String,
    val smsReceivedAt: Long,
    val bankReportedAt: String,
    val smsHash: String,
    val source: String = "sms",
    val sourceHash: String = smsHash,
    val transactionHash: String = smsHash,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("amount", amount)
        .put("detectedAmount", detectedAmount)
        .put("currency", currency)
        .put("type", type)
        .put("bankName", bankName)
        .put("accountLast4", accountLast4)
        .put("accountId", accountId)
        .put("merchant", merchant)
        .put("paymentRail", paymentRail)
        .put("upiMode", upiMode)
        .put("reference", reference)
        .put("smsReceivedAt", smsReceivedAt)
        .put("bankReportedAt", bankReportedAt)
        .put("smsHash", smsHash)
        .put("source", source)
        .put("sourceHash", sourceHash)
        .put("transactionHash", transactionHash)

    companion object {
        fun fromJson(json: JSONObject): PendingMoneyTransaction = PendingMoneyTransaction(
            id = json.optString("id"),
            amount = json.optDouble("amount"),
            detectedAmount = json.optDouble("detectedAmount"),
            currency = json.optString("currency", "INR"),
            type = json.optString("type", "debit"),
            bankName = json.optString("bankName"),
            accountLast4 = json.optString("accountLast4"),
            accountId = json.optString("accountId"),
            merchant = json.optString("merchant"),
            paymentRail = json.optString("paymentRail"),
            upiMode = json.optString("upiMode"),
            reference = json.optString("reference"),
            smsReceivedAt = json.optLong("smsReceivedAt"),
            bankReportedAt = json.optString("bankReportedAt"),
            smsHash = json.optString("smsHash"),
            source = json.optString("source", "sms"),
            sourceHash = json.optString("sourceHash", json.optString("smsHash")),
            transactionHash = json.optString("transactionHash", json.optString("smsHash")),
        )
    }
}

/**
 * The line under the spend prompt's title: "₹250 · HDFC · A/C 1234 · Swiggy".
 * Manual quick logs have no bank, so their "MANUAL" placeholder is skipped.
 */
fun PendingMoneyTransaction.promptSummary(prefs: Prefs): String {
    if (source == "reconciliation") return "Enter a missing spend, or save 0 if nothing is missing."
    return listOfNotNull(
        CurrencyController.format(prefs, detectedAmount, decimals = if (detectedAmount % 1.0 == 0.0) 0 else 2),
        bankName.takeIf { it.isNotBlank() && source != "manual" },
        accountLast4.takeIf { it.isNotBlank() }?.let { "A/C $it" },
        merchant.takeIf { it.isNotBlank() },
    ).joinToString("  ·  ")
}

/** Amount prefilled in the input the way a person would type it: 250, not 250.0. */
fun PendingMoneyTransaction.amountInputText(): String =
    if (amount % 1.0 == 0.0) amount.toLong().toString() else amount.toString()
