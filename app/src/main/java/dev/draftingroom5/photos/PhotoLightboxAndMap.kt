package dev.draftingroom5.photos

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import dev.draftingroom5.configureRunTiles
import dev.draftingroom5.genealogy.GenealogyDatabase
import dev.draftingroom5.genealogy.GenealogyPerson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import java.io.File

/**
 * Full-screen swipeable photo & video viewer with pinch-to-zoom, on-demand original downloads,
 * native video playback, Share Original, Save to Phone Downloads, and 1-tap Edit / Fix Date.
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun PhotoLightboxDialog(
    photos: List<ArchivedPhotoRecord>,
    initialIndex: Int,
    engine: PhotoArchiveEngine,
    onDismiss: () -> Unit,
    onEditPhoto: (ArchivedPhotoRecord) -> Unit,
    onStatusMessage: (String) -> Unit,
) {
    if (photos.isEmpty()) {
        onDismiss()
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val safeStart = initialIndex.coerceIn(0, photos.lastIndex)
    val pagerState = rememberPagerState(initialPage = safeStart, pageCount = { photos.size })
    var actionBusy by remember { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BackHandler(onBack = onDismiss)
        val current = photos[pagerState.currentPage.coerceIn(0, photos.lastIndex)]

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                val item = photos[page]
                LightboxPageContent(
                    photo = item,
                    engine = engine,
                    onPlayVideo = {
                        if (actionBusy != null) return@LightboxPageContent
                        scope.launch {
                            actionBusy = "Downloading video for playback…"
                            val res = engine.ensureLocalOriginalForViewing(item)
                            actionBusy = null
                            res.fold(
                                onSuccess = { file -> openLocalMediaFile(context, file, item.mimeType) },
                                onFailure = { err -> onStatusMessage(err.message ?: "Could not open video.") },
                            )
                        }
                    },
                )
            }

            // Top translucent overlay bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(Color.Black.copy(alpha = 0.65f))
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close viewer", tint = PhotoIvory)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        current.originalFileName,
                        color = PhotoIvory,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${pagerState.currentPage + 1} of ${photos.size} · ${current.takenDateIso.ifBlank { "Undated" }} · ${current.albumTitle}",
                        color = PhotoMuted,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = { onEditPhoto(current) }) {
                    Icon(Icons.Default.Edit, contentDescription = "Edit photo or date", tint = PhotoAmber)
                }
            }

            // Bottom metadata + Share / Download actions
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(Color.Black.copy(alpha = 0.78f))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (actionBusy != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = PhotoAmber)
                        Text(actionBusy!!, color = PhotoIvory, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (current.caption.isNotBlank()) {
                    Text(current.caption, color = PhotoIvory, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                val metaBits = buildList {
                    if (current.locationLabel.isNotBlank()) add(current.locationLabel)
                    if (current.peopleTags.isNotEmpty()) add(current.peopleTags.joinToString(", "))
                    if (current.tags.isNotEmpty()) add(current.tags.joinToString(" ") { "#$it" })
                }
                if (metaBits.isNotEmpty()) {
                    Text(
                        metaBits.joinToString(" · "),
                        color = PhotoAmber,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        enabled = actionBusy == null,
                        onClick = {
                            scope.launch {
                                actionBusy = "Preparing original to share…"
                                val res = engine.ensureLocalOriginalForViewing(current)
                                actionBusy = null
                                res.fold(
                                    onSuccess = { file -> shareLocalMediaFile(context, file, current.mimeType, current.originalFileName) },
                                    onFailure = { err -> onStatusMessage(err.message ?: "Could not share file.") },
                                )
                            }
                        },
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Share Original")
                    }
                    OutlinedButton(
                        enabled = actionBusy == null,
                        onClick = {
                            scope.launch {
                                actionBusy = "Saving original to Downloads…"
                                val res = engine.saveOriginalToPhoneDownloads(current)
                                actionBusy = null
                                onStatusMessage(res.fold(onSuccess = { it }, onFailure = { it.message ?: "Download failed." }))
                            }
                        },
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Save Original")
                    }
                    if (current.takenDateIso.isBlank()) {
                        Button(
                            onClick = { onEditPhoto(current) },
                            colors = ButtonDefaults.buttonColors(containerColor = PhotoAmber, contentColor = PhotoBg),
                        ) {
                            Text("Set Date")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LightboxPageContent(
    photo: ArchivedPhotoRecord,
    engine: PhotoArchiveEngine,
    onPlayVideo: () -> Unit,
) {
    val context = LocalContext.current
    var scale by remember(photo.id) { mutableFloatStateOf(1f) }
    var offset by remember(photo.id) { mutableStateOf(Offset.Zero) }

    val thumbBitmap by produceState<Bitmap?>(initialValue = null, photo.id) {
        value = PhotoThumbnailLoader.loadThumbnail(context, photo.cachedThumbPath, photo.archiveFileRef, photo.sha256)
    }

    var fullBitmap by remember(photo.id) { mutableStateOf<Bitmap?>(null) }
    var loadingOriginal by remember(photo.id) { mutableStateOf(photo.mediaType == PhotoMediaType.PHOTO) }

    LaunchedEffect(photo.id) {
        if (photo.mediaType != PhotoMediaType.PHOTO) {
            loadingOriginal = false
            return@LaunchedEffect
        }
        loadingOriginal = true
        val res = engine.ensureLocalOriginalForViewing(photo)
        fullBitmap = res.getOrNull()?.let { file ->
            withContext(Dispatchers.IO) { decodeDisplayBitmap(file, maxDim = 2048) }
        }
        loadingOriginal = false
    }

    val shownBitmap = fullBitmap ?: thumbBitmap

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(photo.id) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1.2f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = 2.5f
                        }
                    },
                )
            }
            .pointerInput(photo.id) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (scale * zoom).coerceIn(1f, 5f)
                    scale = nextScale
                    offset = if (nextScale > 1.02f) offset + pan else Offset.Zero
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (shownBitmap != null) {
            Image(
                bitmap = shownBitmap.asImageBitmap(),
                contentDescription = photo.caption.ifBlank { photo.originalFileName },
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
            )
        } else if (!loadingOriginal) {
            Text("Preview unavailable offline", color = PhotoMuted)
        }

        if (loadingOriginal && fullBitmap == null) {
            CircularProgressIndicator(
                color = PhotoAmber,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(34.dp),
            )
        }

        if (photo.mediaType == PhotoMediaType.VIDEO) {
            Box(
                modifier = Modifier
                    .size(68.dp)
                    .clip(CircleShape)
                    .background(PhotoAmber.copy(alpha = 0.92f))
                    .clickable(onClick = onPlayVideo),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Play video", tint = PhotoBg, modifier = Modifier.size(40.dp))
            }
        }
    }
}

private fun decodeDisplayBitmap(file: File, maxDim: Int): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
    var sample = 1
    while (longest / sample > maxDim) sample *= 2
    BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
}.getOrNull()

private fun shareLocalMediaFile(context: Context, file: File, mimeType: String, title: String) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType.ifBlank { "*/*" }
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, title)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Share $title").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

