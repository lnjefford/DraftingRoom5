package dev.draftingroom5.photos

import dev.draftingroom5.AppNavigationState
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
import java.time.LocalDate
import java.time.ZoneOffset

class PhotoArchiveTest {

    @Test
    fun parsesGoogleTakeoutMetadataSidecar() {
        val raw = """
            {
              "title": "PXL_20260714_152210.jpg",
              "description": "Campfire s'mores at Madison Campground",
              "photoTakenTime": { "timestamp": "1784042530", "formatted": "Jul 14, 2026" },
              "geoDataExif": { "latitude": 44.6468, "longitude": -110.8615, "altitude": 2070.0 },
              "people": [ { "name": "Liam" }, { "name": "Emma" } ]
            }
        """.trimIndent()

        val meta = PhotoArchiveCodec.parseTakeoutMetadataJson(raw)
        assertNotNull(meta)
        assertEquals("PXL_20260714_152210.jpg", meta!!.title)
        assertEquals("Campfire s'mores at Madison Campground", meta.description)
        assertEquals(1784042530_000L, meta.takenAtMillis)
        assertEquals(44.6468, meta.latitude!!, 0.0001)
        assertEquals(-110.8615, meta.longitude!!, 0.0001)
        assertEquals(listOf("Liam", "Emma"), meta.people)
    }

    @Test
    fun matchesTakeoutSidecarAcrossStandardTruncatedDuplicateAndEditedNames() {
        val jsons = listOf(
            "Takeout/Google Photos/Photos from 2026/IMG_001.jpg.supplemental-metadata.json",
            "Takeout/Google Photos/Photos from 2026/IMG_002.jpg.json",
            "Takeout/Google Photos/Photos from 2026/IMG_003.jpg.supplemental-metadata(1).json",
            "Takeout/Google Photos/Photos from 2026/IMG_004.jpg.suppl.json",
        ).associateBy { it.lowercase() }

        assertEquals(
            "Takeout/Google Photos/Photos from 2026/IMG_001.jpg.supplemental-metadata.json",
            PhotoArchiveCodec.matchTakeoutSidecarPath("Takeout/Google Photos/Photos from 2026/IMG_001.jpg", jsons),
        )
        assertEquals(
            "Takeout/Google Photos/Photos from 2026/IMG_002.jpg.json",
            PhotoArchiveCodec.matchTakeoutSidecarPath("Takeout/Google Photos/Photos from 2026/IMG_002-edited.jpg", jsons),
        )
        assertEquals(
            "Takeout/Google Photos/Photos from 2026/IMG_003.jpg.supplemental-metadata(1).json",
            PhotoArchiveCodec.matchTakeoutSidecarPath("Takeout/Google Photos/Photos from 2026/IMG_003(1).jpg", jsons),
        )
        assertEquals(
            "Takeout/Google Photos/Photos from 2026/IMG_004.jpg.suppl.json",
            PhotoArchiveCodec.matchTakeoutSidecarPath("Takeout/Google Photos/Photos from 2026/IMG_004.jpg", jsons),
        )
    }

    @Test
    fun extractsUserAlbumsAndIgnoresAutoYearAndTrashFolders() {
        assertEquals("Yellowstone 2026", PhotoArchiveCodec.extractTakeoutAlbumName("Takeout/Google Photos/Yellowstone 2026/PXL_1.jpg"))
        assertEquals("", PhotoArchiveCodec.extractTakeoutAlbumName("Takeout/Google Photos/Photos from 2026/PXL_1.jpg"))
        assertTrue(PhotoArchiveCodec.isIgnoredTakeoutEntry("Takeout/Google Photos/Trash/deleted.jpg"))
        assertTrue(PhotoArchiveCodec.isIgnoredTakeoutEntry("__MACOSX/Takeout/._IMG_1.jpg"))
        assertFalse(PhotoArchiveCodec.isIgnoredTakeoutEntry("Takeout/Google Photos/Photos from 2026/PXL_1.jpg"))
    }

