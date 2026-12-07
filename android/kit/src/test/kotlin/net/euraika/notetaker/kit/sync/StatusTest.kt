package net.euraika.notetaker.kit.sync

import net.euraika.notetaker.kit.store.EuraikaNotetakerJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StatusTest {
    private val now = 1_800_000_000_000L

    @Test fun labelsReadPlainly() {
        assertEquals("On this phone only", ConnectionStatus.NotPaired.label(now))
        assertEquals("Looking for your computer…", ConnectionStatus.Searching.label(now))
        assertEquals("Connecting to MacBook…", ConnectionStatus.Connecting("MacBook").label(now))
        assertEquals("Connected to MacBook · Synced just now", ConnectionStatus.Connected("MacBook", null).label(now))
        assertEquals("Syncing 12 meetings…", ConnectionStatus.Connected("MacBook", 12).label(now))
        assertEquals("Syncing 1 meeting…", ConnectionStatus.Connected("MacBook", 1).label(now))
        assertEquals("Syncing…", ConnectionStatus.Connected("MacBook", 0).label(now))
        assertEquals("Pair again.", ConnectionStatus.Error("Pair again.").label(now))
    }

    @Test fun shortLabelsForANarrowScreenKeepWhatMatters() {
        assertEquals("On this phone only", ConnectionStatus.NotPaired.shortLabel(now))
        assertEquals("Looking…", ConnectionStatus.Searching.shortLabel(now))
        assertEquals("Connecting…", ConnectionStatus.Connecting("A long computer name").shortLabel(now))
        assertEquals("Synced just now", ConnectionStatus.Connected("A long computer name", null).shortLabel(now))
        assertEquals("Syncing 12 meetings…", ConnectionStatus.Connected("MacBook", 12).shortLabel(now))
        assertEquals("Offline · synced 2 h ago", ConnectionStatus.Offline("MacBook", now - 7_200_000).shortLabel(now))
        assertEquals("Offline · not synced yet", ConnectionStatus.Offline("MacBook", null).shortLabel(now))
        assertEquals("Pair again.", ConnectionStatus.Error("Pair again.").shortLabel(now))
    }

    @Test fun onlyAPairedPhoneShowsAConnectionOnHome() {
        assertFalse(ConnectionStatus.NotPaired.isPaired)
        assertFalse(ConnectionStatus.NotPaired.showsPill)
        val paired = listOf(ConnectionStatus.Searching, ConnectionStatus.Connecting("MacBook"), ConnectionStatus.Connected("MacBook", null),
            ConnectionStatus.Connected("MacBook", 3), ConnectionStatus.Offline("MacBook", null), ConnectionStatus.Error("Pair again."))
        for (s in paired) {
            assertTrue(s.isPaired)
            assertTrue(s.showsPill)
        }
    }

    @Test fun offlineSaysWhenItLastSynced() {
        fun offline(agoS: Long?) = ConnectionStatus.Offline("MacBook", agoS?.let { now - it * 1000 }).label(now)
        assertEquals("Not on the same Wi-Fi · last synced 2 h ago", offline(2 * 3600))
        assertEquals("Not on the same Wi-Fi · last synced just now", offline(20))
        assertEquals("Not on the same Wi-Fi · last synced 5 min ago", offline(5 * 60))
        assertEquals("Not on the same Wi-Fi · last synced yesterday", offline(30 * 3600))
        assertEquals("Not on the same Wi-Fi · last synced 3 days ago", offline(3 * 86400))
        assertEquals("Not on the same Wi-Fi · not synced yet", offline(null))
    }

    @Test fun relativeTimeRoundsDownAndNeverGoesNegative() {
        assertEquals("just now", relativeTime(now - 59_000, now))
        assertEquals("1 min ago", relativeTime(now - 60_000, now))
        assertEquals("59 min ago", relativeTime(now - 3_599_000, now))
        assertEquals("1 h ago", relativeTime(now - 3_600_000, now))
        assertEquals("yesterday", relativeTime(now - (48 * 3600 - 1) * 1000L, now))
        // a clock that moved back still reads as now
        assertEquals("just now", relativeTime(now + 300_000, now))
    }

    @Test fun computerNameIsKnownOnceThereIsOne() {
        assertNull(ConnectionStatus.NotPaired.computerName)
        assertNull(ConnectionStatus.Searching.computerName)
        assertEquals("Mac mini", ConnectionStatus.Connecting("Mac mini").computerName)
        assertEquals("Mac mini", ConnectionStatus.Connected("Mac mini", 3).computerName)
        assertEquals("Mac mini", ConnectionStatus.Offline("Mac mini", null).computerName)
        assertNull(ConnectionStatus.Error("x").computerName)
    }

    @Test fun remoteAnswerDecodesTheAskReply() {
        val json = """{"answer":"Bananas.","sources":[{"meetingId":"m1","title":"Fruit","atMs":1200,"text":"we chose bananas"},{"meetingId":"m2","title":"Plan","text":"more"}]}"""
        val a = EuraikaNotetakerJson.decodeFromString(RemoteAnswer.serializer(), json)
        assertEquals("Bananas.", a.answer)
        assertEquals(listOf("m1", "m2"), a.sources.map { it.meetingId })
        assertEquals(1200, a.sources[0].atMs)
        assertNull(a.sources[1].atMs)
    }
}

