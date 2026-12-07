package net.euraika.notetaker.kit.store

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

val pageOne = """
[
  {"entity":"meeting","id":"m1","record":{"id":"m1","title":"Banana sync","startedAt":1000,"endedAt":2000,"attendees":[{"name":"Ada Example","email":"ada@example.com"}],"app":"Zoom","trashedAt":null,"language":null}},
  {"entity":"notes","id":"m1","record":{"meetingId":"m1","mine":"buy apples","summary":"We agreed on bananas.","mineHash":"hash-a"}},
  {"entity":"segments","id":"m1","record":{"meetingId":"m1","segments":[{"startMs":0,"endMs":900,"speaker":"me","text":"hello there"},{"startMs":1000,"endMs":1900,"speaker":null,"text":"hi back"}]}},
  {"entity":"meeting","id":"m2","record":{"id":"m2","title":"Cherry review","startedAt":5000,"endedAt":null,"attendees":[],"app":null,"trashedAt":null,"language":"fr"}},
  {"entity":"folder","id":"f1","record":{"id":"f1","name":"Fruit","createdAt":300}},
  {"entity":"folderMembers","id":"f1","record":{"folderId":"f1","meetingIds":["m1"]}},
  {"entity":"people","id":"ada@example.com","record":{"email":"ada@example.com","displayName":"Ada"}}
]
"""

/** An absolute audio path outside any store's home. */
fun audio(name: String): File = File(System.getProperty("java.io.tmpdir"), name).absoluteFile

