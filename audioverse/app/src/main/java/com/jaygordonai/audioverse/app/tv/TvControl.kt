package com.jaygordonai.audioverse.app.tv

import android.view.KeyEvent
import com.jaygordonai.audioverse.app.iptv.IptvChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What a remote can ask for. TV remotes, keyboards and the phone remote all end up here. */
enum class TvAction { UP, DOWN, LEFT, RIGHT, OK, BACK, CH_UP, CH_DOWN, LAST, GUIDE, INFO, PLAY_PAUSE, FAVORITE, STOP }

sealed interface TvCmd {
    data class Act(val action: TvAction) : TvCmd
    /** 0–9, or '.' for antenna numbers like 3.1. */
    data class Num(val char: Char) : TvCmd
    /** The typed number has waited long enough: go. */
    data object NumberDone : TvCmd
}

object TvKeys {
    /** Android key code → command, or null when the key isn't for TV Mode (volume, Home, power…). */
    fun command(code: Int): TvCmd? = when (code) {
        KeyEvent.KEYCODE_DPAD_UP -> act(TvAction.UP)
        KeyEvent.KEYCODE_DPAD_DOWN -> act(TvAction.DOWN)
        KeyEvent.KEYCODE_DPAD_LEFT -> act(TvAction.LEFT)
        KeyEvent.KEYCODE_DPAD_RIGHT -> act(TvAction.RIGHT)
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> act(TvAction.OK)
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_B -> act(TvAction.BACK)
        KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> act(TvAction.CH_UP)
        KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> act(TvAction.CH_DOWN)
        KeyEvent.KEYCODE_LAST_CHANNEL -> act(TvAction.LAST)
        KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_TV_CONTENTS_MENU -> act(TvAction.GUIDE)
        KeyEvent.KEYCODE_INFO -> act(TvAction.INFO)
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_SPACE -> act(TvAction.PLAY_PAUSE)
        KeyEvent.KEYCODE_MEDIA_STOP -> act(TvAction.STOP)
        KeyEvent.KEYCODE_BOOKMARK, KeyEvent.KEYCODE_PROG_YELLOW -> act(TvAction.FAVORITE)
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> TvCmd.Num('0' + (code - KeyEvent.KEYCODE_0))
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> TvCmd.Num('0' + (code - KeyEvent.KEYCODE_NUMPAD_0))
        KeyEvent.KEYCODE_PERIOD, KeyEvent.KEYCODE_NUMPAD_DOT, KeyEvent.KEYCODE_MINUS -> TvCmd.Num('.')
        else -> null
    }
    private fun act(a: TvAction) = TvCmd.Act(a)

    private val repeatable = setOf(TvAction.UP, TvAction.DOWN, TvAction.LEFT, TvAction.RIGHT, TvAction.CH_UP, TvAction.CH_DOWN)

    /** Holding a key moves at a steady pace; holding OK, Back or a digit counts once. */
    class Repeat(private val everyMs: Long = 110) {
        private var last = 0L
        fun allow(cmd: TvCmd, repeatCount: Int, now: Long): Boolean {
            if (repeatCount == 0) { last = now; return true }
            if ((cmd as? TvCmd.Act)?.action !in repeatable || now - last < everyMs) return false
            last = now; return true
        }
    }
}

enum class TvLayer { WATCH, INFO, GUIDE }

/** Everything on screen in TV Mode except the picture. [row] −1 is the source chips above the guide. */
data class TvState(val layer: TvLayer = TvLayer.WATCH, val row: Int = 0, val col: Int = 0, val digits: String = "")

/** What the layers need to know about the content behind them. */
interface TvContext {
    val playing: Boolean
    val rows: Int
    /** Row of the channel that's on now, or 0. */
    val playingRow: Int
    val hasChips: Boolean
    /** The settings chip is highlighted (only means something on row −1). */
    val onSettings: Boolean get() = false
    fun cols(row: Int): Int
    /** The program on now in a row, or 0. */
    fun nowCol(row: Int): Int
}

sealed interface TvEffect {
    data class Step(val dir: Int) : TvEffect
    data class PlayRow(val row: Int) : TvEffect
    data class PlayNumber(val typed: String) : TvEffect
    /** In the guide a number moves the highlight; it never tunes by itself. */
    data class FindNumber(val typed: String) : TvEffect
    data class NextSource(val dir: Int) : TvEffect
    /** [row] null = the channel that's playing. */
    data class Favorite(val row: Int?) : TvEffect
    data object Last : TvEffect
    data object PlayPause : TvEffect
    data object Stop : TvEffect
    data object Exit : TvEffect
    data object Settings : TvEffect
}

