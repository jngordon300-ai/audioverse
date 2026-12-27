package com.jaygordonai.audioverse.app.tv

import com.jaygordonai.audioverse.app.iptv.Epg
import com.jaygordonai.audioverse.app.iptv.IptvChannel
import com.jaygordonai.audioverse.app.tv.TabloDirect.Program
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class GuideDataTest {
    private fun p(a: Long, b: Long, t: String = "$a") = Program(a, b, t, "", "", isNew = false, isLive = false)
    private fun ch(i: Int, name: String = "C$i", id: String? = null) = IptvChannel(i, name, "http://x/$i", "G", tvgId = id)

    @Test fun overlapsRepeatsAndNonsenseAreTidied() {
        val r = GuideData.tidy(listOf(p(20, 30), p(0, 12, "a"), p(10, 20, "b"), p(10, 15, "again"), p(50, 40), p(60, 70, " ")))
        assertEquals(listOf(Triple(0L, 10L, "a"), Triple(10L, 20L, "b"), Triple(20L, 30L, "20")), r.map { Triple(it.start, it.stop, it.title) })
    }

    @Test fun nowNextAndGaps() {
        val l = listOf(p(0, 10), p(20, 30))
        assertEquals(0, GuideData.nowIndex(l, 9)); assertEquals("a gap has nothing on", -1, GuideData.nowIndex(l, 15)); assertEquals("ends at the minute", -1, GuideData.nowIndex(l, 10))
        assertEquals(20L, GuideData.next(l, 15)!!.start); assertNull(GuideData.next(l, 20)); assertEquals(-1, GuideData.nowIndex(emptyList(), 1))
    }

    @Test fun rowsPutFavoritesFirstAndLimitLongLists() {
        val big = GuideSection(1, "Big", List(500) { ch(it, "B$it") }, mapOf(499 to listOf(p(0, 1)))); val small = GuideSection(2, "Small", listOf(ch(0, "S0"), ch(1, "S1")))
        val key = { c: IptvChannel -> c.name }
        val (rows, hidden) = GuideData.rows(listOf(big, small), null, setOf("B499", "S1"), key)
        assertEquals(listOf("B499", "S1", "B0"), rows.take(3).map { it.ch.name }); assertEquals("a favorite past the limit keeps its listings", 1, rows[0].programs.size)
        assertEquals(GuideData.PER_SOURCE + 3, rows.size); assertEquals(199, hidden)
        assertEquals(500 to 0, GuideData.rows(listOf(big, small), 1, emptySet(), key).let { it.first.size to it.second })
        assertEquals("rows stay unique across sources", rows.size, rows.map { it.sourceId to it.ch.index }.toSet().size)
    }

    @Test fun serverListings() {
        val m = GuideData.parseServer(JSONArray("""[
            {"ChannelId":"a","Name":"News","EpisodeTitle":"Tonight","StartDate":"2026-12-27T13:00:00.0000000Z","EndDate":"2026-12-27T13:30:00.0000000Z","IsLive":true},
            {"ChannelId":"a","Name":"Game","StartDate":"2026-12-27T08:30:00-05:00","EndDate":"2026-12-27T15:00:00Z"},
            {"ChannelId":"b","Name":"No end","StartDate":"2026-12-27T13:00:00Z"}, {"Name":"No channel","StartDate":"2026-12-27T13:00:00Z","EndDate":"2026-12-27T14:00:00Z"}, 7]"""))
        assertEquals(setOf("a"), m.keys); assertEquals(listOf("News", "Game"), m["a"]!!.map { it.title }); assertTrue(m["a"]!![0].isLive)
        assertEquals("time zones", m["a"]!![0].stop, m["a"]!![1].start); assertEquals(1_798_376_400_000L, m["a"]!![0].start)
    }

    @Test fun playlistListingsMatchByIdIgnoringCase() {
        val m = GuideData.fromEpg(listOf(ch(0, id = "CBS.us"), ch(1), ch(2, id = "none")), mapOf("cbs.us" to listOf(Epg.Prog(0, 5, "X"))))
        assertEquals(setOf(0), m.keys)
    }
}
