package net.euraika.notetaker.kit.sync

import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import net.euraika.notetaker.kit.JvmSodium
import net.euraika.notetaker.kit.crypto.KeyPair
import net.euraika.notetaker.kit.store.Attendee
import net.euraika.notetaker.kit.store.LocalRecording
import net.euraika.notetaker.kit.store.Op
import net.euraika.notetaker.kit.store.PendingOp
import net.euraika.notetaker.kit.store.changes
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration.Companion.seconds

private fun tempDir(): File = Files.createTempDirectory("euraika-notetaker-engine").toFile()

private fun recording(
    id: String,
    audio: File,
    title: String = "Walk",
    startedAt: Long = 10_000,
    endedAt: Long? = 20_000,
    myNotes: String = "",
    transcript: List<LocalRecording.Line> = emptyList(),
    summary: String? = null,
    attendees: List<Attendee> = emptyList(),
    language: String? = null,
) = LocalRecording(id, title, startedAt, endedAt, attendees, audio, myNotes, transcript, summary, language = language)

private fun JsonObject.str(key: String) = this[key].stringOrNull()
private fun JsonObject.int(key: String) = this[key].intOrNull()

class SyncEngineTests {
    @Test fun pullsPageAfterPageUntilThereIsNoMore() = engineTest(seed = { d -> for (i in 1..5) d.addMeeting("m$i", "Meeting $i", startedAt = i * 1000L) }) {
        engine.setForeground(true)
        assertTrue(eventually { store.meetings().size == 5 && connected })
        assertEquals(listOf(0, 2, 4), desktop.requests("pull").map { it.int("since") })
        assertEquals(5L, store.cursor)
        assertEquals("epoch-1", store.epoch)
        // screens re-read the Store once per page
        assertTrue(engine.revision.value >= 3)
    }

    @Test fun aConnectionDroppedMidPullResumesFromTheStoredCursor() = engineTest(seed = { d -> for (i in 1..6) d.addMeeting("m$i", "Meeting $i") }) {
        var dropped = false
        desktop.dropWhen = { type, body ->
            if (type == "pull" && body.int("since") == 2 && !dropped) { dropped = true; true } else false
        }
        engine.setForeground(true)
        assertTrue(eventually { store.meetings().size == 6 && connected })
        assertEquals(listOf(0, 2, 2, 4), desktop.requests("pull").map { it.int("since") })
        assertEquals(2, network.opens)
    }

    @Test fun pendingOpsGoInOrderAndAreClearedOnlyOnceTheDesktopSaysOk() = engineTest(seed = { d -> d.addMeeting("m1", "One"); d.addMeeting("m2", "Two") }) {
        store.apply(changes("""[{"entity":"meeting","id":"m1","record":{"id":"m1","title":"One","startedAt":1000}},{"entity":"meeting","id":"m2","record":{"id":"m2","title":"Two","startedAt":1000}}]"""), 2, "epoch-1")
        val ops = listOf(PendingOp(Op(Op.Kind.Rename, "m1", title = "A")), PendingOp(Op(Op.Kind.Rename, "m2", title = "B")), PendingOp(Op(Op.Kind.Trash, "m1")))
        for (op in ops) store.enqueue(op)
        // the second op's answer never comes: the connection drops
        var dropped = false
        var pendingAtDrop: List<String>? = null
        desktop.dropWhen = { type, body ->
            if (type == "op" && body.str("meetingId") == "m2" && !dropped) {
                pendingAtDrop = store.pendingOps().map { it.id }
                dropped = true
                true
            } else false
        }
        engine.setForeground(true)
        assertTrue(eventually { store.pendingOps().isEmpty() && connected })
        assertEquals(listOf(ops[1].id, ops[2].id), pendingAtDrop)
        val sent = desktop.requests("op").map { "${it.str("kind")} ${it.str("meetingId")}" }
        assertEquals(listOf("rename m1", "rename m2", "rename m2", "trash m1"), sent)
    }

