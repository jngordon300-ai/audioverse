package com.jaygordonai.audioverse.app.capture

import java.net.URI

/**
 * What Media Capture accepts — the same allowlist as the Mac companion (engine.py 1.1).
 * Only public post/video pages on X, Reddit, OK.ru and Dailymotion; never playlists,
 * logins, cookies, or protected services (Spotify, YouTube, streaming apps).
 */
object CaptureRules {
    val AUDIO = listOf("mp3", "m4a", "wav", "flac")
    val VIDEO = listOf("best", "1080", "720", "480")
    const val MAX_FILESIZE = "8G"
    const val MIN_FREE_BYTES = 2L * 1024 * 1024 * 1024

    const val PLAYLIST_MAX = 200
    private val X = Regex("""/[A-Za-z0-9_]+/status/\d+(?:/video/\d)?/?""")
    private val REDDIT = Regex("""/r/[A-Za-z0-9_]+/comments/[A-Za-z0-9]+(?:/[^/]*)?/?""")
    private val OK = Regex("""/video/\d+/?""")
    private val DM = Regex("""/video/[A-Za-z0-9_]+/?""")
    private val SHORT = Regex("""/[A-Za-z0-9]+/?""")
    private val VIMEO = Regex("""/\d+/?""")
    private val RUMBLE = Regex("""/(?:embed/)?v[a-z0-9]{4,12}(?:-[A-Za-z0-9_.-]{0,200}\.html)?/?""")
    private val YT_ID = Regex("""[A-Za-z0-9_-]{11}""")
    private val YT_LIST = Regex("""[A-Za-z0-9_-]{10,64}""")
    private val YT_PATH = Regex("""/(?:shorts|live)/([A-Za-z0-9_-]{11})/?""")

    data class Link(val url: String, val playlist: Boolean)

    /**
     * The cleaned link for the allowed sites (same list as the Mac app): YouTube videos and playlists,
     * X, Reddit, OK.ru, Dailymotion, Rumble, Streamable and Vimeo. Never Spotify (DRM) or any other site.
     */
    fun normalize(raw: String): Link? {
        var t = raw.trim(); if (t.isEmpty()) return null
        if (!t.contains("://")) t = "https://$t"
        val u = try { URI(t) } catch (e: Exception) { return null }
        if (u.scheme != "https" || u.rawUserInfo != null || (u.port != -1 && u.port != 443)) return null
        if ((u.rawQuery?.length ?: 0) > 2000) return null
        val host = u.host?.lowercase() ?: return null
        val path = u.rawPath ?: return null
        val q = (u.rawQuery ?: "").split('&').mapNotNull { kv -> kv.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        fun plain() = Link("https://$host$path", false)
        return when (host) {
            "x.com", "www.x.com", "twitter.com", "www.twitter.com", "mobile.twitter.com" -> if (X.matches(path)) plain() else null
            "reddit.com", "www.reddit.com", "old.reddit.com" -> if (REDDIT.matches(path)) plain() else null
            "ok.ru", "www.ok.ru", "m.ok.ru" -> if (OK.matches(path)) plain() else null
            "dailymotion.com", "www.dailymotion.com" -> if (DM.matches(path)) plain() else null
            "dai.ly", "streamable.com", "www.streamable.com" -> if (SHORT.matches(path)) plain() else null
            "vimeo.com", "www.vimeo.com" -> if (VIMEO.matches(path)) plain() else null
            "rumble.com", "www.rumble.com" -> if (RUMBLE.matches(path)) plain() else null
            "youtu.be" -> path.removePrefix("/").takeIf { YT_ID.matches(it) }?.let { Link("https://www.youtube.com/watch?v=$it", false) }
            "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com" -> {
                val v = q["v"].orEmpty(); val list = q["list"].orEmpty()
                when {
                    path == "/playlist" && YT_LIST.matches(list) -> Link("https://www.youtube.com/playlist?list=$list", true)
                    path == "/watch" && YT_ID.matches(v) -> Link("https://www.youtube.com/watch?v=$v", false)
                    else -> YT_PATH.matchEntire(path)?.let { Link("https://www.youtube.com/watch?v=${it.groupValues[1]}", false) }
                }
            }
            else -> null
        }
    }

    fun clean(raw: String): String? = normalize(raw)?.url

    fun refusal(raw: String): String =
        if (raw.contains("spotify", true)) "Spotify is DRM-protected; no downloader can save it."
        else "Supported: YouTube videos and playlists, X, Reddit, OK.ru, Dailymotion, Rumble, Streamable and Vimeo links."

    /** First allowed link inside shared text ("Check this out https://x.com/…"). */
    fun findIn(text: String): String? =
        Regex("""(?:https://)?[A-Za-z0-9.-]+\.[a-z]{2,}/[^\s"'<>]+""").findAll(text)
            .map { it.value.trimEnd('.', ',', ')', ']') }.firstNotNullOfOrNull { normalize(it)?.url }

    fun validFormat(audio: Boolean, fmt: String) = if (audio) fmt in AUDIO else fmt in VIDEO

    /** yt-dlp arguments (no shell; the URL is passed separately after the options). */
    fun options(audio: Boolean, fmt: String, dir: String, playlist: Boolean = false): List<Pair<String, String?>> {
        val o = mutableListOf<Pair<String, String?>>(
            "--ignore-config" to null, "--no-mtime" to null, "--restrict-filenames" to null,
            "--max-filesize" to MAX_FILESIZE, "--socket-timeout" to "25", "--retries" to "3", "--fragment-retries" to "5"
        )
        o += if (playlist) listOf("--yes-playlist" to null, "--playlist-items" to "1:$PLAYLIST_MAX", "--ignore-errors" to null,
                                  "-o" to "$dir/%(playlist_index)03d_%(title).100B_%(id)s.%(ext)s")
             else listOf("--no-playlist" to null, "-o" to "$dir/%(title).120B_%(id)s.%(ext)s")
        if (audio) o += listOf("-x" to null, "--audio-format" to fmt, "--audio-quality" to "0")
        else {
            val cap = if (fmt == "best") "" else "[height<=$fmt]"
            o += listOf("-f" to "bv*$cap+ba/b$cap", "--merge-output-format" to "mp4")
        }
        return o
    }

    /** yt-dlp's own short reason, without links. */
    fun reason(stderr: String?): String {
        val line = stderr.orEmpty().lineSequence().firstOrNull { it.startsWith("ERROR:") } ?: return "The source didn't allow this download."
        if ("not a bot" in line || "Sign in to confirm" in line || "429" in line) return "YouTube is asking this connection to prove it isn't a bot. Try again later or on Wi-Fi."
        return line.removePrefix("ERROR:").replace(Regex("""https?://\S+"""), "")
            .replace(Regex("""^\s*\[[^\]]+]\s*[\w-]+:\s*"""), "").trim().take(160).ifEmpty { "The source didn't allow this download." }
    }

    fun mimeFor(ext: String): String = when (ext.lowercase()) {
        "mp4", "m4v" -> "video/mp4"; "webm" -> "video/webm"; "mkv" -> "video/x-matroska"; "mov" -> "video/quicktime"
        "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"; "wav" -> "audio/wav"; "flac" -> "audio/flac"; "opus" -> "audio/ogg"; "ogg" -> "audio/ogg"
        else -> "application/octet-stream"
    }

    fun title(fileName: String) = fileName.substringBeforeLast('.').replace(Regex("_[A-Za-z0-9-]{4,20}$"), "").replace('_', ' ').trim().ifEmpty { fileName }
}
