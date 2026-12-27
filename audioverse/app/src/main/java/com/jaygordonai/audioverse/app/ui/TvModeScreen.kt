package com.jaygordonai.audioverse.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jaygordonai.audioverse.app.iptv.IptvUi
import com.jaygordonai.audioverse.app.iptv.IptvViewModel
import com.jaygordonai.audioverse.app.remote.RemoteHub
import com.jaygordonai.audioverse.app.theme.AV
import com.jaygordonai.audioverse.app.tv.ChannelNumbers
import com.jaygordonai.audioverse.app.tv.GuideData
import com.jaygordonai.audioverse.app.tv.GuideRow
import com.jaygordonai.audioverse.app.tv.GuideUi
import com.jaygordonai.audioverse.app.tv.TabloDirect.Program
import com.jaygordonai.audioverse.app.tv.TvAction
import com.jaygordonai.audioverse.app.tv.TvCmd
import com.jaygordonai.audioverse.app.tv.TvContext
import com.jaygordonai.audioverse.app.tv.TvEffect
import com.jaygordonai.audioverse.app.tv.TvInput
import com.jaygordonai.audioverse.app.tv.TvLayer
import com.jaygordonai.audioverse.app.tv.TvRules
import com.jaygordonai.audioverse.app.tv.TvState
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val HALF_HOUR = 1_800_000L
private const val HOURS = 4
private const val DP_MIN = 4f
private val SHADE = Color(0xF20B0C10)
private val NOW_LINE = Color(0xFFFF4D5E)

/**
 * TV Mode: the picture full screen, with an info banner, number entry and one guide for every source on top.
 * All keys follow [TvRules]; touch does the same things. The picture keeps playing in the corner behind the guide.
 */
