package net.euraika.notetaker.kit.sync

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json

/** ByteArray as standard base64, as Swift's Codable writes Data. */
object Base64ByteArraySerializer : KSerializer<ByteArray> {
    override val descriptor = PrimitiveSerialDescriptor("net.euraika.notetaker.kit.Base64Bytes", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: ByteArray) = encoder.encodeString(value.base64())
    override fun deserialize(decoder: Decoder): ByteArray =
        decoder.decodeString().unbase64() ?: throw kotlinx.serialization.SerializationException("bad base64")
}

/**
 * What pairing leaves on the phone: its own static key, and which computer it trusts. Serialized as the same JSON
 * Keychain.swift stores (byte fields as base64).
 */
@Serializable
data class Pairing(
    @Serializable(with = Base64ByteArraySerializer::class) val phonePrivateKey: ByteArray,
    /** sent in pairDone, so the desktop can tell this phone from an earlier one */
    val phoneId: String,
    val desktopId: String,
    val desktopName: String,
    @Serializable(with = Base64ByteArraySerializer::class) val desktopKey: ByteArray,
) {
    fun toJson(): String = Json.encodeToString(serializer(), this)

    override fun equals(other: Any?) = other is Pairing && other.phonePrivateKey.contentEquals(phonePrivateKey) &&
        other.phoneId == phoneId && other.desktopId == desktopId && other.desktopName == desktopName &&
        other.desktopKey.contentEquals(desktopKey)

    override fun hashCode(): Int =
        listOf(phonePrivateKey.contentHashCode(), phoneId.hashCode(), desktopId.hashCode(), desktopName.hashCode(), desktopKey.contentHashCode())
            .fold(17) { a, b -> a * 31 + b }

    // never the private key
    override fun toString() = "Pairing(phoneId=$phoneId, desktopId=$desktopId, desktopName=$desktopName)"

    companion object {
        /** null when the JSON isn't a pairing */
        fun fromJson(json: String): Pairing? = runCatching { Json.decodeFromString(serializer(), json) }.getOrNull()
    }
}

/** Where the pairing is kept. The app uses an Android Keystore-backed one; tests keep it in memory. */
interface PairingVault {
    fun load(): Pairing?
    fun save(pairing: Pairing)
    fun delete()
}

/** For tests and previews. */
class MemoryVault(private var pairing: Pairing? = null) : PairingVault {
    @Synchronized override fun load(): Pairing? = pairing
    @Synchronized override fun save(pairing: Pairing) { this.pairing = pairing }
    @Synchronized override fun delete() { pairing = null }
}
