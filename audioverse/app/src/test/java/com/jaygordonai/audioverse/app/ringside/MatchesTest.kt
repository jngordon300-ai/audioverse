package com.jaygordonai.audioverse.app.ringside

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Invented names and file names only. */
class MatchesTest {
    private fun p(id: String, name: String, alias: String = "") = RsPerson(JSONObject().put("id", id).put("name", name).put("alias", alias))
    private fun v(id: String, name: String, url: String = "https://www.youtube.com/watch?v=abcdefghij$id".take(43)) = RsVideo(JSONObject().put("id", id).put("name", name).put("url", url))
    private val people = listOf(p("P1", "Ana Moné", "The Comet"), p("P2", "Bea Stone"), p("P3", "Cara Lane", "Nova Lane"), p("P4", "Ivy"), p("P5", "Bea Stone Riley"), p("P6", "Dee-Fox"), p("P7", "Cam Bra'Nae"))
    private val cat = RsCatalog(JSONObject().put("version", "1"), people, listOf(v("V1", "Ana Mone & Bea Stone vs Nova Lane"), v("V2", "Ana Moné vs Cara Lane", "https://youtu.be/AAAAAAAAAAA"), v("V3", "Ivy vs Somebody")))
    private val names = RsMatches.Names(cat, emptyMap())
    private fun hit(n: String, x: RsMatches.Names = names) = RsMatches.hits(n, x).associate { it.person to it.sure }

    @Test fun fileNamesSplitIntoDateTitleAndChannel() {
        val a = RsMatches.parts("2024-01-01 - Ana Moné vs Bea Stone ｜ 12⧸29⧸23： “Final” [Bea Stone].mp4")
        assertEquals(RsMatches.Parts("Ana Moné vs Bea Stone | 12/29/23: “Final”", "2024-01-01", "Bea Stone"), a)
        assertEquals("brackets without the download pattern stay", RsMatches.Parts("Ana vs Bea [FULL MATCH]", "", ""), RsMatches.parts("Ana vs Bea [FULL MATCH].mkv"))
        assertEquals("[FULL MATCH] stays when a channel follows", "A vs B [FULL MATCH]", RsMatches.parts("2024-01-05 - A vs B [FULL MATCH] [Some Channel].mp4").title)
        assertEquals("Big.Show.2026.1080p", RsMatches.parts("Big.Show.2026.1080p.mp4-2026-05-17T11.41.43.mp4").title)
    }

    @Test fun fullNamesAreSureAndIgnoreAccentsCaseAndPunctuation() {
        assertEquals(mapOf("P1" to true, "P3" to true), hit("2024-01-01 - ANA MONE vs. nova lane [X].mp4"))
        assertEquals(mapOf("P1" to true), hit("The  Comet v Someone.mp4"))
        assertEquals("no space", mapOf("P3" to true), hit("Ep 3 (ft. CaraLane, Others).mp4"))
        assertEquals(mapOf("P6" to true), hit("Dee Fox vs X.mp4"))
        listOf("Cam BraNae vs X.mp4", "Cam Bra’Nae vs X.mp4", "Cam Bra'Nae vs X.mp4").forEach { assertEquals(it, mapOf("P7" to true), hit(it)) }
        assertTrue(hit("Santana Monet vs X.mp4").isEmpty())
    }

    @Test fun channelNamesDoNotCount() {
        assertEquals(mapOf("P1" to true), hit("2024-01-01 - Ana Moné vs Somebody [Bea Stone].mp4"))
    }

    @Test fun aNameInsideALongerNameDoesNotCount() {
        assertEquals(mapOf("P5" to true), hit("Bea Stone Riley vs X.mp4"))
        assertEquals(mapOf("P5" to true, "P2" to true), hit("Bea Stone Riley vs Bea Stone.mp4"))
    }

    @Test fun oneWordNamesMustStandAloneAndNeedChecking() {
        assertEquals(mapOf("P4" to false), hit("Ivy vs Somebody - Show 3.mp4"))
        assertEquals(mapOf("P4" to false, "P2" to true), hit("FULL MATCH： Bea Stone & Ivy vs. Two Others.mp4"))
        assertTrue(hit("Ivy Robins vs Somebody.mp4").isEmpty())
        assertTrue("not a match title", hit("Poison - Ivy.mp4").isEmpty())
    }

