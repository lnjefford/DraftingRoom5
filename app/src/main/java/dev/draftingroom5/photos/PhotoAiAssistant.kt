package dev.draftingroom5.photos

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Phase 2 Gemini-powered organization assistant for the Photo Archive workspace:
 *  - Multimodal visual captioning & searchable tagging
 *  - Event / trip album clustering & naming (no duplicate/burst elimination)
 *  - Album story & notes drafting for human-readable album.md files
 *  - Natural-language search across the canonical archive index
 *
 * Reuses the app's encrypted Gemini API key and degrades gracefully to local heuristics offline.
 */
internal object PhotoAiAssistant {

    private const val GEMINI_MODELS_BASE = "https://generativelanguage.googleapis.com/v1beta/models"
    private val PREFERRED_MODELS = listOf(
        "gemini-2.5-flash",
        "gemini-flash-latest",
        "gemini-2.5-flash-lite",
        "gemini-flash-lite-latest",
    )

    suspend fun analyzePhoto(
        context: Context,
        thumbPath: String,
        takenDateIso: String,
        locationLabel: String = "",
        existingCaption: String = "",
        takeoutAlbumName: String = "",
    ): PhotoAiAnalysis = withContext(Dispatchers.IO) {
        val apiKey = PhotoArchiveStore.get(context).loadGeminiKey()
        val thumbBytes = thumbPath.takeIf { it.isNotBlank() }?.let { path ->
            runCatching { File(path).takeIf { it.exists() && it.length() in 1..2_000_000L }?.readBytes() }.getOrNull()
        }
        if (apiKey.isNullOrBlank() || thumbBytes == null) {
            return@withContext localFallbackPhotoAnalysis(takenDateIso, locationLabel, existingCaption, takeoutAlbumName)
        }
        val prompt = buildString {
            appendLine("You are organizing a private family photo archive.")
            appendLine("Analyze this photo and return ONLY valid JSON with these keys:")
            appendLine("""{"caption": "short warm 1-sentence description", "tags": ["3 to 6 concise lowercase search tags"], "locationHint": "brief setting/place hint or empty string"}""")
            appendLine("Context:")
            appendLine("- Date taken: ${takenDateIso.ifBlank { "unknown" }}")
            if (locationLabel.isNotBlank()) appendLine("- Location: $locationLabel")
            if (takeoutAlbumName.isNotBlank()) appendLine("- Source album: $takeoutAlbumName")
            if (existingCaption.isNotBlank()) appendLine("- Existing note: $existingCaption")
            appendLine("Do not invent names of people. Keep the caption factual, concise, and useful for searching later.")
        }
        val raw = runCatching {
            callGeminiWithFallback(
                apiKey = apiKey,
                prompt = prompt,
                imageBytes = thumbBytes,
                imageMimeType = "image/jpeg",
            )
        }.getOrNull() ?: return@withContext localFallbackPhotoAnalysis(takenDateIso, locationLabel, existingCaption, takeoutAlbumName)

        parsePhotoAnalysisJson(raw) ?: localFallbackPhotoAnalysis(takenDateIso, locationLabel, existingCaption, takeoutAlbumName)
    }

    suspend fun suggestAlbums(
        context: Context,
        items: List<PhotoIntakeItem>,
    ): List<AiAlbumSuggestion> = withContext(Dispatchers.IO) {
        val baseClusters = PhotoArchiveCodec.clusterItemsIntoCandidateAlbums(items)
        if (baseClusters.isEmpty()) return@withContext emptyList()
        val apiKey = PhotoArchiveStore.get(context).loadGeminiKey()
        if (apiKey.isNullOrBlank()) return@withContext baseClusters

        val itemsById = items.associateBy { it.id }
        val clusterPayload = JSONArray()
        for ((idx, cluster) in baseClusters.take(15).withIndex()) {
            val sampleItems = cluster.itemIds.mapNotNull { itemsById[it] }
            val captions = sampleItems.mapNotNull { it.effectiveCaption.takeIf(String::isNotBlank) }.distinct().take(6)
            val tags = sampleItems.flatMap { it.effectiveTags }.distinct().take(10)
            val coords = sampleItems.firstOrNull { it.latitude != null && it.longitude != null }
            clusterPayload.put(JSONObject().apply {
                put("clusterIndex", idx)
                put("dateRange", cluster.dateRangeLabel)
                put("itemCount", cluster.itemIds.size)
                put("takeoutAlbumHint", sampleItems.firstOrNull { it.takeoutAlbumName.isNotBlank() }?.takeoutAlbumName.orEmpty())
                put("locationHint", cluster.locationHint)
                if (coords != null) put("gps", "${"%.3f".format(Locale.US, coords.latitude)}, ${"%.3f".format(Locale.US, coords.longitude)}")
                put("sampleCaptions", JSONArray(captions))
                put("sampleTags", JSONArray(tags))
            })
        }

        val prompt = buildString {
            appendLine("You are helping organize a family photo archive into clear, timeless albums.")
            appendLine("Given these chronological photo groups, suggest a clean album title, short summary, optional location name, and 3-5 search tags for each group.")
            appendLine("Do NOT drop or deduplicate any photos. Return ONLY a JSON array matching clusterIndex:")
            appendLine("""[{"clusterIndex":0,"title":"...","locationHint":"...","summary":"...","tags":["..."]}]""")
            appendLine()
            appendLine(clusterPayload.toString())
        }

        val raw = runCatching { callGeminiWithFallback(apiKey = apiKey, prompt = prompt) }.getOrNull()
            ?: return@withContext baseClusters

        applyAlbumSuggestionsJson(baseClusters, raw)
    }

