package net.euraika.notetaker.android.recording

import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.euraika.notetaker.android.R
import net.euraika.notetaker.android.app.AppModel
import net.euraika.notetaker.android.app.Library
import net.euraika.notetaker.android.ui.Format
import net.euraika.notetaker.kit.language.SpokenLanguage
import net.euraika.notetaker.kit.recording.LiveTranscript
import net.euraika.notetaker.kit.recording.RecordingInProgress
import net.euraika.notetaker.kit.recording.RecordingState
import net.euraika.notetaker.kit.store.EuraikaNotetakerJson
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * One meeting being recorded (the iPhone's RecordingController): the audio, the live transcript, My notes typed
 * meanwhile, and Stop, which saves it as a meeting on Home. What's recorded is kept beside the audio as it goes
 * (`<id>.json`), so nothing is lost if Euraika-Notetaker is killed. The foreground service keeps the microphone going with the
 * screen off. Use it on the main thread.
 */
class RecordingController(private val model: AppModel) {
    private val context = model.context
    private val state = RecordingState()

    /** the state's phase, observable */
    var phase by mutableStateOf<RecordingState.Phase>(RecordingState.Phase.Idle)
        private set

    val transcript = LiveTranscript()

    /** goes up each time the transcript changes, so the screen reads it again */
    var transcriptVersion by mutableIntStateOf(0)
        private set

    private var notesText by mutableStateOf("")
    var myNotes: String
        get() = notesText
        set(value) {
            if (value == notesText) return
            notesText = value
            scheduleSave()
        }

    /** a sentence about the live transcript, or space running low */
    var notice by mutableStateOf<String?>(null)
        private set

    val id: String = UUID.randomUUID().toString().lowercase()
    var startedAt: Long = System.currentTimeMillis()
        private set

    /** empty: the phone's language */
    var spokenSelection by mutableStateOf(model.prefs.getString(SpokenLanguage.PREFERENCES_KEY, "") ?: "")
        private set
    val language: Locale get() = SpokenLanguage.locale(spokenSelection, Locale.getDefault())

    /** the microphone's level in dBFS, read each frame by the meter */
    @Volatile var levelDb: Float = -160f
        private set

    private var library: Library? = null
    private var folder: File? = null
    private var recorder: Recorder? = null
    @Volatile private var transcriber: LiveTranscriber? = null
    private var transcriberOffsetMs = 0
    private var pass = 0
    private var trashedAt: Long? = null
    private var finishedDurationMs: Int? = null
    private var ticker: Job? = null
    private var saving: Job? = null

    val isLive: Boolean get() = state.isLive
    val isPaused: Boolean get() = state.isPaused
    fun elapsedMs(nowMs: Long = System.currentTimeMillis()): Long = state.elapsedMs(nowMs)

    val title: String get() = context.getString(R.string.meeting_at, Format.time(context, startedAt))

    private fun refresh() { phase = state.phase }

    fun start() {
        if (!state.begin()) return
        refresh()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            state.fail(context.getString(R.string.mic_off)); refresh(); return
        }
        val lib = model.library
        library = lib
        val folder = PhoneRecordings.folder(lib)
        this.folder = folder
        val space = folder.usableSpace
        if (space in 1 until NO_SPACE) { state.fail(context.getString(R.string.recording_no_space)); refresh(); return }
        if (space in 1 until LOW_SPACE) notice = context.getString(R.string.recording_low_space)
        val r = Recorder(
            onPcm = { buf, n -> transcriber?.feed(buf, n) },
            onLevel = { levelDb = it },
        )
        try {
            RecordingService.start(context)
            r.start(File(folder, "$id.wav"))
        } catch (e: Exception) {
            Log.e("Euraika-Notetaker", "recording didn't start", e)
            RecordingService.stop(context)
            state.fail(context.getString(R.string.recording_cant_start)); refresh()
            return
        }
        recorder = r
        startedAt = System.currentTimeMillis()
        liveId = id
        state.started(startedAt)
        refresh()
        saveProgress()
        // what's been heard is saved every few seconds, My notes a moment after typing
        ticker = model.scope.launch {
            while (isActive) {
                delay(10_000)
                saveProgress()
            }
        }
        startTranscription()
    }

    fun changeLanguage(selection: String) {
        if (!state.isLive) return
        val previous = language.toLanguageTag()
        spokenSelection = selection
        if (previous == language.toLanguageTag()) return
        transcriber?.stop()
        transcriber = null
        val at = (recorder?.elapsedMs ?: 0L).toInt()
        transcript.restart(at)
        transcriberOffsetMs = at
        notice = null
        transcriptVersion += 1
        startTranscription()
        saveProgress()
    }

    private fun startTranscription() {
        pass += 1
        val p = pass
        if (!LiveTranscriber.isAvailable(context)) {
            notice = context.getString(R.string.transcript_unavailable)
            return
        }
        val t = LiveTranscriber(context, language.toLanguageTag(),
            onLine = { start, end, text ->
                if (pass == p) {
                    transcript.update(text, start.toInt(), end.toInt(), isFinal = true)
                    transcriptVersion += 1
                }
            },
            onPartial = { text ->
                if (pass == p) {
                    // the recognizer's own clock: this session's time
                    val now = ((recorder?.elapsedMs ?: 0L).toInt() - transcriberOffsetMs).coerceAtLeast(0)
                    val from = ((transcript.lines.lastOrNull()?.endMs ?: 0) - transcriberOffsetMs).coerceIn(0, now)
                    transcript.update(text, from, now, isFinal = false)
                    transcriptVersion += 1
                }
            })
        if (t.start()) transcriber = t else notice = context.getString(R.string.transcript_unavailable)
    }

    fun pause() {
        if (!state.pause(RecordingState.PauseReason.ByYou, System.currentTimeMillis())) return
        recorder?.paused = true
        refresh()
        saveProgress()
    }

    fun resume() {
        if (!state.resume(System.currentTimeMillis())) return
        recorder?.paused = false
        refresh()
    }

    /**
     * Saves it as a meeting. Returns the meeting's id, or null if it couldn't be saved (it is then found again at the
     * next launch).
     */
    suspend fun stop(moveToTrash: Boolean = false): String? {
        val now = System.currentTimeMillis()
        if (!state.stop(now)) return null
        refresh()
        if (moveToTrash) trashedAt = now
        ticker?.cancel(); saving?.cancel()
        val r = recorder
        val durationMs = (if (r != null) withContext(Dispatchers.IO) { r.stop() } else 0L).toInt()
        finishedDurationMs = durationMs
        transcriber?.stop()
        transcriber = null
        val progress = currentProgress()
        writeProgress(progress)
        // a recording isn't live once Stop is pressed: if saving fails, the next visit to Home finds it again
        liveId = null
        RecordingService.stop(context)
        val folder = folder ?: return null
        val lib = library ?: return null
        try {
            progress.finish(folder, title, durationMs, lib.store)
        } catch (e: Exception) {
            Log.e("Euraika-Notetaker", "saving the recording failed", e)
            state.fail(context.getString(R.string.recording_save_failed)); refresh()
            return null
        }
        state.finished()
        refresh()
        model.edited()
        // paired, it goes to the computer now if they're connected, else the next time they are
        model.recordings.uploadPending()
        model.syncSoon()
        return id
    }

    /** Leaves without saving anything: only before the recording started (a refused microphone). */
    fun discard() {
        if (state.isLive) return
        ticker?.cancel(); saving?.cancel()
    }

    // MARK: - Kept as it goes

    private fun scheduleSave() {
        saving?.cancel()
        saving = model.scope.launch {
            delay(1000)
            saveProgress()
        }
    }

    private fun currentProgress() = RecordingInProgress(
        id = id, startedAt = startedAt, audioFile = "$id.wav", myNotes = notesText, lines = transcript.settled,
        language = language.toLanguageTag(), trashedAt = trashedAt, finishedDurationMs = finishedDurationMs,
    )

    private fun saveProgress() {
        if (!(state.isLive || state.phase == RecordingState.Phase.Stopping)) return
        writeProgress(currentProgress())
    }

    private fun writeProgress(p: RecordingInProgress) {
        val folder = folder ?: return
        try {
            val tmp = File(folder, "$id.json.tmp")
            tmp.writeText(EuraikaNotetakerJson.encodeToString(RecordingInProgress.serializer(), p))
            if (!tmp.renameTo(File(folder, "$id.json"))) {
                File(folder, "$id.json").delete()
                tmp.renameTo(File(folder, "$id.json"))
            }
        } catch (e: Exception) {
            Log.e("Euraika-Notetaker", "keeping the recording's progress failed", e)
        }
    }

    companion object {
        /** the recording in progress, so a recovery at launch never takes it and the player stays quiet */
        @Volatile var liveId: String? = null
            private set

        /** below this the recording doesn't start; below LOW_SPACE it warns (16 kHz WAV is about 115 MB an hour) */
        private const val NO_SPACE = 50_000_000L
        private const val LOW_SPACE = 300_000_000L
    }
}
