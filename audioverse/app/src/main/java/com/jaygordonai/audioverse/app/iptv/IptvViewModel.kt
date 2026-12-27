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
import kotlinx.coroutines.sync.withLock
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
import com.jaygordonai.audioverse.app.tv.ChannelNumbers
import com.jaygordonai.audioverse.app.tv.GuideData
import com.jaygordonai.audioverse.app.tv.GuideRow
import com.jaygordonai.audioverse.app.tv.GuideSection
import com.jaygordonai.audioverse.app.tv.GuideUi
import com.jaygordonai.audioverse.app.tv.TuneHistory
import com.jaygordonai.audioverse.app.tv.TunedRef
import com.jaygordonai.audioverse.app.tv.TunerGate
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/** A saved playlist. [link] is the M3U URL (with the login in it) or a content:// file. */
private data class IptvSource(val id: Long, val name: String, val link: String, val isFile: Boolean, val inline: Boolean = false,
                              /** "m3u" (link, file or pasted), "xtream" (link = encrypted login JSON) or "addon" (link = manifest URL). */
                              val kind: String = KIND_M3U,
                              /** Optional XMLTV guide link for an M3U list or add-on (Xtream finds its own). */
                              val guide: String? = null) {
    override fun toString(): String = "IptvSource($id, $name)" // never the link
}

/** What the screen may know about a source: never the link itself. */
data class SourceInfo(val id: Long, val name: String, val isFile: Boolean, val plainHttp: Boolean, val preset: Boolean = false, val home: Boolean = false, val tablo: Boolean = false,
                      val kind: String = KIND_M3U, val hasGuide: Boolean = false) {
    val xtream get() = kind == KIND_XTREAM
    val addon get() = kind == KIND_ADDON
}

const val KIND_M3U = "m3u"
const val KIND_XTREAM = "xtream"
const val KIND_ADDON = "addon"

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
    /** The source [playing] came from; it can differ from the list on screen. */
    val playingSource: Long? = null,
    /** Where the Last button goes (a channel that really played), or null. */
    val lastName: String? = null,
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
    val vlc: Boolean = false,
    /** Check channels results, by channel index in the loaded list. */
    val health: Map<Int, Health> = emptyMap(),
    val checking: Boolean = false,
    /** Guide (XMLTV) for IPTV sources, keyed by lower-case tvg-id. */
    val epg: Map<String, List<Epg.Prog>> = emptyMap(),
    val epgStatus: String? = null,
    /** Xtream account line: status, expiry, connections. */
    val account: String? = null,
    /** "Feed 2 of 3" while a channel with several feeds plays. */
    val feed: String? = null
) {
    /** True for the row of the channel that's on. */
    fun isOn(ch: IptvChannel) = playingSource == selectedId && playing?.index == ch.index
}