    @Test fun aMergedReplyIsPassedOnAndTheNotesArePulledAgain() = engineTest(seed = { d -> d.addMeeting("m1", "One"); d.addNotes("m1", "desk text") }) {
        engine.setForeground(true)
        assertTrue(eventually { connected })
        store.editMine("m1", "phone text")
        desktop.opReply = { obj("applied" to true, "merged" to true) }
        engine.syncNow()
        assertTrue(store.pendingOps().isEmpty())
        // the desktop may not echo a merge, so its copy is fetched again from the start
        assertEquals(0, desktop.requests("pull").last().int("since"))
        assertEquals("desk text", store.notes("m1")?.mine)
    }

    @Test fun aRefusedRenameIsDroppedAndTheDesktopTitleComesBack() = engineTest(seed = { d -> d.addMeeting("m1", "Desk title") }) {
        engine.setForeground(true)
        assertTrue(eventually { connected })
        desktop.opReply = { throw SyncError.Remote("bad-op") }
        store.enqueue(PendingOp(Op(Op.Kind.Rename, "m1", title = "")))
        assertEquals("", store.meeting("m1")?.title)
        engine.syncNow()
        assertTrue(store.pendingOps().isEmpty())
        assertEquals("Desk title", store.meeting("m1")?.title)
    }

    @Test fun goneOpsAreDroppedUnlessTheirRecordingIsStillOnItsWay() = engineTest(seed = { d -> d.addMeeting("m1", "One") }) {
        store.apply(changes("""[{"entity":"meeting","id":"m1","record":{"id":"m1","title":"One","startedAt":1000}}]"""), 1, "epoch-1")
        store.saveLocalRecording(recording("p1", File(tempDir(), "nonexistent/p1.wav"), endedAt = null))
        store.editMine("p1", "draft notes")
        store.enqueue(PendingOp(Op(Op.Kind.Rename, "p1", title = "Walk home")))
        store.enqueue(PendingOp(Op(Op.Kind.Trash, "m1")))
        desktop.opReply = { throw SyncError.Remote("gone") }
        engine.setForeground(true)
        assertTrue(eventually { connected && desktop.requests("op").size == 2 })
        // the rename waits behind the held edit, so the desktop gets them in order once the recording is in
        assertEquals(listOf("setMine", "trash"), desktop.requests("op").map { it.str("kind") })
        assertEquals(listOf(Op.Kind.SetMine, Op.Kind.Rename), store.pendingOps().map { it.op.kind })
    }

    @Test fun aRecordingTrashedOfflineReachesTrashOnTheComputerInOneSync() = engineTest {
        val audio = File(tempDir(), "brief.wav")
        val bytes = byteArrayOf(10, 20, 30)
        audio.writeBytes(bytes)
        val rec = recording("brief", audio, title = "Brief", startedAt = 10_000, endedAt = 10_100)
        store.finishRecording(rec, trashedAt = 11_000, hasAudio = true)
        val desk = desktop
        // An older computer ignores trashedAt on upload and only accepts the operation after import.
        desk.opReply = { body ->
            if (desk.imported[rec.id] == null) throw SyncError.Remote("gone")
            desk.addMeeting(rec.id, rec.title, trashedAt = if (body.str("kind") == "trash") 11_000 else null)
            obj("applied" to true)
        }
        engine.setForeground(true)
        assertTrue(eventually { connected && store.pendingOps().isEmpty() })
        val meeting = desk.requests("uploadMeeting").first()["meeting"].objectOrNull()!!
        assertEquals(11_000, meeting.int("trashedAt"))
        assertEquals("audio/wav", desk.requests("uploadAudio").first().str("mime"))
        assertContentEquals(bytes, desk.importedAudio[rec.id])
        assertEquals(listOf(rec.id), store.meetings(trashed = true).map { it.id })
        store.enqueue(PendingOp(Op(Op.Kind.Restore, rec.id)))
        engine.syncNow()
        assertEquals(listOf(rec.id), store.meetings().map { it.id })
        assertEquals(1, desk.imported[rec.id])
    }

