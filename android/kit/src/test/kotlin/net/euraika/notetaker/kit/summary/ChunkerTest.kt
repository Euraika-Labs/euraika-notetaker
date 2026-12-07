package net.euraika.notetaker.kit.summary

import net.euraika.notetaker.kit.store.Segment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private fun seg(i: Int, text: String, speaker: String? = null) = Segment(i, i * 1000, i * 1000 + 900, speaker, text)

/** whitespace-insensitive, so a cut between words still counts as the same text */
private fun words(s: String) = s.split(Regex("\\s+")).filter { it.isNotEmpty() }

class ChunkerTest {
    @Test fun shortTranscriptIsOneChunk() {
        assertEquals(listOf("We ship on Thursday.\nMaya writes the post."),
            Chunker.chunks(listOf(seg(0, "We ship on Thursday."), seg(1, "Maya writes the post."))))
    }

    @Test fun nothingSaidIsNoChunks() {
        assertTrue(Chunker.chunks(emptyList<Segment>()).isEmpty())
        assertTrue(Chunker.chunks(listOf(seg(0, "  "), seg(1, "\n"))).isEmpty())
    }

    @Test fun splitsOnLineBoundariesUnderTheLimit() {
        val segments = (0 until 200).map { seg(it, "Line $it about the launch plan and the budget for next quarter.") }
        val lines = segments.map { it.text }
        val chunks = Chunker.chunks(segments, maxChars = 500)
        assertTrue(chunks.size > 1)
        for (c in chunks) {
            assertTrue(c.length <= 500)
            // only whole lines
            for (line in c.split("\n")) assertTrue(line in lines)
        }
        // nothing dropped, nothing repeated, in order
        assertEquals(lines.joinToString("\n"), chunks.joinToString("\n"))
    }

    @Test fun aLongLineIsCutBetweenSentencesThenWords() {
        val long = "This is one sentence about the roadmap. ".repeat(40).trim()
        val chunks = Chunker.chunks(listOf(seg(0, "Hello."), seg(1, long), seg(2, "Bye.")), maxChars = 300)
        for (c in chunks) assertTrue(c.length <= 300)
        assertEquals(words("Hello. $long Bye."), words(chunks.joinToString(" ")))
        // cut after a full stop, not mid-sentence
        assertTrue(chunks.dropLast(1).all { it.endsWith(".") })
    }

    @Test fun aSentenceLongerThanTheLimitIsCutBetweenWords() {
        val sentence = (0 until 100).joinToString(" ") { "word$it" } + "."
        val chunks = Chunker.chunks(listOf(seg(0, sentence)), maxChars = 50)
        for (c in chunks) assertTrue(c.length <= 50)
        assertEquals(words(sentence), words(chunks.joinToString(" ")))
    }

    @Test fun textWithNoSpacesIsCutHardAndKeptWhole() {
        val blob = "あいうえお".repeat(100)
        val chunks = Chunker.chunks(listOf(seg(0, blob)), maxChars = 120)
        for (c in chunks) assertTrue(c.length <= 120)
        assertEquals(blob, chunks.joinToString(""))
    }

    @Test fun speakersAreNamedOnTheirLines() {
        assertEquals(listOf("You: Hi.\nLeo: Hello.\nHey."),
            Chunker.chunks(listOf(seg(0, "Hi.", speaker = "me"), seg(1, "Hello.", speaker = "Leo"), seg(2, "Hey."))))
    }

    @Test fun plainTextChunksTheSameWay() {
        val text = (0 until 50).joinToString("\n") { "### Topic $it\n- a point about it" }
        val chunks = Chunker.chunks(text, maxChars = 200)
        for (c in chunks) assertTrue(c.length <= 200)
        assertEquals(text, chunks.joinToString("\n"))
    }
}
