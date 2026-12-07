package net.euraika.notetaker.android.recording

import android.content.Context
import android.util.Log
import kotlinx.coroutines.launch
import net.euraika.notetaker.android.R
import net.euraika.notetaker.android.app.AppModel
import net.euraika.notetaker.android.app.Library
import net.euraika.notetaker.android.ui.Format
import net.euraika.notetaker.kit.recording.RecordingInProgress
import net.euraika.notetaker.kit.store.LocalRecording
import net.euraika.notetaker.kit.store.Meeting
import net.euraika.notetaker.kit.store.Notes
import net.euraika.notetaker.kit.store.EuraikaNotetakerJson
import net.euraika.notetaker.kit.sync.ConnectionStatus
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/**
 * Recordings made on this phone after Stop (the iPhone's PhoneDrafts, without its on-device notes: on Android the
 * computer writes them). Recordings a crash left behind become meetings, finished ones go to the computer once it's
 * reachable, and audio the computer has taken is let go.
 */
class PhoneRecordings(private val model: AppModel) {
    private val uploading = HashSet<String>()

    /** At launch and when Euraika-Notetaker comes back. */
    fun resume() {
        recover()
        val store = model.store
        for (rec in store.localRecordings()) {
            // the computer has it for good; the phone's copy was only kept until then
            if (rec.uploadedAt != null && rec.audioFile.exists()) rec.audioFile.delete()
        }
        uploadPending()
    }

    /**
     * Sends every recording the computer doesn't have yet, when it is connected. The engine owns uploads (each sync
     * round sends what's waiting, with its own retries), so this only starts a round.
     */
    fun uploadPending() {
        val engine = model.engine
        if (engine.status.value !is ConnectionStatus.Connected) return
        val store = model.store
        val waiting = store.localRecordings().any {
            it.uploadedAt == null && !store.staysOnPhone(it.id) && !engine.holdsUpload(it.id) && it.audioFile.exists()
        }
        if (waiting) model.scope.launch { engine.syncNow(); model.edited() }
    }

    private fun recover() {
        val lib = model.library
        val store = lib.store
        val folder = folder(lib)
        for (file in folder.listFiles { f -> f.name.endsWith(".json") } ?: return) {
            val p = try {
                EuraikaNotetakerJson.decodeFromString(RecordingInProgress.serializer(), file.readText())
            } catch (_: Exception) {
                continue
            }
            if (p.id == RecordingController.liveId) continue
            val audio = File(folder, p.audioFile)
            Recorder.repair(audio)
            val ms = p.finishedDurationMs ?: if (audio.exists()) Recorder.durationMs(audio).toInt() else 0
            if (ms == 0 && p.trashedAt == null && store.meeting(p.id) == null && p.lines.isEmpty() && p.myNotes.isBlank()) {
                audio.delete(); file.delete()
                continue
            }
            try {
                p.finish(folder, model.context.getString(R.string.meeting_at, Format.time(model.context, p.startedAt)), ms, store)
                Log.i("Euraika-Notetaker", "recovered recording ${p.id}")
                model.edited()
            } catch (e: Exception) {
                Log.e("Euraika-Notetaker", "recovering a recording failed", e)
            }
        }
    }

    /** The line under a phone recording's title on Home, until the computer's notes replace the draft. */
    fun homeDetail(context: Context, meeting: Meeting, recordings: Map<String, LocalRecording>): String? {
        val rec = recordings[meeting.id] ?: return null
        val store = model.store
        if (store.notes(meeting.id)?.summarySource != Notes.SummarySource.PhoneDraft) return null
        val here = context.getString(R.string.recorded_here)
        if (model.engine.status.value.isPaired && rec.uploadedAt == null && !store.audioDeleted(meeting.id)) {
            return "$here · ${context.getString(R.string.waiting_for_computer)}"
        }
        return here
    }

    companion object {
        /** Where recordings made on this phone are kept until the computer has them. */
        fun folder(library: Library): File = File(library.folder, "Recordings").also { it.mkdirs() }
    }
}
