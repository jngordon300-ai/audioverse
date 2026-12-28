package com.jaygordonai.audioverse.app.ringside

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.text.Normalizer

/**
 * Ringside: an offline research catalog of people and footage leads (People / Footage / Shortlist).
 * This file is pure logic (unit tested, no Android classes). The catalog itself is private: it is
 * never in the repository. It comes from an optional, git-ignored asset or from a file you import.
 */
class RsPerson(val raw: JSONObject) {
    val id: String = raw.optString("id")
    val name: String = raw.optString("name")
    val alias: String = raw.optString("alias")
    val list: String = raw.optString("list")
    val group: String = raw.optString("group")
    val collection: String = raw.optString("collection")
    val note: String = raw.optString("note")
    val reference: String = raw.optString("reference")
    /** "A / B" is two names; "A/B" (no spaces) stays one. */
    val aliases: List<String> = alias.split(" / ").map { it.trim() }.filter { it.isNotEmpty() }
}

class RsVideo(val raw: JSONObject) {
    val id: String = raw.optString("id")
    /** Exactly as written in the catalog; see [Ringside.dateKind]. */
    val date: String = raw.optString("date")
    val show: String = raw.optString("show")
    val name: String = raw.optString("name")
    val type: String = raw.optString("type")
    val platform: String = raw.optString("platform")
    val url: String = raw.optString("url")
    /** Assumed runtime in minutes, not measured. */
    val min: Double? = raw.optDouble("min").takeIf { !it.isNaN() && it > 0 }
}

class RsCatalog(val root: JSONObject, val people: List<RsPerson>, val videos: List<RsVideo>) {
    val version: String get() = root.optString("version")
    val isEmpty: Boolean get() = people.isEmpty() && videos.isEmpty()
    fun toJson(): JSONObject = JSONObject(root.toString())
        .put("people", JSONArray().also { a -> people.forEach { a.put(it.raw) } })
        .put("videos", JSONArray().also { a -> videos.forEach { a.put(it.raw) } })
    companion object { val EMPTY = RsCatalog(JSONObject().put("version", "0"), emptyList(), emptyList()) }
}

/** A saved file for a match: a home-server item (jellyfin://video/<id>) or a video from a picked folder. */
data class RsMedia(val uri: String, val name: String)

/** Everything you add yourself. Kept apart from the catalog, so re-importing the catalog can't touch it. */
data class RsUser(
    val favorites: Set<String> = emptySet(),
    val shortlist: Set<String> = emptySet(),
    val notes: Map<String, String> = emptyMap(),
    val media: Map<String, List<RsMedia>> = emptyMap(),
    /** Video ID → people IDs, confirmed by hand. */
    val participants: Map<String, Set<String>> = emptyMap(),
    /** Video ID → extra source links for the same match. */
    val sources: Map<String, List<String>> = emptyMap(),
    /** Your video files by [RsMatches.key]: who's in them, and bookmarks. */
    val files: Map<String, RsFile> = emptyMap(),
    /** Person ID → other names they've wrestled under, as they appear in your file names. */
    val aka: Map<String, List<String>> = emptyMap()
)

enum class RsCoverage(val label: String) { FULL("Full match"), EDIT("Edit"), CLIP("Clip"), UNKNOWN("Coverage unknown") }

/** One tab's search and filters. Each tab keeps its own, so a name typed in People never hides your footage. */
data class RsFilter(
    val query: String = "", val list: String = "", val group: String = "", val collection: String = "",
    val favoritesOnly: Boolean = false, val platform: String = "", val coverage: RsCoverage? = null
)

/** Which records a file holds. ALL is the whole archive; the others are lists that only ever add to it. */
enum class RsPart(val key: String, val file: String) {
    ALL("all", "ringside-complete.json"), PEOPLE("people", "ringside-people.json"), FOOTAGE("footage", "ringside-footage.json")
}

/** What an import file holds, checked and ready to preview. Nothing is changed until [Ringside.apply]. */
sealed class RsImport {
    data class Bad(val problems: List<String>) : RsImport()
    /** A catalog, with your own additions if the file was exported from AudioVerse. */
    class Catalog(val catalog: RsCatalog, val user: RsUser?, val part: RsPart = RsPart.ALL) : RsImport()
    /** The standalone page's Footage export: video IDs with a selected flag. */
    class Selections(val selected: Set<String>, val total: Int) : RsImport()
}

