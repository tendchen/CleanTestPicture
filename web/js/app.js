import {
  PRESETS,
  DEFAULT_GEMINI_PROMPT,
  cleanCanvasOffline,
  applyManualEditsToCanvas,
  isFullQuad,
  warpCanvasPerspective,
  detectDocumentQuad,
  detectEraseRegions,
  runGeminiCleaner,
  loadImageUrlToCanvas,
} from "./cleaner.js";
import {
  loadCachedStats,
  recordWebSessionAndSync,
  refreshStats,
  saveSyncUrl,
} from "./stats.js";

// ============================================================================
// Constants & State
// ============================================================================

const PDFJS_WORKER_SRC =
  "https://cdnjs.cloudflare.com/ajax/libs/pdf.js/3.11.174/pdf.worker.min.js";

const LS_AI_KEY = "ctp_gemini_api_key";
const LS_AI_MODEL = "ctp_gemini_model";
const LS_AI_PROMPT = "ctp_gemini_prompt";

const state = {
  pages: [],
  currentIndex: 0,
  activeTab: "auto", // "auto" | "manual" | "ai"
  manualTool: "BOX", // "BOX" | "ERASE" | "RESTORE"
  brushNormalizedRadius: 0.024, // 0.006 .. 0.080
  includeBlackHw: true,
  blackHwSensitivity: 0.55,
  showOriginal: false,

  // Canvas viewport transform
  zoom: 1,
  panX: 0,
  panY: 0,

  // Active pointer interaction
  pointers: new Map(),
  pinchStart: null,
  activeStroke: null,
  fingerCursor: null, // { sx, sy } screen coords while drawing brush
  boxGesture: null, // { type: "CREATE" | "MOVE" | "RESIZE", boxId, corner, startNx, startNy, origBox, draftBox }

  // Crop modal state
  cropQuad: null,
  cropActiveCorner: null,

  // Stats
  stats: loadCachedStats(),

  // Timers
  cleanTimer: null,
  toastTimer: null,
};

// ============================================================================
// DOM Elements
// ============================================================================

const $ = (id) => document.getElementById(id);

const els = {
  homeView: $("homeView"),
  editorView: $("editorView"),
  cameraInput: $("cameraInput"),
  galleryInput: $("galleryInput"),
  pdfInput: $("pdfInput"),
  btnCamera: $("btnCamera"),
  btnGallery: $("btnGallery"),
  btnPdf: $("btnPdf"),

  btnBackHome: $("btnBackHome"),
  pageIndicator: $("pageIndicator"),
  btnOpenCrop: $("btnOpenCrop"),
  btnCompare: $("btnCompare"),
  btnOpenExport: $("btnOpenExport"),
  pageBar: $("pageBar"),

  canvasStage: $("canvasStage"),
  editorCanvas: $("editorCanvas"),
  stageHint: $("stageHint"),
  btnZoomIn: $("btnZoomIn"),
  btnZoomReset: $("btnZoomReset"),
  btnZoomOut: $("btnZoomOut"),
  busyOverlay: $("busyOverlay"),
  busyMessage: $("busyMessage"),

  tabAuto: $("tabAuto"),
  tabManual: $("tabManual"),
  tabAi: $("tabAi"),
  presetRow: $("presetRow"),

  chkRed: $("chkRed"),
  chkBlue: $("chkBlue"),
  chkOther: $("chkOther"),
  chkBw: $("chkBw"),
  rngRed: $("rngRed"),
  rngBlue: $("rngBlue"),
  rngPencil: $("rngPencil"),
  rngContrast: $("rngContrast"),
  valRed: $("valRed"),
  valBlue: $("valBlue"),
  valPencil: $("valPencil"),
  valContrast: $("valContrast"),

  toolBox: $("toolBox"),
  toolErase: $("toolErase"),
  toolRestore: $("toolRestore"),
  btnAutoBoxes: $("btnAutoBoxes"),
  btnClearBoxes: $("btnClearBoxes"),
  boxCountLabel: $("boxCountLabel"),
  chkBlackHw: $("chkBlackHw"),
  blackHwSensWrap: $("blackHwSensWrap"),
  rngHwSens: $("rngHwSens"),
  valHwSens: $("valHwSens"),
  brushSliderWrap: $("brushSliderWrap"),
  rngBrush: $("rngBrush"),
  valBrush: $("valBrush"),
  btnUndo: $("btnUndo"),
  btnRedo: $("btnRedo"),

  aiApiKey: $("aiApiKey"),
  aiModel: $("aiModel"),
  aiPrompt: $("aiPrompt"),
  btnRunAi: $("btnRunAi"),
  btnClearAiResult: $("btnClearAiResult"),

  cropModal: $("cropModal"),
  cropCanvas: $("cropCanvas"),
  btnCropCancel: $("btnCropCancel"),
  btnCropApply: $("btnCropApply"),
  btnCropAuto: $("btnCropAuto"),
  btnCropReset: $("btnCropReset"),

  exportModal: $("exportModal"),
  btnCloseExport: $("btnCloseExport"),
  btnExportPng: $("btnExportPng"),
  btnExportPdf: $("btnExportPdf"),
  btnPrint: $("btnPrint"),

  homeInfoBtn: $("homeInfoBtn"),
  editorInfoBtn: $("editorInfoBtn"),
  infoModal: $("infoModal"),
  btnCloseInfo: $("btnCloseInfo"),
  btnCloseInfoBottom: $("btnCloseInfoBottom"),
  statCombinedTotal: $("statCombinedTotal"),
  statCombinedUsers: $("statCombinedUsers"),
  statCombinedToday: $("statCombinedToday"),
  statAndroidToday: $("statAndroidToday"),
  statAndroidTotal: $("statAndroidTotal"),
  statAndroidUsers: $("statAndroidUsers"),
  statWebToday: $("statWebToday"),
  statWebTotal: $("statWebTotal"),
  statWebUsers: $("statWebUsers"),
  statSyncText: $("statSyncText"),
  statSyncBadge: $("statSyncBadge"),
  inputStatsUrl: $("inputStatsUrl"),
  btnSaveStatsUrl: $("btnSaveStatsUrl"),
  btnRefreshStats: $("btnRefreshStats"),

  printArea: $("printArea"),
  toast: $("toast"),
};

// ============================================================================
// Helpers
// ============================================================================

function currentPage() {
  return state.pages[state.currentIndex] || null;
}

function clamp(v, lo, hi) {
  return v < lo ? lo : v > hi ? hi : v;
}

function fullQuad() {
  return {
    tl: { x: 0, y: 0 },
    tr: { x: 1, y: 0 },
    br: { x: 1, y: 1 },
    bl: { x: 0, y: 1 },
  };
}

function cloneQuad(q) {
  return {
    tl: { x: q.tl.x, y: q.tl.y },
    tr: { x: q.tr.x, y: q.tr.y },
    br: { x: q.br.x, y: q.br.y },
    bl: { x: q.bl.x, y: q.bl.y },
  };
}

function showToast(msg, durationMs = 2600) {
  els.toast.textContent = msg;
  els.toast.classList.remove("hidden");
  clearTimeout(state.toastTimer);
  state.toastTimer = setTimeout(() => {
    els.toast.classList.add("hidden");
  }, durationMs);
}

function setBusy(busy, message = "處理中…") {
  els.busyMessage.textContent = message;
  els.busyOverlay.classList.toggle("hidden", !busy);
}

