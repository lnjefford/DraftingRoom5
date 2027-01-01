package dev.draftingroom5.photos

import android.content.Intent
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CollectionsBookmark
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.draftingroom5.AppUpdateStatus
import dev.draftingroom5.AppWorkspace
import dev.draftingroom5.AutomaticBackupStatus
import dev.draftingroom5.BrandTitle
import dev.draftingroom5.BuildConfig
import dev.draftingroom5.DraftingRoom5Theme
import dev.draftingroom5.SharedAppSettingsBus
import dev.draftingroom5.SharedAppSettingsDialog
import dev.draftingroom5.UpdateSettingsPresentation
import dev.draftingroom5.WorkspaceDrawer
import dev.draftingroom5.genealogy.extractDriveFolderId
import dev.draftingroom5.sharedSettingsSummary
import dev.draftingroom5.updateSettingsPresentation
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private enum class PhotoTab(val label: String, val icon: ImageVector) {
    PHOTOS("Photos", Icons.Default.PhotoLibrary),
    ALBUMS("Albums", Icons.Default.CollectionsBookmark),
    MEMORIES("Memories", Icons.Default.AutoAwesome),
    REVIEW("Review", Icons.Default.Checklist),
}

private enum class ReviewSubMode(val label: String) {
    UNDATED("Needs Date"),
    TAKEOUT("Takeout Triage"),
}

