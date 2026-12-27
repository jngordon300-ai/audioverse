package com.jaygordonai.audioverse.app.tv

import com.jaygordonai.audioverse.app.iptv.Epg
import com.jaygordonai.audioverse.app.iptv.IptvChannel
import com.jaygordonai.audioverse.app.tv.TabloDirect.Program
import org.json.JSONArray
import org.json.JSONObject

/** One source's channels and listings in the guide. [programs] is keyed by the channel's place in [channels]. */
data class GuideSection(val id: Long, val name: String, val channels: List<IptvChannel>, val programs: Map<Int, List<Program>> = emptyMap(), val note: String? = null)

data class GuideRow(val sourceId: Long, val source: String, val ch: IptvChannel, val programs: List<Program>, val favorite: Boolean) {
    val number get() = ChannelNumbers.of(ch)
}

data class GuideUi(
    val sections: List<GuideSection> = emptyList(), val rows: List<GuideRow> = emptyList(),
    /** null = every source. */
    val source: Long? = null, val loading: Boolean = false, val messages: List<String> = emptyList(), val hidden: Int = 0
)

/** Listings from every source in one shape. Nothing is ever made up: no listing means no block. */
object GuideData {
    const val PER_SOURCE = 300

    /** Sorted, without repeats, and with overlaps trimmed so blocks never sit on top of each other. */
    fun tidy(list: List<Program>): List<Program> {
        val out = ArrayList<Program>(list.size)
        list.filter { it.stop > it.start && it.title.isNotBlank() }.sortedWith(compareBy({ it.start }, { -it.stop })).forEach { p ->
            val last = out.lastOrNull()
            when {
                last == null || p.start >= last.stop -> out += p
                p.start == last.start -> Unit
                else -> { out[out.size - 1] = last.copy(stop = p.start); out += p }
            }
        }
        return out
    }

    fun fromEpg(channels: List<IptvChannel>, epg: Map<String, List<Epg.Prog>>): Map<Int, List<Program>> =
        channels.mapNotNull { c -> epg[Epg.key(c.tvgId)]?.let { l -> c.index to tidy(l.map { Program(it.start, it.stop, it.title, "", "", isNew = false, isLive = false) }) } }.toMap()

    fun fromTablo(channels: List<IptvChannel>, g: TabloDirect.Guide): Map<Int, List<Program>> =
        channels.mapNotNull { c -> g.programs[c.tvgId]?.let { c.index to tidy(it) } }.toMap()

    /** Favorites from every source first, then each source in turn. With all sources showing, long lists are cut to [PER_SOURCE]. */
    fun rows(sections: List<GuideSection>, source: Long?, favorites: Set<String>, key: (IptvChannel) -> String): Pair<List<GuideRow>, Int> {
        val fav = ArrayList<GuideRow>(); val rest = ArrayList<GuideRow>(); var hidden = 0
        sections.filter { source == null || it.id == source }.forEach { s ->
            var n = 0
            s.channels.forEach { c ->
                val f = key(c) in favorites
                if (!f && source == null && n >= PER_SOURCE) { hidden++; return@forEach }
                (if (f) fav else rest) += GuideRow(s.id, s.name, c, s.programs[c.index].orEmpty(), f)
                if (!f) n++
            }
        }
        return (fav + rest) to hidden
    }

    fun nowIndex(list: List<Program>, now: Long): Int = list.indexOfFirst { it.start <= now && now < it.stop }
    fun next(list: List<Program>, now: Long): Program? = list.firstOrNull { it.start > now }

    private fun time(s: String): Long = try { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() } catch (e: Exception) { try { java.time.Instant.parse(s).toEpochMilli() } catch (e2: Exception) { 0 } }

    /** Emby / Jellyfin /LiveTv/Programs items, by channel ID. */
    fun parseServer(items: JSONArray): Map<String, List<Program>> {
        val out = HashMap<String, MutableList<Program>>()
        for (i in 0 until items.length()) {
            val o: JSONObject = items.optJSONObject(i) ?: continue
            val ch = o.optString("ChannelId"); val a = time(o.optString("StartDate")); val b = time(o.optString("EndDate"))
            if (ch.isEmpty() || a == 0L || b == 0L) continue
            out.getOrPut(ch) { ArrayList() } += Program(a, b, o.optString("Name").trim().take(120), o.optString("EpisodeTitle").trim().take(120), o.optString("Overview").trim().take(400),
                isNew = o.optBoolean("IsPremiere"), isLive = o.optBoolean("IsLive"))
        }
        return out.mapValues { tidy(it.value) }
    }
}