@Composable
internal fun TvModeScreen(s: IptvUi, vm: IptvViewModel, onExit: () -> Unit) {
    val g by vm.guide.collectAsStateWithLifecycle()
    var st by remember { mutableStateOf(TvState(layer = if (s.playing == null) TvLayer.GUIDE else TvLayer.INFO)) }
    var poke by remember { mutableIntStateOf(0) }
    var panel by remember { mutableStateOf(false) }
    var gear by remember { mutableStateOf(false) }       // the settings chip, last in the row above the guide
    var settings by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { vm.loadAllGuide(); while (true) { kotlinx.coroutines.delay(20_000); now = System.currentTimeMillis() } }

    val t0 = now / HALF_HOUR * HALF_HOUR; val t1 = t0 + HOURS * 3_600_000L
    fun window(r: GuideRow) = r.programs.filter { it.stop > t0 && it.start < t1 }
    val ctx = object : TvContext {
        override val playing get() = s.playing != null
        override val rows get() = g.rows.size
        override val playingRow get() = g.rows.indexOfFirst { it.sourceId == s.playingSource && it.ch.index == s.playing?.index }.coerceAtLeast(0)
        override val hasChips get() = true
        override val onSettings get() = gear
        override fun cols(row: Int) = g.rows.getOrNull(row)?.let { window(it).size } ?: 0
        override fun nowCol(row: Int) = g.rows.getOrNull(row)?.let { GuideData.nowIndex(window(it), now) }?.coerceAtLeast(0) ?: 0
    }
    val ctxNow by rememberUpdatedState(ctx); val sNow by rememberUpdatedState(s); val exit by rememberUpdatedState(onExit)

    fun send(cmd: TvCmd) {
        if (panel) { if ((cmd as? TvCmd.Act)?.action == TvAction.BACK) panel = false; return }
        val (next, e) = TvRules.reduce(st, cmd, ctxNow)
        st = next; poke++
        when (e) {
            is TvEffect.Step -> vm.step(e.dir)
            is TvEffect.PlayRow -> vm.guide.value.rows.getOrNull(e.row)?.let(vm::playGuide)
            is TvEffect.PlayNumber -> vm.tuneNumber(e.typed)
            is TvEffect.FindNumber -> ChannelNumbers.find(vm.guide.value.rows.mapIndexed { i, r -> r.ch.copy(index = i, number = r.number) }, e.typed)?.let { st = st.copy(row = it.index, col = ctxNow.nowCol(it.index)) }
            is TvEffect.NextSource -> {
                val ids = listOf<Long?>(null) + vm.guide.value.sections.map { it.id }; val n = ids.size + 1
                val at = ((if (gear) n - 1 else ids.indexOf(vm.guide.value.source).coerceAtLeast(0)) + e.dir + n) % n
                gear = at == n - 1; if (!gear) vm.setGuideSource(ids[at])
            }
            TvEffect.Settings -> settings = true
            is TvEffect.Favorite -> (if (e.row == null) sNow.playing else vm.guide.value.rows.getOrNull(e.row)?.ch)?.let(vm::toggleFavorite)
            TvEffect.Last -> vm.playLast()
            TvEffect.PlayPause -> vm.togglePlay()
            TvEffect.Stop -> vm.stop()
            TvEffect.Exit -> exit()
            null -> Unit
        }
    }
    DisposableEffect(Unit) {
        val h: (TvCmd) -> Unit = ::send
        TvInput.handler = h
        onDispose { if (TvInput.handler === h) TvInput.handler = null; RemoteHub.publish(JSONObject().put("on", false)) }
    }
    androidx.activity.compose.BackHandler { send(TvCmd.Act(TvAction.BACK)) }   // gesture Back on phones
    // The guide can shrink while it's open (another source, a removed favorite).
    LaunchedEffect(g.rows.size, g.source) { if (st.row >= g.rows.size) st = st.copy(row = (g.rows.size - 1).coerceAtLeast(0), col = 0) }
    // Listings arrive after the channels: until you move, keep the highlight on what's on now.
    LaunchedEffect(g.rows) { if (st.layer == TvLayer.GUIDE && poke == 0) st = TvRules.guide(st, ctxNow) }
    LaunchedEffect(s.playing == null) { if (s.playing == null && st.layer != TvLayer.GUIDE) st = TvRules.guide(st, ctxNow) }
    LaunchedEffect(st.digits) { if (st.digits.isNotEmpty()) { kotlinx.coroutines.delay(2_000); send(TvCmd.NumberDone) } }
    LaunchedEffect(st.layer, poke, s.playing?.index, s.playError, s.buffering) {
        if (st.layer == TvLayer.INFO && s.playError == null && !s.buffering) { kotlinx.coroutines.delay(5_000); if (st.layer == TvLayer.INFO) st = st.copy(layer = TvLayer.WATCH) }
    }
    val view = LocalView.current
    DisposableEffect(Unit) {
        val w = (view.context as? android.app.Activity)?.window
        val bars = w?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        bars?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        onDispose { bars?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
    }
    DisposableEffect(s.playing != null) { view.keepScreenOn = s.playing != null; onDispose { view.keepScreenOn = false } }

    val progs = remember(s.playing, s.playingSource, g.sections, s.epg) { s.playing?.let { vm.programsFor(s.playingSource, it) }.orEmpty() }
    val cur = progs.getOrNull(GuideData.nowIndex(progs, now)); val nxt = GuideData.next(progs, now)
    val source = s.sources.firstOrNull { it.id == s.playingSource }?.name.orEmpty()
    val fav = s.playing?.let { vm.favKey(it) in s.favorites } == true
    LaunchedEffect(s.playing, source, cur, nxt, s.playError, s.isPlaying, st.digits, fav) {
        RemoteHub.publish(JSONObject().put("on", true).put("ch", s.playing?.let(::title) ?: "").put("src", source).put("now", cur?.title ?: "").put("next", nxt?.let { clock(it.start) + "  " + it.title } ?: "")
            .put("err", s.playError ?: "").put("play", s.isPlaying || s.vlc).put("num", st.digits).put("fav", fav))
    }

    if (settings) TvModeDialog(onOpen = { settings = false }, onRemote = { settings = false; exit() }, onClose = { settings = false })

    val layer by rememberUpdatedState(st.layer); val panelNow by rememberUpdatedState(panel)
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val big = maxWidth >= 840.dp
        val guideOn = st.layer == TvLayer.GUIDE
        val pip = if (big) 300.dp else 176.dp
        if (s.playing != null) Box(
            (if (guideOn) Modifier.align(Alignment.TopEnd).padding(if (big) 20.dp else 8.dp).size(pip, pip * 9 / 16) else Modifier.fillMaxSize()).pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var dy = 0f; var dx = 0f
                    do {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        ev.changes.firstOrNull { it.id == down.id }?.let { dy += it.position.y - it.previousPosition.y; dx += it.position.x - it.previousPosition.x }
                    } while (ev.changes.any { it.pressed })
                    val tap = kotlin.math.abs(dy) < 20 && kotlin.math.abs(dx) < 20
                    when {
                        panelNow -> Unit
                        layer == TvLayer.GUIDE -> if (tap) send(TvCmd.Act(TvAction.BACK))
                        tap -> send(TvCmd.Act(TvAction.INFO))
                        kotlin.math.abs(dy) > 120 && kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.5f -> send(TvCmd.Act(if (dy < 0) TvAction.CH_UP else TvAction.CH_DOWN))
                    }
                }
            }) { TvPlayer(vm, s.vlc, {}, Modifier.fillMaxSize(), controls = false) }

        if (guideOn) AllGuide(s, vm, g, st, now, t0, t1, big, if (s.playing != null) pip * 9 / 16 else 0.dp, if (s.playing != null) pip else 0.dp, gear, { gear = true; settings = true }, ::window,
            onSelect = { r, c -> if (st.row == r && st.col == c) send(TvCmd.Act(TvAction.OK)) else st = st.copy(row = r, col = c) }, onBack = { send(TvCmd.Act(TvAction.BACK)) })

        if (st.layer == TvLayer.INFO && st.digits.isEmpty()) s.playing?.let { ch ->
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xE60B0C10)).padding(horizontal = if (big) 40.dp else 16.dp, vertical = if (big) 20.dp else 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(ChannelNumbers.of(ch), color = AV.Amber, fontSize = if (big) 34.sp else 22.sp, fontWeight = FontWeight.Bold)
                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        Text((if (fav) "★ " else "") + plainName(ch), color = Color.White, fontSize = if (big) 24.sp else 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(source.ifEmpty { null }, s.feed).joinToString(" · "), color = Color(0xCCFFFFFF), fontSize = if (big) 15.sp else 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(clock(now), color = Color.White, fontSize = if (big) 20.sp else 14.sp)
                }
                val line = when { s.playError != null -> s.playError; s.buffering -> "Tuning…"; else -> null }
                if (line != null) Text(line, color = if (s.playError != null) AV.Warn else Color.White, fontSize = if (big) 17.sp else 13.sp, modifier = Modifier.padding(top = 6.dp))
                Text(cur?.let { "Now  " + it.title + (if (it.subtitle.isNotBlank()) " · " + it.subtitle else "") } ?: "No listings for this channel", color = Color.White, fontSize = if (big) 20.sp else 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                cur?.let { p ->
                    Row(Modifier.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(clock(p.start), color = Color(0xCCFFFFFF), fontSize = 12.sp)
                        Box(Modifier.weight(1f).padding(horizontal = 10.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x40FFFFFF))) {
                            Box(Modifier.fillMaxHeight().fillMaxWidth(((now - p.start).toFloat() / (p.stop - p.start)).coerceIn(0f, 1f)).background(AV.Amber))
                        }
                        Text(clock(p.stop), color = Color(0xCCFFFFFF), fontSize = 12.sp)
                    }
                    if (big && p.desc.isNotBlank()) Text(p.desc, color = Color(0xCCFFFFFF), fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                nxt?.let { Text("Next  " + clock(it.start) + "  " + it.title, color = Color(0xCCFFFFFF), fontSize = if (big) 16.sp else 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                Row(Modifier.padding(top = 10.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (s.playError != null) Pill("⏯ Try again") { vm.retry(); poke++ }
                    Pill("OK  Guide") { send(TvCmd.Act(TvAction.GUIDE)) }
                    Pill("◀  " + (s.lastName?.let { "Last: " + it.take(18) } ?: "Last channel")) { send(TvCmd.Act(TvAction.LAST)) }
                    Pill(if (fav) "▶  ★ Favorite" else "▶  ☆ Favorite") { send(TvCmd.Act(TvAction.FAVORITE)) }
                    Pill("▲▼  Channel", null)
                    Pill("☰ This list") { panel = true }
                    Pill("✕ Leave TV Mode", onExit)
                }
            }
        }

        if (st.digits.isNotEmpty()) Column(Modifier.align(Alignment.TopStart).padding(if (big) 40.dp else 16.dp).clip(RoundedCornerShape(16.dp)).background(Color(0xE60B0C10)).border(2.dp, AV.Amber, RoundedCornerShape(16.dp)).padding(horizontal = 24.dp, vertical = 14.dp)) {
            Text(st.digits, color = AV.Amber, fontSize = if (big) 52.sp else 34.sp, fontWeight = FontWeight.Bold)
            Text(vm.findNumber(st.digits.trimEnd('.'))?.let { plainName(it.second) } ?: "No channel yet", color = Color.White, fontSize = if (big) 18.sp else 14.sp, maxLines = 1)
        }
        s.notice?.let { Text(it, color = Color.White, fontSize = 16.sp, modifier = Modifier.align(if (guideOn) Alignment.BottomCenter else Alignment.TopCenter).padding(24.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xE60B0C10)).padding(horizontal = 18.dp, vertical = 10.dp)) }

        if (panel) Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxHeight().clickable { panel = false })
            Column(Modifier.fillMaxHeight().width(340.dp).background(Color(0xEE0E0F12)).padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s.group ?: "All channels", color = AV.Text, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { panel = false }) { Text("Close", color = AV.Amber) }
                }
                ChipRow(listOf("" to "All") + s.groups.map { (n, c) -> n to "$n ($c)" }, s.group ?: "") { vm.setGroup(it.ifEmpty { null }) }
                LazyColumn(Modifier.fillMaxWidth().weight(1f), state = rememberLazyListState(initialFirstVisibleItemIndex = s.visible.indexOfFirst(s::isOn).coerceAtLeast(0))) {
                    items(s.visible, key = { it.index }) { c -> ChannelRow(c, playing = s.isOn(c), fav = vm.favKey(c) in s.favorites, onFav = { vm.toggleFavorite(c) }) { vm.play(c) } }
                }
            }
        }
    }
}

