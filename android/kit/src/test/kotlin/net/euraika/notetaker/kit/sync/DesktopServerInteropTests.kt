package net.euraika.notetaker.kit.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assumptions.assumeTrue
import net.euraika.notetaker.kit.JvmSodium
import net.euraika.notetaker.kit.store.LocalRecording
import net.euraika.notetaker.kit.store.Op
import net.euraika.notetaker.kit.store.PendingOp
import net.euraika.notetaker.kit.store.tempStore
import java.io.BufferedReader
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The desktop's own companion server (app/scripts/companion-server-harness.mjs: createCompanion with a throwaway
 * profile and made-up meetings), the same one the iPhone's DesktopServerInteropTests talk to. Skipped when node or the
 * desktop's node_modules aren't there.
 */
private class DesktopHarness : AutoCloseable {
    private val repo = File(System.getProperty("euraika-notetaker.fixtures")).parentFile.parentFile
    private val process: Process = ProcessBuilder(node!!, File(repo, "app/scripts/companion-server-harness.mjs").path)
        .directory(repo).redirectError(ProcessBuilder.Redirect.INHERIT)
        .also { it.environment()["NODE_OPTIONS"] = "" }
        .start()
    private val out: BufferedReader = process.inputStream.bufferedReader()
    private val lines = CopyOnWriteArrayList<JsonObject>()
    val hello: JsonObject = Json.parseToJsonElement(out.readLine() ?: error("harness exited")).jsonObject

    init {
        Thread { while (true) { val l = out.readLine() ?: break; lines.add(Json.parseToJsonElement(l).jsonObject) } }
            .apply { isDaemon = true; start() }
    }

    val port get() = hello["port"]!!.jsonPrimitive.int
    val code get() = hello["code"]!!.jsonPrimitive.content
    val desktopId get() = hello["desktopId"]!!.jsonPrimitive.content
    fun meeting(name: String) = hello["meetings"]!!.jsonObject[name]!!.jsonPrimitive.content

    fun saw(key: String): JsonObject? = lines.lastOrNull { it.containsKey(key) }

    suspend fun ask(q: JsonObject, key: String): JsonElement? {
        val before = lines.size
        process.outputStream.write((q.toString() + "\n").toByteArray()); process.outputStream.flush()
        repeat(400) {
            lines.drop(before).firstOrNull { it.containsKey(key) }?.let { return it[key] }
            delay(10)
        }
        error("harness did not answer")
    }

    override fun close() {
        runCatching { process.outputStream.close() }
        if (!process.waitFor(3, TimeUnit.SECONDS)) process.destroyForcibly()
    }

    companion object {
        val node: String? = System.getenv("PATH").orEmpty().split(File.pathSeparator).flatMap {
            listOf(File(it, "node"), File(it, "node.exe"))
        }.firstOrNull { it.isFile }?.path

        fun available(): Boolean {
            val fixtures = System.getProperty("euraika-notetaker.fixtures") ?: return false
            val repo = File(fixtures).parentFile.parentFile
            return node != null && File(repo, "node_modules/.pnpm").isDirectory && File(repo, "app/scripts/companion-server-harness.mjs").isFile
        }
    }
}

private class Found(private val found: List<FoundDesktop>) : DesktopBrowser {
    override fun start(update: (List<FoundDesktop>) -> Unit) = update(found)
    override fun stop() {}
}