    @Test fun anUploadCutOffAfterChunkThreeStartsOverAndTheDesktopGetsOneMeeting() = engineTest {
        val audio = ByteArray(50) { it.toByte() }
        val file = File(tempDir(), "p1-made-up.wav")
        file.writeBytes(audio)
        var cut = false
        desktop.dropWhen = { type, body ->
            if (type == "uploadAudio" && body.int("index") == 3 && !cut) { cut = true; true } else false
        }
        engine.setForeground(true)
        assertTrue(eventually { connected })
        val rec = recording(
            "p1", file, startedAt = 10_000, endedAt = 70_000, attendees = listOf(Attendee(name = "Ada")), myNotes = "remember kiwis",
            transcript = listOf(LocalRecording.Line(0, 900, "hello")), summary = "Draft.", language = "de-DE",
        )
        engine.upload(rec)
        assertTrue(eventually { store.localRecordings().firstOrNull()?.uploadedAt != null })
        assertEquals(mapOf("p1" to 1), desktop.imported)
        assertContentEquals(audio, desktop.importedAudio["p1"])
        assertEquals(listOf(0, 1, 2, 3, 0, 1, 2, 3, 4), desktop.requests("uploadAudio").map { it.int("index") ?: -1 })
        val meeting = desktop.requests("uploadMeeting").first()
        val m = meeting["meeting"].objectOrNull()!!
        assertEquals(70_000, m.int("endedAt"))
        assertEquals("remember kiwis", meeting.str("myNotes"))
        assertEquals("Draft.", meeting.str("summary"))
        // so the computer transcribes it in the language it was spoken in
        assertEquals("de-DE", m.str("language"))
        assertEquals("""[{"name":"Ada","email":null}]""", m["attendees"].toString())
    }

    @Test fun aMeetingTheDesktopAlreadyHasSendsNoAudio() = engineTest {
        desktop.imported["p1"] = 1
        store.saveLocalRecording(recording("p1", File(tempDir(), "nonexistent/p1.wav")))
        engine.setForeground(true)
        assertTrue(eventually { store.localRecordings().firstOrNull()?.uploadedAt != null })
        assertTrue(desktop.requests("uploadAudio").isEmpty())
    }

    @Test fun aNewEpochStartsTheCopyAfresh() = engineTest(seed = { d -> d.addMeeting("m1", "New one"); d.epoch = "epoch-2" }) {
        store.apply(changes("""[{"entity":"meeting","id":"old","record":{"id":"old","title":"Old","startedAt":1000}}]"""), 40, "epoch-1")
        engine.setForeground(true)
        assertTrue(eventually { connected && store.meetings().map { it.id } == listOf("m1") })
        assertEquals(0, desktop.requests("pull").first().int("since"))
        assertEquals("epoch-2", store.epoch)
    }

    @Test fun aChangedPushPullsAgain() = engineTest(seed = { d -> d.addMeeting("m1", "One") }) {
        engine.setForeground(true)
        assertTrue(eventually { connected && store.meetings().size == 1 })
        desktop.addMeeting("m2", "Two")
        desktop.sessions.last().onChanged?.invoke()
        assertTrue(eventually { store.meetings().size == 2 })
    }

    @Test fun aChangedPushFromAnotherThreadIsHandledOnTheEngine() = engineTest(seed = { d -> d.addMeeting("m1", "One") }) {
        engine.setForeground(true)
        assertTrue(eventually { connected && store.meetings().size == 1 })
        desktop.addMeeting("m2", "Two")
        val s = desktop.sessions.last()
        // NoiseSession calls onChanged on its reader
        Thread { s.onChanged?.invoke() }.apply { start(); join() }
        assertTrue(eventually { store.meetings().size == 2 })
    }

