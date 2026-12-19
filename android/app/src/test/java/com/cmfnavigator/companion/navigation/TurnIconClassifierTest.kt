package com.cmfnavigator.companion.navigation

import com.cmfnavigator.companion.protocol.Maneuver
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Test

class TurnIconClassifierTest {

    private fun newGrid() = Array(32) { BooleanArray(32) }

    private fun drawLine(g: Array<BooleanArray>, x0: Int, y0: Int, x1: Int, y1: Int, thick: Int = 2) {
        val steps = maxOf(abs(x1 - x0), abs(y1 - y0)).coerceAtLeast(1)
        for (i in 0..steps) {
            val x = x0 + (x1 - x0) * i / steps
            val y = y0 + (y1 - y0) * i / steps
            for (dy in -thick..thick) {
                for (dx in -thick..thick) {
                    val xx = x + dx
                    val yy = y + dy
                    if (xx in 0..31 && yy in 0..31) g[yy][xx] = true
                }
            }
        }
    }

    @Test
    fun `classifies straight arrow`() {
        val g = newGrid()
        drawLine(g, 16, 30, 16, 4, 2)
        drawLine(g, 16, 2, 7, 11, 2)
        drawLine(g, 16, 2, 25, 11, 2)
        assertEquals(Maneuver.STRAIGHT, TurnIconClassifier.classifyGrid(g))
    }

    @Test
    fun `classifies 90-degree left and right turns`() {
        val left = newGrid()
        drawLine(left, 23, 30, 23, 11, 2)
        drawLine(left, 23, 11, 3, 11, 2)
        drawLine(left, 2, 11, 10, 4, 2)
        drawLine(left, 2, 11, 10, 18, 2)
        assertEquals(Maneuver.LEFT, TurnIconClassifier.classifyGrid(left))

        val right = newGrid()
        drawLine(right, 8, 30, 8, 11, 2)
        drawLine(right, 8, 11, 28, 11, 2)
        drawLine(right, 29, 11, 21, 4, 2)
        drawLine(right, 29, 11, 21, 18, 2)
        assertEquals(Maneuver.RIGHT, TurnIconClassifier.classifyGrid(right))
    }

    @Test
    fun `classifies slight left and slight right turns`() {
        val sLeft = newGrid()
        drawLine(sLeft, 18, 30, 18, 16, 2)
        drawLine(sLeft, 18, 16, 5, 3, 2)
        drawLine(sLeft, 3, 2, 12, 3, 2)
        drawLine(sLeft, 3, 2, 4, 11, 2)
        assertEquals(Maneuver.SLIGHT_LEFT, TurnIconClassifier.classifyGrid(sLeft))

        val sRight = newGrid()
        drawLine(sRight, 13, 30, 13, 16, 2)
        drawLine(sRight, 13, 16, 26, 3, 2)
        drawLine(sRight, 28, 2, 19, 3, 2)
        drawLine(sRight, 28, 2, 27, 11, 2)
        assertEquals(Maneuver.SLIGHT_RIGHT, TurnIconClassifier.classifyGrid(sRight))
    }

    @Test
    fun `classifies sharp left and sharp right turns`() {
        val shLeft = newGrid()
        drawLine(shLeft, 24, 30, 24, 6, 2)
        drawLine(shLeft, 24, 6, 6, 20, 2)
        drawLine(shLeft, 5, 21, 5, 13, 2)
        drawLine(shLeft, 5, 21, 13, 21, 2)
        assertEquals(Maneuver.SHARP_LEFT, TurnIconClassifier.classifyGrid(shLeft))

        val shRight = newGrid()
        drawLine(shRight, 7, 30, 7, 6, 2)
        drawLine(shRight, 7, 6, 25, 20, 2)
        drawLine(shRight, 26, 21, 26, 13, 2)
        drawLine(shRight, 26, 21, 18, 21, 2)
        assertEquals(Maneuver.SHARP_RIGHT, TurnIconClassifier.classifyGrid(shRight))
    }

    @Test
    fun `classifies u-turn`() {
        val u = newGrid()
        drawLine(u, 24, 30, 24, 8, 2)
        drawLine(u, 24, 5, 8, 5, 2)
        drawLine(u, 8, 8, 8, 23, 2)
        drawLine(u, 8, 24, 2, 18, 2)
        drawLine(u, 8, 24, 14, 18, 2)
        assertEquals(Maneuver.UTURN_LEFT, TurnIconClassifier.classifyGrid(u))
    }

    @Test
    fun `classifies roundabout`() {
        val r = newGrid()
        for (y in 0..31) {
            for (x in 0..31) {
                val d = hypot((x - 16).toDouble(), (y - 16).toDouble())
                if (d in 6.5..9.5) r[y][x] = true
            }
        }
        drawLine(r, 16, 25, 16, 31, 2)
        drawLine(r, 16, 7, 16, 2, 2)
        drawLine(r, 16, 1, 10, 6, 1)
        drawLine(r, 16, 1, 22, 6, 1)
        assertEquals(Maneuver.ROUNDABOUT, TurnIconClassifier.classifyGrid(r))
    }

    @Test
    fun `classifies tight-cropped slight left and slight right with edge-flush stem`() {
        // Real Google Maps slight_left has its vertical stem flush to the right edge (botMeanX ~ 24)
        val sLeft = newGrid()
        drawLine(sLeft, 24, 30, 24, 15, 2)
        drawLine(sLeft, 24, 15, 4, 3, 2)
        drawLine(sLeft, 2, 2, 13, 2, 2)
        drawLine(sLeft, 2, 2, 2, 11, 2)
        assertEquals(Maneuver.SLIGHT_LEFT, TurnIconClassifier.classifyGrid(sLeft))

        // Real Google Maps slight_right has its vertical stem flush to the left edge (botMeanX ~ 7)
        val sRight = newGrid()
        drawLine(sRight, 7, 30, 7, 15, 2)
        drawLine(sRight, 7, 15, 27, 3, 2)
        drawLine(sRight, 29, 2, 18, 2, 2)
        drawLine(sRight, 29, 2, 29, 11, 2)
        assertEquals(Maneuver.SLIGHT_RIGHT, TurnIconClassifier.classifyGrid(sRight))
    }

    @Test
    fun `classifies roundabout with dim gray ring in softGrid even when bright path looks straight`() {
        // Bright grid only has entry stem + right-side arc + straight top exit
        val bright = newGrid()
        drawLine(bright, 16, 30, 16, 23, 2)
        drawLine(bright, 16, 9, 16, 2, 2)
        drawLine(bright, 16, 1, 10, 7, 1)
        drawLine(bright, 16, 1, 22, 7, 1)

        // Soft grid includes the dim gray inactive left side of the ring (with a 1px gap)
        val soft = newGrid()
        for (y in 0..31) {
            for (x in 0..31) {
                val d = hypot((x - 16).toDouble(), (y - 16).toDouble())
                if (d in 6.5..9.0 && !(x == 8 && y == 16)) soft[y][x] = true
            }
        }
        drawLine(soft, 16, 25, 16, 31, 2)
        drawLine(soft, 16, 7, 16, 2, 2)
        assertEquals(Maneuver.ROUNDABOUT, TurnIconClassifier.classifyGrid(bright, soft))
    }
}
