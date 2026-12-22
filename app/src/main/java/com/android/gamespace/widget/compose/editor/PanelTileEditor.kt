package com.android.gamespace.widget.compose.editor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.android.gamespace.R
import com.android.gamespace.data.AppSettings
import com.android.gamespace.data.TileLayoutModel
import com.android.gamespace.widget.tiles.TileType

private const val ACTIVE_ITEMS_START_INDEX = 2
private val GRID_HORIZONTAL_PADDING = 4.dp
private val AUTO_SCROLL_THRESHOLD = 56.dp
private val AUTO_SCROLL_MAX_SPEED = 360.dp

@Composable
fun PanelTileEditor(
    selectedTiles: List<String>,
    onSelectedTilesChange: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val allIds = remember { TileType.entries.map { it.id } }
    val model = remember {
        TileLayoutModel(
            allIds = allIds,
            initialActive = selectedTiles,
            defaultIds = AppSettings.DEFAULT_TILES.split(","),
        )
    }
    var activeIds by remember { mutableStateOf(model.active.toList()) }
    val availableIds = allIds.filter { it !in activeIds }
    val currentOnSelectedTilesChange by rememberUpdatedState(onSelectedTilesChange)

    val gridState = rememberLazyGridState()
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val horizontalPaddingPx = with(density) { GRID_HORIZONTAL_PADDING.roundToPx() }
    val autoScrollThresholdPx = with(density) { AUTO_SCROLL_THRESHOLD.toPx() }
    val autoScrollMaxSpeedPxPerSec = with(density) { AUTO_SCROLL_MAX_SPEED.toPx() }

    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragPointer by remember { mutableStateOf(Offset.Zero) }
    var dragGrabOffset by remember { mutableStateOf(Offset.Zero) }
    var draggedItemSize by remember { mutableStateOf(IntSize.Zero) }

    fun persist() {
        currentOnSelectedTilesChange(activeIds)
    }

    fun refresh() {
        activeIds = model.active.toList()
    }

    fun add(id: String) {
        if (model.add(id)) {
            refresh()
            persist()
        }
    }

    fun remove(id: String) {
        if (model.remove(id)) {
            refresh()
            persist()
        }
    }

    fun reset() {
        if (model.reset()) {
            refresh()
            persist()
        }
    }

    fun finishDrag() {
        if (draggingId != null) {
            draggingId = null
            dragPointer = Offset.Zero
            dragGrabOffset = Offset.Zero
            draggedItemSize = IntSize.Zero
            persist()
        }
    }

    fun tryReorder(pointer: Offset) {
        val dragged = draggingId ?: return
        val layoutInfo = gridState.layoutInfo
        val beforePadding = layoutInfo.beforeContentPadding

        val layoutSynced = layoutInfo.visibleItemsInfo.all { info ->
            val key = info.key as? String ?: return@all true
            if (!key.startsWith("active_")) return@all true
            val id = key.removePrefix("active_")
            val expectedIndex = activeIds.indexOf(id)
            expectedIndex >= 0 && info.index == ACTIVE_ITEMS_START_INDEX + expectedIndex
        }
        if (!layoutSynced) return

        var targetId: String? = null
        for (info in layoutInfo.visibleItemsInfo) {
            val key = info.key as? String ?: continue
            if (!key.startsWith("active_")) continue
            val candidateId = key.removePrefix("active_")
            if (candidateId == dragged) continue
            val itemLeft = horizontalPaddingPx + info.offset.x
            val itemTop = beforePadding + info.offset.y
            val insideX = pointer.x >= itemLeft && pointer.x <= itemLeft + info.size.width
            val insideY = pointer.y >= itemTop && pointer.y <= itemTop + info.size.height
            if (insideX && insideY) {
                targetId = candidateId
                break
            }
        }
        if (targetId != null) {
            val from = activeIds.indexOf(dragged)
            val to = activeIds.indexOf(targetId)
            if (from >= 0 && to >= 0 && from != to && model.reorder(from, to)) {
                val firstIndex = gridState.firstVisibleItemIndex
                val firstOffset = gridState.firstVisibleItemScrollOffset
                refresh()
                gridState.requestScrollToItem(firstIndex, firstOffset)
            }
        }
    }

    LaunchedEffect(draggingId) {
        if (draggingId == null) return@LaunchedEffect
        var lastFrameTimeNanos = withFrameNanos { it }
        while (draggingId != null) {
            val frameTimeNanos = withFrameNanos { it }
            val dtSeconds = ((frameTimeNanos - lastFrameTimeNanos) / 1_000_000_000f)
                .coerceIn(0f, 0.05f)
            lastFrameTimeNanos = frameTimeNanos

            val layoutInfo = gridState.layoutInfo
            val viewportHeight = layoutInfo.viewportSize.height.toFloat()
            if (viewportHeight <= 0f) continue

            val threshold = minOf(autoScrollThresholdPx, viewportHeight * 0.25f)
            val pointerY = dragPointer.y
            val beforePadding = layoutInfo.beforeContentPadding
            val lastActiveId = activeIds.lastOrNull()
            val lastActiveInfo = lastActiveId?.let { id ->
                layoutInfo.visibleItemsInfo.firstOrNull { it.key == "active_$id" }
            }
            val canAutoScrollDown = gridState.canScrollForward && (
                (lastActiveInfo == null && gridState.firstVisibleItemIndex < ACTIVE_ITEMS_START_INDEX + activeIds.size) ||
                    (lastActiveInfo != null && beforePadding + lastActiveInfo.offset.y + lastActiveInfo.size.height > viewportHeight - threshold / 2f)
                )

            val scrollSpeed = when {
                pointerY > viewportHeight - threshold && canAutoScrollDown -> {
                    val fraction = ((pointerY - (viewportHeight - threshold)) / threshold)
                        .coerceIn(0f, 1.5f)
                    fraction * autoScrollMaxSpeedPxPerSec
                }
                pointerY < threshold && gridState.canScrollBackward -> {
                    val fraction = ((threshold - pointerY) / threshold)
                        .coerceIn(0f, 1.5f)
                    -fraction * autoScrollMaxSpeedPxPerSec
                }
                else -> 0f
            }

            if (scrollSpeed != 0f) {
                val consumed = gridState.scrollBy(scrollSpeed * dtSeconds)
                if (consumed != 0f) {
                    tryReorder(dragPointer)
                }
            }
        }
    }

    Box(modifier = modifier.fillMaxWidth()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(density) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { startOffset ->
                            val layoutInfo = gridState.layoutInfo
                            val beforePadding = layoutInfo.beforeContentPadding
                            val hit = layoutInfo.visibleItemsInfo.firstOrNull { info ->
                                val key = info.key as? String ?: return@firstOrNull false
                                if (!key.startsWith("active_")) return@firstOrNull false
                                val itemLeft = horizontalPaddingPx + info.offset.x
                                val itemTop = beforePadding + info.offset.y
                                startOffset.x >= itemLeft &&
                                    startOffset.x <= itemLeft + info.size.width &&
                                    startOffset.y >= itemTop &&
                                    startOffset.y <= itemTop + info.size.height
                            }
                            if (hit != null) {
                                val id = (hit.key as String).removePrefix("active_")
                                val itemLeft = horizontalPaddingPx + hit.offset.x
                                val itemTop = beforePadding + hit.offset.y
                                draggingId = id
                                dragPointer = startOffset
                                dragGrabOffset = Offset(
                                    startOffset.x - itemLeft,
                                    startOffset.y - itemTop,
                                )
                                draggedItemSize = hit.size
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            }
                        },
                        onDragEnd = { finishDrag() },
                        onDragCancel = { finishDrag() },
                        onDrag = { change, amount ->
                            if (draggingId == null) return@detectDragGesturesAfterLongPress
                            change.consume()
                            dragPointer += amount
                            tryReorder(dragPointer)
                        },
                    )
                },
            state = gridState,
            userScrollEnabled = draggingId == null,
            contentPadding = PaddingValues(
                start = GRID_HORIZONTAL_PADDING,
                end = GRID_HORIZONTAL_PADDING,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            item(
                key = "reset",
                span = { GridItemSpan(maxLineSpan) },
            ) {
                Text(
                    text = androidx.compose.ui.res.stringResource(R.string.tile_layout_reset),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    textAlign = TextAlign.End,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { reset() }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }

            item(
                key = "active_label",
                span = { GridItemSpan(maxLineSpan) },
            ) {
                EditorLabel(textRes = R.string.panel_edit_active)
            }

            if (activeIds.isEmpty()) {
                item(
                    key = "active_note",
                    span = { GridItemSpan(maxLineSpan) },
                ) {
                    EditorNote(textRes = R.string.tile_layout_empty_active)
                }
            }

            items(activeIds, key = { "active_$it" }) { id ->
                TileType.fromId(id)?.let { type ->
                    val isDragging = draggingId == type.id
                    ActiveTileCell(
                        type = type,
                        onClick = { if (draggingId == null) remove(type.id) },
                        modifier = Modifier
                            .then(if (isDragging) Modifier else Modifier.animateItem())
                            .graphicsLayer { alpha = if (isDragging) 0f else 1f },
                    )
                }
            }

            item(
                key = "available_label",
                span = { GridItemSpan(maxLineSpan) },
            ) {
                EditorLabel(textRes = R.string.panel_edit_available)
            }

            if (availableIds.isEmpty()) {
                item(
                    key = "available_note",
                    span = { GridItemSpan(maxLineSpan) },
                ) {
                    EditorNote(textRes = R.string.tile_layout_empty_available)
                }
            }

            items(availableIds, key = { "available_$it" }) { id ->
                TileType.fromId(id)?.let { type ->
                    AvailableTileCell(
                        type = type,
                        onClick = { add(type.id) },
                        modifier = Modifier.animateItem(),
                    )
                }
            }

            item(
                key = "hint",
                span = { GridItemSpan(maxLineSpan) },
            ) {
                Text(
                    text = androidx.compose.ui.res.stringResource(R.string.panel_edit_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                )
            }
        }

        val activeDragType = draggingId?.let { TileType.fromId(it) }
        if (activeDragType != null && draggedItemSize != IntSize.Zero) {
            val topLeft = dragPointer - dragGrabOffset
            ActiveTileCell(
                type = activeDragType,
                onClick = {},
                modifier = Modifier
                    .size(
                        width = with(density) { draggedItemSize.width.toDp() },
                        height = with(density) { draggedItemSize.height.toDp() },
                    )
                    .graphicsLayer {
                        translationX = topLeft.x
                        translationY = topLeft.y
                        scaleX = 1.04f
                        scaleY = 1.04f
                        shadowElevation = 8.dp.toPx()
                    },
            )
        }
    }
}

@Composable
private fun EditorLabel(textRes: Int) {
    Text(
        text = androidx.compose.ui.res.stringResource(textRes),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 8.dp),
    )
}

@Composable
private fun EditorNote(textRes: Int) {
    Text(
        text = androidx.compose.ui.res.stringResource(textRes),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 12.dp),
    )
}
