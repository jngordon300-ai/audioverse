package com.jaygordonai.audioverse.app.studio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.net.Uri
import com.jaygordonai.audioverse.dsp.Ducker
import com.jaygordonai.audioverse.dsp.VoiceChain
import java.io.File
import kotlin.math.abs

/**
 * The studio's live mix, on one audio thread paced by the microphone (48 kHz, 10 ms blocks):
 * MIC (voice chain) + MUSIC bed (ducked while you talk) + PADS → master limiter → the phone's
 * output (and, with "Hear myself", the mic too) and, while recording, an .m4a file.
 * All state the UI writes is @Volatile and read once per block.
 */
internal class StudioEngine(private val context: Context) {

    companion object {
        const val RATE = 48_000
        const val BLOCK = 480
        const val PAD_SECONDS = 30
    }

    class Channel { @Volatile var gain = 0.8f; @Volatile var muted = false; @Volatile var level = 0f }

    val mic = Channel()
    val music = Channel().apply { gain = 0.5f }
    val pads = Channel()
    val master = Channel().apply { gain = 0.9f }

    @Volatile var hearMyself = false
    @Volatile var duck = true
    @Volatile var preset = VoiceChain.Preset.BROADCAST
    @Volatile var gateOn = true
    @Volatile var micDevice: String = "Phone mic"; private set
    @Volatile var speaking = false; private set
    @Volatile var running = false; private set
    @Volatile var error: String? = null; private set

    private val voice = VoiceChain(RATE)
    private val ducker = Ducker(RATE)
    private var thread: Thread? = null

    // ---- pads: up to 8 clips, mono at RATE; several can play at once
    private val padClips = arrayOfNulls<FloatArray>(8)
    private class Voice(val clip: FloatArray) { var pos = 0 }
    private val voices = java.util.concurrent.CopyOnWriteArrayList<Voice>()
    fun setPad(i: Int, clip: FloatArray?) { padClips[i] = clip }
    fun hasPad(i: Int) = padClips[i] != null
    fun padSeconds(i: Int): Float = (padClips[i]?.size ?: 0) / RATE.toFloat()
    fun firePad(i: Int) { padClips[i]?.let { if (voices.size < 12) voices += Voice(it) } }
    fun stopPads() = voices.clear()

    // ---- music bed
    @Volatile private var bed: PcmStream? = null
    @Volatile var bedPlaying = false
    fun setBed(uri: Uri?, loop: Boolean) { bed?.close(); bed = uri?.let { PcmStream(context, it, RATE, loop) } }
    fun setBedLoop(loop: Boolean) { bed?.loop = loop }
    val bedEnded: Boolean get() = bed?.ended == true

    // ---- recording the mix
    @Volatile private var recorder: AacRecorder? = null
    val recording: Boolean get() = recorder != null
    val recordedSeconds: Float get() = (recorder?.framesWritten ?: 0L) / RATE.toFloat()
    fun startRecording(file: File) { if (recorder == null) recorder = AacRecorder(file, RATE) }
    /** Stops and returns the file, or null with [error] set. */
    fun stopRecording(): File? {
        val r = recorder ?: return null
        recorder = null
        return if (r.finish()) r.file else { error = r.error ?: "Recording failed"; r.file.delete(); null }
    }

    // ---- record a mic clip straight into a pad
    @Volatile private var padTake: FloatArray? = null
    @Volatile private var padTakeLen = 0
    @Volatile var padTakeSlot = -1; private set
    fun startPadTake(slot: Int) { padTake = FloatArray(RATE * PAD_SECONDS); padTakeLen = 0; padTakeSlot = slot }
    val padTakeSeconds: Float get() = padTakeLen / RATE.toFloat()
    /** Ends the take; returns the processed mic clip (trimmed), or null if under a quarter second. */
    fun stopPadTake(): FloatArray? {
        val t = padTake ?: return null
        val n = padTakeLen
        padTake = null; padTakeSlot = -1
        return if (n > RATE / 4) t.copyOf(n) else null
    }

