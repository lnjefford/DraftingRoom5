package dev.draftingroom5.genealogy

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.draftingroom5.AppWorkspace
import dev.draftingroom5.AutomaticBackupStatus
import dev.draftingroom5.AppUpdateStatus
import dev.draftingroom5.BrandTitle
import dev.draftingroom5.BuildConfig
import dev.draftingroom5.UpdateSettingsPresentation
import dev.draftingroom5.WorkspaceDrawer
import dev.draftingroom5.updateSettingsPresentation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class GenealogyTab(val label: String, val icon: ImageVector) {
    TREE("Tree", Icons.Default.AccountTree),
    STORIES("Stories", Icons.Default.AutoStories),
    REVIEW("Review", Icons.Default.Checklist),
}

internal object GenealogyWorkspaceSession {
    var searchQuery by mutableStateOf("")
    var aiAnsweredQuery by mutableStateOf("")
    var aiAnswer by mutableStateOf<TreeQuestionAnswer?>(null)
    var aiAnswerBusy by mutableStateOf(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun clearSearch() {
        searchQuery = ""
        aiAnsweredQuery = ""
        aiAnswer = null
        aiAnswerBusy = false
    }

    fun askTreeAi(context: Context, db: GenealogyDatabase, query: String) {
        val q = query.trim()
        if (q.isBlank() || aiAnswerBusy) return
        val appContext = context.applicationContext
        aiAnswerBusy = true
        aiAnsweredQuery = q
        aiAnswer = null
        scope.launch {
            val res = GenealogyAiResearchEngine.askTreeQuestion(appContext, db, q)
            if (searchQuery.trim() == q) {
                aiAnswer = res
            }
            aiAnswerBusy = false
        }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun GenealogyWorkspaceScreen(
    onSwitchWorkspace: (AppWorkspace) -> Unit,
    onOpenPerson: (String) -> Unit,
    initialTab: GenealogyTab = GenealogyTab.TREE,
    initialTreeRootId: String? = null,
    pendingSharedText: String? = null,
    onConsumeSharedText: () -> Unit = {},
    backupStatus: AutomaticBackupStatus = AutomaticBackupStatus(),
    backupActionMessage: String? = null,
    onAutomaticBackupChange: (Boolean) -> Unit = {},
    onBackUpNow: () -> Unit = {},
    onRestoreLatest: () -> Unit = {},
    onOpenBackupSettings: () -> Unit = {},
    updatePresentation: UpdateSettingsPresentation = updateSettingsPresentation(AppUpdateStatus(), false, null, BuildConfig.VERSION_NAME),
    onUpdate: () -> Unit = {},
) {
    val context = LocalContext.current
    val db = remember { GenealogyDatabase.get(context) }
    val keyStore = remember { GenealogyAiKeyStore(context) }
    val driveCredStore = remember { GenealogyDriveCredentialStore(context) }
    val scope = rememberCoroutineScope()

    var selectedTab by rememberSaveable { mutableStateOf(initialTab) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    val searchQuery = GenealogyWorkspaceSession.searchQuery
    var treeRootId by rememberSaveable(initialTreeRootId) { mutableStateOf(initialTreeRootId) }
    var reviewFilter by rememberSaveable { mutableStateOf<ProposalKind?>(null) }
    var activeSharedText by remember { mutableStateOf<String?>(null) }
    var clipperModalRequest by remember { mutableStateOf<Pair<String, String?>?>(null) }
    LaunchedEffect(initialTab) { selectedTab = initialTab }
    LaunchedEffect(initialTreeRootId) { if (initialTreeRootId != null) treeRootId = initialTreeRootId }
    LaunchedEffect(pendingSharedText) {
        if (!pendingSharedText.isNullOrBlank()) {
            activeSharedText = pendingSharedText
            onConsumeSharedText()
        }
    }

    var reloadKey by remember { mutableIntStateOf(0) }
    var stats by remember { mutableStateOf(GenealogyStats()) }
    var statsLoaded by remember { mutableStateOf(false) }
    var hasGeminiKey by remember { mutableStateOf(keyStore.hasKey()) }
    var hasDriveConfig by remember { mutableStateOf(driveCredStore.hasConfig()) }
    val sharedSettingsRev = dev.draftingroom5.SharedAppSettingsBus.revision
    LaunchedEffect(sharedSettingsRev) {
        hasGeminiKey = keyStore.hasKey()
        hasDriveConfig = driveCredStore.hasConfig()
    }
    var mailboxBusy by remember { mutableStateOf(false) }
    var mailboxAutoPolled by remember { mutableStateOf(false) }
    var searchResults by remember { mutableStateOf<List<GenealogyPerson>>(emptyList()) }
    var pedigree by remember { mutableStateOf<PedigreeNode?>(null) }
    var treeFocusDetail by remember { mutableStateOf<GenealogyPersonDetail?>(null) }
    var dailyStories by remember { mutableStateOf<List<DailyFamilyStory>>(emptyList()) }
    var storyBusy by remember { mutableStateOf(false) }
    var proposals by remember { mutableStateOf<List<GenealogyProposal>>(emptyList()) }

    var importBusy by remember { mutableStateOf(false) }
    var importProgressText by remember { mutableStateOf<String?>(null) }
    var agentBusy by remember { mutableStateOf(false) }
    val aiAnswer = GenealogyWorkspaceSession.aiAnswer
    val aiAnswerBusy = GenealogyWorkspaceSession.aiAnswerBusy
    var bannerMessage by remember { mutableStateOf<String?>(null) }
    var resolvingConflict by remember { mutableStateOf<GenealogyProposal?>(null) }
    var directingProposal by remember { mutableStateOf<GenealogyProposal?>(null) }
    val keyboardController = LocalSoftwareKeyboardController.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch {
                    GenealogyResearchCoordinator.syncWithWorkManager(context)
                    reloadKey++
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importBusy = true
        importProgressText = "Starting import…"
        bannerMessage = null
        scope.launch {
            val fileName = resolveDisplayName(context, uri) ?: "family-tree.ged"
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        db.importGedcom(stream, fileName) { people, families ->
                            val msg = "Importing $fileName… %,d people · %,d families".format(Locale.US, people, families)
                            scope.launch { importProgressText = msg }
                        }
                    } ?: error("Could not read selected file.")
                }
            }
            importBusy = false
            importProgressText = null
            result.onSuccess { summary ->
                val extras = buildList {
                    if (summary.extractedMediaFiles > 0) {
                        val photoWord = if (summary.extractedMediaFiles == 1) "photo" else "photos"
                        add("${summary.extractedMediaFiles} $photoWord")
                    }
                    if (summary.extractedSourceFiles > 0) {
                        val docWord = if (summary.extractedSourceFiles == 1) "supporting document" else "supporting documents"
                        add("${summary.extractedSourceFiles} $docWord")
                    }
                }
                val extraText = if (extras.isNotEmpty()) " with ${extras.joinToString(" & ")}" else ""
                bannerMessage = "Imported %,d people & %,d families$extraText (GEDCOM ${summary.gedcomVersion}). Running initial audit…".format(
                    Locale.US, summary.personCount, summary.familyCount,
                )
                reloadKey++
                withContext(Dispatchers.IO) {
                    runCatching {
                        db.runLocalAudit(maxProposalsToAdd = 35)
                        GenealogyResearchWorker.schedulePeriodic(context, db.stats().agentEnabled)
                    }
                }
                reloadKey++
            }.onFailure { err ->
                bannerMessage = "Import failed: ${err.message ?: "Unrecognized GEDCOM file."}"
            }
        }
    }

    var externalBackupBusy by remember { mutableStateOf(false) }

    val exportGdzPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        externalBackupBusy = true
        bannerMessage = "Exporting GEDCOM 7.0 + Photos & Supporting Documents (.gdz)…"
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        db.exportGedcom7(out, asGdzArchive = true, includeExternalPhotos = true)
                    } ?: error("Could not open backup destination.")
                }
            }
            externalBackupBusy = false
            bannerMessage = res.fold(
                onSuccess = { "GEDCOM 7.0 (.gdz) backup with photos & supporting documents saved." },
                onFailure = { "Backup failed: ${it.message ?: "Try again."}" },
            )
            reloadKey++
        }
    }

    val exportGedPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        bannerMessage = "Exporting GEDCOM 7.0 (.ged)…"
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        db.exportGedcom7(out, asGdzArchive = false)
                    } ?: error("Could not open backup destination.")
                }
            }
            bannerMessage = res.fold(
                onSuccess = { "GEDCOM 7.0 (.ged) backup saved." },
                onFailure = { "Backup failed: ${it.message ?: "Try again."}" },
            )
            reloadKey++
        }
    }

    val backupFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        val label = resolveDisplayName(context, uri) ?: "DraftingRoom5-Genealogy-Backup.gdz"
        externalBackupBusy = true
        bannerMessage = "Syncing complete backup (.gdz) to $label…"
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                db.setMeta("backup_file_uri", uri.toString())
                db.setMeta("backup_file_label", label)
                db.setMeta("last_external_backup_error", "")
                db.backupToExternalTargetsNow()
            }
            externalBackupBusy = false
            bannerMessage = res.fold(
                onSuccess = { it },
                onFailure = { "Linked $label, but initial sync failed: ${it.message ?: "Try again."}" },
            )
            reloadKey++
        }
    }

    val backupFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        val label = resolveFolderLabel(uri)
        externalBackupBusy = true
        bannerMessage = "Setting up archive folder $label…"
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                db.setMeta("backup_folder_uri", uri.toString())
                db.setMeta("backup_folder_label", label)
                db.setMeta("last_external_backup_error", "")
                if (!db.hasData()) {
                    runCatching {
                        val imported = db.importFromSafFolderIfPresent(uri)
                        if (imported != null) {
                            "Loaded %,d people & %,d families from $label.".format(Locale.US, imported.personCount, imported.familyCount)
                        } else {
                            "Linked $label. Import a tree to populate your archive."
                        }
                    }
                } else {
                    db.backupToExternalTargetsNow()
                }
            }
            externalBackupBusy = false
            bannerMessage = res.fold(
                onSuccess = { it },
                onFailure = { "Linked $label, but sync failed: ${it.message ?: "Try again."}" },
            )
            reloadKey++
        }
    }

    val syncBundlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        mailboxBusy = true
        bannerMessage = "Merging RootsMagic bundle (.dr5sync.zip)…"
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        db.importSyncBundle(stream)
                    } ?: error("Could not read sync bundle.")
                }
            }
            mailboxBusy = false
            bannerMessage = res.fold(
                onSuccess = { s ->
                    "Merged RootsMagic bundle: ${s.peopleUpdated} updated, ${s.peopleInserted} added, ${s.mediaAdded} photos (${s.mediaDeduplicated} deduped), ${s.proposalsQueued} for Review."
                },
                onFailure = { "RootsMagic merge failed: ${it.message ?: "Invalid .dr5sync.zip"}" },
            )
            reloadKey++
        }
    }

    val driveConfigPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val raw = context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText().orEmpty()
                    driveCredStore.importFromJson(raw) ?: error("Invalid dr5-drive-config.json (missing OAuth credentials).")
                }
            }
            hasDriveConfig = driveCredStore.hasConfig()
            bannerMessage = res.fold(
                onSuccess = { cfg -> "Connected Direct Google Drive (${cfg.folderName.ifBlank { "auto-match Archive folder" }})." },
                onFailure = { "Drive config failed: ${it.message ?: "Try again."}" },
            )
            reloadKey++
        }
    }

    val runMailboxSync: (Boolean) -> Unit = { autoQueue ->
        if (!mailboxBusy) {
            mailboxBusy = true
            scope.launch {
                val report = GenealogyMailboxEngine.runFullSyncCycle(
                    context = context,
                    db = db,
                    autoQueueIfIdle = autoQueue,
                )
                mailboxBusy = false
                bannerMessage = report.error ?: report.summary
                reloadKey++
            }
        }
    }

    activeSharedText?.let { shared ->
        SharedUrlQuickCaptureDialog(
            sharedText = shared,
            db = db,
            onDismiss = { activeSharedText = null },
            onOpenInResearch = { url, personId ->
                activeSharedText = null
                clipperModalRequest = url to personId
            },
            onActionComplete = { msg ->
                activeSharedText = null
                bannerMessage = msg
                reloadKey++
            },
        )
    }

    clipperModalRequest?.let { (url, personId) ->
        ResearchClipperModalDialog(
            initialUrl = url,
            boundPersonId = personId,
            onDismiss = { clipperModalRequest = null },
            onClipSaved = { msg ->
                bannerMessage = msg
                reloadKey++
            },
            onOpenPerson = { pid ->
                clipperModalRequest = null
                onOpenPerson(pid)
            },
        )
    }

    LaunchedEffect(Unit) {
        GenealogyResearchCoordinator.syncWithWorkManager(context)
        withContext(Dispatchers.IO) {
            runCatching {
                val deletedOrphans = db.repairBrokenCapturedSources()
                if (deletedOrphans.isNotEmpty()) {
                    val merged = LinkedHashSet<String>().apply {
                        db.getMeta("pending_deleted_broken_sources")?.split('\n')
                            ?.map { it.trim().lowercase() }
                            ?.filter { it.isNotBlank() }
                            ?.let(::addAll)
                        addAll(deletedOrphans)
                    }
                    db.setMeta("pending_deleted_broken_sources", merged.joinToString("\n"))
                }
                val s = db.stats()
                if (s.personCount > 0 && s.agentEnabled) {
                    val migrated = db.getMeta("periodic_policy_v2") == "1"
                    GenealogyResearchWorker.schedulePeriodic(context, enabled = true, replaceExisting = !migrated)
                    if (!migrated) db.setMeta("periodic_policy_v2", "1")
                }
                GenealogyMailboxSyncWorker.schedulePeriodic(context, s.personCount > 0 && s.driveConnected && s.autoQueuePcResearch)
            }
        }
    }

    LaunchedEffect(stats.personCount, stats.driveConnected, stats.autoQueuePcResearch) {
        if (!mailboxAutoPolled && stats.personCount > 0 && stats.driveConnected) {
            mailboxAutoPolled = true
            val rep = GenealogyMailboxEngine.runFullSyncCycle(
                context = context,
                db = db,
                autoQueueIfIdle = stats.autoQueuePcResearch,
            )
            if (rep.resultsIngested > 0 || rep.candidatesQueuedForPc > 0) {
                if (rep.resultsIngested > 0) bannerMessage = rep.summary
                reloadKey++
            }
        }
    }

    LaunchedEffect(reloadKey, treeRootId, reviewFilter, GenealogyResearchCoordinator.completedVersion) {
        data class CoreWorkspace(
            val stats: GenealogyStats,
            val pedigree: PedigreeNode?,
            val focusDetail: GenealogyPersonDetail?,
        )
        val core = withContext(Dispatchers.IO) {
            runCatching {
                val currentStats = db.stats()
                val activeRoot = treeRootId ?: currentStats.homePersonId
                val ped = if (activeRoot != null && currentStats.personCount > 0) db.loadPedigree(activeRoot, generations = 3) else null
                val focus = if (activeRoot != null && currentStats.personCount > 0) db.getPersonDetail(activeRoot) else null
                CoreWorkspace(currentStats, ped, focus)
            }
        }
        core.onSuccess { data ->
            stats = data.stats
            statsLoaded = true
            pedigree = data.pedigree
            treeFocusDetail = data.focusDetail
            if (data.stats.personCount > 0) {
                val secondary = withContext(Dispatchers.IO) {
                    runCatching {
                        val stories = db.getDailyStories(limit = 60)
                        val props = db.getPendingProposals(kind = reviewFilter, limit = 80)
                        val lastAutoDate = db.getMeta("last_auto_story_date").orEmpty()
                        Triple(stories, props, lastAutoDate)
                    }
                }
                secondary.onSuccess { (stories, props, lastAutoDate) ->
                    dailyStories = stories
                    proposals = props
                    val todayIso = LocalDate.now().toString()
                    if (stories.none { it.storyDate == todayIso } && lastAutoDate != todayIso && !storyBusy) {
                        storyBusy = true
                        scope.launch {
                            val created = runCatching {
                                GenealogyAiResearchEngine.generateDailyStory(context, db, LocalDate.now(), forceNew = false)
                            }.getOrNull()
                            if (created != null) {
                                dailyStories = withContext(Dispatchers.IO) { db.getDailyStories(limit = 60) }
                            }
                            storyBusy = false
                        }
                    }
                }
            } else {
                dailyStories = emptyList()
                proposals = emptyList()
            }
        }.onFailure { err ->
            statsLoaded = true
            bannerMessage = "Could not load genealogy database: ${err.message ?: "Try again."}"
        }
    }

    val askTreeAi: () -> Unit = {
        val q = searchQuery.trim()
        if (q.isNotBlank() && !aiAnswerBusy) {
            keyboardController?.hide()
            GenealogyWorkspaceSession.askTreeAi(context, db, q)
        }
    }

    LaunchedEffect(searchQuery, reloadKey) {
        if (searchQuery.isBlank()) {
            searchResults = emptyList()
            if (GenealogyWorkspaceSession.aiAnswer != null || GenealogyWorkspaceSession.aiAnsweredQuery.isNotEmpty()) {
                GenealogyWorkspaceSession.clearSearch()
            }
        } else {
            if (searchQuery.trim() != GenealogyWorkspaceSession.aiAnsweredQuery) {
                GenealogyWorkspaceSession.aiAnswer = null
            }
            delay(150)
            searchResults = withContext(Dispatchers.IO) { db.searchPeople(searchQuery, limit = 40) }
        }
    }

    BackHandler(settingsOpen || searchQuery.isNotBlank()) {
        if (settingsOpen) settingsOpen = false else GenealogyWorkspaceSession.clearSearch()
    }

    WorkspaceDrawer(
        active = AppWorkspace.GENEALOGY,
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
            modifier = Modifier.fillMaxSize().background(GenBackground),
            containerColor = GenBackground,
            topBar = {
                TopAppBar(
                    title = {
                        when {
                            settingsOpen -> Text("Genealogy settings")
                            searchQuery.isNotBlank() -> Text("Search & Ask AI", color = GenIvory)
                            else -> BrandTitle("Genealogy", onLogoClick = openDrawer, activeWorkspace = AppWorkspace.GENEALOGY)
                        }
                    },
                    navigationIcon = {
                        when {
                            settingsOpen -> IconButton(onClick = { settingsOpen = false }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = GenIvory)
                            }
                            searchQuery.isNotBlank() -> IconButton(onClick = { GenealogyWorkspaceSession.clearSearch() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Exit search", tint = GenIvory)
                            }
                        }
                    },
                    actions = {
                        if (!settingsOpen) {
                            IconButton(onClick = { settingsOpen = true }) {
                                Icon(Icons.Default.Settings, contentDescription = "Genealogy settings", tint = GenMuted)
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = GenBackground),
                )
            },
            bottomBar = {
                if (!settingsOpen && searchQuery.isBlank()) {
                    NavigationBar(containerColor = GenBackgroundDeep) {
                        GenealogyTab.entries.forEach { tab ->
                            val selected = selectedTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { selectedTab = tab },
                                icon = {
                                    Box(contentAlignment = Alignment.Center) {
                                        Box(
                                            Modifier.size(46.dp).background(
                                                if (selected) GenGold else Color.Transparent,
                                                CircleShape,
                                            ),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(tab.icon, contentDescription = null, modifier = Modifier.size(24.dp))
                                        }
                                        if (tab == GenealogyTab.REVIEW && stats.pendingProposalCount > 0) {
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .height(17.dp)
                                                    .clip(RoundedCornerShape(999.dp))
                                                    .background(if (selected) GenIvory else GenGold)
                                                    .border(1.5.dp, GenBackgroundDeep, RoundedCornerShape(999.dp))
                                                    .padding(horizontal = 5.dp),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Text(
                                                    text = if (stats.pendingProposalCount > 99) "99+" else stats.pendingProposalCount.toString(),
                                                    color = GenBackgroundDeep,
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
                                    selectedIconColor = GenBackgroundDeep,
                                    selectedTextColor = GenGold,
                                    indicatorColor = Color.Transparent,
                                    unselectedIconColor = GenMuted,
                                    unselectedTextColor = GenMuted,
                                ),
                            )
                        }
                    }
                }
            },
        ) { padding ->
            if (settingsOpen) {
                GenealogySettingsContent(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    stats = stats,
                    automaticBackupsEnabled = backupStatus.enabled,
                    hasGeminiKey = hasGeminiKey,
                    onSaveGeminiKey = { key ->
                        val ok = keyStore.save(key)
                        hasGeminiKey = keyStore.hasKey()
                        bannerMessage = if (ok) "Gemini API key encrypted & saved." else "Enter a valid API key."
                        ok
                    },
                    onClearGeminiKey = {
                        keyStore.clear()
                        hasGeminiKey = false
                        bannerMessage = "Gemini API key removed."
                    },
                    onToggleAgent = { enabled ->
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                db.setMeta("agent_enabled", enabled.toString())
                                GenealogyResearchWorker.schedulePeriodic(context, enabled)
                            }
                            reloadKey++
                        }
                    },
                    onRunAuditNow = {
                        agentBusy = true
                        scope.launch {
                            val added = withContext(Dispatchers.IO) { db.runLocalAudit(maxProposalsToAdd = 40) }
                            agentBusy = false
                            val itemWord = if (added == 1) "item" else "items"
                            bannerMessage = "Local tree audit complete — $added new $itemWord added to Review."
                            reloadKey++
                        }
                    },
                    externalBackupBusy = externalBackupBusy,
                    onLinkBackupFile = { backupFilePicker.launch("DraftingRoom5-Genealogy-Backup.gdz") },
                    onUnlinkBackupFile = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                db.setMeta("backup_file_uri", "")
                                db.setMeta("backup_file_label", "")
                                db.setMeta("last_external_backup_error", "")
                            }
                            bannerMessage = "Google Drive auto-backup file unlinked."
                            reloadKey++
                        }
                    },
                    onLinkBackupFolder = { backupFolderPicker.launch(null) },
                    onUnlinkBackupFolder = {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                db.setMeta("backup_folder_uri", "")
                                db.setMeta("backup_folder_label", "")
                                db.setMeta("last_external_backup_error", "")
                            }
                            bannerMessage = "Shared backup folder unlinked."
                            reloadKey++
                        }
                    },
                    onSyncExternalBackupNow = {
                        if (!externalBackupBusy) {
                            externalBackupBusy = true
                            scope.launch {
                                val res = withContext(Dispatchers.IO) { db.backupToExternalTargetsNow() }
                                externalBackupBusy = false
                                bannerMessage = res.fold(
                                    onSuccess = { it },
                                    onFailure = { "Sync failed: ${it.message ?: "Try again."}" },
                                )
                                reloadKey++
                            }
                        }
                    },
                    onReloadFromArchive = {
                        if (!externalBackupBusy) {
                            externalBackupBusy = true
                            importProgressText = "Reloading clean backup from Google Drive…"
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    db.reloadFromLinkedArchiveTarget { people, families ->
                                        importProgressText = "Reloading… %,d people · %,d families".format(Locale.US, people, families)
                                    }
                                }
                                importProgressText = null
                                externalBackupBusy = false
                                bannerMessage = res.fold(
                                    onSuccess = { s ->
                                        "Reloaded %,d people, %,d sources, and %,d media files from Google Drive."
                                            .format(Locale.US, s.personCount, s.sourceCount, s.extractedMediaFiles)
                                    },
                                    onFailure = { "Reload failed: ${it.message ?: "Try again."}" },
                                )
                                reloadKey++
                            }
                        }
                    },
                    onImportGedcom = { importPicker.launch(arrayOf("*/*")) },
                    onExportGdz = { exportGdzPicker.launch("genealogy-backup-gedcom7.gdz") },
                    onExportGed = { exportGedPicker.launch("genealogy-backup-gedcom7.ged") },
                    mailboxBusy = mailboxBusy,
                    hasDriveConfig = hasDriveConfig,
                    onToggleAutoQueuePc = { enabled ->
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                db.setMeta("auto_queue_pc_research", enabled.toString())
                                GenealogyMailboxSyncWorker.schedulePeriodic(context, enabled && stats.driveConnected)
                            }
                            reloadKey++
                        }
                    },
                    onSyncPcMailboxNow = { runMailboxSync(true) },
                    onMergeRootsMagicBundle = { syncBundlePicker.launch(arrayOf("application/zip", "*/*")) },
                    onImportDriveConfig = { driveConfigPicker.launch(arrayOf("application/json", "*/*")) },
                    onClearDriveConfig = {
                        driveCredStore.clear()
                        hasDriveConfig = false
                        bannerMessage = "Direct Google Drive OAuth cleared."
                        reloadKey++
                    },
                )
            } else {
                Column(Modifier.fillMaxSize().padding(padding)) {
                    // Instant Search & Ask AI Bar
                    if (stats.personCount > 0 || searchQuery.isNotBlank()) {
                        TextField(
                            value = searchQuery,
                            onValueChange = { GenealogyWorkspaceSession.searchQuery = it },
                            placeholder = {
                                Text(
                                    if (stats.personCount > 0) {
                                        "Search %,d people or ask AI…".format(Locale.US, stats.personCount)
                                    } else {
                                        "Search people or ask AI…"
                                    },
                                    color = GenMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = GenMuted) },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(onClick = askTreeAi, enabled = !aiAnswerBusy) {
                                            if (aiAnswerBusy) {
                                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = GenGold)
                                            } else {
                                                Icon(Icons.Default.AutoAwesome, contentDescription = "Ask AI about your tree", tint = GenGold)
                                            }
                                        }
                                        IconButton(onClick = { GenealogyWorkspaceSession.clearSearch() }) {
                                            Icon(Icons.Default.Clear, contentDescription = "Clear search", tint = GenMuted)
                                        }
                                    }
                                }
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { askTreeAi() }),
                            shape = RoundedCornerShape(999.dp),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = GenSurface,
                                unfocusedContainerColor = GenSurface,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                                focusedTextColor = GenIvory,
                                unfocusedTextColor = GenIvory,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .border(1.dp, GenBorder, RoundedCornerShape(999.dp)),
                        )
                    }

                    // Live Import / Research Status Banner (on Review tab, AI status lives inside the single AI Agent card)
                    val showingReviewTab = searchQuery.isBlank() && selectedTab == GenealogyTab.REVIEW && statsLoaded && stats.personCount > 0 && !importBusy
                    val activeResearch = GenealogyResearchCoordinator.isAnyActive
                    val activeBannerText = importProgressText
                        ?: bannerMessage
                        ?: if (showingReviewTab) null else GenealogyResearchCoordinator.liveStatusMessage
                    val showBannerSpinner = importBusy || (activeResearch && !showingReviewTab)
                    val showBannerStop = activeResearch && !importBusy && !showingReviewTab
                    if (importBusy || activeBannerText != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(GenSurfaceRaised)
                                .border(1.dp, GenGold.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (showBannerSpinner) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = GenGold)
                            }
                            Text(
                                text = activeBannerText.orEmpty(),
                                color = GenIvory,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            if (showBannerStop) {
                                TextButton(
                                    onClick = {
                                        bannerMessage = null
                                        GenealogyResearchCoordinator.cancelActive(context)
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                ) {
                                    Text("Stop", color = GenCoral, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                }
                            } else if (!importBusy) {
                                IconButton(
                                    onClick = {
                                        bannerMessage = null
                                        if (!showingReviewTab) GenealogyResearchCoordinator.dismissStatus()
                                    },
                                    modifier = Modifier.size(24.dp),
                                ) {
                                    Icon(Icons.Default.Clear, contentDescription = "Dismiss", tint = GenMuted, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }

                    // Body
                    if (searchQuery.isNotBlank()) {
                        SearchResultsList(
                            query = searchQuery,
                            results = searchResults,
                            photosFolderUri = stats.photosFolderUri,
                            aiAnswer = aiAnswer,
                            aiAnswerBusy = aiAnswerBusy,
                            onAskAi = askTreeAi,
                            onOpenPerson = onOpenPerson,
                        )
                    } else if (!statsLoaded && !importBusy) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = GenGold, strokeWidth = 2.5.dp)
                        }
                    } else if (stats.personCount == 0 && !importBusy) {
                        EmptyGenealogyOnboarding(
                            onImport = { importPicker.launch(arrayOf("*/*")) },
                            onOpenSettings = { settingsOpen = true },
                        )
                    } else {
                        when (selectedTab) {
                            GenealogyTab.TREE -> GenealogyTreeTab(
                                pedigree = pedigree,
                                focusDetail = treeFocusDetail,
                                homePersonId = stats.homePersonId,
                                photosFolderUri = stats.photosFolderUri,
                                latestStory = dailyStories.firstOrNull(),
                                storyBusy = storyBusy,
                                onFocusPerson = { treeRootId = it },
                                onOpenPerson = onOpenPerson,
                                onReturnHome = { treeRootId = stats.homePersonId },
                                onOpenStories = { selectedTab = GenealogyTab.STORIES },
                            )
                            GenealogyTab.STORIES -> GenealogyStoriesTab(
                                stories = dailyStories,
                                storyBusy = storyBusy,
                                hasGeminiKey = hasGeminiKey,
                                onDiscoverAnother = {
                                    if (!storyBusy) {
                                        storyBusy = true
                                        scope.launch {
                                            val created = runCatching {
                                                GenealogyAiResearchEngine.generateDailyStory(context, db, LocalDate.now(), forceNew = true)
                                            }.getOrNull()
                                            if (created != null) {
                                                dailyStories = withContext(Dispatchers.IO) { db.getDailyStories(limit = 60) }
                                            } else {
                                                bannerMessage = "No additional family stories found yet."
                                            }
                                            storyBusy = false
                                        }
                                    }
                                },
                                onDeleteStory = { story ->
                                    scope.launch {
                                        withContext(Dispatchers.IO) { db.deleteDailyStory(story.id) }
                                        dailyStories = withContext(Dispatchers.IO) { db.getDailyStories(limit = 60) }
                                    }
                                },
                                onOpenPerson = onOpenPerson,
                                onOpenSettings = { settingsOpen = true },
                            )
                            GenealogyTab.REVIEW -> GenealogyReviewTab(
                                stats = stats,
                                hasGeminiKey = hasGeminiKey,
                                agentBusy = agentBusy || GenealogyResearchCoordinator.activeBatchRunning,
                                mailboxBusy = mailboxBusy,
                                onSyncPcMailbox = { runMailboxSync(true) },
                                investigatingProposalId = GenealogyResearchCoordinator.activeProposalId,
                                liveStatusMessage = GenealogyResearchCoordinator.liveStatusMessage,
                                onDismissStatus = { GenealogyResearchCoordinator.dismissStatus() },
                                filter = reviewFilter,
                                proposals = proposals,
                                onFilterChange = { reviewFilter = it },
                                onRunNow = {
                                    bannerMessage = null
                                    GenealogyResearchCoordinator.enqueueBatch(context, maxPeople = 5)
                                },
                                onFixAllIssues = { kindFilter, count ->
                                    bannerMessage = null
                                    if (!hasGeminiKey) {
                                        settingsOpen = true
                                    } else {
                                        GenealogyResearchCoordinator.enqueueFixAllIssues(context, kindFilter, count)
                                    }
                                },
                                onStopResearch = {
                                    bannerMessage = null
                                    GenealogyResearchCoordinator.cancelActive(context)
                                },
                                onInvestigate = { proposal ->
                                    bannerMessage = null
                                    GenealogyResearchCoordinator.enqueueInvestigation(context, proposal)
                                },
                                onResolveConflict = { proposal ->
                                    resolvingConflict = proposal
                                },
                                onDirectAi = { proposal ->
                                    directingProposal = proposal
                                },
                                onApprove = { proposal ->
                                    scope.launch {
                                        withContext(Dispatchers.IO) { db.approveProposal(proposal.id) }
                                        val dupVerdict = runCatching { JSONObject(proposal.proposedChangesJson).optString("verdict") }.getOrDefault("")
                                        val isDistinctDup = proposal.kind == ProposalKind.DUPLICATE &&
                                            (dupVerdict.equals("DISTINCT", ignoreCase = true) || proposal.headline.contains("distinct", ignoreCase = true))
                                        bannerMessage = when {
                                            isDistinctDup -> "Profiles kept separate & cleaned up with archived sources."
                                            proposal.kind == ProposalKind.DUPLICATE -> "Profiles merged."
                                            else -> "Evidence applied to ${proposal.personName}."
                                        }
                                        reloadKey++
                                    }
                                },
                                onReject = { proposal ->
                                    scope.launch {
                                        withContext(Dispatchers.IO) { db.rejectProposal(proposal.id) }
                                        reloadKey++
                                    }
                                },
                                onOpenPerson = onOpenPerson,
                                onOpenSettings = { settingsOpen = true },
                                onOpenUrl = { url -> runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } },
                            )
                        }
                    }
                }
            }
        }
    }

    resolvingConflict?.let { conflictProposal ->
        ResolveConflictDialog(
            proposal = conflictProposal,
            db = db,
            onDismiss = { resolvingConflict = null },
            onResolved = { summary ->
                resolvingConflict = null
                bannerMessage = summary
                reloadKey++
            },
        )
    }

    directingProposal?.let { targetProposal ->
        DirectAiProposalDialog(
            proposal = targetProposal,
            hasGeminiKey = hasGeminiKey,
            onOpenSettings = {
                directingProposal = null
                settingsOpen = true
            },
            onDismiss = { directingProposal = null },
            onSubmit = { instruction ->
                directingProposal = null
                bannerMessage = null
                GenealogyResearchCoordinator.enqueueDirectedRevision(context, targetProposal, instruction)
            },
        )
    }
}

