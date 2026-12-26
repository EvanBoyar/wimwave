package com.wimwave.dsp

import kotlin.math.sqrt

/**
 * Turns programme audio (or a keying envelope) at [baseRate] into line levels at the line rate.
 *
 * FM holds full strength and swings the carrier instead, with the treble lift that FM receivers take back out.
 * AM sits 1.5 dB under the beacon. That leaves room to double the lines on either side of the dark gap between frames,
 * which a radio's own filter then spreads over the gap, so there is less of a 120 Hz buzz.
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
        Mode.FM -> AnalyticBandpass(250.0, 3000.0, baseRate)
        Mode.CW -> null
    }
    /** Clears up what the FM limiter adds above the voice range. */
    private val afterLimit = if (plan.mode == Mode.FM) AnalyticBandpass(150.0, 3100.0, baseRate) else null
    private val lift = (FM_LEVEL * baseRate / (2 * Math.PI * 1000)).toFloat()
    private var last = 0f
    private val swing = Nco(0.0, rate)
    private val alc = Alc(baseRate, micGainDb)
    private val interp = Interpolator(factor)
    private val upRe = FloatArray(factor)
    private val upIm = FloatArray(factor)
    private val osc = Nco(plan.offsetHz, rate)

    /** Below n * line rate the spectrum is reversed, so the sideband is flipped to compensate. */
    private var conj = flips(first)
    private fun flips(p: Plan) = (p.mode == Mode.LSB) != (p.side < 0)

    private var line = 0
    private var lines = Int.MAX_VALUE
    private var lit = Int.MAX_VALUE

    /** Says where the next block falls in the picture: its first line, the lines in a frame, and how many of them light up. */
    fun at(line: Int, lines: Int, lit: Int) { this.line = line; this.lines = lines; this.lit = lit }
    private fun besideGap(y: Int) = ((lines - lit) / 2).let { y < it || y >= lit - it && y < lit }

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
            if (now.mode == Mode.FM) {
                val lifted = ((re - last) * lift).coerceIn(-1f, 1f)
                last = re
                afterLimit!!.push(lifted)
                interp.push(afterLimit.re, 0f, upRe, upIm)
                for (k in 0 until factor) {
                    osc.next()
                    swing.retune(upRe[k] * now.side * Planner.FM_DEVIATION)
                    swing.next()
                    out[k] = (osc.c * swing.c - osc.s * swing.s).coerceIn(-1f, 1f)
                }
                return
            } else if (now.mode == Mode.AM) {
                re = AM_CARRIER * (1 + AM_DEPTH * re.coerceIn(-1f, 1f))
                im = 0f
            } else {
                val m = sqrt(re * re + im * im)
                if (m > 1f) { re /= m; im /= m }
                if (conj) im = -im
            }
        }
        interp.push(re, im, upRe, upIm)
        val am = now.mode == Mode.AM
        for (k in 0 until factor) {
            osc.next()
            val level = if (am && besideGap((line + k) % lines)) (2 * upRe[k]).coerceAtMost(1f) else upRe[k]
            out[k] = (level * osc.c - upIm[k] * osc.s).coerceIn(-1f, 1f)
        }
    }

    companion object {
        const val AM_CARRIER = 0.42f
        const val BEACON = 0.5f
        const val AM_DEPTH = 0.95f
        /** How much of the full swing a loud 1 kHz tone uses. */
        const val FM_LEVEL = 0.7f
    }
}
