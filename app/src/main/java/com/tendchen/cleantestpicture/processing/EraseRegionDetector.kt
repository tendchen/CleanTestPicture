package com.tendchen.cleantestpicture.processing

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Offline automatic erase-region detector combining two complementary pipelines:
 *
 * 1. **Color & Pencil Pipeline** ([EraseBoxSource.AUTO_COLOR_PENCIL]):
 *    Detects colored grading marks (red/orange/blue/green) and medium/light gray pencil clusters.
 * 2. **Geometric Printed-vs-Handwritten Pipeline** ([EraseBoxSource.AUTO_BLACK_HANDWRITING]):
 *    Separates straight printed table/underline ruling lines, profiles horizontal printed text
 *    lines to estimate the exam paper's printed font height, and flags dark-ink connected
 *    components that exhibit handwritten geometry (oversized/sweeping strokes, checkmarks,
 *    sparse elongated strokes, or isolated answers inside blank answer/margin regions).
 */
object EraseRegionDetector {

    private const val ANALYSIS_MAX_EDGE = 640
    private const val MAX_PROPOSED_BOXES = 36

    /**
     * Analyzes [bitmap] and returns proposed editable [EraseBox] regions in normalized `[0f, 1f]` coordinates.
     */
    fun detect(
        bitmap: Bitmap,
        options: AutoDetectOptions = AutoDetectOptions()
    ): List<EraseBox> {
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
        return detect(pixels, w, h, options)
    }

    /**
     * Pure-Kotlin region detector operating on packed ARGB_8888 [pixels].
     */
    fun detect(
        pixels: IntArray,
        width: Int,
        height: Int,
        options: AutoDetectOptions = AutoDetectOptions()
    ): List<EraseBox> {
        if (width < 12 || height < 12 || pixels.size < width * height) return emptyList()
        if (!options.includeColorAndPencil && !options.includeBlackHandwriting) return emptyList()

        // Downsample to a crisp working resolution (up to 640px) for fast geometric analysis
        val step = max(1, max(width, height) / ANALYSIS_MAX_EDGE)
        val sw = max(1, width / step)
        val sh = max(1, height / step)
        val total = sw * sh

        val rArr = FloatArray(total)
        val gArr = FloatArray(total)
        val bArr = FloatArray(total)

        for (sy in 0 until sh) {
            val py = min(sy * step, height - 1)
            val row = py * width
            for (sx in 0 until sw) {
                val px = min(sx * step, width - 1)
                val argb = pixels[row + px]
                val idx = sy * sw + sx
                rArr[idx] = ((argb ushr 16) and 0xFF).toFloat()
                gArr[idx] = ((argb ushr 8) and 0xFF).toFloat()
                bArr[idx] = (argb and 0xFF).toFloat()
            }
        }

        // Local coarse paper background estimation to resist uneven phone-camera shadows
        val bg = estimateLocalPaper(rArr, gArr, bArr, sw, sh)

        val luma = FloatArray(total)
        val colorMask = BooleanArray(total)
        val darkInkMask = BooleanArray(total)
        val pencilMask = BooleanArray(total)

        for (sy in 0 until sh) {
            val row = sy * sw
            for (sx in 0 until sw) {
                val idx = row + sx
                val nr = (rArr[idx] * 255f / bg.sampleR(sx, sy)).coerceIn(0f, 255f)
                val ng = (gArr[idx] * 255f / bg.sampleG(sx, sy)).coerceIn(0f, 255f)
                val nb = (bArr[idx] * 255f / bg.sampleB(sx, sy)).coerceIn(0f, 255f)

                val maxC = max(nr, max(ng, nb))
                val minC = min(nr, min(ng, nb))
                val chroma = maxC - minC
                val sat = if (maxC > 1f) chroma / maxC else 0f
                val l = (0.299f * nr + 0.587f * ng + 0.114f * nb) / 255f
                luma[idx] = l

                if (chroma >= 26f && sat >= 0.16f && l < 0.95f) {
                    colorMask[idx] = true
                } else if (l < 0.48f) {
                    darkInkMask[idx] = true
                }
            }
        }

        // Faint/medium gray pencil strokes that are NOT anti-aliased fringes touching dark print
        if (options.includeColorAndPencil) {
            for (sy in 1 until sh - 1) {
                val row = sy * sw
                for (sx in 1 until sw - 1) {
                    val idx = row + sx
                    if (colorMask[idx] || darkInkMask[idx]) continue
                    val l = luma[idx]
                    if (l in 0.48f..0.82f) {
                        val touchesDark =
                            darkInkMask[idx - 1] || darkInkMask[idx + 1] ||
                                darkInkMask[idx - sw] || darkInkMask[idx + sw] ||
                                darkInkMask[idx - sw - 1] || darkInkMask[idx - sw + 1] ||
                                darkInkMask[idx + sw - 1] || darkInkMask[idx + sw + 1]
                        if (!touchesDark) {
                            pencilMask[idx] = true
                        }
                    }
                }
            }
        }

        val results = mutableListOf<EraseBox>()

        // 1. High-confidence Color & Faint Pencil boxes
        val colorPencilBoxes = if (options.includeColorAndPencil) {
            val combined = BooleanArray(total) { i -> colorMask[i] || pencilMask[i] }
            extractClusteredBoxes(
                mask = combined,
                sw = sw,
                sh = sh,
                source = EraseBoxSource.AUTO_COLOR_PENCIL
            )
        } else {
            emptyList()
        }
        results.addAll(colorPencilBoxes)

        // 2. Offline Printed-vs-Handwritten geometric analysis on dark ink
        if (options.includeBlackHandwriting) {
            val blackBoxes = detectBlackHandwritingBoxes(
                darkInkMask = darkInkMask,
                sw = sw,
                sh = sh,
                sensitivity = options.sensitivity.coerceIn(0f, 1f)
            )
            // Keep black-handwriting proposals that do not duplicate an existing color/pencil box
            for (candidate in blackBoxes) {
                val overlapsColorBox = colorPencilBoxes.any { existing ->
                    overlapRatio(candidate, existing) > 0.55f
                }
                if (!overlapsColorBox) {
                    results.add(candidate)
                }
            }
        }

        return results
            .sortedByDescending { it.width * it.height }
            .take(MAX_PROPOSED_BOXES)
            .sortedWith(compareBy<EraseBox> { (it.top * 20f).toInt() }.thenBy { it.left })
    }

