package com.tendchen.cleantestpicture.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EraseRegionDetectorTest {

    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun drawThickLine(
        pixels: IntArray,
        w: Int,
        h: Int,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        color: Int,
        radius: Int = 1
    ) {
        val steps = maxOf(kotlin.math.abs(x1 - x0), kotlin.math.abs(y1 - y0)).coerceAtLeast(1)
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val cx = (x0 + (x1 - x0) * t).toInt()
            val cy = (y0 + (y1 - y0) * t).toInt()
            for (dy in -radius..radius) {
                for (dx in -radius..radius) {
                    val px = cx + dx
                    val py = cy + dy
                    if (px in 0 until w && py in 0 until h) {
                        pixels[py * w + px] = color
                    }
                }
            }
        }
    }

    @Test
    fun detectsRedScoreAndBlueAnswerWhileIgnoringBlackPrint() {
        val w = 240
        val h = 240
        val paper = argb(248, 248, 248)
        val blackPrint = argb(20, 20, 20)
        val redScore = argb(220, 35, 35)
        val blueAnswer = argb(30, 80, 215)

        val pixels = IntArray(w * h) { paper }

        // A uniform horizontal printed text line of 8 printed characters (h = 12px)
        for (g in 0 until 8) {
            val xStart = 18 + g * 14
            for (y in 24..35) for (x in xStart..(xStart + 9)) pixels[y * w + x] = blackPrint
        }

        // Red grading score near top-right (should be boxed)
        for (y in 20..40) for (x in 180..216) pixels[y * w + x] = redScore

        // Blue handwritten answer near bottom-left (should be boxed)
        for (y in 160..180) for (x in 30..90) pixels[y * w + x] = blueAnswer

        val boxes = EraseRegionDetector.detect(
            pixels = pixels,
            width = w,
            height = h,
            options = AutoDetectOptions(includeColorAndPencil = true, includeBlackHandwriting = false)
        )

        assertEquals("Expected 2 detected boxes (red score + blue answer)", 2, boxes.size)
        assertTrue(boxes.all { it.source == EraseBoxSource.AUTO_COLOR_PENCIL })

        val coversRed = boxes.any { it.left <= 0.78f && it.right >= 0.88f && it.top <= 0.10f && it.bottom >= 0.16f }
        val coversBlue = boxes.any { it.left <= 0.15f && it.right >= 0.35f && it.top <= 0.68f && it.bottom >= 0.74f }
        val falselyCoversPrint = boxes.any { it.left < 0.45f && it.top < 0.20f }

        assertTrue("Expected a box covering the red score", coversRed)
        assertTrue("Expected a box covering the blue answer", coversBlue)
        assertTrue("Black printed text should not be auto-boxed", !falselyCoversPrint)
    }

    @Test
    fun detectsIsolatedPencilAnswerCluster() {
        val w = 160
        val h = 160
        val paper = argb(250, 250, 250)
        val pencil = argb(165, 165, 165)

        val pixels = IntArray(w * h) { paper }
        for (y in 90..110) for (x in 50..100) pixels[y * w + x] = pencil

        val boxes = EraseRegionDetector.detect(
            pixels = pixels,
            width = w,
            height = h,
            options = AutoDetectOptions(includeColorAndPencil = true, includeBlackHandwriting = false)
        )
        assertEquals("Expected 1 box for the pencil cluster", 1, boxes.size)
        val box = boxes.first()
        assertTrue(box.isAutoDetected)
        assertEquals(EraseBoxSource.AUTO_COLOR_PENCIL, box.source)
        assertTrue(box.left <= 0.34f && box.right >= 0.60f)
        assertTrue(box.top <= 0.58f && box.bottom >= 0.66f)
    }

    @Test
    fun separatesBlackHandwritingFromPrintedTextRowAndUnderline() {
        val w = 300
        val h = 300
        val paper = argb(250, 250, 250)
        val black = argb(18, 18, 18)

        val pixels = IntArray(w * h) { paper }

        // 1. Printed question line: 10 uniform-height compact glyphs along baseline y = 30..42
        for (i in 0 until 10) {
            val x0 = 20 + i * 16
            for (y in 30..41) {
                for (x in x0..(x0 + 9)) {
                    // Draw a hollow-ish character frame so fillRatio mimics printed glyphs (~0.55)
                    if (y == 30 || y == 35 || y == 41 || x == x0 || x == x0 + 9) {
                        pixels[y * w + x] = black
                    }
                }
            }
        }

        // 2. Printed straight horizontal answer underline at y = 95 (should NOT be boxed)
        for (x in 20..250) {
            pixels[95 * w + x] = black
            pixels[96 * w + x] = black
        }

        // 3. Large sparse black-pen handwritten checkmark in top-right margin (should be boxed)
        drawThickLine(pixels, w, h, 232, 38, 246, 56, black, radius = 1)
        drawThickLine(pixels, w, h, 246, 56, 280, 14, black, radius = 1)

        // 4. Black-pen handwritten answer in open blank answer space below (should be boxed)
        drawThickLine(pixels, w, h, 85, 175, 115, 205, black, radius = 1)
        drawThickLine(pixels, w, h, 115, 175, 85, 205, black, radius = 1)

        val boxes = EraseRegionDetector.detect(
            pixels = pixels,
            width = w,
            height = h,
            options = AutoDetectOptions(
                includeColorAndPencil = false,
                includeBlackHandwriting = true,
                sensitivity = 0.55f
            )
        )

        val blackBoxes = boxes.filter { it.source == EraseBoxSource.AUTO_BLACK_HANDWRITING }
        assertTrue("Expected at least 2 black-handwriting boxes, got ${blackBoxes.size}", blackBoxes.size >= 2)

        val boxedPrintedRow = blackBoxes.any { it.left < 0.60f && it.top < 0.16f && it.bottom > 0.10f }
        val boxedUnderline = blackBoxes.any { it.top <= 0.32f && it.bottom >= 0.31f && it.width > 0.50f }
        val boxedCheckmark = blackBoxes.any { it.right >= 0.88f && it.top <= 0.10f }
        val boxedAnswer = blackBoxes.any { it.left <= 0.32f && it.right >= 0.36f && it.top <= 0.62f && it.bottom >= 0.66f }

        assertTrue("Printed text row should remain protected", !boxedPrintedRow)
        assertTrue("Straight printed underline should remain protected", !boxedUnderline)
        assertTrue("Large black handwritten checkmark should be detected", boxedCheckmark)
        assertTrue("Black handwritten answer in blank space should be detected", boxedAnswer)
    }
}
