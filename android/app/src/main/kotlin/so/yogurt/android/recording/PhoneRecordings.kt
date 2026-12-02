package so.yogurt.android.recording

import android.content.Context
import android.util.Log
import kotlinx.coroutines.launch
import so.yogurt.android.R
import so.yogurt.android.app.AppModel
import so.yogurt.android.app.Library
import so.yogurt.android.ui.Format
import so.yogurt.kit.recording.RecordingInProgress
import so.yogurt.kit.store.LocalRecording
import so.yogurt.kit.store.Meeting
import so.yogurt.kit.store.Notes
import so.yogurt.kit.store.YogurtJson
import so.yogurt.kit.sync.ConnectionStatus
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/**
 * Recordings made on this phone after Stop (the iPhone's PhoneDrafts, without its on-device notes: on Android the
 * computer writes them). Recordings a crash left behind become meetings, finished ones go to the computer once it's
 * reachable, and audio the computer has taken is let go.
 */
class PhoneRecordings(private val model: AppModel) {
    private val uploading = HashSet<String>()

    /** At launch and when Yogurt comes back. */
    fun resume() {
        recover()
        val store = model.store
        for (rec in store.localRecordings()) {
            // the computer has it for good; the phone's copy was only kept until then
            if (rec.uploadedAt != null && rec.audioFile.exists()) rec.audioFile.delete()
        }
        uploadPending()
    }

    /** Sends every recording the computer doesn't have yet, when it is connected. */
    fun uploadPending() {
        val engine = model.engine
        if (engine.status.value !is ConnectionStatus.Connected) return
        val store = model.store
        for (rec in store.localRecordings()) {
            if (rec.uploadedAt != null || rec.id in uploading || store.staysOnPhone(rec.id) || engine.holdsUpload(rec.id)) continue
            if (!rec.audioFile.exists()) continue
            uploading.add(rec.id)
            model.scope.launch {
                try {
                    engine.upload(rec)
                } catch (c: CancellationException) {
                    throw c
                } catch (e: Exception) {
                    Log.w("Yogurt", "upload of ${rec.id} didn't finish", e)
                } finally {
                    uploading.remove(rec.id)
                    model.edited()
                }
            }
        }
    }

    private fun recover() {
        val lib = model.library
        val store = lib.store
        val folder = folder(lib)
        for (file in folder.listFiles { f -> f.name.endsWith(".json") } ?: return) {
            val p = try {
                YogurtJson.decodeFromString(RecordingInProgress.serializer(), file.readText())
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
                Log.i("Yogurt", "recovered recording ${p.id}")
                model.edited()
            } catch (e: Exception) {
                Log.e("Yogurt", "recovering a recording failed", e)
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
