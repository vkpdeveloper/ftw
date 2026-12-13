package com.vkpdeveloper.ftw.ui.compose.theme

import org.junit.Assert.assertEquals
import org.junit.Test

/** Settings > Appearance > Text size (ST-07): seven named steps with the phone's own size in the middle. */
class FtwTextSizeTest {
    @Test
    fun defaultIsThePhonesOwnSizeInTheMiddle() {
        assertEquals(1f, FtwTextSize.STEPS[FtwTextSize.DEFAULT_INDEX], 0f)
        assertEquals(FtwTextSize.STEPS.size / 2, FtwTextSize.DEFAULT_INDEX)
        assertEquals("Default", FtwTextSize.name(FtwTextSize.DEFAULT_INDEX))
    }

    @Test
    fun stepsRunFromSmallestToLargest() {
        assertEquals(FtwTextSize.STEPS.sorted(), FtwTextSize.STEPS)
        assertEquals("Smallest", FtwTextSize.name(0))
        assertEquals("Largest", FtwTextSize.name(FtwTextSize.STEPS.lastIndex))
    }

    @Test
    fun aSavedScaleFindsItsStepOrTheNearest() {
        assertEquals(FtwTextSize.DEFAULT_INDEX, FtwTextSize.indexOf(1f))
        assertEquals(0, FtwTextSize.indexOf(0.6f))
        assertEquals(4, FtwTextSize.indexOf(1.12f))
        assertEquals(FtwTextSize.STEPS.lastIndex, FtwTextSize.indexOf(2f))
    }
}
