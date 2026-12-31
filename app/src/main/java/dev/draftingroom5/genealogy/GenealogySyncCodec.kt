package dev.draftingroom5.genealogy

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

internal object GenealogyHashUtil {
    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val hex = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            hex.append("0123456789abcdef"[v ushr 4])
            hex.append("0123456789abcdef"[v and 0x0F])
        }
        return hex.toString()
    }
}

/**
 * Parses shared or browsed URLs from FamilySearch, Ancestry, Find A Grave, WikiTree,
 * and Newspapers.com into normalized provider + external ID pairs.
 */
internal object GenealogyUrlParser {
    private val URL_IN_TEXT_REGEX = Regex("https?://[^\\s<>\"'\\])]+", RegexOption.IGNORE_CASE)
    private val FAMILYSEARCH_PID_REGEX = Regex("\\b([A-Z0-9]{4}-[A-Z0-9]{3})\\b")
    private val FAMILYSEARCH_ARK_REGEX = Regex("/ark:/61903/([0-9]+:[0-9]+:[A-Z0-9-]+)", RegexOption.IGNORE_CASE)
    private val ANCESTRY_TREE_PERSON_REGEX = Regex("/family-tree/person/tree/(\\d+)/person/(\\d+)", RegexOption.IGNORE_CASE)
    private val ANCESTRY_TREE_SHORT_REGEX = Regex("/tree/(\\d+)/person/(\\d+)", RegexOption.IGNORE_CASE)
    private val ANCESTRY_RECORD_DISCOVERY_REGEX = Regex("/discoveryui-content/view/(\\d+):(\\d+)", RegexOption.IGNORE_CASE)
    private val ANCESTRY_RECORD_LEGACY_REGEX = Regex("[?&]dbid=(\\d+).*[?&]h=(\\d+)|[?&]h=(\\d+).*[?&]dbid=(\\d+)", RegexOption.IGNORE_CASE)
    private val FINDAGRAVE_MEMORIAL_REGEX = Regex("/memorial/(\\d+)", RegexOption.IGNORE_CASE)
    private val WIKITREE_ID_REGEX = Regex("/wiki/([A-Za-z][A-Za-z0-9_-]*-\\d+)", RegexOption.IGNORE_CASE)

    fun extractFirstUrl(sharedText: String): String? =
        URL_IN_TEXT_REGEX.find(sharedText.trim())?.value?.trimEnd('.', ',', ';', ')')

    fun parse(rawInput: String): ParsedExternalUrl? {
        val url = extractFirstUrl(rawInput) ?: rawInput.trim().takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
        if (url == null) {
            // Also allow pasting a bare FamilySearch PID like "KWJY-BPD"
            val pidMatch = FAMILYSEARCH_PID_REGEX.find(rawInput.trim().uppercase(Locale.ROOT)) ?: return null
            val pid = pidMatch.groupValues[1]
            return ParsedExternalUrl(
                rawUrl = "https://www.familysearch.org/tree/person/details/$pid",
                provider = ExternalProvider.FAMILYSEARCH,
                externalId = pid,
                recordType = "person",
                suggestedLabel = "FamilySearch Person $pid",
            )
        }
        val uri = runCatching { URI(url) }.getOrNull()
        val host = uri?.host?.lowercase(Locale.ROOT).orEmpty()
        val path = uri?.path.orEmpty()
        val fullPathAndQuery = buildString {
            append(path)
            uri?.rawQuery?.takeIf { it.isNotBlank() }?.let { append('?').append(it) }
        }

        if (host.contains("familysearch.org")) {
            FAMILYSEARCH_PID_REGEX.find(url.uppercase(Locale.ROOT))?.let { m ->
                val pid = m.groupValues[1]
                return ParsedExternalUrl(
                    rawUrl = url,
                    provider = ExternalProvider.FAMILYSEARCH,
                    externalId = pid,
                    recordType = "person",
                    suggestedLabel = "FamilySearch Person $pid",
                )
            }
            FAMILYSEARCH_ARK_REGEX.find(path)?.let { m ->
                val ark = "ark:/61903/${m.groupValues[1]}"
                return ParsedExternalUrl(
                    rawUrl = url,
                    provider = ExternalProvider.FAMILYSEARCH,
                    externalId = ark,
                    recordType = "record",
                    suggestedLabel = "FamilySearch Record ${m.groupValues[1]}",
                )
            }
            return ParsedExternalUrl(
                rawUrl = url,
                provider = ExternalProvider.FAMILYSEARCH,
                externalId = url.substringAfter("familysearch.org").take(120).ifBlank { url },
                recordType = "page",
                suggestedLabel = "FamilySearch Page",
            )
        }

        if (host.contains("ancestry.")) {
            (ANCESTRY_TREE_PERSON_REGEX.find(path) ?: ANCESTRY_TREE_SHORT_REGEX.find(path))?.let { m ->
                val treeId = m.groupValues[1]
                val personId = m.groupValues[2]
                return ParsedExternalUrl(
                    rawUrl = url,
                    provider = ExternalProvider.ANCESTRY,
                    externalId = "$treeId:$personId",
                    recordType = "person",
                    treeId = treeId,
                    suggestedLabel = "Ancestry Person $personId (Tree $treeId)",
                )
            }
            ANCESTRY_RECORD_DISCOVERY_REGEX.find(path)?.let { m ->
                val recId = m.groupValues[1]
                val dbId = m.groupValues[2]
                return ParsedExternalUrl(
                    rawUrl = url,
                    provider = ExternalProvider.ANCESTRY,
                    externalId = "record:$dbId:$recId",
                    recordType = "record",
                    suggestedLabel = "Ancestry Record $dbId:$recId",
                )
            }
            ANCESTRY_RECORD_LEGACY_REGEX.find(fullPathAndQuery)?.let { m ->
                val dbId = m.groupValues[1].ifBlank { m.groupValues[4] }
                val recId = m.groupValues[2].ifBlank { m.groupValues[3] }
                return ParsedExternalUrl(
                    rawUrl = url,
                    provider = ExternalProvider.ANCESTRY,
                    externalId = "record:$dbId:$recId",
                    recordType = "record",
                    suggestedLabel = "Ancestry Record $dbId:$recId",
                )
            }
            return ParsedExternalUrl(
                rawUrl = url,
                provider = ExternalProvider.ANCESTRY,
                externalId = path.trim('/').take(120).ifBlank { url },
                recordType = "page",
                suggestedLabel = "Ancestry Page",
            )
        }

        if (host.contains("findagrave.com")) {
            FINDAGRAVE_MEMORIAL_REGEX.find(path)?.let { m ->
                return ParsedExternalUrl(
                    rawUrl = url,
                    provider = ExternalProvider.FINDAGRAVE,
                    externalId = m.groupValues[1],
                    recordType = "memorial",
                    suggestedLabel = "Find A Grave #${m.groupValues[1]}",
                )
            }
        }

        if (host.contains("wikitree.com")) {
            WIKITREE_ID_REGEX.find(path)?.let { m ->
                return ParsedExternalUrl(
                    rawUrl = url,
                    provider = ExternalProvider.WIKITREE,
                    externalId = m.groupValues[1],
                    recordType = "person",
                    suggestedLabel = "WikiTree ${m.groupValues[1]}",
                )
            }
        }

        val provider = when {
            host.contains("newspapers.com") -> ExternalProvider.NEWSPAPERS
            else -> ExternalProvider.WEB
        }
        return ParsedExternalUrl(
            rawUrl = url,
            provider = provider,
            externalId = url.take(160),
            recordType = "page",
            suggestedLabel = host.removePrefix("www.").ifBlank { "Web Reference" },
        )
    }
}

