package com.jaygordonai.audioverse.app.studio

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Records the studio's stereo mix to an .m4a (AAC-LC, 192 kb/s) on its own thread, so the audio
 * thread only hands blocks over. [write] never blocks; [finish] drains and closes the file.
 */
internal class AacRecorder(val file: File, private val rate: Int) {
    private val queue = LinkedBlockingQueue<ShortArray>(400) // ~4 s of 10 ms blocks
    @Volatile private var running = true
    @Volatile var error: String? = null; private set
    @Volatile var framesWritten = 0L; private set
    @Volatile var dropped = 0; private set
    private val thread = Thread({ loop() }, "studio-rec").apply { start() }

    /** Interleaved stereo float block → queued as 16-bit. */
    fun write(stereo: FloatArray, frames: Int) {
        val s = ShortArray(frames * 2) { (stereo[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }
        if (!queue.offer(s)) dropped++
    }

    fun finish(): Boolean { running = false; thread.join(5_000); return error == null && framesWritten > 0 }

    private fun loop() {
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var track = -1
        var muxing = false
        try {
            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            }
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply { configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); start() }
            muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val info = MediaCodec.BufferInfo()
            var pending: ShortArray? = null
            var pendingOff = 0
            var eosSent = false
            var done = false
            while (!done) {
                // feed
                if (!eosSent) {
                    if (pending == null) pending = queue.poll(10, TimeUnit.MILLISECONDS)?.also { pendingOff = 0 }
                    val p = pending
                    if (p != null) {
                        val i = codec.dequeueInputBuffer(5_000)
                        if (i >= 0) {
                            val inBuf = codec.getInputBuffer(i)!!
                            inBuf.clear()
                            val n = minOf((p.size - pendingOff), inBuf.remaining() / 2) and 1.inv() // whole stereo frames
                            val sb = inBuf.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                            sb.put(p, pendingOff, n)
                            val pts = framesWritten * 1_000_000L / rate
                            codec.queueInputBuffer(i, 0, n * 2, pts, 0)
                            framesWritten += n / 2
                            pendingOff += n
                            if (pendingOff >= p.size) pending = null
                        }
                    } else if (!running && queue.isEmpty()) {
                        val i = codec.dequeueInputBuffer(5_000)
                        if (i >= 0) { codec.queueInputBuffer(i, 0, 0, framesWritten * 1_000_000L / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM); eosSent = true }
                    }
                }
                // drain
                while (true) {
                    val o = codec.dequeueOutputBuffer(info, if (eosSent) 10_000 else 0)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track = muxer.addTrack(codec.outputFormat); muxer.start(); muxing = true }
                    else if (o >= 0) {
                        val out = codec.getOutputBuffer(o)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && muxing) { out.position(info.offset); out.limit(info.offset + info.size); muxer.writeSampleData(track, out, info) }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) { done = true; break }
                    } else break
                }
            }
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        } finally {
            try { codec?.stop() } catch (_: Exception) { }
            try { codec?.release() } catch (_: Exception) { }
            try { if (muxing) muxer?.stop() } catch (_: Exception) { error = error ?: "Couldn't finish the file" }
            try { muxer?.release() } catch (_: Exception) { }
        }
    }
}
