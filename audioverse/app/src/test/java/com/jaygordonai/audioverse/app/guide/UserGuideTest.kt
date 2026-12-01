package com.jaygordonai.audioverse.app.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UserGuideTest {

    @Test
    fun parsesBlocks() {
        val md = """
            # Title

            First line
            continues here.

            ## Steps
            1. One
            2. **Two**

            - a
            - b

            > Tip: be kind

            | Screen | Turn |
            |---|---|
            | Library | Moves |

            ---
        """.trimIndent()
        val b = Markdown.parse(md)
        assertEquals(MdBlock.Heading(1, "Title"), b[0])
        assertEquals(MdBlock.Paragraph("First line continues here."), b[1])
        assertEquals(MdBlock.Heading(2, "Steps"), b[2])
        assertEquals(MdBlock.Numbered(listOf("One", "**Two**")), b[3])
        assertEquals(MdBlock.Bullets(listOf("a", "b")), b[4])
        assertEquals(MdBlock.Quote("Tip: be kind"), b[5])
        assertEquals(MdBlock.Table(listOf("Screen", "Turn"), listOf(listOf("Library", "Moves"))), b[6])
        assertEquals(MdBlock.Rule, b[7])
        assertEquals(8, b.size)
    }

    @Test
    fun inlineStyles() {
        val s = Markdown.inline("Tap **Play** then *wait* for `ok`")
        assertEquals(listOf("Tap ", "Play", " then ", "wait", " for ", "ok"), s.map { it.text })
        assertTrue(s[1].bold)
        assertTrue(s[3].italic)
        assertTrue(s[5].code)
    }

    @Test
    fun underscoresAndStarsInWordsStayLiteral() {
        assertEquals("snake_case and 5 * 3", Markdown.plain("snake_case and 5 * 3"))
        assertEquals("http://", Markdown.plain("**http://**"))
    }

    @Test
    fun linksImagesAndHtmlNeverBecomeLiveContent() {
        assertEquals("Read the docs now", Markdown.plain("Read [the docs](https://example.com) now"))
        assertEquals("Logo: ", Markdown.plain("Logo: ![x](https://example.com/a.png)"))
        assertEquals("Hi alert(1)", Markdown.plain("Hi <script>alert(1)</script>"))
    }

    @Test
    fun titleFallsBackToFileName() {
        assertEquals("Getting started", UserGuide.titleOf("# Getting started\n\nText", "01-x.md"))
        assertEquals("Home server", UserGuide.titleOf("no heading", "10-home-server.md"))
    }

    // ---- the bundled guide ships inside the APK, so anyone who installs it can read it

    private val guideDir = listOf("src/main/assets/guide", "app/src/main/assets/guide").map(::File).first { it.isDirectory }
    private val files get() = guideDir.listFiles { f -> f.name.endsWith(".md") }!!.sortedBy { it.name }

    @Test
    fun everyChapterIsNumberedAndHasATitle() {
        assertTrue(files.size >= 10)
        files.forEach { f ->
            assertTrue(f.name, f.name.matches(Regex("\\d{2}-[a-z0-9-]+\\.md")))
            assertTrue(f.name, f.readText().trimStart().startsWith("# "))
        }
    }

    @Test
    fun guideHoldsNoAddressesOrSecrets() {
        val banned = listOf(
            Regex("https?://[A-Za-z0-9]"),                          // a real web address
            Regex("\\bwww\\.[A-Za-z0-9]"),
            Regex("\\b\\d{1,3}(\\.\\d{1,3}){3}\\b"),                // an IP address
            Regex("(?i)api[_-]?key|access[_-]?token|bearer |secret=|password="),
            Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"), // an email address
            Regex("(?i)\\.m3u8?\\?|/playlist\\?|get\\.php")          // an IPTV playlist link
        )
        files.forEach { f ->
            val text = f.readText()
            banned.forEach { r -> assertFalse("${f.name} matches ${r.pattern}: ${r.find(text)?.value}", r.containsMatchIn(text)) }
        }
    }

    @Test
    fun wholeGuideParses() {
        files.forEach { f -> assertTrue(f.name, Markdown.parse(f.readText()).first() is MdBlock.Heading) }
    }
}
