package net.euraika.notetaker.kit.summary

import net.euraika.notetaker.kit.store.Segment

/**
 * Cuts a transcript into pieces small enough for a small model, like desktop's splitForContext: only between lines,
 * and a line too long on its own between sentences, then words. Nothing is dropped or repeated. Lengths are UTF-16
 * units (the iPhone counts characters).
 */
object Chunker {
    fun chunks(segments: List<Segment>, maxChars: Int = 6000): List<String> =
        chunks(segments.mapNotNull(::line), maxChars, keepBlank = false)

    /** The same for text already written as lines (part notes being merged). */
    fun chunks(text: String, maxChars: Int = 6000): List<String> = chunks(text.split("\n"), maxChars, keepBlank = true)

    /** "You: …" for the phone's own speaker, "Leo: …" for a named one; the phone's one-mic lines have no label. */
    fun line(s: Segment): String? {
        val text = s.text.trim()
        if (text.isEmpty()) return null
        return when (s.speaker) {
            null -> text
            "me" -> "You: $text"
            else -> "${s.speaker}: $text"
        }
    }

    private fun chunks(lines: List<String>, maxChars: Int, keepBlank: Boolean): List<String> {
        val limit = maxOf(1, maxChars)
        val pieces = lines.filter { keepBlank || it.isNotEmpty() }.flatMap { if (it.length <= limit) listOf(it) else cut(it, limit) }
        val out = ArrayList<String>()
        var current = ""
        var started = false
        for (p in pieces) {
            // +1 for the line break
            if (started && current.length + 1 + p.length > limit) {
                out.add(current)
                current = p
            } else {
                current = if (started) current + "\n" + p else p
            }
            started = true
        }
        if (started) out.add(current)
        return if (keepBlank) out else out.filter { it.isNotBlank() }
    }

    /** One line longer than the limit: whole sentences while they fit, then whole words, then characters. */
    internal fun cut(line: String, limit: Int): List<String> {
        val out = ArrayList<String>()
        var current = ""
        fun flush() {
            val t = current.trim { it == ' ' || it == '\t' }
            if (t.isNotEmpty()) out.add(t)
            current = ""
        }
        for (sentence in sentences(line)) {
            if (current.length + sentence.length <= limit) { current += sentence; continue }
            flush()
            if (sentence.length <= limit) { current = sentence; continue }
            for (word in words(sentence)) {
                if (current.length + word.length <= limit) { current += word; continue }
                flush()
                if (word.length <= limit) { current = word; continue }
                var rest = word
                while (rest.length > limit) {
                    out.add(rest.take(limit))
                    rest = rest.drop(limit)
                }
                current = rest
            }
        }
        flush()
        return out
    }

    /** Sentences with the spaces after them, so joining them gives the line back. */
    private fun sentences(s: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        var ended = false
        for (ch in s) {
            if (ended && !ch.isWhitespace()) { out.add(current.toString()); current.clear(); ended = false }
            current.append(ch)
            if (ch in ".!?。！？") ended = true
        }
        if (current.isNotEmpty()) out.add(current.toString())
        return out
    }

    private fun words(s: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        for (ch in s) {
            current.append(ch)
            if (ch.isWhitespace()) { out.add(current.toString()); current.clear() }
        }
        if (current.isNotEmpty()) out.add(current.toString())
        return out
    }
}
