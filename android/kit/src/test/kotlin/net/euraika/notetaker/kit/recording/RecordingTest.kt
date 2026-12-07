package net.euraika.notetaker.kit.recording

import net.euraika.notetaker.kit.store.LocalRecording
import net.euraika.notetaker.kit.store.Notes
import net.euraika.notetaker.kit.store.Op
import net.euraika.notetaker.kit.store.PendingOp
import net.euraika.notetaker.kit.store.EuraikaNotetakerJson
import net.euraika.notetaker.kit.store.audio
import net.euraika.notetaker.kit.store.changes
import net.euraika.notetaker.kit.store.openStore
import net.euraika.notetaker.kit.store.tempStore
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val T0 = 1_800_000_000_000L
private fun at(s: Double): Long = T0 + (s * 1000).toLong()
private fun line(start: Int, end: Int, text: String) = LocalRecording.Line(start, end, text)

class RecordingStateTest {
    @Test fun countsOnlyTheTimeRecorded() {
        val r = RecordingState()
        assertEquals(RecordingState.Phase.Idle, r.phase)
        assertTrue(r.begin())
        assertEquals(RecordingState.Phase.Starting, r.phase)
        assertTrue(r.started(at(0.0)))
        assertEquals(30_000, r.elapsedMs(at(30.0)))
        assertTrue(r.pause(RecordingState.PauseReason.ByYou, at(30.0)))
        assertEquals(30_000, r.elapsedMs(at(90.0)))
        assertTrue(r.resume(at(90.0)))
        assertEquals(40_000, r.elapsedMs(at(100.0)))
        assertTrue(r.stop(at(100.0)))
        assertEquals(RecordingState.Phase.Stopping, r.phase)
        assertEquals(40_000, r.elapsedMs(at(500.0)))
        assertTrue(r.finished())
        assertEquals(RecordingState.Phase.Finished, r.phase)
    }

    @Test fun aCallPausesAndItsEndResumes() {
        val r = RecordingState()
        r.begin(); r.started(at(0.0))
        assertTrue(r.pause(RecordingState.PauseReason.Interrupted, at(10.0)))
        assertEquals(RecordingState.Phase.Paused(RecordingState.PauseReason.Interrupted), r.phase)
        assertTrue(r.interruptionEnded(at(70.0)))
        assertEquals(RecordingState.Phase.Recording, r.phase)
        assertEquals(20_000, r.elapsedMs(at(80.0)))
    }

    @Test fun aCallWhilePausedByYouStaysPausedAfterIt() {
        val r = RecordingState()
        r.begin(); r.started(at(0.0))
        r.pause(RecordingState.PauseReason.ByYou, at(5.0))
        // already paused: a call doesn't take over the pause
        assertFalse(r.pause(RecordingState.PauseReason.Interrupted, at(6.0)))
        assertFalse(r.interruptionEnded(at(9.0)))
        assertEquals(RecordingState.Phase.Paused(RecordingState.PauseReason.ByYou), r.phase)
    }

    @Test fun eventsOutOfOrderAreRefused() {
        val r = RecordingState()
        assertFalse(r.started(at(0.0)))
        assertFalse(r.pause(RecordingState.PauseReason.ByYou, at(0.0)))
        assertFalse(r.resume(at(0.0)))
        assertFalse(r.stop(at(0.0)))
        r.begin()
        assertFalse(r.begin())
        r.started(at(0.0))
        assertFalse(r.resume(at(1.0)))
        r.stop(at(2.0))
        assertFalse(r.pause(RecordingState.PauseReason.ByYou, at(3.0)))
        assertFalse(r.stop(at(3.0)))
    }

    @Test fun stoppingWhilePausedKeepsTheTimeSoFar() {
        val r = RecordingState()
        r.begin(); r.started(at(0.0))
        r.pause(RecordingState.PauseReason.Interrupted, at(12.0))
        assertTrue(r.stop(at(50.0)))
        assertEquals(12_000, r.elapsedMs(at(60.0)))
    }

