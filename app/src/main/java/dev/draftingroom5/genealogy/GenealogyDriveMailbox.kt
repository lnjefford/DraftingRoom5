package dev.draftingroom5.genealogy

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import dev.draftingroom5.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class DriveMailboxConfig(
    val authMode: String = "",
    val accountEmail: String = "",
    val clientId: String = "",
    val clientSecret: String = "",
    val refreshToken: String = "",
    val accessToken: String = "",
    val accessTokenExpiresAtMillis: Long = 0L,
    val folderId: String = "",
    val folderName: String = "",
) {
    val isNativeSignIn: Boolean
        get() = authMode == AUTH_MODE_NATIVE

    val hasAuth: Boolean
        get() = isNativeSignIn ||
            (refreshToken.isNotBlank() && clientId.isNotBlank()) ||
            (accessToken.isNotBlank() && (accessTokenExpiresAtMillis == 0L || accessTokenExpiresAtMillis > System.currentTimeMillis()))

    companion object {
        const val AUTH_MODE_NATIVE = "native"
    }
}

/**
 * Encrypts Google Drive OAuth credentials & linked folder configuration in Android Keystore
 * inside app-private no-backup storage (same pattern as GenealogyAiKeyStore).
 */
internal class GenealogyDriveCredentialStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "genealogy/drive-mailbox-auth.bin"))
    private val alias = "genealogy-drive-v1"

    fun hasConfig(): Boolean = file.baseFile.exists()

    fun load(): DriveMailboxConfig? = try {
        if (!hasConfig()) return null
        val bytes = file.openRead().use { it.readNBytes(16_385) }
        require(bytes.size in 29..16_384)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        val json = String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
        val obj = JSONObject(json)
        DriveMailboxConfig(
            authMode = obj.optString("authMode"),
            accountEmail = obj.optString("accountEmail"),
            clientId = obj.optString("clientId"),
            clientSecret = obj.optString("clientSecret"),
            refreshToken = obj.optString("refreshToken"),
            accessToken = obj.optString("accessToken"),
            accessTokenExpiresAtMillis = obj.optLong("accessTokenExpiresAtMillis", 0L),
            folderId = obj.optString("folderId"),
            folderName = obj.optString("folderName"),
        )
    } catch (_: Exception) {
        null
    }

    fun save(config: DriveMailboxConfig): Boolean = try {
        val obj = JSONObject().apply {
            put("authMode", config.authMode.trim())
            put("accountEmail", config.accountEmail.trim())
            put("clientId", config.clientId.trim())
            put("clientSecret", config.clientSecret.trim())
            put("refreshToken", config.refreshToken.trim())
            put("accessToken", config.accessToken.trim())
            put("accessTokenExpiresAtMillis", config.accessTokenExpiresAtMillis)
            put("folderId", extractDriveFolderId(config.folderId))
            put("folderName", config.folderName.trim())
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        val bytes = cipher.iv + cipher.doFinal(obj.toString().toByteArray(Charsets.UTF_8))
        check(file.baseFile.parentFile!!.let { it.exists() || it.mkdirs() })
        val out = file.startWrite()
        try {
            out.write(bytes)
            file.finishWrite(out)
        } catch (err: Exception) {
            file.failWrite(out)
            throw err
        }
        true
    } catch (_: Exception) {
        false
    }

    fun importFromJson(rawJson: String): DriveMailboxConfig? = runCatching {
        val obj = JSONObject(rawJson)
        val existing = load()
        val cfg = DriveMailboxConfig(
            authMode = "",
            accountEmail = obj.optString("accountEmail", existing?.accountEmail.orEmpty()).trim(),
            clientId = obj.optString("clientId", obj.optString("client_id", existing?.clientId.orEmpty())).trim(),
            clientSecret = obj.optString("clientSecret", obj.optString("client_secret", existing?.clientSecret.orEmpty())).trim(),
            refreshToken = obj.optString("refreshToken", obj.optString("refresh_token", existing?.refreshToken.orEmpty())).trim(),
            accessToken = obj.optString("accessToken", obj.optString("access_token", "")).trim(),
            accessTokenExpiresAtMillis = obj.optLong("accessTokenExpiresAtMillis", 0L),
            folderId = extractDriveFolderId(obj.optString("folderId", obj.optString("folder_id", existing?.folderId.orEmpty()))),
            folderName = obj.optString("folderName", obj.optString("folder_name", existing?.folderName.orEmpty())).trim(),
        )
        if (!cfg.hasAuth) return null
        if (save(cfg)) cfg else null
    }.getOrNull()

    fun clear() {
        runCatching { file.delete() }
    }

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        require(create)
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(spec)
            generateKey()
        }
    }
}

