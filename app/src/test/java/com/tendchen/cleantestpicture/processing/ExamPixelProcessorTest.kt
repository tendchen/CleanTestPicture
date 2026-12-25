package com.tendchen.cleantestpicture.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExamPixelProcessorTest {

    private fun argb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun red(c: Int): Int = (c ushr 16) and 0xFF
    private fun green(c: Int): Int = (c ushr 8) and 0xFF
    private fun blue(c: Int): Int = c and 0xFF
    private fun luma(c: Int): Double = 0.299 * red(c) + 0.587 * green(c) + 0.114 * blue(c)

    @Test
    fun removesRedGradingMarksAndPreservesBlackPrintedText() {
        val w = 40
        val h = 40
        val paper = argb(245, 245, 245)
        val blackPrint = argb(20, 20, 20)
        val redCheckmark = argb(215, 35, 30)

        val pixels = IntArray(w * h) { paper }
        // Draw a black printed block
        for (y in 4..8) for (x in 4..12) pixels[y * w + x] = blackPrint
        // Draw a red checkmark block
        for (y in 20..24) for (x in 20..28) pixels[y * w + x] = redCheckmark

        val output = ExamPixelProcessor.process(
            sourcePixels = pixels,
            width = w,
            height = h,
            settings = CleaningPreset.RED_AND_BLUE.toSettings()
        )

        // Black printed ink must stay dark
        val outPrint = output[6 * w + 8]
        assertTrue("Expected printed black ink to remain dark, got luma=${luma(outPrint)}", luma(outPrint) < 50.0)

        // Red grading mark must be cleaned to white
        val outRed = output[22 * w + 24]
        assertTrue("Expected red checkmark to be removed to white, got luma=${luma(outRed)}", luma(outRed) > 245.0)
    }

    @Test
    fun bluePenRemovalRespectsToggle() {
        val w = 32
        val h = 32
        val paper = argb(250, 250, 250)
        val bluePen = argb(30, 70, 210)

        val pixels = IntArray(w * h) { paper }
        for (y in 12..16) for (x in 12..16) pixels[y * w + x] = bluePen

        val removed = ExamPixelProcessor.process(
            sourcePixels = pixels,
            width = w,
            height = h,
            settings = CleaningPreset.RED_AND_BLUE.toSettings()
        )
        assertTrue("Blue pen should be erased in RED_AND_BLUE preset", luma(removed[14 * w + 14]) > 245.0)

        val preserved = ExamPixelProcessor.process(
            sourcePixels = pixels,
            width = w,
            height = h,
            settings = CleaningPreset.RED_ONLY.toSettings()
        )
        assertTrue("Blue content should remain in RED_ONLY preset", blue(preserved[14 * w + 14]) > red(preserved[14 * w + 14]) + 80)
    }

    @Test
    fun suppressesFaintPencilWhileKeepingDarkPrintedText() {
        val w = 40
        val h = 40
        val paper = argb(248, 248, 248)
        val blackPrint = argb(25, 25, 25)
        val lightPencil = argb(178, 178, 178)

        val pixels = IntArray(w * h) { paper }
        for (y in 5..9) for (x in 5..9) pixels[y * w + x] = blackPrint
        for (y in 22..26) for (x in 22..26) pixels[y * w + x] = lightPencil

        val output = ExamPixelProcessor.process(
            sourcePixels = pixels,
            width = w,
            height = h,
            settings = CleaningPreset.PENCIL_AND_RED.toSettings()
        )

        assertTrue("Printed text must remain crisp dark", luma(output[7 * w + 7]) < 55.0)
        assertTrue("Faint pencil stroke should fade to near-white", luma(output[24 * w + 24]) > 235.0)
    }

    @Test
    fun whitensWarmIndoorPaperShadowAndOutputsGrayscaleInBwMode() {
        val w = 36
        val h = 36
        val warmShadowPaper = argb(205, 190, 165)
        val redScore = argb(190, 45, 40)

        val pixels = IntArray(w * h) { warmShadowPaper }
        for (y in 16..20) for (x in 16..20) pixels[y * w + x] = redScore

        val output = ExamPixelProcessor.process(
            sourcePixels = pixels,
            width = w,
            height = h,
            settings = CleaningPreset.CLEAN_BW_PRINT.toSettings()
        )

        val bgPixel = output[2 * w + 2]
        assertTrue("Warm paper shadow should be whitened", luma(bgPixel) > 245.0)
        assertEquals(red(bgPixel), green(bgPixel))
        assertEquals(green(bgPixel), blue(bgPixel))

        val scorePixel = output[18 * w + 18]
        assertTrue("Red score on warm paper should be erased", luma(scorePixel) > 245.0)
    }
}