    @Test fun otherNamesFindMatchesFromAnotherRingName() {
        assertTrue(hit("Wild Thing Rocky Vaughn vs X.mp4").isEmpty())
        val n = RsMatches.Names(cat, mapOf("P3" to listOf("Rocky Vaughn")))
        assertEquals(mapOf("P3" to true), hit("Wild Thing Rocky Vaughn vs X.mp4", n))
        assertNull(Ringside.otherName(" a ")); assertEquals("Rocky Vaughn", Ringside.otherName("  Rocky   Vaughn "))
    }

    private fun lib(vararg n: String) = RsMatches.library(n.mapIndexed { i, x -> RsSource("content://a/$i", x, "Drive") })
    private fun rows(l: List<RsItem>, u: RsUser) = RsMatches.rows(l, l.associate { it.key to RsMatches.hits(it.name, names) }, u)

    @Test fun suggestionsNeverLinkByThemselves() {
        val r = rows(lib("Ana Moné vs Bea Stone.mp4"), RsUser()).single()
        assertTrue(r.people.isEmpty() && !r.linked); assertEquals(2, r.suggested.size)
        var u = RsMatches.link(RsUser(), r.name, "P1"); u = RsMatches.notIn(u, r.name, "P2")
        val s = rows(lib("Ana Moné vs Bea Stone.mp4"), u).single(); assertEquals(setOf("P1"), s.people); assertTrue(s.suggested.isEmpty())
        u = RsMatches.link(u, r.name, "P2"); assertEquals("changing your mind works", setOf("P1", "P2"), rows(lib(r.name), u).single().people)
        u = RsMatches.unlink(u, r.name, "P1"); assertEquals("an unlinked name is suggested again", listOf("P1"), rows(lib(r.name), u).single().suggested.map { it.person })
        assertTrue("nothing empty is kept", RsMatches.unlink(RsMatches.unlink(u, r.name, "P2"), r.name, "P1").files.isEmpty())
    }

    @Test fun linksFollowAFileToAnotherDriveOrTheServer() {
        val u = RsMatches.mark(RsMatches.link(RsUser(), "2024-01-01 - Ana Moné vs X [C].mp4", "P1"), "2024-01-01 - Ana Moné vs X [C].mp4", RsMark(90_000, "Finish"))
        // The server drops the extension; macOS writes é as two characters.
        val moved = RsMatches.library(listOf(RsSource("content://t5/1", "2024-01-01 - Ana Moné vs X [C].mp4", "T5"), RsSource("jellyfin://video/9", "2024-01-01 - Ana Mone\u0301 vs X [C]", "Home server")))
        val r = rows(moved, u).single(); assertEquals(setOf("P1"), r.people); assertEquals(1, r.marks.size)
        assertEquals("the server copy comes first", "jellyfin://video/9", r.item!!.copies[0].uri); assertEquals(2, r.item!!.copies.size)
        val gone = rows(emptyList(), u).single(); assertNull(gone.item); assertEquals("still listed when the drive is away", setOf("P1"), gone.people)
    }

    @Test fun peopleComeThroughALinkedLeadToo() {
        val u = RsUser(media = mapOf("V1" to listOf(RsMedia("content://a/0", "Some file.mp4"))), participants = mapOf("V1" to setOf("P1", "P2")))
        val r = rows(lib("Some file.mp4"), u).single(); assertEquals(setOf("P1", "P2"), r.people); assertEquals(listOf("V1"), r.leads); assertTrue(r.linked)
    }

