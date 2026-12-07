package net.euraika.notetaker.kit.store

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ln

// Search runs on FTS4, not the iPhone's FTS5: Android's SQLite (minSdk 29, SQLite 3.22) is guaranteed FTS3/4 but not
// FTS5. What changes:
// - The query: each typed word becomes an FTS4 phrase of its letters and digits (the rest of the word, quotes and
//   operators included, can never be read as syntax), the last one a prefix ("ban" finds "banana").
// - Ranking: FTS4 has no bm25(), so the same BM25 (k1 1.2, b 0.75) with the same column weights (title 10, My notes 5,
//   summary 3, transcript 1) is computed here from matchinfo('pcnalx').
// - Tokenizer: unicode61 with its default remove_diacritics=1 (the iPhone uses 2, which needs SQLite 3.27).
// - snippet() takes its arguments in FTS4's order; the markers and the 12-token window are the same.

data class SearchHit(
    val meetingId: String,
    val title: String,
    /** where the words were found (the first of title, My notes, summary, transcript that has them) */
    val field: Field,
    /** a few words around the match, from that field */
    val snippet: String,
    /** the matched words within [snippet], as UTF-16 index ranges (end exclusive), to show in bold */
    val highlights: List<IntRange>,
) {
    val id: String get() = meetingId

    enum class Field { Title, Mine, Summary, Transcript }
}

// Private-use characters mark matches, so nothing a person types can be taken for a marker.
private const val OPEN = ''
private const val CLOSE = ''
private val FIELDS = listOf(SearchHit.Field.Title, SearchHit.Field.Mine, SearchHit.Field.Summary, SearchHit.Field.Transcript)

/** Per FTS column: meeting_id (not indexed), title, mine, summary, transcript. */
private val WEIGHTS = doubleArrayOf(0.0, 10.0, 5.0, 3.0, 1.0)

/**
 * Meetings (not trashed) with every word of [query], best first. Words are matched as typed, so quotes and operators
 * like AND or NEAR( are just words; the last one can be unfinished ("ban" finds "banana").
 */
fun Store.search(query: String, limit: Int): List<SearchHit> {
    val match = ftsQuery(query) ?: return emptyList()
    if (limit <= 0) return emptyList()
    val snippets = (1..4).joinToString(", ") { "snippet(search, '$OPEN', '$CLOSE', '…', $it, 12)" }
    val rows = try {
        db.query(
            """
            SELECT search.meeting_id, m.title, matchinfo(search, 'pcnalx'), $snippets FROM search JOIN meetings m ON m.id = search.meeting_id
            WHERE search MATCH ? AND m.trashed_at IS NULL
            """.trimIndent(),
            listOf(SqlValue.Text(match)),
        )
    } catch (_: Exception) {
        return emptyList()
    }
    return rows.mapIndexed { i, r -> Triple(r, bm25(r[2]), i) }
        // best first; ties keep SQLite's order
        .sortedWith(compareByDescending<Triple<List<SqlValue>, Double, Int>> { it.second }.thenBy { it.third })
        .take(limit)
        .map { (r, _, _) ->
            val marked = (0 until 4).map { r[3 + it].string ?: "" }
            val i = marked.indexOfFirst { it.contains(OPEN) }.coerceAtLeast(0)
            val (snippet, highlights) = unmark(marked[i])
            SearchHit(r[0].string ?: "", r[1].string ?: "", FIELDS[i], snippet, highlights)
        }
}

/** Rebuilds the search row of each meeting from what is stored now. */
internal fun Store.reindex(ids: Set<String>) {
    for (id in ids) {
        db.exec("DELETE FROM search WHERE meeting_id = ?", listOf(SqlValue.Text(id)))
        val title = db.query("SELECT title FROM meetings WHERE id = ?", listOf(SqlValue.Text(id))).firstOrNull()?.get(0) ?: continue
        val notes = db.query("SELECT mine, summary FROM notes WHERE meeting_id = ?", listOf(SqlValue.Text(id))).firstOrNull()
        val transcript = db.query("SELECT text FROM segments WHERE meeting_id = ? ORDER BY idx", listOf(SqlValue.Text(id)))
            .mapNotNull { it[0].string }.joinToString("\n")
        db.exec(
            "INSERT INTO search (meeting_id, title, mine, summary, transcript) VALUES (?, ?, ?, ?, ?)",
            listOf(SqlValue.Text(id), title, notes?.get(0) ?: SqlValue.Null, notes?.get(1) ?: SqlValue.Null, SqlValue.Text(transcript)),
        )
    }
}

/**
 * Each word as an FTS4 phrase of its letters and digits (everything else is a space, as the unicode61 tokenizer reads
 * it), so nothing in it is read as syntax; the last is a prefix. Words with no letters or digits match nothing in the
 * index and are dropped. Null when nothing is left to look for.
 */
fun ftsQuery(query: String): String? {
    val words = query.split(Regex("\\s+"))
        .map { w -> w.map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").trim().replace(Regex(" +"), " ") }
        .filter { it.isNotEmpty() }
    if (words.isEmpty()) return null
    return words.mapIndexed { i, w -> "\"" + w + (if (i == words.size - 1) "*" else "") + "\"" }.joinToString(" ")
}

/**
 * BM25 over FTS4's matchinfo('pcnalx'): p phrases, c columns, n rows, a[c] average tokens, l[c] this row's tokens,
 * x[3*(i*c+j)] hits of phrase i in column j of this row, x[..+2] rows with a hit. Higher is better.
 */
private fun bm25(info: SqlValue): Double {
    val blob = (info as? SqlValue.Blob)?.value ?: return 0.0
    val b = ByteBuffer.wrap(blob).order(ByteOrder.nativeOrder())
    fun at(k: Int): Double = (b.getInt(k * 4).toLong() and 0xffffffffL).toDouble()
    val p = at(0).toInt()
    val c = at(1).toInt()
    val n = at(2)
    val aAt = 3
    val lAt = aAt + c
    val xAt = lAt + c
    if (blob.size < (xAt + 3 * p * c) * 4) return 0.0
    val k1 = 1.2
    val bb = 0.75
    var score = 0.0
    for (i in 0 until p) for (j in 0 until c) {
        val weight = WEIGHTS.getOrElse(j) { 1.0 }
        val tf = at(xAt + 3 * (i * c + j))
        if (weight == 0.0 || tf <= 0) continue
        val docsWithHit = at(xAt + 3 * (i * c + j) + 2)
        var idf = ln((n - docsWithHit + 0.5) / (docsWithHit + 0.5))
        if (idf <= 0) idf = 1e-6
        val avg = at(aAt + j).coerceAtLeast(1.0)
        val len = at(lAt + j)
        score += weight * idf * (tf * (k1 + 1)) / (tf + k1 * (1 - bb + bb * len / avg))
    }
    return score
}

/** Takes the match markers out, keeping where they were (UTF-16 offsets into the plain text). */
private fun unmark(marked: String): Pair<String, List<IntRange>> {
    val plain = StringBuilder()
    var start: Int? = null
    val spans = ArrayList<IntRange>()
    for (ch in marked) {
        when {
            ch == OPEN -> start = plain.length
            ch == CLOSE && start != null -> { spans.add(start until plain.length); start = null }
            else -> plain.append(ch)
        }
    }
    return plain.toString() to spans
}
