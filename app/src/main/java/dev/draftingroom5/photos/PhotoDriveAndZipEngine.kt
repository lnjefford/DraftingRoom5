package dev.draftingroom5.photos

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import dev.draftingroom5.genealogy.extractDriveFolderId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext

internal data class DriveFileItem(
    val id: String,
    val name: String,
    val mimeType: String,
    val sizeBytes: Long = 0L,
)

/**
 * Direct Google Drive REST API v3 client for Photo Archive intake & canonical archive writes.
 * Supports shared folders (supportsAllDrives=true), resumable uploads for large original-quality
 * videos/photos, canonical album.md / album.json / index.json upserts, and safe Drive Trash.
 */
internal class PhotoDriveClient(private val store: PhotoArchiveStore) {

    companion object {
        private const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private const val MULTIPART_THRESHOLD_BYTES = 4L * 1024L * 1024L
        private const val DRIVE_QUERY_FLAGS = "supportsAllDrives=true&includeItemsFromAllDrives=true"
    }

    private fun validAccessToken(): String {
        val cfg = store.loadDriveCredentials()
            ?: error("Google Drive is not connected. Open App Settings from the menu and tap Sign in with Google.")
        if (cfg.isNativeSignIn) {
            return dev.draftingroom5.GoogleDriveNativeAuth.getFreshAccessTokenBlocking(
                context = store.context,
                store = store.driveCredentialStore(),
            )
        }
        val now = System.currentTimeMillis()
        if (cfg.accessToken.isNotBlank() && (cfg.accessTokenExpiresAtMillis == 0L || cfg.accessTokenExpiresAtMillis > now + 60_000L)) {
            return cfg.accessToken
        }
        require(cfg.refreshToken.isNotBlank() && cfg.clientId.isNotBlank()) {
            "Google Drive sign-in expired. Open App Settings from the menu and tap Sign in with Google."
        }
        val body = buildString {
            append("grant_type=refresh_token")
            append("&client_id=").append(enc(cfg.clientId))
            if (cfg.clientSecret.isNotBlank()) append("&client_secret=").append(enc(cfg.clientSecret))
            append("&refresh_token=").append(enc(cfg.refreshToken))
        }
        val conn = (URL("https://oauth2.googleapis.com/token").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) error("Google OAuth refresh failed (HTTP $code): ${text.take(180)}")
            val obj = JSONObject(text)
            val newToken = obj.getString("access_token")
            val expiresIn = obj.optLong("expires_in", 3500L)
            store.saveDriveCredentials(cfg.copy(accessToken = newToken, accessTokenExpiresAtMillis = now + expiresIn * 1000L))
            return newToken
        } finally {
            conn.disconnect()
        }
    }

    fun listZipFilesInFolder(folderRef: String): List<DriveFileItem> {
        val folderId = extractDriveFolderId(folderRef)
        require(folderId.isNotBlank()) { "Drive folder ID is missing." }
        val token = validAccessToken()
        val q = "'$folderId' in parents and trashed = false and mimeType != '$FOLDER_MIME'"
        val out = mutableListOf<DriveFileItem>()
        var pageToken: String? = null
        do {
            val url = buildString {
                append("https://www.googleapis.com/drive/v3/files?q=").append(enc(q))
                append("&fields=nextPageToken,files(id,name,mimeType,size)&pageSize=100&orderBy=createdTime&")
                append(DRIVE_QUERY_FLAGS)
                if (!pageToken.isNullOrBlank()) append("&pageToken=").append(enc(pageToken))
            }
            val obj = JSONObject(apiGet(token, url))
            val arr = obj.optJSONArray("files") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val f = arr.optJSONObject(i) ?: continue
                val name = f.optString("name")
                if (name.endsWith(".zip", ignoreCase = true)) {
                    out.add(
                        DriveFileItem(
                            id = f.getString("id"),
                            name = name,
                            mimeType = f.optString("mimeType", "application/zip"),
                            sizeBytes = f.optString("size").toLongOrNull() ?: 0L,
                        ),
                    )
                }
            }
            pageToken = obj.optString("nextPageToken").takeIf { it.isNotBlank() }
        } while (pageToken != null)
        return out
    }

    fun downloadFileToDisk(
        fileId: String,
        destination: File,
        onProgress: (Long) -> Unit = {},
    ) {
        val token = validAccessToken()
        val url = "https://www.googleapis.com/drive/v3/files/${enc(fileId)}?alt=media&supportsAllDrives=true"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 90_000
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
        }
        try {
            if (conn.responseCode !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                error("Drive download failed (HTTP ${conn.responseCode}): ${err.take(180)}")
            }
            destination.parentFile?.mkdirs()
            val temp = File(destination.parentFile, "${destination.name}.part")
            var total = 0L
            conn.inputStream.use { input ->
                FileOutputStream(temp).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        total += n
                        onProgress(total)
                    }
                }
            }
            if (destination.exists()) destination.delete()
            check(temp.renameTo(destination)) { "Could not finalize downloaded Takeout archive." }
        } finally {
            conn.disconnect()
        }
    }

    fun downloadTextFileByName(folderRef: String, fileName: String): Pair<String, String>? {
        val folderId = extractDriveFolderId(folderRef)
        if (folderId.isBlank()) return null
        val token = validAccessToken()
        val existingId = findFileByName(token, fileName, folderId) ?: return null
        val url = "https://www.googleapis.com/drive/v3/files/${enc(existingId)}?alt=media&supportsAllDrives=true"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
        }
        return try {
            if (conn.responseCode !in 200..299) return null
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            existingId to text
        } finally {
            conn.disconnect()
        }
    }

    fun findOrCreateFolder(name: String, parentFolderRef: String): String {
        val parentId = extractDriveFolderId(parentFolderRef)
        require(parentId.isNotBlank()) { "Parent Drive folder ID is missing." }
        val token = validAccessToken()
        findFolderByName(token, name, parentId)?.let { return it }
        val meta = JSONObject().apply {
            put("name", name)
            put("mimeType", FOLDER_MIME)
            put("parents", JSONArray().put(parentId))
        }
        val conn = (URL("https://www.googleapis.com/drive/v3/files?fields=id&supportsAllDrives=true").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        }
        try {
            conn.outputStream.use { it.write(meta.toString().toByteArray(Charsets.UTF_8)) }
            val text = (if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (conn.responseCode !in 200..299) error("Could not create Drive folder '$name' (HTTP ${conn.responseCode}): ${text.take(160)}")
            return JSONObject(text).getString("id")
        } finally {
            conn.disconnect()
        }
    }

    fun upsertTextFile(parentFolderId: String, fileName: String, mimeType: String, text: String): String {
        val token = validAccessToken()
        val bytes = text.toByteArray(Charsets.UTF_8)
        val existingId = findFileByName(token, fileName, parentFolderId)
        return if (existingId != null) {
            updateFileMedia(token, existingId, mimeType, bytes)
            existingId
        } else {
            uploadMultipart(token, parentFolderId, fileName, mimeType, bytes)
        }
    }

    fun uploadStream(
        parentFolderId: String,
        fileName: String,
        mimeType: String,
        contentLength: Long,
        streamProvider: () -> InputStream,
    ): String {
        val token = validAccessToken()
        val existingId = findFileByName(token, fileName, parentFolderId)
        if (existingId != null) return existingId
        return if (contentLength in 1..MULTIPART_THRESHOLD_BYTES) {
            val bytes = streamProvider().use { it.readBytes() }
            uploadMultipart(token, parentFolderId, fileName, mimeType, bytes)
        } else {
            uploadResumable(token, parentFolderId, fileName, mimeType, contentLength, streamProvider)
        }
    }

    fun trashFile(fileId: String): Boolean = runCatching {
        val token = validAccessToken()
        val conn = (URL("https://www.googleapis.com/drive/v3/files/${enc(fileId)}?supportsAllDrives=true").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            requestMethod = "PATCH"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        }
        try {
            conn.outputStream.use { it.write("""{"trashed":true}""".toByteArray(Charsets.UTF_8)) }
            conn.responseCode in 200..299 || conn.responseCode == 404
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(false)

    fun moveAndRenameFile(
        fileId: String,
        oldParentId: String,
        newParentId: String,
        newName: String,
    ) {
        val token = validAccessToken()
        val query = buildString {
            append("supportsAllDrives=true&fields=id")
            if (newParentId.isNotBlank() && newParentId != oldParentId) {
                append("&addParents=${enc(newParentId)}")
                if (oldParentId.isNotBlank()) {
                    append("&removeParents=${enc(oldParentId)}")
                }
            }
        }
        val conn = (URL("https://www.googleapis.com/drive/v3/files/${enc(fileId)}?$query").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            requestMethod = "PATCH"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        }
        try {
            val payload = JSONObject().put("name", newName).toString().toByteArray(Charsets.UTF_8)
            conn.outputStream.use { it.write(payload) }
            if (conn.responseCode !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                error("Drive move/rename failed for '$newName' (HTTP ${conn.responseCode}): ${err.take(180)}")
            }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Fetches a lightweight thumbnail from Google Drive (via thumbnailLink resized to 480px,
     * falling back to scaled image bytes if thumbnailLink is not yet generated) and writes it
     * atomically to [destFile].
     */
    fun downloadThumbnail(fileId: String, destFile: File): Boolean = runCatching {
        if (fileId.isBlank()) return@runCatching false
        if (destFile.exists() && destFile.length() > 0L) return@runCatching true
        val token = validAccessToken()
        val metaUrl = "https://www.googleapis.com/drive/v3/files/${enc(fileId)}?fields=thumbnailLink,mimeType,size&supportsAllDrives=true"
        val meta = JSONObject(apiGet(token, metaUrl))
        val rawLink = meta.optString("thumbnailLink").trim()
        val mime = meta.optString("mimeType")
        val sizeBytes = meta.optString("size").toLongOrNull() ?: 0L

        destFile.parentFile?.mkdirs()
        val tmp = File(destFile.parentFile, "${destFile.name}.tmp")

        if (rawLink.isNotBlank()) {
            val sizedLink = rawLink.replace(Regex("=s\\d+"), "=s480")
            val downloaded = fetchUrlBytes(sizedLink, token) ?: fetchUrlBytes(sizedLink, null)
            if (downloaded != null && downloaded.isNotEmpty()) {
                tmp.writeBytes(downloaded)
                if (tmp.renameTo(destFile)) return@runCatching true
                tmp.copyTo(destFile, overwrite = true)
                tmp.delete()
                return@runCatching destFile.exists() && destFile.length() > 0L
            }
        }

        // Fallback for freshly uploaded images where Drive hasn't generated thumbnailLink yet
        if (mime.startsWith("image/") && sizeBytes in 1L..(12L * 1024L * 1024L)) {
            val mediaUrl = "https://www.googleapis.com/drive/v3/files/${enc(fileId)}?alt=media&supportsAllDrives=true"
            val bytes = fetchUrlBytes(mediaUrl, token) ?: return@runCatching false
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
            var sample = 1
            while (maxDim / sample > 480) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return@runCatching false
            try {
                FileOutputStream(tmp).use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 82, out) }
            } finally {
                bmp.recycle()
            }
            if (tmp.renameTo(destFile)) return@runCatching true
            tmp.copyTo(destFile, overwrite = true)
            tmp.delete()
            return@runCatching destFile.exists() && destFile.length() > 0L
        }
        false
    }.getOrDefault(false)

    private fun fetchUrlBytes(url: String, bearerToken: String?): ByteArray? = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 25_000
            requestMethod = "GET"
            instanceFollowRedirects = true
            if (!bearerToken.isNullOrBlank()) {
                setRequestProperty("Authorization", "Bearer $bearerToken")
            }
        }
        try {
            if (conn.responseCode !in 200..299) return@runCatching null
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun uploadMultipart(
        token: String,
        parentFolderId: String,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
    ): String {
        val boundary = "dr5photo_${UUID.randomUUID().toString().replace("-", "")}"
        val metadata = JSONObject().apply {
            put("name", fileName)
            put("parents", JSONArray().put(parentFolderId))
        }.toString()
        val payload = ByteArrayOutputStream(bytes.size + 512).apply {
            write("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n".toByteArray(Charsets.UTF_8))
            write(metadata.toByteArray(Charsets.UTF_8))
            write("\r\n--$boundary\r\nContent-Type: $mimeType\r\n\r\n".toByteArray(Charsets.UTF_8))
            write(bytes)
            write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
        }.toByteArray()

        val conn = (URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart&fields=id&supportsAllDrives=true").openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
        }
        try {
            conn.outputStream.use { it.write(payload) }
            val text = (if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (conn.responseCode !in 200..299) error("Drive upload failed for '$fileName' (HTTP ${conn.responseCode}): ${text.take(180)}")
            return JSONObject(text).getString("id")
        } finally {
            conn.disconnect()
        }
    }

    private fun uploadResumable(
        token: String,
        parentFolderId: String,
        fileName: String,
        mimeType: String,
        contentLength: Long,
        streamProvider: () -> InputStream,
    ): String {
        val metadata = JSONObject().apply {
            put("name", fileName)
            put("parents", JSONArray().put(parentFolderId))
        }.toString().toByteArray(Charsets.UTF_8)

        val initConn = (URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id&supportsAllDrives=true").openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("X-Upload-Content-Type", mimeType)
            if (contentLength > 0L) setRequestProperty("X-Upload-Content-Length", contentLength.toString())
        }
        val uploadSessionUrl = try {
            initConn.outputStream.use { it.write(metadata) }
            if (initConn.responseCode !in 200..299) {
                val err = initConn.errorStream?.bufferedReader()?.readText().orEmpty()
                error("Could not start resumable upload for '$fileName' (HTTP ${initConn.responseCode}): ${err.take(180)}")
            }
            initConn.getHeaderField("Location") ?: error("Drive did not return an upload session URL for '$fileName'.")
        } finally {
            initConn.disconnect()
        }

        val putConn = (URL(uploadSessionUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 180_000
            requestMethod = "PUT"
            doOutput = true
            setRequestProperty("Content-Type", mimeType)
            if (contentLength > 0L) setFixedLengthStreamingMode(contentLength) else setChunkedStreamingMode(256 * 1024)
        }
        try {
            streamProvider().use { input ->
                putConn.outputStream.use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                    }
                }
            }
            val text = (if (putConn.responseCode in 200..299) putConn.inputStream else putConn.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (putConn.responseCode !in 200..299) error("Drive resumable upload failed for '$fileName' (HTTP ${putConn.responseCode}): ${text.take(180)}")
            return JSONObject(text).getString("id")
        } finally {
            putConn.disconnect()
        }
    }

    private fun updateFileMedia(token: String, fileId: String, mimeType: String, bytes: ByteArray) {
        val conn = (URL("https://www.googleapis.com/upload/drive/v3/files/${enc(fileId)}?uploadType=media&supportsAllDrives=true").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            requestMethod = "PATCH"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", mimeType)
        }
        try {
            conn.outputStream.use { it.write(bytes) }
            if (conn.responseCode !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                error("Drive file update failed (HTTP ${conn.responseCode}): ${err.take(180)}")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun findFolderByName(token: String, name: String, parentId: String): String? {
        val escaped = name.replace("'", "\\'")
        val q = "mimeType = '$FOLDER_MIME' and trashed = false and name = '$escaped' and '$parentId' in parents"
        val url = "https://www.googleapis.com/drive/v3/files?q=${enc(q)}&fields=files(id)&pageSize=5&$DRIVE_QUERY_FLAGS"
        val arr = JSONObject(apiGet(token, url)).optJSONArray("files") ?: return null
        return arr.optJSONObject(0)?.optString("id")?.takeIf { it.isNotBlank() }
    }

    private fun findFileByName(token: String, name: String, parentId: String): String? {
        val escaped = name.replace("'", "\\'")
        val q = "mimeType != '$FOLDER_MIME' and trashed = false and name = '$escaped' and '$parentId' in parents"
        val url = "https://www.googleapis.com/drive/v3/files?q=${enc(q)}&fields=files(id)&pageSize=5&$DRIVE_QUERY_FLAGS"
        val arr = JSONObject(apiGet(token, url)).optJSONArray("files") ?: return null
        return arr.optJSONObject(0)?.optString("id")?.takeIf { it.isNotBlank() }
    }

    private fun apiGet(token: String, url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 25_000
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
        }
        try {
            val text = (if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (conn.responseCode !in 200..299) error("Drive API error (HTTP ${conn.responseCode}): ${text.take(180)}")
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
}

/**
 * Coordinates scanning Google Takeout ZIP archives (from Google Drive or local SAF folders/files),
 * enforcing per-source start-date cutoffs, SHA-256 deduplication, thumbnail extraction,
 * bulk-seed importing (for Shared Family account), and committing triaged keepers into
 * the canonical Family Archive (YYYY/AlbumFolder/ + album.md + album.json + index.json).
 */
internal class PhotoArchiveEngine(
    private val context: Context,
    private val store: PhotoArchiveStore = PhotoArchiveStore.get(context),
) {
    private val appContext = context.applicationContext
    private val drive = PhotoDriveClient(store)

    suspend fun syncIndexFromArchive(): Result<PhotoArchiveIndex> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = store.loadConfig()
            val target = cfg.archiveTarget
            require(target.isConfigured) { "Set your Family Archive folder in Photos settings first." }
            val remoteRaw = when (target.locationKind) {
                PhotoLocationKind.GOOGLE_DRIVE_FOLDER ->
                    drive.downloadTextFileByName(target.folderRef, PhotoArchiveCodec.INDEX_FILE_NAME)?.second
                PhotoLocationKind.DEVICE_FOLDER ->
                    readSafChildText(Uri.parse(target.folderRef), PhotoArchiveCodec.INDEX_FILE_NAME)
            }
            val current = store.loadIndex()
            val merged = if (remoteRaw != null) {
                mergeIndices(current, PhotoArchiveCodec.decodeArchiveIndex(remoteRaw))
            } else {
                current
            }
            val saved = store.saveIndex(merged)
            store.saveConfig(cfg.copy(lastIndexSyncedAtMillis = System.currentTimeMillis()))
            saved
        }
    }

    suspend fun pushIndexAndAlbumDocs(
        index: PhotoArchiveIndex,
        albumIdsToWrite: Set<String> = emptySet(),
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = store.loadConfig()
            val target = cfg.archiveTarget
            require(target.isConfigured) { "Set your Family Archive folder in Photos settings first." }
            val updatedAlbums = index.albums.toMutableList()
            for (i in updatedAlbums.indices) {
                val album = updatedAlbums[i]
                if (albumIdsToWrite.isNotEmpty() && album.id !in albumIdsToWrite) continue
                val albumPhotos = index.photos.filter { it.albumId == album.id }
                val folderRef = ensureAlbumFolder(target, album)
                val updatedAlbum = album.copy(archiveFolderRef = folderRef, updatedAtMillis = System.currentTimeMillis())
                updatedAlbums[i] = updatedAlbum
                writeTextToFolder(target.locationKind, folderRef, PhotoArchiveCodec.ALBUM_MD_FILE_NAME, "text/markdown", PhotoArchiveCodec.renderAlbumMarkdown(updatedAlbum, albumPhotos))
                writeTextToFolder(target.locationKind, folderRef, PhotoArchiveCodec.ALBUM_JSON_FILE_NAME, "application/json", PhotoArchiveCodec.encodeAlbumJson(updatedAlbum, albumPhotos))
            }
            val finalIndex = store.saveIndex(index.copy(albums = updatedAlbums))
            writeTextToFolder(
                target.locationKind,
                target.folderRef,
                PhotoArchiveCodec.INDEX_FILE_NAME,
                "application/json",
                PhotoArchiveCodec.encodeArchiveIndex(finalIndex),
            )
            store.saveConfig(cfg.copy(lastIndexSyncedAtMillis = System.currentTimeMillis()))
            Unit
        }
    }

    suspend fun scanSource(
        sourceId: String,
        onStatus: (String) -> Unit = {},
    ): TakeoutScanSummary = withContext(Dispatchers.IO) {
        val cfg = store.loadConfig()
        val source = cfg.sources.firstOrNull { it.id == sourceId }
            ?: return@withContext TakeoutScanSummary("Unknown source", error = "Source was not found.")
        if (!source.isConfigured) {
            return@withContext TakeoutScanSummary(source.label, error = "Add a folder for ${source.label} in Photos settings first.")
        }
        if (source.mode == PhotoSourceMode.BULK_ARCHIVE && !cfg.archiveTarget.isConfigured) {
            return@withContext TakeoutScanSummary(source.label, error = "Configure your Family Archive folder before bulk importing ${source.label}.")
        }
        try {
            onStatus("Checking ${source.label} for Google Takeout ZIP files…")
            when (source.locationKind) {
                PhotoLocationKind.GOOGLE_DRIVE_FOLDER -> scanDriveSource(source, cfg, onStatus)
                PhotoLocationKind.DEVICE_FOLDER -> scanDeviceFolderSource(source, cfg, onStatus)
            }
        } catch (err: Exception) {
            TakeoutScanSummary(source.label, error = err.message ?: "Scan failed.")
        }
    }

    suspend fun importLocalTakeoutZip(
        sourceId: String,
        zipUri: Uri,
        displayName: String,
        onStatus: (String) -> Unit = {},
    ): TakeoutScanSummary = withContext(Dispatchers.IO) {
        val cfg = store.loadConfig()
        val source = cfg.sources.firstOrNull { it.id == sourceId }
            ?: return@withContext TakeoutScanSummary("Local ZIP", error = "Source not found.")
        if (source.mode == PhotoSourceMode.BULK_ARCHIVE && !cfg.archiveTarget.isConfigured) {
            return@withContext TakeoutScanSummary(source.label, error = "Configure your Family Archive folder before bulk importing.")
        }
        try {
            val zipKey = "local:${displayName.lowercase(Locale.ROOT)}"
            val localFile = store.stagedZipFileFor(zipKey)
            onStatus("Copying $displayName into temporary staging…")
            appContext.contentResolver.openInputStream(zipUri)?.use { input ->
                FileOutputStream(localFile).use { output -> input.copyTo(output, bufferSize = 64 * 1024) }
            } ?: error("Could not read selected ZIP file.")
            val result = processZipFile(
                source = source,
                archiveTarget = cfg.archiveTarget,
                zipFile = localFile,
                zipKey = zipKey,
                zipName = displayName,
                driveFileId = null,
                onStatus = onStatus,
            )
            if (source.mode == PhotoSourceMode.BULK_ARCHIVE) {
                store.cleanupStagedZip(zipKey)
            }
            result
        } catch (err: Exception) {
            TakeoutScanSummary(source.label, error = err.message ?: "Could not import Takeout ZIP.")
        }
    }

    /**
     * Commits every triaged item (KEEP -> archive untouched original + update album.md/album.json/index.json;
     * SKIP -> record hash in skippedHashes so it never returns).
     */
    suspend fun commitTriagedDecisions(
        onStatus: (String) -> Unit = {},
    ): ArchiveCommitSummary = withContext(Dispatchers.IO) {
        val cfg = store.loadConfig()
        val target = cfg.archiveTarget
        if (!target.isConfigured) {
            return@withContext ArchiveCommitSummary(error = "Configure your Family Archive folder in Photos settings first.")
        }
        val queue = store.loadIntakeQueue()
        val keeps = queue.filter { it.decision == PhotoTriageDecision.KEEP }
        val skips = queue.filter { it.decision == PhotoTriageDecision.SKIP }
        if (keeps.isEmpty() && skips.isEmpty()) {
            return@withContext ArchiveCommitSummary()
        }

        var index = store.loadIndex()
        val albumsById = index.albums.associateByTo(LinkedHashMap()) { it.id }
        val archivedPhotos = index.photos.toMutableList()
        val knownHashes = index.knownArchivedHashes().toMutableSet()
        val skippedHashes = index.skippedHashes.toMutableSet()
        val touchedAlbumIds = LinkedHashSet<String>()
        val completedItemIds = HashSet<String>()
        var archivedCount = 0
        var failedCount = 0
        var lastError: String? = null

        // Record all skipped hashes immediately
        for (skip in skips) {
            skippedHashes.add(skip.sha256)
            completedItemIds.add(skip.id)
        }

        // Group keepers by source ZIP so each ZIP is opened once
        val keepsByZip = keeps.groupBy { it.sourceZipKey }
        val zipCount = keepsByZip.size
        var zipIdx = 0
        for ((zipKey, items) in keepsByZip) {
            coroutineContext.ensureActive()
            zipIdx++
            val localZip = ensureZipAvailableLocally(zipKey, items.first(), cfg, onStatus)
            if (localZip == null || !localZip.exists()) {
                failedCount += items.size
                lastError = "Could not locate Takeout ZIP ${items.first().sourceZipName}."
                continue
            }
            try {
                ZipFile(localZip).use { zf ->
                    for ((idx, item) in items.withIndex()) {
                        coroutineContext.ensureActive()
                        if (item.sha256 in knownHashes) {
                            completedItemIds.add(item.id)
                            continue
                        }
                        onStatus("Archiving ${idx + 1} of ${items.size} (ZIP $zipIdx/$zipCount): ${item.originalFileName}")
                        val entry = zf.getEntry(item.zipEntryPath)
                        if (entry == null) {
                            failedCount++
                            lastError = "Entry ${item.originalFileName} not found in ${item.sourceZipName}."
                            continue
                        }
                        try {
                            val album = resolveOrCreateAlbum(item, albumsById)
                            val albumFolderRef = ensureAlbumFolder(target, album)
                            val updatedAlbum = album.copy(archiveFolderRef = albumFolderRef)
                            albumsById[updatedAlbum.id] = updatedAlbum

                            val canonicalName = PhotoArchiveCodec.buildCanonicalArchiveFileName(item.takenAtMillis, item.originalFileName)
                            val fileRef = uploadOriginalFromZip(target, albumFolderRef, canonicalName, item.mimeType, entry, zf)
                            val relPath = "${PhotoArchiveCodec.archiveYearFolderName(updatedAlbum.year)}/${updatedAlbum.folderName}/$canonicalName"
                            val archived = ArchivedPhotoRecord(
                                sha256 = item.sha256,
                                archiveRelPath = relPath,
                                archiveFileRef = fileRef,
                                originalFileName = item.originalFileName,
                                mimeType = item.mimeType,
                                mediaType = item.mediaType,
                                sizeBytes = item.sizeBytes,
                                takenAtMillis = item.takenAtMillis,
                                takenDateIso = item.takenDateIso,
                                sourceLabel = item.sourceLabel,
                                albumId = updatedAlbum.id,
                                albumTitle = updatedAlbum.title,
                                latitude = item.latitude,
                                longitude = item.longitude,
                                locationLabel = item.locationLabel,
                                caption = item.effectiveCaption,
                                tags = if (item.takenDateIso.isBlank()) (item.effectiveTags + "needs-date-review").distinct() else item.effectiveTags,
                                peopleTags = item.peopleTags,
                                aiSummary = item.aiCaption,
                                cachedThumbPath = item.cachedThumbPath,
                            )
                            archivedPhotos.add(archived)
                            knownHashes.add(item.sha256)
                            touchedAlbumIds.add(updatedAlbum.id)
                            completedItemIds.add(item.id)
                            archivedCount++
                        } catch (err: Exception) {
                            failedCount++
                            lastError = err.message ?: "Upload failed for ${item.originalFileName}."
                        }
                    }
                }
            } catch (err: Exception) {
                failedCount += items.size
                lastError = err.message ?: "Failed reading ${items.first().sourceZipName}."
            }
        }

        // Recompute album date ranges & cover photos for touched albums
        for (albumId in touchedAlbumIds) {
            val album = albumsById[albumId] ?: continue
            val members = archivedPhotos.filter { it.albumId == albumId }.sortedWith(
                compareBy<ArchivedPhotoRecord> { it.takenAtMillis }.thenBy { it.originalFileName },
            )
            if (members.isNotEmpty()) {
                val dated = members.filter { it.takenDateIso.isNotBlank() }
                val allTags = (album.tags + members.flatMap { it.tags }).distinct().take(12)
                albumsById[albumId] = album.copy(
                    startDateIso = dated.firstOrNull()?.takenDateIso.orEmpty(),
                    endDateIso = dated.lastOrNull()?.takenDateIso.orEmpty(),
                    coverPhotoId = album.coverPhotoId.ifBlank { members.first().id },
                    tags = allTags,
                    updatedAtMillis = System.currentTimeMillis(),
                )
            }
        }

        val remainingQueue = queue.filterNot { it.id in completedItemIds }
        store.saveIntakeQueue(remainingQueue)

        // Clean up cached staging ZIPs that have zero remaining pending items
        val stillNeededZips = remainingQueue.mapTo(HashSet()) { it.sourceZipKey }
        for (zipKey in keepsByZip.keys + skips.map { it.sourceZipKey }) {
            if (zipKey !in stillNeededZips) {
                store.cleanupStagedZip(zipKey)
            }
        }

        index = store.saveIndex(
            index.copy(
                albums = albumsById.values.toList(),
                photos = archivedPhotos,
                skippedHashes = skippedHashes,
            ),
        )

        if (archivedCount > 0 || skips.isNotEmpty()) {
            onStatus("Writing album.md, album.json, and index.json to Family Archive…")
            pushIndexAndAlbumDocs(index, touchedAlbumIds)
        }

        ArchiveCommitSummary(
            archivedCount = archivedCount,
            skippedCount = skips.size,
            failedCount = failedCount,
            albumsUpdated = touchedAlbumIds.size,
            error = lastError,
        )
    }

    /**
     * Updates an archived photo's metadata and optional capture date. When an undated item in
     * "Needs Date Review" is assigned a real date (YYYY-MM-DD), moves and renames the file in
     * Google Drive to its proper YYYY/YYYY-MM album folder and syncs index.json + album.md.
     */
    suspend fun updateArchivedPhotoMetadataAndDate(
        photo: ArchivedPhotoRecord,
        newTakenDateIso: String,
        caption: String,
        location: String,
        tags: List<String>,
        people: List<String>,
        requestedAlbumId: String,
    ): Result<PhotoArchiveIndex> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = store.loadConfig()
            val target = cfg.archiveTarget
            val currentIndex = store.loadIndex()
            val albumsById = currentIndex.albums.associateByTo(LinkedHashMap()) { it.id }

            val cleanDateIso = newTakenDateIso.trim()
            val parsedMillis = if (cleanDateIso.isNotBlank()) {
                PhotoArchiveCodec.isoDateToEpochMillis(cleanDateIso)
                    ?: error("Use YYYY-MM-DD format for the capture date.")
            } else {
                0L
            }
            val finalDateIso = if (parsedMillis > 0L) cleanDateIso else ""
            val finalMillis = if (cleanDateIso == photo.takenDateIso && photo.takenAtMillis > 0L) photo.takenAtMillis else parsedMillis

            val oldAlbum = albumsById[photo.albumId]
            val userPickedDifferentAlbum = requestedAlbumId.isNotBlank() && requestedAlbumId != photo.albumId

            var destAlbum: PhotoAlbumRecord = when {
                userPickedDifferentAlbum && albumsById[requestedAlbumId] != null -> albumsById.getValue(requestedAlbumId)
                (oldAlbum == null || oldAlbum.year <= 0) && finalDateIso.isNotBlank() -> {
                    val (year, title) = PhotoArchiveCodec.defaultMonthlyAlbumTitle(finalDateIso)
                    albumsById.values.firstOrNull { it.year == year && it.title.equals(title, ignoreCase = true) }
                        ?: PhotoAlbumRecord(
                            title = title,
                            folderName = PhotoArchiveCodec.buildAlbumFolderName(year, title, finalDateIso),
                            year = year,
                            startDateIso = finalDateIso,
                            endDateIso = finalDateIso,
                        ).also { albumsById[it.id] = it }
                }
                oldAlbum != null -> oldAlbum
                else -> {
                    val (year, title) = PhotoArchiveCodec.defaultMonthlyAlbumTitle(finalDateIso)
                    albumsById.values.firstOrNull { it.year == year && it.title.equals(title, ignoreCase = true) }
                        ?: PhotoAlbumRecord(
                            title = title,
                            folderName = PhotoArchiveCodec.buildAlbumFolderName(year, title, finalDateIso),
                            year = year,
                            startDateIso = finalDateIso,
                            endDateIso = finalDateIso,
                        ).also { albumsById[it.id] = it }
                }
            }

            val canonicalName = PhotoArchiveCodec.buildCanonicalArchiveFileName(finalMillis, photo.originalFileName)
            var nextRelPath = photo.archiveRelPath

            val folderOrNameChanged = destAlbum.id != photo.albumId ||
                photo.archiveRelPath.substringAfterLast('/') != canonicalName

            if (target.isConfigured && target.locationKind == PhotoLocationKind.GOOGLE_DRIVE_FOLDER &&
                photo.archiveFileRef.isNotBlank() && folderOrNameChanged
            ) {
                val destFolderRef = ensureAlbumFolder(target, destAlbum)
                destAlbum = destAlbum.copy(archiveFolderRef = destFolderRef)
                albumsById[destAlbum.id] = destAlbum
                val oldFolderRef = oldAlbum?.archiveFolderRef.orEmpty()
                drive.moveAndRenameFile(
                    fileId = photo.archiveFileRef,
                    oldParentId = oldFolderRef,
                    newParentId = destFolderRef,
                    newName = canonicalName,
                )
                nextRelPath = "${PhotoArchiveCodec.archiveYearFolderName(destAlbum.year)}/${destAlbum.folderName}/$canonicalName"
            } else if (destAlbum.id != photo.albumId) {
                nextRelPath = "${PhotoArchiveCodec.archiveYearFolderName(destAlbum.year)}/${destAlbum.folderName}/$canonicalName"
            }

            val cleanedTags = if (finalDateIso.isNotBlank()) {
                tags.filterNot { it.equals("needs-date-review", ignoreCase = true) }
            } else {
                tags
            }

            val updatedPhoto = photo.copy(
                takenAtMillis = finalMillis,
                takenDateIso = finalDateIso,
                caption = caption,
                locationLabel = location,
                tags = cleanedTags,
                peopleTags = people,
                albumId = destAlbum.id,
                albumTitle = destAlbum.title,
                archiveRelPath = nextRelPath,
            )

            val updatedPhotos = currentIndex.photos.map { if (it.id == photo.id) updatedPhoto else it }
            val touched = linkedSetOf<String>()
            if (photo.albumId.isNotBlank()) touched.add(photo.albumId)
            touched.add(destAlbum.id)

            for (albumId in touched.toList()) {
                val alb = albumsById[albumId] ?: continue
                val members = updatedPhotos.filter { it.albumId == albumId }.sortedWith(
                    compareBy<ArchivedPhotoRecord> { it.takenAtMillis }.thenBy { it.originalFileName },
                )
                if (members.isEmpty() && alb.year <= 0) {
                    albumsById.remove(albumId)
                    touched.remove(albumId)
                } else if (members.isNotEmpty()) {
                    val dated = members.filter { it.takenDateIso.isNotBlank() }
                    albumsById[albumId] = alb.copy(
                        startDateIso = dated.firstOrNull()?.takenDateIso.orEmpty(),
                        endDateIso = dated.lastOrNull()?.takenDateIso.orEmpty(),
                        coverPhotoId = if (members.any { it.id == alb.coverPhotoId }) alb.coverPhotoId else members.first().id,
                        updatedAtMillis = System.currentTimeMillis(),
                    )
                }
            }

            val savedIndex = store.saveIndex(
                currentIndex.copy(
                    albums = albumsById.values.toList(),
                    photos = updatedPhotos,
                ),
            )
            if (target.isConfigured) {
                pushIndexAndAlbumDocs(savedIndex, touched).getOrThrow()
            }
            savedIndex
        }
    }

    /**
     * Batch-assigns a real date (YYYY-MM-DD) and optional album title to multiple undated items at once,
     * moving and renaming every file in Google Drive into the target YYYY/Album folder and syncing
     * index.json + album.md once at the end.
     */
    suspend fun batchUpdateUndatedPhotos(
        selectedPhotos: List<ArchivedPhotoRecord>,
        newTakenDateIso: String,
        optionalAlbumTitle: String = "",
        onProgress: (String) -> Unit = {},
    ): Result<Pair<PhotoArchiveIndex, Int>> = withContext(Dispatchers.IO) {
        runCatching {
            require(selectedPhotos.isNotEmpty()) { "Select at least one item first." }
            val cleanDateIso = newTakenDateIso.trim()
            val targetMillis = PhotoArchiveCodec.isoDateToEpochMillis(cleanDateIso)
                ?: error("Use YYYY-MM-DD format, such as 2016-07-04.")
            val targetYear = cleanDateIso.take(4).toInt()
            val chosenTitle = optionalAlbumTitle.trim().ifBlank {
                PhotoArchiveCodec.defaultMonthlyAlbumTitle(cleanDateIso).second
            }

            val cfg = store.loadConfig()
            val target = cfg.archiveTarget
            val currentIndex = store.loadIndex()
            val albumsById = currentIndex.albums.associateByTo(LinkedHashMap()) { it.id }

            var destAlbum = albumsById.values.firstOrNull {
                it.year == targetYear && it.title.equals(chosenTitle, ignoreCase = true)
            } ?: PhotoAlbumRecord(
                title = chosenTitle,
                folderName = PhotoArchiveCodec.buildAlbumFolderName(targetYear, chosenTitle, cleanDateIso),
                year = targetYear,
                startDateIso = cleanDateIso,
                endDateIso = cleanDateIso,
            ).also { albumsById[it.id] = it }

            if (target.isConfigured && target.locationKind == PhotoLocationKind.GOOGLE_DRIVE_FOLDER) {
                val destFolderRef = ensureAlbumFolder(target, destAlbum)
                destAlbum = destAlbum.copy(archiveFolderRef = destFolderRef)
                albumsById[destAlbum.id] = destAlbum
            }

            val touched = linkedSetOf(destAlbum.id)
            val updatedMap = HashMap<String, ArchivedPhotoRecord>(selectedPhotos.size)
            var movedCount = 0

            for ((idx, photo) in selectedPhotos.withIndex()) {
                coroutineContext.ensureActive()
                onProgress("Dating ${idx + 1} of ${selectedPhotos.size}: ${photo.originalFileName}")
                val oldAlbum = albumsById[photo.albumId]
                if (photo.albumId.isNotBlank()) touched.add(photo.albumId)

                val canonicalName = PhotoArchiveCodec.buildCanonicalArchiveFileName(targetMillis, photo.originalFileName)
                if (target.isConfigured && target.locationKind == PhotoLocationKind.GOOGLE_DRIVE_FOLDER &&
                    photo.archiveFileRef.isNotBlank() && destAlbum.archiveFolderRef.isNotBlank()
                ) {
                    drive.moveAndRenameFile(
                        fileId = photo.archiveFileRef,
                        oldParentId = oldAlbum?.archiveFolderRef.orEmpty(),
                        newParentId = destAlbum.archiveFolderRef,
                        newName = canonicalName,
                    )
                }
                val relPath = "${PhotoArchiveCodec.archiveYearFolderName(destAlbum.year)}/${destAlbum.folderName}/$canonicalName"
                updatedMap[photo.id] = photo.copy(
                    takenAtMillis = targetMillis,
                    takenDateIso = cleanDateIso,
                    albumId = destAlbum.id,
                    albumTitle = destAlbum.title,
                    archiveRelPath = relPath,
                    tags = photo.tags.filterNot { it.equals("needs-date-review", ignoreCase = true) },
                )
                movedCount++
            }

            val updatedPhotos = currentIndex.photos.map { updatedMap[it.id] ?: it }
            for (albumId in touched.toList()) {
                val alb = albumsById[albumId] ?: continue
                val members = updatedPhotos.filter { it.albumId == albumId }.sortedWith(
                    compareBy<ArchivedPhotoRecord> { it.takenAtMillis }.thenBy { it.originalFileName },
                )
                if (members.isEmpty() && alb.year <= 0) {
                    albumsById.remove(albumId)
                    touched.remove(albumId)
                } else if (members.isNotEmpty()) {
                    val dated = members.filter { it.takenDateIso.isNotBlank() }
                    albumsById[albumId] = alb.copy(
                        startDateIso = dated.firstOrNull()?.takenDateIso.orEmpty(),
                        endDateIso = dated.lastOrNull()?.takenDateIso.orEmpty(),
                        coverPhotoId = if (members.any { it.id == alb.coverPhotoId }) alb.coverPhotoId else members.first().id,
                        updatedAtMillis = System.currentTimeMillis(),
                    )
                }
            }

            val savedIndex = store.saveIndex(
                currentIndex.copy(
                    albums = albumsById.values.toList(),
                    photos = updatedPhotos,
                ),
            )
            if (target.isConfigured) {
                onProgress("Syncing index.json and album notes…")
                pushIndexAndAlbumDocs(savedIndex, touched).getOrThrow()
            }
            savedIndex to movedCount
        }
    }

    /**
     * Downloads (or reuses cached) full-resolution original photo/video into cacheDir/photo-viewer/
     * for full-screen viewing, pinch-zooming, sharing, or external video playback.
     */
    suspend fun ensureLocalOriginalForViewing(photo: ArchivedPhotoRecord): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val viewerDir = File(appContext.cacheDir, "photo-viewer").apply { mkdirs() }
            val safeName = PhotoArchiveCodec.sanitizeFolderSegment(photo.originalFileName, fallback = "photo.jpg").replace(' ', '_')
            val dest = File(viewerDir, "${photo.sha256.take(16)}_$safeName")
            if (dest.exists() && dest.length() > 0L) {
                dest.setLastModified(System.currentTimeMillis())
                return@runCatching dest
            }
            val cfg = store.loadConfig()
            val target = cfg.archiveTarget
            require(photo.archiveFileRef.isNotBlank()) { "Original file reference is missing from index." }
            when (target.locationKind) {
                PhotoLocationKind.GOOGLE_DRIVE_FOLDER -> {
                    val tmp = File(viewerDir, "${dest.name}.tmp")
                    drive.downloadFileToDisk(photo.archiveFileRef, tmp)
                    if (!tmp.renameTo(dest)) {
                        tmp.copyTo(dest, overwrite = true)
                        tmp.delete()
                    }
                }
                PhotoLocationKind.DEVICE_FOLDER -> {
                    val treeUri = Uri.parse(target.folderRef)
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, photo.archiveFileRef)
                    appContext.contentResolver.openInputStream(docUri)?.use { input ->
                        FileOutputStream(dest).use { out -> input.copyTo(out, 64 * 1024) }
                    } ?: error("Could not read original file from local archive folder.")
                }
            }
            trimViewerCacheIfNeeded(viewerDir, maxBytes = 250L * 1024L * 1024L)
            dest
        }
    }

    /**
     * Saves the untouched original photo or video to the phone's Downloads/DraftingRoom5 folder.
     */
    suspend fun saveOriginalToPhoneDownloads(photo: ArchivedPhotoRecord): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val localFile = ensureLocalOriginalForViewing(photo).getOrThrow()
            val displayName = photo.archiveRelPath.substringAfterLast('/').ifBlank { photo.originalFileName }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, photo.mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/DraftingRoom5")
            }
            val resolver = appContext.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Could not create file in Downloads.")
            resolver.openOutputStream(uri)?.use { out ->
                localFile.inputStream().use { input -> input.copyTo(out, 64 * 1024) }
            } ?: error("Could not write to Downloads.")
            "Saved original to Downloads/DraftingRoom5/$displayName"
        }
    }

    private fun trimViewerCacheIfNeeded(viewerDir: File, maxBytes: Long) {
        val files = viewerDir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= maxBytes) break
            total -= f.length()
            f.delete()
        }
    }

    suspend fun trashProcessedDriveZips(sourceId: String): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val cfg = store.loadConfig()
            val source = cfg.sources.firstOrNull { it.id == sourceId } ?: error("Source not found.")
            val queue = store.loadIntakeQueue()
            val activeZipIds = queue.mapTo(HashSet()) { it.sourceZipKey.removePrefix("drive:") }
            val readyToTrash = source.pendingTrashZipIds.filterNot { it in activeZipIds }
            var trashed = 0
            val remainingTrash = source.pendingTrashZipIds.toMutableSet()
            for (fileId in readyToTrash) {
                if (drive.trashFile(fileId)) {
                    trashed++
                    remainingTrash.remove(fileId)
                    store.cleanupStagedZip("drive:$fileId")
                }
            }
            val updatedSources = cfg.sources.map {
                if (it.id == sourceId) it.copy(pendingTrashZipIds = remainingTrash) else it
            }
            store.saveConfig(cfg.copy(sources = updatedSources))
            trashed
        }
    }

    private suspend fun scanDriveSource(
        source: PhotoIntakeSource,
        cfg: PhotoArchiveConfig,
        onStatus: (String) -> Unit,
    ): TakeoutScanSummary {
        val zips = drive.listZipFilesInFolder(source.folderRef)
            .filterNot { "drive:${it.id}" in source.processedZipKeys }
        if (zips.isEmpty()) {
            val updated = cfg.sources.map {
                if (it.id == source.id) it.copy(lastScannedAtMillis = System.currentTimeMillis()) else it
            }
            store.saveConfig(cfg.copy(sources = updated))
            return TakeoutScanSummary(source.label, zipsScanned = 0)
        }

        var zipsScanned = 0
        var queued = 0
        var bulkArchived = 0
        var skippedBeforeCutoff = 0
        var skippedDuplicates = 0

        for ((idx, zipItem) in zips.withIndex()) {
            coroutineContext.ensureActive()
            val zipKey = "drive:${zipItem.id}"
            val localFile = store.stagedZipFileFor(zipKey)
            onStatus("Downloading ${zipItem.name} (${idx + 1}/${zips.size})…")
            drive.downloadFileToDisk(zipItem.id, localFile)
            val part = processZipFile(
                source = source,
                archiveTarget = cfg.archiveTarget,
                zipFile = localFile,
                zipKey = zipKey,
                zipName = zipItem.name,
                driveFileId = zipItem.id,
                onStatus = onStatus,
            )
            if (part.error != null) return part
            zipsScanned += part.zipsScanned
            queued += part.itemsQueued
            bulkArchived += part.itemsBulkArchived
            skippedBeforeCutoff += part.skippedBeforeCutoff
            skippedDuplicates += part.skippedDuplicates
            if (source.mode == PhotoSourceMode.BULK_ARCHIVE || part.itemsQueued == 0) {
                store.cleanupStagedZip(zipKey)
            }
        }
        return TakeoutScanSummary(
            sourceLabel = source.label,
            zipsScanned = zipsScanned,
            itemsQueued = queued,
            itemsBulkArchived = bulkArchived,
            skippedBeforeCutoff = skippedBeforeCutoff,
            skippedDuplicates = skippedDuplicates,
        )
    }

    private suspend fun scanDeviceFolderSource(
        source: PhotoIntakeSource,
        cfg: PhotoArchiveConfig,
        onStatus: (String) -> Unit,
    ): TakeoutScanSummary {
        val treeUri = Uri.parse(source.folderRef)
        val zipDocs = listSafZipFiles(treeUri).filterNot { "saf:${it.first}" in source.processedZipKeys }
        if (zipDocs.isEmpty()) {
            val updated = cfg.sources.map {
                if (it.id == source.id) it.copy(lastScannedAtMillis = System.currentTimeMillis()) else it
            }
            store.saveConfig(cfg.copy(sources = updated))
            return TakeoutScanSummary(source.label, zipsScanned = 0)
        }
        var zipsScanned = 0
        var queued = 0
        var bulkArchived = 0
        var skippedBeforeCutoff = 0
        var skippedDuplicates = 0
        for ((idx, pair) in zipDocs.withIndex()) {
            coroutineContext.ensureActive()
            val (docId, name) = pair
            val zipKey = "saf:$docId"
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            val localFile = store.stagedZipFileFor(zipKey)
            onStatus("Reading $name (${idx + 1}/${zipDocs.size})…")
            appContext.contentResolver.openInputStream(docUri)?.use { input ->
                FileOutputStream(localFile).use { output -> input.copyTo(output, bufferSize = 64 * 1024) }
            } ?: continue
            val part = processZipFile(
                source = source,
                archiveTarget = cfg.archiveTarget,
                zipFile = localFile,
                zipKey = zipKey,
                zipName = name,
                driveFileId = null,
                onStatus = onStatus,
            )
            if (part.error != null) return part
            zipsScanned += part.zipsScanned
            queued += part.itemsQueued
            bulkArchived += part.itemsBulkArchived
            skippedBeforeCutoff += part.skippedBeforeCutoff
            skippedDuplicates += part.skippedDuplicates
            if (source.mode == PhotoSourceMode.BULK_ARCHIVE || part.itemsQueued == 0) {
                store.cleanupStagedZip(zipKey)
            }
        }
        return TakeoutScanSummary(
            sourceLabel = source.label,
            zipsScanned = zipsScanned,
            itemsQueued = queued,
            itemsBulkArchived = bulkArchived,
            skippedBeforeCutoff = skippedBeforeCutoff,
            skippedDuplicates = skippedDuplicates,
        )
    }

    private suspend fun processZipFile(
        source: PhotoIntakeSource,
        archiveTarget: ArchiveStorageTarget,
        zipFile: File,
        zipKey: String,
        zipName: String,
        driveFileId: String?,
        onStatus: (String) -> Unit,
    ): TakeoutScanSummary {
        var index = store.loadIndex()
        val queue = store.loadIntakeQueue().toMutableList()
        val knownHashes = HashSet<String>().apply {
            addAll(index.knownArchivedHashes())
            addAll(index.skippedHashes)
            queue.forEach { add(it.sha256) }
        }
        val albumsById = index.albums.associateByTo(LinkedHashMap()) { it.id }
        val archivedPhotos = index.photos.toMutableList()
        val touchedAlbumIds = LinkedHashSet<String>()

        var itemsQueued = 0
        var itemsBulkArchived = 0
        var skippedBeforeCutoff = 0
        var skippedDuplicates = 0

        ZipFile(zipFile).use { zf ->
            val allEntries = zf.entries().toList().filter { !it.isDirectory && !PhotoArchiveCodec.isIgnoredTakeoutEntry(it.name) }
            val jsonPathsByLower = HashMap<String, String>()
            val mediaEntries = mutableListOf<ZipEntry>()
            for (e in allEntries) {
                val normalized = e.name.replace('\\', '/')
                if (normalized.endsWith(".json", ignoreCase = true)) {
                    jsonPathsByLower[normalized.lowercase(Locale.ROOT)] = e.name
                } else if (PhotoArchiveCodec.mediaTypeForFileName(normalized.substringAfterLast('/')) != null) {
                    mediaEntries.add(e)
                }
            }

            onStatus("Inspecting ${mediaEntries.size} ${if (mediaEntries.size == 1) "item" else "items"} in $zipName…")
            for ((idx, entry) in mediaEntries.withIndex()) {
                coroutineContext.ensureActive()
                if (idx % 10 == 0) {
                    onStatus("Processing ${idx + 1} of ${mediaEntries.size} in $zipName…")
                }
                val fileName = entry.name.replace('\\', '/').substringAfterLast('/')
                val mediaType = PhotoArchiveCodec.mediaTypeForFileName(fileName) ?: continue
                val mimeType = PhotoArchiveCodec.mimeTypeForFileName(fileName)

                val sidecarPath = PhotoArchiveCodec.matchTakeoutSidecarPath(entry.name, jsonPathsByLower)
                val sidecar = sidecarPath?.let { sp ->
                    zf.getEntry(sp)?.let { se ->
                        runCatching { zf.getInputStream(se).bufferedReader(Charsets.UTF_8).use { it.readText() } }
                            .getOrNull()?.let { PhotoArchiveCodec.parseTakeoutMetadataJson(it) }
                    }
                }
                val embeddedTakenAtMillis = if (sidecar?.takenAtMillis == null) {
                    extractEmbeddedTakenAtMillis(zf, entry, mediaType)
                } else {
                    null
                }
                val takenAtMillis = PhotoArchiveCodec.resolveTakenAtMillisOrNull(
                    sidecar = sidecar,
                    fileName = fileName,
                    embeddedTakenAtMillis = embeddedTakenAtMillis,
                ) ?: 0L
                if (!PhotoArchiveCodec.isOnOrAfterStartDate(takenAtMillis, source.startDateIso)) {
                    skippedBeforeCutoff++
                    continue
                }

                // Compute SHA-256 by streaming entry without loading giant videos into RAM
                val (sha256, actualSize) = computeEntrySha256(zf, entry)
                if (sha256 in knownHashes) {
                    skippedDuplicates++
                    continue
                }

                val takenDateIso = PhotoArchiveCodec.toIsoDate(takenAtMillis)
                val takeoutAlbum = PhotoArchiveCodec.extractTakeoutAlbumName(entry.name)
                val thumbPath = extractThumbnail(zf, entry, mediaType, sha256)

                val intakeItem = PhotoIntakeItem(
                    sha256 = sha256,
                    sourceId = source.id,
                    sourceLabel = source.label,
                    sourceZipKey = zipKey,
                    sourceZipName = zipName,
                    zipEntryPath = entry.name,
                    originalFileName = fileName,
                    mimeType = mimeType,
                    mediaType = mediaType,
                    sizeBytes = actualSize,
                    takenAtMillis = takenAtMillis,
                    takenDateIso = takenDateIso,
                    latitude = sidecar?.latitude,
                    longitude = sidecar?.longitude,
                    googleDescription = sidecar?.description.orEmpty(),
                    takeoutAlbumName = takeoutAlbum,
                    peopleTags = sidecar?.people.orEmpty(),
                    cachedThumbPath = thumbPath,
                )

                if (source.mode == PhotoSourceMode.BULK_ARCHIVE) {
                    val album = resolveOrCreateAlbum(intakeItem, albumsById)
                    val albumFolderRef = ensureAlbumFolder(archiveTarget, album)
                    val updatedAlbum = album.copy(archiveFolderRef = albumFolderRef)
                    albumsById[updatedAlbum.id] = updatedAlbum
                    val canonicalName = PhotoArchiveCodec.buildCanonicalArchiveFileName(takenAtMillis, fileName)
                    val fileRef = uploadOriginalFromZip(archiveTarget, albumFolderRef, canonicalName, mimeType, entry, zf)
                    val relPath = "${PhotoArchiveCodec.archiveYearFolderName(updatedAlbum.year)}/${updatedAlbum.folderName}/$canonicalName"
                    archivedPhotos.add(
                        ArchivedPhotoRecord(
                            sha256 = sha256,
                            archiveRelPath = relPath,
                            archiveFileRef = fileRef,
                            originalFileName = fileName,
                            mimeType = mimeType,
                            mediaType = mediaType,
                            sizeBytes = actualSize,
                            takenAtMillis = takenAtMillis,
                            takenDateIso = takenDateIso,
                            sourceLabel = source.label,
                            albumId = updatedAlbum.id,
                            albumTitle = updatedAlbum.title,
                            latitude = sidecar?.latitude,
                            longitude = sidecar?.longitude,
                            caption = sidecar?.description.orEmpty(),
                            tags = if (takenDateIso.isBlank()) listOf("needs-date-review") else emptyList(),
                            peopleTags = sidecar?.people.orEmpty(),
                            cachedThumbPath = thumbPath,
                        ),
                    )
                    knownHashes.add(sha256)
                    touchedAlbumIds.add(updatedAlbum.id)
                    itemsBulkArchived++
                } else {
                    queue.add(intakeItem)
                    knownHashes.add(sha256)
                    itemsQueued++
                }
            }
        }

        if (itemsQueued > 0) {
            store.saveIntakeQueue(queue.sortedWith(compareBy<PhotoIntakeItem> { it.takenAtMillis }.thenBy { it.originalFileName }))
        }

        if (itemsBulkArchived > 0) {
            for (albumId in touchedAlbumIds) {
                val album = albumsById[albumId] ?: continue
                val members = archivedPhotos.filter { it.albumId == albumId }.sortedWith(
                    compareBy<ArchivedPhotoRecord> { it.takenAtMillis }.thenBy { it.originalFileName },
                )
                if (members.isNotEmpty()) {
                    val dated = members.filter { it.takenDateIso.isNotBlank() }
                    albumsById[albumId] = album.copy(
                        startDateIso = dated.firstOrNull()?.takenDateIso.orEmpty(),
                        endDateIso = dated.lastOrNull()?.takenDateIso.orEmpty(),
                        coverPhotoId = album.coverPhotoId.ifBlank { members.first().id },
                        updatedAtMillis = System.currentTimeMillis(),
                    )
                }
            }
            index = store.saveIndex(index.copy(albums = albumsById.values.toList(), photos = archivedPhotos))
            onStatus("Updating album.md, album.json, and index.json…")
            pushIndexAndAlbumDocs(index, touchedAlbumIds)
        }

        // Mark ZIP as scanned on the source
        val latestCfg = store.loadConfig()
        val updatedSources = latestCfg.sources.map { s ->
            if (s.id == source.id) {
                s.copy(
                    lastScannedAtMillis = System.currentTimeMillis(),
                    processedZipKeys = s.processedZipKeys + zipKey,
                    pendingTrashZipIds = if (driveFileId != null) s.pendingTrashZipIds + driveFileId else s.pendingTrashZipIds,
                )
            } else {
                s
            }
        }
        store.saveConfig(latestCfg.copy(sources = updatedSources))

        return TakeoutScanSummary(
            sourceLabel = source.label,
            zipsScanned = 1,
            itemsQueued = itemsQueued,
            itemsBulkArchived = itemsBulkArchived,
            skippedBeforeCutoff = skippedBeforeCutoff,
            skippedDuplicates = skippedDuplicates,
        )
    }

    private fun extractEmbeddedTakenAtMillis(
        zipFile: ZipFile,
        entry: ZipEntry,
        mediaType: PhotoMediaType,
    ): Long? {
        if (mediaType == PhotoMediaType.PHOTO) {
            return runCatching {
                zipFile.getInputStream(entry).use { input ->
                    val exif = ExifInterface(input)
                    listOf(
                        ExifInterface.TAG_DATETIME_ORIGINAL,
                        ExifInterface.TAG_DATETIME_DIGITIZED,
                        ExifInterface.TAG_DATETIME,
                    ).firstNotNullOfOrNull { tag ->
                        PhotoArchiveCodec.parseExifDateString(exif.getAttribute(tag))
                    }
                }
            }.getOrNull()
        }
        return runCatching {
            zipFile.getInputStream(entry).use { input ->
                extractMp4CreationMillisFromStream(input)
            }
        }.getOrNull()
    }

    private fun extractMp4CreationMillisFromStream(input: InputStream): Long? {
        val data = java.io.DataInputStream(input)
        val macEpochOffsetSec = 2_082_844_800L
        fun readExact(n: Int): ByteArray? {
            val buf = ByteArray(n)
            var off = 0
            while (off < n) {
                val r = data.read(buf, off, n - off)
                if (r <= 0) return null
                off += r
            }
            return buf
        }

        fun skipExact(count: Long): Boolean {
            var remaining = count
            while (remaining > 0L) {
                val skipped = data.skip(remaining)
                if (skipped > 0L) {
                    remaining -= skipped
                } else {
                    if (data.read() < 0) return false
                    remaining--
                }
            }
            return true
        }

        fun scanContainer(limitBytes: Long): Long? {
            var consumed = 0L
            while (limitBytes < 0L || consumed + 8L <= limitBytes) {
                val hdr = readExact(8) ?: return null
                consumed += 8L
                var size = ((hdr[0].toLong() and 0xFF) shl 24) or
                    ((hdr[1].toLong() and 0xFF) shl 16) or
                    ((hdr[2].toLong() and 0xFF) shl 8) or
                    (hdr[3].toLong() and 0xFF)
                val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
                var headerBytes = 8L
                if (size == 1L) {
                    val ext = readExact(8) ?: return null
                    consumed += 8L
                    headerBytes = 16L
                    size = java.nio.ByteBuffer.wrap(ext).long
                } else if (size == 0L) {
                    size = if (limitBytes >= 0L) limitBytes - consumed + headerBytes else -1L
                }
                if (size in 1L until headerBytes) return null
                val bodySize = if (size > 0L) size - headerBytes else -1L
                when (type) {
                    "moov" -> {
                        val found = scanContainer(bodySize)
                        if (found != null) return found
                        if (bodySize < 0L) return null
                        consumed += bodySize
                    }
                    "mvhd" -> {
                        if (bodySize < 12L) return null
                        val head = readExact(12) ?: return null
                        val version = head[0].toInt() and 0xFF
                        val macSec = when (version) {
                            0 -> ((head[4].toLong() and 0xFF) shl 24) or
                                ((head[5].toLong() and 0xFF) shl 16) or
                                ((head[6].toLong() and 0xFF) shl 8) or
                                (head[7].toLong() and 0xFF)
                            1 -> java.nio.ByteBuffer.wrap(head, 4, 8).long
                            else -> return null
                        }
                        val unixSec = macSec - macEpochOffsetSec
                        if (unixSec > 0L) {
                            val year = Instant.ofEpochSecond(unixSec).atZone(ZoneOffset.UTC).year
                            if (year in 1980..Instant.now().atZone(ZoneOffset.UTC).year) {
                                return unixSec * 1000L
                            }
                        }
                        return null
                    }
                    else -> {
                        if (bodySize < 0L) return null
                        if (!skipExact(bodySize)) return null
                        consumed += bodySize
                    }
                }
            }
            return null
        }

        return scanContainer(-1L)
    }

    private fun ensureZipAvailableLocally(
        zipKey: String,
        sampleItem: PhotoIntakeItem,
        cfg: PhotoArchiveConfig,
        onStatus: (String) -> Unit,
    ): File? {
        val local = store.stagedZipFileFor(zipKey)
        if (local.exists() && local.length() > 0L) return local
        if (zipKey.startsWith("drive:")) {
            val fileId = zipKey.removePrefix("drive:")
            onStatus("Re-downloading ${sampleItem.sourceZipName} from Drive…")
            runCatching { drive.downloadFileToDisk(fileId, local) }.onFailure { return null }
            return local
        }
        if (zipKey.startsWith("saf:")) {
            val source = cfg.sources.firstOrNull { it.id == sampleItem.sourceId } ?: return null
            val treeUri = Uri.parse(source.folderRef)
            val docId = zipKey.removePrefix("saf:")
            val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
            runCatching {
                appContext.contentResolver.openInputStream(docUri)?.use { input ->
                    FileOutputStream(local).use { output -> input.copyTo(output, bufferSize = 64 * 1024) }
                }
            }.onFailure { return null }
            return local
        }
        return null
    }

    private fun resolveOrCreateAlbum(
        item: PhotoIntakeItem,
        albumsById: MutableMap<String, PhotoAlbumRecord>,
    ): PhotoAlbumRecord {
        if (item.assignedAlbumId.isNotBlank()) {
            albumsById[item.assignedAlbumId]?.let { return it }
        }
        val year = item.takenDateIso.take(4).toIntOrNull()
            ?: if (item.takenAtMillis > 0L) Instant.ofEpochMilli(item.takenAtMillis).atZone(ZoneOffset.UTC).year else 0
        val explicitTitle = item.assignedAlbumTitle.ifBlank {
            item.suggestedAlbumTitle.ifBlank { item.takeoutAlbumName }
        }
        val chosenTitle = when {
            year <= 0 && explicitTitle.isNotBlank() && !explicitTitle.equals(PhotoArchiveCodec.NEEDS_DATE_REVIEW_FOLDER, ignoreCase = true) ->
                "$explicitTitle (Needs Date)"
            year <= 0 -> PhotoArchiveCodec.NEEDS_DATE_REVIEW_FOLDER
            explicitTitle.isNotBlank() -> explicitTitle
            else -> PhotoArchiveCodec.defaultMonthlyAlbumTitle(item.takenDateIso).second
        }
        albumsById.values.firstOrNull {
            it.year == year && it.title.equals(chosenTitle, ignoreCase = true)
        }?.let { return it }

        val folderLabel = if (year <= 0) {
            explicitTitle.takeIf { it.isNotBlank() && !it.equals(PhotoArchiveCodec.NEEDS_DATE_REVIEW_FOLDER, ignoreCase = true) } ?: "Undated"
        } else {
            chosenTitle
        }
        val created = PhotoAlbumRecord(
            title = chosenTitle,
            folderName = PhotoArchiveCodec.buildAlbumFolderName(year, folderLabel, item.takenDateIso),
            year = year,
            startDateIso = item.takenDateIso,
            endDateIso = item.takenDateIso,
            locationSummary = item.locationLabel,
            notesMarkdown = if (year <= 0) "Photos and videos without a verified capture date. Open any item to assign its real date." else "",
            tags = if (year <= 0) listOf("needs-date-review") else emptyList(),
        )
        albumsById[created.id] = created
        return created
    }

    private fun ensureAlbumFolder(target: ArchiveStorageTarget, album: PhotoAlbumRecord): String {
        if (album.archiveFolderRef.isNotBlank()) return album.archiveFolderRef
        val rootFolderName = PhotoArchiveCodec.archiveYearFolderName(album.year)
        return when (target.locationKind) {
            PhotoLocationKind.GOOGLE_DRIVE_FOLDER -> {
                val yearId = drive.findOrCreateFolder(rootFolderName, target.folderRef)
                drive.findOrCreateFolder(album.folderName, yearId)
            }
            PhotoLocationKind.DEVICE_FOLDER -> {
                val treeUri = Uri.parse(target.folderRef)
                val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                val yearDocId = findOrCreateSafFolder(treeUri, rootDocId, rootFolderName)
                findOrCreateSafFolder(treeUri, yearDocId, album.folderName)
            }
        }
    }

    private fun uploadOriginalFromZip(
        target: ArchiveStorageTarget,
        albumFolderRef: String,
        canonicalFileName: String,
        mimeType: String,
        entry: ZipEntry,
        zipFile: ZipFile,
    ): String {
        return when (target.locationKind) {
            PhotoLocationKind.GOOGLE_DRIVE_FOLDER -> drive.uploadStream(
                parentFolderId = albumFolderRef,
                fileName = canonicalFileName,
                mimeType = mimeType,
                contentLength = entry.size,
                streamProvider = { zipFile.getInputStream(entry) },
            )
            PhotoLocationKind.DEVICE_FOLDER -> {
                val treeUri = Uri.parse(target.folderRef)
                writeSafBinaryFile(treeUri, albumFolderRef, canonicalFileName, mimeType) {
                    zipFile.getInputStream(entry)
                }
            }
        }
    }

    private fun writeTextToFolder(
        kind: PhotoLocationKind,
        folderRef: String,
        fileName: String,
        mimeType: String,
        content: String,
    ) {
        when (kind) {
            PhotoLocationKind.GOOGLE_DRIVE_FOLDER -> {
                val folderId = extractDriveFolderId(folderRef)
                drive.upsertTextFile(folderId, fileName, mimeType, content)
            }
            PhotoLocationKind.DEVICE_FOLDER -> {
                val target = store.loadConfig().archiveTarget
                val treeUri = Uri.parse(target.folderRef)
                val parentDocId = if (folderRef == target.folderRef) DocumentsContract.getTreeDocumentId(treeUri) else folderRef
                writeSafTextFile(treeUri, parentDocId, fileName, mimeType, content)
            }
        }
    }

    private fun computeEntrySha256(zipFile: ZipFile, entry: ZipEntry): Pair<String, Long> {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        var total = 0L
        zipFile.getInputStream(entry).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
                total += n
            }
        }
        val digest = md.digest()
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) sb.append(String.format(Locale.US, "%02x", b))
        return sb.toString() to total
    }

    private fun extractThumbnail(
        zipFile: ZipFile,
        entry: ZipEntry,
        mediaType: PhotoMediaType,
        sha256: String,
    ): String {
        val dest = store.thumbFileFor(sha256)
        if (dest.exists() && dest.length() > 0L) return dest.absolutePath
        return runCatching {
            val bmp: Bitmap? = if (mediaType == PhotoMediaType.PHOTO) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                zipFile.getInputStream(entry).use { BitmapFactory.decodeStream(it, null, bounds) }
                val maxDim = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
                var sample = 1
                while (maxDim / sample > 480) sample *= 2
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                zipFile.getInputStream(entry).use { BitmapFactory.decodeStream(it, null, opts) }
            } else {
                val tmpVideo = File(appContext.cacheDir, "tmp_vid_${sha256.take(12)}.mp4")
                try {
                    zipFile.getInputStream(entry).use { input ->
                        FileOutputStream(tmpVideo).use { out -> input.copyTo(out, 64 * 1024) }
                    }
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(tmpVideo.absolutePath)
                        retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    } finally {
                        retriever.release()
                    }
                } finally {
                    tmpVideo.delete()
                }
            }
            if (bmp != null) {
                try {
                    FileOutputStream(dest).use { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 82, out) }
                    dest.absolutePath
                } finally {
                    bmp.recycle()
                }
            } else {
                ""
            }
        }.getOrDefault("")
    }

    private fun mergeIndices(local: PhotoArchiveIndex, remote: PhotoArchiveIndex): PhotoArchiveIndex {
        val albums = LinkedHashMap<String, PhotoAlbumRecord>()
        remote.albums.forEach { albums[it.id] = it }
        local.albums.forEach { existing ->
            val prev = albums[existing.id]
            if (prev == null || existing.updatedAtMillis >= prev.updatedAtMillis) albums[existing.id] = existing
        }
        val photosByHash = LinkedHashMap<String, ArchivedPhotoRecord>()
        remote.photos.forEach { photosByHash[it.sha256] = it }
        local.photos.forEach { existing ->
            if (existing.sha256 !in photosByHash) photosByHash[existing.sha256] = existing
        }
        return PhotoArchiveIndex(
            schemaVersion = maxOf(local.schemaVersion, remote.schemaVersion),
            updatedAtMillis = maxOf(local.updatedAtMillis, remote.updatedAtMillis),
            albums = albums.values.toList(),
            photos = photosByHash.values.toList(),
            skippedHashes = local.skippedHashes + remote.skippedHashes,
        )
    }

    // ── SAF helpers (for local phone folder support) ──────────────────────────

    private fun listSafZipFiles(treeUri: Uri): List<Pair<String, String>> {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootDocId)
        val out = mutableListOf<Pair<String, String>>()
        appContext.contentResolver.query(
            childrenUri,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                if (name.endsWith(".zip", ignoreCase = true)) out.add(id to name)
            }
        }
        return out
    }

    private fun findSafChild(treeUri: Uri, parentDocId: String, name: String): String? {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        appContext.contentResolver.query(
            childrenUri,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                if (name.equals(c.getString(1), ignoreCase = true)) return c.getString(0)
            }
        }
        return null
    }

    private fun findOrCreateSafFolder(treeUri: Uri, parentDocId: String, name: String): String {
        findSafChild(treeUri, parentDocId, name)?.let { return it }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val created = DocumentsContract.createDocument(
            appContext.contentResolver,
            parentUri,
            DocumentsContract.Document.MIME_TYPE_DIR,
            name,
        ) ?: error("Could not create folder '$name'.")
        return DocumentsContract.getDocumentId(created)
    }

    private fun readSafChildText(treeUri: Uri, fileName: String): String? {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val childId = findSafChild(treeUri, rootDocId, fileName) ?: return null
        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
        return runCatching {
            appContext.contentResolver.openInputStream(docUri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()
    }

    private fun writeSafTextFile(treeUri: Uri, parentDocId: String, fileName: String, mimeType: String, content: String) {
        val existing = findSafChild(treeUri, parentDocId, fileName)
        val docUri = if (existing != null) {
            DocumentsContract.buildDocumentUriUsingTree(treeUri, existing)
        } else {
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
            DocumentsContract.createDocument(appContext.contentResolver, parentUri, mimeType, fileName)
                ?: error("Could not create $fileName.")
        }
        appContext.contentResolver.openOutputStream(docUri, "wt")?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
    }

    private fun writeSafBinaryFile(
        treeUri: Uri,
        parentDocId: String,
        fileName: String,
        mimeType: String,
        streamProvider: () -> InputStream,
    ): String {
        val existing = findSafChild(treeUri, parentDocId, fileName)
        if (existing != null) return DocumentsContract.buildDocumentUriUsingTree(treeUri, existing).toString()
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val created = DocumentsContract.createDocument(appContext.contentResolver, parentUri, mimeType, fileName)
            ?: error("Could not create $fileName.")
        appContext.contentResolver.openOutputStream(created, "w")?.use { out ->
            streamProvider().use { input -> input.copyTo(out, bufferSize = 64 * 1024) }
        }
        return created.toString()
    }
}
