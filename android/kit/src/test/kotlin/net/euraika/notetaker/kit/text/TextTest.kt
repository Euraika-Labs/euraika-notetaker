package net.euraika.notetaker.kit.text

import net.euraika.notetaker.kit.store.Attendee
import net.euraika.notetaker.kit.store.Meeting
import net.euraika.notetaker.kit.store.Segment
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MarkdownTest {
    @Test fun headingsBulletsAndParagraphs() {
        val md = """
            # Launch plan

            ## Decisions
            - Ship on **Friday**
              - after the review
            * Keep the beta small
            1. Write the post
            2) Tell support

            We agreed to meet again.
            Next week works.
        """.trimIndent()
        assertEquals(listOf(
            MarkdownBlock.Heading(1, "Launch plan"),
            MarkdownBlock.Heading(2, "Decisions"),
            MarkdownBlock.Bullet(0, "Ship on **Friday**"),
            MarkdownBlock.Bullet(1, "after the review"),
            MarkdownBlock.Bullet(0, "Keep the beta small"),
            MarkdownBlock.Numbered(1, 0, "Write the post"),
            MarkdownBlock.Numbered(2, 0, "Tell support"),
            MarkdownBlock.Paragraph("We agreed to meet again.\nNext week works."),
        ), markdownBlocks(md))
    }

    @Test fun tasksRulesAndDeepHeadings() {
        assertEquals(listOf(
            MarkdownBlock.Task(false, 0, "call Ada"),
            MarkdownBlock.Task(true, 0, "send notes"),
            MarkdownBlock.Rule,
            MarkdownBlock.Heading(3, "Small"),
        ), markdownBlocks("- [ ] call Ada\n- [x] send notes\n---\n#### Small"))
    }

    @Test fun oddInputStaysText() {
        assertEquals(emptyList(), markdownBlocks(""))
        assertEquals(emptyList(), markdownBlocks("   \n\n"))
        assertEquals(listOf(MarkdownBlock.Paragraph("#hashtag and -dash")), markdownBlocks("#hashtag and -dash"))
        assertEquals(listOf(MarkdownBlock.Bullet(1, "tabbed")), markdownBlocks("\t- tabbed"))
        assertEquals(listOf(MarkdownBlock.Paragraph("####### seven")), markdownBlocks("####### seven"))
    }
}

/** The files Share makes, in the shape desktop's Save Markdown writes (app/src/shared/exportNotes.ts). */
class ShareExportTest {
    private val labels = ShareExport.Labels("My notes", "Transcript", "You", "Them", "Meeting", { "With: $it" }, { "Recorded with $it" })
    private val utc: ZoneId = ZoneOffset.UTC
    private val en = Locale.US

    private fun day(y: Int, m: Int, d: Int, h: Int = 10): Long = ZonedDateTime.of(y, m, d, h, 0, 0, 0, utc).toInstant().toEpochMilli()