@Composable
private fun EmptyGenealogyOnboarding(onImport: () -> Unit, onOpenSettings: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(GenSurfaceRaised)
                .border(1.5.dp, GenGold, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.AccountTree, contentDescription = null, tint = GenGold, modifier = Modifier.size(36.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text("Your Family Archive", color = GenIvory, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            "Import a GEDCOM 5.5.1 or 7.0 (.ged / .gdz) file directly from your phone or Google Drive. Your tree stays indexed privately on-device for instant search, pedigree walks, AI validation, and GEDCOM 7.0 backups.",
            color = GenMuted,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onImport,
            shape = RoundedCornerShape(999.dp),
            colors = ButtonDefaults.buttonColors(containerColor = GenGold, contentColor = GenBackground),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp),
        ) {
            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Import .ged or .gdz file", fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(10.dp))
        TextButton(onClick = onOpenSettings) {
            Text("Configure Gemini AI key & Photos folder", color = GenGold)
        }
    }
}

@Composable
private fun SearchResultsList(
    query: String,
    results: List<GenealogyPerson>,
    photosFolderUri: String?,
    aiAnswer: TreeQuestionAnswer?,
    aiAnswerBusy: Boolean,
    onAskAi: () -> Unit,
    onOpenPerson: (String) -> Unit,
) {
    val looksLikeQuestion = remember(query) { GenealogyGraph.looksLikeTreeQuestion(query) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // AI Question / Answer Card
        val cardShape = RoundedCornerShape(16.dp)
        when {
            aiAnswerBusy -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(GenSurfaceRaised)
                        .border(1.dp, GenGold.copy(alpha = 0.65f), cardShape)
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = GenGold)
                    Column(Modifier.weight(1f)) {
                        Text("AI TREE ANALYSIS", color = GenGold, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp)
                        Text("Analyzing direct ancestors, pedigree origins, and tree notes…", color = GenMuted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            aiAnswer != null -> {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(GenSurfaceRaised)
                        .border(1.2.dp, (if (aiAnswer.error != null) GenCoral else GenGold).copy(alpha = 0.65f), cardShape)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = if (aiAnswer.error != null) GenCoral else GenGold,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = if (aiAnswer.error != null) "AI QUESTION ERROR" else "AI TREE ANSWER",
                            color = if (aiAnswer.error != null) GenCoral else GenGold,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.1.sp,
                        )
                    }
                    Text(
                        text = aiAnswer.error ?: aiAnswer.answer,
                        color = GenIvory,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (aiAnswer.mentionedPeople.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("MENTIONED IN TREE", color = GenMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.9.sp)
                            aiAnswer.mentionedPeople.forEach { mentioned ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(GenSurface)
                                        .border(1.dp, GenBorder.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                                        .clickable { onOpenPerson(mentioned.id) }
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(mentioned.name, color = GenIvory, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (mentioned.detail.isNotBlank()) {
                                            Text(mentioned.detail, color = GenMuted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                    Icon(Icons.Default.ChevronRight, contentDescription = "Open profile", tint = GenGold, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            }
            query.trim().length >= 3 -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(if (looksLikeQuestion) GenSurfaceRaised else GenSurface)
                        .border(1.dp, if (looksLikeQuestion) GenGold.copy(alpha = 0.7f) else GenBorder.copy(alpha = 0.8f), cardShape)
                        .clickable(onClick = onAskAi)
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = GenGold, modifier = Modifier.size(18.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "Ask AI about your tree",
                            color = GenGold,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "\"${query.trim()}\"",
                            color = GenIvory,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(GenGold)
                            .padding(horizontal = 12.dp, vertical = 5.dp),
                    ) {
                        Text("Ask", color = GenBackground, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        if (results.isEmpty()) {
            if (aiAnswer == null && !aiAnswerBusy) {
                Text(
                    text = if (looksLikeQuestion) "Tap \"Ask AI about your tree\" above or press Search to answer your question." else "No matching people found.",
                    color = GenMuted,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            Text("${results.size} people matches", color = GenMuted, style = MaterialTheme.typography.labelSmall)
            results.forEach { person ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(GenSurface)
                        .border(1.dp, GenBorder.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
                        .clickable { onOpenPerson(person.id) }
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    GenealogyPortraitAvatar(
                        initials = person.initials,
                        localPath = person.primaryPhotoLocalPath,
                        fileName = person.primaryPhotoFileName,
                        photosFolderUri = photosFolderUri,
                        size = 40.dp,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(person.fullName, color = GenIvory, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val place = person.birthPlace.ifBlank { person.deathPlace }
                        Text(
                            listOf(person.lifespanLabel, place).filter { it.isNotBlank() }.joinToString(" · "),
                            color = GenMuted,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(Icons.Default.ChevronRight, contentDescription = null, tint = GenMuted, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
private fun PedigreeDiagram(
    root: PedigreeNode,
    photosFolderUri: String?,
    onTapPerson: (String) -> Unit,
) {
    val father = root.father
    val mother = root.mother
    val pgf = father?.father
    val pgm = father?.mother
    val mgf = mother?.father
    val mgm = mother?.mother

    Box(Modifier.fillMaxWidth().height(258.dp)) {
        // Curved antique-gold Bezier branch connectors
        Canvas(Modifier.fillMaxSize()) {
            val col1End = size.width * 0.30f
            val col2Start = size.width * 0.36f
            val col2End = size.width * 0.63f
            val col3Start = size.width * 0.69f

            val rootY = size.height * 0.50f
            val fatherY = size.height * 0.25f
            val motherY = size.height * 0.75f
            val gpYs = listOf(0.125f, 0.375f, 0.625f, 0.875f).map { size.height * it }

            fun drawBranch(x1: Float, y1: Float, x2: Float, y2: Float) {
                val midX = (x1 + x2) / 2f
                val path = Path().apply {
                    moveTo(x1, y1)
                    cubicTo(midX, y1, midX, y2, x2, y2)
                }
                drawPath(path, GenGold.copy(alpha = 0.65f), style = Stroke(width = 1.6.dp.toPx()))
            }
            if (father != null) drawBranch(col1End, rootY, col2Start, fatherY)
            if (mother != null) drawBranch(col1End, rootY, col2Start, motherY)
            if (pgf != null) drawBranch(col2End, fatherY, col3Start, gpYs[0])
            if (pgm != null) drawBranch(col2End, fatherY, col3Start, gpYs[1])
            if (mgf != null) drawBranch(col2End, motherY, col3Start, gpYs[2])
            if (mgm != null) drawBranch(col2End, motherY, col3Start, gpYs[3])
        }

        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            // Generation 1 (Focus / Home)
            Box(Modifier.weight(0.32f), contentAlignment = Alignment.Center) {
                PedigreeMiniCard(root.person, photosFolderUri, highlighted = true, onClick = { onTapPerson(root.person.id) })
            }
            Spacer(Modifier.weight(0.04f))
            // Generation 2 (Parents)
            Column(Modifier.weight(0.29f).fillMaxSize(), verticalArrangement = Arrangement.SpaceEvenly) {
                PedigreeSlot(father?.person, "Father unknown", photosFolderUri, onTapPerson)
                PedigreeSlot(mother?.person, "Mother unknown", photosFolderUri, onTapPerson)
            }
            Spacer(Modifier.weight(0.04f))
            // Generation 3 (Grandparents)
            Column(Modifier.weight(0.31f).fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                PedigreeCompactSlot(pgf?.person, "Unknown", onTapPerson)
                PedigreeCompactSlot(pgm?.person, "Unknown", onTapPerson)
                PedigreeCompactSlot(mgf?.person, "Unknown", onTapPerson)
                PedigreeCompactSlot(mgm?.person, "Unknown", onTapPerson)
            }
        }
    }
}

@Composable
private fun PedigreeMiniCard(
    person: GenealogyPerson,
    photosFolderUri: String?,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (highlighted) Color(0xFF1F2A4A) else GenSurface)
            .border(if (highlighted) 1.5.dp else 1.dp, if (highlighted) GenGold else GenBorder, shape)
            .clickable(onClick = onClick)
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        GenealogyPortraitAvatar(
            initials = person.initials,
            localPath = person.primaryPhotoLocalPath,
            fileName = person.primaryPhotoFileName,
            photosFolderUri = photosFolderUri,
            size = if (highlighted) 34.dp else 26.dp,
            highlighted = highlighted,
        )
        Text(
            text = person.fullName,
            color = GenIvory,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = person.birthYear?.let { "b. $it" } ?: "",
            color = GenMuted,
            fontSize = 10.sp,
            maxLines = 1,
        )
    }
}

@Composable
private fun PedigreeSlot(
    person: GenealogyPerson?,
    emptyLabel: String,
    photosFolderUri: String?,
    onTap: (String) -> Unit,
) {
    if (person != null) {
        PedigreeMiniCard(person, photosFolderUri, highlighted = false, onClick = { onTap(person.id) })
    } else {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(GenBackground.copy(alpha = 0.5f))
                .border(1.dp, GenBorder.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                .padding(8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(emptyLabel, color = GenMuted.copy(alpha = 0.65f), fontSize = 10.sp, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun PedigreeCompactSlot(person: GenealogyPerson?, emptyLabel: String, onTap: (String) -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(shape)
            .background(if (person != null) GenSurface else GenBackground.copy(alpha = 0.4f))
            .border(1.dp, GenBorder.copy(alpha = if (person != null) 0.8f else 0.4f), shape)
            .then(if (person != null) Modifier.clickable { onTap(person.id) } else Modifier)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = person?.fullName ?: emptyLabel,
            color = if (person != null) GenIvory else GenMuted.copy(alpha = 0.55f),
            fontSize = 11.sp,
            fontWeight = if (person != null) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (person != null) {
            Text(person.lifespanLabel, color = GenMuted, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun GenealogyTreeTab(
    pedigree: PedigreeNode?,
    focusDetail: GenealogyPersonDetail?,
    homePersonId: String?,
    photosFolderUri: String?,
    latestStory: DailyFamilyStory?,
    storyBusy: Boolean,
    onFocusPerson: (String) -> Unit,
    onOpenPerson: (String) -> Unit,
    onReturnHome: () -> Unit,
    onOpenStories: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (pedigree == null) {
            Text("Select a Home person or search to explore your tree.", color = GenMuted)
        } else {
            val isAtHome = homePersonId != null && pedigree.person.id == homePersonId
            val frameShape = RoundedCornerShape(20.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(frameShape)
                    .background(Brush.verticalGradient(listOf(GenSurfaceRaised, GenSurface)))
                    .border(1.dp, GenGold.copy(alpha = 0.5f), frameShape)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (isAtHome) "YOUR LINEAGE · 3 GENERATIONS" else "CENTERED ON",
                            color = GenGold,
                            style = MaterialTheme.typography.labelSmall,
                            letterSpacing = 1.2.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = pedigree.person.fullName,
                            color = GenIvory,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!isAtHome && homePersonId != null) {
                        OutlinedButton(
                            onClick = onReturnHome,
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Default.Home, contentDescription = null, tint = GenGold, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Home", color = GenGold, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                Text(
                    text = "Tap any ancestor to walk upward · Tap center card for profile",
                    color = GenMuted,
                    style = MaterialTheme.typography.labelSmall,
                )
                PedigreeDiagram(
                    root = pedigree,
                    photosFolderUri = photosFolderUri,
                    onTapPerson = { id -> if (id == pedigree.person.id) onOpenPerson(id) else onFocusPerson(id) },
                )
                Button(
                    onClick = { onOpenPerson(pedigree.person.id) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = GenGold, contentColor = GenBackground),
                ) {
                    Text("Open ${pedigree.person.givenName.ifBlank { pedigree.person.fullName }}'s profile", fontWeight = FontWeight.Bold)
                }
            }

            if (focusDetail != null && focusDetail.spouseGroups.isNotEmpty()) {
                val spouses = focusDetail.spouseGroups.mapNotNull { it.spouse }.distinctBy { it.id }
                if (spouses.isNotEmpty()) {
                    Text(
                        text = if (spouses.size == 1) "SPOUSE" else "SPOUSES (${spouses.size})",
                        color = GenGold,
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 1.2.sp,
                    )
                    spouses.forEach { spouse ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(GenSurface)
                                .border(1.dp, GenBorder.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                                .clickable { onFocusPerson(spouse.id) }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            GenealogyPortraitAvatar(spouse.initials, spouse.primaryPhotoLocalPath, spouse.primaryPhotoFileName, photosFolderUri, size = 34.dp)
                            Column(Modifier.weight(1f)) {
                                Text(spouse.fullName, color = GenIvory, style = MaterialTheme.typography.bodyMedium)
                                Text(spouse.lifespanLabel, color = GenMuted, style = MaterialTheme.typography.labelSmall)
                            }
                            Text("Center >", color = GenGold, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                val descendants = focusDetail.spouseGroups.flatMap { it.children }.distinctBy { it.id }
                if (descendants.isNotEmpty()) {
                    Text(
                        text = if (descendants.size == 1) "WALK DOWN TO CHILD" else "WALK DOWN TO CHILDREN (${descendants.size})",
                        color = GenGold,
                        style = MaterialTheme.typography.labelSmall,
                        letterSpacing = 1.2.sp,
                    )
                    descendants.forEach { child ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(GenSurface)
                                .border(1.dp, GenBorder.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                                .clickable { onFocusPerson(child.id) }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            GenealogyPortraitAvatar(child.initials, child.primaryPhotoLocalPath, child.primaryPhotoFileName, photosFolderUri, size = 34.dp)
                            Column(Modifier.weight(1f)) {
                                Text(child.fullName, color = GenIvory, style = MaterialTheme.typography.bodyMedium)
                                Text(child.lifespanLabel, color = GenMuted, style = MaterialTheme.typography.labelSmall)
                            }
                            Text("Center >", color = GenGold, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            // Compact Daily Family Story Teaser
            if (latestStory != null || storyBusy) {
                val storyShape = RoundedCornerShape(18.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(storyShape)
                        .background(GenSurface)
                        .border(1.dp, GenBorder.copy(alpha = 0.85f), storyShape)
                        .clickable(onClick = onOpenStories)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = GenGold, modifier = Modifier.size(15.dp))
                            Text(
                                text = "TODAY'S FAMILY STORY",
                                color = GenGold,
                                style = MaterialTheme.typography.labelSmall,
                                letterSpacing = 1.2.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Text("All stories >", color = GenMuted, style = MaterialTheme.typography.labelSmall)
                    }
                    if (latestStory != null) {
                        Text(
                            text = latestStory.headline,
                            color = GenIvory,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (latestStory.relationshipLabel.isNotBlank()) {
                            Text(
                                text = "${latestStory.personName} · ${latestStory.relationshipLabel}",
                                color = GenGold.copy(alpha = 0.9f),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = latestStory.summary,
                            color = GenMuted,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = GenGold)
                            Text("Finding a story from your family notes…", color = GenMuted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun GenealogyReviewTab(
    stats: GenealogyStats,
    hasGeminiKey: Boolean,
    agentBusy: Boolean,
    mailboxBusy: Boolean,
    onSyncPcMailbox: () -> Unit,
    investigatingProposalId: String?,
    liveStatusMessage: String?,
    onDismissStatus: () -> Unit,
    filter: ProposalKind?,
    proposals: List<GenealogyProposal>,
    onFilterChange: (ProposalKind?) -> Unit,
    onRunNow: () -> Unit,
    onFixAllIssues: (ProposalKind?, Int) -> Unit,
    onStopResearch: () -> Unit,
    onInvestigate: (GenealogyProposal) -> Unit,
    onResolveConflict: (GenealogyProposal) -> Unit,
    onDirectAi: (GenealogyProposal) -> Unit,
    onApprove: (GenealogyProposal) -> Unit,
    onReject: (GenealogyProposal) -> Unit,
    onOpenPerson: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val anyActive = agentBusy || investigatingProposalId != null
    val fixAllFilter = when (filter) {
        ProposalKind.CONFLICT -> ProposalKind.CONFLICT
        ProposalKind.DUPLICATE -> ProposalKind.DUPLICATE
        else -> null
    }
    val fixAllCount = when (fixAllFilter) {
        ProposalKind.CONFLICT -> stats.uncheckedConflictCount
        ProposalKind.DUPLICATE -> stats.uncheckedDuplicateCount
        else -> stats.uncheckedConflictCount + stats.uncheckedDuplicateCount
    }
    val fixAllLabel = when (fixAllFilter) {
        ProposalKind.CONFLICT -> if (fixAllCount == 1) "Fix 1 conflict with AI" else "Fix all $fixAllCount conflicts with AI"
        ProposalKind.DUPLICATE -> if (fixAllCount == 1) "Verify 1 duplicate with AI" else "Verify all $fixAllCount duplicates with AI"
        else -> if (fixAllCount == 1) "Fix 1 active issue with AI" else "Fix all $fixAllCount active issues with AI"
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Unified AI Research Agent Card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(if (anyActive) GenSurfaceRaised else GenSurface)
                .border(1.dp, if (anyActive) GenGold.copy(alpha = 0.7f) else GenBorder.copy(alpha = 0.85f), RoundedCornerShape(16.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (anyActive) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = GenGold)
                } else {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(if (stats.agentEnabled) GenMint else GenMuted))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = when {
                            anyActive -> "AI Agent · Running in background"
                            stats.agentEnabled -> "AI Agent · Background (auto)"
                            else -> "AI Agent · Paused"
                        },
                        color = GenIvory,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (anyActive) {
                            liveStatusMessage?.takeIf { it.isNotBlank() } ?: "Safe to lock screen or switch apps"
                        } else {
                            "${stats.researchedCount} ancestors checked · ${if (hasGeminiKey) "Gemini + Web Search ready" else "Add Gemini key in Settings"}"
                        },
                        color = if (anyActive) GenIvory.copy(alpha = 0.85f) else GenMuted,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.clickable(enabled = !hasGeminiKey && !anyActive, onClick = onOpenSettings),
                    )
                    if (anyActive && !liveStatusMessage.isNullOrBlank()) {
                        Text(
                            text = "Safe to lock screen or switch apps",
                            color = GenMuted,
                            fontSize = 11.sp,
                        )
                    }
                }
                if (anyActive) {
                    OutlinedButton(
                        onClick = onStopResearch,
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text("Stop", color = GenCoral, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    OutlinedButton(
                        onClick = onRunNow,
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, tint = GenGold, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Run now", color = GenGold, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            if (!anyActive && fixAllCount > 0) {
                HorizontalDivider(color = GenBorder.copy(alpha = 0.55f))
                Button(
                    onClick = { onFixAllIssues(fixAllFilter, fixAllCount) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = GenGold, contentColor = GenBackground),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(fixAllLabel, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                }
            }
            if (!anyActive && !liveStatusMessage.isNullOrBlank()) {
                HorizontalDivider(color = GenBorder.copy(alpha = 0.55f))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = liveStatusMessage,
                        color = GenIvory.copy(alpha = 0.9f),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismissStatus, modifier = Modifier.size(22.dp)) {
                        Icon(Icons.Default.Clear, contentDescription = "Dismiss status", tint = GenMuted, modifier = Modifier.size(15.dp))
                    }
                }
            }
        }

        // Compact PC RootsMagic Queue Strip (Ancestry TreeShare + FamilySearch results land here in Review)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(GenSurface)
                .border(1.dp, GenBorder.copy(alpha = 0.75f), RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Default.CloudQueue,
                contentDescription = null,
                tint = if (stats.driveConnected) GenMint else GenMuted,
                modifier = Modifier.size(18.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "PC RootsMagic · Ancestry & FamilySearch",
                    color = GenIvory,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when {
                        !stats.driveConnected -> "Link Archive folder in Settings to auto-queue PC lookups."
                        !stats.lastPcSyncSummary.isNullOrBlank() -> stats.lastPcSyncSummary
                        stats.queuedPcPersonCount > 0 -> "${stats.queuedPcPersonCount} queued in ResearchQueue/ · results appear here."
                        else -> "Auto-queues candidates in ResearchQueue/ for RootsMagic."
                    },
                    color = GenMuted,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (stats.driveConnected) {
                OutlinedButton(
                    enabled = !mailboxBusy,
                    onClick = onSyncPcMailbox,
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    if (mailboxBusy) {
                        CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 2.dp, color = GenMint)
                    } else {
                        Text("Sync PC", color = GenMint, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            } else {
                TextButton(
                    onClick = onOpenSettings,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text("Setup", color = GenGold, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // Filter Chips
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChipPill("All", stats.pendingProposalCount, filter == null, GenGold) { onFilterChange(null) }
            FilterChipPill("Evidence", stats.pendingEvidenceCount, filter == ProposalKind.EVIDENCE, GenMint) { onFilterChange(ProposalKind.EVIDENCE) }
            FilterChipPill("Duplicates", stats.pendingDuplicateCount, filter == ProposalKind.DUPLICATE, GenGold) { onFilterChange(ProposalKind.DUPLICATE) }
            FilterChipPill("Conflicts", stats.pendingConflictCount, filter == ProposalKind.CONFLICT, GenCoral) { onFilterChange(ProposalKind.CONFLICT) }
        }

        if (proposals.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(GenSurface)
                    .border(1.dp, GenBorder.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = GenGold, modifier = Modifier.size(28.dp))
                Text("Queue is clear", color = GenIvory, style = MaterialTheme.typography.titleMedium)
                Text(
                    "Tap Run now to let Gemini investigate conflicts, verify duplicates, and gather supporting records & photos for your approval.",
                    color = GenMuted,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            proposals.forEach { proposal ->
                ProposalCard(
                    proposal = proposal,
                    isInvestigating = investigatingProposalId == proposal.id,
                    anyInvestigating = anyActive,
                    onInvestigate = { onInvestigate(proposal) },
                    onResolveConflict = { onResolveConflict(proposal) },
                    onDirectAi = { onDirectAi(proposal) },
                    onApprove = { onApprove(proposal) },
                    onReject = { onReject(proposal) },
                    onOpenPerson = { onOpenPerson(proposal.personId) },
                    onOpenSource = { if (proposal.sourceUrl.isNotBlank()) onOpenUrl(proposal.sourceUrl) },
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun FilterChipPill(
    label: String,
    count: Int,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(if (selected) accent else GenSurface)
            .border(1.dp, if (selected) accent else GenBorder, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = label,
            color = if (selected) GenBackground else GenIvory,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        )
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(if (selected) GenBackground.copy(alpha = 0.2f) else accent.copy(alpha = if (count > 0) 0.2f else 0.08f))
                .padding(horizontal = 6.dp, vertical = 1.dp),
        ) {
            Text(
                text = count.toString(),
                color = if (selected) GenBackground else if (count > 0) accent else GenMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun ProposalCard(
    proposal: GenealogyProposal,
    isInvestigating: Boolean,
    anyInvestigating: Boolean,
    onInvestigate: () -> Unit,
    onResolveConflict: () -> Unit,
    onDirectAi: () -> Unit,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    onOpenPerson: () -> Unit,
    onOpenSource: () -> Unit,
) {
    val context = LocalContext.current
    val accent = when (proposal.kind) {
        ProposalKind.EVIDENCE -> GenMint
        ProposalKind.DUPLICATE -> GenGold
        ProposalKind.CONFLICT -> GenCoral
    }
    val isDuplicateAiVerified = proposal.kind == ProposalKind.DUPLICATE && proposal.sourceName != "Local Tree Audit"
    val isConflictAiChecked = proposal.kind == ProposalKind.CONFLICT && proposal.sourceName != "Local Tree Audit"
    val badgeText = when (proposal.kind) {
        ProposalKind.EVIDENCE -> "${proposal.confidence}% CONFIDENCE · EVIDENCE"
        ProposalKind.DUPLICATE -> if (isDuplicateAiVerified) "${proposal.confidence}% · AI VERIFIED" else "${proposal.confidence}% · LIKELY DUPLICATE"
        ProposalKind.CONFLICT -> "${proposal.confidence}% · CONFLICT"
    }
    val thumb by produceState<Bitmap?>(initialValue = null, proposal.capturedImagePath) {
        value = if (proposal.capturedImagePath.isNotBlank()) {
            loadGenealogyBitmap(context, proposal.capturedImagePath, "", null, maxDim = 256)
        } else null
    }
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(GenSurface)
            .border(1.2.dp, accent.copy(alpha = 0.55f), shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(accent.copy(alpha = 0.18f))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(badgeText, color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.7.sp)
            }
            Text(proposal.sourceName, color = GenMuted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        Row(
            modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenPerson),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = proposal.personName,
                color = GenIvory,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            Icon(Icons.Default.ChevronRight, contentDescription = "Open profile", tint = GenMuted, modifier = Modifier.size(18.dp))
        }

        val provenanceInfo = remember(proposal.proposedChangesJson, proposal.kind, proposal.sourceName) {
            val obj = runCatching { JSONObject(proposal.proposedChangesJson) }.getOrNull()
            val level = obj?.optString("verificationLevel")?.trim().orEmpty()
            val hasArchive = obj?.optString("sourceArchivePath")?.isNotBlank() == true
            val quote = obj?.optString("verifiedQuote")?.trim().orEmpty()
            val isInternal = level == "INTERNAL_CLEANUP" ||
                proposal.sourceName == "Local Typo Audit" ||
                proposal.sourceName == "Record Cleanup" ||
                proposal.sourceName == "Local Tree Audit"
            when {
                level == "VERIFIED_SOURCE" || (proposal.kind == ProposalKind.EVIDENCE && hasArchive && !isInternal) ->
                    Triple("Verified from downloaded source", GenMint, quote)
                level == "USER_DIRECTED" ->
                    Triple("Applied from your direction", GenMint, quote)
                isInternal ->
                    Triple("Internal record audit — no external facts added", GenGold, "")
                proposal.kind == ProposalKind.EVIDENCE ->
                    Triple("Unverified lead — check original record before approving", GenCoral, "")
                else -> null
            }
        }
        if (provenanceInfo != null) {
            val (provLabel, provColor, provQuote) = provenanceInfo
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(provColor.copy(alpha = 0.12f))
                    .border(1.dp, provColor.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = provLabel,
                    color = provColor,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                )
                if (provQuote.isNotBlank()) {
                    Text(
                        text = "“$provQuote”",
                        color = GenIvory.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (proposal.kind == ProposalKind.DUPLICATE && !proposal.secondaryPersonName.isNullOrBlank()) {
            val dupChanges = remember(proposal.proposedChangesJson) {
                runCatching { JSONObject(proposal.proposedChangesJson) }.getOrNull()
            }
            val dupCleanupLines = remember(dupChanges, proposal.personName, proposal.secondaryPersonName) {
                fun summarizeChanges(label: String, obj: JSONObject?): String? {
                    if (obj == null || obj.length() == 0) return null
                    val parts = buildList {
                        obj.optString("givenName").takeIf { it.isNotBlank() }?.let { add("Given: $it") }
                        obj.optString("surname").takeIf { it.isNotBlank() }?.let { add("Surname: $it") }
                        GenealogyExternalArchives.normalizeSexCode(obj.optString("sex"))?.let {
                            add("Sex: ${if (it == "M") "Male" else "Female"}")
                        }
                        if (obj.optBoolean("clearBirthDate", false)) add("Remove birth date")
                        obj.optString("birthDate").takeIf { it.isNotBlank() }?.let { add("Birth: $it") }
                        obj.optString("birthPlace").takeIf { it.isNotBlank() }?.let { add("Birthplace: $it") }
                        if (obj.optBoolean("clearDeathDate", false)) add("Remove death date")
                        obj.optString("deathDate").takeIf { it.isNotBlank() }?.let { add("Death: $it") }
                        obj.optString("deathPlace").takeIf { it.isNotBlank() }?.let { add("Death place: $it") }
                        obj.optString("burialDate").takeIf { it.isNotBlank() }?.let { add("Burial: $it") }
                        obj.optString("burialPlace").takeIf { it.isNotBlank() }?.let { add("Burial place: $it") }
                        val evCount = obj.optJSONArray("events")?.length() ?: 0
                        if (evCount > 0) add("$evCount ${if (evCount == 1) "event" else "events"}")
                    }
                    return if (parts.isEmpty()) null else "+ $label: ${parts.joinToString(", ")}"
                }
                buildList {
                    summarizeChanges(proposal.personName.substringBefore(" ("), dupChanges?.optJSONObject("profileAChanges"))?.let(::add)
                    summarizeChanges(proposal.secondaryPersonName.orEmpty().substringBefore(" ("), dupChanges?.optJSONObject("profileBChanges"))?.let(::add)
                    val primaryArchived = dupChanges?.optString("sourceArchivePath")?.isNotBlank() == true
                    val extraCount = dupChanges?.optJSONArray("additionalSources")?.length() ?: 0
                    val totalSources = (if (primaryArchived) 1 else 0) + extraCount
                    if (totalSources > 1) {
                        add("+ Archives & links $totalSources supporting resources")
                    } else if (primaryArchived) {
                        add("+ Offline copy of verified source archived & linked")
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(GenBackground.copy(alpha = 0.6f))
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(proposal.personName, color = GenIvory, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Text("↔", color = GenGold, fontWeight = FontWeight.Bold)
                    Text(proposal.secondaryPersonName, color = GenIvory, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                }
                if (isDuplicateAiVerified && proposal.headline.isNotBlank()) {
                    Text(proposal.headline, color = GenGold, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                }
                if (dupCleanupLines.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(GenMint.copy(alpha = 0.1f))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        dupCleanupLines.forEach { line ->
                            Text(line, color = GenIvory, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        } else {
            val changeLines = remember(proposal.proposedChangesJson, proposal.headline) {
                val obj = runCatching { JSONObject(proposal.proposedChangesJson) }.getOrNull()
                buildList {
                    add("+ ${proposal.headline}")
                    obj?.optJSONObject("newRelative")?.let { nr ->
                        val rel = nr.optString("relationship").lowercase(Locale.US).replaceFirstChar { it.uppercase() }
                        val name = listOf(nr.optString("givenName"), nr.optString("surname")).filter { it.isNotBlank() }.joinToString(" ")
                        val anchor = nr.optString("anchorPersonName")
                        val dates = listOf(
                            nr.optString("birthDate").takeIf { it.isNotBlank() }?.let { "b. $it" },
                            nr.optString("deathDate").takeIf { it.isNotBlank() }?.let { "d. $it" },
                        ).filterNotNull().joinToString(", ")
                        val anchorPart = if (anchor.isNotBlank()) " of $anchor" else ""
                        val datePart = if (dates.isNotBlank()) " ($dates)" else ""
                        add("+ New $rel$anchorPart: $name$datePart")
                    }
                    obj?.optJSONArray("connectionFixes")?.let { fixes ->
                        for (i in 0 until fixes.length().coerceAtMost(5)) {
                            val fix = fixes.optJSONObject(i) ?: continue
                            val action = fix.optString("action").trim().uppercase(Locale.ROOT)
                            val name = listOf(fix.optString("givenName"), fix.optString("surname"))
                                .filter { it.isNotBlank() }
                                .joinToString(" ")
                                .ifBlank { fix.optString("relatedPersonName").ifBlank { fix.optString("relatedPersonId") } }
                            if (name.isBlank()) continue
                            val dates = listOf(
                                fix.optString("birthDate").takeIf { it.isNotBlank() }?.let { "b. $it" },
                                fix.optString("deathDate").takeIf { it.isNotBlank() }?.let { "d. $it" },
                            ).filterNotNull().joinToString(", ")
                            val dateSuffix = if (dates.isNotBlank()) " ($dates)" else ""
                            val line = when (action) {
                                "UNLINK_PARENT" -> "- Unlink parent: $name"
                                "UNLINK_SPOUSE" -> "- Unlink spouse: $name"
                                "UNLINK_CHILD" -> "- Unlink child: $name"
                                "ADD_FATHER" -> "+ Link/add father: $name$dateSuffix"
                                "ADD_MOTHER" -> "+ Link/add mother: $name$dateSuffix"
                                "ADD_PARENT", "LINK_PARENT" -> "+ Link/add parent: $name$dateSuffix"
                                "ADD_SPOUSE", "LINK_SPOUSE" -> "+ Link/add spouse: $name$dateSuffix"
                                "ADD_CHILD", "LINK_CHILD" -> "+ Link/add child: $name$dateSuffix"
                                else -> null
                            }
                            if (line != null) add(line)
                        }
                    }
                    obj?.optJSONArray("relatedPersonFixes")?.let { relFixes ->
                        for (i in 0 until relFixes.length().coerceAtMost(4)) {
                            val rf = relFixes.optJSONObject(i) ?: continue
                            val relLabel = rf.optString("relationship").trim().ifBlank { "Relative" }
                            val relName = rf.optString("personName").trim().ifBlank { rf.optString("personId").trim() }
                            if (relName.isBlank()) continue
                            val edits = buildList {
                                if (rf.optBoolean("clearBirthDate", false)) add("remove birth date")
                                rf.optString("birthDate").trim().takeIf { it.isNotBlank() }?.let { add("birth → $it") }
                                if (rf.optBoolean("clearBirthPlace", false)) add("clear birthplace")
                                rf.optString("birthPlace").trim().takeIf { it.isNotBlank() }?.let { add("birthplace → $it") }
                                if (rf.optBoolean("clearDeathDate", false)) add("remove death date")
                                rf.optString("deathDate").trim().takeIf { it.isNotBlank() }?.let { add("death → $it") }
                                rf.optString("deathPlace").trim().takeIf { it.isNotBlank() }?.let { add("death place → $it") }
                            }
                            if (edits.isNotEmpty()) {
                                add("+ Fix $relLabel $relName: ${edits.joinToString(", ")}")
                            }
                        }
                    }
                    obj?.optString("givenName")?.takeIf { it.isNotBlank() }?.let { add("+ Given name: $it") }
                    obj?.optString("surname")?.takeIf { it.isNotBlank() }?.let { add("+ Surname: $it") }
                    obj?.optString("aka")?.takeIf { it.isNotBlank() }?.let { add("+ Also known as: $it") }
                    obj?.optString("sex")?.let { GenealogyExternalArchives.normalizeSexCode(it) }?.let {
                        add("+ Sex: ${if (it == "M") "Male" else "Female"}")
                    }
                    if (obj?.optBoolean("clearBirthDate", false) == true) add("+ Remove birth date")
                    obj?.optString("birthDate")?.takeIf { it.isNotBlank() }?.let { add("+ Birth: $it") }
                    obj?.optString("birthPlace")?.takeIf { it.isNotBlank() }?.let { add("+ Birthplace: $it") }
                    if (obj?.optBoolean("clearDeathDate", false) == true) add("+ Remove death date")
                    obj?.optString("deathDate")?.takeIf { it.isNotBlank() }?.let { add("+ Death: $it") }
                    obj?.optString("deathPlace")?.takeIf { it.isNotBlank() }?.let { add("+ Death place: $it") }
                    obj?.optString("burialDate")?.takeIf { it.isNotBlank() }?.let { add("+ Burial: $it") }
                    obj?.optString("burialPlace")?.takeIf { it.isNotBlank() }?.let { add("+ Burial place: $it") }
                    obj?.optString("marriageDate")?.takeIf { it.isNotBlank() }?.let { add("+ Marriage: $it") }
                    obj?.optString("marriagePlace")?.takeIf { it.isNotBlank() }?.let { add("+ Marriage place: $it") }
                    obj?.optJSONArray("events")?.let { arr ->
                        for (i in 0 until arr.length().coerceAtMost(5)) {
                            val ev = arr.optJSONObject(i) ?: continue
                            val evSummary = listOf(
                                ev.optString("label"),
                                ev.optString("dateRaw"),
                                ev.optString("place"),
                            ).filter { it.isNotBlank() }.joinToString(" · ")
                            val evDesc = ev.optString("description").replace('\n', ' ').trim()
                            val descSuffix = if (evDesc.isNotBlank()) " — ${evDesc.take(70)}${if (evDesc.length > 70) "…" else ""}" else ""
                            if (evSummary.isNotBlank()) add("+ Event: $evSummary$descSuffix")
                        }
                        if (arr.length() > 5) {
                            val extra = arr.length() - 5
                            add("+ $extra more ${if (extra == 1) "event" else "events"}")
                        }
                    }
                    obj?.optJSONArray("eventUpdates")?.let { arr ->
                        for (i in 0 until arr.length().coerceAtMost(3)) {
                            val ev = arr.optJSONObject(i) ?: continue
                            val header = listOf(
                                ev.optString("label").ifBlank { "Existing event" },
                                ev.optString("dateRaw"),
                                ev.optString("place"),
                            ).filter { it.isNotBlank() }.joinToString(" · ")
                            val evDesc = ev.optString("description").replace('\n', ' ').trim()
                            val descSuffix = if (evDesc.isNotBlank()) " — ${evDesc.take(65)}${if (evDesc.length > 65) "…" else ""}" else ""
                            add("+ Update event: $header$descSuffix")
                        }
                        if (arr.length() > 3) {
                            val extra = arr.length() - 3
                            add("+ $extra more event ${if (extra == 1) "update" else "updates"}")
                        }
                    }
                    val cleanedNotesCount = obj?.optJSONArray("cleanedNotes")?.length() ?: 0
                    val deletedNotesCount = obj?.optJSONArray("deletedNoteIds")?.length() ?: 0
                    if (cleanedNotesCount > 0) {
                        val noteWord = if (cleanedNotesCount == 1) "note" else "notes"
                        add("+ Clean up & organize $cleanedNotesCount $noteWord")
                    } else {
                        obj?.optString("cleanedNote")?.takeIf { it.isNotBlank() }?.let {
                            val preview = it.replace('\n', ' ').take(140)
                            add("+ Cleaned note: $preview${if (it.length > 140) "…" else ""}")
                        }
                    }
                    if (deletedNotesCount > 0) {
                        val noteWord = if (deletedNotesCount == 1) "note" else "notes"
                        add("+ Move $deletedNotesCount $noteWord into discrete events")
                    }
                    val primaryArchived = obj?.optString("sourceArchivePath")?.isNotBlank() == true
                    val additionalSourcesArr = obj?.optJSONArray("additionalSources")
                    val extraSourceCount = additionalSourcesArr?.length() ?: 0
                    val totalArchivedCount = (if (primaryArchived) 1 else 0) + extraSourceCount
                    if (totalArchivedCount > 1) {
                        add("+ Archives & links $totalArchivedCount supporting resources:")
                        val primaryLabel = obj?.optString("sourceTitle")?.ifBlank { proposal.sourceName }.orEmpty()
                        if (primaryArchived && primaryLabel.isNotBlank()) add("  • $primaryLabel")
                        if (additionalSourcesArr != null) {
                            for (i in 0 until extraSourceCount.coerceAtMost(3)) {
                                val srcObj = additionalSourcesArr.optJSONObject(i) ?: continue
                                val title = srcObj.optString("title").ifBlank { srcObj.optString("url") }.trim()
                                if (title.isNotBlank()) add("  • ${title.take(72)}")
                            }
                            if (extraSourceCount > 3) {
                                val rem = extraSourceCount - 3
                                add("  • and $rem more ${if (rem == 1) "resource" else "resources"}")
                            }
                        }
                    } else if (primaryArchived) {
                        add("+ Offline copy of source downloaded & archived")
                    }
                    val linkedCount = obj?.optJSONArray("linkedPersonIds")?.length() ?: 0
                    if (linkedCount > 1) {
                        add("+ Links archived source to $linkedCount family members")
                    }
                    val extraImagesCount = obj?.optJSONArray("additionalImages")?.let { arr ->
                        (0 until arr.length()).count { arr.optJSONObject(it)?.optString("localPath")?.isNotBlank() == true }
                    } ?: 0
                    val totalImages = (if (proposal.capturedImagePath.isNotBlank()) 1 else 0) + extraImagesCount
                    if (totalImages == 1) {
                        add("+ 1 offline evidence image saved & linked")
                    } else if (totalImages > 1) {
                        add("+ $totalImages offline evidence images saved & linked")
                    }
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = 0.1f))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                changeLines.forEach { line ->
                    Text(line, color = GenIvory, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (thumb != null) {
                Image(
                    bitmap = thumb!!.asImageBitmap(),
                    contentDescription = "Captured evidence",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(64.dp).clip(RoundedCornerShape(10.dp)).border(1.dp, GenBorder, RoundedCornerShape(10.dp)),
                )
            }
            Text(proposal.reasoning, color = GenMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (proposal.kind) {
                ProposalKind.CONFLICT -> {
                    if (!isConflictAiChecked) {
                        Button(
                            enabled = !anyInvestigating,
                            onClick = onInvestigate,
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = GenGold, contentColor = GenBackground),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            if (isInvestigating) {
                                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = GenBackground)
                            } else {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(15.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (isInvestigating) "Researching…" else "Fix with AI",
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        OutlinedButton(
                            enabled = !isInvestigating,
                            onClick = onResolveConflict,
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text("Resolve", color = GenMint, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                        }
                    } else {
                        Button(
                            enabled = !isInvestigating,
                            onClick = onResolveConflict,
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = GenMint, contentColor = GenBackground),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Resolve", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    OutlinedButton(
                        enabled = !isInvestigating,
                        onClick = onReject,
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text("Dismiss", color = GenMuted, style = MaterialTheme.typography.labelMedium)
                    }
                }
                ProposalKind.DUPLICATE -> {
                    val dupObj = remember(proposal.proposedChangesJson) {
                        runCatching { JSONObject(proposal.proposedChangesJson) }.getOrNull()
                    }
                    val verdict = dupObj?.optString("verdict")?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotBlank() }
                        ?: if (proposal.headline.contains("distinct", ignoreCase = true)) "DISTINCT" else ""
                    val hasCleanup = (dupObj?.optJSONObject("profileAChanges")?.length() ?: 0) > 0 ||
                        (dupObj?.optJSONObject("profileBChanges")?.length() ?: 0) > 0 ||
                        dupObj?.optString("sourceArchivePath")?.isNotBlank() == true ||
                        proposal.sourceUrl.startsWith("http")
                    if (!isDuplicateAiVerified) {
                        Button(
                            enabled = !anyInvestigating,
                            onClick = onInvestigate,
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = GenGold, contentColor = GenBackground),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            if (isInvestigating) {
                                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = GenBackground)
                            } else {
                                Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(15.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (isInvestigating) "Verifying…" else "Verify with AI",
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                        OutlinedButton(
                            enabled = !isInvestigating,
                            onClick = onApprove,
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            Text("Merge", color = GenIvory, style = MaterialTheme.typography.labelMedium)
                        }
                    } else if (verdict == "DISTINCT") {
                        Button(
                            enabled = !isInvestigating,
                            onClick = onApprove,
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = GenMint, contentColor = GenBackground),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = if (hasCleanup) "Clean Up & Keep Separate" else "Keep Separate",
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    } else {
                        Button(
                            enabled = !isInvestigating,
                            onClick = onApprove,
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = GenGold, contentColor = GenBackground),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text("Merge Profiles", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    OutlinedButton(
                        enabled = !isInvestigating,
                        onClick = onReject,
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text("Dismiss", color = GenMuted, style = MaterialTheme.typography.labelMedium)
                    }
                }
                ProposalKind.EVIDENCE -> {
                    Button(
                        enabled = !isInvestigating,
                        onClick = onApprove,
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = GenBackground),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text("Approve & Apply", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        enabled = !isInvestigating,
                        onClick = onReject,
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text("Reject", color = GenMuted, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        // Secondary utility row: Direct AI tweak + Re-check/Re-verify + external Source link
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .clickable(enabled = !anyInvestigating, onClick = onDirectAi)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (isInvestigating && (proposal.kind == ProposalKind.EVIDENCE || isConflictAiChecked || isDuplicateAiVerified)) {
                        CircularProgressIndicator(Modifier.size(13.dp), strokeWidth = 1.8.dp, color = GenGold)
                    } else {
                        Icon(Icons.Default.Tune, contentDescription = null, tint = if (!anyInvestigating) GenGold else GenMuted, modifier = Modifier.size(15.dp))
                    }
                    Text(
                        text = if (isInvestigating && proposal.kind == ProposalKind.EVIDENCE) "Updating…" else "Direct AI",
                        color = if (!anyInvestigating || isInvestigating) GenGold else GenMuted,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                    )
                }

                if (isConflictAiChecked || isDuplicateAiVerified) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(enabled = !anyInvestigating, onClick = onInvestigate)
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, tint = if (!anyInvestigating) GenMuted else GenMuted.copy(alpha = 0.5f), modifier = Modifier.size(14.dp))
                        Text(
                            text = if (isDuplicateAiVerified) "Re-verify" else "Re-check",
                            color = if (!anyInvestigating) GenMuted else GenMuted.copy(alpha = 0.5f),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
            if (proposal.sourceUrl.isNotBlank()) {
                Row(
                    modifier = Modifier.clickable(onClick = onOpenSource).padding(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text("Source", color = GenGold, style = MaterialTheme.typography.labelSmall)
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, tint = GenGold, modifier = Modifier.size(14.dp))
                }
            }
        }
    }
}

@Composable
private fun ResolveConflictDialog(
    proposal: GenealogyProposal,
    db: GenealogyDatabase,
    onDismiss: () -> Unit,
    onResolved: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var person by remember(proposal.personId) { mutableStateOf<GenealogyPerson?>(null) }
    var options by remember(proposal.id) { mutableStateOf<List<ConflictResolutionOption>>(emptyList()) }
    var selectedIdx by remember(proposal.id) { mutableIntStateOf(0) }
    var customMode by remember(proposal.id) { mutableStateOf(false) }
    var customBirthDate by remember(proposal.id) { mutableStateOf("") }
    var customDeathDate by remember(proposal.id) { mutableStateOf("") }
    var attribution by remember(proposal.id) { mutableStateOf(ManualAttribution.selfFor(null)) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(proposal.id) {
        val loaded = withContext(Dispatchers.IO) {
            val detail = db.getPersonDetail(proposal.personId)
            val p = detail?.person ?: db.getPerson(proposal.personId)
            val parents = detail?.parents.orEmpty()
            val parentDetails = parents.mapNotNull { db.getPersonDetail(it.id) }
            val homeName = runCatching { db.getHomePersonDisplayName() }.getOrNull()
            Triple(p, homeName, p?.let { buildConflictResolutionOptions(it, proposal, parents, parentDetails) }.orEmpty())
        }
        val (p, homeName, builtOptions) = loaded
        person = p
        options = builtOptions
        customBirthDate = p?.birthDate.orEmpty()
        customDeathDate = p?.deathDate.orEmpty()
        attribution = ManualAttribution.selfFor(homeName)
        if (builtOptions.isNotEmpty()) {
            selectedIdx = builtOptions.indexOfFirst { it.recommended }.takeIf { it >= 0 } ?: 0
            customMode = false
        } else {
            customMode = true
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("Resolve conflict") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "${person?.fullName ?: proposal.personName} · ${proposal.headline}",
                    color = GenIvory,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                person?.let { p ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(GenBackground.copy(alpha = 0.65f))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Recorded birth", color = GenMuted, fontSize = 10.sp)
                            Text(p.birthDate.ifBlank { "None" }, color = GenIvory, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                        }
                        Column(Modifier.weight(1f)) {
                            Text("Recorded death", color = GenMuted, fontSize = 10.sp)
                            Text(p.deathDate.ifBlank { "None" }, color = GenIvory, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                        }
                    }
                }

                options.forEachIndexed { idx, opt ->
                    val isSelected = !customMode && selectedIdx == idx
                    val cardShape = RoundedCornerShape(12.dp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(cardShape)
                            .background(if (isSelected) GenMint.copy(alpha = 0.14f) else GenSurfaceRaised)
                            .border(1.2.dp, if (isSelected) GenMint else GenBorder, cardShape)
                            .clickable {
                                customMode = false
                                selectedIdx = idx
                            }
                            .padding(11.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = opt.label,
                                color = GenIvory,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            if (opt.recommended || opt.fromAi) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background((if (opt.fromAi) GenGold else GenMint).copy(alpha = 0.2f))
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = if (opt.fromAi) "AI" else "Recommended",
                                        color = if (opt.fromAi) GenGold else GenMint,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                        Text(opt.detail, color = GenMuted, style = MaterialTheme.typography.bodySmall)
                    }
                }

                // Custom dates choice
                val customShape = RoundedCornerShape(12.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(customShape)
                        .background(if (customMode) GenGold.copy(alpha = 0.12f) else GenSurfaceRaised)
                        .border(1.2.dp, if (customMode) GenGold else GenBorder, customShape)
                        .clickable { customMode = true }
                        .padding(11.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Edit birth and death dates manually",
                        color = GenIvory,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (customMode) {
                        GenealogyDateField(
                            label = "Birth date",
                            value = customBirthDate,
                            onValueChange = { customBirthDate = it },
                        )
                        GenealogyDateField(
                            label = "Death date",
                            value = customDeathDate,
                            onValueChange = { customDeathDate = it },
                        )
                    } else {
                        Text("Pick exact, ABT, BEF, or AFT dates or clear either date.", color = GenMuted, style = MaterialTheme.typography.bodySmall)
                    }
                }

                GenealogyAttributionField(
                    value = attribution,
                    db = db,
                    personId = proposal.personId,
                    onValueChange = { attribution = it },
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !saving && person != null,
                onClick = {
                    val p = person ?: return@Button
                    saving = true
                    scope.launch {
                        val chosenOption = if (customMode) null else options.getOrNull(selectedIdx)
                        if (!customMode && chosenOption == null) {
                            saving = false
                            return@launch
                        }
                        val bDate = if (customMode) customBirthDate.trim().takeIf { it.isNotBlank() } else chosenOption?.birthDate
                        val clearB = if (customMode) customBirthDate.trim().isBlank() else (chosenOption?.clearBirthDate == true)
                        val dDate = if (customMode) customDeathDate.trim().takeIf { it.isNotBlank() } else chosenOption?.deathDate
                        val clearD = if (customMode) customDeathDate.trim().isBlank() else (chosenOption?.clearDeathDate == true)
                        val unlinkPid = if (customMode) null else chosenOption?.unlinkParentId
                        val targetPid = if (customMode) null else chosenOption?.targetPersonId
                        val summaryLabel = if (customMode) "Updated dates manually" else chosenOption!!.label
                        withContext(Dispatchers.IO) {
                            db.resolveConflictProposal(
                                proposalId = proposal.id,
                                personId = p.id,
                                newBirthDate = bDate,
                                clearBirthDate = clearB,
                                newDeathDate = dDate,
                                clearDeathDate = clearD,
                                attribution = attribution,
                                resolutionSummary = summaryLabel,
                                unlinkParentId = unlinkPid,
                                targetPersonId = targetPid,
                            )
                        }
                        saving = false
                        val affectedName = if (!customMode) {
                            chosenOption?.targetPersonName?.takeIf { it.isNotBlank() } ?: p.fullName
                        } else {
                            p.fullName
                        }
                        onResolved("$summaryLabel for $affectedName (attributed to ${attribution.displayLabel}).")
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = GenMint, contentColor = GenBackground),
            ) {
                Text(if (saving) "Applying…" else "Apply resolution", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DirectAiProposalDialog(
    proposal: GenealogyProposal,
    hasGeminiKey: Boolean,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit,
) {
    var instruction by remember(proposal.id) { mutableStateOf("") }
    val quickPrompts = remember(proposal.id, proposal.kind, proposal.headline) {
        when (proposal.kind) {
            ProposalKind.CONFLICT -> listOf(
                "Death date is confirmed; remove the unsupported birth date and keep confirmed events",
                "Set birth date to ABT the death year assuming infant death or stillbirth",
                "Focus on burial and census records to verify the timeline",
            )
            ProposalKind.DUPLICATE -> listOf(
                "Keep separate and move the misattributed date to the right profile",
                "Keep the verdict, but do not change existing birth or death places",
                "Re-check parents and spouses before deciding whether to merge",
            )
            ProposalKind.EVIDENCE -> listOf(
                "Keep the structured events, but do not change existing birth or death dates",
                "Keep the record cleanup, but leave the original notes untouched",
                "Remove the unsupported birth date and log any burial details as an event",
            )
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Direct AI solution") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "${proposal.personName} · ${proposal.headline}",
                    color = GenIvory,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                if (!hasGeminiKey) {
                    Text(
                        text = "Add your Gemini API key in Genealogy → Settings to direct AI revisions.",
                        color = GenCoral,
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    Text(
                        text = "Tell AI what to keep, tweak, or drop from this proposal. It will revise this card in the background so you can review and approve.",
                        color = GenMuted,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = instruction,
                        onValueChange = { instruction = it },
                        label = { Text("Your direction or tweak") },
                        placeholder = { Text("e.g. Keep the burial event, but remove the birth date instead…") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text("Quick ideas", color = GenMuted, style = MaterialTheme.typography.labelSmall)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        quickPrompts.forEach { suggestion ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(GenSurfaceRaised)
                                    .border(1.dp, GenBorder, RoundedCornerShape(10.dp))
                                    .clickable { instruction = suggestion }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Text(suggestion, color = GenIvory, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (!hasGeminiKey) {
                Button(
                    onClick = onOpenSettings,
                    colors = ButtonDefaults.buttonColors(containerColor = GenGold, contentColor = GenBackground),
                ) {
                    Text("Open Settings", fontWeight = FontWeight.Bold)
                }
            } else {
                Button(
                    enabled = instruction.trim().isNotBlank(),
                    onClick = { onSubmit(instruction.trim()) },
                    colors = ButtonDefaults.buttonColors(containerColor = GenGold, contentColor = GenBackground),
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Update with AI", fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun GenealogyStoriesTab(
    stories: List<DailyFamilyStory>,
    storyBusy: Boolean,
    hasGeminiKey: Boolean,
    onDiscoverAnother: () -> Unit,
    onDeleteStory: (DailyFamilyStory) -> Unit,
    onOpenPerson: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "AI FAMILY STORIES",
                    color = GenGold,
                    style = MaterialTheme.typography.labelSmall,
                    letterSpacing = 1.3.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (hasGeminiKey) "Daily discoveries learned from your family notes" else "Add a Gemini key in Settings for richer AI stories",
                    color = GenMuted,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.clickable(enabled = !hasGeminiKey, onClick = onOpenSettings),
                )
            }
            OutlinedButton(
                enabled = !storyBusy,
                onClick = onDiscoverAnother,
                shape = RoundedCornerShape(999.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                if (storyBusy) {
                    CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp, color = GenGold)
                } else {
                    Icon(Icons.Default.Refresh, contentDescription = null, tint = GenGold, modifier = Modifier.size(15.dp))
                }
                Spacer(Modifier.width(5.dp))
                Text(if (storyBusy) "Finding…" else "New story", color = GenGold, style = MaterialTheme.typography.labelSmall)
            }
        }

        if (stories.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(GenSurface)
                    .border(1.dp, GenBorder.copy(alpha = 0.7f), RoundedCornerShape(18.dp))
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (storyBusy) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp, color = GenGold)
                    Text("Reading notes from your direct ancestors…", color = GenIvory, style = MaterialTheme.typography.bodyMedium)
                } else {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = GenGold, modifier = Modifier.size(28.dp))
                    Text("No family stories yet", color = GenIvory, style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Tap New story to let AI uncover an interesting story from your ancestors' notes and life records.",
                        color = GenMuted,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        } else {
            val featured = stories.first()
            FamilyStoryCard(
                story = featured,
                featured = true,
                onOpenPerson = { onOpenPerson(featured.personId) },
                onDelete = { onDeleteStory(featured) },
            )
            val past = stories.drop(1)
            if (past.isNotEmpty()) {
                val countWord = if (past.size == 1) "STORY" else "STORIES"
                Text(
                    text = "PAST STORIES · ${past.size} $countWord",
                    color = GenGold,
                    style = MaterialTheme.typography.labelSmall,
                    letterSpacing = 1.2.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp),
                )
                past.forEach { story ->
                    FamilyStoryCard(
                        story = story,
                        featured = false,
                        onOpenPerson = { onOpenPerson(story.personId) },
                        onDelete = { onDeleteStory(story) },
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun FamilyStoryCard(
    story: DailyFamilyStory,
    featured: Boolean,
    onOpenPerson: () -> Unit,
    onDelete: () -> Unit,
) {
    val dateLabel = remember(story.storyDate) {
        val today = LocalDate.now()
        runCatching {
            val d = LocalDate.parse(story.storyDate)
            when (d) {
                today -> "Today"
                today.minusDays(1) -> "Yesterday"
                else -> d.format(DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US))
            }
        }.getOrDefault(story.storyDate)
    }
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(
                if (featured) Brush.verticalGradient(listOf(GenSurfaceRaised, GenSurface))
                else Brush.verticalGradient(listOf(GenSurface, GenSurface)),
            )
            .border(
                width = if (featured) 1.2.dp else 1.dp,
                color = if (featured) GenGold.copy(alpha = 0.65f) else GenBorder.copy(alpha = 0.75f),
                shape = shape,
            )
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (featured) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = GenGold, modifier = Modifier.size(15.dp))
                }
                Text(
                    text = dateLabel.uppercase(Locale.US),
                    color = if (featured) GenGold else GenMuted,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.sp,
                )
                if (story.relationshipLabel.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(GenGold.copy(alpha = 0.16f))
                            .border(1.dp, GenGold.copy(alpha = 0.4f), RoundedCornerShape(999.dp))
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = story.relationshipLabel,
                            color = GenGold,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(28.dp)) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = "Remove story",
                    tint = GenMuted.copy(alpha = 0.75f),
                    modifier = Modifier.size(17.dp),
                )
            }
        }
        Text(
            text = story.headline,
            color = GenIvory,
            style = if (featured) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = story.summary,
            color = GenIvory.copy(alpha = 0.9f),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (story.highlightFact.isNotBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(GenGold.copy(alpha = 0.1f))
                    .border(1.dp, GenGold.copy(alpha = 0.28f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(GenGold))
                Text(
                    text = story.highlightFact,
                    color = GenGold,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(GenSurfaceRaised.copy(alpha = 0.85f))
                .border(1.dp, GenBorder.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                .clickable(onClick = onOpenPerson)
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = story.personName,
                    color = GenIvory,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text("Open full profile & notes", color = GenMuted, style = MaterialTheme.typography.labelSmall)
            }
            Icon(Icons.Default.ChevronRight, contentDescription = "Open profile", tint = GenGold, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun GenealogySettingsContent(
    modifier: Modifier,
    stats: GenealogyStats,
    automaticBackupsEnabled: Boolean,
    hasGeminiKey: Boolean,
    externalBackupBusy: Boolean,
    onSaveGeminiKey: (String) -> Boolean,
    onClearGeminiKey: () -> Unit,
    onToggleAgent: (Boolean) -> Unit,
    onRunAuditNow: () -> Unit,
    onLinkBackupFile: () -> Unit,
    onUnlinkBackupFile: () -> Unit,
    onLinkBackupFolder: () -> Unit,
    onUnlinkBackupFolder: () -> Unit,
    onSyncExternalBackupNow: () -> Unit,
    onReloadFromArchive: () -> Unit,
    onImportGedcom: () -> Unit,
    onExportGdz: () -> Unit,
    onExportGed: () -> Unit,
    mailboxBusy: Boolean,
    hasDriveConfig: Boolean,
    onToggleAutoQueuePc: (Boolean) -> Unit,
    onSyncPcMailboxNow: () -> Unit,
    onMergeRootsMagicBundle: () -> Unit,
    onImportDriveConfig: () -> Unit,
    onClearDriveConfig: () -> Unit,
) {
    var apiKeyDraft by remember { mutableStateOf("") }
    var showReloadConfirm by remember { mutableStateOf(false) }
    if (showReloadConfirm) {
        AlertDialog(
            onDismissRequest = { showReloadConfirm = false },
            title = { Text("Reload from Drive backup?") },
            text = {
                Text(
                    "This replaces the family tree, pending review items, and local captured sources on this phone with the backup currently saved in your linked Google Drive Archive folder.",
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showReloadConfirm = false
                        onReloadFromArchive()
                    },
                ) {
                    Text("Reload now", color = GenGold, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showReloadConfirm = false }) { Text("Cancel") }
            },
        )
    }
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Text("AI RESEARCH & VALIDATION", color = GenGold, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.5.sp)
        Text(
            if (hasGeminiKey) "Gemini API key is encrypted in Android Keystore."
            else "Get a free Gemini API key at aistudio.google.com/apikey to enable AI evidence validation and typo cleanup.",
            color = GenMuted,
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedTextField(
            value = apiKeyDraft,
            onValueChange = { apiKeyDraft = it },
            label = { Text(if (hasGeminiKey) "Replace Gemini API key" else "Gemini API key") },
            visualTransformation = PasswordVisualTransformation(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                enabled = apiKeyDraft.isNotBlank(),
                onClick = { if (onSaveGeminiKey(apiKeyDraft)) apiKeyDraft = "" },
                colors = ButtonDefaults.buttonColors(containerColor = GenGold, contentColor = GenBackground),
            ) { Text("Save key", fontWeight = FontWeight.Bold) }
            if (hasGeminiKey) {
                OutlinedButton(onClick = onClearGeminiKey) { Text("Clear key", color = GenCoral) }
            }
        }

        HorizontalDivider(color = GenBorder)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Ongoing background AI agent", color = GenIvory, style = MaterialTheme.typography.titleSmall)
                Text("Automatically runs in the background every few hours when connected (and continues even if your screen locks).", color = GenMuted, style = MaterialTheme.typography.bodySmall)
            }
            Switch(checked = stats.agentEnabled, onCheckedChange = onToggleAgent)
        }
        OutlinedButton(onClick = onRunAuditNow, modifier = Modifier.fillMaxWidth()) {
            Text("Run local tree audit (conflicts, typos & duplicates)", color = GenGold)
        }

        HorizontalDivider(color = GenBorder)
        Text("FAMILY ARCHIVE & BACKUPS", color = GenGold, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.5.sp)
        val locale = androidx.compose.ui.platform.LocalLocale.current.platformLocale
        val hasFolder = stats.backupFolderUri != null
        val hasFile = stats.backupFileUri != null
        val hasExternalTarget = hasFolder || hasFile
        var showManualExport by remember { mutableStateOf(false) }

        if (stats.personCount > 0) {
            val srcWord = if (stats.sourceCount == 1) "source" else "sources"
            Text(
                text = "%,d people · %,d families · %,d $srcWord".format(locale, stats.personCount, stats.familyCount, stats.sourceCount),
                color = GenMuted,
                style = MaterialTheme.typography.bodySmall,
            )
        }

        // Unified Archive Folder card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(GenSurface)
                .border(1.dp, if (hasExternalTarget) GenMint.copy(alpha = 0.55f) else GenBorder, RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = if (hasExternalTarget) "ARCHIVE FOLDER · AUTO-SYNC ON" else "ARCHIVE FOLDER",
                color = if (hasExternalTarget) GenMint else GenGold,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.1.sp,
            )
            if (hasFolder) {
                Text(
                    text = stats.backupFolderLabel ?: "Linked folder",
                    color = GenIvory,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = buildString {
                        append("Maintains DraftingRoom5-Genealogy-Backup.gdz, gedcom.ged, Photos/ (upload linked images here), Media/, and Sources/ automatically.")
                        stats.lastExternalBackupAtMillis?.let { ts ->
                            val formatted = Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault())
                                .format(DateTimeFormatter.ofPattern("MMM d, h:mm a", locale))
                            append(" Last synced: $formatted.")
                        }
                    },
                    color = GenMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
            } else if (hasFile) {
                Text(
                    text = stats.backupFileLabel ?: "DraftingRoom5-Genealogy-Backup.gdz",
                    color = GenIvory,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = buildString {
                        append("Auto-syncs complete .gdz archive (tree, photos & supporting documents) after changes and daily.")
                        stats.lastExternalBackupAtMillis?.let { ts ->
                            val formatted = Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault())
                                .format(DateTimeFormatter.ofPattern("MMM d, h:mm a", locale))
                            append(" Last synced: $formatted.")
                        }
                    },
                    color = GenMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                Text(
                    text = "Link one shared folder and the app automatically maintains your full backup (.gdz + .ged), a Photos/ folder for uploading linked images, plus Media/ and Sources/ for all supporting documents.",
                    color = GenMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            stats.lastExternalBackupError?.let { err ->
                Text(err, color = GenCoral, style = MaterialTheme.typography.labelSmall)
            }
            if (hasExternalTarget) {
                Button(
                    enabled = !externalBackupBusy,
                    onClick = onSyncExternalBackupNow,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = GenMint, contentColor = GenBackground),
                ) {
                    if (externalBackupBusy) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = GenBackground)
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(17.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(if (externalBackupBusy) "Syncing…" else "Sync now", fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    enabled = !externalBackupBusy,
                    onClick = { showReloadConfirm = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, tint = GenGold, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Reload from Drive backup", color = GenGold, fontWeight = FontWeight.SemiBold)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        enabled = !externalBackupBusy,
                        onClick = if (hasFolder) onLinkBackupFolder else onLinkBackupFile,
                    ) {
                        Text(if (hasFolder) "Change folder" else "Change file", color = GenGold, style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(
                        enabled = !externalBackupBusy,
                        onClick = {
                            if (hasFolder) onUnlinkBackupFolder()
                            if (hasFile) onUnlinkBackupFile()
                        },
                    ) {
                        Text("Unlink", color = GenCoral, style = MaterialTheme.typography.labelMedium)
                    }
                }
            } else {
                Button(
                    enabled = !externalBackupBusy,
                    onClick = onLinkBackupFolder,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = GenGold, contentColor = GenBackground),
                ) {
                    if (externalBackupBusy) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = GenBackground)
                    } else {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(if (externalBackupBusy) "Setting up folder…" else "Link Archive folder", fontWeight = FontWeight.Bold)
                }
                TextButton(
                    enabled = !externalBackupBusy,
                    onClick = onLinkBackupFile,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = "Can't pick a Google Drive folder? Auto-sync a single .gdz file instead",
                        color = GenMuted,
                        style = MaterialTheme.typography.labelSmall,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        // PC RootsMagic Sync Card (Ancestry TreeShare + FamilySearch via <ArchiveFolder>/ResearchQueue/)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(GenSurface)
                .border(1.dp, GenBorder.copy(alpha = 0.85f), RoundedCornerShape(14.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "PC ROOTSMAGIC · ANCESTRY & FAMILYSEARCH",
                color = GenGold,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.1.sp,
            )
            Text(
                text = "Uses your linked Archive folder's ResearchQueue/ subfolder to send Ancestry & FamilySearch lookup candidates to your PC RootsMagic tool, validate returned findings, stage them in Review, and purge completed files.",
                color = GenMuted,
                style = MaterialTheme.typography.bodySmall,
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Auto-queue candidates for PC", color = GenIvory, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        text = buildString {
                            append(if (stats.externalLinkCount > 0) "%,d external IDs linked".format(locale, stats.externalLinkCount) else "No external IDs linked yet")
                            if (stats.queuedPcPersonCount > 0) append(" · ${stats.queuedPcPersonCount} queued")
                        },
                        color = GenMuted,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                Switch(checked = stats.autoQueuePcResearch, onCheckedChange = onToggleAutoQueuePc)
            }
            stats.lastPcSyncSummary?.let { summary ->
                Text(summary, color = GenMint, style = MaterialTheme.typography.labelSmall)
            }
            Button(
                enabled = !mailboxBusy && (hasFolder || hasDriveConfig),
                onClick = onSyncPcMailboxNow,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = GenGold, contentColor = GenBackground),
            ) {
                if (mailboxBusy) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = GenBackground)
                } else {
                    Icon(Icons.Default.CloudQueue, contentDescription = null, modifier = Modifier.size(17.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(if (mailboxBusy) "Syncing PC queue…" else "Sync PC Queue Now", fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                enabled = !mailboxBusy,
                onClick = onMergeRootsMagicBundle,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.Download, contentDescription = null, tint = GenGold, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(8.dp))
                Text("Merge RootsMagic bundle (.dr5sync.zip)", color = GenIvory)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(enabled = !mailboxBusy, onClick = onImportDriveConfig) {
                    Text(
                        if (hasDriveConfig) "Replace Direct Drive JSON" else "Connect Direct Drive (JSON)",
                        color = GenGold,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                if (hasDriveConfig) {
                    TextButton(enabled = !mailboxBusy, onClick = onClearDriveConfig) {
                        Text("Disconnect", color = GenCoral, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        OutlinedButton(onClick = onImportGedcom, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Download, contentDescription = null, tint = GenGold, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Import tree (.ged or .gdz)", color = GenIvory)
        }

        TextButton(
            onClick = { showManualExport = !showManualExport },
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
        ) {
            Text(
                text = if (showManualExport) "Hide manual export options" else "Manual export (.gdz / .ged)",
                color = GenMuted,
                style = MaterialTheme.typography.labelMedium,
            )
        }
        if (showManualExport) {
            OutlinedButton(
                enabled = !externalBackupBusy,
                onClick = onExportGdz,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.CloudUpload, contentDescription = null, tint = GenGold, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Export one-time archive (.gdz)", color = GenGold)
            }
            OutlinedButton(onClick = onExportGed, modifier = Modifier.fillMaxWidth()) {
                Text("Export plain GEDCOM 7.0 (.ged)", color = GenMuted)
            }
        }
        if (!automaticBackupsEnabled) {
            Text(
                text = "Note: Turn on Automatic backups in the workspace drawer for automatic background syncing.",
                color = GenMuted,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

private fun resolveDisplayName(context: android.content.Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
}.getOrNull()

private fun resolveFolderLabel(treeUri: Uri): String = runCatching {
    val docId = DocumentsContract.getTreeDocumentId(treeUri).orEmpty()
    docId.substringAfterLast(':').substringAfterLast('/').ifBlank { docId.ifBlank { "Shared folder" } }
}.getOrDefault("Shared folder")
