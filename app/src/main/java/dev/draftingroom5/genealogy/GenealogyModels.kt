package dev.draftingroom5.genealogy

import java.util.Locale

internal data class ParsedGedcomDate(
    val raw: String,
    val year: Int?,
    val month: Int?,
    val day: Int?,
    val approximate: Boolean = false,
)

private val GEDCOM_MONTHS = mapOf(
    "JAN" to 1, "FEB" to 2, "MAR" to 3, "APR" to 4,
    "MAY" to 5, "JUN" to 6, "JUL" to 7, "AUG" to 8,
    "SEP" to 9, "OCT" to 10, "NOV" to 11, "DEC" to 12,
    "JANUARY" to 1, "FEBRUARY" to 2, "MARCH" to 3, "APRIL" to 4,
    "JUNE" to 6, "JULY" to 7, "AUGUST" to 8, "SEPTEMBER" to 9,
    "OCTOBER" to 10, "NOVEMBER" to 11, "DECEMBER" to 12,
)

private val YEAR_REGEX = Regex("\\b(1\\d{3}|20\\d{2}|[5-9]\\d{2})\\b")
private val DAY_MONTH_YEAR_REGEX = Regex("\\b(\\d{1,2})\\s+([A-Z]{3,9})\\s+(\\d{3,4})\\b")
private val MONTH_DAY_YEAR_REGEX = Regex("\\b([A-Z]{3,9})\\s+(\\d{1,2}),?\\s+(\\d{3,4})\\b")
private val MONTH_YEAR_REGEX = Regex("\\b([A-Z]{3,9})\\s+(\\d{3,4})\\b")
private val ISO_DATE_REGEX = Regex("\\b(\\d{4})-(\\d{2})-(\\d{2})\\b")

internal fun parseGedcomDate(raw: String?): ParsedGedcomDate {
    val clean = raw?.trim().orEmpty()
    if (clean.isEmpty()) return ParsedGedcomDate("", null, null, null)
    val upper = clean.uppercase(Locale.ROOT)
    val approx = upper.startsWith("ABT") || upper.startsWith("EST") || upper.startsWith("CAL") ||
        upper.startsWith("BEF") || upper.startsWith("AFT") || upper.startsWith("BET") || upper.startsWith("~")

    ISO_DATE_REGEX.find(upper)?.let { m ->
        val y = m.groupValues[1].toIntOrNull()
        val mo = m.groupValues[2].toIntOrNull()?.takeIf { it in 1..12 }
        val d = m.groupValues[3].toIntOrNull()?.takeIf { it in 1..31 }
        return ParsedGedcomDate(clean, y, mo, d, approx)
    }
    DAY_MONTH_YEAR_REGEX.find(upper)?.let { m ->
        val mo = GEDCOM_MONTHS[m.groupValues[2]]
        if (mo != null) {
            return ParsedGedcomDate(
                clean,
                m.groupValues[3].toIntOrNull(),
                mo,
                m.groupValues[1].toIntOrNull()?.takeIf { it in 1..31 },
                approx,
            )
        }
    }
    MONTH_DAY_YEAR_REGEX.find(upper)?.let { m ->
        val mo = GEDCOM_MONTHS[m.groupValues[1]]
        if (mo != null) {
            return ParsedGedcomDate(
                clean,
                m.groupValues[3].toIntOrNull(),
                mo,
                m.groupValues[2].toIntOrNull()?.takeIf { it in 1..31 },
                approx,
            )
        }
    }
    MONTH_YEAR_REGEX.find(upper)?.let { m ->
        val mo = GEDCOM_MONTHS[m.groupValues[1]]
        if (mo != null) {
            return ParsedGedcomDate(clean, m.groupValues[2].toIntOrNull(), mo, null, approx)
        }
    }
    val year = YEAR_REGEX.find(upper)?.groupValues?.get(1)?.toIntOrNull()
    return ParsedGedcomDate(clean, year, null, null, approx)
}

