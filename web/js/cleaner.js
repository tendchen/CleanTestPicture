/**
 * Pure-JavaScript port of CleanTestPicture's exam paper cleaning engine:
 *  - ExamPixelProcessor (local paper illumination whitening, HSV red/blue/other removal, pencil suppression)
 *  - PerspectiveTransform (8x8 homography solver, bilinear warp, automatic desk-vs-paper quad detection)
 *  - EraseRegionDetector (color/pencil clustering + offline printed-vs-handwritten geometric analysis)
 *  - Manual Brush & EraseBox canvas renderer
 *  - Gemini AI REST image-editing client
 */

export const PRESETS = {
  RED_AND_BLUE: {
    id: "RED_AND_BLUE",
    name: "紅藍筆去痕",
    removeRedMarks: true,
    redSensitivity: 0.68,
    removeBlueMarks: true,
    blueSensitivity: 0.58,
    removeOtherColors: false,
    otherColorSensitivity: 0.5,
    pencilRemovalStrength: 0.15,
    whitenBackground: true,
    contrastBoost: 0.25,
    blackAndWhiteOutput: false,
  },
  PENCIL_AND_RED: {
    id: "PENCIL_AND_RED",
    name: "鉛筆＋紅筆",
    removeRedMarks: true,
    redSensitivity: 0.7,
    removeBlueMarks: true,
    blueSensitivity: 0.45,
    removeOtherColors: false,
    otherColorSensitivity: 0.45,
    pencilRemovalStrength: 0.58,
    whitenBackground: true,
    contrastBoost: 0.35,
    blackAndWhiteOutput: false,
  },
  RED_ONLY: {
    id: "RED_ONLY",
    name: "僅去紅筆批改",
    removeRedMarks: true,
    redSensitivity: 0.7,
    removeBlueMarks: false,
    blueSensitivity: 0.5,
    removeOtherColors: false,
    otherColorSensitivity: 0.5,
    pencilRemovalStrength: 0.0,
    whitenBackground: true,
    contrastBoost: 0.15,
    blackAndWhiteOutput: false,
  },
  CLEAN_BW_PRINT: {
    id: "CLEAN_BW_PRINT",
    name: "黑白列印漂白",
    removeRedMarks: true,
    redSensitivity: 0.72,
    removeBlueMarks: true,
    blueSensitivity: 0.62,
    removeOtherColors: true,
    otherColorSensitivity: 0.55,
    pencilRemovalStrength: 0.55,
    whitenBackground: true,
    contrastBoost: 0.5,
    blackAndWhiteOutput: true,
  },
};

export const DEFAULT_GEMINI_PROMPT =
  "Edit this exam paper image to restore it into a clean, blank, unanswered test sheet ready for a student to retake. " +
  "Completely remove ALL handwritten answers (including black ink pen, blue ink pen, and pencil handwriting), " +
  "scratch calculations, circled multiple-choice answers, filled-in blanks, and ALL teacher grading marks " +
  "(red or blue checkmarks, crosses, circles, handwritten scores, and comments). " +
  "Preserve 100% of the original printed content verbatim: keep every printed Chinese/English character, " +
  "question number, math symbol, fraction, table line, blank parentheses/underlines, and printed diagram sharp and unchanged. " +
  "Use a clean white paper background and keep the exact same page layout and aspect ratio.";

// ============================================================================
// 1. Offline Exam Pixel Processor
// ============================================================================

function clamp(v, lo, hi) {
  return v < lo ? lo : v > hi ? hi : v;
}

function percentileFromHist(hist, total, p = 0.88) {
  const target = clamp(Math.floor(total * p), 1, total);
  let acc = 0;
  for (let b = 0; b < 32; b++) {
    acc += hist[b];
    if (acc >= target) return clamp(b * 8 + 4, 1, 255);
  }
  return 255;
}

function boxBlurGrid(grid, w, h) {
  if (w <= 1 && h <= 1) return grid;
  const out = new Float32Array(grid.length);
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      let sum = 0;
      let count = 0;
      for (let dy = -1; dy <= 1; dy++) {
        const ny = y + dy;
        if (ny < 0 || ny >= h) continue;
        for (let dx = -1; dx <= 1; dx++) {
          const nx = x + dx;
          if (nx < 0 || nx >= w) continue;
          sum += grid[ny * w + nx];
          count++;
        }
      }
      out[y * w + x] = sum / count;
    }
  }
  return out;
}

function estimateLocalBackground(rgba, width, height) {
  const cellSize = Math.max(12, Math.floor(Math.min(width, height) / 32));
  const gridW = Math.max(1, Math.ceil(width / cellSize));
  const gridH = Math.max(1, Math.ceil(height / cellSize));
  const gridSize = gridW * gridH;

  const bgR = new Float32Array(gridSize);
  const bgG = new Float32Array(gridSize);
  const bgB = new Float32Array(gridSize);

  const histR = new Int32Array(32);
  const histG = new Int32Array(32);
  const histB = new Int32Array(32);
  const gHistR = new Int32Array(32);
  const gHistG = new Int32Array(32);
  const gHistB = new Int32Array(32);
  let gCount = 0;

  const step = width * height > 500000 ? 2 : 1;

  for (let gy = 0; gy < gridH; gy++) {
    const y0 = gy * cellSize;
    const y1 = Math.min(y0 + cellSize, height);
    for (let gx = 0; gx < gridW; gx++) {
      const x0 = gx * cellSize;
      const x1 = Math.min(x0 + cellSize, width);
      histR.fill(0);
      histG.fill(0);
      histB.fill(0);
      let count = 0;

      for (let y = y0; y < y1; y += step) {
        const row = y * width;
        for (let x = x0; x < x1; x += step) {
          const p = (row + x) << 2;
          const rb = rgba[p] >> 3;
          const gb = rgba[p + 1] >> 3;
          const bb = rgba[p + 2] >> 3;
          histR[rb]++;
          histG[gb]++;
          histB[bb]++;
          gHistR[rb]++;
          gHistG[gb]++;
          gHistB[bb]++;
          count++;
          gCount++;
        }
      }

      const idx = gy * gridW + gx;
      if (count > 0) {
        bgR[idx] = percentileFromHist(histR, count);
        bgG[idx] = percentileFromHist(histG, count);
        bgB[idx] = percentileFromHist(histB, count);
      } else {
        bgR[idx] = 245;
        bgG[idx] = 245;
        bgB[idx] = 245;
      }
    }
  }

  const globalR = gCount > 0 ? Math.max(150, percentileFromHist(gHistR, gCount)) : 245;
  const globalG = gCount > 0 ? Math.max(150, percentileFromHist(gHistG, gCount)) : 245;
  const globalB = gCount > 0 ? Math.max(150, percentileFromHist(gHistB, gCount)) : 245;

  for (let i = 0; i < gridSize; i++) {
    if (bgR[i] < globalR * 0.62) bgR[i] = globalR;
    if (bgG[i] < globalG * 0.62) bgG[i] = globalG;
    if (bgB[i] < globalB * 0.62) bgB[i] = globalB;
  }

  return {
    gridW,
    gridH,
    cellSize,
    r: boxBlurGrid(bgR, gridW, gridH),
    g: boxBlurGrid(bgG, gridW, gridH),
    b: boxBlurGrid(bgB, gridW, gridH),
  };
}

