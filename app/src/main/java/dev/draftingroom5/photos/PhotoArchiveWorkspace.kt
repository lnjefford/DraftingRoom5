package dev.draftingroom5.photos

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PhotoAlbum
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.draftingroom5.AppUpdateStatus
import dev.draftingroom5.AppWorkspace
import dev.draftingroom5.AutomaticBackupStatus
import dev.draftingroom5.BrandTitle
import dev.draftingroom5.BuildConfig
import dev.draftingroom5.UpdateSettingsPresentation
import dev.draftingroom5.WorkspaceDrawer
import dev.draftingroom5.genealogy.extractDriveFolderId
import dev.draftingroom5.genealogy.extractSafFolderDisplayName
import dev.draftingroom5.updateSettingsPresentation
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

internal enum class PhotoTab(val label: String, val icon: ImageVector) {
    TRIAGE("Triage", Icons.Default.PhotoLibrary),
    ALBUMS("Albums", Icons.Default.PhotoAlbum),
    SEARCH("Search", Icons.Default.Search),
    SETUP("Setup", Icons.Default.Settings),
}

@Composable
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
internal fun PhotoArchiveWorkspaceScreen(
    onSwitchWorkspace: (AppWorkspace) -> Unit,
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
    val scope = rememberCoroutineScope()
    val store = remember(context) { PhotoArchiveStore.get(context) }
    val engine = remember(context, store) { PhotoArchiveEngine(context, store) }

    var activeTab by rememberSaveable { mutableStateOf(PhotoTab.TRIAGE) }
    var openAlbumId by rememberSaveable { mutableStateOf<String?>(null) }

    var config by remember { mutableStateOf(store.loadConfig()) }
    var archiveIndex by remember { mutableStateOf(store.loadIndex()) }
    var intakeQueue by remember { mutableStateOf(store.loadIntakeQueue()) }
    var hasDriveCreds by remember { mutableStateOf(store.hasDriveCredentials()) }
    var hasGeminiKey by remember { mutableStateOf(store.hasGeminiKey()) }

    var busyMessage by remember { mutableStateOf<String?>(null) }
    var bannerMessage by remember { mutableStateOf<String?>(null) }
    var albumSuggestions by remember { mutableStateOf<List<AiAlbumSuggestion>>(emptyList()) }

    // Modal state
    var editingIntakeItem by remember { mutableStateOf<PhotoIntakeItem?>(null) }
    var editingArchivedPhoto by remember { mutableStateOf<ArchivedPhotoRecord?>(null) }
    var editingSource by remember { mutableStateOf<PhotoIntakeSource?>(null) }
    var showNewAlbumDialog by remember { mutableStateOf(false) }
    var showDriveJsonDialog by remember { mutableStateOf(false) }
    var showGeminiKeyDialog by remember { mutableStateOf(false) }
    var showArchiveTargetDialog by remember { mutableStateOf(false) }
    var showTakeoutGuideDialog by remember { mutableStateOf(false) }
    var pendingLocalZipSourceId by remember { mutableStateOf<String?>(null) }
    var pendingSafPickerTarget by remember { mutableStateOf<String?>(null) } // "archive" or sourceId

    // Search tab state
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchResult by remember { mutableStateOf<PhotoArchiveSearchAnswer?>(null) }
    var searchBusy by remember { mutableStateOf(false) }

    fun reloadAll() {
        config = store.loadConfig()
        archiveIndex = store.loadIndex()
        intakeQueue = store.loadIntakeQueue()
        hasDriveCreds = store.hasDriveCredentials()
        hasGeminiKey = store.hasGeminiKey()
    }

    // File pickers
    val driveConfigFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val raw = runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
            }.getOrNull()
            val imported = raw?.let { store.importDriveCredentialsJson(it) }
            reloadAll()
            bannerMessage = if (imported != null) {
                "Google Drive credentials imported."
            } else {
                "Could not read a valid Google Drive OAuth config JSON."
            }
        }
    }

    val localZipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val srcId = pendingLocalZipSourceId
        pendingLocalZipSourceId = null
        if (uri != null && srcId != null) {
            val displayName = resolveDisplayName(context, uri) ?: "takeout.zip"
            scope.launch {
                busyMessage = "Importing $displayName…"
                val report = engine.importLocalTakeoutZip(srcId, uri, displayName) { msg ->
                    busyMessage = msg
                }
                busyMessage = null
                reloadAll()
                bannerMessage = formatScanReport(report)
            }
        }
    }

    val safFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val targetTag = pendingSafPickerTarget
        pendingSafPickerTarget = null
        if (uri != null && targetTag != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            val displayName = extractSafFolderDisplayName(context, uri.toString()) ?: "Selected folder"
            if (targetTag == "archive") {
                config = store.saveConfig(
                    config.copy(
                        archiveTarget = ArchiveStorageTarget(
                            locationKind = PhotoLocationKind.DEVICE_FOLDER,
                            folderRef = uri.toString(),
                            folderName = displayName,
                        ),
                    ),
                )
                bannerMessage = "Master Archive folder set to $displayName."
            } else {
                val updated = config.sources.map { s ->
                    if (s.id == targetTag) {
                        s.copy(
                            locationKind = PhotoLocationKind.DEVICE_FOLDER,
                            folderRef = uri.toString(),
                            folderName = displayName,
                        )
                    } else s
                }
                config = store.saveConfig(config.copy(sources = updated))
                editingSource = updated.firstOrNull { it.id == targetTag }
                bannerMessage = "Source folder set to $displayName."
            }
        }
    }

    BackHandler(enabled = openAlbumId != null) {
        openAlbumId = null
    }

    val openAlbum = openAlbumId?.let { id -> archiveIndex.albums.firstOrNull { it.id == id } }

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
            containerColor = PhotoBg,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = PhotoSurface,
                        titleContentColor = PhotoIvory,
                        navigationIconContentColor = PhotoIvory,
                        actionIconContentColor = PhotoAmber,
                    ),
                    navigationIcon = {
                        if (openAlbum != null) {
                            IconButton(onClick = { openAlbumId = null }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to albums")
                            }
                        }
                    },
                    title = {
                        if (openAlbum != null) {
                            Text(openAlbum.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                        } else {
                            BrandTitle("Photos", onLogoClick = openDrawer, activeWorkspace = AppWorkspace.PHOTOS)
                        }
                    },
                    actions = {
                        if (openAlbum == null) {
                            IconButton(
                                enabled = busyMessage == null,
                                onClick = { showTakeoutGuideDialog = true },
                            ) {
                                Icon(Icons.Default.Tune, contentDescription = "Takeout walkthrough")
                            }
                        }
                    },
                )
            },
            bottomBar = {
                if (openAlbum == null) {
                    NavigationBar(containerColor = PhotoSurface, contentColor = PhotoIvory) {
                        PhotoTab.entries.forEach { tab ->
                            val badgeSuffix = if (tab == PhotoTab.TRIAGE && intakeQueue.isNotEmpty()) " (${intakeQueue.size})" else ""
                            NavigationBarItem(
                                selected = activeTab == tab,
                                onClick = { activeTab = tab },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text("${tab.label}$badgeSuffix", maxLines = 1) },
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

                if (openAlbum != null) {
                    AlbumDetailScreen(
                        album = openAlbum,
                        photos = archiveIndex.photos.filter { it.albumId == openAlbum.id }.sortedBy { it.takenAtMillis },
                        hasGeminiKey = hasGeminiKey,
                        busy = busyMessage != null,
                        onSaveNotesAndMeta = { title, location, tags, notes ->
                            scope.launch {
                                busyMessage = "Saving album.md and album.json…"
                                val updatedAlbum = openAlbum.copy(
                                    title = title.trim().ifBlank { openAlbum.title },
                                    locationSummary = location.trim(),
                                    tags = tags,
                                    notesMarkdown = notes,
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
                                    onSuccess = { "Saved album notes and synced album.md to Master Archive." },
                                    onFailure = { "Saved locally. Archive sync error: ${it.message}" },
                                )
                            }
                        },
                        onAiDraftNotes = { quickNotes, onDrafted ->
                            scope.launch {
                                busyMessage = "AI drafting album.md notes…"
                                val members = archiveIndex.photos.filter { it.albumId == openAlbum.id }
                                val (draft, usedGemini) = PhotoAiAssistant.draftAlbumNotes(context, openAlbum, members, quickNotes)
                                busyMessage = null
                                onDrafted(draft)
                                bannerMessage = if (usedGemini) {
                                    "Drafted album notes with Gemini. Review and save when ready."
                                } else {
                                    "Drafted album notes locally. Add a Gemini API key in Setup for richer stories."
                                }
                            }
                        },
                        onAiTagAlbumPhotos = {
                            scope.launch {
                                val members = archiveIndex.photos.filter { it.albumId == openAlbum.id && it.caption.isBlank() }
                                if (members.isEmpty()) {
                                    bannerMessage = "Every item in this album already has a caption."
                                    return@launch
                                }
                                var updatedList = archiveIndex.photos.toMutableList()
                                var tagged = 0
                                for ((idx, photo) in members.take(20).withIndex()) {
                                    busyMessage = "AI tagging ${idx + 1} of ${minOf(members.size, 20)}: ${photo.originalFileName}"
                                    val analysis = PhotoAiAssistant.analyzePhoto(
                                        context = context,
                                        thumbPath = photo.cachedThumbPath,
                                        takenDateIso = photo.takenDateIso,
                                        locationLabel = photo.locationLabel,
                                        existingCaption = photo.caption,
                                        takeoutAlbumName = photo.albumTitle,
                                    )
                                    val pos = updatedList.indexOfFirst { it.id == photo.id }
                                    if (pos >= 0) {
                                        updatedList[pos] = updatedList[pos].copy(
                                            caption = analysis.caption.ifBlank { photo.caption },
                                            aiSummary = analysis.caption,
                                            tags = (photo.tags + analysis.tags).distinct(),
                                            locationLabel = photo.locationLabel.ifBlank { analysis.locationHint },
                                        )
                                        tagged++
                                    }
                                }
                                val allTags = (openAlbum.tags + updatedList.filter { it.albumId == openAlbum.id }.flatMap { it.tags }).distinct().take(12)
                                val nextIndex = store.saveIndex(
                                    archiveIndex.copy(
                                        albums = archiveIndex.albums.map { if (it.id == openAlbum.id) it.copy(tags = allTags) else it },
                                        photos = updatedList,
                                    ),
                                )
                                archiveIndex = nextIndex
                                if (config.archiveTarget.isConfigured) {
                                    busyMessage = "Syncing updated tags to album.json and index.json…"
                                    engine.pushIndexAndAlbumDocs(nextIndex, setOf(openAlbum.id))
                                }
                                busyMessage = null
                                bannerMessage = "Tagged $tagged ${if (tagged == 1) "item" else "items"} in ${openAlbum.title}."
                            }
                        },
                        onEditPhoto = { editingArchivedPhoto = it },
                    )
                } else {
                    when (activeTab) {
                        PhotoTab.TRIAGE -> TriageTabContent(
                            config = config,
                            intakeQueue = intakeQueue,
                            albumSuggestions = albumSuggestions,
                            busy = busyMessage != null,
                            onScanAll = {
                                scope.launch {
                                    val enabled = config.sources.filter { it.enabled && it.isConfigured }
                                    if (enabled.isEmpty()) {
                                        bannerMessage = "Configure at least one Takeout folder in Setup first."
                                        activeTab = PhotoTab.SETUP
                                        return@launch
                                    }
                                    val messages = mutableListOf<String>()
                                    for (src in enabled) {
                                        val report = engine.scanSource(src.id) { msg -> busyMessage = msg }
                                        messages.add(formatScanReport(report))
                                    }
                                    busyMessage = null
                                    reloadAll()
                                    bannerMessage = messages.joinToString(" · ")
                                }
                            },
                            onImportLocalZip = {
                                val triageSrc = config.sources.firstOrNull { it.mode == PhotoSourceMode.TRIAGE }
                                    ?: config.sources.firstOrNull()
                                if (triageSrc == null) {
                                    activeTab = PhotoTab.SETUP
                                } else {
                                    pendingLocalZipSourceId = triageSrc.id
                                    localZipPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*"))
                                }
                            },
                            onAiSuggestAlbums = {
                                scope.launch {
                                    val candidates = intakeQueue.filter { it.decision != PhotoTriageDecision.SKIP }
                                    if (candidates.isEmpty()) {
                                        bannerMessage = "No items in the triage queue to organize."
                                        return@launch
                                    }
                                    busyMessage = "AI grouping ${candidates.size} ${if (candidates.size == 1) "item" else "items"} into candidate albums…"
                                    albumSuggestions = PhotoAiAssistant.suggestAlbums(context, candidates)
                                    busyMessage = null
                                    bannerMessage = "Generated ${albumSuggestions.size} album ${if (albumSuggestions.size == 1) "suggestion" else "suggestions"}."
                                }
                            },
                            onApplyAlbumSuggestion = { suggestion ->
                                val idSet = suggestion.itemIds.toSet()
                                intakeQueue = store.saveIntakeQueue(
                                    intakeQueue.map { item ->
                                        if (item.id in idSet) {
                                            item.copy(
                                                assignedAlbumTitle = suggestion.suggestedTitle,
                                                suggestedAlbumTitle = suggestion.suggestedTitle,
                                                locationLabel = item.locationLabel.ifBlank { suggestion.locationHint },
                                                aiTags = (item.aiTags + suggestion.tags).distinct(),
                                                decision = if (item.decision == PhotoTriageDecision.PENDING) PhotoTriageDecision.KEEP else item.decision,
                                            )
                                        } else item
                                    },
                                )
                                albumSuggestions = albumSuggestions.filterNot { it.id == suggestion.id }
                                bannerMessage = "Assigned ${suggestion.itemIds.size} ${if (suggestion.itemIds.size == 1) "item" else "items"} to \"${suggestion.suggestedTitle}\"."
                            },
                            onDismissSuggestion = { suggestion ->
                                albumSuggestions = albumSuggestions.filterNot { it.id == suggestion.id }
                            },
                            onSetDecision = { itemId, decision ->
                                intakeQueue = store.saveIntakeQueue(
                                    intakeQueue.map { if (it.id == itemId) it.copy(decision = decision) else it },
                                )
                            },
                            onAiTagItem = { item ->
                                scope.launch {
                                    busyMessage = "AI analyzing ${item.originalFileName}…"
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
                                                    aiTags = (cur.aiTags + analysis.tags).distinct(),
                                                    locationLabel = cur.locationLabel.ifBlank { analysis.locationHint },
                                                )
                                            } else cur
                                        },
                                    )
                                    busyMessage = null
                                }
                            },
                            onEditItem = { editingIntakeItem = it },
                            onCommit = {
                                scope.launch {
                                    busyMessage = "Archiving selected keepers…"
                                    val summary = engine.commitTriagedDecisions { msg -> busyMessage = msg }
                                    busyMessage = null
                                    reloadAll()
                                    bannerMessage = formatCommitSummary(summary)
                                }
                            },
                            onOpenSetup = { activeTab = PhotoTab.SETUP },
                        )

                        PhotoTab.ALBUMS -> AlbumsTabContent(
                            index = archiveIndex,
                            onOpenAlbum = { openAlbumId = it },
                            onNewAlbum = { showNewAlbumDialog = true },
                            onSyncArchive = {
                                scope.launch {
                                    busyMessage = "Syncing index.json from Master Archive…"
                                    val res = engine.syncIndexFromArchive()
                                    busyMessage = null
                                    reloadAll()
                                    bannerMessage = res.fold(
                                        onSuccess = { idx ->
                                            "Synced ${idx.albums.size} ${if (idx.albums.size == 1) "album" else "albums"} and ${idx.photos.size} ${if (idx.photos.size == 1) "item" else "items"}."
                                        },
                                        onFailure = { it.message ?: "Archive sync failed." },
                                    )
                                }
                            },
                        )

                        PhotoTab.SEARCH -> SearchTabContent(
                            index = archiveIndex,
                            query = searchQuery,
                            result = searchResult,
                            busy = searchBusy,
                            hasGeminiKey = hasGeminiKey,
                            onQueryChange = {
                                searchQuery = it
                                searchResult = if (it.isBlank()) null else PhotoAiAssistant.localSearchArchive(archiveIndex, it)
                            },
                            onAskAi = {
                                scope.launch {
                                    searchBusy = true
                                    searchResult = PhotoAiAssistant.searchArchive(context, archiveIndex, searchQuery)
                                    searchBusy = false
                                }
                            },
                            onOpenAlbum = { openAlbumId = it },
                            onInspectPhoto = { editingArchivedPhoto = it },
                        )

                        PhotoTab.SETUP -> SetupTabContent(
                            config = config,
                            index = archiveIndex,
                            hasDriveCreds = hasDriveCreds,
                            hasGeminiKey = hasGeminiKey,
                            busy = busyMessage != null,
                            onImportDriveJsonFile = { driveConfigFilePicker.launch(arrayOf("application/json", "*/*")) },
                            onPasteDriveJson = { showDriveJsonDialog = true },
                            onConfigureGemini = { showGeminiKeyDialog = true },
                            onConfigureArchiveTarget = { showArchiveTargetDialog = true },
                            onSyncIndex = {
                                scope.launch {
                                    busyMessage = "Syncing Master Archive index.json…"
                                    val res = engine.syncIndexFromArchive()
                                    busyMessage = null
                                    reloadAll()
                                    bannerMessage = res.fold(
                                        onSuccess = { "Master Archive index synced (${it.photos.size} archived ${if (it.photos.size == 1) "item" else "items"})." },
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
                                    if (report.itemsQueued > 0) activeTab = PhotoTab.TRIAGE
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
                    }
                }
            }
        }
    }

    // ── Dialogs ───────────────────────────────────────────────────────────────

    editingIntakeItem?.let { item ->
        IntakeItemEditorDialog(
            item = item,
            existingAlbums = archiveIndex.albums,
            onDismiss = { editingIntakeItem = null },
            onSave = { albumTitle, caption, location, tags ->
                val matched = archiveIndex.albums.firstOrNull { it.title.equals(albumTitle, ignoreCase = true) }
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
            albums = archiveIndex.albums,
            onDismiss = { editingArchivedPhoto = null },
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
                            if (openAlbumId != null && nextIndex.albums.none { it.id == openAlbumId }) {
                                openAlbumId = null
                            }
                            editingArchivedPhoto = null
                            bannerMessage = if (takenDateIso != photo.takenDateIso && takenDateIso.isNotBlank()) {
                                "Dated ${photo.originalFileName} to $takenDateIso and synced archive."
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
            onPickDeviceFolder = {
                pendingSafPickerTarget = src.id
                safFolderPicker.launch(null)
            },
            onSave = { updated ->
                val exists = config.sources.any { it.id == updated.id }
                val nextSources = if (exists) {
                    config.sources.map { if (it.id == updated.id) updated else it }
                } else {
                    config.sources + updated
                }
                config = store.saveConfig(config.copy(sources = nextSources))
                editingSource = null
                bannerMessage = "Saved source \"${updated.label}\"."
            },
            onDelete = if (config.sources.any { it.id == src.id }) {
                {
                    config = store.saveConfig(config.copy(sources = config.sources.filterNot { it.id == src.id }))
                    editingSource = null
                }
            } else null,
        )
    }

    if (showNewAlbumDialog) {
        NewAlbumDialog(
            onDismiss = { showNewAlbumDialog = false },
            onCreate = { title, year, location, notes ->
                val album = PhotoAlbumRecord(
                    id = UUID.randomUUID().toString(),
                    title = title,
                    folderName = PhotoArchiveCodec.buildAlbumFolderName(year, title),
                    year = year,
                    locationSummary = location,
                    notesMarkdown = notes,
                )
                val nextIndex = store.saveIndex(archiveIndex.copy(albums = archiveIndex.albums + album))
                archiveIndex = nextIndex
                showNewAlbumDialog = false
                if (config.archiveTarget.isConfigured) {
                    scope.launch {
                        busyMessage = "Creating album folder and album.md…"
                        engine.pushIndexAndAlbumDocs(nextIndex, setOf(album.id))
                        busyMessage = null
                        reloadAll()
                    }
                }
            },
        )
    }

    if (showDriveJsonDialog) {
        PasteDriveConfigDialog(
            onDismiss = { showDriveJsonDialog = false },
            onImport = { raw ->
                val ok = store.importDriveCredentialsJson(raw) != null
                reloadAll()
                showDriveJsonDialog = false
                bannerMessage = if (ok) "Google Drive credentials saved." else "Invalid Drive config JSON."
            },
        )
    }

    if (showGeminiKeyDialog) {
        GeminiKeyDialog(
            hasExisting = hasGeminiKey,
            onDismiss = { showGeminiKeyDialog = false },
            onSave = { key ->
                val ok = store.saveGeminiKey(key)
                reloadAll()
                showGeminiKeyDialog = false
                bannerMessage = if (ok) "Gemini API key saved." else "Could not save Gemini API key."
            },
            onClear = {
                store.clearGeminiKey()
                reloadAll()
                showGeminiKeyDialog = false
                bannerMessage = "Gemini API key cleared."
            },
        )
    }

    if (showArchiveTargetDialog) {
        ArchiveTargetDialog(
            current = config.archiveTarget,
            onDismiss = { showArchiveTargetDialog = false },
            onPickDeviceFolder = {
                showArchiveTargetDialog = false
                pendingSafPickerTarget = "archive"
                safFolderPicker.launch(null)
            },
            onSaveDrive = { ref, name ->
                val cleanId = extractDriveFolderId(ref)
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
                bannerMessage = "Master Archive Drive folder saved."
            },
        )
    }

    if (showTakeoutGuideDialog) {
        TakeoutWalkthroughDialog(onDismiss = { showTakeoutGuideDialog = false })
    }
}

// ── Tab 1: Triage ─────────────────────────────────────────────────────────────

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun TriageTabContent(
    config: PhotoArchiveConfig,
    intakeQueue: List<PhotoIntakeItem>,
    albumSuggestions: List<AiAlbumSuggestion>,
    busy: Boolean,
    onScanAll: () -> Unit,
    onImportLocalZip: () -> Unit,
    onAiSuggestAlbums: () -> Unit,
    onApplyAlbumSuggestion: (AiAlbumSuggestion) -> Unit,
    onDismissSuggestion: (AiAlbumSuggestion) -> Unit,
    onSetDecision: (String, PhotoTriageDecision) -> Unit,
    onAiTagItem: (PhotoIntakeItem) -> Unit,
    onEditItem: (PhotoIntakeItem) -> Unit,
    onCommit: () -> Unit,
    onOpenSetup: () -> Unit,
) {
    val keepCount = intakeQueue.count { it.decision == PhotoTriageDecision.KEEP }
    val skipCount = intakeQueue.count { it.decision == PhotoTriageDecision.SKIP }
    val pendingCount = intakeQueue.count { it.decision == PhotoTriageDecision.PENDING }
    var filterMode by rememberSaveable { mutableIntStateOf(0) } // 0=All, 1=Pending, 2=Keep, 3=Skip

    val visibleItems = when (filterMode) {
        1 -> intakeQueue.filter { it.decision == PhotoTriageDecision.PENDING }
        2 -> intakeQueue.filter { it.decision == PhotoTriageDecision.KEEP }
        3 -> intakeQueue.filter { it.decision == PhotoTriageDecision.SKIP }
        else -> intakeQueue
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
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
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Takeout Intake Queue", fontWeight = FontWeight.Bold, color = PhotoIvory)
                        Text(
                            "$pendingCount unreviewed · $keepCount kept · $skipCount skipped",
                            color = PhotoMuted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    OutlinedButton(onClick = onOpenSetup, enabled = !busy) {
                        Text("Sources")
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onScanAll,
                        enabled = !busy,
                        colors = ButtonDefaults.buttonColors(containerColor = PhotoAmber, contentColor = PhotoBg),
                    ) {
                        Icon(Icons.Default.CloudSync, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Scan Sources")
                    }
                    OutlinedButton(onClick = onImportLocalZip, enabled = !busy) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Import ZIP")
                    }
                    if (intakeQueue.isNotEmpty()) {
                        OutlinedButton(onClick = onAiSuggestAlbums, enabled = !busy) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("AI Organize Albums")
                        }
                    }
                }
                if (keepCount > 0 || skipCount > 0) {
                    val keepWord = if (keepCount == 1) "keeper" else "keepers"
                    val skipWord = if (skipCount == 1) "skip" else "skips"
                    val label = when {
                        keepCount > 0 && skipCount > 0 -> "Archive $keepCount $keepWord & clear $skipCount $skipWord"
                        keepCount > 0 -> "Archive $keepCount $keepWord to Master Archive"
                        else -> "Clear $skipCount skipped ${if (skipCount == 1) "item" else "items"}"
                    }
                    Button(
                        onClick = onCommit,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = PhotoSage, contentColor = PhotoBg),
                    ) {
                        Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(label, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        if (albumSuggestions.isNotEmpty()) {
            item {
                Text("AI Album Suggestions", fontWeight = FontWeight.SemiBold, color = PhotoAmber)
            }
            items(albumSuggestions, key = { it.id }) { suggestion ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(PhotoSurfaceRaised)
                        .border(1.dp, PhotoAmber.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = PhotoAmber, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(suggestion.suggestedTitle, fontWeight = FontWeight.Bold, color = PhotoIvory, modifier = Modifier.weight(1f))
                        Text(
                            "${suggestion.itemIds.size} ${if (suggestion.itemIds.size == 1) "item" else "items"}",
                            color = PhotoAmber,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    Text("${suggestion.dateRangeLabel}${if (suggestion.locationHint.isNotBlank()) " · ${suggestion.locationHint}" else ""}", color = PhotoMuted, style = MaterialTheme.typography.bodySmall)
                    if (suggestion.summary.isNotBlank()) {
                        Text(suggestion.summary, color = PhotoIvory.copy(alpha = 0.9f), style = MaterialTheme.typography.bodySmall)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { onApplyAlbumSuggestion(suggestion) },
                            colors = ButtonDefaults.buttonColors(containerColor = PhotoAmber, contentColor = PhotoBg),
                        ) {
                            Text("Keep & Assign Album")
                        }
                        TextButton(onClick = { onDismissSuggestion(suggestion) }) {
                            Text("Dismiss", color = PhotoMuted)
                        }
                    }
                }
            }
        }

        if (intakeQueue.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf("All (${intakeQueue.size})", "Pending ($pendingCount)", "Keep ($keepCount)", "Skip ($skipCount)")
                        .forEachIndexed { idx, label ->
                            FilterChip(
                                selected = filterMode == idx,
                                onClick = { filterMode = idx },
                                label = { Text(label) },
                            )
                        }
                }
            }
        }

        if (visibleItems.isEmpty()) {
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
                    Text(
                        if (intakeQueue.isEmpty()) "All caught up" else "No items match this filter",
                        fontWeight = FontWeight.Bold,
                        color = PhotoIvory,
                    )
                    Text(
                        if (!config.archiveTarget.isConfigured) {
                            "Head to Setup to link your Master Archive folder and Takeout folders. Start by bulk importing your Shared Family Takeout, then set a start date for your account and your wife's account."
                        } else {
                            "Tap Scan Sources whenever a new Google Takeout ZIP lands in Drive, or tap Import ZIP to review a local Takeout archive."
                        },
                        color = PhotoMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        } else {
            items(visibleItems, key = { it.id }) { item ->
                IntakePhotoCard(
                    item = item,
                    busy = busy,
                    onKeep = { onSetDecision(item.id, if (item.decision == PhotoTriageDecision.KEEP) PhotoTriageDecision.PENDING else PhotoTriageDecision.KEEP) },
                    onSkip = { onSetDecision(item.id, if (item.decision == PhotoTriageDecision.SKIP) PhotoTriageDecision.PENDING else PhotoTriageDecision.SKIP) },
                    onAiTag = { onAiTagItem(item) },
                    onEdit = { onEditItem(item) },
                )
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun IntakePhotoCard(
    item: PhotoIntakeItem,
    busy: Boolean,
    onKeep: () -> Unit,
    onSkip: () -> Unit,
    onAiTag: () -> Unit,
    onEdit: () -> Unit,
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
                modifier = Modifier.size(92.dp),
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
                if (item.effectiveTags.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        item.effectiveTags.take(5).forEach { tag ->
                            SmallBadge("#$tag", PhotoSurfaceRaised, PhotoMuted)
                        }
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onKeep,
                enabled = !busy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (item.decision == PhotoTriageDecision.KEEP) PhotoSage else PhotoSurfaceRaised,
                    contentColor = if (item.decision == PhotoTriageDecision.KEEP) PhotoBg else PhotoIvory,
                ),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (item.decision == PhotoTriageDecision.KEEP) "Kept" else "Keep")
            }
            OutlinedButton(
                onClick = onSkip,
                enabled = !busy,
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp), tint = if (item.decision == PhotoTriageDecision.SKIP) PhotoRose else PhotoMuted)
                Spacer(Modifier.width(4.dp))
                Text(if (item.decision == PhotoTriageDecision.SKIP) "Skipped" else "Skip", color = if (item.decision == PhotoTriageDecision.SKIP) PhotoRose else PhotoIvory)
            }
            IconButton(onClick = onAiTag, enabled = !busy) {
                Icon(Icons.Default.AutoAwesome, contentDescription = "AI tag photo", tint = PhotoAmber)
            }
            IconButton(onClick = onEdit, enabled = !busy) {
                Icon(Icons.Default.Edit, contentDescription = "Edit album and notes", tint = PhotoMuted)
            }
        }
    }
}

