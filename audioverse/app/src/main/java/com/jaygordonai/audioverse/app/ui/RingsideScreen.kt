package com.jaygordonai.audioverse.app.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jaygordonai.audioverse.app.player.PlayerUi
import com.jaygordonai.audioverse.app.ringside.Ringside
import com.jaygordonai.audioverse.app.ringside.RingsideUi
import com.jaygordonai.audioverse.app.ringside.RingsideViewModel
import com.jaygordonai.audioverse.app.ringside.RS_FILE
import com.jaygordonai.audioverse.app.ringside.RsCoverage
import com.jaygordonai.audioverse.app.ringside.RsFilter
import com.jaygordonai.audioverse.app.ringside.RsImport
import com.jaygordonai.audioverse.app.ringside.RsMatches
import com.jaygordonai.audioverse.app.ringside.RsMedia
import com.jaygordonai.audioverse.app.ringside.RsPart
import com.jaygordonai.audioverse.app.ringside.RsPerson
import com.jaygordonai.audioverse.app.ringside.RsRow
import com.jaygordonai.audioverse.app.ringside.RsTab
import com.jaygordonai.audioverse.app.ringside.RsVideo
import com.jaygordonai.audioverse.app.theme.AV
import com.jaygordonai.audioverse.app.video.VideoEntry
import com.jaygordonai.audioverse.app.video.WatchResume

/** A clear outline on the focused item, so a TV remote always shows where you are. */
internal fun Modifier.tvFocus(): Modifier = composed {
    var on by remember { mutableStateOf(false) }
    onFocusChanged { on = it.isFocused || it.hasFocus }.border(2.dp, if (on) AV.Amber else Color.Transparent, RoundedCornerShape(12.dp))
}

/** Video › Ringside: an offline archive of people and footage leads. Links open outside the app; nothing downloads. */
@Composable
fun RingsideScreen(s: PlayerUi, vm: RingsideViewModel, onPlay: PlayList) {
    val r by vm.ui.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    // Coming back from a record puts the remote's focus on the row you opened.
    var lastOpened by remember { mutableStateOf<String?>(null) }
    BackHandler(enabled = r.open != null) { vm.back() }
    val context = LocalContext.current
    LaunchedEffect(Unit) { WatchResume.load(context) }
    // Everything about your own files, worked out once per change.
    val rows = remember(r.library, r.hits, r.user) { RsMatches.rows(r.library, r.hits, r.user) }
    val names = remember(r.catalog) { r.catalog.people.associate { it.id to it.name } }
    val who = { id: String -> names[id] ?: id }
    val match = r.open?.takeIf { it.startsWith(RS_FILE) }?.removePrefix(RS_FILE)?.let { k -> rows.firstOrNull { it.key == k } }
    val person = r.catalog.people.firstOrNull { it.id == r.open }
    val video = r.catalog.videos.firstOrNull { it.id == r.open }
    when {
        person != null -> PersonDetail(r, rows, who, vm, person, onPlay)
        video != null -> VideoDetail(s, r, rows, vm, video, onPlay)
        match != null -> MatchDetail(s, r, vm, match, who, onPlay)
        else -> RingsideList(r, rows, who, vm, listState, lastOpened, onPlay, onOpen = { lastOpened = it; vm.open(it) })
    }
    ImportDialog(r, vm)
    r.message?.let { m ->
        AlertDialog(onDismissRequest = vm::clearMessage, text = { Text(m) }, confirmButton = { TextButton(onClick = vm::clearMessage) { Text("OK") } })
    }
}

