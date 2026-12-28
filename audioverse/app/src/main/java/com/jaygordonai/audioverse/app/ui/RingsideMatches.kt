package com.jaygordonai.audioverse.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jaygordonai.audioverse.app.player.PlayerUi
import com.jaygordonai.audioverse.app.ringside.RS_FILE
import com.jaygordonai.audioverse.app.ringside.Ringside
import com.jaygordonai.audioverse.app.ringside.RingsideUi
import com.jaygordonai.audioverse.app.ringside.RingsideViewModel
import com.jaygordonai.audioverse.app.ringside.RsFilter
import com.jaygordonai.audioverse.app.ringside.RsMark
import com.jaygordonai.audioverse.app.ringside.RsMatches
import com.jaygordonai.audioverse.app.ringside.RsMedia
import com.jaygordonai.audioverse.app.ringside.RsPerson
import com.jaygordonai.audioverse.app.ringside.RsRow
import com.jaygordonai.audioverse.app.ringside.RsShow
import com.jaygordonai.audioverse.app.theme.AV
import com.jaygordonai.audioverse.app.video.Resume
import com.jaygordonai.audioverse.app.video.ResumeRules
import com.jaygordonai.audioverse.app.video.VideoEditorViewModel
import com.jaygordonai.audioverse.app.video.VideoEntry
import com.jaygordonai.audioverse.app.video.WatchResume
import com.jaygordonai.audioverse.app.video.shortTime

/** Plays a list from one of its videos; the time is an exact start, or null to continue where it was left. */
internal typealias PlayList = (List<VideoEntry>, Int, Long?) -> Unit

/** The latest place this file was left, whichever copy was playing. */
private fun placeOf(r: RsRow, all: Map<String, Resume>): Resume? = r.item?.copies?.mapNotNull { all[ResumeRules.key(it.uri)] }?.maxByOrNull { it.at }
internal fun RsRow.entry(): VideoEntry? = item?.copies?.firstOrNull()?.let { VideoEntry(it.uri, it.name) }
private fun Resume.text(): String = if (pos > 5_000) "Resume at ${shortTime(pos)}" else if (done) "✓ Watched" else ""
/** Continues from the latest place even if another copy was playing then. */
private fun RsRow.start(all: Map<String, Resume>): Long? = placeOf(this, all)?.takeIf { it.pos > 5_000 }?.pos

@Composable
internal fun MatchRow(r: RsRow, who: (String) -> String, places: Map<String, Resume>, modifier: Modifier, onPlay: PlayList, onOpen: () -> Unit) {
    val p = remember(r.name) { RsMatches.parts(r.name) }
    val sub = listOf(r.people.joinToString(", ") { who(it) }, p.date, placeOf(r, places)?.text().orEmpty(),
        if (r.marks.isEmpty()) "" else "${r.marks.size} bookmark${if (r.marks.size == 1) "" else "s"}", if (r.item == null) "not connected now" else "").filter { it.isNotBlank() }.joinToString(" · ")
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier.weight(1f).tvFocus().clip(RoundedCornerShape(12.dp)).clickable(onClick = onOpen).padding(horizontal = 10.dp, vertical = 9.dp)) {
            Text(p.title, color = AV.Text, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (sub.isNotEmpty()) Text(sub, color = AV.TextMuted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        r.entry()?.let { e -> Text("▶", color = AV.Amber, fontSize = 20.sp, modifier = Modifier.tvFocus().clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = "Play") { onPlay(listOf(e), 0, r.start(places)) }.padding(horizontal = 14.dp, vertical = 8.dp)) }
    }
}

/** Everyone with matches waiting for you to check, busiest first. */
internal fun toReview(rows: List<RsRow>): List<Pair<String, Int>> = rows.flatMap { it.suggested }.groupingBy { it.person }.eachCount().toList().sortedByDescending { it.second }