internal fun parseGedcomNameParts(raw: String): Triple<String, String, String> {
    val clean = raw.trim().replace(Regex("\\s+"), " ")
    if (clean.isEmpty()) return Triple("Unknown", "", "")
    val firstSlash = clean.indexOf('/')
    val secondSlash = if (firstSlash >= 0) clean.indexOf('/', firstSlash + 1) else -1
    return if (firstSlash >= 0 && secondSlash > firstSlash) {
        val given = clean.substring(0, firstSlash).trim()
        val surname = clean.substring(firstSlash + 1, secondSlash).trim()
        val suffix = clean.substring(secondSlash + 1).trim()
        val display = listOf(given, surname, suffix).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "Unknown" }
        Triple(display, given, surname)
    } else {
        val normalized = clean.replace("/", "").trim()
        val parts = normalized.split(' ').filter { it.isNotBlank() }
        val surname = if (parts.size > 1) parts.last() else ""
        val given = if (parts.size > 1) parts.dropLast(1).joinToString(" ") else normalized
        Triple(normalized.ifBlank { "Unknown" }, given, surname)
    }
}

internal fun extractFileName(rawPath: String): String {
    val trimmed = rawPath.trim()
    val slash = maxOf(trimmed.lastIndexOf('/'), trimmed.lastIndexOf('\\'))
    return if (slash >= 0 && slash < trimmed.lastIndex) trimmed.substring(slash + 1) else trimmed
}

internal object ExternalProvider {
    const val ANCESTRY = "ancestry"
    const val FAMILYSEARCH = "familysearch"
    const val ROOTSMAGIC = "rootsmagic"
    const val WIKITREE = "wikitree"
    const val FINDAGRAVE = "findagrave"
    const val NEWSPAPERS = "newspapers"
    const val WEB = "web"

    fun displayName(provider: String): String = when (provider.lowercase(Locale.ROOT)) {
        ANCESTRY -> "Ancestry"
        FAMILYSEARCH -> "FamilySearch"
        ROOTSMAGIC -> "RootsMagic"
        WIKITREE -> "WikiTree"
        FINDAGRAVE -> "Find A Grave"
        NEWSPAPERS -> "Newspapers.com"
        else -> provider.replaceFirstChar { it.uppercase() }.ifBlank { "External" }
    }
}

internal object MediaSourceType {
    const val GEDCOM_IMPORT = "gedcom_import"
    const val ROOTSMAGIC_SYNC = "rootsmagic_sync"
    const val PC_RESEARCH = "pc_research"
    const val WEBVIEW_CLIP = "webview_clip"
    const val AI_ARCHIVE = "ai_archive"
    const val USER_UPLOAD = "user_upload"
}

internal object LockablePersonField {
    const val GIVEN_NAME = "givenName"
    const val SURNAME = "surname"
    const val SUFFIX = "suffix"
    const val AKA = "aka"
    const val SEX = "sex"
    const val BIRTH_DATE = "birthDate"
    const val BIRTH_PLACE = "birthPlace"
    const val DEATH_DATE = "deathDate"
    const val DEATH_PLACE = "deathPlace"
    const val BURIAL_DATE = "burialDate"
    const val BURIAL_PLACE = "burialPlace"
    const val PRIMARY_PHOTO = "primaryPhoto"
}

internal fun encodeLockedFields(fields: Set<String>): String =
    fields.map { it.trim() }.filter { it.isNotEmpty() }.sorted().joinToString(",")

internal fun decodeLockedFields(raw: String?): Set<String> =
    raw?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet().orEmpty()

