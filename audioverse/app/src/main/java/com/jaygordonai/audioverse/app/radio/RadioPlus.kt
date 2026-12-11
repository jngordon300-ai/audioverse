package com.jaygordonai.audioverse.app.radio

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import com.jaygordonai.audioverse.app.PlayerHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Radio Plus (native): worldwide station search, your own stations, a stream recorder and a sleep timer.
 * Independent implementation; the only outside service is the public Radio Browser directory, which is
 * contacted only when you press Search. Nothing about you is sent beyond the search words.
 */
object RadioPlus {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // ---------------- Directory ----------------
    private val MIRRORS = listOf("de1.api.radio-browser.info", "nl1.api.radio-browser.info", "at1.api.radio-browser.info")
    private val ADULT = Regex("\\b(xxx|porn|adult|erotic|sex)\\b", RegexOption.IGNORE_CASE)

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true).build()

    /** Only plain public http(s) links: no logins inside the link. */
    fun cleanUrl(u: String): String? {
        val x = u.trim().toHttpUrlOrNull() ?: return null
        if (x.username.isNotEmpty() || x.password.isNotEmpty()) return null
        return x.toString()
    }

    /** Searches Radio Browser (name / call sign, country code, genre). Tries the next mirror if one fails. */
    suspend fun search(name: String, country: String, tag: String): Result<List<Station>> = withContext(Dispatchers.IO) {
        var last: Exception? = null
        for (host in MIRRORS) {
            try {
                val url = okhttp3.HttpUrl.Builder().scheme("https").host(host).addPathSegments("json/stations/search").apply {
                    addQueryParameter("hidebroken", "true"); addQueryParameter("limit", "100")
                    addQueryParameter("order", "votes"); addQueryParameter("reverse", "true")
                    if (name.isNotBlank()) addQueryParameter("name", name.trim().take(100))
                    if (country.isNotBlank()) addQueryParameter("countrycode", country.trim().take(2).uppercase())
                    if (tag.isNotBlank()) addQueryParameter("tag", tag.trim().take(60))
                }.build()
                val body = http.newCall(Request.Builder().url(url).header("User-Agent", "AudioVerse/0.18").build()).execute().use { r ->
                    if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}")
                    r.body?.string() ?: "[]"
                }
                val arr = JSONArray(body)
                val out = LinkedHashMap<String, Station>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val link = cleanUrl(o.optString("url_resolved")) ?: cleanUrl(o.optString("url")) ?: continue
                    val nm = o.optString("name").trim().take(120).ifBlank { "Unnamed station" }
                    val tags = o.optString("tags").take(160)
                    if (ADULT.containsMatchIn("$nm $tags")) continue
                    val where = listOf(o.optString("state"), o.optString("country")).filter { it.isNotBlank() }.joinToString(", ").take(120)
                    val codec = o.optString("codec").take(12)
                    val kbps = o.optInt("bitrate")
                    val info = listOf(codec, if (kbps > 0) "$kbps kbps" else "", tags).filter { it.isNotBlank() }.joinToString(" · ")
                    out.putIfAbsent(link, Station(nm, where, info, "discover", "audio", link))
                }
                return@withContext Result.success(out.values.toList())
            } catch (e: Exception) { last = e }
        }
        Result.failure(last ?: IllegalStateException("Radio Browser unavailable"))
    }

    // ---------------- My stations ----------------
    private const val PREFS = "radio_plus"
    private const val K_MINE = "my_stations"

    fun myStations(ctx: Context): List<Station> = try {
        val a = JSONArray(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(K_MINE, "[]"))
        List(a.length()) { i -> a.getJSONObject(i) }.mapNotNull { o ->
            val u = cleanUrl(o.optString("url")) ?: return@mapNotNull null
            Station(o.optString("name").ifBlank { "My station" }, o.optString("city"), "", "custom", "audio", u)
        }
    } catch (_: Exception) { emptyList() }

    /** Returns an error message, or null when saved. */
    fun addStation(ctx: Context, name: String, url: String, city: String): String? {
        val u = cleanUrl(url) ?: return "Enter a direct http(s) stream link without a username or password in it."
        if (name.isBlank()) return "Give the station a name."
        val list = myStations(ctx)
        if (list.any { it.url == u }) return "That stream is already saved."
        if (list.size >= 500) return "You've saved the maximum of 500 stations."
        save(ctx, list + Station(name.trim().take(80), city.trim().take(80), "", "custom", "audio", u))
        return null
    }

    fun removeStation(ctx: Context, url: String) = save(ctx, myStations(ctx).filter { it.url != url })

    private fun save(ctx: Context, list: List<Station>) {
        val a = JSONArray(); list.forEach { a.put(JSONObject().put("name", it.name).put("url", it.url).put("city", it.city)) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(K_MINE, a.toString()).apply()
    }

    // ---------------- Sleep timer ----------------
    data class Sleep(val endsAt: Long = 0L) { val on get() = endsAt > 0L }
    private val _sleep = MutableStateFlow(Sleep())
    val sleep: StateFlow<Sleep> = _sleep.asStateFlow()
    private var sleepJob: Job? = null

    /** Pauses AudioVerse's player after [minutes]. Uses the monotonic clock, so changing the time doesn't affect it. */
    fun startSleep(ctx: Context, minutes: Int) {
        sleepJob?.cancel()
        val app = ctx.applicationContext
        val end = SystemClock.elapsedRealtime() + minutes * 60_000L
        _sleep.value = Sleep(end)
        sleepJob = scope.launch {
            while (isActive && SystemClock.elapsedRealtime() < end) delay(1_000)
            if (isActive) { PlayerHolder.get(app).backend.player.pause(); _sleep.value = Sleep() }
        }
    }

    fun cancelSleep() { sleepJob?.cancel(); _sleep.value = Sleep() }

    // ---------------- Recorder ----------------
    data class Rec(
        val active: Boolean = false, val station: String = "", val startedAt: Long = 0L,
        val bytes: Long = 0L, val message: String = "", val savedName: String = ""
    )
    private val _rec = MutableStateFlow(Rec())
    val rec: StateFlow<Rec> = _rec.asStateFlow()
    private var recJob: Job? = null
    private const val MAX_BYTES = 200L * 1024 * 1024
    private const val MAX_MS = 180L * 60 * 1000
    private val TYPES = mapOf(
        "audio/mpeg" to "mp3", "audio/mp3" to "mp3", "audio/aac" to "aac", "audio/aacp" to "aac",
        "audio/x-aac" to "aac", "audio/ogg" to "ogg", "application/ogg" to "ogg", "audio/flac" to "flac"
    )

    /**
     * Records the station's own stream bytes (no re-encoding) while it plays. Works for direct MP3 / AAC / Ogg
     * Icecast & Shoutcast streams; not for HLS playlists. Saved to Music/AudioVerse Recordings on this phone.
     */
    fun startRecording(ctx: Context, stationName: String, streamUrl: String) {
        if (_rec.value.active) return
        val url = cleanUrl(streamUrl) ?: run { _rec.value = Rec(message = "This station's link can't be recorded."); return }
        if (url.contains(".m3u8", ignoreCase = true)) { _rec.value = Rec(message = "This station uses HLS, which the recorder doesn't support yet."); return }
        val app = ctx.applicationContext
        val started = System.currentTimeMillis()
        _rec.value = Rec(active = true, station = stationName, startedAt = started, message = "Connecting…")
        recJob = scope.launch(Dispatchers.IO) {
            val tmp = File(app.cacheDir, "rec-$started.part")
            var ext = "mp3"; var mime = "audio/mpeg"; var note = "Stopped."
            try {
                // No Icy-MetaData header, so the station sends pure audio (no song-title bytes mixed in).
                val req = Request.Builder().url(url).header("User-Agent", "AudioVerse/0.18").build()
                val client = http.newBuilder().readTimeout(30, TimeUnit.SECONDS).build()
                client.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) throw IllegalStateException("The station answered HTTP ${r.code}.")
                    val type = (r.header("Content-Type") ?: "").substringBefore(';').trim().lowercase()
                    ext = TYPES[type] ?: throw IllegalStateException("Not a direct audio stream ($type); this station can't be recorded.")
                    mime = if (ext == "aac") "audio/aac" else type
                    val input = r.body?.byteStream() ?: throw IllegalStateException("No audio received.")
                    val free = app.cacheDir.usableSpace
                    if (free < 100L * 1024 * 1024) throw IllegalStateException("Not enough free space to record.")
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(16 * 1024); var total = 0L
                        while (isActive) {
                            val n = input.read(buf); if (n < 0) { note = "The stream ended."; break }
                            out.write(buf, 0, n); total += n
                            _rec.update { it.copy(bytes = total, message = "") }
                            if (total >= MAX_BYTES) { note = "Size limit reached."; break }
                            if (System.currentTimeMillis() - started >= MAX_MS) { note = "3-hour limit reached."; break }
                        }
                    }
                }
            } catch (e: Exception) {
                note = if (!isActive) "Stopped." else (e.message ?: "Recording failed.")
            }
            val saved = withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { finish(app, tmp, stationName, started, ext, mime) }
            _rec.value = Rec(message = if (saved != null) "$note Saved to Music/AudioVerse Recordings: $saved" else "$note Nothing was saved.", savedName = saved ?: "")
        }
    }

    fun stopRecording() { recJob?.cancel() }

    /** Moves the finished file into MediaStore (Music/AudioVerse Recordings), then deletes the temp copy. */
    private fun finish(ctx: Context, tmp: File, station: String, started: Long, ext: String, mime: String): String? {
        try {
            if (!tmp.exists() || tmp.length() < 4096) return null
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HHmm", java.util.Locale.US).format(java.util.Date(started))
            val name = "${station.replace(Regex("[^A-Za-z0-9 _-]"), "_").take(60).trim()} $stamp.$ext"
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                put(MediaStore.Audio.Media.MIME_TYPE, mime)
                put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/AudioVerse Recordings")
                put(MediaStore.Audio.Media.TITLE, "$station · $stamp")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val resolver = ctx.contentResolver
            val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            try {
                resolver.openOutputStream(uri)?.use { out -> tmp.inputStream().use { it.copyTo(out) } } ?: throw IllegalStateException()
                resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) { resolver.delete(uri, null, null); return null }
            return name
        } finally { tmp.delete() }
    }
}
