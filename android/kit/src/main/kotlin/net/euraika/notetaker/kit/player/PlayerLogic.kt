package net.euraika.notetaker.kit.player

import java.util.Locale

/** Where a note's audio comes from. */
enum class AudioSource {
    /** recorded on this phone and not yet taken by the computer */
    Phone,

    /** fetched from the computer before and kept in the cache folder */
    Cached,

    /** not here yet, but the computer is */
    Computer,

    /** not here, and the paired computer isn't nearby to fetch it from */
    ComputerAway,

    /** none anywhere: a phone on its own has only what it recorded */
    None,
}

/** What the Note screen's player decides, apart from the media player: source, time, scrubber, speed. */
object PlayerLogic {
    fun source(phoneFile: Boolean, cached: Boolean, connected: Boolean, paired: Boolean): AudioSource = when {
        phoneFile -> AudioSource.Phone
        cached -> AudioSource.Cached
        connected -> AudioSource.Computer
        paired -> AudioSource.ComputerAway
        else -> AudioSource.None
    }

    /** "3:05", or "1:02:03" from an hour. */
    fun clock(ms: Int): String {
        val s = maxOf(0, ms) / 1000
        return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }

    /** Desktop starts a second early, so the first word isn't clipped. */
    fun seekMs(forLineAt: Int): Int = maxOf(0, forLineAt - 1000)

    fun fraction(ms: Int, duration: Int): Double {
        if (duration <= 0) return 0.0
        return (ms.toDouble() / duration).coerceIn(0.0, 1.0)
    }

    fun ms(atFraction: Double, duration: Int): Int {
        val v = atFraction.coerceIn(0.0, 1.0) * maxOf(0, duration)
        return (if (v >= 0) kotlin.math.floor(v + 0.5) else kotlin.math.ceil(v - 0.5)).toInt()
    }

    val rates: List<Double> = listOf(1.0, 1.5, 2.0)

    fun nextRate(rate: Double): Double {
        val i = rates.indexOf(rate)
        if (i < 0) return 1.0
        return rates[(i + 1) % rates.size]
    }

    fun rateLabel(rate: Double): String =
        (if (rate == kotlin.math.round(rate)) rate.toLong().toString() else rate.toString()) + "×"

    /** The line playing at this moment: the last one that has started, else the first. */
    fun line(atMs: Int, starts: List<Int>): Int? {
        if (starts.isEmpty()) return null
        return starts.indexOfLast { it <= atMs }.takeIf { it >= 0 } ?: 0
    }

    /**
     * Kinds Android's media player plays. Unlike the iPhone's AVPlayer it plays the ogg/opus/webm the desktop may serve
     * (Windows and Linux), and it doesn't play caf.
     */
    fun canPlay(ext: String): Boolean = ext.lowercase(Locale.ROOT) in PLAYABLE

    private val PLAYABLE = setOf("m4a", "mp4", "aac", "mp3", "wav", "ogg", "oga", "opus", "webm", "flac")
}
