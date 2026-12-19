package com.jaygordonai.audioverse.app.tv

import android.content.Context
import android.media.MediaCodecList
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.IOException
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Antenna TV straight from Tablo2Plex on the Mac (port 8181), no Emby in between.
 * Tablo2Plex publishes /lineup.json (channels) and /guide.xml (XMLTV listings). It has no login,
 * so it must stay on the home network / Tailscale only; AudioVerse never sends it any credentials.
 * The channel list and guide are cached so the guide still shows when the Mac is unreachable.
 */
object TabloDirect {
    const val ID = -300L
    const val NAME = "Antenna · Tablo direct"
    const val SCHEME = "tablo:"
    const val PORT = 8181
    const val INSTALLED_TUNERS = 4

    data class Channel(val number: String, val name: String, val ota: Boolean, val url: String, val category: String, val guideId: String = number) {
        /** Antenna: "10.1  NBC"; Tablo streaming channels have long internal numbers, so just the name. */
        val label get() = if (ota) "$number  $name" else name
        override fun toString() = "TabloChannel($number $name)"
    }
    data class Program(val start: Long, val stop: Long, val title: String, val subtitle: String, val desc: String, val isNew: Boolean, val isLive: Boolean)
    data class Guide(val channels: List<Channel>, val programs: Map<String, List<Program>>, val fetchedAt: Long, val fromCache: Boolean)

    private val http = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    /** Short connect timeout for trying each saved address in turn. */
    private val probe = http.newBuilder().connectTimeout(2500, TimeUnit.MILLISECONDS).readTimeout(8, TimeUnit.SECONDS).build()

    private fun prefs(c: Context) = c.getSharedPreferences("audioverse_tablo", Context.MODE_PRIVATE)
    /**
     * Addresses of the Mac running Tablo2Plex ("host" or "host:port"; private only), tried in order with the
     * last one that worked first. A Mac on two home routers plus Tailscale has three, e.g. Google Wifi, the ISP router, Tailscale.
     */
    fun hosts(c: Context): List<String> {
        val p = prefs(c)
        val list = (p.getString("hosts", null) ?: p.getString("host", null) ?: "").split('\n', ',', ' ').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val last = p.getString("last_ok", null)
        return if (last != null && last in list) listOf(last) + (list - last) else list
    }
    fun host(c: Context): String? = hosts(c).firstOrNull()
    fun setHosts(c: Context, list: List<String>) = prefs(c).edit().putString("hosts", list.joinToString("\n").ifEmpty { null }).remove("host").remove("last_ok").commit() // written to disk before Tablo starts loading
    fun setHost(c: Context, h: String?) = setHosts(c, listOfNotNull(h?.trim()?.takeIf { it.isNotEmpty() }))
    private fun markWorking(c: Context, h: String) = prefs(c).edit().putString("last_ok", h).apply()
    /** The address that answered last (shown on screen). */
    fun lastWorking(c: Context): String? = prefs(c).getString("last_ok", null)

