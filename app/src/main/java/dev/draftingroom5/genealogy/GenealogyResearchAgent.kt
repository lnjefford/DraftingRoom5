package dev.draftingroom5.genealogy

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.draftingroom5.MainActivity
import dev.draftingroom5.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

internal data class AiValidationProposal(
    val headline: String,
    val reasoning: String,
    val confidence: Int,
    val sourceName: String,
    val sourceUrl: String,
    val imageUrl: String?,
    val proposedChanges: JSONObject,
    val targetPersonId: String? = null,
)

internal data class ResearchRunReport(
    val peopleChecked: Int,
    val localAuditAdded: Int,
    val proposalsAdded: Int,
    val usedGemini: Boolean,
    val error: String? = null,
    val conflictsResolved: Int = 0,
    val duplicatesVerified: Int = 0,
    val summary: String? = null,
)

internal data class DuplicateAiVerdict(
    val verdict: String, // "MERGE", "DISTINCT", or "UNCERTAIN"
    val confidence: Int,
    val headline: String,
    val reasoning: String,
    val sourceName: String,
    val sourceUrl: String,
    val profileAChanges: JSONObject? = null,
    val profileBChanges: JSONObject? = null,
)

internal data class TreeMentionedPerson(
    val id: String,
    val name: String,
    val detail: String,
)

internal data class TreeQuestionAnswer(
    val answer: String,
    val mentionedPeople: List<TreeMentionedPerson> = emptyList(),
    val error: String? = null,
)

/**
 * Gemini-powered genealogy research & validation engine.
 * Combines open public archives with Gemini Flash + live Google Search grounding to
 * validate records, download & archive source documents locally, mine them for updates
 * across the entire extended family (including newly discovered relatives & photos),
 * resolve timeline conflicts, and verify duplicates for human sign-off.
 */
internal object GenealogyAiResearchEngine {

    private const val GEMINI_MODELS_BASE = "https://generativelanguage.googleapis.com/v1beta/models"
    private val PREFERRED_MODELS = listOf(
        "gemini-3.8-flash",
        "gemini-3.5-flash-lite",
        "gemini-2.5-flash",
        "gemini-flash-latest",
        "gemini-2.5-flash-lite",
        "gemini-flash-lite-latest",
    )

    @Volatile
    private var cachedWorkingModel: String? = null

    @Volatile
    private var cachedKeyHash: Int = 0

    @Volatile
    private var searchGroundingSupported: Boolean? = null

    private val unavailableModels = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val thinkingConfigUnsupported = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val dailyStoryMutex = Mutex()

    suspend fun researchPerson(
        context: Context,
        db: GenealogyDatabase,
        personId: String,
    ): ResearchRunReport = withContext(Dispatchers.IO) {
        val detail = db.getPersonDetail(personId)
            ?: return@withContext ResearchRunReport(0, 0, 0, false, "Person not found.")
        val apiKey = GenealogyAiKeyStore(context).load()
        val findings = GenealogyExternalArchives.searchAllOpenArchives(detail.person)
        var groundingUrls = emptyList<Pair<String, String>>()
        var geminiFailureMessage: String? = null
        val evaluated = if (apiKey != null) {
            runCatching {
                val (props, citations) = evaluateWithGeminiDetailed(apiKey, buildGeminiPrompt(detail, findings))
                groundingUrls = citations
                props
            }.getOrElse { err ->
                geminiFailureMessage = err.message ?: "Gemini request failed"
                fallbackEvaluateLocally(detail.person, findings)
            }
        } else {
            fallbackEvaluateLocally(detail.person, findings)
        }.toMutableList()

        // Always catch deterministic person & marriage-place typos (e.g. '!st Baptist Church' -> '1st Baptist Church')
        val localTypos = LinkedHashMap(GenealogyGraph.auditPersonTypos(detail.person))
        detail.spouseGroups.firstOrNull { it.family.marriagePlace.isNotBlank() }?.let { sg ->
            val rawPlace = sg.family.marriagePlace
            val cleanPlace = GenealogyGraph.cleanPlaceText(rawPlace)
            if (cleanPlace != rawPlace && cleanPlace.isNotBlank()) {
                localTypos["marriagePlace"] = rawPlace to cleanPlace
            }
        }
        val alreadyProposedKeys = evaluated
            .filter { it.targetPersonId == null || it.targetPersonId == detail.person.id }
            .flatMap { p -> p.proposedChanges.keys().asSequence().toList() }
            .toSet()
        val missingTypos = localTypos.filterKeys { it !in alreadyProposedKeys }
        if (missingTypos.isNotEmpty()) {
            val changesJson = JSONObject().apply {
                missingTypos.forEach { (field, pair) -> put(field, pair.second) }
            }
            val summary = missingTypos.entries.joinToString("; ") { (field, pair) ->
                "$field: '${pair.first}' → '${pair.second}'"
            }
            val typoWord = if (missingTypos.size == 1) "typo" else "typos"
            evaluated.add(
                AiValidationProposal(
                    headline = "Fix ${missingTypos.size} $typoWord in record",
                    reasoning = summary,
                    confidence = 95,
                    sourceName = "Local Typo Audit",
                    sourceUrl = "",
                    imageUrl = null,
                    proposedChanges = changesJson,
                ),
            )
        }

        // Catch explicit sex contradictions already documented in this person's own events or notes
        if ("sex" !in alreadyProposedKeys) {
            detectSexContradictionFromProfile(detail)?.let { sexFix ->
                evaluated.add(sexFix)
            }
        }

        // Always catch weird spacing, excessive blank lines, and broken GEDCOM line-wraps in notes
        val alreadyCleanedNote = "cleanedNote" in alreadyProposedKeys || "cleanedNotes" in alreadyProposedKeys
        if (!alreadyCleanedNote && detail.notes.isNotEmpty()) {
            val noteFixes = detail.notes.mapNotNull { note ->
                val cleaned = GenealogyGraph.cleanNoteText(note.text)
                if (cleaned.isNotBlank() && cleaned != note.text) note to cleaned else null
            }
            if (noteFixes.isNotEmpty()) {
                val arr = JSONArray().apply {
                    noteFixes.forEach { (note, cleaned) ->
                        put(JSONObject().apply {
                            put("noteId", note.id)
                            put("text", cleaned)
                        })
                    }
                }
                val noteWord = if (noteFixes.size == 1) "note" else "notes"
                evaluated.add(
                    AiValidationProposal(
                        headline = "Clean up formatting in ${noteFixes.size} $noteWord",
                        reasoning = "Fixes awkward spacing, extra blank lines, and broken mid-sentence line wraps while preserving all note details.",
                        confidence = 94,
                        sourceName = "Record Cleanup",
                        sourceUrl = "",
                        imageUrl = null,
                        proposedChanges = JSONObject().put("cleanedNotes", arr),
                    ),
                )
            }
        }

        // Download & archive verified external resources locally, cross-check every external claim
        // against downloaded source text, and mine verified documents across the family network
        val parentDetails = detail.parents.mapNotNull { db.getPersonDetail(it.id) }
        val existingContextText = buildExistingPersonTextForVerification(detail, parentDetails)
        val trimmedEvaluated = evaluated.map { p ->
            p.copy(proposedChanges = stripRedundantNoOpChanges(p.proposedChanges, detail))
        }
        val enriched = archiveAndMineSources(
            db = db,
            apiKey = apiKey,
            centerPerson = detail.person,
            proposals = trimmedEvaluated,
            groundingCitations = groundingUrls,
            allowedUrls = findings.map { it.url },
            openArchiveFindings = findings,
            existingContextText = existingContextText,
            isUserDirected = false,
            context = context,
            emitArchiveOnlyProposalWhenEmpty = true,
        )

        val added = saveEvidenceProposals(db, detail.person, enriched, apiKey = apiKey)
        db.markResearched(detail.person.id)
        ResearchRunReport(
            peopleChecked = 1,
            localAuditAdded = 0,
            proposalsAdded = added,
            usedGemini = apiKey != null,
            error = if (added == 0 && geminiFailureMessage != null) "AI research error: $geminiFailureMessage" else null,
        )
    }

    /**
     * Detects clear sex contradictions already recorded inside a person's own notes or events
     * (for example, a profile still marked Female whose note explicitly states "Sex updated to Male (M)"
     * or whose event records "husband of ...").
     */
    internal fun detectSexContradictionFromProfile(detail: GenealogyPersonDetail): AiValidationProposal? {
        val currentSex = detail.person.sex.trim().uppercase(Locale.ROOT)
        val combinedText = buildString {
            detail.events.forEach { ev ->
                appendLine("${ev.label} ${ev.description}")
            }
            detail.notes.forEach { n ->
                appendLine(n.text)
            }
        }
        if (combinedText.isBlank()) return null

        val explicitMale = Regex("""(?i)\b(sex\s+updated\s+to\s+male|listed\s+as\s+(?:the\s+)?husband\s+of|is\s+(?:the\s+)?husband\s+of|specifies\s+\w+\s+as\s+(?:the\s+)?husband)\b""")
            .containsMatchIn(combinedText)
        val explicitFemale = Regex("""(?i)\b(sex\s+updated\s+to\s+female|listed\s+as\s+(?:the\s+)?wife\s+of|is\s+(?:the\s+)?wife\s+of|specifies\s+\w+\s+as\s+(?:the\s+)?wife)\b""")
            .containsMatchIn(combinedText)

        val targetSex = when {
            explicitMale && !explicitFemale && currentSex != "M" -> "M"
            explicitFemale && !explicitMale && currentSex != "F" -> "F"
            else -> return null
        }
        val label = if (targetSex == "M") "Male" else "Female"
        val changes = JSONObject().put("sex", targetSex)
        val staleSexLogIds = detail.notes
            .filter { Regex("""(?i)^\s*sex\s+updated\s+to\s+(male|female)\b""").containsMatchIn(it.text) }
            .map { it.id }
            .filter { it > 0L }
        if (staleSexLogIds.isNotEmpty()) {
            changes.put("deletedNoteIds", JSONArray().apply { staleSexLogIds.forEach { put(it) } })
        }
        return AiValidationProposal(
            headline = "Correct sex to $label",
            reasoning = "Recorded events/notes explicitly identify ${detail.person.fullName} as $label, while the profile sex field is still set to ${if (currentSex == "F") "Female" else if (currentSex == "M") "Male" else "Unknown"}.",
            confidence = 95,
            sourceName = "Record Cleanup",
            sourceUrl = "",
            imageUrl = null,
            proposedChanges = changes,
        )
    }

    private val NON_MUTATION_KEYS = setOf(
        "resolutions",
        "connectionWarnings",
        "verificationLevel",
        "verifiedQuote",
        "strippedUnverifiedCount",
        "resolvedSourceUrl",
        "sourceArchivePath",
        "sourceTitle",
        "sourceMimeType",
        "sourceExcerpt",
        "sourceCaptureBlockedReason",
        "additionalSources",
        "additionalImages",
        "primaryImageAllowAutoAvatar",
        "linkedPersonIds",
        "mediaTitle",
    )

