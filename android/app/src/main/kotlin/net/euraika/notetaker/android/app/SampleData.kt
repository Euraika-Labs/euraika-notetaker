package net.euraika.notetaker.android.app

import net.euraika.notetaker.kit.store.Attendee
import net.euraika.notetaker.kit.store.Change
import net.euraika.notetaker.kit.store.FolderMembersRecord
import net.euraika.notetaker.kit.store.FolderRecord
import net.euraika.notetaker.kit.store.MeetingRecord
import net.euraika.notetaker.kit.store.NotesRecord
import net.euraika.notetaker.kit.store.PersonRecord
import net.euraika.notetaker.kit.store.SegmentsRecord
import net.euraika.notetaker.kit.store.notesHash
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Made-up meetings for trying the app before it is paired (debug builds). Names and companies are invented. */
object SampleData {
    private class Sample(
        val id: String, val title: String,
        /** days before today, and the time of day */
        val daysAgo: Long, val hour: Int, val minute: Int, val minutes: Int,
        val people: List<String>, val app: String?, val mine: String, val summary: String?,
        val transcript: List<Pair<String?, String>>, val folders: List<String> = emptyList(),
    )

    private val folders = listOf("product" to "Product", "hiring" to "Hiring", "one-on-ones" to "1:1s")

    private val samples = listOf(
        Sample("sample-product-sync", "Weekly product sync", 0, 10, 0, 42, listOf("Maya Chen", "Leo Park", "Sam Rivera"), "Zoom",
            "- ask Leo about the beta numbers\n- pricing page copy?",
            """
            ## Where things stand
            - The beta has **412 active people**, up from 280 last week.
            - Sign-up drop-off is mostly on the email step.
            - The pricing page is still waiting on final copy.

            ## Decisions
            - Ship the shorter sign-up on **Thursday**.
            - Keep the beta invite-only until the end of the month.

            ## Next steps
            - Leo shares the full beta numbers by Wednesday.
            - Sam writes the pricing page copy.
            - Maya books a design review for onboarding.
            """.trimIndent(),
            listOf(
                "me" to "Okay, let's start with the beta. Leo, how are we looking?",
                "Leo Park" to "Good week. We're at four hundred and twelve active people, up from about two eighty.",
                "Maya Chen" to "Nice. Is the drop-off still on sign-up?",
                "Leo Park" to "Mostly the email step. People leave when we ask them to confirm.",
                "me" to "Then let's ship the shorter sign-up. Can we do Thursday?",
                "Sam Rivera" to "Thursday works. I still owe you the pricing page copy, I'll have it this week.",
                "Maya Chen" to "I'll set up a design review for onboarding too.",
            ), listOf("product")),
        Sample("sample-coffee", "Coffee with Priya", 0, 8, 30, 25, listOf("Priya Nair"), null,
            "Priya is moving to the platform team in January.",
            """
            ## Catch-up
            - Priya moves to the platform team in **January**.
            - She'd like to keep mentoring the two new hires.
            - Suggested a monthly lunch for the design crew.

            ## Follow-ups
            - Introduce Priya to Jonas on platform.
            """.trimIndent(),
            listOf(
                "Priya Nair" to "So the big news is I'm moving to platform in January.",
                "me" to "Congrats! Are you still up for mentoring the new folks?",
                "Priya Nair" to "Definitely. And we should do a monthly lunch for the design crew.",
            ), listOf("one-on-ones")),
        Sample("sample-design-review", "Design review: onboarding", 1, 15, 0, 55, listOf("Maya Chen", "Amara Okafor"), "Google Meet", "",
            """
            ## Feedback
            - The welcome screen says too much: cut it to **one sentence**.
            - People miss the skip link. Make it a real button.
            - The progress dots work well, keep them.

            ## Decisions
            1. Amara redraws the welcome screen.
            2. The skip button ships with the shorter sign-up.
            """.trimIndent(),
            listOf(
                "Amara Okafor" to "Here's the new welcome screen. I tried to keep it light.",
                "Maya Chen" to "It's nice, but there's a lot of text. Could it be one sentence?",
                "me" to "Agreed. And in testing, nobody found the skip link.",
                "Amara Okafor" to "Fair. I'll make it a proper button and redraw the welcome.",
            ), listOf("product")),
        Sample("sample-interview-frontend", "Interview: frontend engineer", 2, 13, 0, 48, listOf("Jonas Weber", "Elena Ruiz"), "Zoom",
            "Strong on accessibility. Ask about testing in round two.",
            """
            ## Strengths
            - Clear about **accessibility**, with real examples.
            - Explained trade-offs calmly.

            ## Open questions
            - How they approach testing.
            - Interest in mobile work.
            """.trimIndent(),
            listOf(
                "Jonas Weber" to "Tell us about a project you're proud of.",
                null to "I rebuilt a checkout flow so it works well with screen readers.",
                "me" to "What did you learn from that?",
                null to "Mostly that small details, like focus order, matter a lot.",
            ), listOf("hiring")),
        Sample("sample-one-on-one", "1:1 with Leo", 3, 11, 30, 30, listOf("Leo Park"), "Zoom",
            "- Leo wants more time for the data work\n- check in on workload",
            """
            ## Notes
            - Leo wants to spend Fridays on the data clean-up.
            - Workload is fine, but on-call last week was heavy.

            ## Next steps
            - Move Leo's on-call to the next rotation.
            """.trimIndent(),
            listOf(
                "Leo Park" to "I'd love to keep Fridays for the data clean-up.",
                "me" to "That's fair. How was on-call?",
                "Leo Park" to "Heavy, honestly. Three pages in one night.",
            ), listOf("one-on-ones")),
        Sample("sample-planning", "Quarterly planning", 6, 9, 0, 80, listOf("Maya Chen", "Leo Park", "Sam Rivera", "Priya Nair", "Amara Okafor"),
            "Microsoft Teams", "",
            """
            ## Goals for the quarter
            - Grow weekly active people to **2,000**.
            - Launch the Android app.
            - Halve the time to the first summary.

            ## Risks
            - Hiring two engineers takes longer than planned.
            """.trimIndent(),
            listOf(
                "Maya Chen" to "Let's agree on three goals, no more.",
                "me" to "Growth, the Android app, and speed.",
                "Sam Rivera" to "Speed meaning the time to the first summary?",
                "me" to "Exactly. Let's try to halve it.",
            )),
        Sample("sample-pricing-notes", "Notes on the pricing page", 10, 17, 15, 12, emptyList(), null,
            "Free stays free. Keep the page short: one plan, one sentence about privacy.",
            """
            ## Ideas
            - One plan, explained in a sentence.
            - Say clearly that **everything stays on your computer**.
            """.trimIndent(),
            listOf("me" to "Thinking out loud about the pricing page. It should be short.")),
        Sample("sample-customer-call", "Customer call: Northwind", 16, 14, 0, 35, listOf("Grace Holm", "Tomás Silva"), "Zoom",
            "They want a shared folder for the sales team.",
            """
            ## What they asked for
            - A way to share a folder of meetings with their sales team.
            - Export to their notes app.

            ## Next steps
            - Send them the export guide.
            """.trimIndent(),
            listOf(
                "Grace Holm" to "Our sales team would love a shared folder.",
                "me" to "Got it. Would exporting to your notes app help for now?",
                "Tomás Silva" to "That would help a lot.",
            ), listOf("product")),
        Sample("sample-interview-designer", "Interview: product designer", 40, 10, 0, 50, listOf("Jonas Weber"), "Google Meet", "", null,
            listOf("Jonas Weber" to "Walk us through your portfolio."), listOf("hiring")),
    )

