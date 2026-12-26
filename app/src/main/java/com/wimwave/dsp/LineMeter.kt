package com.wimwave.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The picture used to measure how fast the panel draws. It rides on the beacon's carrier, so a radio tuned to the
 * beacon hears it. For [BLOCK] frames a burst sits in the top half, then for as many the same burst sits in the bottom
 * half, then there is no burst. How much later the second one arrives in each frame gives the panel's line rate.
 */
class LinePattern(private val height: Int, refresh: Double) : FrameSource {
    override val baseRate = 48000
    private val half = height / 2
    private val burst: FloatArray
    private var frame = 0

    init {
        val rate = height * 1.03 * refresh
        val tones = listOf(620.0 to 0.3, 890.0 to 2.1, 1170.0 to 4.4, 1430.0 to 1.2, 1710.0 to 5.6, 2020.0 to 3.3, 2310.0 to 0.9, 2650.0 to 2.8, 2980.0 to 4.9)
        val h = DoubleArray(half) { y ->
            val edge = minOf(1.0, y / (half * 0.06), (half - 1 - y) / (half * 0.06))
            tones.sumOf { (f, p) -> cos(2 * PI * f * y / rate + p) } * (0.5 - 0.5 * cos(PI * edge))
        }
        val peak = h.maxOf { abs(it) }
        burst = FloatArray(half) { (h[it] / peak).toFloat() }
    }

    override fun render(out: ByteArray, next: () -> Float) {
        val start = when (frame++ / BLOCK % 3) { 0 -> 0; 1 -> half; else -> height }
        for (y in 0 until height) {
            val b = if (y - start in 0 until half) burst[y - start] else 0f
            val v = (if (y % 2 == 0) 1 else -1) * Modulator.AM_CARRIER * (1 + Modulator.AM_DEPTH * b)
            out[y] = (127.5f + 127.5f * v).roundToInt().coerceIn(0, 255).toByte()
        }
    }

    companion object { const val BLOCK = 30 }
}

/**
 * Listens to the radio through the mic and works out the panel's lines per frame.
 *
 * Each picture repeats 120 times a second, so the sound is a stack of harmonics of 120 Hz. Subtracting the block with
 * no burst removes hum and the gap between frames. What is left differs between the top and bottom blocks only by a
 * delay. The radio's tone, the room's echoes and the mic affect both alike and drop out, and the answer is a
 * ratio to the frame period, so the mic's clock drops out too.
 */
object LineMeter {
    /** [lines] is null when the pattern couldn't be heard clearly. [clarity] runs from 0 to 1. */
    data class Reading(val lines: Double?, val clarity: Double)

    private const val LOW = 5
    private const val HIGH = 26
    /** Frames ignored at the start of a block, while echoes of the last one fade. */
    private const val SETTLE = 7

    /** [refresh] should be the display's measured rate. The search trusts it to about 300 parts in a million. */
    fun analyse(rec: FloatArray, rate: Int, height: Int, refresh: Double): Reading {
        val whole = measure(rec, 0, rec.size, rate, height, refresh)
        val w = whole.lines
        if (w == null || whole.clarity < 0.6) return Reading(null, whole.clarity)
        // Only believe it if each half of the recording says the same thing.
        val a = measure(rec, 0, rec.size / 2, rate, height, refresh).lines
        val b = measure(rec, rec.size / 2, rec.size, rate, height, refresh).lines
        val agree = a != null && b != null && abs(a - w) < 6 && abs(b - w) < 6
        return Reading(if (agree) w else null, whole.clarity)
    }