data class RsDiff(val newPeople: Int, val changedPeople: Int, val newVideos: Int, val changedVideos: Int, val shortlistAdds: Int, val notesKept: Int, val files: Int = 0, val names: Int = 0)

object Ringside {
    const val MAX_BYTES = 5 * 1024 * 1024
    const val EXPORT_FORMAT = "audioverse-ringside"
    private const val MAX_RECORDS = 20_000
    private val PERSON_ID = Regex("P[1-9]\\d{0,6}")
    private val VIDEO_ID = Regex("V[1-9]\\d{0,6}")

    // ---------------- reading and checking ----------------

    /** [saved] is for AudioVerse's own files: they may grow past the limits for picked files and must still open. */
    fun read(text: String, saved: Boolean = false): RsImport {
        if (!saved && text.length > MAX_BYTES) return RsImport.Bad(listOf("The file is larger than 5 MB"))
        val t = text.trim().removePrefix("\uFEFF").trim()
        return try {
            when {
                t.startsWith("[") -> readList(JSONArray(t))
                t.startsWith("{") -> {
                    val o = JSONObject(t)
                    if (o.optString("format") == EXPORT_FORMAT) {
                        val c = readCatalog(o.optJSONObject("catalog") ?: JSONObject(), saved)
                        val part = RsPart.entries.firstOrNull { it.key == o.optString("part") } ?: RsPart.ALL
                        if (c is RsImport.Catalog) RsImport.Catalog(c.catalog, userFrom(o.optJSONObject("user") ?: JSONObject()), part) else c
                    } else readCatalog(o, saved)
                }
                else -> RsImport.Bad(listOf("This isn't a Ringside JSON file"))
            }
        } catch (e: Exception) { RsImport.Bad(listOf("The file isn't valid JSON")) }
        catch (e: StackOverflowError) { RsImport.Bad(listOf("The file isn't valid JSON")) }
    }

    private fun readCatalog(o: JSONObject, saved: Boolean = false): RsImport {
        val bad = ArrayList<String>()
        val pa = o.optJSONArray("people"); val va = o.optJSONArray("videos")
        if (o.opt("version") == null) bad += "\"version\" is missing"
        if (pa == null) bad += "\"people\" is missing"
        if (va == null) bad += "\"videos\" is missing"
        if (pa == null || va == null) return RsImport.Bad(bad)
        if (!saved && pa.length() + va.length() > MAX_RECORDS) return RsImport.Bad(listOf("Too many records"))
        val people = ArrayList<RsPerson>(); val videos = ArrayList<RsVideo>()
        check(pa, "people", PERSON_ID, bad) { r ->
            val ref = r.optString("reference")
            if (ref.isNotEmpty() && safeLink(ref) == null) bad += "${r.optString("id")}: the source link isn't a plain https link"
            people += RsPerson(r)
        }
        check(va, "videos", VIDEO_ID, bad) { r ->
            if (safeLink(r.optString("url")) == null) bad += "${r.optString("id")}: the video link isn't a plain https link"
            if (r.has("min") && !r.isNull("min") && (r.optDouble("min").isNaN() || r.optDouble("min") < 0)) bad += "${r.optString("id")}: \"min\" isn't a number"
            videos += RsVideo(r)
        }
        return if (bad.isEmpty()) RsImport.Catalog(RsCatalog(o, people, videos), null) else RsImport.Bad(bad)
    }

    private fun check(a: JSONArray, what: String, idOk: Regex, bad: MutableList<String>, each: (JSONObject) -> Unit) {
        val seen = HashSet<String>()
        for (i in 0 until a.length()) {
            val r = a.optJSONObject(i)
            if (r == null) { bad += "$what[$i] isn't a record"; continue }
            val id = r.opt("id") as? String
            when {
                id == null || !idOk.matches(id) -> { bad += "$what[$i] has no valid ID"; continue }
                !seen.add(id) -> { bad += "$id appears twice"; continue }
                (r.opt("name") as? String).isNullOrBlank() -> { bad += "$id has no name"; continue }
            }
            each(r)
        }
    }

    /** The standalone page exports plain lists: People rows (the full records), or Footage rows with a selected flag. */
    private fun readList(a: JSONArray): RsImport {
        val people = a.length() > 0 && (0 until a.length()).all { i -> (a.optJSONObject(i)?.opt("id") as? String)?.let(PERSON_ID::matches) == true }
        if (!people) return readSelections(a)
        val r = readCatalog(JSONObject().put("version", "0").put("people", a).put("videos", JSONArray()))
        return if (r is RsImport.Catalog) RsImport.Catalog(r.catalog, null, RsPart.PEOPLE) else r
    }

