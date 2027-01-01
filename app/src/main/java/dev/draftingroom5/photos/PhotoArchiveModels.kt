package dev.draftingroom5.photos

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

internal enum class PhotoSourceMode(val label: String) {
    BULK_ARCHIVE("Bulk import all"),
    TRIAGE("Review keepers"),
}

internal enum class PhotoLocationKind(val label: String) {
    GOOGLE_DRIVE_FOLDER("Google Drive folder"),
    DEVICE_FOLDER("Phone folder (SAF)"),
}

internal enum class PhotoMediaType(val label: String) {
    PHOTO("Photo"),
    VIDEO("Video"),
}

internal enum class PhotoTriageDecision {
    PENDING,
    KEEP,
    SKIP,
}

internal data class ArchiveStorageTarget(
    val locationKind: PhotoLocationKind = PhotoLocationKind.GOOGLE_DRIVE_FOLDER,
    val folderRef: String = "",
    val folderName: String = "Family Photos Archive",
) {
    val isConfigured: Boolean get() = folderRef.isNotBlank()
}

internal data class PhotoIntakeSource(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val locationKind: PhotoLocationKind = PhotoLocationKind.GOOGLE_DRIVE_FOLDER,
    val folderRef: String = "",
    val folderName: String = "",
    val mode: PhotoSourceMode = PhotoSourceMode.TRIAGE,
    val startDateIso: String = "",
    val enabled: Boolean = true,
    val lastScannedAtMillis: Long = 0L,
    val lastTakeoutRenewedIso: String = "",
    val processedZipKeys: Set<String> = emptySet(),
    val pendingTrashZipIds: Set<String> = emptySet(),
) {
    val isConfigured: Boolean get() = folderRef.isNotBlank()
}

internal data class PhotoArchiveConfig(
    val archiveTarget: ArchiveStorageTarget = ArchiveStorageTarget(),
    val sources: List<PhotoIntakeSource> = emptyList(),
    val lastIndexSyncedAtMillis: Long = 0L,
    val annualTakeoutReminderEnabled: Boolean = true,
)

internal data class PhotoPublishRecord(
    val provider: String,
    val externalId: String,
    val albumName: String = "",
    val publishedAtMillis: Long = 0L,
)

internal data class TakeoutSidecarMetadata(
    val title: String = "",
    val description: String = "",
    val takenAtMillis: Long? = null,
    val creationAtMillis: Long? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val people: List<String> = emptyList(),
)

internal data class PhotoIntakeItem(
    val id: String = UUID.randomUUID().toString(),
    val sha256: String,
    val sourceId: String,
    val sourceLabel: String,
    val sourceZipKey: String,
    val sourceZipName: String,
    val zipEntryPath: String,
    val originalFileName: String,
    val mimeType: String,
    val mediaType: PhotoMediaType,
    val sizeBytes: Long,
    val takenAtMillis: Long,
    val takenDateIso: String,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val locationLabel: String = "",
    val googleDescription: String = "",
    val takeoutAlbumName: String = "",
    val peopleTags: List<String> = emptyList(),
    val suggestedAlbumTitle: String = "",
    val aiCaption: String = "",
    val aiTags: List<String> = emptyList(),
    val cachedThumbPath: String = "",
    val decision: PhotoTriageDecision = PhotoTriageDecision.PENDING,
    val assignedAlbumId: String = "",
    val assignedAlbumTitle: String = "",
    val userCaption: String = "",
    val userTags: List<String> = emptyList(),
) {
    val effectiveCaption: String
        get() = userCaption.ifBlank { aiCaption.ifBlank { googleDescription } }

    val effectiveTags: List<String>
        get() = (userTags + aiTags).map { it.trim() }.filter { it.isNotBlank() }.distinct()
}

internal data class ArchivedPhotoRecord(
    val id: String = UUID.randomUUID().toString(),
    val sha256: String,
    val archiveRelPath: String,
    val archiveFileRef: String = "",
    val originalFileName: String,
    val mimeType: String,
    val mediaType: PhotoMediaType,
    val sizeBytes: Long,
    val takenAtMillis: Long,
    val takenDateIso: String,
    val sourceLabel: String,
    val albumId: String = "",
    val albumTitle: String = "",
    val albumIds: List<String> = emptyList(),
    val latitude: Double? = null,
    val longitude: Double? = null,
    val locationLabel: String = "",
    val caption: String = "",
    val tags: List<String> = emptyList(),
    val peopleTags: List<String> = emptyList(),
    val aiSummary: String = "",
    val cachedThumbPath: String = "",
    val addedAtMillis: Long = System.currentTimeMillis(),
    val publishedTo: Map<String, PhotoPublishRecord> = emptyMap(),
) {
    fun allAlbumIds(): Set<String> = buildSet {
        if (albumId.isNotBlank()) add(albumId)
        albumIds.forEach { if (it.isNotBlank()) add(it) }
    }
}

internal data class PhotoAlbumRecord(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val folderName: String,
    val year: Int,
    val startDateIso: String = "",
    val endDateIso: String = "",
    val locationSummary: String = "",
    val notesMarkdown: String = "",
    val tags: List<String> = emptyList(),
    val coverPhotoId: String = "",
    val archiveFolderRef: String = "",
    val photoIds: List<String> = emptyList(),
    val isCurated: Boolean = true,
    val updatedAtMillis: Long = System.currentTimeMillis(),
)

internal data class PhotoArchiveIndex(
    val schemaVersion: Int = 2,
    val updatedAtMillis: Long = System.currentTimeMillis(),
    val albums: List<PhotoAlbumRecord> = emptyList(),
    val photos: List<ArchivedPhotoRecord> = emptyList(),
    val skippedHashes: Set<String> = emptySet(),
) {
    fun knownArchivedHashes(): Set<String> = photos.mapTo(HashSet()) { it.sha256 }

    fun curatedAlbums(): List<PhotoAlbumRecord> = albums
        .filter { it.isCurated }
        .sortedWith(
            compareByDescending<PhotoAlbumRecord> { it.endDateIso.ifBlank { it.startDateIso } }
                .thenByDescending { it.year }
                .thenByDescending { it.updatedAtMillis },
        )

    fun photosInAlbum(album: PhotoAlbumRecord): List<ArchivedPhotoRecord> {
        val explicit = album.photoIds.toHashSet()
        return photos.filter { p ->
            p.id in explicit || album.id in p.allAlbumIds()
        }.sortedWith(
            compareBy<ArchivedPhotoRecord> { if (it.takenAtMillis > 0L) it.takenAtMillis else Long.MAX_VALUE }
                .thenBy { it.originalFileName },
        )
    }

    fun addPhotosToAlbum(albumId: String, targetPhotoIds: Collection<String>): PhotoArchiveIndex {
        val idSet = targetPhotoIds.filter { it.isNotBlank() }.toSet()
        if (idSet.isEmpty()) return this
        val targetAlbum = albums.firstOrNull { it.id == albumId } ?: return this
        val updatedPhotos = photos.map { p ->
            if (p.id in idSet) {
                val nextIds = (p.allAlbumIds() + albumId).toList()
                p.copy(albumIds = nextIds)
            } else {
                p
            }
        }
        val memberPhotos = updatedPhotos.filter { p ->
            p.id in idSet || p.id in targetAlbum.photoIds || albumId in p.allAlbumIds()
        }.sortedBy { it.takenAtMillis }
        val dated = memberPhotos.filter { it.takenDateIso.isNotBlank() }
        val start = dated.firstOrNull()?.takenDateIso ?: targetAlbum.startDateIso
        val end = dated.lastOrNull()?.takenDateIso ?: targetAlbum.endDateIso
        val resolvedYear = start.take(4).toIntOrNull() ?: targetAlbum.year
        val nextAlbum = targetAlbum.copy(
            year = resolvedYear,
            startDateIso = start,
            endDateIso = end,
            photoIds = memberPhotos.map { it.id },
            coverPhotoId = if (memberPhotos.any { it.id == targetAlbum.coverPhotoId }) {
                targetAlbum.coverPhotoId
            } else {
                memberPhotos.firstOrNull { it.mediaType == PhotoMediaType.PHOTO }?.id
                    ?: memberPhotos.firstOrNull()?.id.orEmpty()
            },
            isCurated = true,
            updatedAtMillis = System.currentTimeMillis(),
        )
        return copy(
            albums = albums.map { if (it.id == albumId) nextAlbum else it },
            photos = updatedPhotos,
            updatedAtMillis = System.currentTimeMillis(),
        )
    }

    fun removePhotosFromAlbum(albumId: String, targetPhotoIds: Collection<String>): PhotoArchiveIndex {
        val removeSet = targetPhotoIds.toSet()
        if (removeSet.isEmpty()) return this
        val targetAlbum = albums.firstOrNull { it.id == albumId } ?: return this
        val updatedPhotos = photos.map { p ->
            if (p.id in removeSet) {
                p.copy(
                    albumId = if (p.albumId == albumId) "" else p.albumId,
                    albumTitle = if (p.albumId == albumId) "" else p.albumTitle,
                    albumIds = p.albumIds.filterNot { it == albumId },
                )
            } else {
                p
            }
        }
        val remainingIds = targetAlbum.photoIds.filterNot { it in removeSet }
        val memberPhotos = updatedPhotos.filter { p ->
            p.id in remainingIds || albumId in p.allAlbumIds()
        }.sortedBy { it.takenAtMillis }
        val dated = memberPhotos.filter { it.takenDateIso.isNotBlank() }
        val nextAlbum = targetAlbum.copy(
            startDateIso = dated.firstOrNull()?.takenDateIso.orEmpty(),
            endDateIso = dated.lastOrNull()?.takenDateIso.orEmpty(),
            photoIds = memberPhotos.map { it.id },
            coverPhotoId = if (memberPhotos.any { it.id == targetAlbum.coverPhotoId }) {
                targetAlbum.coverPhotoId
            } else {
                memberPhotos.firstOrNull()?.id.orEmpty()
            },
            updatedAtMillis = System.currentTimeMillis(),
        )
        return copy(
            albums = albums.map { if (it.id == albumId) nextAlbum else it },
            photos = updatedPhotos,
            updatedAtMillis = System.currentTimeMillis(),
        )
    }

    fun deleteAlbumCollection(albumId: String): PhotoArchiveIndex {
        val updatedPhotos = photos.map { p ->
            if (albumId in p.allAlbumIds()) {
                p.copy(
                    albumId = if (p.albumId == albumId) "" else p.albumId,
                    albumTitle = if (p.albumId == albumId) "" else p.albumTitle,
                    albumIds = p.albumIds.filterNot { it == albumId },
                )
            } else {
                p
            }
        }
        return copy(
            albums = albums.filterNot { it.id == albumId },
            photos = updatedPhotos,
            updatedAtMillis = System.currentTimeMillis(),
        )
    }
}

