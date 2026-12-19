package com.jaygordonai.audioverse.app.studio

import android.app.Application
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jaygordonai.audioverse.app.PlayerHolder
import com.jaygordonai.audioverse.app.dj.SamplerSynth
import com.jaygordonai.audioverse.app.player.Track
import com.jaygordonai.audioverse.dsp.VoiceChain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class StudioChannelUi(val gain: Float = 0.8f, val muted: Boolean = false, val level: Float = 0f)
data class PadUi(val name: String, val seconds: Float = 0f, val custom: Boolean = false)
data class RecordingUi(val name: String, val uri: Uri, val seconds: Long)

data class StudioUi(
    val on: Boolean = false,
    val micDevice: String = "",
    val mic: StudioChannelUi = StudioChannelUi(),
    val music: StudioChannelUi = StudioChannelUi(gain = 0.5f),
    val pads: StudioChannelUi = StudioChannelUi(),
    val master: StudioChannelUi = StudioChannelUi(gain = 0.9f),
    val hearMyself: Boolean = false,
    val headphones: Boolean = false,
    val duck: Boolean = true,
    val preset: VoiceChain.Preset = VoiceChain.Preset.BROADCAST,
    val gateOn: Boolean = true,
    val speaking: Boolean = false,
    val recording: Boolean = false,
    val recSeconds: Float = 0f,
    val bed: Track? = null,
    val bedPlaying: Boolean = false,
    val bedLoop: Boolean = true,
    val padList: List<PadUi> = SamplerSynth.pads.map { PadUi(it) },
    val padTakeSlot: Int = -1,
    val padTakeSeconds: Float = 0f,
    val recordings: List<RecordingUi> = emptyList(),
    val message: String? = null
)

/**
 * AudioVerse Studio: a one-person podcast / content desk on the phone. Mic with voice processing,
 * a music bed that ducks under your voice, 8 sound pads (built-in or your own clips up to 30 s),
 * and recording of the whole mix to an .m4a in Recordings/AudioVerse Studio.
 * The mic is opened only while the Studio is on, after the listener allows it.
 */
class StudioViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx: Application get() = getApplication()
    private val engine = StudioEngine(app)
    private val _ui = MutableStateFlow(StudioUi())
    val ui: StateFlow<StudioUi> = _ui.asStateFlow()
    private val prefs = app.getSharedPreferences("audioverse_studio", android.content.Context.MODE_PRIVATE)
    private val padDir = File(app.filesDir, "studio_pads").apply { mkdirs() }
    private var recFile: File? = null

    init {
        viewModelScope.launch(Dispatchers.Default) { loadPads() }
        viewModelScope.launch(Dispatchers.IO) { refreshRecordings() }
        viewModelScope.launch {
            while (isActive) {
                if (engine.running || _ui.value.on) tick()
                delay(50)
            }
        }
    }

    private fun tick() {
        val e = engine
        if (!e.running && _ui.value.on) say(e.error ?: "The Studio stopped")
        _ui.update {
            it.copy(
                on = e.running,
                micDevice = e.micDevice,
                mic = it.mic.copy(level = e.mic.level), music = it.music.copy(level = e.music.level),
                pads = it.pads.copy(level = e.pads.level), master = it.master.copy(level = e.master.level),
                speaking = e.speaking, recording = e.recording, recSeconds = e.recordedSeconds,
                padTakeSlot = e.padTakeSlot, padTakeSeconds = e.padTakeSeconds,
                bedPlaying = e.bedPlaying && !e.bedEnded
            )
        }
        if (e.padTakeSlot >= 0 && e.padTakeSeconds >= StudioEngine.PAD_SECONDS - 0.05f) finishPadTake()
    }

    fun clearMessage() = _ui.update { it.copy(message = null) }
    private fun say(m: String) = _ui.update { it.copy(message = m) }

    // ---------------- on / off ----------------

    /** Call after RECORD_AUDIO is granted. */
    fun turnOn() {
        try { PlayerHolder.get(ctx).backend.player.pause() } catch (_: Exception) { }
        if (engine.start()) {
            applyAll()
            _ui.update { it.copy(on = true, micDevice = engine.micDevice, headphones = engine.onHeadphones()) }
        } else say(engine.error ?: "Can't start the Studio")
    }

    fun turnOff() {
        if (engine.recording) stopRecording()
        engine.stopPadTake()
        engine.stop()
        _ui.update { it.copy(on = false, bedPlaying = false, recording = false) }
    }

    /** Leaving the tab: keep going only while recording. */
    fun onLeave() { if (!engine.recording) turnOff() }

    fun refreshHeadphones() = _ui.update { it.copy(headphones = engine.onHeadphones()) }

    private fun applyAll() {
        val s = _ui.value
        listOf(engine.mic to s.mic, engine.music to s.music, engine.pads to s.pads, engine.master to s.master).forEach { (c, u) -> c.gain = u.gain; c.muted = u.muted }
        engine.hearMyself = s.hearMyself && engine.onHeadphones()
        engine.duck = s.duck; engine.preset = s.preset; engine.gateOn = s.gateOn
    }

    // ---------------- mixer ----------------

    enum class Ch { MIC, MUSIC, PADS, MASTER }
    private fun ch(c: Ch) = when (c) { Ch.MIC -> engine.mic; Ch.MUSIC -> engine.music; Ch.PADS -> engine.pads; Ch.MASTER -> engine.master }
    private fun editCh(c: Ch, f: (StudioChannelUi) -> StudioChannelUi) = _ui.update {
        when (c) { Ch.MIC -> it.copy(mic = f(it.mic)); Ch.MUSIC -> it.copy(music = f(it.music)); Ch.PADS -> it.copy(pads = f(it.pads)); Ch.MASTER -> it.copy(master = f(it.master)) }
    }
    fun setGain(c: Ch, g: Float) { val v = g.coerceIn(0f, 1f); ch(c).gain = v; editCh(c) { it.copy(gain = v) } }
    fun toggleMute(c: Ch) { val m = !ch(c).muted; ch(c).muted = m; editCh(c) { it.copy(muted = m) } }

    /** Your own voice in your ears: headphones only, or the speaker would feed back into the mic. */
    fun toggleHearMyself() {
        val hp = engine.onHeadphones()
        val want = !_ui.value.hearMyself
        if (want && !hp) { say("Plug in headphones first: on the speaker your voice would feed back"); return }
        engine.hearMyself = want
        _ui.update { it.copy(hearMyself = want, headphones = hp) }
    }
    fun toggleDuck() { val d = !_ui.value.duck; engine.duck = d; _ui.update { it.copy(duck = d) } }
    fun setPreset(p: VoiceChain.Preset) { engine.preset = p; _ui.update { it.copy(preset = p) } }
    fun toggleGate() { val g = !_ui.value.gateOn; engine.gateOn = g; _ui.update { it.copy(gateOn = g) } }

    // ---------------- music bed ----------------

    fun pickBed(t: Track) {
        if (t.live || (t.uri.scheme != "content" && t.uri.scheme != "file")) { say("The music bed takes songs saved on the phone, USB or SD"); return }
        engine.setBed(t.uri, _ui.value.bedLoop)
        engine.bedPlaying = true
        _ui.update { it.copy(bed = t, bedPlaying = true) }
    }
    fun toggleBed() {
        val t = _ui.value.bed ?: return
        if (engine.bedEnded) { engine.setBed(t.uri, _ui.value.bedLoop) }
        engine.bedPlaying = !engine.bedPlaying || engine.bedEnded
        _ui.update { it.copy(bedPlaying = engine.bedPlaying) }
    }
    fun toggleBedLoop() { val l = !_ui.value.bedLoop; engine.setBedLoop(l); _ui.update { it.copy(bedLoop = l) } }
    fun clearBed() { engine.setBed(null, false); engine.bedPlaying = false; _ui.update { it.copy(bed = null, bedPlaying = false) } }

    // ---------------- pads ----------------

    private fun padFile(i: Int) = File(padDir, "pad$i.pcm")

    private fun loadPads() {
        val list = ArrayList<PadUi>()
        for (i in 0 until 8) {
            val custom = padFile(i).takeIf { it.exists() }?.let { readPcm(it) }
            val clip = custom ?: builtIn(i)
            engine.setPad(i, clip)
            val name = if (custom != null) prefs.getString("pad_name_$i", null) ?: "Clip ${i + 1}" else SamplerSynth.pads[i]
            list += PadUi(name, clip.size / StudioEngine.RATE.toFloat(), custom != null)
        }
        _ui.update { it.copy(padList = list) }
    }

    private fun builtIn(i: Int): FloatArray {
        val pcm = SamplerSynth.render(SamplerSynth.pads[i])
        val f = FloatArray(pcm.size) { pcm[it] / 32768f }
        val out = ArrayList<Float>(f.size * 12 / 11)
        Resampler(1, StudioEngine.RATE).push(f, f.size, SamplerSynth.RATE) { out += it }
        return out.toFloatArray()
    }

    fun firePad(i: Int) { if (_ui.value.on) engine.firePad(i) else say("Turn the Studio on first") }
    fun stopPads() = engine.stopPads()

    /** A clip from a file (up to 30 s; longer files keep their first 30 s). */
    fun assignPad(i: Int, uri: Uri, displayName: String?) {
        viewModelScope.launch(Dispatchers.Default) {
            val clip = AudioDecode.decodeMono(ctx, uri, StudioEngine.RATE, StudioEngine.PAD_SECONDS)
            if (clip == null) { say("Couldn't read that file"); return@launch }
            savePad(i, clip, displayName?.substringBeforeLast('.')?.take(16) ?: "Clip ${i + 1}")
            if (clip.size >= StudioEngine.RATE * StudioEngine.PAD_SECONDS) say("Kept the first ${StudioEngine.PAD_SECONDS} seconds")
        }
    }

    /** Record from the mic (with your voice settings) straight into a pad, up to 30 s. */
    fun startPadTake(i: Int) { if (!_ui.value.on) { say("Turn the Studio on first"); return }; engine.startPadTake(i) }
    fun finishPadTake() {
        val slot = engine.padTakeSlot
        val clip = engine.stopPadTake()
        if (slot < 0) return
        if (clip == null) { say("Too short: hold for at least a moment"); return }
        viewModelScope.launch(Dispatchers.IO) { savePad(slot, clip, "Take ${slot + 1}") }
    }

    fun renamePad(i: Int, name: String) {
        if (!_ui.value.padList[i].custom) return
        prefs.edit().putString("pad_name_$i", name.take(16)).apply()
        _ui.update { s -> s.copy(padList = s.padList.toMutableList().also { it[i] = it[i].copy(name = name.take(16)) }) }
    }

    fun resetPad(i: Int) {
        padFile(i).delete(); prefs.edit().remove("pad_name_$i").apply()
        val clip = builtIn(i); engine.setPad(i, clip)
        _ui.update { s -> s.copy(padList = s.padList.toMutableList().also { it[i] = PadUi(SamplerSynth.pads[i], clip.size / StudioEngine.RATE.toFloat()) }) }
    }

    private fun savePad(i: Int, clip: FloatArray, name: String) {
        // trim leading/trailing near-silence, then a short fade so the pad doesn't click
        var a = 0; var b = clip.size
        while (a < b && kotlin.math.abs(clip[a]) < 0.003f) a++
        while (b > a && kotlin.math.abs(clip[b - 1]) < 0.003f) b--
        val c = clip.copyOfRange(a, b)
        val fade = minOf(240, c.size / 4)
        for (k in 0 until fade) { val g = k / fade.toFloat(); c[k] *= g; c[c.size - 1 - k] *= g }
        writePcm(padFile(i), c)
        prefs.edit().putString("pad_name_$i", name).apply()
        engine.setPad(i, c)
        _ui.update { s -> s.copy(padList = s.padList.toMutableList().also { it[i] = PadUi(name, c.size / StudioEngine.RATE.toFloat(), true) }) }
    }

    private fun writePcm(f: File, clip: FloatArray) {
        val bb = ByteBuffer.allocate(clip.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        clip.forEach { bb.putShort((it.coerceIn(-1f, 1f) * 32767f).toInt().toShort()) }
        f.writeBytes(bb.array())
    }

    private fun readPcm(f: File): FloatArray? = try {
        val bytes = RandomAccessFile(f, "r").use { r -> ByteArray(r.length().toInt()).also { r.readFully(it) } }
        val sb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        FloatArray(sb.remaining()) { sb.get() / 32768f }
    } catch (_: Exception) { null }

    // ---------------- recording ----------------

    fun toggleRecording() { if (engine.recording) stopRecording() else startRecording() }

    private fun startRecording() {
        if (!engine.running) { say("Turn the Studio on first"); return }
        val f = File(ctx.cacheDir, "studio_take.m4a").also { it.delete() }
        recFile = f
        engine.startRecording(f)
    }

    private fun stopRecording() {
        val seconds = engine.recordedSeconds
        viewModelScope.launch(Dispatchers.IO) {
            val f = engine.stopRecording()
            if (f == null) { say(engine.error ?: "Recording failed"); return@launch }
            val name = "AudioVerse Studio " + SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date()) + ".m4a"
            val uri = saveToRecordings(f, name)
            f.delete()
            if (uri == null) say("Couldn't save the recording") else say("Saved: $name (${seconds.toInt() / 60}:${"%02d".format(seconds.toInt() % 60)})")
            refreshRecordings()
        }
    }

    private val relPath: String get() =
        (if (Build.VERSION.SDK_INT >= 31) Environment.DIRECTORY_RECORDINGS else Environment.DIRECTORY_MUSIC) + "/AudioVerse Studio"

    /** Copies the take into Recordings/AudioVerse Studio (Music/… before Android 12) via MediaStore. */
    private fun saveToRecordings(f: File, name: String): Uri? {
        val cr = ctx.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, name)
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            put(MediaStore.Audio.Media.RELATIVE_PATH, relPath)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = cr.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return null
        return try {
            cr.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } } ?: throw java.io.IOException()
            cr.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            uri
        } catch (e: Exception) { cr.delete(uri, null, null); null }
    }

    private suspend fun refreshRecordings() = withContext(Dispatchers.IO) {
        val list = ArrayList<RecordingUi>()
        try {
            val col = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            ctx.contentResolver.query(
                col, arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.DURATION),
                "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?", arrayOf("%AudioVerse Studio%"), "${MediaStore.Audio.Media.DATE_ADDED} DESC"
            )?.use { c ->
                while (c.moveToNext() && list.size < 30) {
                    list += RecordingUi(c.getString(1), android.content.ContentUris.withAppendedId(col, c.getLong(0)), c.getLong(2) / 1000)
                }
            }
        } catch (_: Exception) { }
        _ui.update { it.copy(recordings = list) }
    }

    override fun onCleared() { engine.stop() }
}