class StoreTest {
    @Test fun aPageOfChangesInsertsEverything() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7)

        assertEquals(listOf("m2", "m1"), store.meetings(folder = null).map { it.id })
        val m1 = assertNotNull(store.meeting("m1"))
        assertEquals("Banana sync", m1.title)
        assertEquals(1000L, m1.startedAt)
        assertEquals(2000L, m1.endedAt)
        assertEquals(listOf(Attendee("Ada Example", "ada@example.com")), m1.attendees)
        assertEquals("Zoom", m1.app)
        assertEquals("fr", store.meeting("m2")?.language)
        assertNull(store.meeting("m2")?.endedAt)

        val notes = assertNotNull(store.notes("m1"))
        assertEquals("buy apples", notes.mine)
        assertEquals("We agreed on bananas.", notes.summary)
        assertEquals(Notes.SummarySource.Desktop, notes.summarySource)

        assertEquals(listOf("hello there", "hi back"), store.segments("m1").map { it.text })
        assertEquals(listOf("me", null), store.segments("m1").map { it.speaker })
        assertEquals(1000, store.segments("m1")[1].startMs)
        assertTrue(store.hasSegments("m1"))
        assertFalse(store.hasSegments("nope"))

        assertEquals(listOf("Fruit"), store.folders().map { it.name })
        assertEquals(listOf("m1"), store.meetings(folder = "f1").map { it.id })
        assertEquals(listOf(Person("ada@example.com", "Ada")), store.people())
        assertEquals(7L, store.cursor)
    }

    @Test fun laterChangesUpdateAndTombstonesDelete() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7)
        store.apply(changes("""
        [
          {"entity":"meeting","id":"m1","record":{"id":"m1","title":"Banana sync, again","startedAt":1000,"endedAt":2000,"attendees":[],"app":"Zoom","trashedAt":null,"language":null}},
          {"entity":"segments","id":"m1","record":{"meetingId":"m1","segments":[{"startMs":0,"endMs":10,"speaker":"me","text":"only line"}]}},
          {"entity":"meeting","id":"m2","deleted":true},
          {"entity":"notes","id":"m2","deleted":true},
          {"entity":"folder","id":"f1","deleted":true},
          {"entity":"folderMembers","id":"f1","deleted":true},
          {"entity":"people","id":"ada@example.com","deleted":true}
        ]
        """), cursor = 14)

        assertEquals("Banana sync, again", store.meeting("m1")?.title)
        assertEquals(listOf("only line"), store.segments("m1").map { it.text })
        assertNull(store.meeting("m2"))
        assertEquals(listOf("m1"), store.meetings(folder = null).map { it.id })
        assertTrue(store.folders().isEmpty())
        assertTrue(store.meetings(folder = "f1").isEmpty())
        assertTrue(store.people().isEmpty())
        assertEquals(14L, store.cursor)
    }

    @Test fun aDeletedMeetingTakesItsNotesAndTranscriptWithIt() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7)
        store.apply(changes("""[{"entity":"meeting","id":"m1","deleted":true}]"""), cursor = 8)
        assertNull(store.notes("m1"))
        assertTrue(store.segments("m1").isEmpty())
        assertTrue(store.meetings(folder = "f1").isEmpty())
    }

    @Test fun trashedMeetingsLeaveTheListButCanBeShown() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7)
        store.apply(changes("""
        [{"entity":"meeting","id":"m1","record":{"id":"m1","title":"Banana sync","startedAt":1000,"endedAt":2000,"attendees":[],"app":null,"trashedAt":9000,"language":null}}]
        """), cursor = 8)
        assertEquals(listOf("m2"), store.meetings(folder = null).map { it.id })
        assertTrue(store.meetings(folder = "f1").isEmpty())
        assertEquals(listOf("m1"), store.meetings(folder = null, trashed = true).map { it.id })
        assertEquals(9000L, store.meeting("m1")?.trashedAt)
    }

    @Test fun anEntityThisVersionDoesNotKnowIsSkipped() {
        val store = tempStore()
        store.apply(changes("""[{"entity":"reminders","id":"r1","record":{"x":1}},{"entity":"reminders","id":"r2","deleted":true}]"""), cursor = 3)
        assertEquals(3L, store.cursor)
        assertTrue(store.meetings(folder = null).isEmpty())
    }

    @Test fun folderMembershipComesBackInOneRead() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7)
        store.apply(changes("""[{"entity":"folder","id":"f2","record":{"id":"f2","name":"Apples","createdAt":400}},{"entity":"folderMembers","id":"f2","record":{"folderId":"f2","meetingIds":["m1","m2"]}}]"""), cursor = 8)
        assertEquals(listOf("f2", "f1"), store.folderIds(of = "m1"))
        assertEquals(listOf("f2"), store.folderIds(of = "m2"))
        assertEquals(emptyList(), store.folderIds(of = "nope"))
        assertEquals(mapOf("m1" to listOf("f2", "f1"), "m2" to listOf("f2")), store.memberships())
    }

    @Test fun aSecondStoreOnTheSameFileReadsWhatTheFirstWrites() {
        val file = JdbcDatabase.tempFile()
        val writer = openStore(file)
        val reader = openStore(file)
        writer.apply(changes(pageOne), cursor = 7)
        assertEquals("Banana sync", reader.meeting("m1")?.title)
        writer.editMine("m1", "pears")
        assertEquals("pears", reader.notes("m1")?.mine)
        assertEquals(listOf("m1"), reader.search("pears", 5).map { it.meetingId })
    }

    @Test fun cursorAndEpochPersistAcrossReopen() {
        val file = JdbcDatabase.tempFile()
        openStore(file).let { store ->
            assertEquals(0L, store.cursor)
            assertNull(store.epoch)
            store.apply(changes(pageOne), cursor = 42, epoch = "epoch-1")
            (store.db as JdbcDatabase).close()
        }
        val again = openStore(file)
        assertEquals(42L, again.cursor)
        assertEquals("epoch-1", again.epoch)
        assertEquals("Banana sync", again.meeting("m1")?.title)
    }

    @Test fun aQueuedEditSurvivesReopenAndLeavesOnceSent() {
        val file = JdbcDatabase.tempFile()
        openStore(file).let { store ->
            store.apply(changes(pageOne), cursor = 7)
            store.enqueue(PendingOp(Op(Op.Kind.Rename, "m1", title = "Bananas")))
            store.enqueue(PendingOp(Op(Op.Kind.AddToFolder, "m2", folderId = "f1")))
            (store.db as JdbcDatabase).close()
        }
        val again = openStore(file)
        val ops = again.pendingOps()
        assertEquals(listOf(Op.Kind.Rename, Op.Kind.AddToFolder), ops.map { it.op.kind })
        assertEquals("Bananas", ops[0].op.title)
        assertEquals("f1", ops[1].op.folderId)
        again.markSent(ops[0].id)
        assertEquals(listOf(ops[1].id), again.pendingOps().map { it.id })
    }

    @Test fun anOpEncodesAsTheWireBody() {
        val op = Op(Op.Kind.SetMine, "m1", text = "hi", baseHash = "abc")
        val json = Json.parseToJsonElement(op.toJson()).jsonObject
        assertEquals(
            JsonObject(mapOf("kind" to JsonPrimitive("setMine"), "meetingId" to JsonPrimitive("m1"), "text" to JsonPrimitive("hi"), "baseHash" to JsonPrimitive("abc"))),
            json,
        )
        assertEquals(op, EuraikaNotetakerJson.decodeFromString(Op.serializer(), op.toJson()))
    }

    @Test fun editingMyNotesShowsAtOnceAndCarriesTheDesktopHash() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7)
        store.editMine("m1", "buy apples and pears")
        assertEquals("buy apples and pears", store.notes("m1")?.mine)
        val op = assertNotNull(store.pendingOps().firstOrNull())
        assertEquals(Op.Kind.SetMine, op.op.kind)
        assertEquals("buy apples and pears", op.op.text)
        assertEquals("hash-a", op.op.baseHash)
    }

    @Test fun setMineEditsForOneMeetingCoalesce() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7)
        store.editMine("m1", "one")
        // the desktop's hash moved on meanwhile: the queued edit still started from the old one
        store.apply(changes("""[{"entity":"notes","id":"m1","record":{"meetingId":"m1","mine":"desk","summary":null,"mineHash":"hash-b"}}]"""), cursor = 8)
        store.editMine("m2", "other meeting")
        store.editMine("m1", "one two")
        val ops = store.pendingOps()
        assertEquals(2, ops.size)
        assertEquals("m1", ops[0].op.meetingId)
        assertEquals("one two", ops[0].op.text)
        assertEquals("hash-a", ops[0].op.baseHash)
        assertEquals("m2", ops[1].op.meetingId)
    }

    @Test fun anotherOpInBetweenStopsCoalescing() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7)
        store.editMine("m1", "one")
        store.enqueue(PendingOp(Op(Op.Kind.Rename, "m1", title = "Bananas")))
        store.editMine("m1", "one two")
        assertEquals(listOf(Op.Kind.SetMine, Op.Kind.Rename, Op.Kind.SetMine), store.pendingOps().map { it.op.kind })
    }

    @Test fun anEditWhileTheLastOneIsOnItsWayIsNotLost() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7)
        store.editMine("m1", "one")
        val sending = store.pendingOps().first()
        store.editMine("m1", "one two")
        // the desktop says ok for the first text: the newer one must stay queued, based on what the desktop now has
        store.markSent(sending.id)
        val left = store.pendingOps()
        assertEquals(1, left.size)
        assertEquals("one two", left[0].op.text)
        assertEquals(notesHash("one"), left[0].op.baseHash)
        store.markSent(left[0].id)
        assertTrue(store.pendingOps().isEmpty())
    }

    @Test fun aMergedReplyLeavesTheBaseHashAlone() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7)
        store.editMine("m1", "one")
        val sending = store.pendingOps().first()
        store.editMine("m1", "one two")
        store.markSent(sending.id, merged = true)
        assertEquals("hash-a", store.pendingOps().first().op.baseHash)
    }

    @Test fun notesHashMatchesTheDesktop() {
        // sha256 hex of the NFC text, as notesHash in records.ts
        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", notesHash("hello"))
        assertEquals(notesHash("café"), notesHash("café"))
    }

    @Test fun aDesktopRecordKeepsMyNotesWhileAnEditIsPending() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7)
        store.editMine("m1", "typed on the phone")
        store.apply(changes("""
        [{"entity":"notes","id":"m1","record":{"meetingId":"m1","mine":"typed on the desktop","summary":"New summary.","mineHash":"hash-b"}},
         {"entity":"segments","id":"m1","record":{"meetingId":"m1","segments":[{"startMs":0,"endMs":10,"speaker":"me","text":"newer line"}]}}]
        """), cursor = 8)
        assertEquals("typed on the phone", store.notes("m1")?.mine)
        assertEquals("New summary.", store.notes("m1")?.summary)
        assertEquals(listOf("newer line"), store.segments("m1").map { it.text })

        store.markSent(store.pendingOps().first().id)
        store.apply(changes("""[{"entity":"notes","id":"m1","record":{"meetingId":"m1","mine":"merged text","summary":"New summary.","mineHash":"hash-c"}}]"""), cursor = 9)
        assertEquals("merged text", store.notes("m1")?.mine)
        store.editMine("m1", "next")
        assertEquals("hash-c", store.pendingOps().first().op.baseHash)
    }

    @Test fun aPhoneRecordingIsADraftUntilTheDesktopWritesItsOwn() {
        val store = tempStore()
        val rec = LocalRecording(
            id = "p1", title = "Walk and talk", startedAt = 10_000, endedAt = 70_000, attendees = emptyList(),
            audioFile = audio("p1.m4a"), myNotes = "remember the kiwis",
            transcript = listOf(LocalRecording.Line(0, 500, "draft words")), summary = "Draft summary.",
        )
        store.saveLocalRecording(rec)

        assertEquals("Walk and talk", store.meeting("p1")?.title)
        assertEquals(Notes.SummarySource.PhoneDraft, store.notes("p1")?.summarySource)
        assertEquals("Draft summary.", store.notes("p1")?.summary)
        assertEquals("remember the kiwis", store.notes("p1")?.mine)
        assertEquals(listOf("draft words"), store.segments("p1").map { it.text })
        assertEquals(listOf(rec), store.localRecordings())

        // the desktop took it in but has not written its notes or transcript yet: the draft stays on screen
        store.apply(changes("""
        [{"entity":"meeting","id":"p1","record":{"id":"p1","title":"Walk and talk","startedAt":10000,"endedAt":70000,"attendees":[],"app":null,"trashedAt":null,"language":null}},
         {"entity":"notes","id":"p1","record":{"meetingId":"p1","mine":"remember the kiwis","summary":null,"mineHash":"h"}},
         {"entity":"segments","id":"p1","record":{"meetingId":"p1","segments":[]}}]
        """), cursor = 3)
        assertEquals(Notes.SummarySource.PhoneDraft, store.notes("p1")?.summarySource)
        assertEquals("Draft summary.", store.notes("p1")?.summary)
        assertEquals(listOf("draft words"), store.segments("p1").map { it.text })

        store.apply(changes("""
        [{"entity":"notes","id":"p1","record":{"meetingId":"p1","mine":"remember the kiwis","summary":"Desktop summary.","mineHash":"h"}},
         {"entity":"segments","id":"p1","record":{"meetingId":"p1","segments":[{"startMs":0,"endMs":400,"speaker":null,"text":"desktop words"}]}}]
        """), cursor = 4)
        assertEquals(Notes.SummarySource.Desktop, store.notes("p1")?.summarySource)
        assertEquals("Desktop summary.", store.notes("p1")?.summary)
        assertEquals(listOf("desktop words"), store.segments("p1").map { it.text })
    }

    @Test fun aRecordingIsMarkedUploaded() {
        val file = JdbcDatabase.tempFile()
        val at = 1_800_000_000_000L
        openStore(file).let { store ->
            store.saveLocalRecording(LocalRecording("p1", "Walk", 10_000, null, emptyList(), audio("p1.m4a"), "", emptyList(), null))
            store.markUploaded("p1", at)
            (store.db as JdbcDatabase).close()
        }
        assertEquals(at, openStore(file).localRecordings().first().uploadedAt)
    }

    @Test fun aNewEpochClearsTheDesktopDataButKeepsThePhonesOwn() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7, epoch = "epoch-1")
        store.editMine("m1", "typed on the phone")
        store.saveLocalRecording(LocalRecording("p1", "Walk", 10_000, null, emptyList(), audio("p1.m4a"), "kiwis", emptyList(), "Draft."))

        store.resetForNewEpoch()
        assertEquals(0L, store.cursor)
        assertNull(store.epoch)
        assertEquals(listOf("p1"), store.meetings(folder = null).map { it.id })
        assertEquals(Notes.SummarySource.PhoneDraft, store.notes("p1")?.summarySource)
        assertTrue(store.folders().isEmpty())
        assertTrue(store.people().isEmpty())
        assertEquals(listOf<String?>("typed on the phone"), store.pendingOps().map { it.op.text })
        assertEquals(listOf("p1"), store.localRecordings().map { it.id })
        assertTrue(store.search("bananas", 10).isEmpty())

        // the new desktop's notes for m1 arrive while the edit is still queued: the phone's text shows
        store.apply(changes(pageOne), cursor = 5, epoch = "epoch-2")
        assertEquals("epoch-2", store.epoch)
        assertEquals("typed on the phone", store.notes("m1")?.mine)
    }
}

