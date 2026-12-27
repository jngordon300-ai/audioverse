package com.jaygordonai.audioverse.app.ringside

import android.app.Application
import android.net.Uri
import android.util.AtomicFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

enum class RsTab(val label: String) { PEOPLE("People"), FOOTAGE("Footage"), SHORTLIST("Shortlist") }

data class RingsideUi(
    val loading: Boolean = true,
    val catalog: RsCatalog = RsCatalog.EMPTY,
    val user: RsUser = RsUser(),
    val tab: RsTab = RsTab.PEOPLE,
    val filters: Map<RsTab, RsFilter> = emptyMap(),
    /** ID of the open record (P… or V…). */
    val open: String? = null,
    val pending: RsImport? = null,
    val diff: RsDiff? = null,
    val canUndo: Boolean = false,
    val message: String? = null
) {
    /** The open tab's own search and filters. */
    val filter: RsFilter get() = filters[tab] ?: RsFilter()
}

/**
 * Catalog and personal additions live together in one app-private file, replaced atomically:
 * an import lands completely or not at all. The copy from before the last import is kept for Undo.
 */
class RingsideViewModel(app: Application) : AndroidViewModel(app) {
    private val _ui = MutableStateFlow(RingsideUi())
    val ui = _ui.asStateFlow()
    private val dir = File(app.filesDir, "ringside").apply { mkdirs() }
    private val main = AtomicFile(File(dir, "ringside.json"))
    private val before = AtomicFile(File(dir, "before_import.json"))
    private val lock = Mutex()

