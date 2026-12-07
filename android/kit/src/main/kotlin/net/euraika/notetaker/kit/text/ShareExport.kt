package net.euraika.notetaker.kit.text

import net.euraika.notetaker.kit.store.Meeting
import net.euraika.notetaker.kit.store.Segment
import net.euraika.notetaker.kit.store.graphemes
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The files the Note's Share makes, in the shape desktop's Save Markdown writes (app/src/shared/exportNotes.ts): a
 * title, the date, who was there, then the notes or the transcript, and a small credit so whoever gets the file can
 * find the app. The words come in translated, so this stays plain text work.
 */
class ShareExport(
    val meeting: Meeting,
    val labels: Labels,
    val locale: Locale = Locale.getDefault(),
    val zone: ZoneId = ZoneId.systemDefault(),
) {
    class Labels(
        val myNotes: String,
        val transcript: String,
        val you: String,
        val them: String,
        val meeting: String,
        /** "With: Maya, Sam" */
        val with: (String) -> String,
        /** "Recorded with <app>" */
        val recordedWith: (String) -> String,
    )

    /** The summary, then My notes under their own heading. */
    fun summary(summary: String?, mine: String): String {
        val out = mutableListOf(head)
        val body = (summary ?: "").replace(MINE_TAG, "").trim()
        if (body.isNotEmpty()) out.add(body)
        val own = mine.replace(MINE_TAG, "").trim()
        if (own.isNotEmpty()) out.add("## ${labels.myNotes}\n\n$own")
        out.add(credit)
        return out.joinToString("\n\n") + "\n"
    }

    /** The transcript as desktop writes it: a bold name and the time, a blank line, then what they said. */
    fun transcript(segments: List<Segment>): String {
        val out = mutableListOf(head, "## ${labels.transcript}")
        for (turn in turns(segments)) {
            val time = clock(turn.startMs)
            out.add(if (meeting.oneMic) "**$time**" else "**${escape(speaker(turn.speaker))}** ($time)")
            out.add(escapeStart(escape(turn.text)))
        }
        out.add(credit)
        return out.joinToString("\n\n") + "\n"
    }

    // MARK: - Pieces

    private val head: String
        get() {
            val title = meeting.title.replace(Regex("\\s+"), " ").trimSpaces()
            val `when` = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.LONG, FormatStyle.SHORT).withLocale(locale)
                .format(Instant.ofEpochMilli(meeting.startedAt).atZone(zone))
            val lines = mutableListOf("# ${escape(title.ifEmpty { labels.meeting })}", "", `when`)
            val people = meeting.attendees.mapNotNull { it.name?.trim() }.filter { it.isNotEmpty() }
            if (people.isNotEmpty()) lines += listOf("", labels.with(people.joinToString(", ")))
            return lines.joinToString("\n")
        }

    private val credit: String get() = labels.recordedWith("[Euraika-Notetaker]($WEBSITE)")

    private fun speaker(s: String?): String = when (s) {
        "me" -> labels.you
        null -> labels.them
        else -> s
    }

    private class Turn(val speaker: String?, val startMs: Int, var text: String, var endMs: Int)

    /**
     * Lines in a row from the same voice, unless a long pause comes between them, like desktop's turns(), and a new
     * one each minute.
     */
    private fun turns(segments: List<Segment>): List<Turn> {
        val out = ArrayList<Turn>()
        for (s in segments.sortedWith(compareBy({ it.startMs }, { it.index }))) {
            val text = s.text.trim()
            if (text.isEmpty()) continue
            val last = out.lastOrNull()
            if (last != null && last.speaker == s.speaker && s.startMs - last.endMs < NEW_TURN_AFTER_MS &&
                s.startMs - last.startMs < SPLIT_TURN_AFTER_MS
            ) {
                last.text += " $text"
                last.endMs = s.endMs
            } else {
                out.add(Turn(s.speaker, s.startMs, text, s.endMs))
            }
        }
        return out
    }

    companion object {
        const val WEBSITE = "https://www.euraika-labs.net"

        /** a pause this long starts a new turn, so the time shows again (desktop's NEW_TURN_AFTER_MS) */
        const val NEW_TURN_AFTER_MS = 30_000

        /**
         * one voice talking on (a phone recording is all one voice) gets a new paragraph and time every minute, so a
         * long recording isn't one huge block
         */
        const val SPLIT_TURN_AFTER_MS = 60_000

        private val MINE_TAG = Regex("</?mine>")

        /** "<title> <day>[ <suffix>].<ext>" with nothing a file name cannot hold; never a hidden file or a very long one. */
        fun fileName(title: String, startedAt: Long, suffix: String? = null, ext: String, fallback: String, zone: ZoneId = ZoneId.systemDefault()): String {
            val d = Instant.ofEpochMilli(startedAt).atZone(zone)
            val day = String.format(Locale.ROOT, "%04d-%02d-%02d", d.year, d.monthValue, d.dayOfMonth)
            val clean = title.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), " ")
                .replace(Regex("\\s+"), " ")
                .trimSpaces()
                .replace(Regex("^\\.+|\\.+$"), "")
                .trimSpaces()
            // whole graphemes, so the cut never splits an emoji
            val short = graphemes(clean).take(80).joinToString("").trimSpaces()
            val name = listOfNotNull(short.ifEmpty { fallback }, day, suffix).joinToString(" ")
            return "$name.$ext"
        }

        /** Meeting time as m:ss, or h:mm:ss past the first hour. */
        fun clock(ms: Int): String {
            val s = maxOf(0, ms) / 1000
            return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
            else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
        }

        /** Markdown's own characters made literal, as desktop's escapeText. */
        fun escape(s: String): String = s.replace(Regex("([\\\\*_\\[\\]])"), "\\\\$1")

        /** A line that starts like a heading or a list item stays a paragraph. */
        fun escapeStart(s: String): String =
            s.replace(Regex("^(\\s*)([#+-])"), "$1\\\\$2")
                .replace(Regex("^(\\s*\\d+)([.)])(?=\\s)"), "$1\\\\$2")
    }
}
