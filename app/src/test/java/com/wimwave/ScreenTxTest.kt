package com.wimwave

import com.wimwave.dsp.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.*

/** Checks the display transmitter against a simulated panel: one level held per line, dark blanking, 120 Hz. */
class ScreenTxTest {
    private val lines = 2450; private val height = 2424; private val hz = 120.0
    private val rate = (lines * hz).toInt()

    /** Complex baseband at [tune], at the line rate, then filtered to +/-[bw] and decimated by 6. */
    private fun air(v: FloatArray, tune: Double, bw: Double, trueRate: Double = rate.toDouble()): Pair<DoubleArray, DoubleArray> {
        val re = DoubleArray(v.size); val im = DoubleArray(v.size)
        var prev = 0f
        for (i in v.indices) {     // a held level only radiates when it changes, so mix each step
            val p = -2 * PI * ((tune * i / trueRate) % 1.0); val d = v[i] - prev; prev = v[i]
            re[i] = d * cos(p); im[i] = d * sin(p)
        }
        val h = Design.lowpass(801, bw, trueRate)
        fun f(x: DoubleArray) = DoubleArray((x.size - h.size) / 6) { k -> var s = 0.0; for (j in h.indices) s += x[k * 6 + j] * h[j]; s }
        return f(re) to f(im)
    }

    private fun send(mode: Mode?, rf: Double, seconds: Double, input: (Int, Int) -> Float): FloatArray {
        val m = mode?.let { Modulator(if (rf == 0.0) Planner.onBeacon(it, rate.toDouble()) else Planner.nearest(rf, it, rate.toDouble()).also { p -> assertEquals(rf, p.rfHz, 0.5) }) }
        val fr = ScreenFrames(lines, height, m, hz)
        val n = (seconds * hz).toInt(); val out = FloatArray(n * lines); val b = ByteArray(height); var i = 0
        for (k in 0 until n) { fr.render(b) { input(i++, fr.baseRate) }; for (y in 0 until height) out[k * lines + y] = (b[y].toInt() and 255) / 255f }
        if (mode != null || rf == 0.0) dump(b, "pattern_${mode ?: "beacon"}_${(rf / 1e3).toInt()}")
        return out
    }

    private fun dump(b: ByteArray, name: String) {
        File("build/shots").mkdirs()
        File("build/shots/$name.pgm").outputStream().use { o -> o.write("P5\n1 $height\n255\n".toByteArray()); o.write(b) }
    }

    private fun power(re: DoubleArray, im: DoubleArray, f: Double, r: Double = rate / 6.0): Double {
        var a = 0.0; var b = 0.0; var w0 = 0.0
        for (i in re.indices) { val w = 0.5 - 0.5 * cos(2 * PI * i / re.size); val p = -2 * PI * f * i / r; w0 += w
            a += w * (re[i] * cos(p) - im[i] * sin(p)); b += w * (re[i] * sin(p) + im[i] * cos(p)) }
        return 10 * log10((a * a + b * b) / w0 / w0 + 1e-30)
    }

    private fun audio(i: Int, r: Int, vararg f: Double) = (f.sumOf { sin(2 * PI * it * i / r) } / f.size * 0.3).toFloat()

    @Test fun ssb() {
        for ((rf, mode) in listOf(136.0e3 to Mode.USB, 475e3 to Mode.LSB, 1900e3 to Mode.LSB, 3850e3 to Mode.LSB, 7195e3 to Mode.LSB, 14250e3 to Mode.USB)) {
            val (re, im) = air(send(mode, rf, 0.9) { i, r -> audio(i, r, 700.0, 1900.0) }, rf, 3200.0)
            val s = if (mode == Mode.USB) 1 else -1
            val a = power(re, im, s * 700.0); val b = power(re, im, s * 1900.0)
            val opp = max(power(re, im, -s * 700.0), power(re, im, -s * 1900.0))
            println("SCREEN %s %.1f kHz: tones %.1f/%.1f dB, opposite sideband %.1f dB".format(mode, rf / 1e3, a, b, opp - a))
            assertTrue(abs(a - b) < 2); assertTrue(opp - a < -30)
        }
    }