    private fun hasActionableMutation(changes: JSONObject): Boolean {
        val keys = changes.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k !in NON_MUTATION_KEYS) return true
        }
        return false
    }

    private fun buildExistingPersonTextForVerification(
        detail: GenealogyPersonDetail,
        relatedDetails: List<GenealogyPersonDetail> = emptyList(),
    ): String = buildString {
        fun appendDetail(d: GenealogyPersonDetail) {
            val p = d.person
            appendLine("${p.fullName} ${p.aka} ${p.birthDate} ${p.birthPlace} ${p.deathDate} ${p.deathPlace} ${p.burialDate} ${p.burialPlace}")
            d.events.forEach { ev ->
                appendLine("${ev.label} ${ev.dateRaw} ${ev.place} ${ev.description} ${ev.attribution}")
            }
            d.notes.forEach { n ->
                appendLine(n.text)
            }
            d.spouseGroups.forEach { sg ->
                appendLine("${sg.family.marriageDate} ${sg.family.marriagePlace} ${sg.spouse?.fullName.orEmpty()}")
            }
        }
        appendDetail(detail)
        relatedDetails.forEach(::appendDetail)
    }

    /**
     * Runs deterministic cross-family forensic checks across the subject AND their parents' full records
     * (marriages, spouses, siblings, notes) so AI never overlooks obvious data-entry errors like a
     * parent's marriage date accidentally copied into their birth field.
     */
    internal fun buildForensicConflictClues(
        detail: GenealogyPersonDetail,
        parentDetails: List<GenealogyPersonDetail>,
    ): List<String> {
        val clues = mutableListOf<String>()
        val child = detail.person
        val childBirthYear = child.birthYear ?: parseGedcomDate(child.birthDate).year
        val childDeathYear = child.deathYear ?: parseGedcomDate(child.deathDate).year

        if (childBirthYear != null && childDeathYear != null && childDeathYear < childBirthYear) {
            val diff = childBirthYear - childDeathYear
            if (diff in 95..105) {
                clues.add("POSSIBLE CENTURY TYPO on ${child.fullName}: birth ($childBirthYear) and death ($childDeathYear) are ~$diff years apart — check whether death year was mistyped by 100 years.")
            } else if (childDeathYear < 1000) {
                clues.add("TRUNCATED DEATH YEAR on ${child.fullName}: '${child.deathDate}' appears missing a digit.")
            }
        }

        for (pDetail in parentDetails) {
            val parent = pDetail.person
            val role = when (parent.sex) {
                "M" -> "Father"
                "F" -> "Mother"
                else -> "Parent"
            }
            val pBirthYear = parent.birthYear ?: parseGedcomDate(parent.birthDate).year
            val pDeathYear = parent.deathYear ?: parseGedcomDate(parent.deathDate).year

            // Check 1: Parent's birth date matches their OWN marriage date (classic GEDCOM data-entry copy/paste error!)
            val matchingMarriage = pDetail.spouseGroups.firstOrNull { sg ->
                val mDate = sg.family.marriageDate.trim()
                mDate.isNotBlank() && (
                    mDate.equals(parent.birthDate.trim(), ignoreCase = true) ||
                        (pBirthYear != null && parseGedcomDate(mDate).year == pBirthYear)
                    )
            }
            if (matchingMarriage != null) {
                val spouseName = matchingMarriage.spouse?.fullName?.takeIf { it.isNotBlank() } ?: "their spouse"
                val samePlace = matchingMarriage.family.marriagePlace.isNotBlank() &&
                    matchingMarriage.family.marriagePlace.equals(parent.birthPlace, ignoreCase = true)
                val placeNote = if (samePlace) " AND identical place ('${parent.birthPlace}')" else ""
                clues.add(
                    "HIGH-LIKELIHOOD DATA-ENTRY COPY ERROR: $role ${parent.fullName} (${parent.id}) has Birth Date '${parent.birthDate}'$placeNote which is IDENTICAL to their own Marriage Date '${matchingMarriage.family.marriageDate}' to $spouseName! This strongly indicates ${parent.fullName}'s marriage date was mistakenly typed into their birth field — NOT that ${parent.fullName} is the wrong parent. Investigate ${parent.fullName}'s true birth year or propose a relatedPersonFixes entry clearing ${parent.fullName}'s copied birth date rather than unlinking them.",
                )
            } else if (childBirthYear != null && pBirthYear != null && childBirthYear == pBirthYear) {
                clues.add(
                    "SAME-YEAR BIRTH COLLISION: $role ${parent.fullName} (${parent.id}) has the exact same birth year ($pBirthYear) as child ${child.fullName}. Check whether the child's birth year or parent's marriage year was copied into ${parent.fullName}'s birth field before ever considering unlinking.",
                )
            }

            // Check 2: Parent's death year looks like a century typo relative to child birth
            if (childBirthYear != null && pDeathYear != null && childBirthYear > pDeathYear + 1) {
                val gap = childBirthYear - pDeathYear
                if (gap in 95..105) {
                    clues.add("POSSIBLE CENTURY TYPO on $role ${parent.fullName} (${parent.id}): death year $pDeathYear vs child birth $childBirthYear (~100-year offset). Check historical records before unlinking.")
                }
            }

            // Check 3: Note shared places/sources/spouses that corroborate the parent link
            val sharedNote = detail.notes.any { cn ->
                pDetail.notes.any { pn -> cn.text.trim().length >= 20 && cn.text.trim().equals(pn.text.trim(), ignoreCase = true) }
            }
            val sharedPlace = child.birthPlace.isNotBlank() && pDetail.spouseGroups.any { sg ->
                sg.family.marriagePlace.contains(child.birthPlace.substringBefore(',').trim(), ignoreCase = true)
            }
            if (sharedNote || sharedPlace) {
                clues.add(
                    "CORROBORATING FAMILY LINK: $role ${parent.fullName} (${parent.id}) shares matching source notes and/or parish/location context with ${child.fullName}, which supports keeping the parent link and fixing the erroneous date instead of unlinking unless primary records affirmatively prove a different parent.",
                )
            }
        }
        return clues
    }

    /**
     * Removes redundant no-op fields that merely echo the person's existing unchanged vital fields,
     * and strips duplicate Birth/Death/Burial/Marriage entries inside `events` that add no new detail.
     */
    internal fun stripRedundantNoOpChanges(
        changes: JSONObject,
        detail: GenealogyPersonDetail,
    ): JSONObject {
        val cleaned = JSONObject(changes.toString())
        val p = detail.person
        val existingMarriage = detail.spouseGroups.firstOrNull()?.family
        fun norm(s: String): String = s.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

        fun dropIfUnchanged(key: String, existingVal: String) {
            val proposed = cleaned.optString(key).trim()
            if (proposed.isNotBlank() && norm(proposed) == norm(existingVal)) {
                cleaned.remove(key)
            }
        }
        dropIfUnchanged("givenName", p.givenName)
        dropIfUnchanged("surname", p.surname)
        dropIfUnchanged("aka", p.aka)
        val rawSex = cleaned.optString("sex").trim()
        if (rawSex.isNotBlank()) {
            val normSex = GenealogyExternalArchives.normalizeSexCode(rawSex)
            if (normSex == null || normSex.equals(p.sex.trim(), ignoreCase = true)) {
                cleaned.remove("sex")
            } else {
                cleaned.put("sex", normSex)
            }
        }
        dropIfUnchanged("birthDate", p.birthDate)
        dropIfUnchanged("birthPlace", p.birthPlace)
        dropIfUnchanged("deathDate", p.deathDate)
        dropIfUnchanged("deathPlace", p.deathPlace)
        dropIfUnchanged("burialDate", p.burialDate)
        dropIfUnchanged("burialPlace", p.burialPlace)
        if (existingMarriage != null) {
            dropIfUnchanged("marriageDate", existingMarriage.marriageDate)
            dropIfUnchanged("marriagePlace", existingMarriage.marriagePlace)
        }

        // Remove redundant BIRT/DEAT/BURI/MARR events that only echo existing vital/marriage facts without new details
        cleaned.optJSONArray("events")?.let { arr ->
            val kept = JSONArray()
            for (i in 0 until arr.length()) {
                val ev = arr.optJSONObject(i) ?: continue
                val labelLower = ev.optString("label").trim().lowercase(Locale.ROOT)
                val tagUpper = ev.optString("tag").trim().uppercase(Locale.ROOT)
                val evDate = norm(ev.optString("dateRaw"))
                val evPlace = norm(ev.optString("place"))
                val evDesc = ev.optString("description").trim()
                val isVitalEcho = when {
                    tagUpper == "BIRT" || labelLower == "birth" ->
                        evDesc.isBlank() && (evDate.isBlank() || evDate == norm(p.birthDate)) && (evPlace.isBlank() || evPlace == norm(p.birthPlace))
                    tagUpper == "DEAT" || labelLower == "death" ->
                        evDesc.isBlank() && (evDate.isBlank() || evDate == norm(p.deathDate)) && (evPlace.isBlank() || evPlace == norm(p.deathPlace))
                    tagUpper == "BURI" || labelLower == "burial" ->
                        evDesc.isBlank() && (evDate.isBlank() || evDate == norm(p.burialDate)) && (evPlace.isBlank() || evPlace == norm(p.burialPlace))
                    tagUpper == "MARR" || labelLower == "marriage" ->
                        existingMarriage != null &&
                            (evDate.isBlank() || evDate == norm(existingMarriage.marriageDate)) &&
                            (evPlace.isBlank() || evPlace == norm(existingMarriage.marriagePlace)) &&
                            (evDesc.isBlank() || detail.spouseGroups.any { sg ->
                                val spName = sg.spouse?.fullName.orEmpty()
                                spName.isNotBlank() && evDesc.equals("Married $spName", ignoreCase = true)
                            })
                    else -> false
                }
                if (!isVitalEcho) kept.put(ev)
            }
            if (kept.length() > 0) cleaned.put("events", kept) else cleaned.remove("events")
        }
        return cleaned
    }

    /**
     * Investigates a local timeline or parent conflict deeply using full multi-person family context
     * (subject + all recorded parents, marriages, spouses, notes), open archive searches on BOTH
     * the subject and conflicting parents, forensic diagnostics, and Gemini Flash with Google Search.
     */
    suspend fun investigateConflict(
        context: Context,
        db: GenealogyDatabase,
        proposal: GenealogyProposal,
        userDirection: String = "",
    ): ResearchRunReport = withContext(Dispatchers.IO) {
        val detail = db.getPersonDetail(proposal.personId)
            ?: return@withContext ResearchRunReport(0, 0, 0, false, "Person not found.")
        val apiKey = GenealogyAiKeyStore(context).load()
            ?: return@withContext ResearchRunReport(
                peopleChecked = 0,
                localAuditAdded = 0,
                proposalsAdded = 0,
                usedGemini = false,
                error = "Add your Gemini API key in Genealogy → Settings to investigate conflicts with AI.",
            )

        val cleanDirection = userDirection.trim()
        val parentDetails = detail.parents.mapNotNull { db.getPersonDetail(it.id) }
        val forensicClues = buildForensicConflictClues(detail, parentDetails)

        // Search open public archives for BOTH the subject AND their parents (so father/mother records are checked too!)
        val subjectFindings = GenealogyExternalArchives.searchAllOpenArchives(detail.person)
        val parentFindings = parentDetails.take(2).flatMap { pd ->
            GenealogyExternalArchives.searchAllOpenArchives(pd.person).take(3)
        }
        val findings = (subjectFindings + parentFindings).distinctBy { it.url.lowercase(Locale.ROOT) }.take(12)

        val prompt = buildConflictInvestigationPrompt(
            detail = detail,
            conflict = proposal,
            findings = findings,
            userDirection = cleanDirection,
            parentDetails = parentDetails,
            forensicClues = forensicClues,
        )
        val result = runCatching { evaluateWithGeminiDetailed(apiKey, prompt) }
        if (result.isFailure) {
            val msg = result.exceptionOrNull()?.message ?: "Gemini request failed."
            return@withContext ResearchRunReport(1, 0, 0, true, error = "AI investigation failed: $msg")
        }

        val (proposals, citations) = result.getOrDefault(emptyList<AiValidationProposal>() to emptyList())
        val cleanedProposals = proposals.map { p ->
            p.copy(proposedChanges = stripRedundantNoOpChanges(p.proposedChanges, detail))
        }
        val actionable = cleanedProposals.filter { it.confidence >= 65 && hasActionableMutation(it.proposedChanges) }
        val existingContextText = buildExistingPersonTextForVerification(detail, parentDetails)
        val enriched = archiveAndMineSources(
            db = db,
            apiKey = apiKey,
            centerPerson = detail.person,
            proposals = actionable,
            groundingCitations = citations,
            allowedUrls = findings.map { it.url } + listOf(proposal.sourceUrl).filter { it.startsWith("http") },
            openArchiveFindings = findings,
            existingContextText = existingContextText,
            isUserDirected = cleanDirection.isNotBlank(),
            context = context,
        )
        val added = saveEvidenceProposals(db, detail.person, enriched, apiKey = apiKey)
        db.markResearched(detail.person.id)

        if (added > 0) {
            db.markProposalResolved(proposal.id)
            val msg = if (cleanDirection.isNotBlank()) {
                "AI created a directed fix for ${detail.person.fullName} — review & approve above."
            } else {
                "AI investigated ${detail.person.fullName} and family records — review & approve the fix above."
            }
            ResearchRunReport(
                peopleChecked = 1 + parentDetails.size,
                localAuditAdded = 0,
                proposalsAdded = added,
                usedGemini = true,
                conflictsResolved = 1,
                summary = msg,
            )
        } else {
            val first = proposals.firstOrNull()
            val note = first?.reasoning?.takeIf { it.isNotBlank() }
                ?: "AI searched live web records and open archives but could not confirm a definitive replacement date yet."
            val url = first?.sourceUrl.orEmpty()
            val src = first?.sourceName?.takeIf { it.isNotBlank() } ?: "Gemini Checked"
            val resolutionsArr = first?.proposedChanges?.optJSONArray("resolutions")
            val updatedChangesJson = if (resolutionsArr != null && resolutionsArr.length() > 0) {
                JSONObject().put("resolutions", resolutionsArr).toString()
            } else {
                proposal.proposedChangesJson
            }
            val baseReasoning = proposal.reasoning.substringBefore("\n\nAI check:").trim()
            db.updateProposalAnalysis(
                proposalId = proposal.id,
                headline = proposal.headline,
                reasoning = "$baseReasoning\n\nAI check: $note",
                confidence = proposal.confidence,
                sourceName = if (src == "Gemini Research") "Gemini Checked" else "$src · Checked",
                sourceUrl = url.ifBlank { proposal.sourceUrl },
                proposedChangesJson = updatedChangesJson,
            )
            ResearchRunReport(
                peopleChecked = 1,
                localAuditAdded = 0,
                proposalsAdded = 0,
                usedGemini = true,
                summary = "AI checked ${detail.person.fullName} — tap Resolve on the card to apply a fix.",
            )
        }
    }

    /**
     * Uses Gemini 2.5 Flash + Google Search grounding to compare two suspected duplicate profiles
     * (parents, spouses, children, dates, places, notes) and attach a clear verdict with supporting facts.
     */
    suspend fun investigateDuplicate(
        context: Context,
        db: GenealogyDatabase,
        proposal: GenealogyProposal,
        userDirection: String = "",
    ): ResearchRunReport = withContext(Dispatchers.IO) {
        val secondaryId = proposal.secondaryPersonId
            ?: return@withContext ResearchRunReport(0, 0, 0, false, "Missing secondary profile.")
        val detailA = db.getPersonDetail(proposal.personId)
            ?: return@withContext ResearchRunReport(0, 0, 0, false, "Primary profile not found.")
        val detailB = db.getPersonDetail(secondaryId)
            ?: return@withContext ResearchRunReport(0, 0, 0, false, "Secondary profile not found.")
        val apiKey = GenealogyAiKeyStore(context).load()
            ?: return@withContext ResearchRunReport(
                peopleChecked = 0,
                localAuditAdded = 0,
                proposalsAdded = 0,
                usedGemini = false,
                error = "Add your Gemini API key in Genealogy → Settings to verify duplicates with AI.",
            )

        val cleanDirection = userDirection.trim()
        val findings = GenealogyExternalArchives.searchAllOpenArchives(detailA.person)
        val prompt = buildDuplicateVerificationPrompt(
            detailA = detailA,
            detailB = detailB,
            findings = findings,
            currentProposal = if (cleanDirection.isNotBlank()) proposal else null,
            userDirection = cleanDirection,
        )
        val verdict = runCatching { evaluateDuplicateWithGeminiDetailed(apiKey, prompt) }
        if (verdict.isFailure) {
            val msg = verdict.exceptionOrNull()?.message ?: "Gemini request failed."
            return@withContext ResearchRunReport(1, 0, 0, true, error = "AI duplicate check failed: $msg")
        }
        val (vNullable, dupCitations) = verdict.getOrDefault(null to emptyList())
        val v = vNullable
            ?: return@withContext ResearchRunReport(1, 0, 0, true, error = "AI returned no duplicate verdict.")

        val headline = when (v.verdict.uppercase()) {
            "MERGE" -> v.headline.ifBlank { "AI verified same person — safe to merge" }
            "DISTINCT" -> v.headline.ifBlank { "AI found distinct people — keep separate" }
            else -> v.headline.ifBlank { "AI check inconclusive — review details" }
        }
        val existingObj = runCatching { JSONObject(proposal.proposedChangesJson) }.getOrNull()
        val verifiedDupUrls = LinkedHashSet<String>().apply {
            findings.mapTo(this) { it.url }
            if (proposal.sourceUrl.startsWith("http")) add(proposal.sourceUrl)
            dupCitations.forEach { (_, u) -> if (u.startsWith("http")) add(u) }
        }
        val dupFamilySurnames = setOf(detailA.person.surname, detailB.person.surname)
            .map { it.trim() }.filter { it.isNotBlank() }.toSet()

        var resolvedUrl = existingObj?.optString("resolvedSourceUrl").orEmpty().ifBlank { proposal.sourceUrl }
        var sourceTitle = v.sourceName.ifBlank { existingObj?.optString("sourceTitle").orEmpty().ifBlank { "Gemini Verified" } }
        var archivePath = existingObj?.optString("sourceArchivePath").orEmpty()
        var sourceMime = existingObj?.optString("sourceMimeType").orEmpty().ifBlank { "text/plain" }
        var sourceExcerpt = existingObj?.optString("sourceExcerpt").orEmpty().ifBlank { v.reasoning }
        var captureBlockedReason = existingObj?.optString("sourceCaptureBlockedReason").orEmpty()
        var verificationLevel = if (cleanDirection.isNotBlank()) "USER_DIRECTED" else "INTERNAL_CLEANUP"
        var verifiedQuote = ""
        val downloadedDupTexts = mutableListOf<String>()
        val dupArchivedList = mutableListOf<GenealogyExternalArchives.ArchivedWebResource>()
        val dupSeenUrls = HashSet<String>()
        val dupTargets = buildList {
            if (v.sourceUrl.startsWith("http") && !GenealogyExternalArchives.isBareHomepageUrl(v.sourceUrl)) {
                val isBacked = GenealogyExternalArchives.isUrlBackedByVerifiedSources(v.sourceUrl, verifiedDupUrls)
                if (isBacked || dupCitations.isNotEmpty()) add(v.sourceUrl to sourceTitle)
            }
            dupCitations.forEach { (t, u) ->
                if (u.startsWith("http") && !GenealogyExternalArchives.isBareHomepageUrl(u)) add(u to t)
            }
        }.distinctBy { it.first }.take(6)

        for ((idx, pair) in dupTargets.withIndex()) {
            val (fetchTarget, hintTitle) = pair
            val archived = withTimeoutOrNull(16_000L) {
                GenealogyExternalArchives.downloadAndArchiveResource(
                    resourceUrl = fetchTarget,
                    destDir = db.stagedSourcesDir,
                    fileStem = GenealogyExternalArchives.buildSourceFileStem(
                        personId = detailA.person.id,
                        sourceName = hintTitle.ifBlank { sourceTitle },
                        url = fetchTarget,
                        suffix = "dup_$idx",
                    ),
                    context = context,
                )
            } ?: continue
            if (GenealogyExternalArchives.isBareHomepageUrl(archived.finalUrl) ||
                GenealogyExternalArchives.isUnresolvedProxyUrl(archived.finalUrl) ||
                archived.captureBlockedReason?.startsWith("Page not found", ignoreCase = true) == true
            ) {
                archived.localFile?.let { runCatching { it.delete() } }
                continue
            }
            val matchesEither = GenealogyExternalArchives.doesArchivedResourceMatchPerson(archived, detailA.person, dupFamilySurnames) ||
                GenealogyExternalArchives.doesArchivedResourceMatchPerson(archived, detailB.person, dupFamilySurnames)
            val isGroundedOrLive = GenealogyExternalArchives.isUrlBackedByVerifiedSources(fetchTarget, verifiedDupUrls) ||
                GenealogyExternalArchives.isUrlBackedByVerifiedSources(archived.finalUrl, verifiedDupUrls) ||
                (archived.localFile != null && archived.captureBlockedReason == null)
            if (matchesEither && isGroundedOrLive && dupSeenUrls.add(archived.finalUrl)) {
                dupArchivedList.add(archived)
                if (archived.localFile != null && archived.captureBlockedReason == null && archived.extractedText.isNotBlank()) {
                    downloadedDupTexts.add(archived.extractedText)
                }
            } else {
                archived.localFile?.let { runCatching { it.delete() } }
            }
        }

        val primaryDup = dupArchivedList.firstOrNull { it.localFile != null && it.captureBlockedReason == null }
            ?: dupArchivedList.firstOrNull()
        if (primaryDup != null) {
            resolvedUrl = primaryDup.finalUrl
            sourceTitle = if (v.sourceName.isNotBlank() && !GenealogyExternalArchives.isGenericSiteTitle(v.sourceName)) {
                v.sourceName
            } else {
                GenealogyExternalArchives.deriveFriendlySourceTitle(primaryDup.title, primaryDup.finalUrl)
            }
            if (primaryDup.localFile != null && primaryDup.captureBlockedReason == null) {
                archivePath = primaryDup.localFile.absolutePath
                sourceMime = primaryDup.mimeType
                captureBlockedReason = ""
                if (primaryDup.extractedText.isNotBlank()) sourceExcerpt = primaryDup.extractedText.take(900)
                if (cleanDirection.isBlank()) verificationLevel = "VERIFIED_SOURCE"
            } else {
                captureBlockedReason = primaryDup.captureBlockedReason.orEmpty()
                val refFile = GenealogyExternalArchives.writeFallbackSourceArchive(
                    title = sourceTitle,
                    originalUrl = primaryDup.finalUrl,
                    summaryText = v.reasoning,
                    destDir = db.stagedSourcesDir,
                    fileStem = GenealogyExternalArchives.buildSourceFileStem(detailA.person.id, sourceTitle, primaryDup.finalUrl, "dupref"),
                    captureStatus = if (captureBlockedReason.isNotBlank()) {
                        "Verified web reference ($captureBlockedReason — open original URL in browser to verify)"
                    } else {
                        "Verified web reference — open original URL in browser to verify"
                    },
                )
                archivePath = refFile.absolutePath
                sourceMime = "text/html"
            }
        } else if (resolvedUrl == v.sourceUrl || GenealogyExternalArchives.isBareHomepageUrl(resolvedUrl) || GenealogyExternalArchives.isUnresolvedProxyUrl(resolvedUrl)) {
            resolvedUrl = ""
            archivePath = ""
        }

        val dupAdditionalSources = JSONArray().apply {
            dupArchivedList.filter { it.finalUrl != resolvedUrl }.forEachIndexed { idx, extra ->
                val extraTitle = GenealogyExternalArchives.deriveFriendlySourceTitle(extra.title, extra.finalUrl)
                val extraFile = extra.localFile?.takeIf { it.isFile && extra.captureBlockedReason == null }
                    ?: GenealogyExternalArchives.writeFallbackSourceArchive(
                        title = extraTitle,
                        originalUrl = extra.finalUrl,
                        summaryText = v.reasoning,
                        destDir = db.stagedSourcesDir,
                        fileStem = GenealogyExternalArchives.buildSourceFileStem(detailA.person.id, extraTitle, extra.finalUrl, "dupadd_$idx"),
                        captureStatus = extra.captureBlockedReason?.takeIf { it.isNotBlank() }?.let {
                            "Verified web reference ($it — open original URL in browser to verify)"
                        } ?: "Verified web reference — open original URL in browser to verify",
                    )
                put(
                    JSONObject().apply {
                        put("url", extra.finalUrl)
                        put("title", extraTitle)
                        put("archivePath", extraFile.absolutePath)
                        put("mimeType", if (extra.localFile != null && extra.captureBlockedReason == null) extra.mimeType else "text/html")
                        if (extra.extractedText.isNotBlank()) put("excerpt", extra.extractedText.take(900))
                        if (!extra.captureBlockedReason.isNullOrBlank()) put("captureBlockedReason", extra.captureBlockedReason)
                    },
                )
            }
        }

        val combinedDupVerifyText = buildString {
            appendLine(buildExistingPersonTextForVerification(detailA))
            appendLine(buildExistingPersonTextForVerification(detailB))
            downloadedDupTexts.forEach { appendLine(it) }
        }
        val verifiedPatchA = v.profileAChanges?.takeIf { it.length() > 0 }?.let { raw ->
            if (cleanDirection.isNotBlank()) raw
            else {
                val res = GenealogyExternalArchives.verifyProposalClaimsAgainstSourceText(
                    changes = raw,
                    sourceText = combinedDupVerifyText,
                    sourceTitle = sourceTitle,
                    subjectGivenName = detailA.person.givenName,
                )
                if (res.verifiedQuote.isNotBlank() && verifiedQuote.isBlank()) verifiedQuote = res.verifiedQuote
                res.cleanedChanges.takeIf { it.length() > 0 }
            }
        }
        val verifiedPatchB = v.profileBChanges?.takeIf { it.length() > 0 }?.let { raw ->
            if (cleanDirection.isNotBlank()) raw
            else {
                val res = GenealogyExternalArchives.verifyProposalClaimsAgainstSourceText(
                    changes = raw,
                    sourceText = combinedDupVerifyText,
                    sourceTitle = sourceTitle,
                    subjectGivenName = detailB.person.givenName,
                )
                if (res.verifiedQuote.isNotBlank() && verifiedQuote.isBlank()) verifiedQuote = res.verifiedQuote
                res.cleanedChanges.takeIf { it.length() > 0 }
            }
        }
        val changesJson = JSONObject().apply {
            put("verdict", v.verdict.uppercase())
            put("verificationLevel", verificationLevel)
            if (verifiedQuote.isNotBlank()) put("verifiedQuote", verifiedQuote)
            verifiedPatchA?.let { put("profileAChanges", it) }
            verifiedPatchB?.let { put("profileBChanges", it) }
            if (resolvedUrl.isNotBlank()) put("resolvedSourceUrl", resolvedUrl)
            if (archivePath.isNotBlank()) put("sourceArchivePath", archivePath)
            if (sourceTitle.isNotBlank()) put("sourceTitle", sourceTitle)
            if (sourceMime.isNotBlank()) put("sourceMimeType", sourceMime)
            if (sourceExcerpt.isNotBlank()) put("sourceExcerpt", sourceExcerpt)
            if (captureBlockedReason.isNotBlank()) put("sourceCaptureBlockedReason", captureBlockedReason)
            if (dupAdditionalSources.length() > 0) put("additionalSources", dupAdditionalSources)
        }
        db.updateProposalAnalysis(
            proposalId = proposal.id,
            headline = headline,
            reasoning = v.reasoning,
            confidence = v.confidence.coerceIn(20, 99),
            sourceName = sourceTitle,
            sourceUrl = resolvedUrl,
            proposedChangesJson = changesJson.toString(),
        )
        val hasCleanup = (verifiedPatchA?.length() ?: 0) > 0 || (verifiedPatchB?.length() ?: 0) > 0
        val summarySuffix = if (v.verdict.equals("DISTINCT", ignoreCase = true) && hasCleanup) " — cleanup fixes ready." else "."
        val prefix = if (cleanDirection.isNotBlank()) "Updated proposal for" else "AI verdict for"
        ResearchRunReport(
            peopleChecked = 2,
            localAuditAdded = 0,
            proposalsAdded = 0,
            usedGemini = true,
            duplicatesVerified = 1,
            summary = "$prefix ${detailA.person.fullName}: ${v.verdict.lowercase().replaceFirstChar { it.uppercase() }} (${v.confidence}%)$summarySuffix",
        )
    }

    /**
     * Revises an existing review proposal (Evidence, Conflict, or Duplicate) using the user's explicit
     * natural-language direction so they can tweak what AI proposed before approving.
     */
    suspend fun reviseProposalWithDirection(
        context: Context,
        db: GenealogyDatabase,
        proposal: GenealogyProposal,
        userDirection: String,
    ): ResearchRunReport = withContext(Dispatchers.IO) {
        val cleanDirection = userDirection.trim()
        if (cleanDirection.isBlank()) {
            return@withContext ResearchRunReport(0, 0, 0, false, error = "Enter a direction for AI first.")
        }
        when (proposal.kind) {
            ProposalKind.CONFLICT -> return@withContext investigateConflict(context, db, proposal, userDirection = cleanDirection)
            ProposalKind.DUPLICATE -> return@withContext investigateDuplicate(context, db, proposal, userDirection = cleanDirection)
            ProposalKind.EVIDENCE -> Unit
        }

        val detail = db.getPersonDetail(proposal.personId)
            ?: return@withContext ResearchRunReport(0, 0, 0, false, "Person not found.")
        val apiKey = GenealogyAiKeyStore(context).load()
            ?: return@withContext ResearchRunReport(
                peopleChecked = 0,
                localAuditAdded = 0,
                proposalsAdded = 0,
                usedGemini = false,
                error = "Add your Gemini API key in Genealogy → Settings to direct AI proposals.",
            )

        val parentDetails = detail.parents.mapNotNull { db.getPersonDetail(it.id) }
        val forensicClues = buildForensicConflictClues(detail, parentDetails)
        val prompt = buildProposalRevisionPrompt(
            detail = detail,
            currentProposal = proposal,
            userDirection = cleanDirection,
            parentDetails = parentDetails,
            forensicClues = forensicClues,
        )
        val result = runCatching { evaluateWithGeminiDetailed(apiKey, prompt) }
        if (result.isFailure) {
            val msg = result.exceptionOrNull()?.message ?: "Gemini request failed."
            return@withContext ResearchRunReport(1, 0, 0, true, error = "AI revision failed: $msg")
        }
        val (proposals, citations) = result.getOrDefault(emptyList<AiValidationProposal>() to emptyList())
        val revisedRaw = proposals.firstOrNull()
            ?: return@withContext ResearchRunReport(1, 0, 0, true, error = "AI did not return a revised proposal. Try rephrasing your direction.")
        val revised = revisedRaw.copy(proposedChanges = stripRedundantNoOpChanges(revisedRaw.proposedChanges, detail))

        val enrichedList = archiveAndMineSources(
            db = db,
            apiKey = apiKey,
            centerPerson = detail.person,
            proposals = listOf(revised),
            groundingCitations = citations,
            allowedUrls = listOf(proposal.sourceUrl).filter { it.startsWith("http") },
            existingContextText = buildExistingPersonTextForVerification(detail, parentDetails),
            isUserDirected = true,
            context = context,
        )
        val updatedProposal = enrichedList.firstOrNull() ?: revised
        val existingObj = runCatching { JSONObject(proposal.proposedChangesJson) }.getOrNull()
        val mergedChanges = JSONObject(updatedProposal.proposedChanges.toString()).apply {
            // Preserve previously downloaded offline source metadata if the revision didn't replace it.
            listOf(
                "resolvedSourceUrl",
                "sourceArchivePath",
                "sourceTitle",
                "sourceMimeType",
                "sourceExcerpt",
                "additionalImages",
                "linkedPersonIds",
            ).forEach { key ->
                if (!has(key) && existingObj != null && existingObj.has(key)) {
                    put(key, existingObj.get(key))
                }
            }
            val mergedExtra = mergeAdditionalSourcesArrays(
                primaryUrl = optString("resolvedSourceUrl").ifBlank { updatedProposal.sourceUrl.ifBlank { proposal.sourceUrl } },
                arrays = listOf(optJSONArray("additionalSources"), existingObj?.optJSONArray("additionalSources")),
            )
            if (mergedExtra.length() > 0) put("additionalSources", mergedExtra)
        }
        val finalSourceName = updatedProposal.sourceName.takeIf { it.isNotBlank() && it != "Gemini Research" }
            ?: proposal.sourceName.ifBlank { "Gemini Research" }
        val finalSourceUrl = updatedProposal.sourceUrl.ifBlank { proposal.sourceUrl }

        db.updateProposalAnalysis(
            proposalId = proposal.id,
            headline = updatedProposal.headline.ifBlank { proposal.headline },
            reasoning = updatedProposal.reasoning.ifBlank { proposal.reasoning },
            confidence = updatedProposal.confidence.coerceIn(50, 99),
            sourceName = finalSourceName,
            sourceUrl = finalSourceUrl,
            proposedChangesJson = mergedChanges.toString(),
        )
        ResearchRunReport(
            peopleChecked = 1,
            localAuditAdded = 0,
            proposalsAdded = 0,
            usedGemini = true,
            summary = "Updated proposal for ${detail.person.fullName} with your direction — review & approve.",
        )
    }

    suspend fun runBatch(
        context: Context,
        maxPeople: Int = 5,
        onProgress: ((String) -> Unit)? = null,
    ): ResearchRunReport = withContext(Dispatchers.IO) {
        val db = GenealogyDatabase.get(context)
        if (db.stats().personCount == 0) return@withContext ResearchRunReport(0, 0, 0, false)
        onProgress?.invoke("Scanning tree for conflicts & typos…")
        val localAdded = runCatching { db.runLocalAudit(maxProposalsToAdd = 25) }.getOrDefault(0)
        val hasKey = GenealogyAiKeyStore(context).hasKey()

        var peopleChecked = 0
        var proposalsAdded = 0
        var conflictsResolved = 0
        var duplicatesVerified = 0
        var usedGemini = false

        // 1. Prioritize investigating unexamined timeline conflicts with AI + live search
        if (hasKey) {
            val pendingConflicts = db.getPendingProposals(kind = ProposalKind.CONFLICT, limit = 15)
                .filter { it.sourceName == "Local Tree Audit" }
                .take(2)
            for ((idx, conflict) in pendingConflicts.withIndex()) {
                coroutineContext.ensureActive()
                onProgress?.invoke("Investigating conflict ${idx + 1}/${pendingConflicts.size}: ${conflict.personName}…")
                val r = runCatching { investigateConflict(context, db, conflict) }.getOrNull()
                if (r != null) {
                    peopleChecked += r.peopleChecked
                    proposalsAdded += r.proposalsAdded
                    conflictsResolved += r.conflictsResolved
                    usedGemini = usedGemini || r.usedGemini
                }
            }

            // 2. Verify unexamined duplicate pairs with AI + supporting facts
            val pendingDups = db.getPendingProposals(kind = ProposalKind.DUPLICATE, limit = 10)
                .filter { it.sourceName == "Local Tree Audit" }
                .take(2)
            for ((idx, dup) in pendingDups.withIndex()) {
                coroutineContext.ensureActive()
                onProgress?.invoke("Verifying duplicate ${idx + 1}/${pendingDups.size}: ${dup.personName}…")
                val r = runCatching { investigateDuplicate(context, db, dup) }.getOrNull()
                if (r != null) {
                    peopleChecked += r.peopleChecked
                    duplicatesVerified += r.duplicatesVerified
                    usedGemini = usedGemini || r.usedGemini
                }
            }
        }

        // 3. Research next priority ancestors for missing records, photos, and typos
        val ancestorBudget = (maxPeople - conflictsResolved).coerceAtLeast(2)
        val targets = db.nextResearchTargets(limit = ancestorBudget)
        for ((idx, person) in targets.withIndex()) {
            coroutineContext.ensureActive()
            onProgress?.invoke("Researching ancestor ${idx + 1}/${targets.size}: ${person.fullName}…")
            val report = runCatching { researchPerson(context, db, person.id) }.getOrNull()
            if (report != null) {
                peopleChecked += report.peopleChecked
                proposalsAdded += report.proposalsAdded
                usedGemini = usedGemini || report.usedGemini
            }
        }
        db.setMeta("last_agent_run_at", System.currentTimeMillis().toString())
        ResearchRunReport(
            peopleChecked = peopleChecked,
            localAuditAdded = localAdded,
            proposalsAdded = proposalsAdded,
            usedGemini = usedGemini,
            conflictsResolved = conflictsResolved,
            duplicatesVerified = duplicatesVerified,
        )
    }

    /**
     * Sequentially investigates every unchecked active conflict and/or duplicate in the Review queue
     * so the user can fix all pending issues in one tap without clicking one at a time.
     */
    suspend fun investigateAllActiveIssues(
        context: Context,
        db: GenealogyDatabase,
        kindFilter: ProposalKind? = null,
        onItemStarted: ((String) -> Unit)? = null,
        onItemFinished: (() -> Unit)? = null,
        onProgress: ((String) -> Unit)? = null,
    ): ResearchRunReport = withContext(Dispatchers.IO) {
        if (!GenealogyAiKeyStore(context).hasKey()) {
            return@withContext ResearchRunReport(
                peopleChecked = 0,
                localAuditAdded = 0,
                proposalsAdded = 0,
                usedGemini = false,
                error = "Add your Gemini API key in Genealogy → Settings to fix active issues with AI.",
            )
        }
        val queue = buildList {
            if (kindFilter == null || kindFilter == ProposalKind.CONFLICT) {
                addAll(
                    db.getPendingProposals(kind = ProposalKind.CONFLICT, limit = 200)
                        .filter { it.sourceName == "Local Tree Audit" },
                )
            }
            if (kindFilter == null || kindFilter == ProposalKind.DUPLICATE) {
                addAll(
                    db.getPendingProposals(kind = ProposalKind.DUPLICATE, limit = 200)
                        .filter { it.sourceName == "Local Tree Audit" },
                )
            }
        }
        if (queue.isEmpty()) {
            return@withContext ResearchRunReport(
                peopleChecked = 0,
                localAuditAdded = 0,
                proposalsAdded = 0,
                usedGemini = false,
                summary = "All active issues have already been checked by AI.",
            )
        }

        var checked = 0
        var proposalsAdded = 0
        var conflictsResolved = 0
        var duplicatesVerified = 0
        var failed = 0

        for ((idx, item) in queue.withIndex()) {
            coroutineContext.ensureActive()
            val verb = if (item.kind == ProposalKind.DUPLICATE) "Verifying" else "Fixing"
            onItemStarted?.invoke(item.id)
            onProgress?.invoke("$verb ${idx + 1}/${queue.size}: ${item.personName}…")
            val report = runCatching {
                when (item.kind) {
                    ProposalKind.CONFLICT -> investigateConflict(context, db, item)
                    ProposalKind.DUPLICATE -> investigateDuplicate(context, db, item)
                    ProposalKind.EVIDENCE -> ResearchRunReport(0, 0, 0, false)
                }
            }.getOrElse { err ->
                if (err is CancellationException) throw err
                ResearchRunReport(1, 0, 0, true, error = formatAiNetworkError(err))
            }
            if (report.error != null) {
                failed++
            } else {
                checked++
                proposalsAdded += report.proposalsAdded
                conflictsResolved += report.conflictsResolved
                duplicatesVerified += report.duplicatesVerified
            }
            onItemFinished?.invoke()
        }

        val summaryParts = buildList {
            val issueWord = if (checked == 1) "issue" else "issues"
            add("Checked $checked $issueWord")
            if (conflictsResolved > 0) {
                val cWord = if (conflictsResolved == 1) "conflict" else "conflicts"
                add("$conflictsResolved $cWord ready to apply")
            }
            if (duplicatesVerified > 0) {
                val dWord = if (duplicatesVerified == 1) "duplicate" else "duplicates"
                add("$duplicatesVerified $dWord verified")
            }
            if (failed > 0) {
                add("$failed skipped after error")
            }
        }
        ResearchRunReport(
            peopleChecked = checked,
            localAuditAdded = 0,
            proposalsAdded = proposalsAdded,
            usedGemini = true,
            conflictsResolved = conflictsResolved,
            duplicatesVerified = duplicatesVerified,
            summary = summaryParts.joinToString(" · "),
        )
    }

    internal data class ImageVettingVerdict(
        val relevant: Boolean,
        val category: String,
        val isPrimaryPortrait: Boolean,
        val caption: String,
    )

    internal fun parseImageVettingResponse(responseText: String): ImageVettingVerdict? {
        val root = runCatching { JSONObject(responseText) }.getOrNull() ?: return null
        val obj = extractCandidateJsonObject(root) ?: return null
        val category = obj.optString("category").trim().uppercase(Locale.ROOT).ifBlank { "OTHER" }
        val relevant = obj.optBoolean("relevant", false) && category != "IRRELEVANT"
        val isPortrait = relevant &&
            obj.optBoolean("isPrimaryPortrait", false) &&
            category in setOf("PORTRAIT", "FAMILY_PHOTO")
        val caption = obj.optString("caption").trim().take(110)
        return ImageVettingVerdict(
            relevant = relevant,
            category = category,
            isPrimaryPortrait = isPortrait,
            caption = caption,
        )
    }

    /**
     * Uses Gemini Vision on a lightweight 384px thumbnail (~20 KB) to confirm a downloaded image is
     * genuinely useful for this person (rejecting funeral-home buildings, logos, ads, and stock art)
     * and to distinguish real portraits from headstones or document scans.
     */
    private fun vetDownloadedImageWithGemini(
        apiKey: String?,
        imageFile: File,
        person: GenealogyPerson,
        sourceTitle: String,
        imageUrl: String,
    ): ImageVettingVerdict {
        val fallbackAllow = !GenealogyExternalArchives.isLikelyNonPortraitImageUrl(imageUrl)
        val fallback = ImageVettingVerdict(
            relevant = fallbackAllow,
            category = if (fallbackAllow) "OTHER" else "IRRELEVANT",
            isPrimaryPortrait = fallbackAllow,
            caption = "",
        )
        if (apiKey.isNullOrBlank() || !imageFile.isFile) return fallback

        return runCatching {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(imageFile.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return fallback
            var sample = 1
            while ((bounds.outWidth / sample) > 384 || (bounds.outHeight / sample) > 384) sample *= 2
            val decoded = android.graphics.BitmapFactory.decodeFile(
                imageFile.absolutePath,
                android.graphics.BitmapFactory.Options().apply { inSampleSize = sample },
            ) ?: return fallback
            val jpegBytes = try {
                java.io.ByteArrayOutputStream().use { out ->
                    decoded.compress(android.graphics.Bitmap.CompressFormat.JPEG, 76, out)
                    out.toByteArray()
                }
            } finally {
                decoded.recycle()
            }
            val b64 = android.util.Base64.encodeToString(jpegBytes, android.util.Base64.NO_WRAP)
            val prompt = buildString {
                appendLine("You are vetting a web image downloaded from a genealogy source (\"$sourceTitle\") for ${person.fullName} (${person.lifespanLabel}, Sex: ${person.sex}).")
                appendLine("Decide whether this image is genuinely relevant and useful for this person's genealogy archive.")
                appendLine("KEEP (relevant=true) ONLY: a portrait or family photo of a person, a gravestone/headstone/cemetery marker, a historical document/census/newspaper clipping/yearbook photo/certificate, or a meaningful historical photo directly tied to the person.")
                appendLine("REJECT (relevant=false): funeral home building exteriors, business storefronts, logos, generic floral/religious/nature stock art, banners, ads, website UI screenshots, blank/silhouette placeholders, or social share graphics.")
                appendLine("Set isPrimaryPortrait=true ONLY if this is a clear portrait photo of the person (NOT a gravestone, NOT a document scan, NOT a building, NOT a large group crowd).")
                append("Return ONLY raw JSON: {\"relevant\": true, \"category\": \"PORTRAIT\" | \"HEADSTONE\" | \"DOCUMENT\" | \"FAMILY_PHOTO\" | \"IRRELEVANT\", \"isPrimaryPortrait\": true, \"caption\": \"short 3-8 word caption\"}.")
            }
            val modelId = cachedWorkingModel ?: PREFERRED_MODELS.first()
            val genConfig = JSONObject().apply {
                put("responseMimeType", "application/json")
                put("maxOutputTokens", 180)
                if (modelId !in thinkingConfigUnsupported) {
                    put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                }
            }
            val body = JSONObject().apply {
                put(
                    "contents",
                    JSONArray().put(
                        JSONObject().put(
                            "parts",
                            JSONArray()
                                .put(JSONObject().put("text", prompt))
                                .put(
                                    JSONObject().put(
                                        "inlineData",
                                        JSONObject().put("mimeType", "image/jpeg").put("data", b64),
                                    ),
                                ),
                        ),
                    ),
                )
                put("generationConfig", genConfig)
            }
            val endpoint = "$GEMINI_MODELS_BASE/$modelId:generateContent"
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 12_000
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("x-goog-api-key", apiKey)
            }
            val rawResp = try {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode !in 200..299) return fallback
                conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
            parseImageVettingResponse(rawResp) ?: fallback
        }.getOrDefault(fallback)
    }

    private suspend fun saveEvidenceProposals(
        db: GenealogyDatabase,
        person: GenealogyPerson,
        evaluated: List<AiValidationProposal>,
        apiKey: String? = null,
    ): Int {
        var added = 0
        for ((index, proposal) in evaluated.withIndex()) {
            val target = proposal.targetPersonId?.takeIf { it.isNotBlank() }?.let { db.getPerson(it) } ?: person

            // Surface any flagged suspicious/contradicted family connections as Conflict review cards
            proposal.proposedChanges.optJSONArray("connectionWarnings")?.let { warnArr ->
                for (w in 0 until warnArr.length()) {
                    val item = warnArr.optJSONObject(w) ?: continue
                    val warnHeadline = item.optString("headline").trim().ifBlank { continue }
                    val warnReasoning = item.optString("reasoning").trim().ifBlank { continue }
                    val warnConf = item.optInt("confidence", 80).coerceIn(55, 99)
                    val relId = item.optString("relatedPersonId").trim()
                    val relName = item.optString("relatedPersonName").trim()
                    val relType = item.optString("relationship").trim().uppercase(Locale.ROOT)
                    val warnJson = JSONObject().apply {
                        if (relType == "PARENT" && relId.isNotBlank()) {
                            put(
                                "resolutions",
                                JSONArray().put(
                                    JSONObject().apply {
                                        put("label", if (relName.isNotBlank()) "Unlink parent $relName" else "Unlink conflicting parent")
                                        put("detail", warnReasoning.take(160))
                                        put("unlinkParentId", relId)
                                        if (relName.isNotBlank()) put("unlinkParentName", relName)
                                    },
                                ),
                            )
                        }
                    }
                    val warnId = "connwarn:${target.id}:${warnHeadline.hashCode()}"
                    val insertedWarn = db.insertProposalIfNew(
                        GenealogyProposal(
                            id = warnId,
                            kind = ProposalKind.CONFLICT,
                            personId = target.id,
                            personName = "${target.fullName} (${target.lifespanLabel})",
                            confidence = warnConf,
                            sourceName = proposal.sourceName.takeIf { it.isNotBlank() && it != "Record Cleanup" } ?: "AI Connection Audit",
                            sourceUrl = proposal.sourceUrl,
                            headline = warnHeadline,
                            reasoning = warnReasoning,
                            proposedChangesJson = warnJson.toString(),
                        ),
                    )
                    if (insertedWarn) added++
                }
            }

            if (proposal.confidence < 65 || !hasActionableMutation(proposal.proposedChanges)) continue
            val seenImageHashes = HashSet<String>()
            val seenImageUrls = HashSet<String>()
            data class VettedImage(
                val localPath: String,
                val url: String,
                val title: String,
                val sourceUrl: String,
                val isPrimaryPortrait: Boolean,
            )
            val vettedImages = mutableListOf<VettedImage>()
            val finalChanges = JSONObject(proposal.proposedChanges.toString())

            suspend fun downloadAndVet(
                imgUrl: String,
                titleHint: String,
                srcUrlHint: String,
                stemSuffix: String,
            ) {
                val cleanUrl = imgUrl.trim()
                if (!cleanUrl.startsWith("https://") || !seenImageUrls.add(cleanUrl.lowercase(Locale.ROOT))) return
                val file = GenealogyExternalArchives.downloadEvidenceImage(
                    imageUrl = cleanUrl,
                    destDir = db.capturedMediaDir,
                    fileStem = "${target.id.trim('@')}_${System.currentTimeMillis()}_${index}_$stemSuffix",
                ) ?: return
                val sha = runCatching { GenealogyHashUtil.sha256Hex(file.readBytes()) }.getOrDefault("")
                if (sha.isNotBlank() && !seenImageHashes.add(sha)) {
                    runCatching { file.delete() }
                    return
                }
                val verdict = vetDownloadedImageWithGemini(
                    apiKey = apiKey,
                    imageFile = file,
                    person = target,
                    sourceTitle = titleHint.ifBlank { proposal.sourceName },
                    imageUrl = cleanUrl,
                )
                if (!verdict.relevant) {
                    runCatching { file.delete() }
                    return
                }
                val finalTitle = verdict.caption.ifBlank { titleHint }.ifBlank { proposal.sourceName }
                vettedImages.add(
                    VettedImage(
                        localPath = file.absolutePath,
                        url = cleanUrl,
                        title = finalTitle,
                        sourceUrl = srcUrlHint.ifBlank { proposal.sourceUrl },
                        isPrimaryPortrait = verdict.isPrimaryPortrait,
                    ),
                )
            }

            if (!proposal.imageUrl.isNullOrBlank()) {
                downloadAndVet(
                    imgUrl = proposal.imageUrl,
                    titleHint = finalChanges.optString("mediaTitle").ifBlank { proposal.sourceName },
                    srcUrlHint = proposal.sourceUrl,
                    stemSuffix = "p",
                )
            }
            val rawAddImages = finalChanges.optJSONArray("additionalImages")
            if (rawAddImages != null && rawAddImages.length() > 0) {
                for (imgIdx in 0 until rawAddImages.length().coerceAtMost(6)) {
                    val item = rawAddImages.optJSONObject(imgIdx) ?: continue
                    val existingLocal = item.optString("localPath").trim()
                    if (existingLocal.isNotBlank() && File(existingLocal).isFile) {
                        vettedImages.add(
                            VettedImage(
                                localPath = existingLocal,
                                url = item.optString("url").trim(),
                                title = item.optString("title").trim(),
                                sourceUrl = item.optString("sourceUrl").trim(),
                                isPrimaryPortrait = item.optBoolean("allowAutoPrimary", false),
                            ),
                        )
                        continue
                    }
                    downloadAndVet(
                        imgUrl = item.optString("url").trim(),
                        titleHint = item.optString("title").trim(),
                        srcUrlHint = item.optString("sourceUrl").trim(),
                        stemSuffix = "img$imgIdx",
                    )
                }
            }

            // Prefer a verified portrait as primary capturedImagePath, keeping headstones/documents/other photos in additionalImages
            val orderedImages = vettedImages.sortedByDescending { it.isPrimaryPortrait }
            val primaryImg = orderedImages.firstOrNull()
            val localImage = primaryImg?.localPath.orEmpty()
            if (primaryImg != null) {
                finalChanges.put("primaryImageAllowAutoAvatar", primaryImg.isPrimaryPortrait)
                if (primaryImg.title.isNotBlank() && !finalChanges.has("mediaTitle")) {
                    finalChanges.put("mediaTitle", primaryImg.title)
                }
            } else {
                finalChanges.remove("primaryImageAllowAutoAvatar")
            }
            if (orderedImages.size > 1) {
                val extrasArr = JSONArray()
                orderedImages.drop(1).forEach { img ->
                    extrasArr.put(
                        JSONObject().apply {
                            put("url", img.url)
                            put("localPath", img.localPath)
                            if (img.title.isNotBlank()) put("title", img.title)
                            if (img.sourceUrl.isNotBlank()) put("sourceUrl", img.sourceUrl)
                            put("allowAutoPrimary", img.isPrimaryPortrait)
                        },
                    )
                }
                finalChanges.put("additionalImages", extrasArr)
            } else {
                finalChanges.remove("additionalImages")
            }

            val extraSig = "${proposal.sourceUrl.hashCode()}:${finalChanges.optString("sex")}:${finalChanges.optJSONArray("additionalSources")?.length() ?: 0}"
            val id = "ev:${target.id}:${proposal.sourceName.hashCode()}:${proposal.headline.hashCode()}:${extraSig.hashCode()}"
            val inserted = db.insertProposalIfNew(
                GenealogyProposal(
                    id = id,
                    kind = ProposalKind.EVIDENCE,
                    personId = target.id,
                    personName = "${target.fullName} (${target.lifespanLabel})",
                    confidence = proposal.confidence.coerceIn(50, 99),
                    sourceName = proposal.sourceName,
                    sourceUrl = proposal.sourceUrl,
                    headline = proposal.headline,
                    reasoning = proposal.reasoning,
                    proposedChangesJson = finalChanges.toString(),
                    capturedImagePath = localImage,
                ),
            )
            if (inserted) added++
        }
        return added
    }

    private fun formatRelativeSummary(rel: GenealogyPerson): String {
        val extras = buildList {
            add(rel.lifespanLabel)
            if (rel.birthPlace.isNotBlank()) add("b. ${rel.birthPlace}")
            if (rel.deathPlace.isNotBlank()) add("d. ${rel.deathPlace}")
        }.joinToString(", ")
        return "[id=${rel.id}] ${rel.fullName} ($extras)"
    }

    private fun appendPersonContext(sb: StringBuilder, label: String, detail: GenealogyPersonDetail) {
        val p = detail.person
        sb.appendLine("$label:")
        sb.appendLine("- Name: ${p.fullName} (Given: ${p.givenName}, Surname: ${p.surname}, AKA: ${p.aka.ifBlank { "none" }}, Sex: ${p.sex})")
        sb.appendLine("- Birth: ${p.birthDate.ifBlank { "unknown" }} | Place: ${p.birthPlace.ifBlank { "unknown" }}")
        sb.appendLine("- Death: ${p.deathDate.ifBlank { "unknown" }} | Place: ${p.deathPlace.ifBlank { "unknown" }}")
        sb.appendLine("- Burial: ${p.burialDate.ifBlank { "unknown" }} | ${p.burialPlace.ifBlank { "unknown" }}")
        if (detail.parents.isNotEmpty()) {
            sb.appendLine("- Parents: ${detail.parents.joinToString("; ") { formatRelativeSummary(it) }}")
        } else {
            sb.appendLine("- Parents: (none recorded)")
        }
        if (detail.spouseGroups.isNotEmpty()) {
            val spousesText = detail.spouseGroups.joinToString("; ") { g ->
                val sp = g.spouse?.let { formatRelativeSummary(it) } ?: "Unknown spouse"
                val marr = listOf(g.family.marriageDate, g.family.marriagePlace).filter { it.isNotBlank() }.joinToString(", ")
                val marrPart = if (marr.isNotBlank()) " [m. $marr]" else ""
                val kids = if (g.children.isNotEmpty()) " -> children: ${g.children.take(6).joinToString(", ") { formatRelativeSummary(it) }}" else ""
                "$sp$marrPart$kids"
            }
            sb.appendLine("- Spouses & children: $spousesText")
        }
        if (detail.siblings.isNotEmpty()) {
            sb.appendLine("- Siblings: ${detail.siblings.take(6).joinToString("; ") { formatRelativeSummary(it) }}")
        }
        if (detail.sources.isNotEmpty()) {
            sb.appendLine("- Archived linked sources (${detail.sources.size}):")
            detail.sources.take(10).forEach { src ->
                val urlPart = if (src.url.isNotBlank()) " (${src.url})" else ""
                sb.appendLine("  * ${src.title}$urlPart")
            }
        } else {
            sb.appendLine("- Archived linked sources: (NONE — use Google Search to find and cite verified primary source URLs so offline copies can be archived!)")
        }
        val unarchivedCitations = buildList {
            detail.events.forEach { ev -> if (ev.attribution.isNotBlank() && ev.sourceId.isBlank()) add(ev.attribution.trim()) }
            detail.notes.forEach { n -> if (n.attribution.isNotBlank() && n.sourceId.isBlank()) add(n.attribution.trim()) }
        }.distinct()
        if (unarchivedCitations.isNotEmpty()) {
            sb.appendLine("- Unarchived inline citations needing live web URLs & offline copies: ${unarchivedCitations.joinToString("; ")}")
        }
        if (detail.events.isNotEmpty()) {
            sb.appendLine("- Recorded events:")
            detail.events.take(18).forEach { ev ->
                val idTag = if (ev.id > 0L) "[Event id=${ev.id}]" else if (!ev.familyId.isNullOrBlank()) "[Marriage]" else "[Event]"
                val parts = listOf(
                    ev.dateRaw.takeIf { it.isNotBlank() },
                    ev.place.takeIf { it.isNotBlank() },
                    ev.description.takeIf { it.isNotBlank() }?.take(220),
                    ev.attribution.takeIf { it.isNotBlank() }?.let { "Source: $it" },
                ).filterNotNull().joinToString(" | ")
                sb.appendLine("  $idTag ${ev.label} (${ev.tag}): ${parts.ifBlank { "no details" }}")
            }
        }
        if (detail.notes.isNotEmpty()) {
            sb.appendLine("- Notes:")
            var remaining = 3600
            detail.notes.forEach { n ->
                if (remaining <= 0) return@forEach
                val slice = n.text.take(remaining)
                val attrTag = if (n.attribution.isNotBlank()) " attribution=\"${n.attribution}\"" else ""
                sb.appendLine("  [Note id=${n.id}$attrTag]")
                sb.appendLine(slice)
                remaining -= slice.length
            }
        }
    }

    internal fun buildGeminiPrompt(detail: GenealogyPersonDetail, findings: List<ArchiveFinding>): String {
        val sb = StringBuilder()
        sb.appendLine("You are a rigorous forensic genealogist validating records, family tree connections, timelines, and typos for a family tree.")
        sb.appendLine("Use Google Search to check public genealogical records (Find A Grave, FamilySearch, WikiTree, US Census, SSDI, obituaries, newspapers) for this person, and cross-check parents/spouses/locations to avoid namesakes.")
        sb.appendLine("NEVER invent facts. Do FOUR things so this person's record and tree connections are verified, clean, and discretely documented:")
        sb.appendLine("1) Propose verified missing or corrected facts, discrete life events, and images backed by concrete supporting evidence and source URLs.")
        sb.appendLine("2) Log discrete life events and move event-specific details out of general notes into those events: whenever existing notes OR verified records describe specific dated/located life events (Census, Residence, Occupation, Military Service, Education, Baptism, Christening, Marriage, Immigration, Emigration, Naturalization, Burial, Probate, Will, Land/Homestead, Church/Community role, or details about Birth/Death), create structured entries in \"events\" (or enrich an existing [Event id=...] via \"eventUpdates\") with the relevant note details moved into each event's \"description\" (and optional \"attribution\" if the note cites a source). Then update \"cleanedNotes\" so general notes keep ONLY non-event biographical context without duplicating moved event facts, or put a note's ID in \"deletedNoteIds\" if 100% of that note's facts were moved into discrete events/vital fields. NEVER discard any factual detail — every fact removed from a note MUST be preserved inside an event description or vital field.")
        sb.appendLine("3) Audit ALL existing fields — name, birth/death/burial, recorded events (including marriage dates & places like '!st Baptist Church' -> '1st Baptist Church'), and remaining notes — for clear typos, Shift-key glitches, OCR errors, stray characters (e.g. '2010l', 'Cemetary'), awkward spacing, repeated spaces, excessive blank lines, or broken mid-sentence hard-wrapped newlines from old GEDCOM exports.")
        sb.appendLine("4) VALIDATE EVERY RECORDED FAMILY CONNECTION (parents, spouses, children, and siblings listed with [id=...] above): verify against census households, birth/marriage/death records, obituaries, Find A Grave, and biological/geographic plausibility that the recorded parents, spouses, and children actually belong to this person and were not attached to a namesake, grandparent, or wrong generation. If records prove a connection is wrong or a verified parent/spouse/child is missing, include structured entries in \"connectionFixes\" (for example, UNLINK_PARENT using the exact [id=...] and/or ADD_FATHER, ADD_MOTHER, ADD_SPOUSE, ADD_CHILD). If records strongly contradict a recorded family connection (or make it biologically/historically implausible) even when the true relative is not yet confirmed, report it in \"connectionWarnings\" so the user is alerted in Review.")
        sb.appendLine()
        appendPersonContext(sb, "TARGET PERSON", detail)
        sb.appendLine()
        sb.appendLine("OPEN ARCHIVE FINDINGS:")
        if (findings.isEmpty()) {
            sb.appendLine("(None from local archive APIs; use Google Search and the person's existing context/events/notes.)")
        } else {
            findings.forEachIndexed { idx, f ->
                sb.appendLine("${idx + 1}. [${f.sourceName}] ${f.title}")
                sb.appendLine("   Snippet: ${f.snippet}")
                sb.appendLine("   URL: ${f.url}")
                if (!f.imageUrl.isNullOrBlank()) sb.appendLine("   ImageURL: ${f.imageUrl}")
            }
        }
        sb.appendLine()
        sb.appendLine("Return ONLY raw valid JSON (no markdown prose): {\"proposals\": [{\"headline\": \"short title\", \"reasoning\": \"2-3 sentences citing specific supporting facts, verified or corrected family connections, events structured, or exact typo/formatting fixed\", \"confidence\": 85, \"sourceName\": \"specific record title e.g. Find A Grave Memorial #123456 or FamilySearch Profile 9V4F-NZZ (never just a bare domain)\", \"sourceUrl\": \"primary verified https url\", \"additionalSources\": [{\"title\": \"specific record title e.g. Excelsior Springs High School Yearbook 1978\", \"url\": \"https://...\", \"excerpt\": \"1-2 sentence summary of facts from this supporting record\"}], \"sourceExcerpt\": \"optional 1-4 sentences transcribing the key names, dates, places, relationships, and record details read from the cited source\", \"imageUrl\": \"optional https url\", \"givenName\": \"\", \"surname\": \"\", \"aka\": \"\", \"sex\": \"M or F ONLY when verified evidence proves the recorded sex is wrong\", \"birthDate\": \"\", \"clearBirthDate\": false, \"birthPlace\": \"\", \"deathDate\": \"\", \"clearDeathDate\": false, \"deathPlace\": \"\", \"burialDate\": \"\", \"burialPlace\": \"\", \"marriageDate\": \"\", \"marriagePlace\": \"\", \"mediaTitle\": \"\", \"events\": [{\"label\": \"Census\", \"tag\": \"CENS\", \"dateRaw\": \"1920\", \"place\": \"Tell City, Perry County, Indiana\", \"description\": \"Clean event-specific details moved from notes or record.\", \"attribution\": \"optional source cited in note\"}], \"eventUpdates\": [{\"eventId\": 42, \"label\": \"\", \"dateRaw\": \"\", \"place\": \"\", \"description\": \"Details moved into this existing event.\"}], \"connectionFixes\": [{\"action\": \"UNLINK_PARENT\" | \"UNLINK_SPOUSE\" | \"UNLINK_CHILD\" | \"ADD_FATHER\" | \"ADD_MOTHER\" | \"ADD_SPOUSE\" | \"ADD_CHILD\", \"relatedPersonId\": \"@I123@\", \"relatedPersonName\": \"John Cooksey\", \"givenName\": \"\", \"surname\": \"\", \"sex\": \"M\" | \"F\" | \"U\", \"birthDate\": \"\", \"birthPlace\": \"\", \"deathDate\": \"\", \"deathPlace\": \"\", \"marriageDate\": \"\", \"marriagePlace\": \"\", \"reason\": \"why this connection fix is verified\"}], \"connectionWarnings\": [{\"headline\": \"Recorded father John Cooksey (d. 1809) contradicts 1880 Census\", \"reasoning\": \"2 sentences citing why this link appears incorrect\", \"relatedPersonId\": \"@I123@\", \"relatedPersonName\": \"John Cooksey\", \"relationship\": \"PARENT\" | \"SPOUSE\" | \"CHILD\", \"confidence\": 85}], \"cleanedNote\": \"\", \"cleanedNotes\": [{\"noteId\": 123, \"text\": \"cleaned remaining text of that note (or empty with remove:true if 100% moved to events)\", \"remove\": false}], \"deletedNoteIds\": [124], \"note\": \"\"}]}.")
        sb.appendLine("Only populate fields that are new, structured, or corrected. If evidence proves the person's recorded sex is wrong, ALWAYS set \"sex\" to \"M\" or \"F\" directly instead of only writing it in a note. Include EVERY distinct verified record URL you consulted (obituary, school/yearbook record, Find A Grave, census, newspaper, etc.): put the strongest record in \"sourceUrl\" and ALL other consulted record URLs in \"additionalSources\" so every piece of evidence is downloaded locally and linked to the person. Prefer structured \"events\" and \"eventUpdates\" over dumping facts into general \"note\". Use GEDCOM dates (e.g. '14 JUN 1918', '1920', 'ABT 1852'). Keep paragraphs clean with single spaces and proper line breaks. Leave \"note\" EMPTY for typo/formatting/date/place/sex/event-organization fixes — only put genuine general biographical context that does not fit any discrete event in \"note\", NEVER edit logs. NEVER guess, reconstruct, or fabricate any URL, Find A Grave memorial number, or FamilySearch ID from memory — ONLY include URLs that appeared verbatim in Google Search results or OPEN ARCHIVE FINDINGS above; if you do not have an exact verified URL, leave \"sourceUrl\" empty (\"\"). For internal typo, formatting, or note-to-event cleanup without a new web source, leave \"sourceUrl\" empty and set \"sourceName\" to \"Record Cleanup\".")
        return sb.toString()
    }

    internal fun buildConflictInvestigationPrompt(
        detail: GenealogyPersonDetail,
        conflict: GenealogyProposal,
        findings: List<ArchiveFinding>,
        userDirection: String = "",
        parentDetails: List<GenealogyPersonDetail> = emptyList(),
        forensicClues: List<String> = emptyList(),
    ): String {
        val sb = StringBuilder()
        sb.appendLine("You are a thorough forensic genealogist investigating the ROOT CAUSE of a timeline or parent conflict in a family tree.")
        sb.appendLine("NEVER take lazy shortcuts like telling the user to unlink a parent just because two dates collide! Put in real detective work across BOTH the subject AND their parents/spouses/siblings:")
        sb.appendLine("STEP 1 — INSPECT ALL INVOLVED FAMILY RECORDS FOR DATA-ENTRY ERRORS FIRST:")
        sb.appendLine("  • Check whether a parent's recorded birth date was accidentally copied from their own MARRIAGE date (e.g. Father born 21 FEB 1776 AND married 21 FEB 1776!) or from their child's birth year, or has a 100-year/1-digit typo.")
        sb.appendLine("  • Check whether the parent, spouse, marriage date, parish/county, and notes actually corroborate that they ARE the real parent.")
        sb.appendLine("  • If the parent IS the real parent and their recorded date is the mistake, DO NOT unlink them! Propose a \"relatedPersonFixes\" entry targeting that parent's exact [id=...] to fix or clear their erroneous date.")
        sb.appendLine("STEP 2 — SEARCH LIVE HISTORICAL RECORDS FOR BOTH THE CHILD AND THE CONFLICTING PARENT:")
        sb.appendLine("  • Use Google Search to check parish registers, baptisms, censuses, Find A Grave, WikiTree, FamilySearch, obituaries, and county records for BOTH ${detail.person.fullName} AND each parent listed below.")
        sb.appendLine("  • Look specifically for: (a) the parent's true birth/baptism/death year, (b) the child's baptism or census listing their parents' names, and (c) whether the parent link is confirmed or genuinely contradicted.")
        sb.appendLine("STEP 3 — FIX THE ACTUAL ERRONEOUS RECORD (NEVER ECHO UNCHANGED FIELDS):")
        sb.appendLine("  • ONLY include fields that are genuinely NEW or CHANGED — NEVER repeat unchanged givenName/surname/birthDate/deathDate, and NEVER duplicate existing Birth/Death/Burial/Marriage vitals as redundant entries inside \"events\".")
        sb.appendLine("  • To fix a parent's wrong or copy-pasted date (keeping them linked!), populate \"relatedPersonFixes\": [{\"personId\": \"@I...@\", \"personName\": \"...\", \"relationship\": \"Father\", \"birthDate\": \"\", \"clearBirthDate\": true, \"clearBirthPlace\": false, \"deathDate\": \"\", \"clearDeathDate\": false, \"reason\": \"...\"}].")
        sb.appendLine("STEP 4 — UNLINKING A PARENT IS STRICTLY A LAST RESORT:")
        sb.appendLine("  • NEVER propose UNLINK_PARENT solely because of a date discrepancy without checking whether the parent's or child's date is simply wrong.")
        sb.appendLine("  • ONLY propose UNLINK_PARENT when concrete historical evidence (e.g., baptism/census/will/obituary naming different parents, or completely incompatible era/family with zero shared link) affirmatively proves the recorded person is NOT the parent — AND when proposing UNLINK_PARENT, state the exact evidence against the link AND search for who the real parent is (include ADD_FATHER/ADD_MOTHER if verified from a real record, or explicitly state what records were searched and that the true parent remains unconfirmed).")
        sb.appendLine("NEVER fabricate exact dates, URLs, Find A Grave memorial numbers, or FamilySearch IDs.")
        sb.appendLine()
        sb.appendLine("CONFLICT TO RESOLVE:")
        sb.appendLine("- Issue: ${conflict.headline}")
        sb.appendLine("- Detail: ${conflict.reasoning}")
        if (forensicClues.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("FORENSIC DIAGNOSTICS (EXAMINE CAREFULLY):")
            forensicClues.forEach { clue -> sb.appendLine("- $clue") }
        }
        if (userDirection.isNotBlank()) {
            sb.appendLine()
            sb.appendLine("USER DIRECTION (FOLLOW THIS CAREFULLY):")
            sb.appendLine(userDirection)
            sb.appendLine("Apply the user's requested resolution or tweak directly in the proposal fields (using relatedPersonFixes, clearBirthDate/clearDeathDate, GEDCOM dates like 'ABT 1896', connectionFixes, events, etc.) with confidence >= 80 so they can approve it right away, while still honoring factual accuracy.")
        }
        sb.appendLine()
        appendPersonContext(sb, "PERSON WITH CONFLICT", detail)
        if (parentDetails.isNotEmpty()) {
            parentDetails.forEach { pd ->
                val role = when (pd.person.sex) {
                    "M" -> "RECORDED FATHER"
                    "F" -> "RECORDED MOTHER"
                    else -> "RECORDED PARENT"
                }
                sb.appendLine()
                appendPersonContext(sb, "$role [${pd.person.id}]", pd)
            }
        }
        sb.appendLine()
        sb.appendLine("OPEN ARCHIVE FINDINGS (SUBJECT & PARENTS):")
        if (findings.isEmpty()) {
            sb.appendLine("(None from direct APIs; search live public genealogy records via Google Search for BOTH the person and their recorded parents above.)")
        } else {
            findings.forEachIndexed { idx, f ->
                sb.appendLine("${idx + 1}. [${f.sourceName}] ${f.title} — ${f.snippet} (${f.url})")
            }
        }
        sb.appendLine()
        sb.appendLine("Return ONLY raw valid JSON: {\"proposals\": [{\"headline\": \"short specific fix title e.g. Clear Father Matthew Deacon's copied birth date (keep parent link)\", \"reasoning\": \"3-4 sentences explaining what you found about BOTH the subject and parent records, what historical sources were checked, why the parent link is valid or invalid, and the exact fix\", \"confidence\": 88, \"sourceName\": \"specific record title or Record Cleanup for internal data-entry fixes\", \"sourceUrl\": \"https://... or empty for internal fixes\", \"additionalSources\": [{\"title\": \"\", \"url\": \"https://...\", \"excerpt\": \"\"}], \"sourceExcerpt\": \"optional 1-4 sentences transcribing key facts from the cited source\", \"imageUrl\": \"\", \"sex\": \"\", \"birthDate\": \"\", \"clearBirthDate\": false, \"birthPlace\": \"\", \"deathDate\": \"\", \"clearDeathDate\": false, \"deathPlace\": \"\", \"burialDate\": \"\", \"burialPlace\": \"\", \"relatedPersonFixes\": [{\"personId\": \"@I106408@\", \"personName\": \"Matthew Deacon\", \"relationship\": \"Father\", \"birthDate\": \"\", \"clearBirthDate\": true, \"birthPlace\": \"\", \"clearBirthPlace\": false, \"deathDate\": \"\", \"clearDeathDate\": false, \"deathPlace\": \"\", \"reason\": \"Birth date 21 FEB 1776 duplicates his marriage date to Elizabeth Maynard; clear erroneous birth date while keeping parent link.\"}], \"events\": [], \"eventUpdates\": [], \"connectionFixes\": [{\"action\": \"UNLINK_PARENT\" | \"UNLINK_SPOUSE\" | \"UNLINK_CHILD\" | \"ADD_FATHER\" | \"ADD_MOTHER\" | \"ADD_SPOUSE\" | \"ADD_CHILD\", \"relatedPersonId\": \"@I123@\", \"relatedPersonName\": \"\", \"givenName\": \"\", \"surname\": \"\", \"sex\": \"\", \"birthDate\": \"\", \"birthPlace\": \"\", \"deathDate\": \"\", \"deathPlace\": \"\", \"reason\": \"\"}], \"cleanedNotes\": [], \"deletedNoteIds\": [], \"resolutions\": [{\"label\": \"Keep Father Matthew Deacon & clear copied birth date\", \"detail\": \"Clears his 21 FEB 1776 birth date (copied from marriage) while keeping him linked as father.\", \"targetPersonId\": \"@I106408@\", \"targetPersonName\": \"Matthew Deacon\", \"birthDate\": \"\", \"clearBirthDate\": true, \"deathDate\": \"\", \"clearDeathDate\": false, \"unlinkParentId\": \"\", \"unlinkParentName\": \"\"}], \"note\": \"\"}]}.")
        sb.appendLine("Leave \"note\" empty unless adding genuine general biographical context. NEVER repeat unchanged vital fields. If an internal copy/paste error on a parent's record is clearly proven (like birth == marriage date), emit a confident \"relatedPersonFixes\" fix with sourceName \"Record Cleanup\" and empty sourceUrl so the user can fix the parent cleanly in one tap; if external records cannot be confirmed, return confidence 40, a thorough investigative reasoning explaining what you searched and found, and ranked pragmatic choices in \"resolutions\" (prioritizing fixing dates over unlinking).")
        return sb.toString()
    }

    internal fun buildProposalRevisionPrompt(
        detail: GenealogyPersonDetail,
        currentProposal: GenealogyProposal,
        userDirection: String,
        parentDetails: List<GenealogyPersonDetail> = emptyList(),
        forensicClues: List<String> = emptyList(),
    ): String {
        val sb = StringBuilder()
        sb.appendLine("You are a forensic genealogist revising an existing AI review proposal based on the user's explicit tweak or direction.")
        sb.appendLine("Keep everything from the current proposal that the user did NOT ask to change, apply the exact adjustments they requested, and NEVER echo unchanged vital fields or duplicate existing vital dates as redundant events. Use Google Search if their direction asks to investigate further.")
        sb.appendLine()
        sb.appendLine("CURRENT PROPOSAL TO REVISE:")
        sb.appendLine("- Headline: ${currentProposal.headline}")
        sb.appendLine("- Reasoning: ${currentProposal.reasoning}")
        sb.appendLine("- Source: ${currentProposal.sourceName}${if (currentProposal.sourceUrl.isNotBlank()) " (${currentProposal.sourceUrl})" else ""}")
        sb.appendLine("- Current Proposed Changes JSON: ${currentProposal.proposedChangesJson}")
        sb.appendLine()
        sb.appendLine("USER DIRECTION / TWEAK REQUESTED:")
        sb.appendLine(userDirection)
        if (forensicClues.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("FORENSIC DIAGNOSTICS:")
            forensicClues.forEach { sb.appendLine("- $it") }
        }
        sb.appendLine()
        appendPersonContext(sb, "TARGET PERSON", detail)
        if (parentDetails.isNotEmpty()) {
            parentDetails.forEach { pd ->
                val role = if (pd.person.sex == "M") "RECORDED FATHER" else if (pd.person.sex == "F") "RECORDED MOTHER" else "RECORDED PARENT"
                sb.appendLine()
                appendPersonContext(sb, "$role [${pd.person.id}]", pd)
            }
        }
        sb.appendLine()
        sb.appendLine("Return ONLY raw valid JSON with ONE revised proposal: {\"proposals\": [{\"headline\": \"short updated title\", \"reasoning\": \"2-3 sentences summarizing the updated proposal and how the user's direction was applied\", \"confidence\": 88, \"sourceName\": \"...\", \"sourceUrl\": \"...\", \"additionalSources\": [{\"title\": \"\", \"url\": \"https://...\", \"excerpt\": \"\"}], \"imageUrl\": \"\", \"givenName\": \"\", \"surname\": \"\", \"aka\": \"\", \"sex\": \"\", \"birthDate\": \"\", \"clearBirthDate\": false, \"birthPlace\": \"\", \"deathDate\": \"\", \"clearDeathDate\": false, \"deathPlace\": \"\", \"burialDate\": \"\", \"burialPlace\": \"\", \"marriageDate\": \"\", \"marriagePlace\": \"\", \"mediaTitle\": \"\", \"relatedPersonFixes\": [{\"personId\": \"\", \"personName\": \"\", \"relationship\": \"\", \"birthDate\": \"\", \"clearBirthDate\": false, \"birthPlace\": \"\", \"clearBirthPlace\": false, \"deathDate\": \"\", \"clearDeathDate\": false, \"deathPlace\": \"\", \"reason\": \"\"}], \"events\": [{\"label\": \"\", \"tag\": \"\", \"dateRaw\": \"\", \"place\": \"\", \"description\": \"\", \"attribution\": \"\"}], \"eventUpdates\": [{\"eventId\": 42, \"label\": \"\", \"dateRaw\": \"\", \"place\": \"\", \"description\": \"\"}], \"connectionFixes\": [{\"action\": \"UNLINK_PARENT\" | \"UNLINK_SPOUSE\" | \"UNLINK_CHILD\" | \"ADD_FATHER\" | \"ADD_MOTHER\" | \"ADD_SPOUSE\" | \"ADD_CHILD\", \"relatedPersonId\": \"\", \"relatedPersonName\": \"\", \"givenName\": \"\", \"surname\": \"\", \"sex\": \"\", \"birthDate\": \"\", \"birthPlace\": \"\", \"deathDate\": \"\", \"deathPlace\": \"\", \"marriageDate\": \"\", \"marriagePlace\": \"\", \"reason\": \"\"}], \"cleanedNote\": \"\", \"cleanedNotes\": [{\"noteId\": 123, \"text\": \"\", \"remove\": false}], \"deletedNoteIds\": [], \"note\": \"\"}]}.")
        sb.appendLine("Populate ONLY fields that are NEW or CHANGED (omit unchanged fields and omit anything the user asked to drop). Use GEDCOM dates (e.g. '3 FEB 1896', 'ABT 1896', 'BEF 1896'). Leave \"note\" empty unless genuine general biographical context belongs there.")
        return sb.toString()
    }

    internal fun buildDuplicateVerificationPrompt(
        detailA: GenealogyPersonDetail,
        detailB: GenealogyPersonDetail,
        findings: List<ArchiveFinding>,
        currentProposal: GenealogyProposal? = null,
        userDirection: String = "",
    ): String {
        val sb = StringBuilder()
        sb.appendLine("You are a forensic genealogist determining whether TWO profiles in a family tree represent the SAME person or TWO DISTINCT people.")
        sb.appendLine("Compare parents, spouses, children, siblings, dates, places, notes, and use Google Search to cross-check public records if helpful. Never guess.")
        if (currentProposal != null && userDirection.isNotBlank()) {
            sb.appendLine()
            sb.appendLine("CURRENT PROPOSAL TO REVISE:")
            sb.appendLine("- Headline: ${currentProposal.headline}")
            sb.appendLine("- Reasoning: ${currentProposal.reasoning}")
            sb.appendLine("- Current Proposed Changes JSON: ${currentProposal.proposedChangesJson}")
            sb.appendLine()
            sb.appendLine("USER DIRECTION / TWEAK REQUESTED:")
            sb.appendLine(userDirection)
            sb.appendLine("Honor the user's requested tweak to the verdict or to profileAChanges/profileBChanges while keeping the rest of the valid cleanup intact.")
        }
        sb.appendLine()
        appendPersonContext(sb, "PROFILE A", detailA)
        sb.appendLine()
        appendPersonContext(sb, "PROFILE B", detailB)
        if (findings.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("OPEN ARCHIVE FINDINGS:")
            findings.take(4).forEachIndexed { idx, f ->
                sb.appendLine("${idx + 1}. [${f.sourceName}] ${f.title} — ${f.snippet} (${f.url})")
            }
        }
        sb.appendLine()
        sb.appendLine("Return ONLY raw valid JSON: {\"verdict\": \"MERGE\" | \"DISTINCT\" | \"UNCERTAIN\", \"confidence\": 88, \"headline\": \"short verdict title\", \"reasoning\": \"2-3 sentences citing specific matching or contradicting facts (parents, spouses, dates, places, or records)\", \"sourceName\": \"Gemini Verified or archive name\", \"sourceUrl\": \"optional https url\", \"profileAChanges\": {\"givenName\": \"\", \"surname\": \"\", \"sex\": \"\", \"birthDate\": \"\", \"clearBirthDate\": false, \"birthPlace\": \"\", \"deathDate\": \"\", \"clearDeathDate\": false, \"deathPlace\": \"\", \"burialDate\": \"\", \"burialPlace\": \"\", \"events\": []}, \"profileBChanges\": {\"givenName\": \"\", \"surname\": \"\", \"sex\": \"\", \"birthDate\": \"\", \"clearBirthDate\": false, \"birthPlace\": \"\", \"deathDate\": \"\", \"clearDeathDate\": false, \"deathPlace\": \"\", \"burialDate\": \"\", \"burialPlace\": \"\", \"events\": []}}.")
        sb.appendLine("If they are DISTINCT people and a date or place was mistakenly conflated onto either Profile A or Profile B (for example, an aunt given her niece's birth date), populate ONLY the corrected verified fields (or clearBirthDate/clearDeathDate) inside profileAChanges and/or profileBChanges so the user can clean them up in one tap. Leave empty objects if no field corrections are verified.")
        return sb.toString()
    }

    internal class GeminiHttpException(val code: Int, message: String) : IllegalStateException(message)

    internal fun isRetryableGeminiFailure(err: Throwable): Boolean = when (err) {
        is GeminiHttpException -> err.code in setOf(408, 500, 502, 503, 504)
        is java.io.IOException -> true
        else -> false
    }

    internal fun formatAiNetworkError(err: Throwable): String {
        val raw = err.message.orEmpty()
        return when {
            err is GeminiHttpException && err.code == 401 -> "Gemini API key was rejected (HTTP 401). Check your key in Genealogy → Settings."
            err is GeminiHttpException && err.code == 403 -> "Gemini API access denied (HTTP 403). Verify billing and API key permissions."
            err is GeminiHttpException && err.code == 429 -> "Gemini rate limit reached. Wait a few seconds and try again."
            err is java.net.UnknownHostException -> "Could not reach Gemini — check your internet or VPN connection."
            err is java.net.SocketTimeoutException || raw.contains("timeout", ignoreCase = true) ->
                "Gemini took too long to respond after multiple retries. Check your connection and try again."
            err is java.io.IOException -> "Connection interrupted while talking to Gemini (${raw.ifBlank { err.javaClass.simpleName }}). Try again."
            else -> raw.ifBlank { "Gemini request failed." }
        }
    }

    private fun callGeminiModel(
        apiKey: String,
        modelId: String,
        prompt: String,
        useSearchGrounding: Boolean,
        forceFreshSocket: Boolean = false,
        remainingBudgetMs: Long = 75_000L,
        includeThinkingBudget: Boolean = true,
    ): String {
        val genConfig = JSONObject().apply {
            if (!useSearchGrounding) {
                put("responseMimeType", "application/json")
            }
            put("maxOutputTokens", 4096)
            if (includeThinkingBudget && modelId !in thinkingConfigUnsupported) {
                put("thinkingConfig", JSONObject().put("thinkingBudget", 2048))
            }
        }
        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            }))
            if (useSearchGrounding) {
                put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
            }
            put("generationConfig", genConfig)
        }
        val targetReadMs = if (useSearchGrounding) 55_000L else 30_000L
        val effectiveReadMs = minOf(targetReadMs, remainingBudgetMs).coerceIn(8_000L, targetReadMs).toInt()
        val effectiveConnectMs = minOf(15_000L, remainingBudgetMs).coerceIn(5_000L, 15_000L).toInt()
        val endpoint = "$GEMINI_MODELS_BASE/$modelId:generateContent"
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            connectTimeout = effectiveConnectMs
            readTimeout = effectiveReadMs
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("x-goog-api-key", apiKey)
            if (forceFreshSocket) setRequestProperty("Connection", "close")
        }
        return try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            if (code !in 200..299) {
                val errBody = runCatching { connection.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull().orEmpty()
                val detail = runCatching { JSONObject(errBody).optJSONObject("error")?.optString("message") }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.take(140)
                throw GeminiHttpException(code, if (detail != null) "Gemini HTTP $code: $detail" else "Gemini HTTP $code")
            }
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun callGeminiModelWithRetry(
        apiKey: String,
        modelId: String,
        prompt: String,
        useSearchGrounding: Boolean,
        maxAttempts: Int = 2,
        deadlineNs: Long = System.nanoTime() + TimeUnit.SECONDS.toNanos(75),
    ): String {
        val backoffsMs = longArrayOf(1_000L, 2_000L)
        var lastErr: Throwable? = null
        var useThinkingBudget = modelId !in thinkingConfigUnsupported
        var attempt = 0
        while (attempt < maxAttempts) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("Research canceled")
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
            if (remainingMs < 6_000L) {
                throw (lastErr ?: java.net.SocketTimeoutException("Gemini request timed out"))
            }
            try {
                return callGeminiModel(
                    apiKey = apiKey,
                    modelId = modelId,
                    prompt = prompt,
                    useSearchGrounding = useSearchGrounding,
                    forceFreshSocket = attempt > 0,
                    remainingBudgetMs = remainingMs,
                    includeThinkingBudget = useThinkingBudget,
                )
            } catch (err: Throwable) {
                // If a model does not support thinkingConfig, drop it immediately and retry once without counting against attempts
                if (err is GeminiHttpException && err.code == 400 && useThinkingBudget &&
                    err.message.orEmpty().contains("thinking", ignoreCase = true)
                ) {
                    thinkingConfigUnsupported.add(modelId)
                    useThinkingBudget = false
                    continue
                }
                lastErr = err
                // Never waste the remaining budget retrying a full SocketTimeoutException on a grounded web search call;
                // let callGeminiWithFallback switch immediately to the fast ungrounded fallback instead.
                if (useSearchGrounding && err is java.net.SocketTimeoutException) {
                    throw err
                }
                val shouldRetry = isRetryableGeminiFailure(err) ||
                    (err is GeminiHttpException && err.code == 429 && !useSearchGrounding && attempt == 0)
                val remAfterMs = TimeUnit.NANOSECONDS.toMillis(deadlineNs - System.nanoTime())
                if (!shouldRetry || attempt >= maxAttempts - 1 || remAfterMs < 10_000L) throw err
                val delayMs = backoffsMs.getOrElse(attempt) { 1_500L }
                try {
                    Thread.sleep(delayMs)
                } catch (ie: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw ie
                }
                attempt++
            }
        }
        throw (lastErr ?: IllegalStateException("Gemini request failed."))
    }

    internal fun pickBestGeminiModel(modelsListJson: String): String? {
        val root = runCatching { JSONObject(modelsListJson) }.getOrNull() ?: return null
        val arr = root.optJSONArray("models") ?: return null
        val eligible = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = obj.optString("name").removePrefix("models/").trim()
            if (!name.startsWith("gemini-")) continue
            val lower = name.lowercase()
            if (listOf("tts", "image", "live", "embedding", "aqa", "vision", "nano", "omni", "robotics", "computer-use").any { lower.contains(it) }) continue
            val methods = obj.optJSONArray("supportedGenerationMethods") ?: continue
            val supportsGenerate = (0 until methods.length()).any { methods.optString(it) == "generateContent" }
            if (supportsGenerate) eligible.add(name)
        }
        if (eligible.isEmpty()) return null
        for (pref in PREFERRED_MODELS) {
            if (pref in eligible) return pref
        }
        return eligible.firstOrNull { it.contains("flash") && !it.contains("exp") && !it.contains("preview") && !it.contains("lite") }
            ?: eligible.firstOrNull { it.contains("flash") && !it.contains("exp") && !it.contains("preview") }
            ?: eligible.firstOrNull { it.contains("flash") }
            ?: eligible.first()
    }

    private fun discoverAvailableModel(apiKey: String): String? {
        repeat(2) { attempt ->
            val json = runCatching {
                val connection = (URL(GEMINI_MODELS_BASE).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 12_000
                    requestMethod = "GET"
                    setRequestProperty("x-goog-api-key", apiKey)
                    if (attempt > 0) setRequestProperty("Connection", "close")
                }
                try {
                    if (connection.responseCode !in 200..299) null
                    else connection.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    connection.disconnect()
                }
            }.getOrNull()
            if (!json.isNullOrBlank()) return pickBestGeminiModel(json)
            if (attempt == 0) runCatching { Thread.sleep(600L) }
        }
        return null
    }

    private fun callGeminiWithFallback(
        apiKey: String,
        prompt: String,
        allowSearchGrounding: Boolean = true,
        totalBudgetMs: Long = 75_000L,
    ): String {
        val keyHash = apiKey.hashCode()
        if (cachedKeyHash != keyHash) {
            cachedKeyHash = keyHash
            cachedWorkingModel = null
            searchGroundingSupported = null
            unavailableModels.clear()
            thinkingConfigUnsupported.clear()
        }

        val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(totalBudgetMs)
        val candidates = (listOfNotNull(cachedWorkingModel) + PREFERRED_MODELS)
            .distinct()
            .filter { it !in unavailableModels }
        var lastError: Throwable? = null
        var groundedTimedOut = false
        var groundedTimedOutModel: String? = null

        fun hasBudget(customDeadlineNs: Long = deadlineNs): Boolean =
            TimeUnit.NANOSECONDS.toMillis(customDeadlineNs - System.nanoTime()) >= 8_000L

        val ungroundedGuardrail =
            "IMPORTANT: Live web search is NOT available for this request. ONLY propose internal typo/formatting fixes, note-to-event organization strictly from the existing notes provided below, pragmatic date-conflict choices, or facts explicitly listed in OPEN ARCHIVE FINDINGS below. NEVER invent, guess, or recall historical dates, places, relatives, Find A Grave memorials, FamilySearch IDs, or URLs from memory, and leave sourceUrl empty unless copying an exact URL from OPEN ARCHIVE FINDINGS.\n\n"

        fun tryModel(
            modelId: String,
            allowGrounded: Boolean,
            attempts: Int,
            customDeadlineNs: Long = deadlineNs,
        ): String? {
            if (!hasBudget(customDeadlineNs)) return null
            val useGrounding = allowGrounded && allowSearchGrounding && (searchGroundingSupported != false)
            val effectivePrompt = if (allowSearchGrounding && !useGrounding) ungroundedGuardrail + prompt else prompt
            return try {
                callGeminiModelWithRetry(
                    apiKey = apiKey,
                    modelId = modelId,
                    prompt = effectivePrompt,
                    useSearchGrounding = useGrounding,
                    maxAttempts = attempts,
                    deadlineNs = customDeadlineNs,
                ).also {
                    cachedWorkingModel = modelId
                    if (useGrounding) searchGroundingSupported = true
                }
            } catch (e: GeminiHttpException) {
                lastError = e
                when {
                    e.code == 404 -> {
                        unavailableModels.add(modelId)
                        if (cachedWorkingModel == modelId) cachedWorkingModel = null
                        null
                    }
                    useGrounding && (e.code == 429 || e.code == 400 || e.code == 403) -> {
                        if (!hasBudget(customDeadlineNs)) return null
                        try {
                            callGeminiModelWithRetry(
                                apiKey = apiKey,
                                modelId = modelId,
                                prompt = ungroundedGuardrail + prompt,
                                useSearchGrounding = false,
                                maxAttempts = 1,
                                deadlineNs = customDeadlineNs,
                            ).also {
                                cachedWorkingModel = modelId
                                searchGroundingSupported = false
                            }
                        } catch (ungroundedErr: GeminiHttpException) {
                            lastError = ungroundedErr
                            if (ungroundedErr.code == 429 || ungroundedErr.code == 404 || isRetryableGeminiFailure(ungroundedErr)) null
                            else throw ungroundedErr
                        } catch (ioErr: java.io.IOException) {
                            lastError = ioErr
                            null
                        }
                    }
                    e.code == 429 || isRetryableGeminiFailure(e) -> null // Try next model bucket
                    else -> throw e
                }
            } catch (ioErr: java.io.IOException) {
                lastError = ioErr
                if (useGrounding) {
                    groundedTimedOut = true
                    if (groundedTimedOutModel == null) groundedTimedOutModel = modelId
                }
                null // Try next fallback model (or ungrounded fallback below)
            }
        }

        for ((idx, modelId) in candidates.withIndex()) {
            if (!hasBudget()) break
            tryModel(modelId, allowGrounded = true, attempts = if (idx == 0) 2 else 1)?.let { return it }
            // Once a real (non-404) model timed out on grounded search, stop burning more time on slow grounded retries
            // and jump straight to the fast ungrounded fallback below.
            if (groundedTimedOut) break
        }

        // Dedicated 25s ungrounded fallback budget when grounded web search timed out so the user still gets a fast answer
        if (groundedTimedOut && allowSearchGrounding) {
            val fallbackModel = groundedTimedOutModel ?: cachedWorkingModel ?: candidates.firstOrNull { it !in unavailableModels }
            if (fallbackModel != null) {
                val fallbackDeadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(25)
                tryModel(fallbackModel, allowGrounded = false, attempts = 1, customDeadlineNs = fallbackDeadlineNs)?.let { return it }
            }
        }

        // All preferred models unavailable — dynamically discover an available Flash model for this key
        if (hasBudget()) {
            val discovered = runCatching { discoverAvailableModel(apiKey) }.getOrNull()
            if (discovered != null && discovered !in candidates && hasBudget()) {
                tryModel(discovered, allowGrounded = !groundedTimedOut, attempts = 1)?.let { return it }
            }
        }
        val err = lastError ?: java.net.SocketTimeoutException("Gemini request timed out")
        throw IllegalStateException(formatAiNetworkError(err), err)
    }

    /** Answers a natural-language question about the user's family tree using exact pedigree math, direct-ancestor notes, and FTS4 matches. */
    suspend fun askTreeQuestion(
        context: Context,
        db: GenealogyDatabase,
        question: String,
    ): TreeQuestionAnswer = withContext(Dispatchers.IO) {
        val trimmed = question.trim()
        if (trimmed.isBlank()) return@withContext TreeQuestionAnswer("", error = "Enter a question about your family tree.")
        val ctx = db.gatherQuestionContext(trimmed)
        if (ctx.totalPeople == 0) {
            return@withContext TreeQuestionAnswer("", error = "Import a family tree first to ask questions.")
        }

        val apiKey = GenealogyAiKeyStore(context).load()
        if (apiKey == null) {
            return@withContext buildOfflineTreeAnswer(trimmed, ctx)
        }

        val prompt = buildTreeQuestionPrompt(trimmed, ctx)
        runCatching {
            val raw = callGeminiWithFallback(apiKey, prompt, allowSearchGrounding = false)
            parseTreeQuestionResponse(raw)
                ?: TreeQuestionAnswer("", error = "Could not parse AI answer — try rephrasing your question.")
        }.getOrElse { err ->
            TreeQuestionAnswer("", error = err.message ?: "AI request failed.")
        }
    }

    internal fun buildTreeQuestionPrompt(
        question: String,
        ctx: GenealogyDatabase.TreeQuestionContext,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("You are a concise, accurate genealogy analyst answering a user's question about THEIR OWN family tree.")
        sb.appendLine("Rules:")
        sb.appendLine("1) Use ONLY the verified tree data below. Never invent ancestors, tribes, nationalities, or records.")
        sb.appendLine("2) Clearly distinguish DIRECT ANCESTORS (bloodline of Home person) from EXTENDED TREE relatives (in-laws, cousins, collateral lines).")
        sb.appendLine("3) For nationality/heritage percentage questions, report the exact pedigree-weight breakdown below, mention the % of branches still US-only or unknown, and cite key earliest immigrant ancestors.")
        sb.appendLine("4) Keep the answer short, clear, and easy to scan (short paragraphs or crisp bullet points).")
        sb.appendLine()
        sb.appendLine("USER QUESTION: $question")
        sb.appendLine()
        sb.appendLine("TREE SUMMARY:")
        sb.appendLine("- Total people: ${ctx.totalPeople} | Families: ${ctx.totalFamilies}")
        ctx.homePerson?.let { h ->
            sb.appendLine("- Home person (\"me\" / \"I\"): ${h.id} · ${h.fullName} (${h.lifespanLabel}, ${h.birthPlace.ifBlank { "place unknown" }})")
        } ?: sb.appendLine("- Home person: not set")

        ctx.origins?.let { o ->
            sb.appendLine()
            sb.appendLine("COMPUTED DIRECT-PEDIGREE ORIGIN BREAKDOWN (up to 10 generations, ${o.directAncestorCount} unique direct ancestors, deepest gen ${o.maxGenerationFound}):")
            o.originPercentages.forEach { (country, pct) ->
                sb.appendLine("- $country: ${"%.1f".format(java.util.Locale.US, pct)}%")
            }
            if (o.sampleImmigrants.isNotEmpty()) {
                sb.appendLine("Earliest recorded non-US direct ancestors:")
                o.sampleImmigrants.take(16).forEach { sb.appendLine("  * $it") }
            }
        }

        if (ctx.directMatches.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("DIRECT ANCESTOR MATCHES FOR KEYWORDS (${ctx.keywords.joinToString(", ")}):")
            ctx.directMatches.take(25).forEach { m ->
                sb.appendLine("- ${m.id} | ${m.fullName} (${m.lifespan}) | ${m.relationLabel.orEmpty()} | Places: ${m.places.ifBlank { "none" }} | Match: ${m.snippet}")
            }
        }

        if (ctx.extendedMatches.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("EXTENDED TREE MATCHES (NOT direct ancestors):")
            ctx.extendedMatches.take(15).forEach { m ->
                sb.appendLine("- ${m.id} | ${m.fullName} (${m.lifespan}) | Places: ${m.places.ifBlank { "none" }} | Match: ${m.snippet}")
            }
        }

        if (ctx.closeAncestors.isNotEmpty()) {
            sb.appendLine()
            sb.appendLine("CLOSE DIRECT LINEAGE (Gens 1-4):")
            ctx.closeAncestors.take(20).forEach { sb.appendLine("- $it") }
        }

        sb.appendLine()
        sb.appendLine("Return ONLY valid JSON: {\"answer\": \"concise, scannable plain-text answer (newlines & '-' bullets OK, no markdown tables)\", \"mentionedPeople\": [{\"id\": \"@I123@\", \"name\": \"Full Name\", \"detail\": \"short role or fact, e.g. Maternal 4th Great-Grandmother\"}]}.")
        sb.appendLine("Include up to 8 relevant people in mentionedPeople using their exact @I...@ IDs from the data above.")
        return sb.toString()
    }

    internal fun parseTreeQuestionResponse(responseText: String): TreeQuestionAnswer? {
        val root = runCatching { JSONObject(responseText) }.getOrNull() ?: return null
        val parsed = extractCandidateJsonObject(root) ?: return null
        val answer = parsed.optString("answer").trim().takeIf { it.isNotBlank() } ?: return null
        val arr = parsed.optJSONArray("mentionedPeople")
        val people = if (arr != null) {
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = obj.optString("id").trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val name = obj.optString("name").trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
                TreeMentionedPerson(id = id, name = name, detail = obj.optString("detail").trim())
            }.take(8)
        } else emptyList()
        return TreeQuestionAnswer(answer = answer, mentionedPeople = people)
    }

    private fun buildOfflineTreeAnswer(
        question: String,
        ctx: GenealogyDatabase.TreeQuestionContext,
    ): TreeQuestionAnswer {
        val sb = StringBuilder()
        val lower = question.lowercase()
        val asksHeritage = listOf("percent", "nationality", "heritage", "ethnicity", "origin", "where", "from").any { lower.contains(it) }
        if (asksHeritage && ctx.origins != null) {
            sb.appendLine("Pedigree origin breakdown (${ctx.origins.directAncestorCount} direct ancestors, up to 10 generations):")
            ctx.origins.originPercentages.take(8).forEach { (country, pct) ->
                sb.appendLine("- $country: ${"%.1f".format(java.util.Locale.US, pct)}%")
            }
        } else if (ctx.directMatches.isNotEmpty() || ctx.extendedMatches.isNotEmpty()) {
            val directWord = if (ctx.directMatches.size == 1) "match" else "matches"
            val extendedWord = if (ctx.extendedMatches.size == 1) "match" else "matches"
            sb.appendLine("Found ${ctx.directMatches.size} direct ancestor $directWord and ${ctx.extendedMatches.size} extended tree $extendedWord.")
            ctx.directMatches.take(5).forEach { m ->
                sb.appendLine("- ${m.fullName} (${m.relationLabel ?: "Direct ancestor"}): ${m.snippet}")
            }
        } else {
            sb.appendLine("No matching notes or places found in your tree for \"${ctx.keywords.joinToString(", ")}\".")
        }
        sb.append("\nAdd your Gemini API key in Genealogy → Settings for full AI answers.")
        val people = (ctx.directMatches + ctx.extendedMatches).take(6).map {
            TreeMentionedPerson(it.id, it.fullName, it.relationLabel ?: it.lifespan)
        }
        return TreeQuestionAnswer(answer = sb.toString().trim(), mentionedPeople = people)
    }

    private fun evaluateWithGemini(apiKey: String, prompt: String): List<AiValidationProposal> {
        val responseText = callGeminiWithFallback(apiKey, prompt, allowSearchGrounding = true)
        return parseGeminiValidationResponse(responseText)
    }

    private fun evaluateWithGeminiDetailed(
        apiKey: String,
        prompt: String,
    ): Pair<List<AiValidationProposal>, List<Pair<String, String>>> {
        val responseText = callGeminiWithFallback(apiKey, prompt, allowSearchGrounding = true)
        val root = runCatching { JSONObject(responseText) }.getOrNull()
        val citations = root?.let(::extractAllGroundingCitations).orEmpty()
        val proposals = parseGeminiValidationResponse(responseText)
        return proposals to citations
    }

    private fun evaluateDuplicateWithGeminiDetailed(
        apiKey: String,
        prompt: String,
    ): Pair<DuplicateAiVerdict?, List<Pair<String, String>>> {
        val responseText = callGeminiWithFallback(apiKey, prompt, allowSearchGrounding = true)
        val root = runCatching { JSONObject(responseText) }.getOrNull()
        val citations = root?.let(::extractAllGroundingCitations).orEmpty()
        return parseGeminiDuplicateResponse(responseText) to citations
    }

    private fun extractAllGroundingCitations(root: JSONObject): List<Pair<String, String>> {
        val chunks = root.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("groundingMetadata")
            ?.optJSONArray("groundingChunks")
            ?: return emptyList()
        val out = mutableListOf<Pair<String, String>>()
        val seen = HashSet<String>()
        for (i in 0 until chunks.length()) {
            val web = chunks.optJSONObject(i)?.optJSONObject("web") ?: continue
            val uri = web.optString("uri").takeIf { it.startsWith("http") } ?: continue
            if (seen.add(uri)) {
                val title = web.optString("title").ifBlank { "Web Record" }
                out.add(title to uri)
            }
        }
        return out
    }

    private fun extractGroundingCitation(root: JSONObject): Pair<String, String>? =
        extractAllGroundingCitations(root).firstOrNull()

    /**
     * Strict Zero-Hallucination Gate:
     * 1. Verifies cited URLs against Google Search grounding and open archive APIs (blocking bare homepages,
     *    unresolved proxy links, hallucinated memorial IDs / profile URLs, and wrong-person redirects).
     * 2. Downloads real readable web sources into staging (rejecting bot blocks like "Pardon Our Interruption",
     *    login walls, and JS-only shells).
     * 3. Deterministically cross-checks every proposed external date, place, event, and new relative against
     *    the ACTUAL downloaded document text (plus existing tree notes for note-to-event moves), stripping any
     *    claim not supported in the verified source and dropping proposals backed only by unreadable/unverified pages.
     * 4. Mines verified downloaded documents across the extended family network.
     */
    internal fun mergeAdditionalSourcesArrays(
        primaryUrl: String,
        arrays: List<JSONArray?>,
    ): JSONArray {
        val out = JSONArray()
        val seenUrls = HashSet<String>()
        val seenKeys = HashSet<String>()
        val cleanPrimary = primaryUrl.trim()
        if (cleanPrimary.isNotBlank()) {
            seenUrls.add(cleanPrimary.lowercase(Locale.ROOT))
            GenealogyExternalArchives.extractRecordIdentityKey(cleanPrimary)?.let { seenKeys.add(it) }
        }
        val byCanonicalUrl = LinkedHashMap<String, JSONObject>()
        for (arr in arrays) {
            if (arr == null) continue
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val url = item.optString("url").trim()
                val archivePath = item.optString("archivePath").trim()
                if (url.isBlank() && archivePath.isBlank()) continue
                if (url.isNotBlank() && (GenealogyExternalArchives.isBareHomepageUrl(url) || GenealogyExternalArchives.isUnresolvedProxyUrl(url))) {
                    continue
                }
                val normUrl = url.lowercase(Locale.ROOT)
                val idKey = if (url.isNotBlank()) GenealogyExternalArchives.extractRecordIdentityKey(url) else null
                if (normUrl.isNotBlank() && normUrl in seenUrls) continue
                if (idKey != null && idKey in seenKeys) continue
                val existing = if (normUrl.isNotBlank()) byCanonicalUrl[normUrl] else null
                if (existing == null || (existing.optString("archivePath").isBlank() && archivePath.isNotBlank())) {
                    val key = normUrl.ifBlank { "file:$archivePath" }
                    byCanonicalUrl[key] = JSONObject(item.toString())
                    if (idKey != null) seenKeys.add(idKey)
                }
            }
        }
        byCanonicalUrl.values.take(10).forEach { out.put(it) }
        return out
    }

    /**
     * Strict Zero-Hallucination & Full-Resource Archiving Gate:
     * 1. Verifies cited URLs against Google Search grounding and open archive APIs (blocking bare homepages,
     *    unresolved proxy links, hallucinated memorial IDs / profile URLs, and wrong-person redirects).
     * 2. Downloads real readable web sources into staging (with offscreen WebView JS-rendering fallback for
     *    SPA funeral home obituaries & school records; rejecting bot blocks, login walls, and 404s).
     * 3. Preserves EVERY verified, person-matched grounding & open-archive resource as an offline HTML archive
     *    (full offline copy when downloadable, or clean Reader-Mode verified reference when the host blocks
     *    automated download) and attaches all supporting resources in `additionalSources` while keeping a single
     *    primary `sourceUrl` on the proposal card.
     * 4. Deterministically cross-checks every proposed external date, place, sex, event, and new relative
     *    against the combined text of ALL live-downloaded verified sources (plus existing tree notes).
     * 5. Mines verified downloaded documents across the extended family network.
     */
    private suspend fun archiveAndMineSources(
        db: GenealogyDatabase,
        apiKey: String?,
        centerPerson: GenealogyPerson,
        proposals: List<AiValidationProposal>,
        groundingCitations: List<Pair<String, String>>,
        allowedUrls: List<String> = emptyList(),
        openArchiveFindings: List<ArchiveFinding> = emptyList(),
        existingContextText: String = "",
        isUserDirected: Boolean = false,
        context: Context? = null,
        emitArchiveOnlyProposalWhenEmpty: Boolean = false,
    ): List<AiValidationProposal> {
        if (proposals.isEmpty() && (!emitArchiveOnlyProposalWhenEmpty || (groundingCitations.isEmpty() && openArchiveFindings.isEmpty()))) {
            return emptyList()
        }

        val familyNetwork = db.getExtendedFamilyNetwork(centerPerson.id, maxMembers = 45)
        val familySurnames = familyNetwork.mapNotNull { m ->
            m.person.surname.trim().takeIf { it.length >= 2 }
        }.toSet()

        val findingsByUrl = openArchiveFindings.associateBy { it.url.trim().lowercase(Locale.ROOT) }
        val groundingTitleByUrl = LinkedHashMap<String, String>()
        val verifiedUrls = LinkedHashSet<String>().apply {
            allowedUrls.filter { it.startsWith("http") && !GenealogyExternalArchives.isBareHomepageUrl(it) }.let(::addAll)
            groundingCitations.forEach { (title, u) ->
                if (u.startsWith("http")) {
                    add(u)
                    if (title.isNotBlank()) groundingTitleByUrl.putIfAbsent(u.lowercase(Locale.ROOT), title)
                }
            }
        }

        val archivedByOriginalUrl = LinkedHashMap<String, GenealogyExternalArchives.ArchivedWebResource>()
        val archivedByIdentityKey = LinkedHashMap<String, GenealogyExternalArchives.ArchivedWebResource>()
        val verifiedResources = mutableListOf<GenealogyExternalArchives.ArchivedWebResource>()
        val seenFinalUrls = HashSet<String>()
        val groundedFinalUrls = HashSet<String>()
        var fetchIdx = 0

        suspend fun fetchAndIndex(
            rawUrl: String,
            hintName: String,
            fromGroundingOrArchive: Boolean = false,
        ): GenealogyExternalArchives.ArchivedWebResource? {
            if (GenealogyExternalArchives.isBareHomepageUrl(rawUrl)) return null
            archivedByOriginalUrl[rawUrl]?.let { existing ->
                if (fromGroundingOrArchive && !GenealogyExternalArchives.isBareHomepageUrl(existing.finalUrl) &&
                    !GenealogyExternalArchives.isUnresolvedProxyUrl(existing.finalUrl)
                ) {
                    groundedFinalUrls.add(existing.finalUrl.lowercase(Locale.ROOT))
                    verifiedUrls.add(existing.finalUrl)
                }
                return existing
            }
            val key = GenealogyExternalArchives.extractRecordIdentityKey(rawUrl)
            if (key != null) archivedByIdentityKey[key]?.let { existing ->
                if (fromGroundingOrArchive) {
                    groundedFinalUrls.add(existing.finalUrl.lowercase(Locale.ROOT))
                    verifiedUrls.add(existing.finalUrl)
                }
                return existing
            }
            coroutineContext.ensureActive()
            val idx = fetchIdx++
            val archived = withTimeoutOrNull(24_000L) {
                GenealogyExternalArchives.downloadAndArchiveResource(
                    resourceUrl = rawUrl,
                    destDir = db.stagedSourcesDir,
                    fileStem = GenealogyExternalArchives.buildSourceFileStem(
                        personId = centerPerson.id,
                        sourceName = hintName,
                        url = rawUrl,
                        suffix = "${System.currentTimeMillis() % 100000}_$idx",
                    ),
                    context = context,
                )
            } ?: return null
            archivedByOriginalUrl[rawUrl] = archived
            GenealogyExternalArchives.extractRecordIdentityKey(archived.finalUrl)?.let {
                archivedByIdentityKey.putIfAbsent(it, archived)
            }
            if (key != null) archivedByIdentityKey.putIfAbsent(key, archived)
            if (fromGroundingOrArchive &&
                !GenealogyExternalArchives.isBareHomepageUrl(archived.finalUrl) &&
                !GenealogyExternalArchives.isUnresolvedProxyUrl(archived.finalUrl)
            ) {
                groundedFinalUrls.add(archived.finalUrl.lowercase(Locale.ROOT))
                verifiedUrls.add(archived.finalUrl)
                if (hintName.isNotBlank()) {
                    groundingTitleByUrl.putIfAbsent(archived.finalUrl.lowercase(Locale.ROOT), hintName)
                }
            }
            if (seenFinalUrls.add(archived.finalUrl)) {
                verifiedResources.add(archived)
            }
            return archived
        }

        // 1. Resolve up to 8 Google Search grounding URLs first so every canonical record URL (obituaries,
        //    school yearbooks, Find A Grave, WikiTree, newspapers) is verified and archived locally.
        groundingCitations.filter { it.second.startsWith("http") }.distinctBy { it.second }.take(8).forEach { (title, rawUrl) ->
            fetchAndIndex(rawUrl, title, fromGroundingOrArchive = true)
        }

        // 2. Fetch proposal-cited primary URLs and any proposal additionalSources URLs when backed by verified sources
        val proposalUrlHints = LinkedHashMap<String, Pair<String, String>>() // url -> (title, excerpt)
        val proposalFetchTargets = mutableListOf<Pair<String, String>>()
        for (p in proposals) {
            if (p.sourceUrl.startsWith("http") &&
                !GenealogyExternalArchives.isBareHomepageUrl(p.sourceUrl) &&
                !p.sourceName.equals("Record Cleanup", ignoreCase = true) &&
                !p.sourceName.equals("Local Typo Audit", ignoreCase = true)
            ) {
                proposalFetchTargets.add(p.sourceUrl to p.sourceName)
                proposalUrlHints.putIfAbsent(p.sourceUrl.lowercase(Locale.ROOT), p.sourceName to p.proposedChanges.optString("sourceExcerpt"))
            }
            p.proposedChanges.optJSONArray("additionalSources")?.let { addArr ->
                for (i in 0 until addArr.length()) {
                    val item = addArr.optJSONObject(i) ?: continue
                    val u = item.optString("url").trim()
                    val t = item.optString("title").trim()
                    val ex = item.optString("excerpt").trim()
                    if (u.startsWith("http") && !GenealogyExternalArchives.isBareHomepageUrl(u)) {
                        proposalFetchTargets.add(u to t)
                        proposalUrlHints.putIfAbsent(u.lowercase(Locale.ROOT), t to ex)
                    }
                }
            }
        }
        proposalFetchTargets.distinctBy { it.first }.take(8).forEach { (rawUrl, name) ->
            val isBacked = GenealogyExternalArchives.isUrlBackedByVerifiedSources(rawUrl, verifiedUrls)
            if (isBacked || groundingCitations.isNotEmpty()) {
                fetchAndIndex(rawUrl, name, fromGroundingOrArchive = isBacked)
            }
        }

        // 3. Also archive top matching open-archive API findings not yet fetched
        openArchiveFindings.filter { it.url.startsWith("http") && !GenealogyExternalArchives.isBareHomepageUrl(it.url) }
            .distinctBy { it.url }
            .take(3)
            .forEach { f ->
                fetchAndIndex(f.url, "${f.sourceName}: ${f.title}", fromGroundingOrArchive = true)
            }

        fun isLiveDownloaded(res: GenealogyExternalArchives.ArchivedWebResource): Boolean =
            res.localFile != null &&
                res.localFile.isFile &&
                res.captureBlockedReason == null &&
                res.extractedText.isNotBlank() &&
                !GenealogyExternalArchives.isBareHomepageUrl(res.finalUrl) &&
                !GenealogyExternalArchives.isUnresolvedProxyUrl(res.finalUrl)

        fun isVerifiedPersonResource(res: GenealogyExternalArchives.ArchivedWebResource): Boolean {
            if (GenealogyExternalArchives.isBareHomepageUrl(res.finalUrl) ||
                GenealogyExternalArchives.isUnresolvedProxyUrl(res.finalUrl)
            ) return false
            if (res.captureBlockedReason?.startsWith("Page not found", ignoreCase = true) == true) return false
            if (!GenealogyExternalArchives.doesArchivedResourceMatchPerson(res, centerPerson, familySurnames)) return false
            val isBacked = res.finalUrl.lowercase(Locale.ROOT) in groundedFinalUrls ||
                GenealogyExternalArchives.isUrlBackedByVerifiedSources(res.originalUrl, verifiedUrls) ||
                GenealogyExternalArchives.isUrlBackedByVerifiedSources(res.finalUrl, verifiedUrls)
            return isLiveDownloaded(res) || isBacked
        }

        val allVerifiedPersonResources = verifiedResources.filter(::isVerifiedPersonResource)
        val combinedLiveDownloadedText = buildString {
            allVerifiedPersonResources.filter(::isLiveDownloaded).forEach { res ->
                appendLine("=== ${res.title} (${res.finalUrl}) ===")
                appendLine(res.extractedText)
                appendLine()
            }
        }.trim()

        val fallbackArchiveCache = HashMap<String, File>()
        fun ensureLocalArchiveForResource(
            res: GenealogyExternalArchives.ArchivedWebResource,
            preferredTitle: String,
            summaryNote: String,
            tagSuffix: String,
        ): Pair<File, String> {
            if (res.localFile != null && res.localFile.isFile && res.captureBlockedReason == null) {
                return res.localFile to res.mimeType
            }
            val cacheKey = res.finalUrl.lowercase(Locale.ROOT)
            fallbackArchiveCache[cacheKey]?.takeIf { it.isFile }?.let { return it to "text/html" }
            val hintPair = proposalUrlHints[cacheKey] ?: proposalUrlHints[res.originalUrl.lowercase(Locale.ROOT)]
            val resolvedTitle = preferredTitle.takeIf { it.isNotBlank() && !GenealogyExternalArchives.isGenericSiteTitle(it) }
                ?: hintPair?.first?.takeIf { it.isNotBlank() && !GenealogyExternalArchives.isGenericSiteTitle(it) }
                ?: groundingTitleByUrl[cacheKey]?.takeIf { it.isNotBlank() && !GenealogyExternalArchives.isGenericSiteTitle(it) }
                ?: GenealogyExternalArchives.deriveFriendlySourceTitle(res.title, res.finalUrl)
            val excerptBody = buildString {
                appendLine("Subject: ${centerPerson.fullName} (${centerPerson.id})")
                hintPair?.second?.takeIf { it.isNotBlank() }?.let {
                    appendLine()
                    appendLine("Record Excerpt:")
                    appendLine(it)
                }
                if (summaryNote.isNotBlank()) {
                    appendLine()
                    appendLine("Research Summary:")
                    appendLine(summaryNote.trim())
                }
            }.trim()
            val statusText = res.captureBlockedReason?.takeIf { it.isNotBlank() }?.let {
                "Verified web reference ($it — open original URL in browser to view full record)"
            } ?: "Verified web reference — open original URL in browser to view full record"
            val written = GenealogyExternalArchives.writeFallbackSourceArchive(
                title = resolvedTitle,
                originalUrl = res.finalUrl,
                summaryText = excerptBody.ifBlank { "Verified supporting web record for ${centerPerson.fullName}." },
                destDir = db.stagedSourcesDir,
                fileStem = GenealogyExternalArchives.buildSourceFileStem(
                    personId = centerPerson.id,
                    sourceName = resolvedTitle,
                    url = res.finalUrl,
                    suffix = tagSuffix,
                ),
                captureStatus = statusText,
            )
            fallbackArchiveCache[cacheKey] = written
            return written to "text/html"
        }

        fun resolveFriendlyTitleFor(res: GenealogyExternalArchives.ArchivedWebResource, explicitName: String = ""): String {
            val cacheKey = res.finalUrl.lowercase(Locale.ROOT)
            val hintTitle = proposalUrlHints[cacheKey]?.first ?: proposalUrlHints[res.originalUrl.lowercase(Locale.ROOT)]?.first
            val groundingTitle = groundingTitleByUrl[cacheKey]
            return listOf(explicitName, hintTitle.orEmpty(), res.title, groundingTitle.orEmpty())
                .firstOrNull { it.isNotBlank() && !GenealogyExternalArchives.isGenericSiteTitle(it) }
                ?: GenealogyExternalArchives.deriveFriendlySourceTitle(res.title, res.finalUrl)
        }

        fun buildAdditionalSourcesJson(
            primaryUrl: String,
            proposalSummary: String,
        ): JSONArray {
            val arr = JSONArray()
            val seenUrlLower = HashSet<String>()
            val seenKeys = HashSet<String>()
            if (primaryUrl.isNotBlank()) {
                seenUrlLower.add(primaryUrl.trim().lowercase(Locale.ROOT))
                GenealogyExternalArchives.extractRecordIdentityKey(primaryUrl)?.let { seenKeys.add(it) }
            }
            allVerifiedPersonResources.forEachIndexed { idx, res ->
                val urlLower = res.finalUrl.trim().lowercase(Locale.ROOT)
                val idKey = GenealogyExternalArchives.extractRecordIdentityKey(res.finalUrl)
                if (urlLower in seenUrlLower) return@forEachIndexed
                if (idKey != null && idKey in seenKeys) return@forEachIndexed
                seenUrlLower.add(urlLower)
                if (idKey != null) seenKeys.add(idKey)

                val friendlyTitle = resolveFriendlyTitleFor(res)
                val (localFile, mime) = ensureLocalArchiveForResource(
                    res = res,
                    preferredTitle = friendlyTitle,
                    summaryNote = proposalSummary,
                    tagSuffix = "add_${idx}_${System.currentTimeMillis() % 10000}",
                )
                val hintExcerpt = proposalUrlHints[urlLower]?.second.orEmpty()
                val excerpt = res.extractedText.takeIf { it.isNotBlank() }?.take(900)
                    ?: hintExcerpt.take(900)
                arr.put(
                    JSONObject().apply {
                        put("url", res.finalUrl)
                        put("title", friendlyTitle)
                        put("archivePath", localFile.absolutePath)
                        put("mimeType", mime)
                        if (excerpt.isNotBlank()) put("excerpt", excerpt)
                        if (!res.captureBlockedReason.isNullOrBlank()) put("captureBlockedReason", res.captureBlockedReason)
                    },
                )
            }
            // Also include any verified open-archive findings whose URLs didn't resolve in HTTP
            openArchiveFindings.forEachIndexed { idx, f ->
                val urlLower = f.url.trim().lowercase(Locale.ROOT)
                if (urlLower.isBlank() || GenealogyExternalArchives.isBareHomepageUrl(f.url) || urlLower in seenUrlLower) {
                    return@forEachIndexed
                }
                val idKey = GenealogyExternalArchives.extractRecordIdentityKey(f.url)
                if (idKey != null && idKey in seenKeys) return@forEachIndexed
                seenUrlLower.add(urlLower)
                if (idKey != null) seenKeys.add(idKey)

                val title = "${f.sourceName}: ${f.title}".take(120)
                val file = GenealogyExternalArchives.writeFallbackSourceArchive(
                    title = title,
                    originalUrl = f.url,
                    summaryText = buildString {
                        appendLine(f.title)
                        if (f.snippet.isNotBlank()) appendLine(f.snippet)
                        f.birthDate?.let { appendLine("Birth Date: $it") }
                        f.birthPlace?.let { appendLine("Birth Place: $it") }
                        f.deathDate?.let { appendLine("Death Date: $it") }
                        f.deathPlace?.let { appendLine("Death Place: $it") }
                    }.trim(),
                    destDir = db.stagedSourcesDir,
                    fileStem = GenealogyExternalArchives.buildSourceFileStem(centerPerson.id, title, f.url, "api_$idx"),
                    captureStatus = "Archived offline copy from ${f.sourceName} public API",
                )
                arr.put(
                    JSONObject().apply {
                        put("url", f.url)
                        put("title", title)
                        put("archivePath", file.absolutePath)
                        put("mimeType", "text/html")
                        if (f.snippet.isNotBlank()) put("excerpt", f.snippet.take(900))
                    },
                )
            }
            return arr
        }

        fun collectCandidateImages(preferredImageUrl: String?): Pair<String?, JSONArray> {
            val ordered = mutableListOf<Triple<String, String, String>>() // (imgUrl, title, sourceUrl)
            val seen = HashSet<String>()
            fun push(imgUrl: String?, title: String, srcUrl: String) {
                val u = imgUrl?.trim().orEmpty()
                if (!u.startsWith("https://")) return
                if (seen.add(u.lowercase(Locale.ROOT))) {
                    ordered.add(Triple(u, title, srcUrl))
                }
            }
            push(preferredImageUrl, centerPerson.fullName, "")
            allVerifiedPersonResources.forEach { res ->
                val resTitle = resolveFriendlyTitleFor(res)
                res.candidateImageUrls.forEach { img ->
                    push(img, resTitle, res.finalUrl)
                }
            }
            openArchiveFindings.forEach { f ->
                push(f.imageUrl, "${f.sourceName}: ${f.title}", f.url)
            }
            val primaryImg = ordered.firstOrNull()?.first
            val extras = JSONArray()
            ordered.drop(1).take(5).forEach { (u, title, srcUrl) ->
                extras.put(
                    JSONObject().apply {
                        put("url", u)
                        if (title.isNotBlank()) put("title", title.take(120))
                        if (srcUrl.isNotBlank()) put("sourceUrl", srcUrl)
                    },
                )
            }
            return primaryImg to extras
        }

        fun isPureInternalCleanupSource(p: AiValidationProposal): Boolean =
            (p.sourceName.equals("Local Typo Audit", ignoreCase = true) ||
                p.sourceName.equals("Record Cleanup", ignoreCase = true)) &&
                !p.sourceUrl.startsWith("http")

        // 4. Enforce strict claim-to-source verification on every proposal while archiving & attaching ALL verified resources
        val updatedPrimary = proposals.mapNotNull { p ->
            if (isPureInternalCleanupSource(p)) {
                val tagged = JSONObject(p.proposedChanges.toString()).apply {
                    remove("additionalSources")
                    put("verificationLevel", "INTERNAL_CLEANUP")
                }
                return@mapNotNull p.copy(sourceUrl = "", proposedChanges = tagged)
            }

            val directArchived = if (p.sourceUrl.startsWith("http")) {
                archivedByOriginalUrl[p.sourceUrl]
                    ?: GenealogyExternalArchives.extractRecordIdentityKey(p.sourceUrl)?.let { archivedByIdentityKey[it] }
            } else null
            val primaryCandidate = directArchived?.takeIf(::isVerifiedPersonResource)
                ?: allVerifiedPersonResources.firstOrNull(::isLiveDownloaded)
                ?: allVerifiedPersonResources.firstOrNull()

            // Case A: User explicitly directed this tweak via Direct AI
            if (isUserDirected) {
                val merged = JSONObject(p.proposedChanges.toString()).apply {
                    remove("additionalSources")
                    put("verificationLevel", "USER_DIRECTED")
                }
                if (primaryCandidate != null) {
                    val chosenTitle = resolveFriendlyTitleFor(primaryCandidate, p.sourceName)
                    val (localFile, mime) = ensureLocalArchiveForResource(
                        res = primaryCandidate,
                        preferredTitle = chosenTitle,
                        summaryNote = p.reasoning,
                        tagSuffix = "ud_${System.currentTimeMillis() % 10000}",
                    )
                    merged.put("resolvedSourceUrl", primaryCandidate.finalUrl)
                    merged.put("sourceTitle", chosenTitle)
                    merged.put("sourceMimeType", mime)
                    merged.put("sourceArchivePath", localFile.absolutePath)
                    if (primaryCandidate.extractedText.isNotBlank()) {
                        merged.put("sourceExcerpt", primaryCandidate.extractedText.take(900))
                    }
                    if (!primaryCandidate.captureBlockedReason.isNullOrBlank()) {
                        merged.put("sourceCaptureBlockedReason", primaryCandidate.captureBlockedReason)
                    } else {
                        merged.remove("sourceCaptureBlockedReason")
                    }
                    val extras = buildAdditionalSourcesJson(primaryCandidate.finalUrl, p.reasoning)
                    if (extras.length() > 0) merged.put("additionalSources", extras)
                    val (primaryImg, extraImgs) = collectCandidateImages(p.imageUrl)
                    if (extraImgs.length() > 0) merged.put("additionalImages", extraImgs)
                    return@mapNotNull p.copy(
                        sourceUrl = primaryCandidate.finalUrl,
                        sourceName = chosenTitle,
                        imageUrl = primaryImg ?: p.imageUrl,
                        proposedChanges = merged,
                    )
                } else {
                    directArchived?.localFile?.let { runCatching { it.delete() } }
                    merged.remove("resolvedSourceUrl")
                    merged.remove("sourceArchivePath")
                    merged.remove("sourceCaptureBlockedReason")
                    return@mapNotNull p.copy(sourceUrl = "", proposedChanges = merged)
                }
            }

            // Case B: At least one live-downloaded, readable, person-matched primary source document
            if (primaryCandidate != null && combinedLiveDownloadedText.isNotBlank()) {
                val chosenTitle = resolveFriendlyTitleFor(primaryCandidate, p.sourceName)
                val (localFile, mime) = ensureLocalArchiveForResource(
                    res = primaryCandidate,
                    preferredTitle = chosenTitle,
                    summaryNote = p.reasoning,
                    tagSuffix = "pri_${System.currentTimeMillis() % 10000}",
                )
                val combinedSourceText = buildString {
                    appendLine(combinedLiveDownloadedText)
                    if (existingContextText.isNotBlank()) appendLine(existingContextText)
                }
                val check = GenealogyExternalArchives.verifyProposalClaimsAgainstSourceText(
                    changes = p.proposedChanges,
                    sourceText = combinedSourceText,
                    sourceTitle = primaryCandidate.title,
                    subjectGivenName = centerPerson.givenName,
                )
                if (!hasActionableMutation(check.cleanedChanges)) {
                    return@mapNotNull null
                }
                val extras = buildAdditionalSourcesJson(primaryCandidate.finalUrl, p.reasoning)
                val (primaryImg, extraImgs) = collectCandidateImages(p.imageUrl)
                val mergedChanges = check.cleanedChanges.apply {
                    remove("additionalSources")
                    put("verificationLevel", "VERIFIED_SOURCE")
                    if (check.verifiedQuote.isNotBlank()) put("verifiedQuote", check.verifiedQuote)
                    if (check.strippedClaims.isNotEmpty()) put("strippedUnverifiedCount", check.strippedClaims.size)
                    put("resolvedSourceUrl", primaryCandidate.finalUrl)
                    put("sourceTitle", chosenTitle)
                    put("sourceMimeType", mime)
                    put("sourceArchivePath", localFile.absolutePath)
                    if (primaryCandidate.extractedText.isNotBlank()) {
                        put("sourceExcerpt", primaryCandidate.extractedText.take(900))
                    }
                    if (!primaryCandidate.captureBlockedReason.isNullOrBlank()) {
                        put("sourceCaptureBlockedReason", primaryCandidate.captureBlockedReason)
                    } else {
                        remove("sourceCaptureBlockedReason")
                    }
                    if (extras.length() > 0) put("additionalSources", extras)
                    if (extraImgs.length() > 0) put("additionalImages", extraImgs)
                }
                return@mapNotNull p.copy(
                    sourceUrl = primaryCandidate.finalUrl,
                    sourceName = chosenTitle,
                    imageUrl = primaryImg ?: p.imageUrl,
                    proposedChanges = mergedChanges,
                )
            }

            // Case C: Structured Open Archive API finding (WikiTree / Wikipedia / Library of Congress / Internet Archive)
            val matchedApiFinding = findingsByUrl[p.sourceUrl.trim().lowercase(Locale.ROOT)]
                ?: openArchiveFindings.firstOrNull { !GenealogyExternalArchives.isBareHomepageUrl(it.url) }
            if (matchedApiFinding != null && !GenealogyExternalArchives.isBareHomepageUrl(matchedApiFinding.url)) {
                val apiText = buildString {
                    appendLine(matchedApiFinding.title)
                    appendLine(matchedApiFinding.snippet)
                    matchedApiFinding.birthDate?.let { appendLine("Birth Date: $it") }
                    matchedApiFinding.birthPlace?.let { appendLine("Birth Place: $it") }
                    matchedApiFinding.deathDate?.let { appendLine("Death Date: $it") }
                    matchedApiFinding.deathPlace?.let { appendLine("Death Place: $it") }
                    if (existingContextText.isNotBlank()) appendLine(existingContextText)
                }
                val check = GenealogyExternalArchives.verifyProposalClaimsAgainstSourceText(
                    changes = p.proposedChanges,
                    sourceText = apiText,
                    sourceTitle = matchedApiFinding.title,
                    subjectGivenName = centerPerson.givenName,
                )
                if (hasActionableMutation(check.cleanedChanges)) {
                    val apiTitle = "${matchedApiFinding.sourceName}: ${matchedApiFinding.title}".take(100)
                    val apiFile = GenealogyExternalArchives.writeFallbackSourceArchive(
                        title = apiTitle,
                        originalUrl = matchedApiFinding.url,
                        summaryText = apiText,
                        destDir = db.stagedSourcesDir,
                        fileStem = GenealogyExternalArchives.buildSourceFileStem(centerPerson.id, apiTitle, matchedApiFinding.url, "api"),
                        captureStatus = "Archived offline copy from ${matchedApiFinding.sourceName} public API",
                    )
                    val extras = buildAdditionalSourcesJson(matchedApiFinding.url, p.reasoning)
                    val (primaryImg, extraImgs) = collectCandidateImages(p.imageUrl ?: matchedApiFinding.imageUrl)
                    val mergedChanges = check.cleanedChanges.apply {
                        remove("additionalSources")
                        put("verificationLevel", "VERIFIED_SOURCE")
                        if (matchedApiFinding.snippet.isNotBlank()) put("verifiedQuote", matchedApiFinding.snippet.take(280))
                        put("resolvedSourceUrl", matchedApiFinding.url)
                        put("sourceTitle", apiTitle)
                        put("sourceMimeType", "text/html")
                        put("sourceArchivePath", apiFile.absolutePath)
                        put("sourceExcerpt", matchedApiFinding.snippet.take(900))
                        if (extras.length() > 0) put("additionalSources", extras)
                        if (extraImgs.length() > 0) put("additionalImages", extraImgs)
                    }
                    return@mapNotNull p.copy(
                        sourceUrl = matchedApiFinding.url,
                        sourceName = apiTitle,
                        imageUrl = primaryImg ?: p.imageUrl,
                        proposedChanges = mergedChanges,
                    )
                }
            }

            // Case D: Unreadable / bot-blocked / login-gated primary page (no live downloaded text available).
            // NEVER allow AI to inject unverified external vital dates, places, events, new relatives,
            // OR lazy UNLINK_PARENT removals without a downloaded primary source proving the link.
            // Keep ONLY changes strictly supported by existing tree records/notes — WHILE still archiving &
            // linking any genuine, person-matched Google Search grounding URLs as verified web references so
            // the user never loses the obituary/school record links!
            val internalCheck = GenealogyExternalArchives.verifyProposalClaimsAgainstSourceText(
                changes = p.proposedChanges,
                sourceText = existingContextText,
                sourceTitle = centerPerson.fullName,
                subjectGivenName = centerPerson.givenName,
            )
            val scrubbed = internalCheck.cleanedChanges.apply {
                remove("additionalSources")
                remove("resolvedSourceUrl")
                remove("sourceArchivePath")
                remove("sourceTitle")
                remove("sourceMimeType")
                remove("sourceExcerpt")
                remove("sourceCaptureBlockedReason")
                // Never add OR lazily unlink relatives without a live downloaded primary source
                remove("newRelative")
                remove("connectionFixes")
            }
            val hasInternalCleanup = hasActionableMutation(scrubbed)
            val hasConflictResolutions = (scrubbed.optJSONArray("resolutions")?.length() ?: 0) > 0 ||
                (scrubbed.optJSONArray("connectionWarnings")?.length() ?: 0) > 0
            if (!hasInternalCleanup && !hasConflictResolutions) {
                return@mapNotNull null
            }

            if (primaryCandidate != null) {
                val chosenTitle = resolveFriendlyTitleFor(primaryCandidate, p.sourceName)
                val (refFile, mime) = ensureLocalArchiveForResource(
                    res = primaryCandidate,
                    preferredTitle = chosenTitle,
                    summaryNote = p.reasoning,
                    tagSuffix = "ref_${System.currentTimeMillis() % 10000}",
                )
                val extras = buildAdditionalSourcesJson(primaryCandidate.finalUrl, p.reasoning)
                val (primaryImg, extraImgs) = collectCandidateImages(p.imageUrl)
                scrubbed.put("verificationLevel", "INTERNAL_CLEANUP")
                scrubbed.put("resolvedSourceUrl", primaryCandidate.finalUrl)
                scrubbed.put("sourceTitle", chosenTitle)
                scrubbed.put("sourceMimeType", mime)
                scrubbed.put("sourceArchivePath", refFile.absolutePath)
                if (!primaryCandidate.captureBlockedReason.isNullOrBlank()) {
                    scrubbed.put("sourceCaptureBlockedReason", primaryCandidate.captureBlockedReason)
                }
                if (extras.length() > 0) scrubbed.put("additionalSources", extras)
                if (extraImgs.length() > 0) scrubbed.put("additionalImages", extraImgs)
                p.copy(
                    sourceUrl = primaryCandidate.finalUrl,
                    sourceName = chosenTitle,
                    imageUrl = primaryImg,
                    proposedChanges = scrubbed,
                )
            } else {
                directArchived?.localFile?.let { runCatching { it.delete() } }
                scrubbed.put("verificationLevel", "INTERNAL_CLEANUP")
                p.copy(
                    sourceUrl = "",
                    sourceName = if (hasInternalCleanup) "Record Cleanup" else "AI Audit",
                    imageUrl = null,
                    proposedChanges = scrubbed,
                )
            }
        }.toMutableList()

        // 5. If research found new verified person-matched documents not yet linked to this person,
        //    emit a clean source-archiving proposal whenever no proposal already carries a web source URL.
        val hasProposalWithSourceUrl = updatedPrimary.any { it.sourceUrl.startsWith("http") }
        if (emitArchiveOnlyProposalWhenEmpty && !hasProposalWithSourceUrl && allVerifiedPersonResources.isNotEmpty()) {
            val existingLinkedUrls = db.getSourcesForPerson(centerPerson.id)
                .mapNotNull { it.url.trim().lowercase(Locale.ROOT).takeIf { u -> u.isNotBlank() } }
                .toSet()
            val unlinkedResources = allVerifiedPersonResources.filter { res ->
                res.finalUrl.trim().lowercase(Locale.ROOT) !in existingLinkedUrls
            }
            val primaryNew = unlinkedResources.firstOrNull(::isLiveDownloaded) ?: unlinkedResources.firstOrNull()
            if (primaryNew != null) {
                val chosenTitle = resolveFriendlyTitleFor(primaryNew)
                val (localFile, mime) = ensureLocalArchiveForResource(
                    res = primaryNew,
                    preferredTitle = chosenTitle,
                    summaryNote = "Verified supporting source archived for ${centerPerson.fullName}.",
                    tagSuffix = "arch_${System.currentTimeMillis() % 10000}",
                )
                val extras = buildAdditionalSourcesJson(primaryNew.finalUrl, "Verified supporting sources for ${centerPerson.fullName}.")
                val (primaryImg, extraImgs) = collectCandidateImages(primaryNew.candidateImageUrls.firstOrNull())
                val totalCount = 1 + extras.length()
                val resWord = if (totalCount == 1) "source" else "sources"
                val changes = JSONObject().apply {
                    put("attachVerifiedSources", true)
                    put("verificationLevel", if (isLiveDownloaded(primaryNew)) "VERIFIED_SOURCE" else "INTERNAL_CLEANUP")
                    put("resolvedSourceUrl", primaryNew.finalUrl)
                    put("sourceTitle", chosenTitle)
                    put("sourceMimeType", mime)
                    put("sourceArchivePath", localFile.absolutePath)
                    if (primaryNew.extractedText.isNotBlank()) put("sourceExcerpt", primaryNew.extractedText.take(900))
                    if (!primaryNew.captureBlockedReason.isNullOrBlank()) {
                        put("sourceCaptureBlockedReason", primaryNew.captureBlockedReason)
                    }
                    if (extras.length() > 0) put("additionalSources", extras)
                    if (extraImgs.length() > 0) put("additionalImages", extraImgs)
                }
                updatedPrimary.add(
                    AiValidationProposal(
                        headline = "Archive $totalCount verified $resWord for ${centerPerson.fullName}",
                        reasoning = "Downloaded and verified $totalCount supporting $resWord matching ${centerPerson.fullName}. Approve to save offline copies and link them to this profile.",
                        confidence = if (isLiveDownloaded(primaryNew)) 88 else 76,
                        sourceName = chosenTitle,
                        sourceUrl = primaryNew.finalUrl,
                        imageUrl = primaryImg,
                        proposedChanges = changes,
                    ),
                )
            }
        }

        if (apiKey.isNullOrBlank() || familyNetwork.isEmpty()) return updatedPrimary
        val networkById = familyNetwork.associateBy { it.person.id }

        val mineable = allVerifiedPersonResources
            .filter { isLiveDownloaded(it) && it.extractedText.length >= 160 }
            .take(4)

        withTimeoutOrNull(55_000L) {
            for (archived in mineable) {
                coroutineContext.ensureActive()
                val miningPrompt = buildSourceMiningPrompt(archived, familyNetwork)
                val mined = runCatching {
                    val raw = callGeminiWithFallback(apiKey, miningPrompt, allowSearchGrounding = false, totalBudgetMs = 35_000L)
                    parseSourceMiningResponse(raw, archived, networkById)
                }.getOrNull() ?: continue

                // Attach all confirmed mentioned relatives onto any primary proposals referencing this archived source
                if (mined.mentionedExistingIds.isNotEmpty()) {
                    val idsJson = JSONArray().apply { mined.mentionedExistingIds.forEach { put(it) } }
                    for (i in updatedPrimary.indices) {
                        val existing = updatedPrimary[i]
                        if (existing.sourceUrl == archived.finalUrl) {
                            val copy = JSONObject(existing.proposedChanges.toString())
                            copy.put("linkedPersonIds", idsJson)
                            updatedPrimary[i] = existing.copy(proposedChanges = copy)
                        }
                    }
                }

                // Add every extracted cross-family update, photo assignment, and newly discovered relative proposal
                for (extra in mined.proposals) {
                    val duplicate = updatedPrimary.any {
                        (it.targetPersonId ?: centerPerson.id) == (extra.targetPersonId ?: centerPerson.id) &&
                            it.headline.equals(extra.headline, ignoreCase = true)
                    }
                    if (!duplicate) updatedPrimary.add(extra)
                }
            }
        }
        return updatedPrimary
    }

    internal data class SourceMiningResult(
        val mentionedExistingIds: List<String>,
        val proposals: List<AiValidationProposal>,
    )

    internal fun buildSourceMiningPrompt(
        archived: GenealogyExternalArchives.ArchivedWebResource,
        familyNetwork: List<GenealogyDatabase.FamilyNetworkMember>,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("You are a thorough forensic genealogist mining ONE archived primary source document (such as an obituary, cemetery memorial, census, or biography) to extract ALL verified facts across an entire family.")
        sb.appendLine("Your job is to NOT miss any valuable detail in this source: cross-match EVERY existing relative mentioned, capture missing dates/places/events/photos for each relative, and propose any NEW missing family members clearly named in the source.")
        sb.appendLine("NEVER invent or guess facts not explicitly supported by the source text below.")
        sb.appendLine()
        sb.appendLine("ARCHIVED SOURCE:")
        sb.appendLine("- Title: ${archived.title}")
        sb.appendLine("- URL: ${archived.finalUrl}")
        if (archived.candidateImageUrls.isNotEmpty()) {
            sb.appendLine("- Candidate images found on page:")
            archived.candidateImageUrls.forEachIndexed { idx, img -> sb.appendLine("  ${idx + 1}. $img") }
        }
        sb.appendLine("- Document text:")
        sb.appendLine(archived.extractedText.take(7500))
        sb.appendLine()
        sb.appendLine("EXISTING FAMILY TREE MEMBERS NEAR SUBJECT (use exact IDs when matching!):")
        familyNetwork.forEach { m ->
            val p = m.person
            val details = listOf(
                p.lifespanLabel,
                p.birthPlace.takeIf { it.isNotBlank() }?.let { "b. $it" },
                p.deathPlace.takeIf { it.isNotBlank() }?.let { "d. $it" },
            ).filterNotNull().joinToString(", ")
            sb.appendLine("- ${p.id} | ${m.relationToCenter} | ${p.fullName} (Sex: ${p.sex}) | $details")
        }
        sb.appendLine()
        sb.appendLine("Return ONLY raw valid JSON matching this schema:")
        sb.appendLine(
            """
            {
              "mentionedExistingIds": ["@I1@", "@I2@"],
              "existingPersonUpdates": [
                {
                  "personId": "@I2@",
                  "headline": "short summary of facts added from this source",
                  "reasoning": "1-2 sentences citing exact facts from the source text",
                  "confidence": 88,
                  "imageUrl": "optional https image url from candidate images ONLY if it clearly depicts this specific person or their headstone",
                  "aka": "",
                  "birthDate": "", "birthPlace": "",
                  "deathDate": "", "deathPlace": "",
                  "burialDate": "", "burialPlace": "",
                  "marriageDate": "", "marriagePlace": "",
                  "events": [{"label": "Military Service", "tag": "EVEN", "dateRaw": "1943", "place": "", "description": "Served in US Army"}]
                }
              ],
              "newRelatives": [
                {
                  "anchorPersonId": "@I2@",
                  "relationship": "CHILD | SPOUSE | FATHER | MOTHER | SIBLING",
                  "givenName": "Sarah",
                  "surname": "Jefford",
                  "sex": "F",
                  "birthDate": "", "birthPlace": "",
                  "deathDate": "", "deathPlace": "",
                  "marriageDate": "", "marriagePlace": "",
                  "confidence": 85,
                  "reasoning": "1-2 sentences quoting how the source names this relative and their link to anchorPersonId"
                }
              ]
            }
            """.trimIndent(),
        )
        sb.appendLine("Rules:")
        sb.appendLine("- Include EVERY existing family member ID genuinely confirmed in the source in mentionedExistingIds (e.g., if this is the grandfather's obituary, include the grandfather's ID plus every spouse/child/grandchild/parent/sibling named).")
        sb.appendLine("- Log EVERY discrete dated or located life fact mentioned in the source (Residence, Census, Occupation, Military Service, Education, Baptism, Burial, Immigration, Church/Community role, etc.) as structured entries inside \"events\" with clean details in each event's \"description\".")
        sb.appendLine("- Only emit an existingPersonUpdates entry when the source adds genuinely NEW or CORRECTED information, an event, a portrait/headstone image, OR when this person is the primary subject of the document (so the archived source is linked to them).")
        sb.appendLine("- Only emit a newRelatives entry when the person is clearly named in the source AND does NOT already appear in EXISTING FAMILY TREE MEMBERS above.")
        return sb.toString()
    }

    private fun sanitizeEventsJsonArray(eventsArr: JSONArray?): JSONArray {
        val cleanEvents = JSONArray()
        if (eventsArr == null) return cleanEvents
        for (e in 0 until eventsArr.length()) {
            val ev = eventsArr.optJSONObject(e) ?: continue
            val label = ev.optString("label").trim()
            if (label.isBlank()) continue
            val cleaned = JSONObject().apply {
                put("label", label)
                ev.optString("tag").trim().uppercase().takeIf { it.length == 4 }?.let { put("tag", it) }
                ev.optString("dateRaw").trim().takeIf { it.isNotBlank() }?.let { put("dateRaw", it) }
                ev.optString("place").trim().takeIf { it.isNotBlank() }?.let { put("place", it) }
                GenealogyGraph.cleanNoteText(ev.optString("description")).takeIf { it.isNotBlank() }?.let { put("description", it) }
                ev.optString("attribution").trim().takeIf { it.isNotBlank() }?.let { put("attribution", it) }
            }
            cleanEvents.put(cleaned)
        }
        return cleanEvents
    }

    private fun sanitizeEventUpdatesJsonArray(updatesArr: JSONArray?): JSONArray {
        val cleanUpdates = JSONArray()
        if (updatesArr == null) return cleanUpdates
        for (e in 0 until updatesArr.length()) {
            val ev = updatesArr.optJSONObject(e) ?: continue
            val eventId = ev.optLong("eventId", -1L)
            if (eventId <= 0L) continue
            val cleaned = JSONObject().apply {
                put("eventId", eventId)
                ev.optString("label").trim().takeIf { it.isNotBlank() }?.let { put("label", it) }
                ev.optString("tag").trim().uppercase().takeIf { it.length == 4 }?.let { put("tag", it) }
                ev.optString("dateRaw").trim().takeIf { it.isNotBlank() }?.let { put("dateRaw", it) }
                ev.optString("place").trim().takeIf { it.isNotBlank() }?.let { put("place", it) }
                GenealogyGraph.cleanNoteText(ev.optString("description")).takeIf { it.isNotBlank() }?.let { put("description", it) }
                ev.optString("attribution").trim().takeIf { it.isNotBlank() }?.let { put("attribution", it) }
            }
            if (cleaned.length() > 1) cleanUpdates.put(cleaned)
        }
        return cleanUpdates
    }

    internal fun parseSourceMiningResponse(
        responseText: String,
        archived: GenealogyExternalArchives.ArchivedWebResource,
        networkById: Map<String, GenealogyDatabase.FamilyNetworkMember>,
    ): SourceMiningResult? {
        val root = runCatching { JSONObject(responseText) }.getOrNull() ?: return null
        val obj = extractCandidateJsonObject(root) ?: return null

        val mentionedIds = LinkedHashSet<String>()
        obj.optJSONArray("mentionedExistingIds")?.let { arr ->
            for (i in 0 until arr.length()) {
                val id = arr.optString(i).trim()
                if (id in networkById) mentionedIds.add(id)
            }
        }
        val mentionedJson = JSONArray().apply { mentionedIds.forEach { put(it) } }
        val proposals = mutableListOf<AiValidationProposal>()

        fun attachArchiveMeta(changes: JSONObject) {
            changes.put("resolvedSourceUrl", archived.finalUrl)
            archived.localFile?.let { changes.put("sourceArchivePath", it.absolutePath) }
            changes.put("sourceTitle", archived.title)
            changes.put("sourceMimeType", archived.mimeType)
            if (archived.extractedText.isNotBlank()) changes.put("sourceExcerpt", archived.extractedText.take(900))
            if (!archived.captureBlockedReason.isNullOrBlank()) {
                changes.put("sourceCaptureBlockedReason", archived.captureBlockedReason)
            }
            if (mentionedIds.isNotEmpty()) changes.put("linkedPersonIds", mentionedJson)
        }

        // 1. Existing family members updated/linked from this archived source
        obj.optJSONArray("existingPersonUpdates")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val pid = item.optString("personId").trim()
                if (pid !in networkById) continue
                mentionedIds.add(pid)
                val confidence = item.optInt("confidence", 0)
                if (confidence < 65) continue
                val headline = item.optString("headline").trim().ifBlank { "Update from ${archived.title}" }
                val reasoning = item.optString("reasoning").trim().ifBlank { "Verified from archived source: ${archived.title}" }
                val rawChanges = JSONObject()
                listOf(
                    "aka", "birthDate", "birthPlace", "deathDate", "deathPlace",
                    "burialDate", "burialPlace", "marriageDate", "marriagePlace",
                ).forEach { key -> item.optString(key).trim().takeIf { it.isNotBlank() }?.let { rawChanges.put(key, it) } }
                GenealogyExternalArchives.normalizeSexCode(item.optString("sex"))?.let { rawChanges.put("sex", it) }
                val cleanEvents = sanitizeEventsJsonArray(item.optJSONArray("events"))
                if (cleanEvents.length() > 0) rawChanges.put("events", cleanEvents)
                val check = GenealogyExternalArchives.verifyProposalClaimsAgainstSourceText(
                    changes = rawChanges,
                    sourceText = archived.extractedText,
                    sourceTitle = archived.title,
                    subjectGivenName = networkById[pid]?.person?.givenName.orEmpty(),
                )
                val imgUrl = item.optString("imageUrl").trim().takeIf { it.startsWith("https://") }
                if (!hasActionableMutation(check.cleanedChanges) && imgUrl == null) continue
                val changes = check.cleanedChanges.apply {
                    put("verificationLevel", "VERIFIED_SOURCE")
                    if (check.verifiedQuote.isNotBlank()) put("verifiedQuote", check.verifiedQuote)
                    attachArchiveMeta(this)
                }
                proposals.add(
                    AiValidationProposal(
                        headline = headline,
                        reasoning = reasoning,
                        confidence = confidence.coerceIn(65, 96),
                        sourceName = archived.title.take(80),
                        sourceUrl = archived.finalUrl,
                        imageUrl = imgUrl,
                        proposedChanges = changes,
                        targetPersonId = pid,
                    ),
                )
            }
        }

        // 2. Newly discovered family members & connections named in this archived source
        obj.optJSONArray("newRelatives")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val anchorId = item.optString("anchorPersonId").trim()
                val anchorMember = networkById[anchorId] ?: continue
                val rel = item.optString("relationship").trim().uppercase()
                if (rel !in setOf("CHILD", "SPOUSE", "FATHER", "MOTHER", "SIBLING", "SON", "DAUGHTER", "HUSBAND", "WIFE", "BROTHER", "SISTER")) continue
                val given = item.optString("givenName").trim()
                val surname = item.optString("surname").trim()
                val fullName = listOf(given, surname).filter { it.isNotBlank() }.joinToString(" ")
                if (fullName.isBlank()) continue
                // Skip if someone with the exact same name is already in the extended family cluster
                val alreadyExists = networkById.values.any { it.person.fullName.equals(fullName, ignoreCase = true) }
                if (alreadyExists) continue
                val confidence = item.optInt("confidence", 0)
                if (confidence < 70) continue

                val relDisplay = rel.lowercase().replaceFirstChar { it.uppercase() }
                val newRelObj = JSONObject().apply {
                    put("anchorPersonId", anchorId)
                    put("anchorPersonName", anchorMember.person.fullName)
                    put("relationship", rel)
                    put("givenName", given)
                    put("surname", surname)
                    put("sex", item.optString("sex").trim().uppercase().takeIf { it in setOf("M", "F", "U") } ?: "U")
                    listOf("aka", "birthDate", "birthPlace", "deathDate", "deathPlace", "marriageDate", "marriagePlace").forEach { k ->
                        item.optString(k).trim().takeIf { it.isNotBlank() }?.let { put(k, it) }
                    }
                }
                val rawChanges = JSONObject().apply {
                    put("newRelative", newRelObj)
                }
                val check = GenealogyExternalArchives.verifyProposalClaimsAgainstSourceText(
                    changes = rawChanges,
                    sourceText = archived.extractedText,
                    sourceTitle = archived.title,
                )
                if (!check.cleanedChanges.has("newRelative")) continue
                val changes = check.cleanedChanges.apply {
                    put("verificationLevel", "VERIFIED_SOURCE")
                    if (check.verifiedQuote.isNotBlank()) put("verifiedQuote", check.verifiedQuote)
                    attachArchiveMeta(this)
                }
                val reasoning = item.optString("reasoning").trim()
                    .ifBlank { "Named in ${archived.title} as $relDisplay of ${anchorMember.person.fullName}." }
                proposals.add(
                    AiValidationProposal(
                        headline = "Add $relDisplay: $fullName",
                        reasoning = reasoning,
                        confidence = confidence.coerceIn(70, 95),
                        sourceName = archived.title.take(80),
                        sourceUrl = archived.finalUrl,
                        imageUrl = null,
                        proposedChanges = changes,
                        targetPersonId = anchorId,
                    ),
                )
            }
        }

        return SourceMiningResult(mentionedIds.toList(), proposals)
    }

    private fun extractCandidateJsonObject(root: JSONObject): JSONObject? {
        val parts = root.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?: return null
        val combined = buildString {
            for (i in 0 until parts.length()) {
                val t = parts.optJSONObject(i)?.optString("text").orEmpty()
                if (t.isNotBlank()) append(t)
            }
        }.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        if (combined.isBlank()) return null
        runCatching { JSONObject(combined) }.getOrNull()?.let { return it }
        val start = combined.indexOf('{')
        val end = combined.lastIndexOf('}')
        if (start in 0 until end) {
            return runCatching { JSONObject(combined.substring(start, end + 1)) }.getOrNull()
        }
        return null
    }

    internal fun parseGeminiValidationResponse(responseText: String): List<AiValidationProposal> {
        val root = runCatching { JSONObject(responseText) }.getOrNull() ?: return emptyList()
        val grounding = extractGroundingCitation(root)
        val parsed = extractCandidateJsonObject(root) ?: return emptyList()
        val arr = parsed.optJSONArray("proposals") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val obj = arr.optJSONObject(i) ?: return@mapNotNull null
            val headline = obj.optString("headline").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val reasoning = obj.optString("reasoning").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val confidence = obj.optInt("confidence", 0)
            val deletedNoteIds = LinkedHashSet<Long>()
            val changes = JSONObject().apply {
                listOf(
                    "givenName", "surname", "aka",
                    "birthDate", "birthPlace", "deathDate", "deathPlace",
                    "burialDate", "burialPlace", "marriageDate", "marriagePlace",
                    "mediaTitle", "note", "sourceExcerpt",
                ).forEach { key -> obj.optString(key).takeIf { it.isNotBlank() }?.let { put(key, it) } }

                GenealogyExternalArchives.normalizeSexCode(obj.optString("sex"))?.let { put("sex", it) }

                obj.optJSONArray("additionalSources")?.let { srcArr ->
                    val cleanSrcs = JSONArray()
                    val seenUrls = HashSet<String>()
                    for (s in 0 until srcArr.length().coerceAtMost(8)) {
                        val item = srcArr.optJSONObject(s) ?: continue
                        val u = item.optString("url").trim()
                        if (!u.startsWith("http") || GenealogyExternalArchives.isBareHomepageUrl(u)) continue
                        if (!seenUrls.add(u.lowercase(Locale.ROOT))) continue
                        cleanSrcs.put(
                            JSONObject().apply {
                                put("url", u)
                                item.optString("title").trim().takeIf { it.isNotBlank() }?.let { put("title", it) }
                                item.optString("excerpt").trim().takeIf { it.isNotBlank() }?.let { put("excerpt", it.take(900)) }
                            },
                        )
                    }
                    if (cleanSrcs.length() > 0) put("additionalSources", cleanSrcs)
                }

                if (obj.optBoolean("clearBirthDate", false) && !has("birthDate")) {
                    put("clearBirthDate", true)
                }
                if (obj.optBoolean("clearDeathDate", false) && !has("deathDate")) {
                    put("clearDeathDate", true)
                }

                obj.optJSONArray("resolutions")?.let { resArr ->
                    val cleanRes = JSONArray()
                    for (r in 0 until resArr.length().coerceAtMost(4)) {
                        val item = resArr.optJSONObject(r) ?: continue
                        val label = item.optString("label").trim()
                        val detail = item.optString("detail").trim()
                        val bDate = item.optString("birthDate").trim()
                        val clearB = item.optBoolean("clearBirthDate", false)
                        val dDate = item.optString("deathDate").trim()
                        val clearD = item.optBoolean("clearDeathDate", false)
                        val unlinkParentId = item.optString("unlinkParentId").trim()
                        val unlinkParentName = item.optString("unlinkParentName").trim()
                        val targetPersonId = item.optString("targetPersonId").trim()
                        val targetPersonName = item.optString("targetPersonName").trim()
                        if (label.isNotBlank() && (bDate.isNotBlank() || clearB || dDate.isNotBlank() || clearD || unlinkParentId.isNotBlank())) {
                            cleanRes.put(
                                JSONObject().apply {
                                    put("label", label)
                                    if (detail.isNotBlank()) put("detail", detail)
                                    if (bDate.isNotBlank()) put("birthDate", bDate)
                                    if (clearB) put("clearBirthDate", true)
                                    if (dDate.isNotBlank()) put("deathDate", dDate)
                                    if (clearD) put("clearDeathDate", true)
                                    if (unlinkParentId.isNotBlank()) put("unlinkParentId", unlinkParentId)
                                    if (unlinkParentName.isNotBlank()) put("unlinkParentName", unlinkParentName)
                                    if (targetPersonId.isNotBlank()) put("targetPersonId", targetPersonId)
                                    if (targetPersonName.isNotBlank()) put("targetPersonName", targetPersonName)
                                },
                            )
                        }
                    }
                    if (cleanRes.length() > 0) put("resolutions", cleanRes)
                }

                obj.optJSONArray("relatedPersonFixes")?.let { relArr ->
                    val cleanRel = JSONArray()
                    for (r in 0 until relArr.length().coerceAtMost(4)) {
                        val item = relArr.optJSONObject(r) ?: continue
                        val pid = item.optString("personId").trim()
                        if (pid.isBlank()) continue
                        val bDate = item.optString("birthDate").trim()
                        val clearB = item.optBoolean("clearBirthDate", false) && bDate.isBlank()
                        val bPlace = item.optString("birthPlace").trim()
                        val clearBP = item.optBoolean("clearBirthPlace", false) && bPlace.isBlank()
                        val dDate = item.optString("deathDate").trim()
                        val clearD = item.optBoolean("clearDeathDate", false) && dDate.isBlank()
                        val dPlace = item.optString("deathPlace").trim()
                        if (bDate.isNotBlank() || clearB || bPlace.isNotBlank() || clearBP || dDate.isNotBlank() || clearD || dPlace.isNotBlank()) {
                            cleanRel.put(
                                JSONObject().apply {
                                    put("personId", pid)
                                    item.optString("personName").trim().takeIf { it.isNotBlank() }?.let { put("personName", it) }
                                    item.optString("relationship").trim().takeIf { it.isNotBlank() }?.let { put("relationship", it) }
                                    if (bDate.isNotBlank()) put("birthDate", bDate)
                                    if (clearB) put("clearBirthDate", true)
                                    if (bPlace.isNotBlank()) put("birthPlace", bPlace)
                                    if (clearBP) put("clearBirthPlace", true)
                                    if (dDate.isNotBlank()) put("deathDate", dDate)
                                    if (clearD) put("clearDeathDate", true)
                                    if (dPlace.isNotBlank()) put("deathPlace", dPlace)
                                    item.optString("reason").trim().takeIf { it.isNotBlank() }?.let { put("reason", it) }
                                },
                            )
                        }
                    }
                    if (cleanRel.length() > 0) put("relatedPersonFixes", cleanRel)
                }

                obj.optJSONArray("connectionFixes")?.let { fixArr ->
                    val validActions = setOf(
                        "UNLINK_PARENT", "UNLINK_SPOUSE", "UNLINK_CHILD",
                        "ADD_PARENT", "ADD_FATHER", "ADD_MOTHER", "LINK_PARENT",
                        "ADD_SPOUSE", "LINK_SPOUSE", "ADD_CHILD", "LINK_CHILD",
                    )
                    val cleanFixes = JSONArray()
                    for (f in 0 until fixArr.length().coerceAtMost(6)) {
                        val item = fixArr.optJSONObject(f) ?: continue
                        val action = item.optString("action").trim().uppercase(Locale.ROOT)
                        if (action !in validActions) continue
                        val relId = item.optString("relatedPersonId").trim()
                        val relName = item.optString("relatedPersonName").trim()
                        val given = item.optString("givenName").trim()
                        val surname = item.optString("surname").trim()
                        val hasIdentity = relId.isNotBlank() || relName.isNotBlank() || given.isNotBlank() || surname.isNotBlank()
                        if (!hasIdentity) continue
                        cleanFixes.put(
                            JSONObject().apply {
                                put("action", action)
                                if (relId.isNotBlank()) put("relatedPersonId", relId)
                                if (relName.isNotBlank()) put("relatedPersonName", relName)
                                listOf(
                                    "relationship", "givenName", "surname", "sex",
                                    "birthDate", "birthPlace", "deathDate", "deathPlace",
                                    "marriageDate", "marriagePlace", "reason",
                                ).forEach { k -> item.optString(k).trim().takeIf { it.isNotBlank() }?.let { put(k, it) } }
                            },
                        )
                    }
                    if (cleanFixes.length() > 0) put("connectionFixes", cleanFixes)
                }

                obj.optJSONArray("connectionWarnings")?.let { warnArr ->
                    val cleanWarnings = JSONArray()
                    for (w in 0 until warnArr.length().coerceAtMost(4)) {
                        val item = warnArr.optJSONObject(w) ?: continue
                        val wHead = item.optString("headline").trim()
                        val wReason = item.optString("reasoning").trim()
                        if (wHead.isNotBlank() && wReason.isNotBlank()) {
                            cleanWarnings.put(
                                JSONObject().apply {
                                    put("headline", wHead)
                                    put("reasoning", wReason)
                                    put("confidence", item.optInt("confidence", 80).coerceIn(55, 99))
                                    listOf("relatedPersonId", "relatedPersonName", "relationship").forEach { k ->
                                        item.optString(k).trim().takeIf { it.isNotBlank() }?.let { put(k, it) }
                                    }
                                },
                            )
                        }
                    }
                    if (cleanWarnings.length() > 0) put("connectionWarnings", cleanWarnings)
                }

                val cleanEvents = sanitizeEventsJsonArray(obj.optJSONArray("events"))
                if (cleanEvents.length() > 0) put("events", cleanEvents)

                val cleanUpdates = sanitizeEventUpdatesJsonArray(obj.optJSONArray("eventUpdates"))
                if (cleanUpdates.length() > 0) put("eventUpdates", cleanUpdates)

                obj.optString("cleanedNote").takeIf { it.isNotBlank() }?.let {
                    put("cleanedNote", GenealogyGraph.cleanNoteText(it))
                }
                obj.optJSONArray("cleanedNotes")?.let { notesArr ->
                    val cleanedArr = JSONArray()
                    for (n in 0 until notesArr.length()) {
                        val item = notesArr.optJSONObject(n) ?: continue
                        val nid = item.optLong("noteId", -1L)
                        val shouldRemove = item.optBoolean("remove", false)
                        val text = GenealogyGraph.cleanNoteText(item.optString("text"))
                        if (nid > 0L) {
                            if (shouldRemove || text.isBlank()) {
                                deletedNoteIds.add(nid)
                            } else {
                                cleanedArr.put(JSONObject().put("noteId", nid).put("text", text))
                            }
                        }
                    }
                    if (cleanedArr.length() > 0) put("cleanedNotes", cleanedArr)
                }
                obj.optJSONArray("deletedNoteIds")?.let { delArr ->
                    for (n in 0 until delArr.length()) {
                        val nid = delArr.optLong(n, -1L)
                        if (nid > 0L) deletedNoteIds.add(nid)
                    }
                }
                if (deletedNoteIds.isNotEmpty()) {
                    put("deletedNoteIds", JSONArray().apply { deletedNoteIds.forEach { put(it) } })
                }
            }
            val rawUrl = obj.optString("sourceUrl").takeIf { it.startsWith("http") }
            val rawSource = obj.optString("sourceName").takeIf { it.isNotBlank() }
            val isInternalCleanup = rawUrl == null && (
                changes.has("cleanedNote") ||
                    changes.has("cleanedNotes") ||
                    changes.has("deletedNoteIds") ||
                    changes.has("eventUpdates") ||
                    headline.contains("typo", ignoreCase = true) ||
                    headline.contains("spelling", ignoreCase = true) ||
                    headline.contains("formatting", ignoreCase = true) ||
                    headline.contains("organize", ignoreCase = true) ||
                    headline.contains("move note", ignoreCase = true) ||
                    rawSource.equals("Record Cleanup", ignoreCase = true)
                )
            AiValidationProposal(
                headline = headline,
                reasoning = reasoning,
                confidence = confidence,
                sourceName = rawSource ?: if (isInternalCleanup) "Record Cleanup" else (grounding?.first ?: "Gemini Research"),
                sourceUrl = rawUrl ?: if (isInternalCleanup) "" else grounding?.second.orEmpty(),
                imageUrl = obj.optString("imageUrl").takeIf { it.startsWith("https://") },
                proposedChanges = changes,
            )
        }
    }

    internal fun parseGeminiDuplicateResponse(responseText: String): DuplicateAiVerdict? {
        val root = runCatching { JSONObject(responseText) }.getOrNull() ?: return null
        val grounding = extractGroundingCitation(root)
        val parsed = extractCandidateJsonObject(root) ?: return null
        val verdict = parsed.optString("verdict").takeIf { it.isNotBlank() } ?: return null
        val reasoning = parsed.optString("reasoning").takeIf { it.isNotBlank() } ?: return null
        val rawUrl = parsed.optString("sourceUrl").takeIf { it.startsWith("http") }
        val rawSource = parsed.optString("sourceName").takeIf { it.isNotBlank() }
        fun cleanProfilePatch(obj: JSONObject?): JSONObject? {
            if (obj == null) return null
            val out = JSONObject()
            listOf(
                "givenName", "surname", "aka",
                "birthDate", "birthPlace", "deathDate", "deathPlace",
                "burialDate", "burialPlace", "marriageDate", "marriagePlace",
            ).forEach { k -> obj.optString(k).trim().takeIf { it.isNotBlank() }?.let { out.put(k, it) } }
            GenealogyExternalArchives.normalizeSexCode(obj.optString("sex"))?.let { out.put("sex", it) }
            if (obj.optBoolean("clearBirthDate", false) && !out.has("birthDate")) out.put("clearBirthDate", true)
            if (obj.optBoolean("clearDeathDate", false) && !out.has("deathDate")) out.put("clearDeathDate", true)
            val cleanEv = sanitizeEventsJsonArray(obj.optJSONArray("events"))
            if (cleanEv.length() > 0) out.put("events", cleanEv)
            return if (out.length() > 0) out else null
        }
        return DuplicateAiVerdict(
            verdict = verdict,
            confidence = parsed.optInt("confidence", 70),
            headline = parsed.optString("headline"),
            reasoning = reasoning,
            sourceName = rawSource ?: grounding?.first ?: "Gemini Verified",
            sourceUrl = rawUrl ?: grounding?.second.orEmpty(),
            profileAChanges = cleanProfilePatch(parsed.optJSONObject("profileAChanges")),
            profileBChanges = cleanProfilePatch(parsed.optJSONObject("profileBChanges")),
        )
    }

    internal fun fallbackEvaluateLocally(
        person: GenealogyPerson,
        findings: List<ArchiveFinding>,
    ): List<AiValidationProposal> {
        return findings.mapNotNull { f ->
            var score = 55
            val reasons = mutableListOf<String>()
            if (f.title.contains(person.surname, ignoreCase = true)) {
                score += 12
                reasons.add("Matches surname ${person.surname}")
            }
            val parsedB = parseGedcomDate(f.birthDate)
            if (person.birthYear != null && parsedB.year != null) {
                val diff = kotlin.math.abs(person.birthYear - parsedB.year)
                if (diff == 0) { score += 22; reasons.add("Exact birth year (${parsedB.year})") }
                else if (diff <= 2) { score += 12; reasons.add("Birth year within $diff yr") }
                else return@mapNotNull null
            }
            val parsedD = parseGedcomDate(f.deathDate)
            if (person.deathYear != null && parsedD.year != null) {
                val diff = kotlin.math.abs(person.deathYear - parsedD.year)
                if (diff == 0) { score += 10; reasons.add("Exact death year (${parsedD.year})") }
                else if (diff > 3) return@mapNotNull null
            }
            if (score < 67) return@mapNotNull null
            val changes = JSONObject().apply {
                if (person.birthDate.isBlank() && !f.birthDate.isNullOrBlank()) put("birthDate", f.birthDate)
                if (person.birthPlace.isBlank() && !f.birthPlace.isNullOrBlank()) put("birthPlace", f.birthPlace)
                if (person.deathDate.isBlank() && !f.deathDate.isNullOrBlank()) put("deathDate", f.deathDate)
                if (person.deathPlace.isBlank() && !f.deathPlace.isNullOrBlank()) put("deathPlace", f.deathPlace)
                put("mediaTitle", "${f.sourceName}: ${f.title}")
                put("note", "${f.title} — ${f.snippet}")
            }
            AiValidationProposal(
                headline = f.title,
                reasoning = (reasons + f.snippet).joinToString(". ").take(240),
                confidence = score.coerceAtMost(92),
                sourceName = f.sourceName,
                sourceUrl = f.url,
                imageUrl = f.imageUrl,
                proposedChanges = changes,
            )
        }.take(2)
    }

    /**
     * Generates (or returns cached) daily AI story highlighting an interesting ancestor
     * discovered from the user's family tree notes and life records.
     */
    suspend fun generateDailyStory(
        context: Context,
        db: GenealogyDatabase,
        date: java.time.LocalDate = java.time.LocalDate.now(),
        forceNew: Boolean = false,
    ): DailyFamilyStory? = withContext(Dispatchers.IO) {
        val dateIso = date.toString()
        dailyStoryMutex.withLock {
            if (!forceNew) {
                db.getStoryForDate(dateIso)?.let { return@withLock it }
                if (db.getMeta("last_auto_story_date") == dateIso) return@withLock null
            }
            val existingIds = db.getDailyStories(limit = 250).map { it.personId }.toSet()
            val candidate = db.pickRichStoryCandidate(excludePersonIds = existingIds)
                ?: db.pickRichStoryCandidate(excludePersonIds = emptySet())
                ?: return@withLock null

            val apiKey = GenealogyAiKeyStore(context).load()
            val story = if (!apiKey.isNullOrBlank()) {
                val prompt = buildDailyStoryPrompt(candidate)
                runCatching {
                    val raw = callGeminiWithFallback(apiKey, prompt, allowSearchGrounding = false)
                    parseDailyStoryResponse(raw, candidate, dateIso)
                }.getOrNull() ?: buildFallbackStory(candidate, dateIso)
            } else {
                buildFallbackStory(candidate, dateIso)
            }

            withContext(NonCancellable) {
                if (!forceNew) {
                    db.getStoryForDate(dateIso)?.let { return@withContext it }
                    db.setMeta("last_auto_story_date", dateIso)
                }
                db.insertDailyStory(story)
                story
            }
        }
    }

    private fun buildDailyStoryPrompt(candidate: GenealogyDatabase.StoryCandidate): String {
        val p = candidate.person
        return buildString {
            appendLine("You are a warm, engaging family historian writing a daily discovery card for a descendant.")
            appendLine("Read the ancestor's actual notes and life records below and write ONE short, fascinating story about who they were.")
            appendLine("Focus on the most memorable, human, or surprising real details in their notes (migrations, military service, work, family milestones, community roles, historical era).")
            appendLine()
            appendLine("ANCESTOR:")
            appendLine("- Name: ${p.fullName}")
            if (candidate.relationshipLabel.isNotBlank()) appendLine("- Relationship to reader: ${candidate.relationshipLabel}")
            appendLine("- Lifespan: ${p.lifespanLabel}")
            if (p.birthDate.isNotBlank() || p.birthPlace.isNotBlank()) appendLine("- Birth: ${p.birthDate} | ${p.birthPlace}")
            if (p.deathDate.isNotBlank() || p.deathPlace.isNotBlank()) appendLine("- Death: ${p.deathDate} | ${p.deathPlace}")
            if (p.burialPlace.isNotBlank()) appendLine("- Burial: ${p.burialPlace}")
            if (candidate.spouses.isNotEmpty()) appendLine("- Spouses: ${candidate.spouses.joinToString(", ")}")
            if (candidate.childCount > 0) appendLine("- Children recorded: ${candidate.childCount}")
            if (candidate.events.isNotEmpty()) {
                appendLine("LIFE EVENTS:")
                candidate.events.take(10).forEach { ev ->
                    appendLine("- ${ev.label}: ${listOf(ev.dateRaw, ev.place, ev.description).filter { it.isNotBlank() }.joinToString(" · ")}")
                }
            }
            if (candidate.notes.isNotEmpty()) {
                appendLine("NOTES FROM FAMILY TREE:")
                var chars = 0
                for (note in candidate.notes) {
                    val trimmed = note.trim()
                    if (trimmed.isEmpty()) continue
                    val slice = trimmed.take(3600 - chars)
                    appendLine(slice)
                    chars += slice.length
                    if (chars >= 3600) break
                }
            }
            appendLine()
            appendLine("RULES:")
            appendLine("- Stay 100% faithful to the provided facts. NEVER invent events, wars, occupations, or quotes not supported above.")
            appendLine("- Do not use markdown formatting, asterisks, or bullet lists.")
            appendLine("- headline: 4 to 9 vivid words capturing what makes this ancestor memorable (never generic like 'About John Smith').")
            appendLine("- summary: 2 to 4 crisp, engaging sentences that naturally mention how they connect to the reader.")
            appendLine("- highlight_fact: one concise 6 to 14 word standout detail from the record (or empty string if none).")
            appendLine("""Return STRICT JSON: {"headline": "...", "summary": "...", "highlight_fact": "..."}""")
        }
    }

    internal fun parseDailyStoryResponse(
        rawJson: String,
        candidate: GenealogyDatabase.StoryCandidate,
        dateIso: String,
    ): DailyFamilyStory? {
        val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val obj = extractCandidateJsonObject(root) ?: return null
        val headline = obj.optString("headline").trim().replace("**", "")
        val summary = obj.optString("summary").trim().replace("**", "")
        val highlight = obj.optString("highlight_fact").trim().replace("**", "")
        if (headline.isBlank() || summary.length < 30) return null
        return DailyFamilyStory(
            id = "story_${java.util.UUID.randomUUID().toString().take(12)}",
            storyDate = dateIso,
            personId = candidate.person.id,
            personName = candidate.person.fullName,
            relationshipLabel = candidate.relationshipLabel,
            headline = headline,
            summary = summary,
            highlightFact = highlight,
            usedGemini = true,
            createdAtMillis = System.currentTimeMillis(),
        )
    }

    private fun buildFallbackStory(
        candidate: GenealogyDatabase.StoryCandidate,
        dateIso: String,
    ): DailyFamilyStory {
        val p = candidate.person
        val relPrefix = if (candidate.relationshipLabel.isNotBlank()) "Your ${candidate.relationshipLabel.lowercase()}, " else ""
        val bestNote = candidate.notes
            .map { it.trim().replace(Regex("\\s+"), " ") }
            .firstOrNull { it.length >= 40 }
        val summary = if (bestNote != null) {
            "$relPrefix${p.fullName} (${p.lifespanLabel}): ${bestNote.take(260)}${if (bestNote.length > 260) "…" else ""}"
        } else {
            val places = listOf(
                p.birthPlace.takeIf { it.isNotBlank() }?.let { "born in $it" },
                p.deathPlace.takeIf { it.isNotBlank() && it != p.birthPlace }?.let { "later settled in $it" },
            ).filterNotNull().joinToString(" and ")
            val detail = if (places.isNotBlank()) " was $places" else " appears in your direct family line"
            "$relPrefix${p.fullName} (${p.lifespanLabel})$detail."
        }
        val headline = if (p.birthPlace.isNotBlank() && p.deathPlace.isNotBlank() && p.birthPlace != p.deathPlace) {
            "${p.givenName.ifBlank { p.fullName }}'s Journey Across Generations"
        } else {
            "Meet ${p.fullName}"
        }
        val highlight = listOf(
            p.birthPlace.takeIf { it.isNotBlank() }?.let { "Born in $it" },
            candidate.childCount.takeIf { it > 0 }?.let { "$it ${if (it == 1) "child" else "children"} recorded" },
        ).filterNotNull().joinToString(" · ")
        return DailyFamilyStory(
            id = "story_${java.util.UUID.randomUUID().toString().take(12)}",
            storyDate = dateIso,
            personId = p.id,
            personName = p.fullName,
            relationshipLabel = candidate.relationshipLabel,
            headline = headline,
            summary = summary,
            highlightFact = highlight,
            usedGemini = false,
            createdAtMillis = System.currentTimeMillis(),
        )
    }
}

