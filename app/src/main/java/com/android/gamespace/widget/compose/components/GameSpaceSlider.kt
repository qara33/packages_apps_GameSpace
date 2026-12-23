package com.android.gamespace.widget.compose.components

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private const val CONTINUOUS_HAPTIC_TICKS = 20

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GameSpaceSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    enabled: Boolean = true,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val view = LocalView.current
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    val totalTicks = if (steps > 0) steps + 1 else CONTINUOUS_HAPTIC_TICKS

    fun toTick(raw: Float): Int {
        val fraction = ((raw.coerceIn(valueRange) - valueRange.start) / span).coerceIn(0f, 1f)
        return (fraction * totalTicks).roundToInt()
    }

    var lastTick by remember(valueRange, steps) { mutableIntStateOf(toTick(value)) }

    val primary = MaterialTheme.colorScheme.primary
    val colors = SliderDefaults.colors(
        thumbColor = primary,
        activeTrackColor = primary,
        inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant,
        activeTickColor = if (steps > 0) primary else Color.Unspecified,
    )
    val interactionSource = remember { MutableInteractionSource() }
    Slider(
        value = value.coerceIn(valueRange),
        onValueChange = { newValue ->
            val tick = toTick(newValue)
            if (tick != lastTick) {
                val atEdge = tick == 0 || tick == totalTicks
                val hapticType = when {
                    atEdge -> HapticFeedbackConstants.SEGMENT_TICK
                    steps > 0 -> HapticFeedbackConstants.SEGMENT_TICK
                    else -> HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
                }
                view.performHapticFeedback(hapticType)
                lastTick = tick
            }
            onValueChange(newValue)
        },
        modifier = modifier,
        enabled = enabled,
        valueRange = valueRange,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        colors = colors,
        interactionSource = interactionSource,
        thumb = {
            SliderDefaults.Thumb(
                interactionSource = interactionSource,
                colors = colors,
                enabled = enabled,
                thumbSize = DpSize(width = 5.dp, height = 35.dp),
            )
        },
    )
}
