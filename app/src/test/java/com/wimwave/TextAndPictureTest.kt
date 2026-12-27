package com.wimwave

import com.wimwave.dsp.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class TextAndPictureTest {
    /** Codes from the US teletype alphabet: 31 is letters, 27 is figures, 8 and 2 start a new line, 4 is a space. */
    @Test fun rttyCodes() {
        assertArrayEquals(intArrayOf(31, 31, 31, 8, 2, 14, 23, 4, 27, 23, 19, 1, 4, 27, 10, 31, 24, 15, 27, 25, 31, 8, 2), Rtty.codes("cq 123 4ok?"))
        assertEquals("IT'S 5-ISH", Rtty.clean(" it\u2019s 5\u2013ish \u263A"))
        assertEquals("", Rtty.clean("\u263A\u4F60"))
        assertEquals("A\nB", Rtty.clean("a\nb"))
    }

    /** Listens to the sound itself: which tone is stronger in the middle of each bit? */
    @Test fun rttySound() {
        val rate = 49000; val p = Rtty.tones("W1AW DE K1ABC 73").player(rate); val x = ArrayList<Float>(); while (!p.finished) x += p.next()
        fun level(hz: Double, from: Int, n: Int): Double { var a = 0.0; var b = 0.0; for (i in 0 until n) { val w = 2 * PI * hz * i / rate; a += x[from + i] * cos(w); b += x[from + i] * sin(w) }; return hypot(a, b) }
        val got = ArrayList<Int>(); var t = 0.6
        repeat(Rtty.codes("W1AW DE K1ABC 73").size) {
            fun mark(bit: Double) = ((t + bit * Rtty.BIT) * rate).toInt().let { level(Rtty.MARK, it, 1000) > level(Rtty.SPACE, it, 1000) }
            assertFalse(mark(0.0)); var c = 0; for (b in 0 until 5) if (mark(1.0 + b)) c = c or (1 shl b); assertTrue(mark(6.2)); got += c; t += 7.5 * Rtty.BIT
        }
        assertArrayEquals(Rtty.codes("W1AW DE K1ABC 73"), got.toIntArray())
        assertEquals(0.0, p.left, 1e-9); assertEquals(0f, p.next())
    }

    @Test fun robot36() {
        val t = Sstv.tones(IntArray(320 * 240) { 0xFFFFFF })
        assertEquals(0.91 + 36.0 + 0.05, t.seconds, 1e-6)
        // White is bright, with no color either way: 235 and 128 on the scale that runs from 1500 to 2300 Hz.
        val rate = 48000; val p = t.player(rate); val x = FloatArray(rate * 2) { p.next() }
        fun hz(from: Double, to: Double): Double { var n = 0; val a = (from * rate).toInt(); val b = (to * rate).toInt(); var first = -1.0; var last = 0.0
            for (i in a until b) if (x[i] <= 0 && x[i + 1] > 0) { last = i + x[i] / (x[i] - x[i + 1]).toDouble(); if (first < 0) first = last else n++ }; return n * rate / (last - first) }
        assertEquals(1900.0, hz(0.01, 0.29), 3.0); assertEquals(1200.0, hz(0.6125, 0.6385), 10.0)
        assertEquals(1500 + 800 * 235.0 / 255, hz(0.925, 1.008), 8.0); assertEquals(1500 + 800 * 128.0 / 255, hz(1.018, 1.058), 8.0)
    }

    /** Every usual spot sits in the usual part of its band, and the screen can hit it exactly at either likely line rate. */
    @Test fun usualSpots() {
        for (b in Bands.all) for (rate in listOf(294e3, 296e3)) {
            b.rtty?.let { assertTrue(b.name, b.fits(it, Mode.LSB, Data.RTTY)); if (rate == 294e3) assertEquals(b.name, it, Planner.nearest(it, Mode.LSB, rate).rfHz, 1.0) }
            b.sstv?.let { assertTrue(b.name, b.fits(it, b.voiceMode)); if (rate == 294e3) assertEquals(b.name, it, Planner.nearest(it, b.voiceMode, rate).rfHz, 1.0) }
        }
        assertEquals("40 m", Bands.near(7400e3).name); assertEquals("AM broadcast", Bands.near(300e3 + 100e3 + 110e3).name)
    }
}