    @Test fun askAndAudioGoThroughTheSession() = engineTest(seed = { d -> d.audioFiles["m1"] = "made-up audio bytes".encodeToByteArray() }) {
        assertFailsWith<SyncError.NotConnected> { engine.ask("why?", null) }
        engine.setForeground(true)
        assertTrue(eventually { connected })
        val answer = engine.ask("Which fruit?", AskScope(meetingIds = listOf("m1")))
        assertEquals("Made-up answer to: Which fruit?", answer.answer)
        assertEquals(1200, answer.sources.first().atMs)
        val scope = desktop.requests("ask").first()["scope"].objectOrNull()!!
        assertEquals("""["m1"]""", scope["meetingIds"].toString())
        assertFalse("folderId" in scope)
        val file = engine.audioFile("m1")
        assertContentEquals("made-up audio bytes".encodeToByteArray(), file.readBytes())
        // fetched once
        engine.audioFile("m1")
        assertEquals(1, desktop.requests("audio").size)
    }

    @Test fun deletingCachedAudioOnThePhoneKeepsTheComputerCopy() {
        val bytes = "audio".encodeToByteArray()
        engineTest(seed = { d -> d.addMeeting("m1", "Walk"); d.audioFiles["m1"] = bytes }) {
            engine.setForeground(true)
            assertTrue(eventually { connected })
            val them = engine.audioFile("m1")
            val mic = engine.audioFile("m1", track = "me")
            val other = File(engine.audioFolder, "m10-them.wav")
            other.writeBytes(bytes)

            engine.deleteAudio("m1")
            engine.deleteAudio("m1")
            assertFalse(them.exists())
            assertFalse(mic.exists())
            assertContentEquals(bytes, other.readBytes())
            assertContentEquals(bytes, desktop.audioFiles["m1"])
            assertEquals("Walk", store.meeting("m1")?.title)
            assertFalse(store.staysOnPhone("m1"))
            assertEquals(SyncError.Remote("gone"), assertFailsWith<SyncError.Remote> { engine.audioFile("m1") })
            assertEquals(2, desktop.requests("audio").size)
            store.forgetDesktop()
            assertFalse(store.audioDeleted("m1"))
        }
    }

    @Test fun aFailedRemovalCanBeRetriedWithoutRemovingADirectory() = engineTest {
        val track = File(engine.audioFolder, "m1-me.wav")
        assertTrue(track.mkdirs())
        assertFailsWith<IOException> { engine.deleteAudio("m1") }
        assertTrue(track.exists())
        assertFalse(store.audioDeleted("m1"))
        assertTrue(track.delete())
        track.writeBytes(byteArrayOf(1))
        engine.deleteAudio("m1")
        assertFalse(track.exists())
        assertTrue(store.audioDeleted("m1"))
    }

    @Test fun deletingUnsentAudioKeepsTheDraftWithoutRetryingItsUpload() = engineTest {
        val original = File(tempDir(), "p1.wav")
        original.writeBytes(byteArrayOf(1))
        val now = System.currentTimeMillis()
        val rec = recording("p1", original, startedAt = now, endedAt = now, myNotes = "My note",
            transcript = listOf(LocalRecording.Line(0, 800, "Hello")), summary = "A summary")
        store.saveLocalRecording(rec)
        engine.deleteAudio("p1")
        assertFalse(original.exists())
        store.editMine("p1", "Edited")
        engine.setForeground(true)
        assertTrue(eventually { connected })
        assertTrue(desktop.requests("uploadMeeting").isEmpty())
        assertTrue(desktop.requests("op").isEmpty())
        store.forgetDesktop()
        assertTrue(store.staysOnPhone("p1"))
        assertEquals("Walk", store.meeting("p1")?.title)
        assertEquals("Edited", store.notes("p1")?.mine)
        assertEquals("A summary", store.notes("p1")?.summary)
        assertEquals("Hello", store.segments("p1").firstOrNull()?.text)
    }