class DesktopServerInteropTests {
    @Test fun pairsSyncsSendsEditsAsksFetchesAudioAndUploads() {
        assumeTrue(DesktopHarness.available(), "node or the desktop's node_modules are missing (pnpm install)")
        DesktopHarness().use { desktop ->
            ImmediateThread().use { thread ->
                runBlocking(thread) {
                    val scope = CoroutineScope(SupervisorJob() + thread)
                    val store = tempStore()
                    val vault = MemoryVault()
                    val config = testConfig().copy(
                        audioFolder = File(Files.createTempDirectory("euraika-notetaker-interop").toFile(), "audio"),
                        pullLimit = 200, audioChunk = 44000, phoneName = "Interop Pixel",
                    )
                    val found = FoundDesktop(DiscoveredDesktop(desktop.desktopId, "", pairing = true), Endpoint("127.0.0.1", desktop.port))
                    val engine = SyncEngine(store, vault, LiveNetwork(JvmSodium, Found(listOf(found))), JvmSodium, MemoryKeyValueStore(), scope, config)
                    try {
                        engine.setForeground(true)
                        engine.lookForComputers(true)
                        assertTrue(eventually { engine.discovered.value.map { it.id } == listOf(desktop.desktopId) })

                        // a wrong code first: refused as wrong, nothing kept
                        assertFailsWith<PairingError.WrongCode> {
                            engine.pair(engine.discovered.value[0], if (desktop.code == "000000") "111111" else "000000")
                        }
                        assertNull(vault.load())
                        // the desktop pauses a second after a wrong guess; the engine waits it out
                        engine.pair(engine.discovered.value[0], desktop.code)
                        assertEquals(desktop.desktopId, vault.load()?.desktopId)

                        val banana = desktop.meeting("banana")
                        assertTrue(eventually(8000) {
                            (engine.status.value as? ConnectionStatus.Connected)?.syncing == null &&
                                engine.status.value is ConnectionStatus.Connected && store.meetings().size == 2
                        }, "status ${engine.status.value}, meetings ${store.meetings().size}")
                        assertEquals("buy apples", store.notes(banana)?.mine)
                        assertEquals("## Decisions\n- Bananas.", store.notes(banana)?.summary)
                        assertEquals(listOf("hello there", "we chose bananas"), store.segments(banana).map { it.text })
                        assertEquals(listOf("Fruit"), store.folders().map { it.name })
                        assertEquals(listOf(banana), store.meetings(folder = store.folders()[0].id).map { it.id })

                        // edits from the phone
                        store.editMine(banana, "buy apples and kiwis")
                        store.enqueue(PendingOp(Op(kind = Op.Kind.Rename, meetingId = banana, title = "Kiwi sync")))
                        engine.syncNow()
                        assertTrue(store.pendingOps().isEmpty())
                        val q = { cmd: String -> buildJsonObject { put("cmd", cmd); put("id", banana) } }
                        assertEquals(JsonPrimitive("buy apples and kiwis"), desktop.ask(q("notes"), "notes"))
                        assertEquals("Kiwi sync", desktop.ask(q("meeting"), "meeting")?.jsonObject?.get("title")?.jsonPrimitive?.content)

                        // a change on the desktop arrives by itself (the desktop pushes `changed`)
                        val added = desktop.ask(buildJsonObject { put("cmd", "add"); put("title", "Date planning") }, "added")!!.jsonPrimitive.content
                        assertTrue(eventually(5000) { store.meeting(added)?.title == "Date planning" })

                        val answer = engine.ask("Which fruit?", AskScope(meetingIds = listOf(banana)))
                        assertEquals("Made-up answer to: Which fruit?", answer.answer)
                        assertEquals(banana, answer.sources.firstOrNull()?.meetingId)

                        val audio = engine.audioFile(banana).readBytes()
                        assertTrue(audio.contentEquals(ByteArray(100_000) { (it % 251).toByte() }))

                        // a recording made on the phone goes over and becomes a desktop meeting
                        val file = File.createTempFile("rec-", ".wav")
                        file.writeBytes(Random.nextBytes(120_000))
                        val rec = LocalRecording(
                            id = UUID.randomUUID().toString(), title = "Walk and talk", startedAt = 1_700_300_000_000,
                            endedAt = 1_700_300_060_000, attendees = emptyList(), audioFile = file, myNotes = "made on the phone",
                            transcript = emptyList(), summary = null,
                        )
                        engine.upload(rec)
                        assertTrue(eventually(5000) { store.localRecordings().firstOrNull()?.uploadedAt != null })
                        assertEquals(120_000, desktop.saw("imported")?.get("bytes")?.jsonPrimitive?.int)
                        assertTrue(eventually(5000) { store.meeting(rec.id)?.title == "Walk and talk" })
                        assertNotNull(vault.load())
                        engine.unpair()
                    } finally {
                        scope.cancel()
                        config.audioFolder.parentFile.deleteRecursively()
                    }
                }
            }
        }
    }
}
