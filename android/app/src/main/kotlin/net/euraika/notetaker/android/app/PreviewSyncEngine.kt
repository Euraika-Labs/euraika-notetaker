package net.euraika.notetaker.android.app

import android.content.SharedPreferences
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import net.euraika.notetaker.kit.ask.LocalAsk
import net.euraika.notetaker.kit.store.Change
import net.euraika.notetaker.kit.store.FolderMembersRecord
import net.euraika.notetaker.kit.store.LocalRecording
import net.euraika.notetaker.kit.store.Meeting
import net.euraika.notetaker.kit.store.MeetingRecord
import net.euraika.notetaker.kit.store.NotesRecord
import net.euraika.notetaker.kit.store.Op
import net.euraika.notetaker.kit.store.PendingOp
import net.euraika.notetaker.kit.store.Store
import net.euraika.notetaker.kit.store.notesHash
import net.euraika.notetaker.kit.sync.AskScope
import net.euraika.notetaker.kit.sync.ConnectionStatus
import net.euraika.notetaker.kit.sync.DiscoveredDesktop
import net.euraika.notetaker.kit.sync.PairingError
import net.euraika.notetaker.kit.sync.RemoteAnswer
import net.euraika.notetaker.kit.sync.SyncEngineApi
import net.euraika.notetaker.kit.sync.SyncError
import java.io.File

/**
 * "Try with sample meetings" (debug builds) and Compose previews. Never touches the network. With sample meetings
 * loaded it acts like a connected computer, taking queued edits as the desktop would, so every screen can be tried for
 * real. Use it on the main thread, like the Store it writes to.
 */
class PreviewSyncEngine(private val store: Store, private val prefs: SharedPreferences? = null) : SyncEngineApi {
    private val _status = MutableStateFlow<ConnectionStatus>(
        if (prefs?.getBoolean(SAMPLE_KEY, false) == true) ConnectionStatus.Connected(COMPUTER_NAME, null) else ConnectionStatus.NotPaired,
    )
    private val _discovered = MutableStateFlow<List<DiscoveredDesktop>>(emptyList())
    private val _revision = MutableStateFlow(0)

    override val status: StateFlow<ConnectionStatus> = _status
    override val discovered: StateFlow<List<DiscoveredDesktop>> = _discovered
    override val revision: StateFlow<Int> = _revision
    override val localNetworkDenied: StateFlow<Boolean> = MutableStateFlow(false)
    override val uploadingId: StateFlow<String?> = MutableStateFlow(null)
    override var holdsUpload: (String) -> Boolean = { false }

    val showingSamples: Boolean get() = prefs?.getBoolean(SAMPLE_KEY, false) ?: (_status.value != ConnectionStatus.NotPaired)

    fun loadSamples() {
        store.apply(SampleData.changes(), cursor = 1)
        prefs?.edit()?.putBoolean(SAMPLE_KEY, true)?.apply()
        _status.value = ConnectionStatus.Connected(COMPUTER_NAME, null)
        _revision.value += 1
    }

    /** For checking the pill and the pairing screen. */
    fun show(status: ConnectionStatus) { _status.value = status }
    fun showDiscovered(desktops: List<DiscoveredDesktop>) { _discovered.value = desktops }

    override suspend fun pair(desktop: DiscoveredDesktop, code: String) {
        delay(700)
        if (desktop.id != DEMO_COMPUTER.id || code != "123456") throw PairingError.WrongCode
        loadSamples()
    }

    override suspend fun syncNow() {
        if (!showingSamples) return
        val ops = store.pendingOps()
        _status.value = ConnectionStatus.Connected(COMPUTER_NAME, maxOf(ops.size, 1))
        delay(if (ops.isEmpty()) 900 else 250)
        for (pending in ops) takeAsDesktop(pending)
        _status.value = ConnectionStatus.Connected(COMPUTER_NAME, null)
        _revision.value += 1
    }

    override fun unpair() {
        runCatching { store.resetForNewEpoch() }
        prefs?.edit()?.putBoolean(SAMPLE_KEY, false)?.apply()
        _status.value = ConnectionStatus.NotPaired
        _discovered.value = emptyList()
        _revision.value += 1
    }

    override suspend fun ask(question: String, scope: AskScope?): RemoteAnswer {
        delay(600)
        // the phone's own passage search, so the sample answer's sources really match the question
        val found = LocalAsk.passages(question, scope, store).take(2)
        val sources = found.mapIndexed { i, p -> RemoteAnswer.Source(i + 1, p.meetingId, p.title, p.atMs, p.text) }
        val answer = if (sources.isEmpty()) "These are sample meetings, so this is a sample answer."
        else "These are sample meetings, so this is a sample answer. It draws on **${sources[0].title}** [1]" +
            (if (sources.size > 1) " and **${sources[1].title}** [2]." else ".")
        return RemoteAnswer(answer, sources)
    }

    override fun setForeground(on: Boolean) {}
    override fun lookForComputers(on: Boolean) {}
    override suspend fun upload(rec: LocalRecording) { store.markUploaded(rec.id) }
    override fun deleteAudio(meetingId: String) { store.markAudioDeleted(meetingId); _revision.value += 1 }
    override fun cachedAudio(meetingId: String, track: String): File? = null
    override suspend fun audioFile(meetingId: String, track: String, progress: ((Double) -> Unit)?): File =
        throw SyncError.Remote("gone")

    /** Applies an edit the way the desktop would, then sends the records back as a pull would. */
    private fun takeAsDesktop(pending: PendingOp) {
        val op = pending.op
        val m = store.meeting(op.meetingId)
        if (m == null) { store.markSent(pending.id); return }
        val records = ArrayList<Change>()
        when (op.kind) {
            Op.Kind.SetMine -> {
                val text = op.text ?: ""
                records.add(Change("notes", m.id, record = Change.Record.Notes(NotesRecord(m.id, text, store.notes(m.id)?.summary, notesHash(text)))))
            }
            Op.Kind.Rename -> records.add(meetingRecord(m.copy(title = op.title ?: m.title)))
            Op.Kind.Trash, Op.Kind.Restore ->
                records.add(meetingRecord(m.copy(trashedAt = if (op.kind == Op.Kind.Trash) System.currentTimeMillis() else null)))
            Op.Kind.AddToFolder, Op.Kind.RemoveFromFolder -> {
                val folder = op.folderId
                if (folder != null) {
                    val ids = store.meetings(folder).map { it.id }.filter { it != m.id }.toMutableList()
                    if (op.kind == Op.Kind.AddToFolder) ids.add(0, m.id)
                    records.add(Change("folderMembers", folder, record = Change.Record.FolderMembers(FolderMembersRecord(folder, ids))))
                }
            }
        }
        runCatching { store.apply(records, store.cursor + 1) }
        store.markSent(pending.id)
    }

    private fun meetingRecord(m: Meeting) = Change("meeting", m.id, record = Change.Record.Meeting(MeetingRecord(
        id = m.id, title = m.title, startedAt = m.startedAt.toDouble(), endedAt = m.endedAt?.toDouble(), attendees = m.attendees,
        app = m.app, trashedAt = m.trashedAt?.toDouble(), language = m.language,
    )))

    companion object {
        const val SAMPLE_KEY = "previewSampleMeetings"
        const val COMPUTER_NAME = "MacBook"

        /** a pretend computer for checking the pairing screen */
        val DEMO_COMPUTER = DiscoveredDesktop("preview", COMPUTER_NAME, pairing = true)
    }
}