/**
 * Pure conflict-protection and non-destructive merge rules shared by RootsMagic bulk sync,
 * PC mailbox results, and WebView clips.
 */
internal object GenealogyConflictGuard {

    fun detectEditedFields(before: GenealogyPerson, after: GenealogyPerson): Set<String> {
        val changed = LinkedHashSet<String>()
        if (before.givenName != after.givenName) changed.add(LockablePersonField.GIVEN_NAME)
        if (before.surname != after.surname) changed.add(LockablePersonField.SURNAME)
        if (before.suffix != after.suffix) changed.add(LockablePersonField.SUFFIX)
        if (before.aka != after.aka) changed.add(LockablePersonField.AKA)
        if (before.sex != after.sex) changed.add(LockablePersonField.SEX)
        if (before.birthDate != after.birthDate) changed.add(LockablePersonField.BIRTH_DATE)
        if (before.birthPlace != after.birthPlace) changed.add(LockablePersonField.BIRTH_PLACE)
        if (before.deathDate != after.deathDate) changed.add(LockablePersonField.DEATH_DATE)
        if (before.deathPlace != after.deathPlace) changed.add(LockablePersonField.DEATH_PLACE)
        if (before.burialDate != after.burialDate) changed.add(LockablePersonField.BURIAL_DATE)
        if (before.burialPlace != after.burialPlace) changed.add(LockablePersonField.BURIAL_PLACE)
        if (before.primaryPhotoLocalPath != after.primaryPhotoLocalPath || before.primaryPhotoFileName != after.primaryPhotoFileName) {
            changed.add(LockablePersonField.PRIMARY_PHOTO)
        }
        return changed
    }

    data class MergeOutcome(
        val merged: GenealogyPerson,
        val changed: Boolean,
        val lockedConflicts: Map<String, Pair<String, String>>, // field -> (existingLocked, incoming)
    )

