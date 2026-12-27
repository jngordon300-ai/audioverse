package com.jaygordonai.audioverse.app.remote

import com.jaygordonai.audioverse.app.tv.TvAction
import com.jaygordonai.audioverse.app.tv.TvCmd
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Real sockets on this machine, both ends of the link. */
class RemoteLinkTest {
    private class Mem : PeerStore { val m = LinkedHashMap<String, Peer>(); override fun all() = m.values.toList(); override fun save(p: Peer) { m[p.id] = p }; override fun remove(id: String) { m.remove(id) } }
    private val tvStore = Mem(); private val got = LinkedBlockingQueue<RemoteCommand>()
    private val tv = RemoteServer("tv-00000001", "Living room", tvStore, { got += it }).apply { start(0, InetAddress.getByName("127.0.0.1")) }
    private val phone = "phone-0000001"
    @After fun done() = tv.stop()
    private fun pair(code: String = tv.openPairing(), id: String = phone) = RemoteClient.pair("127.0.0.1", tv.port, code, id, "My phone")
    private fun fails(f: () -> Unit): String { try { f() } catch (e: Exception) { return e.message ?: e.javaClass.simpleName }; throw AssertionError("should have failed") }

    @Test fun pairsThenControlsAndShowsState() {
        val p = pair()
        assertEquals("Living room", p.name); assertEquals("My phone", tvStore.find(phone)!!.name)
        assertArrayEquals(tvStore.find(phone)!!.key, p.key); assertNull("a code works once", tv.code)
        tv.publish(JSONObject().put("ch", "3.1 CBS"))
        val states = LinkedBlockingQueue<JSONObject>()
        RemoteClient.open("127.0.0.1", tv.port, p, phone).use { l ->
            Thread { runCatching { l.listen { states += it } } }.start()
            assertEquals("3.1 CBS", states.poll(5, TimeUnit.SECONDS)!!.getString("ch"))
            listOf("CH_UP", "nonsense", "N:3", "N:x", "VOL_UP").forEach(l::send); l.ping()
            assertEquals(RemoteCommand.Tv(TvCmd.Act(TvAction.CH_UP)), got.poll(5, TimeUnit.SECONDS))
            assertEquals(RemoteCommand.Tv(TvCmd.Num('3')), got.poll(5, TimeUnit.SECONDS))
            assertEquals(RemoteCommand.VolumeUp, got.poll(5, TimeUnit.SECONDS)); assertNull(got.poll(200, TimeUnit.MILLISECONDS))
            assertEquals(listOf("My phone"), tv.connected)
            tv.publish(JSONObject().put("ch", "6.1 ABC")); assertEquals("6.1 ABC", states.poll(5, TimeUnit.SECONDS)!!.getString("ch"))
            tv.forget(phone)
            assertTrue(fails { repeat(50) { l.send("OK"); Thread.sleep(20) } }.isNotEmpty())
        }
        assertTrue(fails { RemoteClient.open("127.0.0.1", tv.port, p, phone) }.contains("isn't paired"))
    }

    @Test fun codesAreLimited() {
        assertTrue(fails { pair("ABCDEFGH") }.contains("isn't showing a code"))
        val code = tv.openPairing(); val wrong = if (code.startsWith("A")) "BBBBBBBB" else "AAAAAAAA"
        repeat(RemoteServer.MAX_WRONG) { assertTrue(fails { pair(wrong) }.contains("didn't match")) }
        assertNull("five wrong codes close pairing", tv.code)
        assertTrue(fails { pair(code) }.contains("isn't showing a code")); assertTrue(tvStore.all().isEmpty())
        assertTrue(fails { pair("ABC") }.contains("8 letters"))
        assertEquals("typed any way", phone, run { pair(tv.openPairing().lowercase().replace("-", " ")); tvStore.all().single().id })
    }

    @Test fun strangersAndImpostorsAreRefused() {
        val p = pair()
        val bad = Peer(p.id, p.name, ByteArray(32), p.host, p.port)
        assertTrue(fails { RemoteClient.open("127.0.0.1", tv.port, bad, phone) }.contains("isn't the TV"))
        assertTrue(fails { RemoteClient.open("127.0.0.1", tv.port, p, "stranger-0001") }.contains("isn't paired"))
        // A fake phone that knows the ID but not the key gets no session.
        Socket("127.0.0.1", tv.port).use { s ->
            val w = Wire(s); w.write(JSONObject().put("t", "hello").put("id", phone).put("n", LinkCrypto.b64(ByteArray(16)))); w.read()
            w.write(JSONObject().put("mac", LinkCrypto.b64(ByteArray(32)))); assertNull(w.read())
        }
        assertTrue(tv.connected.isEmpty())
    }

