package dev.draftingroom5.genealogy

import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

internal interface GedcomRecordSink {
    fun onPerson(person: GenealogyPerson, events: List<GenealogyEvent>, notes: List<GenealogyNote>, media: List<GenealogyMedia>)
    fun onFamily(family: GenealogyFamily, events: List<GenealogyEvent>, notes: List<GenealogyNote>)
    fun onSource(source: GenealogySourceRecord)
    fun onPersonSourceLinks(personId: String, links: List<Pair<String, String>>) = Unit
    fun onExternalLink(link: ExternalLink) = Unit
    fun onSidecarMetadata(json: String) = Unit
}

internal data class GedcomImportSummary(
    val gedcomVersion: String,
    val personCount: Int,
    val familyCount: Int,
    val sourceCount: Int,
    val noteCount: Int,
    val mediaCount: Int,
    val extractedMediaFiles: Int = 0,
    val extractedSourceFiles: Int = 0,
)

/**
 * Streaming GEDCOM 5.5.1 and 7.0 parser supporting both plain .ged files and .gdz ZIP archives.
 * Processes records one at a time so 127k+ person trees import with constant memory overhead.
 */
internal object GedcomCodec {

    const val SIDECAR_ENTRY_NAME = "dr5-sync-metadata.json"

    fun importAuto(
        inputStream: InputStream,
        extractedMediaDir: File? = null,
        extractedSourcesDir: File? = null,
        sink: GedcomRecordSink,
        onProgress: (people: Int, families: Int) -> Unit = { _, _ -> },
    ): GedcomImportSummary {
        val buffered = BufferedInputStream(inputStream, 64 * 1024)
        buffered.mark(4)
        val header = ByteArray(4)
        val read = buffered.read(header)
        buffered.reset()
        val isZip = read >= 2 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
        return if (isZip) {
            importGdz(buffered, extractedMediaDir, extractedSourcesDir, sink, onProgress)
        } else {
            importGedcomStream(buffered, sink, onProgress)
        }
    }

