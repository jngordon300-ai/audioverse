package com.jaygordonai.audioverse.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jaygordonai.audioverse.app.player.PlayerUi
import com.jaygordonai.audioverse.app.songid.SongId
import com.jaygordonai.audioverse.app.theme.AV

/** The "Ask Claude: what song is this?" pill. Opens [SongIdDialog]. */
@Composable
fun SongIdButton(s: PlayerUi, modifier: Modifier = Modifier, compact: Boolean = false) {
    var open by remember { mutableStateOf(false) }
    Row(
        modifier.clip(RoundedCornerShape(20.dp)).background(AV.Surface).border(1.dp, AV.Amber.copy(alpha = 0.6f), RoundedCornerShape(20.dp))
            .clickable { open = true }.padding(horizontal = if (compact) 10.dp else 14.dp, vertical = if (compact) 6.dp else 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("♪?  ", color = AV.Amber, fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Text(if (compact) "What song is this?" else "Ask Claude: what song is this?", color = AV.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
    if (open) SongIdDialog(s) { open = false }
}

@Composable
fun SongIdDialog(s: PlayerUi, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val known = SongId.known(s)
    var title by remember { mutableStateOf(known?.title ?: "") }
    var artist by remember { mutableStateOf(known?.artist ?: "") }
    var note by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("What song is this?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (known != null) {
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AV.SurfaceHigh).padding(12.dp)) {
                        Text("AudioVerse is playing", color = AV.TextMuted, fontSize = 12.sp)
                        Text(known.title, color = AV.Text, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        known.artist?.let { Text(it, color = AV.Amber, fontSize = 14.sp) }
                        Text(known.source, color = AV.TextMuted, fontSize = 11.sp)
                    }
                } else {
                    Text("Nothing with a song name is playing in AudioVerse. For music around you, let Shazam listen, then type what it found.", color = AV.TextMuted, fontSize = 13.sp)
                }
                OutlinedButton(onClick = { note = "Opened " + SongId.identifyAround(ctx) + ". Tap its button to listen, then come back and type the song below." }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (SongId.hasShazam(ctx)) "Listen with Shazam" else "Identify music around me")
                }
                note?.let { Text(it, color = AV.TextMuted, fontSize = 12.sp) }
                OutlinedTextField(value = title, onValueChange = { title = it.take(80) }, singleLine = true, label = { Text("Song") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = artist, onValueChange = { artist = it.take(60) }, singleLine = true, label = { Text("Artist (optional)") }, modifier = Modifier.fillMaxWidth())
                Text("Opens Claude with the question typed in. You review it and press Send; nothing is sent before that. Claude can't hear audio, so it needs the song's name.", color = AV.TextMuted, fontSize = 11.sp)
            }
        },
        confirmButton = {
            Button(enabled = title.isNotBlank(), onClick = { SongId.askClaude(ctx, SongId.question(title.trim(), artist.trim().ifBlank { null })); onClose() }) { Text("Ask Claude") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } }
    )
}
