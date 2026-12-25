package com.tendchen.cleantestpicture.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.tendchen.cleantestpicture.processing.NormalizedPoint
import com.tendchen.cleantestpicture.processing.PerspectiveQuad
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Interactive 4-corner perspective crop & deskew editor with live 3x3 alignment grid
 * and a corner magnifying loupe while dragging.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PerspectiveCropScreen(
    sourceBitmap: Bitmap,
    initialQuad: PerspectiveQuad,
    onAutoDetect: () -> PerspectiveQuad,
    onCancel: () -> Unit,
    onApply: (PerspectiveQuad) -> Unit,
    modifier: Modifier = Modifier
) {
    var quad by remember(sourceBitmap, initialQuad) { mutableStateOf(initialQuad) }
    var activeCornerIndex by remember { mutableIntStateOf(-1) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    val imageBitmap = remember(sourceBitmap) { sourceBitmap.asImageBitmap() }
    val density = LocalDensity.current
    val hitRadiusPx = with(density) { 46.dp.toPx() }
    val handleRadiusPx = with(density) { 12.dp.toPx() }

    val currentQuad by rememberUpdatedState(quad)

    fun computeImageRect(viewSize: IntSize): Rect {
        if (viewSize.width <= 0 || viewSize.height <= 0) return Rect.Zero
        val pad = with(density) { 24.dp.toPx() }
        val availW = (viewSize.width - pad * 2f).coerceAtLeast(1f)
        val availH = (viewSize.height - pad * 2f).coerceAtLeast(1f)
        val iw = sourceBitmap.width.toFloat().coerceAtLeast(1f)
        val ih = sourceBitmap.height.toFloat().coerceAtLeast(1f)
        val scale = min(availW / iw, availH / ih)
        val drawnW = iw * scale
        val drawnH = ih * scale
        val left = (viewSize.width - drawnW) / 2f
        val top = (viewSize.height - drawnH) / 2f
        return Rect(left, top, left + drawnW, top + drawnH)
    }

    fun toScreenOffset(pt: NormalizedPoint, rect: Rect): Offset =
        Offset(rect.left + pt.x * rect.width, rect.top + pt.y * rect.height)

    fun toNormalized(pos: Offset, rect: Rect): NormalizedPoint {
        if (rect.width <= 0f || rect.height <= 0f) return NormalizedPoint(0f, 0f)
        return NormalizedPoint(
            x = ((pos.x - rect.left) / rect.width).coerceIn(0f, 1f),
            y = ((pos.y - rect.top) / rect.height).coerceIn(0f, 1f)
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface)
    ) {
        TopAppBar(
            title = {
                Text(
                    text = "透視裁切與拉平校正",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            },
            navigationIcon = {
                IconButton(onClick = onCancel) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "取消"
                    )
                }
            }
        )

        // Interactive 4-point quad area
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color(0xFF141619))
                .onSizeChanged { containerSize = it }
                .pointerInput(sourceBitmap) {
                    detectDragGestures(
                        onDragStart = { startOffset ->
                            val rect = computeImageRect(containerSize)
                            val corners = currentQuad.asList().map { toScreenOffset(it, rect) }
                            var bestIdx = -1
                            var bestDist = hitRadiusPx
                            corners.forEachIndexed { idx, corner ->
                                val d = hypot(
                                    (startOffset.x - corner.x).toDouble(),
                                    (startOffset.y - corner.y).toDouble()
                                ).toFloat()
                                if (d < bestDist) {
                                    bestDist = d
                                    bestIdx = idx
                                }
                            }
                            activeCornerIndex = bestIdx
                        },
                        onDrag = { change, _ ->
                            if (activeCornerIndex in 0..3) {
                                change.consume()
                                val rect = computeImageRect(containerSize)
                                val newNorm = toNormalized(change.position, rect)
                                quad = currentQuad.withCorner(activeCornerIndex, newNorm)
                            }
                        },
                        onDragEnd = { activeCornerIndex = -1 },
                        onDragCancel = { activeCornerIndex = -1 }
                    )
                }
        ) {
            val imageRect = computeImageRect(containerSize)

            // Display uncropped original image aligned to imageRect
            if (imageRect != Rect.Zero) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        bitmap = imageBitmap,
                        contentDescription = "原始考卷",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            // Quadrilateral overlay, dark outer scrim, 3x3 alignment grid, and corner handles
            val primaryColor = MaterialTheme.colorScheme.primary
            Canvas(modifier = Modifier.fillMaxSize()) {
                val rect = computeImageRect(containerSize)
                if (rect == Rect.Zero) return@Canvas

                val tl = toScreenOffset(quad.topLeft, rect)
                val tr = toScreenOffset(quad.topRight, rect)
                val br = toScreenOffset(quad.bottomRight, rect)
                val bl = toScreenOffset(quad.bottomLeft, rect)

                // Dark scrim outside the quad
                val scrimPath = Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(Rect(0f, 0f, size.width, size.height))
                    moveTo(tl.x, tl.y)
                    lineTo(tr.x, tr.y)
                    lineTo(br.x, br.y)
                    lineTo(bl.x, bl.y)
                    close()
                }
                drawPath(path = scrimPath, color = Color.Black.copy(alpha = 0.55f))

                // Perspective 3x3 guide grid inside the quad
                for (i in 1..2) {
                    val t = i / 3f
                    val topPt = lerpOffset(tl, tr, t)
                    val bottomPt = lerpOffset(bl, br, t)
                    drawLine(
                        color = Color.White.copy(alpha = 0.45f),
                        start = topPt,
                        end = bottomPt,
                        strokeWidth = 1.5f
                    )
                    val leftPt = lerpOffset(tl, bl, t)
                    val rightPt = lerpOffset(tr, br, t)
                    drawLine(
                        color = Color.White.copy(alpha = 0.45f),
                        start = leftPt,
                        end = rightPt,
                        strokeWidth = 1.5f
                    )
                }

                // Quad outline
                val outlinePath = Path().apply {
                    moveTo(tl.x, tl.y)
                    lineTo(tr.x, tr.y)
                    lineTo(br.x, br.y)
                    lineTo(bl.x, bl.y)
                    close()
                }
                drawPath(
                    path = outlinePath,
                    color = primaryColor,
                    style = Stroke(width = 3.dp.toPx())
                )

                // Corner handles
                listOf(tl, tr, br, bl).forEachIndexed { index, pt ->
                    val isSelected = index == activeCornerIndex
                    val r = if (isSelected) handleRadiusPx * 1.25f else handleRadiusPx
                    drawCircle(
                        color = if (isSelected) primaryColor else Color.White,
                        radius = r,
                        center = pt
                    )
                    drawCircle(
                        color = primaryColor,
                        radius = r,
                        center = pt,
                        style = Stroke(width = 3.dp.toPx())
                    )
                    drawCircle(
                        color = if (isSelected) Color.White else primaryColor,
                        radius = 3.dp.toPx(),
                        center = pt
                    )
                }
            }

            // Magnifying loupe while dragging a corner for pixel-accurate alignment
            if (activeCornerIndex in 0..3) {
                val activePt = quad.asList()[activeCornerIndex]
                val loupeAlignment = if (activePt.x < 0.5f) Alignment.TopEnd else Alignment.TopStart
                CornerMagnifierLoupe(
                    imageBitmap = imageBitmap,
                    normalizedTarget = activePt,
                    modifier = Modifier
                        .align(loupeAlignment)
                        .padding(16.dp)
                )
            }
        }

        // Bottom controls
        Surface(
            tonalElevation = 4.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "拖曳四個圓點對齊考卷四角，系統會自動拉平傾斜與梯形變形。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { quad = onAutoDetect() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoFixHigh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("自動偵測")
                    }
                    OutlinedButton(
                        onClick = { quad = PerspectiveQuad.FULL },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CropFree,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("重置全圖")
                    }
                }

                Button(
                    onClick = { onApply(quad) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("套用透視校正")
                }
            }
        }
    }
}