internal data class GenealogyPerson(
    val id: String,
    val fullName: String,
    val givenName: String,
    val surname: String,
    val suffix: String = "",
    val aka: String = "",
    val sex: String = "U",
    val birthDate: String = "",
    val birthYear: Int? = null,
    val birthMonth: Int? = null,
    val birthDay: Int? = null,
    val birthPlace: String = "",
    val deathDate: String = "",
    val deathYear: Int? = null,
    val deathMonth: Int? = null,
    val deathDay: Int? = null,
    val deathPlace: String = "",
    val burialDate: String = "",
    val burialPlace: String = "",
    val primaryPhotoFileName: String = "",
    val primaryPhotoLocalPath: String = "",
    val updatedAtMillis: Long = 0L,
    val lockedFields: Set<String> = emptySet(),
) {
    val lifespanLabel: String
        get() = when {
            birthYear != null && deathYear != null -> "$birthYear – $deathYear"
            birthYear != null && deathDate.isNotBlank() -> "$birthYear – ${deathDate.take(12)}"
            birthYear != null -> if (birthYear <= 1916) "b. $birthYear" else "$birthYear – Living"
            deathYear != null -> "d. $deathYear"
            else -> "Dates unknown"
        }

    val ageLabel: String?
        get() = if (birthYear != null && deathYear != null && deathYear >= birthYear && deathYear - birthYear <= 125) {
            "Age ${deathYear - birthYear}"
        } else null

    val initials: String
        get() {
            val g = givenName.firstOrNull { it.isLetter() }
            val s = surname.firstOrNull { it.isLetter() }
            return when {
                g != null && s != null -> "${g.uppercaseChar()}${s.uppercaseChar()}"
                fullName.isNotBlank() -> fullName.filter { it.isLetter() }.take(2).uppercase(Locale.ROOT).ifBlank { "?" }
                else -> "?"
            }
        }
}

internal data class GenealogyFamily(
    val id: String,
    val husbandId: String? = null,
    val wifeId: String? = null,
    val marriageDate: String = "",
    val marriageYear: Int? = null,
    val marriageMonth: Int? = null,
    val marriageDay: Int? = null,
    val marriagePlace: String = "",
    val marriageAttribution: String = "",
    val marriageSourceId: String = "",
    val divorced: Boolean = false,
    val divorceDate: String = "",
    val childIds: List<String> = emptyList(),
)

internal data class GenealogyEvent(
    val id: Long = 0L,
    val personId: String? = null,
    val familyId: String? = null,
    val tag: String,
    val label: String,
    val dateRaw: String = "",
    val year: Int? = null,
    val month: Int? = null,
    val day: Int? = null,
    val place: String = "",
    val description: String = "",
    val attribution: String = "",
    val sourceId: String = "",
    val externalKey: String = "",
)

internal data class GenealogyNote(
    val id: Long = 0L,
    val ownerId: String,
    val text: String,
    val attribution: String = "",
    val sourceId: String = "",
)

internal data class ManualAttribution(
    val label: String = DEFAULT_LABEL,
    val sourceId: String = "",
    val detail: String = "",
    val url: String = "",
) {
    val displayLabel: String
        get() {
            val base = label.trim().ifBlank { DEFAULT_LABEL }
            val extra = detail.trim()
            return if (extra.isNotBlank() && !base.contains(extra, ignoreCase = true)) "$base · $extra" else base
        }

    val isSelf: Boolean
        get() = sourceId == SELF_SOURCE_ID ||
            (sourceId.isBlank() && label.trim().let { it.isEmpty() || it.equals(DEFAULT_LABEL, ignoreCase = true) })

    companion object {
        const val DEFAULT_LABEL = "Me"
        const val SELF_SOURCE_ID = "@S_SELF@"
        val ME = ManualAttribution(label = DEFAULT_LABEL, sourceId = SELF_SOURCE_ID)

        fun selfFor(rootPersonName: String?, detail: String = ""): ManualAttribution =
            ManualAttribution(
                label = rootPersonName?.trim()?.takeIf { it.isNotBlank() } ?: DEFAULT_LABEL,
                sourceId = SELF_SOURCE_ID,
                detail = detail.trim(),
            )
    }
}

internal data class GenealogyMedia(
    val id: Long = 0L,
    val ownerId: String,
    val filePath: String = "",
    val fileName: String = "",
    val title: String = "",
    val note: String = "",
    val isPrimary: Boolean = false,
    val localCachedPath: String = "",
    val sourceUrl: String = "",
    val sha256Hash: String = "",
    val sourceType: String = MediaSourceType.GEDCOM_IMPORT,
    val createdAtMillis: Long = 0L,
)

