package net.euraika.notetaker.kit.ask

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.euraika.notetaker.kit.store.Meeting
import net.euraika.notetaker.kit.store.Store
import net.euraika.notetaker.kit.store.search
import net.euraika.notetaker.kit.summary.Chunker
import net.euraika.notetaker.kit.sync.AskScope
import net.euraika.notetaker.kit.sync.RemoteAnswer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A piece of a meeting the answer can use and cite: a part of its transcript (atMs: where it starts) or its notes (atMs null). */
data class AskPassage(
    val meetingId: String,
    val title: String,
    val startedAt: Long,
    val atMs: Int?,
    val text: String,
)

/** What a [n] in an answer points at. */
@Serializable
data class AskSource(
    val n: Int,
    val meetingId: String,
    val title: String,
    /** where in the meeting; null for its notes */
    val atMs: Int? = null,
    val excerpt: String,
) {
    val id: Int get() = n
}

/** An answer across meetings, its citations numbered 1, 2… in the order they first show, each matching a source. */
@Serializable
data class AskAnswer(val text: String, val sources: List<AskSource>, val by: By) {
    @Serializable
    enum class By { @SerialName("phone") Phone, @SerialName("computer") Computer }

    companion object {
        /**
         * The computer's answer. Each source carries the number its citations use. An older desktop sent them
         * without: then, when it sent fewer than the answer's biggest number, the nth smallest number cited is the nth
         * source.
         */
        fun fromRemote(r: RemoteAnswer): AskAnswer {
            if (r.sources.all { it.n != null }) {
                val byNumber = HashMap<Int, Int>()
                r.sources.forEachIndexed { i, s -> byNumber.putIfAbsent(s.n!!, i) }
                val (text, sources) = renumber(r.answer) { n ->
                    val i = byNumber[n] ?: return@renumber null
                    val s = r.sources[i]
                    Cited(i, s.meetingId, s.title, s.atMs, s.text)
                }
                return AskAnswer(text, sources, By.Computer)
            }
            val cited = citedNumbers(r.answer).toSortedSet().toList()
            val all = (cited.lastOrNull() ?: 0) <= r.sources.size
            val place: Map<Int, Int> = if (all) emptyMap() else cited.withIndex().associate { (i, n) -> n to i }
            val (text, sources) = renumber(r.answer) { n ->
                val i = (if (all) n - 1 else place[n]) ?: return@renumber null
                if (i < 0 || i >= r.sources.size) return@renumber null
                val s = r.sources[i]
                Cited(i, s.meetingId, s.title, s.atMs, s.text)
            }
            return AskAnswer(text, sources, By.Computer)
        }
    }
}

/**
 * Ask's retrieval and citations, without a model: the best-matching passages from the Store, the prompt a small
 * on-device model would read, and an answer's [n] citations mapped back to meetings. Like desktop's Ask
 * (app/src/main/library), with search in place of its embeddings. (The iPhone's call into Apple's model is not ported:
 * on Android, answers come from the computer.)
 */
object LocalAsk {
    /** what the prompt may take of the model's context, leaving room for the answer */
    const val TOKEN_BUDGET = 3500

    /** a cautious guess for English */
    const val CHARS_PER_TOKEN = 4
    internal const val PART_CHARS = 1000
    internal const val NOTES_CHARS = 1500
    internal const val MAX_MEETINGS = 8
    internal const val MAX_PASSAGES = 14

    // MARK: - Finding passages

    /**
     * The passages that best match the question, best first. With nothing matching (or no words to look for), the
     * newest meetings in scope, so "how was this week?" still has something to go on.
     */
    fun passages(question: String, scope: AskScope?, store: Store): List<AskPassage> {
        val allowed = allowedMeetings(scope, store)
        val terms = searchTerms(question)
        // a meeting scores for each word of the question found in it, more for a better match
        val score = HashMap<String, Double>()
        for (query in listOf(question) + terms) {
            store.search(query, 30).forEachIndexed { rank, hit ->
                if (hit.meetingId in allowed) score[hit.meetingId] = (score[hit.meetingId] ?: 0.0) + 1 + 0.5 / (rank + 1)
            }
        }
        val byRecency = store.meetings().filter { it.id in allowed }
        val found = byRecency.filter { score[it.id] != null }.sortedByDescending { score[it.id]!! }.take(MAX_MEETINGS)
        if (found.isEmpty()) return recent(byRecency.take(4), store)

        class Ranked(val passage: AskPassage, val score: Double, val meeting: Int)
        val ranked = ArrayList<Ranked>()
        found.forEachIndexed { rank, m ->
            for (p in meetingPassages(m, store)) {
                var s = matchScore(p.text, terms)
                // a meeting's notes are its overview: worth reading for the best few meetings even without the words
                if (p.atMs == null && rank < 3) s += 0.5 + matchScore(m.title, terms)
                if (s > 0) ranked.add(Ranked(p, s, rank))
            }
        }
        if (ranked.isEmpty()) return recent(found, store)
        return ranked.sortedWith(
            compareByDescending<Ranked> { it.score }.thenBy { it.meeting }.thenBy { it.passage.atMs ?: -1 },
        ).take(MAX_PASSAGES).map { it.passage }
    }

