package com.jaygordonai.audioverse.app.tv

import android.view.KeyEvent
import com.jaygordonai.audioverse.app.iptv.IptvChannel
import com.jaygordonai.audioverse.app.iptv.M3uParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class TvControlTest {
    private class Ctx(override val playing: Boolean = true, override val rows: Int = 20, override val playingRow: Int = 4, override val hasChips: Boolean = true, override val onSettings: Boolean = false) : TvContext {
        override fun cols(row: Int) = if (row == 7) 0 else 5
        override fun nowCol(row: Int) = 1
    }
    private fun a(x: TvAction) = TvCmd.Act(x)
    /** Presses keys one after another; returns the end state and everything that was asked for. */
    private fun press(start: TvState, vararg k: Any, c: TvContext = Ctx()): Pair<TvState, List<TvEffect>> {
        var s = start; val out = ArrayList<TvEffect>()
        k.forEach { x -> val (n, e) = TvRules.reduce(s, when (x) { is TvAction -> a(x); is Char -> TvCmd.Num(x); else -> x as TvCmd }, c); s = n; e?.let(out::add) }
        return s to out
    }

    @Test fun arrowsOkAndBackReachEverything() {
        assertEquals(TvState(TvLayer.INFO) to listOf(TvEffect.Step(1), TvEffect.Step(-1)), press(TvState(), TvAction.UP, TvAction.DOWN))
        assertEquals(listOf(TvEffect.Last), press(TvState(), TvAction.LEFT).second)
        assertEquals(TvLayer.INFO, press(TvState(), TvAction.RIGHT).first.layer)
        assertEquals(listOf(TvEffect.Favorite(null)), press(TvState(), TvAction.RIGHT, TvAction.RIGHT).second)
        val (g, e) = press(TvState(), TvAction.OK, TvAction.OK)
        assertEquals(TvState(TvLayer.GUIDE, 4, 1), g); assertTrue(e.isEmpty())
        assertEquals(listOf(TvEffect.NextSource(1)), press(g.copy(row = 0), TvAction.UP, TvAction.RIGHT).second)
        assertEquals(listOf(TvEffect.Settings), press(g.copy(row = 0), TvAction.UP, TvAction.OK, c = Ctx(onSettings = true)).second)
        assertEquals("only from the top row", listOf(TvEffect.PlayRow(2)), press(g.copy(row = 2), TvAction.OK, c = Ctx(onSettings = true)).second)
        assertEquals("reachable with no channels at all", listOf(TvEffect.Settings), press(TvState(TvLayer.GUIDE), TvAction.UP, TvAction.OK, c = Ctx(rows = 0, playingRow = 0, onSettings = true)).second)
    }

    @Test fun backClosesOneLayerAtATime() {
        val g = TvState(TvLayer.GUIDE, 3, 1)
        assertEquals(TvState(TvLayer.WATCH, 3, 1) to emptyList<TvEffect>(), press(g, TvAction.BACK))
        assertEquals(listOf(TvEffect.Exit), press(g, TvAction.BACK, TvAction.BACK).second)
        assertEquals(TvLayer.WATCH, press(TvState(TvLayer.INFO), TvAction.BACK).first.layer)
        assertEquals("nothing playing: the guide is the last layer", listOf(TvEffect.Exit), press(g, TvAction.BACK, c = Ctx(playing = false)).second)
    }

    @Test fun movingInTheGuideNeverTunes() {
        val moves = arrayOf<Any>(TvAction.UP, TvAction.DOWN, TvAction.LEFT, TvAction.RIGHT, TvAction.CH_UP, TvAction.CH_DOWN, TvAction.DOWN, '7', TvCmd.NumberDone, TvAction.CH_DOWN, TvAction.CH_DOWN, TvAction.CH_DOWN)
        val (s, e) = press(TvState(TvLayer.GUIDE, 4, 1), *moves)
        assertEquals(listOf(TvEffect.FindNumber("7")), e); assertEquals("stops at the end", 19, s.row)
        assertEquals(listOf(TvEffect.PlayRow(19)), press(s, TvAction.OK).second)
        assertEquals("an empty guide is safe", TvState(TvLayer.GUIDE, 0, 0) to emptyList<TvEffect>(), press(TvState(TvLayer.GUIDE), TvAction.DOWN, TvAction.RIGHT, TvAction.OK, c = Ctx(rows = 0, playingRow = 0)))
        assertEquals("a row with no programs", 0, press(TvState(TvLayer.GUIDE, 7, 0), TvAction.RIGHT, TvAction.RIGHT).first.col)
    }

    @Test fun numbers() {
        assertEquals(TvEffect.PlayNumber("3.1"), press(TvState(), '3', '.', '1', TvAction.OK).second.single())
        assertEquals("a second dot and a leading dot are ignored", TvEffect.PlayNumber("3.1"), press(TvState(), '.', '3', '.', '.', '1', TvCmd.NumberDone).second.single())
        assertEquals("Back cancels only the number", TvState() to emptyList<TvEffect>(), press(TvState(), '3', '1', TvAction.BACK))
        assertEquals("moving on drops the number", listOf(TvEffect.Step(1)), press(TvState(), '3', TvAction.CH_UP).second)
        assertEquals(TvRules.MAX_DIGITS, press(TvState(), *Array(12) { '9' }).first.digits.length)
        assertTrue(press(TvState(), TvCmd.NumberDone).second.isEmpty())
    }

    private fun ch(i: Int, n: String?) = IptvChannel(i, "C$i", "http://x/$i", "G", number = n)
    @Test fun findsNumbers() {
        val l = listOf(ch(0, "3.1"), ch(1, "3.2"), ch(2, "29.1"), ch(3, "10.1"), ch(4, null), ch(5, "3"), ch(6, "029-2"))
        fun f(s: String) = ChannelNumbers.find(l, s)?.index
        assertEquals(0, f("3.1")); assertEquals(2, f("29.1")); assertEquals("exact first", 5, f("3")); assertEquals("no dot on the remote", 3, f("101")); assertEquals("first sub-channel", 2, f("29"))
        assertEquals("no number: place in the list", 4, f("5")); assertEquals("written 029-2", 6, f("29.2")); assertNull(f("99")); assertNull(f("3.9")); assertNull(f(""))
        assertEquals("duplicates: the first", 0, ChannelNumbers.find(listOf(ch(0, "7"), ch(1, "7")), "7")!!.index)
        assertEquals("704", M3uParser.parse(sequenceOf("#EXTINF:-1 tvg-chno=\"704\",A", "http://a/1", "#EXTINF:-1 tvg-chno=\"<b>\",B", "http://a/2")).channels[0].number)
        assertNull(M3uParser.parse(sequenceOf("#EXTINF:-1 tvg-chno=\"<b>\",B", "http://a/2")).channels[0].number)
    }

    @Test fun lastGoesBetweenTwoChannelsThatWorked() {
        val a = TunedRef(1, "a", "A"); val b = TunedRef(2, "b", "B"); val bad = TunedRef(1, "x", "X")
        var h = TuneHistory().played(a); assertNull(h.last(a))
        h = h.played(b); assertEquals(a, h.last(b))
        h = h.played(a); assertEquals(b, h.last(a)); h = h.played(b); assertEquals(a, h.last(b))
        assertEquals("X failed: go back to what was working", b, h.last(bad)); assertEquals("and history is unchanged", a, h.last(b))
        assertEquals("a reconnect isn't a change", h, h.played(b))
    }

    @Test fun heldKeys() {
        val r = TvKeys.Repeat(100); val up = a(TvAction.UP); val okKey = a(TvAction.OK)
        assertTrue(r.allow(up, 0, 0)); assertFalse(r.allow(up, 1, 50)); assertTrue(r.allow(up, 2, 100)); assertFalse(r.allow(up, 3, 150))
        assertTrue(r.allow(okKey, 0, 1000)); assertFalse(r.allow(okKey, 9, 9000)); assertFalse(r.allow(TvCmd.Num('3'), 1, 9999))
        assertEquals(TvCmd.Num('7'), TvKeys.command(KeyEvent.KEYCODE_7)); assertEquals(TvCmd.Num('0'), TvKeys.command(KeyEvent.KEYCODE_NUMPAD_0))
        assertEquals(a(TvAction.LAST), TvKeys.command(KeyEvent.KEYCODE_LAST_CHANNEL)); assertNull("volume stays with the TV", TvKeys.command(KeyEvent.KEYCODE_VOLUME_UP)); assertNull(TvKeys.command(KeyEvent.KEYCODE_HOME))
    }

    /** Ten fast channel changes while the server is slow: one plays, and every other tuner is closed. */
    @Test fun fastSurfingLeavesNoTunerOpen() = runBlocking {
        val opened = ArrayList<Int>(); val closed = ArrayList<Int>(); val played = ArrayList<Int>()
        val gate = TunerGate<Int>(CoroutineScope(coroutineContext)) { delay(5); closed += it }
        for (i in 1..10) { val t = gate.next(); gate.open(t, { delay(30); opened += i; i }, { played += it }, { fail("$it") }); delay(if (i % 2 == 0) 12 else 1) }
        delay(400)
        assertEquals(listOf(10), played); assertEquals(opened.toSet() - 10, closed.toSet())
        gate.next(); delay(50); assertEquals("leaving closes the last one", opened.toSet(), closed.toSet())
    }

    @Test fun theOldTunerGoesBeforeTheNewOneOpens() = runBlocking {
        val log = ArrayList<String>()
        val gate = TunerGate<String>(CoroutineScope(coroutineContext)) { delay(20); log += "close $it" }
        gate.open(gate.next(), { log += "open A"; "A" }, { }, { }); delay(20)
        gate.open(gate.next(), { log += "open B"; "B" }, { }, { }); delay(80)
        assertEquals(listOf("open A", "close A", "open B"), log); gate.next(); delay(40)
    }

    @Test fun aLateAnswerOrErrorSaysNothing() = runBlocking {
        val hold = CompletableDeferred<Unit>(); var said = 0
        val gate = TunerGate<Int>(CoroutineScope(coroutineContext)) { }
        gate.open(gate.next(), { hold.await(); throw java.io.IOException("late") }, { said++ }, { said++ }); yield()
        gate.next(); hold.complete(Unit); delay(20); assertEquals(0, said)
        gate.open(gate.next(), { null }, { said += 10 }, { said++ }); delay(20); assertEquals(1, said)
    }
}