    @Test fun fetchedAudioIsNamedByTheComputersKindAndReportsProgress() = engineTest(seed = { d ->
        d.audioFiles["m1"] = "made-up wav bytes".encodeToByteArray(); d.audioExt["m1"] = "wav"
    }) {
        engine.setForeground(true)
        assertTrue(eventually { connected })
        assertNull(engine.cachedAudio("m1"))
        val seen = mutableListOf<Double>()
        val file = engine.audioFile("m1", progress = { seen.add(it) })
        assertEquals("wav", file.extension)
        assertTrue(seen.last() == 1.0 && seen.size > 1 && seen == seen.sorted())
        assertEquals(file, engine.cachedAudio("m1"))
    }

    @Test fun audioThePhoneCantPlayIsRefusedAndNothingIsKept() = engineTest(seed = { d ->
        d.audioFiles["m1"] = "made-up caf bytes".encodeToByteArray(); d.audioExt["m1"] = "caf"
    }) {
        engine.setForeground(true)
        assertTrue(eventually { connected })
        assertFailsWith<SyncError.UnplayableAudio> { engine.audioFile("m1") }
        assertNull(engine.cachedAudio("m1"))
        assertTrue(engine.audioFolder.list().isNullOrEmpty())
    }
}

class SyncStatusTests {
    private val strings = SyncStrings.English

    @Test fun noKeysMeansNotPairedAndTheComputersOnTheWiFiAreListed() = engineTest(paired = false) {
        assertEquals(ConnectionStatus.NotPaired, status)
        engine.setForeground(true)
        engine.lookForComputers(true)
        assertTrue(eventually { engine.discovered.value.map { it.id } == listOf("desk-1") })
        assertEquals(ConnectionStatus.NotPaired, status)
        assertEquals(0, network.opens)
    }

    @Test fun unpairedItLooksForComputersOnlyWhenAsked() = engineTest(paired = false) {
        // looking may make Android ask for the local network, so it waits until the person chose to connect
        engine.setForeground(true)
        delay(50)
        assertFalse(network.isBrowsing)
        assertTrue(engine.discovered.value.isEmpty())
        engine.lookForComputers(true)
        assertTrue(eventually { engine.discovered.value.map { it.id } == listOf("desk-1") })
        engine.lookForComputers(false)
        assertFalse(network.isBrowsing)
        assertTrue(engine.discovered.value.isEmpty())
        // asked while in the background: it starts once Euraika-Notetaker is on screen
        engine.setForeground(false)
        engine.lookForComputers(true)
        assertFalse(network.isBrowsing)
        engine.setForeground(true)
        assertTrue(eventually { network.isBrowsing })
    }

    @Test fun unpairingStopsLookingUnlessAsked() = engineTest(seed = { d -> d.addMeeting("m1", "One") }) {
        engine.setForeground(true)
        assertTrue(eventually { connected })
        engine.unpair()
        assertFalse(network.isBrowsing)
        assertTrue(engine.discovered.value.isEmpty())
    }

    @Test fun aPairingMadeWhileLookingKeepsLookingAfterTheConnectScreenCloses() = engineTest(paired = false) {
        engine.setForeground(true)
        engine.lookForComputers(true)
        assertTrue(eventually { engine.discovered.value.isNotEmpty() })
        engine.pair(engine.discovered.value[0], "123456")
        engine.lookForComputers(false)
        assertTrue(network.isBrowsing)
        assertTrue(eventually { connected })
    }

    @Test fun pairedButNotFoundSearchesThenSaysOfflineWithTheLastSync() = engineTest {
        network.shown = emptyList()
        val last = 1_800_000_000_000L
        prefs.set(SyncEngine.LAST_SYNC_KEY, last.toString())
        engine.setForeground(true)
        assertEquals(ConnectionStatus.Searching, status)
        assertTrue(eventually { status == ConnectionStatus.Offline("Test Mac", last) })
    }

