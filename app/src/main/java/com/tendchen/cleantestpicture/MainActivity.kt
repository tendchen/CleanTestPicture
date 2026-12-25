package com.tendchen.cleantestpicture

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tendchen.cleantestpicture.ui.ExamCleanerViewModel
import com.tendchen.cleantestpicture.ui.ExamUiEvent
import com.tendchen.cleantestpicture.ui.components.AppInfoDialog
import com.tendchen.cleantestpicture.ui.components.PerspectiveCropScreen
import com.tendchen.cleantestpicture.ui.screens.EditorScreen
import com.tendchen.cleantestpicture.ui.screens.HomeScreen
import com.tendchen.cleantestpicture.ui.theme.CleanTestPictureTheme

/**
 * The main entry point activity for the CleanTestPicture exam paper restoration application.
 *
 * Sets up edge-to-edge display and hosts [CleanExamApp] inside [CleanTestPictureTheme].
 */
class MainActivity : ComponentActivity() {
    /**
     * Initializes the activity, enables edge-to-edge rendering, and mounts the root Compose UI.
     *
     * @param savedInstanceState Previously saved instance state, or `null` if newly created.
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CleanTestPictureTheme {
                CleanExamApp()
            }
        }
    }
}

/**
 * Root Compose container wiring Activity Result launchers (camera, photo picker, PDF import/export,
 * and share sheet) to [ExamCleanerViewModel] and switching between [HomeScreen],
 * [PerspectiveCropScreen], and [EditorScreen].
 */
@Composable
fun CleanExamApp(
    viewModel: ExamCleanerViewModel = viewModel()
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        viewModel.onCameraCaptureResult(success)
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20)
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.importImages(uris)
        }
    }

    val pdfOpenLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importPdf(uri)
        }
    }

    val pdfCreateLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/pdf")
    ) { uri ->
        if (uri != null) {
            viewModel.exportAllPagesToPdf(uri)
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is ExamUiEvent.ShowMessage -> {
                    snackbarHostState.showSnackbar(event.message)
                }
                is ExamUiEvent.ShareFile -> {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = event.mimeType
                        putExtra(Intent.EXTRA_STREAM, event.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(
                        Intent.createChooser(shareIntent, event.chooserTitle)
                    )
                }
            }
        }
    }

    BackHandler(enabled = uiState.isEditingPerspective) {
        viewModel.cancelPerspectiveCrop()
    }

    BackHandler(enabled = uiState.hasDocument && !uiState.isEditingPerspective) {
        viewModel.closeDocument()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    top = if (uiState.hasDocument) 0.dp else innerPadding.calculateTopPadding(),
                    bottom = if (uiState.hasDocument) 0.dp else innerPadding.calculateBottomPadding()
                )
        ) {
            val activePage = uiState.currentPage
            when {
                !uiState.hasDocument -> {
                    HomeScreen(
                        onCapturePhoto = {
                            val targetUri = viewModel.prepareCameraCaptureUri()
                            cameraLauncher.launch(targetUri)
                        },
                        onPickImages = {
                            galleryLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        onPickPdf = {
                            pdfOpenLauncher.launch(arrayOf("application/pdf"))
                        },
                        onOpenInfo = viewModel::openInfoDialog
                    )
                }

                uiState.isEditingPerspective && activePage != null -> {
                    PerspectiveCropScreen(
                        sourceBitmap = activePage.previewOriginal,
                        initialQuad = if (activePage.hasPerspectiveCrop) {
                            activePage.perspectiveQuad
                        } else {
                            viewModel.autoDetectQuadForCurrentPage()
                        },
                        onAutoDetect = viewModel::autoDetectQuadForCurrentPage,
                        onCancel = viewModel::cancelPerspectiveCrop,
                        onApply = viewModel::applyPerspectiveCrop
                    )
                }

                else -> {
                    EditorScreen(
                        uiState = uiState,
                        onCloseDocument = viewModel::closeDocument,
                        onSelectPage = viewModel::selectPage,
                        onSelectTab = viewModel::selectEditorTab,
                        onOpenPerspectiveCrop = viewModel::openPerspectiveCrop,
                        onToggleCompareOriginal = viewModel::setShowOriginalComparison,
                        onApplyPreset = viewModel::applyPreset,
                        onUpdateSettings = viewModel::updateCurrentPageSettings,
                        onApplySettingsToAllPages = viewModel::applySettingsToAllPages,
                        onSetBrushMode = viewModel::setBrushMode,
                        onSetBrushRadius = viewModel::setBrushRadius,
                        onSetPreviewBoxesTranslucent = viewModel::setPreviewBoxesTranslucent,
                        onCommitStroke = viewModel::commitBrushStroke,
                        onSelectBox = viewModel::selectBox,
                        onAddBox = viewModel::addEraseBox,
                        onUpdateBox = viewModel::updateEraseBox,
                        onDeleteBox = viewModel::deleteEraseBox,
                        onClearAllBoxes = viewModel::clearAllEraseBoxes,
                        onAutoDetectBoxes = viewModel::autoDetectEraseBoxes,
                        onUpdateAutoDetectOptions = viewModel::updateAutoDetectOptions,
                        onUndoStroke = viewModel::undoStroke,
                        onRedoStroke = viewModel::redoStroke,
                        onClearStrokes = viewModel::clearManualStrokes,
                        onUpdateAiConfig = viewModel::updateAiConfig,
                        onRunAiCleaner = viewModel::runAiCleanerOnCurrentPage,
                        onToggleUseAiResult = viewModel::toggleUseAiResult,
                        onSaveCurrentImage = viewModel::saveCurrentPageToGallery,
                        onExportAllPdf = {
                            pdfCreateLauncher.launch(viewModel.suggestedPdfFileName())
                        },
                        onShareCurrentImage = viewModel::shareCurrentPageAsPng,
                        onShareAllPdf = viewModel::shareAllPagesAsPdf,
                        onPrintCurrentPage = viewModel::printCurrentPage
                    )
                }
            }

            // Busy overlay when importing files, running Gemini AI, or exporting high-resolution files
            val busyMessage = when {
                uiState.isLoadingDocument -> "正在載入考卷檔案…"
                uiState.isRunningAi -> "Gemini AI 正在清除手寫與黑筆答案…\n約需 10～25 秒，請稍候"
                uiState.exportProgressMessage != null -> uiState.exportProgressMessage
                else -> null
            }
            if (busyMessage != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.48f)),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        tonalElevation = 6.dp
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 28.dp, vertical = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            CircularProgressIndicator()
                            Text(
                                text = busyMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
            if (uiState.showInfoDialog) {
                AppInfoDialog(
                    stats = uiState.usageStats,
                    isRefreshing = uiState.isRefreshingStats,
                    onRefresh = viewModel::refreshUsageStats,
                    onSaveSyncEndpoint = viewModel::updateStatsSyncEndpoint,
                    onDismiss = viewModel::closeInfoDialog
                )
            }
        }
    }
}