/** The Matches tab's list, inside Ringside's own scrolling page. */
internal fun LazyListScope.matchItems(r: RingsideUi, rows: List<RsRow>, places: Map<String, Resume>, lastOpened: String?, focus: FocusRequester, who: (String) -> String, vm: RingsideViewModel, onPlay: PlayList, onReview: (String) -> Unit, onOpen: (String) -> Unit) {
    item(key = "show") { ChipRow(RsShow.entries.map { it.name to it.label }, r.show.name) { vm.setShow(RsShow.valueOf(it)) } }
    if (r.show == RsShow.REVIEW) {
        val q = Ringside.fold(r.filter.query)
        val l = toReview(rows).filter { (id, _) -> q.isEmpty() || r.catalog.people.firstOrNull { it.id == id }?.let { Ringside.fold(it.name + " " + it.alias).contains(q) } == true }
        item(key = "rv") { Text(if (l.isNotEmpty()) "Names found in your file names. Open a person and tick the matches they're really in." else if (r.library.isEmpty()) "No videos found yet. Add your wrestling folder in Watch, or connect your home server in Library." else "Nothing to review.", color = AV.TextMuted, fontSize = 13.sp) }
        items(l, key = { "r:" + it.first }) { (id, n) -> PickRow(who(id), "$n to check") { onReview(id) } }
        return
    }
    val shown = RsMatches.newestFirst(RsMatches.search(rows.filter { x -> when (r.show) {
        RsShow.LINKED -> x.linked; RsShow.MARKED -> x.marks.isNotEmpty(); RsShow.CONTINUE -> (placeOf(x, places)?.pos ?: 0) > 5_000; else -> true } }, r.catalog, r.filter.query))
    item(key = "n") { Text("${shown.size} shown", color = AV.TextMuted, fontSize = 12.sp) }
    items(shown, key = { "f:" + it.key }) { m -> MatchRow(m, who, places, if (RS_FILE + m.key == lastOpened) Modifier.focusRequester(focus) else Modifier, onPlay) { onOpen(RS_FILE + m.key) } }
    if (shown.isEmpty()) item(key = "none") { Text(if (r.filter.query.isNotBlank()) "Nothing matches your search." else when (r.show) {
        RsShow.LINKED -> "No linked matches yet. Start with To review."; RsShow.CONTINUE -> "Nothing half-watched."; RsShow.MARKED -> "No bookmarks yet. Play a match and tap + Bookmark."
        else -> "No videos found yet. Add your wrestling folder in Watch, or connect your home server in Library." }, color = AV.TextMuted) }
}

/** One person's suggested matches, with a tick for each. Nothing is linked until you say so. */
@Composable
internal fun ReviewDialog(r: RingsideUi, rows: List<RsRow>, person: String, who: (String) -> String, vm: RingsideViewModel, onClose: () -> Unit) {
    val l = remember(rows, person) { RsMatches.newestFirst(rows.filter { x -> x.suggested.any { it.person == person } }) }
    var changed by remember(person) { mutableStateOf(emptyMap<String, Boolean>()) }
    fun on(x: RsRow) = changed[x.key] ?: x.suggested.first { it.person == person }.sure
    val n = l.count(::on)
    AlertDialog(onDismissRequest = onClose, title = { Text("Which of these is ${who(person)} in?") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(if (l.isEmpty()) "Nothing left to check." else "Tick the ones you're sure of. Unticked ones stay here for later. Not in it takes a match off this list for good.", color = AV.TextMuted, fontSize = 12.sp)
            LazyColumn(Modifier.heightIn(max = 380.dp)) {
                items(l, key = { it.key }) { x ->
                    val p = RsMatches.parts(x.name); val sure = x.suggested.first { it.person == person }.sure
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { PickRow((if (on(x)) "☑ " else "☐ ") + p.title, listOf(p.date, p.channel, if (sure) "" else "one-word name: check").filter { it.isNotBlank() }.joinToString(" · ")) { changed = changed + (x.key to !on(x)) } }
                        TextButton(onClick = { vm.notInMatch(x.name, person) }, modifier = Modifier.tvFocus()) { Text("Not in it", color = AV.TextMuted, fontSize = 12.sp) }
                    }
                }
            }
        }
    }, confirmButton = { TextButton(enabled = n > 0, onClick = { vm.linkPeople(l.filter(::on).map { it.name }, person); onClose() }) { Text("Link $n") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } })
}