    @Test fun aFailedStartCanStartAgain() {
        val r = RecordingState()
        r.begin()
        r.fail("The microphone is off.")
        assertEquals(RecordingState.Phase.Failed("The microphone is off."), r.phase)
        assertTrue(r.begin())
    }
}

class LiveTranscriptTest {
    @Test fun changingLanguagesKeepsTheLastWordsAndContinuesOnTheAudioTimeline() {
        val t = LiveTranscript()
        t.update("one moment", 300, 900, isFinal = false)
        t.restart(1000)
        t.update("bonjour", 100, 900, isFinal = true)
        assertEquals(listOf(line(300, 900, "one moment"), line(1100, 1900, "bonjour")), t.settled)
    }

    @Test fun volatileTextIsReplacedThenSettles() {
        val t = LiveTranscript()
        t.update("we ship", 0, 900, isFinal = false)
        t.update("we ship on thurs", 0, 1500, isFinal = false)
        assertTrue(t.lines.isEmpty())
        assertEquals("we ship on thurs", t.volatile)
        t.update("We ship on Thursday.", 0, 1800, isFinal = true)
        assertEquals("", t.volatile)
        assertEquals(listOf(line(0, 1800, "We ship on Thursday.")), t.lines)
    }

    @Test fun fragmentsOfOneSentenceJoinOneLine() {
        val t = LiveTranscript()
        t.update("So the plan is", 0, 1200, isFinal = true)
        t.update("to ship on Thursday.", 1300, 2600, isFinal = true)
        t.update("Maya writes the post.", 2700, 4000, isFinal = true)
        assertEquals(listOf(line(0, 2600, "So the plan is to ship on Thursday."), line(2700, 4000, "Maya writes the post.")), t.lines)
    }

    @Test fun aLongPauseStartsANewLine() {
        val t = LiveTranscript()
        t.update("Okay so", 0, 800, isFinal = true)
        t.update("next topic", 6000, 7000, isFinal = true)
        assertEquals(2, t.lines.size)
    }

    @Test fun emptyResultsAndOverlapsAreTidied() {
        val t = LiveTranscript()
        t.update("  ", 0, 500, isFinal = true)
        assertTrue(t.lines.isEmpty())
        t.update("First.", 0, 2000, isFinal = true)
        // a restarted recogniser can report a start before the last end
        t.update("Second.", 1500, 3000, isFinal = true)
        assertEquals(2000, t.lines[1].startMs)
        assertTrue(t.lines.all { it.endMs >= it.startMs })
    }

    @Test fun savedLinesIncludeWhatIsStillBeingHeard() {
        val t = LiveTranscript()
        t.update("Done.", 0, 1000, isFinal = true)
        t.update("and one more", 1100, 2000, isFinal = false)
        assertEquals(listOf("Done.", "and one more"), t.settled.map { it.text })
        assertEquals(1, t.lines.size)
    }

    @Test fun aVeryLongRunIsSplitIntoReadableLines() {
        val t = LiveTranscript()
        for (i in 0 until 40) t.update("and then we talked about item $i", i * 1000, i * 1000 + 900, isFinal = true)
        assertTrue(t.lines.size > 1)
        assertTrue(t.lines.all { it.text.length <= LiveTranscript.MAX_LINE + 60 })
    }
}

class LevelTest {
    @Test fun dbfsMapsLikeDesktop() {
        assertEquals(0.0, micLevel(-80.0))
        assertTrue(micLevel(-51.0) < 1e-9)
        assertTrue(abs(micLevel(-12.0) - 1) < 0.0001)
        assertEquals(1.0, micLevel(0.0))
        assertEquals(0.0, micLevel(Double.NEGATIVE_INFINITY))
        assertEquals(0.0, micLevel(Double.NaN))
        // quiet speech gets more travel
        assertTrue(micLevel(-40.0) > (-40 + 51) / 39.0)
        assertTrue(micLevel(-30.0) < micLevel(-20.0))
    }

    @Test fun waveRisesQuicklyAndFallsGently() {
        val w = Wave()
        w.target = 1.0
        w.step(60.0)
        assertTrue(w.level > 0.6)
        w.target = 0.0
        val before = w.level
        w.step(60.0)
        assertTrue(w.level < before && w.level > before * 0.6)
        repeat(100) { w.step(50.0) }
        assertEquals(0.0, w.level)
    }

