package dev.draftingroom5.genealogy

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val DEFAULT_RESEARCH_URL = "https://www.familysearch.org/search/"

private val RESEARCH_BOOKMARKS = listOf(
    "FamilySearch" to "https://www.familysearch.org/search/",
    "Ancestry" to "https://www.ancestry.com/search/",
    "Find A Grave" to "https://www.findagrave.com/",
    "Newspapers" to "https://www.newspapers.com/search/",
)

/**
 * Passive fetch/XHR interceptor injected on page finish so Ancestry/FamilySearch JSON payloads
 * loaded by the user's normal browsing are cached in-memory for structured clipping.
 */
private val PASSIVE_INTERCEPTOR_JS = """
(function() {
  if (window.__dr5Installed) return;
  window.__dr5Installed = true;
  window.__dr5ApiCache = [];
  function pushCache(url, text) {
    try {
      if (!text || text.length > 140000) return;
      var trimmed = text.trim();
      if (trimmed[0] !== '{' && trimmed[0] !== '[') return;
      window.__dr5ApiCache.push({ url: String(url || ''), ts: Date.now(), body: trimmed });
      if (window.__dr5ApiCache.length > 12) window.__dr5ApiCache.shift();
    } catch (e) {}
  }
  var origFetch = window.fetch;
  if (origFetch) {
    window.fetch = function() {
      var reqUrl = (arguments[0] && arguments[0].url) ? arguments[0].url : String(arguments[0] || '');
      return origFetch.apply(this, arguments).then(function(resp) {
        try {
          var ct = (resp.headers && resp.headers.get('content-type')) || '';
          if (ct.indexOf('json') >= 0) {
            resp.clone().text().then(function(t) { pushCache(reqUrl, t); }).catch(function(){});
          }
        } catch (e) {}
        return resp;
      });
    };
  }
  var origOpen = XMLHttpRequest.prototype.open;
  var origSend = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open = function(method, url) {
    this.__dr5Url = url;
    return origOpen.apply(this, arguments);
  };
  XMLHttpRequest.prototype.send = function() {
    this.addEventListener('load', function() {
      try {
        var ct = this.getResponseHeader('content-type') || '';
        if (ct.indexOf('json') >= 0 && typeof this.responseText === 'string') {
          pushCache(this.__dr5Url, this.responseText);
        }
      } catch (e) {}
    });
    return origSend.apply(this, arguments);
  };
})();
""".trimIndent()

/**
 * Extracts structured metadata (cached JSON + DOM fallback) and fetches the primary visible record/portrait
 * image inside the authenticated WebView context (credentials: 'include') before handing off to native Kotlin.
 */