    @Test fun leadsAreHintedNotMerged() {
        fun hints(n: String) = RsMatches.leadHints(cat, RsUser(), rows(lib(n), RsUser()).single()).map { it.video.id to it.sameId }
        assertEquals(listOf("V2" to false), hints("Ana Moné vs Cara Lane.mp4"))
        assertEquals(listOf("V2" to true), hints("whatever [AAAAAAAAAAA].mp4"))
        assertTrue("one shared person isn't enough", hints("Ana Moné vs Bea Stone.mp4").isEmpty())
        assertTrue("one named person isn't enough", hints("Ivy vs Somebody.mp4").isEmpty())
        val l = RsMatches.likelyFor(cat, RsUser(), cat.videos[1], rows(lib("Zed.mp4", "Cara Lane v Ana Mone.mp4"), RsUser()))
        assertEquals("Cara Lane v Ana Mone.mp4", l[0].first.name); assertTrue(l[0].second && !l[1].second)
        assertEquals("abc-DEF_123", RsMatches.youtubeId("https://www.youtube.com/watch?t=4&v=abc-DEF_123")); assertNull(RsMatches.youtubeId("https://example.com/watch?v=abc-DEF_123"))
    }

    @Test fun bookmarks() {
        assertEquals(listOf(RsMark(0), RsMark(5_000, "a b"), RsMark(9_000)), RsMatches.marks(listOf(RsMark(9_000), RsMark(9_400), RsMark(5_000, " a  b "), RsMark(-3), RsMark(5_000, "a b"))))
        assertEquals("a named one near an unnamed one stays", 2, RsMatches.marks(listOf(RsMark(9_000), RsMark(9_400, "pin"))).size)
        var u = RsMatches.mark(RsUser(), "a.mp4", RsMark(1000)); u = RsMatches.rename(u, "a.mkv", RsMark(1000), "Bell"); assertEquals(listOf(RsMark(1000, "Bell")), u.files["a"]!!.marks)
        assertTrue(RsMatches.unmark(u, "a.mp4", RsMark(1000, "Bell")).files.isEmpty())
        assertEquals(listOf(3_723_000L, 760_000L, 45_000L, null, null, null, null), listOf("1:02:03", "12:40", "45", "1:99", "x", "", "1:2:3:4").map(RsMatches::time))
        assertEquals(300, RsMatches.marks((0..999).map { RsMark(it * 2000L) }).size)
    }

    private val full = RsMatches.mark(RsMatches.notIn(RsMatches.link(RsUser(favorites = setOf("P1"), aka = mapOf("P1" to listOf("Old Name"))), "x.mp4", "P1"), "x.mp4", "P2"), "x.mp4", RsMark(7_000, "“Pin” é"))

    @Test fun savedAndExportedRoundTrip() {
        val back = (Ringside.read(Ringside.export(cat, full)) as RsImport.Catalog).user!!
        assertEquals(full, back)
        val o = JSONObject(Ringside.export(cat, full)).getJSONObject("user"); assertFalse("no addresses in it", o.getJSONArray("files").toString().contains("content:"))
        // An older version's file simply has none.
        o.remove("files"); o.remove("aka"); assertEquals(emptyMap<String, RsFile>(), Ringside.userFrom(o).files)
    }

    @Test fun badRecordsAreDropped() {
        val a = JSONArray().put("no").put(JSONObject().put("name", "  ")).put(JSONObject().put("name", 5)).put(JSONObject().put("name", "ok.mp4").put("people", JSONArray(listOf("P1", "X9", "<b>"))).put("not", JSONArray(listOf("P1", "P2")))
            .put("marks", JSONArray().put(JSONObject().put("ms", "soon")).put(JSONObject().put("ms", 1e12).put("label", "z".repeat(900))))).put(JSONObject().put("name", "OK.mkv").put("people", JSONArray(listOf("P3"))))
        val f = Ringside.userFrom(JSONObject().put("files", a).put("aka", JSONObject().put("evil", JSONArray(listOf("Abc Def"))).put("P1", JSONArray(listOf("A", "Good Name", "good  name")))))
        assertEquals(setOf("P1", "P3"), f.files.getValue("ok").people); assertEquals(setOf("P2"), f.files.getValue("ok").not); assertEquals(1, f.files.size)
        assertEquals(RsMark(86_400_000, "z".repeat(120)), f.files.getValue("ok").marks.single()); assertEquals(mapOf("P1" to listOf("Good Name")), f.aka)
    }

