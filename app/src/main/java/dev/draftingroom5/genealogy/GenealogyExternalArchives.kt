package dev.draftingroom5.genealogy

import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

internal data class ArchiveFinding(
    val sourceName: String,
    val title: String,
    val snippet: String,
    val url: String,
    val imageUrl: String? = null,
    val birthDate: String? = null,
    val birthPlace: String? = null,
    val deathDate: String? = null,
    val deathPlace: String? = null,
)

internal data class ExternalSearchLink(
    val label: String,
    val subtitle: String,
    val url: String,
)

/**
 * Queries open public genealogy & historical archives (WikiTree, Library of Congress / Chronicling America,
 * Wikidata / Wikimedia, Internet Archive), downloads verified public evidence images locally,
 * and constructs pre-filled search links for FamilySearch, Find A Grave, Ancestry, and Newspapers.com.
 */
internal object GenealogyExternalArchives {

    suspend fun searchAllOpenArchives(person: GenealogyPerson): List<ArchiveFinding> = withContext(Dispatchers.IO) {
        if (person.fullName.isBlank() || person.fullName == "Unknown") return@withContext emptyList()
        supervisorScope {
            val jobs = listOf(
                async { withTimeoutOrNull(10_000L) { runCatching { searchWikiTree(person) }.getOrDefault(emptyList()) }.orEmpty() },
                async { withTimeoutOrNull(10_000L) { runCatching { searchChroniclingAmerica(person) }.getOrDefault(emptyList()) }.orEmpty() },
                async { withTimeoutOrNull(10_000L) { runCatching { searchWikipedia(person) }.getOrDefault(emptyList()) }.orEmpty() },
                async { withTimeoutOrNull(10_000L) { runCatching { searchInternetArchive(person) }.getOrDefault(emptyList()) }.orEmpty() },
            )
            withTimeoutOrNull(12_000L) { jobs.awaitAll().flatten().take(12) }.orEmpty()
        }
    }

    private fun plausibleBirthYear(person: GenealogyPerson): Int? =
        person.birthYear?.takeIf { it in 1400..2026 }

    private fun plausibleDeathYear(person: GenealogyPerson): Int? {
        val d = person.deathYear?.takeIf { it in 1400..2026 } ?: return null
        val b = plausibleBirthYear(person)
        if (b != null && (d < b || d - b > 112)) return null
        return d
    }

    internal fun searchWikiTree(person: GenealogyPerson): List<ArchiveFinding> {
        val last = person.surname.trim()
        val first = person.givenName.substringBefore(' ').trim()
        if (last.isBlank() || first.isBlank()) return emptyList()
        val bYear = plausibleBirthYear(person)
        val dYear = plausibleDeathYear(person)
        val params = buildString {
            append("https://api.wikitree.com/api.php?action=searchPerson&format=json&limit=5")
            append("&FirstName=").append(enc(first))
            append("&LastName=").append(enc(last))
            bYear?.let { append("&BirthDate=").append(it) }
            dYear?.let { append("&DeathDate=").append(it) }
            append("&fields=Id,Name,RealName,FirstName,LastNameAtBirth,BirthDate,DeathDate,BirthLocation,DeathLocation,PhotoData")
        }
        val text = httpGetText(params, 512_000)
        return parseWikiTreeResponse(text)
    }