private val CLIP_EXTRACT_JS = """
(function() {
  function meta(sel) {
    var el = document.querySelector(sel);
    return el ? (el.getAttribute('content') || el.textContent || '').trim() : '';
  }
  function textOf(sel) {
    var el = document.querySelector(sel);
    return el ? (el.innerText || el.textContent || '').trim() : '';
  }
  function findImageCandidate() {
    var og = meta('meta[property="og:image"]');
    var imgs = Array.prototype.slice.call(document.querySelectorAll('img'));
    var best = null;
    var bestArea = 0;
    for (var i = 0; i < imgs.length; i++) {
      var im = imgs[i];
      var src = im.currentSrc || im.src || '';
      if (!src || src.indexOf('data:') === 0 || src.indexOf('.svg') >= 0) continue;
      if (/logo|icon|sprite|avatar-placeholder/i.test(src)) continue;
      var w = im.naturalWidth || im.width || 0;
      var h = im.naturalHeight || im.height || 0;
      var area = w * h;
      if (w >= 140 && h >= 140 && area > bestArea) {
        bestArea = area;
        best = src;
      }
    }
    return best || (og && og.indexOf('http') === 0 ? og : '');
  }
  function extractPattern(text, re) {
    var m = text.match(re);
    return m && m[1] ? m[1].trim().replace(/\s+/g, ' ').slice(0, 100) : '';
  }
  var bodyText = (document.body && document.body.innerText) ? document.body.innerText.slice(0, 14000) : '';
  var title = textOf('h1') || meta('meta[property="og:title"]') || document.title || '';
  var citation = textOf('[data-testid*="citation"], .citation, #citation, [class*="Citation"]')
    || meta('meta[name="description"]')
    || (title + ' — ' + location.href);
  var birthDate = extractPattern(bodyText, /(?:Birth|Born)\s*(?:Date)?[:\s]+([A-Za-z0-9,.\s-]{4,40})/i);
  var birthPlace = extractPattern(bodyText, /(?:Birth\s*Place|Born\s+in)[:\s]+([^\n]{3,80})/i);
  var deathDate = extractPattern(bodyText, /(?:Death|Died)\s*(?:Date)?[:\s]+([A-Za-z0-9,.\s-]{4,40})/i);
  var deathPlace = extractPattern(bodyText, /(?:Death\s*Place|Died\s+in)[:\s]+([^\n]{3,80})/i);
  var marriageDate = extractPattern(bodyText, /(?:Marriage|Married)\s*(?:Date)?[:\s]+([A-Za-z0-9,.\s-]{4,40})/i);
  var marriagePlace = extractPattern(bodyText, /(?:Marriage\s*Place|Married\s+in)[:\s]+([^\n]{3,80})/i);
  var apiSnapshot = (window.__dr5ApiCache || []).slice(-3);

  var payload = {
    url: location.href,
    title: title.slice(0, 220),
    personName: textOf('h1').slice(0, 120),
    birthDate: birthDate,
    birthPlace: birthPlace,
    deathDate: deathDate,
    deathPlace: deathPlace,
    marriageDate: marriageDate,
    marriagePlace: marriagePlace,
    citationText: citation.slice(0, 1000),
    rawJson: JSON.stringify({ url: location.href, title: title, cachedApiCount: apiSnapshot.length, cachedUrls: apiSnapshot.map(function(x){ return x.url; }) }),
    imageSourceUrl: '',
    imageBase64: '',
    imageMimeType: ''
  };

  function sendNative(p) {
    if (window.DraftingRoomClipBridge && window.DraftingRoomClipBridge.onClipPayload) {
      window.DraftingRoomClipBridge.onClipPayload(JSON.stringify(p));
    }
  }

  var imgUrl = findImageCandidate();
  if (!imgUrl) {
    sendNative(payload);
    return;
  }
  payload.imageSourceUrl = imgUrl;
  fetch(imgUrl, { credentials: 'include' })
    .then(function(r) {
      if (!r.ok) throw new Error('img http ' + r.status);
      return r.blob();
    })
    .then(function(blob) {
      if (!blob || blob.size === 0 || blob.size > 5 * 1024 * 1024) {
        sendNative(payload);
        return;
      }
      var reader = new FileReader();
      reader.onloadend = function() {
        payload.imageBase64 = typeof reader.result === 'string' ? reader.result : '';
        payload.imageMimeType = blob.type || 'image/jpeg';
        sendNative(payload);
      };
      reader.onerror = function() { sendNative(payload); };
      reader.readAsDataURL(blob);
    })
    .catch(function() { sendNative(payload); });
})();
""".trimIndent()

private class DraftingRoomClipBridge(
    private val onPayload: (WebViewClipPayload) -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun onClipPayload(rawJson: String) {
        val parsed = runCatching {
            val obj = JSONObject(rawJson)
            val url = obj.optString("url").trim()
            val urlInfo = GenealogyUrlParser.parse(url)
            WebViewClipPayload(
                url = url,
                provider = urlInfo?.provider ?: ExternalProvider.WEB,
                externalId = urlInfo?.externalId.orEmpty(),
                title = obj.optString("title").trim(),
                personName = obj.optString("personName").trim(),
                birthDate = obj.optString("birthDate").trim(),
                birthPlace = obj.optString("birthPlace").trim(),
                deathDate = obj.optString("deathDate").trim(),
                deathPlace = obj.optString("deathPlace").trim(),
                marriageDate = obj.optString("marriageDate").trim(),
                marriagePlace = obj.optString("marriagePlace").trim(),
                citationText = obj.optString("citationText").trim(),
                rawJson = obj.optString("rawJson", "{}"),
                imageBase64 = obj.optString("imageBase64"),
                imageMimeType = obj.optString("imageMimeType"),
                imageSourceUrl = obj.optString("imageSourceUrl"),
            )
        }.getOrNull() ?: return
        mainHandler.post { onPayload(parsed) }
    }
}

