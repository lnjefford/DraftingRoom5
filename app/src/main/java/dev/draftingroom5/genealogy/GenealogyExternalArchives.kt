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
        val localFile: File,
        val extractedText: String,
        val candidateImageUrls: List<String>,
    )

    /**
     * Downloads a web source (HTML obituary/memorial/article, PDF, or image), follows redirects to
     * capture the canonical URL, saves a permanent offline copy inside destDir, extracts clean text
     * for AI family mining, and harvests candidate portrait/headstone image URLs.
     */
    suspend fun downloadAndArchiveResource(
        resourceUrl: String,
        destDir: File,
        fileStem: String,
    ): ArchivedWebResource? = withContext(Dispatchers.IO) {
        val parsed = runCatching { URL(resourceUrl) }.getOrNull() ?: return@withContext null
        if (parsed.protocol != "https" && parsed.protocol != "http") return@withContext null

        val fetched = runCatching { httpFetchFollowingRedirects(resourceUrl, maxBytes = 3 * 1024 * 1024) }.getOrNull()
            ?: return@withContext null
        val mime = fetched.contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
        destDir.mkdirs()
        val safeStem = fileStem.replace(Regex("[^A-Za-z0-9_-]"), "_").take(48)
        val capturedAtIso = java.time.Instant.now().toString()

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
                val title = extractHtmlTitle(html).ifBlank {
                    runCatching { URL(fetched.finalUrl).host }.getOrDefault("Archived Web Record")
                }
                val cleanText = extractCleanHtmlText(html)
                if (cleanText.length < 40) return@withContext null
                val images = extractCandidateImages(html, fetched.finalUrl)
                val snapshot = buildString {
                    appendLine("TITLE: $title")
                    appendLine("URL: ${fetched.finalUrl}")
                    if (fetched.finalUrl != resourceUrl) appendLine("REDIRECT_URL: $resourceUrl")
                    appendLine("CAPTURED_AT: $capturedAtIso")
                    appendLine("----------------------------------------")
                    appendLine()
                    append(cleanText.take(40_000))
                }
                val out = File(destDir, "$safeStem.txt")
                out.writeText(snapshot, Charsets.UTF_8)
                ArchivedWebResource(
                    originalUrl = resourceUrl,
                    finalUrl = fetched.finalUrl,
                    title = title,
                    mimeType = "text/plain",
                    localFile = out,
                    extractedText = cleanText.take(18_000),
                    candidateImageUrls = images,
                )
            }
        }
    }

    /** Writes a permanent offline text record when a remote site blocks direct download (e.g. 403/paywall). */
    fun writeFallbackSourceArchive(
        title: String,
        originalUrl: String,
        summaryText: String,
        destDir: File,
        fileStem: String,
    ): File {
        destDir.mkdirs()
        val safeStem = fileStem.replace(Regex("[^A-Za-z0-9_-]"), "_").take(48)
        val out = File(destDir, "$safeStem.txt")
        val content = buildString {
            appendLine("TITLE: ${title.ifBlank { "Verified Source" }}")
            if (originalUrl.isNotBlank()) appendLine("URL: $originalUrl")
            appendLine("CAPTURED_AT: ${java.time.Instant.now()}")
            appendLine("----------------------------------------")
            appendLine()
            append(summaryText.trim())
        }
        out.writeText(content, Charsets.UTF_8)
        return out
    }

    internal fun extractHtmlTitle(html: String): String {
        val ogTitle = Regex(
            """<meta[^>]+(?:property|name)=["'](?:og:title|twitter:title)["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        ).find(html)?.groupValues?.get(1)
        val titleTag = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(html)?.groupValues?.get(1)
        return decodeHtmlEntities((ogTitle ?: titleTag).orEmpty()).replace(Regex("\\s+"), " ").trim().take(160)
    }

    internal fun extractCleanHtmlText(html: String): String {
        val stripped = html
            .replace(Regex("""<(script|style|noscript|svg|iframe|nav|footer)[^>]*>.*?</\1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
            .replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), " ")
            .replace(Regex("""<(?:br|p|div|li|tr|h[1-6]|section|article)[^>]*>""", RegexOption.IGNORE_CASE), "\n")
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

    private data class FetchedPayload(val finalUrl: String, val contentType: String, val bytes: ByteArray)

    private fun httpFetchFollowingRedirects(startUrl: String, maxBytes: Int): FetchedPayload {
        var lastErr: Throwable? = null
        repeat(2) { attempt ->
            try {
                var currentUrl = startUrl
                repeat(6) {
                    val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10_000
                        readTimeout = 14_000
                        requestMethod = "GET"
                        instanceFollowRedirects = false
                        setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36")
                        setRequestProperty("Accept", "text/html,application/xhtml+xml,application/pdf,image/*,*/*;q=0.8")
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
                        if (code !in 200..299) error("Resource HTTP $code")
                        val ct = connection.contentType.orEmpty()
                        val bytes = connection.inputStream.use { stream ->
                            val data = stream.readNBytes(maxBytes + 1)
                            if (data.size > maxBytes) data.copyOf(maxBytes) else data
                        }
                        return FetchedPayload(currentUrl, ct, bytes)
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
