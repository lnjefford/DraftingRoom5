package dev.draftingroom5.genealogy

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapFactory
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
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
        if (opts.outWidth < 80 || opts.outHeight < 80) return@withContext null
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
        context: Context? = null,
    ): ArchivedWebResource? = withContext(Dispatchers.IO) {
        val parsed = runCatching { URL(resourceUrl) }.getOrNull() ?: return@withContext null
        if (parsed.protocol != "https" && parsed.protocol != "http") return@withContext null
        if (isBareHomepageUrl(resourceUrl)) {
            return@withContext ArchivedWebResource(
                originalUrl = resourceUrl,
                finalUrl = resourceUrl,
                title = deriveFriendlySourceTitle("", resourceUrl),
                mimeType = "text/plain",
                localFile = null,
                extractedText = "",
                candidateImageUrls = emptyList(),
                captureBlockedReason = "URL points to a site homepage rather than a specific record",
            )
        }

        val capturedAtIso = java.time.Instant.now().toString()
        val safeStem = fileStem.replace(Regex("[^A-Za-z0-9_-]"), "_").take(56).ifBlank { "source_${System.currentTimeMillis()}" }

        // 1. Try clean public structured API first if resourceUrl is already a direct WikiTree/Wikipedia/LOC URL
        tryFetchStructuredPublicApi(resourceUrl, resourceUrl, destDir, safeStem, capturedAtIso)?.let { return@withContext it }

        val fetched = runCatching { httpFetchFollowingRedirects(resourceUrl, maxBytes = 3 * 1024 * 1024) }.getOrNull()
        if (fetched == null) {
            if (context != null) {
                tryCaptureViaOffscreenWebView(context, resourceUrl, resourceUrl, destDir, safeStem, capturedAtIso)?.let {
                    return@withContext it
                }
            }
            return@withContext null
        }

        // 2. If a grounding redirect resolved to WikiTree/Wikipedia/LOC, use their structured API
        if (fetched.finalUrl != resourceUrl) {
            if (isBareHomepageUrl(fetched.finalUrl)) {
                return@withContext ArchivedWebResource(
                    originalUrl = resourceUrl,
                    finalUrl = fetched.finalUrl,
                    title = deriveFriendlySourceTitle("", fetched.finalUrl),
                    mimeType = "text/plain",
                    localFile = null,
                    extractedText = "",
                    candidateImageUrls = emptyList(),
                    captureBlockedReason = "Link redirected to a site homepage rather than a specific record",
                )
            }
            tryFetchStructuredPublicApi(resourceUrl, fetched.finalUrl, destDir, safeStem, capturedAtIso)?.let { return@withContext it }
        }

        if (fetched.httpStatus !in 200..299) {
            if (context != null && fetched.httpStatus in setOf(0, 403, 406, 429) && !isBareHomepageUrl(fetched.finalUrl)) {
                tryCaptureViaOffscreenWebView(context, resourceUrl, fetched.finalUrl, destDir, safeStem, capturedAtIso)?.let {
                    return@withContext it
                }
            }
            val friendlyTitle = deriveFriendlySourceTitle("", fetched.finalUrl)
            val reason = when (fetched.httpStatus) {
                0 -> "Site timed out or closed direct connection"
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
                    val canRetryWithWebView = context != null &&
                        !blockedReason.contains("sign-in", ignoreCase = true) &&
                        !isBareHomepageUrl(fetched.finalUrl)
                    if (canRetryWithWebView) {
                        tryCaptureViaOffscreenWebView(context, resourceUrl, fetched.finalUrl, destDir, safeStem, capturedAtIso)?.let {
                            return@withContext it
                        }
                    }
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
                val cleanedDisplayText = cleanSourceBoilerplateLines(combinedText).joinToString("\n").ifBlank { combinedText }
                val htmlArchive = buildReadableHtmlArchive(
                    title = title,
                    originalUrl = fetched.finalUrl,
                    capturedAtIso = capturedAtIso,
                    structuredLines = structured.summaryLines,
                    bodyText = cleanedDisplayText.take(40_000),
                    captureStatus = "Archived offline copy from original web record",
                    imageUrl = images.firstOrNull(),
                )
                val out = File(destDir, "$safeStem.html")
                out.writeText(htmlArchive, Charsets.UTF_8)
                ArchivedWebResource(
                    originalUrl = resourceUrl,
                    finalUrl = fetched.finalUrl,
                    title = title,
                    mimeType = "text/html",
                    localFile = out,
                    extractedText = cleanedDisplayText.take(18_000),
                    candidateImageUrls = images,
                )
            }
        }
    }

    /**
     * Renders JavaScript-hydrated genealogy records (such as modern funeral home obituaries or school
     * archive pages) in an offscreen Android WebView when plain HTTP returns an empty JS shell.
     * Respects sign-in walls and bot blocks via [isUnusableWebCapture] and always destroys the WebView.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun tryCaptureViaOffscreenWebView(
        context: Context,
        originalUrl: String,
        targetUrl: String,
        destDir: File,
        safeStem: String,
        capturedAtIso: String,
    ): ArchivedWebResource? {
        data class WebViewSnapshot(
            val finalUrl: String,
            val title: String,
            val bodyText: String,
            val ogDesc: String,
            val images: List<String>,
        )

        val snapshot: WebViewSnapshot = withTimeoutOrNull(14_000L) {
            withContext(Dispatchers.Main.immediate) {
                var webView: WebView? = null
                try {
                    val pageFinished = CompletableDeferred<Unit>()
                    val wv = WebView(context.applicationContext).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.loadsImagesAutomatically = false
                        settings.blockNetworkImage = true
                        settings.cacheMode = WebSettings.LOAD_NO_CACHE
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView?, url: String?) {
                                if (!url.isNullOrBlank() && url != "about:blank" && !pageFinished.isCompleted) {
                                    pageFinished.complete(Unit)
                                }
                            }
                        }
                    }
                    webView = wv
                    wv.loadUrl(targetUrl)
                    withTimeoutOrNull(9_000L) { pageFinished.await() } ?: return@withContext null
                    // Give SPA frameworks a brief window to hydrate obituary/record content
                    delay(1_800L)

                    val jsResult = CompletableDeferred<String?>()
                    val extractJs = """
                        (function() {
                          try {
                            var ogTitle = (document.querySelector('meta[property="og:title"],meta[name="twitter:title"]') || {}).content || '';
                            var ogDesc = (document.querySelector('meta[property="og:description"],meta[name="description"]') || {}).content || '';
                            var ogImg = (document.querySelector('meta[property="og:image"],meta[name="twitter:image"]') || {}).content || '';
                            var imgs = [];
                            if (ogImg && ogImg.indexOf('https://') === 0) imgs.push(ogImg);
                            var nodes = document.querySelectorAll('img[src]');
                            for (var i = 0; i < Math.min(nodes.length, 20); i++) {
                              var src = nodes[i].src || '';
                              if (src.indexOf('https://') === 0) imgs.push(src);
                            }
                            var clone = document.body ? document.body.cloneNode(true) : null;
                            if (clone) {
                              var removeSel = 'script,style,noscript,nav,footer,header,aside,form,button,svg,iframe';
                              clone.querySelectorAll(removeSel).forEach(function(n) { n.remove(); });
                            }
                            var text = clone ? (clone.innerText || clone.textContent || '') : '';
                            return JSON.stringify({
                              url: window.location.href || '',
                              title: ogTitle || document.title || '',
                              ogDesc: ogDesc,
                              text: text.slice(0, 45000),
                              images: imgs.slice(0, 6)
                            });
                          } catch (e) {
                            return '';
                          }
                        })();
                    """.trimIndent()
                    wv.evaluateJavascript(extractJs) { raw ->
                        if (!jsResult.isCompleted) jsResult.complete(raw)
                    }
                    val rawJs = withTimeoutOrNull(3_000L) { jsResult.await() } ?: return@withContext null
                    val decoded = runCatching {
                        if (rawJs.startsWith("\"")) JSONObject("{\"v\":$rawJs}").optString("v") else rawJs
                    }.getOrNull().orEmpty()
                    val obj = runCatching { JSONObject(decoded) }.getOrNull() ?: return@withContext null
                    val imgs = mutableListOf<String>()
                    obj.optJSONArray("images")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val u = arr.optString(i).trim()
                            val lower = u.lowercase(Locale.ROOT)
                            if (u.startsWith("https://") &&
                                listOf("logo", "icon", "favicon", "sprite", "placeholder", "pixel", "ad-", ".svg").none { lower.contains(it) }
                            ) {
                                imgs.add(u)
                            }
                        }
                    }
                    WebViewSnapshot(
                        finalUrl = obj.optString("url").takeIf { it.startsWith("http") } ?: targetUrl,
                        title = obj.optString("title").trim(),
                        bodyText = obj.optString("text").trim(),
                        ogDesc = obj.optString("ogDesc").trim(),
                        images = imgs.distinct().take(4),
                    )
                } catch (_: Throwable) {
                    null
                } finally {
                    runCatching {
                        webView?.stopLoading()
                        webView?.loadUrl("about:blank")
                        webView?.destroy()
                    }
                }
            }
        } ?: return null

        if (isBareHomepageUrl(snapshot.finalUrl) || isUnresolvedProxyUrl(snapshot.finalUrl)) return null
        val combinedText = buildString {
            if (snapshot.ogDesc.isNotBlank() && !snapshot.bodyText.contains(snapshot.ogDesc.take(40), ignoreCase = true)) {
                appendLine(snapshot.ogDesc)
                appendLine()
            }
            append(snapshot.bodyText)
        }.trim()
        if (isUnusableWebCapture(snapshot.title, combinedText, snapshot.finalUrl) != null) return null

        val title = deriveFriendlySourceTitle(snapshot.title, snapshot.finalUrl)
        val cleanedDisplayText = cleanSourceBoilerplateLines(combinedText).joinToString("\n").ifBlank { combinedText }
        val htmlArchive = buildReadableHtmlArchive(
            title = title,
            originalUrl = snapshot.finalUrl,
            capturedAtIso = capturedAtIso,
            structuredLines = emptyList(),
            bodyText = cleanedDisplayText.take(40_000),
            captureStatus = "Archived offline copy from rendered web record",
            imageUrl = snapshot.images.firstOrNull(),
        )
        destDir.mkdirs()
        val out = File(destDir, "$safeStem.html")
        out.writeText(htmlArchive, Charsets.UTF_8)
        return ArchivedWebResource(
            originalUrl = originalUrl,
            finalUrl = snapshot.finalUrl,
            title = title,
            mimeType = "text/html",
            localFile = out,
            extractedText = cleanedDisplayText.take(18_000),
            candidateImageUrls = snapshot.images,
        )
    }

    /** Returns true when an archived HTML file contains a real offline copy rather than a link-only placeholder. */
    internal fun isRichOfflineArchiveFile(file: File): Boolean {
        if (!file.isFile) return false
        if (!file.extension.equals("html", ignoreCase = true) && !file.extension.equals("htm", ignoreCase = true)) {
            return file.length() > 0L
        }
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        return text.isNotBlank() && !text.contains("Web reference only", ignoreCase = true)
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
                val out = File(destDir, "$safeStem.html")
                val bodyLines = parsedPerson.body.lines()
                val keyFactLines = bodyLines.takeWhile { it.isNotBlank() }
                val bioText = bodyLines.dropWhile { it.isNotBlank() }.joinToString("\n").trim()
                val htmlArchive = buildReadableHtmlArchive(
                    title = parsedPerson.title,
                    originalUrl = canonicalUrl,
                    capturedAtIso = capturedAtIso,
                    structuredLines = keyFactLines,
                    bodyText = bioText.ifBlank { parsedPerson.body }.take(40_000),
                    captureStatus = "Archived offline copy from WikiTree public API",
                    imageUrl = parsedPerson.imageUrls.firstOrNull(),
                )
                out.writeText(htmlArchive, Charsets.UTF_8)
                return ArchivedWebResource(
                    originalUrl = originalUrl,
                    finalUrl = canonicalUrl,
                    title = parsedPerson.title,
                    mimeType = "text/html",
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
                val out = File(destDir, "$safeStem.html")
                val htmlArchive = buildReadableHtmlArchive(
                    title = parsedWiki.title,
                    originalUrl = canonicalUrl,
                    capturedAtIso = capturedAtIso,
                    structuredLines = emptyList(),
                    bodyText = parsedWiki.body.take(40_000),
                    captureStatus = "Archived offline copy from Wikipedia",
                    imageUrl = parsedWiki.imageUrls.firstOrNull(),
                )
                out.writeText(htmlArchive, Charsets.UTF_8)
                return ArchivedWebResource(
                    originalUrl = originalUrl,
                    finalUrl = canonicalUrl,
                    title = parsedWiki.title,
                    mimeType = "text/html",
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

    private val SOURCE_BOILERPLATE_EXACT = setOf(
        "skip to main content",
        "register",
        "sign in",
        "log in",
        "remove ads",
        "add photos",
        "request photo",
        "show map",
        "share",
        "save to",
        "suggest",
        "toggle dropdown",
        "suggest edits",
        "report duplicate",
        "read more",
        "loading...",
        "find a grave",
        "flower delivery",
        "plant memorial tree",
        "gravestone cleaning",
        "sponsor this memorial",
        "records on ancestry",
        "by ancestry®",
        "source hide citation",
        "view source",
        "reclaim management dismiss",
        "yes, fulfill request",
        "no, this is not a grave photo",
        "memorial",
    )

    private val SOURCE_BOILERPLATE_SUBSTRINGS = listOf(
        "unlock ad-free browsing",
        "memorial updated successfully",
        "yeah, no more ads!",
        "your suggestions have been submitted",
        "your edit to family members involves a famous memorial",
        "memorial transferred successfully",
        "your edit did not contain any changes",
        "your suggested merge has been submitted",
        "managed by find a grave",
        "previous manager",
        "would you like to reclaim management",
        "you are now the manager of this memorial",
        "thanks for helping with find a grave",
        "you may request to transfer up to",
        "you are nearing the transfer limit",
        "photo request sent successfully",
        "photo request successfully deleted",
        "failed to delete photo request",
        "memorial transfer successful",
        "as manager of this memorial you can add or update",
        "the photo request has been fulfilled or deleted",
        "photo requests are not allowed for this cemetery",
        "sponsor this memorial with an exclusive premium layout",
        "fulfill photo request for",
        "photo request fulfilled",
        "an email has been sent to the person who requested",
        "there is an open photo request for this memorial",
        "are you adding a grave photo that will fulfill",
        "a photo has been added for this memorial and is waiting",
        "drag images here or select from",
        "tribute notifications",
        "stay up-to-date on",
        "= 1200\">",
    )

    /** Strips website navigation, ad prompts, and interactive form clutter from captured source text. */
    internal fun cleanSourceBoilerplateLines(rawText: String): List<String> {
        val out = mutableListOf<String>()
        var lastLower = ""
        for (rawLine in rawText.lines()) {
            val line = rawLine.replace(Regex("[ \\t]+"), " ").trim()
            if (line.isBlank()) {
                if (out.isNotEmpty() && out.last().isNotEmpty()) out.add("")
                continue
            }
            val lower = line.lowercase(Locale.ROOT)
            if (lower in SOURCE_BOILERPLATE_EXACT) continue
            if (SOURCE_BOILERPLATE_SUBSTRINGS.any { lower.contains(it) }) continue
            if (lower == lastLower && line.length < 140) continue
            out.add(line)
            lastLower = lower
        }
        while (out.isNotEmpty() && out.last().isEmpty()) out.removeAt(out.lastIndex)
        return out
    }

    private fun escapeHtml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    /**
     * Generates a self-contained, styled Reader-Mode HTML5 document that renders cleanly inside
     * DraftingRoom5, Google Drive, and any mobile or desktop browser with zero external dependencies.
     */
    internal fun buildReadableHtmlArchive(
        title: String,
        originalUrl: String,
        capturedAtIso: String,
        structuredLines: List<String>,
        bodyText: String,
        captureStatus: String? = null,
        imageUrl: String? = null,
    ): String {
        val safeTitle = escapeHtml(title.ifBlank { "Archived Source" })
        val safeUrl = escapeHtml(originalUrl)
        val prettyDate = capturedAtIso.substringBefore('T').ifBlank { capturedAtIso }

        val factRows = structuredLines
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(18)

        val cleanedLines = cleanSourceBoilerplateLines(bodyText)
        val sectionHeadings = setOf(
            "birth", "death", "burial", "gravesite details", "family members",
            "parents", "spouse", "spouses", "siblings", "children", "bio", "biography",
            "sources", "citation", "linked people", "citation notes", "recorded summary",
        )

        val bodyHtml = buildString {
            val paragraphBuf = mutableListOf<String>()
            fun flushParagraph() {
                if (paragraphBuf.isEmpty()) return
                val joined = paragraphBuf.joinToString(" ").trim()
                if (joined.isNotBlank()) {
                    appendLine("      <p>${escapeHtml(joined)}</p>")
                }
                paragraphBuf.clear()
            }
            for (line in cleanedLines) {
                if (line.isBlank()) {
                    flushParagraph()
                    continue
                }
                val lower = line.lowercase(Locale.ROOT)
                when {
                    lower in sectionHeadings -> {
                        flushParagraph()
                        appendLine("      <h2>${escapeHtml(line)}</h2>")
                    }
                    line.startsWith("- ") || line.startsWith("• ") -> {
                        flushParagraph()
                        appendLine("      <div class=\"bullet\">${escapeHtml(line.removePrefix("- ").removePrefix("• ").trim())}</div>")
                    }
                    line.length <= 72 && (Regex("""\b\d{4}\s*[–-]\s*\d{4}\b""").containsMatchIn(line) || line.contains(':')) -> {
                        flushParagraph()
                        appendLine("      <div class=\"fact-line\">${escapeHtml(line)}</div>")
                    }
                    else -> {
                        if (paragraphBuf.size >= 3 || paragraphBuf.sumOf { it.length } > 360) {
                            flushParagraph()
                        }
                        paragraphBuf.add(line)
                    }
                }
            }
            flushParagraph()
        }

        return buildString {
            appendLine("<!DOCTYPE html>")
            appendLine("<html lang=\"en\">")
            appendLine("<head>")
            appendLine("  <meta charset=\"utf-8\">")
            appendLine("  <meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
            appendLine("  <title>$safeTitle</title>")
            appendLine("  <style>")
            appendLine("    :root { --bg:#faf7f0; --card:#ffffff; --ink:#1f1c18; --muted:#6b6358; --accent:#8b5e34; --border:#e6dfd3; --fact:#f4efe6; }")
            appendLine("    @media (prefers-color-scheme: dark) { :root { --bg:#121316; --card:#1b1d22; --ink:#f2ede4; --muted:#a59e92; --accent:#d8b26e; --border:#2d3038; --fact:#22252c; } }")
            appendLine("    * { box-sizing:border-box; }")
            appendLine("    body { margin:0; padding:18px 14px 36px; background:var(--bg); color:var(--ink); font-family:Georgia,'Times New Roman',serif; line-height:1.65; }")
            appendLine("    .sheet { max-width:740px; margin:0 auto; background:var(--card); border:1px solid var(--border); border-radius:14px; padding:22px 22px 28px; box-shadow:0 4px 18px rgba(0,0,0,0.06); }")
            appendLine("    .eyebrow { font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif; font-size:11px; letter-spacing:1.2px; text-transform:uppercase; color:var(--accent); font-weight:700; margin-bottom:6px; }")
            appendLine("    h1 { margin:0 0 10px; font-size:24px; line-height:1.25; font-weight:700; }")
            appendLine("    .meta { font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif; font-size:12.5px; color:var(--muted); display:flex; flex-wrap:wrap; gap:8px 14px; padding-bottom:14px; border-bottom:1px solid var(--border); margin-bottom:16px; }")
            appendLine("    .meta a { color:var(--accent); text-decoration:none; word-break:break-all; }")
            appendLine("    .meta a:hover { text-decoration:underline; }")
            appendLine("    .status { font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif; font-size:12px; background:var(--fact); border-left:3px solid var(--accent); padding:8px 12px; border-radius:6px; color:var(--muted); margin-bottom:16px; }")
            appendLine("    .facts { background:var(--fact); border:1px solid var(--border); border-radius:10px; padding:12px 14px; margin-bottom:18px; font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif; font-size:13.5px; }")
            appendLine("    .facts-title { font-size:11px; letter-spacing:1px; text-transform:uppercase; color:var(--accent); font-weight:700; margin-bottom:8px; }")
            appendLine("    .facts ul { margin:0; padding-left:18px; }")
            appendLine("    .facts li { margin:4px 0; }")
            appendLine("    h2 { font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif; font-size:13px; letter-spacing:0.8px; text-transform:uppercase; color:var(--accent); margin:20px 0 6px; padding-top:10px; border-top:1px solid var(--border); }")
            appendLine("    p { margin:0 0 12px; font-size:15.5px; }")
            appendLine("    .fact-line { font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif; font-size:14px; margin:3px 0; }")
            appendLine("    .bullet { padding-left:14px; position:relative; margin:4px 0; font-size:15px; }")
            appendLine("    .bullet:before { content:'•'; position:absolute; left:0; color:var(--accent); }")
            appendLine("    .footer { margin-top:24px; padding-top:12px; border-top:1px solid var(--border); font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif; font-size:11.5px; color:var(--muted); }")
            appendLine("  </style>")
            appendLine("</head>")
            appendLine("<body>")
            appendLine("  <article class=\"sheet\">")
            appendLine("    <div class=\"eyebrow\">Archived Genealogical Source</div>")
            appendLine("    <h1>$safeTitle</h1>")
            appendLine("    <div class=\"meta\">")
            if (prettyDate.isNotBlank()) appendLine("      <span>Captured: ${escapeHtml(prettyDate)}</span>")
            if (originalUrl.startsWith("http")) {
                appendLine("      <span>Original: <a href=\"$safeUrl\" target=\"_blank\" rel=\"noopener\">$safeUrl</a></span>")
            }
            if (!imageUrl.isNullOrBlank() && imageUrl.startsWith("https://")) {
                appendLine("      <span>Image: <a href=\"${escapeHtml(imageUrl)}\" target=\"_blank\" rel=\"noopener\">View original photo</a></span>")
            }
            appendLine("    </div>")
            if (!captureStatus.isNullOrBlank()) {
                appendLine("    <div class=\"status\">${escapeHtml(captureStatus)}</div>")
            }
            if (factRows.isNotEmpty()) {
                appendLine("    <section class=\"facts\">")
                appendLine("      <div class=\"facts-title\">Extracted Key Facts</div>")
                appendLine("      <ul>")
                factRows.forEach { row -> appendLine("        <li>${escapeHtml(row)}</li>") }
                appendLine("      </ul>")
                appendLine("    </section>")
            }
            appendLine("    <section class=\"content\">")
            append(bodyHtml)
            appendLine("    </section>")
            appendLine("    <footer class=\"footer\">Saved offline by DraftingRoom5 Genealogy Archive.</footer>")
            appendLine("  </article>")
            appendLine("</body>")
            appendLine("</html>")
        }
    }

    /** Writes a permanent offline Reader-Mode HTML record when a remote site blocks direct download. */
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
        val out = File(destDir, "$safeStem.html")
        val resolvedTitle = deriveFriendlySourceTitle(title, originalUrl)
        val html = buildReadableHtmlArchive(
            title = resolvedTitle,
            originalUrl = originalUrl,
            capturedAtIso = java.time.Instant.now().toString(),
            structuredLines = emptyList(),
            bodyText = summaryText.trim(),
            captureStatus = captureStatus ?: "Web reference only — open original URL in browser to verify",
        )
        out.writeText(html, Charsets.UTF_8)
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
            "attention required",
            "pardon our interruption",
            "robot or human?",
            "access to this page has been denied",
            "error",
            "403 forbidden",
            "404 not found",
            "page not found",
        ) || clean.startsWith("pardon our interruption") ||
            clean.startsWith("access to this page has been denied") ||
            clean.startsWith("attention required")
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

        val unconditionalBotBlockers = listOf(
            "pardon our interruption",
            "super-human speed",
            "ghostery or noscript",
            "access to this page has been denied",
            "checking your browser before accessing",
            "verify you are human",
            "attention required! | cloudflare",
            "enable javascript and cookies to continue",
            "unusual traffic from your computer",
        )
        if (unconditionalBotBlockers.any { combined.contains(it) }) {
            return "Site blocked automated download"
        }

        val botAndErrorBlockers = listOf(
            "just a moment...",
            "access denied",
            "request blocked",
            "403 forbidden",
            "404 not found",
            "the page you requested could not be found",
            "temporarily unavailable",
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

    /** Returns true when a URL points only to a domain root/homepage (no record path and no query params). */
    internal fun isBareHomepageUrl(url: String): Boolean {
        val parsed = runCatching { URL(url.trim()) }.getOrNull() ?: return true
        val path = parsed.path.orEmpty().trim()
        val query = parsed.query.orEmpty().trim()
        if (query.isNotBlank()) return false
        val normalizedPath = path.trim('/')
        return normalizedPath.isEmpty() ||
            normalizedPath.equals("index.html", ignoreCase = true) ||
            normalizedPath.equals("index.htm", ignoreCase = true) ||
            normalizedPath.equals("index.php", ignoreCase = true) ||
            normalizedPath.equals("home", ignoreCase = true) ||
            normalizedPath.equals("en", ignoreCase = true)
    }

    /** Returns true when a URL is an unresolved Google Search grounding redirect proxy rather than a real canonical site. */
    internal fun isUnresolvedProxyUrl(url: String): Boolean =
        url.contains("vertexaisearch.cloud.google.com", ignoreCase = true)

    /** Inspects an existing saved .html or .txt source file and returns a reason string if it is a broken boilerplate capture. */
    internal fun inspectArchivedTextFileForBrokenCapture(fileText: String): String? {
        if (fileText.isBlank()) return "Empty archive file"
        val trimmed = fileText.trimStart()
        if (trimmed.startsWith("<!DOCTYPE html", ignoreCase = true) || trimmed.startsWith("<html", ignoreCase = true)) {
            val title = extractHtmlTitle(fileText)
            val body = extractCleanHtmlText(fileText)
            val lower = "$title\n$body".lowercase(Locale.ROOT)
            if (lower.contains("browser is not fully supported") ||
                lower.contains("pardon our interruption") ||
                lower.contains("super-human speed")
            ) {
                return "Broken boilerplate HTML archive"
            }
            return if (body.length < 40) "Empty HTML archive" else null
        }
        val separatorIdx = fileText.indexOf("----------------------------------------")
        val header = if (separatorIdx >= 0) fileText.substring(0, separatorIdx) else ""
        val body = if (separatorIdx >= 0) fileText.substring(separatorIdx + 40).trim() else fileText.trim()
        // Already a cleanly written fallback summary (unless broken boilerplate leaked into it)
        val hasCaptureStatus = header.contains("CAPTURE_STATUS:", ignoreCase = true)
        val title = header.lines().firstOrNull { it.startsWith("TITLE:", ignoreCase = true) }
            ?.substringAfter(':')?.trim().orEmpty()
        val url = header.lines().firstOrNull { it.startsWith("URL:", ignoreCase = true) }
            ?.substringAfter(':')?.trim().orEmpty()
        val reason = isUnusableWebCapture(title, body, url)
        if (hasCaptureStatus && reason == null) return null
        val lowerBody = "$title\n$body".lowercase(Locale.ROOT)
        if (hasCaptureStatus &&
            !lowerBody.contains("browser is not fully supported") &&
            !lowerBody.contains("enable javascript") &&
            !lowerBody.contains("pardon our interruption") &&
            !lowerBody.contains("super-human speed") &&
            body.length >= 50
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
     * Returns true ONLY if candidateUrl is a specific record URL (not a bare homepage or unresolved proxy)
     * that was genuinely returned by an open archive API or Google Search grounding
     * (matching either normalized URL or canonical record ID such as Find A Grave memorial # / FamilySearch PID).
     * Prevents LLM-hallucinated memorial numbers or profile IDs from ever being blindly linked.
     */
    internal fun isUrlBackedByVerifiedSources(candidateUrl: String, verifiedUrls: Collection<String>): Boolean {
        val cleanCandidate = candidateUrl.trim()
        if (!cleanCandidate.startsWith("http")) return false
        if (isBareHomepageUrl(cleanCandidate) || isUnresolvedProxyUrl(cleanCandidate)) return false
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
     * rather than a 404 dead page, bare homepage, or a different person's memorial/profile caused by a hallucinated ID.
     */
    internal fun doesArchivedResourceMatchPerson(
        archived: ArchivedWebResource,
        person: GenealogyPerson,
        familySurnames: Set<String> = emptySet(),
    ): Boolean {
        if (isBareHomepageUrl(archived.finalUrl) || isUnresolvedProxyUrl(archived.finalUrl)) {
            return false
        }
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

    internal data class ClaimVerificationResult(
        val cleanedChanges: JSONObject,
        val verifiedCount: Int,
        val strippedClaims: List<String>,
        val verifiedQuote: String,
    )

    private val PLACE_STOP_WORDS = setOf(
        "county", "township", "parish", "city", "town", "village", "cemetery", "memorial",
        "hospital", "church", "baptist", "methodist", "united", "states", "usa", "america",
        "north", "south", "east", "west", "new", "old", "saint", "fort", "mount", "lake",
    )

    internal fun normalizeSexCode(raw: String): String? = when (raw.trim().uppercase(Locale.ROOT)) {
        "M", "MALE" -> "M"
        "F", "FEMALE" -> "F"
        else -> null
    }

    /**
     * Deterministically cross-checks every proposed external fact (dates, places, sex, discrete events,
     * added parents/relatives) against the ACTUAL downloaded source text so AI can never hallucinate
     * dates, cemeteries, census entries, or parents that do not appear in the downloaded record.
     */
    internal fun verifyProposalClaimsAgainstSourceText(
        changes: JSONObject,
        sourceText: String,
        sourceTitle: String = "",
        subjectGivenName: String = "",
    ): ClaimVerificationResult {
        val haystackRaw = "$sourceTitle\n$sourceText"
        val haystackLower = haystackRaw.lowercase(Locale.ROOT)
        val cleaned = JSONObject(changes.toString())
        val stripped = mutableListOf<String>()
        var verifiedCount = 0

        fun extractYears(value: String): List<String> =
            Regex("""\b(1\d{3}|20[0-2]\d)\b""").findAll(value).map { it.groupValues[1] }.distinct().toList()

        fun isDateSupported(dateVal: String): Boolean {
            val years = extractYears(dateVal)
            if (years.isEmpty()) return false
            return years.all { year -> Regex("""(?<!\d)$year(?!\d)""").containsMatchIn(haystackLower) }
        }

        fun isPlaceSupported(placeVal: String): Boolean {
            val tokens = placeVal.split(Regex("[^A-Za-z]+"))
                .map { it.lowercase(Locale.ROOT) }
                .filter { it.length >= 4 && it !in PLACE_STOP_WORDS }
                .distinct()
            if (tokens.isEmpty()) return true
            return tokens.any { tok -> haystackLower.contains(tok) }
        }

        fun isRelativeNameSupported(given: String, surname: String, fallbackFullName: String = ""): Boolean {
            val gTokens = given.split(Regex("[^A-Za-z]+"))
                .map { it.lowercase(Locale.ROOT) }
                .filter { it.length >= 3 }
            val sToken = surname.trim().lowercase(Locale.ROOT).takeIf { it.length >= 3 }
            if (gTokens.isEmpty() && sToken == null) {
                val fTokens = fallbackFullName.split(Regex("[^A-Za-z]+"))
                    .map { it.lowercase(Locale.ROOT) }
                    .filter { it.length >= 3 }
                return fTokens.isNotEmpty() && fTokens.all { haystackLower.contains(it) }
            }
            val surnameOk = sToken == null || haystackLower.contains(sToken)
            val givenOk = gTokens.isEmpty() || gTokens.any { haystackLower.contains(it) }
            return surnameOk && givenOk
        }

        fun isSexSupported(sexCode: String): Boolean {
            val givenToken = subjectGivenName.trim().substringBefore(' ').lowercase(Locale.ROOT).takeIf { it.length >= 3 }
            return when (sexCode) {
                "M" -> Regex("""\b(male|man|boy|boys|son|husband|father|brother|uncle|grandfather|grandson|mr\.?|he|his|him|nephew|widower|groom)\b""")
                    .containsMatchIn(haystackLower) ||
                    (givenToken != null && Regex("""\(\s*${Regex.escape(givenToken)}\b""").containsMatchIn(haystackLower))
                "F" -> Regex("""\b(female|woman|girl|girls|daughter|wife|mother|sister|aunt|grandmother|granddaughter|mrs\.?|ms\.?|miss|she|her|hers|niece|widow|bride|maiden|nee|née)\b""")
                    .containsMatchIn(haystackLower)
                else -> false
            }
        }

        // 0. Check sex correction if proposed
        val rawSex = cleaned.optString("sex").trim()
        if (rawSex.isNotBlank()) {
            val normSex = normalizeSexCode(rawSex)
            if (normSex != null && isSexSupported(normSex)) {
                cleaned.put("sex", normSex)
                verifiedCount++
            } else {
                cleaned.remove("sex")
                stripped.add("sex '$rawSex' not confirmed in source")
            }
        }

        // 1. Check vital dates
        listOf("birthDate", "deathDate", "burialDate", "marriageDate").forEach { key ->
            val v = cleaned.optString(key).trim()
            if (v.isNotBlank()) {
                if (isDateSupported(v)) {
                    verifiedCount++
                } else {
                    cleaned.remove(key)
                    stripped.add("$key '$v' not found in source")
                }
            }
        }

        // 2. Check vital places
        listOf("birthPlace", "deathPlace", "burialPlace", "marriagePlace").forEach { key ->
            val v = cleaned.optString(key).trim()
            if (v.isNotBlank()) {
                if (isPlaceSupported(v)) {
                    verifiedCount++
                } else {
                    cleaned.remove(key)
                    stripped.add("$key '$v' not found in source")
                }
            }
        }

        // 3. Check discrete events (must match event year when present, or place/description tokens)
        cleaned.optJSONArray("events")?.let { evArr ->
            val keptEvents = JSONArray()
            for (i in 0 until evArr.length()) {
                val ev = evArr.optJSONObject(i) ?: continue
                val dateRaw = ev.optString("dateRaw").trim()
                val place = ev.optString("place").trim()
                val desc = ev.optString("description").trim()
                val label = ev.optString("label").trim()
                val years = extractYears(dateRaw)
                val yearOk = years.isEmpty() || years.all { y -> Regex("""(?<!\d)$y(?!\d)""").containsMatchIn(haystackLower) }
                val placeOk = place.isBlank() || isPlaceSupported(place)
                val descTokens = desc.split(Regex("[^A-Za-z0-9]+")).map { it.lowercase(Locale.ROOT) }
                    .filter { it.length >= 5 && it !in PLACE_STOP_WORDS }.distinct()
                val hasDirectEvidence = (years.isNotEmpty() && yearOk) ||
                    (place.isNotBlank() && placeOk) ||
                    descTokens.any { haystackLower.contains(it) }
                if (yearOk && placeOk && hasDirectEvidence) {
                    keptEvents.put(ev)
                    verifiedCount++
                } else {
                    stripped.add("Event '$label $dateRaw' not confirmed in source")
                }
            }
            if (keptEvents.length() > 0) cleaned.put("events", keptEvents) else cleaned.remove("events")
        }

        // 4. Check connectionFixes (all ADD_*/LINK_* relative additions MUST appear in the downloaded source)
        cleaned.optJSONArray("connectionFixes")?.let { fixArr ->
            val keptFixes = JSONArray()
            for (i in 0 until fixArr.length()) {
                val fix = fixArr.optJSONObject(i) ?: continue
                val action = fix.optString("action").trim().uppercase(Locale.ROOT)
                if (action.startsWith("UNLINK_")) {
                    keptFixes.put(fix)
                    verifiedCount++
                    continue
                }
                val given = fix.optString("givenName").trim()
                val surname = fix.optString("surname").trim()
                val relName = fix.optString("relatedPersonName").trim()
                val bDate = fix.optString("birthDate").trim()
                val dDate = fix.optString("deathDate").trim()
                val nameOk = isRelativeNameSupported(given, surname, relName)
                if (!nameOk) {
                    stripped.add("$action '${listOf(given, surname).filter { it.isNotBlank() }.joinToString(" ").ifBlank { relName }}' not found in source")
                    continue
                }
                val sanitizedFix = JSONObject(fix.toString())
                if (bDate.isNotBlank() && !isDateSupported(bDate)) sanitizedFix.remove("birthDate")
                if (dDate.isNotBlank() && !isDateSupported(dDate)) sanitizedFix.remove("deathDate")
                keptFixes.put(sanitizedFix)
                verifiedCount++
            }
            if (keptFixes.length() > 0) cleaned.put("connectionFixes", keptFixes) else cleaned.remove("connectionFixes")
        }

        // 5. Check newRelative from source mining
        cleaned.optJSONObject("newRelative")?.let { nr ->
            val given = nr.optString("givenName").trim()
            val surname = nr.optString("surname").trim()
            if (!isRelativeNameSupported(given, surname)) {
                cleaned.remove("newRelative")
                stripped.add("New relative '$given $surname' not found in source")
            } else {
                val bDate = nr.optString("birthDate").trim()
                val dDate = nr.optString("deathDate").trim()
                if (bDate.isNotBlank() && !isDateSupported(bDate)) nr.remove("birthDate")
                if (dDate.isNotBlank() && !isDateSupported(dDate)) nr.remove("deathDate")
                verifiedCount++
            }
        }

        // 6. Check relatedPersonFixes (new external dates/places must appear in source; internal date clears stay intact)
        cleaned.optJSONArray("relatedPersonFixes")?.let { relArr ->
            val keptRel = JSONArray()
            for (i in 0 until relArr.length()) {
                val rf = relArr.optJSONObject(i) ?: continue
                val copy = JSONObject(rf.toString())
                listOf("birthDate", "deathDate").forEach { key ->
                    val v = copy.optString(key).trim()
                    if (v.isNotBlank() && !isDateSupported(v)) {
                        copy.remove(key)
                        stripped.add("Relative $key '$v' not found in source")
                    }
                }
                listOf("birthPlace", "deathPlace").forEach { key ->
                    val v = copy.optString(key).trim()
                    if (v.isNotBlank() && !isPlaceSupported(v)) {
                        copy.remove(key)
                        stripped.add("Relative $key '$v' not found in source")
                    }
                }
                val hasAction = copy.optBoolean("clearBirthDate", false) ||
                    copy.optBoolean("clearBirthPlace", false) ||
                    copy.optBoolean("clearDeathDate", false) ||
                    copy.optString("birthDate").isNotBlank() ||
                    copy.optString("birthPlace").isNotBlank() ||
                    copy.optString("deathDate").isNotBlank() ||
                    copy.optString("deathPlace").isNotBlank()
                if (hasAction) {
                    keptRel.put(copy)
                    verifiedCount++
                }
            }
            if (keptRel.length() > 0) cleaned.put("relatedPersonFixes", keptRel) else cleaned.remove("relatedPersonFixes")
        }

        // Extract a compact, readable verified quote from the actual downloaded text for user inspection
        val quoteLines = sourceText.lines()
            .map { it.trim() }
            .filter { line ->
                line.length in 24..220 &&
                    !line.startsWith("Skip to", ignoreCase = true) &&
                    !line.startsWith("Register", ignoreCase = true) &&
                    !line.startsWith("Sign In", ignoreCase = true) &&
                    !line.contains("Remove Ads", ignoreCase = true) &&
                    !line.contains("Sponsor this", ignoreCase = true) &&
                    (Regex("""\b(1\d{3}|20[0-2]\d)\b""").containsMatchIn(line) ||
                        line.contains("born", ignoreCase = true) ||
                        line.contains("died", ignoreCase = true) ||
                        line.contains("burial", ignoreCase = true) ||
                        line.contains("cemetery", ignoreCase = true) ||
                        line.contains("son of", ignoreCase = true) ||
                        line.contains("daughter of", ignoreCase = true))
            }
            .take(3)
        val verifiedQuote = quoteLines.joinToString(" · ").take(320)

        return ClaimVerificationResult(
            cleanedChanges = cleaned,
            verifiedCount = verifiedCount,
            strippedClaims = stripped,
            verifiedQuote = verifiedQuote,
        )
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

    internal fun isLikelyNonPortraitImageUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        return listOf(
            "logo", "icon", "favicon", "sprite", "avatar-default", "placeholder", "pixel",
            "tracking", "ad-", "doubleclick", ".svg", "building", "exterior", "facility",
            "funeral-home", "funeralhome", "location", "banner", "header", "og-default",
            "default-obit", "default_obit", "share-image", "social-share", "storefront",
        ).any { lower.contains(it) }
    }

    internal fun extractCandidateImages(html: String, baseUrl: String): List<String> {
        val preferred = LinkedHashSet<String>()
        val secondary = LinkedHashSet<String>()
        val base = runCatching { URL(baseUrl) }.getOrNull()
        fun accept(raw: String, isOgMeta: Boolean = false) {
            val cleaned = decodeHtmlEntities(raw.trim())
            if (cleaned.isBlank() || cleaned.startsWith("data:")) return
            val resolved = runCatching { if (base != null) URL(base, cleaned).toString() else cleaned }.getOrNull() ?: return
            if (!resolved.startsWith("https://")) return
            val lower = resolved.lowercase(Locale.ROOT)
            if (listOf("logo", "icon", "favicon", "sprite", "avatar-default", "placeholder", "pixel", "tracking", "ad-", "doubleclick", ".svg").any { lower.contains(it) }) {
                return
            }
            if (isLikelyNonPortraitImageUrl(resolved)) {
                secondary.add(resolved)
            } else if (isOgMeta) {
                secondary.add(resolved)
            } else {
                preferred.add(resolved)
            }
        }
        val imgRegex = Regex("""<img[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        imgRegex.findAll(html).take(30).forEach { match ->
            val src = match.groupValues[1]
            val lower = src.lowercase(Locale.ROOT)
            if (lower.contains(".jpg") || lower.contains(".jpeg") || lower.contains(".png") || lower.contains(".webp") || lower.contains("photo") || lower.contains("portrait") || lower.contains("obit") || lower.contains("grave") || lower.contains("tribute")) {
                accept(src, isOgMeta = false)
            }
        }
        val metaRegex = Regex(
            """<meta[^>]+(?:property|name)=["'](?:og:image|twitter:image|og:image:secure_url)["'][^>]+content=["']([^"']+)["']""",
            RegexOption.IGNORE_CASE,
        )
        metaRegex.findAll(html).forEach { accept(it.groupValues[1], isOgMeta = true) }
        val metaRevRegex = Regex(
            """<meta[^>]+content=["']([^"']+)["'][^>]+(?:property|name)=["'](?:og:image|twitter:image)["']""",
            RegexOption.IGNORE_CASE,
        )
        metaRevRegex.findAll(html).forEach { accept(it.groupValues[1], isOgMeta = true) }
        return (preferred + secondary).take(4)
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
        var lastResolvedUrl = startUrl
        repeat(2) { attempt ->
            try {
                var currentUrl = lastResolvedUrl
                repeat(8) {
                    val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 6_000
                        readTimeout = 8_000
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
                            lastResolvedUrl = currentUrl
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
                if (attempt == 0) runCatching { Thread.sleep(350L) }
            }
        }
        if (lastResolvedUrl != startUrl && !isUnresolvedProxyUrl(lastResolvedUrl)) {
            return FetchedPayload(lastResolvedUrl, "", ByteArray(0), 0)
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
