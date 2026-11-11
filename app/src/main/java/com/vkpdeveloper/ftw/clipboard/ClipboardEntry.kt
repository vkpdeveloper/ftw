package com.vkpdeveloper.ftw.clipboard

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "clipboard_history")
data class ClipboardEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** For an image, a short label ("Image 1200 x 800") so search still finds it. */
    val text: String,
    val timestamp: Long,
    /** File name in [ClipImages] for an image, null for text. */
    val image: String? = null,
)