internal object GenealogyResearchCoordinator {
    var activeBatchRunning by mutableStateOf(false)
        private set
    var activeProposalId by mutableStateOf<String?>(null)
        private set
    var activePersonId by mutableStateOf<String?>(null)
        private set
    var liveStatusMessage by mutableStateOf<String?>(null)
        private set
    var completedVersion by mutableIntStateOf(0)
        private set

    val isAnyActive: Boolean
        get() = activeBatchRunning || activeProposalId != null || activePersonId != null

    fun dismissStatus() {
        if (!isAnyActive) {
            liveStatusMessage = null
        }
    }

    fun enqueueBatch(context: Context, maxPeople: Int = 5) {
        if (isAnyActive) return
        val appContext = context.applicationContext
        activeBatchRunning = true
        activeProposalId = null
        activePersonId = null
        liveStatusMessage = "AI Agent running in background (safe to lock screen)…"
        GenealogyResearchWorker.enqueueUserWork(
            context = appContext,
            mode = GenealogyResearchWorker.MODE_BATCH,
            label = "AI research batch",
            maxPeople = maxPeople,
        )
    }

    fun enqueueInvestigation(context: Context, proposal: GenealogyProposal) {
        if (isAnyActive) return
        val appContext = context.applicationContext
        activeBatchRunning = false
        activeProposalId = proposal.id
        activePersonId = null
        liveStatusMessage = "AI searching archives & web records for ${proposal.personName}…"
        GenealogyResearchWorker.enqueueUserWork(
            context = appContext,
            mode = GenealogyResearchWorker.MODE_INVESTIGATE,
            proposalId = proposal.id,
            personId = proposal.personId,
            label = proposal.personName,
        )
    }

