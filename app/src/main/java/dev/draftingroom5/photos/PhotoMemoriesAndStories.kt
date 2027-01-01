package dev.draftingroom5.photos

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val STORY_DATE_FMT = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.US)

/**
 * Redesigned Memories tab: playable Flashback & Highlight story reels, "Surprise Me" time machine,
 * "This Month Through the Years" throwbacks, playable Year Highlight Reels, geocoded Places cards
 * with a Full-Screen Map launcher, and People & Family Tree links when present.
 */
@Composable
internal fun RedesignedMemoriesTabContent(
    index: PhotoArchiveIndex,
    engine: PhotoArchiveEngine,
    onOpenLightbox: (List<ArchivedPhotoRecord>, Int) -> Unit,
    onOpenGenealogyPerson: (String) -> Unit,
    onSaveStoryAsAlbum: (PhotoMemoryStory) -> Unit,
) {
    val today = remember { LocalDate.now(ZoneOffset.UTC) }
    val monthName = remember(today) {
        today.month.name.lowercase(Locale.US).replaceFirstChar { it.uppercase(Locale.US) }
    }
    val heroStories = remember(index) { PhotoArchiveCodec.buildMemoryStories(index, today) }
    val monthThrowbacks = remember(index.photos) { PhotoArchiveCodec.buildMonthThrowbacks(index.photos, today) }
    val yearReels = remember(index) { PhotoArchiveCodec.buildYearHighlightReels(index, maxSlidesPerYear = 18) }
    val mapClusters = remember(index.photos) { PhotoArchiveCodec.clusterGpsPhotos(index.photos) }
    val people = remember(index.photos) { PhotoArchiveCodec.buildPeopleDirectory(index.photos) }

    var activeStory by remember { mutableStateOf<PhotoMemoryStory?>(null) }
    var mapDialogOpen by remember { mutableStateOf(false) }
    var mapInitialClusterId by remember { mutableStateOf<String?>(null) }
    var surpriseSeed by remember { mutableIntStateOf(0) }

    if (index.photos.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(PhotoSurface)
                .border(1.dp, PhotoBorder, RoundedCornerShape(16.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Memories appear once your archive is synced", fontWeight = FontWeight.Bold, color = PhotoIvory)
            Text(
                "Flashbacks, highlight reels, throwbacks, and your full-screen Places map are built automatically from your synced Family Archive.",
                color = PhotoMuted,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        // 1. Hero Story Carousel + Surprise Me Time Machine
        item(key = "hero_stories") {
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
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = PhotoAmber, modifier = Modifier.size(18.dp))
                        Text("Flashbacks & Stories", fontWeight = FontWeight.Bold, color = PhotoIvory, style = MaterialTheme.typography.titleMedium)
                    }
                    Surface(
                        color = PhotoAmber.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier
                            .border(1.dp, PhotoAmber.copy(alpha = 0.65f), RoundedCornerShape(999.dp))
                            .clickable {
                                surpriseSeed++
                                val seed = System.currentTimeMillis() + surpriseSeed * 7919L
                                activeStory = PhotoArchiveCodec.pickRandomMemoryStory(index.photos, seed = seed)
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(Icons.Default.Shuffle, contentDescription = null, tint = PhotoAmber, modifier = Modifier.size(14.dp))
                            Text(
                                "Surprise Me",
                                color = PhotoAmber,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }

                if (heroStories.isNotEmpty()) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(heroStories, key = { it.id }) { story ->
                            HeroStoryCard(
                                story = story,
                                onClick = { activeStory = story },
                            )
                        }
                    }
                } else {
                    Surface(
                        color = PhotoSurface,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, PhotoBorder, RoundedCornerShape(16.dp))
                            .clickable {
                                surpriseSeed++
                                val seed = System.currentTimeMillis() + surpriseSeed * 7919L
                                activeStory = PhotoArchiveCodec.pickRandomMemoryStory(index.photos, seed = seed)
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(PhotoAmber.copy(alpha = 0.18f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Default.Shuffle, contentDescription = null, tint = PhotoAmber, modifier = Modifier.size(22.dp))
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("Time Machine", color = PhotoIvory, fontWeight = FontWeight.Bold)
                                Text(
                                    "Tap to play a surprise memory reel from anywhere in your archive.",
                                    color = PhotoMuted,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2. This Month Through the Years
        if (monthThrowbacks.isNotEmpty()) {
            item(key = "month_throwbacks") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "$monthName Through the Years",
                        fontWeight = FontWeight.Bold,
                        color = PhotoIvory,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(monthThrowbacks, key = { it.id }) { story ->
                            CompactStoryCard(
                                story = story,
                                onClick = { activeStory = story },
                            )
                        }
                    }
                }
            }
        }

        // 3. Playable Year Highlight Reels (2-column visual cover grid)
        if (yearReels.isNotEmpty()) {
            item(key = "year_reels_header") {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Year Highlight Reels",
                        fontWeight = FontWeight.Bold,
                        color = PhotoIvory,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        "Tap any year to watch a curated highlight reel",
                        color = PhotoMuted,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            val yearRows = yearReels.chunked(2)
            items(yearRows, key = { row -> row.joinToString("_") { it.id } }) { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    row.forEach { reel ->
                        YearHighlightReelCard(
                            story = reel,
                            modifier = Modifier.weight(1f),
                            onClick = { activeStory = reel },
                        )
                    }
                    if (row.size == 1) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        // 4. Geocoded Places Carousel + Full-Screen Map Launcher
        if (mapClusters.isNotEmpty()) {
            item(key = "places_section") {
                PhotoPlacesSection(
                    clusters = mapClusters,
                    onOpenFullScreenMap = { initialId ->
                        mapInitialClusterId = initialId
                        mapDialogOpen = true
                    },
                    onPlayPlaceStory = { story -> activeStory = story },
                )
            }
        }

        // 5. People & Family Tree (only shown when tagged people exist)
        if (people.isNotEmpty()) {
            item(key = "people_section") {
                PhotoPeopleSection(
                    people = people,
                    onOpenLightbox = onOpenLightbox,
                    onOpenGenealogyPerson = onOpenGenealogyPerson,
                )
            }
        }
    }

    activeStory?.let { story ->
        MemoryStoryPlayerDialog(
            story = story,
            engine = engine,
            onDismiss = { activeStory = null },
            onSaveAsAlbum = onSaveStoryAsAlbum,
            onOpenInLightbox = { idx ->
                activeStory = null
                onOpenLightbox(story.photos, idx)
            },
        )
    }

    if (mapDialogOpen && mapClusters.isNotEmpty()) {
        FullScreenPhotoMapDialog(
            clusters = mapClusters,
            initialClusterId = mapInitialClusterId,
            onDismiss = { mapDialogOpen = false },
            onOpenLightbox = onOpenLightbox,
            onPlayPlaceStory = { story -> activeStory = story },
        )
    }
}

@Composable
private fun HeroStoryCard(
    story: PhotoMemoryStory,
    onClick: () -> Unit,
) {
    val cover = story.photos.firstOrNull { it.mediaType == PhotoMediaType.PHOTO } ?: story.photos.firstOrNull()
    Box(
        modifier = Modifier
            .width(184.dp)
            .height(248.dp)
            .clip(RoundedCornerShape(18.dp))
            .border(1.dp, PhotoAmber.copy(alpha = 0.4f), RoundedCornerShape(18.dp))
            .clickable(onClick = onClick),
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
                        colors = listOf(
                            Color.Black.copy(alpha = 0.25f),
                            Color.Transparent,
                            Color.Black.copy(alpha = 0.88f),
                        ),
                    ),
                ),
        )
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                color = PhotoBg.copy(alpha = 0.74f),
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.border(1.dp, PhotoAmber.copy(alpha = 0.5f), RoundedCornerShape(999.dp)),
            ) {
                Text(
                    text = story.badge,
                    color = PhotoAmber,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(PhotoAmber.copy(alpha = 0.92f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Play story", tint = PhotoBg, modifier = Modifier.size(18.dp))
            }
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = story.title,
                color = PhotoIvory,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = story.subtitle,
                color = PhotoIvory.copy(alpha = 0.82f),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CompactStoryCard(
    story: PhotoMemoryStory,
    onClick: () -> Unit,
) {
    val cover = story.photos.firstOrNull { it.mediaType == PhotoMediaType.PHOTO } ?: story.photos.firstOrNull()
    Box(
        modifier = Modifier
            .width(148.dp)
            .height(180.dp)
            .clip(RoundedCornerShape(16.dp))
            .border(1.dp, PhotoBorder, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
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
                        colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.25f), Color.Black.copy(alpha = 0.86f)),
                    ),
                ),
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
                .size(26.dp)
                .clip(CircleShape)
                .background(PhotoBg.copy(alpha = 0.72f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.PlayArrow, contentDescription = null, tint = PhotoIvory, modifier = Modifier.size(16.dp))
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = story.title,
                color = PhotoIvory,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = story.subtitle,
                color = PhotoIvory.copy(alpha = 0.8f),
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun YearHighlightReelCard(
    story: PhotoMemoryStory,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val cover = story.photos.firstOrNull { it.mediaType == PhotoMediaType.PHOTO } ?: story.photos.firstOrNull()
    Box(
        modifier = modifier
            .aspectRatio(1.18f)
            .clip(RoundedCornerShape(16.dp))
            .border(1.dp, PhotoBorder, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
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
                        colors = listOf(Color.Black.copy(alpha = 0.15f), Color.Transparent, Color.Black.copy(alpha = 0.86f)),
                    ),
                ),
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
                .size(28.dp)
                .clip(CircleShape)
                .background(PhotoAmber.copy(alpha = 0.9f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.PlayArrow, contentDescription = "Play ${story.title}", tint = PhotoBg, modifier = Modifier.size(17.dp))
        }
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            Text(
                text = story.title,
                color = PhotoIvory,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = story.subtitle,
                color = PhotoIvory.copy(alpha = 0.8f),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Full-screen tap-to-advance Story Reel Player with segmented top progress bars,
 * auto-advance with Pause/Play, subtle Ken Burns zoom, date + years-ago overlay,
 * one-tap "Save as Album", and "Open Photo" in Lightbox.
 */
@Composable
internal fun MemoryStoryPlayerDialog(
    story: PhotoMemoryStory,
    engine: PhotoArchiveEngine,
    onDismiss: () -> Unit,
    onSaveAsAlbum: (PhotoMemoryStory) -> Unit,
    onOpenInLightbox: (Int) -> Unit,
) {
    val slides = story.photos
    if (slides.isEmpty()) {
        onDismiss()
        return
    }
    val context = LocalContext.current
    var currentIndex by remember(story.id) { mutableIntStateOf(0) }
    var isPaused by remember(story.id) { mutableStateOf(false) }
    var slideProgress by remember(story.id) { mutableFloatStateOf(0f) }
    var savedToAlbum by remember(story.id) { mutableStateOf(false) }

    val safeIndex = currentIndex.coerceIn(0, slides.lastIndex)
    val current = slides[safeIndex]

    // Auto-advance timer (4.2s per slide)
    LaunchedEffect(story.id, safeIndex, isPaused) {
        if (isPaused) return@LaunchedEffect
        val tickMs = 50L
        val totalMs = 4200L
        while (!isPaused && slideProgress < 1f) {
            delay(tickMs)
            slideProgress = (slideProgress + tickMs.toFloat() / totalMs.toFloat()).coerceAtMost(1f)
        }
        if (!isPaused && slideProgress >= 1f) {
            if (safeIndex < slides.lastIndex) {
                slideProgress = 0f
                currentIndex = safeIndex + 1
            } else {
                isPaused = true
            }
        }
    }

    // Load thumbnail immediately and upgrade to full-res original on IO
    val thumbBitmap by produceState<Bitmap?>(initialValue = null, current.id) {
        value = PhotoThumbnailLoader.loadThumbnail(context, current.cachedThumbPath, current.archiveFileRef, current.sha256)
    }
    var fullBitmap by remember(current.id) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(current.id) {
        fullBitmap = null
        if (current.mediaType == PhotoMediaType.PHOTO) {
            val file = engine.ensureLocalOriginalForViewing(current).getOrNull()
            if (file != null) {
                fullBitmap = withContext(Dispatchers.IO) { decodeStoryBitmap(file, maxDim = 1800) }
            }
        }
    }
    val shownBitmap = fullBitmap ?: thumbBitmap

    // Subtle Ken Burns zoom while slide plays
    val kenBurnsScale by animateFloatAsState(
        targetValue = if (isPaused) 1.01f else 1.0f + slideProgress * 0.06f,
        animationSpec = tween(durationMillis = 120, easing = LinearEasing),
        label = "storyKenBurns",
    )

    val slideDateLabel = remember(current.takenDateIso) {
        formatStorySlideDate(current.takenDateIso)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        BackHandler(onBack = onDismiss)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .pointerInput(story.id, safeIndex, slides.size) {
                    detectTapGestures(
                        onTap = { tapOffset ->
                            val leftEdge = size.width * 0.33f
                            if (tapOffset.x < leftEdge) {
                                slideProgress = 0f
                                currentIndex = (safeIndex - 1).coerceAtLeast(0)
                            } else if (safeIndex < slides.lastIndex) {
                                slideProgress = 0f
                                currentIndex = safeIndex + 1
                            } else {
                                onDismiss()
                            }
                        },
                        onLongPress = {
                            isPaused = !isPaused
                        },
                    )
                },
        ) {
            // Slide visual
            if (shownBitmap != null) {
                Image(
                    bitmap = shownBitmap.asImageBitmap(),
                    contentDescription = current.caption.ifBlank { current.originalFileName },
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = kenBurnsScale
                            scaleY = kenBurnsScale
                        },
                )
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Loading memory…", color = PhotoMuted)
                }
            }

            // Top gradient scrim + segmented progress bars + story title
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Black.copy(alpha = 0.78f), Color.Transparent),
                        ),
                    )
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Segmented progress bars
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    slides.indices.forEach { idx ->
                        val frac = when {
                            idx < safeIndex -> 1f
                            idx == safeIndex -> slideProgress
                            else -> 0f
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(3.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color.White.copy(alpha = 0.28f)),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(frac.coerceIn(0f, 1f))
                                    .fillMaxHeight()
                                    .background(PhotoAmber),
                            )
                        }
                    }
                }

                // Header bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = story.title,
                            color = PhotoIvory,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${story.badge} · ${safeIndex + 1} of ${slides.size}",
                            color = PhotoIvory.copy(alpha = 0.75f),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    IconButton(
                        onClick = {
                            if (safeIndex == slides.lastIndex && slideProgress >= 1f) {
                                slideProgress = 0f
                                currentIndex = 0
                                isPaused = false
                            } else {
                                isPaused = !isPaused
                            }
                        },
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f)),
                    ) {
                        Icon(
                            imageVector = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = if (isPaused) "Resume story" else "Pause story",
                            tint = PhotoIvory,
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f)),
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close story", tint = PhotoIvory)
                    }
                }
            }

            // Bottom gradient scrim + slide date/caption + Save as Album & Open Photo actions
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.88f)),
                        ),
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (slideDateLabel.isNotBlank()) {
                    Text(
                        text = slideDateLabel,
                        color = PhotoAmber,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                val detailText = buildList {
                    if (current.caption.isNotBlank()) add(current.caption)
                    if (current.locationLabel.isNotBlank()) add(current.locationLabel)
                }.joinToString(" · ")
                if (detailText.isNotBlank()) {
                    Text(
                        text = detailText,
                        color = PhotoIvory,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (story.canSaveAsAlbum) {
                        Button(
                            onClick = {
                                if (!savedToAlbum) {
                                    savedToAlbum = true
                                    onSaveAsAlbum(story)
                                }
                            },
                            enabled = !savedToAlbum,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (savedToAlbum) PhotoSage else PhotoAmber,
                                contentColor = PhotoBg,
                                disabledContainerColor = PhotoSage.copy(alpha = 0.85f),
                                disabledContentColor = PhotoBg,
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = if (savedToAlbum) Icons.Default.Check else Icons.Default.CollectionsBookmark,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(if (savedToAlbum) "Saved as Album" else "Save as Album")
                        }
                    }
                    OutlinedButton(
                        onClick = { onOpenInLightbox(safeIndex) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.OpenInFull, contentDescription = null, tint = PhotoIvory, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Open Photo", color = PhotoIvory)
                    }
                }
            }
        }
    }
}

private fun formatStorySlideDate(takenDateIso: String): String {
    val parsed = runCatching { LocalDate.parse(takenDateIso) }.getOrNull() ?: return takenDateIso
    val pretty = parsed.format(STORY_DATE_FMT)
    val yearsAgo = (LocalDate.now(ZoneOffset.UTC).year - parsed.year).coerceAtLeast(0)
    return when (yearsAgo) {
        0 -> pretty
        1 -> "$pretty · 1 year ago"
        else -> "$pretty · $yearsAgo years ago"
    }
}

private fun decodeStoryBitmap(file: File, maxDim: Int): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
    var sample = 1
    while (longest / sample > maxDim) sample *= 2
    BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
}.getOrNull()
