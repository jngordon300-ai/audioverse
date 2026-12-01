package com.jaygordonai.audioverse.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Studio mic processing, mono float: rumble filter → noise gate → compressor → warmth / presence
 * EQ → peak limiter. Pure Kotlin (no Android), unit tested. Not thread safe: one audio thread calls
 * [process]; settings are read once per block.
 */
class VoiceChain(private val rate: Int) {

    enum class Preset(val label: String) { OFF("Off"), NATURAL("Natural"), BROADCAST("Broadcast"), RADIO("Radio voice") }

    data class Settings(
        val highPassHz: Float = 80f,
        val gateOn: Boolean = true,
        val gateThresholdDb: Float = -50f,
        val compThresholdDb: Float = -22f,
        val compRatio: Float = 4f,
        val makeupDb: Float = 6f,
        val warmthDb: Float = 2f,
        val presenceDb: Float = 3f,
        val ceilingDb: Float = -1f,
        val bypass: Boolean = false
    )

    companion object {
        fun settingsFor(p: Preset, gateOn: Boolean): Settings = when (p) {
            Preset.OFF -> Settings(bypass = true, gateOn = false)
            Preset.NATURAL -> Settings(gateOn = gateOn, compThresholdDb = -24f, compRatio = 2f, makeupDb = 3f, warmthDb = 0f, presenceDb = 1f)
            Preset.BROADCAST -> Settings(gateOn = gateOn)
            Preset.RADIO -> Settings(gateOn = gateOn, compThresholdDb = -26f, compRatio = 6f, makeupDb = 9f, warmthDb = 3f, presenceDb = 4f)
        }
        private fun dbToGain(db: Float) = 10f.pow(db / 20f)
        private fun gainToDb(g: Float) = if (g <= 1e-9f) -180f else 20f * log10(g)
    }

    @Volatile var settings = Settings()

    /** True while the gate is open (someone is speaking): used to duck the music. */
    var speaking = false; private set
    /** Gain reduction of the compressor, dB (≤ 0), for the meter. */
    var compReductionDb = 0f; private set

    private val hpf = Biquad(); private val warm = Biquad(); private val pres = Biquad()
    private var designed: Settings? = null
    private var env = 0f
    private var gateGain = 0f
    private var holdLeft = 0
    private var compGainDb = 0f
    private var limGain = 1f

    private val envAtk = coeff(0.002f); private val envRel = coeff(0.060f)
    private val gateAtk = coeff(0.004f); private val gateRel = coeff(0.120f)
    private val compAtk = coeff(0.005f); private val compRel = coeff(0.120f)
    private val limRel = coeff(0.080f)
    private val holdFrames = (0.15f * rate).toInt()

    private fun coeff(seconds: Float) = exp(-1.0 / (seconds * rate)).toFloat()

    private fun design(s: Settings) {
        hpf.highPass(s.highPassHz.toDouble(), rate)
        warm.lowShelf(150.0, s.warmthDb.toDouble(), rate)
        pres.peaking(3500.0, s.presenceDb.toDouble(), 0.8, rate)
        designed = s
    }

    fun reset() { hpf.reset(); warm.reset(); pres.reset(); env = 0f; gateGain = 0f; holdLeft = 0; compGainDb = 0f; limGain = 1f; speaking = false }

