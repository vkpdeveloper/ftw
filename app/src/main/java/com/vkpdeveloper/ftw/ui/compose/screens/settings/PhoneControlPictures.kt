package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText

/*
 * Small drawings of Android's own screens for Control from computers and for
 * Updates, so the person sees what to tap before they leave ftw. Drawn in the theme's ink, not
 * screenshots: they stay generic, and work in light, dark and e-ink.
 */

/** Android's Accessibility list with ftw's two entries; [pick] is ringed with its switch on. */
@Composable
internal fun AccessibilityListPicture(pick: String, other: String) {
    PictureFrame(
        title = "Accessibility",
        description = "Picture of Android's Accessibility settings. Turn on $pick. Leave $other as it is.",
    ) {
        PictureCaption("Downloaded apps")
        PictureRow(other, sub = "Not needed for this", on = false, picked = false)
        Spacer(Modifier.height(4.dp))
        PictureRow(pick, sub = "Turn on this one", on = true, picked = true)
    }
}

/** App info for [app], its ⋮ menu open on Allow restricted settings. */
@Composable
internal fun RestrictedSettingsPicture(app: String) {
    val ink = FtwTheme.colors.primary
    PictureFrame(
        title = "App info",
        description = "Picture of Android's App info for $app. Tap the three dots menu at the top, then Allow restricted settings.",
        trailing = {
            Box(
                Modifier
                    .size(26.dp)
                    .border(2.dp, ink, CircleShape),
                contentAlignment = Alignment.Center,
            ) { FtwText(text = "⋮", style = pictureStyle(), color = ink) }
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(ink.copy(alpha = 0.15f)),
            )
            Spacer(Modifier.width(8.dp))
            FtwText(text = app, style = pictureStyle(), color = ink.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(6.dp))
        Column(
            Modifier
                .align(Alignment.End)
                .widthIn(max = 220.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(ink.copy(alpha = 0.06f))
                .border(1.dp, ink.copy(alpha = 0.15f), RoundedCornerShape(10.dp))
                .padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // Whatever else the menu holds, left blank so no phone's own wording is guessed.
            Box(
                Modifier
                    .padding(horizontal = 6.dp, vertical = 6.dp)
                    .width(90.dp)
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(ink.copy(alpha = 0.15f)),
            )
            FtwText(
                text = "Allow restricted settings",
                style = pictureStyle().copy(fontWeight = FontWeight.Bold),
                color = ink,
                maxLines = 1,
                modifier = Modifier
                    .border(2.dp, ink, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}

/**
 * Android's Install unknown apps page for [app] ([screen] and [toggle] are
 * Android's own words for it, in the person's language), its switch on and ringed.
 */
@Composable
internal fun InstallUnknownAppsPicture(app: String, screen: String, toggle: String) {
    val ink = FtwTheme.colors.primary
    PictureFrame(title = screen, description = "$screen. $app. $toggle.") {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 10.dp, bottom = 6.dp)) {
            Box(
                Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(ink.copy(alpha = 0.15f)),
            )
            Spacer(Modifier.width(8.dp))
            FtwText(text = app, style = pictureStyle(), color = ink.copy(alpha = 0.6f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        PictureRow(toggle, sub = null, on = true, picked = true)
    }
}

@Composable
private fun PictureFrame(
    title: String,
    description: String,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val ink = FtwTheme.colors.primary
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = description }
            .clip(shape)
            .background(ink.copy(alpha = 0.03f))
            .border(1.dp, ink.copy(alpha = 0.18f), shape)
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FtwText(text = "‹", style = pictureStyle(), color = ink.copy(alpha = 0.5f))
            Spacer(Modifier.width(8.dp))
            FtwText(
                text = title,
                style = pictureStyle().copy(fontWeight = FontWeight.Bold),
                color = ink,
                modifier = Modifier.weight(1f),
            )
            trailing?.invoke()
        }
        Spacer(Modifier.height(8.dp))
        content()
    }
}

@Composable
private fun PictureCaption(text: String) {
    FtwText(
        text = text,
        style = pictureStyle().copy(fontSize = pictureStyle().fontSize * 0.85f),
        color = FtwTheme.colors.primary.copy(alpha = 0.45f),
        modifier = Modifier.padding(start = 10.dp, bottom = 4.dp),
    )
}

@Composable
private fun PictureRow(label: String, sub: String?, on: Boolean, picked: Boolean) {
    val ink = FtwTheme.colors.primary
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (picked) Modifier.border(2.dp, ink, shape) else Modifier)
            .clip(shape)
            .background(if (picked) ink.copy(alpha = 0.07f) else Color.Transparent)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            FtwText(
                text = label,
                style = if (picked) pictureStyle().copy(fontWeight = FontWeight.Bold) else pictureStyle(),
                color = if (picked) ink else ink.copy(alpha = 0.45f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (sub != null) {
                FtwText(
                    text = sub,
                    style = pictureStyle().copy(fontSize = pictureStyle().fontSize * 0.85f),
                    color = ink.copy(alpha = if (picked) 0.7f else 0.35f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        PictureSwitch(on = on, faded = !picked)
    }
}

/** A switch drawn in ink: filled and to the right when on. */
@Composable
private fun PictureSwitch(on: Boolean, faded: Boolean) {
    val ink = FtwTheme.colors.primary
    val strength = if (faded) 0.4f else 1f
    Box(
        modifier = Modifier
            .width(32.dp)
            .height(18.dp)
            .clip(CircleShape)
            .background(if (on) ink.copy(alpha = strength) else ink.copy(alpha = 0.12f))
            .border(1.dp, ink.copy(alpha = 0.3f * strength), CircleShape)
            .padding(2.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .size(14.dp)
                .clip(CircleShape)
                .background(if (on) FtwTheme.colors.primaryInverse else ink.copy(alpha = 0.4f * strength)),
        )
    }
}

@Composable
private fun pictureStyle(): TextStyle = subStyle()
