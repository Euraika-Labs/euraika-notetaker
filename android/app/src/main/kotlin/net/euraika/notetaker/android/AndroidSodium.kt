package net.euraika.notetaker.android

import com.goterl.lazysodium.LazySodiumAndroid
import com.goterl.lazysodium.SodiumAndroid
import net.euraika.notetaker.kit.crypto.Sodium

/** lazysodium-android behind EuraikaNotetakerKit's Sodium. */
object AndroidSodium : Sodium {
    private val ls = LazySodiumAndroid(SodiumAndroid())
    private val n = ls.sodium

    private fun cat(parts: Array<out ByteArray>) = parts.fold(ByteArray(0)) { a, b -> a + b }

    override fun random(n: Int): ByteArray = ls.randomBytesBuf(n)

    override fun sha512(vararg parts: ByteArray): ByteArray {
        val all = cat(parts); val out = ByteArray(64)
        check(n.crypto_hash_sha512(out, all, all.size.toLong()) == 0)
        return out
    }

    override fun blake2b(vararg parts: ByteArray): ByteArray {
        val all = cat(parts); val out = ByteArray(64)
        check(n.crypto_generichash(out, 64, all, all.size.toLong(), null, 0) == 0)
        return out
    }

    override fun x25519Base(priv: ByteArray): ByteArray {
        val out = ByteArray(32)
        check(n.crypto_scalarmult_base(out, priv) == 0)
        return out
    }

    override fun x25519(priv: ByteArray, pub: ByteArray): ByteArray? {
        val out = ByteArray(32)
        return if (n.crypto_scalarmult(out, priv, pub) == 0) out else null
    }

    override fun chachaEncrypt(pt: ByteArray, ad: ByteArray, nonce: ByteArray, key: ByteArray): ByteArray {
        val out = ByteArray(pt.size + 16)
        check(n.crypto_aead_chacha20poly1305_ietf_encrypt(out, null, pt, pt.size.toLong(), ad, ad.size.toLong(), null, nonce, key) == 0)
        return out
    }

    override fun chachaDecrypt(ct: ByteArray, ad: ByteArray, nonce: ByteArray, key: ByteArray): ByteArray? {
        if (ct.size < 16) return null
        val out = ByteArray(ct.size - 16)
        return if (n.crypto_aead_chacha20poly1305_ietf_decrypt(out, null, null, ct, ct.size.toLong(), ad, ad.size.toLong(), nonce, key) == 0) out else null
    }

    override fun xchachaEncrypt(pt: ByteArray, ad: ByteArray, nonce: ByteArray, key: ByteArray): ByteArray {
        val out = ByteArray(pt.size + 16)
        check(n.crypto_aead_xchacha20poly1305_ietf_encrypt(out, null, pt, pt.size.toLong(), ad, ad.size.toLong(), null, nonce, key) == 0)
        return out
    }

    override fun xchachaDecrypt(ct: ByteArray, ad: ByteArray, nonce: ByteArray, key: ByteArray): ByteArray? {
        if (ct.size < 16) return null
        val out = ByteArray(ct.size - 16)
        return if (n.crypto_aead_xchacha20poly1305_ietf_decrypt(out, null, null, ct, ct.size.toLong(), ad, ad.size.toLong(), nonce, key) == 0) out else null
    }

    override fun ristrettoFromHash(hash: ByteArray): ByteArray? {
        val out = ByteArray(32)
        return if (n.crypto_core_ristretto255_from_hash(out, hash) == 0) out else null
    }

    override fun ristrettoScalarMult(scalar: ByteArray, point: ByteArray): ByteArray? {
        val out = ByteArray(32)
        return if (n.crypto_scalarmult_ristretto255(out, scalar, point) == 0) out else null
    }
}
