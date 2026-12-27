package com.jaygordonai.audioverse.app

import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.view.KeyEvent
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jaygordonai.audioverse.app.iptv.IptvViewModel
import com.jaygordonai.audioverse.app.remote.RemoteClient
import com.jaygordonai.audioverse.app.remote.RemoteHub
import com.jaygordonai.audioverse.app.remote.RemoteServer
import com.jaygordonai.audioverse.app.remote.TvNow
import com.jaygordonai.audioverse.app.tv.TvMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * TV Mode on the emulator, driven by real key events and by the phone link. Channels are test tones and
 * invented programmes served from this device; nothing comes from the internet.
 */
@RunWith(AndroidJUnit4::class)
class TvModeTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ctx = ins.targetContext
    private var state: () -> String = { "" }

    private fun say(s: String) { Log.i("AV_GATE", s) }
    private fun <T> main(f: () -> T): T { var r: T? = null; ins.runOnMainSync { r = f() }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun until(what: String, ms: Long = 20_000, f: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + ms
        while (!f()) { if (SystemClock.uptimeMillis() > end) { val at = state(); shot("failed"); throw AssertionError("Timed out: $what [$at]") }; SystemClock.sleep(80) }
        say("TV ok: $what")
    }
    private fun key(vararg k: Int) = k.forEach { ins.sendKeyDownUpSync(it); SystemClock.sleep(60) }

    /** Small JPEG in the log, so the layout can be looked at without downloading anything. */
    private fun shot(name: String) {
        SystemClock.sleep(700)
        val b = ins.uiAutomation.takeScreenshot() ?: return
        val w = if (b.width > b.height) 860 else 430; val o = ByteArrayOutputStream()
        Bitmap.createScaledBitmap(b.copy(Bitmap.Config.ARGB_8888, false), w, w * b.height / b.width, true).compress(Bitmap.CompressFormat.JPEG, 45, o)
        Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP).chunked(3500).forEachIndexed { i, c -> Log.i("AV_SHOT", "SHOT $name $i $c") }
    }

    private fun serve(files: Map<String, Pair<String, ByteArray>>): ServerSocket {
        val s = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!s.isClosed) { val c = try { s.accept() } catch (e: Exception) { return@Thread }
                Thread { try { c.use {
                    val r = c.getInputStream().bufferedReader(); val path = r.readLine()?.split(' ')?.getOrNull(1) ?: return@use
                    while (!r.readLine().isNullOrEmpty()) Unit
                    val f = files[path.substringBefore('?')]
                    val out = c.getOutputStream()
                    if (f == null) out.write("HTTP/1.1 404 No\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    else { out.write("HTTP/1.1 200 OK\r\nContent-Type: ${f.first}\r\nContent-Length: ${f.second.size}\r\nConnection: close\r\n\r\n".toByteArray()); out.write(f.second) }
                    out.flush()
                } } catch (_: Exception) { } }.start() }
        }.start()
        return s
    }

    @Test fun remoteGuideNumbersLastAndPhoneLink() {
        listOf("android.permission.POST_NOTIFICATIONS", "android.permission.READ_MEDIA_AUDIO", "android.permission.NEARBY_WIFI_DEVICES").forEach { try { ins.uiAutomation.grantRuntimePermission(ctx.packageName, it) } catch (_: Exception) { } }
        TvMode.set(ctx, TvMode.Setting.ON)
        shell("wm size 1920x1080"); shell("wm density 320")   // a 1080p TV, as an Onn reports it
        try { tvMode() } finally { shell("wm size reset"); shell("wm density reset"); TvMode.set(ctx, TvMode.Setting.AUTO) }
    }
    private fun shell(c: String) { ins.uiAutomation.executeShellCommand(c).use { java.io.FileInputStream(it.fileDescriptor).readBytes() }; SystemClock.sleep(400) }
    /** Compose screens don't answer Android's own text search, so look through what's on screen. */
    private fun find(n: android.view.accessibility.AccessibilityNodeInfo, label: String): android.view.accessibility.AccessibilityNodeInfo? {
        if (n.text?.toString()?.startsWith(label) == true) return n
        for (i in 0 until n.childCount) n.getChild(i)?.let { c -> find(c, label)?.let { return it } }
        return null
    }
    /** Presses something on screen by its label. */
    private fun tap(label: String) {
        val end = SystemClock.uptimeMillis() + 8_000
        while (SystemClock.uptimeMillis() < end) {
            var n = ins.uiAutomation.rootInActiveWindow?.let { find(it, label) }
            while (n != null && !n.isClickable) n = n.parent
            if (n?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true) { SystemClock.sleep(500); return }
            SystemClock.sleep(200)
        }
        shot("failed"); throw AssertionError("Nothing to press called $label")
    }

    private fun tvMode() {
        val tone = ins.context.assets.open("tone_16_44k.mp3").use { it.readBytes() }
        val names = listOf("3.1" to "Harbor One", "3.2" to "Harbor Movies", "10.1" to "City News", "29.1" to "Sports Lane", "57" to "Music Box")
        val t = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US); val half = System.currentTimeMillis() / 1_800_000L * 1_800_000L
        val guide = "<tv>" + names.withIndex().joinToString("") { (i, n) ->
            if (i == 4) "" else (0 until 8).joinToString("") { k -> val a = half + (k * (30 + 15 * i) - 15) * 60_000L; val b = a + (30 + 15 * i) * 60_000L
                "<programme channel=\"c$i\" start=\"${t.format(Date(a))}\" stop=\"${t.format(Date(b))}\"><title>${n.second} show ${k + 1}</title></programme>" }
        } + "</tv>"
        val files = names.indices.associate { "/c$it.mp3" to ("audio/mpeg" to tone) } + ("/guide.xml" to ("text/xml" to guide.toByteArray()))
        val web = serve(files); val base = "http://127.0.0.1:${web.localPort}"
        val m3u = "#EXTM3U\n" + names.withIndex().joinToString("") { (i, n) -> "#EXTINF:-1 tvg-id=\"c$i\" tvg-chno=\"${n.first}\" group-title=\"Local\",${n.second}\n$base/c$i.mp3\n" } + "#EXTINF:-1 tvg-chno=\"99\",Broken\n$base/none.mp3\n"

        val act = ins.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val vm = main { ViewModelProvider(act)[IptvViewModel::class.java] }
        fun on(): String? = vm.ui.value.playing?.number
        fun heard(): Boolean = vm.ui.value.isPlaying
        state = { vm.ui.value.let { u -> "on=${u.playing?.number} src=${u.playingSource == u.selectedId} playing=${u.isPlaying} buffering=${u.buffering} err=${u.playError} notice=${u.notice} rows=${vm.guide.value.rows.size} phone=${RemoteHub.ui.value.copy(phones = emptyList())}" } }
        ins.setInTouchMode(false)   // as on a TV: otherwise Android spends the first arrow press leaving touch mode
        main { vm.importText(m3u, "Test channels") }
        until("list loaded") { vm.ui.value.total == 6 }
        main { vm.setGuide(vm.ui.value.selectedId!!, "$base/guide.xml"); vm.loadAllGuide(force = true) }
        until("guide loaded for the list") { vm.guide.value.sections.firstOrNull()?.programs?.size == 4 && vm.guide.value.rows.size == 6 }
        shot("guide-empty")

        // Guide: moving never tunes; OK watches.
        key(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT); assertEquals(null, on())
        key(KeyEvent.KEYCODE_DPAD_CENTER); until("OK in the guide plays 3.2") { on() == "3.2" && heard() }; shot("info")
        // Number with a dot, then Last both ways.
        key(KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_PERIOD, KeyEvent.KEYCODE_1); shot("number"); until("typing 29.1 tunes it by itself") { on() == "29.1" && heard() }
        key(KeyEvent.KEYCODE_LAST_CHANNEL); until("Last goes to 3.2") { on() == "3.2" && heard() }
        key(KeyEvent.KEYCODE_DPAD_LEFT); until("◀ goes back to 29.1") { on() == "29.1" && heard() }
        // A channel that fails: says so, and never becomes Last.
        key(KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_DPAD_CENTER); until("a dead channel reports an error") { on() == "99" && vm.ui.value.playError?.startsWith("Can't play") == true }; shot("error")
        key(KeyEvent.KEYCODE_LAST_CHANNEL); until("Last skips the dead channel") { on() == "29.1" && heard() }
        // Surfing: ten quick presses end on one channel.
        key(KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_ENTER); until("101 means 10.1") { on() == "10.1" && heard() }
        repeat(10) { ins.sendKeyDownUpSync(KeyEvent.KEYCODE_CHANNEL_UP) }; until("ten fast CH+ settle on the right channel") { on() == "3.1" && heard() }
        // Guide over the picture, chips, Back one layer at a time.
        key(KeyEvent.KEYCODE_GUIDE); shot("guide-playing"); assertEquals("the guide doesn't change the channel", "3.1", on())
        // Settings with arrows alone: up to the chips, left to the last one, OK.
        key(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT); SystemClock.sleep(500); shot("chips"); key(KeyEvent.KEYCODE_DPAD_CENTER); SystemClock.sleep(600)
        fun step(k: Int) { key(k); SystemClock.sleep(250) }
        repeat(if (TvMode.isTvDevice(ctx)) 4 else 5) { step(KeyEvent.KEYCODE_DPAD_DOWN) }; step(KeyEvent.KEYCODE_DPAD_CENTER)
        until("arrows alone turn the phone link on") { RemoteHub.ui.value.listening }; SystemClock.sleep(500)
        step(KeyEvent.KEYCODE_DPAD_DOWN); step(KeyEvent.KEYCODE_DPAD_CENTER)
        until("and show a pairing code") { RemoteHub.ui.value.code != null }; shot("settings-on-tv")
        key(KeyEvent.KEYCODE_BACK); until("closing settings hides the code") { RemoteHub.ui.value.code == null }; assertEquals("3.1", on())
        main { RemoteHub.setHosting(false) }; until("off again") { !RemoteHub.ui.value.listening }
        key(KeyEvent.KEYCODE_BACK); assertEquals("3.1", on())
        key(KeyEvent.KEYCODE_BOOKMARK); until("favorite") { vm.ui.value.favorites.size == 1 }

        // Phone link, over this device's own network address.
        main { RemoteHub.setHosting(true) }
        until("listening on the home network") { RemoteHub.ui.value.listening }
        val at = RemoteHub.ui.value.address!!; val host = at.substringBefore(':'); val port = at.substringAfter(':', "").toIntOrNull() ?: RemoteServer.PORT
        assertTrue(try { RemoteClient.pair(host, port, "ABCDEFGH", "test-phone-01", "Test phone"); false } catch (e: Exception) { true })
        main { RemoteHub.showCode() }; until("code shown") { RemoteHub.ui.value.code != null }
        val tv = RemoteClient.pair(host, port, RemoteHub.ui.value.code!!, "test-phone-01", "Test phone")
        until("paired once; the code is gone") { RemoteHub.ui.value.phones.size == 1 && RemoteHub.ui.value.code == null }
        val seen = java.util.concurrent.atomic.AtomicReference<TvNow?>()
        RemoteClient.open(host, port, tv, "test-phone-01").use { l ->
            Thread { try { l.listen { seen.set(TvNow.from(it)) } } catch (_: Exception) { } }.start()
            until("phone sees the channel and programme") { seen.get()?.let { it.on && it.channel.startsWith("3.1") && it.now.startsWith("Harbor One show") } == true }
            l.send("CH_UP"); until("phone changes the channel") { on() == "3.2" && heard() }
            "57".forEach { l.send("N:$it") }; l.send("OK"); until("phone types a number") { on() == "57" && heard() && seen.get()?.channel?.contains("Music Box") == true }
            main { RemoteHub.forgetPhone("test-phone-01") }
            until("removing the phone hangs up") { try { l.ping(); false } catch (e: Exception) { true } }
        }
        main { RemoteHub.setHosting(false) }; until("port closed") { !RemoteHub.ui.value.listening && try { java.net.Socket(host, port).close(); false } catch (e: Exception) { true } }

        // Leaving TV Mode gives the keys back to the app.
        key(KeyEvent.KEYCODE_BACK); key(KeyEvent.KEYCODE_BACK); until("Back leaves TV Mode") { main { com.jaygordonai.audioverse.app.tv.TvInput.handler == null } }; shot("tv-tab-on-tv")
        // The same app on a phone: the settings, then the phone as a remote (linked to this same device).
        shell("wm size reset"); shell("wm density reset"); TvMode.set(ctx, TvMode.Setting.AUTO); SystemClock.sleep(1500); shot("tv-tab")
        main { RemoteHub.setHosting(true) }; until("listening again") { RemoteHub.ui.value.listening }
        tap("Got it"); tap("TV Mode"); tap("Pair a phone"); shot("settings")
        val code = RemoteHub.ui.value.code!!; main { RemoteHub.pair(host, port, code) }
        until("app pairs through its own screens' code") { RemoteHub.ui.value.linkedTo != null }
        tap("Control a TV from this phone"); until("remote connects by itself") { RemoteHub.ui.value.linkedTo != null }
        main { RemoteHub.publish(org.json.JSONObject().put("on", true).put("ch", "3.1  Harbor One").put("src", "Test channels").put("now", "Harbor One show 2").put("next", "2:15 PM  Harbor One show 3").put("play", true)) }
        until("remote shows the programme") { RemoteHub.ui.value.tv?.now == "Harbor One show 2" }; shot("remote")
        tap("Close"); until("closing the remote disconnects") { RemoteHub.ui.value.linkedTo == null }
        main { RemoteHub.setHosting(false); RemoteHub.ui.value.phones.forEach { RemoteHub.forgetPhone(it.first) }; RemoteHub.ui.value.tvs.forEach { RemoteHub.forgetTv(it.first) } }
        main { vm.stop(); act.finish() }; web.close()
        say("TV MODE GATE PASSED")
    }
}
