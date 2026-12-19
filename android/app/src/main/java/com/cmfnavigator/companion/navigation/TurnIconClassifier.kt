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
 * The core [classifyGrid] operates on normalized 32x32 boolean grids so it can be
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

    /** Converts an Android [Bitmap] into normalized 32x32 foreground grids and classifies it. */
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

        fun luma(px: Int): Int {
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            return (r * 299 + g * 587 + b * 114) / 1000
        }

        // Strict foreground: bright active arrow path
        fun isBrightFg(px: Int): Boolean {
            val a = (px ushr 24) and 0xFF
            if (a < 96) return false
            val l = luma(px)
            return if (lightBg) l < 140 else l > 150
        }

        // Soft foreground: includes translucent/dim gray roundabout ring drawn by Google Maps
        fun isSoftFg(px: Int): Boolean {
            val a = (px ushr 24) and 0xFF
            if (a < 32) return false
            val l = luma(px)
            return if (lightBg) l < 215 else l > 50
        }

        // Bounding box of bright foreground (active path)
        val brightBox = findBounds(pixels, w, h, ::isBrightFg) ?: return null
        val brightGrid = downsampleBox(pixels, w, brightBox, ::isBrightFg)

        // Bounding box of soft foreground (active path + dim roundabout circle)
        val softBox = findBounds(pixels, w, h, ::isSoftFg)
        val softGrid = if (softBox != null) downsampleBox(pixels, w, softBox, ::isSoftFg) else brightGrid

        return classifyGrid(brightGrid, softGrid)
    }

    private data class Bounds(val minX: Int, val minY: Int, val maxX: Int, val maxY: Int)

    private fun findBounds(pixels: IntArray, w: Int, h: Int, pred: (Int) -> Boolean): Bounds? {
        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                if (pred(pixels[rowOff + x])) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        val bw = maxX - minX + 1
        val bh = maxY - minY + 1
        return if (bw >= 4 && bh >= 4) Bounds(minX, minY, maxX, maxY) else null
    }

    /**
     * Downsamples a bounding box into a 32x32 boolean grid using box-OR sampling so thin
     * 1-2px roundabout rings never break apart into disconnected pixels.
     */
    private fun downsampleBox(
        pixels: IntArray,
        w: Int,
        box: Bounds,
        pred: (Int) -> Boolean,
    ): Array<BooleanArray> {
        val bw = box.maxX - box.minX + 1
        val bh = box.maxY - box.minY + 1
        val grid = Array(GRID_SIZE) { BooleanArray(GRID_SIZE) }
        for (gy in 0 until GRID_SIZE) {
            val sy0 = box.minY + (gy * bh) / GRID_SIZE
            val sy1 = (box.minY + ((gy + 1) * bh) / GRID_SIZE - 1).coerceAtLeast(sy0).coerceAtMost(box.maxY)
            for (gx in 0 until GRID_SIZE) {
                val sx0 = box.minX + (gx * bw) / GRID_SIZE
                val sx1 = (box.minX + ((gx + 1) * bw) / GRID_SIZE - 1).coerceAtLeast(sx0).coerceAtMost(box.maxX)
                var hit = false
                loop@ for (sy in sy0..sy1) {
                    val rowOff = sy * w
                    for (sx in sx0..sx1) {
                        if (pred(pixels[rowOff + sx])) {
                            hit = true
                            break@loop
                        }
                    }
                }
                grid[gy][gx] = hit
            }
        }
        return grid
    }

    /**
     * Pure-Kotlin geometric classifier over a bounding-box-normalized 32x32 binary arrow grid.
     * [softGrid] optionally includes dim/translucent pixels (e.g., Google Maps' inactive roundabout ring).
     */
    fun classifyGrid(
        grid: Array<BooleanArray>,
        softGrid: Array<BooleanArray> = grid,
    ): Maneuver? {
        require(grid.size == GRID_SIZE && grid[0].size == GRID_SIZE)

        // 1. Roundabout check FIRST on softGrid (which preserves the dim gray ring) as well as bright grid
        if (looksLikeRoundabout(softGrid) || (softGrid !== grid && looksLikeRoundabout(grid))) {
            return Maneuver.ROUNDABOUT
        }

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

        // 2. Check for U-turn: two distinct vertical stems in the lower half + arch across top
        val uTurn = detectUTurn(grid)
        if (uTurn != null) return uTurn

        // 3. Check for Sharp Left / Sharp Right: stem + downward-angled arrowhead tip
        val sharp = detectSharpTurn(grid, botMeanX)
        if (sharp != null) return sharp

        // 4. Straight arrow: horizontally symmetric, bottom stem near center (12.5..18.5), narrow bottom stem
        val lrAsym = abs(leftHalf - rightHalf).toDouble() / total
        val topAsym = abs(topLeft - topRight).toDouble() / (topLeft + topRight).coerceAtLeast(1)
        val botSpan = rowSpan(grid, 24..30)
        if (lrAsym < 0.14 && topAsym < 0.18 && botMeanX in 12.5..18.5 && botSpan <= 12) {
            return Maneuver.STRAIGHT
        }

        // 5. Distinguish 90-degree Left/Right vs Slight Left/Right (45-degree diagonal):
        //    In a tight 32x32 bounding box:
        //    - Slight Left: tip sits at the top-left corner (x=0..6, y=0..6), far-left edge (x=0..4)
        //      has meanY < 9.5, and there is NO long horizontal crossbar across y=8..16.
        //    - 90-deg Left: far-left tip (x=0..4) sits at mid-height (meanY >= 9.5) and there IS
        //      a long horizontal shaft (span >= 18) in y=7..16.
        val meanX = sumX / total
        val goesLeft = (meanX < botMeanX - 1.2) || (topLeft > topRight + 10)
        val goesRight = (meanX > botMeanX + 1.2) || (topRight > topLeft + 10)

        val hasHorizontalBar = (7..16).any { y ->
            horizontalSegments(grid[y]).any { (it.last - it.first) >= 18 }
        }

        if (goesLeft && !goesRight) {
            val topLeftCorner = countBox(grid, 0..7, 0..7)
            val farLeftMeanY = meanYInColumns(grid, 0..4)
            val isSlight = topLeftCorner >= 6 &&
                (farLeftMeanY != null && farLeftMeanY < 11.5) &&
                !hasHorizontalBar
            return if (isSlight) Maneuver.SLIGHT_LEFT else Maneuver.LEFT
        }
        if (goesRight && !goesLeft) {
            val topRightCorner = countBox(grid, 24..31, 0..7)
            val farRightMeanY = meanYInColumns(grid, 27..31)
            val isSlight = topRightCorner >= 6 &&
                (farRightMeanY != null && farRightMeanY < 11.5) &&
                !hasHorizontalBar
            return if (isSlight) Maneuver.SLIGHT_RIGHT else Maneuver.RIGHT
        }

        return Maneuver.STRAIGHT
    }

    /**
     * Topologically detects an enclosed hollow ring (roundabout).
     * First applies a 1-pixel morphological closing to seal any 1-2px gap in thin rings
     * without ever closing the wide (>= 6px) gap of a U-turn, then flood-fills from the border.
     */
    private fun looksLikeRoundabout(grid: Array<BooleanArray>): Boolean {
        if (hasCentralHole(grid)) return true
        // Seal 1px cracks via morphological close (dilate 1px on 4-neighbors -> erode 1px)
        val closed = morphClose1(grid)
        return hasCentralHole(closed)
    }

    private fun hasCentralHole(grid: Array<BooleanArray>): Boolean {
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
        var sumX = 0
        var sumY = 0
        for (y in 4 until GRID_SIZE - 4) {
            for (x in 4 until GRID_SIZE - 4) {
                if (!grid[y][x] && !visited[y][x]) {
                    holePixels++
                    sumX += x
                    sumY += y
                }
            }
        }
        if (holePixels < 10) return false
        val meanX = sumX.toDouble() / holePixels
        val meanY = sumY.toDouble() / holePixels
        return meanX in 5.0..26.0 && meanY in 5.0..26.0
    }

    private fun morphClose1(grid: Array<BooleanArray>): Array<BooleanArray> {
        val dilated = Array(GRID_SIZE) { BooleanArray(GRID_SIZE) }
        for (y in 0 until GRID_SIZE) {
            for (x in 0 until GRID_SIZE) {
                if (grid[y][x] ||
                    (x > 0 && grid[y][x - 1]) ||
                    (x + 1 < GRID_SIZE && grid[y][x + 1]) ||
                    (y > 0 && grid[y - 1][x]) ||
                    (y + 1 < GRID_SIZE && grid[y + 1][x])
                ) {
                    dilated[y][x] = true
                }
            }
        }
        val eroded = Array(GRID_SIZE) { BooleanArray(GRID_SIZE) }
        for (y in 1 until GRID_SIZE - 1) {
            for (x in 1 until GRID_SIZE - 1) {
                eroded[y][x] = dilated[y][x] &&
                    dilated[y][x - 1] &&
                    dilated[y][x + 1] &&
                    dilated[y - 1][x] &&
                    dilated[y + 1][x]
            }
        }
        return eroded
    }

    private fun detectUTurn(grid: Array<BooleanArray>): Maneuver? {
        // U-turn has 2 separate vertical legs in the lower half (y = 16..27) and a top arch (y = 0..6)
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
            return if (leftLegMass >= rightLegMass) Maneuver.UTURN_LEFT else Maneuver.UTURN_RIGHT
        }
        return null
    }

    private fun detectSharpTurn(grid: Array<BooleanArray>, botMeanX: Double): Maneuver? {
        val bottomSingle = horizontalSegments(grid[29]).size == 1 && horizontalSegments(grid[30]).size == 1
        if (!bottomSingle) return null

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

    private fun meanYInColumns(grid: Array<BooleanArray>, xs: IntRange): Double? {
        var sum = 0
        var count = 0
        for (y in 0 until GRID_SIZE) {
            for (x in xs) {
                if (grid[y][x]) {
                    sum += y
                    count++
                }
            }
        }
        return if (count > 0) sum.toDouble() / count else null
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
