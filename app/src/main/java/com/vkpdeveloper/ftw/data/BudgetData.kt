package com.vkpdeveloper.ftw.data

import org.json.JSONArray
import org.json.JSONObject

data class FixedPayment(
    val id: Long,
    val label: String,
    val amount: Double,
)

object BudgetData {

    fun fixedPaymentsFromJson(json: String): MutableList<FixedPayment> {
        val list = mutableListOf<FixedPayment>()
        if (json.isBlank()) return list
        return try {
            val array = JSONArray(json)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                list.add(
                    FixedPayment(
                        id = obj.optLong("id", System.currentTimeMillis() + i),
                        label = obj.optString("label", ""),
                        amount = obj.optDouble("amount", 0.0),
                    )
                )
            }
            list
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    fun fixedPaymentsToJson(items: List<FixedPayment>): String {
        val array = JSONArray()
        items.forEach { item ->
            val obj = JSONObject()
            obj.put("id", item.id)
            obj.put("label", item.label)
            obj.put("amount", item.amount)
            array.put(obj)
        }
        return array.toString()
    }

    fun totalFixedPayments(items: List<FixedPayment>): Double =
        items.sumOf { it.amount }
}
