package dev.draftingroom5.photos

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.draftingroom5.AppShapes
import dev.draftingroom5.AppTypography
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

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

@Composable
internal fun PhotoThumbBox(
    thumbPath: String,
    mediaType: PhotoMediaType,
    modifier: Modifier = Modifier,
) {
    val bitmap by produceState<Bitmap?>(initialValue = null, thumbPath) {
        value = withContext(Dispatchers.IO) {
            if (thumbPath.isBlank()) return@withContext null
            val f = File(thumbPath)
            if (!f.exists() || f.length() == 0L) return@withContext null
            runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
        }
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(PhotoSurfaceRaised)
            .border(1.dp, PhotoBorder, RoundedCornerShape(10.dp)),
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
                tint = PhotoMuted,
            )
        }
        if (mediaType == PhotoMediaType.VIDEO) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 5.dp, vertical = 2.dp),
            ) {
                Text("VIDEO", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}
