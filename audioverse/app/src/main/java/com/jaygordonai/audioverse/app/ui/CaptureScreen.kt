package com.jaygordonai.audioverse.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jaygordonai.audioverse.app.capture.CaptureEngine
import com.jaygordonai.audioverse.app.capture.CaptureJob
import com.jaygordonai.audioverse.app.capture.CaptureRules
import com.jaygordonai.audioverse.app.capture.CaptureState
import com.jaygordonai.audioverse.app.theme.AV

/**
 * Library › Capture: save public X / Reddit / OK.ru / Dailymotion videos (or their audio) that you
 * have permission to download. Share a post to AudioVerse from the X, Reddit or browser app, or paste a link.
 */
@Composable
fun CaptureScreen(onPlayAudio: (Uri, String) -> Unit, onOpenVideo: (Uri, String) -> Unit) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val jobs by CaptureEngine.jobs.collectAsState()
    val engine by CaptureEngine.engine.collectAsState()
    val shared by CaptureEngine.sharedLink.collectAsState()
    var link by remember { mutableStateOf("") }
    var audio by remember { mutableStateOf(false) }
    var format by remember { mutableStateOf("best") }
    var ok by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    LaunchedEffect(Unit) { CaptureEngine.attach(ctx); CaptureEngine.prepare() }
    LaunchedEffect(shared) { shared?.let { link = it; CaptureEngine.sharedLink.value = null; err = null } }

    LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Column(Modifier.fillMaxWidth().padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Share a video or playlist to AudioVerse from YouTube, X, Reddit, Rumble or your browser, or paste its link. Spotify can't be saved (DRM).", color = AV.TextMuted, fontSize = 13.sp)
                OutlinedTextField(
                    value = link, onValueChange = { link = it.take(2000); err = null }, singleLine = true,
                    placeholder = { Text("youtu.be/…  ·  rumble.com/v…  ·  ok.ru/video/…") },
                    trailingIcon = {
                        TextButton(onClick = { clip.getText()?.text?.let { t -> link = (CaptureRules.findIn(t) ?: t.trim()).take(2000) } }) { Text("Paste", color = AV.Amber, fontSize = 12.sp) }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Pick("Video", !audio) { audio = false; format = "best" }
                    Pick("Audio only", audio) { audio = true; format = "mp3" }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val opts = if (audio) CaptureRules.AUDIO.map { it to it.uppercase() } else listOf("best" to "Best", "1080" to "1080p", "720" to "720p", "480" to "480p")
                    opts.forEach { (v, l) -> Pick(l, format == v) { format = v } }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { ok = !ok }) {
                    Checkbox(checked = ok, onCheckedChange = { ok = it }, colors = CheckboxDefaults.colors(checkedColor = AV.Amber))
                    Text("I own this media or have permission to download it, and the source allows downloading.", color = AV.Text, fontSize = 12.sp)
                }
                Button(onClick = {
                    if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                        notify.launch(Manifest.permission.POST_NOTIFICATIONS)
                    err = CaptureEngine.add(CaptureRules.findIn(link) ?: link, audio, format, ok)
                    if (err == null) link = ""
                }, modifier = Modifier.fillMaxWidth()) { Text("Add to capture queue") }
                err?.let { Text(it, color = AV.Warn, fontSize = 12.sp) }
                val eng = when {
                    engine.updating -> "Updating the download engine…"
                    engine.preparing -> "Preparing the download engine (first time takes a few seconds)…"
                    engine.error != null -> engine.error!!
                    engine.ready -> "Engine ready · yt-dlp ${engine.version ?: ""}"
                    else -> "Engine starts when you add a link"
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(eng, color = if (engine.error != null) AV.Warn else AV.TextMuted, fontSize = 11.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { CaptureEngine.updateEngine() }, enabled = !engine.updating && !engine.preparing) { Text("Update engine", color = AV.Amber, fontSize = 12.sp) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Queue", color = AV.Text, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    if (jobs.any { !it.active }) TextButton(onClick = { CaptureEngine.clearFinished() }) { Text("Clear finished", color = AV.TextMuted, fontSize = 12.sp) }
                }
                if (jobs.isEmpty()) Text("Nothing captured yet. Videos save to Download › AudioVerse Capture, audio to Music › AudioVerse Capture.", color = AV.TextMuted, fontSize = 12.sp)
            }
        }
        items(jobs.reversed(), key = { it.id }) { j -> JobRow(j, onPlayAudio, onOpenVideo) }
        item { Box(Modifier.height(80.dp)) }
    }
}

@Composable
private fun Pick(label: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(16.dp)).background(if (on) AV.Amber.copy(alpha = 0.18f) else AV.Surface)
            .border(1.dp, if (on) AV.Amber else AV.Line, RoundedCornerShape(16.dp)).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) { Text(label, color = if (on) AV.Amber else AV.Text, fontSize = 13.sp) }
}

@Composable
private fun JobRow(j: CaptureJob, onPlayAudio: (Uri, String) -> Unit, onOpenVideo: (Uri, String) -> Unit) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(AV.Surface).padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(j.outputName?.let { CaptureRules.title(it) } ?: j.label, color = AV.Text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text((if (j.audio) j.format.uppercase() else if (j.format == "best") "VIDEO" else j.format + "p") + " · " + j.state.name.lowercase(),
                color = when (j.state) { CaptureState.ERROR -> AV.Warn; CaptureState.DONE -> AV.Good; else -> AV.TextMuted }, fontSize = 11.sp)
        }
        if (j.state == CaptureState.RUNNING) LinearProgressIndicator(progress = { j.progress }, modifier = Modifier.fillMaxWidth(), color = AV.Amber)
        Text(j.message, color = if (j.state == CaptureState.ERROR) AV.Warn else AV.TextMuted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            when (j.state) {
                CaptureState.QUEUED, CaptureState.RUNNING -> TextButton(onClick = { CaptureEngine.cancel(j.id) }) { Text("Cancel", color = AV.TextMuted, fontSize = 12.sp) }
                CaptureState.ERROR, CaptureState.CANCELLED -> TextButton(onClick = { CaptureEngine.retry(j.id) }) { Text("Retry", color = AV.Amber, fontSize = 12.sp) }
                CaptureState.DONE -> {
                    val uri = j.outputUri
                    if (uri != null) {
                        val name = j.outputName ?: "Capture"
                        TextButton(onClick = { if (j.audio) onPlayAudio(uri, name) else onOpenVideo(uri, CaptureRules.title(name)) }) { Text(if (j.audio) "Play" else "Watch", color = AV.Amber, fontSize = 12.sp) }
                        TextButton(onClick = { CaptureEngine.shareIntentFor(j)?.let { runCatching { ctx.startActivity(Intent.createChooser(it, "Share")) } } }) { Text("Share", color = AV.Amber, fontSize = 12.sp) }
                    }
                }
            }
        }
    }
}
