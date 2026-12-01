package com.jaygordonai.audioverse.app.guide

/**
 * A deliberately small Markdown reader for the bundled user guide.
 *
 * Supports headings (#, ##, ###), paragraphs, "-"/"*" bullets, "1." numbered lists, "> " quotes,
 * "---" rules, fenced code blocks and simple pipe tables, plus **bold**, *italic* and `code` inline.
 *
 * It never fetches anything: images are dropped, links keep only their text, and raw HTML is shown
 * as plain text. That is why the guide doesn't use a third-party renderer or a WebView.
 */
sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Bullets(val items: List<String>) : MdBlock
    data class Numbered(val items: List<String>) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class Code(val text: String) : MdBlock
    data class Table(val header: List<String>, val rows: List<List<String>>) : MdBlock
    data object Rule : MdBlock
}

data class MdSpan(val text: String, val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false)

object Markdown {

    private val numbered = Regex("^\\d{1,3}[.)]\\s+(.*)$")
    private val bullet = Regex("^[-*+]\\s+(.*)$")
    private val tableSep = Regex("^\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?$")

    fun parse(src: String): List<MdBlock> {
        val lines = src.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = ArrayList<MdBlock>()
        val para = StringBuilder()
        fun flush() { if (para.isNotBlank()) out += MdBlock.Paragraph(para.toString().trim()); para.clear() }

        var i = 0
        while (i < lines.size) {
            val raw = lines[i]
            val line = raw.trim()
            when {
                line.isEmpty() -> { flush(); i++ }
                line.startsWith("```") -> {
                    flush()
                    val code = StringBuilder()
                    i++
                    while (i < lines.size && !lines[i].trim().startsWith("```")) { code.appendLine(lines[i]); i++ }
                    i++ // closing fence (or end of file)
                    out += MdBlock.Code(code.toString().trimEnd())
                }
                line.startsWith("#") && line.trimStart('#').startsWith(" ") -> {
                    flush()
                    val level = line.takeWhile { it == '#' }.length.coerceIn(1, 3)
                    out += MdBlock.Heading(level, line.trimStart('#').trim().trimEnd('#').trim())
                    i++
                }
                line.matches(Regex("^(-{3,}|\\*{3,}|_{3,})$")) -> { flush(); out += MdBlock.Rule; i++ }
                line.startsWith(">") -> {
                    flush()
                    val q = StringBuilder()
                    while (i < lines.size && lines[i].trim().startsWith(">")) { q.append(lines[i].trim().removePrefix(">").trim()).append(' '); i++ }
                    out += MdBlock.Quote(q.toString().trim())
                }
                line.startsWith("|") -> {
                    flush()
                    val rows = ArrayList<List<String>>()
                    while (i < lines.size && lines[i].trim().startsWith("|")) {
                        val r = lines[i].trim()
                        if (!tableSep.matches(r)) rows += cells(r)
                        i++
                    }
                    if (rows.isNotEmpty()) out += MdBlock.Table(rows.first(), rows.drop(1))
                }
                bullet.matches(line) -> {
                    flush()
                    val items = ArrayList<String>()
                    while (i < lines.size) {
                        val l = lines[i].trim()
                        val m = bullet.matchEntire(l)
                        if (m != null) { items += m.groupValues[1].trim(); i++ }
                        else if (l.isNotEmpty() && items.isNotEmpty() && lines[i].startsWith("  ")) { items[items.size - 1] = items.last() + " " + l; i++ }
                        else break
                    }
                    out += MdBlock.Bullets(items)
                }
                numbered.matches(line) -> {
                    flush()
                    val items = ArrayList<String>()
                    while (i < lines.size) {
                        val l = lines[i].trim()
                        val m = numbered.matchEntire(l)
                        if (m != null) { items += m.groupValues[1].trim(); i++ }
                        else if (l.isNotEmpty() && items.isNotEmpty() && lines[i].startsWith("  ")) { items[items.size - 1] = items.last() + " " + l; i++ }
                        else break
                    }
                    out += MdBlock.Numbered(items)
                }
                else -> { if (para.isNotEmpty()) para.append(' '); para.append(line); i++ }
            }
        }
        flush()
        return out
    }

    private fun cells(row: String): List<String> =
        row.trim().removePrefix("|").removeSuffix("|").split('|').map { it.trim() }

    /** Splits a line into styled runs. Links become their text; images and HTML tags are dropped. */
    fun inline(text: String): List<MdSpan> {
        val clean = text
            .replace(Regex("!\\[[^\\]]*]\\([^)]*\\)"), "")          // images: never loaded
            .replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1")       // links: text only, not tappable
            .replace(Regex("<[^>]{1,200}>"), "")                    // raw HTML tags
        val out = ArrayList<MdSpan>()
        val buf = StringBuilder()
        var bold = false
        var italic = false
        var i = 0
        fun emit() { if (buf.isNotEmpty()) { out += MdSpan(buf.toString(), bold, italic); buf.clear() } }
        while (i < clean.length) {
            val c = clean[i]
            when {
                c == '\\' && i + 1 < clean.length -> { buf.append(clean[i + 1]); i += 2 }
                c == '`' -> {
                    val end = clean.indexOf('`', i + 1)
                    if (end > i) { emit(); out += MdSpan(clean.substring(i + 1, end), bold, italic, code = true); i = end + 1 }
                    else { buf.append(c); i++ }
                }
                clean.startsWith("**", i) || clean.startsWith("__", i) -> { emit(); bold = !bold; i += 2 }
                (c == '*' || c == '_') && isEmphasis(clean, i) -> { emit(); italic = !italic; i++ }
                else -> { buf.append(c); i++ }
            }
        }
        emit()
        return out
    }

    /** A single * or _ only toggles italic when it hugs a word, so "5 * 3" and snake_case stay literal. */
    private fun isEmphasis(s: String, i: Int): Boolean {
        val before = s.getOrNull(i - 1)
        val after = s.getOrNull(i + 1)
        val opens = after != null && !after.isWhitespace() && (before == null || !before.isLetterOrDigit())
        val closes = before != null && !before.isWhitespace() && (after == null || !after.isLetterOrDigit())
        return opens || closes
    }

    /** Text with markup removed, for titles and blurbs. */
    fun plain(text: String): String = inline(text).joinToString("") { it.text }
}