    private fun readSelections(a: JSONArray): RsImport {
        val on = LinkedHashSet<String>(); var n = 0
        for (i in 0 until a.length()) {
            val r = a.optJSONObject(i) ?: return RsImport.Bad(listOf("Row ${i + 1} isn't a record"))
            val id = r.optString("id")
            if (!VIDEO_ID.matches(id) || r.opt("selected") !is Boolean)
                return RsImport.Bad(listOf("This list isn't a Ringside export (rows need a person ID, or a video ID and a selected flag)"))
            n++; if (r.getBoolean("selected")) on += id
        }
        return if (n == 0) RsImport.Bad(listOf("The list is empty")) else RsImport.Selections(on, n)
    }

    // ---------------- merging ----------------

    /**
     * Upsert by ID. Order and IDs of existing records stay; new ones go at the end. Values in the
     * incoming record win, fields it doesn't have are kept, and records missing from it are not removed.
     */
    fun merge(old: RsCatalog, new: RsCatalog, part: RsPart = RsPart.ALL): RsCatalog {
        fun over(a: JSONObject?, b: JSONObject): JSONObject {
            val out = if (a == null) JSONObject() else JSONObject(a.toString())
            b.keys().forEach { k -> out.put(k, b.get(k)) }
            return out
        }
        fun <T> up(o: List<T>, n: List<T>, id: (T) -> String, raw: (T) -> JSONObject, make: (JSONObject) -> T): List<T> {
            val m = LinkedHashMap<String, T>(); o.forEach { m[id(it)] = it }
            n.forEach { r -> m[id(r)] = make(over(m[id(r)]?.let(raw), raw(r))) }
            return m.values.toList()
        }
        // A list of selected records says nothing about the catalog as a whole, so its version doesn't replace yours.
        val root = (if (part != RsPart.ALL && !old.isEmpty) JSONObject(old.root.toString()) else over(old.root, new.root)).apply { remove("people"); remove("videos") }
        return RsCatalog(root, up(old.people, new.people, { it.id }, { it.raw }, ::RsPerson), up(old.videos, new.videos, { it.id }, { it.raw }, ::RsVideo))
    }

    /** Adds what an import brings; never removes a favorite, shortlist entry, note or file link. Your own note wins. */
    fun mergeUser(a: RsUser, b: RsUser): RsUser = RsUser(
        favorites = a.favorites + b.favorites, shortlist = a.shortlist + b.shortlist, notes = b.notes + a.notes,
        media = union(a.media, b.media) { x, y -> (x + y).distinctBy { it.uri } },
        participants = union(a.participants, b.participants) { x, y -> x + y },
        sources = union(a.sources, b.sources) { x, y -> (x + y).distinct() },
        files = RsMatches.merge(a.files, b.files), aka = union(a.aka, b.aka) { x, y -> (x + y).distinctBy(::fold) }
    )
    private fun <V> union(a: Map<String, V>, b: Map<String, V>, f: (V, V) -> V): Map<String, V> =
        (a.keys + b.keys).associateWith { k -> val x = a[k]; val y = b[k]; if (x != null && y != null) f(x, y) else (x ?: y)!! }

    fun apply(i: RsImport, c: RsCatalog, u: RsUser): Pair<RsCatalog, RsUser> = when (i) {
        is RsImport.Bad -> c to u
        is RsImport.Catalog -> merge(c, i.catalog, i.part) to (i.user?.let { mergeUser(u, it) } ?: u)
        // Unticked rows are ignored: a partial export must not clear earlier choices.
        is RsImport.Selections -> c to u.copy(shortlist = u.shortlist + i.selected)
    }

    // ---------------- undoing an import ----------------

    private fun <T> minus(a: Map<String, Collection<T>>, b: Map<String, Collection<T>>): Map<String, List<T>> =
        a.mapValues { (k, l) -> l - b[k].orEmpty().toSet() }.filterValues { it.isNotEmpty() }

