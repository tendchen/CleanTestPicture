package com.tendchen.cleantestpicture.processing

import android.graphics.Bitmap

/**
 * Unified abstraction for exam paper cleaning engines.
 *
 * Supports both local on-device processing ([OfflineExamCleaner]) and
 * future cloud/on-device AI implementations ([AiExamCleaner]).
 */
interface ExamCleanerEngine {
    /** Human-readable engine name shown in the UI. */
    val engineName: String

    /** Whether this engine is currently configured and ready to process images. */
    val isAvailable: Boolean

    /**
     * Produces a cleaned copy of [source] using [settings], optional [manualStrokes],
     * and optional rectangular [eraseBoxes].
     */
    suspend fun cleanBitmap(
        source: Bitmap,
        settings: CleaningSettings,
        manualStrokes: List<BrushStroke> = emptyList(),
        eraseBoxes: List<EraseBox> = emptyList()
    ): Bitmap
}

/**
 * Configuration for plugging in a cloud or on-device AI exam cleaning provider
 * (such as Gemini native image editing).
 */
data class AiCleanerConfig(
    val providerName: String = "Gemini AI",
    val apiKey: String = "",
    val endpointUrl: String = "https://generativelanguage.googleapis.com/v1beta",
    val modelName: String = "gemini-2.5-flash-image",
    val promptInstruction: String = DEFAULT_EXAM_CLEAN_PROMPT
) {
    val isConfigured: Boolean
        get() = apiKey.isNotBlank() && modelName.isNotBlank()

    companion object {
        const val DEFAULT_EXAM_CLEAN_PROMPT =
            "Edit this exam paper image to restore it into a clean, blank, unanswered test sheet ready for a student to retake. " +
                "Completely remove ALL handwritten answers (including black ink pen, blue ink pen, and pencil handwriting), " +
                "scratch calculations, circled multiple-choice answers, filled-in blanks, and ALL teacher grading marks " +
                "(red or blue checkmarks, crosses, circles, handwritten scores, and comments). " +
                "Preserve 100% of the original printed content verbatim: keep every printed Chinese/English character, " +
                "question number, math symbol, fraction, table line, blank parentheses/underlines, and printed diagram sharp and unchanged. " +
                "Use a clean white paper background and keep the exact same page layout and aspect ratio."

        val RECOMMENDED_MODELS: List<Pair<String, String>> = listOf(
            "gemini-2.5-flash-image" to "Gemini 2.5 Flash Image (快速穩定)",
            "gemini-3.1-flash-image" to "Gemini 3.1 Flash Image",
            "gemini-3-pro-image" to "Gemini 3 Pro Image (高精細文字)"
        )
    }
}

/**
 * Extension of [ExamCleanerEngine] reserved for AI-assisted handwriting removal,
 * especially useful for dense black-pen handwriting overlapping printed content.
 */
interface AiExamCleaner : ExamCleanerEngine {
    val config: AiCleanerConfig

    /**
     * Updates runtime AI configuration (e.g., API key or endpoint).
     */
    fun updateConfig(newConfig: AiCleanerConfig)
}

/**
 * Placeholder [AiExamCleaner] implementation for the hybrid architecture.
 *
 * Replace or wrap this with a real Gemini / Firebase AI Logic / custom HTTP client
 * implementation when enabling cloud AI cleaning.
 */
class StubAiExamCleaner(
    initialConfig: AiCleanerConfig = AiCleanerConfig()
) : AiExamCleaner {

    override var config: AiCleanerConfig = initialConfig
        private set

    override val engineName: String
        get() = config.providerName

    override val isAvailable: Boolean
        get() = false

    override fun updateConfig(newConfig: AiCleanerConfig) {
        config = newConfig
    }

    override suspend fun cleanBitmap(
        source: Bitmap,
        settings: CleaningSettings,
        manualStrokes: List<BrushStroke>,
        eraseBoxes: List<EraseBox>
    ): Bitmap {
        throw UnsupportedOperationException(
            "AI 智慧清除介面已預留，尚未串接實際 AI 模型服務。請先使用離線自動清除與手動筆刷功能。"
        )
    }
}
