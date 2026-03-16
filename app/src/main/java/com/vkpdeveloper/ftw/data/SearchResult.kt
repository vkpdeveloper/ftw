package com.vkpdeveloper.ftw.data

import android.graphics.drawable.Drawable

sealed class SearchResult {
    abstract val label: String

    data class App(
        val appLabel: String,
        val appPackage: String,
        val activityClassName: String?,
        val icon: Drawable?,
        val user: android.os.UserHandle
    ) : SearchResult() {
        override val label: String = appLabel
    }

    data class Contact(
        val name: String,
        val phoneNumber: String,
        val photoUri: String?
    ) : SearchResult() {
        override val label: String = name
    }

    data class Settings(
        val settingsLabel: String,
        val intent: android.content.Intent
    ) : SearchResult() {
        override val label: String = settingsLabel
    }

    data class Calculator(
        val expression: String,
        val result: String
    ) : SearchResult() {
        override val label: String = "$expression = $result"
    }

    data class Currency(
        val fromAmount: Double,
        val fromCurrency: String,
        val toCurrency: String,
        val result: String
    ) : SearchResult() {
        override val label: String = "${fromAmount.toLong()} $fromCurrency = $result ${toCurrency.uppercase()}"
    }

    data class TimeZone(
        val inputTime: String,
        val fromTz: String,
        val toTz: String,
        val result: String,
        val isFromLocal: Boolean
    ) : SearchResult() {
        override val label: String = "$inputTime $fromTz → $result $toTz"
    }
}
