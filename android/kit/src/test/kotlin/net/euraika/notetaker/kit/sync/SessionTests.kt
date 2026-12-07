package net.euraika.notetaker.kit.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import net.euraika.notetaker.kit.JvmSodium
import net.euraika.notetaker.kit.crypto.CipherState
import net.euraika.notetaker.kit.crypto.KeyPair
import net.euraika.notetaker.kit.randomBytes
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val na = JvmSodium
private val empty = JsonObject(emptyMap())

fun body(vararg pairs: Pair<String, String>) = buildJsonObject { for ((k, v) in pairs) put(k, v) }

/** Polls until [condition] holds, for up to [ms]. */
suspend fun eventually(ms: Long = 3000, condition: () -> Boolean): Boolean {
    val end = System.currentTimeMillis() + ms
    while (System.currentTimeMillis() < end) {
        if (condition()) return true
        kotlinx.coroutines.delay(5)
    }
    return condition()
}

class SessionTests {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val phone = KeyPair.generate(na)
    private val desktop = FakeDesktop().also { it.phoneKey = phone.publicKey }

    @AfterTest fun stop() = scope.cancel()

    private fun test(f: suspend () -> Unit) = runBlocking { withTimeout(20.seconds) { f() } }

    private suspend fun open(rekeyBytes: Long = 1L shl 30, phoneModel: String? = null) =
        NoiseSession.open(na, desktop.connect(scope), phone, desktop.key.publicKey, "1.0", phoneModel = phoneModel, rekeyBytes = rekeyBytes)

    @Test fun bigMessagesGoInChunksBothWaysAndBothSidesRekey() = test {
        desktop.rekeyBytes = 100_000
        val big = "made-up words ".repeat(12_000)
        val s = open(rekeyBytes = 100_000, phoneModel = "android:Made-up Phone")
        assertEquals(DesktopHello("desk-1", "Test Mac", "9.9", "epoch-1"), s.hello)
        val hello = desktop.requests("hello").single()
        assertEquals(1, hello["body"].objectOrNull()!!["schema"].intOrNull())
        assertEquals("1.0", hello["body"].objectOrNull()!!["appVersion"].stringOrNull())
        assertEquals("android:Made-up Phone", hello["body"].objectOrNull()!!["phoneModel"].stringOrNull())
        val changed = AtomicInteger()
        s.onChanged = { changed.incrementAndGet() }
        desktop.pushChanged(3)
        repeat(2) {
            val r = s.request("echo", body("text" to big), 5.seconds)
            assertEquals(big, r["text"].stringOrNull())
        }
        assertEquals(SyncError.Remote("gone"), assertFailsWith<SyncError> { s.request("fail", body("code" to "gone"), 5.seconds) })
        assertTrue(eventually { changed.get() == 1 })
        // the phone's sending key moved each time it had sent more than the limit (before the 2nd and 3rd request)
        assertEquals(2, desktop.phoneRekeys)
        // and the desktop moved its own, which the phone followed
        assertTrue(desktop.desktopRekeys >= 1)
        s.close()
    }

    @Test fun helloLeavesOutAMissingPhoneModel() = test {
        val s = open()
        assertNull(desktop.requests("hello").single()["body"].objectOrNull()!!["phoneModel"])
        s.close()
    }

    @Test fun aDesktopThatClosesAfterTheFirstHandshakeMessageDoesNotKnowThisPhone() = test {
        val (p, d) = memoryPair()
        scope.launch { d.receive(); d.close() }
        assertEquals(SyncError.Unrecognised, assertFailsWith<SyncError> { NoiseSession.open(na, p, phone, desktop.key.publicKey, "1.0") })
    }

    @Test fun aDesktopWithAnotherPhoneKeyClosesAndIsUnrecognised() = test {
        desktop.phoneKey = KeyPair.generate(na).publicKey
        assertEquals(SyncError.Unrecognised, assertFailsWith<SyncError> { open() })
    }

    @Test fun anAnswerThatDoesNotVerifyIsRefused() = test {
        val (p, d) = memoryPair()
        // something answers that isn't the paired desktop: it can't make a message 2 that verifies
        scope.launch { d.receive(); d.send(randomBytes(48)) }
        assertEquals(SyncError.Unrecognised, assertFailsWith<SyncError> { NoiseSession.open(na, p, phone, desktop.key.publicKey, "1.0") })
    }

    @Test fun aDesktopThatSaysNothingTimesOut() = test {
        val (p, _) = memoryPair()
        val e = assertFailsWith<SyncError> { NoiseSession.open(na, p, phone, desktop.key.publicKey, "1.0", handshakeTimeout = 200.milliseconds) }
        assertEquals(SyncError.Timeout, e)
    }

    @Test fun aClosedSessionFailsWhatIsWaitingAndSaysSo() = test {
        val s = open()
        val closed = AtomicInteger()
        s.onClose = { closed.incrementAndGet() }
        assertEquals(SyncError.Closed, assertFailsWith<SyncError> { s.request("drop", empty, 5.seconds) })
        assertTrue(eventually { closed.get() == 1 })
        assertEquals(SyncError.Closed, assertFailsWith<SyncError> { s.request("ping", empty, 5.seconds) })
        s.close()
        assertEquals(1, closed.get())
    }

    @Test fun closingFailsARequestInFlight() = test {
        val s = open()
        val r = scope.launch { assertEquals(SyncError.Closed, assertFailsWith<SyncError> { s.request("ignore", empty, 10.seconds) }) }
        assertTrue(eventually { desktop.requests("ignore").isNotEmpty() })
        s.close()
        r.join()
    }

