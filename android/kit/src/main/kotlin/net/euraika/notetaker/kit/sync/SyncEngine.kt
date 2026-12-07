package net.euraika.notetaker.kit.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import net.euraika.notetaker.kit.crypto.KeyPair
import net.euraika.notetaker.kit.crypto.Sodium
import net.euraika.notetaker.kit.player.PlayerLogic
import net.euraika.notetaker.kit.store.Change
import net.euraika.notetaker.kit.store.LocalRecording
import net.euraika.notetaker.kit.store.PrivateFolder
import net.euraika.notetaker.kit.store.Store
import net.euraika.notetaker.kit.store.EuraikaNotetakerJson
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import kotlin.coroutines.ContinuationInterceptor
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The phone's side of sync (SyncEngine in SyncEngine.swift): fills the Store from `pull`, sends edits and recordings,
 * and keeps [status] saying only what is true right now.
 *
 * Threading: everything runs on [scope]'s dispatcher, which must be single-threaded (the app: a scope on
 * `Dispatchers.Main.immediate`), as Swift's @MainActor. Session and network callbacks are moved onto it (at once when
 * they already come on it); the suspend functions switch to it themselves. Call the plain functions from that thread.
 */
class SyncEngine(
    private val store: Store,
    private val vault: PairingVault,
    private val network: SyncNetwork,
    private val sodium: Sodium,
    private val prefs: KeyValueStore,
    scope: CoroutineScope,
    private val config: SyncConfig,
    private val strings: SyncStrings = SyncStrings.English,
    private val log: (String) -> Unit = {},
) : SyncEngineApi {
    private val dispatcher: CoroutineDispatcher =
        scope.coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher ?: error("the engine's scope needs a dispatcher")
    private val scope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))

    private val _status = MutableStateFlow<ConnectionStatus>(ConnectionStatus.NotPaired)
    private val _discovered = MutableStateFlow<List<DiscoveredDesktop>>(emptyList())
    private val _revision = MutableStateFlow(0)
    private val _localNetworkDenied = MutableStateFlow(false)
    private val _uploadingId = MutableStateFlow<String?>(null)
    override val status: StateFlow<ConnectionStatus> = _status.asStateFlow()
    override val discovered: StateFlow<List<DiscoveredDesktop>> = _discovered.asStateFlow()
    override val revision: StateFlow<Int> = _revision.asStateFlow()
    override val localNetworkDenied: StateFlow<Boolean> = _localNetworkDenied.asStateFlow()
    override val uploadingId: StateFlow<String?> = _uploadingId.asStateFlow()
    override var holdsUpload: (String) -> Boolean = { false }

    private var pairing: Pairing? = null
    private var found: List<FoundDesktop> = emptyList()
    private var session: DesktopSession? = null
    private var active = false

    /** not paired, and the connect screen is open */
    private var looking = false
    private var browsing: Job? = null
    private var connecting: Job? = null
    private var retry: Job? = null
    private var offlineTimer: Job? = null
    private var keepalive: Job? = null
    private var sync: Job? = null
    private var syncAgain = false
    private var backoff: Duration = config.retryFrom

    /** handshakes refused in a row; one could be a dropped connection, two most likely means the desktop doesn't know this key */
    private var refusals = 0

    /** the desktop speaks another version of sync: no more tries until something changes */
    private var refused = false
    private var roundRetry: Job? = null
    private var roundBackoff: Duration = config.retryFrom

    /** so a connect that was given up on can't clear the handle of the one after it */
    private var connectGeneration = 0

    /** pull everything again from 0: the desktop's copy may differ from what is here without a change to tell us */
    private var fullPull = false

    /** recordings the computer didn't take: how many tries so far, and not before when (monotonic ms) */
    private val uploadWaits = HashMap<String, Pair<Int, Long>>()
    private var uploadRetry: Job? = null

    internal val audioFolder: File get() = config.audioFolder

    internal var lastSync: Long?
        // the key changed with the app's name: an earlier build's value still counts until the next sync
        get() = (prefs.get(LAST_SYNC_KEY) ?: prefs.get(LEGACY_LAST_SYNC_KEY))?.toLongOrNull()
        set(value) = prefs.set(LAST_SYNC_KEY, value?.toString())

    init {
        PrivateFolder.prune(config.audioFolder, config.keepAudioFor.inWholeMilliseconds)
        pairing = vault.load()
        pairing?.let { _status.value = ConnectionStatus.Offline(it.desktopName, lastSync) }
        network.watchPath { onEngine { networkChanged() } }
        network.watchLocalNetwork { denied -> onEngine { localNetworkChanged(denied) } }
    }

    // MARK: - Threading

    /** Runs [block] on the engine's thread: now when already there, else as soon as it's free. */
    private fun onEngine(block: () -> Unit) {
        if (!dispatcher.isDispatchNeeded(scope.coroutineContext)) block() else scope.launch { block() }
    }

    /**
     * A job that hasn't started yet: the caller keeps its handle, then [startSoon] starts it. As a Swift Task, it
     * never runs inside the code that made it, even on an immediate dispatcher; joining it starts it at once.
     */
    private fun task(block: suspend CoroutineScope.() -> Unit): Job = scope.launch(start = CoroutineStart.LAZY, block = block)

    private fun startSoon(job: Job) {
        dispatcher.dispatch(scope.coroutineContext, Runnable { job.start() })
    }

    private fun monoMs(): Long = System.nanoTime() / 1_000_000

    // MARK: - Foreground and background

    /** The app came to the front (true) or went to the background (false). Nothing runs in the background. */
    override fun setForeground(on: Boolean) {
        if (on) start() else stop()
    }

    private fun start() {
        if (active) return
        active = true
        backoff = config.retryFrom
        refusals = 0
        refused = false
        // the vault may not have been readable at launch
        if (pairing == null) vault.load()?.let { pairing = it }
        if (pairing != null) {
            lookFor()
            startBrowsing(Duration.ZERO)
        } else if (looking) {
            startBrowsing(config.firstBrowseDelay)
        }
    }

    /** Not paired: browse only while the connect screen is open, since browsing may make Android ask for the local network. */
    override fun lookForComputers(on: Boolean) {
        if (looking == on) return
        looking = on
        if (!active || pairing != null) return
        if (on) startBrowsing(config.firstBrowseDelay) else stopBrowsing()
    }

    private fun startBrowsing(after: Duration) {
        browsing?.cancel()
        val j = task {
            if (after > Duration.ZERO) delay(after)
            ensureActive()
            if (!active) return@task
            network.browse { list -> onEngine { foundChanged(list) } }
        }
        browsing = j
        startSoon(j)
    }

    private fun stopBrowsing() {
        browsing?.cancel()
        network.stopBrowsing()
        found = emptyList()
        _discovered.value = emptyList()
    }

    private fun stop() {
        if (!active) return
        active = false
        stopBrowsing()
        cancelTimers()
        endSession()
        val p = pairing
        if (p != null && !blocked) _status.value = ConnectionStatus.Offline(p.desktopName, lastSync)
    }

    /** a state no retry can get out of by itself */
    private val blocked: Boolean get() = refused || _localNetworkDenied.value

    private fun localNetworkChanged(denied: Boolean) {
        if (denied == _localNetworkDenied.value) return
        _localNetworkDenied.value = denied
        if (pairing == null || !active || session != null) return
        if (denied) {
            cancelTimers()
            _status.value = ConnectionStatus.Error(strings.localNetwork)
        } else if (_status.value == ConnectionStatus.Error(strings.localNetwork)) {
            lookFor()
        }
    }

    private fun cancelTimers() {
        for (t in listOf(connecting, retry, offlineTimer, keepalive, roundRetry)) t?.cancel()
        connecting = null; retry = null; offlineTimer = null; keepalive = null; roundRetry = null
    }

    private fun endSession() {
        val s = session
        session = null
        keepalive?.cancel()
        roundRetry?.cancel(); roundRetry = null
        uploadRetry?.cancel(); uploadRetry = null
        s?.close()
    }

    /** Joined or switched networks: a phone without its computer tries again now rather than at its next backoff. */
    private fun networkChanged() {
        if (!active || pairing == null || session != null) return
        retry?.cancel(); retry = null
        backoff = config.retryFrom
        refusals = 0
        if (refused) {
            refused = false
            lookFor()
        } else {
            connectIfPossible()
        }
        network.stopBrowsing()
        network.browse { list -> onEngine { foundChanged(list) } }
    }

    // MARK: - Finding and connecting

    private fun foundChanged(list: List<FoundDesktop>) {
        val before = found.map { it.desktop.id }.toSet()
        found = list
        val p = pairing
        // the advert names no one; the paired computer is known by the name it gave in pairing
        _discovered.value = list.map { f ->
            val d = f.desktop
            if (d.name.isEmpty() && p != null && d.id == p.desktopId) d.copy(name = p.desktopName) else d
        }
        if (p == null || session != null) return
        // the computer just showed up: no reason to wait out the backoff
        if (p.desktopId !in before && list.any { it.desktop.id == p.desktopId }) {
            retry?.cancel(); retry = null
            backoff = config.retryFrom
        }
        connectIfPossible()
    }

    /** Paired, no session: looking, and offline if nothing works out within `offlineAfter`. */
    private fun lookFor() {
        if (_localNetworkDenied.value) {
            _status.value = ConnectionStatus.Error(strings.localNetwork)
            return
        }
        _status.value = ConnectionStatus.Searching
        armOffline()
        connectIfPossible()
    }

    private fun armOffline() {
        offlineTimer?.cancel()
        val j = task {
            delay(config.offlineAfter)
            val p = pairing
            if (session != null || p == null || blocked) return@task
            _status.value = ConnectionStatus.Offline(p.desktopName, lastSync)
        }
        offlineTimer = j
        startSoon(j)
    }

    private fun connectIfPossible() {
        if (!active) return
        val p = pairing ?: return
        if (session != null || connecting != null || retry != null || blocked) return
        val target = found.firstOrNull { it.desktop.id == p.desktopId } ?: return
        // once it has said offline (or to pair again) it stays so until a session is up, so retries don't flicker the pill
        val now = _status.value
        if (now !is ConnectionStatus.Offline && now != ConnectionStatus.Error(strings.unrecognised)) {
            _status.value = ConnectionStatus.Connecting(p.desktopName)
        }
        connectGeneration += 1
        val generation = connectGeneration
        val j = task { connect(target, p, generation) }
        connecting = j
        startSoon(j)
    }

    private suspend fun connect(target: FoundDesktop, pairing: Pairing, generation: Int) {
        val s = try {
            network.open(target, KeyPair.fromPrivate(sodium, pairing.phonePrivateKey), pairing.desktopKey, config.appVersion)
        } catch (e: CancellationException) {
            if (generation == connectGeneration) connecting = null
            throw e
        } catch (error: Throwable) {
            if (generation == connectGeneration) connecting = null
            if (!active || this.pairing != pairing || generation != connectGeneration) return
            if (error == SyncError.LocalNetworkDenied) {
                localNetworkChanged(true)
                return
            }
            log("connect failed: $error")
            // the two speak different versions of sync: no retry helps until one is updated (tried again next time
            // Euraika-Notetaker comes to the front)
            if (error == SyncError.Remote("schema")) {
                refused = true
                offlineTimer?.cancel()
                _status.value = ConnectionStatus.Error(strings.updateNeeded)
                return
            }
            if (error == SyncError.Unrecognised) {
                refusals += 1
                if (refusals >= 2) {
                    offlineTimer?.cancel()
                    _status.value = ConnectionStatus.Error(strings.unrecognised)
                    // a computer that lost this phone's key looks the same as one someone else on the Wi-Fi keeps
                    // busy: the message stays, and it tries again now and then in case it was the second
                    backoff = config.retryUpTo
                }
            }
            scheduleRetry()
            return
        }
        if (generation == connectGeneration) connecting = null
        if (!active || this.pairing != pairing || session != null) {
            s.close()
            return
        }
        opened(s)
    }

    private fun scheduleRetry() {
        val wait = backoff
        backoff = minOf(backoff * 2, config.retryUpTo)
        retry?.cancel()
        val j = task {
            delay(wait)
            retry = null
            connectIfPossible()
        }
        retry = j
        startSoon(j)
    }

    private fun opened(s: DesktopSession) {
        session = s
        refusals = 0
        backoff = config.retryFrom
        offlineTimer?.cancel()
        val p = pairing
        if (p != null && s.hello.desktopId.isNotEmpty() && s.hello.desktopId != p.desktopId) log("hello came from another desktop id")
        if (p != null && s.hello.desktopName.isNotEmpty() && s.hello.desktopName != p.desktopName) {
            val renamed = p.copy(desktopName = s.hello.desktopName)
            runCatching { vault.save(renamed) }
            pairing = renamed
        }
        // this computer's database was replaced or started afresh: what is here came from another log
        val epoch = s.hello.epoch
        val mine = store.epoch
        if (epoch != null && mine != null && epoch != mine) {
            runCatching { store.resetForNewEpoch() }
            dropAudio()
            _revision.value += 1
        }
        // "Synced just now" only once the first round has caught up
        _status.value = ConnectionStatus.Connected(name, 0)
        s.onChanged = { onEngine { requestSync() } }
        s.onClose = { onEngine { ended(s) } }
        val k = task {
            while (true) {
                delay(config.keepalive)
                // no pong: the connection is dead even if TCP hasn't noticed
                try {
                    s.request("ping", JsonObject(emptyMap()), 10.seconds)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    s.close()
                    return@task
                }
            }
        }
        keepalive = k
        startSoon(k)
        // closed before onClose was set: nobody would have said so
        if ((s as? NoiseSession)?.isClosed == true) {
            ended(s)
            return
        }
        requestSync()
    }

    private fun ended(s: DesktopSession) {
        if (session !== s) return
        session = null
        keepalive?.cancel()
        if (!active || pairing == null) return
        _status.value = ConnectionStatus.Searching
        armOffline()
        scheduleRetry()
    }

    private val name: String get() = pairing?.desktopName ?: ""

    // MARK: - Pairing

    override suspend fun pair(desktop: DiscoveredDesktop, code: String): Unit = withContext(dispatcher) {
        val target = found.firstOrNull { it.desktop.id == desktop.id } ?: throw PairingError.Unreachable
        val keys = KeyPair.generate(sodium)
        val phoneId = UUID.randomUUID().toString().uppercase()
        val d = network.pair(target, code, config.phoneName, keys.publicKey, phoneId)
        endSession()
        val p = Pairing(phonePrivateKey = keys.privateKey, phoneId = phoneId, desktopId = d.id, desktopName = d.name, desktopKey = d.key)
        val same = pairing?.desktopId == d.id
        vault.save(p)
        // whatever was here belonged to no computer, or another one. The same computer again (it lost this phone's
        // key): the copy and the edits not sent yet stay; a replaced database shows as a new epoch.
        if (!same) {
            runCatching { store.forgetDesktop() }
            dropAudio()
            lastSync = null
        }
        pairing = p
        _revision.value += 1
        refusals = 0
        backoff = config.retryFrom
        if (active) lookFor() else _status.value = ConnectionStatus.Offline(p.desktopName, null)
        Unit
    }

    override fun unpair() {
        pairing = null
        vault.delete()
        cancelTimers()
        endSession()
        runCatching { store.forgetDesktop() }
        dropAudio()
        lastSync = null
        _revision.value += 1
        _status.value = ConnectionStatus.NotPaired
        if (!looking) stopBrowsing()
    }

    // MARK: - Sync

    /** Sends what's waiting and pulls what's new; when not connected, tries to connect now. */
    override suspend fun syncNow(): Unit = withContext(dispatcher) {
        if (session == null) {
            if (!active || pairing == null) return@withContext
            retry?.cancel(); retry = null
            backoff = config.retryFrom
            if (refused) {
                refused = false
                refusals = 0
                lookFor()
            } else {
                connectIfPossible()
            }
            connecting?.join()
        } else {
            requestSync()
        }
        sync?.join()
        Unit
    }

    private fun requestSync() {
        val s = session ?: return
        if (sync != null) {
            syncAgain = true
            return
        }
        val j = task {
            try {
                do {
                    syncAgain = false
                    round(s)
                } while (syncAgain && session === s)
            } finally {
                sync = null
            }
            // asked for by a session that came up while this one's loop was ending
            if (syncAgain && session != null && session !== s) requestSync()
        }
        sync = j
        startSoon(j)
    }

    private suspend fun round(s: DesktopSession) {
        roundRetry?.cancel(); roundRetry = null
        var ok = false
        try {
            pull(s, if (fullPull) 0L else null)
            fullPull = false
            var again = sendOps(s)
            val imported = sendUploads(s)
            if (imported.isNotEmpty()) {
                // A fresh phone meeting can only be moved to Trash once the computer has imported it.
                sendOps(s, imported)
                again = true
            }
            if (again || fullPull) {
                pull(s, if (fullPull) 0L else null)
                fullPull = false
            }
            lastSync = System.currentTimeMillis()
            ok = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // a dropped session ends through onClose; anything else is tried again with backoff
            log("sync round stopped: $e")
        }
        if (session !== s) return
        if (ok) {
            roundBackoff = config.retryFrom
            // a recording the computer didn't take: said so, and sent again after its wait
            val next = uploadWaits.values.minOfOrNull { it.second }
            if (next != null) {
                _status.value = ConnectionStatus.Error(strings.uploadFailed(name))
                uploadRetry?.cancel()
                val j = task {
                    delay(maxOf(0L, next - monoMs()).milliseconds)
                    if (session === s) requestSync()
                }
                uploadRetry = j
                startSoon(j)
            } else {
                _status.value = ConnectionStatus.Connected(name, null)
            }
            return
        }
        // never "Synced just now" after a round that didn't finish; lastSync keeps the last one that did
        _status.value = ConnectionStatus.Error(strings.syncFailed(name))
        val wait = roundBackoff
        roundBackoff = minOf(roundBackoff * 2, config.retryUpTo)
        val j = task {
            delay(wait)
            if (session === s) requestSync()
        }
        roundRetry = j
        startSoon(j)
    }

    /** Still the same session with the same pairing after a wait, so a reply can be written to the Store. */
    private fun still(s: DesktopSession) {
        if (session !== s || pairing == null) throw SyncError.Closed
    }

    /** The computer's audio fetched here goes with its meetings. */
    private fun dropAudio() {
        config.audioFolder.deleteRecursively()
    }

    private suspend fun pull(s: DesktopSession, from: Long?) {
        var since = from ?: store.cursor
        while (true) {
            val r = s.request("pull", buildJsonObject { put("since", since); put("limit", config.pullLimit) }, 60.seconds)
            still(s)
            val epoch = r["epoch"].stringOrNull()
            val mine = store.epoch
            if (epoch != null && mine != null && epoch != mine) {
                store.resetForNewEpoch()
                dropAudio()
                _revision.value += 1
                since = 0
                continue
            }
            val cursor = r["cursor"].longOrNull() ?: throw SyncError.BadMessage
            val list = r["changes"] ?: JsonArray(emptyList())
            if (list !is JsonArray) throw SyncError.BadMessage
            val changes = list.map { Change.fromJson(it) }
            val more = r["more"].boolOrNull() ?: false
            if (more && session === s) {
                val meetings = changes.filter { it.entity in SYNCING_ENTITIES }.map { it.id }.toSet()
                _status.value = ConnectionStatus.Connected(name, meetings.size)
            }
            store.apply(changes, cursor, epoch)
            _revision.value += 1
            if (!more) return
            since = cursor
        }
    }

    /** In order; each is cleared only once the desktop said ok. True when any was answered. */
    private suspend fun sendOps(s: DesktopSession, meetingIds: Set<String>? = null): Boolean {
        var answered = false
        // a meeting whose op has to wait keeps its later ops waiting too, so they arrive in order
        val held = HashSet<String>()
        for (p in store.pendingOps()) {
            if (p.op.meetingId in held) continue
            if (meetingIds != null && p.op.meetingId !in meetingIds) continue
            if (store.staysOnPhone(p.op.meetingId)) continue
            val body = EuraikaNotetakerJson.encodeToJsonElement(net.euraika.notetaker.kit.store.Op.serializer(), p.op).jsonObject
            try {
                val r = s.request("op", body, 30.seconds)
                still(s)
                val merged = r["merged"].boolOrNull() == true
                store.markSent(p.id, merged)
                // both sides had changed My notes: the desktop may not echo, so its text is fetched again
                if (merged) fullPull = true
            } catch (e: SyncError.Remote) {
                still(s)
                val code = e.code
                if (code == "busy" || code == "failed" || (code == "gone" && notUploaded(p.op.meetingId))) {
                    held.add(p.op.meetingId)
                    continue
                }
                // refused for good: dropped, and (unless the meeting is gone) the desktop's copy replaces the phone's
                log("op ${p.op.kind.wire} refused: $code")
                store.markSent(p.id)
                if (code != "gone") fullPull = true
            }
            answered = true
            _revision.value += 1
        }
        return answered
    }

    private fun notUploaded(meetingId: String): Boolean =
        store.localRecordings().any { it.id == meetingId && it.uploadedAt == null }

    // MARK: - Recordings

    /**
     * Keeps a recording made here and sends it to the computer now or at the next sync. The phone keeps its copy until
     * the desktop says it is in (imported).
     */
    override suspend fun upload(rec: LocalRecording) {
        withContext(dispatcher) {
            store.saveLocalRecording(rec)
            _revision.value += 1
        }
        syncNow()
    }

    private suspend fun sendUploads(s: DesktopSession): Set<String> {
        val imported = HashSet<String>()
        // one still recording (no end yet) waits until it's finished
        val now = monoMs()
        val waiting = store.localRecordings().filter {
            it.uploadedAt == null && it.endedAt != null && !holdsUpload(it.id) && (uploadWaits[it.id]?.second ?: now) <= now
        }
        for ((i, rec) in waiting.withIndex()) {
            // Another recording may have been deleted while the previous one was sending.
            if (store.audioDeleted(rec.id)) continue
            _uploadingId.value = rec.id
            try {
                if (session === s) _status.value = ConnectionStatus.Connected(name, waiting.size - i)
                try {
                    if (uploadOne(rec, s)) imported.add(rec.id)
                    uploadWaits.remove(rec.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (e == SyncError.Closed || e == SyncError.Timeout) throw e
                    // busy, too big, failed or no audio: this one waits a while, the others go
                    val tries = (uploadWaits[rec.id]?.first ?: 0) + 1
                    val wait = minOf(config.uploadRetryFrom * (1 shl minOf(tries - 1, 10)), config.uploadRetryUpTo)
                    uploadWaits[rec.id] = tries to monoMs() + wait.inWholeMilliseconds
                    log("upload ${rec.id} waits: $e")
                }
            } finally {
                _uploadingId.value = null
            }
        }
        // gone meanwhile (imported, discarded): nothing to wait for
        val open = store.localRecordings().filter { it.uploadedAt == null }.map { it.id }.toSet()
        uploadWaits.keys.retainAll(open)
        return imported
    }

    /** True once the desktop has the meeting for good. */
    private suspend fun uploadOne(rec: LocalRecording, s: DesktopSession): Boolean {
        val body = buildJsonObject {
            put("meeting", buildJsonObject {
                put("id", rec.id)
                put("title", rec.title)
                put("titleSource", rec.titleSource.wire)
                put("startedAt", rec.startedAt)
                put("endedAt", rec.endedAt ?: rec.startedAt)
                put("attendees", buildJsonArray {
                    for (a in rec.attendees) add(buildJsonObject {
                        put("name", a.name ?: "")
                        put("email", a.email?.let { JsonPrimitive(it) } ?: JsonNull)
                    })
                })
                store.meeting(rec.id)?.trashedAt?.let { put("trashedAt", it) }
                // the computer transcribes it again in the language it was spoken in, instead of its own setting
                rec.language?.let { put("language", it) }
            })
            put("myNotes", rec.myNotes)
            put("transcript", buildJsonArray {
                for (l in rec.transcript) add(buildJsonObject { put("startMs", l.startMs); put("endMs", l.endMs); put("text", l.text) })
            })
            rec.summary?.let { put("summary", it) }
        }
        // order: the desktop lost track of the chunks; gone: it dropped the staged upload. Either way start over, once.
        for (attempt in 0 until 2) {
            val r = s.request("uploadMeeting", body, 120.seconds)
            still(s)
            if (r["imported"].boolOrNull() != true) {
                try {
                    sendAudio(rec, s)
                    still(s)
                } catch (e: SyncError.Remote) {
                    if (attempt == 0 && (e.code == "order" || e.code == "gone")) continue
                    throw e
                }
            }
            store.markUploaded(rec.id)
            _revision.value += 1
            return true
        }
        return false
    }

    /**
     * The recording's audio in chunks. Android records WAV, which every computer can transcribe; anything else goes as
     * audio/mp4 (the only other kind the desktop takes).
     */
    private suspend fun sendAudio(rec: LocalRecording, s: DesktopSession) {
        still(s)
        val file = rec.audioFile
        val mime = if (file.extension.equals("wav", ignoreCase = true)) "audio/wav" else "audio/mp4"
        val input = withContext(Dispatchers.IO) { FileInputStream(file) }
        try {
            val size = withContext(Dispatchers.IO) { file.length() }
            val of = maxOf(1L, (size + config.audioChunk - 1) / config.audioChunk).toInt()
            for (index in 0 until of) {
                val chunk = withContext(Dispatchers.IO) { readUpTo(input, config.audioChunk) }
                val r = s.request(
                    "uploadAudio",
                    buildJsonObject {
                        put("meetingId", rec.id); put("chunk", chunk.base64()); put("index", index); put("of", of); put("mime", mime)
                    },
                    // the last one waits for the import
                    if (index == of - 1) 300.seconds else 30.seconds,
                )
                // done counts only with imported: until then the phone keeps its copy
                if (r["done"].boolOrNull() == true) {
                    if (r["imported"].boolOrNull() == true) return
                    throw SyncError.Remote("failed")
                }
            }
        } finally {
            withContext(Dispatchers.IO) { runCatching { input.close() } }
        }
        throw SyncError.BadMessage
    }

    // MARK: - Ask and audio

    override suspend fun ask(question: String, scope: AskScope?): RemoteAnswer = withContext(dispatcher) {
        val s = session ?: throw SyncError.NotConnected
        val body = buildJsonObject {
            put("question", question)
            if (scope != null) put("scope", EuraikaNotetakerJson.encodeToJsonElement(AskScope.serializer(), scope))
        }
        val r = s.request("ask", body, 300.seconds)
        EuraikaNotetakerJson.decodeFromJsonElement(RemoteAnswer.serializer(), r)
    }

    /** Deletes only files on this phone. The computer requires audio to import a new recording. */
    override fun deleteAudio(meetingId: String) {
        val id = meetingId
        if (_uploadingId.value == id) throw SyncError.Remote("busy")
        val files = ArrayList<File>()
        config.audioFolder.listFiles()?.filterTo(files) {
            val stem = it.nameWithoutExtension
            (stem == "$id-me" || stem == "$id-them") && PlayerLogic.canPlay(it.extension)
        }
        val rec = store.localRecording(id)
        if (rec != null) {
            if (rec.id != id || rec.audioFile.nameWithoutExtension != id) throw SyncError.BadMessage
            files.add(rec.audioFile)
        }
        store.db.transaction {
            store.markAudioDeleted(id)
            for (file in files) {
                if (!file.exists()) continue
                if (!file.isFile) throw IOException("not a file: ${file.name}")
                if (!file.delete() && file.exists()) throw IOException("could not delete ${file.name}")
            }
        }
        uploadWaits.remove(id)
        _revision.value += 1
    }

    /** A track fetched before, if it's still in the audio folder. */
    override fun cachedAudio(meetingId: String, track: String): File? {
        val names = config.audioFolder.list() ?: return null
        val name = names.firstOrNull { it.startsWith("$meetingId-$track.") && PlayerLogic.canPlay(File(it).extension) } ?: return null
        val file = File(config.audioFolder, name)
        // played again: kept another `keepAudioFor`
        PrivateFolder.touch(file)
        return file
    }

    /**
     * One track of a desktop meeting's audio ("me" is the mic, "them" the call; a phone recording is "them"), fetched
     * once into the audio folder under the kind of file the computer has. [progress] goes from 0 to 1.
     */
    override suspend fun audioFile(meetingId: String, track: String, progress: ((Double) -> Unit)?): File = withContext(dispatcher) {
        if (store.audioDeleted(meetingId)) throw SyncError.Remote("gone")
        cachedAudio(meetingId, track)?.let { return@withContext it }
        val s = session ?: throw SyncError.NotConnected
        PrivateFolder.make(config.audioFolder)
        // its own name, so two fetches of the same track can't write into one file
        val part = File(config.audioFolder, "${UUID.randomUUID().toString().uppercase()}.part")
        val out = withContext(Dispatchers.IO) { FileOutputStream(part) }
        var ext = "m4a"
        try {
            s.stream("audio", buildJsonObject { put("meetingId", meetingId); put("track", track) }, 30.seconds) { body ->
                val chunk = body["chunk"].stringOrNull()?.unbase64() ?: throw SyncError.BadMessage
                val index = body["index"].intOrNull() ?: throw SyncError.BadMessage
                val of = body["of"].intOrNull() ?: throw SyncError.BadMessage
                // an older computer leaves the kind out: it only ever served m4a
                if (index == 0) body["ext"].stringOrNull()?.let { ext = it }
                if (!PlayerLogic.canPlay(ext)) throw SyncError.UnplayableAudio
                withContext(Dispatchers.IO) { out.write(chunk) }
                progress?.invoke((index + 1).toDouble() / maxOf(of, 1))
                index >= of - 1
            }
            withContext(Dispatchers.IO) { out.close() }
            if (store.audioDeleted(meetingId)) throw SyncError.Remote("gone")
            val file = File(config.audioFolder, "$meetingId-$track.${ext.lowercase()}")
            file.delete()
            if (!part.renameTo(file)) throw IOException("could not keep the audio")
            file
        } catch (e: Throwable) {
            runCatching { out.close() }
            part.delete()
            throw e
        }
    }

    companion object {
        const val LAST_SYNC_KEY = "euraika-notetaker.sync.lastSync"
        const val LEGACY_LAST_SYNC_KEY = "yogurt.sync.lastSync"
        private val SYNCING_ENTITIES = setOf("meeting", "notes", "segments")

        private fun JsonElement?.boolOrNull(): Boolean? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

        /** Up to [n] bytes, fewer only at the end (InputStream.readNBytes is API 33+ on Android). */
        private fun readUpTo(input: InputStream, n: Int): ByteArray {
            val buf = ByteArray(n)
            var filled = 0
            while (filled < n) {
                val got = input.read(buf, filled, n - filled)
                if (got < 0) break
                filled += got
            }
            return if (filled == n) buf else buf.copyOf(filled)
        }
    }
}