class StoreFixRoundOneTest {
    @Test fun aBadRecordSkipsOnlyThatChange() {
        val store = tempStore()
        val logged = ArrayList<String>()
        store.log = { logged.add(it) }
        store.apply(changes("""
        [
          {"entity":"meeting","id":"bad1","record":{"id":"bad1","title":"No start"}},
          {"entity":"notes","id":"bad2","record":null},
          {"entity":"meeting","id":"m2","record":{"id":"m2","title":"Cherry review","startedAt":5000,"endedAt":null,"attendees":[],"app":null,"trashedAt":null,"language":null}},
          {"entity":"notes","id":"m2","record":{"meetingId":"m2","summary":null}},
          {"id":"no-entity"}
        ]
        """), cursor = 9)
        assertEquals(listOf("m2"), store.meetings(folder = null).map { it.id })
        assertEquals(9L, store.cursor)
        // a missing mine is empty, a missing hash is the hash of it
        assertEquals("", store.notes("m2")?.mine)
        store.editMine("m2", "x")
        assertEquals(notesHash(""), store.pendingOps().first().op.baseHash)
        assertTrue(logged.any { it.contains("bad1") })
        assertTrue(logged.any { it.contains("bad2") })
        assertTrue(logged.none { it.contains("No start") })
    }

