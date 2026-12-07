package net.euraika.notetaker.kit.crypto

/**
 * An X25519 key pair (the Noise static keys). The private key is a plain array because the app stores it;
 * per-session ephemerals use [Ephemeral], which is wiped. Mirrors KeyPair.swift.
 */
class KeyPair private constructor(val publicKey: ByteArray, val privateKey: ByteArray) {
    companion object {
        /** Throws [CryptoError.BadKey] unless the private key is 32 bytes. The array is copied. */
        fun fromPrivate(sodium: Sodium, privateKey: ByteArray): KeyPair {
            if (privateKey.size != 32) fail(CryptoError.BadKey)
            return KeyPair(X25519.publicKey(sodium, privateKey), privateKey.copyOf())
        }

        // a random 32-byte private key always has a public key (clamping happens inside)
        fun generate(sodium: Sodium): KeyPair {
            val priv = sodium.random(32)
            return KeyPair(X25519.publicKey(sodium, priv), priv)
        }
    }
}

/** A Noise ephemeral key whose private half is wiped once the handshake no longer needs it. Takes ownership of [privateKey]. */
internal class Ephemeral(sodium: Sodium, val privateKey: ByteArray) {
    val publicKey: ByteArray = X25519.publicKey(sodium, privateKey)

    companion object {
        fun generate(sodium: Sodium) = Ephemeral(sodium, sodium.random(32))
    }
}

internal object X25519 {
    fun publicKey(sodium: Sodium, priv: ByteArray): ByteArray {
        if (priv.size != 32) fail(CryptoError.BadKey)
        return sodium.x25519Base(priv)
    }

    /** Throws [CryptoError.BadPoint] on a low-order public key, whose result would be all zeros. */
    fun dh(sodium: Sodium, priv: ByteArray, pub: ByteArray): ByteArray {
        if (pub.size != 32 || priv.size != 32) fail(CryptoError.BadPoint)
        return sodium.x25519(priv, pub) ?: fail(CryptoError.BadPoint)
    }
}