internal data class AiAlbumSuggestion(
    val id: String = UUID.randomUUID().toString(),
    val suggestedTitle: String,
    val dateRangeLabel: String,
    val locationHint: String = "",
    val summary: String = "",
    val tags: List<String> = emptyList(),
    val itemIds: List<String> = emptyList(),
    val usedGemini: Boolean = false,
)

internal data class AiDateEstimate(
    val photoId: String,
    val suggestedDateIso: String,
    val confidence: String, // "high", "medium", "low"
    val reason: String,
    val suggestedCaption: String = "",
    val suggestedTags: List<String> = emptyList(),
    val usedGemini: Boolean = false,
)

internal data class PhotoAiAnalysis(
    val caption: String,
    val tags: List<String>,
    val locationHint: String = "",
    val usedGemini: Boolean = true,
)

internal data class PhotoArchiveSearchAnswer(
    val answer: String,
    val matchedPhotoIds: List<String> = emptyList(),
    val matchedAlbumIds: List<String> = emptyList(),
    val usedGemini: Boolean = false,
    val error: String? = null,
)

internal data class TakeoutScanSummary(
    val sourceLabel: String,
    val zipsScanned: Int = 0,
    val itemsQueued: Int = 0,
    val itemsBulkArchived: Int = 0,
    val skippedBeforeCutoff: Int = 0,
    val skippedDuplicates: Int = 0,
    val error: String? = null,
)

internal data class ArchiveCommitSummary(
    val archivedCount: Int = 0,
    val skippedCount: Int = 0,
    val failedCount: Int = 0,
    val albumsUpdated: Int = 0,
    val error: String? = null,
)

// ── Pure helpers & codecs ─────────────────────────────────────────────────────

internal object PhotoArchiveCodec {

    const val INDEX_FILE_NAME = "index.json"
    const val ALBUM_JSON_FILE_NAME = "album.json"
    const val ALBUM_MD_FILE_NAME = "album.md"
    const val PHOTOS_ROOT_FOLDER = "Photos"
    const val ALBUMS_ROOT_FOLDER = "Albums"
    const val NEEDS_DATE_REVIEW_FOLDER = "Needs Date Review"

    private val AUTO_MONTHLY_TITLE_REGEX = Regex(
        "^(January|February|March|April|May|June|July|August|September|October|November|December)\\s+(19|20)\\d{2}$",
        RegexOption.IGNORE_CASE,
    )
    private val SEQ_FILENAME_REGEX = Regex("^([A-Za-z0-9_\\-]{2,20}?)[_\\-]?(\\d{3,8})(?:[^0-9].*)?\\.[^.]+$")