    private fun importGdz(
        inputStream: InputStream,
        extractedMediaDir: File?,
        extractedSourcesDir: File?,
        sink: GedcomRecordSink,
        onProgress: (Int, Int) -> Unit,
    ): GedcomImportSummary {
        var extractedMediaCount = 0
        var extractedSourceCount = 0
        var tempGedFile: File? = null
        var sidecarJson: String? = null
        try {
            val zis = ZipInputStream(inputStream)
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val normalizedEntry = entry.name.replace('\\', '/').trimStart('/')
                    val safeName = extractFileName(normalizedEntry)
                    val isSourceEntry = normalizedEntry.startsWith("sources/", ignoreCase = true)
                    val isMediaEntry = normalizedEntry.startsWith("media/", ignoreCase = true)
                    if (safeName.equals("gedcom.ged", ignoreCase = true) || (!isSourceEntry && safeName.endsWith(".ged", ignoreCase = true))) {
                        val tmp = File.createTempFile("import-", ".ged")
                        tmp.outputStream().use { out -> zis.copyTo(out) }
                        tempGedFile = tmp
                    } else if (safeName.equals(SIDECAR_ENTRY_NAME, ignoreCase = true)) {
                        sidecarJson = zis.readBytes().toString(Charsets.UTF_8)
                    } else if (isSourceEntry && extractedSourcesDir != null && safeName.isNotBlank()) {
                        extractedSourcesDir.mkdirs()
                        val target = File(extractedSourcesDir, safeName)
                        if (target.canonicalPath.startsWith(extractedSourcesDir.canonicalPath)) {
                            target.outputStream().use { out -> zis.copyTo(out) }
                            extractedSourceCount++
                        }
                    } else if (extractedMediaDir != null && safeName.isNotBlank() && (isMediaEntry || isLikelyImage(safeName))) {
                        extractedMediaDir.mkdirs()
                        val target = File(extractedMediaDir, safeName)
                        if (target.canonicalPath.startsWith(extractedMediaDir.canonicalPath)) {
                            target.outputStream().use { out -> zis.copyTo(out) }
                            extractedMediaCount++
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
            val gedFile = tempGedFile ?: error("Archive does not contain a .ged file.")
            val summary = gedFile.inputStream().use { stream ->
                importGedcomStream(stream, sink, onProgress)
            }
            sidecarJson?.takeIf { it.isNotBlank() }?.let(sink::onSidecarMetadata)
            return summary.copy(
                extractedMediaFiles = extractedMediaCount,
                extractedSourceFiles = extractedSourceCount,
            )
        } finally {
            tempGedFile?.delete()
        }
    }

    private fun isLikelyImage(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp")
    }

    internal fun guessMimeTypeForFileName(name: String): String {
        val lower = name.lowercase(Locale.ROOT)
        return when {
            lower.endsWith(".html") || lower.endsWith(".htm") -> "text/html"
            lower.endsWith(".pdf") -> "application/pdf"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".json") -> "application/json"
            else -> "text/plain"
        }
    }

    fun importGedcomStream(
        inputStream: InputStream,
        sink: GedcomRecordSink,
        onProgress: (people: Int, families: Int) -> Unit = { _, _ -> },
    ): GedcomImportSummary {
        val reader = BufferedReader(InputStreamReader(inputStream, Charsets.UTF_8), 64 * 1024)
        var detectedVersion = "5.5.1"
        var people = 0
        var families = 0
        var sources = 0
        var notes = 0
        var media = 0

        var recordType = ""
        var recordId = ""
        val lines = ArrayList<GedLine>(64)

        fun flushRecord() {
            if (recordType.isEmpty()) return
            when (recordType) {
                "HEAD" -> {
                    for (i in lines.indices) {
                        if (lines[i].level == 1 && lines[i].tag == "GEDC") {
                            for (j in i + 1 until lines.size) {
                                if (lines[j].level <= 1) break
                                if (lines[j].level == 2 && lines[j].tag == "VERS" && lines[j].value.isNotBlank()) {
                                    detectedVersion = lines[j].value.trim()
                                }
                            }
                        }
                    }
                }
                "INDI" -> {
                    val bundle = buildPerson(recordId, lines)
                    sink.onPerson(bundle.person, bundle.events, bundle.notes, bundle.media)
                    if (bundle.sourceLinks.isNotEmpty()) sink.onPersonSourceLinks(bundle.person.id, bundle.sourceLinks)
                    bundle.externalLinks.forEach(sink::onExternalLink)
                    people++
                    notes += bundle.notes.size
                    media += bundle.media.size
                    if (people % 1000 == 0) onProgress(people, families)
                }
                "FAM" -> {
                    val (family, evts, nts) = buildFamily(recordId, lines)
                    sink.onFamily(family, evts, nts)
                    families++
                    notes += nts.size
                    if (families % 1000 == 0) onProgress(people, families)
                }
                "SOUR" -> {
                    sink.onSource(buildSource(recordId, lines))
                    sources++
                }
            }
            lines.clear()
        }

        var firstLine = true
        while (true) {
            var rawLine = reader.readLine() ?: break
            if (firstLine) {
                firstLine = false
                if (rawLine.startsWith("\uFEFF")) rawLine = rawLine.substring(1)
            }
            val parsed = parseLine(rawLine) ?: continue
            if (parsed.level == 0) {
                flushRecord()
                if (parsed.xref != null) {
                    recordId = parsed.xref
                    recordType = parsed.tag
                } else {
                    recordId = ""
                    recordType = parsed.tag
                }
            } else if (recordType.isNotEmpty()) {
                lines.add(parsed)
            }
        }
        flushRecord()
        onProgress(people, families)
        return GedcomImportSummary(detectedVersion, people, families, sources, notes, media)
    }

    private data class GedLine(val level: Int, val xref: String?, val tag: String, val value: String)

    private fun parseLine(raw: String): GedLine? {
        val trimmed = raw.trimStart()
        if (trimmed.isEmpty()) return null
        val firstSpace = trimmed.indexOf(' ')
        if (firstSpace <= 0) return null
        val level = trimmed.substring(0, firstSpace).toIntOrNull() ?: return null
        val rest = trimmed.substring(firstSpace + 1).trimStart()
        if (rest.isEmpty()) return null
        return if (rest.startsWith("@")) {
            val secondSpace = rest.indexOf(' ')
            if (secondSpace <= 1) return null
            val xref = rest.substring(0, secondSpace)
            val afterXref = rest.substring(secondSpace + 1).trimStart()
            val thirdSpace = afterXref.indexOf(' ')
            val tag = if (thirdSpace < 0) afterXref else afterXref.substring(0, thirdSpace)
            val value = if (thirdSpace < 0) "" else unescapeGedcomValue(afterXref.substring(thirdSpace + 1))
            GedLine(level, xref, tag.uppercase(Locale.ROOT), value)
        } else {
            val secondSpace = rest.indexOf(' ')
            val tag = if (secondSpace < 0) rest else rest.substring(0, secondSpace)
            val value = if (secondSpace < 0) "" else unescapeGedcomValue(rest.substring(secondSpace + 1))
            GedLine(level, null, tag.uppercase(Locale.ROOT), value)
        }
    }

    private fun unescapeGedcomValue(value: String): String =
        if (value.startsWith("@@")) value.substring(1) else value

    private fun collectText(lines: List<GedLine>, startIndex: Int, baseLevel: Int): Pair<String, Int> {
        val sb = StringBuilder(lines[startIndex].value)
        var i = startIndex + 1
        while (i < lines.size && lines[i].level > baseLevel) {
            val child = lines[i]
            if (child.level == baseLevel + 1) {
                when (child.tag) {
                    "CONT" -> sb.append('\n').append(child.value)
                    "CONC" -> sb.append(child.value)
                }
            }
            i++
        }
        return sb.toString().trim() to i
    }

    private fun extractChildSource(lines: List<GedLine>, startExclusive: Int, endExclusive: Int, sourLevel: Int): Pair<String, String> {
        var sourceId = ""
        var attribution = ""
        var k = startExclusive
        while (k < endExclusive) {
            if (lines[k].level == sourLevel && lines[k].tag == "SOUR") {
                val raw = lines[k].value.trim()
                if (raw.startsWith("@") && raw.endsWith("@")) {
                    if (sourceId.isEmpty()) sourceId = raw
                } else if (raw.isNotBlank() && attribution.isEmpty()) {
                    attribution = raw
                }
                var m = k + 1
                while (m < endExclusive && lines[m].level > sourLevel) {
                    if (lines[m].level == sourLevel + 1 && lines[m].tag == "PAGE" && lines[m].value.isNotBlank() && attribution.isEmpty()) {
                        attribution = lines[m].value.trim()
                    }
                    m++
                }
                k = m
            } else {
                k++
            }
        }
        return sourceId to attribution
    }

    private data class PersonBundle(
        val person: GenealogyPerson,
        val events: List<GenealogyEvent>,
        val notes: List<GenealogyNote>,
        val media: List<GenealogyMedia>,
        val sourceLinks: List<Pair<String, String>>,
        val externalLinks: List<ExternalLink> = emptyList(),
    )

    private fun buildPerson(id: String, lines: List<GedLine>): PersonBundle {
        var rawName = ""
        var suffix = ""
        var aka = ""
        var sex = "U"
        var birthDate = ""
        var birthPlace = ""
        var deathDate = ""
        var deathPlace = ""
        var burialDate = ""
        var burialPlace = ""

        val events = mutableListOf<GenealogyEvent>()
        val notes = mutableListOf<GenealogyNote>()
        val media = mutableListOf<GenealogyMedia>()
        val sourceLinks = mutableListOf<Pair<String, String>>()
        val externalLinks = mutableListOf<ExternalLink>()

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.level != 1) {
                i++
                continue
            }
            when (line.tag) {
                "NAME" -> {
                    if (rawName.isEmpty()) rawName = line.value
                    var j = i + 1
                    while (j < lines.size && lines[j].level > 1) {
                        if (lines[j].level == 2) {
                            when (lines[j].tag) {
                                "NSFX" -> if (suffix.isEmpty()) suffix = lines[j].value.trim()
                                "_AKA", "NICK" -> if (aka.isEmpty()) aka = lines[j].value.trim()
                            }
                        }
                        j++
                    }
                    i = j
                }
                "SEX" -> {
                    sex = line.value.trim().uppercase(Locale.ROOT).take(1).ifBlank { "U" }
                    i++
                }
                "TITL" -> {
                    if (suffix.isEmpty() && line.value.isNotBlank()) suffix = line.value.trim()
                    i++
                }
                "NOTE" -> {
                    val (text, next) = collectText(lines, i, 1)
                    val (srcId, attr) = extractChildSource(lines, i + 1, next, sourLevel = 2)
                    if (text.isNotBlank()) {
                        notes.add(GenealogyNote(ownerId = id, text = text, attribution = attr, sourceId = srcId))
                    }
                    i = next
                }
                "SOUR" -> {
                    val rawSid = line.value.trim()
                    var detail = ""
                    var j = i + 1
                    while (j < lines.size && lines[j].level > 1) {
                        if (lines[j].level == 2 && lines[j].tag == "PAGE" && detail.isEmpty()) {
                            detail = lines[j].value.trim()
                        }
                        j++
                    }
                    if (rawSid.startsWith("@") && rawSid.endsWith("@") && rawSid.length >= 3) {
                        sourceLinks.add(rawSid to detail)
                    }
                    i = j
                }
                "OBJE" -> {
                    var filePath = ""
                    var title = ""
                    var noteText = ""
                    var sourceUrl = ""
                    var isPrimary = false
                    var j = i + 1
                    while (j < lines.size && lines[j].level > 1) {
                        if (lines[j].level == 2) {
                            when (lines[j].tag) {
                                "FILE" -> filePath = lines[j].value.trim()
                                "TITL" -> title = lines[j].value.trim()
                                "WWW" -> sourceUrl = lines[j].value.trim()
                                "_PRIM" -> isPrimary = lines[j].value.trim().equals("Y", ignoreCase = true)
                                "NOTE" -> {
                                    val (txt, afterNote) = collectText(lines, j, 2)
                                    noteText = txt
                                    j = afterNote
                                    continue
                                }
                            }
                        }
                        j++
                    }
                    if (filePath.isNotBlank() || title.isNotBlank()) {
                        media.add(
                            GenealogyMedia(
                                ownerId = id,
                                filePath = filePath,
                                fileName = extractFileName(filePath),
                                title = title,
                                note = noteText,
                                isPrimary = isPrimary,
                                sourceUrl = sourceUrl,
                            ),
                        )
                    }
                    i = j
                }
                "BIRT", "CHR", "BAPM", "DEAT", "BURI", "RESI", "EVEN", "OCCU", "EDUC", "CENS", "IMMI", "EMIG", "NATU", "PROB", "WILL", "RETI" -> {
                    var dateRaw = ""
                    var place = ""
                    var desc = line.value.trim()
                    var customType = ""
                    var j = i + 1
                    while (j < lines.size && lines[j].level > 1) {
                        if (lines[j].level == 2) {
                            when (lines[j].tag) {
                                "DATE" -> dateRaw = lines[j].value.trim()
                                "PLAC" -> place = lines[j].value.trim()
                                "TYPE" -> customType = lines[j].value.trim()
                                "NOTE" -> {
                                    val (txt, afterNote) = collectText(lines, j, 2)
                                    if (desc.isEmpty()) desc = txt
                                    j = afterNote
                                    continue
                                }
                            }
                        }
                        j++
                    }
                    val (evSourceId, evAttr) = extractChildSource(lines, i + 1, j, sourLevel = 2)
                    val parsedDate = parseGedcomDate(dateRaw)
                    when (line.tag) {
                        "BIRT" -> {
                            if (birthDate.isEmpty()) birthDate = dateRaw
                            if (birthPlace.isEmpty()) birthPlace = place
                        }
                        "DEAT" -> {
                            if (deathDate.isEmpty()) deathDate = dateRaw
                            if (deathPlace.isEmpty()) deathPlace = place
                        }
                        "BURI" -> {
                            if (burialDate.isEmpty()) burialDate = dateRaw
                            if (burialPlace.isEmpty()) burialPlace = place
                        }
                    }
                    val label = customType.ifBlank { eventLabelForTag(line.tag) }
                    if (dateRaw.isNotBlank() || place.isNotBlank() || desc.isNotBlank() || line.tag in setOf("BIRT", "DEAT", "BURI")) {
                        events.add(
                            GenealogyEvent(
                                personId = id,
                                tag = line.tag,
                                label = label,
                                dateRaw = dateRaw,
                                year = parsedDate.year,
                                month = parsedDate.month,
                                day = parsedDate.day,
                                place = place,
                                description = desc,
                                attribution = evAttr,
                                sourceId = evSourceId,
                            ),
                        )
                    }
                    i = j
                }
                "_FSFTID" -> {
                    val pid = line.value.trim().uppercase(Locale.ROOT)
                    if (pid.isNotBlank()) {
                        externalLinks.add(
                            ExternalLink(
                                entityType = "person",
                                entityId = id,
                                provider = ExternalProvider.FAMILYSEARCH,
                                externalId = pid,
                                externalUrl = "https://www.familysearch.org/tree/person/details/$pid",
                                lastSyncedAtMillis = System.currentTimeMillis(),
                            ),
                        )
                    }
                    i++
                }
                "EXID" -> {
                    val extVal = line.value.trim()
                    var exidType = ""
                    var j = i + 1
                    while (j < lines.size && lines[j].level > 1) {
                        if (lines[j].level == 2 && lines[j].tag == "TYPE") exidType = lines[j].value.trim()
                        j++
                    }
                    if (extVal.isNotBlank()) {
                        val prov = when {
                            exidType.contains("familysearch", true) -> ExternalProvider.FAMILYSEARCH
                            exidType.contains("ancestry", true) -> ExternalProvider.ANCESTRY
                            exidType.contains("wikitree", true) -> ExternalProvider.WIKITREE
                            exidType.contains("findagrave", true) -> ExternalProvider.FINDAGRAVE
                            else -> exidType.lowercase(Locale.ROOT).ifBlank { ExternalProvider.WEB }
                        }
                        val url = when (prov) {
                            ExternalProvider.FAMILYSEARCH -> "https://www.familysearch.org/tree/person/details/$extVal"
                            else -> if (extVal.startsWith("http")) extVal else ""
                        }
                        externalLinks.add(
                            ExternalLink(
                                entityType = "person",
                                entityId = id,
                                provider = prov,
                                externalId = extVal,
                                externalUrl = url,
                                lastSyncedAtMillis = System.currentTimeMillis(),
                            ),
                        )
                    }
                    i = j
                }
                "_APID" -> {
                    val apid = line.value.trim()
                    if (apid.isNotBlank()) {
                        externalLinks.add(
                            ExternalLink(
                                entityType = "person",
                                entityId = id,
                                provider = ExternalProvider.ANCESTRY,
                                externalId = apid,
                                lastSyncedAtMillis = System.currentTimeMillis(),
                            ),
                        )
                    }
                    i++
                }
                else -> i++
            }
        }

