package com.vkpdeveloper.ftw.ui.compose.screens.chatgpt

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import org.commonmark.Extension
import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.ext.task.list.items.TaskListItemMarker
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.node.Block
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.ListBlock
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.node.ThematicBreak
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.Parser
import org.commonmark.renderer.text.TextContentRenderer
import androidx.compose.material3.Text as M3Text

private val markdownExtensions: List<Extension> = listOf(
    StrikethroughExtension.create(),
    TablesExtension.create(),
    AutolinkExtension.create(),
    TaskListItemsExtension.create(),
)

private val markdownParser: Parser by lazy { Parser.builder().extensions(markdownExtensions).build() }

// Same parser, plus where each block sits in the source; see [MarkdownText].
private val blockParser: Parser by lazy {
    Parser.builder().extensions(markdownExtensions).includeSourceSpans(IncludeSourceSpans.BLOCKS).build()
}

private val plainTextRenderer: TextContentRenderer by lazy {
    TextContentRenderer.builder().extensions(markdownExtensions).build()
}

/** What a message says without its markdown: "₹1,30,488", not "**₹1,30,488**". For Copy and Share. */
fun markdownPlainText(markdown: String): String =
    plainTextRenderer.render(markdownParser.parse(markdown)).trim()

@Composable
fun MarkdownText(
    markdown: String,
    color: Color,
    modifier: Modifier = Modifier,
    style: TextStyle = FtwTheme.typography.textSmall,
) {
    val blocks = remember(markdown) { topLevelBlocks(markdown) }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // A streaming reply only ever changes its last block or two. Holding on to a
        // block's old node while its source is unchanged lets that block skip
        // recomposition and keep its laid-out text, instead of every paragraph
        // rebuilding on every token.
        blocks.forEachIndexed { index, (source, node) ->
            key(index) {
                val stable = remember(source) { node }
                RenderBlock(stable, color, style)
            }
        }
    }
}

/** Each top-level block of [markdown] with the source text it was parsed from. */
private fun topLevelBlocks(markdown: String): List<Pair<String, Node>> {
    val blocks = mutableListOf<Pair<String, Node>>()
    var child = blockParser.parse(markdown).firstChild
    while (child != null) {
        val spans = child.sourceSpans
        val source = if (spans.isEmpty()) {
            ""
        } else {
            markdown.substring(spans.first().inputIndex, spans.last().let { it.inputIndex + it.length })
        }
        blocks += source to child
        child = child.next
    }
    return blocks
}

@Composable
private fun RenderChildren(parent: Node, color: Color, style: TextStyle) {
    var child = parent.firstChild
    while (child != null) {
        RenderBlock(child, color, style)
        child = child.next
    }
}

@Composable
private fun RenderBlock(node: Node, color: Color, style: TextStyle) {
    when (node) {
        is Paragraph -> MarkdownInline(node, style, color)
        is Heading -> {
            // Chat's old sizes: a title is a step up (18 to 20 sp), the rest are bold text.
            val scale = if (node.level == 1) 1.11f else 1f
            MarkdownInline(node, style.copy(fontSize = style.fontSize * scale, fontWeight = FontWeight.Bold), color)
        }
        is FencedCodeBlock -> CodeBlock(node.literal, node.info, color, style)
        is IndentedCodeBlock -> CodeBlock(node.literal, null, color, style)
        is BulletList -> MarkdownList(node, color, style)
        is OrderedList -> MarkdownList(node, color, style)
        is TableBlock -> MarkdownTable(node, color, style)
        // Drawn as the list item's marker.
        is TaskListItemMarker -> Unit
        is BlockQuote -> Row(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .heightIn(min = 24.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(color.copy(alpha = 0.45f)),
            )
            Spacer(Modifier.width(10.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RenderChildren(node, color.copy(alpha = 0.86f), style)
            }
        }
        is ThematicBreak -> Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(color.copy(alpha = 0.22f)),
        )
        is HtmlBlock -> MarkdownInlineLiteral(node.literal.withoutHtmlTags().trim(), style, color)
        is Block -> RenderChildren(node, color, style)
        else -> MarkdownInline(node, style, color)
    }
}

@Composable
private fun MarkdownTable(table: TableBlock, color: Color, style: TextStyle) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = 0.06f))
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 4.dp),
    ) {
        var section = table.firstChild
        var rowIndex = 0
        while (section != null) {
            var row = section.firstChild
            while (row != null) {
                if (row is TableRow) {
                    Row(
                        modifier = Modifier.background(
                            if (rowIndex == 0) color.copy(alpha = 0.08f) else Color.Transparent,
                        ),
                    ) {
                        var cell = row.firstChild
                        while (cell != null) {
                            if (cell is TableCell) {
                                MarkdownInline(
                                    node = cell,
                                    style = if (rowIndex == 0) style.copy(fontWeight = FontWeight.Bold) else style,
                                    color = color,
                                    modifier = Modifier
                                        .widthIn(min = 120.dp, max = 220.dp)
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                )
                            }
                            cell = cell.next
                        }
                    }
                    rowIndex++
                }
                row = row.next
            }
            section = section.next
        }
    }
}

