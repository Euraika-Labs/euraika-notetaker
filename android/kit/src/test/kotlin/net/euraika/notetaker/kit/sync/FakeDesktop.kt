package net.euraika.notetaker.kit.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import net.euraika.notetaker.kit.JvmSodium
import net.euraika.notetaker.kit.crypto.Box
import net.euraika.notetaker.kit.crypto.CPace
import net.euraika.notetaker.kit.crypto.CipherState
import net.euraika.notetaker.kit.crypto.KeyPair
import net.euraika.notetaker.kit.crypto.NoiseKK
import net.euraika.notetaker.kit.crypto.PairKeys
import net.euraika.notetaker.kit.crypto.Sodium
import java.util.Base64
import java.util.Collections

/**
 * A stand-in for the desktop's companion server at the wire level, written from the TypeScript
 * (app/src/main/companion/server.ts, pairing.ts, session.ts, frames.ts, handlers.ts), not from the phone's Kotlin:
 * pairing as CPace initiator with the desktop's strict field checks, then Noise KK responder sessions with chunking and
 * rekey, answering hello, ping, echo, fail, drop and audio. Made-up data only.
 */
class FakeDesktop(private val sodium: Sodium = JvmSodium) {
    val id = "desk-1"
    var name = "Test Mac"
    var version = "9.9"
    var epoch = "epoch-1"
    val key: KeyPair = KeyPair.generate(sodium)
    /** the code now; null when pairing is closed */
    @Volatile var code: String? = "482913"
    /** answer every pairHello with this pairFail reason, while set */
    @Volatile var refusePairing: String? = null
    @Volatile var phoneKey: ByteArray? = null
    /** the pairDone box, opened */
    @Volatile var phone: JsonObject? = null
    var pairFails = Collections.synchronizedList(mutableListOf<String>())
    var rekeyBytes = 1L shl 30
    @Volatile var phoneRekeys = 0
    @Volatile var desktopRekeys = 0
    val requests: MutableList<JsonObject> = Collections.synchronizedList(mutableListOf())
    var audio: Map<String, ByteArray> = emptyMap()
    @Volatile var session: Channel? = null

    fun requests(type: String) = requests.filter { it["type"].stringOrNull() == type }

    /** A new connection to this desktop; it's served in [scope]. */
    fun connect(scope: CoroutineScope): Transport {
        val (phoneEnd, desktopEnd) = memoryPair()
        scope.launch { runCatching { serve(desktopEnd) }; desktopEnd.close() }
        return phoneEnd
    }

    suspend fun pushChanged(cursor: Int) {
        session!!.send(buildJsonObject { put("type", "changed"); put("body", buildJsonObject { put("cursor", cursor) }) })
    }

    /** Serves one connection until it ends. */
    suspend fun serve(t: Transport) {
        val first = t.receive()
        val hello = if (first.isNotEmpty() && first[0] == '{'.code.toByte()) parse(first) else null
        if (hello?.get("type").stringOrNull() == "pairHello") pairing(t, hello!!) else session(t, first)
    }

    // MARK: pairing (pairing.ts)

    private fun parse(b: ByteArray): JsonObject = Json.parseToJsonElement(b.decodeToString(throwOnInvalidSequence = true)) as JsonObject
    private suspend fun sendJson(t: Transport, o: JsonObject) = t.send(Json.encodeToString(JsonObject.serializer(), o).encodeToByteArray())
    private fun b64(b: ByteArray) = Base64.getEncoder().encodeToString(b)

    /** pairing.ts bytes(): a string of canonical base64 decoding to exactly [length] bytes */
    private fun bytes(v: JsonElement?, length: Int): ByteArray {
        val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: error("pairing: bad field")
        require(s.length <= 200) { "pairing: bad field" }
        val out = Base64.getDecoder().decode(s)
        require(out.size == length && b64(out) == s) { "pairing: bad field" }
        return out
    }

    private suspend fun message(t: Transport, type: String): JsonObject {
        val v = parse(t.receive())
        require(v["type"].stringOrNull() == type) { "pairing: expected $type" }
        return v
    }

    private suspend fun pairing(t: Transport, hello: JsonObject) {
        refusePairing?.let { sendJson(t, buildJsonObject { put("type", "pairFail"); put("reason", it) }); return }
        require(hello["v"]?.jsonPrimitive?.let { !it.isString && it.content == "1" } == true) { "pairing: bad hello" }
        val phoneSession = bytes(hello["phoneSession"], 16)
        require(hello["phoneName"].stringOrNull() != null)
        val code = code ?: run { sendJson(t, buildJsonObject { put("type", "pairFail"); put("reason", "expired") }); return }
        val desktopSession = sodium.random(16)
        val sid = desktopSession + phoneSession
        val ci = "euraika-notetaker-pair-v1".encodeToByteArray() + desktopSession + phoneSession
        val start = CPace.start(sodium, code, ci, sid)
        sendJson(t, buildJsonObject {
            put("type", "pairStart"); put("v", 1); put("desktopSession", b64(desktopSession)); put("desktopId", id); put("ya", b64(start.ya))
        })
        val yb = bytes(message(t, "pairReply")["yb"], 32)
        val keys = PairKeys(CPace.finish(sodium, start.secret, yb))
        val mine = buildJsonObject { put("key", b64(key.publicKey)); put("name", name); put("id", id) }
        sendJson(t, buildJsonObject {
            put("type", "pairConfirm")
            put("box", b64(Box.seal(sodium, keys.toPhone, Json.encodeToString(JsonObject.serializer(), mine).encodeToByteArray(), "pairConfirm".encodeToByteArray())))
        })
        val done = message(t, "pairDone")
        val v = runCatching {
            val box = Base64.getDecoder().decode(done["box"].stringOrNull()!!)
            parse(Box.open(sodium, keys.toDesktop, box, "pairDone".encodeToByteArray())).also { bytes(it["key"], 32) }
        }.getOrNull()
        if (v == null) {
            pairFails.add("code")
            sendJson(t, buildJsonObject { put("type", "pairFail"); put("reason", "code") })
            return
        }
        phone = v
        phoneKey = bytes(v["key"], 32)
        sendJson(t, buildJsonObject { put("type", "pairOk") })
    }