function nextFrame() {
  return new Promise((resolve) => requestAnimationFrame(() => setTimeout(resolve, 16)));
}

function downscaleCanvas(src, maxEdge = 1800) {
  const maxDim = Math.max(src.width, src.height);
  if (maxDim <= maxEdge) return src;
  const sc = maxEdge / maxDim;
  const out = document.createElement("canvas");
  out.width = Math.max(1, Math.round(src.width * sc));
  out.height = Math.max(1, Math.round(src.height * sc));
  out.getContext("2d").drawImage(src, 0, 0, out.width, out.height);
  return out;
}

function createPageFromCanvas(rawCanvas, name = "考卷") {
  const normalized = downscaleCanvas(rawCanvas, 1800);
  return {
    id: `p_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`,
    name,
    rawCanvas: normalized,
    cropQuad: fullQuad(),
    workingCanvas: normalized,
    baseCleanCanvas: null,
    aiCleanCanvas: null,
    displayCanvas: null,
    strokes: [],
    redoStrokes: [],
    eraseBoxes: [],
    settings: { ...PRESETS.RED_AND_BLUE },
  };
}

// ============================================================================
// Image & PDF Import
// ============================================================================

async function loadImageFileToCanvas(file) {
  const url = URL.createObjectURL(file);
  try {
    return await loadImageUrlToCanvas(url);
  } finally {
    URL.revokeObjectURL(url);
  }
}

async function handleImageFiles(fileList) {
  const files = Array.from(fileList || []).filter((f) => f.type.startsWith("image/") || /\.(jpe?g|png|webp|heic)$/i.test(f.name));
  if (files.length === 0) return;

  openEditorView();
  setBusy(true, `正在載入 ${files.length} 張考卷照片…`);
  await nextFrame();

  try {
    const newPages = [];
    for (let i = 0; i < files.length; i++) {
      setBusy(true, `載入第 ${i + 1} / ${files.length} 張…`);
      const canvas = await loadImageFileToCanvas(files[i]);
      newPages.push(createPageFromCanvas(canvas, files[i].name || `第 ${i + 1} 頁`));
    }
    state.pages = newPages;
    state.currentIndex = 0;
    state.showOriginal = false;
    resetViewportTransform();
    syncControlsFromPage();
    renderPageBar();
    await reprocessCurrentPage(true);
    showToast(`已載入 ${newPages.length} 頁考卷`);
  } catch (err) {
    console.error(err);
    showToast(`讀取照片失敗：${err.message || err}`);
    if (state.pages.length === 0) backToHome();
  } finally {
    setBusy(false);
  }
}

async function handlePdfFile(file) {
  if (!file) return;
  if (!window.pdfjsLib) {
    showToast("PDF 引擎仍在載入中，請稍候 2 秒再試");
    return;
  }

  openEditorView();
  setBusy(true, "正在解析 PDF 檔案…");
  await nextFrame();

  try {
    window.pdfjsLib.GlobalWorkerOptions.workerSrc = PDFJS_WORKER_SRC;
    const buffer = await file.arrayBuffer();
    const pdf = await window.pdfjsLib.getDocument({ data: buffer }).promise;
    const maxPages = Math.min(pdf.numPages, 20);
    const newPages = [];

    for (let p = 1; p <= maxPages; p++) {
      setBusy(true, `正在轉檔 PDF 第 ${p} / ${maxPages} 頁…`);
      const page = await pdf.getPage(p);
      const baseViewport = page.getViewport({ scale: 1 });
      const scale = Math.min(2.2, 1600 / Math.max(baseViewport.width, baseViewport.height));
      const viewport = page.getViewport({ scale });

      const c = document.createElement("canvas");
      c.width = Math.round(viewport.width);
      c.height = Math.round(viewport.height);
      const ctx = c.getContext("2d");
      ctx.fillStyle = "#FFFFFF";
      ctx.fillRect(0, 0, c.width, c.height);
      await page.render({ canvasContext: ctx, viewport }).promise;
      newPages.push(createPageFromCanvas(c, `${file.name} - P${p}`));
    }

    state.pages = newPages;
    state.currentIndex = 0;
    state.showOriginal = false;
    resetViewportTransform();
    syncControlsFromPage();
    renderPageBar();
    await reprocessCurrentPage(true);
    showToast(`已匯入 PDF 共 ${newPages.length} 頁`);
  } catch (err) {
    console.error(err);
    showToast(`PDF 匯入失敗：${err.message || err}`);
    if (state.pages.length === 0) backToHome();
  } finally {
    setBusy(false);
  }
}

// ============================================================================
// Processing Pipeline
// ============================================================================

async function reprocessCurrentPage(showSpinner = false) {
  const page = currentPage();
  if (!page) return;

  if (showSpinner) {
    setBusy(true, "正在自動去除紅藍筆與漂白背景…");
    await nextFrame();
  }

  try {
    if (!page.aiCleanCanvas) {
      page.baseCleanCanvas = cleanCanvasOffline(page.workingCanvas, page.settings);
    }
    rebuildDisplayCanvas(page);
    updateManualButtons();
    renderEditorCanvas();
  } finally {
    if (showSpinner) setBusy(false);
  }
}

function rebuildDisplayCanvas(page) {
  if (!page) return;
  const base = page.aiCleanCanvas || page.baseCleanCanvas || page.workingCanvas;
  page.displayCanvas = applyManualEditsToCanvas(
    base,
    page.workingCanvas,
    page.strokes,
    page.eraseBoxes
  );
}

function scheduleReprocess() {
  clearTimeout(state.cleanTimer);
  state.cleanTimer = setTimeout(() => {
    const page = currentPage();
    if (!page) return;
    page.aiCleanCanvas = null;
    els.btnClearAiResult.classList.add("hidden");
    reprocessCurrentPage(false);
  }, 140);
}

// ============================================================================
// View Navigation & UI Sync
// ============================================================================

function openEditorView() {
  els.homeView.classList.add("hidden");
  els.editorView.classList.remove("hidden");
  resizeEditorCanvas();
}

function backToHome() {
  els.editorView.classList.add("hidden");
  els.homeView.classList.remove("hidden");
}

function resetViewportTransform() {
  state.zoom = 1;
  state.panX = 0;
  state.panY = 0;
}

function renderPageBar() {
  const total = state.pages.length;
  els.pageIndicator.textContent = `第 ${state.currentIndex + 1} / ${Math.max(1, total)} 頁`;
  if (total <= 1) {
    els.pageBar.classList.add("hidden");
    els.pageBar.innerHTML = "";
    return;
  }
  els.pageBar.classList.remove("hidden");
  els.pageBar.innerHTML = "";
  state.pages.forEach((_, idx) => {
    const btn = document.createElement("button");
    btn.type = "button";
    btn.className = `page-chip ${idx === state.currentIndex ? "active" : ""}`;
    btn.textContent = `第 ${idx + 1} 頁`;
    btn.addEventListener("click", async () => {
      if (idx === state.currentIndex) return;
      state.currentIndex = idx;
      state.showOriginal = false;
      els.btnCompare.classList.remove("active");
      resetViewportTransform();
      syncControlsFromPage();
      renderPageBar();
      const page = currentPage();
      if (page && !page.baseCleanCanvas && !page.aiCleanCanvas) {
        await reprocessCurrentPage(true);
      } else {
        renderEditorCanvas();
      }
    });
    els.pageBar.appendChild(btn);
  });
}