    init {
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { load() }
            _ui.update { it.copy(loading = false, catalog = r.first, user = r.second, canUndo = before.baseFile.exists(), message = r.third) }
        }
    }

    private fun load(): Triple<RsCatalog, RsUser, String?> {
        var c = RsCatalog.EMPTY; var u = RsUser(); var note: String? = null
        if (main.baseFile.exists()) {
            val saved = try { Ringside.read(main.readFully().toString(Charsets.UTF_8), saved = true) } catch (e: Exception) { null }
            if (saved is RsImport.Catalog) { c = saved.catalog; u = saved.user ?: RsUser() }
            else {
                // Never overwrite something that can't be read: set it aside.
                main.baseFile.renameTo(File(dir, "unreadable_${System.currentTimeMillis()}.json"))
                note = "The saved catalog couldn't be read, so it was set aside. Import your file again."
            }
        }
        // Optional bundled catalog (private builds only): added once, and again only when it's newer.
        val seed = try { getApplication<Application>().assets.open(SEED).use { it.readBytes().toString(Charsets.UTF_8) } } catch (e: Exception) { null }
        if (seed != null) {
            val s = Ringside.read(seed)
            if (s is RsImport.Catalog && (c.isEmpty || Ringside.older(c.version, s.catalog.version))) {
                c = Ringside.merge(c, s.catalog)
                try { write(main, Ringside.export(c, u)) } catch (e: Exception) { note = "Couldn't save the catalog: is storage full?" }
            }
        }
        return Triple(c, u, note)
    }

    private fun write(f: AtomicFile, text: String) {
        val o = f.startWrite()
        try { o.write(text.toByteArray()); f.finishWrite(o) } catch (e: Exception) { f.failWrite(o); throw e }
    }

    private fun save() = viewModelScope.launch {
        // The state is read inside the lock, so the last write always holds the newest state.
        val ok = lock.withLock { withContext(Dispatchers.IO) { val s = _ui.value; try { write(main, Ringside.export(s.catalog, s.user)); true } catch (e: Exception) { false } } }
        if (!ok) _ui.update { it.copy(message = "Couldn't save: is storage full?") }
    }

    // ---------------- browsing ----------------

    fun setTab(t: RsTab) = _ui.update { s -> if (s.tab == t) s else s.copy(tab = t, open = null) }
    fun setFilter(f: RsFilter) = _ui.update { it.copy(filters = it.filters + (it.tab to f)) }
    fun open(id: String?) = _ui.update { it.copy(open = id) }
    fun clearMessage() = _ui.update { it.copy(message = null) }

    // ---------------- your additions ----------------

    private fun edit(f: (RsUser) -> RsUser) { _ui.update { it.copy(user = f(it.user)) }; save() }
    private fun Set<String>.toggle(x: String) = if (x in this) this - x else this + x
    fun toggleFavorite(id: String) = edit { it.copy(favorites = it.favorites.toggle(id)) }
    fun toggleShortlist(id: String) = edit { it.copy(shortlist = it.shortlist.toggle(id)) }
    fun setNote(id: String, text: String) = edit { it.copy(notes = if (text.isBlank()) it.notes - id else it.notes + (id to text.trim().take(4000))) }
    fun toggleParticipant(video: String, person: String) = edit { u ->
        val n = u.participants[video].orEmpty().toggle(person)
        u.copy(participants = if (n.isEmpty()) u.participants - video else u.participants + (video to n))
    }
    fun addMedia(video: String, m: RsMedia) { if (Ringside.mediaOk(m.uri)) edit { u ->
        u.copy(media = u.media + (video to (u.media[video].orEmpty() + m).distinctBy { it.uri })) } }
    fun removeMedia(video: String, uri: String) = edit { u ->
        val n = u.media[video].orEmpty().filterNot { it.uri == uri }
        u.copy(media = if (n.isEmpty()) u.media - video else u.media + (video to n))
    }
    fun addSource(video: String, url: String): Boolean {
        val ok = Ringside.safeLink(url) ?: return false
        edit { u -> u.copy(sources = u.sources + (video to (u.sources[video].orEmpty() + ok).distinct())) }
        return true
    }
    fun removeSource(video: String, url: String) = edit { u ->
        val n = u.sources[video].orEmpty() - url
        u.copy(sources = if (n.isEmpty()) u.sources - video else u.sources + (video to n))
    }

    // ---------------- import, undo, export ----------------

    fun pickImport(uri: Uri) = viewModelScope.launch {
        val r = withContext(Dispatchers.IO) {
            try {
                getApplication<Application>().contentResolver.openInputStream(uri)!!.use { i ->
                    val out = ByteArrayOutputStream(); val b = ByteArray(64 * 1024)
                    while (true) { val n = i.read(b); if (n < 0) break; out.write(b, 0, n); if (out.size() > Ringside.MAX_BYTES) break }
                    if (out.size() > Ringside.MAX_BYTES) RsImport.Bad(listOf("The file is larger than 5 MB")) else Ringside.read(out.toString("UTF-8"))
                }
            } catch (e: Exception) { RsImport.Bad(listOf("Couldn't open that file")) }
        }
        _ui.update { it.copy(pending = r, diff = if (r is RsImport.Bad) null else Ringside.preview(r, it.catalog, it.user)) }
    }
    fun cancelImport() = _ui.update { it.copy(pending = null, diff = null) }
    fun confirmImport() = viewModelScope.launch {
        val msg = lock.withLock {
            val s = _ui.value; val i = s.pending ?: return@withLock null
            val (c, u) = Ringside.apply(i, s.catalog, s.user)
            val ok = withContext(Dispatchers.IO) {
                try { write(before, Ringside.undoCopy(s.catalog.orStub(), s.user, u)); write(main, Ringside.export(c.orStub(), u)); true } catch (e: Exception) { false }
            }
            if (ok) _ui.update { it.copy(catalog = c, user = Ringside.apply(i, it.catalog, it.user).second, canUndo = true) }
            if (ok) "Imported. Undo is under Import / export." else "Nothing was changed: couldn't save the import."
        }
        _ui.update { it.copy(pending = null, diff = null, message = msg) }
    }
    /** Takes the last import back. Anything you added or changed since then stays: see [Ringside.undo]. */
    fun undoImport() = viewModelScope.launch {
        val ok = lock.withLock { withContext(Dispatchers.IO) {
            try {
                val text = before.readFully().toString(Charsets.UTF_8)
                val (c, u) = Ringside.undo(text, _ui.value.user)!!
                write(main, Ringside.export(c.orStub(), u)); before.delete()
                _ui.update { it.copy(catalog = c, user = Ringside.undo(text, it.user)!!.second, open = null, canUndo = false) }
                true
            } catch (e: Exception) { false }
        } }
        _ui.update { it.copy(message = if (ok) "The last import was undone. Your own notes, favorites and links were kept." else "Couldn't undo the import.") }
    }
    /** A valid empty catalog, so an "everything before the first import" copy can be read back. */
    private fun RsCatalog.orStub() = if (root.opt("version") == null) RsCatalog(JSONObject(root.toString()).put("version", "0"), people, videos) else this

    fun exportTo(uri: Uri, part: RsPart) = viewModelScope.launch {
        val s = _ui.value
        val ok = withContext(Dispatchers.IO) { try { getApplication<Application>().contentResolver.openOutputStream(uri, "wt")!!.use { it.write(Ringside.export(s.catalog, s.user, part).toByteArray()) }; true } catch (e: Exception) { false } }
        _ui.update { it.copy(message = if (ok) "Exported. The file holds your notes and choices, no logins." else "Couldn't write that file.") }
    }

    companion object { const val SEED = "ringside.json" }
}
