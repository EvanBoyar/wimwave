package com.wimwave

import com.wimwave.dsp.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.math.*

/** The phone draws, an AM radio detects, a small speaker and an echoing room colour it, and the mic records. */
class LineMeterTest {
    private val height = 2424

    private fun record(lines: Double, noise: Double, seconds: Double, hz: Double = 120.0, micPpm: Double = 60.0, station: Double = 0.0, drops: Double = 0.0, seed: Long = 1): FloatArray {
        val rnd = Random(seed); val fs = 48000 * (1 + micPpm * 1e-6)
        val p = LinePattern(height, 120.0); val rows = ByteArray(height); val rate = lines * hz
        val frames = (seconds * hz).toInt() + 2; val env = FloatArray((seconds * 48000).toInt()); val count = IntArray(env.size)
        for (k in 0 until frames) {
            // A missed frame leaves the old picture up, and the app skips ahead to stay in step.
            p.render(if (k > 0 && rnd.nextDouble() < drops) ByteArray(height) else rows) { 0f }
            for (y in 0 until height - 1) {        // carrier strength is the swing from line to line
                val t = ((k / hz + y / rate) * fs).toInt(); if (t >= env.size) break
                env[t] += abs((rows[y].toInt() and 255) - (rows[y + 1].toInt() and 255)) / 255f; count[t]++
            }
        }
        for (i in env.indices) if (count[i] > 0) env[i] /= count[i]
        val lp = Design.lowpass(121, 2800.0, 48000.0)
        val y = FloatArray(env.size)
        for (i in 121 until env.size) { var s = 0.0; for (k in lp.indices) s += env[i - k] * lp[k]; y[i] = s.toFloat() }
        // echoes, then a resonant little speaker
        val z = FloatArray(env.size) { i -> y[i] + 0.5f * (if (i > 137) y[i - 137] else 0f) - 0.35f * (if (i > 611) y[i - 611] else 0f) }
        var a = 0.0; var b = 0.0
        val out = FloatArray(env.size) { i -> val v = z[i] + 1.6 * cos(2 * PI * 900 / 48000) * a - 0.64 * b; b = a; a = v; v.toFloat() }
        val rms = sqrt(out.drop(500).let { o -> val m = o.average(); o.sumOf { (it - m) * (it - m) } / o.size })
        val talk = Nco(1130.0, 48000)
        return FloatArray(env.size) { i -> talk.next()
            (out[i] + rms * (noise * rnd.nextGaussian() + 1.5 * sin(2 * PI * 120 * i / fs) + station * talk.s * sin(2 * PI * 3.1 * i / 48000))).toFloat() * 0.01f }
    }

    @Test fun findsTheLineCount() {
        for ((i, lines) in listOf(2450.0, 2455.0, 2478.0, 2561.0, 2738.0, 2900.0).withIndex()) for (noise in listOf(0.3, 1.5, 4.0)) {
            val hz = 119.9 + i * 0.05
            val r = LineMeter.analyse(record(lines, noise, 8.0, hz = hz, micPpm = 90.0 - 40 * i, seed = i * 7L + 1), 48000, height, hz)
            println("METER real %.0f noise %.1f: %s, clarity %.2f".format(lines, noise, r.lines?.let { "%.2f".format(it) }, r.clarity))
            if (noise < 2) assertNotNull(r.lines)      // far noisier than a radio on the phone: silence is fine, a wrong answer isn't
            r.lines?.let { assertEquals(lines, it, if (noise < 2) 3.0 else 6.5) }
        }
    }

    @Test fun copesWithAStationAndDroppedFrames() {
        for ((st, dr) in listOf(1.0 to 0.0, 0.0 to 0.02, 1.0 to 0.01, 3.0 to 0.01)) {
            val r = LineMeter.analyse(record(2738.0, 1.0, 8.0, station = st, drops = dr), 48000, height, 120.0)
            println("METER station $st, drops $dr: $r"); r.lines?.let { assertEquals(2738.0, it, 2.0) }; if (st < 2) assertNotNull(r.lines)
        }
    }

    @Test fun admitsWhenItHearsNothing() {
        val rnd = Random(3)
        for (k in 0 until 5) assertNull(LineMeter.analyse(FloatArray(48000 * 8) { (rnd.nextGaussian() * 0.01).toFloat() }, 48000, height, 120.0).lines)
        val r = LineMeter.analyse(record(2450.0, 60.0, 8.0), 48000, height, 120.0); println("METER buried: $r")
        assertTrue(r.lines == null || abs(r.lines!! - 2450) < 3)
    }
}