function syncControlsFromPage() {
  const page = currentPage();
  if (!page) return;
  const s = page.settings;

  els.chkRed.checked = s.removeRedMarks;
  els.chkBlue.checked = s.removeBlueMarks;
  els.chkOther.checked = s.removeOtherColors;
  els.chkBw.checked = s.blackAndWhiteOutput;

  els.rngRed.value = Math.round(s.redSensitivity * 100);
  els.rngBlue.value = Math.round(s.blueSensitivity * 100);
  els.rngPencil.value = Math.round(s.pencilRemovalStrength * 100);
  els.rngContrast.value = Math.round(s.contrastBoost * 100);

  els.valRed.textContent = `${els.rngRed.value}%`;
  els.valBlue.textContent = `${els.rngBlue.value}%`;
  els.valPencil.textContent = `${els.rngPencil.value}%`;
  els.valContrast.textContent = `${els.rngContrast.value}%`;

  els.presetRow.querySelectorAll(".chip").forEach((chip) => {
    chip.classList.toggle("active", chip.dataset.preset === s.id);
  });

  els.btnClearAiResult.classList.toggle("hidden", !page.aiCleanCanvas);
  updateManualButtons();
  updateStageHint();
}

function updateManualButtons() {
  const page = currentPage();
  const boxCount = page ? page.eraseBoxes.length : 0;
  els.boxCountLabel.textContent = String(boxCount);
  els.btnClearBoxes.disabled = boxCount === 0;
  els.btnUndo.disabled = !page || page.strokes.length === 0;
  els.btnRedo.disabled = !page || page.redoStrokes.length === 0;

  els.toolBox.classList.toggle("active", state.manualTool === "BOX");
  els.toolErase.classList.toggle("active", state.manualTool === "ERASE");
  els.toolRestore.classList.toggle("active", state.manualTool === "RESTORE");

  const isBrush = state.manualTool === "ERASE" || state.manualTool === "RESTORE";
  els.brushSliderWrap.classList.toggle("hidden", !isBrush);
  els.blackHwSensWrap.classList.toggle("hidden", !state.includeBlackHw);
  updateStageHint();
}

function updateStageHint() {
  if (state.showOriginal) {
    els.stageHint.textContent = "目前顯示：原圖對比（再點一次「原圖」切回）";
    return;
  }
  if (state.activeTab === "manual") {
    if (state.manualTool === "BOX") {
      els.stageHint.textContent = "單指拖曳框選消除 · 拖動四角縮放 · 點 × 刪除 · 雙指縮放";
    } else if (state.manualTool === "ERASE") {
      els.stageHint.textContent = "單指白色橡皮擦塗抹（即時顯示筆刷大小）· 雙指縮放";
    } else {
      els.stageHint.textContent = "單指塗抹還原被誤刪的印刷原圖 · 雙指縮放";
    }
  } else {
    els.stageHint.textContent = "雙指縮放與平移檢視考卷細節";
  }
}

function setActiveTab(tab) {
  state.activeTab = tab;
  document.querySelectorAll(".tab-btn").forEach((b) => {
    b.classList.toggle("active", b.dataset.tab === tab);
  });
  els.tabAuto.classList.toggle("hidden", tab !== "auto");
  els.tabManual.classList.toggle("hidden", tab !== "manual");
  els.tabAi.classList.toggle("hidden", tab !== "ai");
  updateStageHint();
  renderEditorCanvas();
}

// ============================================================================
// Interactive Canvas Rendering & Coordinate Mapping
// ============================================================================

function resizeEditorCanvas() {
  const rect = els.canvasStage.getBoundingClientRect();
  const dpr = Math.min(window.devicePixelRatio || 1, 2);
  els.editorCanvas.width = Math.max(1, Math.round(rect.width * dpr));
  els.editorCanvas.height = Math.max(1, Math.round(rect.height * dpr));
  renderEditorCanvas();
}

function getImageViewportRect() {
  const page = currentPage();
  const img = page ? (state.showOriginal ? page.workingCanvas : page.displayCanvas || page.workingCanvas) : null;
  const cw = els.editorCanvas.width;
  const ch = els.editorCanvas.height;
  if (!img || cw <= 0 || ch <= 0) return null;

  const pad = 16 * Math.min(window.devicePixelRatio || 1, 2);
  const availW = Math.max(10, cw - pad * 2);
  const availH = Math.max(10, ch - pad * 2);
  const fitScale = Math.min(availW / img.width, availH / img.height);
  const drawW = img.width * fitScale * state.zoom;
  const drawH = img.height * fitScale * state.zoom;
  const left = (cw - drawW) / 2 + state.panX;
  const top = (ch - drawH) / 2 + state.panY;

  return { left, top, width: drawW, height: drawH, img, dpr: Math.min(window.devicePixelRatio || 1, 2) };
}

function clientToCanvasPx(clientX, clientY) {
  const rect = els.editorCanvas.getBoundingClientRect();
  const dpr = els.editorCanvas.width / Math.max(1, rect.width);
  return {
    x: (clientX - rect.left) * dpr,
    y: (clientY - rect.top) * dpr,
  };
}

function canvasPxToNorm(px, py, vp) {
  return {
    x: clamp((px - vp.left) / vp.width, 0, 1),
    y: clamp((py - vp.top) / vp.height, 0, 1),
  };
}

function boxColor(source) {
  if (source === "AUTO_BLACK_HANDWRITING") return "#7c3aed";
  if (source === "AUTO_COLOR_PENCIL") return "#ea580c";
  return "#dc2626";
}

