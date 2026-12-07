package net.euraika.notetaker.kit.recording

import kotlinx.serialization.Serializable
import net.euraika.notetaker.kit.store.LocalRecording
import net.euraika.notetaker.kit.store.Store
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Where a recording on the phone is, and how long it has recorded. Every change is an event that is refused when it
 * doesn't fit (a second Stop, a resume that wasn't paused), so the audio side can send events without checking.
 * Times are epoch ms.
 */
class RecordingState {
    enum class PauseReason {
        ByYou,

        /** a phone call or another app took the microphone */
        Interrupted,
    }

    sealed class Phase {
        data object Idle : Phase()

        /** asking for the microphone and starting the audio */
        data object Starting : Phase()
        data object Recording : Phase()
        data class Paused(val reason: PauseReason) : Phase()

        /** finishing the file and the transcript */
        data object Stopping : Phase()
        data object Finished : Phase()

        /** a sentence the person can act on */
        data class Failed(val message: String) : Phase()
    }

    var phase: Phase = Phase.Idle
        private set
    private var runningSince: Long? = null
    private var bankedMs: Long = 0

    val isPaused: Boolean get() = phase is Phase.Paused

    /** recording or paused: the meeting is still going */
    val isLive: Boolean get() = phase == Phase.Recording || isPaused

    /** Milliseconds recorded: paused time doesn't count. */
    fun elapsedMs(nowMs: Long): Long = bankedMs + (runningSince?.let { maxOf(0, nowMs - it) } ?: 0)

    fun begin(): Boolean = when (phase) {
        Phase.Idle, is Phase.Failed -> {
            phase = Phase.Starting; bankedMs = 0; runningSince = null; true
        }
        else -> false
    }

    fun started(nowMs: Long): Boolean {
        if (phase != Phase.Starting) return false
        phase = Phase.Recording
        runningSince = nowMs
        return true
    }

    fun pause(reason: PauseReason, nowMs: Long): Boolean {
        if (phase != Phase.Recording) return false
        bank(nowMs)
        phase = Phase.Paused(reason)
        return true
    }

    fun resume(nowMs: Long): Boolean {
        if (!isPaused) return false
        phase = Phase.Recording
        runningSince = nowMs
        return true
    }

    /** Only a pause the call made ends with the call: one the person chose stays. */
    fun interruptionEnded(nowMs: Long): Boolean {
        if (phase != Phase.Paused(PauseReason.Interrupted)) return false
        return resume(nowMs)
    }

    fun stop(nowMs: Long): Boolean {
        if (!isLive) return false
        bank(nowMs)
        phase = Phase.Stopping
        return true
    }

    fun finished(): Boolean {
        if (phase != Phase.Stopping) return false
        phase = Phase.Finished
        return true
    }

    fun fail(message: String) {
        runningSince = null
        phase = Phase.Failed(message)
    }

    private fun bank(nowMs: Long) {
        runningSince?.let { bankedMs += maxOf(0, nowMs - it) }
        runningSince = null
    }
}

/** What the Summary pane says about a phone recording's notes while there are none. */
enum class DraftNotice {
    Writing,

    /** paired: the computer writes them once it has the recording */
    ComputerWillWrite,

    /** on its own, on a phone without an on-device model */
    NeedsOnDeviceModel,

    /** on its own, and writing them here didn't work */
    NotWritten,

    /** on its own, and the on-device model is still getting ready */
    ModelPreparing,

    /** on its own, and the model doesn't write the language it was recorded in */
    LanguageNotSupported;

    companion object {
        fun of(
            hasSummary: Boolean, writing: Boolean, modelAvailable: Boolean, modelPreparing: Boolean = false,
            languageSupported: Boolean = true, paired: Boolean,
        ): DraftNotice? {
            if (hasSummary) return null
            if (writing) return Writing
            if (paired) return ComputerWillWrite
            if (modelPreparing) return ModelPreparing
            if (!modelAvailable) return NeedsOnDeviceModel
            return if (languageSupported) NotWritten else LanguageNotSupported
        }
    }
}

/**
 * A recording still going, kept beside its audio (as `<id>.json`) so a crash or a killed app loses neither: at the next
 * launch it becomes a meeting like any other.
 */
@Serializable
data class RecordingInProgress(
    val id: String,
    val startedAt: Long,
    /** the audio's file name, in the same folder */
    val audioFile: String,
    val myNotes: String = "",
    val lines: List<LocalRecording.Line> = emptyList(),
    /** the spoken language it is transcribed in (BCP-47); null from an older build */
    val language: String? = null,
    /** Saved before the audio writer closes so recovery honors Move to Trash. */
    val trashedAt: Long? = null,
    /** Zero is distinct from a writer that never finished before a crash. */
    val finishedDurationMs: Int? = null,
) {
    /** Zero duration means no captured audio. An unknown duration keeps the file. Removes the journal last. */
    fun finish(folder: File, title: String, durationMs: Int?, store: Store) {
        val rec = recording(folder, title, if (durationMs == 0) null else durationMs)
        store.finishRecording(rec, trashedAt, hasAudio = durationMs != 0)
        try {
            if (store.staysOnPhone(id)) Files.deleteIfExists(rec.audioFile.toPath())
            Files.deleteIfExists(File(folder, "$id.json").toPath())
        } catch (_: IOException) {
            store.log("Could not clean up finished recording $id")
        }
    }

    /** durationMs: the audio's length when it could be read, else the end of the last line. */
    fun recording(folder: File, title: String, durationMs: Int?): LocalRecording {
        val ms = durationMs ?: lines.maxOfOrNull { it.endMs } ?: 0
        return LocalRecording(
            id = id, title = title, startedAt = startedAt, endedAt = startedAt + ms, attendees = emptyList(),
            audioFile = File(folder, audioFile), myNotes = myNotes, transcript = lines, summary = null, language = language,
        )
    }
}