    fun enqueueDirectedRevision(context: Context, proposal: GenealogyProposal, instruction: String) {
        val clean = instruction.trim()
        if (isAnyActive || clean.isBlank()) return
        val appContext = context.applicationContext
        activeBatchRunning = false
        activeProposalId = proposal.id
        activePersonId = null
        liveStatusMessage = "Updating AI proposal for ${proposal.personName} with your direction…"
        GenealogyResearchWorker.enqueueUserWork(
            context = appContext,
            mode = GenealogyResearchWorker.MODE_REFINE,
            proposalId = proposal.id,
            personId = proposal.personId,
            label = proposal.personName,
            userInstruction = clean,
        )
    }

    fun enqueuePersonResearch(context: Context, personId: String, personName: String) {
        if (isAnyActive) return
        val appContext = context.applicationContext
        activeBatchRunning = false
        activeProposalId = null
        activePersonId = personId
        liveStatusMessage = "AI searching archives & web records for $personName…"
        GenealogyResearchWorker.enqueueUserWork(
            context = appContext,
            mode = GenealogyResearchWorker.MODE_PERSON,
            personId = personId,
            label = personName,
        )
    }

    fun enqueueFixAllIssues(context: Context, kindFilter: ProposalKind?, count: Int) {
        if (isAnyActive || count <= 0) return
        val appContext = context.applicationContext
        val kindLabel = when (kindFilter) {
            ProposalKind.CONFLICT -> if (count == 1) "1 conflict" else "$count conflicts"
            ProposalKind.DUPLICATE -> if (count == 1) "1 duplicate" else "$count duplicates"
            else -> if (count == 1) "1 active issue" else "$count active issues"
        }
        activeBatchRunning = true
        activeProposalId = null
        activePersonId = null
        liveStatusMessage = "Queued $kindLabel for AI — starting now…"
        GenealogyResearchWorker.enqueueUserWork(
            context = appContext,
            mode = GenealogyResearchWorker.MODE_FIX_ALL,
            label = kindLabel,
            kindFilter = kindFilter?.name,
        )
    }

