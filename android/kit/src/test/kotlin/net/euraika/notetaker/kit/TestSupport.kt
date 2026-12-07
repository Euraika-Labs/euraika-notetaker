package net.euraika.notetaker.kit

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.io.File
import kotlin.random.Random

fun String.unhex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
val ByteArray.hex: String get() = joinToString("") { "%02x".format(it) }
fun utf8(s: String) = s.encodeToByteArray()
fun randomBytes(n: Int) = Random.nextBytes(n)

/** ios/Fixtures, shared with the iOS and desktop tests (the kit test task passes its path). */
fun fixture(name: String): JsonElement {
    val dir = System.getProperty("euraika-notetaker.fixtures") ?: error("euraika-notetaker.fixtures is not set")
    return Json.parseToJsonElement(File(dir, name).readText())
}
