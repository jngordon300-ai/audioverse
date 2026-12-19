package com.jaygordonai.audioverse.app.dj

import java.text.Normalizer

/**
 * DJ crates: song lists that move between the browser and phone editions. A crate holds titles,
 * artists, an A/B deck tag and optional mix points; never audio, file paths or logins.
 * Same format as the browser's `.avcrate.json` (format "audioverse-crate", version 1).
 */
data class CrateTrack(
    val title: String,
    val artist: String,
    val album: String = "",
    val ms: Long = 0,
    /** "A", "B" or "" (no preference). */
    val deck: String = "",
    val mixIn: Long? = null,
    val mixOut: Long? = null
)

data class Crate(val name: String, val tracks: List<CrateTrack>, val skipped: Int = 0, val error: String? = null)

data class CrateMatch<T>(val t: CrateTrack, val song: T?, val how: String)

object Crates {
    const val MAX_BYTES = 4 * 1024 * 1024
    const val MAX_TRACKS = 5000
    private const val MAX_MS = 36_000_000L // 10 h

    private val featParen = Regex("""\((?:feat|ft|with|featuring)[^)]*\)|\[(?:feat|ft|with)[^\]]*\]""")
    private val featTail = Regex("""\b(feat|ft|featuring)\.?\s.*$""")
    private val versionDash = Regex("""\s-\s(?:remaster(?:ed)?|\d{4} remaster|radio edit|single version|album version|explicit|clean).*$""")
    private val versionParen = Regex("""\((?:remaster(?:ed)?[^)]*|radio edit|single version|album version|explicit|clean|edit)\)""")
    private val marks = Regex("""\p{M}+""")

    fun norm(s: String?): String {
        var x = Normalizer.normalize((s ?: "").lowercase(), Normalizer.Form.NFKD).replace(marks, "")
        x = x.replace(featParen, " ").replace(featTail, " ").replace(versionDash, " ").replace(versionParen, " ")
        return x.replace("&", " and ").replace(Regex("[^a-z0-9 ]+"), " ").replace(Regex("\\s+"), " ").trim()
    }

    /** "Artist - Title" | "Title by Artist" | "Title" → (artist, title). */
    fun split(label: String): Pair<String, String> {
        val s = label.trim()
        Regex("""^(.+?)\s+[-–—]\s+(.+)$""").find(s)?.let { return it.groupValues[1] to it.groupValues[2] }
        Regex("""^(.+?)\s+by\s+(.+)$""", RegexOption.IGNORE_CASE).find(s)?.let { return it.groupValues[2] to it.groupValues[1] }
        return "" to s
    }

    private fun okMs(v: Long?): Long? = v?.takeIf { it in 0 until MAX_MS }

    fun track(title: String?, artist: String?, album: String? = "", ms: Long = 0, deck: String? = "", mixIn: Long? = null, mixOut: Long? = null): CrateTrack? {
        val t = (title ?: "").trim().take(200); if (t.isEmpty()) return null
        return CrateTrack(t, (artist ?: "").trim().take(200), (album ?: "").take(200), ms.coerceIn(0, MAX_MS),
            if (deck == "A" || deck == "B") deck else "", okMs(mixIn), okMs(mixOut)?.takeIf { it > 0 })
    }

