package dev.draftingroom5.photos

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ── Tab 1: Photos (Chronological 4-Column Timeline Grid grouped by Month) ────

private sealed class TimelineGridRow {
    data class MonthHeader(
        val key: String,
        val ym: String,
        val label: String,
        val count: Int,
    ) : TimelineGridRow()

    data class PhotoTile(
        val photo: ArchivedPhotoRecord,
        val monthPhotos: List<ArchivedPhotoRecord>,
        val indexInMonth: Int,
    ) : TimelineGridRow()
}

private data class TimelineMonthAnchor(
    val ym: String,
    val year: Int,
    val monthNumber: Int,
    val shortMonth: String,
    val label: String,
    val gridIndex: Int,
    val count: Int,
)

private val SHORT_MONTH_NAMES = arrayOf(
    "Jan", "Feb", "Mar", "Apr", "May", "Jun",
    "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
)

private fun shortMonthLabel(ym: String): String {
    val parts = ym.split("-")
    val y = parts.getOrNull(0)?.toIntOrNull() ?: return ym
    val m = parts.getOrNull(1)?.toIntOrNull() ?: return ym
    val mName = SHORT_MONTH_NAMES.getOrNull(m - 1) ?: return ym
    return "$mName $y"
}

@Composable
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
internal fun PhotosTimelineTabContent(
    index: PhotoArchiveIndex,
    selectedYear: Int?,
    undatedCount: Int,
    onSelectYear: (Int?) -> Unit,
    onOpenUndatedReview: () -> Unit,
    onOpenLightbox: (List<ArchivedPhotoRecord>, Int) -> Unit,
    onAddSelectionToAlbum: (List<ArchivedPhotoRecord>) -> Unit,
    onBatchDateSelection: (List<ArchivedPhotoRecord>) -> Unit,
    onOpenSettings: () -> Unit,
    onSyncArchive: () -> Unit,
) {
    val datedPhotos = remember(index.photos) {
        index.photos
            .filter { it.takenDateIso.isNotBlank() && it.takenAtMillis > 0L }
            .sortedWith(compareByDescending<ArchivedPhotoRecord> { it.takenAtMillis }.thenBy { it.originalFileName })
    }
    val availableYears = remember(datedPhotos) {
        datedPhotos.mapNotNull { it.takenDateIso.take(4).toIntOrNull() }.filter { it > 0 }.distinct().sortedDescending()
    }
    val filteredPhotos = remember(datedPhotos, selectedYear) {
        if (selectedYear == null) {
            datedPhotos
        } else {
            val prefix = "$selectedYear-"
            datedPhotos.filter { it.takenDateIso.startsWith(prefix) }
        }
    }
    val (gridItems, monthAnchors) = remember(filteredPhotos) {
        val grouped = LinkedHashMap<String, MutableList<ArchivedPhotoRecord>>()
        for (p in filteredPhotos) {
            val ym = p.takenDateIso.take(7)
            grouped.getOrPut(ym) { mutableListOf() }.add(p)
        }
        val flat = ArrayList<TimelineGridRow>(filteredPhotos.size + grouped.size)
        val anchors = ArrayList<TimelineMonthAnchor>(grouped.size)
        for ((ym, monthList) in grouped) {
            val label = PhotoArchiveCodec.formatMonthYearHeader(ym)
            val gridIdx = flat.size
            val parts = ym.split("-")
            val y = parts.getOrNull(0)?.toIntOrNull() ?: 0
            val m = parts.getOrNull(1)?.toIntOrNull() ?: 1
            anchors.add(
                TimelineMonthAnchor(
                    ym = ym,
                    year = y,
                    monthNumber = m,
                    shortMonth = SHORT_MONTH_NAMES.getOrNull(m - 1) ?: ym,
                    label = label,
                    gridIndex = gridIdx,
                    count = monthList.size,
                ),
            )
            flat.add(
                TimelineGridRow.MonthHeader(
                    key = "hdr_$ym",
                    ym = ym,
                    label = label,
                    count = monthList.size,
                ),
            )
            monthList.forEachIndexed { idx, photo ->
                flat.add(TimelineGridRow.PhotoTile(photo, monthList, idx))
            }
        }
        flat to anchors
    }

    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    var showJumpDialog by remember { mutableStateOf(false) }
    var selectedIds by remember(selectedYear, index.photos.size) { mutableStateOf<Set<String>>(emptySet()) }
    val selecting = selectedIds.isNotEmpty()

    LaunchedEffect(selectedYear) {
        if (gridItems.isNotEmpty()) {
            gridState.scrollToItem(0)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Year jump pills + Jump-to-Month shortcut + Needs Date shortcut
            if (availableYears.isNotEmpty() || undatedCount > 0) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    YearPill(
                        label = "All",
                        selected = selectedYear == null,
                        onClick = { onSelectYear(null) },
                    )
                    if (monthAnchors.size > 1) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(PhotoSurfaceRaised)
                                .border(1.dp, PhotoBorder, RoundedCornerShape(999.dp))
                                .clickable { showJumpDialog = true }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Default.CalendarMonth, contentDescription = null, tint = PhotoIvory, modifier = Modifier.size(13.dp))
                            Text(
                                "Jump",
                                color = PhotoIvory,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                    if (undatedCount > 0) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(PhotoAmber.copy(alpha = 0.16f))
                                .border(1.dp, PhotoAmber.copy(alpha = 0.65f), RoundedCornerShape(999.dp))
                                .clickable(onClick = onOpenUndatedReview)
                                .padding(horizontal = 11.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = PhotoAmber, modifier = Modifier.size(13.dp))
                            Text(
                                "$undatedCount undated",
                                color = PhotoAmber,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    availableYears.forEach { year ->
                        YearPill(
                            label = year.toString(),
                            selected = selectedYear == year,
                            onClick = { onSelectYear(if (selectedYear == year) null else year) },
                        )
                    }
                }
            }

            if (index.photos.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(PhotoSurface)
                        .border(1.dp, PhotoBorder, RoundedCornerShape(16.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("No archived photos yet", fontWeight = FontWeight.Bold, color = PhotoIvory)
                    Text(
                        "Connect your Family Archive folder in Photos settings and tap Sync to load your timeline, or import new photos from Google Takeout.",
                        color = PhotoMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onSyncArchive,
                            colors = ButtonDefaults.buttonColors(containerColor = PhotoAmber, contentColor = PhotoBg),
                        ) { Text("Sync Now") }
                        OutlinedButton(onClick = onOpenSettings) { Text("Photos Settings") }
                    }
                }
            } else if (gridItems.isEmpty() && undatedCount > 0) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(PhotoSurface)
                        .border(1.dp, PhotoBorder, RoundedCornerShape(16.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("Only undated photos found here", fontWeight = FontWeight.Bold, color = PhotoIvory)
                    Text(
                        "Use AI Date Detective in the Review tab to identify capture dates for your $undatedCount undated ${if (undatedCount == 1) "item" else "items"}.",
                        color = PhotoMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Button(
                        onClick = onOpenUndatedReview,
                        colors = ButtonDefaults.buttonColors(containerColor = PhotoAmber, contentColor = PhotoBg),
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Open AI Date Detective")
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(4),
                        state = gridState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = if (selecting) 84.dp else 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        items(
                            items = gridItems,
                            key = { item ->
                                when (item) {
                                    is TimelineGridRow.MonthHeader -> item.key
                                    is TimelineGridRow.PhotoTile -> item.photo.id
                                }
                            },
                            span = { item ->
                                when (item) {
                                    is TimelineGridRow.MonthHeader -> GridItemSpan(maxLineSpan)
                                    is TimelineGridRow.PhotoTile -> GridItemSpan(1)
                                }
                            },
                        ) { item ->
                            when (item) {
                                is TimelineGridRow.MonthHeader -> {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(enabled = monthAnchors.size > 1) { showJumpDialog = true }
                                            .padding(start = 14.dp, end = 22.dp, top = 16.dp, bottom = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Text(
                                                text = item.label,
                                                color = PhotoIvory,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                            if (monthAnchors.size > 1) {
                                                Icon(
                                                    Icons.Default.KeyboardArrowDown,
                                                    contentDescription = "Jump to month",
                                                    tint = PhotoMuted,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                        }
                                        Text(
                                            text = "%,d".format(Locale.US, item.count),
                                            color = PhotoMuted,
                                            style = MaterialTheme.typography.labelSmall,
                                        )
                                    }
                                }

                                is TimelineGridRow.PhotoTile -> {
                                    val photo = item.photo
                                    val isSelected = photo.id in selectedIds
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(1f)
                                            .combinedClickable(
                                                onClick = {
                                                    if (selecting) {
                                                        selectedIds = if (isSelected) selectedIds - photo.id else selectedIds + photo.id
                                                    } else {
                                                        onOpenLightbox(item.monthPhotos, item.indexInMonth)
                                                    }
                                                },
                                                onLongClick = {
                                                    selectedIds = if (isSelected) selectedIds - photo.id else selectedIds + photo.id
                                                },
                                            ),
                                    ) {
                                        PhotoThumbBox(
                                            thumbPath = photo.cachedThumbPath,
                                            mediaType = photo.mediaType,
                                            fileRef = photo.archiveFileRef,
                                            sha256 = photo.sha256,
                                            cornerRadius = 0.dp,
                                            showBorder = false,
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(if (isSelected) 4.dp else 0.dp)
                                                .then(
                                                    if (isSelected) Modifier.clip(RoundedCornerShape(8.dp)).border(2.dp, PhotoAmber, RoundedCornerShape(8.dp))
                                                    else Modifier,
                                                ),
                                        )
                                        if (selecting) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.TopStart)
                                                    .padding(6.dp)
                                                    .size(22.dp)
                                                    .clip(CircleShape)
                                                    .background(if (isSelected) PhotoAmber else PhotoBg.copy(alpha = 0.65f))
                                                    .border(1.5.dp, if (isSelected) PhotoAmber else PhotoIvory, CircleShape),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                if (isSelected) {
                                                    Icon(Icons.Default.Check, contentDescription = null, tint = PhotoBg, modifier = Modifier.size(14.dp))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (gridItems.size > 20) {
                        TimelineFastScrubber(
                            gridState = gridState,
                            totalItems = gridItems.size,
                            labelForIndex = { idx ->
                                when (val row = gridItems.getOrNull(idx.coerceIn(0, gridItems.lastIndex))) {
                                    is TimelineGridRow.MonthHeader -> shortMonthLabel(row.ym)
                                    is TimelineGridRow.PhotoTile -> shortMonthLabel(row.photo.takenDateIso.take(7))
                                    null -> ""
                                }
                            },
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .fillMaxHeight()
                                .padding(top = 10.dp, bottom = if (selecting) 88.dp else 14.dp),
                        )
                    }
                }
            }
        }

        // Floating multi-select action bar
        if (selecting) {
            val selectedPhotos = remember(selectedIds, filteredPhotos) {
                filteredPhotos.filter { it.id in selectedIds }
            }
            Surface(
                color = PhotoSurfaceRaised,
                shape = RoundedCornerShape(999.dp),
                shadowElevation = 8.dp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .border(1.dp, PhotoAmber.copy(alpha = 0.5f), RoundedCornerShape(999.dp)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IconButton(onClick = { selectedIds = emptySet() }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Clear selection", tint = PhotoMuted, modifier = Modifier.size(18.dp))
                    }
                    Text(
                        "${selectedIds.size} selected",
                        color = PhotoIvory,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.width(4.dp))
                    Button(
                        onClick = {
                            onAddSelectionToAlbum(selectedPhotos)
                            selectedIds = emptySet()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = PhotoAmber, contentColor = PhotoBg),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.Default.CollectionsBookmark, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Add to Album", style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(
                        onClick = {
                            onBatchDateSelection(selectedPhotos)
                            selectedIds = emptySet()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    ) {
                        Text("Date", color = PhotoSage, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }

    if (showJumpDialog && monthAnchors.isNotEmpty()) {
        JumpToMonthDialog(
            anchors = monthAnchors,
            onDismiss = { showJumpDialog = false },
            onSelectAnchor = { anchor ->
                showJumpDialog = false
                scope.launch {
                    gridState.scrollToItem(anchor.gridIndex)
                }
            },
        )
    }
}

@Composable
private fun TimelineFastScrubber(
    gridState: LazyGridState,
    totalItems: Int,
    labelForIndex: (Int) -> String,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val thumbHeightDp = 46.dp
    val thumbHeightPx = with(density) { thumbHeightDp.toPx() }

    var trackHeightPx by remember { mutableIntStateOf(0) }
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var showDateBubble by remember { mutableStateOf(false) }

    val scrollFraction by remember(gridState, totalItems) {
        derivedStateOf {
            if (totalItems <= 1) return@derivedStateOf 0f
            val visibleCount = gridState.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
            val maxStart = (totalItems - visibleCount).coerceAtLeast(1)
            (gridState.firstVisibleItemIndex.toFloat() / maxStart.toFloat()).coerceIn(0f, 1f)
        }
    }

    val activeFraction = if (isDragging) dragFraction else scrollFraction
    val activeIndex by remember(gridState, totalItems, isDragging, dragFraction) {
        derivedStateOf {
            if (isDragging) {
                (dragFraction * (totalItems - 1).coerceAtLeast(0)).roundToInt().coerceIn(0, (totalItems - 1).coerceAtLeast(0))
            } else {
                gridState.firstVisibleItemIndex.coerceIn(0, (totalItems - 1).coerceAtLeast(0))
            }
        }
    }
    val bubbleLabel = labelForIndex(activeIndex)

    LaunchedEffect(isDragging, gridState.isScrollInProgress) {
        if (isDragging || gridState.isScrollInProgress) {
            showDateBubble = true
        } else {
            delay(850)
            showDateBubble = false
        }
    }

    val usableTravelPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
    val thumbTopPx = (activeFraction * usableTravelPx).roundToInt()

    fun jumpToY(yPx: Float) {
        val frac = ((yPx - thumbHeightPx / 2f) / usableTravelPx).coerceIn(0f, 1f)
        dragFraction = frac
        val visibleCount = gridState.layoutInfo.visibleItemsInfo.size.coerceAtLeast(1)
        val maxStart = (totalItems - visibleCount).coerceAtLeast(1)
        val target = (frac * maxStart).roundToInt().coerceIn(0, (totalItems - 1).coerceAtLeast(0))
        scope.launch {
            gridState.scrollToItem(target)
        }
    }

    Box(
        modifier = modifier
            .width(160.dp)
            .onSizeChanged { trackHeightPx = it.height },
        contentAlignment = Alignment.TopEnd,
    ) {
        // Floating date bubble to the left of the scrubber thumb
        AnimatedVisibility(
            visible = showDateBubble && bubbleLabel.isNotBlank(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(x = with(density) { (-48).dp.roundToPx() }, y = thumbTopPx + with(density) { 4.dp.roundToPx() }) },
        ) {
            Surface(
                color = PhotoSurfaceRaised.copy(alpha = 0.96f),
                shape = RoundedCornerShape(999.dp),
                shadowElevation = 6.dp,
                modifier = Modifier.border(1.dp, PhotoAmber.copy(alpha = 0.85f), RoundedCornerShape(999.dp)),
            ) {
                Text(
                    text = bubbleLabel,
                    color = PhotoIvory,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                )
            }
        }

        // Right-edge 44dp touch strip for effortless thumb grabbing
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .width(44.dp)
                .align(Alignment.TopEnd)
                .pointerInput(totalItems, trackHeightPx) {
                    detectTapGestures { offset ->
                        isDragging = true
                        jumpToY(offset.y)
                        isDragging = false
                    }
                }
                .pointerInput(totalItems, trackHeightPx) {
                    detectVerticalDragGestures(
                        onDragStart = { startOffset ->
                            isDragging = true
                            jumpToY(startOffset.y)
                        },
                        onVerticalDrag = { change, _ ->
                            change.consume()
                            jumpToY(change.position.y)
                        },
                        onDragEnd = { isDragging = false },
                        onDragCancel = { isDragging = false },
                    )
                },
            contentAlignment = Alignment.TopEnd,
        ) {
            // Subtle vertical rail shown while dragging
            if (isDragging) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 6.dp)
                        .width(3.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(999.dp))
                        .background(PhotoAmber.copy(alpha = 0.25f)),
                )
            }

            // Docked Google Photos-style fast-scroll handle
            Surface(
                color = if (isDragging) PhotoAmber else PhotoSurfaceRaised.copy(alpha = if (showDateBubble) 0.96f else 0.78f),
                shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp, topEnd = 4.dp, bottomEnd = 4.dp),
                shadowElevation = if (isDragging) 8.dp else 3.dp,
                modifier = Modifier
                    .offset { IntOffset(x = 0, y = thumbTopPx) }
                    .width(if (isDragging) 42.dp else 34.dp)
                    .height(thumbHeightDp)
                    .border(
                        width = 1.dp,
                        color = if (isDragging) PhotoAmber else PhotoBorder.copy(alpha = 0.9f),
                        shape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp, topEnd = 4.dp, bottomEnd = 4.dp),
                    ),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.UnfoldMore,
                        contentDescription = "Fast scroll timeline",
                        tint = if (isDragging) PhotoBg else PhotoIvory,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun JumpToMonthDialog(
    anchors: List<TimelineMonthAnchor>,
    onDismiss: () -> Unit,
    onSelectAnchor: (TimelineMonthAnchor) -> Unit,
) {
    val groupedByYear = remember(anchors) {
        anchors.groupBy { it.year }.entries.sortedByDescending { it.key }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = PhotoSurface,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.CalendarMonth, contentDescription = null, tint = PhotoAmber, modifier = Modifier.size(20.dp))
                Text("Jump to Date", color = PhotoIvory, fontWeight = FontWeight.Bold)
            }
        },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(groupedByYear, key = { it.key }) { (year, months) ->
                    val yearTotal = months.sumOf { it.count }
                    val itemWord = if (yearTotal == 1) "item" else "items"
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if (year > 0) year.toString() else "Other",
                                color = PhotoAmber,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "%,d $itemWord".format(Locale.US, yearTotal),
                                color = PhotoMuted,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            months.forEach { anchor ->
                                Surface(
                                    color = PhotoSurfaceRaised,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .border(1.dp, PhotoBorder, RoundedCornerShape(10.dp))
                                        .clickable { onSelectAnchor(anchor) },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Text(
                                            text = anchor.shortMonth,
                                            color = PhotoIvory,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            text = anchor.count.toString(),
                                            color = PhotoMuted,
                                            fontSize = 10.sp,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = PhotoMuted)
            }
        },
    )
}

@Composable
private fun YearPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) PhotoAmber else PhotoSurface)
            .border(1.dp, if (selected) PhotoAmber else PhotoBorder, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) PhotoBg else PhotoIvory,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
        )
    }
}

// ── Tab 2: Albums (Visual 2-Column Cover Grid + AI Album Creator) ────────────

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun AlbumsGridTabContent(
    index: PhotoArchiveIndex,
    hasGeminiKey: Boolean,
    busy: Boolean,
    onOpenAlbum: (String) -> Unit,
    onNewAlbum: () -> Unit,
    onAiSuggestAlbums: () -> Unit,
    onAiPromptAlbum: () -> Unit,
) {
    val curatedAlbums = remember(index.albums) { index.curatedAlbums() }
    val photoById = remember(index.photos) { index.photos.associateBy { it.id } }

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("Albums", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = PhotoIvory)
                        Text(
                            "${curatedAlbums.size} curated ${if (curatedAlbums.size == 1) "collection" else "collections"} · saved in Albums/",
                            color = PhotoMuted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Button(
                        onClick = onNewAlbum,
                        colors = ButtonDefaults.buttonColors(containerColor = PhotoAmber, contentColor = PhotoBg),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("New", style = MaterialTheme.typography.labelLarge)
                    }
                }

                // AI Album Creator pills
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        enabled = !busy && index.photos.isNotEmpty(),
                        onClick = onAiSuggestAlbums,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = PhotoAmber, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (hasGeminiKey) "AI Suggest Albums" else "Find Event Ideas",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    OutlinedButton(
                        enabled = !busy && index.photos.isNotEmpty(),
                        onClick = onAiPromptAlbum,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = PhotoSage, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "Create with AI",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }

        if (curatedAlbums.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(PhotoSurface)
                        .border(1.dp, PhotoBorder, RoundedCornerShape(16.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("Your curated albums live here", fontWeight = FontWeight.Bold, color = PhotoIvory)
                    Text(
                        "Photos are always organized cleanly by date on the Photos tab. Albums are lightweight collections (stored as .json and .md files in Albums/) pointing to photos from trips, holidays, or events — so one photo can belong to multiple albums without duplicating files.",
                        color = PhotoMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "Tap AI Suggest Albums above to discover trips and holidays automatically, or long-press photos on the Photos tab to add them to a new album.",
                        color = PhotoAmber,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        } else {
            items(curatedAlbums, key = { it.id }) { album ->
                val members = remember(album.id, album.photoIds, index.photos.size) { index.photosInAlbum(album) }
                val cover = photoById[album.coverPhotoId]
                    ?: members.firstOrNull { it.mediaType == PhotoMediaType.PHOTO }
                    ?: members.firstOrNull()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(PhotoSurfaceRaised)
                        .border(1.dp, PhotoBorder.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
                        .clickable { onOpenAlbum(album.id) },
                ) {
                    PhotoThumbBox(
                        thumbPath = cover?.cachedThumbPath.orEmpty(),
                        mediaType = cover?.mediaType ?: PhotoMediaType.PHOTO,
                        fileRef = cover?.archiveFileRef.orEmpty(),
                        sha256 = cover?.sha256.orEmpty(),
                        cornerRadius = 16.dp,
                        showBorder = false,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    0.0f to Color.Transparent,
                                    0.45f to Color.Transparent,
                                    1.0f to Color(0xE6080C11),
                                ),
                            ),
                    )
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = album.title,
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val countWord = if (members.size == 1) "item" else "items"
                        val datePart = album.startDateIso.take(7).ifBlank {
                            if (album.year > 0) album.year.toString() else ""
                        }
                        Text(
                            text = if (datePart.isNotBlank()) "${members.size} $countWord · $datePart" else "${members.size} $countWord",
                            color = PhotoIvory.copy(alpha = 0.82f),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

// ── Review Sub-Tab: AI Date Detective + Manual Batch Date Cleanup ────────────

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun AiDateDetectiveNeedsDateBody(
    undatedPhotos: List<ArchivedPhotoRecord>,
    estimates: Map<String, AiDateEstimate>,
    hasGeminiKey: Boolean,
    busy: Boolean,
    onEstimateBatchWithAi: (List<ArchivedPhotoRecord>) -> Unit,
    onEstimateSingleWithAi: (ArchivedPhotoRecord) -> Unit,
    onAcceptSingleEstimate: (ArchivedPhotoRecord, AiDateEstimate) -> Unit,
    onAcceptHighConfidenceAll: (List<Pair<ArchivedPhotoRecord, AiDateEstimate>>) -> Unit,
    onEditPhotoWithSuggestedDate: (ArchivedPhotoRecord, String) -> Unit,
    onOpenLightbox: (List<ArchivedPhotoRecord>, Int) -> Unit,
    onBatchDateUndated: (List<ArchivedPhotoRecord>, String, String) -> Unit,
) {
    var selectedIds by remember(undatedPhotos) { mutableStateOf<Set<String>>(emptySet()) }
    var showManualBatch by remember { mutableStateOf(false) }
    var batchDateIso by remember { mutableStateOf("") }
    var batchAlbumTitle by remember { mutableStateOf("") }
    val dateValid = batchDateIso.isNotBlank() && PhotoArchiveCodec.parseStartDate(batchDateIso) != null

    val highConfPairs = remember(undatedPhotos, estimates) {
        undatedPhotos.mapNotNull { p ->
            val est = estimates[p.id] ?: return@mapNotNull null
            if (est.confidence.equals("high", ignoreCase = true)) p to est else null
        }
    }
    val unestimated = remember(undatedPhotos, estimates) {
        undatedPhotos.filter { it.id !in estimates }
    }

    if (undatedPhotos.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(PhotoSurface)
                .border(1.dp, PhotoBorder, RoundedCornerShape(16.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Every archived photo has a date!", fontWeight = FontWeight.Bold, color = PhotoSage)
            Text(
                "All photos are neatly filed by capture date. Any future uploads missing EXIF or filename dates will appear here for AI Date Detective.",
                color = PhotoMuted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // AI Date Detective Hero Card
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(PhotoSurface)
                    .border(1.dp, PhotoAmber.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = PhotoAmber, modifier = Modifier.size(18.dp))
                    Text("AI Date Detective", fontWeight = FontWeight.Bold, color = PhotoAmber)
                }
                Text(
                    if (hasGeminiKey) {
                        "Gemini inspects each photo's visual clues (era, season, holiday, clothing, text) alongside adjacent dated filenames in your archive to suggest real capture dates."
                    } else {
                        "Add your Gemini AI key in App Settings for visual date detection, or run local adjacent-filename matching now."
                    },
                    color = PhotoMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val nextBatchCount = minOf(unestimated.size.coerceAtLeast(1), 10)
                    Button(
                        enabled = !busy && unestimated.isNotEmpty(),
                        onClick = { onEstimateBatchWithAi(unestimated.take(10)) },
                        colors = ButtonDefaults.buttonColors(containerColor = PhotoAmber, contentColor = PhotoBg),
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (unestimated.isEmpty()) "All Estimated" else "Estimate Next $nextBatchCount with AI",
                        )
                    }
                    if (highConfPairs.isNotEmpty()) {
                        Button(
                            enabled = !busy,
                            onClick = { onAcceptHighConfidenceAll(highConfPairs) },
                            colors = ButtonDefaults.buttonColors(containerColor = PhotoSage, contentColor = PhotoBg),
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Accept ${highConfPairs.size} High Confidence")
                        }
                    }
                    OutlinedButton(onClick = { showManualBatch = !showManualBatch }) {
                        Text(if (showManualBatch) "Hide Manual Batch" else "Manual Batch (${selectedIds.size})")
                    }
                }

                if (showManualBatch || selectedIds.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(PhotoSurfaceRaised)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Manual batch date (${selectedIds.size} selected)", color = PhotoIvory, style = MaterialTheme.typography.labelLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { selectedIds = undatedPhotos.take(20).mapTo(LinkedHashSet()) { it.id } }) {
                                    Text("First 20", style = MaterialTheme.typography.labelSmall)
                                }
                                if (selectedIds.isNotEmpty()) {
                                    TextButton(onClick = { selectedIds = emptySet() }) {
                                        Text("Clear", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                        OutlinedTextField(
                            value = batchDateIso,
                            onValueChange = { batchDateIso = it },
                            label = { Text("Date taken (YYYY-MM-DD)") },
                            isError = batchDateIso.isNotBlank() && !dateValid,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = batchAlbumTitle,
                            onValueChange = { batchAlbumTitle = it },
                            label = { Text("Optional album name (leave blank for date only)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            enabled = !busy && selectedIds.isNotEmpty() && dateValid,
                            onClick = {
                                val chosen = undatedPhotos.filter { it.id in selectedIds }
                                onBatchDateUndated(chosen, batchDateIso.trim(), batchAlbumTitle.trim())
                                selectedIds = emptySet()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = PhotoSage, contentColor = PhotoBg),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            val itemWord = if (selectedIds.size == 1) "Photo" else "Photos"
                            Text("Apply Date to ${selectedIds.size} $itemWord")
                        }
                    }
                }
            }
        }

        items(undatedPhotos.size, key = { undatedPhotos[it].id }) { idx ->
            val photo = undatedPhotos[idx]
            val est = estimates[photo.id]
            val isSelected = photo.id in selectedIds

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(PhotoSurface)
                    .border(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) PhotoAmber else PhotoBorder,
                        shape = RoundedCornerShape(14.dp),
                    )
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.size(74.dp)) {
                        PhotoThumbBox(
                            thumbPath = photo.cachedThumbPath,
                            mediaType = photo.mediaType,
                            fileRef = photo.archiveFileRef,
                            sha256 = photo.sha256,
                            cornerRadius = 10.dp,
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable { onOpenLightbox(undatedPhotos, idx) },
                        )
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(4.dp)
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(if (isSelected) PhotoAmber else PhotoBg.copy(alpha = 0.72f))
                                .border(1.5.dp, if (isSelected) PhotoAmber else PhotoIvory, CircleShape)
                                .clickable {
                                    selectedIds = if (isSelected) selectedIds - photo.id else selectedIds + photo.id
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isSelected) {
                                Icon(Icons.Default.Check, contentDescription = "Selected", tint = PhotoBg, modifier = Modifier.size(13.dp))
                            }
                        }
                    }

                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            photo.originalFileName,
                            color = PhotoIvory,
                            fontWeight = FontWeight.SemiBold,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (est != null) {
                            val confColor = when (est.confidence) {
                                "high" -> PhotoSage
                                "medium" -> PhotoAmber
                                else -> PhotoMuted
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    est.suggestedDateIso,
                                    color = confColor,
                                    fontWeight = FontWeight.Bold,
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(confColor.copy(alpha = 0.16f))
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        "${est.confidence.replaceFirstChar { it.uppercase(Locale.US) }} confidence",
                                        color = confColor,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                            Text(
                                est.reason,
                                color = PhotoMuted,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            Text(
                                photo.sourceLabel.ifBlank { "No EXIF or filename date found" },
                                color = PhotoMuted,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (est != null) {
                        Button(
                            enabled = !busy,
                            onClick = { onAcceptSingleEstimate(photo, est) },
                            colors = ButtonDefaults.buttonColors(containerColor = PhotoSage, contentColor = PhotoBg),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Accept ${est.suggestedDateIso}", style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            enabled = !busy,
                            onClick = { onEditPhotoWithSuggestedDate(photo, est.suggestedDateIso) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Tweak", style = MaterialTheme.typography.labelMedium)
                        }
                    } else {
                        OutlinedButton(
                            enabled = !busy,
                            onClick = { onEstimateSingleWithAi(photo) },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = PhotoAmber, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Ask AI Date", style = MaterialTheme.typography.labelMedium)
                        }
                        TextButton(
                            enabled = !busy,
                            onClick = { onEditPhotoWithSuggestedDate(photo, "") },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.CalendarMonth, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Set Manually", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

// ── Dialogs: Add to Album, Photo Picker, AI Album Ideas, AI Prompt Album ─────

@Composable
internal fun AddToAlbumPickerDialog(
    selectedCount: Int,
    curatedAlbums: List<PhotoAlbumRecord>,
    onDismiss: () -> Unit,
    onPickExistingAlbum: (PhotoAlbumRecord) -> Unit,
    onCreateAndAddAlbum: (String) -> Unit,
) {
    var newTitle by remember { mutableStateOf("") }
    val itemWord = if (selectedCount == 1) "item" else "items"

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add $selectedCount $itemWord to Album") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Albums are pointer collections — your photos stay neatly organized by date in Photos/.",
                    color = PhotoMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = newTitle,
                    onValueChange = { newTitle = it },
                    label = { Text("Create new album") },
                    placeholder = { Text("e.g. Yellowstone Road Trip") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (newTitle.trim().isNotBlank()) {
                    Button(
                        onClick = { onCreateAndAddAlbum(newTitle.trim()) },
                        colors = ButtonDefaults.buttonColors(containerColor = PhotoAmber, contentColor = PhotoBg),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Create \"${newTitle.trim()}\"")
                    }
                }
                if (curatedAlbums.isNotEmpty()) {
                    Text("Or add to existing album:", color = PhotoMuted, style = MaterialTheme.typography.labelMedium)
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 240.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(curatedAlbums, key = { it.id }) { album ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(PhotoSurfaceRaised)
                                    .clickable { onPickExistingAlbum(album) }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    album.title,
                                    color = PhotoIvory,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    "${album.photoIds.size}",
                                    color = PhotoMuted,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
internal fun PhotoPickerForAlbumDialog(
    albumTitle: String,
    allPhotos: List<ArchivedPhotoRecord>,
    alreadyInAlbumIds: Set<String>,
    onDismiss: () -> Unit,
    onAddPhotos: (List<String>) -> Unit,
) {
    val sorted = remember(allPhotos, alreadyInAlbumIds) {
        allPhotos
            .filter { it.id !in alreadyInAlbumIds }
            .sortedWith(compareByDescending<ArchivedPhotoRecord> { it.takenAtMillis }.thenBy { it.originalFileName })
    }
    val years = remember(sorted) {
        sorted.mapNotNull { it.takenDateIso.take(4).toIntOrNull() }.filter { it > 0 }.distinct().sortedDescending()
    }
    var yearFilter by remember { mutableStateOf<Int?>(null) }
    val visible = remember(sorted, yearFilter) {
        if (yearFilter == null) sorted.take(240)
        else sorted.filter { it.takenDateIso.startsWith("$yearFilter-") }
    }
    var picked by remember { mutableStateOf<Set<String>>(emptySet()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Photos to $albumTitle", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (years.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        YearPill(label = "Recent", selected = yearFilter == null, onClick = { yearFilter = null })
                        years.forEach { y ->
                            YearPill(label = y.toString(), selected = yearFilter == y, onClick = { yearFilter = y })
                        }
                    }
                }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    modifier = Modifier.fillMaxWidth().height(320.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    items(visible, key = { it.id }) { p ->
                        val isPicked = p.id in picked
                        Box(
                            modifier = Modifier
                                .aspectRatio(1f)
                                .clickable {
                                    picked = if (isPicked) picked - p.id else picked + p.id
                                },
                        ) {
                            PhotoThumbBox(
                                thumbPath = p.cachedThumbPath,
                                mediaType = p.mediaType,
                                fileRef = p.archiveFileRef,
                                sha256 = p.sha256,
                                cornerRadius = 4.dp,
                                showBorder = false,
                                modifier = Modifier.fillMaxSize(),
                            )
                            if (isPicked) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .border(2.dp, PhotoAmber, RoundedCornerShape(4.dp))
                                        .background(PhotoAmber.copy(alpha = 0.22f)),
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(4.dp)
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(PhotoAmber),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Default.Check, contentDescription = null, tint = PhotoBg, modifier = Modifier.size(13.dp))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = picked.isNotEmpty(),
                onClick = { onAddPhotos(picked.toList()) },
                colors = ButtonDefaults.buttonColors(containerColor = PhotoAmber, contentColor = PhotoBg),
            ) {
                val word = if (picked.size == 1) "Photo" else "Photos"
                Text("Add ${picked.size} $word")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
internal fun AiAlbumSuggestionsDialog(
    suggestions: List<AiAlbumSuggestion>,
    photosById: Map<String, ArchivedPhotoRecord>,
    onDismiss: () -> Unit,
    onCreateFromSuggestion: (AiAlbumSuggestion, String) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = PhotoAmber, modifier = Modifier.size(20.dp))
                Text("AI Album Suggestions")
            }
        },
        text = {
            if (suggestions.isEmpty()) {
                Text(
                    "No new un-albumed event clusters found yet. Try Create with AI to build a custom album from any theme!",
                    color = PhotoMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(suggestions, key = { it.id }) { sug ->
                        var editableTitle by remember(sug.id) { mutableStateOf(sug.suggestedTitle) }
                        val samplePhotos = remember(sug.id) {
                            sug.itemIds.mapNotNull { photosById[it] }.take(6)
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(PhotoSurfaceRaised)
                                .border(1.dp, PhotoBorder, RoundedCornerShape(12.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                items(samplePhotos, key = { it.id }) { p ->
                                    PhotoThumbBox(
                                        thumbPath = p.cachedThumbPath,
                                        mediaType = p.mediaType,
                                        fileRef = p.archiveFileRef,
                                        sha256 = p.sha256,
                                        cornerRadius = 6.dp,
                                        showBorder = false,
                                        modifier = Modifier.size(56.dp),
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = editableTitle,
                                onValueChange = { editableTitle = it },
                                label = { Text("Album title") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                "${sug.itemIds.size} ${if (sug.itemIds.size == 1) "item" else "items"} · ${sug.dateRangeLabel}",
                                color = PhotoAmber,
                                style = MaterialTheme.typography.labelSmall,
                            )
                            if (sug.summary.isNotBlank()) {
                                Text(sug.summary, color = PhotoMuted, style = MaterialTheme.typography.bodySmall)
                            }
                            Button(
                                enabled = editableTitle.trim().isNotBlank(),
                                onClick = { onCreateFromSuggestion(sug, editableTitle.trim()) },
                                colors = ButtonDefaults.buttonColors(containerColor = PhotoSage, contentColor = PhotoBg),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(5.dp))
                                Text("Create Album")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        },
    )
}

@Composable
internal fun AiPromptAlbumDialog(
    photosById: Map<String, ArchivedPhotoRecord>,
    busy: Boolean,
    proposal: AiAlbumSuggestion?,
    onRunPrompt: (String) -> Unit,
    onDismiss: () -> Unit,
    onCreateAlbum: (title: String, summary: String, location: String, tags: List<String>, photoIds: List<String>) -> Unit,
) {
    var promptText by remember { mutableStateOf("") }
    var editableTitle by remember(proposal?.id) { mutableStateOf(proposal?.suggestedTitle.orEmpty()) }
    var excludedIds by remember(proposal?.id) { mutableStateOf<Set<String>>(emptySet()) }

    val proposedPhotos = remember(proposal?.id) {
        proposal?.itemIds?.mapNotNull { photosById[it] }.orEmpty()
    }
    val keptIds = remember(proposedPhotos, excludedIds) {
        proposedPhotos.map { it.id }.filterNot { it in excludedIds }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = PhotoSage, modifier = Modifier.size(20.dp))
                Text("Create Album with AI")
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Describe any theme, holiday, season, year, or place — AI will gather matching photos into a pointer collection without moving files.",
                    color = PhotoMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = promptText,
                    onValueChange = { promptText = it },
                    label = { Text("Describe the album") },
                    placeholder = { Text("e.g. Christmas photos across all years, Summer 2022") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    enabled = !busy && promptText.trim().length >= 3,
                    onClick = { onRunPrompt(promptText.trim()) },
                    colors = ButtonDefaults.buttonColors(containerColor = PhotoAmber, contentColor = PhotoBg),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (busy) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = PhotoBg)
                        Spacer(Modifier.width(8.dp))
                        Text("Finding matching photos…")
                    } else {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Find Photos")
                    }
                }

                if (proposal != null) {
                    OutlinedTextField(
                        value = editableTitle,
                        onValueChange = { editableTitle = it },
                        label = { Text("Album title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        "${keptIds.size} of ${proposedPhotos.size} selected · tap any photo to toggle",
                        color = PhotoSage,
                        style = MaterialTheme.typography.labelSmall,
                    )
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(4),
                        modifier = Modifier.fillMaxWidth().height(180.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        items(proposedPhotos.take(80), key = { it.id }) { p ->
                            val included = p.id !in excludedIds
                            Box(
                                modifier = Modifier
                                    .aspectRatio(1f)
                                    .clickable {
                                        excludedIds = if (included) excludedIds + p.id else excludedIds - p.id
                                    },
                            ) {
                                PhotoThumbBox(
                                    thumbPath = p.cachedThumbPath,
                                    mediaType = p.mediaType,
                                    fileRef = p.archiveFileRef,
                                    sha256 = p.sha256,
                                    cornerRadius = 4.dp,
                                    showBorder = false,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                if (!included) {
                                    Box(modifier = Modifier.fillMaxSize().background(PhotoBg.copy(alpha = 0.7f)))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (proposal != null) {
                Button(
                    enabled = editableTitle.trim().isNotBlank() && keptIds.isNotEmpty(),
                    onClick = {
                        onCreateAlbum(
                            editableTitle.trim(),
                            proposal.summary,
                            proposal.locationHint,
                            proposal.tags,
                            keptIds,
                        )
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = PhotoSage, contentColor = PhotoBg),
                ) {
                    Text("Create (${keptIds.size})")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}