@Composable
private fun RingsideList(r: RingsideUi, rows: List<RsRow>, who: (String) -> String, vm: RingsideViewModel, listState: LazyListState, lastOpened: String?, onPlay: PlayList, onOpen: (String) -> Unit) {
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::pickImport) }
    var menu by remember { mutableStateOf(false) }
    // Saved, because Android may restart the app while the file picker is open.
    var part by rememberSaveable { mutableStateOf(RsPart.ALL.name) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { it?.let { u -> vm.exportTo(u, RsPart.valueOf(part)) } }
    val export = { p: RsPart -> menu = false; part = p.name; create.launch(p.file) }
    val openFile = { pick.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
    val focus = remember { FocusRequester() }
    val f = r.filter
    val people = remember(r.catalog, r.user, f, r.tab) { if (r.tab == RsTab.PEOPLE) Ringside.people(r.catalog, r.user, f) else emptyList() }
    val videos = remember(r.catalog, r.user, f, r.tab) { if (r.tab == RsTab.FOOTAGE || r.tab == RsTab.SHORTLIST) Ringside.videos(r.catalog, r.user, f, r.tab == RsTab.SHORTLIST) else emptyList() }
    val places by WatchResume.all.collectAsStateWithLifecycle()
    var review by remember { mutableStateOf<String?>(null) }
    review?.let { ReviewDialog(r, rows, it, who, vm) { review = null } }
    LaunchedEffect(Unit) { if (lastOpened != null) try { focus.requestFocus() } catch (_: IllegalStateException) { } }

    LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item(key = "head") {
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Ringside", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = AV.Text)
                    Text(if (r.catalog.isEmpty) "Your private wrestling archive" else "${r.catalog.people.size} people · ${r.catalog.videos.size} video leads · catalog ${r.catalog.version}", color = AV.TextMuted, fontSize = 13.sp)
                }
                Box {
                    TextButton(onClick = { menu = true }, modifier = Modifier.tvFocus()) { Text("Import / export", color = AV.Amber) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Import a file") }, onClick = { menu = false; openFile() })
                        DropdownMenuItem(text = { Text("Export complete database") }, enabled = !r.catalog.isEmpty, onClick = { export(RsPart.ALL) })
                        DropdownMenuItem(text = { Text("Export selected people (${r.user.favorites.size} favorite${if (r.user.favorites.size == 1) "" else "s"})") }, enabled = r.user.favorites.isNotEmpty(), onClick = { export(RsPart.PEOPLE) })
                        DropdownMenuItem(text = { Text("Export selected footage (${r.user.shortlist.size} shortlisted)") }, enabled = r.user.shortlist.isNotEmpty(), onClick = { export(RsPart.FOOTAGE) })
                        DropdownMenuItem(text = { Text("Undo last import") }, enabled = r.canUndo, onClick = { menu = false; vm.undoImport() })
                    }
                }
            }
        }
        if (r.loading) { item { Text("Opening the archive…", color = AV.TextMuted) }; return@LazyColumn }
        if (r.catalog.isEmpty) {
            item {
                Column(Modifier.fillMaxWidth().background(AV.Surface, RoundedCornerShape(16.dp)).border(1.dp, AV.Line, RoundedCornerShape(16.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Add your catalog", color = AV.Text, fontWeight = FontWeight.SemiBold)
                    Text("Pick your ringside.json file once. It's checked first, then kept on this device and works offline.", color = AV.TextMuted, fontSize = 13.sp)
                    Button(onClick = openFile, modifier = Modifier.tvFocus()) { Text("Import ringside.json") }
                }
            }
            return@LazyColumn
        }
        item(key = "tabs") { ChipRow(RsTab.entries.map { it.name to if (it == RsTab.SHORTLIST) "Shortlist ${r.user.shortlist.size}" else it.label }, r.tab.name) { vm.setTab(RsTab.valueOf(it)) } }
        item(key = "search") {
            OutlinedTextField(
                value = f.query, onValueChange = { vm.setFilter(f.copy(query = it.take(80))) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(if (r.tab == RsTab.PEOPLE) "Name, alias or ID" else if (r.tab == RsTab.MATCHES) "Title, person or bookmark" else "Match, show or ID") },
                trailingIcon = { if (f.query.isNotEmpty()) TextButton(onClick = { vm.setFilter(f.copy(query = "")) }) { Text("Clear", color = AV.Amber, fontSize = 12.sp) } }
            )
        }
        if (r.tab == RsTab.MATCHES) { matchItems(r, rows, places, lastOpened, focus, who, vm, onPlay, { review = it }, onOpen); item { Spacer(Modifier.height(16.dp)) }; return@LazyColumn }
        item(key = "filters") { Filters(r, vm) }
        item(key = "count") {
            Text(if (r.tab == RsTab.PEOPLE) "${people.size} shown" else "${videos.size} shown · sizes are estimates", color = AV.TextMuted, fontSize = 12.sp)
        }
        items(people, key = { it.id }) { p ->
            RsRow(p.id, p.name, listOf(p.alias, p.group).filter { it.isNotBlank() }.joinToString(" · "), p.id in r.user.favorites, "★", "☆",
                if (p.id == lastOpened) Modifier.focusRequester(focus) else Modifier, { vm.toggleFavorite(p.id) }) { onOpen(p.id) }
        }
        items(videos, key = { it.id }) { v ->
            RsRow(v.id, v.name, listOf(v.show, v.date, Ringside.coverage(v).label).filter { it.isNotBlank() }.joinToString(" · "), v.id in r.user.shortlist, "✓", "+",
                if (v.id == lastOpened) Modifier.focusRequester(focus) else Modifier, { vm.toggleShortlist(v.id) }) { onOpen(v.id) }
        }
        if (people.isEmpty() && videos.isEmpty()) item {
            val any = f != RsFilter()
            Text(if (any) "Nothing matches your search and filters." else if (r.tab == RsTab.SHORTLIST) "Tap + on a video lead to shortlist it." else "Nothing here yet.", color = AV.TextMuted, modifier = Modifier.padding(vertical = 8.dp))
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Filters(r: RingsideUi, vm: RingsideViewModel) {
    val f = r.filter; val c = r.catalog
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (r.tab == RsTab.PEOPLE) {
            Pick("List", f.list, remember(c) { c.people.map { it.list }.filter { it.isNotBlank() }.distinct() }) { vm.setFilter(f.copy(list = it)) }
            Pick("Group", f.group, remember(c) { c.people.map { it.group }.filter { it.isNotBlank() }.distinct() }) { vm.setFilter(f.copy(group = it)) }
            Pick("Collection", f.collection, remember(c) { c.people.map { it.collection }.filter { it.isNotBlank() }.distinct() }) { vm.setFilter(f.copy(collection = it)) }
            TextButton(onClick = { vm.setFilter(f.copy(favoritesOnly = !f.favoritesOnly)) }, modifier = Modifier.tvFocus()) { Text(if (f.favoritesOnly) "★ Favorites only" else "☆ Favorites", color = AV.Amber, fontSize = 13.sp) }
        } else {
            Pick("Site", f.platform, remember(c) { c.videos.map { it.platform }.filter { it.isNotBlank() }.distinct() }) { vm.setFilter(f.copy(platform = it)) }
            Pick("Coverage", f.coverage?.label.orEmpty(), RsCoverage.entries.map { it.label }) { l -> vm.setFilter(f.copy(coverage = RsCoverage.entries.firstOrNull { it.label == l })) }
        }
        if (f != RsFilter()) TextButton(onClick = { vm.setFilter(RsFilter()) }, modifier = Modifier.tvFocus()) { Text("✕ Clear filters", color = AV.Amber, fontSize = 13.sp) }
    }
}

@Composable
private fun Pick(label: String, value: String, options: List<String>, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    if (options.isEmpty()) return
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.tvFocus()) { Text((if (value.isEmpty()) label else value) + " ▾", color = if (value.isEmpty()) AV.TextMuted else AV.Amber, fontSize = 13.sp) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Any ${label.lowercase()}") }, onClick = { open = false; onPick("") })
            options.forEach { o -> DropdownMenuItem(text = { Text(o) }, onClick = { open = false; onPick(o) }) }
        }
    }
}

