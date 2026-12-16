package com.jaygordonai.audioverse.app.iptv

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.jaygordonai.audioverse.network.SecretPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import com.jaygordonai.audioverse.app.tv.TabloDirect
import com.jaygordonai.audioverse.app.tv.TabloVlc
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/** A saved playlist. [link] is the M3U URL (with the login in it) or a content:// file. */
private data class IptvSource(val id: Long, val name: String, val link: String, val isFile: Boolean, val inline: Boolean = false) {
    override fun toString(): String = "IptvSource($id, $name)" // never the link
}

/** What the screen may know about a source: never the link itself. */
data class SourceInfo(val id: Long, val name: String, val isFile: Boolean, val plainHttp: Boolean, val preset: Boolean = false, val home: Boolean = false, val tablo: Boolean = false)

/** Live TV from the signed-in Emby / Jellyfin server (antenna tuners such as HDHomeRun or a Tablo proxy). */
object HomeTv {
    const val ID = -200L
    const val NAME = "Home TV · Emby"
    const val SCHEME = "embylive:"
    const val GROUP = "Antenna · Home server"
}

/**
 * Free, public, no-login playlists built into the app (https only, nothing secret).
 * Fixed negative ids so they never clash with saved sources.
 */
object IptvPresets {
    data class Preset(val id: Long, val name: String, val url: String)
    val all = listOf(
        Preset(-101, "Free · US", "https://iptv-org.github.io/iptv/countries/us.m3u"),
        Preset(-102, "Free · By category", "https://iptv-org.github.io/iptv/index.category.m3u"),
        Preset(-103, "Free · Worldwide", "https://iptv-org.github.io/iptv/index.m3u"),
        Preset(-104, "Free-TV", "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8"),
        Preset(-105, "Pluto TV US", "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/plutotv_us.m3u"),
        Preset(-106, "Samsung TV Plus US", "https://raw.githubusercontent.com/BuddyChewChew/app-m3u-generator/main/playlists/samsungtvplus_us.m3u"),
        // Regional + category lists from iptv-org (public, free-to-air streams only)
        Preset(-107, "Tri-State · Pennsylvania", "https://iptv-org.github.io/iptv/subdivisions/us-pa.m3u"),
        Preset(-108, "Tri-State · New Jersey", "https://iptv-org.github.io/iptv/subdivisions/us-nj.m3u"),
        Preset(-109, "Diaspora · Africa", "https://iptv-org.github.io/iptv/regions/afr.m3u"),
        Preset(-110, "Diaspora · Caribbean", "https://iptv-org.github.io/iptv/regions/carib.m3u"),
        Preset(-111, "Free · Sports", "https://iptv-org.github.io/iptv/categories/sports.m3u"),
        Preset(-112, "Free · Music", "https://iptv-org.github.io/iptv/categories/music.m3u"),
        Preset(-113, "Free · News", "https://iptv-org.github.io/iptv/categories/news.m3u")
    )

    private val adult = Regex("(?i)(^|[^a-z])(xxx|adult|porn|18\\+)([^a-z]|$)")
    fun isAdultGroup(group: String) = adult.containsMatchIn(group)
}

data class IptvUi(
    val sources: List<SourceInfo> = emptyList(),
    val selectedId: Long? = null,
    val loading: Boolean = false,
    val error: String? = null,
    val total: Int = 0,
    val truncated: Boolean = false,
    val skipped: Int = 0,
    val groups: List<Pair<String, Int>> = emptyList(),
    /** null = all groups. */
    val group: String? = null,
    val query: String = "",
    val visible: List<IptvChannel> = emptyList(),
    val playing: IptvChannel? = null,
    val isPlaying: Boolean = false,
    val buffering: Boolean = false,
    val playError: String? = null,
    /** Last channels watched in this list, newest first (memory only). */
    val recent: List<IptvChannel> = emptyList(),
    /** Text shared or opened from another app, waiting for the listener to confirm the import. Memory only. */
    val pendingImport: PendingImport? = null,
    /** Adult groups (e.g. XXX in the worldwide list) are hidden unless switched on. */
    val showAdult: Boolean = false,
    /** Council ruling C5: the built-in third-party lists are off until the listener turns them on. */
    val freeListsOn: Boolean = false,
    val hiddenAdult: Int = 0,
    val notice: String? = null,
    /** Favorite channel keys (see IptvViewModel.favKey), kept encrypted on this phone. */
    val favorites: Set<String> = emptySet(),
    /** Antenna · Tablo direct: channel list + XMLTV guide from Tablo2Plex (null for other sources). */
    val tablo: com.jaygordonai.audioverse.app.tv.TabloDirect.Guide? = null,
    /** This device's decoders for antenna TV (MPEG-2 video, AC-3 audio); null until checked. */
    val decoders: com.jaygordonai.audioverse.app.tv.TabloDirect.Decoders? = null,
    /** When a source fails, the other antenna source to offer (Home TV ↔ Tablo direct). */
    val failover: Long? = null,
    /** Antenna channel playing through libVLC (MPEG-2 + Dolby decoded in software when needed). */
    val vlc: Boolean = false
)