    // ---- Pipeline 2: Offline Printed vs. Handwritten Geometric Classifier ----

    private data class DarkComponent(
        val minX: Int,
        val maxX: Int,
        val minY: Int,
        val maxY: Int,
        val area: Int,
        val perimeter: Int
    ) {
        val w: Int get() = maxX - minX + 1
        val h: Int get() = maxY - minY + 1
        val cx: Float get() = (minX + maxX) * 0.5f
        val cy: Float get() = (minY + maxY) * 0.5f
        val fillRatio: Float get() = area.toFloat() / (w * h).coerceAtLeast(1).toFloat()
        val elongation: Float get() = (perimeter.toFloat() * perimeter.toFloat()) / area.coerceAtLeast(1).toFloat()
    }

    private data class PrintedLineBand(
        val minY: Float,
        val maxY: Float,
        val medianH: Float,
        val componentIndices: Set<Int>
    )

    private fun detectBlackHandwritingBoxes(
        darkInkMask: BooleanArray,
        sw: Int,
        sh: Int,
        sensitivity: Float
    ): List<EraseBox> {
        val total = sw * sh

        // Step A: Strip long straight horizontal/vertical ruling lines & table borders so
        //         printed tables are ignored and handwriting touching answer underlines detaches
        val rulingLines = detectStraightRulingLines(darkInkMask, sw, sh)
        val cleanDark = BooleanArray(total) { i -> darkInkMask[i] && !rulingLines[i] }

        // Step B: Extract 8-connected components of remaining dark ink
        val components = extractDarkComponents(cleanDark, sw, sh)
        if (components.isEmpty()) return emptyList()

        // Step C: Discover horizontal printed text lines & typical printed font height
        val printedBands = detectPrintedTextLineBands(components, sw, sh)
        val printedGlyphHeights = printedBands
            .flatMap { band -> band.componentIndices.map { components[it].h.toFloat() } }
            .sorted()

        val medianPrintH = if (printedGlyphHeights.isNotEmpty()) {
            printedGlyphHeights[printedGlyphHeights.size / 2]
        } else {
            (sh * 0.024f).coerceIn(6f, 24f)
        }

        // Track every component confirmed to sit cleanly inside a printed text line
        val confirmedPrintedGlyphIndices = HashSet<Int>()
        for (band in printedBands) {
            confirmedPrintedGlyphIndices.addAll(band.componentIndices)
        }

        // Step D: Score each dark component for handwriting likelihood
        val scores = FloatArray(components.size)
        val isProtectedPrint = BooleanArray(components.size)

        for (i in components.indices) {
            val c = components[i]
            val heightRatio = c.h / medianPrintH.coerceAtLeast(4f)
            val widthRatio = c.w / medianPrintH.coerceAtLeast(4f)

            // Protect dense printed text glyphs inside confirmed printed text lines
            val inConfirmedPrintBand = printedBands.any { band ->
                c.cy >= band.minY - band.medianH * 0.25f && c.cy <= band.maxY + band.medianH * 0.25f
            }

            if (i in confirmedPrintedGlyphIndices &&
                heightRatio in 0.45f..1.45f &&
                widthRatio <= 3.6f &&
                c.fillRatio >= 0.16f &&
                c.elongation < 48f
            ) {
                isProtectedPrint[i] = true
                scores[i] = 0f
                continue
            }

            // Also protect tiny punctuation / diacritics right on a printed text baseline
            if (inConfirmedPrintBand && c.h <= medianPrintH * 1.15f && c.w <= medianPrintH * 1.3f && c.area < medianPrintH * medianPrintH * 0.35f) {
                isProtectedPrint[i] = true
                scores[i] = 0f
                continue
            }

            // Skip giant printed diagrams/photos/boxed illustrations
            if (c.w > sw * 0.40f && c.h > sh * 0.22f) {
                scores[i] = 0f
                continue
            }

            var score = 0f

            // Signal 1: Significantly taller than printed font with sparse handwritten strokes
            //           (checkmarks, crosses, big circled choices, large handwritten digits/fractions)
            if (heightRatio >= 1.55f && c.fillRatio <= 0.42f && c.w <= sw * 0.35f && c.h <= sh * 0.28f) {
                score += 0.56f
                if (c.fillRatio <= 0.26f) score += 0.18f
                if (c.elongation >= 30f) score += 0.16f
            }

            // Signal 2: Isolated in blank answer space / margin (outside printed text bands)
            if (!inConfirmedPrintBand && c.area >= max(8, (medianPrintH * 0.65f).toInt())) {
                score += 0.46f
                if (heightRatio > 1.30f || heightRatio < 0.72f || c.fillRatio < 0.30f) {
                    score += 0.22f
                }
                val inMargin = c.cx < sw * 0.10f || c.cx > sw * 0.88f || c.cy < sh * 0.11f
                if (inMargin) {
                    score += 0.18f
                }
            }

            // Signal 3: Elongated/slanted cursive or sweeping freehand strokes (e.g. circles, underlines, cursive)
            if (c.elongation >= 36f && c.fillRatio <= 0.26f && max(c.w, c.h) >= medianPrintH * 1.25f) {
                score += 0.42f
            }

            scores[i] = score
        }

        // Threshold controlled by sensitivity (default 0.55 -> ~0.60)
        val threshold = 0.80f - sensitivity * 0.36f

        // Step E: Neighborhood coherence boost — capture neighboring handwritten digits/characters
        //         belonging to the same handwritten equation or short answer
        val boostedScores = scores.copyOf()
        val horizReach = medianPrintH * 2.8f
        val vertReach = medianPrintH * 1.2f

        for (i in components.indices) {
            if (isProtectedPrint[i] || scores[i] >= threshold || scores[i] < 0.28f) continue
            val a = components[i]
            val hasStrongHandwrittenNeighbor = components.indices.any { j ->
                if (j == i || scores[j] < threshold) return@any false
                val b = components[j]
                val dx = max(0, max(a.minX - b.maxX, b.minX - a.maxX)).toFloat()
                val dy = abs(a.cy - b.cy)
                dx <= horizReach && dy <= vertReach
            }
            if (hasStrongHandwrittenNeighbor) {
                boostedScores[i] += 0.28f
            }
        }

        // Collect flagged handwriting components as normalized boxes and merge nearby strokes
        val rawBoxes = mutableListOf<MutableBox>()
        for (i in components.indices) {
            if (boostedScores[i] < threshold) continue
            val c = components[i]
            val nl = (c.minX.toFloat() / sw).coerceIn(0f, 1f)
            val nr = ((c.maxX + 1).toFloat() / sw).coerceIn(0f, 1f)
            val nt = (c.minY.toFloat() / sh).coerceIn(0f, 1f)
            val nb = ((c.maxY + 1).toFloat() / sh).coerceIn(0f, 1f)
            if ((nr - nl) * (nb - nt) > 0.45f) continue
            rawBoxes.add(MutableBox(nl, nt, nr, nb))
        }

        if (rawBoxes.isEmpty()) return emptyList()

        val merged = mergeNearbyBoxes(rawBoxes, gapX = 0.025f, gapY = 0.016f)
        val pad = 0.006f
        return merged.map { box ->
            EraseBox(
                left = (box.left - pad).coerceIn(0f, 1f),
                top = (box.top - pad).coerceIn(0f, 1f),
                right = (box.right + pad).coerceIn(0f, 1f),
                bottom = (box.bottom + pad).coerceIn(0f, 1f),
                source = EraseBoxSource.AUTO_BLACK_HANDWRITING
            ).normalized()
        }
    }

