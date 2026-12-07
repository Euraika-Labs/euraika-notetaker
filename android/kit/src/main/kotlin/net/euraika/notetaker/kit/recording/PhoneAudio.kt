package net.euraika.notetaker.kit.recording

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * What goes to the computer is 16 kHz mono 16-bit WAV, the audio desktop turns every uploaded file into, so Windows
 * and Linux transcribe it too. Decoding the phone's recording (AAC) is the app's part (MediaExtractor + MediaCodec,
 * behind [PcmSource]); this resamples, mixes down and writes the file, streaming, so hours of audio never sit in memory.
 */
object PhoneAudio {
    const val SAMPLE_RATE = 16_000

    sealed class ExportError(message: String, cause: Throwable? = null) : IOException(message, cause) {
        class NoAudio(cause: Throwable? = null) : ExportError("no audio", cause)
        class Convert(message: String) : ExportError(message)
    }

    /** Decoded audio, block by block. */
    fun interface PcmSource {
        /**
         * The next block, or null at the end. May throw when the file is cut short (a crash while recording): what was
         * read before it is kept, and the file ends where its last whole piece does.
         */
        fun read(): PcmBlock?
    }

    /** Interleaved 16-bit PCM: [frames] frames of [channels] samples each, from the start of [samples]. */
    class PcmBlock(val samples: ShortArray, val frames: Int, val sampleRate: Int, val channels: Int)

    /** Writes [source] to [target] as 16 kHz mono 16-bit WAV. Throws [ExportError.NoAudio] when nothing decodes. */
    fun wav(source: PcmSource, target: File) {
        var readError: Throwable? = null
        var written = 0L
        RandomAccessFile(target, "rw").use { out ->
            out.setLength(0)
            out.write(header(0))
            var resampler: Resampler? = null
            while (true) {
                val block = try {
                    source.read()
                } catch (e: Exception) {
                    readError = e
                    null
                } ?: break
                if (block.frames <= 0) continue
                if (block.sampleRate <= 0 || block.channels <= 0) throw ExportError.Convert("bad format ${block.sampleRate} Hz × ${block.channels}")
                val r = resampler?.takeIf { it.fromRate == block.sampleRate && it.channels == block.channels }
                    ?: Resampler(block.sampleRate, block.channels).also { resampler = it }
                val pcm = r.process(block.samples, block.frames)
                if (pcm.isNotEmpty()) {
                    out.write(littleEndian(pcm))
                    written += pcm.size * 2L
                }
            }
            if (written == 0L) throw ExportError.NoAudio(readError)
            if (written > Int.MAX_VALUE - 36) throw ExportError.Convert("too long for a WAV file")
            out.seek(0)
            out.write(header(written.toInt()))
        }
    }

    /** The canonical 44-byte header: PCM, mono, 16 kHz, 16-bit. */
    fun header(dataBytes: Int): ByteArray {
        val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + dataBytes)
        b.put("WAVE".toByteArray(Charsets.US_ASCII))
        b.put("fmt ".toByteArray(Charsets.US_ASCII)).putInt(16).putShort(1).putShort(1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2)
            .putShort(2).putShort(16)
        b.put("data".toByteArray(Charsets.US_ASCII)).putInt(dataBytes)
        return b.array()
    }

    private fun littleEndian(pcm: ShortArray): ByteArray {
        val b = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        b.asShortBuffer().put(pcm)
        return b.array()
    }

    /**
     * Mixes down to mono and resamples to 16 kHz: a box filter over one output period (against aliasing when going
     * down), then linear interpolation. Keeps its place across blocks, so a stream comes out seamless.
     */
    class Resampler(val fromRate: Int, val channels: Int) {
        private val step = fromRate.toDouble() / SAMPLE_RATE
        private val box = maxOf(1, step.toInt())
        private val window = DoubleArray(box)
        private var windowAt = 0
        private var windowSum = 0.0
        private var filled = 0

        /** filtered input samples seen so far, and the last one */
        private var inputCount = 0L
        private var previous = 0.0

        /** the input position (in input samples) of the next output sample */
        private var nextAt = 0.0

        fun process(samples: ShortArray, frames: Int): ShortArray {
            val out = ShortArray(((frames + 2) / step).toInt() + 2)
            var n = 0
            for (f in 0 until frames) {
                var mono = 0.0
                for (c in 0 until channels) mono += samples[f * channels + c]
                mono /= channels
                // box filter
                windowSum += mono - window[windowAt]
                window[windowAt] = mono
                windowAt = (windowAt + 1) % box
                if (filled < box) filled += 1
                val current = windowSum / filled
                // output samples that fall between the previous input sample and this one
                val at = inputCount.toDouble()
                while (nextAt <= at) {
                    val t = if (inputCount == 0L) 1.0 else 1 - (at - nextAt)
                    val v = previous + (current - previous) * t
                    out[n++] = v.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    nextAt += step
                }
                previous = current
                inputCount += 1
            }
            return out.copyOf(n)
        }
    }
}
