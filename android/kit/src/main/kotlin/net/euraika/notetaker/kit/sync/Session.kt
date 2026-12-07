package net.euraika.notetaker.kit.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import net.euraika.notetaker.kit.crypto.CipherState
import net.euraika.notetaker.kit.crypto.KeyPair
import net.euraika.notetaker.kit.crypto.NoiseKK
import net.euraika.notetaker.kit.crypto.Sodium
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/** What the desktop said to `hello`. */
data class DesktopHello(
    val desktopId: String,
    val desktopName: String,
    val desktopVersion: String = "",
    /** names the desktop's change log; another one means its database was replaced */
    val epoch: String?,
)

/**
 * An open session with the paired desktop: requests `{id, type, body}` answered `{id, type: ok|error, body}`.
 * The real one is Noise KK over TCP; tests use a stand-in desktop.
 *
 * Threading: every method may be called from any coroutine. [stream]'s `each` runs in the caller's coroutine, one body
 * at a time. [onChanged] runs on the session's reader and [onClose] on whichever thread closed the session: keep them
 * short and hop to your own dispatcher (e.g. `scope.launch { ... }`) for real work.
 */
interface DesktopSession {
    val hello: DesktopHello

    /** The ok body, or throws [SyncError.Remote] for an error reply, [SyncError.Timeout], or [SyncError.Closed]. */
    suspend fun request(type: String, body: JsonObject, timeout: Duration): JsonObject

    /**
     * For replies that come as several messages (`audio` → audioChunk): [each] gets every body until it returns true.
     * [timeout] counts from the last message, so a long file keeps going as long as it moves.
     */
    suspend fun stream(type: String, body: JsonObject, timeout: Duration, each: suspend (JsonObject) -> Boolean)

    /** the desktop's log moved (`changed {cursor}`) */
    var onChanged: (() -> Unit)?

    /** the connection ended, for whatever reason */
    var onClose: (() -> Unit)?

    fun close()
}

/**
 * The JSON app layer over Noise transport messages, exactly as app/src/main/companion/session.ts and frames.ts:
 * a message over 60000 bytes goes as {chunk: base64 of the next 44000-byte slice, of}; `{type: "rekey"}` with no
 * id moves the sender's key, after 1 GiB or an hour. Mirrors Session.swift.
 */
