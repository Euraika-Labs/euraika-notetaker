package so.yogurt.kit.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import so.yogurt.kit.JvmSodium
import so.yogurt.kit.crypto.KeyPair
import so.yogurt.kit.store.Store
import so.yogurt.kit.store.notesHash
import so.yogurt.kit.store.tempStore
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val emptyBody = JsonObject(emptyMap())

fun obj(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.associate { (k, v) -> k to json(v) })

fun json(v: Any?): JsonElement = when (v) {
    null -> JsonNull
    is JsonElement -> v
    is String -> JsonPrimitive(v)
    is Number -> JsonPrimitive(v)
    is Boolean -> JsonPrimitive(v)
    is List<*> -> JsonArray(v.map { json(it) })
    else -> error("no JSON for $v")
}

/**
 * A stand-in for the desktop's companion server at the level of app messages (FakeDesktop in the iOS
 * SyncEngine tests): a change log served by `pull`, ops, uploads (staged audio is dropped when a session ends, as on
 * the desktop), ask and audio. Made-up data only. Touched only on the engine's thread.
 */
class FakeCompanion {
    val id = "desk-1"
    var name = "Test Mac"
    var epoch = "epoch-1"
    /** the change log; a change's seq is its index + 1 */
    val log = mutableListOf<JsonObject>()
    val requests = mutableListOf<Pair<String, JsonObject>>()
    var opReply: (JsonObject) -> JsonObject = { obj("applied" to true) }
    /** close the session instead of answering this request */
    var dropWhen: (String, JsonObject) -> Boolean = { _, _ -> false }
    /** awaited before answering, to hold a request open */
    var hold: (suspend (String, JsonObject) -> Unit)? = null
    val imported = mutableMapOf<String, Int>()
    val importedAudio = mutableMapOf<String, ByteArray>()
    val staged = mutableMapOf<String, Pair<ByteArray, Int>>()
    val audioFiles = mutableMapOf<String, ByteArray>()
    /** the kind of file the computer serves ("ext" on the first chunk); left out for an older computer */
    val audioExt = mutableMapOf<String, String>()
    val sessions = mutableListOf<FakeSession>()
    /** every pull is refused with this, while set */
    var pullError: SyncError? = null
    /** answers uploadAudio instead of the usual staging, while set */
    var uploadAudioReply: ((JsonObject) -> JsonObject)? = null

    fun requests(type: String): List<JsonObject> = requests.filter { it.first == type }.map { it.second }

    fun addMeeting(id: String, title: String, startedAt: Long = 1000, trashedAt: Long? = null) {
        log.add(obj("entity" to "meeting", "id" to id, "record" to obj(
            "id" to id, "title" to title, "startedAt" to startedAt, "endedAt" to startedAt + 1000,
            "attendees" to emptyList<Any>(), "app" to null, "trashedAt" to trashedAt, "language" to null,
        )))
    }

    fun addNotes(id: String, mine: String) {
        log.add(obj("entity" to "notes", "id" to id, "record" to obj("meetingId" to id, "mine" to mine, "summary" to null, "mineHash" to notesHash(mine))))
    }

    fun answer(type: String, body: JsonObject): JsonObject = when (type) {
        "ping" -> emptyBody
        "pull" -> {
            pullError?.let { throw it }
            val since = body["since"].intOrNull() ?: 0
            val limit = body["limit"].intOrNull() ?: 200
            val page = log.drop(since).take(limit)
            val cursor = since + page.size
            obj("changes" to JsonArray(page), "cursor" to cursor, "more" to (cursor < log.size), "epoch" to epoch)
        }
        "op" -> opReply(body)
        "uploadMeeting" -> {
            val id = body["meeting"].objectOrNull()?.get("id").stringOrNull() ?: ""
            if (imported[id] != null) obj("accepted" to true, "imported" to true)
            else {
                staged[id] = ByteArray(0) to 0
                obj("accepted" to true)
            }
        }
        "uploadAudio" -> uploadAudioReply?.invoke(body) ?: uploadAudio(body)
        "ask" -> obj(
            "answer" to "Made-up answer to: ${body["question"].stringOrNull() ?: ""}",
            "sources" to listOf(obj("meetingId" to "m1", "title" to "Banana sync", "atMs" to 1200, "text" to "we chose bananas")),
        )
        else -> throw SyncError.Remote("unknown-type")
    }