function sampleBg(grid, ch, x, y) {
  const fx = clamp(x / grid.cellSize - 0.5, 0, grid.gridW - 1);
  const fy = clamp(y / grid.cellSize - 0.5, 0, grid.gridH - 1);
  const x0 = Math.floor(fx);
  const y0 = Math.floor(fy);
  const x1 = Math.min(x0 + 1, grid.gridW - 1);
  const y1 = Math.min(y0 + 1, grid.gridH - 1);
  const tx = fx - x0;
  const ty = fy - y0;
  const c00 = ch[y0 * grid.gridW + x0];
  const c10 = ch[y0 * grid.gridW + x1];
  const c01 = ch[y1 * grid.gridW + x0];
  const c11 = ch[y1 * grid.gridW + x1];
  const top = c00 + (c10 - c00) * tx;
  const bot = c01 + (c11 - c01) * tx;
  return Math.max(64, top + (bot - top) * ty);
}

function meetsColorThreshold(chroma, sat, sensitivity) {
  const s = clamp(sensitivity, 0, 1);
  const minChroma = 72 - s * 58;
  const minSat = 0.42 - s * 0.34;
  return chroma >= minChroma && sat >= minSat;
}

function isRemovableColor(nr, ng, nb, settings) {
  const maxC = Math.max(nr, ng, nb);
  const minC = Math.min(nr, ng, nb);
  const chroma = maxC - minC;
  if (chroma < 10 || maxC < 16) return false;
  const sat = chroma / maxC;

  let hue;
  if (maxC === nr) {
    hue = 60 * (((ng - nb) / chroma) % 6);
  } else if (maxC === ng) {
    hue = 60 * ((nb - nr) / chroma + 2);
  } else {
    hue = 60 * ((nr - ng) / chroma + 4);
  }
  if (hue < 0) hue += 360;

  if (settings.removeRedMarks && (hue <= 42 || hue >= 312) && nr > ng && nr > nb) {
    if (meetsColorThreshold(chroma, sat, settings.redSensitivity)) return true;
  }
  if (settings.removeBlueMarks && hue >= 175 && hue <= 268 && nb > nr) {
    if (meetsColorThreshold(chroma, sat, settings.blueSensitivity)) return true;
  }
  if (settings.removeOtherColors && ((hue >= 42 && hue <= 175) || (hue >= 268 && hue <= 312))) {
    if (meetsColorThreshold(chroma, sat, settings.otherColorSensitivity)) return true;
  }
  return false;
}

/**
 * Cleans an ImageData buffer in-place style and returns a new cleaned HTMLCanvasElement.
 */
export function cleanCanvasOffline(sourceCanvas, settings) {
  const width = sourceCanvas.width;
  const height = sourceCanvas.height;
  const srcCtx = sourceCanvas.getContext("2d", { willReadFrequently: true });
  const srcImg = srcCtx.getImageData(0, 0, width, height);
  const rgba = srcImg.data;
  const total = width * height;

  const bgGrid = estimateLocalBackground(rgba, width, height);

  const normR = new Float32Array(total);
  const normG = new Float32Array(total);
  const normB = new Float32Array(total);
  const colorMask = new Uint8Array(total);
  const anyColor = settings.removeRedMarks || settings.removeBlueMarks || settings.removeOtherColors;

  let idx = 0;
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      const p = idx << 2;
      const bgR = sampleBg(bgGrid, bgGrid.r, x, y);
      const bgG = sampleBg(bgGrid, bgGrid.g, x, y);
      const bgB = sampleBg(bgGrid, bgGrid.b, x, y);

      const nr = clamp((rgba[p] * 255) / bgR, 0, 255);
      const ng = clamp((rgba[p + 1] * 255) / bgG, 0, 255);
      const nb = clamp((rgba[p + 2] * 255) / bgB, 0, 255);
      normR[idx] = nr;
      normG[idx] = ng;
      normB[idx] = nb;

      if (anyColor && isRemovableColor(nr, ng, nb, settings)) {
        colorMask[idx] = 1;
      }
      idx++;
    }
  }

  // Dilate color mask by 1px on non-dark fringe pixels
  const expanded = new Uint8Array(colorMask);
  if (anyColor) {
    for (let y = 0; y < height; y++) {
      const row = y * width;
      for (let x = 0; x < width; x++) {
        const i = row + x;
        if (colorMask[i]) continue;
        const neighbor =
          (x > 0 && colorMask[i - 1]) ||
          (x + 1 < width && colorMask[i + 1]) ||
          (y > 0 && colorMask[i - width]) ||
          (y + 1 < height && colorMask[i + width]);
        if (neighbor) {
          const nr = normR[i];
          const ng = normG[i];
          const nb = normB[i];
          const lum = (0.299 * nr + 0.587 * ng + 0.114 * nb) / 255;
          const chroma = Math.max(nr, ng, nb) - Math.min(nr, ng, nb);
          if (lum > 0.34 || chroma >= 12) expanded[i] = 1;
        }
      }
    }
  }

  const outCanvas = document.createElement("canvas");
  outCanvas.width = width;
  outCanvas.height = height;
  const outCtx = outCanvas.getContext("2d");
  const outImg = outCtx.createImageData(width, height);
  const out = outImg.data;

  const pencilStrength = clamp(settings.pencilRemovalStrength, 0, 1);
  const whiteCut = 0.94 - pencilStrength * 0.4;
  const blackKeep = Math.max(0.18, whiteCut - 0.24);
  const contrastFactor = 1 + clamp(settings.contrastBoost, 0, 1) * 1.1;

  idx = 0;
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      const p = idx << 2;
      out[p + 3] = 255;

      if (expanded[idx]) {
        if (settings.whitenBackground || settings.blackAndWhiteOutput) {
          out[p] = 255;
          out[p + 1] = 255;
          out[p + 2] = 255;
        } else {
          out[p] = clamp(Math.round(sampleBg(bgGrid, bgGrid.r, x, y)), 0, 255);
          out[p + 1] = clamp(Math.round(sampleBg(bgGrid, bgGrid.g, x, y)), 0, 255);
          out[p + 2] = clamp(Math.round(sampleBg(bgGrid, bgGrid.b, x, y)), 0, 255);
        }
        idx++;
        continue;
      }

      let r = settings.whitenBackground ? normR[idx] : rgba[p];
      let g = settings.whitenBackground ? normG[idx] : rgba[p + 1];
      let b = settings.whitenBackground ? normB[idx] : rgba[p + 2];

      if (pencilStrength > 0.01) {
        const lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255;
        if (lum >= whiteCut) {
          r = 255;
          g = 255;
          b = 255;
        } else if (lum > blackKeep) {
          const t = clamp((lum - blackKeep) / (whiteCut - blackKeep), 0, 1);
          const push = t * t * (3 - 2 * t);
          r += (255 - r) * push;
          g += (255 - g) * push;
          b += (255 - b) * push;
        }
      }

      if (settings.contrastBoost > 0.01) {
        r = clamp((r / 255 - 0.52) * contrastFactor + 0.52, 0, 1) * 255;
        g = clamp((g / 255 - 0.52) * contrastFactor + 0.52, 0, 1) * 255;
        b = clamp((b / 255 - 0.52) * contrastFactor + 0.52, 0, 1) * 255;
      }

      if (settings.whitenBackground && r > 240 && g > 240 && b > 240) {
        r = 255;
        g = 255;
        b = 255;
      }

      if (settings.blackAndWhiteOutput) {
        const gray = clamp(Math.round(0.299 * r + 0.587 * g + 0.114 * b), 0, 255);
        out[p] = gray;
        out[p + 1] = gray;
        out[p + 2] = gray;
      } else {
        out[p] = clamp(Math.round(r), 0, 255);
        out[p + 1] = clamp(Math.round(g), 0, 255);
        out[p + 2] = clamp(Math.round(b), 0, 255);
      }
      idx++;
    }
  }

  outCtx.putImageData(outImg, 0, 0);
  return outCanvas;
}

