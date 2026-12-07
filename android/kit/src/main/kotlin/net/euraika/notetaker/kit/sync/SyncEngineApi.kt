package net.euraika.notetaker.kit.sync

import kotlinx.coroutines.flow.StateFlow
import net.euraika.notetaker.kit.store.LocalRecording
import java.io.File

/**
 * What the screens use of sync: SyncEngineProtocol plus the public parts of SyncEngine in
 * ios/EuraikaNotetakerKit/Sources/EuraikaNotetakerKit/Sync/SyncEngine.swift. Swift's observable properties are StateFlows here.
 * The real one is SyncEngine; previews and tests use a stand-in.
 */
interface SyncEngineApi {
    val status: StateFlow<ConnectionStatus>
    /** computers seen on this Wi-Fi, for the pairing screen */
    val discovered: StateFlow<List<DiscoveredDesktop>>
    /** goes up each time synced data lands in the Store, so screens read it again */
    val revision: StateFlow<Int>
    /** Android refuses the local network (or Wi-Fi is off): nothing can be found until that changes */
    val localNetworkDenied: StateFlow<Boolean>
    /** the recording being sent to the computer right now */
    val uploadingId: StateFlow<String?>

    /** a recording that waits a moment before going to the computer (its draft notes and title are being written) */
    var holdsUpload: (String) -> Boolean

    /** Throws PairingError / SyncError. */
    suspend fun pair(desktop: DiscoveredDesktop, code: String)
    suspend fun syncNow()
    fun unpair()
    suspend fun ask(question: String, scope: AskScope?): RemoteAnswer

    /** the app came to the front (true) or went to the background (false) */
    fun setForeground(on: Boolean)

    /** Not paired: look for computers on this Wi-Fi while the connect screen is open. */
    fun lookForComputers(on: Boolean)

    suspend fun upload(rec: LocalRecording)
    fun deleteAudio(meetingId: String)
    fun cachedAudio(meetingId: String, track: String = "them"): File?

    /** Downloads the meeting's audio from the computer if it isn't cached; progress 0…1. */
    suspend fun audioFile(meetingId: String, track: String = "them", progress: ((Double) -> Unit)? = null): File
}
