package com.vkpdeveloper.ftw.data

import android.content.Intent
import android.graphics.drawable.Drawable

data class SettingsItem(
    val label: String,
    val intent: Intent,
    val keywords: List<String> = emptyList(),
    val icon: Drawable? = null,
    /** For ftw's own settings: the page it lives on, shown under the name. */
    val place: String? = null,
)