    suspend fun draftAlbumNotes(
        context: Context,
        album: PhotoAlbumRecord,
        photos: List<ArchivedPhotoRecord>,
        userQuickNotes: String = "",
    ): Pair<String, Boolean> = withContext(Dispatchers.IO) {
        val sorted = photos.sortedBy { it.takenAtMillis }
        val apiKey = PhotoArchiveStore.get(context).loadGeminiKey()
        if (apiKey.isNullOrBlank()) {
            return@withContext localFallbackAlbumNotes(album, sorted, userQuickNotes) to false
        }

        val photoLines = sorted.take(40).joinToString("\n") { p ->
            val bits = listOfNotNull(
                p.takenDateIso.takeIf(String::isNotBlank),
                p.locationLabel.takeIf(String::isNotBlank),
                p.caption.takeIf(String::isNotBlank),
                p.peopleTags.takeIf { it.isNotEmpty() }?.let { "People: ${it.joinToString(", ")}" },
                p.tags.takeIf { it.isNotEmpty() }?.let { "Tags: ${it.joinToString(", ")}" },
            ).joinToString(" | ")
            "- ${p.originalFileName}: ${bits.ifBlank { p.mediaType.label }}"
        }

        val prompt = buildString {
            appendLine("Write warm, concise archival journal notes in Markdown (2 short paragraphs or brief bullet highlights, under 180 words) for a family photo album's album.md file.")
            appendLine("Do not invent facts or people not supported by the notes and captions below.")
            appendLine("Album title: ${album.title}")
            appendLine("Dates: ${album.startDateIso} to ${album.endDateIso}")
            if (album.locationSummary.isNotBlank()) appendLine("Location: ${album.locationSummary}")
            if (userQuickNotes.isNotBlank()) appendLine("User's rough notes: $userQuickNotes")
            appendLine("Photos in album (${sorted.size} total):")
            appendLine(photoLines)
            appendLine("Return ONLY the Markdown body text (no top # title heading, no code fences).")
        }

        val raw = runCatching { callGeminiWithFallback(apiKey = apiKey, prompt = prompt) }.getOrNull()
        val cleaned = raw?.trim()?.removePrefix("```markdown")?.removePrefix("```")?.removeSuffix("```")?.trim()
        if (cleaned.isNullOrBlank()) {
            localFallbackAlbumNotes(album, sorted, userQuickNotes) to false
        } else {
            cleaned to true
        }
    }

