package com.vkpdeveloper.ftw.ui.compose.screens

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.tasks.TaskItem
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// A plain Application: the app's own one starts background work on create.
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class HomeTasksListTest {
    @get:Rule
    val compose = createComposeRule()

    /**
     * Deleting a today task: its row shrinks away and goes to onLeft. Home then clears it from
     * leaving before the task list drops it, so the row composes once more with nothing leaving.
     */
    @Test
    fun leftRowComposesAgainBeforeItIsRemoved() {
        val milk = TaskItem(id = "milk", text = "buy milk")
        val bread = TaskItem(id = "bread", text = "buy bread")
        var tasks by mutableStateOf(listOf(milk, bread))
        var leaving by mutableStateOf(emptySet<String>())
        val left = mutableListOf<TaskItem>()
        compose.setContent {
            HomeTasksList(
                tasks = tasks,
                habits = emptyList(),
                planning = false,
                editingId = null,
                leaving = leaving,
                topInset = 0.dp,
                bottomInset = 0.dp,
                onToggle = {},
                onHold = {},
                onLeft = {
                    left += it
                    leaving = leaving - it.id
                },
                onHabitToggle = {},
                later = emptyList(),
                laterOpen = false,
                onLaterOpenChange = {},
                onLaterToggle = { _, _ -> },
                onLaterHold = { _, _ -> },
            )
        }

        leaving = setOf(milk.id)
        compose.waitForIdle()
        tasks = listOf(bread)
        compose.waitForIdle()

        assertEquals(listOf(milk), left)
    }
}