    /** Parses everything except JSON (handled by [CrateJson] so this stays JVM-testable). */
    fun parseText(input: String, name: String = ""): Crate {
        val text = input.removePrefix("﻿").trim()
        val lines = text.split(Regex("\r?\n"))
        val out = ArrayList<CrateTrack>()
        val head = lines.firstOrNull().orEmpty()
        if (head.contains("track name", true) && head.contains("artist", true)) {
            val h = csv(head).map { it.lowercase() }
            val ti = h.indexOfFirst { "track name" in it }; val ai = h.indexOfFirst { "artist" in it }
            val al = h.indexOfFirst { "album name" in it }; val du = h.indexOfFirst { "duration" in it }
            for (l in lines.drop(1).take(MAX_TRACKS)) {
                if (l.isBlank()) continue
                val c = csv(l)
                track(c.getOrNull(ti), c.getOrNull(ai)?.split(',', ';')?.first(), c.getOrNull(al), c.getOrNull(du)?.toLongOrNull() ?: 0)?.let(out::add)
            }
            return Crate(name, out)
        }
        var ext: Pair<Long, String>? = null; var skipped = 0
        val audio = Regex("""\.(mp3|m4a|aac|flac|wav|ogg|opus)$""", RegexOption.IGNORE_CASE)
        for (raw in lines.take(MAX_TRACKS)) {
            val l = raw.trim(); if (l.isEmpty()) continue
            if (l.startsWith("#EXTINF", true)) {
                ext = Regex("""^#EXTINF:(-?\d+)[^,]*,(.*)$""", RegexOption.IGNORE_CASE).find(l)?.let { (it.groupValues[1].toLongOrNull() ?: -1) to it.groupValues[2] }
                continue
            }
            if (l.startsWith("#")) continue
            val e = ext
            if (Regex("^(https?://|spotify:)", RegexOption.IGNORE_CASE).containsMatchIn(l) || e != null) {
                if (e != null) { val (a, t) = split(e.second); track(t, a, ms = (e.first * 1000).coerceAtLeast(0))?.let(out::add); ext = null } else skipped++
                continue
            }
            val isPath = audio.containsMatchIn(l) || Regex("""^([a-z]:)?[\\/]""", RegexOption.IGNORE_CASE).containsMatchIn(l)
            val file = (if (isPath) l.split('\\', '/').last() else l).replace(audio, "")
            val (a, t) = split(file.replace(Regex("""^\d{1,3}[\s.\-_]+"""), ""))
            track(t, a)?.let(out::add)
        }
        return Crate(name, out, skipped)
    }

    private fun csv(l: String): List<String> {
        val r = ArrayList<String>(); val cur = StringBuilder(); var q = false; var i = 0
        while (i < l.length) {
            val c = l[i]
            if (q) { if (c == '"' && i + 1 < l.length && l[i + 1] == '"') { cur.append('"'); i++ } else if (c == '"') q = false else cur.append(c) }
            else if (c == '"') q = true else if (c == ',') { r.add(cur.toString()); cur.clear() } else cur.append(c)
            i++
        }
        r.add(cur.toString()); return r
    }

    /** Exact title + artist, then title + partial artist, then a unique title when no artist was given. */
    fun <T> match(tracks: List<CrateTrack>, library: List<T>, title: (T) -> String, artist: (T) -> String): List<CrateMatch<T>> {
        val idx = HashMap<String, MutableList<T>>()
        for (s in library) idx.getOrPut(norm(title(s))) { ArrayList() }.add(s)
        return tracks.map { t ->
            val c = idx[norm(t.title)].orEmpty(); val a = norm(t.artist)
            var song: T? = if (a.isNotEmpty()) c.firstOrNull { norm(artist(it)) == a } else null
            var how = if (song != null) "exact" else ""
            if (song == null && a.isNotEmpty()) {
                val a1 = a.split(" and ").first()
                song = c.firstOrNull { val sa = norm(artist(it)); sa.isNotEmpty() && (sa.contains(a1) || a1.contains(sa)) }
                if (song != null) how = "close"
            }
            if (song == null && a.isEmpty() && c.size == 1) { song = c[0]; how = "title" }
            CrateMatch(t, song, how)
        }
    }

    /** Deck for the Nth matched song when splitting: the crate's tag, else alternate. */
    fun splitDeck(t: CrateTrack, i: Int): DeckId = when (t.deck) { "A" -> DeckId.A; "B" -> DeckId.B; else -> if (i % 2 == 0) DeckId.A else DeckId.B }

