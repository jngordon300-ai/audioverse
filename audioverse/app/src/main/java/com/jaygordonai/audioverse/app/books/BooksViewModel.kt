package com.jaygordonai.audioverse.app.books

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BooksUi(
    val books: List<Book> = emptyList(),
    val folders: List<Pair<String, String>> = emptyList(), // uri to label
    val shelves: List<String> = emptyList(),
    val scanning: String? = null,
    val loaded: Boolean = false,
    /** A book to open as soon as Books shows (the manual, from a tab's quick card). */
    val openId: String? = null
)

class BooksViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx: Application get() = getApplication()
    private val _ui = MutableStateFlow(BooksUi())
    val ui: StateFlow<BooksUi> = _ui.asStateFlow()
    private var scanJob: Job? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val books = Bookshelf.withManual(ctx, Bookshelf.load(ctx))
            Bookshelf.save(ctx, books)
            _ui.update { it.copy(books = books, folders = folderList(), shelves = Bookshelf.shelves(ctx), loaded = true) }
            if (Bookshelf.folders(ctx).isNotEmpty()) rescan()
        }
    }

    private fun folderList() = Bookshelf.folders(ctx).map { it to Bookshelf.label(Uri.parse(it)) }

    fun addFolder(uri: Uri) { Bookshelf.addFolder(ctx, uri); _ui.update { it.copy(folders = folderList()) }; rescan() }
    fun removeFolder(uri: String) {
        Bookshelf.removeFolder(ctx, uri)
        val label = Bookshelf.label(Uri.parse(uri))
        update { list -> list.filterNot { it.folder.startsWith(label) } }
        _ui.update { it.copy(folders = folderList()) }
    }

    fun rescan() {
        scanJob?.cancel()
        scanJob = viewModelScope.launch(Dispatchers.IO) {
            _ui.update { it.copy(scanning = "Looking for books…") }
            try {
                val old = _ui.value.books
                val books = Bookshelf.withManual(ctx, Bookshelf.scan(ctx, old.filterNot { it.id == Bookshelf.MANUAL_ID }) { p -> _ui.update { it.copy(scanning = p) } }, old)
                Bookshelf.save(ctx, books)
                _ui.update { it.copy(books = books) }
            } finally { _ui.update { it.copy(scanning = null) } }
        }
    }

    private fun update(f: (List<Book>) -> List<Book>) {
        _ui.update { it.copy(books = f(it.books)) }
        val snap = _ui.value.books
        viewModelScope.launch(Dispatchers.IO) { Bookshelf.save(ctx, snap) }
    }
    private fun edit(id: String, f: (Book) -> Book) = update { list -> list.map { if (it.id == id) f(it) else it } }

    fun openManual() = _ui.update { it.copy(openId = Bookshelf.MANUAL_ID) }
    fun consumeOpen() = _ui.update { it.copy(openId = null) }

    fun toggleFavorite(id: String) = edit(id) { it.copy(favorite = !it.favorite) }
    fun opened(id: String) = edit(id) { it.copy(lastOpened = System.currentTimeMillis()) }
    fun saveProgress(id: String, position: String, progress: Float, pages: Int? = null) =
        edit(id) { it.copy(position = position, progress = progress.coerceIn(0f, 1f), pages = pages ?: it.pages) }
    fun markFinished(id: String) = edit(id) { it.copy(progress = 1f) }
    fun resetProgress(id: String) = edit(id) { it.copy(progress = 0f, position = "") }

    fun createShelf(name: String) {
        val n = name.trim().take(30).ifEmpty { return }
        val s = (_ui.value.shelves + n).distinct().sorted()
        Bookshelf.saveShelves(ctx, s); _ui.update { it.copy(shelves = s) }
    }
    fun deleteShelf(name: String) {
        val s = _ui.value.shelves - name
        Bookshelf.saveShelves(ctx, s); _ui.update { it.copy(shelves = s) }
        update { list -> list.map { it.copy(shelves = it.shelves - name) } }
    }
    // ---- many books at once (Select mode)
    private fun editMany(ids: Set<String>, f: (Book) -> Book) = update { list -> list.map { if (it.id in ids) f(it) else it } }
    fun addToShelf(ids: Set<String>, shelf: String) = editMany(ids) { it.copy(shelves = it.shelves + shelf) }
    fun removeFromShelf(ids: Set<String>, shelf: String) = editMany(ids) { it.copy(shelves = it.shelves - shelf) }
    fun setFavorite(ids: Set<String>, on: Boolean) = editMany(ids) { it.copy(favorite = on) }
    fun markFinished(ids: Set<String>) = editMany(ids) { it.copy(progress = 1f) }

    fun toggleShelf(id: String, shelf: String) = edit(id) { if (shelf in it.shelves) it.copy(shelves = it.shelves - shelf) else it.copy(shelves = it.shelves + shelf) }
}
