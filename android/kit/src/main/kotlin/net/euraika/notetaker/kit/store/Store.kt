package net.euraika.notetaker.kit.store

import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/**
 * The phone's copy of the desktop's meetings, plus what only the phone has: edits not yet sent and meetings recorded
 * here. Filled from `pull` pages; nothing in it is the source of truth except pending ops and local recordings.
 *
 * Concurrency: not thread-safe. Create it on one thread (or a single-threaded dispatcher) and use it only there. Every
 * write is one SQLite transaction, so a crash leaves a whole page or none.
 *
 * Reads hide database errors as empty results (as the iPhone's `try?` does); writes throw them.
 *
 * @param home the app's files folder: a recording's audio inside it is kept relative to it.
 */
class Store(val db: SqlDatabase, val home: File) {
    /** Ids and counts only, never note text. The app points it at its log; tests replace it. */
    var log: (String) -> Unit = {}

    init {
        migrate()
    }

    private fun migrate() {
        // no stored data to carry over before 1.0: version 0 is a new file
        val version = db.query("PRAGMA user_version").firstOrNull()?.firstOrNull()?.long ?: 0
        // a file from a newer build (the app went back a version): reading it as this one could lose data
        if (version > SCHEMA_VERSION) throw DatabaseException(14, "store version $version is newer than this app")
        if (version != 0L) return
        db.transaction {
            for (sql in listOf(
                "CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
                // source: 'desktop' once the desktop sent it, 'phone' for a recording only the phone has so far
                """
                CREATE TABLE meetings (id TEXT PRIMARY KEY, title TEXT NOT NULL, started_at INTEGER NOT NULL, ended_at INTEGER,
                  attendees TEXT NOT NULL, app TEXT, trashed_at INTEGER, language TEXT, source TEXT NOT NULL)
                """.trimIndent(),
                // mine_hash: the desktop's hash of My notes as last received, the base of the next setMine
                "CREATE TABLE notes (meeting_id TEXT PRIMARY KEY, mine TEXT NOT NULL, summary TEXT, mine_hash TEXT NOT NULL, summary_source TEXT NOT NULL)",
                "CREATE TABLE segments (meeting_id TEXT NOT NULL, idx INTEGER NOT NULL, start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL, speaker TEXT, text TEXT NOT NULL, PRIMARY KEY (meeting_id, idx))",
                // one microphone in a room; a table of its own, since a transcript can arrive before its meeting
                "CREATE TABLE one_mic (meeting_id TEXT PRIMARY KEY)",
                "CREATE TABLE folders (id TEXT PRIMARY KEY, name TEXT NOT NULL, created_at INTEGER NOT NULL)",
                "CREATE TABLE folder_members (folder_id TEXT NOT NULL, meeting_id TEXT NOT NULL, position INTEGER NOT NULL, PRIMARY KEY (folder_id, meeting_id))",
                "CREATE INDEX folder_members_meeting ON folder_members (meeting_id)",
                "CREATE TABLE people (email TEXT PRIMARY KEY, display_name TEXT)",
                // created_at: epoch ms
                "CREATE TABLE pending_ops (seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL UNIQUE, created_at INTEGER NOT NULL, kind TEXT NOT NULL, meeting_id TEXT NOT NULL, folder_id TEXT, text TEXT, title TEXT, base_hash TEXT)",
                // a setMine merged into a newer one keeps its old id and text here, in case it was already on its way
                "CREATE TABLE op_aliases (old_id TEXT PRIMARY KEY, live_id TEXT NOT NULL, text TEXT NOT NULL)",
                // uploaded_at mirrors data.uploadedAt, so SQL can ask without JSON1 (not on every Android)
                "CREATE TABLE local_recordings (id TEXT PRIMARY KEY, started_at INTEGER NOT NULL, uploaded_at INTEGER, data TEXT NOT NULL)",
                // FTS4, not FTS5: Android's SQLite is guaranteed only FTS4 (see Search.kt)
                "CREATE VIRTUAL TABLE search USING fts4 (meeting_id, title, mine, summary, transcript, notindexed=meeting_id, tokenize=unicode61)",
                "PRAGMA user_version = $SCHEMA_VERSION",
            )) db.exec(sql)
        }
    }

    // MARK: - Sync state

    /** The `since` for the next pull. */
    val cursor: Long get() = meta("cursor")?.toLongOrNull() ?: 0

