package com.jaygordonai.audioverse.app.ringside

/**
 * Ringside matches: connects the videos you already have to the people in the catalog, with bookmarks.
 * Pure logic (unit tested). Three rules run through all of it:
 *  - A name in a file name is only ever a suggestion. You confirm who is in a match.
 *  - Links and bookmarks belong to the file's name, not its address, so they survive a move to another drive,
 *    and work from a folder, the home server or another device.
 *  - Files are never moved, copied, renamed or opened to do this.
 */
data class RsMark(val ms: Long, val label: String = "")

/** What you've recorded about one video file: who's in it, who isn't, and your bookmarks. */
data class RsFile(val name: String, val people: Set<String> = emptySet(), val not: Set<String> = emptySet(), val marks: List<RsMark> = emptyList()) {
    val isEmpty: Boolean get() = people.isEmpty() && not.isEmpty() && marks.isEmpty()
}

/** A video this device can see now. */
data class RsSource(val uri: String, val name: String, val where: String)
/** One file, with every place it can be played from. */
data class RsItem(val key: String, val name: String, val copies: List<RsSource>)
/** A suggested person. [sure] = the full name is in the title; otherwise it's a one-word name to check. */
data class RsHit(val person: String, val sure: Boolean)

data class RsRow(val key: String, val name: String, val item: RsItem?, val people: Set<String>, val suggested: List<RsHit>, val leads: List<String>, val marks: List<RsMark>) {
    val linked: Boolean get() = people.isNotEmpty() || leads.isNotEmpty()
}

enum class RsShow(val label: String) { LINKED("Linked"), REVIEW("To review"), CONTINUE("Continue"), MARKED("Bookmarked"), ALL("All videos") }

object RsMatches {
    const val MAX_MARKS = 300
    private val EXT = Regex("\\.(mp4|mkv|webm|mov|avi|m4v|ts|m2ts|mpg|mpeg|wmv|flv|3gp)$", RegexOption.IGNORE_CASE)
    private val COPIED = Regex("\\.(mp4|mkv|webm)-\\d{4}-\\d{2}-\\d{2}T[\\d.]+$", RegexOption.IGNORE_CASE)
    private val DATED = Regex("^(\\d{4}-\\d{2}-\\d{2}) - (.+)$")
    private val CHANNEL = Regex("^(.*\\S)\\s*\\[([^\\[\\]]+)]$")
    private val SPACE = Regex("\\s+")
    private val APOS = Regex("['’‘`´ʼ]")
    private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
    private val JOIN = Regex("\\b(vs|v|versus|and|with|w|ft|feat|featuring)\\b\\.?")
    private val PUNCT = Regex("[^\\p{L}\\p{N}\\s]+")
    private val BOUT = Regex("\\b(vs|v|versus|match|wrestling|championship)\\b")

    // ---------------- file names ----------------

    private fun base(name: String) = name.trim().replace(EXT, "")

    /** The same file has the same key in every place: no extension, case, accents or odd spacing. */
    fun key(name: String): String = Ringside.fold(base(name)).replace(SPACE, " ").take(300)

    /** File names can't hold / : ? " or |, so downloads use look-alikes. Shown as the real characters. */
    private fun plain(s: String): String = buildString { s.forEach { c -> append(when (c) { '⧸' -> '/'; '｜' -> '|'; '：' -> ':'; '？' -> '?'; '＂' -> '"'; '￼' -> ' '; '＊' -> '*'; else -> c }) } }.replace(SPACE, " ").trim()

    data class Parts(val title: String, val date: String, val channel: String)

    /** "2024-01-01 - Title [Channel]" → its parts. Brackets count as a channel only in that pattern. */
    fun parts(name: String): Parts {
        val b = base(name).replace(COPIED, "")
        val d = DATED.find(b) ?: return Parts(plain(b), "", "")
        val c = CHANNEL.find(d.groupValues[2])
        return Parts(plain(c?.groupValues?.get(1) ?: d.groupValues[2]), d.groupValues[1], plain(c?.groupValues?.get(2).orEmpty()))
    }

    /** Groups what the device can see by file. A copy on the home server comes first: it plays anywhere. */
    fun library(files: List<RsSource>): List<RsItem> {
        val m = LinkedHashMap<String, MutableList<RsSource>>()
        files.forEach { f -> val k = key(f.name); if (k.isNotEmpty()) m.getOrPut(k) { ArrayList() }.let { l -> if (l.none { it.uri == f.uri }) l += f } }
        return m.map { (k, l) -> RsItem(k, l[0].name, l.sortedBy { if (it.uri.startsWith("jellyfin:")) 0 else 1 }) }
    }