    /** how the date line reads: a long date and a short time, as desktop writes it */
    private val `when`: String = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.LONG, FormatStyle.SHORT).withLocale(en)
        .format(Instant.ofEpochMilli(day(2026, 10, 29)).atZone(utc))

    private val meeting = Meeting("m1", "Weekly sync", day(2026, 10, 29), null,
        listOf(Attendee("Maya Chen", null), Attendee(" ", "x@y.z"), Attendee("Sam", null)), null, null, null)

    private fun seg(i: Int, startMs: Int, text: String, speaker: String? = null) = Segment(i, startMs, startMs + 2000, speaker, text)

    private val segments = listOf(seg(0, 0, "Hi all.", "me"), seg(1, 3000, "Starting now.", "me"), seg(2, 6000, "Hello *there*", "Maya"),
        seg(3, 70_000, "Hm."))

    private fun export(m: Meeting = meeting) = ShareExport(m, labels, en, utc)

    @Test fun fileNameIsTheTitleAndDayWithoutWhatAFileNameCannotHold() {
        assertEquals("Q3 plan draft 2026-10-29.md", ShareExport.fileName("Q3 / plan: \"draft\"?", day(2026, 10, 29), ext = "md", fallback = "Meeting", zone = utc))
        assertEquals("Meeting 2026-10-05.md", ShareExport.fileName("   ", day(2026, 10, 5), ext = "md", fallback = "Meeting", zone = utc))
        assertEquals("hidden 2026-10-05.m4a", ShareExport.fileName(".hidden..", day(2026, 10, 5), ext = "m4a", fallback = "Meeting", zone = utc))
        assertEquals("Plan 2026-10-05 Transcript.md",
            ShareExport.fileName("Plan", day(2026, 10, 5), suffix = "Transcript", ext = "md", fallback = "Meeting", zone = utc))
        assertTrue(ShareExport.fileName("x".repeat(300), day(2026, 1, 1), ext = "md", fallback = "Meeting", zone = utc).length < 120)
    }

    @Test fun aLongNameIsCutAtAWholeCharacter() {
        val name = ShareExport.fileName("😀".repeat(200), day(2026, 1, 1), ext = "md", fallback = "Meeting", zone = utc)
        assertTrue(name.startsWith("😀".repeat(80) + " "))
        assertFalse(name.startsWith("😀".repeat(81)))
    }

    @Test fun summaryHasTitleDatePeopleSummaryThenMyNotesThenTheCredit() {
        val md = export().summary("## Plan\n- ship", "<mine>call Maya</mine>")
        val order = listOf("# Weekly sync", "October 29, 2026", "With: Maya Chen, Sam", "## Plan\n- ship", "## My notes\n\ncall Maya",
            "Recorded with [Euraika-Notetaker](https://www.euraika-labs.net)")
        val at = order.map { md.indexOf(it) }
        assertTrue(at.all { it >= 0 }, md)
        assertEquals(at.sorted(), at)
        assertTrue(md.endsWith("Recorded with [Euraika-Notetaker](https://www.euraika-labs.net)\n"))
        assertFalse(md.contains("<mine>"))
    }

    @Test fun summaryWithoutMyNotesOrPeopleLeavesThemOut() {
        val md = export(meeting.copy(attendees = emptyList())).summary("## Plan\n- ship", "  \n")
        assertFalse(md.contains("My notes"))
        assertFalse(md.contains("With:"))
        assertTrue(md.startsWith("# Weekly sync\n\n$`when`\n\n## Plan\n- ship\n\n"), md)
    }

    @Test fun theTitleIsWrittenAsTypedWithMarkdownCharactersMadeLiteral() {
        assertTrue(export(meeting.copy(title = "Q3 *plan* [x]")).summary("n", "").startsWith("# Q3 \\*plan\\* \\[x\\]\n"))
        assertTrue(export(meeting.copy(title = "  ")).summary("n", "").startsWith("# Meeting\n"))
    }

    @Test fun transcriptGivesEachTurnANameAndTimeLikeDesktop() {
        val md = export().transcript(segments)
        assertTrue(md.startsWith("# Weekly sync\n\n$`when`\n\nWith: Maya Chen, Sam\n\n## Transcript\n\n"), md)
        assertTrue(md.contains("**You** (0:00)\n\nHi all. Starting now.\n\n**Maya** (0:06)\n\nHello \\*there\\*\n\n**Them** (1:10)\n\nHm."), md)
        assertTrue(md.endsWith("Hm.\n\nRecorded with [Euraika-Notetaker](https://www.euraika-labs.net)\n"))
    }

    @Test fun aLongPauseStartsANewTurnSoTheTimeShowsAgain() {
        val md = export().transcript(listOf(seg(0, 0, "One.", "me"), seg(1, 40_000, "Two.", "me"), seg(2, 3_725_000, "Late.", "me")))
        assertTrue(md.contains("**You** (0:00)\n\nOne.\n\n**You** (0:40)\n\nTwo.\n\n**You** (1:02:05)\n\nLate."), md)
    }

    @Test fun aLongStretchOfOneVoiceIsSplitEveryMinuteSoTimesShow() {
        // a phone recording is one voice with no long pauses: it used to come out as one huge block
        val lines = (0 until 30).map { seg(it, it * 10_000, "Line $it.") }
        val md = export(meeting.copy(oneMic = true)).transcript(lines)
        assertTrue(md.contains("**0:00**\n\nLine 0. Line 1. Line 2. Line 3. Line 4. Line 5.\n\n**1:00**\n\nLine 6."), md)
        assertTrue(md.contains("**4:00**\n\nLine 24."), md)
    }

    @Test fun oneMicTurnsHaveTheTimeOnly() {
        val md = export(meeting.copy(oneMic = true)).transcript(listOf(seg(0, 0, "One."), seg(1, 3000, "Two."), seg(2, 65_000, "Three.")))
        assertTrue(md.contains("**0:00**\n\nOne. Two.\n\n**1:05**\n\nThree."), md)
        assertFalse(md.contains("Them"))
    }

    @Test fun linesAreSortedAndBlankOnesSkipped() {
        val md = export().transcript(listOf(seg(1, 5000, "Second.", "me"), seg(0, 0, "First.", "me"), seg(2, 6000, "  ", "me")))
        assertTrue(md.contains("**You** (0:00)\n\nFirst. Second.\n\nRecorded"), md)
    }

    @Test fun aLineThatLooksLikeMarkdownStaysText() {
        val md = export().transcript(listOf(seg(0, 0, "# not a heading", "me"), seg(1, 60_000, "- not a bullet", "Leo"),
            seg(2, 120_000, "1. not a list", "Ann")))
        assertTrue(md.contains("\n\n\\# not a heading\n\n"), md)
        assertTrue(md.contains("\n\n\\- not a bullet\n\n"), md)
        assertTrue(md.contains("\n\n1\\. not a list\n\n"), md)
    }
}
