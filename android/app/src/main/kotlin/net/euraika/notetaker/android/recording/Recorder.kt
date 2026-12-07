package net.euraika.notetaker.android.recording

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The microphone straight to 16 kHz mono 16-bit WAV: the format the computer turns every upload into
 * (ios/EuraikaNotetakerKit PhoneAudio), so nothing needs converting before upload. The header is rewritten every few
 * seconds and on stop, so a recording cut short by a crash is still a valid file up to its last update
 * ([repair] fixes the rest).
 */
class Recorder(
    /** Every buffer of samples, on the recording thread (the live transcriber reads these). */
    private val onPcm: (ShortArray, Int) -> Unit = { _, _ -> },
    /** Level in dBFS (-160…0) about 20 times a second, on the recording thread. */
    private val onLevel: (Float) -> Unit = {},
) {
    companion object {
        const val SAMPLE_RATE = 16000
        const val HEADER_BYTES = 44

        fun header(dataBytes: Long): ByteArray {
            val b = java.nio.ByteBuffer.allocate(HEADER_BYTES).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()); b.putInt((36 + dataBytes).coerceAtMost(0xFFFFFFFFL).toInt())
            b.put("WAVE".toByteArray())
            b.put("fmt ".toByteArray()); b.putInt(16); b.putShort(1); b.putShort(1)
            b.putInt(SAMPLE_RATE); b.putInt(SAMPLE_RATE * 2); b.putShort(2); b.putShort(16)
            b.put("data".toByteArray()); b.putInt(dataBytes.coerceAtMost(0xFFFFFFFFL).toInt())
            return b.array()
        }

        /** Makes the header of a WAV left by a crash match what's in the file. */
        fun repair(file: File) {
            if (!file.exists() || file.length() < HEADER_BYTES) return
            RandomAccessFile(file, "rw").use { f ->
                val data = (f.length() - HEADER_BYTES) and 1L.inv()
                f.seek(0); f.write(header(data))
            }
        }

        fun durationMs(file: File): Long =
            if (file.length() <= HEADER_BYTES) 0 else (file.length() - HEADER_BYTES) / 2 * 1000 / SAMPLE_RATE
    }

    @Volatile private var running = false
    @Volatile var paused = false
    @Volatile var dataBytes = 0L
        private set
    private var thread: Thread? = null
    private var record: AudioRecord? = null

    val elapsedMs: Long get() = dataBytes / 2 * 1000 / SAMPLE_RATE

    /** Starts recording into [file] (created or appended to: resuming adds to the same file). */
    @SuppressLint("MissingPermission") // callers check RECORD_AUDIO first
    fun start(file: File) {
        check(!running)
        val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        require(min > 0) { "no microphone" }
        val r = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, max(min, SAMPLE_RATE)) // at least half a second of room
        require(r.state == AudioRecord.STATE_INITIALIZED) { "microphone unavailable" }
        // a room full of people: noise suppression helps, echo cancelling doesn't hurt when nothing plays
        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(r.audioSessionId)?.enabled = true
        if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(r.audioSessionId)?.enabled = true
        record = r

        val out = RandomAccessFile(file, "rw")
        if (out.length() < HEADER_BYTES) { out.setLength(0); out.write(header(0)) }
        dataBytes = (out.length() - HEADER_BYTES) and 1L.inv()
        out.seek(HEADER_BYTES + dataBytes)

        running = true
        r.startRecording()
        thread = Thread({
            val buf = ShortArray(SAMPLE_RATE / 20) // 50 ms
            val bytes = ByteArray(buf.size * 2)
            var sinceHeader = 0L
            try {
                while (running) {
                    val n = r.read(buf, 0, buf.size)
                    if (n <= 0) continue
                    if (paused) { onLevel(-160f); continue }
                    for (i in 0 until n) {
                        bytes[2 * i] = (buf[i].toInt() and 0xff).toByte()
                        bytes[2 * i + 1] = (buf[i].toInt() shr 8).toByte()
                    }
                    out.write(bytes, 0, n * 2)
                    dataBytes += n * 2
                    sinceHeader += n * 2
                    if (sinceHeader >= SAMPLE_RATE * 2 * 5) { // every 5 s
                        val at = out.filePointer
                        out.seek(0); out.write(header(dataBytes)); out.seek(at)
                        sinceHeader = 0
                    }
                    var sum = 0.0
                    for (i in 0 until n) { val s = buf[i] / 32768.0; sum += s * s }
                    val rms = sqrt(sum / n)
                    onLevel(if (rms <= 1e-8) -160f else (20 * log10(rms)).toFloat())
                    onPcm(buf, n)
                }
            } finally {
                runCatching { out.seek(0); out.write(header(dataBytes)) }
                runCatching { out.fd.sync() }
                out.close()
            }
        }, "euraika-notetaker-recorder").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    /** Stops and finishes the file; returns its length in milliseconds. */
    fun stop(): Long {
        if (!running) return elapsedMs
        running = false
        runCatching { record?.stop() }
        thread?.join(2000)
        record?.release()
        record = null
        thread = null
        return elapsedMs
    }
}
