package net.euraika.notetaker.kit.recording

import net.euraika.notetaker.kit.store.LocalRecording
import net.euraika.notetaker.kit.text.ShareExport
import java.text.BreakIterator

/** A single-microphone recording has one incoming side, even when several people speak. */
data class RoomBubble(
    val id: Int,
    val startMs: Int,
    val showsTime: Boolean,
    val text: String = "",
    val liveText: String = "",
    internal val endMs: Int,
) {
    companion object {
        fun group(lines: List<LocalRecording.Line>): List<RoomBubble> {
            val out = ArrayList<RoomBubble>()
            for (l in lines) append(l, live = false, bubbles = out)
            return out
        }

        fun append(line: LocalRecording.Line, live: Boolean = false, bubbles: MutableList<RoomBubble>) {
            val words = line.text.trim()
            if (words.isEmpty()) return
            val gap = bubbles.lastOrNull()?.let { line.startMs.toLong() - it.endMs } ?: Long.MAX_VALUE
            if (gap >= LiveTranscript.NEW_LINE_AFTER_MS) {
                bubbles.add(RoomBubble(bubbles.size, line.startMs, gap >= ShareExport.NEW_TURN_AFTER_MS, endMs = line.endMs))
            }
            val i = bubbles.size - 1
            val b = bubbles[i]
            bubbles[i] = if (live) b.copy(endMs = line.endMs, liveText = words)
            else b.copy(endMs = line.endMs, text = if (b.text.isEmpty()) words else b.text + " " + words)
        }
    }
}

/** A recognizer can correct a word in place or drop a prefix that just became final. */
class LiveWordArrivals {
    data class Word(val text: String, val arrivedMs: Long)

    var words: List<Word> = emptyList()
        private set

    fun update(text: String, atMs: Long) {
        if (text.isEmpty()) { words = emptyList(); return }
        val starts = wordStarts(text)
        if (starts.isEmpty()) starts.add(0) else starts[0] = 0
        val ends = starts.drop(1) + text.length
        val parts = starts.indices.map { text.substring(starts[it], ends[it]) }
        val next = parts.map { it.trim() }
        val old = words.map { it.text.trim() }
        var offset = 0
        var best = 0
        for (i in old.indices) {
            if (old[i] != next.first()) continue
            var n = 1
            while (i + n < old.size && n < next.size && old[i + n] == next[n]) n += 1
            if (n >= best) { best = n; offset = i }
        }
        val before = words
        words = parts.mapIndexed { i, part ->
            Word(part, if (i + offset < before.size) before[i + offset].arrivedMs else atMs)
        }
    }

    /** Where each word starts (by the platform's word breaks): a run with a letter, digit or ideograph in it. */
    private fun wordStarts(text: String): MutableList<Int> {
        val it = BreakIterator.getWordInstance()
        it.setText(text)
        val out = ArrayList<Int>()
        var start = it.first()
        var end = it.next()
        while (end != BreakIterator.DONE) {
            if (text.substring(start, end).any { c -> c.isLetterOrDigit() }) out.add(start)
            start = end
            end = it.next()
        }
        return out
    }
}
