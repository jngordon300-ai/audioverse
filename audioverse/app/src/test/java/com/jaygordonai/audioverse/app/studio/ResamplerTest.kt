package com.jaygordonai.audioverse.app.studio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class ResamplerTest {
    private fun run(inRate: Int, outRate: Int, seconds: Float, block: Int): FloatArray {
        val n = (inRate * seconds).toInt()
        val src = FloatArray(n) { sin(2 * PI * 440 * it / inRate).toFloat() }
        val out = ArrayList<Float>()
        val rs = Resampler(1, outRate)
        var i = 0
        while (i < n) { val m = minOf(block, n - i); rs.push(src.copyOfRange(i, i + m), m, inRate) { out += it }; i += m }
        return out.toFloatArray()
    }

    @Test fun lengthFollowsTheRateRatio() {
        val out = run(44_100, 48_000, 1f, 1024)
        assertEquals(48_000f, out.size.toFloat(), 3f)
    }

    @Test fun blockSizeDoesNotChangeTheResult() {
        val a = run(44_100, 48_000, 0.5f, 1024)
        val b = run(44_100, 48_000, 0.5f, 333)
        assertEquals(a.size, b.size)
        for (k in a.indices) assertEquals(a[k], b[k], 1e-5f)
    }

    @Test fun keepsTheTone() {
        val out = run(44_100, 48_000, 0.5f, 512)
        // compare with an ideal 440 Hz sine at 48 kHz
        var err = 0f
        for (k in 100 until out.size - 100) err = maxOf(err, abs(out[k] - sin(2 * PI * 440 * k / 48_000).toFloat()))
        assertTrue("max error $err", err < 0.01f)
    }

    @Test fun sameRatePassesThrough() {
        val out = run(48_000, 48_000, 0.1f, 256)
        assertEquals(4800, out.size)
    }
}
