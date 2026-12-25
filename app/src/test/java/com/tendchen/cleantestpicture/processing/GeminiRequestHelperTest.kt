package com.tendchen.cleantestpicture.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiRequestHelperTest {

    @Test
    fun buildsCleanGenerateContentUrl() {
        val config = AiCleanerConfig(
            apiKey = "test-key",
            endpointUrl = "https://generativelanguage.googleapis.com/v1beta/",
            modelName = "models/gemini-2.5-flash-image"
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash-image:generateContent",
            GeminiRequestHelper.buildGenerateContentUrl(config)
        )
    }

    @Test
    fun appendsBwAndBluePreservationHintsToPrompt() {
        val config = AiCleanerConfig(
            apiKey = "test-key",
            promptInstruction = "Base exam cleaning instruction."
        )
        val settings = CleaningSettings(
            removeBlueMarks = false,
            blackAndWhiteOutput = true
        )

        val prompt = GeminiRequestHelper.buildEffectivePrompt(config, settings)
        assertTrue(prompt.contains("Base exam cleaning instruction."))
        assertTrue(prompt.contains("grayscale"))
        assertTrue(prompt.contains("blue printed lines"))
    }
}