internal fun extractDriveFolderId(raw: String): String {
    val clean = raw.trim()
    if (clean.isEmpty()) return ""
    // Support pasting full Google Drive folder URLs: https://drive.google.com/drive/folders/<ID>?usp=...
    val match = Regex("/folders/([A-Za-z0-9_-]{10,})").find(clean)
    if (match != null) return match.groupValues[1]
    val idParam = Regex("[?&]id=([A-Za-z0-9_-]{10,})").find(clean)
    if (idParam != null) return idParam.groupValues[1]
    return clean
}

internal fun extractSafFolderDisplayName(context: Context, treeUriString: String): String? = runCatching {
    val treeUri = Uri.parse(treeUriString)
    val docId = DocumentsContract.getTreeDocumentId(treeUri)
    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
    context.contentResolver.query(docUri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
    } ?: docId.substringAfterLast(':').substringAfterLast('/').takeIf { it.isNotBlank() }
}.getOrNull()

internal data class MailboxFileRef(
    val id: String,
    val name: String,
    val mimeType: String = "",
)

internal interface GenealogyMailboxTransport {
    val label: String
    fun ensureReady()
    fun listRequests(): List<MailboxFileRef>
    fun listResults(): List<MailboxFileRef>
    fun writeRequest(fileName: String, content: ByteArray)
    fun downloadFile(ref: MailboxFileRef): ByteArray
    fun deleteFile(ref: MailboxFileRef): Boolean
    fun moveToFailed(ref: MailboxFileRef): Boolean
}

/**
 * Direct Google Drive REST API v3 transport.
 * Automatically targets the configured Drive folder (or auto-discovers the folder matching
 * the folder already selected in DraftingRoom5 Settings) and manages:
 *   <SelectedFolder>/ResearchQueue/{requests, results, failed}
 */