    @Test fun anEarlierBuildsLastSyncStillCounts() = engineTest {
        network.shown = emptyList()
        val last = 1_800_000_000_000L
        prefs.set(SyncEngine.LEGACY_LAST_SYNC_KEY, last.toString())
        engine.setForeground(true)
        assertTrue(eventually { status == ConnectionStatus.Offline("Test Mac", last) })
    }

    @Test fun theHandshakeShowsConnectingThenPullingShowsHowManyMeetings() = engineTest(seed = { d -> for (i in 1..3) d.addMeeting("m$i", "Meeting $i") }) {
        val handshake = Gate()
        val secondPage = Gate()
        network.holdOpen = { handshake.await() }
        desktop.hold = { type, body -> if (type == "pull" && body.int("since") == 2) secondPage.await() }
        engine.setForeground(true)
        assertTrue(eventually { status == ConnectionStatus.Connecting("Test Mac") })
        handshake.open()
        assertTrue(eventually { status == ConnectionStatus.Connected("Test Mac", 2) })
        assertEquals("Syncing 2 meetings…", status.label())
        secondPage.open()
        assertTrue(eventually { status == ConnectionStatus.Connected("Test Mac", null) })
        assertEquals("Connected to Test Mac · Synced just now", status.label())
    }

    @Test fun aRefusedKeySaysToPairAgain() = engineTest {
        network.openError = SyncError.Unrecognised
        engine.setForeground(true)
        assertTrue(eventually { status == ConnectionStatus.Error("This computer doesn't recognise this phone any more. Pair again.") })
        // the message stays while it tries again now and then: someone else on the Wi-Fi can make a computer that
        // knows this phone close on it, and then it connects once they stop
        val tries = network.opens
        assertTrue(eventually { network.opens > tries + 1 })
        assertEquals(ConnectionStatus.Error(strings.unrecognised), status)
        network.openError = null
        assertTrue(eventually { connected })
    }

    @Test fun aComputerOnAnotherVersionSaysToUpdate() = engineTest {
        network.openError = SyncError.Remote("schema")
        engine.setForeground(true)
        assertTrue(eventually { status == ConnectionStatus.Error(strings.updateNeeded) })
        val tries = network.opens
        delay(100)
        assertEquals(tries, network.opens)
    }

    @Test fun oneRefusalThatWasReallyADropDoesNotSayPairAgain() = engineTest {
        network.openError = SyncError.Unrecognised
        network.holdOpen = { if (network.opens == 2) network.openError = null }
        engine.setForeground(true)
        assertTrue(eventually { connected })
    }

    @Test fun aComputerThatCanNotBeReachedIsRetriedAndGoesOfflineThenConnectsWhenBack() = engineTest {
        network.openError = SyncError.Timeout
        engine.setForeground(true)
        assertTrue(eventually { status is ConnectionStatus.Offline })
        assertTrue(eventually { network.opens > 1 })
        network.openError = null
        assertTrue(eventually { connected })
    }

    @Test fun aDroppedSessionLooksAgainAndReconnects() = engineTest {
        engine.setForeground(true)
        assertTrue(eventually { connected })
        desktop.sessions.last().close()
        assertEquals(ConnectionStatus.Searching, status)
        assertTrue(eventually { connected && network.opens == 2 })
    }

    @Test fun aSessionClosedFromAnotherThreadLooksAgain() = engineTest {
        engine.setForeground(true)
        assertTrue(eventually { connected })
        // NoiseSession calls onClose on whichever thread closed it
        val s = desktop.sessions.last()
        val onClose = s.onClose
        s.onClose = null
        s.close()
        Thread { onClose?.invoke() }.apply { start(); join() }
        assertTrue(eventually { connected && network.opens == 2 })
    }

