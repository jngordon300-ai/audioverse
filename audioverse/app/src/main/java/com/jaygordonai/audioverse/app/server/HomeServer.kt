package com.jaygordonai.audioverse.app.server

import android.content.Context
import android.net.Uri
import com.jaygordonai.audioverse.app.PlayerHolder
import com.jaygordonai.audioverse.app.player.Track
import com.jaygordonai.audioverse.network.AuthConfig
import com.jaygordonai.audioverse.network.SecretPrefs
import com.jaygordonai.audioverse.network.SecureHeaderInterceptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A video on the home server, for Video → Watch. */
data class ServerVideo(val uri: Uri, val name: String, val sub: String)

/** What the screen shows about the server. Never addresses with logins, never the token. */
data class ServerStatus(
    val configured: Boolean = false,
    val serverName: String = "",
    val via: String? = null,          // "home network / VPN" or "Cloudflare"
    val error: String? = null,
    val songs: Int = 0,
    val videos: Int = 0,
    val dataSaver: Boolean = false,
    val autoSaver: Boolean = true,
    val trustHomeWifi: Boolean = false,
    val homeAddress: String = "",      // shown so you can edit it (no login inside)
    val remoteAddress: String = ""
)

data class ServerLibrary(val tracks: List<Track>, val videos: List<ServerVideo>, val status: ServerStatus)

/**
 * Jellyfin on the Mac Mini, reached two ways:
 *  - Home / VPN: http://<private IP>:8096 (Wi-Fi at home, or Tailscale / Meshnet on the go)
 *  - Cloudflare: https://<tunnel hostname> behind Cloudflare Access (service token)
 * The token and Access keys live in CredentialStore (Keystore-encrypted) and only ever
 * travel as headers (SecureHeaderInterceptor). Songs and videos are saved with
 * jellyfin:// links and resolved to whichever address works right now.
 */
object HomeServer {

    private const val ID_BASE = 1L shl 41
    const val SCHEME = "jellyfin"

    /** Current working base URL (null = not connected). Main-thread reads are fine. */
    @Volatile var base: String? = null; private set
    @Volatile private var userId: String? = null
    @Volatile var dataSaver: Boolean = false; private set
    /** Chair ruling: original quality on Wi-Fi / VPN, Data saver by itself on mobile data. */
    @Volatile var autoSaver: Boolean = true; private set
    @Volatile var metered: Boolean = false
    val effectiveSaver: Boolean get() = dataSaver || (autoSaver && metered)

    private fun prefs(c: Context) = SecretPrefs(c, "audioverse_server", "audioverse_server_v1")

