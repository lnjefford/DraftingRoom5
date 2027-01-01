package dev.draftingroom5.genealogy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.draftingroom5.AppShapes
import dev.draftingroom5.AppTypography
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

internal val GenBackgroundDeep = Color(0xFF060B1A)
internal val GenBackground = Color(0xFF0B132B)
internal val GenSurface = Color(0xFF141E38)
internal val GenSurfaceRaised = Color(0xFF1B2848)
internal val GenBorder = Color(0xFF2D3E66)
internal val GenGold = Color(0xFFE8B86D)
internal val GenMint = Color(0xFF55DFB7)
internal val GenCoral = Color(0xFFFF8F90)
internal val GenIvory = Color(0xFFF5F1E8)
internal val GenMuted = Color(0xFFA7B5D1)

@Composable
internal fun GenealogyTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MaterialTheme.colorScheme.copy(
            primary = GenGold,
            onPrimary = GenBackground,
            secondary = GenMint,
            onSecondary = GenBackground,
            background = GenBackground,
            onBackground = GenIvory,
            surface = GenSurface,
            onSurface = GenIvory,
            surfaceVariant = GenSurfaceRaised,
            onSurfaceVariant = GenMuted,
            outlineVariant = GenBorder,
            error = GenCoral,
        ),
        shapes = AppShapes,
        typography = AppTypography,
        content = content,
    )
}

@Composable
internal fun GenealogyPortraitAvatar(
    initials: String,
    localPath: String = "",
    fileName: String = "",
    photosFolderUri: String? = null,
    size: Dp = 44.dp,
    highlighted: Boolean = false,
) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(initialValue = null, localPath, fileName, photosFolderUri) {
        value = loadGenealogyBitmap(context, localPath, fileName, photosFolderUri, maxDim = 256)
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(
                Brush.radialGradient(listOf(GenSurfaceRaised, GenBackground)),
            )
            .border(
                width = if (highlighted) 2.dp else 1.2.dp,
                color = if (highlighted) GenGold else GenGold.copy(alpha = 0.55f),
                shape = CircleShape,
            ),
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
            Text(
                text = initials,
                color = GenGold,
                fontSize = (size.value * 0.34f).sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

internal suspend fun loadGenealogyBitmap(
    context: Context,
    localPath: String,
    fileName: String,
    photosFolderUri: String?,
    maxDim: Int = 512,
): Bitmap? = withContext(Dispatchers.IO) {
    if (localPath.isNotBlank()) {
        val f = File(localPath)
        if (f.isFile) return@withContext decodeSampledFile(f, maxDim)
    }
    if (fileName.isNotBlank() && !photosFolderUri.isNullOrBlank()) {
        return@withContext runCatching {
            val treeUri = Uri.parse(photosFolderUri)
            val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            )

            fun findInFolder(parentDocId: String): Pair<String?, List<String>> {
                val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
                var matched: String? = null
                val subFolders = mutableListOf<String>()
                context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0) ?: continue
                        val name = c.getString(1).orEmpty()
                        val mime = c.getString(2).orEmpty()
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (name.equals("Photos", ignoreCase = true) || name.equals("Media", ignoreCase = true)) {
                                subFolders.add(id)
                            }
                        } else if (name.equals(fileName, ignoreCase = true)) {
                            matched = id
                            break
                        }
                    }
                }
                return matched to subFolders
            }

            val (rootMatch, photoSubfolders) = findInFolder(rootDocId)
            val targetId = rootMatch ?: photoSubfolders.firstNotNullOfOrNull { subId ->
                findInFolder(subId).first
            } ?: return@runCatching null

            val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, targetId)
            context.contentResolver.openInputStream(fileUri)?.use { stream ->
                val bytes = stream.readBytes()
                decodeSampledBytes(bytes, maxDim)
            }
        }.getOrNull()
    }
    null
}

private fun decodeSampledFile(file: File, maxDim: Int): Bitmap? {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, opts)
    opts.inSampleSize = computeSampleSize(opts.outWidth, opts.outHeight, maxDim)
    opts.inJustDecodeBounds = false
    return BitmapFactory.decodeFile(file.absolutePath, opts)
}

private fun decodeSampledBytes(bytes: ByteArray, maxDim: Int): Bitmap? {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    opts.inSampleSize = computeSampleSize(opts.outWidth, opts.outHeight, maxDim)
    opts.inJustDecodeBounds = false
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}

private fun computeSampleSize(width: Int, height: Int, maxDim: Int): Int {
    var sample = 1
    var w = width
    var h = height
    while (w / 2 >= maxDim && h / 2 >= maxDim) {
        w /= 2
        h /= 2
        sample *= 2
    }
    return sample
}