    /** Only private / Tailscale addresses: port 8181 has no password and must never be used over the internet. */
    fun isPrivate(host: String): Boolean {
        val h = host.substringBefore(':').lowercase()
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".ts.net")) return true
        val p = h.split('.').mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return !h.contains('.')   // a bare machine name on the LAN
        return p[0] == 10 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31) || (p[0] == 100 && p[1] in 64..127) || p[0] == 127
    }

    fun base(host: String) = "http://" + (if (host.contains(':')) host else "$host:$PORT")

    /** Display number: Tablo2Plex sends "1011" for 10.1 (major, minor, then a trailing 1). */
    fun displayNumber(guideNumber: String, ota: Boolean): String =
        if (ota && guideNumber.length >= 3 && guideNumber.all { it.isDigit() }) guideNumber.dropLast(2) + "." + guideNumber[guideNumber.length - 2] else guideNumber

    private val news = Regex("NEWS|CNN|BLOOMBERG|CHEDDAR|NEWSMAX|FOXWX|ACCUWEATHER|NTDA|COURTTV", RegexOption.IGNORE_CASE)
    private val sports = Regex("SPORT|NASCAR|PAC12|BOXING|DRAFTKINGS|STADIUM|BEIN|TEAMUSA|WPOKER|FUBO|TDN|WSN|OUTSIDE", RegexOption.IGNORE_CASE)
    private val movies = Regex("MVIES|MOVIE|CINEMA|AMCFAST|ACTION|DOVE|GRIT|CHARGE|COMET|PUREFLIX|WILDWEST", RegexOption.IGNORE_CASE)
    private val spanish = Regex("^(UNI|TELE|TLEX|ESTRELLA.*|LATINATION|GUSTOESP|BOUNCEXL)$", RegexOption.IGNORE_CASE)

    fun category(name: String, ota: Boolean): String = when {
        spanish.containsMatchIn(name) -> "Español"
        news.containsMatchIn(name) -> "News"
        sports.containsMatchIn(name) -> "Sports"
        movies.containsMatchIn(name) -> "Movies"
        ota -> "Local antenna"
        else -> "Tablo streaming"
    }

    /** Parses lineup.json; stream links are rewritten to the address this phone can reach. */
    fun parseLineup(json: String, base: String): List<Channel> {
        val a = JSONArray(json); val out = ArrayList<Channel>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val gn = o.optString("GuideNumber"); val name = o.optString("GuideName"); if (name.isBlank()) continue
            val ota = o.optString("type") == "ota"
            val path = o.optString("URL").substringAfter("://", "").substringAfter('/', "")
            if (!path.startsWith("channel/")) continue
            out += Channel(displayNumber(gn, ota), name, ota, "$base/$path", category(name, ota), gn)
        }
        return out
    }

    private val xmltv = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)

    /** Parses XMLTV, keeping only programs that overlap [from, to) (epoch ms). Keyed by display number. */
    fun parseGuide(xml: String, channels: List<Channel>, from: Long, to: Long): Map<String, List<Program>> {
        val idToNumber = HashMap<String, String>(channels.associate { it.guideId to it.number })
        val p = XmlPullParserFactory.newInstance().newPullParser().apply { setInput(StringReader(xml)) }
        val out = HashMap<String, MutableList<Program>>()
        var ev = p.eventType
        var chId: String? = null; var start = 0L; var stop = 0L
        var title = ""; var sub = ""; var desc = ""; var isNew = false; var isLive = false; var field: String? = null
        val names = channels.groupBy { it.name }.filterValues { it.size == 1 }.mapValues { it.value[0] }
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "channel" -> { chId = p.getAttributeValue(null, "id"); field = "chan" }
                    "display-name" -> if (field == "chan") field = "dn"
                    "programme" -> {
                        chId = p.getAttributeValue(null, "channel")
                        start = runCatching { xmltv.parse(p.getAttributeValue(null, "start"))!!.time }.getOrDefault(0)
                        stop = runCatching { xmltv.parse(p.getAttributeValue(null, "stop"))!!.time }.getOrDefault(0)
                        title = ""; sub = ""; desc = ""; isNew = false; isLive = false; field = "prog"
                    }
                    "title" -> field = "title"; "sub-title" -> field = "sub"; "desc" -> field = "desc"
                    "new" -> isNew = true; "live" -> isLive = true
                }
                XmlPullParser.TEXT -> when (field) {
                    "dn" -> { val n = p.text.trim(); chId?.let { id -> names[n]?.let { idToNumber.putIfAbsent(id, it.number) } } }
                    "title" -> title += p.text; "sub" -> sub += p.text; "desc" -> desc += p.text
                }
                XmlPullParser.END_TAG -> when (p.name) {
                    "display-name" -> field = "chan"
                    "channel" -> field = null
                    "title", "sub-title", "desc" -> field = "prog"
                    "programme" -> {
                        val num = chId?.let { idToNumber[it] }
                        if (num != null && stop > from && start < to && title.isNotBlank())
                            out.getOrPut(num) { ArrayList() } += Program(start, stop, title.trim().take(120), sub.trim().take(120), desc.trim().take(400), isNew, isLive)
                        field = null
                    }
                }
            }
            ev = p.next()
        }
        return out.mapValues { (_, v) -> v.sortedBy { it.start } }
    }

    private fun get(url: String, max: Long, client: OkHttpClient = http): String = client.newCall(Request.Builder().url(url).header("User-Agent", "AudioVerse").build()).execute().use { r ->
        if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
        val b = r.body ?: throw IOException("empty")
        if (b.contentLength() > max) throw IOException("too large")
        b.string()
    }

    private fun cacheDir(c: Context) = File(c.filesDir, "tablo").apply { mkdirs() }

    /** Lineup + 12 hours of guide. Falls back to the cached copy when the Mac can't be reached. */
    fun load(c: Context, hoursAhead: Int = 12): Guide {
        val all = hosts(c)
        if (all.isEmpty()) throw IOException("Set the Tablo2Plex address first (your Mac Mini's home or Tailscale address).")
        val list = all.filter { isPrivate(it) }
        if (list.isEmpty()) throw IOException("Tablo2Plex has no password, so AudioVerse only uses it on a home or Tailscale address.")
        val dir = cacheDir(c)
        val now = System.currentTimeMillis(); val from = now - 3_600_000L; val to = now + hoursAhead * 3_600_000L
        var base = base(list.first())
        return try {
            // Try each saved address; the first that answers wins and is tried first next time.
            var lineupJson: String? = null
            for (h in list) {
                val b = base(h)
                lineupJson = runCatching { get("$b/lineup.json", 4L * 1024 * 1024, probe) }.getOrNull()
                if (lineupJson != null) { base = b; markWorking(c, h); break }
            }
            if (lineupJson == null) throw IOException("none")
            val ch = parseLineup(lineupJson, base)
            File(dir, "lineup.json").writeText(lineupJson)
            val guideFile = File(dir, "guide.xml")
            val xml = if (!guideFile.exists() || now - guideFile.lastModified() > 3 * 3_600_000L)
                runCatching { get("$base/guide.xml", 32L * 1024 * 1024).also { guideFile.writeText(it) } }.getOrElse { if (guideFile.exists()) guideFile.readText() else "" }
            else guideFile.readText()
            Guide(ch, if (xml.isEmpty()) emptyMap() else parseGuide(xml, ch, from, to), now, fromCache = false)
        } catch (e: IOException) {
            val lj = File(dir, "lineup.json"); val gx = File(dir, "guide.xml")
            if (!lj.exists()) throw IOException("Can't reach Tablo2Plex at " + list.joinToString(" or ") + ". Is the Mac Mini on, and are you home or on Tailscale?")
            val ch = parseLineup(lj.readText(), base)
            Guide(ch, if (gx.exists()) parseGuide(gx.readText(), ch, from, to) else emptyMap(), lj.lastModified(), fromCache = true)
        }
    }

    /** Can this device decode antenna TV (MPEG-2 video + Dolby AC-3 audio) without the server converting it? */
    data class Decoders(val mpeg2: Boolean, val ac3: Boolean) { val ok get() = mpeg2 && ac3 }
    fun decoders(): Decoders {
        val infos = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filter { !it.isEncoder }
        fun has(mime: String) = infos.any { i -> i.supportedTypes.any { it.equals(mime, true) } }
        return Decoders(has("video/mpeg2"), has("audio/ac3") || has("audio/eac3"))
    }
}
