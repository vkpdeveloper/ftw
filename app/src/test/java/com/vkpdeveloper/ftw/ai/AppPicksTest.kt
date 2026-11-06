package com.vkpdeveloper.ftw.ai

import com.vkpdeveloper.ftw.ai.answer.AppPicks
import org.junit.Assert.assertEquals
import org.junit.Test

class AppPicksTest {
    private val installed = listOf(
        AppPicks.Installed("Google Photos", "photos", "photos"),
        AppPicks.Installed("Snapseed", "snapseed", "photos"),
        AppPicks.Installed("Gallery", "gallery", null),
        AppPicks.Installed("IRCTC Rail Connect", "irctc", null),
        AppPicks.Installed("Camera", "camera", "photos"),
    )

    @Test
    fun `named apps come first, then apps of the kind, at most three`() {
        assertEquals(
            listOf("snapseed", "photos", "camera"),
            AppPicks.pick(installed, names = listOf("Snapseed", "Lightroom"), kinds = listOf("photos")).map { it.pkg },
        )
    }

    @Test
    fun `nothing fits, nothing shows`() {
        assertEquals(emptyList<AppPicks.Pick>(), AppPicks.pick(installed, names = listOf("Uber", "x"), kinds = listOf("maps")))
        assertEquals(listOf("irctc"), AppPicks.pick(installed, names = listOf("irctc"), kinds = emptyList()).map { it.pkg })
    }
}