function renderEditorCanvas() {
  const ctx = els.editorCanvas.getContext("2d");
  const cw = els.editorCanvas.width;
  const ch = els.editorCanvas.height;
  ctx.clearRect(0, 0, cw, ch);

  const vp = getImageViewportRect();
  if (!vp) return;
  const { left, top, width, height, img, dpr } = vp;

  // Drop shadow behind exam paper
  ctx.save();
  ctx.shadowColor = "rgba(15, 23, 42, 0.22)";
  ctx.shadowBlur = 18 * dpr;
  ctx.shadowOffsetY = 4 * dpr;
  ctx.drawImage(img, left, top, width, height);
  ctx.restore();

  const page = currentPage();
  if (!page || state.showOriginal) return;

  // Live in-progress brush stroke preview
  if (state.activeStroke && state.activeStroke.points.length > 0) {
    const st = state.activeStroke;
    const minDim = Math.min(width, height);
    const radiusPx = Math.max(2 * dpr, st.normalizedRadius * minDim);
    ctx.save();
    ctx.beginPath();
    ctx.rect(left, top, width, height);
    ctx.clip();

    ctx.lineCap = "round";
    ctx.lineJoin = "round";
    ctx.lineWidth = radiusPx * 2;
    ctx.strokeStyle = st.mode === "ERASE" ? "rgba(255,255,255,0.92)" : "rgba(37,99,235,0.45)";
    ctx.fillStyle = ctx.strokeStyle;

    if (st.points.length === 1) {
      ctx.beginPath();
      ctx.arc(left + st.points[0].x * width, top + st.points[0].y * height, radiusPx, 0, Math.PI * 2);
      ctx.fill();
    } else {
      ctx.beginPath();
      ctx.moveTo(left + st.points[0].x * width, top + st.points[0].y * height);
      for (let i = 1; i < st.points.length; i++) {
        ctx.lineTo(left + st.points[i].x * width, top + st.points[i].y * height);
      }
      ctx.stroke();
    }
    ctx.restore();
  }

  // Draw interactive EraseBoxes when on manual tab
  if (state.activeTab === "manual") {
    const boxesToDraw = [...page.eraseBoxes];
    if (state.boxGesture?.type === "CREATE" && state.boxGesture.draftBox) {
      boxesToDraw.push(state.boxGesture.draftBox);
    }

    for (const box of boxesToDraw) {
      const bx = left + Math.min(box.left, box.right) * width;
      const by = top + Math.min(box.top, box.bottom) * height;
      const bw = Math.abs(box.right - box.left) * width;
      const bh = Math.abs(box.bottom - box.top) * height;
      const color = boxColor(box.source);

      ctx.save();
      ctx.fillStyle = `${color}1C`;
      ctx.fillRect(bx, by, bw, bh);
      ctx.strokeStyle = color;
      ctx.lineWidth = 2 * dpr;
      ctx.setLineDash(box.source === "MANUAL" ? [] : [6 * dpr, 4 * dpr]);
      ctx.strokeRect(bx, by, bw, bh);
      ctx.setLineDash([]);

      // 4 corner resize handles
      const handleR = 5.5 * dpr;
      const corners = [
        [bx, by],
        [bx + bw, by],
        [bx + bw, by + bh],
        [bx, by + bh],
      ];
      for (const [cx, cy] of corners) {
        ctx.beginPath();
        ctx.arc(cx, cy, handleR, 0, Math.PI * 2);
        ctx.fillStyle = "#FFFFFF";
        ctx.fill();
        ctx.lineWidth = 2 * dpr;
        ctx.strokeStyle = color;
        ctx.stroke();
      }

      // Delete "×" badge at top-right (only for committed boxes)
      if (!box._draft) {
        const delX = bx + bw;
        const delY = by - 12 * dpr;
        const delR = 10 * dpr;
        ctx.beginPath();
        ctx.arc(delX, delY, delR, 0, Math.PI * 2);
        ctx.fillStyle = "#DC2626";
        ctx.fill();
        ctx.strokeStyle = "#FFFFFF";
        ctx.lineWidth = 2 * dpr;
        ctx.beginPath();
        ctx.moveTo(delX - 4 * dpr, delY - 4 * dpr);
        ctx.lineTo(delX + 4 * dpr, delY + 4 * dpr);
        ctx.moveTo(delX + 4 * dpr, delY - 4 * dpr);
        ctx.lineTo(delX - 4 * dpr, delY + 4 * dpr);
        ctx.stroke();
      }
      ctx.restore();
    }
  }

  // Live finger brush-size indicator circle at touch point
  if (state.fingerCursor && state.activeTab === "manual" && state.manualTool !== "BOX") {
    const minDim = Math.min(width, height);
    const r = Math.max(4 * dpr, state.brushNormalizedRadius * minDim);
    const { sx, sy } = state.fingerCursor;
    ctx.save();
    ctx.beginPath();
    ctx.arc(sx, sy, r, 0, Math.PI * 2);
    ctx.fillStyle = state.manualTool === "ERASE" ? "rgba(255,255,255,0.45)" : "rgba(37,99,235,0.22)";
    ctx.fill();
    ctx.lineWidth = 2.2 * dpr;
    ctx.strokeStyle = state.manualTool === "ERASE" ? "#DC2626" : "#2563EB";
    ctx.stroke();

    // Small center crosshair dot
    ctx.beginPath();
    ctx.arc(sx, sy, 2.5 * dpr, 0, Math.PI * 2);
    ctx.fillStyle = ctx.strokeStyle;
    ctx.fill();
    ctx.restore();
  }
}

// ============================================================================
// Pointer / Multi-Touch Gestures on Editor Canvas
// ============================================================================

function hitTestBoxControl(px, py, vp) {
  const page = currentPage();
  if (!page || !vp) return null;
  const { left, top, width, height, dpr } = vp;
  const hitR = 20 * dpr;

  // Reverse order so top-most box wins
  for (let i = page.eraseBoxes.length - 1; i >= 0; i--) {
    const b = page.eraseBoxes[i];
    const bx = left + Math.min(b.left, b.right) * width;
    const by = top + Math.min(b.top, b.bottom) * height;
    const bw = Math.abs(b.right - b.left) * width;
    const bh = Math.abs(b.bottom - b.top) * height;

    // 1. Delete badge
    const delX = bx + bw;
    const delY = by - 12 * dpr;
    if (Math.hypot(px - delX, py - delY) <= 18 * dpr) {
      return { type: "DELETE", box: b };
    }

    // 2. Corners
    const corners = [
      { key: "tl", x: bx, y: by },
      { key: "tr", x: bx + bw, y: by },
      { key: "br", x: bx + bw, y: by + bh },
      { key: "bl", x: bx, y: by + bh },
    ];
    for (const c of corners) {
      if (Math.hypot(px - c.x, py - c.y) <= hitR) {
        return { type: "RESIZE", box: b, corner: c.key };
      }
    }

    // 3. Body move
    if (px >= bx && px <= bx + bw && py >= by && py <= by + bh) {
      return { type: "MOVE", box: b };
    }
  }
  return null;
}

function getTwoPointers() {
  const arr = Array.from(state.pointers.values());
  return arr.length >= 2 ? [arr[0], arr[1]] : null;
}

