package com.jaygordonai.audioverse.app.capture

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.provider.MediaStore
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID

enum class CaptureState { QUEUED, RUNNING, DONE, ERROR, CANCELLED }

data class CaptureJob(
    val id: String,
    val url: String,
    val label: String,
    val playlist: Boolean = false,
    val audio: Boolean,
    val format: String,
    val state: CaptureState = CaptureState.QUEUED,
    val progress: Float = 0f,
    val message: String = "Waiting",
    val outputUri: Uri? = null,
    val outputName: String? = null,
    val mime: String? = null
) { val active get() = state == CaptureState.QUEUED || state == CaptureState.RUNNING }

data class CaptureEngineState(val ready: Boolean = false, val preparing: Boolean = false, val version: String? = null, val updating: Boolean = false, val error: String? = null)

/**
 * Media Capture on the phone: yt-dlp + FFmpeg bundled in the APK (youtubedl-android), one job at a time.
 * Downloads go to the app's private cache first, then are copied into MediaStore
 * (video → Download/AudioVerse Capture, audio → Music/AudioVerse Capture) and the cache is deleted.
 * No shell, no cookies, no logins; only links that pass [CaptureRules].
 */
object CaptureEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<String>(Channel.UNLIMITED)
    private val initLock = Mutex()
    private lateinit var app: Context
    private var started = false

    private val _jobs = MutableStateFlow<List<CaptureJob>>(emptyList())
    val jobs: StateFlow<List<CaptureJob>> = _jobs.asStateFlow()
    private val _engine = MutableStateFlow(CaptureEngineState())
    val engine: StateFlow<CaptureEngineState> = _engine.asStateFlow()
    /** A link shared into AudioVerse from another app, waiting for the listener to confirm. */
    val sharedLink = MutableStateFlow<String?>(null)

    @Synchronized
    fun attach(context: Context) {
        if (started) return
        app = context.applicationContext; started = true
        scope.launch { File(app.cacheDir, "capture").deleteRecursively() }   // leftovers from a killed run
        scope.launch { for (id in queue) runJob(id) }
    }

    fun prepare() { scope.launch { ensureInit() } }

    private suspend fun ensureInit(): Boolean = initLock.withLock {
        if (_engine.value.ready) return true
        _engine.update { it.copy(preparing = true, error = null) }
        return try {
            YoutubeDL.getInstance().init(app)
            FFmpeg.getInstance().init(app)
            _engine.update { it.copy(ready = true, preparing = false, version = YoutubeDL.getInstance().versionName(app)) }
            true
        } catch (e: Throwable) {
            _engine.update { it.copy(preparing = false, error = "The download engine couldn't start on this device.") }
            false
        }
    }

    /** Returns an error message, or null when the job was queued. */
    fun add(raw: String, audio: Boolean, format: String, authorized: Boolean): String? {
        if (!authorized) return "Confirm you own this media or have permission to download it."
        val link = CaptureRules.normalize(raw) ?: return CaptureRules.refusal(raw)
        val url = link.url
        if (!CaptureRules.validFormat(audio, format)) return "Choose a format."
        if (_jobs.value.count { it.active } >= 20) return "The queue is full. Wait for some jobs to finish."
        val label = (if (link.playlist) "Playlist · " else "") + url.removePrefix("https://").removePrefix("www.").take(80)
        val job = CaptureJob(UUID.randomUUID().toString().replace("-", ""), url, label, link.playlist, audio, format)
        _jobs.update { (it + job).takeLast(100) }
        queue.trySend(job.id)
        CaptureService.start(app)
        return null
    }

    fun cancel(id: String) {
        val j = job(id) ?: return
        when (j.state) {
            CaptureState.QUEUED -> set(id) { it.copy(state = CaptureState.CANCELLED, message = "Cancelled") }
            CaptureState.RUNNING -> { set(id) { it.copy(message = "Cancelling…") }; runCatching { YoutubeDL.getInstance().destroyProcessById(id) } }
            else -> Unit
        }
    }

    fun retry(id: String) {
        val j = job(id) ?: return
        if (j.state != CaptureState.ERROR && j.state != CaptureState.CANCELLED) return
        set(id) { it.copy(state = CaptureState.QUEUED, progress = 0f, message = "Waiting", outputUri = null) }
        queue.trySend(id); CaptureService.start(app)
    }

    fun clearFinished() = _jobs.update { l -> l.filter { it.active } }

    fun updateEngine() {
        scope.launch {
            if (!ensureInit()) return@launch
            _engine.update { it.copy(updating = true, error = null) }
            val msg = try {
                YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel.STABLE); null
            } catch (e: Throwable) { "Couldn't update the engine. Check the connection and try again." }
            _engine.update { it.copy(updating = false, error = msg, version = YoutubeDL.getInstance().versionName(app)) }
        }
    }

    private fun job(id: String) = _jobs.value.firstOrNull { it.id == id }
    private fun set(id: String, f: (CaptureJob) -> CaptureJob) = _jobs.update { l -> l.map { if (it.id == id) f(it) else it } }

    private suspend fun runJob(id: String) {
        val j = job(id) ?: return
        if (j.state != CaptureState.QUEUED) return
        set(id) { it.copy(state = CaptureState.RUNNING, message = "Preparing engine…", progress = 0f) }
        if (!ensureInit()) { set(id) { it.copy(state = CaptureState.ERROR, message = _engine.value.error ?: "Engine unavailable") }; return }
        val dir = File(app.cacheDir, "capture/$id")
        try {
            dir.deleteRecursively(); dir.mkdirs()
            if (StatFs(dir.path).availableBytes < CaptureRules.MIN_FREE_BYTES) error("Less than 2 GB free on the phone. Free up space, then Retry.")
            set(id) { it.copy(message = "Starting") }
            val req = YoutubeDLRequest(j.url)
            for ((k, v) in CaptureRules.options(j.audio, j.format, dir.path, j.playlist)) {
                if (v == null) req.addOption(k) else req.addOption(k, v)
            }
            var item = ""
            try {
                YoutubeDL.getInstance().execute(req, id, false) { p, _, line ->
                    Regex("""Downloading item (\d+) of (\d+)""").find(line)?.let { m -> item = "Item ${m.groupValues[1]} of ${m.groupValues[2]} · " }
                    if (p >= 0f) set(id) { it.copy(progress = (p / 100f).coerceIn(0f, 0.99f), message = "${item}Downloading ${p.toInt()}%") }
                }
            } catch (e: YoutubeDLException) {
                // A playlist with a few unavailable videos still saves the rest.
                if (!j.playlist || dir.listFiles()?.none { it.isFile && !it.name.endsWith(".part") } != false) throw e
            }
            if (job(id)?.state == CaptureState.CANCELLED || job(id)?.message == "Cancelling…") throw YoutubeDL.CanceledException()
            set(id) { it.copy(message = "Saving", progress = 0.99f) }
            val outs = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }?.sortedBy { it.name }.orEmpty()
            if (outs.isEmpty()) error("No complete file was produced.")
            var first: Uri? = null
            outs.forEachIndexed { i, f ->
                if (outs.size > 1) set(id) { it.copy(message = "Saving ${i + 1} of ${outs.size}") }
                val u = export(f, j.audio); if (first == null) first = u; f.delete()
            }
            val where = (if (j.audio) "Music" else "Download") + "/AudioVerse Capture"
            set(id) { it.copy(state = CaptureState.DONE, progress = 1f, message = if (outs.size > 1) "Saved ${outs.size} files to $where" else "Saved to $where",
                outputUri = first, outputName = outs.first().name, mime = CaptureRules.mimeFor(outs.first().extension)) }
        } catch (e: YoutubeDL.CanceledException) {
            set(id) { it.copy(state = CaptureState.CANCELLED, message = "Cancelled") }
        } catch (e: YoutubeDLException) {
            set(id) { it.copy(state = CaptureState.ERROR, message = "Source refused: " + CaptureRules.reason(e.message)) }
        } catch (e: IllegalStateException) {
            set(id) { it.copy(state = CaptureState.ERROR, message = e.message ?: "Couldn't finish this download.") }
        } catch (e: Throwable) {
            set(id) { it.copy(state = CaptureState.ERROR, message = "Couldn't finish this download.") }
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Copies the finished file into shared storage via MediaStore (no storage permission needed). */
    private fun export(f: File, audio: Boolean): Uri {
        val r = app.contentResolver
        val mime = CaptureRules.mimeFor(f.extension)
        val collection = if (audio) MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                         else MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, if (audio) "Music/AudioVerse Capture" else "Download/AudioVerse Capture")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (audio) put(MediaStore.Audio.Media.IS_MUSIC, 1)
        }
        val uri = r.insert(collection, values) ?: error("Couldn't save to shared storage.")
        try {
            r.openOutputStream(uri, "w")!!.use { o -> f.inputStream().use { it.copyTo(o, 1 shl 16) } }
            r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Throwable) {
            runCatching { r.delete(uri, null, null) }
            error("Couldn't save to shared storage.")
        }
        return uri
    }

    /** Text for the progress notification. */
    fun summary(): Pair<String, Int>? {
        val active = _jobs.value.filter { it.active }
        val run = active.firstOrNull { it.state == CaptureState.RUNNING } ?: return if (active.isEmpty()) null else "Waiting · ${active.size} queued" to -1
        return (run.message + if (active.size > 1) " · ${active.size - 1} more" else "") to (run.progress * 100).toInt()
    }

    fun shareIntentFor(j: CaptureJob): Intent? = j.outputUri?.let {
        Intent(Intent.ACTION_SEND).setType(j.mime ?: "*/*").putExtra(Intent.EXTRA_STREAM, it).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