    private fun measure(rec: FloatArray, from: Int, to: Int, rate: Int, height: Int, refresh: Double): Reading {
        val bp = AnalyticBandpass(500.0, 3300.0, rate, 241)
        val x = FloatArray(to - from) { bp.push(rec[from + it]); bp.re }
        val frame = framePeriod(evenOut(rec, from, to, rate), rate / refresh)
        val frames = (x.size / frame).toInt() - 1
        val cycle = 3 * LinePattern.BLOCK
        if (frames < 2 * cycle) return Reading(null, 0.0)

        // Strength and phase of each harmonic in each frame, measured against one continuous clock.
        val bins = HIGH - LOW + 1
        val re = Array(frames) { DoubleArray(bins) }
        val im = Array(frames) { DoubleArray(bins) }
        for (n in 0 until frames) {
            val i0 = (n * frame).roundToInt()
            val i1 = ((n + 1) * frame).roundToInt()
            for (b in 0 until bins) {
                val step = 2 * PI * (LOW + b) / frame
                val cs = cos(step); val sn = sin(step)
                var c = cos(step * i0); var s = sin(step * i0)
                var p = 0.0; var q = 0.0
                for (i in i0 until i1) {
                    p += x[i] * c; q -= x[i] * s
                    val t = c * cs - s * sn; s = s * cs + c * sn; c = t
                }
                re[n][b] = p; im[n][b] = q
            }
        }

        // Pitches that change from one cycle to the next are carrying something else, such as a station.
        val trust = DoubleArray(bins) { b ->
            var v = 0.0
            for (n in 0 until frames - cycle) {
                val p = re[n][b] - re[n + cycle][b]; val q = im[n][b] - im[n + cycle][b]
                v += p * p + q * q
            }
            1 / (v / (frames - cycle) + 1e-12)
        }

        var bestScore = 0.0
        var bestDelay = 0.0
        var clarity = 0.0
        val lo = (height / 2) / (height * 1.3)
        val hi = (height / 2) / (height * 1.002)
        // The recording can start anywhere in the cycle, so try every alignment.
        for (shift in 0 until cycle) {
            val m = Array(6) { DoubleArray(bins) }
            val count = IntArray(3)
            for (n in 0 until frames) {
                val at = (n + shift) % cycle
                if (at % LinePattern.BLOCK < SETTLE) continue
                val k = at / LinePattern.BLOCK
                count[k]++
                for (b in 0 until bins) { m[2 * k][b] += re[n][b]; m[2 * k + 1][b] += im[n][b] }
            }
            val pr = DoubleArray(bins); val pi = DoubleArray(bins)
            var energy = 0.0
            for (b in 0 until bins) {
                val ar = m[0][b] / count[0] - m[4][b] / count[2]; val ai = m[1][b] / count[0] - m[5][b] / count[2]
                val br = m[2][b] / count[1] - m[4][b] / count[2]; val bi = m[3][b] / count[1] - m[5][b] / count[2]
                pr[b] = (br * ar + bi * ai) * trust[b]
                pi[b] = (bi * ar - br * ai) * trust[b]
                energy += (ar * ar + ai * ai + br * br + bi * bi) / 2 * trust[b]
            }
            fun score(d: Double): Double {      // d is the delay as a fraction of a frame
                var s = 0.0
                for (b in 0 until bins) { val a = 2 * PI * (LOW + b) * d; s += pr[b] * cos(a) - pi[b] * sin(a) }
                return s
            }
            var top = -1.0
            var at = lo
            var d = lo
            while (d <= hi) { val v = score(d); if (v > top) { top = v; at = d }; d += 0.002 }
            var w = 0.002
            repeat(18) { w /= 2; for (c in listOf(at - w, at + w)) { val v = score(c); if (v > top) { top = v; at = c } } }
            if (top > bestScore) { bestScore = top; bestDelay = at; clarity = top / energy }
        }
        return Reading(if (bestDelay > 0) (height / 2) / bestDelay else null, clarity.coerceIn(0.0, 1.0))
    }

    /** Splits the sound into bands of equal loudness, so that one steady tone can't drown out the rest. */
    private fun evenOut(rec: FloatArray, from: Int, to: Int, rate: Int): FloatArray {
        val out = FloatArray(to - from)
        val edges = listOf(520.0, 850.0, 1040.0, 1270.0, 1560.0, 1920.0, 2400.0, 3100.0)
        for ((lo, hi) in edges.zipWithNext()) {
            val bp = AnalyticBandpass(lo, hi, rate, 241)
            val y = FloatArray(out.size) { bp.push(rec[from + it]); bp.re }
            // Median size rather than average, so loud moments don't set the level.
            val size = FloatArray(y.size / 16) { abs(y[it * 16]) }.apply { sort() }.let { it[it.size / 2] } + 1e-9f
            for (i in out.indices) out[i] += (y[i] / size).coerceIn(-3f, 3f)
        }
        return out
    }

    /** Length of one display frame in samples of this recording, found by matching the sound against itself. */
    private fun framePeriod(x: FloatArray, nominal: Double): Double {
        val cache = HashMap<Int, Double>()
        fun r(lag: Int): Double = cache.getOrPut(lag) {
            var s = 0.0
            for (i in 241 until x.size - lag) s += x[i] * x[i + lag]
            s / max(1, x.size - lag - 241)
        }
        fun at(t: Double): Double {
            val c = Math.floor(t).toInt()
            var s = 0.0
            for (k in c - 11..c + 12) {
                val d = t - k
                s += r(k) * (0.5 + 0.5 * cos(PI * d / 12.5)) * if (abs(d) < 1e-9) 1.0 else sin(PI * d) / (PI * d)
            }
            return s
        }
        // Clocks in one phone agree closely. Staying near the known period keeps a station's tones from being mistaken
        // for it: at the longest stretch, the search is narrower than half a cycle of anything in the pattern's range.
        var period = nominal
        var slack = nominal * 3e-4
        for (m in listOf(2, 20, 90)) {
            if (m * nominal > x.size * 0.7) break
            val lo = max(period - slack, nominal * (1 - 3e-4)) * m
            val hi = minOf(period + slack, nominal * (1 + 3e-4)) * m
            var best = lo
            var top = -Double.MAX_VALUE
            for (k in 0..40) { val t = lo + (hi - lo) * k / 40; val v = at(t); if (v > top) { top = v; best = t } }
            var w = (hi - lo) / 40
            repeat(9) { w /= 2; for (c in listOf(best - w, best + w)) if (c in lo..hi) { val v = at(c); if (v > top) { top = v; best = c } } }
            period = best / m
            slack = 3.0 / m
        }
        return period
    }
}