internal class GoogleDriveApiTransport(
    private val context: Context,
    private val store: GenealogyDriveCredentialStore,
    private val selectedFolderDisplayName: String?,
) : GenealogyMailboxTransport {

    companion object {
        private const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private const val SYNC_ROOT_NAME = "ResearchQueue"
        private const val MAX_DOWNLOAD_BYTES = 24 * 1024 * 1024
    }

    override val label: String
        get() = "Google Drive (${store.load()?.folderName?.ifBlank { selectedFolderDisplayName ?: SYNC_ROOT_NAME } ?: SYNC_ROOT_NAME})"

    private var syncRootId: String? = null
    private var requestsFolderId: String? = null
    private var resultsFolderId: String? = null
    private var failedFolderId: String? = null

    private fun validAccessToken(): String {
        val cfg = store.load()
            ?: error("Google Drive is not connected. Open App Settings from the menu and tap Sign in with Google.")
        if (cfg.isNativeSignIn) {
            return dev.draftingroom5.GoogleDriveNativeAuth.getFreshAccessTokenBlocking(
                context = context,
                store = store,
            )
        }
        val now = System.currentTimeMillis()
        if (cfg.accessToken.isNotBlank() && (cfg.accessTokenExpiresAtMillis == 0L || cfg.accessTokenExpiresAtMillis > now + 60_000)) {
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
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.readText().orEmpty()
            if (code !in 200..299) error("Google OAuth refresh failed (HTTP $code): ${text.take(180)}")
            val obj = JSONObject(text)
            val newToken = obj.getString("access_token")
            val expiresIn = obj.optLong("expires_in", 3500L)
            store.save(cfg.copy(accessToken = newToken, accessTokenExpiresAtMillis = now + expiresIn * 1000L))
            return newToken
        } finally {
            conn.disconnect()
        }
    }

    override fun ensureReady() {
        val token = validAccessToken()
        val cfg = store.load() ?: error("Google Drive is not connected.")

        var parentId = cfg.folderId.trim()
        var resolvedName = cfg.folderName.trim()

        // If no explicit Drive folder ID was saved yet, match the folder already selected in the app!
        if (parentId.isEmpty() && !selectedFolderDisplayName.isNullOrBlank()) {
            val matched = findFolderByName(token, selectedFolderDisplayName, parentId = null)
            if (matched != null) {
                parentId = matched.first
                resolvedName = matched.second
                store.save(cfg.copy(folderId = parentId, folderName = resolvedName))
            }
        }

        val rootFolder = if (parentId.isNotEmpty()) {
            // Use <SelectedFolder>/ResearchQueue so we never clutter photos in the parent folder
            findOrCreateFolder(token, SYNC_ROOT_NAME, parentId = parentId)
        } else {
            val top = findOrCreateFolder(token, SYNC_ROOT_NAME, parentId = null)
            if (cfg.folderId.isBlank()) {
                store.save(cfg.copy(folderId = top, folderName = SYNC_ROOT_NAME))
            }
            top
        }

        syncRootId = rootFolder
        requestsFolderId = findOrCreateFolder(token, "requests", rootFolder)
        resultsFolderId = findOrCreateFolder(token, "results", rootFolder)
        failedFolderId = findOrCreateFolder(token, "failed", rootFolder)
    }

    override fun listRequests(): List<MailboxFileRef> {
        val folderId = requestsFolderId ?: run { ensureReady(); requestsFolderId!! }
        return listChildren(validAccessToken(), folderId).filter {
            it.name.endsWith(".json", ignoreCase = true) && !it.name.endsWith(".tmp", ignoreCase = true)
        }
    }

    override fun listResults(): List<MailboxFileRef> {
        val folderId = resultsFolderId ?: run { ensureReady(); resultsFolderId!! }
        return listChildren(validAccessToken(), folderId).filter {
            val lower = it.name.lowercase(Locale.ROOT)
            !lower.endsWith(".tmp") && (lower.endsWith(".dr5res.zip") || lower.endsWith(".dr5sync.zip") || lower.endsWith(".json"))
        }
    }

    override fun writeRequest(fileName: String, content: ByteArray) {
        val folderId = requestsFolderId ?: run { ensureReady(); requestsFolderId!! }
        val token = validAccessToken()
        val boundary = "dr5_${UUID.randomUUID().toString().replace("-", "")}"
        val metadata = JSONObject().apply {
            put("name", fileName)
            put("parents", org.json.JSONArray().put(folderId))
        }.toString()

        val payload = ByteArrayOutputStream().apply {
            write("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n".toByteArray(Charsets.UTF_8))
            write(metadata.toByteArray(Charsets.UTF_8))
            write("\r\n--$boundary\r\nContent-Type: application/json\r\n\r\n".toByteArray(Charsets.UTF_8))
            write(content)
            write("\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8))
        }.toByteArray()

        val conn = (URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "multipart/related; boundary=$boundary")
        }
        try {
            conn.outputStream.use { it.write(payload) }
            if (conn.responseCode !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
                error("Drive upload failed (HTTP ${conn.responseCode}): ${err.take(180)}")
            }
        } finally {
            conn.disconnect()
        }
    }

    override fun downloadFile(ref: MailboxFileRef): ByteArray {
        val token = validAccessToken()
        val conn = (URL("https://www.googleapis.com/drive/v3/files/${enc(ref.id)}?alt=media").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 45_000
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
        }
        try {
            if (conn.responseCode !in 200..299) {
                error("Drive download failed (HTTP ${conn.responseCode})")
            }
            return conn.inputStream.use { stream ->
                val bytes = stream.readNBytes(MAX_DOWNLOAD_BYTES + 1)
                require(bytes.size <= MAX_DOWNLOAD_BYTES) { "Mailbox file exceeds 24 MiB limit." }
                bytes
            }
        } finally {
            conn.disconnect()
        }
    }

    override fun deleteFile(ref: MailboxFileRef): Boolean = runCatching {
        val token = validAccessToken()
        val conn = (URL("https://www.googleapis.com/drive/v3/files/${enc(ref.id)}").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            requestMethod = "DELETE"
            setRequestProperty("Authorization", "Bearer $token")
        }
        try {
            conn.responseCode in 200..299 || conn.responseCode == 404
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(false)

    override fun moveToFailed(ref: MailboxFileRef): Boolean = runCatching {
        val fromId = resultsFolderId ?: return false
        val toId = failedFolderId ?: return false
        val token = validAccessToken()
        val url = "https://www.googleapis.com/drive/v3/files/${enc(ref.id)}?addParents=${enc(toId)}&removeParents=${enc(fromId)}"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            requestMethod = "PATCH"
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            conn.outputStream.use { it.write("{}".toByteArray()) }
            conn.responseCode in 200..299
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(false)

    private fun findFolderByName(token: String, name: String, parentId: String?): Pair<String, String>? {
        val escaped = name.replace("'", "\\'")
        val q = buildString {
            append("mimeType = '$FOLDER_MIME' and trashed = false and name = '$escaped'")
            if (!parentId.isNullOrBlank()) append(" and '$parentId' in parents")
        }
        val url = "https://www.googleapis.com/drive/v3/files?q=${enc(q)}&fields=files(id,name)&pageSize=5"
        val text = apiGet(token, url)
        val arr = JSONObject(text).optJSONArray("files") ?: return null
        val first = arr.optJSONObject(0) ?: return null
        return first.getString("id") to first.optString("name", name)
    }

    private fun findOrCreateFolder(token: String, name: String, parentId: String?): String {
        findFolderByName(token, name, parentId)?.let { return it.first }
        val meta = JSONObject().apply {
            put("name", name)
            put("mimeType", FOLDER_MIME)
            if (!parentId.isNullOrBlank()) put("parents", org.json.JSONArray().put(parentId))
        }
        val conn = (URL("https://www.googleapis.com/drive/v3/files?fields=id").openConnection() as HttpURLConnection).apply {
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
            if (conn.responseCode !in 200..299) error("Could not create Drive folder '$name' (HTTP ${conn.responseCode}): ${text.take(150)}")
            return JSONObject(text).getString("id")
        } finally {
            conn.disconnect()
        }
    }

    private fun listChildren(token: String, parentId: String): List<MailboxFileRef> {
        val q = "'$parentId' in parents and trashed = false and mimeType != '$FOLDER_MIME'"
        val url = "https://www.googleapis.com/drive/v3/files?q=${enc(q)}&fields=files(id,name,mimeType)&pageSize=50&orderBy=createdTime"
        val text = apiGet(token, url)
        val arr = JSONObject(text).optJSONArray("files") ?: return emptyList()
        val out = mutableListOf<MailboxFileRef>()
        for (i in 0 until arr.length()) {
            val f = arr.optJSONObject(i) ?: continue
            out.add(MailboxFileRef(f.getString("id"), f.optString("name"), f.optString("mimeType")))
        }
        return out
    }

    private fun apiGet(token: String, url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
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

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")
}

/**
 * SAF DocumentTree transport using the unified Archive folder already selected in Genealogy Settings
 * (`backup_folder_uri`, with fallback to `photos_folder_uri`).
 * Stores the async PC research queue at `<SelectedFolder>/ResearchQueue/{requests, results, failed}`.
 */
internal class SafTreeMailboxTransport(
    private val context: Context,
    private val treeUriString: String,
    private val folderLabelOverride: String? = null,
) : GenealogyMailboxTransport {

    companion object {
        private const val SYNC_ROOT_NAME = "ResearchQueue"
    }

    private val treeUri: Uri = Uri.parse(treeUriString)
    private var requestsDocId: String? = null
    private var resultsDocId: String? = null
    private var failedDocId: String? = null

    override val label: String
        get() = "Archive Folder (${folderLabelOverride?.takeIf { it.isNotBlank() } ?: extractSafFolderDisplayName(context, treeUriString) ?: "Genealogy Folder"})"

    override fun ensureReady() {
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val syncId = findOrCreateSubdir(rootDocId, SYNC_ROOT_NAME)
        requestsDocId = findOrCreateSubdir(syncId, "requests")
        resultsDocId = findOrCreateSubdir(syncId, "results")
        failedDocId = findOrCreateSubdir(syncId, "failed")
    }

    override fun listRequests(): List<MailboxFileRef> {
        val dirId = requestsDocId ?: run { ensureReady(); requestsDocId!! }
        return listFilesInDir(dirId).filter {
            it.name.endsWith(".json", ignoreCase = true) && !it.name.endsWith(".tmp", ignoreCase = true)
        }
    }

    override fun listResults(): List<MailboxFileRef> {
        val dirId = resultsDocId ?: run { ensureReady(); resultsDocId!! }
        return listFilesInDir(dirId).filter {
            val lower = it.name.lowercase(Locale.ROOT)
            !lower.endsWith(".tmp") && (lower.endsWith(".dr5res.zip") || lower.endsWith(".dr5sync.zip") || lower.endsWith(".json"))
        }
    }

    override fun writeRequest(fileName: String, content: ByteArray) {
        val dirId = requestsDocId ?: run { ensureReady(); requestsDocId!! }
        val dirUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, dirId)
        val created = DocumentsContract.createDocument(context.contentResolver, dirUri, "application/json", fileName)
            ?: error("Could not write to Archive folder. Re-select your Genealogy Archive folder in Settings to grant write permission, or connect Direct Google Drive.")
        context.contentResolver.openOutputStream(created)?.use { it.write(content) }
            ?: error("Could not open output stream for $fileName.")
    }

    override fun downloadFile(ref: MailboxFileRef): ByteArray {
        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, ref.id)
        return context.contentResolver.openInputStream(fileUri)?.use { it.readBytes() }
            ?: error("Could not read ${ref.name} from linked folder.")
    }

    override fun deleteFile(ref: MailboxFileRef): Boolean = runCatching {
        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, ref.id)
        DocumentsContract.deleteDocument(context.contentResolver, fileUri)
    }.getOrDefault(false)

    override fun moveToFailed(ref: MailboxFileRef): Boolean = runCatching {
        val failId = failedDocId ?: return false
        val bytes = downloadFile(ref)
        val failDirUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, failId)
        val copyUri = DocumentsContract.createDocument(context.contentResolver, failDirUri, "application/octet-stream", ref.name) ?: return false
        context.contentResolver.openOutputStream(copyUri)?.use { it.write(bytes) }
        deleteFile(ref)
        true
    }.getOrDefault(false)

    private fun findOrCreateSubdir(parentDocId: String, name: String): String {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                if (c.getString(1).equals(name, ignoreCase = true) && c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    return c.getString(0)
                }
            }
        }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val created = DocumentsContract.createDocument(context.contentResolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, name)
            ?: error("Archive folder is read-only. Re-select it in Settings to allow write access, or connect Direct Google Drive.")
        return DocumentsContract.getDocumentId(created)
    }

    private fun listFilesInDir(dirDocId: String): List<MailboxFileRef> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, dirDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val out = mutableListOf<MailboxFileRef>()
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val mime = c.getString(2).orEmpty()
                if (mime != DocumentsContract.Document.MIME_TYPE_DIR) {
                    out.add(MailboxFileRef(c.getString(0), c.getString(1).orEmpty(), mime))
                }
            }
        }
        return out
    }
}

