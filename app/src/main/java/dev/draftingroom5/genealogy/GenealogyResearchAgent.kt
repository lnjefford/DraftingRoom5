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
)

/**
 * Gemini-powered genealogy research & validation engine.
 * Evaluates candidate archive records against a person's existing timeline & family,
 * rejects false positives, and produces structured human-sign-off proposals.
 */
internal object GenealogyAiResearchEngine {

    private const val GEMINI_ENDPOINT =
        "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent"

    suspend fun researchPerson(
        context: Context,
        db: GenealogyDatabase,
        personId: String,
    ): ResearchRunReport = withContext(Dispatchers.IO) {
        val detail = db.getPersonDetail(personId)
            ?: return@withContext ResearchRunReport(0, 0, 0, false, "Person not found.")
        val apiKey = GenealogyAiKeyStore(context).load()
        val findings = GenealogyExternalArchives.searchAllOpenArchives(detail.person)
        var added = 0
        val evaluated = if (apiKey != null) {
            runCatching { evaluateWithGemini(apiKey, detail, findings) }.getOrElse {
                fallbackEvaluateLocally(detail.person, findings)
            }
        } else {
            fallbackEvaluateLocally(detail.person, findings)
        }

        for ((index, proposal) in evaluated.withIndex()) {
            if (proposal.confidence < 65) continue
            val localImage = proposal.imageUrl?.let { url ->
                GenealogyExternalArchives.downloadEvidenceImage(
                    imageUrl = url,
                    destDir = db.capturedMediaDir,
                    fileStem = "${detail.person.id.trim('@')}_${System.currentTimeMillis()}_$index",
                )?.absolutePath.orEmpty()
            }.orEmpty()

            val id = "ev:${detail.person.id}:${proposal.sourceName.hashCode()}:${proposal.headline.hashCode()}"
            val inserted = db.insertProposalIfNew(
                GenealogyProposal(
                    id = id,
                    kind = ProposalKind.EVIDENCE,
                    personId = detail.person.id,
                    personName = "${detail.person.fullName} (${detail.person.lifespanLabel})",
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

        db.markResearched(detail.person.id)
        ResearchRunReport(1, 0, added, usedGemini = apiKey != null)
    }

    suspend fun runBatch(context: Context, maxPeople: Int = 5): ResearchRunReport = withContext(Dispatchers.IO) {
        val db = GenealogyDatabase.get(context)
        if (db.stats().personCount == 0) return@withContext ResearchRunReport(0, 0, 0, false)
        val localAdded = runCatching { db.runLocalAudit(maxProposalsToAdd = 25) }.getOrDefault(0)
        val targets = db.nextResearchTargets(limit = maxPeople)
        var proposalsAdded = 0
        var usedGemini = false
        for (person in targets) {
            val report = runCatching { researchPerson(context, db, person.id) }.getOrNull()
            if (report != null) {
                proposalsAdded += report.proposalsAdded
                usedGemini = usedGemini || report.usedGemini
            }
        }
        db.setMeta("last_agent_run_at", System.currentTimeMillis().toString())
        ResearchRunReport(targets.size, localAdded, proposalsAdded, usedGemini)
    }

    internal fun buildGeminiPrompt(detail: GenealogyPersonDetail, findings: List<ArchiveFinding>): String {
        val p = detail.person
        val sb = StringBuilder()
        sb.appendLine("You are a rigorous forensic genealogist validating records and cleaning typos for a family tree.")
        sb.appendLine("NEVER invent facts. Do TWO things:")
        sb.appendLine("1) Compare CANDIDATE ARCHIVE FINDINGS against TARGET PERSON and propose verified missing facts/images.")
        sb.appendLine("2) Audit TARGET PERSON's existing name, dates, places, and notes for clear typos, OCR glitches, stray characters (e.g. '2010l', 'gmail.com.com', 'Cemetary'), bad spacing/punctuation, or broken line-wrap splits — propose clean corrections while strictly preserving historical meaning.")
        sb.appendLine()
        sb.appendLine("TARGET PERSON:")
        sb.appendLine("- Name: ${p.fullName} (Given: ${p.givenName}, Surname: ${p.surname}, AKA: ${p.aka.ifBlank { "none" }}, Sex: ${p.sex})")
        sb.appendLine("- Birth: ${p.birthDate.ifBlank { "unknown" }} | Place: ${p.birthPlace.ifBlank { "unknown" }}")
        sb.appendLine("- Death: ${p.deathDate.ifBlank { "unknown" }} | Place: ${p.deathPlace.ifBlank { "unknown" }}")
        sb.appendLine("- Burial: ${p.burialDate.ifBlank { "unknown" }} | ${p.burialPlace.ifBlank { "unknown" }}")
        if (detail.parents.isNotEmpty()) {
            sb.appendLine("- Parents: ${detail.parents.joinToString { "${it.fullName} (${it.lifespanLabel})" }}")
        }
        if (detail.spouseGroups.isNotEmpty()) {
            sb.appendLine("- Spouses: ${detail.spouseGroups.mapNotNull { it.spouse }.joinToString { "${it.fullName} (${it.lifespanLabel})" }}")
        }
        if (detail.notes.isNotEmpty()) {
            sb.appendLine("- Notes excerpt (id=${detail.notes.first().id}): ${detail.notes.joinToString(" | ") { it.text }.take(1200)}")
        }
        sb.appendLine()
        sb.appendLine("CANDIDATE ARCHIVE FINDINGS:")
        if (findings.isEmpty()) {
            sb.appendLine("(None returned; focus on auditing the person's existing fields & notes for typos or internal contradictions.)")
        } else {
            findings.forEachIndexed { idx, f ->
                sb.appendLine("${idx + 1}. [${f.sourceName}] ${f.title}")
                sb.appendLine("   Snippet: ${f.snippet}")
                sb.appendLine("   URL: ${f.url}")
                if (!f.imageUrl.isNullOrBlank()) sb.appendLine("   ImageURL: ${f.imageUrl}")
            }
        }
        sb.appendLine()
        sb.appendLine("Return ONLY valid JSON: {\"proposals\": [{\"headline\": \"short title\", \"reasoning\": \"1-2 sentences explaining the match or exact typo fixed\", \"confidence\": 85, \"sourceName\": \"...\", \"sourceUrl\": \"...\", \"imageUrl\": \"optional https url from findings\", \"givenName\": \"\", \"surname\": \"\", \"aka\": \"\", \"birthDate\": \"\", \"birthPlace\": \"\", \"deathDate\": \"\", \"deathPlace\": \"\", \"burialDate\": \"\", \"burialPlace\": \"\", \"marriageDate\": \"\", \"marriagePlace\": \"\", \"mediaTitle\": \"\", \"cleanedNote\": \"\", \"note\": \"\"}]}.")
        sb.appendLine("Only populate fields that are new or corrected. If nothing needs fixing or adding, return {\"proposals\": []}.")
        return sb.toString()
    }

    private fun evaluateWithGemini(
        apiKey: String,
        detail: GenealogyPersonDetail,
        findings: List<ArchiveFinding>,
    ): List<AiValidationProposal> {
        val prompt = buildGeminiPrompt(detail, findings)
        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            }))
            put("generationConfig", JSONObject().apply {
                put("responseMimeType", "application/json")
                put("temperature", 0.2)
            })
        }
        val connection = (URL(GEMINI_ENDPOINT).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("x-goog-api-key", apiKey)
        }
        val responseText = try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            if (connection.responseCode !in 200..299) error("Gemini HTTP ${connection.responseCode}")
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
        return parseGeminiValidationResponse(responseText)
    }

    internal fun parseGeminiValidationResponse(responseText: String): List<AiValidationProposal> {
        val root = JSONObject(responseText)
        val rawJsonText = root.optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?.optJSONObject(0)
            ?.optString("text")
            ?.trim()
            ?.removePrefix("```json")
            ?.removePrefix("```")
            ?.removeSuffix("```")
            ?.trim()
            ?: return emptyList()
        val parsed = runCatching { JSONObject(rawJsonText) }.getOrNull() ?: return emptyList()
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
            AiValidationProposal(
                headline = headline,
                reasoning = reasoning,
                confidence = confidence,
                sourceName = obj.optString("sourceName").ifBlank { "Gemini Research" },
                sourceUrl = obj.optString("sourceUrl"),
                imageUrl = obj.optString("imageUrl").takeIf { it.startsWith("https://") },
                proposedChanges = changes,
            )
        }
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
