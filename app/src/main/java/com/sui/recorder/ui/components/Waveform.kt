package com.sui.recorder.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.max

/**
 * Waveform drawn from a pre-computed peak envelope.
 *
 * The envelope comes from the native analyser (one value per bucket), so nothing
 * here touches audio: it is a pure function of `peaks`, `progress` and the
 * markers. Bars left of [progress] are drawn in the "played" color, which makes
 * it double as the player's scrubber.
 *
 * @param progress 0..1 playback position
 * @param bookmarks 0..1 marker positions
 * @param loopRange 0..1 A-B region, highlighted when set
 * @param onSeekFraction tap/drag callback, null for a non-interactive preview
 */
@Composable
fun Waveform(
    peaks: List<Float>,
    modifier: Modifier = Modifier,
    progress: Float = 0f,
    bookmarks: List<Float> = emptyList(),
    loopRange: ClosedFloatingPointRange<Float>? = null,
    height: Dp = 64.dp,
    playedColor: Color = MaterialTheme.colorScheme.primary,
    idleColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    markerColor: Color = MaterialTheme.colorScheme.tertiary,
    onSeekFraction: ((Float) -> Unit)? = null,
) {
    val seek = { fraction: Float -> onSeekFraction?.invoke(fraction.coerceIn(0f, 1f)) }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .then(
                if (onSeekFraction == null) {
                    Modifier
                } else {
                    Modifier
                        .pointerInput(onSeekFraction) {
                            detectTapGestures { offset -> seek(offset.x / size.width) }
                        }
                        .pointerInput(onSeekFraction) {
                            detectHorizontalDragGestures { change, _ ->
                                seek(change.position.x / size.width)
                            }
                        }
                },
            ),
    ) {
        if (peaks.isEmpty()) return@Canvas

        val gap = size.width * 0.15f / peaks.size
        val barWidth = max(1f, (size.width - gap * (peaks.size - 1)) / peaks.size)
        val middle = size.height / 2f
        val playedX = size.width * progress.coerceIn(0f, 1f)

        loopRange?.let { range ->
            val startX = size.width * range.start.coerceIn(0f, 1f)
            val endX = size.width * range.endInclusive.coerceIn(0f, 1f)
            drawRect(
                color = playedColor.copy(alpha = 0.10f),
                topLeft = Offset(startX, 0f),
                size = Size((endX - startX).coerceAtLeast(0f), size.height),
            )
        }

        peaks.forEachIndexed { index, value ->
            val amplitude = value.coerceIn(0f, 1f)
            // A one-pixel floor keeps silence visible as a baseline instead of a gap.
            val barHeight = max(2f, size.height * amplitude)
            val x = index * (barWidth + gap)
            val color = if (x + barWidth / 2f <= playedX) playedColor else idleColor
            drawRoundRect(
                color = color,
                topLeft = Offset(x, middle - barHeight / 2f),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }

        bookmarks.forEach { marker ->
            val x = size.width * marker.coerceIn(0f, 1f)
            drawRect(
                color = markerColor,
                topLeft = Offset(x - 1.dp.toPx() / 2f, 0f),
                size = Size(1.dp.toPx(), size.height),
            )
        }
    }
}
