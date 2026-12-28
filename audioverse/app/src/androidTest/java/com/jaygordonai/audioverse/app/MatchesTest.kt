package com.jaygordonai.audioverse.app

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jaygordonai.audioverse.app.player.Screen
import com.jaygordonai.audioverse.app.ringside.RingsideViewModel
import com.jaygordonai.audioverse.app.ringside.RsSource
import com.jaygordonai.audioverse.app.tv.TvMode
import com.jaygordonai.audioverse.app.ui.TabCards
import com.jaygordonai.audioverse.app.video.VideoEditorViewModel
import com.jaygordonai.audioverse.app.video.WatchResume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

/** Ringside matches on the emulator: review, link, play, bookmark, resume. Invented people and a test-pattern video. */
@RunWith(AndroidJUnit4::class)
class MatchesTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val ctx = ins.targetContext
    private var state: () -> String = { "" }
    private fun <T> main(f: () -> T): T { var r: T? = null; ins.runOnMainSync { r = f() }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun until(what: String, ms: Long = 20_000, f: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + ms
        while (!f()) { if (SystemClock.uptimeMillis() > end) { shot("m-failed"); throw AssertionError("Timed out: $what [${state()}]") }; SystemClock.sleep(80) }
        Log.i("AV_GATE", "Matches ok: $what")
    }
    private fun shot(name: String) {
        SystemClock.sleep(700)
        val b = ins.uiAutomation.takeScreenshot() ?: return
        val w = if (b.width > b.height) 860 else 430; val o = ByteArrayOutputStream()
        Bitmap.createScaledBitmap(b.copy(Bitmap.Config.ARGB_8888, false), w, w * b.height / b.width, true).compress(Bitmap.CompressFormat.JPEG, 45, o)
        Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP).chunked(3500).forEachIndexed { i, c -> Log.i("AV_SHOT", "SHOT $name $i $c") }
    }
    private fun said(n: AccessibilityNodeInfo) = listOfNotNull(n.text?.toString(), n.contentDescription?.toString())
    private fun find(n: AccessibilityNodeInfo, label: String, exact: Boolean): AccessibilityNodeInfo? {
        if (n.isVisibleToUser && said(n).any { if (exact) it == label else it.startsWith(label) }) return n
        for (i in 0 until n.childCount) n.getChild(i)?.let { c -> find(c, label, exact)?.let { return it } }
        return null
    }
    private fun dump(n: AccessibilityNodeInfo, o: StringBuilder = StringBuilder()): StringBuilder { said(n).forEach { o.append(it.take(40)).append(" | ") }; for (i in 0 until n.childCount) n.getChild(i)?.let { dump(it, o) }; return o }
    private fun shell(c: String) { ins.uiAutomation.executeShellCommand(c).use { java.io.FileInputStream(it.fileDescriptor).readBytes() } }
    private fun scroll(from: Int, to: Int) { val d = ctx.resources.displayMetrics; val x = d.widthPixels / 2; shell("input swipe $x ${d.heightPixels * from / 10} $x ${d.heightPixels * to / 10} 300"); SystemClock.sleep(600) }
    /** What's on screen now: the cached copy can be behind. */
    private fun root(): AccessibilityNodeInfo? { if (android.os.Build.VERSION.SDK_INT >= 34) ins.uiAutomation.clearCache(); return ins.uiAutomation.rootInActiveWindow }
    private fun seen(label: String) = root()?.let { find(it, label, false) } != null
    /** A real touch on what's on screen, scrolling down to it if needed. */
    private fun tap(label: String, exact: Boolean = false) {
        val end = SystemClock.uptimeMillis() + 15_000; var tries = 0; val d = ctx.resources.displayMetrics
        while (SystemClock.uptimeMillis() < end) {
            val b = android.graphics.Rect(); val all = android.graphics.Rect(); root()?.let { r -> r.getBoundsInScreen(all); find(r, label, exact)?.getBoundsInScreen(b) }
            if (b.height() > 8 && b.centerY() in 1 until all.bottom) { shell("input tap ${b.centerX()} ${b.centerY()}"); SystemClock.sleep(700); return }
            if (++tries % 4 == 0) { val x = d.widthPixels / 2; shell("input swipe $x ${d.heightPixels * 7 / 10} $x ${d.heightPixels * 4 / 10} 300") }
            SystemClock.sleep(300)
        }
        shot("m-failed"); throw AssertionError("Nothing to press called $label [${state()}] on screen: ${root()?.let { dump(it).take(900) }}")
    }

    @Test fun reviewLinkPlayBookmarkResume() {
        listOf("android.permission.POST_NOTIFICATIONS", "android.permission.READ_MEDIA_AUDIO", "android.permission.NEARBY_WIFI_DEVICES").forEach { try { ins.uiAutomation.grantRuntimePermission(ctx.packageName, it) } catch (_: Exception) { } }
        TvMode.set(ctx, TvMode.Setting.OFF); Screen.entries.forEach { TabCards.markSeen(ctx, it) }   // no first-time cards in the way
        val file = File(ctx.filesDir, "ringside/ringside.json").apply { parentFile!!.mkdirs(); delete() }
        file.writeText("""{"version":"1","people":[{"id":"P1","name":"Ana Moné","alias":""},{"id":"P2","name":"Bea Stone","alias":""},{"id":"P3","name":"Ivy","alias":""}],
            "videos":[{"id":"V1","name":"Ana Mone vs Bea Stone","date":"Date unresolved","show":"Test Show","type":"Full match","platform":"YouTube","url":"https://www.youtube.com/watch?v=AAAAAAAAAAA","min":1}]}""")
        val v = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply { put(MediaStore.Video.Media.DISPLAY_NAME, "av_match_test.mp4"); put(MediaStore.Video.Media.MIME_TYPE, "video/mp4") })!!
        ctx.contentResolver.openOutputStream(v)!!.use { o -> ins.context.assets.open("test_match.mp4").use { it.copyTo(o) } }
        val name = "2024-01-01 - Ana Moné vs Bea Stone ｜ Test Show 1⧸1 [Some Channel].mp4"
        val act = ins.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            val video = main { ViewModelProvider(act)[VideoEditorViewModel::class.java] }; val ring = main { ViewModelProvider(act)[RingsideViewModel::class.java] }
            fun at() = main { video.player.currentPosition }
            fun mine() = ring.ui.value.user.files
            state = { "open=${ring.ui.value.open} library=${ring.ui.value.library.size} files=${mine().values} at=${at()} playing=${main { video.player.isPlaying }} msg=${video.ui.value.message}" }
            until("catalog opens") { ring.ui.value.catalog.people.size == 3 }
            tap("Video", exact = true); SystemClock.sleep(1000)
            tap("Ringside", exact = true); SystemClock.sleep(500)
            fun library(uri: String, where: String) = main { ring.setLibrary(listOf(RsSource(uri, name, where), RsSource("content://x/2", "2023-02-02 - Ivy vs Ana Moné [Clips].mp4", "Test drive"), RsSource("content://x/3", "2022-02-02 - Somebody vs Nobody [Bea Stone].mp4", "Test drive"))) }
            library(v.toString(), "Test drive"); until("names are found; nothing is linked") { ring.ui.value.hits.size == 2 && mine().isEmpty() }
            tap("Matches", exact = true); tap("To review"); shot("m-review"); tap("Ana Moné"); shot("m-dialog"); tap("Link 2"); until("ticked matches are linked") { mine().size == 2 && mine().values.all { it.people == setOf("P1") } }
            tap("Linked", exact = true); tap("Ana Moné vs Bea Stone"); until("the match page opens") { seen("+ Add a time") || seen("People in this match") }; shot("m-match")
            tap("✓ Yes"); until("the other person is linked from the page") { mine().values.any { it.people == setOf("P1", "P2") } }
            tap("▶ Play", exact = true); until("it plays") { at() > 1_000 }
            main { video.seekTo(20_000) }; until("moves on") { at() > 20_500 }; tap("+ Bookmark"); until("the moment is saved") { mine().values.flatMap { it.marks }.singleOrNull()?.let { it.ms in 20_000..40_000 } == true }; shot("m-watch")
            assertTrue("and it keeps playing", main { video.player.isPlaying })
            tap("Ringside ›"); until("back on the match page") { seen("People in this match") }; assertTrue(!main { video.player.isPlaying })
            val left = WatchResume.get(ctx, v.toString())!!.pos; assertTrue("place saved: $left", left > 20_000); shot("m-resume")
            tap("▶ Resume at"); until("resume continues there") { at() in left..left + 15_000 && main { video.player.isPlaying } }
            tap("Ringside ›"); tap("From the start"); until("from the start") { at() in 200..12_000 && main { video.player.isPlaying } }
            tap("▶ 0:2"); until("a bookmark jumps") { at() > 19_900 }
            main { video.seekTo(55_000) }; until("watched to the end") { WatchResume.get(ctx, v.toString())?.done == true }
            tap("Ringside ›"); until("says so") { seen("✓ Watched") }
            // The file moves to another drive: same name, new address.
            library("content://moved/9", "Other drive"); until("links and bookmarks follow the file") { seen("From") && seen("Other drive") }; scroll(7, 3); until("its bookmark too") { seen("▶ 0:2") }; shot("m-moved"); scroll(3, 8)
            // Back goes the way you came.
            tap("Ana Moné", exact = true); until("the person's page lists both") { seen("Matches you have (2)") }; shot("m-person")
            ins.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); until("Back returns to the match") { ring.ui.value.open?.startsWith("F:") == true }
            ins.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK); until("then to the list") { ring.ui.value.open == null }
            assertEquals(2, mine().size); until("all of it is on disk") { file.readText().let { "\"ms\"" in it && "content://" !in it } }
            Log.i("AV_GATE", "MATCHES GATE PASSED")
        } finally { main { act.finish() }; ctx.contentResolver.delete(v, null, null); file.delete(); TvMode.set(ctx, TvMode.Setting.AUTO); ctx.getSharedPreferences("audioverse_tab_cards", 0).edit().clear().commit() }
    }
}