@Composable
private fun CornerMagnifierLoupe(
    imageBitmap: androidx.compose.ui.graphics.ImageBitmap,
    normalizedTarget: NormalizedPoint,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = CircleShape,
        shadowElevation = 6.dp,
        color = Color.Black,
        modifier = modifier
            .size(104.dp)
            .clip(CircleShape)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val iw = imageBitmap.width
            val ih = imageBitmap.height
            val cx = (normalizedTarget.x * iw).roundToInt()
            val cy = (normalizedTarget.y * ih).roundToInt()
            val cropSpan = (min(iw, ih) * 0.16f).roundToInt().coerceAtLeast(32)
            val half = cropSpan / 2

            val srcLeft = (cx - half).coerceIn(0, (iw - cropSpan).coerceAtLeast(0))
            val srcTop = (cy - half).coerceIn(0, (ih - cropSpan).coerceAtLeast(0))
            val srcW = min(cropSpan, iw - srcLeft).coerceAtLeast(1)
            val srcH = min(cropSpan, ih - srcTop).coerceAtLeast(1)

            drawImage(
                image = imageBitmap,
                srcOffset = IntOffset(srcLeft, srcTop),
                srcSize = IntSize(srcW, srcH),
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
            )

            // Crosshair at the exact normalized target inside the loupe
            val relX = ((cx - srcLeft).toFloat() / srcW.toFloat()).coerceIn(0f, 1f) * size.width
            val relY = ((cy - srcTop).toFloat() / srcH.toFloat()).coerceIn(0f, 1f) * size.height
            val crossHalf = 14f
            drawLine(
                color = Color(0xFFE53935),
                start = Offset(relX - crossHalf, relY),
                end = Offset(relX + crossHalf, relY),
                strokeWidth = 2.5f
            )
            drawLine(
                color = Color(0xFFE53935),
                start = Offset(relX, relY - crossHalf),
                end = Offset(relX, relY + crossHalf),
                strokeWidth = 2.5f
            )
            drawCircle(
                color = Color.White,
                radius = size.minDimension / 2f - 2f,
                style = Stroke(width = 4f)
            )
        }
    }
}

private fun lerpOffset(a: Offset, b: Offset, t: Float): Offset =
    Offset(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
