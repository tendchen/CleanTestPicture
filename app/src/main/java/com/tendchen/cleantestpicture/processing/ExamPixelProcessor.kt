package com.tendchen.cleantestpicture.processing

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin pixel processor for removing colored grading marks, colored pen answers,
 * light pencil handwriting, and uneven lighting/shadows from exam paper images.
 *
 * Operates directly on packed ARGB_8888 [IntArray] buffers so it can be unit-tested
 * on the JVM without Android graphics dependencies.
 */
object ExamPixelProcessor {

    private const val HISTOGRAM_BINS = 32
    private const val BIN_WIDTH = 256 / HISTOGRAM_BINS // 8

    /**
     * Processes [sourcePixels] of dimensions [width] x [height] according to [settings]
     * and returns a newly allocated ARGB_8888 pixel array.
     */
    fun process(
        sourcePixels: IntArray,
        width: Int,
        height: Int,
        settings: CleaningSettings
    ): IntArray {
        val total = width * height
        if (total == 0 || sourcePixels.size < total) return sourcePixels.copyOf()

        // 1. Estimate smooth local paper background color (handles shadows & warm lighting)
        val bgGrid = estimateLocalBackground(sourcePixels, width, height)

        // Pre-compute white-balanced channels and detect colored pen/grading marks
        val normR = FloatArray(total)
        val normG = FloatArray(total)
        val normB = FloatArray(total)
        val colorMask = BooleanArray(total)
        val anyColorRemoval = settings.removeRedMarks ||
            settings.removeBlueMarks ||
            settings.removeOtherColors

        var idx = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val argb = sourcePixels[idx]
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF

                val bgR = bgGrid.sampleR(x, y)
                val bgG = bgGrid.sampleG(x, y)
                val bgB = bgGrid.sampleB(x, y)

                val nr = (r * 255f / bgR).coerceIn(0f, 255f)
                val ng = (g * 255f / bgG).coerceIn(0f, 255f)
                val nb = (b * 255f / bgB).coerceIn(0f, 255f)

                normR[idx] = nr
                normG[idx] = ng
                normB[idx] = nb

                if (anyColorRemoval && isRemovableColorMark(nr, ng, nb, settings)) {
                    colorMask[idx] = true
                }
                idx++
            }
        }

        // 2. Dilate the color mask by 1 pixel on non-dark fringe pixels to clean anti-aliased halos
        val expandedMask = if (anyColorRemoval) {
            dilateColorHalo(colorMask, normR, normG, normB, width, height)
        } else {
            colorMask
        }

        // 3. Synthesize cleaned output pixels
        val output = IntArray(total)
        val pencilStrength = settings.pencilRemovalStrength.coerceIn(0f, 1f)
        val whiteCut = 0.94f - pencilStrength * 0.40f
        val blackKeep = (whiteCut - 0.24f).coerceAtLeast(0.18f)
        val contrastFactor = 1f + settings.contrastBoost.coerceIn(0f, 1f) * 1.1f

        idx = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                val argb = sourcePixels[idx]
                val alpha = argb and (0xFF shl 24)

                if (expandedMask[idx]) {
                    if (settings.whitenBackground || settings.blackAndWhiteOutput) {
                        output[idx] = alpha or 0x00FFFFFF
                    } else {
                        val bgR = bgGrid.sampleR(x, y).roundToInt().coerceIn(0, 255)
                        val bgG = bgGrid.sampleG(x, y).roundToInt().coerceIn(0, 255)
                        val bgB = bgGrid.sampleB(x, y).roundToInt().coerceIn(0, 255)
                        output[idx] = alpha or (bgR shl 16) or (bgG shl 8) or bgB
                    }
                    idx++
                    continue
                }

                var outR: Float
                var outG: Float
                var outB: Float
                if (settings.whitenBackground) {
                    outR = normR[idx]
                    outG = normG[idx]
                    outB = normB[idx]
                } else {
                    outR = ((argb ushr 16) and 0xFF).toFloat()
                    outG = ((argb ushr 8) and 0xFF).toFloat()
                    outB = (argb and 0xFF).toFloat()
                }

                // Pencil / faint gray handwriting suppression
                if (pencilStrength > 0.01f) {
                    val lum = (0.299f * outR + 0.587f * outG + 0.114f * outB) / 255f
                    if (lum >= whiteCut) {
                        outR = 255f
                        outG = 255f
                        outB = 255f
                    } else if (lum > blackKeep) {
                        val t = ((lum - blackKeep) / (whiteCut - blackKeep)).coerceIn(0f, 1f)
                        val push = t * t * (3f - 2f * t) // smoothstep
                        outR += (255f - outR) * push
                        outG += (255f - outG) * push
                        outB += (255f - outB) * push
                    }
                }

                // Contrast enhancement for crisp printed text
                if (settings.contrastBoost > 0.01f) {
                    outR = (((outR / 255f) - 0.52f) * contrastFactor + 0.52f).coerceIn(0f, 1f) * 255f
                    outG = (((outG / 255f) - 0.52f) * contrastFactor + 0.52f).coerceIn(0f, 1f) * 255f
                    outB = (((outB / 255f) - 0.52f) * contrastFactor + 0.52f).coerceIn(0f, 1f) * 255f
                }

                // Gently snap near-white background to pure white when whitening is active
                if (settings.whitenBackground && outR > 240f && outG > 240f && outB > 240f) {
                    outR = 255f
                    outG = 255f
                    outB = 255f
                }

                val finalR: Int
                val finalG: Int
                val finalB: Int
                if (settings.blackAndWhiteOutput) {
                    val gray = (0.299f * outR + 0.587f * outG + 0.114f * outB)
                        .roundToInt()
                        .coerceIn(0, 255)
                    finalR = gray
                    finalG = gray
                    finalB = gray
                } else {
                    finalR = outR.roundToInt().coerceIn(0, 255)
                    finalG = outG.roundToInt().coerceIn(0, 255)
                    finalB = outB.roundToInt().coerceIn(0, 255)
                }

                output[idx] = alpha or (finalR shl 16) or (finalG shl 8) or finalB
                idx++
            }
        }

        return output
    }

    /**
     * Determines whether a white-balanced RGB pixel belongs to a removable colored mark
     * (red/orange/pink grading ink, blue/cyan pen ink, or other colored pens/highlighters).
     */
    internal fun isRemovableColorMark(
        nr: Float,
        ng: Float,
        nb: Float,
        settings: CleaningSettings
    ): Boolean {
        val maxC = max(nr, max(ng, nb))
        val minC = min(nr, min(ng, nb))
        val chroma = maxC - minC
        if (chroma < 10f || maxC < 16f) return false

        val sat = chroma / maxC

        // Fast HSV hue calculation in [0, 360)
        var hue = when (maxC) {
            nr -> 60f * (((ng - nb) / chroma) % 6f)
            ng -> 60f * (((nb - nr) / chroma) + 2f)
            else -> 60f * (((nr - ng) / chroma) + 4f)
        }
        if (hue < 0f) hue += 360f

        // Red / Orange / Pink (grading checkmarks, circles, scores)
        if (settings.removeRedMarks && (hue <= 42f || hue >= 312f) && nr > ng && nr > nb) {
            if (meetsColorThreshold(chroma, sat, settings.redSensitivity)) {
                return true
            }
        }

        // Blue / Cyan (ballpoint & gel pen answers)
        if (settings.removeBlueMarks && hue in 175f..268f && nb > nr) {
            if (meetsColorThreshold(chroma, sat, settings.blueSensitivity)) {
                return true
            }
        }

        // Green / Yellow highlighter / Purple pens
        if (settings.removeOtherColors && (hue in 42f..175f || hue in 268f..312f)) {
            if (meetsColorThreshold(chroma, sat, settings.otherColorSensitivity)) {
                return true
            }
        }

        return false
    }

    private fun meetsColorThreshold(chroma: Float, sat: Float, sensitivity: Float): Boolean {
        val s = sensitivity.coerceIn(0f, 1f)
        val minChroma = 72f - s * 58f // 72 (low) down to 14 (high)
        val minSat = 0.42f - s * 0.34f // 0.42 (low) down to 0.08 (high)
        return chroma >= minChroma && sat >= minSat
    }

    /**
     * Expands detected color pixels by 1 pixel into adjacent anti-aliased fringe pixels
     * without eating into crisp black printed ink.
     */
    private fun dilateColorHalo(
        mask: BooleanArray,
        normR: FloatArray,
        normG: FloatArray,
        normB: FloatArray,
        width: Int,
        height: Int
    ): BooleanArray {
        val expanded = mask.copyOf()
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                val idx = rowOffset + x
                if (mask[idx]) continue

                val hasColoredNeighbor =
                    (x > 0 && mask[idx - 1]) ||
                        (x + 1 < width && mask[idx + 1]) ||
                        (y > 0 && mask[idx - width]) ||
                        (y + 1 < height && mask[idx + width])

                if (hasColoredNeighbor) {
                    val nr = normR[idx]
                    val ng = normG[idx]
                    val nb = normB[idx]
                    val lum = (0.299f * nr + 0.587f * ng + 0.114f * nb) / 255f
                    val chroma = max(nr, max(ng, nb)) - min(nr, min(ng, nb))
                    // Only absorb fringe pixels that are not dark neutral black printed ink
                    if (lum > 0.34f || chroma >= 12f) {
                        expanded[idx] = true
                    }
                }
            }
        }
        return expanded
    }

    /**
     * Coarse grid storing estimated local paper illumination color with bilinear lookup.
     */
    private class BackgroundGrid(
        val gridW: Int,
        val gridH: Int,
        val cellSize: Int,
        val r: FloatArray,
        val g: FloatArray,
        val b: FloatArray
    ) {
        fun sampleR(x: Int, y: Int): Float = sample(r, x, y)
        fun sampleG(x: Int, y: Int): Float = sample(g, x, y)
        fun sampleB(x: Int, y: Int): Float = sample(b, x, y)

        private fun sample(channel: FloatArray, x: Int, y: Int): Float {
            val fx = (x.toFloat() / cellSize - 0.5f).coerceIn(0f, (gridW - 1).toFloat())
            val fy = (y.toFloat() / cellSize - 0.5f).coerceIn(0f, (gridH - 1).toFloat())

            val x0 = fx.toInt()
            val y0 = fy.toInt()
            val x1 = min(x0 + 1, gridW - 1)
            val y1 = min(y0 + 1, gridH - 1)
            val tx = fx - x0
            val ty = fy - y0

            val c00 = channel[y0 * gridW + x0]
            val c10 = channel[y0 * gridW + x1]
            val c01 = channel[y1 * gridW + x0]
            val c11 = channel[y1 * gridW + x1]

            val top = c00 + (c10 - c00) * tx
            val bottom = c01 + (c11 - c01) * tx
            return (top + (bottom - top) * ty).coerceAtLeast(64f)
        }
    }

    private fun estimateLocalBackground(
        pixels: IntArray,
        width: Int,
        height: Int
    ): BackgroundGrid {
        val cellSize = max(12, min(width, height) / 32)
        val gridW = max(1, (width + cellSize - 1) / cellSize)
        val gridH = max(1, (height + cellSize - 1) / cellSize)
        val gridSize = gridW * gridH

        val bgR = FloatArray(gridSize)
        val bgG = FloatArray(gridSize)
        val bgB = FloatArray(gridSize)

        val histR = IntArray(HISTOGRAM_BINS)
        val histG = IntArray(HISTOGRAM_BINS)
        val histB = IntArray(HISTOGRAM_BINS)

        val globalHistR = IntArray(HISTOGRAM_BINS)
        val globalHistG = IntArray(HISTOGRAM_BINS)
        val globalHistB = IntArray(HISTOGRAM_BINS)
        var globalCount = 0

        val step = if (width * height > 500_000) 2 else 1

        for (gy in 0 until gridH) {
            val yStart = gy * cellSize
            val yEnd = min(yStart + cellSize, height)
            for (gx in 0 until gridW) {
                val xStart = gx * cellSize
                val xEnd = min(xStart + cellSize, width)

                histR.fill(0)
                histG.fill(0)
                histB.fill(0)
                var count = 0

                var y = yStart
                while (y < yEnd) {
                    val row = y * width
                    var x = xStart
                    while (x < xEnd) {
                        val argb = pixels[row + x]
                        val rBin = ((argb ushr 16) and 0xFF) / BIN_WIDTH
                        val gBin = ((argb ushr 8) and 0xFF) / BIN_WIDTH
                        val bBin = (argb and 0xFF) / BIN_WIDTH

                        histR[rBin]++
                        histG[gBin]++
                        histB[bBin]++
                        globalHistR[rBin]++
                        globalHistG[gBin]++
                        globalHistB[bBin]++
                        count++
                        globalCount++
                        x += step
                    }
                    y += step
                }

                val cellIdx = gy * gridW + gx
                if (count > 0) {
                    bgR[cellIdx] = percentileFromHistogram(histR, count, 0.88f)
                    bgG[cellIdx] = percentileFromHistogram(histG, count, 0.88f)
                    bgB[cellIdx] = percentileFromHistogram(histB, count, 0.88f)
                } else {
                    bgR[cellIdx] = 245f
                    bgG[cellIdx] = 245f
                    bgB[cellIdx] = 245f
                }
            }
        }

        // Guard cells dominated by dark diagrams/photos against collapsing to black
        val globalR = if (globalCount > 0) percentileFromHistogram(globalHistR, globalCount, 0.88f).coerceAtLeast(150f) else 245f
        val globalG = if (globalCount > 0) percentileFromHistogram(globalHistG, globalCount, 0.88f).coerceAtLeast(150f) else 245f
        val globalB = if (globalCount > 0) percentileFromHistogram(globalHistB, globalCount, 0.88f).coerceAtLeast(150f) else 245f

        for (i in 0 until gridSize) {
            if (bgR[i] < globalR * 0.62f) bgR[i] = globalR
            if (bgG[i] < globalG * 0.62f) bgG[i] = globalG
            if (bgB[i] < globalB * 0.62f) bgB[i] = globalB
        }

        // Smooth grid with a 3x3 box filter so illumination transitions stay seamless
        val smoothR = boxBlurGrid(bgR, gridW, gridH)
        val smoothG = boxBlurGrid(bgG, gridW, gridH)
        val smoothB = boxBlurGrid(bgB, gridW, gridH)

        return BackgroundGrid(gridW, gridH, cellSize, smoothR, smoothG, smoothB)
    }

    private fun percentileFromHistogram(hist: IntArray, total: Int, percentile: Float): Float {
        val target = (total * percentile).toInt().coerceIn(1, total)
        var acc = 0
        for (bin in 0 until HISTOGRAM_BINS) {
            acc += hist[bin]
            if (acc >= target) {
                return (bin * BIN_WIDTH + BIN_WIDTH / 2f).coerceIn(1f, 255f)
            }
        }
        return 255f
    }

    private fun boxBlurGrid(grid: FloatArray, w: Int, h: Int): FloatArray {
        if (w <= 1 && h <= 1) return grid
        val out = FloatArray(grid.size)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var sum = 0f
                var count = 0
                for (dy in -1..1) {
                    val ny = y + dy
                    if (ny !in 0 until h) continue
                    for (dx in -1..1) {
                        val nx = x + dx
                        if (nx !in 0 until w) continue
                        sum += grid[ny * w + nx]
                        count++
                    }
                }
                out[y * w + x] = sum / count
            }
        }
        return out
    }
}
