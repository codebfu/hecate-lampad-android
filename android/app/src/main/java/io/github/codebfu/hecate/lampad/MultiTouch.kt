// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import org.json.JSONObject
import kotlin.math.cos
import kotlin.math.sin

/** One finger of a gesture: a path in screen pixels, started after [startMs], lasting [durationMs]. */
data class Stroke(val points: List<Pair<Float, Float>>, val startMs: Long, val durationMs: Long)

/** Multi-touch geometry and parameter validation (pure, unit-tested). */
object MultiTouch {
    /** `GestureDescription.getMaxStrokeCount()` and `getMaxGestureDuration()`. */
    const val MAX_STROKES = 10
    const val MAX_GESTURE_MS = 60_000L
    const val MAX_POINTS = 100
    const val DEFAULT_PINCH_MS = 400L

    /**
     * Two fingers moving symmetrically around ([cx], [cy]) along an axis at
     * [angleDegrees] (0 = horizontal), from [startDistance] to [endDistance]
     * pixels apart.
     */
    fun pinch(
        cx: Float,
        cy: Float,
        startDistance: Float,
        endDistance: Float,
        angleDegrees: Double,
        durationMs: Long,
    ): List<Stroke> {
        require(startDistance >= 1f && endDistance >= 1f) { "start_distance and end_distance must be >= 1" }
        require(durationMs in 50..10_000) { "duration_ms must be between 50 and 10000" }
        val radians = Math.toRadians(angleDegrees)
        val ux = cos(radians).toFloat()
        val uy = sin(radians).toFloat()
        fun finger(sign: Float) = Stroke(
            listOf(
                (cx + sign * ux * startDistance / 2) to (cy + sign * uy * startDistance / 2),
                (cx + sign * ux * endDistance / 2) to (cy + sign * uy * endDistance / 2),
            ),
            0,
            durationMs,
        )
        return listOf(finger(-1f), finger(1f))
    }

    /** Parse and validate `android.gesture` params (`strokes`). */
    fun parseGesture(params: JSONObject): List<Stroke> {
        val strokes = params.optJSONArray("strokes") ?: throw IllegalArgumentException("strokes required")
        require(strokes.length() in 1..MAX_STROKES) { "strokes must contain 1 to $MAX_STROKES fingers" }
        return (0 until strokes.length()).map { index ->
            val stroke = strokes.optJSONObject(index) ?: throw IllegalArgumentException("strokes[$index] must be an object")
            val points = stroke.optJSONArray("points") ?: throw IllegalArgumentException("strokes[$index].points required")
            require(points.length() in 1..MAX_POINTS) { "strokes[$index].points must contain 1 to $MAX_POINTS points" }
            val path = (0 until points.length()).map { p ->
                val point = points.optJSONObject(p) ?: throw IllegalArgumentException("strokes[$index].points[$p] must be an object")
                require(point.has("x") && point.has("y")) { "strokes[$index].points[$p] needs x and y" }
                point.getDouble("x").toFloat() to point.getDouble("y").toFloat()
            }
            val start = stroke.optLong("start_ms", 0)
            require(stroke.has("duration_ms")) { "strokes[$index].duration_ms required" }
            val duration = stroke.getLong("duration_ms")
            require(start >= 0) { "strokes[$index].start_ms must be >= 0" }
            require(duration >= 1) { "strokes[$index].duration_ms must be >= 1" }
            require(start + duration <= MAX_GESTURE_MS) {
                "strokes[$index] ends after ${start + duration} ms; a gesture lasts at most $MAX_GESTURE_MS ms"
            }
            Stroke(path, start, duration)
        }
    }

    /** Keep every point on screen; returns the strokes and whether any point moved. */
    fun clamp(strokes: List<Stroke>, width: Int, height: Int): Pair<List<Stroke>, Boolean> {
        var clamped = false
        val maxX = (width - 1).toFloat()
        val maxY = (height - 1).toFloat()
        val result = strokes.map { stroke ->
            stroke.copy(
                points = stroke.points.map { (x, y) ->
                    val cx = x.coerceIn(0f, maxX)
                    val cy = y.coerceIn(0f, maxY)
                    if (cx != x || cy != y) clamped = true
                    cx to cy
                },
            )
        }
        return result to clamped
    }
}
