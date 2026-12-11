package com.vkpdeveloper.ftw.link

import com.vkpdeveloper.ftw.analytics.Analytics.Feature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkCameraTest {
    @Test
    fun onlyStartingTheCameraCountsAsUse() {
        assertEquals(Feature.COMPUTER_CAMERA, LinkFeatures.usageOf("camera.capture"))
        assertEquals(Feature.COMPUTER_CAMERA, LinkFeatures.usageOf("camera.start"))
        assertNull(LinkFeatures.usageOf("camera.set"))
        assertNull(LinkFeatures.usageOf("camera.stop"))
    }

    @Test
    fun backCameraTurnsWithThePhone() {
        // A usual back camera: sensor at 90.
        assertEquals(90, WebcamMath.rotation(90, 0, front = false))
        assertEquals(0, WebcamMath.rotation(90, 270, front = false))
        assertEquals(180, WebcamMath.rotation(90, 90, front = false))
    }

    @Test
    fun frontCameraTurnsTheOtherWay() {
        // A usual front camera: sensor at 270.
        assertEquals(270, WebcamMath.rotation(270, 0, front = true))
        assertEquals(180, WebcamMath.rotation(270, 90, front = true))
        assertEquals(0, WebcamMath.rotation(270, 270, front = true))
    }

    @Test
    fun aTurnCountsOnlyNearAQuarter() {
        assertEquals(90, WebcamMath.snap(80, 0))
        assertEquals(0, WebcamMath.snap(359, 90))
        // Halfway between: keep what it was.
        assertEquals(0, WebcamMath.snap(45, 0))
        assertEquals(90, WebcamMath.snap(130, 90))
    }

    @Test
    fun webcamSizeIsSharedWideAndWithinTheLimit() {
        val back = setOf(1920 to 1080, 1280 to 720, 1440 to 1080, 640 to 480)
        val front = setOf(1280 to 720, 1440 to 1080, 640 to 480)
        assertEquals(1280 to 720, WebcamMath.pickSize(listOf(back, front), 1920))
        assertEquals(640 to 480, WebcamMath.pickSize(listOf(back, front), 800))
        // Nothing fits: the smallest there is.
        assertEquals(640 to 480, WebcamMath.pickSize(listOf(front), 320))
        assertEquals(1280 to 720, WebcamMath.pickSize(emptyList(), 1280))
    }

    @Test
    fun capturesAreNamedForWhatTheyAre() {
        assertTrue(LinkCamera.nameFor(LinkCamera.PHOTO, "jpg").matches(Regex("Photo \\d{4}-\\d{2}-\\d{2} at \\d{2}\\.\\d{2}\\.\\d{2}\\.jpg")))
        assertTrue(LinkCamera.nameFor(LinkCamera.DOCUMENT, "pdf").startsWith("Scan "))
    }
}
