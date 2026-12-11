package com.jaygordonai.audioverse.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jaygordonai.audioverse.app.library.PlaylistOps
import com.jaygordonai.audioverse.app.player.PlayerUi
import com.jaygordonai.audioverse.app.player.PlayerViewModel
import com.jaygordonai.audioverse.app.radio.RadioPlus
import com.jaygordonai.audioverse.app.radio.Station
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.jaygordonai.audioverse.app.radio.StationCatalog
import com.jaygordonai.audioverse.app.theme.AV

/** Transmission Across the Diaspora: live stations play in AudioVerse's engine (DSP, lock screen, Buds). */
@Composable
fun RadioScreen(s: PlayerUi, vm: PlayerViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var mode by rememberSaveable { mutableStateOf("transmission") }
    var cat by rememberSaveable { mutableStateOf(StationCatalog.FEATURED) }
    var query by rememberSaveable { mutableStateOf("") }
    val data = remember(s.stations, s.featured) { StationCatalog.Data(s.stations, s.featured) }
    val live = s.stations.count { it.playable }

    // Radio Plus state
    var mineVersion by remember { mutableStateOf(0) }
    val mine = remember(mineVersion) { RadioPlus.myStations(context) }
    var dName by rememberSaveable { mutableStateOf("") }
    var dCountry by rememberSaveable { mutableStateOf("") }
    var dTag by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<Station>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchMsg by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    val rec by RadioPlus.rec.collectAsState()
    val sleep by RadioPlus.sleep.collectAsState()
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(rec.active, sleep.on) { while (rec.active || sleep.on) { now = System.currentTimeMillis(); delay(1000) } }

    val transView = remember(data, cat, query) { StationCatalog.filter(data, cat, query) }
    val view = when (mode) {
        "discover" -> results
        "mine" -> mine.filter { query.isBlank() || (it.name + " " + it.city).contains(query, ignoreCase = true) }
        else -> transView
    }
    val playingStation = s.nowPlaying?.takeIf { it.live }

    Column(Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        Row(Modifier.padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Radio Plus", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = AV.Text)
                Text("Transmission Across the Diaspora · $live live stations", color = AV.TextMuted, fontSize = 13.sp)
            }
            TextButton(onClick = { adding = true }) { Text("+ Add", color = AV.Amber) }
            TextButton(onClick = { vm.shuffleRadio(view) }, enabled = view.any { it.playable }) { Text("Shuffle", color = AV.Amber) }
        }
        Spacer(Modifier.height(6.dp))
        SongIdButton(s, compact = true)
        Spacer(Modifier.height(6.dp))
        ChipRow(listOf("transmission" to "Transmission", "discover" to "Discover worldwide", "mine" to "My stations (${mine.size})"), mode) { mode = it; query = "" }

        // Recorder + sleep timer
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            if (rec.active) {
                val secs = ((now - rec.startedAt) / 1000).coerceAtLeast(0)
                Text("● REC %d:%02d · %.1f MB".format(secs / 60, secs % 60, rec.bytes / 1048576.0), color = AV.Warn, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                TextButton(onClick = { RadioPlus.stopRecording() }) { Text("Stop & save", color = AV.Amber, fontSize = 12.sp) }
            } else {
                TextButton(enabled = playingStation != null, onClick = { playingStation?.let { RadioPlus.startRecording(context, it.title, it.uri.toString()) } }) {
                    Text("● Record", color = if (playingStation != null) AV.Amber else AV.TextMuted, fontSize = 12.sp)
                }
                Spacer(Modifier.weight(1f))
            }
            if (sleep.on) {
                val left = ((sleep.endsAt - android.os.SystemClock.elapsedRealtime()) / 1000).coerceAtLeast(0)
                TextButton(onClick = { RadioPlus.cancelSleep() }) { Text("Sleep %d:%02d ✕".format(left / 60, left % 60), color = AV.Amber, fontSize = 12.sp) }
            } else {
                listOf(15, 30, 60, 90).forEach { m -> SmallText("${m}m") { RadioPlus.startSleep(context, m) } }
                Text("sleep", color = AV.TextMuted, fontSize = 11.sp)
            }
        }
        if (rec.message.isNotBlank()) Text(rec.message, color = AV.TextMuted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)

        val fieldColors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = AV.Amber, unfocusedBorderColor = AV.Line,
            focusedTextColor = AV.Text, unfocusedTextColor = AV.Text, cursorColor = AV.Amber
        )
        if (mode == "discover") {
            OutlinedTextField(value = dName, onValueChange = { dName = it.take(100) }, singleLine = true, placeholder = { Text("Station or call sign (e.g. WRTI, Power 99)") }, modifier = Modifier.fillMaxWidth(), colors = fieldColors)
            Row {
                OutlinedTextField(value = dCountry, onValueChange = { dCountry = it.take(2) }, singleLine = true, placeholder = { Text("Country (US, JM)") }, modifier = Modifier.weight(1f).padding(end = 6.dp), colors = fieldColors)
                OutlinedTextField(value = dTag, onValueChange = { dTag = it.take(60) }, singleLine = true, placeholder = { Text("Genre (jazz, gospel)") }, modifier = Modifier.weight(1f), colors = fieldColors)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(enabled = !searching, onClick = {
                    searching = true; searchMsg = ""
                    scope.launch {
                        RadioPlus.search(dName, dCountry, dTag)
                            .onSuccess { results = it; searchMsg = "${it.size} stations (up to 100). Some may be offline or region-locked." }
                            .onFailure { searchMsg = "Radio Browser is unavailable right now. Try again shortly." }
                        searching = false
                    }
                }) { Text(if (searching) "Searching…" else "Search worldwide") }
                Text(searchMsg, color = AV.TextMuted, fontSize = 11.sp, modifier = Modifier.padding(start = 8.dp))
            }
        } else {
            Spacer(Modifier.height(4.dp))
            OutlinedTextField(
                value = query, onValueChange = { query = it.take(60) }, singleLine = true,
                placeholder = { Text(if (mode == "mine") "Search my stations" else "Search stations, cities, genres") },
                modifier = Modifier.fillMaxWidth(), colors = fieldColors
            )
            if (mode == "transmission") { Spacer(Modifier.height(8.dp)); ChipRow(StationCatalog.categories.map { it.key to it.label }, cat) { cat = it } }
        }
        Spacer(Modifier.height(6.dp))
        when {
            mode == "transmission" && s.stations.isEmpty() -> Text("Loading stations…", color = AV.TextMuted)
            mode == "mine" && mine.isEmpty() -> Text("No saved stations yet. Tap + Add to save a stream link.", color = AV.TextMuted, modifier = Modifier.padding(top = 8.dp))
            mode != "discover" && view.isEmpty() -> Text("No stations match.", color = AV.TextMuted, modifier = Modifier.padding(top = 8.dp))
        }
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(view, key = { i, st -> "$mode:$i:${st.url}" }) { _, st ->
                StationRow(
                    st,
                    playing = s.nowPlaying?.id == st.id,
                    favorite = PlaylistOps.contains(s.playlists, PlaylistOps.FAVORITES_ID, st.id),
                    onClick = { if (st.playable) vm.playStation(view, st) else openExternal(context, st.url) },
                    onFavorite = { vm.toggleFavorite(st.toTrack()) },
                    onAdd = { vm.askAddToPlaylist(st.toTrack()) },
                    onRemove = if (mode == "mine") ({ RadioPlus.removeStation(context, st.url); mineVersion++ }) else null
                )
            }
            item {
                Text("Record only what you have permission to record. Recordings keep going with the screen off while the station plays, and save to Music/AudioVerse Recordings.",
                    color = AV.TextMuted, fontSize = 11.sp, modifier = Modifier.padding(vertical = 12.dp))
            }
        }
    }

    if (adding) {
        var n by remember { mutableStateOf("") }
        var u by remember { mutableStateOf("") }
        var c by remember { mutableStateOf("") }
        var err by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("Add a radio station") },
            text = {
                Column {
                    Text("Use a direct, public stream link (not a website, no password in it).", fontSize = 12.sp)
                    OutlinedTextField(value = n, onValueChange = { n = it.take(80) }, singleLine = true, label = { Text("Name") })
                    OutlinedTextField(value = u, onValueChange = { u = it.take(2000) }, singleLine = true, label = { Text("Stream link (https://…)") })
                    OutlinedTextField(value = c, onValueChange = { c = it.take(80) }, singleLine = true, label = { Text("City / genre (optional)") })
                    if (err.isNotBlank()) Text(err, color = AV.Warn, fontSize = 12.sp)
                }
            },
            confirmButton = { TextButton(onClick = {
                val e = RadioPlus.addStation(context, n, u, c)
                if (e != null) err = e else { adding = false; mineVersion++; mode = "mine" }
            }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun StationRow(st: Station, playing: Boolean, favorite: Boolean, onClick: () -> Unit, onFavorite: () -> Unit, onAdd: () -> Unit, onRemove: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (playing) AV.SurfaceHigh else AV.Ground)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(st.name, color = if (playing) AV.Amber else AV.Text, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(st.city, st.tags).filter { it.isNotBlank() }.joinToString(" · "),
                color = AV.TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        if (st.playable) {
            Text("LIVE", color = AV.Amber, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            SmallText(if (favorite) "♥" else "♡", onFavorite)
            SmallText("+", onAdd)
            if (onRemove != null) SmallText("✕", onRemove)
        } else {
            Text(if (st.type == "spotify") "Spotify ↗" else "Open ↗", color = AV.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(end = 6.dp))
        }
    }
}
