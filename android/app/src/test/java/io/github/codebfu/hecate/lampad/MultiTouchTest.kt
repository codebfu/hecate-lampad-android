// Copyright (C) 2026 Gaultier HUBERT
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.codebfu.hecate.lampad

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiTouchTest {
    private fun assertPoint(expected: Pair<Float, Float>, actual: Pair<Float, Float>) {
        assertEquals(expected.first, actual.first, 0.01f)
        assertEquals(expected.second, actual.second, 0.01f)
    }

    @Test
    fun horizontalPinchOutMovesFingersApartSymmetrically() {
        val strokes = MultiTouch.pinch(540f, 1200f, 200f, 600f, 0.0, 400)
        assertEquals(2, strokes.size)
        assertPoint(440f to 1200f, strokes[0].points.first())
        assertPoint(240f to 1200f, strokes[0].points.last())
        assertPoint(640f to 1200f, strokes[1].points.first())
        assertPoint(840f to 1200f, strokes[1].points.last())
        assertTrue(strokes.all { it.startMs == 0L && it.durationMs == 400L })
    }

    @Test
    fun verticalPinchInBringsFingersTogether() {
        val strokes = MultiTouch.pinch(500f, 1000f, 800f, 100f, 90.0, 300)
        assertPoint(500f to 600f, strokes[0].points.first())
        assertPoint(500f to 950f, strokes[0].points.last())
        assertPoint(500f to 1400f, strokes[1].points.first())
        assertPoint(500f to 1050f, strokes[1].points.last())
    }

    @Test
    fun pinchRejectsInvalidValues() {
        assertThrows(IllegalArgumentException::class.java) { MultiTouch.pinch(0f, 0f, 0f, 100f, 0.0, 400) }
        assertThrows(IllegalArgumentException::class.java) { MultiTouch.pinch(0f, 0f, 100f, 200f, 0.0, 20) }
        assertThrows(IllegalArgumentException::class.java) { MultiTouch.pinch(0f, 0f, 100f, 200f, 0.0, 20_000) }
    }

    @Test
    fun parsesMultiFingerGesture() {
        val params = JSONObject(
            """{"strokes":[
                {"points":[{"x":100,"y":1500},{"x":100,"y":500}],"duration_ms":300},
                {"points":[{"x":300,"y":1500},{"x":300,"y":500}],"start_ms":50,"duration_ms":300},
                {"points":[{"x":500,"y":800}],"duration_ms":1000}
            ]}""",
        )
        val strokes = MultiTouch.parseGesture(params)
        assertEquals(3, strokes.size)
        assertEquals(listOf(100f to 1500f, 100f to 500f), strokes[0].points)
        assertEquals(50L, strokes[1].startMs)
        assertEquals(1, strokes[2].points.size)
        assertEquals(1000L, strokes[2].durationMs)
    }

    @Test
    fun gestureValidation() {
        fun parse(json: String) = MultiTouch.parseGesture(JSONObject(json))
        val point = """{"points":[{"x":1,"y":1}],"duration_ms":10}"""
        assertThrows(IllegalArgumentException::class.java) { parse("""{}""") }
        assertThrows(IllegalArgumentException::class.java) { parse("""{"strokes":[]}""") }
        assertThrows(IllegalArgumentException::class.java) {
            parse("""{"strokes":[${List(11) { point }.joinToString(",")}]}""")
        }
        assertThrows(IllegalArgumentException::class.java) { parse("""{"strokes":[{"points":[],"duration_ms":10}]}""") }
        assertThrows(IllegalArgumentException::class.java) { parse("""{"strokes":[{"points":[{"x":1}],"duration_ms":10}]}""") }
        assertThrows(IllegalArgumentException::class.java) { parse("""{"strokes":[{"points":[{"x":1,"y":1}]}]}""") }
        assertThrows(IllegalArgumentException::class.java) {
            parse("""{"strokes":[{"points":[{"x":1,"y":1}],"start_ms":59990,"duration_ms":20}]}""")
        }
        assertEquals(10, parse("""{"strokes":[${List(10) { point }.joinToString(",")}]}""").size)
    }

    @Test
    fun clampKeepsPointsOnScreen() {
        val strokes = MultiTouch.pinch(100f, 100f, 50f, 600f, 0.0, 400)
        val (onScreen, clamped) = MultiTouch.clamp(strokes, 1080, 2400)
        assertTrue(clamped)
        assertTrue(onScreen.flatMap { it.points }.all { (x, y) -> x in 0f..1079f && y in 0f..2399f })
        val (_, untouched) = MultiTouch.clamp(MultiTouch.pinch(540f, 1200f, 50f, 600f, 0.0, 400), 1080, 2400)
        assertFalse(untouched)
    }
}