    /**
     * Merges incoming external person fields onto [existing] without ever overwriting locked user fields
     * or replacing non-blank local values with empty strings.
     */
    fun mergeExternalPerson(existing: GenealogyPerson, incoming: GenealogyPerson): MergeOutcome {
        val locks = existing.lockedFields
        val conflicts = LinkedHashMap<String, Pair<String, String>>()

        fun pickString(field: String, cur: String, ext: String): String {
            val cleanExt = ext.trim()
            if (cleanExt.isEmpty() || cleanExt.equals(cur.trim(), ignoreCase = true)) return cur
            if (field in locks) {
                conflicts[field] = cur to cleanExt
                return cur
            }
            // Only fill blanks or refine shorter/less-specific strings when not locked
            return if (cur.isBlank()) cleanExt else cur
        }

        val given = pickString(LockablePersonField.GIVEN_NAME, existing.givenName, incoming.givenName)
        val surname = pickString(LockablePersonField.SURNAME, existing.surname, incoming.surname)
        val suffix = pickString(LockablePersonField.SUFFIX, existing.suffix, incoming.suffix)
        val aka = pickString(LockablePersonField.AKA, existing.aka, incoming.aka)
        val sex = if (LockablePersonField.SEX in locks) existing.sex
        else if (existing.sex == "U" && incoming.sex in setOf("M", "F", "X")) incoming.sex else existing.sex

        val birthDate = pickString(LockablePersonField.BIRTH_DATE, existing.birthDate, incoming.birthDate)
        val birthPlace = pickString(LockablePersonField.BIRTH_PLACE, existing.birthPlace, incoming.birthPlace)
        val deathDate = pickString(LockablePersonField.DEATH_DATE, existing.deathDate, incoming.deathDate)
        val deathPlace = pickString(LockablePersonField.DEATH_PLACE, existing.deathPlace, incoming.deathPlace)
        val burialDate = pickString(LockablePersonField.BURIAL_DATE, existing.burialDate, incoming.burialDate)
        val burialPlace = pickString(LockablePersonField.BURIAL_PLACE, existing.burialPlace, incoming.burialPlace)

        val birthParsed = parseGedcomDate(birthDate)
        val deathParsed = parseGedcomDate(deathDate)
        val fullName = listOf(given, surname, suffix).filter { it.isNotBlank() }.joinToString(" ").ifBlank { existing.fullName }

        val merged = existing.copy(
            fullName = fullName,
            givenName = given,
            surname = surname,
            suffix = suffix,
            aka = aka,
            sex = sex,
            birthDate = birthDate,
            birthYear = birthParsed.year ?: existing.birthYear,
            birthMonth = birthParsed.month ?: existing.birthMonth,
            birthDay = birthParsed.day ?: existing.birthDay,
            birthPlace = birthPlace,
            deathDate = deathDate,
            deathYear = deathParsed.year ?: existing.deathYear,
            deathMonth = deathParsed.month ?: existing.deathMonth,
            deathDay = deathParsed.day ?: existing.deathDay,
            deathPlace = deathPlace,
            burialDate = burialDate,
            burialPlace = burialPlace,
        )
        return MergeOutcome(merged, merged != existing, conflicts)
    }
}

// --- Async Google Drive / PC Research Mailbox Protocol Models ---

internal data class PcResearchFinding(
    val personId: String,
    val kind: ProposalKind = ProposalKind.EVIDENCE,
    val secondaryPersonId: String? = null,
    val headline: String,
    val reasoning: String,
    val confidence: Int,
    val sourceName: String,
    val provider: String = ExternalProvider.ROOTSMAGIC,
    val sourceUrl: String = "",
    val citationText: String = "",
    val proposedChanges: JSONObject = JSONObject(),
    val externalLinks: List<ExternalLink> = emptyList(),
    val mediaSha256: String = "",
    val mediaFileName: String = "",
    val mediaTitle: String = "",
    val resolvesProposalId: String? = null,
    val rawJson: String = "{}",
)

internal data class PcResultBundle(
    val schemaVersion: Int,
    val batchId: String,
    val producedAtMillis: Long,
    val workerName: String,
    val findings: List<PcResearchFinding>,
    val mediaFiles: Map<String, ByteArray>, // sha256 -> verified bytes
    val rawMediaFilenames: Map<String, String> = emptyMap(), // sha256 -> original file name
)

internal data class ValidatedFinding(
    val proposal: GenealogyProposal,
    val externalLinks: List<ExternalLink>,
    val sourceRecord: GenealogySourceRecord?,
    val mediaBytes: ByteArray?,
    val mediaSha256: String,
    val mediaFileName: String,
    val mediaTitle: String,
    val resolvesProposalId: String?,
    val warnings: List<String> = emptyList(),
)

internal data class ValidationReport(
    val batchId: String,
    val accepted: List<ValidatedFinding>,
    val rejectedReasons: List<String>,
)

internal data class SyncBundlePersonRecord(
    val externalProvider: String,
    val externalId: String,
    val person: GenealogyPerson,
    val externalLinks: List<ExternalLink>,
    val events: List<GenealogyEvent>,
    val notes: List<GenealogyNote>,
    val mediaRefs: List<SyncMediaRef>,
    val sources: List<Pair<GenealogySourceRecord, String>>, // source + pageDetail
)

internal data class SyncMediaRef(
    val sha256: String,
    val fileName: String,
    val title: String,
    val note: String,
    val isPrimary: Boolean,
    val sourceUrl: String,
)

internal data class SyncBundleFamilyRecord(
    val externalId: String,
    val husbandExternalId: String?,
    val wifeExternalId: String?,
    val childExternalIds: List<String>,
    val marriageDate: String,
    val marriagePlace: String,
    val divorced: Boolean,
    val divorceDate: String,
)

internal data class ParsedSyncBundle(
    val batchId: String,
    val provider: String,
    val people: List<SyncBundlePersonRecord>,
    val families: List<SyncBundleFamilyRecord>,
    val mediaBytesBySha256: Map<String, ByteArray>,
)

internal data class SyncImportSummary(
    val peopleUpdated: Int = 0,
    val peopleInserted: Int = 0,
    val familiesUpserted: Int = 0,
    val linksUpserted: Int = 0,
    val sourcesUpserted: Int = 0,
    val mediaAdded: Int = 0,
    val mediaDeduplicated: Int = 0,
    val proposalsQueued: Int = 0,
    val findingsRejected: Int = 0,
)

internal object GenealogyMailboxCodec {

    const val REQUEST_SCHEMA_VERSION = 1
    const val RESULT_SCHEMA_VERSION = 1