        val (fullBase, given, surname) = parseGedcomNameParts(rawName)
        val fullName = if (suffix.isNotBlank() && !fullBase.endsWith(suffix)) "$fullBase $suffix".trim() else fullBase
        val birthParsed = parseGedcomDate(birthDate)
        val deathParsed = parseGedcomDate(deathDate)
        val primaryMedia = media.firstOrNull { it.isPrimary } ?: media.firstOrNull()

        val person = GenealogyPerson(
            id = id,
            fullName = fullName,
            givenName = given,
            surname = surname,
            suffix = suffix,
            aka = aka,
            sex = sex,
            birthDate = birthDate,
            birthYear = birthParsed.year,
            birthMonth = birthParsed.month,
            birthDay = birthParsed.day,
            birthPlace = birthPlace,
            deathDate = deathDate,
            deathYear = deathParsed.year,
            deathMonth = deathParsed.month,
            deathDay = deathParsed.day,
            deathPlace = deathPlace,
            burialDate = burialDate,
            burialPlace = burialPlace,
            primaryPhotoFileName = primaryMedia?.fileName.orEmpty(),
            primaryPhotoLocalPath = primaryMedia?.localCachedPath.orEmpty(),
            updatedAtMillis = System.currentTimeMillis(),
        )
        return PersonBundle(person, events, notes, media, sourceLinks, externalLinks)
    }

    private data class FamilyBundle(
        val family: GenealogyFamily,
        val events: List<GenealogyEvent>,
        val notes: List<GenealogyNote>,
    )

    private fun buildFamily(id: String, lines: List<GedLine>): FamilyBundle {
        var husbandId: String? = null
        var wifeId: String? = null
        var marriageDate = ""
        var marriagePlace = ""
        var marriageAttribution = ""
        var marriageSourceId = ""
        var divorced = false
        var divorceDate = ""
        val children = mutableListOf<String>()
        val events = mutableListOf<GenealogyEvent>()
        val notes = mutableListOf<GenealogyNote>()

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.level != 1) {
                i++
                continue
            }
            when (line.tag) {
                "HUSB" -> { husbandId = line.value.trim().takeIf { it.isNotBlank() }; i++ }
                "WIFE" -> { wifeId = line.value.trim().takeIf { it.isNotBlank() }; i++ }
                "CHIL" -> { line.value.trim().takeIf { it.isNotBlank() }?.let(children::add); i++ }
                "NOTE" -> {
                    val (text, next) = collectText(lines, i, 1)
                    val (srcId, attr) = extractChildSource(lines, i + 1, next, sourLevel = 2)
                    if (text.isNotBlank()) notes.add(GenealogyNote(ownerId = id, text = text, attribution = attr, sourceId = srcId))
                    i = next
                }
                "MARR", "DIV" -> {
                    var dateRaw = ""
                    var place = ""
                    var j = i + 1
                    while (j < lines.size && lines[j].level > 1) {
                        if (lines[j].level == 2) {
                            when (lines[j].tag) {
                                "DATE" -> dateRaw = lines[j].value.trim()
                                "PLAC" -> place = lines[j].value.trim()
                            }
                        }
                        j++
                    }
                    val (evSourceId, evAttr) = extractChildSource(lines, i + 1, j, sourLevel = 2)
                    val parsed = parseGedcomDate(dateRaw)
                    if (line.tag == "MARR") {
                        if (marriageDate.isEmpty()) marriageDate = dateRaw
                        if (marriagePlace.isEmpty()) marriagePlace = place
                        if (marriageSourceId.isEmpty()) marriageSourceId = evSourceId
                        if (marriageAttribution.isEmpty()) marriageAttribution = evAttr
                    } else {
                        divorced = true
                        if (divorceDate.isEmpty()) divorceDate = dateRaw
                    }
                    events.add(
                        GenealogyEvent(
                            familyId = id,
                            tag = line.tag,
                            label = if (line.tag == "MARR") "Marriage" else "Divorce",
                            dateRaw = dateRaw,
                            year = parsed.year,
                            month = parsed.month,
                            day = parsed.day,
                            place = place,
                            attribution = evAttr,
                            sourceId = evSourceId,
                        ),
                    )
                    i = j
                }
                else -> i++
            }
        }
        val marrParsed = parseGedcomDate(marriageDate)
        val family = GenealogyFamily(
            id = id,
            husbandId = husbandId,
            wifeId = wifeId,
            marriageDate = marriageDate,
            marriageYear = marrParsed.year,
            marriageMonth = marrParsed.month,
            marriageDay = marrParsed.day,
            marriagePlace = marriagePlace,
            marriageAttribution = marriageAttribution,
            marriageSourceId = marriageSourceId,
            divorced = divorced,
            divorceDate = divorceDate,
            childIds = children.distinct(),
        )
        return FamilyBundle(family, events, notes)
    }

    private fun buildSource(id: String, lines: List<GedLine>): GenealogySourceRecord {
        var title = ""
        var author = ""
        var pub = ""
        var url = ""
        var excerpt = ""
        var archiveFile = ""
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            if (line.level == 1) {
                when (line.tag) {
                    "TITL" -> { val (txt, next) = collectText(lines, i, 1); title = txt; i = next; continue }
                    "AUTH" -> { val (txt, next) = collectText(lines, i, 1); author = txt; i = next; continue }
                    "PUBL" -> { val (txt, next) = collectText(lines, i, 1); pub = txt; i = next; continue }
                    "WWW" -> url = line.value.trim()
                    "NOTE" -> {
                        val (txt, next) = collectText(lines, i, 1)
                        if (excerpt.isEmpty()) excerpt = txt
                        i = next
                        continue
                    }
                    "OBJE" -> {
                        var j = i + 1
                        while (j < lines.size && lines[j].level > 1) {
                            if (lines[j].level == 2 && lines[j].tag == "FILE" && archiveFile.isEmpty()) {
                                archiveFile = lines[j].value.trim()
                            }
                            j++
                        }
                        i = j
                        continue
                    }
                }
            }
            i++
        }
        val mime = if (archiveFile.isNotBlank()) guessMimeTypeForFileName(archiveFile) else ""
        return GenealogySourceRecord(
            id = id,
            title = title.ifBlank { id },
            author = author,
            publication = pub,
            url = url,
            localArchivePath = archiveFile,
            mimeType = mime,
            excerpt = excerpt,
        )
    }

    internal fun eventLabelForTag(tag: String): String = when (tag.uppercase(Locale.ROOT)) {
        "BIRT" -> "Birth"
        "CHR" -> "Christening"
        "BAPM" -> "Baptism"
        "DEAT" -> "Death"
        "BURI" -> "Burial"
        "RESI" -> "Residence"
        "MARR" -> "Marriage"
        "DIV" -> "Divorce"
        "OCCU" -> "Occupation"
        "EDUC" -> "Education"
        "CENS" -> "Census"
        "IMMI" -> "Immigration"
        "EMIG" -> "Emigration"
        "NATU" -> "Naturalization"
        "PROB" -> "Probate"
        "WILL" -> "Will"
        "RETI" -> "Retirement"
        else -> "Event"
    }

    /**
     * Writes a valid GEDCOM 7.0 document (.ged) using streaming IO so 127k+ people export cleanly.
     */
    fun writeGedcom7(
        outputStream: OutputStream,
        forEachPerson: ((GenealogyPerson, List<GenealogyEvent>, List<GenealogyNote>, List<GenealogyMedia>, List<String>, List<String>) -> Unit) -> Unit,
        forEachFamily: ((GenealogyFamily, List<GenealogyNote>) -> Unit) -> Unit,
        forEachSource: ((GenealogySourceRecord) -> Unit) -> Unit,
        mediaArchivePathMapper: (GenealogyMedia) -> String = { it.filePath.ifBlank { it.fileName } },
        personSourceIdsProvider: (String) -> List<String> = { emptyList() },
        sourceArchivePathMapper: (GenealogySourceRecord) -> String = { "" },
    ) {
        val writer = BufferedWriter(OutputStreamWriter(outputStream, Charsets.UTF_8), 64 * 1024)
        val todayGed = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)
            .withZone(ZoneOffset.UTC)
            .format(Instant.now())
            .uppercase(Locale.US)

        writer.write("0 HEAD\n")
        writer.write("1 GEDC\n")
        writer.write("2 VERS 7.0\n")
        writer.write("1 SOUR DraftingRoom5\n")
        writer.write("2 NAME DraftingRoom5\n")
        writer.write("1 DATE $todayGed\n")

        forEachPerson { person, events, notes, media, famcIds, famsIds ->
            writer.write("0 ${person.id} INDI\n")
            val gedName = buildGedcomName(person)
            writer.write("1 NAME ${escapeGedcom7(gedName)}\n")
            if (person.givenName.isNotBlank()) writer.write("2 GIVN ${escapeGedcom7(person.givenName)}\n")
            if (person.surname.isNotBlank()) writer.write("2 SURN ${escapeGedcom7(person.surname)}\n")
            if (person.suffix.isNotBlank()) writer.write("2 NSFX ${escapeGedcom7(person.suffix)}\n")
            if (person.aka.isNotBlank()) writer.write("2 NICK ${escapeGedcom7(person.aka)}\n")
            if (person.sex in setOf("M", "F", "X")) writer.write("1 SEX ${person.sex}\n")

            val wroteBirt = events.any { it.tag == "BIRT" }
            val wroteDeat = events.any { it.tag == "DEAT" }
            val wroteBuri = events.any { it.tag == "BURI" }

            if (!wroteBirt && (person.birthDate.isNotBlank() || person.birthPlace.isNotBlank())) {
                writeEvent(writer, "BIRT", "", person.birthDate, person.birthPlace, "")
            }
            if (!wroteDeat && (person.deathDate.isNotBlank() || person.deathPlace.isNotBlank())) {
                writeEvent(writer, "DEAT", "", person.deathDate, person.deathPlace, "")
            }
            if (!wroteBuri && (person.burialDate.isNotBlank() || person.burialPlace.isNotBlank())) {
                writeEvent(writer, "BURI", "", person.burialDate, person.burialPlace, "")
            }

            events.forEach { ev ->
                writeEvent(
                    writer = writer,
                    tag = ev.tag,
                    type = if (ev.tag == "EVEN") ev.label else "",
                    date = ev.dateRaw,
                    place = ev.place,
                    desc = ev.description,
                    sourceId = ev.sourceId,
                    attribution = ev.attribution,
                )
            }
            famcIds.forEach { famId -> writer.write("1 FAMC $famId\n") }
            famsIds.forEach { famId -> writer.write("1 FAMS $famId\n") }
            notes.forEach { note ->
                writeMultilineTag(writer, 1, "NOTE", note.text)
                writeSubSource(writer, 2, note.sourceId, note.attribution)
            }
            personSourceIdsProvider(person.id).forEach { sid ->
                writer.write("1 SOUR $sid\n")
            }
            media.forEach { m ->
                val path = mediaArchivePathMapper(m)
                if (path.isNotBlank() || m.title.isNotBlank()) {
                    writer.write("1 OBJE\n")
                    if (path.isNotBlank()) writer.write("2 FILE ${escapeGedcom7(path)}\n")
                    if (m.title.isNotBlank()) writer.write("2 TITL ${escapeGedcom7(m.title)}\n")
                    if (m.isPrimary) writer.write("2 _PRIM Y\n")
                    if (m.sourceUrl.isNotBlank()) writer.write("2 WWW ${escapeGedcom7(m.sourceUrl)}\n")
                    if (m.note.isNotBlank()) writeMultilineTag(writer, 2, "NOTE", m.note)
                }
            }
        }

        forEachFamily { family, notes ->
            writer.write("0 ${family.id} FAM\n")
            family.husbandId?.let { writer.write("1 HUSB $it\n") }
            family.wifeId?.let { writer.write("1 WIFE $it\n") }
            family.childIds.forEach { writer.write("1 CHIL $it\n") }
            if (family.marriageDate.isNotBlank() || family.marriagePlace.isNotBlank()) {
                writeEvent(
                    writer = writer,
                    tag = "MARR",
                    type = "",
                    date = family.marriageDate,
                    place = family.marriagePlace,
                    desc = "",
                    sourceId = family.marriageSourceId,
                    attribution = family.marriageAttribution,
                )
            }
            if (family.divorced) {
                writeEvent(writer, "DIV", "", family.divorceDate, "", "")
            }
            notes.forEach { note ->
                writeMultilineTag(writer, 1, "NOTE", note.text)
                writeSubSource(writer, 2, note.sourceId, note.attribution)
            }
        }

        forEachSource { src ->
            writer.write("0 ${src.id} SOUR\n")
            if (src.title.isNotBlank()) writeMultilineTag(writer, 1, "TITL", src.title)
            if (src.author.isNotBlank()) writeMultilineTag(writer, 1, "AUTH", src.author)
            if (src.publication.isNotBlank()) writeMultilineTag(writer, 1, "PUBL", src.publication)
            if (src.url.isNotBlank()) writer.write("1 WWW ${escapeGedcom7(src.url)}\n")
            if (src.excerpt.isNotBlank()) writeMultilineTag(writer, 1, "NOTE", src.excerpt)
            val archivePath = sourceArchivePathMapper(src)
            if (archivePath.isNotBlank()) {
                writer.write("1 OBJE\n")
                writer.write("2 FILE ${escapeGedcom7(archivePath)}\n")
                if (src.title.isNotBlank()) writer.write("2 TITL ${escapeGedcom7(src.title)}\n")
            }
        }

        writer.write("0 TRLR\n")
        writer.flush()
    }

    /**
     * Writes a self-contained GEDCOM 7.0 .gdz ZIP archive containing gedcom.ged + all captured media,
     * linked external photos, and archived supporting source documents.
     */
    fun writeGdzArchive(
        outputStream: OutputStream,
        capturedMediaFiles: List<File>,
        capturedSourceFiles: List<File> = emptyList(),
        extraMediaEntries: List<Pair<String, () -> InputStream?>> = emptyList(),
        sidecarMetadataJson: String? = null,
        writeGedcomBody: (OutputStream) -> Unit,
    ) {
        ZipOutputStream(outputStream).use { zos ->
            zos.putNextEntry(ZipEntry("gedcom.ged"))
            writeGedcomBody(zos)
            zos.closeEntry()

            if (!sidecarMetadataJson.isNullOrBlank()) {
                zos.putNextEntry(ZipEntry(SIDECAR_ENTRY_NAME))
                zos.write(sidecarMetadataJson.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            val seenMedia = HashSet<String>()
            capturedMediaFiles.forEach { file ->
                if (file.isFile && seenMedia.add(file.name.lowercase(Locale.ROOT))) {
                    zos.putNextEntry(ZipEntry("media/${file.name}"))
                    file.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }

            extraMediaEntries.forEach { (fileName, opener) ->
                val cleanName = extractFileName(fileName)
                if (cleanName.isNotBlank() && seenMedia.add(cleanName.lowercase(Locale.ROOT))) {
                    runCatching {
                        opener()?.use { input ->
                            zos.putNextEntry(ZipEntry("media/$cleanName"))
                            input.copyTo(zos)
                            zos.closeEntry()
                        }
                    }
                }
            }

            val seenSources = HashSet<String>()
            capturedSourceFiles.forEach { file ->
                if (file.isFile && seenSources.add(file.name.lowercase(Locale.ROOT))) {
                    zos.putNextEntry(ZipEntry("sources/${file.name}"))
                    file.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
        }
    }

    private fun buildGedcomName(person: GenealogyPerson): String {
        val parts = mutableListOf<String>()
        if (person.givenName.isNotBlank()) parts.add(person.givenName)
        if (person.surname.isNotBlank()) parts.add("/${person.surname}/")
        if (person.suffix.isNotBlank()) parts.add(person.suffix)
        return parts.joinToString(" ").ifBlank { person.fullName }
    }

    private fun writeEvent(
        writer: BufferedWriter,
        tag: String,
        type: String,
        date: String,
        place: String,
        desc: String,
        sourceId: String = "",
        attribution: String = "",
    ) {
        writer.write("1 $tag\n")
        if (type.isNotBlank()) writer.write("2 TYPE ${escapeGedcom7(type)}\n")
        if (date.isNotBlank()) writer.write("2 DATE ${escapeGedcom7(date)}\n")
        if (place.isNotBlank()) writer.write("2 PLAC ${escapeGedcom7(place)}\n")
        if (desc.isNotBlank()) writeMultilineTag(writer, 2, "NOTE", desc)
        writeSubSource(writer, 2, sourceId, attribution)
    }

    private fun writeSubSource(writer: BufferedWriter, level: Int, sourceId: String, attribution: String) {
        val sid = sourceId.trim()
        val attr = attribution.trim()
        if (sid.isNotBlank()) {
            writer.write("$level SOUR $sid\n")
            if (attr.isNotBlank()) writer.write("${level + 1} PAGE ${escapeGedcom7(attr)}\n")
        } else if (attr.isNotBlank()) {
            writer.write("$level SOUR ${escapeGedcom7(attr)}\n")
        }
    }

    private fun writeMultilineTag(writer: BufferedWriter, level: Int, tag: String, text: String) {
        val split = text.replace("\r\n", "\n").replace("\r", "\n").split('\n')
        writer.write("$level $tag ${escapeGedcom7(split.firstOrNull().orEmpty())}\n")
        for (i in 1 until split.size) {
            writer.write("${level + 1} CONT ${escapeGedcom7(split[i])}\n")
        }
    }

    private fun escapeGedcom7(value: String): String =
        if (value.startsWith("@")) "@$value" else value
}
