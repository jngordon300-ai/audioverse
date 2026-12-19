package com.jaygordonai.audioverse.app.books

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

data class Book(
    val id: String,
    val uri: String,
    val title: String,
    val author: String,
    /** "epub" or "pdf". */
    val format: String,
    /** Where it lives, e.g. "Phone · Books/Magazines". */
    val folder: String,
    val size: Long,
    val modified: Long,
    /** Cached cover image (app-private), or null. */
    val cover: String? = null,
    val pages: Int = 0,
    /** 0..1 */
    val progress: Float = 0f,
    /** pdf: page index; epub: "chapter:fraction". */
    val position: String = "",
    val lastOpened: Long = 0,
    val favorite: Boolean = false,
    val shelves: Set<String> = emptySet()
)

/**
 * The Bookshelf's storage: picked folders (system folder picker, read-only access to those folders
 * only), the book index with progress, shelves and favorites (app-private JSON), and covers
 * (app-private JPEGs). Nothing is uploaded.
 */
object Bookshelf {

    private const val MAX_FILES = 20_000
    val bookExt = setOf("epub", "pdf")

    private fun prefs(c: Context) = c.getSharedPreferences("audioverse_books", Context.MODE_PRIVATE)
    fun folders(c: Context): List<String> = prefs(c).getStringSet("trees", emptySet())!!.sorted()
    fun shelves(c: Context): List<String> = prefs(c).getStringSet("shelves", emptySet())!!.sorted()
    fun saveShelves(c: Context, s: Collection<String>) = prefs(c).edit().putStringSet("shelves", s.toSet()).apply()

    fun addFolder(c: Context, tree: Uri) {
        try { c.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: SecurityException) { }
        prefs(c).edit().putStringSet("trees", folders(c).toSet() + tree.toString()).apply()
    }