    @Test
    fun enforcesStartDateCutoffAccurately() {
        val may31 = LocalDate.of(2026, 5, 31).atTime(23, 59).toInstant(ZoneOffset.UTC).toEpochMilli()
        val june1 = LocalDate.of(2026, 6, 1).atTime(0, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val june15 = LocalDate.of(2026, 6, 15).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

        assertFalse(PhotoArchiveCodec.isOnOrAfterStartDate(may31, "2026-06-01"))
        assertTrue(PhotoArchiveCodec.isOnOrAfterStartDate(june1, "2026-06-01"))
        assertTrue(PhotoArchiveCodec.isOnOrAfterStartDate(june15, "2026-06-01"))
        assertTrue(PhotoArchiveCodec.isOnOrAfterStartDate(may31, ""))
    }

    @Test
    fun roundTripsCanonicalIndexConfigAndIntakeQueueWithPublishRecords() {
        val album = PhotoAlbumRecord(
            id = "alb-1",
            title = "Yellowstone Trip",
            folderName = "2026-07 Yellowstone Trip",
            year = 2026,
            startDateIso = "2026-07-12",
            endDateIso = "2026-07-16",
            locationSummary = "Yellowstone National Park",
            notesMarkdown = "Great family trip to Old Faithful and Madison.",
            tags = listOf("camping", "yellowstone"),
        )
        val photo = ArchivedPhotoRecord(
            id = "ph-1",
            sha256 = "abc123",
            archiveRelPath = "2026/2026-07 Yellowstone Trip/2026-07-14_15-22-10_PXL_1.jpg",
            originalFileName = "PXL_1.jpg",
            mimeType = "image/jpeg",
            mediaType = PhotoMediaType.PHOTO,
            sizeBytes = 2_400_000L,
            takenAtMillis = 1784042530_000L,
            takenDateIso = "2026-07-14",
            sourceLabel = "Wife's Photos",
            albumId = album.id,
            albumTitle = album.title,
            latitude = 44.6468,
            longitude = -110.8615,
            locationLabel = "Madison Campground",
            caption = "Evening campfire",
            tags = listOf("campfire", "summer"),
            peopleTags = listOf("Liam"),
            publishedTo = mapOf("immich" to PhotoPublishRecord("immich", "asset-99", album.title, 1784050000_000L)),
        )
        val index = PhotoArchiveIndex(
            albums = listOf(album),
            photos = listOf(photo),
            skippedHashes = setOf("skip-hash-1"),
        )

        val decodedIndex = PhotoArchiveCodec.decodeArchiveIndex(PhotoArchiveCodec.encodeArchiveIndex(index))
        assertEquals(1, decodedIndex.albums.size)
        assertEquals("Yellowstone Trip", decodedIndex.albums.first().title)
        assertEquals(1, decodedIndex.photos.size)
        assertEquals("asset-99", decodedIndex.photos.first().publishedTo["immich"]?.externalId)
        assertTrue("skip-hash-1" in decodedIndex.skippedHashes)

        val md = PhotoArchiveCodec.renderAlbumMarkdown(album, listOf(photo))
        assertTrue(md.contains("# Yellowstone Trip"))
        assertTrue(md.contains("Great family trip to Old Faithful"))
        assertTrue(md.contains("2026-07-14_15-22-10_PXL_1.jpg"))
        assertTrue(md.contains("Evening campfire"))

        val config = PhotoArchiveConfig(
            archiveTarget = ArchiveStorageTarget(PhotoLocationKind.GOOGLE_DRIVE_FOLDER, "folder-root", "Family Photos Archive"),
            sources = listOf(
                PhotoIntakeSource(
                    id = "s1",
                    label = "Wife's Photos",
                    folderRef = "folder-wife",
                    mode = PhotoSourceMode.TRIAGE,
                    startDateIso = "2026-06-01",
                    processedZipKeys = setOf("drive:zip1"),
                ),
            ),
        )
        val decodedConfig = PhotoArchiveCodec.decodeConfig(PhotoArchiveCodec.encodeConfig(config))
        assertEquals("folder-root", decodedConfig.archiveTarget.folderRef)
        assertEquals("2026-06-01", decodedConfig.sources.first().startDateIso)
        assertTrue("drive:zip1" in decodedConfig.sources.first().processedZipKeys)
    }

    @Test
    fun clustersItemsIntoCandidateAlbumsWithoutDroppingAnyPhotos() {
        val day1 = LocalDate.of(2026, 7, 14).atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val day1Later = LocalDate.of(2026, 7, 14).atTime(10, 0, 2).toInstant(ZoneOffset.UTC).toEpochMilli() // 2s apart, must NOT be dropped
        val monthLater = LocalDate.of(2026, 8, 20).atTime(18, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

        val items = listOf(
            sampleIntake("i1", day1, "2026-07-14", takeoutAlbum = ""),
            sampleIntake("i2", day1Later, "2026-07-14", takeoutAlbum = ""),
            sampleIntake("i3", monthLater, "2026-08-20", takeoutAlbum = "Beach Weekend"),
        )
        val suggestions = PhotoArchiveCodec.clusterItemsIntoCandidateAlbums(items)
        assertEquals(2, suggestions.size)
        val allAssignedIds = suggestions.flatMap { it.itemIds }.toSet()
        assertEquals(setOf("i1", "i2", "i3"), allAssignedIds)
        assertTrue(suggestions.any { it.suggestedTitle == "Beach Weekend" && it.itemIds == listOf("i3") })
    }

    @Test
    fun parsesAiJsonResponsesAndSupportsLocalArchiveSearch() {
        val analysis = PhotoAiAssistant.parsePhotoAnalysisJson(
            """```json
            {"caption":"Kids roasting marshmallows by the campfire","tags":["Campfire","Summer","Family"],"locationHint":"Campground"}
            ```""",
        )
        assertNotNull(analysis)
        assertEquals("Kids roasting marshmallows by the campfire", analysis!!.caption)
        assertEquals(listOf("campfire", "summer", "family"), analysis.tags)

        val album = PhotoAlbumRecord(id = "a1", title = "Beach Trip", folderName = "2026-08 Beach Trip", year = 2026, startDateIso = "2026-08-02", tags = listOf("ocean", "summer"))
        val photo = ArchivedPhotoRecord(
            id = "p1",
            sha256 = "h1",
            archiveRelPath = "2026/2026-08 Beach Trip/2026-08-02_10-00-00_IMG.jpg",
            originalFileName = "IMG.jpg",
            mimeType = "image/jpeg",
            mediaType = PhotoMediaType.PHOTO,
            sizeBytes = 1000L,
            takenAtMillis = 1785664800_000L,
            takenDateIso = "2026-08-02",
            sourceLabel = "My Photos",
            albumId = "a1",
            albumTitle = "Beach Trip",
            caption = "Sandcastle on the shore",
            tags = listOf("sandcastle", "beach"),
        )
        val index = PhotoArchiveIndex(albums = listOf(album), photos = listOf(photo))
        val local = PhotoAiAssistant.localSearchArchive(index, "sandcastle")
        assertEquals(listOf("p1"), local.matchedPhotoIds)

        val aiParsed = PhotoAiAssistant.parseSearchAnswerJson(
            """{"answer":"Found your sandcastle photo from Beach Trip.","matchedAlbumIds":["a1","bogus"],"matchedPhotoIds":["p1"]}""",
            index,
        )
        assertNotNull(aiParsed)
        assertEquals(listOf("a1"), aiParsed!!.matchedAlbumIds)
        assertEquals(listOf("p1"), aiParsed.matchedPhotoIds)
    }

    @Test
    fun photosWorkspaceRouteRoundTripsAndSwitchesCleanly() {
        assertEquals(AppWorkspace.PHOTOS, AppRoute.Photos.workspace)
        assertEquals(AppRoute.Photos, decodeAppRoute(encodeAppRoute(AppRoute.Photos)))
        assertNull(decodeAppRoute("photos:extra"))

        val nav = AppNavigationState(listOf(AppRoute.Today))
        nav.switchWorkspace(AppWorkspace.PHOTOS)
        assertEquals(AppWorkspace.PHOTOS, nav.activeWorkspace)
        assertEquals(AppRoute.Photos, nav.current)
    }

    @Test
    fun parsesFlexibleFilenameAndExifDatesWithoutFalsePositives() {
        val cases = listOf(
            "1990-2-4 (Dustin_s 4th Birthday).mp4" to "1990-02-04",
            "1988-4-22 (Waters_ Easter with Grammie and Grandpa).mp4" to "1988-04-22",
            "1996 (Logan Wrestling).mp4" to "1996-01-01",
            "1990-7 (Playing in the back yard).mp4" to "1990-07-01",
            "Clip (October 15 2022 at 549 PM)~2.mp4" to "2022-10-15",
            "PXL_20230714_152210.jpg" to "2023-07-14",
            "DSC_0368.JPG" to null,
            "DSC_1998.JPG" to null,
            "IMG_2018.jpg" to null,
            "received_349611999349515.mp4" to null,
        )
        for ((name, expectedIso) in cases) {
            val ms = PhotoArchiveCodec.parseDateFromFileName(name)
            val got = ms?.let { PhotoArchiveCodec.toIsoDate(it) }
            assertEquals("Filename: $name", expectedIso, got)
        }

        val exifMs = PhotoArchiveCodec.parseExifDateString("2015:08:21 14:30:05")
        assertNotNull(exifMs)
        assertEquals("2015-08-21", PhotoArchiveCodec.toIsoDate(exifMs!!))
        assertNull(PhotoArchiveCodec.parseExifDateString("0000:00:00 00:00:00"))
    }

    @Test
    fun routesTrulyUndatedItemsToNeedsDateReviewWithoutFakingDates() {
        // No sidecar, no EXIF, no filename date -> must return null (never today/ZIP date)
        assertNull(PhotoArchiveCodec.resolveTakenAtMillisOrNull(null, "DSC_0368.JPG", null))

        // Embedded EXIF beats sidecar creationTime (upload date)
        val exifMs = PhotoArchiveCodec.parseExifDateString("2014:07:04 19:00:00")!!
        val uploadOnlySidecar = TakeoutSidecarMetadata(
            takenAtMillis = null,
            creationAtMillis = LocalDate.of(2026, 12, 31).atTime(17, 0).toInstant(ZoneOffset.UTC).toEpochMilli(),
        )
        assertEquals(exifMs, PhotoArchiveCodec.resolveTakenAtMillisOrNull(uploadOnlySidecar, "DSC_0368.JPG", exifMs))

        // Canonical helpers for undated items
        assertEquals("", PhotoArchiveCodec.toIsoDate(0L))
        assertEquals("DSC_0368.JPG", PhotoArchiveCodec.buildCanonicalArchiveFileName(0L, "DSC_0368.JPG"))
        assertEquals(PhotoArchiveCodec.NEEDS_DATE_REVIEW_FOLDER, PhotoArchiveCodec.archiveYearFolderName(0))
        assertTrue(PhotoArchiveCodec.isOnOrAfterStartDate(0L, "2026-06-01"))

        val undatedAlbum = PhotoAlbumRecord(
            id = "u1",
            title = PhotoArchiveCodec.NEEDS_DATE_REVIEW_FOLDER,
            folderName = "Undated",
            year = 0,
        )
        val md = PhotoArchiveCodec.renderAlbumMarkdown(undatedAlbum, emptyList())
        assertTrue(md.contains("**Dates:** Undated"))
        assertEquals("Undated · Needs Date Review", PhotoArchiveCodec.formatAlbumDateLabel(undatedAlbum))

        // Clustering keeps undated items in Needs Date Review instead of mixing with dated items
        val day1 = LocalDate.of(2026, 7, 14).atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val suggestions = PhotoArchiveCodec.clusterItemsIntoCandidateAlbums(
            listOf(
                sampleIntake("d1", day1, "2026-07-14", takeoutAlbum = ""),
                sampleIntake("u1", 0L, "", takeoutAlbum = ""),
            ),
        )
        assertEquals(2, suggestions.size)
        assertTrue(suggestions.any { it.suggestedTitle == PhotoArchiveCodec.NEEDS_DATE_REVIEW_FOLDER && it.itemIds == listOf("u1") })
    }

    @Test
    fun dateFirstPathsPointerAlbumsAndLegacyMonthlyFilteringWork() {
        val ms = LocalDate.of(2023, 5, 14).atTime(16, 22, 1).toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals(
            "Photos/2023/2023-05/2023-05-14_16-22-01_IMG_4812.jpg",
            PhotoArchiveCodec.canonicalDateRelPath(ms, "2023-05-14", "IMG_4812.jpg"),
        )
        assertEquals(
            "Photos/Needs Date Review/DSC_0368.JPG",
            PhotoArchiveCodec.canonicalDateRelPath(0L, "", "DSC_0368.JPG"),
        )

        // Months are NOT curated albums; named collections ARE
        assertTrue(PhotoArchiveCodec.isAutoMonthlyBucketTitle("May 2023"))
        assertTrue(PhotoArchiveCodec.isAutoMonthlyBucketTitle("Needs Date Review"))
        assertFalse(PhotoArchiveCodec.isAutoMonthlyBucketTitle("Yellowstone Road Trip"))

        // Legacy index JSON without isCurated auto-hides monthly buckets from curatedAlbums()
        val legacyJson = """
            {
              "schemaVersion": 1,
              "albums": [
                {"id":"m1","title":"May 2023","folderName":"2023-05 May 2023","year":2023},
                {"id":"c1","title":"Yellowstone Trip","folderName":"2023-05 Yellowstone Trip","year":2023}
              ],
              "photos": [
                {"id":"p1","sha256":"s1","archiveRelPath":"Photos/2023/2023-05/p1.jpg","originalFileName":"p1.jpg","mimeType":"image/jpeg","mediaType":"PHOTO","sizeBytes":100,"takenAtMillis":$ms,"takenDateIso":"2023-05-14","sourceLabel":"Shared","albumId":"m1","albumTitle":"May 2023"}
              ]
            }
        """.trimIndent()
        val decoded = PhotoArchiveCodec.decodeArchiveIndex(legacyJson)
        assertEquals(listOf("Yellowstone Trip"), decoded.curatedAlbums().map { it.title })

        // Many-to-many pointer albums: one photo can live in multiple albums without duplicating files
        val alb2 = PhotoAlbumRecord(id = "c2", title = "Best of 2023", folderName = "2023 Best of 2023", year = 2023, isCurated = true)
        var idx = decoded.copy(albums = decoded.albums + alb2)
            .addPhotosToAlbum("c1", listOf("p1"))
            .addPhotosToAlbum("c2", listOf("p1"))
        assertEquals(listOf("p1"), idx.photosInAlbum(idx.albums.first { it.id == "c1" }).map { it.id })
        assertEquals(listOf("p1"), idx.photosInAlbum(idx.albums.first { it.id == "c2" }).map { it.id })

        // Removing from c1 or deleting c2 never deletes the photo itself
        idx = idx.removePhotosFromAlbum("c1", listOf("p1")).deleteAlbumCollection("c2")
        assertEquals(1, idx.photos.size)
        assertTrue(idx.photosInAlbum(idx.albums.first { it.id == "c1" }).isEmpty())
    }

    @Test
    fun aiDateDetectiveAndAiAlbumDiscoveryWorkDeterministically() {
        val xmas1 = LocalDate.of(2022, 12, 25).atTime(9, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val xmas2 = LocalDate.of(2022, 12, 25).atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val xmas3 = LocalDate.of(2022, 12, 25).atTime(11, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

        val pDated1 = ArchivedPhotoRecord(
            id = "d1", sha256 = "s1", archiveRelPath = "Photos/2022/2022-12/IMG_1001.jpg",
            originalFileName = "IMG_1001.jpg", mimeType = "image/jpeg", mediaType = PhotoMediaType.PHOTO,
            sizeBytes = 100L, takenAtMillis = xmas1, takenDateIso = "2022-12-25", sourceLabel = "Shared",
        )
        val pDated2 = pDated1.copy(id = "d2", sha256 = "s2", originalFileName = "IMG_1003.jpg", takenAtMillis = xmas2)
        val pDated3 = pDated1.copy(id = "d3", sha256 = "s3", originalFileName = "IMG_1004.jpg", takenAtMillis = xmas3)
        val pUndated = pDated1.copy(id = "u1", sha256 = "su", originalFileName = "IMG_1002.jpg", takenAtMillis = 0L, takenDateIso = "")

        val neighbors = PhotoArchiveCodec.findSequentialFilenameNeighbors(pUndated, listOf(pDated1, pDated2, pDated3))
        assertTrue(neighbors.isNotEmpty())
        val localEst = PhotoAiAssistant.localNeighborDateEstimate(pUndated, neighbors)
        assertNotNull(localEst)
        assertEquals("2022-12-25", localEst!!.suggestedDateIso)
        assertEquals("high", localEst.confidence)

        val parsedEst = PhotoAiAssistant.parseDateEstimateJson(
            "u1",
            """```json{"suggestedDateIso":"2018-07-04","confidence":"medium","reason":"Fireworks and summer clothes","tags":["fireworks","summer"]}```""",
        )
        assertNotNull(parsedEst)
        assertEquals("2018-07-04", parsedEst!!.suggestedDateIso)
        assertEquals("medium", parsedEst.confidence)

        val idx = PhotoArchiveIndex(photos = listOf(pDated1, pDated2, pDated3, pUndated))
        val discovered = PhotoArchiveCodec.discoverCandidateArchiveAlbums(idx)
        assertEquals(1, discovered.size)
        assertEquals("Christmas 2022", discovered.first().suggestedTitle)
        assertEquals(3, discovered.first().itemIds.size)

        val promptMatched = PhotoAiAssistant.matchPhotosForAlbumPrompt(idx.photos, "Christmas photos across all years")
        assertEquals(3, promptMatched.size)
    }

    @Test
    fun buildsOnThisDayMemoriesYearSummariesGpsClustersAndPeopleDirectory() {
        val jan1Old = LocalDate.of(2019, 1, 1).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val july4 = LocalDate.of(2022, 7, 4).atTime(18, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val july5 = LocalDate.of(2022, 7, 5).atTime(9, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

        val p1 = ArchivedPhotoRecord(
            id = "p1", sha256 = "s1", archiveRelPath = "2019/2019-01/p1.jpg",
            originalFileName = "p1.jpg", mimeType = "image/jpeg", mediaType = PhotoMediaType.PHOTO,
            sizeBytes = 100L, takenAtMillis = jan1Old, takenDateIso = "2019-01-01",
            sourceLabel = "Shared", albumId = "a1", albumTitle = "New Years 2019",
            latitude = 44.6468, longitude = -110.8615, locationLabel = "Yellowstone",
            peopleTags = listOf("Logan", "Ashley"),
        )
        val p2 = ArchivedPhotoRecord(
            id = "p2", sha256 = "s2", archiveRelPath = "2022/2022-07/p2.mp4",
            originalFileName = "p2.mp4", mimeType = "video/mp4", mediaType = PhotoMediaType.VIDEO,
            sizeBytes = 500L, takenAtMillis = july4, takenDateIso = "2022-07-04",
            sourceLabel = "Shared", albumId = "a2", albumTitle = "Summer 2022",
            latitude = 44.6500, longitude = -110.8500, locationLabel = "Yellowstone",
            peopleTags = listOf("logan"),
        )
        val p3 = ArchivedPhotoRecord(
            id = "p3", sha256 = "s3", archiveRelPath = "2022/2022-07/p3.jpg",
            originalFileName = "p3.jpg", mimeType = "image/jpeg", mediaType = PhotoMediaType.PHOTO,
            sizeBytes = 200L, takenAtMillis = july5, takenDateIso = "2022-07-05",
            sourceLabel = "Shared", albumId = "a2", albumTitle = "Summer 2022",
            latitude = 34.0522, longitude = -118.2437, locationLabel = "Los Angeles",
            peopleTags = listOf("Josie"),
        )

        val (title, onThisDay) = PhotoArchiveCodec.findOnThisDayMemories(listOf(p1, p2, p3), LocalDate.of(2027, 1, 1))
        assertTrue(title.startsWith("On This Day"))
        assertEquals(listOf("p1"), onThisDay.map { it.id })

        val clusters = PhotoArchiveCodec.clusterGpsPhotos(listOf(p1, p2, p3), radiusKm = 25.0)
        assertEquals(2, clusters.size)
        assertEquals(2, clusters.first().photos.size)
        assertEquals("Yellowstone", clusters.first().label)

        val unlabelledGps = p1.copy(id = "p_no_loc", locationLabel = "", albumTitle = "May 2023")
        val rawClusters = PhotoArchiveCodec.clusterGpsPhotos(listOf(unlabelledGps), radiusKm = 25.0)
        assertEquals(1, rawClusters.size)
        assertEquals("44.65, -110.86", rawClusters.first().label)

        val people = PhotoArchiveCodec.buildPeopleDirectory(listOf(p1, p2, p3))
        assertEquals("Logan", people.first().name)
        assertEquals(2, people.first().photoCount)
        assertEquals(2019, people.first().minYear)
        assertEquals(2022, people.first().maxYear)

        val index = PhotoArchiveIndex(
            albums = listOf(
                PhotoAlbumRecord(id = "a1", title = "New Years 2019", folderName = "2019-01", year = 2019),
                PhotoAlbumRecord(id = "a2", title = "Summer 2022", folderName = "2022-07", year = 2022),
            ),
            photos = listOf(p1, p2, p3),
        )
        val years = PhotoArchiveCodec.buildYearSummaries(index)
        assertEquals(listOf(2022, 2019), years.map { it.year })
        assertEquals(1, years.first().photoCount)
        assertEquals(1, years.first().videoCount)

        assertEquals("Gemini AI & Google Drive connected", dev.draftingroom5.sharedSettingsSummary(true, true))
        assertEquals("Set up Gemini AI & Google Drive", dev.draftingroom5.sharedSettingsSummary(false, false))
    }

    @Test
    fun buildsMemoryStoriesYearReelsMonthThrowbacksAndSurpriseStory() {
        val jan2021 = LocalDate.of(2021, 1, 1).atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val jan2023a = LocalDate.of(2023, 1, 12).atTime(9, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val jan2023b = LocalDate.of(2023, 1, 12).atTime(11, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val jan2023c = LocalDate.of(2023, 1, 12).atTime(13, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

        val photos = listOf(
            ArchivedPhotoRecord(
                id = "m1", sha256 = "sm1", archiveRelPath = "Photos/2021/2021-01/m1.jpg",
                originalFileName = "m1.jpg", mimeType = "image/jpeg", mediaType = PhotoMediaType.PHOTO,
                sizeBytes = 100L, takenAtMillis = jan2021, takenDateIso = "2021-01-01", sourceLabel = "Shared",
            ),
            ArchivedPhotoRecord(
                id = "m2", sha256 = "sm2", archiveRelPath = "Photos/2023/2023-01/m2.jpg",
                originalFileName = "m2.jpg", mimeType = "image/jpeg", mediaType = PhotoMediaType.PHOTO,
                sizeBytes = 100L, takenAtMillis = jan2023a, takenDateIso = "2023-01-12", sourceLabel = "Shared",
            ),
            ArchivedPhotoRecord(
                id = "m3", sha256 = "sm3", archiveRelPath = "Photos/2023/2023-01/m3.jpg",
                originalFileName = "m3.jpg", mimeType = "image/jpeg", mediaType = PhotoMediaType.PHOTO,
                sizeBytes = 100L, takenAtMillis = jan2023b, takenDateIso = "2023-01-12", sourceLabel = "Shared",
            ),
            ArchivedPhotoRecord(
                id = "m4", sha256 = "sm4", archiveRelPath = "Photos/2023/2023-01/m4.jpg",
                originalFileName = "m4.jpg", mimeType = "image/jpeg", mediaType = PhotoMediaType.PHOTO,
                sizeBytes = 100L, takenAtMillis = jan2023c, takenDateIso = "2023-01-12", sourceLabel = "Shared",
            ),
        )
        val idx = PhotoArchiveIndex(photos = photos)
        val today = LocalDate.of(2027, 1, 1)

        val stories = PhotoArchiveCodec.buildMemoryStories(idx, today)
        assertTrue(stories.any { it.badge == "Flashback" && it.photos.any { p -> p.id == "m1" } })

        val reels = PhotoArchiveCodec.buildYearHighlightReels(idx, maxSlidesPerYear = 18)
        assertEquals(listOf("Best of 2023", "Best of 2021"), reels.map { it.title })
        assertEquals(3, reels.first().photos.size)

        val throwbacks = PhotoArchiveCodec.buildMonthThrowbacks(photos, today)
        assertEquals(listOf("January 2023", "January 2021"), throwbacks.map { it.title })
        assertTrue(throwbacks.first().subtitle.contains("4 years ago"))

        val surprise = PhotoArchiveCodec.pickRandomMemoryStory(photos, seed = 42L)
        assertNotNull(surprise)
        assertEquals("Time Machine", surprise!!.badge)
        assertEquals(3, surprise.photos.size)
    }

    private fun sampleIntake(
        id: String,
        takenAtMillis: Long,
        iso: String,
        takeoutAlbum: String,
    ) = PhotoIntakeItem(
        id = id,
        sha256 = "sha-$id",
        sourceId = "src-1",
        sourceLabel = "My Photos",
        sourceZipKey = "drive:z1",
        sourceZipName = "takeout.zip",
        zipEntryPath = "Takeout/Google Photos/$id.jpg",
        originalFileName = "$id.jpg",
        mimeType = "image/jpeg",
        mediaType = PhotoMediaType.PHOTO,
        sizeBytes = 1024L,
        takenAtMillis = takenAtMillis,
        takenDateIso = iso,
        takeoutAlbumName = takeoutAlbum,
    )
}
