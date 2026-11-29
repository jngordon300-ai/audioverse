package com.jaygordonai.audioverse.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jaygordonai.audioverse.app.books.Book
import com.jaygordonai.audioverse.app.books.BooksViewModel
import com.jaygordonai.audioverse.app.theme.AV
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val coverCache = LruCache<String, Bitmap>(120)

/**
 * The Bookshelf: EPUBs and PDFs from folders you pick, as a cover grid. Filter by type,
 * favorites or finished; group by folder, author or your own shelves; continue where you left off.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BooksScreen(vm: BooksViewModel, onImmersive: (Boolean) -> Unit) {
    val st by vm.ui.collectAsStateWithLifecycle()
    var reading by remember { mutableStateOf<Book?>(null) }
    var details by remember { mutableStateOf<String?>(null) }
    var filter by rememberSaveable { mutableStateOf("ALL") }
    var groupMode by rememberSaveable { mutableStateOf<String?>(null) } // FOLDER / AUTHOR / SHELF
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var manage by remember { mutableStateOf(false) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(vm::addFolder) }

    DisposableEffect(reading != null) { onImmersive(reading != null); onDispose { onImmersive(false) } }

    reading?.let { b ->
        val open = st.books.firstOrNull { it.id == b.id } ?: b
        if (b.format == "pdf") PdfReader(open, onClose = { reading = null }) { p, n -> vm.saveProgress(b.id, p.toString(), (p + 1f) / n, n) }
        else EpubReader(open, onClose = { reading = null }) { pos, prog, n -> vm.saveProgress(b.id, pos, prog, n) }
        return
    }

    val q = query.trim().lowercase()
    val base = st.books.filter { b ->
        when (filter) { "EPUB" -> b.format == "epub"; "PDF" -> b.format == "pdf"; "FAVS" -> b.favorite; "DONE" -> b.progress >= 0.99f; else -> true } &&
            (q.isEmpty() || b.title.lowercase().contains(q) || b.author.lowercase().contains(q) || b.folder.lowercase().contains(q))
    }
    fun keysOf(b: Book): List<String> = when (groupMode) {
        "FOLDER" -> listOf(b.folder.ifBlank { "(no folder)" })
        "AUTHOR" -> listOf(b.author.ifBlank { "Unknown author" })
        "SHELF" -> b.shelves.toList().ifEmpty { listOf("(not on a shelf)") }
        else -> emptyList()
    }
    val groups = if (groupMode != null && group == null) base.flatMap { b -> keysOf(b).map { it to b } }.groupBy({ it.first }, { it.second }).toSortedMap(String.CASE_INSENSITIVE_ORDER) else null
    val shown = if (groupMode != null && group != null) base.filter { group in keysOf(it) } else base
    val continueReading = st.books.filter { it.lastOpened > 0 && it.progress < 0.99f }.sortedByDescending { it.lastOpened }.take(12)

    LazyVerticalGrid(
        columns = GridCells.Adaptive(112.dp), modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Bookshelf", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = AV.Text)
                        Text(st.scanning ?: "${st.books.size} books · ${st.books.count { it.format == "epub" }} EPUB · ${st.books.count { it.format == "pdf" }} PDF", color = AV.TextMuted, fontSize = 13.sp)
                    }
                    TextButton(onClick = { manage = true }) { Text("Folders", color = AV.Amber) }
                    TextButton(onClick = { pickFolder.launch(null) }) { Text("+ Add", color = AV.Amber) }
                }
                if (st.loaded && st.folders.isEmpty()) {
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(AV.Surface).border(1.dp, AV.Line, RoundedCornerShape(16.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Pick the folders that hold your books and magazines (EPUB and PDF): Downloads, Documents, an SD card or a USB drive. AudioVerse sees only those folders.", color = AV.TextMuted, fontSize = 13.sp)
                        Button(onClick = { pickFolder.launch(null) }) { Text("Add a books folder") }
                    }
                }
                OutlinedTextField(
                    value = query, onValueChange = { query = it.take(60) }, singleLine = true, placeholder = { Text("Search title, author, folder") }, modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = AV.Amber, unfocusedBorderColor = AV.Line, focusedTextColor = AV.Text, unfocusedTextColor = AV.Text, cursorColor = AV.Amber)
                )
                ChipRow(listOf("ALL" to "All", "EPUB" to "EPUB", "PDF" to "PDF · Magazines", "FAVS" to "★ Favorites", "DONE" to "Finished"), filter) { filter = it }
                ChipRow(listOf("NONE" to "Covers", "FOLDER" to "Folders", "AUTHOR" to "Authors", "SHELF" to "Shelves"), groupMode ?: "NONE") { groupMode = if (it == "NONE") null else it; group = null }
                if (continueReading.isNotEmpty() && groupMode == null && filter == "ALL" && q.isEmpty()) {
                    Text("Continue reading", color = AV.Text, fontWeight = FontWeight.SemiBold)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(continueReading, key = { it.id }) { b -> BookCard(b, Modifier.width(96.dp), onOpen = { vm.opened(b.id); reading = b }, onLong = { details = b.id }) }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("All books", color = AV.Text, fontWeight = FontWeight.SemiBold)
                }
                if (group != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { group = null }) { Text("‹ Back", color = AV.Amber) }
                    Text(group!!, color = AV.Text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text("${shown.size}", color = AV.TextMuted, fontSize = 12.sp)
                }
            }
        }
        if (groups != null) {
            items(groups.entries.toList(), key = { "g:" + it.key }, span = { GridItemSpan(maxLineSpan) }) { (name, list) ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AV.Surface).clickable { group = name }.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    list.take(3).forEach { b -> Cover(b, Modifier.width(34.dp)) }
                    Column(Modifier.weight(1f)) {
                        Text(name, color = AV.Text, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${list.size} " + if (list.size == 1) "book" else "books", color = AV.TextMuted, fontSize = 12.sp)
                    }
                    Text("›", color = AV.TextMuted, fontSize = 18.sp)
                }
            }
        } else {
            if (shown.isEmpty() && st.books.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Text("Nothing here.", color = AV.TextMuted) }
            items(shown, key = { it.id }) { b -> BookCard(b, Modifier.fillMaxWidth(), onOpen = { details = b.id }, onLong = { vm.toggleFavorite(b.id) }) }
        }
    }

    details?.let { id ->
        val b = st.books.firstOrNull { it.id == id } ?: run { details = null; return }
        var newShelf by remember(id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { details = null },
            title = { Text(b.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                LazyColumn(Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Cover(b, Modifier.width(96.dp))
                            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                if (b.author.isNotBlank()) Text(b.author, color = AV.Amber)
                                Text("${b.format.uppercase()} · ${size(b.size)}" + if (b.pages > 0) " · ${b.pages} ${if (b.format == "pdf") "pages" else "chapters"}" else "", color = AV.TextMuted, fontSize = 12.sp)
                                Text(b.folder, color = AV.TextMuted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(if (b.progress >= 0.99f) "Finished" else if (b.progress > 0f) "${(b.progress * 100).toInt()}% read" else "Not started", color = AV.Text, fontSize = 12.sp)
                            }
                        }
                    }
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { vm.toggleFavorite(b.id) }) { Text(if (b.favorite) "★ Favorite" else "☆ Favorite", color = AV.Amber) }
                            TextButton(onClick = { if (b.progress >= 0.99f) vm.resetProgress(b.id) else vm.markFinished(b.id) }) { Text(if (b.progress >= 0.99f) "Read again" else "Mark finished", color = AV.Amber) }
                        }
                    }
                    item { Text("Shelves", color = AV.Text, fontWeight = FontWeight.SemiBold) }
                    items(st.shelves) { sh ->
                        Row(Modifier.fillMaxWidth().clickable { vm.toggleShelf(b.id, sh) }, verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = sh in b.shelves, onCheckedChange = { vm.toggleShelf(b.id, sh) })
                            Text(sh, color = AV.Text, modifier = Modifier.weight(1f))
                        }
                    }
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(value = newShelf, onValueChange = { newShelf = it.take(30) }, singleLine = true, placeholder = { Text("New shelf (e.g. Magazines)") }, modifier = Modifier.weight(1f))
                            TextButton(onClick = { if (newShelf.isNotBlank()) { vm.createShelf(newShelf); vm.toggleShelf(b.id, newShelf.trim()); newShelf = "" } }) { Text("Add", color = AV.Amber) }
                        }
                    }
                }
            },
            confirmButton = { Button(onClick = { vm.opened(b.id); reading = b; details = null }) { Text(if (b.progress > 0f && b.progress < 0.99f) "Continue" else "Read") } },
            dismissButton = { TextButton(onClick = { details = null }) { Text("Close") } }
        )
    }

    if (manage) {
        AlertDialog(
            onDismissRequest = { manage = false },
            title = { Text("Book folders") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (st.folders.isEmpty()) Text("No folders yet.", color = AV.TextMuted)
                    st.folders.forEach { (uri, label) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(label, color = AV.Text, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            TextButton(onClick = { vm.removeFolder(uri) }) { Text("Remove", color = AV.Warn) }
                        }
                    }
                    if (st.shelves.isNotEmpty()) {
                        Text("Shelves", color = AV.Text, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
                        st.shelves.forEach { sh ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(sh, color = AV.Text, modifier = Modifier.weight(1f))
                                TextButton(onClick = { vm.deleteShelf(sh) }) { Text("Delete shelf", color = AV.Warn) }
                            }
                        }
                    }
                    Text("Removing a folder or shelf only changes the Bookshelf; your files are not touched.", color = AV.TextMuted, fontSize = 11.sp)
                }
            },
            confirmButton = { TextButton(onClick = { vm.rescan(); manage = false }) { Text("Rescan", color = AV.Amber) } },
            dismissButton = { TextButton(onClick = { pickFolder.launch(null) }) { Text("+ Add folder", color = AV.Amber) } }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookCard(b: Book, modifier: Modifier, onOpen: () -> Unit, onLong: () -> Unit) {
    Column(modifier.combinedClickable(onClick = onOpen, onLongClick = onLong), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box {
            Cover(b, Modifier.fillMaxWidth())
            if (b.favorite) Text("★", color = AV.Amber, fontSize = 16.sp, modifier = Modifier.align(Alignment.TopEnd).padding(4.dp))
            Text(b.format.uppercase(), color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.BottomStart).padding(4.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xAA000000)).padding(horizontal = 4.dp, vertical = 1.dp))
        }
        if (b.progress > 0f) Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(AV.Line)) {
            Box(Modifier.fillMaxWidth(b.progress.coerceIn(0.02f, 1f)).height(3.dp).background(if (b.progress >= 0.99f) AV.Good else AV.Amber))
        }
        Text(b.title, color = AV.Text, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (b.author.isNotBlank()) Text(b.author, color = AV.TextMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Book cover from the cache, or a generated cover (title on a color from the title). */
@Composable
private fun Cover(b: Book, modifier: Modifier) {
    val bmp by produceState(coverCache.get(b.cover ?: ""), b.cover) {
        val path = b.cover ?: return@produceState
        if (value == null) value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(path)?.also { coverCache.put(path, it) } }
    }
    val shape = RoundedCornerShape(6.dp)
    Box(modifier.aspectRatio(0.68f).clip(shape).border(1.dp, Color(0x22FFFFFF), shape)) {
        val img = bmp
        if (img != null) Image(img.asImageBitmap(), contentDescription = b.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else {
            val hues = listOf(0xFF7A2E3A, 0xFF2E4A7A, 0xFF2E7A5A, 0xFF7A5A2E, 0xFF5A2E7A, 0xFF2E6A7A)
            val c = Color(hues[(b.title.hashCode() and 0x7fffffff) % hues.size])
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(c, c.copy(alpha = 0.7f)))).padding(8.dp), contentAlignment = Alignment.Center) {
                Text(b.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp, textAlign = TextAlign.Center, maxLines = 5, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private fun size(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1L shl 20).toDouble())
    else -> "${bytes / 1024} KB"
}
