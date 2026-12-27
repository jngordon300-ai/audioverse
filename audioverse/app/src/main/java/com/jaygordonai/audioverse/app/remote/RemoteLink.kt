package com.jaygordonai.audioverse.app.remote

import com.jaygordonai.audioverse.app.tv.TvAction
import com.jaygordonai.audioverse.app.tv.TvCmd
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Semaphore
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Phone → TV remote over the home network.
 *
 * Pairing (once): both sides agree a key (ECDH P-256) and prove they know the 8-character code on the TV.
 * Listening in gives nothing, and someone in the middle would have to break the stretched code within its
 * 3 minutes. After that each connection proves the stored key both ways, and every message is AES-256-GCM
 * with a counter, so it can't be read, changed or replayed. Carries button presses one way and channel /
 * programme names the other: never a stream link, a login or a file.
 */
sealed interface RemoteCommand {
    data class Tv(val cmd: TvCmd) : RemoteCommand
    data object VolumeUp : RemoteCommand
    data object VolumeDown : RemoteCommand
    data object Mute : RemoteCommand

    companion object {
        /** Only these words do anything; everything else is ignored. */
        fun parse(s: String): RemoteCommand? = when {
            s == "VOL_UP" -> VolumeUp
            s == "VOL_DOWN" -> VolumeDown
            s == "MUTE" -> Mute
            s.length == 3 && s.startsWith("N:") && (s[2] in '0'..'9' || s[2] == '.') -> Tv(TvCmd.Num(s[2]))
            else -> TvAction.entries.firstOrNull { it.name == s }?.let { Tv(TvCmd.Act(it)) }
        }
    }
}

/** The other device, as saved after pairing. [key] is secret. */
class Peer(val id: String, val name: String, val key: ByteArray, val host: String = "", val port: Int = 0) {
    override fun toString() = "Peer($name)" // never the key
}

/** Where pairings are kept (encrypted on Android). */
interface PeerStore {
    fun all(): List<Peer>
    fun save(p: Peer)
    fun remove(id: String)
    fun find(id: String): Peer? = all().firstOrNull { it.id == id }
}

class LinkError(message: String) : IOException(message)

internal object LinkCrypto {
    private const val ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ" // no 0/O or 1/I
    private const val ROUNDS = 60_000
    val random = SecureRandom()
    fun bytes(n: Int) = ByteArray(n).also(random::nextBytes)
    fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
    fun unb64(s: String): ByteArray = try { Base64.getDecoder().decode(s) } catch (e: IllegalArgumentException) { throw LinkError("Bad message") }

    fun newCode(): String = String(CharArray(8) { ALPHABET[random.nextInt(ALPHABET.length)] })
    fun cleanCode(s: String): String = s.uppercase().filter { it in ALPHABET }
    fun showCode(c: String) = c.take(4) + "-" + c.drop(4)

    fun stretch(code: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(code.toCharArray(), salt, ROUNDS, 256)).encoded
    fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        // Each part is preceded by its length, so two different splits can't look the same.
        parts.forEach { update(byteArrayOf((it.size shr 8).toByte(), it.size.toByte())); update(it) }
        doFinal()
    }
    fun same(a: ByteArray, b: ByteArray) = MessageDigest.isEqual(a, b)

    fun keyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), random) }.generateKeyPair()
    fun agree(mine: KeyPair, theirs: ByteArray): ByteArray = try {
        KeyAgreement.getInstance("ECDH").run {
            init(mine.private)
            doPhase(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(theirs)), true)
            generateSecret()
        }
    } catch (e: Exception) { throw LinkError("Bad key") }
    fun pairKey(shared: ByteArray, codeKey: ByteArray, phonePub: ByteArray, tvPub: ByteArray, phoneId: String, tvId: String) =
        hmac(shared, "av-remote-pair-1".toByteArray(), codeKey, phonePub, tvPub, phoneId.toByteArray(), tvId.toByteArray())
}

/** Newline-separated JSON with a hard size limit, sealed once the keys are agreed. */
internal class Wire(private val socket: Socket) : Closeable {
    private val input: InputStream = BufferedInputStream(socket.getInputStream())
    private val output = socket.getOutputStream()
    private var sendKey: ByteArray? = null; private var recvKey: ByteArray? = null
    private var sent = 0L; private var received = 0L

