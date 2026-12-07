package net.euraika.notetaker.android.recording

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.io.IOException
import java.io.OutputStream

/**
 * A live transcript while recording, on the phone, from the same audio the [Recorder] writes.
 * Android 13+ lets a recognizer read our own audio (EXTRA_AUDIO_SOURCE) in a segmented session, so the
 * microphone isn't shared; on-device recognition (no audio leaves the phone) is required. Older phones and phones
 * without an on-device recognizer record without a live transcript: the computer transcribes after upload.
 */
class LiveTranscriber(
    private val context: Context,
    private val language: String?,
    /** A finished line: start and end in ms from the start of this session, and its text. Main thread. */
    private val onLine: (startMs: Long, endMs: Long, text: String) -> Unit,
    /** The words heard so far in the current line. Main thread. */
    private val onPartial: (String) -> Unit,
) {
    companion object {
        fun isAvailable(context: Context): Boolean =
            Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    }

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var pipe: OutputStream? = null
    private var readSide: ParcelFileDescriptor? = null
    @Volatile private var samplesFed = 0L
    private var lineStartMs = 0L
    private var stopped = false

    /** Call on the main thread. Returns false when live transcripts aren't possible here. */
    fun start(): Boolean {
        if (!isAvailable(context)) return false
        stopped = false
        begin()
        return true
    }

    private fun begin() {
        if (Build.VERSION.SDK_INT < 33 || stopped) return
        val (read, write) = ParcelFileDescriptor.createPipe()
        readSide = read
        pipe = ParcelFileDescriptor.AutoCloseOutputStream(write)
        lineStartMs = samplesFed * 1000 / Recorder.SAMPLE_RATE
        val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        r.setRecognitionListener(listener)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, Recorder.SAMPLE_RATE)
            putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
            if (language != null) putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        }
        recognizer = r
        r.startListening(intent)
    }

    /** From the recorder thread: the same samples the file gets. */
    fun feed(buf: ShortArray, n: Int) {
        val out = pipe ?: return
        val bytes = ByteArray(n * 2)
        for (i in 0 until n) {
            bytes[2 * i] = (buf[i].toInt() and 0xff).toByte()
            bytes[2 * i + 1] = (buf[i].toInt() shr 8).toByte()
        }
        try { out.write(bytes) } catch (_: IOException) { /* the recognizer ended; it restarts on the main thread */ }
        samplesFed += n
    }

    fun stop() {
        stopped = true
        runCatching { pipe?.close() }
        pipe = null
        recognizer?.let { runCatching { it.stopListening() }; it.destroy() }
        recognizer = null
        runCatching { readSide?.close() }
    }

    private fun nowMs() = samplesFed * 1000 / Recorder.SAMPLE_RATE

    // the recognizer gave up (silence, a hiccup): start a new session on the same stream position
    private fun restart() {
        recognizer?.destroy(); recognizer = null
        runCatching { pipe?.close() }; pipe = null
        runCatching { readSide?.close() }; readSide = null
        if (!stopped) main.postDelayed({ begin() }, 300)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() { lineStartMs = nowMs() }
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onError(error: Int) { onPartial(""); restart() }
        override fun onResults(results: Bundle?) { take(results); restart() }
        override fun onPartialResults(partialResults: Bundle?) {
            partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onPartial)
        }
        override fun onSegmentResults(segmentResults: Bundle) { take(segmentResults) }
        override fun onEndOfSegmentedSession() { restart() }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun take(b: Bundle?) {
        val text = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
        val end = nowMs()
        if (text.isNotEmpty()) onLine(lineStartMs, end, text)
        onPartial("")
        lineStartMs = end
    }
}