    fun removeFolder(c: Context, tree: String) {
        try { c.contentResolver.releasePersistableUriPermission(Uri.parse(tree), Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
        prefs(c).edit().putStringSet("trees", folders(c).toSet() - tree).apply()
    }

    fun label(tree: Uri): String = com.jaygordonai.audioverse.app.library.FolderLibrary.label(tree)

    // ---------------- index ----------------

    private fun indexFile(c: Context) = File(c.filesDir, "bookshelf.json")
    fun coverDir(c: Context) = File(c.filesDir, "book_covers").apply { mkdirs() }

    fun load(c: Context): List<Book> = try {
        val arr = JSONArray(indexFile(c).readText())
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Book(
                o.getString("id"), o.getString("uri"), o.optString("title"), o.optString("author"), o.optString("format"),
                o.optString("folder"), o.optLong("size"), o.optLong("mod"), o.optString("cover").ifBlank { null }, o.optInt("pages"),
                o.optDouble("progress", 0.0).toFloat(), o.optString("pos"), o.optLong("opened"), o.optBoolean("fav"),
                o.optJSONArray("shelves")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet()
            )
        }
    } catch (_: Exception) { emptyList() }

    fun save(c: Context, books: List<Book>) {
        val arr = JSONArray()
        books.forEach { b ->
            arr.put(JSONObject().apply {
                put("id", b.id); put("uri", b.uri); put("title", b.title); put("author", b.author); put("format", b.format)
                put("folder", b.folder); put("size", b.size); put("mod", b.modified); put("cover", b.cover ?: ""); put("pages", b.pages)
                put("progress", b.progress.toDouble()); put("pos", b.position); put("opened", b.lastOpened); put("fav", b.favorite)
                put("shelves", JSONArray(b.shelves.toList()))
            })
        }
        val f = indexFile(c); val tmp = File(f.path + ".tmp")
        tmp.writeText(arr.toString()); tmp.renameTo(f)
    }

    fun idOf(uri: String) = "b" + (uri.hashCode().toLong() and 0xffffffffL).toString(16)

    // ---------------- scan ----------------

    private class Ref(val uri: Uri, val name: String, val size: Long, val modified: Long, val dir: String)

    /** Finds books in the picked folders; reads title, author and cover only for new or changed files. */
    suspend fun scan(c: Context, old: List<Book>, onProgress: (String) -> Unit): List<Book> = withContext(Dispatchers.IO) {
        val byUri = old.associateBy { it.uri }
        val out = ArrayList<Book>()
        val seen = HashSet<String>()
        for (treeStr in folders(c)) {
            val tree = Uri.parse(treeStr)
            val label = label(tree)
            val files = try { walk(c, tree) } catch (_: Exception) { null }
            if (files == null) { out += old.filter { it.folder.startsWith(label) && it.uri !in seen }.onEach { seen += it.uri }; continue } // unplugged: keep
            files.forEachIndexed { i, f ->
                ensureActive()
                val key = f.uri.toString()
                if (!seen.add(key)) return@forEachIndexed
                if (i % 10 == 0) onProgress("Reading $label · ${i + 1} of ${files.size}")
                val prev = byUri[key]
                val folder = if (f.dir.isEmpty()) label else "$label/${f.dir}"
                out += if (prev != null && prev.modified == f.modified && prev.size == f.size) prev.copy(folder = folder)
                else describe(c, f, folder, prev)
            }
        }
        out.sortedBy { it.title.lowercase() }
    }

    private fun describe(c: Context, f: Ref, folder: String, prev: Book?): Book {
        val ext = f.name.substringAfterLast('.').lowercase()
        val id = idOf(f.uri.toString())
        val base = Book(id, f.uri.toString(), prettyName(f.name), "", ext, folder, f.size, f.modified,
            progress = prev?.progress ?: 0f, position = prev?.position ?: "", lastOpened = prev?.lastOpened ?: 0,
            favorite = prev?.favorite ?: false, shelves = prev?.shelves ?: emptySet())
        return try {
            if (ext == "epub") describeEpub(c, f, base) else describePdf(c, f, base)
        } catch (_: Exception) { base }
    }

    private fun describeEpub(c: Context, f: Ref, base: Book): Book {
        if (f.size > 150L * 1024 * 1024) return base
        val tmp = File(c.cacheDir, "scan.epub")
        c.contentResolver.openInputStream(f.uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } } ?: return base
        try {
            ZipFile(tmp).use { zip ->
                val info = Epub.parse { p -> zip.getEntry(p)?.let { e -> if (e.size > 8L * 1024 * 1024) null else zip.getInputStream(e).use { it.readBytes() } } }
                    ?: return base
                val cover = info.coverPath?.let { p -> zip.getEntry(p) }?.let { e -> zip.getInputStream(e).use { s -> saveCover(c, base.id, BitmapFactory.decodeStream(s)) } }
                return base.copy(title = info.title ?: base.title, author = info.author ?: "", cover = cover, pages = info.spine.size)
            }
        } finally { tmp.delete() }
    }

    private fun describePdf(c: Context, f: Ref, base: Book): Book {
        c.contentResolver.openFileDescriptor(f.uri, "r")?.use { pfd ->
            PdfRenderer(pfd).use { r ->
                if (r.pageCount == 0) return base
                val cover = r.openPage(0).use { p ->
                    val w = 360; val h = (w * p.height / p.width.coerceAtLeast(1)).coerceIn(200, 720)
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
                    p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    saveCover(c, base.id, bmp)
                }
                return base.copy(pages = r.pageCount, cover = cover)
            }
        }
        return base
    }

    private fun saveCover(c: Context, id: String, src: Bitmap?): String? {
        src ?: return null
        val w = 360
        val bmp = if (src.width > w) Bitmap.createScaledBitmap(src, w, (src.height * w.toFloat() / src.width).toInt().coerceAtLeast(1), true) else src
        val f = File(coverDir(c), "$id.jpg")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        return f.path
    }

    /** "the_great_gatsby-F_Scott.epub" → "The great gatsby F Scott". */
    fun prettyName(file: String): String =
        file.substringBeforeLast('.').replace('_', ' ').replace(Regex("\\s+-\\s+|-"), " ").replace(Regex("\\s+"), " ").trim()
            .replaceFirstChar { it.uppercase() }