    fun seal(send: ByteArray, recv: ByteArray) { sendKey = send; recvKey = recv; sent = 0; received = 0 }

    @Synchronized fun write(o: JSONObject) {
        val plain = o.toString().toByteArray()
        val line = sendKey?.let { LinkCrypto.b64(gcm(Cipher.ENCRYPT_MODE, it, sent++, plain)) } ?: LinkCrypto.b64(plain)
        if (line.length > MAX) throw LinkError("Message too long")
        output.write((line + "\n").toByteArray()); output.flush()
    }

    fun read(): JSONObject? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return null
            if (b == '\n'.code) break
            if (sb.length >= MAX) throw LinkError("Message too long")
            sb.append(b.toChar())
        }
        val raw = LinkCrypto.unb64(sb.toString())
        val plain = recvKey?.let { try { gcm(Cipher.DECRYPT_MODE, it, received++, raw) } catch (e: java.security.GeneralSecurityException) { throw LinkError("Message didn't check out") } } ?: raw
        return try { JSONObject(String(plain)) } catch (e: Exception) { throw LinkError("Bad message") }
    }

    private fun gcm(mode: Int, key: ByteArray, n: Long, data: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        val iv = ByteArray(12).also { for (i in 0 until 8) it[11 - i] = (n ushr (8 * i)).toByte() }
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)); doFinal(data)
    }
    override fun close() { try { socket.close() } catch (_: IOException) { } }
    companion object { const val MAX = 8 * 1024 }
}

private fun JSONObject.bytes(k: String, size: IntRange): ByteArray = LinkCrypto.unb64(optString(k)).also { if (it.size !in size) throw LinkError("Bad message") }
private fun cleanName(s: String) = s.filter { !it.isISOControl() }.trim().take(40)