    @Test fun am() {
        for (rf in listOf(720e3, 1020e3, 1300e3, 1590e3)) {
            val (re, im) = air(send(Mode.AM, rf, 0.9) { i, r -> audio(i, r, 1000.0) }, rf, 4500.0)
            val env = DoubleArray(re.size) { hypot(re[it], im[it]) }; val mean = env.average()
            for (i in env.indices) env[i] = env[i] / mean - 1
            val z = DoubleArray(env.size)
            val t = power(env, z, 1000.0); val buzz = (1..8).maxOf { power(env, z, 120.0 * it) }
            println("SCREEN AM %.0f kHz: depth %.0f%%, 120 Hz buzz %.1f dB, second harmonic %.1f dB".format(rf / 1e3, 200 * 10.0.pow(t / 20), buzz - t, power(env, z, 2000.0) - t))
            assertTrue(t > -14); assertTrue(buzz - t < -15)
        }
    }

    @Test fun cw() {
        val sh = KeyShaper(rate / 6)
        val (re, im) = air(send(Mode.CW, 3560e3, 1.0) { i, r -> sh.next(i < r / 2) }, 3560e3, 400.0)
        fun l(t: Double) = (t * rate / 6).toInt().let { i -> 20 * log10((0 until 400).sumOf { hypot(re[i + it], im[i + it]) } / 400 + 1e-9) }
        println("SCREEN CW 3560: key up is %.1f dB down".format(l(0.2) - l(0.8))); assertTrue(l(0.2) - l(0.8) > 25)
    }

    @Test fun beacon() {
        val v = send(null, 0.0, 0.5) { _, _ -> 0f }
        for (f in ScreenTiming.beaconSpots(rate.toDouble(), 1705e3)) {
            val (re, im) = air(v, f, 3000.0); val env = DoubleArray(re.size) { hypot(re[it], im[it]) }; val mean = env.average()
            for (i in env.indices) env[i] = env[i] / mean - 1
            val beep = power(env, DoubleArray(env.size), 700.0)
            println("SCREEN beacon %.0f kHz: carrier %.1f dB, beep %.1f dBc".format(f / 1e3, 20 * log10(mean), beep)); assertTrue(beep > -12)
        }
    }

    /** What happens if the phone has the other panel, so the app is wrong by five lines a frame. */
    @Test fun wrongPanel() {
        val v = send(Mode.AM, 720e3, 0.9) { i, r -> audio(i, r, 1000.0) }
        val real = 2455; val n = v.size / lines
        val w = FloatArray(n * real); for (k in 0 until n) for (y in 0 until height) w[k * real + y] = v[k * lines + y]
        for (off in listOf(-1.47, 0.0, 1.47)) {
            val (re, im) = air(w, 720e3 + off * 1e3, 4500.0, real * hz); val env = DoubleArray(re.size) { hypot(re[it], im[it]) }; val mean = env.average()
            for (i in env.indices) env[i] = env[i] / mean - 1; val z = DoubleArray(env.size)
            println("SCREEN wrong panel, dial %+.2f kHz: tone %.1f dB, 120 Hz buzz %.1f dB".format(off, power(env, z, 1000.0, real * hz / 6), (1..8).maxOf { power(env, z, 120.0 * it, real * hz / 6) }))
        }
    }

