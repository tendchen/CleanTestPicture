package com.tendchen.cleantestpicture.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Brush
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Print
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.tendchen.cleantestpicture.data.ExamPage
import com.tendchen.cleantestpicture.processing.AiCleanerConfig
import com.tendchen.cleantestpicture.processing.AutoDetectOptions
import com.tendchen.cleantestpicture.processing.BrushMode
import com.tendchen.cleantestpicture.processing.BrushStroke
import com.tendchen.cleantestpicture.processing.CleaningPreset
import com.tendchen.cleantestpicture.processing.CleaningSettings
import com.tendchen.cleantestpicture.processing.EraseBox
import com.tendchen.cleantestpicture.ui.EditorTab
import com.tendchen.cleantestpicture.ui.ExamUiState
import com.tendchen.cleantestpicture.ui.components.ExamCanvas
import kotlin.math.roundToInt

/**
 * Full exam editing workspace with zoomable canvas, perspective crop trigger, multi-page switcher,
 * offline automatic cleaning sliders, manual erase/restore brush + editable box selection controls,
 * Gemini AI handwriting removal panel, and PNG/PDF/Print export sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    uiState: ExamUiState,
    onCloseDocument: () -> Unit,
    onSelectPage: (Int) -> Unit,
    onSelectTab: (EditorTab) -> Unit,
    onOpenPerspectiveCrop: () -> Unit,
    onToggleCompareOriginal: (Boolean) -> Unit,
    onApplyPreset: (CleaningPreset) -> Unit,
    onUpdateSettings: ((CleaningSettings) -> CleaningSettings) -> Unit,
    onApplySettingsToAllPages: () -> Unit,
    onSetBrushMode: (BrushMode) -> Unit,
    onSetBrushRadius: (Float) -> Unit,
    onSetPreviewBoxesTranslucent: (Boolean) -> Unit,
    onCommitStroke: (BrushStroke) -> Unit,
    onSelectBox: (String?) -> Unit,
    onAddBox: (EraseBox) -> Unit,
    onUpdateBox: (EraseBox) -> Unit,
    onDeleteBox: (String) -> Unit,
    onClearAllBoxes: () -> Unit,
    onAutoDetectBoxes: () -> Unit,
    onUpdateAutoDetectOptions: ((AutoDetectOptions) -> AutoDetectOptions) -> Unit,
    onUndoStroke: () -> Unit,
    onRedoStroke: () -> Unit,
    onClearStrokes: () -> Unit,
    onUpdateAiConfig: (AiCleanerConfig) -> Unit,
    onRunAiCleaner: () -> Unit,
    onToggleUseAiResult: (Boolean) -> Unit,
    onSaveCurrentImage: () -> Unit,
    onExportAllPdf: () -> Unit,
    onShareCurrentImage: () -> Unit,
    onShareAllPdf: () -> Unit,
    onPrintCurrentPage: () -> Unit,
    modifier: Modifier = Modifier
) {
    val page = uiState.currentPage ?: return
    var showExportSheet by remember { mutableStateOf(false) }
    var isAdjustingBrushSize by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                val titleText = if (uiState.pages.size > 1) {
                    "考卷 (${uiState.currentPageIndex + 1}/${uiState.pages.size})"
                } else {
                    "考卷編輯"
                }
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            },
            navigationIcon = {
                IconButton(onClick = onCloseDocument) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "返回首頁"
                    )
                }
            },
            actions = {
                IconButton(onClick = onOpenPerspectiveCrop) {
                    Icon(
                        imageVector = Icons.Rounded.Crop,
                        contentDescription = "透視裁切校正",
                        tint = if (page.hasPerspectiveCrop) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                FilterChip(
                    selected = uiState.showOriginalComparison,
                    onClick = { onToggleCompareOriginal(!uiState.showOriginalComparison) },
                    label = { Text("原圖") },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Compare,
                            contentDescription = "對比原圖",
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    modifier = Modifier.padding(end = 6.dp)
                )
                FilledTonalButton(
                    onClick = { showExportSheet = true },
                    modifier = Modifier.padding(end = 8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SaveAlt,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("輸出")
                }
            }
        )

        // Multi-page switcher bar (for PDFs or multi-photo imports)
        if (uiState.pages.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                uiState.pages.forEachIndexed { idx, examPage ->
                    FilterChip(
                        selected = idx == uiState.currentPageIndex,
                        onClick = { onSelectPage(idx) },
                        label = {
                            val badge = if (examPage.useAiResult) " · AI" else ""
                            Text("第 ${examPage.pageNumber} 頁$badge")
                        }
                    )
                }
            }
        }

        // Interactive Exam Preview Canvas
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            val displayBitmap = when {
                uiState.showOriginalComparison -> page.effectivePreviewSource
                uiState.brushMode == BrushMode.BOX_ERASE && uiState.previewBoxesTranslucent ->
                    page.activeCleanBase ?: page.effectivePreviewSource
                else -> page.previewFinal ?: page.effectivePreviewSource
            }

            ExamCanvas(
                pageId = "${page.id}_${page.perspectiveQuad.hashCode()}",
                bitmap = displayBitmap,
                brushMode = uiState.brushMode,
                normalizedBrushRadius = uiState.normalizedBrushRadius,
                showBrushSizePreview = isAdjustingBrushSize,
                isShowingOriginal = uiState.showOriginalComparison,
                eraseBoxes = page.eraseBoxes,
                selectedBoxId = uiState.selectedBoxId,
                onCommitStroke = onCommitStroke,
                onSelectBox = onSelectBox,
                onAddBox = onAddBox,
                onUpdateBox = onUpdateBox,
                onDeleteBox = onDeleteBox
            )

            // Active engine indicator pill when displaying Gemini AI output
            if (!uiState.showOriginalComparison && page.useAiResult && page.hasAiResult) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f),
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(12.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "Gemini AI 去痕結果",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }

            if (uiState.isProcessingPreview) {
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                    shape = RoundedCornerShape(999.dp),
                    shadowElevation = 2.dp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "處理中…",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }
            }
        }

        // Bottom Editor Control Panel
        Surface(
            tonalElevation = 4.dp,
            shadowElevation = 8.dp,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                PrimaryTabRow(
                    selectedTabIndex = uiState.activeEditorTab.ordinal
                ) {
                    EditorTab.entries.forEach { tab ->
                        Tab(
                            selected = uiState.activeEditorTab == tab,
                            onClick = { onSelectTab(tab) },
                            text = { Text(tab.title, maxLines = 1) },
                            icon = {
                                val icon = when (tab) {
                                    EditorTab.AUTO_CLEAN -> Icons.Rounded.AutoFixHigh
                                    EditorTab.MANUAL_BRUSH -> Icons.Rounded.Brush
                                    EditorTab.AI_CLEAN -> Icons.Rounded.AutoAwesome
                                }
                                Icon(
                                    imageVector = icon,
                                    contentDescription = tab.title,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 200.dp, max = 270.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    when (uiState.activeEditorTab) {
                        EditorTab.AUTO_CLEAN -> AutoCleanControls(
                            settings = page.settings,
                            hasPerspectiveCrop = page.hasPerspectiveCrop,
                            hasMultiplePages = uiState.pages.size > 1,
                            onOpenPerspectiveCrop = onOpenPerspectiveCrop,
                            onApplyPreset = onApplyPreset,
                            onUpdateSettings = onUpdateSettings,
                            onApplyToAllPages = onApplySettingsToAllPages
                        )
                        EditorTab.MANUAL_BRUSH -> ManualBrushControls(
                            page = page,
                            brushMode = uiState.brushMode,
                            normalizedRadius = uiState.normalizedBrushRadius,
                            previewBoxesTranslucent = uiState.previewBoxesTranslucent,
                            autoDetectOptions = uiState.autoDetectOptions,
                            onSetBrushMode = onSetBrushMode,
                            onSetBrushRadius = { radius ->
                                isAdjustingBrushSize = true
                                onSetBrushRadius(radius)
                            },
                            onFinishAdjustingBrushRadius = {
                                isAdjustingBrushSize = false
                            },
                            onSetPreviewBoxesTranslucent = onSetPreviewBoxesTranslucent,
                            onAutoDetectBoxes = onAutoDetectBoxes,
                            onUpdateAutoDetectOptions = onUpdateAutoDetectOptions,
                            onClearAllBoxes = onClearAllBoxes,
                            onUndo = onUndoStroke,
                            onRedo = onRedoStroke,
                            onClear = onClearStrokes
                        )
                        EditorTab.AI_CLEAN -> GeminiAiControls(
                            page = page,
                            config = uiState.aiConfig,
                            isAvailable = uiState.isAiEngineAvailable,
                            isRunning = uiState.isRunningAi,
                            onUpdateConfig = onUpdateAiConfig,
                            onRunAiCleaner = onRunAiCleaner,
                            onToggleUseAiResult = onToggleUseAiResult
                        )
                    }
                }
            }
        }
    }

    if (showExportSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showExportSheet = false },
            sheetState = sheetState
        ) {
            ExportBottomSheetContent(
                pageCount = uiState.pages.size,
                currentPageNumber = page.pageNumber,
                onSaveCurrentImage = {
                    showExportSheet = false
                    onSaveCurrentImage()
                },
                onExportAllPdf = {
                    showExportSheet = false
                    onExportAllPdf()
                },
                onShareCurrentImage = {
                    showExportSheet = false
                    onShareCurrentImage()
                },
                onShareAllPdf = {
                    showExportSheet = false
                    onShareAllPdf()
                },
                onPrintCurrentPage = {
                    showExportSheet = false
                    onPrintCurrentPage()
                }
            )
        }
    }
}

@Composable
private fun AutoCleanControls(
    settings: CleaningSettings,
    hasPerspectiveCrop: Boolean,
    hasMultiplePages: Boolean,
    onOpenPerspectiveCrop: () -> Unit,
    onApplyPreset: (CleaningPreset) -> Unit,
    onUpdateSettings: ((CleaningSettings) -> CleaningSettings) -> Unit,
    onApplyToAllPages: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Quick Perspective Crop & Deskew entry button
        OutlinedButton(
            onClick = onOpenPerspectiveCrop,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                imageVector = Icons.Rounded.Crop,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                if (hasPerspectiveCrop) "重新調整透視裁切（已校正）" else "透視裁切與傾斜拉平校正"
            )
        }

        // Quick preset chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                CleaningPreset.RED_AND_BLUE,
                CleaningPreset.PENCIL_AND_RED,
                CleaningPreset.RED_ONLY,
                CleaningPreset.CLEAN_BW_PRINT
            ).forEach { preset ->
                FilterChip(
                    selected = settings.preset == preset,
                    onClick = { onApplyPreset(preset) },
                    label = { Text(preset.displayName) }
                )
            }
        }

        ToggleSliderRow(
            title = "移除紅筆批改（打勾、圈叉、分數）",
            checked = settings.removeRedMarks,
            onCheckedChange = { checked ->
                onUpdateSettings { it.copy(removeRedMarks = checked, preset = CleaningPreset.CUSTOM) }
            },
            value = settings.redSensitivity,
            onValueChange = { value ->
                onUpdateSettings { it.copy(redSensitivity = value, preset = CleaningPreset.CUSTOM) }
            }
        )

        ToggleSliderRow(
            title = "移除藍筆作答",
            checked = settings.removeBlueMarks,
            onCheckedChange = { checked ->
                onUpdateSettings { it.copy(removeBlueMarks = checked, preset = CleaningPreset.CUSTOM) }
            },
            value = settings.blueSensitivity,
            onValueChange = { value ->
                onUpdateSettings { it.copy(blueSensitivity = value, preset = CleaningPreset.CUSTOM) }
            }
        )

        ToggleSliderRow(
            title = "移除綠筆／紫筆／螢光筆",
            checked = settings.removeOtherColors,
            onCheckedChange = { checked ->
                onUpdateSettings { it.copy(removeOtherColors = checked, preset = CleaningPreset.CUSTOM) }
            },
            value = settings.otherColorSensitivity,
            onValueChange = { value ->
                onUpdateSettings { it.copy(otherColorSensitivity = value, preset = CleaningPreset.CUSTOM) }
            }
        )

        LabeledSliderRow(
            title = "淡色鉛筆清除強度",
            value = settings.pencilRemovalStrength,
            onValueChange = { value ->
                onUpdateSettings { it.copy(pencilRemovalStrength = value, preset = CleaningPreset.CUSTOM) }
            }
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "紙張白底漂白與去陰影",
                style = MaterialTheme.typography.bodyMedium
            )
            Switch(
                checked = settings.whitenBackground,
                onCheckedChange = { checked ->
                    onUpdateSettings { it.copy(whitenBackground = checked, preset = CleaningPreset.CUSTOM) }
                }
            )
        }

        LabeledSliderRow(
            title = "印刷題目對比增強",
            value = settings.contrastBoost,
            onValueChange = { value ->
                onUpdateSettings { it.copy(contrastBoost = value, preset = CleaningPreset.CUSTOM) }
            }
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "黑白列印模式（省墨更清晰）",
                style = MaterialTheme.typography.bodyMedium
            )
            Switch(
                checked = settings.blackAndWhiteOutput,
                onCheckedChange = { checked ->
                    onUpdateSettings { it.copy(blackAndWhiteOutput = checked, preset = CleaningPreset.CUSTOM) }
                }
            )
        }

        if (hasMultiplePages) {
            OutlinedButton(
                onClick = onApplyToAllPages,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Rounded.DoneAll,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("將目前去痕設定套用到全部頁面")
            }
        }
    }
}

@Composable
private fun ManualBrushControls(
    page: ExamPage,
    brushMode: BrushMode,
    normalizedRadius: Float,
    previewBoxesTranslucent: Boolean,
    autoDetectOptions: AutoDetectOptions,
    onSetBrushMode: (BrushMode) -> Unit,
    onSetBrushRadius: (Float) -> Unit,
    onFinishAdjustingBrushRadius: () -> Unit,
    onSetPreviewBoxesTranslucent: (Boolean) -> Unit,
    onAutoDetectBoxes: () -> Unit,
    onUpdateAutoDetectOptions: ((AutoDetectOptions) -> AutoDetectOptions) -> Unit,
    onClearAllBoxes: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onClear: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Horizontally scrollable tool selector: Box Erase / Brush Erase / Restore / Pan
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChip(
                selected = brushMode == BrushMode.BOX_ERASE,
                onClick = { onSetBrushMode(BrushMode.BOX_ERASE) },
                label = {
                    val count = if (page.eraseBoxes.isNotEmpty()) " (${page.eraseBoxes.size})" else ""
                    Text("框選消除$count")
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.CropSquare,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                }
            )
            FilterChip(
                selected = brushMode == BrushMode.ERASE,
                onClick = { onSetBrushMode(BrushMode.ERASE) },
                label = { Text("橡皮擦") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.CleaningServices,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                }
            )
            FilterChip(
                selected = brushMode == BrushMode.RESTORE,
                onClick = { onSetBrushMode(BrushMode.RESTORE) },
                label = { Text("還原原圖") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Restore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                }
            )
            FilterChip(
                selected = brushMode == BrushMode.PAN_ZOOM,
                onClick = { onSetBrushMode(BrushMode.PAN_ZOOM) },
                label = { Text("移動") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.PanTool,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                }
            )
        }

        if (brushMode == BrushMode.BOX_ERASE) {
            // Auto-detect target filters (Color/Pencil + Offline Black-Ink Geometric Analysis)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = autoDetectOptions.includeColorAndPencil,
                    onClick = {
                        onUpdateAutoDetectOptions {
                            it.copy(includeColorAndPencil = !it.includeColorAndPencil)
                        }
                    },
                    label = { Text("彩筆／鉛筆") },
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = autoDetectOptions.includeBlackHandwriting,
                    onClick = {
                        onUpdateAutoDetectOptions {
                            it.copy(includeBlackHandwriting = !it.includeBlackHandwriting)
                        }
                    },
                    label = { Text("黑筆手寫分析") },
                    modifier = Modifier.weight(1f)
                )
            }

            if (autoDetectOptions.includeBlackHandwriting) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "黑筆靈敏度",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = autoDetectOptions.sensitivity,
                        onValueChange = { s ->
                            onUpdateAutoDetectOptions { it.copy(sensitivity = s) }
                        },
                        valueRange = 0.05f..1f,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${(autoDetectOptions.sensitivity * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            // Auto-detect editable erase regions button
            Button(
                onClick = onAutoDetectBoxes,
                enabled = autoDetectOptions.includeColorAndPencil || autoDetectOptions.includeBlackHandwriting,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoFixHigh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("自動框選疑似消除區域（可再微調）")
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = previewBoxesTranslucent,
                    onClick = { onSetPreviewBoxesTranslucent(!previewBoxesTranslucent) },
                    label = {
                        Text(if (previewBoxesTranslucent) "半透明調整中" else "已預覽塗白")
                    },
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = onClearAllBoxes,
                    enabled = page.eraseBoxes.isNotEmpty(),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteSweep,
                        contentDescription = "清除全部消除框",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("清除全部框")
                }
            }

            Text(
                text = "框線顏色：橘虛線＝彩筆／鉛筆、紫虛線＝離線幾何偵測黑筆手寫、紅虛線＝手動框選。點選任一框可拖曳移動、縮放四角或點 × 刪除。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            // Brush size slider with live canvas preview + visual indicator
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "筆刷大小",
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = normalizedRadius,
                    onValueChange = onSetBrushRadius,
                    onValueChangeFinished = onFinishAdjustingBrushRadius,
                    valueRange = 0.008f..0.075f,
                    modifier = Modifier.weight(1f)
                )
                val previewColor = if (brushMode == BrushMode.RESTORE) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                }
                Canvas(modifier = Modifier.size(32.dp)) {
                    val r = ((normalizedRadius / 0.075f) * (size.minDimension / 2f)).coerceAtLeast(3f)
                    drawCircle(
                        color = previewColor.copy(alpha = 0.25f),
                        radius = r
                    )
                    drawCircle(
                        color = previewColor,
                        radius = r,
                        style = Stroke(width = 2f)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onUndo,
                    enabled = page.strokes.isNotEmpty(),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Undo,
                        contentDescription = "復原",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("復原")
                }
                OutlinedButton(
                    onClick = onRedo,
                    enabled = page.redoStack.isNotEmpty(),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Redo,
                        contentDescription = "重做",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("重做")
                }
                OutlinedButton(
                    onClick = onClear,
                    enabled = page.strokes.isNotEmpty(),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteSweep,
                        contentDescription = "清除筆刷",
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("重設")
                }
            }

            Text(
                text = "提示：手指觸碰畫面時會即時顯示實際筆刷圓框，拖曳上方「筆刷大小」也會在畫面中央預覽大小；雙指可隨時放大細節。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun GeminiAiControls(
    page: ExamPage,
    config: AiCleanerConfig,
    isAvailable: Boolean,
    isRunning: Boolean,
    onUpdateConfig: (AiCleanerConfig) -> Unit,
    onRunAiCleaner: () -> Unit,
    onToggleUseAiResult: (Boolean) -> Unit
) {
    var showApiKey by remember { mutableStateOf(false) }
    var showAdvancedPrompt by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // Primary action button at top for fast one-tap use once configured
        Button(
            onClick = onRunAiCleaner,
            enabled = isAvailable && !isRunning,
            modifier = Modifier.fillMaxWidth()
        ) {
            if (isRunning) {
                CircularProgressIndicator(
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Gemini AI 智慧清除中…")
            } else {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("使用 Gemini AI 清除黑筆與所有手寫")
            }
        }

        // Toggle between Gemini AI output and Offline output when AI has been run on this page
        if (page.hasAiResult) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = page.useAiResult,
                    onClick = { onToggleUseAiResult(true) },
                    label = { Text("使用 AI 結果") },
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = !page.useAiResult,
                    onClick = { onToggleUseAiResult(false) },
                    label = { Text("切換離線結果") },
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Gemini API Key input (persisted locally on device)
        OutlinedTextField(
            value = config.apiKey,
            onValueChange = { onUpdateConfig(config.copy(apiKey = it)) },
            label = { Text("Gemini API Key") },
            placeholder = { Text("貼上 Google AI Studio 的 API Key") },
            singleLine = true,
            visualTransformation = if (showApiKey) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            trailingIcon = {
                IconButton(onClick = { showApiKey = !showApiKey }) {
                    Icon(
                        imageVector = if (showApiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                        contentDescription = if (showApiKey) "隱藏金鑰" else "顯示金鑰"
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        )

        // Recommended Gemini image editing model quick chips
        Text(
            text = "選擇 Gemini 圖片編輯模型",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AiCleanerConfig.RECOMMENDED_MODELS.forEach { (modelId, label) ->
                FilterChip(
                    selected = config.modelName == modelId,
                    onClick = { onUpdateConfig(config.copy(modelName = modelId)) },
                    label = { Text(label) }
                )
            }
        }

        OutlinedTextField(
            value = config.modelName,
            onValueChange = { onUpdateConfig(config.copy(modelName = it)) },
            label = { Text("自訂模型 ID") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        TextButton(onClick = { showAdvancedPrompt = !showAdvancedPrompt }) {
            Text(if (showAdvancedPrompt) "隱藏進階提示詞 (Prompt)" else "自訂進階提示詞 (Prompt)")
        }

        if (showAdvancedPrompt) {
            OutlinedTextField(
                value = config.promptInstruction,
                onValueChange = { onUpdateConfig(config.copy(promptInstruction = it)) },
                label = { Text("AI 清除指示詞") },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth()
            )
            TextButton(
                onClick = {
                    onUpdateConfig(
                        config.copy(promptInstruction = AiCleanerConfig.DEFAULT_EXAM_CLEAN_PROMPT)
                    )
                }
            ) {
                Text("恢復預設考卷去痕提示詞")
            }
        }

        Text(
            text = "說明：API Key 僅儲存在本機裝置。執行 AI 去痕後仍可切換「手動修補」用還原筆刷補回細節，輸出 PDF 時會自動採用目前選定的 AI 結果。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ToggleSliderRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    value: Float,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange
            )
        }
        if (checked) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "靈敏度",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = value,
                    onValueChange = onValueChange,
                    valueRange = 0.05f..1f,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${(value * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun LabeledSliderRow(
    title: String,
    value: Float,
    onValueChange: (Float) -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = "${(value * 100).roundToInt()}%",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = 0f..1f
        )
    }
}

@Composable
private fun ExportBottomSheetContent(
    pageCount: Int,
    currentPageNumber: Int,
    onSaveCurrentImage: () -> Unit,
    onExportAllPdf: () -> Unit,
    onShareCurrentImage: () -> Unit,
    onShareAllPdf: () -> Unit,
    onPrintCurrentPage: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(bottom = 20.dp)
    ) {
        Text(
            text = "輸出還原後的考卷",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
        )
        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

        ExportOptionItem(
            icon = Icons.Rounded.Image,
            title = "儲存目前頁面為圖片 (PNG)",
            subtitle = "將第 $currentPageNumber 頁高解析度存至相簿 (Pictures/CleanTestPicture)",
            onClick = onSaveCurrentImage
        )
        ExportOptionItem(
            icon = Icons.Rounded.PictureAsPdf,
            title = if (pageCount > 1) "匯出全部 $pageCount 頁為 PDF 檔案" else "匯出為 PDF 檔案",
            subtitle = "適合列印或透過平板重新書寫作答",
            onClick = onExportAllPdf
        )
        ExportOptionItem(
            icon = Icons.Rounded.Print,
            title = "直接列印目前頁面",
            subtitle = "透過 Android 系統列印服務傳送到家用印表機",
            onClick = onPrintCurrentPage
        )
        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
        ExportOptionItem(
            icon = Icons.Rounded.Share,
            title = "分享目前頁面圖片",
            subtitle = "傳送 PNG 圖片至 LINE、Email 或其他 App",
            onClick = onShareCurrentImage
        )
        ExportOptionItem(
            icon = Icons.Rounded.Share,
            title = if (pageCount > 1) "分享全部 $pageCount 頁 PDF" else "分享 PDF 檔案",
            subtitle = "產生可列印的多頁 PDF 並分享",
            onClick = onShareAllPdf
        )
    }
}

@Composable
private fun ExportOptionItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = Color.Transparent,
        modifier = Modifier.fillMaxWidth()
    ) {
        ListItem(
            headlineContent = { Text(title, fontWeight = FontWeight.Medium) },
            supportingContent = { Text(subtitle) },
            leadingContent = {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        )
    }
}