internal data class MailboxSyncReport(
    val transportLabel: String,
    val resultsIngested: Int = 0,
    val proposalsQueuedForReview: Int = 0,
    val findingsRejected: Int = 0,
    val filesPurged: Int = 0,
    val candidatesQueuedForPc: Int = 0,
    val summary: String = "",
    val error: String? = null,
)

/**
 * Coordinates the full async Google Drive / Shared Folder research loop:
 *  1. Poll ResearchQueue/results/ -> download -> validate against local tree & locked_fields -> stage in Review inbox.
 *  2. Purge processed result & matching request files from the shared folder ONLY after durable SQLite commit.
 *  3. Auto-queue the next batch of priority research candidates into ResearchQueue/requests/ when enabled.
 */
internal object GenealogyMailboxEngine {

    fun resolveTransport(context: Context, db: GenealogyDatabase): GenealogyMailboxTransport? {
        val driveStore = GenealogyDriveCredentialStore(context)
        val selectedTreeUri = db.getMeta("backup_folder_uri")?.takeIf { it.isNotBlank() }
            ?: db.getMeta("photos_folder_uri")?.takeIf { it.isNotBlank() }
        val selectedFolderName = db.getMeta("backup_folder_label")?.takeIf { it.isNotBlank() }
            ?: selectedTreeUri?.let { extractSafFolderDisplayName(context, it) }
        val driveCfg = driveStore.load()
        if (driveCfg != null && driveCfg.hasAuth) {
            return GoogleDriveApiTransport(context, driveStore, selectedFolderName)
        }
        if (!selectedTreeUri.isNullOrBlank()) {
            return SafTreeMailboxTransport(context, selectedTreeUri, selectedFolderName)
        }
        return null
    }

