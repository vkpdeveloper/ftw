package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Every common kind of markdown shows as formatted text, never as raw marks. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MarkdownTextTest {
    @get:Rule
    val compose = createComposeRule()

    private val sample = """
        |# Titanoboa
        |
        |It was **13 m** long, *1 m* wide and ~~small~~ huge.<br>Source: https://www.nature.com/articles/nature07671
        |
        |## Facts
        |
        |1. Lived 60 million years ago
        |2. Ate fish, see [the paper](https://www.nature.com/articles/nature07671)
        |
        |- [x] Read the paper
        |- [ ] Watch the video
        |  - nested point
        |
        |> Bigger than any snake alive.
        |
        || Snake | Length |
        ||---|---|
        || Titanoboa | 13 m |
        |
        |Run `size()` or:
        |
        |```kotlin
        |val metres = 13
        |```
        |
        |---
        |
        |![a snake](https://example.com/snake.png)
    """.trimMargin()

    private fun texts(): List<AnnotatedString> =
        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
            .fetchSemanticsNodes()
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }

    @Test
    fun everyKindRendersWithoutRawMarks() {
        compose.setContent { FtwTheme { MarkdownText(sample, color = FtwTheme.colors.primary) } }
        val all = texts()
        val joined = all.joinToString("\n") { it.text }

        listOf("**", "~~", "](", "<br", "# ", "- [", "|---", "```", "![").forEach {
            assertFalse("raw \"$it\" in:\n$joined", joined.contains(it))
        }
        listOf(
            "Titanoboa", "Facts", "13 m", "1.", "2.", "☑", "☐", "nested point",
            "Bigger than any snake alive.", "Length", "size()", "val metres = 13", "a snake",
        ).forEach { assertTrue("missing \"$it\" in:\n$joined", joined.contains(it)) }

        val urls = all.flatMap { text ->
            text.getLinkAnnotations(0, text.length).map { (it.item as LinkAnnotation.Url).url }
        }
        assertEquals(
            listOf(
                "https://www.nature.com/articles/nature07671",
                "https://www.nature.com/articles/nature07671",
                "https://example.com/snake.png",
            ),
            urls,
        )
    }
}