    @Test fun rmsOfSilenceAndASine() {
        assertEquals(Double.NEGATIVE_INFINITY, dbfs(FloatArray(100)))
        val sine = FloatArray(4800) { sin(it * 2 * PI / 48).toFloat() }
        assertTrue(abs(dbfs(sine) - -3.01) < 0.05)
        val shorts = ShortArray(4800) { (sin(it * 2 * PI / 48) * 32767).toInt().toShort() }
        assertTrue(abs(dbfs(shorts) - -3.01) < 0.05)
    }
}

class DraftNoticeTest {
    @Test fun whatTheSummaryPaneSays() {
        assertNull(DraftNotice.of(hasSummary = true, writing = true, modelAvailable = true, paired = true))
        assertEquals(DraftNotice.Writing, DraftNotice.of(hasSummary = false, writing = true, modelAvailable = true, paired = false))
        assertEquals(DraftNotice.ComputerWillWrite, DraftNotice.of(hasSummary = false, writing = false, modelAvailable = false, paired = true))
        assertEquals(DraftNotice.NeedsOnDeviceModel, DraftNotice.of(hasSummary = false, writing = false, modelAvailable = false, paired = false))
        assertEquals(DraftNotice.ComputerWillWrite, DraftNotice.of(hasSummary = false, writing = false, modelAvailable = true, paired = true))
        assertEquals(DraftNotice.NotWritten, DraftNotice.of(hasSummary = false, writing = false, modelAvailable = true, paired = false))
        assertEquals(DraftNotice.ModelPreparing,
            DraftNotice.of(hasSummary = false, writing = false, modelAvailable = false, modelPreparing = true, paired = false))
        assertEquals(DraftNotice.ComputerWillWrite,
            DraftNotice.of(hasSummary = false, writing = false, modelAvailable = false, modelPreparing = true, paired = true))
        assertEquals(DraftNotice.LanguageNotSupported,
            DraftNotice.of(hasSummary = false, writing = false, modelAvailable = true, languageSupported = false, paired = false))
        assertEquals(DraftNotice.NeedsOnDeviceModel,
            DraftNotice.of(hasSummary = false, writing = false, modelAvailable = false, languageSupported = false, paired = false))
    }
}

class RecordingInProgressTest {
    @Test fun aCrashedRecordingBecomesAMeeting() {
        val folder = File("recordings").absoluteFile
        val p = RecordingInProgress("rec-1", T0, "rec-1.m4a", myNotes = "budget", lines = listOf(line(0, 1000, "Hello.")))
        val back = EuraikaNotetakerJson.decodeFromString(RecordingInProgress.serializer(), EuraikaNotetakerJson.encodeToString(RecordingInProgress.serializer(), p))
        assertEquals(p, back)

        val rec = back.recording(folder, "Meeting at 3:40 PM", durationMs = 65_000)
        assertEquals("rec-1", rec.id)
        assertEquals(T0 + 65_000, rec.endedAt)
        assertEquals(File(folder, "rec-1.m4a"), rec.audioFile)
        assertEquals("budget", rec.myNotes)
        assertEquals(1, rec.transcript.size)
        assertTrue(rec.summary == null && rec.uploadedAt == null)
    }

    @Test fun aRecordingKeepsTheLanguageItWasRecordedIn() {
        val folder = File("recordings").absoluteFile
        val p = RecordingInProgress("rec-1", 100_000, "rec-1.m4a", language = "de-DE")
        val again = EuraikaNotetakerJson.decodeFromString(RecordingInProgress.serializer(), EuraikaNotetakerJson.encodeToString(RecordingInProgress.serializer(), p))
        assertEquals("de-DE", again.language)
        val rec = again.recording(folder, "Walk", 1000)
        assertEquals("de-DE", rec.language)
        assertEquals("de-DE", LocalRecording.fromJson(rec.toJson(folder), folder).language)
        // one saved by an older build has none: the computer hears which it is
        val old = EuraikaNotetakerJson.decodeFromString(RecordingInProgress.serializer(), """{"id":"a","startedAt":0,"audioFile":"a.m4a","myNotes":"","lines":[]}""")
        assertNull(old.language)
    }