private fun openLocalMediaFile(context: Context, file: File, mimeType: String) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mimeType.ifBlank { "video/mp4" })
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(Intent.createChooser(intent, "Play video").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/**
 * Interactive dark-styled OpenStreetMap card plotting GPS-tagged photo clusters.
 * Tapping any pin selects that location and shows a scrollable strip of its photos.
 */
@Composable
internal fun PhotoArchiveMapCard(
    clusters: List<PhotoMapCluster>,
    onOpenLightbox: (List<ArchivedPhotoRecord>, Int) -> Unit,
) {
    var selectedClusterId by remember(clusters) { mutableStateOf(clusters.firstOrNull()?.id) }
    val selectedCluster = clusters.firstOrNull { it.id == selectedClusterId } ?: clusters.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(PhotoSurface)
            .border(1.dp, PhotoBorder, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.LocationOn, contentDescription = null, tint = PhotoSage, modifier = Modifier.size(18.dp))
            Text("Family Photo Map", fontWeight = FontWeight.Bold, color = PhotoIvory)
            Spacer(Modifier.weight(1f))
            Text(
                "${clusters.size} ${if (clusters.size == 1) "place" else "places"}",
                color = PhotoMuted,
                style = MaterialTheme.typography.labelSmall,
            )
        }

        if (clusters.isEmpty()) {
            Text(
                "Photos with GPS coordinates appear here automatically once synced from your Family Archive.",
                color = PhotoMuted,
                style = MaterialTheme.typography.bodySmall,
            )
            return@Column
        }

        val context = LocalContext.current
        var mapViewRef by remember { mutableStateOf<MapView?>(null) }

        DisposableEffect(Unit) {
            onDispose {
                mapViewRef?.onDetach()
                mapViewRef = null
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(230.dp)
                .clip(RoundedCornerShape(12.dp))
                .border(1.dp, PhotoBorder, RoundedCornerShape(12.dp)),
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    MapView(ctx).apply {
                        configureRunTiles(ctx, this)
                        setMultiTouchControls(true)
                        mapViewRef = this
                    }
                },
                update = { map ->
                    map.overlays.clear()
                    val points = mutableListOf<GeoPoint>()
                    for (cluster in clusters) {
                        val pt = GeoPoint(cluster.latitude, cluster.longitude)
                        points.add(pt)
                        val marker = Marker(map).apply {
                            position = pt
                            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                            title = "${cluster.label} (${cluster.photos.size})"
                            icon = buildClusterPinDrawable(
                                context = context,
                                count = cluster.photos.size,
                                selected = cluster.id == selectedCluster?.id,
                            )
                            setOnMarkerClickListener { _, _ ->
                                selectedClusterId = cluster.id
                                true
                            }
                        }
                        map.overlays.add(marker)
                    }
                    if (points.size == 1) {
                        map.controller.setZoom(11.0)
                        map.controller.setCenter(points.first())
                    } else if (points.size > 1 && map.zoomLevelDouble < 2.0) {
                        runCatching {
                            val box = BoundingBox.fromGeoPointsSafe(points)
                            map.post { map.zoomToBoundingBox(box, false, 48) }
                        }
                    }
                    map.invalidate()
                },
            )
        }

        if (selectedCluster != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    selectedCluster.label,
                    color = PhotoAmber,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    "${selectedCluster.photos.size} ${if (selectedCluster.photos.size == 1) "item" else "items"}",
                    color = PhotoMuted,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(selectedCluster.photos.take(20), key = { it.id }) { photo ->
                    val idx = selectedCluster.photos.indexOf(photo)
                    PhotoThumbBox(
                        thumbPath = photo.cachedThumbPath,
                        mediaType = photo.mediaType,
                        fileRef = photo.archiveFileRef,
                        sha256 = photo.sha256,
                        modifier = Modifier
                            .size(72.dp)
                            .clickable { onOpenLightbox(selectedCluster.photos, idx.coerceAtLeast(0)) },
                    )
                }
            }
        }
    }
}