    // ---------------- names in a title ----------------

    private fun words(s: String): List<String> = Ringside.fold(s).replace(APOS, "").split(NOT_WORD).filter { it.isNotEmpty() }

    /** Every spelling of everyone in the catalog, ready to look up. */
    class Names(c: RsCatalog, aka: Map<String, List<String>>) {
        internal val long = HashMap<String, MutableList<Pair<List<String>, String>>>()
        internal val short = HashMap<String, MutableSet<String>>()
        init {
            c.people.forEach { p -> (listOf(p.name) + p.aliases + aka[p.id].orEmpty()).map(::words).distinct().forEach { w ->
                if (w.size == 1 && w[0].length > 2) short.getOrPut(w[0]) { LinkedHashSet() } += p.id
                if (w.size > 1) {
                    long.getOrPut(w[0]) { ArrayList() } += w to p.id
                    // "CaraLane" for "Cara Lane"
                    val j = w.joinToString(""); if (j.length >= 8) long.getOrPut(j) { ArrayList() } += listOf(j) to p.id
                }
            } }
        }
    }

    /**
     * Who a file name seems to name. The channel is left out: a wrestler's own channel also posts other matches.
     * A name inside a longer known name doesn't count, and a one-word name counts only when it stands alone
     * between "vs", "&" or punctuation ("Ivy vs …", but not "Ivy Robins vs …").
     */
    fun hits(name: String, n: Names): List<RsHit> {
        val title = parts(name).title; val w = words(title)
        class Span(val from: Int, val to: Int, val who: String)
        val spans = ArrayList<Span>()
        for (i in w.indices) n.long[w[i]]?.forEach { (words, who) ->
            if (i + words.size <= w.size && words.indices.all { w[i + it] == words[it] }) spans += Span(i, i + words.size, who)
        }
        val out = LinkedHashMap<String, Boolean>()
        spans.filter { s -> spans.none { o -> o.who != s.who && o.from <= s.from && o.to >= s.to && o.to - o.from > s.to - s.from } }.forEach { out[it.who] = true }
        val flat = Ringside.fold(title).replace(APOS, "")
        if (n.short.isNotEmpty() && BOUT.containsMatchIn(flat))
            flat.replace(JOIN, "|").split(PUNCT).forEach { s -> n.short[s.trim()]?.forEach { out.putIfAbsent(it, false) } }
        return out.map { RsHit(it.key, it.value) }
    }

    // ---------------- the whole picture ----------------

    /** Everything known about every match: what's here now, and what you've linked that isn't connected at the moment. */
    fun rows(library: List<RsItem>, hits: Map<String, List<RsHit>>, u: RsUser): List<RsRow> {
        val leads = HashMap<String, LinkedHashSet<String>>(); val names = LinkedHashMap<String, String>()
        u.media.forEach { (v, l) -> l.forEach { m -> val k = key(m.name); if (k.isNotEmpty()) { leads.getOrPut(k) { LinkedHashSet() } += v; names.putIfAbsent(k, m.name) } } }
        u.files.forEach { (k, f) -> names[k] = f.name }
        fun row(k: String, name: String, item: RsItem?): RsRow {
            val f = u.files[k]; val vs = leads[k]?.toList().orEmpty()
            val people = f?.people.orEmpty() + vs.flatMap { u.participants[it].orEmpty() }
            return RsRow(k, name, item, people, hits[k].orEmpty().filter { it.person !in people && it.person !in f?.not.orEmpty() }, vs, f?.marks.orEmpty())
        }
        val here = library.map { row(it.key, it.name, it) }; val seen = library.mapTo(HashSet()) { it.key }
        return here + names.filterKeys { it !in seen }.map { (k, n) -> row(k, n, null) }
    }

    /** Newest first by the date in the file name; files without one keep their order at the end. */
    fun newestFirst(l: List<RsRow>): List<RsRow> = l.sortedByDescending { parts(it.name).date }

    fun search(l: List<RsRow>, c: RsCatalog, query: String): List<RsRow> {
        val q = Ringside.fold(query).split(SPACE).filter { it.isNotEmpty() }; if (q.isEmpty()) return l
        val names = c.people.associate { it.id to it.name + " " + it.alias }
        return l.filter { r -> val hay = Ringside.fold(plain(r.name) + " " + r.people.joinToString(" ") { names[it].orEmpty() } + " " + r.marks.joinToString(" ") { it.label }); q.all { it in hay } }
    }

    /** The 11-character ID in a YouTube link, or null. */
    fun youtubeId(url: String): String? = Regex("(?:youtube\\.com/(?:watch\\?(?:[^#]*&)?v=|shorts/|live/|embed/)|youtu\\.be/)([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])").find(url)?.groupValues?.get(1)

