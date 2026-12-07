package net.euraika.notetaker.kit.crypto

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The keys for the pairing boxes: HKDF-SHA-512 (RFC 5869), empty salt, 32 bytes each.
 * Mirrors pairKeys() in app/src/main/companion/cpace.ts and HKDF.swift.
 */
class PairKeys(isk: ByteArray) {
    val toPhone: ByteArray
    val toDesktop: ByteArray
    val confirm: ByteArray

    init {
        // extract: an empty salt is HashLen zero bytes (RFC 5869 §2.2); HMAC pads a short key with zeros anyway,
        // and javax refuses an empty key
        val prk = hmacSha512(ByteArray(64), isk)
        try {
            toPhone = expand32(prk, "euraika-notetaker pair to-phone")
            toDesktop = expand32(prk, "euraika-notetaker pair to-desktop")
            confirm = expand32(prk, "euraika-notetaker pair confirm")
        } finally {
            wipe(prk)
        }
    }

    /** Zeroes all three keys. */
    fun wipe() { wipe(toPhone); wipe(toDesktop); wipe(confirm) }

    private companion object {
        fun hmacSha512(key: ByteArray, data: ByteArray): ByteArray {
            val mac = Mac.getInstance("HmacSHA512")
            mac.init(SecretKeySpec(key, "HmacSHA512"))
            return mac.doFinal(data)
        }

        // 32 bytes is under one SHA-512 block of output, so T(1) is all of it
        fun expand32(prk: ByteArray, label: String): ByteArray {
            val t1 = hmacSha512(prk, label.encodeToByteArray() + byteArrayOf(1))
            return t1.copyOf(32).also { wipe(t1) }
        }
    }
}

/** Noise's HMAC and HKDF over BLAKE2b (spec §4.3): HMAC built from the plain hash, not BLAKE2b's keyed mode. */
internal object NoiseHKDF {
    private const val BLOCK_LEN = 128

    fun hmac(sodium: Sodium, key: ByteArray, vararg data: ByteArray): ByteArray {
        val k = ByteArray(BLOCK_LEN)
        val short = if (key.size > BLOCK_LEN) sodium.blake2b(key) else key
        short.copyInto(k)
        if (short !== key) wipe(short)
        val inner = ByteArray(BLOCK_LEN) { (k[it].toInt() xor 0x36).toByte() }
        val outer = ByteArray(BLOCK_LEN) { (k[it].toInt() xor 0x5c).toByte() }
        val ih = sodium.blake2b(inner, *data)
        val out = sodium.blake2b(outer, ih)
        wipe(k); wipe(inner); wipe(outer); wipe(ih)
        return out
    }

    /** The two 64-byte outputs; [ikm] null means empty (Split). */
    fun hkdf(sodium: Sodium, ck: ByteArray, ikm: ByteArray?): Pair<ByteArray, ByteArray> {
        val temp = if (ikm != null) hmac(sodium, ck, ikm) else hmac(sodium, ck)
        val one = hmac(sodium, temp, byteArrayOf(1))
        val two = hmac(sodium, temp, one, byteArrayOf(2))
        wipe(temp)
        return one to two
    }
}