@Composable
private fun RsRow(id: String, title: String, sub: String, on: Boolean, onMark: String, offMark: String, modifier: Modifier, onToggle: () -> Unit, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier.weight(1f).tvFocus().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 9.dp)) {
            Text(title, color = AV.Text, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(if (sub.isBlank()) id else "$id · $sub", color = AV.TextMuted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text(if (on) onMark else offMark, color = AV.Amber, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.tvFocus().clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = if (on) "Remove" else "Add", onClick = onToggle).padding(horizontal = 14.dp, vertical = 8.dp))
    }
}

// ---------------------------------------------------------------- One record

@Composable
internal fun DetailFrame(id: String, title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    val back = remember { FocusRequester() }
    LaunchedEffect(id) { try { back.requestFocus() } catch (_: IllegalStateException) { } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = onBack, modifier = Modifier.padding(top = 6.dp).focusRequester(back).tvFocus()) { Text("‹ Ringside", color = AV.Amber) }
        Text(title, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = AV.Text)
        content()
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
internal fun Fact(label: String, value: String) {
    if (value.isNotBlank()) Row { Text("$label  ", color = AV.TextMuted, fontSize = 13.sp); Text(value, color = AV.Text, fontSize = 13.sp) }
}

@Composable
internal fun Head(t: String) = Text(t, color = AV.Text, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LinkRow(links: List<Pair<String, String>>) {
    val c = LocalContext.current
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        links.forEach { (n, u) -> OutlinedButton(onClick = { Ringside.safeLink(u)?.let { openExternal(c, it) } }, modifier = Modifier.tvFocus()) { Text("$n ↗", color = AV.Amber) } }
    }
}

@Composable
private fun NoteBox(r: RingsideUi, vm: RingsideViewModel, id: String) {
    val saved = r.user.notes[id].orEmpty()
    var text by remember(id, saved) { mutableStateOf(saved) }
    Head("My note")
    OutlinedTextField(value = text, onValueChange = { text = it.take(4000) }, modifier = Modifier.fillMaxWidth(), placeholder = { Text("Saved on this device only") })
    if (text.trim() != saved) TextButton(onClick = { vm.setNote(id, text) }, modifier = Modifier.tvFocus()) { Text("Save note", color = AV.Amber) }
}

@Composable
private fun PersonDetail(r: RingsideUi, rows: List<RsRow>, who: (String) -> String, vm: RingsideViewModel, p: RsPerson, onPlay: PlayList) = DetailFrame(p.id, p.name, vm::back) {
    Fact("ID", p.id); Fact("Also known as", p.aliases.joinToString(", "))
    Fact("Group", p.group); Fact("List", p.list); Fact("Collection", p.collection); Fact("Catalog note", p.note)
    Text("Groups, lists and collections are editorial choices, not verified facts about a person.", color = AV.TextMuted, fontSize = 12.sp)
    val fav = p.id in r.user.favorites
    Button(onClick = { vm.toggleFavorite(p.id) }, modifier = Modifier.tvFocus()) { Text(if (fav) "★ Favorite" else "☆ Add to favorites") }
    PersonMatches(r, rows, p, who, vm, onPlay)
    if (Ringside.safeLink(p.reference) != null) { Head("Source"); LinkRow(listOf("Source" to p.reference)) }
    (listOf(p.name) + p.aliases).distinct().forEach { n -> Head("Search for “$n”"); LinkRow(Ringside.searchLinks(n)) }
    val matches = r.catalog.videos.filter { p.id in r.user.participants[it.id].orEmpty() }
    if (matches.isNotEmpty()) {
        Head("Video leads you've confirmed")
        matches.forEach { v -> TextButton(onClick = { vm.open(v.id) }, modifier = Modifier.tvFocus()) { Text(v.name, color = AV.Amber) } }
    }
    NoteBox(r, vm, p.id)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VideoDetail(s: PlayerUi, r: RingsideUi, rows: List<RsRow>, vm: RingsideViewModel, v: RsVideo, onPlay: PlayList) = DetailFrame(v.id, v.name, vm::back) {
    var addPeople by remember { mutableStateOf(false) }
    var addFile by remember { mutableStateOf(false) }
    var addLink by remember { mutableStateOf(false) }
    Fact("ID", v.id); Fact("Show", v.show)
    Fact(Ringside.dateKind(v.date) ?: "Date as listed", v.date)
    Fact("Coverage", Ringside.coverage(v).label); Fact("Listed as", v.type)
    Ringside.estimate(v.min)?.let { Text(it, color = AV.TextMuted, fontSize = 13.sp) }
    val on = v.id in r.user.shortlist
    Button(onClick = { vm.toggleShortlist(v.id) }, modifier = Modifier.tvFocus()) { Text(if (on) "✓ On your shortlist" else "+ Shortlist") }

    Head("Watch")
    r.user.media[v.id].orEmpty().forEach { m ->
        // By name, so a file that moved to another drive or to the server still plays.
        val row = rows.firstOrNull { it.key == RsMatches.key(m.name) }
        val play = row?.item?.copies?.let { c -> c.firstOrNull { it.uri == m.uri } ?: c.first() }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = play != null, onClick = { play?.let { onPlay(listOf(VideoEntry(it.uri, it.name)), 0, null) } }, modifier = Modifier.weight(1f).tvFocus()) {
                Text((if (play != null) "▶ " else "") + RsMatches.parts(m.name).title + if (play != null) "" else if (m.uri.startsWith("jellyfin:")) " (sign in to your server first)" else " (folder or drive not connected)", color = if (play != null) AV.Amber else AV.TextMuted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (row != null) XText("⋯") { vm.open(RS_FILE + row.key) }
            XText { vm.removeMedia(v.id, m.uri) }
        }
    }
    if (r.user.media[v.id].orEmpty().any { it.uri.startsWith("jellyfin:") } && s.server.error != null) Text("Home server: ${s.server.error}", color = AV.Warn, fontSize = 12.sp)
    LinkRow(listOf((v.platform.ifBlank { "Open link" }) to v.url))
    r.user.sources[v.id].orEmpty().forEach { u ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { LinkRow(listOf((Uri.parse(u).host ?: "Link") to u)) }
            XText { vm.removeSource(v.id, u) }
        }
    }
    FlowRow {
        TextButton(onClick = { addFile = true }, modifier = Modifier.tvFocus()) { Text("+ My file", color = AV.Amber) }
        TextButton(onClick = { addLink = true }, modifier = Modifier.tvFocus()) { Text("+ Another source", color = AV.Amber) }
    }

    Head("People in this match")
    val ids = r.user.participants[v.id].orEmpty()
    r.catalog.people.filter { it.id in ids }.forEach { p ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { vm.open(p.id) }, modifier = Modifier.weight(1f).tvFocus()) { Text(p.name, color = AV.Amber) }
            XText { vm.toggleParticipant(v.id, p.id) }
        }
    }
    TextButton(onClick = { addPeople = true }, modifier = Modifier.tvFocus()) { Text(if (ids.isEmpty()) "Confirm who's in it" else "Edit people", color = AV.Amber) }
    NoteBox(r, vm, v.id)

    if (addPeople) {
        var q by remember { mutableStateOf("") }
        val hints = remember(v.id) { Ringside.suggestParticipants(r.catalog, v) }
        val rows = if (q.isBlank()) (hints + r.catalog.people.filter { it.id in ids }).distinctBy { it.id } else Ringside.people(r.catalog, r.user, RsFilter(query = q)).take(50)
        ListDialog("Who's in this match?", if (q.isBlank()) "Suggested from the title. Tick only the ones you've checked." else "", q, { q = it }, { addPeople = false }, rows, { it.id }) { p ->
            PickRow((if (p.id in ids) "☑ " else "☐ ") + p.name, listOf(p.id, p.alias).filter { it.isNotBlank() }.joinToString(" · ")) { vm.toggleParticipant(v.id, p.id) }
        }
    }
    if (addFile) {
        var q by remember { mutableStateOf("") }
        val all = remember(rows) { RsMatches.likelyFor(r.catalog, r.user, v, rows) }
        val words = Ringside.fold(q).split(' ').filter { it.isNotEmpty() }
        val shown = all.filter { (m, _) -> val n = Ringside.fold(m.name); words.all { it in n } }.take(80)
        ListDialog("Link a file you have", if (all.isEmpty()) "No videos found. Add a video folder in Watch, or connect your home server in Library." else "The file stays where it is; only its name and a reference are saved.", q, { q = it }, { addFile = false }, shown, { it.first.key }) { (m, likely) ->
            PickRow(RsMatches.parts(m.name).title, listOf(if (likely) "Likely: same people, check the date" else "", RsMatches.parts(m.name).date, m.item!!.copies[0].where).filter { it.isNotBlank() }.joinToString(" · ")) { vm.addMedia(v.id, RsMedia(m.item!!.copies[0].uri, m.name)); addFile = false }
        }
    }
    if (addLink) {
        var u by remember { mutableStateOf("") }; var bad by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { addLink = false }, title = { Text("Another source for this match") },
            text = { Column { OutlinedTextField(value = u, onValueChange = { u = it.take(2000); bad = false }, singleLine = true, label = { Text("https://…") }); if (bad) Text("Use a plain https link with no login in it.", color = AV.Warn, fontSize = 12.sp) } },
            confirmButton = { TextButton(onClick = { if (vm.addSource(v.id, u)) addLink = false else bad = true }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { addLink = false }) { Text("Cancel") } })
    }
}

