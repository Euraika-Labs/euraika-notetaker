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
import kotlin.test.assertTrue

private val na = JvmSodium
private val fixtures = fixture("cpace-ristretto255-vectors.json").jsonObject
private val vectors = fixtures["vectors"]!!.jsonArray.map { it.jsonObject }
private fun JsonObject.h(k: String) = this[k]!!.jsonPrimitive.content
private fun JsonObject.b(k: String) = h(k).unhex()

class CPaceTests {
    @Test fun lvCatMatchesTheDraft() {
        assertEquals("043132333401350003363738", CPace.lvCat(utf8("1234"), utf8("5"), ByteArray(0), utf8("678")).hex)
        assertEquals("8001", CPace.lvCat(ByteArray(128)).hex.take(4))
        assertEquals("ff7f", CPace.lengthPrefix(16383).hex)
        assertEquals("808001", CPace.lengthPrefix(16384).hex)
    }

    @Test fun generatorMatchesTheDraft() {
        assertEquals(1, vectors.size)
        for (v in vectors) {
            val prs = v.b("PRS").decodeToString()
            assertEquals(v.h("generatorString"), CPace.generatorString(prs, v.b("CI"), v.b("sid")).hex)
            assertEquals(v.h("generatorHash"), na.sha512(CPace.generatorString(prs, v.b("CI"), v.b("sid"))).hex)
            assertEquals(v.h("g"), CPace.generator(na, prs, v.b("CI"), v.b("sid")).hex)
        }
    }

    @Test fun sharesAndInitiatorResponderISKMatchTheDraft() {
        for (v in vectors) {
            val prs = v.b("PRS").decodeToString()
            val a = CPace.start(na, prs, v.b("CI"), v.b("sid"), ada = v.b("ADa"), testScalar = v.b("ya"))
            assertEquals(v.h("Ya"), a.ya.hex)
            val b = CPace.respond(na, prs, v.b("CI"), v.b("sid"), a.ya, ada = v.b("ADa"), adb = v.b("ADb"), testScalar = v.b("yb"))
            assertEquals(v.h("Yb"), b.yb.hex)
            assertEquals(v.h("ISK_IR"), b.isk.hex)
            assertEquals(v.h("ISK_IR"), CPace.finish(na, a.secret, b.yb, adb = v.b("ADb")).hex)
            // K, from the responder's side
            assertEquals(v.h("K"), CPace.scalarMultVfy(na, v.b("yb"), v.b("Ya")).hex)
        }
    }

    @Test fun scalarMultMatchesTheDraft() {
        val s = fixtures["scalarMult"]!!.jsonObject
        assertEquals(s.h("result"), CPace.scalarMultVfy(na, s.b("s"), s.b("X")).hex)
    }

    @Test fun randomRunsAgreeAndAWrongCodeDoesNot() {
        val ci = utf8("euraika-notetaker-pair-v1")
        val sid = randomBytes(32)
        val a = CPace.start(na, "123456", ci, sid)
        val b = CPace.respond(na, "123456", ci, sid, a.ya)
        val isk = CPace.finish(na, a.secret, b.yb)
        assertEquals(64, isk.size)
        assertContentEquals(b.isk, isk)

        val a2 = CPace.start(na, "123456", ci, sid)
        val wrong = CPace.respond(na, "123457", ci, sid, a2.ya)
        assertFalse(CPace.finish(na, a2.secret, wrong.yb).contentEquals(wrong.isk))
    }

    @Test fun aDifferentChannelOrSessionIdGivesADifferentKey() {
        val sid = randomBytes(16)
        val a = CPace.start(na, "123456", utf8("euraika-notetaker-pair-v1A"), sid)
        val b = CPace.respond(na, "123456", utf8("euraika-notetaker-pair-v1B"), sid, a.ya)
        assertFalse(CPace.finish(na, a.secret, b.yb).contentEquals(b.isk))
        val c = CPace.start(na, "123456", utf8("ci"), sid)
        val d = CPace.respond(na, "123456", utf8("ci"), randomBytes(16), c.ya)
        assertFalse(CPace.finish(na, c.secret, d.yb).contentEquals(d.isk))
    }

