package com.wimwave.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

object Design {
    /** Blackman-windowed low-pass, unity gain at DC. [fc] is the -6 dB point. */
    fun lowpass(taps: Int, fc: Double, rate: Double): DoubleArray {
        val m = (taps - 1) / 2.0
        val h = DoubleArray(taps) {
            val t = it - m
            val w = 0.42 - 0.5 * cos(2 * PI * it / (taps - 1)) + 0.08 * cos(4 * PI * it / (taps - 1))
            val x = 2 * fc / rate
            w * if (abs(t) < 1e-9) x else sin(PI * x * t) / (PI * t)
        }
        val s = h.sum()
        for (i in h.indices) h[i] /= s
        return h
    }
}

/** Real input through a complex band-pass: the output is the analytic (positive frequency) signal. */
class AnalyticBandpass(lo: Double, hi: Double, rate: Int, taps: Int = (rate / 120) or 1) {
    private val n = taps
    private val hr: FloatArray
    private val hi_: FloatArray
    private val hist = FloatArray(2 * taps)
    private var pos = 0
    var re = 0f; private set
    var im = 0f; private set

    init {
        val lp = Design.lowpass(taps, (hi - lo) / 2, rate.toDouble())
        val c = (hi + lo) / 2
        val m = (taps - 1) / 2.0
        hr = FloatArray(taps) { (2 * lp[it] * cos(2 * PI * c * (it - m) / rate)).toFloat() }
        hi_ = FloatArray(taps) { (2 * lp[it] * sin(2 * PI * c * (it - m) / rate)).toFloat() }
    }

    fun push(x: Float) {
        hist[pos] = x
        hist[pos + n] = x
        pos = if (pos + 1 == n) 0 else pos + 1
        var a = 0f
        var b = 0f
        // hist[pos .. pos+n-1] runs oldest to newest, so the kernel is applied reversed.
        for (k in 0 until n) {
            val s = hist[pos + k]
            a += s * hr[n - 1 - k]
            b += s * hi_[n - 1 - k]
        }
        re = a
        im = b
    }
}

/** Complex polyphase interpolator by an integer factor. */
class Interpolator(private val factor: Int, private val perPhase: Int = 32, cutoff: Double = 0.75) {
    private val phases: Array<FloatArray>
    private val hr = FloatArray(2 * perPhase)
    private val hi = FloatArray(2 * perPhase)
    private var pos = 0

    init {
        val h = Design.lowpass(factor * perPhase, 0.5 / factor * cutoff, 1.0)
        phases = Array(factor) { p -> FloatArray(perPhase) { (h[p + it * factor] * factor).toFloat() } }
    }

    /** Pushes one sample and writes [factor] interpolated samples. */
    fun push(re: Float, im: Float, outRe: FloatArray, outIm: FloatArray) {
        if (factor == 1) { outRe[0] = re; outIm[0] = im; return }
        hr[pos] = re; hr[pos + perPhase] = re
        hi[pos] = im; hi[pos + perPhase] = im
        pos = if (pos + 1 == perPhase) 0 else pos + 1
        for (p in 0 until factor) {
            val h = phases[p]
            var a = 0f
            var b = 0f
            for (k in 0 until perPhase) {
                val c = h[perPhase - 1 - k]
                a += hr[pos + k] * c
                b += hi[pos + k] * c
            }
            outRe[p] = a
            outIm[p] = b
        }
    }
}

/** Automatic level control: fast attack, slow release, bounded gain. */
class Alc(rate: Int, maxGainDb: Double) {
    private val maxGain = Math.pow(10.0, maxGainDb / 20).toFloat()
    private val attack = (1 - Math.exp(-1.0 / (0.002 * rate))).toFloat()
    private val release = (1 - Math.exp(-1.0 / (0.4 * rate))).toFloat()
    private var env = 0f
    fun gain(level: Float): Float {
        env += (level - env) * if (level > env) attack else release
        return minOf(maxGain, 0.85f / maxOf(env, 1e-6f))
    }
}

/** Numerically controlled oscillator. */
class Nco(freq: Double, private val rate: Int) {
    private var step = freq / rate
    /** Changes pitch without a jump in phase. */
    fun retune(freq: Double) { step = freq / rate }
    private var p = 0.0
    var c = 1f; private set
    var s = 0f; private set
    fun next() {
        p += step
        if (p >= 1.0) p -= 1.0 else if (p < 0.0) p += 1.0
        val x = p * SIZE
        val i = x.toInt()
        val f = (x - i).toFloat()
        s = TAB[i] + (TAB[i + 1] - TAB[i]) * f
        c = TAB[i + SIZE / 4] + (TAB[i + SIZE / 4 + 1] - TAB[i + SIZE / 4]) * f
    }
    private companion object {
        const val SIZE = 8192
        val TAB = FloatArray(SIZE + SIZE / 4 + 2) { sin(2 * PI * it / SIZE).toFloat() }
    }
}

/** How many output samples per 44.1 or 48 kHz processing sample. */
internal fun baseFactor(rate: Int): Int =
    maxOf(1, if (rate % 44100 == 0) rate / 44100 else (rate / 48000.0).roundToInt())
