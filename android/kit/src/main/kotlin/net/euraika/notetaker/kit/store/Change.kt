package net.euraika.notetaker.kit.store

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

// MARK: Desktop records (records.ts). Times are ms since 1970, as JavaScript numbers.

@Serializable
data class MeetingRecord(
    val id: String,
    val title: String? = null,
    val startedAt: Double,
    val endedAt: Double? = null,
    val attendees: List<Attendee>? = null,
    val app: String? = null,
    val trashedAt: Double? = null,
    val language: String? = null,
)

@Serializable
data class NotesRecord(
    val meetingId: String? = null,
    /** null when the record leaves My notes out: the phone keeps what it has */
    val mine: String? = null,
    val summary: String? = null,
    /** null when left out: the hash of `mine` (what the desktop would have sent), else the one kept here */
    val mineHash: String? = null,
)

@Serializable
data class SegmentsRecord(
    val meetingId: String,
    /** one microphone in a room: every speaker is null (left out by an older desktop) */
    val oneMic: Boolean? = null,
    val segments: List<Line>,
) {
    @Serializable
    data class Line(val startMs: Double, val endMs: Double, val speaker: String? = null, val text: String)
}

@Serializable
data class FolderRecord(val id: String, val name: String, val createdAt: Double)

@Serializable
data class FolderMembersRecord(val folderId: String, val meetingIds: List<String>)

@Serializable
data class PersonRecord(val email: String, val displayName: String? = null)

/**
 * One entry of a `pull` reply. An entity this version doesn't know comes through with no record and is skipped, so a
 * newer desktop doesn't stop an older phone from syncing. A record that doesn't decode never fails the page: it comes
 * through [undecodable], and the store logs its id and skips it.
 */
@Serializable(with = ChangeSerializer::class)
data class Change(
    val entity: String,
    val id: String,
    val deleted: Boolean = false,
    val record: Record? = null,
    val undecodable: Boolean = false,
) {
    sealed class Record {
        data class Meeting(val r: MeetingRecord) : Record()
        data class Notes(val r: NotesRecord) : Record()
        data class Segments(val r: SegmentsRecord) : Record()
        data class Folder(val r: FolderRecord) : Record()
        data class FolderMembers(val r: FolderMembersRecord) : Record()
        data class People(val r: PersonRecord) : Record()
    }

    companion object {
        /** A pull page's `changes` array. */
        fun listFromJson(json: String): List<Change> = EuraikaNotetakerJson.decodeFromString(ListSerializer(serializer()), json)

        fun fromJson(e: JsonElement): Change {
            val o = e as? JsonObject ?: return Change("", "", undecodable = true)
            val entity = (o["entity"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: ""
            val id = (o["id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: ""
            val deleted = (o["deleted"] as? JsonPrimitive)?.booleanOrNull ?: false
            if (entity.isEmpty() || id.isEmpty()) return Change(entity, id, deleted, undecodable = true)
            val rec = o["record"]
            if (deleted || rec == null) return Change(entity, id, deleted)
            return try {
                Change(entity, id, deleted, record(entity, rec))
            } catch (_: Exception) {
                Change(entity, id, deleted, undecodable = true)
            }
        }

        private fun record(entity: String, e: JsonElement): Record? {
            if (e is JsonNull) throw IllegalArgumentException("null record")
            val j = EuraikaNotetakerJson
            return when (entity) {
                "meeting" -> Record.Meeting(j.decodeFromJsonElement(MeetingRecord.serializer(), e))
                "notes" -> Record.Notes(j.decodeFromJsonElement(NotesRecord.serializer(), e))
                "segments" -> Record.Segments(j.decodeFromJsonElement(SegmentsRecord.serializer(), e))
                "folder" -> Record.Folder(j.decodeFromJsonElement(FolderRecord.serializer(), e))
                "folderMembers" -> Record.FolderMembers(j.decodeFromJsonElement(FolderMembersRecord.serializer(), e))
                "people" -> Record.People(j.decodeFromJsonElement(PersonRecord.serializer(), e))
                else -> null
            }
        }
    }

    fun toJsonElement(): JsonElement = buildJsonObject {
        put("entity", entity)
        put("id", id)
        if (deleted) put("deleted", true)
        val j = EuraikaNotetakerJson
        when (val r = record) {
            is Record.Meeting -> put("record", j.encodeToJsonElement(MeetingRecord.serializer(), r.r))
            is Record.Notes -> put("record", j.encodeToJsonElement(NotesRecord.serializer(), r.r))
            is Record.Segments -> put("record", j.encodeToJsonElement(SegmentsRecord.serializer(), r.r))
            is Record.Folder -> put("record", j.encodeToJsonElement(FolderRecord.serializer(), r.r))
            is Record.FolderMembers -> put("record", j.encodeToJsonElement(FolderMembersRecord.serializer(), r.r))
            is Record.People -> put("record", j.encodeToJsonElement(PersonRecord.serializer(), r.r))
            null -> {}
        }
    }
}

/** Decodes leniently (see [Change]); JSON only. */
object ChangeSerializer : KSerializer<Change> {
    override val descriptor: SerialDescriptor = JsonElement.serializer().descriptor

    override fun deserialize(decoder: Decoder): Change {
        val d = decoder as? JsonDecoder ?: error("Change decodes from JSON only")
        return Change.fromJson(d.decodeJsonElement())
    }

    override fun serialize(encoder: Encoder, value: Change) {
        val e = encoder as? JsonEncoder ?: error("Change encodes to JSON only")
        e.encodeJsonElement(value.toJsonElement())
    }
}
