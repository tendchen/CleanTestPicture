package com.tendchen.cleantestpicture.processing

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.min

/**
 * Offline on-device implementation of [ExamCleanerEngine].
 *
 * Runs [ExamPixelProcessor] to remove colored grading marks, colored pen answers,
 * and faint pencil handwriting, then replays any user-drawn [BrushStroke]s
 * (manual erase or original-pixel restore) on top of the result.
 */
class OfflineExamCleaner : ExamCleanerEngine {

    override val engineName: String = "離線智慧去痕引擎"

    override val isAvailable: Boolean = true

    override suspend fun cleanBitmap(
        source: Bitmap,
        settings: CleaningSettings,
        manualStrokes: List<BrushStroke>,
        eraseBoxes: List<EraseBox>
    ): Bitmap = withContext(Dispatchers.Default) {
        val safeSource = ensureSoftwareArgbBitmap(source)
        val width = safeSource.width
        val height = safeSource.height

        val sourcePixels = IntArray(width * height)
        safeSource.getPixels(sourcePixels, 0, width, 0, 0, width, height)

        val cleanedPixels = ExamPixelProcessor.process(
            sourcePixels = sourcePixels,
            width = width,
            height = height,
            settings = settings
        )

        val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        result.setPixels(cleanedPixels, 0, width, 0, 0, width, height)

        if (eraseBoxes.isNotEmpty() || manualStrokes.isNotEmpty()) {
            applyManualEdits(
                target = result,
                original = safeSource,
                strokes = manualStrokes,
                eraseBoxes = eraseBoxes
            )
        }

        if (safeSource !== source) {
            safeSource.recycle()
        }

        result
    }

    /**
     * Replays rectangular [eraseBoxes] and normalized [BrushStroke]s onto [target].
     *
     * Rectangular erase boxes are painted first, followed by manual strokes so users can
     * still restore fine details on top of a box if needed.
     */
    fun applyManualEdits(
        target: Bitmap,
        original: Bitmap,
        strokes: List<BrushStroke>,
        eraseBoxes: List<EraseBox> = emptyList()
    ) {
        if (eraseBoxes.isEmpty() && strokes.isEmpty()) return

        val width = target.width.toFloat()
        val height = target.height.toFloat()
        val minDim = min(width, height)
        val canvas = Canvas(target)

        val eraseFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }

        for (rawBox in eraseBoxes) {
            val box = rawBox.normalized()
            if (box.width <= 0f || box.height <= 0f) continue
            canvas.drawRect(
                box.left * width,
                box.top * height,
                box.right * width,
                box.bottom * height,
                eraseFillPaint
            )
        }

        if (strokes.isEmpty()) return

        val erasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        val eraseDotPaint = eraseFillPaint

        var restoreShader: BitmapShader? = null
        var restoreStrokePaint: Paint? = null
        var restoreDotPaint: Paint? = null

        for (stroke in strokes) {
            if (stroke.points.isEmpty()) continue
            val radiusPx = (stroke.normalizedRadius * minDim).coerceAtLeast(2f)
            val strokeWidthPx = radiusPx * 2f

            when (stroke.mode) {
                BrushMode.ERASE -> {
                    if (stroke.points.size == 1) {
                        val pt = stroke.points.first()
                        canvas.drawCircle(pt.x * width, pt.y * height, radiusPx, eraseDotPaint)
                    } else {
                        erasePaint.strokeWidth = strokeWidthPx
                        canvas.drawPath(buildSmoothPath(stroke.points, width, height), erasePaint)
                    }
                }
                BrushMode.RESTORE -> {
                    if (restoreShader == null) {
                        val shaderSource = if (original.width == target.width && original.height == target.height) {
                            original
                        } else {
                            Bitmap.createScaledBitmap(original, target.width, target.height, true)
                        }
                        restoreShader = BitmapShader(shaderSource, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                        restoreStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            shader = restoreShader
                            style = Paint.Style.STROKE
                            strokeCap = Paint.Cap.ROUND
                            strokeJoin = Paint.Join.ROUND
                        }
                        restoreDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            shader = restoreShader
                            style = Paint.Style.FILL
                        }
                    }

                    if (stroke.points.size == 1) {
                        val pt = stroke.points.first()
                        canvas.drawCircle(pt.x * width, pt.y * height, radiusPx, restoreDotPaint!!)
                    } else {
                        restoreStrokePaint!!.strokeWidth = strokeWidthPx
                        canvas.drawPath(buildSmoothPath(stroke.points, width, height), restoreStrokePaint)
                    }
                }
                BrushMode.PAN_ZOOM, BrushMode.BOX_ERASE -> Unit
            }
        }
    }

    private fun buildSmoothPath(
        points: List<NormalizedPoint>,
        width: Float,
        height: Float
    ): Path {
        val path = Path()
        val first = points.first()
        var prevX = first.x * width
        var prevY = first.y * height
        path.moveTo(prevX, prevY)

        for (i in 1 until points.size) {
            val currX = points[i].x * width
            val currY = points[i].y * height
            val midX = (prevX + currX) / 2f
            val midY = (prevY + currY) / 2f
            path.quadTo(prevX, prevY, midX, midY)
            prevX = currX
            prevY = currY
        }
        path.lineTo(prevX, prevY)
        return path
    }

    private fun ensureSoftwareArgbBitmap(bitmap: Bitmap): Bitmap {
        return if (bitmap.config == Bitmap.Config.ARGB_8888) {
            bitmap
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        }
    }
}
