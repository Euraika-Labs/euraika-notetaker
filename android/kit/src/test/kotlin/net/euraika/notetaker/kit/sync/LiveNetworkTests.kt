package net.euraika.notetaker.kit.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import net.euraika.notetaker.kit.JvmSodium
import net.euraika.notetaker.kit.store.tempStore
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** NSD stays off in tests: the stand-in desktop is found where it listens. */
private class FixedBrowser(private val found: List<FoundDesktop>) : DesktopBrowser {
    override fun start(update: (List<FoundDesktop>) -> Unit) = update(found)
    override fun stop() {}
}

/** The engine over LiveNetwork against the wire-level FakeDesktop: real CPace pairing and Noise sessions. */
class LiveNetworkTests {
    private val serving = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterTest fun stop() = serving.cancel()

    @Test fun pairsOverTheWireThenOpensASessionWithHello() {
        val desk = FakeDesktop()
        val found = FoundDesktop(DiscoveredDesktop(desk.id, "", pairing = true), Endpoint("127.0.0.1", 1))
        ImmediateThread().use { thread ->
            runBlocking(thread) {
                val scope = CoroutineScope(SupervisorJob() + thread)
                val vault = MemoryVault()
                val config = testConfig().copy(audioFolder = File(Files.createTempDirectory("euraika-notetaker-live").toFile(), "audio"), phoneName = "Made-up Phone")
                val network = LiveNetwork(JvmSodium, FixedBrowser(listOf(found)), connect = { desk.connect(serving) })
                val engine = SyncEngine(tempStore(), vault, network, JvmSodium, MemoryKeyValueStore(), scope, config)
                try {
                    engine.setForeground(true)
                    engine.lookForComputers(true)
                    assertTrue(eventually { engine.discovered.value.map { it.id } == listOf("desk-1") })

                    // a wrong code first: refused as wrong, nothing kept
                    assertFailsWith<PairingError.WrongCode> { engine.pair(engine.discovered.value[0], "000000") }
                    assertNull(vault.load())

                    engine.pair(engine.discovered.value[0], desk.code!!)
                    assertEquals("desk-1", vault.load()?.desktopId)
                    assertEquals("Test Mac", vault.load()?.desktopName)
                    assertEquals("Made-up Phone", desk.phone?.get("name").stringOrNull())
                    // no phone model: the desktop shows the phone's name
                    assertNull(desk.phone?.get("phoneModel"))

                    // this stand-in answers hello but not pull, so the first round fails and says so
                    assertTrue(eventually { engine.status.value == ConnectionStatus.Error(SyncStrings.English.syncFailed("Test Mac")) })
                    val hello = desk.requests("hello").first()["body"].objectOrNull()!!
                    assertEquals(1, hello["schema"].intOrNull())
                    assertNull(hello["phoneModel"])
                    assertTrue(desk.requests("pull").isNotEmpty())
                } finally {
                    scope.cancel()
                    config.audioFolder.parentFile.deleteRecursively()
                }
            }
        }
    }
}
