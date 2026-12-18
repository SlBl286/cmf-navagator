package com.cmfnavigator.companion.navigation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import com.cmfnavigator.companion.protocol.Maneuver
import kotlin.math.abs

/**
 * Classifies Google Maps navigation notification `largeIcon` turn arrows into [Maneuver].
 *
 * The core [classifyGrid] operates on a normalized 32x32 boolean foreground grid so it can be
 * unit-tested directly on the JVM without Robolectric or native Android bitmaps.
 */
object TurnIconClassifier {
    const val GRID_SIZE = 32

    /** Extracts a [Bitmap] from a notification [Icon] and classifies its turn arrow. */
    fun classifyIcon(context: Context, icon: Icon?): Maneuver? {
        if (icon == null) return null
        val drawable = runCatching { icon.loadDrawable(context) }.getOrNull() ?: return null
        val w = drawable.intrinsicWidth.coerceIn(1, 256)
        val h = drawable.intrinsicHeight.coerceIn(1, 256)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        return try {
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, w, h)
            drawable.draw(canvas)
            classifyBitmap(bmp)
        } finally {
            bmp.recycle()
        }
    }

    /** Converts an Android [Bitmap] into a normalized 32x32 foreground grid and classifies it. */
    fun classifyBitmap(bitmap: Bitmap): Maneuver? {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 8 || h < 8) return null

        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        // Determine if background is light or dark/transparent by sampling corners
        val corners = listOf(
            pixels[0],
            pixels[w - 1],
            pixels[(h - 1) * w],
            pixels[(h - 1) * w + (w - 1)],
        )
        val lightBg = corners.count { isOpaqueLight(it) } >= 3

        fun isFg(px: Int): Boolean {
            val a = (px ushr 24) and 0xFF
            if (a < 96) return false
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val luma = (r * 299 + g * 587 + b * 114) / 1000
            return if (lightBg) luma < 140 else luma > 150
        }

        // Find tight bounding box of foreground pixels
        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                if (isFg(pixels[rowOff + x])) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        val bw = maxX - minX + 1
        val bh = maxY - minY + 1
        if (bw < 4 || bh < 4) return null

        // Downsample bounding box into a normalized 32x32 boolean grid
        val grid = Array(GRID_SIZE) { BooleanArray(GRID_SIZE) }
        for (gy in 0 until GRID_SIZE) {
            val sy = minY + (gy * bh) / GRID_SIZE
            val rowOff = sy * w
            for (gx in 0 until GRID_SIZE) {
                val sx = minX + (gx * bw) / GRID_SIZE
                grid[gy][gx] = isFg(pixels[rowOff + sx])
            }
        }
        return classifyGrid(grid)
    }

    /**
     * Pure-Kotlin geometric classifier over a bounding-box-normalized 32x32 binary arrow grid.
     */
    fun classifyGrid(grid: Array<BooleanArray>): Maneuver? {
        require(grid.size == GRID_SIZE && grid[0].size == GRID_SIZE)

        var total = 0
        var sumX = 0.0
        var leftHalf = 0
        var rightHalf = 0
        var topLeft = 0
        var topRight = 0
        var botSumX = 0.0
        var botCount = 0

        for (y in 0 until GRID_SIZE) {
            for (x in 0 until GRID_SIZE) {
                if (!grid[y][x]) continue
                total++
                sumX += x
                if (x < 16) leftHalf++ else rightHalf++
                if (y < 14) {
                    if (x < 16) topLeft++ else topRight++
                }
                if (y >= 22) {
                    botSumX += x
                    botCount++
                }
            }
        }
        if (total < 24 || botCount == 0) return null

        val botMeanX = botSumX / botCount

        // 1. Check for hollow ring / roundabout in the middle band (y = 10..22)
        if (looksLikeRoundabout(grid)) {
            return Maneuver.ROUNDABOUT
        }

        // 2. Check for U-turn: two distinct vertical stems in the lower half + arch across top
        val uTurn = detectUTurn(grid)
        if (uTurn != null) return uTurn

        // 3. Check for Sharp Left / Sharp Right: two separated segments in mid-band (stem + downward tip)
        //    and stem clearly offset to one side at bottom
        val sharp = detectSharpTurn(grid, botMeanX)
        if (sharp != null) return sharp

        // 4. Straight arrow: horizontally symmetric, bottom stem near center (13..18),
        //    widest horizontal span in upper-mid (arrowhead) and narrow stem at bottom.
        val lrAsym = abs(leftHalf - rightHalf).toDouble() / total
        val topAsym = abs(topLeft - topRight).toDouble() / (topLeft + topRight).coerceAtLeast(1)
        val botSpan = rowSpan(grid, 24..30)
        if (lrAsym < 0.14 && topAsym < 0.18 && botMeanX in 12.5..18.5 && botSpan <= 12) {
            return Maneuver.STRAIGHT
        }

        // 5. Distinguish 90-degree Left/Right vs Slight Left/Right:
        //    - 90-degree turn: stem enters clearly on the opposite side (botMeanX > 18 for LEFT, < 13 for RIGHT)
        //      and arrowhead tip sits on the far side in y = 4..18.
        //    - Slight turn: stem enters closer to center/slightly offset, tip reaches top corner (y <= 3).
        val topLeftCorner = countBox(grid, 0..7, 0..5)
        val topRightCorner = countBox(grid, 24..31, 0..5)
        val farLeftMid = countBox(grid, 0..5, 6..18)
        val farRightMid = countBox(grid, 26..31, 6..18)

        // Direction is primarily determined by where the arrow goes relative to the bottom stem
        val meanX = sumX / total
        val goesLeft = (meanX < botMeanX - 1.2) || (topLeft > topRight + 10)
        val goesRight = (meanX > botMeanX + 1.2) || (topRight > topLeft + 10)

        if (goesLeft && !goesRight) {
            return if (topLeftCorner >= 8 && botMeanX < 20.5) {
                Maneuver.SLIGHT_LEFT
            } else {
                Maneuver.LEFT
            }
        }
        if (goesRight && !goesLeft) {
            return if (topRightCorner >= 8 && botMeanX > 10.5) {
                Maneuver.SLIGHT_RIGHT
            } else {
                Maneuver.RIGHT
            }
        }

        return Maneuver.STRAIGHT
    }

    /**
     * Topologically detects an enclosed hollow ring (roundabout): flood-fills all background
     * pixels reachable from the 32x32 border; any remaining unvisited background pixels form
     * an enclosed hole inside the icon.
     */
    private fun looksLikeRoundabout(grid: Array<BooleanArray>): Boolean {
        val visited = Array(GRID_SIZE) { BooleanArray(GRID_SIZE) }
        val queue = ArrayDeque<Int>()

        fun tryPush(x: Int, y: Int) {
            if (x in 0 until GRID_SIZE && y in 0 until GRID_SIZE && !grid[y][x] && !visited[y][x]) {
                visited[y][x] = true
                queue.addLast((y shl 5) or x)
            }
        }

        for (i in 0 until GRID_SIZE) {
            tryPush(i, 0)
            tryPush(i, GRID_SIZE - 1)
            tryPush(0, i)
            tryPush(GRID_SIZE - 1, i)
        }
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            val cx = cur and 31
            val cy = cur ushr 5
            tryPush(cx + 1, cy)
            tryPush(cx - 1, cy)
            tryPush(cx, cy + 1)
            tryPush(cx, cy - 1)
        }

        var holePixels = 0
        for (y in 4 until GRID_SIZE - 4) {
            for (x in 4 until GRID_SIZE - 4) {
                if (!grid[y][x] && !visited[y][x]) holePixels++
            }
        }
        return holePixels >= 16
    }

    private fun detectUTurn(grid: Array<BooleanArray>): Maneuver? {
        // U-turn has 2 separate vertical legs in the lower half (y = 18..27) and a top arch (y = 0..6)
        var twoLegRows = 0
        var leftLegMass = 0
        var rightLegMass = 0
        for (y in 16..27) {
            val segs = horizontalSegments(grid[y])
            if (segs.size >= 2) {
                val gap = segs.last().first - segs.first().last
                if (gap >= 4) {
                    twoLegRows++
                    leftLegMass += segs.first().last - segs.first().first + 1
                    rightLegMass += segs.last().last - segs.last().first + 1
                }
            }
        }
        val topConnected = (0..6).any { y ->
            val segs = horizontalSegments(grid[y])
            segs.size == 1 && (segs[0].last - segs[0].first) >= 14
        }
        if (twoLegRows >= 7 && topConnected) {
            // Arrowhead side is wider in y = 16..26
            return if (leftLegMass >= rightLegMass) Maneuver.UTURN_LEFT else Maneuver.UTURN_RIGHT
        }
        return null
    }

    private fun detectSharpTurn(grid: Array<BooleanArray>, botMeanX: Double): Maneuver? {
        // Sharp turn: single stem at bottom on one side, bends sharply back DOWN on opposite side
        // so the downward arrowhead tip reaches into y = 19..25 (unlike a 90-deg turn whose wing stays higher).
        val bottomSingle = horizontalSegments(grid[29]).size == 1 && horizontalSegments(grid[30]).size == 1
        if (!bottomSingle) return null

        // A 90-degree turn has a long horizontal crossbar in y = 8..15; a sharp turn bends diagonally down.
        val hasHorizontalBar = (8..15).any { y ->
            horizontalSegments(grid[y]).any { (it.last - it.first) >= 18 }
        }
        if (hasHorizontalBar) return null

        var midTwoSegRows = 0
        var lowTwoSegRows = 0
        for (y in 12..24) {
            val segs = horizontalSegments(grid[y])
            if (segs.size >= 2 && (segs.last().first - segs.first().last) >= 3) {
                midTwoSegRows++
                if (y >= 19) lowTwoSegRows++
            }
        }
        if (midTwoSegRows < 6 || lowTwoSegRows < 2) return null

        return when {
            botMeanX >= 18.5 -> Maneuver.SHARP_LEFT
            botMeanX <= 12.5 -> Maneuver.SHARP_RIGHT
            else -> null
        }
    }

    private fun horizontalSegments(row: BooleanArray): List<IntRange> {
        val out = mutableListOf<IntRange>()
        var start = -1
        for (x in row.indices) {
            if (row[x]) {
                if (start < 0) start = x
            } else if (start >= 0) {
                out += start until x
                start = -1
            }
        }
        if (start >= 0) out += start until row.size
        return out
    }

    private fun rowSpan(grid: Array<BooleanArray>, rows: IntRange): Int {
        var minX = GRID_SIZE
        var maxX = -1
        for (y in rows) {
            for (x in 0 until GRID_SIZE) {
                if (grid[y][x]) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                }
            }
        }
        return if (maxX >= minX) maxX - minX + 1 else 0
    }

    private fun countBox(grid: Array<BooleanArray>, xs: IntRange, ys: IntRange): Int {
        var c = 0
        for (y in ys) {
            for (x in xs) {
                if (grid[y][x]) c++
            }
        }
        return c
    }

    private fun isOpaqueLight(px: Int): Boolean {
        val a = (px ushr 24) and 0xFF
        if (a < 180) return false
        val r = (px ushr 16) and 0xFF
        val g = (px ushr 8) and 0xFF
        val b = px and 0xFF
        return (r + g + b) / 3 > 190
    }
}