    private val plain = OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()
    private val api: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addNetworkInterceptor(SecureHeaderInterceptor({ PlayerHolder.auth }))
            .connectTimeout(8, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    fun trackId(itemId: String) = ID_BASE + (itemId.hashCode().toLong() and 0xffffffffL)

    /** Host of the saved Home / VPN address (no scheme or port), e.g. for Tablo2Plex on the same Mac. */
    fun homeHost(c: Context): String? = prefs(c).get("home")?.substringAfter("://")?.substringBefore('/')?.substringBefore(':')?.takeIf { it.isNotBlank() }

    fun isConfigured(c: Context): Boolean = prefs(c).get("server_id") != null && PlayerHolder.auth?.hasJellyfin == true

    fun setDataSaver(c: Context, on: Boolean) { dataSaver = on; prefs(c).put("saver", if (on) "1" else null) }
    fun setAutoSaver(c: Context, on: Boolean) { autoSaver = on; prefs(c).put("auto_saver", if (on) null else "0") }

    // ---------------- Trusted home Wi-Fi (U26) ----------------
    private fun settings(c: Context) = c.applicationContext.getSharedPreferences("audioverse_server_settings", Context.MODE_PRIVATE)
    fun loadTrust(c: Context) { com.jaygordonai.audioverse.network.PrivateTransportPolicy.trustHomeWifi = settings(c).getBoolean("trust_wifi", false) }
    fun setTrustHomeWifi(c: Context, on: Boolean) {
        settings(c).edit().putBoolean("trust_wifi", on).apply()
        com.jaygordonai.audioverse.network.PrivateTransportPolicy.trustHomeWifi = on
    }

    /** A plain-http home address may only be used while the transport policy allows it. */
    private fun homeUsable(home: String?): Boolean =
        home != null && (home.startsWith("https://") || com.jaygordonai.audioverse.network.PrivateTransportPolicy.plainHttpAllowed())

    // ---------------- Links ----------------

    /** jellyfin://audio/<id> or jellyfin://video/<id> → a stream URL on the current address (no token in it). */
    fun resolve(uri: Uri): Uri {
        if (uri.scheme != SCHEME) return uri
        val b = base ?: return uri
        val id = uri.lastPathSegment ?: return uri
        val dev = PlayerHolder.auth?.deviceId ?: "audioverse"
        val s = if (uri.host == "video") {
            if (effectiveSaver) "$b/Videos/$id/master.m3u8?MediaSourceId=$id&DeviceId=$dev&VideoCodec=h264&AudioCodec=aac&MaxStreamingBitrate=4000000&TranscodingMaxAudioChannels=2"
            else "$b/Videos/$id/stream?static=true"
        } else {
            if (effectiveSaver) "$b/Audio/$id/universal?UserId=${userId.orEmpty()}&DeviceId=$dev&Container=mp3&TranscodingContainer=mp3&TranscodingProtocol=http&AudioCodec=mp3&MaxStreamingBitrate=192000"
            else "$b/Audio/$id/stream?static=true"
        }
        return Uri.parse(s)
    }

    // ---------------- Connect ----------------

    private fun clean(url: String): String? {
        val u = url.trim().trimEnd('/')
        if (u.isEmpty()) return null
        val withScheme = if (u.startsWith("http://") || u.startsWith("https://")) u else "http://$u"
        return withScheme
    }

    private fun host(url: String) = Uri.parse(url).host.orEmpty()

    /** Signs in once with username + password; the password is not stored. Returns an error or null. */
    suspend fun connect(c: Context, home: String, remote: String, user: String, password: String, cfId: String, cfSecret: String): String? = withContext(Dispatchers.IO) {
        val homeUrl = clean(home)
        val remoteUrl = clean(remote)
        if (homeUrl == null && remoteUrl == null) return@withContext "Enter at least one address"
        if (remoteUrl != null && !remoteUrl.startsWith("https://")) return@withContext "The Cloudflare address must start with https://"
        if (homeUrl != null && homeUrl.startsWith("http://") && !com.jaygordonai.audioverse.network.PrivateNet.isPrivateAddress(host(homeUrl)))
            return@withContext "The home / VPN address must be a private IP like http://100.x.x.x:8096 or http://192.168.x.x:8096 (or use https)"

        val saved = PlayerHolder.auth
        val newCf = cfId.ifBlank { saved?.cfClientId }; val newSecret = cfSecret.ifBlank { saved?.cfClientSecret }
        // Credentials without a token yet, so the sign-in request carries only the Access keys.
        PlayerHolder.setAuth(c, AuthConfig(
            jellyfinHost = remoteUrl?.let(::host), tunnelHost = remoteUrl?.let(::host),
            cfClientId = newCf, cfClientSecret = newSecret, privateHost = homeUrl?.let(::host)
        ))
        if (remoteUrl == null && homeUrl != null && !homeUsable(homeUrl))
            return@withContext "To sign in over the home address, turn on your VPN, or switch on Trusted home Wi-Fi while on your home network"
        val base = pickBase(c, homeUrl, remoteUrl, expectId = null) ?: return@withContext "Can't reach the server on either address"
        val dev = PlayerHolder.auth?.deviceId ?: "audioverse"
        val req = Request.Builder().url("$base/Users/AuthenticateByName")
            .header("Authorization", "MediaBrowser Client=\"AudioVerse\", Device=\"Android\", DeviceId=\"$dev\", Version=\"0.12\"")
            // Emby reads its own header name for the same client details.
            .header("X-Emby-Authorization", "Emby Client=\"AudioVerse\", Device=\"Android\", DeviceId=\"$dev\", Version=\"0.12\"")
            .post(JSONObject().put("Username", user.trim()).put("Pw", password).toString().toRequestBody("application/json".toMediaType()))
            .build()
        val body = try {
            api.newCall(req).execute().use { r ->
                if (r.code == 401) return@withContext "Wrong username or password"
                if (r.code == 403) return@withContext "Cloudflare Access refused the app: check the service token and that the policy is Service Auth"
                if (!r.isSuccessful) return@withContext "The server answered HTTP ${r.code}"
                JSONObject(r.body?.string() ?: "{}")
            }
        } catch (e: IOException) { return@withContext "Couldn't reach the server" }
        val token = body.optString("AccessToken").ifBlank { return@withContext "The server didn't return a login" }
        val uid = body.optJSONObject("User")?.optString("Id").orEmpty()
        val serverId = body.optString("ServerId")
        PlayerHolder.setAuth(c, PlayerHolder.auth!!.copy(jellyfinToken = token, jellyfinHost = remoteUrl?.let(::host) ?: homeUrl?.let(::host)))
        prefs(c).apply {
            put("home", homeUrl); put("remote", remoteUrl); put("user_id", uid); put("server_id", serverId)
        }
        null
    }

    /** Signs out: revokes the token on the server, then wipes everything saved here. */
    suspend fun disconnect(c: Context) = withContext(Dispatchers.IO) {
        try { cacheFile(c).delete() } catch (_: Exception) { }
        base?.let { b -> try { api.newCall(Request.Builder().url("$b/Sessions/Logout").post(ByteArray(0).toRequestBody()).build()).execute().close() } catch (_: Exception) { } }
        base = null; userId = null
        prefs(c).clearAll()
        PlayerHolder.setAuth(c, null)
    }

    /**
     * Home / VPN address first (fast, free), Cloudflare second. The private address is only
     * used if the server there reports the same server ID we signed in to, so a stranger's
     * device at the same IP on some other Wi-Fi never receives the token.
     */
    private fun pickBase(c: Context, home: String?, remote: String?, expectId: String?): String? {
        fun probe(url: String, viaPlain: Boolean): String? = try {
            val client = if (viaPlain) plain else api
            client.newCall(Request.Builder().url("$url/System/Info/Public").build()).execute().use { r ->
                if (!r.isSuccessful) null else JSONObject(r.body?.string() ?: "{}").optString("Id")
            }
        } catch (e: Exception) { null }
        if (home != null && homeUsable(home)) {
            val id = probe(home, viaPlain = true) // no headers at all on the identity check
            if (id != null && (expectId == null || id == expectId)) return home
        }
        if (remote != null) {
            val id = probe(remote, viaPlain = false) // needs the Access keys
            if (id != null && (expectId == null || id == expectId)) return remote
        }
        return null
    }

    // ---------------- Library ----------------

    suspend fun load(c: Context, onProgress: (String) -> Unit): ServerLibrary? = withContext(Dispatchers.IO) {
        val p = prefs(c)
        val serverId = p.get("server_id") ?: return@withContext null
        dataSaver = p.get("saver") == "1"
        autoSaver = p.get("auto_saver") != "0"
        val home = p.get("home"); val remote = p.get("remote")
        val status = ServerStatus(configured = true, dataSaver = dataSaver, autoSaver = autoSaver,
            trustHomeWifi = com.jaygordonai.audioverse.network.PrivateTransportPolicy.trustHomeWifi, homeAddress = home.orEmpty(), remoteAddress = remote.orEmpty())
        if (PlayerHolder.auth?.hasJellyfin != true) return@withContext ServerLibrary(emptyList(), emptyList(), status.copy(error = "Signed out. Connect again."))
        onProgress("Looking for your home server…")
        val b = pickBase(c, home, remote, serverId)
        base = b; userId = p.get("user_id")
        if (b == null) return@withContext fromCache(c, status, serverId,
            if (home != null && !homeUsable(home) && remote == null) "Home address needs your VPN on (or Trusted home Wi-Fi switched on)"
            else "Server not reachable. At home: is the Mac Mini on, and are you on its Wi-Fi? Away: is Cloudflare set up?")
        val via = if (b == home) "home network / VPN" else "Cloudflare"
        try {
            val name = api.newCall(Request.Builder().url("$b/System/Info/Public").build()).execute().use { JSONObject(it.body?.string() ?: "{}").optString("ServerName") }
            val tracks = ArrayList<Track>()
            pages(b, "Audio", "Name,Album,AlbumArtist,Artists,RunTimeTicks,IndexNumber", "AlbumArtist,Album,ParentIndexNumber,IndexNumber") { o ->
                val id = o.getString("Id")
                tracks += Track(
                    id = trackId(id), uri = Uri.parse("$SCHEME://audio/$id"),
                    title = o.optString("Name").ifBlank { "Untitled" },
                    artist = o.optString("AlbumArtist").ifBlank { o.optJSONArray("Artists")?.optString(0).orEmpty() }.ifBlank { "Unknown artist" },
                    album = o.optString("Album"),
                    durationMs = o.optLong("RunTimeTicks") / 10_000,
                    trackNumber = o.optInt("IndexNumber"),
                    folder = "Home server"
                )
                if (tracks.size % 1000 == 0) onProgress("Home server · ${tracks.size} songs…")
            }
            val videos = ArrayList<ServerVideo>()
            pages(b, "Movie,Episode,Video,MusicVideo", "Name,SeriesName,ParentIndexNumber,IndexNumber,ProductionYear", "SeriesSortName,SortName,ParentIndexNumber,IndexNumber") { o ->
                val id = o.getString("Id")
                val series = o.optString("SeriesName")
                val sub = if (series.isNotBlank()) "$series · S${o.optInt("ParentIndexNumber")}E${o.optInt("IndexNumber")}"
                    else listOfNotNull(o.optString("Type").takeIf { it.isNotBlank() }, o.optInt("ProductionYear").takeIf { it > 0 }?.toString()).joinToString(" · ")
                videos += ServerVideo(Uri.parse("$SCHEME://video/$id"), o.optString("Name").ifBlank { "Untitled" }, sub)
            }
            saveCache(c, serverId, name, tracks, videos)
            ServerLibrary(tracks, videos, status.copy(serverName = name, via = via, songs = tracks.size, videos = videos.size))
        } catch (e: HttpFail) {
            if (e.code == 401) ServerLibrary(emptyList(), emptyList(), status.copy(via = via, error = "The server signed this phone out. Connect again."))
            else fromCache(c, status.copy(via = via), serverId, "The server answered HTTP ${e.code}")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            fromCache(c, status.copy(via = via), serverId, "Lost the connection while loading")
        }
    }

    // ---------------- Live TV (Emby / Jellyfin tuners: HDHomeRun, Tablo via a proxy, M3U) ----------------

    data class LiveChannel(val id: String, val number: String, val name: String)
    data class LiveStream(val url: String, val liveStreamId: String?, val playSessionId: String?)

    /** Finds a working address if the library hasn't been loaded yet this session. */
    private fun ensureBase(c: Context): String? {
        base?.let { return it }
        val p = prefs(c); val id = p.get("server_id") ?: return null
        if (PlayerHolder.auth?.hasJellyfin != true) return null
        return pickBase(c, p.get("home"), p.get("remote"), id)?.also { base = it; userId = p.get("user_id") }
    }

    /** The server's Live TV channels, or null when not signed in / unreachable. */
    suspend fun liveChannels(c: Context): List<LiveChannel>? = withContext(Dispatchers.IO) {
        val b = ensureBase(c) ?: return@withContext null
        val uid = userId ?: return@withContext null
        // Page through every channel: antenna + IPTV (e.g. Gamma via Xtream Tuner) can be thousands,
        // and a single capped request silently dropped channels late in the alphabet (NBC 10.1).
        val all = ArrayList<JSONObject>(); var start = 0; val page = 1000
        while (start < 20_000) {
            val o = api.newCall(Request.Builder().url("$b/LiveTv/Channels?UserId=$uid&EnableImages=false&EnableUserData=false&SortBy=SortName&StartIndex=$start&Limit=$page").build()).execute().use { r ->
                if (!r.isSuccessful) throw HttpFail(r.code)
                JSONObject(r.body?.string() ?: "{}")
            }
            val items = o.optJSONArray("Items") ?: break
            for (i in 0 until items.length()) all.add(items.getJSONObject(i))
            start += items.length()
            if (items.length() < page || start >= o.optInt("TotalRecordCount", start)) break
        }
        all.distinctBy { it.optString("Id") }
            .map { LiveChannel(it.getString("Id"), it.optString("ChannelNumber", it.optString("Number")), it.optString("Name").ifBlank { "Channel" }) }
            .sortedWith(compareBy({ it.number.substringBefore('.').toIntOrNull() ?: 9999 }, { it.number.substringAfter('.', "0").toIntOrNull() ?: 0 }, { it.name }))
    }

    /** Listings for the next few hours, by channel ID. Works without naming channels, so one call covers a long lineup. */
    suspend fun livePrograms(c: Context, from: Long, to: Long): Map<String, List<com.jaygordonai.audioverse.app.tv.TabloDirect.Program>> = withContext(Dispatchers.IO) {
        val b = ensureBase(c) ?: return@withContext emptyMap()
        val uid = userId ?: return@withContext emptyMap()
        val all = org.json.JSONArray(); var start = 0; val page = 2000
        while (start < 20_000) {
            val o = api.newCall(Request.Builder().url("$b/LiveTv/Programs?UserId=$uid&MinEndDate=${java.time.Instant.ofEpochMilli(from)}&MaxStartDate=${java.time.Instant.ofEpochMilli(to)}" +
                "&SortBy=StartDate&Fields=Overview&EnableImages=false&EnableUserData=false&StartIndex=$start&Limit=$page").build()).execute().use { r ->
                if (!r.isSuccessful) throw HttpFail(r.code)
                JSONObject(r.body?.string() ?: "{}")
            }
            val items = o.optJSONArray("Items") ?: break
            for (i in 0 until items.length()) all.put(items.getJSONObject(i))
            start += items.length()
            if (items.length() < page) break
        }
        com.jaygordonai.audioverse.app.tv.GuideData.parseServer(all)
    }

    /**
     * Tunes a channel: the server opens the tuner and hands back an H.264/AAC HLS address
     * (antenna MPEG-2 isn't playable on most phones). The login never goes in the URL:
     * any api_key the server adds is removed, and the token travels as a header.
     */
    suspend fun openLive(c: Context, channelId: String): LiveStream? = withContext(Dispatchers.IO) {
        val b = ensureBase(c) ?: return@withContext null
        val uid = userId ?: return@withContext null
        val dev = PlayerHolder.auth?.deviceId ?: "audioverse"
        val bitrate = if (effectiveSaver) 4_000_000 else 12_000_000
        val profile = JSONObject()
            .put("MaxStreamingBitrate", bitrate)
            .put("DirectPlayProfiles", org.json.JSONArray())
            .put("TranscodingProfiles", org.json.JSONArray().put(JSONObject().put("Container", "ts").put("Type", "Video").put("Protocol", "hls")
                .put("VideoCodec", "h264").put("AudioCodec", "aac").put("Context", "Streaming").put("MaxAudioChannels", "2")))
        val body = JSONObject().put("UserId", uid).put("DeviceProfile", profile).put("AutoOpenLiveStream", true).put("MaxStreamingBitrate", bitrate)
        val info = api.newCall(Request.Builder()
            .url("$b/Items/$channelId/PlaybackInfo?UserId=$uid&AutoOpenLiveStream=true&IsPlayback=true&MaxStreamingBitrate=$bitrate")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { r ->
            if (!r.isSuccessful) throw HttpFail(r.code)
            JSONObject(r.body?.string() ?: "{}")
        }
        val ms = info.optJSONArray("MediaSources")?.optJSONObject(0) ?: return@withContext null
        val msId = ms.optString("Id"); val ls = ms.optString("LiveStreamId").ifBlank { null }
        val session = info.optString("PlaySessionId").ifBlank { null }
        val path = ms.optString("TranscodingUrl").ifBlank {
            "/Videos/$channelId/master.m3u8?MediaSourceId=$msId&DeviceId=$dev&VideoCodec=h264&AudioCodec=aac&MaxStreamingBitrate=$bitrate&TranscodingMaxAudioChannels=2" +
                (ls?.let { "&LiveStreamId=$it" } ?: "") + (session?.let { "&PlaySessionId=$it" } ?: "")
        }
        LiveStream(stripKey(if (path.startsWith("http")) path else b + (if (path.startsWith("/")) "" else "/") + path), ls, session)
    }

    /** Frees the tuner (a Tablo or HDHomeRun has only a few). Best effort. */
    suspend fun closeLive(s: LiveStream?) = withContext(Dispatchers.IO) {
        val b = base ?: return@withContext
        try {
            s?.playSessionId?.let { api.newCall(Request.Builder().url("$b/Videos/ActiveEncodings?PlaySessionId=$it").delete().build()).execute().close() }
            s?.liveStreamId?.let { api.newCall(Request.Builder().url("$b/LiveStreams/Close?LiveStreamId=$it").post(ByteArray(0).toRequestBody()).build()).execute().close() }
        } catch (_: Exception) { }
    }

    /** Removes api_key / ApiKey / X-Emby-Token query parameters (unit tested). */
    fun stripKey(url: String): String {
        val q = url.indexOf('?'); if (q < 0) return url
        val kept = url.substring(q + 1).split('&').filter { p -> val k = p.substringBefore('=').lowercase(); k != "api_key" && k != "apikey" && k != "x-emby-token" && p.isNotEmpty() }
        return url.substring(0, q) + if (kept.isEmpty()) "" else "?" + kept.joinToString("&")
    }

    private class HttpFail(val code: Int) : IOException()

    // ---------------- saved library: shown at once next time and whenever the server can't be reached ----------------
    // Lives in app-private storage; holds titles and server item IDs only (no addresses, no login).
    private fun cacheFile(c: Context) = java.io.File(c.filesDir, "server_library.json")

    private fun saveCache(c: Context, serverId: String, name: String, tracks: List<Track>, videos: List<ServerVideo>) {
        try {
            val t = org.json.JSONArray(); tracks.forEach { x ->
                t.put(org.json.JSONArray().put(x.uri.lastPathSegment).put(x.title).put(x.artist).put(x.album).put(x.durationMs).put(x.trackNumber)) }
            val v = org.json.JSONArray(); videos.forEach { x -> v.put(org.json.JSONArray().put(x.uri.lastPathSegment).put(x.name).put(x.sub)) }
            val tmp = java.io.File(c.filesDir, "server_library.tmp")
            tmp.writeText(JSONObject().put("server", serverId).put("name", name).put("at", System.currentTimeMillis()).put("t", t).put("v", v).toString())
            tmp.renameTo(cacheFile(c))
        } catch (_: Exception) { }
    }

    private fun fromCache(c: Context, status: ServerStatus, serverId: String, why: String): ServerLibrary {
        val o = try { JSONObject(cacheFile(c).readText()) } catch (_: Exception) { null }
        if (o == null || o.optString("server") != serverId) return ServerLibrary(emptyList(), emptyList(), status.copy(error = why))
        val tracks = ArrayList<Track>(); val ta = o.optJSONArray("t") ?: org.json.JSONArray()
        for (i in 0 until ta.length()) { val a = ta.getJSONArray(i); val id = a.getString(0)
            tracks += Track(id = trackId(id), uri = Uri.parse("$SCHEME://audio/$id"), title = a.optString(1), artist = a.optString(2), album = a.optString(3),
                durationMs = a.optLong(4), trackNumber = a.optInt(5), folder = "Home server") }
        val videos = ArrayList<ServerVideo>(); val va = o.optJSONArray("v") ?: org.json.JSONArray()
        for (i in 0 until va.length()) { val a = va.getJSONArray(i); videos += ServerVideo(Uri.parse("$SCHEME://video/${a.getString(0)}"), a.optString(1), a.optString(2)) }
        val age = (System.currentTimeMillis() - o.optLong("at")) / 3_600_000
        return ServerLibrary(tracks, videos, status.copy(serverName = o.optString("name"), songs = tracks.size, videos = videos.size,
            error = "$why. Showing your saved library (${if (age < 1) "under an hour" else "$age h"} old); it plays when the server is reachable."))
    }

    private fun pages(b: String, types: String, fields: String, sort: String, each: (JSONObject) -> Unit) {
        val uid = userId ?: throw HttpFail(401)
        var start = 0
        while (start < 60_000) {
            val url = "$b/Users/$uid/Items?IncludeItemTypes=$types&Recursive=true&Fields=$fields&SortBy=$sort" +
                "&StartIndex=$start&Limit=2000&EnableImages=false&EnableUserData=false&EnableTotalRecordCount=true"
            var o: JSONObject? = null
            for (attempt in 1..3) {
                try {
                    o = api.newCall(Request.Builder().url(url).build()).execute().use { r ->
                        if (!r.isSuccessful) throw HttpFail(r.code)
                        JSONObject(r.body?.string() ?: "{}")
                    }
                    break
                } catch (e: HttpFail) { if (e.code in 400..499 || attempt == 3) throw e; Thread.sleep(800L * attempt) }
                catch (e: IOException) { if (attempt == 3) throw e; Thread.sleep(800L * attempt) }
            }
            val items = o?.optJSONArray("Items") ?: break
            for (i in 0 until items.length()) each(items.getJSONObject(i))
            start += items.length()
            if (items.length() < 2000 || start >= o.optInt("TotalRecordCount", start)) break
        }
    }
}