@Composable
internal fun <T> ListDialog(title: String, intro: String, q: String, onQ: (String) -> Unit, onClose: () -> Unit, rows: List<T>, key: (T) -> Any, row: @Composable (T) -> Unit) {
    AlertDialog(onDismissRequest = onClose, title = { Text(title) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (intro.isNotEmpty()) Text(intro, color = AV.TextMuted, fontSize = 12.sp)
            OutlinedTextField(value = q, onValueChange = { onQ(it.take(80)) }, singleLine = true, placeholder = { Text("Search") }, modifier = Modifier.fillMaxWidth())
            LazyColumn(Modifier.heightIn(max = 340.dp)) { items(rows, key = key) { row(it) } }
        }
    }, confirmButton = { TextButton(onClick = onClose) { Text("Done") } })
}

@Composable
internal fun PickRow(title: String, sub: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().tvFocus().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(8.dp)) {
        Text(title, color = AV.Text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (sub.isNotBlank()) Text(sub, color = AV.TextMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// ---------------------------------------------------------------- Import preview

@Composable
private fun ImportDialog(r: RingsideUi, vm: RingsideViewModel) {
    val i = r.pending ?: return
    if (i is RsImport.Bad) {
        AlertDialog(onDismissRequest = vm::cancelImport, title = { Text("Can't import this file") },
            text = { Column { i.problems.take(8).forEach { Text("• $it", fontSize = 13.sp) }; if (i.problems.size > 8) Text("…and ${i.problems.size - 8} more", fontSize = 13.sp); Text("Nothing was changed.", color = AV.TextMuted, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) } },
            confirmButton = { TextButton(onClick = vm::cancelImport) { Text("OK") } })
        return
    }
    val d = r.diff ?: return
    AlertDialog(onDismissRequest = vm::cancelImport, title = { Text("Import this file?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when (i) {
                    is RsImport.Catalog -> {
                        Text(when (i.part) {
                            RsPart.ALL -> "Catalog ${i.catalog.version}: ${i.catalog.people.size} people, ${i.catalog.videos.size} video leads"
                            RsPart.PEOPLE -> "People list: ${i.catalog.people.size} people. Nothing outside it changes."
                            RsPart.FOOTAGE -> "Footage list: ${i.catalog.videos.size} video leads. Nothing outside it changes."
                        }, color = AV.Text)
                        Text("People: ${d.newPeople} new, ${d.changedPeople} updated", fontSize = 13.sp)
                        Text("Videos: ${d.newVideos} new, ${d.changedVideos} updated", fontSize = 13.sp)
                        if (d.shortlistAdds > 0) Text("Shortlist: ${d.shortlistAdds} added", fontSize = 13.sp)
                        if (d.files > 0) Text("Your matches: links or bookmarks added to ${d.files}", fontSize = 13.sp)
                        if (d.names > 0) Text("Other ring names: ${d.names} added", fontSize = 13.sp)
                        if (d.notesKept > 0) Text("${d.notesKept} notes differ; yours are kept", fontSize = 13.sp)
                    }
                    is RsImport.Selections -> Text("Footage export: ${i.selected.size} of ${i.total} selected, ${d.shortlistAdds} new for your shortlist")
                    is RsImport.Bad -> {}
                }
                Text("Your favorites, shortlist, notes and file links are never removed.", color = AV.TextMuted, fontSize = 12.sp)
            }
        },
        confirmButton = { TextButton(onClick = { vm.confirmImport() }) { Text("Import") } },
        dismissButton = { TextButton(onClick = vm::cancelImport) { Text("Cancel") } })
}