    /** The desktop log these changes came from. When a pull returns another one, call [resetForNewEpoch]. */
    val epoch: String? get() = meta("epoch")

    /** Applies one pull page, and keeps its cursor (and epoch, when given) with it. */
    fun apply(changes: List<Change>, cursor: Long, epoch: String? = null) {
        db.transaction {
            val touched = LinkedHashSet<String>()
            for (change in changes) apply(change, touched)
            reindex(touched)
            setMeta("cursor", cursor.toString())
            if (epoch != null) setMeta("epoch", epoch)
        }
    }

    /**
     * The desktop's database was replaced: drop everything that came from it, and the cursor, so the next pull starts
     * from 0. Edits not yet sent and meetings recorded here stay.
     */
    fun resetForNewEpoch() {
        db.transaction {
            for (table in listOf("meetings", "notes", "segments", "one_mic", "folders", "folder_members", "people", "search")) {
                db.exec("DELETE FROM $table")
            }
            db.exec("DELETE FROM meta WHERE key IN ('cursor', 'epoch')")
            // one the computer already has stays there (its audio here is let go): it doesn't come back as a draft
            for (rec in loadRecordings()) if (rec.uploadedAt == null) writeDraft(rec)
        }
    }

    /**
     * Unpaired: everything from the desktop goes, and so do edits meant for it. Meetings recorded here stay (they may
     * exist nowhere else), as drafts again, with the edits made to them: those go to whichever computer gets them.
     */
    fun forgetDesktop() {
        db.transaction {
            db.exec("DELETE FROM meta WHERE key LIKE 'deletedAudio:%' AND substr(key, length('deletedAudio:') + 1) NOT IN ($NOT_UPLOADED)")
            db.exec("DELETE FROM pending_ops WHERE meeting_id NOT IN ($NOT_UPLOADED)")
            db.exec("DELETE FROM op_aliases WHERE live_id NOT IN (SELECT id FROM pending_ops)")
            resetForNewEpoch()
        }
    }

    /** Edits waiting for the computer that unpairing would lose (those to recordings made here stay with them). */
    fun unsentEdits(): Int = read(0) {
        (db.query("SELECT COUNT(*) FROM pending_ops WHERE meeting_id NOT IN ($NOT_UPLOADED)").firstOrNull()?.firstOrNull()?.long ?: 0).toInt()
    }

