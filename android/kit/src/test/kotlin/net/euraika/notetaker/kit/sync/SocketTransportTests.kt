package net.euraika.notetaker.kit.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import net.euraika.notetaker.kit.JvmSodium
import net.euraika.notetaker.kit.crypto.KeyPair
import net.euraika.notetaker.kit.randomBytes
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

class SocketTransportTests {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    private val here = Endpoint("127.0.0.1", server.localPort)

    @AfterTest fun stop() { scope.cancel(); server.close() }

    private fun test(f: suspend () -> Unit) = runBlocking { withTimeout(20.seconds) { f() } }

    private suspend fun accept() = withContext(Dispatchers.IO) { SocketTransport.wrap(server.accept()) }

    @Test fun framesGoBothWaysWhole() = test {
        val other = scope.async { accept() }
        val t = SocketTransport.connect(here)
        val d = other.await()
        for (payload in listOf(ByteArray(0), randomBytes(1), randomBytes(65535), "hello".encodeToByteArray())) {
            t.send(payload)
            assertContentEquals(payload, d.receive())
            d.send(payload)
            assertContentEquals(payload, t.receive())
        }
        assertFailsWith<SyncError.BadMessage> { t.send(ByteArray(65536)) }
        t.close(); d.close()
    }

    @Test fun theLengthIsTwoBytesBigEndian() = test {
        val other = scope.async { withContext(Dispatchers.IO) { server.accept() } }
        val t = SocketTransport.connect(here)
        val raw = other.await()
        t.send(ByteArray(258) { 7 })
        val head = withContext(Dispatchers.IO) { raw.getInputStream().readNBytes(2) }
        assertContentEquals(byteArrayOf(1, 2), head)
        t.close(); raw.close()
    }

    @Test fun closingUnblocksAReceive() = test {
        scope.launch { accept() }
        val t = SocketTransport.connect(here)
        val r = scope.async { runCatching { t.receive() }.exceptionOrNull() }
        delay(100)
        t.close()
        assertEquals(SyncError.Closed, r.await())
    }

    @Test fun thePeerGoingAwayIsClosed() = test {
        val other = scope.async { accept() }
        val t = SocketTransport.connect(here)
        other.await().close()
        assertEquals(SyncError.Closed, assertFailsWith<SyncError> { t.receive() })
    }

    @Test fun nobodyListeningFails() = test {
        val port = server.localPort
        server.close()
        assertFailsWith<IOException> { SocketTransport.connect(Endpoint("127.0.0.1", port), timeoutMs = 2000) }
    }

    @Test fun pairsAndTalksOverRealTcp() = test {
        val na = JvmSodium
        val desktop = FakeDesktop()
        scope.launch {
            while (true) {
                val t = accept()
                launch { runCatching { desktop.serve(t) }; t.close() }
            }
        }
        val phone = KeyPair.generate(na)
        val paired = pairExchange(na, SocketTransport.connect(here), "482913", "Made-up Phone", phone.publicKey, "phone-1")
        val s = NoiseSession.open(na, SocketTransport.connect(here), phone, paired.key, "1.0")
        val big = "made-up words ".repeat(20_000)
        assertEquals(big, s.request("echo", body("text" to big), 5.seconds)["text"].stringOrNull())
        assertEquals(JsonObject(emptyMap()), s.request("ping", JsonObject(emptyMap()), 5.seconds))
        s.close()
    }
}
