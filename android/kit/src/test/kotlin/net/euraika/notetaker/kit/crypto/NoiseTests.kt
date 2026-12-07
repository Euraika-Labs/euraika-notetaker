package net.euraika.notetaker.kit.crypto

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.euraika.notetaker.kit.JvmSodium
import net.euraika.notetaker.kit.fixture
import net.euraika.notetaker.kit.hex
import net.euraika.notetaker.kit.randomBytes
import net.euraika.notetaker.kit.unhex
import net.euraika.notetaker.kit.utf8
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

private val na = JvmSodium
private val vectors = fixture("noise-kk-vectors.json").jsonObject["vectors"]!!.jsonArray.map { it.jsonObject }
private val lowOrder = fixture("noise-low-order-points.json").jsonObject["points"]!!.jsonArray.map { it.jsonPrimitive.content }
private val prologue = utf8("euraika-notetaker-v1")

private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content

private class Pair4(val a: KeyPair, val b: KeyPair, val i: NoiseKK, val r: NoiseKK)

private fun pair(): Pair4 {
    val a = KeyPair.generate(na)
    val b = KeyPair.generate(na)
    return Pair4(a, b, NoiseKK(na, true, a, b.publicKey, prologue), NoiseKK(na, false, b, a.publicKey, prologue))
}

private fun handshake(i: NoiseKK, r: NoiseKK) {
    r.readMessage(i.writeMessage(ByteArray(0)))
    i.readMessage(r.writeMessage(ByteArray(0)))
}

private fun expectCrypto(kind: CryptoError? = null, f: () -> Unit) {
    val e = assertFailsWith<CryptoException> { f() }
    if (kind != null) assertEquals(kind, e.error)
}

class NoiseTests {
    @Test fun theFixturesAreThere() {
        assertEquals(2, vectors.size)
        assertEquals(7, lowOrder.size)
    }

    @Test fun reproducesThePublishedVectors() {
        for (v in vectors) {
            val src = v.s("source")
            val i = NoiseKK(na, true, KeyPair.fromPrivate(na, v.s("init_static")!!.unhex()), v.s("init_remote_static")!!.unhex(),
                v.s("init_prologue")!!.unhex(), KeyPair.fromPrivate(na, v.s("init_ephemeral")!!.unhex()))
            val r = NoiseKK(na, false, KeyPair.fromPrivate(na, v.s("resp_static")!!.unhex()), v.s("resp_remote_static")!!.unhex(),
                v.s("resp_prologue")!!.unhex(), KeyPair.fromPrivate(na, v.s("resp_ephemeral")!!.unhex()))
            val messages = v["messages"]!!.jsonArray.map { it.jsonObject.s("payload")!!.unhex() to it.jsonObject.s("ciphertext")!! }
            val c0 = i.writeMessage(messages[0].first)
            assertEquals(messages[0].second, c0.hex, "$src message 0")
            assertContentEquals(messages[0].first, r.readMessage(c0))
            val c1 = r.writeMessage(messages[1].first)
            assertEquals(messages[1].second, c1.hex, "$src message 1")
            assertContentEquals(messages[1].first, i.readMessage(c1))
            assertTrue(i.isDone && r.isDone)
            v.s("handshake_hash")?.let { assertEquals(it, i.handshakeHash().hex, "$src handshake hash") }
            assertContentEquals(i.handshakeHash(), r.handshakeHash())

            val si = i.split()
            val sr = r.split()
            for ((n, m) in messages.drop(2).withIndex()) {
                val (send, recv) = if (n % 2 == 0) si.send to sr.recv else sr.send to si.recv
                val ct = send.encrypt(m.first)
                assertEquals(m.second, ct.hex, "$src transport message $n")
                assertContentEquals(m.first, recv.decrypt(ct))
            }
            assertTrue(messages.size > 2)
        }
    }

    @Test fun aFreshHandshakeCarriesPayloadsBothWays() {
        val p = pair()
        assertContentEquals(utf8("hi"), p.r.readMessage(p.i.writeMessage(utf8("hi"))))
        assertFalse(p.i.isDone)
        assertContentEquals(utf8("hey"), p.i.readMessage(p.r.writeMessage(utf8("hey"))))
        val si = p.i.split()
        val sr = p.r.split()
        assertContentEquals(utf8("one"), sr.recv.decrypt(si.send.encrypt(utf8("one"))))
        assertContentEquals(utf8("two"), si.recv.decrypt(sr.send.encrypt(utf8("two"))))
    }

    @Test fun throwsOnATamperedOrReplayedTransportMessage() {
        val p = pair()
        handshake(p.i, p.r)
        val si = p.i.split()
        val sr = p.r.split()
        val ct = si.send.encrypt(utf8("secret"))
        val bad = ct.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        expectCrypto(CryptoError.Decrypt) { sr.recv.decrypt(bad) }
        // the failed message must not use up a nonce
        assertContentEquals(utf8("secret"), sr.recv.decrypt(ct))
        expectCrypto { sr.recv.decrypt(ct) }
    }

    @Test fun aResponderExpectingAnotherStaticKeyRejectsMessageOne() {
        val p = pair()
        val r = NoiseKK(na, false, KeyPair.generate(na), KeyPair.generate(na).publicKey, prologue)
        val m = p.i.writeMessage(ByteArray(0))
        expectCrypto { r.readMessage(m) }
        // dead after a failure
        expectCrypto(CryptoError.HandshakeFailed) { r.writeMessage(ByteArray(0)) }
    }

