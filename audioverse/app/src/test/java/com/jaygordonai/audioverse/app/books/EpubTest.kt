package com.jaygordonai.audioverse.app.books

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EpubTest {
    private val container = """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
        <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""

    private fun book(opf: String, extra: Map<String, String> = emptyMap()): Map<String, ByteArray> =
        (mapOf("META-INF/container.xml" to container, "OEBPS/content.opf" to opf) + extra).mapValues { it.value.toByteArray() }

    @Test fun epub3WithNavAndCoverImage() {
        val opf = """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
            <dc:title>Moby-Dick</dc:title><dc:creator>Herman Melville</dc:creator></metadata>
            <manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
            <item id="c" href="images/cover.jpg" media-type="image/jpeg" properties="cover-image"/>
            <item id="ch1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
            <item id="ch2" href="text/ch%202.xhtml" media-type="application/xhtml+xml"/></manifest>
            <spine><itemref idref="ch1"/><itemref idref="ch2"/></spine></package>"""
        val nav = """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol>
            <li><a href="text/ch1.xhtml">Loomings&nbsp;I</a></li><li><a href="text/ch%202.xhtml#x">The Carpet-Bag</a></li></ol></nav></body></html>"""
        val m = book(opf, mapOf("OEBPS/nav.xhtml" to nav))
        val info = Epub.parse { m[it] }!!
        assertEquals("Moby-Dick", info.title)
        assertEquals("Herman Melville", info.author)
        assertEquals("OEBPS/images/cover.jpg", info.coverPath)
        assertEquals(listOf("OEBPS/text/ch1.xhtml", "OEBPS/text/ch 2.xhtml"), info.spine)
        assertEquals("Loomings I", info.toc["OEBPS/text/ch1.xhtml"])
        assertEquals("The Carpet-Bag", info.toc["OEBPS/text/ch 2.xhtml"])
    }

    @Test fun epub2WithMetaCoverAndNcx() {
        val opf = """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="2.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:opf="http://www.idpf.org/2007/opf">
            <dc:title>Frankenstein</dc:title><meta name="cover" content="cov"/></metadata>
            <manifest><item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/><item id="cov" href="cover.png" media-type="image/png"/>
            <item id="a" href="a.html" media-type="application/xhtml+xml"/><item id="skip" href="notes.html" media-type="application/xhtml+xml"/></manifest>
            <spine toc="ncx"><itemref idref="a"/><itemref idref="skip" linear="no"/></spine></package>"""
        val ncx = """<?xml version="1.0"?><ncx xmlns="http://www.daisy.org/z3986/2005/ncx/"><navMap><navPoint id="p1"><navLabel><text>Letter 1</text></navLabel><content src="a.html#s1"/></navPoint></navMap></ncx>"""
        val info = Epub.parse { book(opf, mapOf("OEBPS/toc.ncx" to ncx))[it] }!!
        assertEquals("OEBPS/cover.png", info.coverPath)
        assertNull(info.author)
        assertEquals(listOf("OEBPS/a.html"), info.spine) // linear="no" left out
        assertEquals("Letter 1", info.toc["OEBPS/a.html"])
    }

    @Test fun notAnEpub() {
        assertNull(Epub.parse { null })
    }

    @Test fun normalizesPaths() {
        assertEquals("OEBPS/images/a b.jpg", Epub.normalize("OEBPS/text/../images/a%20b.jpg"))
        assertEquals("x/y.html", Epub.normalize("./x//y.html"))
    }

    @Test fun stripsBookScriptsAndHandlers() {
        val out = Epub.stripScripts("""<p onclick="steal()">Hi</p><script>alert(1)</script><SCRIPT src="x.js"/><img src="a.jpg" onerror='x()'>""")
        assertFalse(out.contains("script", ignoreCase = true))
        assertFalse(out.contains("onclick")); assertFalse(out.contains("onerror"))
        assertTrue(out.contains("<p>Hi</p>"))
    }
}

class BookshelfNameTest {
    @Test fun filenamesBecomeReadableTitles() {
        assertEquals("The great gatsby F Scott", Bookshelf.prettyName("the_great_gatsby-F_Scott.epub"))
        assertEquals("VIXEN Issue 3", Bookshelf.prettyName("VIXEN - Issue 3.pdf"))
    }

    @Test fun idsAreStablePerFile() {
        assertEquals(Bookshelf.idOf("content://x/1"), Bookshelf.idOf("content://x/1"))
        assertTrue(Bookshelf.idOf("content://x/1") != Bookshelf.idOf("content://x/2"))
    }
}

class HomeTvKeyTest {
    @Test fun apiKeysAreStrippedFromStreamUrls() {
        val s = com.jaygordonai.audioverse.app.server.HomeServer
        assertEquals("http://10.0.0.2:8096/videos/1/master.m3u8?MediaSourceId=a&PlaySessionId=b",
            s.stripKey("http://10.0.0.2:8096/videos/1/master.m3u8?MediaSourceId=a&api_key=SECRET&PlaySessionId=b"))
        assertEquals("http://h/x", s.stripKey("http://h/x?ApiKey=SECRET"))
        assertEquals("http://h/x?a=1", s.stripKey("http://h/x?a=1&X-Emby-Token=SECRET"))
        assertTrue(!s.stripKey("http://h/x?API_KEY=s&b=2").contains("s&"))
    }
}
