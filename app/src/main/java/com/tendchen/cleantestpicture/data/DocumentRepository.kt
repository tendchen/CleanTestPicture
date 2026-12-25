package com.tendchen.cleantestpicture.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import androidx.print.PrintHelper
import com.tendchen.cleantestpicture.processing.ExamCleanerEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Handles importing images & multi-page PDFs, decoding high-resolution pages with proper
 * EXIF orientation, and exporting restored exam papers to Gallery, PDF files, Share sheets,
 * or system printers.
 */
class DocumentRepository(private val context: Context) {

    companion object {
        private const val PREVIEW_MAX_EDGE = 1280
        private const val EXPORT_MAX_EDGE = 2480 // ~300 DPI A4 width
        private const val PDF_PAGE_BASE_WIDTH_PT = 595 // Standard A4 width in PostScript points (72 DPI)
    }

    private val importsDir: File
        get() = File(context.cacheDir, "imports").apply { mkdirs() }

    private val cameraDir: File
        get() = File(context.cacheDir, "camera").apply { mkdirs() }

    private val exportsDir: File
        get() = File(context.cacheDir, "exports").apply { mkdirs() }

    private val aiCleanedDir: File
        get() = File(context.cacheDir, "ai_cleaned").apply { mkdirs() }

    /**
     * Creates a temporary file and [FileProvider] URI for capturing an exam photo via the camera.
     */
    fun createCameraCaptureTarget(): Pair<File, Uri> {
        val file = File(cameraDir, "exam_capture_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        return file to uri
    }

    /**
     * Imports one or more image [Uri]s into local cache and decodes preview bitmaps.
     */
    suspend fun importImages(uris: List<Uri>): List<ExamPage> = withContext(Dispatchers.IO) {
        val pages = mutableListOf<ExamPage>()
        uris.forEachIndexed { index, uri ->
            val cachedFile = copyUriToCache(uri, prefix = "img", extension = "jpg")
            val preview = decodeOrientedBitmap(cachedFile, maxEdge = PREVIEW_MAX_EDGE)
            pages.add(
                ExamPage(
                    id = UUID.randomUUID().toString(),
                    pageNumber = index + 1,
                    source = PageSource.ImageFile(cachedFile),
                    previewOriginal = preview
                )
            )
        }
        pages
    }

    /**
     * Imports a photo file captured directly by the camera.
     */
    suspend fun importCapturedFile(file: File): ExamPage = withContext(Dispatchers.IO) {
        val preview = decodeOrientedBitmap(file, maxEdge = PREVIEW_MAX_EDGE)
        ExamPage(
            id = UUID.randomUUID().toString(),
            pageNumber = 1,
            source = PageSource.ImageFile(file),
            previewOriginal = preview
        )
    }

    /**
     * Imports all pages of a PDF [Uri] into local cache and renders preview bitmaps.
     */
    suspend fun importPdf(uri: Uri): List<ExamPage> = withContext(Dispatchers.IO) {
        val cachedPdf = copyUriToCache(uri, prefix = "exam", extension = "pdf")
        val pages = mutableListOf<ExamPage>()

        ParcelFileDescriptor.open(cachedPdf, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                val count = renderer.pageCount
                require(count > 0) { "PDF 檔案內沒有可讀取的頁面" }
                for (i in 0 until count) {
                    val bitmap = renderPdfPage(renderer, i, maxEdge = PREVIEW_MAX_EDGE)
                    pages.add(
                        ExamPage(
                            id = UUID.randomUUID().toString(),
                            pageNumber = i + 1,
                            source = PageSource.PdfPage(cachedPdf, pageIndex = i),
                            previewOriginal = bitmap
                        )
                    )
                }
            }
        }
        pages
    }

    /**
     * Saves a Gemini AI cleaned bitmap into app cache so high-resolution export can reuse it
     * without re-calling the cloud API.
     */
    suspend fun saveAiCleanedBitmap(pageId: String, bitmap: Bitmap): File = withContext(Dispatchers.IO) {
        val file = File(aiCleanedDir, "ai_${pageId}_${System.currentTimeMillis()}.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        file
    }

    /**
     * Loads a high-resolution, perspective-corrected source bitmap for [page] (up to [maxEdge]).
     */
    suspend fun loadHighResWarpedSource(
        page: ExamPage,
        maxEdge: Int = EXPORT_MAX_EDGE
    ): Bitmap = withContext(Dispatchers.IO) {
        val rawOriginal = when (val source = page.source) {
            is PageSource.ImageFile -> decodeOrientedBitmap(source.file, maxEdge = maxEdge)
            is PageSource.PdfPage -> {
                ParcelFileDescriptor.open(source.pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        renderPdfPage(renderer, source.pageIndex, maxEdge = maxEdge)
                    }
                }
            }
        }

        if (!page.hasPerspectiveCrop) {
            return@withContext rawOriginal
        }

        try {
            com.tendchen.cleantestpicture.processing.PerspectiveTransform.warpBitmap(
                source = rawOriginal,
                quad = page.perspectiveQuad,
                maxOutputEdge = maxEdge
            )
        } finally {
            rawOriginal.recycle()
        }
    }

