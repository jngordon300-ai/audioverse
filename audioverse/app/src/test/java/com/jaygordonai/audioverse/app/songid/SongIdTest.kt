package com.jaygordonai.audioverse.app.songid

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SongIdTest {
    @Test fun questionNamesTheSongAndArtistAndAsksNoLyrics() {
        val q = SongId.question("Ain't No Half-Steppin'", "Big Daddy Kane")
        assertTrue(q.contains("\"Ain't No Half-Steppin'\" by Big Daddy Kane"))
        assertFalse(q.contains("lyrics", ignoreCase = true))
    }

    @Test fun questionWorksWithoutArtist() {
        val q = SongId.question("Mystery Jam", null)
        assertTrue(q.contains("\"Mystery Jam\""))
        assertFalse(q.contains(" by "))
    }
}
