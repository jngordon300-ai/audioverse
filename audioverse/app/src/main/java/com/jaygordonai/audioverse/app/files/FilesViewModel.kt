package com.jaygordonai.audioverse.app.files

import android.app.Application
import android.app.usage.StorageStatsManager
import android.content.ContentUris
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

enum class FileKind { IMAGE, VIDEO, AUDIO }

/** One photo, video or audio file from Android's media index. Read through its content:// link only. */
data class MediaFile(
    val id: Long,
    val uri: Uri,
    val kind: FileKind,
    val name: String,
    val size: Long,
    val modifiedSec: Long,
    val addedSec: Long,
    val mime: String,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val folder: String
)

enum class FileCategory(val label: String) {
    ALL("All"), IMAGES("Images"), VIDEOS("Videos"), AUDIO("Audio"), DOWNLOADS("Downloads"),
    RECENT("New (7 days)"), LARGEST("Largest"), TRASH("Recycle Bin")
}

enum class FileSort(val label: String) { NEWEST("Newest"), LARGEST("Largest"), NAME("Name") }

data class StorageInfo(val total: Long = 0, val free: Long = 0)

data class FilesUi(
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val all: List<MediaFile> = emptyList(),
    val trash: List<MediaFile> = emptyList(),
    val category: FileCategory = FileCategory.ALL,
    val sort: FileSort = FileSort.NEWEST,
    val query: String = "",
    val visible: List<MediaFile> = emptyList(),
    val storage: StorageInfo = StorageInfo(),
    val selected: Set<Long> = emptySet(),
    val message: String? = null
) {
    fun count(c: FileCategory): Int = FilesViewModel.filter(this, c).size
    fun bytes(k: FileKind): Long = all.filter { it.kind == k }.sumOf { it.size }
}

/**
 * AudioVerse Files: an independent media browser built on Android's MediaStore.
 * Read-only except for Android's own Recycle Bin (30-day trash), which always asks you in a system dialog.
 * Nothing leaves the phone.
 */
class FilesViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx: Application get() = getApplication()
    private val _ui = MutableStateFlow(FilesUi())
    val ui: StateFlow<FilesUi> = _ui.asStateFlow()

    // ~32 MB of thumbnails, at most 3 decoded at once.
    private val thumbs = object : LruCache<Long, Bitmap>(32 * 1024 * 1024) { override fun sizeOf(key: Long, value: Bitmap) = value.byteCount }
    private val thumbGate = Semaphore(3)

    fun load() {
        if (_ui.value.loading) return
        _ui.update { it.copy(loading = true, message = null) }
        viewModelScope.launch {
            val (all, trash, storage) = withContext(Dispatchers.IO) {
                val a = query(FileKind.IMAGE, false) + query(FileKind.VIDEO, false) + query(FileKind.AUDIO, false)
                val t = if (Build.VERSION.SDK_INT >= 30) query(FileKind.IMAGE, true) + query(FileKind.VIDEO, true) + query(FileKind.AUDIO, true) else emptyList()
                Triple(a, t, storage())
            }
            _ui.update { recompute(it.copy(loading = false, loaded = true, all = all, trash = trash, storage = storage, selected = emptySet())) }
        }
    }

    private fun collection(kind: FileKind): Uri = when (kind) {
        FileKind.IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        FileKind.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        FileKind.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    }

    private fun query(kind: FileKind, trashed: Boolean): List<MediaFile> {
        val base = collection(kind)
        val cols = mutableListOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT, MediaStore.MediaColumns.RELATIVE_PATH
        )
        if (kind != FileKind.IMAGE) cols += MediaStore.MediaColumns.DURATION
        val out = ArrayList<MediaFile>()
        try {
            val cursor = if (Build.VERSION.SDK_INT >= 30) {
                val args = Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, if (trashed) MediaStore.MATCH_ONLY else MediaStore.MATCH_EXCLUDE)
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_EXCLUDE)
                }
                ctx.contentResolver.query(base, cols.toTypedArray(), args, null)
            } else ctx.contentResolver.query(base, cols.toTypedArray(), null, null, null)
            cursor?.use { c ->
                val iId = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val iName = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val iSize = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val iMod = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                val iAdd = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                val iMime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val iW = c.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
                val iH = c.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
                val iPath = c.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
                val iDur = if (kind != FileKind.IMAGE) c.getColumnIndex(MediaStore.MediaColumns.DURATION) else -1
                while (c.moveToNext()) {
                    val id = c.getLong(iId)
                    out += MediaFile(
                        id = id, uri = ContentUris.withAppendedId(base, id), kind = kind,
                        name = c.getString(iName) ?: "Untitled", size = c.getLong(iSize),
                        modifiedSec = c.getLong(iMod), addedSec = c.getLong(iAdd), mime = c.getString(iMime) ?: "",
                        width = c.getInt(iW), height = c.getInt(iH),
                        durationMs = if (iDur >= 0) c.getLong(iDur) else 0L,
                        folder = (c.getString(iPath) ?: "").trimEnd('/')
                    )
                }
            }
        } catch (_: SecurityException) { // permission for this kind not granted
        } catch (_: Exception) { }
        return out
    }

    private fun storage(): StorageInfo = try {
        val ssm = ctx.getSystemService(StorageStatsManager::class.java)
        StorageInfo(ssm.getTotalBytes(StorageManager.UUID_DEFAULT), ssm.getFreeBytes(StorageManager.UUID_DEFAULT))
    } catch (_: Exception) { StorageInfo() }

    // ---------------- Browse ----------------
    fun setCategory(c: FileCategory) = _ui.update { recompute(it.copy(category = c, selected = emptySet())) }
    fun setSort(s: FileSort) = _ui.update { recompute(it.copy(sort = s)) }
    fun setQuery(q: String) = _ui.update { recompute(it.copy(query = q.take(80))) }
    fun toggleSelect(id: Long) = _ui.update { val s = it.selected; it.copy(selected = if (id in s) s - id else s + id) }
    fun clearSelection() = _ui.update { it.copy(selected = emptySet()) }
    fun consumeMessage() = _ui.update { it.copy(message = null) }

    private fun recompute(u: FilesUi): FilesUi {
        val q = u.query.trim()
        var list = filter(u, u.category)
        if (q.isNotEmpty()) list = list.filter { it.name.contains(q, true) || it.folder.contains(q, true) }
        list = when {
            u.category == FileCategory.LARGEST -> list
            u.sort == FileSort.LARGEST -> list.sortedByDescending { it.size }
            u.sort == FileSort.NAME -> list.sortedBy { it.name.lowercase() }
            else -> list.sortedByDescending { maxOf(it.modifiedSec, it.addedSec) }
        }
        return u.copy(visible = list)
    }

    // ---------------- Thumbnails & full images ----------------
    fun cachedThumb(f: MediaFile): Bitmap? = thumbs.get(f.id * 4 + f.kind.ordinal)

    suspend fun thumb(f: MediaFile): Bitmap? {
        val key = f.id * 4 + f.kind.ordinal
        thumbs.get(key)?.let { return it }
        return thumbGate.withPermit {
            withContext(Dispatchers.IO) {
                try { ctx.contentResolver.loadThumbnail(f.uri, Size(320, 320), null) } catch (_: Exception) { null }
            }
        }?.also { thumbs.put(key, it) }
    }

    /** Decodes a photo for the viewer, scaled to at most 2560 px (keeps memory sane); EXIF rotation applied. */
    suspend fun fullImage(f: MediaFile): Bitmap? = withContext(Dispatchers.IO) {
        try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, f.uri)) { decoder, info, _ ->
                val w = info.size.width; val h = info.size.height
                val scale = maxOf(1, maxOf(w, h) / 2560)
                if (scale > 1) decoder.setTargetSize(w / scale, h / scale)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (_: Exception) { null }
    }

    // ---------------- Recycle Bin (Android 11+) ----------------
    /** System dialog that moves files to Android's Recycle Bin (kept 30 days, restorable). */
    fun trashRequest(files: List<MediaFile>, toTrash: Boolean): IntentSender? =
        if (Build.VERSION.SDK_INT >= 30 && files.isNotEmpty()) MediaStore.createTrashRequest(ctx.contentResolver, files.map { it.uri }, toTrash).intentSender else null

    /** System dialog that permanently deletes (used only from the Recycle Bin). */
    fun deleteRequest(files: List<MediaFile>): IntentSender? =
        if (Build.VERSION.SDK_INT >= 30 && files.isNotEmpty()) MediaStore.createDeleteRequest(ctx.contentResolver, files.map { it.uri }).intentSender else null

    fun onActionDone(ok: Boolean, what: String) {
        if (ok) { _ui.update { it.copy(message = what, selected = emptySet()) }; load() }
    }

    companion object {
        private const val DAY = 86_400L
        fun filter(u: FilesUi, c: FileCategory): List<MediaFile> {
            val now = System.currentTimeMillis() / 1000
            return when (c) {
                FileCategory.ALL -> u.all
                FileCategory.IMAGES -> u.all.filter { it.kind == FileKind.IMAGE }
                FileCategory.VIDEOS -> u.all.filter { it.kind == FileKind.VIDEO }
                FileCategory.AUDIO -> u.all.filter { it.kind == FileKind.AUDIO }
                FileCategory.DOWNLOADS -> u.all.filter { it.folder.startsWith("Download", ignoreCase = true) }
                FileCategory.RECENT -> u.all.filter { maxOf(it.addedSec, it.modifiedSec) >= now - 7 * DAY }
                FileCategory.LARGEST -> u.all.sortedByDescending { it.size }.take(200)
                FileCategory.TRASH -> u.trash
            }
        }
    }
}