function initEditorCanvasEvents() {
  const canvas = els.editorCanvas;

  canvas.addEventListener("pointerdown", (e) => {
    canvas.setPointerCapture(e.pointerId);
    const pt = clientToCanvasPx(e.clientX, e.clientY);
    state.pointers.set(e.pointerId, pt);

    // 2-finger pinch/pan takes priority immediately
    const pair = getTwoPointers();
    if (pair) {
      state.activeStroke = null;
      state.fingerCursor = null;
      state.boxGesture = null;
      const dist = Math.hypot(pair[1].x - pair[0].x, pair[1].y - pair[0].y);
      const midX = (pair[0].x + pair[1].x) / 2;
      const midY = (pair[0].y + pair[1].y) / 2;
      state.pinchStart = {
        dist: Math.max(10, dist),
        midX,
        midY,
        zoom: state.zoom,
        panX: state.panX,
        panY: state.panY,
      };
      renderEditorCanvas();
      return;
    }

    const page = currentPage();
    const vp = getImageViewportRect();
    if (!page || !vp) return;

    // Single-finger behavior
    if (state.activeTab === "manual" && !state.showOriginal) {
      if (state.manualTool === "BOX") {
        const hit = hitTestBoxControl(pt.x, pt.y, vp);
        if (hit?.type === "DELETE") {
          page.eraseBoxes = page.eraseBoxes.filter((b) => b.id !== hit.box.id);
          rebuildDisplayCanvas(page);
          updateManualButtons();
          renderEditorCanvas();
          return;
        }
        const norm = canvasPxToNorm(pt.x, pt.y, vp);
        if (hit?.type === "RESIZE") {
          state.boxGesture = {
            type: "RESIZE",
            box: hit.box,
            corner: hit.corner,
          };
          return;
        }
        if (hit?.type === "MOVE") {
          state.boxGesture = {
            type: "MOVE",
            box: hit.box,
            startNx: norm.x,
            startNy: norm.y,
            orig: { ...hit.box },
          };
          return;
        }
        // Start creating a new manual box if touch is inside image
        if (pt.x >= vp.left && pt.x <= vp.left + vp.width && pt.y >= vp.top && pt.y <= vp.top + vp.height) {
          state.boxGesture = {
            type: "CREATE",
            startNx: norm.x,
            startNy: norm.y,
            draftBox: {
              id: `box_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`,
              left: norm.x,
              top: norm.y,
              right: norm.x,
              bottom: norm.y,
              source: "MANUAL",
              _draft: true,
            },
          };
          renderEditorCanvas();
          return;
        }
      } else {
        // Brush ERASE or RESTORE
        if (pt.x >= vp.left && pt.x <= vp.left + vp.width && pt.y >= vp.top && pt.y <= vp.top + vp.height) {
          const norm = canvasPxToNorm(pt.x, pt.y, vp);
          state.fingerCursor = { sx: pt.x, sy: pt.y };
          state.activeStroke = {
            mode: state.manualTool,
            normalizedRadius: state.brushNormalizedRadius,
            points: [norm],
          };
          renderEditorCanvas();
          return;
        }
      }
    }

    // Fallback: single-finger pan when zoomed in
    state.pinchStart = {
      singlePan: true,
      midX: pt.x,
      midY: pt.y,
      panX: state.panX,
      panY: state.panY,
    };
  });

  canvas.addEventListener("pointermove", (e) => {
    if (!state.pointers.has(e.pointerId)) return;
    const pt = clientToCanvasPx(e.clientX, e.clientY);
    state.pointers.set(e.pointerId, pt);

    const pair = getTwoPointers();
    if (pair && state.pinchStart && !state.pinchStart.singlePan) {
      const dist = Math.hypot(pair[1].x - pair[0].x, pair[1].y - pair[0].y);
      const midX = (pair[0].x + pair[1].x) / 2;
      const midY = (pair[0].y + pair[1].y) / 2;
      state.zoom = clamp(state.pinchStart.zoom * (dist / state.pinchStart.dist), 0.75, 6);
      state.panX = state.pinchStart.panX + (midX - state.pinchStart.midX);
      state.panY = state.pinchStart.panY + (midY - state.pinchStart.midY);
      renderEditorCanvas();
      return;
    }

    if (state.pinchStart?.singlePan) {
      state.panX = state.pinchStart.panX + (pt.x - state.pinchStart.midX);
      state.panY = state.pinchStart.panY + (pt.y - state.pinchStart.midY);
      renderEditorCanvas();
      return;
    }

    const vp = getImageViewportRect();
    if (!vp) return;

    if (state.activeStroke) {
      state.fingerCursor = { sx: pt.x, sy: pt.y };
      const norm = canvasPxToNorm(pt.x, pt.y, vp);
      state.activeStroke.points.push(norm);
      renderEditorCanvas();
      return;
    }

    if (state.boxGesture) {
      const norm = canvasPxToNorm(pt.x, pt.y, vp);
      const g = state.boxGesture;
      if (g.type === "CREATE") {
        g.draftBox.left = Math.min(g.startNx, norm.x);
        g.draftBox.right = Math.max(g.startNx, norm.x);
        g.draftBox.top = Math.min(g.startNy, norm.y);
        g.draftBox.bottom = Math.max(g.startNy, norm.y);
        renderEditorCanvas();
      } else if (g.type === "MOVE") {
        const dx = norm.x - g.startNx;
        const dy = norm.y - g.startNy;
        const bw = g.orig.right - g.orig.left;
        const bh = g.orig.bottom - g.orig.top;
        const nl = clamp(g.orig.left + dx, 0, 1 - bw);
        const nt = clamp(g.orig.top + dy, 0, 1 - bh);
        g.box.left = nl;
        g.box.right = nl + bw;
        g.box.top = nt;
        g.box.bottom = nt + bh;
        rebuildDisplayCanvas(currentPage());
        renderEditorCanvas();
      } else if (g.type === "RESIZE") {
        const minSize = 0.012;
        if (g.corner === "tl" || g.corner === "bl") {
          g.box.left = clamp(norm.x, 0, g.box.right - minSize);
        } else {
          g.box.right = clamp(norm.x, g.box.left + minSize, 1);
        }
        if (g.corner === "tl" || g.corner === "tr") {
          g.box.top = clamp(norm.y, 0, g.box.bottom - minSize);
        } else {
          g.box.bottom = clamp(norm.y, g.box.top + minSize, 1);
        }
        rebuildDisplayCanvas(currentPage());
        renderEditorCanvas();
      }
    }
  });

  const endPointer = (e) => {
    state.pointers.delete(e.pointerId);
    const page = currentPage();

    if (state.activeStroke && page) {
      page.strokes.push(state.activeStroke);
      page.redoStrokes = [];
      state.activeStroke = null;
      state.fingerCursor = null;
      rebuildDisplayCanvas(page);
      updateManualButtons();
      renderEditorCanvas();
    }

    if (state.boxGesture && page) {
      if (state.boxGesture.type === "CREATE") {
        const b = state.boxGesture.draftBox;
        if (b.right - b.left > 0.01 && b.bottom - b.top > 0.01) {
          delete b._draft;
          page.eraseBoxes.push(b);
          rebuildDisplayCanvas(page);
          updateManualButtons();
        }
      }
      state.boxGesture = null;
      renderEditorCanvas();
    }

    if (state.pointers.size < 2) {
      state.pinchStart = null;
    }
  };

  canvas.addEventListener("pointerup", endPointer);
  canvas.addEventListener("pointercancel", endPointer);

  // Desktop mouse wheel zoom convenience
  canvas.addEventListener(
    "wheel",
    (e) => {
      e.preventDefault();
      const factor = e.deltaY < 0 ? 1.12 : 0.89;
      state.zoom = clamp(state.zoom * factor, 0.75, 6);
      renderEditorCanvas();
    },
    { passive: false }
  );
}

// ============================================================================
// Perspective Crop Modal
// ============================================================================

function openCropModal() {
  const page = currentPage();
  if (!page) return;
  state.cropQuad = cloneQuad(page.cropQuad);
  els.cropModal.classList.remove("hidden");
  resizeCropCanvas();
}

function closeCropModal() {
  els.cropModal.classList.add("hidden");
  state.cropActiveCorner = null;
}

function resizeCropCanvas() {
  const rect = els.cropCanvas.parentElement.getBoundingClientRect();
  const dpr = Math.min(window.devicePixelRatio || 1, 2);
  els.cropCanvas.width = Math.max(1, Math.round(rect.width * dpr));
  els.cropCanvas.height = Math.max(1, Math.round(rect.height * dpr));
  renderCropCanvas();
}

function getCropImageRect() {
  const page = currentPage();
  if (!page) return null;
  const img = page.rawCanvas;
  const cw = els.cropCanvas.width;
  const ch = els.cropCanvas.height;
  const dpr = Math.min(window.devicePixelRatio || 1, 2);
  const pad = 26 * dpr;
  const scale = Math.min((cw - pad * 2) / img.width, (ch - pad * 2) / img.height);
  const w = img.width * scale;
  const h = img.height * scale;
  return { left: (cw - w) / 2, top: (ch - h) / 2, width: w, height: h, img, dpr };
}

