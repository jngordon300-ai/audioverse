package com.jaygordonai.audioverse.app.ringside

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Uses invented records only: the real catalog is private and isn't in this repository. */
class RingsideTest {
    private fun p(id: String, name: String, alias: String = "", extra: JSONObject.() -> Unit = {}) =
        JSONObject().put("id", id).put("name", name).put("alias", alias).put("group", "G").put("list", "Both").apply(extra)
    private fun v(id: String, name: String, type: String = "Full match • X", url: String = "https://www.youtube.com/watch?v=abc", min: Any? = 20) =
        JSONObject().put("id", id).put("name", name).put("type", type).put("show", "Tést Show").put("date", "2021-04-10").put("platform", "YouTube").put("url", url).put("min", min)
    private fun cat(people: List<JSONObject>, videos: List<JSONObject> = emptyList(), version: String = "1.0") =
        JSONObject().put("version", version).put("people", JSONArray(people)).put("videos", JSONArray(videos)).toString()
    private fun ok(s: String) = (Ringside.read(s) as RsImport.Catalog).catalog
    private val base = ok(cat(listOf(p("P1", "Ana Moné", "The Comet / Star/Dust"), p("P12", "Bea Stone"), p("P125", "Cara Lane", "C-Lane / Nova Lane") { put("collection", "Collection A") }), listOf(v("V1", "Ana Mone & Bea Stone vs Nova Lane"), v("V2", "Other", "Short clip • third party"))))

    @Test fun importTwiceIsTheSame() {
        val once = Ringside.merge(RsCatalog.EMPTY, base); val twice = Ringside.merge(once, base)
        assertEquals(3, twice.people.size); assertEquals(2, twice.videos.size)
        assertEquals(Ringside.canonical(once.toJson()), Ringside.canonical(twice.toJson()))
        val d = Ringside.preview(RsImport.Catalog(base, null), once, RsUser())
        assertEquals(RsDiff(0, 0, 0, 0, 0, 0), d)
    }

    @Test fun mergeKeepsIdsOrderUnknownFieldsAndMissingRecords() {
        val old = ok(cat(listOf(p("P2", "Two") { put("future", JSONObject().put("a", 1)) }, p("P1", "One"))))
        val m = Ringside.merge(old, ok(cat(listOf(p("P1", "One B"), p("P3", "Three")), version = "1.1")))
        assertEquals(listOf("P2", "P1", "P3"), m.people.map { it.id })
        assertEquals("One B", m.people[1].name); assertEquals("1.1", m.version)
        assertEquals(1, m.people[0].raw.getJSONObject("future").getInt("a"))
    }

    @Test fun searchIgnoresCaseAndAccentsAndFindsAliasesOnce() {
        fun ids(q: String) = Ringside.people(base, RsUser(), RsFilter(query = q)).map { it.id }
        assertEquals(listOf("P1"), ids("MONE")); assertEquals(listOf("P1"), ids("moné"))
        listOf("cara lane", "c-lane", "nova lane").forEach { assertEquals(it, listOf("P125"), ids(it)) }
        assertEquals("a full ID finds only itself", listOf("P12"), ids("p12"))
        assertEquals(listOf("V1", "V2"), Ringside.videos(base, RsUser(), RsFilter(query = "test show"), false).map { it.id })
    }

    @Test fun aliasesSplitOnSpacedSlashesOnly() = assertEquals(listOf("The Comet", "Star/Dust"), base.people[0].aliases)

    @Test fun eachTabKeepsItsOwnSearch() {
        val ui = RingsideUi(catalog = base, filters = mapOf(RsTab.PEOPLE to RsFilter(query = "c-lane", collection = "Collection A")))
        assertEquals(listOf("P125"), Ringside.people(base, RsUser(), ui.filter).map { it.id })
        val footage = ui.copy(tab = RsTab.FOOTAGE)
        assertEquals(RsFilter(), footage.filter); assertEquals(2, Ringside.videos(base, RsUser(), footage.filter, false).size)
        assertEquals("c-lane", footage.copy(tab = RsTab.PEOPLE).filter.query)
    }

    private fun importThen(i: RsImport, start: RsUser, later: (RsUser) -> RsUser): Pair<RsCatalog, RsUser> {
        val (_, after) = Ringside.apply(i, base, start)
        return Ringside.undo(Ringside.undoCopy(base, start, after), later(after))!!
    }