internal data class GenealogySourceRecord(
    val id: String,
    val title: String,
    val author: String = "",
    val publication: String = "",
    val url: String = "",
    val localArchivePath: String = "",
    val mimeType: String = "",
    val excerpt: String = "",
    val capturedAtMillis: Long = 0L,
    val provider: String = "",
    val rawJson: String = "{}",
)

internal data class ExternalLink(
    val id: Long = 0L,
    val entityType: String, // "person", "family", "event", "source"
    val entityId: String,
    val provider: String, // ExternalProvider.*
    val externalId: String,
    val externalUrl: String = "",
    val rawPayloadJson: String = "{}",
    val lastSyncedAtMillis: Long = 0L,
)

internal data class SyncJobRecord(
    val batchId: String,
    val direction: String, // "outbound_request", "inbound_result", "bulk_sync"
    val status: String, // "QUEUED", "COMPLETED", "FAILED"
    val personIds: List<String> = emptyList(),
    val summary: String = "",
    val createdAtMillis: Long = 0L,
    val updatedAtMillis: Long = 0L,
)

internal data class ParsedExternalUrl(
    val rawUrl: String,
    val provider: String,
    val externalId: String,
    val recordType: String, // "person", "record", "memorial", "page"
    val treeId: String? = null,
    val suggestedLabel: String,
)

internal data class WebViewClipPayload(
    val url: String,
    val provider: String,
    val externalId: String = "",
    val title: String = "",
    val personName: String = "",
    val birthDate: String = "",
    val birthPlace: String = "",
    val deathDate: String = "",
    val deathPlace: String = "",
    val marriageDate: String = "",
    val marriagePlace: String = "",
    val citationText: String = "",
    val rawJson: String = "{}",
    val imageBase64: String = "",
    val imageMimeType: String = "",
    val imageSourceUrl: String = "",
)

internal data class GenealogySpouseGroup(
    val family: GenealogyFamily,
    val spouse: GenealogyPerson?,
    val children: List<GenealogyPerson>,
)

internal data class GenealogyPersonDetail(
    val person: GenealogyPerson,
    val events: List<GenealogyEvent>,
    val notes: List<GenealogyNote>,
    val media: List<GenealogyMedia>,
    val parents: List<GenealogyPerson>,
    val spouseGroups: List<GenealogySpouseGroup>,
    val siblings: List<GenealogyPerson>,
    val sources: List<GenealogySourceRecord> = emptyList(),
    val externalLinks: List<ExternalLink> = emptyList(),
)

internal data class PedigreeNode(
    val person: GenealogyPerson,
    val father: PedigreeNode? = null,
    val mother: PedigreeNode? = null,
)

internal enum class MilestoneKind { BIRTH, ANNIVERSARY, DEATH }

internal data class OnThisDayMilestone(
    val personId: String,
    val title: String,
    val subtitle: String,
    val year: Int?,
    val yearsAgo: Int?,
    val kind: MilestoneKind,
    val relationshipLabel: String? = null,
)

internal enum class ProposalKind { EVIDENCE, DUPLICATE, CONFLICT }
internal enum class ProposalStatus { PENDING, APPROVED, REJECTED }

internal data class GenealogyProposal(
    val id: String,
    val kind: ProposalKind,
    val status: ProposalStatus = ProposalStatus.PENDING,
    val personId: String,
    val personName: String,
    val secondaryPersonId: String? = null,
    val secondaryPersonName: String? = null,
    val confidence: Int,
    val sourceName: String,
    val sourceUrl: String = "",
    val headline: String,
    val reasoning: String,
    val proposedChangesJson: String = "{}",
    val capturedImagePath: String = "",
    val createdAtMillis: Long = System.currentTimeMillis(),
)

internal data class DailyFamilyStory(
    val id: String,
    val storyDate: String,
    val personId: String,
    val personName: String,
    val relationshipLabel: String,
    val headline: String,
    val summary: String,
    val highlightFact: String = "",
    val usedGemini: Boolean = true,
    val createdAtMillis: Long = System.currentTimeMillis(),
)