// ── Tab 2: Albums & Album Detail ──────────────────────────────────────────────

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun AlbumsTabContent(
    index: PhotoArchiveIndex,
    onOpenAlbum: (String) -> Unit,
    onNewAlbum: () -> Unit,
    onSyncArchive: () -> Unit,
) {
    val sortedAlbums = remember(index.albums) {
        index.albums.sortedWith(
            compareBy<PhotoAlbumRecord> { if (it.year <= 0) 0 else 1 }
                .thenByDescending { it.year }
                .thenByDescending { it.startDateIso }
                .thenBy { it.title },
        )
    }
    val countsByAlbum = remember(index.photos) { index.photos.groupingBy { it.albumId }.eachCount() }
    val thumbByPhotoId = remember(index.photos) { index.photos.associate { it.id to (it.cachedThumbPath to it.mediaType) } }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text("Master Archive", fontWeight = FontWeight.Bold, color = PhotoIvory)
                    Text(
                        "${index.albums.size} ${if (index.albums.size == 1) "album" else "albums"} · ${index.photos.size} ${if (index.photos.size == 1) "item" else "items"}",
                        color = PhotoMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onSyncArchive) { Text("Sync") }
                    Button(
                        onClick = onNewAlbum,
                        colors = ButtonDefaults.buttonColors(containerColor = PhotoAmber, contentColor = PhotoBg),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Album")
                    }
                }
            }
        }

        if (sortedAlbums.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(PhotoSurface)
                        .border(1.dp, PhotoBorder, RoundedCornerShape(14.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("No archived albums yet", fontWeight = FontWeight.Bold, color = PhotoIvory)
                    Text(
                        "Albums appear automatically when you bulk-import your Shared Family Takeout or archive keepers from Triage. Each album writes its own human-readable album.md and album.json into your Master Archive.",
                        color = PhotoMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        } else {
            items(sortedAlbums, key = { it.id }) { album ->
                val count = countsByAlbum[album.id] ?: 0
                val isNeedsReview = album.year <= 0
                val cover = thumbByPhotoId[album.coverPhotoId]
                    ?: index.photos.firstOrNull { it.albumId == album.id }?.let { it.cachedThumbPath to it.mediaType }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(PhotoSurface)
                        .border(
                            width = if (isNeedsReview) 1.5.dp else 1.dp,
                            color = if (isNeedsReview) PhotoAmber.copy(alpha = 0.7f) else PhotoBorder,
                            shape = RoundedCornerShape(14.dp),
                        )
                        .clickable { onOpenAlbum(album.id) }
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PhotoThumbBox(
                        thumbPath = cover?.first.orEmpty(),
                        mediaType = cover?.second ?: PhotoMediaType.PHOTO,
                        modifier = Modifier.size(68.dp),
                    )
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            album.title,
                            fontWeight = FontWeight.Bold,
                            color = if (isNeedsReview) PhotoAmber else PhotoIvory,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val dateInfo = PhotoArchiveCodec.formatAlbumDateLabel(album)
                        Text(
                            "$count ${if (count == 1) "item" else "items"} · $dateInfo",
                            color = PhotoMuted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (album.notesMarkdown.isNotBlank()) {
                            Text(
                                album.notesMarkdown.lines().firstOrNull { it.isNotBlank() }.orEmpty(),
                                color = PhotoIvory.copy(alpha = 0.8f),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun AlbumDetailScreen(
    album: PhotoAlbumRecord,
    photos: List<ArchivedPhotoRecord>,
    hasGeminiKey: Boolean,
    busy: Boolean,
    onSaveNotesAndMeta: (title: String, location: String, tags: List<String>, notes: String) -> Unit,
    onAiDraftNotes: (quickNotes: String, onDrafted: (String) -> Unit) -> Unit,
    onAiTagAlbumPhotos: () -> Unit,
    onEditPhoto: (ArchivedPhotoRecord) -> Unit,
) {
    var title by remember(album.id) { mutableStateOf(album.title) }
    var location by remember(album.id) { mutableStateOf(album.locationSummary) }
    var tagsText by remember(album.id) { mutableStateOf(album.tags.joinToString(", ")) }
    var notes by remember(album.id) { mutableStateOf(album.notesMarkdown) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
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
                Text("Album Notes & Metadata (album.md)", fontWeight = FontWeight.Bold, color = PhotoAmber)
                Text(
                    "Folder: ${PhotoArchiveCodec.archiveYearFolderName(album.year)}/${album.folderName}",
                    color = PhotoMuted,
                    style = MaterialTheme.typography.labelSmall,
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Album title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = location,
                    onValueChange = { location = it },
                    label = { Text("Location") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = tagsText,
                    onValueChange = { tagsText = it },
                    label = { Text("Tags (comma separated)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Album notes / story (saved as album.md)") },
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !busy,
                        onClick = {
                            val parsedTags = tagsText.split(',').map { it.trim() }.filter { it.isNotBlank() }.distinct()
                            onSaveNotesAndMeta(title, location, parsedTags, notes)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = PhotoSage, contentColor = PhotoBg),
                    ) {
                        Text("Save & Sync album.md")
                    }
                    OutlinedButton(
                        enabled = !busy,
                        onClick = { onAiDraftNotes(notes) { drafted -> notes = drafted } },
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (hasGeminiKey) "AI Draft Notes" else "Draft Notes")
                    }
                    OutlinedButton(
                        enabled = !busy && photos.isNotEmpty(),
                        onClick = onAiTagAlbumPhotos,
                    ) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("AI Tag Photos")
                    }
                }
            }
        }

        item {
            Text(
                "${photos.size} Archived ${if (photos.size == 1) "Item" else "Items"}",
                fontWeight = FontWeight.SemiBold,
                color = PhotoIvory,
            )
        }

        items(photos, key = { it.id }) { photo ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(PhotoSurface)
                    .border(1.dp, PhotoBorder, RoundedCornerShape(12.dp))
                    .clickable { onEditPhoto(photo) }
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PhotoThumbBox(
                    thumbPath = photo.cachedThumbPath,
                    mediaType = photo.mediaType,
                    modifier = Modifier.size(64.dp),
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(photo.originalFileName, color = PhotoIvory, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${photo.takenDateIso.ifBlank { "Undated" }} · ${photo.sourceLabel}",
                        color = if (photo.takenDateIso.isBlank()) PhotoAmber else PhotoMuted,
                        style = MaterialTheme.typography.labelSmall,
                    )
                    if (photo.caption.isNotBlank()) {
                        Text(photo.caption, color = PhotoIvory.copy(alpha = 0.9f), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (photo.tags.isNotEmpty() || photo.peopleTags.isNotEmpty()) {
                        Text(
                            (photo.peopleTags.map { "@$it" } + photo.tags.map { "#$it" }).joinToString(" "),
                            color = PhotoAmber,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Icon(Icons.Default.Edit, contentDescription = "Edit photo", tint = PhotoMuted, modifier = Modifier.size(18.dp))
            }
        }
    }
}

// ── Tab 3: Search ─────────────────────────────────────────────────────────────

@Composable
private fun SearchTabContent(
    index: PhotoArchiveIndex,
    query: String,
    result: PhotoArchiveSearchAnswer?,
    busy: Boolean,
    hasGeminiKey: Boolean,
    onQueryChange: (String) -> Unit,
    onAskAi: () -> Unit,
    onOpenAlbum: (String) -> Unit,
    onInspectPhoto: (ArchivedPhotoRecord) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    label = { Text("Search albums, captions, tags, dates, or people") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        if (query.isNotBlank()) {
                            IconButton(onClick = { onQueryChange("") }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                )
                Button(
                    onClick = onAskAi,
                    enabled = !busy && query.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = PhotoAmber, contentColor = PhotoBg),
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (hasGeminiKey) "Ask Gemini Archive Search" else "Search Archive")
                }
            }
        }

        if (busy) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = PhotoAmber)
                    Text("Searching your Master Archive…", color = PhotoMuted)
                }
            }
        }

        if (result != null) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(PhotoSurfaceRaised)
                        .border(1.dp, PhotoAmber.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        if (result.usedGemini) "Gemini Archive Answer" else "Archive Matches",
                        color = PhotoAmber,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(result.answer, color = PhotoIvory, style = MaterialTheme.typography.bodyMedium)
                }
            }

            val albums = result.matchedAlbumIds.mapNotNull { id -> index.albums.firstOrNull { it.id == id } }
            if (albums.isNotEmpty()) {
                item { Text("Matching Albums", color = PhotoIvory, fontWeight = FontWeight.SemiBold) }
                items(albums, key = { "al_${it.id}" }) { album ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(PhotoSurface)
                            .border(1.dp, PhotoBorder, RoundedCornerShape(10.dp))
                            .clickable { onOpenAlbum(album.id) }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(album.title, color = PhotoIvory, fontWeight = FontWeight.Bold)
                            Text("${album.startDateIso}${if (album.locationSummary.isNotBlank()) " · ${album.locationSummary}" else ""}", color = PhotoMuted, style = MaterialTheme.typography.bodySmall)
                        }
                        Text("Open", color = PhotoAmber, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            val photos = result.matchedPhotoIds.mapNotNull { id -> index.photos.firstOrNull { it.id == id } }
            if (photos.isNotEmpty()) {
                item { Text("Matching Photos", color = PhotoIvory, fontWeight = FontWeight.SemiBold) }
                items(photos.take(40), key = { "ph_${it.id}" }) { photo ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(PhotoSurface)
                            .border(1.dp, PhotoBorder, RoundedCornerShape(10.dp))
                            .clickable { onInspectPhoto(photo) }
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PhotoThumbBox(photo.cachedThumbPath, photo.mediaType, Modifier.size(56.dp))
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

// ── Tab 4: Setup ──────────────────────────────────────────────────────────────

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun SetupTabContent(
    config: PhotoArchiveConfig,
    index: PhotoArchiveIndex,
    hasDriveCreds: Boolean,
    hasGeminiKey: Boolean,
    busy: Boolean,
    onImportDriveJsonFile: () -> Unit,
    onPasteDriveJson: () -> Unit,
    onConfigureGemini: () -> Unit,
    onConfigureArchiveTarget: () -> Unit,
    onSyncIndex: () -> Unit,
    onAddSource: () -> Unit,
    onEditSource: (PhotoIntakeSource) -> Unit,
    onScanSource: (PhotoIntakeSource) -> Unit,
    onImportZipForSource: (PhotoIntakeSource) -> Unit,
    onTrashProcessedZips: (PhotoIntakeSource) -> Unit,
    onOpenTakeoutGuide: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            SetupCard(title = "1. Google Drive & Gemini AI") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        Icons.Default.CloudDone,
                        contentDescription = null,
                        tint = if (hasDriveCreds) PhotoSage else PhotoMuted,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        if (hasDriveCreds) "Google Drive OAuth connected (shared with Genealogy)" else "Google Drive OAuth not configured yet",
                        color = PhotoIvory,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onImportDriveJsonFile, enabled = !busy) { Text("Import Drive JSON") }
                    OutlinedButton(onClick = onPasteDriveJson, enabled = !busy) { Text("Paste Drive JSON") }
                    OutlinedButton(onClick = onConfigureGemini, enabled = !busy) {
                        Text(if (hasGeminiKey) "Gemini Key Saved" else "Add Gemini Key")
                    }
                }
            }
        }

        item {
            SetupCard(title = "2. Canonical Master Archive Folder") {
                val target = config.archiveTarget
                Text(
                    if (target.isConfigured) {
                        "${target.folderName} (${target.locationKind.label})"
                    } else {
                        "Not configured — choose your Family Photos Archive folder in Google Drive or on your device."
                    },
                    color = if (target.isConfigured) PhotoSage else PhotoMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "Stores untouched original files under YYYY/Album/ alongside album.md, album.json, and index.json.",
                    color = PhotoMuted,
                    style = MaterialTheme.typography.labelSmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onConfigureArchiveTarget,
                        enabled = !busy,
                        colors = ButtonDefaults.buttonColors(containerColor = PhotoAmber, contentColor = PhotoBg),
                    ) { Text(if (target.isConfigured) "Change Folder" else "Choose Folder") }
                    if (target.isConfigured) {
                        OutlinedButton(onClick = onSyncIndex, enabled = !busy) { Text("Sync index.json") }
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("3. Google Takeout Sources", fontWeight = FontWeight.Bold, color = PhotoIvory)
                OutlinedButton(onClick = onAddSource, enabled = !busy) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Source")
                }
            }
        }

        items(config.sources, key = { it.id }) { src ->
            SetupCard(title = src.label) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SmallBadge(
                        src.mode.label,
                        if (src.mode == PhotoSourceMode.BULK_ARCHIVE) PhotoSage.copy(alpha = 0.2f) else PhotoAmber.copy(alpha = 0.2f),
                        if (src.mode == PhotoSourceMode.BULK_ARCHIVE) PhotoSage else PhotoAmber,
                    )
                    if (src.startDateIso.isNotBlank()) {
                        SmallBadge("From ${src.startDateIso}", PhotoSurfaceRaised, PhotoIvory)
                    } else {
                        SmallBadge("All dates", PhotoSurfaceRaised, PhotoMuted)
                    }
                }
                Text(
                    if (src.isConfigured) {
                        "${src.folderName.ifBlank { src.folderRef.take(28) }} · ${src.processedZipKeys.size} processed ${if (src.processedZipKeys.size == 1) "ZIP" else "ZIPs"}"
                    } else {
                        "No folder linked yet — tap Configure to paste a Google Drive folder link or pick a phone folder."
                    },
                    color = PhotoMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onEditSource(src) }, enabled = !busy) { Text("Configure") }
                    if (src.isConfigured) {
                        Button(
                            onClick = { onScanSource(src) },
                            enabled = !busy,
                            colors = ButtonDefaults.buttonColors(containerColor = PhotoAmber, contentColor = PhotoBg),
                        ) {
                            Text(if (src.mode == PhotoSourceMode.BULK_ARCHIVE) "Bulk Import Now" else "Scan Now")
                        }
                    }
                    OutlinedButton(onClick = { onImportZipForSource(src) }, enabled = !busy) { Text("Pick Local ZIP") }
                    if (src.pendingTrashZipIds.isNotEmpty()) {
                        OutlinedButton(onClick = { onTrashProcessedZips(src) }, enabled = !busy) {
                            Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Trash ${src.pendingTrashZipIds.size} ${if (src.pendingTrashZipIds.size == 1) "ZIP" else "ZIPs"}")
                        }
                    }
                }
            }
        }

        item {
            SetupCard(title = "Google Takeout Walkthrough & Phase 3 Readiness") {
                Text(
                    "Need a refresher on running the Shared Family seed export or renewing annual Incremental Takeout? Open the step-by-step guide below.",
                    color = PhotoMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
                val publishedCount = index.photos.count { it.publishedTo.isNotEmpty() }
                Text(
                    "Archive status: ${index.photos.size} curated ${if (index.photos.size == 1) "item" else "items"} ready for future viewer sync ($publishedCount published).",
                    color = PhotoSage,
                    style = MaterialTheme.typography.labelSmall,
                )
                OutlinedButton(onClick = onOpenTakeoutGuide) {
                    Text("Open Takeout Walkthrough")
                }
            }
        }
    }
}