    fun cancelActive(context: Context) {
        WorkManager.getInstance(context.applicationContext)
            .cancelUniqueWork(GenealogyResearchWorker.USER_ACTIVE_WORK)
        activeBatchRunning = false
        activeProposalId = null
        activePersonId = null
        liveStatusMessage = "AI research stopped."
        completedVersion++
    }

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun runOnMain(block: () -> Unit) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    internal fun onProgress(message: String) {
        runOnMain { liveStatusMessage = message }
    }

    internal fun onActiveProposalChanged(proposalId: String?) {
        runOnMain { activeProposalId = proposalId }
    }

    internal fun onItemCompleted() {
        runOnMain { completedVersion++ }
    }

    internal fun onWorkStarted(mode: String, proposalId: String?, personId: String?, label: String) {
        runOnMain {
            when (mode) {
                GenealogyResearchWorker.MODE_BATCH -> {
                    activeBatchRunning = true
                    activeProposalId = null
                    activePersonId = null
                    if (liveStatusMessage.isNullOrBlank()) {
                        liveStatusMessage = "AI Agent running in background (safe to lock screen)…"
                    }
                }
                GenealogyResearchWorker.MODE_FIX_ALL -> {
                    activeBatchRunning = true
                    activeProposalId = null
                    activePersonId = null
                    liveStatusMessage = "Fixing $label with AI in background…"
                }
                GenealogyResearchWorker.MODE_INVESTIGATE -> {
                    activeBatchRunning = false
                    activeProposalId = proposalId
                    activePersonId = null
                    liveStatusMessage = "AI searching archives & web records for $label…"
                }
                GenealogyResearchWorker.MODE_REFINE -> {
                    activeBatchRunning = false
                    activeProposalId = proposalId
                    activePersonId = null
                    liveStatusMessage = "Updating AI proposal for $label with your direction…"
                }
                GenealogyResearchWorker.MODE_PERSON -> {
                    activeBatchRunning = false
                    activeProposalId = null
                    activePersonId = personId
                    liveStatusMessage = "AI searching archives & web records for $label…"
                }
            }
        }
    }