function renderCropCanvas() {
  const ctx = els.cropCanvas.getContext("2d");
  ctx.clearRect(0, 0, els.cropCanvas.width, els.cropCanvas.height);
  const r = getCropImageRect();
  const q = state.cropQuad;
  if (!r || !q) return;

  ctx.drawImage(r.img, r.left, r.top, r.width, r.height);

  const toPt = (p) => ({ x: r.left + p.x * r.width, y: r.top + p.y * r.height });
  const tl = toPt(q.tl);
  const tr = toPt(q.tr);
  const br = toPt(q.br);
  const bl = toPt(q.bl);

  // Dim outside quad
  ctx.save();
  ctx.fillStyle = "rgba(15, 23, 42, 0.52)";
  ctx.beginPath();
  ctx.rect(r.left, r.top, r.width, r.height);
  ctx.moveTo(tl.x, tl.y);
  ctx.lineTo(bl.x, bl.y);
  ctx.lineTo(br.x, br.y);
  ctx.lineTo(tr.x, tr.y);
  ctx.closePath();
  ctx.fill("evenodd");
  ctx.restore();

  // 3x3 perspective grid lines
  ctx.save();
  ctx.strokeStyle = "rgba(255, 255, 255, 0.45)";
  ctx.lineWidth = 1.2 * r.dpr;
  for (const t of [1 / 3, 2 / 3]) {
    const topP = { x: tl.x + (tr.x - tl.x) * t, y: tl.y + (tr.y - tl.y) * t };
    const botP = { x: bl.x + (br.x - bl.x) * t, y: bl.y + (br.y - bl.y) * t };
    ctx.beginPath();
    ctx.moveTo(topP.x, topP.y);
    ctx.lineTo(botP.x, botP.y);
    ctx.stroke();

    const leftP = { x: tl.x + (bl.x - tl.x) * t, y: tl.y + (bl.y - tl.y) * t };
    const rightP = { x: tr.x + (br.x - tr.x) * t, y: tr.y + (br.y - tr.y) * t };
    ctx.beginPath();
    ctx.moveTo(leftP.x, leftP.y);
    ctx.lineTo(rightP.x, rightP.y);
    ctx.stroke();
  }

  // Outer quad border
  ctx.strokeStyle = "#38BDF8";
  ctx.lineWidth = 2.6 * r.dpr;
  ctx.beginPath();
  ctx.moveTo(tl.x, tl.y);
  ctx.lineTo(tr.x, tr.y);
  ctx.lineTo(br.x, br.y);
  ctx.lineTo(bl.x, bl.y);
  ctx.closePath();
  ctx.stroke();

  // Corner handles
  for (const [key, pt] of [
    ["tl", tl],
    ["tr", tr],
    ["br", br],
    ["bl", bl],
  ]) {
    const active = state.cropActiveCorner === key;
    ctx.beginPath();
    ctx.arc(pt.x, pt.y, (active ? 16 : 12) * r.dpr, 0, Math.PI * 2);
    ctx.fillStyle = active ? "#38BDF8" : "#FFFFFF";
    ctx.fill();
    ctx.lineWidth = 3 * r.dpr;
    ctx.strokeStyle = "#2563EB";
    ctx.stroke();
  }
  ctx.restore();
}

function initCropCanvasEvents() {
  const c = els.cropCanvas;

  c.addEventListener("pointerdown", (e) => {
    const r = getCropImageRect();
    const q = state.cropQuad;
    if (!r || !q) return;
    c.setPointerCapture(e.pointerId);
    const rect = c.getBoundingClientRect();
    const dpr = c.width / Math.max(1, rect.width);
    const px = (e.clientX - rect.left) * dpr;
    const py = (e.clientY - rect.top) * dpr;

    let bestKey = null;
    let bestDist = 42 * r.dpr;
    for (const key of ["tl", "tr", "br", "bl"]) {
      const cx = r.left + q[key].x * r.width;
      const cy = r.top + q[key].y * r.height;
      const d = Math.hypot(px - cx, py - cy);
      if (d < bestDist) {
        bestDist = d;
        bestKey = key;
      }
    }
    state.cropActiveCorner = bestKey;
    renderCropCanvas();
  });

  c.addEventListener("pointermove", (e) => {
    if (!state.cropActiveCorner) return;
    const r = getCropImageRect();
    if (!r) return;
    const rect = c.getBoundingClientRect();
    const dpr = c.width / Math.max(1, rect.width);
    const px = (e.clientX - rect.left) * dpr;
    const py = (e.clientY - rect.top) * dpr;
    state.cropQuad[state.cropActiveCorner] = {
      x: clamp((px - r.left) / r.width, 0, 1),
      y: clamp((py - r.top) / r.height, 0, 1),
    };
    renderCropCanvas();
  });

  const endCrop = () => {
    state.cropActiveCorner = null;
    renderCropCanvas();
  };
  c.addEventListener("pointerup", endCrop);
  c.addEventListener("pointercancel", endCrop);
}

async function applyCropModal() {
  const page = currentPage();
  if (!page || !state.cropQuad) return;
  closeCropModal();

  setBusy(true, "正在進行透視拉正與重新去痕…");
  await nextFrame();
  try {
    page.cropQuad = cloneQuad(state.cropQuad);
    if (isFullQuad(page.cropQuad)) {
      page.workingCanvas = page.rawCanvas;
    } else {
      page.workingCanvas = warpCanvasPerspective(page.rawCanvas, page.cropQuad, 1650);
    }
    page.aiCleanCanvas = null;
    page.strokes = [];
    page.redoStrokes = [];
    page.eraseBoxes = [];
    resetViewportTransform();
    await reprocessCurrentPage(false);
    showToast("已完成透視裁切與拉正");
  } finally {
    setBusy(false);
  }
}

// ============================================================================
// Export (PNG / PDF / AirPrint)
// ============================================================================

function canvasToBlob(canvas, type = "image/png", quality = 0.95) {
  return new Promise((resolve) => canvas.toBlob(resolve, type, quality));
}

async function shareOrDownloadBlob(blob, filename) {
  const file = new File([blob], filename, { type: blob.type });
  if (navigator.canShare && navigator.canShare({ files: [file] })) {
    try {
      await navigator.share({
        files: [file],
        title: "考卷還原小幫手",
      });
      return true;
    } catch (err) {
      if (err?.name === "AbortError") return false;
    }
  }
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 4000);
  return true;
}

async function ensureAllPagesProcessed() {
  for (let i = 0; i < state.pages.length; i++) {
    const p = state.pages[i];
    if (!p.baseCleanCanvas && !p.aiCleanCanvas) {
      setBusy(true, `準備第 ${i + 1} / ${state.pages.length} 頁…`);
      await nextFrame();
      p.baseCleanCanvas = cleanCanvasOffline(p.workingCanvas, p.settings);
    }
    rebuildDisplayCanvas(p);
  }
}

async function exportCurrentPng() {
  const page = currentPage();
  if (!page) return;
  els.exportModal.classList.add("hidden");
  setBusy(true, "正在產生高畫質 PNG…");
  await nextFrame();
  try {
    rebuildDisplayCanvas(page);
    const blob = await canvasToBlob(page.displayCanvas, "image/png");
    const stamp = new Date().toISOString().slice(0, 10);
    await shareOrDownloadBlob(blob, `clean_exam_${stamp}_p${state.currentIndex + 1}.png`);
    showToast("已匯出圖片");
  } catch (err) {
    showToast(`匯出失敗：${err.message || err}`);
  } finally {
    setBusy(false);
  }
}

