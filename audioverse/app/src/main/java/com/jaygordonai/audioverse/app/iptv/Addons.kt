package com.jaygordonai.audioverse.app.iptv

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

/**
 * Custom TV add-ons in the open Stremio add-on format: a manifest.json that lists catalogs,
 * catalog/{type}/{id}.json pages of channels, and stream/{type}/{id}.json for each channel's feeds.
 *
 * AudioVerse ships no add-ons: the listener pastes a link they trust. The manifest link can carry
 * an account key (configured add-ons put it in the path), so it is stored encrypted and never shown.
 * Pure parsing here; the network fetch is passed in so it can be unit tested.
 */
object Addons {
    const val SCHEME = "addon:"
    const val MAX_CHANNELS = 10_000
    private const val MAX_PER_CATALOG = 3_000
    private const val MAX_CATALOGS = 12
    private const val MAX_GENRES = 30
    private val TV_TYPES = setOf("tv", "channel")

    class AddonError(msg: String) : IOException(msg)

    data class Catalog(val type: String, val id: String, val name: String, val genres: List<String>, val genreRequired: Boolean, val canSkip: Boolean, val otherRequired: Boolean)
    data class Manifest(val name: String, val base: String, val catalogs: List<Catalog>, val streams: Boolean, val configurationRequired: Boolean, val idPrefixes: List<String>)

    /**
     * Accepts https://…/manifest.json or stremio://…/manifest.json (the install-button form),
     * returning the https link, or null with no change if it isn't an add-on link.
     * Plain http is refused: an add-on decides what the phone opens, so it must be tamper-proof in transit.
     */
    fun normalize(input: String): String? {
        var s = input.trim()
        if (s.startsWith("stremio://", true)) s = "https://" + s.substring("stremio://".length)
        if (!s.startsWith("https://", true)) return null
        val path = s.substringBefore('?').substringBefore('#')
        if (!path.endsWith("/manifest.json", true)) return null
        val host = path.removePrefix("https://").removePrefix("HTTPS://").substringBefore('/')
        if (host.isEmpty() || host.contains('@')) return null
        return path
    }

    fun looksLikeAddon(input: String): Boolean {
        val s = input.trim()
        return (s.startsWith("stremio://", true) || s.startsWith("https://", true) || s.startsWith("http://", true)) &&
            s.substringBefore('?').endsWith("/manifest.json", true)
    }

    fun parseManifest(json: String, manifestUrl: String): Manifest {
        val o = try { JSONObject(json) } catch (e: Exception) { throw AddonError("That link isn't an add-on manifest (not valid JSON).") }
        if (!o.has("id") && !o.has("catalogs") && !o.has("resources")) throw AddonError("That link isn't an add-on manifest.")
        val base = manifestUrl.substringBeforeLast('/')
        val resources = o.optJSONArray("resources")
        val hasStreams = resources != null && (0 until resources.length()).any { i ->
            val r = resources.opt(i)
            (r is String && r == "stream") || (r is JSONObject && r.optString("name") == "stream")
        }
        val prefixes = o.optJSONArray("idPrefixes")?.let { a -> List(a.length()) { a.optString(it) } }?.filter { it.isNotEmpty() } ?: emptyList()
        val cats = ArrayList<Catalog>()
        o.optJSONArray("catalogs")?.let { a ->
            for (i in 0 until a.length()) {
                val c = a.optJSONObject(i) ?: continue
                val type = c.optString("type")
                if (type !in TV_TYPES) continue
                val id = c.optString("id")
                if (id.isEmpty()) continue
                var genres = emptyList<String>(); var genreReq = false; var canSkip = false; var otherReq = false
                c.optJSONArray("extra")?.let { ex ->
                    for (j in 0 until ex.length()) {
                        val e = ex.optJSONObject(j) ?: continue
                        val n = e.optString("name"); val req = e.optBoolean("isRequired")
                        when (n) {
                            "genre" -> { genreReq = req; genres = e.optJSONArray("options")?.let { op -> List(op.length()) { op.optString(it) } }?.filter { it.isNotBlank() } ?: emptyList() }
                            "skip" -> canSkip = true
                            else -> if (req) otherReq = true
                        }
                    }
                }
                c.optJSONArray("extraSupported")?.let { es -> if ((0 until es.length()).any { es.optString(it) == "skip" }) canSkip = true }
                c.optJSONArray("extraRequired")?.let { er -> for (j in 0 until er.length()) when (er.optString(j)) { "genre" -> genreReq = true; "skip" -> Unit; else -> otherReq = true } }
                if (genres.isEmpty()) c.optJSONArray("genres")?.let { g -> genres = List(g.length()) { g.optString(it) }.filter { it.isNotBlank() } }
                cats += Catalog(type, id, c.optString("name").ifEmpty { id }, genres, genreReq, canSkip, otherReq)
            }
        }
        val hints = o.optJSONObject("behaviorHints")
        return Manifest(o.optString("name").ifEmpty { "Add-on" }.take(30), base, cats, hasStreams,
            hints?.optBoolean("configurationRequired") == true, prefixes)
    }

