package com.tendchen.cleantestpicture.processing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Pure-Kotlin helpers for building Gemini REST endpoints and escaping request text.
 */
internal object GeminiRequestHelper {

    /**
     * Constructs the Gemini `v1beta` `generateContent` endpoint URL for [config].
     */
    fun buildGenerateContentUrl(config: AiCleanerConfig): String {
        val base = config.endpointUrl.trim().trimEnd('/')
            .ifBlank { "https://generativelanguage.googleapis.com/v1beta" }
        val model = config.modelName.trim()
            .removePrefix("models/")
            .ifBlank { "gemini-2.5-flash-image" }
        return "$base/models/$model:generateContent"
    }

    /**
     * Combines the user's base prompt with subtle hints derived from [settings].
     */
    fun buildEffectivePrompt(config: AiCleanerConfig, settings: CleaningSettings): String {
        val base = config.promptInstruction.trim()
            .ifBlank { AiCleanerConfig.DEFAULT_EXAM_CLEAN_PROMPT }

        val extras = mutableListOf<String>()
        if (settings.blackAndWhiteOutput) {
            extras.add("Render the final restored exam sheet in crisp black-and-white grayscale on a pure white background.")
        }
        if (!settings.removeBlueMarks) {
            extras.add("Keep any original blue printed lines or diagrams intact while removing handwritten answers and red grading marks.")
        }

        return if (extras.isEmpty()) {
            base
        } else {
            "$base\n${extras.joinToString(" ")}"
        }
    }
}

/**
 * Real [AiExamCleaner] implementation calling Google's Gemini REST API (`generateContent`
 * with `responseModalities: ["IMAGE", "TEXT"]`) to remove black-pen handwriting, pencil
 * answers, and teacher grading marks while preserving printed exam questions.
 */