@Composable
private fun AllGuide(
    s: IptvUi, vm: IptvViewModel, g: GuideUi, st: TvState, now: Long, t0: Long, t1: Long, big: Boolean, pipH: Dp, pipW: Dp, gear: Boolean, onSettings: () -> Unit,
    window: (GuideRow) -> List<Program>, onSelect: (Int, Int) -> Unit, onBack: () -> Unit
) {
    val list = rememberLazyListState(); val h = rememberScrollState()
    val nameW = if (big) 230.dp else 128.dp; val rowH = if (big) 60.dp else 46.dp
    val px = with(LocalDensity.current) { DP_MIN.dp.toPx() }
    val row = g.rows.getOrNull(st.row); val prog = row?.let { window(it).getOrNull(st.col) }
    LaunchedEffect(st.row, g.source) { if (g.rows.isNotEmpty()) list.animateScrollToItem((st.row - 2).coerceIn(0, g.rows.size - 1)) }
    LaunchedEffect(st.col, st.row, t0) { h.animateScrollTo((((prog?.start ?: now).coerceAtLeast(t0) - t0) / 60_000f * px - 30 * px).toInt().coerceAtLeast(0)) }
    fun x(t: Long): Dp = ((t - t0) / 60_000f * DP_MIN).dp

    // The top right corner is left clear: the picture is playing there.
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = if (big) 32.dp else 12.dp, end = if (big) 32.dp else 12.dp, top = if (big) 20.dp else 8.dp)) {
            Column(Modifier.weight(1f).height(maxOf(pipH, if (big) 130.dp else 72.dp))) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(row?.let { "${it.number}  ${plainName(it.ch)}" } ?: "TV Guide", color = AV.Amber, fontSize = if (big) 18.sp else 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(clock(now), color = Color.White, fontSize = if (big) 18.sp else 13.sp, modifier = Modifier.padding(end = 14.dp))
                }
                Text(prog?.title ?: if (row != null) "No listings" else "", color = Color.White, fontSize = if (big) 28.sp else 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(prog?.let { clock(it.start) + " – " + clock(it.stop) }, "Live".takeIf { prog?.isLive == true }, "New".takeIf { prog?.isNew == true }, row?.source, prog?.subtitle?.ifBlank { null }).joinToString(" · "),
                    color = Color(0xCCFFFFFF), fontSize = if (big) 15.sp else 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!prog?.desc.isNullOrBlank()) Text(prog!!.desc, color = Color(0xCCFFFFFF), fontSize = if (big) 15.sp else 12.sp, maxLines = if (big) 2 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = 14.dp))
            }
            if (pipW > 0.dp) Spacer(Modifier.width(pipW))
        }
        val chips = rememberLazyListState()
        LaunchedEffect(gear, st.row < 0, g.source) { if (st.row < 0) chips.animateScrollToItem(if (gear) g.sections.size + 2 else (g.sections.indexOfFirst { it.id == g.source } + 1).coerceAtLeast(0)) }
        LazyRow(Modifier.fillMaxWidth().padding(horizontal = if (big) 32.dp else 12.dp, vertical = 8.dp), state = chips, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            item { Pill("‹ Back", onBack) }
            item { SourcePill("All sources", g.source == null, st.row < 0 && !gear) { vm.setGuideSource(null) } }
            items(g.sections, key = { it.id }) { x -> SourcePill(x.name, g.source == x.id, st.row < 0 && !gear) { vm.setGuideSource(x.id) } }
            item { SourcePill("⚙ TV Mode & phone remote", false, false, outlined = st.row < 0 && gear, onClick = onSettings) }
            item { Pill("⟳ Reload") { vm.loadAllGuide(force = true) } }
            val say = (g.messages + listOfNotNull("Loading…".takeIf { g.loading }, "${g.hidden} more: pick a source to see them all".takeIf { g.hidden > 0 })).joinToString(" · ")
            if (say.isNotEmpty()) item { Text(say, color = Color(0xCCFFFFFF), fontSize = 12.sp) }
        }
        if (g.rows.isEmpty()) {
            Text(if (g.loading) "Loading your channels…" else "No channels yet. Press Back to leave TV Mode and add a source: + Add, Antenna · Tablo, or Home TV.", color = Color.White, fontSize = 17.sp, modifier = Modifier.padding(32.dp))
            return@Column
        }
        Column(Modifier.fillMaxSize().background(SHADE).padding(start = if (big) 32.dp else 0.dp)) {
            Row(Modifier.fillMaxWidth().height(24.dp)) {
                Spacer(Modifier.width(nameW))
                Box(Modifier.horizontalScroll(h, enabled = false)) { Box(Modifier.width((HOURS * 60 * DP_MIN).dp).height(24.dp)) {
                    for (m in 0 until HOURS * 60 step 30) Text(clock(t0 + m * 60_000L), color = AV.TextMuted, fontSize = if (big) 13.sp else 11.sp, modifier = Modifier.offset(x = (m * DP_MIN).dp).padding(start = 4.dp, top = 3.dp))
                } }
            }
            LazyColumn(Modifier.fillMaxSize(), state = list) {
                itemsIndexed(g.rows, key = { _, r -> "${r.sourceId}:${r.ch.index}" }) { i, r ->
                    val sel = i == st.row; val on = r.sourceId == s.playingSource && r.ch.index == s.playing?.index
                    val ps = remember(r, t0) { window(r) }
                    Row(Modifier.fillMaxWidth().height(rowH).background(if (sel) Color(0xFF262214) else Color.Transparent)) {
                        Column(Modifier.width(nameW).fillMaxHeight().background(AV.Surface).clickable { onSelect(i, GuideData.nowIndex(ps, now).coerceAtLeast(0)) }.padding(horizontal = 8.dp), verticalArrangement = Arrangement.Center) {
                            Text(r.number + (if (r.favorite) " ★" else "") + (if (on) "  ▶ on now" else ""), color = if (on || sel) AV.Amber else AV.Text, fontWeight = FontWeight.Bold, fontSize = if (big) 16.sp else 13.sp, maxLines = 1)
                            Text(plainName(r.ch), color = if (sel) AV.Text else AV.TextMuted, fontSize = if (big) 14.sp else 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Box(Modifier.horizontalScroll(h)) { Box(Modifier.width((HOURS * 60 * DP_MIN).dp).fillMaxHeight()) {
                            if (ps.isEmpty()) Box(Modifier.fillMaxSize().padding(2.dp).then(if (sel) Modifier.border(3.dp, AV.Amber, RoundedCornerShape(6.dp)) else Modifier).clickable { onSelect(i, 0) }) {
                                Text("No listings", color = AV.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(10.dp)) }
                            ps.forEachIndexed { c, p ->
                                val a = maxOf(p.start, t0); val b = minOf(p.stop, t1); val isNow = p.start <= now && now < p.stop; val here = sel && c == st.col
                                Column(Modifier.offset(x = x(a) + 1.dp).width((x(b) - x(a) - 2.dp).coerceAtLeast(3.dp)).padding(vertical = 3.dp).fillMaxHeight().clip(RoundedCornerShape(6.dp))
                                    .background(if (here) Color(0xFF3A2F14) else if (isNow) Color(0xFF232838) else Color(0xFF1A1D25)).border(if (here) 3.dp else 1.dp, if (here) AV.Amber else Color(0xFF2A2F3B), RoundedCornerShape(6.dp))
                                    .clickable { onSelect(i, c) }.padding(horizontal = 7.dp, vertical = 5.dp)) {
                                    Text(p.title, color = AV.Text, fontSize = if (big) 14.sp else 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (big) Text(clock(p.start), color = AV.TextMuted, fontSize = 12.sp, maxLines = 1)
                                }
                            }
                            Box(Modifier.offset(x = x(now)).width(2.dp).fillMaxHeight().background(NOW_LINE))
                        } }
                    }
                }
            }
        }
    }
}

@Composable
private fun Pill(label: String, onClick: (() -> Unit)?) = Text(label, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
    modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(Color(0x33FFFFFF)).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 14.dp, vertical = 8.dp))

@Composable
private fun SourcePill(label: String, on: Boolean, focused: Boolean, outlined: Boolean = on && focused, onClick: () -> Unit) = Text(label, color = if (on) AV.OnAmber else AV.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
    modifier = Modifier.clip(RoundedCornerShape(18.dp)).background(if (on) AV.Amber else AV.Surface).border(3.dp, if (outlined) Color.White else Color.Transparent, RoundedCornerShape(18.dp)).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp))

private val fmt = SimpleDateFormat("h:mm a", Locale.US)
private fun clock(t: Long): String = fmt.format(Date(t))
/** "3.1  CBS" → "CBS": the number is shown on its own. */
private fun plainName(ch: com.jaygordonai.audioverse.app.iptv.IptvChannel): String = ch.number?.let { ch.name.removePrefix(it).trim() }?.ifEmpty { null } ?: ch.name
private fun title(ch: com.jaygordonai.audioverse.app.iptv.IptvChannel) = ChannelNumbers.of(ch) + "  " + plainName(ch)