class CalmStatusTest {
    private val t0 = 1_800_000_000_000L
    private val synced = ConnectionStatus.Connected("MacBook", null)
    private val syncing = ConnectionStatus.Connected("MacBook", 0)
    private val offline = ConnectionStatus.Offline("MacBook", null)

    private fun at(s: Double): Long = t0 + Math.round(s * 1000)

    /** runs the pill's clock: settles at each check it asks for, up to `end` */
    private fun run(calm: CalmStatus, end: Double) {
        while (true) {
            val next = calm.nextCheck ?: break
            if (next > at(end)) break
            calm.settle(next)
        }
    }

    @Test fun theFirstStatusShowsAtOnce() {
        val calm = CalmStatus(ConnectionStatus.Searching, t0)
        assertEquals(ConnectionStatus.Searching, calm.shown)
        assertNull(calm.nextCheck)
    }

    @Test fun aQuickSyncNeverShows() {
        val calm = CalmStatus(synced, t0)
        calm.update(ConnectionStatus.Connecting("MacBook"), at(5.0))
        assertEquals(synced, calm.shown)
        calm.update(syncing, at(5.2))
        calm.update(synced, at(5.5))
        run(calm, 10.0)
        assertEquals(synced, calm.shown)
        assertNull(calm.nextCheck)
    }

    @Test fun aLongSyncShows() {
        val calm = CalmStatus(synced, t0)
        calm.update(syncing, at(5.0))
        calm.settle(at(5.5))
        assertEquals(synced, calm.shown)
        assertEquals(at(5.6), calm.nextCheck)
        calm.settle(at(5.6))
        assertEquals(syncing, calm.shown)
    }

    @Test fun busyStatesInARowCountFromTheFirst() {
        val calm = CalmStatus(offline, t0)
        calm.update(ConnectionStatus.Connecting("MacBook"), at(5.0))
        calm.update(syncing, at(5.4))
        calm.settle(at(5.6))
        assertEquals(syncing, calm.shown)
    }

    @Test fun aShownStatusStaysAtLeastASecond() {
        val calm = CalmStatus(synced, t0)
        calm.update(syncing, at(5.0))
        calm.settle(at(5.6))
        assertEquals(syncing, calm.shown)
        calm.update(synced, at(5.8))
        calm.settle(at(6.2))
        assertEquals(syncing, calm.shown)
        assertEquals(at(6.6), calm.nextCheck)
        calm.settle(at(6.6))
        assertEquals(synced, calm.shown)
    }

    @Test fun neverFlashesBetweenTwoLabels() {
        val calm = CalmStatus(synced, t0)
        val seen = mutableListOf(calm.shown to t0)
        // the computer drops in and out quickly for a few seconds
        var t = 5.0
        for (s in listOf(offline, ConnectionStatus.Connecting("MacBook"), synced, offline, ConnectionStatus.Connecting("MacBook"), syncing, synced, offline, synced)) {
            calm.update(s, at(t))
            t += 0.3
            while (true) {
                val next = calm.nextCheck ?: break
                if (next > at(t)) break
                calm.settle(next)
                if (calm.shown != seen.last().first) seen.add(calm.shown to next)
            }
        }
        run(calm, 30.0)
        if (calm.shown != seen.last().first) seen.add(calm.shown to (calm.nextCheck ?: at(30.0)))
        for ((a, b) in seen.zipWithNext()) assertTrue(b.second - a.second >= 1000, "$a then $b")
    }

    @Test fun theLatestStatusIsAlwaysShownInTheEnd() {
        val calm = CalmStatus(synced, t0)
        calm.update(offline, at(5.0))
        calm.update(ConnectionStatus.Connecting("MacBook"), at(5.1))
        calm.update(syncing, at(5.2))
        calm.update(ConnectionStatus.Offline("MacBook", at(5.2)), at(5.3))
        run(calm, 20.0)
        assertEquals(ConnectionStatus.Offline("MacBook", at(5.2)), calm.shown)
        assertNull(calm.nextCheck)
    }

    @Test fun aSettledChangeShowsWithoutTheBusyWait() {
        val calm = CalmStatus(synced, t0)
        calm.update(offline, at(5.0))
        assertEquals(offline, calm.shown)
    }

    @Test fun errorsShowAtOnce() {
        val calm = CalmStatus(synced, t0)
        calm.update(syncing, at(5.0))
        calm.settle(at(5.6))
        assertEquals(syncing, calm.shown)
        // even while the last one is still in its second
        calm.update(ConnectionStatus.Error("Pair again."), at(5.7))
        assertEquals(ConnectionStatus.Error("Pair again."), calm.shown)
    }
}
