package com.tendchen.cleantestpicture.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.tendchen.cleantestpicture.processing.BrushMode
import com.tendchen.cleantestpicture.processing.BrushStroke
import com.tendchen.cleantestpicture.processing.EraseBox
import com.tendchen.cleantestpicture.processing.EraseBoxSource
import com.tendchen.cleantestpicture.processing.NormalizedPoint
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.min

private sealed class BoxGestureAction {
    data class Create(val startNorm: NormalizedPoint) : BoxGestureAction()
    data class Move(
        val originalBox: EraseBox,
        val startNorm: NormalizedPoint
    ) : BoxGestureAction()

    data class ResizeCorner(
        val originalBox: EraseBox,
        val cornerIndex: Int // 0=TL, 1=TR, 2=BR, 3=BL
    ) : BoxGestureAction()
}

/**
 * Interactive exam viewport supporting:
 * - Pinch-to-zoom & pan in every mode (2 fingers always zoom/pan smoothly).
 * - Single-finger erase/restore brush drawing with a live scaled brush-size cursor ring
 *   at the exact finger position (plus center preview when dragging the size slider).
 * - Interactive rectangular erase boxes ([BrushMode.BOX_ERASE]): drag to draw new boxes,
 *   tap to select, drag inside to move, drag corner handles to resize, or tap the delete badge.
 */