/** On a person's page: the matches you have, what's waiting to be checked, and other ring names to look for. */
@Composable
internal fun PersonMatches(r: RingsideUi, rows: List<RsRow>, p: RsPerson, who: (String) -> String, vm: RingsideViewModel, onPlay: PlayList) {
    val places by WatchResume.all.collectAsStateWithLifecycle()
    val mine = remember(rows, p.id) { RsMatches.newestFirst(rows.filter { p.id in it.people }) }
    val waiting = rows.count { x -> x.suggested.any { it.person == p.id } }
    var review by remember { mutableStateOf(false) }; var all by remember(p.id) { mutableStateOf(false) }; var adding by remember { mutableStateOf(false) }
    if (mine.isNotEmpty() || waiting > 0) Head("Matches you have (${mine.size})")
    if (waiting > 0) Button(onClick = { review = true }, modifier = Modifier.tvFocus()) { Text("Review $waiting suggested") }
    val here = mine.mapNotNull { it.entry() }
    if (here.size > 1) TextButton(onClick = { onPlay(here, 0, null) }, modifier = Modifier.tvFocus()) { Text("▶ Play all ${here.size}", color = AV.Amber) }
    (if (all) mine else mine.take(12)).forEach { m -> MatchRow(m, who, places, Modifier, onPlay) { vm.open(RS_FILE + m.key) } }
    if (!all && mine.size > 12) TextButton(onClick = { all = true }, modifier = Modifier.tvFocus()) { Text("Show all ${mine.size}", color = AV.Amber) }
    Head("Other names in your files")
    r.user.aka[p.id].orEmpty().forEach { n -> Row(verticalAlignment = Alignment.CenterVertically) { Text(n, color = AV.Text, modifier = Modifier.weight(1f)); XText { vm.removeName(p.id, n) } } }
    TextButton(onClick = { adding = true }, modifier = Modifier.tvFocus()) { Text("+ Another ring name", color = AV.Amber) }
    if (review) ReviewDialog(r, rows, p.id, who, vm) { review = false }
    if (adding) TextDialog("Another ring name", "As it appears in your file names", "", "At least three letters.", { adding = false }) { vm.addName(p.id, it) }
}

@Composable
internal fun XText(label: String = "✕", onClick: () -> Unit) = Text(label, color = AV.Amber, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.tvFocus().clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp))

@Composable
private fun TextDialog(title: String, hint: String, start: String, problem: String, onClose: () -> Unit, save: (String) -> Boolean) {
    var t by remember { mutableStateOf(start) }; var bad by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onClose, title = { Text(title) }, text = { Column { OutlinedTextField(value = t, onValueChange = { t = it.take(120); bad = false }, singleLine = true, placeholder = { Text(hint) }); if (bad) Text(problem, color = AV.Warn, fontSize = 12.sp) } },
        confirmButton = { TextButton(onClick = { if (save(t)) onClose() else bad = true }) { Text("Save") } }, dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } })
}

