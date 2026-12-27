package com.jaygordonai.audioverse.app.ui

import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jaygordonai.audioverse.app.remote.RemoteHub
import com.jaygordonai.audioverse.app.remote.RemoteServer
import com.jaygordonai.audioverse.app.theme.AV
import com.jaygordonai.audioverse.app.tv.TvMode

/** TV Mode setting, letting a phone control this device, and the way into the phone remote. */
@Composable
internal fun TvModeDialog(onOpen: () -> Unit, onRemote: () -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val r by RemoteHub.ui.collectAsStateWithLifecycle()
    var mode by remember { mutableStateOf(TvMode.setting(ctx)) }
    val isTv = remember { TvMode.isTvDevice(ctx) }
    DisposableEffect(Unit) { onDispose { RemoteHub.hideCode() } }   // a code never outlives this screen
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { RemoteHub.setHosting(true) }
    AlertDialog(
        onDismissRequest = onClose, containerColor = AV.Surface,
        title = { Text("TV Mode & phone remote", color = AV.Text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = onOpen, modifier = Modifier.tvFocus()) { Text("Open TV Mode now") }
                TvMode.Setting.entries.forEach { m ->
                    Row(Modifier.fillMaxWidth().tvFocus().clip(RoundedCornerShape(12.dp)).clickable(role = Role.RadioButton) { mode = m; TvMode.set(ctx, m) }.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = mode == m, onClick = null, modifier = Modifier.padding(8.dp))
                        Text(m.label + if (m == TvMode.Setting.AUTO) (if (isTv) " (this is one)" else " (this isn't one)") else "", color = AV.Text, fontSize = 14.sp)
                    }
                }
                Text("Let a phone control this device", color = AV.Text, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
                Row(Modifier.fillMaxWidth().tvFocus().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Switch) {
                    val need = localPerms().filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
                    if (!r.hosting && need.isNotEmpty()) ask.launch(need.toTypedArray()) else RemoteHub.setHosting(!r.hosting)
                }.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(when { !r.hosting -> "Off"; r.listening -> "On at ${r.address}, only while AudioVerse is on screen"; else -> "On, but there's no Wi-Fi or Ethernet" }, color = AV.TextMuted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Switch(checked = r.hosting, onCheckedChange = null)
                }
                if (r.listening) {
                    if (r.code != null) Column(Modifier.fillMaxWidth().background(AV.Ground, RoundedCornerShape(12.dp)).padding(14.dp)) {
                        Text("Type this on the phone", color = AV.TextMuted, fontSize = 13.sp)
                        Text(r.code!!, color = AV.Amber, fontSize = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
                        Text("Phone: AudioVerse › Video › TV › TV Mode › Control a TV. The code works once, for 3 minutes.", color = AV.TextMuted, fontSize = 12.sp)
                    } else Button(onClick = RemoteHub::showCode, modifier = Modifier.tvFocus()) { Text("Pair a phone") }
                    r.phones.forEach { (id, name) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(name + if (name in r.connected) " · connected" else "", color = AV.Text, fontSize = 14.sp, modifier = Modifier.weight(1f))
                            TextButton(onClick = { RemoteHub.forgetPhone(id) }, modifier = Modifier.tvFocus()) { Text("Remove", color = AV.Warn) }
                        }
                    }
                }
                if (!isTv) TextButton(onClick = onRemote) { Text("Control a TV from this phone ›", color = AV.Amber, fontWeight = FontWeight.SemiBold) }
            }
        },
        confirmButton = { TextButton(onClick = onClose, modifier = Modifier.tvFocus()) { Text("Done", color = AV.Amber) } }
    )
}

