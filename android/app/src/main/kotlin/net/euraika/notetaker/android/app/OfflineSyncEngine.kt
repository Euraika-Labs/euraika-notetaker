package net.euraika.notetaker.android.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import net.euraika.notetaker.kit.store.LocalRecording
import net.euraika.notetaker.kit.store.Store
import net.euraika.notetaker.kit.sync.AskScope
import net.euraika.notetaker.kit.sync.ConnectionStatus
import net.euraika.notetaker.kit.sync.DiscoveredDesktop
import net.euraika.notetaker.kit.sync.PairingError
import net.euraika.notetaker.kit.sync.RemoteAnswer
import net.euraika.notetaker.kit.sync.SyncEngineApi
import net.euraika.notetaker.kit.sync.SyncError
import java.io.File

/**
 * Sync for a phone with no computer: always "On this phone only", nothing found on the Wi-Fi, nothing to ask. Stands in
 * until the real SyncEngine is wired in through [AppContainer.createSyncEngine]. Deleting audio still works, since it
 * is the phone's own.
 */
class OfflineSyncEngine(private val store: Store) : SyncEngineApi {
    override val status: StateFlow<ConnectionStatus> = MutableStateFlow(ConnectionStatus.NotPaired)
    override val discovered: StateFlow<List<DiscoveredDesktop>> = MutableStateFlow(emptyList())
    override val revision: StateFlow<Int> = MutableStateFlow(0)
    override val localNetworkDenied: StateFlow<Boolean> = MutableStateFlow(false)
    override val uploadingId: StateFlow<String?> = MutableStateFlow(null)
    override var holdsUpload: (String) -> Boolean = { false }

    override suspend fun pair(desktop: DiscoveredDesktop, code: String): Unit = throw PairingError.Unreachable
    override suspend fun syncNow() {}
    override fun unpair() {}
    override suspend fun ask(question: String, scope: AskScope?): RemoteAnswer = throw SyncError.NotConnected
    override fun setForeground(on: Boolean) {}
    override fun lookForComputers(on: Boolean) {}
    override suspend fun upload(rec: LocalRecording): Unit = throw SyncError.NotConnected

    override fun deleteAudio(meetingId: String) {
        store.markAudioDeleted(meetingId)
        runCatching { store.localRecording(meetingId) }.getOrNull()?.audioFile?.delete()
    }

    override fun cachedAudio(meetingId: String, track: String): File? = null

    override suspend fun audioFile(meetingId: String, track: String, progress: ((Double) -> Unit)?): File =
        throw SyncError.NotConnected
}
