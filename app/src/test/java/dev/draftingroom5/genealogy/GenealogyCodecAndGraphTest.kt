package dev.draftingroom5.genealogy

import dev.draftingroom5.AppRoute
import dev.draftingroom5.AppWorkspace
import dev.draftingroom5.decodeAppRoute
import dev.draftingroom5.encodeAppRoute
import dev.draftingroom5.workspace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class GenealogyCodecAndGraphTest {

    @Test fun parsesVariedGedcomDateFormats() {
        val exact = parseGedcomDate("27 JUN 1942")
        assertEquals(1942, exact.year)
        assertEquals(6, exact.month)
        assertEquals(27, exact.day)

        val approx = parseGedcomDate("ABT 1852")
        assertEquals(1852, approx.year)
        assertNull(approx.month)
        assertTrue(approx.approximate)

        val iso = parseGedcomDate("1918-06-14")
        assertEquals(1918, iso.year)
        assertEquals(6, iso.month)
        assertEquals(14, iso.day)
    }

    @Test fun importsGedcom551AndRoundTripsThroughGedcom7AndGdz() {
        val sample551 = """
            0 HEAD
            1 GEDC
            2 VERS 5.5.1
            1 CHAR UTF-8
            0 @I1@ INDI
            1 NAME Richard Deane /Jefford/
            2 _AKA Dick
            2 NSFX II
            1 SEX M
            1 BIRT
            2 DATE 14 JUN 1918
            2 PLAC Greenfield, Indiana
            1 NOTE First line
            2 CONT Second line
            2 CONC  continued
            1 OBJE
            2 FILE C:\Program Files\FamilySearch\Photos\Deane.jpg
            2 TITL Deane portrait
            2 _PRIM Y
            0 @I2@ INDI
            1 NAME Glendyl /Burgener/
            1 SEX F
            1 BIRT
            2 DATE 1921
            0 @F1@ FAM
            1 HUSB @I1@
            1 WIFE @I2@
            1 MARR
            2 DATE 27 JUN 1942
            2 PLAC Hancock County, Indiana
            0 TRLR
        """.trimIndent()

        val people = mutableListOf<GenealogyPerson>()
        val allEvents = mutableMapOf<String, List<GenealogyEvent>>()
        val allNotes = mutableMapOf<String, List<GenealogyNote>>()
        val allMedia = mutableMapOf<String, List<GenealogyMedia>>()
        val families = mutableListOf<GenealogyFamily>()

        val summary = GedcomCodec.importAuto(
            ByteArrayInputStream(sample551.toByteArray(Charsets.UTF_8)),
            sink = object : GedcomRecordSink {
                override fun onPerson(person: GenealogyPerson, events: List<GenealogyEvent>, notes: List<GenealogyNote>, media: List<GenealogyMedia>) {
                    people.add(person); allEvents[person.id] = events; allNotes[person.id] = notes; allMedia[person.id] = media
                }
                override fun onFamily(family: GenealogyFamily, events: List<GenealogyEvent>, notes: List<GenealogyNote>) {
                    families.add(family)
                }
                override fun onSource(source: GenealogySourceRecord) = Unit
            },
        )

        assertEquals("5.5.1", summary.gedcomVersion)
        assertEquals(2, people.size)
        assertEquals(1, families.size)
        assertEquals("Richard Deane Jefford II", people[0].fullName)
        assertEquals("Dick", people[0].aka)
        assertEquals(1918, people[0].birthYear)
        assertEquals("Deane.jpg", people[0].primaryPhotoFileName)
        assertEquals("First line\nSecond line continued", allNotes["@I1@"]!!.first().text)
        assertEquals(1942, families[0].marriageYear)

        // Export to GEDCOM 7.0 .gdz archive and re-import via importAuto
        val gdzOut = ByteArrayOutputStream()
        GedcomCodec.writeGdzArchive(gdzOut, emptyList()) { bodyOut ->
            GedcomCodec.writeGedcom7(
                outputStream = bodyOut,
                forEachPerson = { emit ->
                    people.forEach { p ->
                        emit(p, allEvents[p.id].orEmpty(), allNotes[p.id].orEmpty(), allMedia[p.id].orEmpty(), emptyList(), listOf("@F1@"))
                    }
                },
                forEachFamily = { emit -> families.forEach { f -> emit(f, emptyList()) } },
                forEachSource = {},
            )
        }

        val reimported = mutableListOf<GenealogyPerson>()
        val roundTripSummary = GedcomCodec.importAuto(
            ByteArrayInputStream(gdzOut.toByteArray()),
            sink = object : GedcomRecordSink {
                override fun onPerson(person: GenealogyPerson, events: List<GenealogyEvent>, notes: List<GenealogyNote>, media: List<GenealogyMedia>) {
                    reimported.add(person)
                }
                override fun onFamily(family: GenealogyFamily, events: List<GenealogyEvent>, notes: List<GenealogyNote>) = Unit
                override fun onSource(source: GenealogySourceRecord) = Unit
            },
        )
        assertEquals("7.0", roundTripSummary.gedcomVersion)
        assertEquals(2, reimported.size)
        assertEquals("Richard Deane Jefford II", reimported[0].fullName)
    }

    @Test fun findsExactGenealogicalRelationshipsAndAuditsConflicts() {
        val people = mapOf(
            "me" to GenealogyPerson("me", "Alex Jefford", "Alex", "Jefford", sex = "M", birthYear = 1980),
            "dad" to GenealogyPerson("dad", "Bob Jefford", "Bob", "Jefford", sex = "M", birthYear = 1950),
            "gf" to GenealogyPerson("gf", "Deane Jefford", "Deane", "Jefford", sex = "M", birthYear = 1918, deathYear = 1998),
            "uncle" to GenealogyPerson("uncle", "Sam Jefford", "Sam", "Jefford", sex = "M", birthYear = 1952),
            "cousin" to GenealogyPerson("cousin", "Pat Jefford", "Pat", "Jefford", sex = "F", birthYear = 1982),
        )
        val parents = mapOf(
            "me" to listOf("dad" to "FATHER"),
            "dad" to listOf("gf" to "FATHER"),
            "uncle" to listOf("gf" to "FATHER"),
            "cousin" to listOf("uncle" to "FATHER"),
        )
        val children = mapOf("gf" to listOf("dad", "uncle"), "dad" to listOf("me"), "uncle" to listOf("cousin"))

        val gfRel = GenealogyGraph.findRelationship("me", "gf", people::get, { parents[it].orEmpty() }, { children[it].orEmpty() }, { emptyList() })
        assertEquals("Paternal Grandfather", gfRel?.label)
        assertEquals(3, gfRel?.steps?.size)
        assertEquals(listOf("You", "Father", "Father"), gfRel?.steps?.map { it.edgeLabel })

        val cousinRel = GenealogyGraph.findRelationship("me", "cousin", people::get, { parents[it].orEmpty() }, { children[it].orEmpty() }, { emptyList() })
        assertEquals("1st Cousin", cousinRel?.label)
        assertEquals(listOf("You", "Father", "Father", "Son", "Daughter"), cousinRel?.steps?.map { it.edgeLabel })

        // Audit catches impossible timelines
        val broken = GenealogyPerson("x", "Test Person", "Test", "Person", sex = "M", birthYear = 1920, deathYear = 1910)
        val conflicts = GenealogyGraph.auditPerson(broken, listOf(people.getValue("dad")), listOf(1925))
        assertTrue(conflicts.any { it.headline.contains("precedes birth") })
        assertTrue(conflicts.any { it.headline.contains("Marriage") })
        assertTrue(conflicts.any { it.headline.contains("too close to parent") })

        // Duplicate scorer detects near-identical entries
        val dupA = GenealogyPerson("@I1@", "John Jefford", "John", "Jefford", birthYear = 1852, birthPlace = "Indiana")
        val dupB = GenealogyPerson("@I2@", "John H Jefford", "John H", "Jefford", birthYear = 1853, birthPlace = "Greenfield, Indiana")
        val match = GenealogyGraph.scoreDuplicatePair(dupA, dupB)
        assertNotNull(match)
        assertTrue(match!!.confidence >= 76)
    }

    @Test fun parsesArchiveAndGeminiValidationResponses() {
        val wikiTreeJson = """[{"matches":[{"Name":"Jefford-12","RealName":"Deane Jefford","BirthDate":"1918-06-14","DeathDate":"1998-04-02","BirthLocation":"Indiana"}]}]"""
        val wt = GenealogyExternalArchives.parseWikiTreeResponse(wikiTreeJson)
        assertEquals(1, wt.size)
        assertEquals("Deane Jefford", wt[0].title)
        assertEquals("1918-06-14", wt[0].birthDate)

        val geminiJson = """{"candidates":[{"content":{"parts":[{"text":"{\"proposals\":[{\"headline\":\"Confirm 1942 marriage\",\"reasoning\":\"Matches county records.\",\"confidence\":94,\"sourceName\":\"Library of Congress\",\"sourceUrl\":\"https://www.loc.gov/item/123\",\"marriageDate\":\"27 JUN 1942\",\"givenName\":\"Richard Deane\",\"cleanedNote\":\"Born in Hancock County, Indiana.\"}]}"}]}}]}"""
        val parsed = GenealogyAiResearchEngine.parseGeminiValidationResponse(geminiJson)
        assertEquals(1, parsed.size)
        assertEquals(94, parsed[0].confidence)
        assertEquals("27 JUN 1942", parsed[0].proposedChanges.getString("marriageDate"))
        assertEquals("Richard Deane", parsed[0].proposedChanges.getString("givenName"))
        assertEquals("Born in Hancock County, Indiana.", parsed[0].proposedChanges.getString("cleanedNote"))

        // Grounded Gemini response with prose wrapper and groundingMetadata fallback citation
        val groundedJson = """{"candidates":[{"content":{"parts":[{"text":"Here is the verified finding:\n```json\n{\"proposals\":[{\"headline\":\"Correct death date to 10 MAY 2010\",\"reasoning\":\"Obituary matches parents and 1922 birth.\",\"confidence\":92,\"deathDate\":\"10 MAY 2010\"}]}\n```"}]},"groundingMetadata":{"groundingChunks":[{"web":{"uri":"https://www.findagrave.com/memorial/12345","title":"Find A Grave"}}]}}]}"""
        val grounded = GenealogyAiResearchEngine.parseGeminiValidationResponse(groundedJson)
        assertEquals(1, grounded.size)
        assertEquals("Find A Grave", grounded[0].sourceName)
        assertEquals("https://www.findagrave.com/memorial/12345", grounded[0].sourceUrl)
        assertEquals("10 MAY 2010", grounded[0].proposedChanges.getString("deathDate"))

        // AI duplicate verdict response parsing
        val dupVerdictJson = """{"candidates":[{"content":{"parts":[{"text":"{\"verdict\":\"DISTINCT\",\"confidence\":91,\"headline\":\"Different parents in 1880 census\",\"reasoning\":\"Profile A's father is John, Profile B's father is Samuel.\"}"}]},"groundingMetadata":{"groundingChunks":[{"web":{"uri":"https://www.familysearch.org/ark:/123","title":"FamilySearch"}}]}}]}"""
        val verdict = GenealogyAiResearchEngine.parseGeminiDuplicateResponse(dupVerdictJson)
        assertNotNull(verdict)
        assertEquals("DISTINCT", verdict!!.verdict)
        assertEquals(91, verdict.confidence)
        assertEquals("FamilySearch", verdict.sourceName)
        assertEquals("https://www.familysearch.org/ark:/123", verdict.sourceUrl)

        val modelsJson = """{"models":[{"name":"models/gemini-3.8-flash-tts","supportedGenerationMethods":["generateContent"]},{"name":"models/gemini-embedding-2","supportedGenerationMethods":["embedContent"]},{"name":"models/gemini-3.5-flash-lite","supportedGenerationMethods":["generateContent"]},{"name":"models/gemini-3.8-flash","supportedGenerationMethods":["generateContent"]}]}"""
        assertEquals("gemini-3.8-flash", GenealogyAiResearchEngine.pickBestGeminiModel(modelsJson))

        // Internal typo cleanup must NOT inherit unrelated grounding URLs
        val cleanupJson = """{"candidates":[{"content":{"parts":[{"text":"{\"proposals\":[{\"headline\":\"Fix spelling typo in note\",\"reasoning\":\"Inforamtion -> Information\",\"confidence\":95,\"cleanedNote\":\"Information from Beth.\"}]}"}]},"groundingMetadata":{"groundingChunks":[{"web":{"uri":"https://example.com/unrelated","title":"Unrelated Book"}}]}}]}"""
        val cleanup = GenealogyAiResearchEngine.parseGeminiValidationResponse(cleanupJson)
        assertEquals(1, cleanup.size)
        assertEquals("", cleanup[0].sourceUrl)
        assertEquals("Record Cleanup", cleanup[0].sourceName)
    }

    @Test fun detectsAndCleansCommonGenealogyTypos() {
        assertEquals("Greenfield, Indiana", GenealogyGraph.cleanPlaceText("Greenfield ,Indina,"))
        assertEquals("Park Cemetery, Illinois", GenealogyGraph.cleanPlaceText("Park  Cemetary,  Illnois"))
        assertEquals("1st Baptist Church, Tell City, Indiana", GenealogyGraph.cleanPlaceText("!st Baptist Church, Tell City, Indiana"))
        assertEquals("2nd Street, 3rd Ward", GenealogyGraph.cleanPlaceText("@nd Street, #rd Ward"))
        assertEquals("14 JUL 2010", GenealogyGraph.cleanDateText("14 JUL 2010l"))
        assertEquals("12 FEB 1918", GenealogyGraph.cleanDateText("12 FEBUARY 1918"))
        assertEquals("Jefford", GenealogyGraph.cleanNameCase("JEFFORD"))
        assertEquals("McDonald", GenealogyGraph.cleanNameCase("McDonald"))

        val typoPerson = GenealogyPerson(
            id = "@I99@",
            fullName = "RICHARD JEFFORD",
            givenName = "RICHARD",
            surname = "JEFFORD",
            birthDate = "10 FEBUARY 1920",
            birthPlace = "Greenfield , Indina",
            deathDate = "July 2010l",
            burialPlace = "Oak  Cemetary,Illnois",
        )
        val fixes = GenealogyGraph.auditPersonTypos(typoPerson)
        assertEquals("Richard", fixes["givenName"]?.second)
        assertEquals("Jefford", fixes["surname"]?.second)
        assertEquals("10 FEB 1920", fixes["birthDate"]?.second)
        assertEquals("Greenfield, Indiana", fixes["birthPlace"]?.second)
        assertEquals("July 2010", fixes["deathDate"]?.second)
        assertEquals("Oak Cemetery, Illinois", fixes["burialPlace"]?.second)
    }

    @Test fun computesPedigreeOriginsAndParsesTreeQuestionAnswers() {
        assertEquals("United States", GenealogyGraph.normalizeOriginCountry("London, Ohio, USA"))
        assertEquals("England", GenealogyGraph.normalizeOriginCountry("Lancashire, England"))
        assertEquals("Ireland", GenealogyGraph.normalizeOriginCountry("County Cork, Ireland"))
        assertEquals("Germany", GenealogyGraph.normalizeOriginCountry("Bavaria, Prussia"))
        assertEquals("Native American / Indigenous", GenealogyGraph.normalizeOriginCountry("Cherokee Nation, Indian Territory"))

        val people = mapOf(
            "me" to GenealogyPerson("me", "Alex", "Alex", "Smith", birthPlace = "Indiana, USA"),
            "dad" to GenealogyPerson("dad", "Bob", "Bob", "Smith", birthPlace = "Ohio, USA"),
            "mom" to GenealogyPerson("mom", "Sue", "Sue", "Jones", birthPlace = "Bavaria, Germany"),
            "pgf" to GenealogyPerson("pgf", "Tom", "Tom", "Smith", birthPlace = "County Cork, Ireland"),
            "pgm" to GenealogyPerson("pgm", "Ann", "Ann", "Smith", birthPlace = "Yorkshire, England"),
        )
        val parents = mapOf(
            "me" to listOf("dad" to "FATHER", "mom" to "MOTHER"),
            "dad" to listOf("pgf" to "FATHER", "pgm" to "MOTHER"),
        )
        val origins = GenealogyGraph.computePedigreeOrigins("me", people::get, { parents[it].orEmpty() })
        val byOrigin = origins.originPercentages.toMap()
        assertEquals(50.0, byOrigin["Germany"] ?: 0.0, 0.01)
        assertEquals(25.0, byOrigin["Ireland"] ?: 0.0, 0.01)
        assertEquals(25.0, byOrigin["England"] ?: 0.0, 0.01)

        val keywords = GenealogyGraph.expandQuestionKeywords("which of my ascestors are native American's")
        assertTrue(keywords.contains("cherokee"))
        assertTrue(GenealogyGraph.looksLikeTreeQuestion("what percent nationality am I"))
        assertTrue(!GenealogyGraph.looksLikeTreeQuestion("Jefford"))

        val qaJson = """{"candidates":[{"content":{"parts":[{"text":"{\"answer\":\"Your direct pedigree is 50% German, 25% Irish, and 25% English.\",\"mentionedPeople\":[{\"id\":\"@I2@\",\"name\":\"Sue Jones\",\"detail\":\"Mother · Bavaria, Germany\"}]}"}]}}]}"""
        val qa = GenealogyAiResearchEngine.parseTreeQuestionResponse(qaJson)
        assertNotNull(qa)
        assertTrue(qa!!.answer.contains("50% German"))
        assertEquals(1, qa.mentionedPeople.size)
        assertEquals("@I2@", qa.mentionedPeople[0].id)
    }

    @Test fun encodesAndDecodesGenealogyRoutes() {
        assertEquals(AppWorkspace.GENEALOGY, AppRoute.Genealogy.workspace)
        assertEquals(AppRoute.Genealogy, decodeAppRoute(encodeAppRoute(AppRoute.Genealogy)))
        val personRoute = AppRoute.GenealogyPerson("@I123@")
        assertEquals(AppWorkspace.GENEALOGY, personRoute.workspace)
        assertEquals(personRoute, decodeAppRoute(encodeAppRoute(personRoute)))
    }

    @Test fun parsesDailyFamilyStoryResponse() {
        val candidate = GenealogyDatabase.StoryCandidate(
            person = GenealogyPerson("@I55@", "Margaret Emily Snow", "Margaret", "Snow", sex = "F", birthYear = 1855, deathYear = 1921),
            relationshipLabel = "Paternal 3rd Great-Grandmother",
            notes = listOf("Settled in Carroll County, Arkansas and raised eight children on a frontier homestead."),
            events = emptyList(),
            spouses = listOf("Jonathan Wesley Hill"),
            childCount = 8,
        )
        val raw = """{"candidates":[{"content":{"parts":[{"text":"{\"headline\":\"Frontier Homestead Mother in Carroll County\",\"summary\":\"Your paternal 3rd great-grandmother Margaret Emily Snow lived in Carroll County, Arkansas from 1855 to 1921 and raised eight children with Jonathan Wesley Hill.\",\"highlight_fact\":\"Raised eight children in Carroll County, Arkansas\"}"}]}}]}"""
        val story = GenealogyAiResearchEngine.parseDailyStoryResponse(raw, candidate, "2026-12-30")
        assertNotNull(story)
        assertEquals("Frontier Homestead Mother in Carroll County", story!!.headline)
        assertEquals("@I55@", story.personId)
        assertEquals("Paternal 3rd Great-Grandmother", story.relationshipLabel)
        assertEquals("2026-12-30", story.storyDate)
        assertTrue(story.usedGemini)
    }

    @Test fun extractsHtmlResourceAndMinesMultiPersonSource() {
        val html = """
            <html><head>
            <title>Harold Jefford Obituary - Tell City, IN</title>
            <meta property="og:image" content="https://obits.example.com/photos/harold_portrait.jpg" />
            <style>body{color:red}</style>
            </head><body>
            <article><p>Harold Jefford, 82, of Tell City, Indiana passed away May 10, 2010.</p>
            <p>He was survived by his grandson Lee Jefford and sister Clara Jefford.</p></article>
            </body></html>
        """.trimIndent()
        assertEquals("Harold Jefford Obituary - Tell City, IN", GenealogyExternalArchives.extractHtmlTitle(html))
        val text = GenealogyExternalArchives.extractCleanHtmlText(html)
        assertTrue(text.contains("Harold Jefford, 82"))
        assertTrue(!text.contains("color:red"))
        val imgs = GenealogyExternalArchives.extractCandidateImages(html, "https://obits.example.com/harold")
        assertEquals(listOf("https://obits.example.com/photos/harold_portrait.jpg"), imgs)

        val archived = GenealogyExternalArchives.ArchivedWebResource(
            originalUrl = "https://vertexaisearch.cloud.google.com/redirect",
            finalUrl = "https://obits.example.com/harold",
            title = "Harold Jefford Obituary - Tell City, IN",
            mimeType = "text/plain",
            localFile = java.io.File("/tmp/test_src.txt"),
            extractedText = text,
            candidateImageUrls = imgs,
        )
        val network = mapOf(
            "@I1@" to GenealogyDatabase.FamilyNetworkMember(
                GenealogyPerson("@I1@", "Lee Jefford", "Lee", "Jefford", sex = "M"),
                "Subject",
            ),
            "@I2@" to GenealogyDatabase.FamilyNetworkMember(
                GenealogyPerson("@I2@", "Harold Jefford", "Harold", "Jefford", sex = "M", birthYear = 1928),
                "Paternal Grandfather",
            ),
        )
        val geminiJson = """
            {"candidates":[{"content":{"parts":[{"text":"{\"mentionedExistingIds\":[\"@I1@\",\"@I2@\"],\"existingPersonUpdates\":[{\"personId\":\"@I2@\",\"headline\":\"Confirm death date and portrait from obituary\",\"reasoning\":\"Obituary confirms Harold died 10 May 2010 in Tell City, Indiana.\",\"confidence\":92,\"deathDate\":\"10 MAY 2010\",\"deathPlace\":\"Tell City, Indiana\",\"imageUrl\":\"https://obits.example.com/photos/harold_portrait.jpg\"}],\"newRelatives\":[{\"anchorPersonId\":\"@I2@\",\"relationship\":\"SIBLING\",\"givenName\":\"Clara\",\"surname\":\"Jefford\",\"sex\":\"F\",\"confidence\":86,\"reasoning\":\"Obituary lists sister Clara Jefford as survivor.\"}]}"}]}}]}
        """.trimIndent()
        val mined = GenealogyAiResearchEngine.parseSourceMiningResponse(geminiJson, archived, network)
        assertNotNull(mined)
        assertEquals(listOf("@I1@", "@I2@"), mined!!.mentionedExistingIds)
        assertEquals(2, mined.proposals.size)
        val grandpaUpdate = mined.proposals[0]
        assertEquals("@I2@", grandpaUpdate.targetPersonId)
        assertEquals("10 MAY 2010", grandpaUpdate.proposedChanges.optString("deathDate"))
        assertEquals("/tmp/test_src.txt", grandpaUpdate.proposedChanges.optString("sourceArchivePath"))
        val newSister = mined.proposals[1]
        assertEquals("@I2@", newSister.targetPersonId)
        assertEquals("Add Sibling: Clara Jefford", newSister.headline)
        assertEquals("Clara", newSister.proposedChanges.optJSONObject("newRelative")?.optString("givenName"))
    }

    @Test fun cleansNoteSpacingAndBrokenNewlines() {
        val messy = "  John   moved to   Car-\nroll County , Indiana\nin 1854 and built\na homestead .\n\n\n\nSource: 1860 Census\n- Married Mary\n- 4 children  "
        val cleaned = GenealogyGraph.cleanNoteText(messy)
        assertEquals(
            "John moved to Carroll County, Indiana in 1854 and built a homestead.\n\nSource: 1860 Census\n- Married Mary\n- 4 children",
            cleaned,
        )
    }

    @Test fun classifiesRetryableGeminiFailuresAndFormatsErrors() {
        assertTrue(GenealogyAiResearchEngine.isRetryableGeminiFailure(java.net.SocketTimeoutException("timeout")))
        assertTrue(GenealogyAiResearchEngine.isRetryableGeminiFailure(java.io.EOFException("Connection reset")))
        assertTrue(GenealogyAiResearchEngine.isRetryableGeminiFailure(GenealogyAiResearchEngine.GeminiHttpException(503, "unavailable")))
        assertTrue(!GenealogyAiResearchEngine.isRetryableGeminiFailure(GenealogyAiResearchEngine.GeminiHttpException(401, "bad key")))
        assertTrue(GenealogyAiResearchEngine.formatAiNetworkError(java.net.SocketTimeoutException("timeout")).contains("retries"))
        assertTrue(GenealogyAiResearchEngine.formatAiNetworkError(java.net.UnknownHostException("host")).contains("internet"))
    }

    @Test fun formatsAndParsesStructuredDates() {
        assertEquals("14 JUN 1918", formatStructuredGedcomDate(GedcomDateQualifier.EXACT, 1918, 6, 14))
        assertEquals("ABT 1825", formatStructuredGedcomDate(GedcomDateQualifier.ABOUT, 1825, null, null))
        assertEquals("BEF MAY 1900", formatStructuredGedcomDate(GedcomDateQualifier.BEFORE, 1900, 5, null))
        assertEquals("AFT 28 FEB 1900", formatStructuredGedcomDate(GedcomDateQualifier.AFTER, 1900, 2, 31))
        assertEquals("29 FEB 2000", formatStructuredGedcomDate(GedcomDateQualifier.EXACT, 2000, 2, 29))

        val parsed = parseStructuredGedcomDate("BEF 14 JUN 1918")
        assertEquals(GedcomDateQualifier.BEFORE, parsed.qualifier)
        assertEquals(1918, parsed.year)
        assertEquals(6, parsed.month)
        assertEquals(14, parsed.day)

        val approx = parseStructuredGedcomDate("ABT 1852")
        assertEquals(GedcomDateQualifier.ABOUT, approx.qualifier)
        assertEquals(1852, approx.year)
        assertNull(approx.month)
        assertNull(approx.day)
    }

    @Test fun parsesStandardizedPlaceSearchResults() {
        val nominatimJson = """
            [
              {
                "name": "Tell City",
                "class": "boundary",
                "address": {"city": "Tell City", "county": "Perry County", "state": "Indiana", "country": "United States"}
              },
              {
                "name": "First Baptist Church",
                "class": "amenity",
                "address": {"town": "Tell City", "county": "Perry County", "state": "Indiana", "country": "United States"}
              }
            ]
        """.trimIndent()
        val nom = GenealogyExternalArchives.parseNominatimPlaceResults(nominatimJson)
        assertEquals(
            listOf(
                "Tell City, Perry County, Indiana, United States",
                "First Baptist Church, Tell City, Perry County, Indiana, United States",
            ),
            nom,
        )

        val openMeteoJson = """
            {"results":[{"name":"Greenfield","admin2":"Hancock County","admin1":"Indiana","country":"United States"}]}
        """.trimIndent()
        val om = GenealogyExternalArchives.parseOpenMeteoPlaceResults(openMeteoJson)
        assertEquals(listOf("Greenfield, Hancock County, Indiana, United States"), om)
    }

    @Test fun parsesAiEventExtractionEventUpdatesAndMigratedNotes() {
        val organizeJson = """
            {
              "candidates": [{
                "content": {"parts": [{
                  "text": "{\"proposals\":[{\"headline\":\"Organize life events from notes\",\"reasoning\":\"Moved 1920 census and military service details out of unstructured notes into discrete timeline events.\",\"confidence\":92,\"events\":[{\"label\":\"Census\",\"tag\":\"CENS\",\"dateRaw\":\"1920\",\"place\":\"Tell City, Perry County, Indiana\",\"description\":\"Listed as head of household, age 32, farmer.\",\"attribution\":\"1920 US Census\"}],\"eventUpdates\":[{\"eventId\":42,\"description\":\"Born on the family farm east of Greenfield.\"}],\"cleanedNotes\":[{\"noteId\":10,\"text\":\"Remembered by grandchildren for woodworking.\",\"remove\":false},{\"noteId\":11,\"text\":\"\",\"remove\":true}],\"deletedNoteIds\":[12]}]}"
                }]},
                "groundingMetadata": {"groundingChunks": [{"web": {"uri": "https://example.com/unrelated", "title": "Unrelated"}}]}
              }]
            }
        """.trimIndent()
        val parsed = GenealogyAiResearchEngine.parseGeminiValidationResponse(organizeJson)
        assertEquals(1, parsed.size)
        val prop = parsed[0]
        assertEquals("Record Cleanup", prop.sourceName)
        assertEquals("", prop.sourceUrl)

        val events = prop.proposedChanges.getJSONArray("events")
        assertEquals(1, events.length())
        assertEquals("CENS", events.getJSONObject(0).getString("tag"))
        assertEquals("1920 US Census", events.getJSONObject(0).getString("attribution"))

        val updates = prop.proposedChanges.getJSONArray("eventUpdates")
        assertEquals(1, updates.length())
        assertEquals(42L, updates.getJSONObject(0).getLong("eventId"))

        val cleanedNotes = prop.proposedChanges.getJSONArray("cleanedNotes")
        assertEquals(1, cleanedNotes.length())
        assertEquals(10L, cleanedNotes.getJSONObject(0).getLong("noteId"))

        val deletedIds = prop.proposedChanges.getJSONArray("deletedNoteIds")
        assertEquals(2, deletedIds.length())
        assertEquals(11L, deletedIds.getLong(0))
        assertEquals(12L, deletedIds.getLong(1))
    }

    @Test fun manualAttributionDefaultsToRootPersonNameAndRoundTripsInGedcom7() {
        val rootDefault = ManualAttribution.selfFor("Lee Jefford")
        assertTrue(rootDefault.isSelf)
        assertEquals("Lee Jefford", rootDefault.displayLabel)
        assertEquals("Lee Jefford · Family conversation", ManualAttribution.selfFor("Lee Jefford", detail = "Family conversation").displayLabel)
        assertEquals("Me", ManualAttribution.selfFor(null).displayLabel)
        assertEquals("Family Bible · Page 12", ManualAttribution(label = "Family Bible", detail = "Page 12").displayLabel)

        val person = GenealogyPerson("@I1@", "Jane Doe", "Jane", "Doe", sex = "F", birthDate = "1920")
        val events = listOf(
            GenealogyEvent(
                personId = "@I1@",
                tag = "RESI",
                label = "Residence",
                dateRaw = "1940",
                year = 1940,
                place = "Greenfield, Indiana",
                description = "Lived on Main Street",
                attribution = "Lee Jefford",
                sourceId = "@S_SELF@",
            ),
        )
        val notes = listOf(
            GenealogyNote(ownerId = "@I1@", text = "Loved gardening.", attribution = "Aunt Beth", sourceId = "@S2@"),
        )
        val family = GenealogyFamily(
            id = "@F1@",
            husbandId = "@I2@",
            wifeId = "@I1@",
            marriageDate = "1942",
            marriageYear = 1942,
            marriagePlace = "Indiana",
            marriageAttribution = "Family Bible",
            marriageSourceId = "@S3@",
        )
        val out = ByteArrayOutputStream()
        GedcomCodec.writeGedcom7(
            outputStream = out,
            forEachPerson = { emit -> emit(person, events, notes, emptyList(), emptyList(), listOf("@F1@")) },
            forEachFamily = { emit -> emit(family, emptyList()) },
            forEachSource = { emit ->
                emit(GenealogySourceRecord("@S_SELF@", "Me", author = "Lee", publication = "Personal knowledge"))
            },
        )
        var parsedEvents = emptyList<GenealogyEvent>()
        var parsedNotes = emptyList<GenealogyNote>()
        var parsedFamily: GenealogyFamily? = null
        GedcomCodec.importAuto(
            ByteArrayInputStream(out.toByteArray()),
            sink = object : GedcomRecordSink {
                override fun onPerson(person: GenealogyPerson, events: List<GenealogyEvent>, notes: List<GenealogyNote>, media: List<GenealogyMedia>) {
                    parsedEvents = events
                    parsedNotes = notes
                }
                override fun onFamily(family: GenealogyFamily, events: List<GenealogyEvent>, notes: List<GenealogyNote>) {
                    parsedFamily = family
                }
                override fun onSource(source: GenealogySourceRecord) = Unit
            },
        )
        val resi = parsedEvents.first { it.tag == "RESI" }
        assertEquals("@S_SELF@", resi.sourceId)
        assertEquals("Lee Jefford", resi.attribution)
        assertEquals("@S2@", parsedNotes.first().sourceId)
        assertEquals("Aunt Beth", parsedNotes.first().attribution)
        assertEquals("@S3@", parsedFamily?.marriageSourceId)
        assertEquals("Family Bible", parsedFamily?.marriageAttribution)
    }

    @Test
    fun `conflict resolution options prioritize removing unsupported birth date and offer ABT death year`() {
        val nellie = GenealogyPerson(
            id = "@I99@",
            fullName = "Nellie D Barnard",
            givenName = "Nellie D",
            surname = "Barnard",
            sex = "F",
            birthDate = "ABT 1897",
            birthYear = 1897,
            deathDate = "3 FEB 1896",
            deathYear = 1896,
            deathMonth = 2,
            deathDay = 3,
        )
        val proposal = GenealogyProposal(
            id = "conflict:nellie",
            kind = ProposalKind.CONFLICT,
            personId = nellie.id,
            personName = "Nellie D Barnard (1897–1896)",
            confidence = 95,
            sourceName = "Gemini Checked",
            headline = "Death (1896) precedes birth (1897)",
            reasoning = "Recorded death is earlier than recorded birth.",
        )

        val options = buildConflictResolutionOptions(nellie, proposal)
        assertTrue(options.size >= 4)
        assertEquals("Remove birth date", options.first().label)
        assertTrue(options.first().clearBirthDate)
        assertTrue(options.first().recommended)
        assertTrue(options.any { it.birthDate == "ABT 1896" })
        assertTrue(options.any { it.birthDate == "BEF 1896" })
        assertTrue(options.any { it.clearDeathDate })

        // AI-suggested resolution should appear first and deduplicate matching deterministic entry
        val withAiJson = proposal.copy(
            proposedChangesJson = """{"resolutions":[{"label":"Set birth to ABT 1896 (stillbirth)","detail":"Match confirmed death year.","birthDate":"ABT 1896"}]}""",
        )
        val merged = buildConflictResolutionOptions(nellie, withAiJson)
        assertTrue(merged.first().fromAi)
        assertEquals("ABT 1896", merged.first().birthDate)
        assertEquals(1, merged.count { it.birthDate == "ABT 1896" })
    }

    @Test
    fun `gemini validation parser extracts clearBirthDate, resolutions, and directed prompts include user tweak`() {
        val rawResponse = """
            {
              "candidates": [{
                "content": {
                  "parts": [{
                    "text": "{\"proposals\":[{\"headline\":\"Confirm death 3 Feb 1896 and remove unsupported birth\",\"reasoning\":\"Burial confirms death on 3 Feb 1896; birth ABT 1897 has no support.\",\"confidence\":88,\"sourceName\":\"Find A Grave\",\"sourceUrl\":\"https://findagrave.com/123\",\"clearBirthDate\":true,\"deathDate\":\"3 FEB 1896\",\"resolutions\":[{\"label\":\"Remove birth date\",\"detail\":\"Clear ABT 1897.\",\"clearBirthDate\":true},{\"label\":\"Set birth to ABT 1896\",\"detail\":\"Infant death.\",\"birthDate\":\"ABT 1896\"}]}]}"
                  }]
                }
              }]
            }
        """.trimIndent()
        val parsed = GenealogyAiResearchEngine.parseGeminiValidationResponse(rawResponse)
        assertEquals(1, parsed.size)
        val changes = parsed.first().proposedChanges
        assertTrue(changes.optBoolean("clearBirthDate"))
        assertEquals("3 FEB 1896", changes.optString("deathDate"))
        assertEquals(2, changes.optJSONArray("resolutions")?.length())

        val detail = GenealogyPersonDetail(
            person = GenealogyPerson("@I99@", "Nellie D Barnard", "Nellie D", "Barnard", birthDate = "ABT 1897", deathDate = "3 FEB 1896"),
            parents = emptyList(),
            spouseGroups = emptyList(),
            siblings = emptyList(),
            events = emptyList(),
            notes = emptyList(),
            media = emptyList(),
            sources = emptyList(),
        )
        val existingProposal = GenealogyProposal(
            id = "ev:1",
            kind = ProposalKind.EVIDENCE,
            personId = "@I99@",
            personName = "Nellie D Barnard",
            confidence = 85,
            sourceName = "Find A Grave",
            headline = "Add burial event",
            reasoning = "Buried at Eden Cemetery.",
            proposedChangesJson = """{"burialPlace":"Eden Cemetery"}""",
        )
        val revPrompt = GenealogyAiResearchEngine.buildProposalRevisionPrompt(
            detail = detail,
            currentProposal = existingProposal,
            userDirection = "Keep the burial event, and also remove the birth date.",
        )
        assertTrue(revPrompt.contains("USER DIRECTION / TWEAK REQUESTED:"))
        assertTrue(revPrompt.contains("Keep the burial event, and also remove the birth date."))
        assertTrue(revPrompt.contains("Eden Cemetery"))
    }

    @Test
    fun `family connection validation prompt, parser, and parent-unlink conflict resolution work together`() {
        val john = GenealogyPerson(
            id = "@I10@",
            fullName = "John Cooksey",
            givenName = "John",
            surname = "Cooksey",
            sex = "M",
            birthDate = "1750",
            birthYear = 1750,
            deathDate = "1809",
            deathYear = 1809,
            deathPlace = "Kentucky",
        )
        val emily = GenealogyPerson(
            id = "@I11@",
            fullName = "Emily Evaline Cooksey",
            givenName = "Emily Evaline",
            surname = "Cooksey",
            sex = "F",
            birthDate = "1862",
            birthYear = 1862,
            deathDate = "1930",
            deathYear = 1930,
        )
        val detail = GenealogyPersonDetail(
            person = emily,
            parents = listOf(john),
            spouseGroups = emptyList(),
            siblings = emptyList(),
            events = emptyList(),
            notes = emptyList(),
            media = emptyList(),
            sources = emptyList(),
        )
        val prompt = GenealogyAiResearchEngine.buildGeminiPrompt(detail, emptyList())
        assertTrue(prompt.contains("VALIDATE EVERY RECORDED FAMILY CONNECTION"))
        assertTrue(prompt.contains("[id=@I10@] John Cooksey"))
        assertTrue(prompt.contains("connectionFixes"))
        assertTrue(prompt.contains("connectionWarnings"))

        val conflictProposal = GenealogyProposal(
            id = "conflict:emily",
            kind = ProposalKind.CONFLICT,
            personId = emily.id,
            personName = "Emily Evaline Cooksey (1862 – 1930)",
            confidence = 96,
            sourceName = "Local Tree Audit",
            headline = "Born (1862) after parent John Cooksey died (1809)",
            reasoning = "Emily Evaline Cooksey is recorded born in 1862, after parent John Cooksey's death in 1809.",
        )
        val options = buildConflictResolutionOptions(emily, conflictProposal, listOf(john))
        assertEquals("@I10@", options.first().targetPersonId)
        assertTrue(options.first().clearDeathDate)
        val unlinkOpt = options.firstOrNull { it.unlinkParentId == "@I10@" }
        assertNotNull(unlinkOpt)
        assertTrue(unlinkOpt!!.label.contains("Unlink parent John Cooksey"))
        assertFalse(unlinkOpt.recommended)

        val rawResponse = """
            {
              "candidates": [{
                "content": {
                  "parts": [{
                    "text": "{\"proposals\":[{\"headline\":\"Unlink mislinked father John Cooksey (d. 1809)\",\"reasoning\":\"1880 Census shows Emily's father was William Cooksey, not John Cooksey who died in 1809.\",\"confidence\":91,\"sourceName\":\"1880 US Census\",\"sourceUrl\":\"https://familysearch.org/ark/123\",\"connectionFixes\":[{\"action\":\"UNLINK_PARENT\",\"relatedPersonId\":\"@I10@\",\"relatedPersonName\":\"John Cooksey\"},{\"action\":\"ADD_FATHER\",\"givenName\":\"William\",\"surname\":\"Cooksey\",\"birthDate\":\"1830\"}],\"connectionWarnings\":[{\"headline\":\"Parent John Cooksey died 53 years before Emily's birth\",\"reasoning\":\"John Cooksey died in 1809 while Emily was born in 1862.\",\"relatedPersonId\":\"@I10@\",\"relatedPersonName\":\"John Cooksey\",\"relationship\":\"PARENT\",\"confidence\":95}]}]}"
                  }]
                }
              }]
            }
        """.trimIndent()
        val parsed = GenealogyAiResearchEngine.parseGeminiValidationResponse(rawResponse)
        assertEquals(1, parsed.size)
        val changes = parsed.first().proposedChanges
        val fixes = changes.optJSONArray("connectionFixes")
        assertEquals(2, fixes?.length())
        assertEquals("UNLINK_PARENT", fixes?.optJSONObject(0)?.optString("action"))
        assertEquals("@I10@", fixes?.optJSONObject(0)?.optString("relatedPersonId"))
        assertEquals("ADD_FATHER", fixes?.optJSONObject(1)?.optString("action"))
        val warnings = changes.optJSONArray("connectionWarnings")
        assertEquals(1, warnings?.length())
        assertEquals("PARENT", warnings?.optJSONObject(0)?.optString("relationship"))
    }

    @Test
    fun `gdz archive round-trips supporting source documents, person-source links, and external photos`() {
        val tempRoot = java.nio.file.Files.createTempDirectory("gdz-roundtrip-test").toFile()
        try {
            val exportMediaDir = java.io.File(tempRoot, "export_media").apply { mkdirs() }
            val exportSourcesDir = java.io.File(tempRoot, "export_sources").apply { mkdirs() }
            val importMediaDir = java.io.File(tempRoot, "import_media").apply { mkdirs() }
            val importSourcesDir = java.io.File(tempRoot, "import_sources").apply { mkdirs() }

            val capturedPhoto = java.io.File(exportMediaDir, "nellie_grave.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val archivedDoc = java.io.File(exportSourcesDir, "findagrave_nellie.html").apply {
                writeText("<html><body>Nellie D Barnard — Eden Cemetery, d. 3 Feb 1896</body></html>")
            }

            val person = GenealogyPerson(
                id = "@I1@",
                fullName = "Nellie D Barnard",
                givenName = "Nellie D",
                surname = "Barnard",
                sex = "F",
                deathDate = "3 FEB 1896",
                primaryPhotoFileName = "external_portrait.png",
            )
            val media = listOf(
                GenealogyMedia(
                    ownerId = "@I1@",
                    filePath = "media/nellie_grave.jpg",
                    fileName = "nellie_grave.jpg",
                    title = "Grave photo",
                    isPrimary = false,
                    localCachedPath = capturedPhoto.absolutePath,
                    sourceUrl = "https://findagrave.com/img/1",
                ),
                GenealogyMedia(
                    ownerId = "@I1@",
                    filePath = "media/external_portrait.png",
                    fileName = "external_portrait.png",
                    title = "Family portrait",
                    isPrimary = true,
                ),
            )
            val source = GenealogySourceRecord(
                id = "@S10@",
                title = "Find A Grave — Eden Cemetery",
                author = "Find A Grave",
                publication = "findagrave.com",
                url = "https://findagrave.com/memorial/123",
                localArchivePath = archivedDoc.absolutePath,
                mimeType = "text/html",
                excerpt = "Buried in Eden Cemetery on 3 Feb 1896.",
            )

            val gdzBytes = ByteArrayOutputStream()
            GedcomCodec.writeGdzArchive(
                outputStream = gdzBytes,
                capturedMediaFiles = listOf(capturedPhoto),
                capturedSourceFiles = listOf(archivedDoc),
                extraMediaEntries = listOf("external_portrait.png" to { ByteArrayInputStream(byteArrayOf(9, 8, 7, 6)) }),
                writeGedcomBody = { out ->
                    GedcomCodec.writeGedcom7(
                        outputStream = out,
                        forEachPerson = { emit -> emit(person, emptyList(), emptyList(), media, emptyList(), emptyList()) },
                        forEachFamily = { _ -> },
                        forEachSource = { emit -> emit(source) },
                        mediaArchivePathMapper = { m -> "media/${m.fileName}" },
                        personSourceIdsProvider = { pid -> if (pid == "@I1@") listOf("@S10@") else emptyList() },
                        sourceArchivePathMapper = { s -> if (s.id == "@S10@") "sources/${archivedDoc.name}" else "" },
                    )
                },
            )

            var importedMedia = emptyList<GenealogyMedia>()
            var importedLinks = emptyList<Pair<String, String>>()
            val importedSources = mutableListOf<GenealogySourceRecord>()
            val summary = GedcomCodec.importAuto(
                inputStream = ByteArrayInputStream(gdzBytes.toByteArray()),
                extractedMediaDir = importMediaDir,
                extractedSourcesDir = importSourcesDir,
                sink = object : GedcomRecordSink {
                    override fun onPerson(person: GenealogyPerson, events: List<GenealogyEvent>, notes: List<GenealogyNote>, media: List<GenealogyMedia>) {
                        importedMedia = media
                    }
                    override fun onFamily(family: GenealogyFamily, events: List<GenealogyEvent>, notes: List<GenealogyNote>) = Unit
                    override fun onSource(source: GenealogySourceRecord) {
                        importedSources.add(source)
                    }
                    override fun onPersonSourceLinks(personId: String, links: List<Pair<String, String>>) {
                        if (personId == "@I1@") importedLinks = links
                    }
                },
            )

            assertEquals(2, summary.extractedMediaFiles)
            assertEquals(1, summary.extractedSourceFiles)
            assertTrue(java.io.File(importMediaDir, "nellie_grave.jpg").isFile)
            assertTrue(java.io.File(importMediaDir, "external_portrait.png").isFile)
            val restoredDoc = java.io.File(importSourcesDir, "findagrave_nellie.html")
            assertTrue(restoredDoc.isFile)
            assertTrue(restoredDoc.readText().contains("Eden Cemetery"))

            assertEquals(1, importedLinks.size)
            assertEquals("@S10@", importedLinks.first().first)
            assertEquals(1, importedSources.size)
            assertEquals("sources/findagrave_nellie.html", importedSources.first().localArchivePath)
            assertEquals("text/html", importedSources.first().mimeType)
            assertEquals("Buried in Eden Cemetery on 3 Feb 1896.", importedSources.first().excerpt)
            assertEquals("https://findagrave.com/img/1", importedMedia.first { it.fileName == "nellie_grave.jpg" }.sourceUrl)
            assertTrue(importedMedia.first { it.fileName == "external_portrait.png" }.isPrimary)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun sourceCaptureRejectsUnsupportedBrowserAndLoginWallsAndExtractsJsonLd() {
        val brokenFamilySearch = """
            TITLE: FamilySearch.org
            URL: https://www.familysearch.org/en/tree/person/details/9V4F-NZZ
            REDIRECT_URL: https://www.familysearch.org/tree/person/details/9V4F-NZZ
            CAPTURED_AT: 2026-12-30T19:11:00.226110Z
            ----------------------------------------

            FamilySearch.org
            Your web browser is not fully supported. Please update to the latest version to enjoy all that FamilySearch has to offer.
        """.trimIndent()

        assertNotNull(
            GenealogyExternalArchives.isUnusableWebCapture(
                title = "FamilySearch.org",
                extractedText = "FamilySearch.org\nYour web browser is not fully supported. Please update to the latest version to enjoy all that FamilySearch has to offer.",
                finalUrl = "https://www.familysearch.org/en/tree/person/details/9V4F-NZZ",
            ),
        )
        assertNotNull(GenealogyExternalArchives.inspectArchivedTextFileForBrokenCapture(brokenFamilySearch))
        assertNotNull(
            GenealogyExternalArchives.isUnusableWebCapture(
                title = "Just a moment...",
                extractedText = "Checking your browser before accessing findagrave.com. Enable JavaScript and cookies to continue.",
                finalUrl = "https://www.findagrave.com/memorial/12345",
            ),
        )
        assertNotNull(
            GenealogyExternalArchives.isUnusableWebCapture(
                title = "Sign In",
                extractedText = "Sign in to FamilySearch to view tree details.",
                finalUrl = "https://ident.familysearch.org/auth/login",
            ),
        )

        val friendlyFsTitle = GenealogyExternalArchives.deriveFriendlySourceTitle(
            rawTitle = "FamilySearch.org",
            url = "https://www.familysearch.org/en/tree/person/details/9V4F-NZZ",
        )
        assertEquals("FamilySearch Profile 9V4F-NZZ", friendlyFsTitle)
        assertEquals(
            "Find A Grave Memorial #987654 (Nellie Barnard)",
            GenealogyExternalArchives.deriveFriendlySourceTitle(
                rawTitle = "Find a Grave",
                url = "https://www.findagrave.com/memorial/987654/nellie-barnard",
            ),
        )
        assertEquals(
            "I1909_FamilySearch_9V4F-NZZ",
            GenealogyExternalArchives.buildSourceFileStem(
                personId = "@I1909@",
                sourceName = "FamilySearch.org",
                url = "https://www.familysearch.org/en/tree/person/details/9V4F-NZZ",
            ),
        )

        val htmlWithJsonLd = """
            <html>
              <head>
                <title>Nellie Barnard (1896) - Find a Grave</title>
                <meta property="og:description" content="Nellie Barnard died 3 Feb 1896 and was buried at Eden Cemetery, Perry County, Indiana." />
                <script type="application/ld+json">
                  {
                    "@type": "Person",
                    "name": "Nellie Barnard",
                    "deathDate": "1896-02-03",
                    "deathPlace": {"name": "Perry County, Indiana"},
                    "image": "https://images.findagrave.com/photos/nellie.jpg"
                  }
                </script>
              </head>
              <body><p>Please enable JavaScript to view full comments.</p></body>
            </html>
        """.trimIndent()
        val structured = GenealogyExternalArchives.extractStructuredHtmlMetadata(
            html = htmlWithJsonLd,
            baseUrl = "https://www.findagrave.com/memorial/987654/nellie-barnard",
        )
        assertTrue(structured.summaryLines.any { it.contains("Nellie Barnard") })
        assertTrue(structured.summaryLines.any { it.contains("1896-02-03") })
        assertTrue(structured.summaryLines.any { it.contains("Eden Cemetery") })
        assertEquals(listOf("https://images.findagrave.com/photos/nellie.jpg"), structured.imageUrls)

        val verifiedFallback = """
            TITLE: FamilySearch Profile 9V4F-NZZ
            URL: https://www.familysearch.org/en/tree/person/details/9V4F-NZZ
            CAPTURE_STATUS: Verified reference (Site requires a newer interactive browser session — open URL in browser for full page)
            CAPTURED_AT: 2026-12-30T23:40:00Z
            ----------------------------------------

            Linked People: John Jefford (@I1909@)

            Citation Notes:
            - Confirmed 1920 US Census household in Perry County, Indiana.
        """.trimIndent()
        assertNull(GenealogyExternalArchives.inspectArchivedTextFileForBrokenCapture(verifiedFallback))
    }

    @Test
    fun sourceUrlVerificationRejectsHallucinatedFindAGraveAndWrongPersonRedirects() {
        val judson = GenealogyPerson(
            id = "@I50@",
            fullName = "Judson Wild",
            givenName = "Judson",
            surname = "Wild",
            sex = "M",
        )
        val hallucinatedUrl = "https://www.findagrave.com/memorial/113331610/judson-arthur-wild"
        val verifiedSearchUrls = listOf(
            "https://www.newportplaintalk.com/community/church_news/article_28608950.html",
            "https://www.familysearch.org/en/tree/person/details/ABCD-123",
        )

        // Hallucinated Find A Grave ID never returned by Google Search or open archives -> NOT backed
        assertFalse(GenealogyExternalArchives.isUrlBackedByVerifiedSources(hallucinatedUrl, verifiedSearchUrls))

        // Real memorial returned by grounding (even with slightly different name slug) -> backed by ID match
        assertTrue(
            GenealogyExternalArchives.isUrlBackedByVerifiedSources(
                "https://www.findagrave.com/memorial/999888/judson-wild",
                listOf("https://www.findagrave.com/memorial/999888/judson-a-wild"),
            ),
        )

        // Find A Grave redirect to a stranger's name slug -> rejected
        val redirectedStranger = GenealogyExternalArchives.ArchivedWebResource(
            originalUrl = hallucinatedUrl,
            finalUrl = "https://www.findagrave.com/memorial/113331610/john-robert-smith",
            title = "John Robert Smith - Find a Grave",
            mimeType = "text/plain",
            localFile = null,
            extractedText = "",
            candidateImageUrls = emptyList(),
            captureBlockedReason = "Site blocked automated download",
        )
        assertFalse(GenealogyExternalArchives.doesArchivedResourceMatchPerson(redirectedStranger, judson))

        // HTTP 404 dead URL -> rejected
        val deadPage = GenealogyExternalArchives.ArchivedWebResource(
            originalUrl = hallucinatedUrl,
            finalUrl = hallucinatedUrl,
            title = "Find A Grave Memorial #113331610",
            mimeType = "text/plain",
            localFile = null,
            extractedText = "",
            candidateImageUrls = emptyList(),
            captureBlockedReason = "Page not found (HTTP 404)",
        )
        assertFalse(GenealogyExternalArchives.doesArchivedResourceMatchPerson(deadPage, judson))

        // Legitimate matching article/memorial mentioning Judson Wild -> accepted
        val tempFile = java.io.File.createTempFile("wild_test", ".txt").apply {
            writeText("Judson Wild helped build Manning's Chapel Baptist Church in 1922.")
            deleteOnExit()
        }
        val validMatch = GenealogyExternalArchives.ArchivedWebResource(
            originalUrl = "https://www.newportplaintalk.com/article",
            finalUrl = "https://www.newportplaintalk.com/article",
            title = "Manning's Chapel Baptist Church",
            mimeType = "text/plain",
            localFile = tempFile,
            extractedText = "Judson Wild met on April 16, 1922 to begin building the new church.",
            candidateImageUrls = emptyList(),
        )
        assertTrue(GenealogyExternalArchives.doesArchivedResourceMatchPerson(validMatch, judson))
    }

    @Test
    fun zeroHallucinationRejectsBareHomepagesPardonOurInterruptionAndUnverifiedClaims() {
        // 1. Bare homepages and unresolved Google Search proxy redirects are always rejected
        assertTrue(GenealogyExternalArchives.isBareHomepageUrl("https://www.findagrave.com"))
        assertTrue(GenealogyExternalArchives.isBareHomepageUrl("https://www.maconfuneralhome.com/"))
        assertTrue(GenealogyExternalArchives.isBareHomepageUrl("https://yodernewsletter.org/index.html"))
        assertFalse(GenealogyExternalArchives.isBareHomepageUrl("https://www.findagrave.com/memorial/6283165/samuel_peel-sugg"))
        assertTrue(GenealogyExternalArchives.isUnresolvedProxyUrl("https://vertexaisearch.cloud.google.com/grounding-api-redirect/abc123"))
        assertFalse(
            GenealogyExternalArchives.isUrlBackedByVerifiedSources(
                "https://www.maconfuneralhome.com/",
                listOf("https://www.maconfuneralhome.com/"),
            ),
        )

        // 2. "Pardon Our Interruption" bot-blocker is unconditionally rejected even when > 1000 chars
        val longAkamaiBlock = "Pardon Our Interruption\n" +
            "As you were browsing something about your browser made us think you were a bot. " +
            "You're a power user moving through this website with super-human speed. " +
            " ".repeat(1100) + "Additional footer text."
        assertNotNull(
            GenealogyExternalArchives.isUnusableWebCapture(
                title = "Pardon Our Interruption",
                extractedText = longAkamaiBlock,
                finalUrl = "https://www.familysearch.org/tree/person/details/9V4H-G87",
            ),
        )
        assertTrue(GenealogyExternalArchives.isGenericSiteTitle("Pardon Our Interruption"))

        // 3. Deterministic claim-to-source verification keeps facts literally in the downloaded text
        //    and strips hallucinated dates, cemeteries, census events, and invented parents.
        val realMemorialText = """
            Samuel Peel Sugg
            Birth: 1869
            Death: 6 Jul 1950 (aged 80-81)
            Burial: Sugg Cemetery, Dryfork, Carroll County, Arkansas, USA
            Parents: Elijah Hiram Sugg (1831 - 1887) and Nancy Matilda Boydston Sugg (1840 - 1926)
            Spouse: Minnie Viola Stamps Sugg (1877 - 1942)
            Children: Katherine Sugg Maxwell (1899 - 1991), Thomas Rex Sugg (1919 - 1995)
        """.trimIndent()

        val mixedProposal = org.json.JSONObject().apply {
            put("birthDate", "1869") // Verified in text
            put("deathDate", "6 JUL 1950") // Verified in text
            put("burialPlace", "Sugg Cemetery, Dryfork, Carroll County, Arkansas") // Verified in text
            put("deathPlace", "Evergreen Hospital, Seattle, Washington") // Hallucinated — NOT in text!
            put(
                "events",
                org.json.JSONArray()
                    .put(org.json.JSONObject().put("label", "Census").put("dateRaw", "1880").put("place", "Dry Fork, Arkansas")) // Hallucinated year 1880
                    .put(org.json.JSONObject().put("label", "Burial").put("dateRaw", "JUL 1950").put("place", "Sugg Cemetery, Dryfork, Arkansas")), // Verified
            )
            put(
                "connectionFixes",
                org.json.JSONArray()
                    .put(org.json.JSONObject().put("action", "ADD_FATHER").put("givenName", "Elijah Hiram").put("surname", "Sugg").put("birthDate", "1831")) // Verified
                    .put(org.json.JSONObject().put("action", "ADD_MOTHER").put("givenName", "Sarah Elizabeth").put("surname", "Passmore").put("birthDate", "1860")), // Hallucinated!
            )
            put(
                "newRelative",
                org.json.JSONObject()
                    .put("relationship", "CHILD")
                    .put("givenName", "Fake")
                    .put("surname", "Child"),
            )
        }

        val result = GenealogyExternalArchives.verifyProposalClaimsAgainstSourceText(
            changes = mixedProposal,
            sourceText = realMemorialText,
            sourceTitle = "Samuel Peel Sugg (1869-1950) - Find a Grave",
        )
        assertEquals("1869", result.cleanedChanges.optString("birthDate"))
        assertEquals("6 JUL 1950", result.cleanedChanges.optString("deathDate"))
        assertEquals("Sugg Cemetery, Dryfork, Carroll County, Arkansas", result.cleanedChanges.optString("burialPlace"))
        assertEquals("", result.cleanedChanges.optString("deathPlace")) // Stripped!

        val keptEvents = result.cleanedChanges.optJSONArray("events")
        assertNotNull(keptEvents)
        assertEquals(1, keptEvents!!.length())
        assertEquals("Burial", keptEvents.getJSONObject(0).optString("label"))

        val keptFixes = result.cleanedChanges.optJSONArray("connectionFixes")
        assertNotNull(keptFixes)
        assertEquals(1, keptFixes!!.length())
        assertEquals("Elijah Hiram", keptFixes.getJSONObject(0).optString("givenName"))

        assertFalse(result.cleanedChanges.has("newRelative")) // Hallucinated child stripped!
        assertTrue(result.strippedClaims.size >= 4)
        assertTrue(result.verifiedQuote.isNotBlank())
    }

    @Test
    fun readableHtmlArchiveStripsBoilerplateAndFormatsCleanly() {
        val messyFindAGraveText = """
            Skip to main content
            Register
            Sign In
            Unlock Ad-Free Browsing & Support Find a Grave. Learn how
            Remove Ads
            Samuel Peel Sugg
            Birth
            1869
            Death
            6 Jul 1950 (aged 80–81)
            Burial
            Sugg Cemetery, Dryfork, Carroll County, Arkansas, USA
            Suggest Edits
            Report Duplicate
            Family Members
            Spouse
            Minnie Viola Stamps Sugg (1877 – 1942)
            Flower Delivery
            Plant Memorial Tree
        """.trimIndent()

        val cleaned = GenealogyExternalArchives.cleanSourceBoilerplateLines(messyFindAGraveText)
        assertFalse(cleaned.any { it.contains("Skip to main content", ignoreCase = true) })
        assertFalse(cleaned.any { it.contains("Remove Ads", ignoreCase = true) })
        assertFalse(cleaned.any { it.contains("Flower Delivery", ignoreCase = true) })
        assertTrue(cleaned.any { it.contains("Samuel Peel Sugg") })
        assertTrue(cleaned.any { it.contains("6 Jul 1950") })

        val html = GenealogyExternalArchives.buildReadableHtmlArchive(
            title = "Samuel Peel Sugg (1869–1950)",
            originalUrl = "https://www.findagrave.com/memorial/6283165/samuel_peel-sugg",
            capturedAtIso = "2026-12-31T13:00:00Z",
            structuredLines = listOf("Birth Date: 1869", "Death Date: 6 Jul 1950"),
            bodyText = messyFindAGraveText,
            captureStatus = "Archived offline copy from original web record",
        )
        assertTrue(html.startsWith("<!DOCTYPE html>"))
        assertTrue(html.contains("Extracted Key Facts"))
        assertTrue(html.contains("<h2>Family Members</h2>"))
        assertTrue(html.contains("Samuel Peel Sugg"))
        assertFalse(html.contains("Unlock Ad-Free Browsing"))
        assertNull(GenealogyExternalArchives.inspectArchivedTextFileForBrokenCapture(html))
    }

    @Test
    fun forensicConflictInvestigationPrioritizesParentDateErrorOverLazyUnlink() {
        val jenny = GenealogyPerson(
            id = "@I106401@",
            fullName = "Jenny Deacon",
            givenName = "Jenny",
            surname = "Deacon",
            sex = "F",
            birthDate = "1776",
            birthYear = 1776,
            birthPlace = "Milton Abbot, Devon, England",
            deathDate = "DEC 1835",
            deathYear = 1835,
            deathPlace = "Stoke Climsland, Cornwall, England",
        )
        val matthew = GenealogyPerson(
            id = "@I106408@",
            fullName = "Matthew Deacon",
            givenName = "Matthew",
            surname = "Deacon",
            sex = "M",
            birthDate = "21 FEB 1776",
            birthYear = 1776,
            birthPlace = "Milton Abbot, Devon, England",
        )
        val elizabeth = GenealogyPerson(
            id = "@I106409@",
            fullName = "Elizabeth Maynard",
            givenName = "Elizabeth",
            surname = "Maynard",
            sex = "F",
        )
        val parentFam = GenealogyFamily(
            id = "@F36206@",
            husbandId = matthew.id,
            wifeId = elizabeth.id,
            marriageDate = "21 FEB 1776",
            marriagePlace = "Milton Abbot, Devon, England",
        )
        val sharedNote = GenealogyNote(ownerId = jenny.id, text = "Information from the research of Dale Davis via hard copy 9 2007.")
        val jennyDetail = GenealogyPersonDetail(
            person = jenny,
            parents = listOf(matthew, elizabeth),
            spouseGroups = emptyList(),
            siblings = emptyList(),
            events = emptyList(),
            notes = listOf(sharedNote),
            media = emptyList(),
            sources = emptyList(),
        )
        val matthewDetail = GenealogyPersonDetail(
            person = matthew,
            parents = emptyList(),
            spouseGroups = listOf(GenealogySpouseGroup(family = parentFam, spouse = elizabeth, children = listOf(jenny))),
            siblings = emptyList(),
            events = emptyList(),
            notes = listOf(sharedNote.copy(ownerId = matthew.id)),
            media = emptyList(),
            sources = emptyList(),
        )

        // 1. Forensic diagnostics detect that Matthew's birth date is a copy-paste of his own marriage date
        val clues = GenealogyAiResearchEngine.buildForensicConflictClues(jennyDetail, listOf(matthewDetail))
        assertTrue(clues.any { it.contains("DATA-ENTRY COPY ERROR") && it.contains("21 FEB 1776") && it.contains("relatedPersonFixes") })
        assertTrue(clues.any { it.contains("CORROBORATING FAMILY LINK") })

        // 2. Deterministic resolution options recommend fixing Matthew's copied birth date FIRST (never auto-recommending unlink)
        val conflictProposal = GenealogyProposal(
            id = "conf:jenny",
            kind = ProposalKind.CONFLICT,
            personId = jenny.id,
            personName = "Jenny Deacon (1776 – 1835)",
            confidence = 90,
            sourceName = "Local Tree Audit",
            headline = "Parent Matthew Deacon born same year as Jenny",
            reasoning = "Matthew Deacon (b. 1776) and Jenny Deacon (b. 1776) have a 0-year gap.",
            proposedChangesJson = "{}",
        )
        val options = buildConflictResolutionOptions(jenny, conflictProposal, listOf(matthew, elizabeth), listOf(matthewDetail))
        val topRecommended = options.firstOrNull { it.recommended }
        assertNotNull(topRecommended)
        assertEquals(matthew.id, topRecommended!!.targetPersonId)
        assertTrue(topRecommended.clearBirthDate)
        assertNull(topRecommended.unlinkParentId)
        assertTrue(options.none { it.unlinkParentId != null && it.recommended })

        // 3. No-op stripping removes unchanged echoed vitals and duplicate vital events while preserving relatedPersonFixes
        val noisyChanges = org.json.JSONObject().apply {
            put("givenName", "Jenny")
            put("surname", "Deacon")
            put("birthDate", "1776")
            put("birthPlace", "Milton Abbot, Devon, England")
            put("deathDate", "DEC 1835")
            put(
                "events",
                org.json.JSONArray()
                    .put(org.json.JSONObject().put("label", "Birth").put("tag", "BIRT").put("dateRaw", "1776").put("place", "Milton Abbot, Devon, England"))
                    .put(org.json.JSONObject().put("label", "Death").put("tag", "DEAT").put("dateRaw", "DEC 1835").put("place", "Stoke Climsland, Cornwall, England")),
            )
            put(
                "relatedPersonFixes",
                org.json.JSONArray().put(
                    org.json.JSONObject()
                        .put("personId", matthew.id)
                        .put("personName", "Matthew Deacon")
                        .put("relationship", "Father")
                        .put("clearBirthDate", true),
                ),
            )
        }
        val stripped = GenealogyAiResearchEngine.stripRedundantNoOpChanges(noisyChanges, jennyDetail)
        assertFalse(stripped.has("givenName"))
        assertFalse(stripped.has("surname"))
        assertFalse(stripped.has("birthDate"))
        assertFalse(stripped.has("deathDate"))
        assertFalse(stripped.has("events"))
        assertTrue(stripped.has("relatedPersonFixes"))

        // 4. Claim verification keeps internal clearBirthDate on relatedPersonFixes while stripping unverified replacement years
        val relCheck = GenealogyExternalArchives.verifyProposalClaimsAgainstSourceText(
            changes = org.json.JSONObject().put(
                "relatedPersonFixes",
                org.json.JSONArray().put(
                    org.json.JSONObject()
                        .put("personId", matthew.id)
                        .put("clearBirthDate", true)
                        .put("deathDate", "1812"), // Not in source text -> must be stripped
                ),
            ),
            sourceText = "Matthew Deacon married Elizabeth Maynard on 21 Feb 1776 in Milton Abbot.",
        )
        val keptRel = relCheck.cleanedChanges.optJSONArray("relatedPersonFixes")
        assertNotNull(keptRel)
        assertEquals(1, keptRel!!.length())
        assertTrue(keptRel.getJSONObject(0).optBoolean("clearBirthDate"))
        assertEquals("", keptRel.getJSONObject(0).optString("deathDate"))
    }

    @Test
    fun sexCorrectionVerificationAndNoOpStrippingSupportParentheticalObituaryNotation() {
        // 1. Parse sex + additionalSources from Gemini validation JSON
        val geminiJson = org.json.JSONObject().put(
            "candidates",
            org.json.JSONArray().put(
                org.json.JSONObject().put(
                    "content",
                    org.json.JSONObject().put(
                        "parts",
                        org.json.JSONArray().put(
                            org.json.JSONObject().put(
                                "text",
                                """
                                {
                                  "proposals": [
                                    {
                                      "headline": "Correct Julian Jefford sex to Male & link obituary and school record",
                                      "reasoning": "Obituary lists Teresa (Julian) Jefford and school yearbook lists Julian on boys varsity team.",
                                      "confidence": 92,
                                      "sourceName": "Jo Ellen Crowley Obituary",
                                      "sourceUrl": "https://www.hiddenvalleyfuneralhomes.com/obituaries/jo-ellen-crowley",
                                      "additionalSources": [
                                        {
                                          "title": "Excelsior Springs High School Yearbook 1978",
                                          "url": "https://www.classmates.com/yearbooks/excelsior-springs-high-school/1978",
                                          "excerpt": "Julian Jefford pictured on boys varsity roster."
                                        },
                                        {
                                          "title": "Bare homepage should be dropped",
                                          "url": "https://www.findagrave.com/"
                                        }
                                      ],
                                      "sex": "Male"
                                    }
                                  ]
                                }
                                """.trimIndent(),
                            ),
                        ),
                    ),
                ),
            ),
        ).toString()

        val parsed = GenealogyAiResearchEngine.parseGeminiValidationResponse(geminiJson)
        assertEquals(1, parsed.size)
        val changes = parsed.first().proposedChanges
        assertEquals("M", changes.optString("sex"))
        val parsedExtra = changes.optJSONArray("additionalSources")
        assertNotNull(parsedExtra)
        assertEquals(1, parsedExtra!!.length())
        assertEquals(
            "https://www.classmates.com/yearbooks/excelsior-springs-high-school/1978",
            parsedExtra.getJSONObject(0).optString("url"),
        )

        // 2. stripRedundantNoOpChanges drops sex when unchanged, keeps sex when corrected
        val julianWrongSex = GenealogyPerson(
            id = "@I117652@",
            fullName = "Julian Jefford",
            givenName = "Julian",
            surname = "Jefford",
            sex = "F",
        )
        val julianDetail = GenealogyPersonDetail(
            person = julianWrongSex,
            parents = emptyList(),
            spouseGroups = emptyList(),
            siblings = emptyList(),
            events = emptyList(),
            notes = emptyList(),
            media = emptyList(),
        )
        val keptChange = GenealogyAiResearchEngine.stripRedundantNoOpChanges(
            org.json.JSONObject().put("sex", "Male"),
            julianDetail,
        )
        assertEquals("M", keptChange.optString("sex"))

        val droppedChange = GenealogyAiResearchEngine.stripRedundantNoOpChanges(
            org.json.JSONObject().put("sex", "Female"),
            julianDetail,
        )
        assertFalse(droppedChange.has("sex"))

        // 3. Source-text verification accepts male sex from parenthetical husband notation 'Teresa (Julian) Jefford'
        val obitCheck = GenealogyExternalArchives.verifyProposalClaimsAgainstSourceText(
            changes = org.json.JSONObject().put("sex", "M"),
            sourceText = "Survived by daughter Teresa (Julian) Jefford of Excelsior Springs, Missouri.",
            sourceTitle = "Jo Ellen Crowley Obituary",
            subjectGivenName = "Julian",
        )
        assertEquals("M", obitCheck.cleanedChanges.optString("sex"))

        // 4. Rejects unsupported sex claim when no gender cue appears in text
        val unsupportedSex = GenealogyExternalArchives.verifyProposalClaimsAgainstSourceText(
            changes = org.json.JSONObject().put("sex", "F"),
            sourceText = "Listed in the 1920 directory of Excelsior Springs, Missouri.",
            sourceTitle = "City Directory",
            subjectGivenName = "Julian",
        )
        assertFalse(unsupportedSex.cleanedChanges.has("sex"))
    }

    @Test
    fun additionalSourcesMergeDeduplicatesAndDetectsRichOfflineArchives() {
        val arr1 = org.json.JSONArray()
            .put(org.json.JSONObject().put("url", "https://www.hiddenvalleyfuneralhomes.com/obituaries/jo-ellen-crowley").put("title", "Primary Duplicate"))
            .put(org.json.JSONObject().put("url", "https://www.findagrave.com/memorial/555111/julian-jefford").put("title", "Find A Grave"))
            .put(org.json.JSONObject().put("url", "https://vertexaisearch.cloud.google.com/grounding-api-redirect/abc").put("title", "Proxy"))
            .put(org.json.JSONObject().put("url", "https://www.ancestry.com/").put("title", "Homepage"))
        val arr2 = org.json.JSONArray()
            .put(org.json.JSONObject().put("url", "https://www.findagrave.com/memorial/555111/julian-a-jefford").put("title", "Same Memorial Different Slug").put("archivePath", "/tmp/fg.html"))
            .put(org.json.JSONObject().put("url", "https://www.classmates.com/yearbooks/excelsior-springs/1978").put("title", "Yearbook").put("archivePath", "/tmp/yb.html"))

        val merged = GenealogyAiResearchEngine.mergeAdditionalSourcesArrays(
            primaryUrl = "https://www.hiddenvalleyfuneralhomes.com/obituaries/jo-ellen-crowley",
            arrays = listOf(arr1, arr2),
        )
        assertEquals(2, merged.length())
        assertEquals("https://www.findagrave.com/memorial/555111/julian-jefford", merged.getJSONObject(0).optString("url"))
        assertEquals("https://www.classmates.com/yearbooks/excelsior-springs/1978", merged.getJSONObject(1).optString("url"))

        val tempDir = java.nio.file.Files.createTempDirectory("dr5_rich_test").toFile()
        try {
            val richHtml = java.io.File(tempDir, "rich.html").apply {
                writeText(
                    GenealogyExternalArchives.buildReadableHtmlArchive(
                        title = "Jo Ellen Crowley Obituary",
                        originalUrl = "https://www.hiddenvalleyfuneralhomes.com/obituaries/jo-ellen-crowley",
                        capturedAtIso = "2027-01-01T00:00:00Z",
                        structuredLines = emptyList(),
                        bodyText = "Survived by daughter Teresa (Julian) Jefford of Excelsior Springs, Missouri.",
                        captureStatus = "Archived offline copy from rendered web record",
                    ),
                )
            }
            val placeholderHtml = GenealogyExternalArchives.writeFallbackSourceArchive(
                title = "Blocked Source",
                originalUrl = "https://www.classmates.com/yearbooks/excelsior-springs/1978",
                summaryText = "Reference notes.",
                destDir = tempDir,
                fileStem = "placeholder",
                captureStatus = "Web reference only — open original URL in browser to verify",
            )
            assertTrue(GenealogyExternalArchives.isRichOfflineArchiveFile(richHtml))
            assertFalse(GenealogyExternalArchives.isRichOfflineArchiveFile(placeholderHtml))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun detectSexContradictionCatchesProfileMismatchAndPromptListsUnarchivedCitations() {
        val julian = GenealogyPerson(
            id = "@I117652@",
            fullName = "Julian Jefford",
            givenName = "Julian",
            surname = "Jefford",
            sex = "F",
        )
        val detail = GenealogyPersonDetail(
            person = julian,
            parents = emptyList(),
            spouseGroups = emptyList(),
            siblings = emptyList(),
            events = listOf(
                GenealogyEvent(
                    id = 10L,
                    personId = julian.id,
                    tag = "RESI",
                    label = "Residence",
                    dateRaw = "2021",
                    place = "Excelsior Springs, Missouri",
                    description = "Listed as husband of Teresa Jefford residing in Excelsior Springs in mother-in-law Jo Ellen Crowley's obituary.",
                    attribution = "Obituary of Jo Ellen Crowley (1944–2021), Hidden Valley Funeral Home of Lawson, Missouri",
                ),
            ),
            notes = listOf(
                GenealogyNote(
                    id = 20L,
                    ownerId = julian.id,
                    text = "Sex updated to Male (M). Standard obituary notation 'Teresa (Julian) Jefford' specifies Julian as the husband of daughter Teresa.",
                ),
            ),
            media = emptyList(),
            sources = emptyList(),
        )

        val sexFix = GenealogyAiResearchEngine.detectSexContradictionFromProfile(detail)
        assertNotNull(sexFix)
        assertEquals("M", sexFix!!.proposedChanges.optString("sex"))
        val deletedIds = sexFix.proposedChanges.optJSONArray("deletedNoteIds")
        assertNotNull(deletedIds)
        assertEquals(1, deletedIds!!.length())
        assertEquals(20L, deletedIds.getLong(0))

        // Once corrected to M, no contradiction is emitted
        assertNull(
            GenealogyAiResearchEngine.detectSexContradictionFromProfile(
                detail.copy(person = julian.copy(sex = "M")),
            ),
        )

        // Prompt explicitly lists missing archived sources and unarchived inline citations
        val prompt = GenealogyAiResearchEngine.buildGeminiPrompt(detail, emptyList())
        assertTrue(prompt.contains("Archived linked sources: (NONE"))
        assertTrue(prompt.contains("Unarchived inline citations needing live web URLs & offline copies"))
        assertTrue(prompt.contains("Obituary of Jo Ellen Crowley"))
    }

    @Test
    fun imageVettingRejectsBuildingsAndDistinguishesPortraitsFromHeadstones() {
        fun wrapGemini(jsonBody: String): String = org.json.JSONObject().put(
            "candidates",
            org.json.JSONArray().put(
                org.json.JSONObject().put(
                    "content",
                    org.json.JSONObject().put(
                        "parts",
                        org.json.JSONArray().put(org.json.JSONObject().put("text", jsonBody)),
                    ),
                ),
            ),
        ).toString()

        val buildingVerdict = GenealogyAiResearchEngine.parseImageVettingResponse(
            wrapGemini("""{"relevant": false, "category": "IRRELEVANT", "isPrimaryPortrait": false, "caption": "Funeral home exterior building"}"""),
        )
        assertNotNull(buildingVerdict)
        assertFalse(buildingVerdict!!.relevant)
        assertFalse(buildingVerdict.isPrimaryPortrait)

        val headstoneVerdict = GenealogyAiResearchEngine.parseImageVettingResponse(
            wrapGemini("""{"relevant": true, "category": "HEADSTONE", "isPrimaryPortrait": true, "caption": "Lawson Cemetery gravestone"}"""),
        )
        assertNotNull(headstoneVerdict)
        assertTrue(headstoneVerdict!!.relevant)
        assertFalse(headstoneVerdict.isPrimaryPortrait) // Headstones must not hijack primary face portrait

        val portraitVerdict = GenealogyAiResearchEngine.parseImageVettingResponse(
            wrapGemini("""{"relevant": true, "category": "PORTRAIT", "isPrimaryPortrait": true, "caption": "Portrait of Ella Marie Gardner"}"""),
        )
        assertNotNull(portraitVerdict)
        assertTrue(portraitVerdict!!.relevant)
        assertTrue(portraitVerdict.isPrimaryPortrait)
        assertEquals("Portrait of Ella Marie Gardner", portraitVerdict.caption)

        assertTrue(GenealogyExternalArchives.isLikelyNonPortraitImageUrl("https://cdn.example.com/funeral-home-building.jpg"))
        assertFalse(GenealogyExternalArchives.isLikelyNonPortraitImageUrl("https://cdn.example.com/tributes/ella-marie-gardner.jpg"))
    }
}
