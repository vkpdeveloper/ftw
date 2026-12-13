package com.vkpdeveloper.ftw.ui.compose.screens.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTextSize
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import com.vkpdeveloper.ftw.ui.compose.widgets.FtwText
import kotlin.math.roundToInt

/**
 * Settings > Appearance > Text size: a slider from Smaller to Larger with
 * Default (the phone's own size) in the middle, over a line drawn at the size
 * being picked. Letting go applies it everywhere, with no restart.
 */
@Composable
internal fun TextSizeControl(prefs: Prefs) {
    val current = FtwTextSize.live ?: prefs.textSizeScale
    var position by remember { mutableFloatStateOf(FtwTextSize.indexOf(current).toFloat()) }
    val index = position.roundToInt().coerceIn(FtwTextSize.STEPS.indices)
    val ink = FtwTheme.colors.primary

    SettingsCard(label = "Text size") {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp)) {
            // This page is already drawn at the current size, so the preview scales from it.
            val preview = rowStyle().let { it.copy(fontSize = it.fontSize * (FtwTextSize.STEPS[index] / current)) }
            FtwText(text = "Messages · Maps · Camera", style = preview, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Slider(
                value = position,
                onValueChange = { position = it },
                onValueChangeFinished = {
                    val step = position.roundToInt().coerceIn(FtwTextSize.STEPS.indices)
                    position = step.toFloat()
                    val scale = FtwTextSize.STEPS[step]
                    if (scale != current) FtwTextSize.select(prefs, scale)
                },
                valueRange = 0f..(FtwTextSize.STEPS.size - 1).toFloat(),
                steps = FtwTextSize.STEPS.size - 2,
                colors = SliderDefaults.colors(
                    thumbColor = ink,
                    activeTrackColor = ink.copy(alpha = 0.55f),
                    activeTickColor = ink.copy(alpha = 0.55f),
                    inactiveTrackColor = ink.copy(alpha = 0.18f),
                    inactiveTickColor = ink.copy(alpha = 0.4f),
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
                    .semantics { stateDescription = FtwTextSize.name(index) },
            )
            Box(modifier = Modifier.fillMaxWidth()) {
                val style = subStyle()
                val color = subInk()
                FtwText(text = "Smaller", style = style, color = color, modifier = Modifier.align(Alignment.CenterStart))
                FtwText(text = "Default", style = style, color = color, modifier = Modifier.align(Alignment.Center))
                FtwText(text = "Larger", style = style, color = color, modifier = Modifier.align(Alignment.CenterEnd))
            }
        }
    }
}