    /**
     * Renders a full-resolution cleaned [Bitmap] for the given [page], applying perspective
     * correction, either the cached Gemini AI output or offline [cleaner], and manual strokes.
     */
    suspend fun renderHighResCleanedPage(
        page: ExamPage,
        cleaner: ExamCleanerEngine
    ): Bitmap = withContext(Dispatchers.IO) {
        val warpedOriginal = loadHighResWarpedSource(page, maxEdge = EXPORT_MAX_EDGE)

        try {
            val aiFile = page.aiCleanedFile
            if (page.useAiResult && aiFile != null && aiFile.exists()) {
                val aiDecoded = decodeOrientedBitmap(aiFile, maxEdge = EXPORT_MAX_EDGE)
                val mutableAi = aiDecoded.copy(Bitmap.Config.ARGB_8888, true)
                if (mutableAi !== aiDecoded) aiDecoded.recycle()

                if ((page.eraseBoxes.isNotEmpty() || page.strokes.isNotEmpty()) &&
                    cleaner is com.tendchen.cleantestpicture.processing.OfflineExamCleaner
                ) {
                    cleaner.applyManualEdits(
                        target = mutableAi,
                        original = warpedOriginal,
                        strokes = page.strokes,
                        eraseBoxes = page.eraseBoxes
                    )
                }
                return@withContext mutableAi
            }

            cleaner.cleanBitmap(
                source = warpedOriginal,
                settings = page.settings,
                manualStrokes = page.strokes,
                eraseBoxes = page.eraseBoxes
            )
        } finally {
            warpedOriginal.recycle()
        }
    }

    /**
     * Saves a single cleaned exam [page] as a high-resolution PNG to the device Gallery.
     */
    suspend fun savePageImageToGallery(
        page: ExamPage,
        cleaner: ExamCleanerEngine
    ): ExportResult = withContext(Dispatchers.IO) {
        val bitmap = renderHighResCleanedPage(page, cleaner)
        val fileName = "CleanExam_${timestamp()}_P${page.pageNumber}.png"

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        "${Environment.DIRECTORY_PICTURES}/CleanTestPicture"
                    )
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val uri = resolver.insert(collection, values)
                    ?: error("無法建立相簿圖片檔案")

                resolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                } ?: error("無法寫入相簿圖片檔案")

                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)

                ExportResult(
                    fileName = fileName,
                    description = "已儲存至相簿 (Pictures/CleanTestPicture/$fileName)"
                )
            } else {
                val outDir = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
                    ?: exportsDir
                outDir.mkdirs()
                val outFile = File(outDir, fileName)
                FileOutputStream(outFile).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                ExportResult(
                    fileName = fileName,
                    description = "已儲存圖片：${outFile.name}"
                )
            }
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * Exports all [pages] as a multi-page PDF written to a user-selected [targetUri] (SAF).
     */
    suspend fun exportPagesToPdfUri(
        pages: List<ExamPage>,
        cleaner: ExamCleanerEngine,
        targetUri: Uri,
        onPageProgress: (current: Int, total: Int) -> Unit = { _, _ -> }
    ): ExportResult = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(targetUri)?.use { out ->
            writePagesToPdfStream(pages, cleaner, out, onPageProgress)
        } ?: error("無法寫入目標 PDF 檔案")

        ExportResult(
            fileName = "CleanExam_${timestamp()}.pdf",
            description = "已成功匯出 ${pages.size} 頁 PDF 考卷"
        )
    }

    /**
     * Exports a single [page] as PNG into cache and returns a shareable [FileProvider] URI.
     */
    suspend fun createShareablePngUri(
        page: ExamPage,
        cleaner: ExamCleanerEngine
    ): Uri = withContext(Dispatchers.IO) {
        val bitmap = renderHighResCleanedPage(page, cleaner)
        val outFile = File(exportsDir, "CleanExam_${timestamp()}_P${page.pageNumber}.png")
        try {
            FileOutputStream(outFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            bitmap.recycle()
        }
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
    }

    /**
     * Exports all [pages] as a multi-page PDF into cache and returns a shareable [FileProvider] URI.
     */
    suspend fun createShareablePdfUri(
        pages: List<ExamPage>,
        cleaner: ExamCleanerEngine,
        onPageProgress: (current: Int, total: Int) -> Unit = { _, _ -> }
    ): Uri = withContext(Dispatchers.IO) {
        val outFile = File(exportsDir, "CleanExam_${timestamp()}.pdf")
        FileOutputStream(outFile).use { out ->
            writePagesToPdfStream(pages, cleaner, out, onPageProgress)
        }
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
    }

    /**
     * Sends a single cleaned exam [page] directly to Android's system print dialog.
     */
    suspend fun printPage(
        page: ExamPage,
        cleaner: ExamCleanerEngine
    ) {
        val bitmap = renderHighResCleanedPage(page, cleaner)
        withContext(Dispatchers.Main) {
            val printHelper = PrintHelper(context).apply {
                scaleMode = PrintHelper.SCALE_MODE_FIT
            }
            printHelper.printBitmap("CleanExam_Page_${page.pageNumber}", bitmap)
        }
    }

    /**
     * Generates a default suggested PDF file name.
     */
    fun suggestedPdfFileName(): String = "CleanExam_${timestamp()}.pdf"

    private suspend fun writePagesToPdfStream(
        pages: List<ExamPage>,
        cleaner: ExamCleanerEngine,
        outputStream: OutputStream,
        onPageProgress: (current: Int, total: Int) -> Unit
    ) {
        val pdfDocument = PdfDocument()
        val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

        try {
            pages.forEachIndexed { index, page ->
                onPageProgress(index + 1, pages.size)
                val cleaned = renderHighResCleanedPage(page, cleaner)
                try {
                    val aspect = cleaned.height.toFloat() / cleaned.width.toFloat().coerceAtLeast(1f)
                    val pageWidth = PDF_PAGE_BASE_WIDTH_PT
                    val pageHeight = (pageWidth * aspect).roundToInt().coerceAtLeast(100)

                    val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, index + 1).create()
                    val pdfPage = pdfDocument.startPage(pageInfo)
                    pdfPage.canvas.drawColor(Color.WHITE)
                    pdfPage.canvas.drawBitmap(
                        cleaned,
                        null,
                        Rect(0, 0, pageWidth, pageHeight),
                        bitmapPaint
                    )
                    pdfDocument.finishPage(pdfPage)
                } finally {
                    cleaned.recycle()
                }
            }
            pdfDocument.writeTo(outputStream)
        } finally {
            pdfDocument.close()
        }
    }

    private fun copyUriToCache(uri: Uri, prefix: String, extension: String): File {
        val dest = File(importsDir, "${prefix}_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.$extension")
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(dest).use { output ->
                input.copyTo(output)
            }
        } ?: error("無法讀取所選檔案")
        return dest
    }

    private fun renderPdfPage(
        renderer: PdfRenderer,
        pageIndex: Int,
        maxEdge: Int
    ): Bitmap {
        renderer.openPage(pageIndex).use { page ->
            val maxPageDim = max(page.width, page.height).coerceAtLeast(1)
            val scale = maxEdge.toFloat() / maxPageDim.toFloat()
            val targetW = (page.width * scale).roundToInt().coerceAtLeast(1)
            val targetH = (page.height * scale).roundToInt().coerceAtLeast(1)

            val bitmap = createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            // Fill white background because PDFs often have transparent backgrounds
            Canvas(bitmap).drawColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
            return bitmap
        }
    }

    private fun decodeOrientedBitmap(file: File, maxEdge: Int): Bitmap {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)

        val srcW = boundsOpts.outWidth.coerceAtLeast(1)
        val srcH = boundsOpts.outHeight.coerceAtLeast(1)
        var sampleSize = 1
        while (max(srcW / sampleSize, srcH / sampleSize) > maxEdge * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
            ?: error("無法解碼圖片檔案")

        val oriented = applyExifOrientation(decoded, file)
        val maxDim = max(oriented.width, oriented.height)
        if (maxDim <= maxEdge) return oriented

        val scale = maxEdge.toFloat() / maxDim.toFloat()
        val targetW = (oriented.width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (oriented.height * scale).roundToInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(oriented, targetW, targetH, true)
        if (scaled !== oriented) {
            oriented.recycle()
        }
        return scaled
    }

    private fun applyExifOrientation(bitmap: Bitmap, file: File): Bitmap {
        val orientation = try {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }

        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) {
            bitmap.recycle()
        }
        return rotated
    }

    private fun timestamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
}
