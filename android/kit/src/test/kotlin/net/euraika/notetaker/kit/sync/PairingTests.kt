package net.euraika.notetaker.kit.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.euraika.notetaker.kit.JvmSodium
import net.euraika.notetaker.kit.crypto.KeyPair
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

private val na = JvmSodium

/** The phone's pairing and then a session, against the wire-level fake desktop (InteropTests.swift's protocol parts). */
class PairingTests {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val desktop = FakeDesktop()
    private val phone = KeyPair.generate(na)

    @AfterTest fun stop() = scope.cancel()

    private fun test(f: suspend () -> Unit) = runBlocking { withTimeout(20.seconds) { f() } }

    private suspend fun pair(code: String = "482913", phoneModel: String? = null) =
        pairExchange(na, desktop.connect(scope), code, "Made-up Phone", phone.publicKey, "phone-1", phoneModel)

    @Test fun pairsThenOpensASessionWithTheKeyItLearned() = test {
        val paired = pair(phoneModel = "android:Made-up Model")
        assertEquals(PairedDesktop("desk-1", "Test Mac", desktop.key.publicKey), paired)
        // what the desktop opened from pairDone
        val box = desktop.phone!!
        assertEquals("Made-up Phone", box["name"].stringOrNull())
        assertEquals("phone-1", box["id"].stringOrNull())
        assertEquals("android:Made-up Model", box["phoneModel"].stringOrNull())
        assertContentEquals(phone.publicKey, desktop.phoneKey)

        val s = NoiseSession.open(na, desktop.connect(scope), phone, paired.key, "1.0")
        assertEquals("desk-1", s.hello.desktopId)
        assertEquals(JsonObjectEmpty, s.request("ping", JsonObjectEmpty, 5.seconds))
        s.close()
    }

    @Test fun pairDoneLeavesOutAMissingPhoneModel() = test {
        pair()
        assertNull(desktop.phone!!["phoneModel"])
    }

    @Test fun aWrongCodeIsWrongCodeAndTheDesktopCountsIt() = test {
        assertEquals(PairingError.WrongCode, assertFailsWith<PairingError> { pair(code = "482914") })
        assertEquals(listOf("code"), desktop.pairFails.toList())
        assertNull(desktop.phoneKey)
    }

    @Test fun pairingClosedIsExpired() = test {
        desktop.code = null
        assertEquals(PairingError.Expired, assertFailsWith<PairingError> { pair() })
    }

    @Test fun eachPairFailReasonMeansWhatItSays() = test {
        val cases = mapOf<String, Throwable>(
            "code" to PairingError.WrongCode,
            "tooMany" to PairingError.TooMany,
            "expired" to PairingError.Expired,
            "something new" to PairingError.Expired,
            "busy" to SyncError.Remote("busy"),
        )
        for ((reason, expected) in cases) {
            desktop.refusePairing = reason
            assertEquals(expected, assertFailsWith<Exception> { pair() }, reason)
        }
    }

    @Test fun anythingElseIsUnreachable() = test {
        for (answer in listOf("not json", """{"type":"pairOk"}""", """{"type":"pairStart","desktopSession":"AAAA","ya":"AAAA"}""")) {
            val (p, d) = memoryPair()
            scope.launch { d.receive(); d.send(answer.encodeToByteArray()) }
            assertEquals(PairingError.Unreachable, assertFailsWith<PairingError> {
                pairExchange(na, p, "1", "Made-up Phone", phone.publicKey, "phone-1")
            }, answer)
        }
    }
}

private val JsonObjectEmpty = kotlinx.serialization.json.JsonObject(emptyMap())
