package org.schabi.parakeetype.bubble

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.PI
import kotlin.math.sin

/** Below this the microphone hears a room, not a voice. */
private const val QUIET_LEVEL = 0.28f
private const val LOUD_LEVEL = 0.78f

/** Turns a microphone level (0..1) into how far the line swings (0..1): flat while it is quiet. */
fun voiceStrength(level: Float): Float = ((level - QUIET_LEVEL) / (LOUD_LEVEL - QUIET_LEVEL)).coerceIn(0f, 1f)

/** From here down the swing is less than a pixel, so the line counts as flat. */
private const val FLAT = 0.01f

private const val ROLLS_PER_SECOND = 1.1f
private const val POINTS = 48

/**
 * A line that rolls and swells with [strength] (0..1). In silence it lies flat and nothing is
 * drawn any more. With [rolling] off it still swells, but does not move along.
 */
@Composable
fun VoiceLine(strength: () -> Float, color: Color, rolling: Boolean, modifier: Modifier = Modifier) {
    var phase by remember { mutableFloatStateOf(0f) }
    if (rolling) {
        LaunchedEffect(Unit) {
            snapshotFlow { strength() > FLAT }.collectLatest { moving ->
                var last = 0L
                while (moving) withFrameNanos { now ->
                    if (last != 0L) phase = (phase + (now - last) / 1e9f * ROLLS_PER_SECOND) % 1f
                    last = now
                }
            }
        }
    }
    val path = remember { Path() }
    Canvas(modifier) {
        val swing = strength().takeIf { it > FLAT } ?: 0f
        val thickness = 3.dp.toPx()
        val middle = size.height / 2
        val style = Stroke(thickness, cap = StrokeCap.Round, join = StrokeJoin.Round)
        if (swing == 0f) {
            drawLine(color, Offset(thickness / 2, middle), Offset(size.width - thickness / 2, middle), thickness, StrokeCap.Round)
            return@Canvas
        }
        path.rewind()
        for (i in 0..POINTS) {
            val along = i / POINTS.toFloat()
            // Both waves start over with the phase, so the roll has no seam. The ends stay put.
            val wave = 0.7 * sin(2 * PI * (2 * along - phase)) + 0.3 * sin(2 * PI * (3 * along - 2 * phase))
            val y = middle + (middle - thickness / 2) * swing * wave.toFloat() * sin(PI * along).toFloat()
            val x = thickness / 2 + (size.width - thickness) * along
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = style)
    }
}