// ============================================================================
// 2. Manual Brush & EraseBox Compositor
// ============================================================================

export function applyManualEditsToCanvas(baseCanvas, originalCanvas, strokes, eraseBoxes) {
  const out = document.createElement("canvas");
  out.width = baseCanvas.width;
  out.height = baseCanvas.height;
  const ctx = out.getContext("2d");
  ctx.drawImage(baseCanvas, 0, 0);

  const w = out.width;
  const h = out.height;
  const minDim = Math.min(w, h);

  // 1. Paint rectangular erase boxes white
  if (eraseBoxes && eraseBoxes.length > 0) {
    ctx.fillStyle = "#FFFFFF";
    for (const box of eraseBoxes) {
      const l = Math.min(box.left, box.right) * w;
      const t = Math.min(box.top, box.bottom) * h;
      const bw = Math.abs(box.right - box.left) * w;
      const bh = Math.abs(box.bottom - box.top) * h;
      if (bw > 0 && bh > 0) {
        ctx.fillRect(l, t, bw, bh);
      }
    }
  }

  // 2. Replay brush strokes (ERASE white or RESTORE pattern from originalCanvas)
  if (strokes && strokes.length > 0) {
    let restorePattern = null;
    for (const stroke of strokes) {
      if (!stroke.points || stroke.points.length === 0) continue;
      const radiusPx = Math.max(2, stroke.normalizedRadius * minDim);

      let paintStyle = "#FFFFFF";
      if (stroke.mode === "RESTORE") {
        if (!restorePattern) {
          let patternSrc = originalCanvas;
          if (originalCanvas.width !== w || originalCanvas.height !== h) {
            patternSrc = document.createElement("canvas");
            patternSrc.width = w;
            patternSrc.height = h;
            patternSrc.getContext("2d").drawImage(originalCanvas, 0, 0, w, h);
          }
          restorePattern = ctx.createPattern(patternSrc, "no-repeat");
        }
        paintStyle = restorePattern;
      }

      if (stroke.points.length === 1) {
        const pt = stroke.points[0];
        ctx.beginPath();
        ctx.fillStyle = paintStyle;
        ctx.arc(pt.x * w, pt.y * h, radiusPx, 0, Math.PI * 2);
        ctx.fill();
      } else {
        ctx.beginPath();
        ctx.strokeStyle = paintStyle;
        ctx.lineWidth = radiusPx * 2;
        ctx.lineCap = "round";
        ctx.lineJoin = "round";
        let prevX = stroke.points[0].x * w;
        let prevY = stroke.points[0].y * h;
        ctx.moveTo(prevX, prevY);
        for (let i = 1; i < stroke.points.length; i++) {
          const currX = stroke.points[i].x * w;
          const currY = stroke.points[i].y * h;
          ctx.quadraticCurveTo(prevX, prevY, (prevX + currX) / 2, (prevY + currY) / 2);
          prevX = currX;
          prevY = currY;
        }
        ctx.lineTo(prevX, prevY);
        ctx.stroke();
      }
    }
  }

  return out;
}

// ============================================================================
// 3. 4-Point Perspective Warp & Auto-Quad Detection
// ============================================================================

export function isFullQuad(quad, tol = 0.005) {
  return (
    quad.tl.x <= tol &&
    quad.tl.y <= tol &&
    quad.tr.x >= 1 - tol &&
    quad.tr.y <= tol &&
    quad.br.x >= 1 - tol &&
    quad.br.y >= 1 - tol &&
    quad.bl.x <= tol &&
    quad.bl.y >= 1 - tol
  );
}