@Composable
private fun SetupCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(PhotoSurface)
            .border(1.dp, PhotoBorder, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, fontWeight = FontWeight.Bold, color = PhotoIvory)
        content()
    }
}

@Composable
private fun SmallBadge(text: String, bg: Color, fg: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 7.dp, vertical = 3.dp),
    ) {
        Text(text, color = fg, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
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
                OutlinedTextField(
                    value = albumTitle,
                    onValueChange = { albumTitle = it },
                    label = { Text("Album name (leave blank for monthly)") },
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
                OutlinedTextField(
                    value = caption,
                    onValueChange = { caption = it },
                    label = { Text("Caption / memory note") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = location,
                    onValueChange = { location = it },
                    label = { Text("Location label") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = tagsText,
                    onValueChange = { tagsText = it },
                    label = { Text("Tags (comma separated)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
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
    albums: List<PhotoAlbumRecord>,
    onDismiss: () -> Unit,
    onSave: (takenDateIso: String, caption: String, location: String, tags: List<String>, people: List<String>, albumId: String) -> Unit,
) {
    var takenDateIso by remember { mutableStateOf(photo.takenDateIso) }
    var caption by remember { mutableStateOf(photo.caption) }
    var location by remember { mutableStateOf(photo.locationLabel) }
    var tagsText by remember { mutableStateOf(photo.tags.joinToString(", ")) }
    var peopleText by remember { mutableStateOf(photo.peopleTags.joinToString(", ")) }
    var selectedAlbumId by remember { mutableStateOf(photo.albumId) }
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
                                photo.takenDateIso.isBlank() -> "Enter a real date to automatically move this file out of Needs Date Review."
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
                if (albums.size > 1) {
                    Text("Album", style = MaterialTheme.typography.labelSmall, color = PhotoMuted)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
        title = { Text("Configure Takeout Source") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(value = label, onValueChange = { label = it }, label = { Text("Source label") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Import behavior", style = MaterialTheme.typography.labelSmall, color = PhotoMuted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PhotoSourceMode.entries.forEach { m ->
                        FilterChip(selected = mode == m, onClick = { mode = m }, label = { Text(m.label) })
                    }
                }
                Text("Folder type", style = MaterialTheme.typography.labelSmall, color = PhotoMuted)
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
                    label = { Text("Only include photos from date (YYYY-MM-DD, optional)") },
                    supportingText = {
                        Text(
                            if (startDateValid) {
                                "Leave blank for Shared Family seed; set a cutoff date for Mine & Wife so already-backed-up older photos are skipped automatically."
                            } else {
                                "Use YYYY-MM-DD format, such as 2026-06-01."
                            },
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
        title = { Text("Create Archive Album") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Album title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = yearText, onValueChange = { yearText = it }, label = { Text("Year") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = location, onValueChange = { location = it }, label = { Text("Location (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text("Initial album.md notes (optional)") }, minLines = 3, modifier = Modifier.fillMaxWidth())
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
        title = { Text("Master Archive Destination") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Paste a Google Drive folder URL/ID for cloud storage, or choose a local folder on your phone.", style = MaterialTheme.typography.bodySmall)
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
private fun PasteDriveConfigDialog(
    onDismiss: () -> Unit,
    onImport: (String) -> Unit,
) {
    var raw by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Paste Drive OAuth JSON") },
        text = {
            OutlinedTextField(
                value = raw,
                onValueChange = { raw = it },
                label = { Text("dr5-drive-config.json contents") },
                minLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { Button(enabled = raw.isNotBlank(), onClick = { onImport(raw) }) { Text("Import") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun GeminiKeyDialog(
    hasExisting: Boolean,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onClear: () -> Unit,
) {
    var key by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Gemini API Key") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Shared securely with the Genealogy workspace via Android Keystore. Used for AI photo tagging, album organization, album.md story drafting, and archive search.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text("Gemini API key") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (hasExisting) {
                    TextButton(onClick = onClear) { Text("Clear saved key", color = PhotoRose) }
                }
            }
        },
        confirmButton = { Button(enabled = key.isNotBlank(), onClick = { onSave(key) }) { Text("Save") } },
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
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Step 1 — Seed from Shared Family Account", fontWeight = FontWeight.Bold, color = PhotoAmber)
                Text(
                    "Sign into the Shared Family account at takeout.google.com → Deselect all → select only Google Photos → Next step → Delivery: Add to Drive → Export once (ZIP, 10 GB or 50 GB split). Share that Drive Takeout folder with your main account, paste its link into 'Shared Family (Seed)' in Setup (Bulk import all), and tap Bulk Import Now.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text("Step 2 — Ongoing Incremental Takeout (Mine & Wife)", fontWeight = FontWeight.Bold, color = PhotoAmber)
                Text(
                    "Sign into your account (and then your wife's) at takeout.google.com → Deselect all → select ONLY Google Photos → Next step → Delivery: Add to Drive → Frequency: Export every 2 months for 1 year (Incremental Takeout). Share each Takeout folder with your Drive account.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text("Step 3 — Set Start Date Cutoffs", fontWeight = FontWeight.Bold, color = PhotoAmber)
                Text(
                    "In Setup, enter the cutoff date (YYYY-MM-DD) for 'My Photos' and 'Wife's Photos' matching when you last backed up to the Shared Family account. Older photos are skipped automatically, and only newer ones enter your Triage queue.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { Button(onClick = onDismiss) { Text("Got it") } },
    )
}

private fun resolveDisplayName(context: android.content.Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
}.getOrNull()

private fun formatScanReport(report: TakeoutScanSummary): String {
    if (report.error != null) return "${report.sourceLabel}: ${report.error}"
    if (report.zipsScanned == 0) return "${report.sourceLabel}: No new Takeout ZIP files found."
    val parts = mutableListOf<String>()
    if (report.itemsBulkArchived > 0) parts.add("archived ${report.itemsBulkArchived}")
    if (report.itemsQueued > 0) parts.add("queued ${report.itemsQueued} for review")
    if (report.skippedBeforeCutoff > 0) parts.add("skipped ${report.skippedBeforeCutoff} older")
    if (report.skippedDuplicates > 0) parts.add("skipped ${report.skippedDuplicates} already known")
    val detail = if (parts.isEmpty()) "nothing new" else parts.joinToString(", ")
    return "${report.sourceLabel}: $detail."
}

private fun formatCommitSummary(summary: ArchiveCommitSummary): String {
    val parts = mutableListOf<String>()
    if (summary.archivedCount > 0) parts.add("Archived ${summary.archivedCount} ${if (summary.archivedCount == 1) "keeper" else "keepers"}")
    if (summary.skippedCount > 0) parts.add("cleared ${summary.skippedCount} skipped")
    if (summary.failedCount > 0) parts.add("${summary.failedCount} failed")
    val base = if (parts.isEmpty()) "Nothing to commit." else parts.joinToString(", ") + "."
    return if (summary.error != null) "$base (${summary.error})" else base
}