    private fun trashInTheFirstBufferIsAtomicAndRecoveryHonorsRestore(ms: Int) {
        val folder = Files.createTempDirectory("euraika-notetaker-rec").toFile()
        val store = openStore(File(folder, "store.sqlite"))
        val p = RecordingInProgress("brief", T0, "brief.m4a", myNotes = "First thought", lines = listOf(line(0, 50, "Hi")),
            trashedAt = T0, finishedDurationMs = ms)
        val audio = File(folder, p.audioFile)
        val journal = File(folder, "brief.json")
        val bytes = byteArrayOf(1, 2, 3)
        audio.writeBytes(bytes)
        journal.writeText(EuraikaNotetakerJson.encodeToString(RecordingInProgress.serializer(), p))
        val recovered = EuraikaNotetakerJson.decodeFromString(RecordingInProgress.serializer(), journal.readText())
        assertTrue(recovered.trashedAt == T0 && recovered.finishedDurationMs == ms)
        fun finish() = recovered.finish(folder, "Brief", ms, store)

        store.db.exec("CREATE TRIGGER fail_trash BEFORE INSERT ON pending_ops BEGIN SELECT RAISE(ABORT, 'test'); END")
        assertFails { finish() }
        assertTrue(store.meeting(p.id) == null && store.localRecordings().isEmpty())
        assertTrue(audio.readBytes().contentEquals(bytes) && journal.exists())
        store.db.exec("DROP TRIGGER fail_trash")
        finish()
        assertTrue(store.hasTrashedMeetings && store.meetings().isEmpty())
        assertEquals(listOf<Long?>(T0), store.meetings(trashed = true).map { it.trashedAt })
        assertEquals("First thought", store.notes(p.id)?.mine)
        assertEquals(listOf("Hi"), store.segments(p.id).map { it.text })
        assertEquals(T0 + (if (ms == 0) 50 else ms), store.meeting(p.id)?.endedAt)
        assertEquals(ms == 0, store.staysOnPhone(p.id))
        assertEquals(ms > 0, audio.exists())
        assertFalse(journal.exists())
        store.enqueue(PendingOp(Op(Op.Kind.Restore, p.id)))
        finish()
        assertEquals(listOf(p.id), store.meetings().map { it.id })
        assertFalse(store.hasTrashedMeetings)
        assertEquals(listOf(Op.Kind.Trash, Op.Kind.Restore), store.pendingOps().map { it.op.kind })
    }

    @Test fun trashInTheFirstBufferWithNoAudio() = trashInTheFirstBufferIsAtomicAndRecoveryHonorsRestore(0)

    @Test fun trashInTheFirstBufferWithAudio() = trashInTheFirstBufferIsAtomicAndRecoveryHonorsRestore(85)

    @Test fun withoutAKnownLengthTheLastLineSetsTheEnd() {
        val p = RecordingInProgress("r", T0, "r.m4a", lines = listOf(line(0, 42_000, "x")))
        val rec = p.recording(File("tmp").absoluteFile, "t", durationMs = null)
        assertEquals(T0 + 42_000, rec.endedAt)
    }
}

class PhoneDraftStoreTest {
    private fun recording(summary: String?) = LocalRecording("p1", "Meeting at 3:40 PM", T0, T0 + 60_000, emptyList(), audio("p1.m4a"),
        "budget", listOf(line(0, 900, "Hello.")), summary)