/** This phone as the TV's remote. Works while both devices are on the same home network. */
@Composable
internal fun RemoteScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val r by RemoteHub.ui.collectAsStateWithLifecycle()
    var pairing by remember { mutableStateOf<Pair<String, Int>?>(null) }
    var manual by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { RemoteHub.startSearch() }
    LaunchedEffect(Unit) {
        val need = localPerms().filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) ask.launch(need.toTypedArray()) else RemoteHub.startSearch()
        r.tvs.singleOrNull()?.let { RemoteHub.connect(it.first) }
    }
    DisposableEffect(Unit) { onDispose { RemoteHub.disconnect(); RemoteHub.stopSearch() } }
    BackHandler(onBack = onClose)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("TV remote", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = AV.Text)
                Text(when { r.linkedTo != null -> "Connected to ${r.linkedTo}"; r.linking -> "Connecting…"; else -> "Not connected" }, color = if (r.linkedTo != null) AV.Amber else AV.TextMuted, fontSize = 13.sp)
            }
            TextButton(onClick = onClose) { Text("Close", color = AV.Amber) }
        }
        r.error?.let { Text(it, color = AV.Warn, fontSize = 14.sp, modifier = Modifier.fillMaxWidth()) }
        if (r.linkedTo != null) RemotePad(r.tv)
        else {
            if (r.tvs.isNotEmpty()) Text("Your TVs", color = AV.TextMuted, fontSize = 13.sp, modifier = Modifier.fillMaxWidth())
            r.tvs.forEach { (id, name) -> TvRow(name, if (r.found.any { it.id == id }) "On this network" else "Open AudioVerse on it", "Connect", { RemoteHub.connect(id) }) { RemoteHub.forgetTv(id) } }
            val fresh = r.found.filter { f -> r.tvs.none { it.first == f.id } }
            Text(if (fresh.isEmpty()) (if (r.searching) "Looking for TVs on this network…" else "No other TVs found") else "Found on this network", color = AV.TextMuted, fontSize = 13.sp, modifier = Modifier.fillMaxWidth())
            fresh.forEach { f -> TvRow(f.name, f.host, "Pair", { pairing = f.host to f.port }, null) }
            Text("On the TV, in the guide: press ▲ at the top row, move to ⚙ TV Mode & phone remote, OK. Turn on Let a phone control this device, then Pair a phone.", color = AV.TextMuted, fontSize = 13.sp, modifier = Modifier.fillMaxWidth())
            TextButton(onClick = { manual = true }) { Text("Enter the TV's address instead", color = AV.Amber) }
        }
    }

    if (manual || pairing != null) {
        var addr by rememberSaveable { mutableStateOf("") }; var code by rememberSaveable { mutableStateOf("") }
        val byHand = pairing == null
        AlertDialog(
            onDismissRequest = { manual = false; pairing = null }, containerColor = AV.Surface,
            title = { Text("Pair with the TV", color = AV.Text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (byHand) OutlinedTextField(addr, { addr = it.trim().take(60) }, singleLine = true, label = { Text("Address shown on the TV") }, placeholder = { Text("192.168.1.20") })
                    OutlinedTextField(code, { code = it.uppercase().take(9) }, singleLine = true, label = { Text("8-character code") }, placeholder = { Text("K7QM-4R2T") })
                }
            },
            confirmButton = {
                TextButton(enabled = code.filter { it.isLetterOrDigit() }.length == 8 && (!byHand || addr.isNotBlank()) && !r.linking, onClick = {
                    val (h, p) = pairing ?: (addr.substringBefore(':') to (addr.substringAfter(':', "").toIntOrNull()?.takeIf { it in 1..65535 } ?: RemoteServer.PORT))
                    manual = false; pairing = null; RemoteHub.pair(h, p, code)
                }) { Text("Pair", color = AV.Amber) }
            },
            dismissButton = { TextButton(onClick = { manual = false; pairing = null }) { Text("Cancel", color = AV.TextMuted) } }
        )
    }
}

@Composable
private fun TvRow(name: String, sub: String, action: String, onClick: () -> Unit, onForget: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().background(AV.Surface, RoundedCornerShape(14.dp)).border(1.dp, AV.Line, RoundedCornerShape(14.dp)).padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(name, color = AV.Text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(sub, color = AV.TextMuted, fontSize = 12.sp) }
        onForget?.let { TextButton(onClick = it) { Text("Forget", color = AV.TextMuted, fontSize = 13.sp) } }
        TextButton(onClick = onClick) { Text(action, color = AV.Amber, fontWeight = FontWeight.Bold) }
    }
}