internal data class GenealogyStats(
    val personCount: Int = 0,
    val familyCount: Int = 0,
    val noteCount: Int = 0,
    val mediaCount: Int = 0,
    val sourceCount: Int = 0,
    val externalLinkCount: Int = 0,
    val pendingProposalCount: Int = 0,
    val pendingEvidenceCount: Int = 0,
    val pendingDuplicateCount: Int = 0,
    val pendingConflictCount: Int = 0,
    val uncheckedConflictCount: Int = 0,
    val uncheckedDuplicateCount: Int = 0,
    val researchedCount: Int = 0,
    val queuedPcBatchCount: Int = 0,
    val queuedPcPersonCount: Int = 0,
    val homePersonId: String? = null,
    val photosFolderUri: String? = null,
    val backupFolderUri: String? = null,
    val backupFolderLabel: String? = null,
    val backupFileUri: String? = null,
    val backupFileLabel: String? = null,
    val lastImportFile: String? = null,
    val lastBackupAtMillis: Long? = null,
    val lastExternalBackupAtMillis: Long? = null,
    val lastExternalBackupError: String? = null,
    val agentEnabled: Boolean = true,
    val lastAgentRunAtMillis: Long? = null,
    val autoQueuePcResearch: Boolean = true,
    val driveConnected: Boolean = false,
    val lastPcSyncAtMillis: Long? = null,
    val lastPcSyncSummary: String? = null,
)

internal data class ConflictResolutionOption(
    val label: String,
    val detail: String,
    val birthDate: String? = null,
    val clearBirthDate: Boolean = false,
    val deathDate: String? = null,
    val clearDeathDate: Boolean = false,
    val unlinkParentId: String? = null,
    val unlinkParentName: String? = null,
    val targetPersonId: String? = null,
    val targetPersonName: String? = null,
    val recommended: Boolean = false,
    val fromAi: Boolean = false,
)

