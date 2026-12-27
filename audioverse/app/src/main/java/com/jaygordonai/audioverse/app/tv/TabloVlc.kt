package com.jaygordonai.audioverse.app.tv

import android.content.Context
import android.net.Uri
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

/**
 * libVLC player for antenna channels from Tablo2Plex. Antenna TV is 1080i MPEG-2 video with Dolby AC-3 sound,
 * which many phones can't decode with Android's own decoders; libVLC decodes both in software when needed
 * (hardware first) and deinterlaces. Only Tablo2Plex links on private addresses are ever opened here.
 */
class TabloVlc(context: Context) {
    private val app = context.applicationContext
    private var lib: LibVLC? = null
    private var mp: MediaPlayer? = null
    private var layout: VLCVideoLayout? = null

    private fun player(): MediaPlayer {
        mp?.let { return it }
        val l = lib ?: LibVLC(app, arrayListOf("--network-caching=2000", "--no-stats", "--deinterlace=1", "--deinterlace-mode=yadif", "--audio-time-stretch")).also { lib = it }
        return MediaPlayer(l).also { p -> mp = p; layout?.let { p.attachViews(it, null, false, false) } }
    }

    fun attach(v: VLCVideoLayout) {
        if (layout === v) return
        mp?.let { if (layout != null) it.detachViews() }
        layout = v
        mp?.attachViews(v, null, false, false)
    }

    fun detach(v: VLCVideoLayout) {
        if (layout !== v) return
        mp?.detachViews(); layout = null
    }

    /** [onState]: "buffering" (with percent), "playing", "error", "ended". */
    fun play(url: String, onState: (String, Float) -> Unit) {
        val p = player()
        p.stop()
        p.setEventListener { e ->
            when (e.type) {
                MediaPlayer.Event.Buffering -> onState("buffering", e.buffering)
                MediaPlayer.Event.Playing -> onState("playing", 100f)
                MediaPlayer.Event.Vout -> if (e.voutCount > 0) onState("playing", 100f)
                MediaPlayer.Event.EncounteredError -> onState("error", 0f)
                MediaPlayer.Event.EndReached -> onState("ended", 0f)
            }
        }
        val m = Media(lib!!, Uri.parse(url))
        m.setHWDecoderEnabled(true, false)   // hardware when the phone has it, otherwise libVLC's own decoders
        m.addOption(":network-caching=2000")
        p.media = m
        m.release()
        p.play()
    }

    val isActive get() = mp?.media != null

    fun pause() { mp?.pause() }
    fun resume() { mp?.play() }
    val isPlaying get() = mp?.isPlaying == true

    /** Stops the stream (closing it releases the Tablo tuner on the Mac). */
    fun stop() { mp?.let { it.setEventListener(null); it.stop(); it.media = null } }

    fun release() {
        stop()
        mp?.let { if (layout != null) it.detachViews(); it.release() }
        mp = null; layout = null
        lib?.release(); lib = null
    }
}