    /** A listener who taps at the loudest moment must end up with the panel's real line count. */
    @Test fun stationMatch() {
        for ((real, station) in listOf(2450 to 1010e3, 2455 to 880e3, 2470 to 1130e3, 2738 to 1010e3, 2600 to 660e3)) {
            val sw = LineSweep(station, height, hz)
            val b = ByteArray(height)
            /** Tone level a radio on the station hears over [frames] frames. */
            fun listen(frames: Int): Double {
                val v = FloatArray(frames * real)
                for (k in 0 until frames) { sw.render(b) { 0f }; for (y in 0 until height) v[k * real + y] = (b[y].toInt() and 255) / 255f }
                val (re, im) = air(v, station, 4000.0, real * hz)
                return re.indices.sumOf { re[it] * re[it] + im[it] * im[it] } / re.size
            }
            var best = -1.0; var guess = 0
            repeat(43) { val n = sw.lines; val p = listen(96); if (p > best) { best = p; guess = n } }
            while (sw.lines != guess) listen(1)
            repeat(60) { sw.render(b) { 0f } }
            assertNull(sw.heard()); assertTrue(sw.fine)
            println("SCREEN match: real $real, station ${station / 1e3}, first tap near $guess")
            assertTrue("$real vs $guess", abs(guess - real) <= 12)
            repeat(10) { sw.render(b) { 0f } }
            while (abs(sw.lines - real) > 1) sw.render(b) { 0f }
            repeat(80) { sw.render(b) { 0f } }
            assertTrue(abs(sw.heard()!! - real) <= 1)
        }
    }

    /** A radio left on the beacon must hear the transmission, just as strong, at every beacon spot. */
    @Test fun sendOnBeacon() {
        val beacon = send(null, 0.0, 0.5) { _, _ -> 0f }
        val sent = send(Mode.AM, 0.0, 0.9) { i, r -> audio(i, r, 1000.0) }
        for (f in ScreenTiming.beaconSpots(rate.toDouble(), 1705e3).filter { it > 530e3 }) {
            fun env(v: FloatArray) = air(v, f, 4500.0).let { (re, im) -> DoubleArray(re.size) { hypot(re[it], im[it]) } }
            val b = env(beacon).average(); val e = env(sent); val mean = e.average()
            for (i in e.indices) e[i] = e[i] / mean - 1
            val z = DoubleArray(e.size); val t = power(e, z, 1000.0)
            println("SEND ON BEACON %.0f kHz: carrier %+.2f dB vs beacon, depth %.0f%%, distortion %.1f dB".format(f / 1e3, 20 * log10(mean / b), 200 * 10.0.pow(t / 20), power(e, z, 2000.0) - t))
            assertEquals(-1.5, 20 * log10(mean / b), 0.5); assertTrue(t > -9); assertTrue(power(e, z, 2000.0) - t < -30)
        }
        val sh = KeyShaper(rate / 6)
        val (re, im) = air(send(Mode.CW, 0.0, 1.0) { i, r -> sh.next(i < r / 2) }, 1029e3, 400.0)
        fun l(t: Double) = (t * rate / 6).toInt().let { i -> 20 * log10((0 until 400).sumOf { hypot(re[i + it], im[i + it]) } / 400 + 1e-9) }
        println("SEND ON BEACON CW: key up %.0f dB down".format(l(0.2) - l(0.8))); assertTrue(l(0.2) - l(0.8) > 25)
    }

    /** Sending on the beacon must survive a wrong line count, because the beacon does. */
    @Test fun sendOnBeaconWithWrongLines() {
        val v = send(Mode.AM, 0.0, 0.9) { i, r -> audio(i, r, 1000.0) }
        for (real in listOf(2455, 2600, 2738)) {
            val n = v.size / lines; val w = FloatArray(n * real) { 0.5f }
            for (k in 0 until n) for (y in 0 until height) w[k * real + y] = v[k * lines + y]
            val f = 7 * real * 60.0
            val (re, im) = air(w, f, 4500.0, real * hz); val env = DoubleArray(re.size) { hypot(re[it], im[it]) }; val mean = env.average()
            for (i in env.indices) env[i] = env[i] / mean - 1; val z = DoubleArray(env.size); val r6 = real * hz / 6
            // The tone splits into lines 120 Hz apart around where it is really heard.
            val tone = (5..12).maxOf { max(power(env, z, 120.0 * it, r6), power(env, z, 1000.0 + 120 * (it - 8), r6)) }
            println("WRONG LINES real %d, heard at %.0f kHz: tone %.1f dB, buzz %.1f dB".format(real, f / 1e3, tone, (1..3).maxOf { power(env, z, 120.0 * it, r6) }))
            assertTrue(tone > -14)
        }
    }