    /** What's in [a] and not in [b]. A note counts as the same only if its text is the same. */
    fun userMinus(a: RsUser, b: RsUser): RsUser = RsUser(
        favorites = a.favorites - b.favorites, shortlist = a.shortlist - b.shortlist, notes = a.notes.filter { (k, v) -> b.notes[k] != v },
        media = a.media.mapValues { (k, l) -> val gone = b.media[k].orEmpty().map { it.uri }.toSet(); l.filterNot { it.uri in gone } }.filterValues { it.isNotEmpty() },
        participants = minus(a.participants, b.participants).mapValues { it.value.toSet() },
        sources = minus(a.sources, b.sources), files = RsMatches.minus(a.files, b.files), aka = minus(a.aka, b.aka)
    )

    /** The copy kept for Undo: the archive before the import, and exactly which of your additions the import brought. */
    fun undoCopy(c: RsCatalog, u: RsUser, after: RsUser): String =
        JSONObject(export(c, u)).put("added", userJson(userMinus(after, u))).toString()

    /**
     * Takes an import back. The catalog returns to the copy; your own additions are never replaced by it.
     * Only what the import itself added is removed, and only if you haven't changed it since.
     * A copy made by 0.24.0 doesn't list that, so then everything of yours is kept.
     */
    fun undo(copy: String, now: RsUser): Pair<RsCatalog, RsUser>? {
        val r = read(copy, saved = true) as? RsImport.Catalog ?: return null
        val added = try { JSONObject(copy).optJSONObject("added") } catch (e: Exception) { null }
        return r.catalog to (if (added == null) now else userMinus(now, userFrom(added)))
    }

    fun preview(i: RsImport, c: RsCatalog, u: RsUser): RsDiff {
        val (nc, nu) = apply(i, c, u)
        fun <T> count(o: List<T>, n: List<T>, id: (T) -> String, raw: (T) -> JSONObject): Pair<Int, Int> {
            val m = o.associate { id(it) to canonical(raw(it)) }
            return n.count { id(it) !in m } to n.count { m[id(it)]?.let { s -> s != canonical(raw(it)) } == true }
        }
        val p = count(c.people, nc.people, { it.id }, { it.raw }); val v = count(c.videos, nc.videos, { it.id }, { it.raw })
        val kept = (i as? RsImport.Catalog)?.user?.notes?.count { (k, n) -> u.notes[k] != null && u.notes[k] != n } ?: 0
        return RsDiff(p.first, p.second, v.first, v.second, (nu.shortlist - u.shortlist).size, kept, nu.files.count { (k, f) -> u.files[k] != f }, nu.aka.values.sumOf { it.size } - u.aka.values.sumOf { it.size })
    }

    /** Key order doesn't count as a change. */
    fun canonical(x: Any?): String = when (x) {
        is JSONObject -> x.keys().asSequence().toList().sorted().joinToString(",", "{", "}") { JSONObject.quote(it) + ":" + canonical(x.get(it)) }
        is JSONArray -> (0 until x.length()).joinToString(",", "[", "]") { canonical(x.get(it)) }
        is Number -> x.toDouble().toString()
        is String -> JSONObject.quote(x)
        else -> x.toString()
    }

    // ---------------- searching ----------------

