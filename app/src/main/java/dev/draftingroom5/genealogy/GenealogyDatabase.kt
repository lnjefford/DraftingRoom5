package dev.draftingroom5.genealogy

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.provider.DocumentsContract
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.LocalDate
import java.util.ArrayDeque
import java.util.Locale
import java.util.UUID

/**
 * Private, no-backup SQLite + FTS5 genealogy store sized for 127,000+ people.
 * Keeps private family data out of Android cloud backup and supports fast offline search,
 * windowed pedigree walks, tree auditing, merging, and GEDCOM 7.0 streaming export.
 */
internal class GenealogyDatabase private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val baseDir = File(appContext.noBackupFilesDir, "genealogy").apply { mkdirs() }
    val capturedMediaDir = File(baseDir, "captured_media").apply { mkdirs() }
    val capturedSourcesDir = File(baseDir, "captured_sources").apply { mkdirs() }
    val stagedSourcesDir = File(baseDir, "staged_sources").apply { mkdirs() }
    private val helper = DbHelper(appContext, File(baseDir, "genealogy.db").absolutePath).apply {
        setWriteAheadLoggingEnabled(true)
    }

    private val db: SQLiteDatabase get() = helper.writableDatabase

    companion object {
        @Volatile
        private var instance: GenealogyDatabase? = null

        fun get(context: Context): GenealogyDatabase =
            instance ?: synchronized(this) {
                instance ?: GenealogyDatabase(context.applicationContext).also { instance = it }
            }
    }

    private class DbHelper(context: Context, dbPath: String) : SQLiteOpenHelper(context, dbPath, null, 6) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("""
                CREATE TABLE people (
                    id TEXT PRIMARY KEY,
                    full_name TEXT NOT NULL,
                    given_name TEXT NOT NULL,
                    surname TEXT NOT NULL,
                    suffix TEXT NOT NULL DEFAULT '',
                    aka TEXT NOT NULL DEFAULT '',
                    sex TEXT NOT NULL DEFAULT 'U',
                    birth_date TEXT NOT NULL DEFAULT '',
                    birth_year INTEGER,
                    birth_month INTEGER,
                    birth_day INTEGER,
                    birth_place TEXT NOT NULL DEFAULT '',
                    death_date TEXT NOT NULL DEFAULT '',
                    death_year INTEGER,
                    death_month INTEGER,
                    death_day INTEGER,
                    death_place TEXT NOT NULL DEFAULT '',
                    burial_date TEXT NOT NULL DEFAULT '',
                    burial_place TEXT NOT NULL DEFAULT '',
                    primary_photo_file TEXT NOT NULL DEFAULT '',
                    primary_photo_local TEXT NOT NULL DEFAULT '',
                    updated_at INTEGER NOT NULL DEFAULT 0,
                    locked_fields TEXT NOT NULL DEFAULT ''
                )
            """.trimIndent())
            db.execSQL("CREATE INDEX idx_people_surname ON people(surname COLLATE NOCASE, given_name COLLATE NOCASE)")
            db.execSQL("CREATE INDEX idx_people_birth_md ON people(birth_month, birth_day)")
            db.execSQL("CREATE INDEX idx_people_death_md ON people(death_month, death_day)")
            db.execSQL("CREATE INDEX idx_people_birth_year ON people(birth_year)")

            db.execSQL("""
                CREATE VIRTUAL TABLE people_fts USING fts4(
                    person_id,
                    full_name,
                    aka,
                    places,
                    notes_preview,
                    tokenize=unicode61
                )
            """.trimIndent())

            db.execSQL("""
                CREATE TABLE families (
                    id TEXT PRIMARY KEY,
                    husband_id TEXT,
                    wife_id TEXT,
                    marriage_date TEXT NOT NULL DEFAULT '',
                    marriage_year INTEGER,
                    marriage_month INTEGER,
                    marriage_day INTEGER,
                    marriage_place TEXT NOT NULL DEFAULT '',
                    divorced INTEGER NOT NULL DEFAULT 0,
                    divorce_date TEXT NOT NULL DEFAULT '',
                    marriage_attribution TEXT NOT NULL DEFAULT '',
                    marriage_source_id TEXT NOT NULL DEFAULT ''
                )
            """.trimIndent())
            db.execSQL("CREATE INDEX idx_families_husb ON families(husband_id)")
            db.execSQL("CREATE INDEX idx_families_wife ON families(wife_id)")
            db.execSQL("CREATE INDEX idx_families_marr_md ON families(marriage_month, marriage_day)")

            db.execSQL("""
                CREATE TABLE family_children (
                    family_id TEXT NOT NULL,
                    child_id TEXT NOT NULL,
                    position INTEGER NOT NULL DEFAULT 0,
                    PRIMARY KEY (family_id, child_id)
                )
            """.trimIndent())
            db.execSQL("CREATE INDEX idx_fc_child ON family_children(child_id)")

            db.execSQL("""
                CREATE TABLE events (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    person_id TEXT,
                    family_id TEXT,
                    tag TEXT NOT NULL,
                    label TEXT NOT NULL,
                    date_raw TEXT NOT NULL DEFAULT '',
                    year INTEGER,
                    month INTEGER,
                    day INTEGER,
                    place TEXT NOT NULL DEFAULT '',
                    description TEXT NOT NULL DEFAULT '',
                    attribution TEXT NOT NULL DEFAULT '',
                    source_id TEXT NOT NULL DEFAULT '',
                    external_key TEXT NOT NULL DEFAULT ''
                )
            """.trimIndent())
            db.execSQL("CREATE INDEX idx_events_person ON events(person_id)")
            db.execSQL("CREATE INDEX idx_events_family ON events(family_id)")

            db.execSQL("""
                CREATE TABLE notes (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    owner_id TEXT NOT NULL,
                    text TEXT NOT NULL,
                    attribution TEXT NOT NULL DEFAULT '',
                    source_id TEXT NOT NULL DEFAULT ''
                )
            """.trimIndent())
            db.execSQL("CREATE INDEX idx_notes_owner ON notes(owner_id)")

            db.execSQL("""
                CREATE TABLE media (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    owner_id TEXT NOT NULL,
                    file_path TEXT NOT NULL DEFAULT '',
                    file_name TEXT NOT NULL DEFAULT '',
                    title TEXT NOT NULL DEFAULT '',
                    note TEXT NOT NULL DEFAULT '',
                    is_primary INTEGER NOT NULL DEFAULT 0,
                    local_cached_path TEXT NOT NULL DEFAULT '',
                    source_url TEXT NOT NULL DEFAULT '',
                    sha256_hash TEXT NOT NULL DEFAULT '',
                    source_type TEXT NOT NULL DEFAULT 'gedcom_import',
                    created_at INTEGER NOT NULL DEFAULT 0
                )
            """.trimIndent())
            db.execSQL("CREATE INDEX idx_media_owner ON media(owner_id)")
            db.execSQL("CREATE INDEX idx_media_sha256 ON media(sha256_hash)")

            db.execSQL("""
                CREATE TABLE sources (
                    id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    author TEXT NOT NULL DEFAULT '',
                    publication TEXT NOT NULL DEFAULT '',
                    url TEXT NOT NULL DEFAULT '',
                    local_archive_path TEXT NOT NULL DEFAULT '',
                    mime_type TEXT NOT NULL DEFAULT '',
                    excerpt TEXT NOT NULL DEFAULT '',
                    captured_at INTEGER NOT NULL DEFAULT 0,
                    provider TEXT NOT NULL DEFAULT '',
                    raw_json TEXT NOT NULL DEFAULT ''
                )
            """.trimIndent())

            db.execSQL("""
                CREATE TABLE person_sources (
                    person_id TEXT NOT NULL,
                    source_id TEXT NOT NULL,
                    detail TEXT NOT NULL DEFAULT '',
                    PRIMARY KEY (person_id, source_id)
                )
            """.trimIndent())
            db.execSQL("CREATE INDEX idx_person_sources_person ON person_sources(person_id)")
            db.execSQL("CREATE INDEX idx_person_sources_source ON person_sources(source_id)")

            db.execSQL("""
                CREATE TABLE external_links (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    entity_type TEXT NOT NULL,
                    entity_id TEXT NOT NULL,
                    provider TEXT NOT NULL,
                    external_id TEXT NOT NULL,
                    external_url TEXT NOT NULL DEFAULT '',
                    raw_payload_json TEXT NOT NULL DEFAULT '{}',
                    last_synced_at INTEGER NOT NULL DEFAULT 0,
                    UNIQUE(provider, external_id, entity_type)
                )
            """.trimIndent())
            db.execSQL("CREATE INDEX idx_external_links_entity ON external_links(entity_type, entity_id)")
            db.execSQL("CREATE INDEX idx_external_links_lookup ON external_links(provider, external_id)")

            db.execSQL("""
                CREATE TABLE sync_jobs (
                    batch_id TEXT PRIMARY KEY,
                    direction TEXT NOT NULL,
                    status TEXT NOT NULL,
                    person_ids_json TEXT NOT NULL DEFAULT '[]',
                    summary TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )
            """.trimIndent())
            db.execSQL("CREATE INDEX idx_sync_jobs_status ON sync_jobs(status, updated_at DESC)")

            db.execSQL("""
                CREATE TABLE proposals (
                    id TEXT PRIMARY KEY,
                    kind TEXT NOT NULL,
                    status TEXT NOT NULL DEFAULT 'PENDING',
                    person_id TEXT NOT NULL,
                    person_name TEXT NOT NULL,
                    secondary_person_id TEXT,
                    secondary_person_name TEXT,
                    confidence INTEGER NOT NULL,
                    source_name TEXT NOT NULL,
                    source_url TEXT NOT NULL DEFAULT '',
                    headline TEXT NOT NULL,
                    reasoning TEXT NOT NULL,
                    proposed_changes_json TEXT NOT NULL DEFAULT '{}',
                    captured_image_path TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL
                )
            """.trimIndent())
            db.execSQL("CREATE INDEX idx_proposals_status ON proposals(status, created_at DESC)")

            db.execSQL("""
                CREATE TABLE researched (
                    person_id TEXT PRIMARY KEY,
                    checked_at INTEGER NOT NULL
                )
            """.trimIndent())

            db.execSQL("""
                CREATE TABLE daily_stories (
                    id TEXT PRIMARY KEY,
                    story_date TEXT NOT NULL,
                    person_id TEXT NOT NULL,
                    person_name TEXT NOT NULL,
                    relationship_label TEXT NOT NULL DEFAULT '',
                    headline TEXT NOT NULL,
                    summary TEXT NOT NULL,
                    highlight_fact TEXT NOT NULL DEFAULT '',
                    used_gemini INTEGER NOT NULL DEFAULT 1,
                    created_at INTEGER NOT NULL
                )
            """.trimIndent())
            db.execSQL("CREATE INDEX idx_daily_stories_date ON daily_stories(story_date DESC, created_at DESC)")

            db.execSQL("""
                CREATE TABLE meta (
                    key TEXT PRIMARY KEY,
                    value TEXT NOT NULL
                )
            """.trimIndent())
        }

        private fun addColumnIfMissing(db: SQLiteDatabase, table: String, column: String, definition: String) {
            val existing = HashSet<String>()
            db.rawQuery("PRAGMA table_info($table)", null).use { c ->
                val nameIdx = c.getColumnIndex("name")
                while (c.moveToNext()) {
                    if (nameIdx >= 0) existing.add(c.getString(nameIdx).lowercase(Locale.ROOT))
                }
            }
            if (column.lowercase(Locale.ROOT) !in existing) {
                db.execSQL("ALTER TABLE $table ADD COLUMN $column $definition")
            }
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                runCatching { db.execSQL("DROP TABLE IF EXISTS people_fts") }
                runCatching {
                    db.execSQL("""
                        CREATE VIRTUAL TABLE IF NOT EXISTS people_fts USING fts4(
                            person_id,
                            full_name,
                            aka,
                            places,
                            notes_preview,
                            tokenize=unicode61
                        )
                    """.trimIndent())
                }
            }
            if (oldVersion < 3) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS daily_stories (
                        id TEXT PRIMARY KEY,
                        story_date TEXT NOT NULL,
                        person_id TEXT NOT NULL,
                        person_name TEXT NOT NULL,
                        relationship_label TEXT NOT NULL DEFAULT '',
                        headline TEXT NOT NULL,
                        summary TEXT NOT NULL,
                        highlight_fact TEXT NOT NULL DEFAULT '',
                        used_gemini INTEGER NOT NULL DEFAULT 1,
                        created_at INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_daily_stories_date ON daily_stories(story_date DESC, created_at DESC)")
            }
            if (oldVersion < 4) {
                runCatching { db.execSQL("ALTER TABLE sources ADD COLUMN local_archive_path TEXT NOT NULL DEFAULT ''") }
                runCatching { db.execSQL("ALTER TABLE sources ADD COLUMN mime_type TEXT NOT NULL DEFAULT ''") }
                runCatching { db.execSQL("ALTER TABLE sources ADD COLUMN excerpt TEXT NOT NULL DEFAULT ''") }
                runCatching { db.execSQL("ALTER TABLE sources ADD COLUMN captured_at INTEGER NOT NULL DEFAULT 0") }
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS person_sources (
                        person_id TEXT NOT NULL,
                        source_id TEXT NOT NULL,
                        detail TEXT NOT NULL DEFAULT '',
                        PRIMARY KEY (person_id, source_id)
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_person_sources_person ON person_sources(person_id)")
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_person_sources_source ON person_sources(source_id)")
            }
            if (oldVersion < 5) {
                runCatching { db.execSQL("ALTER TABLE families ADD COLUMN marriage_attribution TEXT NOT NULL DEFAULT ''") }
                runCatching { db.execSQL("ALTER TABLE families ADD COLUMN marriage_source_id TEXT NOT NULL DEFAULT ''") }
                runCatching { db.execSQL("ALTER TABLE events ADD COLUMN attribution TEXT NOT NULL DEFAULT ''") }
                runCatching { db.execSQL("ALTER TABLE events ADD COLUMN source_id TEXT NOT NULL DEFAULT ''") }
                runCatching { db.execSQL("ALTER TABLE notes ADD COLUMN attribution TEXT NOT NULL DEFAULT ''") }
                runCatching { db.execSQL("ALTER TABLE notes ADD COLUMN source_id TEXT NOT NULL DEFAULT ''") }
            }
            if (oldVersion < 6) {
                addColumnIfMissing(db, "people", "locked_fields", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "events", "external_key", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "media", "sha256_hash", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "media", "source_type", "TEXT NOT NULL DEFAULT 'gedcom_import'")
                addColumnIfMissing(db, "media", "created_at", "INTEGER NOT NULL DEFAULT 0")
                addColumnIfMissing(db, "sources", "provider", "TEXT NOT NULL DEFAULT ''")
                addColumnIfMissing(db, "sources", "raw_json", "TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_media_sha256 ON media(sha256_hash)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS external_links (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        entity_type TEXT NOT NULL,
                        entity_id TEXT NOT NULL,
                        provider TEXT NOT NULL,
                        external_id TEXT NOT NULL,
                        external_url TEXT NOT NULL DEFAULT '',
                        raw_payload_json TEXT NOT NULL DEFAULT '{}',
                        last_synced_at INTEGER NOT NULL DEFAULT 0,
                        UNIQUE(provider, external_id, entity_type)
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_external_links_entity ON external_links(entity_type, entity_id)")
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_external_links_lookup ON external_links(provider, external_id)")
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS sync_jobs (
                        batch_id TEXT PRIMARY KEY,
                        direction TEXT NOT NULL,
                        status TEXT NOT NULL,
                        person_ids_json TEXT NOT NULL DEFAULT '[]',
                        summary TEXT NOT NULL DEFAULT '',
                        created_at INTEGER NOT NULL,
                        updated_at INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS idx_sync_jobs_status ON sync_jobs(status, updated_at DESC)")
            }
        }
    }

    // --- Metadata helpers ---

    fun getMeta(key: String): String? =
        db.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    fun setMeta(key: String, value: String?) {
        if (value == null) db.delete("meta", "key = ?", arrayOf(key))
        else db.insertWithOnConflict("meta", null, ContentValues().apply {
            put("key", key)
            put("value", value)
        }, SQLiteDatabase.CONFLICT_REPLACE)
        if (key == "home_person_id") markGenealogyDirty()
    }

    fun hasData(): Boolean =
        db.rawQuery("SELECT 1 FROM people LIMIT 1", null).use { it.moveToFirst() }

    private fun markGenealogyDirty() {
        db.insertWithOnConflict("meta", null, ContentValues().apply {
            put("key", "genealogy_dirty_at")
            put("value", System.currentTimeMillis().toString())
        }, SQLiteDatabase.CONFLICT_REPLACE)
        runCatching { dev.draftingroom5.requestAutomaticBackupAfterChange(appContext) }
    }

    fun stats(): GenealogyStats {
        val people = countTable("people")
        val families = countTable("families")
        val notes = countTable("notes")
        val media = countTable("media")
        val sources = countTable("sources")
        var pendingTotal = 0
        var pendingEvidence = 0
        var pendingDuplicate = 0
        var pendingConflict = 0
        var uncheckedConflict = 0
        var uncheckedDuplicate = 0
        db.rawQuery("SELECT kind, source_name, COUNT(*) FROM proposals WHERE status = 'PENDING' GROUP BY kind, source_name", null).use { c ->
            while (c.moveToNext()) {
                val kind = c.getString(0)
                val sourceName = c.getString(1).orEmpty()
                val count = c.getInt(2)
                pendingTotal += count
                when (kind) {
                    ProposalKind.EVIDENCE.name -> pendingEvidence += count
                    ProposalKind.DUPLICATE.name -> {
                        pendingDuplicate += count
                        if (sourceName == "Local Tree Audit") uncheckedDuplicate += count
                    }
                    ProposalKind.CONFLICT.name -> {
                        pendingConflict += count
                        if (sourceName == "Local Tree Audit") uncheckedConflict += count
                    }
                }
            }
        }
        val researched = countTable("researched")
        val externalLinkCount = countTable("external_links")
        var queuedBatchCount = 0
        val queuedPeople = HashSet<String>()
        db.rawQuery(
            "SELECT person_ids_json FROM sync_jobs WHERE direction = 'outbound_request' AND status IN ('QUEUED', 'IN_PROGRESS')",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                queuedBatchCount++
                runCatching {
                    val arr = JSONArray(c.getString(0))
                    for (i in 0 until arr.length()) {
                        arr.optString(i).takeIf { it.isNotBlank() }?.let(queuedPeople::add)
                    }
                }
            }
        }
        val backupFolderUri = getMeta("backup_folder_uri")?.takeIf { it.isNotBlank() }
        val photosFolderUri = backupFolderUri ?: getMeta("photos_folder_uri")?.takeIf { it.isNotBlank() }
        val driveConnected = runCatching { GenealogyDriveCredentialStore(appContext).load()?.hasAuth == true }.getOrDefault(false) ||
            backupFolderUri != null || photosFolderUri != null
        return GenealogyStats(
            personCount = people,
            familyCount = families,
            noteCount = notes,
            mediaCount = media,
            sourceCount = sources,
            pendingProposalCount = pendingTotal,
            pendingEvidenceCount = pendingEvidence,
            pendingDuplicateCount = pendingDuplicate,
            pendingConflictCount = pendingConflict,
            uncheckedConflictCount = uncheckedConflict,
            uncheckedDuplicateCount = uncheckedDuplicate,
            researchedCount = researched,
            homePersonId = getMeta("home_person_id"),
            photosFolderUri = photosFolderUri,
            backupFolderUri = backupFolderUri,
            backupFolderLabel = getMeta("backup_folder_label")?.takeIf { it.isNotBlank() },
            backupFileUri = getMeta("backup_file_uri")?.takeIf { it.isNotBlank() },
            backupFileLabel = getMeta("backup_file_label")?.takeIf { it.isNotBlank() },
            lastImportFile = getMeta("last_import_file"),
            lastBackupAtMillis = getMeta("last_backup_at")?.toLongOrNull(),
            lastExternalBackupAtMillis = getMeta("last_external_backup_at")?.toLongOrNull(),
            lastExternalBackupError = getMeta("last_external_backup_error")?.takeIf { it.isNotBlank() },
            agentEnabled = getMeta("agent_enabled")?.toBooleanStrictOrNull() ?: true,
            lastAgentRunAtMillis = getMeta("last_agent_run_at")?.toLongOrNull(),
            externalLinkCount = externalLinkCount,
            queuedPcBatchCount = queuedBatchCount,
            queuedPcPersonCount = queuedPeople.size,
            autoQueuePcResearch = getMeta("auto_queue_pc_research")?.toBooleanStrictOrNull() ?: true,
            driveConnected = driveConnected,
            lastPcSyncAtMillis = getMeta("last_pc_sync_at")?.toLongOrNull(),
            lastPcSyncSummary = getMeta("last_pc_sync_summary")?.takeIf { it.isNotBlank() },
        )
    }

    private fun countTable(table: String): Int =
        db.rawQuery("SELECT COUNT(*) FROM $table", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    // --- Streaming GEDCOM 5.5.1 / 7.0 Import ---

    fun importGedcom(
        inputStream: InputStream,
        sourceFileName: String,
        notifyBackup: Boolean = true,
        onProgress: (people: Int, families: Int) -> Unit = { _, _ -> },
    ): GedcomImportSummary {
        val database = db
        val personStmt = database.compileStatement("""
            INSERT OR REPLACE INTO people (
                id, full_name, given_name, surname, suffix, aka, sex,
                birth_date, birth_year, birth_month, birth_day, birth_place,
                death_date, death_year, death_month, death_day, death_place,
                burial_date, burial_place, primary_photo_file, primary_photo_local, updated_at
            ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
        """.trimIndent())
        val ftsStmt = database.compileStatement(
            "INSERT INTO people_fts (person_id, full_name, aka, places, notes_preview) VALUES (?,?,?,?,?)",
        )
        val familyStmt = database.compileStatement("""
            INSERT OR REPLACE INTO families (
                id, husband_id, wife_id, marriage_date, marriage_year, marriage_month, marriage_day,
                marriage_place, divorced, divorce_date, marriage_attribution, marriage_source_id
            ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
        """.trimIndent())
        val childStmt = database.compileStatement(
            "INSERT OR IGNORE INTO family_children (family_id, child_id, position) VALUES (?,?,?)",
        )
        val eventStmt = database.compileStatement("""
            INSERT INTO events (person_id, family_id, tag, label, date_raw, year, month, day, place, description, attribution, source_id)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
        """.trimIndent())
        val noteStmt = database.compileStatement("INSERT INTO notes (owner_id, text, attribution, source_id) VALUES (?,?,?,?)")
        val mediaStmt = database.compileStatement("""
            INSERT INTO media (owner_id, file_path, file_name, title, note, is_primary, local_cached_path, source_url)
            VALUES (?,?,?,?,?,?,?,?)
        """.trimIndent())
        val sourceStmt = database.compileStatement(
            "INSERT OR REPLACE INTO sources (id, title, author, publication, url, local_archive_path, mime_type, excerpt, captured_at) VALUES (?,?,?,?,?,?,?,?,?)",
        )
        val personSourceStmt = database.compileStatement(
            "INSERT OR IGNORE INTO person_sources (person_id, source_id, detail) VALUES (?,?,?)",
        )
        val externalLinkStmt = database.compileStatement("""
            INSERT OR REPLACE INTO external_links (
                entity_type, entity_id, provider, external_id, external_url, raw_payload_json, last_synced_at
            ) VALUES (?,?,?,?,?,?,?)
        """.trimIndent())

        var firstPersonId: String? = null
        var pendingSidecarJson: String? = null
        var opsInTx = 0

        fun maybeCommitBatch() {
            opsInTx++
            if (opsInTx >= 2000) {
                database.setTransactionSuccessful()
                database.endTransaction()
                database.beginTransactionNonExclusive()
                opsInTx = 0
            }
        }

        database.beginTransactionNonExclusive()
        try {
            listOf(
                "people", "people_fts", "families", "family_children", "events", "notes", "media",
                "sources", "person_sources", "external_links", "sync_jobs", "proposals", "researched", "daily_stories",
            ).forEach { database.execSQL("DELETE FROM $it") }

            // Purge stale archived source/media files before extracting the imported backup so old broken captures never persist
            listOf(capturedSourcesDir, capturedMediaDir, stagedSourcesDir).forEach { dir ->
                dir.listFiles()?.forEach { f -> if (f.isFile) runCatching { f.delete() } }
            }

            val summary = GedcomCodec.importAuto(
                inputStream = inputStream,
                extractedMediaDir = capturedMediaDir,
                extractedSourcesDir = capturedSourcesDir,
                sink = object : GedcomRecordSink {
                    override fun onPerson(
                        person: GenealogyPerson,
                        events: List<GenealogyEvent>,
                        notes: List<GenealogyNote>,
                        media: List<GenealogyMedia>,
                    ) {
                        if (firstPersonId == null) firstPersonId = person.id
                        val matchedLocal = person.primaryPhotoFileName.takeIf { it.isNotBlank() }?.let { fn ->
                            File(capturedMediaDir, fn).takeIf { it.isFile }?.absolutePath.orEmpty()
                        }.orEmpty()

                        personStmt.clearBindings()
                        personStmt.bindString(1, person.id)
                        personStmt.bindString(2, person.fullName)
                        personStmt.bindString(3, person.givenName)
                        personStmt.bindString(4, person.surname)
                        personStmt.bindString(5, person.suffix)
                        personStmt.bindString(6, person.aka)
                        personStmt.bindString(7, person.sex)
                        personStmt.bindString(8, person.birthDate)
                        bindNullableInt(personStmt, 9, person.birthYear)
                        bindNullableInt(personStmt, 10, person.birthMonth)
                        bindNullableInt(personStmt, 11, person.birthDay)
                        personStmt.bindString(12, person.birthPlace)
                        personStmt.bindString(13, person.deathDate)
                        bindNullableInt(personStmt, 14, person.deathYear)
                        bindNullableInt(personStmt, 15, person.deathMonth)
                        bindNullableInt(personStmt, 16, person.deathDay)
                        personStmt.bindString(17, person.deathPlace)
                        personStmt.bindString(18, person.burialDate)
                        personStmt.bindString(19, person.burialPlace)
                        personStmt.bindString(20, person.primaryPhotoFileName)
                        personStmt.bindString(21, matchedLocal)
                        personStmt.bindLong(22, person.updatedAtMillis)
                        personStmt.executeInsert()

                        val places = listOf(person.birthPlace, person.deathPlace, person.burialPlace)
                            .filter { it.isNotBlank() }.distinct().joinToString(" ")
                        val notePreview = notes.firstOrNull()?.text?.take(320).orEmpty()
                        ftsStmt.clearBindings()
                        ftsStmt.bindString(1, person.id)
                        ftsStmt.bindString(2, person.fullName)
                        ftsStmt.bindString(3, person.aka)
                        ftsStmt.bindString(4, places)
                        ftsStmt.bindString(5, notePreview)
                        ftsStmt.executeInsert()

                        events.forEach { ev ->
                            eventStmt.clearBindings()
                            eventStmt.bindString(1, person.id)
                            eventStmt.bindNull(2)
                            eventStmt.bindString(3, ev.tag)
                            eventStmt.bindString(4, ev.label)
                            eventStmt.bindString(5, ev.dateRaw)
                            bindNullableInt(eventStmt, 6, ev.year)
                            bindNullableInt(eventStmt, 7, ev.month)
                            bindNullableInt(eventStmt, 8, ev.day)
                            eventStmt.bindString(9, ev.place)
                            eventStmt.bindString(10, ev.description)
                            eventStmt.bindString(11, ev.attribution)
                            eventStmt.bindString(12, ev.sourceId)
                            eventStmt.executeInsert()
                            if (ev.sourceId.isNotBlank()) {
                                personSourceStmt.clearBindings()
                                personSourceStmt.bindString(1, person.id)
                                personSourceStmt.bindString(2, ev.sourceId)
                                personSourceStmt.bindString(3, ev.attribution)
                                personSourceStmt.executeInsert()
                            }
                        }
                        notes.forEach { note ->
                            noteStmt.clearBindings()
                            noteStmt.bindString(1, person.id)
                            noteStmt.bindString(2, note.text)
                            noteStmt.bindString(3, note.attribution)
                            noteStmt.bindString(4, note.sourceId)
                            noteStmt.executeInsert()
                            if (note.sourceId.isNotBlank()) {
                                personSourceStmt.clearBindings()
                                personSourceStmt.bindString(1, person.id)
                                personSourceStmt.bindString(2, note.sourceId)
                                personSourceStmt.bindString(3, note.attribution)
                                personSourceStmt.executeInsert()
                            }
                        }
                        media.forEach { m ->
                            val localFile = m.fileName.takeIf { it.isNotBlank() }?.let { fn ->
                                File(capturedMediaDir, fn).takeIf { it.isFile }?.absolutePath.orEmpty()
                            }.orEmpty()
                            mediaStmt.clearBindings()
                            mediaStmt.bindString(1, person.id)
                            mediaStmt.bindString(2, m.filePath)
                            mediaStmt.bindString(3, m.fileName)
                            mediaStmt.bindString(4, m.title)
                            mediaStmt.bindString(5, m.note)
                            mediaStmt.bindLong(6, if (m.isPrimary) 1L else 0L)
                            mediaStmt.bindString(7, localFile)
                            mediaStmt.bindString(8, m.sourceUrl)
                            mediaStmt.executeInsert()
                        }
                        maybeCommitBatch()
                    }

                    override fun onPersonSourceLinks(personId: String, links: List<Pair<String, String>>) {
                        links.forEach { (sourceId, detail) ->
                            personSourceStmt.clearBindings()
                            personSourceStmt.bindString(1, personId)
                            personSourceStmt.bindString(2, sourceId)
                            personSourceStmt.bindString(3, detail)
                            personSourceStmt.executeInsert()
                        }
                    }

                    override fun onFamily(
                        family: GenealogyFamily,
                        events: List<GenealogyEvent>,
                        notes: List<GenealogyNote>,
                    ) {
                        familyStmt.clearBindings()
                        familyStmt.bindString(1, family.id)
                        bindNullableString(familyStmt, 2, family.husbandId)
                        bindNullableString(familyStmt, 3, family.wifeId)
                        familyStmt.bindString(4, family.marriageDate)
                        bindNullableInt(familyStmt, 5, family.marriageYear)
                        bindNullableInt(familyStmt, 6, family.marriageMonth)
                        bindNullableInt(familyStmt, 7, family.marriageDay)
                        familyStmt.bindString(8, family.marriagePlace)
                        familyStmt.bindLong(9, if (family.divorced) 1L else 0L)
                        familyStmt.bindString(10, family.divorceDate)
                        familyStmt.bindString(11, family.marriageAttribution)
                        familyStmt.bindString(12, family.marriageSourceId)
                        familyStmt.executeInsert()

                        family.childIds.forEachIndexed { idx, childId ->
                            childStmt.clearBindings()
                            childStmt.bindString(1, family.id)
                            childStmt.bindString(2, childId)
                            childStmt.bindLong(3, idx.toLong())
                            childStmt.executeInsert()
                        }
                        events.forEach { ev ->
                            eventStmt.clearBindings()
                            eventStmt.bindNull(1)
                            eventStmt.bindString(2, family.id)
                            eventStmt.bindString(3, ev.tag)
                            eventStmt.bindString(4, ev.label)
                            eventStmt.bindString(5, ev.dateRaw)
                            bindNullableInt(eventStmt, 6, ev.year)
                            bindNullableInt(eventStmt, 7, ev.month)
                            bindNullableInt(eventStmt, 8, ev.day)
                            eventStmt.bindString(9, ev.place)
                            eventStmt.bindString(10, ev.description)
                            eventStmt.bindString(11, ev.attribution)
                            eventStmt.bindString(12, ev.sourceId)
                            eventStmt.executeInsert()
                        }
                        notes.forEach { note ->
                            noteStmt.clearBindings()
                            noteStmt.bindString(1, family.id)
                            noteStmt.bindString(2, note.text)
                            noteStmt.bindString(3, note.attribution)
                            noteStmt.bindString(4, note.sourceId)
                            noteStmt.executeInsert()
                        }
                        maybeCommitBatch()
                    }

                    override fun onSource(source: GenealogySourceRecord) {
                        val archiveName = extractFileName(source.localArchivePath)
                        val resolvedArchive = archiveName.takeIf { it.isNotBlank() }?.let { fn ->
                            File(capturedSourcesDir, fn).takeIf { it.isFile }?.absolutePath.orEmpty()
                        }.orEmpty()
                        val resolvedMime = source.mimeType.ifBlank {
                            if (resolvedArchive.isNotBlank()) GedcomCodec.guessMimeTypeForFileName(resolvedArchive) else ""
                        }
                        sourceStmt.clearBindings()
                        sourceStmt.bindString(1, source.id)
                        sourceStmt.bindString(2, source.title)
                        sourceStmt.bindString(3, source.author)
                        sourceStmt.bindString(4, source.publication)
                        sourceStmt.bindString(5, source.url)
                        sourceStmt.bindString(6, resolvedArchive)
                        sourceStmt.bindString(7, resolvedMime)
                        sourceStmt.bindString(8, source.excerpt)
                        sourceStmt.bindLong(9, if (resolvedArchive.isNotBlank()) System.currentTimeMillis() else source.capturedAtMillis)
                        sourceStmt.executeInsert()
                    }

                    override fun onExternalLink(link: ExternalLink) {
                        if (link.entityId.isBlank() || link.provider.isBlank() || link.externalId.isBlank()) return
                        externalLinkStmt.clearBindings()
                        externalLinkStmt.bindString(1, link.entityType)
                        externalLinkStmt.bindString(2, link.entityId)
                        externalLinkStmt.bindString(3, link.provider.lowercase(Locale.ROOT))
                        externalLinkStmt.bindString(4, link.externalId)
                        externalLinkStmt.bindString(5, link.externalUrl)
                        externalLinkStmt.bindString(6, link.rawPayloadJson.ifBlank { "{}" })
                        externalLinkStmt.bindLong(7, link.lastSyncedAtMillis)
                        externalLinkStmt.executeInsert()
                    }

                    override fun onSidecarMetadata(json: String) {
                        pendingSidecarJson = json
                    }
                },
                onProgress = onProgress,
            )

            // Restore locked_fields, external_links, and media provenance from dr5-sync-metadata.json sidecar if present
            pendingSidecarJson?.let { raw ->
                runCatching {
                    val obj = JSONObject(raw)
                    obj.optJSONObject("lockedFields")?.let { lockedObj ->
                        val keys = lockedObj.keys()
                        while (keys.hasNext()) {
                            val pid = keys.next()
                            val arr = lockedObj.optJSONArray(pid) ?: continue
                            val set = LinkedHashSet<String>()
                            for (i in 0 until arr.length()) {
                                arr.optString(i).takeIf { it.isNotBlank() }?.let(set::add)
                            }
                            if (set.isNotEmpty()) {
                                database.execSQL(
                                    "UPDATE people SET locked_fields = ? WHERE id = ?",
                                    arrayOf(encodeLockedFields(set), pid),
                                )
                            }
                        }
                    }
                    obj.optJSONArray("externalLinks")?.let { linksArr ->
                        for (i in 0 until linksArr.length()) {
                            val lo = linksArr.optJSONObject(i) ?: continue
                            val entityType = lo.optString("entityType", "person")
                            val entityId = lo.optString("entityId").trim()
                            val provider = lo.optString("provider").trim().lowercase(Locale.ROOT)
                            val extId = lo.optString("externalId").trim()
                            if (entityId.isNotEmpty() && provider.isNotEmpty() && extId.isNotEmpty()) {
                                externalLinkStmt.clearBindings()
                                externalLinkStmt.bindString(1, entityType)
                                externalLinkStmt.bindString(2, entityId)
                                externalLinkStmt.bindString(3, provider)
                                externalLinkStmt.bindString(4, extId)
                                externalLinkStmt.bindString(5, lo.optString("externalUrl"))
                                externalLinkStmt.bindString(6, lo.optString("rawPayloadJson", "{}"))
                                externalLinkStmt.bindLong(7, lo.optLong("lastSyncedAtMillis", 0L))
                                externalLinkStmt.executeInsert()
                            }
                        }
                    }
                    obj.optJSONArray("mediaProvenance")?.let { mediaArr ->
                        for (i in 0 until mediaArr.length()) {
                            val mo = mediaArr.optJSONObject(i) ?: continue
                            val ownerId = mo.optString("ownerId").trim()
                            val fileName = mo.optString("fileName").trim()
                            if (ownerId.isEmpty() || fileName.isEmpty()) continue
                            val sha = mo.optString("sha256Hash").trim().lowercase(Locale.ROOT)
                            val srcType = mo.optString("sourceType").ifBlank { MediaSourceType.GEDCOM_IMPORT }
                            val createdAt = mo.optLong("createdAtMillis", 0L)
                            database.execSQL(
                                "UPDATE media SET sha256_hash = ?, source_type = ?, created_at = ? WHERE owner_id = ? AND file_name = ?",
                                arrayOf(sha, srcType, createdAt.toString(), ownerId, fileName),
                            )
                        }
                    }
                }
            }

            database.setTransactionSuccessful()
            database.endTransaction()

            val existingHome = getMeta("home_person_id")?.takeIf { getPerson(it) != null }
            if (existingHome == null && firstPersonId != null) {
                db.insertWithOnConflict("meta", null, ContentValues().apply {
                    put("key", "home_person_id")
                    put("value", firstPersonId)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            setMeta("last_import_file", sourceFileName)
            if (notifyBackup) markGenealogyDirty()
            return summary
        } catch (t: Throwable) {
            if (database.inTransaction()) database.endTransaction()
            throw t
        } finally {
            personStmt.close()
            ftsStmt.close()
            familyStmt.close()
            childStmt.close()
            eventStmt.close()
            noteStmt.close()
            mediaStmt.close()
            sourceStmt.close()
            personSourceStmt.close()
            externalLinkStmt.close()
        }
    }

    // --- Queries ---

    fun getPerson(id: String): GenealogyPerson? =
        db.rawQuery("SELECT * FROM people WHERE id = ?", arrayOf(id)).use { c ->
            if (c.moveToFirst()) c.toPerson() else null
        }

    fun searchPeople(query: String, limit: Int = 50): List<GenealogyPerson> {
        val clean = query.trim()
        if (clean.isEmpty()) return emptyList()
        val ftsTokens = clean.split(Regex("\\s+"))
            .map { it.replace(Regex("[^\\p{L}\\p{N}]"), "") }
            .filter { it.isNotEmpty() }
        if (ftsTokens.isEmpty()) return emptyList()
        val matchExpr = ftsTokens.joinToString(" ") { "$it*" }
        val sql = """
            SELECT p.* FROM people p
            INNER JOIN people_fts f ON p.id = f.person_id
            WHERE people_fts MATCH ?
            ORDER BY p.surname COLLATE NOCASE, p.birth_year ASC
            LIMIT ?
        """.trimIndent()
        return runCatching {
            db.rawQuery(sql, arrayOf(matchExpr, limit.toString())).use { c ->
                val list = mutableListOf<GenealogyPerson>()
                while (c.moveToNext()) list.add(c.toPerson())
                list
            }
        }.getOrElse {
            val like = "%$clean%"
            db.rawQuery(
                "SELECT * FROM people WHERE full_name LIKE ? OR aka LIKE ? OR birth_place LIKE ? LIMIT ?",
                arrayOf(like, like, like, limit.toString()),
            ).use { c ->
                val list = mutableListOf<GenealogyPerson>()
                while (c.moveToNext()) list.add(c.toPerson())
                list
            }
        }
    }

    fun getParentRoles(personId: String): List<Pair<String, String>> {
        val sql = """
            SELECT f.husband_id, f.wife_id FROM families f
            INNER JOIN family_children fc ON f.id = fc.family_id
            WHERE fc.child_id = ?
        """.trimIndent()
        val parents = mutableListOf<Pair<String, String>>()
        db.rawQuery(sql, arrayOf(personId)).use { c ->
            while (c.moveToNext()) {
                c.getString(0)?.takeIf { it.isNotBlank() }?.let { parents.add(it to "FATHER") }
                c.getString(1)?.takeIf { it.isNotBlank() }?.let { parents.add(it to "MOTHER") }
            }
        }
        return parents.distinctBy { it.first }
    }

    fun getChildIds(personId: String): List<String> {
        val sql = """
            SELECT DISTINCT fc.child_id FROM family_children fc
            INNER JOIN families f ON f.id = fc.family_id
            WHERE f.husband_id = ? OR f.wife_id = ?
            ORDER BY fc.position ASC
        """.trimIndent()
        val out = mutableListOf<String>()
        db.rawQuery(sql, arrayOf(personId, personId)).use { c ->
            while (c.moveToNext()) out.add(c.getString(0))
        }
        return out
    }

    fun getSpouseIds(personId: String): List<String> {
        val out = mutableListOf<String>()
        db.rawQuery(
            "SELECT husband_id, wife_id FROM families WHERE husband_id = ? OR wife_id = ?",
            arrayOf(personId, personId),
        ).use { c ->
            while (c.moveToNext()) {
                val h = c.getString(0)
                val w = c.getString(1)
                if (h == personId && !w.isNullOrBlank()) out.add(w)
                else if (w == personId && !h.isNullOrBlank()) out.add(h)
            }
        }
        return out.distinct()
    }

    fun loadPedigree(rootId: String, generations: Int = 3): PedigreeNode? {
        val person = getPerson(rootId) ?: return null
        if (generations <= 1) return PedigreeNode(person)
        val parentRoles = getParentRoles(rootId)
        val fatherId = parentRoles.firstOrNull { it.second == "FATHER" }?.first
        val motherId = parentRoles.firstOrNull { it.second == "MOTHER" }?.first
        return PedigreeNode(
            person = person,
            father = fatherId?.let { loadPedigree(it, generations - 1) },
            mother = motherId?.let { loadPedigree(it, generations - 1) },
        )
    }

    fun getPersonDetail(personId: String): GenealogyPersonDetail? {
        val person = getPerson(personId) ?: return null
        val events = mutableListOf<GenealogyEvent>()
        db.rawQuery("SELECT * FROM events WHERE person_id = ? ORDER BY COALESCE(year, 9999), COALESCE(month, 99), COALESCE(day, 99)", arrayOf(personId)).use { c ->
            while (c.moveToNext()) events.add(c.toEvent())
        }
        val notes = mutableListOf<GenealogyNote>()
        db.rawQuery("SELECT * FROM notes WHERE owner_id = ?", arrayOf(personId)).use { c ->
            while (c.moveToNext()) notes.add(c.toNote())
        }
        val media = mutableListOf<GenealogyMedia>()
        db.rawQuery("SELECT * FROM media WHERE owner_id = ? ORDER BY is_primary DESC, id ASC", arrayOf(personId)).use { c ->
            while (c.moveToNext()) media.add(c.toMedia())
        }

        val parentIds = getParentRoles(personId).map { it.first }
        val parents = parentIds.mapNotNull(::getPerson)

        // Families where this person is a spouse
        val spouseGroups = mutableListOf<GenealogySpouseGroup>()
        db.rawQuery(
            "SELECT * FROM families WHERE husband_id = ? OR wife_id = ?",
            arrayOf(personId, personId),
        ).use { c ->
            while (c.moveToNext()) {
                val fam = c.toFamily(emptyList())
                val spouseId = if (fam.husbandId == personId) fam.wifeId else fam.husbandId
                val spouse = spouseId?.let(::getPerson)
                val childIds = mutableListOf<String>()
                db.rawQuery("SELECT child_id FROM family_children WHERE family_id = ? ORDER BY position ASC", arrayOf(fam.id)).use { cc ->
                    while (cc.moveToNext()) childIds.add(cc.getString(0))
                }
                val children = childIds.mapNotNull(::getPerson)
                spouseGroups.add(GenealogySpouseGroup(fam.copy(childIds = childIds), spouse, children))
                // Add marriage event into timeline if present
                if (fam.marriageDate.isNotBlank() || fam.marriagePlace.isNotBlank()) {
                    events.add(
                        GenealogyEvent(
                            familyId = fam.id,
                            tag = "MARR",
                            label = "Marriage",
                            dateRaw = fam.marriageDate,
                            year = fam.marriageYear,
                            month = fam.marriageMonth,
                            day = fam.marriageDay,
                            place = fam.marriagePlace,
                            description = spouse?.let { "Married ${it.fullName}" }.orEmpty(),
                            attribution = fam.marriageAttribution,
                            sourceId = fam.marriageSourceId,
                        ),
                    )
                }
            }
        }

        // Siblings (other children in the same parent families)
        val siblingIds = LinkedHashSet<String>()
        db.rawQuery(
            "SELECT fc2.child_id FROM family_children fc1 INNER JOIN family_children fc2 ON fc1.family_id = fc2.family_id WHERE fc1.child_id = ? AND fc2.child_id != ?",
            arrayOf(personId, personId),
        ).use { c ->
            while (c.moveToNext()) siblingIds.add(c.getString(0))
        }
        val siblings = siblingIds.mapNotNull(::getPerson)

        if (events.none { it.tag == "BIRT" } && (person.birthDate.isNotBlank() || person.birthPlace.isNotBlank())) {
            events.add(
                GenealogyEvent(
                    personId = person.id,
                    tag = "BIRT",
                    label = "Birth",
                    dateRaw = person.birthDate,
                    year = person.birthYear,
                    month = person.birthMonth,
                    day = person.birthDay,
                    place = person.birthPlace,
                ),
            )
        }
        if (events.none { it.tag == "DEAT" } && (person.deathDate.isNotBlank() || person.deathPlace.isNotBlank())) {
            events.add(
                GenealogyEvent(
                    personId = person.id,
                    tag = "DEAT",
                    label = "Death",
                    dateRaw = person.deathDate,
                    year = person.deathYear,
                    month = person.deathMonth,
                    day = person.deathDay,
                    place = person.deathPlace,
                ),
            )
        }
        if (events.none { it.tag == "BURI" } && (person.burialDate.isNotBlank() || person.burialPlace.isNotBlank())) {
            val bp = parseGedcomDate(person.burialDate)
            events.add(
                GenealogyEvent(
                    personId = person.id,
                    tag = "BURI",
                    label = "Burial",
                    dateRaw = person.burialDate,
                    year = bp.year,
                    month = bp.month,
                    day = bp.day,
                    place = person.burialPlace,
                ),
            )
        }

        val sortedEvents = events.sortedWith(compareBy({ it.year ?: 9999 }, { it.month ?: 99 }, { it.day ?: 99 }))
        val sources = getSourcesForPerson(personId)
        val externalLinks = getExternalLinks("person", personId)
        return GenealogyPersonDetail(person, sortedEvents, notes, media, parents, spouseGroups, siblings, sources, externalLinks)
    }

    fun findRelationshipToHome(targetId: String): RelationshipResult? {
        val homeId = getMeta("home_person_id") ?: return null
        return GenealogyGraph.findRelationship(
            homeId = homeId,
            targetId = targetId,
            getPerson = ::getPerson,
            getParents = ::getParentRoles,
            getChildren = ::getChildIds,
            getSpouses = ::getSpouseIds,
        )
    }

    private fun buildCloseRelativesMap(homeId: String): Map<String, Pair<Int, String>> {
        val map = HashMap<String, Pair<Int, String>>()
        map[homeId] = 0 to "You"

        getSpouseIds(homeId).forEach { sid -> map.putIfAbsent(sid, 1 to "Spouse") }
        getChildIds(homeId).forEach { cid ->
            map.putIfAbsent(cid, 1 to "Child")
            getChildIds(cid).forEach { gcid -> map.putIfAbsent(gcid, 2 to "Grandchild") }
        }

        // Direct ancestors up to 7 generations (bounded, fast)
        data class AncNode(val id: String, val gen: Int, val side: String)
        val queue = ArrayDeque<AncNode>()
        getParentRoles(homeId).forEach { (pid, role) ->
            val label = if (role == "FATHER") "Father" else "Mother"
            val side = if (role == "FATHER") "Paternal" else "Maternal"
            map.putIfAbsent(pid, 1 to label)
            queue.add(AncNode(pid, 1, side))
            // Siblings via parents
            getChildIds(pid).forEach { sibId ->
                if (sibId != homeId) map.putIfAbsent(sibId, 2 to "Sibling")
            }
        }
        while (queue.isNotEmpty() && map.size < 400) {
            val cur = queue.removeFirst()
            if (cur.gen >= 7) continue
            val nextGen = cur.gen + 1
            getParentRoles(cur.id).forEach { (pid, role) ->
                if (pid !in map) {
                    val base = if (role == "FATHER") "Grandfather" else "Grandmother"
                    val label = when (nextGen) {
                        2 -> "${cur.side} $base"
                        3 -> "Great-$base"
                        else -> {
                            val g = nextGen - 2
                            val ord = when {
                                g % 100 in 11..13 -> "${g}th"
                                g % 10 == 1 -> "${g}st"
                                g % 10 == 2 -> "${g}nd"
                                g % 10 == 3 -> "${g}rd"
                                else -> "${g}th"
                            }
                            "$ord Great-$base"
                        }
                    }
                    map[pid] = nextGen to label
                    queue.add(AncNode(pid, nextGen, cur.side))
                }
            }
        }
        return map
    }

    fun onThisDay(date: LocalDate, limit: Int = 20): List<OnThisDayMilestone> {
        val m = date.monthValue.toString()
        val d = date.dayOfMonth.toString()
        val yearNow = date.year
        val homeId = getMeta("home_person_id")
        val closeRelatives = if (homeId != null) buildCloseRelativesMap(homeId) else emptyMap()
        val results = mutableListOf<Pair<Int, OnThisDayMilestone>>()

        // Births on this day
        db.rawQuery(
            "SELECT * FROM people WHERE birth_month = ? AND birth_day = ? ORDER BY COALESCE(birth_year, 9999) DESC LIMIT 60",
            arrayOf(m, d),
        ).use { c ->
            while (c.moveToNext()) {
                val p = c.toPerson()
                val rel = closeRelatives[p.id]
                val priority = rel?.first ?: 100
                val yearsAgo = p.birthYear?.let { yearNow - it }?.takeIf { it >= 0 }
                val sub = buildString {
                    append("Born ")
                    append(p.birthYear?.toString() ?: p.birthDate)
                    if (yearsAgo != null) append(" · $yearsAgo yrs ago")
                }
                results.add(priority to OnThisDayMilestone(p.id, p.fullName, sub, p.birthYear, yearsAgo, MilestoneKind.BIRTH, rel?.second))
            }
        }

        // Marriages on this day
        db.rawQuery(
            "SELECT * FROM families WHERE marriage_month = ? AND marriage_day = ? ORDER BY COALESCE(marriage_year, 9999) DESC LIMIT 30",
            arrayOf(m, d),
        ).use { c ->
            while (c.moveToNext()) {
                val fam = c.toFamily(emptyList())
                val h = fam.husbandId?.let(::getPerson)
                val w = fam.wifeId?.let(::getPerson)
                val primary = h ?: w ?: continue
                val title = when {
                    h != null && w != null -> "${h.givenName.ifBlank { h.fullName }} & ${w.givenName.ifBlank { w.fullName }} ${h.surname}".trim()
                    else -> primary.fullName
                }
                val rel = closeRelatives[primary.id] ?: w?.id?.let { closeRelatives[it] }
                val priority = rel?.first ?: 100
                val yearsAgo = fam.marriageYear?.let { yearNow - it }?.takeIf { it >= 0 }
                val sub = buildString {
                    append("Married ")
                    append(fam.marriageYear?.toString() ?: fam.marriageDate)
                    if (yearsAgo != null) append(" · $yearsAgo yrs ago")
                }
                results.add(priority to OnThisDayMilestone(primary.id, title, sub, fam.marriageYear, yearsAgo, MilestoneKind.ANNIVERSARY, rel?.second))
            }
        }

        return results.sortedWith(compareBy<Pair<Int, OnThisDayMilestone>>({ it.first }, { -(it.second.year ?: 0) }))
            .map { it.second }
            .distinctBy { "${it.kind}:${it.personId}" }
            .take(limit)
    }

    // --- Grounded Tree Q&A Context Gathering ---

    internal data class TreeQuestionMatch(
        val id: String,
        val fullName: String,
        val lifespan: String,
        val relationLabel: String?,
        val isDirectAncestor: Boolean,
        val places: String,
        val snippet: String,
    )

    internal data class TreeQuestionContext(
        val homePerson: GenealogyPerson?,
        val totalPeople: Int,
        val totalFamilies: Int,
        val origins: GenealogyGraph.PedigreeOriginSummary?,
        val closeAncestors: List<String>,
        val directMatches: List<TreeQuestionMatch>,
        val extendedMatches: List<TreeQuestionMatch>,
        val keywords: List<String>,
    )

    fun gatherQuestionContext(question: String): TreeQuestionContext {
        val currentStats = stats()
        val homeId = currentStats.homePersonId
        val homePerson = homeId?.let(::getPerson)
        val keywords = GenealogyGraph.expandQuestionKeywords(question)

        // 1. Direct ancestors up to 9 generations with relationship labels
        val directAncestorMap = LinkedHashMap<String, Pair<Int, String>>()
        val closeAncestors = mutableListOf<String>()
        if (homeId != null) {
            data class Node(val id: String, val gen: Int, val side: String)
            val queue = ArrayDeque<Node>()
            getParentRoles(homeId).forEach { (pid, role) ->
                val label = if (role == "FATHER") "Father" else "Mother"
                val side = if (role == "FATHER") "Paternal" else "Maternal"
                if (directAncestorMap.putIfAbsent(pid, 1 to label) == null) {
                    queue.add(Node(pid, 1, side))
                }
            }
            while (queue.isNotEmpty() && directAncestorMap.size < 900) {
                val cur = queue.removeFirst()
                val person = getPerson(cur.id)
                if (person != null && cur.gen <= 4) {
                    val rel = directAncestorMap[cur.id]?.second.orEmpty()
                    val places = listOf(person.birthPlace, person.deathPlace).filter { it.isNotBlank() }.distinct().joinToString(" / ")
                    closeAncestors.add("${person.id} · $rel: ${person.fullName} (${person.lifespanLabel})${if (places.isNotBlank()) " — $places" else ""}")
                }
                if (cur.gen >= 9) continue
                val nextGen = cur.gen + 1
                getParentRoles(cur.id).forEach { (pid, role) ->
                    if (pid !in directAncestorMap) {
                        val base = if (role == "FATHER") "Grandfather" else "Grandmother"
                        val label = when (nextGen) {
                            2 -> "${cur.side} $base"
                            3 -> "${cur.side} Great-$base"
                            else -> {
                                val g = nextGen - 2
                                val ord = when {
                                    g % 100 in 11..13 -> "${g}th"
                                    g % 10 == 1 -> "${g}st"
                                    g % 10 == 2 -> "${g}nd"
                                    g % 10 == 3 -> "${g}rd"
                                    else -> "${g}th"
                                }
                                "${cur.side} $ord Great-$base"
                            }
                        }
                        directAncestorMap[pid] = nextGen to label
                        queue.add(Node(pid, nextGen, cur.side))
                    }
                }
            }
        }

        // 2. Exact pedigree origin breakdown up to 10 generations
        val origins = if (homeId != null) {
            GenealogyGraph.computePedigreeOrigins(
                homeId = homeId,
                getPerson = ::getPerson,
                getParents = ::getParentRoles,
                maxGenerations = 10,
            )
        } else null

        // 3. Scan direct ancestors' names, places, and notes against question keywords
        val directMatches = mutableListOf<TreeQuestionMatch>()
        val matchedIds = HashSet<String>()

        fun extractSnippet(text: String, terms: List<String>): String {
            if (text.isBlank()) return ""
            val lower = text.lowercase()
            val hitPos = terms.mapNotNull { t -> lower.indexOf(t).takeIf { it >= 0 } }.minOrNull()
            if (hitPos == null) return text.replace('\n', ' ').take(180)
            val start = (hitPos - 55).coerceAtLeast(0)
            val end = (hitPos + 145).coerceAtMost(text.length)
            return text.substring(start, end).replace('\n', ' ').trim()
        }

        if (keywords.isNotEmpty() && directAncestorMap.isNotEmpty()) {
            // Batch-load notes for direct ancestors
            val notesByOwner = HashMap<String, MutableList<String>>()
            directAncestorMap.keys.chunked(250).forEach { chunk ->
                val placeholders = chunk.joinToString(",") { "?" }
                db.rawQuery(
                    "SELECT owner_id, text FROM notes WHERE owner_id IN ($placeholders)",
                    chunk.toTypedArray(),
                ).use { c ->
                    while (c.moveToNext()) {
                        notesByOwner.getOrPut(c.getString(0)) { mutableListOf() }.add(c.getString(1))
                    }
                }
            }
            for ((ancId, genRel) in directAncestorMap) {
                if (directMatches.size >= 30) break
                val p = getPerson(ancId) ?: continue
                val places = listOf(p.birthPlace, p.deathPlace, p.burialPlace).filter { it.isNotBlank() }.distinct().joinToString("; ")
                val notesCombined = notesByOwner[ancId]?.joinToString(" | ").orEmpty()
                val haystack = "${p.fullName} ${p.aka} $places $notesCombined".lowercase()
                if (keywords.any { kw -> haystack.contains(kw) }) {
                    matchedIds.add(ancId)
                    directMatches.add(
                        TreeQuestionMatch(
                            id = p.id,
                            fullName = p.fullName,
                            lifespan = p.lifespanLabel,
                            relationLabel = "Gen ${genRel.first} (${genRel.second})",
                            isDirectAncestor = true,
                            places = places,
                            snippet = extractSnippet(notesCombined.ifBlank { places }, keywords),
                        ),
                    )
                }
            }
        }

        // 4. Tree-wide FTS4 search for keywords to catch extended relatives & any missed direct ancestors
        val extendedMatches = mutableListOf<TreeQuestionMatch>()
        if (keywords.isNotEmpty()) {
            val ftsOrExpr = keywords.take(12).joinToString(" OR ") { "$it*" }
            runCatching {
                db.rawQuery(
                    """
                    SELECT p.id, f.notes_preview FROM people p
                    INNER JOIN people_fts f ON p.id = f.person_id
                    WHERE people_fts MATCH ?
                    LIMIT 40
                    """.trimIndent(),
                    arrayOf(ftsOrExpr),
                ).use { c ->
                    while (c.moveToNext() && extendedMatches.size < 25) {
                        val pid = c.getString(0)
                        if (!matchedIds.add(pid)) continue
                        val p = getPerson(pid) ?: continue
                        val notePreview = c.getString(1).orEmpty()
                        val places = listOf(p.birthPlace, p.deathPlace, p.burialPlace).filter { it.isNotBlank() }.distinct().joinToString("; ")
                        val ancInfo = directAncestorMap[pid]
                        val match = TreeQuestionMatch(
                            id = p.id,
                            fullName = p.fullName,
                            lifespan = p.lifespanLabel,
                            relationLabel = ancInfo?.let { "Gen ${it.first} (${it.second})" },
                            isDirectAncestor = ancInfo != null,
                            places = places,
                            snippet = extractSnippet(notePreview.ifBlank { places }, keywords),
                        )
                        if (ancInfo != null) directMatches.add(match) else extendedMatches.add(match)
                    }
                }
            }
        }

        return TreeQuestionContext(
            homePerson = homePerson,
            totalPeople = currentStats.personCount,
            totalFamilies = currentStats.familyCount,
            origins = origins,
            closeAncestors = closeAncestors,
            directMatches = directMatches,
            extendedMatches = extendedMatches,
            keywords = keywords,
        )
    }

    // --- Priority Queue for Background Research Agent ---

    fun nextResearchTargets(limit: Int = 5): List<GenealogyPerson> {
        val totalPeople = db.rawQuery("SELECT COUNT(*) FROM people", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        if (totalPeople == 0) return emptyList()

        var passStartedAt = getMeta("research_pass_started_at")?.toLongOrNull() ?: 0L
        val checkedInPassCount = db.rawQuery(
            "SELECT COUNT(*) FROM researched WHERE checked_at >= ?",
            arrayOf(passStartedAt.toString()),
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

        // Once every single person in the tree has been validated in this pass, start a fresh pass from the top.
        if (checkedInPassCount >= totalPeople) {
            passStartedAt = System.currentTimeMillis()
            val prevPasses = getMeta("research_pass_count")?.toIntOrNull() ?: 1
            setMeta("research_pass_started_at", passStartedAt.toString())
            setMeta("research_pass_count", (prevPasses + 1).toString())
        }

        val checkedThisPass = HashSet<String>()
        db.rawQuery(
            "SELECT person_id FROM researched WHERE checked_at >= ?",
            arrayOf(passStartedAt.toString()),
        ).use { c ->
            while (c.moveToNext()) checkedThisPass.add(c.getString(0))
        }

        val homeId = getMeta("home_person_id")
        val picked = mutableListOf<GenealogyPerson>()
        val pickedIds = HashSet<String>()

        // Tier 1: Priority BFS outward from Home person (you, parents, spouses, children, ancestors)
        if (homeId != null) {
            val visited = HashSet<String>().apply { add(homeId) }
            val queue = ArrayDeque<String>().apply { add(homeId) }
            while (queue.isNotEmpty() && picked.size < limit && visited.size <= 1500) {
                val id = queue.removeFirst()
                if (id !in checkedThisPass && pickedIds.add(id)) {
                    getPerson(id)?.let { picked.add(it) }
                }
                if (picked.size >= limit) break
                for ((pid, _) in getParentRoles(id)) {
                    if (visited.add(pid)) queue.add(pid)
                }
                if (visited.size < 600) {
                    for (sid in getSpouseIds(id)) {
                        if (visited.add(sid)) queue.add(sid)
                    }
                    for (cid in getChildIds(id)) {
                        if (visited.add(cid)) queue.add(cid)
                    }
                }
            }
        }

        // Tier 2: Remaining people across the entire tree not yet validated in the current pass
        if (picked.size < limit) {
            val remaining = limit - picked.size
            val sql = """
                SELECT p.* FROM people p
                LEFT JOIN researched r ON p.id = r.person_id AND r.checked_at >= ?
                WHERE r.person_id IS NULL
                ORDER BY CASE WHEN p.birth_year IS NOT NULL THEN 0 ELSE 1 END ASC, COALESCE(p.birth_year, 0) DESC, p.id ASC
                LIMIT ?
            """.trimIndent()
            db.rawQuery(sql, arrayOf(passStartedAt.toString(), (remaining + picked.size).toString())).use { c ->
                while (c.moveToNext() && picked.size < limit) {
                    val p = c.toPerson()
                    if (pickedIds.add(p.id)) picked.add(p)
                }
            }
        }
        return picked
    }

    fun markResearched(personId: String) {
        db.insertWithOnConflict("researched", null, ContentValues().apply {
            put("person_id", personId)
            put("checked_at", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    // --- Local Offline Tree Health Audit (Conflicts + Duplicates + Typos) ---

    fun runLocalAudit(maxProposalsToAdd: Int = 40): Int {
        var added = 0
        var typosAdded = 0
        val maxTypos = (maxProposalsToAdd / 2).coerceAtLeast(10)
        val homeId = getMeta("home_person_id")

        // 1. Audit ancestors & relatives near Home first, then sample broader tree for timeline conflicts & typos.
        val candidateIds = LinkedHashSet<String>()
        if (homeId != null) {
            val queue = ArrayDeque<String>().apply { add(homeId) }
            while (queue.isNotEmpty() && candidateIds.size < 600) {
                val id = queue.removeFirst()
                if (!candidateIds.add(id)) continue
                getParentRoles(id).forEach { (pid, _) -> if (pid !in candidateIds) queue.add(pid) }
                getChildIds(id).forEach { cid -> if (cid !in candidateIds && candidateIds.size < 600) queue.add(cid) }
            }
        }
        // Also find obvious global SQL conflicts (death < birth or lifespan > 112)
        db.rawQuery(
            "SELECT id FROM people WHERE birth_year IS NOT NULL AND death_year IS NOT NULL AND (death_year < birth_year OR death_year - birth_year > 112) LIMIT 40",
            null,
        ).use { c -> while (c.moveToNext()) candidateIds.add(c.getString(0)) }

        for (id in candidateIds) {
            if (added >= maxProposalsToAdd) break
            val p = getPerson(id) ?: continue
            val parents = getParentRoles(id).mapNotNull { getPerson(it.first) }
            val marriageYears = mutableListOf<Int>()
            db.rawQuery(
                "SELECT marriage_year FROM families WHERE (husband_id = ? OR wife_id = ?) AND marriage_year IS NOT NULL",
                arrayOf(id, id),
            ).use { c -> while (c.moveToNext()) marriageYears.add(c.getInt(0)) }

            GenealogyGraph.auditPerson(p, parents, marriageYears).forEach { conflict ->
                val propId = "conflict:${conflict.personId}:${conflict.headline.hashCode()}"
                if (insertProposalIfNew(
                        GenealogyProposal(
                            id = propId,
                            kind = ProposalKind.CONFLICT,
                            personId = conflict.personId,
                            personName = "${p.fullName} (${p.lifespanLabel})",
                            confidence = conflict.confidence,
                            sourceName = "Local Tree Audit",
                            headline = conflict.headline,
                            reasoning = conflict.reasoning,
                        ),
                    )
                ) added++
            }

            if (added < maxProposalsToAdd && typosAdded < maxTypos) {
                val typos = GenealogyGraph.auditPersonTypos(p)
                if (typos.isNotEmpty()) {
                    val changesJson = JSONObject().apply {
                        typos.forEach { (field, pair) -> put(field, pair.second) }
                    }
                    val summary = typos.entries.joinToString("; ") { (field, pair) ->
                        "$field: '${pair.first}' → '${pair.second}'"
                    }
                    val propId = "typo:${p.id}:${typos.keys.sorted().joinToString(",")}"
                    if (insertProposalIfNew(
                            GenealogyProposal(
                                id = propId,
                                kind = ProposalKind.EVIDENCE,
                                personId = p.id,
                                personName = "${p.fullName} (${p.lifespanLabel})",
                                confidence = 95,
                                sourceName = "Local Typo Audit",
                                headline = "Fix ${typos.size} typo${if (typos.size == 1) "" else "s"} in record",
                                reasoning = summary,
                                proposedChangesJson = changesJson.toString(),
                            ),
                        )
                    ) {
                        added++
                        typosAdded++
                    }
                }
            }
        }

        // 2. Fast indexed duplicate scan across surname + birth year buckets
        val dupSql = """
            SELECT p1.id, p2.id
            FROM people p1
            INNER JOIN people p2
              ON p1.surname = p2.surname COLLATE NOCASE
              AND p1.id < p2.id
              AND p1.birth_year IS NOT NULL AND p2.birth_year IS NOT NULL
              AND ABS(p1.birth_year - p2.birth_year) <= 2
            WHERE p1.surname != ''
            LIMIT 250
        """.trimIndent()
        db.rawQuery(dupSql, null).use { c ->
            while (c.moveToNext() && added < maxProposalsToAdd) {
                val a = getPerson(c.getString(0)) ?: continue
                val b = getPerson(c.getString(1)) ?: continue
                val match = GenealogyGraph.scoreDuplicatePair(a, b) ?: continue
                val propId = "dup:${match.primaryId}:${match.secondaryId}"
                if (insertProposalIfNew(
                        GenealogyProposal(
                            id = propId,
                            kind = ProposalKind.DUPLICATE,
                            personId = match.primaryId,
                            personName = match.primaryName,
                            secondaryPersonId = match.secondaryId,
                            secondaryPersonName = match.secondaryName,
                            confidence = match.confidence,
                            sourceName = "Local Tree Audit",
                            headline = "Likely duplicate profiles",
                            reasoning = match.reasoning,
                        ),
                    )
                ) added++
            }
        }
        return added
    }

    // --- Proposals (Review Queue) ---

    fun insertProposalIfNew(proposal: GenealogyProposal): Boolean {
        val blocked = db.rawQuery(
            "SELECT 1 FROM proposals WHERE id = ? AND status IN ('PENDING', 'REJECTED')",
            arrayOf(proposal.id),
        ).use { it.moveToFirst() }
        if (blocked) return false
        db.insertWithOnConflict(
            "proposals",
            null,
            ContentValues().apply {
                put("id", proposal.id)
                put("kind", proposal.kind.name)
                put("status", proposal.status.name)
                put("person_id", proposal.personId)
                put("person_name", proposal.personName)
                put("secondary_person_id", proposal.secondaryPersonId)
                put("secondary_person_name", proposal.secondaryPersonName)
                put("confidence", proposal.confidence)
                put("source_name", proposal.sourceName)
                put("source_url", proposal.sourceUrl)
                put("headline", proposal.headline)
                put("reasoning", proposal.reasoning)
                put("proposed_changes_json", proposal.proposedChangesJson)
                put("captured_image_path", proposal.capturedImagePath)
                put("created_at", proposal.createdAtMillis)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        return true
    }

    fun getPendingProposals(kind: ProposalKind? = null, limit: Int = 100): List<GenealogyProposal> {
        val sql = if (kind == null) {
            "SELECT * FROM proposals WHERE status = 'PENDING' ORDER BY confidence DESC, created_at DESC LIMIT ?"
        } else {
            "SELECT * FROM proposals WHERE status = 'PENDING' AND kind = ? ORDER BY confidence DESC, created_at DESC LIMIT ?"
        }
        val args = if (kind == null) arrayOf(limit.toString()) else arrayOf(kind.name, limit.toString())
        val list = mutableListOf<GenealogyProposal>()
        db.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) list.add(c.toProposal())
        }
        return list
    }

    fun rejectProposal(proposalId: String) {
        db.update(
            "proposals",
            ContentValues().apply { put("status", ProposalStatus.REJECTED.name) },
            "id = ?",
            arrayOf(proposalId),
        )
    }

    fun markProposalResolved(proposalId: String) {
        db.update(
            "proposals",
            ContentValues().apply { put("status", ProposalStatus.APPROVED.name) },
            "id = ?",
            arrayOf(proposalId),
        )
    }

    fun updateProposalAnalysis(
        proposalId: String,
        headline: String,
        reasoning: String,
        confidence: Int,
        sourceName: String,
        sourceUrl: String,
        proposedChangesJson: String? = null,
    ) {
        db.update(
            "proposals",
            ContentValues().apply {
                put("headline", headline)
                put("reasoning", reasoning)
                put("confidence", confidence.coerceIn(10, 99))
                put("source_name", sourceName)
                put("source_url", sourceUrl)
                if (proposedChangesJson != null) put("proposed_changes_json", proposedChangesJson)
            },
            "id = ?",
            arrayOf(proposalId),
        )
    }

    fun getProposal(proposalId: String): GenealogyProposal? =
        db.rawQuery("SELECT * FROM proposals WHERE id = ?", arrayOf(proposalId)).use { c ->
            if (c.moveToFirst()) c.toProposal() else null
        }

    fun approveProposal(proposalId: String): Boolean {
        val proposal = getProposal(proposalId) ?: return false

        when (proposal.kind) {
            ProposalKind.DUPLICATE -> {
                val changes = runCatching { JSONObject(proposal.proposedChangesJson) }.getOrDefault(JSONObject())
                val verdict = changes.optString("verdict").trim().uppercase(Locale.ROOT)
                val isDistinct = verdict == "DISTINCT" ||
                    (verdict.isBlank() && proposal.headline.contains("distinct", ignoreCase = true))
                val secondary = proposal.secondaryPersonId
                if (isDistinct) {
                    // Keep profiles separate, apply any AI-discovered fixes to Profile A and/or Profile B, and link the archived source.
                    val profileAChanges = changes.optJSONObject("profileAChanges")
                    val profileBChanges = changes.optJSONObject("profileBChanges")
                    val sourceMeta = JSONObject().apply {
                        listOf("resolvedSourceUrl", "sourceArchivePath", "sourceTitle", "sourceMimeType", "sourceExcerpt", "sourceCaptureBlockedReason").forEach { k ->
                            changes.optString(k).takeIf { it.isNotBlank() }?.let { put(k, it) }
                        }
                        changes.optJSONArray("additionalSources")?.takeIf { it.length() > 0 }?.let {
                            put("additionalSources", it)
                        }
                        if (!secondary.isNullOrBlank()) {
                            put("linkedPersonIds", org.json.JSONArray().put(proposal.personId).put(secondary))
                        }
                    }
                    fun mergeWithSource(part: JSONObject?): JSONObject {
                        val merged = JSONObject(sourceMeta.toString())
                        if (part != null) {
                            val keys = part.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                merged.put(k, part.get(k))
                            }
                        }
                        return merged
                    }
                    applyEvidenceChanges(proposal.copy(proposedChangesJson = mergeWithSource(profileAChanges).toString()))
                    if (!secondary.isNullOrBlank() && profileBChanges != null && profileBChanges.length() > 0) {
                        applyEvidenceChanges(
                            proposal.copy(
                                personId = secondary,
                                proposedChangesJson = mergeWithSource(profileBChanges).toString(),
                            ),
                        )
                    }
                } else {
                    if (!secondary.isNullOrBlank()) mergePeople(proposal.personId, secondary)
                    if (changes.length() > 0 || proposal.sourceUrl.startsWith("http")) {
                        val profileAChanges = changes.optJSONObject("profileAChanges")
                        val merged = JSONObject(changes.toString())
                        if (profileAChanges != null) {
                            val keys = profileAChanges.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                merged.put(k, profileAChanges.get(k))
                            }
                        }
                        applyEvidenceChanges(proposal.copy(proposedChangesJson = merged.toString()))
                    }
                }
            }
            ProposalKind.EVIDENCE -> {
                applyEvidenceChanges(proposal)
            }
            ProposalKind.CONFLICT -> {
                // Conflict acknowledged/cleared; user can also edit directly on profile.
            }
        }
        db.update(
            "proposals",
            ContentValues().apply { put("status", ProposalStatus.APPROVED.name) },
            "id = ?",
            arrayOf(proposalId),
        )
        return true
    }

    fun resolveConflictProposal(
        proposalId: String,
        personId: String,
        newBirthDate: String?,
        clearBirthDate: Boolean,
        newDeathDate: String?,
        clearDeathDate: Boolean,
        attribution: ManualAttribution,
        resolutionSummary: String = "Resolved timeline conflict",
        unlinkParentId: String? = null,
        targetPersonId: String? = null,
    ): Boolean {
        val editId = targetPersonId?.takeIf { it.isNotBlank() } ?: personId
        val target = getPerson(editId) ?: return false
        var updated = target
        if (clearBirthDate) {
            updated = updated.copy(birthDate = "", birthYear = null, birthMonth = null, birthDay = null)
        } else if (newBirthDate != null) {
            val clean = newBirthDate.trim()
            val parsed = parseGedcomDate(clean)
            updated = updated.copy(
                birthDate = clean,
                birthYear = parsed.year,
                birthMonth = parsed.month,
                birthDay = parsed.day,
            )
        }
        if (clearDeathDate) {
            updated = updated.copy(deathDate = "", deathYear = null, deathMonth = null, deathDay = null)
        } else if (newDeathDate != null) {
            val clean = newDeathDate.trim()
            val parsed = parseGedcomDate(clean)
            updated = updated.copy(
                deathDate = clean,
                deathYear = parsed.year,
                deathMonth = parsed.month,
                deathDay = parsed.day,
            )
        }
        val (attrLabel, srcId) = recordManualAttribution(
            personIds = listOf(personId, editId).distinct(),
            attribution = attribution,
            actionSummary = resolutionSummary,
        )
        if (!unlinkParentId.isNullOrBlank()) {
            unlinkParentFromPerson(childId = personId, parentId = unlinkParentId)
        }
        if (updated != target) {
            updatePerson(updated, vitalAttribution = attrLabel, vitalSourceId = srcId)
        }
        markProposalResolved(proposalId)
        return true
    }

    private fun applyEvidenceChanges(proposal: GenealogyProposal) {
        val person = getPerson(proposal.personId) ?: return
        val changes = runCatching { JSONObject(proposal.proposedChangesJson) }.getOrDefault(JSONObject())

        val sourceUrl = changes.optString("resolvedSourceUrl").ifBlank { proposal.sourceUrl }.trim()
        var archivePath = changes.optString("sourceArchivePath").trim()
        val rawTitle = changes.optString("sourceTitle").ifBlank { proposal.sourceName }.trim()
        val sourceTitle = GenealogyExternalArchives.deriveFriendlySourceTitle(rawTitle, sourceUrl)
        val rawExcerpt = changes.optString("sourceExcerpt").trim()
        val cleanRawExcerpt = rawExcerpt.takeIf {
            it.isNotBlank() && GenealogyExternalArchives.isUnusableWebCapture("", it, "") == null
        }.orEmpty()
        val sourceExcerpt = cleanRawExcerpt.ifBlank { proposal.reasoning }.trim().take(1200)
        val sourceMime = changes.optString("sourceMimeType").ifBlank { "text/plain" }
        val captureBlockedReason = changes.optString("sourceCaptureBlockedReason").trim()
        val isCleanupProposal = proposal.sourceName == "Local Typo Audit" ||
            proposal.sourceName == "Record Cleanup" ||
            proposal.headline.contains("typo", ignoreCase = true) ||
            proposal.headline.contains("spelling", ignoreCase = true) ||
            proposal.headline.contains("formatting", ignoreCase = true)

        // 1. Save & archive primary AND all additional verified external sources (deduplicating files by URL/identity)
        val allSavedSources = mutableListOf<GenealogySourceRecord>()
        val seenSavedSourceIds = HashSet<String>()
        val sourceProvider = changes.optString("_sourceProvider").trim().lowercase(Locale.ROOT)

        fun persistProposalSource(
            rawUrl: String,
            rawPath: String,
            titleHint: String,
            publicationHint: String,
            mimeHint: String,
            excerptHint: String,
            blockedReason: String,
            fallbackSummary: String,
            fileSuffix: String,
        ): GenealogySourceRecord? {
            val cleanUrl = rawUrl.trim()
            val usableUrl = cleanUrl.startsWith("http") &&
                !GenealogyExternalArchives.isBareHomepageUrl(cleanUrl) &&
                !GenealogyExternalArchives.isUnresolvedProxyUrl(cleanUrl)
            var resolvedPath = rawPath.trim()
            if (!usableUrl && resolvedPath.isBlank()) return null

            val resolvedTitle = GenealogyExternalArchives.deriveFriendlySourceTitle(titleHint, cleanUrl)
                .ifBlank { "Verified Source" }

            // Validate incoming staged/archived file
            if (resolvedPath.isNotBlank()) {
                val incomingFile = File(resolvedPath)
                val isBrokenTxt = incomingFile.isFile &&
                    incomingFile.extension.equals("txt", ignoreCase = true) &&
                    runCatching {
                        GenealogyExternalArchives.inspectArchivedTextFileForBrokenCapture(incomingFile.readText(Charsets.UTF_8)) != null
                    }.getOrDefault(false)
                if (!incomingFile.isFile || isBrokenTxt) {
                    if (isBrokenTxt) runCatching { incomingFile.delete() }
                    resolvedPath = ""
                }
            }

            // Deduplicate against any existing archived source file for this same canonical URL or record identity
            val existingSource = if (usableUrl) findSourceByUrlOrIdentity(cleanUrl) else null
            val existingFile = existingSource?.localArchivePath
                ?.takeIf { it.isNotBlank() }
                ?.let { File(it) }
                ?.takeIf { it.isFile }

            if (existingFile != null) {
                val existingIsRich = GenealogyExternalArchives.isRichOfflineArchiveFile(existingFile)
                val incomingFile = resolvedPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.isFile }
                val incomingIsRich = incomingFile != null && GenealogyExternalArchives.isRichOfflineArchiveFile(incomingFile)
                if (incomingFile != null && incomingFile.absolutePath != existingFile.absolutePath) {
                    if (!existingIsRich && incomingIsRich && existingFile.extension.equals(incomingFile.extension, ignoreCase = true)) {
                        runCatching {
                            incomingFile.copyTo(existingFile, overwrite = true)
                            if (incomingFile.parentFile?.absolutePath == stagedSourcesDir.absolutePath) {
                                incomingFile.delete()
                            }
                        }
                    } else if (incomingFile.parentFile?.absolutePath == stagedSourcesDir.absolutePath) {
                        runCatching { incomingFile.delete() }
                    }
                }
                resolvedPath = existingFile.absolutePath
            } else if (resolvedPath.isNotBlank()) {
                val stagedFile = File(resolvedPath)
                if (stagedFile.parentFile?.absolutePath == stagedSourcesDir.absolutePath) {
                    capturedSourcesDir.mkdirs()
                    val promoted = File(capturedSourcesDir, stagedFile.name)
                    runCatching {
                        stagedFile.copyTo(promoted, overwrite = true)
                        stagedFile.delete()
                        resolvedPath = promoted.absolutePath
                    }
                }
            }

            if (resolvedPath.isBlank() || !File(resolvedPath).isFile) {
                val captureStatus = if (blockedReason.isNotBlank()) {
                    "Verified web reference ($blockedReason — open original URL in browser to verify)"
                } else {
                    "Verified web reference — open original URL in browser to verify"
                }
                val fallbackFile = GenealogyExternalArchives.writeFallbackSourceArchive(
                    title = resolvedTitle,
                    originalUrl = cleanUrl,
                    summaryText = fallbackSummary.ifBlank { excerptHint.ifBlank { proposal.reasoning } },
                    destDir = capturedSourcesDir,
                    fileStem = GenealogyExternalArchives.buildSourceFileStem(
                        personId = person.id,
                        sourceName = resolvedTitle,
                        url = cleanUrl,
                        suffix = fileSuffix,
                    ),
                    captureStatus = captureStatus,
                )
                resolvedPath = fallbackFile.absolutePath
            }

            val finalMime = if (resolvedPath.isNotBlank()) {
                GedcomCodec.guessMimeTypeForFileName(File(resolvedPath).name)
            } else mimeHint.ifBlank { "text/html" }

            val saved = upsertSource(
                GenealogySourceRecord(
                    id = existingSource?.id.orEmpty(),
                    title = resolvedTitle,
                    publication = publicationHint.takeUnless { it.isBlank() || GenealogyExternalArchives.isGenericSiteTitle(it) }
                        ?: resolvedTitle,
                    url = if (usableUrl) cleanUrl else existingSource?.url.orEmpty(),
                    localArchivePath = resolvedPath,
                    mimeType = finalMime,
                    excerpt = excerptHint.trim().take(1200),
                    capturedAtMillis = System.currentTimeMillis(),
                    provider = sourceProvider,
                ),
            )
            if (seenSavedSourceIds.add(saved.id)) {
                allSavedSources.add(saved)
            }
            return saved
        }

        var savedSource: GenealogySourceRecord? = null
        val isUsableExternalUrl = sourceUrl.startsWith("http") &&
            !GenealogyExternalArchives.isBareHomepageUrl(sourceUrl) &&
            !GenealogyExternalArchives.isUnresolvedProxyUrl(sourceUrl)
        val hasExternalSource = !isCleanupProposal && (isUsableExternalUrl || archivePath.isNotBlank())
        if (hasExternalSource) {
            val structuredFacts = buildList {
                changes.optString("sex").takeIf { it.isNotBlank() }?.let { add("Sex: $it") }
                changes.optString("birthDate").takeIf { it.isNotBlank() }?.let { add("Birth Date: $it") }
                changes.optString("birthPlace").takeIf { it.isNotBlank() }?.let { add("Birth Place: $it") }
                changes.optString("deathDate").takeIf { it.isNotBlank() }?.let { add("Death Date: $it") }
                changes.optString("deathPlace").takeIf { it.isNotBlank() }?.let { add("Death Place: $it") }
                changes.optString("burialDate").takeIf { it.isNotBlank() }?.let { add("Burial Date: $it") }
                changes.optString("burialPlace").takeIf { it.isNotBlank() }?.let { add("Burial Place: $it") }
                changes.optString("marriageDate").takeIf { it.isNotBlank() }?.let { add("Marriage Date: $it") }
                changes.optString("marriagePlace").takeIf { it.isNotBlank() }?.let { add("Marriage Place: $it") }
                changes.optJSONArray("events")?.let { evArr ->
                    for (i in 0 until evArr.length()) {
                        val ev = evArr.optJSONObject(i) ?: continue
                        val lbl = ev.optString("label").trim()
                        val dt = ev.optString("dateRaw").trim()
                        val pl = ev.optString("place").trim()
                        val desc = ev.optString("description").trim()
                        val line = listOf(lbl, dt, pl, desc).filter { it.isNotBlank() }.joinToString(" · ")
                        if (line.isNotBlank()) add("Event: $line")
                    }
                }
            }
            val primaryFallbackSummary = buildString {
                appendLine("Subject: ${person.fullName} (${person.id})")
                appendLine("Summary: ${proposal.headline}")
                if (structuredFacts.isNotEmpty()) {
                    appendLine()
                    appendLine("Verified Record Facts:")
                    structuredFacts.forEach { appendLine("- $it") }
                }
                if (proposal.reasoning.isNotBlank()) {
                    appendLine()
                    appendLine("Evidence Notes:")
                    appendLine(proposal.reasoning.trim())
                }
                if (cleanRawExcerpt.isNotBlank() && !proposal.reasoning.contains(cleanRawExcerpt.take(80), ignoreCase = true)) {
                    appendLine()
                    appendLine("Source Excerpt:")
                    appendLine(cleanRawExcerpt)
                }
            }
            savedSource = persistProposalSource(
                rawUrl = sourceUrl,
                rawPath = archivePath,
                titleHint = sourceTitle.ifBlank { proposal.headline },
                publicationHint = proposal.sourceName,
                mimeHint = sourceMime,
                excerptHint = sourceExcerpt,
                blockedReason = captureBlockedReason,
                fallbackSummary = primaryFallbackSummary,
                fileSuffix = "${System.currentTimeMillis() % 100000}",
            )
        } else if (changes.optString("_citationText").isNotBlank()) {
            val citationText = changes.optString("_citationText").trim()
            val citationTitle = changes.optString("_sourceTitle").ifBlank { proposal.headline }.trim()
            savedSource = upsertSource(
                GenealogySourceRecord(
                    id = "",
                    title = citationTitle.ifBlank { proposal.sourceName },
                    publication = proposal.sourceName,
                    url = sourceUrl,
                    excerpt = citationText,
                    capturedAtMillis = System.currentTimeMillis(),
                    provider = sourceProvider,
                ),
            )
            if (seenSavedSourceIds.add(savedSource.id)) allSavedSources.add(savedSource)
        }

        // Persist & archive EVERY additional supporting resource collected during research
        if (!isCleanupProposal) {
            changes.optJSONArray("additionalSources")?.let { extraArr ->
                for (i in 0 until extraArr.length()) {
                    val item = extraArr.optJSONObject(i) ?: continue
                    val exUrl = item.optString("url").trim()
                    val exPath = item.optString("archivePath").trim()
                    val exTitle = item.optString("title").trim()
                    val exMime = item.optString("mimeType").trim().ifBlank { "text/html" }
                    val exExcerpt = item.optString("excerpt").trim()
                    val exBlocked = item.optString("captureBlockedReason").trim()
                    val persistedExtra = persistProposalSource(
                        rawUrl = exUrl,
                        rawPath = exPath,
                        titleHint = exTitle.ifBlank { proposal.headline },
                        publicationHint = exTitle,
                        mimeHint = exMime,
                        excerptHint = exExcerpt.ifBlank { proposal.reasoning },
                        blockedReason = exBlocked,
                        fallbackSummary = buildString {
                            appendLine("Subject: ${person.fullName} (${person.id})")
                            appendLine("Supporting Resource: ${exTitle.ifBlank { exUrl }}")
                            if (exExcerpt.isNotBlank()) {
                                appendLine()
                                appendLine("Excerpt:")
                                appendLine(exExcerpt)
                            }
                            if (proposal.reasoning.isNotBlank()) {
                                appendLine()
                                appendLine("Research Notes:")
                                appendLine(proposal.reasoning.trim())
                            }
                        },
                        fileSuffix = "add_${i}_${System.currentTimeMillis() % 10000}",
                    )
                    if (savedSource == null && persistedExtra != null) {
                        savedSource = persistedExtra
                    }
                }
            }
        }

        // Link EVERY saved source to this person and all cross-matched linkedPersonIds
        val linkedArr = changes.optJSONArray("linkedPersonIds")
        allSavedSources.forEach { src ->
            linkSourceToPerson(person.id, src.id, proposal.headline)
            if (linkedArr != null) {
                for (i in 0 until linkedArr.length()) {
                    val linkedId = linkedArr.optString(i).trim()
                    if (linkedId.isNotBlank() && linkedId != person.id && getPerson(linkedId) != null) {
                        linkSourceToPerson(linkedId, src.id, proposal.headline)
                    }
                }
            }
        }

        changes.optJSONArray("_externalLinks")?.let { linksArr ->
            val now = System.currentTimeMillis()
            for (i in 0 until linksArr.length()) {
                val lo = linksArr.optJSONObject(i) ?: continue
                val prov = lo.optString("provider").trim().lowercase(Locale.ROOT)
                val extId = lo.optString("externalId").trim()
                if (prov.isNotEmpty() && extId.isNotEmpty()) {
                    upsertExternalLink(
                        ExternalLink(
                            entityType = "person",
                            entityId = person.id,
                            provider = prov,
                            externalId = extId,
                            externalUrl = lo.optString("url", lo.optString("externalUrl")),
                            lastSyncedAtMillis = now,
                        ),
                    )
                }
            }
        }
        val defaultSourceAttr = savedSource?.title
            ?: proposal.sourceName.takeIf { !isCleanupProposal && it.isNotBlank() && it != "Gemini Research" }.orEmpty()
        val defaultSourceId = savedSource?.id.orEmpty()

        // 2. Apply profile & vital changes
        var updated = person
        var nameChanged = false
        changes.optString("givenName").takeIf { it.isNotBlank() }?.let {
            updated = updated.copy(givenName = it)
            nameChanged = true
        }
        changes.optString("surname").takeIf { it.isNotBlank() }?.let {
            updated = updated.copy(surname = it)
            nameChanged = true
        }
        if (nameChanged) {
            val rebuilt = listOf(updated.givenName, updated.surname, updated.suffix)
                .filter { it.isNotBlank() }
                .joinToString(" ")
                .ifBlank { updated.fullName }
            updated = updated.copy(fullName = rebuilt)
        }
        changes.optString("aka").takeIf { it.isNotBlank() }?.let { updated = updated.copy(aka = it) }
        GenealogyExternalArchives.normalizeSexCode(changes.optString("sex"))?.let {
            updated = updated.copy(sex = it)
        }
        if (changes.optBoolean("clearBirthDate", false)) {
            updated = updated.copy(birthDate = "", birthYear = null, birthMonth = null, birthDay = null)
        } else {
            changes.optString("birthDate").takeIf { it.isNotBlank() }?.let { raw ->
                val parsed = parseGedcomDate(raw)
                updated = updated.copy(birthDate = raw, birthYear = parsed.year, birthMonth = parsed.month, birthDay = parsed.day)
            }
        }
        changes.optString("birthPlace").takeIf { it.isNotBlank() }?.let { updated = updated.copy(birthPlace = it) }
        if (changes.optBoolean("clearDeathDate", false)) {
            updated = updated.copy(deathDate = "", deathYear = null, deathMonth = null, deathDay = null)
        } else {
            changes.optString("deathDate").takeIf { it.isNotBlank() }?.let { raw ->
                val parsed = parseGedcomDate(raw)
                updated = updated.copy(deathDate = raw, deathYear = parsed.year, deathMonth = parsed.month, deathDay = parsed.day)
            }
        }
        changes.optString("deathPlace").takeIf { it.isNotBlank() }?.let { updated = updated.copy(deathPlace = it) }
        changes.optString("burialDate").takeIf { it.isNotBlank() }?.let { updated = updated.copy(burialDate = it) }
        changes.optString("burialPlace").takeIf { it.isNotBlank() }?.let { updated = updated.copy(burialPlace = it) }
        val existingMediaHashes = HashSet<String>()
        val existingMediaUrls = HashSet<String>()
        db.rawQuery(
            "SELECT sha256_hash, source_url FROM media WHERE owner_id = ?",
            arrayOf(person.id),
        ).use { c ->
            while (c.moveToNext()) {
                c.getString(0)?.takeIf { it.isNotBlank() }?.let { existingMediaHashes.add(it) }
                c.getString(1)?.takeIf { it.isNotBlank() }?.let { existingMediaUrls.add(it.lowercase(Locale.ROOT)) }
            }
        }
        val mediaSourceType = if (proposal.sourceName.contains("(PC)")) {
            MediaSourceType.ROOTSMAGIC_SYNC
        } else {
            MediaSourceType.AI_ARCHIVE
        }
        var primaryPhotoAssigned = person.primaryPhotoLocalPath.isNotBlank() ||
            LockablePersonField.PRIMARY_PHOTO in person.lockedFields ||
            hasUserUploadPrimaryPhoto(person.id)

        fun persistDownloadedImage(
            localPath: String,
            title: String,
            imgSourceUrl: String,
            allowAutoPrimary: Boolean = true,
        ) {
            if (localPath.isBlank()) return
            val f = File(localPath)
            if (!f.isFile) return
            val sha = runCatching { GenealogyHashUtil.sha256Hex(f.readBytes()) }.getOrDefault("")
            if (sha.isNotBlank() && sha in existingMediaHashes) return
            if (imgSourceUrl.isNotBlank() && imgSourceUrl.lowercase(Locale.ROOT) in existingMediaUrls) return
            if (sha.isNotBlank()) existingMediaHashes.add(sha)
            if (imgSourceUrl.isNotBlank()) existingMediaUrls.add(imgSourceUrl.lowercase(Locale.ROOT))

            val fileName = extractFileName(localPath)
            val looksNonPortrait = imgSourceUrl.isNotBlank() &&
                GenealogyExternalArchives.isLikelyNonPortraitImageUrl(imgSourceUrl)
            val setPrimary = allowAutoPrimary && !primaryPhotoAssigned && updated.primaryPhotoLocalPath.isBlank() && !looksNonPortrait
            addMedia(
                GenealogyMedia(
                    ownerId = person.id,
                    filePath = "media/$fileName",
                    fileName = fileName,
                    title = title.ifBlank { "${proposal.sourceName}: ${proposal.headline}" },
                    note = proposal.reasoning,
                    isPrimary = setPrimary,
                    localCachedPath = localPath,
                    sourceUrl = imgSourceUrl.ifBlank { sourceUrl },
                    sha256Hash = sha,
                    sourceType = mediaSourceType,
                    createdAtMillis = System.currentTimeMillis(),
                ),
            )
            if (setPrimary) {
                primaryPhotoAssigned = true
                updated = updated.copy(primaryPhotoFileName = fileName, primaryPhotoLocalPath = localPath)
            }
        }

        if (proposal.capturedImagePath.isNotBlank()) {
            val allowPrimary = if (changes.has("primaryImageAllowAutoAvatar")) {
                changes.optBoolean("primaryImageAllowAutoAvatar", true)
            } else true
            persistDownloadedImage(
                localPath = proposal.capturedImagePath,
                title = changes.optString("mediaTitle").ifBlank { "${proposal.sourceName}: ${proposal.headline}" },
                imgSourceUrl = sourceUrl,
                allowAutoPrimary = allowPrimary,
            )
        }
        changes.optJSONArray("additionalImages")?.let { imgArr ->
            for (i in 0 until imgArr.length()) {
                val item = imgArr.optJSONObject(i) ?: continue
                val localPath = item.optString("localPath").trim()
                if (localPath.isBlank()) continue
                val imgTitle = item.optString("title").trim().ifBlank { "${proposal.sourceName}: Image ${i + 1}" }
                val imgSrc = item.optString("sourceUrl").trim().ifBlank { item.optString("url").trim() }
                val allowPrimary = item.optBoolean("allowAutoPrimary", false)
                persistDownloadedImage(
                    localPath = localPath,
                    title = imgTitle,
                    imgSourceUrl = imgSrc,
                    allowAutoPrimary = allowPrimary,
                )
            }
        }
        var appliedStructuredFacts = false
        if (updated != person) {
            updatePerson(
                person = updated,
                vitalAttribution = defaultSourceAttr,
                vitalSourceId = defaultSourceId,
                lockEditedFields = false,
            )
            appliedStructuredFacts = true
        }

        val marrDate = changes.optString("marriageDate").takeIf { it.isNotBlank() }
        val marrPlace = changes.optString("marriagePlace").takeIf { it.isNotBlank() }
        if (marrDate != null || marrPlace != null) {
            val existingFamId = db.rawQuery(
                "SELECT id FROM families WHERE husband_id = ? OR wife_id = ? ORDER BY COALESCE(marriage_year, 9999) ASC LIMIT 1",
                arrayOf(person.id, person.id),
            ).use { c -> if (c.moveToFirst()) c.getString(0) else null }

            if (existingFamId != null) {
                val values = ContentValues()
                if (marrDate != null) {
                    val parsed = parseGedcomDate(marrDate)
                    values.put("marriage_date", marrDate)
                    values.putNullableInt("marriage_year", parsed.year)
                    values.putNullableInt("marriage_month", parsed.month)
                    values.putNullableInt("marriage_day", parsed.day)
                }
                if (marrPlace != null) {
                    values.put("marriage_place", marrPlace)
                }
                if (defaultSourceAttr.isNotBlank()) values.put("marriage_attribution", defaultSourceAttr)
                if (defaultSourceId.isNotBlank()) values.put("marriage_source_id", defaultSourceId)
                db.update("families", values, "id = ?", arrayOf(existingFamId))
            } else {
                addEvent(
                    GenealogyEvent(
                        personId = person.id,
                        tag = "MARR",
                        label = "Marriage",
                        dateRaw = marrDate.orEmpty(),
                        year = parseGedcomDate(marrDate).year,
                        month = parseGedcomDate(marrDate).month,
                        day = parseGedcomDate(marrDate).day,
                        place = marrPlace.orEmpty(),
                        description = "",
                        attribution = defaultSourceAttr,
                        sourceId = defaultSourceId,
                    ),
                )
            }
            appliedStructuredFacts = true
        }

        fun mergeDescriptionText(existingDesc: String, incomingDesc: String): String {
            val cleanExisting = existingDesc.trim()
            val cleanIncoming = GenealogyGraph.cleanNoteText(incomingDesc)
            if (cleanIncoming.isBlank()) return cleanExisting
            if (cleanExisting.isBlank()) return cleanIncoming
            if (cleanIncoming.contains(cleanExisting, ignoreCase = true)) return cleanIncoming
            if (cleanExisting.contains(cleanIncoming, ignoreCase = true)) return cleanExisting
            return "$cleanExisting\n\n$cleanIncoming"
        }

        fun resolveTagForLabel(rawTag: String, label: String): String {
            rawTag.trim().uppercase(Locale.ROOT).takeIf { it.length == 4 }?.let { return it }
            return when (label.trim().lowercase(Locale.ROOT)) {
                "birth" -> "BIRT"
                "death" -> "DEAT"
                "burial" -> "BURI"
                "baptism" -> "BAPM"
                "christening" -> "CHR"
                "residence" -> "RESI"
                "census" -> "CENS"
                "occupation" -> "OCCU"
                "education" -> "EDUC"
                "immigration" -> "IMMI"
                "emigration" -> "EMIG"
                "naturalization" -> "NATU"
                "probate" -> "PROB"
                "will" -> "WILL"
                "retirement" -> "RETI"
                "marriage" -> "MARR"
                else -> "EVEN"
            }
        }

        // 3. Apply targeted updates to existing events (e.g. moving notes into an existing event)
        val eventUpdatesArr = changes.optJSONArray("eventUpdates")
        if (eventUpdatesArr != null && eventUpdatesArr.length() > 0) {
            for (i in 0 until eventUpdatesArr.length()) {
                val item = eventUpdatesArr.optJSONObject(i) ?: continue
                val eventId = item.optLong("eventId", -1L)
                if (eventId <= 0L) continue
                val existing = db.rawQuery(
                    "SELECT * FROM events WHERE id = ? AND person_id = ? LIMIT 1",
                    arrayOf(eventId.toString(), person.id),
                ).use { c -> if (c.moveToFirst()) c.toEvent() else null } ?: continue

                val newLabel = item.optString("label").trim().ifBlank { existing.label }
                val newTag = item.optString("tag").trim().uppercase(Locale.ROOT).takeIf { it.length == 4 } ?: existing.tag
                val newDate = item.optString("dateRaw").trim().ifBlank { existing.dateRaw }
                val parsed = parseGedcomDate(newDate)
                val newPlace = item.optString("place").trim().ifBlank { existing.place }
                val incomingDesc = item.optString("description")
                val newDesc = if (incomingDesc.isNotBlank()) mergeDescriptionText(existing.description, incomingDesc) else existing.description
                val itemAttr = item.optString("attribution").trim().ifBlank { defaultSourceAttr }.ifBlank { existing.attribution }
                val itemSrcId = if (itemAttr == defaultSourceAttr && defaultSourceId.isNotBlank()) defaultSourceId else existing.sourceId
                updateEvent(
                    existing.copy(
                        tag = newTag,
                        label = newLabel,
                        dateRaw = newDate,
                        year = parsed.year ?: existing.year,
                        month = parsed.month ?: existing.month,
                        day = parsed.day ?: existing.day,
                        place = newPlace,
                        description = newDesc,
                        attribution = itemAttr,
                        sourceId = itemSrcId,
                    ),
                )
                appliedStructuredFacts = true
            }
        }

        // 4. Add any new verified or note-extracted discrete life events (enriching existing matches when notes move in)
        val eventsArr = changes.optJSONArray("events")
        if (eventsArr != null && eventsArr.length() > 0) {
            val existingList = mutableListOf<GenealogyEvent>()
            db.rawQuery("SELECT * FROM events WHERE person_id = ?", arrayOf(person.id)).use { c ->
                while (c.moveToNext()) existingList.add(c.toEvent())
            }
            for (i in 0 until eventsArr.length()) {
                val ev = eventsArr.optJSONObject(i) ?: continue
                val label = ev.optString("label").trim().ifBlank { continue }
                val dateRaw = ev.optString("dateRaw").trim()
                val place = ev.optString("place").trim()
                val desc = GenealogyGraph.cleanNoteText(ev.optString("description"))
                val tag = resolveTagForLabel(ev.optString("tag"), label)
                val parsed = parseGedcomDate(dateRaw)
                val evAttr = ev.optString("attribution").trim().ifBlank { defaultSourceAttr }
                val evSrcId = if (evAttr == defaultSourceAttr && defaultSourceId.isNotBlank()) defaultSourceId else ""

                // Enrich existing vital event instead of creating a duplicate Birth/Death/Burial row
                val matchingVital = if (tag in setOf("BIRT", "DEAT", "BURI")) {
                    existingList.firstOrNull { it.tag == tag }
                } else null
                val matchingExact = matchingVital ?: existingList.firstOrNull { ex ->
                    ex.label.equals(label, ignoreCase = true) &&
                        ex.dateRaw.equals(dateRaw, ignoreCase = true) &&
                        ex.place.equals(place, ignoreCase = true)
                }

                if (matchingExact != null) {
                    val mergedDesc = mergeDescriptionText(matchingExact.description, desc)
                    val mergedDate = matchingExact.dateRaw.ifBlank { dateRaw }
                    val mergedPlace = matchingExact.place.ifBlank { place }
                    val mergedAttr = matchingExact.attribution.ifBlank { evAttr }
                    val mergedSrcId = matchingExact.sourceId.ifBlank { evSrcId }
                    if (mergedDesc != matchingExact.description || mergedDate != matchingExact.dateRaw ||
                        mergedPlace != matchingExact.place || mergedAttr != matchingExact.attribution
                    ) {
                        val mp = parseGedcomDate(mergedDate)
                        val enrichedEvent = matchingExact.copy(
                            dateRaw = mergedDate,
                            year = mp.year ?: matchingExact.year,
                            month = mp.month ?: matchingExact.month,
                            day = mp.day ?: matchingExact.day,
                            place = mergedPlace,
                            description = mergedDesc,
                            attribution = mergedAttr,
                            sourceId = mergedSrcId,
                        )
                        updateEvent(enrichedEvent)
                        val idx = existingList.indexOfFirst { it.id == matchingExact.id }
                        if (idx >= 0) existingList[idx] = enrichedEvent
                        appliedStructuredFacts = true
                    }
                } else {
                    val createdEv = GenealogyEvent(
                        personId = person.id,
                        tag = tag,
                        label = label,
                        dateRaw = dateRaw,
                        year = parsed.year,
                        month = parsed.month,
                        day = parsed.day,
                        place = place,
                        description = desc,
                        attribution = evAttr,
                        sourceId = evSrcId,
                    )
                    addEvent(createdEv)
                    existingList.add(createdEv)
                    appliedStructuredFacts = true
                }
            }
        }

        // 5. Update cleaned notes and safely remove notes that were fully moved into discrete events
        val cleanedNotesArr = changes.optJSONArray("cleanedNotes")
        var cleanedAnyNote = false
        val noteIdsToDelete = LinkedHashSet<Long>()
        if (cleanedNotesArr != null && cleanedNotesArr.length() > 0) {
            for (i in 0 until cleanedNotesArr.length()) {
                val item = cleanedNotesArr.optJSONObject(i) ?: continue
                val noteId = item.optLong("noteId", -1L)
                val shouldRemove = item.optBoolean("remove", false)
                val cleanedText = GenealogyGraph.cleanNoteText(item.optString("text"))
                if (noteId > 0L) {
                    if (shouldRemove || cleanedText.isBlank()) {
                        noteIdsToDelete.add(noteId)
                    } else {
                        db.update(
                            "notes",
                            ContentValues().apply { put("text", cleanedText) },
                            "id = ? AND owner_id = ?",
                            arrayOf(noteId.toString(), person.id),
                        )
                        cleanedAnyNote = true
                    }
                }
            }
        }

        val deletedNotesArr = changes.optJSONArray("deletedNoteIds")
        if (deletedNotesArr != null) {
            for (i in 0 until deletedNotesArr.length()) {
                val noteId = deletedNotesArr.optLong(i, -1L)
                if (noteId > 0L) noteIdsToDelete.add(noteId)
            }
        }

        // Safety guard: only delete notes when their facts were actually written into events or profile fields
        if (appliedStructuredFacts && noteIdsToDelete.isNotEmpty()) {
            noteIdsToDelete.forEach { noteId ->
                db.delete("notes", "id = ? AND owner_id = ?", arrayOf(noteId.toString(), person.id))
            }
            cleanedAnyNote = true
        }

        val cleanedNote = changes.optString("cleanedNote").takeIf { it.isNotBlank() }?.let(GenealogyGraph::cleanNoteText)
        if (cleanedNote != null && !cleanedAnyNote) {
            val firstNoteId = db.rawQuery("SELECT id FROM notes WHERE owner_id = ? ORDER BY id ASC LIMIT 1", arrayOf(person.id)).use { c ->
                if (c.moveToFirst()) c.getLong(0) else null
            }
            if (firstNoteId != null) {
                db.update(
                    "notes",
                    ContentValues().apply { put("text", cleanedNote) },
                    "id = ?",
                    arrayOf(firstNoteId.toString()),
                )
            } else {
                addNote(person.id, cleanedNote, attribution = defaultSourceAttr, sourceId = defaultSourceId)
            }
            cleanedAnyNote = true
        }

        val explicitNote = changes.optString("note").takeIf { it.isNotBlank() }
        if (explicitNote != null && !isCleanupProposal && !cleanedAnyNote) {
            addNote(person.id, GenealogyGraph.cleanNoteText(explicitNote), attribution = defaultSourceAttr, sourceId = defaultSourceId)
        }
        if (cleanedAnyNote || appliedStructuredFacts) refreshFtsRow(person.id)

        // 6. Create & wire a newly discovered relative if proposed
        val newRel = changes.optJSONObject("newRelative")
        if (newRel != null) {
            val given = newRel.optString("givenName").trim()
            val surname = newRel.optString("surname").trim()
            val fullName = listOf(given, surname).filter { it.isNotBlank() }.joinToString(" ")
            if (fullName.isNotBlank()) {
                val bRaw = newRel.optString("birthDate").trim()
                val bp = parseGedcomDate(bRaw)
                val dRaw = newRel.optString("deathDate").trim()
                val dp = parseGedcomDate(dRaw)
                val relSex = newRel.optString("sex").trim().uppercase(Locale.ROOT).takeIf { it in setOf("M", "F", "U") } ?: "U"
                val newPerson = GenealogyPerson(
                    id = "",
                    fullName = fullName,
                    givenName = given,
                    surname = surname,
                    aka = newRel.optString("aka").trim(),
                    sex = relSex,
                    birthDate = bRaw,
                    birthYear = bp.year,
                    birthMonth = bp.month,
                    birthDay = bp.day,
                    birthPlace = newRel.optString("birthPlace").trim(),
                    deathDate = dRaw,
                    deathYear = dp.year,
                    deathMonth = dp.month,
                    deathDay = dp.day,
                    deathPlace = newRel.optString("deathPlace").trim(),
                )
                val anchorId = newRel.optString("anchorPersonId").trim().ifBlank { person.id }
                val relKind = newRel.optString("relationship").trim().uppercase(Locale.ROOT)
                val created = when (relKind) {
                    "CHILD", "SON", "DAUGHTER" -> addChildToPerson(anchorId, null, newPerson, attribution = defaultSourceAttr, sourceId = defaultSourceId)
                    "SPOUSE", "HUSBAND", "WIFE" -> addSpouseToPerson(
                        anchorId,
                        newPerson,
                        marriageDate = newRel.optString("marriageDate").trim(),
                        marriagePlace = newRel.optString("marriagePlace").trim(),
                        attribution = defaultSourceAttr,
                        sourceId = defaultSourceId,
                    )
                    "FATHER" -> addParentToPerson(anchorId, newPerson.copy(sex = if (relSex == "U") "M" else relSex), isMother = false, attribution = defaultSourceAttr, sourceId = defaultSourceId)
                    "MOTHER" -> addParentToPerson(anchorId, newPerson.copy(sex = if (relSex == "U") "F" else relSex), isMother = true, attribution = defaultSourceAttr, sourceId = defaultSourceId)
                    "SIBLING", "BROTHER", "SISTER" -> addSiblingToPerson(anchorId, newPerson)
                    else -> insertPerson(newPerson, birthAttribution = defaultSourceAttr, birthSourceId = defaultSourceId)
                }
                allSavedSources.forEach { src ->
                    linkSourceToPerson(created.id, src.id, "Discovered via ${src.title}")
                }
                if (proposal.capturedImagePath.isNotBlank() && changes.optBoolean("imageForNewRelative", false)) {
                    val fn = extractFileName(proposal.capturedImagePath)
                    addMedia(
                        GenealogyMedia(
                            ownerId = created.id,
                            filePath = "media/$fn",
                            fileName = fn,
                            title = "${proposal.sourceName}: ${created.fullName}",
                            note = proposal.reasoning,
                            isPrimary = true,
                            localCachedPath = proposal.capturedImagePath,
                            sourceUrl = sourceUrl,
                        ),
                    )
                    updatePerson(created.copy(primaryPhotoFileName = fn, primaryPhotoLocalPath = proposal.capturedImagePath))
                }
            }
        }

        // 7. Apply verified family connection fixes (unlinking mislinked relatives or linking/adding verified ones)
        val connFixes = changes.optJSONArray("connectionFixes")
        if (connFixes != null && connFixes.length() > 0) {
            fun resolveRelatedPersonId(item: JSONObject, relationshipHint: String): String? {
                val directId = item.optString("relatedPersonId").trim()
                if (directId.isNotBlank() && getPerson(directId) != null) return directId
                val relName = item.optString("relatedPersonName").trim()
                if (relName.isBlank()) return null
                val detail = getPersonDetail(person.id) ?: return null
                val pool = when (relationshipHint) {
                    "PARENT" -> detail.parents
                    "SPOUSE" -> detail.spouseGroups.mapNotNull { it.spouse }
                    "CHILD" -> detail.spouseGroups.flatMap { it.children }
                    else -> detail.parents + detail.spouseGroups.mapNotNull { it.spouse } + detail.spouseGroups.flatMap { it.children }
                }
                return pool.firstOrNull { it.fullName.equals(relName, ignoreCase = true) }?.id
                    ?: pool.firstOrNull { it.fullName.contains(relName, ignoreCase = true) }?.id
            }

            // Run UNLINK operations before ADD/LINK operations so parent/spouse replacements are clean.
            val fixItems = (0 until connFixes.length()).mapNotNull { connFixes.optJSONObject(it) }
            val orderedFixes = fixItems.sortedBy { item ->
                if (item.optString("action").trim().uppercase(Locale.ROOT).startsWith("UNLINK")) 0 else 1
            }
            for (item in orderedFixes) {
                val action = item.optString("action").trim().uppercase(Locale.ROOT)
                when (action) {
                    "UNLINK_PARENT" -> {
                        val targetParentId = resolveRelatedPersonId(item, "PARENT")
                        if (!targetParentId.isNullOrBlank()) {
                            unlinkParentFromPerson(childId = person.id, parentId = targetParentId)
                        }
                    }
                    "UNLINK_SPOUSE" -> {
                        val targetSpouseId = resolveRelatedPersonId(item, "SPOUSE")
                        if (!targetSpouseId.isNullOrBlank()) {
                            unlinkSpouseFromPerson(personId = person.id, spouseId = targetSpouseId)
                        }
                    }
                    "UNLINK_CHILD" -> {
                        val targetChildId = resolveRelatedPersonId(item, "CHILD")
                        if (!targetChildId.isNullOrBlank()) {
                            unlinkParentFromPerson(childId = targetChildId, parentId = person.id)
                        }
                    }
                    "ADD_PARENT", "ADD_FATHER", "ADD_MOTHER", "LINK_PARENT",
                    "ADD_SPOUSE", "LINK_SPOUSE", "ADD_CHILD", "LINK_CHILD",
                    -> {
                        val relKind = item.optString("relationship").trim().uppercase(Locale.ROOT)
                        val isMother = action == "ADD_MOTHER" || relKind == "MOTHER" || item.optString("sex").trim().equals("F", ignoreCase = true)
                        val given = item.optString("givenName").trim()
                        val surname = item.optString("surname").trim()
                        val fallbackName = item.optString("relatedPersonName").trim()
                        val resolvedGiven = given.ifBlank { fallbackName.substringBeforeLast(' ', fallbackName).trim() }
                        val resolvedSurname = surname.ifBlank { if (' ' in fallbackName) fallbackName.substringAfterLast(' ').trim() else "" }
                        val fullName = listOf(resolvedGiven, resolvedSurname).filter { it.isNotBlank() }.joinToString(" ").ifBlank { fallbackName }
                        val bRaw = item.optString("birthDate").trim()
                        val bp = parseGedcomDate(bRaw)
                        val dRaw = item.optString("deathDate").trim()
                        val dp = parseGedcomDate(dRaw)
                        val directId = item.optString("relatedPersonId").trim().takeIf { it.isNotBlank() && it != person.id && getPerson(it) != null }
                        val existingMatch = directId?.let { getPerson(it) }
                            ?: if (fullName.isNotBlank()) findExistingPersonForLink(resolvedGiven, resolvedSurname, bp.year, excludeId = person.id) else null

                        val linkedPersonId: String? = if (existingMatch != null) {
                            when {
                                action.endsWith("PARENT") || action == "ADD_FATHER" || action == "ADD_MOTHER" -> {
                                    linkExistingParentToPerson(childId = person.id, parentId = existingMatch.id, isMother = isMother)
                                    existingMatch.id
                                }
                                action.endsWith("SPOUSE") -> {
                                    linkExistingSpouseToPerson(
                                        personId = person.id,
                                        spouseId = existingMatch.id,
                                        marriageDate = item.optString("marriageDate").trim(),
                                        marriagePlace = item.optString("marriagePlace").trim(),
                                        attribution = defaultSourceAttr,
                                        sourceId = defaultSourceId,
                                    )
                                    existingMatch.id
                                }
                                else -> {
                                    linkExistingChildToPerson(parentId = person.id, childId = existingMatch.id)
                                    existingMatch.id
                                }
                            }
                        } else if (fullName.isNotBlank()) {
                            val relSex = item.optString("sex").trim().uppercase(Locale.ROOT).takeIf { it in setOf("M", "F", "U") }
                                ?: when {
                                    action == "ADD_MOTHER" || relKind == "MOTHER" -> "F"
                                    action == "ADD_FATHER" || relKind == "FATHER" -> "M"
                                    else -> "U"
                                }
                            val newRelPerson = GenealogyPerson(
                                id = "",
                                fullName = fullName,
                                givenName = resolvedGiven,
                                surname = resolvedSurname,
                                sex = relSex,
                                birthDate = bRaw,
                                birthYear = bp.year,
                                birthMonth = bp.month,
                                birthDay = bp.day,
                                birthPlace = item.optString("birthPlace").trim(),
                                deathDate = dRaw,
                                deathYear = dp.year,
                                deathMonth = dp.month,
                                deathDay = dp.day,
                                deathPlace = item.optString("deathPlace").trim(),
                            )
                            val created = when {
                                action.endsWith("PARENT") || action == "ADD_FATHER" || action == "ADD_MOTHER" ->
                                    addParentToPerson(person.id, newRelPerson, isMother = isMother, attribution = defaultSourceAttr, sourceId = defaultSourceId)
                                action.endsWith("SPOUSE") ->
                                    addSpouseToPerson(
                                        person.id,
                                        newRelPerson,
                                        marriageDate = item.optString("marriageDate").trim(),
                                        marriagePlace = item.optString("marriagePlace").trim(),
                                        attribution = defaultSourceAttr,
                                        sourceId = defaultSourceId,
                                    )
                                else ->
                                    addChildToPerson(person.id, null, newRelPerson, attribution = defaultSourceAttr, sourceId = defaultSourceId)
                            }
                            created.id
                        } else {
                            null
                        }
                        if (!linkedPersonId.isNullOrBlank()) {
                            allSavedSources.forEach { src ->
                                linkSourceToPerson(linkedPersonId, src.id, "Connection verified via ${src.title}")
                            }
                        }
                    }
                }
            }
        }

        // 8. Apply targeted fixes to a conflicting parent/spouse/relative's record (e.g. clearing a father's copy-pasted birth date)
        val relatedFixes = changes.optJSONArray("relatedPersonFixes")
        if (relatedFixes != null && relatedFixes.length() > 0) {
            for (i in 0 until relatedFixes.length()) {
                val item = relatedFixes.optJSONObject(i) ?: continue
                val relId = item.optString("personId").trim()
                if (relId.isBlank() || relId == person.id) continue
                val relPerson = getPerson(relId) ?: continue
                val clearRelB = item.optBoolean("clearBirthDate", false)
                val clearRelD = item.optBoolean("clearDeathDate", false)
                val newRelB = item.optString("birthDate").trim().takeIf { it.isNotBlank() }
                val newRelBP = item.optString("birthPlace").trim().takeIf { it.isNotBlank() }
                val newRelD = item.optString("deathDate").trim().takeIf { it.isNotBlank() }
                val newRelDP = item.optString("deathPlace").trim().takeIf { it.isNotBlank() }
                val clearRelBP = item.optBoolean("clearBirthPlace", false)
                var updatedRel = relPerson
                if (clearRelB) {
                    updatedRel = updatedRel.copy(birthDate = "", birthYear = null, birthMonth = null, birthDay = null)
                } else if (newRelB != null) {
                    val bp = parseGedcomDate(newRelB)
                    updatedRel = updatedRel.copy(birthDate = newRelB, birthYear = bp.year, birthMonth = bp.month, birthDay = bp.day)
                }
                if (clearRelBP) {
                    updatedRel = updatedRel.copy(birthPlace = "")
                } else if (newRelBP != null) {
                    updatedRel = updatedRel.copy(birthPlace = newRelBP)
                }
                if (clearRelD) {
                    updatedRel = updatedRel.copy(deathDate = "", deathYear = null, deathMonth = null, deathDay = null)
                } else if (newRelD != null) {
                    val dp = parseGedcomDate(newRelD)
                    updatedRel = updatedRel.copy(deathDate = newRelD, deathYear = dp.year, deathMonth = dp.month, deathDay = dp.day)
                }
                if (newRelDP != null) {
                    updatedRel = updatedRel.copy(deathPlace = newRelDP)
                }
                if (updatedRel != relPerson) {
                    updatePerson(updatedRel, vitalAttribution = defaultSourceAttr, vitalSourceId = defaultSourceId)
                    allSavedSources.forEach { src ->
                        linkSourceToPerson(relPerson.id, src.id, item.optString("reason").ifBlank { proposal.headline })
                    }
                }
            }
        }
        markGenealogyDirty()
    }

    // --- In-App Editing & Merging ---

    fun updatePerson(
        person: GenealogyPerson,
        vitalAttribution: String = "",
        vitalSourceId: String = "",
        lockEditedFields: Boolean = true,
    ) {
        val previous = getPerson(person.id)
        val birthChanged = previous == null || previous.birthDate != person.birthDate || previous.birthPlace != person.birthPlace
        val deathChanged = previous == null || previous.deathDate != person.deathDate || previous.deathPlace != person.deathPlace
        val burialChanged = previous == null || previous.burialDate != person.burialDate || previous.burialPlace != person.burialPlace
        val combinedLocks = LinkedHashSet<String>().apply {
            if (previous != null) addAll(previous.lockedFields)
            addAll(person.lockedFields)
            if (lockEditedFields && previous != null) {
                addAll(GenealogyConflictGuard.detectEditedFields(previous, person))
            }
        }

        val values = ContentValues().apply {
            put("full_name", person.fullName)
            put("given_name", person.givenName)
            put("surname", person.surname)
            put("suffix", person.suffix)
            put("aka", person.aka)
            put("sex", person.sex)
            put("birth_date", person.birthDate)
            putNullableInt("birth_year", person.birthYear)
            putNullableInt("birth_month", person.birthMonth)
            putNullableInt("birth_day", person.birthDay)
            put("birth_place", person.birthPlace)
            put("death_date", person.deathDate)
            putNullableInt("death_year", person.deathYear)
            putNullableInt("death_month", person.deathMonth)
            putNullableInt("death_day", person.deathDay)
            put("death_place", person.deathPlace)
            put("burial_date", person.burialDate)
            put("burial_place", person.burialPlace)
            put("primary_photo_file", person.primaryPhotoFileName)
            put("primary_photo_local", person.primaryPhotoLocalPath)
            put("updated_at", System.currentTimeMillis())
            put("locked_fields", encodeLockedFields(combinedLocks))
        }
        db.update("people", values, "id = ?", arrayOf(person.id))
        syncPersonVitalEvent(
            personId = person.id,
            tag = "BIRT",
            label = "Birth",
            dateRaw = person.birthDate,
            year = person.birthYear,
            month = person.birthMonth,
            day = person.birthDay,
            place = person.birthPlace,
            attribution = if (birthChanged) vitalAttribution else "",
            sourceId = if (birthChanged) vitalSourceId else "",
        )
        syncPersonVitalEvent(
            personId = person.id,
            tag = "DEAT",
            label = "Death",
            dateRaw = person.deathDate,
            year = person.deathYear,
            month = person.deathMonth,
            day = person.deathDay,
            place = person.deathPlace,
            attribution = if (deathChanged) vitalAttribution else "",
            sourceId = if (deathChanged) vitalSourceId else "",
        )
        val burialParsed = parseGedcomDate(person.burialDate)
        syncPersonVitalEvent(
            personId = person.id,
            tag = "BURI",
            label = "Burial",
            dateRaw = person.burialDate,
            year = burialParsed.year,
            month = burialParsed.month,
            day = burialParsed.day,
            place = person.burialPlace,
            attribution = if (burialChanged) vitalAttribution else "",
            sourceId = if (burialChanged) vitalSourceId else "",
        )
        refreshFtsRow(person.id)
        markGenealogyDirty()
    }

    private fun syncPersonVitalEvent(
        personId: String,
        tag: String,
        label: String,
        dateRaw: String,
        year: Int?,
        month: Int?,
        day: Int?,
        place: String,
        attribution: String = "",
        sourceId: String = "",
    ) {
        val existing = db.rawQuery(
            "SELECT id, description FROM events WHERE person_id = ? AND tag = ? ORDER BY id ASC LIMIT 1",
            arrayOf(personId, tag),
        ).use { c -> if (c.moveToFirst()) c.getLong(0) to c.getString(1) else null }

        if (existing != null) {
            if (dateRaw.isBlank() && place.isBlank() && existing.second.isBlank()) {
                db.delete("events", "id = ?", arrayOf(existing.first.toString()))
            } else {
                db.update(
                    "events",
                    ContentValues().apply {
                        put("date_raw", dateRaw.trim())
                        putNullableInt("year", year)
                        putNullableInt("month", month)
                        putNullableInt("day", day)
                        put("place", place.trim())
                        if (attribution.isNotBlank()) put("attribution", attribution.trim())
                        if (sourceId.isNotBlank()) put("source_id", sourceId.trim())
                    },
                    "id = ?",
                    arrayOf(existing.first.toString()),
                )
            }
        } else if (dateRaw.isNotBlank() || place.isNotBlank()) {
            db.insert("events", null, ContentValues().apply {
                put("person_id", personId)
                putNull("family_id")
                put("tag", tag)
                put("label", label)
                put("date_raw", dateRaw.trim())
                putNullableInt("year", year)
                putNullableInt("month", month)
                putNullableInt("day", day)
                put("place", place.trim())
                put("description", "")
                put("attribution", attribution.trim())
                put("source_id", sourceId.trim())
            })
        }
    }

    fun addNote(ownerId: String, text: String, attribution: String = "", sourceId: String = "") {
        if (text.isBlank()) return
        db.insert("notes", null, ContentValues().apply {
            put("owner_id", ownerId)
            put("text", text.trim())
            put("attribution", attribution.trim())
            put("source_id", sourceId.trim())
        })
        refreshFtsRow(ownerId)
        markGenealogyDirty()
    }

    fun updateNote(noteId: Long, ownerId: String, text: String, attribution: String? = null, sourceId: String? = null) {
        if (text.isBlank()) return
        db.update(
            "notes",
            ContentValues().apply {
                put("text", text.trim())
                if (attribution != null) put("attribution", attribution.trim())
                if (sourceId != null) put("source_id", sourceId.trim())
            },
            "id = ?",
            arrayOf(noteId.toString()),
        )
        refreshFtsRow(ownerId)
        markGenealogyDirty()
    }

    fun deleteNote(noteId: Long, ownerId: String) {
        db.delete("notes", "id = ?", arrayOf(noteId.toString()))
        refreshFtsRow(ownerId)
        markGenealogyDirty()
    }

    fun addEvent(event: GenealogyEvent) {
        db.insert("events", null, ContentValues().apply {
            put("person_id", event.personId)
            put("family_id", event.familyId)
            put("tag", event.tag)
            put("label", event.label)
            put("date_raw", event.dateRaw)
            putNullableInt("year", event.year)
            putNullableInt("month", event.month)
            putNullableInt("day", event.day)
            put("place", event.place)
            put("description", event.description)
            put("attribution", event.attribution.trim())
            put("source_id", event.sourceId.trim())
        })
        val pid = event.personId
        if (pid != null && event.tag in setOf("BIRT", "DEAT", "BURI")) {
            syncVitalEventToPersonColumns(pid, event, overwriteExisting = false)
        }
        markGenealogyDirty()
    }

    fun updateEvent(event: GenealogyEvent) {
        val values = ContentValues().apply {
            put("tag", event.tag)
            put("label", event.label)
            put("date_raw", event.dateRaw.trim())
            putNullableInt("year", event.year)
            putNullableInt("month", event.month)
            putNullableInt("day", event.day)
            put("place", event.place.trim())
            put("description", event.description.trim())
            put("attribution", event.attribution.trim())
            put("source_id", event.sourceId.trim())
        }
        if (event.id > 0L) {
            db.update("events", values, "id = ?", arrayOf(event.id.toString()))
        } else if (event.personId != null) {
            values.put("person_id", event.personId)
            values.put("family_id", event.familyId)
            db.insert("events", null, values)
        }
        val pid = event.personId
        if (pid != null && event.tag in setOf("BIRT", "DEAT", "BURI")) {
            syncVitalEventToPersonColumns(pid, event, overwriteExisting = true)
        }
        markGenealogyDirty()
    }

    private fun syncVitalEventToPersonColumns(personId: String, event: GenealogyEvent, overwriteExisting: Boolean) {
        val person = getPerson(personId) ?: return
        val values = ContentValues().apply { put("updated_at", System.currentTimeMillis()) }
        var changed = false
        when (event.tag) {
            "BIRT" -> {
                if (overwriteExisting || (person.birthDate.isBlank() && event.dateRaw.isNotBlank())) {
                    values.put("birth_date", event.dateRaw.trim())
                    values.putNullableInt("birth_year", event.year)
                    values.putNullableInt("birth_month", event.month)
                    values.putNullableInt("birth_day", event.day)
                    changed = true
                }
                if (overwriteExisting || (person.birthPlace.isBlank() && event.place.isNotBlank())) {
                    values.put("birth_place", event.place.trim())
                    changed = true
                }
            }
            "DEAT" -> {
                if (overwriteExisting || (person.deathDate.isBlank() && event.dateRaw.isNotBlank())) {
                    values.put("death_date", event.dateRaw.trim())
                    values.putNullableInt("death_year", event.year)
                    values.putNullableInt("death_month", event.month)
                    values.putNullableInt("death_day", event.day)
                    changed = true
                }
                if (overwriteExisting || (person.deathPlace.isBlank() && event.place.isNotBlank())) {
                    values.put("death_place", event.place.trim())
                    changed = true
                }
            }
            "BURI" -> {
                if (overwriteExisting || (person.burialDate.isBlank() && event.dateRaw.isNotBlank())) {
                    values.put("burial_date", event.dateRaw.trim())
                    changed = true
                }
                if (overwriteExisting || (person.burialPlace.isBlank() && event.place.isNotBlank())) {
                    values.put("burial_place", event.place.trim())
                    changed = true
                }
            }
        }
        if (changed) {
            db.update("people", values, "id = ?", arrayOf(personId))
            refreshFtsRow(personId)
        }
    }

    fun deleteEvent(eventId: Long) {
        if (eventId <= 0L) return
        db.delete("events", "id = ?", arrayOf(eventId.toString()))
        markGenealogyDirty()
    }

    /**
     * Suggests standardized locations already recorded in the user's tree (towns, counties, churches, cemeteries),
     * ranked by prefix match and usage frequency.
     */
    fun suggestPlaces(query: String, limit: Int = 10): List<String> {
        val clean = query.trim()
        val out = mutableListOf<String>()
        if (clean.isEmpty()) {
            val sql = """
                SELECT place, COUNT(*) AS cnt FROM (
                    SELECT birth_place AS place FROM people WHERE birth_place != ''
                    UNION ALL SELECT death_place FROM people WHERE death_place != ''
                    UNION ALL SELECT burial_place FROM people WHERE burial_place != ''
                    UNION ALL SELECT marriage_place FROM families WHERE marriage_place != ''
                    UNION ALL SELECT place FROM events WHERE place != ''
                )
                GROUP BY place
                ORDER BY cnt DESC
                LIMIT ?
            """.trimIndent()
            db.rawQuery(sql, arrayOf(limit.toString())).use { c ->
                while (c.moveToNext()) out.add(c.getString(0))
            }
            return out
        }
        val likeContains = "%$clean%"
        val likePrefix = "$clean%"
        val sql = """
            SELECT place, COUNT(*) AS cnt FROM (
                SELECT birth_place AS place FROM people WHERE birth_place LIKE ?
                UNION ALL SELECT death_place FROM people WHERE death_place LIKE ?
                UNION ALL SELECT burial_place FROM people WHERE burial_place LIKE ?
                UNION ALL SELECT marriage_place FROM families WHERE marriage_place LIKE ?
                UNION ALL SELECT place FROM events WHERE place LIKE ?
            )
            GROUP BY place
            ORDER BY CASE WHEN place LIKE ? THEN 0 ELSE 1 END ASC, cnt DESC, LENGTH(place) ASC
            LIMIT ?
        """.trimIndent()
        db.rawQuery(
            sql,
            arrayOf(likeContains, likeContains, likeContains, likeContains, likeContains, likePrefix, limit.toString()),
        ).use { c ->
            while (c.moveToNext()) out.add(c.getString(0))
        }
        return out
    }

    fun getFamilySpouseIds(familyId: String): List<String> =
        db.rawQuery("SELECT husband_id, wife_id FROM families WHERE id = ? LIMIT 1", arrayOf(familyId)).use { c ->
            if (!c.moveToFirst()) emptyList()
            else listOfNotNull(
                if (c.isNull(0)) null else c.getString(0)?.takeIf { it.isNotBlank() },
                if (c.isNull(1)) null else c.getString(1)?.takeIf { it.isNotBlank() },
            )
        }

    fun updateFamilyMarriage(
        familyId: String,
        marriageDate: String,
        marriagePlace: String,
        attribution: String = "",
        sourceId: String = "",
    ) {
        val parsed = parseGedcomDate(marriageDate)
        db.update(
            "families",
            ContentValues().apply {
                put("marriage_date", marriageDate.trim())
                putNullableInt("marriage_year", parsed.year)
                putNullableInt("marriage_month", parsed.month)
                putNullableInt("marriage_day", parsed.day)
                put("marriage_place", marriagePlace.trim())
                if (attribution.isNotBlank()) put("marriage_attribution", attribution.trim())
                if (sourceId.isNotBlank()) put("marriage_source_id", sourceId.trim())
            },
            "id = ?",
            arrayOf(familyId),
        )
        markGenealogyDirty()
    }

    fun insertPerson(
        person: GenealogyPerson,
        birthAttribution: String = "",
        birthSourceId: String = "",
    ): GenealogyPerson {
        val id = person.id.ifBlank { newId("I") }
        val saved = person.copy(id = id)
        db.insertWithOnConflict(
            "people",
            null,
            ContentValues().apply {
                put("id", saved.id)
                put("full_name", saved.fullName)
                put("given_name", saved.givenName)
                put("surname", saved.surname)
                put("suffix", saved.suffix)
                put("aka", saved.aka)
                put("sex", saved.sex)
                put("birth_date", saved.birthDate)
                putNullableInt("birth_year", saved.birthYear)
                putNullableInt("birth_month", saved.birthMonth)
                putNullableInt("birth_day", saved.birthDay)
                put("birth_place", saved.birthPlace)
                put("death_date", saved.deathDate)
                putNullableInt("death_year", saved.deathYear)
                putNullableInt("death_month", saved.deathMonth)
                putNullableInt("death_day", saved.deathDay)
                put("death_place", saved.deathPlace)
                put("burial_date", saved.burialDate)
                put("burial_place", saved.burialPlace)
                put("primary_photo_file", saved.primaryPhotoFileName)
                put("primary_photo_local", saved.primaryPhotoLocalPath)
                put("updated_at", System.currentTimeMillis())
                put("locked_fields", encodeLockedFields(saved.lockedFields))
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        if (saved.birthDate.isNotBlank() || saved.birthPlace.isNotBlank()) {
            db.insert("events", null, ContentValues().apply {
                put("person_id", saved.id)
                putNull("family_id")
                put("tag", "BIRT")
                put("label", "Birth")
                put("date_raw", saved.birthDate)
                putNullableInt("year", saved.birthYear)
                putNullableInt("month", saved.birthMonth)
                putNullableInt("day", saved.birthDay)
                put("place", saved.birthPlace)
                put("description", "")
                put("attribution", birthAttribution.trim())
                put("source_id", birthSourceId.trim())
            })
        }
        refreshFtsRow(saved.id)
        markGenealogyDirty()
        return saved
    }

    fun addChildToPerson(
        parentId: String,
        familyId: String?,
        child: GenealogyPerson,
        attribution: String = "",
        sourceId: String = "",
    ): GenealogyPerson {
        val savedChild = insertPerson(child, birthAttribution = attribution, birthSourceId = sourceId)
        val parent = getPerson(parentId)
        val targetFamilyId = familyId?.takeIf { it.isNotBlank() }
            ?: db.rawQuery(
                "SELECT id FROM families WHERE husband_id = ? OR wife_id = ? LIMIT 1",
                arrayOf(parentId, parentId),
            ).use { c -> if (c.moveToFirst()) c.getString(0) else null }
            ?: newId("F").also { newFamId ->
                db.insert("families", null, ContentValues().apply {
                    put("id", newFamId)
                    if (parent?.sex == "F") {
                        putNull("husband_id")
                        put("wife_id", parentId)
                    } else {
                        put("husband_id", parentId)
                        putNull("wife_id")
                    }
                    put("marriage_date", "")
                    put("marriage_place", "")
                    put("divorced", 0)
                    put("divorce_date", "")
                })
            }
        val nextPos = db.rawQuery(
            "SELECT COALESCE(MAX(position), -1) + 1 FROM family_children WHERE family_id = ?",
            arrayOf(targetFamilyId),
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        db.insertWithOnConflict(
            "family_children",
            null,
            ContentValues().apply {
                put("family_id", targetFamilyId)
                put("child_id", savedChild.id)
                put("position", nextPos)
            },
            SQLiteDatabase.CONFLICT_IGNORE,
        )
        markGenealogyDirty()
        return savedChild
    }

    fun addSpouseToPerson(
        personId: String,
        spouse: GenealogyPerson,
        marriageDate: String = "",
        marriagePlace: String = "",
        attribution: String = "",
        sourceId: String = "",
    ): GenealogyPerson {
        val savedSpouse = insertPerson(spouse, birthAttribution = attribution, birthSourceId = sourceId)
        val person = getPerson(personId)
        val famId = newId("F")
        val parsed = parseGedcomDate(marriageDate)
        val personIsWife = person?.sex == "F" && savedSpouse.sex != "F"
        db.insert("families", null, ContentValues().apply {
            put("id", famId)
            put("husband_id", if (personIsWife) savedSpouse.id else personId)
            put("wife_id", if (personIsWife) personId else savedSpouse.id)
            put("marriage_date", marriageDate.trim())
            putNullableInt("marriage_year", parsed.year)
            putNullableInt("marriage_month", parsed.month)
            putNullableInt("marriage_day", parsed.day)
            put("marriage_place", marriagePlace.trim())
            put("divorced", 0)
            put("divorce_date", "")
            put("marriage_attribution", if (marriageDate.isNotBlank() || marriagePlace.isNotBlank()) attribution.trim() else "")
            put("marriage_source_id", if (marriageDate.isNotBlank() || marriagePlace.isNotBlank()) sourceId.trim() else "")
        })
        markGenealogyDirty()
        return savedSpouse
    }

    fun addParentToPerson(
        childId: String,
        parent: GenealogyPerson,
        isMother: Boolean,
        attribution: String = "",
        sourceId: String = "",
    ): GenealogyPerson {
        val savedParent = insertPerson(parent, birthAttribution = attribution, birthSourceId = sourceId)
        val existingFam = db.rawQuery(
            """
            SELECT f.id, f.husband_id, f.wife_id FROM families f
            INNER JOIN family_children fc ON f.id = fc.family_id
            WHERE fc.child_id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(childId),
        ).use { c ->
            if (c.moveToFirst()) Triple(c.getString(0), c.getString(1), c.getString(2)) else null
        }

        if (existingFam != null && ((isMother && existingFam.third.isNullOrBlank()) || (!isMother && existingFam.second.isNullOrBlank()))) {
            val col = if (isMother) "wife_id" else "husband_id"
            db.update("families", ContentValues().apply { put(col, savedParent.id) }, "id = ?", arrayOf(existingFam.first))
        } else {
            val famId = newId("F")
            db.insert("families", null, ContentValues().apply {
                put("id", famId)
                if (isMother) {
                    putNull("husband_id")
                    put("wife_id", savedParent.id)
                } else {
                    put("husband_id", savedParent.id)
                    putNull("wife_id")
                }
                put("marriage_date", "")
                put("marriage_place", "")
                put("divorced", 0)
                put("divorce_date", "")
            })
            db.insertWithOnConflict(
                "family_children",
                null,
                ContentValues().apply {
                    put("family_id", famId)
                    put("child_id", childId)
                    put("position", 0)
                },
                SQLiteDatabase.CONFLICT_IGNORE,
            )
        }
        markGenealogyDirty()
        return savedParent
    }

    /**
     * Disconnects a parent from a child without deleting either profile.
     * If the child belonged to a two-parent family, preserves the link to the other parent in a separate
     * single-parent family so the parents' own marriage is untouched.
     */
    fun unlinkParentFromPerson(childId: String, parentId: String): Boolean {
        if (childId.isBlank() || parentId.isBlank()) return false
        val matchingFamilies = mutableListOf<Triple<String, String?, String?>>()
        db.rawQuery(
            """
            SELECT f.id, f.husband_id, f.wife_id FROM families f
            INNER JOIN family_children fc ON f.id = fc.family_id
            WHERE fc.child_id = ? AND (f.husband_id = ? OR f.wife_id = ?)
            """.trimIndent(),
            arrayOf(childId, parentId, parentId),
        ).use { c ->
            while (c.moveToNext()) {
                matchingFamilies.add(Triple(c.getString(0), c.getString(1), c.getString(2)))
            }
        }
        if (matchingFamilies.isEmpty()) return false
        for ((famId, husbandId, wifeId) in matchingFamilies) {
            db.delete("family_children", "family_id = ? AND child_id = ?", arrayOf(famId, childId))
            val otherParentId = when (parentId) {
                husbandId -> wifeId?.takeIf { it.isNotBlank() && it != parentId }
                wifeId -> husbandId?.takeIf { it.isNotBlank() && it != parentId }
                else -> null
            }
            if (otherParentId != null) {
                val otherIsMother = otherParentId == wifeId
                linkExistingParentToPerson(childId = childId, parentId = otherParentId, isMother = otherIsMother)
            }
        }
        markGenealogyDirty()
        return true
    }

    /**
     * Disconnects a spouse link without deleting either profile or orphaning any children.
     */
    fun unlinkSpouseFromPerson(personId: String, spouseId: String): Boolean {
        if (personId.isBlank() || spouseId.isBlank() || personId == spouseId) return false
        val matchingFamilies = mutableListOf<Triple<String, String?, String?>>()
        db.rawQuery(
            """
            SELECT id, husband_id, wife_id FROM families
            WHERE (husband_id = ? AND wife_id = ?) OR (husband_id = ? AND wife_id = ?)
            """.trimIndent(),
            arrayOf(personId, spouseId, spouseId, personId),
        ).use { c ->
            while (c.moveToNext()) {
                matchingFamilies.add(Triple(c.getString(0), c.getString(1), c.getString(2)))
            }
        }
        if (matchingFamilies.isEmpty()) return false
        for ((famId, husbandId, wifeId) in matchingFamilies) {
            val childCount = db.rawQuery(
                "SELECT COUNT(*) FROM family_children WHERE family_id = ?",
                arrayOf(famId),
            ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
            if (childCount == 0) {
                db.delete("events", "family_id = ?", arrayOf(famId))
                db.delete("families", "id = ?", arrayOf(famId))
            } else {
                val clearCol = if (husbandId == spouseId) "husband_id" else if (wifeId == spouseId) "wife_id" else null
                if (clearCol != null) {
                    db.update(
                        "families",
                        ContentValues().apply {
                            putNull(clearCol)
                            put("marriage_date", "")
                            putNull("marriage_year")
                            putNull("marriage_month")
                            putNull("marriage_day")
                            put("marriage_place", "")
                            put("marriage_attribution", "")
                            put("marriage_source_id", "")
                        },
                        "id = ?",
                        arrayOf(famId),
                    )
                }
            }
        }
        markGenealogyDirty()
        return true
    }

    fun linkExistingParentToPerson(childId: String, parentId: String, isMother: Boolean): Boolean {
        if (childId.isBlank() || parentId.isBlank() || childId == parentId) return false
        if (getPerson(childId) == null || getPerson(parentId) == null) return false
        val alreadyLinked = db.rawQuery(
            """
            SELECT 1 FROM families f
            INNER JOIN family_children fc ON f.id = fc.family_id
            WHERE fc.child_id = ? AND (f.husband_id = ? OR f.wife_id = ?)
            LIMIT 1
            """.trimIndent(),
            arrayOf(childId, parentId, parentId),
        ).use { it.moveToFirst() }
        if (alreadyLinked) return true

        val existingFam = db.rawQuery(
            """
            SELECT f.id, f.husband_id, f.wife_id FROM families f
            INNER JOIN family_children fc ON f.id = fc.family_id
            WHERE fc.child_id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(childId),
        ).use { c -> if (c.moveToFirst()) Triple(c.getString(0), c.getString(1), c.getString(2)) else null }

        if (existingFam != null && ((isMother && existingFam.third.isNullOrBlank()) || (!isMother && existingFam.second.isNullOrBlank()))) {
            val col = if (isMother) "wife_id" else "husband_id"
            db.update("families", ContentValues().apply { put(col, parentId) }, "id = ?", arrayOf(existingFam.first))
        } else {
            val famId = newId("F")
            db.insert("families", null, ContentValues().apply {
                put("id", famId)
                if (isMother) {
                    putNull("husband_id")
                    put("wife_id", parentId)
                } else {
                    put("husband_id", parentId)
                    putNull("wife_id")
                }
                put("marriage_date", "")
                put("marriage_place", "")
                put("divorced", 0)
                put("divorce_date", "")
            })
            db.insertWithOnConflict(
                "family_children",
                null,
                ContentValues().apply {
                    put("family_id", famId)
                    put("child_id", childId)
                    put("position", 0)
                },
                SQLiteDatabase.CONFLICT_IGNORE,
            )
        }
        markGenealogyDirty()
        return true
    }

    fun linkExistingSpouseToPerson(
        personId: String,
        spouseId: String,
        marriageDate: String = "",
        marriagePlace: String = "",
        attribution: String = "",
        sourceId: String = "",
    ): Boolean {
        if (personId.isBlank() || spouseId.isBlank() || personId == spouseId) return false
        val person = getPerson(personId) ?: return false
        val spouse = getPerson(spouseId) ?: return false
        val alreadyLinked = db.rawQuery(
            "SELECT id FROM families WHERE (husband_id = ? AND wife_id = ?) OR (husband_id = ? AND wife_id = ?) LIMIT 1",
            arrayOf(personId, spouseId, spouseId, personId),
        ).use { it.moveToFirst() }
        if (alreadyLinked) return true

        val famId = newId("F")
        val parsed = parseGedcomDate(marriageDate)
        val personIsWife = person.sex == "F" && spouse.sex != "F"
        db.insert("families", null, ContentValues().apply {
            put("id", famId)
            put("husband_id", if (personIsWife) spouseId else personId)
            put("wife_id", if (personIsWife) personId else spouseId)
            put("marriage_date", marriageDate.trim())
            putNullableInt("marriage_year", parsed.year)
            putNullableInt("marriage_month", parsed.month)
            putNullableInt("marriage_day", parsed.day)
            put("marriage_place", marriagePlace.trim())
            put("divorced", 0)
            put("divorce_date", "")
            put("marriage_attribution", if (marriageDate.isNotBlank() || marriagePlace.isNotBlank()) attribution.trim() else "")
            put("marriage_source_id", if (marriageDate.isNotBlank() || marriagePlace.isNotBlank()) sourceId.trim() else "")
        })
        markGenealogyDirty()
        return true
    }

    fun linkExistingChildToPerson(parentId: String, childId: String): Boolean {
        val parent = getPerson(parentId) ?: return false
        return linkExistingParentToPerson(childId = childId, parentId = parentId, isMother = parent.sex == "F")
    }

    private fun findExistingPersonForLink(
        givenName: String,
        surname: String,
        birthYear: Int?,
        excludeId: String,
    ): GenealogyPerson? {
        if (surname.isBlank() || givenName.isBlank()) return null
        val fullName = "$givenName $surname".trim()
        val matches = mutableListOf<GenealogyPerson>()
        db.rawQuery(
            "SELECT * FROM people WHERE surname = ? COLLATE NOCASE AND id != ? LIMIT 40",
            arrayOf(surname, excludeId),
        ).use { c ->
            while (c.moveToNext()) {
                val p = c.toPerson()
                if (p.fullName.equals(fullName, ignoreCase = true) ||
                    p.givenName.equals(givenName, ignoreCase = true)
                ) {
                    matches.add(p)
                }
            }
        }
        if (matches.isEmpty()) return null
        if (birthYear != null) {
            matches.firstOrNull { it.birthYear != null && kotlin.math.abs(it.birthYear - birthYear) <= 2 }?.let { return it }
            return null
        }
        return if (matches.size == 1) matches.first() else null
    }

    private fun hasUserUploadPrimaryPhoto(ownerId: String): Boolean =
        db.rawQuery(
            "SELECT 1 FROM media WHERE owner_id = ? AND is_primary = 1 AND source_type = ? LIMIT 1",
            arrayOf(ownerId, MediaSourceType.USER_UPLOAD),
        ).use { it.moveToFirst() }

    fun addMedia(media: GenealogyMedia): Boolean {
        val resolvedSha = media.sha256Hash.trim().lowercase(Locale.ROOT).ifBlank {
            media.localCachedPath.takeIf { it.isNotBlank() }?.let { path ->
                runCatching {
                    val f = File(path)
                    if (f.isFile) GenealogyHashUtil.sha256Hex(f.readBytes()) else ""
                }.getOrDefault("")
            }.orEmpty()
        }
        if (resolvedSha.isNotBlank()) {
            val alreadyExists = db.rawQuery(
                "SELECT 1 FROM media WHERE owner_id = ? AND sha256_hash = ? LIMIT 1",
                arrayOf(media.ownerId, resolvedSha),
            ).use { it.moveToFirst() }
            if (alreadyExists) return false
        }
        val effectivePrimary = if (media.isPrimary && media.sourceType != MediaSourceType.USER_UPLOAD && hasUserUploadPrimaryPhoto(media.ownerId)) {
            false
        } else {
            media.isPrimary
        }
        db.insert("media", null, ContentValues().apply {
            put("owner_id", media.ownerId)
            put("file_path", media.filePath)
            put("file_name", media.fileName)
            put("title", media.title)
            put("note", media.note)
            put("is_primary", if (effectivePrimary) 1 else 0)
            put("local_cached_path", media.localCachedPath)
            put("source_url", media.sourceUrl)
            put("sha256_hash", resolvedSha)
            put("source_type", media.sourceType.ifBlank { MediaSourceType.GEDCOM_IMPORT })
            put("created_at", if (media.createdAtMillis > 0L) media.createdAtMillis else System.currentTimeMillis())
        })
        markGenealogyDirty()
        return true
    }

    /** Sets the chosen media item as the person's primary profile avatar and locks PRIMARY_PHOTO against AI overwrites. */
    fun setPrimaryMedia(personId: String, mediaId: Long) {
        val target = db.rawQuery(
            "SELECT file_name, local_cached_path FROM media WHERE id = ? AND owner_id = ? LIMIT 1",
            arrayOf(mediaId.toString(), personId),
        ).use { c ->
            if (c.moveToFirst()) c.getString(0).orEmpty() to c.getString(1).orEmpty() else null
        } ?: return
        db.beginTransaction()
        try {
            db.update("media", ContentValues().apply { put("is_primary", 0) }, "owner_id = ?", arrayOf(personId))
            db.update(
                "media",
                ContentValues().apply {
                    put("is_primary", 1)
                    put("source_type", MediaSourceType.USER_UPLOAD)
                },
                "id = ? AND owner_id = ?",
                arrayOf(mediaId.toString(), personId),
            )
            val person = getPerson(personId)
            val updatedLocks = (person?.lockedFields.orEmpty()) + LockablePersonField.PRIMARY_PHOTO
            db.update(
                "people",
                ContentValues().apply {
                    put("primary_photo_file", target.first)
                    put("primary_photo_local", target.second)
                    put("locked_fields", encodeLockedFields(updatedLocks))
                    put("updated_at", System.currentTimeMillis())
                },
                "id = ?",
                arrayOf(personId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        markGenealogyDirty()
    }

    /** Clears the person's profile avatar (reverting to initials) without deleting the archived photo(s). */
    fun clearPrimaryPhoto(personId: String) {
        db.beginTransaction()
        try {
            db.update("media", ContentValues().apply { put("is_primary", 0) }, "owner_id = ?", arrayOf(personId))
            val person = getPerson(personId)
            val updatedLocks = (person?.lockedFields.orEmpty()) + LockablePersonField.PRIMARY_PHOTO
            db.update(
                "people",
                ContentValues().apply {
                    put("primary_photo_file", "")
                    put("primary_photo_local", "")
                    put("locked_fields", encodeLockedFields(updatedLocks))
                    put("updated_at", System.currentTimeMillis())
                },
                "id = ?",
                arrayOf(personId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        markGenealogyDirty()
    }

    /** Deletes a linked photo/media item and promotes the next remaining photo or clears the avatar if it was primary. */
    fun deleteMedia(personId: String, mediaId: Long) {
        val target = db.rawQuery(
            "SELECT is_primary, local_cached_path FROM media WHERE id = ? AND owner_id = ? LIMIT 1",
            arrayOf(mediaId.toString(), personId),
        ).use { c ->
            if (c.moveToFirst()) (c.getInt(0) == 1) to c.getString(1).orEmpty() else null
        } ?: return

        db.beginTransaction()
        try {
            db.delete("media", "id = ? AND owner_id = ?", arrayOf(mediaId.toString(), personId))
            if (target.first) {
                val nextPrimary = db.rawQuery(
                    "SELECT id, file_name, local_cached_path FROM media WHERE owner_id = ? ORDER BY id ASC LIMIT 1",
                    arrayOf(personId),
                ).use { c ->
                    if (c.moveToFirst()) Triple(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty()) else null
                }
                if (nextPrimary != null) {
                    db.update("media", ContentValues().apply { put("is_primary", 1) }, "id = ?", arrayOf(nextPrimary.first.toString()))
                    db.update(
                        "people",
                        ContentValues().apply {
                            put("primary_photo_file", nextPrimary.second)
                            put("primary_photo_local", nextPrimary.third)
                            put("updated_at", System.currentTimeMillis())
                        },
                        "id = ?",
                        arrayOf(personId),
                    )
                } else {
                    db.update(
                        "people",
                        ContentValues().apply {
                            put("primary_photo_file", "")
                            put("primary_photo_local", "")
                            put("updated_at", System.currentTimeMillis())
                        },
                        "id = ?",
                        arrayOf(personId),
                    )
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        // Delete orphaned local cached file inside capturedMediaDir when no other record references it
        val localPath = target.second
        if (localPath.isNotBlank()) {
            val f = File(localPath)
            if (f.isFile && f.parentFile?.absolutePath == capturedMediaDir.absolutePath) {
                val stillUsed = db.rawQuery(
                    "SELECT 1 FROM media WHERE local_cached_path = ? LIMIT 1",
                    arrayOf(localPath),
                ).use { it.moveToFirst() }
                if (!stillUsed) runCatching { f.delete() }
            }
        }
        markGenealogyDirty()
    }

    fun mergePeople(keepId: String, mergeId: String): Boolean {
        if (keepId == mergeId) return false
        val keep = getPerson(keepId) ?: return false
        val merge = getPerson(mergeId) ?: return false
        db.beginTransactionNonExclusive()
        try {
            val combined = keep.copy(
                aka = keep.aka.ifBlank { merge.aka },
                birthDate = keep.birthDate.ifBlank { merge.birthDate },
                birthYear = keep.birthYear ?: merge.birthYear,
                birthMonth = keep.birthMonth ?: merge.birthMonth,
                birthDay = keep.birthDay ?: merge.birthDay,
                birthPlace = keep.birthPlace.ifBlank { merge.birthPlace },
                deathDate = keep.deathDate.ifBlank { merge.deathDate },
                deathYear = keep.deathYear ?: merge.deathYear,
                deathMonth = keep.deathMonth ?: merge.deathMonth,
                deathDay = keep.deathDay ?: merge.deathDay,
                deathPlace = keep.deathPlace.ifBlank { merge.deathPlace },
                burialDate = keep.burialDate.ifBlank { merge.burialDate },
                burialPlace = keep.burialPlace.ifBlank { merge.burialPlace },
                primaryPhotoFileName = keep.primaryPhotoFileName.ifBlank { merge.primaryPhotoFileName },
                primaryPhotoLocalPath = keep.primaryPhotoLocalPath.ifBlank { merge.primaryPhotoLocalPath },
                lockedFields = keep.lockedFields + merge.lockedFields,
            )
            updatePerson(combined, lockEditedFields = false)
            db.execSQL("UPDATE events SET person_id = ? WHERE person_id = ?", arrayOf(keepId, mergeId))
            db.execSQL("UPDATE notes SET owner_id = ? WHERE owner_id = ?", arrayOf(keepId, mergeId))
            db.execSQL("UPDATE media SET owner_id = ? WHERE owner_id = ?", arrayOf(keepId, mergeId))
            db.execSQL("UPDATE OR IGNORE external_links SET entity_id = ? WHERE entity_type = 'person' AND entity_id = ?", arrayOf(keepId, mergeId))
            db.execSQL("DELETE FROM external_links WHERE entity_type = 'person' AND entity_id = ?", arrayOf(mergeId))
            db.execSQL("INSERT OR IGNORE INTO person_sources (person_id, source_id, detail) SELECT ?, source_id, detail FROM person_sources WHERE person_id = ?", arrayOf(keepId, mergeId))
            db.execSQL("DELETE FROM person_sources WHERE person_id = ?", arrayOf(mergeId))
            db.execSQL("UPDATE families SET husband_id = ? WHERE husband_id = ?", arrayOf(keepId, mergeId))
            db.execSQL("UPDATE families SET wife_id = ? WHERE wife_id = ?", arrayOf(keepId, mergeId))
            db.execSQL("INSERT OR IGNORE INTO family_children (family_id, child_id, position) SELECT family_id, ?, position FROM family_children WHERE child_id = ?", arrayOf(keepId, mergeId))
            db.execSQL("DELETE FROM family_children WHERE child_id = ?", arrayOf(mergeId))
            db.execSQL("DELETE FROM people WHERE id = ?", arrayOf(mergeId))
            db.execSQL("DELETE FROM people_fts WHERE person_id = ?", arrayOf(mergeId))
            if (getMeta("home_person_id") == mergeId) setMeta("home_person_id", keepId)
            refreshFtsRow(keepId)
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    private fun refreshFtsRow(personId: String) {
        val person = getPerson(personId) ?: return
        val notePreview = db.rawQuery("SELECT text FROM notes WHERE owner_id = ? LIMIT 1", arrayOf(personId)).use { c ->
            if (c.moveToFirst()) c.getString(0).take(320) else ""
        }
        val places = listOf(person.birthPlace, person.deathPlace, person.burialPlace)
            .filter { it.isNotBlank() }.distinct().joinToString(" ")
        db.execSQL("DELETE FROM people_fts WHERE person_id = ?", arrayOf(personId))
        db.execSQL(
            "INSERT INTO people_fts (person_id, full_name, aka, places, notes_preview) VALUES (?,?,?,?,?)",
            arrayOf(personId, person.fullName, person.aka, places, notePreview),
        )
    }

    // --- Archived Sources, Manual Attribution & Extended Family Network ---

    internal data class FamilyNetworkMember(
        val person: GenealogyPerson,
        val relationToCenter: String,
    )

    fun getHomePersonDisplayName(): String? =
        getMeta("home_person_id")?.let(::getPerson)?.fullName?.takeIf { it.isNotBlank() }

    fun getSourceById(sourceId: String): GenealogySourceRecord? {
        if (sourceId.isBlank()) return null
        return db.rawQuery(
            "SELECT id, title, author, publication, url, local_archive_path, mime_type, excerpt, captured_at, provider, raw_json FROM sources WHERE id = ? LIMIT 1",
            arrayOf(sourceId),
        ).use { c -> if (c.moveToFirst()) c.toSourceRecord() else null }
    }

    /** Finds an existing source record matching the exact URL or canonical record identity (e.g. Find A Grave ID). */
    fun findSourceByUrlOrIdentity(url: String): GenealogySourceRecord? {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) return null
        db.rawQuery(
            "SELECT id, title, author, publication, url, local_archive_path, mime_type, excerpt, captured_at, provider, raw_json FROM sources WHERE url = ? COLLATE NOCASE LIMIT 1",
            arrayOf(cleanUrl),
        ).use { c -> if (c.moveToFirst()) return c.toSourceRecord() }

        val targetKey = GenealogyExternalArchives.extractRecordIdentityKey(cleanUrl) ?: return null
        db.rawQuery(
            "SELECT id, title, author, publication, url, local_archive_path, mime_type, excerpt, captured_at, provider, raw_json FROM sources WHERE url != ''",
            emptyArray(),
        ).use { c ->
            while (c.moveToNext()) {
                val rec = c.toSourceRecord()
                if (GenealogyExternalArchives.extractRecordIdentityKey(rec.url) == targetKey) {
                    return rec
                }
            }
        }
        return null
    }

    /** Resolves a plain-text attribution string (e.g. 'Pauline Sanders Obituary (Macon Funeral Home...)') to any matching archived source. */
    fun findSourceByAttribution(attribution: String): GenealogySourceRecord? {
        val clean = attribution.trim()
        if (clean.length < 3) return null
        val lower = clean.lowercase(Locale.ROOT)
        // Exact or case-insensitive title/publication/URL match first
        db.rawQuery(
            "SELECT id, title, author, publication, url, local_archive_path, mime_type, excerpt, captured_at, provider, raw_json FROM sources WHERE title = ? COLLATE NOCASE OR publication = ? COLLATE NOCASE OR url = ? COLLATE NOCASE LIMIT 1",
            arrayOf(clean, clean, clean),
        ).use { c -> if (c.moveToFirst()) return c.toSourceRecord() }

        // Fuzzy token overlap match against all archived sources so citations with extra date/publisher suffixes resolve cleanly
        val attrTokens = lower.split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 3 && it !in setOf("the", "and", "for", "from", "with", "http", "https", "www", "com", "org") }
            .toSet()
        if (attrTokens.isEmpty()) return null
        var best: GenealogySourceRecord? = null
        var bestScore = 0
        db.rawQuery(
            "SELECT id, title, author, publication, url, local_archive_path, mime_type, excerpt, captured_at, provider, raw_json FROM sources",
            emptyArray(),
        ).use { c ->
            while (c.moveToNext()) {
                val rec = c.toSourceRecord()
                val hay = "${rec.title} ${rec.publication} ${rec.url}".lowercase(Locale.ROOT)
                val matched = attrTokens.count { hay.contains(it) }
                val threshold = if (attrTokens.size <= 2) attrTokens.size else (attrTokens.size * 2) / 3
                val hasOfflineBonus = if (rec.localArchivePath.isNotBlank() && File(rec.localArchivePath).isFile) 2 else 0
                if (matched >= threshold && (matched * 10 + hasOfflineBonus) > bestScore) {
                    bestScore = matched * 10 + hasOfflineBonus
                    best = rec
                }
            }
        }
        return best
    }

    fun getRecentSources(personId: String? = null, limit: Int = 20): List<GenealogySourceRecord> {
        val seen = LinkedHashMap<String, GenealogySourceRecord>()
        if (!personId.isNullOrBlank()) {
            getSourcesForPerson(personId).forEach { src ->
                if (seen.size < limit) seen[src.id] = src
            }
        }
        if (seen.size < limit) {
            db.rawQuery(
                "SELECT id, title, author, publication, url, local_archive_path, mime_type, excerpt, captured_at, provider, raw_json FROM sources ORDER BY captured_at DESC, id DESC LIMIT ?",
                arrayOf((limit + seen.size).toString()),
            ).use { c ->
                while (c.moveToNext() && seen.size < limit) {
                    val rec = c.toSourceRecord()
                    seen.putIfAbsent(rec.id, rec)
                }
            }
        }
        return seen.values.toList()
    }

    /**
     * Resolves a manual entry's attribution (defaulting to the root/Home person's name) into a reusable
     * GenealogySourceRecord, links it to the affected person(s), and returns `(displayLabel, sourceId)`.
     */
    fun recordManualAttribution(
        personIds: List<String>,
        attribution: ManualAttribution,
        actionSummary: String,
    ): Pair<String, String> {
        val validIds = personIds.filter { it.isNotBlank() }.distinct()
        val detailNote = listOf(actionSummary.trim(), attribution.detail.trim())
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" · ")

        val existingById = attribution.sourceId
            .takeIf { it.isNotBlank() && it != ManualAttribution.SELF_SOURCE_ID }
            ?.let(::getSourceById)

        val resolvedAttribution: ManualAttribution
        val savedSource = when {
            existingById != null -> {
                resolvedAttribution = attribution
                existingById
            }
            attribution.isSelf -> {
                val homeName = getHomePersonDisplayName().orEmpty()
                val resolvedName = homeName.ifBlank { ManualAttribution.DEFAULT_LABEL }
                resolvedAttribution = ManualAttribution.selfFor(resolvedName, detail = attribution.detail)
                upsertSource(
                    GenealogySourceRecord(
                        id = ManualAttribution.SELF_SOURCE_ID,
                        title = resolvedName,
                        author = resolvedName,
                        publication = "Personal knowledge",
                        excerpt = if (homeName.isNotBlank()) "Manually entered by $homeName." else "Manually entered personal knowledge.",
                        capturedAtMillis = System.currentTimeMillis(),
                    ),
                )
            }
            else -> {
                resolvedAttribution = attribution
                val cleanTitle = attribution.label.trim().ifBlank { getHomePersonDisplayName().orEmpty().ifBlank { ManualAttribution.DEFAULT_LABEL } }
                val cleanUrl = attribution.url.trim()
                upsertSource(
                    GenealogySourceRecord(
                        id = "",
                        title = cleanTitle,
                        publication = if (cleanUrl.startsWith("http")) "Web source" else "Manual source",
                        url = cleanUrl,
                        excerpt = attribution.detail.trim().ifBlank { "Manually attributed to $cleanTitle." },
                        capturedAtMillis = System.currentTimeMillis(),
                    ),
                )
            }
        }

        val displayLabel = resolvedAttribution.displayLabel
        validIds.forEach { pid ->
            linkSourceToPerson(pid, savedSource.id, detailNote.ifBlank { "Attributed to $displayLabel" })
        }
        return displayLabel to savedSource.id
    }

    fun upsertSource(source: GenealogySourceRecord): GenealogySourceRecord {
        val cleanUrl = source.url.trim()
        val cleanTitle = source.title.trim()
        val existing = if (cleanUrl.isNotBlank()) {
            db.rawQuery(
                "SELECT id, title, author, publication, url, local_archive_path, mime_type, excerpt, captured_at, provider, raw_json FROM sources WHERE url = ? LIMIT 1",
                arrayOf(cleanUrl),
            ).use { c -> if (c.moveToFirst()) c.toSourceRecord() else null }
        } else if (source.id.isNotBlank()) {
            db.rawQuery(
                "SELECT id, title, author, publication, url, local_archive_path, mime_type, excerpt, captured_at, provider, raw_json FROM sources WHERE id = ? LIMIT 1",
                arrayOf(source.id),
            ).use { c -> if (c.moveToFirst()) c.toSourceRecord() else null }
        } else if (cleanTitle.isNotBlank()) {
            db.rawQuery(
                "SELECT id, title, author, publication, url, local_archive_path, mime_type, excerpt, captured_at, provider, raw_json FROM sources WHERE url = '' AND title = ? COLLATE NOCASE LIMIT 1",
                arrayOf(cleanTitle),
            ).use { c -> if (c.moveToFirst()) c.toSourceRecord() else null }
        } else null

        val id = existing?.id ?: source.id.ifBlank { newId("S") }
        val merged = GenealogySourceRecord(
            id = id,
            title = cleanTitle.ifBlank { existing?.title.orEmpty() }.ifBlank { "Verified Source" },
            author = source.author.ifBlank { existing?.author.orEmpty() },
            publication = source.publication.ifBlank { existing?.publication.orEmpty() },
            url = cleanUrl.ifBlank { existing?.url.orEmpty() },
            localArchivePath = source.localArchivePath.takeIf { it.isNotBlank() && File(it).isFile }
                ?: existing?.localArchivePath.orEmpty(),
            mimeType = source.mimeType.ifBlank { existing?.mimeType.orEmpty() },
            excerpt = source.excerpt.ifBlank { existing?.excerpt.orEmpty() },
            capturedAtMillis = if (source.capturedAtMillis > 0L) source.capturedAtMillis
            else existing?.capturedAtMillis?.takeIf { it > 0L } ?: System.currentTimeMillis(),
            provider = source.provider.ifBlank { existing?.provider.orEmpty() },
            rawJson = source.rawJson.ifBlank { existing?.rawJson.orEmpty() },
        )
        db.insertWithOnConflict(
            "sources",
            null,
            ContentValues().apply {
                put("id", merged.id)
                put("title", merged.title)
                put("author", merged.author)
                put("publication", merged.publication)
                put("url", merged.url)
                put("local_archive_path", merged.localArchivePath)
                put("mime_type", merged.mimeType)
                put("excerpt", merged.excerpt)
                put("captured_at", merged.capturedAtMillis)
                put("provider", merged.provider)
                put("raw_json", merged.rawJson)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        markGenealogyDirty()
        return merged
    }

    fun linkSourceToPerson(personId: String, sourceId: String, detail: String = "") {
        db.insertWithOnConflict(
            "person_sources",
            null,
            ContentValues().apply {
                put("person_id", personId)
                put("source_id", sourceId)
                put("detail", detail.take(240))
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        markGenealogyDirty()
    }

    fun unlinkSourceFromPerson(personId: String, sourceId: String) {
        db.delete("person_sources", "person_id = ? AND source_id = ?", arrayOf(personId, sourceId))
        markGenealogyDirty()
    }

    fun getSourcesForPerson(personId: String): List<GenealogySourceRecord> {
        val out = mutableListOf<GenealogySourceRecord>()
        db.rawQuery(
            """
            SELECT s.id, s.title, s.author, s.publication, s.url, s.local_archive_path, s.mime_type, s.excerpt, s.captured_at, s.provider, s.raw_json
            FROM sources s
            INNER JOIN person_sources ps ON s.id = ps.source_id
            WHERE ps.person_id = ?
            ORDER BY s.captured_at DESC, s.id DESC
            """.trimIndent(),
            arrayOf(personId),
        ).use { c ->
            while (c.moveToNext()) out.add(c.toSourceRecord())
        }
        return out
    }

    fun addSiblingToPerson(personId: String, sibling: GenealogyPerson): GenealogyPerson {
        val savedSibling = insertPerson(sibling)
        val existingFamId = db.rawQuery(
            "SELECT family_id FROM family_children WHERE child_id = ? LIMIT 1",
            arrayOf(personId),
        ).use { c -> if (c.moveToFirst()) c.getString(0) else null }

        val targetFamId = existingFamId ?: newId("F").also { newFamId ->
            db.insert("families", null, ContentValues().apply {
                put("id", newFamId)
                putNull("husband_id")
                putNull("wife_id")
            })
            db.insertWithOnConflict("family_children", null, ContentValues().apply {
                put("family_id", newFamId)
                put("child_id", personId)
                put("position", 0)
            }, SQLiteDatabase.CONFLICT_IGNORE)
        }
        val nextPos = db.rawQuery(
            "SELECT COALESCE(MAX(position), -1) + 1 FROM family_children WHERE family_id = ?",
            arrayOf(targetFamId),
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 1 }
        db.insertWithOnConflict("family_children", null, ContentValues().apply {
            put("family_id", targetFamId)
            put("child_id", savedSibling.id)
            put("position", nextPos)
        }, SQLiteDatabase.CONFLICT_IGNORE)
        markGenealogyDirty()
        return savedSibling
    }

    /**
     * Loads the extended family cluster around a person (self, parents, grandparents, spouses,
     * children, grandchildren, siblings, aunts/uncles) so AI source mining can match and update
     * every existing relative mentioned in a document (e.g. an obituary or census) without creating duplicates.
     */
    fun getExtendedFamilyNetwork(centerId: String, maxMembers: Int = 45): List<FamilyNetworkMember> {
        val seen = LinkedHashMap<String, FamilyNetworkMember>()
        fun add(id: String, rel: String) {
            if (seen.size >= maxMembers || id in seen) return
            getPerson(id)?.let { seen[id] = FamilyNetworkMember(it, rel) }
        }
        add(centerId, "Subject")
        val parents = getParentRoles(centerId)
        for ((pid, role) in parents) {
            add(pid, if (role == "FATHER") "Father" else if (role == "MOTHER") "Mother" else "Parent")
            for ((gpid, grole) in getParentRoles(pid)) {
                val side = if (role == "FATHER") "Paternal" else "Maternal"
                val gpLabel = if (grole == "FATHER") "Grandfather" else if (grole == "MOTHER") "Grandmother" else "Grandparent"
                add(gpid, "$side $gpLabel")
                // Grandparents' other children (aunts/uncles)
                getChildIds(gpid).forEach { auntUncleId ->
                    if (auntUncleId != pid) add(auntUncleId, "$side Aunt/Uncle")
                }
            }
            // Parents' other children (siblings)
            getChildIds(pid).forEach { sibId ->
                if (sibId != centerId) add(sibId, "Sibling")
            }
        }
        for (sid in getSpouseIds(centerId)) {
            add(sid, "Spouse")
            getParentRoles(sid).forEach { (inlawId, role) ->
                add(inlawId, if (role == "FATHER") "Father-in-law" else "Mother-in-law")
            }
        }
        for (cid in getChildIds(centerId)) {
            add(cid, "Child")
            getSpouseIds(cid).forEach { csid -> add(csid, "Child's Spouse") }
            getChildIds(cid).forEach { gcid -> add(gcid, "Grandchild") }
        }
        return seen.values.toList()
    }

    private fun Cursor.toSourceRecord() = GenealogySourceRecord(
        id = getString(0),
        title = getString(1),
        author = getString(2),
        publication = getString(3),
        url = getString(4),
        localArchivePath = getString(5),
        mimeType = getString(6),
        excerpt = getString(7),
        capturedAtMillis = getLong(8),
        provider = if (columnCount > 9 && !isNull(9)) getString(9) else "",
        rawJson = if (columnCount > 10 && !isNull(10)) getString(10) else "",
    )

    // --- Streaming GEDCOM 7.0 (.ged & .gdz) Export ---

    private fun indexExternalPhotosFolder(): Map<String, Uri> {
        val out = LinkedHashMap<String, Uri>()
        fun scanTree(rawUri: String) {
            runCatching {
                val treeUri = Uri.parse(rawUri)
                val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                val projection = arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                )
                fun scanFolder(parentDocId: String, recursePhotoSubfolders: Boolean) {
                    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
                    val subDirs = mutableListOf<String>()
                    appContext.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                        while (c.moveToNext()) {
                            val docId = c.getString(0) ?: continue
                            val name = c.getString(1)?.trim().orEmpty()
                            val mime = c.getString(2).orEmpty()
                            if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                                if (recursePhotoSubfolders && (name.equals("Photos", ignoreCase = true) || name.equals("Media", ignoreCase = true))) {
                                    subDirs.add(docId)
                                }
                            } else if (name.isNotBlank()) {
                                val key = name.lowercase(Locale.ROOT)
                                if (key !in out) {
                                    out[key] = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                                }
                            }
                        }
                    }
                    subDirs.forEach { scanFolder(it, recursePhotoSubfolders = false) }
                }
                scanFolder(rootDocId, recursePhotoSubfolders = true)
            }
        }
        getMeta("backup_folder_uri")?.takeIf { it.isNotBlank() }?.let(::scanTree)
        getMeta("photos_folder_uri")?.takeIf { it.isNotBlank() }?.let(::scanTree)
        return out
    }

    private fun collectReferencedMediaFileNames(): Set<String> {
        val names = LinkedHashSet<String>()
        db.rawQuery("SELECT DISTINCT file_name FROM media WHERE file_name != ''", null).use { c ->
            while (c.moveToNext()) {
                val n = extractFileName(c.getString(0))
                if (n.isNotBlank()) names.add(n)
            }
        }
        db.rawQuery("SELECT DISTINCT primary_photo_file FROM people WHERE primary_photo_file != ''", null).use { c ->
            while (c.moveToNext()) {
                val n = extractFileName(c.getString(0))
                if (n.isNotBlank()) names.add(n)
            }
        }
        return names
    }

    fun exportGedcom7(
        outputStream: OutputStream,
        asGdzArchive: Boolean,
        includeExternalPhotos: Boolean = true,
    ) {
        if (asGdzArchive) runCatching { repairBrokenCapturedSources() }
        val capturedMediaFiles = capturedMediaDir.listFiles()?.filter { it.isFile }.orEmpty()
        val capturedMediaNamesLower = capturedMediaFiles.mapTo(HashSet()) { it.name.lowercase(Locale.ROOT) }
        val capturedSourceFiles = capturedSourcesDir.listFiles()?.filter { it.isFile }.orEmpty()

        val externalPhotoIndex = if (asGdzArchive && includeExternalPhotos) indexExternalPhotosFolder() else emptyMap()
        val externalPhotoEntries = mutableListOf<Pair<String, () -> InputStream?>>()
        val bundledExternalNamesLower = HashSet<String>()
        if (externalPhotoIndex.isNotEmpty()) {
            collectReferencedMediaFileNames().forEach { fn ->
                val lower = fn.lowercase(Locale.ROOT)
                if (lower !in capturedMediaNamesLower) {
                    val uri = externalPhotoIndex[lower]
                    if (uri != null && bundledExternalNamesLower.add(lower)) {
                        externalPhotoEntries.add(fn to { appContext.contentResolver.openInputStream(uri) })
                    }
                }
            }
        }

        val writeBody: (OutputStream) -> Unit = { out ->
            GedcomCodec.writeGedcom7(
                outputStream = out,
                forEachPerson = { emit ->
                    db.rawQuery("SELECT * FROM people ORDER BY id ASC", null).use { c ->
                        while (c.moveToNext()) {
                            val person = c.toPerson()
                            val events = mutableListOf<GenealogyEvent>()
                            db.rawQuery("SELECT * FROM events WHERE person_id = ?", arrayOf(person.id)).use { ec ->
                                while (ec.moveToNext()) events.add(ec.toEvent())
                            }
                            val notes = mutableListOf<GenealogyNote>()
                            db.rawQuery("SELECT * FROM notes WHERE owner_id = ?", arrayOf(person.id)).use { nc ->
                                while (nc.moveToNext()) notes.add(nc.toNote())
                            }
                            val media = mutableListOf<GenealogyMedia>()
                            db.rawQuery("SELECT * FROM media WHERE owner_id = ?", arrayOf(person.id)).use { mc ->
                                while (mc.moveToNext()) media.add(mc.toMedia())
                            }
                            val famc = mutableListOf<String>()
                            db.rawQuery("SELECT family_id FROM family_children WHERE child_id = ?", arrayOf(person.id)).use { fc ->
                                while (fc.moveToNext()) famc.add(fc.getString(0))
                            }
                            val fams = mutableListOf<String>()
                            db.rawQuery("SELECT id FROM families WHERE husband_id = ? OR wife_id = ?", arrayOf(person.id, person.id)).use { fs ->
                                while (fs.moveToNext()) fams.add(fs.getString(0))
                            }
                            emit(person, events, notes, media, famc, fams)
                        }
                    }
                },
                forEachFamily = { emit ->
                    db.rawQuery("SELECT * FROM families ORDER BY id ASC", null).use { c ->
                        while (c.moveToNext()) {
                            val famId = c.getString(0)
                            val children = mutableListOf<String>()
                            db.rawQuery("SELECT child_id FROM family_children WHERE family_id = ? ORDER BY position ASC", arrayOf(famId)).use { cc ->
                                while (cc.moveToNext()) children.add(cc.getString(0))
                            }
                            val notes = mutableListOf<GenealogyNote>()
                            db.rawQuery("SELECT * FROM notes WHERE owner_id = ?", arrayOf(famId)).use { nc ->
                                while (nc.moveToNext()) notes.add(nc.toNote())
                            }
                            emit(c.toFamily(children), notes)
                        }
                    }
                },
                forEachSource = { emit ->
                    db.rawQuery(
                        "SELECT id, title, author, publication, url, local_archive_path, mime_type, excerpt, captured_at, provider, raw_json FROM sources ORDER BY id ASC",
                        null,
                    ).use { c ->
                        while (c.moveToNext()) {
                            emit(c.toSourceRecord())
                        }
                    }
                },
                mediaArchivePathMapper = { m ->
                    val fn = m.fileName.ifBlank { extractFileName(m.filePath) }
                    when {
                        asGdzArchive && m.localCachedPath.isNotBlank() && File(m.localCachedPath).isFile ->
                            "media/${File(m.localCachedPath).name}"
                        asGdzArchive && fn.isNotBlank() && fn.lowercase(Locale.ROOT) in bundledExternalNamesLower ->
                            "media/$fn"
                        asGdzArchive && fn.isNotBlank() && fn.lowercase(Locale.ROOT) in capturedMediaNamesLower ->
                            "media/$fn"
                        else -> m.filePath.ifBlank { fn }
                    }
                },
                personSourceIdsProvider = { pid ->
                    val sids = mutableListOf<String>()
                    db.rawQuery("SELECT source_id FROM person_sources WHERE person_id = ?", arrayOf(pid)).use { sc ->
                        while (sc.moveToNext()) sids.add(sc.getString(0))
                    }
                    sids
                },
                sourceArchivePathMapper = { s ->
                    if (asGdzArchive && s.localArchivePath.isNotBlank() && File(s.localArchivePath).isFile) {
                        "sources/${File(s.localArchivePath).name}"
                    } else ""
                },
            )
        }
        if (asGdzArchive) {
            GedcomCodec.writeGdzArchive(
                outputStream = outputStream,
                capturedMediaFiles = capturedMediaFiles,
                capturedSourceFiles = capturedSourceFiles,
                extraMediaEntries = externalPhotoEntries,
                sidecarMetadataJson = buildSidecarMetadataJson(),
                writeGedcomBody = writeBody,
            )
        } else {
            writeBody(outputStream)
        }
        setMeta("last_backup_at", System.currentTimeMillis().toString())
    }

    /** Writes an atomic GEDCOM 7.0 (.gdz) recovery archive when the tree has data and changed since the last auto-backup. */
    fun backupToArchiveIfNeeded(targetFile: File, nowMillis: Long, force: Boolean = false): Boolean {
        if (!hasData()) return false
        val dirtyAt = getMeta("genealogy_dirty_at")?.toLongOrNull() ?: 0L
        val lastAuto = getMeta("last_auto_backup_at")?.toLongOrNull() ?: 0L
        if (!force && targetFile.exists() && targetFile.length() > 0L && dirtyAt <= lastAuto) {
            return false
        }
        targetFile.parentFile?.mkdirs()
        val tempFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        try {
            tempFile.outputStream().buffered().use { out ->
                exportGedcom7(out, asGdzArchive = true, includeExternalPhotos = true)
            }
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            setMeta("last_backup_at", nowMillis.toString())
            setMeta("last_auto_backup_at", nowMillis.toString())
            return true
        } catch (t: Throwable) {
            tempFile.delete()
            throw t
        }
    }

    /**
     * Automatically syncs the complete GEDCOM 7.0 archive (tree, all photos including linked Photos folder,
     * and all downloaded supporting evidence/documents) to any user-linked Google Drive file and/or
     * Shared Backup Folder.
     */
    fun syncToExternalBackupTargetsIfNeeded(
        cachedGdzArchive: File? = null,
        nowMillis: Long = System.currentTimeMillis(),
        force: Boolean = false,
    ): Boolean {
        if (!hasData()) return false
        val fileUriStr = getMeta("backup_file_uri")?.takeIf { it.isNotBlank() }
        val folderUriStr = getMeta("backup_folder_uri")?.takeIf { it.isNotBlank() }
        if (fileUriStr == null && folderUriStr == null) return false

        val dirtyAt = getMeta("genealogy_dirty_at")?.toLongOrNull() ?: 0L
        val lastExt = getMeta("last_external_backup_at")?.toLongOrNull() ?: 0L
        if (!force && lastExt > 0L && dirtyAt <= lastExt) return false

        val repairedDeleted = runCatching { repairBrokenCapturedSources() }.getOrDefault(emptySet())
        val pendingDeleted = LinkedHashSet<String>().apply {
            getMeta("pending_deleted_broken_sources")?.split('\n')
                ?.map { it.trim().lowercase(Locale.ROOT) }
                ?.filter { it.isNotBlank() }
                ?.let(::addAll)
            addAll(repairedDeleted)
        }
        if (repairedDeleted.isNotEmpty()) {
            setMeta("pending_deleted_broken_sources", pendingDeleted.joinToString("\n"))
        }

        val tempArchive = if (cachedGdzArchive != null && cachedGdzArchive.isFile && cachedGdzArchive.length() > 0L && !force && repairedDeleted.isEmpty()) {
            null
        } else {
            File(baseDir, "external-sync.gdz.tmp").also { tmp ->
                tmp.outputStream().buffered().use { out ->
                    exportGedcom7(out, asGdzArchive = true, includeExternalPhotos = true)
                }
            }
        }
        val sourceArchive = tempArchive ?: cachedGdzArchive!!
        val errors = mutableListOf<String>()
        var syncedAny = false
        try {
            if (fileUriStr != null) {
                runCatching {
                    val uri = Uri.parse(fileUriStr)
                    appContext.contentResolver.openOutputStream(uri, "wt")?.buffered()?.use { out ->
                        sourceArchive.inputStream().buffered().use { it.copyTo(out) }
                    } ?: error("Could not open linked backup file for writing.")
                    syncedAny = true
                }.onFailure { err ->
                    errors.add("Drive file: ${err.message ?: "Access denied — re-link file in Settings"}")
                }
            }
            if (folderUriStr != null) {
                runCatching {
                    syncCompleteTreeToSafFolder(Uri.parse(folderUriStr), sourceArchive, pendingDeleted)
                    if (pendingDeleted.isNotEmpty()) setMeta("pending_deleted_broken_sources", "")
                    syncedAny = true
                }.onFailure { err ->
                    errors.add("Backup folder: ${err.message ?: "Access denied — re-link folder in Settings"}")
                }
            }
            if (syncedAny && errors.isEmpty()) {
                setMeta("last_external_backup_at", nowMillis.toString())
                setMeta("last_external_backup_error", "")
            } else if (errors.isNotEmpty()) {
                if (syncedAny) setMeta("last_external_backup_at", nowMillis.toString())
                setMeta("last_external_backup_error", errors.joinToString(" · "))
            }
            return syncedAny && errors.isEmpty()
        } finally {
            tempArchive?.delete()
        }
    }

    /**
     * Scans existing captured source archives for broken boilerplate captures (such as
     * "Your web browser is not fully supported", JS-only shells, or login walls).
     * - For linked sources in SQLite: rewrites the archive file in place with a clean verified summary
     *   (linked people, citation notes, canonical URL, and honest capture status) and fixes generic titles.
     * - For orphaned broken files not linked to any source row: deletes them locally and returns their
     *   filenames so Google Drive Sources/ stays clean too.
     */
    fun repairBrokenCapturedSources(): Set<String> {
        val deletedOrphans = LinkedHashSet<String>()
        val referencedNamesLower = HashSet<String>()
        val allSources = mutableListOf<GenealogySourceRecord>()
        db.rawQuery(
            "SELECT id, title, author, publication, url, local_archive_path, mime_type, excerpt, captured_at FROM sources",
            null,
        ).use { c ->
            while (c.moveToNext()) allSources.add(c.toSourceRecord())
        }

        for (src in allSources) {
            val path = src.localArchivePath.trim()
            if (path.isBlank()) continue
            val file = File(path)
            referencedNamesLower.add(file.name.lowercase(Locale.ROOT))
            if (!file.isFile || !file.extension.equals("txt", ignoreCase = true)) continue
            val content = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: continue
            val brokenReason = GenealogyExternalArchives.inspectArchivedTextFileForBrokenCapture(content) ?: continue

            val linkedPeople = mutableListOf<String>()
            val citationNotes = LinkedHashSet<String>()
            db.rawQuery(
                """
                SELECT p.id, p.full_name, ps.note
                FROM person_sources ps
                JOIN people p ON p.id = ps.person_id
                WHERE ps.source_id = ?
                ORDER BY p.full_name ASC
                """.trimIndent(),
                arrayOf(src.id),
            ).use { c ->
                while (c.moveToNext()) {
                    val pid = c.getString(0)
                    val pname = c.getString(1)
                    val pnote = c.getString(2).trim()
                    linkedPeople.add("$pname ($pid)")
                    if (pnote.isNotBlank()) citationNotes.add(pnote)
                }
            }

            val friendlyTitle = GenealogyExternalArchives.deriveFriendlySourceTitle(src.title, src.url)
            val usableExcerpt = src.excerpt.trim().takeIf {
                it.isNotBlank() && GenealogyExternalArchives.isUnusableWebCapture("", it, "") == null
            }.orEmpty()
            val summaryBody = buildString {
                if (linkedPeople.isNotEmpty()) {
                    appendLine("Linked People: ${linkedPeople.joinToString(", ")}")
                }
                if (citationNotes.isNotEmpty()) {
                    appendLine()
                    appendLine("Citation Notes:")
                    citationNotes.forEach { appendLine("- $it") }
                }
                if (usableExcerpt.isNotBlank()) {
                    appendLine()
                    appendLine("Recorded Summary:")
                    appendLine(usableExcerpt)
                }
                if (linkedPeople.isEmpty() && citationNotes.isEmpty() && usableExcerpt.isBlank()) {
                    appendLine("External reference saved for $friendlyTitle.")
                }
                appendLine()
                append("Note: Direct raw download was blocked ($brokenReason). Open the URL above in your browser to view the original record.")
            }.trim()

            val rewritten = buildString {
                appendLine("TITLE: $friendlyTitle")
                if (src.url.isNotBlank()) appendLine("URL: ${src.url}")
                appendLine("CAPTURE_STATUS: Verified reference ($brokenReason — open URL in browser for full page)")
                appendLine("CAPTURED_AT: ${java.time.Instant.now()}")
                appendLine("----------------------------------------")
                appendLine()
                append(summaryBody)
            }
            runCatching { file.writeText(rewritten, Charsets.UTF_8) }

            val cleanedExcerpt = usableExcerpt.ifBlank {
                citationNotes.firstOrNull() ?: "Linked reference ($brokenReason — open original URL in browser)."
            }
            val cleanedPub = src.publication.takeUnless { GenealogyExternalArchives.isGenericSiteTitle(it) } ?: friendlyTitle
            if (friendlyTitle != src.title || cleanedExcerpt != src.excerpt || cleanedPub != src.publication) {
                db.update(
                    "sources",
                    ContentValues().apply {
                        put("title", friendlyTitle)
                        put("publication", cleanedPub)
                        put("excerpt", cleanedExcerpt.take(1200))
                    },
                    "id = ?",
                    arrayOf(src.id),
                )
            }
        }

        // Remove unlinked orphaned broken boilerplate files in captured_sources/
        capturedSourcesDir.listFiles()?.forEach { file ->
            if (!file.isFile || !file.extension.equals("txt", ignoreCase = true)) return@forEach
            val lowerName = file.name.lowercase(Locale.ROOT)
            if (lowerName in referencedNamesLower) return@forEach
            val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
            if (GenealogyExternalArchives.inspectArchivedTextFileForBrokenCapture(text) != null) {
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    deletedOrphans.add(lowerName)
                }
            }
        }

        // Prune stale unapproved staged downloads older than 24h
        val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
        stagedSourcesDir.listFiles()?.forEach { f ->
            if (f.isFile && f.lastModified() < cutoff) runCatching { f.delete() }
        }
        return deletedOrphans
    }

    /** Re-attempts downloading a linked web source with the upgraded extractor (structured APIs + JSON-LD + clean HTML). */
    suspend fun redownloadSourceArchive(sourceId: String): Pair<Boolean, String> {
        val src = getSourceById(sourceId) ?: return false to "Source not found."
        if (!src.url.startsWith("http")) return false to "This source has no web URL to download."
        val existingFile = src.localArchivePath.takeIf { it.isNotBlank() }?.let(::File)
        val stem = existingFile?.nameWithoutExtension?.takeIf { it.isNotBlank() }
            ?: GenealogyExternalArchives.buildSourceFileStem(
                personId = src.id,
                sourceName = src.title,
                url = src.url,
                suffix = "${System.currentTimeMillis() % 100000}",
            )
        val archived = GenealogyExternalArchives.downloadAndArchiveResource(
            resourceUrl = src.url,
            destDir = capturedSourcesDir,
            fileStem = stem,
        ) ?: return false to "Could not reach ${src.url}."
        if (archived.localFile == null) {
            repairBrokenCapturedSources()
            return false to (archived.captureBlockedReason ?: "Site blocked direct download — open original URL in browser.")
        }
        val newTitle = if (src.title.isNotBlank() && !GenealogyExternalArchives.isGenericSiteTitle(src.title)) {
            src.title
        } else {
            archived.title
        }
        upsertSource(
            src.copy(
                title = newTitle,
                url = archived.finalUrl,
                localArchivePath = archived.localFile.absolutePath,
                mimeType = archived.mimeType,
                excerpt = archived.extractedText.take(900).ifBlank { src.excerpt },
                capturedAtMillis = System.currentTimeMillis(),
            ),
        )
        return true to "Updated offline archive for $newTitle."
    }

    fun backupToExternalTargetsNow(): Result<String> = runCatching {
        check(hasData()) { "Import a family tree first." }
        val fileUriStr = getMeta("backup_file_uri")?.takeIf { it.isNotBlank() }
        val folderUriStr = getMeta("backup_folder_uri")?.takeIf { it.isNotBlank() }
        check(fileUriStr != null || folderUriStr != null) { "Link a Google Drive backup file or folder first." }
        val now = System.currentTimeMillis()
        val ok = syncToExternalBackupTargetsIfNeeded(cachedGdzArchive = null, nowMillis = now, force = true)
        val err = getMeta("last_external_backup_error")?.takeIf { it.isNotBlank() }
        if (!ok && err != null) error(err)
        val targets = buildList {
            if (fileUriStr != null) add(getMeta("backup_file_label")?.ifBlank { "Google Drive .gdz" } ?: "Google Drive .gdz")
            if (folderUriStr != null) add(getMeta("backup_folder_label")?.ifBlank { "Backup folder" } ?: "Backup folder")
        }
        "Synced full tree, photos & supporting documents to ${targets.joinToString(" and ")}."
    }

    private fun syncCompleteTreeToSafFolder(
        treeUri: Uri,
        gdzArchive: File,
        deletedBrokenSourceNamesLower: Set<String> = emptySet(),
    ) {
        val resolver = appContext.contentResolver
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)

        fun listChildren(parentDocId: String): MutableMap<String, Pair<String, Long>> {
            val out = LinkedHashMap<String, Pair<String, Long>>()
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            resolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_SIZE,
                ),
                null,
                null,
                null,
            )?.use { c ->
                while (c.moveToNext()) {
                    val docId = c.getString(0) ?: continue
                    val name = c.getString(1)?.trim().orEmpty()
                    val size = if (c.isNull(2)) -1L else c.getLong(2)
                    if (name.isNotBlank()) out[name.lowercase(Locale.ROOT)] = docId to size
                }
            }
            return out
        }

        fun ensureSubfolder(parentDocId: String, existing: MutableMap<String, Pair<String, Long>>, folderName: String): String {
            existing[folderName.lowercase(Locale.ROOT)]?.let { return it.first }
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
            val createdUri = DocumentsContract.createDocument(
                resolver,
                parentUri,
                DocumentsContract.Document.MIME_TYPE_DIR,
                folderName,
            ) ?: error("Could not create subfolder '$folderName'.")
            val createdId = DocumentsContract.getDocumentId(createdUri)
            existing[folderName.lowercase(Locale.ROOT)] = createdId to -1L
            return createdId
        }

        fun writeOrReplaceFile(
            parentDocId: String,
            existing: MutableMap<String, Pair<String, Long>>,
            displayName: String,
            mimeType: String,
            newSize: Long = -1L,
            writer: (OutputStream) -> Unit,
        ) {
            val existingEntry = existing[displayName.lowercase(Locale.ROOT)]
            val targetUri = if (existingEntry != null) {
                DocumentsContract.buildDocumentUriUsingTree(treeUri, existingEntry.first)
            } else {
                val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
                val created = DocumentsContract.createDocument(resolver, parentUri, mimeType, displayName)
                    ?: error("Could not create '$displayName' in backup folder.")
                existing[displayName.lowercase(Locale.ROOT)] = DocumentsContract.getDocumentId(created) to newSize
                created
            }
            resolver.openOutputStream(targetUri, "wt")?.buffered()?.use(writer)
                ?: error("Could not write '$displayName'.")
        }

        val rootChildren = listChildren(rootDocId)

        // 1. Write the complete self-contained .gdz archive (1-tap import on any phone with tree + photos + sources)
        writeOrReplaceFile(
            parentDocId = rootDocId,
            existing = rootChildren,
            displayName = "DraftingRoom5-Genealogy-Backup.gdz",
            mimeType = "application/zip",
            newSize = gdzArchive.length(),
        ) { out ->
            gdzArchive.inputStream().buffered().use { it.copyTo(out) }
        }

        // 2. Write a plain GEDCOM 7.0 .ged alongside it for desktop genealogy tools
        writeOrReplaceFile(
            parentDocId = rootDocId,
            existing = rootChildren,
            displayName = "gedcom.ged",
            mimeType = "text/plain",
        ) { out ->
            exportGedcom7(out, asGdzArchive = false, includeExternalPhotos = false)
        }

        // 3. Always maintain Photos/ subfolder so the user can upload/drop linked images right into it
        ensureSubfolder(rootDocId, rootChildren, "Photos")

        // 4. Always maintain Sources/ subfolder, remove cleaned-up broken orphan captures, and update changed/new files
        val sourcesDocId = ensureSubfolder(rootDocId, rootChildren, "Sources")
        val existingSources = listChildren(sourcesDocId)
        deletedBrokenSourceNamesLower.forEach { brokenName ->
            existingSources[brokenName]?.let { (docId, _) ->
                runCatching {
                    DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, docId))
                    existingSources.remove(brokenName)
                }
            }
        }
        val sourceFiles = capturedSourcesDir.listFiles()?.filter { it.isFile }.orEmpty()
        sourceFiles.forEach { file ->
            val existingEntry = existingSources[file.name.lowercase(Locale.ROOT)]
            val needsWrite = existingEntry == null || (existingEntry.second >= 0L && existingEntry.second != file.length())
            if (needsWrite) {
                writeOrReplaceFile(
                    parentDocId = sourcesDocId,
                    existing = existingSources,
                    displayName = file.name,
                    mimeType = GedcomCodec.guessMimeTypeForFileName(file.name),
                    newSize = file.length(),
                ) { out ->
                    file.inputStream().buffered().use { it.copyTo(out) }
                }
            }
        }

        // 5. Always maintain Media/ subfolder and incrementally sync captured/evidence photos
        val mediaDocId = ensureSubfolder(rootDocId, rootChildren, "Media")
        val mediaFiles = capturedMediaDir.listFiles()?.filter { it.isFile }.orEmpty()
        if (mediaFiles.isNotEmpty()) {
            val existingMedia = listChildren(mediaDocId)
            mediaFiles.forEach { file ->
                val existingEntry = existingMedia[file.name.lowercase(Locale.ROOT)]
                val needsWrite = existingEntry == null || (existingEntry.second >= 0L && existingEntry.second != file.length())
                if (needsWrite) {
                    writeOrReplaceFile(
                        parentDocId = mediaDocId,
                        existing = existingMedia,
                        displayName = file.name,
                        mimeType = GedcomCodec.guessMimeTypeForFileName(file.name),
                        newSize = file.length(),
                    ) { out ->
                        file.inputStream().buffered().use { it.copyTo(out) }
                    }
                }
            }
        }
    }

    /**
     * When linking an already-populated shared Archive folder on an empty device, automatically
     * imports DraftingRoom5-Genealogy-Backup.gdz (or any .gdz / .ged inside it) so another person
     * gets the full tree, photos, and supporting documents in one tap.
     */
    fun importFromSafFolderIfPresent(
        treeUri: Uri,
        onProgress: (people: Int, families: Int) -> Unit = { _, _ -> },
    ): GedcomImportSummary? {
        val resolver = appContext.contentResolver
        val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, rootDocId)
        val files = mutableListOf<Pair<String, String>>()
        resolver.query(
            childrenUri,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            ),
            null,
            null,
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1)?.trim().orEmpty()
                val mime = c.getString(2).orEmpty()
                if (name.isNotBlank() && mime != DocumentsContract.Document.MIME_TYPE_DIR) {
                    files.add(name to id)
                }
            }
        }
        val chosen = files.firstOrNull { it.first.equals("DraftingRoom5-Genealogy-Backup.gdz", ignoreCase = true) }
            ?: files.firstOrNull { it.first.endsWith(".gdz", ignoreCase = true) }
            ?: files.firstOrNull { it.first.equals("gedcom.ged", ignoreCase = true) }
            ?: files.firstOrNull { it.first.endsWith(".ged", ignoreCase = true) }
            ?: return null
        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, chosen.second)
        return resolver.openInputStream(fileUri)?.use { stream ->
            importGedcom(stream, sourceFileName = chosen.first, notifyBackup = false, onProgress = onProgress)
        }
    }

    /**
     * Reloads the local genealogy database directly from the user's linked Google Drive Archive folder
     * (or linked single .gdz file), replacing local data and purging stale local captures while keeping
     * their home person selection intact when present.
     */
    fun reloadFromLinkedArchiveTarget(
        onProgress: (people: Int, families: Int) -> Unit = { _, _ -> },
    ): Result<GedcomImportSummary> = runCatching {
        val savedHomeId = getMeta("home_person_id")?.takeIf { it.isNotBlank() }
        val folderUriStr = getMeta("backup_folder_uri")?.takeIf { it.isNotBlank() }
        val fileUriStr = getMeta("backup_file_uri")?.takeIf { it.isNotBlank() }
        check(folderUriStr != null || fileUriStr != null) { "Link your Google Drive Archive folder first." }

        val summary = when {
            folderUriStr != null -> {
                importFromSafFolderIfPresent(Uri.parse(folderUriStr), onProgress = onProgress)
                    ?: error("No DraftingRoom5-Genealogy-Backup.gdz or .ged file found in your Archive folder.")
            }
            else -> {
                val uri = Uri.parse(fileUriStr!!)
                appContext.contentResolver.openInputStream(uri)?.use { stream ->
                    importGedcom(stream, sourceFileName = "Google Drive Backup (.gdz)", notifyBackup = false, onProgress = onProgress)
                } ?: error("Could not read linked Google Drive backup file.")
            }
        }
        if (savedHomeId != null && getPerson(savedHomeId) != null) {
            setMeta("home_person_id", savedHomeId)
        }
        summary
    }

    /** Restores the local genealogy database from a GEDCOM 7.0 (.gdz) recovery archive. */
    fun restoreFromArchiveIfPresent(archiveFile: File, savedHomePersonId: String? = null): Boolean {
        if (!archiveFile.exists() || archiveFile.length() == 0L) return false
        archiveFile.inputStream().buffered().use { input ->
            importGedcom(input, sourceFileName = "Automatic Backup (.gdz)", notifyBackup = false)
        }
        if (!savedHomePersonId.isNullOrBlank() && getPerson(savedHomePersonId) != null) {
            db.insertWithOnConflict("meta", null, ContentValues().apply {
                put("key", "home_person_id")
                put("value", savedHomePersonId)
            }, SQLiteDatabase.CONFLICT_REPLACE)
        }
        return true
    }

    fun newId(prefix: String): String = "@$prefix${UUID.randomUUID().toString().replace("-", "").take(10).uppercase(Locale.ROOT)}@"

    // --- External Identity Links, PC Research Mailbox & RootsMagic Bulk Sync ---

    fun storeCapturedMediaBytes(bytes: ByteArray, preferredFileName: String = "media.jpg"): Pair<String, String> {
        val sha = GenealogyHashUtil.sha256Hex(bytes)
        val rawExt = preferredFileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val ext = when (rawExt) {
            "jpg", "jpeg", "png", "webp", "gif", "pdf" -> rawExt
            else -> "jpg"
        }
        capturedMediaDir.mkdirs()
        val dest = File(capturedMediaDir, "${sha.take(24)}.$ext")
        if (!dest.isFile || dest.length() == 0L) {
            dest.writeBytes(bytes)
        }
        return dest.absolutePath to sha
    }

    fun knownMediaSha256Hashes(): Set<String> {
        val out = LinkedHashSet<String>()
        db.rawQuery("SELECT DISTINCT sha256_hash FROM media WHERE sha256_hash != ''", null).use { c ->
            while (c.moveToNext()) {
                val h = c.getString(0).trim().lowercase(Locale.ROOT)
                if (h.isNotEmpty()) out.add(h)
            }
        }
        return out
    }

    fun upsertExternalLink(link: ExternalLink) {
        if (link.entityId.isBlank() || link.provider.isBlank() || link.externalId.isBlank()) return
        db.insertWithOnConflict(
            "external_links",
            null,
            ContentValues().apply {
                put("entity_type", link.entityType.ifBlank { "person" })
                put("entity_id", link.entityId)
                put("provider", link.provider.trim().lowercase(Locale.ROOT))
                put("external_id", link.externalId.trim())
                put("external_url", link.externalUrl.trim())
                put("raw_payload_json", link.rawPayloadJson.ifBlank { "{}" })
                put("last_synced_at", if (link.lastSyncedAtMillis > 0L) link.lastSyncedAtMillis else System.currentTimeMillis())
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        markGenealogyDirty()
    }

    fun getExternalLinks(entityType: String, entityId: String): List<ExternalLink> {
        val out = mutableListOf<ExternalLink>()
        db.rawQuery(
            "SELECT id, entity_type, entity_id, provider, external_id, external_url, raw_payload_json, last_synced_at FROM external_links WHERE entity_type = ? AND entity_id = ? ORDER BY provider ASC, id ASC",
            arrayOf(entityType, entityId),
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    ExternalLink(
                        id = c.getLong(0),
                        entityType = c.getString(1),
                        entityId = c.getString(2),
                        provider = c.getString(3),
                        externalId = c.getString(4),
                        externalUrl = c.getString(5),
                        rawPayloadJson = c.getString(6),
                        lastSyncedAtMillis = c.getLong(7),
                    ),
                )
            }
        }
        return out
    }

    fun findEntityByExternalId(provider: String, externalId: String, entityType: String = "person"): String? {
        if (provider.isBlank() || externalId.isBlank()) return null
        return db.rawQuery(
            "SELECT entity_id FROM external_links WHERE entity_type = ? AND provider = ? AND external_id = ? LIMIT 1",
            arrayOf(entityType, provider.trim().lowercase(Locale.ROOT), externalId.trim()),
        ).use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }

    fun recordSyncJob(job: SyncJobRecord) {
        val now = System.currentTimeMillis()
        db.insertWithOnConflict(
            "sync_jobs",
            null,
            ContentValues().apply {
                put("batch_id", job.batchId)
                put("direction", job.direction)
                put("status", job.status)
                put("person_ids_json", JSONArray(job.personIds).toString())
                put("summary", job.summary)
                put("created_at", if (job.createdAtMillis > 0L) job.createdAtMillis else now)
                put("updated_at", if (job.updatedAtMillis > 0L) job.updatedAtMillis else now)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun updateSyncJobStatus(batchId: String, status: String, summary: String? = null) {
        val existing = db.rawQuery("SELECT 1 FROM sync_jobs WHERE batch_id = ? LIMIT 1", arrayOf(batchId)).use { it.moveToFirst() }
        val now = System.currentTimeMillis()
        if (existing) {
            db.update(
                "sync_jobs",
                ContentValues().apply {
                    put("status", status)
                    if (summary != null) put("summary", summary)
                    put("updated_at", now)
                },
                "batch_id = ?",
                arrayOf(batchId),
            )
        } else {
            recordSyncJob(
                SyncJobRecord(
                    batchId = batchId,
                    direction = "inbound_result",
                    status = status,
                    summary = summary.orEmpty(),
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )
        }
    }

    fun getSyncJobs(limit: Int = 20): List<SyncJobRecord> {
        val out = mutableListOf<SyncJobRecord>()
        db.rawQuery(
            "SELECT batch_id, direction, status, person_ids_json, summary, created_at, updated_at FROM sync_jobs ORDER BY updated_at DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                val ids = mutableListOf<String>()
                runCatching {
                    val arr = JSONArray(c.getString(3))
                    for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let(ids::add)
                }
                out.add(
                    SyncJobRecord(
                        batchId = c.getString(0),
                        direction = c.getString(1),
                        status = c.getString(2),
                        personIds = ids,
                        summary = c.getString(4),
                        createdAtMillis = c.getLong(5),
                        updatedAtMillis = c.getLong(6),
                    ),
                )
            }
        }
        return out
    }

    fun getActiveQueuedPersonIds(): Set<String> {
        val ids = LinkedHashSet<String>()
        db.rawQuery(
            "SELECT person_ids_json FROM sync_jobs WHERE direction = 'outbound_request' AND status IN ('QUEUED', 'IN_PROGRESS')",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                runCatching {
                    val arr = JSONArray(c.getString(0))
                    for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let(ids::add)
                }
            }
        }
        return ids
    }

    /**
     * Selects priority people to queue for RootsMagic (Ancestry TreeShare + FamilySearch) PC lookup:
     *  1. Explicit person IDs if requested by the user.
     *  2. People with unresolved tree conflicts/duplicates.
     *  3. Direct ancestors & close relatives around Home missing Ancestry/FamilySearch links, vitals, or photos.
     *  4. Other people in the tree missing external IDs or vitals.
     */
    fun nextPcResearchCandidates(limit: Int = 15, explicitPersonIds: List<String>? = null): List<GenealogyPersonDetail> {
        if (!explicitPersonIds.isNullOrEmpty()) {
            return explicitPersonIds.distinct().take(limit).mapNotNull(::getPersonDetail)
        }
        val activeQueued = getActiveQueuedPersonIds()
        val chosenIds = LinkedHashSet<String>()

        fun consider(id: String) {
            if (chosenIds.size < limit && id.isNotBlank() && id !in activeQueued && id !in chosenIds) {
                chosenIds.add(id)
            }
        }

        // Priority 1: People with open local conflicts or duplicates that Ancestry/FamilySearch can resolve
        db.rawQuery(
            "SELECT DISTINCT person_id FROM proposals WHERE status = 'PENDING' AND kind IN ('CONFLICT', 'DUPLICATE') ORDER BY created_at DESC LIMIT ?",
            arrayOf((limit * 2).toString()),
        ).use { c ->
            while (c.moveToNext() && chosenIds.size < limit) consider(c.getString(0))
        }

        // Priority 2: Direct ancestors & close relatives around Home without both Ancestry & FamilySearch links
        val homeId = getMeta("home_person_id")
        if (homeId != null && chosenIds.size < limit) {
            val visited = HashSet<String>()
            val queue = ArrayDeque<String>()
            queue.add(homeId)
            visited.add(homeId)
            while (queue.isNotEmpty() && chosenIds.size < limit && visited.size < 400) {
                val cur = queue.removeFirst()
                val person = getPerson(cur)
                if (person != null) {
                    val links = getExternalLinks("person", cur)
                    val hasAncestry = links.any { it.provider == ExternalProvider.ANCESTRY }
                    val hasFs = links.any { it.provider == ExternalProvider.FAMILYSEARCH }
                    val missingVitals = person.birthDate.isBlank() || person.birthPlace.isBlank() ||
                        (person.birthYear != null && person.birthYear < 1925 && (person.deathDate.isBlank() || person.deathPlace.isBlank())) ||
                        (person.primaryPhotoLocalPath.isBlank() && person.primaryPhotoFileName.isBlank())
                    if (!hasAncestry || !hasFs || missingVitals) {
                        consider(cur)
                    }
                }
                getParentRoles(cur).forEach { (pid, _) -> if (visited.add(pid)) queue.add(pid) }
                getSpouseIds(cur).forEach { sid -> if (visited.add(sid)) queue.add(sid) }
            }
        }

        // Priority 3: Any people lacking Ancestry/FamilySearch external links
        if (chosenIds.size < limit) {
            db.rawQuery(
                """
                SELECT p.id FROM people p
                WHERE NOT EXISTS (
                    SELECT 1 FROM external_links el
                    WHERE el.entity_type = 'person' AND el.entity_id = p.id
                      AND el.provider IN ('ancestry', 'familysearch')
                )
                ORDER BY COALESCE(p.birth_year, 1850) DESC, p.updated_at DESC
                LIMIT ?
                """.trimIndent(),
                arrayOf((limit * 3).toString()),
            ).use { c ->
                while (c.moveToNext() && chosenIds.size < limit) consider(c.getString(0))
            }
        }

        return chosenIds.mapNotNull(::getPersonDetail)
    }

    /**
     * Commits validated PC mailbox findings into the Review inbox inside a single transaction.
     * Callers should ONLY purge files from the shared Drive folder after this returns cleanly.
     */
    fun ingestValidatedMailboxResults(report: ValidationReport): SyncImportSummary {
        var proposalsQueued = 0
        var mediaSaved = 0
        val now = System.currentTimeMillis()
        db.beginTransactionNonExclusive()
        try {
            for (finding in report.accepted) {
                var stagedImagePath = finding.proposal.capturedImagePath
                if (finding.mediaBytes != null && finding.mediaBytes.isNotEmpty()) {
                    val (savedPath, _) = storeCapturedMediaBytes(
                        bytes = finding.mediaBytes,
                        preferredFileName = finding.mediaFileName.ifBlank { "pc_media.jpg" },
                    )
                    stagedImagePath = savedPath
                    mediaSaved++
                }
                val finalProposal = finding.proposal.copy(capturedImagePath = stagedImagePath)
                if (insertProposalIfNew(finalProposal)) {
                    proposalsQueued++
                }
            }
            updateSyncJobStatus(
                batchId = report.batchId,
                status = "INGESTED",
                summary = "Staged $proposalsQueued finding(s) for Review (${report.rejectedReasons.size} filtered)",
            )
            setMeta("last_pc_sync_at", now.toString())
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return SyncImportSummary(
            mediaAdded = mediaSaved,
            proposalsQueued = proposalsQueued,
            findingsRejected = report.rejectedReasons.size,
        )
    }

    /**
     * Non-destructively merges a RootsMagic `.dr5sync.zip` bulk delta sync bundle into the local SQLite database.
     * Never overwrites user-locked fields (`people.locked_fields`) or `USER_UPLOAD` primary photos.
     * Any locked-field disagreement is queued as a `CONFLICT` proposal in Review instead of overwriting.
     */
    fun importSyncBundle(inputStream: InputStream): SyncImportSummary {
        val parsed = GenealogyMailboxCodec.parseSyncBundle(inputStream)
        val extIdToLocalId = LinkedHashMap<String, String>()
        var peopleUpdated = 0
        var peopleInserted = 0
        var familiesUpserted = 0
        var linksUpserted = 0
        var sourcesUpserted = 0
        var mediaAdded = 0
        var mediaDeduped = 0
        var proposalsQueued = 0
        val now = System.currentTimeMillis()

        db.beginTransactionNonExclusive()
        try {
            for (rec in parsed.people) {
                // 1. Resolve existing person by external link, GEDCOM ID, or exact name + birth year
                var localId: String? = null
                for (link in rec.externalLinks) {
                    val found = findEntityByExternalId(link.provider, link.externalId, "person")
                    if (found != null && getPerson(found) != null) {
                        localId = found
                        break
                    }
                }
                if (localId == null && getPerson(rec.person.id) != null) {
                    localId = rec.person.id
                }
                if (localId == null) {
                    val byName = findExistingPersonForLink(
                        givenName = rec.person.givenName,
                        surname = rec.person.surname,
                        birthYear = rec.person.birthYear,
                        excludeId = "",
                    )
                    if (byName != null) localId = byName.id
                }

                val targetId: String
                if (localId != null) {
                    targetId = localId
                    val existing = getPerson(targetId)!!
                    val outcome = GenealogyConflictGuard.mergeExternalPerson(existing, rec.person)
                    if (outcome.changed) {
                        updatePerson(
                            person = outcome.merged,
                            vitalAttribution = ExternalProvider.displayName(rec.externalProvider),
                            lockEditedFields = false,
                        )
                        peopleUpdated++
                    }
                    if (outcome.lockedConflicts.isNotEmpty()) {
                        val diffDesc = outcome.lockedConflicts.entries.joinToString("\n") { (field, pair) ->
                            "• $field: Your edit '${pair.first}' vs ${ExternalProvider.displayName(rec.externalProvider)} '${pair.second}'"
                        }
                        val conflictProp = GenealogyProposal(
                            id = "sync-conflict:${parsed.batchId}:$targetId:${outcome.lockedConflicts.keys.sorted().joinToString(",")}",
                            kind = ProposalKind.CONFLICT,
                            personId = targetId,
                            personName = "${existing.fullName} (${existing.lifespanLabel})",
                            confidence = 85,
                            sourceName = "${ExternalProvider.displayName(rec.externalProvider)} Sync",
                            headline = "Protected edit differs from ${ExternalProvider.displayName(rec.externalProvider)}",
                            reasoning = "DraftingRoom5 kept your locked edits:\n$diffDesc",
                            createdAtMillis = now,
                        )
                        if (insertProposalIfNew(conflictProp)) proposalsQueued++
                    }
                } else {
                    val inserted = insertPerson(
                        person = rec.person.copy(id = if (getPerson(rec.person.id) == null) rec.person.id else ""),
                        birthAttribution = ExternalProvider.displayName(rec.externalProvider),
                    )
                    targetId = inserted.id
                    peopleInserted++
                }
                extIdToLocalId[rec.externalId] = targetId

                // 2. External identity links
                rec.externalLinks.forEach { link ->
                    upsertExternalLink(link.copy(entityId = targetId, lastSyncedAtMillis = now))
                    linksUpserted++
                }

                // 3. Events (deduplicated by external_key or tag+date+place)
                val existingKeys = HashSet<String>()
                db.rawQuery("SELECT external_key, tag, date_raw, place FROM events WHERE person_id = ?", arrayOf(targetId)).use { ec ->
                    while (ec.moveToNext()) {
                        ec.getString(0)?.takeIf { it.isNotBlank() }?.let(existingKeys::add)
                        existingKeys.add("${ec.getString(1)}|${ec.getString(2)}|${ec.getString(3)}".lowercase(Locale.ROOT))
                    }
                }
                rec.events.forEach { ev ->
                    val fallbackKey = "${ev.tag}|${ev.dateRaw}|${ev.place}".lowercase(Locale.ROOT)
                    if (ev.externalKey !in existingKeys && fallbackKey !in existingKeys) {
                        db.insert("events", null, ContentValues().apply {
                            put("person_id", targetId)
                            putNull("family_id")
                            put("tag", ev.tag)
                            put("label", ev.label)
                            put("date_raw", ev.dateRaw)
                            putNullableInt("year", ev.year)
                            putNullableInt("month", ev.month)
                            putNullableInt("day", ev.day)
                            put("place", ev.place)
                            put("description", ev.description)
                            put("attribution", ev.attribution)
                            put("source_id", ev.sourceId)
                            put("external_key", ev.externalKey)
                        })
                        existingKeys.add(ev.externalKey)
                        existingKeys.add(fallbackKey)
                    }
                }

                // 4. Notes (never overwrite or delete existing notes; only append distinct text)
                val existingNotes = HashSet<String>()
                db.rawQuery("SELECT text FROM notes WHERE owner_id = ?", arrayOf(targetId)).use { nc ->
                    while (nc.moveToNext()) existingNotes.add(nc.getString(0).trim().lowercase(Locale.ROOT))
                }
                rec.notes.forEach { note ->
                    val norm = note.text.trim().lowercase(Locale.ROOT)
                    if (norm.isNotEmpty() && norm !in existingNotes) {
                        addNote(targetId, note.text, attribution = note.attribution)
                        existingNotes.add(norm)
                    }
                }

                // 5. Citations & sources
                rec.sources.forEach { (src, detail) ->
                    val savedSrc = upsertSource(src)
                    linkSourceToPerson(targetId, savedSrc.id, detail)
                    sourcesUpserted++
                }

                // 6. Media (SHA-256 deduplicated, never clobbering USER_UPLOAD primary photo)
                val targetPerson = getPerson(targetId)
                rec.mediaRefs.forEach { mref ->
                    val bytes = mref.sha256.takeIf { it.isNotBlank() }?.let { parsed.mediaBytesBySha256[it] }
                    val (localPath, sha) = if (bytes != null) {
                        storeCapturedMediaBytes(bytes, mref.fileName.ifBlank { "rm_media.jpg" })
                    } else {
                        "" to mref.sha256
                    }
                    val fileName = if (localPath.isNotBlank()) File(localPath).name else mref.fileName
                    val wantPrimary = mref.isPrimary &&
                        targetPerson != null &&
                        targetPerson.primaryPhotoLocalPath.isBlank() &&
                        LockablePersonField.PRIMARY_PHOTO !in targetPerson.lockedFields &&
                        !hasUserUploadPrimaryPhoto(targetId)
                    val insertedMedia = addMedia(
                        GenealogyMedia(
                            ownerId = targetId,
                            filePath = if (fileName.isNotBlank()) "media/$fileName" else "",
                            fileName = fileName,
                            title = mref.title.ifBlank { fileName },
                            note = mref.note,
                            isPrimary = wantPrimary,
                            localCachedPath = localPath,
                            sourceUrl = mref.sourceUrl,
                            sha256Hash = sha,
                            sourceType = MediaSourceType.ROOTSMAGIC_SYNC,
                            createdAtMillis = now,
                        ),
                    )
                    if (insertedMedia) {
                        mediaAdded++
                        if (wantPrimary && localPath.isNotBlank() && targetPerson != null) {
                            updatePerson(
                                targetPerson.copy(primaryPhotoFileName = fileName, primaryPhotoLocalPath = localPath),
                                lockEditedFields = false,
                            )
                        }
                    } else {
                        mediaDeduped++
                    }
                }
            }

            // 7. Families
            for (fam in parsed.families) {
                val husbId = fam.husbandExternalId?.let { extIdToLocalId[it] ?: findEntityByExternalId(parsed.provider, it, "person") }
                val wifeId = fam.wifeExternalId?.let { extIdToLocalId[it] ?: findEntityByExternalId(parsed.provider, it, "person") }
                val childIds = fam.childExternalIds.mapNotNull { extIdToLocalId[it] ?: findEntityByExternalId(parsed.provider, it, "person") }
                if (husbId == null && wifeId == null && childIds.isEmpty()) continue

                val existingFamId = findEntityByExternalId(parsed.provider, fam.externalId, "family")
                    ?: if (husbId != null && wifeId != null) {
                        db.rawQuery(
                            "SELECT id FROM families WHERE (husband_id = ? AND wife_id = ?) OR (husband_id = ? AND wife_id = ?) LIMIT 1",
                            arrayOf(husbId, wifeId, wifeId, husbId),
                        ).use { c -> if (c.moveToFirst()) c.getString(0) else null }
                    } else null

                val mp = parseGedcomDate(fam.marriageDate)
                val targetFamId = existingFamId ?: newId("F")
                if (existingFamId == null) {
                    db.insert("families", null, ContentValues().apply {
                        put("id", targetFamId)
                        put("husband_id", husbId)
                        put("wife_id", wifeId)
                        put("marriage_date", fam.marriageDate)
                        putNullableInt("marriage_year", mp.year)
                        putNullableInt("marriage_month", mp.month)
                        putNullableInt("marriage_day", mp.day)
                        put("marriage_place", fam.marriagePlace)
                        put("divorced", if (fam.divorced) 1 else 0)
                        put("divorce_date", fam.divorceDate)
                        put("marriage_attribution", ExternalProvider.displayName(parsed.provider))
                    })
                } else if (fam.marriageDate.isNotBlank() || fam.marriagePlace.isNotBlank()) {
                    db.rawQuery("SELECT marriage_date, marriage_place FROM families WHERE id = ?", arrayOf(targetFamId)).use { fc ->
                        if (fc.moveToFirst()) {
                            val curDate = fc.getString(0).orEmpty()
                            val curPlace = fc.getString(1).orEmpty()
                            if ((curDate.isBlank() && fam.marriageDate.isNotBlank()) || (curPlace.isBlank() && fam.marriagePlace.isNotBlank())) {
                                db.update(
                                    "families",
                                    ContentValues().apply {
                                        if (curDate.isBlank() && fam.marriageDate.isNotBlank()) {
                                            put("marriage_date", fam.marriageDate)
                                            putNullableInt("marriage_year", mp.year)
                                            putNullableInt("marriage_month", mp.month)
                                            putNullableInt("marriage_day", mp.day)
                                        }
                                        if (curPlace.isBlank() && fam.marriagePlace.isNotBlank()) {
                                            put("marriage_place", fam.marriagePlace)
                                        }
                                    },
                                    "id = ?",
                                    arrayOf(targetFamId),
                                )
                            }
                        }
                    }
                }
                childIds.forEachIndexed { idx, cid ->
                    db.insertWithOnConflict(
                        "family_children",
                        null,
                        ContentValues().apply {
                            put("family_id", targetFamId)
                            put("child_id", cid)
                            put("position", idx)
                        },
                        SQLiteDatabase.CONFLICT_IGNORE,
                    )
                }
                upsertExternalLink(
                    ExternalLink(
                        entityType = "family",
                        entityId = targetFamId,
                        provider = parsed.provider,
                        externalId = fam.externalId,
                        lastSyncedAtMillis = now,
                    ),
                )
                familiesUpserted++
            }

            recordSyncJob(
                SyncJobRecord(
                    batchId = parsed.batchId,
                    direction = "inbound_bulk_sync",
                    status = "INGESTED",
                    summary = "Updated $peopleUpdated, inserted $peopleInserted, $mediaAdded media ($mediaDeduped deduped)",
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        markGenealogyDirty()
        return SyncImportSummary(
            peopleUpdated = peopleUpdated,
            peopleInserted = peopleInserted,
            familiesUpserted = familiesUpserted,
            linksUpserted = linksUpserted,
            sourcesUpserted = sourcesUpserted,
            mediaAdded = mediaAdded,
            mediaDeduplicated = mediaDeduped,
            proposalsQueued = proposalsQueued,
        )
    }

    /**
     * Attaches a WebView clip (record citation, external link, and authenticated image bytes)
     * to a person — either immediately (respecting locked fields) or staged into the Review inbox.
     */
    fun attachWebViewClip(
        personId: String,
        payload: WebViewClipPayload,
        applyFieldsImmediately: Boolean = true,
    ): String {
        val person = getPerson(personId) ?: error("Person not found.")
        val now = System.currentTimeMillis()
        val provider = payload.provider.ifBlank { ExternalProvider.WEB }.lowercase(Locale.ROOT)
        val cleanTitle = payload.title.trim().ifBlank { "${ExternalProvider.displayName(provider)} Clip" }

        // Decode authenticated image bytes fetched inside WebView (no external hotlinking)
        val imageBytes = payload.imageBase64.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching {
                val cleanB64 = raw.substringAfter("base64,", raw)
                android.util.Base64.decode(cleanB64, android.util.Base64.DEFAULT)
            }.getOrNull()
        }
        val imageExt = when {
            payload.imageMimeType.contains("png", ignoreCase = true) -> "png"
            payload.imageMimeType.contains("webp", ignoreCase = true) -> "webp"
            else -> "jpg"
        }
        val savedImagePair = imageBytes?.takeIf { it.isNotEmpty() }?.let { bytes ->
            storeCapturedMediaBytes(bytes, "clip_${provider}.$imageExt")
        }

        if (!applyFieldsImmediately) {
            val proposed = JSONObject().apply {
                if (payload.birthDate.isNotBlank()) put("birthDate", payload.birthDate.trim())
                if (payload.birthPlace.isNotBlank()) put("birthPlace", payload.birthPlace.trim())
                if (payload.deathDate.isNotBlank()) put("deathDate", payload.deathDate.trim())
                if (payload.deathPlace.isNotBlank()) put("deathPlace", payload.deathPlace.trim())
                if (payload.marriageDate.isNotBlank()) put("marriageDate", payload.marriageDate.trim())
                if (payload.marriagePlace.isNotBlank()) put("marriagePlace", payload.marriagePlace.trim())
                put("_sourceProvider", provider)
                put("_sourceTitle", cleanTitle)
                put("_citationText", payload.citationText.trim())
                if (payload.externalId.isNotBlank()) {
                    put(
                        "_externalLinks",
                        JSONArray().put(
                            JSONObject()
                                .put("provider", provider)
                                .put("externalId", payload.externalId.trim())
                                .put("url", payload.url.trim()),
                        ),
                    )
                }
            }
            val prop = GenealogyProposal(
                id = "clip:$personId:${GenealogyHashUtil.sha256Hex("${payload.url}|$cleanTitle".toByteArray()).take(10)}",
                kind = ProposalKind.EVIDENCE,
                personId = person.id,
                personName = "${person.fullName} (${person.lifespanLabel})",
                confidence = 92,
                sourceName = "${ExternalProvider.displayName(provider)} Clip",
                sourceUrl = payload.url.trim(),
                headline = cleanTitle,
                reasoning = payload.citationText.trim().ifBlank { "Clipped from ${ExternalProvider.displayName(provider)}." },
                proposedChangesJson = proposed.toString(),
                capturedImagePath = savedImagePair?.first.orEmpty(),
                createdAtMillis = now,
            )
            insertProposalIfNew(prop)
            return "Queued '$cleanTitle' in Review for ${person.fullName}."
        }

        val savedSource = upsertSource(
            GenealogySourceRecord(
                id = "",
                title = cleanTitle,
                publication = ExternalProvider.displayName(provider),
                url = payload.url.trim(),
                excerpt = payload.citationText.trim(),
                capturedAtMillis = now,
                provider = provider,
                rawJson = payload.rawJson.ifBlank { "{}" },
            ),
        )
        linkSourceToPerson(personId, savedSource.id, cleanTitle)

        if (payload.externalId.isNotBlank()) {
            upsertExternalLink(
                ExternalLink(
                    entityType = "person",
                    entityId = personId,
                    provider = provider,
                    externalId = payload.externalId.trim(),
                    externalUrl = payload.url.trim(),
                    rawPayloadJson = payload.rawJson.ifBlank { "{}" },
                    lastSyncedAtMillis = now,
                ),
            )
        }

        // Fill only blank, non-locked vital fields from clip
        val bp = parseGedcomDate(payload.birthDate)
        val dp = parseGedcomDate(payload.deathDate)
        val incoming = person.copy(
            birthDate = payload.birthDate.trim().ifBlank { person.birthDate },
            birthYear = bp.year ?: person.birthYear,
            birthMonth = bp.month ?: person.birthMonth,
            birthDay = bp.day ?: person.birthDay,
            birthPlace = payload.birthPlace.trim().ifBlank { person.birthPlace },
            deathDate = payload.deathDate.trim().ifBlank { person.deathDate },
            deathYear = dp.year ?: person.deathYear,
            deathMonth = dp.month ?: person.deathMonth,
            deathDay = dp.day ?: person.deathDay,
            deathPlace = payload.deathPlace.trim().ifBlank { person.deathPlace },
        )
        val mergeOutcome = GenealogyConflictGuard.mergeExternalPerson(person, incoming)
        var latestPerson = person
        if (mergeOutcome.changed) {
            updatePerson(
                person = mergeOutcome.merged,
                vitalAttribution = cleanTitle,
                vitalSourceId = savedSource.id,
                lockEditedFields = false,
            )
            latestPerson = mergeOutcome.merged
        }

        if (savedImagePair != null) {
            val (localPath, sha) = savedImagePair
            val fileName = File(localPath).name
            val canSetPrimary = latestPerson.primaryPhotoLocalPath.isBlank() &&
                LockablePersonField.PRIMARY_PHOTO !in latestPerson.lockedFields &&
                !hasUserUploadPrimaryPhoto(personId)
            addMedia(
                GenealogyMedia(
                    ownerId = personId,
                    filePath = "media/$fileName",
                    fileName = fileName,
                    title = cleanTitle,
                    note = payload.citationText.trim(),
                    isPrimary = canSetPrimary,
                    localCachedPath = localPath,
                    sourceUrl = payload.imageSourceUrl.ifBlank { payload.url },
                    sha256Hash = sha,
                    sourceType = MediaSourceType.WEBVIEW_CLIP,
                    createdAtMillis = now,
                ),
            )
            if (canSetPrimary) {
                updatePerson(
                    latestPerson.copy(primaryPhotoFileName = fileName, primaryPhotoLocalPath = localPath),
                    lockEditedFields = false,
                )
            }
        }
        return "Attached '$cleanTitle' to ${person.fullName}."
    }

    private fun buildSidecarMetadataJson(): String {
        val lockedByPerson = LinkedHashMap<String, Set<String>>()
        db.rawQuery("SELECT id, locked_fields FROM people WHERE locked_fields != ''", null).use { c ->
            while (c.moveToNext()) {
                val fields = decodeLockedFields(c.getString(1))
                if (fields.isNotEmpty()) lockedByPerson[c.getString(0)] = fields
            }
        }
        val allLinks = mutableListOf<ExternalLink>()
        db.rawQuery(
            "SELECT id, entity_type, entity_id, provider, external_id, external_url, raw_payload_json, last_synced_at FROM external_links",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                allLinks.add(
                    ExternalLink(
                        id = c.getLong(0),
                        entityType = c.getString(1),
                        entityId = c.getString(2),
                        provider = c.getString(3),
                        externalId = c.getString(4),
                        externalUrl = c.getString(5),
                        rawPayloadJson = c.getString(6),
                        lastSyncedAtMillis = c.getLong(7),
                    ),
                )
            }
        }
        val mediaProv = mutableListOf<GenealogyMedia>()
        db.rawQuery(
            "SELECT * FROM media WHERE sha256_hash != '' OR source_type != 'gedcom_import'",
            null,
        ).use { c ->
            while (c.moveToNext()) mediaProv.add(c.toMedia())
        }
        return GenealogyMailboxCodec.encodeSidecarMetadata(lockedByPerson, allLinks, mediaProv)
    }

    // --- Cursor mapping helpers ---

    private fun Cursor.toPerson(): GenealogyPerson {
        val lockedIdx = getColumnIndex("locked_fields")
        return GenealogyPerson(
            id = getString(0),
            fullName = getString(1),
            givenName = getString(2),
            surname = getString(3),
            suffix = getString(4),
            aka = getString(5),
            sex = getString(6),
            birthDate = getString(7),
            birthYear = if (isNull(8)) null else getInt(8),
            birthMonth = if (isNull(9)) null else getInt(9),
            birthDay = if (isNull(10)) null else getInt(10),
            birthPlace = getString(11),
            deathDate = getString(12),
            deathYear = if (isNull(13)) null else getInt(13),
            deathMonth = if (isNull(14)) null else getInt(14),
            deathDay = if (isNull(15)) null else getInt(15),
            deathPlace = getString(16),
            burialDate = getString(17),
            burialPlace = getString(18),
            primaryPhotoFileName = getString(19),
            primaryPhotoLocalPath = getString(20),
            updatedAtMillis = getLong(21),
            lockedFields = if (lockedIdx >= 0 && !isNull(lockedIdx)) decodeLockedFields(getString(lockedIdx)) else emptySet(),
        )
    }

    private fun Cursor.toFamily(childIds: List<String>) = GenealogyFamily(
        id = getString(0),
        husbandId = if (isNull(1)) null else getString(1),
        wifeId = if (isNull(2)) null else getString(2),
        marriageDate = getString(3),
        marriageYear = if (isNull(4)) null else getInt(4),
        marriageMonth = if (isNull(5)) null else getInt(5),
        marriageDay = if (isNull(6)) null else getInt(6),
        marriagePlace = getString(7),
        marriageAttribution = if (columnCount > 10 && !isNull(10)) getString(10) else "",
        marriageSourceId = if (columnCount > 11 && !isNull(11)) getString(11) else "",
        divorced = getInt(8) != 0,
        divorceDate = getString(9),
        childIds = childIds,
    )

    private fun Cursor.toEvent(): GenealogyEvent {
        val extKeyIdx = getColumnIndex("external_key")
        return GenealogyEvent(
            id = getLong(0),
            personId = if (isNull(1)) null else getString(1),
            familyId = if (isNull(2)) null else getString(2),
            tag = getString(3),
            label = getString(4),
            dateRaw = getString(5),
            year = if (isNull(6)) null else getInt(6),
            month = if (isNull(7)) null else getInt(7),
            day = if (isNull(8)) null else getInt(8),
            place = getString(9),
            description = getString(10),
            attribution = if (columnCount > 11 && !isNull(11)) getString(11) else "",
            sourceId = if (columnCount > 12 && !isNull(12)) getString(12) else "",
            externalKey = if (extKeyIdx >= 0 && !isNull(extKeyIdx)) getString(extKeyIdx) else "",
        )
    }

    private fun Cursor.toNote() = GenealogyNote(
        id = getLong(0),
        ownerId = getString(1),
        text = getString(2),
        attribution = if (columnCount > 3 && !isNull(3)) getString(3) else "",
        sourceId = if (columnCount > 4 && !isNull(4)) getString(4) else "",
    )

    private fun Cursor.toMedia(): GenealogyMedia {
        val shaIdx = getColumnIndex("sha256_hash")
        val srcTypeIdx = getColumnIndex("source_type")
        val createdIdx = getColumnIndex("created_at")
        return GenealogyMedia(
            id = getLong(0),
            ownerId = getString(1),
            filePath = getString(2),
            fileName = getString(3),
            title = getString(4),
            note = getString(5),
            isPrimary = getInt(6) != 0,
            localCachedPath = getString(7),
            sourceUrl = getString(8),
            sha256Hash = if (shaIdx >= 0 && !isNull(shaIdx)) getString(shaIdx) else "",
            sourceType = if (srcTypeIdx >= 0 && !isNull(srcTypeIdx)) getString(srcTypeIdx) else MediaSourceType.GEDCOM_IMPORT,
            createdAtMillis = if (createdIdx >= 0 && !isNull(createdIdx)) getLong(createdIdx) else 0L,
        )
    }

    private fun Cursor.toProposal() = GenealogyProposal(
        id = getString(0),
        kind = runCatching { ProposalKind.valueOf(getString(1)) }.getOrDefault(ProposalKind.EVIDENCE),
        status = runCatching { ProposalStatus.valueOf(getString(2)) }.getOrDefault(ProposalStatus.PENDING),
        personId = getString(3),
        personName = getString(4),
        secondaryPersonId = if (isNull(5)) null else getString(5),
        secondaryPersonName = if (isNull(6)) null else getString(6),
        confidence = getInt(7),
        sourceName = getString(8),
        sourceUrl = getString(9),
        headline = getString(10),
        reasoning = getString(11),
        proposedChangesJson = getString(12),
        capturedImagePath = getString(13),
        createdAtMillis = getLong(14),
    )

    // --- Daily AI Family Stories ---

    internal data class StoryCandidate(
        val person: GenealogyPerson,
        val relationshipLabel: String,
        val notes: List<String>,
        val events: List<GenealogyEvent>,
        val spouses: List<String>,
        val childCount: Int,
    )

    fun getDailyStories(limit: Int = 60): List<DailyFamilyStory> {
        val out = mutableListOf<DailyFamilyStory>()
        db.rawQuery(
            "SELECT id, story_date, person_id, person_name, relationship_label, headline, summary, highlight_fact, used_gemini, created_at FROM daily_stories ORDER BY created_at DESC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c ->
            while (c.moveToNext()) out.add(c.toDailyStory())
        }
        return out
    }

    fun getStoryForDate(dateIso: String): DailyFamilyStory? =
        db.rawQuery(
            "SELECT id, story_date, person_id, person_name, relationship_label, headline, summary, highlight_fact, used_gemini, created_at FROM daily_stories WHERE story_date = ? ORDER BY created_at DESC LIMIT 1",
            arrayOf(dateIso),
        ).use { c -> if (c.moveToFirst()) c.toDailyStory() else null }

    fun insertDailyStory(story: DailyFamilyStory) {
        db.insertWithOnConflict(
            "daily_stories",
            null,
            ContentValues().apply {
                put("id", story.id)
                put("story_date", story.storyDate)
                put("person_id", story.personId)
                put("person_name", story.personName)
                put("relationship_label", story.relationshipLabel)
                put("headline", story.headline)
                put("summary", story.summary)
                put("highlight_fact", story.highlightFact)
                put("used_gemini", if (story.usedGemini) 1 else 0)
                put("created_at", story.createdAtMillis)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun deleteDailyStory(storyId: String) {
        db.delete("daily_stories", "id = ?", arrayOf(storyId))
    }

    fun pickRichStoryCandidate(excludePersonIds: Set<String> = emptySet()): StoryCandidate? {
        val homeId = getMeta("home_person_id")
        val storyKeywords = listOf(
            "war", "civil", "revolution", "soldier", "military", "regiment", "cavalry", "infantry",
            "immigra", "ship", "voyage", "pioneer", "frontier", "wagon", "homestead", "settled",
            "church", "minister", "preacher", "doctor", "sheriff", "mayor", "judge", "teacher",
            "railroad", "farm", "newspaper", "obituary", "twin", "native", "cherokee", "captain",
            "colonel", "inventor", "college", "medal", "traveled", "moved", "married", "cemetery",
        )

        fun isUsefulNote(text: String): Boolean {
            val trimmed = text.trim()
            if (trimmed.length < 40) return false
            val lower = trimmed.lowercase(Locale.ROOT)
            if (lower.startsWith("http://") || lower.startsWith("https://")) return false
            if (lower.contains("ancestry family trees") && trimmed.length < 140) return false
            return true
        }

        fun scorePerson(person: GenealogyPerson, notes: List<String>, gen: Int): Int {
            val usefulNotes = notes.filter(::isUsefulNote)
            val totalNoteChars = usefulNotes.sumOf { it.length }.coerceAtMost(1600)
            val combinedLower = usefulNotes.joinToString(" ").lowercase(Locale.ROOT)
            val keywordHits = storyKeywords.count { combinedLower.contains(it) }.coerceAtMost(8)
            var score = (totalNoteChars / 12) + (keywordHits * 14)
            if (usefulNotes.isNotEmpty()) score += 45
            if (person.birthPlace.isNotBlank() && person.deathPlace.isNotBlank() &&
                !person.birthPlace.equals(person.deathPlace, ignoreCase = true)
            ) {
                score += 18
            }
            if (person.birthYear != null && person.deathYear != null) score += 8
            score += when (gen) {
                in 2..6 -> 16
                1, 7, 8, 9 -> 8
                else -> 0
            }
            return score
        }

        fun loadNotesFor(personId: String): List<String> {
            val list = mutableListOf<String>()
            db.rawQuery("SELECT text FROM notes WHERE owner_id = ?", arrayOf(personId)).use { c ->
                while (c.moveToNext()) list.add(c.getString(0))
            }
            return list
        }

        fun buildCandidate(person: GenealogyPerson, relationshipLabel: String, notes: List<String>): StoryCandidate {
            val detail = getPersonDetail(person.id)
            val events = detail?.events.orEmpty()
            val spouses = detail?.spouseGroups?.mapNotNull { it.spouse?.fullName }.orEmpty()
            val childCount = detail?.spouseGroups?.flatMap { it.children }?.distinctBy { it.id }?.size ?: 0
            return StoryCandidate(
                person = person,
                relationshipLabel = relationshipLabel,
                notes = notes,
                events = events,
                spouses = spouses,
                childCount = childCount,
            )
        }

        data class ScoredPick(val person: GenealogyPerson, val relLabel: String, val notes: List<String>, val score: Int)
        val directPicks = mutableListOf<ScoredPick>()

        if (homeId != null) {
            val closeMap = buildCloseRelativesMap(homeId)
            // Expand direct ancestors up to 9 generations so rich 4th–8th great-grandparents are included too.
            data class AncNode(val id: String, val gen: Int, val side: String)
            val visited = HashSet<String>().apply { add(homeId) }
            val queue = ArrayDeque<AncNode>()
            getParentRoles(homeId).forEach { (pid, role) ->
                if (visited.add(pid)) {
                    queue.add(AncNode(pid, 1, if (role == "FATHER") "Paternal" else "Maternal"))
                }
            }
            val directList = mutableListOf<Triple<String, Int, String>>()
            while (queue.isNotEmpty() && directList.size < 550) {
                val cur = queue.removeFirst()
                val rel = closeMap[cur.id]?.second ?: run {
                    val person = getPerson(cur.id)
                    val base = if (person?.sex == "F") "Grandmother" else if (person?.sex == "M") "Grandfather" else "Grandparent"
                    val g = cur.gen - 2
                    val ord = when {
                        g <= 1 -> ""
                        g % 100 in 11..13 -> "${g}th "
                        g % 10 == 1 -> "${g}st "
                        g % 10 == 2 -> "${g}nd "
                        g % 10 == 3 -> "${g}rd "
                        else -> "${g}th "
                    }
                    when (cur.gen) {
                        1 -> if (person?.sex == "F") "Mother" else "Father"
                        2 -> "${cur.side} $base"
                        else -> "${cur.side} ${ord}Great-$base".trim()
                    }
                }
                directList.add(Triple(cur.id, cur.gen, rel))
                if (cur.gen < 9) {
                    getParentRoles(cur.id).forEach { (pid, _) ->
                        if (visited.add(pid)) queue.add(AncNode(pid, cur.gen + 1, cur.side))
                    }
                }
            }
            for ((pid, gen, relLabel) in directList) {
                if (pid == homeId || pid in excludePersonIds) continue
                val person = getPerson(pid) ?: continue
                val notes = loadNotesFor(pid)
                val score = scorePerson(person, notes, gen)
                if (score > 0) directPicks.add(ScoredPick(person, relLabel, notes, score))
            }
        }

        val richDirect = directPicks.filter { it.score >= 55 }.sortedByDescending { it.score }
        if (richDirect.isNotEmpty()) {
            val pool = richDirect.take(8)
            val chosen = pool[(System.currentTimeMillis().toInt().ushr(1)) % pool.size]
            return buildCandidate(chosen.person, chosen.relLabel, chosen.notes)
        }

        // Fall back to extended relatives who have rich biography notes in the tree
        val extendedIds = mutableListOf<String>()
        db.rawQuery(
            "SELECT owner_id, SUM(LENGTH(text)) AS total_len FROM notes WHERE LENGTH(text) >= 100 GROUP BY owner_id ORDER BY total_len DESC LIMIT 60",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val oid = c.getString(0)
                if (oid != homeId && oid !in excludePersonIds) extendedIds.add(oid)
            }
        }
        val extendedPicks = extendedIds.mapNotNull { pid ->
            val person = getPerson(pid) ?: return@mapNotNull null
            val notes = loadNotesFor(pid)
            val score = scorePerson(person, notes, gen = 0)
            if (score < 45) return@mapNotNull null
            val relLabel = findRelationshipToHome(pid)?.label ?: "Family Member"
            ScoredPick(person, relLabel, notes, score)
        }.sortedByDescending { it.score }

        val best = extendedPicks.take(6).let { pool ->
            if (pool.isNotEmpty()) pool[(System.currentTimeMillis().toInt().ushr(1)) % pool.size]
            else directPicks.maxByOrNull { it.score }
        }
        return best?.let { buildCandidate(it.person, it.relLabel, it.notes) }
    }

    private fun Cursor.toDailyStory() = DailyFamilyStory(
        id = getString(0),
        storyDate = getString(1),
        personId = getString(2),
        personName = getString(3),
        relationshipLabel = getString(4),
        headline = getString(5),
        summary = getString(6),
        highlightFact = getString(7),
        usedGemini = getInt(8) != 0,
        createdAtMillis = getLong(9),
    )

    private fun ContentValues.putNullableInt(key: String, value: Int?) {
        if (value == null) putNull(key) else put(key, value)
    }

    private fun bindNullableInt(stmt: android.database.sqlite.SQLiteStatement, index: Int, value: Int?) {
        if (value == null) stmt.bindNull(index) else stmt.bindLong(index, value.toLong())
    }

    private fun bindNullableString(stmt: android.database.sqlite.SQLiteStatement, index: Int, value: String?) {
        if (value == null) stmt.bindNull(index) else stmt.bindString(index, value)
    }
}