    @Test fun aDifferentPrologueFails() {
        val a = KeyPair.generate(na)
        val b = KeyPair.generate(na)
        val i = NoiseKK(na, true, a, b.publicKey, prologue)
        val r = NoiseKK(na, false, b, a.publicKey, utf8("euraika-notetaker-v2"))
        expectCrypto { r.readMessage(i.writeMessage(ByteArray(0))) }
    }

    @Test fun rejectsASmallOrderEphemeralInMessageOne() {
        for (point in lowOrder) {
            val p = pair()
            val m = p.i.writeMessage(ByteArray(0))
            point.unhex().copyInto(m, 0)
            expectCrypto(CryptoError.BadPoint) { p.r.readMessage(m) }
            expectCrypto(CryptoError.HandshakeFailed) { p.r.writeMessage(ByteArray(0)) }
        }
    }

    @Test fun refusesASmallOrderRemoteStaticKey() {
        for (point in lowOrder) {
            // a low-order rs makes the first DH fail, so the initiator can't even write message 1
            val i = NoiseKK(na, true, KeyPair.generate(na), point.unhex(), prologue)
            expectCrypto(CryptoError.BadPoint) { i.writeMessage(ByteArray(0)) }
            expectCrypto(CryptoError.HandshakeFailed) { i.writeMessage(ByteArray(0)) }
        }
    }

    @Test fun refusesOutOfTurnCallsAndEarlyOrRepeatedSplit() {
        val p = pair()
        expectCrypto(CryptoError.NotYourTurn) { p.r.writeMessage(ByteArray(0)) }
        expectCrypto(CryptoError.NotDone) { p.i.split() }
        expectCrypto(CryptoError.NotDone) { p.i.handshakeHash() }
        p.r.readMessage(p.i.writeMessage(ByteArray(0)))
        expectCrypto(CryptoError.NotYourTurn) { p.i.writeMessage(ByteArray(0)) }
        p.i.readMessage(p.r.writeMessage(ByteArray(0)))
        expectCrypto(CryptoError.HandshakeDone) { p.i.writeMessage(ByteArray(0)) }
        p.i.split()
        expectCrypto(CryptoError.AlreadySplit) { p.i.split() }
    }

    @Test fun enforcesTheMessageSizeLimit() {
        val p = pair()
        expectCrypto(CryptoError.BadLength) { p.i.writeMessage(ByteArray(65535 - 48 + 1)) }
        val m = p.i.writeMessage(ByteArray(65535 - 48))
        assertEquals(65535, m.size)
        p.r.readMessage(m)
        p.i.readMessage(p.r.writeMessage(ByteArray(0)))
        val si = p.i.split()
        val sr = p.r.split()
        expectCrypto(CryptoError.BadLength) { si.send.encrypt(ByteArray(65535 - 16 + 1)) }
        assertEquals(65000, sr.recv.decrypt(si.send.encrypt(ByteArray(65000))).size)
        expectCrypto(CryptoError.BadLength) { sr.recv.decrypt(ByteArray(65536)) }
    }

    @Test fun transportCiphersNeedA32ByteKey() {
        expectCrypto(CryptoError.BadKey) { CipherState(na, ByteArray(31)) }
    }

    @Test fun rekeyChangesTheKeyTheSameWayOnBothEnds() {
        val k = randomBytes(32)
        val a = CipherState(na, k)
        val b = CipherState(na, k)
        a.rekey(); b.rekey()
        assertContentEquals(utf8("after"), b.decrypt(a.encrypt(utf8("after"))))
        val c = CipherState(na, k)
        val d = CipherState(na, k)
        d.rekey()
        expectCrypto(CryptoError.Decrypt) { c.decrypt(d.encrypt(utf8("x"))) }
    }

    @Test fun rekeyIsEncryptOfZerosUnderTheMaxNonce() {
        val k = randomBytes(32)
        val c = CipherState(na, k)
        c.rekey()
        val expected = na.chachaEncrypt(ByteArray(32), ByteArray(0), CipherState.nonce(ULong.MAX_VALUE), k).copyOf(32)
        assertContentEquals(expected, c.keyCopy())
        assertEquals("00000000ffffffffffffffff", CipherState.nonce(ULong.MAX_VALUE).hex)
        assertEquals("000000000100000000000000", CipherState.nonce(1uL).hex)
    }

    @Test fun aWipedCipherRefusesToWork() {
        val c = CipherState(na, randomBytes(32))
        c.wipeKey()
        expectCrypto(CryptoError.BadKey) { c.encrypt(utf8("x")) }
        expectCrypto(CryptoError.BadKey) { c.rekey() }
    }

    @Test fun theEphemeralIsWipedOnceTheHandshakeIsDone() {
        val p = pair()
        p.r.readMessage(p.i.writeMessage(ByteArray(0)))
        val e = assertNotNull(p.i.ephemeral).privateKey
        p.i.readMessage(p.r.writeMessage(ByteArray(0)))
        assertTrue(e.all { it == 0.toByte() })
        assertEquals(null, p.i.ephemeral)
    }

    @Test fun generatesX25519KeyPairs() {
        val k = KeyPair.generate(na)
        assertEquals(32, k.publicKey.size)
        assertContentEquals(k.publicKey, KeyPair.fromPrivate(na, k.privateKey).publicKey)
        expectCrypto(CryptoError.BadKey) { KeyPair.fromPrivate(na, ByteArray(31)) }
    }
}
