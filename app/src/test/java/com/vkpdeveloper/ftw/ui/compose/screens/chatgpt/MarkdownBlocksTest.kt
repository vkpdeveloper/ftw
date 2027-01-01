package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import org.commonmark.Extension
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.renderer.html.HtmlRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** A reply that arrives in pieces splits into the same blocks as one parsed whole. */
class MarkdownBlocksTest {
    private val renderer = HtmlRenderer.builder()
        .extensions(
            listOf<Extension>(
                StrikethroughExtension.create(),
                TablesExtension.create(),
                TaskListItemsExtension.create(),
            ),
        )
        .build()

    private val headings = """
        |# Week in Lisbon
        |
        |Three days is enough for the *old* town.
        |#alfama is the part to walk.
        |
        |Getting around
        |===
        |Trams are slow, **walk** instead.
        |
        |Where to eat
        |---
        |
        |Try ~~Belem~~ Alfama first.
        |
        |---
        |
        |### Budget
        |About 80 a day.
    """.trimMargin()

    private val lists = """
        |Do this first:
        |
        |1. Open Settings
        |
        |   It is the grey icon.
        |
        |2. Tap Battery
        |   - Turn on saver
        |     - Keep it on
        |
        |   - Check usage
        |
        |
        |3. Restart
        |
        |Then pack:
        |- [x] Charger
        |- [ ] Cable
        |with the adapter
        |
        |* Another list
        |
        |  still the same item
        |
        |-5 degrees at night, so bring a coat.
    """.trimMargin()

    private val code = """
        |Run this:
        |
        |```python
        |# not a heading
        |prices = {"tea": [1, 2]}
        |
        |- not a list
        |for p in prices["tea"]:
        |    print(p)
        |```
        |
        |Or, without a fence:
        |
        |    ls -la
        |
        |    pwd
        |
        |~~~
        |``` inside
        |~~~
        |Done. Use `exit` to leave.
        |
        |```
        |never closed
        |
        |# still code
    """.trimMargin()

    private val tables = """
        |Here is the split.
        |
        || Month | Spent |
        ||:---|---:|
        || Oct | **120** |
        || Nov | 90 |
        |
        |Prices this week
        |    Item | Cost
        |---|---
        |*Tea* | 2
        |- | 3
        |
        |First | Second
        |---|---
        |1 | 2
        |
        |That is all.
    """.trimMargin()

    private val linksAndQuotes = """
        |The [docs] explain it, see also https://example.com/a_b.
        |
        |> A quote
        |that runs on
        |>
        |> - with a list
        |
        |> Another quote
        |
        |Plain [link](https://example.com "Title") and ![a cat](https://example.com/cat.png).
        |
        |<div>
        |Some html<br>
        |</div>
        |
        |One more paragraph.
        |
        |[docs]: https://example.com/docs
        |
        |After the definition.
        |
        |The end, see [docs].
    """.trimMargin()

    private fun describe(blocks: List<MarkdownBlock>) =
        blocks.map { Triple(it.start, it.source, renderer.render(it.node)) }

    @Test
    fun `a streamed reply matches a full parse at every step`() {
        listOf(headings, lists, code, tables, linksAndQuotes).forEach { reply ->
            listOf(1, 4, 11).forEach { piece ->
                val streamed = MarkdownBlocks()
                (piece until reply.length + piece step piece).forEach { end ->
                    val soFar = reply.take(end)
                    assertEquals(soFar, describe(MarkdownBlocks().update(soFar)), describe(streamed.update(soFar)))
                }
            }
        }
    }

    @Test
    fun `finished blocks stay the same objects`() {
        val reply = MarkdownBlocks()
        val before = reply.update("# Title\n\nFirst\n\nSecond\n\nThi")
        val after = reply.update("# Title\n\nFirst\n\nSecond\n\nThird\n\nFourth")
        assertSame(before[0], after[0])
        assertSame(before[1], after[1])
        assertEquals(listOf("# Title", "First", "Second", "Third", "Fourth"), after.map { it.source })
    }

    @Test
    fun `a rewritten reply is parsed from the top`() {
        val reply = MarkdownBlocks()
        reply.update("One\n\nTwo\n\nThree\n\nFour")
        assertEquals(listOf("Uno", "Two", "Three", "Four"), reply.update("Uno\n\nTwo\n\nThree\n\nFour").map { it.source })
    }
}