function solveHomography(fromPts, toPts) {
  const a = Array.from({ length: 8 }, () => new Float64Array(8));
  const b = new Float64Array(8);

  for (let i = 0; i < 4; i++) {
    const x = fromPts[i * 2];
    const y = fromPts[i * 2 + 1];
    const u = toPts[i * 2];
    const v = toPts[i * 2 + 1];
    const r1 = i * 2;
    a[r1][0] = x;
    a[r1][1] = y;
    a[r1][2] = 1;
    a[r1][6] = -u * x;
    a[r1][7] = -u * y;
    b[r1] = u;

    const r2 = r1 + 1;
    a[r2][3] = x;
    a[r2][4] = y;
    a[r2][5] = 1;
    a[r2][6] = -v * x;
    a[r2][7] = -v * y;
    b[r2] = v;
  }

  for (let col = 0; col < 8; col++) {
    let pivotRow = col;
    let maxVal = Math.abs(a[col][col]);
    for (let row = col + 1; row < 8; row++) {
      const c = Math.abs(a[row][col]);
      if (c > maxVal) {
        maxVal = c;
        pivotRow = row;
      }
    }
    if (maxVal < 1e-10) return null;
    if (pivotRow !== col) {
      [a[col], a[pivotRow]] = [a[pivotRow], a[col]];
      const tmp = b[col];
      b[col] = b[pivotRow];
      b[pivotRow] = tmp;
    }
    const pivot = a[col][col];
    for (let row = col + 1; row < 8; row++) {
      const factor = a[row][col] / pivot;
      a[row][col] = 0;
      for (let c = col + 1; c < 8; c++) a[row][c] -= factor * a[col][c];
      b[row] -= factor * b[col];
    }
  }

  const h = new Float64Array(9);
  h[8] = 1;
  for (let row = 7; row >= 0; row--) {
    let sum = b[row];
    for (let c = row + 1; c < 8; c++) sum -= a[row][c] * h[c];
    h[row] = sum / a[row][row];
  }
  return h;
}

export function warpCanvasPerspective(sourceCanvas, quad, maxOutputEdge = 1600) {
  const srcW = sourceCanvas.width;
  const srcH = sourceCanvas.height;
  if (isFullQuad(quad)) {
    const copy = document.createElement("canvas");
    copy.width = srcW;
    copy.height = srcH;
    copy.getContext("2d").drawImage(sourceCanvas, 0, 0);
    return copy;
  }

  const tlX = quad.tl.x * (srcW - 1);
  const tlY = quad.tl.y * (srcH - 1);
  const trX = quad.tr.x * (srcW - 1);
  const trY = quad.tr.y * (srcH - 1);
  const brX = quad.br.x * (srcW - 1);
  const brY = quad.br.y * (srcH - 1);
  const blX = quad.bl.x * (srcW - 1);
  const blY = quad.bl.y * (srcH - 1);

  let outW = Math.max(16, Math.round(Math.max(Math.hypot(trX - tlX, trY - tlY), Math.hypot(brX - blX, brY - blY))));
  let outH = Math.max(16, Math.round(Math.max(Math.hypot(blX - tlX, blY - tlY), Math.hypot(brX - trX, brY - trY))));
  const maxDim = Math.max(outW, outH);
  if (maxDim > maxOutputEdge) {
    const sc = maxOutputEdge / maxDim;
    outW = Math.max(16, Math.round(outW * sc));
    outH = Math.max(16, Math.round(outH * sc));
  }

  const dstPts = [0, 0, outW - 1, 0, outW - 1, outH - 1, 0, outH - 1];
  const srcPts = [tlX, tlY, trX, trY, brX, brY, blX, blY];
  const H = solveHomography(dstPts, srcPts);
  if (!H) return sourceCanvas;

  const srcData = sourceCanvas.getContext("2d", { willReadFrequently: true }).getImageData(0, 0, srcW, srcH).data;
  const outCanvas = document.createElement("canvas");
  outCanvas.width = outW;
  outCanvas.height = outH;
  const outCtx = outCanvas.getContext("2d");
  const outImg = outCtx.createImageData(outW, outH);
  const out = outImg.data;

  const maxX = srcW - 1;
  const maxY = srcH - 1;
  let o = 0;
  for (let v = 0; v < outH; v++) {
    const rX = H[1] * v + H[2];
    const rY = H[4] * v + H[5];
    const rD = H[7] * v + 1;
    for (let u = 0; u < outW; u++) {
      const den = H[6] * u + rD;
      if (Math.abs(den) < 1e-9) {
        out[o] = 255;
        out[o + 1] = 255;
        out[o + 2] = 255;
        out[o + 3] = 255;
        o += 4;
        continue;
      }
      const sx = clamp((H[0] * u + rX) / den, 0, maxX);
      const sy = clamp((H[3] * u + rY) / den, 0, maxY);
      const x0 = Math.floor(sx);
      const y0 = Math.floor(sy);
      const x1 = Math.min(x0 + 1, maxX);
      const y1 = Math.min(y0 + 1, maxY);
      const fx = sx - x0;
      const fy = sy - y0;
      const w00 = (1 - fx) * (1 - fy);
      const w10 = fx * (1 - fy);
      const w01 = (1 - fx) * fy;
      const w11 = fx * fy;

      const p00 = (y0 * srcW + x0) << 2;
      const p10 = (y0 * srcW + x1) << 2;
      const p01 = (y1 * srcW + x0) << 2;
      const p11 = (y1 * srcW + x1) << 2;

      out[o] = Math.round(srcData[p00] * w00 + srcData[p10] * w10 + srcData[p01] * w01 + srcData[p11] * w11);
      out[o + 1] = Math.round(srcData[p00 + 1] * w00 + srcData[p10 + 1] * w10 + srcData[p01 + 1] * w01 + srcData[p11 + 1] * w11);
      out[o + 2] = Math.round(srcData[p00 + 2] * w00 + srcData[p10 + 2] * w10 + srcData[p01 + 2] * w01 + srcData[p11 + 2] * w11);
      out[o + 3] = 255;
      o += 4;
    }
  }
  outCtx.putImageData(outImg, 0, 0);
  return outCanvas;
}