class NoiseSession private constructor(
    private val transport: Transport,
    private val tx: CipherState,
    rx: CipherState,
    private val rekeyBytes: Long,
    private val rekeyAfterNanos: Long,
    private val now: () -> Long,
    context: CoroutineContext,
) : DesktopSession {
    companion object {
        const val CHUNK_AT = 60000
        const val CHUNK_BYTES = 44000
        const val MAX_MESSAGE = 64 * 1024 * 1024
        private val PROLOGUE = "euraika-notetaker-v1".encodeToByteArray()
        private val REKEY_MESSAGE = """{"type":"rekey"}""".encodeToByteArray()

        /**
         * Runs the handshake (the phone initiates) and `hello`. The desktop wants the first transport message within
         * 3 s of its reply, so hello goes straight after. A desktop that closes instead of answering, or whose answer
         * doesn't verify, doesn't know this phone: [SyncError.Unrecognised]. One that says nothing for
         * [handshakeTimeout]: [SyncError.Timeout]. [context] runs the reader and writers (not the callers' code).
         */
        suspend fun open(
            sodium: Sodium,
            transport: Transport,
            phone: KeyPair,
            desktopKey: ByteArray,
            appVersion: String,
            phoneModel: String? = null,
            rekeyBytes: Long = 1L shl 30,
            rekeyAfter: Duration = 1.hours,
            handshakeTimeout: Duration = 5.seconds,
            context: CoroutineContext = Dispatchers.Default,
        ): NoiseSession {
            val noise = NoiseKK(sodium, initiator = true, s = phone, rs = desktopKey, prologue = PROLOGUE)
            transport.send(noise.writeMessage(ByteArray(0)))
            // a desktop that says nothing at all is slow or gone, not refusing: closing the transport ends the wait
            val late = AtomicBoolean(false)
            val reply = coroutineScope {
                val timer = launch { delay(handshakeTimeout); late.set(true); transport.close() }
                try {
                    transport.receive()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    throw if (late.get()) SyncError.Timeout else SyncError.Unrecognised
                } finally {
                    timer.cancel()
                }
            }
            try { noise.readMessage(reply) } catch (e: Exception) { throw SyncError.Unrecognised }
            val (send, recv) = noise.split()
            val s = NoiseSession(transport, send, recv, rekeyBytes, rekeyAfter.inWholeNanoseconds, System::nanoTime, context)
            s.readLoop()
            try {
                val h = s.request("hello", buildJsonObject {
                    put("appVersion", appVersion)
                    put("schema", 1)
                    if (phoneModel != null) put("phoneModel", phoneModel)
                }, 10.seconds)
                s.hello = DesktopHello(
                    desktopId = h["desktopId"].stringOrNull() ?: "",
                    desktopName = h["desktopName"].stringOrNull() ?: "",
                    desktopVersion = h["desktopVersion"].stringOrNull() ?: "",
                    epoch = h["epoch"].stringOrNull(),
                )
            } catch (e: Throwable) {
                s.close()
                throw e
            }
            return s
        }

        /** One app message as the plaintexts to encrypt: itself, or its chunks (frames.ts splitMessage). */
        fun split(bytes: ByteArray): List<ByteArray> {
            if (bytes.size <= CHUNK_AT) return listOf(bytes)
            if (bytes.size > MAX_MESSAGE) throw SyncError.BadMessage
            val of = (bytes.size + CHUNK_BYTES - 1) / CHUNK_BYTES
            return (0 until of).map { i ->
                val slice = bytes.copyOfRange(i * CHUNK_BYTES, minOf(bytes.size, (i + 1) * CHUNK_BYTES))
                buildJsonObject { put("chunk", slice.base64()); put("of", of) }.encode()
            }
        }
    }

    @Volatile
    override var hello = DesktopHello(desktopId = "", desktopName = "", epoch = null)
        private set

    @Volatile override var onChanged: (() -> Unit)? = null
    @Volatile override var onClose: (() -> Unit)? = null

    private val scope = CoroutineScope(SupervisorJob() + context)
    private val inbound = Inbound(rx)

    // guarded by lock
    private val lock = Any()
    private var nextId = 0
    private val waiting = HashMap<String, CompletableDeferred<JsonObject>>()
    private val streams = HashMap<String, Channel<JsonObject>>()
    private var closed = false

    // guarded by writeMutex: one message at a time, so the chunks of two never interleave and nonces stay in order
    private val writeMutex = Mutex()
    private var sent = 0L
    private var sentSince = now()

    val isClosed: Boolean get() = synchronized(lock) { closed }

    // MARK: requests

    private fun register(): String = synchronized(lock) {
        if (closed) throw SyncError.Closed
        nextId++
        nextId.toString()
    }

    override suspend fun request(type: String, body: JsonObject, timeout: Duration): JsonObject {
        val reply = CompletableDeferred<JsonObject>()
        val id = synchronized(lock) { register().also { waiting[it] = reply } }
        try {
            send(message(id, type, body)) { finish(id, it) }
            return withTimeoutOrNull(timeout) { reply.await() } ?: throw SyncError.Timeout
        } finally {
            synchronized(lock) { if (waiting[id] === reply) waiting.remove(id) }
        }
    }

    override suspend fun stream(type: String, body: JsonObject, timeout: Duration, each: suspend (JsonObject) -> Boolean) {
        val bodies = Channel<JsonObject>(Channel.UNLIMITED)
        val id = synchronized(lock) { register().also { streams[it] = bodies } }
        try {
            send(message(id, type, body)) { endStream(id, it) }
            while (true) {
                val r = withTimeoutOrNull(timeout) { bodies.receiveCatching() } ?: throw SyncError.Timeout
                if (r.isClosed) throw r.exceptionOrNull() ?: SyncError.Closed
                if (each(r.getOrThrow())) return
            }
        } finally {
            synchronized(lock) { if (streams[id] === bodies) streams.remove(id) }
            bodies.cancel()
        }
    }

    private fun message(id: String, type: String, body: JsonObject) = buildJsonObject {
        put("id", id); put("type", type); put("body", body)
    }

    private fun finish(id: String, error: Throwable) {
        val c = synchronized(lock) { waiting.remove(id) } ?: return
        c.completeExceptionally(error)
    }

    private fun endStream(id: String, error: Throwable) {
        val c = synchronized(lock) { streams.remove(id) } ?: return
        c.close(error)
    }

    // MARK: writing

    /**
     * The write runs in the session's scope, not the caller's: a caller that gives up (timeout, cancellation) must not
     * cut a chunked message in half. A failed write fails the request through [failed].
     */
    private fun send(message: JsonObject, failed: (Throwable) -> Unit) {
        scope.launch {
            try {
                writeMutex.withLock { writeNow(message) }
            } catch (e: Throwable) {
                failed(if (e is CancellationException) SyncError.Closed else e)
            }
        }
    }

    private suspend fun writeNow(message: JsonObject) {
        if (isClosed) throw SyncError.Closed
        if (sent >= rekeyBytes || now() - sentSince >= rekeyAfterNanos) {
            put(tx.encrypt(REKEY_MESSAGE))
            tx.rekey()
            sent = 0
            sentSince = now()
        }
        for (part in split(message.encode())) {
            val ct = tx.encrypt(part)
            sent += ct.size
            put(ct)
        }
    }

    private suspend fun put(ct: ByteArray) {
        try {
            transport.send(ct)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            close()
            throw SyncError.Closed
        }
    }

    // MARK: reading

    /** Decrypting and putting chunks together happen on the reader; only whole messages are delivered. */
    private fun readLoop() {
        scope.launch {
            try {
                while (true) {
                    val msg = inbound.take(transport.receive()) ?: continue
                    deliver(msg)
                }
            } catch (_: Throwable) {
                // closed, or something malformed: either way the session is over
            } finally {
                inbound.wipe()
                close()
            }
        }
    }

    private fun deliver(msg: JsonObject) {
        val type = msg["type"].stringOrNull()
        val id = msg["id"].stringOrNull()
        if (type == "changed" && id == null) {
            if (!isClosed) onChanged?.invoke()
            return
        }
        if (id == null) return
        val body = msg["body"].objectOrNull() ?: JsonObject(emptyMap())
        val remoteError = { SyncError.Remote(body["code"].stringOrNull() ?: "failed") }
        var reply: CompletableDeferred<JsonObject>? = null
        synchronized(lock) {
            if (closed) return
            val s = streams[id]
            if (s != null) {
                if (type == "error") { streams.remove(id); s.close(remoteError()) } else s.trySend(body)
                return
            }
            if (type == "ok" || type == "pong" || type == "error") reply = waiting.remove(id)
        }
        if (type == "error") reply?.completeExceptionally(remoteError()) else reply?.complete(body)
    }

    override fun close() {
        val pending: List<CompletableDeferred<JsonObject>>
        val open: List<Channel<JsonObject>>
        synchronized(lock) {
            if (closed) return
            closed = true
            pending = waiting.values.toList(); waiting.clear()
            open = streams.values.toList(); streams.clear()
        }
        transport.close()
        // the receiving key is wiped by the reader as it stops (it may be mid-decrypt right now)
        tx.wipeKey()
        for (c in pending) c.completeExceptionally(SyncError.Closed)
        for (c in open) c.close(SyncError.Closed)
        scope.cancel()
        onClose?.invoke()
    }
}