    @Test fun aDraftEditStartsFromTheNotesTheDesktopWillImport() {
        val store = tempStore()
        store.saveLocalRecording(LocalRecording("p1", "Walk", 10_000, null, emptyList(), audio("p1.m4a"), "remember the kiwis", emptyList(), null))
        store.editMine("p1", "remember the kiwis and limes")
        // records.ts applies a setMine cleanly only when baseHash is the hash of the desktop's text
        assertEquals(notesHash("remember the kiwis"), store.pendingOps().first().op.baseHash)
    }

    @Test fun anEmptyBaseHashIsFilledIn() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7)
        store.enqueue(PendingOp(Op(Op.Kind.SetMine, "m1", text = "x", baseHash = "")))
        assertEquals("hash-a", store.pendingOps().first().op.baseHash)
    }

    @Test fun aFailedTransactionLeavesNothingBehind() {
        val file = JdbcDatabase.tempFile()
        val db = JdbcDatabase(file)
        db.exec("CREATE TABLE t (v TEXT)")
        assertFails {
            db.transaction {
                db.transaction { db.exec("INSERT INTO t VALUES ('lost')") }
                throw IllegalStateException("boom")
            }
        }
        db.transaction { db.exec("INSERT INTO t VALUES ('kept')") }
        // a second connection sees only committed rows, so nothing is stuck in an open transaction
        assertEquals(listOf(listOf<SqlValue>(SqlValue.Text("kept"))), JdbcDatabase(file).query("SELECT v FROM t"))
    }

    @Test fun audioIsKeptRelativeToTheAppFolder() {
        val home = File(System.getProperty("java.io.tmpdir"), "euraika-notetaker-home").absoluteFile
        val rec = LocalRecording("p1", "Walk", 10_000, null, emptyList(), File(home, "recordings/p1.m4a"), "", emptyList(), null)
        val json = Json.parseToJsonElement(rec.toJson(home)).jsonObject
        assertEquals(JsonPrimitive("recordings/p1.m4a"), json["audioPath"])
        assertEquals(rec.audioFile.path, LocalRecording.fromJson(rec.toJson(home), home).audioFile.path)
        // fields added later decode with defaults
        val old = LocalRecording.fromJson("""{"id":"p2","audioPath":"recordings/p2.m4a"}""", home)
        assertEquals(File(home, "recordings/p2.m4a").path, old.audioFile.path)
        assertTrue(old.title == "" && old.transcript.isEmpty())
        assertEquals(LocalRecording.TitleSource.Default, old.titleSource)
        // an unknown title source reads as the default
        assertEquals(LocalRecording.TitleSource.Default,
            LocalRecording.fromJson("""{"id":"p3","audioPath":"a.m4a","titleSource":"robot"}""", home).titleSource)
    }

    @Test fun anUndecodableRecordingIsLoggedNotDropped() {
        val store = tempStore()
        val logged = ArrayList<String>()
        store.log = { logged.add(it) }
        store.db.exec("INSERT INTO local_recordings (id, started_at, data) VALUES ('p9', 1, 'not json')")
        assertTrue(store.localRecordings().isEmpty())
        assertTrue(logged.any { it.contains("p9") })
        assertEquals(listOf(listOf<SqlValue>(SqlValue.Text("p9"))), store.db.query("SELECT id FROM local_recordings"))
    }

    @Test fun textWithANulCharacterIsKeptWhole() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7)
        store.editMine("m1", "before\u0000after")
        assertEquals("before\u0000after", store.notes("m1")?.mine)
    }

    @Test fun outOfRangeTimesDoNotCrash() {
        val store = tempStore()
        store.apply(changes("""[{"entity":"meeting","id":"m1","record":{"id":"m1","title":"Big","startedAt":1e300,"attendees":[]}}]"""), cursor = 1)
        assertNotNull(store.meeting("m1"))
    }

    @Test fun aFileFromANewerVersionIsRefused() {
        val file = JdbcDatabase.tempFile()
        JdbcDatabase(file).exec("PRAGMA user_version = 99")
        assertFails { openStore(file) }
    }
}