    @Test fun importsAddAndUndoTakesBackOnlyThose() {
        val mine = RsMatches.notIn(RsMatches.link(RsUser(), "x.mp4", "P3"), "x.mp4", "P1")
        val i = RsImport.Catalog(cat, full); val (_, u) = Ringside.apply(i, cat, mine)
        assertEquals("your No beats an imported Yes", setOf("P3"), u.files["x"]!!.people); assertEquals(setOf("P1", "P2"), u.files["x"]!!.not); assertEquals(1, u.files["x"]!!.marks.size)
        val d = Ringside.preview(i, cat, mine); assertEquals("the preview says what comes", listOf(1, 1), listOf(d.files, d.names)); assertEquals(0, Ringside.preview(i, cat, u).files)
        val later = RsMatches.mark(u, "x.mp4", RsMark(60_000, "mine"))
        val back = Ringside.undo(Ringside.undoCopy(cat, mine, u), later)!!.second
        assertEquals(mapOf("x" to RsFile("x.mp4", setOf("P3"), setOf("P1"), listOf(RsMark(60_000, "mine")))), back.files); assertTrue(back.aka.isEmpty() && back.favorites.isEmpty())
        assertEquals("importing twice changes nothing", u, Ringside.apply(i, cat, u).second)
    }

    @Test fun selectedExportsHoldOnlyTheirOwn() {
        val u = RsMatches.link(RsMatches.link(full, "x.mp4", "P3"), "other.mp4", "P3")
        val f = (Ringside.read(Ringside.export(cat, u, RsPart.PEOPLE)) as RsImport.Catalog).user!!
        assertEquals(setOf("x"), f.files.keys); assertEquals(setOf("P1"), f.files["x"]!!.people)
        val s = u.copy(shortlist = setOf("V1"), media = mapOf("V1" to listOf(RsMedia("content://a/1", "other.mp4"))))
        assertEquals(setOf("other"), (Ringside.read(Ringside.export(cat, s, RsPart.FOOTAGE)) as RsImport.Catalog).user!!.files.keys)
    }

    @Test fun searchAndOrder() {
        val u = RsMatches.mark(RsMatches.link(RsUser(), "2023-01-01 - One vs Two [C].mp4", "P3"), "2023-01-01 - One vs Two [C].mp4", RsMark(1000, "Steel chair"))
        val r = RsMatches.newestFirst(rows(lib("Undated.mp4", "2023-01-01 - One vs Two [C].mp4", "2025-01-01 - Three [C].mp4"), u))
        assertEquals(listOf("2025", "2023", "Unda"), r.map { it.name.take(4) })
        listOf("nova", "chair", "one two").forEach { q -> assertEquals(q, 1, RsMatches.search(r, cat, q).size) }
        assertEquals(3, RsMatches.search(r, cat, " ").size); assertEquals(0, RsMatches.search(r, cat, "zzz").size)
    }

    @Test fun backReturnsTheWayYouCame() {
        var s = RingsideUi().opened("P1").opened("F:a").opened("F:a").opened("V1"); assertEquals(listOf("P1", "F:a"), s.trail)
        s = s.back(); assertEquals("F:a", s.open); s = s.back(); assertEquals("P1", s.open); s = s.back(); assertNull(s.open); assertNull(s.back().open)
    }

    @Test fun aBigLibraryIsQuick() {
        val c = RsCatalog(cat.root, (1..500).map { p("P$it", "First$it Last$it", "Other$it / Ring Name$it") }, emptyList()); val n = RsMatches.Names(c, emptyMap())
        val t = System.nanoTime(); var k = 0
        repeat(20_000) { k += RsMatches.hits("2024-01-01 - First${it % 500 + 1} Last${it % 500 + 1} vs Ring Name${it % 499 + 1} - Show $it [Channel].mp4", n).size }
        val ms = (System.nanoTime() - t) / 1_000_000; assertTrue(k >= 39_000); assertTrue("took $ms ms", ms < 5_000)
    }
}
