package com.jaygordonai.audioverse.app.iptv

import java.net.URI

/**
 * One way to play a channel. A channel can have several (an add-on's alternative feeds,
 * Xtream HLS then MPEG-TS); playback falls through them in order. [url] can carry a provider
 * login, so it is never shown, logged or written to disk.
 */
data class StreamCandidate(
    val url: String,
    val label: String = "",
    val userAgent: String? = null,
    val referrer: String? = null,
    val origin: String? = null,
    val hls: Boolean = false,
    val ts: Boolean = false
) {
    override fun toString(): String = "StreamCandidate($label)" // never the URL
}

/** Result of checking a channel (Check channels) or of trying to play it. */
enum class Health { OK, DEAD, UNSUPPORTED, CHECKING }

/** Why a channel has no playable stream, in words the listener can act on. */
data class StreamDiagnosis(val candidates: List<StreamCandidate>, val torrent: Int = 0, val youtube: Int = 0, val web: Int = 0, val otherScheme: Int = 0, val local: Int = 0) {
    val playable get() = candidates.isNotEmpty()
    fun message(): String {
        val parts = listOfNotNull(
            torrent.takeIf { it > 0 }?.let { "$it torrent" },
            youtube.takeIf { it > 0 }?.let { "$it YouTube" },
            web.takeIf { it > 0 }?.let { "$it website link" + if (it > 1) "s" else "" },
            otherScheme.takeIf { it > 0 }?.let { "$it unsupported link type" + if (it > 1) "s" else "" },
            local.takeIf { it > 0 }?.let { "$it pointing at a home-network address (blocked)" }
        )
        return if (parts.isEmpty()) "The source offered no stream for this channel right now."
        else "No playable stream: only " + parts.joinToString(", ") + ". AudioVerse plays direct video links (HLS, MPEG-TS, MP4)."
    }
}

object Streams {
    /**
     * Streams from third-party sources must not reach into the home network (router pages,
     * the Mac Mini, Tablo2Plex). Same rule as Tablo direct's private-address check, inverted.
     */
    fun isLocalHost(url: String): Boolean {
        val host = try { URI(url).host } catch (_: Exception) { null } ?: return true
        val h = host.lowercase().trim('[', ']')
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home") || h.endsWith(".internal") || h.endsWith(".ts.net") || !h.contains('.') && !h.contains(':')) return true
        if (h == "::1" || h.startsWith("fe80:") || h.startsWith("fc") || h.startsWith("fd")) return h.contains(':')
        val p = h.split('.').mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return false
        return p[0] == 10 || p[0] == 127 || p[0] == 0 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31) ||
            (p[0] == 169 && p[1] == 254) || (p[0] == 100 && p[1] in 64..127)
    }

    fun isDirect(url: String) = url.startsWith("https://", true) || url.startsWith("http://", true)

    /** Guesses the container from the link so the player doesn't have to sniff it. */
    fun candidate(url: String, label: String = "", ua: String? = null, ref: String? = null, origin: String? = null): StreamCandidate {
        val path = url.substringBefore('?').lowercase()
        return StreamCandidate(url, label, ua, ref, origin, hls = path.endsWith(".m3u8") || path.endsWith(".m3u"), ts = path.endsWith(".ts"))
    }
}