class StoreSyncTest {
    @Test fun aRecordingWithNoAudioPathDoesNotPointAtTheHomeFolder() {
        val home = File("home").absoluteFile
        assertFails { LocalRecording.fromJson("""{"id":"p2"}""", home) }
        assertFails { LocalRecording.fromJson("""{"id":"p2","audioPath":""}""", home) }
    }

    @Test fun aNotesRecordWithoutMineKeepsTheMineHere() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7)
        store.apply(changes("""[{"entity":"notes","id":"m1","record":{"meetingId":"m1","summary":"Newer summary."}}]"""), cursor = 8)
        assertEquals("buy apples", store.notes("m1")?.mine)
        assertEquals("Newer summary.", store.notes("m1")?.summary)
        // and the hash the next edit starts from is still the desktop's for that text
        store.editMine("m1", "x")
        assertEquals("hash-a", store.pendingOps().first().op.baseHash)
    }

    @Test fun renameAndTrashShowAtOnceAndOutliveADesktopRecordUntilSent() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7)
        val rename = PendingOp(Op(Op.Kind.Rename, "m1", title = "Kiwi sync"))
        store.enqueue(rename)
        val trash = PendingOp(Op(Op.Kind.Trash, "m2"))
        store.enqueue(trash)
        assertEquals("Kiwi sync", store.meeting("m1")?.title)
        assertEquals(listOf("m1"), store.meetings().map { it.id })
        assertEquals(listOf("m1"), store.search("kiwi", 10).map { it.meetingId })
        // a record the desktop sent before it had the edits
        store.apply(changes(pageOne), cursor = 8)
        assertEquals("Kiwi sync", store.meeting("m1")?.title)
        assertNotNull(store.meeting("m2")?.trashedAt)
        // once the desktop has answered, its records win again (that is how a refused edit goes back)
        store.markSent(rename.id)
        store.markSent(trash.id)
        store.apply(changes(pageOne), cursor = 9)
        assertEquals("Banana sync", store.meeting("m1")?.title)
        assertNull(store.meeting("m2")?.trashedAt)
    }

    @Test fun aRestoreShowsAtOnce() {
        val store = tempStore()
        store.apply(changes("""[{"entity":"meeting","id":"m1","record":{"id":"m1","title":"Old","startedAt":1000,"trashedAt":3000}}]"""), cursor = 1)
        store.enqueue(PendingOp(Op(Op.Kind.Restore, "m1")))
        assertNull(store.meeting("m1")?.trashedAt)
    }

    @Test fun forgettingTheDesktopKeepsOnlyRecordingsMadeHere() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7, epoch = "e1")
        store.editMine("m1", "phone text")
        store.saveLocalRecording(LocalRecording("p1", "Walk", 10_000, null, emptyList(), audio("p1.m4a"), "", emptyList(), null))
        store.forgetDesktop()
        assertEquals(listOf("p1"), store.meetings().map { it.id })
        assertTrue(store.pendingOps().isEmpty())
        assertTrue(store.cursor == 0L && store.epoch == null)
        assertEquals(listOf("p1"), store.localRecordings().map { it.id })
    }
}