    /**
     * Detects long straight horizontal and vertical ruling lines (answer underlines,
     * table gridlines, section dividers) via continuous run-length scanning.
     */
    private fun detectStraightRulingLines(mask: BooleanArray, sw: Int, sh: Int): BooleanArray {
        val lines = BooleanArray(sw * sh)
        val minHorizRun = max(20, (sw * 0.085f).toInt())
        val minVertRun = max(20, (sh * 0.085f).toInt())

        // Horizontal straight runs
        for (y in 0 until sh) {
            val row = y * sw
            var x = 0
            while (x < sw) {
                if (!mask[row + x]) {
                    x++
                    continue
                }
                val start = x
                while (x < sw && mask[row + x]) x++
                if (x - start >= minHorizRun) {
                    for (rx in start until x) lines[row + rx] = true
                }
            }
        }

        // Vertical straight runs
        for (x in 0 until sw) {
            var y = 0
            while (y < sh) {
                if (!mask[y * sw + x]) {
                    y++
                    continue
                }
                val start = y
                while (y < sh && mask[y * sw + x]) y++
                if (y - start >= minVertRun) {
                    for (ry in start until y) lines[ry * sw + x] = true
                }
            }
        }

        return lines
    }

    private fun extractDarkComponents(mask: BooleanArray, sw: Int, sh: Int): List<DarkComponent> {
        val total = sw * sh
        val visited = BooleanArray(total)
        val queue = IntArray(total)
        val components = mutableListOf<DarkComponent>()

        for (start in 0 until total) {
            if (!mask[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true

            var minX = sw
            var maxX = 0
            var minY = sh
            var maxY = 0
            var area = 0
            var perimeter = 0

            while (head < tail) {
                val curr = queue[head++]
                val cx = curr % sw
                val cy = curr / sw
                area++

                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy

                val leftBg = cx == 0 || !mask[curr - 1]
                val rightBg = cx + 1 == sw || !mask[curr + 1]
                val topBg = cy == 0 || !mask[curr - sw]
                val bottomBg = cy + 1 == sh || !mask[curr + sw]
                if (leftBg || rightBg || topBg || bottomBg) {
                    perimeter++
                }

                // 8-connected neighbors so diagonal handwriting stays unified
                for (dy in -1..1) {
                    val ny = cy + dy
                    if (ny !in 0 until sh) continue
                    val nRow = ny * sw
                    for (dx in -1..1) {
                        if (dx == 0 && dy == 0) continue
                        val nx = cx + dx
                        if (nx !in 0 until sw) continue
                        val nIdx = nRow + nx
                        if (mask[nIdx] && !visited[nIdx]) {
                            visited[nIdx] = true
                            queue[tail++] = nIdx
                        }
                    }
                }
            }

            if (area >= 4 && (maxX - minX >= 1 || maxY - minY >= 1)) {
                components.add(DarkComponent(minX, maxX, minY, maxY, area, perimeter))
            }
        }
        return components
    }

    /**
     * Groups glyph-sized components into horizontal rows and identifies confirmed printed text
     * lines by height uniformity and tight baseline alignment.
     */
    private fun detectPrintedTextLineBands(
        components: List<DarkComponent>,
        sw: Int,
        sh: Int
    ): List<PrintedLineBand> {
        val minGlyphH = max(4, (sh * 0.008f).toInt())
        val maxGlyphH = max(14, (sh * 0.055f).toInt())

        val candidateIndices = components.indices.filter { idx ->
            val c = components[idx]
            c.h in minGlyphH..maxGlyphH &&
                c.w <= c.h * 3.5f &&
                c.fillRatio >= 0.16f
        }.sortedBy { components[it].cy }

        if (candidateIndices.size < 4) return emptyList()

        // Cluster vertically into candidate horizontal rows
        val rows = mutableListOf<MutableList<Int>>()
        for (idx in candidateIndices) {
            val c = components[idx]
            val targetRow = rows.lastOrNull()?.takeIf { row ->
                val ref = components[row.last()]
                val avgH = (ref.h + c.h) * 0.5f
                abs(c.cy - ref.cy) <= avgH * 0.60f
            }
            if (targetRow != null) {
                targetRow.add(idx)
            } else {
                rows.add(mutableListOf(idx))
            }
        }

        val bands = mutableListOf<PrintedLineBand>()
        for (row in rows) {
            if (row.size < 4) continue

            val heights = row.map { components[it].h.toFloat() }.sorted()
            val medianH = heights[heights.size / 2]

            // Filter row members whose heights match the row's printed font height closely
            val consistent = row.filter { idx ->
                val h = components[idx].h.toFloat()
                h in (medianH * 0.65f)..(medianH * 1.38f)
            }
            if (consistent.size < 4) continue

            val cys = consistent.map { components[it].cy }
            val meanCy = cys.average().toFloat()
            val varianceCy = cys.map { (it - meanCy) * (it - meanCy) }.average().toFloat()
            val stdDevCy = sqrt(varianceCy)

            val rowSpanX = consistent.maxOf { components[it].maxX } - consistent.minOf { components[it].minX }

            // Confirmed printed text line: tightly aligned horizontal row of uniform-height glyphs
            if (stdDevCy <= medianH * 0.36f && rowSpanX >= max(medianH * 3f, sw * 0.08f)) {
                val bandMinY = consistent.minOf { components[it].minY }.toFloat()
                val bandMaxY = consistent.maxOf { components[it].maxY }.toFloat()
                bands.add(
                    PrintedLineBand(
                        minY = bandMinY,
                        maxY = bandMaxY,
                        medianH = medianH,
                        componentIndices = consistent.toSet()
                    )
                )
            }
        }

        return bands
    }

    // ---- Pipeline 1: Color & Faint Pencil Clustering ----

    private fun extractClusteredBoxes(
        mask: BooleanArray,
        sw: Int,
        sh: Int,
        source: EraseBoxSource
    ): List<EraseBox> {
        val total = sw * sh
        val dilateRadius = max(2, min(sw, sh) / 70)
        val clustered = dilate(mask, sw, sh, dilateRadius)

        val visited = BooleanArray(total)
        val queue = IntArray(total)
        val rawBoxes = mutableListOf<MutableBox>()
        val minComponentPixels = max(8, total / 3600)

        for (start in 0 until total) {
            if (!clustered[start] || visited[start]) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true

            var minX = sw
            var maxX = 0
            var minY = sh
            var maxY = 0
            var rawHitCount = 0

            while (head < tail) {
                val curr = queue[head++]
                val cx = curr % sw
                val cy = curr / sw
                if (mask[curr]) rawHitCount++

                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy

                if (cx > 0 && clustered[curr - 1] && !visited[curr - 1]) {
                    visited[curr - 1] = true
                    queue[tail++] = curr - 1
                }
                if (cx + 1 < sw && clustered[curr + 1] && !visited[curr + 1]) {
                    visited[curr + 1] = true
                    queue[tail++] = curr + 1
                }
                if (cy > 0 && clustered[curr - sw] && !visited[curr - sw]) {
                    visited[curr - sw] = true
                    queue[tail++] = curr - sw
                }
                if (cy + 1 < sh && clustered[curr + sw] && !visited[curr + sw]) {
                    visited[curr + sw] = true
                    queue[tail++] = curr + sw
                }
            }

            if (rawHitCount < minComponentPixels) continue

            val nl = (minX.toFloat() / sw).coerceIn(0f, 1f)
            val nr = ((maxX + 1).toFloat() / sw).coerceIn(0f, 1f)
            val nt = (minY.toFloat() / sh).coerceIn(0f, 1f)
            val nb = ((maxY + 1).toFloat() / sh).coerceIn(0f, 1f)
            if ((nr - nl) * (nb - nt) > 0.65f) continue

            rawBoxes.add(MutableBox(nl, nt, nr, nb))
        }

        if (rawBoxes.isEmpty()) return emptyList()

        val merged = mergeNearbyBoxes(rawBoxes, gapX = 0.022f, gapY = 0.014f)
        val pad = 0.006f
        return merged.map { box ->
            EraseBox(
                left = (box.left - pad).coerceIn(0f, 1f),
                top = (box.top - pad).coerceIn(0f, 1f),
                right = (box.right + pad).coerceIn(0f, 1f),
                bottom = (box.bottom + pad).coerceIn(0f, 1f),
                source = source
            ).normalized()
        }
    }

    // ---- Shared Utilities ----

    private data class MutableBox(
        var left: Float,
        var top: Float,
        var right: Float,
        var bottom: Float
    )

    private fun mergeNearbyBoxes(
        boxes: List<MutableBox>,
        gapX: Float,
        gapY: Float
    ): List<MutableBox> {
        val current = boxes.map { it.copy() }.toMutableList()
        var mergedAny = true
        while (mergedAny) {
            mergedAny = false
            outer@ for (i in 0 until current.size) {
                val a = current[i]
                for (j in i + 1 until current.size) {
                    val b = current[j]
                    val horizClose = a.left - gapX <= b.right && a.right + gapX >= b.left
                    val vertClose = a.top - gapY <= b.bottom && a.bottom + gapY >= b.top
                    if (horizClose && vertClose) {
                        a.left = min(a.left, b.left)
                        a.top = min(a.top, b.top)
                        a.right = max(a.right, b.right)
                        a.bottom = max(a.bottom, b.bottom)
                        current.removeAt(j)
                        mergedAny = true
                        break@outer
                    }
                }
            }
        }
        return current
    }

    private fun overlapRatio(a: EraseBox, b: EraseBox): Float {
        val interL = max(a.left, b.left)
        val interT = max(a.top, b.top)
        val interR = min(a.right, b.right)
        val interB = min(a.bottom, b.bottom)
        if (interR <= interL || interB <= interT) return 0f
        val interArea = (interR - interL) * (interB - interT)
        val minArea = min(a.width * a.height, b.width * b.height).coerceAtLeast(1e-6f)
        return interArea / minArea
    }

    private fun dilate(mask: BooleanArray, w: Int, h: Int, radius: Int): BooleanArray {
        val temp = BooleanArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                if (!mask[row + x]) continue
                val x0 = max(0, x - radius)
                val x1 = min(w - 1, x + radius)
                for (nx in x0..x1) temp[row + nx] = true
            }
        }
        val out = BooleanArray(w * h)
        for (y in 0 until h) {
            val y0 = max(0, y - radius)
            val y1 = min(h - 1, y + radius)
            for (x in 0 until w) {
                if (!temp[y * w + x]) continue
                for (ny in y0..y1) out[ny * w + x] = true
            }
        }
        return out
    }

