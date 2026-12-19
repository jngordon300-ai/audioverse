package com.jaygordonai.audioverse.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jaygordonai.audioverse.app.player.PlayerUi
import com.jaygordonai.audioverse.app.studio.StudioChannelUi
import com.jaygordonai.audioverse.app.studio.StudioUi
import com.jaygordonai.audioverse.app.studio.StudioViewModel
import com.jaygordonai.audioverse.app.studio.StudioViewModel.Ch
import com.jaygordonai.audioverse.app.theme.AV
import com.jaygordonai.audioverse.dsp.VoiceChain

private val RecRed = Color(0xFFFF4D4D)
private val PadColors = listOf(
    Color(0xFFFF4D6A), Color(0xFFFFB36B), Color(0xFFFF6B6B), Color(0xFF6B8CFF),
    Color(0xFFFF9A6B), Color(0xFF5BE37D), Color(0xFFB36BFF), Color(0xFF34D2E0)
)

/** AudioVerse Studio: mic + voice processing, music bed, 8 pads, record the mix. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StudioScreen(s: PlayerUi, vm: StudioViewModel) {
    val st by vm.ui.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val view = LocalView.current
    var pickBed by remember { mutableStateOf(false) }
    var padMenu by remember { mutableStateOf<Int?>(null) }
    var padTake by remember { mutableStateOf<Int?>(null) }
    var rename by remember { mutableStateOf<Int?>(null) }
    var fileSlot by remember { mutableIntStateOf(-1) }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) vm.turnOn() }
    val pickClip = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && fileSlot >= 0) vm.assignPad(fileSlot, uri, displayName(ctx, uri))
        fileSlot = -1
    }
    fun turnOn() {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vm.turnOn()
        else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    DisposableEffect(st.on) { view.keepScreenOn = st.on; onDispose { view.keepScreenOn = false } }
    DisposableEffect(Unit) { onDispose { vm.onLeave() } }
    LaunchedEffect(st.message) { if (st.message != null) { kotlinx.coroutines.delay(4000); vm.clearMessage() } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Header
        Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Studio", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = AV.Text)
                Text(if (st.on) "● On · ${st.micDevice}" else "Podcast desk · mic, music bed, pads, record", color = if (st.on) AV.Good else AV.TextMuted, fontSize = 13.sp)
            }
            if (st.on) TextButton(onClick = vm::turnOff) { Text("Turn off", color = AV.TextMuted) }
        }
        SongIdButton(s)

        if (!st.on) {
            Card {
                Text("Turn on the Studio to open the microphone. It stays on only while you're on this tab, or while recording.", color = AV.TextMuted, fontSize = 13.sp)
                Button(onClick = { turnOn() }, modifier = Modifier.fillMaxWidth()) { Text("Turn on Studio") }
            }
        }

        // Record
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(AV.Surface).border(1.dp, if (st.recording) RecRed else AV.Line, RoundedCornerShape(16.dp)).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(64.dp).clip(CircleShape).background(if (st.recording) RecRed else RecRed.copy(alpha = 0.18f)).border(2.dp, RecRed, CircleShape)
                    .clickable(enabled = st.on) { vm.toggleRecording() }.semantics { contentDescription = if (st.recording) "Stop recording" else "Record" },
                contentAlignment = Alignment.Center
            ) { Text(if (st.recording) "■" else "REC", color = if (st.recording) Color.White else RecRed, fontWeight = FontWeight.Bold, fontSize = if (st.recording) 22.sp else 15.sp) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(if (st.recording) clock(st.recSeconds) else "Ready", color = AV.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(
                    when { !st.on -> "Turn the Studio on to record"; st.recording -> "Recording the whole mix · keep this screen open"; else -> "Records mic + music + pads to Recordings/AudioVerse Studio" },
                    color = AV.TextMuted, fontSize = 12.sp
                )
            }
            if (st.on) Text(if (st.speaking) "● LIVE MIC" else "mic idle", color = if (st.speaking) AV.Good else AV.TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
        st.message?.let { Text(it, color = AV.Warn, fontSize = 13.sp) }

        // Mixer
        Card {
            Row(Modifier.fillMaxWidth().height(230.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                Strip("MIC", st.mic, Color(0xFFFF4D6A), { vm.setGain(Ch.MIC, it) }, { vm.toggleMute(Ch.MIC) }, extra = {
                    Toggle("EAR", st.hearMyself, AV.Good) { vm.toggleHearMyself() }
                })
                Strip("MUSIC", st.music, Color(0xFF5BE37D), { vm.setGain(Ch.MUSIC, it) }, { vm.toggleMute(Ch.MUSIC) })
                Strip("PADS", st.pads, Color(0xFF6B8CFF), { vm.setGain(Ch.PADS, it) }, { vm.toggleMute(Ch.PADS) })
                Strip("MASTER", st.master, AV.Amber, { vm.setGain(Ch.MASTER, it) }, { vm.toggleMute(Ch.MASTER) })
            }
            Text(
                if (st.headphones) "Headphones on: tap EAR to hear yourself." else "Use headphones: on the speaker the mic also picks up the music.",
                color = AV.TextMuted, fontSize = 11.sp
            )
        }

        // Voice
        Card {
            Text("Voice", color = AV.Text, fontWeight = FontWeight.SemiBold)
            ChipRow(VoiceChain.Preset.values().map { it.name to it.label }, st.preset.name) { vm.setPreset(VoiceChain.Preset.valueOf(it)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Toggle("NOISE GATE", st.gateOn, AV.Amber) { vm.toggleGate() }
                Toggle("DUCK MUSIC", st.duck, AV.Amber) { vm.toggleDuck() }
            }
            Text("Gate mutes room noise between words. Duck lowers the music while you talk.", color = AV.TextMuted, fontSize = 11.sp)
        }

        // Music bed
        Card {
            Text("Music bed", color = AV.Text, fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(st.bed?.title ?: "No song picked", color = if (st.bed != null) AV.Text else AV.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    st.bed?.let { Text(it.artist, color = AV.TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                if (st.bed != null) {
                    Toggle(if (st.bedPlaying) "PAUSE" else "PLAY", st.bedPlaying, AV.Good) { vm.toggleBed() }
                    Spacer(Modifier.width(6.dp))
                    Toggle("LOOP", st.bedLoop, AV.Amber) { vm.toggleBedLoop() }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Toggle("PICK SONG", false, AV.Amber) { if (st.on) pickBed = true else turnOn() }
                if (st.bed != null) Toggle("CLEAR", false, AV.TextMuted) { vm.clearBed() }
            }
        }

        // Pads
        Card {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Pads", color = AV.Text, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Toggle("STOP ALL", false, AV.TextMuted) { vm.stopPads() }
            }
            for (row in 0 until 2) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (col in 0 until 4) {
                    val i = row * 4 + col
                    val p = st.padList.getOrNull(i)
                    val c = PadColors[i]
                    Column(
                        Modifier.weight(1f).height(78.dp).clip(RoundedCornerShape(12.dp)).background(c.copy(alpha = 0.18f)).border(1.5.dp, c, RoundedCornerShape(12.dp))
                            .combinedClickable(onClick = { vm.firePad(i) }, onLongClick = { padMenu = i }).padding(6.dp),
                        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(p?.name ?: "Pad ${i + 1}", color = c, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 2, textAlign = TextAlign.Center)
                        if (p != null) Text("%.1fs".format(p.seconds) + if (p.custom) " · yours" else "", color = AV.TextMuted, fontSize = 10.sp)
                    }
                }
            }
            Text("Tap to play. Hold for: record from mic, load a clip (up to 30 s), rename, reset.", color = AV.TextMuted, fontSize = 11.sp)
        }

        // Recordings
        Card {
            Text("Recordings", color = AV.Text, fontWeight = FontWeight.SemiBold)
            if (st.recordings.isEmpty()) Text("Nothing recorded yet.", color = AV.TextMuted, fontSize = 13.sp)
            st.recordings.take(10).forEach { r ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.name.removeSuffix(".m4a"), color = AV.Text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(clock(r.seconds.toFloat()), color = AV.TextMuted, fontSize = 11.sp)
                    }
                    TextButton(onClick = { openUri(ctx, r.uri, share = false) }) { Text("Play", color = AV.Amber) }
                    TextButton(onClick = { openUri(ctx, r.uri, share = true) }) { Text("Share", color = AV.Amber) }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    // ---- dialogs
    if (pickBed) BedPicker(s, onPick = { vm.pickBed(it); pickBed = false }, onClose = { pickBed = false })
    padMenu?.let { i ->
        val p = st.padList.getOrNull(i)
        AlertDialog(
            onDismissRequest = { padMenu = null },
            title = { Text(p?.name ?: "Pad ${i + 1}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    MenuLine("Record from mic (up to 30 s)") { padMenu = null; if (st.on) padTake = i else turnOn() }
                    MenuLine("Load a clip from your files") { padMenu = null; fileSlot = i; pickClip.launch(arrayOf("audio/*")) }
                    if (p?.custom == true) MenuLine("Rename") { padMenu = null; rename = i }
                    if (p?.custom == true) MenuLine("Back to the built-in sound") { padMenu = null; vm.resetPad(i) }
                }
            },
            confirmButton = {}, dismissButton = { TextButton(onClick = { padMenu = null }) { Text("Close") } }
        )
    }
    padTake?.let { i ->
        val taking = st.padTakeSlot == i
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Record into pad ${i + 1}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (taking) clock(st.padTakeSeconds) + " / 0:30" else "Uses your voice settings. Stops by itself at 30 seconds.", color = if (taking) RecRed else AV.TextMuted, fontSize = if (taking) 22.sp else 13.sp, fontWeight = if (taking) FontWeight.Bold else FontWeight.Normal)
                    if (st.padTakeSlot < 0 && st.padList.getOrNull(i)?.custom == true && !taking) Text("Saved as \"${st.padList[i].name}\".", color = AV.Good, fontSize = 13.sp)
                }
            },
            confirmButton = {
                if (taking) Button(onClick = { vm.finishPadTake() }) { Text("Stop and save") }
                else Button(onClick = { vm.startPadTake(i) }) { Text("Start recording") }
            },
            dismissButton = { TextButton(onClick = { if (taking) vm.finishPadTake(); padTake = null }) { Text("Done") } }
        )
    }
    rename?.let { i ->
        var name by remember(i) { mutableStateOf(st.padList.getOrNull(i)?.name ?: "") }
        AlertDialog(
            onDismissRequest = { rename = null },
            title = { Text("Rename pad") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it.take(16) }, singleLine = true) },
            confirmButton = { Button(onClick = { vm.renamePad(i, name.ifBlank { "Clip ${i + 1}" }); rename = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { rename = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(AV.Surface).border(1.dp, AV.Line, RoundedCornerShape(16.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) { content() }
}

@Composable
private fun Toggle(label: String, on: Boolean, color: Color, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(8.dp)).background(if (on) color.copy(alpha = 0.22f) else AV.SurfaceHigh)
            .border(1.dp, if (on) color else AV.Line, RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 7.dp)
    ) { Text(label, color = if (on) color else AV.Text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun MenuLine(label: String, onClick: () -> Unit) {
    Text(label, color = AV.Text, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(vertical = 12.dp, horizontal = 4.dp))
}

/** One channel: meter + fader + mute (+ an extra button). */
@Composable
private fun Strip(label: String, ch: StudioChannelUi, color: Color, onGain: (Float) -> Unit, onMute: () -> Unit, extra: @Composable () -> Unit = {}) {
    val gain by rememberUpdatedState(onGain)
    Column(Modifier.width(72.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Canvas(Modifier.width(6.dp).fillMaxHeight()) {
                drawRect(Color(0xFF121418), size = size)
                val l = ch.level.coerceIn(0f, 1f)
                drawRect(if (l > 0.88f) AV.Warn else AV.Good, topLeft = Offset(0f, size.height * (1 - l)), size = Size(size.width, size.height * l))
            }
            Canvas(
                Modifier.width(34.dp).fillMaxHeight()
                    .semantics { contentDescription = "$label level" }
                    .pointerInput(Unit) { detectTapGestures(onDoubleTap = { gain(0.8f) }) }
                    .pointerInput(Unit) { detectVerticalDragGestures { c, _ -> gain((1f - c.position.y / size.height).coerceIn(0f, 1f)) } }
            ) {
                val w = size.width; val h = size.height
                drawRoundRect(Color(0xFF121418), topLeft = Offset(w / 2 - 3, 0f), size = Size(6f, h), cornerRadius = CornerRadius(3f))
                val y = (1f - ch.gain) * (h - 18f) + 9f
                drawRoundRect(if (ch.muted) AV.TextMuted else color, topLeft = Offset(2f, y - 8f), size = Size(w - 4f, 16f), cornerRadius = CornerRadius(4f))
            }
        }
        Toggle(if (ch.muted) "MUTED" else "MUTE", ch.muted, RecRed, onMute)
        extra()
    }
}

