package net.euraika.notetaker.kit.ask

import net.euraika.notetaker.kit.store.Segment
import net.euraika.notetaker.kit.store.Store
import net.euraika.notetaker.kit.store.changes
import net.euraika.notetaker.kit.store.tempStore
import net.euraika.notetaker.kit.sync.AskScope
import net.euraika.notetaker.kit.sync.RemoteAnswer
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun meeting(id: String, title: String, at: Double, summary: String? = null, mine: String = "", lines: List<String> = emptyList()): String {
    val notes = summary?.let { """,{"entity":"notes","id":"$id","record":{"meetingId":"$id","mine":"$mine","summary":"$it","mineHash":"h"}}""" } ?: ""
    val segs = lines.mapIndexed { i, t -> """{"startMs":${i * 60000},"endMs":${i * 60000 + 50000},"speaker":null,"text":"$t"}""" }.joinToString(",")
    return """{"entity":"meeting","id":"$id","record":{"id":"$id","title":"$title","startedAt":$at,"endedAt":null,"attendees":[],"app":null,"trashedAt":null,"language":null}}""" +
        notes +
        (if (lines.isEmpty()) "" else """,{"entity":"segments","id":"$id","record":{"meetingId":"$id","segments":[$segs]}}""")
}

private fun library(): Store {
    val store = tempStore()
    val day = 86_400_000.0
    store.apply(changes("[" + listOf(
        meeting("acme", "Acme renewal", 10 * day, summary = "## Pricing\\n- Acme pays 40 dollars a seat", lines = listOf(
            "Hello everyone, thanks for joining.",
            "Acme wants a discount on the renewal budgets.",
            "We agreed on forty dollars a seat for the renewal.",
        )),
        meeting("hire", "Hiring plan", 20 * day, summary = "## Roles\\n- Two engineers in March", lines = listOf("We need two engineers by March.")),
        meeting("lunch", "Team lunch", 30 * day, lines = listOf("The tacos were great.")),
        """{"entity":"folder","id":"f1","record":{"id":"f1","name":"Sales","createdAt":1}}""",
        """{"entity":"folderMembers","id":"f1","record":{"folderId":"f1","meetingIds":["acme"]}}""",
    ).joinToString(",") + "]"), cursor = 9)
    return store
}

class LocalAskTest {
    @Test fun picksThePassagesThatMatchTheQuestionNotEveryWord() {
        // "budget" is a word of the question, not every word: the meeting is still found, with its transcript part
        val passages = LocalAsk.passages("What did we decide about the Acme budget?", null, library())
        assertEquals("acme", passages.firstOrNull()?.meetingId)
        assertTrue(passages.any { it.meetingId == "acme" && it.atMs == 0 && it.text.contains("renewal budgets") })
        assertFalse(passages.any { it.meetingId == "lunch" })
    }

    @Test fun keepsToTheScope() {
        val store = library()
        assertFalse(LocalAsk.passages("engineers", AskScope(folderId = "f1"), store).any { it.meetingId == "hire" })
        assertEquals(setOf("hire"), LocalAsk.passages("engineers", AskScope(meetingIds = listOf("hire")), store).map { it.meetingId }.toSet())
    }

    @Test fun withNothingMatchingItReadsTheNewestMeetingsInScope() {
        val passages = LocalAsk.passages("How was this week?", null, library())
        assertTrue(passages.isNotEmpty())
        // newest first
        assertEquals("lunch", passages.first().meetingId)
        assertEquals("acme", LocalAsk.passages("zzz qqq", AskScope(meetingIds = listOf("acme")), library()).firstOrNull()?.meetingId)
    }

    @Test fun thePromptNumbersTheSourcesAndStaysWithinBudget() {
        val long = (0 until 200).map { "Line $it about the Acme renewal budget and the price per seat." }
        val store = tempStore()
        store.apply(changes("[" + meeting("big", "Acme renewal", 1.0, summary = "Notes", lines = long) + "]"), cursor = 1)
        val passages = LocalAsk.passages("Acme budget", null, store)
        val prompt = LocalAsk.prompt("Acme budget?", passages, 0, ZoneOffset.UTC)
        assertTrue(prompt.length <= LocalAsk.TOKEN_BUDGET * LocalAsk.CHARS_PER_TOKEN)
        assertTrue(prompt.contains("[1] "))
        assertTrue(prompt.contains("Meeting: Acme renewal"))
        assertTrue(prompt.endsWith("<question>\nAcme budget?\n</question>"))
        assertTrue(prompt.contains("Today is Thursday, January 1, 1970."))
        // what made it into the prompt is what the citations point at
        val used = LocalAsk.fitting(passages, "Acme budget?", 0, ZoneOffset.UTC)
        assertTrue(used.size < passages.size || prompt.contains("[${passages.size}] "))
        assertTrue(prompt.contains("[${used.size}] "))
        assertFalse(prompt.contains("[${used.size + 1}] "))
    }

