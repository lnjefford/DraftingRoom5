package dev.draftingroom5.photos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.draftingroom5.AppShapes
import dev.draftingroom5.AppTypography
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

internal val PhotoBgDeep = Color(0xFF080C11)
internal val PhotoBg = Color(0xFF0E141B)
internal val PhotoSurface = Color(0xFF161F2A)
internal val PhotoSurfaceRaised = Color(0xFF1E2A38)
internal val PhotoBorder = Color(0xFF2D3C4E)
internal val PhotoAmber = Color(0xFFE9B464)
internal val PhotoSage = Color(0xFF63D4A8)
internal val PhotoRose = Color(0xFFF08080)
internal val PhotoIvory = Color(0xFFF4F1EA)
internal val PhotoMuted = Color(0xFF9FB0C4)

@Composable
internal fun PhotoArchiveTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MaterialTheme.colorScheme.copy(
            primary = PhotoAmber,
            onPrimary = PhotoBg,
            secondary = PhotoSage,
            onSecondary = PhotoBg,
            background = PhotoBg,
            onBackground = PhotoIvory,
            surface = PhotoSurface,
            onSurface = PhotoIvory,
            surfaceVariant = PhotoSurfaceRaised,
            onSurfaceVariant = PhotoMuted,
            outlineVariant = PhotoBorder,
            error = PhotoRose,
        ),
        shapes = AppShapes,
        typography = AppTypography,
        content = content,
    )
}

/**
 * In-memory + disk-backed thumbnail loader with bounded Google Drive concurrency so scrolling
 * thousands of cloud-seeded photos stays smooth and caches thumbnails permanently on device.
 */
internal object PhotoThumbnailLoader {
    private val memoryCache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val driveFetchPermits = Semaphore(4)
    private val failedDriveIds = ConcurrentHashMap.newKeySet<String>()

    fun clearFailedCache() {
        failedDriveIds.clear()
    }

    suspend fun loadThumbnail(
        context: Context,
        thumbPath: String,
        fileRef: String,
        sha256: String,
    ): Bitmap? {
        val cacheKey = sha256.ifBlank { fileRef.ifBlank { thumbPath } }
        if (cacheKey.isBlank()) return null
        memoryCache.get(cacheKey)?.let { return it }

        return withContext(Dispatchers.IO) {
            // 1. Direct local thumbnail path (e.g., extracted during Takeout scan)
            if (thumbPath.isNotBlank()) {
                val local = File(thumbPath)
                if (local.exists() && local.length() > 0L) {
                    decodeSmall(local)?.let { bmp ->
                        memoryCache.put(cacheKey, bmp)
                        return@withContext bmp
                    }
                }
            }

            // 2. Cached disk thumbnail by SHA-256 / Drive file ID
            val store = PhotoArchiveStore.get(context)
            val diskKey = sha256.ifBlank { fileRef }
            val diskThumb = store.thumbFileFor(diskKey)
            if (diskThumb.exists() && diskThumb.length() > 0L) {
                decodeSmall(diskThumb)?.let { bmp ->
                    memoryCache.put(cacheKey, bmp)
                    return@withContext bmp
                }
            }

            // 3. On-demand Google Drive thumbnail fetch (for Colab-seeded or cross-device synced items)
            if (fileRef.isNotBlank() && fileRef !in failedDriveIds && store.hasDriveCredentials()) {
                val ok = driveFetchPermits.withPermit {
                    if (diskThumb.exists() && diskThumb.length() > 0L) {
                        true
                    } else {
                        PhotoDriveClient(store).downloadThumbnail(fileRef, diskThumb)
                    }
                }
                if (ok && diskThumb.exists() && diskThumb.length() > 0L) {
                    decodeSmall(diskThumb)?.let { bmp ->
                        memoryCache.put(cacheKey, bmp)
                        return@withContext bmp
                    }
                } else {
                    failedDriveIds.add(fileRef)
                }
            }
            null
        }
    }

    /**
     * Ensures a photo's thumbnail JPEG exists on local disk (fetching from Google Drive if needed)
     * so Gemini Vision can analyze cloud-seeded photos for AI Date Detective & visual tagging.
     */
    suspend fun ensureDiskThumbnail(
        context: Context,
        photo: ArchivedPhotoRecord,
    ): File? = withContext(Dispatchers.IO) {
        if (photo.cachedThumbPath.isNotBlank()) {
            val local = File(photo.cachedThumbPath)
            if (local.exists() && local.length() > 0L) return@withContext local
        }
        val store = PhotoArchiveStore.get(context)
        val diskKey = photo.sha256.ifBlank { photo.archiveFileRef }
        if (diskKey.isBlank()) return@withContext null
        val diskThumb = store.thumbFileFor(diskKey)
        if (diskThumb.exists() && diskThumb.length() > 0L) return@withContext diskThumb
        if (photo.archiveFileRef.isNotBlank() && store.hasDriveCredentials()) {
            val ok = driveFetchPermits.withPermit {
                if (diskThumb.exists() && diskThumb.length() > 0L) {
                    true
                } else {
                    PhotoDriveClient(store).downloadThumbnail(photo.archiveFileRef, diskThumb)
                }
            }
            if (ok && diskThumb.exists() && diskThumb.length() > 0L) return@withContext diskThumb
        }
        null
    }

    private fun decodeSmall(file: File): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
        var sample = 1
        while (maxDim / sample > 480) sample *= 2
        BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()
}

@Composable
internal fun PhotoThumbBox(
    thumbPath: String,
    mediaType: PhotoMediaType,
    modifier: Modifier = Modifier,
    fileRef: String = "",
    sha256: String = "",
    cornerRadius: androidx.compose.ui.unit.Dp = 10.dp,
    showBorder: Boolean = true,
) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(initialValue = null, thumbPath, fileRef, sha256) {
        value = PhotoThumbnailLoader.loadThumbnail(context, thumbPath, fileRef, sha256)
    }
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .then(if (cornerRadius > 0.dp) Modifier.clip(shape) else Modifier)
            .background(PhotoSurfaceRaised)
            .then(if (showBorder) Modifier.border(1.dp, PhotoBorder, shape) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap!!.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = if (mediaType == PhotoMediaType.VIDEO) Icons.Default.Videocam else Icons.Default.Photo,
                contentDescription = null,
                tint = PhotoMuted.copy(alpha = 0.55f),
            )
        }
        if (mediaType == PhotoMediaType.VIDEO) {
            Text(
                text = "VIDEO",
                color = PhotoIvory,
                fontSize = 8.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(3.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(PhotoBg.copy(alpha = 0.78f))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
    }
}
