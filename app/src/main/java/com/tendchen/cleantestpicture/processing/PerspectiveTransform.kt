package com.tendchen.cleantestpicture.processing

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Four normalized `[0f, 1f]` corner coordinates defining a paper quadrilateral
 * in clockwise order: top-left, top-right, bottom-right, bottom-left.
 */
data class PerspectiveQuad(
    val topLeft: NormalizedPoint,
    val topRight: NormalizedPoint,
    val bottomRight: NormalizedPoint,
    val bottomLeft: NormalizedPoint
) {
    fun asList(): List<NormalizedPoint> = listOf(topLeft, topRight, bottomRight, bottomLeft)

    /**
     * Returns `true` when all four corners are effectively at the image borders.
     */
    fun isFullFrame(tolerance: Float = 0.005f): Boolean {
        return topLeft.x <= tolerance && topLeft.y <= tolerance &&
            topRight.x >= 1f - tolerance && topRight.y <= tolerance &&
            bottomRight.x >= 1f - tolerance && bottomRight.y >= 1f - tolerance &&
            bottomLeft.x <= tolerance && bottomLeft.y >= 1f - tolerance
    }

    /**
     * Returns a copy with the corner at [index] (0=TL, 1=TR, 2=BR, 3=BL) updated.
     */
    fun withCorner(index: Int, point: NormalizedPoint): PerspectiveQuad {
        val clamped = NormalizedPoint(point.x.coerceIn(0f, 1f), point.y.coerceIn(0f, 1f))
        return when (index) {
            0 -> copy(topLeft = clamped)
            1 -> copy(topRight = clamped)
            2 -> copy(bottomRight = clamped)
            3 -> copy(bottomLeft = clamped)
            else -> this
        }
    }

    companion object {
        val FULL = PerspectiveQuad(
            topLeft = NormalizedPoint(0f, 0f),
            topRight = NormalizedPoint(1f, 0f),
            bottomRight = NormalizedPoint(1f, 1f),
            bottomLeft = NormalizedPoint(0f, 1f)
        )

        val DEFAULT_INSET = PerspectiveQuad(
            topLeft = NormalizedPoint(0.06f, 0.06f),
            topRight = NormalizedPoint(0.94f, 0.06f),
            bottomRight = NormalizedPoint(0.94f, 0.94f),
            bottomLeft = NormalizedPoint(0.06f, 0.94f)
        )
    }
}

/**
 * Pure-Kotlin pixel buffer result of a perspective warp.
 */
data class WarpedPixels(
    val pixels: IntArray,
    val width: Int,
    val height: Int
)

/**
 * Pure-Kotlin 2D projective homography (perspective crop & deskew) and automatic
 * exam-paper boundary detector.
 */
object PerspectiveTransform {

    /**
     * Warps [source] so the quadrilateral [quad] fills a clean rectangular bitmap
     * constrained by [maxOutputEdge].
     */
    fun warpBitmap(
        source: Bitmap,
        quad: PerspectiveQuad,
        maxOutputEdge: Int = 2480
    ): Bitmap {
        if (quad.isFullFrame()) {
            return source.copy(Bitmap.Config.ARGB_8888, false)
        }

        val safeSource = if (source.config == Bitmap.Config.ARGB_8888) {
            source
        } else {
            source.copy(Bitmap.Config.ARGB_8888, false)
        }

        val srcW = safeSource.width
        val srcH = safeSource.height
        val srcPixels = IntArray(srcW * srcH)
        safeSource.getPixels(srcPixels, 0, srcW, 0, 0, srcW, srcH)
        if (safeSource !== source) safeSource.recycle()

        val warped = warpPixels(srcPixels, srcW, srcH, quad, maxOutputEdge)
        val outBitmap = createBitmap(warped.width, warped.height, Bitmap.Config.ARGB_8888)
        outBitmap.setPixels(warped.pixels, 0, warped.width, 0, 0, warped.width, warped.height)
        return outBitmap
    }