    suspend fun runFullSyncCycle(
        context: Context,
        db: GenealogyDatabase,
        autoQueueIfIdle: Boolean = true,
        batchSize: Int = 15,
    ): MailboxSyncReport = withContext(Dispatchers.IO) {
        val transport = resolveTransport(context, db)
            ?: return@withContext MailboxSyncReport(
                transportLabel = "Not configured",
                error = "Link your shared folder or sign in to Google Drive in App Settings first.",
            )

        return@withContext runCatching {
            transport.ensureReady()

            var resultsIngested = 0
            var totalProposals = 0
            var totalRejected = 0
            var filesPurged = 0

            val existingRequests = transport.listRequests()
            val requestsByBatchId = existingRequests.associateBy { extractBatchIdFromName(it.name) }

            // 1. Poll, validate, ingest, and safely purge results/
            val resultFiles = transport.listResults()
            for (resFile in resultFiles) {
                val bytes = transport.downloadFile(resFile)
                val lower = resFile.name.lowercase(Locale.ROOT)
                val processed = runCatching {
                    if (lower.endsWith(".dr5sync.zip")) {
                        val summary = db.importSyncBundle(ByteArrayInputStream(bytes))
                        resultsIngested++
                        totalProposals += summary.proposalsQueued
                        true
                    } else {
                        val bundle = GenealogyMailboxCodec.parseResultBundle(bytes)
                        val validation = GenealogyMailboxCodec.validateResultBundle(
                            bundle = bundle,
                            lookupPerson = db::getPerson,
                            lookupParents = { pid -> db.getParentRoles(pid).mapNotNull { db.getPerson(it.first) } },
                            lookupByExternalId = { prov, ext -> db.findEntityByExternalId(prov, ext, "person") },
                        )
                        val summary = db.ingestValidatedMailboxResults(validation)
                        resultsIngested++
                        totalProposals += summary.proposalsQueued
                        totalRejected += summary.findingsRejected
                        // Purge matching request file if still in requests/
                        requestsByBatchId[bundle.batchId]?.let { reqRef ->
                            if (transport.deleteFile(reqRef)) filesPurged++
                        }
                        true
                    }
                }
                if (processed.isSuccess) {
                    if (transport.deleteFile(resFile)) filesPurged++
                } else {
                    transport.moveToFailed(resFile)
                    db.updateSyncJobStatus(
                        batchId = extractBatchIdFromName(resFile.name),
                        status = "FAILED",
                        summary = processed.exceptionOrNull()?.message ?: "Corrupt result bundle",
                    )
                }
            }

            // 2. Auto-queue next research batch if enabled and requests/ is empty
            var queuedCount = 0
            val autoEnabled = db.getMeta("auto_queue_pc_research")?.toBooleanStrictOrNull() ?: true
            val remainingRequests = transport.listRequests()
            if (autoQueueIfIdle && autoEnabled && remainingRequests.isEmpty() && db.hasData()) {
                val candidates = db.nextPcResearchCandidates(limit = batchSize)
                if (candidates.isNotEmpty()) {
                    queuedCount = writeCandidateBatch(db, transport, candidates)
                }
            }

            val summaryText = buildString {
                if (resultsIngested > 0) {
                    append("Ingested $resultsIngested PC bundle(s): $totalProposals ready for Review")
                    if (totalRejected > 0) append(" ($totalRejected filtered)")
                    if (filesPurged > 0) append(" · purged $filesPurged file(s)")
                }
                if (queuedCount > 0) {
                    if (isNotEmpty()) append(" · ")
                    append("Queued $queuedCount candidate(s) to Drive")
                }
                if (isEmpty()) {
                    append(
                        if (remainingRequests.isNotEmpty()) "Waiting on PC worker (${remainingRequests.size} batch queued)."
                        else "Drive mailbox up to date.",
                    )
                }
            }

            db.setMeta("last_pc_sync_at", System.currentTimeMillis().toString())
            db.setMeta("last_pc_sync_summary", summaryText)
            MailboxSyncReport(
                transportLabel = transport.label,
                resultsIngested = resultsIngested,
                proposalsQueuedForReview = totalProposals,
                findingsRejected = totalRejected,
                filesPurged = filesPurged,
                candidatesQueuedForPc = queuedCount,
                summary = summaryText,
            )
        }.getOrElse { err ->
            MailboxSyncReport(
                transportLabel = transport.label,
                error = err.message ?: "Mailbox sync failed.",
            )
        }
    }