class StoreFinalFixTest {
    private fun rec(id: String = "p1", notes: String = "", uploaded: Long? = null) =
        LocalRecording(id, "Meeting at 3:04 PM", 10_000, 70_000, emptyList(), audio("$id.m4a"), notes, emptyList(), null, uploadedAt = uploaded)

    @Test fun aOneMicMeetingIsMarkedSoItsLinesAreNotRunTogether() {
        val store = tempStore()
        // the transcript can come before its meeting in a page
        store.apply(changes("""
        [{"entity":"segments","id":"a1","record":{"meetingId":"a1","oneMic":true,"segments":[{"startMs":0,"endMs":900,"speaker":null,"text":"made-up line"}]}},
         {"entity":"meeting","id":"a1","record":{"id":"a1","title":"Room","startedAt":1000}}]
        """), cursor = 2)
        store.apply(changes(pageOne), cursor = 3)
        assertEquals(true, store.meeting("a1")?.oneMic)
        assertEquals(false, store.meeting("m1")?.oneMic)
        store.saveLocalRecording(rec())
        assertEquals(true, store.meeting("p1")?.oneMic)
    }

    @Test fun editsToARecordingMadeHereSurvivePairingAndAreWhatGetsUploaded() {
        val store = tempStore()
        store.saveLocalRecording(rec(notes = "typed while recording"))
        store.editMine("p1", "typed after Stop")
        store.enqueue(PendingOp(Op(Op.Kind.Rename, "p1", title = "Kiwi planning")))
        store.enqueue(PendingOp(Op(Op.Kind.Trash, "p1")))
        // the meeting from the computer, edited here too
        store.apply(changes(pageOne), cursor = 7, epoch = "e1")
        store.editMine("m1", "phone text for the computer")

        store.forgetDesktop()
        assertEquals("typed after Stop", store.notes("p1")?.mine)
        assertEquals("Kiwi planning", store.meeting("p1")?.title)
        assertNotNull(store.meeting("p1")?.trashedAt)
        val r = store.localRecordings().first()
        assertEquals("typed after Stop", r.myNotes)
        assertEquals("Kiwi planning", r.title)
        // edits to the recording go with it to whichever computer gets it; the computer's own meeting is gone
        assertEquals(listOf("p1", "p1", "p1"), store.pendingOps().map { it.op.meetingId })
        assertEquals(0, store.unsentEdits())
    }