    /** Changing frequency on air must land exactly where starting there would. */
    @Test fun retuning() {
        val m = Modulator(Planner.nearest(1000e3, Mode.AM, rate.toDouble())); val fr = ScreenFrames(lines, height, m, hz); val b = ByteArray(height); var i = 0
        repeat(20) { fr.render(b) { audio(i++, fr.baseRate, 1000.0) } }
        m.plan = Planner.nearest(1100e3, Mode.AM, rate.toDouble()); val v = FloatArray(108 * lines)
        for (k in 0 until 108) { fr.render(b) { audio(i++, fr.baseRate, 1000.0) }; for (y in 0 until height) v[k * lines + y] = (b[y].toInt() and 255) / 255f }
        fun level(f: Double) = air(v, f, 4500.0).let { (re, im) -> 20 * log10(re.indices.map { hypot(re[it], im[it]) }.average() + 1e-9) }
        println("RETUNE new ${level(1100e3)} old ${level(1000e3)}"); assertTrue(level(1100e3) > level(1000e3) + 30)
    }

    @Test fun switching() {
        val m = Modulator(Planner.onBeacon(Mode.AM, rate.toDouble()))
        val p = BeaconAndSend(ScreenFrames(lines, height, null, hz), ScreenFrames(lines, height, m, hz), false)
        val b = ByteArray(height); var used = 0
        repeat(5) { p.render(b) { used++; 0f } }; assertEquals(0, used)
        p.sending = true; repeat(5) { p.render(b) { used++; 0f } }; assertTrue(used > 2000)
        assertEquals(rate / 6, p.baseRate)
    }

    @Test fun morse() {
        assertEquals(43, Morse.units("PARIS").sumOf { abs(it) })          // 50 with the 7-unit word gap
        val pl = MorsePlayer("E", 20, 48000, false); var on = 0
        while (!pl.finished) if (pl.next()) on++
        assertEquals((0.06 * 48000).toInt(), on)
    }

    /** Every number on the dial can be used, and what goes out is never far from it. */
    @Test fun noGapsInTheDial() {
        for (r in listOf(294000.0, 296000.0)) for (m in Mode.entries) {
            val range = Bands.all[0].range(m)!!; var worst = 0.0; var f = range.start
            while (f <= range.endInclusive) { val p = Planner.nearest(f, m, r); worst = max(worst, abs(p.rfHz - f)); f += 100 }
            println("DIAL $m at $r: worst miss %.1f kHz".format(worst / 1e3)); assertTrue(worst <= if (m == Mode.FM) 8300.5 else 5000.5)
        }
        assertEquals(1029e3, Planner.nearest(1030e3, Mode.AM, 294e3).rfHz, 0.5)
        for (b in Bands.all) assertNotNull(b.name, Bands.best(b, b.usualMode, 294e3))
        assertEquals(0.0, Planner.strengthDb(735e3, 294e3), 0.01); assertTrue(Planner.strengthDb(884e3, 294e3) < -15)
    }

    /** SSB close to a beacon spot: the twin must stay out of the receiver's way. */
    @Test fun ssbBesideABeaconSpot() {
        for ((rf, mode) in listOf(1025.5e3 to Mode.USB, 1032.5e3 to Mode.LSB, 1035e3 to Mode.USB)) {
            val (re, im) = air(send(mode, rf, 0.9) { i, r -> audio(i, r, 700.0, 1900.0) }, rf, 3200.0); val s = if (mode == Mode.USB) 1 else -1
            val a = power(re, im, s * 700.0); val opp = max(power(re, im, -s * 700.0), power(re, im, -s * 1900.0))
            println("SCREEN beside beacon $mode ${rf / 1e3}: ${opp - a}"); assertTrue(opp - a < -30)
        }
    }

