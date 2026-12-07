package net.euraika.notetaker.kit.crypto

/**
 * XChaCha20-Poly1305 for the pairing exchange: a box is the 24-byte random nonce followed by the ciphertext.
 * Mirrors app/src/main/companion/box.ts and Box.swift.
 */
object Box {
    private const val NONCE_LEN = 24

    fun seal(sodium: Sodium, key: ByteArray, plaintext: ByteArray, ad: ByteArray): ByteArray {
        if (key.size != 32) fail(CryptoError.BadKey)
        val nonce = sodium.random(NONCE_LEN)
        return nonce + sodium.xchachaEncrypt(plaintext, ad, nonce, key)
    }

    /** Throws when the box was changed, or sealed under another key or associated data. */
    fun open(sodium: Sodium, key: ByteArray, box: ByteArray, ad: ByteArray): ByteArray {
        if (key.size != 32) fail(CryptoError.BadKey)
        if (box.size < NONCE_LEN + 16) fail(CryptoError.BadLength)
        return sodium.xchachaDecrypt(box.copyOfRange(NONCE_LEN, box.size), ad, box.copyOfRange(0, NONCE_LEN), key)
            ?: fail(CryptoError.Decrypt)
    }
}