private fun buildClusterPinDrawable(context: Context, count: Int, selected: Boolean): BitmapDrawable {
    val density = context.resources.displayMetrics.density
    val sizePx = (if (selected) 36 else 30) * density
    val bmp = Bitmap.createBitmap(sizePx.toInt(), sizePx.toInt(), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    val cx = sizePx / 2f
    val cy = sizePx / 2f
    val radius = sizePx / 2f - 2f * density

    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (selected) android.graphics.Color.rgb(233, 180, 100) else android.graphics.Color.rgb(99, 212, 168)
    }
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = android.graphics.Color.rgb(14, 20, 27)
    }
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.rgb(14, 20, 27)
        textAlign = Paint.Align.CENTER
        textSize = 11f * density
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    canvas.drawCircle(cx, cy, radius, fill)
    canvas.drawCircle(cx, cy, radius, stroke)
    val label = if (count > 99) "99+" else count.toString()
    canvas.drawText(label, cx, cy - (text.ascent() + text.descent()) / 2f, text)
    return BitmapDrawable(context.resources, bmp)
}

/**
 * People browser with live cross-links to DraftingRoom5's Genealogy family tree.
 */
@Composable
internal fun PhotoPeopleSection(
    people: List<PhotoPersonSummary>,
    onOpenLightbox: (List<ArchivedPhotoRecord>, Int) -> Unit,
    onOpenGenealogyPerson: (String) -> Unit,
) {
    val context = LocalContext.current
    var selectedName by remember(people) { mutableStateOf<String?>(null) }
    val selectedPerson = people.firstOrNull { it.name == selectedName }

    // Match tagged names against the local Genealogy database on IO
    val genealogyMatches by produceState<Map<String, GenealogyPerson>>(initialValue = emptyMap(), people) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val db = GenealogyDatabase.get(context)
                val matches = LinkedHashMap<String, GenealogyPerson>()
                for (summary in people.take(40)) {
                    val candidates = db.searchPeople(summary.name, limit = 5)
                    val best = candidates.firstOrNull { it.fullName.equals(summary.name, ignoreCase = true) }
                        ?: candidates.firstOrNull { it.givenName.equals(summary.name, ignoreCase = true) }
                        ?: candidates.firstOrNull()
                    if (best != null) matches[summary.name] = best
                }
                matches
            }.getOrDefault(emptyMap())
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(PhotoSurface)
            .border(1.dp, PhotoBorder, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.Person, contentDescription = null, tint = PhotoAmber, modifier = Modifier.size(18.dp))
            Text("People & Family Tree", fontWeight = FontWeight.Bold, color = PhotoIvory)
            Spacer(Modifier.weight(1f))
            Text(
                "${people.size} ${if (people.size == 1) "person" else "people"}",
                color = PhotoMuted,
                style = MaterialTheme.typography.labelSmall,
            )
        }

        if (people.isEmpty()) {
            Text(
                "Tagged people from Google Takeout or your photo edits appear here and link directly to your Genealogy tree.",
                color = PhotoMuted,
                style = MaterialTheme.typography.bodySmall,
            )
            return@Column
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 2.dp)) {
            items(people, key = { it.name }) { person ->
                val active = person.name == selectedName
                val treeMatch = genealogyMatches[person.name]
                Column(
                    modifier = Modifier
                        .width(86.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (active) PhotoSurfaceRaised else PhotoBg)
                        .border(1.dp, if (active) PhotoAmber else PhotoBorder, RoundedCornerShape(12.dp))
                        .clickable { selectedName = if (active) null else person.name }
                        .padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box {
                        PhotoThumbBox(
                            thumbPath = person.coverPhoto?.cachedThumbPath.orEmpty(),
                            mediaType = person.coverPhoto?.mediaType ?: PhotoMediaType.PHOTO,
                            fileRef = person.coverPhoto?.archiveFileRef.orEmpty(),
                            sha256 = person.coverPhoto?.sha256.orEmpty(),
                            modifier = Modifier.size(54.dp),
                        )
                        if (treeMatch != null) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .background(PhotoSage),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Default.AccountTree, contentDescription = "Linked to Family Tree", tint = PhotoBg, modifier = Modifier.size(11.dp))
                            }
                        }
                    }
                    Text(
                        person.name,
                        color = if (active) PhotoAmber else PhotoIvory,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${person.photoCount}",
                        color = PhotoMuted,
                        fontSize = 10.sp,
                    )
                }
            }
        }

        if (selectedPerson != null) {
            val treeMatch = genealogyMatches[selectedPerson.name]
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(selectedPerson.name, color = PhotoIvory, fontWeight = FontWeight.Bold)
                    val span = when {
                        selectedPerson.minYear != null && selectedPerson.maxYear != null && selectedPerson.minYear != selectedPerson.maxYear ->
                            "${selectedPerson.minYear}–${selectedPerson.maxYear}"
                        selectedPerson.minYear != null -> selectedPerson.minYear.toString()
                        else -> "Undated"
                    }
                    Text(
                        "${selectedPerson.photoCount} ${if (selectedPerson.photoCount == 1) "photo" else "photos"} · $span",
                        color = PhotoMuted,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                if (treeMatch != null) {
                    OutlinedButton(onClick = { onOpenGenealogyPerson(treeMatch.id) }) {
                        Icon(Icons.Default.AccountTree, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Family Tree")
                    }
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(selectedPerson.photos.take(24), key = { it.id }) { photo ->
                    val idx = selectedPerson.photos.indexOf(photo)
                    PhotoThumbBox(
                        thumbPath = photo.cachedThumbPath,
                        mediaType = photo.mediaType,
                        fileRef = photo.archiveFileRef,
                        sha256 = photo.sha256,
                        modifier = Modifier
                            .size(74.dp)
                            .clickable { onOpenLightbox(selectedPerson.photos, idx.coerceAtLeast(0)) },
                    )
                }
            }
        }
    }
}
