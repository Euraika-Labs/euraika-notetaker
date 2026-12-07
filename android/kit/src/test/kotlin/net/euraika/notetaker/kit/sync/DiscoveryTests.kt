package net.euraika.notetaker.kit.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class DiscoveryTests {
    private val a = Endpoint("10.0.0.2", 7000)
    private val b = Endpoint("192.168.1.5", 7000)

    @Test fun onePerComputerWithEveryEndpointSortedById() {
        val found = desktops(listOf(
            Advert(mapOf("v" to "1", "id" to "zz", "pairing" to "0"), a),
            Advert(mapOf("v" to "1", "id" to "aa", "pairing" to "0"), a),
            Advert(mapOf("v" to "1", "id" to "zz", "pairing" to "1"), b),
            Advert(mapOf("v" to "1", "id" to "zz", "pairing" to "0"), a),
            Advert(mapOf("v" to "2", "id" to "v2"), a),
            Advert(mapOf("v" to "1", "id" to ""), a),
            Advert(mapOf("v" to "1"), a),
        ))
        assertEquals(listOf(
            FoundDesktop(DiscoveredDesktop("aa", "", false), listOf(a)),
            FoundDesktop(DiscoveredDesktop("zz", "", true), listOf(a, b)),
        ), found)
    }

    @Test fun eachEndpointReturnsTheFirstThatWorks() = runBlocking {
        val tried = mutableListOf<Endpoint>()
        assertEquals("b", eachEndpoint(listOf(a, b), soft = { false }) { tried.add(it); if (it == a) throw SyncError.Closed else "b" })
        assertEquals(listOf(a, b), tried)
    }

    @Test fun aSoftFailureCountsOnlyWhenEveryEndpointSaidIt() = runBlocking {
        val soft = { e: Throwable -> e == SyncError.Unrecognised }
        // a fake advert refused, the real one is just unreachable: the hard error wins
        assertEquals(SyncError.Timeout, assertFailsWith<SyncError> {
            eachEndpoint<Endpoint, Unit>(listOf(a, b), soft) { throw if (it == a) SyncError.Unrecognised else SyncError.Timeout }
        })
        assertEquals(SyncError.Unrecognised, assertFailsWith<SyncError> {
            eachEndpoint<Endpoint, Unit>(listOf(a, b), soft) { throw SyncError.Unrecognised }
        })
        assertEquals(SyncError.Closed, assertFailsWith<SyncError> { eachEndpoint<Endpoint, Unit>(emptyList(), soft) { error("never") } })
    }

    @Test fun aDeniedNetworkOrCancellationStopsAtOnce() = runBlocking {
        var n = 0
        assertEquals(SyncError.LocalNetworkDenied, assertFailsWith<SyncError> {
            eachEndpoint<Endpoint, Unit>(listOf(a, b), { false }) { n++; throw SyncError.LocalNetworkDenied }
        })
        assertEquals(1, n)
        assertFailsWith<CancellationException> { eachEndpoint<Endpoint, Unit>(listOf(a, b), { false }) { n++; throw CancellationException("x") } }
        assertEquals(2, n)
    }
}

class VaultTests {
    private val pairing = Pairing(ByteArray(32) { 1 }, "phone-1", "desk-1", "Test Mac", ByteArray(32) { 9 })

    @Test fun pairingIsJsonWithBase64Bytes() {
        val json = pairing.toJson()
        assertEquals(
            """{"phonePrivateKey":"AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=","phoneId":"phone-1","desktopId":"desk-1",""" +
                """"desktopName":"Test Mac","desktopKey":"CQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQk="}""",
            json,
        )
        assertEquals(pairing, Pairing.fromJson(json))
        assertNull(Pairing.fromJson("""{"phoneId":"x"}"""))
        assertEquals(false, pairing.toString().contains("AQEB"))
    }

    @Test fun memoryVaultKeepsOne() {
        val v = MemoryVault()
        assertNull(v.load())
        v.save(pairing)
        assertEquals(pairing, v.load())
        v.delete()
        assertNull(v.load())
    }
}
