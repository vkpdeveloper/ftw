package com.vkpdeveloper.ftw.ranker

sealed class DrawerItem {
    abstract val itemId: String
    abstract val label: String

    data class App(
        val packageName: String,
        val appLabel: String,
        val isWorkProfile: Boolean
    ) : DrawerItem() {
        override val itemId: String = packageName
        override val label: String = appLabel
    }

    data class Contact(
        val phoneNumber: String,
        val name: String
    ) : DrawerItem() {
        override val itemId: String = "contact:$phoneNumber"
        override val label: String = name
    }

    data class SmartResult(
        val type: SmartType,
        val query: String,
        val displayText: String
    ) : DrawerItem() {
        override val itemId: String = "smart:${type.name}"
        override val label: String = displayText
    }
}

enum class SmartType { CALCULATOR, CURRENCY, TIMEZONE, SETTINGS, COMMAND, APP_ACTION, WORKFLOW }
