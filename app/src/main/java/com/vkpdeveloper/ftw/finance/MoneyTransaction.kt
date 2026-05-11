package com.vkpdeveloper.ftw.finance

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
        )
    }
}