    private fun apply(change: Change, touched: MutableSet<String>) {
        val id = change.id
        if (change.undecodable) {
            // skip just this one, so one odd record can't stall sync at the same cursor forever
            log("skipped an undecodable ${change.entity} change, id $id")
            return
        }
        when (val record = change.record) {
            is Change.Record.Meeting -> {
                val r = record.r
                // every column is replaced, so REPLACE is the same as the iPhone's upsert (UPSERT needs SQLite 3.24)
                db.exec(
                    "INSERT OR REPLACE INTO meetings (id, title, started_at, ended_at, attendees, app, trashed_at, language, source) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'desktop')",
                    listOf(text(id), text(r.title ?: ""), SqlValue.Int(clampedLong(r.startedAt)), SqlValue.of(r.endedAt?.let(::clampedLong)),
                        text(attendeesJson(r.attendees ?: emptyList())), SqlValue.of(r.app), SqlValue.of(r.trashedAt?.let(::clampedLong)),
                        SqlValue.of(r.language)),
                )
                // a rename or trash made here and not yet answered is newer than this record
                applyPendingMeetingEdits(id)
                touched.add(id)
            }
            is Change.Record.Notes -> {
                val r = record.r
                val existing = db.query("SELECT summary, summary_source, mine, mine_hash FROM notes WHERE meeting_id = ?", listOf(text(id))).firstOrNull()
                // a phone draft's summary stays until the desktop has written its own
                val keepDraft = existing?.get(1)?.string == Notes.SummarySource.PhoneDraft.wire && r.summary == null
                val summary = if (keepDraft) existing!![0] else SqlValue.of(r.summary)
                val source = if (keepDraft) Notes.SummarySource.PhoneDraft else Notes.SummarySource.Desktop
                // an edit made here and not yet sent is newer than anything the desktop can have
                // a record without My notes says nothing about them: what is here stays, with its hash
                val mine = pendingMine(id) ?: r.mine ?: existing?.get(2)?.string ?: ""
                val hash = r.mineHash ?: r.mine?.let(::notesHash) ?: existing?.get(3)?.string ?: notesHash("")
                db.exec(
                    "INSERT OR REPLACE INTO notes (meeting_id, mine, summary, mine_hash, summary_source) VALUES (?, ?, ?, ?, ?)",
                    listOf(text(id), text(mine), summary, text(hash), text(source.wire)),
                )
                touched.add(id)
            }
            is Change.Record.Segments -> {
                val r = record.r
                // the desktop sends an empty transcript while it is still transcribing a phone recording: keep the draft
                if (r.segments.isEmpty() && db.query("SELECT 1 FROM local_recordings WHERE id = ?", listOf(text(id))).isNotEmpty()) return
                writeSegments(id, r.segments.map { SegmentRow(msInt(it.startMs), msInt(it.endMs), it.speaker, it.text) })
                setOneMic(id, r.oneMic ?: false)
                touched.add(id)
            }
            is Change.Record.Folder ->
                db.exec("INSERT OR REPLACE INTO folders (id, name, created_at) VALUES (?, ?, ?)",
                    listOf(text(id), text(record.r.name), SqlValue.Int(clampedLong(record.r.createdAt))))
            is Change.Record.FolderMembers -> {
                db.exec("DELETE FROM folder_members WHERE folder_id = ?", listOf(text(id)))
                record.r.meetingIds.forEachIndexed { i, m ->
                    db.exec("INSERT OR IGNORE INTO folder_members (folder_id, meeting_id, position) VALUES (?, ?, ?)", listOf(text(id), text(m), SqlValue.of(i)))
                }
            }
            is Change.Record.People ->
                db.exec("INSERT OR REPLACE INTO people (email, display_name) VALUES (?, ?)", listOf(text(id), SqlValue.of(record.r.displayName)))
            null -> {
                if (!change.deleted) return
                val arg = listOf(text(id))
                when (change.entity) {
                    "meeting" -> {
                        for (sql in listOf("DELETE FROM meetings WHERE id = ?", "DELETE FROM notes WHERE meeting_id = ?",
                            "DELETE FROM segments WHERE meeting_id = ?", "DELETE FROM one_mic WHERE meeting_id = ?",
                            "DELETE FROM folder_members WHERE meeting_id = ?")) db.exec(sql, arg)
                        touched.add(id)
                    }
                    "notes" -> {
                        db.exec("DELETE FROM notes WHERE meeting_id = ?", arg)
                        touched.add(id)
                    }
                    "segments" -> {
                        db.exec("DELETE FROM segments WHERE meeting_id = ?", arg)
                        setOneMic(id, false)
                        touched.add(id)
                    }
                    "folder" -> {
                        db.exec("DELETE FROM folders WHERE id = ?", arg)
                        db.exec("DELETE FROM folder_members WHERE folder_id = ?", arg)
                    }
                    "folderMembers" -> db.exec("DELETE FROM folder_members WHERE folder_id = ?", arg)
                    "people" -> db.exec("DELETE FROM people WHERE email = ?", arg)
                    else -> {}
                }
            }
        }
    }

    // MARK: - Reading

    val hasTrashedMeetings: Boolean
        get() = read(false) { db.query("SELECT 1 FROM meetings WHERE trashed_at IS NOT NULL LIMIT 1").isNotEmpty() }

    /** Newest first. The Trash and the active library are separate lists. */
    fun meetings(folder: String? = null, trashed: Boolean = false): List<Meeting> = read(emptyList()) {
        val join = if (folder == null) "" else "JOIN folder_members f ON f.meeting_id = m.id AND f.folder_id = ?"
        db.query(
            "SELECT $MEETING_COLUMNS FROM meetings m $join WHERE m.trashed_at IS ${if (trashed) "NOT NULL" else "NULL"} ORDER BY m.started_at DESC, m.id",
            if (folder == null) emptyList() else listOf(text(folder)),
        ).map(::meetingRow)
    }

    fun meeting(id: String): Meeting? = read(null) {
        db.query("SELECT $MEETING_COLUMNS FROM meetings m WHERE m.id = ?", listOf(text(id))).firstOrNull()?.let(::meetingRow)
    }