    /**
     * Uploaded within seconds on the same Wi-Fi, the computer's copy (still transcribing) lands before the phone's
     * draft notes are written: they still show until the computer writes its own.
     */
    @Test fun draftNotesWrittenAfterTheComputerTookTheMeetingStillShow() {
        val store = tempStore()
        store.saveLocalRecording(recording(null))
        store.apply(changes("""
        [{"entity":"meeting","id":"p1","record":{"id":"p1","title":"Meeting at 3:40 PM","startedAt":1000,"endedAt":2000,"attendees":[]}},
         {"entity":"notes","id":"p1","record":{"meetingId":"p1","mine":"budget","summary":null}}]
        """), cursor = 1)
        store.saveLocalRecording(recording("## Budget\n- Agreed"))
        assertEquals("## Budget\n- Agreed", store.notes("p1")?.summary)
        assertEquals(Notes.SummarySource.PhoneDraft, store.notes("p1")?.summarySource)
        assertEquals("budget", store.notes("p1")?.mine)

        // the computer's own notes replace the draft, and a late phone draft never comes back over them
        store.apply(changes("""[{"entity":"notes","id":"p1","record":{"meetingId":"p1","mine":"budget","summary":"## From the computer"}}]"""), cursor = 2)
        store.saveLocalRecording(recording("## Late draft"))
        assertEquals("## From the computer", store.notes("p1")?.summary)
        assertEquals(Notes.SummarySource.Desktop, store.notes("p1")?.summarySource)
    }
}

class RoomTranscriptTest {
    @Test fun bubblesAndTimeLabelsUseDifferentPausesFromThePreviousEnd() {
        val bubbles = RoomBubble.group(listOf(
            line(2000, 6000, "One."),
            line(7499, 10_000, "Two."),
            line(11_500, 13_000, "Three."),
            line(42_999, 44_000, "Four."),
            line(57_000, 60_000, "  "),
            line(74_000, 78_000, "Five."),
        ))
        assertEquals(listOf("One. Two.", "Three.", "Four.", "Five."), bubbles.map { it.text })
        assertEquals(listOf(2000, 11_500, 42_999, 74_000), bubbles.map { it.startMs })
        assertEquals(listOf(true, false, false, true), bubbles.map { it.showsTime })
    }

    @Test fun partialSettlesInTheSameBubbleAndSurvivesSaving() {
        val transcript = LiveTranscript()
        transcript.update("Hello.", 0, 2000, isFinal = true)
        transcript.update("¿Qué tal?", 2800, 4900, isFinal = false)
        val live = RoomBubble.group(transcript.lines).toMutableList()
        RoomBubble.append(transcript.pendingLine!!, live = true, bubbles = live)
        val saved = RoomBubble.group(transcript.settled)
        assertEquals(saved.map { it.id }, live.map { it.id })
        assertEquals("Hello.", live.first().text)
        assertEquals("¿Qué tal?", live.first().liveText)
        assertEquals("Hello. ¿Qué tal?", saved.first().text)
        assertEquals("", saved.first().liveText)
        transcript.update("¿Qué tal?", 2800, 4900, isFinal = true)
        assertNull(transcript.pendingLine)
        assertEquals(saved, RoomBubble.group(transcript.lines))
    }

    @Test fun aNewBubbleKeepsItsStartWhenTheRecognizerFinalizesMidSentence() {
        val transcript = LiveTranscript()
        transcript.update("We were thinking", 0, 1000, isFinal = true)
        transcript.update("maybe Thursday", 2500, 4000, isFinal = false)
        val interrupted = RoomBubble.group(transcript.settled)
        transcript.update("maybe Thursday", 2500, 4000, isFinal = true)
        assertEquals(listOf(0, 2500), interrupted.map { it.startMs })
        assertEquals(interrupted, RoomBubble.group(transcript.lines))
    }

    @Test fun correctionsAndCarriedWordsKeepTheirArrival() {
        val live = LiveWordArrivals()
        live.update("We can", at(1.0))
        live.update("We could ship", at(2.0))
        assertEquals(listOf(at(1.0), at(1.0), at(2.0)), live.words.map { it.arrivedMs })
        live.update("could ship Thursday.", at(3.0))
        assertEquals(listOf(at(1.0), at(2.0), at(3.0)), live.words.map { it.arrivedMs })
    }

    @Test fun wordBoundariesPreserveTheRecognizersText() {
        for (text in listOf("你好，世界！", "«أهلاً بالعالم»", "👍🏽", "", "  It’s  ready.")) {
            val live = LiveWordArrivals()
            live.update(text, at(1.0))
            assertEquals(text, live.words.joinToString("") { it.text })
        }
    }
}