    internal fun parseWikiTreeResponse(text: String): List<ArchiveFinding> {
        val arr = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
        val matches = arr.optJSONObject(0)?.optJSONArray("matches") ?: return emptyList()
        return (0 until matches.length()).mapNotNull { i ->
            val m = matches.optJSONObject(i) ?: return@mapNotNull null
            val wikiId = m.optString("Name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val realName = m.optString("RealName").ifBlank { "${m.optString("FirstName")} ${m.optString("LastNameAtBirth")}".trim() }
            val birthDate = m.optString("BirthDate").takeIf { it.isNotBlank() && it != "0000-00-00" }
            val deathDate = m.optString("DeathDate").takeIf { it.isNotBlank() && it != "0000-00-00" }
            val birthLoc = m.optString("BirthLocation").takeIf { it.isNotBlank() }
            val deathLoc = m.optString("DeathLocation").takeIf { it.isNotBlank() }
            val photoPath = m.optJSONObject("PhotoData")?.optString("url")?.takeIf { it.isNotBlank() }
            val imageUrl = photoPath?.let { if (it.startsWith("http")) it else "https://www.wikitree.com$it" }
            val snippet = listOfNotNull(
                birthDate?.let { "Born $it" + (birthLoc?.let { l -> " in $l" }.orEmpty()) },
                deathDate?.let { "Died $it" + (deathLoc?.let { l -> " in $l" }.orEmpty()) },
            ).joinToString(" · ").ifBlank { "WikiTree profile $wikiId" }
            ArchiveFinding(
                sourceName = "WikiTree",
                title = realName,
                snippet = snippet,
                url = "https://www.wikitree.com/wiki/$wikiId",
                imageUrl = imageUrl,
                birthDate = birthDate,
                birthPlace = birthLoc,
                deathDate = deathDate,
                deathPlace = deathLoc,
            )
        }
    }

    internal fun searchChroniclingAmerica(person: GenealogyPerson): List<ArchiveFinding> {
        val queryParts = mutableListOf("\"${person.fullName}\"")
        person.birthPlace.substringAfterLast(',').trim().takeIf { it.length in 2..20 }?.let { queryParts.add(it) }
        val q = enc(queryParts.joinToString(" "))
        val bYear = plausibleBirthYear(person)
        val dYear = plausibleDeathYear(person)
        val yearFilter = buildString {
            bYear?.let { start ->
                val end = (dYear ?: (start + 85)).coerceAtMost(1963)
                if (start <= 1963 && end >= start) append("&dates=$start/$end")
            }
        }
        val url = "https://www.loc.gov/newspapers/?q=$q$yearFilter&fo=json&c=4"
        val text = httpGetText(url, 512_000)
        return parseLocNewspapersResponse(text)
    }

    internal fun parseLocNewspapersResponse(text: String): List<ArchiveFinding> {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
        val results = root.optJSONArray("results") ?: return emptyList()
        return (0 until results.length()).mapNotNull { i ->
            val item = results.optJSONObject(i) ?: return@mapNotNull null
            val title = item.optString("title").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val link = item.optString("id").ifBlank { item.optString("url") }.takeIf { it.startsWith("http") }
                ?: return@mapNotNull null
            val date = item.optString("date").takeIf { it.isNotBlank() }
            val imageArr = item.optJSONArray("image_url")
            val imageUrl = imageArr?.optString(0)?.takeIf { it.startsWith("https://") }
            val descArr = item.optJSONArray("description")
            val desc = descArr?.optString(0)?.takeIf { it.isNotBlank() }
            val snippet = listOfNotNull(date?.let { "Published $it" }, desc).joinToString(" · ")
                .ifBlank { "Historic US newspaper mention" }
            ArchiveFinding(
                sourceName = "Library of Congress",
                title = title,
                snippet = snippet.take(260),
                url = link,
                imageUrl = imageUrl,
            )
        }
    }

    internal fun searchWikipedia(person: GenealogyPerson): List<ArchiveFinding> {
        if (person.birthYear != null && person.birthYear > 1960 && person.deathYear == null) return emptyList()
        val query = buildString {
            append(person.fullName)
            person.birthYear?.let { append(" $it") }
        }
        val searchUrl = "https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=${enc(query)}&srlimit=2&format=json"
        val searchJson = runCatching { JSONObject(httpGetText(searchUrl, 128_000)) }.getOrNull() ?: return emptyList()
        val hits = searchJson.optJSONObject("query")?.optJSONArray("search") ?: return emptyList()
        val out = mutableListOf<ArchiveFinding>()
        for (i in 0 until hits.length()) {
            val title = hits.optJSONObject(i)?.optString("title")?.takeIf { it.isNotBlank() } ?: continue
            if (!title.contains(person.surname, ignoreCase = true)) continue
            val summaryUrl = "https://en.wikipedia.org/api/rest_v1/page/summary/${enc(title.replace(' ', '_'))}"
            val sum = runCatching { JSONObject(httpGetText(summaryUrl, 128_000)) }.getOrNull() ?: continue
            val extract = sum.optString("extract").takeIf { it.isNotBlank() } ?: continue
            val pageUrl = sum.optJSONObject("content_urls")?.optJSONObject("desktop")?.optString("page")
                ?: "https://en.wikipedia.org/wiki/${enc(title.replace(' ', '_'))}"
            val thumb = sum.optJSONObject("thumbnail")?.optString("source")?.takeIf { it.startsWith("https://") }
            out.add(
                ArchiveFinding(
                    sourceName = "Wikipedia / Wikimedia",
                    title = title,
                    snippet = extract.take(260),
                    url = pageUrl,
                    imageUrl = thumb,
                ),
            )
        }
        return out
    }

    internal fun searchInternetArchive(person: GenealogyPerson): List<ArchiveFinding> {
        val q = enc("\"${person.fullName}\" AND mediatype:texts")
        val url = "https://archive.org/advancedsearch.php?q=$q&fl[]=identifier&fl[]=title&fl[]=year&fl[]=description&rows=3&output=json"
        val text = httpGetText(url, 256_000)
        return parseInternetArchiveResponse(text)
    }

    internal fun parseInternetArchiveResponse(text: String): List<ArchiveFinding> {
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
        val docs = root.optJSONObject("response")?.optJSONArray("docs") ?: return emptyList()
        return (0 until docs.length()).mapNotNull { i ->
            val doc = docs.optJSONObject(i) ?: return@mapNotNull null
            val id = doc.optString("identifier").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val title = doc.optString("title").ifBlank { id }
            val year = doc.optString("year").takeIf { it.isNotBlank() }
            val desc = doc.optString("description").takeIf { it.isNotBlank() }
            ArchiveFinding(
                sourceName = "Internet Archive",
                title = title,
                snippet = listOfNotNull(year?.let { "Year $it" }, desc).joinToString(" · ").take(240)
                    .ifBlank { "Digitized historical text" },
                url = "https://archive.org/details/$id",
                imageUrl = "https://archive.org/services/img/$id",
            )
        }
    }

    /** Downloads a matched public evidence image safely into local no-backup storage for preview & .gdz backup. */
    suspend fun downloadEvidenceImage(imageUrl: String, destDir: File, fileStem: String): File? = withContext(Dispatchers.IO) {
        val url = runCatching { URL(imageUrl) }.getOrNull() ?: return@withContext null
        if (url.protocol != "https") return@withContext null
        val bytes = runCatching { httpGetBytes(imageUrl, 4 * 1024 * 1024) }.getOrNull() ?: return@withContext null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return@withContext null
        val ext = when {
            opts.outMimeType?.contains("png", ignoreCase = true) == true -> "png"
            opts.outMimeType?.contains("webp", ignoreCase = true) == true -> "webp"
            else -> "jpg"
        }
        destDir.mkdirs()
        val safeStem = fileStem.replace(Regex("[^A-Za-z0-9_-]"), "_").take(48)
        val out = File(destDir, "$safeStem.$ext")
        out.writeBytes(bytes)
        out
    }

    internal data class ArchivedWebResource(
        val originalUrl: String,
        val finalUrl: String,
        val title: String,
        val mimeType: String,
        val localFile: File?,
        val extractedText: String,
        val candidateImageUrls: List<String>,
        val captureBlockedReason: String? = null,
    )

    /**
     * Downloads a web source (structured public archive API, HTML obituary/memorial/article with
     * JSON-LD & meta extraction, PDF, or image), follows redirects to capture the canonical URL,
     * rejects login-walls/browser-unsupported shells/bot blocks instead of saving broken files,
     * saves a permanent offline copy inside destDir, extracts clean text for AI family mining,
     * and harvests candidate portrait/headstone image URLs.
     */
    suspend fun downloadAndArchiveResource(
        resourceUrl: String,
        destDir: File,
        fileStem: String,
    ): ArchivedWebResource? = withContext(Dispatchers.IO) {
        val parsed = runCatching { URL(resourceUrl) }.getOrNull() ?: return@withContext null
        if (parsed.protocol != "https" && parsed.protocol != "http") return@withContext null

        val capturedAtIso = java.time.Instant.now().toString()
        val safeStem = fileStem.replace(Regex("[^A-Za-z0-9_-]"), "_").take(56).ifBlank { "source_${System.currentTimeMillis()}" }

        // 1. Try clean public structured API first if resourceUrl is already a direct WikiTree/Wikipedia/LOC URL
        tryFetchStructuredPublicApi(resourceUrl, resourceUrl, destDir, safeStem, capturedAtIso)?.let { return@withContext it }

        val fetched = runCatching { httpFetchFollowingRedirects(resourceUrl, maxBytes = 3 * 1024 * 1024) }.getOrNull()
            ?: return@withContext null

        // 2. If a grounding redirect resolved to WikiTree/Wikipedia/LOC, use their structured API
        if (fetched.finalUrl != resourceUrl) {
            tryFetchStructuredPublicApi(resourceUrl, fetched.finalUrl, destDir, safeStem, capturedAtIso)?.let { return@withContext it }
        }

        if (fetched.httpStatus !in 200..299) {
            val friendlyTitle = deriveFriendlySourceTitle("", fetched.finalUrl)
            val reason = when (fetched.httpStatus) {
                401, 403 -> "Site requires sign-in or blocked direct download (HTTP ${fetched.httpStatus})"
                404, 410 -> "Page not found (HTTP ${fetched.httpStatus})"
                429 -> "Rate limited by site (HTTP 429)"
                else -> "Site returned HTTP ${fetched.httpStatus}"
            }
            return@withContext ArchivedWebResource(
                originalUrl = resourceUrl,
                finalUrl = fetched.finalUrl,
                title = friendlyTitle,
                mimeType = "text/plain",
                localFile = null,
                extractedText = "",
                candidateImageUrls = emptyList(),
                captureBlockedReason = reason,
            )
        }

        val mime = fetched.contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
        destDir.mkdirs()

        when {
            mime.startsWith("image/") -> {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(fetched.bytes, 0, fetched.bytes.size, opts)
                if (opts.outWidth <= 0 || opts.outHeight <= 0) return@withContext null
                val ext = when {
                    mime.contains("png") -> "png"
                    mime.contains("webp") -> "webp"
                    else -> "jpg"
                }
                val out = File(destDir, "$safeStem.$ext")
                out.writeBytes(fetched.bytes)
                ArchivedWebResource(
                    originalUrl = resourceUrl,
                    finalUrl = fetched.finalUrl,
                    title = URL(fetched.finalUrl).host.ifBlank { "Archived Image" },
                    mimeType = mime,
                    localFile = out,
                    extractedText = "",
                    candidateImageUrls = listOf(fetched.finalUrl),
                )
            }
            mime == "application/pdf" || fetched.finalUrl.lowercase(Locale.ROOT).endsWith(".pdf") -> {
                val out = File(destDir, "$safeStem.pdf")
                out.writeBytes(fetched.bytes)
                ArchivedWebResource(
                    originalUrl = resourceUrl,
                    finalUrl = fetched.finalUrl,
                    title = File(URL(fetched.finalUrl).path).name.ifBlank { "Archived PDF Document" },
                    mimeType = "application/pdf",
                    localFile = out,
                    extractedText = "",
                    candidateImageUrls = emptyList(),
                )
            }
            else -> {
                val html = fetched.bytes.toString(Charsets.UTF_8)
                val rawTitle = extractHtmlTitle(html)
                val title = deriveFriendlySourceTitle(rawTitle, fetched.finalUrl)
                val structured = extractStructuredHtmlMetadata(html, fetched.finalUrl)
                val bodyText = extractCleanHtmlText(html)
                val combinedText = combineStructuredAndBodyText(structured, bodyText)
                val blockedReason = isUnusableWebCapture(rawTitle, combinedText, fetched.finalUrl)
                if (blockedReason != null) {
                    return@withContext ArchivedWebResource(
                        originalUrl = resourceUrl,
                        finalUrl = fetched.finalUrl,
                        title = title,
                        mimeType = "text/plain",
                        localFile = null,
                        extractedText = "",
                        candidateImageUrls = emptyList(),
                        captureBlockedReason = blockedReason,
                    )
                }
                val images = (structured.imageUrls + extractCandidateImages(html, fetched.finalUrl)).distinct().take(4)
                val snapshot = buildString {
                    appendLine("TITLE: $title")
                    appendLine("URL: ${fetched.finalUrl}")
                    if (fetched.finalUrl != resourceUrl && !resourceUrl.contains("vertexaisearch.cloud.google.com", ignoreCase = true)) {
                        appendLine("REDIRECT_URL: $resourceUrl")
                    }
                    appendLine("CAPTURED_AT: $capturedAtIso")
                    appendLine("----------------------------------------")
                    appendLine()
                    append(combinedText.take(40_000))
                }
                val out = File(destDir, "$safeStem.txt")
                out.writeText(snapshot, Charsets.UTF_8)
                ArchivedWebResource(
                    originalUrl = resourceUrl,
                    finalUrl = fetched.finalUrl,
                    title = title,
                    mimeType = "text/plain",
                    localFile = out,
                    extractedText = combinedText.take(18_000),
                    candidateImageUrls = images,
                )
            }
        }
    }

    private fun tryFetchStructuredPublicApi(
        originalUrl: String,
        canonicalUrl: String,
        destDir: File,
        safeStem: String,
        capturedAtIso: String,
    ): ArchivedWebResource? {
        val parsed = runCatching { URL(canonicalUrl) }.getOrNull() ?: return null
        val host = parsed.host.lowercase(Locale.ROOT)
        val path = parsed.path.orEmpty()

        // WikiTree structured profile API
        if (host.endsWith("wikitree.com") && path.startsWith("/wiki/", ignoreCase = true)) {
            val wikiId = path.removePrefix("/wiki/").substringBefore('/').substringBefore('#').trim()
            if (wikiId.isNotBlank() && !wikiId.contains(':')) {
                val apiUrl = "https://api.wikitree.com/api.php?action=getPerson&format=json&resolveRedirect=1" +
                    "&key=${enc(wikiId)}&fields=Id,Name,RealName,FirstName,MiddleName,LastNameAtBirth,LastNameCurrent,BirthDate,DeathDate,BirthLocation,DeathLocation,Gender,PhotoData,Bio"
                val jsonText = runCatching { httpGetText(apiUrl, 512_000) }.getOrNull() ?: return null
                val parsedPerson = parseWikiTreePersonApi(jsonText, wikiId) ?: return null
                destDir.mkdirs()
                val out = File(destDir, "$safeStem.txt")
                val snapshot = buildString {
                    appendLine("TITLE: ${parsedPerson.title}")
                    appendLine("URL: $canonicalUrl")
                    appendLine("CAPTURED_AT: $capturedAtIso")
                    appendLine("----------------------------------------")
                    appendLine()
                    append(parsedPerson.body.take(40_000))
                }
                out.writeText(snapshot, Charsets.UTF_8)
                return ArchivedWebResource(
                    originalUrl = originalUrl,
                    finalUrl = canonicalUrl,
                    title = parsedPerson.title,
                    mimeType = "text/plain",
                    localFile = out,
                    extractedText = parsedPerson.body.take(18_000),
                    candidateImageUrls = parsedPerson.imageUrls,
                )
            }
        }

        // Wikipedia plain-text extract API
        if (host.endsWith(".wikipedia.org") && path.startsWith("/wiki/", ignoreCase = true)) {
            val pageTitle = path.removePrefix("/wiki/").substringBefore('#').trim()
            if (pageTitle.isNotBlank() && !pageTitle.contains(':')) {
                val apiUrl = "https://$host/w/api.php?action=query&prop=extracts|pageimages&explaintext=1&exchars=16000&piprop=original&redirects=1&format=json&titles=$pageTitle"
                val jsonText = runCatching { httpGetText(apiUrl, 512_000) }.getOrNull() ?: return null
                val parsedWiki = parseWikipediaExtractApi(jsonText) ?: return null
                destDir.mkdirs()
                val out = File(destDir, "$safeStem.txt")
                val snapshot = buildString {
                    appendLine("TITLE: ${parsedWiki.title}")
                    appendLine("URL: $canonicalUrl")
                    appendLine("CAPTURED_AT: $capturedAtIso")
                    appendLine("----------------------------------------")
                    appendLine()
                    append(parsedWiki.body.take(40_000))
                }
                out.writeText(snapshot, Charsets.UTF_8)
                return ArchivedWebResource(
                    originalUrl = originalUrl,
                    finalUrl = canonicalUrl,
                    title = parsedWiki.title,
                    mimeType = "text/plain",
                    localFile = out,
                    extractedText = parsedWiki.body.take(18_000),
                    candidateImageUrls = parsedWiki.imageUrls,
                )
            }
        }

        return null
    }

    private data class StructuredApiRecord(val title: String, val body: String, val imageUrls: List<String>)

    private fun parseWikiTreePersonApi(jsonText: String, fallbackId: String): StructuredApiRecord? {
        val arr = runCatching { JSONArray(jsonText) }.getOrNull() ?: return null
        val person = arr.optJSONObject(0)?.optJSONObject("person") ?: return null
        val realName = person.optString("RealName").ifBlank {
            listOf(person.optString("FirstName"), person.optString("MiddleName"), person.optString("LastNameAtBirth"))
                .filter { it.isNotBlank() }
                .joinToString(" ")
        }.ifBlank { fallbackId }
        val wikiName = person.optString("Name").ifBlank { fallbackId }
        val birthDate = person.optString("BirthDate").takeIf { it.isNotBlank() && it != "0000-00-00" }
        val birthLoc = person.optString("BirthLocation").takeIf { it.isNotBlank() }
        val deathDate = person.optString("DeathDate").takeIf { it.isNotBlank() && it != "0000-00-00" }
        val deathLoc = person.optString("DeathLocation").takeIf { it.isNotBlank() }
        val bio = person.optString("Bio").trim()
        val photoPath = person.optJSONObject("PhotoData")?.optString("url")?.takeIf { it.isNotBlank() }
        val imageUrl = photoPath?.let { if (it.startsWith("http")) it else "https://www.wikitree.com$it" }
        val body = buildString {
            appendLine("WikiTree Profile: $realName ($wikiName)")
            birthDate?.let { appendLine("Birth Date: $it") }
            birthLoc?.let { appendLine("Birth Place: $it") }
            deathDate?.let { appendLine("Death Date: $it") }
            deathLoc?.let { appendLine("Death Place: $it") }
            if (bio.isNotBlank()) {
                appendLine()
                append(bio)
            }
        }.trim()
        if (body.length < 40) return null
        return StructuredApiRecord(
            title = "WikiTree: $realName ($wikiName)",
            body = body,
            imageUrls = listOfNotNull(imageUrl),
        )
    }

    private fun parseWikipediaExtractApi(jsonText: String): StructuredApiRecord? {
        val pages = runCatching { JSONObject(jsonText).optJSONObject("query")?.optJSONObject("pages") }.getOrNull() ?: return null
        val keys = pages.keys()
        while (keys.hasNext()) {
            val page = pages.optJSONObject(keys.next()) ?: continue
            val extract = page.optString("extract").trim()
            if (extract.length >= 80) {
                val title = page.optString("title").trim().ifBlank { "Wikipedia Article" }
                val img = page.optJSONObject("original")?.optString("source")?.takeIf { it.startsWith("https://") }
                return StructuredApiRecord(
                    title = "$title — Wikipedia",
                    body = extract,
                    imageUrls = listOfNotNull(img),
                )
            }
        }
        return null
    }

    /** Writes a permanent offline text record when a remote site blocks direct download (e.g. login wall/paywall/JS shell). */
    fun writeFallbackSourceArchive(
        title: String,
        originalUrl: String,
        summaryText: String,
        destDir: File,
        fileStem: String,
        captureStatus: String? = null,
    ): File {
        destDir.mkdirs()
        val safeStem = fileStem.replace(Regex("[^A-Za-z0-9_-]"), "_").take(56).ifBlank { "source_${System.currentTimeMillis()}" }
        val out = File(destDir, "$safeStem.txt")
        val resolvedTitle = deriveFriendlySourceTitle(title, originalUrl)
        val content = buildString {
            appendLine("TITLE: $resolvedTitle")
            if (originalUrl.isNotBlank()) appendLine("URL: $originalUrl")
            if (!captureStatus.isNullOrBlank()) appendLine("CAPTURE_STATUS: $captureStatus")
            appendLine("CAPTURED_AT: ${java.time.Instant.now()}")
            appendLine("----------------------------------------")
            appendLine()
            append(summaryText.trim())
        }
        out.writeText(content, Charsets.UTF_8)
        return out
    }

    /** Builds a readable, stable filename stem like I1909_FamilySearch_9V4F-NZZ instead of an opaque timestamp. */
    internal fun buildSourceFileStem(
        personId: String,
        sourceName: String,
        url: String,
        suffix: String = "",
    ): String {
        val pid = personId.trim('@').replace(Regex("[^A-Za-z0-9_-]"), "").take(12)
        val parsed = runCatching { URL(url) }.getOrNull()
        val hostTag = when {
            parsed == null -> sourceName
            parsed.host.contains("familysearch", ignoreCase = true) -> {
                val id = extractFamilySearchId(parsed.path)
                if (id != null) "FamilySearch_$id" else "FamilySearch"
            }
            parsed.host.contains("findagrave", ignoreCase = true) -> {
                val memId = Regex("""/memorial/(\d+)""").find(parsed.path)?.groupValues?.get(1)
                if (memId != null) "FindAGrave_$memId" else "FindAGrave"
            }
            parsed.host.contains("wikitree", ignoreCase = true) -> {
                val wikiId = parsed.path.removePrefix("/wiki/").substringBefore('/').trim()
                if (wikiId.isNotBlank()) "WikiTree_$wikiId" else "WikiTree"
            }
            parsed.host.contains("ancestry", ignoreCase = true) -> "Ancestry"
            parsed.host.contains("newspapers", ignoreCase = true) -> "Newspapers"
            parsed.host.contains("wikipedia", ignoreCase = true) -> "Wikipedia"
            else -> parsed.host.removePrefix("www.").substringBefore('.')
        }
        val cleanTag = hostTag.replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_').take(28)
        val cleanSuffix = suffix.replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_').take(12)
        return listOf(pid, cleanTag, cleanSuffix).filter { it.isNotBlank() }.joinToString("_").take(56)
            .ifBlank { "source_${System.currentTimeMillis()}" }
    }

    private fun extractFamilySearchId(path: String): String? {
        Regex("""/person/(?:details|memories|sources)/([A-Z0-9]{4}-[A-Z0-9]{2,4})""", RegexOption.IGNORE_CASE)
            .find(path)?.groupValues?.get(1)?.let { return it.uppercase(Locale.ROOT) }
        Regex("""/ark:/61903/\d+:\d+:([A-Z0-9-]+)""", RegexOption.IGNORE_CASE)
            .find(path)?.groupValues?.get(1)?.let { return it.uppercase(Locale.ROOT) }
        return null
    }

    internal fun isGenericSiteTitle(title: String): Boolean {
        val clean = title.trim().lowercase(Locale.ROOT)
            .removePrefix("www.")
            .removeSuffix(".org")
            .removeSuffix(".com")
            .removeSuffix(".net")
            .trim()
        if (clean.isBlank()) return true
        return clean in setOf(
            "familysearch",
            "ancestry",
            "find a grave",
            "findagrave",
            "newspapers",
            "myheritage",
            "geni",
            "wikitree",
            "wikipedia",
            "legacy",
            "archived web record",
            "verified source",
            "web record",
            "sign in",
            "log in",
            "access denied",
            "just a moment...",
            "just a moment",
            "attention required!",
            "error",
            "403 forbidden",
            "404 not found",
            "page not found",
        )
    }

    internal fun deriveFriendlySourceTitle(rawTitle: String, url: String): String {
        val trimmed = rawTitle.trim()
        if (trimmed.isNotBlank() && !isGenericSiteTitle(trimmed)) return trimmed.take(160)
        val parsed = runCatching { URL(url) }.getOrNull()
        if (parsed != null) {
            val host = parsed.host.lowercase(Locale.ROOT)
            val path = parsed.path.orEmpty()
            when {
                host.contains("familysearch") -> {
                    val fsId = extractFamilySearchId(path)
                    if (fsId != null) {
                        return if (path.contains("/tree/person/", ignoreCase = true)) {
                            "FamilySearch Profile $fsId"
                        } else {
                            "FamilySearch Record $fsId"
                        }
                    }
                    return "FamilySearch Record"
                }
                host.contains("findagrave") -> {
                    val match = Regex("""/memorial/(\d+)(?:/([^/?#]+))?""", RegexOption.IGNORE_CASE).find(path)
                    if (match != null) {
                        val id = match.groupValues[1]
                        val slug = match.groupValues[2].replace('-', ' ').trim()
                            .split(' ').filter { it.isNotBlank() }
                            .joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
                        return if (slug.isNotBlank()) "Find A Grave Memorial #$id ($slug)" else "Find A Grave Memorial #$id"
                    }
                    return "Find A Grave Memorial"
                }
                host.contains("wikitree") -> {
                    val wikiId = path.removePrefix("/wiki/").substringBefore('/').trim()
                    if (wikiId.isNotBlank()) return "WikiTree Profile $wikiId"
                }
                host.contains("ancestry") -> return "Ancestry Historical Record"
                host.contains("newspapers") -> return "Newspapers.com Historical Clipping"
                host.contains("myheritage") -> return "MyHeritage Record"
                host.contains("geni.com") -> return "Geni Family Profile"
            }
            val cleanHost = parsed.host.removePrefix("www.")
            if (cleanHost.isNotBlank()) return cleanHost
        }
        return trimmed.ifBlank { "Verified Source" }
    }

    internal data class StructuredHtmlMetadata(
        val summaryLines: List<String>,
        val imageUrls: List<String>,
    )

    internal fun extractStructuredHtmlMetadata(html: String, baseUrl: String): StructuredHtmlMetadata {
        val lines = LinkedHashSet<String>()
        val images = LinkedHashSet<String>()
        val base = runCatching { URL(baseUrl) }.getOrNull()

        fun addImage(raw: String) {
            val cleaned = decodeHtmlEntities(raw.trim())
            if (cleaned.isBlank() || cleaned.startsWith("data:")) return
            val resolved = runCatching { if (base != null) URL(base, cleaned).toString() else cleaned }.getOrNull() ?: return
            if (!resolved.startsWith("https://")) return
            val lower = resolved.lowercase(Locale.ROOT)
            if (listOf("logo", "icon", "favicon", "sprite", "avatar-default", "placeholder", "pixel", "tracking", ".svg").any { lower.contains(it) }) return
            images.add(resolved)
        }

        // 1. Parse Schema.org JSON-LD blocks before <script> tags are stripped
        val jsonLdRegex = Regex(
            """<script[^>]+type=["']application/ld\+json["'][^>]*>(.*?)</script>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        fun extractNode(obj: JSONObject) {
            val typeStr = obj.opt("@type")?.toString().orEmpty()
            val interesting = listOf("Person", "Article", "NewsArticle", "WebPage", "Cemetery", "Obituary", "Place")
                .any { typeStr.contains(it, ignoreCase = true) }
            if (interesting || obj.has("birthDate") || obj.has("deathDate") || obj.has("articleBody")) {
                fun readTextField(value: Any?): String = when (value) {
                    is String -> decodeHtmlEntities(value).replace(Regex("\\s+"), " ").trim()
                    is JSONObject -> {
                        val name = value.optString("name").trim()
                        val addr = value.opt("address")?.let { a ->
                            when (a) {
                                is String -> a.trim()
                                is JSONObject -> listOf(
                                    a.optString("streetAddress"),
                                    a.optString("addressLocality"),
                                    a.optString("addressRegion"),
                                    a.optString("addressCountry"),
                                ).filter { it.isNotBlank() }.joinToString(", ")
                                else -> ""
                            }
                        }.orEmpty()
                        listOf(name, addr).filter { it.isNotBlank() }.distinct().joinToString(", ")
                    }
                    is JSONArray -> (0 until value.length()).mapNotNull { idx ->
                        readTextField(value.opt(idx)).takeIf { it.isNotBlank() }
                    }.distinct().joinToString("; ")
                    else -> ""
                }
                readTextField(obj.opt("headline")).ifBlank { readTextField(obj.opt("name")) }
                    .takeIf { it.isNotBlank() && !isGenericSiteTitle(it) }?.let { lines.add("Record: $it") }
                readTextField(obj.opt("alternateName")).takeIf { it.isNotBlank() }?.let { lines.add("Also Known As: $it") }
                readTextField(obj.opt("birthDate")).takeIf { it.isNotBlank() }?.let { lines.add("Birth Date: $it") }
                readTextField(obj.opt("birthPlace")).takeIf { it.isNotBlank() }?.let { lines.add("Birth Place: $it") }
                readTextField(obj.opt("deathDate")).takeIf { it.isNotBlank() }?.let { lines.add("Death Date: $it") }
                readTextField(obj.opt("deathPlace")).takeIf { it.isNotBlank() }?.let { lines.add("Death Place: $it") }
                readTextField(obj.opt("parent")).takeIf { it.isNotBlank() }?.let { lines.add("Parents: $it") }
                readTextField(obj.opt("spouse")).takeIf { it.isNotBlank() }?.let { lines.add("Spouse: $it") }
                readTextField(obj.opt("children")).takeIf { it.isNotBlank() }?.let { lines.add("Children: $it") }
                readTextField(obj.opt("datePublished")).takeIf { it.isNotBlank() }?.let { lines.add("Published: $it") }
                readTextField(obj.opt("publisher")).takeIf { it.isNotBlank() }?.let { lines.add("Publisher: $it") }
                readTextField(obj.opt("description")).takeIf { it.length >= 25 }?.let { lines.add("Summary: $it") }
                readTextField(obj.opt("articleBody")).takeIf { it.length >= 40 }?.let { lines.add(it) }
                when (val img = obj.opt("image")) {
                    is String -> addImage(img)
                    is JSONObject -> addImage(img.optString("url"))
                    is JSONArray -> for (k in 0 until img.length()) {
                        when (val entry = img.opt(k)) {
                            is String -> addImage(entry)
                            is JSONObject -> addImage(entry.optString("url"))
                        }
                    }
                }
            }
            obj.optJSONArray("@graph")?.let { graph ->
                for (i in 0 until graph.length()) {
                    graph.optJSONObject(i)?.let(::extractNode)
                }
            }
            obj.optJSONObject("mainEntity")?.let(::extractNode)
        }
        jsonLdRegex.findAll(html).take(8).forEach { match ->
            val rawJson = match.groupValues[1].trim()
            if (rawJson.startsWith("{")) {
                runCatching { extractNode(JSONObject(rawJson)) }
            } else if (rawJson.startsWith("[")) {
                runCatching {
                    val arr = JSONArray(rawJson)
                    for (i in 0 until arr.length()) arr.optJSONObject(i)?.let(::extractNode)
                }
            }
        }

        // 2. Extract meta description / og:description
        val metaDescRegex1 = Regex(
            """<meta[^>]+(?:property|name)=["'](?:og:description|twitter:description|description)["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        )
        val metaDescRegex2 = Regex(
            """<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["'](?:og:description|twitter:description|description)["']""",
            RegexOption.IGNORE_CASE,
        )
        val descriptions = (metaDescRegex1.findAll(html) + metaDescRegex2.findAll(html))
            .map { decodeHtmlEntities(it.groupValues[1]).replace(Regex("\\s+"), " ").trim() }
            .filter { it.length >= 35 }
            .distinct()
            .toList()
        descriptions.forEach { desc ->
            val lower = desc.lowercase(Locale.ROOT)
            val isGenericSitePromo = listOf(
                "discover your family history",
                "explore the world's largest collection",
                "free family tree",
                "search billions of records",
                "find a grave, database and images",
            ).any { lower.contains(it) } && desc.length < 180
            if (!isGenericSitePromo && lines.none { it.contains(desc.take(60), ignoreCase = true) }) {
                lines.add("Description: $desc")
            }
        }

        return StructuredHtmlMetadata(summaryLines = lines.toList(), imageUrls = images.toList())
    }

    private fun combineStructuredAndBodyText(structured: StructuredHtmlMetadata, bodyText: String): String {
        val cleanedBodyLines = bodyText.lines().filterNot { line ->
            val lower = line.lowercase(Locale.ROOT)
            lower.contains("your web browser is not fully supported") ||
                lower.contains("please update to the latest version to enjoy") ||
                lower.contains("javascript is required") ||
                lower.contains("please enable javascript")
        }.joinToString("\n").trim()

        val sb = StringBuilder()
        if (structured.summaryLines.isNotEmpty()) {
            structured.summaryLines.forEach { sb.appendLine(it) }
        }
        if (cleanedBodyLines.isNotBlank()) {
            val bodyStillUnusable = isUnusableWebCapture("", cleanedBodyLines, "") != null
            if (!bodyStillUnusable || structured.summaryLines.isEmpty()) {
                if (sb.isNotEmpty()) sb.appendLine()
                sb.append(cleanedBodyLines)
            }
        }
        return sb.toString().trim()
    }

    /**
     * Detects browser-unsupported notices, JS-only SPA shells, login/paywall walls, bot/Cloudflare blocks,
     * and HTTP error pages so they are NEVER saved as archived genealogical sources.
     * Returns a human-readable reason if unusable, or null if the captured text contains real record content.
     */
    internal fun isUnusableWebCapture(title: String, extractedText: String, finalUrl: String): String? {
        val lowerUrl = finalUrl.lowercase(Locale.ROOT)
        if (listOf("/auth/", "/signin", "/sign-in", "/login", "/log-in", "/account/signin", "/ident/").any { lowerUrl.contains(it) }) {
            return "Site redirected to sign-in page"
        }
        val combined = "$title\n$extractedText".lowercase(Locale.ROOT)
        val trimmedText = extractedText.trim()
        val nonTitleText = trimmedText.lines()
            .filterNot { it.trim().equals(title.trim(), ignoreCase = true) }
            .joinToString("\n")
            .trim()

        val hardBrowserBlockers = listOf(
            "your web browser is not fully supported",
            "web browser is not supported",
            "browser is no longer supported",
            "please update to the latest version to enjoy",
            "update your browser to view",
            "unsupported browser",
            "outdated browser",
        )
        if (hardBrowserBlockers.any { combined.contains(it) } && nonTitleText.length < 600) {
            return "Site requires a newer interactive browser session"
        }

        val jsShellBlockers = listOf(
            "you need to enable javascript to run this app",
            "javascript is required",
            "javascript must be enabled",
            "please enable javascript",
            "requires javascript to work",
            "turn on javascript",
            "please enable cookies",
            "cookies are disabled in your browser",
        )
        if (jsShellBlockers.any { combined.contains(it) } && nonTitleText.length < 700) {
            return "Page requires JavaScript rendering"
        }

        val botAndErrorBlockers = listOf(
            "just a moment...",
            "checking your browser before accessing",
            "verify you are human",
            "pardon our interruption",
            "attention required! | cloudflare",
            "enable javascript and cookies to continue",
            "access denied",
            "request blocked",
            "403 forbidden",
            "404 not found",
            "the page you requested could not be found",
            "temporarily unavailable",
            "unusual traffic from your computer",
        )
        if (botAndErrorBlockers.any { combined.contains(it) } && nonTitleText.length < 900) {
            return "Site blocked automated download"
        }

        val loginWallPhrases = listOf(
            "sign in to familysearch",
            "log in to familysearch",
            "create a free account to view",
            "sign in to continue",
            "log in to continue",
            "subscribe to read this",
            "start your free trial",
            "join ancestry to view",
            "members only",
        )
        if (loginWallPhrases.any { combined.contains(it) } && nonTitleText.length < 700) {
            return "Site requires sign-in to view this record"
        }

        val wordCount = nonTitleText.split(Regex("\\s+")).count { it.length >= 2 }
        if (nonTitleText.length < 60 || wordCount < 10) {
            return "Page returned no readable record text"
        }
        return null
    }

    /** Inspects an existing saved .txt source file and returns a reason string if it is a broken boilerplate capture. */
    internal fun inspectArchivedTextFileForBrokenCapture(fileText: String): String? {
        if (fileText.isBlank()) return "Empty archive file"
        val separatorIdx = fileText.indexOf("----------------------------------------")
        val header = if (separatorIdx >= 0) fileText.substring(0, separatorIdx) else ""
        val body = if (separatorIdx >= 0) fileText.substring(separatorIdx + 40).trim() else fileText.trim()
        // Already a cleanly written verified fallback summary (unless broken text somehow leaked into it)
        val hasCaptureStatus = header.contains("CAPTURE_STATUS:", ignoreCase = true)
        val title = header.lines().firstOrNull { it.startsWith("TITLE:", ignoreCase = true) }
            ?.substringAfter(':')?.trim().orEmpty()
        val url = header.lines().firstOrNull { it.startsWith("URL:", ignoreCase = true) }
            ?.substringAfter(':')?.trim().orEmpty()
        val reason = isUnusableWebCapture(title, body, url)
        if (hasCaptureStatus && reason == null) return null
        if (hasCaptureStatus && !body.lowercase(Locale.ROOT).contains("browser is not fully supported") &&
            !body.lowercase(Locale.ROOT).contains("enable javascript") && body.length >= 50
        ) {
            return null
        }
        return reason
    }

    /** Extracts a canonical record identity key (e.g. findagrave:113331610, familysearch:9V4F-NZZ) for exact URL verification. */
    internal fun extractRecordIdentityKey(url: String): String? {
        val parsed = runCatching { URL(url.trim()) }.getOrNull() ?: return null
        val host = parsed.host.lowercase(Locale.ROOT).removePrefix("www.")
        val path = parsed.path.orEmpty().trimEnd('/')
        when {
            host.endsWith("findagrave.com") -> {
                Regex("""/memorial/(\d+)""", RegexOption.IGNORE_CASE).find(path)?.groupValues?.get(1)?.let {
                    return "findagrave:$it"
                }
            }
            host.endsWith("familysearch.org") -> {
                extractFamilySearchId(path)?.let { return "familysearch:$it" }
            }
            host.endsWith("wikitree.com") && path.startsWith("/wiki/", ignoreCase = true) -> {
                val id = path.removePrefix("/wiki/").substringBefore('/').trim().lowercase(Locale.ROOT)
                if (id.isNotBlank()) return "wikitree:$id"
            }
        }
        return "$host${path.lowercase(Locale.ROOT)}"
    }

    /**
     * Returns true ONLY if candidateUrl was genuinely returned by an open archive API or Google Search grounding
     * (matching either normalized URL or canonical record ID such as Find A Grave memorial # / FamilySearch PID).
     * Prevents LLM-hallucinated memorial numbers or profile IDs from ever being blindly linked.
     */
    internal fun isUrlBackedByVerifiedSources(candidateUrl: String, verifiedUrls: Collection<String>): Boolean {
        val cleanCandidate = candidateUrl.trim()
        if (!cleanCandidate.startsWith("http")) return false
        val candidateKey = extractRecordIdentityKey(cleanCandidate)
        for (verified in verifiedUrls) {
            val cleanVerified = verified.trim()
            if (cleanVerified.equals(cleanCandidate, ignoreCase = true)) return true
            if (candidateKey != null && candidateKey == extractRecordIdentityKey(cleanVerified)) return true
        }
        return false
    }

    /**
     * Verifies that a fetched/redirected web resource actually belongs to the target person (or immediate family)
     * rather than a 404 dead page or a different person's memorial/profile caused by a hallucinated ID.
     */
    internal fun doesArchivedResourceMatchPerson(
        archived: ArchivedWebResource,
        person: GenealogyPerson,
        familySurnames: Set<String> = emptySet(),
    ): Boolean {
        if (archived.captureBlockedReason?.startsWith("Page not found", ignoreCase = true) == true) {
            return false
        }
        val candidateSurnames = LinkedHashSet<String>().apply {
            person.surname.trim().lowercase(Locale.ROOT).takeIf { it.length >= 2 }?.let(::add)
            person.aka.split(Regex("[^A-Za-z]+")).map { it.lowercase(Locale.ROOT) }.filter { it.length >= 3 }.let(::addAll)
            familySurnames.map { it.trim().lowercase(Locale.ROOT) }.filter { it.length >= 2 }.let(::addAll)
        }
        val givenToken = person.givenName.trim().substringBefore(' ').lowercase(Locale.ROOT).takeIf { it.length >= 3 }

        // Check Find A Grave canonical slug: /memorial/<id>/<person-name-slug>
        val finalParsed = runCatching { URL(archived.finalUrl) }.getOrNull()
        if (finalParsed != null && finalParsed.host.lowercase(Locale.ROOT).endsWith("findagrave.com")) {
            val slug = Regex("""/memorial/\d+/([^/?#]+)""", RegexOption.IGNORE_CASE)
                .find(finalParsed.path.orEmpty())?.groupValues?.get(1)?.lowercase(Locale.ROOT).orEmpty()
            if (slug.isNotBlank() && candidateSurnames.isNotEmpty()) {
                val slugTokens = slug.split(Regex("[^a-z]+")).filter { it.length >= 2 }.toSet()
                val matchesSurname = candidateSurnames.any { it in slugTokens || slug.contains(it) }
                if (!matchesSurname) return false
            }
        }

        // Check downloaded page title + text for at least one matching surname (or full given name if surname is missing)
        if (archived.localFile != null && archived.extractedText.isNotBlank()) {
            val haystack = "${archived.title}\n${archived.extractedText}".lowercase(Locale.ROOT)
            if (candidateSurnames.isNotEmpty()) {
                if (candidateSurnames.none { haystack.contains(it) }) return false
            } else if (givenToken != null) {
                if (!haystack.contains(givenToken)) return false
            }
        }
        return true
    }

    internal fun extractHtmlTitle(html: String): String {
        val ogTitle = Regex(
            """<meta[^>]+(?:property|name)=["'](?:og:title|twitter:title)["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        ).find(html)?.groupValues?.get(1)
        val ogTitleRev = Regex(
            """<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["'](?:og:title|twitter:title)["']""",
            RegexOption.IGNORE_CASE,
        ).find(html)?.groupValues?.get(1)
        val titleTag = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.get(1)
        return decodeHtmlEntities((ogTitle ?: ogTitleRev ?: titleTag).orEmpty()).replace(Regex("\\s+"), " ").trim().take(160)
    }

    internal fun extractCleanHtmlText(html: String): String {
        val stripped = html
            .replace(Regex("""<(script|style|noscript|svg|iframe|nav|footer|header|aside|form|button)[^>]*>.*?</\1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), " ")
            .replace(Regex("""<(?:br|p|div|li|tr|h[1-6]|section|article|dd|dt)[^>]*>""", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("""<[^>]+>"""), " ")
        val decoded = decodeHtmlEntities(stripped)
        return decoded.lines()
            .map { it.replace(Regex("[ \\t]+"), " ").trim() }
            .filter { it.isNotBlank() }
            .joinToString("\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    internal fun extractCandidateImages(html: String, baseUrl: String): List<String> {
        val found = LinkedHashSet<String>()
        val base = runCatching { URL(baseUrl) }.getOrNull()
        fun accept(raw: String) {
            val cleaned = decodeHtmlEntities(raw.trim())
            if (cleaned.isBlank() || cleaned.startsWith("data:")) return
            val resolved = runCatching { if (base != null) URL(base, cleaned).toString() else cleaned }.getOrNull() ?: return
            if (!resolved.startsWith("https://")) return
            val lower = resolved.lowercase(Locale.ROOT)
            if (listOf("logo", "icon", "favicon", "sprite", "avatar-default", "placeholder", "pixel", "tracking", "ad-", "doubleclick", ".svg").any { lower.contains(it) }) {
                return
            }
            found.add(resolved)
        }
        val metaRegex = Regex(
            """<meta[^>]+(?:property|name)=["'](?:og:image|twitter:image|og:image:secure_url)["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        )
        metaRegex.findAll(html).forEach { accept(it.groupValues[1]) }
        val metaRevRegex = Regex(
            """<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["'](?:og:image|twitter:image)["']""",
            RegexOption.IGNORE_CASE,
        )
        metaRevRegex.findAll(html).forEach { accept(it.groupValues[1]) }
        val imgRegex = Regex("""<img[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        imgRegex.findAll(html).take(25).forEach { match ->
            val src = match.groupValues[1]
            val lower = src.lowercase(Locale.ROOT)
            if (lower.contains(".jpg") || lower.contains(".jpeg") || lower.contains(".png") || lower.contains(".webp") || lower.contains("photo") || lower.contains("portrait") || lower.contains("obit") || lower.contains("grave")) {
                accept(src)
            }
        }
        return found.take(4)
    }

    private fun decodeHtmlEntities(text: String): String = text
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&nbsp;", " ")
        .replace("&mdash;", "—")
        .replace("&ndash;", "–")
        .replace("&rsquo;", "’")
        .replace("&lsquo;", "‘")
        .replace("&rdquo;", "”")
        .replace("&ldquo;", "“")
        .replace(Regex("&#(\\d+);")) { m ->
            m.groupValues[1].toIntOrNull()?.takeIf { it in 32..65535 }?.toChar()?.toString() ?: " "
        }
        .replace(Regex("&#x([0-9a-fA-F]+);")) { m ->
            m.groupValues[1].toIntOrNull(16)?.takeIf { it in 32..65535 }?.toChar()?.toString() ?: " "
        }

    private data class FetchedPayload(
        val finalUrl: String,
        val contentType: String,
        val bytes: ByteArray,
        val httpStatus: Int,
    )

    private fun httpFetchFollowingRedirects(startUrl: String, maxBytes: Int): FetchedPayload {
        var lastErr: Throwable? = null
        repeat(2) { attempt ->
            try {
                var currentUrl = startUrl
                repeat(8) {
                    val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10_000
                        readTimeout = 14_000
                        requestMethod = "GET"
                        instanceFollowRedirects = false
                        setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36")
                        setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,application/pdf,image/*,*/*;q=0.8")
                        setRequestProperty("Accept-Language", "en-US,en;q=0.9")
                        setRequestProperty("Upgrade-Insecure-Requests", "1")
                        if (attempt > 0) setRequestProperty("Connection", "close")
                    }
                    try {
                        val code = connection.responseCode
                        if (code in 300..399) {
                            val loc = connection.getHeaderField("Location")?.takeIf { it.isNotBlank() }
                                ?: error("Redirect without Location")
                            currentUrl = URL(URL(currentUrl), loc).toString()
                            return@repeat
                        }
                        val ct = connection.contentType.orEmpty()
                        if (code !in 200..299) {
                            return FetchedPayload(currentUrl, ct, ByteArray(0), code)
                        }
                        val bytes = connection.inputStream.use { stream ->
                            val data = stream.readNBytes(maxBytes + 1)
                            if (data.size > maxBytes) data.copyOf(maxBytes) else data
                        }
                        return FetchedPayload(currentUrl, ct, bytes, code)
                    } finally {
                        connection.disconnect()
                    }
                }
                error("Too many redirects")
            } catch (err: java.io.IOException) {
                lastErr = err
                if (attempt == 0) runCatching { Thread.sleep(500L) }
            }
        }
        throw (lastErr ?: IllegalStateException("Resource fetch failed"))
    }

    /** Pre-filled 1-tap search URLs for major genealogy databases (FamilySearch, Find A Grave, Ancestry, Newspapers.com). */
    fun externalSearchLinks(person: GenealogyPerson): List<ExternalSearchLink> {
        val given = enc(person.givenName)
        val surname = enc(person.surname)
        val full = enc(person.fullName)
        val bYear = person.birthYear
        val dYear = person.deathYear
        val place = enc(person.birthPlace.ifBlank { person.deathPlace })

        val familySearchUrl = buildString {
            append("https://www.familysearch.org/search/record/results?q.givenName=$given&q.surname=$surname")
            if (bYear != null) append("&q.birthLikeDate.from=${bYear - 2}&q.birthLikeDate.to=${bYear + 2}")
            if (dYear != null) append("&q.deathLikeDate.from=${dYear - 2}&q.deathLikeDate.to=${dYear + 2}")
            if (place.isNotBlank()) append("&q.birthLikePlace=$place")
        }
        val findAGraveUrl = buildString {
            append("https://www.findagrave.com/memorial/search?firstname=$given&lastname=$surname")
            if (bYear != null) append("&birthyear=$bYear&birthyearfilter=3")
            if (dYear != null) append("&deathyear=$dYear&deathyearfilter=3")
        }
        val ancestryUrl = buildString {
            append("https://www.ancestry.com/search/?name=${enc("${person.givenName}_${person.surname}")}")
            if (bYear != null) append("&birth=$bYear")
            if (dYear != null) append("&death=$dYear")
        }
        val newspapersUrl = buildString {
            append("https://www.newspapers.com/search/?query=$full")
            if (bYear != null) append("&dr_year=$bYear-${dYear ?: (bYear + 90)}")
        }
        val locUrl = "https://www.loc.gov/newspapers/?q=$full"

        return listOf(
            ExternalSearchLink("FamilySearch", "Free historical records & shared tree", familySearchUrl),
            ExternalSearchLink("Find A Grave", "Cemetery memorials & gravestone photos", findAGraveUrl),
            ExternalSearchLink("Ancestry", "Census, vital records & family trees", ancestryUrl),
            ExternalSearchLink("Newspapers.com", "Obituaries, weddings & local news", newspapersUrl),
            ExternalSearchLink("Chronicling America", "Free Library of Congress newspapers", locUrl),
        )
    }

    /**
     * Searches standardized places online (cities, counties, states, countries, churches, cemeteries)
     * via OpenStreetMap Nominatim with Open-Meteo Geocoding fallback.
     */
    suspend fun searchPlacesOnline(query: String, limit: Int = 8): List<String> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.length < 2) return@withContext emptyList()
        val nominatim = runCatching {
            val url = "https://nominatim.openstreetmap.org/search?format=jsonv2&addressdetails=1&accept-language=en&limit=$limit&q=${enc(clean)}"
            parseNominatimPlaceResults(httpGetText(url, 256_000))
        }.getOrDefault(emptyList())
        if (nominatim.isNotEmpty()) return@withContext nominatim.take(limit)

        val cityToken = clean.substringBefore(',').trim()
        val regionFilter = clean.substringAfter(',', "").trim()
        if (cityToken.length < 2) return@withContext emptyList()
        runCatching {
            val url = "https://geocoding-api.open-meteo.com/v1/search?name=${enc(cityToken)}&count=12&language=en&format=json"
            val parsed = parseOpenMeteoPlaceResults(httpGetText(url, 256_000))
            if (regionFilter.isNotBlank()) {
                val filtered = parsed.filter { it.contains(regionFilter, ignoreCase = true) }
                if (filtered.isNotEmpty()) filtered.take(limit) else parsed.take(limit)
            } else {
                parsed.take(limit)
            }
        }.getOrDefault(emptyList())
    }

    internal fun parseNominatimPlaceResults(jsonText: String): List<String> {
        val arr = runCatching { JSONArray(jsonText) }.getOrNull() ?: return emptyList()
        val results = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val addr = item.optJSONObject("address")
            val formatted = if (addr != null) {
                val poiName = item.optString("name").trim()
                val locality = addr.optString("city").ifBlank {
                    addr.optString("town").ifBlank {
                        addr.optString("village").ifBlank {
                            addr.optString("hamlet").ifBlank { addr.optString("municipality") }
                        }
                    }
                }.trim()
                val county = addr.optString("county").trim()
                val state = addr.optString("state").ifBlank { addr.optString("region") }.trim()
                val country = addr.optString("country").trim()

                val parts = mutableListOf<String>()
                fun addUnique(seg: String) {
                    val s = seg.trim()
                    if (s.isNotBlank() && parts.none { it.equals(s, ignoreCase = true) }) {
                        parts.add(s)
                    }
                }
                val itemClass = item.optString("class")
                val includePoi = poiName.isNotBlank() &&
                    (itemClass in setOf("amenity", "landuse", "building", "historic", "tourism", "leisure") || locality.isBlank())
                if (includePoi) addUnique(poiName)
                addUnique(locality)
                addUnique(county)
                addUnique(state)
                addUnique(country)
                parts.joinToString(", ")
            } else {
                item.optString("display_name").trim()
            }
            if (formatted.isNotBlank()) results.add(formatted)
        }
        return results.toList()
    }

    internal fun parseOpenMeteoPlaceResults(jsonText: String): List<String> {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("results") ?: return emptyList()
        val results = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val parts = mutableListOf<String>()
            fun addUnique(seg: String) {
                val s = seg.trim()
                if (s.isNotBlank() && parts.none { it.equals(s, ignoreCase = true) }) {
                    parts.add(s)
                }
            }
            addUnique(item.optString("name"))
            addUnique(item.optString("admin2"))
            addUnique(item.optString("admin1"))
            addUnique(item.optString("country"))
            if (parts.isNotEmpty()) results.add(parts.joinToString(", "))
        }
        return results.toList()
    }

    private fun enc(value: String): String = URLEncoder.encode(value.trim(), "UTF-8")

    private fun httpGetText(address: String, limit: Int): String = httpGetBytes(address, limit).toString(Charsets.UTF_8)

    private fun httpGetBytes(address: String, limit: Int): ByteArray {
        var lastErr: Throwable? = null
        repeat(2) { attempt ->
            val connection = (URL(address).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 10_000
                requestMethod = "GET"
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "DraftingRoom5-Genealogy/1.0")
                setRequestProperty("Accept", "application/json,image/*,*/*")
                if (attempt > 0) setRequestProperty("Connection", "close")
            }
            try {
                if (connection.responseCode !in 200..299) error("Archive HTTP ${connection.responseCode}")
                return connection.inputStream.use { stream ->
                    val bytes = stream.readNBytes(limit + 1)
                    require(bytes.size <= limit) { "Archive response too large" }
                    bytes
                }
            } catch (err: java.io.IOException) {
                lastErr = err
                if (attempt == 0) runCatching { Thread.sleep(400L) }
            } finally {
                connection.disconnect()
            }
        }
        throw (lastErr ?: IllegalStateException("Archive request failed"))
    }
}