    suspend fun queueSpecificPeople(
        context: Context,
        db: GenealogyDatabase,
        personIds: List<String>,
    ): MailboxSyncReport = withContext(Dispatchers.IO) {
        val transport = resolveTransport(context, db)
            ?: return@withContext MailboxSyncReport(
                transportLabel = "Not configured",
                error = "Link your shared folder or connect Google Drive in Genealogy → Settings first.",
            )
        return@withContext runCatching {
            transport.ensureReady()
            val candidates = db.nextPcResearchCandidates(limit = personIds.size.coerceAtLeast(1), explicitPersonIds = personIds)
            if (candidates.isEmpty()) {
                return@runCatching MailboxSyncReport(transport.label, error = "No valid candidates selected.")
            }
            val queued = writeCandidateBatch(db, transport, candidates)
            val msg = "Queued $queued person(s) to ${transport.label} for PC research."
            db.setMeta("last_pc_sync_at", System.currentTimeMillis().toString())
            db.setMeta("last_pc_sync_summary", msg)
            MailboxSyncReport(transport.label, candidatesQueuedForPc = queued, summary = msg)
        }.getOrElse { err ->
            MailboxSyncReport(transport.label, error = err.message ?: "Could not queue candidates.")
        }
    }

    private fun writeCandidateBatch(
        db: GenealogyDatabase,
        transport: GenealogyMailboxTransport,
        candidates: List<GenealogyPersonDetail>,
    ): Int {
        val batchId = "b${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        val pendingAll = db.getPendingProposals(kind = null, limit = 200)
        val byPerson = pendingAll.groupBy { it.personId }
        val knownHashes = db.knownMediaSha256Hashes()
        val json = GenealogyMailboxCodec.buildResearchRequestJson(
            batchId = batchId,
            appVersion = BuildConfig.VERSION_NAME,
            candidates = candidates,
            pendingProposalsByPerson = byPerson,
            knownMediaSha256 = knownHashes,
        )
        transport.writeRequest("req_$batchId.json", json.toByteArray(Charsets.UTF_8))
        db.recordSyncJob(
            SyncJobRecord(
                batchId = batchId,
                direction = "outbound_request",
                status = "QUEUED",
                personIds = candidates.map { it.person.id },
                summary = "Queued ${candidates.size} candidate(s) for PC research",
            ),
        )
        return candidates.size
    }

    private fun extractBatchIdFromName(fileName: String): String =
        fileName.removePrefix("req_")
            .removePrefix("res_")
            .removePrefix("sync_")
            .substringBefore('.')
}