    fun notes(meetingId: String): Notes? = read(null) {
        db.query("SELECT mine, summary, summary_source FROM notes WHERE meeting_id = ?", listOf(text(meetingId))).firstOrNull()?.let { r ->
            Notes(meetingId, r[0].string ?: "", r[1].string, Notes.SummarySource.of(r[2].string) ?: Notes.SummarySource.Desktop)
        }
    }

    fun segments(meetingId: String): List<Segment> = read(emptyList()) {
        db.query("SELECT idx, start_ms, end_ms, speaker, text FROM segments WHERE meeting_id = ? ORDER BY idx", listOf(text(meetingId))).map {
            Segment(int(it[0]), int(it[1]), int(it[2]), it[3].string, it[4].string ?: "")
        }
    }

    /** Whether a meeting has any transcript, without reading it. */
    fun hasSegments(meetingId: String): Boolean = read(false) {
        db.query("SELECT 1 FROM segments WHERE meeting_id = ? LIMIT 1", listOf(text(meetingId))).isNotEmpty()
    }

    fun folders(): List<Folder> = read(emptyList()) {
        db.query("SELECT id, name, created_at FROM folders ORDER BY name COLLATE NOCASE, id").map {
            Folder(it[0].string ?: "", it[1].string ?: "", it[2].long ?: 0)
        }
    }

    /** The folders one meeting is in, by folder name. */
    fun folderIds(of: String): List<String> = read(emptyList()) {
        db.query(
            "SELECT f.id FROM folder_members m JOIN folders f ON f.id = m.folder_id WHERE m.meeting_id = ? ORDER BY f.name COLLATE NOCASE, f.id",
            listOf(text(of)),
        ).mapNotNull { it[0].string }
    }

    /** Every meeting's folders in one read, for the list (by folder name). */
    fun memberships(): Map<String, List<String>> = read(emptyMap()) {
        val out = LinkedHashMap<String, MutableList<String>>()
        for (r in db.query("SELECT m.meeting_id, f.id FROM folder_members m JOIN folders f ON f.id = m.folder_id ORDER BY f.name COLLATE NOCASE, f.id")) {
            val meeting = r[0].string ?: continue
            val folder = r[1].string ?: continue
            out.getOrPut(meeting) { ArrayList() }.add(folder)
        }
        out
    }

    fun people(): List<Person> = read(emptyList()) {
        db.query("SELECT email, display_name FROM people ORDER BY email").map { Person(it[0].string ?: "", it[1].string) }
    }

    private fun meetingRow(r: List<SqlValue>): Meeting = Meeting(
        id = r[0].string ?: "",
        title = r[1].string ?: "",
        startedAt = r[2].long ?: 0,
        endedAt = r[3].long,
        attendees = runCatching { EuraikaNotetakerJson.decodeFromString(ATTENDEES, r[4].string ?: "[]") }.getOrDefault(emptyList()),
        app = r[5].string,
        trashedAt = r[6].long,
        language = r[7].string,
        oneMic = r[8].long == 1L,
    )

    // MARK: - Edits made here

    /** My notes typed on the phone: shown at once, and queued for the desktop. */
    fun editMine(meetingId: String, text: String) {
        enqueue(PendingOp(Op(Op.Kind.SetMine, meetingId, text = text)))
    }