@Composable
private fun RemotePad(tv: com.jaygordonai.audioverse.app.remote.TvNow?) {
    var digits by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(AV.Surface, RoundedCornerShape(16.dp)).padding(14.dp)) {
        if (tv == null || !tv.on) Text("AudioVerse is open on the TV. Press any button to start TV Mode.", color = AV.TextMuted, fontSize = 14.sp)
        else {
            Text((if (tv.favorite) "★ " else "") + tv.channel.ifEmpty { "Nothing playing" }, color = AV.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(tv.error ?: tv.now.ifEmpty { tv.source }, color = if (tv.error != null) AV.Warn else AV.Text, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (tv.next.isNotEmpty()) Text("Next  ${tv.next}", color = AV.TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    val gap = Arrangement.spacedBy(12.dp)
    if (digits) Column(verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(tv?.digits?.ifEmpty { "–" } ?: "–", color = AV.Amber, fontSize = 30.sp, fontWeight = FontWeight.Bold)
        listOf("123", "456", "789", ".0✓").forEach { line -> Row(horizontalArrangement = gap) { line.forEach { c -> if (c == '✓') Key("OK", "Go to channel", "OK", 72.dp, true) else Key("$c", if (c == '.') "Point" else "$c", "N:$c", 72.dp) } } }
    } else Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Key("▲", "Up", "UP", 76.dp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Key("◀", "Left", "LEFT", 76.dp); Key("OK", "OK", "OK", 76.dp, true); Key("▶", "Right", "RIGHT", 76.dp) }
        Key("▼", "Down", "DOWN", 76.dp)
    }
    Row(horizontalArrangement = gap) { Wide("Back", "BACK"); Wide("Guide", "GUIDE"); Wide("Info", "INFO") }
    Row(horizontalArrangement = gap) { Wide("Last", "LAST"); Wide("★ Fav", "FAVORITE"); Wide("⏯", "PLAY_PAUSE", "Play or pause") }
    Row(horizontalArrangement = gap) { Wide("CH ＋", "CH_UP", "Channel up"); Wide("CH −", "CH_DOWN", "Channel down"); Wide("Mute", "MUTE") }
    Row(horizontalArrangement = gap) { Wide("VOL −", "VOL_DOWN", "Volume down"); Wide("VOL ＋", "VOL_UP", "Volume up"); Wide(if (digits) "Arrows" else "123", null) { digits = !digits } }
    Text("Volume changes the TV box, not every TV's own speakers.", color = AV.TextMuted, fontSize = 11.sp)
}

@Composable
private fun Key(label: String, say: String, cmd: String, size: Dp, strong: Boolean = false) {
    val h = LocalHapticFeedback.current
    Box(Modifier.size(size).clip(CircleShape).background(if (strong) AV.Amber else AV.Surface).border(1.dp, AV.Line, CircleShape)
        .clickable(role = Role.Button) { h.performHapticFeedback(HapticFeedbackType.TextHandleMove); RemoteHub.send(cmd) }.semantics { contentDescription = say }, contentAlignment = Alignment.Center) {
        Text(label, color = if (strong) AV.OnAmber else AV.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Wide(label: String, cmd: String?, say: String = label, onClick: () -> Unit = {}) {
    val h = LocalHapticFeedback.current
    Box(Modifier.widthIn(min = 96.dp).height(52.dp).clip(RoundedCornerShape(26.dp)).background(AV.Surface).border(1.dp, AV.Line, RoundedCornerShape(26.dp))
        .clickable(role = Role.Button) { h.performHapticFeedback(HapticFeedbackType.TextHandleMove); if (cmd != null) RemoteHub.send(cmd) else onClick() }.semantics { contentDescription = say }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
        Text(label, color = AV.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}