    @Test fun goingToTheBackgroundStopsEverythingAndComingBackReconnects() = engineTest {
        engine.setForeground(true)
        assertTrue(eventually { connected })
        engine.setForeground(false)
        assertTrue(desktop.sessions.last().closed)
        assertFalse(network.isBrowsing)
        val s = status
        if (s !is ConnectionStatus.Offline || s.name != "Test Mac") fail("expected offline, got $s")
        engine.setForeground(true)
        assertTrue(eventually { connected && network.opens == 2 })
    }

    @Test fun aNetworkChangeTriesAgainAtOnce() = engineTest(config = testConfig().copy(retryFrom = 30.seconds, retryUpTo = 30.seconds)) {
        network.openError = SyncError.Timeout
        engine.setForeground(true)
        assertTrue(eventually { network.opens == 1 })
        network.openError = null
        network.changePath()
        assertTrue(eventually { connected })
    }

    @Test fun pairingKeepsTheKeysAndConnects() = engineTest(paired = false) {
        engine.setForeground(true)
        engine.lookForComputers(true)
        assertTrue(eventually { engine.discovered.value.isNotEmpty() })
        engine.pair(engine.discovered.value[0], "123456")
        val saved = assertNotNull(vault.load())
        assertEquals("desk-1", saved.desktopId)
        assertContentEquals(ByteArray(32) { 9 }, saved.desktopKey)
        assertContentEquals(network.pairCalls[0].second, KeyPair.fromPrivate(JvmSodium, saved.phonePrivateKey).publicKey)
        assertEquals("123456", network.pairCalls[0].first)
        assertTrue(eventually { connected })
    }

    @Test fun pairingAgainWithTheSameComputerKeepsEditsNotSentYet() = engineTest(seed = { d -> d.addMeeting("m1", "One"); d.addNotes("m1", "desk") }) {
        engine.setForeground(true)
        assertTrue(eventually { connected && store.meetings().size == 1 })
        engine.setForeground(false)
        store.editMine("m1", "typed offline")
        // the computer can't take the edit yet, so it is still waiting when pairing happens
        desktop.opReply = { throw SyncError.Remote("busy") }
        engine.setForeground(true)
        engine.lookForComputers(true)
        assertTrue(eventually { engine.discovered.value.isNotEmpty() })
        engine.pair(engine.discovered.value[0], "123456")
        assertEquals(listOf("typed offline"), store.pendingOps().map { it.op.text })
        assertEquals("typed offline", store.notes("m1")?.mine)
    }

    @Test fun aWrongCodeLeavesItUnpaired() = engineTest(paired = false) {
        network.pairResult = { throw PairingError.WrongCode }
        engine.setForeground(true)
        engine.lookForComputers(true)
        assertTrue(eventually { engine.discovered.value.isNotEmpty() })
        assertFailsWith<PairingError.WrongCode> { engine.pair(engine.discovered.value[0], "000000") }
        assertNull(vault.load())
        assertEquals(ConnectionStatus.NotPaired, status)
    }

    @Test fun unpairWipesTheKeysAndTheCopy() = engineTest(seed = { d -> d.addMeeting("m1", "One"); d.audioFiles["m1"] = "made-up audio".encodeToByteArray() }) {
        engine.setForeground(true)
        assertTrue(eventually { connected && store.meetings().size == 1 })
        val audio = engine.audioFile("m1")
        assertTrue(audio.exists())
        engine.unpair()
        // the computer's recordings don't stay on the phone either
        assertFalse(audio.exists())
        assertEquals(ConnectionStatus.NotPaired, status)
        assertNull(vault.load())
        assertTrue(store.meetings().isEmpty())
        assertTrue(desktop.sessions.last().closed)
    }

