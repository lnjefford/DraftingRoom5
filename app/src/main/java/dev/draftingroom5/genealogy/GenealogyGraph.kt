package dev.draftingroom5.genealogy

import java.util.ArrayDeque
import kotlin.math.abs

internal data class RelationshipStep(
    val personId: String,
    val personName: String,
    val edgeLabel: String,
)

internal data class RelationshipResult(
    val label: String,
    val steps: List<RelationshipStep>,
    val distance: Int,
)

internal data class AuditConflict(
    val personId: String,
    val personName: String,
    val headline: String,
    val reasoning: String,
    val confidence: Int,
)

internal data class DuplicateCandidate(
    val primaryId: String,
    val primaryName: String,
    val secondaryId: String,
    val secondaryName: String,
    val confidence: Int,
    val reasoning: String,
)

internal object GenealogyGraph {

    /**
     * Bidirectional/bounded BFS relationship finder from homeId to targetId.
     * Computes both the human-readable genealogical relationship label and the step-by-step path.
     */
    fun findRelationship(
        homeId: String,
        targetId: String,
        getPerson: (String) -> GenealogyPerson?,
        getParents: (String) -> List<Pair<String, String>>, // (parentId, "FATHER"|"MOTHER"|"PARENT")
        getChildren: (String) -> List<String>,
        getSpouses: (String) -> List<String>,
        maxDepth: Int = 10,
    ): RelationshipResult? {
        val home = getPerson(homeId) ?: return null
        if (homeId == targetId) {
            return RelationshipResult(
                label = "You (Home)",
                steps = listOf(RelationshipStep(home.id, home.fullName, "Home")),
                distance = 0,
            )
        }
        val target = getPerson(targetId) ?: return null

        // First try blood-relation LCA (lowest common ancestor) up to 8 generations for exact cousin/great-grandparent labels.
        val homeAncestors = collectAncestors(homeId, getParents, maxGen = 8)
        val targetAncestors = collectAncestors(targetId, getParents, maxGen = 8)
        var bestLca: String? = null
        var bestScore = Int.MAX_VALUE
        for ((ancId, upHome) in homeAncestors) {
            val upTarget = targetAncestors[ancId] ?: continue
            val total = upHome.depth + upTarget.depth
            if (total < bestScore) {
                bestScore = total
                bestLca = ancId
            }
        }
        if (bestLca != null) {
            val upHome = homeAncestors.getValue(bestLca)
            val upTarget = targetAncestors.getValue(bestLca)
            val label = bloodRelationLabel(
                upFromHome = upHome.depth,
                upFromTarget = upTarget.depth,
                targetSex = target.sex,
                firstSide = upHome.firstSide,
            )
            val pathIds = upHome.path + upTarget.path.dropLast(1).reversed()
            val steps = pathIds.mapIndexedNotNull { idx, id ->
                val p = getPerson(id) ?: return@mapIndexedNotNull null
                val edge = when {
                    idx == 0 -> "Home"
                    idx <= upHome.depth -> "Parent"
                    else -> "Child"
                }
                RelationshipStep(p.id, p.fullName, edge)
            }
            return RelationshipResult(label, steps, bestScore)
        }

        // Fall back to bounded general graph BFS (includes spouses & in-laws).
        data class Node(val id: String, val depth: Int, val parent: Node?, val edge: String)
        val visited = HashSet<String>().apply { add(homeId) }
        val queue = ArrayDeque<Node>().apply { add(Node(homeId, 0, null, "Home")) }
        while (queue.isNotEmpty() && visited.size < 350) {
            val cur = queue.removeFirst()
            if (cur.depth >= maxDepth) continue
            val neighbors = buildList {
                getSpouses(cur.id).forEach { add(it to "Spouse") }
                getParents(cur.id).forEach { (pid, _) -> add(pid to "Parent") }
                getChildren(cur.id).forEach { add(it to "Child") }
            }
            for ((nextId, edge) in neighbors) {
                if (!visited.add(nextId)) continue
                val nextNode = Node(nextId, cur.depth + 1, cur, edge)
                if (nextId == targetId) {
                    val chain = mutableListOf<Node>()
                    var p: Node? = nextNode
                    while (p != null) { chain.add(p); p = p.parent }
                    chain.reverse()
                    val steps = chain.mapNotNull { n ->
                        getPerson(n.id)?.let { RelationshipStep(it.id, it.fullName, n.edge) }
                    }
                    val label = when {
                        chain.size == 2 && chain[1].edge == "Spouse" -> "Spouse"
                        chain.any { it.edge == "Spouse" } -> "Relative by Marriage (${chain.size - 1} steps)"
                        else -> "Connected (${chain.size - 1} steps)"
                    }
                    return RelationshipResult(label, steps, chain.size - 1)
                }
                queue.add(nextNode)
            }
        }
        return null
    }