private data class LightboxRequest(
    val photos: List<ArchivedPhotoRecord>,
    val initialIndex: Int,
)

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun PhotoArchiveWorkspaceScreen(
    onSwitchWorkspace: (AppWorkspace) -> Unit,
    onOpenGenealogyPerson: (String) -> Unit = {},
    updatePresentation: UpdateSettingsPresentation = updateSettingsPresentation(AppUpdateStatus(), false, null, BuildConfig.VERSION_NAME),
    onUpdate: () -> Unit = {},
    backupStatus: AutomaticBackupStatus = AutomaticBackupStatus(),
    backupActionMessage: String? = null,
    onAutomaticBackupChange: (Boolean) -> Unit = {},
    onBackUpNow: () -> Unit = {},
    onRestoreLatest: () -> Unit = {},
    onOpenBackupSettings: () -> Unit = {},
) {
    val context = LocalContext.current
    val store = remember { PhotoArchiveStore.get(context) }
    val engine = remember { PhotoArchiveEngine(context, store) }
    val scope = rememberCoroutineScope()
    val keyboardController = LocalSoftwareKeyboardController.current

    var activeTab by rememberSaveable { mutableStateOf(PhotoTab.PHOTOS) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var openAlbumId by rememberSaveable { mutableStateOf<String?>(null) }
    var libraryYearFilter by rememberSaveable { mutableStateOf<Int?>(null) }
    var reviewSubMode by rememberSaveable { mutableStateOf(ReviewSubMode.UNDATED) }

    var config by remember { mutableStateOf(store.loadConfig()) }
    var archiveIndex by remember { mutableStateOf(store.loadIndex()) }
    var intakeQueue by remember { mutableStateOf(store.loadIntakeQueue()) }
    var hasDriveCreds by remember { mutableStateOf(store.hasDriveCredentials()) }
    var hasGeminiKey by remember { mutableStateOf(store.hasGeminiKey()) }

    val sharedSettingsRev = SharedAppSettingsBus.revision
    LaunchedEffect(sharedSettingsRev) {
        hasDriveCreds = store.hasDriveCredentials()
        hasGeminiKey = store.hasGeminiKey()
        if (hasDriveCreds) PhotoThumbnailLoader.clearFailedCache()
    }

    var busyMessage by remember { mutableStateOf<String?>(null) }
    var bannerMessage by remember { mutableStateOf<String?>(null) }
    var aiAlbumSuggestions by remember { mutableStateOf<List<AiAlbumSuggestion>>(emptyList()) }
    var archiveAlbumSuggestions by remember { mutableStateOf<List<AiAlbumSuggestion>>(emptyList()) }
    var showAiAlbumSuggestionsDialog by remember { mutableStateOf(false) }
    var showAiPromptAlbumDialog by remember { mutableStateOf(false) }
    var aiPromptProposal by remember { mutableStateOf<AiAlbumSuggestion?>(null) }
    var aiPromptBusy by remember { mutableStateOf(false) }
    var aiDateEstimates by remember { mutableStateOf<Map<String, AiDateEstimate>>(emptyMap()) }

    // Search & Ask AI state (top bar, matching Genealogy)
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchResult by remember { mutableStateOf<PhotoArchiveSearchAnswer?>(null) }
    var searchBusy by remember { mutableStateOf(false) }

    // Overlays & dialogs
    var lightboxRequest by remember { mutableStateOf<LightboxRequest?>(null) }
    var showSharedAppSettings by remember { mutableStateOf(false) }
    var editingIntakeItem by remember { mutableStateOf<PhotoIntakeItem?>(null) }
    var editingArchivedPhoto by remember { mutableStateOf<ArchivedPhotoRecord?>(null) }
    var editingPhotoPrefillDate by remember { mutableStateOf("") }
    var editingSource by remember { mutableStateOf<PhotoIntakeSource?>(null) }
    var showNewAlbumDialog by remember { mutableStateOf(false) }
    var pendingAddToAlbumPhotos by remember { mutableStateOf<List<ArchivedPhotoRecord>>(emptyList()) }
    var pendingBatchDatePhotos by remember { mutableStateOf<List<ArchivedPhotoRecord>>(emptyList()) }
    var showAddPhotosToOpenAlbum by remember { mutableStateOf(false) }
    var confirmDeleteAlbum by remember { mutableStateOf<PhotoAlbumRecord?>(null) }
    var showArchiveTargetDialog by remember { mutableStateOf(false) }
    var showTakeoutGuideDialog by remember { mutableStateOf(false) }
    var pendingLocalZipSourceId by remember { mutableStateOf<String?>(null) }

    fun reloadAll() {
        config = store.loadConfig()
        archiveIndex = store.loadIndex()
        intakeQueue = store.loadIntakeQueue()
        hasDriveCreds = store.hasDriveCredentials()
        hasGeminiKey = store.hasGeminiKey()
    }

    val localZipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val srcId = pendingLocalZipSourceId ?: return@rememberLauncherForActivityResult
        pendingLocalZipSourceId = null
        if (uri == null) return@rememberLauncherForActivityResult
        val name = resolveSafDisplayName(context, uri) ?: "takeout.zip"
        scope.launch {
            busyMessage = "Importing $name…"
            val report = engine.importLocalTakeoutZip(srcId, uri, name) { msg -> busyMessage = msg }
            busyMessage = null
            reloadAll()
            bannerMessage = formatScanReport(report)
            if (report.itemsQueued > 0) {
                settingsOpen = false
                activeTab = PhotoTab.REVIEW
                reviewSubMode = ReviewSubMode.TAKEOUT
            }
        }
    }

    val archiveFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            context.contentResolver.takePersistableUriPermission(uri, flags)
        }
        val displayName = resolveTreeDisplayName(uri)
        val updated = config.copy(
            archiveTarget = ArchiveStorageTarget(
                locationKind = PhotoLocationKind.DEVICE_FOLDER,
                folderRef = uri.toString(),
                folderName = displayName,
            ),
        )
        config = store.saveConfig(updated)
        bannerMessage = "Family Archive folder set to $displayName."
    }

    val sourceFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val target = editingSource ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        editingSource = target.copy(
            locationKind = PhotoLocationKind.DEVICE_FOLDER,
            folderRef = uri.toString(),
            folderName = resolveTreeDisplayName(uri),
        )
    }

    val runAiSearch: () -> Unit = {
        val q = searchQuery.trim()
        if (q.isNotBlank() && !searchBusy) {
            keyboardController?.hide()
            scope.launch {
                searchBusy = true
                searchResult = PhotoAiAssistant.searchArchive(context, archiveIndex, q)
                searchBusy = false
            }
        }
    }

    val undatedPhotos = remember(archiveIndex.photos) {
        archiveIndex.photos.filter { it.takenDateIso.isBlank() || it.takenAtMillis <= 0L }
            .sortedBy { it.originalFileName }
    }
    val reviewBadgeCount = intakeQueue.size + undatedPhotos.size

    val openAlbum = openAlbumId?.let { id -> archiveIndex.albums.firstOrNull { it.id == id } }

    BackHandler(enabled = settingsOpen || openAlbum != null || searchQuery.isNotBlank()) {
        when {
            settingsOpen -> settingsOpen = false
            openAlbum != null -> openAlbumId = null
            searchQuery.isNotBlank() -> {
                searchQuery = ""
                searchResult = null
            }
        }
    }

    WorkspaceDrawer(
        active = AppWorkspace.PHOTOS,
        onSelect = onSwitchWorkspace,
        updatePresentation = updatePresentation,
        onUpdate = onUpdate,
        backupStatus = backupStatus,
        backupActionMessage = backupActionMessage,
        onAutomaticBackupChange = onAutomaticBackupChange,
        onBackUpNow = onBackUpNow,
        onRestoreLatest = onRestoreLatest,
        onOpenBackupSettings = onOpenBackupSettings,
    ) { openDrawer ->
        Scaffold(
            modifier = Modifier.fillMaxSize().background(PhotoBg),
            containerColor = PhotoBg,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = PhotoBg,
                        titleContentColor = PhotoIvory,
                        navigationIconContentColor = PhotoIvory,
                        actionIconContentColor = PhotoMuted,
                    ),
                    navigationIcon = {
                        when {
                            settingsOpen -> IconButton(onClick = { settingsOpen = false }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = PhotoIvory)
                            }
                            openAlbum != null -> IconButton(onClick = { openAlbumId = null }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to library", tint = PhotoIvory)
                            }
                            searchQuery.isNotBlank() -> IconButton(onClick = { searchQuery = ""; searchResult = null }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Exit search", tint = PhotoIvory)
                            }
                        }
                    },
                    title = {
                        when {
                            settingsOpen -> Text("Photos settings", color = PhotoIvory)
                            openAlbum != null -> Text(openAlbum.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = PhotoIvory)
                            searchQuery.isNotBlank() -> Text("Search & Ask AI", color = PhotoIvory)
                            else -> BrandTitle("Photos", onLogoClick = openDrawer, activeWorkspace = AppWorkspace.PHOTOS)
                        }
                    },
                    actions = {
                        if (!settingsOpen && openAlbum == null) {
                            IconButton(
                                enabled = busyMessage == null,
                                onClick = {
                                    scope.launch {
                                        busyMessage = "Syncing Family Archive index.json…"
                                        val res = engine.syncIndexFromArchive()
                                        busyMessage = null
                                        reloadAll()
                                        bannerMessage = res.fold(
                                            onSuccess = {
                                                val word = if (it.photos.size == 1) "item" else "items"
                                                "Synced %,d archived $word.".format(Locale.US, it.photos.size)
                                            },
                                            onFailure = { it.message ?: "Sync failed." },
                                        )
                                    }
                                },
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = "Sync archive", tint = PhotoMuted)
                            }
                        }
                        if (!settingsOpen) {
                            IconButton(onClick = { settingsOpen = true }) {
                                Icon(Icons.Default.Settings, contentDescription = "Photos settings", tint = PhotoMuted)
                            }
                        }
                    },
                )
            },
            bottomBar = {
                if (!settingsOpen && openAlbum == null && searchQuery.isBlank()) {
                    NavigationBar(containerColor = PhotoBgDeep) {
                        PhotoTab.entries.forEach { tab ->
                            val selected = activeTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { activeTab = tab },
                                icon = {
                                    Box(contentAlignment = Alignment.Center) {
                                        Box(
                                            Modifier.size(46.dp).background(
                                                if (selected) PhotoAmber else Color.Transparent,
                                                CircleShape,
                                            ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(tab.icon, contentDescription = null, modifier = Modifier.size(24.dp))
                                        }
                                        if (tab == PhotoTab.REVIEW && reviewBadgeCount > 0) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .height(17.dp)
                                                    .clip(RoundedCornerShape(999.dp))
                                                    .background(if (selected) PhotoIvory else PhotoAmber)
                                                    .border(1.5.dp, PhotoBgDeep, RoundedCornerShape(999.dp))
                                                    .padding(horizontal = 5.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = if (reviewBadgeCount > 99) "99+" else reviewBadgeCount.toString(),
                                                    color = PhotoBgDeep,
                                                    fontSize = 10.sp,
                                                    lineHeight = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                            }
                                        }
                                    }
                                },
                                label = { Text(tab.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = PhotoBgDeep,
                                    selectedTextColor = PhotoAmber,
                                    indicatorColor = Color.Transparent,
                                    unselectedIconColor = PhotoMuted,
                                    unselectedTextColor = PhotoMuted,
                                ),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (busyMessage != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(PhotoSurfaceRaised)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = PhotoAmber)
                        Spacer(Modifier.width(12.dp))
                        Text(busyMessage!!, color = PhotoIvory, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (bannerMessage != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(PhotoAmber.copy(alpha = 0.14f))
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            bannerMessage!!,
                            color = PhotoIvory,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { bannerMessage = null }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = PhotoMuted, modifier = Modifier.size(16.dp))
                        }
                    }
                }

                when {
                    settingsOpen -> PhotosSettingsScreen(
                        config = config,
                        index = archiveIndex,
                        hasDriveCreds = hasDriveCreds,
                        hasGeminiKey = hasGeminiKey,
                        busy = busyMessage != null,
                        onOpenSharedAppSettings = { showSharedAppSettings = true },
                        onConfigureArchiveTarget = { showArchiveTargetDialog = true },
                        onSyncIndex = {
                            scope.launch {
                                busyMessage = "Syncing Family Archive index.json…"
                                val res = engine.syncIndexFromArchive()
                                busyMessage = null
                                reloadAll()
                                bannerMessage = res.fold(
                                    onSuccess = {
                                        val word = if (it.photos.size == 1) "item" else "items"
                                        "Synced %,d archived $word from your Family Archive.".format(Locale.US, it.photos.size)
                                    },
                                    onFailure = { it.message ?: "Sync failed." },
                                )
                            }
                        },
                        onAddSource = {
                            editingSource = PhotoIntakeSource(label = "New Takeout Source", mode = PhotoSourceMode.TRIAGE)
                        },
                        onEditSource = { editingSource = it },
                        onScanSource = { src ->
                            scope.launch {
                                val report = engine.scanSource(src.id) { msg -> busyMessage = msg }
                                busyMessage = null
                                reloadAll()
                                bannerMessage = formatScanReport(report)
                                if (report.itemsQueued > 0) {
                                    settingsOpen = false
                                    activeTab = PhotoTab.REVIEW
                                    reviewSubMode = ReviewSubMode.TAKEOUT
                                }
                            }
                        },
                        onImportZipForSource = { src ->
                            pendingLocalZipSourceId = src.id
                            localZipPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*"))
                        },
                        onTrashProcessedZips = { src ->
                            scope.launch {
                                busyMessage = "Moving processed Takeout ZIPs to Drive Trash…"
                                val res = engine.trashProcessedDriveZips(src.id)
                                busyMessage = null
                                reloadAll()
                                bannerMessage = res.fold(
                                    onSuccess = { n -> "Moved $n processed ${if (n == 1) "ZIP" else "ZIPs"} to Drive Trash." },
                                    onFailure = { it.message ?: "Could not trash processed ZIPs." },
                                )
                            }
                        },
                        onOpenTakeoutGuide = { showTakeoutGuideDialog = true },
                    )

                    openAlbum != null -> {
                        val albumPhotos = remember(archiveIndex.photos, openAlbum.id, openAlbum.photoIds) {
                            archiveIndex.photosInAlbum(openAlbum)
                        }
                        AlbumDetailScreen(
                            album = openAlbum,
                            photos = albumPhotos,
                            hasGeminiKey = hasGeminiKey,
                            busy = busyMessage != null,
                            onAddPhotos = { showAddPhotosToOpenAlbum = true },
                            onRemovePhotoFromAlbum = { photo ->
                                scope.launch {
                                    busyMessage = "Removing from ${openAlbum.title}…"
                                    val nextIndex = store.saveIndex(
                                        archiveIndex.removePhotosFromAlbum(openAlbum.id, listOf(photo.id)),
                                    )
                                    archiveIndex = nextIndex
                                    if (config.archiveTarget.isConfigured) {
                                        engine.pushIndexAndAlbumDocs(nextIndex, setOf(openAlbum.id))
                                    }
                                    busyMessage = null
                                    bannerMessage = "Removed ${photo.originalFileName} from ${openAlbum.title} (original stays in Photos/)."
                                }
                            },
                            onDeleteAlbum = { confirmDeleteAlbum = openAlbum },
                            onSaveNotesAndMeta = { title, location, tags, notes ->
                                scope.launch {
                                    busyMessage = "Saving album collection to Albums/…"
                                    val updatedAlbum = openAlbum.copy(
                                        title = title.trim().ifBlank { openAlbum.title },
                                        locationSummary = location.trim(),
                                        tags = tags,
                                        notesMarkdown = notes,
                                        isCurated = true,
                                        updatedAtMillis = System.currentTimeMillis(),
                                    )
                                    val nextIndex = store.saveIndex(
                                        archiveIndex.copy(
                                            albums = archiveIndex.albums.map { if (it.id == openAlbum.id) updatedAlbum else it },
                                            photos = archiveIndex.photos.map {
                                                if (it.albumId == openAlbum.id) it.copy(albumTitle = updatedAlbum.title) else it
                                            },
                                        ),
                                    )
                                    archiveIndex = nextIndex
                                    val syncRes = if (config.archiveTarget.isConfigured) {
                                        engine.pushIndexAndAlbumDocs(nextIndex, setOf(openAlbum.id))
                                    } else Result.success(Unit)
                                    busyMessage = null
                                    bannerMessage = syncRes.fold(
                                        onSuccess = { "Saved album notes and synced to Albums/ in Family Archive." },
                                        onFailure = { "Saved locally. Sync error: ${it.message}" },
                                    )
                                }
                            },
                            onAiDraftNotes = { quickNotes, onDrafted ->
                                scope.launch {
                                    busyMessage = "AI drafting album story notes…"
                                    val (draft, usedGemini) = PhotoAiAssistant.draftAlbumNotes(context, openAlbum, albumPhotos, quickNotes)
                                    busyMessage = null
                                    onDrafted(draft)
                                    bannerMessage = if (usedGemini) {
                                        "Drafted album notes with Gemini. Review and save when ready."
                                    } else {
                                        "Drafted notes locally. Add your Gemini API key in App Settings for richer stories."
                                    }
                                }
                            },
                            onAiTagAlbumPhotos = {
                                scope.launch {
                                    val members = albumPhotos.filter { it.caption.isBlank() }
                                    if (members.isEmpty()) {
                                        bannerMessage = "Every item in this album already has a caption."
                                        return@launch
                                    }
                                    val updatedList = archiveIndex.photos.toMutableList()
                                    var tagged = 0
                                    for ((idx, photo) in members.take(20).withIndex()) {
                                        busyMessage = "AI tagging ${idx + 1} of ${minOf(members.size, 20)}: ${photo.originalFileName}"
                                        val localThumb = PhotoThumbnailLoader.ensureDiskThumbnail(context, photo)?.absolutePath.orEmpty()
                                        val analysis = PhotoAiAssistant.analyzePhoto(
                                            context = context,
                                            thumbPath = localThumb,
                                            takenDateIso = photo.takenDateIso,
                                            locationLabel = photo.locationLabel,
                                            existingCaption = photo.caption,
                                            takeoutAlbumName = openAlbum.title,
                                        )
                                        val pos = updatedList.indexOfFirst { it.id == photo.id }
                                        if (pos >= 0) {
                                            updatedList[pos] = updatedList[pos].copy(
                                                caption = analysis.caption.ifBlank { updatedList[pos].caption },
                                                aiSummary = analysis.caption,
                                                tags = (updatedList[pos].tags + analysis.tags).distinct(),
                                                locationLabel = updatedList[pos].locationLabel.ifBlank { analysis.locationHint },
                                            )
                                            tagged++
                                        }
                                    }
                                    val nextIndex = store.saveIndex(archiveIndex.copy(photos = updatedList))
                                    archiveIndex = nextIndex
                                    if (config.archiveTarget.isConfigured) {
                                        busyMessage = "Syncing AI tags to Albums/ and index.json…"
                                        engine.pushIndexAndAlbumDocs(nextIndex, setOf(openAlbum.id))
                                    }
                                    busyMessage = null
                                    bannerMessage = "AI tagged $tagged ${if (tagged == 1) "item" else "items"} in ${openAlbum.title}."
                                }
                            },
                            onOpenLightbox = { idx -> lightboxRequest = LightboxRequest(albumPhotos, idx) },
                            onEditPhoto = { photo ->
                                editingPhotoPrefillDate = ""
                                editingArchivedPhoto = photo
                            },
                        )
                    }

                    else -> {
                        // Top Pill Search & Ask AI Bar (matching Genealogy)
                        if (archiveIndex.photos.isNotEmpty() || searchQuery.isNotBlank()) {
                            TextField(
                                value = searchQuery,
                                onValueChange = { next ->
                                    searchQuery = next
                                    searchResult = if (next.isBlank()) null else PhotoAiAssistant.localSearchArchive(archiveIndex, next)
                                },
                                placeholder = {
                                    Text(
                                        if (archiveIndex.photos.isNotEmpty()) {
                                            "Search %,d photos or ask AI…".format(Locale.US, archiveIndex.photos.size)
                                        } else {
                                            "Search photos or ask AI…"
                                        },
                                        color = PhotoMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = PhotoMuted) },
                                trailingIcon = {
                                    if (searchQuery.isNotEmpty()) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            IconButton(onClick = runAiSearch, enabled = !searchBusy) {
                                                if (searchBusy) {
                                                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = PhotoAmber)
                                                } else {
                                                    Icon(Icons.Default.AutoAwesome, contentDescription = "Ask AI", tint = PhotoAmber)
                                                }
                                            }
                                            IconButton(onClick = { searchQuery = ""; searchResult = null }) {
                                                Icon(Icons.Default.Clear, contentDescription = "Clear search", tint = PhotoMuted)
                                            }
                                        }
                                    }
                                },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { runAiSearch() }),
                                shape = RoundedCornerShape(999.dp),
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = PhotoSurface,
                                    unfocusedContainerColor = PhotoSurface,
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent,
                                    focusedTextColor = PhotoIvory,
                                    unfocusedTextColor = PhotoIvory,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 4.dp)
                                    .border(1.dp, PhotoBorder, RoundedCornerShape(999.dp)),
                            )
                        }

                        if (searchQuery.isNotBlank()) {
                            SearchResultsContent(
                                index = archiveIndex,
                                result = searchResult,
                                busy = searchBusy,
                                hasGeminiKey = hasGeminiKey,
                                onAskAi = runAiSearch,
                                onOpenAlbum = { albumId ->
                                    searchQuery = ""
                                    searchResult = null
                                    openAlbumId = albumId
                                },
                                onOpenLightbox = { list, idx -> lightboxRequest = LightboxRequest(list, idx) },
                            )
                        } else {
                            when (activeTab) {
                                PhotoTab.PHOTOS -> PhotosTimelineTabContent(
                                    index = archiveIndex,
                                    selectedYear = libraryYearFilter,
                                    undatedCount = undatedPhotos.size,
                                    onSelectYear = { libraryYearFilter = it },
                                    onOpenUndatedReview = {
                                        reviewSubMode = ReviewSubMode.UNDATED
                                        activeTab = PhotoTab.REVIEW
                                    },
                                    onOpenLightbox = { list, idx -> lightboxRequest = LightboxRequest(list, idx) },
                                    onAddSelectionToAlbum = { selected -> pendingAddToAlbumPhotos = selected },
                                    onBatchDateSelection = { selected -> pendingBatchDatePhotos = selected },
                                    onOpenSettings = { settingsOpen = true },
                                    onSyncArchive = {
                                        scope.launch {
                                            busyMessage = "Syncing index.json from Family Archive…"
                                            val res = engine.syncIndexFromArchive()
                                            busyMessage = null
                                            reloadAll()
                                            bannerMessage = res.fold(
                                                onSuccess = {
                                                    val word = if (it.photos.size == 1) "item" else "items"
                                                    "Synced %,d archived $word.".format(Locale.US, it.photos.size)
                                                },
                                                onFailure = { it.message ?: "Sync failed." },
                                            )
                                        }
                                    },
                                )

                                PhotoTab.ALBUMS -> AlbumsGridTabContent(
                                    index = archiveIndex,
                                    hasGeminiKey = hasGeminiKey,
                                    busy = busyMessage != null,
                                    onOpenAlbum = { openAlbumId = it },
                                    onNewAlbum = { showNewAlbumDialog = true },
                                    onAiSuggestAlbums = {
                                        scope.launch {
                                            busyMessage = "Finding standout trips, holidays, and events with AI…"
                                            val ideas = PhotoAiAssistant.suggestCuratedArchiveAlbums(context, archiveIndex)
                                            archiveAlbumSuggestions = ideas
                                            busyMessage = null
                                            showAiAlbumSuggestionsDialog = true
                                        }
                                    },
                                    onAiPromptAlbum = {
                                        aiPromptProposal = null
                                        showAiPromptAlbumDialog = true
                                    },
                                )

                                PhotoTab.MEMORIES -> MemoriesTabContent(
                                    index = archiveIndex,
                                    onOpenLightbox = { list, idx -> lightboxRequest = LightboxRequest(list, idx) },
                                    onOpenGenealogyPerson = onOpenGenealogyPerson,
                                    onJumpToYear = { year ->
                                        libraryYearFilter = year
                                        activeTab = PhotoTab.PHOTOS
                                    },
                                )

                                PhotoTab.REVIEW -> ReviewTabContent(
                                    subMode = reviewSubMode,
                                    onSelectSubMode = { reviewSubMode = it },
                                    intakeQueue = intakeQueue,
                                    undatedPhotos = undatedPhotos,
                                    aiDateEstimates = aiDateEstimates,
                                    hasGeminiKey = hasGeminiKey,
                                    sources = config.sources,
                                    suggestions = aiAlbumSuggestions,
                                    busy = busyMessage != null,
                                    onEstimateBatchWithAi = { batch ->
                                        scope.launch {
                                            val nextMap = aiDateEstimates.toMutableMap()
                                            var found = 0
                                            for ((idx, photo) in batch.withIndex()) {
                                                busyMessage = "AI Date Detective ${idx + 1} of ${batch.size}: ${photo.originalFileName}"
                                                val est = PhotoAiAssistant.estimateUndatedPhotoDate(context, photo, archiveIndex)
                                                if (est != null) {
                                                    nextMap[photo.id] = est
                                                    aiDateEstimates = nextMap.toMap()
                                                    found++
                                                }
                                            }
                                            busyMessage = null
                                            bannerMessage = if (found > 0) {
                                                "AI Date Detective estimated dates for $found of ${batch.size} ${if (batch.size == 1) "photo" else "photos"}."
                                            } else {
                                                "No strong date clues found for those items. Try opening them to set dates manually."
                                            }
                                        }
                                    },
                                    onEstimateSingleWithAi = { photo ->
                                        scope.launch {
                                            busyMessage = "AI Date Detective analyzing ${photo.originalFileName}…"
                                            val est = PhotoAiAssistant.estimateUndatedPhotoDate(context, photo, archiveIndex)
                                            busyMessage = null
                                            if (est != null) {
                                                aiDateEstimates = aiDateEstimates + (photo.id to est)
                                            } else {
                                                bannerMessage = "Could not estimate a date for ${photo.originalFileName}."
                                            }
                                        }
                                    },
                                    onAcceptSingleEstimate = { photo, est ->
                                        scope.launch {
                                            busyMessage = "Applying ${est.suggestedDateIso} to ${photo.originalFileName}…"
                                            val mergedTags = (photo.tags + est.suggestedTags).distinct()
                                            val mergedCaption = photo.caption.ifBlank { est.suggestedCaption }
                                            val res = engine.updateArchivedPhotoMetadataAndDate(
                                                photo = photo,
                                                newTakenDateIso = est.suggestedDateIso,
                                                caption = mergedCaption,
                                                location = photo.locationLabel,
                                                tags = mergedTags,
                                                people = photo.peopleTags,
                                                requestedAlbumId = "",
                                            )
                                            busyMessage = null
                                            res.fold(
                                                onSuccess = { nextIndex ->
                                                    archiveIndex = nextIndex
                                                    aiDateEstimates = aiDateEstimates - photo.id
                                                    bannerMessage = "Dated ${photo.originalFileName} to ${est.suggestedDateIso} and moved to Photos/."
                                                },
                                                onFailure = { err ->
                                                    bannerMessage = err.message ?: "Could not apply date."
                                                },
                                            )
                                        }
                                    },
                                    onAcceptHighConfidenceAll = { pairs ->
                                        scope.launch {
                                            var applied = 0
                                            var current = archiveIndex
                                            for ((idx, pair) in pairs.withIndex()) {
                                                val (photo, est) = pair
                                                busyMessage = "Applying ${idx + 1} of ${pairs.size}: ${photo.originalFileName} -> ${est.suggestedDateIso}"
                                                val res = engine.updateArchivedPhotoMetadataAndDate(
                                                    photo = photo,
                                                    newTakenDateIso = est.suggestedDateIso,
                                                    caption = photo.caption.ifBlank { est.suggestedCaption },
                                                    location = photo.locationLabel,
                                                    tags = (photo.tags + est.suggestedTags).distinct(),
                                                    people = photo.peopleTags,
                                                    requestedAlbumId = "",
                                                )
                                                res.onSuccess {
                                                    current = it
                                                    archiveIndex = it
                                                    aiDateEstimates = aiDateEstimates - photo.id
                                                    applied++
                                                }
                                            }
                                            busyMessage = null
                                            val word = if (applied == 1) "photo" else "photos"
                                            bannerMessage = "Applied AI dates to $applied high-confidence $word."
                                        }
                                    },
                                    onEditPhotoWithSuggestedDate = { photo, prefill ->
                                        editingPhotoPrefillDate = prefill
                                        editingArchivedPhoto = photo
                                    },
                                    onScanAllSources = {
                                        scope.launch {
                                            val configured = config.sources.filter { it.isConfigured }
                                            if (configured.isEmpty()) {
                                                bannerMessage = "Add your Takeout folders in Photos settings first."
                                                return@launch
                                            }
                                            val summaries = mutableListOf<String>()
                                            for (src in configured) {
                                                val rep = engine.scanSource(src.id) { msg -> busyMessage = msg }
                                                summaries.add(formatScanReport(rep))
                                            }
                                            busyMessage = null
                                            reloadAll()
                                            bannerMessage = summaries.joinToString(" ")
                                        }
                                    },
                                    onSetDecision = { itemId, decision ->
                                        intakeQueue = store.saveIntakeQueue(
                                            intakeQueue.map { if (it.id == itemId) it.copy(decision = decision) else it },
                                        )
                                    },
                                    onKeepAllPending = {
                                        intakeQueue = store.saveIntakeQueue(
                                            intakeQueue.map {
                                                if (it.decision == PhotoTriageDecision.PENDING) it.copy(decision = PhotoTriageDecision.KEEP) else it
                                            },
                                        )
                                    },
                                    onEditItem = { editingIntakeItem = it },
                                    onAiSuggestAlbums = {
                                        scope.launch {
                                            busyMessage = "Grouping items into suggested albums…"
                                            val result = PhotoAiAssistant.suggestAlbums(context, intakeQueue)
                                            aiAlbumSuggestions = result
                                            busyMessage = null
                                            bannerMessage = "Prepared ${result.size} album ${if (result.size == 1) "suggestion" else "suggestions"}."
                                        }
                                    },
                                    onApplyAlbumSuggestion = { sug ->
                                        val ids = sug.itemIds.toSet()
                                        intakeQueue = store.saveIntakeQueue(
                                            intakeQueue.map { item ->
                                                if (item.id in ids) {
                                                    item.copy(
                                                        suggestedAlbumTitle = sug.suggestedTitle,
                                                        assignedAlbumTitle = sug.suggestedTitle,
                                                        locationLabel = item.locationLabel.ifBlank { sug.locationHint },
                                                        aiTags = (item.aiTags + sug.tags).distinct(),
                                                    )
                                                } else item
                                            },
                                        )
                                        bannerMessage = "Applied album \"${sug.suggestedTitle}\" to ${ids.size} ${if (ids.size == 1) "item" else "items"}."
                                    },
                                    onAiTagItem = { item ->
                                        scope.launch {
                                            busyMessage = "Analyzing ${item.originalFileName} with Gemini…"
                                            val analysis = PhotoAiAssistant.analyzePhoto(
                                                context = context,
                                                thumbPath = item.cachedThumbPath,
                                                takenDateIso = item.takenDateIso,
                                                locationLabel = item.locationLabel,
                                                existingCaption = item.effectiveCaption,
                                                takeoutAlbumName = item.takeoutAlbumName,
                                            )
                                            intakeQueue = store.saveIntakeQueue(
                                                intakeQueue.map { cur ->
                                                    if (cur.id == item.id) {
                                                        cur.copy(
                                                            aiCaption = analysis.caption,
                                                            aiTags = analysis.tags,
                                                            locationLabel = cur.locationLabel.ifBlank { analysis.locationHint },
                                                        )
                                                    } else cur
                                                },
                                            )
                                            busyMessage = null
                                        }
                                    },
                                    onCommitDecisions = {
                                        scope.launch {
                                            val report = engine.commitTriagedDecisions { msg -> busyMessage = msg }
                                            busyMessage = null
                                            aiAlbumSuggestions = emptyList()
                                            reloadAll()
                                            bannerMessage = formatCommitReport(report)
                                        }
                                    },
                                    onOpenLightbox = { list, idx -> lightboxRequest = LightboxRequest(list, idx) },
                                    onBatchDateUndated = { selectedList, dateIso, albumTitle ->
                                        scope.launch {
                                            busyMessage = "Dating ${selectedList.size} ${if (selectedList.size == 1) "item" else "items"}…"
                                            val res = engine.batchUpdateUndatedPhotos(
                                                selectedPhotos = selectedList,
                                                newTakenDateIso = dateIso,
                                                optionalAlbumTitle = albumTitle,
                                                onProgress = { msg -> busyMessage = msg },
                                            )
                                            busyMessage = null
                                            res.fold(
                                                onSuccess = { (nextIndex, moved) ->
                                                    archiveIndex = nextIndex
                                                    val itemWord = if (moved == 1) "item" else "items"
                                                    bannerMessage = "Dated and moved $moved $itemWord to $dateIso."
                                                },
                                                onFailure = { err ->
                                                    bannerMessage = err.message ?: "Batch date update failed."
                                                },
                                            )
                                        }
                                    },
                                    onOpenSettings = { settingsOpen = true },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // ── Overlays & Dialogs ────────────────────────────────────────────────────

    lightboxRequest?.let { req ->
        PhotoLightboxDialog(
            photos = req.photos,
            initialIndex = req.initialIndex,
            engine = engine,
            onDismiss = { lightboxRequest = null },
            onEditPhoto = { photo ->
                lightboxRequest = null
                editingPhotoPrefillDate = ""
                editingArchivedPhoto = photo
            },
            onStatusMessage = { msg -> bannerMessage = msg },
        )
    }

    if (showSharedAppSettings) {
        DraftingRoom5Theme {
            SharedAppSettingsDialog(onDismiss = { showSharedAppSettings = false })
        }
    }

    if (pendingAddToAlbumPhotos.isNotEmpty()) {
        val targetPhotos = pendingAddToAlbumPhotos
        AddToAlbumPickerDialog(
            selectedCount = targetPhotos.size,
            curatedAlbums = archiveIndex.curatedAlbums(),
            onDismiss = { pendingAddToAlbumPhotos = emptyList() },
            onPickExistingAlbum = { album ->
                pendingAddToAlbumPhotos = emptyList()
                scope.launch {
                    busyMessage = "Adding to ${album.title}…"
                    val nextIndex = store.saveIndex(
                        archiveIndex.addPhotosToAlbum(album.id, targetPhotos.map { it.id }),
                    )
                    archiveIndex = nextIndex
                    if (config.archiveTarget.isConfigured) {
                        engine.pushIndexAndAlbumDocs(nextIndex, setOf(album.id))
                    }
                    busyMessage = null
                    val word = if (targetPhotos.size == 1) "photo" else "photos"
                    bannerMessage = "Added ${targetPhotos.size} $word to \"${album.title}\"."
                }
            },
            onCreateAndAddAlbum = { newTitle ->
                pendingAddToAlbumPhotos = emptyList()
                scope.launch {
                    busyMessage = "Creating album \"$newTitle\"…"
                    val dated = targetPhotos.filter { it.takenDateIso.isNotBlank() }.sortedBy { it.takenAtMillis }
                    val year = dated.firstOrNull()?.takenDateIso?.take(4)?.toIntOrNull() ?: LocalDate.now().year
                    val created = PhotoAlbumRecord(
                        title = newTitle,
                        folderName = PhotoArchiveCodec.buildAlbumFolderName(year, newTitle, dated.firstOrNull()?.takenDateIso.orEmpty()),
                        year = year,
                        startDateIso = dated.firstOrNull()?.takenDateIso.orEmpty(),
                        endDateIso = dated.lastOrNull()?.takenDateIso.orEmpty(),
                        isCurated = true,
                    )
                    val withAlbum = archiveIndex.copy(albums = archiveIndex.albums + created)
                    val nextIndex = store.saveIndex(withAlbum.addPhotosToAlbum(created.id, targetPhotos.map { it.id }))
                    archiveIndex = nextIndex
                    if (config.archiveTarget.isConfigured) {
                        engine.pushIndexAndAlbumDocs(nextIndex, setOf(created.id))
                    }
                    busyMessage = null
                    bannerMessage = "Created album \"$newTitle\" with ${targetPhotos.size} ${if (targetPhotos.size == 1) "item" else "items"}."
                }
            },
        )
    }

    if (pendingBatchDatePhotos.isNotEmpty()) {
        val targetPhotos = pendingBatchDatePhotos
        var dateInput by remember(targetPhotos) { mutableStateOf(targetPhotos.firstOrNull()?.takenDateIso.orEmpty()) }
        val valid = dateInput.isNotBlank() && PhotoArchiveCodec.parseStartDate(dateInput) != null
        AlertDialog(
            onDismissRequest = { pendingBatchDatePhotos = emptyList() },
            title = { Text("Set Date for ${targetPhotos.size} ${if (targetPhotos.size == 1) "Photo" else "Photos"}") },
            text = {
                OutlinedTextField(
                    value = dateInput,
                    onValueChange = { dateInput = it },
                    label = { Text("Capture date (YYYY-MM-DD)") },
                    isError = dateInput.isNotBlank() && !valid,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = valid,
                    onClick = {
                        pendingBatchDatePhotos = emptyList()
                        scope.launch {
                            busyMessage = "Updating capture date…"
                            val res = engine.batchUpdateUndatedPhotos(
                                selectedPhotos = targetPhotos,
                                newTakenDateIso = dateInput.trim(),
                                optionalAlbumTitle = "",
                                onProgress = { msg -> busyMessage = msg },
                            )
                            busyMessage = null
                            res.fold(
                                onSuccess = { (nextIndex, moved) ->
                                    archiveIndex = nextIndex
                                    bannerMessage = "Updated date to ${dateInput.trim()} for $moved ${if (moved == 1) "item" else "items"}."
                                },
                                onFailure = { err -> bannerMessage = err.message ?: "Date update failed." },
                            )
                        }
                    },
                ) { Text("Apply Date") }
            },
            dismissButton = { TextButton(onClick = { pendingBatchDatePhotos = emptyList() }) { Text("Cancel") } },
        )
    }

    if (showAddPhotosToOpenAlbum && openAlbum != null) {
        val existingIds = remember(archiveIndex.photos, openAlbum.id, openAlbum.photoIds) {
            archiveIndex.photosInAlbum(openAlbum).mapTo(HashSet()) { it.id }
        }
        PhotoPickerForAlbumDialog(
            albumTitle = openAlbum.title,
            allPhotos = archiveIndex.photos,
            alreadyInAlbumIds = existingIds,
            onDismiss = { showAddPhotosToOpenAlbum = false },
            onAddPhotos = { pickedIds ->
                showAddPhotosToOpenAlbum = false
                scope.launch {
                    busyMessage = "Adding ${pickedIds.size} ${if (pickedIds.size == 1) "photo" else "photos"} to ${openAlbum.title}…"
                    val nextIndex = store.saveIndex(archiveIndex.addPhotosToAlbum(openAlbum.id, pickedIds))
                    archiveIndex = nextIndex
                    if (config.archiveTarget.isConfigured) {
                        engine.pushIndexAndAlbumDocs(nextIndex, setOf(openAlbum.id))
                    }
                    busyMessage = null
                    bannerMessage = "Added ${pickedIds.size} ${if (pickedIds.size == 1) "item" else "items"} to ${openAlbum.title}."
                }
            },
        )
    }

    confirmDeleteAlbum?.let { albumToDelete ->
        AlertDialog(
            onDismissRequest = { confirmDeleteAlbum = null },
            title = { Text("Delete \"${albumToDelete.title}\"?") },
            text = {
                Text(
                    "This deletes only the album collection. Every photo and video stays safely organized by date in Photos/.",
                    color = PhotoMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDeleteAlbum = null
                        openAlbumId = null
                        scope.launch {
                            busyMessage = "Removing album collection…"
                            val nextIndex = store.saveIndex(archiveIndex.deleteAlbumCollection(albumToDelete.id))
                            archiveIndex = nextIndex
                            if (config.archiveTarget.isConfigured) {
                                engine.pushIndexAndAlbumDocs(nextIndex, emptySet())
                            }
                            busyMessage = null
                            bannerMessage = "Deleted album \"${albumToDelete.title}\" (photos kept in Photos/)."
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = PhotoRose, contentColor = PhotoBg),
                ) { Text("Delete Album") }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteAlbum = null }) { Text("Cancel") } },
        )
    }

    if (showAiAlbumSuggestionsDialog) {
        val photosById = remember(archiveIndex.photos) { archiveIndex.photos.associateBy { it.id } }
        AiAlbumSuggestionsDialog(
            suggestions = archiveAlbumSuggestions,
            photosById = photosById,
            onDismiss = { showAiAlbumSuggestionsDialog = false },
            onCreateFromSuggestion = { sug, chosenTitle ->
                scope.launch {
                    busyMessage = "Creating album \"$chosenTitle\"…"
                    val members = sug.itemIds.mapNotNull { photosById[it] }.sortedBy { it.takenAtMillis }
                    val dated = members.filter { it.takenDateIso.isNotBlank() }
                    val year = dated.firstOrNull()?.takenDateIso?.take(4)?.toIntOrNull() ?: LocalDate.now().year
                    val created = PhotoAlbumRecord(
                        title = chosenTitle,
                        folderName = PhotoArchiveCodec.buildAlbumFolderName(year, chosenTitle, dated.firstOrNull()?.takenDateIso.orEmpty()),
                        year = year,
                        startDateIso = dated.firstOrNull()?.takenDateIso.orEmpty(),
                        endDateIso = dated.lastOrNull()?.takenDateIso.orEmpty(),
                        locationSummary = sug.locationHint,
                        notesMarkdown = sug.summary,
                        tags = sug.tags,
                        isCurated = true,
                    )
                    val withAlbum = archiveIndex.copy(albums = archiveIndex.albums + created)
                    val nextIndex = store.saveIndex(withAlbum.addPhotosToAlbum(created.id, sug.itemIds))
                    archiveIndex = nextIndex
                    archiveAlbumSuggestions = archiveAlbumSuggestions.filterNot { it.id == sug.id }
                    if (config.archiveTarget.isConfigured) {
                        engine.pushIndexAndAlbumDocs(nextIndex, setOf(created.id))
                    }
                    busyMessage = null
                    bannerMessage = "Created album \"$chosenTitle\" (${sug.itemIds.size} ${if (sug.itemIds.size == 1) "item" else "items"})."
                }
            },
        )
    }

    if (showAiPromptAlbumDialog) {
        val photosById = remember(archiveIndex.photos) { archiveIndex.photos.associateBy { it.id } }
        AiPromptAlbumDialog(
            photosById = photosById,
            busy = aiPromptBusy,
            proposal = aiPromptProposal,
            onRunPrompt = { promptText ->
                scope.launch {
                    aiPromptBusy = true
                    aiPromptProposal = PhotoAiAssistant.createAlbumFromPrompt(context, archiveIndex, promptText)
                    aiPromptBusy = false
                    if (aiPromptProposal == null) {
                        bannerMessage = "No photos matched \"$promptText\". Try another year, season, holiday, or keyword."
                    }
                }
            },
            onDismiss = {
                showAiPromptAlbumDialog = false
                aiPromptProposal = null
            },
            onCreateAlbum = { title, summary, location, tags, photoIds ->
                showAiPromptAlbumDialog = false
                aiPromptProposal = null
                scope.launch {
                    busyMessage = "Creating album \"$title\"…"
                    val members = photoIds.mapNotNull { photosById[it] }.sortedBy { it.takenAtMillis }
                    val dated = members.filter { it.takenDateIso.isNotBlank() }
                    val year = dated.firstOrNull()?.takenDateIso?.take(4)?.toIntOrNull() ?: LocalDate.now().year
                    val created = PhotoAlbumRecord(
                        title = title,
                        folderName = PhotoArchiveCodec.buildAlbumFolderName(year, title, dated.firstOrNull()?.takenDateIso.orEmpty()),
                        year = year,
                        startDateIso = dated.firstOrNull()?.takenDateIso.orEmpty(),
                        endDateIso = dated.lastOrNull()?.takenDateIso.orEmpty(),
                        locationSummary = location,
                        notesMarkdown = summary,
                        tags = tags,
                        isCurated = true,
                    )
                    val withAlbum = archiveIndex.copy(albums = archiveIndex.albums + created)
                    val nextIndex = store.saveIndex(withAlbum.addPhotosToAlbum(created.id, photoIds))
                    archiveIndex = nextIndex
                    openAlbumId = created.id
                    if (config.archiveTarget.isConfigured) {
                        engine.pushIndexAndAlbumDocs(nextIndex, setOf(created.id))
                    }
                    busyMessage = null
                    bannerMessage = "Created album \"$title\" with ${photoIds.size} ${if (photoIds.size == 1) "item" else "items"}."
                }
            },
        )
    }

    editingIntakeItem?.let { item ->
        IntakeItemEditorDialog(
            item = item,
            existingAlbums = archiveIndex.curatedAlbums(),
            onDismiss = { editingIntakeItem = null },
            onSave = { albumTitle, caption, location, tags ->
                val matched = archiveIndex.curatedAlbums().firstOrNull { it.title.equals(albumTitle, ignoreCase = true) }
                intakeQueue = store.saveIntakeQueue(
                    intakeQueue.map { cur ->
                        if (cur.id == item.id) {
                            cur.copy(
                                assignedAlbumId = matched?.id.orEmpty(),
                                assignedAlbumTitle = albumTitle,
                                userCaption = caption,
                                locationLabel = location,
                                userTags = tags,
                                decision = PhotoTriageDecision.KEEP,
                            )
                        } else cur
                    },
                )
                editingIntakeItem = null
            },
        )
    }

    editingArchivedPhoto?.let { photo ->
        ArchivedPhotoEditorDialog(
            photo = photo,
            initialDateOverride = editingPhotoPrefillDate,
            albums = archiveIndex.curatedAlbums(),
            onDismiss = {
                editingArchivedPhoto = null
                editingPhotoPrefillDate = ""
            },
            onSave = { takenDateIso, caption, location, tags, people, newAlbumId ->
                scope.launch {
                    busyMessage = if (takenDateIso != photo.takenDateIso && takenDateIso.isNotBlank()) {
                        "Updating date & organizing ${photo.originalFileName}…"
                    } else {
                        "Saving photo metadata…"
                    }
                    val res = engine.updateArchivedPhotoMetadataAndDate(
                        photo = photo,
                        newTakenDateIso = takenDateIso,
                        caption = caption,
                        location = location,
                        tags = tags,
                        people = people,
                        requestedAlbumId = newAlbumId,
                    )
                    busyMessage = null
                    res.fold(
                        onSuccess = { nextIndex ->
                            archiveIndex = nextIndex
                            aiDateEstimates = aiDateEstimates - photo.id
                            if (openAlbumId != null && nextIndex.albums.none { it.id == openAlbumId }) {
                                openAlbumId = null
                            }
                            editingArchivedPhoto = null
                            editingPhotoPrefillDate = ""
                            bannerMessage = if (takenDateIso != photo.takenDateIso && takenDateIso.isNotBlank()) {
                                "Dated ${photo.originalFileName} to $takenDateIso and moved to Photos/."
                            } else {
                                "Updated metadata for ${photo.originalFileName}."
                            }
                        },
                        onFailure = { err ->
                            bannerMessage = err.message ?: "Could not update photo metadata."
                        },
                    )
                }
            },
        )
    }

    editingSource?.let { src ->
        SourceEditorDialog(
            source = src,
            onDismiss = { editingSource = null },
            onPickDeviceFolder = { sourceFolderPicker.launch(null) },
            onSave = { saved ->
                val exists = config.sources.any { it.id == saved.id }
                val nextSources = if (exists) config.sources.map { if (it.id == saved.id) saved else it } else config.sources + saved
                config = store.saveConfig(config.copy(sources = nextSources))
                editingSource = null
                bannerMessage = "Saved source \"${saved.label}\"."
            },
            onDelete = if (config.sources.any { it.id == src.id }) {
                {
                    config = store.saveConfig(config.copy(sources = config.sources.filterNot { it.id == src.id }))
                    editingSource = null
                    bannerMessage = "Removed source \"${src.label}\"."
                }
            } else null,
        )
    }

    if (showNewAlbumDialog) {
        NewAlbumDialog(
            onDismiss = { showNewAlbumDialog = false },
            onCreate = { title, year, location, notes ->
                val created = PhotoAlbumRecord(
                    title = title,
                    folderName = PhotoArchiveCodec.buildAlbumFolderName(year, title),
                    year = year,
                    locationSummary = location,
                    notesMarkdown = notes,
                    isCurated = true,
                )
                val nextIndex = store.saveIndex(archiveIndex.copy(albums = archiveIndex.albums + created))
                archiveIndex = nextIndex
                showNewAlbumDialog = false
                openAlbumId = created.id
                if (config.archiveTarget.isConfigured) {
                    scope.launch {
                        engine.pushIndexAndAlbumDocs(nextIndex, setOf(created.id))
                    }
                }
            },
        )
    }

    if (showArchiveTargetDialog) {
        ArchiveTargetDialog(
            current = config.archiveTarget,
            onDismiss = { showArchiveTargetDialog = false },
            onPickDeviceFolder = {
                showArchiveTargetDialog = false
                archiveFolderPicker.launch(null)
            },
            onSaveDrive = { rawRef, name ->
                val cleanId = extractDriveFolderId(rawRef)
                config = store.saveConfig(
                    config.copy(
                        archiveTarget = ArchiveStorageTarget(
                            locationKind = PhotoLocationKind.GOOGLE_DRIVE_FOLDER,
                            folderRef = cleanId,
                            folderName = name.ifBlank { "Family Photos Archive" },
                        ),
                    ),
                )
                showArchiveTargetDialog = false
                bannerMessage = "Family Archive Drive folder saved."
            },
        )
    }

    if (showTakeoutGuideDialog) {
        TakeoutWalkthroughDialog(onDismiss = { showTakeoutGuideDialog = false })
    }
}