export function detectDocumentQuad(sourceCanvas) {
  const defaultInset = {
    tl: { x: 0.06, y: 0.06 },
    tr: { x: 0.94, y: 0.06 },
    br: { x: 0.94, y: 0.94 },
    bl: { x: 0.06, y: 0.94 },
  };
  const w = sourceCanvas.width;
  const h = sourceCanvas.height;
  if (w < 16 || h < 16) return defaultInset;

  const step = Math.max(1, Math.floor(Math.max(w, h) / 160));
  const sw = Math.max(1, Math.floor(w / step));
  const sh = Math.max(1, Math.floor(h / step));
  const rgba = sourceCanvas.getContext("2d", { willReadFrequently: true }).getImageData(0, 0, w, h).data;

  const luma = new Float32Array(sw * sh);
  const sat = new Float32Array(sw * sh);
  let borderSum = 0;
  let borderCount = 0;
  let centerSum = 0;
  let centerCount = 0;

  for (let sy = 0; sy < sh; sy++) {
    const py = Math.min(sy * step, h - 1);
    for (let sx = 0; sx < sw; sx++) {
      const px = Math.min(sx * step, w - 1);
      const p = (py * w + px) << 2;
      const r = rgba[p];
      const g = rgba[p + 1];
      const b = rgba[p + 2];
      const maxC = Math.max(r, g, b);
      const minC = Math.min(r, g, b);
      const l = 0.299 * r + 0.587 * g + 0.114 * b;
      const idx = sy * sw + sx;
      luma[idx] = l;
      sat[idx] = maxC > 0 ? (maxC - minC) / maxC : 0;

      if (sx < sw / 12 || sx >= sw - sw / 12 || sy < sh / 12 || sy >= sh - sh / 12) {
        borderSum += l;
        borderCount++;
      }
      if (sx >= sw / 4 && sx <= (3 * sw) / 4 && sy >= sh / 4 && sy <= (3 * sh) / 4) {
        centerSum += l;
        centerCount++;
      }
    }
  }

  const borderAvg = borderCount > 0 ? borderSum / borderCount : 128;
  const centerAvg = centerCount > 0 ? centerSum / centerCount : 200;
  if (centerAvg - borderAvg < 18) return defaultInset;

  const threshold = borderAvg + (centerAvg - borderAvg) * 0.48;
  const mask = new Uint8Array(sw * sh);
  for (let i = 0; i < mask.length; i++) {
    mask[i] = luma[i] >= threshold && sat[i] < 0.35 ? 1 : 0;
  }

  const visited = new Uint8Array(sw * sh);
  const queue = new Int32Array(sw * sh);
  let best = [];

  for (let s = 0; s < mask.length; s++) {
    if (!mask[s] || visited[s]) continue;
    let head = 0;
    let tail = 0;
    queue[tail++] = s;
    visited[s] = 1;
    const comp = [];
    while (head < tail) {
      const curr = queue[head++];
      comp.push(curr);
      const cx = curr % sw;
      const cy = Math.floor(curr / sw);
      if (cx > 0 && mask[curr - 1] && !visited[curr - 1]) {
        visited[curr - 1] = 1;
        queue[tail++] = curr - 1;
      }
      if (cx + 1 < sw && mask[curr + 1] && !visited[curr + 1]) {
        visited[curr + 1] = 1;
        queue[tail++] = curr + 1;
      }
      if (cy > 0 && mask[curr - sw] && !visited[curr - sw]) {
        visited[curr - sw] = 1;
        queue[tail++] = curr - sw;
      }
      if (cy + 1 < sh && mask[curr + sw] && !visited[curr + sw]) {
        visited[curr + sw] = 1;
        queue[tail++] = curr + sw;
      }
    }
    if (comp.length > best.length) best = comp;
  }

  const areaRatio = best.length / (sw * sh);
  if (areaRatio < 0.14 || areaRatio > 0.96) return defaultInset;

  let minSum = 1e9;
  let maxSum = -1e9;
  let minDiff = 1e9;
  let maxDiff = -1e9;
  let tl = best[0];
  let tr = best[0];
  let br = best[0];
  let bl = best[0];

  for (const idx of best) {
    const x = idx % sw;
    const y = Math.floor(idx / sw);
    if (x + y < minSum) {
      minSum = x + y;
      tl = idx;
    }
    if (x + y > maxSum) {
      maxSum = x + y;
      br = idx;
    }
    if (x - y > maxDiff) {
      maxDiff = x - y;
      tr = idx;
    }
    if (x - y < minDiff) {
      minDiff = x - y;
      bl = idx;
    }
  }

  const toN = (idx) => ({
    x: clamp((idx % sw) / Math.max(1, sw - 1), 0, 1),
    y: clamp(Math.floor(idx / sw) / Math.max(1, sh - 1), 0, 1),
  });
  return { tl: toN(tl), tr: toN(tr), br: toN(br), bl: toN(bl) };
}

// ============================================================================
// 4. Offline Auto-Erase Region Detector (Color/Pencil + Geometric Black-Ink)
// ============================================================================

function mergeNearbyBoxes(boxes, gapX, gapY) {
  const cur = boxes.map((b) => ({ ...b }));
  let changed = true;
  while (changed) {
    changed = false;
    outer: for (let i = 0; i < cur.length; i++) {
      const a = cur[i];
      for (let j = i + 1; j < cur.length; j++) {
        const b = cur[j];
        if (a.left - gapX <= b.right && a.right + gapX >= b.left && a.top - gapY <= b.bottom && a.bottom + gapY >= b.top) {
          a.left = Math.min(a.left, b.left);
          a.top = Math.min(a.top, b.top);
          a.right = Math.max(a.right, b.right);
          a.bottom = Math.max(a.bottom, b.bottom);
          cur.splice(j, 1);
          changed = true;
          break outer;
        }
      }
    }
  }
  return cur;
}

function dilateMask(mask, w, h, radius) {
  const temp = new Uint8Array(w * h);
  for (let y = 0; y < h; y++) {
    const row = y * w;
    for (let x = 0; x < w; x++) {
      if (!mask[row + x]) continue;
      for (let nx = Math.max(0, x - radius); nx <= Math.min(w - 1, x + radius); nx++) temp[row + nx] = 1;
    }
  }
  const out = new Uint8Array(w * h);
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      if (!temp[y * w + x]) continue;
      for (let ny = Math.max(0, y - radius); ny <= Math.min(h - 1, y + radius); ny++) out[ny * w + x] = 1;
    }
  }
  return out;
}

