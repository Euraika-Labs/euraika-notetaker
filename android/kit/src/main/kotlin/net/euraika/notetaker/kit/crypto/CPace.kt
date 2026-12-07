package net.euraika.notetaker.kit.crypto

/**
 * The initiator's state between [CPace.start] and [CPace.finish]. Single use: finishing wipes the scalar,
 * whether it succeeds or not. Not thread-safe.
 */
class CPaceSecret internal constructor(
    internal val scalar: ByteArray,
    internal val sid: ByteArray,
    internal val ya: ByteArray,
    internal val ada: ByteArray,
) {
    private var used = false

    internal fun finish(sodium: Sodium, yb: ByteArray, adb: ByteArray): ByteArray {
        if (used) fail(CryptoError.SecretUsed)
        used = true
        try {
            return CPace.isk(sodium, sid, CPace.scalarMultVfy(sodium, scalar, yb), ya, ada, yb, adb)
        } finally {
            wipe(scalar)
        }
    }
}

data class CPaceStart(val ya: ByteArray, val secret: CPaceSecret)
data class CPaceResponse(val yb: ByteArray, val isk: ByteArray)

/**
 * CPace on ristretto255 + SHA-512, initiator/responder setting, exactly as draft-irtf-cfrg-cpace-21.
 * The desktop is A (initiator), the phone is B (responder). Mirrors app/src/main/companion/cpace.ts and CPace.swift.
 */
object CPace {
    private val DSI = "CPaceRistretto255".encodeToByteArray()
    private val DSI_ISK = "CPaceRistretto255_ISK".encodeToByteArray()
    private const val SHA512_BLOCK = 128

    /** LEB128 length (the length half of the draft's prepend_len). */
    internal fun lengthPrefix(count: Int): ByteArray {
        val out = ArrayList<Byte>()
        var n = count
        do {
            out.add(((n and 0x7f) or (if (n >= 0x80) 0x80 else 0)).toByte())
            n = n ushr 7
        } while (n > 0)
        return out.toByteArray()
    }

    internal fun prependLen(data: ByteArray): ByteArray = lengthPrefix(data.size) + data

    fun lvCat(vararg parts: ByteArray): ByteArray = parts.fold(ByteArray(0)) { acc, p -> acc + prependLen(p) }

    fun generatorString(prs: String, ci: ByteArray, sid: ByteArray): ByteArray {
        val p = prs.encodeToByteArray()
        // pads DSI and PRS out to a whole hash block, so hashing time doesn't depend on the code
        val zpad = maxOf(0, SHA512_BLOCK - prependLen(p).size - prependLen(DSI).size - 1)
        return lvCat(DSI, p, ByteArray(zpad), ci, sid)
    }

    /** The encoded generator g. */
    fun generator(sodium: Sodium, prs: String, ci: ByteArray, sid: ByteArray): ByteArray {
        val gs = generatorString(prs, ci, sid)
        val hash = sodium.sha512(gs)
        wipe(gs)
        try {
            return sodium.ristrettoFromHash(hash) ?: fail(CryptoError.BadPoint)
        } finally {
            wipe(hash)
        }
    }

    /** 32 random bytes with the bits above 252 cleared (the draft's recommended sampling). */
    internal fun sampleScalar(sodium: Sodium): ByteArray {
        val y = sodium.random(32)
        y[31] = (y[31].toInt() and 0x0f).toByte()
        return y
    }

    /** scalar_mult_vfy: throws on an invalid encoding or the identity, which means abort. */
    internal fun scalarMultVfy(sodium: Sodium, y: ByteArray, x: ByteArray): ByteArray {
        if (x.size != 32 || y.size != 32) fail(CryptoError.BadPoint)
        return sodium.ristrettoScalarMult(y, x) ?: fail(CryptoError.BadPoint)
    }

    /** Wipes K once hashed. */
    internal fun isk(sodium: Sodium, sid: ByteArray, k: ByteArray, ya: ByteArray, ada: ByteArray, yb: ByteArray, adb: ByteArray): ByteArray {
        val parts = listOf(DSI_ISK, sid, k, ya, ada, yb, adb).flatMap { listOf(lengthPrefix(it.size), it) }
        try {
            return sodium.sha512(*parts.toTypedArray())
        } finally {
            wipe(k)
        }
    }

    /** Initiator, step 1: send `ya` (the public share Ya), keep `secret` for [finish]. Never pass [testScalar] outside test vectors. */
    fun start(sodium: Sodium, prs: String, ci: ByteArray, sid: ByteArray, ada: ByteArray = ByteArray(0), testScalar: ByteArray? = null): CPaceStart {
        val scalar = testScalar?.copyOf() ?: sampleScalar(sodium)
        try {
            val g = generator(sodium, prs, ci, sid)
            val ya = scalarMultVfy(sodium, scalar, g).also { wipe(g) }
            return CPaceStart(ya, CPaceSecret(scalar, sid.copyOf(), ya, ada.copyOf()))
        } catch (e: Throwable) {
            wipe(scalar)
            throw e
        }
    }

    /** Initiator, step 2: the 64-byte ISK from the responder's Yb. */
    fun finish(sodium: Sodium, secret: CPaceSecret, yb: ByteArray, adb: ByteArray = ByteArray(0)): ByteArray =
        secret.finish(sodium, yb, adb)

    /** Responder: answer the initiator's Ya with Yb and get the same ISK. Never pass [testScalar] outside test vectors. */
    fun respond(
        sodium: Sodium, prs: String, ci: ByteArray, sid: ByteArray, ya: ByteArray,
        ada: ByteArray = ByteArray(0), adb: ByteArray = ByteArray(0), testScalar: ByteArray? = null,
    ): CPaceResponse {
        val scalar = testScalar?.copyOf() ?: sampleScalar(sodium)
        try {
            val g = generator(sodium, prs, ci, sid)
            val yb = scalarMultVfy(sodium, scalar, g).also { wipe(g) }
            return CPaceResponse(yb, isk(sodium, sid, scalarMultVfy(sodium, scalar, ya), ya, ada, yb, adb))
        } finally {
            wipe(scalar)
        }
    }
}