/** The TV's side. Listens only between [start] and [stop]; the app calls those as it comes on and off screen. */
class RemoteServer(
    private val id: String, private val name: String, private val store: PeerStore,
    private val onCommand: (RemoteCommand) -> Unit,
    private val onChange: () -> Unit = {}
) {
    private class Pairing(val code: String, val until: Long) { val salt = LinkCrypto.bytes(16); val codeKey by lazy { LinkCrypto.stretch(code, salt) }; var wrong = 0 }
    private class Session(val peer: Peer, val wire: Wire)

    @Volatile private var server: ServerSocket? = null
    @Volatile private var pairing: Pairing? = null
    @Volatile private var state: JSONObject? = null
    private val sessions = CopyOnWriteArrayList<Session>()
    private val open = CopyOnWriteArrayList<Wire>()
    private val slots = Semaphore(MAX_CONNECTIONS)

    val port: Int get() = server?.localPort ?: 0
    val running: Boolean get() = server != null
    val connected: List<String> get() = sessions.map { it.peer.name }
    /** The code to show, formatted, or null when pairing is closed. */
    val code: String? get() = pairing?.takeIf { it.until > System.currentTimeMillis() }?.let { LinkCrypto.showCode(it.code) }

    @Synchronized fun start(preferredPort: Int = PORT, bind: InetAddress? = null) {
        if (server != null) return
        fun listen(p: Int) = ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(bind, p), 8) }
        val s = try { listen(preferredPort) } catch (e: IOException) { listen(0) }
        server = s
        thread("av-remote-accept") {
            while (!s.isClosed) {
                val c = try { s.accept() } catch (e: IOException) { break }
                if (!isLocal(c.inetAddress) || !slots.tryAcquire()) { c.close(); continue }
                thread("av-remote-client") { try { serve(c) } catch (_: Exception) { } finally { c.close(); slots.release() } }
            }
        }
    }

    @Synchronized fun stop() {
        pairing = null
        server?.close(); server = null
        open.forEach { it.close() }
    }

    fun openPairing(minutes: Int = 3): String { pairing = Pairing(LinkCrypto.newCode(), System.currentTimeMillis() + minutes * 60_000L); return code!! }
    fun closePairing() { pairing = null }

    fun forget(peerId: String) { store.remove(peerId); sessions.filter { it.peer.id == peerId }.forEach { it.wire.close() }; onChange() }

    /** What the phone shows: names and times only. Call off the main thread. */
    fun publish(o: JSONObject) {
        state = o
        sessions.forEach { try { it.wire.write(JSONObject().put("state", o)) } catch (e: Exception) { it.wire.close() } }
    }

    private fun serve(c: Socket) {
        c.soTimeout = HANDSHAKE_MS; c.tcpNoDelay = true
        val w = Wire(c); open += w
        try {
            val first = w.read() ?: return
            when (first.optString("t")) {
                "pair" -> pair(w, first)
                "hello" -> session(c, w, first)
            }
        } catch (e: IOException) {
            // Wrong code, wrong key, garbage or a dropped connection: say nothing more and hang up.
        } finally { open -= w; w.close() }
    }

    private fun pair(w: Wire, first: JSONObject) {
        val p = pairing?.takeIf { it.until > System.currentTimeMillis() } ?: run { w.write(JSONObject().put("err", "closed")); return }
        val phonePub = first.bytes("pub", 60..200); val phoneId = first.optString("id")
        if (!ID.matches(phoneId)) return
        val mine = LinkCrypto.keyPair(); val pub = mine.public.encoded
        w.write(JSONObject().put("pub", LinkCrypto.b64(pub)).put("salt", LinkCrypto.b64(p.salt)).put("id", id).put("name", name))
        val key = LinkCrypto.pairKey(LinkCrypto.agree(mine, phonePub), p.codeKey, phonePub, pub, phoneId, id)
        val proof = (w.read() ?: return).bytes("mac", 32..32)
        // One guess at a time, five in all, and only for the code that's still on screen.
        val ok = synchronized(p) {
            if (pairing !== p || p.wrong >= MAX_WRONG) false
            else if (LinkCrypto.same(proof, LinkCrypto.hmac(key, "phone".toByteArray()))) { pairing = null; true }
            else { if (++p.wrong >= MAX_WRONG) pairing = null; false }
        }
        if (!ok) { w.write(JSONObject().put("err", "code")); onChange(); return }
        store.save(Peer(phoneId, cleanName(first.optString("name")).ifEmpty { "Phone" }, LinkCrypto.hmac(key, "stored".toByteArray())))
        w.write(JSONObject().put("mac", LinkCrypto.b64(LinkCrypto.hmac(key, "tv".toByteArray()))))
        onChange()
    }

    private fun session(c: Socket, w: Wire, first: JSONObject) {
        val peer = store.find(first.optString("id"))
        val np = first.bytes("n", 16..16); val nt = LinkCrypto.bytes(16)
        if (peer == null) { w.write(JSONObject().put("err", "unpaired")); return }
        w.write(JSONObject().put("n", LinkCrypto.b64(nt)).put("mac", LinkCrypto.b64(LinkCrypto.hmac(peer.key, "t".toByteArray(), np, nt))))
        if (!LinkCrypto.same((w.read() ?: return).bytes("mac", 32..32), LinkCrypto.hmac(peer.key, "p".toByteArray(), np, nt))) return
        w.seal(send = LinkCrypto.hmac(peer.key, "tv>phone".toByteArray(), np, nt), recv = LinkCrypto.hmac(peer.key, "phone>tv".toByteArray(), np, nt))
        val s = Session(peer, w)
        w.write(JSONObject().put("ok", true))
        sessions += s; onChange()
        try {
            c.soTimeout = IDLE_MS
            state?.let { w.write(JSONObject().put("state", it)) }
            var second = 0L; var n = 0
            while (true) {
                val m = w.read() ?: break
                if (m.has("ping")) { w.write(JSONObject().put("pong", true)); continue }
                val now = System.currentTimeMillis() / 1000
                if (now != second) { second = now; n = 0 }
                if (++n > MAX_PER_SECOND) continue
                RemoteCommand.parse(m.optString("c"))?.let(onCommand)
            }
        } finally { sessions -= s; onChange() }
    }

    companion object {
        const val PORT = 47815
        const val MAX_CONNECTIONS = 6
        const val MAX_WRONG = 5
        const val MAX_PER_SECOND = 30
        private const val HANDSHAKE_MS = 8_000
        const val IDLE_MS = 45_000
        internal val ID = Regex("[A-Za-z0-9-]{8,64}")

        /** Same-network addresses only. Tailscale and other VPN ranges (100.64/10) and the internet are refused. */
        fun isLocal(a: InetAddress): Boolean = a.isLoopbackAddress || a.isLinkLocalAddress ||
            (a is Inet4Address && a.isSiteLocalAddress) || (a !is Inet4Address && (a.address[0].toInt() and 0xfe) == 0xfc)
    }
}

