package dev.draftingroom5.photos

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.location.Geocoder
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
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Brush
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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.math.ceil
import kotlin.math.log2
import kotlin.math.max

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

private val RAW_COORD_LABEL_RE = Regex("""^-?\d+(?:\.\d+)?,\s*-?\d+(?:\.\d+)?$""")

private object PlaceNameResolver {
    private val cache = ConcurrentHashMap<String, String>()

    fun cachedLabel(cluster: PhotoMapCluster): String? {
        val trimmed = cluster.label.trim()
        if (
            trimmed.isNotBlank() &&
            !RAW_COORD_LABEL_RE.matches(trimmed) &&
            !PhotoArchiveCodec.isAutoMonthlyBucketTitle(trimmed)
        ) {
            return trimmed
        }
        return cache[cacheKey(cluster.latitude, cluster.longitude)]
    }

    suspend fun resolve(context: Context, cluster: PhotoMapCluster): String {
        cachedLabel(cluster)?.let { return it }
        if (!Geocoder.isPresent()) return cluster.label
        val key = cacheKey(cluster.latitude, cluster.longitude)
        val geocoded = withContext(Dispatchers.IO) {
            runCatching {
                val geocoder = Geocoder(context, Locale.getDefault())
                suspendCancellableCoroutine<String?> { cont ->
                    try {
                        geocoder.getFromLocation(
                            cluster.latitude,
                            cluster.longitude,
                            1,
                            object : Geocoder.GeocodeListener {
                                override fun onGeocode(addresses: MutableList<android.location.Address>) {
                                    if (!cont.isActive) return
                                    val addr = addresses.firstOrNull()
                                    val formatted = formatAddress(addr)
                                    cont.resume(formatted)
                                }

                                override fun onError(errorMessage: String?) {
                                    if (cont.isActive) cont.resume(null)
                                }
                            },
                        )
                    } catch (_: Throwable) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }.getOrNull()
        }
        val finalLabel = geocoded?.takeIf { it.isNotBlank() } ?: cluster.label
        if (geocoded != null && geocoded.isNotBlank()) {
            cache[key] = geocoded
        }
        return finalLabel
    }

    private fun cacheKey(lat: Double, lon: Double): String =
        String.format(Locale.US, "%.2f,%.2f", lat, lon)

    private fun formatAddress(addr: android.location.Address?): String? {
        if (addr == null) return null
        val city = addr.locality?.trim()?.takeIf { it.isNotBlank() }
            ?: addr.subAdminArea?.trim()?.takeIf { it.isNotBlank() }
            ?: addr.featureName?.trim()?.takeIf { it.isNotBlank() && !it.all { ch -> ch.isDigit() || ch == '-' } }
        val state = addr.adminArea?.trim()?.takeIf { it.isNotBlank() }
        val country = addr.countryName?.trim()?.takeIf { it.isNotBlank() }
        val countryCode = addr.countryCode?.trim()?.uppercase(Locale.US)
        return when {
            city != null && state != null && countryCode == "US" -> "$city, ${usStateAbbrev(state) ?: state}"
            city != null && country != null && countryCode != "US" -> "$city, $country"
            city != null && state != null -> "$city, $state"
            city != null -> city
            state != null && country != null -> "$state, $country"
            state != null -> state
            country != null -> country
            else -> null
        }
    }

    private fun usStateAbbrev(full: String): String? {
        if (full.length == 2) return full.uppercase(Locale.US)
        return US_STATES[full.lowercase(Locale.US)]
    }

    private val US_STATES = mapOf(
        "alabama" to "AL", "alaska" to "AK", "arizona" to "AZ", "arkansas" to "AR",
        "california" to "CA", "colorado" to "CO", "connecticut" to "CT", "delaware" to "DE",
        "district of columbia" to "DC", "florida" to "FL", "georgia" to "GA", "hawaii" to "HI",
        "idaho" to "ID", "illinois" to "IL", "indiana" to "IN", "iowa" to "IA",
        "kansas" to "KS", "kentucky" to "KY", "louisiana" to "LA", "maine" to "ME",
        "maryland" to "MD", "massachusetts" to "MA", "michigan" to "MI", "minnesota" to "MN",
        "mississippi" to "MS", "missouri" to "MO", "montana" to "MT", "nebraska" to "NE",
        "nevada" to "NV", "new hampshire" to "NH", "new jersey" to "NJ", "new mexico" to "NM",
        "new york" to "NY", "north carolina" to "NC", "north dakota" to "ND", "ohio" to "OH",
        "oklahoma" to "OK", "oregon" to "OR", "pennsylvania" to "PA", "rhode island" to "RI",
        "south carolina" to "SC", "south dakota" to "SD", "tennessee" to "TN", "texas" to "TX",
        "utah" to "UT", "vermont" to "VT", "virginia" to "VA", "washington" to "WA",
        "west virginia" to "WV", "wisconsin" to "WI", "wyoming" to "WY",
    )
}

/**
 * Visual Places carousel with on-device geocoded city/state names and a Full-Screen Map launcher.
 * Avoids scroll-gesture fighting by opening the interactive map in its own full-screen dialog.
 */
@Composable
internal fun PhotoPlacesSection(
    clusters: List<PhotoMapCluster>,
    onOpenFullScreenMap: (initialClusterId: String?) -> Unit,
    onPlayPlaceStory: (PhotoMemoryStory) -> Unit,
) {
    if (clusters.isEmpty()) return
    val context = LocalContext.current
    var resolvedLabels by remember(clusters) {
        mutableStateOf(
            clusters.associate { c -> c.id to (PlaceNameResolver.cachedLabel(c) ?: c.label) },
        )
    }

    LaunchedEffect(clusters) {
        val next = resolvedLabels.toMutableMap()
        for (cluster in clusters.take(24)) {
            if (PlaceNameResolver.cachedLabel(cluster) == null) {
                val name = PlaceNameResolver.resolve(context, cluster)
                if (name != next[cluster.id]) {
                    next[cluster.id] = name
                    resolvedLabels = next.toMap()
                }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Icon(Icons.Default.LocationOn, contentDescription = null, tint = PhotoSage, modifier = Modifier.size(18.dp))
                Text("Places", fontWeight = FontWeight.Bold, color = PhotoIvory, style = MaterialTheme.typography.titleMedium)
                Text(
                    "${clusters.size}",
                    color = PhotoMuted,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            OutlinedButton(
                onClick = { onOpenFullScreenMap(null) },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Icon(Icons.Default.Map, contentDescription = null, tint = PhotoSage, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text("Full-Screen Map", color = PhotoIvory, style = MaterialTheme.typography.labelMedium)
            }
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(clusters.take(24), key = { it.id }) { cluster ->
                val label = resolvedLabels[cluster.id] ?: cluster.label
                val cover = cluster.photos.firstOrNull { it.mediaType == PhotoMediaType.PHOTO } ?: cluster.photos.firstOrNull()
                val itemWord = if (cluster.photos.size == 1) "item" else "items"
                Box(
                    modifier = Modifier
                        .width(156.dp)
                        .height(118.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .border(1.dp, PhotoBorder, RoundedCornerShape(14.dp))
                        .clickable { onOpenFullScreenMap(cluster.id) },
                ) {
                    PhotoThumbBox(
                        thumbPath = cover?.cachedThumbPath.orEmpty(),
                        mediaType = cover?.mediaType ?: PhotoMediaType.PHOTO,
                        fileRef = cover?.archiveFileRef.orEmpty(),
                        sha256 = cover?.sha256.orEmpty(),
                        cornerRadius = 0.dp,
                        showBorder = false,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.25f), Color.Black.copy(alpha = 0.84f)),
                                ),
                            ),
                    )
                    // Play reel pill in top-right corner
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(PhotoBg.copy(alpha = 0.72f))
                            .border(1.dp, PhotoIvory.copy(alpha = 0.35f), CircleShape)
                            .clickable {
                                val ordered = cluster.photos.sortedBy { it.takenAtMillis }
                                onPlayPlaceStory(
                                    PhotoMemoryStory(
                                        id = "place_${cluster.id}",
                                        title = label,
                                        subtitle = "${ordered.size} $itemWord from $label",
                                        badge = "Place",
                                        photos = if (ordered.size <= 24) ordered else {
                                            val step = (ordered.size - 1).toDouble() / 23.0
                                            (0 until 24).map { idx -> ordered[(idx * step).toInt().coerceIn(0, ordered.lastIndex)] }.distinctBy { it.id }
                                        },
                                        canSaveAsAlbum = true,
                                    ),
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = "Play reel for $label", tint = PhotoIvory, modifier = Modifier.size(16.dp))
                    }
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = label,
                            color = PhotoIvory,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "%,d $itemWord".format(Locale.US, cluster.photos.size),
                            color = PhotoIvory.copy(alpha = 0.78f),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Full-screen interactive OpenStreetMap dialog with unobstructed pan/pinch-zoom gestures,
 * geocoded place titles, Fit All camera reset, and a bottom photo strip + Play Reel action.
 */
@Composable
internal fun FullScreenPhotoMapDialog(
    clusters: List<PhotoMapCluster>,
    initialClusterId: String?,
    onDismiss: () -> Unit,
    onOpenLightbox: (List<ArchivedPhotoRecord>, Int) -> Unit,
    onPlayPlaceStory: (PhotoMemoryStory) -> Unit,
) {
    val context = LocalContext.current
    var selectedClusterId by remember(clusters, initialClusterId) {
        mutableStateOf(initialClusterId ?: clusters.firstOrNull()?.id)
    }
    val selectedCluster = clusters.firstOrNull { it.id == selectedClusterId } ?: clusters.firstOrNull()
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    var initializedCamera by remember { mutableStateOf(false) }

    var resolvedLabels by remember(clusters) {
        mutableStateOf(clusters.associate { c -> c.id to (PlaceNameResolver.cachedLabel(c) ?: c.label) })
    }

    LaunchedEffect(selectedCluster?.id) {
        val active = selectedCluster ?: return@LaunchedEffect
        if (PlaceNameResolver.cachedLabel(active) == null) {
            val name = PlaceNameResolver.resolve(context, active)
            resolvedLabels = resolvedLabels + (active.id to name)
        }
    }

    LaunchedEffect(clusters) {
        val next = resolvedLabels.toMutableMap()
        for (c in clusters.take(30)) {
            if (PlaceNameResolver.cachedLabel(c) == null) {
                val name = PlaceNameResolver.resolve(context, c)
                if (name != next[c.id]) {
                    next[c.id] = name
                    resolvedLabels = next.toMap()
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            mapViewRef?.onDetach()
            mapViewRef = null
        }
    }

    fun fitAllPins() {
        val map = mapViewRef ?: return
        val pts = clusters.map { GeoPoint(it.latitude, it.longitude) }
        if (pts.size == 1) {
            map.controller.animateTo(pts.first(), 11.0, 350L)
        } else if (pts.size > 1) {
            runCatching {
                val box = BoundingBox.fromGeoPointsSafe(pts)
                map.zoomToBoundingBox(box, true, 96)
                if (map.zoomLevelDouble < map.minZoomLevel) {
                    map.controller.setZoom(map.minZoomLevel)
                }
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        BackHandler(onBack = onDismiss)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(PhotoBg),
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val dm = ctx.resources.displayMetrics
                    val tilePx = 256.0 * dm.density.coerceAtLeast(1f)
                    val screenMinZoom = max(
                        log2(dm.heightPixels.toDouble() / tilePx),
                        log2(dm.widthPixels.toDouble() / tilePx),
                    )
                    val safeMinZoom = max(2.2, ceil((screenMinZoom + 0.15) * 4.0) / 4.0)
                    MapView(ctx).apply {
                        configureRunTiles(ctx, this)
                        isTilesScaledToDpi = true
                        isVerticalMapRepetitionEnabled = false
                        isHorizontalMapRepetitionEnabled = false
                        setScrollableAreaLimitLatitude(
                            MapView.getTileSystem().maxLatitude,
                            MapView.getTileSystem().minLatitude,
                            0,
                        )
                        setScrollableAreaLimitLongitude(-180.0, 180.0, 0)
                        minZoomLevel = safeMinZoom
                        maxZoomLevel = 19.0
                        zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
                        overlayManager.tilesOverlay.loadingBackgroundColor = android.graphics.Color.rgb(22, 43, 62)
                        overlayManager.tilesOverlay.loadingLineColor = android.graphics.Color.rgb(34, 58, 82)
                        setMultiTouchControls(true)
                        mapViewRef = this
                    }
                },
                update = { map ->
                    map.overlays.clear()
                    val points = clusters.map { GeoPoint(it.latitude, it.longitude) }
                    // osmdroid renders and hit-tests overlays back-to-front: draw smaller unselected
                    // clusters first, larger ones above them, and the selected gold pin very last.
                    val orderedForRender = clusters
                        .filter { it.id != selectedCluster?.id }
                        .asReversed() + listOfNotNull(selectedCluster)
                    for (cluster in orderedForRender) {
                        val pt = GeoPoint(cluster.latitude, cluster.longitude)
                        val placeName = resolvedLabels[cluster.id] ?: cluster.label
                        val isSelected = cluster.id == selectedCluster?.id
                        val marker = Marker(map).apply {
                            position = pt
                            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                            title = "$placeName (${cluster.photos.size})"
                            icon = buildClusterPinDrawable(
                                context = context,
                                count = cluster.photos.size,
                                selected = isSelected,
                            )
                            setOnMarkerClickListener { _, _ ->
                                val alreadySelected = cluster.id == selectedClusterId
                                selectedClusterId = cluster.id
                                val targetZoom = when {
                                    alreadySelected -> (map.zoomLevelDouble + 2.5).coerceAtMost(15.0)
                                    map.zoomLevelDouble < 5.5 -> 6.5
                                    else -> map.zoomLevelDouble
                                }
                                map.controller.animateTo(pt, targetZoom, 350L)
                                true
                            }
                        }
                        map.overlays.add(marker)
                    }
                    if (!initializedCamera && points.isNotEmpty()) {
                        initializedCamera = true
                        val focus = initialClusterId?.let { id -> clusters.firstOrNull { it.id == id } }
                        if (focus != null) {
                            map.controller.setZoom(11.0)
                            map.controller.setCenter(GeoPoint(focus.latitude, focus.longitude))
                        } else if (points.size == 1) {
                            map.controller.setZoom(11.0)
                            map.controller.setCenter(points.first())
                        } else {
                            runCatching {
                                val box = BoundingBox.fromGeoPointsSafe(points)
                                map.post {
                                    map.zoomToBoundingBox(box, false, 96)
                                    if (map.zoomLevelDouble < map.minZoomLevel) {
                                        map.controller.setZoom(map.minZoomLevel)
                                    }
                                }
                            }
                        }
                    }
                    map.invalidate()
                },
            )

            // Floating + / - zoom controls on the right edge
            Surface(
                color = PhotoBg.copy(alpha = 0.88f),
                shape = RoundedCornerShape(14.dp),
                shadowElevation = 6.dp,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 12.dp, bottom = 72.dp)
                    .border(1.dp, PhotoBorder, RoundedCornerShape(14.dp)),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IconButton(
                        onClick = { mapViewRef?.controller?.zoomIn() },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Zoom in", tint = PhotoIvory, modifier = Modifier.size(20.dp))
                    }
                    Box(
                        modifier = Modifier
                            .width(24.dp)
                            .height(1.dp)
                            .background(PhotoBorder),
                    )
                    IconButton(
                        onClick = {
                            val m = mapViewRef ?: return@IconButton
                            if (m.zoomLevelDouble > m.minZoomLevel) {
                                m.controller.zoomOut()
                            }
                        },
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(Icons.Default.Remove, contentDescription = "Zoom out", tint = PhotoIvory, modifier = Modifier.size(20.dp))
                    }
                }
            }

            // Floating top bar
            Surface(
                color = PhotoBg.copy(alpha = 0.90f),
                shape = RoundedCornerShape(999.dp),
                shadowElevation = 6.dp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .fillMaxWidth()
                    .border(1.dp, PhotoBorder, RoundedCornerShape(999.dp)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(38.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close map", tint = PhotoIvory)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Family Photo Map", color = PhotoIvory, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                        Text(
                            "${clusters.size} ${if (clusters.size == 1) "place" else "places"} · Pinch or tap pins to zoom",
                            color = PhotoMuted,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    TextButton(onClick = { fitAllPins() }) {
                        Icon(Icons.Default.MyLocation, contentDescription = null, tint = PhotoSage, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Fit All", color = PhotoSage, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            // Bottom photo strip for the selected pin
            if (selectedCluster != null) {
                val placeName = resolvedLabels[selectedCluster.id] ?: selectedCluster.label
                val itemWord = if (selectedCluster.photos.size == 1) "item" else "items"
                Surface(
                    color = PhotoSurface.copy(alpha = 0.96f),
                    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                    shadowElevation = 12.dp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .border(1.dp, PhotoBorder, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)),
                ) {
                    Column(
                        modifier = Modifier
                            .navigationBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = placeName,
                                    color = PhotoAmber,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "%,d $itemWord".format(Locale.US, selectedCluster.photos.size),
                                    color = PhotoMuted,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                            Button(
                                onClick = {
                                    val ordered = selectedCluster.photos.sortedBy { it.takenAtMillis }
                                    val sampled = if (ordered.size <= 24) ordered else {
                                        val step = (ordered.size - 1).toDouble() / 23.0
                                        (0 until 24).map { idx -> ordered[(idx * step).toInt().coerceIn(0, ordered.lastIndex)] }.distinctBy { it.id }
                                    }
                                    onDismiss()
                                    onPlayPlaceStory(
                                        PhotoMemoryStory(
                                            id = "place_${selectedCluster.id}",
                                            title = placeName,
                                            subtitle = "${ordered.size} $itemWord from $placeName",
                                            badge = "Place",
                                            photos = sampled,
                                            canSaveAsAlbum = true,
                                        ),
                                    )
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = PhotoAmber, contentColor = PhotoBg),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Play Reel", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(selectedCluster.photos.take(30), key = { it.id }) { photo ->
                                val idx = selectedCluster.photos.indexOf(photo)
                                PhotoThumbBox(
                                    thumbPath = photo.cachedThumbPath,
                                    mediaType = photo.mediaType,
                                    fileRef = photo.archiveFileRef,
                                    sha256 = photo.sha256,
                                    modifier = Modifier
                                        .size(76.dp)
                                        .clickable {
                                            onDismiss()
                                            onOpenLightbox(selectedCluster.photos, idx.coerceAtLeast(0))
                                        },
                                )
                            }
                        }
                    }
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