class GeminiAiExamCleaner(
    initialConfig: AiCleanerConfig = AiCleanerConfig(),
    private val offlineStrokeReplayer: OfflineExamCleaner = OfflineExamCleaner()
) : AiExamCleaner {

    companion object {
        private const val MAX_UPLOAD_EDGE = 1600
        private const val JPEG_QUALITY = 92
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 95_000
    }

    override var config: AiCleanerConfig = initialConfig
        private set

    override val engineName: String
        get() = "Gemini AI (${config.modelName})"

    override val isAvailable: Boolean
        get() = config.isConfigured

    override fun updateConfig(newConfig: AiCleanerConfig) {
        config = newConfig
    }

    override suspend fun cleanBitmap(
        source: Bitmap,
        settings: CleaningSettings,
        manualStrokes: List<BrushStroke>,
        eraseBoxes: List<EraseBox>
    ): Bitmap = withContext(Dispatchers.IO) {
        val apiKey = config.apiKey.trim()
        require(apiKey.isNotEmpty()) { "請先輸入 Gemini API Key" }

        val prepared = scaleForUpload(source, MAX_UPLOAD_EDGE)
        val base64Jpeg = try {
            encodeJpegBase64(prepared)
        } finally {
            if (prepared !== source) prepared.recycle()
        }

        val prompt = GeminiRequestHelper.buildEffectivePrompt(config, settings)
        val requestJson = buildRequestJson(prompt, base64Jpeg)
        val endpointUrl = GeminiRequestHelper.buildGenerateContentUrl(config)

        val responseBody = executePostRequest(
            endpointUrl = endpointUrl,
            apiKey = apiKey,
            jsonBody = requestJson
        )

        val aiBitmap = parseImageFromResponse(responseBody)

        // Match output orientation/dimensions gently & replay manual edits if present
        val mutableResult = if (aiBitmap.isMutable && aiBitmap.config == Bitmap.Config.ARGB_8888) {
            aiBitmap
        } else {
            aiBitmap.copy(Bitmap.Config.ARGB_8888, true).also { aiBitmap.recycle() }
        }

        if (eraseBoxes.isNotEmpty() || manualStrokes.isNotEmpty()) {
            offlineStrokeReplayer.applyManualEdits(
                target = mutableResult,
                original = source,
                strokes = manualStrokes,
                eraseBoxes = eraseBoxes
            )
        }

        mutableResult
    }

    private fun buildRequestJson(prompt: String, base64Image: String): String {
        val textPart = JSONObject().put("text", prompt)
        val inlineData = JSONObject()
            .put("mimeType", "image/jpeg")
            .put("data", base64Image)
        val imagePart = JSONObject().put("inlineData", inlineData)

        val parts = JSONArray()
            .put(textPart)
            .put(imagePart)

        val content = JSONObject()
            .put("role", "user")
            .put("parts", parts)

        val generationConfig = JSONObject()
            .put("responseModalities", JSONArray().put("IMAGE").put("TEXT"))

        return JSONObject()
            .put("contents", JSONArray().put(content))
            .put("generationConfig", generationConfig)
            .toString()
    }

    private fun executePostRequest(
        endpointUrl: String,
        apiKey: String,
        jsonBody: String
    ): String {
        val connection = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doInput = true
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("x-goog-api-key", apiKey)
        }

        try {
            OutputStreamWriter(connection.outputStream, StandardCharsets.UTF_8).use { writer ->
                writer.write(jsonBody)
                writer.flush()
            }

            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val body = stream?.let { input ->
                BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).use { it.readText() }
            }.orEmpty()

            if (code !in 200..299) {
                throw IllegalStateException(formatHttpError(code, body))
            }
            return body
        } finally {
            connection.disconnect()
        }
    }

    private fun parseImageFromResponse(responseJson: String): Bitmap {
        val root = JSONObject(responseJson)
        val candidates = root.optJSONArray("candidates")
        if (candidates == null || candidates.length() == 0) {
            val blockReason = root.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty()
            val detail = if (blockReason.isNotBlank()) "（原因：$blockReason）" else ""
            throw IllegalStateException("Gemini 未回傳結果$detail")
        }

        val firstCandidate = candidates.getJSONObject(0)
        val parts = firstCandidate.optJSONObject("content")?.optJSONArray("parts")
            ?: throw IllegalStateException("Gemini 回應格式缺少圖片內容")

        val textNotes = mutableListOf<String>()
        for (i in 0 until parts.length()) {
            val part = parts.getJSONObject(i)
            // Skip intermediate reasoning/thought parts emitted by Gemini 3+ image models
            if (part.optBoolean("thought", false)) continue

            val inlineData = part.optJSONObject("inlineData") ?: part.optJSONObject("inline_data")
            if (inlineData != null) {
                val base64 = inlineData.optString("data")
                if (base64.isNotBlank()) {
                    val bytes = Base64.decode(base64, Base64.DEFAULT)
                    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (decoded != null) {
                        return decoded
                    }
                }
            }

            val text = part.optString("text")
            if (text.isNotBlank()) {
                textNotes.add(text.trim())
            }
        }

        val noteSuffix = if (textNotes.isNotEmpty()) {
            "：${textNotes.joinToString(" ").take(140)}"
        } else {
            "（請確認所選模型支援圖片輸出，例如 gemini-2.5-flash-image）"
        }
        throw IllegalStateException("Gemini 未回傳編輯後的圖片$noteSuffix")
    }

    private fun formatHttpError(statusCode: Int, responseBody: String): String {
        val apiMsg = try {
            JSONObject(responseBody).optJSONObject("error")?.optString("message").orEmpty()
        } catch (_: Exception) {
            ""
        }

        return when (statusCode) {
            400 -> "Gemini 請求格式錯誤 (400)：${apiMsg.ifBlank { "請檢查模型名稱是否支援圖片輸出" }}"
            401, 403 -> "API Key 驗證失敗 ($statusCode)：${apiMsg.ifBlank { "請檢查您的 Gemini API Key 是否正確" }}"
            404 -> "找不到指定的模型 (404)：${apiMsg.ifBlank { config.modelName }}"
            429 -> "Gemini API 配額已達上限 (429)：請稍後再試或檢查帳單方案"
            else -> "Gemini 服務錯誤 ($statusCode)：${apiMsg.ifBlank { responseBody.take(120) }}"
        }
    }

    private fun scaleForUpload(source: Bitmap, maxEdge: Int): Bitmap {
        val maxDim = max(source.width, source.height)
        if (maxDim <= maxEdge) return source
        val scale = maxEdge.toFloat() / maxDim.toFloat()
        val targetW = (source.width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (source.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(source, targetW, targetH, true)
    }

    private fun encodeJpegBase64(bitmap: Bitmap): String {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }
}