data class PendingImport(val text: String, val name: String, val playlists: Int, val channels: Int, val addons: Int = 0)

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
                    if (state == Player.STATE_READY) {
                        homeRetries = 0
                        onTuned()
                        if (cands.isNotEmpty()) { candWatch?.cancel(); _ui.value.playing?.let { ch -> mark(ch, Health.OK) } }
                    }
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
    /** Home-server tuners. Its scope is never cancelled, so a tuner that opens late is still closed. */
    private val gate = TunerGate<com.jaygordonai.audioverse.app.server.HomeServer.LiveStream>(
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main.immediate)) { com.jaygordonai.audioverse.app.server.HomeServer.closeLive(it) }
    /** This tune's number; anything that comes back for an older one is ignored. */
    private var ticket = 0L
    private var tunedTicket = -1L
    /** Waits before opening (channel surfing) or before a reconnect. */
    private var settleJob: Job? = null
    private var playSrc: Long? = null
    /** The list CH± moves through when the playing channel isn't in the list on screen. */
    private var playList: List<IptvChannel> = emptyList()
    private var netRetries = 0
    private var readySince = 0L
    private var tabloGuide: TabloDirect.Guide? = null
    private var history = TuneHistory()

    fun setFreeLists(on: Boolean) {
        settings.edit().putBoolean("free_lists", on).apply(); guideAt = 0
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
        refilter(); if (_guide.value.sections.isNotEmpty()) refreshRows()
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
        history = readHistory(); _ui.update { it.copy(lastName = history.last(null)?.name) }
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
            IptvSource(o.getLong("id"), o.getString("name"), o.getString("link"), o.optBoolean("file"), o.optBoolean("inline"),
                o.optString("kind").ifEmpty { KIND_M3U }, o.optString("guide").takeIf { it.isNotBlank() })
        }
    } catch (e: Exception) { emptyList() }

    private fun writeSources() {
        guideAt = 0
        val arr = JSONArray()
        sources.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name).put("link", it.link).put("file", it.isFile).put("inline", it.inline)
            .put("kind", it.kind).apply { it.guide?.let { g -> put("guide", g) } }) }
        store.put(K_SOURCES, arr.toString())
    }

    private fun publishSources() = _ui.update { s ->
        s.copy(sources = listOf(SourceInfo(HomeTv.ID, HomeTv.NAME, isFile = false, plainHttp = false, home = true),
                                SourceInfo(TabloDirect.ID, TabloDirect.NAME, isFile = false, plainHttp = false, tablo = true)) + sources.map { src ->
                val plain = when (src.kind) {
                    KIND_XTREAM -> Xtream.fromJson(src.link)?.plainHttp == true
                    KIND_ADDON -> false
                    else -> !src.isFile && !src.inline && M3uParser.isPlainHttp(src.link)
                }
                SourceInfo(src.id, src.name, src.isFile || src.inline, plain, kind = src.kind, hasGuide = src.guide != null || src.kind == KIND_XTREAM)
            } +
            (if (freeOn()) presetSources else emptyList()).map { SourceInfo(it.id, it.name, isFile = false, plainHttp = false, preset = true) })
    }

    /** Returns an error to show, or null when saved. The link is never echoed back. */
    fun addLink(name: String, link: String): String? {
        val clean = link.trim()
        if (Addons.looksLikeAddon(clean)) return "That's an add-on link (it ends in manifest.json). Choose Add-on above and paste it there."
        if (!M3uParser.isWebUrl(clean)) return "Paste the full link, starting with http:// or https://"
        // A provider's get.php link is an Xtream login in disguise: save it as one, so categories and the guide come with it.
        Xtream.fromGetPhp(clean)?.let { login ->
            val src = IptvSource(System.currentTimeMillis(), name.trim().take(30).ifEmpty { "My IPTV" }, login.toJson(), isFile = false, kind = KIND_XTREAM)
            sources = sources + src
            writeSources(); publishSources(); select(src.id)
            _ui.update { it.copy(notice = "Recognised an Xtream Codes login: saved as one") }
            return null
        }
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
        val addons = Addons.parseImport(text).size
        val plan = IptvImport.plan(if (addons > 0) text.lineSequence().filterNot { it.contains("manifest.json", true) }.joinToString("\n").takeUnless { text.trim().startsWith("{") } ?: "" else text)
        if (plan.playlistLinks.isEmpty() && plan.streams.isEmpty() && !plan.isM3u && addons == 0) {
            _ui.update { it.copy(notice = "No IPTV links found in what was shared") }; return
        }
        val channels = if (plan.isM3u) M3uParser.parse(text.lineSequence()).channels.size else plan.streams.size
        _ui.update { it.copy(pendingImport = PendingImport(text, cleanName(displayName ?: "Shared list"), plan.playlistLinks.size, channels, addons)) }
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
        // Add-on links (or an AudioVerse add-on export) become add-on sources; the rest is read as before.
        val addonList = Addons.parseImport(text)
        val rest = when {
            addonList.isEmpty() -> text
            text.trim().startsWith("{") -> ""
            else -> text.lineSequence().filterNot { it.contains("manifest.json", ignoreCase = true) }.joinToString("\n")
        }
        val addonsAdded = addAddonsQuietly(addonList, name)
        val plan = IptvImport.plan(rest)
        var added = addonsAdded
        var lastId: Long? = null
        var id = maxOf(System.currentTimeMillis(), (sources.maxOfOrNull { it.id } ?: 0L) + 1)
        fun inline(n: String, content: String) {
            val src = IptvSource(id++, n, "", isFile = false, inline = true)
            store.put(inlineKey(src.id), content.take(MAX_INLINE))
            sources = sources + src; lastId = src.id; added++
        }
        if (plan.isM3u) inline(name, rest)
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
        if (addonsAdded > 0 && lastId == null) lastId = sources.last().id
        val msg = when {
            added == 0 -> if (addonList.isNotEmpty()) "Those add-ons are already added" else "No IPTV links found"
            plan.isM3u && addonsAdded == 0 -> "Added playlist \"$name\""
            else -> listOfNotNull(
                addonsAdded.takeIf { it > 0 }?.let { "$it add-on" + if (it > 1) "s" else "" },
                "playlist \"$name\"".takeIf { plan.isM3u },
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
        epgCache.remove(id)
        sources = sources.filterNot { it.id == id }
        if (sources.isEmpty()) store.clearAll() else writeSources()
        publishSources()
        if (_ui.value.selectedId == id) {
            stop(); channels = emptyList()
            _ui.update { it.copy(selectedId = null, recent = emptyList(), total = 0, groups = emptyList(), visible = emptyList(), group = null, error = null) }
            sources.firstOrNull()?.let { select(it.id) }
        }
    }

    // ---------------- Xtream Codes ----------------

    /** Checks a login without saving it. Returns (error, account summary). */
    suspend fun testXtream(server: String, user: String, pass: String): Pair<String?, String?> {
        val login = xtreamLogin(server, user, pass) ?: return "Enter the server address (like http://provider.example:8080), username and password." to null
        return try {
            val a = withContext(Dispatchers.IO) { Xtream.parseAccount(getText(Xtream.apiUrl(login), 2L * 1024 * 1024, http)) }
            (if (a.expired) "This subscription has expired." else null) to a.summary()
        } catch (e: Exception) { xtreamError(e) to null }
    }

    /** Tests the login, then saves it encrypted. Returns an error, or null when saved. */
    suspend fun addXtream(name: String, server: String, user: String, pass: String): String? {
        val login = xtreamLogin(server, user, pass) ?: return "Enter the server address, username and password."
        val (err, _) = testXtream(server, user, pass)
        if (err != null) return err
        val src = IptvSource(System.currentTimeMillis(), name.trim().take(30).ifEmpty { login.server.substringAfter("://").substringBefore(':').take(30) }, login.toJson(), isFile = false, kind = KIND_XTREAM)
        sources = sources + src
        writeSources(); publishSources(); select(src.id)
        return null
    }

    private fun xtreamLogin(server: String, user: String, pass: String): Xtream.Login? {
        val sv = Xtream.normalizeServer(server) ?: return null
        if (user.isBlank() || pass.isEmpty()) return null
        return Xtream.Login(sv, user.trim(), pass)
    }

    private fun xtreamError(e: Exception): String = when (e) {
        is Xtream.XtreamError -> e.message!!
        is HttpError -> if (e.code == 401 || e.code == 403) "The provider refused the login (HTTP ${e.code})." else "The provider answered HTTP ${e.code}."
        is UnknownHostException -> "Can't find that server. Check the address."
        is SocketTimeoutException -> "The provider took too long to answer."
        is javax.net.ssl.SSLException -> "Secure connection failed. If the provider gave an http:// address, use that."
        else -> "Couldn't reach the provider."
    }

    private suspend fun loadXtream(src: IptvSource): M3uResult {
        val login = Xtream.fromJson(src.link) ?: throw IOException("This saved login is unreadable. Remove it and add it again.")
        val account = try { Xtream.parseAccount(getText(Xtream.apiUrl(login), 2L * 1024 * 1024, http)) } catch (e: Exception) { throw IOException(xtreamError(e)) }
        _ui.update { if (it.selectedId == src.id) it.copy(account = account.summary()) else it }
        if (account.expired) throw IOException("This subscription has expired (${account.summary()}).")
        val result = kotlinx.coroutines.coroutineScope {
            val cats = async { runCatching { Xtream.parseCategories(getText(Xtream.apiUrl(login, "get_live_categories"), 8L * 1024 * 1024, http)) }.getOrDefault(emptyMap()) }
            val live = async { getText(Xtream.apiUrl(login, "get_live_streams"), MAX_BYTES, http) }
            Xtream.parseLive(live.await(), login, cats.await(), account)
        }
        return result
    }

    // ---------------- Custom add-ons ----------------

    /** Add-on fetches: https only, redirects may not drop to http, 8 MB per answer. */
    private val addonHttp: OkHttpClient by lazy { http.newBuilder().followSslRedirects(false).connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build() }
    /** Feeds included in the catalog, by channel index (current add-on list only). */
    private var addonInline: Map<Int, StreamDiagnosis> = emptyMap()
    private var addonBase: String? = null
    private var addonHasStreams = true

    /** Checks the manifest, then saves the add-on. Returns an error, or null when saved. */
    suspend fun addAddon(name: String, input: String): String? {
        val url = Addons.normalize(input) ?: return if (input.trim().startsWith("http://", true)) "Add-on links must be https:// (or stremio://): an add-on decides what your phone opens, so the link has to be secure."
            else "Paste the add-on's link ending in /manifest.json (https:// or stremio://)."
        if (sources.any { it.kind == KIND_ADDON && it.link == url }) return "That add-on is already added."
        val m = try { withContext(Dispatchers.IO) { Addons.parseManifest(getText(url, 1024 * 1024, addonHttp), url) } }
            catch (e: Addons.AddonError) { return e.message } catch (e: Exception) { return addonError(e) }
        if (m.configurationRequired) return "This add-on has to be set up on its own website first. Paste the configured manifest link it gives you."
        if (m.catalogs.isEmpty()) return "\"${m.name}\" has no TV channel catalogs (it may be for movies or series), so there's nothing to show in TV."
        val src = IptvSource(System.currentTimeMillis(), name.trim().take(30).ifEmpty { m.name }, url, isFile = false, kind = KIND_ADDON)
        sources = sources + src
        writeSources(); publishSources(); select(src.id)
        return null
    }

    private fun addonError(e: Exception): String = when (e) {
        is Addons.AddonError -> e.message!!
        is HttpError -> if (e.code == 404) "The add-on wasn't found (HTTP 404). The link may have changed." else "The add-on answered HTTP ${e.code}."
        is UnknownHostException -> "Can't reach the add-on. Check your connection or the link."
        is SocketTimeoutException -> "The add-on took too long to answer."
        else -> "Couldn't load the add-on."
    }

    private fun loadAddon(src: IptvSource): M3uResult {
        val m = try { Addons.parseManifest(getText(src.link, 1024 * 1024, addonHttp), src.link) } catch (e: Exception) { throw IOException(addonError(e)) }
        val loaded = try { Addons.load(m) { u -> getText(u, 8L * 1024 * 1024, addonHttp) } } catch (e: Exception) { throw IOException(addonError(e)) }
        addonInline = loaded.inline; addonBase = m.base; addonHasStreams = m.streams
        if (loaded.failedPages > 0) _ui.update { it.copy(notice = "${loaded.failedPages} catalog page(s) didn't load; Reload to retry") }
        return M3uResult(loaded.channels, loaded.truncated, 0)
    }

    /** The feeds for an add-on channel: the catalog's own, else the add-on's stream answer. */
    private fun addonStreams(ch: IptvChannel): StreamDiagnosis {
        val inline = addonInline[ch.index]
        if (inline != null && inline.playable) return inline
        val base = addonBase ?: return inline ?: StreamDiagnosis(emptyList())
        if (!addonHasStreams) return inline ?: StreamDiagnosis(emptyList())
        val (type, id) = Addons.ref(ch.url) ?: return StreamDiagnosis(emptyList())
        return try { Addons.parseStreams(getText(Addons.streamUrl(base, type, id), 2L * 1024 * 1024, addonHttp)) }
        catch (e: Exception) { throw IOException(addonError(e)) }
    }

    /** The add-on links (never M3U or Xtream logins), for sharing to another device. */
    fun exportAddons(): String? = sources.filter { it.kind == KIND_ADDON }.takeIf { it.isNotEmpty() }?.let { list -> Addons.export(list.map { it.name to it.link }) }

    private fun addAddonsQuietly(list: List<Pair<String, String>>, baseName: String): Int {
        var id = System.currentTimeMillis(); var added = 0
        list.forEach { (n, url) ->
            if (sources.any { it.kind == KIND_ADDON && it.link == url }) return@forEach
            sources = sources + IptvSource(id++, n.ifBlank { url.substringAfter("://").substringBefore('/').take(30).ifEmpty { baseName } }, url, isFile = false, kind = KIND_ADDON)
            added++
        }
        return added
    }

    // ---------------- Guide (XMLTV) ----------------

    /** Sets or clears an XMLTV guide link for an M3U list or add-on. Returns an error or null. */
    fun setGuide(id: Long, link: String): String? {
        val l = link.trim()
        if (l.isNotEmpty() && !M3uParser.isWebUrl(l)) return "Paste the full guide link, starting with https:// (or http://)."
        sources = sources.map { if (it.id == id) it.copy(guide = l.ifEmpty { null }) else it }
        epgCache.remove(id)
        writeSources(); publishSources()
        if (_ui.value.selectedId == id) { _ui.update { it.copy(epg = emptyMap(), epgStatus = null) }; loadGuide(id) }
        return null
    }
    fun guideLink(id: Long): String = sources.firstOrNull { it.id == id }?.guide ?: ""

    private val epgCache = HashMap<Long, Pair<Long, Map<String, List<Epg.Prog>>>>()
    private var epgJob: Job? = null

    private fun loadGuide(id: Long, force: Boolean = false) {
        epgJob?.cancel()
        val src = sources.firstOrNull { it.id == id } ?: return
        val url = when (src.kind) { KIND_XTREAM -> Xtream.fromJson(src.link)?.let(Xtream::epgUrl); else -> src.guide } ?: return
        val wanted = channels.mapNotNull { Epg.key(it.tvgId) }.toSet()
        if (wanted.isEmpty()) { _ui.update { it.copy(epgStatus = "Guide: these channels have no guide IDs") }; return }
        epgCache[id]?.takeIf { !force && System.currentTimeMillis() - it.first < 6 * 3_600_000L }?.let { c -> _ui.update { it.copy(epg = c.second, epgStatus = null) }; return }
        _ui.update { it.copy(epgStatus = "Loading guide…") }
        epgJob = viewModelScope.launch {
            val now = System.currentTimeMillis()
            val g = try { fetchGuide(url, wanted, now) } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (_ui.value.selectedId == id) _ui.update { it.copy(epgStatus = "Guide didn't load" + ((e as? HttpError)?.let { " (HTTP ${it.code})" } ?: "")) }
                return@launch
            }
            epgCache[id] = now to g
            if (_ui.value.selectedId == id) _ui.update { it.copy(epg = g, epgStatus = if (g.isEmpty()) "Guide: no listings matched these channels" else null) }
        }
    }

    private suspend fun fetchGuide(url: String, wanted: Set<String>, now: Long): Map<String, List<Epg.Prog>> = withContext(Dispatchers.IO) {
                    http.newCall(Request.Builder().url(url).header("User-Agent", UA_FALLBACK).build()).execute().use { r ->
                        if (!r.isSuccessful) throw HttpError(r.code)
                        val body = r.body ?: throw IOException("empty")
                        val input = CappedStream(body.byteStream(), 200L * 1024 * 1024)
                        val stream = if (url.substringBefore('?').endsWith(".gz", true) || r.header("Content-Type")?.contains("gzip") == true) java.util.zip.GZIPInputStream(input) else input
                        val p = org.xmlpull.v1.XmlPullParserFactory.newInstance().newPullParser()
                        p.setInput(stream.reader(Charsets.UTF_8))
                        Epg.parse(p, wanted, now - 3_600_000L, now + 12 * 3_600_000L)
                    }
    }

    // ---------------- One guide for every source ----------------

    private val _guide = MutableStateFlow(GuideUi())
    val guide: StateFlow<GuideUi> = _guide.asStateFlow()
    private var guideJob: Job? = null
    private var rowsJob: Job? = null
    private var guideAt = 0L

    /**
     * Loads channels and listings from your sources: Home TV, Tablo, your lists, and whichever free list is open.
     * Add-ons join only when they're the open list. On mobile data only the open list's listings load.
     */
    fun loadAllGuide(force: Boolean = false) {
        if (guideJob?.isActive == true) return
        if (!force && System.currentTimeMillis() - guideAt < 15 * 60_000L && _guide.value.sections.isNotEmpty()) { refreshRows(); return }
        val open = _ui.value.selectedId
        val list = allSources().filter { s ->
            when { s.id == HomeTv.ID -> homeOn(); s.id == TabloDirect.ID -> tabloHost() != null; s.id < 0 -> s.id == open; s.kind == KIND_ADDON -> s.id == open; else -> true }
        }
        _guide.update { it.copy(loading = true, messages = emptyList()) }
        guideJob = viewModelScope.launch {
            val listings = kotlinx.coroutines.sync.Mutex() // big provider guides one at a time
            kotlinx.coroutines.coroutineScope {
                list.forEach { src ->
                    launch {
                        try {
                            val ch = guideChannels(src); if (ch.isEmpty()) return@launch
                            putSection(GuideSection(src.id, src.name, ch))
                            if (com.jaygordonai.audioverse.app.server.HomeServer.metered && src.id != open && src.kind != KIND_M3U) return@launch
                            val p = listings.withLock { guidePrograms(src, ch, force) }
                            if (p != null) putSection(GuideSection(src.id, src.name, ch, p))
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            _guide.update { it.copy(messages = it.messages + "${src.name}: " + if (_guide.value.sections.any { s -> s.id == src.id }) "listings didn't load" else "not reachable") }
                        }
                    }
                }
            }
            _guide.update { g -> g.copy(loading = false, sections = g.sections.filter { s -> list.any { it.id == s.id } }.sortedBy { s -> list.indexOfFirst { it.id == s.id } }) }
            guideAt = System.currentTimeMillis(); refreshRows()
        }
    }

    private suspend fun guideChannels(src: IptvSource): List<IptvChannel> {
        if (src.id == _ui.value.selectedId && channels.isNotEmpty() && !_ui.value.loading) return channels
        val r = withContext(Dispatchers.IO) {
            when {
                src.inline -> M3uParser.parse((store.get(inlineKey(src.id)) ?: "").lineSequence())
                src.isFile -> readFile(src)
                src.id == TransmissionTv.ID -> loadTransmission(force = false)
                src.id == HomeTv.ID -> loadHomeTv()
                src.id == TabloDirect.ID -> M3uResult(tabloChannels(TabloDirect.load(ctx).also { tabloGuide = it }), truncated = false, skipped = 0)
                src.kind == KIND_XTREAM -> loadXtream(src)
                src.kind == KIND_ADDON -> M3uResult(emptyList(), truncated = false, skipped = 0)
                else -> fetch(src)
            }
        }
        return if (_ui.value.showAdult) r.channels else r.channels.filterNot { IptvPresets.isAdultGroup(it.group) }
    }

    private suspend fun guidePrograms(src: IptvSource, ch: List<IptvChannel>, force: Boolean): Map<Int, List<TabloDirect.Program>>? {
        val now = System.currentTimeMillis()
        if (src.id == TabloDirect.ID) return tabloGuide?.let { g -> withContext(Dispatchers.Default) { GuideData.fromTablo(ch, g) } }
        if (src.id == HomeTv.ID) {
            val p = com.jaygordonai.audioverse.app.server.HomeServer.livePrograms(ctx, now - 1_800_000L, now + 5 * 3_600_000L)
            return ch.mapNotNull { c -> p[c.url.removePrefix(HomeTv.SCHEME)]?.let { c.index to it } }.toMap()
        }
        val url = when (src.kind) { KIND_XTREAM -> Xtream.fromJson(src.link)?.let(Xtream::epgUrl); else -> src.guide } ?: return null
        val wanted = ch.mapNotNull { Epg.key(it.tvgId) }.toSet(); if (wanted.isEmpty()) return null
        val g = epgCache[src.id]?.takeIf { !force && now - it.first < 6 * 3_600_000L }?.second ?: fetchGuide(url, wanted, now).also { epgCache[src.id] = now to it }
        return withContext(Dispatchers.Default) { GuideData.fromEpg(ch, g) }
    }

    private fun putSection(s: GuideSection) { _guide.update { g -> g.copy(sections = if (g.sections.any { it.id == s.id }) g.sections.map { if (it.id == s.id) s else it } else g.sections + s) }; refreshRows() }

    private fun refreshRows() {
        rowsJob?.cancel()
        rowsJob = viewModelScope.launch {
            val g = _guide.value; val f = favs.toSet()
            val (rows, hidden) = withContext(Dispatchers.Default) { GuideData.rows(g.sections, g.source, f, ::favKey) }
            _guide.update { it.copy(rows = rows, hidden = hidden) }
        }
    }

    fun setGuideSource(id: Long?) { _guide.update { it.copy(source = id) }; refreshRows() }
    fun nextGuideSource(dir: Int) {
        val all = listOf<Long?>(null) + _guide.value.sections.map { it.id }
        setGuideSource(all[(all.indexOf(_guide.value.source).coerceAtLeast(0) + dir + all.size) % all.size])
    }
    fun playGuide(r: GuideRow) = play(r.ch, r.sourceId, _guide.value.sections.firstOrNull { it.id == r.sourceId }?.channels)

    /** Listings for what's playing, from wherever they've been loaded. */
    fun programsFor(source: Long?, ch: IptvChannel): List<TabloDirect.Program> {
        _guide.value.sections.firstOrNull { it.id == source }?.programs?.get(ch.index)?.let { return it }
        if (source == TabloDirect.ID) return tabloGuide?.programs?.get(ch.tvgId).orEmpty()
        return if (source == _ui.value.selectedId) GuideData.fromEpg(listOf(ch), _ui.value.epg)[ch.index].orEmpty() else emptyList()
    }

    private class CappedStream(inner: java.io.InputStream, private val max: Long) : java.io.FilterInputStream(inner) {
        private var n = 0L
        override fun read(): Int { val b = super.read(); if (b >= 0 && ++n > max) throw IOException("too large"); return b }
        override fun read(b: ByteArray, off: Int, len: Int): Int { val r = super.read(b, off, len); if (r > 0) { n += r; if (n > max) throw IOException("too large") }; return r }
    }

    // ---------------- Check channels ----------------

    private var healthJob: Job? = null
    private val probeHttp: OkHttpClient by lazy { http.newBuilder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(7, TimeUnit.SECONDS).followSslRedirects(false).build() }

    /** Tests up to 300 of the channels on screen, 8 at a time, and marks each OK, offline or unsupported. */
    fun checkChannels() {
        val src = sources.firstOrNull { it.id == _ui.value.selectedId } ?: presetSources.firstOrNull { it.id == _ui.value.selectedId } ?: return
        val list = _ui.value.visible.take(300)
        healthJob?.cancel()
        _ui.update { u -> u.copy(checking = true, health = u.health + list.associate { it.index to Health.CHECKING }) }
        healthJob = viewModelScope.launch {
            val gate = kotlinx.coroutines.sync.Semaphore(8)
            kotlinx.coroutines.coroutineScope {
                list.forEach { ch ->
                    launch(Dispatchers.IO) {
                        gate.acquire()
                        try {
                            val h = probeChannel(src, ch)
                            _ui.update { it.copy(health = it.health + (ch.index to h)) }
                        } finally { gate.release() }
                    }
                }
            }
            val dead = list.count { _ui.value.health[it.index] == Health.DEAD }; val unsup = list.count { _ui.value.health[it.index] == Health.UNSUPPORTED }
            _ui.update { it.copy(checking = false, notice = "Checked ${list.size}: ${list.size - dead - unsup} working, $dead offline" + if (unsup > 0) ", $unsup unsupported" else "") }
        }
    }

    fun stopChecking() { healthJob?.cancel(); _ui.update { u -> u.copy(checking = false, health = u.health.filterValues { it != Health.CHECKING }) } }

    private fun probeChannel(src: IptvSource, ch: IptvChannel): Health {
        val cands = try { candidatesFor(src, ch) } catch (e: Exception) { return Health.DEAD }
        if (!cands.playable) return Health.UNSUPPORTED
        return if (cands.candidates.take(2).any { probe(it, thirdParty = src.kind == KIND_ADDON) }) Health.OK else Health.DEAD
    }

    private fun probe(c: StreamCandidate, thirdParty: Boolean): Boolean {
        if (thirdParty && Streams.isLocalHost(c.url)) return false
        val req = Request.Builder().url(c.url).header("User-Agent", c.userAgent ?: UA_FALLBACK).header("Range", "bytes=0-4095")
            .apply { c.referrer?.let { header("Referer", it) }; c.origin?.let { header("Origin", it) } }.build()
        return try {
            probeHttp.newCall(req).execute().use { r ->
                if (r.code != 200 && r.code != 206) return false
                val head = r.body?.source()?.let { s -> s.request(512); s.buffer.snapshot().utf8().take(512) } ?: return false
                if (c.hls || r.header("Content-Type")?.contains("mpegurl", true) == true) head.trimStart('\uFEFF', ' ', '\n', '\r').startsWith("#EXTM3U") else head.isNotEmpty()
            }
        } catch (e: Exception) { false }
    }

    /** Every way to play [ch] from [src], in the order to try. */
    private fun candidatesFor(src: IptvSource, ch: IptvChannel): StreamDiagnosis = when (src.kind) {
        KIND_ADDON -> addonStreams(ch)
        KIND_XTREAM -> StreamDiagnosis(Xtream.candidates(ch.url))
        else -> StreamDiagnosis(listOf(Streams.candidate(ch.url, "", ch.userAgent, ch.referrer)))
    }

    // ---------------- Loading ----------------

    /** [thenPlay]: a channel key to tune once the list has loaded. */
    fun select(id: Long, thenPlay: String? = null) {
        val src = allSources().firstOrNull { it.id == id } ?: return
        loadJob?.cancel()
        healthJob?.cancel(); epgJob?.cancel()
        if (id != _ui.value.selectedId) { addonInline = emptyMap(); addonBase = null }
        _ui.update { it.copy(selectedId = id, loading = true, error = null, failover = null, group = null, query = "", tablo = if (id == TabloDirect.ID) it.tablo else null, recent = if (id == it.selectedId) it.recent else emptyList(),
            health = emptyMap(), checking = false, epg = if (id == it.selectedId) it.epg else emptyMap(), epgStatus = null, account = if (id == it.selectedId) it.account else null) }
        loadJob = viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    when {
                        src.inline -> M3uParser.parse((store.get(inlineKey(src.id)) ?: "").lineSequence())
                        src.isFile -> readFile(src)
                        src.id == TransmissionTv.ID -> loadTransmission(force = forceRefresh.also { forceRefresh = false })
                        src.id == HomeTv.ID -> loadHomeTv()
                        src.id == TabloDirect.ID -> loadTablo()
                        src.kind == KIND_XTREAM -> loadXtream(src)
                        src.kind == KIND_ADDON -> loadAddon(src)
                        else -> fetch(src)
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _ui.update { it.copy(loading = false, error = if (src.id == HomeTv.ID) homeError(e) else if (src.id == TabloDirect.ID) (e.message ?: "Couldn't reach Tablo2Plex")
                    else if (src.kind != KIND_M3U && e is IOException && e.message != null) e.message else describe(e),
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
            if (thenPlay != null) kept.firstOrNull { favKey(it) == thenPlay }?.let { play(it, id, kept) } ?: _ui.update { it.copy(notice = "That channel isn't in the list any more") }
            if (src.kind == KIND_XTREAM || src.guide != null) loadGuide(src.id, force = guideRefresh.also { guideRefresh = false })
        }
    }

    private var guideRefresh = false
    fun reload() { publishSources(); _ui.value.selectedId?.let { forceRefresh = true; guideRefresh = true; select(it) } }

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
        val g = TabloDirect.load(ctx); tabloGuide = g
        if (_ui.value.decoders == null) _ui.update { it.copy(decoders = runCatching { TabloDirect.decoders() }.getOrNull()) }
        _ui.update { it.copy(tablo = g, notice = if (g.fromCache) "Offline: showing the saved channel list and guide" else it.notice) }
        return M3uResult(tabloChannels(g), truncated = false, skipped = 0)
    }

    private fun tabloChannels(g: TabloDirect.Guide) = g.channels.mapIndexed { i, c -> IptvChannel(i, c.label, c.url, c.category, tvgId = c.number, number = c.number.takeIf { _ -> c.ota }) }

    fun playTablo(c: TabloDirect.Channel) { channels.firstOrNull { it.tvgId == c.number && it.url == c.url }?.let(::play) }

    /** The home server's Live TV channels as a playlist (links resolved only when tuned). */
    private suspend fun loadHomeTv(): M3uResult {
        if (!homeOn()) throw IOException("Home server: AudioVerse isn't signed in yet. Go to Library → Server, enter your Mac Mini's address (http://192.168.x.x:8096), sign in as AudioVerse and switch on Trusted home Wi-Fi. Then come back and tap Reload.")
        val list = com.jaygordonai.audioverse.app.server.HomeServer.liveChannels(ctx)
            ?: throw IOException("Home server not reachable. At home: is the Mac Mini on? Away: VPN or Cloudflare on?")
        return M3uResult(list.mapIndexed { i, ch -> IptvChannel(i, listOf(ch.number, ch.name).filter { it.isNotBlank() }.joinToString("  "), HomeTv.SCHEME + ch.id, HomeTv.GROUP, number = ch.number.ifBlank { null }) }, truncated = false, skipped = 0)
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

    /** A JSON / text answer, capped at [max] bytes. Provider calls send a media-player user agent (some panels refuse others). */
    private fun getText(url: String, max: Long, client: OkHttpClient): String {
        val ua = if (client === http) UA_FALLBACK else UA
        client.newCall(Request.Builder().url(url).header("User-Agent", ua).header("Accept", "application/json, */*").build()).execute().use { r ->
            if (!r.isSuccessful) throw HttpError(r.code)
            val body = r.body ?: throw IOException("empty")
            if (body.contentLength() > max) throw IOException("too large")
            val src = body.source(); src.request(max + 1)
            if (src.buffer.size > max) throw IOException("too large")
            return src.buffer.readUtf8()
        }
    }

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

    /**
     * Tunes [ch]. [settleMs] is for channel surfing: the name shows at once, but only the channel you
     * stop on opens a stream or takes a tuner.
     */
    fun play(ch: IptvChannel, source: Long? = _ui.value.selectedId, list: List<IptvChannel>? = null, settleMs: Long = 0) {
        // An add-on finds its streams through its own loaded catalog, so open that first.
        if (source != null && source != _ui.value.selectedId && sources.any { it.id == source && it.kind == KIND_ADDON }) { select(source, favKey(ch)); return }
        triedHls = false; netRetries = 0; homeRetries = 0; readySince = 0
        stopVlc()
        settleJob?.cancel(); candJob?.cancel(); candWatch?.cancel(); cands = emptyList()
        ticket = gate.next()   // the last channel's tuner goes now, and late answers for it are closed
        playSrc = source
        playList = list ?: _ui.value.visible.takeIf { v -> v.any { it.index == ch.index } } ?: channels
        _ui.update { it.copy(playing = ch, playingSource = source, playError = null, feed = null, failover = null) }
        if (settleMs <= 0) { open(ch); return }
        player.stop(); _ui.update { it.copy(buffering = true) }
        settleJob = viewModelScope.launch { kotlinx.coroutines.delay(settleMs); open(ch) }
    }

    private fun mark(ch: IptvChannel, h: Health) { if (playSrc == _ui.value.selectedId) _ui.update { it.copy(health = it.health + (ch.index to h)) } }

    /** Picture and sound arrived: only now does the channel count as watched. */
    private fun onTuned() {
        if (readySince == 0L) readySince = System.currentTimeMillis()
        val ch = _ui.value.playing ?: return
        if (tunedTicket == ticket) return
        tunedTicket = ticket
        val h = history.played(ref(ch, playSrc ?: return))
        if (h != history) { history = h; saveHistory() }
        _ui.update { u -> u.copy(lastName = history.previous?.name, recent = if (playSrc == u.selectedId) (listOf(ch) + u.recent.filter { it.index != ch.index }).take(8) else u.recent) }
    }

    private fun ref(ch: IptvChannel, src: Long) = TunedRef(src, favKey(ch), ch.name)

    // The last two channels survive a restart. Encrypted, and by name or server ID only: never a stream link.
    private fun saveHistory() = store.put(K_LAST, JSONArray(listOfNotNull(history.current, history.previous).map { JSONObject().put("s", it.sourceId).put("k", it.key).put("n", it.name) }).toString())
    private fun readHistory(): TuneHistory = try {
        val a = JSONArray(store.get(K_LAST) ?: "[]")
        fun at(i: Int) = a.optJSONObject(i)?.let { TunedRef(it.getLong("s"), it.getString("k"), it.getString("n")) }
        TuneHistory(at(0), at(1))
    } catch (_: Exception) { TuneHistory() }

    /** Back to the channel before this one, whichever source it's in. */
    fun playLast() {
        val u = _ui.value
        val r = history.last(u.playing?.let { ch -> u.playingSource?.let { ref(ch, it) } }) ?: (if (u.playing == null) history.current else null)
        if (r == null) { _ui.update { it.copy(notice = "No earlier channel yet") }; return }
        if (r.sourceId == u.selectedId) channels.firstOrNull { favKey(it) == r.key }?.let { play(it, r.sourceId, channels); return }
        _guide.value.sections.firstOrNull { it.id == r.sourceId }?.let { s -> s.channels.firstOrNull { favKey(it) == r.key }?.let { play(it, s.id, s.channels); return } }
        if (allSources().none { it.id == r.sourceId }) { _ui.update { it.copy(notice = "${r.name}'s list isn't on this device any more") }; return }
        select(r.sourceId, r.key)
    }

    /** Same channel again, from scratch. */
    fun retry() { _ui.value.playing?.let { play(it, playSrc, playList) } }

    fun togglePlay() {
        if (_ui.value.playing == null) return
        if (_ui.value.playError != null && !_ui.value.isPlaying) { retry(); return }
        if (_ui.value.vlc) { if (vlc.isPlaying) vlc.pause() else vlc.resume() } else if (player.isPlaying) player.pause() else player.play()
    }

    /** The channel a typed number means: the list you're watching first, then every other source in guide order. */
    fun findNumber(typed: String): Triple<Long?, IptvChannel, List<IptvChannel>>? {
        ChannelNumbers.find(playList, typed)?.let { return Triple(playSrc, it, playList) }
        if (playList.isEmpty()) ChannelNumbers.find(channels, typed)?.let { return Triple(_ui.value.selectedId, it, channels) }
        _guide.value.sections.forEach { s -> ChannelNumbers.find(s.channels, typed)?.let { return Triple(s.id, it, s.channels) } }
        return null
    }
    fun tuneNumber(typed: String) {
        val (src, ch, list) = findNumber(typed) ?: run { _ui.update { it.copy(notice = "No channel $typed") }; return }
        play(ch, src, list)
    }

    private fun open(ch: IptvChannel) {
        if (ch.url.startsWith(HomeTv.SCHEME)) { tuneHome(ch); return }
        if (isTablo(ch)) { startTablo(ch); return }
        val t = ticket
        val src = sources.firstOrNull { it.id == playSrc }
        when (src?.kind) {
            KIND_XTREAM -> { player.stop(); playFeeds(ch, StreamDiagnosis(Xtream.candidates(ch.url))) }
            KIND_ADDON -> {
                player.stop()
                _ui.update { it.copy(buffering = true, feed = "Finding streams…") }
                candJob = viewModelScope.launch {
                    val d = try { withContext(Dispatchers.IO) { addonStreams(ch) } } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        if (t == ticket) _ui.update { it.copy(buffering = false, feed = null, playError = e.message ?: "The add-on didn't answer.") }
                        return@launch
                    }
                    if (t == ticket) playFeeds(ch, d)
                }
            }
            else -> start(ch, forceHls = ch.url.contains(".m3u8", ignoreCase = true))
        }
    }

    // ---------------- Several feeds per channel, with automatic fallback ----------------

    private var cands: List<StreamCandidate> = emptyList()
    private var candIdx = 0
    private var candJob: Job? = null
    private var candWatch: Job? = null

    private fun playFeeds(ch: IptvChannel, d: StreamDiagnosis) {
        if (!d.playable) {
            _ui.update { it.copy(buffering = false, feed = null, playError = d.message()) }; mark(ch, Health.UNSUPPORTED)
            return
        }
        cands = d.candidates; candIdx = 0
        tryFeed(ch)
    }

    private fun tryFeed(ch: IptvChannel) {
        val c = cands.getOrNull(candIdx) ?: return
        triedHls = false
        _ui.update { it.copy(feed = if (cands.size > 1) "Feed ${candIdx + 1} of ${cands.size}" + (c.label.takeIf { l -> l.isNotBlank() }?.let { l -> " · $l" } ?: "") else null) }
        startFeed(ch, c)
        candWatch?.cancel()
        candWatch = viewModelScope.launch {
            kotlinx.coroutines.delay(20_000)
            if (player.playbackState != Player.STATE_READY) nextFeed(ch, "no picture after 20 seconds")
        }
    }

    private fun startFeed(ch: IptvChannel, c: StreamCandidate, forceHls: Boolean = c.hls) {
        val headers = buildMap { c.referrer?.let { put("Referer", it) }; c.origin?.let { put("Origin", it) } }
        val ds = OkHttpDataSource.Factory(http).setUserAgent(c.userAgent ?: UA_FALLBACK).setDefaultRequestProperties(headers)
        val item = MediaItem.Builder().setUri(c.url)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(ch.name).setArtist(ch.group).build())
            .apply { if (forceHls) setMimeType(MimeTypes.APPLICATION_M3U8) else if (c.ts) setMimeType(MimeTypes.VIDEO_MP2T) }
            .build()
        player.setMediaSource(DefaultMediaSourceFactory(ds).createMediaSource(item))
        player.prepare(); player.play()
    }

    /** Moves to the channel's next feed; when none are left, says why it can't play. */
    private fun nextFeed(ch: IptvChannel, reason: String) {
        candWatch?.cancel()
        if (candIdx + 1 < cands.size) {
            candIdx++
            _ui.update { it.copy(playError = "Feed $candIdx: $reason. Trying feed ${candIdx + 1} of ${cands.size}…") }
            tryFeed(ch)
            return
        }
        val n = cands.size
        player.stop()
        mark(ch, Health.DEAD)
        _ui.update { it.copy(buffering = false,
            playError = (if (n > 1) "All $n feeds failed (last: $reason)." else "Can't play this channel: $reason.") + " It may be offline, blocked in your region, or need an app this source was made for.") }
    }

    private fun reasonOf(error: PlaybackException): String {
        val http = (error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
        return when {
            http == 401 || http == 403 -> "refused (HTTP $http)"
            http == 404 || http == 410 -> "not found (HTTP $http)"
            http != null -> "HTTP $http"
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED || error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "server unreachable"
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED || error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> "unsupported format"
            error.errorCode == PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED || error.errorCode in 6000..6999 -> "copy-protected (DRM)"
            error.errorCode in 4000..4999 -> "this device can't decode it"
            else -> error.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')
        }
    }

    private fun isTablo(ch: IptvChannel) = playSrc == TabloDirect.ID && ch.url.contains(":${TabloDirect.PORT}/channel/")

    /** Tablo2Plex sends a raw MPEG-TS stream (antenna: MPEG-2 + AC-3; streaming channels: H.264 + AAC). */
    private fun startTablo(ch: IptvChannel) {
        player.stop()   // the previous channel's stream (and its tuner) is released before the next is opened
        val t = ticket
        val ota = tabloGuide?.channels?.firstOrNull { it.url == ch.url }?.ota == true
        if (ota) {
            // Antenna: libVLC (Android's decoders often lack MPEG-2 or Dolby AC-3).
            _ui.update { it.copy(vlc = true, buffering = true, playError = null) }
            vlc.play(ch.url) { state, _ ->
                viewModelScope.launch {
                    if (t != ticket) return@launch
                    when (state) {
                        "buffering" -> _ui.update { it.copy(buffering = true) }
                        "playing" -> { watchdog?.cancel(); onTuned(); _ui.update { it.copy(buffering = false, playError = null) } }
                        "error", "ended" -> { watchdog?.cancel(); if (readySince > 0 && reconnect(ch)) return@launch; _ui.update { it.copy(buffering = false, playError = "Lost the antenna stream (the Tablo may be busy, or the Mac unreachable).", failover = HomeTv.ID.takeIf { homeOn() }) } }
                    }
                }
            }
            watchdog = viewModelScope.launch {
                kotlinx.coroutines.delay(15_000)
                if (t == ticket && _ui.value.buffering)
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
            if (delayMs > 0) ticket = gate.next()
            val t = ticket
            player.stop(); _ui.update { it.copy(buffering = true) }
            settleJob?.cancel()
            settleJob = viewModelScope.launch {
                if (delayMs > 0) kotlinx.coroutines.delay(delayMs)
                gate.open(t, { com.jaygordonai.audioverse.app.server.HomeServer.openLive(ctx, ch.url.removePrefix(HomeTv.SCHEME)) }, ready = { s ->
                val item = MediaItem.Builder().setUri(s.url).setMimeType(MimeTypes.APPLICATION_M3U8)
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(ch.name).setArtist(ch.group).build()).build()
                // Live conversion on the Mac can lag a moment: retry segment loads instead of failing on the first hiccup.
                player.setMediaSource(DefaultMediaSourceFactory(OkHttpDataSource.Factory(homeHttp).setUserAgent(UA))
                    .setLoadErrorHandlingPolicy(androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(10))
                    .createMediaSource(item))
                player.prepare(); player.play()
                }, failed = { _ui.update { it.copy(buffering = false, playError = "The server couldn't tune this channel (all tuners busy, or Live TV unavailable)") } })
            }
    }

    /** A stream that dropped: the same channel again, twice at most, unless it then ran for 30 seconds. */
    private fun reconnect(ch: IptvChannel): Boolean {
        if (readySince > 0 && System.currentTimeMillis() - readySince > 30_000) netRetries = 0
        if (netRetries >= 2) return false
        netRetries++; readySince = 0
        _ui.update { it.copy(buffering = true, playError = "Reconnecting… ($netRetries/2)") }
        val t = ticket; val feed = cands.getOrNull(candIdx)
        settleJob?.cancel()
        settleJob = viewModelScope.launch {
            kotlinx.coroutines.delay(1_500L * netRetries)
            if (t == ticket) { if (feed != null) startFeed(ch, feed) else open(ch) }
        }
        return true
    }
    private fun dropped(e: PlaybackException): Boolean {
        val http = (e.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
        return e.errorCode in 2000..2999 && http !in listOf(401, 403, 404, 410)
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
        if (ch != null && !ch.url.startsWith(HomeTv.SCHEME)) {
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) { player.seekToDefaultPosition(); player.prepare(); return }
            if (dropped(error) && (readySince > 0 || cands.isEmpty()) && reconnect(ch)) return
        }
        if (ch != null && cands.isNotEmpty()) {
            val c = cands[candIdx]
            val parse = error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED || error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
            if (parse && !triedHls && !c.hls) { triedHls = true; startFeed(ch, c, forceHls = true); return }
            nextFeed(ch, reasonOf(error)); return
        }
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
        val u = _ui.value
        val cur = u.playing ?: return
        val list = u.visible.takeIf { v -> u.playingSource == u.selectedId && v.any { it.index == cur.index } } ?: playList
        if (list.isEmpty()) return
        val i = list.indexOfFirst { it.index == cur.index }
        play(list[((if (i < 0) 0 else i + dir) % list.size + list.size) % list.size], playSrc, list, settleMs = 350)
    }

    fun stop() {
        stopVlc(); settleJob?.cancel(); candJob?.cancel(); candWatch?.cancel(); cands = emptyList()
        ticket = gate.next(); playSrc = null; playList = emptyList()
        player.stop(); player.clearMediaItems()
        _ui.update { it.copy(playing = null, playingSource = null, playError = null, feed = null, buffering = false) }
    }
    fun onBackgrounded() { player.pause(); if (_ui.value.vlc) vlc.pause() }

    override fun onCleared() {
        healthJob?.cancel(); epgJob?.cancel(); candJob?.cancel(); candWatch?.cancel()
        vlc.release()
        gate.next()
        player.release()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private companion object {
        const val K_SOURCES = "sources"
        const val K_FAVS = "favorites_v1"
        const val K_LAST = "last_channels_v1"
        const val FAV_GROUP = "★ Favorites"
        const val UA = "AudioVerse/0.5 (Android)"
        const val UA_FALLBACK = "VLC/3.0.20 LibVLC/3.0.20"
        const val MAX_BYTES = 64L * 1024 * 1024
        /** Pasted / shared lists are kept encrypted in prefs, so they're capped at 1 MB. */
        const val MAX_INLINE = 1024 * 1024
    }
}
