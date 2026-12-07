package net.euraika.notetaker.kit.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.Base64

// The typed reads Swift does with `as? String` / `as? Int` on [String: Any]: a value of another JSON type is null,
// never coerced (kotlinx would happily read the string "2" as 2).

internal val wireJson = Json

internal fun JsonObject.encode(): ByteArray = wireJson.encodeToString(JsonObject.serializer(), this).encodeToByteArray()

/** The bytes as a JSON object, or null when they aren't one. */
internal fun parseObject(bytes: ByteArray): JsonObject? =
    try {
        wireJson.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)) as? JsonObject
    } catch (_: Exception) {
        null
    }

/** A JSON string's content, else null. */
fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

/** A JSON integer that fits an Int, else null. */
fun JsonElement?.intOrNull(): Int? =
    (this as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()

/** A JSON integer, else null. */
fun JsonElement?.longOrNull(): Long? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull

/** A JSON object, else null. */
fun JsonElement?.objectOrNull(): JsonObject? = this as? JsonObject

internal fun ByteArray.base64(): String = Base64.getEncoder().encodeToString(this)

/** Standard base64 (as Swift's Data(base64Encoded:) and Node's toString('base64')), or null. */
internal fun String.unbase64(): ByteArray? =
    try {
        Base64.getDecoder().decode(this)
    } catch (_: IllegalArgumentException) {
        null
    }
