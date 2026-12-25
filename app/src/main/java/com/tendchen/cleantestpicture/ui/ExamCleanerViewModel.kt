package com.tendchen.cleantestpicture.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tendchen.cleantestpicture.data.DocumentRepository
import com.tendchen.cleantestpicture.data.ExamPage
import com.tendchen.cleantestpicture.data.UsageStatsRepository
import com.tendchen.cleantestpicture.data.UsageStatsSnapshot
import com.tendchen.cleantestpicture.processing.AiCleanerConfig
import com.tendchen.cleantestpicture.processing.AiConfigStore
import com.tendchen.cleantestpicture.processing.AiExamCleaner
import com.tendchen.cleantestpicture.processing.AutoDetectOptions
import com.tendchen.cleantestpicture.processing.BrushMode
import com.tendchen.cleantestpicture.processing.BrushStroke
import com.tendchen.cleantestpicture.processing.CleaningPreset
import com.tendchen.cleantestpicture.processing.CleaningSettings
import com.tendchen.cleantestpicture.processing.EraseBox
import com.tendchen.cleantestpicture.processing.EraseBoxSource
import com.tendchen.cleantestpicture.processing.EraseRegionDetector
import com.tendchen.cleantestpicture.processing.GeminiAiExamCleaner
import com.tendchen.cleantestpicture.processing.OfflineExamCleaner
import com.tendchen.cleantestpicture.processing.PerspectiveQuad
import com.tendchen.cleantestpicture.processing.PerspectiveTransform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Bottom control panel tabs in the exam editor workspace.
 */
enum class EditorTab(val title: String) {
    AUTO_CLEAN("自動去痕"),
    MANUAL_BRUSH("手動修補"),
    AI_CLEAN("Gemini AI")
}

/**
 * Immutable UI state for the CleanTestPicture app.
 */
data class ExamUiState(
    val pages: List<ExamPage> = emptyList(),
    val currentPageIndex: Int = 0,
    val brushMode: BrushMode = BrushMode.PAN_ZOOM,
    val normalizedBrushRadius: Float = 0.024f,
    val selectedBoxId: String? = null,
    val previewBoxesTranslucent: Boolean = true,
    val autoDetectOptions: AutoDetectOptions = AutoDetectOptions(),
    val showOriginalComparison: Boolean = false,
    val isEditingPerspective: Boolean = false,
    val activeEditorTab: EditorTab = EditorTab.AUTO_CLEAN,
    val isLoadingDocument: Boolean = false,
    val isProcessingPreview: Boolean = false,
    val isRunningAi: Boolean = false,
    val exportProgressMessage: String? = null,
    val aiConfig: AiCleanerConfig = AiCleanerConfig(),
    val isAiEngineAvailable: Boolean = false,
    val showInfoDialog: Boolean = false,
    val isRefreshingStats: Boolean = false,
    val usageStats: UsageStatsSnapshot = UsageStatsSnapshot(dateKey = "")
) {
    val currentPage: ExamPage?
        get() = pages.getOrNull(currentPageIndex)

    val hasDocument: Boolean
        get() = pages.isNotEmpty()
}

/**
 * One-shot UI events emitted by [ExamCleanerViewModel].
 */
sealed class ExamUiEvent {
    data class ShowMessage(val message: String) : ExamUiEvent()
    data class ShareFile(
        val uri: Uri,
        val mimeType: String,
        val chooserTitle: String
    ) : ExamUiEvent()
}

/**
 * Coordinates document import, 4-point perspective crop & deskew, multi-page editing state,
 * debounced offline cleaning previews, Gemini AI handwriting removal, manual brush undo/redo,
 * and PNG/PDF/Print export.
 */
class ExamCleanerViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = DocumentRepository(application.applicationContext)
    private val usageStatsRepository = UsageStatsRepository(application.applicationContext)
    private val aiConfigStore = AiConfigStore(application.applicationContext)
    private val offlineCleaner = OfflineExamCleaner()
    private val aiCleaner: AiExamCleaner = GeminiAiExamCleaner(
        initialConfig = aiConfigStore.load(),
        offlineStrokeReplayer = offlineCleaner
    )

    private val _uiState = MutableStateFlow(
        ExamUiState(
            aiConfig = aiCleaner.config,
            isAiEngineAvailable = aiCleaner.isAvailable,
            usageStats = usageStatsRepository.loadCachedSnapshot()
        )
    )
    val uiState: StateFlow<ExamUiState> = _uiState.asStateFlow()

    private val _events = MutableSharedFlow<ExamUiEvent>()
    val events: SharedFlow<ExamUiEvent> = _events.asSharedFlow()

    private var pendingCameraFile: File? = null
    private var previewRenderJob: Job? = null

    init {
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshingStats = true) }
            val synced = usageStatsRepository.recordSessionAndSync()
            _uiState.update { it.copy(usageStats = synced, isRefreshingStats = false) }
        }
    }

    // ---- Info & Usage Statistics ----

    fun openInfoDialog() {
        _uiState.update { it.copy(showInfoDialog = true) }
        refreshUsageStats()
    }

    fun closeInfoDialog() {
        _uiState.update { it.copy(showInfoDialog = false) }
    }

    fun refreshUsageStats() {
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshingStats = true) }
            val updated = usageStatsRepository.refreshStats()
            _uiState.update { it.copy(usageStats = updated, isRefreshingStats = false) }
        }
    }

    fun updateStatsSyncEndpoint(rawUrl: String) {
        usageStatsRepository.saveSyncEndpoint(rawUrl)
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshingStats = true) }
            val synced = usageStatsRepository.refreshStats()
            _uiState.update { it.copy(usageStats = synced, isRefreshingStats = false) }
            if (synced.isCloudSynced) {
                emitMessage("已連線雲端統計並同步最新數據")
            } else if (rawUrl.isBlank()) {
                emitMessage("已切換為本機統計模式")
            } else {
                emitMessage(synced.syncStatusMessage)
            }
        }
    }

    /**
     * Prepares a temporary file and [Uri] for the system camera activity.
     */
    fun prepareCameraCaptureUri(): Uri {
        val (file, uri) = repository.createCameraCaptureTarget()
        pendingCameraFile = file
        return uri
    }

    /**
     * Called when the system camera activity finishes capturing an exam photo.
     */
    fun onCameraCaptureResult(success: Boolean) {
        val file = pendingCameraFile
        pendingCameraFile = null
        if (!success || file == null || !file.exists()) return

        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingDocument = true) }
            try {
                val page = repository.importCapturedFile(file)
                loadPagesIntoWorkspace(listOf(page))
            } catch (e: Exception) {
                emitMessage("無法載入拍攝照片：${e.localizedMessage ?: "未知錯誤"}")
            } finally {
                _uiState.update { it.copy(isLoadingDocument = false) }
            }
        }
    }

    /**
     * Imports one or more selected images from the gallery or document picker.
     */
    fun importImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingDocument = true) }
            try {
                val pages = repository.importImages(uris)
                loadPagesIntoWorkspace(pages)
            } catch (e: Exception) {
                emitMessage("圖片匯入失敗：${e.localizedMessage ?: "未知錯誤"}")
            } finally {
                _uiState.update { it.copy(isLoadingDocument = false) }
            }
        }
    }

    /**
     * Imports a PDF exam file and renders all pages for editing.
     */
    fun importPdf(uri: Uri) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingDocument = true) }
            try {
                val pages = repository.importPdf(uri)
                loadPagesIntoWorkspace(pages)
                emitMessage("已匯入 PDF，共 ${pages.size} 頁")
            } catch (e: Exception) {
                emitMessage("PDF 匯入失敗：${e.localizedMessage ?: "不支援或受密碼保護的檔案"}")
            } finally {
                _uiState.update { it.copy(isLoadingDocument = false) }
            }
        }
    }

    /**
     * Returns to the home import screen and clears the active document.
     */
    fun closeDocument() {
        previewRenderJob?.cancel()
        _uiState.update {
            it.copy(
                pages = emptyList(),
                currentPageIndex = 0,
                brushMode = BrushMode.PAN_ZOOM,
                showOriginalComparison = false,
                isEditingPerspective = false,
                activeEditorTab = EditorTab.AUTO_CLEAN,
                isProcessingPreview = false,
                isRunningAi = false
            )
        }
    }

    /**
     * Switches the active page in a multi-page document.
     */
    fun selectPage(index: Int) {
        val state = _uiState.value
        if (index !in state.pages.indices || index == state.currentPageIndex) return

        _uiState.update {
            it.copy(
                currentPageIndex = index,
                selectedBoxId = null,
                showOriginalComparison = false,
                isEditingPerspective = false
            )
        }

        val targetPage = _uiState.value.pages[index]
        if (targetPage.activeCleanBase == null) {
            scheduleAutoCleanPreview(pageId = targetPage.id, debounceMs = 0L)
        }
    }

    fun selectEditorTab(tab: EditorTab) {
        _uiState.update { current ->
            val updatedBrush = when (tab) {
                EditorTab.MANUAL_BRUSH -> {
                    if (current.brushMode == BrushMode.PAN_ZOOM) BrushMode.ERASE else current.brushMode
                }
                EditorTab.AUTO_CLEAN, EditorTab.AI_CLEAN -> BrushMode.PAN_ZOOM
            }
            current.copy(
                activeEditorTab = tab,
                brushMode = updatedBrush,
                selectedBoxId = if (updatedBrush == BrushMode.BOX_ERASE) current.selectedBoxId else null
            )
        }
    }

    fun setBrushMode(mode: BrushMode) {
        _uiState.update {
            it.copy(
                brushMode = mode,
                selectedBoxId = if (mode == BrushMode.BOX_ERASE) it.selectedBoxId else null
            )
        }
    }

    fun setBrushRadius(normalizedRadius: Float) {
        _uiState.update {
            it.copy(normalizedBrushRadius = normalizedRadius.coerceIn(0.008f, 0.075f))
        }
    }

    fun setPreviewBoxesTranslucent(translucent: Boolean) {
        _uiState.update { it.copy(previewBoxesTranslucent = translucent) }
    }

    fun setShowOriginalComparison(show: Boolean) {
        _uiState.update { it.copy(showOriginalComparison = show) }
    }

    // ---- Perspective Crop & Deskew ----

    fun openPerspectiveCrop() {
        if (_uiState.value.currentPage == null) return
        _uiState.update { it.copy(isEditingPerspective = true, showOriginalComparison = false) }
    }

    fun cancelPerspectiveCrop() {
        _uiState.update { it.copy(isEditingPerspective = false) }
    }

    fun autoDetectQuadForCurrentPage(): PerspectiveQuad {
        val page = _uiState.value.currentPage ?: return PerspectiveQuad.FULL
        return PerspectiveTransform.detectDocumentQuad(page.previewOriginal)
    }

    /**
     * Applies a 4-point perspective crop & deskew [quad] to the current page, re-warping the
     * preview image and refreshing the automatic cleaning pipeline.
     */
    fun applyPerspectiveCrop(quad: PerspectiveQuad) {
        val page = _uiState.value.currentPage ?: return
        _uiState.update { it.copy(isEditingPerspective = false, isProcessingPreview = true) }

        viewModelScope.launch {
            try {
                val warped = withContext(Dispatchers.Default) {
                    if (quad.isFullFrame()) {
                        null
                    } else {
                        PerspectiveTransform.warpBitmap(
                            source = page.previewOriginal,
                            quad = quad,
                            maxOutputEdge = 1280
                        )
                    }
                }

                updatePageById(page.id) {
                    it.copy(
                        perspectiveQuad = quad,
                        previewWarped = warped,
                        previewAutoCleaned = null,
                        previewFinal = null,
                        aiCleanedFile = null,
                        previewAiCleaned = null,
                        useAiResult = false,
                        eraseBoxes = emptyList(),
                        strokes = emptyList(),
                        redoStack = emptyList()
                    )
                }
                _uiState.update { it.copy(selectedBoxId = null) }

                scheduleAutoCleanPreview(pageId = page.id, debounceMs = 0L)
                emitMessage(
                    if (quad.isFullFrame()) "已還原為完整原圖範圍" else "已完成透視裁切與拉平校正"
                )
            } catch (e: Exception) {
                _uiState.update { it.copy(isProcessingPreview = false) }
                emitMessage("透視校正失敗：${e.localizedMessage ?: "請調整四個角點位置"}")
            }
        }
    }

    // ---- Offline Auto Cleaning ----

    /**
     * Applies a quick [CleaningPreset] to the current page.
     */
    fun applyPreset(preset: CleaningPreset) {
        updateCurrentPageSettings { preset.toSettings() }
    }

    /**
     * Updates the current page's [CleaningSettings] and schedules a debounced preview refresh.
     */
    fun updateCurrentPageSettings(transform: (CleaningSettings) -> CleaningSettings) {
        val page = _uiState.value.currentPage ?: return
        val newSettings = transform(page.settings)
        updatePageById(page.id) {
            it.copy(settings = newSettings, useAiResult = false)
        }
        scheduleAutoCleanPreview(pageId = page.id, debounceMs = 70L)
    }

    /**
     * Copies the current page's [CleaningSettings] to all pages in the document.
     */
    fun applySettingsToAllPages() {
        val current = _uiState.value.currentPage ?: return
        val sharedSettings = current.settings
        _uiState.update { state ->
            state.copy(
                pages = state.pages.map { page ->
                    if (page.id == current.id) {
                        page
                    } else {
                        page.copy(
                            settings = sharedSettings,
                            useAiResult = false,
                            previewAutoCleaned = null,
                            previewFinal = null
                        )
                    }
                }
            )
        }
        emitMessage("已將目前的去痕設定套用到全部 ${_uiState.value.pages.size} 頁")
    }

    // ---- Editable Erase Boxes & Auto-Detection ----

    fun selectBox(boxId: String?) {
        _uiState.update { it.copy(selectedBoxId = boxId) }
    }

    fun addEraseBox(box: EraseBox) {
        val page = _uiState.value.currentPage ?: return
        val normalized = box.normalized()
        updatePageById(page.id) { it.copy(eraseBoxes = it.eraseBoxes + normalized) }
        _uiState.update { it.copy(selectedBoxId = normalized.id) }
        refreshManualEditsOnPreview(page.id)
    }

    fun updateEraseBox(box: EraseBox) {
        val page = _uiState.value.currentPage ?: return
        val normalized = box.normalized()
        updatePageById(page.id) {
            it.copy(
                eraseBoxes = it.eraseBoxes.map { existing ->
                    if (existing.id == normalized.id) normalized else existing
                }
            )
        }
        refreshManualEditsOnPreview(page.id)
    }

    fun deleteEraseBox(boxId: String) {
        val page = _uiState.value.currentPage ?: return
        updatePageById(page.id) {
            it.copy(eraseBoxes = it.eraseBoxes.filterNot { box -> box.id == boxId })
        }
        _uiState.update {
            if (it.selectedBoxId == boxId) it.copy(selectedBoxId = null) else it
        }
        refreshManualEditsOnPreview(page.id)
    }

    fun clearAllEraseBoxes() {
        val page = _uiState.value.currentPage ?: return
        if (page.eraseBoxes.isEmpty()) return
        updatePageById(page.id) { it.copy(eraseBoxes = emptyList()) }
        _uiState.update { it.copy(selectedBoxId = null) }
        refreshManualEditsOnPreview(page.id)
        emitMessage("已清除本頁所有消除框")
    }

    fun updateAutoDetectOptions(transform: (AutoDetectOptions) -> AutoDetectOptions) {
        _uiState.update { it.copy(autoDetectOptions = transform(it.autoDetectOptions)) }
    }

    /**
     * Automatically detects likely grading/handwriting clusters (color, pencil, and optionally
     * geometric black-ink handwriting) on the current page and adds them as editable [EraseBox]
     * regions for the user to resize, move, or delete.
     */
    fun autoDetectEraseBoxes() {
        val page = _uiState.value.currentPage ?: return
        val options = _uiState.value.autoDetectOptions
        viewModelScope.launch {
            _uiState.update { it.copy(isProcessingPreview = true) }
            try {
                val detected = withContext(Dispatchers.Default) {
                    EraseRegionDetector.detect(
                        bitmap = page.effectivePreviewSource,
                        options = options
                    )
                }

                // Keep user's manually drawn boxes and replace previous auto-detected proposals
                val manualBoxes = page.eraseBoxes.filterNot { it.isAutoDetected }
                val combined = manualBoxes + detected

                updatePageById(page.id) { it.copy(eraseBoxes = combined) }
                _uiState.update {
                    it.copy(
                        brushMode = BrushMode.BOX_ERASE,
                        previewBoxesTranslucent = true,
                        selectedBoxId = detected.firstOrNull()?.id
                    )
                }
                refreshManualEditsOnPreview(page.id)

                if (detected.isEmpty()) {
                    emitMessage("未偵測到明顯作答區，可提高靈敏度或直接單指拖曳框選")
                } else {
                    val colorCount = detected.count { it.source == EraseBoxSource.AUTO_COLOR_PENCIL }
                    val blackCount = detected.count { it.source == EraseBoxSource.AUTO_BLACK_HANDWRITING }
                    emitMessage("已框選 ${detected.size} 處（彩／鉛筆 $colorCount、黑筆手寫 $blackCount），可拖曳微調或點 × 刪除")
                }
            } finally {
                _uiState.update { it.copy(isProcessingPreview = false) }
            }
        }
    }

    // ---- Manual Brush Editing ----

    /**
     * Commits a completed manual erase/restore stroke to the current page and updates preview immediately.
     */
    fun commitBrushStroke(stroke: BrushStroke) {
        val page = _uiState.value.currentPage ?: return
        if (stroke.points.isEmpty()) return

        val updatedStrokes = page.strokes + stroke
        updatePageById(page.id) {
            it.copy(strokes = updatedStrokes, redoStack = emptyList())
        }
        refreshManualEditsOnPreview(page.id)
    }

    fun undoStroke() {
        val page = _uiState.value.currentPage ?: return
        if (page.strokes.isEmpty()) return

        val popped = page.strokes.last()
        updatePageById(page.id) {
            it.copy(
                strokes = it.strokes.dropLast(1),
                redoStack = it.redoStack + popped
            )
        }
        refreshManualEditsOnPreview(page.id)
    }

    fun redoStroke() {
        val page = _uiState.value.currentPage ?: return
        if (page.redoStack.isEmpty()) return

        val restored = page.redoStack.last()
        updatePageById(page.id) {
            it.copy(
                strokes = it.strokes + restored,
                redoStack = it.redoStack.dropLast(1)
            )
        }
        refreshManualEditsOnPreview(page.id)
    }

    fun clearManualStrokes() {
        val page = _uiState.value.currentPage ?: return
        if (page.strokes.isEmpty()) return

        updatePageById(page.id) {
            it.copy(strokes = emptyList(), redoStack = emptyList())
        }
        refreshManualEditsOnPreview(page.id)
        emitMessage("已清除本頁手動筆刷")
    }

    // ---- Gemini AI Cleaning ----

    /**
     * Persists and applies updates to the Gemini AI cleaner configuration.
     */
    fun updateAiConfig(newConfig: AiCleanerConfig) {
        aiCleaner.updateConfig(newConfig)
        aiConfigStore.save(newConfig)
        _uiState.update {
            it.copy(
                aiConfig = aiCleaner.config,
                isAiEngineAvailable = aiCleaner.isAvailable
            )
        }
    }

    /**
     * Toggles between the cached Gemini AI cleaned result and the offline algorithm result
     * on the current page.
     */
    fun toggleUseAiResult(useAi: Boolean) {
        val page = _uiState.value.currentPage ?: return
        if (useAi && !page.hasAiResult) return

        updatePageById(page.id) { it.copy(useAiResult = useAi) }
        val updated = _uiState.value.pages.find { it.id == page.id } ?: return
        if (updated.activeCleanBase == null) {
            scheduleAutoCleanPreview(pageId = page.id, debounceMs = 0L)
        } else {
            refreshManualEditsOnPreview(page.id)
        }
    }

    /**
     * Uploads the perspective-corrected exam page to Gemini AI to remove black-pen handwriting,
     * pencil answers, and grading marks, caching the high-resolution result locally for export.
     */
    fun runAiCleanerOnCurrentPage() {
        val page = _uiState.value.currentPage ?: return
        if (!aiCleaner.isAvailable) {
            emitMessage("請先在下方填入您的 Gemini API Key")
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isRunningAi = true, showOriginalComparison = false) }
            try {
                val uploadSource = repository.loadHighResWarpedSource(page, maxEdge = 1600)
                val aiHighRes = try {
                    aiCleaner.cleanBitmap(
                        source = uploadSource,
                        settings = page.settings,
                        manualStrokes = emptyList()
                    )
                } finally {
                    uploadSource.recycle()
                }

                val cachedFile = repository.saveAiCleanedBitmap(page.id, aiHighRes)
                val previewAi = withContext(Dispatchers.Default) {
                    scaleForPreview(aiHighRes, maxEdge = 1280)
                }
                if (previewAi !== aiHighRes) {
                    aiHighRes.recycle()
                }

                val finalBitmap = compositeManualEdits(
                    baseClean = previewAi,
                    original = page.effectivePreviewSource,
                    strokes = page.strokes,
                    eraseBoxes = page.eraseBoxes
                )

                updatePageById(page.id) {
                    it.copy(
                        aiCleanedFile = cachedFile,
                        previewAiCleaned = previewAi,
                        useAiResult = true,
                        previewFinal = finalBitmap
                    )
                }
                emitMessage("Gemini AI 清除完成！可搭配手動筆刷微調或直接匯出")
            } catch (e: Exception) {
                emitMessage(e.localizedMessage ?: "Gemini AI 清除失敗，請檢查網路或 API Key")
            } finally {
                _uiState.update { it.copy(isRunningAi = false) }
            }
        }
    }

    // ---- Export / Share / Print ----

    /**
     * Saves the currently active page as a high-resolution PNG to the device Gallery.
     */
    fun saveCurrentPageToGallery() {
        val page = _uiState.value.currentPage ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(exportProgressMessage = "正在輸出高解析度考卷圖片…") }
            try {
                val result = repository.savePageImageToGallery(page, offlineCleaner)
                emitMessage(result.description)
            } catch (e: Exception) {
                emitMessage("儲存圖片失敗：${e.localizedMessage ?: "未知錯誤"}")
            } finally {
                _uiState.update { it.copy(exportProgressMessage = null) }
            }
        }
    }

    /**
     * Writes all pages into a multi-page PDF at the SAF [targetUri].
     */
    fun exportAllPagesToPdf(targetUri: Uri) {
        val pages = _uiState.value.pages
        if (pages.isEmpty()) return

        viewModelScope.launch {
            _uiState.update { it.copy(exportProgressMessage = "正在產生 PDF 考卷…") }
            try {
                val result = repository.exportPagesToPdfUri(
                    pages = pages,
                    cleaner = offlineCleaner,
                    targetUri = targetUri
                ) { current, total ->
                    _uiState.update {
                        it.copy(exportProgressMessage = "正在處理第 $current / $total 頁…")
                    }
                }
                emitMessage(result.description)
            } catch (e: Exception) {
                emitMessage("PDF 匯出失敗：${e.localizedMessage ?: "未知錯誤"}")
            } finally {
                _uiState.update { it.copy(exportProgressMessage = null) }
            }
        }
    }

    /**
     * Shares the current page as PNG via Android's share sheet.
     */
    fun shareCurrentPageAsPng() {
        val page = _uiState.value.currentPage ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(exportProgressMessage = "正在準備分享圖片…") }
            try {
                val uri = repository.createShareablePngUri(page, offlineCleaner)
                _events.emit(
                    ExamUiEvent.ShareFile(
                        uri = uri,
                        mimeType = "image/png",
                        chooserTitle = "分享還原後的考卷圖片"
                    )
                )
            } catch (e: Exception) {
                emitMessage("分享圖片失敗：${e.localizedMessage ?: "未知錯誤"}")
            } finally {
                _uiState.update { it.copy(exportProgressMessage = null) }
            }
        }
    }

    /**
     * Shares all pages as a multi-page PDF via Android's share sheet.
     */
    fun shareAllPagesAsPdf() {
        val pages = _uiState.value.pages
        if (pages.isEmpty()) return

        viewModelScope.launch {
            _uiState.update { it.copy(exportProgressMessage = "正在產生分享用 PDF…") }
            try {
                val uri = repository.createShareablePdfUri(
                    pages = pages,
                    cleaner = offlineCleaner
                ) { current, total ->
                    _uiState.update {
                        it.copy(exportProgressMessage = "正在輸出第 $current / $total 頁…")
                    }
                }
                _events.emit(
                    ExamUiEvent.ShareFile(
                        uri = uri,
                        mimeType = "application/pdf",
                        chooserTitle = "分享還原後的考卷 PDF"
                    )
                )
            } catch (e: Exception) {
                emitMessage("分享 PDF 失敗：${e.localizedMessage ?: "未知錯誤"}")
            } finally {
                _uiState.update { it.copy(exportProgressMessage = null) }
            }
        }
    }

    /**
     * Sends the current cleaned page straight to the system print dialog.
     */
    fun printCurrentPage() {
        val page = _uiState.value.currentPage ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(exportProgressMessage = "正在準備列印考卷…") }
            try {
                repository.printPage(page, offlineCleaner)
            } catch (e: Exception) {
                emitMessage("列印失敗：${e.localizedMessage ?: "未知錯誤"}")
            } finally {
                _uiState.update { it.copy(exportProgressMessage = null) }
            }
        }
    }

    fun suggestedPdfFileName(): String = repository.suggestedPdfFileName()

    private fun loadPagesIntoWorkspace(pages: List<ExamPage>) {
        if (pages.isEmpty()) return
        previewRenderJob?.cancel()
        _uiState.update {
            it.copy(
                pages = pages,
                currentPageIndex = 0,
                brushMode = BrushMode.PAN_ZOOM,
                selectedBoxId = null,
                showOriginalComparison = false,
                isEditingPerspective = false,
                activeEditorTab = EditorTab.AUTO_CLEAN
            )
        }
        scheduleAutoCleanPreview(pageId = pages.first().id, debounceMs = 0L)
    }

    private fun scheduleAutoCleanPreview(pageId: String, debounceMs: Long) {
        previewRenderJob?.cancel()
        previewRenderJob = viewModelScope.launch {
            if (debounceMs > 0L) {
                delay(debounceMs)
            }
            val page = _uiState.value.pages.find { it.id == pageId } ?: return@launch
            _uiState.update { it.copy(isProcessingPreview = true) }

            try {
                val baseSource = page.effectivePreviewSource
                val autoCleaned = offlineCleaner.cleanBitmap(
                    source = baseSource,
                    settings = page.settings,
                    manualStrokes = emptyList(),
                    eraseBoxes = emptyList()
                )
                val finalBitmap = compositeManualEdits(
                    baseClean = autoCleaned,
                    original = baseSource,
                    strokes = page.strokes,
                    eraseBoxes = page.eraseBoxes
                )
                updatePageById(pageId) {
                    it.copy(
                        previewAutoCleaned = autoCleaned,
                        previewFinal = if (it.useAiResult && it.previewAiCleaned != null) {
                            it.previewFinal
                        } else {
                            finalBitmap
                        }
                    )
                }
            } finally {
                _uiState.update { it.copy(isProcessingPreview = false) }
            }
        }
    }

    private fun refreshManualEditsOnPreview(pageId: String) {
        val page = _uiState.value.pages.find { it.id == pageId } ?: return
        val base = page.activeCleanBase ?: return

        viewModelScope.launch {
            val finalBitmap = compositeManualEdits(
                baseClean = base,
                original = page.effectivePreviewSource,
                strokes = page.strokes,
                eraseBoxes = page.eraseBoxes
            )
            updatePageById(pageId) { it.copy(previewFinal = finalBitmap) }
        }
    }

    private suspend fun compositeManualEdits(
        baseClean: Bitmap,
        original: Bitmap,
        strokes: List<BrushStroke>,
        eraseBoxes: List<EraseBox>
    ): Bitmap = withContext(Dispatchers.Default) {
        if (strokes.isEmpty() && eraseBoxes.isEmpty()) return@withContext baseClean
        val copy = baseClean.copy(Bitmap.Config.ARGB_8888, true)
        offlineCleaner.applyManualEdits(
            target = copy,
            original = original,
            strokes = strokes,
            eraseBoxes = eraseBoxes
        )
        copy
    }

    private fun scaleForPreview(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val maxDim = max(bitmap.width, bitmap.height)
        if (maxDim <= maxEdge) return bitmap
        val scale = maxEdge.toFloat() / maxDim.toFloat()
        val w = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val h = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, w, h, true)
    }

    private fun updatePageById(pageId: String, transform: (ExamPage) -> ExamPage) {
        _uiState.update { state ->
            state.copy(
                pages = state.pages.map { page ->
                    if (page.id == pageId) transform(page) else page
                }
            )
        }
    }

    private fun emitMessage(message: String) {
        viewModelScope.launch {
            _events.emit(ExamUiEvent.ShowMessage(message))
        }
    }
}