async function exportAllPdf() {
  if (state.pages.length === 0) return;
  if (!window.jspdf?.jsPDF) {
    showToast("PDF 匯出引擎尚未載入完成，請稍後再試");
    return;
  }
  els.exportModal.classList.add("hidden");
  setBusy(true, "正在產生多頁 PDF…");
  await nextFrame();
  try {
    await ensureAllPagesProcessed();
    const { jsPDF } = window.jspdf;
    let doc = null;

    for (let i = 0; i < state.pages.length; i++) {
      const canvas = state.pages[i].displayCanvas;
      const isLandscape = canvas.width > canvas.height;
      const orientation = isLandscape ? "landscape" : "portrait";
      if (!doc) {
        doc = new jsPDF({ orientation, unit: "mm", format: "a4" });
      } else {
        doc.addPage("a4", orientation);
      }

      const pageW = doc.internal.pageSize.getWidth();
      const pageH = doc.internal.pageSize.getHeight();
      const margin = 6;
      const maxW = pageW - margin * 2;
      const maxH = pageH - margin * 2;
      const scale = Math.min(maxW / canvas.width, maxH / canvas.height);
      const drawW = canvas.width * scale;
      const drawH = canvas.height * scale;
      const x = (pageW - drawW) / 2;
      const y = (pageH - drawH) / 2;

      const jpegUrl = canvas.toDataURL("image/jpeg", 0.92);
      doc.addImage(jpegUrl, "JPEG", x, y, drawW, drawH, undefined, "FAST");
    }

    const pdfBlob = doc.output("blob");
    const stamp = new Date().toISOString().slice(0, 10);
    await shareOrDownloadBlob(pdfBlob, `clean_exam_${stamp}.pdf`);
    showToast(`已匯出 ${state.pages.length} 頁 PDF`);
  } catch (err) {
    console.error(err);
    showToast(`PDF 匯出失敗：${err.message || err}`);
  } finally {
    setBusy(false);
  }
}

async function printAllPages() {
  if (state.pages.length === 0) return;
  els.exportModal.classList.add("hidden");
  setBusy(true, "正在準備列印頁面…");
  await nextFrame();
  try {
    await ensureAllPagesProcessed();
    els.printArea.innerHTML = "";
    for (const p of state.pages) {
      const img = document.createElement("img");
      img.src = p.displayCanvas.toDataURL("image/png");
      els.printArea.appendChild(img);
    }
    setBusy(false);
    setTimeout(() => window.print(), 120);
  } catch (err) {
    setBusy(false);
    showToast(`列印失敗：${err.message || err}`);
  }
}

// ============================================================================
// ⓘ App Info & Usage Stats Modal
// ============================================================================

function renderStatsToModal(stats) {
  state.stats = stats;
  const fmt = (n) => Number(n || 0).toLocaleString("zh-TW");
  els.statCombinedTotal.textContent = fmt(stats.combinedTotal);
  els.statCombinedUsers.textContent = fmt(stats.combinedUsers);
  els.statCombinedToday.textContent = fmt(stats.combinedToday);

  els.statAndroidToday.textContent = fmt(stats.androidToday);
  els.statAndroidTotal.textContent = fmt(stats.androidTotal);
  els.statAndroidUsers.textContent = fmt(stats.androidUsers);

  els.statWebToday.textContent = fmt(stats.webToday);
  els.statWebTotal.textContent = fmt(stats.webTotal);
  els.statWebUsers.textContent = fmt(stats.webUsers);

  els.statSyncText.textContent = stats.syncStatusMessage || "";
  els.statSyncBadge.textContent = stats.isCloudSynced ? "雲端即時同步" : "本機統計模式";
  els.statSyncBadge.classList.toggle("synced", Boolean(stats.isCloudSynced));
  if (document.activeElement !== els.inputStatsUrl) {
    els.inputStatsUrl.value = stats.syncEndpoint || "";
  }
}

async function openInfoModal() {
  renderStatsToModal(state.stats);
  els.infoModal.classList.remove("hidden");
  const latest = await refreshStats();
  renderStatsToModal(latest);
}

function closeInfoModal() {
  els.infoModal.classList.add("hidden");
}

// ============================================================================
// Event Wiring & Bootstrap
// ============================================================================

