package com.jaygordonai.audioverse.app.iptv

import org.xmlpull.v1.XmlPullParser
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * XMLTV guide for IPTV sources (Xtream's xmltv.php, or a guide link added to a playlist / add-on).
 * Streamed with a pull parser so a 100 MB guide never sits in memory; keeps only the channels in
 * the current list and a 13-hour window. Keyed by lower-case tvg-id.
 */
object Epg {
    data class Prog(val start: Long, val stop: Long, val title: String)

    fun key(id: String?) = id?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

    fun parse(p: XmlPullParser, wanted: Set<String>, from: Long, to: Long, maxPerChannel: Int = 24): Map<String, List<Prog>> {
        val fmt = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
        val fmtNoZone = SimpleDateFormat("yyyyMMddHHmmss", Locale.US)
        fun time(v: String?): Long {
            val t = v?.trim() ?: return 0
            return runCatching { fmt.parse(t)!!.time }.recoverCatching { fmtNoZone.parse(t.take(14))!!.time }.getOrDefault(0)
        }
        val out = HashMap<String, MutableList<Prog>>()
        var ch: String? = null; var start = 0L; var stop = 0L; var title = StringBuilder(); var inTitle = false; var inProg = false
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "programme" -> {
                        ch = key(p.getAttributeValue(null, "channel"))
                        inProg = ch != null && ch in wanted
                        if (inProg) { start = time(p.getAttributeValue(null, "start")); stop = time(p.getAttributeValue(null, "stop")); title = StringBuilder() }
                    }
                    "title" -> inTitle = inProg && title.isEmpty()
                }
                XmlPullParser.TEXT -> if (inTitle) title.append(p.text)
                XmlPullParser.END_TAG -> when (p.name) {
                    "title" -> inTitle = false
                    "programme" -> {
                        val c = ch
                        if (inProg && c != null && stop > from && start < to && title.isNotBlank()) {
                            val l = out.getOrPut(c) { ArrayList() }
                            if (l.size < maxPerChannel) l += Prog(start, stop, title.toString().trim().take(100))
                        }
                        inProg = false
                    }
                }
            }
            ev = p.next()
        }
        return out.mapValues { (_, v) -> v.sortedBy { it.start } }
    }

    /** "Now: Title · Next 9:00 PM Title" for a channel row, or null without guide data. */
    fun nowNext(list: List<Prog>?, now: Long, timeFmt: (Long) -> String): String? {
        if (list.isNullOrEmpty()) return null
        val cur = list.firstOrNull { it.start <= now && it.stop > now }
        val next = list.firstOrNull { it.start >= (cur?.stop ?: now) }
        return listOfNotNull(cur?.let { "Now: ${it.title}" }, next?.let { "Next ${timeFmt(it.start)} ${it.title}" }).joinToString(" · ").ifEmpty { null }
    }
}
