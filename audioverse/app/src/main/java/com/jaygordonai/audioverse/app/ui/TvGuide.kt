package com.jaygordonai.audioverse.app.ui

import android.view.KeyEvent as AKey
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jaygordonai.audioverse.app.iptv.IptvUi
import com.jaygordonai.audioverse.app.iptv.IptvViewModel
import com.jaygordonai.audioverse.app.theme.AV
import com.jaygordonai.audioverse.app.tv.TabloDirect
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val LIVE = Color(0xFFFF4D5E)
private val OTA = Color(0xFF4FB8FF)
private val OTT = Color(0xFFB18CFF)
private const val DP_PER_MIN = 4f
private const val HOURS = 4

/**
 * Antenna · Tablo direct guide: channels down, time across (4 hours), a red now-line and progress bars.
 * Moving around the guide never opens a stream; only Watch (tap twice, or OK on a remote) takes a tuner.
 * Remote: ▲▼ channel, ◀▶ program, OK watch, CH+/CH− surf, Last-channel recall, Back leaves the guide.
 */
@Composable
fun TvGuide(s: IptvUi, vm: IptvViewModel) {
    val g = s.tablo ?: return
    val rows = remember(s.visible, g) {
        s.visible.mapNotNull { ch -> g.channels.firstOrNull { it.number == ch.tvgId && it.url == ch.url }?.let { ch to it } }
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(30_000); now = System.currentTimeMillis() } }
    val t0 = remember(g) { (System.currentTimeMillis() / 1_800_000L) * 1_800_000L }
    val tEnd = t0 + HOURS * 3_600_000L
    var row by remember { mutableIntStateOf(0) }
    var col by remember { mutableIntStateOf(-1) }
    val listState = rememberLazyListState()
    val hScroll = rememberScrollState()
    val focus = remember { FocusRequester() }
    val px = with(LocalDensity.current) { DP_PER_MIN.dp.toPx() }
    val fmt = remember { SimpleDateFormat("h:mm a", Locale.US) }

    fun progs(i: Int) = rows.getOrNull(i)?.second?.let { g.programs[it.number] }.orEmpty().filter { it.stop > t0 && it.start < tEnd }
    fun nowIndex(i: Int) = progs(i).indexOfFirst { it.start <= now && now < it.stop }.coerceAtLeast(0)
    LaunchedEffect(rows.size) { if (row >= rows.size) { row = (rows.size - 1).coerceAtLeast(0); col = -1 } }
    val selProg = progs(row).getOrNull(if (col < 0) nowIndex(row) else col)
    val selChan = rows.getOrNull(row)

    LaunchedEffect(Unit) { runCatching { focus.requestFocus() }; hScroll.scrollTo(((now - t0) / 60_000f * px - 40 * px).toInt().coerceAtLeast(0)) }
    LaunchedEffect(row) { if (rows.isNotEmpty()) listState.animateScrollToItem((row - 2).coerceAtLeast(0)) }

    Column(Modifier.fillMaxWidth()) {
        // Detail strip: what's highlighted (no tuner used yet)
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).background(AV.Surface, RoundedCornerShape(10.dp)).padding(10.dp)) {
            Text(selChan?.let { (_, c) -> "${c.number} · ${c.name} · ${if (c.ota) "Antenna" else "Tablo streaming"}" } ?: "No channels", color = AV.TextMuted, fontSize = 12.sp)
            Text(selProg?.title ?: "No guide data", color = AV.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            selProg?.let { p ->
                Text(fmt.format(Date(p.start)) + " – " + fmt.format(Date(p.stop)) + (if (p.isLive) " · Live" else "") + (if (p.isNew) " · New" else "") + (if (p.subtitle.isNotBlank()) " · " + p.subtitle else ""),
                    color = AV.TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (p.desc.isNotBlank()) Text(p.desc, color = AV.Text, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { selChan?.let { vm.play(it.first) } }) { Text("▶ Watch", color = AV.Amber, fontWeight = FontWeight.Bold) }
                TextButton(onClick = { selChan?.let { vm.toggleFavorite(it.first) } }) {
                    Text(if (selChan != null && vm.favKey(selChan.first) in s.favorites) "★ Favorite" else "☆ Favorite", color = AV.Amber)
                }
                if (s.recent.size > 1) TextButton(onClick = { vm.play(s.recent[1]) }) { Text("↩ ${s.recent[1].name.take(14)}", color = AV.TextMuted) }
            }
        }
        // Time ruler
        Row(Modifier.fillMaxWidth().height(24.dp)) {
            Box(Modifier.width(118.dp))
            Box(Modifier.horizontalScroll(hScroll)) {
                Box(Modifier.width((HOURS * 60 * DP_PER_MIN).dp).height(24.dp)) {
                    for (m in 0 until HOURS * 60 step 30) Text(fmt.format(Date(t0 + m * 60_000L)), color = AV.TextMuted, fontSize = 11.sp, modifier = Modifier.offset(x = (m * DP_PER_MIN).dp).padding(start = 4.dp, top = 4.dp))
                    Box(Modifier.offset(x = ((now - t0) / 60_000f * DP_PER_MIN).dp).width(2.dp).fillMaxHeight().background(LIVE))
                }
            }
        }
        LazyColumn(
            Modifier.fillMaxWidth().focusRequester(focus).focusable().onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.nativeKeyEvent.keyCode) {
                    AKey.KEYCODE_DPAD_DOWN -> { if (row < rows.size - 1) { row++; col = -1 }; true }
                    AKey.KEYCODE_DPAD_UP -> { if (row > 0) { row--; col = -1 }; true }
                    AKey.KEYCODE_DPAD_RIGHT -> { col = ((if (col < 0) nowIndex(row) else col) + 1).coerceAtMost((progs(row).size - 1).coerceAtLeast(0)); true }
                    AKey.KEYCODE_DPAD_LEFT -> { col = ((if (col < 0) nowIndex(row) else col) - 1).coerceAtLeast(0); true }
                    AKey.KEYCODE_DPAD_CENTER, AKey.KEYCODE_ENTER, AKey.KEYCODE_NUMPAD_ENTER -> { selChan?.let { vm.play(it.first) }; true }
                    AKey.KEYCODE_CHANNEL_UP -> { vm.step(1); true }
                    AKey.KEYCODE_CHANNEL_DOWN -> { vm.step(-1); true }
                    AKey.KEYCODE_LAST_CHANNEL -> { s.recent.getOrNull(1)?.let(vm::play); true }
                    AKey.KEYCODE_BOOKMARK, AKey.KEYCODE_PROG_YELLOW -> { selChan?.let { vm.toggleFavorite(it.first) }; true }
                    else -> false
                }
            },
            state = listState
        ) {
            itemsIndexed(rows, key = { _, r -> r.first.index }) { i, (ch, c) ->
                val selected = i == row
                val playing = s.playing?.index == ch.index
                Row(Modifier.fillMaxWidth().height(56.dp).background(if (selected) Color(0xFF262214) else Color.Transparent)) {
                    Column(Modifier.width(118.dp).fillMaxHeight().background(AV.Surface).clickable { row = i; col = -1 }.padding(horizontal = 6.dp), verticalArrangement = Arrangement.Center) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(c.number, color = if (playing) AV.Amber else AV.Text, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            if (vm.favKey(ch) in s.favorites) Text(" ★", color = AV.Amber, fontSize = 11.sp)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(c.name, color = AV.TextMuted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(if (c.ota) "OTA" else "STR", color = if (c.ota) OTA else OTT, fontSize = 9.sp)
                        }
                    }
                    Box(Modifier.horizontalScroll(hScroll)) {
                        Box(Modifier.width((HOURS * 60 * DP_PER_MIN).dp).fillMaxHeight()) {
                            val ps = progs(i)
                            if (ps.isEmpty()) Text("No guide data", color = AV.TextMuted, fontSize = 11.sp, modifier = Modifier.padding(8.dp))
                            ps.forEachIndexed { pi, p ->
                                val a = maxOf(p.start, t0); val b = minOf(p.stop, tEnd)
                                val isNow = p.start <= now && now < p.stop
                                val sel = selected && pi == (if (col < 0) nowIndex(i) else col)
                                Box(
                                    Modifier.offset(x = ((a - t0) / 60_000f * DP_PER_MIN).dp + 2.dp).width(((b - a) / 60_000f * DP_PER_MIN).dp - 4.dp)
                                        .padding(vertical = 4.dp).fillMaxHeight().clip(RoundedCornerShape(6.dp))
                                        .background(if (sel) Color(0xFF2E2717) else if (isNow) Color(0xFF232838) else Color(0xFF1D2029))
                                        .border(if (sel) 2.dp else 1.dp, if (sel) AV.Amber else Color(0xFF2A2F3B), RoundedCornerShape(6.dp))
                                        .clickable { if (sel) vm.play(ch) else { row = i; col = pi } }
                                        .padding(horizontal = 6.dp, vertical = 4.dp)
                                ) {
                                    Column {
                                        Text(p.title, color = AV.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(fmt.format(Date(p.start)), color = AV.TextMuted, fontSize = 10.sp, maxLines = 1)
                                    }
                                    if (isNow) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(((now - p.start).toFloat() / (p.stop - p.start)).coerceIn(0f, 1f)).height(2.dp).background(AV.Amber))
                                }
                            }
                            Box(Modifier.offset(x = ((now - t0) / 60_000f * DP_PER_MIN).dp).width(2.dp).fillMaxHeight().background(LIVE))
                        }
                    }
                }
            }
        }
    }
}