    private fun uploadAudio(body: JsonObject): JsonObject {
        val id = body["meetingId"].stringOrNull() ?: ""
        val index = body["index"].intOrNull() ?: -1
        val of = body["of"].intOrNull() ?: 0
        val chunk = Base64.getDecoder().decode(body["chunk"].stringOrNull() ?: "")
        var u = staged[id] ?: throw SyncError.Remote("gone")
        if (index == 0) u = ByteArray(0) to 0 else if (index != u.second) throw SyncError.Remote("order")
        u = (u.first + chunk) to index + 1
        staged[id] = u
        if (u.second != of) return obj("received" to index)
        staged.remove(id)
        imported[id] = (imported[id] ?: 0) + 1
        importedAudio[id] = u.first
        log.add(obj("entity" to "meeting", "id" to id, "record" to obj("id" to id, "title" to "Imported", "startedAt" to 1, "attendees" to emptyList<Any>())))
        return obj("received" to index, "done" to true, "imported" to true)
    }
}

class FakeSession(private val desktop: FakeCompanion) : DesktopSession {
    override val hello = DesktopHello(desktopId = desktop.id, desktopName = desktop.name, epoch = desktop.epoch)
    override var onChanged: (() -> Unit)? = null
    override var onClose: (() -> Unit)? = null
    var closed = false
        private set

    override suspend fun request(type: String, body: JsonObject, timeout: Duration): JsonObject {
        if (closed) throw SyncError.Closed
        desktop.requests.add(type to body)
        desktop.hold?.invoke(type, body)
        if (closed) throw SyncError.Closed
        if (desktop.dropWhen(type, body)) {
            close()
            throw SyncError.Closed
        }
        return desktop.answer(type, body)
    }

    override suspend fun stream(type: String, body: JsonObject, timeout: Duration, each: suspend (JsonObject) -> Boolean) {
        if (closed) throw SyncError.Closed
        desktop.requests.add(type to body)
        val id = body["meetingId"].stringOrNull() ?: ""
        val data = desktop.audioFiles[id] ?: throw SyncError.Remote("gone")
        val parts = data.toList().chunked(4).map { it.toByteArray() }.ifEmpty { listOf(ByteArray(0)) }
        for ((i, p) in parts.withIndex()) {
            val chunk = buildJsonObject {
                put("chunk", Base64.getEncoder().encodeToString(p)); put("index", i); put("of", parts.size)
                if (i == 0) desktop.audioExt[id]?.let { put("ext", it) }
            }
            if (each(chunk)) return
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        // as on the desktop: audio half received is dropped when the connection goes
        desktop.staged.clear()
        onClose?.invoke()
    }
}

class FakeNetwork(private val desktop: FakeCompanion) : SyncNetwork {
    var shown: List<FoundDesktop> = listOf(FoundDesktop(DiscoveredDesktop(desktop.id, desktop.name, false), Endpoint("127.0.0.1", 1)))
    private var update: ((List<FoundDesktop>) -> Unit)? = null
    private var pathChanged: (() -> Unit)? = null
    private var localNetwork: ((Boolean) -> Unit)? = null
    var openError: Throwable? = null
    var holdOpen: (suspend () -> Unit)? = null
    var opens = 0
    var pairResult: () -> PairedDesktop = { PairedDesktop(desktop.id, desktop.name, ByteArray(32) { 9 }) }
    val pairCalls = mutableListOf<Triple<String, ByteArray, String>>()

