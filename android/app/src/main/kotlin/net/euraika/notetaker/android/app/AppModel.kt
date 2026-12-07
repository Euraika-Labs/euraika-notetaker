package net.euraika.notetaker.android.app

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.euraika.notetaker.android.data.appPrefs
import net.euraika.notetaker.android.recording.RecordingController
import net.euraika.notetaker.android.recording.PhoneRecordings
import net.euraika.notetaker.android.ui.ask.AskSession
import net.euraika.notetaker.kit.store.Op
import net.euraika.notetaker.kit.store.PendingOp
import net.euraika.notetaker.kit.store.Store
import net.euraika.notetaker.kit.sync.ConnectionStatus
import net.euraika.notetaker.kit.sync.SyncEngineApi
import kotlin.coroutines.cancellation.CancellationException

/**
 * The phone's meetings and whatever keeps them in sync: what every screen talks to. One per app, used on the main
 * thread like the Store (the iPhone's AppModel).
 */
class AppModel(val container: AppContainer) {
    val context: Context get() = container.context
    val prefs: SharedPreferences = appPrefs(container.context)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** the real sync with the paired computer */
    val sync: SyncEngineApi get() = container.sync

    /** debug builds: "Try with sample meetings", a pretend computer over a meetings file of its own */
    val preview: PreviewSyncEngine? = container.samples?.let { PreviewSyncEngine(it.store, prefs) }

    /** Whether the screens show the sample meetings. The UI is rebuilt when this changes. */
    val previewing: Boolean
        get() = preview != null && (preview.status.value != ConnectionStatus.NotPaired || preview.discovered.value.isNotEmpty())

    /** What the screens talk to: the preview while it is showing something, else the real engine. */
    val engine: SyncEngineApi get() = if (previewing) preview!! else sync

    val library: Library get() = if (previewing) container.samples!! else container.library

    /** The meetings the screens show: the sample file while samples are on. */
    val store: Store get() = library.store

    private val edits = MutableStateFlow(0)

    /** Goes up when sync lands something or the phone itself changes the Store; screens read again when it does. */
    val revision: StateFlow<Int> = combine(sync.revision, preview?.revision ?: flowOf(0), edits) { a, b, c -> a + b + c }
        .stateIn(scope, SharingStarted.Eagerly, 0)

    /** Goes up when the preview starts or stops showing, so the screens switch meetings files. */
    val previewKey: StateFlow<Boolean> = (preview?.let { p ->
        combine(p.status, p.discovered) { s, d -> s != ConnectionStatus.NotPaired || d.isNotEmpty() }
    } ?: flowOf(false)).stateIn(scope, SharingStarted.Eagerly, previewing)

    val ask = AskSession(this)
    val recordings = PhoneRecordings(this)

    /** the recording on screen, kept here so it outlives the screen (rotation, leaving and coming back) */
    var recording by mutableStateOf<RecordingController?>(null)

    init {
        // a recording waits while it is still being recorded
        sync.holdsUpload = { it == RecordingController.liveId }
        // once the computer is reachable, recordings made here go to it
        scope.launch {
            sync.status.collect { if (it is ConnectionStatus.Connected) recordings.uploadPending() }
        }
    }

    /** An edit made on this phone is in the Store: show it everywhere now, even with no computer to sync with. */
    fun edited() { edits.value += 1 }

    fun waitsToSync(id: String): Boolean {
        val status = engine.status.value
        if (!status.isPaired || store.staysOnPhone(id)) return false
        return status !is ConnectionStatus.Connected
    }

    /** Queues an edit for the computer. True when it waits for the computer (say so). Throws when it couldn't be saved. */
    fun send(op: Op): Boolean {
        store.enqueue(PendingOp(op))
        edited()
        syncSoon()
        return waitsToSync(op.meetingId)
    }

    fun syncSoon() {
        val e = engine
        scope.launch {
            try { e.syncNow() } catch (c: CancellationException) { throw c } catch (t: Throwable) { Log.w("Euraika-Notetaker", "sync failed", t) }
        }
    }

    fun setPreference(key: String, value: Boolean) { prefs.edit().putBoolean(key, value).apply() }

    companion object {
        const val ONBOARDED = "onboarded"
        const val LOCK = "lockWithBiometrics"
    }
}
