package net.euraika.notetaker.kit.store

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.text.BreakIterator
import java.text.Normalizer
import java.util.UUID

// What the phone keeps, and the desktop records it is filled from (app/src/main/companion/records.ts).
// Times are epoch milliseconds (Long) throughout; the wire's are ms since 1970 too.

/**
 * The JSON the kit reads and writes: unknown keys are ignored, nulls are left out (as Swift's encodeIfPresent and the
 * desktop's optional fields), an unknown enum value falls back to the property's default.
 */
val EuraikaNotetakerJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
    coerceInputValues = true
}

@Serializable
data class Attendee(val name: String? = null, val email: String? = null)

data class Meeting(
    val id: String,
    val title: String,
    val startedAt: Long,
    val endedAt: Long?,
    val attendees: List<Attendee>,
    val app: String?,
    /** set while it is in the desktop's Trash */
    val trashedAt: Long?,
    val language: String?,
    /** one microphone in a room (a phone recording, an uploaded file): nobody is named, each line stands alone */
    val oneMic: Boolean = false,
)

data class Notes(
    val meetingId: String,
    /** My notes: what the person typed */
    val mine: String,
    /** the written notes; null until written */
    val summary: String?,
    /** PhoneDraft: written on the phone for a recording the desktop has not written its own notes for yet */
    val summarySource: SummarySource,
) {
    val id: String get() = meetingId

    enum class SummarySource(val wire: String) {
        Desktop("desktop"), PhoneDraft("phoneDraft");

        companion object {
            fun of(s: String?): SummarySource? = entries.firstOrNull { it.wire == s }
        }
    }
}

data class Segment(
    /** its place in the transcript */
    val index: Int,
    val startMs: Int,
    val endMs: Int,
    /** "me" on the mic, the call's name for the other side, null for Them */
    val speaker: String?,
    val text: String,
) {
    val id: Int get() = index
}

data class Folder(val id: String, val name: String, val createdAt: Long)

data class Person(
    val email: String,
    /** the name the person gave them on the desktop */
    val displayName: String?,
) {
    val id: String get() = email
}

/** The wire `op` body (records.ts Op). Fields left null are left out of the JSON. */
@Serializable
data class Op(
    val kind: Kind,
    val meetingId: String,
    val folderId: String? = null,
    val text: String? = null,
    val title: String? = null,
    /** for setMine: the desktop's mineHash the edit started from, so the desktop can tell if both sides changed */
    val baseHash: String? = null,
) {
    @Serializable
    enum class Kind(val wire: String) {
        @SerialName("setMine") SetMine("setMine"),
        @SerialName("rename") Rename("rename"),
        @SerialName("addToFolder") AddToFolder("addToFolder"),
        @SerialName("removeFromFolder") RemoveFromFolder("removeFromFolder"),
        @SerialName("trash") Trash("trash"),
        @SerialName("restore") Restore("restore");

        companion object {
            fun of(s: String?): Kind? = entries.firstOrNull { it.wire == s }
        }
    }

    fun toJson(): String = EuraikaNotetakerJson.encodeToString(serializer(), this)

    companion object {
        /**
         * A title typed here, trimmed and cut to the 200 UTF-16 units the computer takes (it refuses a longer one), at
         * a whole character.
         */
        fun title(typed: String): String {
            val out = StringBuilder()
            for (c in graphemes(typed.trim())) {
                if (out.length + c.length > 200) break
                out.append(c)
            }
            return out.toString().trim()
        }
    }
}

/** An edit made on the phone, kept until the desktop says ok. */
data class PendingOp(
    val op: Op,
    val id: String = UUID.randomUUID().toString().uppercase(),
    val createdAt: Long = System.currentTimeMillis(),
)

/**
 * A meeting recorded on the phone, kept (with its audio) until the desktop has it. Stored as JSON (see [toJson]) with
 * the audio's path relative to the app's files folder, which can move with a restore.
 */
