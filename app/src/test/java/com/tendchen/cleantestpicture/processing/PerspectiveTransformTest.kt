package com.tendchen.cleantestpicture.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PerspectiveTransformTest {

    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun red(c: Int): Int = (c ushr 16) and 0xFF
    private fun blue(c: Int): Int = c and 0xFF

    @Test
    fun warpsTrapezoidPaperIntoFullCleanRectangle() {
        val w = 100
        val h = 100
        val desk = argb(20, 20, 20)
        val paper = argb(245, 245, 245)

        // Draw a white trapezoid simulating a tilted exam sheet photographed from an angle:
        // Top edge: x in [25..75] at y = 20; Bottom edge: x in [10..90] at y = 80
        val pixels = IntArray(w * h) { desk }
        for (y in 20..80) {
            val t = (y - 20f) / 60f
            val xLeft = (25f * (1f - t) + 10f * t).toInt()
            val xRight = (75f * (1f - t) + 90f * t).toInt()
            for (x in xLeft..xRight) {
                pixels[y * w + x] = paper
            }
        }

        val quad = PerspectiveQuad(
            topLeft = NormalizedPoint(25f / 99f, 20f / 99f),
            topRight = NormalizedPoint(75f / 99f, 20f / 99f),
            bottomRight = NormalizedPoint(90f / 99f, 80f / 99f),
            bottomLeft = NormalizedPoint(10f / 99f, 80f / 99f)
        )

        val warped = PerspectiveTransform.warpPixels(pixels, w, h, quad, maxOutputEdge = 200)

        assertTrue("Expected non-trivial output width", warped.width >= 70)
        assertTrue("Expected non-trivial output height", warped.height >= 55)

        // Interior samples near all four corners of the rectified image should now be bright white paper!
        val samplePts = listOf(
            3 to 3,
            (warped.width - 4) to 3,
            3 to (warped.height - 4),
            (warped.width - 4) to (warped.height - 4),
            (warped.width / 2) to (warped.height / 2)
        )
        for ((sx, sy) in samplePts) {
            val c = warped.pixels[sy * warped.width + sx]
            assertTrue("Expected paper white at ($sx,$sy), got R=${red(c)}", red(c) > 210)
        }
    }

    @Test
    fun detectsBrightPaperQuadOnDarkDesk() {
        val w = 120
        val h = 160
        val desk = argb(40, 35, 30)
        val paper = argb(240, 240, 238)

        val pixels = IntArray(w * h) { desk }
        for (y in 24..135) {
            for (x in 18..101) {
                pixels[y * w + x] = paper
            }
        }

        val detected = PerspectiveTransform.detectDocumentQuad(pixels, w, h)

        assertEquals(18f / 119f, detected.topLeft.x, 0.06f)
        assertEquals(24f / 159f, detected.topLeft.y, 0.06f)
        assertEquals(101f / 119f, detected.bottomRight.x, 0.06f)
        assertEquals(135f / 159f, detected.bottomRight.y, 0.06f)
    }

    @Test
    fun fullFrameQuadReturnsUnchangedImage() {
        val w = 20
        val h = 20
        val bluePixel = argb(10, 20, 200)
        val pixels = IntArray(w * h) { bluePixel }

        val warped = PerspectiveTransform.warpPixels(pixels, w, h, PerspectiveQuad.FULL)
        assertEquals(w, warped.width)
        assertEquals(h, warped.height)
        assertEquals(200, blue(warped.pixels[0]))
    }
}