    private fun walk(c: Context, tree: Uri): List<Ref> {
        val out = ArrayList<Ref>()
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val probe = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        c.contentResolver.query(probe, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { if (!it.moveToFirst()) error("gone") } ?: error("gone")
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        val stack = ArrayDeque<Triple<String, Int, String>>().apply { add(Triple(rootId, 0, "")) }
        while (stack.isNotEmpty() && out.size < MAX_FILES) {
            val (docId, depth, dir) = stack.removeLast()
            c.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId), cols, null, null, null)?.use { cur ->
                while (cur.moveToNext() && out.size < MAX_FILES) {
                    val id = cur.getString(0) ?: continue
                    val name = cur.getString(1) ?: continue
                    if (name.startsWith(".")) continue
                    if (cur.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (depth < 12) stack.add(Triple(id, depth + 1, if (dir.isEmpty()) name else "$dir/$name"))
                    } else if (name.substringAfterLast('.', "").lowercase() in bookExt) {
                        out += Ref(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, cur.getLong(3), cur.getLong(4), dir)
                    }
                }
            }
        }
        return out
    }

    // ---------------- built-in manual ----------------

    const val MANUAL_ID = "builtin-manual"
    const val MANUAL_FOLDER = "Built in"

    /**
     * Puts the AudioVerse Manual (shipped in the app as assets/manual) at the front of the shelf.
     * When the app is updated and the manual's version changes, the old copy is replaced with the new one
     * (reading position starts over, since chapters move between editions); favorites and shelves carry over.
     */
    fun withManual(c: Context, books: List<Book>, previous: List<Book> = books): List<Book> {
        val rest = books.filterNot { it.id == MANUAL_ID }
        val version = try {
            JSONObject(c.assets.open("manual/manual.json").bufferedReader().use { it.readText() }).optString("version")
        } catch (_: Exception) { return rest }
        val prev = previous.firstOrNull { it.id == MANUAL_ID }
        val f = File(File(c.filesDir, "manual").apply { mkdirs() }, "AudioVerse-Manual.epub")
        val replace = prev == null || !f.exists() || prefs(c).getString("manual_version", null) != version
        if (replace) {
            try {
                val tmp = File(f.path + ".tmp")
                c.assets.open("manual/AudioVerse-Manual.epub").use { i -> tmp.outputStream().use { i.copyTo(it) } }
                if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            } catch (_: Exception) { return rest }
            File(File(c.cacheDir, "reading"), "$MANUAL_ID.epub").delete() // the reader's copy of the old edition
            prefs(c).edit().putString("manual_version", version).apply()
        }
        val base = Book(
            MANUAL_ID, Uri.fromFile(f).toString(), "AudioVerse Manual", "Version $version", "epub", MANUAL_FOLDER, f.length(), f.lastModified(),
            favorite = prev?.favorite ?: false, shelves = prev?.shelves ?: emptySet(), lastOpened = prev?.lastOpened ?: 0
        )
        val book = if (!replace && prev != null) prev.copy(uri = base.uri, size = base.size, modified = base.modified, author = base.author, folder = MANUAL_FOLDER)
        else try {
            ZipFile(f).use { zip ->
                val info = Epub.parse { p -> zip.getEntry(p)?.let { e -> zip.getInputStream(e).use { it.readBytes() } } }
                val cover = info?.coverPath?.let { p -> zip.getEntry(p) }?.let { e -> zip.getInputStream(e).use { s -> saveCover(c, MANUAL_ID, BitmapFactory.decodeStream(s)) } }
                base.copy(cover = cover, pages = info?.spine?.size ?: 0)
            }
        } catch (_: Exception) { base }
        return listOf(book) + rest
    }

    /** A local copy of an EPUB for the reader (random access); keeps the 3 most recent. */
    fun readerCopy(c: Context, b: Book): File? {
        val dir = File(c.cacheDir, "reading").apply { mkdirs() }
        val f = File(dir, "${b.id}.epub")
        if (!f.exists() || f.length() != b.size) {
            c.contentResolver.openInputStream(Uri.parse(b.uri))?.use { input -> f.outputStream().use { input.copyTo(it) } } ?: return null
        }
        f.setLastModified(System.currentTimeMillis())
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(3)?.forEach { it.delete() }
        return f
    }
}