    @Test fun aRoundThatFailsNeverSaysSyncedJustNowAndTriesAgain() = engineTest(seed = { d -> d.addMeeting("m1", "One"); d.pullError = SyncError.Remote("failed") }) {
        engine.setForeground(true)
        assertTrue(eventually { status is ConnectionStatus.Error })
        assertEquals(ConnectionStatus.Error(strings.syncFailed("Test Mac")), status)
        assertFalse("Synced just now" in status.label())
        assertNull(engine.lastSync)
        desktop.pullError = null
        assertTrue(eventually { connected && store.meetings().size == 1 })
        assertNotNull(engine.lastSync)
    }

    @Test fun aDeniedLocalNetworkSaysHowToAllowIt() = engineTest {
        val shown = network.shown
        network.shown = emptyList()
        engine.setForeground(true)
        network.denyLocalNetwork(true)
        assertEquals(ConnectionStatus.Error(strings.localNetwork), status)
        assertTrue(engine.localNetworkDenied.value)
        // it doesn't turn into "Not on the same Wi-Fi" later
        delay(400)
        assertEquals(ConnectionStatus.Error(strings.localNetwork), status)
        network.denyLocalNetwork(false)
        assertFalse(engine.localNetworkDenied.value)
        network.show(shown)
        assertTrue(eventually { connected })
    }

    @Test fun aConnectionRefusedByThePermissionSaysSoToo() = engineTest {
        network.openError = SyncError.LocalNetworkDenied
        engine.setForeground(true)
        assertTrue(eventually { status == ConnectionStatus.Error(strings.localNetwork) })
    }

    @Test fun unpairedTheDeniedPermissionIsShownWithoutLeavingNotPaired() = engineTest(paired = false) {
        engine.setForeground(true)
        network.denyLocalNetwork(true)
        assertEquals(ConnectionStatus.NotPaired, status)
        assertTrue(engine.localNetworkDenied.value)
    }

    @Test fun anUploadIsDoneOnlyOnceTheDesktopSaysImported() = engineTest {
        val file = File(tempDir(), "p1-made-up.wav")
        file.writeBytes(byteArrayOf(1, 2, 3))
        desktop.uploadAudioReply = { body -> obj("received" to (body.int("index") ?: 0), "done" to true) }
        store.saveLocalRecording(recording("p1", file))
        engine.setForeground(true)
        assertTrue(eventually { desktop.requests("uploadAudio").isNotEmpty() })
        delay(50)
        assertNull(store.localRecordings().firstOrNull()?.uploadedAt)
        // said so, and sent again after its wait
        assertTrue(eventually { status == ConnectionStatus.Error(strings.uploadFailed("Test Mac")) })
        assertTrue(eventually { desktop.requests("uploadMeeting").size >= 2 })
    }

    @Test fun aRecordingStillGoingIsNotUploaded() = engineTest {
        store.saveLocalRecording(recording("p1", File(tempDir(), "nonexistent/p1.wav"), endedAt = null))
        engine.setForeground(true)
        assertTrue(eventually { connected })
        assertTrue(desktop.requests("uploadMeeting").isEmpty())
    }

    @Test fun aRecordingWhoseNotesAreBeingWrittenWaitsAndThenGoesWithItsTitle() = engineTest {
        var holding = true
        engine.holdsUpload = { holding }
        val file = File(tempDir(), "p1-made-up.wav")
        file.writeBytes(byteArrayOf(1, 2, 3))
        var rec = recording("p1", file, title = "Meeting at 3:04 PM")
        store.saveLocalRecording(rec)
        engine.setForeground(true)
        assertTrue(eventually { connected })
        assertTrue(desktop.requests("uploadMeeting").isEmpty())
        rec = rec.copy(title = "Budget walk", titleSource = LocalRecording.TitleSource.Model)
        store.saveLocalRecording(rec)
        holding = false
        engine.syncNow()
        val meeting = desktop.requests("uploadMeeting").first()["meeting"].objectOrNull()!!
        assertEquals("Budget walk", meeting.str("title"))
        assertEquals("model", meeting.str("titleSource"))
    }
}