/**
 * The remote's rules, with no screen or player attached (unit tested).
 * Works with only arrows, OK and Back:
 *  Watching  ▲▼ channel · ◀ last channel · ▶ or OK info · Back leaves TV Mode
 *  Info      ▲▼ channel · ◀ last channel · ▶ favorite · OK guide · Back closes
 *  Guide     arrows move (never tune) · OK watches · CH± jumps a page · ▲ at the top reaches the sources and settings · Back closes
 */
object TvRules {
    const val PAGE = 6
    const val MAX_DIGITS = 7

    fun reduce(s: TvState, cmd: TvCmd, c: TvContext): Pair<TvState, TvEffect?> {
        if (cmd is TvCmd.Num) return typed(s, cmd.char) to null
        if (cmd is TvCmd.NumberDone) return commit(s)
        val a = (cmd as TvCmd.Act).action
        if (s.digits.isNotEmpty()) when (a) {
            TvAction.OK -> return commit(s)
            TvAction.BACK -> return s.copy(digits = "") to null
            else -> return reduce(s.copy(digits = ""), cmd, c)
        }
        // The same everywhere.
        when (a) {
            TvAction.PLAY_PAUSE -> return s to TvEffect.PlayPause
            TvAction.STOP -> return guide(s, c) to TvEffect.Stop
            TvAction.LAST -> return s.copy(layer = TvLayer.INFO) to TvEffect.Last
            TvAction.GUIDE -> return if (s.layer != TvLayer.GUIDE) guide(s, c) to null else if (c.playing) s.copy(layer = TvLayer.WATCH) to null else s to null
            TvAction.INFO -> return if (s.layer == TvLayer.INFO) s.copy(layer = TvLayer.WATCH) to null else if (c.playing) s.copy(layer = TvLayer.INFO) to null else s to null
            else -> Unit
        }
        return when (s.layer) {
            TvLayer.WATCH, TvLayer.INFO -> when (a) {
                TvAction.UP, TvAction.CH_UP -> s.copy(layer = TvLayer.INFO) to TvEffect.Step(1)
                TvAction.DOWN, TvAction.CH_DOWN -> s.copy(layer = TvLayer.INFO) to TvEffect.Step(-1)
                TvAction.LEFT -> s.copy(layer = TvLayer.INFO) to TvEffect.Last
                TvAction.RIGHT -> if (s.layer == TvLayer.INFO) s to TvEffect.Favorite(null) else s.copy(layer = TvLayer.INFO) to null
                TvAction.OK -> if (s.layer == TvLayer.INFO) guide(s, c) to null else s.copy(layer = TvLayer.INFO) to null
                TvAction.FAVORITE -> s.copy(layer = TvLayer.INFO) to TvEffect.Favorite(null)
                else -> if (s.layer == TvLayer.INFO) s.copy(layer = TvLayer.WATCH) to null else s to TvEffect.Exit
            }
            TvLayer.GUIDE -> when (a) {
                TvAction.UP -> if (s.row <= 0) s.copy(row = if (c.hasChips) -1 else 0) to null else to(s, s.row - 1, c)
                TvAction.DOWN -> if (c.rows == 0) s to null else to(s, s.row + 1, c)
                TvAction.CH_UP -> to(s, s.row.coerceAtLeast(0) - PAGE, c)
                TvAction.CH_DOWN -> to(s, s.row.coerceAtLeast(0) + PAGE, c)
                TvAction.LEFT -> if (s.row < 0) s to TvEffect.NextSource(-1) else s.copy(col = (s.col - 1).coerceAtLeast(0)) to null
                TvAction.RIGHT -> if (s.row < 0) s to TvEffect.NextSource(1) else s.copy(col = (s.col + 1).coerceAtMost((c.cols(s.row) - 1).coerceAtLeast(0))) to null
                TvAction.OK -> if (s.row < 0 && c.onSettings) s to TvEffect.Settings else if (s.row in 0 until c.rows) s.copy(layer = TvLayer.INFO) to TvEffect.PlayRow(s.row) else to(s, 0, c)
                TvAction.FAVORITE -> s to (if (s.row in 0 until c.rows) TvEffect.Favorite(s.row) else null)
                else -> if (c.playing) s.copy(layer = TvLayer.WATCH) to null else s to TvEffect.Exit
            }
        }
    }

    private fun to(s: TvState, row: Int, c: TvContext): Pair<TvState, TvEffect?> {
        val r = row.coerceIn(0, (c.rows - 1).coerceAtLeast(0))
        return s.copy(row = r, col = if (c.rows > 0) c.nowCol(r) else 0) to null
    }

