package com.jaygordonai.audioverse.app.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureRulesTest {
    @Test fun allowsPublicPostsAndStripsQuery() {
        assertEquals("https://x.com/user/status/123", CaptureRules.clean("https://x.com/user/status/123?s=20&t=abc"))
        assertEquals("https://www.reddit.com/r/test/comments/abc123/title/", CaptureRules.clean("https://www.reddit.com/r/test/comments/abc123/title/"))
        assertEquals("https://ok.ru/video/123456", CaptureRules.clean("https://ok.ru/video/123456"))
        assertEquals("https://m.ok.ru/video/9", CaptureRules.clean("https://m.ok.ru/video/9"))
        assertEquals("https://dai.ly/x8abc", CaptureRules.clean("https://dai.ly/x8abc"))
        assertEquals("https://www.youtube.com/watch?v=Mr7Z55xg3tQ", CaptureRules.clean("youtu.be/Mr7Z55xg3tQ"))
        assertEquals("https://www.youtube.com/watch?v=Mr7Z55xg3tQ", CaptureRules.clean("https://music.youtube.com/watch?v=Mr7Z55xg3tQ&list=RDAMx&si=abc"))
        assertEquals(true, CaptureRules.normalize("https://www.youtube.com/playlist?list=PLrAXtmErZgOeiKm4sgNOknGvNjby9efdf")?.playlist)
        assertEquals("https://rumble.com/v7jsx26-456525150.html", CaptureRules.clean("https://rumble.com/v7jsx26-456525150.html"))
        assertEquals("https://streamable.com/3jwu3p", CaptureRules.clean("streamable.com/3jwu3p"))
        assertEquals("https://www.dailymotion.com/video/k1lUVAejzocFjHNDFaK", CaptureRules.clean("https://www.dailymotion.com/video/k1lUVAejzocFjHNDFaK"))
    }

    @Test fun refusesEverythingElse() {
        listOf(
            "https://open.spotify.com/track/x", "http://ok.ru/video/1",
            "https://x.com.evil.test/a/status/1", "https://x.com@evil.test/a/status/1", "https://user:pw@x.com/a/status/1",
            "https://x.com:8443/a/status/1", "https://www.youtube.com/watch?v=short", "https://youtube.com.evil.io/watch?v=Mr7Z55xg3tQ", "https://rumble.com/c/x", "https://ok.ru/video/../../etc", "file:///etc/passwd",
            "https://x.com/a/likes", "https://www.reddit.com/r/test/", "ftp://ok.ru/video/1", "not a url", ""
        ).forEach { assertNull(it, CaptureRules.clean(it)) }
    }

    @Test fun findsTheLinkInSharedText() {
        assertEquals("https://x.com/a/status/5", CaptureRules.findIn("Look at this! https://x.com/a/status/5?s=46 lol"))
        assertNull(CaptureRules.findIn("https://open.spotify.com/track/4PsaApc5iofYxUCPVezNLQ and nothing else"))
        assertEquals("https://ok.ru/video/7", CaptureRules.findIn("first https://example.com then (https://ok.ru/video/7)."))
    }

    @Test fun formatsAndOptions() {
        assertTrue(CaptureRules.validFormat(true, "flac")); assertTrue(!CaptureRules.validFormat(true, "exe")); assertTrue(!CaptureRules.validFormat(false, "--exec"))
        val v = CaptureRules.options(false, "720", "/c").toMap()
        assertEquals("bv*[height<=720]+ba/b[height<=720]", v["-f"]); assertEquals("8G", v["--max-filesize"]); assertTrue("--no-playlist" in v)
        val a = CaptureRules.options(true, "mp3", "/c").toMap()
        assertEquals("mp3", a["--audio-format"]); assertTrue("-x" in a)
        val pl = CaptureRules.options(true, "mp3", "/c", playlist = true).toMap()
        assertEquals("1:200", pl["--playlist-items"]); assertTrue("--yes-playlist" in pl && "--no-playlist" !in pl)
        assertTrue(CaptureRules.refusal("https://open.spotify.com/track/x").contains("DRM"))
        assertTrue(CaptureRules.reason("ERROR: [youtube] abc: Sign in to confirm you're not a bot").contains("bot"))
    }

    @Test fun reasonsHaveNoLinks() {
        assertEquals("Video unavailable", CaptureRules.reason("WARNING: x\nERROR: [Odnoklassniki] 123: Video unavailable"))
        assertTrue("http" !in CaptureRules.reason("ERROR: Unable to download https://ok.ru/video/1: HTTP 403"))
        assertEquals("The source didn't allow this download.", CaptureRules.reason(null))
        assertEquals("Match 1 Final", CaptureRules.title("Match_1_Final_x8abc12.mp4"))
    }
}