    @Test fun undoKeepsEverythingYouAddedSince() {
        val i = Ringside.read(cat(listOf(p("P1", "Renamed"), p("P200", "New")), version = "2.0"))
        val mine = RsUser(setOf("P1", "P200"), setOf("V1"), mapOf("P1" to "typed after", "P200" to "on a new record"), mapOf("V1" to listOf(RsMedia("content://a", "F"))), mapOf("V1" to setOf("P12")), mapOf("V1" to listOf("https://example.com/a")))
        val (c, u) = importThen(i, RsUser(notes = mapOf("P1" to "old text"))) { mine }
        assertEquals(Ringside.canonical(base.toJson()), Ringside.canonical(c.toJson())); assertEquals(mine, u)
    }

    @Test fun undoRemovesOnlyWhatTheImportBrought() {
        val theirs = RsUser(setOf("P1", "P12"), setOf("V1"), mapOf("P1" to "theirs", "P12" to "theirs"), mapOf("V1" to listOf(RsMedia("content://t", "T"))), mapOf("V1" to setOf("P1", "P12")), mapOf("V1" to listOf("https://example.com/t")))
        val start = RsUser(favorites = setOf("P1"), participants = mapOf("V1" to setOf("P1")))
        val i = Ringside.read(Ringside.export(base, theirs))
        assertEquals("nothing changed since: back to the start", start, importThen(i, start) { it }.second)
        val u = importThen(i, start) { it.copy(notes = it.notes + ("P12" to "I rewrote this"), sources = mapOf("V1" to it.sources["V1"]!! + "https://example.com/mine")) }.second
        assertEquals(start.copy(notes = mapOf("P12" to "I rewrote this"), sources = mapOf("V1" to listOf("https://example.com/mine"))), u)
    }

    @Test fun undoOfAFootageListAndOfAnOldCopy() {
        val i = Ringside.read("""[{"id":"V2","selected":true}]""")
        assertEquals(setOf("V1"), importThen(i, RsUser()) { it.copy(shortlist = it.shortlist + "V1") }.second.shortlist)
        val now = RsUser(notes = mapOf("P1" to "new"))
        assertEquals("a copy from 0.24.0 has no list of additions", now, Ringside.undo(Ringside.export(base, RsUser(notes = mapOf("P1" to "old"))), now)!!.second)
        assertNull(Ringside.undo("{", now))
    }

    @Test fun peopleListFromTheOldPageIsAccepted() {
        val i = Ringside.read(JSONArray(listOf(p("P1", "Ana B"), p("P300", "New Person"))).toString()) as RsImport.Catalog
        assertEquals(RsPart.PEOPLE, i.part)
        val c = Ringside.apply(i, base, RsUser()).first
        assertEquals(listOf("P1", "P12", "P125", "P300"), c.people.map { it.id }); assertEquals(2, c.videos.size); assertEquals("1.0", c.version)
        val fresh = Ringside.apply(i, RsCatalog.EMPTY, RsUser()).first
        assertTrue("it can be saved and opened again", Ringside.read(Ringside.export(fresh, RsUser()), saved = true) is RsImport.Catalog)
        assertTrue(Ringside.read(JSONArray(listOf(p("P1", "A"), p("P1", "B"))).toString()) is RsImport.Bad)
        assertTrue(Ringside.read("""[{"id":"P1","name":"A"},{"id":"V1","selected":true}]""") is RsImport.Bad)
    }

    @Test fun selectedExportsHoldOnlyTheirRecordsAndImportBack() {
        val u = RsUser(setOf("P125"), setOf("V2"), mapOf("P1" to "private", "P125" to "a", "V1" to "private", "V2" to "b"), sources = mapOf("V1" to listOf("https://example.com/1"), "V2" to listOf("https://example.com/2")))
        val pe = Ringside.read(Ringside.export(base, u, RsPart.PEOPLE)) as RsImport.Catalog
        assertEquals(listOf("P125"), pe.catalog.people.map { it.id }); assertTrue(pe.catalog.videos.isEmpty())
        assertEquals(RsUser(favorites = setOf("P125"), notes = mapOf("P125" to "a")), pe.user)
        val fo = Ringside.read(Ringside.export(base, u, RsPart.FOOTAGE)) as RsImport.Catalog
        assertEquals(listOf("V2"), fo.catalog.videos.map { it.id }); assertEquals(setOf("V2"), fo.user!!.notes.keys); assertEquals(setOf("V2"), fo.user!!.sources.keys)
        listOf(pe, fo).forEach { assertEquals(Ringside.canonical(base.toJson()), Ringside.canonical(Ringside.apply(it, base, u).first.toJson())) }
        assertEquals(RsPart.ALL, (Ringside.read(Ringside.export(base, u)) as RsImport.Catalog).part)
    }

