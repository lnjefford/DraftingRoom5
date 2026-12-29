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
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Event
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

private enum class PersonTab(val label: String) {
    TIMELINE("Timeline"),
    FAMILY("Family"),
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
    var selectedTab by rememberSaveable { mutableStateOf(PersonTab.TIMELINE) }

    var aiBusy by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var showEditDialog by remember { mutableStateOf(false) }
    var showAddNoteDialog by remember { mutableStateOf(false) }
    var showAddEventDialog by remember { mutableStateOf(false) }

    LaunchedEffect(personId, reloadKey) {
        data class LoadedPerson(
            val detail: GenealogyPersonDetail?,
            val rel: RelationshipResult?,
            val photosUri: String?,
            val isHome: Boolean,
        )
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val d = db.getPersonDetail(personId)
                val rel = if (d != null) db.findRelationshipToHome(personId) else null
                val stats = db.stats()
                LoadedPerson(d, rel, stats.photosFolderUri, stats.homePersonId == personId)
            }
        }
        loaded.onSuccess { data ->
            detail = data.detail
            relationship = data.rel
            photosFolderUri = data.photosUri
            isHome = data.isHome
        }.onFailure { err ->
            statusMessage = "Could not load person: ${err.message ?: "Try again."}"
        }
    }

    val currentDetail = detail
    if (showEditDialog && currentDetail != null) {
        EditPersonDialog(
            person = currentDetail.person,
            onDismiss = { showEditDialog = false },
            onSave = { updated ->
                scope.launch {
                    withContext(Dispatchers.IO) { db.updatePerson(updated) }
                    showEditDialog = false
                    statusMessage = "Profile updated."
                    reloadKey++
                }
            },
        )
    }
    if (showAddNoteDialog && currentDetail != null) {
        AddNoteDialog(
            onDismiss = { showAddNoteDialog = false },
            onSave = { text ->
                scope.launch {
                    withContext(Dispatchers.IO) { db.addNote(currentDetail.person.id, text) }
                    showAddNoteDialog = false
                    statusMessage = "Note saved."
                    reloadKey++
                }
            },
        )
    }
    if (showAddEventDialog && currentDetail != null) {
        AddEventDialog(
            personId = currentDetail.person.id,
            onDismiss = { showAddEventDialog = false },
            onSave = { ev ->
                scope.launch {
                    withContext(Dispatchers.IO) { db.addEvent(ev) }
                    showAddEventDialog = false
                    statusMessage = "Event added to timeline."
                    reloadKey++
                }
            },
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        enabled = !aiBusy,
                        onClick = {
                            aiBusy = true
                            statusMessage = "Searching open archives & validating with AI…"
                            scope.launch {
                                val report = GenealogyAiResearchEngine.researchPerson(context, db, p.id)
                                aiBusy = false
                                statusMessage = when {
                                    report.error != null -> report.error
                                    report.proposalsAdded > 0 -> "Found ${report.proposalsAdded} new proposal(s) — open Review to approve."
                                    else -> "Archives checked (${if (report.usedGemini) "Gemini" else "local match"}) — no new proposals."
                                }
                                reloadKey++
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = GenGold, contentColor = GenBackground),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        if (aiBusy) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = GenBackground)
                        } else {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(if (aiBusy) "Researching…" else "AI Research", fontWeight = FontWeight.Bold, maxLines = 1)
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
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Icon(Icons.Default.Home, contentDescription = null, tint = GenIvory, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Set Home", color = GenIvory, maxLines = 1)
                        }
                    }
                }

                statusMessage?.let { msg ->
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

                // 4-Tab Bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    PersonTab.entries.forEach { tab ->
                        val countSuffix = when (tab) {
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
                                style = MaterialTheme.typography.labelMedium,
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

                when (selectedTab) {
                    PersonTab.TIMELINE -> PersonTimelineSection(
                        events = currentDetail.events,
                        onAddEvent = { showAddEventDialog = true },
                    )
                    PersonTab.FAMILY -> PersonFamilySection(
                        detail = currentDetail,
                        photosFolderUri = photosFolderUri,
                        onOpenPerson = onOpenPerson,
                    )
                    PersonTab.NOTES -> PersonNotesSection(
                        notes = currentDetail.notes,
                        onAddNote = { showAddNoteDialog = true },
                    )
                    PersonTab.PHOTOS -> PersonPhotosSection(
                        media = currentDetail.media,
                        photosFolderUri = photosFolderUri,
                    )
                }

                // External Archives Quick Search Section
                ExternalDatabasesCard(
                    person = p,
                    onOpenUrl = { url -> runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } },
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
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Brush.horizontalGradient(listOf(Color(0xFF282233), GenSurface)))
            .border(1.dp, GenGold.copy(alpha = 0.55f), shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
        if (relationship != null && relationship.steps.size > 1) {
            val shownSteps = if (relationship.steps.size <= 5) relationship.steps
            else listOf(relationship.steps.first(), relationship.steps[1], relationship.steps.last())
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                shownSteps.forEachIndexed { idx, step ->
                    val isLast = idx == shownSteps.lastIndex
                    Box(Modifier.size(7.dp).clip(CircleShape).background(if (isLast) GenGold else GenMint))
                    Text(
                        text = if (idx == 0) "Home" else step.personName.substringBefore(' '),
                        color = if (isLast) GenIvory else GenMuted,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable { onOpenStep(step.personId) },
                    )
                    if (!isLast) {
                        Text(
                            text = if (relationship.steps.size > 5 && idx == 1) "→ … →" else "→",
                            color = GenGold.copy(alpha = 0.7f),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PersonTimelineSection(events: List<GenealogyEvent>, onAddEvent: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (events.isEmpty()) {
            Text("No dated events recorded yet.", color = GenMuted, style = MaterialTheme.typography.bodySmall)
        } else {
            events.forEach { ev ->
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
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(icon, contentDescription = null, tint = GenGold, modifier = Modifier.size(15.dp))
                            Text(
                                text = listOfNotNull(ev.year?.toString(), ev.label).joinToString("  ·  "),
                                color = GenGold,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        val detailLine = listOf(ev.dateRaw, ev.place).filter { it.isNotBlank() }.joinToString("  ·  ")
                        if (detailLine.isNotBlank()) {
                            Text(detailLine, color = GenIvory, style = MaterialTheme.typography.bodySmall)
                        }
                        if (ev.description.isNotBlank()) {
                            Text(ev.description, color = GenMuted, style = MaterialTheme.typography.bodySmall)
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
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FamilyGroupCard("PARENTS", detail.parents, photosFolderUri, onOpenPerson)
        detail.spouseGroups.forEach { group ->
            val header = buildString {
                append("SPOUSE & CHILDREN")
                if (group.family.marriageDate.isNotBlank()) append(" · m. ${group.family.marriageDate}")
            }
            val members = listOfNotNull(group.spouse) + group.children
            FamilyGroupCard(header, members, photosFolderUri, onOpenPerson, spouseId = group.spouse?.id)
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
    }
}

@Composable
private fun PersonNotesSection(notes: List<GenealogyNote>, onAddNote: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                        .padding(14.dp),
                ) {
                    Text(note.text, color = GenIvory, style = MaterialTheme.typography.bodySmall, lineHeight = 20.sp)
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
private fun PersonPhotosSection(media: List<GenealogyMedia>, photosFolderUri: String?) {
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
                        .border(1.dp, GenBorder.copy(alpha = 0.75f), RoundedCornerShape(16.dp))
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
                }
            }
        }
    }
}

@Composable
private fun ExternalDatabasesCard(person: GenealogyPerson, onOpenUrl: (String) -> Unit) {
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
        Text("SEARCH EXTERNAL ARCHIVES", color = GenGold, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.3.sp, fontWeight = FontWeight.SemiBold)
        links.forEachIndexed { idx, link ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenUrl(link.url) }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(link.label, color = GenIvory, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(link.subtitle, color = GenMuted, style = MaterialTheme.typography.labelSmall)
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
    onDismiss: () -> Unit,
    onSave: (GenealogyPerson) -> Unit,
) {
    var given by remember { mutableStateOf(person.givenName) }
    var surname by remember { mutableStateOf(person.surname) }
    var aka by remember { mutableStateOf(person.aka) }
    var birthDate by remember { mutableStateOf(person.birthDate) }
    var birthPlace by remember { mutableStateOf(person.birthPlace) }
    var deathDate by remember { mutableStateOf(person.deathDate) }
    var deathPlace by remember { mutableStateOf(person.deathPlace) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit profile") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = given, onValueChange = { given = it }, label = { Text("Given name") }, singleLine = true)
                OutlinedTextField(value = surname, onValueChange = { surname = it }, label = { Text("Surname") }, singleLine = true)
                OutlinedTextField(value = aka, onValueChange = { aka = it }, label = { Text("Nickname / AKA") }, singleLine = true)
                OutlinedTextField(value = birthDate, onValueChange = { birthDate = it }, label = { Text("Birth date (e.g. 14 JUN 1918)") }, singleLine = true)
                OutlinedTextField(value = birthPlace, onValueChange = { birthPlace = it }, label = { Text("Birth place") }, singleLine = true)
                OutlinedTextField(value = deathDate, onValueChange = { deathDate = it }, label = { Text("Death date") }, singleLine = true)
                OutlinedTextField(value = deathPlace, onValueChange = { deathPlace = it }, label = { Text("Death place") }, singleLine = true)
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
                    ),
                )
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun AddNoteDialog(onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add research note") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("Note or source citation") },
                minLines = 3,
                maxLines = 8,
            )
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank(), onClick = { onSave(text) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun AddEventDialog(personId: String, onDismiss: () -> Unit, onSave: (GenealogyEvent) -> Unit) {
    var label by remember { mutableStateOf("Residence") }
    var dateRaw by remember { mutableStateOf("") }
    var place by remember { mutableStateOf("") }
    var desc by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add life event") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = label, onValueChange = { label = it }, label = { Text("Event type (e.g. Residence, Census)") }, singleLine = true)
                OutlinedTextField(value = dateRaw, onValueChange = { dateRaw = it }, label = { Text("Date (e.g. 1950 or 27 JUN 1942)") }, singleLine = true)
                OutlinedTextField(value = place, onValueChange = { place = it }, label = { Text("Place") }, singleLine = true)
                OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Details") }, maxLines = 3)
            }
        },
        confirmButton = {
            TextButton(enabled = label.isNotBlank(), onClick = {
                val parsed = parseGedcomDate(dateRaw)
                val tag = when (label.trim().lowercase()) {
                    "birth" -> "BIRT"
                    "death" -> "DEAT"
                    "burial" -> "BURI"
                    "residence" -> "RESI"
                    "census" -> "CENS"
                    "occupation" -> "OCCU"
                    else -> "EVEN"
                }
                onSave(
                    GenealogyEvent(
                        personId = personId,
                        tag = tag,
                        label = label.trim(),
                        dateRaw = dateRaw.trim(),
                        year = parsed.year,
                        month = parsed.month,
                        day = parsed.day,
                        place = place.trim(),
                        description = desc.trim(),
                    ),
                )
            }) { Text("Add") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