    /** Stremio's path escaping: each segment URL-encoded, spaces as %20. */
    fun seg(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    fun catalogUrl(m: Manifest, c: Catalog, genre: String?, skip: Int): String {
        val extras = listOfNotNull(genre?.let { "genre=" + seg(it) }, skip.takeIf { it > 0 }?.let { "skip=$it" })
        return m.base + "/catalog/" + seg(c.type) + "/" + seg(c.id) + (if (extras.isEmpty()) "" else "/" + extras.joinToString("&")) + ".json"
    }

    fun streamUrl(base: String, type: String, id: String) = base + "/stream/" + seg(type) + "/" + seg(id) + ".json"

    /** One channel from a catalog, with any feeds the catalog already included. */
    data class Entry(val type: String, val id: String, val name: String, val genre: String, val tvgId: String?, val inline: StreamDiagnosis?)

    /** Reads one catalog page. */
    fun parseCatalog(json: String, c: Catalog, genre: String?): List<Entry> {
        val metas = try { JSONObject(json).optJSONArray("metas") } catch (e: Exception) { null } ?: return emptyList()
        val out = ArrayList<Entry>()
        for (i in 0 until metas.length()) {
            val m = metas.optJSONObject(i) ?: continue
            val id = m.optString("id")
            if (id.isEmpty()) continue
            val g = genre ?: m.optJSONArray("genres")?.optString(0)?.takeIf { it.isNotBlank() } ?: m.optString("genre").takeIf { it.isNotBlank() } ?: c.name
            val streams = m.optJSONArray("streams") ?: m.optJSONArray("videos")?.optJSONObject(0)?.optJSONArray("streams")
            out += Entry(m.optString("type").ifEmpty { c.type }, id, m.optString("name").ifEmpty { id }.take(80), g.take(40),
                m.optString("tvgId").ifEmpty { m.optString("tvg_id") }.takeIf { it.isNotBlank() }, streams?.let { diagnose(it) })
        }
        return out
    }

    /** Sorts a stream list into playable feeds and the reasons the rest can't play. */
    fun diagnose(streams: JSONArray): StreamDiagnosis {
        val out = ArrayList<StreamCandidate>()
        var torrent = 0; var yt = 0; var web = 0; var other = 0; var local = 0
        for (i in 0 until streams.length()) {
            val s = streams.optJSONObject(i) ?: continue
            val url = s.optString("url")
            when {
                s.has("infoHash") -> torrent++
                s.has("ytId") -> yt++
                url.isEmpty() && s.has("externalUrl") -> web++
                url.isEmpty() -> other++
                !Streams.isDirect(url) -> other++
                Streams.isLocalHost(url) -> local++
                else -> {
                    val req = s.optJSONObject("behaviorHints")?.optJSONObject("proxyHeaders")?.optJSONObject("request")
                    fun h(k: String) = req?.keys()?.asSequence()?.firstOrNull { it.equals(k, true) }?.let { req.optString(it) }?.takeIf { it.isNotBlank() && it.length < 300 && '\n' !in it }
                    val label = listOf(s.optString("name"), s.optString("title"), s.optString("description")).firstOrNull { it.isNotBlank() }?.lineSequence()?.first()?.take(40) ?: "Feed ${out.size + 1}"
                    out += Streams.candidate(url, label, h("User-Agent"), h("Referer"), h("Origin"))
                }
            }
            if (out.size >= 8) break
        }
        return StreamDiagnosis(out, torrent, yt, web, other, local)
    }

    fun parseStreams(json: String): StreamDiagnosis {
        val a = try { JSONObject(json).optJSONArray("streams") } catch (e: Exception) { null } ?: return StreamDiagnosis(emptyList())
        return diagnose(a)
    }

    class Loaded(val channels: List<IptvChannel>, val inline: Map<Int, StreamDiagnosis>, val truncated: Boolean, val failedPages: Int)

    /**
     * Walks every TV catalog (each genre when the catalog requires one, following skip pages)
     * and builds the channel list. [get] fetches a URL's text or throws.
     */
    fun load(m: Manifest, get: (String) -> String): Loaded {
        if (m.configurationRequired) throw AddonError("This add-on has to be set up on its own website first. Paste the configured manifest link it gives you.")
        val cats = m.catalogs.filterNot { it.otherRequired }.take(MAX_CATALOGS)
        if (cats.isEmpty()) throw AddonError(if (m.catalogs.isEmpty()) "This add-on has no TV channel catalogs (it may be for movies or series)." else "This add-on's TV catalogs need search input, which AudioVerse doesn't support yet.")
        val channels = ArrayList<IptvChannel>(); val inline = HashMap<Int, StreamDiagnosis>(); val seen = HashSet<String>()
        var failed = 0; var truncated = false
        outer@ for (c in cats) {
            val genres: List<String?> = if (c.genreRequired) c.genres.take(MAX_GENRES) else listOf(null)
            for (g in genres) {
                var skip = 0; var perCat = 0
                while (true) {
                    val page = try { parseCatalog(get(catalogUrl(m, c, g, skip)), c, g) } catch (e: Exception) { failed++; break }
                    var added = 0
                    for (e in page) {
                        if (!seen.add(e.type + "/" + e.id)) continue
                        if (channels.size >= MAX_CHANNELS) { truncated = true; break@outer }
                        val idx = channels.size
                        channels += IptvChannel(idx, e.name, SCHEME + e.type + "/" + e.id, e.genre, e.tvgId)
                        e.inline?.let { inline[idx] = it }
                        added++; perCat++
                    }
                    if (!c.canSkip || page.isEmpty() || added == 0 || perCat >= MAX_PER_CATALOG) break
                    skip += page.size
                }
            }
        }
        if (channels.isEmpty()) throw AddonError(if (failed > 0) "The add-on didn't return its channel list. It may be down; try Reload later." else "The add-on's TV catalogs are empty.")
        return Loaded(channels, inline, truncated, failed)
    }

    /** Splits "addon:type/id" back into type and id. */
    fun ref(url: String): Pair<String, String>? {
        if (!url.startsWith(SCHEME)) return null
        val rest = url.removePrefix(SCHEME)
        val slash = rest.indexOf('/'); if (slash <= 0) return null
        return rest.substring(0, slash) to rest.substring(slash + 1)
    }

    // ---------------- Export / import of the add-on list ----------------

    /** Add-on links only. Never M3U or Xtream logins. */
    fun export(list: List<Pair<String, String>>): String = JSONObject()
        .put("audioverse_addons", 1)
        .put("addons", JSONArray().apply { list.forEach { (name, url) -> put(JSONObject().put("name", name).put("manifest", url)) } })
        .toString(2)

    /** Reads an AudioVerse export, or any text with add-on links in it (one per line). Returns name to https link. */
    fun parseImport(text: String): List<Pair<String, String>> {
        val t = text.trim()
        if (t.startsWith("{")) try {
            val a = JSONObject(t).optJSONArray("addons") ?: return emptyList()
            return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { o -> normalize(o.optString("manifest"))?.let { o.optString("name").take(30) to it } } }.distinctBy { it.second }
        } catch (_: Exception) { }
        return t.lineSequence().mapNotNull { line ->
            val at = listOf("stremio://", "https://").map { line.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull() ?: return@mapNotNull null
            normalize(line.substring(at).substringBefore(' ').trim())?.let { line.substring(0, at).trim().trim(',', '|', ';', '-', ':').take(30) to it }
        }.distinctBy { it.second }.toList()
    }
}
