package net.euraika.notetaker.kit.sync

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import net.euraika.notetaker.kit.crypto.Box
import net.euraika.notetaker.kit.crypto.CPace
import net.euraika.notetaker.kit.crypto.PairKeys
import net.euraika.notetaker.kit.crypto.Sodium
import net.euraika.notetaker.kit.crypto.wipe

/** The computer this phone paired with, as its pairConfirm box said. */
class PairedDesktop(val id: String, val name: String, val key: ByteArray) {
    override fun equals(other: Any?) = other is PairedDesktop && other.id == id && other.name == name && other.key.contentEquals(key)
    override fun hashCode() = (id.hashCode() * 31 + name.hashCode()) * 31 + key.contentHashCode()
    override fun toString() = "PairedDesktop(id=$id, name=$name)"
}

private suspend fun frame(t: Transport, o: JsonObject) = t.send(o.encode())

private suspend fun message(t: Transport, type: String): JsonObject {
    val v = parseObject(t.receive()) ?: throw PairingError.Unreachable
    if (v["type"].stringOrNull() == "pairFail") {
        throw when (v["reason"].stringOrNull()) {
            "code" -> PairingError.WrongCode
            "tooMany" -> PairingError.TooMany
            "busy" -> SyncError.Remote("busy")
            else -> PairingError.Expired
        }
    }
    if (v["type"].stringOrNull() != type) throw PairingError.Unreachable
    return v
}

private fun bytes(v: JsonElement?, n: Int): ByteArray {
    val d = v.stringOrNull()?.unbase64()
    if (d == null || d.size != n) throw PairingError.Unreachable
    return d
}

/**
 * The phone's side of pairing over one fresh connection (app/src/main/companion/pairing.ts); the phone is CPace
 * responder B. The desktop gives each step 3 s and the whole exchange 10 s, so the code is typed before this runs.
 * sid = desktopSession ‖ phoneSession, CI = "euraika-notetaker-pair-v1" ‖ desktopSession ‖ phoneSession. Throws
 * [SyncError.Remote] ("busy") when the desktop asks to try again in a moment, [PairingError] otherwise.
 *
 * [phoneModel]: iOS sends its model identifier (e.g. "iPhone18,1"). Android is to send
 * "android:<Build.MANUFACTURER> <Build.MODEL>" (worked out in the app module). NOTE: today's desktop maps any
 * phoneModel through iphoneModel() in app/src/main/companion/phoneModel.ts, so an Android value shows as "iPhone"
 * there until the desktop learns the prefix; null leaves it out, and the desktop then uses [phoneName].
 */
suspend fun pairExchange(
    sodium: Sodium,
    t: Transport,
    code: String,
    phoneName: String,
    phoneKey: ByteArray,
    phoneId: String,
    phoneModel: String? = null,
): PairedDesktop {
    val phoneSession = sodium.random(16)
    frame(t, buildJsonObject {
        put("type", "pairHello"); put("v", 1); put("phoneSession", phoneSession.base64()); put("phoneName", phoneName)
    })
    val start = message(t, "pairStart")
    val desktopSession = bytes(start["desktopSession"], 16)
    val r = CPace.respond(
        sodium, code,
        ci = "euraika-notetaker-pair-v1".encodeToByteArray() + desktopSession + phoneSession,
        sid = desktopSession + phoneSession,
        ya = bytes(start["ya"], 32),
    )
    val keys = PairKeys(r.isk)
    wipe(r.isk)
    try {
        frame(t, buildJsonObject { put("type", "pairReply"); put("yb", r.yb.base64()) })
        val confirm = message(t, "pairConfirm")
        // a box that doesn't open means the code was wrong; pairDone still goes, so the desktop counts it and says so
        val desktop: PairedDesktop? = confirm["box"].stringOrNull()?.unbase64()
            ?.let { runCatching { Box.open(sodium, keys.toPhone, it, "pairConfirm".encodeToByteArray()) }.getOrNull() }
            ?.let { parseObject(it) }
            ?.let { v ->
                val key = runCatching { bytes(v["key"], 32) }.getOrNull()
                val id = v["id"].stringOrNull()
                if (key == null || id == null) null else PairedDesktop(id, v["name"].stringOrNull() ?: "Computer", key)
            }
        val identity = buildJsonObject {
            put("key", phoneKey.base64()); put("name", phoneName); put("id", phoneId)
            if (phoneModel != null) put("phoneModel", phoneModel)
        }
        val box = Box.seal(sodium, keys.toDesktop, identity.encode(), "pairDone".encodeToByteArray())
        frame(t, buildJsonObject { put("type", "pairDone"); put("box", box.base64()) })
        message(t, "pairOk")
        return desktop ?: throw PairingError.WrongCode
    } finally {
        keys.wipe()
    }
}