data class PendingImport(val text: String, val name: String, val playlists: Int, val channels: Int)

/**
 * IPTV: M3U playlists (a link from the provider, or a file on the phone).
 * Links are stored encrypted with a Keystore key (SecretPrefs), shown only by name,
 * never logged, and excluded from backup. Channel lists stay in memory only.
 */
@OptIn(UnstableApi::class)
class IptvViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx: Application get() = getApplication()
    private val store = SecretPrefs(app, "audioverse_iptv", "audioverse_iptv_v1")
    private val _ui = MutableStateFlow(IptvUi())
    val ui: StateFlow<IptvUi> = _ui.asStateFlow()

    private var sources: List<IptvSource> = emptyList()
    private var channels: List<IptvChannel> = emptyList()
    private var loadJob: Job? = null
    private var filterJob: Job? = null
    private var triedHls = false

    /** No auth interceptor and no logging: provider links carry their own login. */
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    val player: ExoPlayer = ExoPlayer.Builder(app)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            /* handleAudioFocus = */ true
        )
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build().apply {
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) = _ui.update { it.copy(isPlaying = isPlaying) }
                override fun onPlaybackStateChanged(state: Int) {
                    _ui.update { it.copy(buffering = state == Player.STATE_BUFFERING, playError = if (state == Player.STATE_READY) null else it.playError) }
                    if (state == Player.STATE_READY) homeRetries = 0
                }
                override fun onPlayerError(error: PlaybackException) = onError(error)
                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                    // Antenna audio is Dolby AC-3; without a decoder the picture plays silently, so say why.
                    val ch = _ui.value.playing ?: return
                    if (!isTablo(ch)) return
                    val audio = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                    if (audio.isNotEmpty() && audio.none { it.isSupported }) _ui.update { it.copy(playError = "Playing without sound: this device has no Dolby AC-3 decoder. Home TV · Emby converts the sound.") }
                }
            })
        }

    private val settings = app.getSharedPreferences("audioverse_iptv_settings", android.content.Context.MODE_PRIVATE)
    // Transmission TV (the app's own curated lineup) comes first among the free lists.
    private val presetSources = listOf(IptvSource(TransmissionTv.ID, TransmissionTv.NAME, "transmission://lineup", isFile = false)) +
        IptvPresets.all.map { IptvSource(it.id, it.name, it.url, isFile = false) }
    private var forceRefresh = false
    private fun freeOn() = settings.getBoolean("free_lists", false)
    private val homeSource = IptvSource(HomeTv.ID, HomeTv.NAME, "embylive://", isFile = false)
    private fun homeOn() = com.jaygordonai.audioverse.app.server.HomeServer.isConfigured(ctx)
    // Always listed, so the way in is visible even before AudioVerse is signed in to the server.
    private val tabloSource = IptvSource(TabloDirect.ID, TabloDirect.NAME, "tablo://", isFile = false)
    private fun allSources() = listOf(homeSource, tabloSource) + sources + if (freeOn()) presetSources else emptyList()
    /** Re-checks the home-server sign-in (e.g. after signing in from Library → Server). */
    fun refreshSources() { publishSources(); if (_ui.value.selectedId == HomeTv.ID && _ui.value.error != null && homeOn()) select(HomeTv.ID) }
    /** No credentials of its own: the home-server login is added as a header by the secure interceptor. */
    private val homeHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addNetworkInterceptor(com.jaygordonai.audioverse.network.SecureHeaderInterceptor({ com.jaygordonai.audioverse.app.PlayerHolder.auth }))
            .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    }
    private var live: com.jaygordonai.audioverse.app.server.HomeServer.LiveStream? = null
    private var tuneJob: Job? = null
    private fun releaseTuner() { val l = live ?: return; live = null; kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { com.jaygordonai.audioverse.app.server.HomeServer.closeLive(l) } }

    fun setFreeLists(on: Boolean) {
        settings.edit().putBoolean("free_lists", on).apply()
        _ui.update { it.copy(freeListsOn = on) }
        publishSources()
        if (on && _ui.value.selectedId == null) select(TransmissionTv.ID)
        if (!on && (_ui.value.selectedId ?: 0) < 0) {
            stop(); channels = emptyList()
            _ui.update { it.copy(selectedId = null, recent = emptyList(), total = 0, groups = emptyList(), visible = emptyList(), group = null, error = null) }
        }
    }

    // ---------------- Favorites ----------------
    // Keys never contain stream links (a provider link can carry a login): Home TV channels by
    // server channel id, everything else by group + name. Stored in the encrypted prefs.
    private var favs: MutableSet<String> = mutableSetOf()

    fun favKey(ch: IptvChannel): String =
        if (ch.url.startsWith(HomeTv.SCHEME)) "h:" + ch.url.removePrefix(HomeTv.SCHEME) else "n:" + ch.group + "|" + ch.name

    fun isFavorite(ch: IptvChannel) = favKey(ch) in _ui.value.favorites

    fun toggleFavorite(ch: IptvChannel) {
        val k = favKey(ch)
        if (!favs.remove(k)) { if (favs.size >= 2000) return; favs.add(k) }
        store.put(K_FAVS, JSONArray(favs.toList()).toString())
        val count = channels.count { favKey(it) in favs }
        _ui.update { u ->
            u.copy(favorites = favs.toSet(), groups = withFavGroup(channels, u.groups.filter { it.first != FAV_GROUP }),
                group = if (u.group == FAV_GROUP && count == 0) null else u.group)
        }
        refilter()
    }

    private fun withFavGroup(list: List<IptvChannel>, groups: List<Pair<String, Int>>): List<Pair<String, Int>> {
        val n = list.count { favKey(it) in favs }
        return if (n > 0) listOf(FAV_GROUP to n) + groups else groups
    }

    init {
        sources = readSources()
        favs = try { JSONArray(store.get(K_FAVS) ?: "[]").let { a -> MutableList(a.length()) { a.getString(it) }.toMutableSet() } } catch (_: Exception) { mutableSetOf() }
        _ui.update { it.copy(showAdult = settings.getBoolean("show_adult", false), freeListsOn = freeOn(), favorites = favs.toSet()) }
        publishSources()
        // Default: your own first playlist, otherwise Transmission TV (once the free lists are on).
        (sources.firstOrNull()?.id ?: TransmissionTv.ID.takeIf { freeOn() })?.let { select(it) }
    }

    fun setShowAdult(on: Boolean) {
        settings.edit().putBoolean("show_adult", on).apply()
        _ui.update { it.copy(showAdult = on) }
        reload()
    }

    // ---------------- Sources ----------------

    private fun readSources(): List<IptvSource> = try {
        val arr = JSONArray(store.get(K_SOURCES) ?: "[]")
        List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            IptvSource(o.getLong("id"), o.getString("name"), o.getString("link"), o.optBoolean("file"), o.optBoolean("inline"))
        }
    } catch (e: Exception) { emptyList() }

    private fun writeSources() {
        val arr = JSONArray()
        sources.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("link", it.link).put("file", it.isFile).put("inline", it.inline)) }
        store.put(K_SOURCES, arr.toString())
    }

    private fun publishSources() = _ui.update { s ->
        s.copy(sources = listOf(SourceInfo(HomeTv.ID, HomeTv.NAME, isFile = false, plainHttp = false, home = true),
                                SourceInfo(TabloDirect.ID, TabloDirect.NAME, isFile = false, plainHttp = false, tablo = true)) + sources.map { SourceInfo(it.id, it.name, it.isFile || it.inline, !it.isFile && !it.inline && M3uParser.isPlainHttp(it.link)) } +
            (if (freeOn()) presetSources else emptyList()).map { SourceInfo(it.id, it.name, isFile = false, plainHttp = false, preset = true) })
    }

    /** Returns an error to show, or null when saved. The link is never echoed back. */
    fun addLink(name: String, link: String): String? {
        val clean = link.trim()
        if (!M3uParser.isWebUrl(clean)) return "Paste the full link, starting with http:// or https://"
        val src = IptvSource(System.currentTimeMillis(), name.trim().take(30).ifEmpty { "My IPTV" }, clean, isFile = false)
        sources = sources + src
        writeSources(); publishSources(); select(src.id)
        return null
    }

    /** Picked .m3u or .txt: a playlist stays linked to the file; a list of links is imported. */
    fun addFile(uri: Uri, displayName: String?) {
        val name = cleanName(displayName ?: "M3U file")
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) { readUpTo(uri) } ?: run { _ui.update { it.copy(notice = "Couldn't read that file") }; return@launch }
            if (IptvImport.looksLikePlaylist(text)) {
                val persisted = try {
                    ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); true
                } catch (_: SecurityException) { false }
                if (persisted) {
                    val src = IptvSource(System.currentTimeMillis(), name, uri.toString(), isFile = true)
                    sources = sources + src
                    writeSources(); publishSources(); select(src.id)
                } else importText(text, name)
            } else importText(text, name)
        }
    }

    /** A file or text handed over by another app (open-with or share). Asks before saving anything. */
    fun offerImport(text: String?, displayName: String?) {
        if (text.isNullOrBlank()) return
        val plan = IptvImport.plan(text)
        if (plan.playlistLinks.isEmpty() && plan.streams.isEmpty() && !plan.isM3u) {
            _ui.update { it.copy(notice = "No IPTV links found in what was shared") }; return
        }
        val channels = if (plan.isM3u) M3uParser.parse(text.lineSequence()).channels.size else plan.streams.size
        _ui.update { it.copy(pendingImport = PendingImport(text, cleanName(displayName ?: "Shared list"), plan.playlistLinks.size, channels)) }
    }

    fun offerImportFrom(uri: Uri, displayName: String?) {
        viewModelScope.launch { offerImport(withContext(Dispatchers.IO) { readUpTo(uri) }, displayName) }
    }

    fun confirmImport(accept: Boolean) {
        val p = _ui.value.pendingImport ?: return
        _ui.update { it.copy(pendingImport = null) }
        if (accept) importText(p.text, p.name)
    }

    fun clearNotice() = _ui.update { it.copy(notice = null) }

    /** Imports pasted or shared text. Returns a short summary (never the links). */
    fun importText(text: String, baseName: String = "Pasted list"): String {
        val name = cleanName(baseName)
        val plan = IptvImport.plan(text)
        var added = 0
        var lastId: Long? = null
        var id = System.currentTimeMillis()
        fun inline(n: String, content: String) {
            val src = IptvSource(id++, n, "", isFile = false, inline = true)
            store.put(inlineKey(src.id), content.take(MAX_INLINE))
            sources = sources + src; lastId = src.id; added++
        }
        if (plan.isM3u) inline(name, text)
        plan.playlistLinks.forEachIndexed { i, (label, url) ->
            val src = IptvSource(id++, label.ifEmpty { if (plan.playlistLinks.size == 1) name else "$name ${i + 1}" }.take(30), url, isFile = false)
            sources = sources + src; lastId = src.id; added++
        }
        if (plan.streams.isNotEmpty()) {
            val m3u = buildString {
                append("#EXTM3U\n")
                plan.streams.forEachIndexed { i, (label, url) -> append("#EXTINF:-1,").append(label.ifEmpty { "Channel ${i + 1}" }).append('\n').append(url).append('\n') }
            }
            inline(if (plan.playlistLinks.isEmpty()) name else "$name (channels)", m3u)
        }
        val msg = when {
            added == 0 -> "No IPTV links found"
            plan.isM3u -> "Added playlist \"$name\""
            else -> listOfNotNull(
                plan.playlistLinks.size.takeIf { it > 0 }?.let { "$it playlist link" + if (it > 1) "s" else "" },
                plan.streams.size.takeIf { it > 0 }?.let { "$it channel" + if (it > 1) "s" else "" }
            ).joinToString(" and ", prefix = "Added ")
        }
        if (added > 0) { writeSources(); publishSources(); lastId?.let { select(it) } }
        _ui.update { it.copy(notice = msg) }
        return msg
    }

    private fun cleanName(n: String) = n.substringAfterLast('/').removeSuffix(".m3u").removeSuffix(".m3u8").removeSuffix(".txt").trim().take(30).ifEmpty { "My IPTV" }

    private fun readUpTo(uri: Uri): String? = try {
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            val buf = ByteArray(MAX_INLINE); var n = 0
            while (n < buf.size) { val r = input.read(buf, n, buf.size - n); if (r < 0) break; n += r }
            String(buf, 0, n, Charsets.UTF_8)
        }
    } catch (e: Exception) { null }

    private fun inlineKey(id: Long) = "inline_$id"


    fun rename(id: Long, name: String) {
        val n = name.trim().take(30).ifEmpty { return }
        sources = sources.map { if (it.id == id) it.copy(name = n) else it }
        writeSources(); publishSources()
    }

    fun remove(id: Long) {
        if (id < 0) return // built-in free lists
        sources.firstOrNull { it.id == id }?.takeIf { it.isFile }?.let {
            try { ctx.contentResolver.releasePersistableUriPermission(Uri.parse(it.link), Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
        }
        store.put(inlineKey(id), null)
        sources = sources.filterNot { it.id == id }
        if (sources.isEmpty()) store.clearAll() else writeSources()
        publishSources()
        if (_ui.value.selectedId == id) {
            stop(); channels = emptyList()
            _ui.update { it.copy(selectedId = null, recent = emptyList(), total = 0, groups = emptyList(), visible = emptyList(), group = null, error = null) }
            sources.firstOrNull()?.let { select(it.id) }
        }
    }

    // ---------------- Loading ----------------

    fun select(id: Long) {
        val src = allSources().firstOrNull { it.id == id } ?: return
        loadJob?.cancel()
        _ui.update { it.copy(selectedId = id, loading = true, error = null, failover = null, group = null, query = "", tablo = if (id == TabloDirect.ID) it.tablo else null, recent = if (id == it.selectedId) it.recent else emptyList()) }
        loadJob = viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    when {
                        src.inline -> M3uParser.parse((store.get(inlineKey(src.id)) ?: "").lineSequence())
                        src.isFile -> readFile(src)
                        src.id == TransmissionTv.ID -> loadTransmission(force = forceRefresh.also { forceRefresh = false })
                        src.id == HomeTv.ID -> loadHomeTv()
                        src.id == TabloDirect.ID -> loadTablo()
                        else -> fetch(src)
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _ui.update { it.copy(loading = false, error = if (src.id == HomeTv.ID) homeError(e) else if (src.id == TabloDirect.ID) (e.message ?: "Couldn't reach Tablo2Plex") else describe(e),
                    failover = when (src.id) { HomeTv.ID -> TabloDirect.ID; TabloDirect.ID -> HomeTv.ID.takeIf { homeOn() }; else -> null }) }
                return@launch
            }
            val showAdult = _ui.value.showAdult
            val kept = if (showAdult) result.channels else result.channels.filterNot { IptvPresets.isAdultGroup(it.group) }
            channels = kept
            _ui.update {
                it.copy(
                    hiddenAdult = result.channels.size - kept.size,
                    loading = false, total = kept.size, truncated = result.truncated, skipped = result.skipped,
                    groups = withFavGroup(kept, M3uParser.groups(kept)),
                    error = if (kept.isEmpty()) "No channels found in this playlist" else null
                )
            }
            refilter()
        }
    }

    fun reload() { publishSources(); _ui.value.selectedId?.let { forceRefresh = true; select(it) } }

    // ---------------- Antenna · Tablo direct ----------------

    fun tabloHost(): String? = TabloDirect.host(ctx)
    /** All saved addresses, one per line (for the Address dialog). */
    fun tabloHosts(): String = TabloDirect.hosts(ctx).joinToString("\n")
    fun tabloWorking(): String? = TabloDirect.lastWorking(ctx)
    /** Suggested address: the Mac's home-server address, on Tablo2Plex's port. */
    fun tabloSuggestion(): String? = com.jaygordonai.audioverse.app.server.HomeServer.homeHost(ctx)?.let { "$it:${TabloDirect.PORT}" }
    /**
     * Saves one or more addresses (one per line or comma-separated), tried in order.
     * Returns an error, or null when saved. Only home / Tailscale addresses are accepted (8181 has no password).
     */
    fun setTabloHost(raw: String): String? {
        val list = raw.split('\n', ',').map { it.trim().removePrefix("http://").removePrefix("https://").substringBefore('/') }.filter { it.isNotEmpty() }.distinct()
        if (list.isEmpty()) return "Enter the Mac Mini's address, like 192.168.1.20:8181"
        if (list.size > 6) return "Up to 6 addresses"
        list.firstOrNull { !TabloDirect.isPrivate(it) }?.let { return "$it isn't a home (192.168…) or Tailscale (100.…) address. Tablo2Plex has no password, so it must not be used over the internet." }
        TabloDirect.setHosts(ctx, list); select(TabloDirect.ID); return null
    }

    private fun loadTablo(): M3uResult {
        val g = TabloDirect.load(ctx)
        if (_ui.value.decoders == null) _ui.update { it.copy(decoders = runCatching { TabloDirect.decoders() }.getOrNull()) }
        _ui.update { it.copy(tablo = g, notice = if (g.fromCache) "Offline: showing the saved channel list and guide" else it.notice) }
        return M3uResult(g.channels.mapIndexed { i, c -> IptvChannel(i, c.label, c.url, c.category, tvgId = c.number) }, truncated = false, skipped = 0)
    }

    fun playTablo(c: TabloDirect.Channel) { channels.firstOrNull { it.tvgId == c.number && it.url == c.url }?.let(::play) }

    /** The home server's Live TV channels as a playlist (links resolved only when tuned). */
    private suspend fun loadHomeTv(): M3uResult {
        if (!homeOn()) throw IOException("Home server: AudioVerse isn't signed in yet. Go to Library → Server, enter your Mac Mini's address (http://192.168.x.x:8096), sign in as AudioVerse and switch on Trusted home Wi-Fi. Then come back and tap Reload.")
        val list = com.jaygordonai.audioverse.app.server.HomeServer.liveChannels(ctx)
            ?: throw IOException("Home server not reachable. At home: is the Mac Mini on? Away: VPN or Cloudflare on?")
        return M3uResult(list.mapIndexed { i, ch -> IptvChannel(i, listOf(ch.number, ch.name).filter { it.isNotBlank() }.joinToString("  "), HomeTv.SCHEME + ch.id, HomeTv.GROUP) }, truncated = false, skipped = 0)
    }

    /**
     * Builds Transmission TV from its public sources in parallel, then caches the result for 12 h
     * in app cache (public channel links only; no logins involved). Reload rebuilds it.
     */
    private suspend fun loadTransmission(force: Boolean): M3uResult {
        val cache = java.io.File(ctx.cacheDir, "transmission_tv_v2.m3u") // v2: adds ★ My Favorites
        if (!force && cache.exists() && System.currentTimeMillis() - cache.lastModified() < 12 * 3_600_000L) {
            return M3uParser.parse(cache.readText().lineSequence())
        }
        val bySource = kotlinx.coroutines.coroutineScope {
            TransmissionTv.allSources.map { url ->
                async(Dispatchers.IO) { url to (fetchPublic(url)?.let { M3uParser.parse(it.lineSequence()).channels } ?: emptyList()) }
            }.map { it.await() }.toMap()
        }
        val favorites = try { ctx.assets.open("tv_favorites.txt").bufferedReader().use { TransmissionTv.parseFavorites(it.readText()) } } catch (_: Exception) { emptyList() }
        val lineup = TransmissionTv.curate(bySource, favorites)
        if (lineup.isEmpty()) throw IOException("empty lineup")
        val text = buildString {
            append("#EXTM3U\n")
            lineup.forEach { c ->
                append("#EXTINF:-1 group-title=\"").append(c.group.replace("\"", "'")).append("\",").append(c.name).append('\n')
                c.userAgent?.let { append("#EXTVLCOPT:http-user-agent=").append(it).append('\n') }
                c.referrer?.let { append("#EXTVLCOPT:http-referrer=").append(it).append('\n') }
                append(c.url).append('\n')
            }
        }
        try { cache.writeText(text) } catch (_: Exception) { }
        return M3uResult(lineup, truncated = false, skipped = 0)
    }

    /** A public playlist (no credentials ever attached); null if it fails. Capped at 16 MB. */
    private fun fetchPublic(url: String): String? = try {
        http.newCall(Request.Builder().url(url).header("User-Agent", UA).build()).execute().use { r ->
            if (!r.isSuccessful) null else r.body?.let { b -> if (b.contentLength() > 16L * 1024 * 1024) null else b.string() }
        }
    } catch (e: Exception) { null }

    private fun readFile(src: IptvSource): M3uResult =
        ctx.contentResolver.openInputStream(Uri.parse(src.link))?.bufferedReader()?.use { M3uParser.parse(it.lineSequence()) }
            ?: throw IOException("unreadable")

    private fun fetch(src: IptvSource, userAgent: String = UA, retry: Boolean = true): M3uResult {
        val req = Request.Builder().url(src.link).header("User-Agent", userAgent).build()
        http.newCall(req).execute().use { resp ->
            // Some providers only answer media-player user agents.
            if ((resp.code == 403 || resp.code == 401) && retry) return fetch(src, UA_FALLBACK, retry = false)
            if (!resp.isSuccessful) throw HttpError(resp.code)
            val body = resp.body ?: throw IOException("empty")
            val limited = body.source().let { source ->
                generateSequence {
                    if (source.exhausted()) null else source.readUtf8Line()
                }
            }
            var bytes = 0L
            val capped = limited.takeWhile { line -> bytes += line.length + 1; bytes <= MAX_BYTES }
            return M3uParser.parse(capped)
        }
    }

    private class HttpError(val code: Int) : IOException("HTTP $code")

    /** User-facing error text: never includes the link, host or login. */
    private fun homeError(e: Exception): String = when {
        e.message?.startsWith("Home server") == true -> e.message!!
        e.javaClass.simpleName == "HttpFail" -> "The home server refused Live TV. Is Live TV set up in Emby, and does the AudioVerse user have Live TV access?"
        else -> "Couldn't load Live TV from the home server."
    }

    private fun describe(e: Exception): String = when (e) {
        is HttpError -> when (e.code) {
            401, 403 -> "The provider refused the login (HTTP ${e.code}). Check the link or your subscription."
            404 -> "Playlist not found (HTTP 404). The link may have changed."
            else -> "The provider answered HTTP ${e.code}. Try again later."
        }
        is UnknownHostException -> "Can't reach the provider. Check your connection or the link."
        is SocketTimeoutException -> "The provider took too long to answer. Try Reload."
        is SecurityException -> "AudioVerse lost access to that file. Remove it and pick it again."
        else -> "Couldn't load the playlist."
    }

    // ---------------- Browse ----------------

    fun setGroup(g: String?) { _ui.update { it.copy(group = g) }; refilter() }
    fun setQuery(q: String) { _ui.update { it.copy(query = q.take(60)) }; refilter() }

    private fun refilter() {
        filterJob?.cancel()
        val g = _ui.value.group
        val q = _ui.value.query.trim().lowercase()
        val all = channels
        val favSet = favs.toSet()
        filterJob = viewModelScope.launch {
            val list = withContext(Dispatchers.Default) {
                all.filter { (g == null || (if (g == FAV_GROUP) favKey(it) in favSet else it.group == g)) && (q.isEmpty() || it.name.lowercase().contains(q)) }
            }
            _ui.update { it.copy(visible = list) }
        }
    }

    // ---------------- Playback ----------------

    /** libVLC for antenna (OTA) channels from Tablo direct. */
    val vlc = TabloVlc(app)
    private var watchdog: Job? = null

    private fun stopVlc() { watchdog?.cancel(); if (_ui.value.vlc || vlc.isActive) { vlc.stop(); _ui.update { it.copy(vlc = false) } } }

    fun play(ch: IptvChannel) {
        triedHls = false
        stopVlc()
        _ui.update { u -> u.copy(playing = ch, playError = null, recent = (listOf(ch) + u.recent.filter { it.index != ch.index }).take(8)) }
        tuneJob?.cancel(); releaseTuner()
        if (ch.url.startsWith(HomeTv.SCHEME)) { homeRetries = 0; tuneHome(ch); return }
        if (isTablo(ch)) { startTablo(ch); return }
        start(ch, forceHls = ch.url.contains(".m3u8", ignoreCase = true))
    }

    private fun isTablo(ch: IptvChannel) = _ui.value.selectedId == TabloDirect.ID && ch.url.contains(":${TabloDirect.PORT}/channel/")

    /** Tablo2Plex sends a raw MPEG-TS stream (antenna: MPEG-2 + AC-3; streaming channels: H.264 + AAC). */
    private fun startTablo(ch: IptvChannel) {
        player.stop()   // the previous channel's stream (and its tuner) is released before the next is opened
        val ota = _ui.value.tablo?.channels?.firstOrNull { it.url == ch.url }?.ota == true
        if (ota) {
            // Antenna: libVLC (Android's decoders often lack MPEG-2 or Dolby AC-3).
            _ui.update { it.copy(vlc = true, buffering = true, playError = null) }
            vlc.play(ch.url) { state, _ ->
                viewModelScope.launch {
                    if (_ui.value.playing?.index != ch.index) return@launch
                    when (state) {
                        "buffering" -> _ui.update { it.copy(buffering = true) }
                        "playing" -> { watchdog?.cancel(); _ui.update { it.copy(buffering = false, playError = null) } }
                        "error", "ended" -> { watchdog?.cancel(); _ui.update { it.copy(buffering = false, playError = "Lost the antenna stream (the Tablo may be busy, or the Mac unreachable).", failover = HomeTv.ID.takeIf { homeOn() }) } }
                    }
                }
            }
            watchdog = viewModelScope.launch {
                kotlinx.coroutines.delay(15_000)
                if (_ui.value.playing?.index == ch.index && _ui.value.buffering)
                    _ui.update { it.copy(playError = "Still tuning after 15 seconds. All 4 tuners may be busy; try again, or watch through Home TV · Emby.", failover = HomeTv.ID.takeIf { homeOn() }) }
            }
            return
        }
        val item = MediaItem.Builder().setUri(ch.url).setMimeType(MimeTypes.VIDEO_MP2T)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(ch.name).setArtist(ch.group).build()).build()
        player.setMediaSource(DefaultMediaSourceFactory(OkHttpDataSource.Factory(http).setUserAgent(UA))
            .setLoadErrorHandlingPolicy(androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(4))
            .createMediaSource(item))
        player.prepare(); player.play()
    }

    private var homeRetries = 0
    /** Opens a Home TV channel on the server (tuner + live conversion) and plays it. */
    private fun tuneHome(ch: IptvChannel, delayMs: Long = 0) {
            tuneJob?.cancel(); releaseTuner()
            player.stop()
            tuneJob = viewModelScope.launch {
                if (delayMs > 0) kotlinx.coroutines.delay(delayMs)
                val s = try { com.jaygordonai.audioverse.app.server.HomeServer.openLive(ctx, ch.url.removePrefix(HomeTv.SCHEME)) } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e; null }
                if (s == null) { _ui.update { it.copy(playError = "The server couldn't tune this channel (all tuners busy, or Live TV unavailable)") }; return@launch }
                if (_ui.value.playing?.index != ch.index) { kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { com.jaygordonai.audioverse.app.server.HomeServer.closeLive(s) }; return@launch }
                live = s
                val item = MediaItem.Builder().setUri(s.url).setMimeType(MimeTypes.APPLICATION_M3U8)
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(ch.name).setArtist(ch.group).build()).build()
                // Live conversion on the Mac can lag a moment: retry segment loads instead of failing on the first hiccup.
                player.setMediaSource(DefaultMediaSourceFactory(OkHttpDataSource.Factory(homeHttp).setUserAgent(UA))
                    .setLoadErrorHandlingPolicy(androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(10))
                    .createMediaSource(item))
                player.prepare(); player.play()
            }
    }

    private fun start(ch: IptvChannel, forceHls: Boolean) {
        val headers = buildMap { ch.referrer?.let { put("Referer", it) } }
        val dataSource = OkHttpDataSource.Factory(http)
            .setUserAgent(ch.userAgent ?: UA_FALLBACK)
            .setDefaultRequestProperties(headers)
        val item = MediaItem.Builder()
            .setUri(ch.url)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(ch.name).setArtist(ch.group).build())
            .apply { if (forceHls) setMimeType(MimeTypes.APPLICATION_M3U8) }
            .build()
        player.setMediaSource(DefaultMediaSourceFactory(dataSource).createMediaSource(item))
        player.prepare()
        player.play()
    }

    private fun onError(error: PlaybackException) {
        val ch = _ui.value.playing
        // Many provider links have no extension; if it isn't a plain TS/MP4 stream, try it as HLS once.
        val parse = error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
        if (ch != null && parse && !triedHls && !ch.url.startsWith(HomeTv.SCHEME)) { triedHls = true; start(ch, forceHls = true); return }
        if (ch != null && ch.url.startsWith(HomeTv.SCHEME)) {
            // Fell behind the live edge: jump back to live instead of stopping.
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) { player.seekToDefaultPosition(); player.prepare(); return }
            // A dropped live stream (network hiccup, server restarted the conversion): re-tune quietly, up to 3 times.
            if (homeRetries < 3) {
                homeRetries++
                _ui.update { it.copy(playError = "Reconnecting… ($homeRetries/3)") }
                tuneHome(ch, delayMs = 1200L * homeRetries); return
            }
        }
        if (ch != null && isTablo(ch)) {
            val decode = error.errorCode in listOf(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED, PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED)
            val msg = when {
                decode -> "This device can't decode antenna video (MPEG-2 / Dolby). Watch it through Home TV · Emby, which converts it."
                error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "Tablo2Plex refused this channel (all 4 tuners may be busy)."
                else -> "Lost the Tablo stream. Check the Mac Mini, or try Home TV · Emby."
            }
            _ui.update { it.copy(playError = msg, failover = HomeTv.ID.takeIf { homeOn() }) }
            return
        }
        val code = error.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')
        _ui.update { it.copy(playError = "Can't play this channel ($code)") }
    }

    fun step(dir: Int) {
        val list = _ui.value.visible
        val cur = _ui.value.playing ?: return
        if (list.isEmpty()) return
        val i = list.indexOfFirst { it.index == cur.index }
        play(list[((if (i < 0) 0 else i + dir) % list.size + list.size) % list.size])
    }

    fun stop() { stopVlc(); tuneJob?.cancel(); player.stop(); player.clearMediaItems(); releaseTuner(); _ui.update { it.copy(playing = null, playError = null) } }
    fun onBackgrounded() { player.pause(); if (_ui.value.vlc) vlc.pause() }

    override fun onCleared() {
        vlc.release()
        releaseTuner()
        player.release()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private companion object {
        const val K_SOURCES = "sources"
        const val K_FAVS = "favorites_v1"
        const val FAV_GROUP = "★ Favorites"
        const val UA = "AudioVerse/0.5 (Android)"
        const val UA_FALLBACK = "VLC/3.0.20 LibVLC/3.0.20"
        const val MAX_BYTES = 64L * 1024 * 1024
        /** Pasted / shared lists are kept encrypted in prefs, so they're capped at 1 MB. */
        const val MAX_INLINE = 1024 * 1024
    }
}
