package com.jaygordonai.audioverse.app.books

import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import java.net.URLDecoder
import javax.xml.parsers.DocumentBuilderFactory

/** What a reader needs from an EPUB: title, author, cover path, chapters in reading order, and their titles. */
data class EpubInfo(
    val title: String?,
    val author: String?,
    val coverPath: String?,
    /** Zip paths of the chapters, in reading (spine) order. */
    val spine: List<String>,
    /** Zip path (no #fragment) → table-of-contents title. */
    val toc: Map<String, String>
)

/**
 * EPUB 2 / 3 package reader. Pure JVM (javax.xml), so it is unit tested without a device.
 * [read] returns a zip entry's bytes by its path, or null.
 */
object Epub {

    fun parse(read: (String) -> ByteArray?): EpubInfo? {
        val container = read("META-INF/container.xml")?.let { xml(it) } ?: return null
        val opfPath = container.getElementsByTagNameNS("*", "rootfile").let { if (it.length > 0) (it.item(0) as Element).getAttribute("full-path") else null }
            ?.takeIf { it.isNotBlank() } ?: return null
        val opf = read(opfPath)?.let { xml(it) } ?: return null
        val base = opfPath.substringBeforeLast('/', "")
        fun resolve(href: String) = normalize(if (base.isEmpty()) href else "$base/$href")

        fun firstText(tag: String) = opf.getElementsByTagNameNS("*", tag).let { if (it.length > 0) it.item(0).textContent?.trim()?.takeIf { s -> s.isNotEmpty() } else null }
        val title = firstText("title")
        val author = firstText("creator")

        data class Item(val id: String, val href: String, val type: String, val props: String)
        val items = HashMap<String, Item>()
        val manifest = opf.getElementsByTagNameNS("*", "item")
        for (i in 0 until manifest.length) {
            val e = manifest.item(i) as Element
            val id = e.getAttribute("id"); val href = e.getAttribute("href")
            if (id.isNotEmpty() && href.isNotEmpty()) items[id] = Item(id, resolve(href), e.getAttribute("media-type"), e.getAttribute("properties"))
        }

        // cover: EPUB 3 properties="cover-image", else EPUB 2 <meta name="cover" content="id">, else an image named like "cover"
        var cover = items.values.firstOrNull { "cover-image" in it.props.split(' ') }?.href
        if (cover == null) {
            val metas = opf.getElementsByTagNameNS("*", "meta")
            for (i in 0 until metas.length) {
                val e = metas.item(i) as Element
                if (e.getAttribute("name") == "cover") { cover = items[e.getAttribute("content")]?.href; break }
            }
        }
        if (cover == null) cover = items.values.firstOrNull { it.type.startsWith("image/") && it.href.substringAfterLast('/').contains("cover", true) }?.href

        val spine = ArrayList<String>()
        val refs = opf.getElementsByTagNameNS("*", "itemref")
        for (i in 0 until refs.length) {
            val e = refs.item(i) as Element
            if (e.getAttribute("linear") == "no") continue
            items[e.getAttribute("idref")]?.let { if (it.type.contains("html") || it.type.isEmpty()) spine += it.href }
        }

        // table of contents: EPUB 3 nav document, else EPUB 2 NCX
        val toc = LinkedHashMap<String, String>()
        items.values.firstOrNull { "nav" in it.props.split(' ') }?.let { nav ->
            val navBase = nav.href.substringBeforeLast('/', "")
            read(nav.href)?.let { xml(it) }?.let { doc ->
                val links = doc.getElementsByTagNameNS("*", "a")
                for (i in 0 until links.length) {
                    val a = links.item(i) as Element
                    val href = a.getAttribute("href").substringBefore('#')
                    val text = a.textContent?.trim()?.replace(Regex("\\s+"), " ")
                    if (href.isNotEmpty() && !text.isNullOrEmpty()) toc.putIfAbsent(normalize(if (navBase.isEmpty()) href else "$navBase/$href"), text)
                }
            }
        }
        if (toc.isEmpty()) {
            val ncxId = (opf.getElementsByTagNameNS("*", "spine").item(0) as? Element)?.getAttribute("toc")
            val ncx = items[ncxId ?: ""] ?: items.values.firstOrNull { it.type == "application/x-dtbncx+xml" }
            ncx?.let { n ->
                val ncxBase = n.href.substringBeforeLast('/', "")
                read(n.href)?.let { xml(it) }?.let { doc ->
                    val points = doc.getElementsByTagNameNS("*", "navPoint")
                    for (i in 0 until points.length) {
                        val p = points.item(i) as Element
                        val label = (p.getElementsByTagNameNS("*", "text").item(0))?.textContent?.trim()
                        val src = (p.getElementsByTagNameNS("*", "content").item(0) as? Element)?.getAttribute("src")?.substringBefore('#')
                        if (!label.isNullOrEmpty() && !src.isNullOrEmpty()) toc.putIfAbsent(normalize(if (ncxBase.isEmpty()) src else "$ncxBase/$src"), label)
                    }
                }
            }
        }
        if (spine.isEmpty()) return null
        return EpubInfo(title, author, cover, spine, toc)
    }

    /** "OEBPS/text/../images/a%20b.jpg" → "OEBPS/images/a b.jpg". */
    fun normalize(path: String): String {
        val decoded = try { URLDecoder.decode(path.replace("+", "%2B"), "UTF-8") } catch (_: Exception) { path }
        val out = ArrayList<String>()
        for (part in decoded.split('/')) when (part) { "", "." -> {}; ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1); else -> out += part }
        return out.joinToString("/")
    }

    /** Chapter XHTML with its own scripts removed (the reader never runs book scripts). */
    fun stripScripts(html: String): String =
        html.replace(Regex("(?is)<script\\b.*?</script\\s*>"), "").replace(Regex("(?is)<script\\b[^>]*/>"), "")
            .replace(Regex("(?i)\\son[a-z]+\\s*=\\s*(\"[^\"]*\"|'[^']*')"), "")

    private fun xml(bytes: ByteArray): org.w3c.dom.Document? = try {
        val f = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            // no external entities or DTDs (XXE-safe)
            try { setFeature("http://apache.org/xml/features/disallow-doctype-decl", false) } catch (_: Exception) { }
            try { setFeature("http://xml.org/sax/features/external-general-entities", false) } catch (_: Exception) { }
            try { setFeature("http://xml.org/sax/features/external-parameter-entities", false) } catch (_: Exception) { }
            isExpandEntityReferences = false
        }
        val b = f.newDocumentBuilder()
        b.setEntityResolver { _, _ -> InputSource(StringReader("")) }
        // XHTML entities like &nbsp; aren't XML: swap the common ones so nav documents still parse
        val text = String(bytes, Charsets.UTF_8).replace("&nbsp;", "&#160;").replace("&mdash;", "&#8212;").replace("&ndash;", "&#8211;")
            .replace("&rsquo;", "&#8217;").replace("&lsquo;", "&#8216;").replace("&ldquo;", "&#8220;").replace("&rdquo;", "&#8221;").replace("&hellip;", "&#8230;")
        b.parse(InputSource(StringReader(text)))
    } catch (_: Exception) { null }
}