    /** Narrow FM, taken apart the way a receiver does it: swing in Hz, centring in Hz, and everything unwanted in dB. */
    private fun fmHeard(rf: Double, tone: Double, lit: Int, filter: Double): Triple<Double, Double, Double> {
        val m = Modulator(Planner.nearest(rf, Mode.FM, rate.toDouble()).also { assertEquals(rf, it.rfHz, 0.5) })
        val fr = ScreenFrames(lines, lit, m, hz); val v = FloatArray(108 * lines); val b = ByteArray(lit); var i = 0
        for (k in 0 until 108) { fr.render(b) { audio(i++, fr.baseRate, tone) }; for (y in 0 until lit) v[k * lines + y] = (b[y].toInt() and 255) / 255f }
        val (re0, im0) = air(v, rf, filter); val skip = 8000; val re = re0.copyOfRange(skip, re0.size); val im = im0.copyOfRange(skip, im0.size)
        val d = DoubleArray(re.size - 1) { atan2(im[it + 1] * re[it] - re[it + 1] * im[it], re[it + 1] * re[it] + im[it + 1] * im[it]) * rate / 6 / (2 * PI) }
        val z = DoubleArray(d.size)
        fun heard(f: Double) = power(d, z, f) - 20 * log10(f / 1000)      // a receiver cuts the treble
        val junk = (10..100).map { it * 30.0 }.filter { abs(it - tone) > 20 }.sumOf { 10.0.pow(heard(it) / 10) }
        return Triple(2 * 10.0.pow(power(d, z, tone) / 20), d.average(), 10 * log10(junk) - heard(tone))
    }

    @Test fun fm() {
        for (rf in listOf(700e3, 1000e3, 1200e3, 29600e3, 52000e3)) for (tone in listOf(500.0, 1000.0, 2000.0)) {
            val (swing, off, junk) = fmHeard(rf, tone, lines, 9000.0)
            println("SCREEN FM %.0f kHz, %.0f Hz tone: swing %.1f kHz, off centre %.0f Hz, unwanted %.1f dB".format(rf / 1e3, tone, swing / 1e3, off, junk))
            assertTrue(swing in 1000.0..6000.0); assertTrue(abs(off) < 5); assertTrue(junk < -30)
        }
        // The dark gap between frames buzzes. A narrow receiver filter bridges most of it.
        for (filter in listOf(9000.0, 6000.0)) println("SCREEN FM gap, filter +/-%.0f kHz: ".format(filter / 1e3) +
            listOf(700e3, 1000e3, 1200e3).joinToString { "%.0f dB".format(fmHeard(it, 1000.0, height, filter).third.also { j -> assertTrue(j < -5) }) })
        for (b in Bands.all) if (b.fm != null) assertNotNull(b.name, Bands.best(b, Mode.FM, 294e3))
        assertFalse(Bands.all.first { it.name == "10 m" }.fits(28500e3, Mode.FM))
    }

    /** The listening test counts out which layout is playing, and is equally strong at both of its listening places. */
    @Test fun layoutTestTakesTurns() {
        val t = LayoutTest(2450, 2424, 120.0); val b = ByteArray(2424); val turn = 396; val v = FloatArray(turn * 2 * 2450)
        repeat(2 * turn) { k -> t.render(b) { 0f }; assertEquals(LayoutTest.ORDER[k / turn], t.layout); for (y in 0 until 2424) v[k * 2450 + y] = (b[y].toInt() and 255) / 255f }
        assertEquals(listOf(940e3, 1118e3), t.spots)
        val heard = t.spots.map { f -> val (re, im) = air(v, f, 4500.0); DoubleArray(re.size) { hypot(re[it], im[it]) } }
        val per = 49000 / 100       // samples in 10 ms
        fun swing(e: DoubleArray, ms: Int): Double { val i = ms / 10 * per; val part = e.copyOfRange(i, i + 5 * per); return (part.max() - part.min()) / part.average() }
        for (e in heard) for (which in 0..1) { val start = which * 3300
            assertTrue(swing(e, start + 50) > 1); assertEquals(which == 1, swing(e, start + 350) > 1); assertTrue(swing(e, start + 700) < 1); assertTrue(swing(e, start + 2000) > 1); assertTrue(swing(e, start + 3100) < 1) }
        val (a, c) = heard.map { e -> e.copyOfRange(200 * per, 280 * per).average() }; println("LAYOUT TEST levels %.1f dB apart".format(20 * log10(a / c))); assertEquals(0.0, 20 * log10(a / c), 3.0)
    }
}