    fun buildResearchRequestJson(
        batchId: String,
        appVersion: String,
        candidates: List<GenealogyPersonDetail>,
        pendingProposalsByPerson: Map<String, List<GenealogyProposal>>,
        knownMediaSha256: Collection<String>,
        createdAtMillis: Long = System.currentTimeMillis(),
    ): String {
        val root = JSONObject()
        root.put("schemaVersion", REQUEST_SCHEMA_VERSION)
        root.put("format", "dr5-research-request")
        root.put("batchId", batchId)
        root.put("createdAtMillis", createdAtMillis)
        root.put("appVersion", appVersion)
        root.put("knownMediaSha256", JSONArray(knownMediaSha256.distinct().take(50_000)))

        val candidatesArr = JSONArray()
        candidates.forEach { detail ->
            val p = detail.person
            val obj = JSONObject().apply {
                put("personId", p.id)
                put("fullName", p.fullName)
                put("givenName", p.givenName)
                put("surname", p.surname)
                put("suffix", p.suffix)
                put("aka", p.aka)
                put("sex", p.sex)
                put("birthDate", p.birthDate)
                put("birthYear", p.birthYear ?: JSONObject.NULL)
                put("birthPlace", p.birthPlace)
                put("deathDate", p.deathDate)
                put("deathYear", p.deathYear ?: JSONObject.NULL)
                put("deathPlace", p.deathPlace)
                put("burialDate", p.burialDate)
                put("burialPlace", p.burialPlace)
                put("hasPrimaryPhoto", p.primaryPhotoLocalPath.isNotBlank() || p.primaryPhotoFileName.isNotBlank())
                put("lockedFields", JSONArray(p.lockedFields.sorted()))
                put("parents", JSONArray().apply {
                    detail.parents.forEach { par ->
                        put(JSONObject().put("id", par.id).put("name", par.fullName).put("sex", par.sex).put("birthYear", par.birthYear ?: JSONObject.NULL).put("deathYear", par.deathYear ?: JSONObject.NULL))
                    }
                })
                put("spouses", JSONArray().apply {
                    detail.spouseGroups.forEach { g ->
                        put(JSONObject().apply {
                            put("id", g.spouse?.id ?: "")
                            put("name", g.spouse?.fullName ?: "")
                            put("marriageDate", g.family.marriageDate)
                            put("marriagePlace", g.family.marriagePlace)
                            put("children", JSONArray(g.children.take(12).map { "${it.fullName} (${it.lifespanLabel})" }))
                        })
                    }
                })
                put("siblings", JSONArray(detail.siblings.take(10).map { "${it.fullName} (${it.lifespanLabel})" }))
                put("events", JSONArray().apply {
                    detail.events.take(12).forEach { ev ->
                        put(JSONObject().put("tag", ev.tag).put("label", ev.label).put("date", ev.dateRaw).put("place", ev.place).put("description", ev.description))
                    }
                })
                put("notesExcerpt", detail.notes.joinToString("\n---\n") { it.text }.take(2000))
                put("externalLinks", JSONArray().apply {
                    detail.externalLinks.forEach { link ->
                        put(JSONObject().put("provider", link.provider).put("externalId", link.externalId).put("url", link.externalUrl))
                    }
                })
                val openIssues = pendingProposalsByPerson[p.id].orEmpty()
                put("openIssues", JSONArray().apply {
                    openIssues.forEach { prop ->
                        put(JSONObject().apply {
                            put("proposalId", prop.id)
                            put("kind", prop.kind.name)
                            put("headline", prop.headline)
                            put("reasoning", prop.reasoning)
                            put("secondaryPersonId", prop.secondaryPersonId ?: "")
                            put("secondaryPersonName", prop.secondaryPersonName ?: "")
                        })
                    }
                })
            }
            candidatesArr.put(obj)
        }
        root.put("candidates", candidatesArr)
        return root.toString(2)
    }

