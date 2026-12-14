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
    }

    @Test fun refusesEverythingElse() {
        listOf(
            "https://www.youtube.com/watch?v=1", "https://open.spotify.com/track/x", "http://ok.ru/video/1",
            "https://x.com.evil.test/a/status/1", "https://x.com@evil.test/a/status/1", "https://user:pw@x.com/a/status/1",
            "https://x.com:8443/a/status/1", "https://ok.ru/video/1#t", "https://ok.ru/video/../../etc", "file:///etc/passwd",
            "https://x.com/a/likes", "https://www.reddit.com/r/test/", "ftp://ok.ru/video/1", "not a url", ""
        ).forEach { assertNull(it, CaptureRules.clean(it)) }
    }

    @Test fun findsTheLinkInSharedText() {
        assertEquals("https://x.com/a/status/5", CaptureRules.findIn("Look at this! https://x.com/a/status/5?s=46 lol"))
        assertNull(CaptureRules.findIn("https://www.youtube.com/watch?v=1 and nothing else"))
        assertEquals("https://ok.ru/video/7", CaptureRules.findIn("first https://example.com then (https://ok.ru/video/7)."))
    }

    @Test fun formatsAndOptions() {
        assertTrue(CaptureRules.validFormat(true, "flac")); assertTrue(!CaptureRules.validFormat(true, "exe")); assertTrue(!CaptureRules.validFormat(false, "--exec"))
        val v = CaptureRules.options(false, "720", "/c/%(title)s.%(ext)s").toMap()
        assertEquals("bv*[height<=720]+ba/b[height<=720]", v["-f"]); assertEquals("8G", v["--max-filesize"]); assertTrue("--no-playlist" in v)
        val a = CaptureRules.options(true, "mp3", "/c/x").toMap()
        assertEquals("mp3", a["--audio-format"]); assertTrue("-x" in a)
    }

    @Test fun reasonsHaveNoLinks() {
        assertEquals("Video unavailable", CaptureRules.reason("WARNING: x\nERROR: [Odnoklassniki] 123: Video unavailable"))
        assertTrue("http" !in CaptureRules.reason("ERROR: Unable to download https://ok.ru/video/1: HTTP 403"))
        assertEquals("The source didn't allow this download.", CaptureRules.reason(null))
        assertEquals("Match 1 Final", CaptureRules.title("Match_1_Final_x8abc12.mp4"))
    }
}