    /** No case, no accents: "Moné" = "mone". */
    fun fold(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase().trim()

    private fun hit(q: String, id: String, vararg fields: String): Boolean {
        val f = fold(q)
        if (f.isEmpty()) return true
        // A full ID finds just that record: P12 is not P125.
        if (Regex("[pv]\\d+").matches(f)) return id.lowercase() == f
        val hay = fold(fields.joinToString(" | "))
        return hay.contains(f) || f.split(Regex("\\s+")).all { hay.contains(it) }
    }

    fun people(c: RsCatalog, u: RsUser, f: RsFilter): List<RsPerson> = c.people.filter { p ->
        (f.list.isEmpty() || p.list == f.list) && (f.group.isEmpty() || p.group == f.group) &&
            (f.collection.isEmpty() || p.collection == f.collection) && (!f.favoritesOnly || p.id in u.favorites) &&
            hit(f.query, p.id, p.name, p.alias)
    }

    fun videos(c: RsCatalog, u: RsUser, f: RsFilter, shortlistOnly: Boolean): List<RsVideo> = c.videos.filter { v ->
        (!shortlistOnly || v.id in u.shortlist) && (f.platform.isEmpty() || v.platform == f.platform) &&
            (f.coverage == null || coverage(v) == f.coverage) && hit(f.query, v.id, v.name, v.show)
    }

    /** People whose name or alias appears in the title. Only a suggestion: you confirm each one. */
    fun suggestParticipants(c: RsCatalog, v: RsVideo): List<RsPerson> {
        val title = " " + fold(v.name).replace(Regex("[^\\p{L}\\p{N}]+"), " ") + " "
        return c.people.filter { p -> (listOf(p.name) + p.aliases).any { n ->
            val k = fold(n).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim(); k.length > 2 && title.contains(" $k ")
        } }
    }

    // ---------------- facts about a video ----------------

    fun coverage(v: RsVideo): RsCoverage {
        val t = fold(v.type)
        return when {
            t.contains("clip") || t.contains("highlight") -> RsCoverage.CLIP
            Regex("\\bedit(ed)?\\b").containsMatchIn(t) -> RsCoverage.EDIT
            t.startsWith("full match") -> RsCoverage.FULL
            else -> RsCoverage.UNKNOWN
        }
    }

    /** "Event date", "Upload date", "Air date", or null when the text doesn't say which. */
    fun dateKind(raw: String): String? {
        val d = "\\d{4}-\\d{2}-\\d{2}"
        return when {
            Regex(d).matches(raw) -> "Event date"
            Regex("Uploaded $d").matches(raw) -> "Upload date"
            Regex("Aired $d").matches(raw) -> "Air date"
            else -> null
        }
    }

    /** Decimal MB at 2–5 Mbps: minutes × 15 to minutes × 37.5. An estimate from an assumed runtime. */
    fun estimate(min: Double?): String? = min?.let { "Estimate ${Math.round(it * 15)}–${Math.ceil(it * 37.5).toLong()} MB (assumes ${num(it)} min at 2–5 Mbps)" }
    private fun num(d: Double) = if (d % 1.0 == 0.0) d.toLong().toString() else d.toString()

    // ---------------- links ----------------

    /** https only, a real host, no user name or password in the link. Returns it unchanged, or null. */
    fun safeLink(url: String): String? = try {
        val u = URI(url.trim())
        if (u.scheme.equals("https", true) && !u.host.isNullOrBlank() && u.host.contains('.') && u.rawUserInfo == null && url.length <= 2000) url.trim() else null
    } catch (e: Exception) { null }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    fun searchLinks(name: String): List<Pair<String, String>> = enc("$name wrestling match").let { q ->
        listOf("YouTube" to "https://www.youtube.com/results?search_query=$q", "Dailymotion" to "https://www.dailymotion.com/search/$q/videos", "Rumble" to "https://rumble.com/search/video?q=$q")
    }

    /** Only references with no login in them are stored. "file-name:" is a link made in the browser edition: any copy with that name. */
    fun mediaOk(uri: String): Boolean = uri.startsWith("content://") || uri.startsWith("file-name:") || Regex("jellyfin://video/[A-Za-z0-9-]{1,64}").matches(uri)

    // ---------------- your additions as JSON ----------------

    fun userJson(u: RsUser): JSONObject = JSONObject()
        .put("favorites", JSONArray(u.favorites.toList())).put("shortlist", JSONArray(u.shortlist.toList()))
        .put("notes", JSONObject().also { o -> u.notes.forEach { (k, v) -> o.put(k, v) } })
        .put("media", JSONObject().also { o -> u.media.forEach { (k, l) -> o.put(k, JSONArray().also { a -> l.forEach { a.put(JSONObject().put("uri", it.uri).put("name", it.name)) } }) } })
        .put("participants", JSONObject().also { o -> u.participants.forEach { (k, l) -> o.put(k, JSONArray(l.toList())) } })
        .put("sources", JSONObject().also { o -> u.sources.forEach { (k, l) -> o.put(k, JSONArray(l)) } })
        .put("aka", JSONObject().also { o -> u.aka.forEach { (k, l) -> o.put(k, JSONArray(l)) } })
        .put("files", JSONArray().also { a -> u.files.values.forEach { f -> a.put(JSONObject().put("name", f.name).put("people", JSONArray(f.people.toList())).put("not", JSONArray(f.not.toList()))
            .put("marks", JSONArray().also { m -> f.marks.forEach { m.put(JSONObject().put("ms", it.ms).put("label", it.label)) } })) } })

    fun userFrom(o: JSONObject): RsUser {
        fun strings(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.opt(it) as? String }
        fun <V> map(key: String, f: (JSONObject, String) -> V?): Map<String, V> =
            o.optJSONObject(key)?.let { m -> m.keys().asSequence().mapNotNull { k -> f(m, k)?.let { k to it } }.toMap() } ?: emptyMap()
        return RsUser(
            favorites = strings(o.optJSONArray("favorites")).filter(PERSON_ID::matches).toSet(),
            shortlist = strings(o.optJSONArray("shortlist")).filter(VIDEO_ID::matches).toSet(),
            notes = map("notes") { m, k -> m.optString(k).take(4000).ifBlank { null } },
            media = map("media") { m, k -> m.optJSONArray(k)?.let { a -> (0 until a.length()).mapNotNull { i -> a.optJSONObject(i) }
                .filter { mediaOk(it.optString("uri")) }.map { RsMedia(it.optString("uri"), it.optString("name")) } }?.ifEmpty { null } },
            participants = map("participants") { m, k -> strings(m.optJSONArray(k)).filter(PERSON_ID::matches).toSet().ifEmpty { null } },
            sources = map("sources") { m, k -> strings(m.optJSONArray(k)).mapNotNull(::safeLink).ifEmpty { null } },
            aka = map("aka") { m, k -> if (!PERSON_ID.matches(k)) null else strings(m.optJSONArray(k)).mapNotNull(::otherName).distinctBy(::fold).take(20).ifEmpty { null } },
            files = files(o.optJSONArray("files"), ::strings)
        )
    }

    /** A tidy "other name", or null if there's nothing to match on. */
    fun otherName(s: String): String? = s.replace(Regex("\\s+"), " ").trim().take(80).takeIf { n -> n.count { it.isLetterOrDigit() } > 2 }

    /** File records are keyed again from their names, so a hand-edited file can't smuggle in a wrong key. */
    private fun files(a: JSONArray?, strings: (JSONArray?) -> List<String>): Map<String, RsFile> {
        val out = LinkedHashMap<String, RsFile>()
        if (a != null) for (i in 0 until minOf(a.length(), MAX_RECORDS)) {
            val r = a.optJSONObject(i) ?: continue; val name = (r.opt("name") as? String)?.take(400).orEmpty(); val k = RsMatches.key(name); if (k.isEmpty()) continue
            val m = r.optJSONArray("marks"); val people = strings(r.optJSONArray("people")).filter(PERSON_ID::matches).toSet()
            val f = RsFile(name, people, strings(r.optJSONArray("not")).filter(PERSON_ID::matches).toSet() - people,
                RsMatches.marks(if (m == null) emptyList() else (0 until minOf(m.length(), 2000)).mapNotNull { m.optJSONObject(it) }.filter { it.opt("ms") is Number }.map { RsMark(it.getLong("ms"), it.optString("label")) }))
            if (!f.isEmpty) out[k] = out[k]?.let { RsMatches.merge(mapOf(k to it), mapOf(k to f)).getValue(k) } ?: f
        }
        return out
    }

    /** ALL is everything. PEOPLE is your favorites and FOOTAGE your shortlist, each with only the notes and links on those records. */
    fun export(c: RsCatalog, u: RsUser, part: RsPart = RsPart.ALL): String {
        val (cat, usr) = when (part) {
            RsPart.ALL -> c to u
            RsPart.PEOPLE -> RsCatalog(c.root, c.people.filter { it.id in u.favorites }, emptyList()) to
                RsUser(favorites = u.favorites, notes = u.notes.filterKeys { it in u.favorites }, aka = u.aka.filterKeys { it in u.favorites },
                    files = u.files.filterValues { f -> f.people.any { it in u.favorites } }.mapValues { (_, f) -> f.copy(people = f.people.intersect(u.favorites), not = emptySet()) })
            RsPart.FOOTAGE -> RsCatalog(c.root, emptyList(), c.videos.filter { it.id in u.shortlist }) to u.shortlist.let { s ->
                RsUser(shortlist = s, notes = u.notes.filterKeys { it in s }, media = u.media.filterKeys { it in s }, participants = u.participants.filterKeys { it in s }, sources = u.sources.filterKeys { it in s },
                    files = s.flatMap { u.media[it].orEmpty() }.map { RsMatches.key(it.name) }.toSet().let { k -> u.files.filterKeys { it in k } }) }
        }
        return JSONObject().put("format", EXPORT_FORMAT).put("formatVersion", 1).put("part", part.key).put("catalog", cat.toJson()).put("user", userJson(usr)).toString(2)
    }

    /** True when [a] is an older catalog version than [b] ("1.2" < "1.10"). */
    fun older(a: String, b: String): Boolean {
        fun p(s: String) = s.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val x = p(a); val y = p(b)
        for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }; if (d != 0) return d < 0 }
        return false
    }
}