    private class LocalPaperGrid(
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

        private fun sample(ch: FloatArray, x: Int, y: Int): Float {
            val gx = (x / cellSize).coerceIn(0, gridW - 1)
            val gy = (y / cellSize).coerceIn(0, gridH - 1)
            return ch[gy * gridW + gx].coerceAtLeast(96f)
        }
    }

    private fun estimateLocalPaper(
        rArr: FloatArray,
        gArr: FloatArray,
        bArr: FloatArray,
        sw: Int,
        sh: Int
    ): LocalPaperGrid {
        val cellSize = max(16, min(sw, sh) / 14)
        val gridW = max(1, (sw + cellSize - 1) / cellSize)
        val gridH = max(1, (sh + cellSize - 1) / cellSize)
        val gridTotal = gridW * gridH

        val bgR = FloatArray(gridTotal)
        val bgG = FloatArray(gridTotal)
        val bgB = FloatArray(gridTotal)

        val histR = IntArray(32)
        val histG = IntArray(32)
        val histB = IntArray(32)
        val gHistR = IntArray(32)
        val gHistG = IntArray(32)
        val gHistB = IntArray(32)
        var gCount = 0

        for (gy in 0 until gridH) {
            val y0 = gy * cellSize
            val y1 = min(y0 + cellSize, sh)
            for (gx in 0 until gridW) {
                val x0 = gx * cellSize
                val x1 = min(x0 + cellSize, sw)
                histR.fill(0)
                histG.fill(0)
                histB.fill(0)
                var count = 0
                for (y in y0 until y1) {
                    val row = y * sw
                    for (x in x0 until x1) {
                        val idx = row + x
                        val rb = (rArr[idx].toInt() / 8).coerceIn(0, 31)
                        val gb = (gArr[idx].toInt() / 8).coerceIn(0, 31)
                        val bb = (bArr[idx].toInt() / 8).coerceIn(0, 31)
                        histR[rb]++
                        histG[gb]++
                        histB[bb]++
                        gHistR[rb]++
                        gHistG[gb]++
                        gHistB[bb]++
                        count++
                        gCount++
                    }
                }
                val cellIdx = gy * gridW + gx
                if (count > 0) {
                    bgR[cellIdx] = percentile88(histR, count)
                    bgG[cellIdx] = percentile88(histG, count)
                    bgB[cellIdx] = percentile88(histB, count)
                } else {
                    bgR[cellIdx] = 245f
                    bgG[cellIdx] = 245f
                    bgB[cellIdx] = 245f
                }
            }
        }

        val globalR = if (gCount > 0) percentile88(gHistR, gCount).coerceAtLeast(150f) else 245f
        val globalG = if (gCount > 0) percentile88(gHistG, gCount).coerceAtLeast(150f) else 245f
        val globalB = if (gCount > 0) percentile88(gHistB, gCount).coerceAtLeast(150f) else 245f

        for (i in 0 until gridTotal) {
            if (bgR[i] < globalR * 0.62f) bgR[i] = globalR
            if (bgG[i] < globalG * 0.62f) bgG[i] = globalG
            if (bgB[i] < globalB * 0.62f) bgB[i] = globalB
        }

        return LocalPaperGrid(gridW, gridH, cellSize, bgR, bgG, bgB)
    }

    private fun percentile88(hist: IntArray, total: Int): Float {
        val target = (total * 0.88f).toInt().coerceIn(1, total)
        var acc = 0
        for (bin in 0 until hist.size) {
            acc += hist[bin]
            if (acc >= target) return (bin * 8f + 4f).coerceIn(1f, 255f)
        }
        return 255f
    }
}
