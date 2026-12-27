package com.jaygordonai.audioverse.app.remote

import android.content.Context
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.jaygordonai.audioverse.app.tv.TvInput
import com.jaygordonai.audioverse.network.SecretPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Base64
import java.util.UUID

/** Pairings, encrypted with a Keystore key and left out of backups. */
private class SecretPeers(private val prefs: SecretPrefs, private val k: String) : PeerStore {
    @Synchronized override fun all(): List<Peer> = try {
        JSONArray(prefs.get(k) ?: "[]").let { a -> List(a.length()) { a.getJSONObject(it) } }
            .map { Peer(it.getString("id"), it.getString("name"), Base64.getDecoder().decode(it.getString("key")), it.optString("host"), it.optInt("port")) }
    } catch (_: Exception) { emptyList() }
    @Synchronized private fun write(l: List<Peer>) = prefs.put(k, JSONArray(l.takeLast(12).map { JSONObject().put("id", it.id).put("name", it.name).put("key", Base64.getEncoder().encodeToString(it.key)).put("host", it.host).put("port", it.port) }).toString())
    override fun save(p: Peer) = write(all().filter { it.id != p.id } + p)
    override fun remove(id: String) = write(all().filter { it.id != id })
}

data class FoundTv(val id: String, val name: String, val host: String, val port: Int)

data class RemoteUi(
    // This device as the TV
    val hosting: Boolean = false, val listening: Boolean = false, val address: String? = null, val code: String? = null,
    val phones: List<Pair<String, String>> = emptyList(), val connected: List<String> = emptyList(),
    // This device as the phone
    val tvs: List<Pair<String, String>> = emptyList(), val found: List<FoundTv> = emptyList(), val searching: Boolean = false,
    val linkedTo: String? = null, val linking: Boolean = false, val error: String? = null, val tv: TvNow? = null
)

/** What the TV says it's showing. */
data class TvNow(val on: Boolean, val channel: String, val source: String, val now: String, val next: String, val error: String?, val playing: Boolean, val digits: String, val favorite: Boolean) {
    companion object {
        fun from(o: JSONObject) = TvNow(o.optBoolean("on"), o.optString("ch"), o.optString("src"), o.optString("now"), o.optString("next"), o.optString("err").ifEmpty { null }, o.optBoolean("play"), o.optString("num"), o.optBoolean("fav"))
    }
}

/**
 * The phone ↔ TV link. Off until you turn it on, and the TV listens only while AudioVerse is on its screen.
 */
object RemoteHub {
    private const val SERVICE = "_audioverse._tcp"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private val _ui = MutableStateFlow(RemoteUi())
    val ui = _ui.asStateFlow()

    private lateinit var app: Context
    private val settings by lazy { app.getSharedPreferences("audioverse_remote_settings", Context.MODE_PRIVATE) }
    private val secret by lazy { SecretPrefs(app, "audioverse_remote", "audioverse_remote_v1") }
    private val phones by lazy { SecretPeers(secret, "phones") }
    private val tvs by lazy { SecretPeers(secret, "tvs") }
    private val myId by lazy { settings.getString("id", null) ?: UUID.randomUUID().toString().also { settings.edit().putString("id", it).apply() } }
    private val myName get() = Build.MODEL.take(30)
    private val nsd by lazy { app.getSystemService(Context.NSD_SERVICE) as NsdManager }

    private var server: RemoteServer? = null
    private var visible = false
    private var last: String = ""

    fun attach(c: Context) {
        app = c.applicationContext
        scope.launch {
            val (a, b) = withContext(Dispatchers.IO) { phones.all() to tvs.all() }
            _ui.update { it.copy(hosting = settings.getBoolean("host", false), phones = a.map { p -> p.id to p.name }, tvs = b.map { p -> p.id to p.name }) }
            if (visible) startHost()
        }
    }

    /** On screen / off screen: the port and any link close with the app. */
    fun onStart() { visible = true; startHost() }
    fun onStop() { visible = false; stopHost(); stopSearch(); disconnect() }

    // ---------------- TV side ----------------

    fun setHosting(on: Boolean) { settings.edit().putBoolean("host", on).apply(); _ui.update { it.copy(hosting = on) }; if (on) startHost() else stopHost() }

