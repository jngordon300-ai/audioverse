package com.jaygordonai.audioverse.app.ui

import android.graphics.Color as AColor
import android.net.Uri
import android.provider.OpenableColumns
import android.view.ViewGroup
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.jaygordonai.audioverse.app.iptv.IptvChannel
import com.jaygordonai.audioverse.app.iptv.IptvUi
import com.jaygordonai.audioverse.app.iptv.IptvViewModel
import com.jaygordonai.audioverse.app.iptv.M3uParser
import com.jaygordonai.audioverse.app.theme.AV

private const val ALL = "\u0000all"

/** IPTV: your M3U playlists. [full] is the full-screen state owned by VideoHub. */
@Composable
fun IptvScreen(vm: IptvViewModel, full: Boolean, onFullscreen: (Boolean) -> Unit) {
    val s by vm.ui.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Long?>(null) }
    var tabloAddr by remember { mutableStateOf(false) }
    var guideFor by remember { mutableStateOf<Long?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var guideView by rememberSaveable { mutableStateOf(true) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) vm.onBackgrounded() }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs); vm.onBackgrounded() }
    }

    s.pendingImport?.let { p ->
        AlertDialog(
            onDismissRequest = { vm.confirmImport(false) },
            title = { Text("Import IPTV links?") },
            text = {
                Text(
                    "\"${p.name}\" has " + listOfNotNull(
                        p.playlists.takeIf { it > 0 }?.let { "$it playlist link(s)" },
                        p.channels.takeIf { it > 0 }?.let { "$it channel(s)" },
                        p.addons.takeIf { it > 0 }?.let { "$it add-on(s)" }
                    ).joinToString(" and ") + ". Save them on this phone (encrypted)?"
                )
            },
            confirmButton = { TextButton(onClick = { vm.confirmImport(true) }) { Text("Import") } },
            dismissButton = { TextButton(onClick = { vm.confirmImport(false) }) { Text("Cancel") } }
        )
    }
    androidx.compose.runtime.LaunchedEffect(Unit) { vm.refreshSources() }
    s.notice?.let { n ->
        androidx.compose.runtime.LaunchedEffect(n) { kotlinx.coroutines.delay(4_000); vm.clearNotice() }
    }

    if (full && s.playing != null) {
        FullTv(s, vm, onFullscreen)
        return
    }
    // While a channel plays, the list gets the room: the header and source rows fold into one line.
    var showSources by rememberSaveable { mutableStateOf(false) }
    val compact = s.playing != null && !showSources

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        if (compact) Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${s.sources.firstOrNull { it.id == s.selectedId }?.name ?: "TV"} · ${s.total} channels", color = AV.TextMuted, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            AppsMenu(vm, small = true)
            TextButton(onClick = { showSources = true }) { Text("Lists ▾", color = AV.Amber, fontSize = 12.sp) }
        }
        if (!compact) Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("TV", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = AV.Text)
                Text(
                    s.notice ?: if (s.sources.isEmpty()) "Your IPTV playlists (M3U)" else "${s.total} channels" + if (s.truncated) " (first ${M3uParser.DEFAULT_LIMIT})" else "",
                    color = if (s.notice != null) AV.Amber else AV.TextMuted, fontSize = 13.sp
                )
            }
            if (s.playing != null) TextButton(onClick = { showSources = false }) { Text("Hide ▴", color = AV.Amber) }
            AppsMenu(vm)
            TextButton(onClick = { adding = true }) { Text("+ Add", color = AV.Amber) }
        }

        val mine = s.sources.filter { !it.preset }
        if (!compact) {
        val free = s.sources.filter { it.preset }
        Spacer(Modifier.height(6.dp))
        if (mine.isNotEmpty()) {
            Text("Your playlists", color = AV.TextMuted, fontSize = 11.sp)
            ChipRow(mine.map { it.id.toString() to it.name }, s.selectedId?.toString() ?: "") { vm.select(it.toLong()) }
        }
        if (s.freeListsOn) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Free channels (no login, third-party)", color = AV.TextMuted, fontSize = 11.sp, modifier = Modifier.weight(1f).padding(top = 4.dp))
                TextButton(onClick = { vm.setFreeLists(false) }) { Text("Turn off", color = AV.TextMuted, fontSize = 11.sp) }
            }
            ChipRow(free.map { it.id.toString() to it.name }, s.selectedId?.toString() ?: "") { vm.select(it.toLong()) }
        } else {
            Column(
                Modifier.fillMaxWidth().padding(top = 6.dp).background(AV.Surface, RoundedCornerShape(12.dp)).border(1.dp, AV.Line, RoundedCornerShape(12.dp)).padding(12.dp)
            ) {
                Text("Free channel lists", color = AV.Text, fontWeight = FontWeight.SemiBold)
                Text(
                    "Transmission TV (our curated lineup) plus six public playlists (IPTV-Org, Free-TV, Pluto TV US, Samsung TV Plus US). All third-party and unofficial: " +
                        "AudioVerse doesn't host or vouch for them, channels come and go, and loading them shows your IP address to the list and stream hosts.",
                    color = AV.TextMuted, fontSize = 12.sp
                )
                TextButton(onClick = { vm.setFreeLists(true) }) { Text("Turn on free lists", color = AV.Amber) }
            }
        }

        }
        val current = s.sources.firstOrNull { it.id == s.selectedId }
        if (current == null) {
            Spacer(Modifier.height(10.dp))
            if (mine.none { !it.home && !it.tablo }) AddSourceCard(vm, onDone = {})
            else Text("Pick a playlist above.", color = AV.TextMuted)
            return@Column
        }
        if (!compact) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    current.home -> "Live TV from your home server (antenna tuners). Each channel uses one tuner while it plays; ✕ frees it."
                    current.tablo -> "Antenna straight from Tablo2Plex on your Mac (home Wi-Fi or Tailscale only), no Emby needed. 4 tuners installed; free tuners can't be read, so a busy Tablo shows as a refused channel." +
                        (s.decoders?.let { d -> if (d.ok) " This device can decode antenna TV." else " This device lacks " + listOfNotNull("MPEG-2 video".takeIf { !d.mpeg2 }, "Dolby AC-3 sound".takeIf { !d.ac3 }).joinToString(" and ") + ": antenna channels may fail here (streaming channels are fine)." } ?: "")
                    current.id == com.jaygordonai.audioverse.app.iptv.TransmissionTv.ID ->
                        "AudioVerse's own lineup (Philadelphia, News, Hip-Hop, R&B / Soul, Gospel, African American, Caribbean, Africa), built on this device from public lists. Refreshes every 12 h; Reload to rebuild."
                    current.preset -> "Public list, unofficial and community-run: some channels may be offline"
                    current.xtream -> (s.account?.let { "Xtream login · $it" } ?: "Xtream Codes login, saved encrypted on this device") + if (current.plainHttp) ". ⚠ The server is http://, so the login travels unencrypted." else ""
                    current.addon -> "Custom add-on (third-party). Its publisher picks the channels and sees which ones you open; AudioVerse doesn't vet it."
                    current.plainHttp -> "⚠ This link is http://, so your login travels unencrypted. Use an https link if your provider has one."
                    else -> "Saved encrypted on this device"
                },
                color = if (current.plainHttp) AV.Warn else AV.TextMuted, fontSize = 11.sp, modifier = Modifier.weight(1f)
            )
            if (current.tablo) {
                if (s.tablo != null) TextButton(onClick = { guideView = !guideView }) { Text(if (guideView) "List" else "Guide", color = AV.Amber, fontSize = 12.sp) }
                TextButton(onClick = { tabloAddr = true }) { Text("Address", color = AV.Amber, fontSize = 12.sp) }
            }
            TextButton(onClick = vm::reload) { Text(if (current.addon) "Refresh" else "Reload", color = AV.Amber, fontSize = 12.sp) }
            if (!current.preset && !current.home && !current.tablo) TextButton(onClick = { removing = current.id }) { Text("Remove", color = AV.TextMuted, fontSize = 12.sp) }
        }
        if (!compact && !current.home && !current.tablo && s.error == null && !s.loading) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                s.epgStatus ?: if (s.health.isNotEmpty() && !s.checking) "● working  ● offline  ● unsupported" else "",
                color = AV.TextMuted, fontSize = 11.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (s.checking) TextButton(onClick = vm::stopChecking) { Text("Stop check", color = AV.Amber, fontSize = 12.sp) }
            else TextButton(onClick = vm::checkChannels) { Text("Check channels", color = AV.Amber, fontSize = 12.sp) }
            if (!current.preset && !current.xtream && current.id != com.jaygordonai.audioverse.app.iptv.TransmissionTv.ID) TextButton(onClick = { guideFor = current.id }) { Text("Guide link", color = AV.Amber, fontSize = 12.sp) }
            if (current.addon) TextButton(onClick = { exporting = true }) { Text("Export", color = AV.Amber, fontSize = 12.sp) }
        }
        if (!compact && (s.hiddenAdult > 0 || s.showAdult)) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (s.showAdult) "Adult channels shown" else "${s.hiddenAdult} adult channels hidden",
                color = AV.TextMuted, fontSize = 11.sp, modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { vm.setShowAdult(!s.showAdult) }) { Text(if (s.showAdult) "Hide" else "Show", color = AV.TextMuted, fontSize = 12.sp) }
        }

        s.playing?.let { ch ->
            TvPlayer(vm, s.vlc, onFullscreen, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).background(Color.Black))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(ch.name, color = AV.Text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        s.playError ?: listOfNotNull(if (s.buffering) "Loading…" else ch.group, s.feed).joinToString(" · "),
                        color = if (s.playError != null) AV.Warn else AV.TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                SmallText("◀ CH") { vm.step(-1) }
                SmallText("CH ▶") { vm.step(1) }
                SmallText("⛶") { onFullscreen(true) }
                SmallText("✕") { vm.stop() }
            }
        }

        when {
            s.loading -> Text("Loading channels…", color = AV.TextMuted, modifier = Modifier.padding(top = 10.dp))
            s.error != null -> Column(Modifier.padding(top = 10.dp)) {
                Text(s.error!!, color = AV.Warn, fontSize = 13.sp)
                if (current.tablo && vm.tabloHost() == null) TextButton(onClick = { tabloAddr = true }) { Text("Set the Tablo2Plex address", color = AV.Amber) }
                s.failover?.let { id -> TextButton(onClick = { vm.select(id) }) { Text(if (id == com.jaygordonai.audioverse.app.tv.TabloDirect.ID) "Try Antenna · Tablo direct" else "Try Home TV · Emby", color = AV.Amber) } }
            }
            current.tablo && guideView && s.tablo != null -> Column {
                if (s.playError != null && s.failover != null) TextButton(onClick = { vm.select(s.failover!!) }) { Text("Try Home TV · Emby instead", color = AV.Amber, fontSize = 12.sp) }
                val chips = listOf(ALL to "All (${s.total})") + s.groups.map { (g, n) -> g to "$g ($n)" }
                ChipRow(chips, s.group ?: ALL) { vm.setGroup(if (it == ALL) null else it) }
                TvGuide(s, vm)
            }
            else -> ChannelBrowser(s, vm)
        }
    }

    if (adding) {
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("Add a playlist") },
            text = { AddSourceCard(vm, onDone = { adding = false }, inDialog = true) },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { adding = false }) { Text("Close") } }
        )
    }
    if (tabloAddr) {
        var addr by remember { mutableStateOf(vm.tabloHosts().ifEmpty { vm.tabloSuggestion() ?: "" }) }
        var err by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { tabloAddr = false },
            title = { Text("Tablo2Plex addresses") },
            text = {
                Column {
                    Text("One per line: each home network's address for the Mac Mini, plus its Tailscale address, all with port 8181. AudioVerse tries them in order (the last one that worked first), so switching Wi-Fi needs no retyping. Tablo2Plex has no password, so internet addresses are refused.", fontSize = 13.sp)
                    OutlinedTextField(addr, { addr = it.take(400); err = null }, singleLine = false, minLines = 3, placeholder = { Text("192.168.86.20:8181\n192.168.1.20:8181\n100.x.x.x:8181") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), colors = fieldColors())
                    vm.tabloWorking()?.let { Text("Last connected: $it", color = AV.TextMuted, fontSize = 12.sp) }
                    err?.let { Text(it, color = AV.Warn, fontSize = 12.sp) }
                }
            },
            confirmButton = { TextButton(onClick = { err = vm.setTabloHost(addr); if (err == null) tabloAddr = false }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { tabloAddr = false }) { Text("Cancel") } }
        )
    }
    guideFor?.let { id ->
        var link by remember { mutableStateOf(vm.guideLink(id)) }
        var err by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { guideFor = null },
            title = { Text("TV guide link (XMLTV)") },
            text = {
                Column {
                    Text("Paste an XMLTV guide link (.xml or .xml.gz) whose channel IDs match this list's tvg-id tags. Leave it empty to remove the guide. Xtream logins find their guide automatically.", fontSize = 13.sp)
                    OutlinedTextField(link, { link = it.take(2000); err = null }, singleLine = true, placeholder = { Text("https://…/guide.xml") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), colors = fieldColors())
                    err?.let { Text(it, color = AV.Warn, fontSize = 12.sp) }
                }
            },
            confirmButton = { TextButton(onClick = { err = vm.setGuide(id, link); if (err == null) guideFor = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { guideFor = null }) { Text("Cancel") } }
        )
    }
    if (exporting) {
        val context = LocalContext.current
        AlertDialog(
            onDismissRequest = { exporting = false },
            title = { Text("Export your add-ons?") },
            text = { Text("Shares your add-on links (never your M3U links or Xtream logins) so you can import them on another device: paste them into + Add → Paste a list. A configured add-on's link can contain your account key for that add-on, so send it only to yourself.") },
            confirmButton = {
                TextButton(onClick = {
                    exporting = false
                    vm.exportAddons()?.let { json ->
                        context.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, json), "Export add-ons"))
                    }
                }) { Text("Share") }
            },
            dismissButton = { TextButton(onClick = { exporting = false }) { Text("Cancel") } }
        )
    }
    removing?.let { id ->
        val name = s.sources.firstOrNull { it.id == id }?.name ?: ""
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove $name?") },
            text = { Text("Deletes the saved link from this phone. You can add it again later.") },
            confirmButton = { TextButton(onClick = { vm.remove(id); removing = null }) { Text("Remove", color = AV.Warn) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun ChannelBrowser(s: IptvUi, vm: IptvViewModel) {
    Column {
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = s.query, onValueChange = vm::setQuery, singleLine = true,
            placeholder = { Text("Search channels") }, modifier = Modifier.fillMaxWidth(),
            colors = fieldColors()
        )
        Spacer(Modifier.height(6.dp))
        val chips = listOf(ALL to "All (${s.total})") + s.groups.map { (g, n) -> g to "$g ($n)" }
        ChipRow(chips, s.group ?: ALL) { vm.setGroup(if (it == ALL) null else it) }
        if (s.recent.size > 1) {
            Text("Recent", color = AV.TextMuted, fontSize = 11.sp)
            ChipRow(s.recent.map { it.index.toString() to it.name }, s.playing?.index?.toString() ?: "") { k -> s.recent.firstOrNull { it.index.toString() == k }?.let(vm::play) }
        }
        Spacer(Modifier.height(4.dp))
        if (s.visible.isEmpty()) Text("No channels match.", color = AV.TextMuted, modifier = Modifier.padding(top = 8.dp))
        val listState = rememberLazyListState()
        // Guide lines move on by the minute.
        var now by remember { mutableStateOf(System.currentTimeMillis()) }
        LaunchedEffect(s.epg.isNotEmpty()) { while (s.epg.isNotEmpty()) { kotlinx.coroutines.delay(60_000); now = System.currentTimeMillis() } }
        LaunchedEffect(s.playing?.index) {
            val i = s.visible.indexOfFirst { it.index == s.playing?.index }
            if (i >= 0 && listState.layoutInfo.visibleItemsInfo.none { it.index == i }) listState.animateScrollToItem((i - 1).coerceAtLeast(0))
        }
        LazyColumn(Modifier.fillMaxWidth(), state = listState) {
            items(s.visible, key = { it.index }) { ch ->
                ChannelRow(ch, playing = s.playing?.index == ch.index, fav = vm.favKey(ch) in s.favorites, onFav = { vm.toggleFavorite(ch) },
                    health = s.health[ch.index], guide = if (s.epg.isEmpty()) null else com.jaygordonai.audioverse.app.iptv.Epg.nowNext(s.epg[com.jaygordonai.audioverse.app.iptv.Epg.key(ch.tvgId)], now, ::guideClock)) { vm.play(ch) }
            }
            item { Spacer(Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun guideClock(t: Long): String = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(t))

@Composable
private fun ChannelRow(ch: IptvChannel, playing: Boolean, fav: Boolean = false, onFav: (() -> Unit)? = null,
                       health: com.jaygordonai.audioverse.app.iptv.Health? = null, guide: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (playing) AV.SurfaceHigh else AV.Ground)
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        health?.let { h ->
            val (color, label) = when (h) {
                com.jaygordonai.audioverse.app.iptv.Health.OK -> Color(0xFF4CAF50) to "Working"
                com.jaygordonai.audioverse.app.iptv.Health.DEAD -> Color(0xFFE5484D) to "Offline"
                com.jaygordonai.audioverse.app.iptv.Health.UNSUPPORTED -> Color(0xFF9E9E9E) to "No playable stream"
                com.jaygordonai.audioverse.app.iptv.Health.CHECKING -> AV.TextMuted to "Checking"
            }
            Text(if (h == com.jaygordonai.audioverse.app.iptv.Health.CHECKING) "○" else "●", color = color, fontSize = 12.sp,
                modifier = Modifier.padding(end = 8.dp).semantics { contentDescription = label })
        }
        Column(Modifier.weight(1f)) {
            Text(ch.name, color = if (playing) AV.Amber else AV.Text, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(guide ?: ch.group, color = AV.TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onFav != null) Text(if (fav) "★" else "☆", color = if (fav) AV.Amber else AV.TextMuted, fontSize = 20.sp,
            modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable(onClickLabel = if (fav) "Remove from favorites" else "Add to favorites", onClick = onFav).padding(horizontal = 10.dp, vertical = 4.dp))
        Text(if (playing) "ON" else "▶", color = AV.Amber, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * Paste-a-link form. The link is masked by default, typed with a password keyboard
 * (so the keyboard doesn't learn or suggest it), held only in memory and cleared after saving.
 */
@Composable
private fun AddSourceCard(vm: IptvViewModel, onDone: () -> Unit, inDialog: Boolean = false) {
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    var link by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pasting by remember { mutableStateOf(false) }
    var pasted by remember { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.addFile(it, displayName(context, it)); onDone() }
    }
    Column(
        (if (inDialog) Modifier else Modifier.fillMaxWidth().background(AV.Surface, RoundedCornerShape(16.dp)).border(1.dp, AV.Line, RoundedCornerShape(16.dp)).padding(16.dp)),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!inDialog) Text("Add a TV source", color = AV.Text, fontWeight = FontWeight.SemiBold)
        var mode by rememberSaveable { mutableStateOf("m3u") }
        ChipRow(listOf("m3u" to "M3U link / file", "xtream" to "Xtream login", "addon" to "Add-on"), mode) { mode = it }
        if (mode == "xtream") { XtreamForm(vm, onDone); return@Column }
        if (mode == "addon") { AddonForm(vm, onDone); return@Column }
        Text(
            "Paste your provider's M3U link (for example from Gamma). It's saved encrypted on this phone only and shown by name. It never goes to GitHub or into backups.",
            color = AV.TextMuted, fontSize = 12.sp
        )
        OutlinedTextField(
            value = name, onValueChange = { name = it.take(30) }, singleLine = true,
            label = { Text("Name (e.g. Gamma)") }, modifier = Modifier.fillMaxWidth(), colors = fieldColors()
        )
        OutlinedTextField(
            value = link, onValueChange = { link = it; error = null }, singleLine = true,
            label = { Text("M3U link") }, modifier = Modifier.fillMaxWidth(), colors = fieldColors(),
            visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = { TextButton(onClick = { show = !show }) { Text(if (show) "Hide" else "Show", color = AV.Amber, fontSize = 12.sp) } }
        )
        if (M3uParser.isPlainHttp(link)) {
            Text("This link is http://: your login will travel unencrypted. Use https if your provider offers it.", color = AV.Warn, fontSize = 12.sp)
        }
        error?.let { Text(it, color = AV.Warn, fontSize = 12.sp) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = link.isNotBlank(), onClick = {
                val err = vm.addLink(name, link)
                if (err == null) { link = ""; name = ""; show = false; onDone() } else error = err
            }) { Text("Save link") }
            OutlinedButton(onClick = {
                pick.launch(arrayOf("audio/x-mpegurl", "audio/mpegurl", "application/x-mpegurl", "application/vnd.apple.mpegurl", "text/plain", "application/octet-stream"))
            }) { Text("Pick file", color = AV.Amber) }
        }
        TextButton(onClick = { pasting = !pasting }) {
            Text(if (pasting) "Hide paste box" else "Paste a list (M3U text or several links)", color = AV.Amber, fontSize = 13.sp)
        }
        if (pasting) {
            Text(
                "Paste M3U text, or one link per line (optionally \"Name, link\"). Playlist links are saved one by one; single stream links become one channel list. " +
                    "A .txt file of links works with Pick file too.",
                color = AV.TextMuted, fontSize = 11.sp
            )
            OutlinedTextField(
                value = pasted, onValueChange = { pasted = it.take(200_000) },
                label = { Text("Paste here") }, minLines = 3, maxLines = 6, modifier = Modifier.fillMaxWidth(), colors = fieldColors(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
            )
            Button(enabled = pasted.isNotBlank(), onClick = {
                val msg = vm.importText(pasted, name.ifBlank { "Pasted list" })
                if (!msg.startsWith("No ")) { pasted = ""; name = ""; pasting = false; onDone() } else error = msg
            }) { Text("Import list") }
        }
    }
}

/** Xtream Codes login: server, username, password. Tested before saving; the password field is masked. */
@Composable
private fun XtreamForm(vm: IptvViewModel, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var server by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    var ok by remember { mutableStateOf<String?>(null) }
    Text("Your IPTV provider's Xtream Codes details. Live channels come with the provider's categories and TV guide. Saved encrypted on this phone only and sent only to that server.", color = AV.TextMuted, fontSize = 12.sp)
    OutlinedTextField(name, { name = it.take(30) }, singleLine = true, label = { Text("Name (optional)") }, modifier = Modifier.fillMaxWidth(), colors = fieldColors())
    OutlinedTextField(server, { server = it.take(200); msg = null; ok = null }, singleLine = true, label = { Text("Server (e.g. http://provider.example:8080)") }, modifier = Modifier.fillMaxWidth(), colors = fieldColors(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
    OutlinedTextField(user, { user = it.take(120); msg = null; ok = null }, singleLine = true, label = { Text("Username") }, modifier = Modifier.fillMaxWidth(), colors = fieldColors(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation())
    OutlinedTextField(pass, { pass = it.take(120); msg = null; ok = null }, singleLine = true, label = { Text("Password") }, modifier = Modifier.fillMaxWidth(), colors = fieldColors(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = { TextButton(onClick = { show = !show }) { Text(if (show) "Hide" else "Show", color = AV.Amber, fontSize = 12.sp) } })
    if (server.trim().let { it.startsWith("http://", true) || (it.isNotEmpty() && !it.contains("://")) })
        Text("http:// server: your username and password travel unencrypted on every channel change. Use the provider's https address if it has one, and prefer home Wi-Fi.", color = AV.Warn, fontSize = 12.sp)
    ok?.let { Text("✓ $it", color = AV.Amber, fontSize = 12.sp) }
    msg?.let { Text(it, color = AV.Warn, fontSize = 12.sp) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = !busy && server.isNotBlank() && user.isNotBlank() && pass.isNotEmpty(), onClick = {
            busy = true; scope.launch { val (e, a) = vm.testXtream(server, user, pass); msg = e; ok = a; busy = false }
        }) { Text(if (busy) "Testing…" else "Test connection", color = AV.Amber) }
        Button(enabled = !busy && server.isNotBlank() && user.isNotBlank() && pass.isNotEmpty(), onClick = {
            busy = true; scope.launch {
                val e = vm.addXtream(name, server, user, pass); busy = false
                if (e == null) { pass = ""; user = ""; server = ""; onDone() } else msg = e
            }
        }) { Text("Save") }
    }
}

/** A custom add-on: one https:// or stremio:// manifest link. Checked before saving. */
@Composable
private fun AddonForm(vm: IptvViewModel, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var link by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    Text(
        "Paste a TV add-on link ending in /manifest.json (https:// or stremio://). AudioVerse includes no add-ons and doesn't check what they offer: " +
            "the add-on's publisher chooses the channels, sees which ones you open, and is responsible for having the rights to them. Add only ones you trust.",
        color = AV.TextMuted, fontSize = 12.sp
    )
    OutlinedTextField(name, { name = it.take(30) }, singleLine = true, label = { Text("Name (optional)") }, modifier = Modifier.fillMaxWidth(), colors = fieldColors())
    OutlinedTextField(link, { link = it.take(2000); msg = null }, singleLine = true, label = { Text("Add-on link") }, modifier = Modifier.fillMaxWidth(), colors = fieldColors(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
    msg?.let { Text(it, color = AV.Warn, fontSize = 12.sp) }
    Button(enabled = !busy && link.isNotBlank(), onClick = {
        busy = true; scope.launch {
            val e = vm.addAddon(name, link); busy = false
            if (e == null) { link = ""; name = ""; onDone() } else msg = e
        }
    }) { Text(if (busy) "Checking…" else "Add add-on") }
    Text("Have an export from another device? Use M3U link / file → Paste a list.", color = AV.TextMuted, fontSize = 11.sp)
}

/**
 * Full-screen TV: swipe up / down to change channel, tap for the channel bar, ☰ for the list
 * (stays full screen). Back closes the list, then leaves full screen.
 */
@Composable
private fun FullTv(s: IptvUi, vm: IptvViewModel, onFullscreen: (Boolean) -> Unit) {
    var panel by remember { mutableStateOf(false) }
    var bar by remember { mutableStateOf(true) }
    var poke by remember { mutableIntStateOf(0) }
    LaunchedEffect(poke, s.playing?.index) { bar = true; kotlinx.coroutines.delay(4_000); bar = false }
    androidx.activity.compose.BackHandler(enabled = panel) { panel = false }
    val panelNow by rememberUpdatedState(panel)
    // Gestures are read on the way down (Initial pass) without consuming, so the player's own controls still work.
    Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var dy = 0f; var dx = 0f
                do {
                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                    ev.changes.firstOrNull { it.id == down.id }?.let { dy += it.position.y - it.previousPosition.y; dx += it.position.x - it.previousPosition.x }
                } while (ev.changes.any { it.pressed })
                when {
                    panelNow -> Unit
                    kotlin.math.abs(dy) > 120 && kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.5f -> vm.step(if (dy < 0) 1 else -1)
                    kotlin.math.abs(dy) < 20 && kotlin.math.abs(dx) < 20 -> poke++
                }
            }
        }) {
        TvPlayer(vm, s.vlc, onFullscreen, Modifier.fillMaxSize())
        if (bar || s.playError != null) Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color(0xAA000000)).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(s.playing?.name ?: "", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(s.playError ?: if (s.buffering) "Loading…" else "${s.playing?.group ?: ""} · swipe up/down to change channel", color = if (s.playError != null) AV.Warn else Color(0xCCFFFFFF), fontSize = 12.sp, maxLines = 1)
            }
            TvBtn("◀ CH") { vm.step(-1) }
            TvBtn("CH ▶") { vm.step(1) }
            TvBtn("☰ Channels") { panel = true }
            TvBtn("✕") { onFullscreen(false) }
        }
        if (panel) Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxHeight().clickable { panel = false })
            Column(Modifier.fillMaxHeight().width(340.dp).background(Color(0xEE0E0F12)).padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s.group ?: "All channels", color = AV.Text, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = { panel = false }) { Text("Close", color = AV.Amber) }
                }
                val chips = listOf(ALL to "All") + s.groups.map { (g, n) -> g to "$g ($n)" }
                ChipRow(chips, s.group ?: ALL) { vm.setGroup(if (it == ALL) null else it) }
                if (s.recent.size > 1) ChipRow(s.recent.map { it.index.toString() to "↺ " + it.name }, s.playing?.index?.toString() ?: "") { k -> s.recent.firstOrNull { it.index.toString() == k }?.let(vm::play) }
                val st = rememberLazyListState(initialFirstVisibleItemIndex = s.visible.indexOfFirst { it.index == s.playing?.index }.coerceAtLeast(0))
                LazyColumn(Modifier.fillMaxWidth().weight(1f), state = st) {
                    items(s.visible, key = { it.index }) { ch -> ChannelRow(ch, playing = s.playing?.index == ch.index, fav = vm.favKey(ch) in s.favorites, onFav = { vm.toggleFavorite(ch) }) { vm.play(ch) } }
                }
            }
        }
    }
}

@Composable
private fun TvBtn(label: String, onClick: () -> Unit) {
    Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 6.dp).clip(RoundedCornerShape(16.dp)).background(Color(0x33FFFFFF)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp))
}

@OptIn(UnstableApi::class)
@Composable
private fun TvPlayer(vm: IptvViewModel, useVlc: Boolean, onFullscreen: (Boolean) -> Unit, modifier: Modifier) {
    val onFull by rememberUpdatedState(onFullscreen)
    if (useVlc) {
        // Antenna channel through libVLC (no on-screen controls; the channel bar above has CH / full screen / ✕).
        AndroidView(
            factory = { c -> org.videolan.libvlc.util.VLCVideoLayout(c).apply { setBackgroundColor(AColor.BLACK); vm.vlc.attach(this) } },
            onRelease = { vm.vlc.detach(it) },
            modifier = modifier
        )
        return
    }
    AndroidView(
        factory = { c ->
            PlayerView(c).apply {
                useController = true
                setShowNextButton(false)
                setShowPreviousButton(false)
                setShutterBackgroundColor(AColor.BLACK)
                setFullscreenButtonClickListener { isFull -> onFull(isFull) }
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
        },
        update = { it.player = vm.player },
        onRelease = { it.player = null },
        modifier = modifier
    )
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = AV.Amber, unfocusedBorderColor = AV.Line,
    focusedTextColor = AV.Text, unfocusedTextColor = AV.Text, cursorColor = AV.Amber
)

private fun displayName(context: android.content.Context, uri: Uri): String? = try {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    }
} catch (e: Exception) { null }

/**
 * Opens the official Tablo TV app (4th-gen Tablo): phone launcher, else the Google TV / Onn
 * (leanback) launcher, else its Play Store page. AudioVerse never handles the Tablo login.
 */
/** Streaming apps the TV tab can launch. First package = phone/tablet app, the rest = TV-box versions. */
internal data class StreamApp(val name: String, val packages: List<String>)
internal val STREAM_APPS = listOf(
    StreamApp("Tablo", listOf(TABLO_PACKAGE)),
    StreamApp("Netflix", listOf("com.netflix.mediaclient", "com.netflix.ninja")),
    StreamApp("Hulu", listOf("com.hulu.plus", "com.hulu.livingroomplus")),
    StreamApp("Disney+", listOf("com.disney.disneyplus")),
    StreamApp("Starz", listOf("com.bydeluxe.d3.android.program.starz"))
)

/**
 * "Apps ▾": opens Tablo / Netflix / Hulu / Disney+ / Starz in their own apps. AudioVerse only starts
 * the app (no logins, no data passed); if it isn't installed, the Play Store page opens instead.
 * A playing Home TV channel is stopped first so its tuner and stream slot are free.
 */
@Composable
private fun AppsMenu(vm: IptvViewModel, small: Boolean = false) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text("Apps ▾", color = AV.Amber, fontSize = if (small) 12.sp else 14.sp) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            STREAM_APPS.forEach { app ->
                DropdownMenuItem(text = { Text(app.name + " ↗") }, onClick = { open = false; vm.stop(); openApp(ctx, app.packages) })
            }
        }
    }
}

internal fun openTablo(c: android.content.Context) = openApp(c, listOf(TABLO_PACKAGE))

internal fun openApp(c: android.content.Context, packages: List<String>) {
    val pm = c.packageManager
    val launch = packages.firstNotNullOfOrNull { pm.getLaunchIntentForPackage(it) ?: pm.getLeanbackLaunchIntentForPackage(it) }
    val pkg = packages.first()
    val tries = listOfNotNull(
        launch,
        android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")),
        android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg"))
    )
    for (i in tries) {
        try { c.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: android.content.ActivityNotFoundException) { }
    }
}

internal const val TABLO_PACKAGE = "com.nuvyyo.TabloFAST"
