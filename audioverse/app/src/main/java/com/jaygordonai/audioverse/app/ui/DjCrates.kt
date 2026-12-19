package com.jaygordonai.audioverse.app.ui

import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jaygordonai.audioverse.app.dj.Crate
import com.jaygordonai.audioverse.app.dj.CrateJson
import com.jaygordonai.audioverse.app.dj.CrateMatch
import com.jaygordonai.audioverse.app.dj.Crates
import com.jaygordonai.audioverse.app.dj.DeckId
import com.jaygordonai.audioverse.app.dj.DeckUi
import com.jaygordonai.audioverse.app.dj.DjUi
import com.jaygordonai.audioverse.app.dj.DjViewModel
import com.jaygordonai.audioverse.app.player.Track
import com.jaygordonai.audioverse.app.theme.AV
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Panel = Color(0xFF121418)

@Composable
private fun Chip(label: String, color: Color = AV.Text, active: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(6.dp)).background(if (active) color.copy(alpha = 0.22f) else AV.Surface)
            .border(1.dp, if (active) color else AV.Line, RoundedCornerShape(6.dp))
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) { Text(label, color = if (enabled) color else AV.TextMuted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, placeholder: String, modifier: Modifier, singleLine: Boolean = true) {
    Box(modifier.clip(RoundedCornerShape(6.dp)).background(Panel).border(1.dp, AV.Line, RoundedCornerShape(6.dp)).padding(8.dp)) {
        if (value.isEmpty()) Text(placeholder, color = AV.TextMuted, fontSize = 12.sp)
        BasicTextField(value, onChange, singleLine = singleLine, textStyle = TextStyle(color = AV.Text, fontSize = 13.sp),
            cursorBrush = SolidColor(AV.Amber), modifier = Modifier.fillMaxWidth())
    }
}

/** CRATES drawer: export Queue A/B, import a crate / m3u / Spotify CSV / pasted list, match to the library. */
@Composable
fun CratePanel(library: List<Track>, d: DjUi, vm: DjViewModel, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("My crate") }
    var paste by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<Pair<Crate, List<CrateMatch<Track>>>?>(null) }
    var pendingSave by remember { mutableStateOf("") }
    val songs = remember(library) { library.filter { !it.live } }
    val queued = d.a.queue.size + d.b.queue.size

    fun runImport(text: String, fname: String) {
        val c = CrateJson.parseAny(text, fname)
        if (c.error != null || c.tracks.isEmpty()) { err = c.error ?: "No songs found. Use one \"Artist - Title\" per line."; result = null; return }
        err = null; result = c.copy(name = c.name.ifBlank { fname.ifBlank { "Imported crate" } }) to Crates.match(c.tracks, songs, { it.title }, { it.artist })
    }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val body = pendingSave
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(body.toByteArray()) } != null }.getOrDefault(false) }
            err = if (ok) null else "Couldn't save the file"
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openInputStream(uri)?.use { s ->
                        val buf = s.readNBytesCompat(Crates.MAX_BYTES + 1)
                        if (buf.size > Crates.MAX_BYTES) null else String(buf, Charsets.UTF_8)
                    }
                }.getOrNull()
            }
            val fname = uri.lastPathSegment?.substringAfterLast('/')?.replace(Regex("""\.(avcrate\.json|json|m3u8?|txt|csv)$""", RegexOption.IGNORE_CASE), "") ?: ""
            if (text == null) err = "That file is too large or unreadable (4 MB max)." else runImport(text, fname)
        }
    }

    Column(
        Modifier.fillMaxSize().clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)).background(AV.Surface).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("DJ CRATES", color = AV.Amber, fontWeight = FontWeight.Bold, fontSize = 13.sp, letterSpacing = 2.sp)
            Text("Song lists only: no audio, file paths or logins.", color = AV.TextMuted, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Chip("CLOSE", onClick = onClose)
        }
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // ---- left: export + import
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("EXPORT QUEUES (A: ${d.a.queue.size} · B: ${d.b.queue.size})", color = AV.TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Field(name, { name = it.take(60) }, "Crate name", Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip("SAVE .JSON", AV.Amber, enabled = queued > 0) { pendingSave = CrateJson.write(name, vm.crateTracks()); save.launch(Crates.fileName(name, ".avcrate.json")) }
                    Chip(".M3U8", enabled = queued > 0) { pendingSave = Crates.toM3u(name, vm.crateTracks()); save.launch(Crates.fileName(name, ".m3u8")) }
                    Chip("SHARE LIST", enabled = queued > 0) {
                        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, name).putExtra(Intent.EXTRA_TEXT, Crates.toText(name, vm.crateTracks()))
                        runCatching { ctx.startActivity(Intent.createChooser(i, "Share crate")) }
                    }
                }
                Text("IMPORT", color = AV.TextMuted, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip("OPEN FILE…", AV.Amber) { open.launch(arrayOf("application/json", "text/*", "audio/x-mpegurl", "audio/mpegurl", "application/octet-stream", "*/*")) }
                    Chip("MATCH PASTED", enabled = paste.isNotBlank()) { runImport(paste.take(400_000), "Pasted crate") }
                }
                Field(paste, { paste = it.take(400_000) }, "Paste: one \"Artist - Title\" per line, an .m3u, or a Spotify CSV", Modifier.fillMaxWidth().weight(1f), singleLine = false)
                err?.let { Text(it, color = AV.Warn, fontSize = 12.sp) }
            }
            // ---- right: match result
            Column(Modifier.weight(1.2f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val r = result
                if (r == null) Text("Open a crate (.avcrate.json from the browser or another phone), an .m3u, a Spotify CSV, or paste a list. Songs are matched to the music on this phone.", color = AV.TextMuted, fontSize = 12.sp)
                else {
                    val (c, m) = r
                    val got = m.count { it.song != null }
                    Text("${c.name}: $got of ${m.size} found", color = AV.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (got > 0) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Chip("ALL → A", Color(0xFF3D9BFF)) { vm.loadCrate(m, "A", c.name); onClose() }
                        Chip("ALL → B", Color(0xFFFF5C7A)) { vm.loadCrate(m, "B", c.name); onClose() }
                        Chip("SPLIT A / B", AV.Amber) { vm.loadCrate(m, "SPLIT", c.name); onClose() }
                    }
                    val missing = m.filter { it.song == null }
                    if (missing.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${missing.size} not on this phone", color = AV.TextMuted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                        Chip("COPY MISSING") { clip.setText(AnnotatedString(Crates.toText(c.name + " (missing)", missing.map { it.t }))) }
                    }
                    if (c.skipped > 0) Text("${c.skipped} bare links skipped (a link alone has no song name).", color = AV.TextMuted, fontSize = 11.sp)
                    LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                        itemsIndexed(m) { _, x ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(if (x.song != null) "✓" else "✗", color = if (x.song != null) AV.Good else AV.Warn, fontSize = 13.sp, modifier = Modifier.width(18.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(x.t.title, color = AV.Text, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val extra = buildString {
                                        append(x.t.artist)
                                        if (x.song != null && x.how != "exact") append(" · matched: ${x.song.artist} – ${x.song.title}")
                                        if (x.t.deck.isNotEmpty()) append(" · deck ${x.t.deck}")
                                        x.t.mixOut?.let { append(" · out ${Crates.formatTime(it)}") }
                                    }
                                    Text(extra, color = AV.TextMuted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (x.song == null) Chip("Spotify", AV.Good) {
                                    val q = Uri.encode((x.t.artist + " " + x.t.title).trim())
                                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://open.spotify.com/search/$q"))) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(16 * 1024); var total = 0
    while (total < n) { val r = read(buf, 0, minOf(buf.size, n - total)); if (r < 0) break; out.write(buf, 0, r); total += r }
    return out.toByteArray()
}

/** Exact mix-point editor for one deck. */
@Composable
fun MixEditPanel(deck: DeckUi, id: DeckId, d: DjUi, vm: DjViewModel, onClose: () -> Unit) {
    var inTxt by remember { mutableStateOf(deck.mixIn?.let { Crates.formatTime(it) } ?: "") }
    var outTxt by remember { mutableStateOf(deck.mixOut?.let { Crates.formatTime(it) } ?: "") }
    var startCue by remember { mutableStateOf(d.startAtCue) }
    var sync by remember { mutableStateOf(d.syncOnMix) }
    var err by remember { mutableStateOf<String?>(null) }
    Column(
        Modifier.fillMaxSize().clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)).background(AV.Surface).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("MIX POINTS · DECK ${id.name}", color = AV.Amber, fontWeight = FontWeight.Bold, fontSize = 13.sp, letterSpacing = 2.sp, modifier = Modifier.weight(1f))
            Chip("CANCEL", onClick = onClose)
        }
        Text("${deck.track?.title ?: "No song"} · length ${Crates.formatTime(deck.durationMs)}", color = AV.TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("MIX IN", color = AV.Good, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(70.dp))
            Field(inTxt, { inTxt = it.take(12) }, "blank = start (e.g. 0:16.0)", Modifier.weight(1f))
            Text("MIX OUT", color = AV.Warn, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(70.dp))
            Field(outTxt, { outTxt = it.take(12) }, "blank = off (e.g. 3:42.5)", Modifier.weight(1f))
        }
        Text("MIX IN: where this song starts when it's mixed in. MIX OUT: when this song reaches it, the other deck starts and the ${d.fadeSeconds}s crossfade runs.", color = AV.TextMuted, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("No MIX IN set:", color = AV.TextMuted, fontSize = 12.sp)
            Chip("START FROM BEGINNING", AV.Amber, active = !startCue) { startCue = false }
            Chip("START FROM HOT CUE 1", AV.Amber, active = startCue) { startCue = true }
            Chip(if (sync) "SYNC BPM: ON" else "SYNC BPM: OFF", AV.Good, active = sync) { sync = !sync }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            err?.let { Text(it, color = AV.Warn, fontSize = 12.sp, modifier = Modifier.weight(1f)) } ?: Box(Modifier.weight(1f))
            Chip("SAVE", AV.Amber, active = true) {
                val a = Crates.parseTime(inTxt); val b = Crates.parseTime(outTxt); val dur = deck.durationMs
                when {
                    a == -1L || b == -1L -> err = "Use m:ss or m:ss.s, like 3:42.5"
                    dur > 0 && ((a ?: 0) >= dur || (b ?: 0) >= dur) -> err = "Times must be under ${Crates.formatTime(dur)}"
                    else -> { vm.setMixOptions(startCue, sync); vm.setMix(id, false, a); vm.setMix(id, true, b); onClose() }
                }
            }
        }
    }
}
