package com.vkpdeveloper.ftw.chatgpt

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ToolApprovalTextTest {
    private val text = ToolApprovalText(ApplicationProvider.getApplicationContext<Application>())

    private fun describe(name: String, args: String) = runBlocking { text.describe(name, args) }

    @Test
    fun `durations read the way people say them`() {
        assertEquals("45 sec", durationLabel(45))
        assertEquals("25 min", durationLabel(1500))
        assertEquals("1 h 30 min", durationLabel(5400))
        assertEquals("2 h", durationLabel(7200))
        assertEquals("1 min 30 sec", durationLabel(90))
    }

    @Test
    fun `a timer card says how long`() {
        assertEquals(
            ApprovalText("Start a 25 min timer", "Tea"),
            describe("start_timer", """{"seconds":1500,"label":"Tea"}"""),
        )
    }

    @Test
    fun `an id that no longer resolves still names what kind of thing it is`() {
        assertEquals(ApprovalText("Mark done", "Unknown habit"), describe("mark_habit", """{"habit_id":"gone","action":"mark","note":null}"""))
        assertEquals(ApprovalText("Delete task", "Unknown task"), describe("update_task", """{"task_id":"gone","action":"delete"}"""))
        assertEquals(
            ApprovalText("Delete subscription", "Unknown subscription"),
            describe("manage_subscription", """{"action":"delete","subscription_id":"42"}"""),
        )
    }

    @Test
    fun `a tool from elsewhere gets its name and its main argument`() {
        assertEquals(
            ApprovalText("Book table", "Dentist"),
            describe("book_table", """{"title":"Dentist","start":"2026-11-08T10:00"}"""),
        )
    }

    @Test
    fun `a calendar event says the calendar app saves it`() {
        assertEquals(
            ApprovalText("Add to calendar: Dentist", "2026-11-08 10:00, Clinic\nYour calendar app opens to save it."),
            describe("create_event", """{"title":"Dentist","start":"2026-11-08T10:00","location":"Clinic"}"""),
        )
    }
}
