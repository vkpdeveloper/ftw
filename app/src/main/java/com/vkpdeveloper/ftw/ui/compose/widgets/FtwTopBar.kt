package com.vkpdeveloper.ftw.ui.compose.widgets

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.ui.compose.glass.glass
import com.vkpdeveloper.ftw.ui.compose.glass.glassPress
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.theme.isGlass

/**
 * One page frame for every full screen of the phone app (settings pages,
 * chat, chat history, the remote), so moving between them nothing jumps.
 *
 * Surfaces (cards, the dock, the composer, chips) start [PageMargin] from the
 * screen edge. Free text (group labels, list rows, chat messages) starts
 * [TextInset] further in, and the back arrow and a root page's title sit on
 * that same line.
 */
object FtwLayout {
    val PageMargin = 20.dp
    val TextInset = 6.dp

    /** The top bar starts this far below the status bar. */
    val TopBarTop = 12.dp
    val TopBarHeight = 44.dp

    /** Space between the top bar and the page's first row. */
    val TopBarGap = 14.dp

    val BackButton = 44.dp
    internal val BackIcon = 22.dp

    // The arrow is drawn from 9/24 of its icon: pulling the 44dp circle this
    // far past the margin puts the arrow's tip on the text line.
    internal val BackPull = 13.dp

    /** Where a title after the back button starts, from the page margin. */
    val TitleStart = BackButton - BackPull

    /** Room the title leaves for a round button at the end of the bar. */
    internal val TrailingRoom = 52.dp
}

/** The one title style of a top bar. */
@Composable
fun topBarTitleStyle(): TextStyle = FtwTheme.typography.textMedium

/** A top bar title: one line, ellipsized, read out as a heading. */
@Composable
fun TopBarTitle(text: String, modifier: Modifier = Modifier) {
    FtwText(
        text = text,
        style = topBarTitleStyle(),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.semantics { heading() },
    )
}

/**
 * The bar at the top of a page: back on the left, the title right after it,
 * an optional round button on the right. Lay it out inside the page margin;
 * it places back and the title on the shared lines itself. A page with no
 * back (a root page) starts its title on the text line.
 *
 * Glass: back and the title sit in one capsule at the same place, and the
 * trailing button brings its own glass.
 */
@Composable
fun FtwTopBar(
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    title: @Composable () -> Unit,
) {
    val glass = isGlass
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = FtwLayout.TopBarHeight),
    ) {
        val endRoom = if (trailing != null) FtwLayout.TrailingRoom else 0.dp
        if (glass) {
            // The capsule reaches from the back circle's edge (or a little
            // before a root title) to just past the title.
            val capsuleStart = if (onBack != null) FtwLayout.BackPull else GlassTitlePad - FtwLayout.TextInset
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = -capsuleStart)
                    .widthIn(max = maxWidth + capsuleStart - endRoom)
                    .heightIn(min = FtwLayout.TopBarHeight)
                    .glass(cornerRadius = FtwLayout.TopBarHeight / 2)
                    .clip(CircleShape),
            ) {
                if (onBack != null) BackButton(onBack, glass = true)
                Box(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .padding(start = if (onBack != null) 0.dp else GlassTitlePad, end = GlassTitlePad),
                ) { title() }
            }
        } else {
            if (onBack != null) {
                Box(Modifier.align(Alignment.CenterStart).offset(x = -FtwLayout.BackPull)) {
                    BackButton(onBack, glass = false)
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxWidth()
                    .padding(
                        start = if (onBack != null) FtwLayout.TitleStart else FtwLayout.TextInset,
                        end = endRoom,
                    ),
            ) { title() }
        }
        trailing?.let {
            Box(modifier = Modifier.align(Alignment.CenterEnd)) { it() }
        }
    }
}

private val GlassTitlePad = 16.dp

@Composable
private fun BackButton(onBack: () -> Unit, glass: Boolean) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .then(if (glass) Modifier.glassPress(source, pressedScale = 1.12f) else Modifier)
            .size(FtwLayout.BackButton)
            .clip(CircleShape)
            .then(
                if (glass) {
                    Modifier.clickable(source, indication = null, onClickLabel = "Back", role = Role.Button, onClick = onBack)
                } else {
                    Modifier.clickable(onClickLabel = "Back", role = Role.Button, onClick = onBack)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_hi_back),
            contentDescription = "Back",
            tint = FtwTheme.colors.primary.copy(alpha = 0.7f),
            modifier = Modifier.size(FtwLayout.BackIcon),
        )
    }
}