    /**
     * Queues an edit for the desktop. A setMine right after another setMine for the same meeting (no other edit to
     * that meeting between) merges into it: the newest text, the oldest base hash, as one edit made from that base.
     */
    fun enqueue(pending: PendingOp) {
        db.transaction {
            var op = pending.op
            // a recording made here and not sent yet keeps the edit too, so its upload carries the newest
            foldIntoRecording(op)
            if (op.kind == Op.Kind.SetMine) {
                // no notes from the computer yet: its My notes are empty, so the edit starts from the hash of ""
                if (op.baseHash.isNullOrEmpty()) {
                    op = op.copy(baseHash = db.query("SELECT mine_hash FROM notes WHERE meeting_id = ?", listOf(text(op.meetingId)))
                        .firstOrNull()?.get(0)?.string ?: notesHash(""))
                }
                val newText = op.text ?: ""
                db.exec("INSERT OR IGNORE INTO notes (meeting_id, mine, summary, mine_hash, summary_source) VALUES (?, ?, NULL, ?, 'desktop')",
                    listOf(text(op.meetingId), text(newText), text(notesHash(""))))
                db.exec("UPDATE notes SET mine = ? WHERE meeting_id = ?", listOf(text(newText), text(op.meetingId)))
                reindex(setOf(op.meetingId))
                val last = db.query("SELECT seq, id, kind, text FROM pending_ops WHERE meeting_id = ? ORDER BY seq DESC LIMIT 1", listOf(text(op.meetingId)))
                    .firstOrNull()
                val lastId = last?.get(1)?.string
                if (last != null && last[2].string == Op.Kind.SetMine.wire && lastId != null) {
                    // a new id, so an ok for the old text (maybe already sent) doesn't clear the new one
                    db.exec("UPDATE op_aliases SET live_id = ? WHERE live_id = ?", listOf(text(pending.id), text(lastId)))
                    db.exec("INSERT INTO op_aliases (old_id, live_id, text) VALUES (?, ?, ?)", listOf(text(lastId), text(pending.id), text(last[3].string ?: "")))
                    db.exec("UPDATE pending_ops SET id = ?, text = ? WHERE seq = ?", listOf(text(pending.id), text(newText), last[0]))
                    return@transaction
                }
            }
            db.exec(
                "INSERT INTO pending_ops (id, created_at, kind, meeting_id, folder_id, text, title, base_hash) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                listOf(text(pending.id), SqlValue.Int(pending.createdAt), text(op.kind.wire), text(op.meetingId),
                    SqlValue.of(op.folderId), SqlValue.of(op.text), SqlValue.of(op.title), SqlValue.of(op.baseHash)),
            )
            // rename, trash and restore show at once too, so the phone works the same offline
            if (op.kind == Op.Kind.Rename || op.kind == Op.Kind.Trash || op.kind == Op.Kind.Restore) {
                applyPendingMeetingEdits(op.meetingId)
                reindex(setOf(op.meetingId))
            }
        }
    }

    private fun foldIntoRecording(op: Op) {
        if (op.kind != Op.Kind.SetMine && op.kind != Op.Kind.Rename) return
        var rec = loadRecordings().firstOrNull { it.id == op.meetingId } ?: return
        if (rec.uploadedAt != null) return
        if (op.kind == Op.Kind.SetMine) rec = rec.copy(myNotes = op.text ?: "")
        else if (op.title != null) rec = rec.copy(title = op.title, titleSource = LocalRecording.TitleSource.Typed)
        db.exec("UPDATE local_recordings SET data = ? WHERE id = ?", listOf(text(rec.toJson(home)), text(rec.id)))
    }

    /** The newest rename and trash/restore still waiting for the desktop, laid over the meeting row. */
    private fun applyPendingMeetingEdits(meetingId: String) {
        val rows = db.query(
            "SELECT kind, title, created_at FROM pending_ops WHERE meeting_id = ? AND kind IN ('rename', 'trash', 'restore') ORDER BY seq",
            listOf(text(meetingId)),
        )
        rows.lastOrNull { it[0].string == "rename" }?.get(1)?.string?.let { title ->
            db.exec("UPDATE meetings SET title = ? WHERE id = ?", listOf(text(title), text(meetingId)))
        }
        val last = rows.lastOrNull { it[0].string != "rename" } ?: return
        if (last[0].string == "trash") {
            db.exec("UPDATE meetings SET trashed_at = COALESCE(trashed_at, ?) WHERE id = ?", listOf(SqlValue.Int(last[2].long ?: 0), text(meetingId)))
        } else {
            db.exec("UPDATE meetings SET trashed_at = NULL WHERE id = ?", listOf(text(meetingId)))
        }
    }

    /** Oldest first, the order to send them in. */
    fun pendingOps(): List<PendingOp> = read(emptyList()) {
        db.query("SELECT id, created_at, kind, meeting_id, folder_id, text, title, base_hash FROM pending_ops ORDER BY seq").mapNotNull { r ->
            val kind = Op.Kind.of(r[2].string) ?: return@mapNotNull null
            PendingOp(Op(kind, r[3].string ?: "", r[4].string, r[5].string, r[6].string, r[7].string), r[0].string ?: "", r[1].long ?: 0)
        }
    }

    /** The desktop said ok to this op. [merged]: its reply said it merged a setMine (both sides had changed). */
    fun markSent(opId: String, merged: Boolean = false) {
        db.transaction {
            val arg = listOf(text(opId))
            if (db.query("SELECT 1 FROM pending_ops WHERE id = ?", arg).isNotEmpty()) {
                db.exec("DELETE FROM pending_ops WHERE id = ?", arg)
                db.exec("DELETE FROM op_aliases WHERE live_id = ?", arg)
                return@transaction
            }
            // it was merged into a newer edit after it was sent: that edit now starts from the text the desktop took
            val alias = db.query("SELECT live_id, text FROM op_aliases WHERE old_id = ?", arg).firstOrNull() ?: return@transaction
            if (!merged) {
                db.exec("UPDATE pending_ops SET base_hash = ? WHERE id = ?", listOf(text(notesHash(alias[1].string ?: "")), alias[0]))
            }
            db.exec("DELETE FROM op_aliases WHERE old_id = ?", arg)
        }
    }

    // MARK: - Recorded on the phone

    /** Commits a finished recording and its initial Trash operation together. A leftover journal may replay after Restore. */
    fun finishRecording(rec: LocalRecording, trashedAt: Long?, hasAudio: Boolean) {
        db.transaction {
            if (localRecording(rec.id) != null) return@transaction
            saveLocalRecording(rec)
            if (!hasAudio) markAudioDeleted(rec.id)
            if (trashedAt != null) enqueue(PendingOp(Op(Op.Kind.Trash, rec.id), createdAt = trashedAt))
        }
    }

    /** Keeps (or updates) a recording and shows it as a draft meeting until the desktop sends its own. */
    fun saveLocalRecording(rec: LocalRecording) {
        db.transaction {
            db.exec("INSERT OR REPLACE INTO local_recordings (id, started_at, uploaded_at, data) VALUES (?, ?, ?, ?)",
                listOf(text(rec.id), SqlValue.Int(rec.startedAt), SqlValue.of(rec.uploadedAt), text(rec.toJson(home))))
            writeDraft(rec)
        }
    }

    /** A local choice: opening this note again must not fetch the deleted audio from the computer. */
    fun audioDeleted(id: String): Boolean = meta("deletedAudio:$id") != null

    fun markAudioDeleted(id: String) = setMeta("deletedAudio:$id", "1")

    fun awaitsFirstUpload(id: String): Boolean = read(false) {
        db.query("SELECT 1 FROM meetings WHERE id = ? AND source = 'phone' AND id IN ($NOT_UPLOADED)", listOf(text(id))).isNotEmpty()
    }

    fun staysOnPhone(id: String): Boolean = audioDeleted(id) && awaitsFirstUpload(id)

    /** Throws when the database does, or when the row no longer decodes. */
    fun localRecording(id: String): LocalRecording? {
        val data = db.query("SELECT data FROM local_recordings WHERE id = ?", listOf(text(id))).firstOrNull()?.firstOrNull()?.string ?: return null
        return LocalRecording.fromJson(data, home)
    }

    fun localRecordings(): List<LocalRecording> = read(emptyList()) { loadRecordings() }

    /**
     * Throws when SQLite does, so a write built on this list never commits from an empty one. A row that no longer
     * decodes is logged and kept, for a later build to read.
     */
    private fun loadRecordings(): List<LocalRecording> =
        db.query("SELECT id, data FROM local_recordings ORDER BY started_at, id").mapNotNull { r ->
            try {
                LocalRecording.fromJson(r[1].string ?: "", home)
            } catch (_: Exception) {
                log("a local recording does not decode, id ${r[0].string ?: ""}")
                null
            }
        }

    fun markUploaded(id: String, at: Long = System.currentTimeMillis()) {
        val rec = loadRecordings().firstOrNull { it.id == id }?.copy(uploadedAt = at) ?: return
        db.exec("UPDATE local_recordings SET data = ?, uploaded_at = ? WHERE id = ?", listOf(text(rec.toJson(home)), SqlValue.Int(at), text(id)))
    }

    private fun writeDraft(rec: LocalRecording) {
        // once the desktop sent the meeting, its copy wins
        val source = db.query("SELECT source FROM meetings WHERE id = ?", listOf(text(rec.id))).firstOrNull()?.get(0)?.string
        if (source == "desktop") {
            // the computer took it before the phone's notes were written: they show until the computer writes its own
            if (rec.summary != null) {
                db.exec("UPDATE notes SET summary = ? WHERE meeting_id = ? AND summary_source = ? AND summary IS NULL",
                    listOf(text(rec.summary), text(rec.id), text(Notes.SummarySource.PhoneDraft.wire)))
                reindex(setOf(rec.id))
            }
            return
        }
        db.exec(
            "INSERT OR REPLACE INTO meetings (id, title, started_at, ended_at, attendees, app, trashed_at, language, source) VALUES (?, ?, ?, ?, ?, NULL, NULL, NULL, 'phone')",
            listOf(text(rec.id), text(rec.title), SqlValue.Int(rec.startedAt), SqlValue.of(rec.endedAt), text(attendeesJson(rec.attendees))),
        )
        applyPendingMeetingEdits(rec.id)
        // the desktop imports the uploaded My notes, so a setMine made on the draft starts from their hash: the desktop
        // then applies it cleanly instead of adding it again under "From your iPhone"
        db.exec(
            "INSERT OR REPLACE INTO notes (meeting_id, mine, summary, mine_hash, summary_source) VALUES (?, ?, ?, ?, ?)",
            listOf(text(rec.id), text(pendingMine(rec.id) ?: rec.myNotes), SqlValue.of(rec.summary), text(notesHash(rec.myNotes)),
                text(Notes.SummarySource.PhoneDraft.wire)),
        )
        writeSegments(rec.id, rec.transcript.map { SegmentRow(it.startMs, it.endMs, null, it.text) })
        setOneMic(rec.id, true)
        reindex(setOf(rec.id))
    }

    // MARK: - Helpers

    private class SegmentRow(val startMs: Int, val endMs: Int, val speaker: String?, val text: String)

    private fun writeSegments(meetingId: String, lines: List<SegmentRow>) {
        db.exec("DELETE FROM segments WHERE meeting_id = ?", listOf(text(meetingId)))
        lines.forEachIndexed { i, l ->
            db.exec("INSERT INTO segments (meeting_id, idx, start_ms, end_ms, speaker, text) VALUES (?, ?, ?, ?, ?, ?)",
                listOf(text(meetingId), SqlValue.of(i), SqlValue.of(l.startMs), SqlValue.of(l.endMs), SqlValue.of(l.speaker), text(l.text)))
        }
    }

    private fun setOneMic(meetingId: String, on: Boolean) {
        db.exec(if (on) "INSERT OR IGNORE INTO one_mic (meeting_id) VALUES (?)" else "DELETE FROM one_mic WHERE meeting_id = ?", listOf(text(meetingId)))
    }

    /** The newest My notes queued for the desktop, if any. */
    private fun pendingMine(meetingId: String): String? =
        db.query("SELECT text FROM pending_ops WHERE meeting_id = ? AND kind = 'setMine' ORDER BY seq DESC LIMIT 1", listOf(text(meetingId)))
            .firstOrNull()?.get(0)?.string

    private fun meta(key: String): String? = read(null) {
        db.query("SELECT value FROM meta WHERE key = ?", listOf(text(key))).firstOrNull()?.get(0)?.string
    }

    private fun setMeta(key: String, value: String) {
        db.exec("INSERT OR REPLACE INTO meta (key, value) VALUES (?, ?)", listOf(text(key), text(value)))
    }

    /** A read that hides database errors, as Swift's `try?`. */
    private inline fun <T> read(fallback: T, body: () -> T): T = try {
        body()
    } catch (_: Exception) {
        fallback
    }

    companion object {
        const val SCHEMA_VERSION = 1L

        /** ids of the recordings made here that the computer doesn't have yet */
        private const val NOT_UPLOADED = "SELECT id FROM local_recordings WHERE uploaded_at IS NULL"

        private const val MEETING_COLUMNS = "m.id, m.title, m.started_at, m.ended_at, m.attendees, m.app, m.trashed_at, m.language, " +
            "EXISTS (SELECT 1 FROM one_mic o WHERE o.meeting_id = m.id)"

        private val ATTENDEES = ListSerializer(Attendee.serializer())

        private fun attendeesJson(a: List<Attendee>): String = EuraikaNotetakerJson.encodeToString(ATTENDEES, a)
        private fun text(s: String): SqlValue = SqlValue.Text(s)
        private fun msInt(v: Double): Int = clampedLong(v).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
        private fun int(v: SqlValue): Int = (v.long ?: 0).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
    }
}