    /**
     * Pure-Kotlin bilinear perspective warp on packed ARGB_8888 [srcPixels].
     */
    fun warpPixels(
        srcPixels: IntArray,
        srcW: Int,
        srcH: Int,
        quad: PerspectiveQuad,
        maxOutputEdge: Int = 2480
    ): WarpedPixels {
        if (srcW <= 1 || srcH <= 1 || quad.isFullFrame()) {
            return WarpedPixels(srcPixels.copyOf(), srcW, srcH)
        }

        val tlX = quad.topLeft.x * (srcW - 1)
        val tlY = quad.topLeft.y * (srcH - 1)
        val trX = quad.topRight.x * (srcW - 1)
        val trY = quad.topRight.y * (srcH - 1)
        val brX = quad.bottomRight.x * (srcW - 1)
        val brY = quad.bottomRight.y * (srcH - 1)
        val blX = quad.bottomLeft.x * (srcW - 1)
        val blY = quad.bottomLeft.y * (srcH - 1)

        val topWidth = hypot((trX - tlX).toDouble(), (trY - tlY).toDouble())
        val bottomWidth = hypot((brX - blX).toDouble(), (brY - blY).toDouble())
        val leftHeight = hypot((blX - tlX).toDouble(), (blY - tlY).toDouble())
        val rightHeight = hypot((brX - trX).toDouble(), (brY - trY).toDouble())

        var outW = max(topWidth, bottomWidth).roundToInt().coerceAtLeast(16)
        var outH = max(leftHeight, rightHeight).roundToInt().coerceAtLeast(16)

        val maxDim = max(outW, outH)
        if (maxDim > maxOutputEdge) {
            val scale = maxOutputEdge.toDouble() / maxDim.toDouble()
            outW = (outW * scale).roundToInt().coerceAtLeast(16)
            outH = (outH * scale).roundToInt().coerceAtLeast(16)
        }

        // Solve inverse homography: destination rectangle -> source quadrilateral
        val dstPts = doubleArrayOf(
            0.0, 0.0,
            (outW - 1).toDouble(), 0.0,
            (outW - 1).toDouble(), (outH - 1).toDouble(),
            0.0, (outH - 1).toDouble()
        )
        val srcPts = doubleArrayOf(
            tlX.toDouble(), tlY.toDouble(),
            trX.toDouble(), trY.toDouble(),
            brX.toDouble(), brY.toDouble(),
            blX.toDouble(), blY.toDouble()
        )

        val h = solveHomography(dstPts, srcPts)
            ?: return WarpedPixels(srcPixels.copyOf(), srcW, srcH)

        val h0 = h[0]
        val h1 = h[1]
        val h2 = h[2]
        val h3 = h[3]
        val h4 = h[4]
        val h5 = h[5]
        val h6 = h[6]
        val h7 = h[7]

        val outPixels = IntArray(outW * outH)
        val maxSrcX = srcW - 1
        val maxSrcY = srcH - 1

        var outIdx = 0
        for (v in 0 until outH) {
            val rowNumX = h1 * v + h2
            val rowNumY = h4 * v + h5
            val rowDen = h7 * v + 1.0

            for (u in 0 until outW) {
                val denom = h6 * u + rowDen
                if (abs(denom) < 1e-9) {
                    outPixels[outIdx++] = 0xFFFFFFFF.toInt()
                    continue
                }
                val sx = (h0 * u + rowNumX) / denom
                val sy = (h3 * u + rowNumY) / denom

                outPixels[outIdx++] = sampleBilinear(srcPixels, srcW, maxSrcX, maxSrcY, sx, sy)
            }
        }

        return WarpedPixels(outPixels, outW, outH)
    }

    /**
     * Solves the 3x3 projective homography matrix (with `h[8] = 1.0`) mapping
     * four 2D points [fromPts] `(x0, y0, x1, y1, x2, y2, x3, y3)` to [toPts].
     *
     * Returns `null` if the configuration is degenerate (collinear points).
     */
    internal fun solveHomography(fromPts: DoubleArray, toPts: DoubleArray): DoubleArray? {
        val a = Array(8) { DoubleArray(8) }
        val b = DoubleArray(8)

        for (i in 0 until 4) {
            val x = fromPts[i * 2]
            val y = fromPts[i * 2 + 1]
            val u = toPts[i * 2]
            val v = toPts[i * 2 + 1]

            val r1 = i * 2
            a[r1][0] = x
            a[r1][1] = y
            a[r1][2] = 1.0
            a[r1][3] = 0.0
            a[r1][4] = 0.0
            a[r1][5] = 0.0
            a[r1][6] = -u * x
            a[r1][7] = -u * y
            b[r1] = u

            val r2 = r1 + 1
            a[r2][0] = 0.0
            a[r2][1] = 0.0
            a[r2][2] = 0.0
            a[r2][3] = x
            a[r2][4] = y
            a[r2][5] = 1.0
            a[r2][6] = -v * x
            a[r2][7] = -v * y
            b[r2] = v
        }

        // Gaussian elimination with partial pivoting
        for (col in 0 until 8) {
            var pivotRow = col
            var maxVal = abs(a[col][col])
            for (row in col + 1 until 8) {
                val candidate = abs(a[row][col])
                if (candidate > maxVal) {
                    maxVal = candidate
                    pivotRow = row
                }
            }
            if (maxVal < 1e-10) return null

            if (pivotRow != col) {
                val tmpRow = a[col]
                a[col] = a[pivotRow]
                a[pivotRow] = tmpRow
                val tmpB = b[col]
                b[col] = b[pivotRow]
                b[pivotRow] = tmpB
            }

            val pivot = a[col][col]
            for (row in col + 1 until 8) {
                val factor = a[row][col] / pivot
                a[row][col] = 0.0
                for (c in col + 1 until 8) {
                    a[row][c] -= factor * a[col][c]
                }
                b[row] -= factor * b[col]
            }
        }

        // Back substitution
        val h = DoubleArray(9)
        h[8] = 1.0
        for (row in 7 downTo 0) {
            var sum = b[row]
            for (c in row + 1 until 8) {
                sum -= a[row][c] * h[c]
            }
            h[row] = sum / a[row][row]
        }
        return h
    }