    /**
     * Reads either a .dr5res.zip bundle (result.json + media/<sha256>.<ext>) or a plain JSON result file.
     */
    fun parseResultBundle(bytes: ByteArray): PcResultBundle {
        val isZip = bytes.size >= 2 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()
        var jsonText: String? = null
        val mediaBytes = LinkedHashMap<String, ByteArray>()
        val mediaNames = LinkedHashMap<String, String>()

        if (isZip) {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val name = entry.name.replace('\\', '/')
                        val entryBytes = zis.readBytes()
                        if (name.equals("result.json", ignoreCase = true) || name.endsWith("/result.json", ignoreCase = true)) {
                            jsonText = entryBytes.toString(Charsets.UTF_8)
                        } else if (name.startsWith("media/", ignoreCase = true) && entryBytes.size <= 8 * 1024 * 1024) {
                            val actualSha = GenealogyHashUtil.sha256Hex(entryBytes)
                            val fileName = extractFileName(name)
                            mediaBytes[actualSha] = entryBytes
                            mediaNames[actualSha] = fileName
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        } else {
            jsonText = bytes.toString(Charsets.UTF_8)
        }

        val rawJson = jsonText ?: error("Result bundle is missing result.json")
        val root = JSONObject(rawJson)
        val schemaVersion = root.optInt("schemaVersion", 1)
        val batchId = root.optString("batchId").ifBlank { "batch-${System.currentTimeMillis()}" }
        val producedAt = root.optLong("producedAtMillis", System.currentTimeMillis())
        val workerName = root.optString("workerName", "PC Research Worker")
        val findingsArr = root.optJSONArray("findings") ?: JSONArray()

        val findings = ArrayList<PcResearchFinding>(findingsArr.length())
        for (i in 0 until findingsArr.length()) {
            val f = findingsArr.optJSONObject(i) ?: continue
            val personId = f.optString("personId").trim()
            if (personId.isEmpty()) continue
            val headline = f.optString("headline").trim()
            if (headline.isEmpty()) continue
            val kind = runCatching { ProposalKind.valueOf(f.optString("kind", "EVIDENCE").uppercase(Locale.ROOT)) }
                .getOrDefault(ProposalKind.EVIDENCE)
            val changes = f.optJSONObject("proposedChanges") ?: JSONObject()
            val linksArr = f.optJSONArray("externalLinks") ?: JSONArray()
            val links = ArrayList<ExternalLink>(linksArr.length())
            for (j in 0 until linksArr.length()) {
                val lo = linksArr.optJSONObject(j) ?: continue
                val prov = lo.optString("provider").trim().lowercase(Locale.ROOT)
                val extId = lo.optString("externalId").trim()
                if (prov.isNotEmpty() && extId.isNotEmpty()) {
                    links.add(
                        ExternalLink(
                            entityType = lo.optString("entityType", "person"),
                            entityId = personId,
                            provider = prov,
                            externalId = extId,
                            externalUrl = lo.optString("url", lo.optString("externalUrl")),
                            rawPayloadJson = lo.optJSONObject("rawPayload")?.toString() ?: "{}",
                            lastSyncedAtMillis = producedAt,
                        ),
                    )
                }
            }
            findings.add(
                PcResearchFinding(
                    personId = personId,
                    kind = kind,
                    secondaryPersonId = f.optString("secondaryPersonId").takeIf { it.isNotBlank() },
                    headline = headline,
                    reasoning = f.optString("reasoning").ifBlank { "Verified by PC research worker." },
                    confidence = f.optInt("confidence", 80).coerceIn(10, 99),
                    sourceName = f.optString("sourceName").ifBlank { ExternalProvider.displayName(f.optString("provider", "rootsmagic")) },
                    provider = f.optString("provider", ExternalProvider.ROOTSMAGIC).lowercase(Locale.ROOT),
                    sourceUrl = f.optString("sourceUrl").trim(),
                    citationText = f.optString("citationText").trim(),
                    proposedChanges = changes,
                    externalLinks = links,
                    mediaSha256 = f.optString("mediaSha256").trim().lowercase(Locale.ROOT),
                    mediaFileName = f.optString("mediaFileName").trim(),
                    mediaTitle = f.optString("mediaTitle").trim(),
                    resolvesProposalId = f.optString("resolvesProposalId").takeIf { it.isNotBlank() },
                    rawJson = f.toString(),
                ),
            )
        }
        return PcResultBundle(schemaVersion, batchId, producedAt, workerName, findings, mediaBytes, mediaNames)
    }

    /**
     * Validates a PC result bundle against the local tree before presenting findings for user approval.
     * - Verifies target people exist (or resolves via external ID).
     * - Protects user-locked fields (strips automatic overwrite, annotates comparison for manual review).
     * - Checks biological/timeline plausibility of proposed birth/death dates against parents & existing dates.
     * - Verifies SHA-256 checksums on attached media.
     */
    fun validateResultBundle(
        bundle: PcResultBundle,
        lookupPerson: (String) -> GenealogyPerson?,
        lookupParents: (String) -> List<GenealogyPerson>,
        lookupByExternalId: (provider: String, externalId: String) -> String?,
    ): ValidationReport {
        val accepted = mutableListOf<ValidatedFinding>()
        val rejected = mutableListOf<String>()

        for ((idx, f) in bundle.findings.withIndex()) {
            val resolvedPerson = lookupPerson(f.personId)
                ?: f.externalLinks.firstNotNullOfOrNull { link ->
                    lookupByExternalId(link.provider, link.externalId)?.let(lookupPerson)
                }
            if (resolvedPerson == null) {
                rejected.add("Finding #$idx (${f.headline}): person ${f.personId} not found in local tree.")
                continue
            }

            // Copy changes so we can safely filter out locked or no-op fields
            val sanitizedChanges = JSONObject(f.proposedChanges.toString())
            val warnings = mutableListOf<String>()
            val lockedDisagreements = mutableListOf<String>()

            fun checkField(fieldKey: String, currentVal: String) {
                val proposed = sanitizedChanges.optString(fieldKey).trim()
                if (proposed.isEmpty()) {
                    sanitizedChanges.remove(fieldKey)
                    return
                }
                if (proposed.equals(currentVal.trim(), ignoreCase = true)) {
                    sanitizedChanges.remove(fieldKey)
                    return
                }
                if (fieldKey in resolvedPerson.lockedFields) {
                    sanitizedChanges.remove(fieldKey)
                    lockedDisagreements.add("$fieldKey: kept your locked value '$currentVal' (external suggests '$proposed')")
                }
            }

            checkField(LockablePersonField.GIVEN_NAME, resolvedPerson.givenName)
            checkField(LockablePersonField.SURNAME, resolvedPerson.surname)
            checkField(LockablePersonField.AKA, resolvedPerson.aka)
            checkField(LockablePersonField.BIRTH_DATE, resolvedPerson.birthDate)
            checkField(LockablePersonField.BIRTH_PLACE, resolvedPerson.birthPlace)
            checkField(LockablePersonField.DEATH_DATE, resolvedPerson.deathDate)
            checkField(LockablePersonField.DEATH_PLACE, resolvedPerson.deathPlace)
            checkField(LockablePersonField.BURIAL_DATE, resolvedPerson.burialDate)
            checkField(LockablePersonField.BURIAL_PLACE, resolvedPerson.burialPlace)

            // Timeline sanity check on simulated post-apply person
            val simBirthDate = sanitizedChanges.optString("birthDate").ifBlank { resolvedPerson.birthDate }
            val simDeathDate = sanitizedChanges.optString("deathDate").ifBlank { resolvedPerson.deathDate }
            val simBirthYear = parseGedcomDate(simBirthDate).year ?: resolvedPerson.birthYear
            val simDeathYear = parseGedcomDate(simDeathDate).year ?: resolvedPerson.deathYear
            if (simBirthYear != null && simDeathYear != null && (simDeathYear < simBirthYear || simDeathYear - simBirthYear > 115)) {
                rejected.add("Finding '${f.headline}' for ${resolvedPerson.fullName}: implausible dates ($simBirthYear–$simDeathYear).")
                continue
            }
            val parents = lookupParents(resolvedPerson.id)
            if (simBirthYear != null && parents.isNotEmpty()) {
                val parentConflict = parents.firstOrNull { par ->
                    val pb = par.birthYear
                    val pd = par.deathYear
                    (pb != null && simBirthYear - pb < 11) || (pd != null && simBirthYear > pd + (if (par.sex == "F") 0 else 1))
                }
                if (parentConflict != null && sanitizedChanges.has("birthDate")) {
                    warnings.add("Proposed birth year $simBirthYear conflicts with parent ${parentConflict.fullName} (${parentConflict.lifespanLabel}); verify carefully.")
                }
            }

            // Verify attached media hash if specified
            var attachedBytes: ByteArray? = null
            var verifiedSha = ""
            var mediaName = f.mediaFileName
            if (f.mediaSha256.isNotBlank()) {
                val bytes = bundle.mediaFiles[f.mediaSha256]
                if (bytes != null) {
                    attachedBytes = bytes
                    verifiedSha = f.mediaSha256
                    if (mediaName.isBlank()) mediaName = bundle.rawMediaFilenames[f.mediaSha256].orEmpty()
                } else {
                    warnings.add("Referenced image (${f.mediaSha256.take(8)}…) was already deduplicated or missing from bundle.")
                }
            }

            // Keep external links & source citation embedded inside proposedChanges so approveProposal attaches them cleanly
            if (f.externalLinks.isNotEmpty()) {
                val linksArr = JSONArray()
                f.externalLinks.forEach { link ->
                    linksArr.put(JSONObject().apply {
                        put("provider", link.provider)
                        put("externalId", link.externalId)
                        put("url", link.externalUrl)
                    })
                }
                sanitizedChanges.put("_externalLinks", linksArr)
            }
            if (f.citationText.isNotBlank() || f.sourceUrl.isNotBlank()) {
                sanitizedChanges.put("_sourceProvider", f.provider)
                sanitizedChanges.put("_citationText", f.citationText)
                sanitizedChanges.put("_sourceTitle", f.headline)
            }

            val finalReasoning = buildString {
                append(f.reasoning.trim())
                if (f.citationText.isNotBlank()) {
                    append("\n\nCitation: ").append(f.citationText.trim())
                }
                if (lockedDisagreements.isNotEmpty()) {
                    append("\n\nProtected edits: ").append(lockedDisagreements.joinToString("; "))
                }
                if (warnings.isNotEmpty()) {
                    append("\n\nValidation note: ").append(warnings.joinToString(" "))
                }
            }

            val adjustedConfidence = (f.confidence - (warnings.size * 15)).coerceIn(30, 99)
            val secondaryPerson = f.secondaryPersonId?.let(lookupPerson)
            val proposalId = "pc:${bundle.batchId}:${resolvedPerson.id}:${f.provider}:${f.headline.hashCode()}"

            val proposal = GenealogyProposal(
                id = proposalId,
                kind = f.kind,
                personId = resolvedPerson.id,
                personName = "${resolvedPerson.fullName} (${resolvedPerson.lifespanLabel})",
                secondaryPersonId = secondaryPerson?.id,
                secondaryPersonName = secondaryPerson?.let { "${it.fullName} (${it.lifespanLabel})" },
                confidence = adjustedConfidence,
                sourceName = "${f.sourceName} (PC)",
                sourceUrl = f.sourceUrl,
                headline = f.headline,
                reasoning = finalReasoning,
                proposedChangesJson = sanitizedChanges.toString(),
                createdAtMillis = bundle.producedAtMillis,
            )

            val sourceRecord = if (f.citationText.isNotBlank() || f.sourceUrl.isNotBlank()) {
                GenealogySourceRecord(
                    id = "@S${GenealogyHashUtil.sha256Hex("${f.provider}|${f.sourceUrl}|${f.headline}".toByteArray()).take(10).uppercase(Locale.ROOT)}@",
                    title = f.headline,
                    author = f.sourceName,
                    publication = ExternalProvider.displayName(f.provider),
                    url = f.sourceUrl,
                    excerpt = f.citationText,
                    capturedAtMillis = bundle.producedAtMillis,
                    provider = f.provider,
                    rawJson = f.rawJson,
                )
            } else null

            accepted.add(
                ValidatedFinding(
                    proposal = proposal,
                    externalLinks = f.externalLinks.map { it.copy(entityId = resolvedPerson.id) },
                    sourceRecord = sourceRecord,
                    mediaBytes = attachedBytes,
                    mediaSha256 = verifiedSha,
                    mediaFileName = mediaName,
                    mediaTitle = f.mediaTitle.ifBlank { "${f.sourceName}: ${f.headline}" },
                    resolvesProposalId = f.resolvesProposalId,
                    warnings = warnings,
                ),
            )
        }

        return ValidationReport(bundle.batchId, accepted, rejected)
    }

    /**
     * Parses a RootsMagic bulk delta sync bundle (.dr5sync.zip containing manifest.json, records.ndjson, and media/).
     */
    fun parseSyncBundle(inputStream: InputStream): ParsedSyncBundle {
        var batchId = "sync-${System.currentTimeMillis()}"
        var provider = ExternalProvider.ROOTSMAGIC
        var ndjsonText: String? = null
        val mediaBySha = LinkedHashMap<String, ByteArray>()

        ZipInputStream(BufferedInputStream(inputStream, 64 * 1024)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val name = entry.name.replace('\\', '/')
                    when {
                        name.equals("manifest.json", ignoreCase = true) -> {
                            val obj = JSONObject(zis.readBytes().toString(Charsets.UTF_8))
                            batchId = obj.optString("batchId", batchId)
                            provider = obj.optString("provider", provider).lowercase(Locale.ROOT)
                        }
                        name.equals("records.ndjson", ignoreCase = true) -> {
                            ndjsonText = zis.readBytes().toString(Charsets.UTF_8)
                        }
                        name.startsWith("media/", ignoreCase = true) -> {
                            val bytes = zis.readBytes()
                            if (bytes.size <= 12 * 1024 * 1024) {
                                mediaBySha[GenealogyHashUtil.sha256Hex(bytes)] = bytes
                            }
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val people = mutableListOf<SyncBundlePersonRecord>()
        val families = mutableListOf<SyncBundleFamilyRecord>()
        val reader = BufferedReader(InputStreamReader(ByteArrayInputStream((ndjsonText ?: "").toByteArray(Charsets.UTF_8)), Charsets.UTF_8))
        while (true) {
            val line = reader.readLine() ?: break
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: continue
            when (obj.optString("type").lowercase(Locale.ROOT)) {
                "person" -> {
                    val extId = obj.optString("externalId").ifBlank { obj.optString("id") }
                    if (extId.isBlank()) continue
                    val given = obj.optString("givenName").trim()
                    val surname = obj.optString("surname").trim()
                    val suffix = obj.optString("suffix").trim()
                    val full = obj.optString("fullName").ifBlank { listOf(given, surname, suffix).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "Unknown" } }
                    val bDate = obj.optString("birthDate").trim()
                    val dDate = obj.optString("deathDate").trim()
                    val bp = parseGedcomDate(bDate)
                    val dp = parseGedcomDate(dDate)
                    val now = System.currentTimeMillis()
                    val person = GenealogyPerson(
                        id = obj.optString("gedcomId").ifBlank { "@RM${extId}@" },
                        fullName = full,
                        givenName = given,
                        surname = surname,
                        suffix = suffix,
                        aka = obj.optString("aka").trim(),
                        sex = obj.optString("sex", "U").uppercase(Locale.ROOT).take(1).ifBlank { "U" },
                        birthDate = bDate,
                        birthYear = bp.year,
                        birthMonth = bp.month,
                        birthDay = bp.day,
                        birthPlace = obj.optString("birthPlace").trim(),
                        deathDate = dDate,
                        deathYear = dp.year,
                        deathMonth = dp.month,
                        deathDay = dp.day,
                        deathPlace = obj.optString("deathPlace").trim(),
                        burialDate = obj.optString("burialDate").trim(),
                        burialPlace = obj.optString("burialPlace").trim(),
                        updatedAtMillis = now,
                    )

                    val links = mutableListOf(
                        ExternalLink(entityType = "person", entityId = person.id, provider = provider, externalId = extId, lastSyncedAtMillis = now),
                    )
                    obj.optJSONArray("externalLinks")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val lo = arr.optJSONObject(i) ?: continue
                            val lProv = lo.optString("provider").trim().lowercase(Locale.ROOT)
                            val lId = lo.optString("externalId").trim()
                            if (lProv.isNotEmpty() && lId.isNotEmpty()) {
                                links.add(
                                    ExternalLink(
                                        entityType = "person",
                                        entityId = person.id,
                                        provider = lProv,
                                        externalId = lId,
                                        externalUrl = lo.optString("url"),
                                        lastSyncedAtMillis = now,
                                    ),
                                )
                            }
                        }
                    }

                    val events = mutableListOf<GenealogyEvent>()
                    obj.optJSONArray("events")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val eo = arr.optJSONObject(i) ?: continue
                            val dateRaw = eo.optString("date").trim()
                            val parsed = parseGedcomDate(dateRaw)
                            val tag = eo.optString("tag", "EVEN").uppercase(Locale.ROOT)
                            events.add(
                                GenealogyEvent(
                                    personId = person.id,
                                    tag = tag,
                                    label = eo.optString("label").ifBlank { GedcomCodec.eventLabelForTag(tag) },
                                    dateRaw = dateRaw,
                                    year = parsed.year,
                                    month = parsed.month,
                                    day = parsed.day,
                                    place = eo.optString("place").trim(),
                                    description = eo.optString("description").trim(),
                                    attribution = ExternalProvider.displayName(provider),
                                    externalKey = eo.optString("externalKey").ifBlank { "$provider:$extId:$tag:$dateRaw:${eo.optString("place").trim()}" },
                                ),
                            )
                        }
                    }

                    val notes = mutableListOf<GenealogyNote>()
                    obj.optJSONArray("notes")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val txt = arr.optString(i).trim()
                            if (txt.isNotEmpty()) {
                                notes.add(GenealogyNote(ownerId = person.id, text = txt, attribution = ExternalProvider.displayName(provider)))
                            }
                        }
                    }

                    val mediaRefs = mutableListOf<SyncMediaRef>()
                    obj.optJSONArray("media")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val mo = arr.optJSONObject(i) ?: continue
                            val sha = mo.optString("sha256").trim().lowercase(Locale.ROOT)
                            val fn = mo.optString("fileName").trim()
                            if (sha.isNotEmpty() || fn.isNotEmpty()) {
                                mediaRefs.add(
                                    SyncMediaRef(
                                        sha256 = sha,
                                        fileName = fn,
                                        title = mo.optString("title").trim(),
                                        note = mo.optString("note").trim(),
                                        isPrimary = mo.optBoolean("isPrimary", false),
                                        sourceUrl = mo.optString("sourceUrl").trim(),
                                    ),
                                )
                            }
                        }
                    }

                    val sources = mutableListOf<Pair<GenealogySourceRecord, String>>()
                    obj.optJSONArray("citations")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val co = arr.optJSONObject(i) ?: continue
                            val title = co.optString("title").trim()
                            val citText = co.optString("citationText").trim()
                            val url = co.optString("url").trim()
                            if (title.isEmpty() && citText.isEmpty()) continue
                            val srcId = "@S${GenealogyHashUtil.sha256Hex("$provider|$title|$url".toByteArray()).take(10).uppercase(Locale.ROOT)}@"
                            sources.add(
                                GenealogySourceRecord(
                                    id = srcId,
                                    title = title.ifBlank { citText.take(80) },
                                    author = co.optString("author").trim(),
                                    publication = co.optString("publication").trim().ifBlank { ExternalProvider.displayName(provider) },
                                    url = url,
                                    excerpt = citText,
                                    capturedAtMillis = now,
                                    provider = co.optString("provider", provider).lowercase(Locale.ROOT),
                                ) to co.optString("pageDetail").trim(),
                            )
                        }
                    }

                    people.add(SyncBundlePersonRecord(provider, extId, person, links, events, notes, mediaRefs, sources))
                }
                "family" -> {
                    val extId = obj.optString("externalId").ifBlank { obj.optString("id") }
                    if (extId.isBlank()) continue
                    val children = mutableListOf<String>()
                    obj.optJSONArray("childExternalIds")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            arr.optString(i).takeIf { it.isNotBlank() }?.let(children::add)
                        }
                    }
                    families.add(
                        SyncBundleFamilyRecord(
                            externalId = extId,
                            husbandExternalId = obj.optString("husbandExternalId").takeIf { it.isNotBlank() },
                            wifeExternalId = obj.optString("wifeExternalId").takeIf { it.isNotBlank() },
                            childExternalIds = children,
                            marriageDate = obj.optString("marriageDate").trim(),
                            marriagePlace = obj.optString("marriagePlace").trim(),
                            divorced = obj.optBoolean("divorced", false),
                            divorceDate = obj.optString("divorceDate").trim(),
                        ),
                    )
                }
            }
        }
        return ParsedSyncBundle(batchId, provider, people, families, mediaBySha)
    }

    /** Serializes external links, locked fields, and media provenance into a .gdz sidecar JSON. */
    fun encodeSidecarMetadata(
        lockedFieldsByPerson: Map<String, Set<String>>,
        externalLinks: List<ExternalLink>,
        mediaProvenance: List<GenealogyMedia>,
    ): String {
        val root = JSONObject()
        root.put("schemaVersion", 1)
        root.put("lockedFields", JSONObject().apply {
            lockedFieldsByPerson.forEach { (id, fields) ->
                if (fields.isNotEmpty()) put(id, JSONArray(fields.sorted()))
            }
        })
        root.put("externalLinks", JSONArray().apply {
            externalLinks.forEach { l ->
                put(JSONObject().apply {
                    put("entityType", l.entityType)
                    put("entityId", l.entityId)
                    put("provider", l.provider)
                    put("externalId", l.externalId)
                    put("externalUrl", l.externalUrl)
                    put("rawPayloadJson", l.rawPayloadJson)
                    put("lastSyncedAtMillis", l.lastSyncedAtMillis)
                })
            }
        })
        root.put("mediaProvenance", JSONArray().apply {
            mediaProvenance.forEach { m ->
                if (m.sha256Hash.isNotBlank() || m.sourceType != MediaSourceType.GEDCOM_IMPORT) {
                    put(JSONObject().apply {
                        put("ownerId", m.ownerId)
                        put("fileName", m.fileName)
                        put("sha256Hash", m.sha256Hash)
                        put("sourceType", m.sourceType)
                        put("sourceUrl", m.sourceUrl)
                        put("createdAtMillis", m.createdAtMillis)
                    })
                }
            }
        })
        return root.toString()
    }
}