/**
 * On-demand full-screen authenticated WebView clipper modal for Ancestry & FamilySearch pages.
 * Invoked from Android Share Sheet ("Open & Clip Page") or from a Person's Ancestry/FamilySearch links
 * without adding a 4th tab to the Genealogy workspace.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun ResearchClipperModalDialog(
    initialUrl: String?,
    boundPersonId: String?,
    onDismiss: () -> Unit,
    onClipSaved: (String) -> Unit,
    onOpenPerson: (String) -> Unit,
) {
    val context = LocalContext.current
    val db = remember { GenealogyDatabase.get(context) }
    val scope = rememberCoroutineScope()

    var currentUrl by remember { mutableStateOf(initialUrl?.takeIf { it.startsWith("https://") } ?: DEFAULT_RESEARCH_URL) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var clippingBusy by remember { mutableStateOf(false) }
    var pendingClip by remember { mutableStateOf<WebViewClipPayload?>(null) }
    var boundPerson by remember { mutableStateOf<GenealogyPerson?>(null) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    LaunchedEffect(boundPersonId) {
        boundPerson = if (boundPersonId != null) withContext(Dispatchers.IO) { db.getPerson(boundPersonId) } else null
    }

    LaunchedEffect(initialUrl) {
        val target = initialUrl?.takeIf { it.startsWith("https://") }
        if (target != null && target != currentUrl) {
            currentUrl = target
            webViewRef?.loadUrl(target)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { CookieManager.getInstance().flush() }
            webViewRef?.destroy()
            webViewRef = null
        }
    }

    pendingClip?.let { clip ->
        ClipReviewDialog(
            clip = clip,
            initialPerson = boundPerson,
            db = db,
            onDismiss = { pendingClip = null },
            onSaved = { msg, savedPersonId ->
                pendingClip = null
                onClipSaved(msg)
                if (savedPersonId != null && boundPerson == null) {
                    scope.launch {
                        boundPerson = withContext(Dispatchers.IO) { db.getPerson(savedPersonId) }
                    }
                }
            },
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = GenBackground,
        ) {
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize()) {
                    // Quick Provider Bar + Browser Controls + Close
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(GenSurface)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        IconButton(onClick = onDismiss, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Close clipper", tint = GenIvory, modifier = Modifier.size(20.dp))
                        }
                        IconButton(enabled = canGoBack, onClick = { webViewRef?.goBack() }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = if (canGoBack) GenIvory else GenMuted.copy(alpha = 0.4f), modifier = Modifier.size(18.dp))
                        }
                        IconButton(enabled = canGoForward, onClick = { webViewRef?.goForward() }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Forward", tint = if (canGoForward) GenIvory else GenMuted.copy(alpha = 0.4f), modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = { webViewRef?.reload() }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.Refresh, contentDescription = "Reload", tint = GenIvory, modifier = Modifier.size(18.dp))
                        }
                        Row(
                            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            RESEARCH_BOOKMARKS.forEach { (label, url) ->
                                val active = currentUrl.contains(label.lowercase().replace(" ", ""), ignoreCase = true)
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(if (active) GenGold else GenBackground)
                                        .border(1.dp, if (active) GenGold else GenBorder, RoundedCornerShape(999.dp))
                                        .clickable {
                                            currentUrl = url
                                            webViewRef?.loadUrl(url)
                                        }
                                        .padding(horizontal = 10.dp, vertical = 5.dp),
                                ) {
                                    Text(
                                        text = label,
                                        color = if (active) GenBackground else GenIvory,
                                        fontSize = 11.sp,
                                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }

                    if (boundPerson != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(GenSurfaceRaised)
                                .clickable {
                                    onDismiss()
                                    onOpenPerson(boundPerson!!.id)
                                }
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Clipping for: ${boundPerson!!.fullName} (${boundPerson!!.lifespanLabel})",
                                color = GenGold,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text("Profile >", color = GenMuted, style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    if (loadProgress in 1..99) {
                        LinearProgressIndicator(
                            progress = { loadProgress / 100f },
                            modifier = Modifier.fillMaxWidth().height(2.dp),
                            color = GenGold,
                            trackColor = GenSurface,
                        )
                    }

                    AndroidView(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                                val cm = CookieManager.getInstance()
                                cm.setAcceptCookie(true)
                                cm.setAcceptThirdPartyCookies(this, true)
                                settings.apply {
                                    javaScriptEnabled = true
                                    domStorageEnabled = true
                                    databaseEnabled = true
                                    loadWithOverviewMode = true
                                    useWideViewPort = true
                                    builtInZoomControls = true
                                    displayZoomControls = false
                                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                }
                                addJavascriptInterface(
                                    DraftingRoomClipBridge { payload ->
                                        clippingBusy = false
                                        pendingClip = payload
                                    },
                                    "DraftingRoomClipBridge",
                                )
                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        loadProgress = newProgress
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                        val u = request?.url?.toString().orEmpty()
                                        // Enforce HTTPS-only browsing inside Clipper WebView
                                        return !(u.startsWith("https://") || u.startsWith("about:"))
                                    }

                                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                        if (!url.isNullOrBlank()) currentUrl = url
                                        canGoBack = view?.canGoBack() == true
                                        canGoForward = view?.canGoForward() == true
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        if (!url.isNullOrBlank()) currentUrl = url
                                        canGoBack = view?.canGoBack() == true
                                        canGoForward = view?.canGoForward() == true
                                        runCatching { CookieManager.getInstance().flush() }
                                        view?.evaluateJavascript(PASSIVE_INTERCEPTOR_JS, null)
                                    }
                                }
                                webViewRef = this
                                loadUrl(currentUrl)
                            }
                        },
                    )
                }

                ExtendedFloatingActionButton(
                    onClick = {
                        if (!clippingBusy) {
                            clippingBusy = true
                            webViewRef?.evaluateJavascript(CLIP_EXTRACT_JS, null)
                        }
                    },
                    containerColor = GenGold,
                    contentColor = GenBackground,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                    icon = {
                        if (clippingBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = GenBackground)
                        else Icon(Icons.Default.BookmarkAdd, contentDescription = null)
                    },
                    text = { Text(if (clippingBusy) "Clipping…" else "Clip to Tree", fontWeight = FontWeight.Bold) },
                )
            }
        }
    }
}

@Composable
private fun ClipReviewDialog(
    clip: WebViewClipPayload,
    initialPerson: GenealogyPerson?,
    db: GenealogyDatabase,
    onDismiss: () -> Unit,
    onSaved: (String, String?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf(clip.title) }
    var citation by remember { mutableStateOf(clip.citationText) }
    var birthDate by remember { mutableStateOf(clip.birthDate) }
    var birthPlace by remember { mutableStateOf(clip.birthPlace) }
    var deathDate by remember { mutableStateOf(clip.deathDate) }
    var deathPlace by remember { mutableStateOf(clip.deathPlace) }
    var selectedPerson by remember { mutableStateOf(initialPerson) }
    var personQuery by remember { mutableStateOf(initialPerson?.fullName ?: clip.personName) }
    var matches by remember { mutableStateOf<List<GenealogyPerson>>(emptyList()) }
    var createNewMode by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    val decodedThumb = remember(clip.imageBase64) {
        if (clip.imageBase64.isBlank()) null else runCatching {
            val clean = clip.imageBase64.substringAfter("base64,", clip.imageBase64)
            val bytes = Base64.decode(clean, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }

    // Try auto-matching by existing external ID first
    LaunchedEffect(clip.provider, clip.externalId) {
        if (selectedPerson == null && clip.externalId.isNotBlank()) {
            val matched = withContext(Dispatchers.IO) {
                db.findEntityByExternalId(clip.provider, clip.externalId, "person")?.let(db::getPerson)
            }
            if (matched != null) {
                selectedPerson = matched
                personQuery = matched.fullName
            }
        }
    }

    LaunchedEffect(personQuery) {
        if (personQuery.isBlank() || createNewMode) {
            matches = emptyList()
        } else {
            delay(180)
            matches = withContext(Dispatchers.IO) { db.searchPeople(personQuery, limit = 6) }
        }
    }

    fun performSave(applyNow: Boolean) {
        saving = true
        scope.launch {
            val updatedClip = clip.copy(
                title = title.trim(),
                citationText = citation.trim(),
                birthDate = birthDate.trim(),
                birthPlace = birthPlace.trim(),
                deathDate = deathDate.trim(),
                deathPlace = deathPlace.trim(),
            )
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val targetId = if (createNewMode) {
                        val (full, given, surname) = parseGedcomNameParts(personQuery.ifBlank { title.ifBlank { "Unknown" } })
                        val bp = parseGedcomDate(updatedClip.birthDate)
                        val dp = parseGedcomDate(updatedClip.deathDate)
                        db.insertPerson(
                            GenealogyPerson(
                                id = "",
                                fullName = full,
                                givenName = given,
                                surname = surname,
                                birthDate = updatedClip.birthDate,
                                birthYear = bp.year,
                                birthMonth = bp.month,
                                birthDay = bp.day,
                                birthPlace = updatedClip.birthPlace,
                                deathDate = updatedClip.deathDate,
                                deathYear = dp.year,
                                deathMonth = dp.month,
                                deathDay = dp.day,
                                deathPlace = updatedClip.deathPlace,
                            ),
                        ).id
                    } else {
                        selectedPerson?.id ?: error("Select a person or switch to Create New Person.")
                    }
                    val msg = db.attachWebViewClip(targetId, updatedClip, applyFieldsImmediately = applyNow)
                    msg to targetId
                }
            }
            saving = false
            res.onSuccess { (msg, pid) -> onSaved(msg, pid) }
                .onFailure { onSaved("Clip failed: ${it.message ?: "Try again."}", null) }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Clip from ${ExternalProvider.displayName(clip.provider)}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (clip.externalId.isNotBlank()) {
                    Text("External ID: ${clip.externalId}", color = GenGold, style = MaterialTheme.typography.labelSmall)
                }
                if (decodedThumb != null) {
                    Image(
                        bitmap = decodedThumb.asImageBitmap(),
                        contentDescription = "Clipped media preview",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().height(130.dp).clip(RoundedCornerShape(10.dp)),
                    )
                    Text("Image captured locally (will be SHA-256 deduplicated, no hotlinking).", color = GenMint, style = MaterialTheme.typography.labelSmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { createNewMode = false },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) { Text(if (!createNewMode) "✓ Existing person" else "Existing person", fontSize = 11.sp) }
                    OutlinedButton(
                        onClick = { createNewMode = true; selectedPerson = null },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) { Text(if (createNewMode) "✓ New person" else "New person", fontSize = 11.sp) }
                }
                OutlinedTextField(
                    value = personQuery,
                    onValueChange = { personQuery = it; if (!createNewMode) selectedPerson = null },
                    label = { Text(if (createNewMode) "New person full name" else "Attach to person (search)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!createNewMode && selectedPerson != null) {
                    Text("Selected: ${selectedPerson!!.fullName} (${selectedPerson!!.lifespanLabel})", color = GenMint, style = MaterialTheme.typography.labelSmall)
                } else if (!createNewMode && matches.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        matches.forEach { m ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(GenSurface)
                                    .clickable { selectedPerson = m; personQuery = m.fullName; matches = emptyList() }
                                    .padding(8.dp),
                            ) {
                                Text("${m.fullName} · ${m.lifespanLabel}", color = GenIvory, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                HorizontalDivider(color = GenBorder)
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Source / record title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = citation, onValueChange = { citation = it }, label = { Text("Citation / notes") }, minLines = 2, maxLines = 4, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = birthDate, onValueChange = { birthDate = it }, label = { Text("Birth date (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = birthPlace, onValueChange = { birthPlace = it }, label = { Text("Birth place (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = deathDate, onValueChange = { deathDate = it }, label = { Text("Death date (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = deathPlace, onValueChange = { deathPlace = it }, label = { Text("Death place (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(enabled = !saving && (createNewMode || selectedPerson != null), onClick = { performSave(applyNow = false) }) {
                    Text("Queue Review")
                }
                Button(
                    enabled = !saving && (createNewMode || selectedPerson != null),
                    onClick = { performSave(applyNow = true) },
                    colors = ButtonDefaults.buttonColors(containerColor = GenGold, contentColor = GenBackground),
                ) {
                    Text(if (saving) "Saving…" else "Attach", fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * Channel C Quick Capture Modal launched when the user shares a URL from Chrome,
 * Ancestry app, or FamilySearch app into DraftingRoom5.
 */