@Composable
private fun MarkdownList(list: ListBlock, color: Color, style: TextStyle) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        var item = list.firstChild
        var number = (list as? OrderedList)?.markerStartNumber ?: 1
        while (item != null) {
            if (item is ListItem) {
                val task = item.firstChild as? TaskListItemMarker
                val marker = when {
                    task != null -> if (task.isChecked) "☑" else "☐"
                    list is OrderedList -> "${number++}."
                    else -> "•"
                }
                Row(modifier = Modifier.fillMaxWidth()) {
                    MarkdownInlineLiteral(
                        literal = marker,
                        style = style.copy(fontWeight = FontWeight.Bold, lineHeight = style.fontSize * 1.38f),
                        color = color,
                        modifier = Modifier.width(28.dp),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        RenderChildren(item, color, style)
                    }
                }
            }
            item = item.next
        }
    }
}

@Composable
private fun CodeBlock(code: String, language: String?, color: Color, style: TextStyle) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = 0.09f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        language?.trim()?.takeIf(String::isNotBlank)?.let {
            MarkdownInlineLiteral(
                literal = it,
                style = style.copy(fontWeight = FontWeight.Bold, fontSize = style.fontSize * 0.72f),
                color = color.copy(alpha = 0.65f),
            )
            Spacer(Modifier.height(5.dp))
        }
        M3Text(
            text = code.trimEnd(),
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            style = readableStyle(
                style.copy(fontFamily = FontFamily.Monospace, fontSize = style.fontSize * 0.86f),
                color,
            ),
        )
    }
}

@Composable
private fun MarkdownInline(node: Node, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val inline = remember(node, color) { buildInline(node, color) }
    M3Text(
        text = inline,
        modifier = modifier,
        style = readableStyle(style.copy(lineHeight = style.fontSize * 1.38f), color),
    )
}

@Composable
private fun MarkdownInlineLiteral(
    literal: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    M3Text(
        text = literal,
        modifier = modifier,
        style = readableStyle(style, color),
    )
}

private fun readableStyle(style: TextStyle, color: Color): TextStyle = style.copy(color = color)

private fun buildInline(parent: Node, color: Color): AnnotatedString = buildAnnotatedString {
    appendInlineChildren(parent, color)
}

private fun AnnotatedString.Builder.appendInlineChildren(parent: Node, color: Color) {
    var child = parent.firstChild
    while (child != null) {
        when (child) {
            is Text -> append(child.literal)
            is Code -> withStyle(
                SpanStyle(
                    fontFamily = FontFamily.Monospace,
                    background = color.copy(alpha = 0.10f),
                ),
            ) { append(child.literal) }
            is Emphasis -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                appendInlineChildren(child, color)
            }
            is StrongEmphasis -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                appendInlineChildren(child, color)
            }
            is Strikethrough -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                appendInlineChildren(child, color)
            }
            is Link -> {
                val style = SpanStyle(
                    color = color,
                    textDecoration = TextDecoration.Underline,
                    fontWeight = FontWeight.Medium,
                )
                if (child.destination.isSafeWebLink()) {
                    withLink(
                        LinkAnnotation.Url(
                            url = child.destination,
                            styles = TextLinkStyles(style = style),
                        ),
                    ) { appendInlineChildren(child, color) }
                } else {
                    withStyle(style) { appendInlineChildren(child, color) }
                }
            }
            // No pictures in text: the alt text, linked to the image.
            is Image -> if (child.destination.isSafeWebLink()) {
                withLink(
                    LinkAnnotation.Url(
                        url = child.destination,
                        styles = TextLinkStyles(style = SpanStyle(textDecoration = TextDecoration.Underline)),
                    ),
                ) { appendInlineChildren(child, color) }
            } else {
                appendInlineChildren(child, color)
            }
            is SoftLineBreak -> append(' ')
            is HardLineBreak -> append('\n')
            // <br> breaks the line; other tags are dropped, their text stays.
            is HtmlInline -> if (child.literal.matches(htmlBreak)) append('\n')
            else -> appendInlineChildren(child, color)
        }
        child = child.next
    }
}

private val htmlBreak = Regex("(?i)<br\\s*/?>")

private fun String.withoutHtmlTags(): String =
    replace(htmlBreak, "\n").replace(Regex("<[^>]+>"), "")

private fun String.isSafeWebLink(): Boolean =
    startsWith("https://", ignoreCase = true) ||
        startsWith("http://", ignoreCase = true) ||
        startsWith("mailto:", ignoreCase = true)
