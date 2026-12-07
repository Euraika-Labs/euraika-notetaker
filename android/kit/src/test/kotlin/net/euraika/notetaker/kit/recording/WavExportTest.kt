package net.euraika.notetaker.kit.recording

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Made-up decoded audio: a quiet 440 Hz tone, in blocks as a decoder hands them over; throws after [cutAfter] seconds. */
private fun tone(seconds: Double, rate: Int = 48_000, channels: Int = 1, cutAfter: Double? = null): PhoneAudio.PcmSource {
    val total = (seconds * rate).toInt()
    val block = rate / 10
    var frame = 0
    return PhoneAudio.PcmSource {
        if (cutAfter != null && frame >= cutAfter * rate) throw IOException("cut short")
        if (frame >= total) return@PcmSource null
        val n = minOf(block, total - frame)
        val samples = ShortArray(n * channels)
        for (i in 0 until n) {
            val v = (sin((frame + i) * 2 * PI * 440 / rate) * 0.3 * 32767).toInt().toShort()
            for (c in 0 until channels) samples[i * channels + c] = v
        }
        frame += n
        PhoneAudio.PcmBlock(samples, n, rate, channels)
    }
}

private fun wavFile(): File = Files.createTempDirectory("euraika-notetaker-wav").toFile().resolve("out.wav")

class WavExportTest {
    @Test fun phoneAudioBecomes16kMono16BitWav() {
        val wav = wavFile()
        PhoneAudio.wav(tone(1.5), wav)
        val d = wav.readBytes()
        val b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        fun ascii(from: Int) = String(d, from, 4, Charsets.US_ASCII)
        assertEquals("RIFF", ascii(0))
        assertEquals("WAVE", ascii(8))
        assertEquals("fmt ", ascii(12))
        assertTrue(b.getShort(20).toInt() == 1 && b.getShort(22).toInt() == 1 && b.getInt(24) == 16_000 && b.getShort(34).toInt() == 16)
        assertEquals("data", ascii(36))
        assertEquals(d.size - 44, b.getInt(40))
        assertEquals(d.size - 8, b.getInt(4))
        // about 1.5 s of samples, and not silence
        val samples = (d.size - 44) / 2
        assertTrue(abs(samples - 24_000) < 2000, "$samples samples")
        val peak = (0 until samples).maxOf { abs(b.getShort(44 + it * 2).toInt()) }
        assertTrue(peak > 3000, "peak $peak")
    }

    @Test fun stereoAt44kIsMixedDownAndResampled() {
        val wav = wavFile()
        PhoneAudio.wav(tone(2.0, rate = 44_100, channels = 2), wav)
        val samples = (wav.length() - 44) / 2
        assertTrue(abs(samples - 32_000) < 100, "$samples samples")
        val b = ByteBuffer.wrap(wav.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val peak = (0 until samples.toInt()).maxOf { abs(b.getShort(44 + it * 2).toInt()) }
        // 0.3 of full scale, kept through the mix-down and the filter
        assertTrue(peak in 8500..10_500, "peak $peak")
    }

    @Test fun aRecordingCutShortByACrashStillConvertsUpToWhereItEnds() {
        val wav = wavFile()
        PhoneAudio.wav(tone(6.0, cutAfter = 3.0), wav)
        val seconds = (wav.length() - 44) / 32_000.0
        // the blocks before the cut, and nothing made up after it
        assertTrue(seconds > 2.9 && seconds < 3.1, "$seconds s")
    }

    @Test fun somethingThatIsNotAudioThrows() {
        assertFailsWith<PhoneAudio.ExportError.NoAudio> { PhoneAudio.wav({ throw IOException("not audio") }, wavFile()) }
        assertFailsWith<PhoneAudio.ExportError.NoAudio> { PhoneAudio.wav({ null }, wavFile()) }
    }

    @Test fun theHeaderIsTheCanonical44Bytes() {
        val h = PhoneAudio.header(4)
        assertEquals(44, h.size)
        assertEquals(40, ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN).getInt(4))
        assertEquals(32_000, ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN).getInt(28))
    }
}