    fun process(buf: FloatArray, n: Int = buf.size) {
        val s = settings
        if (designed != s) design(s)
        val ceiling = dbToGain(s.ceilingDb)
        val makeup = dbToGain(s.makeupDb)
        val gateThr = dbToGain(s.gateThresholdDb)
        var open = false
        var maxRed = 0f
        for (i in 0 until n) {
            var x = buf[i]
            if (!x.isFinite()) x = 0f
            if (!s.bypass) {
                x = hpf.process(x)
                // envelope (peak follower)
                val a = abs(x)
                env = if (a > env) envAtk * env + (1 - envAtk) * a else envRel * env + (1 - envRel) * a
                // gate with hold, closing to −30 dB
                if (s.gateOn) {
                    val target = if (env > gateThr) { holdLeft = holdFrames; 1f } else if (holdLeft > 0) { holdLeft--; 1f } else 0.0316f
                    gateGain = if (target > gateGain) gateAtk * gateGain + (1 - gateAtk) * target else gateRel * gateGain + (1 - gateRel) * target
                    x *= gateGain
                    if (target == 1f) open = true
                } else if (env > gateThr) open = true
                // compressor (feed-forward, dB domain)
                val levelDb = gainToDb(max(env, 1e-6f))
                val over = levelDb - s.compThresholdDb
                val wantDb = if (over > 0) -over * (1f - 1f / s.compRatio) else 0f
                compGainDb = if (wantDb < compGainDb) compAtk * compGainDb + (1 - compAtk) * wantDb else compRel * compGainDb + (1 - compRel) * wantDb
                if (compGainDb < maxRed) maxRed = compGainDb
                x *= dbToGain(compGainDb) * makeup
                x = warm.process(x)
                x = pres.process(x)
            }
            // peak limiter: instant attack, smooth release
            val pk = abs(x) * limGain
            if (pk > ceiling) limGain = ceiling / abs(x)
            else limGain = limRel * limGain + (1 - limRel) * 1f
            x *= limGain
            if (abs(x) > ceiling) x = if (x > 0) ceiling else -ceiling
            buf[i] = x
        }
        speaking = open
        compReductionDb = maxRed
    }

    /** RBJ cookbook biquad, transposed direct form II. */
    private class Biquad {
        private var b0 = 1.0; private var b1 = 0.0; private var b2 = 0.0; private var a1 = 0.0; private var a2 = 0.0
        private var z1 = 0.0; private var z2 = 0.0
        private fun set(nb0: Double, nb1: Double, nb2: Double, a0: Double, na1: Double, na2: Double) {
            b0 = nb0 / a0; b1 = nb1 / a0; b2 = nb2 / a0; a1 = na1 / a0; a2 = na2 / a0
        }
        fun highPass(f: Double, rate: Int, q: Double = 0.707) {
            val w = 2 * PI * f / rate; val c = cos(w); val al = sin(w) / (2 * q)
            set((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + al, -2 * c, 1 - al)
        }
        fun lowShelf(f: Double, db: Double, rate: Int) {
            val A = 10.0.pow(db / 40); val w = 2 * PI * f / rate; val c = cos(w); val s = sin(w)
            val al = s / 2 * sqrt(2.0); val sa = 2 * sqrt(A) * al
            set(A * ((A + 1) - (A - 1) * c + sa), 2 * A * ((A - 1) - (A + 1) * c), A * ((A + 1) - (A - 1) * c - sa),
                (A + 1) + (A - 1) * c + sa, -2 * ((A - 1) + (A + 1) * c), (A + 1) + (A - 1) * c - sa)
        }
        fun peaking(f: Double, db: Double, q: Double, rate: Int) {
            val A = 10.0.pow(db / 40); val w = 2 * PI * f / rate; val c = cos(w); val al = sin(w) / (2 * q)
            set(1 + al * A, -2 * c, 1 - al * A, 1 + al / A, -2 * c, 1 - al / A)
        }
        fun process(x: Float): Float { val y = b0 * x + z1; z1 = b1 * x - a1 * y + z2; z2 = b2 * x - a2 * y; return y.toFloat() }
        fun reset() { z1 = 0.0; z2 = 0.0 }
    }
}

/** Lowers the music while someone speaks (−12 dB by default), with a quick dip and slow return. */
class Ducker(rate: Int, private val depthDb: Float = -12f) {
    private val down = exp(-1.0 / (0.05 * rate)).toFloat()
    private val up = exp(-1.0 / (0.6 * rate)).toFloat()
    var gain = 1f; private set
    /** Advances [frames] samples and returns the gain to apply to this block's music. */
    fun step(speaking: Boolean, frames: Int): Float {
        val target = if (speaking) 10f.pow(depthDb / 20f) else 1f
        val k = if (target < gain) down.pow(frames) else up.pow(frames)
        gain = target + (gain - target) * k
        return gain
    }
}
