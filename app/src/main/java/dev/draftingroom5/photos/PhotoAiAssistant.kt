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

        val candidateAlbums = index.albums.take(60)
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

    // ── Pure parsing & local fallback helpers (unit-testable) ─────────────────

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
        val validAlbums = index.albums.mapTo(HashSet()) { it.id }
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

        val matchedAlbums = index.albums.filter { a ->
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
