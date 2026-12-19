package com.jaygordonai.audioverse.app.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.jaygordonai.audioverse.app.files.FileCategory
import com.jaygordonai.audioverse.app.files.FileKind
import com.jaygordonai.audioverse.app.files.FileSort
import com.jaygordonai.audioverse.app.files.FilesViewModel
import com.jaygordonai.audioverse.app.files.MediaFile
import com.jaygordonai.audioverse.app.theme.AV
import java.text.DateFormat
import java.util.Date

private fun mediaPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private fun granted(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

/** none / limited (selected photos only) / full */
private fun accessLevel(c: Context): String = when {
    Build.VERSION.SDK_INT >= 33 && (granted(c, Manifest.permission.READ_MEDIA_IMAGES) || granted(c, Manifest.permission.READ_MEDIA_VIDEO)) -> "full"
    Build.VERSION.SDK_INT >= 34 && granted(c, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> "limited"
    Build.VERSION.SDK_INT < 33 && granted(c, Manifest.permission.READ_EXTERNAL_STORAGE) -> "full"
    else -> "none"
}

private fun fmtSize(c: Context, b: Long) = Formatter.formatShortFileSize(c, b)
private fun fmtDur(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

/**
 * Library → Files. A gallery of the phone's photos, videos and audio with previews, storage breakdown
 * and Android's Recycle Bin. Independent AudioVerse implementation (no third-party code).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FilesScreen(fvm: FilesViewModel, onOpenVideo: (MediaFile) -> Unit, onPlayAudio: (List<MediaFile>, Int) -> Unit) {
    val ctx = LocalContext.current
    val u by fvm.ui.collectAsStateWithLifecycle()
    var access by remember { mutableStateOf(accessLevel(ctx)) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        access = accessLevel(ctx); if (access != "none") fvm.load()
    }
    var pendingWhat by remember { mutableStateOf("") }
    val sysAction = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r: ActivityResult ->
        fvm.onActionDone(r.resultCode == android.app.Activity.RESULT_OK, pendingWhat)
    }
    fun launchSys(sender: android.content.IntentSender?, what: String) {
        if (sender == null) { fvm.onActionDone(false, ""); return }
        pendingWhat = what; sysAction.launch(IntentSenderRequest.Builder(sender).build())
    }
    var preview by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(access) { if (access != "none" && !u.loaded) fvm.load() }

    if (access == "none") {
        Column(Modifier.fillMaxWidth().padding(top = 12.dp).background(AV.Surface, RoundedCornerShape(16.dp)).border(1.dp, AV.Line, RoundedCornerShape(16.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Files: your photos, videos & audio", color = AV.Text, fontWeight = FontWeight.SemiBold)
            Text("See everything with previews, how much space each type uses, and a Recycle Bin. AudioVerse only reads your media through Android; nothing is uploaded. You can choose \"Allow limited access\" to share only the photos and videos you pick.", color = AV.TextMuted, fontSize = 12.sp)
            Button(onClick = { ask.launch(mediaPermissions()) }) { Text("Allow photos, videos & audio") }
        }
        return
    }

    Column(Modifier.fillMaxSize()) {
        if (access == "limited") Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Limited access: only the photos/videos you chose.", color = AV.TextMuted, fontSize = 11.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { ask.launch(mediaPermissions()) }) { Text("Select more", color = AV.Amber, fontSize = 12.sp) }
        }
        // Storage
        val st = u.storage
        if (st.total > 0) {
            val used = st.total - st.free
            Column(Modifier.fillMaxWidth().padding(top = 6.dp).background(AV.Surface, RoundedCornerShape(12.dp)).padding(10.dp)) {
                Row { Text("Phone storage", color = AV.Text, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.weight(1f)); Text("${fmtSize(ctx, used)} of ${fmtSize(ctx, st.total)} used · ${fmtSize(ctx, st.free)} free", color = AV.TextMuted, fontSize = 11.sp) }
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(8.dp).clip(RoundedCornerShape(4.dp)).background(AV.Line)) {
                    val parts = listOf(u.bytes(FileKind.IMAGE) to Color(0xFFD5A1EA), u.bytes(FileKind.VIDEO) to AV.Amber, u.bytes(FileKind.AUDIO) to Color(0xFF5CC7AF))
                    val other = (used - parts.sumOf { it.first }).coerceAtLeast(0)
                    (parts + (other to Color(0xFF858A97))).forEach { (b, col) -> if (b > 0) Box(Modifier.weight(b.toFloat().coerceAtLeast(1f)).fillMaxSize().background(col)) }
                    if (st.free > 0) Box(Modifier.weight(st.free.toFloat()).fillMaxSize())
                }
                Text("Images ${fmtSize(ctx, u.bytes(FileKind.IMAGE))} · Videos ${fmtSize(ctx, u.bytes(FileKind.VIDEO))} · Audio ${fmtSize(ctx, u.bytes(FileKind.AUDIO))} · Apps & other ${fmtSize(ctx, (used - u.bytes(FileKind.IMAGE) - u.bytes(FileKind.VIDEO) - u.bytes(FileKind.AUDIO)).coerceAtLeast(0))}", color = AV.TextMuted, fontSize = 11.sp)
            }
        }
        Spacer(Modifier.height(6.dp))
        val cats = FileCategory.entries.filter { it != FileCategory.TRASH || Build.VERSION.SDK_INT >= 30 }
        ChipRow(cats.map { it.name to "${it.label} (${u.count(it)})" }, u.category.name) { fvm.setCategory(FileCategory.valueOf(it)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = u.query, onValueChange = fvm::setQuery, singleLine = true, placeholder = { Text("Search file or folder name", fontSize = 13.sp) },
                modifier = Modifier.weight(1f).padding(top = 4.dp),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = AV.Amber, unfocusedBorderColor = AV.Line, focusedTextColor = AV.Text, unfocusedTextColor = AV.Text, cursorColor = AV.Amber)
            )
            TextButton(onClick = { fvm.load() }, enabled = !u.loading) { Text(if (u.loading) "…" else "Refresh", color = AV.Amber, fontSize = 12.sp) }
        }
        if (u.category != FileCategory.LARGEST) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Sort", color = AV.TextMuted, fontSize = 11.sp)
            FileSort.entries.forEach { s -> TextButton(onClick = { fvm.setSort(s) }) { Text(s.label, color = if (u.sort == s) AV.Amber else AV.TextMuted, fontSize = 12.sp, fontWeight = if (u.sort == s) FontWeight.Bold else FontWeight.Normal) } }
        }
        u.message?.let { m -> Row(verticalAlignment = Alignment.CenterVertically) { Text(m, color = AV.Amber, fontSize = 12.sp, modifier = Modifier.weight(1f)); SmallText("✕") { fvm.consumeMessage() } } }

        // Selection actions
        if (u.selected.isNotEmpty()) {
            val sel = u.visible.filter { it.id in u.selected }
            Row(Modifier.fillMaxWidth().background(AV.SurfaceHigh, RoundedCornerShape(10.dp)).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${sel.size} selected", color = AV.Text, fontSize = 12.sp, modifier = Modifier.weight(1f).padding(start = 6.dp))
                if (u.category == FileCategory.TRASH) {
                    TextButton(onClick = { launchSys(fvm.trashRequest(sel, false), "Restored ${sel.size} file(s).") }) { Text("Restore", color = AV.Amber, fontSize = 12.sp) }
                    TextButton(onClick = { launchSys(fvm.deleteRequest(sel), "Deleted ${sel.size} file(s) permanently.") }) { Text("Delete forever", color = AV.Warn, fontSize = 12.sp) }
                } else {
                    TextButton(onClick = { share(ctx, sel) }) { Text("Share", color = AV.Amber, fontSize = 12.sp) }
                    if (Build.VERSION.SDK_INT >= 30) TextButton(onClick = { launchSys(fvm.trashRequest(sel, true), "Moved ${sel.size} file(s) to the Recycle Bin (kept 30 days).") }) { Text("Recycle", color = AV.Warn, fontSize = 12.sp) }
                }
                TextButton(onClick = fvm::clearSelection) { Text("Clear", color = AV.TextMuted, fontSize = 12.sp) }
            }
        }

        when {
            u.loading && !u.loaded -> Text("Reading your media…", color = AV.TextMuted, modifier = Modifier.padding(top = 10.dp))
            u.visible.isEmpty() -> Text(if (u.category == FileCategory.TRASH) "The Recycle Bin is empty." else "No files here.", color = AV.TextMuted, modifier = Modifier.padding(top = 10.dp))
        }
        LazyVerticalGrid(GridCells.Adaptive(108.dp), Modifier.weight(1f).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(u.visible, key = { _, it -> "${it.kind}:${it.id}" }) { i, f ->
                Tile(fvm, f, selected = f.id in u.selected,
                    onClick = {
                        when {
                            u.selected.isNotEmpty() -> fvm.toggleSelect(f.id)
                            u.category == FileCategory.TRASH -> fvm.toggleSelect(f.id)
                            f.kind == FileKind.AUDIO -> { val list = u.visible.filter { it.kind == FileKind.AUDIO }; onPlayAudio(list, list.indexOf(f)) }
                            else -> preview = i
                        }
                    },
                    onLong = { fvm.toggleSelect(f.id) })
            }
        }
    }

    preview?.let { start ->
        val list = u.visible
        if (start !in list.indices) { preview = null; return@let }
        Preview(fvm, list, start, onClose = { preview = null }, onOpenVideo = { preview = null; onOpenVideo(it) },
            onRecycle = { f -> preview = null; launchSys(fvm.trashRequest(listOf(f), true), "Moved to the Recycle Bin (kept 30 days).") })
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Tile(fvm: FilesViewModel, f: MediaFile, selected: Boolean, onClick: () -> Unit, onLong: () -> Unit) {
    val ctx = LocalContext.current
    val bmp by produceState<Bitmap?>(fvm.cachedThumb(f), f.id) { if (value == null && f.kind != FileKind.AUDIO) value = fvm.thumb(f) }
    Column(
        Modifier.clip(RoundedCornerShape(10.dp)).background(AV.Surface)
            .border(if (selected) 2.dp else 0.dp, if (selected) AV.Amber else Color.Transparent, RoundedCornerShape(10.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLong)
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).background(Color(0xFF101114)), contentAlignment = Alignment.Center) {
            val b = bmp
            if (b != null) Image(b.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else Text(when (f.kind) { FileKind.AUDIO -> "♫"; FileKind.VIDEO -> "▶"; else -> "▧" }, color = AV.Amber, fontSize = 28.sp)
            if (f.kind == FileKind.VIDEO) Text("▶ " + fmtDur(f.durationMs), color = Color.White, fontSize = 10.sp,
                modifier = Modifier.align(Alignment.BottomEnd).background(Color(0x99000000), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp))
            if (selected) Text("✓", color = Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopStart).padding(4.dp).background(AV.Amber, RoundedCornerShape(8.dp)).padding(horizontal = 5.dp))
        }
        Text(f.name, color = AV.Text, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
        Text(fmtSize(ctx, f.size), color = AV.TextMuted, fontSize = 10.sp, modifier = Modifier.padding(start = 6.dp, bottom = 4.dp))
    }
}

/** Full-screen swipe preview: photos pinch/double-tap zoom, videos play inline (one player at a time). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Preview(fvm: FilesViewModel, list: List<MediaFile>, start: Int, onClose: () -> Unit, onOpenVideo: (MediaFile) -> Unit, onRecycle: (MediaFile) -> Unit) {
    val ctx = LocalContext.current
    val pager = rememberPagerState(initialPage = start) { list.size }
    var zoomed by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed, beyondViewportPageCount = 1, key = { "${list[it].kind}:${list[it].id}" }) { page ->
                val f = list[page]
                when (f.kind) {
                    FileKind.IMAGE -> ZoomImage(fvm, f, onZoom = { if (pager.currentPage == page) zoomed = it })
                    FileKind.VIDEO -> if (pager.currentPage == page) InlineVideo(f) else Thumb(fvm, f)
                    FileKind.AUDIO -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("♫ " + f.name, color = Color.White) }
                }
            }
            val f = list.getOrNull(pager.currentPage)
            Row(Modifier.fillMaxWidth().background(Color(0xAA000000)).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(f?.name ?: "", color = Color.White, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 8.dp))
                Text("${pager.currentPage + 1}/${list.size}", color = Color(0xFFBBBBBB), fontSize = 11.sp)
                TextButton(onClick = onClose) { Text("Close", color = AV.Amber) }
            }
            if (f != null) Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xAA000000)).padding(6.dp)) {
                if (info) {
                    val df = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                    Text(listOfNotNull(
                        fmtSize(ctx, f.size),
                        if (f.width > 0) "${f.width} × ${f.height}" else null,
                        if (f.durationMs > 0) fmtDur(f.durationMs) else null,
                        f.mime.ifBlank { null },
                        df.format(Date(maxOf(f.modifiedSec, f.addedSec) * 1000))
                    ).joinToString(" · "), color = Color.White, fontSize = 12.sp)
                    Text("Folder: " + f.folder.ifBlank { "(root)" }, color = Color(0xFFBBBBBB), fontSize = 11.sp)
                }
                Row(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
                    TextButton(onClick = { info = !info }) { Text("Info", color = AV.Amber) }
                    TextButton(onClick = { share(ctx, listOf(f)) }) { Text("Share", color = AV.Amber) }
                    TextButton(onClick = { openWith(ctx, f) }) { Text("Open with…", color = AV.Amber) }
                    if (f.kind == FileKind.VIDEO) TextButton(onClick = { onOpenVideo(f) }) { Text("Watch Pro", color = AV.Amber) }
                    if (Build.VERSION.SDK_INT >= 30) TextButton(onClick = { onRecycle(f) }) { Text("Recycle", color = AV.Warn) }
                }
            }
        }
    }
}

@Composable
private fun Thumb(fvm: FilesViewModel, f: MediaFile) {
    val bmp by produceState<Bitmap?>(fvm.cachedThumb(f), f.id) { if (value == null) value = fvm.thumb(f) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { bmp?.let { Image(it.asImageBitmap(), null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) } }
}

@Composable
private fun ZoomImage(fvm: FilesViewModel, f: MediaFile, onZoom: (Boolean) -> Unit) {
    val small = fvm.cachedThumb(f)
    val full by produceState<Bitmap?>(null, f.id) { value = fvm.fullImage(f) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(scale > 1.01f) { onZoom(scale > 1.01f) }
    Box(
        Modifier.fillMaxSize()
            .pointerInput(f.id) {
                detectTapGestures(onDoubleTap = { if (scale > 1.01f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f })
            }
            .pointerInput(f.id) {
                // Two fingers = pinch zoom; one finger pans only when zoomed (otherwise the pager swipes).
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val ev = awaitPointerEvent()
                        if (ev.changes.size >= 2 || scale > 1.01f) {
                            scale = (scale * ev.calculateZoom()).coerceIn(1f, 6f)
                            offset = if (scale > 1.01f) offset + ev.calculatePan() else Offset.Zero
                            ev.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (ev.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center
    ) {
        val b = full ?: small
        if (b != null) Image(b.asImageBitmap(), f.name, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y })
        else Text("Loading…", color = Color.Gray)
    }
}

@Composable
private fun InlineVideo(f: MediaFile) {
    val ctx = LocalContext.current
    val player = remember(f.id) {
        ExoPlayer.Builder(ctx).setAudioAttributes(androidx.media3.common.AudioAttributes.Builder().setUsage(androidx.media3.common.C.USAGE_MEDIA).setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE).build(), true).build().apply {
            setMediaItem(MediaItem.fromUri(f.uri)); prepare(); playWhenReady = true
        }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    AndroidView(factory = { c -> PlayerView(c).apply { this.player = player; setShowNextButton(false); setShowPreviousButton(false) } }, modifier = Modifier.fillMaxSize().padding(vertical = 48.dp))
}

private fun share(ctx: Context, files: List<MediaFile>) {
    if (files.isEmpty()) return
    val type = files.map { it.mime.substringBefore('/') }.distinct().singleOrNull()?.let { "$it/*" } ?: "*/*"
    val i = if (files.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, files[0].uri)
    else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(files.map { it.uri }))
    i.type = type; i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try { ctx.startActivity(Intent.createChooser(i, "Share").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
}

private fun openWith(ctx: Context, f: MediaFile) {
    val i = Intent(Intent.ACTION_VIEW).setDataAndType(f.uri, f.mime.ifBlank { "*/*" }).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    try { ctx.startActivity(Intent.createChooser(i, "Open with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { }
}