    @SuppressLint("MissingPermission") // the view model asks for RECORD_AUDIO before start()
    fun start(): Boolean {
        if (running) return true
        error = null
        val minIn = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val rec = try {
            val source = MediaRecorder.AudioSource.VOICE_PERFORMANCE
            AudioRecord.Builder().setAudioSource(source)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(maxOf(minIn, BLOCK * 4 * 4)).build()
        } catch (e: Exception) { error = "Can't open the microphone"; return false }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); error = "Can't open the microphone"; return false }
        // Prefer a USB microphone or interface when one is plugged in.
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val usb = am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
        if (usb != null) { rec.setPreferredDevice(usb); micDevice = "USB: " + usb.productName } else micDevice = "Phone mic"

        val minOut = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val out = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setBufferSizeInBytes(maxOf(minOut, BLOCK * 2 * 4 * 4))
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setTransferMode(AudioTrack.MODE_STREAM).build()

        running = true
        voice.reset()
        thread = Thread({ loop(rec, out) }, "studio-audio").apply { priority = Thread.MAX_PRIORITY; start() }
        return true
    }

    fun stop() {
        running = false
        thread?.join(1_000); thread = null
        stopRecording()
        setBed(null, false)
        voices.clear()
    }

    /** True when sound goes to headphones (wired, USB or Bluetooth), so "Hear myself" can't feed back. */
    fun onHeadphones(): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type in setOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE)
        }
    }

    private fun loop(rec: AudioRecord, out: AudioTrack) {
        val micBuf = FloatArray(BLOCK)
        val bedBuf = FloatArray(BLOCK * 2)
        val mix = FloatArray(BLOCK * 2)
        val monitor = FloatArray(BLOCK * 2)
        var limGain = 1f
        try {
            rec.startRecording(); out.play()
            while (running) {
                var got = 0
                while (got < BLOCK && running) {
                    val n = rec.read(micBuf, got, BLOCK - got, AudioRecord.READ_BLOCKING)
                    if (n <= 0) { error = "Microphone stopped"; break }
                    got += n
                }
                if (got < BLOCK) break
                // MIC
                voice.settings = VoiceChain.settingsFor(preset, gateOn)
                voice.process(micBuf, BLOCK)
                speaking = voice.speaking
                padTake?.let { t -> val n = minOf(BLOCK, t.size - padTakeLen); if (n > 0) { System.arraycopy(micBuf, 0, t, padTakeLen, n); padTakeLen += n } }
                val mg = if (mic.muted) 0f else mic.gain
                // MUSIC
                val b = bed
                if (b != null && bedPlaying) b.read(bedBuf, BLOCK) else bedBuf.fill(0f)
                val dg = if (duck) ducker.step(speaking && !mic.muted, BLOCK) else ducker.step(false, BLOCK)
                val bg = if (music.muted) 0f else music.gain * dg
                // PADS
                val pg = if (pads.muted) 0f else pads.gain
                var micPk = 0f; var bedPk = 0f; var padPk = 0f; var outPk = 0f
                val mg2 = master.gain
                val vs = voices.toTypedArray()
                for (i in 0 until BLOCK) {
                    var p = 0f
                    for (v in vs) { if (v.pos < v.clip.size) p += v.clip[v.pos++] }
                    val m = micBuf[i] * mg
                    val l = bedBuf[i * 2] * bg; val r = bedBuf[i * 2 + 1] * bg
                    val pp = p * pg
                    micPk = maxOf(micPk, abs(micBuf[i])); bedPk = maxOf(bedPk, abs(bedBuf[i * 2]) * dg); padPk = maxOf(padPk, abs(p))
                    var ol = (m + l + pp) * mg2; var orr = (m + r + pp) * mg2
                    // master peak limiter at −1 dBFS
                    val pk = maxOf(abs(ol), abs(orr)) * limGain
                    limGain = if (pk > 0.89f) 0.89f / maxOf(abs(ol), abs(orr)) else limGain + (1f - limGain) * 0.0005f
                    ol *= limGain; orr *= limGain
                    mix[i * 2] = ol; mix[i * 2 + 1] = orr
                    outPk = maxOf(outPk, abs(ol), abs(orr))
                    // what you hear: the program, plus your own voice only when asked (headphones)
                    val ml = if (hearMyself) ol else (l + pp) * mg2 * limGain
                    val mr = if (hearMyself) orr else (r + pp) * mg2 * limGain
                    monitor[i * 2] = ml; monitor[i * 2 + 1] = mr
                }
                voices.removeAll { it.pos >= it.clip.size }
                mic.level = micPk; music.level = bedPk; pads.level = padPk; master.level = outPk
                out.write(monitor, 0, BLOCK * 2, AudioTrack.WRITE_NON_BLOCKING)
                recorder?.write(mix, BLOCK)
            }
        } catch (e: Exception) {
            error = e.message ?: "Studio stopped"
        } finally {
            running = false
            try { rec.stop() } catch (_: Exception) { }
            rec.release()
            try { out.stop() } catch (_: Exception) { }
            out.release()
        }
    }
}
