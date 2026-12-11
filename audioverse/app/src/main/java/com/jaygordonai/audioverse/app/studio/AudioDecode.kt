package com.jaygordonai.audioverse.app.studio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

/**
 * Decodes a local audio file (content:// or file://) on the phone. Nothing leaves the device.
 * [onPcm] gets interleaved float samples, [channels] per frame, at the file's [rate]; return false
 * to stop early.
 */
internal object AudioDecode {

    fun decode(context: Context, uri: Uri, keepGoing: () -> Boolean, onPcm: (pcm: FloatArray, frames: Int, rate: Int, channels: Int) -> Boolean): Boolean {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(context, uri, null)
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return false
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floatPcm = false
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!).apply { configure(fmt, null, null, 0); start() }
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var scratch = FloatArray(0)
            while (keepGoing()) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                        else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 5_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = codec.outputFormat
                    rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    floatPcm = of.containsKey(MediaFormat.KEY_PCM_ENCODING) && of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (o >= 0) {
                    val buf = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                    buf.position(info.offset); buf.limit(info.offset + info.size)
                    val bps = if (floatPcm) 4 else 2
                    val samples = info.size / bps
                    if (scratch.size < samples) scratch = FloatArray(samples)
                    for (k in 0 until samples) scratch[k] = if (floatPcm) buf.float else buf.short / 32768f
                    codec.releaseOutputBuffer(o, false)
                    val frames = samples / channels.coerceAtLeast(1)
                    if (frames > 0 && !onPcm(scratch, frames, rate, channels)) return true
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                }
            }
            return true
        } catch (e: Exception) {
            return false
        } finally {
            try { codec?.stop() } catch (_: Exception) { }
            try { codec?.release() } catch (_: Exception) { }
            ex.release()
        }
    }

    /** Whole clip as mono float at [outRate] (linear resample), up to [maxSeconds]. Null if it can't be read. */
    fun decodeMono(context: Context, uri: Uri, outRate: Int, maxSeconds: Int): FloatArray? {
        val max = outRate * maxSeconds
        var out = FloatArray(outRate * 4)
        var len = 0
        val rs = Resampler(1, outRate)
        val ok = decode(context, uri, { len < max }) { pcm, frames, rate, ch ->
            val mono = FloatArray(frames) { f -> var s = 0f; for (c in 0 until ch) s += pcm[f * ch + c]; s / ch }
            rs.push(mono, frames, rate) { v ->
                if (len < max) { if (len == out.size) out = out.copyOf(minOf(max, out.size * 2)); out[len++] = v }
            }
            len < max
        }
        return if (ok && len > outRate / 20) out.copyOf(len) else null
    }
}

/** Linear-interpolating resampler for [channels]-interleaved float audio. Keeps its phase across calls. */
internal class Resampler(private val channels: Int, private val outRate: Int) {
    private var pos = 0.0
    private val last = FloatArray(channels)
    private var primed = false

    /** Feeds [frames] frames recorded at [inRate]; [emit] gets output samples, interleaved. */
    fun push(pcm: FloatArray, frames: Int, inRate: Int, emit: (Float) -> Unit) {
        if (inRate == outRate) { for (i in 0 until frames * channels) emit(pcm[i]); return }
        val step = inRate.toDouble() / outRate
        if (!primed) { for (c in 0 until channels) last[c] = pcm[c]; primed = true }
        // pos counts input frames relative to `last` (index -1) … frames-1
        while (pos < frames - 1) {
            val i = kotlin.math.floor(pos).toInt(); val f = (pos - i).toFloat()
            for (c in 0 until channels) {
                val a = if (i < 0) last[c] else pcm[i * channels + c]
                val b = pcm[(i + 1) * channels + c]
                emit(a + (b - a) * f)
            }
            pos += step
        }
        for (c in 0 until channels) last[c] = pcm[(frames - 1) * channels + c]
        pos -= frames
    }
}

/**
 * The music bed: decodes a track on its own thread into a 2-second stereo ring at [rate], so the
 * studio's audio thread only copies. Loops if asked. [read] returns silence on underrun.
 */
internal class PcmStream(private val context: Context, private val uri: Uri, private val rate: Int, @Volatile var loop: Boolean) {
    private val ring = FloatArray(rate * 2 * 2)
    private var w = 0; private var r = 0; private var count = 0
    private val lock = Object()
    @Volatile private var running = true
    @Volatile var ended = false; private set
    @Volatile var failed = false; private set

    private val thread = Thread({
        do {
            val rs = Resampler(2, rate)
            val ok = AudioDecode.decode(context, uri, { running }) { pcm, frames, inRate, ch ->
                val st = FloatArray(frames * 2)
                for (f in 0 until frames) {
                    val l = pcm[f * ch]; val rr = if (ch > 1) pcm[f * ch + 1] else l
                    st[f * 2] = l; st[f * 2 + 1] = rr
                }
                rs.push(st, frames, inRate) { put(it) }
                running
            }
            if (!ok) failed = true
        } while (running && loop && !failed)
        ended = true
    }, "studio-bed").apply { isDaemon = true; start() }

    private fun put(v: Float) {
        synchronized(lock) {
            while (count == ring.size && running) lock.wait(20)
            if (!running) return
            ring[w] = v; w = (w + 1) % ring.size; count++
        }
    }

    /** Fills [out] with [frames] stereo frames (interleaved). */
    fun read(out: FloatArray, frames: Int) {
        synchronized(lock) {
            val n = minOf(frames * 2, count)
            for (i in 0 until n) { out[i] = ring[r]; r = (r + 1) % ring.size }
            count -= n
            for (i in n until frames * 2) out[i] = 0f
            lock.notifyAll()
        }
    }

    fun close() { running = false; synchronized(lock) { lock.notifyAll() }; thread.interrupt() }
}