internal fun buildConflictResolutionOptions(
    person: GenealogyPerson,
    proposal: GenealogyProposal,
    parents: List<GenealogyPerson> = emptyList(),
    parentDetails: List<GenealogyPersonDetail> = emptyList(),
): List<ConflictResolutionOption> {
    val out = mutableListOf<ConflictResolutionOption>()
    val seenKeys = HashSet<String>()

    fun addIfNew(opt: ConflictResolutionOption) {
        val key = "${opt.targetPersonId.orEmpty()}|${opt.clearBirthDate}|${opt.birthDate.orEmpty().uppercase(Locale.ROOT)}|${opt.clearDeathDate}|${opt.deathDate.orEmpty().uppercase(Locale.ROOT)}|${opt.unlinkParentId.orEmpty()}"
        if (seenKeys.add(key)) out.add(opt)
    }

    // 1. Any AI-recommended resolution options stored on the conflict card
    val changesObj = runCatching { org.json.JSONObject(proposal.proposedChangesJson) }.getOrNull()
    changesObj?.optJSONArray("resolutions")?.let { arr ->
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val label = item.optString("label").trim().ifBlank { continue }
            val detail = item.optString("detail").trim()
            val bDate = item.optString("birthDate").trim().takeIf { it.isNotBlank() }
            val clearB = item.optBoolean("clearBirthDate", false)
            val dDate = item.optString("deathDate").trim().takeIf { it.isNotBlank() }
            val clearD = item.optBoolean("clearDeathDate", false)
            val unlinkParentId = item.optString("unlinkParentId").trim().takeIf { it.isNotBlank() }
            val unlinkParentName = item.optString("unlinkParentName").trim().takeIf { it.isNotBlank() }
            val targetPersonId = item.optString("targetPersonId").trim().takeIf { it.isNotBlank() }
            val targetPersonName = item.optString("targetPersonName").trim().takeIf { it.isNotBlank() }
            if (bDate != null || clearB || dDate != null || clearD || unlinkParentId != null) {
                addIfNew(
                    ConflictResolutionOption(
                        label = label,
                        detail = detail.ifBlank { "Suggested by AI investigation." },
                        birthDate = bDate,
                        clearBirthDate = clearB,
                        deathDate = dDate,
                        clearDeathDate = clearD,
                        unlinkParentId = unlinkParentId,
                        unlinkParentName = unlinkParentName,
                        targetPersonId = targetPersonId,
                        targetPersonName = targetPersonName,
                        recommended = i == 0,
                        fromAi = true,
                    ),
                )
            }
        }
    }

    // 2. Smart deterministic options based on the person's recorded birth/death dates & full parent family context
    val bParsed = parseGedcomDate(person.birthDate)
    val dParsed = parseGedcomDate(person.deathDate)
    val birthYear = person.birthYear ?: bParsed.year
    val deathYear = person.deathYear ?: dParsed.year
    val birthLabel = person.birthDate.ifBlank { birthYear?.toString().orEmpty() }
    val deathLabel = person.deathDate.ifBlank { deathYear?.toString().orEmpty() }
    val deathPrecedesBirth = (birthYear != null && deathYear != null && deathYear < birthYear) ||
        proposal.headline.contains("precedes birth", ignoreCase = true)
    val conflictText = "${proposal.headline} ${proposal.reasoning}"
    val parentDetailsById = parentDetails.associateBy { it.person.id }
    val conflictingParents = parents.filter { parent ->
        val nameMatch = parent.fullName.isNotBlank() && conflictText.contains(parent.fullName, ignoreCase = true)
        val impossibleTimeline = birthYear != null && (
            (parent.deathYear != null && birthYear > parent.deathYear + 1) ||
                (parent.birthYear != null && (birthYear - parent.birthYear < 12 || (parent.sex == "F" && birthYear - parent.birthYear > 60)))
            )
        nameMatch || impossibleTimeline
    }

    val deterministic = mutableListOf<ConflictResolutionOption>()
    if (conflictingParents.isNotEmpty()) {
        val aiAlreadyRecommended = out.any { it.recommended }
        conflictingParents.forEachIndexed { idx, parent ->
            val pDetail = parentDetailsById[parent.id]
            val pBirthYear = parent.birthYear ?: parseGedcomDate(parent.birthDate).year
            val pDeathYear = parent.deathYear ?: parseGedcomDate(parent.deathDate).year
            val matchingMarriageDate = pDetail?.spouseGroups
                ?.map { it.family.marriageDate.trim() }
                ?.firstOrNull { mDate ->
                    mDate.isNotBlank() && (
                        mDate.equals(parent.birthDate.trim(), ignoreCase = true) ||
                            (pBirthYear != null && parseGedcomDate(mDate).year == pBirthYear)
                        )
                }
            val parentBirthConflictsChild = birthYear != null && pBirthYear != null &&
                (birthYear - pBirthYear < 12 || (parent.sex == "F" && birthYear - pBirthYear > 60))
            val parentDeathConflictsChild = birthYear != null && pDeathYear != null && birthYear > pDeathYear + 1

            if (matchingMarriageDate != null) {
                deterministic.add(
                    ConflictResolutionOption(
                        label = "Keep ${parent.fullName} & clear copied birth date",
                        detail = "${parent.fullName}'s birth date (${parent.birthDate}) matches their marriage date ($matchingMarriageDate) — likely a data-entry copy error. Clears ${parent.fullName}'s birth date while keeping the parent link.",
                        clearBirthDate = true,
                        targetPersonId = parent.id,
                        targetPersonName = parent.fullName,
                        recommended = !aiAlreadyRecommended && idx == 0 && !deathPrecedesBirth,
                    ),
                )
            } else if (parentBirthConflictsChild && parent.birthDate.isNotBlank()) {
                deterministic.add(
                    ConflictResolutionOption(
                        label = "Keep ${parent.fullName} & clear their birth date",
                        detail = "Clears ${parent.fullName}'s conflicting birth date (${parent.birthDate}) while keeping them linked as parent until verified.",
                        clearBirthDate = true,
                        targetPersonId = parent.id,
                        targetPersonName = parent.fullName,
                        recommended = !aiAlreadyRecommended && idx == 0 && !deathPrecedesBirth,
                    ),
                )
            } else if (parentDeathConflictsChild && parent.deathDate.isNotBlank()) {
                deterministic.add(
                    ConflictResolutionOption(
                        label = "Keep ${parent.fullName} & clear their death date",
                        detail = "Clears ${parent.fullName}'s conflicting death date (${parent.deathDate}) while keeping them linked as parent until verified.",
                        clearDeathDate = true,
                        targetPersonId = parent.id,
                        targetPersonName = parent.fullName,
                        recommended = false,
                    ),
                )
            }
            // Unlinking is offered only as a non-default fallback if you have confirmed this is the wrong person
            deterministic.add(
                ConflictResolutionOption(
                    label = "Unlink parent ${parent.fullName} (only if wrong person)",
                    detail = "Disconnect ${parent.fullName} (${parent.lifespanLabel}) as parent without deleting either profile. Use only if records show they are not the parent.",
                    unlinkParentId = parent.id,
                    unlinkParentName = parent.fullName,
                    recommended = false,
                ),
            )
        }
    }

    if (deathPrecedesBirth && deathYear != null) {
        val birthApprox = bParsed.approximate || (person.birthDay == null && person.deathDay != null)
        val deathApprox = dParsed.approximate || (person.deathDay == null && person.birthDay != null)
        val aiAlreadyRecommended = out.any { it.recommended } || deterministic.any { it.recommended }

        val removeBirthOpt = ConflictResolutionOption(
            label = "Remove birth date",
            detail = "Keep death ($deathLabel) and clear conflicting birth${if (birthLabel.isNotBlank()) " ($birthLabel)" else ""}.",
            clearBirthDate = true,
            recommended = !aiAlreadyRecommended && (birthApprox || !deathApprox),
        )
        val abtSameYearOpt = ConflictResolutionOption(
            label = "Set birth to ABT $deathYear",
            detail = "Estimate birth in same year as death (for example, an infant death or stillbirth).",
            birthDate = "ABT $deathYear",
            recommended = false,
        )
        val befDeathOpt = ConflictResolutionOption(
            label = "Set birth to BEF $deathYear",
            detail = "Record birth as occurring before death year $deathYear.",
            birthDate = "BEF $deathYear",
            recommended = false,
        )
        val removeDeathOpt = ConflictResolutionOption(
            label = "Remove death date",
            detail = "Keep birth ($birthLabel) and clear conflicting death ($deathLabel).",
            clearDeathDate = true,
            recommended = !aiAlreadyRecommended && deathApprox && !birthApprox,
        )

        if (removeDeathOpt.recommended) {
            deterministic.add(removeDeathOpt)
            deterministic.add(removeBirthOpt)
            deterministic.add(abtSameYearOpt)
            deterministic.add(befDeathOpt)
        } else {
            deterministic.add(removeBirthOpt)
            deterministic.add(abtSameYearOpt)
            deterministic.add(befDeathOpt)
            deterministic.add(removeDeathOpt)
        }
    } else {
        val alreadyRec = out.any { it.recommended } || deterministic.any { it.recommended }
        if (birthLabel.isNotBlank()) {
            deterministic.add(
                ConflictResolutionOption(
                    label = "Remove birth date",
                    detail = "Clear recorded birth date ($birthLabel).",
                    clearBirthDate = true,
                    recommended = !alreadyRec && bParsed.approximate,
                ),
            )
        }
        if (deathLabel.isNotBlank()) {
            deterministic.add(
                ConflictResolutionOption(
                    label = "Remove death date",
                    detail = "Clear recorded death date ($deathLabel).",
                    clearDeathDate = true,
                    recommended = !alreadyRec && !bParsed.approximate && dParsed.approximate,
                ),
            )
        }
    }

    deterministic.forEach(::addIfNew)
    return out
}
