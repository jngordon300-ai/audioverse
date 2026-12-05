package com.jaygordonai.audioverse.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

class VoiceChainTest {
    private val rate = 48_000

    private fun sine(amp: Float, hz: Float, seconds: Float) = FloatArray((rate * seconds).toInt()) { amp * sin(2 * PI * hz * it / rate).toFloat() }
    private fun peak(a: FloatArray, from: Int = 0) = (from until a.size).maxOf { abs(a[it]) }
    private fun run(vc: VoiceChain, a: FloatArray): FloatArray { val b = a.copyOf(); var i = 0; while (i < b.size) { val n = minOf(480, b.size - i); val blk = b.copyOfRange(i, i + n); vc.process(blk); blk.copyInto(b, i); i += n }; return b }

    @Test fun silenceStaysSilent() {
        val out = run(VoiceChain(rate), FloatArray(rate))
        assertEquals(0f, peak(out), 0f)
    }

    @Test fun limiterHoldsTheCeilingOnHotInput() {
        val vc = VoiceChain(rate).apply { settings = VoiceChain.settingsFor(VoiceChain.Preset.RADIO, gateOn = false) }
        val out = run(vc, sine(1.5f, 440f, 1f))
        assertTrue("peak ${peak(out)}", peak(out) <= 0.892f) // −1 dBFS
        assertTrue(out.all { it.isFinite() })
    }

    @Test fun gateClosesOnQuietNoiseAndOpensForSpeech() {
        val vc = VoiceChain(rate).apply { settings = VoiceChain.settingsFor(VoiceChain.Preset.BROADCAST, gateOn = true) }
        val r = Random(3)
        val hiss = FloatArray(rate) { (r.nextFloat() * 2 - 1) * 0.001f } // about −60 dBFS
        val out = run(vc, hiss)
        assertFalse(vc.speaking)
        assertTrue("hiss let through ${peak(out, rate / 2)}", peak(out, rate / 2) < 0.002f)
        run(vc, sine(0.2f, 300f, 0.5f))
        assertTrue(vc.speaking)
    }

    @Test fun compressorEvensOutLoudAndQuiet() {
        val settings = VoiceChain.settingsFor(VoiceChain.Preset.BROADCAST, gateOn = false)
        val loud = peak(run(VoiceChain(rate).apply { this.settings = settings }, sine(0.5f, 300f, 1f)), rate / 2)
        val quiet = peak(run(VoiceChain(rate).apply { this.settings = settings }, sine(0.05f, 300f, 1f)), rate / 2)
        // 20 dB apart going in; well under 20 dB apart coming out.
        assertTrue("loud $loud quiet $quiet", loud / quiet < 5f)
    }

    @Test fun bypassOnlyLimits() {
        val vc = VoiceChain(rate).apply { settings = VoiceChain.settingsFor(VoiceChain.Preset.OFF, gateOn = true) }
        val inp = sine(0.3f, 1000f, 0.2f)
        val out = run(vc, inp)
        assertEquals(peak(inp), peak(out), 1e-4f)
    }

    @Test fun duckerDipsQuicklyAndRecoversSlowly() {
        val d = Ducker(rate)
        repeat(10) { d.step(true, 480) } // 100 ms of speech
        assertTrue("dipped to ${d.gain}", d.gain < 0.4f)
        repeat(10) { d.step(false, 480) } // 100 ms later
        assertTrue("recovering ${d.gain}", d.gain in 0.4f..0.8f)
        repeat(300) { d.step(false, 480) }
        assertEquals(1f, d.gain, 0.01f)
    }
}
