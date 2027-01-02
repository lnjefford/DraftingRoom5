package dev.draftingroom5.genealogy

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private enum class PersonTab(val label: String) {
    TIMELINE("Timeline"),
    FAMILY("Family"),
    SOURCES("Sources"),
    NOTES("Notes"),
    PHOTOS("Photos"),
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun GenealogyPersonScreen(
    personId: String,
    onBack: () -> Unit,
    onOpenPerson: (String) -> Unit,
    onViewInTree: (String) -> Unit,
    onOpenReview: () -> Unit,
) {
    val context = LocalContext.current
    val db = remember { GenealogyDatabase.get(context) }
    val scope = rememberCoroutineScope()

    var reloadKey by remember { mutableIntStateOf(0) }
    var detail by remember { mutableStateOf<GenealogyPersonDetail?>(null) }
    var relationship by remember { mutableStateOf<RelationshipResult?>(null) }
    var photosFolderUri by remember { mutableStateOf<String?>(null) }
    var isHome by remember { mutableStateOf(false) }
    var homePersonName by remember { mutableStateOf<String?>(null) }
    var selectedTab by rememberSaveable { mutableStateOf(PersonTab.TIMELINE) }

    var statusMessage by remember { mutableStateOf<String?>(null) }
    var showEditDialog by remember { mutableStateOf(false) }
    var showAddNoteDialog by remember { mutableStateOf(false) }
    var editingNote by remember { mutableStateOf<GenealogyNote?>(null) }
    var deletingNote by remember { mutableStateOf<GenealogyNote?>(null) }
    var showAddEventDialog by remember { mutableStateOf(false) }
    var editingEvent by remember { mutableStateOf<GenealogyEvent?>(null) }
    var deletingEvent by remember { mutableStateOf<GenealogyEvent?>(null) }
    var editingMarriageEvent by remember { mutableStateOf<GenealogyEvent?>(null) }
    var addRelativeRequest by remember { mutableStateOf<Pair<RelativeAddKind, String?>?>(null) }
    var viewingSource by remember { mutableStateOf<GenealogySourceRecord?>(null) }
    var deletingMedia by remember { mutableStateOf<GenealogyMedia?>(null) }
    var clipperUrl by remember { mutableStateOf<String?>(null) }
    var pcQueueBusy by remember { mutableStateOf(false) }

    clipperUrl?.let { targetUrl ->
        ResearchClipperModalDialog(
            initialUrl = targetUrl,
            boundPersonId = personId,
            onDismiss = { clipperUrl = null },
            onClipSaved = { msg ->
                statusMessage = msg
                reloadKey++
            },
            onOpenPerson = { pid ->
                clipperUrl = null
                if (pid != personId) onOpenPerson(pid)
            },
        )
    }

    LaunchedEffect(Unit) {
        GenealogyResearchCoordinator.syncWithWorkManager(context)
    }

    LaunchedEffect(personId, reloadKey, GenealogyResearchCoordinator.completedVersion) {
        data class LoadedPerson(
            val detail: GenealogyPersonDetail?,
            val rel: RelationshipResult?,
            val photosUri: String?,
            val isHome: Boolean,
            val homeName: String?,
        )
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val d = db.getPersonDetail(personId)
                val rel = if (d != null) db.findRelationshipToHome(personId) else null
                val stats = db.stats()
                val homeName = db.getHomePersonDisplayName()
                LoadedPerson(d, rel, stats.photosFolderUri, stats.homePersonId == personId, homeName)
            }
        }
        loaded.onSuccess { data ->
            detail = data.detail
            relationship = data.rel
            photosFolderUri = data.photosUri
            isHome = data.isHome
            homePersonName = data.homeName
        }.onFailure { err ->
            statusMessage = "Could not load person: ${err.message ?: "Try again."}"
        }
    }

    val defaultSelfAttribution = remember(homePersonName) { ManualAttribution.selfFor(homePersonName) }
    val currentDetail = detail
    if (showEditDialog && currentDetail != null) {
        EditPersonDialog(
            person = currentDetail.person,
            defaultAttribution = defaultSelfAttribution,
            db = db,
            onDismiss = { showEditDialog = false },
            onSave = { updated, attribution ->
                scope.launch {
                    val savedAttr = withContext(Dispatchers.IO) {
                        val (attrLabel, srcId) = db.recordManualAttribution(
                            personIds = listOf(updated.id),
                            attribution = attribution,
                            actionSummary = "Profile details updated",
                        )
                        db.updatePerson(updated, vitalAttribution = attrLabel, vitalSourceId = srcId)
                        attrLabel
                    }
                    showEditDialog = false
                    statusMessage = "Profile updated (attributed to $savedAttr)."
                    reloadKey++
                }
            },
        )
    }
    if (showAddNoteDialog && currentDetail != null) {
        NoteEditorDialog(
            title = "Add research note",
            initialText = "",
            initialAttribution = defaultSelfAttribution,
            personId = currentDetail.person.id,
            db = db,
            onDismiss = { showAddNoteDialog = false },
            onSave = { text, attribution ->
                scope.launch {
                    val savedAttr = withContext(Dispatchers.IO) {
                        val (attrLabel, srcId) = db.recordManualAttribution(
                            personIds = listOf(currentDetail.person.id),
                            attribution = attribution,
                            actionSummary = "Research note added",
                        )
                        db.addNote(currentDetail.person.id, text, attribution = attrLabel, sourceId = srcId)
                        attrLabel
                    }
                    showAddNoteDialog = false
                    statusMessage = "Note saved (attributed to $savedAttr)."
                    reloadKey++
                }
            },
        )
    }
    editingNote?.let { note ->
        NoteEditorDialog(
            title = "Edit note",
            initialText = note.text,
            initialAttribution = if (note.attribution.isNotBlank() || note.sourceId.isNotBlank()) {
                ManualAttribution(label = note.attribution.ifBlank { defaultSelfAttribution.label }, sourceId = note.sourceId)
            } else defaultSelfAttribution,
            personId = personId,
            db = db,
            onDismiss = { editingNote = null },
            onSave = { updatedText, attribution ->
                scope.launch {
                    val savedAttr = withContext(Dispatchers.IO) {
                        val (attrLabel, srcId) = db.recordManualAttribution(
                            personIds = listOf(personId),
                            attribution = attribution,
                            actionSummary = "Research note updated",
                        )
                        db.updateNote(note.id, personId, updatedText, attribution = attrLabel, sourceId = srcId)
                        attrLabel
                    }
                    editingNote = null
                    statusMessage = "Note updated (attributed to $savedAttr)."
                    reloadKey++
                }
            },
        )
    }
    deletingNote?.let { note ->
        AlertDialog(
            onDismissRequest = { deletingNote = null },
            title = { Text("Delete note?") },
            text = { Text(note.text.take(180)) },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { db.deleteNote(note.id, personId) }
                        deletingNote = null
                        statusMessage = "Note deleted."
                        reloadKey++
                    }
                }) { Text("Delete", color = GenCoral) }
            },
            dismissButton = { TextButton(onClick = { deletingNote = null }) { Text("Cancel") } },
        )
    }
    if (showAddEventDialog && currentDetail != null) {
        EventEditorDialog(
            title = "Add life event",
            confirmLabel = "Add",
            personId = currentDetail.person.id,
            initialEvent = null,
            defaultAttribution = defaultSelfAttribution,
            db = db,
            onDismiss = { showAddEventDialog = false },
            onSave = { ev, attribution ->
                scope.launch {
                    val savedAttr = withContext(Dispatchers.IO) {
                        val (attrLabel, srcId) = db.recordManualAttribution(
                            personIds = listOf(currentDetail.person.id),
                            attribution = attribution,
                            actionSummary = "${ev.label} event added",
                        )
                        db.addEvent(ev.copy(attribution = attrLabel, sourceId = srcId))
                        attrLabel
                    }
                    showAddEventDialog = false
                    statusMessage = "Event added (attributed to $savedAttr)."
                    reloadKey++
                }
            },
        )
    }
    editingEvent?.let { ev ->
        if (currentDetail != null) {
            EventEditorDialog(
                title = "Edit ${ev.label.lowercase(Locale.ROOT)}",
                confirmLabel = "Save",
                personId = currentDetail.person.id,
                initialEvent = ev,
                defaultAttribution = defaultSelfAttribution,
                db = db,
                onDismiss = { editingEvent = null },
                onSave = { updated, attribution ->
                    scope.launch {
                        val savedAttr = withContext(Dispatchers.IO) {
                            val (attrLabel, srcId) = db.recordManualAttribution(
                                personIds = listOf(currentDetail.person.id),
                                attribution = attribution,
                                actionSummary = "${updated.label} event updated",
                            )
                            db.updateEvent(updated.copy(attribution = attrLabel, sourceId = srcId))
                            attrLabel
                        }
                        editingEvent = null
                        statusMessage = "${updated.label} updated (attributed to $savedAttr)."
                        reloadKey++
                    }
                },
            )
        }
    }
    deletingEvent?.let { ev ->
        AlertDialog(
            onDismissRequest = { deletingEvent = null },
            title = { Text("Delete ${ev.label.lowercase(Locale.ROOT)}?") },
            text = {
                val summary = listOf(ev.dateRaw, ev.place, ev.description).filter { it.isNotBlank() }.joinToString(" · ")
                Text(summary.ifBlank { "Remove this event from the timeline?" })
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) { db.deleteEvent(ev.id) }
                        deletingEvent = null
                        statusMessage = "Event removed."
                        reloadKey++
                    }
                }) { Text("Delete", color = GenCoral) }
            },
            dismissButton = { TextButton(onClick = { deletingEvent = null }) { Text("Cancel") } },
        )
    }
    editingMarriageEvent?.let { ev ->
        val famId = ev.familyId
        if (famId != null) {
            EditMarriageDialog(
                initialDate = ev.dateRaw,
                initialPlace = ev.place,
                initialAttribution = if (ev.attribution.isNotBlank() || ev.sourceId.isNotBlank()) {
                    ManualAttribution(label = ev.attribution.ifBlank { defaultSelfAttribution.label }, sourceId = ev.sourceId)
                } else defaultSelfAttribution,
                personId = personId,
                db = db,
                onDismiss = { editingMarriageEvent = null },
                onSave = { dateRaw, place, attribution ->
                    scope.launch {
                        val savedAttr = withContext(Dispatchers.IO) {
                            val spouseIds = db.getFamilySpouseIds(famId).ifEmpty { listOf(personId) }
                            val (attrLabel, srcId) = db.recordManualAttribution(
                                personIds = spouseIds,
                                attribution = attribution,
                                actionSummary = "Marriage details updated",
                            )
                            db.updateFamilyMarriage(famId, dateRaw, place, attribution = attrLabel, sourceId = srcId)
                            attrLabel
                        }
                        editingMarriageEvent = null
                        statusMessage = "Marriage updated (attributed to $savedAttr)."
                        reloadKey++
                    }
                },
            )
        }
    }
    addRelativeRequest?.let { (kind, famId) ->
        if (currentDetail != null) {
            AddRelativeDialog(
                kind = kind,
                defaultSurname = if (kind == RelativeAddKind.CHILD || kind == RelativeAddKind.FATHER) currentDetail.person.surname else "",
                defaultAttribution = defaultSelfAttribution,
                personId = currentDetail.person.id,
                db = db,
                onDismiss = { addRelativeRequest = null },
                onSave = { newPerson, marriageDate, marriagePlace, attribution ->
                    scope.launch {
                        val savedAttr = withContext(Dispatchers.IO) {
                            val (attrLabel, srcId) = db.recordManualAttribution(
                                personIds = listOf(currentDetail.person.id),
                                attribution = attribution,
                                actionSummary = "${kind.title}: ${newPerson.fullName}",
                            )
                            val savedRelative = when (kind) {
                                RelativeAddKind.CHILD -> db.addChildToPerson(currentDetail.person.id, famId, newPerson, attribution = attrLabel, sourceId = srcId)
                                RelativeAddKind.SPOUSE -> db.addSpouseToPerson(currentDetail.person.id, newPerson, marriageDate, marriagePlace, attribution = attrLabel, sourceId = srcId)
                                RelativeAddKind.FATHER -> db.addParentToPerson(currentDetail.person.id, newPerson, isMother = false, attribution = attrLabel, sourceId = srcId)
                                RelativeAddKind.MOTHER -> db.addParentToPerson(currentDetail.person.id, newPerson, isMother = true, attribution = attrLabel, sourceId = srcId)
                            }
                            db.linkSourceToPerson(savedRelative.id, srcId, "${kind.title} · Attributed to $attrLabel")
                            attrLabel
                        }
                        addRelativeRequest = null
                        statusMessage = "${newPerson.fullName} added (attributed to $savedAttr)."
                        reloadKey++
                    }
                },
            )
        }
    }
    viewingSource?.let { src ->
        ArchivedSourceReaderDialog(
            source = src,
            onDismiss = { viewingSource = null },
            onOpenOriginalUrl = { url -> runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } },
            onOpenLocalFile = { file, mime ->
                runCatching {
                    val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime.ifBlank { "*/*" })
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(intent)
                }.onFailure {
                    statusMessage = "No app installed to open ${file.name}."
                }
            },
            onSearchWeb = { query ->
                val encoded = java.net.URLEncoder.encode(query, "UTF-8")
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$encoded"))) }
            },
            onUnlink = {
                if (src.id.isNotBlank()) {
                    scope.launch {
                        withContext(Dispatchers.IO) { db.unlinkSourceFromPerson(personId, src.id) }
                        viewingSource = null
                        statusMessage = "Source unlinked."
                        reloadKey++
                    }
                } else {
                    viewingSource = null
                }
            },
        )
    }
    deletingMedia?.let { mediaItem ->
        AlertDialog(
            onDismissRequest = { deletingMedia = null },
            title = { Text("Remove photo?") },
            text = {
                Text(
                    "Remove \"${mediaItem.title.ifBlank { mediaItem.fileName.ifBlank { "this photo" } }}\" from ${currentDetail?.person?.fullName ?: "this profile"}?",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { db.deleteMedia(personId, mediaItem.id) }
                            deletingMedia = null
                            statusMessage = "Photo removed."
                            reloadKey++
                        }
                    },
                ) { Text("Remove", color = GenCoral) }
            },
            dismissButton = { TextButton(onClick = { deletingMedia = null }) { Text("Cancel") } },
        )
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().background(GenBackground),
        containerColor = GenBackground,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = GenIvory)
                    }
                },
                actions = {
                    if (currentDetail != null) {
                        IconButton(onClick = { showEditDialog = true }) {
                            Icon(Icons.Default.Edit, contentDescription = "Edit person", tint = GenMuted)
                        }
                        Row(
                            modifier = Modifier
                                .padding(end = 12.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(GenSurface)
                                .border(1.dp, GenGold.copy(alpha = 0.7f), RoundedCornerShape(999.dp))
                                .clickable { onViewInTree(personId) }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(Icons.Default.AccountTree, contentDescription = null, tint = GenGold, modifier = Modifier.size(16.dp))
                            Text("View in Tree", color = GenGold, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = GenBackground),
            )
        },
    ) { padding ->
        if (currentDetail == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = GenGold)
            }
        } else {
            val p = currentDetail.person
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Hero Portrait & Name
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GenealogyPortraitAvatar(
                        initials = p.initials,
                        localPath = p.primaryPhotoLocalPath,
                        fileName = p.primaryPhotoFileName,
                        photosFolderUri = photosFolderUri,
                        size = 88.dp,
                        highlighted = true,
                    )
                    Text(
                        text = p.fullName,
                        color = GenIvory,
                        style = MaterialTheme.typography.headlineMedium,
                        textAlign = TextAlign.Center,
                    )
                    if (p.aka.isNotBlank()) {
                        Text("Also known as \"${p.aka}\"", color = GenGold, style = MaterialTheme.typography.bodySmall)
                    }
                    val subtitle = listOfNotNull(
                        p.lifespanLabel + (p.ageLabel?.let { " ($it)" }.orEmpty()),
                        p.birthPlace.ifBlank { p.deathPlace }.takeIf { it.isNotBlank() },
                    ).joinToString("  ·  ")
                    Text(
                        text = subtitle,
                        color = GenMuted,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                    )
                }

                // Relationship Finder Banner
                RelationshipBanner(
                    relationship = relationship,
                    isHome = isHome,
                    onSetAsHome = {
                        scope.launch {
                            withContext(Dispatchers.IO) { db.setMeta("home_person_id", p.id) }
                            statusMessage = "${p.fullName} set as Home person."
                            reloadKey++
                        }
                    },
                    onOpenStep = onOpenPerson,
                )

                // Quick AI Research & Status Row
                val researchActiveForPerson = GenealogyResearchCoordinator.activePersonId == p.id
                val anyResearchActive = GenealogyResearchCoordinator.isAnyActive
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (researchActiveForPerson) {
                        OutlinedButton(
                            onClick = { GenealogyResearchCoordinator.cancelActive(context) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = GenGold)
                            Spacer(Modifier.width(8.dp))
                            Text("Researching… Tap to stop", color = GenCoral, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    } else {
                        Button(
                            enabled = !anyResearchActive,
                            onClick = {
                                statusMessage = null
                                GenealogyResearchCoordinator.enqueuePersonResearch(context, p.id, p.fullName)
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = GenGold, contentColor = GenBackground),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (anyResearchActive) "Agent busy…" else "AI Research", fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                    }
                    OutlinedButton(
                        enabled = !pcQueueBusy,
                        onClick = {
                            pcQueueBusy = true
                            scope.launch {
                                val rep = GenealogyMailboxEngine.queueSpecificPeople(context, db, listOf(p.id))
                                pcQueueBusy = false
                                statusMessage = rep.error ?: rep.summary
                            }
                        },
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        if (pcQueueBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp, color = GenMint)
                        } else {
                            Icon(Icons.Default.CloudQueue, contentDescription = null, tint = GenMint, modifier = Modifier.size(16.dp))
                        }
                        Spacer(Modifier.width(5.dp))
                        Text("PC", color = GenMint, maxLines = 1)
                    }
                    if (!isHome) {
                        OutlinedButton(
                            onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) { db.setMeta("home_person_id", p.id) }
                                    statusMessage = "Set as Home person."
                                    reloadKey++
                                }
                            },
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Icon(Icons.Default.Home, contentDescription = null, tint = GenIvory, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Home", color = GenIvory, maxLines = 1)
                        }
                    }
                }

                val displayStatus = statusMessage ?: GenealogyResearchCoordinator.liveStatusMessage
                displayStatus?.let { msg ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(GenSurfaceRaised)
                            .border(1.dp, GenMint.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                            .clickable(enabled = msg.contains("Review")) { onOpenReview() }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(msg, color = GenMint, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        if (msg.contains("Review")) {
                            Text("Open >", color = GenGold, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                // 5-Tab Bar (Timeline, Family, Sources, Notes, Photos)
                val unarchivedCitations = remember(currentDetail.events, currentDetail.notes, currentDetail.sources) {
                    val linkedTitles = currentDetail.sources
                        .flatMap { listOf(it.title, it.publication, it.url) }
                        .map { it.trim().lowercase(Locale.ROOT) }
                        .filter { it.isNotBlank() }
                        .toSet()
                    val collected = LinkedHashSet<String>()
                    currentDetail.events.forEach { ev ->
                        val attr = ev.attribution.trim()
                        if (attr.isNotBlank() && ev.sourceId.isBlank() && attr.lowercase(Locale.ROOT) !in linkedTitles) {
                            collected.add(attr)
                        }
                    }
                    currentDetail.notes.forEach { n ->
                        val attr = n.attribution.trim()
                        if (attr.isNotBlank() && n.sourceId.isBlank() && attr.lowercase(Locale.ROOT) !in linkedTitles) {
                            collected.add(attr)
                        }
                    }
                    collected.toList()
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    PersonTab.entries.forEach { tab ->
                        val countSuffix = when (tab) {
                            PersonTab.SOURCES -> {
                                val total = currentDetail.sources.size + unarchivedCitations.size
                                if (total > 0) " ($total)" else ""
                            }
                            PersonTab.NOTES -> if (currentDetail.notes.isNotEmpty()) " (${currentDetail.notes.size})" else ""
                            PersonTab.PHOTOS -> if (currentDetail.media.isNotEmpty()) " (${currentDetail.media.size})" else ""
                            else -> ""
                        }
                        val active = tab == selectedTab
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { selectedTab = tab }
                                .padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "${tab.label}$countSuffix",
                                color = if (active) GenGold else GenMuted,
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 11.5.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Box(
                                Modifier.fillMaxWidth(0.75f).height(2.dp)
                                    .background(if (active) GenGold else Color.Transparent),
                            )
                        }
                    }
                }
                HorizontalDivider(color = GenBorder.copy(alpha = 0.7f))

                val openSourceRef: (String, String) -> Unit = { sid, attribution ->
                    val directLocal = if (sid.isNotBlank()) currentDetail.sources.firstOrNull { it.id == sid } else null
                    val attrLocal = if (directLocal == null && attribution.isNotBlank()) {
                        val lower = attribution.trim().lowercase(Locale.ROOT)
                        currentDetail.sources.firstOrNull {
                            it.title.equals(attribution.trim(), ignoreCase = true) ||
                                it.publication.equals(attribution.trim(), ignoreCase = true) ||
                                (it.title.length >= 6 && lower.contains(it.title.lowercase(Locale.ROOT))) ||
                                (lower.length >= 6 && it.title.lowercase(Locale.ROOT).contains(lower))
                        }
                    } else null
                    if (directLocal != null) {
                        viewingSource = directLocal
                    } else if (attrLocal != null) {
                        viewingSource = attrLocal
                    } else if (sid.isNotBlank() || attribution.isNotBlank()) {
                        scope.launch {
                            val loadedSrc = withContext(Dispatchers.IO) {
                                (if (sid.isNotBlank()) db.getSourceById(sid) else null)
                                    ?: (if (attribution.isNotBlank()) db.findSourceByAttribution(attribution) else null)
                            }
                            if (loadedSrc != null) {
                                viewingSource = loadedSrc
                            } else if (attribution.isNotBlank()) {
                                val cleanAttr = attribution.trim()
                                val maybeUrl = if (cleanAttr.startsWith("http://") || cleanAttr.startsWith("https://")) cleanAttr else ""
                                viewingSource = GenealogySourceRecord(
                                    id = "",
                                    title = cleanAttr,
                                    publication = "Inline Citation",
                                    url = maybeUrl,
                                    excerpt = buildString {
                                        appendLine("Cited on ${p.fullName}'s profile:")
                                        appendLine()
                                        appendLine(cleanAttr)
                                        appendLine()
                                        append("No offline copy is archived for this citation yet. Run AI Research on this person or tap 'Search web' below to locate and archive the original record.")
                                    },
                                )
                            }
                        }
                    }
                }
                when (selectedTab) {
                    PersonTab.TIMELINE -> PersonTimelineSection(
                        events = currentDetail.events,
                        onAddEvent = { showAddEventDialog = true },
                        onEditEvent = { ev -> editingEvent = ev },
                        onEditMarriage = { ev -> editingMarriageEvent = ev },
                        onDeleteEvent = { ev -> deletingEvent = ev },
                        onOpenSourceRef = openSourceRef,
                    )
                    PersonTab.FAMILY -> PersonFamilySection(
                        detail = currentDetail,
                        photosFolderUri = photosFolderUri,
                        onOpenPerson = onOpenPerson,
                        onAddChild = { famId -> addRelativeRequest = RelativeAddKind.CHILD to famId },
                        onAddSpouse = { addRelativeRequest = RelativeAddKind.SPOUSE to null },
                        onAddFather = { addRelativeRequest = RelativeAddKind.FATHER to null },
                        onAddMother = { addRelativeRequest = RelativeAddKind.MOTHER to null },
                    )
                    PersonTab.SOURCES -> PersonSourcesSection(
                        sources = currentDetail.sources,
                        unarchivedCitations = unarchivedCitations,
                        onOpenSource = { src -> viewingSource = src },
                        onOpenCitation = { attr -> openSourceRef("", attr) },
                    )
                    PersonTab.NOTES -> PersonNotesSection(
                        notes = currentDetail.notes,
                        onOpenSourceRef = openSourceRef,
                        onAddNote = { showAddNoteDialog = true },
                        onEditNote = { note -> editingNote = note },
                        onDeleteNote = { note -> deletingNote = note },
                    )
                    PersonTab.PHOTOS -> PersonPhotosSection(
                        media = currentDetail.media,
                        photosFolderUri = photosFolderUri,
                        onSetPrimary = { item ->
                            scope.launch {
                                withContext(Dispatchers.IO) { db.setPrimaryMedia(personId, item.id) }
                                statusMessage = "Profile photo updated."
                                reloadKey++
                            }
                        },
                        onClearPrimary = {
                            scope.launch {
                                withContext(Dispatchers.IO) { db.clearPrimaryPhoto(personId) }
                                statusMessage = "Profile avatar cleared."
                                reloadKey++
                            }
                        },
                        onDeleteMedia = { item -> deletingMedia = item },
                    )
                }

                // External Archives Quick Search & Linked IDs Section
                ExternalDatabasesCard(
                    person = p,
                    externalLinks = currentDetail.externalLinks,
                    onOpenUrl = { url -> runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } },
                    onClipUrl = { url -> clipperUrl = url },
                )

                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun RelationshipBanner(
    relationship: RelationshipResult?,
    isHome: Boolean,
    onSetAsHome: () -> Unit,
    onOpenStep: (String) -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    val steps = relationship?.steps.orEmpty()
    val hasPath = steps.size > 1
    var expanded by remember(relationship?.steps?.map { it.personId }) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Brush.horizontalGradient(listOf(Color(0xFF282233), GenSurface)))
            .border(1.dp, GenGold.copy(alpha = 0.55f), shape)
            .then(if (hasPath) Modifier.clickable { expanded = !expanded } else Modifier)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Default.AccountTree, contentDescription = null, tint = GenGold, modifier = Modifier.size(18.dp))
                Text(
                    text = (relationship?.label ?: if (isHome) "YOU (HOME)" else "NO DIRECT PATH FOUND").uppercase(),
                    color = GenGold,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                )
            }
            if (!isHome) {
                Text(
                    text = "Set anchor",
                    color = GenGold.copy(alpha = 0.85f),
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.clickable(onClick = onSetAsHome),
                )
            }
        }
        if (hasPath) {
            val stepCount = steps.size - 1
            val stepWord = if (stepCount == 1) "step" else "steps"
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (expanded) {
                        "Connection path · $stepCount $stepWord"
                    } else {
                        "$stepCount $stepWord from You · Tap to see full path"
                    },
                    color = GenMuted,
                    style = MaterialTheme.typography.labelSmall,
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (expanded) "Collapse connection path" else "Expand connection path",
                    tint = GenGold,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (expanded) {
                HorizontalDivider(color = GenBorder.copy(alpha = 0.55f))
                Column(modifier = Modifier.fillMaxWidth()) {
                    steps.forEachIndexed { idx, step ->
                        val isFirst = idx == 0
                        val isLast = idx == steps.lastIndex
                        val dotColor = when {
                            isLast -> GenGold
                            isFirst -> GenMint
                            else -> GenMuted
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (!isLast) Modifier.clickable { onOpenStep(step.personId) } else Modifier)
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.width(14.dp).padding(top = 5.dp),
                            ) {
                                Box(
                                    Modifier
                                        .size(if (isFirst || isLast) 9.dp else 7.dp)
                                        .clip(CircleShape)
                                        .background(dotColor),
                                )
                                if (!isLast) {
                                    Box(
                                        Modifier
                                            .padding(top = 3.dp)
                                            .width(1.5.dp)
                                            .height(28.dp)
                                            .background(GenBorder),
                                    )
                                }
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(1.dp),
                            ) {
                                Text(
                                    text = step.edgeLabel.uppercase(),
                                    color = if (isLast) GenGold else GenMuted,
                                    style = MaterialTheme.typography.labelSmall,
                                    letterSpacing = 0.8.sp,
                                    fontWeight = if (isFirst || isLast) FontWeight.SemiBold else FontWeight.Normal,
                                )
                                Text(
                                    text = step.personName,
                                    color = if (isLast) GenIvory else GenIvory.copy(alpha = 0.92f),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isLast) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (step.lifespan.isNotBlank()) {
                                    Text(
                                        text = step.lifespan,
                                        color = GenMuted,
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                            if (!isLast) {
                                Icon(
                                    imageVector = Icons.Default.ChevronRight,
                                    contentDescription = "Open ${step.personName}",
                                    tint = GenMuted,
                                    modifier = Modifier.padding(top = 8.dp).size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PersonTimelineSection(
    events: List<GenealogyEvent>,
    onAddEvent: () -> Unit,
    onEditEvent: (GenealogyEvent) -> Unit,
    onEditMarriage: (GenealogyEvent) -> Unit,
    onDeleteEvent: (GenealogyEvent) -> Unit,
    onOpenSourceRef: (String, String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (events.isEmpty()) {
            Text("No dated events recorded yet.", color = GenMuted, style = MaterialTheme.typography.bodySmall)
        } else {
            events.forEach { ev ->
                val isMarriage = ev.tag == "MARR" && ev.familyId != null
                val canDelete = ev.id > 0L && ev.tag != "BIRT" && ev.tag != "DEAT" && !isMarriage
                val onEditClick: () -> Unit = {
                    if (isMarriage) onEditMarriage(ev) else onEditEvent(ev)
                }
                val icon = when (ev.tag) {
                    "MARR" -> Icons.Default.Favorite
                    "RESI", "BURI" -> Icons.Default.LocationOn
                    else -> Icons.Default.Event
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = 12.dp)) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(GenGold))
                        Box(Modifier.width(1.5.dp).height(46.dp).background(GenBorder))
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(GenSurface)
                            .border(1.dp, GenBorder.copy(alpha = 0.75f), RoundedCornerShape(14.dp))
                            .clickable(onClick = onEditClick)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(icon, contentDescription = null, tint = GenGold, modifier = Modifier.size(15.dp))
                                Text(
                                    text = listOfNotNull(ev.year?.toString(), ev.label).joinToString("  ·  "),
                                    color = GenGold,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = onEditClick, modifier = Modifier.size(28.dp)) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = if (isMarriage) "Edit marriage" else "Edit ${ev.label}",
                                        tint = GenMuted,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                                if (canDelete) {
                                    IconButton(onClick = { onDeleteEvent(ev) }, modifier = Modifier.size(28.dp)) {
                                        Icon(
                                            imageVector = Icons.Default.DeleteOutline,
                                            contentDescription = "Delete event",
                                            tint = GenCoral.copy(alpha = 0.85f),
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }
                        }
                        val detailLine = listOf(ev.dateRaw, ev.place).filter { it.isNotBlank() }.joinToString("  ·  ")
                        if (detailLine.isNotBlank()) {
                            Text(detailLine, color = GenIvory, style = MaterialTheme.typography.bodySmall)
                        }
                        if (ev.description.isNotBlank()) {
                            Text(ev.description, color = GenMuted, style = MaterialTheme.typography.bodySmall)
                        }
                        if (ev.attribution.isNotBlank()) {
                            Row(
                                modifier = Modifier
                                    .padding(top = 2.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(GenGold.copy(alpha = 0.08f))
                                    .clickable { onOpenSourceRef(ev.sourceId, ev.attribution) }
                                    .padding(horizontal = 7.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, tint = GenGold.copy(alpha = 0.9f), modifier = Modifier.size(12.dp))
                                Text(
                                    text = "Source: ${ev.attribution}",
                                    color = GenGold.copy(alpha = 0.92f),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Icon(Icons.Default.ChevronRight, contentDescription = "View source", tint = GenGold.copy(alpha = 0.75f), modifier = Modifier.size(14.dp))
                            }
                        }
                    }
                }
            }
        }
        OutlinedButton(onClick = onAddEvent, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
            Icon(Icons.Default.Add, contentDescription = null, tint = GenGold, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Add life event", color = GenGold)
        }
    }
}

@Composable
private fun PersonFamilySection(
    detail: GenealogyPersonDetail,
    photosFolderUri: String?,
    onOpenPerson: (String) -> Unit,
    onAddChild: (familyId: String?) -> Unit,
    onAddSpouse: () -> Unit,
    onAddFather: () -> Unit,
    onAddMother: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FamilyGroupCard("PARENTS", detail.parents, photosFolderUri, onOpenPerson)
        if (detail.parents.size < 2) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (detail.parents.none { it.sex == "M" }) {
                    OutlinedButton(onClick = onAddFather, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = GenGold, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add father", color = GenGold, style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (detail.parents.none { it.sex == "F" }) {
                    OutlinedButton(onClick = onAddMother, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = GenGold, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add mother", color = GenGold, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        detail.spouseGroups.forEach { group ->
            val header = buildString {
                append("SPOUSE & CHILDREN")
                if (group.family.marriageDate.isNotBlank()) append(" · m. ${group.family.marriageDate}")
            }
            val members = listOfNotNull(group.spouse) + group.children
            FamilyGroupCard(
                title = header,
                members = members,
                photosFolderUri = photosFolderUri,
                onOpenPerson = onOpenPerson,
                spouseId = group.spouse?.id,
                footerActionLabel = "Add child",
                onFooterAction = { onAddChild(group.family.id) },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (detail.spouseGroups.isEmpty()) {
                OutlinedButton(onClick = { onAddChild(null) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) {
                    Icon(Icons.Default.Add, contentDescription = null, tint = GenGold, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add child", color = GenGold, style = MaterialTheme.typography.labelMedium)
                }
            }
            OutlinedButton(onClick = onAddSpouse, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) {
                Icon(Icons.Default.Add, contentDescription = null, tint = GenGold, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add spouse", color = GenGold, style = MaterialTheme.typography.labelMedium)
            }
        }
        if (detail.siblings.isNotEmpty()) {
            FamilyGroupCard("SIBLINGS (${detail.siblings.size})", detail.siblings, photosFolderUri, onOpenPerson)
        }
    }
}

@Composable
private fun FamilyGroupCard(
    title: String,
    members: List<GenealogyPerson>,
    photosFolderUri: String?,
    onOpenPerson: (String) -> Unit,
    spouseId: String? = null,
    footerActionLabel: String? = null,
    onFooterAction: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(GenSurface)
            .border(1.dp, GenBorder.copy(alpha = 0.75f), shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, color = GenGold, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.2.sp, fontWeight = FontWeight.SemiBold)
        if (members.isEmpty()) {
            Text("Not recorded", color = GenMuted, style = MaterialTheme.typography.bodySmall)
        } else {
            members.forEachIndexed { idx, member ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenPerson(member.id) }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    GenealogyPortraitAvatar(
                        initials = member.initials,
                        localPath = member.primaryPhotoLocalPath,
                        fileName = member.primaryPhotoFileName,
                        photosFolderUri = photosFolderUri,
                        size = 36.dp,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = if (member.id == spouseId) "Spouse · ${member.fullName}" else member.fullName,
                            color = GenIvory,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(member.lifespanLabel, color = GenMuted, style = MaterialTheme.typography.labelSmall)
                    }
                    Icon(Icons.Default.ChevronRight, contentDescription = null, tint = GenMuted, modifier = Modifier.size(18.dp))
                }
                if (idx < members.lastIndex) HorizontalDivider(color = GenBorder.copy(alpha = 0.4f))
            }
        }
        if (footerActionLabel != null && onFooterAction != null) {
            HorizontalDivider(color = GenBorder.copy(alpha = 0.4f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onFooterAction)
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Default.Add, contentDescription = null, tint = GenGold, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(footerActionLabel, color = GenGold, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun PersonSourcesSection(
    sources: List<GenealogySourceRecord>,
    unarchivedCitations: List<String>,
    onOpenSource: (GenealogySourceRecord) -> Unit,
    onOpenCitation: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (sources.isEmpty() && unarchivedCitations.isEmpty()) {
            Text(
                text = "No sources or resources linked yet. Run AI Research to find, download, and link supporting records.",
                color = GenMuted,
                style = MaterialTheme.typography.bodySmall,
            )
            return@Column
        }
        if (sources.isNotEmpty()) {
            val srcWord = if (sources.size == 1) "RESOURCE" else "RESOURCES"
            Text(
                text = "LINKED RESOURCES · ${sources.size} $srcWord",
                color = GenGold,
                style = MaterialTheme.typography.labelSmall,
                letterSpacing = 1.2.sp,
                fontWeight = FontWeight.SemiBold,
            )
            sources.forEach { src ->
                val archiveFile = remember(src.localArchivePath) {
                    src.localArchivePath.takeIf { it.isNotBlank() }?.let { java.io.File(it) }?.takeIf { it.isFile }
                }
                val isRichOffline = remember(archiveFile) {
                    archiveFile != null && GenealogyExternalArchives.isRichOfflineArchiveFile(archiveFile)
                }
                val badgeLabel = when {
                    isRichOffline -> "Offline copy"
                    archiveFile != null -> "Saved reference"
                    src.url.startsWith("http") -> "Web link"
                    else -> src.publication.ifBlank { "Manual" }
                }
                val badgeColor = if (isRichOffline) GenMint else GenGold
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(GenSurfaceRaised)
                        .border(1.dp, GenGold.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                        .clickable { onOpenSource(src) }
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = src.title.ifBlank { "Verified Source" },
                            color = GenIvory,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(badgeColor.copy(alpha = 0.16f))
                                .border(1.dp, badgeColor.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = badgeLabel,
                                color = badgeColor,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                    if (src.excerpt.isNotBlank()) {
                        Text(
                            text = src.excerpt,
                            color = GenMuted,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (src.url.isNotBlank()) {
                        Text(
                            text = src.url,
                            color = GenGold.copy(alpha = 0.8f),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (unarchivedCitations.isNotEmpty()) {
            val citWord = if (unarchivedCitations.size == 1) "CITATION" else "CITATIONS"
            Text(
                text = "EVENT & NOTE CITATIONS · ${unarchivedCitations.size} $citWord",
                color = GenGold,
                style = MaterialTheme.typography.labelSmall,
                letterSpacing = 1.2.sp,
                fontWeight = FontWeight.SemiBold,
            )
            unarchivedCitations.forEach { citation ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(GenSurface)
                        .border(1.dp, GenBorder.copy(alpha = 0.8f), RoundedCornerShape(14.dp))
                        .clickable { onOpenCitation(citation) }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, tint = GenGold, modifier = Modifier.size(16.dp))
                    Text(
                        text = citation,
                        color = GenIvory,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(Icons.Default.ChevronRight, contentDescription = "Inspect citation", tint = GenMuted, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun PersonNotesSection(
    notes: List<GenealogyNote>,
    onOpenSourceRef: (String, String) -> Unit,
    onAddNote: () -> Unit,
    onEditNote: (GenealogyNote) -> Unit,
    onDeleteNote: (GenealogyNote) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (notes.isEmpty()) {
            Text("No research notes recorded yet.", color = GenMuted, style = MaterialTheme.typography.bodySmall)
        } else {
            notes.forEach { note ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(GenSurface)
                        .border(1.dp, GenBorder.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
                        .padding(start = 14.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = note.text,
                            color = GenIvory,
                            style = MaterialTheme.typography.bodySmall,
                            lineHeight = 20.sp,
                            modifier = Modifier.weight(1f),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { onEditNote(note) }, modifier = Modifier.size(30.dp)) {
                                Icon(Icons.Default.Edit, contentDescription = "Edit note", tint = GenMuted, modifier = Modifier.size(16.dp))
                            }
                            IconButton(onClick = { onDeleteNote(note) }, modifier = Modifier.size(30.dp)) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Delete note", tint = GenCoral.copy(alpha = 0.85f), modifier = Modifier.size(17.dp))
                            }
                        }
                    }
                    if (note.attribution.isNotBlank()) {
                        Row(
                            modifier = Modifier
                                .padding(end = 6.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(GenGold.copy(alpha = 0.08f))
                                .clickable { onOpenSourceRef(note.sourceId, note.attribution) }
                                .padding(horizontal = 7.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = null, tint = GenGold.copy(alpha = 0.9f), modifier = Modifier.size(12.dp))
                            Text(
                                text = "Attributed to: ${note.attribution}",
                                color = GenGold.copy(alpha = 0.92f),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Icon(Icons.Default.ChevronRight, contentDescription = "View source", tint = GenGold.copy(alpha = 0.75f), modifier = Modifier.size(14.dp))
                        }
                    }
                }
            }
        }
        OutlinedButton(onClick = onAddNote, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) {
            Icon(Icons.Default.Add, contentDescription = null, tint = GenGold, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("Add research note", color = GenGold)
        }
    }
}

@Composable
private fun ArchivedSourceReaderDialog(
    source: GenealogySourceRecord,
    onDismiss: () -> Unit,
    onOpenOriginalUrl: (String) -> Unit,
    onOpenLocalFile: (java.io.File, String) -> Unit,
    onSearchWeb: (String) -> Unit,
    onUnlink: () -> Unit,
) {
    val context = LocalContext.current
    val archiveFile = remember(source.localArchivePath) {
        source.localArchivePath.takeIf { it.isNotBlank() }?.let { java.io.File(it) }?.takeIf { it.isFile }
    }
    val isImageArchive = remember(archiveFile, source.mimeType) {
        archiveFile != null && (
            source.mimeType.startsWith("image/", ignoreCase = true) ||
                archiveFile.extension.lowercase(Locale.ROOT) in setOf("jpg", "jpeg", "png", "webp")
            )
    }
    val imageBitmap by produceState<Bitmap?>(initialValue = null, archiveFile, isImageArchive) {
        value = if (isImageArchive && archiveFile != null) {
            loadGenealogyBitmap(context, archiveFile.absolutePath, archiveFile.name, null, maxDim = 1024)
        } else null
    }
    val archivedContent by produceState<Pair<Boolean, String>?>(initialValue = null, source.localArchivePath) {
        value = withContext(Dispatchers.IO) {
            val path = source.localArchivePath
            if (path.isNotBlank()) {
                val f = java.io.File(path)
                if (f.isFile) {
                    val isHtml = path.endsWith(".html", ignoreCase = true) ||
                        path.endsWith(".htm", ignoreCase = true) ||
                        source.mimeType.equals("text/html", ignoreCase = true)
                    if (isHtml) {
                        val html = runCatching { f.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
                        if (html.isNotBlank()) true to html else null
                    } else if (path.endsWith(".txt", ignoreCase = true) || source.mimeType.startsWith("text/")) {
                        val raw = runCatching { f.readText(Charsets.UTF_8).take(24_000) }.getOrNull().orEmpty()
                        if (raw.isNotBlank()) {
                            val sep = raw.indexOf("----------------------------------------")
                            val body = if (sep >= 0) raw.substring(sep + 40).trim() else raw
                            val html = GenealogyExternalArchives.buildReadableHtmlArchive(
                                title = source.title.ifBlank { "Archived Source" },
                                originalUrl = source.url,
                                capturedAtIso = "",
                                structuredLines = emptyList(),
                                bodyText = body,
                            )
                            true to html
                        } else null
                    } else {
                        false to "Saved offline file: ${f.name} (${(f.length() / 1024).coerceAtLeast(1)} KB)"
                    }
                } else null
            } else null
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(source.title.ifBlank { "Archived Source" }, maxLines = 3, overflow = TextOverflow.Ellipsis)
                val metaLine = listOf(source.publication, source.author)
                    .filter { it.isNotBlank() && !it.equals(source.title, ignoreCase = true) }
                    .distinct()
                    .joinToString(" · ")
                if (metaLine.isNotBlank()) {
                    Text(metaLine, color = GenMuted, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (source.url.isNotBlank()) {
                    Text(source.url, color = GenGold, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        },
        text = {
            val loaded = archivedContent
            when {
                isImageArchive && imageBitmap != null -> {
                    Image(
                        bitmap = imageBitmap!!.asImageBitmap(),
                        contentDescription = source.title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(380.dp)
                            .clip(RoundedCornerShape(12.dp)),
                    )
                }
                loaded != null && loaded.first -> {
                    val htmlDoc = loaded.second
                    androidx.compose.ui.viewinterop.AndroidView(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(420.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .border(1.dp, GenBorder.copy(alpha = 0.6f), RoundedCornerShape(12.dp)),
                        factory = { ctx ->
                            android.webkit.WebView(ctx).apply {
                                settings.javaScriptEnabled = false
                                settings.blockNetworkLoads = true
                                settings.loadsImagesAutomatically = false
                                settings.builtInZoomControls = true
                                settings.displayZoomControls = false
                                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                                loadDataWithBaseURL(
                                    source.url.takeIf { it.startsWith("http") } ?: "about:blank",
                                    htmlDoc,
                                    "text/html",
                                    "UTF-8",
                                    null,
                                )
                            }
                        },
                        update = { webView ->
                            if (webView.tag != htmlDoc.hashCode()) {
                                webView.tag = htmlDoc.hashCode()
                                webView.loadDataWithBaseURL(
                                    source.url.takeIf { it.startsWith("http") } ?: "about:blank",
                                    htmlDoc,
                                    "text/html",
                                    "UTF-8",
                                    null,
                                )
                            }
                        },
                    )
                }
                else -> {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val body = loaded?.second?.takeIf { it.isNotBlank() }
                            ?: source.excerpt.takeIf { it.isNotBlank() }
                            ?: "Source linked to this profile."
                        Text(body, style = MaterialTheme.typography.bodySmall, lineHeight = 19.sp)
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (archiveFile != null && (archivedContent == null || archivedContent?.first == false) && !isImageArchive) {
                    TextButton(onClick = { onOpenLocalFile(archiveFile, source.mimeType) }) {
                        Text("Open file")
                    }
                }
                if (source.url.startsWith("http")) {
                    TextButton(onClick = { onOpenOriginalUrl(source.url) }) {
                        Text("Open original")
                    }
                } else if (source.title.isNotBlank() && archiveFile == null) {
                    TextButton(onClick = { onSearchWeb(source.title) }) {
                        Text("Search web")
                    }
                }
                TextButton(onClick = onDismiss) { Text("Close") }
            }
        },
        dismissButton = {
            if (source.id.isNotBlank()) {
                TextButton(onClick = onUnlink) { Text("Unlink", color = GenCoral) }
            }
        },
    )
}

@Composable
private fun PersonPhotosSection(
    media: List<GenealogyMedia>,
    photosFolderUri: String?,
    onSetPrimary: (GenealogyMedia) -> Unit,
    onClearPrimary: () -> Unit,
    onDeleteMedia: (GenealogyMedia) -> Unit,
) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (media.isEmpty()) {
            Text("No photos or documents linked yet.", color = GenMuted, style = MaterialTheme.typography.bodySmall)
        } else {
            media.forEach { item ->
                val bmp by produceState<Bitmap?>(initialValue = null, item.localCachedPath, item.fileName, photosFolderUri) {
                    value = loadGenealogyBitmap(context, item.localCachedPath, item.fileName, photosFolderUri, maxDim = 768)
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(GenSurface)
                        .border(1.dp, if (item.isPrimary) GenGold.copy(alpha = 0.65f) else GenBorder.copy(alpha = 0.75f), RoundedCornerShape(16.dp))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (bmp != null) {
                        Image(
                            bitmap = bmp!!.asImageBitmap(),
                            contentDescription = item.title.ifBlank { item.fileName },
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxWidth().height(190.dp).clip(RoundedCornerShape(12.dp)),
                        )
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Default.PhotoLibrary, contentDescription = null, tint = GenGold, modifier = Modifier.size(20.dp))
                            Text(
                                text = item.fileName.ifBlank { "Linked media" } + " (link Photos folder in settings to view)",
                                color = GenMuted,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    if (item.title.isNotBlank()) {
                        Text(item.title, color = GenIvory, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }
                    if (item.note.isNotBlank()) {
                        Text(item.note, color = GenMuted, style = MaterialTheme.typography.bodySmall)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (item.isPrimary) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(GenMint.copy(alpha = 0.16f))
                                        .border(1.dp, GenMint.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                ) {
                                    Text("Profile photo", color = GenMint, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                                }
                                TextButton(onClick = onClearPrimary) {
                                    Text("Clear avatar", color = GenMuted, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        } else {
                            TextButton(onClick = { onSetPrimary(item) }) {
                                Text("Set as profile photo", color = GenGold, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        TextButton(onClick = { onDeleteMedia(item) }) {
                            Text("Remove", color = GenCoral, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExternalDatabasesCard(
    person: GenealogyPerson,
    externalLinks: List<ExternalLink>,
    onOpenUrl: (String) -> Unit,
    onClipUrl: (String) -> Unit,
) {
    val links = remember(person) { GenealogyExternalArchives.externalSearchLinks(person) }
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(GenSurface)
            .border(1.dp, GenBorder.copy(alpha = 0.75f), shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (externalLinks.isNotEmpty()) {
            Text("LINKED EXTERNAL IDs", color = GenMint, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.3.sp, fontWeight = FontWeight.SemiBold)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                externalLinks.forEach { ext ->
                    val label = "${ExternalProvider.displayName(ext.provider)}: ${ext.externalId}"
                    val targetUrl = ext.externalUrl.takeIf { it.startsWith("https://") }
                        ?: if (ext.provider == ExternalProvider.FAMILYSEARCH && ext.externalId.matches(Regex("[A-Z0-9]{4}-[A-Z0-9]{3}"))) {
                            "https://www.familysearch.org/tree/person/details/${ext.externalId}"
                        } else null
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(GenBackground)
                            .border(1.dp, GenMint.copy(alpha = 0.55f), RoundedCornerShape(999.dp))
                            .then(if (targetUrl != null) Modifier.clickable { onClipUrl(targetUrl) } else Modifier)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    ) {
                        Text(label, color = GenMint, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium)
                    }
                }
            }
            HorizontalDivider(color = GenBorder.copy(alpha = 0.5f))
        }
        Text("SEARCH EXTERNAL ARCHIVES", color = GenGold, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.3.sp, fontWeight = FontWeight.SemiBold)
        links.forEachIndexed { idx, link ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenUrl(link.url) }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(link.label, color = GenIvory, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(link.subtitle, color = GenMuted, style = MaterialTheme.typography.labelSmall)
                }
                if (link.url.startsWith("https://")) {
                    IconButton(onClick = { onClipUrl(link.url) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.BookmarkAdd, contentDescription = "Open & clip ${link.label}", tint = GenMint, modifier = Modifier.size(18.dp))
                    }
                }
                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, tint = GenGold, modifier = Modifier.size(18.dp))
            }
            if (idx < links.lastIndex) HorizontalDivider(color = GenBorder.copy(alpha = 0.4f))
        }
    }
}

@Composable
private fun EditPersonDialog(
    person: GenealogyPerson,
    defaultAttribution: ManualAttribution,
    db: GenealogyDatabase,
    onDismiss: () -> Unit,
    onSave: (GenealogyPerson, ManualAttribution) -> Unit,
) {
    var given by remember { mutableStateOf(person.givenName) }
    var surname by remember { mutableStateOf(person.surname) }
    var aka by remember { mutableStateOf(person.aka) }
    var sex by remember { mutableStateOf(person.sex.uppercase(Locale.ROOT).takeIf { it in setOf("M", "F", "U") } ?: "U") }
    var birthDate by remember { mutableStateOf(person.birthDate) }
    var birthPlace by remember { mutableStateOf(person.birthPlace) }
    var deathDate by remember { mutableStateOf(person.deathDate) }
    var deathPlace by remember { mutableStateOf(person.deathPlace) }
    var burialDate by remember { mutableStateOf(person.burialDate) }
    var burialPlace by remember { mutableStateOf(person.burialPlace) }
    var attribution by remember(defaultAttribution) { mutableStateOf(defaultAttribution) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit profile") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(value = given, onValueChange = { given = it }, label = { Text("Given name") }, singleLine = true)
                OutlinedTextField(value = surname, onValueChange = { surname = it }, label = { Text("Surname") }, singleLine = true)
                OutlinedTextField(value = aka, onValueChange = { aka = it }, label = { Text("Nickname / AKA") }, singleLine = true)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Sex", color = GenMuted, style = MaterialTheme.typography.labelSmall)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("M" to "Male", "F" to "Female", "U" to "Unknown").forEach { (code, label) ->
                            val selected = sex == code
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) GenGold.copy(alpha = 0.22f) else GenSurface)
                                    .border(1.dp, if (selected) GenGold else GenBorder, RoundedCornerShape(10.dp))
                                    .clickable { sex = code }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = label,
                                    color = if (selected) GenGold else GenIvory,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                )
                            }
                        }
                    }
                }
                GenealogyDateField(label = "Birth date", value = birthDate, onValueChange = { birthDate = it })
                GenealogyPlaceField(label = "Birth place", value = birthPlace, db = db, onValueChange = { birthPlace = it })
                GenealogyDateField(label = "Death date", value = deathDate, onValueChange = { deathDate = it })
                GenealogyPlaceField(label = "Death place", value = deathPlace, db = db, onValueChange = { deathPlace = it })
                GenealogyDateField(label = "Burial date", value = burialDate, onValueChange = { burialDate = it })
                GenealogyPlaceField(label = "Burial place", value = burialPlace, db = db, onValueChange = { burialPlace = it })
                GenealogyAttributionField(
                    value = attribution,
                    db = db,
                    personId = person.id,
                    onValueChange = { attribution = it },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val bp = parseGedcomDate(birthDate)
                val dp = parseGedcomDate(deathDate)
                val full = listOf(given.trim(), surname.trim(), person.suffix).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "Unknown" }
                onSave(
                    person.copy(
                        fullName = full,
                        givenName = given.trim(),
                        surname = surname.trim(),
                        aka = aka.trim(),
                        sex = sex,
                        birthDate = birthDate.trim(),
                        birthYear = bp.year,
                        birthMonth = bp.month,
                        birthDay = bp.day,
                        birthPlace = birthPlace.trim(),
                        deathDate = deathDate.trim(),
                        deathYear = dp.year,
                        deathMonth = dp.month,
                        deathDay = dp.day,
                        deathPlace = deathPlace.trim(),
                        burialDate = burialDate.trim(),
                        burialPlace = burialPlace.trim(),
                    ),
                    attribution,
                )
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun NoteEditorDialog(
    title: String,
    initialText: String,
    initialAttribution: ManualAttribution,
    personId: String,
    db: GenealogyDatabase,
    onDismiss: () -> Unit,
    onSave: (String, ManualAttribution) -> Unit,
) {
    var text by remember(initialText) { mutableStateOf(initialText) }
    var attribution by remember(initialAttribution) { mutableStateOf(initialAttribution) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Note or research detail") },
                    minLines = 3,
                    maxLines = 10,
                )
                GenealogyAttributionField(
                    value = attribution,
                    db = db,
                    personId = personId,
                    onValueChange = { attribution = it },
                )
            }
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank(), onClick = { onSave(text, attribution) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun EditMarriageDialog(
    initialDate: String,
    initialPlace: String,
    initialAttribution: ManualAttribution,
    personId: String,
    db: GenealogyDatabase,
    onDismiss: () -> Unit,
    onSave: (String, String, ManualAttribution) -> Unit,
) {
    var marriageDate by remember(initialDate) { mutableStateOf(initialDate) }
    var marriagePlace by remember(initialPlace) { mutableStateOf(initialPlace) }
    var attribution by remember(initialAttribution) { mutableStateOf(initialAttribution) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit marriage") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                GenealogyDateField(
                    label = "Marriage date",
                    value = marriageDate,
                    onValueChange = { marriageDate = it },
                )
                GenealogyPlaceField(
                    label = "Marriage place",
                    value = marriagePlace,
                    db = db,
                    onValueChange = { marriagePlace = it },
                )
                GenealogyAttributionField(
                    value = attribution,
                    db = db,
                    personId = personId,
                    onValueChange = { attribution = it },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(marriageDate.trim(), marriagePlace.trim(), attribution) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private enum class RelativeAddKind(val title: String, val defaultSex: String) {
    CHILD("Add child", "U"),
    SPOUSE("Add spouse", "U"),
    FATHER("Add father", "M"),
    MOTHER("Add mother", "F"),
}

@Composable
private fun AddRelativeDialog(
    kind: RelativeAddKind,
    defaultSurname: String,
    defaultAttribution: ManualAttribution,
    personId: String,
    db: GenealogyDatabase,
    onDismiss: () -> Unit,
    onSave: (GenealogyPerson, String, String, ManualAttribution) -> Unit,
) {
    var given by remember { mutableStateOf("") }
    var surname by remember(defaultSurname) { mutableStateOf(defaultSurname) }
    var sex by remember(kind) { mutableStateOf(kind.defaultSex) }
    var birthDate by remember { mutableStateOf("") }
    var birthPlace by remember { mutableStateOf("") }
    var marriageDate by remember { mutableStateOf("") }
    var marriagePlace by remember { mutableStateOf("") }
    var attribution by remember(defaultAttribution) { mutableStateOf(defaultAttribution) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(kind.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = given,
                    onValueChange = { given = it },
                    label = { Text("Given name") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = surname,
                    onValueChange = { surname = it },
                    label = { Text("Surname") },
                    singleLine = true,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Sex", color = GenMuted, style = MaterialTheme.typography.labelMedium)
                    listOf("M" to "Male", "F" to "Female", "U" to "Unknown").forEach { (code, label) ->
                        val selected = sex == code
                        val pillShape = RoundedCornerShape(999.dp)
                        Box(
                            modifier = Modifier
                                .clip(pillShape)
                                .background(if (selected) GenGold else GenSurfaceRaised)
                                .border(1.dp, if (selected) GenGold else GenBorder, pillShape)
                                .clickable { sex = code }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                        ) {
                            Text(
                                text = label,
                                color = if (selected) GenBackground else GenIvory,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            )
                        }
                    }
                }
                GenealogyDateField(
                    label = "Birth date (optional)",
                    value = birthDate,
                    onValueChange = { birthDate = it },
                )
                GenealogyPlaceField(
                    label = "Birth place (optional)",
                    value = birthPlace,
                    db = db,
                    onValueChange = { birthPlace = it },
                )
                if (kind == RelativeAddKind.SPOUSE) {
                    GenealogyDateField(
                        label = "Marriage date (optional)",
                        value = marriageDate,
                        onValueChange = { marriageDate = it },
                    )
                    GenealogyPlaceField(
                        label = "Marriage place (optional)",
                        value = marriagePlace,
                        db = db,
                        onValueChange = { marriagePlace = it },
                    )
                }
                GenealogyAttributionField(
                    value = attribution,
                    db = db,
                    personId = personId,
                    onValueChange = { attribution = it },
                )
            }
        },
        confirmButton = {
            val canSave = given.isNotBlank() || surname.isNotBlank()
            TextButton(
                enabled = canSave,
                onClick = {
                    val bp = parseGedcomDate(birthDate)
                    val g = given.trim()
                    val s = surname.trim()
                    val full = listOf(g, s).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "Unknown" }
                    onSave(
                        GenealogyPerson(
                            id = "",
                            fullName = full,
                            givenName = g,
                            surname = s,
                            sex = sex,
                            birthDate = birthDate.trim(),
                            birthYear = bp.year,
                            birthMonth = bp.month,
                            birthDay = bp.day,
                            birthPlace = birthPlace.trim(),
                        ),
                        marriageDate.trim(),
                        marriagePlace.trim(),
                        attribution,
                    )
                },
            ) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun EventEditorDialog(
    title: String,
    confirmLabel: String,
    personId: String,
    initialEvent: GenealogyEvent?,
    defaultAttribution: ManualAttribution,
    db: GenealogyDatabase,
    onDismiss: () -> Unit,
    onSave: (GenealogyEvent, ManualAttribution) -> Unit,
) {
    val isEditingVital = initialEvent != null && initialEvent.tag in setOf("BIRT", "DEAT", "BURI")
    val presetLabels = remember {
        GENEALOGY_EVENT_PRESETS.filter { it.label != "Other" }.map { it.label.lowercase(Locale.ROOT) }.toSet()
    }
    var tag by remember(initialEvent) { mutableStateOf(initialEvent?.tag ?: "RESI") }
    var label by remember(initialEvent) { mutableStateOf(initialEvent?.label?.ifBlank { "Residence" } ?: "Residence") }
    var customLabelMode by remember(initialEvent) {
        mutableStateOf(initialEvent != null && !isEditingVital && initialEvent.label.lowercase(Locale.ROOT) !in presetLabels)
    }
    var dateRaw by remember(initialEvent) { mutableStateOf(initialEvent?.dateRaw.orEmpty()) }
    var place by remember(initialEvent) { mutableStateOf(initialEvent?.place.orEmpty()) }
    var desc by remember(initialEvent) { mutableStateOf(initialEvent?.description.orEmpty()) }
    var attribution by remember(initialEvent, defaultAttribution) {
        mutableStateOf(
            if (initialEvent != null && (initialEvent.attribution.isNotBlank() || initialEvent.sourceId.isNotBlank())) {
                ManualAttribution(
                    label = initialEvent.attribution.ifBlank { defaultAttribution.label },
                    sourceId = initialEvent.sourceId,
                )
            } else {
                defaultAttribution
            },
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                EventTypePicker(
                    selectedTag = tag,
                    selectedLabel = label,
                    lockVitalType = isEditingVital,
                    onSelect = { newTag, newLabel, isCustom ->
                        tag = newTag
                        label = newLabel
                        customLabelMode = isCustom
                    },
                )
                if (customLabelMode && !isEditingVital) {
                    OutlinedTextField(
                        value = label,
                        onValueChange = { label = it },
                        label = { Text("Custom event name") },
                        singleLine = true,
                    )
                }
                GenealogyDateField(
                    label = "Event date",
                    value = dateRaw,
                    onValueChange = { dateRaw = it },
                )
                GenealogyPlaceField(
                    label = "Event location",
                    value = place,
                    db = db,
                    onValueChange = { place = it },
                )
                OutlinedTextField(
                    value = desc,
                    onValueChange = { desc = it },
                    label = { Text("Details (optional)") },
                    maxLines = 4,
                )
                GenealogyAttributionField(
                    value = attribution,
                    db = db,
                    personId = personId,
                    onValueChange = { attribution = it },
                )
            }
        },
        confirmButton = {
            TextButton(enabled = label.isNotBlank(), onClick = {
                val parsed = parseGedcomDate(dateRaw)
                val resolvedTag = if (isEditingVital) {
                    initialEvent.tag
                } else {
                    when (label.trim().lowercase(Locale.ROOT)) {
                        "birth" -> "BIRT"
                        "death" -> "DEAT"
                        "burial" -> "BURI"
                        "residence" -> "RESI"
                        "census" -> "CENS"
                        "occupation" -> "OCCU"
                        "immigration" -> "IMMI"
                        "education" -> "EDUC"
                        "baptism" -> "BAPM"
                        else -> tag.ifBlank { "EVEN" }
                    }
                }
                onSave(
                    GenealogyEvent(
                        id = initialEvent?.id ?: 0L,
                        personId = initialEvent?.personId ?: personId,
                        familyId = initialEvent?.familyId,
                        tag = resolvedTag,
                        label = label.trim(),
                        dateRaw = dateRaw.trim(),
                        year = parsed.year,
                        month = parsed.month,
                        day = parsed.day,
                        place = place.trim(),
                        description = desc.trim(),
                        attribution = attribution.displayLabel,
                        sourceId = attribution.sourceId,
                    ),
                    attribution,
                )
            }) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
