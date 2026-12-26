package com.wimwave.dsp

import kotlin.math.sqrt

/**
 * Turns programme audio (or a keying envelope) at [baseRate] into line levels at the line rate.
 *
 * AM uses the beacon's own carrier level and modulation depth, so a transmission is as strong as the beacon.
 */
class Modulator(first: Plan, micGainDb: Double = 24.0) {
    /** Where to send. Can move while on air, as long as the mode and line rate stay the same. */
    @Volatile var plan = first
    private var using = first
    val rate = plan.lineRate.let { Math.round(it).toInt() }
    val factor = baseFactor(rate)
    val baseRate = rate / factor

    private val voice: AnalyticBandpass? = when (plan.mode) {
        Mode.USB, Mode.LSB -> AnalyticBandpass(Planner.SSB_LO, Planner.SSB_HI, baseRate)
        Mode.AM -> AnalyticBandpass(120.0, Planner.AM_BW - 200, baseRate)
        Mode.CW -> null
    }
    private val alc = Alc(baseRate, micGainDb)
    private val interp = Interpolator(factor)
    private val upRe = FloatArray(factor)
    private val upIm = FloatArray(factor)
    private val osc = Nco(plan.offsetHz, rate)

    /** Below n * line rate the spectrum is reversed, so the sideband is flipped to compensate. */
    private var conj = flips(first)
    private fun flips(p: Plan) = (p.mode == Mode.LSB) != (p.side < 0)

    /** [x] is audio for voice modes and the shaped key (0..1) for CW. Writes [factor] samples. */
    fun push(x: Float, out: FloatArray) {
        val now = plan
        if (now !== using) { using = now; osc.retune(now.offsetHz); conj = flips(now) }
        var re: Float
        var im = 0f
        val v = voice
        if (v == null) re = x
        else {
            v.push(x)
            val g = alc.gain(sqrt(v.re * v.re + v.im * v.im))
            re = v.re * g
            im = v.im * g
            if (now.mode == Mode.AM) {
                re = AM_CARRIER * (1 + AM_DEPTH * re.coerceIn(-1f, 1f))
                im = 0f
            } else {
                val m = sqrt(re * re + im * im)
                if (m > 1f) { re /= m; im /= m }
                if (conj) im = -im
            }
        }
        interp.push(re, im, upRe, upIm)
        for (k in 0 until factor) {
            osc.next()
            out[k] = (upRe[k] * osc.c - upIm[k] * osc.s).coerceIn(-1f, 1f)
        }
    }

    companion object {
        const val AM_CARRIER = 0.5f
        const val AM_DEPTH = 0.95f
    }
}