@Composable
private fun BedPicker(s: PlayerUi, onPick: (com.jaygordonai.audioverse.app.player.Track) -> Unit, onClose: () -> Unit) {
    var q by remember { mutableStateOf("") }
    val list = remember(s.tracks, q) { s.tracks.filter { !it.live && (it.uri.scheme == "content" || it.uri.scheme == "file") && it.matches(q.trim()) }.take(400) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Music bed") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = q, onValueChange = { q = it.take(60) }, singleLine = true, placeholder = { Text("Search") }, modifier = Modifier.fillMaxWidth())
                if (list.isEmpty()) Text(if (s.hasPermission) "No songs on the phone match." else "Allow music access in Library first.", color = AV.TextMuted, fontSize = 12.sp)
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    itemsIndexed(list, key = { i, t -> "$i:${t.id}" }) { _, t ->
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onPick(t) }.padding(vertical = 8.dp, horizontal = 4.dp)) {
                            Text(t.title, color = AV.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(t.artist, color = AV.TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        },
        confirmButton = {}, dismissButton = { TextButton(onClick = onClose) { Text("Close") } }
    )
}

private fun clock(sec: Float): String { val t = sec.toInt().coerceAtLeast(0); return "%d:%02d".format(t / 60, t % 60) }

private fun displayName(ctx: android.content.Context, uri: Uri): String? = try {
    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
} catch (_: Exception) { null }

private fun openUri(ctx: android.content.Context, uri: Uri, share: Boolean) {
    val i = if (share) Intent.createChooser(Intent(Intent.ACTION_SEND).setType("audio/mp4").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share recording")
    else Intent(Intent.ACTION_VIEW).setDataAndType(uri, "audio/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
}