    @Test fun malformedFilesAreRefused() {
        listOf("", "hello", "{", "[]", "{}", "[1]", cat(emptyList()).replace("version", "v"),
            cat(listOf(p("P1", "A"), p("P1", "B"))), cat(listOf(p("X1", "A"))), cat(listOf(p("P1", " "))),
            cat(emptyList(), listOf(v("V1", "A", url = "http://a.com/x"))), cat(emptyList(), listOf(v("V1", "A", url = "javascript:alert(1)"))),
            cat(emptyList(), listOf(v("V1", "A", min = "long"))), cat(listOf(p("P1", "A") { put("reference", "https://u:p@a.com") }))
        ).forEach { assertTrue(it, Ringside.read(it) is RsImport.Bad) }
        assertTrue(Ringside.read("[".repeat(100_000)) is RsImport.Bad)
    }

    @Test fun oldFootageExportOnlyAdds() {
        val u = RsUser(shortlist = setOf("V1"))
        val i = Ringside.read("""[{"id":"V1","selected":false},{"id":"V2","selected":true}]""")
        assertEquals(setOf("V1", "V2"), Ringside.apply(i, base, u).second.shortlist)
    }

    @Test fun savedFilesOpenPastTheImportLimit() {
        val big = Ringside.export(base, RsUser(notes = mapOf("P1" to "x"))) + " ".repeat(Ringside.MAX_BYTES)
        assertTrue(Ringside.read(big) is RsImport.Bad); assertTrue(Ringside.read(big, saved = true) is RsImport.Catalog)
    }

    @Test fun exportRoundTripsAndDropsUnsafeReferences() {
        val u = RsUser(setOf("P1"), setOf("V1"), mapOf("P1" to "mine"), mapOf("V1" to listOf(RsMedia("jellyfin://video/abc123", "File"))), mapOf("V1" to setOf("P1", "P12")), mapOf("V1" to listOf("https://example.com/a")))
        val back = Ringside.read(Ringside.export(base, u)) as RsImport.Catalog
        assertEquals(u, back.user); assertEquals(Ringside.canonical(base.toJson()), Ringside.canonical(back.catalog.toJson()))
        val bad = Ringside.userFrom(Ringside.userJson(u.copy(media = mapOf("V1" to listOf(RsMedia("http://x/y?api_key=1", "n"))), sources = mapOf("V1" to listOf("http://a.com")))))
        assertTrue(bad.media.isEmpty() && bad.sources.isEmpty())
    }

    @Test fun yourNotesWinOverImportedOnes() {
        val m = Ringside.mergeUser(RsUser(notes = mapOf("P1" to "mine")), RsUser(notes = mapOf("P1" to "theirs", "P2" to "new"), shortlist = setOf("V9")))
        assertEquals(mapOf("P1" to "mine", "P2" to "new"), m.notes); assertEquals(setOf("V9"), m.shortlist)
    }

    @Test fun participantsAreSuggestedByNameOrAlias() =
        assertEquals(listOf("P1", "P12", "P125"), Ringside.suggestParticipants(base, base.videos[0]).map { it.id })

    @Test fun factsAboutAVideo() {
        assertEquals("Estimate 300–750 MB (assumes 20 min at 2–5 Mbps)", Ringside.estimate(20.0)); assertNull(Ringside.estimate(null))
        assertEquals(RsCoverage.FULL, Ringside.coverage(base.videos[0])); assertEquals(RsCoverage.CLIP, Ringside.coverage(base.videos[1]))
        assertEquals(RsCoverage.EDIT, Ringside.coverage(RsVideo(v("V3", "x", "Remastered edit • Y")))); assertEquals(RsCoverage.UNKNOWN, Ringside.coverage(RsVideo(v("V4", "x", "Check completeness"))))
        assertEquals("Event date", Ringside.dateKind("2021-04-10")); assertEquals("Upload date", Ringside.dateKind("Uploaded 2021-08-20"))
        assertNull(Ringside.dateKind("2004-03-15 per title")); assertNull(Ringside.dateKind("Date unresolved"))
    }

    @Test fun searchLinksAreEncodedHttps() = Ringside.searchLinks("A & B é").forEach { (_, u) -> assertTrue(u, u.contains("A%20%26%20B%20%C3%A9") && Ringside.safeLink(u) == u) }

    @Test fun versionsCompareByNumber() { assertTrue(Ringside.older("1.2", "1.10")); assertFalse(Ringside.older("1.2", "1.2")); assertFalse(Ringside.older("2", "1.9")) }
}