    private fun allowedMeetings(scope: AskScope?, store: Store): Set<String> {
        val ids = store.meetings(folder = scope?.folderId).map { it.id }.toMutableSet()
        scope?.meetingIds?.let { ids.retainAll(it.toSet()) }
        return ids
    }

    /** Newest first: each meeting's notes (or, without notes, the start of what was said), then the rest of them. */
    private fun recent(meetings: List<Meeting>, store: Store): List<AskPassage> {
        val each = meetings.map { meetingPassages(it, store) }
        return (each.mapNotNull { it.firstOrNull() } + each.flatMap { it.drop(1) }).take(MAX_PASSAGES)
    }

    /** The notes (summary and My notes) as one passage, and the transcript in parts of about a thousand characters. */
    fun meetingPassages(m: Meeting, store: Store): List<AskPassage> {
        val out = ArrayList<AskPassage>()
        val notes = store.notes(m.id)
        val summary = notes?.summary?.trim() ?: ""
        val mine = notes?.mine?.trim() ?: ""
        val notesText = listOf(summary, if (mine.isEmpty()) "" else "Their own notes:\n$mine").filter { it.isNotEmpty() }.joinToString("\n")
        if (notesText.isNotEmpty()) out.add(AskPassage(m.id, m.title, m.startedAt, null, notesText.take(NOTES_CHARS)))
        var text = ""
        var start: Int? = null
        fun flush() {
            val s = start
            if (s != null && text.isNotEmpty()) out.add(AskPassage(m.id, m.title, m.startedAt, s, text))
            text = ""; start = null
        }
        for (seg in store.segments(m.id)) {
            val line = Chunker.line(seg) ?: continue
            if (text.isNotEmpty() && text.length + 1 + line.length > PART_CHARS) flush()
            if (start == null) start = seg.startMs
            text = if (text.isEmpty()) line.take(PART_CHARS) else text + "\n" + line
        }
        flush()
        return out
    }

    /** The question's words worth looking for, each cut to its stem so "budgets" finds "budget" (search matches a word's start). */
    fun searchTerms(question: String): List<String> {
        val words = question.lowercase().split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        for (w in words) {
            if (w in STOP_WORDS || !(w.length > 2 || w.all { it.isDigit() })) continue
            val stem = stem(w)
            if (stem !in out) out.add(stem)
        }
        return out
    }

    private fun stem(w: String): String {
        if (w.length <= 4) return w
        for (suffix in listOf("ing", "ed", "es", "s")) {
            if (w.endsWith(suffix) && w.length - suffix.length >= 4) return w.dropLast(suffix.length)
        }
        return w
    }

    /** two points for each word found, plus one for each further time it shows (up to three) */
    private fun matchScore(text: String, terms: List<String>): Double {
        val lower = text.lowercase()
        return terms.sumOf { t ->
            val n = occurrences(lower, t)
            if (n > 0) 2.0 + minOf(n - 1, 3) else 0.0
        }
    }

    private fun occurrences(s: String, t: String): Int {
        if (t.isEmpty()) return 0
        var n = 0
        var at = s.indexOf(t)
        while (at >= 0) { n += 1; at = s.indexOf(t, at + t.length) }
        return n
    }

    val STOP_WORDS: Set<String> = setOf(
        "the", "and", "for", "are", "was", "were", "what", "when", "where", "who", "whom", "why", "how", "did", "does",
        "do", "has", "have", "had", "that", "this", "these", "those", "with", "about", "from", "into", "our", "your", "you",
        "they", "them", "their", "there", "then", "than", "can", "could", "would", "should", "will", "shall", "any", "all",
        "some", "tell", "said", "say", "says", "talk", "talked", "meeting", "meetings", "which", "been", "being", "its",
        "it's", "is", "be", "of", "to", "in", "on", "at", "by", "or", "an", "a", "we", "us", "me", "my", "i", "not", "but",
        "so", "if", "out", "up", "get", "got", "give", "please", "show", "know", "anything", "something", "ever", "last",
    )

    // MARK: - The prompt (for an on-device model, should the app get one)

    /**
     * The passages that fit in the prompt, taken best first, then grouped meeting by meeting (its notes, then its
     * parts in the order they were said) as the model reads them. A [n] in the answer is the nth of these.
     */
    fun fitting(ranked: List<AskPassage>, question: String, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): List<AskPassage> {
        val limit = TOKEN_BUDGET * CHARS_PER_TOKEN
        var kept = ArrayList<AskPassage>()
        for (p in ranked) {
            if (render(question, byMeeting(kept + p), nowMs, zone).length <= limit) kept.add(p)
        }
        // the best passage alone too long (a huge notes field): its start, so there's always something to read
        if (kept.isEmpty() && ranked.isNotEmpty()) {
            val room = limit - render(question, emptyList(), nowMs, zone).length - 200
            if (room > 200) kept = arrayListOf(ranked[0].copy(text = ranked[0].text.take(room)))
        }
        return byMeeting(kept)
    }

