package dev.draftingroom5.genealogy

import java.util.ArrayDeque
import kotlin.math.abs

internal data class RelationshipStep(
    val personId: String,
    val personName: String,
    val edgeLabel: String,
    val lifespan: String = "",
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

    private fun specificEdgeLabel(rawEdge: String, person: GenealogyPerson): String = when (rawEdge) {
        "Home" -> "You"
        "Parent" -> when (person.sex) {
            "M" -> "Father"
            "F" -> "Mother"
            else -> "Parent"
        }
        "Child" -> when (person.sex) {
            "M" -> "Son"
            "F" -> "Daughter"
            else -> "Child"
        }
        "Spouse" -> when (person.sex) {
            "M" -> "Husband"
            "F" -> "Wife"
            else -> "Spouse"
        }
        else -> rawEdge
    }

    private fun stepLifespan(person: GenealogyPerson): String =
        if (person.birthYear != null || person.deathYear != null) person.lifespanLabel else ""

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
                steps = listOf(RelationshipStep(home.id, home.fullName, "You", stepLifespan(home))),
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
                val rawEdge = when {
                    idx == 0 -> "Home"
                    idx <= upHome.depth -> "Parent"
                    else -> "Child"
                }
                RelationshipStep(p.id, p.fullName, specificEdgeLabel(rawEdge, p), stepLifespan(p))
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
                        getPerson(n.id)?.let { RelationshipStep(it.id, it.fullName, specificEdgeLabel(n.edge, it), stepLifespan(it)) }
                    }
                    val stepCount = chain.size - 1
                    val stepWord = if (stepCount == 1) "step" else "steps"
                    val label = when {
                        chain.size == 2 && chain[1].edge == "Spouse" -> "Spouse"
                        chain.any { it.edge == "Spouse" } -> "Relative by Marriage ($stepCount $stepWord)"
                        else -> "Connected ($stepCount $stepWord)"
                    }
                    return RelationshipResult(label, steps, stepCount)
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
            .replace(Regex("(?<=^|[\\s,])!st\\b", RegexOption.IGNORE_CASE), "1st")
            .replace(Regex("(?<=^|[\\s,])@nd\\b", RegexOption.IGNORE_CASE), "2nd")
            .replace(Regex("(?<=^|[\\s,])#rd\\b", RegexOption.IGNORE_CASE), "3rd")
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
    internal fun cleanNoteText(raw: String): String {
        if (raw.isBlank()) return raw.trim()
        // Normalize line endings, non-breaking spaces, and tabs
        var normalized = raw
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace('\u00A0', ' ')
            .replace('\t', ' ')
        // Rejoin soft-hyphenated GEDCOM line wraps (e.g. "Car-\nroll" -> "Carroll")
        normalized = Regex("([a-z])-\\s*\\n\\s*([a-z])").replace(normalized, "$1$2")

        // Split into raw paragraphs on blank lines (one or more empty/whitespace-only lines)
        val rawParagraphs = normalized.split(Regex("\\n[ \\t]*\\n+"))
        val cleanedParagraphs = rawParagraphs.mapNotNull { para ->
            val lines = para.lines()
                .map { it.trim().replace(Regex(" {2,}"), " ") }
                .filter { it.isNotEmpty() }
            if (lines.isEmpty()) return@mapNotNull null

            val merged = mutableListOf<String>()
            for (line in lines) {
                if (merged.isEmpty()) {
                    merged.add(line)
                    continue
                }
                val prev = merged.last()
                val isListOrHeader = line.startsWith("- ") || line.startsWith("* ") || line.startsWith("• ") ||
                    Regex("^\\d+[.)]\\s+").containsMatchIn(line) ||
                    line.startsWith("http://", ignoreCase = true) || line.startsWith("https://", ignoreCase = true) ||
                    Regex("^[A-Za-z][A-Za-z0-9 /&-]{1,28}:\\s").containsMatchIn(line)
                val prevIsHeaderOrList = prev.endsWith(":") ||
                    prev.startsWith("- ") || prev.startsWith("* ") || prev.startsWith("• ") ||
                    prev.startsWith("http://", ignoreCase = true) || prev.startsWith("https://", ignoreCase = true)
                val startsLower = line.firstOrNull()?.isLowerCase() == true
                val prevEndsSentence = prev.endsWith(".") || prev.endsWith("!") || prev.endsWith("?") || prev.endsWith(";") || prev.endsWith("\"")

                val shouldJoin = !isListOrHeader && !prevIsHeaderOrList && (startsLower || !prevEndsSentence)
                if (shouldJoin) {
                    merged[merged.lastIndex] = "$prev $line"
                } else {
                    merged.add(line)
                }
            }
            merged.joinToString("\n") { l ->
                l.replace(Regex(" {2,}"), " ")
                    .replace(Regex("\\s+([,.;:!?])"), "$1")
                    .trim()
            }
        }
        return cleanedParagraphs.joinToString("\n\n").trim()
    }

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

    internal data class PedigreeOriginSummary(
        val originPercentages: List<Pair<String, Double>>,
        val knownNonUsCoveragePct: Double,
        val directAncestorCount: Int,
        val maxGenerationFound: Int,
        val sampleImmigrants: List<String>,
    )

    private val US_STATE_NAMES = setOf(
        "alabama", "alaska", "arizona", "arkansas", "california", "colorado", "connecticut",
        "delaware", "florida", "georgia", "hawaii", "idaho", "illinois", "indiana", "iowa",
        "kansas", "kentucky", "louisiana", "maine", "maryland", "massachusetts", "michigan",
        "minnesota", "mississippi", "missouri", "montana", "nebraska", "nevada", "new hampshire",
        "new jersey", "new mexico", "new york", "north carolina", "north dakota", "ohio",
        "oklahoma", "oregon", "pennsylvania", "rhode island", "south carolina", "south dakota",
        "tennessee", "texas", "utah", "vermont", "virginia", "washington", "west virginia",
        "wisconsin", "wyoming", "district of columbia", "united states", "usa", "u.s.a.",
        "united states of america", "indina", "illnois", "pennsylvannia", "califonia",
    )

    private val US_STATE_ABBREVS = setOf(
        "al", "ak", "az", "ar", "ca", "co", "ct", "de", "fl", "ga", "hi", "id", "il", "in", "ia",
        "ks", "ky", "la", "me", "md", "ma", "mi", "mn", "ms", "mo", "mt", "ne", "nv", "nh", "nj",
        "nm", "ny", "nc", "nd", "oh", "ok", "or", "pa", "ri", "sc", "sd", "tn", "tx", "ut", "vt",
        "va", "wa", "wv", "wi", "wy", "dc", "us", "usa",
    )

    private val INDIGENOUS_PLACE_TOKENS = listOf(
        "indian territory", "cherokee", "shawnee", "miami nation", "choctaw", "chickasaw",
        "creek nation", "seminole", "iroquois", "mohawk", "sioux", "navajo", "apache",
        "potawatomi", "powhatan", "lenape", "chippewa", "ojibwe", "reservation", "native american",
    )

    private val COUNTRY_MATCHERS: List<Pair<List<String>, String>> = listOf(
        listOf("england", "yorkshire", "lancashire", "kent, eng", "devon", "cornwall", "somerset", "suffolk", "norfolk", "essex", "sussex", "surrey", "london", "cheshire", "derbyshire", "gloucestershire", "hampshire", "lincolnshire", "warwickshire", "wiltshire", "dorset", "leicestershire", "nottinghamshire", "shropshire", "staffordshire", "worcestershire", "berkshire", "buckinghamshire", "cambridgeshire", "cumberland", "durham", "herefordshire", "hertfordshire", "northamptonshire", "northumberland", "oxfordshire", "westmorland", "bedfordshire") to "England",
        listOf("scotland", "aberdeen", "edinburgh", "glasgow", "ayrshire", "lanarkshire", "perthshire", "fife", "argyll", "inverness", "midlothian", "renfrewshire", "stirlingshire") to "Scotland",
        listOf("ireland", "eire", "ulster", "antrim", "armagh", "cork", "donegal", "down, ire", "dublin", "galway", "kerry", "londonderry", "mayo", "tyrone", "tipperary", "waterford") to "Ireland",
        listOf("wales", "glamorgan", "monmouthshire", "carmarthen", "pembroke", "cardiff", "caernarvon", "denbigh") to "Wales",
        listOf("germany", "deutschland", "prussia", "preussen", "bavaria", "bayern", "baden", "wurttemberg", "württemberg", "hesse", "hessen", "palatinate", "pfalz", "saxony", "sachsen", "hanover", "hannover", "westphalia", "rhineland", "alsace-lorraine", "brandenburg", "mecklenburg", "pomerania", "silesia", "thuringia", "holstein", "schleswig") to "Germany",
        listOf("france", "normandy", "normandie", "brittany", "alsace", "lorraine", "picardy", "aquitaine", "paris", "burgundy", "champagne", "poitou") to "France",
        listOf("switzerland", "schweiz", "suisse", "bern", "zurich", "zürich", "basel", "aargau", "geneva") to "Switzerland",
        listOf("netherlands", "holland", "dutch", "utrecht", "gelderland", "friesland", "zeeland", "amsterdam") to "Netherlands",
        listOf("belgium", "flanders", "wallonia", "brabant", "antwerp") to "Belgium",
        listOf("norway", "norge", "oslo", "bergen", "akershus", "oppland", "hedmark", "rogaland", "telemark") to "Norway",
        listOf("sweden", "sverige", "stockholm", "gothenburg", "skane", "smaland", "varmland", "ostergotland") to "Sweden",
        listOf("denmark", "danmark", "copenhagen", "jutland", "zealand") to "Denmark",
        listOf("italy", "italia", "sicily", "sicilia", "napoli", "naples", "calabria", "campania", "lombardy", "piedmont", "veneto", "tuscany") to "Italy",
        listOf("poland", "polska", "galicia", "krakow", "warsaw", "poznan") to "Poland",
        listOf("austria", "österreich", "vienna", "tyrol", "bohemia", "moravia", "czech", "czechoslovakia", "slovakia", "hungary") to "Austria / Central Europe",
        listOf("spain", "españa", "castile", "andalusia", "catalonia", "portugal", "azores") to "Spain / Portugal",
        listOf("russia", "ukraine", "belarus", "lithuania", "latvia", "estonia", "finland") to "Eastern Europe / Nordic",
        listOf("mexico", "méxico", "jalisco", "chihuahua", "sonora", "nuevo leon", "puerto rico", "cuba") to "Mexico / Latin America",
        listOf("canada", "ontario", "quebec", "québec", "nova scotia", "new brunswick", "acadia", "acadie", "manitoba", "alberta", "british columbia", "saskatchewan", "newfoundland", "prince edward island") to "Canada",
        listOf("united kingdom", "great britain", "britain", "uk") to "United Kingdom",
    )

    internal fun normalizeOriginCountry(place: String): String? {
        val raw = place.trim()
        if (raw.isBlank()) return null
        val lower = raw.lowercase()
        if (INDIGENOUS_PLACE_TOKENS.any { lower.contains(it) }) {
            return "Native American / Indigenous"
        }
        val segments = lower.split(',', ';').map { it.trim().trimEnd('.') }.filter { it.isNotEmpty() }
        // Check trailing segments first so "London, Ohio, USA" resolves to United States, not England
        val last = segments.lastOrNull().orEmpty()
        val secondLast = segments.getOrNull(segments.size - 2).orEmpty()
        if (last in US_STATE_NAMES || last in US_STATE_ABBREVS ||
            (last == "british colonial america" || last == "colonial america" || secondLast in US_STATE_NAMES)
        ) {
            return "United States"
        }
        for ((tokens, country) in COUNTRY_MATCHERS) {
            if (tokens.any { tok -> segments.any { seg -> seg == tok || seg.contains(tok) } }) {
                return country
            }
        }
        if (segments.any { it in US_STATE_NAMES }) return "United States"
        return null
    }

    /**
     * Walks direct ancestors of [homeId] up to [maxGenerations] and computes genetic branch weights
     * (`1 / 2^gen`) to the earliest non-US ancestral origin along each line.
     */
    internal fun computePedigreeOrigins(
        homeId: String,
        getPerson: (String) -> GenealogyPerson?,
        getParents: (String) -> List<Pair<String, String>>,
        maxGenerations: Int = 10,
    ): PedigreeOriginSummary {
        val weights = LinkedHashMap<String, Double>()
        val uniqueAncestors = HashSet<String>()
        val immigrants = mutableListOf<Pair<Int, String>>()
        var maxGenFound = 0

        fun walk(personId: String, gen: Int, weight: Double, ancestorPath: Set<String>) {
            val parents = getParents(personId).take(2)
            if (parents.isEmpty()) {
                val p = getPerson(personId)
                val origin = p?.let { normalizeOriginCountry(it.birthPlace.ifBlank { it.deathPlace }) }
                val bucket = when {
                    origin == null -> "Unknown"
                    origin == "United States" -> "United States (earlier origin not recorded)"
                    else -> origin
                }
                weights[bucket] = (weights[bucket] ?: 0.0) + weight
                return
            }
            val nextGen = gen + 1
            val childWeight = weight / 2.0
            // If only 1 parent is recorded, the missing parent's half goes to Unknown
            if (parents.size == 1) {
                weights["Unknown"] = (weights["Unknown"] ?: 0.0) + childWeight
            }
            for ((parentId, _) in parents) {
                if (parentId in ancestorPath) {
                    weights["Unknown"] = (weights["Unknown"] ?: 0.0) + childWeight
                    continue
                }
                uniqueAncestors.add(parentId)
                if (nextGen > maxGenFound) maxGenFound = nextGen
                val parent = getPerson(parentId)
                val origin = parent?.let { normalizeOriginCountry(it.birthPlace.ifBlank { it.deathPlace }) }
                if (origin != null && origin != "United States") {
                    weights[origin] = (weights[origin] ?: 0.0) + childWeight
                    if (immigrants.size < 40) {
                        val place = parent.birthPlace.ifBlank { parent.deathPlace }
                        immigrants.add(nextGen to "Gen $nextGen · ${parent.fullName} (${parent.lifespanLabel}, $place) → $origin")
                    }
                } else if (nextGen >= maxGenerations) {
                    val bucket = if (origin == "United States") "United States (earlier origin not recorded)" else "Unknown"
                    weights[bucket] = (weights[bucket] ?: 0.0) + childWeight
                } else {
                    walk(parentId, nextGen, childWeight, ancestorPath + parentId)
                }
            }
        }

        walk(homeId, gen = 0, weight = 100.0, ancestorPath = setOf(homeId))

        val sorted = weights.entries
            .filter { it.value >= 0.05 }
            .sortedByDescending { it.value }
            .map { it.key to it.value }
        val nonUsCoverage = sorted
            .filter { it.first != "Unknown" && !it.first.startsWith("United States") }
            .sumOf { it.second }

        return PedigreeOriginSummary(
            originPercentages = sorted,
            knownNonUsCoveragePct = nonUsCoverage,
            directAncestorCount = uniqueAncestors.size,
            maxGenerationFound = maxGenFound,
            sampleImmigrants = immigrants.sortedBy { it.first }.map { it.second }.distinct().take(20),
        )
    }

    private val QUESTION_STOP_WORDS = setOf(
        "which", "what", "who", "where", "when", "why", "how", "are", "is", "was", "were",
        "am", "do", "does", "did", "can", "could", "would", "should", "have", "has", "had",
        "my", "me", "i", "our", "of", "the", "a", "an", "in", "on", "at", "to", "from", "for",
        "with", "about", "by", "and", "or", "etc", "like", "that", "this", "these", "those",
        "any", "all", "some", "many", "much", "percent", "percentage", "percentages", "things",
        "ancestor", "ancestors", "ascestor", "ascestors", "relative", "relatives", "family",
        "tree", "people", "person", "nationality", "nationalities", "heritage", "ethnicity",
        "ethnicities", "origin", "origins", "tell", "show", "list", "find",
    )

    internal fun expandQuestionKeywords(question: String): List<String> {
        val lower = question.lowercase()
        val rawTokens = lower.replace(Regex("[^a-z0-9\\s]"), " ")
            .split(Regex("\\s+"))
            .map { it.trim() }
            .filter { it.length >= 3 && it !in QUESTION_STOP_WORDS }
            .map { if (it.endsWith("s") && it.length > 4) it.dropLast(1) else it }
            .distinct()

        val expanded = LinkedHashSet<String>(rawTokens)
        if (lower.contains("native") || lower.contains("indian") || lower.contains("indigenous") || lower.contains("tribe")) {
            expanded.addAll(
                listOf(
                    "native", "indian", "cherokee", "shawnee", "miami", "delaware", "iroquois",
                    "mohawk", "sioux", "choctaw", "chickasaw", "creek", "potawatomi", "powhatan",
                    "lenape", "tribe", "tribal", "indigenous", "reservation", "dawes",
                ),
            )
        }
        if (lower.contains("civil war") || lower.contains("military") || lower.contains("soldier") || lower.contains("war")) {
            expanded.addAll(listOf("war", "regiment", "infantry", "cavalry", "soldier", "veteran", "confederate", "union", "revolutionary", "pension"))
        }
        if (lower.contains("mayflower") || lower.contains("pilgrim")) {
            expanded.addAll(listOf("mayflower", "plymouth", "pilgrim"))
        }
        if (lower.contains("immigra") || lower.contains("ship") || lower.contains("arrived")) {
            expanded.addAll(listOf("immigrated", "emigrated", "ship", "arrived", "passenger", "ellis"))
        }
        if (lower.contains("royalty") || lower.contains("royal") || lower.contains("king") || lower.contains("queen")) {
            expanded.addAll(listOf("king", "queen", "duke", "earl", "baron", "sir", "lord", "lady", "princess", "prince"))
        }
        return expanded.take(22)
    }

    internal fun looksLikeTreeQuestion(query: String): Boolean {
        val trimmed = query.trim()
        if (trimmed.length < 4) return false
        if (trimmed.endsWith("?")) return true
        val lower = trimmed.lowercase()
        val starters = listOf(
            "who ", "which ", "what ", "where ", "when ", "why ", "how ",
            "are ", "is ", "do ", "did ", "can ", "any ", "list ", "tell ", "show ", "find ",
        )
        if (starters.any { lower.startsWith(it) }) return true
        return trimmed.split(Regex("\\s+")).size >= 4
    }
}