@Composable
internal fun SharedUrlQuickCaptureDialog(
    sharedText: String,
    db: GenealogyDatabase,
    onDismiss: () -> Unit,
    onOpenInResearch: (url: String, personId: String?) -> Unit,
    onActionComplete: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val parsed = remember(sharedText) { GenealogyUrlParser.parse(sharedText) }
    var searchQuery by remember { mutableStateOf("") }
    var matches by remember { mutableStateOf<List<GenealogyPerson>>(emptyList()) }
    var selectedPerson by remember { mutableStateOf<GenealogyPerson?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(parsed) {
        if (parsed != null) {
            val existing = withContext(Dispatchers.IO) {
                db.findEntityByExternalId(parsed.provider, parsed.externalId, "person")?.let(db::getPerson)
            }
            if (existing != null) {
                selectedPerson = existing
                searchQuery = existing.fullName
            }
        }
    }

    LaunchedEffect(searchQuery) {
        if (searchQuery.isBlank() || selectedPerson?.fullName == searchQuery) {
            matches = emptyList()
        } else {
            delay(160)
            matches = withContext(Dispatchers.IO) { db.searchPeople(searchQuery, limit = 6) }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Quick Capture Link") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (parsed == null) {
                    Text("Could not recognize a URL or FamilySearch ID in the shared text.", color = GenCoral, style = MaterialTheme.typography.bodySmall)
                } else {
                    Text(
                        "${ExternalProvider.displayName(parsed.provider)} · ${parsed.suggestedLabel}",
                        color = GenGold,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(parsed.rawUrl, color = GenMuted, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it; selectedPerson = null },
                        label = { Text("Link to person (search tree)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (selectedPerson != null) {
                        Text("Matched: ${selectedPerson!!.fullName} (${selectedPerson!!.lifespanLabel})", color = GenMint, style = MaterialTheme.typography.labelSmall)
                    } else if (matches.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            matches.forEach { m ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(GenSurface)
                                        .clickable { selectedPerson = m; searchQuery = m.fullName; matches = emptyList() }
                                        .padding(8.dp),
                                ) {
                                    Text("${m.fullName} · ${m.lifespanLabel}", color = GenIvory, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = GenBorder)

                    Button(
                        enabled = !busy && selectedPerson != null,
                        onClick = {
                            busy = true
                            scope.launch {
                                val target = selectedPerson!!
                                withContext(Dispatchers.IO) {
                                    val now = System.currentTimeMillis()
                                    db.upsertExternalLink(
                                        ExternalLink(
                                            entityType = "person",
                                            entityId = target.id,
                                            provider = parsed.provider,
                                            externalId = parsed.externalId,
                                            externalUrl = parsed.rawUrl,
                                            lastSyncedAtMillis = now,
                                        ),
                                    )
                                    val savedSource = db.upsertSource(
                                        GenealogySourceRecord(
                                            id = "",
                                            title = parsed.suggestedLabel,
                                            author = ExternalProvider.displayName(parsed.provider),
                                            publication = ExternalProvider.displayName(parsed.provider),
                                            url = parsed.rawUrl,
                                            excerpt = "${parsed.suggestedLabel}\n${parsed.rawUrl}",
                                            capturedAtMillis = now,
                                            provider = parsed.provider,
                                        ),
                                    )
                                    db.linkSourceToPerson(target.id, savedSource.id, parsed.externalId)
                                }
                                busy = false
                                onActionComplete("Linked ${parsed.suggestedLabel} to ${target.fullName}.")
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = GenGold, contentColor = GenBackground),
                    ) {
                        Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Attach as Reference Link", fontWeight = FontWeight.Bold)
                    }

                    OutlinedButton(
                        enabled = !busy,
                        onClick = { onOpenInResearch(parsed.rawUrl, selectedPerson?.id) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.OpenInBrowser, contentDescription = null, tint = GenGold, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Open & Clip Page", color = GenIvory)
                    }

                    if (selectedPerson != null) {
                        OutlinedButton(
                            enabled = !busy,
                            onClick = {
                                busy = true
                                scope.launch {
                                    val target = selectedPerson!!
                                    withContext(Dispatchers.IO) {
                                        db.upsertExternalLink(
                                            ExternalLink(
                                                entityType = "person",
                                                entityId = target.id,
                                                provider = parsed.provider,
                                                externalId = parsed.externalId,
                                                externalUrl = parsed.rawUrl,
                                            ),
                                        )
                                    }
                                    val rep = GenealogyMailboxEngine.queueSpecificPeople(context, db, listOf(target.id))
                                    busy = false
                                    onActionComplete(rep.error ?: rep.summary)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.CloudQueue, contentDescription = null, tint = GenMint, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Attach & Queue for PC RootsMagic", color = GenMint)
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
