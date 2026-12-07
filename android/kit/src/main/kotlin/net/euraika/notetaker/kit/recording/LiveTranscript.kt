package net.euraika.notetaker.kit.recording

import net.euraika.notetaker.kit.store.LocalRecording

/**
 * The transcript as it is heard. The recogniser sends text that is still changing (volatile) and then settles it in
 * short phrases; phrases of one sentence are joined into a line, so the transcript reads like desktop's.
 */
class LiveTranscript {
    private val _lines = ArrayList<LocalRecording.Line>()
    val lines: List<LocalRecording.Line> get() = _lines.toList()

    /** what is being heard now; it may still change */
    var volatile: String = ""
        private set
    private var volatileStart = 0
    private var volatileEnd = 0
    private var recognizerOffsetMs = 0

    /** A new language starts its own clock at zero. Keep the last words and continue on the recording's timeline. */
    fun restart(offsetMs: Int) {
        val kept = settled
        _lines.clear()
        _lines.addAll(kept)
        volatile = ""
        recognizerOffsetMs = offsetMs
    }

    fun update(text: String, startMs: Int, endMs: Int, isFinal: Boolean) {
        val start0 = recognizerOffsetMs + startMs
        val end0 = recognizerOffsetMs + endMs
        val t = text.trim().replace(Regex("\\s+"), " ")
        if (!isFinal) {
            volatile = t; volatileStart = start0; volatileEnd = end0
            return
        }
        volatile = ""
        if (t.isEmpty()) return
        // a recogniser started again can report a start before the last end
        val start = maxOf(start0, _lines.lastOrNull()?.endMs ?: 0)
        val end = maxOf(end0, start)
        val last = _lines.lastOrNull()
        if (last != null && last.startMs >= recognizerOffsetMs && joins(last, t, start)) {
            _lines[_lines.size - 1] = last.copy(text = last.text + " " + t, endMs = end)
        } else {
            _lines.add(LocalRecording.Line(start, end, t))
        }
    }

    /** Everything heard, the still-changing words too: what is saved if the recording stops now. */
    val settled: List<LocalRecording.Line>
        get() = pendingLine?.let { _lines + it } ?: lines

    val pendingLine: LocalRecording.Line?
        get() {
            if (volatile.isEmpty()) return null
            val start = maxOf(volatileStart, _lines.lastOrNull()?.endMs ?: 0)
            return LocalRecording.Line(start, maxOf(volatileEnd, start), volatile)
        }

    private fun joins(last: LocalRecording.Line, next: String, start: Int): Boolean {
        if (start - last.endMs >= NEW_LINE_AFTER_MS) return false
        // a finished sentence ends its line
        val ended = last.text.lastOrNull()?.let { it in ".!?。！？" } ?: false
        return !ended && last.text.length + 1 + next.length <= MAX_LINE + 60
    }

    companion object {
        /** a line is closed at a sentence end past this many characters, so a long run doesn't become one wall of text */
        const val MAX_LINE = 280

        /** Keep the bubble boundary when the recognizer turns a partial phrase into a saved line. */
        const val NEW_LINE_AFTER_MS = 1500
    }
}
