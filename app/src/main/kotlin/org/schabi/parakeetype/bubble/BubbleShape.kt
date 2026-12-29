package org.schabi.parakeetype.bubble

import androidx.compose.ui.graphics.Path
import androidx.graphics.shapes.Cubic
import androidx.graphics.shapes.RoundedPolygon
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Points on the outline. Even, so none sits exactly at the top or bottom, where it is split. */
private const val POINTS = 180

private const val SAMPLES_PER_CURVE = 24

/** The angle of outline point [i], in radians clockwise from the right. */
private fun angle(i: Int): Double = 2 * PI * (i + 0.5) / POINTS

/**
 * A closed shape as its distance from the centre in every direction, where 1 is half its size.
 * Shapes in this form blend by blending the distances, so any number of springs can pull on the
 * outline at once and turn around halfway.
 */
class Silhouette(private val radii: FloatArray) {

    operator fun get(i: Int): Float = radii[i]

    /** The distance to the deepest dent. */
    val narrowest: Float = radii.min()

    companion object {
        /** Reads the outline of a Material shape, which fills the square from 0 to 1. */
        fun of(shape: RoundedPolygon): Silhouette {
            val points = shape.cubics
                .flatMap { curve -> (0 until SAMPLES_PER_CURVE).map { curve.at(it / SAMPLES_PER_CURVE.toFloat()) } }
                .map { (x, y) -> (atan2(y - 0.5, x - 0.5) + 2 * PI) % (2 * PI) to 2 * hypot(x - 0.5, y - 0.5) }
                .sortedBy { it.first }
            return Silhouette(FloatArray(POINTS) { i ->
                val angle = angle(i)
                val next = points.firstOrNull { it.first >= angle } ?: points.first().let { it.first + 2 * PI to it.second }
                val previous = points.lastOrNull { it.first < angle } ?: points.last().let { it.first - 2 * PI to it.second }
                val along = (angle - previous.first) / (next.first - previous.first)
                (previous.second + (next.second - previous.second) * along).toFloat()
            })
        }

        private fun Cubic.at(t: Float): Pair<Double, Double> {
            val u = 1 - t
            fun mix(p0: Float, p1: Float, p2: Float, p3: Float): Double =
                (u * u * u * p0 + 3 * u * u * t * p1 + 3 * u * t * t * p2 + t * t * t * p3).toDouble()
            return mix(anchor0X, control0X, control1X, anchor1X) to mix(anchor0Y, control0Y, control1Y, anchor1Y)
        }
    }
}

/**
 * The bubble's outline at one moment. All sizes in pixels, in the window.
 *
 * @param round 0 is the scalloped button, 1 has the round ends of the recorder.
 * @param press How far a finger squashes the button into a rounded square, 0..1.
 * @param width The visible width; more than [height] pulls the two halves apart.
 */
data class BubbleOutline(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    val round: Float,
    val press: Float,
) {
    fun addTo(path: Path, scallop: Silhouette, square: Silhouette) {
        // While a spring swings through, the shape may get a bit smaller than a circle.
        val size = minOf(width, height) * (1 - PRESS_SHRINK * press)
        val apart = (width - minOf(width, height)) / 2
        val centerX = left + width / 2
        val centerY = top + height / 2
        val squash = press * (1 - round)
        for (i in 0 until POINTS) {
            val radius = size / 2 *
                (scallop[i] + (1 - scallop[i]) * round + (square[i] - scallop[i]) * squash)
            val angle = angle(i)
            val x = centerX + radius * cos(angle).toFloat() + if (cos(angle) > 0) apart else -apart
            val y = centerY + radius * sin(angle).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
    }

    private companion object {
        const val PRESS_SHRINK = 0.08f
    }
}