    /**
     * Automatically estimates the 4 corners of a bright exam sheet photographed on a darker desk.
     *
     * Falls back to [PerspectiveQuad.DEFAULT_INSET] if no clear desk-vs-paper boundary is found.
     */
    fun detectDocumentQuad(bitmap: Bitmap): PerspectiveQuad {
        val safeSource = if (bitmap.config == Bitmap.Config.ARGB_8888) {
            bitmap
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        }
        val w = safeSource.width
        val h = safeSource.height
        val pixels = IntArray(w * h)
        safeSource.getPixels(pixels, 0, w, 0, 0, w, h)
        if (safeSource !== bitmap) safeSource.recycle()
        return detectDocumentQuad(pixels, w, h)
    }

    /**
     * Pure-Kotlin document quadrilateral detector operating on packed ARGB_8888 [pixels].
     */
    fun detectDocumentQuad(pixels: IntArray, width: Int, height: Int): PerspectiveQuad {
        if (width < 16 || height < 16) return PerspectiveQuad.FULL

        val targetMax = 160
        val step = max(1, max(width, height) / targetMax)
        val sw = max(1, width / step)
        val sh = max(1, height / step)

        val luma = FloatArray(sw * sh)
        val sat = FloatArray(sw * sh)

        var borderLumaSum = 0.0
        var borderCount = 0
        var centerLumaSum = 0.0
        var centerCount = 0

        for (sy in 0 until sh) {
            val py = min(sy * step, height - 1)
            val rowOffset = py * width
            for (sx in 0 until sw) {
                val px = min(sx * step, width - 1)
                val argb = pixels[rowOffset + px]
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF

                val maxC = max(r, max(g, b))
                val minC = min(r, min(g, b))
                val l = (0.299f * r + 0.587f * g + 0.114f * b)
                val s = if (maxC > 0) (maxC - minC).toFloat() / maxC else 0f

                val idx = sy * sw + sx
                luma[idx] = l
                sat[idx] = s

                val isBorder = sx < sw / 12 || sx >= sw - sw / 12 || sy < sh / 12 || sy >= sh - sh / 12
                val isCenter = sx in (sw / 4)..(3 * sw / 4) && sy in (sh / 4)..(3 * sh / 4)
                if (isBorder) {
                    borderLumaSum += l
                    borderCount++
                }
                if (isCenter) {
                    centerLumaSum += l
                    centerCount++
                }
            }
        }

        val borderAvg = if (borderCount > 0) (borderLumaSum / borderCount).toFloat() else 128f
        val centerAvg = if (centerCount > 0) (centerLumaSum / centerCount).toFloat() else 200f

        // If the border is already nearly as bright as the center, the document likely fills the frame
        if (centerAvg - borderAvg < 18f) {
            return PerspectiveQuad.DEFAULT_INSET
        }

        val threshold = borderAvg + (centerAvg - borderAvg) * 0.48f
        val paperMask = BooleanArray(sw * sh)
        for (i in paperMask.indices) {
            paperMask[i] = luma[i] >= threshold && sat[i] < 0.35f
        }

        // Flood-fill from the center-most bright pixel to isolate the main paper sheet
        val visited = BooleanArray(sw * sh)
        var bestComponent = emptyList<Int>()
        val queue = IntArray(sw * sh)

        for (start in paperMask.indices) {
            if (!paperMask[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            val component = ArrayList<Int>(256)

            while (head < tail) {
                val curr = queue[head++]
                component.add(curr)
                val cx = curr % sw
                val cy = curr / sw

                if (cx > 0) {
                    val n = curr - 1
                    if (paperMask[n] && !visited[n]) {
                        visited[n] = true
                        queue[tail++] = n
                    }
                }
                if (cx + 1 < sw) {
                    val n = curr + 1
                    if (paperMask[n] && !visited[n]) {
                        visited[n] = true
                        queue[tail++] = n
                    }
                }
                if (cy > 0) {
                    val n = curr - sw
                    if (paperMask[n] && !visited[n]) {
                        visited[n] = true
                        queue[tail++] = n
                    }
                }
                if (cy + 1 < sh) {
                    val n = curr + sw
                    if (paperMask[n] && !visited[n]) {
                        visited[n] = true
                        queue[tail++] = n
                    }
                }
            }

            if (component.size > bestComponent.size) {
                bestComponent = component
            }
        }

        val areaRatio = bestComponent.size.toFloat() / (sw * sh).toFloat()
        if (areaRatio < 0.14f || areaRatio > 0.96f) {
            return PerspectiveQuad.DEFAULT_INSET
        }

        // Estimate quadrilateral corners via extreme diagonal projections
        var minSum = Int.MAX_VALUE
        var maxSum = Int.MIN_VALUE
        var minDiff = Int.MAX_VALUE
        var maxDiff = Int.MIN_VALUE

        var tlIdx = bestComponent.first()
        var brIdx = bestComponent.first()
        var trIdx = bestComponent.first()
        var blIdx = bestComponent.first()

        for (idx in bestComponent) {
            val x = idx % sw
            val y = idx / sw
            val sum = x + y
            val diff = x - y
            if (sum < minSum) {
                minSum = sum
                tlIdx = idx
            }
            if (sum > maxSum) {
                maxSum = sum
                brIdx = idx
            }
            if (diff > maxDiff) {
                maxDiff = diff
                trIdx = idx
            }
            if (diff < minDiff) {
                minDiff = diff
                blIdx = idx
            }
        }

        fun toNorm(idx: Int): NormalizedPoint {
            val x = ((idx % sw).toFloat() / (sw - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
            val y = ((idx / sw).toFloat() / (sh - 1).coerceAtLeast(1)).coerceIn(0f, 1f)
            return NormalizedPoint(x, y)
        }

        return PerspectiveQuad(
            topLeft = toNorm(tlIdx),
            topRight = toNorm(trIdx),
            bottomRight = toNorm(brIdx),
            bottomLeft = toNorm(blIdx)
        )
    }

    private fun sampleBilinear(
        pixels: IntArray,
        stride: Int,
        maxX: Int,
        maxY: Int,
        x: Double,
        y: Double
    ): Int {
        val cx = x.coerceIn(0.0, maxX.toDouble())
        val cy = y.coerceIn(0.0, maxY.toDouble())

        val x0 = cx.toInt()
        val y0 = cy.toInt()
        val x1 = min(x0 + 1, maxX)
        val y1 = min(y0 + 1, maxY)

        val fx = cx - x0
        val fy = cy - y0
        val ifx = 1.0 - fx
        val ify = 1.0 - fy

        val w00 = ifx * ify
        val w10 = fx * ify
        val w01 = ifx * fy
        val w11 = fx * fy

        val p00 = pixels[y0 * stride + x0]
        val p10 = pixels[y0 * stride + x1]
        val p01 = pixels[y1 * stride + x0]
        val p11 = pixels[y1 * stride + x1]

        val r = (((p00 ushr 16) and 0xFF) * w00 +
            ((p10 ushr 16) and 0xFF) * w10 +
            ((p01 ushr 16) and 0xFF) * w01 +
            ((p11 ushr 16) and 0xFF) * w11).roundToInt().coerceIn(0, 255)

        val g = (((p00 ushr 8) and 0xFF) * w00 +
            ((p10 ushr 8) and 0xFF) * w10 +
            ((p01 ushr 8) and 0xFF) * w01 +
            ((p11 ushr 8) and 0xFF) * w11).roundToInt().coerceIn(0, 255)

        val b = ((p00 and 0xFF) * w00 +
            (p10 and 0xFF) * w10 +
            (p01 and 0xFF) * w01 +
            (p11 and 0xFF) * w11).roundToInt().coerceIn(0, 255)

        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