    @Test fun anUnansweredRequestTimesOutAndTheSessionGoesOn() = test {
        val s = open()
        assertEquals(SyncError.Timeout, assertFailsWith<SyncError> { s.request("ignore", empty, 200.milliseconds) })
        assertEquals(empty, s.request("ping", empty, 5.seconds))
        s.close()
    }

    @Test fun pingGetsPongAndUnknownTypesAnError() = test {
        val s = open()
        assertEquals(empty, s.request("ping", empty, 5.seconds))
        assertEquals(SyncError.Remote("unknown-type"), assertFailsWith<SyncError> { s.request("nope", empty, 5.seconds) })
        s.close()
    }

    @Test fun aStreamGetsEveryChunkUntilEachSaysDone() = test {
        val file = ByteArray(10) { it.toByte() }
        desktop.audio = mapOf("m1" to file)
        val s = open()
        val got = mutableListOf<ByteArray>()
        s.stream("audio", body("meetingId" to "m1", "track" to "me"), 5.seconds) { b ->
            assertEquals("m4a", b["ext"].stringOrNull())
            got.add(Base64.getDecoder().decode(b["chunk"].stringOrNull()!!))
            b["index"].intOrNull()!! + 1 == b["of"].intOrNull()
        }
        assertContentEquals(file, got.fold(ByteArray(0)) { a, b -> a + b })
        // stopping early: later chunks are dropped, and the session carries on
        var n = 0
        s.stream("audio", body("meetingId" to "m1", "track" to "me"), 5.seconds) { n++; true }
        assertEquals(1, n)
        assertEquals(empty, s.request("ping", empty, 5.seconds))
        // an error reply ends the stream with the desktop's code
        assertEquals(SyncError.Remote("gone"), assertFailsWith<SyncError> {
            s.stream("audio", body("meetingId" to "nope", "track" to "me"), 5.seconds) { true }
        })
        // as does a throw from each
        val e = assertFailsWith<IllegalStateException> { s.stream("audio", body("meetingId" to "m1", "track" to "me"), 5.seconds) { error("stop") } }
        assertEquals("stop", e.message)
        // and a stream nobody answers times out from the last message
        assertEquals(SyncError.Timeout, assertFailsWith<SyncError> { s.stream("ignore", empty, 200.milliseconds) { true } })
        s.close()
    }

    @Test fun anEightMegabyteMessageComesBackWholeAndQuickly() {
        val key = randomBytes(32)
        val tx = CipherState(na, key)
        val inbound = Inbound(CipherState(na, key))
        val text = "made-up words ".repeat(600_000)
        val parts = NoiseSession.split(buildJsonObject { put("id", "1"); put("type", "ok"); put("body", body("text" to text)) }.encode())
        assertTrue(parts.size > 180)
        assertTrue(parts.all { it.size + 16 <= 65535 })
        val start = System.nanoTime()
        var whole: JsonObject? = null
        for (p in parts) whole = inbound.take(tx.encrypt(p)) ?: whole
        assertTrue(System.nanoTime() - start < 5_000_000_000L)
        assertEquals(text, whole!!["body"].objectOrNull()!!["text"].stringOrNull())
    }

    @Test fun splitsOnlyOver60000Bytes() {
        assertEquals(1, NoiseSession.split(ByteArray(60000)).size)
        val two = NoiseSession.split(ByteArray(60001) { 'a'.code.toByte() })
        assertEquals(2, two.size)
        val first = parseObject(two[0])!!
        assertEquals(2, first["of"].intOrNull())
        assertEquals(44000, Base64.getDecoder().decode(first["chunk"].stringOrNull()!!).size)
        assertFailsWith<SyncError.BadMessage> { NoiseSession.split(ByteArray(NoiseSession.MAX_MESSAGE + 1)) }
    }

    @Test fun inboundRefusesMalformedChunking() {
        fun run(vararg plain: String): Throwable? {
            val key = randomBytes(32)
            val tx = CipherState(na, key)
            val inbound = Inbound(CipherState(na, key))
            return runCatching { for (p in plain) inbound.take(tx.encrypt(p.encodeToByteArray())) }.exceptionOrNull()
        }
        val a = Base64.getEncoder().encodeToString("{\"x\":".encodeToByteArray())
        assertEquals(SyncError.BadMessage, run("""{"chunk":"$a","of":2}""", """{"type":"ok","id":"1"}"""))
        assertEquals(SyncError.BadMessage, run("""{"chunk":"$a","of":2}""", """{"chunk":"$a","of":3}"""))
        assertEquals(SyncError.BadMessage, run("""{"chunk":"$a","of":1}"""))
        assertEquals(SyncError.BadMessage, run("""{"chunk":"$a","of":"2"}"""))
        assertEquals(SyncError.BadMessage, run("""{"chunk":"not base64!","of":2}"""))
        assertEquals(SyncError.BadMessage, run("""[1,2]"""))
        assertEquals(SyncError.BadMessage, run("""{"chunk":"$a","of":1527}"""))
        assertNull(run("""{"type":"rekey","id":"1"}"""))
    }

    @Test fun aRekeyWithNoIdMovesTheReceivingKey() {
        val key = randomBytes(32)
        val tx = CipherState(na, key)
        val inbound = Inbound(CipherState(na, key))
        assertNull(inbound.take(tx.encrypt("""{"type":"rekey"}""".encodeToByteArray())))
        tx.rekey()
        assertEquals("ok", inbound.take(tx.encrypt("""{"type":"ok","id":"1"}""".encodeToByteArray()))!!["type"].stringOrNull())
    }
}