    @Test fun editsMeantForTheComputerAreCounted() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7, epoch = "e1")
        store.saveLocalRecording(rec())
        store.editMine("m1", "one")
        store.enqueue(PendingOp(Op(Op.Kind.Rename, "m2", title = "two")))
        store.editMine("p1", "goes with the recording")
        assertEquals(2, store.unsentEdits())
    }

    @Test fun myNotesOnAMeetingWithoutNotesFromTheComputerStayAndStartFromEmpty() {
        val store = tempStore()
        store.apply(changes(pageOne), cursor = 7)
        assertNull(store.notes("m2"))
        store.editMine("m2", "first thoughts")
        assertEquals("first thoughts", store.notes("m2")?.mine)
        store.editMine("m2", "first thoughts, and more")
        assertEquals("first thoughts, and more", store.notes("m2")?.mine)
        // the computer's notes for it are empty: the edit applies cleanly there
        assertEquals(listOf<String?>(notesHash("")), store.pendingOps().map { it.op.baseHash })
    }

    @Test fun aRecordingKnowsWhoGaveItsTitle() {
        val store = tempStore()
        var r = rec()
        assertEquals(LocalRecording.TitleSource.Default, r.titleSource)
        r = r.copy(title = "Budget walk", titleSource = LocalRecording.TitleSource.Model)
        store.saveLocalRecording(r)
        assertEquals(LocalRecording.TitleSource.Model, store.localRecordings().first().titleSource)
        store.enqueue(PendingOp(Op(Op.Kind.Rename, "p1", title = "Kiwi plans")))
        assertEquals(LocalRecording.TitleSource.Typed, store.localRecordings().first().titleSource)
    }

    @Test fun recordingsTheComputerAlreadyHasDoNotComeBackAsDraftsAfterUnpairing() {
        val store = tempStore()
        store.saveLocalRecording(rec("p1"))
        store.saveLocalRecording(rec("p2"))
        store.markUploaded("p1")
        store.forgetDesktop()
        assertEquals(listOf("p2"), store.meetings().map { it.id })
        store.resetForNewEpoch()
        assertEquals(listOf("p2"), store.meetings().map { it.id })
    }

    @Test fun aTitleTypedHereFitsWhatTheComputerTakes() {
        assertEquals("Kiwi plans", Op.title("  Kiwi plans  "))
        val long = Op.title("ab".repeat(150))
        assertEquals(200, long.length)
        // never half an emoji (two UTF-16 units each, as the computer counts)
        val emoji = Op.title("a" + "🥝".repeat(120))
        assertEquals(199, emoji.length)
        assertTrue(emoji.endsWith("🥝"))
    }

    @Test fun aChangeRoundTripsAsTheWireShape() {
        val c = changes(pageOne)
        val back = changes(EuraikaNotetakerJson.encodeToString(kotlinx.serialization.builtins.ListSerializer(Change.serializer()), c))
        assertEquals(c, back)
        val tomb = EuraikaNotetakerJson.encodeToString(Change.serializer(), Change("meeting", "m1", deleted = true))
        assertEquals("""{"entity":"meeting","id":"m1","deleted":true}""", tomb)
    }
}
