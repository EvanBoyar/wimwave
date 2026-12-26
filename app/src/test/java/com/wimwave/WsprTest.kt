package com.wimwave

import com.wimwave.audio.SampleFeed
import com.wimwave.audio.Source
import com.wimwave.dsp.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/** The expected tones come from wsprsim, part of WSJT-X. */
class WsprTest {
    @Test fun matchesWsjtx() {
        for ((call, grid, want) in listOf(
            Triple("K1ABC", "FN42", "330022021022131022120123113022200030012320002230110233210023321022033232321212212232112203303030203222221223021110330231212223312002030122112020222132323122011022"),
            Triple("w1a", "JN58", "312022001200331020322103333000200032032122200210332211012021323020013010101010210032112201323210221002221203201130110231230021312220230302332000200330321102031022"),
            Triple("KA1XYZ", "IO91ab", "332002023220313002100321113002002232010120002230332033012001121002011010121232010010330221321210203202003223021110110031232223112022012122332000000332323120231000")))
            assertEquals(call, want, Wspr.encode(call, grid).joinToString(""))
        for (c in listOf("", "K1", "ABC", "123", "K1ABCD", "PJ4/K1ABC")) assertEquals(c, c == "K1", Wspr.callOk(c))
        for (g in listOf("FN42", "fn42ab")) assertTrue(g, Wspr.gridOk(g))
        for (g in listOf("", "FN4", "SZ42", "4242")) assertFalse(g, Wspr.gridOk(g))
    }

    @Test fun startsOneSecondIntoAnEvenMinute() {
        val even = 1_800_000_000_000L
        assertEquals(0L, even % 120_000)
        assertEquals(61_000L, Wspr.waitMs(even + 60_000)); assertEquals(4_000L, Wspr.waitMs(even - 3_000)); assertEquals(121_000L, Wspr.waitMs(even - 0))
        val rate = 12000; val feed = SampleFeed(Source.Whisper(Wspr.encode("K1ABC", "FN42")), rate) { even - 5_000 }
        var quiet = 0; while (feed.next() == 0f) quiet++
        assertEquals(6.0, quiet / rate.toDouble(), 0.001); assertEquals(110.6, feed.whisper!!.left, 0.1)
        var on = 1; while (!feed.finished) { feed.next(); on++ }
        assertEquals(162 * 8192.0 / 12000, on / rate.toDouble(), 0.001)
        feed.rewind(); assertFalse(feed.finished)
    }

    @Test fun everyBandHasItsSpot() {
        for (rate in listOf(294e3, 296e3)) for (b in Bands.all.filter { !it.broadcast }) {
            val f = b.wspr!!; assertTrue(b.name, b.fits(f, Mode.USB, data = true)); assertEquals(b.name, f, Planner.nearest(f, Mode.USB, rate).rfHz, 0.5)
        }
    }

    /** A display 20 parts in a million fast would miss by 140 Hz on 40 m. The corrected plan draws a slightly lower pitch. */
    @Test fun allowsForTheRealRefresh() {
        val p = Planner.nearest(7038.6e3, Mode.USB, 294e3); val real = 294e3 * (1 + 20e-6); val c = p.correctedFor(real)
        fun air(q: Plan) = q.n * real + q.side * q.offsetHz * real / 294e3
        assertTrue(abs(air(p) - 7038.6e3) > 100); assertEquals(7038.6e3, air(c), 0.01)
    }
}