    private val PHOTO_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "heic", "heif", "webp", "gif", "bmp", "tif", "tiff", "avif", "dng", "raw", "arw", "cr2", "nef",
    )
    private val VIDEO_EXTENSIONS = setOf(
        "mp4", "mov", "m4v", "3gp", "mkv", "webm", "avi", "mts", "m2ts",
    )
    private val AUTO_YEAR_FOLDER_REGEX = Regex("^Photos from (19|20)\\d{2}$", RegexOption.IGNORE_CASE)
    private val FILENAME_COMPACT_DATE_REGEX = Regex(
        "(?:^|[^0-9])((?:19|20)\\d{2})[-_]?([01]\\d)[-_]?([0-3]\\d)(?:[-_T.\\s]([0-2]\\d)[:.-]?([0-5]\\d)[:.-]?([0-5]\\d))?(?![0-9])",
    )
    private val FILENAME_FLEX_YMD_REGEX = Regex("(?:^|[^0-9])((?:19|20)\\d{2})-([01]?\\d)-([0-3]?\\d)(?![0-9])")
    private val FILENAME_FLEX_YM_REGEX = Regex("(?:^|[^0-9])((?:19|20)\\d{2})-([01]?\\d)(?![0-9-])")
    private val FILENAME_LEADING_YEAR_REGEX = Regex("^((?:19|20)\\d{2})(?:\\s*\\(|\\s+[-–A-Za-z])")
    private val MONTH_WORD_MAP = mapOf(
        "jan" to 1, "january" to 1, "feb" to 2, "february" to 2, "mar" to 3, "march" to 3,
        "apr" to 4, "april" to 4, "may" to 5, "jun" to 6, "june" to 6, "jul" to 7, "july" to 7,
        "aug" to 8, "august" to 8, "sep" to 9, "sept" to 9, "september" to 9,
        "oct" to 10, "october" to 10, "nov" to 11, "november" to 11, "dec" to 12, "december" to 12,
    )
    private val FILENAME_MONTH_WORD_REGEX = Regex(
        "\\b(${MONTH_WORD_MAP.keys.joinToString("|")})\\.?\\s+([0-3]?\\d)(?:st|nd|rd|th)?,?\\s+((?:19|20)\\d{2})\\b",
        RegexOption.IGNORE_CASE,
    )
    private val EXIF_DATE_REGEX = Regex("^(\\d{4})[:/-](\\d{2})[:/-](\\d{2})(?:[\\sT](\\d{2}):(\\d{2}):(\\d{2}))?")
    private val UTC_FILE_TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.US).withZone(ZoneOffset.UTC)
    private val UTC_ISO_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US).withZone(ZoneOffset.UTC)

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) sb.append(String.format(Locale.US, "%02x", b))
        return sb.toString()
    }

    fun mediaTypeForFileName(fileName: String): PhotoMediaType? {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            ext in PHOTO_EXTENSIONS -> PhotoMediaType.PHOTO
            ext in VIDEO_EXTENSIONS -> PhotoMediaType.VIDEO
            else -> null
        }
    }

    fun mimeTypeForFileName(fileName: String): String {
        return when (fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "avif" -> "image/avif"
            "tif", "tiff" -> "image/tiff"
            "dng" -> "image/x-adobe-dng"
            "mp4" -> "video/mp4"
            "mov" -> "video/quicktime"
            "m4v" -> "video/x-m4v"
            "3gp" -> "video/3gpp"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            else -> if (mediaTypeForFileName(fileName) == PhotoMediaType.VIDEO) "video/mp4" else "image/jpeg"
        }
    }

    fun isIgnoredTakeoutEntry(entryPath: String): Boolean {
        val normalized = entryPath.replace('\\', '/')
        val segments = normalized.split('/').filter { it.isNotBlank() }
        if (segments.isEmpty()) return true
        if (segments.any { it.equals("Trash", ignoreCase = true) || it.equals("Bin", ignoreCase = true) || it.equals("__MACOSX", ignoreCase = true) }) {
            return true
        }
        val fileName = segments.last()
        if (fileName.startsWith(".") || fileName.startsWith("._")) return true
        return false
    }

    /**
     * Extracts a user-created album name from a Google Takeout entry path.
     * Returns empty string for automatic year folders ("Photos from 2026") or root folders.
     */
    fun extractTakeoutAlbumName(entryPath: String): String {
        val normalized = entryPath.replace('\\', '/').trim('/')
        val segments = normalized.split('/').filter { it.isNotBlank() }
        if (segments.size < 2) return ""
        val parent = segments[segments.size - 2].trim()
        if (parent.equals("Google Photos", ignoreCase = true) ||
            parent.equals("Takeout", ignoreCase = true) ||
            parent.equals("Archive", ignoreCase = true) ||
            parent.equals("Untitled", ignoreCase = true) ||
            AUTO_YEAR_FOLDER_REGEX.matches(parent)
        ) {
            return ""
        }
        return parent
    }

    /**
     * Parses a Google Takeout per-media JSON sidecar (.json or .supplemental-metadata.json).
     */
    fun parseTakeoutMetadataJson(rawJson: String): TakeoutSidecarMetadata? = runCatching {
        val obj = JSONObject(rawJson)
        val takenSec = obj.optJSONObject("photoTakenTime")?.optString("timestamp")?.toLongOrNull()
        val creationSec = obj.optJSONObject("creationTime")?.optString("timestamp")?.toLongOrNull()
        val geo = obj.optJSONObject("geoDataExif")
            ?.takeIf { hasNonZeroGeo(it) }
            ?: obj.optJSONObject("geoData")?.takeIf { hasNonZeroGeo(it) }
        val lat = geo?.optDouble("latitude")?.takeIf { !it.isNaN() }
        val lon = geo?.optDouble("longitude")?.takeIf { !it.isNaN() }
        val people = mutableListOf<String>()
        val peopleArr = obj.optJSONArray("people")
        if (peopleArr != null) {
            for (i in 0 until peopleArr.length()) {
                val name = peopleArr.optJSONObject(i)?.optString("name").orEmpty().trim()
                if (name.isNotBlank()) people.add(name)
            }
        }
        TakeoutSidecarMetadata(
            title = obj.optString("title").trim(),
            description = obj.optString("description").trim(),
            takenAtMillis = takenSec?.takeIf { it > 0L }?.times(1000L),
            creationAtMillis = creationSec?.takeIf { it > 0L }?.times(1000L),
            latitude = lat,
            longitude = lon,
            people = people.distinct(),
        )
    }.getOrNull()

    private fun hasNonZeroGeo(geo: JSONObject): Boolean {
        val lat = geo.optDouble("latitude", 0.0)
        val lon = geo.optDouble("longitude", 0.0)
        return !lat.isNaN() && !lon.isNaN() && (lat != 0.0 || lon != 0.0)
    }

    /**
     * Matches a Google Takeout media entry path against all JSON sidecar paths in the same directory.
     * Handles standard .json, .supplemental-metadata.json, 46-char truncated sidecar names,
     * "(1)" duplicate numbering swaps, and "-edited" suffixes.
     */
    fun matchTakeoutSidecarPath(
        mediaEntryPath: String,
        jsonPathsByLower: Map<String, String>,
    ): String? {
        val normalized = mediaEntryPath.replace('\\', '/')
        val dir = normalized.substringBeforeLast('/', "")
        val fileName = normalized.substringAfterLast('/')
        val prefix = if (dir.isEmpty()) "" else "$dir/"

        fun probe(candidateFileName: String): String? =
            jsonPathsByLower[(prefix + candidateFileName).lowercase(Locale.ROOT)]

        // 1. Direct exact matches (legacy .json and 2024+ .supplemental-metadata.json)
        probe("$fileName.supplemental-metadata.json")?.let { return it }
        probe("$fileName.json")?.let { return it }

        // 2. Truncated ".supplemental-metadata" suffixes that Google Takeout emits for long names
        val supplementalVariants = listOf(
            ".supplemental-metadat.json",
            ".supplemental-metada.json",
            ".supplemental-metad.json",
            ".supplemental-meta.json",
            ".supplemental-met.json",
            ".supplemental-me.json",
            ".supplemental-m.json",
            ".supplemental-.json",
            ".supplemental.json",
            ".supplementa.json",
            ".supplement.json",
            ".supplemen.json",
            ".suppleme.json",
            ".supplem.json",
            ".supple.json",
            ".suppl.json",
            ".supp.json",
            ".sup.json",
            ".su.json",
            ".s.json",
        )
        for (suffix in supplementalVariants) {
            probe(fileName + suffix)?.let { return it }
        }

        // 3. Google Takeout truncates combined stem to ~46 chars before ".json"
        if (fileName.length > 46) {
            probe(fileName.take(46) + ".json")?.let { return it }
        }
        val dotIdx = fileName.lastIndexOf('.')
        val stem = if (dotIdx > 0) fileName.substring(0, dotIdx) else fileName
        val ext = if (dotIdx > 0) fileName.substring(dotIdx) else ""

        // 4. Duplicate suffix swap: "IMG_1234(1).jpg" -> "IMG_1234.jpg.supplemental-metadata(1).json" or "IMG_1234.jpg(1).json"
        val dupMatch = Regex("^(.*)\\((\\d+)\\)$").find(stem)
        if (dupMatch != null) {
            val baseStem = dupMatch.groupValues[1]
            val num = dupMatch.groupValues[2]
            val baseFile = baseStem + ext
            probe("$baseFile.supplemental-metadata($num).json")?.let { return it }
            probe("$baseFile($num).json")?.let { return it }
            probe("$baseFile.supplemental-metadata.json")?.let { return it }
            probe("$baseFile.json")?.let { return it }
        }

        // 5. Edited copy fallback: "IMG_1234-edited.jpg" -> "IMG_1234.jpg.supplemental-metadata.json"
        if (stem.endsWith("-edited", ignoreCase = true)) {
            val origFile = stem.dropLast("-edited".length) + ext
            probe("$origFile.supplemental-metadata.json")?.let { return it }
            probe("$origFile.json")?.let { return it }
        }

        return null
    }

    /**
     * Resolves capture timestamp in strict accuracy order. Returns null if no trustworthy date exists
     * (never falls back to Takeout ZIP creation time or today's date, so undated media can be
     * routed cleanly to "Needs Date Review").
     *
     * Priority:
     * 1) Takeout sidecar photoTakenTime
     * 2) Embedded EXIF DateTimeOriginal / DateTimeDigitized or MP4/MOV creation time
     * 3) Flexible filename date (YYYYMMDD, YYYY-M-D, YYYY-M, "October 15 2022", leading "1996 (...)")
     * 4) Takeout sidecar creationTime (only if photoTakenTime was absent)
     */
    fun resolveTakenAtMillisOrNull(
        sidecar: TakeoutSidecarMetadata?,
        fileName: String,
        embeddedTakenAtMillis: Long? = null,
    ): Long? {
        sidecar?.takenAtMillis?.takeIf { it > 0L }?.let { return it }
        embeddedTakenAtMillis?.takeIf { it > 0L }?.let { return it }
        parseDateFromFileName(fileName)?.let { return it }
        sidecar?.creationAtMillis?.takeIf { it > 0L }?.let { return it }
        return null
    }

    fun parseExifDateString(raw: String?): Long? {
        val clean = raw?.trim()?.replace("\u0000", "").orEmpty()
        if (clean.isBlank()) return null
        val m = EXIF_DATE_REGEX.find(clean) ?: return null
        val y = m.groupValues[1].toIntOrNull() ?: return null
        val mo = m.groupValues[2].toIntOrNull() ?: return null
        val d = m.groupValues[3].toIntOrNull() ?: return null
        val h = m.groupValues[4].toIntOrNull() ?: 12
        val mi = m.groupValues[5].toIntOrNull() ?: 0
        val s = m.groupValues[6].toIntOrNull() ?: 0
        return saneEpochMillis(y, mo, d, h, mi, s)
    }

    fun parseDateFromFileName(fileName: String): Long? {
        FILENAME_COMPACT_DATE_REGEX.find(fileName)?.let { m ->
            val y = m.groupValues[1].toIntOrNull()
            val mo = m.groupValues[2].toIntOrNull()
            val d = m.groupValues[3].toIntOrNull()
            val h = m.groupValues[4].toIntOrNull() ?: 12
            val mi = m.groupValues[5].toIntOrNull() ?: 0
            val s = m.groupValues[6].toIntOrNull() ?: 0
            if (y != null && mo != null && d != null) {
                saneEpochMillis(y, mo, d, h, mi, s)?.let { return it }
            }
        }
        FILENAME_FLEX_YMD_REGEX.find(fileName)?.let { m ->
            val y = m.groupValues[1].toIntOrNull()
            val mo = m.groupValues[2].toIntOrNull()
            val d = m.groupValues[3].toIntOrNull()
            if (y != null && mo != null && d != null) {
                saneEpochMillis(y, mo, d)?.let { return it }
            }
        }
        FILENAME_MONTH_WORD_REGEX.find(fileName)?.let { m ->
            val mo = MONTH_WORD_MAP[m.groupValues[1].lowercase(Locale.US)]
            val d = m.groupValues[2].toIntOrNull()
            val y = m.groupValues[3].toIntOrNull()
            if (y != null && mo != null && d != null) {
                saneEpochMillis(y, mo, d)?.let { return it }
            }
        }
        FILENAME_FLEX_YM_REGEX.find(fileName)?.let { m ->
            val y = m.groupValues[1].toIntOrNull()
            val mo = m.groupValues[2].toIntOrNull()
            if (y != null && mo != null) {
                saneEpochMillis(y, mo, 1)?.let { return it }
            }
        }
        FILENAME_LEADING_YEAR_REGEX.find(fileName.trim())?.let { m ->
            val y = m.groupValues[1].toIntOrNull()
            if (y != null) {
                saneEpochMillis(y, 1, 1)?.let { return it }
            }
        }
        return null
    }

    private fun saneEpochMillis(y: Int, mo: Int, d: Int, h: Int = 12, mi: Int = 0, s: Int = 0): Long? {
        val maxYear = LocalDate.now(ZoneOffset.UTC).year + 1
        if (y !in 1950..maxYear || mo !in 1..12 || d !in 1..31) return null
        return runCatching {
            LocalDate.of(y, mo, d).atTime(h.coerceIn(0, 23), mi.coerceIn(0, 59), s.coerceIn(0, 59))
                .toInstant(ZoneOffset.UTC).toEpochMilli()
        }.getOrNull()
    }

    fun toIsoDate(epochMillis: Long): String =
        if (epochMillis <= 0L) "" else UTC_ISO_DATE.format(Instant.ofEpochMilli(epochMillis))

    fun isoDateToEpochMillis(isoDate: String): Long? {
        val date = parseStartDate(isoDate) ?: return null
        return date.atTime(12, 0, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    }

    fun parseStartDate(startDateIso: String?): LocalDate? {
        val clean = startDateIso?.trim().orEmpty()
        if (clean.isBlank()) return null
        return runCatching { LocalDate.parse(clean) }.getOrNull()
    }

    fun isOnOrAfterStartDate(takenAtMillis: Long, startDateIso: String?): Boolean {
        val cutoff = parseStartDate(startDateIso) ?: return true
        // Undated items are kept so the user can review and assign their real date rather than silently dropping them.
        if (takenAtMillis <= 0L) return true
        val itemDate = Instant.ofEpochMilli(takenAtMillis).atZone(ZoneOffset.UTC).toLocalDate()
        return !itemDate.isBefore(cutoff)
    }

    fun archiveYearFolderName(year: Int): String =
        if (year > 0) year.toString() else NEEDS_DATE_REVIEW_FOLDER

    fun formatAlbumDateLabel(album: PhotoAlbumRecord): String = when {
        album.startDateIso.isNotBlank() && album.endDateIso.isNotBlank() && album.startDateIso != album.endDateIso ->
            "${album.startDateIso} – ${album.endDateIso}"
        album.startDateIso.isNotBlank() -> album.startDateIso
        album.year > 0 -> album.year.toString()
        else -> "Undated · Needs Date Review"
    }

    fun sanitizeFolderSegment(raw: String, fallback: String = "Archive"): String {
        val cleaned = raw.trim()
            .replace(Regex("[\\\\/:*?\"<>|]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(80)
        return cleaned.ifBlank { fallback }
    }

    fun buildAlbumFolderName(year: Int, title: String, startDateIso: String = ""): String {
        if (year <= 0) return sanitizeFolderSegment(title, fallback = "Undated")
        val safeTitle = sanitizeFolderSegment(title, fallback = "$year Highlights")
        if (safeTitle.startsWith("$year")) return safeTitle
        val ymPrefix = if (startDateIso.length >= 7 && startDateIso.startsWith("$year-")) {
            startDateIso.substring(0, 7)
        } else {
            year.toString()
        }
        return sanitizeFolderSegment("$ymPrefix $safeTitle", fallback = "$ymPrefix Highlights")
    }

    fun isAutoMonthlyBucketTitle(title: String): Boolean {
        val clean = title.trim()
        return clean.equals(NEEDS_DATE_REVIEW_FOLDER, ignoreCase = true) ||
            AUTO_MONTHLY_TITLE_REGEX.matches(clean)
    }

    fun canonicalDateFolderSegments(takenDateIso: String): List<String> {
        val date = parseStartDate(takenDateIso)
        return if (date == null) {
            listOf(PHOTOS_ROOT_FOLDER, NEEDS_DATE_REVIEW_FOLDER)
        } else {
            val year = String.format(Locale.US, "%04d", date.year)
            val yearMonth = String.format(Locale.US, "%04d-%02d", date.year, date.monthValue)
            listOf(PHOTOS_ROOT_FOLDER, year, yearMonth)
        }
    }

    fun canonicalDateRelPath(takenAtMillis: Long, takenDateIso: String, originalFileName: String): String {
        val fileName = buildCanonicalArchiveFileName(takenAtMillis, originalFileName)
        return (canonicalDateFolderSegments(takenDateIso) + fileName).joinToString("/")
    }

    fun albumCollectionBaseName(album: PhotoAlbumRecord): String {
        val prefix = when {
            album.startDateIso.length >= 7 -> album.startDateIso.substring(0, 7)
            album.year > 0 -> album.year.toString()
            else -> ""
        }
        val cleanTitle = sanitizeFolderSegment(album.title, fallback = "Album")
        return if (prefix.isNotBlank() && !cleanTitle.startsWith(prefix.take(4))) {
            sanitizeFolderSegment("$prefix $cleanTitle", fallback = cleanTitle)
        } else {
            cleanTitle
        }
    }

    fun formatMonthYearHeader(yearMonthKey: String): String {
        val parts = yearMonthKey.split("-")
        if (parts.size != 2) return yearMonthKey
        val y = parts[0].toIntOrNull() ?: return yearMonthKey
        val m = parts[1].toIntOrNull()?.takeIf { it in 1..12 } ?: return yearMonthKey
        val monthName = java.time.Month.of(m).name.lowercase(Locale.US).replaceFirstChar { it.uppercase(Locale.US) }
        return "$monthName $y"
    }

    fun buildCanonicalArchiveFileName(takenAtMillis: Long, originalFileName: String): String {
        val cleanOrig = sanitizeFolderSegment(originalFileName, fallback = "photo.jpg")
            .replace(' ', '_')
        if (takenAtMillis <= 0L) return cleanOrig
        val prefix = UTC_FILE_TIMESTAMP.format(Instant.ofEpochMilli(takenAtMillis))
        return if (cleanOrig.startsWith(prefix.take(10))) cleanOrig else "${prefix}_$cleanOrig"
    }

    fun defaultMonthlyAlbumTitle(takenDateIso: String): Pair<Int, String> {
        val date = parseStartDate(takenDateIso) ?: return 0 to NEEDS_DATE_REVIEW_FOLDER
        val monthName = date.month.name.lowercase(Locale.US).replaceFirstChar { it.uppercase(Locale.US) }
        return date.year to "$monthName ${date.year}"
    }

    fun renderAlbumMarkdown(album: PhotoAlbumRecord, photos: List<ArchivedPhotoRecord>): String {
        val sorted = photos.sortedWith(compareBy<ArchivedPhotoRecord> { it.takenAtMillis }.thenBy { it.originalFileName })
        return buildString {
            appendLine("# ${album.title}")
            appendLine()
            val dateLine = when {
                album.startDateIso.isNotBlank() && album.endDateIso.isNotBlank() && album.startDateIso != album.endDateIso ->
                    "${album.startDateIso} to ${album.endDateIso}"
                album.startDateIso.isNotBlank() -> album.startDateIso
                album.year > 0 -> album.year.toString()
                else -> "Undated"
            }
            appendLine("- **Dates:** $dateLine")
            if (album.locationSummary.isNotBlank()) appendLine("- **Location:** ${album.locationSummary}")
            val photoWord = if (sorted.size == 1) "item" else "items"
            appendLine("- **Collection:** ${sorted.size} $photoWord (pointers into `Photos/`)")
            if (album.tags.isNotEmpty()) appendLine("- **Tags:** ${album.tags.joinToString(", ")}")
            appendLine()
            if (album.notesMarkdown.isNotBlank()) {
                appendLine("## Notes")
                appendLine()
                appendLine(album.notesMarkdown.trim())
                appendLine()
            }
            if (sorted.isNotEmpty()) {
                appendLine("## Photos and Videos")
                appendLine()
                for (p in sorted) {
                    val relPointer = if (p.archiveRelPath.isNotBlank()) "../${p.archiveRelPath}" else p.originalFileName
                    val parts = mutableListOf<String>()
                    parts.add(p.takenDateIso.ifBlank { "Undated" })
                    if (p.locationLabel.isNotBlank()) parts.add(p.locationLabel)
                    if (p.caption.isNotBlank()) parts.add(p.caption)
                    if (p.peopleTags.isNotEmpty()) parts.add("People: ${p.peopleTags.joinToString(", ")}")
                    if (p.tags.isNotEmpty()) parts.add("Tags: ${p.tags.joinToString(", ")}")
                    val detail = if (parts.isEmpty()) "" else " — ${parts.joinToString(" · ")}"
                    appendLine("- `$relPointer`$detail")
                }
            }
        }
    }

    fun encodeAlbumJson(album: PhotoAlbumRecord, photos: List<ArchivedPhotoRecord>): String {
        val obj = JSONObject().apply {
            put("schemaVersion", 2)
            put("collectionType", "pointer-album")
            put("album", encodeAlbumRecord(album))
            put("photos", JSONArray().apply {
                photos.sortedBy { it.takenAtMillis }.forEach { put(encodeArchivedPhoto(it)) }
            })
        }
        return obj.toString(2)
    }

    fun encodeArchiveIndex(index: PhotoArchiveIndex): String {
        val obj = JSONObject().apply {
            put("schemaVersion", index.schemaVersion)
            put("updatedAtMillis", index.updatedAtMillis)
            put("albums", JSONArray().apply { index.albums.forEach { put(encodeAlbumRecord(it)) } })
            put("photos", JSONArray().apply { index.photos.forEach { put(encodeArchivedPhoto(it)) } })
            put("skippedHashes", JSONArray().apply { index.skippedHashes.sorted().forEach { put(it) } })
        }
        return obj.toString(2)
    }

    fun decodeArchiveIndex(rawJson: String): PhotoArchiveIndex {
        val obj = JSONObject(rawJson)
        val albumsArr = obj.optJSONArray("albums") ?: JSONArray()
        val albums = mutableListOf<PhotoAlbumRecord>()
        for (i in 0 until albumsArr.length()) {
            albumsArr.optJSONObject(i)?.let { albums.add(decodeAlbumRecord(it)) }
        }
        val photosArr = obj.optJSONArray("photos") ?: JSONArray()
        val photos = mutableListOf<ArchivedPhotoRecord>()
        for (i in 0 until photosArr.length()) {
            photosArr.optJSONObject(i)?.let { photos.add(decodeArchivedPhoto(it)) }
        }
        val skippedArr = obj.optJSONArray("skippedHashes") ?: JSONArray()
        val skipped = LinkedHashSet<String>()
        for (i in 0 until skippedArr.length()) {
            skippedArr.optString(i).takeIf { it.isNotBlank() }?.let { skipped.add(it) }
        }
        return PhotoArchiveIndex(
            schemaVersion = obj.optInt("schemaVersion", 1),
            updatedAtMillis = obj.optLong("updatedAtMillis", 0L),
            albums = albums,
            photos = photos,
            skippedHashes = skipped,
        )
    }

    fun encodeConfig(config: PhotoArchiveConfig): String {
        val obj = JSONObject().apply {
            put("archiveTarget", JSONObject().apply {
                put("locationKind", config.archiveTarget.locationKind.name)
                put("folderRef", config.archiveTarget.folderRef)
                put("folderName", config.archiveTarget.folderName)
            })
            put("sources", JSONArray().apply {
                config.sources.forEach { s ->
                    put(JSONObject().apply {
                        put("id", s.id)
                        put("label", s.label)
                        put("locationKind", s.locationKind.name)
                        put("folderRef", s.folderRef)
                        put("folderName", s.folderName)
                        put("mode", s.mode.name)
                        put("startDateIso", s.startDateIso)
                        put("enabled", s.enabled)
                        put("lastScannedAtMillis", s.lastScannedAtMillis)
                        put("lastTakeoutRenewedIso", s.lastTakeoutRenewedIso)
                        put("processedZipKeys", JSONArray().apply { s.processedZipKeys.forEach { put(it) } })
                        put("pendingTrashZipIds", JSONArray().apply { s.pendingTrashZipIds.forEach { put(it) } })
                    })
                }
            })
            put("lastIndexSyncedAtMillis", config.lastIndexSyncedAtMillis)
            put("annualTakeoutReminderEnabled", config.annualTakeoutReminderEnabled)
        }
        return obj.toString(2)
    }

    fun decodeConfig(rawJson: String): PhotoArchiveConfig {
        val obj = JSONObject(rawJson)
        val targetObj = obj.optJSONObject("archiveTarget")
        val target = if (targetObj != null) {
            ArchiveStorageTarget(
                locationKind = runCatching { PhotoLocationKind.valueOf(targetObj.optString("locationKind")) }
                    .getOrDefault(PhotoLocationKind.GOOGLE_DRIVE_FOLDER),
                folderRef = targetObj.optString("folderRef"),
                folderName = targetObj.optString("folderName", "Family Photos Archive"),
            )
        } else {
            ArchiveStorageTarget()
        }
        val sourcesArr = obj.optJSONArray("sources") ?: JSONArray()
        val sources = mutableListOf<PhotoIntakeSource>()
        for (i in 0 until sourcesArr.length()) {
            val s = sourcesArr.optJSONObject(i) ?: continue
            val processed = LinkedHashSet<String>()
            s.optJSONArray("processedZipKeys")?.let { arr ->
                for (j in 0 until arr.length()) arr.optString(j).takeIf { it.isNotBlank() }?.let(processed::add)
            }
            val pendingTrash = LinkedHashSet<String>()
            s.optJSONArray("pendingTrashZipIds")?.let { arr ->
                for (j in 0 until arr.length()) arr.optString(j).takeIf { it.isNotBlank() }?.let(pendingTrash::add)
            }
            sources.add(
                PhotoIntakeSource(
                    id = s.optString("id").ifBlank { UUID.randomUUID().toString() },
                    label = s.optString("label", "Photos"),
                    locationKind = runCatching { PhotoLocationKind.valueOf(s.optString("locationKind")) }
                        .getOrDefault(PhotoLocationKind.GOOGLE_DRIVE_FOLDER),
                    folderRef = s.optString("folderRef"),
                    folderName = s.optString("folderName"),
                    mode = runCatching { PhotoSourceMode.valueOf(s.optString("mode")) }
                        .getOrDefault(PhotoSourceMode.TRIAGE),
                    startDateIso = s.optString("startDateIso"),
                    enabled = s.optBoolean("enabled", true),
                    lastScannedAtMillis = s.optLong("lastScannedAtMillis", 0L),
                    lastTakeoutRenewedIso = s.optString("lastTakeoutRenewedIso"),
                    processedZipKeys = processed,
                    pendingTrashZipIds = pendingTrash,
                ),
            )
        }
        return PhotoArchiveConfig(
            archiveTarget = target,
            sources = sources,
            lastIndexSyncedAtMillis = obj.optLong("lastIndexSyncedAtMillis", 0L),
            annualTakeoutReminderEnabled = obj.optBoolean("annualTakeoutReminderEnabled", true),
        )
    }

    fun encodeIntakeQueue(items: List<PhotoIntakeItem>): String {
        val arr = JSONArray()
        for (item in items) {
            arr.put(JSONObject().apply {
                put("id", item.id)
                put("sha256", item.sha256)
                put("sourceId", item.sourceId)
                put("sourceLabel", item.sourceLabel)
                put("sourceZipKey", item.sourceZipKey)
                put("sourceZipName", item.sourceZipName)
                put("zipEntryPath", item.zipEntryPath)
                put("originalFileName", item.originalFileName)
                put("mimeType", item.mimeType)
                put("mediaType", item.mediaType.name)
                put("sizeBytes", item.sizeBytes)
                put("takenAtMillis", item.takenAtMillis)
                put("takenDateIso", item.takenDateIso)
                item.latitude?.let { put("latitude", it) }
                item.longitude?.let { put("longitude", it) }
                put("locationLabel", item.locationLabel)
                put("googleDescription", item.googleDescription)
                put("takeoutAlbumName", item.takeoutAlbumName)
                put("peopleTags", JSONArray(item.peopleTags))
                put("suggestedAlbumTitle", item.suggestedAlbumTitle)
                put("aiCaption", item.aiCaption)
                put("aiTags", JSONArray(item.aiTags))
                put("cachedThumbPath", item.cachedThumbPath)
                put("decision", item.decision.name)
                put("assignedAlbumId", item.assignedAlbumId)
                put("assignedAlbumTitle", item.assignedAlbumTitle)
                put("userCaption", item.userCaption)
                put("userTags", JSONArray(item.userTags))
            })
        }
        return arr.toString(2)
    }

    fun decodeIntakeQueue(rawJson: String): List<PhotoIntakeItem> {
        val arr = JSONArray(rawJson)
        val out = mutableListOf<PhotoIntakeItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                PhotoIntakeItem(
                    id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                    sha256 = o.optString("sha256"),
                    sourceId = o.optString("sourceId"),
                    sourceLabel = o.optString("sourceLabel"),
                    sourceZipKey = o.optString("sourceZipKey"),
                    sourceZipName = o.optString("sourceZipName"),
                    zipEntryPath = o.optString("zipEntryPath"),
                    originalFileName = o.optString("originalFileName"),
                    mimeType = o.optString("mimeType", "image/jpeg"),
                    mediaType = runCatching { PhotoMediaType.valueOf(o.optString("mediaType")) }
                        .getOrDefault(PhotoMediaType.PHOTO),
                    sizeBytes = o.optLong("sizeBytes", 0L),
                    takenAtMillis = o.optLong("takenAtMillis", 0L),
                    takenDateIso = o.optString("takenDateIso"),
                    latitude = if (o.has("latitude")) o.optDouble("latitude").takeIf { !it.isNaN() } else null,
                    longitude = if (o.has("longitude")) o.optDouble("longitude").takeIf { !it.isNaN() } else null,
                    locationLabel = o.optString("locationLabel"),
                    googleDescription = o.optString("googleDescription"),
                    takeoutAlbumName = o.optString("takeoutAlbumName"),
                    peopleTags = readStringList(o.optJSONArray("peopleTags")),
                    suggestedAlbumTitle = o.optString("suggestedAlbumTitle"),
                    aiCaption = o.optString("aiCaption"),
                    aiTags = readStringList(o.optJSONArray("aiTags")),
                    cachedThumbPath = o.optString("cachedThumbPath"),
                    decision = runCatching { PhotoTriageDecision.valueOf(o.optString("decision")) }
                        .getOrDefault(PhotoTriageDecision.PENDING),
                    assignedAlbumId = o.optString("assignedAlbumId"),
                    assignedAlbumTitle = o.optString("assignedAlbumTitle"),
                    userCaption = o.optString("userCaption"),
                    userTags = readStringList(o.optJSONArray("userTags")),
                ),
            )
        }
        return out
    }

    /**
     * Deterministically groups unorganized items into candidate event/trip albums using
     * existing Takeout album hints, capture-date continuity (<= 3 day gap), and GPS proximity (<= 35 km).
     * Never performs duplicate or burst elimination.
     */
    fun clusterItemsIntoCandidateAlbums(items: List<PhotoIntakeItem>): List<AiAlbumSuggestion> {
        if (items.isEmpty()) return emptyList()
        val suggestions = mutableListOf<AiAlbumSuggestion>()

        // 1. Respect explicit Takeout album names first
        val byTakeoutAlbum = items.filter { it.takeoutAlbumName.isNotBlank() }.groupBy { it.takeoutAlbumName }
        for ((albumName, group) in byTakeoutAlbum) {
            val sorted = group.sortedBy { it.takenAtMillis }
            val dated = sorted.filter { it.takenDateIso.isNotBlank() }
            val range = when {
                dated.isEmpty() -> "Undated"
                dated.first().takenDateIso == dated.last().takenDateIso -> dated.first().takenDateIso
                else -> "${dated.first().takenDateIso} to ${dated.last().takenDateIso}"
            }
            val loc = sorted.firstNotNullOfOrNull { it.locationLabel.takeIf(String::isNotBlank) }.orEmpty()
            val tags = sorted.flatMap { it.effectiveTags }.distinct().take(6)
            suggestions.add(
                AiAlbumSuggestion(
                    suggestedTitle = albumName,
                    dateRangeLabel = range,
                    locationHint = loc,
                    summary = "${sorted.size} ${if (sorted.size == 1) "item" else "items"} from Google Takeout album \"$albumName\".",
                    tags = tags,
                    itemIds = sorted.map { it.id },
                    usedGemini = false,
                ),
            )
        }

        // 2. Keep undated loose items in a dedicated Needs Date Review group
        val looseItems = items.filter { it.takeoutAlbumName.isBlank() }
        val (undatedLoose, datedLoose) = looseItems.partition { it.takenDateIso.isBlank() || it.takenAtMillis <= 0L }
        if (undatedLoose.isNotEmpty()) {
            suggestions.add(
                AiAlbumSuggestion(
                    suggestedTitle = NEEDS_DATE_REVIEW_FOLDER,
                    dateRangeLabel = "Undated",
                    locationHint = "",
                    summary = "${undatedLoose.size} ${if (undatedLoose.size == 1) "item" else "items"} without a verified capture date.",
                    tags = listOf("needs-date-review"),
                    itemIds = undatedLoose.map { it.id },
                    usedGemini = false,
                ),
            )
        }

        // 3. Cluster remaining dated items by date continuity (<= 3 days) and GPS proximity
        val remaining = datedLoose.sortedBy { it.takenAtMillis }
        if (remaining.isEmpty()) return suggestions

        val clusters = mutableListOf<MutableList<PhotoIntakeItem>>()
        for (item in remaining) {
            val lastCluster = clusters.lastOrNull()
            if (lastCluster == null) {
                clusters.add(mutableListOf(item))
                continue
            }
            val prev = lastCluster.last()
            val gapHours = ((item.takenAtMillis - prev.takenAtMillis).coerceAtLeast(0L)) / 3_600_000.0
            val farApartKm = if (item.latitude != null && item.longitude != null && prev.latitude != null && prev.longitude != null) {
                haversineKm(prev.latitude, prev.longitude, item.latitude, item.longitude)
            } else {
                0.0
            }
            val sameCluster = gapHours <= 72.0 && (farApartKm <= 60.0 || gapHours <= 12.0)
            if (sameCluster) {
                lastCluster.add(item)
            } else {
                clusters.add(mutableListOf(item))
            }
        }

        for (cluster in clusters) {
            val start = cluster.first().takenDateIso
            val end = cluster.last().takenDateIso
            val range = if (start == end) start else "$start to $end"
            val loc = cluster.firstNotNullOfOrNull { it.locationLabel.takeIf(String::isNotBlank) }.orEmpty()
            val (_, monthLabel) = defaultMonthlyAlbumTitle(start)
            val title = if (loc.isNotBlank()) "$loc ($monthLabel)" else "Memories — $range"
            val tags = cluster.flatMap { it.effectiveTags }.distinct().take(6)
            suggestions.add(
                AiAlbumSuggestion(
                    suggestedTitle = title,
                    dateRangeLabel = range,
                    locationHint = loc,
                    summary = "${cluster.size} ${if (cluster.size == 1) "item" else "items"} captured around $range.",
                    tags = tags,
                    itemIds = cluster.map { it.id },
                    usedGemini = false,
                ),
            )
        }
        return suggestions
    }

    internal fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        return 2.0 * r * atan2(sqrt(a), sqrt((1.0 - a).coerceAtLeast(0.0)))
    }

    fun findSequentialFilenameNeighbors(
        target: ArchivedPhotoRecord,
        datedPhotos: List<ArchivedPhotoRecord>,
        limit: Int = 4,
    ): List<ArchivedPhotoRecord> {
        val m = SEQ_FILENAME_REGEX.matchEntire(target.originalFileName.trim()) ?: return emptyList()
        val prefix = m.groupValues[1].lowercase(Locale.ROOT)
        val seq = m.groupValues[2].toLongOrNull() ?: return emptyList()
        val candidates = ArrayList<Pair<Long, ArchivedPhotoRecord>>()
        for (p in datedPhotos) {
            if (p.id == target.id || p.takenDateIso.isBlank()) continue
            val pm = SEQ_FILENAME_REGEX.matchEntire(p.originalFileName.trim()) ?: continue
            if (!pm.groupValues[1].equals(prefix, ignoreCase = true)) continue
            val pSeq = pm.groupValues[2].toLongOrNull() ?: continue
            val diff = kotlin.math.abs(pSeq - seq)
            if (diff in 1L..80L) {
                candidates.add(diff to p)
            }
        }
        return candidates.sortedBy { it.first }.take(limit).map { it.second }
    }

    internal fun holidayHintForDate(dateIso: String): String {
        val d = parseStartDate(dateIso) ?: return ""
        return when {
            d.monthValue == 12 && d.dayOfMonth in 24..26 -> "Christmas ${d.year}"
            d.monthValue == 12 && d.dayOfMonth == 31 -> "New Year's Eve ${d.year}"
            d.monthValue == 1 && d.dayOfMonth == 1 -> "New Year's Day ${d.year}"
            d.monthValue == 10 && d.dayOfMonth in 29..31 -> "Halloween ${d.year}"
            d.monthValue == 7 && d.dayOfMonth in 3..5 -> "Fourth of July ${d.year}"
            d.monthValue == 11 && d.dayOfMonth in 22..29 -> "Thanksgiving ${d.year}"
            d.monthValue == 2 && d.dayOfMonth == 14 -> "Valentine's Day ${d.year}"
            else -> ""
        }
    }

    /**
     * Scans dated photos in the archive that are not yet in a curated album and discovers
     * high-signal candidate event/trip/holiday collections for the AI Album Creator.
     */
    fun discoverCandidateArchiveAlbums(
        index: PhotoArchiveIndex,
        maxCandidates: Int = 12,
    ): List<AiAlbumSuggestion> {
        val curatedIds = index.curatedAlbums().mapTo(HashSet()) { it.id }
        val explicitlyCoveredPhotoIds = HashSet<String>()
        index.curatedAlbums().forEach { alb ->
            explicitlyCoveredPhotoIds.addAll(alb.photoIds)
        }
        val uncuratedDated = index.photos.filter { p ->
            p.takenDateIso.isNotBlank() &&
                p.takenAtMillis > 0L &&
                p.id !in explicitlyCoveredPhotoIds &&
                p.allAlbumIds().none { it in curatedIds }
        }.sortedBy { it.takenAtMillis }
        if (uncuratedDated.isEmpty()) return emptyList()

        val clusters = mutableListOf<MutableList<ArchivedPhotoRecord>>()
        for (p in uncuratedDated) {
            val last = clusters.lastOrNull()
            if (last == null) {
                clusters.add(mutableListOf(p))
                continue
            }
            val prev = last.last()
            val gapHours = ((p.takenAtMillis - prev.takenAtMillis).coerceAtLeast(0L)) / 3_600_000.0
            val distKm = if (p.latitude != null && p.longitude != null && prev.latitude != null && prev.longitude != null) {
                haversineKm(prev.latitude, prev.longitude, p.latitude, p.longitude)
            } else {
                0.0
            }
            val sameEvent = (gapHours <= 48.0 && (distKm <= 80.0 || gapHours <= 10.0)) ||
                (gapHours <= 96.0 && distKm in 0.001..50.0 && last.size >= 4)
            if (sameEvent && last.size < 180) {
                last.add(p)
            } else {
                clusters.add(mutableListOf(p))
            }
        }

        data class ScoredCluster(
            val score: Double,
            val yearMonth: String,
            val suggestion: AiAlbumSuggestion,
        )

        val scored = clusters.mapNotNull { group ->
            val start = group.first().takenDateIso
            val end = group.last().takenDateIso
            val holiday = group.firstNotNullOfOrNull { holidayHintForDate(it.takenDateIso).takeIf(String::isNotBlank) }.orEmpty()
            val minSize = if (holiday.isNotBlank()) 3 else 6
            if (group.size < minSize) return@mapNotNull null

            val loc = group.firstNotNullOfOrNull { it.locationLabel.takeIf(String::isNotBlank) }.orEmpty()
            val people = group.flatMap { it.peopleTags }.distinct().take(4)
            val tags = group.flatMap { it.tags }.filterNot { it == "needs-date-review" }.distinct().take(6)
            val hasGps = group.any { it.latitude != null && it.longitude != null }
            val range = if (start == end) start else "$start to $end"
            val title = when {
                holiday.isNotBlank() -> holiday
                loc.isNotBlank() -> "$loc · ${formatMonthYearHeader(start.take(7))}"
                else -> "Highlights · $range"
            }
            val summary = buildString {
                val itemWord = if (group.size == 1) "item" else "items"
                append("${group.size} $itemWord captured $range")
                if (loc.isNotBlank()) append(" in $loc")
                if (people.isNotEmpty()) append(" featuring ${people.joinToString(", ")}")
                append(".")
            }
            val score = group.size.toDouble().coerceAtMost(80.0) +
                (if (holiday.isNotBlank()) 35.0 else 0.0) +
                (if (loc.isNotBlank()) 20.0 else 0.0) +
                (if (hasGps) 10.0 else 0.0) +
                (if (start != end) 15.0 else 0.0)
            ScoredCluster(
                score = score,
                yearMonth = start.take(7),
                suggestion = AiAlbumSuggestion(
                    suggestedTitle = title,
                    dateRangeLabel = range,
                    locationHint = loc,
                    summary = summary,
                    tags = tags,
                    itemIds = group.map { it.id },
                    usedGemini = false,
                ),
            )
        }.sortedByDescending { it.score }

        // Diversify across months so suggestions showcase events from across the archive
        val chosen = mutableListOf<AiAlbumSuggestion>()
        val seenMonths = HashMap<String, Int>()
        for (c in scored) {
            val count = seenMonths[c.yearMonth] ?: 0
            if (count >= 2 && chosen.size < maxCandidates) continue
            chosen.add(c.suggestion)
            seenMonths[c.yearMonth] = count + 1
            if (chosen.size >= maxCandidates) break
        }
        if (chosen.size < maxCandidates) {
            val chosenIds = chosen.mapTo(HashSet()) { it.id }
            for (c in scored) {
                if (c.suggestion.id !in chosenIds) {
                    chosen.add(c.suggestion)
                    if (chosen.size >= maxCandidates) break
                }
            }
        }
        return chosen
    }

    private fun encodeAlbumRecord(a: PhotoAlbumRecord): JSONObject = JSONObject().apply {
        put("id", a.id)
        put("title", a.title)
        put("folderName", a.folderName)
        put("year", a.year)
        put("startDateIso", a.startDateIso)
        put("endDateIso", a.endDateIso)
        put("locationSummary", a.locationSummary)
        put("notesMarkdown", a.notesMarkdown)
        put("tags", JSONArray(a.tags))
        put("coverPhotoId", a.coverPhotoId)
        put("archiveFolderRef", a.archiveFolderRef)
        put("photoIds", JSONArray(a.photoIds))
        put("isCurated", a.isCurated)
        put("updatedAtMillis", a.updatedAtMillis)
    }

    private fun decodeAlbumRecord(o: JSONObject): PhotoAlbumRecord {
        val title = o.optString("title", "Untitled Album")
        val notes = o.optString("notesMarkdown")
        val tags = readStringList(o.optJSONArray("tags"))
        val inferredCurated = !(isAutoMonthlyBucketTitle(title) && notes.isBlank() && tags.isEmpty())
        return PhotoAlbumRecord(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
            title = title,
            folderName = o.optString("folderName").ifBlank { buildAlbumFolderName(o.optInt("year", 2026), title) },
            year = o.optInt("year", 2026),
            startDateIso = o.optString("startDateIso"),
            endDateIso = o.optString("endDateIso"),
            locationSummary = o.optString("locationSummary"),
            notesMarkdown = notes,
            tags = tags,
            coverPhotoId = o.optString("coverPhotoId"),
            archiveFolderRef = o.optString("archiveFolderRef"),
            photoIds = readStringList(o.optJSONArray("photoIds")),
            isCurated = if (o.has("isCurated")) o.optBoolean("isCurated", inferredCurated) else inferredCurated,
            updatedAtMillis = o.optLong("updatedAtMillis", 0L),
        )
    }

    private fun encodeArchivedPhoto(p: ArchivedPhotoRecord): JSONObject = JSONObject().apply {
        put("id", p.id)
        put("sha256", p.sha256)
        put("archiveRelPath", p.archiveRelPath)
        put("archiveFileRef", p.archiveFileRef)
        put("originalFileName", p.originalFileName)
        put("mimeType", p.mimeType)
        put("mediaType", p.mediaType.name)
        put("sizeBytes", p.sizeBytes)
        put("takenAtMillis", p.takenAtMillis)
        put("takenDateIso", p.takenDateIso)
        put("sourceLabel", p.sourceLabel)
        put("albumId", p.albumId)
        put("albumTitle", p.albumTitle)
        if (p.albumIds.isNotEmpty()) put("albumIds", JSONArray(p.albumIds))
        p.latitude?.let { put("latitude", it) }
        p.longitude?.let { put("longitude", it) }
        put("locationLabel", p.locationLabel)
        put("caption", p.caption)
        put("tags", JSONArray(p.tags))
        put("peopleTags", JSONArray(p.peopleTags))
        put("aiSummary", p.aiSummary)
        put("cachedThumbPath", p.cachedThumbPath)
        put("addedAtMillis", p.addedAtMillis)
        if (p.publishedTo.isNotEmpty()) {
            put("publishedTo", JSONObject().apply {
                p.publishedTo.forEach { (provider, rec) ->
                    put(provider, JSONObject().apply {
                        put("provider", rec.provider)
                        put("externalId", rec.externalId)
                        put("albumName", rec.albumName)
                        put("publishedAtMillis", rec.publishedAtMillis)
                    })
                }
            })
        }
    }

    private fun decodeArchivedPhoto(o: JSONObject): ArchivedPhotoRecord {
        val pubMap = LinkedHashMap<String, PhotoPublishRecord>()
        o.optJSONObject("publishedTo")?.let { pubObj ->
            val keys = pubObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val rec = pubObj.optJSONObject(k) ?: continue
                pubMap[k] = PhotoPublishRecord(
                    provider = rec.optString("provider", k),
                    externalId = rec.optString("externalId"),
                    albumName = rec.optString("albumName"),
                    publishedAtMillis = rec.optLong("publishedAtMillis", 0L),
                )
            }
        }
        return ArchivedPhotoRecord(
            id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
            sha256 = o.optString("sha256"),
            archiveRelPath = o.optString("archiveRelPath"),
            archiveFileRef = o.optString("archiveFileRef"),
            originalFileName = o.optString("originalFileName"),
            mimeType = o.optString("mimeType", "image/jpeg"),
            mediaType = runCatching { PhotoMediaType.valueOf(o.optString("mediaType")) }
                .getOrDefault(PhotoMediaType.PHOTO),
            sizeBytes = o.optLong("sizeBytes", 0L),
            takenAtMillis = o.optLong("takenAtMillis", 0L),
            takenDateIso = o.optString("takenDateIso"),
            sourceLabel = o.optString("sourceLabel"),
            albumId = o.optString("albumId"),
            albumTitle = o.optString("albumTitle"),
            albumIds = readStringList(o.optJSONArray("albumIds")),
            latitude = if (o.has("latitude")) o.optDouble("latitude").takeIf { !it.isNaN() } else null,
            longitude = if (o.has("longitude")) o.optDouble("longitude").takeIf { !it.isNaN() } else null,
            locationLabel = o.optString("locationLabel"),
            caption = o.optString("caption"),
            tags = readStringList(o.optJSONArray("tags")),
            peopleTags = readStringList(o.optJSONArray("peopleTags")),
            aiSummary = o.optString("aiSummary"),
            cachedThumbPath = o.optString("cachedThumbPath"),
            addedAtMillis = o.optLong("addedAtMillis", 0L),
            publishedTo = pubMap,
        )
    }

    fun findOnThisDayMemories(
        photos: List<ArchivedPhotoRecord>,
        today: LocalDate = LocalDate.now(ZoneOffset.UTC),
    ): Pair<String, List<ArchivedPhotoRecord>> {
        val dated = photos.mapNotNull { p ->
            val d = parseStartDate(p.takenDateIso) ?: return@mapNotNull null
            p to d
        }
        val monthName = today.month.name.lowercase(Locale.US).replaceFirstChar { it.uppercase(Locale.US) }
        val exact = dated.filter { (_, d) ->
            d.monthValue == today.monthValue && d.dayOfMonth == today.dayOfMonth && d.year < today.year
        }.sortedByDescending { it.second }.map { it.first }
        if (exact.isNotEmpty()) {
            return "On This Day · $monthName ${today.dayOfMonth}" to exact
        }
        val exactAnyYear = dated.filter { (_, d) ->
            d.monthValue == today.monthValue && d.dayOfMonth == today.dayOfMonth
        }.sortedByDescending { it.second }.map { it.first }
        if (exactAnyYear.isNotEmpty()) {
            return "On This Day · $monthName ${today.dayOfMonth}" to exactAnyYear
        }
        val thisWeek = dated.filter { (_, d) ->
            val shifted = runCatching { LocalDate.of(today.year, d.monthValue, d.dayOfMonth.coerceAtMost(28)) }.getOrNull()
                ?: return@filter false
            kotlin.math.abs(shifted.dayOfYear - today.dayOfYear) <= 3 && d.year < today.year
        }.sortedByDescending { it.second }.map { it.first }
        if (thisWeek.isNotEmpty()) {
            return "This Week in Family History" to thisWeek
        }
        val recent = dated.sortedByDescending { it.first.takenAtMillis }.take(12).map { it.first }
        return "Recent Archive Highlights" to recent
    }

    fun buildYearSummaries(index: PhotoArchiveIndex): List<PhotoYearSummary> {
        val curatedAlbumsByYear = index.curatedAlbums().filter { it.year > 0 }.groupBy { it.year }
        val photosByYear = index.photos.mapNotNull { p ->
            val y = p.takenDateIso.take(4).toIntOrNull() ?: return@mapNotNull null
            if (y <= 0) null else y to p
        }.groupBy({ it.first }, { it.second })

        val years = (curatedAlbumsByYear.keys + photosByYear.keys).sortedDescending()
        return years.map { year ->
            val yearPhotos = photosByYear[year].orEmpty().sortedByDescending { it.takenAtMillis }
            val yearAlbums = curatedAlbumsByYear[year].orEmpty()
            val videoCount = yearPhotos.count { it.mediaType == PhotoMediaType.VIDEO }
            val photoCount = yearPhotos.size - videoCount
            PhotoYearSummary(
                year = year,
                photoCount = photoCount,
                videoCount = videoCount,
                albumCount = yearAlbums.size,
                coverPhoto = yearPhotos.firstOrNull { it.mediaType == PhotoMediaType.PHOTO } ?: yearPhotos.firstOrNull(),
                topAlbums = yearAlbums.sortedByDescending { it.startDateIso }.take(4).map { it.title },
                topPeople = yearPhotos.flatMap { it.peopleTags }.groupingBy { it }.eachCount()
                    .entries.sortedByDescending { it.value }.take(5).map { it.key },
                topTags = yearPhotos.flatMap { it.tags }.filterNot { it == "needs-date-review" }
                    .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(6).map { it.key },
            )
        }
    }

    fun clusterGpsPhotos(
        photos: List<ArchivedPhotoRecord>,
        radiusKm: Double = 25.0,
    ): List<PhotoMapCluster> {
        val gpsPhotos = photos.filter { it.latitude != null && it.longitude != null }
            .sortedByDescending { it.takenAtMillis }
        if (gpsPhotos.isEmpty()) return emptyList()

        data class MutableCluster(
            var sumLat: Double,
            var sumLon: Double,
            val items: MutableList<ArchivedPhotoRecord>,
        ) {
            val lat: Double get() = sumLat / items.size
            val lon: Double get() = sumLon / items.size
        }

        val clusters = mutableListOf<MutableCluster>()
        for (p in gpsPhotos) {
            val lat = p.latitude!!
            val lon = p.longitude!!
            val hit = clusters.firstOrNull { haversineKm(it.lat, it.lon, lat, lon) <= radiusKm }
            if (hit != null) {
                hit.sumLat += lat
                hit.sumLon += lon
                hit.items.add(p)
            } else {
                clusters.add(MutableCluster(lat, lon, mutableListOf(p)))
            }
        }
        return clusters.mapIndexed { idx, c ->
            val label = c.items.firstNotNullOfOrNull { it.locationLabel.takeIf(String::isNotBlank) }
                ?: c.items.firstNotNullOfOrNull { it.albumTitle.takeIf(String::isNotBlank) }
                ?: String.format(Locale.US, "%.2f, %.2f", c.lat, c.lon)
            PhotoMapCluster(
                id = "cluster-$idx",
                label = label,
                latitude = c.lat,
                longitude = c.lon,
                photos = c.items,
            )
        }.sortedByDescending { it.photos.size }
    }

    fun buildPeopleDirectory(photos: List<ArchivedPhotoRecord>): List<PhotoPersonSummary> {
        val grouped = LinkedHashMap<String, MutableList<ArchivedPhotoRecord>>()
        val displayNames = LinkedHashMap<String, String>()
        for (p in photos) {
            for (raw in p.peopleTags) {
                val clean = raw.trim()
                if (clean.isBlank()) continue
                val key = clean.lowercase(Locale.ROOT)
                displayNames.putIfAbsent(key, clean)
                grouped.getOrPut(key) { mutableListOf() }.add(p)
            }
        }
        return grouped.entries.map { (key, list) ->
            val ordered = list.sortedByDescending { it.takenAtMillis }
            val years = ordered.mapNotNull { it.takenDateIso.take(4).toIntOrNull() }.filter { it > 0 }
            PhotoPersonSummary(
                name = displayNames[key] ?: key,
                photoCount = ordered.size,
                coverPhoto = ordered.firstOrNull { it.mediaType == PhotoMediaType.PHOTO } ?: ordered.firstOrNull(),
                minYear = years.minOrNull(),
                maxYear = years.maxOrNull(),
                photos = ordered,
            )
        }.sortedWith(compareByDescending<PhotoPersonSummary> { it.photoCount }.thenBy { it.name })
    }

    fun buildMemoryStories(
        index: PhotoArchiveIndex,
        today: LocalDate = LocalDate.now(ZoneOffset.UTC),
    ): List<PhotoMemoryStory> {
        val stories = mutableListOf<PhotoMemoryStory>()
        val datedPhotos = index.photos.filter { it.takenDateIso.isNotBlank() && it.takenAtMillis > 0L }
        if (datedPhotos.isEmpty()) return emptyList()

        // 1. On This Day / This Week Across the Years
        val (otdTitle, otdPhotos) = findOnThisDayMemories(datedPhotos, today)
        if (otdPhotos.isNotEmpty()) {
            val yearsSpan = otdPhotos.mapNotNull { it.takenDateIso.take(4).toIntOrNull() }.distinct().sorted()
            val spanLabel = when {
                yearsSpan.size >= 2 -> "${yearsSpan.first()}–${yearsSpan.last()} · ${otdPhotos.size} ${if (otdPhotos.size == 1) "moment" else "moments"}"
                yearsSpan.size == 1 -> "${yearsSpan.first()} · ${otdPhotos.size} ${if (otdPhotos.size == 1) "moment" else "moments"}"
                else -> "${otdPhotos.size} ${if (otdPhotos.size == 1) "moment" else "moments"}"
            }
            stories.add(
                PhotoMemoryStory(
                    id = "otd_${today.monthValue}_${today.dayOfMonth}",
                    title = otdTitle,
                    subtitle = spanLabel,
                    badge = "Flashback",
                    photos = sampleEvenly(otdPhotos, maxCount = 24),
                    canSaveAsAlbum = true,
                ),
            )
        }

        // 2. Standout Trip, Holiday & Event Flashbacks (from un-albumed clusters)
        val byId = datedPhotos.associateBy { it.id }
        val candidates = discoverCandidateArchiveAlbums(index, maxCandidates = 6)
        for (c in candidates) {
            val members = c.itemIds.mapNotNull { byId[it] }
                .sortedBy { it.takenAtMillis }
            if (members.size < 3) continue
            stories.add(
                PhotoMemoryStory(
                    id = "event_${c.id}",
                    title = c.suggestedTitle,
                    subtitle = "${members.size} ${if (members.size == 1) "item" else "items"} · ${c.dateRangeLabel}",
                    badge = "Highlight",
                    photos = sampleEvenly(members, maxCount = 20),
                    canSaveAsAlbum = true,
                ),
            )
        }
        return stories
    }

    fun buildYearHighlightReels(
        index: PhotoArchiveIndex,
        maxSlidesPerYear: Int = 18,
    ): List<PhotoMemoryStory> {
        val byYear = index.photos
            .filter { it.takenDateIso.isNotBlank() && it.takenAtMillis > 0L }
            .groupBy { it.takenDateIso.take(4).toIntOrNull() ?: 0 }
            .filterKeys { it > 0 }
        return byYear.entries
            .sortedByDescending { it.key }
            .map { (year, list) ->
                val photosOnly = list.filter { it.mediaType == PhotoMediaType.PHOTO }
                val source = if (photosOnly.size >= 4) photosOnly else list
                val ordered = source.sortedBy { it.takenAtMillis }
                val sampled = sampleEvenly(ordered, maxCount = maxSlidesPerYear)
                val monthsCount = list.map { it.takenDateIso.take(7) }.distinct().size
                val itemWord = if (list.size == 1) "item" else "items"
                val monthWord = if (monthsCount == 1) "month" else "months"
                PhotoMemoryStory(
                    id = "year_reel_$year",
                    title = "Best of $year",
                    subtitle = "%,d $itemWord across $monthsCount $monthWord".format(Locale.US, list.size),
                    badge = "Year Reel",
                    photos = sampled,
                    canSaveAsAlbum = true,
                )
            }
    }

    fun buildMonthThrowbacks(
        photos: List<ArchivedPhotoRecord>,
        today: LocalDate = LocalDate.now(ZoneOffset.UTC),
    ): List<PhotoMemoryStory> {
        val targetMonth = today.monthValue
        val monthName = today.month.name.lowercase(Locale.US).replaceFirstChar { it.uppercase(Locale.US) }
        val byYear = photos.mapNotNull { p ->
            val d = parseStartDate(p.takenDateIso) ?: return@mapNotNull null
            if (d.monthValue == targetMonth) d.year to p else null
        }.groupBy({ it.first }, { it.second })

        return byYear.entries
            .sortedByDescending { it.key }
            .map { (year, list) ->
                val yearsAgo = (today.year - year).coerceAtLeast(0)
                val agoLabel = when (yearsAgo) {
                    0 -> "This year"
                    1 -> "1 year ago"
                    else -> "$yearsAgo years ago"
                }
                PhotoMemoryStory(
                    id = "month_throwback_${year}_$targetMonth",
                    title = "$monthName $year",
                    subtitle = "$agoLabel · ${list.size} ${if (list.size == 1) "item" else "items"}",
                    badge = "Throwback",
                    photos = sampleEvenly(list.sortedBy { it.takenAtMillis }, maxCount = 20),
                    canSaveAsAlbum = true,
                )
            }
    }

    fun pickRandomMemoryStory(
        photos: List<ArchivedPhotoRecord>,
        seed: Long = System.currentTimeMillis(),
    ): PhotoMemoryStory? {
        val dated = photos.filter { it.takenDateIso.isNotBlank() && it.takenAtMillis > 0L }
        if (dated.isEmpty()) return null
        val byDay = dated.groupBy { it.takenDateIso }.entries
            .filter { it.value.size >= 3 }
            .ifEmpty { dated.groupBy { it.takenDateIso.take(7) }.entries.toList() }
        if (byDay.isEmpty()) return null
        val picked = byDay[(kotlin.math.abs(seed) % byDay.size).toInt()]
        val ordered = picked.value.sortedBy { it.takenAtMillis }
        val key = picked.key
        val title = if (key.length == 10) "Rediscover $key" else "Rediscover ${formatMonthYearHeader(key)}"
        val countWord = if (ordered.size == 1) "item" else "items"
        return PhotoMemoryStory(
            id = "surprise_${key}_$seed",
            title = title,
            subtitle = "${ordered.size} $countWord from the archive",
            badge = "Time Machine",
            photos = sampleEvenly(ordered, maxCount = 20),
            canSaveAsAlbum = true,
        )
    }

    private fun sampleEvenly(ordered: List<ArchivedPhotoRecord>, maxCount: Int): List<ArchivedPhotoRecord> {
        if (ordered.size <= maxCount) return ordered
        val step = (ordered.size - 1).toDouble() / (maxCount - 1).toDouble()
        return (0 until maxCount).map { idx ->
            ordered[(idx * step).toInt().coerceIn(0, ordered.lastIndex)]
        }.distinctBy { it.id }
    }

    private fun readStringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            arr.optString(i).trim().takeIf { it.isNotBlank() }?.let(out::add)
        }
        return out.distinct()
    }
}

internal data class PhotoMemoryStory(
    val id: String,
    val title: String,
    val subtitle: String,
    val badge: String,
    val photos: List<ArchivedPhotoRecord>,
    val canSaveAsAlbum: Boolean = true,
)

internal data class PhotoYearSummary(
    val year: Int,
    val photoCount: Int,
    val videoCount: Int,
    val albumCount: Int,
    val coverPhoto: ArchivedPhotoRecord?,
    val topAlbums: List<String> = emptyList(),
    val topPeople: List<String> = emptyList(),
    val topTags: List<String> = emptyList(),
)

internal data class PhotoMapCluster(
    val id: String,
    val label: String,
    val latitude: Double,
    val longitude: Double,
    val photos: List<ArchivedPhotoRecord>,
)

internal data class PhotoPersonSummary(
    val name: String,
    val photoCount: Int,
    val coverPhoto: ArchivedPhotoRecord?,
    val minYear: Int? = null,
    val maxYear: Int? = null,
    val photos: List<ArchivedPhotoRecord> = emptyList(),
)