    // MARK: sessions (server.ts session)

    private suspend fun session(t: Transport, first: ByteArray) {
        val rs = phoneKey ?: return
        val noise = NoiseKK(sodium, initiator = false, s = key, rs = rs, prologue = "euraika-notetaker-v1".encodeToByteArray())
        // throws when the phone isn't the paired one: closed, no request seen
        noise.readMessage(first)
        t.send(noise.writeMessage(ByteArray(0)))
        val (send, recv) = noise.split()
        val channel = Channel(t, send, recv)
        session = channel
        while (true) {
            val msg = channel.receive(t.receive()) ?: continue
            requests.add(msg)
            val type = msg["type"].stringOrNull()
            if (type == "ping") {
                channel.send(buildJsonObject { msg["id"].stringOrNull()?.let { put("id", it) }; put("type", "pong"); put("body", JsonObject(emptyMap())) })
                continue
            }
            val id = msg["id"].stringOrNull() ?: return t.close()
            handle(channel, t, id, type, msg["body"].objectOrNull() ?: JsonObject(emptyMap()))
        }
    }

    private suspend fun handle(c: Channel, t: Transport, id: String, type: String?, body: JsonObject) {
        suspend fun ok(b: JsonObject) = c.send(buildJsonObject { put("id", id); put("type", "ok"); put("body", b) })
        suspend fun error(code: String) = c.send(buildJsonObject { put("id", id); put("type", "error"); put("body", buildJsonObject { put("code", code) }) })
        when (type) {
            "hello" ->
                if (body["schema"].intOrNull() != 1) error("schema")
                else ok(buildJsonObject { put("desktopId", this@FakeDesktop.id); put("desktopName", name); put("desktopVersion", version); put("epoch", epoch) })
            "echo" -> ok(buildJsonObject { put("text", body["text"] ?: JsonPrimitive("")) })
            "fail" -> error(body["code"].stringOrNull() ?: "failed")
            "drop" -> t.close()
            "ignore" -> {}
            "audio" -> {
                val file = audio[body["meetingId"].stringOrNull()] ?: return error("gone")
                val parts = file.toList().chunked(4).map { it.toByteArray() }.ifEmpty { listOf(ByteArray(0)) }
                for ((i, p) in parts.withIndex()) {
                    c.send(buildJsonObject {
                        put("id", id); put("type", "audioChunk")
                        put("body", buildJsonObject { put("chunk", b64(p)); put("index", i); put("of", parts.size); put("ext", "m4a") })
                    })
                }
            }
            else -> error("unknown-type")
        }
    }

    /** session.ts SecureChannel plus frames.ts splitMessage/Reassembler. */
    inner class Channel(private val t: Transport, private val tx: CipherState, private val rx: CipherState) {
        private val writing = Mutex()
        private var sent = 0L
        private val parts = mutableListOf<ByteArray>()
        private var of = 0

        fun receive(ct: ByteArray): JsonObject? {
            val v = parse(rx.decrypt(ct))
            val msg: JsonObject = if (!v.containsKey("chunk")) {
                check(of == 0) { "frames: message inside a chunked one" }
                v
            } else {
                val n = v["of"].intOrNull()!!
                check(n >= 2 && (of == 0 || of == n))
                of = n
                parts.add(Base64.getDecoder().decode(v["chunk"].stringOrNull()!!))
                if (parts.size < of) return null
                val whole = parts.fold(ByteArray(0)) { a, b -> a + b }
                parts.clear(); of = 0
                parse(whole).also { check(!it.containsKey("chunk")) }
            }
            if (msg["type"].stringOrNull() == "rekey" && !msg.containsKey("id")) {
                rx.rekey()
                phoneRekeys++
                return null
            }
            return msg
        }

        suspend fun send(message: JsonObject) = writing.withLock {
            if (sent >= rekeyBytes) {
                t.send(tx.encrypt(Json.encodeToString(JsonObject.serializer(), buildJsonObject { put("type", "rekey") }).encodeToByteArray()))
                tx.rekey()
                desktopRekeys++
                sent = 0
            }
            val bytes = Json.encodeToString(JsonObject.serializer(), message).encodeToByteArray()
            val plain = if (bytes.size <= 60000) listOf(bytes) else {
                val n = (bytes.size + 43999) / 44000
                (0 until n).map { i ->
                    val slice = bytes.copyOfRange(i * 44000, minOf(bytes.size, (i + 1) * 44000))
                    Json.encodeToString(JsonObject.serializer(), buildJsonObject { put("chunk", b64(slice)); put("of", n) }).encodeToByteArray()
                }
            }
            for (p in plain) {
                val ct = tx.encrypt(p)
                sent += ct.size
                t.send(ct)
            }
        }
    }
}