    private data class AncestorInfo(val depth: Int, val path: List<String>, val firstSide: String?)

    private fun collectAncestors(
        startId: String,
        getParents: (String) -> List<Pair<String, String>>,
        maxGen: Int,
    ): Map<String, AncestorInfo> {
        val result = LinkedHashMap<String, AncestorInfo>()
        result[startId] = AncestorInfo(0, listOf(startId), null)
        val queue = ArrayDeque<String>().apply { add(startId) }
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            val info = result.getValue(cur)
            if (info.depth >= maxGen) continue
            for ((parentId, role) in getParents(cur)) {
                if (parentId in result) continue
                val side = info.firstSide ?: when (role) {
                    "FATHER" -> "Paternal"
                    "MOTHER" -> "Maternal"
                    else -> null
                }
                result[parentId] = AncestorInfo(info.depth + 1, info.path + parentId, side)
                queue.add(parentId)
            }
        }
        return result
    }

    internal fun bloodRelationLabel(
        upFromHome: Int,
        upFromTarget: Int,
        targetSex: String,
        firstSide: String? = null,
    ): String {
        val male = targetSex == "M"
        val female = targetSex == "F"
        val sidePrefix = if (firstSide != null && upFromHome >= 2 && upFromTarget == 0) "$firstSide " else ""
        return when {
            upFromHome == 0 && upFromTarget == 0 -> "You (Home)"
            upFromHome == 1 && upFromTarget == 0 -> if (male) "Father" else if (female) "Mother" else "Parent"
            upFromHome == 0 && upFromTarget == 1 -> if (male) "Son" else if (female) "Daughter" else "Child"
            upFromHome == 1 && upFromTarget == 1 -> if (male) "Brother" else if (female) "Sister" else "Sibling"
            upFromTarget == 0 -> {
                val base = if (male) "Grandfather" else if (female) "Grandmother" else "Grandparent"
                when (upFromHome) {
                    2 -> "$sidePrefix$base"
                    3 -> "${sidePrefix}Great-$base"
                    else -> "$sidePrefix${ordinal(upFromHome - 2)} Great-$base"
                }
            }
            upFromHome == 0 -> {
                val base = if (male) "Grandson" else if (female) "Granddaughter" else "Grandchild"
                when (upFromTarget) {
                    2 -> base
                    3 -> "Great-$base"
                    else -> "${ordinal(upFromTarget - 2)} Great-$base"
                }
            }
            upFromTarget == 1 -> {
                val base = if (male) "Uncle" else if (female) "Aunt" else "Aunt/Uncle"
                when (upFromHome) {
                    2 -> base
                    3 -> "Great-$base"
                    else -> "${ordinal(upFromHome - 2)} Great-$base"
                }
            }
            upFromHome == 1 -> {
                val base = if (male) "Nephew" else if (female) "Niece" else "Niece/Nephew"
                when (upFromTarget) {
                    2 -> base
                    3 -> "Great-$base"
                    else -> "${ordinal(upFromTarget - 2)} Great-$base"
                }
            }
            else -> {
                val degree = minOf(upFromHome, upFromTarget) - 1
                val removed = abs(upFromHome - upFromTarget)
                val removedSuffix = when (removed) {
                    0 -> ""
                    1 -> " Once Removed"
                    2 -> " Twice Removed"
                    else -> " ${removed}x Removed"
                }
                "${ordinal(degree)} Cousin$removedSuffix"
            }
        }
    }

    private fun ordinal(n: Int): String = when {
        n % 100 in 11..13 -> "${n}th"
        n % 10 == 1 -> "${n}st"
        n % 10 == 2 -> "${n}nd"
        n % 10 == 3 -> "${n}rd"
        else -> "${n}th"
    }

    /** Evaluates timeline & biological plausibility for a person given their parents and marriages. */
    fun auditPerson(
        person: GenealogyPerson,
        parents: List<GenealogyPerson>,
        marriageYears: List<Int>,
    ): List<AuditConflict> {
        val issues = mutableListOf<AuditConflict>()
        val b = person.birthYear
        val d = person.deathYear

        if (b != null && d != null) {
            if (d < b) {
                issues.add(
                    AuditConflict(
                        person.id, person.fullName,
                        "Death ($d) precedes birth ($b)",
                        "Recorded death year $d is earlier than birth year $b.",
                        98,
                    ),
                )
            } else if (d - b > 112) {
                issues.add(
                    AuditConflict(
                        person.id, person.fullName,
                        "Implausible lifespan (${d - b} years)",
                        "Birth ($b) to death ($d) spans ${d - b} years; check for a merged namesake or typo.",
                        90,
                    ),
                )
            }
        }

        if (b != null) {
            marriageYears.forEach { m ->
                if (m < b + 12) {
                    issues.add(
                        AuditConflict(
                            person.id, person.fullName,
                            "Marriage ($m) too early for birth ($b)",
                            "Recorded marriage in $m makes ${person.fullName} age ${m - b} at marriage.",
                            92,
                        ),
                    )
                }
            }
            parents.forEach { parent ->
                val pb = parent.birthYear
                val pd = parent.deathYear
                if (pb != null) {
                    val ageAtBirth = b - pb
                    if (ageAtBirth < 12) {
                        issues.add(
                            AuditConflict(
                                person.id, person.fullName,
                                "Born too close to parent ${parent.fullName}",
                                "${parent.fullName} (b. $pb) would have been $ageAtBirth when ${person.fullName} was born ($b).",
                                95,
                            ),
                        )
                    } else if ((parent.sex == "F" && ageAtBirth > 58) || (parent.sex != "F" && ageAtBirth > 80)) {
                        issues.add(
                            AuditConflict(
                                person.id, person.fullName,
                                "Parent ${parent.fullName} age $ageAtBirth at birth",
                                "${parent.fullName} (b. $pb) would have been $ageAtBirth when ${person.fullName} was born ($b).",
                                85,
                            ),
                        )
                    }
                }
                if (pd != null) {
                    val allowance = if (parent.sex == "F") 0 else 1
                    if (b > pd + allowance) {
                        issues.add(
                            AuditConflict(
                                person.id, person.fullName,
                                "Born ($b) after parent ${parent.fullName} died ($pd)",
                                "${person.fullName} is recorded born in $b, after parent ${parent.fullName}'s death in $pd.",
                                96,
                            ),
                        )
                    }
                }
            }
        }
        return issues
    }

    /** Scores two candidate people as potential duplicates (0..100). */
    fun scoreDuplicatePair(a: GenealogyPerson, b: GenealogyPerson): DuplicateCandidate? {
        if (a.id == b.id) return null
        if (a.surname.isBlank() || !a.surname.equals(b.surname, ignoreCase = true)) return null
        val ga = a.givenName.trim().lowercase()
        val gb = b.givenName.trim().lowercase()
        if (ga.isEmpty() || gb.isEmpty()) return null
        val firstA = ga.substringBefore(' ')
        val firstB = gb.substringBefore(' ')
        if (firstA != firstB) return null

        var score = 50
        val reasons = mutableListOf("Same surname and first name")

        if (ga == gb) {
            score += 12
        } else if (ga.startsWith(gb) || gb.startsWith(ga)) {
            score += 8
            reasons.add("Middle name/initial matches prefix")
        } else {
            return null // Different middle names -> unlikely duplicate
        }

        val ba = a.birthYear
        val bb = b.birthYear
        if (ba != null && bb != null) {
            val diff = abs(ba - bb)
            when {
                diff == 0 -> { score += 22; reasons.add("Exact birth year ($ba)") }
                diff <= 2 -> { score += 12; reasons.add("Birth years within $diff yr ($ba vs $bb)") }
                else -> return null
            }
        } else {
            return null // Require birth years on both to avoid false positives in 127k tree
        }

        val da = a.deathYear
        val db = b.deathYear
        if (da != null && db != null) {
            val diff = abs(da - db)
            if (diff == 0) { score += 12; reasons.add("Exact death year ($da)") }
            else if (diff > 3) return null
        }

        if (a.birthPlace.isNotBlank() && b.birthPlace.isNotBlank() &&
            (a.birthPlace.contains(b.birthPlace.substringBefore(','), ignoreCase = true) ||
                b.birthPlace.contains(a.birthPlace.substringBefore(','), ignoreCase = true))
        ) {
            score += 8
            reasons.add("Overlapping birthplace")
        }

        if (score < 76) return null
        return DuplicateCandidate(
            primaryId = a.id,
            primaryName = "${a.fullName} (${a.lifespanLabel})",
            secondaryId = b.id,
            secondaryName = "${b.fullName} (${b.lifespanLabel})",
            confidence = score.coerceAtMost(99),
            reasoning = reasons.joinToString(". ") + ".",
        )
    }

    private val COMMON_PLACE_TYPOS = listOf(
        Regex("\\bCemetary\\b", RegexOption.IGNORE_CASE) to "Cemetery",
        Regex("\\bCemetry\\b", RegexOption.IGNORE_CASE) to "Cemetery",
        Regex("\\bIndina\\b", RegexOption.IGNORE_CASE) to "Indiana",
        Regex("\\bIndaina\\b", RegexOption.IGNORE_CASE) to "Indiana",
        Regex("\\bIllnois\\b", RegexOption.IGNORE_CASE) to "Illinois",
        Regex("\\bIllinios\\b", RegexOption.IGNORE_CASE) to "Illinois",
        Regex("\\bCalifonia\\b", RegexOption.IGNORE_CASE) to "California",
        Regex("\\bPennsylvannia\\b", RegexOption.IGNORE_CASE) to "Pennsylvania",
        Regex("\\bUntied States\\b", RegexOption.IGNORE_CASE) to "United States",
        Regex("\\bUnites States\\b", RegexOption.IGNORE_CASE) to "United States",
        Regex("\\bCountty\\b", RegexOption.IGNORE_CASE) to "County",
    )

    private val COMMON_MONTH_TYPOS = listOf(
        Regex("\\bFEBUARY\\b", RegexOption.IGNORE_CASE) to "FEB",
        Regex("\\bSEPTMBER\\b", RegexOption.IGNORE_CASE) to "SEP",
        Regex("\\bOCOTBER\\b", RegexOption.IGNORE_CASE) to "OCT",
        Regex("\\bNOVMEBER\\b", RegexOption.IGNORE_CASE) to "NOV",
        Regex("\\bDECMEBER\\b", RegexOption.IGNORE_CASE) to "DEC",
    )

    internal fun cleanPlaceText(raw: String): String {
        if (raw.isBlank()) return raw
        var s = raw.trim()
            .replace(Regex("\\s+,"), ",")
            .replace(Regex(",{2,}"), ",")
            .replace(Regex(",([^\\s])"), ", $1")
            .replace(Regex("\\s{2,}"), " ")
            .trimEnd(',', ' ')
        for ((pattern, replacement) in COMMON_PLACE_TYPOS) {
            s = pattern.replace(s, replacement)
        }
        return s
    }

    internal fun cleanDateText(raw: String): String {
        if (raw.isBlank()) return raw
        var s = raw.trim().replace(Regex("\\s{2,}"), " ")
        for ((pattern, replacement) in COMMON_MONTH_TYPOS) {
            s = pattern.replace(s, replacement)
        }
        // Catch stray trailing letter immediately after a 4-digit year (e.g. "July 2010l")
        s = Regex("(\\b(?:1\\d{3}|20\\d{2}))[a-zA-Z]\\b").replace(s, "$1")
        return s
    }

    internal fun cleanNameCase(raw: String): String {
        val trimmed = raw.trim().replace(Regex("\\s{2,}"), " ")
        if (trimmed.length < 3) return trimmed
        val letters = trimmed.filter(Char::isLetter)
        if (letters.length >= 3 && letters.all(Char::isUpperCase)) {
            return trimmed.lowercase().split(' ').joinToString(" ") { part ->
                part.replaceFirstChar { it.uppercaseChar() }
            }
        }
        return trimmed
    }

    /** Detects obvious spelling/punctuation/casing typos on a person record for user sign-off. */
    fun auditPersonTypos(person: GenealogyPerson): Map<String, Pair<String, String>> {
        val fixes = LinkedHashMap<String, Pair<String, String>>()
        val cleanGiven = cleanNameCase(person.givenName)
        if (cleanGiven != person.givenName && cleanGiven.isNotBlank()) {
            fixes["givenName"] = person.givenName to cleanGiven
        }
        val cleanSurname = cleanNameCase(person.surname)
        if (cleanSurname != person.surname && cleanSurname.isNotBlank()) {
            fixes["surname"] = person.surname to cleanSurname
        }
        val cleanBirthPlace = cleanPlaceText(person.birthPlace)
        if (cleanBirthPlace != person.birthPlace && cleanBirthPlace.isNotBlank()) {
            fixes["birthPlace"] = person.birthPlace to cleanBirthPlace
        }
        val cleanDeathPlace = cleanPlaceText(person.deathPlace)
        if (cleanDeathPlace != person.deathPlace && cleanDeathPlace.isNotBlank()) {
            fixes["deathPlace"] = person.deathPlace to cleanDeathPlace
        }
        val cleanBurialPlace = cleanPlaceText(person.burialPlace)
        if (cleanBurialPlace != person.burialPlace && cleanBurialPlace.isNotBlank()) {
            fixes["burialPlace"] = person.burialPlace to cleanBurialPlace
        }
        val cleanBirthDate = cleanDateText(person.birthDate)
        if (cleanBirthDate != person.birthDate && cleanBirthDate.isNotBlank()) {
            fixes["birthDate"] = person.birthDate to cleanBirthDate
        }
        val cleanDeathDate = cleanDateText(person.deathDate)
        if (cleanDeathDate != person.deathDate && cleanDeathDate.isNotBlank()) {
            fixes["deathDate"] = person.deathDate to cleanDeathDate
        }
        return fixes
    }
}
