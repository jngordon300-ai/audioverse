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

    private val x = Regex("""/[A-Za-z0-9_]+/status/\d+/?""")
    private val reddit = Regex("""/r/[A-Za-z0-9_]+/comments/[A-Za-z0-9]+(?:/[^/]*)?/?""")
    private val ok = Regex("""/video/\d+/?""")
    private val dm = Regex("""/video/[A-Za-z0-9_]+/?""")
    private val dai = Regex("""/[A-Za-z0-9]+/?""")

    /** The cleaned URL (scheme, host, path; no query, fragment or credentials) or null if not allowed. */
    fun clean(raw: String): String? {
        val u = try { URI(raw.trim()) } catch (e: Exception) { return null }
        if (u.scheme != "https" || u.rawUserInfo != null || (u.port != -1 && u.port != 443) || u.rawFragment != null) return null
        if ((u.rawQuery?.length ?: 0) > 2000) return null
        val host = u.host?.lowercase() ?: return null
        val path = u.rawPath ?: return null
        val ok = when (host) {
            "x.com", "www.x.com", "twitter.com", "www.twitter.com", "mobile.twitter.com" -> x.matches(path)
            "reddit.com", "www.reddit.com", "old.reddit.com" -> reddit.matches(path)
            "ok.ru", "www.ok.ru", "m.ok.ru" -> this.ok.matches(path)
            "dailymotion.com", "www.dailymotion.com" -> dm.matches(path)
            "dai.ly" -> dai.matches(path)
            else -> false
        }
        return if (ok) "https://$host$path" else null
    }

    /** First allowed link inside shared text ("Check this out https://x.com/…"). */
    fun findIn(text: String): String? =
        Regex("""https://[^\s"'<>]+""").findAll(text).map { it.value.trimEnd('.', ',', ')', ']') }.firstNotNullOfOrNull { clean(it) }

    fun validFormat(audio: Boolean, fmt: String) = if (audio) fmt in AUDIO else fmt in VIDEO

    /** yt-dlp arguments (no shell; the URL is passed separately after the options). */
    fun options(audio: Boolean, fmt: String, outTemplate: String): List<Pair<String, String?>> {
        val o = mutableListOf<Pair<String, String?>>(
            "--ignore-config" to null, "--no-playlist" to null, "--no-mtime" to null, "--restrict-filenames" to null,
            "--max-filesize" to MAX_FILESIZE, "--socket-timeout" to "25", "--retries" to "3", "--fragment-retries" to "5",
            "-o" to outTemplate
        )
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
        return line.removePrefix("ERROR:").replace(Regex("""https?://\S+"""), "")
            .replace(Regex("""^\s*\[[^\]]+]\s*[\w-]+:\s*"""), "").trim().take(160).ifEmpty { "The source didn't allow this download." }
    }

    fun mimeFor(ext: String): String = when (ext.lowercase()) {
        "mp4", "m4v" -> "video/mp4"; "webm" -> "video/webm"; "mkv" -> "video/x-matroska"; "mov" -> "video/quicktime"
        "mp3" -> "audio/mpeg"; "m4a" -> "audio/mp4"; "wav" -> "audio/wav"; "flac" -> "audio/flac"; "opus" -> "audio/ogg"; "ogg" -> "audio/ogg"
        else -> "application/octet-stream"
    }

    fun title(fileName: String) = fileName.substringBeforeLast('.').replace(Regex("_[A-Za-z0-9_-]{4,20}$"), "").replace('_', ' ').trim().ifEmpty { fileName }
}