data class LocalRecording(
    val id: String,
    val title: String,
    val startedAt: Long,
    val endedAt: Long?,
    val attendees: List<Attendee>,
    val audioFile: File,
    val myNotes: String,
    val transcript: List<Line>,
    /** the phone's draft notes */
    val summary: String?,
    val uploadedAt: Long? = null,
    /** the spoken language (BCP-47) it was transcribed in, for its notes and the computer; null from an older build */
    val language: String? = null,
    /**
     * who gave it its title, so the computer knows whether to name it: the default "Meeting at 3:04 PM", a model, or
     * the person (the wire's uploadMeeting titleSource)
     */
    val titleSource: TitleSource = TitleSource.Default,
) {
    @Serializable
    enum class TitleSource(val wire: String) {
        @SerialName("default") Default("default"),
        @SerialName("model") Model("model"),
        @SerialName("typed") Typed("typed"),
    }

    @Serializable
    data class Line(val startMs: Int, val endMs: Int, val text: String)

    /** The transcript as the Store reads it. */
    val segments: List<Segment>
        get() = transcript.mapIndexed { i, l -> Segment(i, l.startMs, l.endMs, null, l.text) }

    /** JSON with the audio kept relative to [home] (the app's files folder) when it is inside it. */
    fun toJson(home: File): String {
        val homePath = home.absoluteFile.normalize().path.trimEnd(File.separatorChar) + File.separator
        val path = audioFile.absoluteFile.normalize().path
        val audioPath = if (path.startsWith(homePath)) path.substring(homePath.length).replace(File.separatorChar, '/') else path
        return EuraikaNotetakerJson.encodeToString(
            LocalRecordingData.serializer(),
            LocalRecordingData(id, audioPath, title, titleSource, startedAt, endedAt, attendees, myNotes, transcript, summary, uploadedAt, language),
        )
    }

    companion object {
        /**
         * Every field but the id and audio has a default, so a recording saved by an older build still loads. Throws
         * when the id or the audio path is missing: without its audio a recording is nothing to upload, and resolving
         * "" would point at the files folder itself.
         */
        fun fromJson(json: String, home: File): LocalRecording {
            val d = EuraikaNotetakerJson.decodeFromString(LocalRecordingData.serializer(), json)
            require(d.audioPath.isNotEmpty()) { "no audio path" }
            val f = File(d.audioPath)
            val audio = if (f.isAbsolute || d.audioPath.startsWith("/")) f else File(home, d.audioPath)
            return LocalRecording(d.id, d.title, d.startedAt, d.endedAt, d.attendees, audio, d.myNotes, d.transcript, d.summary,
                d.uploadedAt, d.language, d.titleSource)
        }
    }
}

@Serializable
internal data class LocalRecordingData(
    val id: String,
    val audioPath: String,
    val title: String = "",
    val titleSource: LocalRecording.TitleSource = LocalRecording.TitleSource.Default,
    val startedAt: Long = 0,
    val endedAt: Long? = null,
    val attendees: List<Attendee> = emptyList(),
    val myNotes: String = "",
    val transcript: List<LocalRecording.Line> = emptyList(),
    val summary: String? = null,
    val uploadedAt: Long? = null,
    val language: String? = null,
)

/** sha256 hex of the NFC text, the same as the desktop's notesHash, so the same notes hash the same on both sides. */
fun notesHash(text: String): String {
    val nfc = Normalizer.normalize(text, Normalizer.Form.NFC)
    return MessageDigest.getInstance("SHA-256").digest(nfc.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

/** The user-perceived characters of [s], so a cut never splits an emoji. */
internal fun graphemes(s: String): List<String> {
    if (s.isEmpty()) return emptyList()
    val it = BreakIterator.getCharacterInstance()
    it.setText(s)
    val out = ArrayList<String>()
    var start = it.first()
    var end = it.next()
    while (end != BreakIterator.DONE) {
        out.add(s.substring(start, end))
        start = end
        end = it.next()
    }
    return out
}