    fun guide(s: TvState, c: TvContext): TvState {
        val r = c.playingRow.coerceIn(0, (c.rows - 1).coerceAtLeast(0))
        return s.copy(layer = TvLayer.GUIDE, row = r, col = if (c.rows > 0) c.nowCol(r) else 0, digits = "")
    }

    private fun typed(s: TvState, ch: Char): TvState {
        if (s.digits.length >= MAX_DIGITS) return s
        if (ch == '.') return if (s.digits.isEmpty() || '.' in s.digits) s else s.copy(digits = s.digits + ch)
        return if (ch in '0'..'9') s.copy(digits = s.digits + ch) else s
    }

    private fun commit(s: TvState): Pair<TvState, TvEffect?> {
        val d = s.digits.trimEnd('.')
        if (d.isEmpty()) return s.copy(digits = "") to null
        return if (s.layer == TvLayer.GUIDE) s.copy(digits = "") to TvEffect.FindNumber(d) else s.copy(layer = TvLayer.INFO, digits = "") to TvEffect.PlayNumber(d)
    }
}

object ChannelNumbers {
    /** The channel's own number when it has one, else its place in the list. */
    fun of(ch: IptvChannel): String = ch.number?.takeIf { it.isNotBlank() } ?: (ch.index + 1).toString()

    /**
     * Finds what was typed: the exact number; or "3" for 3.1 (the first one starting 3.); or "101" for 10.1,
     * for remotes with no dot. Null when nothing matches, so a wrong number never tunes something else.
     */
    fun find(list: List<IptvChannel>, typed: String): IptvChannel? {
        val t = normal(typed); if (t.isEmpty()) return null
        list.firstOrNull { normal(of(it)) == t }?.let { return it }
        if ('.' in t) return null
        list.firstOrNull { normal(of(it)).startsWith("$t.") }?.let { return it }
        if (t.length < 2) return null
        val dotted = t.dropLast(1) + "." + t.last()
        return list.firstOrNull { normal(of(it)) == dotted }
    }
    private fun normal(n: String): String {
        val x = n.trim().replace('-', '.')
        return x.substringBefore('.').trimStart('0').ifEmpty { if (x.isEmpty()) "" else "0" } + (if ('.' in x) "." + x.substringAfter('.') else "")
    }
}

/** A channel that can be named without its link: links can carry a login, so they're never kept here. */
data class TunedRef(val sourceId: Long, val key: String, val name: String)

/** Two channels that really played. A channel that failed never gets in, so Last always goes somewhere that worked. */
data class TuneHistory(val current: TunedRef? = null, val previous: TunedRef? = null) {
    fun played(r: TunedRef): TuneHistory = if (current != null && current.sourceId == r.sourceId && current.key == r.key) copy(current = r) else TuneHistory(r, current)
    /** Where Last goes from [now] (what's on screen, playing or not). */
    fun last(now: TunedRef?): TunedRef? = if (now != null && current != null && (now.sourceId != current.sourceId || now.key != current.key)) current else previous
}

/**
 * Hands out one tuner at a time. Every tune takes a new ticket; an answer that arrives for an old ticket
 * is closed straight away instead of being played or forgotten. (Before 0.25.0 a tuner that opened after
 * you'd moved on was never closed, so fast channel surfing could leave all of them busy.)
 * [scope] must outlive the screen: an opening tuner has to be closed even after you leave.
 */
class TunerGate<T : Any>(private val scope: CoroutineScope, private val close: suspend (T) -> Unit) {
    private var ticket = 0L
    private var live: T? = null
    private var closing: Job? = null

    /** Ends whatever came before and frees its tuner. */
    fun next(): Long {
        ticket++
        live?.let { l -> live = null; free(l) }
        return ticket
    }
    fun isCurrent(t: Long) = t == ticket

    private fun free(l: T) {
        val before = closing
        closing = scope.launch { before?.join(); try { close(l) } catch (e: CancellationException) { throw e } catch (_: Exception) { } }
    }

    /** Runs [open] and hands its result over only if nothing newer started. Exactly one of the callbacks runs, or none if it's stale. */
    fun open(t: Long, open: suspend () -> T?, ready: (T) -> Unit, failed: (Exception?) -> Unit): Job = scope.launch {
        // Let the last channel's tuner go first, so two aren't held at once.
        withTimeoutOrNull(3_000) { closing?.join() }
        if (t != ticket) return@launch
        val r = try { open() } catch (e: CancellationException) { throw e } catch (e: Exception) { if (t == ticket) failed(e); return@launch }
        when {
            r == null -> if (t == ticket) failed(null)
            t != ticket -> free(r)
            else -> { live = r; ready(r) }
        }
    }
}
