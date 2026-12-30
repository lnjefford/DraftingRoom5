package dev.draftingroom5.genealogy

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

internal data class AiValidationProposal(
    val headline: String,
    val reasoning: String,
    val confidence: Int,
    val sourceName: String,
    val sourceUrl: String,
    val imageUrl: String?,
    val proposedChanges: JSONObject,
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
 * Combines open public archives with Gemini 2.5 Flash + live Google Search grounding to
 * validate records, resolve timeline conflicts with supporting facts, verify duplicates,
 * and produce structured human-sign-off proposals.
 */
internal object GenealogyAiResearchEngine {

    private const val GEMINI_MODELS_BASE = "https://generativelanguage.googleapis.com/v1beta/models"
    private val PREFERRED_MODELS = listOf(
        "gemini-3.8-flash",
        "gemini-3.5-flash-lite",
        "gemini-flash-latest",
    )

    @Volatile
    private var cachedWorkingModel: String? = null

    @Volatile
    private var cachedKeyHash: Int = 0

    @Volatile
    private var searchGroundingSupported: Boolean? = null

    suspend fun researchPerson(
        context: Context,
        db: GenealogyDatabase,
        personId: String,
    ): ResearchRunReport = withContext(Dispatchers.IO) {
        val detail = db.getPersonDetail(personId)
            ?: return@withContext ResearchRunReport(0, 0, 0, false, "Person not found.")
        val apiKey = GenealogyAiKeyStore(context).load()
        val findings = GenealogyExternalArchives.searchAllOpenArchives(detail.person)
        val evaluated = if (apiKey != null) {
            runCatching { evaluateWithGemini(apiKey, buildGeminiPrompt(detail, findings)) }.getOrElse {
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
        val alreadyProposedKeys = evaluated.flatMap { p -> p.proposedChanges.keys().asSequence().toList() }.toSet()
        val missingTypos = localTypos.filterKeys { it !in alreadyProposedKeys }
        if (missingTypos.isNotEmpty()) {
            val changesJson = JSONObject().apply {
                missingTypos.forEach { (field, pair) -> put(field, pair.second) }
            }
            val summary = missingTypos.entries.joinToString("; ") { (field, pair) ->
                "$field: '${pair.first}' → '${pair.second}'"
            }
            evaluated.add(
                AiValidationProposal(
                    headline = "Fix ${missingTypos.size} typo${if (missingTypos.size == 1) "" else "s"} in record",
                    reasoning = summary,
                    confidence = 95,
                    sourceName = "Local Typo Audit",
                    sourceUrl = "",
                    imageUrl = null,
                    proposedChanges = changesJson,
                ),
            )
        }

        val added = saveEvidenceProposals(db, detail.person, evaluated)
        db.markResearched(detail.person.id)
        ResearchRunReport(1, 0, added, usedGemini = apiKey != null)
    }

    /**
     * Investigates a local timeline conflict using open archives + Gemini 2.5 Flash with Google Search grounding.
     * When supporting evidence is found, inserts an actionable Evidence fix proposal and resolves the raw conflict card.
     */
    suspend fun investigateConflict(
        context: Context,
        db: GenealogyDatabase,
        proposal: GenealogyProposal,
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

        val findings = GenealogyExternalArchives.searchAllOpenArchives(detail.person)
        val prompt = buildConflictInvestigationPrompt(detail, proposal, findings)
        val result = runCatching { evaluateWithGemini(apiKey, prompt) }
        if (result.isFailure) {
            val msg = result.exceptionOrNull()?.message ?: "Gemini request failed."
            return@withContext ResearchRunReport(1, 0, 0, true, error = "AI investigation failed: $msg")
        }

        val proposals = result.getOrDefault(emptyList())
        val actionable = proposals.filter { it.confidence >= 65 && it.proposedChanges.length() > 0 }
        val added = saveEvidenceProposals(db, detail.person, actionable)
        db.markResearched(detail.person.id)

        if (added > 0) {
            db.markProposalResolved(proposal.id)
            ResearchRunReport(
                peopleChecked = 1,
                localAuditAdded = 0,
                proposalsAdded = added,
                usedGemini = true,
                conflictsResolved = 1,
                summary = "AI found supporting evidence for ${detail.person.fullName} — review & approve the fix above.",
            )
        } else {
            val note = proposals.firstOrNull()?.reasoning?.takeIf { it.isNotBlank() }
                ?: "AI searched live web records and open archives but could not confirm a definitive replacement date yet."
            val url = proposals.firstOrNull()?.sourceUrl.orEmpty()
            val src = proposals.firstOrNull()?.sourceName?.takeIf { it.isNotBlank() } ?: "Gemini Checked"
            db.updateProposalAnalysis(
                proposalId = proposal.id,
                headline = proposal.headline,
                reasoning = "${proposal.reasoning}\n\nAI check: $note",
                confidence = proposal.confidence,
                sourceName = if (src == "Gemini Research") "Gemini Checked" else "$src · Checked",
                sourceUrl = url.ifBlank { proposal.sourceUrl },
            )
            ResearchRunReport(
                peopleChecked = 1,
                localAuditAdded = 0,
                proposalsAdded = 0,
                usedGemini = true,
                summary = "AI checked ${detail.person.fullName} — no definitive date confirmed yet. Notes added to card.",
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

        val findings = GenealogyExternalArchives.searchAllOpenArchives(detailA.person)
        val prompt = buildDuplicateVerificationPrompt(detailA, detailB, findings)
        val verdict = runCatching { evaluateDuplicateWithGemini(apiKey, prompt) }
        if (verdict.isFailure) {
            val msg = verdict.exceptionOrNull()?.message ?: "Gemini request failed."
            return@withContext ResearchRunReport(1, 0, 0, true, error = "AI duplicate check failed: $msg")
        }
        val v = verdict.getOrNull()
            ?: return@withContext ResearchRunReport(1, 0, 0, true, error = "AI returned no duplicate verdict.")

        val headline = when (v.verdict.uppercase()) {
            "MERGE" -> v.headline.ifBlank { "AI verified same person — safe to merge" }
            "DISTINCT" -> v.headline.ifBlank { "AI found distinct people — recommend Dismiss" }
            else -> v.headline.ifBlank { "AI check inconclusive — review details" }
        }
        db.updateProposalAnalysis(
            proposalId = proposal.id,
            headline = headline,
            reasoning = v.reasoning,
            confidence = v.confidence.coerceIn(20, 99),
            sourceName = v.sourceName.ifBlank { "Gemini Verified" },
            sourceUrl = v.sourceUrl,
        )
        ResearchRunReport(
            peopleChecked = 2,
            localAuditAdded = 0,
            proposalsAdded = 0,
            usedGemini = true,
            duplicatesVerified = 1,
            summary = "AI verdict for ${detailA.person.fullName}: ${v.verdict.lowercase().replaceFirstChar { it.uppercase() }} (${v.confidence}%).",
        )
    }

    suspend fun runBatch(context: Context, maxPeople: Int = 5): ResearchRunReport = withContext(Dispatchers.IO) {
        val db = GenealogyDatabase.get(context)
        if (db.stats().personCount == 0) return@withContext ResearchRunReport(0, 0, 0, false)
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
                .take(3)
            for (conflict in pendingConflicts) {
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
            for (dup in pendingDups) {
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
        for (person in targets) {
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

    private suspend fun saveEvidenceProposals(
        db: GenealogyDatabase,
        person: GenealogyPerson,
        evaluated: List<AiValidationProposal>,
    ): Int {
        var added = 0
        for ((index, proposal) in evaluated.withIndex()) {
            if (proposal.confidence < 65) continue
            val localImage = proposal.imageUrl?.let { url ->
                GenealogyExternalArchives.downloadEvidenceImage(
                    imageUrl = url,
                    destDir = db.capturedMediaDir,
                    fileStem = "${person.id.trim('@')}_${System.currentTimeMillis()}_$index",
                )?.absolutePath.orEmpty()
            }.orEmpty()

            val id = "ev:${person.id}:${proposal.sourceName.hashCode()}:${proposal.headline.hashCode()}"
            val inserted = db.insertProposalIfNew(
                GenealogyProposal(
                    id = id,
                    kind = ProposalKind.EVIDENCE,
                    personId = person.id,
                    personName = "${person.fullName} (${person.lifespanLabel})",
                    confidence = proposal.confidence.coerceIn(50, 99),
                    sourceName = proposal.sourceName,
                    sourceUrl = proposal.sourceUrl,
                    headline = proposal.headline,
                    reasoning = proposal.reasoning,
                    proposedChangesJson = proposal.proposedChanges.toString(),
                    capturedImagePath = localImage,
                ),
            )
            if (inserted) added++
        }
        return added
    }

    private fun appendPersonContext(sb: StringBuilder, label: String, detail: GenealogyPersonDetail) {
        val p = detail.person
        sb.appendLine("$label:")
        sb.appendLine("- Name: ${p.fullName} (Given: ${p.givenName}, Surname: ${p.surname}, AKA: ${p.aka.ifBlank { "none" }}, Sex: ${p.sex})")
        sb.appendLine("- Birth: ${p.birthDate.ifBlank { "unknown" }} | Place: ${p.birthPlace.ifBlank { "unknown" }}")
        sb.appendLine("- Death: ${p.deathDate.ifBlank { "unknown" }} | Place: ${p.deathPlace.ifBlank { "unknown" }}")
        sb.appendLine("- Burial: ${p.burialDate.ifBlank { "unknown" }} | ${p.burialPlace.ifBlank { "unknown" }}")
        if (detail.parents.isNotEmpty()) {
            sb.appendLine("- Parents: ${detail.parents.joinToString { "${it.fullName} (${it.lifespanLabel})" }}")
        }
        if (detail.spouseGroups.isNotEmpty()) {
            val spousesText = detail.spouseGroups.joinToString("; ") { g ->
                val sp = g.spouse?.let { "${it.fullName} (${it.lifespanLabel})" } ?: "Unknown spouse"
                val kids = if (g.children.isNotEmpty()) " -> children: ${g.children.take(5).joinToString { "${it.fullName} (${it.lifespanLabel})" }}" else ""
                "$sp$kids"
            }
            sb.appendLine("- Spouses & children: $spousesText")
        }
        if (detail.siblings.isNotEmpty()) {
            sb.appendLine("- Siblings: ${detail.siblings.take(6).joinToString { "${it.fullName} (${it.lifespanLabel})" }}")
        }
        if (detail.events.isNotEmpty()) {
            val evSummary = detail.events.take(6).joinToString("; ") { "${it.label} ${it.dateRaw} ${it.place}".trim() }
            sb.appendLine("- Recorded events: $evSummary")
        }
        if (detail.notes.isNotEmpty()) {
            sb.appendLine("- Notes excerpt: ${detail.notes.joinToString(" | ") { it.text }.take(1200)}")
        }
    }

    internal fun buildGeminiPrompt(detail: GenealogyPersonDetail, findings: List<ArchiveFinding>): String {
        val sb = StringBuilder()
        sb.appendLine("You are a rigorous forensic genealogist validating records and cleaning typos for a family tree.")
        sb.appendLine("Use Google Search to check public genealogical records (Find A Grave, FamilySearch, WikiTree, US Census, SSDI, obituaries, newspapers) for this person, and cross-check parents/spouses/locations to avoid namesakes.")
        sb.appendLine("NEVER invent facts. Do TWO things:")
        sb.appendLine("1) Propose verified missing or corrected facts/images backed by concrete supporting evidence and source URLs.")
        sb.appendLine("2) Audit ALL existing fields — name, birth/death/burial, RECORDED EVENTS (including marriage dates & places like '!st Baptist Church' -> '1st Baptist Church'), and notes — for clear typos, Shift-key glitches, OCR errors, stray characters (e.g. '2010l', 'Cemetary'), bad spacing, or broken line-wrap splits while strictly preserving historical meaning.")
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
        sb.appendLine("Return ONLY raw valid JSON (no markdown prose): {\"proposals\": [{\"headline\": \"short title\", \"reasoning\": \"2-3 sentences citing specific supporting facts or exact typo fixed\", \"confidence\": 85, \"sourceName\": \"...\", \"sourceUrl\": \"...\", \"imageUrl\": \"optional https url\", \"givenName\": \"\", \"surname\": \"\", \"aka\": \"\", \"birthDate\": \"\", \"birthPlace\": \"\", \"deathDate\": \"\", \"deathPlace\": \"\", \"burialDate\": \"\", \"burialPlace\": \"\", \"marriageDate\": \"\", \"marriagePlace\": \"\", \"mediaTitle\": \"\", \"cleanedNote\": \"\", \"note\": \"\"}]}.")
        sb.appendLine("Only populate fields that are new or corrected. Leave \"note\" EMPTY for typo/date/place fixes — only put genuine new biographical facts in \"note\", NEVER edit logs. For internal typo fixes, leave \"sourceUrl\" empty and set \"sourceName\" to \"Record Cleanup\".")
        return sb.toString()
    }

    internal fun buildConflictInvestigationPrompt(
        detail: GenealogyPersonDetail,
        conflict: GenealogyProposal,
        findings: List<ArchiveFinding>,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("You are a forensic genealogist resolving a specific timeline conflict in a family tree.")
        sb.appendLine("The user does NOT personally know this ancestor and relies on you to gather supporting facts from Google Search (Find A Grave, FamilySearch, WikiTree, US Census, SSDI, obituaries, newspapers) and the person's family context.")
        sb.appendLine("NEVER guess or fabricate dates. Only propose a corrected date/place if supported by real records or unmistakable internal evidence (such as a clear note/event in the record).")
        sb.appendLine()
        sb.appendLine("CONFLICT TO RESOLVE:")
        sb.appendLine("- Issue: ${conflict.headline}")
        sb.appendLine("- Detail: ${conflict.reasoning}")
        sb.appendLine()
        appendPersonContext(sb, "PERSON WITH CONFLICT", detail)
        sb.appendLine()
        sb.appendLine("OPEN ARCHIVE FINDINGS:")
        if (findings.isEmpty()) {
            sb.appendLine("(None from direct APIs; search live public genealogy records via Google Search using the name, plausible dates, places, parents, and spouses above.)")
        } else {
            findings.forEachIndexed { idx, f ->
                sb.appendLine("${idx + 1}. [${f.sourceName}] ${f.title} — ${f.snippet} (${f.url})")
            }
        }
        sb.appendLine()
        sb.appendLine("Return ONLY raw valid JSON: {\"proposals\": [{\"headline\": \"e.g. Correct death date to 10 May 2010\", \"reasoning\": \"2-3 sentences explaining the supporting evidence (source, matching spouse/parents/location, why the recorded date was wrong)\", \"confidence\": 88, \"sourceName\": \"e.g. Find A Grave\", \"sourceUrl\": \"https://...\", \"imageUrl\": \"\", \"birthDate\": \"\", \"birthPlace\": \"\", \"deathDate\": \"\", \"deathPlace\": \"\", \"burialDate\": \"\", \"burialPlace\": \"\", \"note\": \"\"}]}.")
        sb.appendLine("Leave \"note\" empty unless adding a genuinely new biographical fact. If you could NOT verify a reliable correction from real evidence, return a single entry with confidence 40, empty change fields, and a brief reasoning summarizing what you searched and why it remains unverified.")
        return sb.toString()
    }

    internal fun buildDuplicateVerificationPrompt(
        detailA: GenealogyPersonDetail,
        detailB: GenealogyPersonDetail,
        findings: List<ArchiveFinding>,
    ): String {
        val sb = StringBuilder()
        sb.appendLine("You are a forensic genealogist determining whether TWO profiles in a family tree represent the SAME person or TWO DISTINCT people.")
        sb.appendLine("Compare parents, spouses, children, siblings, dates, places, notes, and use Google Search to cross-check public records if helpful. Never guess.")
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
        sb.appendLine("Return ONLY raw valid JSON: {\"verdict\": \"MERGE\" | \"DISTINCT\" | \"UNCERTAIN\", \"confidence\": 88, \"headline\": \"short verdict title\", \"reasoning\": \"2-3 sentences citing specific matching or contradicting facts (parents, spouses, dates, places, or records)\", \"sourceName\": \"Gemini Verified or archive name\", \"sourceUrl\": \"optional https url\"}.")
        return sb.toString()
    }

    private class GeminiHttpException(val code: Int, message: String) : IllegalStateException(message)

    private fun callGeminiModel(
        apiKey: String,
        modelId: String,
        prompt: String,
        useSearchGrounding: Boolean,
    ): String {
        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            }))
            if (useSearchGrounding) {
                put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
            } else {
                put("generationConfig", JSONObject().apply {
                    put("responseMimeType", "application/json")
                })
            }
        }
        val endpoint = "$GEMINI_MODELS_BASE/$modelId:generateContent"
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 45_000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-goog-api-key", apiKey)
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
        val connection = (URL(GEMINI_MODELS_BASE).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12_000
            readTimeout = 20_000
            requestMethod = "GET"
            setRequestProperty("x-goog-api-key", apiKey)
        }
        val json = try {
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
        return pickBestGeminiModel(json)
    }

    private fun callGeminiWithFallback(
        apiKey: String,
        prompt: String,
        allowSearchGrounding: Boolean = true,
    ): String {
        val keyHash = apiKey.hashCode()
        if (cachedKeyHash != keyHash) {
            cachedKeyHash = keyHash
            cachedWorkingModel = null
            searchGroundingSupported = null
        }

        val candidates = (listOfNotNull(cachedWorkingModel) + PREFERRED_MODELS).distinct()
        var lastError: Throwable? = null

        fun tryModel(modelId: String): String? {
            val useGrounding = allowSearchGrounding && (searchGroundingSupported != false)
            return try {
                callGeminiModel(apiKey, modelId, prompt, useSearchGrounding = useGrounding).also {
                    cachedWorkingModel = modelId
                    if (useGrounding) searchGroundingSupported = true
                }
            } catch (e: GeminiHttpException) {
                lastError = e
                when {
                    e.code == 404 -> null // Model unavailable for this key; try next model
                    useGrounding && (e.code == 429 || e.code == 400 || e.code == 403) -> {
                        // Free-tier Gemini 3.x keys return 429 on google_search grounding while ungrounded works cleanly.
                        try {
                            callGeminiModel(apiKey, modelId, prompt, useSearchGrounding = false).also {
                                cachedWorkingModel = modelId
                                searchGroundingSupported = false
                            }
                        } catch (ungroundedErr: GeminiHttpException) {
                            lastError = ungroundedErr
                            if (ungroundedErr.code == 429 || ungroundedErr.code == 404) null else throw ungroundedErr
                        }
                    }
                    e.code == 429 -> null // Quota/rate limit on this model; try next model bucket (e.g. Flash-Lite)
                    else -> throw e
                }
            }
        }

        for (modelId in candidates) {
            tryModel(modelId)?.let { return it }
        }

        // All preferred models unavailable — dynamically discover an available Flash model for this key
        val discovered = runCatching { discoverAvailableModel(apiKey) }.getOrNull()
        if (discovered != null && discovered !in candidates) {
            tryModel(discovered)?.let { return it }
        }
        throw (lastError ?: IllegalStateException("No compatible Gemini model found for this API key."))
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

    private fun evaluateDuplicateWithGemini(apiKey: String, prompt: String): DuplicateAiVerdict? {
        val responseText = callGeminiWithFallback(apiKey, prompt, allowSearchGrounding = true)
        return parseGeminiDuplicateResponse(responseText)
    }

    private fun extractGroundingCitation(root: JSONObject): Pair<String, String>? {
        val chunks = root.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("groundingMetadata")
            ?.optJSONArray("groundingChunks")
            ?: return null
        for (i in 0 until chunks.length()) {
            val web = chunks.optJSONObject(i)?.optJSONObject("web") ?: continue
            val uri = web.optString("uri").takeIf { it.startsWith("http") } ?: continue
            val title = web.optString("title").ifBlank { "Web Record" }
            return title to uri
        }
        return null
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
            val changes = JSONObject().apply {
                listOf(
                    "givenName", "surname", "aka",
                    "birthDate", "birthPlace", "deathDate", "deathPlace",
                    "burialDate", "burialPlace", "marriageDate", "marriagePlace",
                    "mediaTitle", "cleanedNote", "note",
                ).forEach { key -> obj.optString(key).takeIf { it.isNotBlank() }?.let { put(key, it) } }
            }
            val rawUrl = obj.optString("sourceUrl").takeIf { it.startsWith("http") }
            val rawSource = obj.optString("sourceName").takeIf { it.isNotBlank() }
            val isInternalCleanup = changes.has("cleanedNote") ||
                headline.contains("typo", ignoreCase = true) ||
                headline.contains("spelling", ignoreCase = true) ||
                rawSource.equals("Record Cleanup", ignoreCase = true)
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
        return DuplicateAiVerdict(
            verdict = verdict,
            confidence = parsed.optInt("confidence", 70),
            headline = parsed.optString("headline"),
            reasoning = reasoning,
            sourceName = rawSource ?: grounding?.first ?: "Gemini Verified",
            sourceUrl = rawUrl ?: grounding?.second.orEmpty(),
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
        if (!forceNew) {
            db.getStoryForDate(dateIso)?.let { return@withContext it }
        }
        val existingIds = db.getDailyStories(limit = 250).map { it.personId }.toSet()
        val candidate = db.pickRichStoryCandidate(excludePersonIds = existingIds)
            ?: db.pickRichStoryCandidate(excludePersonIds = emptySet())
            ?: return@withContext null

        val apiKey = GenealogyAiKeyStore(context).load()
        if (!apiKey.isNullOrBlank()) {
            val prompt = buildDailyStoryPrompt(candidate)
            val generated = runCatching {
                val raw = callGeminiWithFallback(apiKey, prompt, allowSearchGrounding = false)
                parseDailyStoryResponse(raw, candidate, dateIso)
            }.getOrNull()
            if (generated != null) {
                db.insertDailyStory(generated)
                return@withContext generated
            }
        }

        val fallback = buildFallbackStory(candidate, dateIso)
        db.insertDailyStory(fallback)
        fallback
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

internal class GenealogyResearchWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val db = GenealogyDatabase.get(applicationContext)
        if (!db.stats().agentEnabled || db.stats().personCount == 0) return Result.success()
        return runCatching {
            GenealogyAiResearchEngine.runBatch(applicationContext, maxPeople = 5)
            Result.success()
        }.getOrElse { Result.retry() }
    }

    companion object {
        private const val PERIODIC_WORK = "genealogy-ai-research-periodic"
        private const val ONE_OFF_WORK = "genealogy-ai-research-now"

        fun schedulePeriodic(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(PERIODIC_WORK)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresCharging(true)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<GenealogyResearchWorker>(12, TimeUnit.HOURS)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                .build()
            wm.enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        fun runNow(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<GenealogyResearchWorker>()
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(ONE_OFF_WORK, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
