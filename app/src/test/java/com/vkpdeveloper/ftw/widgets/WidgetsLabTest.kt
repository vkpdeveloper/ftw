package com.vkpdeveloper.ftw.widgets

import android.app.Application
import android.content.Context
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.vkpdeveloper.ftw.config.AppConfig
import com.vkpdeveloper.ftw.config.LabsConfig
import com.vkpdeveloper.ftw.data.Prefs
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class WidgetsLabTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun `placements survive a save and load, and a broken file reads as an empty page`() {
        val list = listOf(
            WidgetPlacement(7, spanX = 4, spanY = 1),
            WidgetPlacement(9, spanX = 2, spanY = 2, colors = WidgetColors.INK, font = true, padding = true),
        )
        assertEquals(list, WidgetPlacement.listFromJson(WidgetPlacement.listToJson(list)))
        assertEquals(emptyList<WidgetPlacement>(), WidgetPlacement.listFromJson("{not json"))
        assertEquals(emptyList<WidgetPlacement>(), WidgetPlacement.listFromJson(null))
    }

    @Test
    fun `turning widgets off clears every placement, and on again starts empty`() {
        WidgetsLab.setEnabled(context, true)
        WidgetsLab.reorder(context, listOf(WidgetPlacement(3, 4, 2), WidgetPlacement(4, 2, 2)))
        assertEquals(2, WidgetsLab.placements.value.size)

        WidgetsLab.setEnabled(context, false)
        assertFalse(WidgetsLab.enabled.value)
        assertFalse(Prefs(context).widgetsEnabled)
        assertTrue(WidgetsLab.placements.value.isEmpty())
        val stored = context.getSharedPreferences("widgets_lab", Context.MODE_PRIVATE).getString("placements", null)
        assertTrue(WidgetPlacement.listFromJson(stored).isEmpty())

        WidgetsLab.setEnabled(context, true)
        assertTrue(WidgetsLab.enabled.value)
        assertTrue(WidgetsLab.placements.value.isEmpty())
    }

    @Test
    fun `labs is in config only once written, so old files never remove widgets`() {
        assertNull(AppConfig.fromJson(JSONObject("{}")).labs)
        val json = AppConfig(labs = LabsConfig(widgets = true)).toJson().toString()
        assertEquals(true, AppConfig.fromJson(JSONObject(json)).labs?.widgets)
    }

    @Test
    fun `spans follow the provider's sizes and resize limits`() {
        // 4x1 search bar, resizable sideways down to 3 cells, cells of 90dp.
        val x = WidgetLook.spanRange(minDp = 320f, minResizeDp = 250f, maxResizeDp = 0f, targetCells = 0, resizable = true, cellDp = 90f, limit = 4)
        assertEquals(WidgetLook.SpanRange(min = 3, default = 4, max = 4), x)
        // Not resizable: one fixed span, whatever the resize sizes say.
        val fixed = WidgetLook.spanRange(minDp = 110f, minResizeDp = 40f, maxResizeDp = 400f, targetCells = 0, resizable = false, cellDp = 90f, limit = 6)
        assertEquals(WidgetLook.SpanRange(2, 2, 2), fixed)
        // Android 12 target cells win over the min size; max resize caps growth.
        val target = WidgetLook.spanRange(minDp = 40f, minResizeDp = 0f, maxResizeDp = 200f, targetCells = 2, resizable = true, cellDp = 90f, limit = 6)
        assertEquals(WidgetLook.SpanRange(1, 2, 3), target)
        assertEquals(3, target.clamp(5))
    }

    @Test
    fun `match maps text shades to ink and surfaces to the background, both ways round`() {
        val ink = Color.rgb(255, 193, 69)
        val black = Color.BLACK
        // A dark widget: light shades are its text, dark shades its surface.
        assertEquals(ink, WidgetLook.shadeColor(100, widgetDark = true, ink = ink, background = black))
        assertEquals(black, WidgetLook.shadeColor(900, widgetDark = true, ink = ink, background = black))
        // A light widget: the other way round.
        assertEquals(black, WidgetLook.shadeColor(50, widgetDark = false, ink = ink, background = black))
        assertEquals(ink, WidgetLook.shadeColor(900, widgetDark = false, ink = ink, background = black))
    }

    @Test
    fun `ink filter sends black to the background and white to the ink, inverted for light widgets`() {
        val ink = Color.rgb(134, 227, 174)
        val m = WidgetLook.inkMatrix(ink, Color.BLACK, invert = false)
        fun red(r: Int, g: Int, b: Int) = m[0] * r + m[1] * g + m[2] * b + m[4]
        assertEquals(0f, red(0, 0, 0), 0.5f)
        assertEquals(Color.red(ink).toFloat(), red(255, 255, 255), 0.5f)

        val inv = WidgetLook.inkMatrix(ink, Color.BLACK, invert = true)
        assertEquals(Color.red(ink).toFloat(), inv[0] * 0 + inv[4], 0.5f)
        assertEquals(0f, inv[0] * 255 + inv[1] * 255 + inv[2] * 255 + inv[4], 0.5f)
    }

    @Test
    fun `white text over nothing is a dark widget, a white card is a light one`() {
        val textOnNothing = IntArray(100) { if (it < 10) Color.WHITE else Color.TRANSPARENT }
        assertFalse(WidgetLook.isMostlyLight(textOnNothing))
        val card = IntArray(100) { if (it < 10) Color.BLACK else Color.WHITE }
        assertTrue(WidgetLook.isMostlyLight(card))
    }
}
