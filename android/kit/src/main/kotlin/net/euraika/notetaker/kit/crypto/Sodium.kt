package net.euraika.notetaker.kit.crypto

/**
 * The libsodium calls EuraikaNotetakerKit needs, so the protocol code is plain Kotlin. The app passes a lazysodium-android
 * backed one, tests a lazysodium-java one. Every call returns fresh arrays; callers wipe secrets with [wipe].
 * Methods return null (or false) where libsodium returns non-zero.
 */
interface Sodium {
    fun random(n: Int): ByteArray

    /** SHA-512 of the parts, in order. */
    fun sha512(vararg parts: ByteArray): ByteArray

    /** Unkeyed BLAKE2b-512 of the parts, in order. */
    fun blake2b(vararg parts: ByteArray): ByteArray

    /** crypto_scalarmult_base: the X25519 public key. */
    fun x25519Base(priv: ByteArray): ByteArray

    /** crypto_scalarmult: null for a low-order point (all-zero result). */
    fun x25519(priv: ByteArray, pub: ByteArray): ByteArray?

    /** ChaCha20-Poly1305 IETF (12-byte nonce): ciphertext || 16-byte tag. */
    fun chachaEncrypt(pt: ByteArray, ad: ByteArray, nonce: ByteArray, key: ByteArray): ByteArray

    /** null when the tag doesn't verify. */
    fun chachaDecrypt(ct: ByteArray, ad: ByteArray, nonce: ByteArray, key: ByteArray): ByteArray?

    /** XChaCha20-Poly1305 IETF (24-byte nonce). */
    fun xchachaEncrypt(pt: ByteArray, ad: ByteArray, nonce: ByteArray, key: ByteArray): ByteArray

    fun xchachaDecrypt(ct: ByteArray, ad: ByteArray, nonce: ByteArray, key: ByteArray): ByteArray?

    /** crypto_core_ristretto255_from_hash on a 64-byte hash; null on failure. */
    fun ristrettoFromHash(hash: ByteArray): ByteArray?

    /** crypto_scalarmult_ristretto255; null on an invalid point or an identity result. */
    fun ristrettoScalarMult(scalar: ByteArray, point: ByteArray): ByteArray?
}

/** Zeroes an array this code made and owns. */
fun wipe(b: ByteArray?) { b?.fill(0) }