    fun prompt(question: String, passages: List<AskPassage>, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        render(question, fitting(passages, question, nowMs, zone), nowMs, zone)

    private fun byMeeting(items: List<AskPassage>): List<AskPassage> {
        val groups = LinkedHashMap<String, MutableList<AskPassage>>()
        for (p in items) groups.getOrPut(p.meetingId) { ArrayList() }.add(p)
        return groups.values.flatMap { g -> g.sortedBy { it.atMs ?: -1 } }
    }

    // Desktop's libraryHead (app/src/main/library/prompt.ts), shortened for a small model. Prompts go to the model, so
    // they are never translated.
    internal val HEAD = listOf(
        "You answer questions about the person's own meetings. Below are parts of their meetings found for the question, grouped by meeting, each numbered like [1]: pieces of transcripts, or the notes written after a meeting. In a transcript, \"You\" is the person asking.",
        "",
        "How to answer:",
        "- Answer in the language the question is written in.",
        "- Use only what is in the sources. Never make anything up.",
        "- Say the sources don't hold the answer (in one sentence, with no numbers) only when nothing in them is about the question.",
        "- After each fact, put the number of the source it came from in square brackets, like [2]. Use only the numbers given.",
        "- Be brief and direct: a sentence or two, or short \"- \" bullets for a list. **Bold** only the key facts. No headings, no introduction, no closing line.",
        "- Use a person's name only when the sources say it.",
        "",
        "<sources>",
    ).joinToString("\n")

    private fun render(question: String, passages: List<AskPassage>, nowMs: Long, zone: ZoneId): String {
        val parts = passages.mapIndexed { k, p ->
            val heading = if (k == 0 || passages[k - 1].meetingId != p.meetingId)
                "Meeting: ${p.title.ifEmpty { "Untitled" }} · ${day(p.startedAt, zone)}\n" else ""
            val label = p.atMs?.let { "${clock(it)} into the meeting" } ?: "the meeting notes"
            "$heading[${k + 1}] $label\n${p.text}"
        }
        val meetings = passages.map { it.meetingId }.toSet().size
        val sources = if (passages.isEmpty()) "No meetings matched this question."
        else "These come from $meetings ${if (meetings == 1) "meeting" else "meetings"}.\n\n" + parts.joinToString("\n\n")
        return listOf(HEAD, sources, "</sources>", "", "Today is ${day(nowMs, zone)}.",
            "Answer the question below from the sources, with their numbers like [1].", "",
            "<question>", question.trim().take(1000), "</question>").joinToString("\n")
    }

    private val DAY = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.US)
    private fun day(ms: Long, zone: ZoneId): String = DAY.format(Instant.ofEpochMilli(ms).atZone(zone))

    /** 4:05, or 1:02:03 an hour in */
    internal fun clock(ms: Int): String {
        val s = maxOf(0, ms / 1000)
        return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }

    // MARK: - Answers

    /** A model's answer with its citations mapped to the passages it was given. Numbers it made up are dropped. */
    fun answer(raw: String, passages: List<AskPassage>, by: AskAnswer.By): AskAnswer {
        val (text, sources) = renumber(raw) { n ->
            if (n < 1 || n > passages.size) return@renumber null
            val p = passages[n - 1]
            Cited(n, p.meetingId, p.title, p.atMs, p.text)
        }
        return AskAnswer(text, sources, by)
    }
}

// MARK: - Citations

internal class Cited(val key: Int, val meetingId: String, val title: String, val atMs: Int?, val excerpt: String)

private val CITATION = Regex("\\[(\\d+(?:\\s*,\\s*\\d+)*)]")

private fun numbers(inner: String): List<Int> = inner.split(",").mapNotNull { it.trim().toIntOrNull() }

internal fun citedNumbers(text: String): List<Int> = CITATION.findAll(text).flatMap { numbers(it.groupValues[1]) }.toList()

/** Each [n] numbered again 1, 2… in the order first cited, with a source for each; numbers [lookup] doesn't know go. */
internal fun renumber(raw: String, lookup: (Int) -> Cited?): Pair<String, List<AskSource>> {
    val sources = ArrayList<AskSource>()
    val newNumber = HashMap<Int, Int>()
    var text = CITATION.replace(raw) { m ->
        val kept = ArrayList<Int>()
        for (n in numbers(m.groupValues[1])) {
            val c = lookup(n) ?: continue
            val k = newNumber[c.key] ?: (sources.size + 1).also {
                newNumber[c.key] = it
                sources.add(AskSource(it, c.meetingId, c.title, c.atMs, c.excerpt))
            }
            if (k !in kept) kept.add(k)
        }
        if (kept.isEmpty()) "" else "[" + kept.joinToString(", ") + "]"
    }
    text = text.replace(Regex(" +([.,;:!?])"), "$1").replace(Regex("[ \\t]{2,}"), " ").trim()
    return text to sources
}
