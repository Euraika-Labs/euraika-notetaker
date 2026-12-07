package net.euraika.notetaker.kit.ask

import net.euraika.notetaker.kit.store.Segment

/**
 * Where in the transcript an answer's claim was said, for a source that is a meeting's notes: the notes have no
 * moment of their own, so tapping one opens the transcript at the line that says the same thing.
 */
object CitedMoment {
    private val LIST_MARK = Regex("^([-*]|\\d+\\.)\\s+")
    private val SENTENCE_END = Regex("([.!?])\\s+")
    private val CITATIONS = Regex("\\[\\d+(?:\\s*,\\s*\\d+)*]")
    private val SPACE_BEFORE_MARK = Regex("\\s+([.,;:!?])")

    /** The answer's sentences that cite [n], without their citations or bold marks. */
    fun claim(n: Int, answer: String): String {
        val lines = answer.split("\n").map { it.trimSpaces().replace(LIST_MARK, "") }
        // a sentence ends at . ! or ? and the space after it
        val sentences = lines.flatMap { it.replace(SENTENCE_END, "$1\n").split("\n") }
        return sentences.filter { n in citedNumbers(it) }.map(::plain).filter { it.isNotEmpty() }.joinToString(" ")
    }

    private fun plain(sentence: String): String =
        sentence.replace(CITATIONS, "").replace("**", "").replace(SPACE_BEFORE_MARK, "$1").trimSpaces()

    /**
     * The start of the line sharing the most of the claim's words, its neighbours breaking ties. Null when no line and
     * its neighbours share at least two of them: a guess that far off would be worse than the notes.
     */
    fun atMs(claim: String, segments: List<Segment>): Int? {
        val terms = LocalAsk.searchTerms(claim)
        if (terms.size < 2) return null
        val found = segments.map { s -> val lower = s.text.lowercase(); terms.filter { lower.contains(it) }.toSet() }
        var bestI = -1
        var bestScore = 0.0
        for (i in found.indices) {
            if (found[i].isEmpty()) continue
            val around = ((if (i > 0) found[i - 1] else emptySet()) + (if (i + 1 < found.size) found[i + 1] else emptySet())) - found[i]
            if (found[i].size + around.size < 2) continue
            val score = found[i].size + 0.5 * around.size
            if (score > bestScore) { bestScore = score; bestI = i }
        }
        return if (bestI >= 0) segments[bestI].startMs else null
    }

    private fun String.trimSpaces(): String = trim { it == ' ' || it == '\t' || Character.getType(it) == Character.SPACE_SEPARATOR.toInt() }
}
