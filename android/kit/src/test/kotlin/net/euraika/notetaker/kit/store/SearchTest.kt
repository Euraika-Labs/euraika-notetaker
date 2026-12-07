package net.euraika.notetaker.kit.store

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SearchTest {
    private fun filled(): Store {
        val store = tempStore()
        store.apply(changes("""
        [
          {"entity":"meeting","id":"m1","record":{"id":"m1","title":"Banana sync","startedAt":1000,"endedAt":2000,"attendees":[],"app":null,"trashedAt":null,"language":null}},
          {"entity":"notes","id":"m1","record":{"meetingId":"m1","mine":"ask about the mango budget","summary":"The team chose papaya for the launch.","mineHash":"h"}},
          {"entity":"segments","id":"m1","record":{"meetingId":"m1","segments":[{"startMs":0,"endMs":900,"speaker":"me","text":"let us talk about the kumquat order"},{"startMs":1000,"endMs":1900,"speaker":null,"text":"sounds good"}]}},
          {"entity":"meeting","id":"m2","record":{"id":"m2","title":"Weekly kumquat review","startedAt":5000,"endedAt":null,"attendees":[],"app":null,"trashedAt":null,"language":null}}
        ]
        """), cursor = 4)
        return store
    }

    @Test fun findsWordsInEachFieldWithASnippet() {
        val store = filled()
        val title = assertNotNull(store.search("banana", 10).firstOrNull())
        assertEquals("m1", title.meetingId)
        assertEquals("Banana sync", title.title)
        assertEquals(SearchHit.Field.Title, title.field)

        val mine = assertNotNull(store.search("mango", 10).firstOrNull())
        assertEquals(SearchHit.Field.Mine, mine.field)
        assertTrue(mine.snippet.contains("mango budget"), mine.snippet)
        assertEquals(listOf("mango"), mine.highlights.map { mine.snippet.substring(it) })

        assertEquals(SearchHit.Field.Summary, store.search("papaya", 10).firstOrNull()?.field)
        val said = assertNotNull(store.search("order", 10).firstOrNull())
        assertEquals(SearchHit.Field.Transcript, said.field)
        assertTrue(said.snippet.contains("kumquat order"), said.snippet)
    }

    @Test fun aTitleMatchRanksAboveATranscriptMatch() {
        val hits = filled().search("kumquat", 10)
        assertEquals(listOf("m2", "m1"), hits.map { it.meetingId })
        assertEquals(listOf(SearchHit.Field.Title, SearchHit.Field.Transcript), hits.map { it.field })
    }

    @Test fun allWordsMustMatchAndTheLastCanBeUnfinished() {
        val store = filled()
        assertEquals(listOf("m1"), store.search("ban", 10).map { it.meetingId })
        assertEquals(listOf("m1"), store.search("kumquat order", 10).map { it.meetingId })
        assertTrue(store.search("kumquat nothing", 10).isEmpty())
        assertEquals(1, filled().search("kumquat", 1).size)
    }

    @Test fun oddInputNeverThrows() {
        val store = filled()
        for (q in listOf("", "   ", "\"", "\"banana", "banana\"", "AND", "banana OR", "(banana", "title:banana", "*", "^banana",
            "NEAR(banana", "-", "a-b", "don't", "banana:*")) {
            store.search(q, 10)
            // search() hides errors, so check SQLite takes the cleaned query itself
            val match = ftsQuery(q) ?: continue
            store.db.query("SELECT meeting_id FROM search WHERE search MATCH ?", listOf(SqlValue.Text(match)))
        }
        assertEquals(listOf("m1"), store.search("\"banana\"", 10).map { it.meetingId })
        assertTrue(store.search("title:banana", 10).isEmpty())
        assertTrue(store.search("", 10).isEmpty())
    }

    @Test fun theIndexFollowsChangesTrashAndDeletes() {
        val store = filled()
        store.apply(changes("""
        [{"entity":"meeting","id":"m1","record":{"id":"m1","title":"Apple sync","startedAt":1000,"endedAt":2000,"attendees":[],"app":null,"trashedAt":null,"language":null}},
         {"entity":"segments","id":"m1","record":{"meetingId":"m1","segments":[]}},
         {"entity":"meeting","id":"m2","record":{"id":"m2","title":"Weekly kumquat review","startedAt":5000,"endedAt":null,"attendees":[],"app":null,"trashedAt":7000,"language":null}}]
        """), cursor = 5)
        assertTrue(store.search("banana", 10).isEmpty())
        assertEquals(listOf("m1"), store.search("apple", 10).map { it.meetingId })
        assertTrue(store.search("kumquat", 10).isEmpty())
        assertEquals(listOf("m1"), store.search("mango", 10).map { it.meetingId })

        store.apply(changes("""[{"entity":"meeting","id":"m1","deleted":true}]"""), cursor = 6)
        assertTrue(store.search("mango", 10).isEmpty())
    }

    @Test fun aPhoneEditIsFoundAtOnce() {
        val store = filled()
        store.editMine("m1", "call the plumber")
        assertEquals(SearchHit.Field.Mine, store.search("plumber", 10).firstOrNull()?.field)
        assertTrue(store.search("mango", 10).isEmpty())
    }

    @Test fun accentsAndCaseDoNotMatter() {
        val store = tempStore()
        store.apply(changes("""[{"entity":"meeting","id":"c1","record":{"id":"c1","title":"Café Über","startedAt":1}}]"""), cursor = 1)
        assertEquals(listOf("c1"), store.search("cafe", 10).map { it.meetingId })
        assertEquals(listOf("c1"), store.search("UBER", 10).map { it.meetingId })
    }

    @Test fun moreHitsOfAWordRankHigherInTheSameField() {
        val store = tempStore()
        store.apply(changes("""
        [{"entity":"meeting","id":"a","record":{"id":"a","title":"One","startedAt":1}},
         {"entity":"notes","id":"a","record":{"meetingId":"a","mine":"budget","summary":null}},
         {"entity":"meeting","id":"b","record":{"id":"b","title":"Two","startedAt":2}},
         {"entity":"notes","id":"b","record":{"meetingId":"b","mine":"budget budget budget","summary":null}},
         {"entity":"meeting","id":"c","record":{"id":"c","title":"Three","startedAt":3}}]
        """), cursor = 1)
        assertEquals(listOf("b", "a"), store.search("budget", 10).map { it.meetingId })
    }
}