function extractColorPencilBoxes(mask, sw, sh) {
  const total = sw * sh;
  const clustered = dilateMask(mask, sw, sh, Math.max(2, Math.floor(Math.min(sw, sh) / 70)));
  const visited = new Uint8Array(total);
  const queue = new Int32Array(total);
  const raw = [];
  const minPix = Math.max(8, Math.floor(total / 3600));

  for (let s = 0; s < total; s++) {
    if (!clustered[s] || visited[s]) continue;
    let head = 0;
    let tail = 0;
    queue[tail++] = s;
    visited[s] = 1;
    let minX = sw,
      maxX = 0,
      minY = sh,
      maxY = 0,
      hits = 0;
    while (head < tail) {
      const c = queue[head++];
      const cx = c % sw;
      const cy = Math.floor(c / sw);
      if (mask[c]) hits++;
      if (cx < minX) minX = cx;
      if (cx > maxX) maxX = cx;
      if (cy < minY) minY = cy;
      if (cy > maxY) maxY = cy;
      if (cx > 0 && clustered[c - 1] && !visited[c - 1]) {
        visited[c - 1] = 1;
        queue[tail++] = c - 1;
      }
      if (cx + 1 < sw && clustered[c + 1] && !visited[c + 1]) {
        visited[c + 1] = 1;
        queue[tail++] = c + 1;
      }
      if (cy > 0 && clustered[c - sw] && !visited[c - sw]) {
        visited[c - sw] = 1;
        queue[tail++] = c - sw;
      }
      if (cy + 1 < sh && clustered[c + sw] && !visited[c + sw]) {
        visited[c + sw] = 1;
        queue[tail++] = c + sw;
      }
    }
    if (hits < minPix) continue;
    const nl = minX / sw;
    const nr = (maxX + 1) / sw;
    const nt = minY / sh;
    const nb = (maxY + 1) / sh;
    if ((nr - nl) * (nb - nt) > 0.65) continue;
    raw.push({ left: nl, top: nt, right: nr, bottom: nb });
  }
  const merged = mergeNearbyBoxes(raw, 0.022, 0.014);
  return merged.map((b) => ({
    id: `box_${Math.random().toString(36).slice(2, 10)}`,
    left: clamp(b.left - 0.006, 0, 1),
    top: clamp(b.top - 0.006, 0, 1),
    right: clamp(b.right + 0.006, 0, 1),
    bottom: clamp(b.bottom + 0.006, 0, 1),
    source: "AUTO_COLOR_PENCIL",
  }));
}