/** One of your files: play it, who's in it, bookmarks, and the video lead it belongs to. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MatchDetail(s: PlayerUi, r: RingsideUi, vm: RingsideViewModel, m: RsRow, who: (String) -> String, onPlay: PlayList) {
    val p = remember(m.name) { RsMatches.parts(m.name) }
    val places by WatchResume.all.collectAsStateWithLifecycle()
    var addPeople by remember { mutableStateOf(false) }; var addMark by remember { mutableStateOf(false) }; var naming by remember { mutableStateOf<RsMark?>(null) }; var addLead by remember { mutableStateOf(false) }
    DetailFrame(RS_FILE + m.key, p.title, vm::back) {
        listOf(p.date, p.channel).filter { it.isNotBlank() }.joinToString(" · ").let { if (it.isNotEmpty()) Text(it, color = AV.TextMuted, fontSize = 13.sp) }
        val place = placeOf(m, places); val at = m.start(places); val copies = m.item?.copies.orEmpty()
        if (copies.isEmpty()) Text("This file isn't connected right now. Plug in its drive or sign in to your server. Your links and bookmarks stay either way.", color = AV.TextMuted, fontSize = 13.sp)
        else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onPlay(listOf(VideoEntry(copies[0].uri, copies[0].name)), 0, at) }, modifier = Modifier.tvFocus()) { Text(if (at != null) "▶ Resume at ${shortTime(at)}" else "▶ Play") }
                if (at != null) OutlinedButton(onClick = { onPlay(listOf(VideoEntry(copies[0].uri, copies[0].name)), 0, 0) }, modifier = Modifier.tvFocus()) { Text("From the start", color = AV.Amber) }
            }
            Fact("From", copies[0].where); if (place?.done == true) Text("✓ Watched", color = AV.TextMuted, fontSize = 13.sp)
            copies.drop(1).forEach { c -> TextButton(onClick = { onPlay(listOf(VideoEntry(c.uri, c.name)), 0, at) }, modifier = Modifier.tvFocus()) { Text("▶ Play the copy on ${c.where}", color = AV.Amber, fontSize = 13.sp) } }
            if (copies[0].uri.startsWith("jellyfin:") && s.server.error != null) Text("Home server: ${s.server.error}", color = AV.Warn, fontSize = 12.sp)
        }

        Head("People in this match")
        val own = r.user.files[m.key]?.people.orEmpty()
        m.people.forEach { id ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { vm.open(id) }, modifier = Modifier.weight(1f).tvFocus()) { Text(who(id), color = AV.Amber, modifier = Modifier.fillMaxWidth()) }
                if (id in own) XText { vm.unlinkPerson(m.name, id) } else Text("from the video lead", color = AV.TextMuted, fontSize = 12.sp)
            }
        }
        m.suggested.forEach { h ->
            Column {
                Text(who(h.person) + if (h.sure) " · named in the title" else " · one-word name: check", color = AV.TextMuted, fontSize = 13.sp)
                Row { TextButton(onClick = { vm.linkPeople(listOf(m.name), h.person) }, modifier = Modifier.tvFocus()) { Text("✓ Yes", color = AV.Amber) }; TextButton(onClick = { vm.notInMatch(m.name, h.person) }, modifier = Modifier.tvFocus()) { Text("Not in it", color = AV.TextMuted) } }
            }
        }
        TextButton(onClick = { addPeople = true }, modifier = Modifier.tvFocus()) { Text("+ Add someone", color = AV.Amber) }

        Head("Bookmarks")
        if (m.marks.isEmpty()) Text("Tap + Bookmark while it plays, or add a time here.", color = AV.TextMuted, fontSize = 13.sp)
        m.marks.forEach { k ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(enabled = copies.isNotEmpty(), onClick = { onPlay(listOf(VideoEntry(copies[0].uri, copies[0].name)), 0, k.ms) }, modifier = Modifier.weight(1f).tvFocus()) { Text("▶ ${shortTime(k.ms)}  ${k.label.ifBlank { "Bookmark" }}", color = if (copies.isEmpty()) AV.TextMuted else AV.Amber, modifier = Modifier.fillMaxWidth()) }
                XText("✎") { naming = k }; XText { vm.removeMark(m.name, k) }
            }
        }
        TextButton(onClick = { addMark = true }, modifier = Modifier.tvFocus()) { Text("+ Add a time", color = AV.Amber) }

        Head("Video lead")
        m.leads.forEach { v -> TextButton(onClick = { vm.open(v) }, modifier = Modifier.tvFocus()) { Text(r.catalog.videos.firstOrNull { it.id == v }?.name ?: v, color = AV.Amber) } }
        val hints = remember(r.catalog, r.user, m) { RsMatches.leadHints(r.catalog, r.user, m) }
        val link = { v: String -> vm.addMedia(v, RsMedia(copies.firstOrNull()?.uri ?: ("file-name:" + android.net.Uri.encode(m.name)), m.name)) }
        hints.forEach { h ->
            Column {
                Text(h.video.name + if (h.sameId) " · same video ID" else " · same people, maybe a different match. Check the date: ${h.video.date.ifBlank { "none listed" }}", color = AV.TextMuted, fontSize = 13.sp)
                TextButton(onClick = { link(h.video.id) }, modifier = Modifier.tvFocus()) { Text("It's this one", color = AV.Amber) }
            }
        }
        if (r.catalog.videos.isNotEmpty()) TextButton(onClick = { addLead = true }, modifier = Modifier.tvFocus()) { Text("+ Link a video lead", color = AV.Amber) }
        Head("File")
        Text(m.name, color = AV.TextMuted, fontSize = 12.sp)
        if (addLead) {
            var q by remember { mutableStateOf("") }
            ListDialog("Which lead is this file?", "", q, { q = it }, { addLead = false }, Ringside.videos(r.catalog, r.user, RsFilter(query = q), false).filter { it.id !in m.leads }.take(80), { it.id }) { v -> PickRow(v.name, listOf(v.show, v.date).filter { it.isNotBlank() }.joinToString(" · ")) { link(v.id); addLead = false } }
        }
    }
    if (addPeople) {
        var q by remember { mutableStateOf("") }
        ListDialog("Who else is in it?", "", q, { q = it }, { addPeople = false }, Ringside.people(r.catalog, r.user, RsFilter(query = q)).filter { it.id !in m.people }.take(80), { it.id }) { x -> PickRow(x.name, listOf(x.id, x.alias).filter { it.isNotBlank() }.joinToString(" · ")) { vm.linkPeople(listOf(m.name), x.id); addPeople = false } }
    }
    if (addMark) {
        var t by remember { mutableStateOf("") }; var label by remember { mutableStateOf("") }; var bad by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { addMark = false }, title = { Text("Bookmark a time") }, text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = t, onValueChange = { t = it.take(9); bad = false }, singleLine = true, label = { Text("Time, like 12:40") })
            OutlinedTextField(value = label, onValueChange = { label = it.take(120) }, singleLine = true, label = { Text("What happens (optional)") })
            if (bad) Text("Type the time like 12:40 or 1:02:03.", color = AV.Warn, fontSize = 12.sp) } },
            confirmButton = { TextButton(onClick = { val ms = RsMatches.time(t); if (ms == null) bad = true else { vm.addMark(m.name, RsMark(ms, label)); addMark = false } }) { Text("Save") } }, dismissButton = { TextButton(onClick = { addMark = false }) { Text("Cancel") } })
    }
    naming?.let { k -> TextDialog("Bookmark at ${shortTime(k.ms)}", "What happens", k.label, "", { naming = null }) { vm.renameMark(m.name, k, it); true } }
}

/** Under a match playing in Watch: bookmark this moment, jump to one, or open its Ringside page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RingsideStrip(ring: RingsideViewModel, uri: String, title: String, video: VideoEditorViewModel, onRingside: () -> Unit) {
    val r by ring.ui.collectAsStateWithLifecycle()
    if (r.catalog.people.isEmpty()) return
    val m = remember(r.library, r.hits, r.user, uri) {
        val item = r.library.firstOrNull { i -> i.copies.any { it.uri == uri } }
        RsMatches.rows(listOfNotNull(item), r.hits, r.user).firstOrNull { if (item != null) it.key == item.key else it.key == RsMatches.key(title) }
    } ?: return
    if (!m.linked && m.suggested.isEmpty() && m.marks.isEmpty() && r.open != RS_FILE + m.key) return
    var last by remember(uri) { mutableStateOf<RsMark?>(null) }; var naming by remember { mutableStateOf<RsMark?>(null) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = { val k = RsMark(video.player.currentPosition.coerceAtLeast(0)); ring.addMark(m.name, k); last = k }, modifier = Modifier.tvFocus()) { Text("+ Bookmark", color = AV.Amber) }
        last?.takeIf { it in m.marks }?.let { k -> TextButton(onClick = { naming = k }, modifier = Modifier.tvFocus()) { Text("Name ${shortTime(k.ms)}", color = AV.Amber) } }
        m.marks.forEach { k -> TextButton(onClick = { video.seekTo(k.ms) }, modifier = Modifier.tvFocus()) { Text("▶ ${shortTime(k.ms)} ${k.label}".trim(), color = AV.Text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) } }
        TextButton(onClick = { ring.showMatch(m.key); onRingside() }, modifier = Modifier.tvFocus()) { Text("Ringside ›", color = AV.Amber) }
    }
    naming?.let { k -> TextDialog("Bookmark at ${shortTime(k.ms)}", "What happens", k.label, "", { naming = null }) { ring.renameMark(m.name, k, it); true } }
}