/**
 * The receiving half of a session, used only by its reader: decrypts, moves the key on `{type: "rekey"}` (no id),
 * and joins `{chunk, of}` parts into one buffer as they come (each byte copied once).
 */
internal class Inbound(private val rx: CipherState) {
    private var whole = ByteArray(0)
    private var filled = 0
    private var of = 0
    private var seen = 0

    /** A whole app message, or null while chunks are still coming (or for a rekey). Throws on anything malformed. */
    fun take(ct: ByteArray): JsonObject? {
        val msg = reassemble(rx.decrypt(ct)) ?: return null
        if (msg["type"].stringOrNull() == "rekey" && !msg.containsKey("id")) {
            rx.rekey()
            return null
        }
        return msg
    }

    private fun reassemble(plain: ByteArray): JsonObject? {
        val v = parseObject(plain) ?: throw SyncError.BadMessage
        val chunk = v["chunk"]
        if (chunk == null) {
            if (of != 0) throw SyncError.BadMessage
            return v
        }
        val part = chunk.stringOrNull()?.unbase64() ?: throw SyncError.BadMessage
        val n = v["of"].intOrNull() ?: throw SyncError.BadMessage
        if (n < 2 || (of != 0 && n != of) || n > NoiseSession.MAX_MESSAGE / NoiseSession.CHUNK_BYTES + 1) throw SyncError.BadMessage
        if (of == 0) {
            of = n
            whole = ByteArray(minOf(n.toLong() * NoiseSession.CHUNK_BYTES, NoiseSession.MAX_MESSAGE.toLong()).toInt())
            filled = 0
        }
        if (filled + part.size > NoiseSession.MAX_MESSAGE) throw SyncError.BadMessage
        if (filled + part.size > whole.size) whole = whole.copyOf(minOf(maxOf(whole.size * 2, filled + part.size), NoiseSession.MAX_MESSAGE))
        part.copyInto(whole, filled)
        filled += part.size
        seen++
        if (seen < of) return null
        val bytes = if (filled == whole.size) whole else whole.copyOf(filled)
        whole = ByteArray(0); filled = 0; of = 0; seen = 0
        val msg = parseObject(bytes) ?: throw SyncError.BadMessage
        if (msg.containsKey("chunk")) throw SyncError.BadMessage
        return msg
    }

    fun wipe() = rx.wipeKey()
}