    /** This device's Wi-Fi or Ethernet address. A VPN's address is never used, so the link can't leave the house that way. */
    private fun lan(): InetAddress? {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        @Suppress("DEPRECATION") val nets = cm.allNetworks
        return nets.filter { n -> cm.getNetworkCapabilities(n)?.let { c -> !c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) &&
            (c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) } == true }
            .flatMap { cm.getLinkProperties(it)?.linkAddresses.orEmpty() }.map { it.address }.firstOrNull { it is Inet4Address && RemoteServer.isLocal(it) }
    }

    private fun startHost() {
        if (!_ui.value.hosting || !visible || server != null) return
        val s = RemoteServer(myId, myName, phones, { c -> main.post { act(c) } }, { main.post { refreshHost() } })
        server = s
        scope.launch {
            val a = withContext(Dispatchers.IO) { lan()?.also { try { s.start(bind = it) } catch (_: Exception) { } } }
            if (server !== s) { s.stop(); return@launch }
            if (a == null || !s.running) { server = null; _ui.update { it.copy(listening = false, address = null) }; return@launch }
            _ui.update { it.copy(listening = true, address = a.hostAddress + if (s.port != RemoteServer.PORT) ":${s.port}" else "") }
            if (last.isNotEmpty()) publish(JSONObject(last), again = true)
            register(s.port)
        }
    }

    private fun stopHost() {
        val s = server; server = null
        unregister()
        if (s != null) scope.launch(Dispatchers.IO) { s.stop() }
        _ui.update { it.copy(listening = false, code = null, connected = emptyList()) }
    }

    private fun refreshHost() {
        val s = server ?: return
        scope.launch {
            val p = withContext(Dispatchers.IO) { phones.all() }
            _ui.update { it.copy(code = s.code, connected = s.connected, phones = p.map { x -> x.id to x.name }) }
        }
    }

    fun showCode() { server?.let { s -> s.openPairing(); refreshHost(); scope.launch { delay(3 * 60_000L + 500); refreshHost() } } }
    fun hideCode() { server?.closePairing(); refreshHost() }
    fun forgetPhone(id: String) {
        scope.launch { withContext(Dispatchers.IO) { server?.forget(id) ?: phones.remove(id) }; val p = withContext(Dispatchers.IO) { phones.all() }; _ui.update { it.copy(phones = p.map { x -> x.id to x.name }) } }
    }

    private fun act(c: RemoteCommand) {
        val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        fun vol(d: Int) = try { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, d, AudioManager.FLAG_SHOW_UI) } catch (_: SecurityException) { }
        when (c) {
            is RemoteCommand.Tv -> TvInput.fromRemote(c.cmd)
            RemoteCommand.VolumeUp -> vol(AudioManager.ADJUST_RAISE)
            RemoteCommand.VolumeDown -> vol(AudioManager.ADJUST_LOWER)
            RemoteCommand.Mute -> vol(AudioManager.ADJUST_TOGGLE_MUTE)
        }
    }

    /** Channel and programme names only. */
    fun publish(o: JSONObject, again: Boolean = false) {
        val t = o.toString(); if (t == last && !again) return
        last = t
        val s = server ?: return
        scope.launch(Dispatchers.IO) { s.publish(o) }
    }

    private var reg: NsdManager.RegistrationListener? = null
    private fun register(port: Int) {
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        }
        try {
            nsd.registerService(NsdServiceInfo().apply { serviceName = "AudioVerse $myName"; serviceType = SERVICE; setPort(port); setAttribute("id", myId) }, NsdManager.PROTOCOL_DNS_SD, l)
            reg = l
        } catch (_: Exception) { } // finding the TV by its address still works
    }
    private fun unregister() { reg?.let { try { nsd.unregisterService(it) } catch (_: Exception) { } }; reg = null }

    // ---------------- Phone side ----------------

    private var search: NsdManager.DiscoveryListener? = null
    private val toResolve = ArrayDeque<NsdServiceInfo>(); private var resolving = false

    fun startSearch() {
        if (search != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(i: NsdServiceInfo) { main.post { toResolve += i; resolveNext() } }
            override fun onServiceLost(i: NsdServiceInfo) { main.post { _ui.update { u -> u.copy(found = u.found.filter { "AudioVerse ${it.name}" != i.serviceName }) } } }
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) { main.post { search = null; _ui.update { it.copy(searching = false) } } }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
        }
        try { nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, l); search = l; _ui.update { it.copy(searching = true, found = emptyList()) } } catch (_: Exception) { }
    }
    fun stopSearch() { search?.let { try { nsd.stopServiceDiscovery(it) } catch (_: Exception) { } }; search = null; toResolve.clear(); _ui.update { it.copy(searching = false) } }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving) return
        val i = toResolve.removeFirstOrNull() ?: return
        resolving = true
        fun done() { resolving = false; resolveNext() }
        try {
            nsd.resolveService(i, object : NsdManager.ResolveListener {
                override fun onResolveFailed(s: NsdServiceInfo, e: Int) { main.post { done() } }
                override fun onServiceResolved(s: NsdServiceInfo) { main.post {
                    val id = s.attributes["id"]?.let { String(it) }.orEmpty(); val h = s.host
                    if (id.isNotEmpty() && id != myId && h != null && RemoteServer.isLocal(h))
                        _ui.update { u -> u.copy(found = u.found.filter { it.id != id } + FoundTv(id, s.serviceName.removePrefix("AudioVerse ").take(40), h.hostAddress!!.substringBefore('%'), s.port)) }
                    done()
                } }
            })
        } catch (_: Exception) { done() }
    }

    private var link: RemoteClient.Link? = null
    private var linkJob: Job? = null
    private val outbox = kotlinx.coroutines.channels.Channel<String>(32, kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)

    /** Pairs with a TV by its code, then connects. */
    fun pair(host: String, port: Int, code: String) {
        _ui.update { it.copy(linking = true, error = null) }
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { RemoteClient.pair(host, port, code, myId, myName).also { tvs.save(it) } } }
            val saved = withContext(Dispatchers.IO) { tvs.all() }
            _ui.update { it.copy(linking = false, error = r.exceptionOrNull()?.let(::say), tvs = saved.map { p -> p.id to p.name }) }
            r.getOrNull()?.let { connect(it.id) }
        }
    }

    fun forgetTv(id: String) { disconnect(); scope.launch { val l = withContext(Dispatchers.IO) { tvs.remove(id); tvs.all() }; _ui.update { it.copy(tvs = l.map { p -> p.id to p.name }) } } }

    /** Connects to a paired TV and stays connected (it retries by itself) until [disconnect]. */
    fun connect(id: String) {
        linkJob?.cancel(); link?.let { l -> scope.launch(Dispatchers.IO) { l.close() } }; link = null
        startSearch()   // so a TV with a new address is still found
        linkJob = scope.launch {
            var wait = 1_000L; var tries = 0
            while (isActive) {
                val saved = withContext(Dispatchers.IO) { tvs.find(id) } ?: break
                val seen = _ui.value.found.firstOrNull { it.id == id }
                val host = seen?.host ?: saved.host; val port = seen?.port ?: saved.port
                _ui.update { it.copy(linking = true) }
                val r = withContext(Dispatchers.IO) { runCatching { RemoteClient.open(host, port, saved, myId) } }
                val l = r.getOrNull()
                if (l == null) {
                    if (++tries > 1) _ui.update { it.copy(linkedTo = null, tv = null, error = say(r.exceptionOrNull()!!)) }
                    if (r.exceptionOrNull()?.message?.contains("paired") == true) break
                    delay(wait); wait = (wait * 2).coerceAtMost(15_000); continue
                }
                wait = 1_000; tries = 0; link = l
                if (host != saved.host || port != saved.port) withContext(Dispatchers.IO) { tvs.save(Peer(saved.id, saved.name, saved.key, host, port)) }
                while (outbox.tryReceive().isSuccess) Unit   // presses made while offline don't arrive late
                _ui.update { it.copy(linkedTo = saved.name, linking = false, error = null) }
                try {
                    kotlinx.coroutines.coroutineScope {
                        val writer = launch(Dispatchers.IO) { try { for (c in outbox) l.send(c) } catch (_: java.io.IOException) { } }
                        val pings = launch(Dispatchers.IO) { try { while (isActive) { delay(15_000); l.ping() } } catch (_: java.io.IOException) { } }
                        val reader = launch(Dispatchers.IO) { try { l.listen { o -> _ui.update { it.copy(tv = TvNow.from(o)) } } } catch (_: java.io.IOException) { } }
                        // A cancelled link has to be closed to unblock its reader.
                        val watch = launch { try { kotlinx.coroutines.awaitCancellation() } finally { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { l.close() } } }
                        reader.join(); writer.cancel(); pings.cancel(); watch.cancel()
                    }
                } finally { link = null; _ui.update { it.copy(linkedTo = null, tv = null) } }
            }
            _ui.update { it.copy(linking = false) }
        }
    }

    fun disconnect() { linkJob?.cancel(); linkJob = null; _ui.update { it.copy(linkedTo = null, linking = false, tv = null, error = null) } }
    fun send(c: String) { if (link != null) outbox.trySend(c) }
    fun clearError() = _ui.update { it.copy(error = null) }

    private fun say(e: Throwable): String = if (e is LinkError) e.message!! else "Couldn't talk to the TV. Check both are on the same Wi-Fi, then try again."
}
