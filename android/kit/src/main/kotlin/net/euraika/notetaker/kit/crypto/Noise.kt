package net.euraika.notetaker.kit.crypto

// Noise_KK_25519_ChaChaPoly_BLAKE2b (Noise spec rev 34). Both static keys are known from pairing:
//   -> s  <- s  ...  -> e, es, ss  <- e, ee, se
// Mirrors app/src/main/companion/noise.ts and Noise.swift. Keys, DH outputs and HKDF outputs are wiped once used.

internal const val NOISE_MAX_MESSAGE = 65535

/**
 * One direction of an encrypted channel; always keyed. Methods are synchronized, so [wipeKey] from another thread
 * can't race an encrypt; still, use each from one logical place at a time (nonces must stay in order).
 */
class CipherState internal constructor(private val sodium: Sodium, key: ByteArray, nonce: ULong, own: Boolean) {
    private var key: ByteArray? = null
    internal var n: ULong = nonce
        private set

    /** A transport cipher; the key must be 32 bytes. It's copied. */
    constructor(sodium: Sodium, key: ByteArray) : this(sodium, key, 0uL, own = false)

    init {
        if (key.size != 32) fail(CryptoError.BadKey)
        this.key = if (own) key else key.copyOf()
    }

    internal companion object {
        val MAX_NONCE: ULong = ULong.MAX_VALUE

        // 4 zero bytes then the 64-bit counter, little-endian
        fun nonce(n: ULong): ByteArray {
            val out = ByteArray(12)
            var v = n
            for (i in 4 until 12) { out[i] = (v and 0xffu).toByte(); v = v shr 8 }
            return out
        }
    }

    // 2^64-1 is reserved for rekey, so both directions stop one short of it
    @Synchronized
    internal fun encryptWithAd(ad: ByteArray, pt: ByteArray): ByteArray {
        val k = key ?: fail(CryptoError.BadKey)
        if (n >= MAX_NONCE) fail(CryptoError.NonceExhausted)
        if (pt.size + 16 > NOISE_MAX_MESSAGE) fail(CryptoError.BadLength)
        val ct = sodium.chachaEncrypt(pt, ad, nonce(n), k)
        n++
        return ct
    }

    /** Throws on a changed, replayed or out-of-order message; the counter only moves on success. */
    @Synchronized
    internal fun decryptWithAd(ad: ByteArray, ct: ByteArray): ByteArray {
        val k = key ?: fail(CryptoError.BadKey)
        if (n >= MAX_NONCE) fail(CryptoError.NonceExhausted)
        if (ct.size > NOISE_MAX_MESSAGE) fail(CryptoError.BadLength)
        if (ct.size < 16) fail(CryptoError.Decrypt)
        val pt = sodium.chachaDecrypt(ct, ad, nonce(n), k) ?: fail(CryptoError.Decrypt)
        n++
        return pt
    }

    fun encrypt(pt: ByteArray): ByteArray = encryptWithAd(ByteArray(0), pt)
    fun decrypt(ct: ByteArray): ByteArray = decryptWithAd(ByteArray(0), ct)

    /** REKEY(k) = ENCRYPT(k, 2^64-1, empty, zeros)[0..<32]; the old key is wiped. */
    @Synchronized
    fun rekey() {
        val k = key ?: fail(CryptoError.BadKey)
        val out = sodium.chachaEncrypt(ByteArray(32), ByteArray(0), nonce(MAX_NONCE), k)
        wipe(k)
        key = out.copyOf(32)
        wipe(out)
    }

    /** Wipes the key; the cipher is unusable afterwards. */
    @Synchronized
    fun wipeKey() {
        wipe(key)
        key = null
    }

    @Synchronized
    internal fun keyCopy(): ByteArray? = key?.copyOf()
}

internal class SymmetricState(private val sodium: Sodium) {
    companion object { const val PROTOCOL = "Noise_KK_25519_ChaChaPoly_BLAKE2b" }

    // shorter than HASHLEN, so zero-padded rather than hashed
    var h: ByteArray = PROTOCOL.encodeToByteArray().copyOf(64)
        private set
    var ck: ByteArray = h.copyOf()
        private set

    // null until the first DH: handshake payloads before that go in the clear, as Noise says
    private var cipher: CipherState? = null

    fun mixHash(data: ByteArray) { h = sodium.blake2b(h, data) }

    /** Wipes ikm (always a DH output here) and the old chaining key and cipher key once mixed in. */
    fun mixKey(ikm: ByteArray) {
        val (newCk, k) = NoiseHKDF.hkdf(sodium, ck, ikm)
        wipe(ikm)
        wipe(ck)
        ck = newCk
        cipher?.wipeKey()
        cipher = CipherState(sodium, k.copyOf(32), 0uL, own = true)
        wipe(k)
    }

    fun encryptAndHash(pt: ByteArray): ByteArray {
        val ct = cipher?.encryptWithAd(h, pt) ?: pt
        mixHash(ct)
        return ct
    }

    fun decryptAndHash(ct: ByteArray): ByteArray {
        val pt = cipher?.decryptWithAd(h, ct) ?: ct
        mixHash(ct)
        return pt
    }