    @Test fun citationsMapToMeetingsAndMadeUpNumbersGo() {
        val passages = listOf(
            AskPassage("a", "Acme", 0, null, "notes"),
            AskPassage("a", "Acme", 0, 60000, "forty dollars"),
            AskPassage("b", "Hiring", 0, 0, "engineers"),
        )
        val a = LocalAsk.answer("Acme pays **40 dollars** a seat [2][9]. Two engineers join [3, 2] .", passages, AskAnswer.By.Phone)
        // renumbered in the order they're first cited; [9] was never given out
        assertEquals("Acme pays **40 dollars** a seat [1]. Two engineers join [2, 1].", a.text)
        assertEquals(listOf(1, 2), a.sources.map { it.n })
        assertEquals(listOf("a", "b"), a.sources.map { it.meetingId })
        assertEquals(60000, a.sources[0].atMs)
        assertEquals(AskAnswer.By.Phone, a.by)
        val none = LocalAsk.answer("Nothing in your meetings says [7].", passages, AskAnswer.By.Phone)
        assertEquals("Nothing in your meetings says.", none.text)
        assertTrue(none.sources.isEmpty())
    }

    @Test fun theComputersSourcesLineUpWithItsNumbers() {
        // the computer keeps only the sources it cited, in number order: [2] and [5] are its two sources
        val r = RemoteAnswer("Forty dollars [5]. Two engineers [2].", listOf(
            RemoteAnswer.Source(meetingId = "hire", title = "Hiring", atMs = 0, text = "engineers"),
            RemoteAnswer.Source(meetingId = "acme", title = "Acme", atMs = 60000, text = "forty"),
        ))
        val a = AskAnswer.fromRemote(r)
        assertEquals(AskAnswer.By.Computer, a.by)
        assertEquals("Forty dollars [1]. Two engineers [2].", a.text)
        assertEquals(listOf("acme", "hire"), a.sources.map { it.meetingId })
        // all of them sent: the numbers are their places
        val all = AskAnswer.fromRemote(RemoteAnswer("Engineers [1].", r.sources))
        assertEquals(listOf("hire"), all.sources.map { it.meetingId })
    }

    @Test fun theComputersSourceNumbersAreUsedWhenItSendsThem() {
        // the numbers say which is which, not their places: [7] is made up, though there is a third source
        val r = RemoteAnswer("Forty dollars [5]. Two engineers [2]. Made up [7].", listOf(
            RemoteAnswer.Source(n = 2, meetingId = "hire", title = "Hiring", atMs = 0, text = "engineers"),
            RemoteAnswer.Source(n = 5, meetingId = "acme", title = "Acme", atMs = 60000, text = "forty"),
            RemoteAnswer.Source(n = 6, meetingId = "lunch", title = "Lunch", atMs = null, text = "soup"),
        ))
        val a = AskAnswer.fromRemote(r)
        assertEquals("Forty dollars [1]. Two engineers [2]. Made up.", a.text)
        assertEquals(listOf("acme", "hire"), a.sources.map { it.meetingId })
    }

    @Test fun searchTermsDropStopWordsAndStem() {
        assertEquals(listOf("acme", "budget"), LocalAsk.searchTerms("What did we decide about the Acme budgets?").filter { it != "decide" })
        assertEquals(listOf("42"), LocalAsk.searchTerms("is it 42"))
    }
}

private fun line(i: Int, text: String) = Segment(i, i * 30_000, i * 30_000 + 25_000, null, text)

class CitedMomentTest {
    @Test fun theClaimIsTheSentencesThatCiteTheNumber() {
        val answer = "Acme pays **40 dollars a seat** [1]. Two engineers start in March [2].\n- The renewal is due in May [1, 2]"
        assertEquals("Acme pays 40 dollars a seat. The renewal is due in May", CitedMoment.claim(1, answer))
        assertEquals("Two engineers start in March. The renewal is due in May", CitedMoment.claim(2, answer))
        assertEquals("", CitedMoment.claim(3, answer))
    }

    @Test fun findsWhereTheClaimWasSaid() {
        val lines = listOf(
            line(0, "Hello everyone, thanks for joining."),
            line(1, "Let's talk about the hiring plan first."),
            line(2, "Acme asked for a discount on the renewal."),
            line(3, "We agreed on forty dollars a seat for Acme."),
            line(4, "Great, see you next week."),
        )
        assertEquals(90_000, CitedMoment.atMs("Acme pays forty dollars a seat for the renewal", lines))
    }

    @Test fun nothingWhenTheTranscriptDoesNotSayIt() {
        val lines = listOf(line(0, "Hello everyone."), line(1, "The tacos were great."))
        assertNull(CitedMoment.atMs("Acme pays forty dollars a seat", lines))
        assertNull(CitedMoment.atMs("Acme pays forty dollars a seat", emptyList()))
        assertNull(CitedMoment.atMs("", lines))
    }

    @Test fun oneSharedWordIsNotEnough() {
        assertNull(CitedMoment.atMs("Acme pays forty dollars a seat", listOf(line(0, "Acme called."), line(1, "Lunch was late."))))
    }
}