    private fun email(name: String) = name.lowercase().replace(" ", ".") + "@example.com"

    /** The samples as one pull page. */
    fun changes(nowMs: Long = System.currentTimeMillis()): List<Change> {
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val out = ArrayList<Change>()
        for (s in samples) {
            val start = today.minusDays(s.daysAgo).atTime(LocalTime.of(s.hour, s.minute)).atZone(zone).toInstant().toEpochMilli()
            // a meeting "today" that would start later than now is moved back so it has already happened
            val started = (if (start > nowMs) nowMs - (s.minutes + 20) * 60_000L else start).toDouble()
            out.add(Change("meeting", s.id, record = Change.Record.Meeting(MeetingRecord(
                id = s.id, title = s.title, startedAt = started, endedAt = started + s.minutes * 60_000.0,
                attendees = s.people.map { Attendee(it, email(it)) }, app = s.app, language = "en",
            ))))
            out.add(Change("notes", s.id, record = Change.Record.Notes(NotesRecord(s.id, s.mine, s.summary, notesHash(s.mine)))))
            val step = s.minutes * 60_000.0 / maxOf(s.transcript.size, 1)
            out.add(Change("segments", s.id, record = Change.Record.Segments(SegmentsRecord(s.id, false,
                s.transcript.mapIndexed { i, (who, text) -> SegmentsRecord.Line(i * step, i * step + 8000, who, text) }))))
        }
        for ((id, name) in folders) {
            out.add(Change("folder", id, record = Change.Record.Folder(FolderRecord(id, name, 1_700_000_000_000.0))))
            out.add(Change("folderMembers", id, record = Change.Record.FolderMembers(
                FolderMembersRecord(id, samples.filter { id in it.folders }.map { it.id }))))
        }
        for (s in samples) for (name in s.people) {
            out.add(Change("people", email(name), record = Change.Record.People(PersonRecord(email(name), name))))
        }
        return out
    }
}