    suspend fun searchArchive(
        context: Context,
        index: PhotoArchiveIndex,
        query: String,
    ): PhotoArchiveSearchAnswer = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isBlank()) return@withContext PhotoArchiveSearchAnswer(answer = "")
        val local = localSearchArchive(index, q)
        val apiKey = PhotoArchiveStore.get(context).loadGeminiKey()
        if (apiKey.isNullOrBlank() || (index.photos.isEmpty() && index.albums.isEmpty())) {
            return@withContext local
        }

        val candidateAlbums = index.curatedAlbums().take(60)
        val candidatePhotos = (local.matchedPhotoIds.mapNotNull { id -> index.photos.firstOrNull { it.id == id } } +
            index.photos.sortedByDescending { it.takenAtMillis }).distinctBy { it.id }.take(80)

        val catalog = JSONObject().apply {
            put("albums", JSONArray().apply {
                candidateAlbums.forEach { a ->
                    put(JSONObject().apply {
                        put("id", a.id)
                        put("title", a.title)
                        put("dates", "${a.startDateIso}..${a.endDateIso}")
                        put("location", a.locationSummary)
                        put("tags", JSONArray(a.tags))
                        put("notes", a.notesMarkdown.take(260))
                    })
                }
            })
            put("photos", JSONArray().apply {
                candidatePhotos.forEach { p ->
                    put(JSONObject().apply {
                        put("id", p.id)
                        put("albumId", p.albumId)
                        put("albumTitle", p.albumTitle)
                        put("date", p.takenDateIso)
                        put("source", p.sourceLabel)
                        put("location", p.locationLabel)
                        put("caption", p.caption)
                        put("people", JSONArray(p.peopleTags))
                        put("tags", JSONArray(p.tags))
                        put("file", p.originalFileName)
                    })
                }
            })
        }

        val prompt = buildString {
            appendLine("You are searching a family's curated photo archive.")
            appendLine("Answer the user's question based ONLY on the archive catalog below and return ONLY valid JSON:")
            appendLine("""{"answer":"concise helpful summary","matchedAlbumIds":["..."],"matchedPhotoIds":["..."]}""")
            appendLine("User query: $q")
            appendLine("Archive catalog:")
            appendLine(catalog.toString())
        }

        val raw = runCatching { callGeminiWithFallback(apiKey = apiKey, prompt = prompt) }.getOrNull()
            ?: return@withContext local

        parseSearchAnswerJson(raw, index) ?: local
    }

    /**
     * AI Date Detective: inspects an undated photo's visual thumbnail (downloaded on demand from Drive),
     * filename clues, neighboring sequential filenames already dated in the archive, and optional
     * family birth years to estimate the photo's real capture date with confidence and reasoning.
     */
    suspend fun estimateUndatedPhotoDate(
        context: Context,
        photo: ArchivedPhotoRecord,
        index: PhotoArchiveIndex,
    ): AiDateEstimate? = withContext(Dispatchers.IO) {
        val datedPhotos = index.photos.filter { it.takenDateIso.isNotBlank() && it.takenAtMillis > 0L }
        val neighbors = PhotoArchiveCodec.findSequentialFilenameNeighbors(photo, datedPhotos, limit = 4)
        val fallback = localNeighborDateEstimate(photo, neighbors)

        val apiKey = PhotoArchiveStore.get(context).loadGeminiKey()
        if (apiKey.isNullOrBlank()) return@withContext fallback

        val thumbFile = PhotoThumbnailLoader.ensureDiskThumbnail(context, photo)
        val thumbBytes = thumbFile?.takeIf { it.exists() && it.length() in 1..2_500_000L }?.let {
            runCatching { it.readBytes() }.getOrNull()
        }

        val archiveYears = datedPhotos.mapNotNull { it.takenDateIso.take(4).toIntOrNull() }
        val minYear = archiveYears.minOrNull()
        val maxYear = archiveYears.maxOrNull()

        val prompt = buildString {
            appendLine("You are a photo archivist helping determine the real capture date of an undated family photo.")
            appendLine("Examine visual clues (photo era/film vs digital, clothing, technology, cars, holiday decorations, seasonal weather/foliage, visible text/dates, apparent ages) AND the metadata clues below.")
            appendLine("Return ONLY valid JSON with these exact keys:")
            appendLine("""{"suggestedDateIso":"YYYY-MM-DD","confidence":"high|medium|low","reason":"1-2 short sentences citing the clues used","caption":"optional short 1-sentence description","tags":["2 to 5 concise lowercase tags"]}""")
            appendLine("Rules:")
            appendLine("- Always pick a realistic YYYY-MM-DD date (if only year+season is known, use the middle of that season, e.g. YYYY-07-15 for summer, YYYY-12-25 for Christmas, YYYY-06-15 if only the year is known).")
            appendLine("- Use confidence 'high' when adjacent sequential filenames or visible dates strongly pin the date; 'medium' when era/season/context narrow it within ~1-2 years; 'low' for rough decade/era estimates.")
            appendLine("- Never return today's date as a default.")
            appendLine()
            appendLine("Photo metadata:")
            appendLine("- Original filename: ${photo.originalFileName}")
            appendLine("- Media type: ${photo.mediaType.label}")
            if (photo.sourceLabel.isNotBlank()) appendLine("- Source: ${photo.sourceLabel}")
            if (photo.albumTitle.isNotBlank() && !PhotoArchiveCodec.isAutoMonthlyBucketTitle(photo.albumTitle)) {
                appendLine("- Source album hint: ${photo.albumTitle}")
            }
            if (photo.locationLabel.isNotBlank()) appendLine("- Location: ${photo.locationLabel}")
            if (photo.caption.isNotBlank()) appendLine("- Existing note: ${photo.caption}")
            if (photo.peopleTags.isNotEmpty()) appendLine("- Tagged people: ${photo.peopleTags.joinToString(", ")}")
            if (minYear != null && maxYear != null) {
                appendLine("- Archive date span: $minYear to $maxYear")
            }
            if (neighbors.isNotEmpty()) {
                appendLine("- Nearby sequential filenames ALREADY dated in this archive (strong clue!):")
                neighbors.forEach { n ->
                    appendLine("  * ${n.originalFileName} -> ${n.takenDateIso}${if (n.locationLabel.isNotBlank()) " (${n.locationLabel})" else ""}")
                }
            }
        }

        val raw = runCatching {
            callGeminiWithFallback(
                apiKey = apiKey,
                prompt = prompt,
                imageBytes = thumbBytes,
                imageMimeType = "image/jpeg",
            )
        }.getOrNull() ?: return@withContext fallback

        parseDateEstimateJson(photo.id, raw) ?: fallback
    }

    /**
     * AI Album Discovery: clusters un-albumed photos across the chronological archive into
     * standout trips, holidays, and events, then asks Gemini to craft memorable album titles,
     * descriptions, and tags (never naming an album after just a month).
     */
    suspend fun suggestCuratedArchiveAlbums(
        context: Context,
        index: PhotoArchiveIndex,
    ): List<AiAlbumSuggestion> = withContext(Dispatchers.IO) {
        val base = PhotoArchiveCodec.discoverCandidateArchiveAlbums(index, maxCandidates = 12)
        if (base.isEmpty()) return@withContext emptyList()
        val apiKey = PhotoArchiveStore.get(context).loadGeminiKey()
        if (apiKey.isNullOrBlank()) return@withContext base

        val byId = index.photos.associateBy { it.id }
        val payload = JSONArray()
        for ((idx, cluster) in base.withIndex()) {
            val members = cluster.itemIds.mapNotNull { byId[it] }
            val captions = members.mapNotNull { it.caption.takeIf(String::isNotBlank) }.distinct().take(6)
            val people = members.flatMap { it.peopleTags }.distinct().take(6)
            val tags = members.flatMap { it.tags }.filterNot { it == "needs-date-review" }.distinct().take(8)
            val gps = members.firstOrNull { it.latitude != null && it.longitude != null }
            payload.put(JSONObject().apply {
                put("clusterIndex", idx)
                put("dateRange", cluster.dateRangeLabel)
                put("itemCount", cluster.itemIds.size)
                put("holidayHint", members.firstNotNullOfOrNull { PhotoArchiveCodec.holidayHintForDate(it.takenDateIso).takeIf(String::isNotBlank) }.orEmpty())
                put("locationHint", cluster.locationHint)
                if (gps != null) put("gps", "${"%.3f".format(Locale.US, gps.latitude)}, ${"%.3f".format(Locale.US, gps.longitude)}")
                put("people", JSONArray(people))
                put("sampleCaptions", JSONArray(captions))
                put("sampleTags", JSONArray(tags))
            })
        }

        val prompt = buildString {
            appendLine("You are helping a family turn chronological photo clusters into meaningful, curated photo albums.")
            appendLine("IMPORTANT: Never name an album just a month and year like 'May 2023'. Create warm, memorable event/trip/holiday/season titles (e.g., 'Christmas Morning 2022', 'Late July Road Trip 2021', 'Spring Weekend Highlights 2023').")
            appendLine("If GPS coordinates are provided, infer the general city/park/region name if recognizable.")
            appendLine("Return ONLY a JSON array matching clusterIndex:")
            appendLine("""[{"clusterIndex":0,"title":"...","locationHint":"...","summary":"1 concise warm sentence","tags":["3 to 5 lowercase tags"]}]""")
            appendLine()
            appendLine(payload.toString())
        }

        val raw = runCatching { callGeminiWithFallback(apiKey = apiKey, prompt = prompt) }.getOrNull()
            ?: return@withContext base

        applyAlbumSuggestionsJson(base, raw)
    }

    /**
     * AI Prompt Album Builder: builds a proposed album collection matching a natural-language
     * description (e.g. "Christmas photos across all years", "Summer 2022", "Colorado hiking", "Kids sports").
     */
    suspend fun createAlbumFromPrompt(
        context: Context,
        index: PhotoArchiveIndex,
        userPrompt: String,
    ): AiAlbumSuggestion? = withContext(Dispatchers.IO) {
        val q = userPrompt.trim()
        if (q.isBlank() || index.photos.isEmpty()) return@withContext null

        val localMatches = matchPhotosForAlbumPrompt(index.photos, q)
        val fallback = buildLocalPromptAlbumSuggestion(q, localMatches)

        val apiKey = PhotoArchiveStore.get(context).loadGeminiKey()
        if (apiKey.isNullOrBlank()) return@withContext fallback

        val candidates = (localMatches + index.photos.sortedByDescending { it.takenAtMillis })
            .distinctBy { it.id }
            .take(120)

        val catalog = JSONArray().apply {
            candidates.forEach { p ->
                put(JSONObject().apply {
                    put("id", p.id)
                    put("date", p.takenDateIso)
                    put("loc", p.locationLabel)
                    put("cap", p.caption.take(100))
                    put("people", JSONArray(p.peopleTags))
                    put("tags", JSONArray(p.tags))
                    put("file", p.originalFileName)
                    if (p.latitude != null && p.longitude != null) {
                        put("gps", "${"%.2f".format(Locale.US, p.latitude)},${"%.2f".format(Locale.US, p.longitude)}")
                    }
                })
            }
        }

        val prompt = buildString {
            appendLine("You are building a curated family photo album based on the user's request.")
            appendLine("User request: \"$q\"")
            appendLine("Select ALL matching photo IDs from the candidate list below, and propose a clean album title, 1-sentence summary, optional locationHint, and 3-5 lowercase tags.")
            appendLine("Return ONLY valid JSON:")
            appendLine("""{"title":"...","locationHint":"...","summary":"...","tags":["..."],"photoIds":["id1","id2"]}""")
            appendLine("Candidates:")
            appendLine(catalog.toString())
        }

        val raw = runCatching { callGeminiWithFallback(apiKey = apiKey, prompt = prompt) }.getOrNull()
            ?: return@withContext fallback

        parsePromptAlbumJson(raw, index, localMatches) ?: fallback
    }

    // ── Pure parsing & local fallback helpers (unit-testable) ─────────────────

    internal fun parseDateEstimateJson(photoId: String, raw: String): AiDateEstimate? = runCatching {
        val obj = JSONObject(stripJsonFence(raw))
        val iso = obj.optString("suggestedDateIso").trim()
        if (PhotoArchiveCodec.parseStartDate(iso) == null) return null
        val confRaw = obj.optString("confidence", "medium").trim().lowercase(Locale.US)
        val confidence = when (confRaw) {
            "high", "medium", "low" -> confRaw
            else -> "medium"
        }
        val reason = obj.optString("reason").trim().ifBlank { "Estimated from visual and archive clues." }
        val caption = obj.optString("caption").trim()
        val tagsArr = obj.optJSONArray("tags")
        val tags = if (tagsArr != null) {
            (0 until tagsArr.length()).mapNotNull { tagsArr.optString(it).trim().lowercase(Locale.US).takeIf(String::isNotBlank) }.distinct().take(6)
        } else {
            emptyList()
        }
        AiDateEstimate(
            photoId = photoId,
            suggestedDateIso = iso,
            confidence = confidence,
            reason = reason,
            suggestedCaption = caption,
            suggestedTags = tags,
            usedGemini = true,
        )
    }.getOrNull()

    internal fun localNeighborDateEstimate(
        photo: ArchivedPhotoRecord,
        neighbors: List<ArchivedPhotoRecord>,
    ): AiDateEstimate? {
        val nearest = neighbors.firstOrNull { it.takenDateIso.isNotBlank() } ?: return null
        val sameDateCount = neighbors.count { it.takenDateIso == nearest.takenDateIso }
        val conf = if (sameDateCount >= 2) "high" else "medium"
        return AiDateEstimate(
            photoId = photo.id,
            suggestedDateIso = nearest.takenDateIso,
            confidence = conf,
            reason = "Adjacent filename ${nearest.originalFileName} in your archive was taken on ${nearest.takenDateIso}.",
            usedGemini = false,
        )
    }

    internal fun matchPhotosForAlbumPrompt(
        photos: List<ArchivedPhotoRecord>,
        userPrompt: String,
    ): List<ArchivedPhotoRecord> {
        val lower = userPrompt.lowercase(Locale.US)
        val yearMatch = Regex("\\b((?:19|20)\\d{2})\\b").find(lower)?.groupValues?.get(1)
        val seasonMonths: Set<Int>? = when {
            "christmas" in lower || "xmas" in lower -> setOf(12)
            "halloween" in lower -> setOf(10)
            "thanksgiving" in lower -> setOf(11)
            "july 4" in lower || "4th of july" in lower || "fourth of july" in lower -> setOf(7)
            "winter" in lower -> setOf(12, 1, 2)
            "spring" in lower -> setOf(3, 4, 5)
            "summer" in lower -> setOf(6, 7, 8)
            "fall" in lower || "autumn" in lower -> setOf(9, 10, 11)
            else -> null
        }
        val stopWords = setOf(
            "the", "and", "for", "with", "from", "all", "our", "photos", "pictures", "videos",
            "album", "create", "make", "best", "memories", "highlights", "trip", "trips",
            "year", "years", "across", "in", "of", "at", "on", "to", "my",
            "summer", "winter", "spring", "fall", "autumn", "christmas", "xmas", "halloween", "thanksgiving",
        )
        val keywords = lower.split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 2 && it !in stopWords && it != yearMatch }

        return photos.filter { p ->
            val d = PhotoArchiveCodec.parseStartDate(p.takenDateIso)
            val yearOk = yearMatch == null || p.takenDateIso.startsWith(yearMatch)
            val seasonOk = when {
                "christmas" in lower || "xmas" in lower ->
                    (d != null && d.monthValue == 12 && d.dayOfMonth in 20..27) || "christmas" in p.caption.lowercase(Locale.US) || p.tags.any { "christmas" in it.lowercase(Locale.US) }
                "halloween" in lower ->
                    (d != null && d.monthValue == 10 && d.dayOfMonth in 26..31) || "halloween" in p.caption.lowercase(Locale.US)
                "thanksgiving" in lower ->
                    (d != null && d.monthValue == 11 && d.dayOfMonth in 20..30) || "thanksgiving" in p.caption.lowercase(Locale.US)
                "july 4" in lower || "4th of july" in lower || "fourth of july" in lower ->
                    d != null && d.monthValue == 7 && d.dayOfMonth in 2..6
                seasonMonths != null -> d != null && d.monthValue in seasonMonths
                else -> true
            }
            if (!yearOk || !seasonOk) return@filter false
            if (keywords.isEmpty()) return@filter yearMatch != null || seasonMonths != null
            val hay = listOf(
                p.locationLabel, p.caption, p.aiSummary, p.albumTitle, p.originalFileName,
                p.tags.joinToString(" "), p.peopleTags.joinToString(" "),
            ).joinToString(" ").lowercase(Locale.US)
            keywords.any { it in hay }
        }.sortedBy { it.takenAtMillis }
    }

    internal fun buildLocalPromptAlbumSuggestion(
        userPrompt: String,
        matched: List<ArchivedPhotoRecord>,
    ): AiAlbumSuggestion? {
        if (matched.isEmpty()) return null
        val dated = matched.filter { it.takenDateIso.isNotBlank() }
        val range = when {
            dated.isEmpty() -> "Undated"
            dated.first().takenDateIso == dated.last().takenDateIso -> dated.first().takenDateIso
            else -> "${dated.first().takenDateIso} to ${dated.last().takenDateIso}"
        }
        val title = userPrompt.trim().replaceFirstChar { it.uppercase(Locale.US) }.take(60)
        val itemWord = if (matched.size == 1) "item" else "items"
        return AiAlbumSuggestion(
            suggestedTitle = title,
            dateRangeLabel = range,
            locationHint = matched.firstNotNullOfOrNull { it.locationLabel.takeIf(String::isNotBlank) }.orEmpty(),
            summary = "${matched.size} $itemWord matching \"$userPrompt\".",
            tags = matched.flatMap { it.tags }.distinct().take(5),
            itemIds = matched.map { it.id },
            usedGemini = false,
        )
    }

    internal fun parsePromptAlbumJson(
        raw: String,
        index: PhotoArchiveIndex,
        fallbackMatches: List<ArchivedPhotoRecord>,
    ): AiAlbumSuggestion? = runCatching {
        val obj = JSONObject(stripJsonFence(raw))
        val validIds = index.photos.associateBy { it.id }
        val picked = mutableListOf<ArchivedPhotoRecord>()
        obj.optJSONArray("photoIds")?.let { arr ->
            for (i in 0 until arr.length()) {
                validIds[arr.optString(i)]?.let(picked::add)
            }
        }
        val finalPhotos = (if (picked.isNotEmpty()) picked else fallbackMatches).distinctBy { it.id }.sortedBy { it.takenAtMillis }
        if (finalPhotos.isEmpty()) return null
        val dated = finalPhotos.filter { it.takenDateIso.isNotBlank() }
        val range = when {
            dated.isEmpty() -> "Undated"
            dated.first().takenDateIso == dated.last().takenDateIso -> dated.first().takenDateIso
            else -> "${dated.first().takenDateIso} to ${dated.last().takenDateIso}"
        }
        val tagsArr = obj.optJSONArray("tags")
        val tags = if (tagsArr != null) {
            (0 until tagsArr.length()).mapNotNull { tagsArr.optString(it).trim().lowercase(Locale.US).takeIf(String::isNotBlank) }.distinct().take(6)
        } else {
            emptyList()
        }
        AiAlbumSuggestion(
            suggestedTitle = obj.optString("title").trim().ifBlank { "New Album" },
            dateRangeLabel = range,
            locationHint = obj.optString("locationHint").trim(),
            summary = obj.optString("summary").trim(),
            tags = tags,
            itemIds = finalPhotos.map { it.id },
            usedGemini = true,
        )
    }.getOrNull()

    internal fun parsePhotoAnalysisJson(raw: String): PhotoAiAnalysis? = runCatching {
        val obj = JSONObject(stripJsonFence(raw))
        val caption = obj.optString("caption").trim()
        val tagsArr = obj.optJSONArray("tags") ?: JSONArray()
        val tags = mutableListOf<String>()
        for (i in 0 until tagsArr.length()) {
            tagsArr.optString(i).trim().lowercase(Locale.US).takeIf { it.isNotBlank() }?.let(tags::add)
        }
        val location = obj.optString("locationHint").trim()
        if (caption.isBlank() && tags.isEmpty()) return null
        PhotoAiAnalysis(caption = caption, tags = tags.distinct().take(8), locationHint = location, usedGemini = true)
    }.getOrNull()

    internal fun applyAlbumSuggestionsJson(
        base: List<AiAlbumSuggestion>,
        raw: String,
    ): List<AiAlbumSuggestion> = runCatching {
        val arr = JSONArray(stripJsonFence(raw))
        val byIndex = HashMap<Int, JSONObject>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            byIndex[o.optInt("clusterIndex", i)] = o
        }
        base.mapIndexed { idx, cluster ->
            val o = byIndex[idx] ?: return@mapIndexed cluster
            val title = o.optString("title").trim().ifBlank { cluster.suggestedTitle }
            val loc = o.optString("locationHint").trim().ifBlank { cluster.locationHint }
            val summary = o.optString("summary").trim().ifBlank { cluster.summary }
            val tagsArr = o.optJSONArray("tags")
            val tags = if (tagsArr != null) {
                (0 until tagsArr.length()).mapNotNull { tagsArr.optString(it).trim().lowercase(Locale.US).takeIf(String::isNotBlank) }.distinct()
            } else {
                cluster.tags
            }
            cluster.copy(
                suggestedTitle = title,
                locationHint = loc,
                summary = summary,
                tags = tags.ifEmpty { cluster.tags },
                usedGemini = true,
            )
        }
    }.getOrDefault(base)

    internal fun parseSearchAnswerJson(raw: String, index: PhotoArchiveIndex): PhotoArchiveSearchAnswer? = runCatching {
        val obj = JSONObject(stripJsonFence(raw))
        val answer = obj.optString("answer").trim()
        val validAlbums = index.curatedAlbums().mapTo(HashSet()) { it.id }
        val validPhotos = index.photos.mapTo(HashSet()) { it.id }
        val albumIds = mutableListOf<String>()
        obj.optJSONArray("matchedAlbumIds")?.let { arr ->
            for (i in 0 until arr.length()) {
                val id = arr.optString(i)
                if (id in validAlbums) albumIds.add(id)
            }
        }
        val photoIds = mutableListOf<String>()
        obj.optJSONArray("matchedPhotoIds")?.let { arr ->
            for (i in 0 until arr.length()) {
                val id = arr.optString(i)
                if (id in validPhotos) photoIds.add(id)
            }
        }
        if (answer.isBlank() && albumIds.isEmpty() && photoIds.isEmpty()) return null
        PhotoArchiveSearchAnswer(
            answer = answer.ifBlank { "Found ${albumIds.size} matching ${if (albumIds.size == 1) "album" else "albums"} and ${photoIds.size} matching ${if (photoIds.size == 1) "item" else "items"}." },
            matchedPhotoIds = photoIds.distinct(),
            matchedAlbumIds = albumIds.distinct(),
            usedGemini = true,
        )
    }.getOrNull()

    internal fun localSearchArchive(index: PhotoArchiveIndex, query: String): PhotoArchiveSearchAnswer {
        val tokens = query.lowercase(Locale.US).split(Regex("[^a-z0-9]+")).filter { it.length >= 2 }
        if (tokens.isEmpty()) return PhotoArchiveSearchAnswer(answer = "Enter a keyword, year, person, or place to search.")

        val matchedAlbums = index.curatedAlbums().filter { a ->
            val hay = listOf(a.title, a.startDateIso, a.endDateIso, a.locationSummary, a.notesMarkdown, a.tags.joinToString(" "))
                .joinToString(" ").lowercase(Locale.US)
            tokens.all { it in hay } || tokens.count { it in hay } >= ((tokens.size + 1) / 2)
        }
        val matchedPhotos = index.photos.filter { p ->
            val hay = listOf(
                p.albumTitle, p.takenDateIso, p.sourceLabel, p.locationLabel,
                p.caption, p.aiSummary, p.originalFileName,
                p.tags.joinToString(" "), p.peopleTags.joinToString(" "),
            ).joinToString(" ").lowercase(Locale.US)
            tokens.all { it in hay }
        }
        val summary = when {
            matchedAlbums.isEmpty() && matchedPhotos.isEmpty() ->
                "No archived albums or photos matched \"$query\"."
            else -> buildString {
                append("Matched ")
                if (matchedAlbums.isNotEmpty()) {
                    append("${matchedAlbums.size} ${if (matchedAlbums.size == 1) "album" else "albums"}")
                    if (matchedPhotos.isNotEmpty()) append(" and ")
                }
                if (matchedPhotos.isNotEmpty()) {
                    append("${matchedPhotos.size} ${if (matchedPhotos.size == 1) "photo" else "photos"}")
                }
                append(" for \"$query\".")
            }
        }
        return PhotoArchiveSearchAnswer(
            answer = summary,
            matchedPhotoIds = matchedPhotos.map { it.id },
            matchedAlbumIds = matchedAlbums.map { it.id },
            usedGemini = false,
        )
    }

    internal fun localFallbackPhotoAnalysis(
        takenDateIso: String,
        locationLabel: String,
        existingCaption: String,
        takeoutAlbumName: String,
    ): PhotoAiAnalysis {
        val tags = mutableListOf<String>()
        if (takenDateIso.length >= 4) tags.add(takenDateIso.take(4))
        if (takeoutAlbumName.isNotBlank()) {
            takeoutAlbumName.lowercase(Locale.US).split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }.take(3).forEach(tags::add)
        }
        if (locationLabel.isNotBlank()) {
            locationLabel.lowercase(Locale.US).split(Regex("[^a-z0-9]+")).filter { it.length >= 3 }.take(2).forEach(tags::add)
        }
        val caption = existingCaption.ifBlank {
            when {
                takeoutAlbumName.isNotBlank() && takenDateIso.isNotBlank() -> "$takeoutAlbumName ($takenDateIso)"
                locationLabel.isNotBlank() && takenDateIso.isNotBlank() -> "Captured at $locationLabel on $takenDateIso"
                takenDateIso.isNotBlank() -> "Captured on $takenDateIso"
                else -> "Family archive photo"
            }
        }
        return PhotoAiAnalysis(
            caption = caption,
            tags = tags.distinct(),
            locationHint = locationLabel,
            usedGemini = false,
        )
    }

    internal fun localFallbackAlbumNotes(
        album: PhotoAlbumRecord,
        photos: List<ArchivedPhotoRecord>,
        userQuickNotes: String,
    ): String = buildString {
        if (userQuickNotes.isNotBlank()) {
            appendLine(userQuickNotes.trim())
            appendLine()
        }
        val itemWord = if (photos.size == 1) "memory" else "memories"
        val dateText = when {
            album.startDateIso.isNotBlank() && album.endDateIso.isNotBlank() && album.startDateIso != album.endDateIso ->
                "from ${album.startDateIso} through ${album.endDateIso}"
            album.startDateIso.isNotBlank() -> "from ${album.startDateIso}"
            album.year > 0 -> "from ${album.year}"
            else -> "waiting for date review"
        }
        append("Curated collection of ${photos.size} family $itemWord $dateText")
        if (album.locationSummary.isNotBlank()) append(" in ${album.locationSummary}")
        append(".")
        val people = photos.flatMap { it.peopleTags }.distinct()
        if (people.isNotEmpty()) {
            append(" Featuring ${people.joinToString(", ")}.")
        }
    }.trim()

    private fun stripJsonFence(raw: String): String {
        val trimmed = raw.trim()
        val unwrapped = trimmed
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val firstObj = unwrapped.indexOf('{')
        val firstArr = unwrapped.indexOf('[')
        val start = when {
            firstObj >= 0 && firstArr >= 0 -> minOf(firstObj, firstArr)
            firstObj >= 0 -> firstObj
            firstArr >= 0 -> firstArr
            else -> 0
        }
        return unwrapped.substring(start).trim()
    }

    private fun callGeminiWithFallback(
        apiKey: String,
        prompt: String,
        imageBytes: ByteArray? = null,
        imageMimeType: String = "image/jpeg",
    ): String {
        var lastError: Throwable? = null
        for (modelId in PREFERRED_MODELS) {
            try {
                return callGeminiModel(apiKey, modelId, prompt, imageBytes, imageMimeType)
            } catch (err: Throwable) {
                lastError = err
            }
        }
        throw (lastError ?: IllegalStateException("No Gemini model succeeded."))
    }

    private fun callGeminiModel(
        apiKey: String,
        modelId: String,
        prompt: String,
        imageBytes: ByteArray?,
        imageMimeType: String,
    ): String {
        val parts = JSONArray().apply {
            if (imageBytes != null) {
                put(JSONObject().apply {
                    put("inline_data", JSONObject().apply {
                        put("mime_type", imageMimeType)
                        put("data", Base64.encodeToString(imageBytes, Base64.NO_WRAP))
                    })
                })
            }
            put(JSONObject().put("text", prompt))
        }
        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.25)
                put("maxOutputTokens", 2048)
            })
        }
        val endpoint = "$GEMINI_MODELS_BASE/$modelId:generateContent"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 35_000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("x-goog-api-key", apiKey)
        }
        return try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) error("Gemini HTTP $code: ${text.take(180)}")
            val root = JSONObject(text)
            val candidates = root.optJSONArray("candidates") ?: error("Empty Gemini response.")
            val contentParts = candidates.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                ?: error("Missing content parts in Gemini response.")
            buildString {
                for (i in 0 until contentParts.length()) {
                    append(contentParts.optJSONObject(i)?.optString("text").orEmpty())
                }
            }.trim().ifBlank { error("Blank text in Gemini response.") }
        } finally {
            conn.disconnect()
        }
    }
}