    @Test fun rejectsTheIdentityAndInvalidEncodingsFromEitherSide() {
        val ci = utf8("ci")
        val sid = randomBytes(16)
        val invalid = fixtures["invalidPoints"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(2, invalid.size)
        for (bad in invalid) {
            assertFailsWith<CryptoException> { CPace.respond(na, "123456", ci, sid, bad.unhex()) }
            val a = CPace.start(na, "123456", ci, sid)
            assertFailsWith<CryptoException> { CPace.finish(na, a.secret, bad.unhex()) }
        }
        val a = CPace.start(na, "1", ci, sid)
        assertFailsWith<CryptoException> { CPace.finish(na, a.secret, ByteArray(31)) }
    }

    @Test fun theSecretIsSingleUseAndWiped() {
        val ci = utf8("ci")
        val sid = randomBytes(16)
        val a = CPace.start(na, "1", ci, sid)
        val b = CPace.respond(na, "1", ci, sid, a.ya)
        CPace.finish(na, a.secret, b.yb)
        assertTrue(a.secret.scalar.all { it == 0.toByte() })
        val e = assertFailsWith<CryptoException> { CPace.finish(na, a.secret, b.yb) }
        assertEquals(CryptoError.SecretUsed, e.error)
    }

    @Test fun samplesScalarsBelow2To252() {
        repeat(20) { assertTrue(CPace.start(na, "1", utf8("ci"), randomBytes(16)).secret.scalar[31].toInt() and 0xff < 0x10) }
    }
}

class PairingKeyTests {
    @Test fun threeDifferent32ByteKeysTheSameOnBothSides() {
        val isk = randomBytes(64)
        val k = PairKeys(isk)
        for (key in listOf(k.toPhone, k.toDesktop, k.confirm)) assertEquals(32, key.size)
        assertEquals(3, setOf(k.toPhone.hex, k.toDesktop.hex, k.confirm.hex).size)
        assertContentEquals(k.toPhone, PairKeys(isk).toPhone)
        assertFalse(PairKeys(randomBytes(64)).toPhone.contentEquals(k.toPhone))
    }

    // Computed with node:crypto hkdfSync('sha512', isk, empty salt, label, 32), what the desktop runs (from CPaceTests.swift)
    @Test fun matchesTheDesktopHKDF() {
        val k = PairKeys(ByteArray(64) { it.toByte() })
        assertEquals("4f478d2f3eedb1ddfda76247a4d1fd50e1b74083fc8a417772ddeed5665c92b1", k.toPhone.hex)
        assertEquals("6002daa7d833f785bb62e95d8944b636c4f5366a9c83e6650b7571b449c21444", k.toDesktop.hex)
        assertEquals("2c5438a038dad8ecb2ce2db257b0655899c2042e76b14cc46bdb21b5dbc5f4f7", k.confirm.hex)
    }

    @Test fun sealsAndOpensAndAnyChangeFails() {
        val key = randomBytes(32)
        val ad = utf8("pairConfirm")
        val box = Box.seal(na, key, utf8("hello"), ad)
        assertEquals(24 + 5 + 16, box.size)
        assertContentEquals(utf8("hello"), Box.open(na, key, box, ad))
        val tampered = box.copyOf().also { it[30] = (it[30].toInt() xor 1).toByte() }
        assertFailsWith<CryptoException> { Box.open(na, key, tampered, ad) }
        assertFailsWith<CryptoException> { Box.open(na, randomBytes(32), box, ad) }
        assertFailsWith<CryptoException> { Box.open(na, key, box, utf8("pairDone")) }
        assertFailsWith<CryptoException> { Box.open(na, key, box.copyOf(20), ad) }
        assertFailsWith<CryptoException> { Box.seal(na, ByteArray(31), ByteArray(0), ad) }
        assertFalse(Box.seal(na, key, utf8("hello"), ad).contentEquals(box))
    }
}

class NoiseHKDFTests {
    // a key longer than a block is hashed first, as HMAC says
    @Test fun hmacPadsAndHashesALongKey() {
        val long = randomBytes(200)
        assertContentEquals(NoiseHKDF.hmac(na, na.blake2b(long), utf8("x")), NoiseHKDF.hmac(na, long, utf8("x")))
    }
}