// ── Album Detail Screen (Curated Collection View) ────────────────────────────

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun AlbumDetailScreen(
    album: PhotoAlbumRecord,
    photos: List<ArchivedPhotoRecord>,
    hasGeminiKey: Boolean,
    busy: Boolean,
    onAddPhotos: () -> Unit,
    onRemovePhotoFromAlbum: (ArchivedPhotoRecord) -> Unit,
    onDeleteAlbum: () -> Unit,
    onSaveNotesAndMeta: (title: String, location: String, tags: List<String>, notes: String) -> Unit,
    onAiDraftNotes: (quickNotes: String, onDrafted: (String) -> Unit) -> Unit,
    onAiTagAlbumPhotos: () -> Unit,
    onOpenLightbox: (Int) -> Unit,
    onEditPhoto: (ArchivedPhotoRecord) -> Unit,
) {
    var notesExpanded by remember(album.id) { mutableStateOf(false) }
    var manageMode by remember(album.id) { mutableStateOf(false) }
    var title by remember(album.id) { mutableStateOf(album.title) }
    var location by remember(album.id) { mutableStateOf(album.locationSummary) }
    var tagsText by remember(album.id) { mutableStateOf(album.tags.joinToString(", ")) }
    var notes by remember(album.id) { mutableStateOf(album.notesMarkdown) }

    val photoRows = remember(photos) { photos.chunked(3) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(PhotoSurface)
                    .border(1.dp, PhotoBorder, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(PhotoArchiveCodec.formatAlbumDateLabel(album), color = PhotoAmber, fontWeight = FontWeight.SemiBold)
                        val countWord = if (photos.size == 1) "item" else "items"
                        Text(
                            "${photos.size} $countWord · Albums/${PhotoArchiveCodec.albumCollectionBaseName(album)}.json",
                            color = PhotoMuted,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = onDeleteAlbum, enabled = !busy) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = "Delete album", tint = PhotoRose)
                    }
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !busy,
                        onClick = onAddPhotos,
                        colors = ButtonDefaults.buttonColors(containerColor = PhotoAmber, contentColor = PhotoBg),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add Photos", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = { notesExpanded = !notesExpanded },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(if (notesExpanded) "Hide Notes" else "Story & Notes", style = MaterialTheme.typography.labelMedium)
                    }
                    if (photos.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { manageMode = !manageMode },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text(if (manageMode) "Done Removing" else "Remove Items", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                if (!notesExpanded && album.notesMarkdown.isNotBlank()) {
                    Text(
                        album.notesMarkdown.trim(),
                        color = PhotoIvory.copy(alpha = 0.9f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (notesExpanded) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Album title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = location, onValueChange = { location = it }, label = { Text("Location") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = tagsText, onValueChange = { tagsText = it }, label = { Text("Tags (comma separated)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text("Album story & notes (.md)") }, minLines = 3, modifier = Modifier.fillMaxWidth())
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = !busy,
                            onClick = {
                                val parsedTags = tagsText.split(',').map { it.trim() }.filter { it.isNotBlank() }.distinct()
                                onSaveNotesAndMeta(title, location, parsedTags, notes)
                                notesExpanded = false
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = PhotoSage, contentColor = PhotoBg),
                        ) { Text("Save Notes") }
                        OutlinedButton(
                            enabled = !busy,
                            onClick = { onAiDraftNotes(notes) { drafted -> notes = drafted } },
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(if (hasGeminiKey) "AI Story" else "Draft")
                        }
                        OutlinedButton(
                            enabled = !busy && photos.isNotEmpty(),
                            onClick = onAiTagAlbumPhotos,
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("AI Tag Photos")
                        }
                    }
                }
            }
        }

        if (photos.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(PhotoSurface)
                        .border(1.dp, PhotoBorder, RoundedCornerShape(14.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("No photos in this album yet", fontWeight = FontWeight.SemiBold, color = PhotoIvory)
                    Text(
                        "Tap Add Photos above to pick photos from your chronological library. Adding photos to an album never duplicates files.",
                        color = PhotoMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        } else {
            items(photoRows.size) { rowIdx ->
                val rowPhotos = photoRows[rowIdx]
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    rowPhotos.forEachIndexed { colIdx, photo ->
                        val globalIdx = rowIdx * 3 + colIdx
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .aspectRatio(1f),
                        ) {
                            PhotoThumbBox(
                                thumbPath = photo.cachedThumbPath,
                                mediaType = photo.mediaType,
                                fileRef = photo.archiveFileRef,
                                sha256 = photo.sha256,
                                cornerRadius = 0.dp,
                                showBorder = false,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clickable {
                                        if (manageMode) onRemovePhotoFromAlbum(photo)
                                        else onOpenLightbox(globalIdx)
                                    },
                            )
                            if (manageMode) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(6.dp)
                                        .size(24.dp)
                                        .clip(CircleShape)
                                        .background(PhotoRose)
                                        .clickable { onRemovePhotoFromAlbum(photo) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Remove from album", tint = PhotoBg, modifier = Modifier.size(14.dp))
                                }
                            } else if (photo.takenDateIso.isBlank()) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(4.dp)
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(PhotoAmber)
                                        .clickable { onEditPhoto(photo) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Default.CalendarMonth, contentDescription = "Set date", tint = PhotoBg, modifier = Modifier.size(13.dp))
                                }
                            }
                        }
                    }
                    repeat(3 - rowPhotos.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

// ── Tab 2: Memories (On This Day, Interactive Photo Map, People & Tree, Years) ─

@Composable
private fun MemoriesTabContent(
    index: PhotoArchiveIndex,
    onOpenLightbox: (List<ArchivedPhotoRecord>, Int) -> Unit,
    onOpenGenealogyPerson: (String) -> Unit,
    onJumpToYear: (Int) -> Unit,
) {
    val (onThisDayTitle, onThisDayPhotos) = remember(index.photos) {
        PhotoArchiveCodec.findOnThisDayMemories(index.photos)
    }
    val mapClusters = remember(index.photos) {
        PhotoArchiveCodec.clusterGpsPhotos(index.photos)
    }
    val people = remember(index.photos) {
        PhotoArchiveCodec.buildPeopleDirectory(index.photos)
    }
    val yearSummaries = remember(index) {
        PhotoArchiveCodec.buildYearSummaries(index)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. On This Day / Highlights
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(PhotoSurface)
                    .border(1.dp, PhotoAmber.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = PhotoAmber, modifier = Modifier.size(18.dp))
                    Text(onThisDayTitle, fontWeight = FontWeight.Bold, color = PhotoIvory)
                }
                if (onThisDayPhotos.isEmpty()) {
                    Text(
                        "Sync your Family Archive to see flashbacks from this day across the years.",
                        color = PhotoMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(onThisDayPhotos.take(20), key = { it.id }) { photo ->
                            val idx = onThisDayPhotos.indexOf(photo)
                            Column(
                                modifier = Modifier
                                    .width(104.dp)
                                    .clickable { onOpenLightbox(onThisDayPhotos, idx.coerceAtLeast(0)) },
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                PhotoThumbBox(
                                    thumbPath = photo.cachedThumbPath,
                                    mediaType = photo.mediaType,
                                    fileRef = photo.archiveFileRef,
                                    sha256 = photo.sha256,
                                    modifier = Modifier.size(104.dp),
                                )
                                Text(
                                    photo.takenDateIso.take(4).ifBlank { "Memory" },
                                    color = PhotoAmber,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    photo.caption.ifBlank { photo.albumTitle },
                                    color = PhotoMuted,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2. Interactive Family Photo Map (osmdroid)
        item {
            PhotoArchiveMapCard(
                clusters = mapClusters,
                onOpenLightbox = onOpenLightbox,
            )
        }

        // 3. People Browser + Genealogy Tree Cross-Links
        item {
            PhotoPeopleSection(
                people = people,
                onOpenLightbox = onOpenLightbox,
                onOpenGenealogyPerson = onOpenGenealogyPerson,
            )
        }

        // 4. Year in Review timeline
        if (yearSummaries.isNotEmpty()) {
            item {
                Text("Year in Review", fontWeight = FontWeight.Bold, color = PhotoIvory, modifier = Modifier.padding(top = 4.dp))
            }
            items(yearSummaries, key = { it.year }) { summary ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(PhotoSurface)
                        .border(1.dp, PhotoBorder, RoundedCornerShape(14.dp))
                        .clickable { onJumpToYear(summary.year) }
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PhotoThumbBox(
                        thumbPath = summary.coverPhoto?.cachedThumbPath.orEmpty(),
                        mediaType = summary.coverPhoto?.mediaType ?: PhotoMediaType.PHOTO,
                        fileRef = summary.coverPhoto?.archiveFileRef.orEmpty(),
                        sha256 = summary.coverPhoto?.sha256.orEmpty(),
                        modifier = Modifier.size(64.dp),
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(summary.year.toString(), fontWeight = FontWeight.Bold, color = PhotoAmber, style = MaterialTheme.typography.titleMedium)
                        val photoWord = if (summary.photoCount == 1) "photo" else "photos"
                        val videoWord = if (summary.videoCount == 1) "video" else "videos"
                        val albumWord = if (summary.albumCount == 1) "album" else "albums"
                        Text(
                            "${summary.photoCount} $photoWord · ${summary.videoCount} $videoWord · ${summary.albumCount} $albumWord",
                            color = PhotoMuted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (summary.topAlbums.isNotEmpty()) {
                            Text(
                                summary.topAlbums.joinToString(" · "),
                                color = PhotoIvory.copy(alpha = 0.8f),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Icon(Icons.Default.ChevronRight, contentDescription = null, tint = PhotoMuted)
                }
            }
        }
    }
}

// ── Tab 4: Review (AI Date Detective + Takeout Triage) ───────────────────────

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun ReviewTabContent(
    subMode: ReviewSubMode,
    onSelectSubMode: (ReviewSubMode) -> Unit,
    intakeQueue: List<PhotoIntakeItem>,
    undatedPhotos: List<ArchivedPhotoRecord>,
    aiDateEstimates: Map<String, AiDateEstimate>,
    hasGeminiKey: Boolean,
    sources: List<PhotoIntakeSource>,
    suggestions: List<AiAlbumSuggestion>,
    busy: Boolean,
    onEstimateBatchWithAi: (List<ArchivedPhotoRecord>) -> Unit,
    onEstimateSingleWithAi: (ArchivedPhotoRecord) -> Unit,
    onAcceptSingleEstimate: (ArchivedPhotoRecord, AiDateEstimate) -> Unit,
    onAcceptHighConfidenceAll: (List<Pair<ArchivedPhotoRecord, AiDateEstimate>>) -> Unit,
    onEditPhotoWithSuggestedDate: (ArchivedPhotoRecord, String) -> Unit,
    onScanAllSources: () -> Unit,
    onSetDecision: (String, PhotoTriageDecision) -> Unit,
    onKeepAllPending: () -> Unit,
    onEditItem: (PhotoIntakeItem) -> Unit,
    onAiSuggestAlbums: () -> Unit,
    onApplyAlbumSuggestion: (AiAlbumSuggestion) -> Unit,
    onAiTagItem: (PhotoIntakeItem) -> Unit,
    onCommitDecisions: () -> Unit,
    onOpenLightbox: (List<ArchivedPhotoRecord>, Int) -> Unit,
    onBatchDateUndated: (List<ArchivedPhotoRecord>, String, String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = subMode == ReviewSubMode.UNDATED,
                onClick = { onSelectSubMode(ReviewSubMode.UNDATED) },
                label = { Text("Needs Date (${undatedPhotos.size})") },
            )
            FilterChip(
                selected = subMode == ReviewSubMode.TAKEOUT,
                onClick = { onSelectSubMode(ReviewSubMode.TAKEOUT) },
                label = { Text("Takeout Triage (${intakeQueue.size})") },
            )
        }

        when (subMode) {
            ReviewSubMode.UNDATED -> AiDateDetectiveNeedsDateBody(
                undatedPhotos = undatedPhotos,
                estimates = aiDateEstimates,
                hasGeminiKey = hasGeminiKey,
                busy = busy,
                onEstimateBatchWithAi = onEstimateBatchWithAi,
                onEstimateSingleWithAi = onEstimateSingleWithAi,
                onAcceptSingleEstimate = onAcceptSingleEstimate,
                onAcceptHighConfidenceAll = onAcceptHighConfidenceAll,
                onEditPhotoWithSuggestedDate = onEditPhotoWithSuggestedDate,
                onOpenLightbox = onOpenLightbox,
                onBatchDateUndated = onBatchDateUndated,
            )

            ReviewSubMode.TAKEOUT -> TakeoutTriageBody(
                queue = intakeQueue,
                sources = sources,
                suggestions = suggestions,
                busy = busy,
                onScanAllSources = onScanAllSources,
                onSetDecision = onSetDecision,
                onKeepAllPending = onKeepAllPending,
                onEditItem = onEditItem,
                onAiSuggestAlbums = onAiSuggestAlbums,
                onApplyAlbumSuggestion = onApplyAlbumSuggestion,
                onAiTagItem = onAiTagItem,
                onCommitDecisions = onCommitDecisions,
                onOpenSettings = onOpenSettings,
            )
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun TakeoutTriageBody(
    queue: List<PhotoIntakeItem>,
    sources: List<PhotoIntakeSource>,
    suggestions: List<AiAlbumSuggestion>,
    busy: Boolean,
    onScanAllSources: () -> Unit,
    onSetDecision: (String, PhotoTriageDecision) -> Unit,
    onKeepAllPending: () -> Unit,
    onEditItem: (PhotoIntakeItem) -> Unit,
    onAiSuggestAlbums: () -> Unit,
    onApplyAlbumSuggestion: (AiAlbumSuggestion) -> Unit,
    onAiTagItem: (PhotoIntakeItem) -> Unit,
    onCommitDecisions: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val keepCount = queue.count { it.decision == PhotoTriageDecision.KEEP }
    val skipCount = queue.count { it.decision == PhotoTriageDecision.SKIP }
    val pendingCount = queue.count { it.decision == PhotoTriageDecision.PENDING }
    var filterMode by remember { mutableStateOf("ALL") }

    val filtered = remember(queue, filterMode) {
        when (filterMode) {
            "PENDING" -> queue.filter { it.decision == PhotoTriageDecision.PENDING }
            "KEEP" -> queue.filter { it.decision == PhotoTriageDecision.KEEP }
            "SKIP" -> queue.filter { it.decision == PhotoTriageDecision.SKIP }
            else -> queue
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(PhotoSurface)
                    .border(1.dp, PhotoBorder, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Incoming Takeout Queue", fontWeight = FontWeight.Bold, color = PhotoIvory)
                        Text(
                            if (queue.isEmpty()) "No incoming Takeout items waiting for review"
                            else "$pendingCount undecided · $keepCount kept · $skipCount skipped",
                            color = PhotoMuted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    OutlinedButton(enabled = !busy, onClick = onScanAllSources) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Scan")
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (queue.isNotEmpty()) {
                        OutlinedButton(enabled = !busy, onClick = onAiSuggestAlbums) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("AI Organize")
                        }
                    }
                    if (pendingCount > 0) {
                        OutlinedButton(enabled = !busy, onClick = onKeepAllPending) {
                            Text("Keep All ($pendingCount)")
                        }
                    }
                    if (keepCount > 0 || skipCount > 0) {
                        Button(
                            enabled = !busy,
                            onClick = onCommitDecisions,
                            colors = ButtonDefaults.buttonColors(containerColor = PhotoSage, contentColor = PhotoBg),
                        ) {
                            val keepWord = if (keepCount == 1) "Keeper" else "Keepers"
                            val label = when {
                                keepCount > 0 && skipCount > 0 -> "Archive $keepCount & Skip $skipCount"
                                keepCount > 0 -> "Archive $keepCount $keepWord"
                                else -> "Clear $skipCount Skipped"
                            }
                            Text(label)
                        }
                    }
                }
            }
        }

        if (suggestions.isNotEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(PhotoSurfaceRaised)
                        .border(1.dp, PhotoAmber.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Suggested Albums", fontWeight = FontWeight.Bold, color = PhotoAmber)
                    suggestions.forEach { sug ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(PhotoSurface)
                                .padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(sug.suggestedTitle, fontWeight = FontWeight.SemiBold, color = PhotoIvory)
                                Text(
                                    "${sug.itemIds.size} ${if (sug.itemIds.size == 1) "item" else "items"} · ${sug.dateRangeLabel}",
                                    color = PhotoMuted,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            TextButton(onClick = { onApplyAlbumSuggestion(sug) }) { Text("Apply") }
                        }
                    }
                }
            }
        }

        if (queue.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf("ALL" to "All (${queue.size})", "PENDING" to "Undecided ($pendingCount)", "KEEP" to "Keep ($keepCount)", "SKIP" to "Skip ($skipCount)")
                        .forEach { (key, label) ->
                            FilterChip(selected = filterMode == key, onClick = { filterMode = key }, label = { Text(label) })
                        }
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(PhotoSurface)
                        .border(1.dp, PhotoBorder, RoundedCornerShape(14.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val configuredCount = sources.count { it.isConfigured }
                    Text(
                        if (configuredCount == 0) "No Takeout folders linked yet" else "All caught up!",
                        fontWeight = FontWeight.Bold,
                        color = PhotoIvory,
                    )
                    Text(
                        if (configuredCount == 0) {
                            "Open Photos settings (gear icon) to link your Takeout folders and start date cutoffs."
                        } else {
                            "Tap Scan above whenever a new bi-monthly Google Takeout lands in Drive."
                        },
                        color = PhotoMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (configuredCount == 0) {
                        OutlinedButton(onClick = onOpenSettings) { Text("Open Photos Settings") }
                    }
                }
            }
        } else {
            items(filtered, key = { it.id }) { item ->
                IntakeTriageCard(
                    item = item,
                    busy = busy,
                    onKeep = { onSetDecision(item.id, PhotoTriageDecision.KEEP) },
                    onSkip = { onSetDecision(item.id, PhotoTriageDecision.SKIP) },
                    onEdit = { onEditItem(item) },
                    onAiTag = { onAiTagItem(item) },
                )
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun IntakeTriageCard(
    item: PhotoIntakeItem,
    busy: Boolean,
    onKeep: () -> Unit,
    onSkip: () -> Unit,
    onEdit: () -> Unit,
    onAiTag: () -> Unit,
) {
    val borderColor = when (item.decision) {
        PhotoTriageDecision.KEEP -> PhotoSage
        PhotoTriageDecision.SKIP -> PhotoRose.copy(alpha = 0.6f)
        PhotoTriageDecision.PENDING -> PhotoBorder
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(PhotoSurface)
            .border(1.5.dp, borderColor, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
            PhotoThumbBox(
                thumbPath = item.cachedThumbPath,
                mediaType = item.mediaType,
                sha256 = item.sha256,
                modifier = Modifier.size(88.dp),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SmallBadge(item.sourceLabel, PhotoAmber.copy(alpha = 0.2f), PhotoAmber)
                    Text(item.takenDateIso.ifBlank { "Undated" }, color = PhotoMuted, style = MaterialTheme.typography.labelSmall)
                    if (item.latitude != null) {
                        Icon(Icons.Default.LocationOn, contentDescription = "Has GPS", tint = PhotoSage, modifier = Modifier.size(14.dp))
                    }
                }
                Text(item.originalFileName, color = PhotoIvory, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val albumLabel = item.assignedAlbumTitle.ifBlank { item.suggestedAlbumTitle.ifBlank { item.takeoutAlbumName } }
                if (albumLabel.isNotBlank()) {
                    Text("Album: $albumLabel", color = PhotoSage, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (item.effectiveCaption.isNotBlank()) {
                    Text(item.effectiveCaption, color = PhotoIvory.copy(alpha = 0.88f), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                enabled = !busy,
                onClick = onKeep,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (item.decision == PhotoTriageDecision.KEEP) PhotoSage else PhotoSurfaceRaised,
                    contentColor = if (item.decision == PhotoTriageDecision.KEEP) PhotoBg else PhotoIvory,
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Keep")
            }
            OutlinedButton(
                enabled = !busy,
                onClick = onSkip,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp), tint = PhotoRose)
                Spacer(Modifier.width(4.dp))
                Text("Skip", color = if (item.decision == PhotoTriageDecision.SKIP) PhotoRose else PhotoIvory)
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onAiTag, enabled = !busy) {
                Icon(Icons.Default.AutoAwesome, contentDescription = "AI tag & caption", tint = PhotoAmber)
            }
            IconButton(onClick = onEdit, enabled = !busy) {
                Icon(Icons.Default.Edit, contentDescription = "Edit album and notes", tint = PhotoMuted)
            }
        }
    }
}

// ── Search Results Body (inline under pill Search bar, matching Genealogy) ────

@Composable
private fun SearchResultsContent(
    index: PhotoArchiveIndex,
    result: PhotoArchiveSearchAnswer?,
    busy: Boolean,
    hasGeminiKey: Boolean,
    onAskAi: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onOpenLightbox: (List<ArchivedPhotoRecord>, Int) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (busy) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = PhotoAmber)
                    Text("Asking Gemini across your Family Archive…", color = PhotoMuted)
                }
            }
        }
        if (result != null) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(PhotoSurfaceRaised)
                        .border(1.dp, PhotoAmber.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(if (result.usedGemini) "Gemini Answer" else "Instant Matches", color = PhotoAmber, fontWeight = FontWeight.Bold)
                        if (!result.usedGemini && hasGeminiKey && !busy) {
                            TextButton(onClick = onAskAi) { Text("Ask AI") }
                        }
                    }
                    Text(result.answer, color = PhotoIvory, style = MaterialTheme.typography.bodyMedium)
                }
            }

            val matchedAlbums = result.matchedAlbumIds.mapNotNull { id -> index.albums.firstOrNull { it.id == id } }
            if (matchedAlbums.isNotEmpty()) {
                item { Text("Matching Albums", fontWeight = FontWeight.SemiBold, color = PhotoIvory) }
                items(matchedAlbums, key = { it.id }) { album ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(PhotoSurface)
                            .border(1.dp, PhotoBorder, RoundedCornerShape(12.dp))
                            .clickable { onOpenAlbum(album.id) }
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(album.title, color = PhotoIvory, fontWeight = FontWeight.SemiBold)
                            Text(PhotoArchiveCodec.formatAlbumDateLabel(album), color = PhotoMuted, style = MaterialTheme.typography.labelSmall)
                        }
                        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = PhotoMuted)
                    }
                }
            }

            val matchedPhotos = result.matchedPhotoIds.mapNotNull { id -> index.photos.firstOrNull { it.id == id } }
            if (matchedPhotos.isNotEmpty()) {
                item { Text("Matching Photos (${matchedPhotos.size})", fontWeight = FontWeight.SemiBold, color = PhotoIvory) }
                items(matchedPhotos, key = { it.id }) { photo ->
                    val idx = matchedPhotos.indexOf(photo)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(PhotoSurface)
                            .border(1.dp, PhotoBorder, RoundedCornerShape(12.dp))
                            .clickable { onOpenLightbox(matchedPhotos, idx.coerceAtLeast(0)) }
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PhotoThumbBox(
                            thumbPath = photo.cachedThumbPath,
                            mediaType = photo.mediaType,
                            fileRef = photo.archiveFileRef,
                            sha256 = photo.sha256,
                            modifier = Modifier.size(56.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(photo.caption.ifBlank { photo.originalFileName }, color = PhotoIvory, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("${photo.takenDateIso.ifBlank { "Undated" }} · ${photo.albumTitle}", color = PhotoMuted, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

// ── Simplified Photos Settings Screen (Top-right gear, matching Today/Genealogy)

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun PhotosSettingsScreen(
    config: PhotoArchiveConfig,
    index: PhotoArchiveIndex,
    hasDriveCreds: Boolean,
    hasGeminiKey: Boolean,
    busy: Boolean,
    onOpenSharedAppSettings: () -> Unit,
    onConfigureArchiveTarget: () -> Unit,
    onSyncIndex: () -> Unit,
    onAddSource: () -> Unit,
    onEditSource: (PhotoIntakeSource) -> Unit,
    onScanSource: (PhotoIntakeSource) -> Unit,
    onImportZipForSource: (PhotoIntakeSource) -> Unit,
    onTrashProcessedZips: (PhotoIntakeSource) -> Unit,
    onOpenTakeoutGuide: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // 1. Family Archive Folder
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PhotoSettingEyebrow("FAMILY ARCHIVE")
            Text(
                if (config.archiveTarget.isConfigured) {
                    config.archiveTarget.folderName.ifBlank { config.archiveTarget.folderRef }
                } else {
                    "Not linked yet"
                },
                style = MaterialTheme.typography.titleMedium,
                color = PhotoIvory,
            )
            Text(
                if (config.archiveTarget.isConfigured) {
                    val synced = if (config.lastIndexSyncedAtMillis > 0L) " · Synced ${formatShortTime(config.lastIndexSyncedAtMillis)}" else ""
                    "${config.archiveTarget.locationKind.label} · %,d archived ${if (index.photos.size == 1) "item" else "items"}$synced"
                        .format(Locale.US, index.photos.size)
                } else {
                    "Choose the Google Drive or device folder where your organized family photos live."
                },
                color = PhotoMuted,
                style = MaterialTheme.typography.bodySmall,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onConfigureArchiveTarget,
                    colors = ButtonDefaults.buttonColors(containerColor = PhotoAmber, contentColor = PhotoBg),
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (config.archiveTarget.isConfigured) "Change Folder" else "Link Archive Folder")
                }
                if (config.archiveTarget.isConfigured) {
                    OutlinedButton(enabled = !busy, onClick = onSyncIndex) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Sync Now")
                    }
                }
            }
        }

        HorizontalDivider(color = PhotoBorder)

        // 2. Takeout Sources
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PhotoSettingEyebrow("TAKEOUT SOURCES")
                TextButton(onClick = onAddSource) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add Source")
                }
            }
            config.sources.forEach { src ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(PhotoSurface)
                        .border(1.dp, PhotoBorder, RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(src.label, color = PhotoIvory, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (src.startDateIso.isNotBlank()) "From ${src.startDateIso}" else "All dates",
                            color = PhotoAmber,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    Text(
                        if (src.isConfigured) {
                            "${src.folderName.ifBlank { src.folderRef }} · ${src.mode.label}"
                        } else {
                            "Folder not linked yet · ${src.mode.label}"
                        },
                        color = PhotoMuted,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { onEditSource(src) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)) {
                            Text("Edit")
                        }
                        if (src.isConfigured) {
                            Button(
                                enabled = !busy,
                                onClick = { onScanSource(src) },
                                colors = ButtonDefaults.buttonColors(containerColor = PhotoSage, contentColor = PhotoBg),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            ) { Text("Scan") }
                        }
                        TextButton(enabled = !busy, onClick = { onImportZipForSource(src) }) {
                            Text("Import ZIP")
                        }
                        if (src.pendingTrashZipIds.isNotEmpty()) {
                            TextButton(enabled = !busy, onClick = { onTrashProcessedZips(src) }) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp), tint = PhotoRose)
                                Spacer(Modifier.width(4.dp))
                                Text("Trash ${src.pendingTrashZipIds.size} ZIPs", color = PhotoRose)
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = PhotoBorder)

        // 3. Shared Connections (links directly to left-drawer App Settings popup)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PhotoSettingEyebrow("SHARED CONNECTIONS")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenSharedAppSettings)
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Gemini AI & Google Drive", color = PhotoIvory, fontWeight = FontWeight.Medium)
                    Text(
                        sharedSettingsSummary(hasGeminiKey, hasDriveCreds),
                        color = if (hasGeminiKey && hasDriveCreds) PhotoSage else PhotoAmber,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                TextButton(onClick = onOpenSharedAppSettings) { Text("Manage") }
            }
        }

        HorizontalDivider(color = PhotoBorder)

        // 4. Takeout Guide
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenTakeoutGuide)
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                PhotoSettingEyebrow("GUIDE")
                Spacer(Modifier.height(4.dp))
                Text("Google Takeout Setup Walkthrough", color = PhotoIvory, fontWeight = FontWeight.Medium)
                Text("Step-by-step instructions for Incremental Takeout", color = PhotoMuted, style = MaterialTheme.typography.bodySmall)
            }
            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = PhotoMuted)
        }
    }
}

@Composable
private fun PhotoSettingEyebrow(label: String) {
    Text(
        text = label,
        color = PhotoAmber,
        style = MaterialTheme.typography.labelMedium,
        letterSpacing = 1.2.sp,
    )
}

@Composable
private fun SmallBadge(text: String, bg: Color, fg: Color) {
    Text(
        text = text,
        color = fg,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

// ── Dialogs ───────────────────────────────────────────────────────────────────

@Composable
private fun IntakeItemEditorDialog(
    item: PhotoIntakeItem,
    existingAlbums: List<PhotoAlbumRecord>,
    onDismiss: () -> Unit,
    onSave: (albumTitle: String, caption: String, location: String, tags: List<String>) -> Unit,
) {
    var albumTitle by remember { mutableStateOf(item.assignedAlbumTitle.ifBlank { item.suggestedAlbumTitle.ifBlank { item.takeoutAlbumName } }) }
    var caption by remember { mutableStateOf(item.effectiveCaption) }
    var location by remember { mutableStateOf(item.locationLabel) }
    var tagsText by remember { mutableStateOf(item.effectiveTags.joinToString(", ")) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit Keeper Details") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(item.originalFileName, style = MaterialTheme.typography.labelMedium, color = PhotoMuted)
                OutlinedTextField(
                    value = albumTitle,
                    onValueChange = { albumTitle = it },
                    label = { Text("Optional curated album (blank = date timeline only)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (existingAlbums.isNotEmpty()) {
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        existingAlbums.take(8).forEach { alb ->
                            FilterChip(
                                selected = albumTitle.equals(alb.title, ignoreCase = true),
                                onClick = { albumTitle = alb.title },
                                label = { Text(alb.title) },
                            )
                        }
                    }
                }
                OutlinedTextField(value = caption, onValueChange = { caption = it }, label = { Text("Caption / note") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = location, onValueChange = { location = it }, label = { Text("Location") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = tagsText, onValueChange = { tagsText = it }, label = { Text("Tags (comma separated)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(onClick = {
                val tags = tagsText.split(',').map { it.trim() }.filter { it.isNotBlank() }.distinct()
                onSave(albumTitle.trim(), caption.trim(), location.trim(), tags)
            }) { Text("Save & Keep") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ArchivedPhotoEditorDialog(
    photo: ArchivedPhotoRecord,
    initialDateOverride: String = "",
    albums: List<PhotoAlbumRecord>,
    onDismiss: () -> Unit,
    onSave: (takenDateIso: String, caption: String, location: String, tags: List<String>, people: List<String>, albumId: String) -> Unit,
) {
    var takenDateIso by remember(photo.id, initialDateOverride) {
        mutableStateOf(initialDateOverride.ifBlank { photo.takenDateIso })
    }
    var caption by remember(photo.id) { mutableStateOf(photo.caption) }
    var location by remember(photo.id) { mutableStateOf(photo.locationLabel) }
    var tagsText by remember(photo.id) { mutableStateOf(photo.tags.joinToString(", ")) }
    var peopleText by remember(photo.id) { mutableStateOf(photo.peopleTags.joinToString(", ")) }
    val validCuratedIds = remember(albums) { albums.mapTo(HashSet()) { it.id } }
    var selectedAlbumId by remember(photo.id) {
        mutableStateOf(photo.allAlbumIds().firstOrNull { it in validCuratedIds }.orEmpty())
    }
    val dateValid = takenDateIso.isBlank() || PhotoArchiveCodec.parseStartDate(takenDateIso) != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(photo.originalFileName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Archive path: ${photo.archiveRelPath}", style = MaterialTheme.typography.labelSmall, color = PhotoMuted)
                OutlinedTextField(
                    value = takenDateIso,
                    onValueChange = { takenDateIso = it },
                    label = { Text("Date taken (YYYY-MM-DD)") },
                    supportingText = {
                        Text(
                            when {
                                !dateValid -> "Use YYYY-MM-DD format, such as 2016-07-04."
                                photo.takenDateIso.isBlank() -> "Moves this file into Photos/YYYY/YYYY-MM/."
                                else -> "Leave unchanged or enter YYYY-MM-DD."
                            },
                        )
                    },
                    isError = !dateValid,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(value = caption, onValueChange = { caption = it }, label = { Text("Caption") }, minLines = 2, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = location, onValueChange = { location = it }, label = { Text("Location") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = peopleText, onValueChange = { peopleText = it }, label = { Text("People (comma separated)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = tagsText, onValueChange = { tagsText = it }, label = { Text("Tags (comma separated)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (albums.isNotEmpty()) {
                    Text("Add to curated album (optional)", style = MaterialTheme.typography.labelSmall, color = PhotoMuted)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = selectedAlbumId.isBlank(),
                            onClick = { selectedAlbumId = "" },
                            label = { Text("None") },
                        )
                        albums.forEach { alb ->
                            FilterChip(
                                selected = selectedAlbumId == alb.id,
                                onClick = { selectedAlbumId = alb.id },
                                label = { Text(alb.title) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = dateValid,
                onClick = {
                    val tags = tagsText.split(',').map { it.trim() }.filter { it.isNotBlank() }.distinct()
                    val people = peopleText.split(',').map { it.trim() }.filter { it.isNotBlank() }.distinct()
                    onSave(takenDateIso.trim(), caption.trim(), location.trim(), tags, people, selectedAlbumId)
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SourceEditorDialog(
    source: PhotoIntakeSource,
    onDismiss: () -> Unit,
    onPickDeviceFolder: () -> Unit,
    onSave: (PhotoIntakeSource) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var label by remember(source.id) { mutableStateOf(source.label) }
    var mode by remember(source.id) { mutableStateOf(source.mode) }
    var locationKind by remember(source.id) { mutableStateOf(source.locationKind) }
    var folderRef by remember(source.id) { mutableStateOf(source.folderRef) }
    var folderName by remember(source.id) { mutableStateOf(source.folderName) }
    var startDateIso by remember(source.id) { mutableStateOf(source.startDateIso) }
    val startDateValid = startDateIso.isBlank() || PhotoArchiveCodec.parseStartDate(startDateIso) != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Takeout Source") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(value = label, onValueChange = { label = it }, label = { Text("Source name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Import behavior", style = MaterialTheme.typography.labelSmall, color = PhotoMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PhotoSourceMode.entries.forEach { m ->
                        FilterChip(selected = mode == m, onClick = { mode = m }, label = { Text(m.label) })
                    }
                }
                Text("Folder location", style = MaterialTheme.typography.labelSmall, color = PhotoMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PhotoLocationKind.entries.forEach { k ->
                        FilterChip(selected = locationKind == k, onClick = { locationKind = k }, label = { Text(k.label) })
                    }
                }
                if (locationKind == PhotoLocationKind.GOOGLE_DRIVE_FOLDER) {
                    OutlinedTextField(
                        value = folderRef,
                        onValueChange = { folderRef = it },
                        label = { Text("Google Drive folder URL or ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = folderName,
                        onValueChange = { folderName = it },
                        label = { Text("Display name (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    OutlinedButton(onClick = onPickDeviceFolder, modifier = Modifier.fillMaxWidth()) {
                        Text(if (folderName.isNotBlank()) "Folder: $folderName" else "Pick phone folder")
                    }
                }
                OutlinedTextField(
                    value = startDateIso,
                    onValueChange = { startDateIso = it },
                    label = { Text("Only include photos from date (YYYY-MM-DD)") },
                    supportingText = {
                        Text(
                            if (startDateValid) "Leave blank for all dates, or enter a cutoff like 2027-01-01."
                            else "Use YYYY-MM-DD format.",
                        )
                    },
                    isError = !startDateValid,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (onDelete != null) {
                    TextButton(onClick = onDelete) { Text("Remove source", color = PhotoRose) }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = label.isNotBlank() && startDateValid,
                onClick = {
                    val cleanRef = if (locationKind == PhotoLocationKind.GOOGLE_DRIVE_FOLDER) extractDriveFolderId(folderRef) else folderRef
                    onSave(
                        source.copy(
                            label = label.trim(),
                            mode = mode,
                            locationKind = locationKind,
                            folderRef = cleanRef,
                            folderName = folderName.trim().ifBlank { label.trim() },
                            startDateIso = startDateIso.trim(),
                        ),
                    )
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun NewAlbumDialog(
    onDismiss: () -> Unit,
    onCreate: (title: String, year: Int, location: String, notes: String) -> Unit,
) {
    val currentYear = LocalDate.now().year
    var title by remember { mutableStateOf("") }
    var yearText by remember { mutableStateOf(currentYear.toString()) }
    var location by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    val year = yearText.toIntOrNull()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Create Album") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Album title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = yearText, onValueChange = { yearText = it }, label = { Text("Year") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = location, onValueChange = { location = it }, label = { Text("Location (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text("Notes (optional)") }, minLines = 3, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(
                enabled = title.isNotBlank() && year != null && year in 1900..2100,
                onClick = { onCreate(title.trim(), year!!, location.trim(), notes.trim()) },
            ) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun ArchiveTargetDialog(
    current: ArchiveStorageTarget,
    onDismiss: () -> Unit,
    onPickDeviceFolder: () -> Unit,
    onSaveDrive: (folderRef: String, folderName: String) -> Unit,
) {
    var folderRef by remember { mutableStateOf(if (current.locationKind == PhotoLocationKind.GOOGLE_DRIVE_FOLDER) current.folderRef else "") }
    var folderName by remember { mutableStateOf(current.folderName.ifBlank { "Family Photos Archive" }) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Family Archive Folder") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Paste a Google Drive folder URL/ID for cloud storage, or choose a folder on your phone.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = folderRef, onValueChange = { folderRef = it }, label = { Text("Google Drive folder URL or ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = folderName, onValueChange = { folderName = it }, label = { Text("Archive folder name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                HorizontalDivider()
                OutlinedButton(onClick = onPickDeviceFolder, modifier = Modifier.fillMaxWidth()) {
                    Text("Or choose a phone folder instead")
                }
            }
        },
        confirmButton = {
            Button(enabled = folderRef.isNotBlank(), onClick = { onSaveDrive(folderRef, folderName) }) { Text("Save Drive Folder") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun TakeoutWalkthroughDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Google Takeout Setup Guide") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("1. Verify Original Quality", fontWeight = FontWeight.Bold, color = PhotoAmber)
                Text("On both phones: Google Photos → Profile → Photos settings → Backup → Backup quality → Original quality.", style = MaterialTheme.typography.bodySmall)
                Text("2. Seed the Shared Family Account", fontWeight = FontWeight.Bold, color = PhotoAmber)
                Text("Export the existing shared account into Google Drive, seed your Family Archive folder, then tap Sync in Photos settings.", style = MaterialTheme.typography.bodySmall)
                Text("3. Schedule Incremental Takeout (Mine & Wife)", fontWeight = FontWeight.Bold, color = PhotoAmber)
                Text(
                    "Sign into takeout.google.com on each account → Deselect all → select ONLY Google Photos → Add to Drive → Export every 2 months for 1 year (.zip, 2 GB or 10 GB split). Share each Takeout folder with your main Google account.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text("4. Set Start-Date Cutoffs", fontWeight = FontWeight.Bold, color = PhotoAmber)
                Text(
                    "In Photos settings, add each shared Takeout folder URL and set the Start Date (YYYY-MM-DD) to skip older photos already in your Family Archive.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { Button(onClick = onDismiss) { Text("Got It") } },
    )
}

// ── Formatting helpers ────────────────────────────────────────────────────────

private fun formatScanReport(r: TakeoutScanSummary): String {
    if (r.error != null) return "${r.sourceLabel}: ${r.error}"
    if (r.zipsScanned == 0) return "${r.sourceLabel}: No new Takeout ZIPs found."
    val parts = mutableListOf<String>()
    if (r.itemsQueued > 0) parts.add("${r.itemsQueued} ready to review")
    if (r.itemsBulkArchived > 0) parts.add("${r.itemsBulkArchived} archived")
    if (r.skippedBeforeCutoff > 0) parts.add("${r.skippedBeforeCutoff} before cutoff")
    if (r.skippedDuplicates > 0) parts.add("${r.skippedDuplicates} duplicates")
    val detail = if (parts.isEmpty()) "nothing new" else parts.joinToString(", ")
    return "${r.sourceLabel}: $detail."
}

private fun formatCommitReport(r: ArchiveCommitSummary): String {
    if (r.error != null && r.archivedCount == 0 && r.skippedCount == 0) return r.error
    val parts = mutableListOf<String>()
    if (r.archivedCount > 0) parts.add("archived ${r.archivedCount} ${if (r.archivedCount == 1) "item" else "items"}")
    if (r.skippedCount > 0) parts.add("skipped ${r.skippedCount}")
    if (r.failedCount > 0) parts.add("${r.failedCount} failed")
    val base = if (parts.isEmpty()) "No changes to commit." else parts.joinToString(", ").replaceFirstChar { it.uppercase(Locale.US) } + "."
    return if (r.error != null) "$base (${r.error})" else base
}

private fun formatShortTime(millis: Long): String = runCatching {
    DateTimeFormatter.ofPattern("MMM d, h:mm a", Locale.US)
        .withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(millis))
}.getOrDefault("")

private fun resolveSafDisplayName(context: android.content.Context, uri: android.net.Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
}.getOrNull()

private fun resolveTreeDisplayName(uri: android.net.Uri): String = runCatching {
    val docId = DocumentsContract.getTreeDocumentId(uri)
    docId.substringAfterLast('/').substringAfterLast(':').ifBlank { "Selected Folder" }
}.getOrDefault("Selected Folder")
