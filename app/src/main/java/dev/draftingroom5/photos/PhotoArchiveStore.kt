package dev.draftingroom5.photos

import android.content.Context
import android.util.AtomicFile
import dev.draftingroom5.genealogy.DriveMailboxConfig
import dev.draftingroom5.genealogy.GenealogyAiKeyStore
import dev.draftingroom5.genealogy.GenealogyDriveCredentialStore
import java.io.File

/**
 * Durable local store for Photo Archive configuration, canonical index.json cache,
 * triage intake queue, and cached preview thumbnails / staged Takeout ZIP files.
 *
 * Reuses the app's existing Android Keystore-encrypted Google Drive OAuth config
 * and Gemini API key store so users only configure credentials once across workspaces.
 */
internal class PhotoArchiveStore(context: Context) {

    private val appContext = context.applicationContext
    private val rootDir = File(appContext.filesDir, "photo-archive")
    private val configFile = AtomicFile(File(rootDir, "config.json"))
    private val indexFile = AtomicFile(File(rootDir, "index.json"))
    private val queueFile = AtomicFile(File(rootDir, "intake-queue.json"))
    val thumbsDir = File(rootDir, "thumbs")
    val stagedZipsDir = File(appContext.cacheDir, "photo-takeout-zips")

    private val driveCreds = GenealogyDriveCredentialStore(appContext)
    private val geminiKeys = GenealogyAiKeyStore(appContext)

    fun loadConfig(): PhotoArchiveConfig = synchronized(ioLock) {
        if (!configFile.baseFile.exists()) return@synchronized defaultStarterConfig()
        runCatching {
            val raw = configFile.openRead().use { it.readBytes().toString(Charsets.UTF_8) }
            PhotoArchiveCodec.decodeConfig(raw)
        }.getOrElse { defaultStarterConfig() }
    }

    fun saveConfig(config: PhotoArchiveConfig): PhotoArchiveConfig = synchronized(ioLock) {
        writeAtomicText(configFile, PhotoArchiveCodec.encodeConfig(config))
        config
    }

    fun loadIndex(): PhotoArchiveIndex = synchronized(ioLock) {
        if (!indexFile.baseFile.exists()) return@synchronized PhotoArchiveIndex()
        runCatching {
            val raw = indexFile.openRead().use { it.readBytes().toString(Charsets.UTF_8) }
            PhotoArchiveCodec.decodeArchiveIndex(raw)
        }.getOrElse { PhotoArchiveIndex() }
    }

    fun saveIndex(index: PhotoArchiveIndex): PhotoArchiveIndex = synchronized(ioLock) {
        val stamped = index.copy(updatedAtMillis = System.currentTimeMillis())
        writeAtomicText(indexFile, PhotoArchiveCodec.encodeArchiveIndex(stamped))
        stamped
    }

    fun loadIntakeQueue(): List<PhotoIntakeItem> = synchronized(ioLock) {
        if (!queueFile.baseFile.exists()) return@synchronized emptyList()
        runCatching {
            val raw = queueFile.openRead().use { it.readBytes().toString(Charsets.UTF_8) }
            PhotoArchiveCodec.decodeIntakeQueue(raw)
        }.getOrElse { emptyList() }
    }

    fun saveIntakeQueue(items: List<PhotoIntakeItem>): List<PhotoIntakeItem> = synchronized(ioLock) {
        writeAtomicText(queueFile, PhotoArchiveCodec.encodeIntakeQueue(items))
        items
    }

    val context: Context
        get() = appContext

    fun driveCredentialStore(): GenealogyDriveCredentialStore = driveCreds

    fun hasDriveCredentials(): Boolean = driveCreds.load()?.hasAuth == true

    fun loadDriveCredentials(): DriveMailboxConfig? = driveCreds.load()

    fun saveDriveCredentials(config: DriveMailboxConfig): Boolean = driveCreds.save(config)

    fun importDriveCredentialsJson(rawJson: String): DriveMailboxConfig? = driveCreds.importFromJson(rawJson)

    fun clearDriveCredentials() = driveCreds.clear()

    fun hasGeminiKey(): Boolean = geminiKeys.hasKey()

    fun loadGeminiKey(): String? = geminiKeys.load()

    fun saveGeminiKey(key: String): Boolean = geminiKeys.save(key)

    fun clearGeminiKey() = geminiKeys.clear()

    fun thumbFileFor(sha256: String): File {
        thumbsDir.mkdirs()
        return File(thumbsDir, "${sha256.take(32)}.jpg")
    }

    fun stagedZipFileFor(zipKey: String): File {
        stagedZipsDir.mkdirs()
        val safeName = zipKey.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
        return File(stagedZipsDir, "$safeName.zip")
    }

    fun cleanupStagedZip(zipKey: String) {
        runCatching { stagedZipFileFor(zipKey).delete() }
    }

    private fun defaultStarterConfig(): PhotoArchiveConfig = PhotoArchiveConfig(
        archiveTarget = ArchiveStorageTarget(
            locationKind = PhotoLocationKind.GOOGLE_DRIVE_FOLDER,
            folderRef = "",
            folderName = "Family Photos Archive",
        ),
        sources = listOf(
            PhotoIntakeSource(
                id = "source-shared-family",
                label = "Shared Family (Seed)",
                locationKind = PhotoLocationKind.GOOGLE_DRIVE_FOLDER,
                mode = PhotoSourceMode.BULK_ARCHIVE,
                startDateIso = "",
            ),
            PhotoIntakeSource(
                id = "source-mine",
                label = "My Photos",
                locationKind = PhotoLocationKind.GOOGLE_DRIVE_FOLDER,
                mode = PhotoSourceMode.TRIAGE,
                startDateIso = "",
            ),
            PhotoIntakeSource(
                id = "source-wife",
                label = "Wife's Photos",
                locationKind = PhotoLocationKind.GOOGLE_DRIVE_FOLDER,
                mode = PhotoSourceMode.TRIAGE,
                startDateIso = "",
            ),
        ),
    )

    private fun writeAtomicText(target: AtomicFile, text: String) {
        check(target.baseFile.parentFile!!.let { it.exists() || it.mkdirs() }) {
            "Could not create photo archive directory."
        }
        val out = target.startWrite()
        try {
            out.write(text.toByteArray(Charsets.UTF_8))
            target.finishWrite(out)
        } catch (err: Exception) {
            target.failWrite(out)
            throw err
        }
    }

    companion object {
        private val ioLock = Any()

        @Volatile
        private var instance: PhotoArchiveStore? = null

        fun get(context: Context): PhotoArchiveStore = instance ?: synchronized(this) {
            instance ?: PhotoArchiveStore(context.applicationContext).also { instance = it }
        }
    }
}
