package dev.draftingroom5.genealogy

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class GenealogySyncAndMailboxTest {

    @Test fun parsesFamilySearchAndAncestryUrlsAndIds() {
        val fsPerson = GenealogyUrlParser.parse("Check out https://www.familysearch.org/tree/person/details/KWJY-BPD")
        assertNotNull(fsPerson)
        assertEquals(ExternalProvider.FAMILYSEARCH, fsPerson!!.provider)
        assertEquals("KWJY-BPD", fsPerson.externalId)
        assertEquals("person", fsPerson.recordType)

        val barePid = GenealogyUrlParser.parse("KWJY-BPD")
        assertNotNull(barePid)
        assertEquals(ExternalProvider.FAMILYSEARCH, barePid!!.provider)
        assertEquals("KWJY-BPD", barePid.externalId)

        val fsArk = GenealogyUrlParser.parse("https://www.familysearch.org/ark:/61903/1:1:V1TW-9QZ")
        assertNotNull(fsArk)
        assertEquals(ExternalProvider.FAMILYSEARCH, fsArk!!.provider)
        assertEquals("ark:/61903/1:1:V1TW-9QZ", fsArk.externalId)
        assertEquals("record", fsArk.recordType)

        val ancPerson = GenealogyUrlParser.parse("https://www.ancestry.com/family-tree/person/tree/12345678/person/99887766/facts")
        assertNotNull(ancPerson)
        assertEquals(ExternalProvider.ANCESTRY, ancPerson!!.provider)
        assertEquals("12345678:99887766", ancPerson.externalId)
        assertEquals("12345678", ancPerson.treeId)

        val ancRec = GenealogyUrlParser.parse("https://www.ancestry.com/discoveryui-content/view/54321:2442")
        assertNotNull(ancRec)
        assertEquals(ExternalProvider.ANCESTRY, ancRec!!.provider)
        assertEquals("record:2442:54321", ancRec.externalId)

        val fag = GenealogyUrlParser.parse("https://www.findagrave.com/memorial/44556677/john-smith")
        assertNotNull(fag)
        assertEquals(ExternalProvider.FINDAGRAVE, fag!!.provider)
        assertEquals("44556677", fag.externalId)

        assertEquals(
            "1AbCdEfGhIjKlMnOpQrStUvWxYz",
            extractDriveFolderId("https://drive.google.com/drive/folders/1AbCdEfGhIjKlMnOpQrStUvWxYz?usp=sharing"),
        )
    }

    @Test fun conflictGuardProtectsLockedUserFieldsAndFillsBlanks() {
        val original = GenealogyPerson(
            id = "@I1@",
            fullName = "Richard Jefford",
            givenName = "Richard",
            surname = "Jefford",
            birthDate = "14 JUN 1918",
            birthYear = 1918,
            birthPlace = "Greenfield, Indiana",
            deathDate = "",
        )
        val userEdited = original.copy(birthPlace = "Greenfield, Hancock County, Indiana")
        val editedFields = GenealogyConflictGuard.detectEditedFields(original, userEdited)
        assertEquals(setOf(LockablePersonField.BIRTH_PLACE), editedFields)

        val lockedPerson = userEdited.copy(lockedFields = editedFields)
        val incomingExternal = GenealogyPerson(
            id = "@RM1@",
            fullName = "Richard Jefford",
            givenName = "Richard",
            surname = "Jefford",
            birthDate = "14 JUN 1918",
            birthYear = 1918,
            birthPlace = "Indiana",
            deathDate = "2 APR 1998",
            deathYear = 1998,
        )

        val merged = GenealogyConflictGuard.mergeExternalPerson(lockedPerson, incomingExternal)
        assertTrue(merged.changed)
        // User-locked birthplace is strictly preserved while missing deathDate is filled in
        assertEquals("Greenfield, Hancock County, Indiana", merged.merged.birthPlace)
        assertEquals("2 APR 1998", merged.merged.deathDate)
        assertEquals(1998, merged.merged.deathYear)
        assertTrue(LockablePersonField.BIRTH_PLACE in merged.lockedConflicts)
    }

    @Test fun buildsRequestAndValidatesPcResultZipWithSha256AndLockProtection() {
        val person = GenealogyPerson(
            id = "@I1@",
            fullName = "Richard Deane Jefford",
            givenName = "Richard Deane",
            surname = "Jefford",
            birthDate = "14 JUN 1918",
            birthYear = 1918,
            birthPlace = "Greenfield, Hancock County, Indiana",
            lockedFields = setOf(LockablePersonField.BIRTH_PLACE),
        )
        assertEquals(listOf(GenealogyTab.TREE, GenealogyTab.STORIES, GenealogyTab.REVIEW), GenealogyTab.entries)
        val detail = GenealogyPersonDetail(person, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
        val reqJson = GenealogyMailboxCodec.buildResearchRequestJson(
            batchId = "b_100",
            appVersion = "0.29.60",
            candidates = listOf(detail),
            pendingProposalsByPerson = emptyMap(),
            knownMediaSha256 = listOf("abc123"),
        )
        val reqObj = JSONObject(reqJson)
        assertEquals("b_100", reqObj.getString("batchId"))
        assertEquals(1, reqObj.getJSONArray("candidates").length())
        assertEquals("birthPlace", reqObj.getJSONArray("candidates").getJSONObject(0).getJSONArray("lockedFields").getString(0))

        // Build synthetic .dr5res.zip with 1 valid finding (plus a locked-field suggestion) and 1 implausible finding
        val fakeImgBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
        val sha = GenealogyHashUtil.sha256Hex(fakeImgBytes)
        val resJson = JSONObject().apply {
            put("schemaVersion", 1)
            put("batchId", "b_100")
            put("producedAtMillis", 1700000000000L)
            put("workerName", "Test PC")
            put("findings", JSONArray().apply {
                put(JSONObject().apply {
                    put("personId", "@I1@")
                    put("headline", "1940 US Census & RootsMagic Death Date")
                    put("reasoning", "Matched parents and FamilySearch KWJY-BPD.")
                    put("confidence", 94)
                    put("provider", "familysearch")
                    put("sourceName", "FamilySearch")
                    put("sourceUrl", "https://www.familysearch.org/tree/person/details/KWJY-BPD")
                    put("citationText", "1940 US Census, Hancock County, Indiana.")
                    put("mediaSha256", sha)
                    put("mediaFileName", "portrait.jpg")
                    put("externalLinks", JSONArray().put(JSONObject().put("provider", "familysearch").put("externalId", "KWJY-BPD").put("url", "https://www.familysearch.org/tree/person/details/KWJY-BPD")))
                    put("proposedChanges", JSONObject().put("birthPlace", "Indiana").put("deathDate", "2 APR 1998"))
                })
                put(JSONObject().apply {
                    put("personId", "@I1@")
                    put("headline", "Bad impossible death date")
                    put("reasoning", "Should be rejected by timeline validator.")
                    put("confidence", 80)
                    put("proposedChanges", JSONObject().put("deathDate", "1900"))
                })
            })
        }.toString()

        val zipOut = ByteArrayOutputStream()
        ZipOutputStream(zipOut).use { zos ->
            zos.putNextEntry(ZipEntry("result.json"))
            zos.write(resJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("media/portrait.jpg"))
            zos.write(fakeImgBytes)
            zos.closeEntry()
        }

        val parsed = GenealogyMailboxCodec.parseResultBundle(zipOut.toByteArray())
        assertEquals("b_100", parsed.batchId)
        assertEquals(2, parsed.findings.size)
        assertTrue(sha in parsed.mediaFiles)

        val report = GenealogyMailboxCodec.validateResultBundle(
            bundle = parsed,
            lookupPerson = { if (it == "@I1@") person else null },
            lookupParents = { emptyList() },
            lookupByExternalId = { _, _ -> null },
        )
        assertEquals(1, report.accepted.size)
        assertEquals(1, report.rejectedReasons.size)
        val valid = report.accepted[0]
        val changes = JSONObject(valid.proposal.proposedChangesJson)
        // Locked birthPlace must be stripped from auto-applied changes and annotated in reasoning
        assertFalse(changes.has("birthPlace"))
        assertEquals("2 APR 1998", changes.getString("deathDate"))
        assertTrue(valid.proposal.reasoning.contains("Protected edits"))
        assertEquals(sha, valid.mediaSha256)
        assertNotNull(valid.mediaBytes)
    }

    @Test fun parsesGedcomExternalIdsAndSyncBundle() {
        val ged = """
            0 HEAD
            1 GEDC
            2 VERS 7.0
            0 @I5@ INDI
            1 NAME Jane /Doe/
            1 _FSFTID L7QX-9KM
            1 EXID 98765:4321
            2 TYPE Ancestry
            0 TRLR
        """.trimIndent()
        val links = mutableListOf<ExternalLink>()
        GedcomCodec.importAuto(
            ByteArrayInputStream(ged.toByteArray(Charsets.UTF_8)),
            sink = object : GedcomRecordSink {
                override fun onPerson(person: GenealogyPerson, events: List<GenealogyEvent>, notes: List<GenealogyNote>, media: List<GenealogyMedia>) = Unit
                override fun onFamily(family: GenealogyFamily, events: List<GenealogyEvent>, notes: List<GenealogyNote>) = Unit
                override fun onSource(source: GenealogySourceRecord) = Unit
                override fun onExternalLink(link: ExternalLink) { links.add(link) }
            },
        )
        assertEquals(2, links.size)
        assertEquals(ExternalProvider.FAMILYSEARCH, links[0].provider)
        assertEquals("L7QX-9KM", links[0].externalId)
        assertEquals(ExternalProvider.ANCESTRY, links[1].provider)
        assertEquals("98765:4321", links[1].externalId)

        val syncZip = ByteArrayOutputStream()
        ZipOutputStream(syncZip).use { zos ->
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write("""{"batchId":"rm_1","provider":"rootsmagic"}""".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("records.ndjson"))
            zos.write(
                ("""{"type":"person","externalId":"42","givenName":"Jane","surname":"Doe","birthDate":"1920","externalLinks":[{"provider":"familysearch","externalId":"L7QX-9KM"}]}""" + "\n" +
                    """{"type":"family","externalId":"9","wifeExternalId":"42","marriageDate":"1945"}""").toByteArray(),
            )
            zos.closeEntry()
        }
        val parsedSync = GenealogyMailboxCodec.parseSyncBundle(ByteArrayInputStream(syncZip.toByteArray()))
        assertEquals("rm_1", parsedSync.batchId)
        assertEquals(1, parsedSync.people.size)
        assertEquals(1, parsedSync.families.size)
        assertEquals("Jane Doe", parsedSync.people[0].person.fullName)
    }
}