    val isBrowsing: Boolean get() = update != null
    override fun browse(update: (List<FoundDesktop>) -> Unit) { this.update = update; update(shown) }
    override fun stopBrowsing() { update = null }
    fun show(list: List<FoundDesktop>) { shown = list; update?.invoke(list) }
    override fun watchPath(changed: () -> Unit) { pathChanged = changed }
    override fun watchLocalNetwork(denied: (Boolean) -> Unit) { localNetwork = denied }
    /** what Android says when the local network is refused (true) or allowed again (false) */
    fun denyLocalNetwork(denied: Boolean) { localNetwork?.invoke(denied) }
    fun changePath() { pathChanged?.invoke() }

    override suspend fun pair(at: FoundDesktop, code: String, phoneName: String, phoneKey: ByteArray, phoneId: String): PairedDesktop {
        pairCalls.add(Triple(code, phoneKey, phoneId))
        return pairResult()
    }

    override suspend fun open(at: FoundDesktop, phone: KeyPair, desktopKey: ByteArray, appVersion: String): DesktopSession {
        opens += 1
        holdOpen?.invoke()
        openError?.let { throw it }
        val s = FakeSession(desktop)
        desktop.sessions.add(s)
        return s
    }
}

/** A gate a test opens when it's ready. */
class Gate {
    private val opened = CompletableDeferred<Unit>()
    suspend fun await() = opened.await()
    fun open() { opened.complete(Unit) }
}

/**
 * One thread standing in for Android's main thread with `Dispatchers.Main.immediate`: work already on it runs at once,
 * anything else is queued to it.
 */
class ImmediateThread : CoroutineDispatcher(), AutoCloseable {
    @Volatile private var thread: Thread? = null
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "engine-test").also { it.isDaemon = true; thread = it } }
    override fun isDispatchNeeded(context: CoroutineContext) = Thread.currentThread() !== thread
    override fun dispatch(context: CoroutineContext, block: Runnable) = executor.execute(block)
    override fun close() { executor.shutdownNow() }
}

fun testConfig(): SyncConfig = SyncConfig(
    audioFolder = File(Files.createTempDirectory("yogurt-audio").toFile(), "audio"),
    offlineAfter = 300.milliseconds,
    firstBrowseDelay = Duration.ZERO,
    retryFrom = 10.milliseconds,
    retryUpTo = 40.milliseconds,
    keepalive = 60.seconds,
    pullLimit = 2,
    audioChunk = 10,
    uploadRetryFrom = 150.milliseconds,
    uploadRetryUpTo = 600.milliseconds,
)

fun testPairing(desktop: String = "desk-1") = Pairing(
    phonePrivateKey = KeyPair.generate(JvmSodium).privateKey, phoneId = "phone-1", desktopId = desktop, desktopName = "Test Mac",
    desktopKey = ByteArray(32) { 9 },
)

class Rig(paired: Boolean, config: SyncConfig, scope: CoroutineScope, seed: (FakeCompanion) -> Unit) {
    val desktop = FakeCompanion().also(seed)
    val network = FakeNetwork(desktop)
    val store: Store = tempStore()
    val vault = MemoryVault(if (paired) testPairing() else null)
    val prefs = MemoryKeyValueStore()
    val engine = SyncEngine(store, vault, network, JvmSodium, prefs, scope, config)

    val status: ConnectionStatus get() = engine.status.value
    val connected: Boolean get() = (status as? ConnectionStatus.Connected)?.let { it.syncing == null } == true
}

/** Runs [body] on an engine thread, as the app runs the engine on the main thread. */
fun engineTest(
    paired: Boolean = true,
    config: SyncConfig = testConfig(),
    seed: (FakeCompanion) -> Unit = {},
    body: suspend Rig.() -> Unit,
) {
    ImmediateThread().use { thread ->
        runBlocking(thread) {
            val scope = CoroutineScope(SupervisorJob() + thread)
            try {
                val rig = Rig(paired, config, scope, seed)
                try {
                    withTimeout(30.seconds) { rig.body() }
                } finally {
                    config.audioFolder.parentFile.deleteRecursively()
                }
            } finally {
                scope.cancel()
            }
        }
    }
}
