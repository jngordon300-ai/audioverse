package com.jaygordonai.audioverse.app.dj

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CratesTest {
    data class Song(val title: String, val artist: String)

    @Test fun normStripsFeatAndAccents() {
        assertEquals("crazy in love", Crates.norm("Crazy in Love (feat. Jay-Z)"))
        assertEquals(Crates.norm("Beyonce"), Crates.norm("Beyoncé"))
        assertEquals("nice and slow", Crates.norm("Nice & Slow"))
    }

    @Test fun parsesPastedLinesWithoutTreatingSlashAsPath() {
        val c = Crates.parseText("Usher - Nice & Slow\nMethod Man & Mary J. Blige - I'll Be There for You/You're All I Need to Get By\nhttps://open.spotify.com/track/x\nAdorn by Miguel")
        assertEquals(3, c.tracks.size); assertEquals(1, c.skipped)
        assertEquals("I'll Be There for You/You're All I Need to Get By", c.tracks[1].title)
        assertEquals("Miguel", c.tracks[2].artist)
    }

    @Test fun parsesM3uAndCsv() {
        val m = Crates.parseText("#EXTM3U\n#EXTINF:240,Ginuwine - So Anxious\n/music/x.mp3\n")
        assertEquals("So Anxious", m.tracks[0].title); assertEquals(240_000L, m.tracks[0].ms)
        val c = Crates.parseText("\"Track URI\",\"Track Name\",\"Artist Name(s)\",\"Album Name\",\"Duration (ms)\"\n\"u\",\"Adorn\",\"Miguel\",\"Kaleidoscope, Dream\",\"193000\"\n")
        assertEquals("Adorn", c.tracks[0].title); assertEquals("Kaleidoscope, Dream", c.tracks[0].album); assertEquals(193_000L, c.tracks[0].ms)
    }

    @Test fun matchesExactCloseAndMissing() {
        val lib = listOf(Song("Crazy in Love (feat. Jay-Z)", "Beyoncé"), Song("I'll Be There for You/You're All I Need to Get By", "Method Man"))
        val tr = listOf(Crates.track("Crazy in Love", "Beyonce")!!, Crates.track("I'll Be There for You/You're All I Need to Get By", "Method Man & Mary J. Blige")!!, Crates.track("So Anxious", "Ginuwine")!!)
        val m = Crates.match(tr, lib, { it.title }, { it.artist })
        assertEquals("exact", m[0].how); assertEquals("close", m[1].how); assertNull(m[2].song)
    }

    @Test fun splitUsesDeckTagElseAlternates() {
        assertEquals(DeckId.B, Crates.splitDeck(CrateTrack("x", "", deck = "B"), 0))
        assertEquals(DeckId.A, Crates.splitDeck(CrateTrack("x", ""), 0)); assertEquals(DeckId.B, Crates.splitDeck(CrateTrack("x", ""), 1))
    }

    @Test fun timesParseAndFormat() {
        assertEquals(222_500L, Crates.parseTime("3:42.5")); assertEquals(16_000L, Crates.parseTime("16"))
        assertNull(Crates.parseTime(" ")); assertEquals(-1L, Crates.parseTime("abc"))
        assertEquals("3:42.5", Crates.formatTime(222_500))
    }

    @Test fun rejectsBadMixPointsAndBlankTitles() {
        assertNull(Crates.track("  ", "x"))
        val t = Crates.track("a", "b", mixIn = -5, mixOut = 99_000_000)!!
        assertNull(t.mixIn); assertNull(t.mixOut)
        assertTrue(Crates.fileName("Hip Hop in Love/../x", ".m3u8").startsWith("Hip Hop in Love"))
    }
}