    internal fun onWorkFinished(finalMessage: String?) {
        runOnMain {
            activeBatchRunning = false
            activeProposalId = null
            activePersonId = null
            if (!finalMessage.isNullOrBlank()) {
                liveStatusMessage = finalMessage
            }
            completedVersion++
        }
    }

    /** Reconciles UI state with WorkManager when returning from background or unlocking the phone. */
    suspend fun syncWithWorkManager(context: Context) {
        val appContext = context.applicationContext
        val infos = withContext(Dispatchers.IO) {
            runCatching {
                WorkManager.getInstance(appContext)
                    .getWorkInfosForUniqueWork(GenealogyResearchWorker.USER_ACTIVE_WORK)
                    .get()
            }.getOrDefault(emptyList())
        }
        val active = infos.any {
            it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED
        }
        if (!active && isAnyActive) {
            val savedStatus = withContext(Dispatchers.IO) {
                runCatching { GenealogyDatabase.get(appContext).getMeta("agent_last_status") }.getOrNull()
            }
            runOnMain {
                activeBatchRunning = false
                activeProposalId = null
                activePersonId = null
                if (!savedStatus.isNullOrBlank()) {
                    liveStatusMessage = savedStatus
                }
                completedVersion++
            }
        }
    }
}

internal class GenealogyResearchWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val label = inputData.getString(KEY_LABEL).orEmpty().ifBlank { "Family tree research" }
        return createForegroundInfo("Genealogy AI Research", "Researching $label…")
    }

    override suspend fun doWork(): Result {
        val mode = inputData.getString(KEY_MODE) ?: MODE_PERIODIC
        val isUserInitiated = inputData.getBoolean(KEY_USER_INITIATED, false)
        val proposalId = inputData.getString(KEY_PROPOSAL_ID)
        val personId = inputData.getString(KEY_PERSON_ID)
        val label = inputData.getString(KEY_LABEL).orEmpty().ifBlank { "family tree" }
        val maxPeople = inputData.getInt(KEY_MAX_PEOPLE, 5).coerceIn(1, 10)
        val userInstruction = inputData.getString(KEY_USER_INSTRUCTION).orEmpty()
        val kindFilter = inputData.getString(KEY_KIND_FILTER)?.let { raw ->
            runCatching { ProposalKind.valueOf(raw) }.getOrNull()
        }

        val db = GenealogyDatabase.get(applicationContext)
        if (mode == MODE_PERIODIC && (!db.stats().agentEnabled || db.stats().personCount == 0)) {
            return Result.success()
        }
        if (db.stats().personCount == 0) {
            if (isUserInitiated) GenealogyResearchCoordinator.onWorkFinished("Import a family tree first.")
            return Result.success()
        }

        if (isUserInitiated) {
            GenealogyResearchCoordinator.onWorkStarted(mode, proposalId, personId, label)
            // Keep network & CPU alive when the user locks their phone or switches apps.
            runCatching {
                setForeground(createForegroundInfo("Genealogy AI Research", "Researching $label…"))
            }
        }

        var finalMessage: String? = null
        return try {
            when (mode) {
                MODE_INVESTIGATE -> {
                    val proposal = proposalId?.let { db.getProposal(it) }
                    if (proposal == null) {
                        finalMessage = "Item is no longer pending."
                    } else {
                        val report = when (proposal.kind) {
                            ProposalKind.CONFLICT -> GenealogyAiResearchEngine.investigateConflict(applicationContext, db, proposal)
                            ProposalKind.DUPLICATE -> GenealogyAiResearchEngine.investigateDuplicate(applicationContext, db, proposal)
                            ProposalKind.EVIDENCE -> GenealogyAiResearchEngine.researchPerson(applicationContext, db, proposal.personId)
                        }
                        finalMessage = report.error ?: report.summary ?: "AI check finished."
                    }
                    Result.success()
                }
                MODE_FIX_ALL -> {
                    val report = GenealogyAiResearchEngine.investigateAllActiveIssues(
                        context = applicationContext,
                        db = db,
                        kindFilter = kindFilter,
                        onItemStarted = { id -> GenealogyResearchCoordinator.onActiveProposalChanged(id) },
                        onItemFinished = { GenealogyResearchCoordinator.onItemCompleted() },
                        onProgress = { msg ->
                            GenealogyResearchCoordinator.onProgress(msg)
                            runCatching { setForegroundAsync(createForegroundInfo("Genealogy AI Research", msg)) }
                        },
                    )
                    finalMessage = report.error ?: report.summary ?: "Finished checking active issues."
                    Result.success()
                }
                MODE_REFINE -> {
                    val proposal = proposalId?.let { db.getProposal(it) }
                    if (proposal == null) {
                        finalMessage = "Item is no longer pending."
                    } else {
                        val report = GenealogyAiResearchEngine.reviseProposalWithDirection(
                            context = applicationContext,
                            db = db,
                            proposal = proposal,
                            userDirection = userInstruction,
                        )
                        finalMessage = report.error ?: report.summary ?: "AI proposal updated."
                    }
                    Result.success()
                }
                MODE_PERSON -> {
                    if (personId.isNullOrBlank()) {
                        finalMessage = "Person not found."
                    } else {
                        val report = GenealogyAiResearchEngine.researchPerson(applicationContext, db, personId)
                        finalMessage = when {
                            report.error != null -> report.error
                            report.proposalsAdded > 0 -> {
                                val word = if (report.proposalsAdded == 1) "proposal" else "proposals"
                                "Found ${report.proposalsAdded} new $word — open Review to approve."
                            }
                            else -> "Archives checked (${if (report.usedGemini) "Gemini" else "local match"}) — no new proposals."
                        }
                    }
                    Result.success()
                }
                else -> {
                    if (mode == MODE_PERIODIC) {
                        runCatching {
                            GenealogyMailboxEngine.runFullSyncCycle(
                                context = applicationContext,
                                db = db,
                                autoQueueIfIdle = true,
                            )
                        }
                    }
                    val report = GenealogyAiResearchEngine.runBatch(
                        context = applicationContext,
                        maxPeople = maxPeople,
                        onProgress = if (isUserInitiated) { msg ->
                            GenealogyResearchCoordinator.onProgress(msg)
                            runCatching { setForegroundAsync(createForegroundInfo("Genealogy AI Research", msg)) }
                        } else null,
                    )
                    val parts = buildList {
                        add("Checked ${report.peopleChecked}")
                        if (report.conflictsResolved > 0) {
                            val word = if (report.conflictsResolved == 1) "conflict" else "conflicts"
                            add("${report.conflictsResolved} $word resolved with evidence")
                        }
                        if (report.duplicatesVerified > 0) {
                            val word = if (report.duplicatesVerified == 1) "duplicate" else "duplicates"
                            add("${report.duplicatesVerified} $word AI-verified")
                        }
                        val fixWord = if (report.proposalsAdded == 1) "fix" else "fixes"
                        add("${report.proposalsAdded} evidence $fixWord ready")
                    }
                    finalMessage = parts.joinToString(" · ")
                    Result.success()
                }
            }
        } catch (ce: CancellationException) {
            if (isUserInitiated) finalMessage = "AI research stopped."
            throw ce
        } catch (err: Throwable) {
            finalMessage = "AI research error: ${GenealogyAiResearchEngine.formatAiNetworkError(err)}"
            if (mode == MODE_PERIODIC) Result.retry() else Result.failure()
        } finally {
            finalMessage?.let { msg ->
                runCatching { db.setMeta("agent_last_status", msg) }
            }
            if (isUserInitiated) {
                GenealogyResearchCoordinator.onWorkFinished(finalMessage)
            } else {
                GenealogyResearchCoordinator.onWorkFinished(null)
            }
        }
    }

    private fun createForegroundInfo(title: String, detail: String): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Genealogy AI research", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows progress while genealogy AI research runs in the background."
            },
        )
        val openIntent = PendingIntent.getActivity(
            applicationContext,
            NOTIFICATION_ID,
            Intent(applicationContext, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(detail)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        private const val PERIODIC_WORK = "genealogy-ai-research-periodic"
        internal const val USER_ACTIVE_WORK = "genealogy-ai-research-active"
        private const val CHANNEL_ID = "genealogy_ai_research"
        private const val NOTIFICATION_ID = 4107

        internal const val MODE_PERIODIC = "periodic"
        internal const val MODE_BATCH = "batch"
        internal const val MODE_FIX_ALL = "fix_all"
        internal const val MODE_INVESTIGATE = "investigate"
        internal const val MODE_REFINE = "refine"
        internal const val MODE_PERSON = "person"

        private const val KEY_MODE = "mode"
        private const val KEY_USER_INITIATED = "user_initiated"
        private const val KEY_PROPOSAL_ID = "proposal_id"
        private const val KEY_PERSON_ID = "person_id"
        private const val KEY_LABEL = "label"
        private const val KEY_MAX_PEOPLE = "max_people"
        private const val KEY_USER_INSTRUCTION = "user_instruction"
        private const val KEY_KIND_FILTER = "kind_filter"

        fun schedulePeriodic(context: Context, enabled: Boolean, replaceExisting: Boolean = true) {
            val wm = WorkManager.getInstance(context.applicationContext)
            if (!enabled) {
                wm.cancelUniqueWork(PERIODIC_WORK)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<GenealogyResearchWorker>(4, TimeUnit.HOURS)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 20, TimeUnit.MINUTES)
                .build()
            val policy = if (replaceExisting) ExistingPeriodicWorkPolicy.UPDATE else ExistingPeriodicWorkPolicy.KEEP
            wm.enqueueUniquePeriodicWork(PERIODIC_WORK, policy, request)
        }

        internal fun enqueueUserWork(
            context: Context,
            mode: String,
            proposalId: String? = null,
            personId: String? = null,
            label: String = "",
            maxPeople: Int = 5,
            userInstruction: String? = null,
            kindFilter: String? = null,
        ) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val data = workDataOf(
                KEY_MODE to mode,
                KEY_USER_INITIATED to true,
                KEY_PROPOSAL_ID to proposalId,
                KEY_PERSON_ID to personId,
                KEY_LABEL to label,
                KEY_MAX_PEOPLE to maxPeople,
                KEY_USER_INSTRUCTION to userInstruction,
                KEY_KIND_FILTER to kindFilter,
            )
            val request = OneTimeWorkRequestBuilder<GenealogyResearchWorker>()
                .setConstraints(constraints)
                .setInputData(data)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(USER_ACTIVE_WORK, ExistingWorkPolicy.REPLACE, request)
        }

        fun runNow(context: Context) {
            enqueueUserWork(context, mode = MODE_BATCH, label = "AI research batch")
        }
    }
}

/**
 * Lightweight background worker that polls `<ArchiveFolder>/ResearchQueue/results/` for PC
 * RootsMagic (Ancestry + FamilySearch) findings, validates and stages them into the Review inbox,
 * purges processed files, and auto-queues the next candidate batch when idle.
 */
class GenealogyMailboxSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val db = GenealogyDatabase.get(applicationContext)
        if (!db.hasData()) return Result.success()
        val report = GenealogyMailboxEngine.runFullSyncCycle(
            context = applicationContext,
            db = db,
            autoQueueIfIdle = true,
        )
        return if (report.error != null) Result.retry() else Result.success()
    }

    companion object {
        private const val PERIODIC_WORK = "genealogy-pc-mailbox-periodic"

        fun schedulePeriodic(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context.applicationContext)
            if (!enabled) {
                wm.cancelUniqueWork(PERIODIC_WORK)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<GenealogyMailboxSyncWorker>(2, TimeUnit.HOURS)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build()
            wm.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