    /** One shot: the two transport ciphers; the chaining key and handshake cipher are wiped. */
    fun split(): Pair<CipherState, CipherState> {
        val (a, b) = NoiseHKDF.hkdf(sodium, ck, null)
        wipe(ck)
        cipher?.wipeKey()
        cipher = null
        val out = CipherState(sodium, a.copyOf(32), 0uL, own = true) to CipherState(sodium, b.copyOf(32), 0uL, own = true)
        wipe(a); wipe(b)
        return out
    }
}

/** The transport ciphers for one side: [send] to the peer, [recv] from the peer. */
data class NoiseCiphers(val send: CipherState, val recv: CipherState)

/**
 * One Noise KK handshake. Not thread-safe: use from one place at a time.
 * [rs] is the other side's static public key, known from pairing.
 * [testEphemeral] is for test vectors only: reusing one in a real session breaks forward secrecy.
 */
class NoiseKK(
    private val sodium: Sodium,
    private val initiator: Boolean,
    private val s: KeyPair,
    rs: ByteArray,
    prologue: ByteArray,
    testEphemeral: KeyPair? = null,
) {
    internal val symmetric = SymmetricState(sodium)
    private val rs: ByteArray
    internal var ephemeral: Ephemeral? = null
        private set
    private var re: ByteArray? = null
    private var step = 0
    private var failed = false
    private var didSplit = false

    init {
        if (rs.size != 32) fail(CryptoError.BadKey)
        this.rs = rs.copyOf()
        ephemeral = testEphemeral?.let { Ephemeral(sodium, it.privateKey.copyOf()) }
        symmetric.mixHash(prologue)
        symmetric.mixHash(if (initiator) s.publicKey else this.rs)
        symmetric.mixHash(if (initiator) this.rs else s.publicKey)
    }

    val isDone: Boolean get() = step == 2

    /** Same on both ends once done; usable as a channel binding. */
    fun handshakeHash(): ByteArray {
        if (!isDone) fail(CryptoError.NotDone)
        return symmetric.h.copyOf()
    }

    private val myTurn: Boolean get() = (step == 0) == initiator

    private fun check(writing: Boolean) {
        if (failed) fail(CryptoError.HandshakeFailed)
        if (isDone) fail(CryptoError.HandshakeDone)
        if (myTurn != writing) fail(CryptoError.NotYourTurn)
    }

    // es/ss for message 1, ee/se for message 2, from whichever side is running; mixKey wipes each DH output
    private fun mixDh() {
        val sp = s.privateKey
        // the responder has no ephemeral yet while reading message 1, so look it up only where used
        fun e() = ephemeral!!.privateKey
        if (step == 0) {
            symmetric.mixKey(if (initiator) X25519.dh(sodium, e(), rs) else X25519.dh(sodium, sp, re!!))
            symmetric.mixKey(X25519.dh(sodium, sp, rs))
        } else {
            symmetric.mixKey(X25519.dh(sodium, e(), re!!))
            symmetric.mixKey(if (initiator) X25519.dh(sodium, sp, re!!) else X25519.dh(sodium, e(), rs))
        }
    }

    // the ephemeral private key is only needed until both DH steps that use it are done
    private fun advance() {
        step++
        if (isDone) {
            wipe(ephemeral?.privateKey)
            ephemeral = null
        }
    }

    /** Any failure ends the handshake: it can't continue in a half-mixed state. */
    private inline fun <T> guarded(f: () -> T): T =
        try {
            f()
        } catch (e: Throwable) {
            failed = true
            wipe(ephemeral?.privateKey)
            throw e
        }

    /** Throws on a bad remote key (the handshake is dead after that) or an oversized payload. */
    fun writeMessage(payload: ByteArray): ByteArray {
        check(writing = true)
        if (32 + payload.size + 16 > NOISE_MAX_MESSAGE) fail(CryptoError.BadLength)
        return guarded {
            val e = ephemeral ?: Ephemeral.generate(sodium).also { ephemeral = it }
            val pub = e.publicKey
            symmetric.mixHash(pub)
            mixDh()
            val msg = pub + symmetric.encryptAndHash(payload)
            advance()
            msg
        }
    }

    /** Throws when the message wasn't made by the expected peer. */
    fun readMessage(msg: ByteArray): ByteArray {
        check(writing = false)
        return guarded {
            if (msg.size < 32 + 16 || msg.size > NOISE_MAX_MESSAGE) fail(CryptoError.BadLength)
            val r = msg.copyOfRange(0, 32)
            re = r
            symmetric.mixHash(r)
            mixDh()
            val payload = symmetric.decryptAndHash(msg.copyOfRange(32, msg.size))
            advance()
            payload
        }
    }

    /** The transport ciphers for this side. Only once: a second pair would reuse nonces. */
    fun split(): NoiseCiphers {
        if (!isDone) fail(CryptoError.NotDone)
        if (didSplit) fail(CryptoError.AlreadySplit)
        didSplit = true
        val (c1, c2) = symmetric.split()
        return if (initiator) NoiseCiphers(c1, c2) else NoiseCiphers(c2, c1)
    }
}