    data class LeadHint(val video: RsVideo, val sameId: Boolean)

    /**
     * Video leads a file might be. Sharing a video ID is strong; sharing everyone named (two people or more) is only a
     * hint, because the same people often meet more than once. Neither is ever linked without you.
     */
    fun leadHints(c: RsCatalog, u: RsUser, r: RsRow): List<LeadHint> {
        val who = r.people + r.suggested.filter { it.sure }.map { it.person }
        return c.videos.filter { it.id !in r.leads }.mapNotNull { v ->
            val id = youtubeId(v.url)
            if (id != null && r.name.contains(id)) return@mapNotNull LeadHint(v, true)
            val known = u.participants[v.id] ?: Ringside.suggestParticipants(c, v).map { it.id }.toSet()
            if (known.size > 1 && who.containsAll(known)) LeadHint(v, false) else null
        }.sortedByDescending { it.sameId }
    }

    /** Your files most likely to be this lead come first. */
    fun likelyFor(c: RsCatalog, u: RsUser, v: RsVideo, rows: List<RsRow>): List<Pair<RsRow, Boolean>> {
        val id = youtubeId(v.url); val known = u.participants[v.id] ?: Ringside.suggestParticipants(c, v).map { it.id }.toSet()
        return rows.filter { it.item != null }.map { r ->
            val who = r.people + r.suggested.map { it.person }
            r to ((id != null && r.name.contains(id)) || (known.size > 1 && who.containsAll(known)))
        }.sortedByDescending { it.second }
    }

    // ---------------- your changes ----------------

    fun edit(u: RsUser, name: String, f: (RsFile) -> RsFile): RsUser {
        val k = key(name); if (k.isEmpty()) return u
        val n = f(u.files[k] ?: RsFile(name)); return u.copy(files = if (n.isEmpty) u.files - k else u.files + (k to n))
    }
    fun link(u: RsUser, name: String, who: String) = edit(u, name) { it.copy(people = it.people + who, not = it.not - who) }
    fun unlink(u: RsUser, name: String, who: String) = edit(u, name) { it.copy(people = it.people - who) }
    fun notIn(u: RsUser, name: String, who: String) = edit(u, name) { it.copy(people = it.people - who, not = it.not + who) }

    fun mark(u: RsUser, name: String, m: RsMark) = edit(u, name) { f -> f.copy(marks = marks(f.marks + m)) }
    fun rename(u: RsUser, name: String, m: RsMark, label: String) = edit(u, name) { f -> f.copy(marks = marks(f.marks.map { if (it == m) it.copy(label = label) else it })) }
    fun unmark(u: RsUser, name: String, m: RsMark) = edit(u, name) { f -> f.copy(marks = f.marks - m) }

    /** In time order, tidy, no doubles. A second tap within a second of an unnamed bookmark isn't a new one. */
    fun marks(l: List<RsMark>): List<RsMark> {
        val out = ArrayList<RsMark>()
        l.map { RsMark(it.ms.coerceIn(0, 86_400_000), it.label.replace(SPACE, " ").trim().take(120)) }.distinct().sortedBy { it.ms }
            .forEach { m -> if (m.label.isNotEmpty() || out.none { it.label.isEmpty() && m.ms - it.ms < 1_000 }) out += m }
        return out.take(MAX_MARKS)
    }

    /** "1:02:03", "12:40" or "45" → milliseconds, or null. */
    fun time(s: String): Long? {
        val p = s.trim().split(':'); if (p.size > 3 || p.any { !Regex("\\d{1,4}").matches(it) }) return null
        val n = p.map { it.toLong() }; if (n.drop(1).any { it > 59 }) return null
        return (n.fold(0L) { a, x -> a * 60 + x } * 1000).takeIf { it <= 86_400_000 }
    }

    // ---------------- together with imports, undo and export ----------------

    /** Adds only. Where the two disagree about a person, what you decided here stands. */
    fun merge(a: Map<String, RsFile>, b: Map<String, RsFile>): Map<String, RsFile> = a + b.mapValues { (k, y) ->
        val x = a[k] ?: return@mapValues y
        x.copy(people = x.people + (y.people - x.not), not = x.not + (y.not - x.people), marks = marks(x.marks + y.marks))
    }
    fun minus(a: Map<String, RsFile>, b: Map<String, RsFile>): Map<String, RsFile> = a.mapValues { (k, x) ->
        val y = b[k] ?: return@mapValues x
        x.copy(people = x.people - y.people, not = x.not - y.not, marks = x.marks - y.marks.toSet())
    }.filterValues { !it.isEmpty }
}