/** The phone's side. Every call blocks, so use it off the main thread. */
object RemoteClient {
    class Link internal constructor(private val wire: Wire) : Closeable {
        fun send(c: String) = wire.write(JSONObject().put("c", c))
        fun ping() = wire.write(JSONObject().put("ping", true))
        /** Hands over each update until the TV hangs up. */
        fun listen(onState: (JSONObject) -> Unit) { while (true) { val m = wire.read() ?: return; m.optJSONObject("state")?.let(onState) } }
        override fun close() = wire.close()
    }

    private fun connect(host: String, port: Int): Socket {
        val a = try { InetAddress.getByName(host) } catch (e: Exception) { throw LinkError("Can't find $host on this network") }
        if (!RemoteServer.isLocal(a)) throw LinkError("Use the TV's home-network address, like 192.168.1.20")
        return Socket().apply {
            tcpNoDelay = true; soTimeout = 15_000
            try { connect(InetSocketAddress(a, port), 4_000) } catch (e: IOException) { close(); throw LinkError("The TV didn't answer. Open AudioVerse on it, and check both are on the same Wi-Fi.") }
        }
    }

    fun pair(host: String, port: Int, code: String, myId: String, myName: String): Peer {
        val typed = LinkCrypto.cleanCode(code)
        if (typed.length != 8) throw LinkError("The code has 8 letters and numbers")
        Wire(connect(host, port)).use { w ->
            val mine = LinkCrypto.keyPair(); val pub = mine.public.encoded
            w.write(JSONObject().put("t", "pair").put("pub", LinkCrypto.b64(pub)).put("id", myId).put("name", cleanName(myName)))
            val r = w.read() ?: throw LinkError("The TV hung up")
            if (r.has("err")) throw LinkError("The TV isn't showing a code. On the TV, choose Pair a phone.")
            val tvPub = r.bytes("pub", 60..200); val tvId = r.optString("id")
            if (!RemoteServer.ID.matches(tvId)) throw LinkError("Bad message")
            val key = LinkCrypto.pairKey(LinkCrypto.agree(mine, tvPub), LinkCrypto.stretch(typed, r.bytes("salt", 16..16)), pub, tvPub, myId, tvId)
            w.write(JSONObject().put("mac", LinkCrypto.b64(LinkCrypto.hmac(key, "phone".toByteArray()))))
            val e = w.read() ?: throw LinkError("The TV hung up")
            if (e.has("err")) throw LinkError("That code didn't match. Check the TV and try again.")
            if (!LinkCrypto.same(e.bytes("mac", 32..32), LinkCrypto.hmac(key, "tv".toByteArray()))) throw LinkError("The TV couldn't prove it knows the code, so nothing was paired.")
            return Peer(tvId, cleanName(r.optString("name")).ifEmpty { "TV" }, LinkCrypto.hmac(key, "stored".toByteArray()), host, port)
        }
    }

    fun open(host: String, port: Int, tv: Peer, myId: String): Link {
        val s = connect(host, port); val w = Wire(s)
        try {
            val np = LinkCrypto.bytes(16)
            w.write(JSONObject().put("t", "hello").put("id", myId).put("n", LinkCrypto.b64(np)))
            val r = w.read() ?: throw LinkError("The TV hung up")
            if (r.has("err")) throw LinkError("This phone isn't paired with that TV any more. Pair it again.")
            val nt = r.bytes("n", 16..16)
            if (!LinkCrypto.same(r.bytes("mac", 32..32), LinkCrypto.hmac(tv.key, "t".toByteArray(), np, nt))) throw LinkError("That isn't the TV you paired with")
            w.write(JSONObject().put("mac", LinkCrypto.b64(LinkCrypto.hmac(tv.key, "p".toByteArray(), np, nt))))
            w.seal(send = LinkCrypto.hmac(tv.key, "phone>tv".toByteArray(), np, nt), recv = LinkCrypto.hmac(tv.key, "tv>phone".toByteArray(), np, nt))
            if (w.read()?.optBoolean("ok") != true) throw LinkError("The TV hung up")
            s.soTimeout = RemoteServer.IDLE_MS
            return Link(w)
        } catch (e: Exception) { w.close(); throw e }
    }
}

private fun thread(name: String, body: () -> Unit) = Thread(body, name).apply { isDaemon = true; start() }