    fun fileName(name: String, ext: String) = (name.replace(Regex("""[^\w \-]+"""), "").trim().take(60).ifEmpty { "AudioVerse crate" }) + ext

    fun toM3u(name: String, tracks: List<CrateTrack>): String = buildString {
        append("#EXTM3U\n#PLAYLIST:").append(name.replace('\n', ' ')).append('\n')
        for (t in tracks) {
            val label = (if (t.artist.isNotEmpty()) t.artist + " - " else "") + t.title
            append("#EXTINF:").append(if (t.ms > 0) t.ms / 1000 else -1).append(',').append(label).append('\n').append(label).append(".mp3\n")
        }
    }

    fun toText(name: String, tracks: List<CrateTrack>): String = name + "\n" + tracks.mapIndexed { i, t ->
        "${i + 1}. " + (if (t.artist.isNotEmpty()) t.artist + " - " else "") + t.title + (if (t.deck.isNotEmpty()) "  [${t.deck}]" else "")
    }.joinToString("\n")

    /** m:ss(.s) or plain seconds → ms; null for blank; -1 for bad input. */
    fun parseTime(s: String): Long? {
        val t = s.trim(); if (t.isEmpty()) return null
        val m = Regex("""^(?:(\d{1,3}):)?(\d{1,4}(?:\.\d+)?)$""").find(t) ?: return -1
        return ((m.groupValues[1].ifEmpty { "0" }.toLong() * 60 + m.groupValues[2].toDouble()) * 1000).toLong()
    }

    fun formatTime(ms: Long): String {
        val tenths = (ms.coerceAtLeast(0) + 50) / 100
        val sec = tenths / 10; return String.format(java.util.Locale.US, "%d:%02d.%d", sec / 60, sec % 60, tenths % 10)
    }
}

/** JSON side of crates (org.json lives in the Android runtime). */
object CrateJson {
    fun isJson(text: String) = text.removePrefix("﻿").trimStart().startsWith("{")

    fun parse(text: String, name: String = ""): Crate = try {
        val j = org.json.JSONObject(text.removePrefix("﻿").trim())
        if (j.optString("format") != "audioverse-crate") Crate(name, emptyList(), error = "That file isn't an AudioVerse crate.")
        else {
            val arr = j.optJSONArray("tracks") ?: org.json.JSONArray()
            val out = ArrayList<CrateTrack>()
            for (i in 0 until minOf(arr.length(), Crates.MAX_TRACKS)) {
                val o = arr.optJSONObject(i) ?: continue
                fun lng(k: String): Long? = if (o.has(k) && !o.isNull(k)) o.optDouble(k).takeIf { !it.isNaN() }?.toLong() else null
                Crates.track(o.optString("title"), o.optString("artist"), o.optString("album"), lng("ms") ?: 0, o.optString("deck"), lng("mixIn"), lng("mixOut"))?.let(out::add)
            }
            Crate(j.optString("name", name).take(60).ifBlank { name }, out)
        }
    } catch (e: Exception) { Crate(name, emptyList(), error = "That file isn't an AudioVerse crate.") }

    fun parseAny(text: String, name: String = ""): Crate = if (isJson(text)) parse(text, name) else Crates.parseText(text, name)

    fun write(name: String, tracks: List<CrateTrack>): String {
        val arr = org.json.JSONArray()
        for (t in tracks) arr.put(org.json.JSONObject().apply {
            put("title", t.title); put("artist", t.artist); put("album", t.album); put("ms", t.ms); put("deck", t.deck)
            t.mixIn?.let { put("mixIn", it) }; t.mixOut?.let { put("mixOut", it) }
        })
        return org.json.JSONObject().apply {
            put("format", "audioverse-crate"); put("version", 1); put("name", name); put("app", "AudioVerse Android")
            put("created", java.time.Instant.now().toString()); put("tracks", arr)
        }.toString(1)
    }
}