function detectBlackHandwritingBoxes(darkMask, sw, sh, sensitivity) {
  const total = sw * sh;
  // Strip straight ruling lines
  const lines = new Uint8Array(total);
  const minHRun = Math.max(20, Math.floor(sw * 0.085));
  const minVRun = Math.max(20, Math.floor(sh * 0.085));

  for (let y = 0; y < sh; y++) {
    const row = y * sw;
    let x = 0;
    while (x < sw) {
      if (!darkMask[row + x]) {
        x++;
        continue;
      }
      const st = x;
      while (x < sw && darkMask[row + x]) x++;
      if (x - st >= minHRun) {
        for (let k = st; k < x; k++) lines[row + k] = 1;
      }
    }
  }
  for (let x = 0; x < sw; x++) {
    let y = 0;
    while (y < sh) {
      if (!darkMask[y * sw + x]) {
        y++;
        continue;
      }
      const st = y;
      while (y < sh && darkMask[y * sw + x]) y++;
      if (y - st >= minVRun) {
        for (let k = st; k < y; k++) lines[k * sw + x] = 1;
      }
    }
  }

  const cleanDark = new Uint8Array(total);
  for (let i = 0; i < total; i++) cleanDark[i] = darkMask[i] && !lines[i] ? 1 : 0;

  // 8-connected components
  const visited = new Uint8Array(total);
  const queue = new Int32Array(total);
  const comps = [];

  for (let s = 0; s < total; s++) {
    if (!cleanDark[s] || visited[s]) continue;
    let head = 0;
    let tail = 0;
    queue[tail++] = s;
    visited[s] = 1;
    let minX = sw,
      maxX = 0,
      minY = sh,
      maxY = 0,
      area = 0,
      perim = 0;

    while (head < tail) {
      const c = queue[head++];
      const cx = c % sw;
      const cy = Math.floor(c / sw);
      area++;
      if (cx < minX) minX = cx;
      if (cx > maxX) maxX = cx;
      if (cy < minY) minY = cy;
      if (cy > maxY) maxY = cy;

      if (
        cx === 0 ||
        !cleanDark[c - 1] ||
        cx + 1 === sw ||
        !cleanDark[c + 1] ||
        cy === 0 ||
        !cleanDark[c - sw] ||
        cy + 1 === sh ||
        !cleanDark[c + sw]
      ) {
        perim++;
      }

      for (let dy = -1; dy <= 1; dy++) {
        const ny = cy + dy;
        if (ny < 0 || ny >= sh) continue;
        for (let dx = -1; dx <= 1; dx++) {
          if (dx === 0 && dy === 0) continue;
          const nx = cx + dx;
          if (nx < 0 || nx >= sw) continue;
          const ni = ny * sw + nx;
          if (cleanDark[ni] && !visited[ni]) {
            visited[ni] = 1;
            queue[tail++] = ni;
          }
        }
      }
    }

    if (area >= 4 && (maxX > minX || maxY > minY)) {
      const w = maxX - minX + 1;
      const h = maxY - minY + 1;
      comps.push({
        minX,
        maxX,
        minY,
        maxY,
        w,
        h,
        cx: (minX + maxX) * 0.5,
        cy: (minY + maxY) * 0.5,
        area,
        fillRatio: area / Math.max(1, w * h),
        elongation: (perim * perim) / Math.max(1, area),
      });
    }
  }

  if (comps.length === 0) return [];

  // Detect horizontal printed text lines
  const minGlyphH = Math.max(4, Math.floor(sh * 0.008));
  const maxGlyphH = Math.max(14, Math.floor(sh * 0.055));
  const cand = comps
    .map((c, idx) => ({ c, idx }))
    .filter(({ c }) => c.h >= minGlyphH && c.h <= maxGlyphH && c.w <= c.h * 3.5 && c.fillRatio >= 0.16)
    .sort((a, b) => a.c.cy - b.c.cy);

  const rows = [];
  for (const item of cand) {
    const lastRow = rows[rows.length - 1];
    if (lastRow) {
      const ref = lastRow[lastRow.length - 1].c;
      if (Math.abs(item.c.cy - ref.cy) <= (ref.h + item.c.h) * 0.3) {
        lastRow.push(item);
        continue;
      }
    }
    rows.push([item]);
  }

  const bands = [];
  const confirmedPrint = new Set();
  const printHeights = [];

  for (const row of rows) {
    if (row.length < 4) continue;
    const hs = row.map((r) => r.c.h).sort((a, b) => a - b);
    const medH = hs[Math.floor(hs.length / 2)];
    const consistent = row.filter((r) => r.c.h >= medH * 0.65 && r.c.h <= medH * 1.38);
    if (consistent.length < 4) continue;

    const meanCy = consistent.reduce((s, r) => s + r.c.cy, 0) / consistent.length;
    const stdCy = Math.sqrt(consistent.reduce((s, r) => s + (r.c.cy - meanCy) ** 2, 0) / consistent.length);
    const spanX = Math.max(...consistent.map((r) => r.c.maxX)) - Math.min(...consistent.map((r) => r.c.minX));
    if (stdCy <= medH * 0.36 && spanX >= Math.max(medH * 3, sw * 0.08)) {
      bands.push({
        minY: Math.min(...consistent.map((r) => r.c.minY)),
        maxY: Math.max(...consistent.map((r) => r.c.maxY)),
        medH,
      });
      for (const r of consistent) {
        confirmedPrint.add(r.idx);
        printHeights.push(r.c.h);
      }
    }
  }

  printHeights.sort((a, b) => a - b);
  const medianPrintH =
    printHeights.length > 0 ? printHeights[Math.floor(printHeights.length / 2)] : clamp(sh * 0.024, 6, 24);

  const scores = new Float32Array(comps.length);
  const protectedFlag = new Uint8Array(comps.length);

  for (let i = 0; i < comps.length; i++) {
    const c = comps[i];
    const hRatio = c.h / Math.max(4, medianPrintH);
    const wRatio = c.w / Math.max(4, medianPrintH);
    const inBand = bands.some((b) => c.cy >= b.minY - b.medH * 0.25 && c.cy <= b.maxY + b.medH * 0.25);

    if (confirmedPrint.has(i) && hRatio >= 0.45 && hRatio <= 1.45 && wRatio <= 3.6 && c.fillRatio >= 0.16 && c.elongation < 48) {
      protectedFlag[i] = 1;
      continue;
    }
    if (inBand && c.h <= medianPrintH * 1.15 && c.w <= medianPrintH * 1.3 && c.area < medianPrintH * medianPrintH * 0.35) {
      protectedFlag[i] = 1;
      continue;
    }
    if (c.w > sw * 0.4 && c.h > sh * 0.22) continue;

    let score = 0;
    if (hRatio >= 1.55 && c.fillRatio <= 0.42 && c.w <= sw * 0.35 && c.h <= sh * 0.28) {
      score += 0.56;
      if (c.fillRatio <= 0.26) score += 0.18;
      if (c.elongation >= 30) score += 0.16;
    }
    if (!inBand && c.area >= Math.max(8, Math.floor(medianPrintH * 0.65))) {
      score += 0.46;
      if (hRatio > 1.3 || hRatio < 0.72 || c.fillRatio < 0.3) score += 0.22;
      if (c.cx < sw * 0.1 || c.cx > sw * 0.88 || c.cy < sh * 0.11) score += 0.18;
    }
    if (c.elongation >= 36 && c.fillRatio <= 0.26 && Math.max(c.w, c.h) >= medianPrintH * 1.25) {
      score += 0.42;
    }
    scores[i] = score;
  }

  const threshold = 0.8 - clamp(sensitivity, 0, 1) * 0.36;
  const boosted = new Float32Array(scores);
  for (let i = 0; i < comps.length; i++) {
    if (protectedFlag[i] || scores[i] >= threshold || scores[i] < 0.28) continue;
    const a = comps[i];
    const hasNeighbor = comps.some((b, j) => {
      if (j === i || scores[j] < threshold) return false;
      const dx = Math.max(0, a.minX - b.maxX, b.minX - a.maxX);
      const dy = Math.abs(a.cy - b.cy);
      return dx <= medianPrintH * 2.8 && dy <= medianPrintH * 1.2;
    });
    if (hasNeighbor) boosted[i] += 0.28;
  }

  const raw = [];
  for (let i = 0; i < comps.length; i++) {
    if (boosted[i] < threshold) continue;
    const c = comps[i];
    const nl = c.minX / sw;
    const nr = (c.maxX + 1) / sw;
    const nt = c.minY / sh;
    const nb = (c.maxY + 1) / sh;
    if ((nr - nl) * (nb - nt) > 0.45) continue;
    raw.push({ left: nl, top: nt, right: nr, bottom: nb });
  }
  const merged = mergeNearbyBoxes(raw, 0.025, 0.016);
  return merged.map((b) => ({
    id: `box_${Math.random().toString(36).slice(2, 10)}`,
    left: clamp(b.left - 0.006, 0, 1),
    top: clamp(b.top - 0.006, 0, 1),
    right: clamp(b.right + 0.006, 0, 1),
    bottom: clamp(b.bottom + 0.006, 0, 1),
    source: "AUTO_BLACK_HANDWRITING",
  }));
}

function overlapRatio(a, b) {
  const l = Math.max(a.left, b.left);
  const t = Math.max(a.top, b.top);
  const r = Math.min(a.right, b.right);
  const bt = Math.min(a.bottom, b.bottom);
  if (r <= l || bt <= t) return 0;
  const inter = (r - l) * (bt - t);
  const minA = Math.max(1e-6, Math.min((a.right - a.left) * (a.bottom - a.top), (b.right - b.left) * (b.bottom - b.top)));
  return inter / minA;
}