@Composable
fun ExamCanvas(
    pageId: String,
    bitmap: Bitmap,
    brushMode: BrushMode,
    normalizedBrushRadius: Float,
    showBrushSizePreview: Boolean,
    isShowingOriginal: Boolean,
    eraseBoxes: List<EraseBox>,
    selectedBoxId: String?,
    onCommitStroke: (BrushStroke) -> Unit,
    onSelectBox: (String?) -> Unit,
    onAddBox: (EraseBox) -> Unit,
    onUpdateBox: (EraseBox) -> Unit,
    onDeleteBox: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }

    val activeStrokePoints = remember { mutableStateListOf<NormalizedPoint>() }
    var activeFingerScreenPos by remember { mutableStateOf<Offset?>(null) }
    var activeDraftBox by remember { mutableStateOf<EraseBox?>(null) }

    // Reset viewport state when switching pages or after perspective warp
    LaunchedEffect(pageId) {
        zoom = 1f
        panOffset = Offset.Zero
        activeStrokePoints.clear()
        activeFingerScreenPos = null
        activeDraftBox = null
    }

    val density = LocalDensity.current
    val cornerHitRadiusPx = with(density) { 28.dp.toPx() }
    val deleteHitRadiusPx = with(density) { 24.dp.toPx() }
    val deleteBadgeOffsetPx = with(density) { 18.dp.toPx() }

    val currentBrushMode by rememberUpdatedState(brushMode)
    val currentBrushRadius by rememberUpdatedState(normalizedBrushRadius)
    val currentShowingOriginal by rememberUpdatedState(isShowingOriginal)
    val currentBoxes by rememberUpdatedState(eraseBoxes)
    val currentSelectedBoxId by rememberUpdatedState(selectedBoxId)
    val currentOnCommitStroke by rememberUpdatedState(onCommitStroke)
    val currentOnSelectBox by rememberUpdatedState(onSelectBox)
    val currentOnAddBox by rememberUpdatedState(onAddBox)
    val currentOnUpdateBox by rememberUpdatedState(onUpdateBox)
    val currentOnDeleteBox by rememberUpdatedState(onDeleteBox)
    val currentImgWidth by rememberUpdatedState(bitmap.width.coerceAtLeast(1))
    val currentImgHeight by rememberUpdatedState(bitmap.height.coerceAtLeast(1))

    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }

    fun clampPan(rawPan: Offset, currentZoom: Float, viewSize: IntSize): Offset {
        if (currentZoom <= 1f || viewSize.width == 0 || viewSize.height == 0) return Offset.Zero
        val maxX = (viewSize.width * (currentZoom - 1f)) / 2f
        val maxY = (viewSize.height * (currentZoom - 1f)) / 2f
        return Offset(
            x = rawPan.x.coerceIn(-maxX, maxX),
            y = rawPan.y.coerceIn(-maxY, maxY)
        )
    }

    fun computeBaseMetrics(): FloatArray? {
        val vw = containerSize.width.toFloat()
        val vh = containerSize.height.toFloat()
        if (vw <= 0f || vh <= 0f) return null
        val iw = currentImgWidth.toFloat()
        val ih = currentImgHeight.toFloat()
        val baseScale = min(vw / iw, vh / ih)
        val baseW = iw * baseScale
        val baseH = ih * baseScale
        val baseLeft = (vw - baseW) / 2f
        val baseTop = (vh - baseH) / 2f
        return floatArrayOf(vw, vh, baseLeft, baseTop, baseW, baseH)
    }

    fun viewportToNormalized(pos: Offset, clampToBounds: Boolean = false): NormalizedPoint? {
        val m = computeBaseMetrics() ?: return null
        val vw = m[0]
        val vh = m[1]
        val baseLeft = m[2]
        val baseTop = m[3]
        val baseW = m[4]
        val baseH = m[5]

        val ux = (pos.x - vw / 2f - panOffset.x) / zoom + vw / 2f
        val uy = (pos.y - vh / 2f - panOffset.y) / zoom + vh / 2f

        val nx = (ux - baseLeft) / baseW
        val ny = (uy - baseTop) / baseH
        if (!clampToBounds && (nx < -0.02f || nx > 1.02f || ny < -0.02f || ny > 1.02f)) return null
        return NormalizedPoint(nx.coerceIn(0f, 1f), ny.coerceIn(0f, 1f))
    }

    fun normalizedToScreen(nx: Float, ny: Float): Offset? {
        val m = computeBaseMetrics() ?: return null
        val vw = m[0]
        val vh = m[1]
        val baseLeft = m[2]
        val baseTop = m[3]
        val baseW = m[4]
        val baseH = m[5]

        val ux = baseLeft + nx * baseW
        val uy = baseTop + ny * baseH
        val sx = (ux - vw / 2f) * zoom + vw / 2f + panOffset.x
        val sy = (uy - vh / 2f) * zoom + vh / 2f + panOffset.y
        return Offset(sx, sy)
    }

    fun screenDeleteBadgeCenter(box: EraseBox): Offset? {
        val tr = normalizedToScreen(box.right, box.top) ?: return null
        val badgeX = (tr.x + deleteBadgeOffsetPx * 0.65f)
            .coerceIn(deleteHitRadiusPx, (containerSize.width - deleteHitRadiusPx).coerceAtLeast(deleteHitRadiusPx))
        val badgeY = (tr.y - deleteBadgeOffsetPx * 0.65f)
            .coerceIn(deleteHitRadiusPx, (containerSize.height - deleteHitRadiusPx).coerceAtLeast(deleteHitRadiusPx))
        return Offset(badgeX, badgeY)
    }

    fun dist(a: Offset, b: Offset): Float =
        hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clipToBounds()
            .onSizeChanged { containerSize = it }
            .pointerInput(pageId) {
                awaitEachGesture {
                    val firstDown = awaitFirstDown(requireUnconsumed = false)
                    val mode = currentBrushMode
                    val showingOrig = currentShowingOriginal

                    var isDrawingStroke = !showingOrig && (mode == BrushMode.ERASE || mode == BrushMode.RESTORE)
                    var boxAction: BoxGestureAction? = null
                    var deletedOnDown = false
                    var isMultiTouch = false

                    if (isDrawingStroke) {
                        activeStrokePoints.clear()
                        activeFingerScreenPos = firstDown.position
                        viewportToNormalized(firstDown.position)?.let { activeStrokePoints.add(it) }
                    } else if (!showingOrig && mode == BrushMode.BOX_ERASE) {
                        // Hit-test order: 1) selected box delete badge, 2) selected box corners,
                        // 3) any existing box body (move/select), 4) empty space (draw new box)
                        val selected = currentBoxes.find { it.id == currentSelectedBoxId }
                        if (selected != null) {
                            val deleteCenter = screenDeleteBadgeCenter(selected)
                            if (deleteCenter != null && dist(firstDown.position, deleteCenter) <= deleteHitRadiusPx) {
                                currentOnDeleteBox(selected.id)
                                deletedOnDown = true
                            }
                        }

                        if (!deletedOnDown && selected != null) {
                            val corners = listOf(
                                normalizedToScreen(selected.left, selected.top),
                                normalizedToScreen(selected.right, selected.top),
                                normalizedToScreen(selected.right, selected.bottom),
                                normalizedToScreen(selected.left, selected.bottom)
                            )
                            var bestCorner = -1
                            var bestDist = cornerHitRadiusPx
                            corners.forEachIndexed { idx, c ->
                                if (c != null) {
                                    val d = dist(firstDown.position, c)
                                    if (d < bestDist) {
                                        bestDist = d
                                        bestCorner = idx
                                    }
                                }
                            }
                            if (bestCorner >= 0) {
                                boxAction = BoxGestureAction.ResizeCorner(selected, bestCorner)
                                activeDraftBox = selected
                            }
                        }

                        if (!deletedOnDown && boxAction == null) {
                            val downNorm = viewportToNormalized(firstDown.position, clampToBounds = true)
                            if (downNorm != null) {
                                // Check if finger hit inside any box (prefer currently selected, then smallest)
                                val hitBox = currentBoxes
                                    .filter {
                                        downNorm.x in it.left..it.right && downNorm.y in it.top..it.bottom
                                    }
                                    .sortedWith(
                                        compareByDescending<EraseBox> { it.id == currentSelectedBoxId }
                                            .thenBy { it.width * it.height }
                                    )
                                    .firstOrNull()

                                if (hitBox != null) {
                                    currentOnSelectBox(hitBox.id)
                                    boxAction = BoxGestureAction.Move(hitBox, downNorm)
                                    activeDraftBox = hitBox
                                } else {
                                    currentOnSelectBox(null)
                                    boxAction = BoxGestureAction.Create(downNorm)
                                    activeDraftBox = EraseBox(
                                        left = downNorm.x,
                                        top = downNorm.y,
                                        right = downNorm.x,
                                        bottom = downNorm.y,
                                        source = EraseBoxSource.MANUAL
                                    )
                                }
                            }
                        }
                    }

                    while (true) {
                        val event = awaitPointerEvent()
                        val pressedChanges = event.changes.filter { it.pressed }
                        if (pressedChanges.isEmpty()) break

                        if (pressedChanges.size >= 2) {
                            // Two fingers always smoothly switch to pinch-zoom & pan
                            if (isDrawingStroke) {
                                isDrawingStroke = false
                                activeStrokePoints.clear()
                                activeFingerScreenPos = null
                            }
                            if (boxAction != null) {
                                boxAction = null
                                activeDraftBox = null
                            }
                            isMultiTouch = true

                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            val centroid = event.calculateCentroid(useCurrent = true)

                            val oldZoom = zoom
                            val newZoom = (oldZoom * zoomChange).coerceIn(1f, 6f)
                            val zoomFactor = newZoom / oldZoom

                            val viewCenter = Offset(containerSize.width / 2f, containerSize.height / 2f)
                            val focusDelta = centroid - viewCenter
                            val adjustedPan = (panOffset - focusDelta) * zoomFactor + focusDelta + panChange

                            zoom = newZoom
                            panOffset = clampPan(adjustedPan, newZoom, containerSize)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        } else if (deletedOnDown) {
                            event.changes.forEach { it.consume() }
                        } else if (!isMultiTouch && isDrawingStroke) {
                            val change = pressedChanges.first()
                            activeFingerScreenPos = change.position
                            viewportToNormalized(change.position)?.let { pt ->
                                val last = activeStrokePoints.lastOrNull()
                                if (last == null ||
                                    hypot(
                                        (pt.x - last.x).toDouble(),
                                        (pt.y - last.y).toDouble()
                                    ) > 0.0025
                                ) {
                                    activeStrokePoints.add(pt)
                                }
                            }
                            change.consume()
                        } else if (!isMultiTouch && boxAction != null) {
                            val change = pressedChanges.first()
                            val currNorm = viewportToNormalized(change.position, clampToBounds = true)
                            if (currNorm != null) {
                                when (val act = boxAction) {
                                    is BoxGestureAction.Create -> {
                                        activeDraftBox = EraseBox(
                                            left = act.startNorm.x,
                                            top = act.startNorm.y,
                                            right = currNorm.x,
                                            bottom = currNorm.y,
                                            source = EraseBoxSource.MANUAL
                                        ).normalized()
                                    }
                                    is BoxGestureAction.Move -> {
                                        val dx = currNorm.x - act.startNorm.x
                                        val dy = currNorm.y - act.startNorm.y
                                        val w = act.originalBox.width
                                        val h = act.originalBox.height
                                        val newLeft = (act.originalBox.left + dx).coerceIn(0f, (1f - w).coerceAtLeast(0f))
                                        val newTop = (act.originalBox.top + dy).coerceIn(0f, (1f - h).coerceAtLeast(0f))
                                        activeDraftBox = act.originalBox.copy(
                                            left = newLeft,
                                            top = newTop,
                                            right = newLeft + w,
                                            bottom = newTop + h
                                        )
                                    }
                                    is BoxGestureAction.ResizeCorner -> {
                                        val b = act.originalBox
                                        val updated = when (act.cornerIndex) {
                                            0 -> b.copy(left = currNorm.x, top = currNorm.y)
                                            1 -> b.copy(right = currNorm.x, top = currNorm.y)
                                            2 -> b.copy(right = currNorm.x, bottom = currNorm.y)
                                            else -> b.copy(left = currNorm.x, bottom = currNorm.y)
                                        }
                                        activeDraftBox = updated.normalized()
                                    }
                                    null -> Unit
                                }
                            }
                            change.consume()
                        } else {
                            // Pan when zoomed in
                            val panChange = event.calculatePan()
                            if (zoom > 1f) {
                                panOffset = clampPan(panOffset + panChange, zoom, containerSize)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        }
                    }

                    // Finalize stroke or box edit on finger up
                    activeFingerScreenPos = null

                    if (isDrawingStroke && activeStrokePoints.isNotEmpty()) {
                        val committed = BrushStroke(
                            mode = currentBrushMode,
                            normalizedRadius = currentBrushRadius,
                            points = activeStrokePoints.toList()
                        )
                        activeStrokePoints.clear()
                        currentOnCommitStroke(committed)
                    }

                    val draft = activeDraftBox
                    activeDraftBox = null
                    if (boxAction != null && draft != null) {
                        val normBox = draft.normalized()
                        when (boxAction) {
                            is BoxGestureAction.Create -> {
                                if (normBox.width >= 0.012f && normBox.height >= 0.012f) {
                                    currentOnAddBox(normBox)
                                }
                            }
                            is BoxGestureAction.Move, is BoxGestureAction.ResizeCorner -> {
                                if (normBox.width >= 0.01f && normBox.height >= 0.01f) {
                                    currentOnUpdateBox(normBox)
                                }
                            }
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        // Rendered Exam Image + Live Brush Stroke inside the zoom/pan transform layer
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = zoom
                    scaleY = zoom
                    translationX = panOffset.x
                    translationY = panOffset.y
                }
        ) {
            Image(
                bitmap = imageBitmap,
                contentDescription = "考卷預覽",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )

            // Instant live preview of the stroke currently being drawn
            if (activeStrokePoints.isNotEmpty() && containerSize.width > 0 && containerSize.height > 0) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val m = computeBaseMetrics() ?: return@Canvas
                    val baseLeft = m[2]
                    val baseTop = m[3]
                    val baseW = m[4]
                    val baseH = m[5]
                    val radiusPx = (currentBrushRadius * min(baseW, baseH)).coerceAtLeast(2f)

                    val strokeColor = when (currentBrushMode) {
                        BrushMode.ERASE -> Color(0xD8FFFFFF)
                        BrushMode.RESTORE -> Color(0x9926A69A)
                        else -> Color.Transparent
                    }

                    if (activeStrokePoints.size == 1) {
                        val p = activeStrokePoints.first()
                        val center = Offset(baseLeft + p.x * baseW, baseTop + p.y * baseH)
                        drawCircle(color = strokeColor, radius = radiusPx, center = center)
                    } else {
                        val path = Path()
                        val first = activeStrokePoints.first()
                        path.moveTo(baseLeft + first.x * baseW, baseTop + first.y * baseH)
                        for (i in 1 until activeStrokePoints.size) {
                            val pt = activeStrokePoints[i]
                            path.lineTo(baseLeft + pt.x * baseW, baseTop + pt.y * baseH)
                        }
                        drawPath(
                            path = path,
                            color = strokeColor,
                            style = Stroke(
                                width = radiusPx * 2f,
                                cap = StrokeCap.Round,
                                join = StrokeJoin.Round
                            )
                        )
                    }
                }
            }
        }

        // Screen-space overlay for:
        // 1) Crisp interactive EraseBoxes (handles, borders, and delete badges stay finger-sized at any zoom)
        // 2) Live brush-size cursor ring at the user's finger touch position (and center slider preview)
        val primaryColor = MaterialTheme.colorScheme.primary
        val errorColor = MaterialTheme.colorScheme.error
        Canvas(modifier = Modifier.fillMaxSize()) {
            val metrics = computeBaseMetrics() ?: return@Canvas
            val baseW = metrics[4]
            val baseH = metrics[5]

            // 1. Draw interactive editable boxes in BOX_ERASE mode
            if (!isShowingOriginal && brushMode == BrushMode.BOX_ERASE) {
                val draft = activeDraftBox
                val renderedBoxes = buildList {
                    eraseBoxes.forEach { b ->
                        if (draft != null && draft.id == b.id) add(draft) else add(b)
                    }
                    if (draft != null && eraseBoxes.none { it.id == draft.id }) {
                        add(draft)
                    }
                }

                val dashed = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
                val handleRadius = 8.dp.toPx()

                for (box in renderedBoxes) {
                    val tl = normalizedToScreen(box.left, box.top) ?: continue
                    val br = normalizedToScreen(box.right, box.bottom) ?: continue
                    val rectSize = Size(
                        width = (br.x - tl.x).coerceAtLeast(1f),
                        height = (br.y - tl.y).coerceAtLeast(1f)
                    )
                    val isSelected = box.id == selectedBoxId || (draft != null && draft.id == box.id)

                    val fillColor = when {
                        isSelected -> primaryColor.copy(alpha = 0.22f)
                        box.source == EraseBoxSource.AUTO_BLACK_HANDWRITING -> Color(0x368E24AA)
                        box.source == EraseBoxSource.AUTO_COLOR_PENCIL -> Color(0x36FF6D00)
                        else -> Color(0x30E53935)
                    }
                    val borderColor = when {
                        isSelected -> primaryColor
                        box.source == EraseBoxSource.AUTO_BLACK_HANDWRITING -> Color(0xFF7B1FA2)
                        box.source == EraseBoxSource.AUTO_COLOR_PENCIL -> Color(0xFFE65100)
                        else -> Color(0xFFD32F2F)
                    }

                    drawRect(color = fillColor, topLeft = tl, size = rectSize)
                    drawRect(
                        color = borderColor,
                        topLeft = tl,
                        size = rectSize,
                        style = Stroke(
                            width = if (isSelected) 2.5.dp.toPx() else 1.8.dp.toPx(),
                            pathEffect = if (isSelected) null else dashed
                        )
                    )

                    if (isSelected && eraseBoxes.any { it.id == box.id }) {
                        // Draw 4 corner resize handles
                        val corners = listOf(
                            tl,
                            Offset(br.x, tl.y),
                            br,
                            Offset(tl.x, br.y)
                        )
                        for (c in corners) {
                            drawCircle(color = Color.White, radius = handleRadius, center = c)
                            drawCircle(
                                color = primaryColor,
                                radius = handleRadius,
                                center = c,
                                style = Stroke(width = 2.5.dp.toPx())
                            )
                        }

                        // Draw top-right delete (X) badge
                        val badgeCenter = screenDeleteBadgeCenter(box)
                        if (badgeCenter != null) {
                            val badgeR = 12.dp.toPx()
                            drawCircle(color = errorColor, radius = badgeR, center = badgeCenter)
                            drawCircle(
                                color = Color.White,
                                radius = badgeR,
                                center = badgeCenter,
                                style = Stroke(width = 1.8.dp.toPx())
                            )
                            val cross = 4.5.dp.toPx()
                            drawLine(
                                color = Color.White,
                                start = Offset(badgeCenter.x - cross, badgeCenter.y - cross),
                                end = Offset(badgeCenter.x + cross, badgeCenter.y + cross),
                                strokeWidth = 2.2.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                            drawLine(
                                color = Color.White,
                                start = Offset(badgeCenter.x + cross, badgeCenter.y - cross),
                                end = Offset(badgeCenter.x - cross, badgeCenter.y + cross),
                                strokeWidth = 2.2.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }
                    }
                }
            }

            // 2. Draw live brush-size cursor ring at the user's finger touch position
            //    (or centered on canvas while adjusting the brush-size slider)
            val cursorCenter = when {
                activeFingerScreenPos != null && (brushMode == BrushMode.ERASE || brushMode == BrushMode.RESTORE) ->
                    activeFingerScreenPos
                showBrushSizePreview && (brushMode == BrushMode.ERASE || brushMode == BrushMode.RESTORE) ->
                    Offset(size.width / 2f, size.height / 2f)
                else -> null
            }

            if (cursorCenter != null && !isShowingOriginal) {
                val screenRadius = (normalizedBrushRadius * min(baseW, baseH) * zoom).coerceAtLeast(4f)
                val accent = if (brushMode == BrushMode.RESTORE) Color(0xFF00897B) else errorColor
                val fillTint = if (brushMode == BrushMode.RESTORE) {
                    Color(0x3300897B)
                } else {
                    Color(0x28E53935)
                }

                // Translucent brush area fill
                drawCircle(
                    color = fillTint,
                    radius = screenRadius,
                    center = cursorCenter
                )
                // White contrast halo so the ring is visible on dark ink too
                drawCircle(
                    color = Color.White.copy(alpha = 0.9f),
                    radius = screenRadius + 1.2.dp.toPx(),
                    center = cursorCenter,
                    style = Stroke(width = 2.4.dp.toPx())
                )
                // Colored outer ring showing exact brush boundary
                drawCircle(
                    color = accent,
                    radius = screenRadius,
                    center = cursorCenter,
                    style = Stroke(width = 2.dp.toPx())
                )
                // Center pinpoint dot
                drawCircle(
                    color = accent,
                    radius = 2.5.dp.toPx(),
                    center = cursorCenter
                )
            }
        }

        // Top-start indicator badge when comparing original exam paper
        if (isShowingOriginal) {
            Surface(
                color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.85f),
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp)
            ) {
                Text(
                    text = "檢視原圖中",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        // Zoom reset button when zoomed in
        if (zoom > 1.05f) {
            AssistChip(
                onClick = {
                    zoom = 1f
                    panOffset = Offset.Zero
                },
                label = {
                    Text(
                        text = String.format(Locale.US, "重置縮放 %.1fx", zoom),
                        style = MaterialTheme.typography.labelSmall
                    )
                },
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
            )
        }
    }
}
