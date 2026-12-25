package com.tendchen.cleantestpicture.processing

/**
 * Quick-select cleaning presets tailored to common exam paper scenarios.
 */
enum class CleaningPreset(val displayName: String, val description: String) {
    RED_AND_BLUE(
        displayName = "紅藍筆去痕",
        description = "自動清除紅筆批改（打勾、分數）與藍筆作答，並漂白紙張底色"
    ),
    PENCIL_AND_RED(
        displayName = "鉛筆＋紅筆",
        description = "清除紅筆批改與較淡的鉛筆手寫作答，保留深色印刷題目"
    ),
    RED_ONLY(
        displayName = "僅去紅筆批改",
        description = "只移除紅色/橘色批改與分數，保留考卷原有的藍色圖表或印刷"
    ),
    CLEAN_BW_PRINT(
        displayName = "黑白列印漂白",
        description = "清除彩色筆跡與淡鉛筆並輸出高對比黑白白底，最適合重新列印"
    ),
    CUSTOM(
        displayName = "自訂參數",
        description = "手動微調各項清除靈敏度與白底增強"
    );

    /**
     * Converts this preset into concrete [CleaningSettings].
     */
    fun toSettings(): CleaningSettings = when (this) {
        RED_AND_BLUE -> CleaningSettings(
            removeRedMarks = true,
            redSensitivity = 0.68f,
            removeBlueMarks = true,
            blueSensitivity = 0.58f,
            removeOtherColors = false,
            otherColorSensitivity = 0.50f,
            pencilRemovalStrength = 0.15f,
            whitenBackground = true,
            contrastBoost = 0.25f,
            blackAndWhiteOutput = false,
            preset = this
        )
        PENCIL_AND_RED -> CleaningSettings(
            removeRedMarks = true,
            redSensitivity = 0.70f,
            removeBlueMarks = true,
            blueSensitivity = 0.45f,
            removeOtherColors = false,
            otherColorSensitivity = 0.45f,
            pencilRemovalStrength = 0.58f,
            whitenBackground = true,
            contrastBoost = 0.35f,
            blackAndWhiteOutput = false,
            preset = this
        )
        RED_ONLY -> CleaningSettings(
            removeRedMarks = true,
            redSensitivity = 0.70f,
            removeBlueMarks = false,
            blueSensitivity = 0.50f,
            removeOtherColors = false,
            otherColorSensitivity = 0.50f,
            pencilRemovalStrength = 0.0f,
            whitenBackground = true,
            contrastBoost = 0.15f,
            blackAndWhiteOutput = false,
            preset = this
        )
        CLEAN_BW_PRINT -> CleaningSettings(
            removeRedMarks = true,
            redSensitivity = 0.72f,
            removeBlueMarks = true,
            blueSensitivity = 0.62f,
            removeOtherColors = true,
            otherColorSensitivity = 0.55f,
            pencilRemovalStrength = 0.55f,
            whitenBackground = true,
            contrastBoost = 0.50f,
            blackAndWhiteOutput = true,
            preset = this
        )
        CUSTOM -> CleaningSettings(preset = this)
    }
}

/**
 * Configuration parameters controlling offline automatic exam paper cleaning.
 */
data class CleaningSettings(
    val removeRedMarks: Boolean = true,
    val redSensitivity: Float = 0.68f,
    val removeBlueMarks: Boolean = true,
    val blueSensitivity: Float = 0.58f,
    val removeOtherColors: Boolean = false,
    val otherColorSensitivity: Float = 0.50f,
    val pencilRemovalStrength: Float = 0.15f,
    val whitenBackground: Boolean = true,
    val contrastBoost: Float = 0.25f,
    val blackAndWhiteOutput: Boolean = false,
    val preset: CleaningPreset = CleaningPreset.RED_AND_BLUE
)

/**
 * Interactive canvas editing modes.
 */
enum class BrushMode {
    /** Pan and pinch-to-zoom without modifying pixels. */
    PAN_ZOOM,

    /** Paint clean paper white over missed handwriting (e.g., black pen answers). */
    ERASE,

    /** Restore original image content (e.g., colored illustrations or faint printed lines). */
    RESTORE,

    /** Draw, move, resize, or delete rectangular erase boxes (manual or auto-detected). */
    BOX_ERASE
}

/**
 * A 2D coordinate normalized to `[0f, 1f]` relative to the image width and height,
 * allowing edits made on a preview bitmap to apply accurately to full-resolution exports.
 */
data class NormalizedPoint(
    val x: Float,
    val y: Float
)

/**
 * A single continuous manual touch stroke made with either the erase or restore brush.
 *
 * @property mode Either [BrushMode.ERASE] or [BrushMode.RESTORE].
 * @property normalizedRadius Brush radius relative to `min(imageWidth, imageHeight)`.
 * @property points Ordered path of normalized touch points.
 */
data class BrushStroke(
    val mode: BrushMode,
    val normalizedRadius: Float,
    val points: List<NormalizedPoint>
)

/**
 * Origin of an [EraseBox], used to visually differentiate manually drawn boxes,
 * high-confidence color/pencil auto-detections, and geometric black-ink handwriting proposals.
 */
enum class EraseBoxSource {
    MANUAL,
    AUTO_COLOR_PENCIL,
    AUTO_BLACK_HANDWRITING
}

/**
 * Configuration options for offline automatic erase-region detection.
 */
data class AutoDetectOptions(
    val includeColorAndPencil: Boolean = true,
    val includeBlackHandwriting: Boolean = true,
    val sensitivity: Float = 0.55f
)

/**
 * An editable rectangular erase region in normalized `[0f, 1f]` image coordinates.
 *
 * Can be created manually by dragging in [BrushMode.BOX_ERASE] or automatically proposed
 * by [EraseRegionDetector] for the user to resize, reposition, or delete.
 */
data class EraseBox(
    val id: String = java.util.UUID.randomUUID().toString(),
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val source: EraseBoxSource = EraseBoxSource.MANUAL
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val isAutoDetected: Boolean get() = source != EraseBoxSource.MANUAL

    /**
     * Returns a copy with coordinates ordered (`left <= right`, `top <= bottom`) and clamped to `[0f, 1f]`.
     */
    fun normalized(): EraseBox {
        val l = minOf(left, right).coerceIn(0f, 1f)
        val r = maxOf(left, right).coerceIn(0f, 1f)
        val t = minOf(top, bottom).coerceIn(0f, 1f)
        val b = maxOf(top, bottom).coerceIn(0f, 1f)
        return copy(left = l, top = t, right = r, bottom = b)
    }
}