function initUiListeners() {
  // Home import buttons
  els.btnCamera.addEventListener("click", () => els.cameraInput.click());
  els.btnGallery.addEventListener("click", () => els.galleryInput.click());
  els.btnPdf.addEventListener("click", () => els.pdfInput.click());

  els.cameraInput.addEventListener("change", (e) => {
    handleImageFiles(e.target.files);
    e.target.value = "";
  });
  els.galleryInput.addEventListener("change", (e) => {
    handleImageFiles(e.target.files);
    e.target.value = "";
  });
  els.pdfInput.addEventListener("change", (e) => {
    handlePdfFile(e.target.files?.[0]);
    e.target.value = "";
  });

  // Editor header
  els.btnBackHome.addEventListener("click", backToHome);
  els.btnOpenCrop.addEventListener("click", openCropModal);
  els.btnCompare.addEventListener("click", () => {
    state.showOriginal = !state.showOriginal;
    els.btnCompare.classList.toggle("active", state.showOriginal);
    updateStageHint();
    renderEditorCanvas();
  });
  els.btnOpenExport.addEventListener("click", () => els.exportModal.classList.remove("hidden"));

  // Zoom FABs
  els.btnZoomIn.addEventListener("click", () => {
    state.zoom = clamp(state.zoom * 1.25, 0.75, 6);
    renderEditorCanvas();
  });
  els.btnZoomOut.addEventListener("click", () => {
    state.zoom = clamp(state.zoom / 1.25, 0.75, 6);
    renderEditorCanvas();
  });
  els.btnZoomReset.addEventListener("click", () => {
    resetViewportTransform();
    renderEditorCanvas();
  });

  // Tabs
  document.querySelectorAll(".tab-btn").forEach((btn) => {
    btn.addEventListener("click", () => setActiveTab(btn.dataset.tab));
  });

  // Auto-clean presets
  els.presetRow.querySelectorAll(".chip").forEach((chip) => {
    chip.addEventListener("click", () => {
      const page = currentPage();
      const preset = PRESETS[chip.dataset.preset];
      if (!page || !preset) return;
      page.settings = { ...preset };
      page.aiCleanCanvas = null;
      syncControlsFromPage();
      reprocessCurrentPage(false);
    });
  });

  // Auto-clean switches & sliders
  const bindSetting = (el, updater) => {
    el.addEventListener("input", () => {
      const page = currentPage();
      if (!page) return;
      page.settings.id = "CUSTOM";
      updater(page.settings);
      syncControlsFromPage();
      scheduleReprocess();
    });
  };

  bindSetting(els.chkRed, (s) => (s.removeRedMarks = els.chkRed.checked));
  bindSetting(els.chkBlue, (s) => (s.removeBlueMarks = els.chkBlue.checked));
  bindSetting(els.chkOther, (s) => (s.removeOtherColors = els.chkOther.checked));
  bindSetting(els.chkBw, (s) => (s.blackAndWhiteOutput = els.chkBw.checked));
  bindSetting(els.rngRed, (s) => (s.redSensitivity = Number(els.rngRed.value) / 100));
  bindSetting(els.rngBlue, (s) => (s.blueSensitivity = Number(els.rngBlue.value) / 100));
  bindSetting(els.rngPencil, (s) => (s.pencilRemovalStrength = Number(els.rngPencil.value) / 100));
  bindSetting(els.rngContrast, (s) => (s.contrastBoost = Number(els.rngContrast.value) / 100));

  // Manual tools
  els.toolBox.addEventListener("click", () => {
    state.manualTool = "BOX";
    updateManualButtons();
  });
  els.toolErase.addEventListener("click", () => {
    state.manualTool = "ERASE";
    updateManualButtons();
  });
  els.toolRestore.addEventListener("click", () => {
    state.manualTool = "RESTORE";
    updateManualButtons();
  });

  els.chkBlackHw.addEventListener("change", () => {
    state.includeBlackHw = els.chkBlackHw.checked;
    updateManualButtons();
  });

  els.rngHwSens.addEventListener("input", () => {
    state.blackHwSensitivity = Number(els.rngHwSens.value) / 100;
    els.valHwSens.textContent = `${els.rngHwSens.value}%`;
  });

  els.rngBrush.addEventListener("input", () => {
    const val = Number(els.rngBrush.value);
    state.brushNormalizedRadius = val / 1000;
    els.valBrush.textContent = String(val);
  });

  els.btnAutoBoxes.addEventListener("click", async () => {
    const page = currentPage();
    if (!page) return;
    setBusy(true, "正在分析彩筆、鉛筆與疑似黑筆手寫區域…");
    await nextFrame();
    try {
      const detected = detectEraseRegions(page.workingCanvas, {
        includeColorAndPencil: true,
        includeBlackHandwriting: state.includeBlackHw,
        sensitivity: state.blackHwSensitivity,
      });
      const manualBoxes = page.eraseBoxes.filter((b) => b.source === "MANUAL");
      page.eraseBoxes = [...manualBoxes, ...detected];
      rebuildDisplayCanvas(page);
      updateManualButtons();
      renderEditorCanvas();
      showToast(
        detected.length > 0
          ? `已自動框出 ${detected.length} 個區域（可拖角調整或點 × 刪除）`
          : "未偵測到明顯作答區域，可改用手動框選或提高靈敏度"
      );
    } finally {
      setBusy(false);
    }
  });

  els.btnClearBoxes.addEventListener("click", () => {
    const page = currentPage();
    if (!page) return;
    page.eraseBoxes = [];
    rebuildDisplayCanvas(page);
    updateManualButtons();
    renderEditorCanvas();
  });

  els.btnUndo.addEventListener("click", () => {
    const page = currentPage();
    if (!page || page.strokes.length === 0) return;
    page.redoStrokes.push(page.strokes.pop());
    rebuildDisplayCanvas(page);
    updateManualButtons();
    renderEditorCanvas();
  });

  els.btnRedo.addEventListener("click", () => {
    const page = currentPage();
    if (!page || page.redoStrokes.length === 0) return;
    page.strokes.push(page.redoStrokes.pop());
    rebuildDisplayCanvas(page);
    updateManualButtons();
    renderEditorCanvas();
  });

  // Gemini AI config persistence
  els.aiApiKey.value = localStorage.getItem(LS_AI_KEY) || "";
  els.aiModel.value = localStorage.getItem(LS_AI_MODEL) || "gemini-2.5-flash-image";
  els.aiPrompt.value = localStorage.getItem(LS_AI_PROMPT) || DEFAULT_GEMINI_PROMPT;

  els.aiApiKey.addEventListener("change", () => localStorage.setItem(LS_AI_KEY, els.aiApiKey.value.trim()));
  els.aiModel.addEventListener("change", () => localStorage.setItem(LS_AI_MODEL, els.aiModel.value));
  els.aiPrompt.addEventListener("change", () => localStorage.setItem(LS_AI_PROMPT, els.aiPrompt.value));

  els.btnRunAi.addEventListener("click", async () => {
    const page = currentPage();
    if (!page) return;
    const apiKey = els.aiApiKey.value.trim();
    if (!apiKey) {
      showToast("請先填入您的 Gemini API Key");
      els.aiApiKey.focus();
      return;
    }
    localStorage.setItem(LS_AI_KEY, apiKey);
    setBusy(true, "正在呼叫 Gemini AI 清除黑筆手寫作答（約 10~25 秒）…");
    await nextFrame();
    try {
      const aiCanvas = await runGeminiCleaner(page.workingCanvas, {
        apiKey,
        modelName: els.aiModel.value,
        prompt: els.aiPrompt.value,
        settings: page.settings,
      });
      page.aiCleanCanvas = aiCanvas;
      rebuildDisplayCanvas(page);
      syncControlsFromPage();
      renderEditorCanvas();
      showToast("Gemini AI 清除完成！");
    } catch (err) {
      console.error(err);
      showToast(err.message || "Gemini AI 處理失敗", 3800);
    } finally {
      setBusy(false);
    }
  });

  els.btnClearAiResult.addEventListener("click", () => {
    const page = currentPage();
    if (!page) return;
    page.aiCleanCanvas = null;
    syncControlsFromPage();
    reprocessCurrentPage(false);
    showToast("已切回離線演算法結果");
  });

  // Crop modal controls
  els.btnCropCancel.addEventListener("click", closeCropModal);
  els.btnCropApply.addEventListener("click", applyCropModal);
  els.btnCropReset.addEventListener("click", () => {
    state.cropQuad = fullQuad();
    renderCropCanvas();
  });
  els.btnCropAuto.addEventListener("click", () => {
    const page = currentPage();
    if (!page) return;
    state.cropQuad = detectDocumentQuad(page.rawCanvas);
    renderCropCanvas();
    showToast("已自動偵測考卷四角");
  });

  // Export modal controls
  els.btnCloseExport.addEventListener("click", () => els.exportModal.classList.add("hidden"));
  els.exportModal.addEventListener("click", (e) => {
    if (e.target === els.exportModal) els.exportModal.classList.add("hidden");
  });
  els.btnExportPng.addEventListener("click", exportCurrentPng);
  els.btnExportPdf.addEventListener("click", exportAllPdf);
  els.btnPrint.addEventListener("click", printAllPages);

  // ⓘ Info & Stats modal controls
  els.homeInfoBtn.addEventListener("click", openInfoModal);
  els.editorInfoBtn.addEventListener("click", openInfoModal);
  els.btnCloseInfo.addEventListener("click", closeInfoModal);
  els.btnCloseInfoBottom.addEventListener("click", closeInfoModal);
  els.infoModal.addEventListener("click", (e) => {
    if (e.target === els.infoModal) closeInfoModal();
  });
  els.btnSaveStatsUrl.addEventListener("click", async () => {
    saveSyncUrl(els.inputStatsUrl.value);
    showToast("正在同步跨平台統計…");
    const updated = await recordWebSessionAndSync();
    renderStatsToModal(updated);
    showToast(updated.isCloudSynced ? "已成功連線 Cloudflare 統計伺服器" : updated.syncStatusMessage);
  });
  els.btnRefreshStats.addEventListener("click", async () => {
    const latest = await refreshStats();
    renderStatsToModal(latest);
    showToast("已重新整理統計數據");
  });

  window.addEventListener("resize", () => {
    if (!els.editorView.classList.contains("hidden")) resizeEditorCanvas();
    if (!els.cropModal.classList.contains("hidden")) resizeCropCanvas();
  });
}

async function bootstrap() {
  initUiListeners();
  initEditorCanvasEvents();
  initCropCanvasEvents();

  // Record this Web / iPhone visit and sync with Cloudflare Worker if configured
  const stats = await recordWebSessionAndSync();
  renderStatsToModal(stats);
}

bootstrap();
