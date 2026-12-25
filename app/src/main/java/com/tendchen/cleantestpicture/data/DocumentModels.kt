package com.tendchen.cleantestpicture.data

import android.graphics.Bitmap
import com.tendchen.cleantestpicture.processing.BrushStroke
import com.tendchen.cleantestpicture.processing.CleaningSettings
import com.tendchen.cleantestpicture.processing.EraseBox
import com.tendchen.cleantestpicture.processing.PerspectiveQuad
import java.io.File

/**
 * Backing source for a single imported exam page, cached locally so high-resolution
 * export remains reliable even if external content URIs expire.
 */
sealed class PageSource {
    /** A single image file stored in the app's import/camera cache. */
    data class ImageFile(val file: File) : PageSource()

    /** A specific zero-based page inside a cached PDF document. */
    data class PdfPage(val pdfFile: File, val pageIndex: Int) : PageSource()
}

/**
 * Represents a single exam page currently loaded in the editor workspace.
 */
data class ExamPage(
    val id: String,
    val pageNumber: Int,
    val source: PageSource,
    val previewOriginal: Bitmap,
    val perspectiveQuad: PerspectiveQuad = PerspectiveQuad.FULL,
    val previewWarped: Bitmap? = null,
    val previewAutoCleaned: Bitmap? = null,
    val aiCleanedFile: File? = null,
    val previewAiCleaned: Bitmap? = null,
    val useAiResult: Boolean = false,
    val previewFinal: Bitmap? = null,
    val settings: CleaningSettings = CleaningSettings(),
    val eraseBoxes: List<EraseBox> = emptyList(),
    val strokes: List<BrushStroke> = emptyList(),
    val redoStack: List<BrushStroke> = emptyList()
) {
    /** Preview image used as the base for cleaning & comparison (deskewed if cropped). */
    val effectivePreviewSource: Bitmap
        get() = previewWarped ?: previewOriginal

    /** Whether a non-trivial 4-corner perspective crop is active on this page. */
    val hasPerspectiveCrop: Boolean
        get() = !perspectiveQuad.isFullFrame()

    /** Whether Gemini AI has produced a cleaned version of this page. */
    val hasAiResult: Boolean
        get() = previewAiCleaned != null && aiCleanedFile != null

    /** Active base cleaned bitmap prior to manual brush strokes. */
    val activeCleanBase: Bitmap?
        get() = if (useAiResult && previewAiCleaned != null) previewAiCleaned else previewAutoCleaned
}

/**
 * Result of exporting a single image or multi-page PDF.
 */
data class ExportResult(
    val fileName: String,
    val description: String
)