export function detectEraseRegions(sourceCanvas, options) {
  const { includeColorAndPencil = true, includeBlackHandwriting = true, sensitivity = 0.55 } = options || {};
  if (!includeColorAndPencil && !includeBlackHandwriting) return [];

  const w = sourceCanvas.width;
  const h = sourceCanvas.height;
  const step = Math.max(1, Math.floor(Math.max(w, h) / 640));
  const sw = Math.max(1, Math.floor(w / step));
  const sh = Math.max(1, Math.floor(h / step));
  const total = sw * sh;

  // Draw downsampled canvas for fast pixel analysis
  const tmp = document.createElement("canvas");
  tmp.width = sw;
  tmp.height = sh;
  tmp.getContext("2d").drawImage(sourceCanvas, 0, 0, sw, sh);
  const rgba = tmp.getContext("2d", { willReadFrequently: true }).getImageData(0, 0, sw, sh).data;

  const bg = estimateLocalBackground(rgba, sw, sh);
  const luma = new Float32Array(total);
  const colorMask = new Uint8Array(total);
  const darkMask = new Uint8Array(total);
  const pencilMask = new Uint8Array(total);

  let idx = 0;
  for (let y = 0; y < sh; y++) {
    for (let x = 0; x < sw; x++) {
      const p = idx << 2;
      const nr = clamp((rgba[p] * 255) / sampleBg(bg, bg.r, x, y), 0, 255);
      const ng = clamp((rgba[p + 1] * 255) / sampleBg(bg, bg.g, x, y), 0, 255);
      const nb = clamp((rgba[p + 2] * 255) / sampleBg(bg, bg.b, x, y), 0, 255);
      const maxC = Math.max(nr, ng, nb);
      const minC = Math.min(nr, ng, nb);
      const chroma = maxC - minC;
      const sat = maxC > 1 ? chroma / maxC : 0;
      const l = (0.299 * nr + 0.587 * ng + 0.114 * nb) / 255;
      luma[idx] = l;
      if (chroma >= 26 && sat >= 0.16 && l < 0.95) colorMask[idx] = 1;
      else if (l < 0.48) darkMask[idx] = 1;
      idx++;
    }
  }

  if (includeColorAndPencil) {
    for (let y = 1; y < sh - 1; y++) {
      const row = y * sw;
      for (let x = 1; x < sw - 1; x++) {
        const i = row + x;
        if (colorMask[i] || darkMask[i]) continue;
        if (luma[i] >= 0.48 && luma[i] <= 0.82) {
          const touchDark =
            darkMask[i - 1] ||
            darkMask[i + 1] ||
            darkMask[i - sw] ||
            darkMask[i + sw] ||
            darkMask[i - sw - 1] ||
            darkMask[i - sw + 1] ||
            darkMask[i + sw - 1] ||
            darkMask[i + sw + 1];
          if (!touchDark) pencilMask[i] = 1;
        }
      }
    }
  }

  const results = [];
  let colorBoxes = [];
  if (includeColorAndPencil) {
    const combined = new Uint8Array(total);
    for (let i = 0; i < total; i++) combined[i] = colorMask[i] || pencilMask[i] ? 1 : 0;
    colorBoxes = extractColorPencilBoxes(combined, sw, sh);
    results.push(...colorBoxes);
  }

  if (includeBlackHandwriting) {
    const blackBoxes = detectBlackHandwritingBoxes(darkMask, sw, sh, sensitivity);
    for (const b of blackBoxes) {
      if (!colorBoxes.some((cb) => overlapRatio(b, cb) > 0.55)) {
        results.push(b);
      }
    }
  }

  return results
    .sort((a, b) => (b.right - b.left) * (b.bottom - b.top) - (a.right - a.left) * (a.bottom - a.top))
    .slice(0, 36)
    .sort((a, b) => Math.floor(a.top * 20) - Math.floor(b.top * 20) || a.left - b.left);
}

// ============================================================================
// 5. Gemini AI Cloud Handwriting Removal
// ============================================================================

export async function runGeminiCleaner(sourceCanvas, { apiKey, modelName, prompt, settings }) {
  const key = (apiKey || "").trim();
  if (!key) throw new Error("請先輸入 Gemini API Key");
  const model = (modelName || "gemini-2.5-flash-image").trim().replace(/^models\//, "");

  // Scale down to <=1600px JPEG for fast upload
  const maxDim = Math.max(sourceCanvas.width, sourceCanvas.height);
  let uploadCanvas = sourceCanvas;
  if (maxDim > 1600) {
    const sc = 1600 / maxDim;
    uploadCanvas = document.createElement("canvas");
    uploadCanvas.width = Math.round(sourceCanvas.width * sc);
    uploadCanvas.height = Math.round(sourceCanvas.height * sc);
    uploadCanvas.getContext("2d").drawImage(sourceCanvas, 0, 0, uploadCanvas.width, uploadCanvas.height);
  }

  const dataUrl = uploadCanvas.toDataURL("image/jpeg", 0.92);
  const base64 = dataUrl.split(",")[1];

  let effectivePrompt = (prompt || DEFAULT_GEMINI_PROMPT).trim();
  if (settings?.blackAndWhiteOutput) {
    effectivePrompt += "\nRender the final restored exam sheet in crisp black-and-white grayscale on a pure white background.";
  }

  const res = await fetch(
    `https://generativelanguage.googleapis.com/v1beta/models/${encodeURIComponent(model)}:generateContent`,
    {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "x-goog-api-key": key,
      },
      body: JSON.stringify({
        contents: [
          {
            role: "user",
            parts: [
              { text: effectivePrompt },
              { inlineData: { mimeType: "image/jpeg", data: base64 } },
            ],
          },
        ],
        generationConfig: {
          responseModalities: ["IMAGE", "TEXT"],
        },
      }),
    }
  );

  const json = await res.json().catch(() => ({}));
  if (!res.ok) {
    const msg = json?.error?.message || `HTTP ${res.status}`;
    throw new Error(`Gemini 服務錯誤：${msg}`);
  }

  const parts = json?.candidates?.[0]?.content?.parts || [];
  for (const part of parts) {
    if (part.thought) continue;
    const inline = part.inlineData || part.inline_data;
    if (inline?.data) {
      const mime = inline.mimeType || inline.mime_type || "image/png";
      return await loadImageUrlToCanvas(`data:${mime};base64,${inline.data}`);
    }
  }
  throw new Error("Gemini 未回傳編輯後的圖片，請確認所選模型支援圖片輸出");
}

export function loadImageUrlToCanvas(url) {
  return new Promise((resolve, reject) => {
    const img = new Image();
    img.onload = () => {
      const c = document.createElement("canvas");
      c.width = img.naturalWidth || img.width;
      c.height = img.naturalHeight || img.height;
      c.getContext("2d").drawImage(img, 0, 0);
      resolve(c);
    };
    img.onerror = () => reject(new Error("圖片解碼失敗"));
    img.src = url;
  });
}
