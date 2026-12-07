package net.euraika.notetaker.kit.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerLogicTest {
    @Test fun theSourceIsThePhonesOwnRecordingThenTheCacheThenTheComputer() {
        assertEquals(AudioSource.Phone, PlayerLogic.source(phoneFile = true, cached = true, connected = true, paired = true))
        assertEquals(AudioSource.Cached, PlayerLogic.source(phoneFile = false, cached = true, connected = false, paired = true))
        assertEquals(AudioSource.Computer, PlayerLogic.source(phoneFile = false, cached = false, connected = true, paired = true))
        assertEquals(AudioSource.ComputerAway, PlayerLogic.source(phoneFile = false, cached = false, connected = false, paired = true))
    }

    @Test fun onItsOwnThePhoneNeverWaitsForAComputer() {
        assertEquals(AudioSource.Phone, PlayerLogic.source(phoneFile = true, cached = false, connected = false, paired = false))
        assertEquals(AudioSource.None, PlayerLogic.source(phoneFile = false, cached = false, connected = false, paired = false))
    }

    @Test fun timeReadsAsMinutesAndSecondsThenHours() {
        assertEquals("0:00", PlayerLogic.clock(0))
        assertEquals("3:05", PlayerLogic.clock(185_900))
        assertEquals("1:02:03", PlayerLogic.clock(3_723_000))
        assertEquals("0:00", PlayerLogic.clock(-500))
    }

    @Test fun aLineSeeksOneSecondBeforeItsStartLikeDesktop() {
        assertEquals(64_000, PlayerLogic.seekMs(forLineAt = 65_000))
        assertEquals(0, PlayerLogic.seekMs(forLineAt = 400))
    }

    @Test fun theScrubberMapsBothWaysAndStaysInRange() {
        assertEquals(0.25, PlayerLogic.fraction(30_000, 120_000))
        assertEquals(0.0, PlayerLogic.fraction(5, 0))
        assertEquals(1.0, PlayerLogic.fraction(500_000, 120_000))
        assertEquals(60_000, PlayerLogic.ms(atFraction = 0.5, duration = 120_000))
        assertEquals(120_000, PlayerLogic.ms(atFraction = 2.0, duration = 120_000))
        assertEquals(0, PlayerLogic.ms(atFraction = -1.0, duration = 120_000))
    }

    @Test fun speedCyclesThroughOneOnePointFiveAndTwo() {
        assertEquals(1.5, PlayerLogic.nextRate(1.0))
        assertEquals(2.0, PlayerLogic.nextRate(1.5))
        assertEquals(1.0, PlayerLogic.nextRate(2.0))
        assertEquals(1.0, PlayerLogic.nextRate(0.7))
        assertEquals("1×", PlayerLogic.rateLabel(1.0))
        assertEquals("1.5×", PlayerLogic.rateLabel(1.5))
    }

    @Test fun theLinePlayingIsTheLastOneStartedByNow() {
        val starts = listOf(0, 4_000, 9_000)
        assertEquals(0, PlayerLogic.line(0, starts))
        assertEquals(1, PlayerLogic.line(8_999, starts))
        assertEquals(2, PlayerLogic.line(50_000, starts))
        assertNull(PlayerLogic.line(100, emptyList()))
        // before the first line starts, the first is next
        assertEquals(0, PlayerLogic.line(100, listOf(500, 900)))
    }

    @Test fun onlyKindsAndroidPlaysAreAccepted() {
        for (ok in listOf("m4a", "WAV", "mp3", "mp4", "ogg", "opus", "webm")) assertTrue(PlayerLogic.canPlay(ok), ok)
        for (no in listOf("caf", "", "wma")) assertFalse(PlayerLogic.canPlay(no), no)
    }
}