    @Test fun webPagesAndGarbageGetNothing() {
        fun raw(b: ByteArray): Int = Socket("127.0.0.1", tv.port).use { s -> s.soTimeout = 5_000; s.getOutputStream().write(b); s.getOutputStream().flush(); try { s.getInputStream().read() } catch (e: java.io.IOException) { -1 } }
        assertEquals(-1, raw("POST / HTTP/1.1\r\nHost: x\r\n\r\n{\"c\":\"OK\"}\n".toByteArray()))
        assertEquals(-1, raw(ByteArray(Wire.MAX + 10) { 'A'.code.toByte() }))
        assertEquals(-1, raw((LinkCrypto.b64("{\"c\":\"OK\"}".toByteArray()) + "\n").toByteArray()))
        assertTrue(got.isEmpty()); pair() // and it still works
    }

    /** Records a real session, then plays the phone's side back at the TV, and alters one in flight. */
    @Test fun recordedOrAlteredMessagesDoNothing() {
        val p = pair(); val tape = java.io.ByteArrayOutputStream(); var flip = false
        val proxy = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!proxy.isClosed) { val a = try { proxy.accept() } catch (e: Exception) { return@Thread }; val b = Socket("127.0.0.1", tv.port)
                Thread { runCatching { b.getInputStream().copyTo(a.getOutputStream()) }; a.close() }.start()
                Thread { runCatching { val buf = ByteArray(4096); while (true) { val n = a.getInputStream().read(buf); if (n < 0) break
                    synchronized(tape) { tape.write(buf, 0, n) }; if (flip) buf[3] = if (buf[3] == 'A'.code.toByte()) 'B'.code.toByte() else 'A'.code.toByte(); b.getOutputStream().write(buf, 0, n) } }; b.close() }.start() }
        }.start()
        RemoteClient.open("127.0.0.1", proxy.localPort, p, phone).use { l ->
            l.send("GUIDE"); assertNotNull(got.poll(5, TimeUnit.SECONDS))
            flip = true; l.send("OK"); assertNull("altered", got.poll(500, TimeUnit.MILLISECONDS))
        }
        val text = synchronized(tape) { tape.toString("UTF-8") }
        assertFalse(text.contains("GUIDE") || text.contains(LinkCrypto.b64("GUIDE".toByteArray())))
        Socket("127.0.0.1", tv.port).use { s -> s.getOutputStream().write(text.toByteArray()); s.getOutputStream().flush(); assertNull("replayed", got.poll(700, TimeUnit.MILLISECONDS)) }
        proxy.close()
    }

    @Test fun onlyHomeNetworkAddresses() {
        fun ok(a: String) = RemoteServer.isLocal(InetAddress.getByName(a))
        listOf("192.168.1.20", "10.0.0.4", "172.16.9.1", "169.254.1.1", "127.0.0.1", "fe80::1", "fd12::1").forEach { assertTrue(it, ok(it)) }
        listOf("8.8.8.8", "100.100.1.1", "172.32.0.1", "2607:f8b0::1").forEach { assertFalse(it, ok(it)) }
        assertTrue(fails { RemoteClient.pair("8.8.8.8", 1, "ABCDEFGH", phone, "x") }.contains("home-network"))
    }

    @Test fun stoppingHangsUpAndConnectionsAreCapped() {
        val idle = List(RemoteServer.MAX_CONNECTIONS) { Socket("127.0.0.1", tv.port) }
        Thread.sleep(200)
        assertTrue("no room", Socket("127.0.0.1", tv.port).use { s -> s.soTimeout = 3_000; try { s.getInputStream().read() == -1 } catch (e: java.net.SocketTimeoutException) { false } catch (e: java.io.IOException) { true } })
        idle.forEach { it.close() }; Thread.sleep(300)
        val p = pair(); val l = RemoteClient.open("127.0.0.1", tv.port, p, phone); val port = tv.port
        tv.stop(); assertFalse(tv.running)
        assertTrue(fails { repeat(50) { l.send("OK"); Thread.sleep(20) } }.isNotEmpty())
        assertTrue(fails { RemoteClient.open("127.0.0.1", port, p, phone) }.contains("didn't answer"))
    }
}
