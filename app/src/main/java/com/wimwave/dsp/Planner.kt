package com.wimwave.dsp

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

enum class Mode(val phone: Boolean) { USB(true), LSB(true), AM(true), CW(false), FM(true) }

/**
 * Where a signal goes. The screen is a sampled output with no filter, so a tone at [offsetHz] also comes out
 * either side of every multiple of the line rate. The plan names the copy the listener tunes to.
 */
data class Plan(
    val mode: Mode,
    val lineRate: Double,
    val n: Int,
    /** +1 when the signal sits above n * line rate, -1 below. */
    val side: Int,
    /** Distance from n * line rate to the carrier, which is also the frequency drawn on the screen. */
    val offsetHz: Double,
) {
    val rfHz: Double get() = n * lineRate + side * offsetHz

    /** The same radio frequency when the screen really runs at [trueRate], drawn by a modulator that assumes [lineRate]. */
    fun correctedFor(trueRate: Double) = copy(offsetHz = side * (rfHz - n * trueRate) * lineRate / trueRate)
}

object Planner {
    const val SSB_LO = 300.0
    const val SSB_HI = 2700.0
    const val AM_BW = 3500.0
    private const val CW_BW = 100.0
    /** Ham-style narrow FM: 5 kHz of swing either way plus 3 kHz of audio. */
    const val FM_DEVIATION = 5000.0
    const val FM_BW = 8000.0

    /** Content extent around the carrier, measured outward from n * line rate. */
    private fun extent(mode: Mode, side: Int): Pair<Double, Double> = when (mode) {
        Mode.CW -> -CW_BW to CW_BW
        Mode.AM -> -AM_BW to AM_BW
        Mode.FM -> -FM_BW to FM_BW
        Mode.USB -> if (side >= 0) 200.0 to 2800.0 else -2800.0 to -200.0
        Mode.LSB -> if (side >= 0) -2800.0 to -200.0 else 200.0 to 2800.0
    }

    /** Exactly the beacon's carrier: alternate lines, heard at every odd multiple of half the line rate. */
    fun onBeacon(mode: Mode, lineRate: Double) = Plan(mode, lineRate, 0, 1, lineRate / 2)

    /** The closest frequency the screen can send on. */
    fun nearest(targetHz: Double, mode: Mode, lineRate: Double): Plan {
        val half = lineRate / 2
        val c = (targetHz / lineRate).roundToInt()
        val plans = ArrayList<Plan>()
        for (n in max(0, c - 1)..c + 1) for (side in if (n == 0) listOf(1) else listOf(1, -1)) {
            val (u, v) = extent(mode, side)
            // Every signal has a twin on the far side of n * line rate, and another beyond half the line rate.
            // AM radios need those a full channel away, or the two whistle together. SSB and CW receivers are narrow
            // enough that the twins only have to stay apart, and FM needs its whole width clear.
            val lo = if (mode == Mode.AM) 5000.0 else 300 - u
            val hi = if (mode == Mode.AM) half - 5000 else half - v - 300
            plans += Plan(mode, lineRate, n, side, ((targetHz - n * lineRate) * side).coerceIn(lo, hi))
        }
        // Exactly on a beacon spot the twins coincide, which suits AM and CW. In FM they swing opposite ways and cancel.
        if (mode == Mode.AM || mode == Mode.CW) {
            val n = (targetHz / lineRate - 0.5).roundToInt().coerceAtLeast(0)
            plans += Plan(mode, lineRate, n, 1, half)
        }
        return plans.minBy { abs(it.rfHz - targetHz) }
    }

    /**
     * Signal strength in dB, compared with the beacon's strongest spot in the AM band. Each line holds its level until
     * the next, which weakens higher frequencies and cancels out multiples of the line rate.
     */
    fun strengthDb(hz: Double, lineRate: Double): Double {
        fun held(f: Double) = (PI * f / lineRate).let { abs(sin(it)) / it }
        return 20 * log10((held(hz) / held(lineRate * 2.5)).coerceAtLeast(1e-4))
    }
}

/** Data signals, which hams gather in their own part of each band, and the sideband they use for each. */
enum class Data(val mode: Mode) { WSPR(Mode.USB), RTTY(Mode.LSB) }

/**
 * A band and how it is usually used. None of this limits the dial: it is where the app starts from, and what it
 * suggests.
 */
data class Band(val name: String, val lo: Double, val hi: Double, val phoneLo: Double?, val phoneHi: Double?, val broadcast: Boolean = false,
    /** Where FM is usual, if anywhere. */
    val fm: ClosedFloatingPointRange<Double>? = null,
    /** The usual WSPR dial setting, for a receiver in USB. */
    val wspr: Double? = null,
    /** A dial setting among the band's teletype signals, for a receiver in LSB. */
    val rtty: Double? = null,
    /** The slow-scan picture calling frequency. */
    val sstv: Double? = null) {
    operator fun contains(hz: Double) = hz in lo..hi

    /** Where a mode is usual. Data isn't voice, so it has its own part of a ham band. */
    fun segment(mode: Mode, data: Data? = null): ClosedFloatingPointRange<Double>? = when {
        broadcast -> if (mode == Mode.FM) fm else lo..hi
        data == Data.RTTY && rtty != null -> lo..(phoneLo?.takeIf { it > lo } ?: hi)
        data != null -> lo..hi
        mode == Mode.FM -> fm
        mode.phone -> if (phoneLo != null && phoneHi != null) phoneLo..phoneHi else null
        else -> lo..hi
    }

    /** The usual way to use the band. */
    val usualMode: Mode get() = if (broadcast) Mode.AM else if (phoneLo == null || hi < 1000e3) Mode.CW else voiceMode
    /** The sideband hams use for voice here. */
    val voiceMode: Mode get() = if (broadcast) Mode.AM else if (lo in 1700e3..5000e3 || lo in 7000e3..9000e3) Mode.LSB else Mode.USB

    /** Lowest and highest dial settings that keep the whole signal inside the band. */
    fun range(mode: Mode, data: Data? = null): ClosedFloatingPointRange<Double>? {
        val s = segment(mode, data) ?: return null
        val o = Bands.occupied(0.0, mode, data)
        return s.start - o.start..s.endInclusive - o.endInclusive
    }

    /** Whether a signal sits wholly where it is usual. */
    fun fits(hz: Double, mode: Mode, data: Data? = null): Boolean {
        val s = segment(mode, data) ?: return false
        val o = Bands.occupied(hz, mode, data)
        return o.start >= s.start - 1e-3 && o.endInclusive <= s.endInclusive + 1e-3
    }
}

object Bands {
    /** US bands, Hz. */
    val all = listOf(
        Band("AM broadcast", 530e3 - 3500, 1700e3 + 3500, 530e3 - 3500, 1700e3 + 3500, broadcast = true, fm = 530e3 - 8000..1700e3 + 8000),
        Band("2200 m", 135.7e3, 137.8e3, 135.7e3, 137.8e3, wspr = 136.0e3),
        Band("630 m", 472e3, 479e3, 472e3, 479e3, wspr = 474.2e3),
        Band("160 m", 1800e3, 2000e3, 1800e3, 2000e3, wspr = 1836.6e3, rtty = 1808e3, sstv = 1890e3),
        Band("80 m", 3500e3, 4000e3, 3600e3, 4000e3, wspr = 3568.6e3, rtty = 3590e3, sstv = 3845e3),
        Band("60 m", 5351.5e3, 5366.5e3, 5351.5e3, 5366.5e3, wspr = 5364.7e3),
        Band("40 m", 7000e3, 7300e3, 7125e3, 7300e3, wspr = 7038.6e3, rtty = 7085e3, sstv = 7171e3),
        Band("30 m", 10100e3, 10150e3, null, null, wspr = 10138.7e3, rtty = 10138e3),
        Band("20 m", 14000e3, 14350e3, 14150e3, 14350e3, wspr = 14095.6e3, rtty = 14088e3, sstv = 14230e3),
        Band("17 m", 18068e3, 18168e3, 18110e3, 18168e3, wspr = 18104.6e3, rtty = 18105e3),
        Band("15 m", 21000e3, 21450e3, 21200e3, 21450e3, wspr = 21094.6e3, rtty = 21088e3, sstv = 21340e3),
        Band("12 m", 24890e3, 24990e3, 24930e3, 24990e3, wspr = 24924.6e3, rtty = 24925e3),
        Band("10 m", 28000e3, 29700e3, 28300e3, 29700e3, fm = 29000e3..29700e3, wspr = 28124.6e3, rtty = 28088e3, sstv = 28680e3),
        Band("6 m", 50000e3, 54000e3, 50100e3, 54000e3, fm = 50100e3..54000e3, wspr = 50293.0e3, sstv = 50680e3),
    )

    /** As far as the dial goes. */
    val reach = 100e3..60000e3

    /** The band a frequency is in, or the closest one to it. */
    fun near(hz: Double): Band = all.firstOrNull { hz in it } ?: all.minBy { minOf(abs(hz - it.lo), abs(hz - it.hi)) }

    /** The space a signal takes up around the dial setting. */
    fun occupied(rf: Double, mode: Mode, data: Data? = null): ClosedFloatingPointRange<Double> = when (mode) {
        Mode.USB -> if (data == Data.WSPR) rf + 1400..rf + 1600 else rf + 200..rf + 2800
        Mode.LSB -> if (data == Data.RTTY) rf - 2400..rf - 2000 else rf - 2800..rf - 200
        Mode.AM -> rf - Planner.AM_BW..rf + Planner.AM_BW
        Mode.CW -> rf - 100..rf + 100
        Mode.FM -> rf - Planner.FM_BW..rf + Planner.FM_BW
    }

    /** The strongest whole kilohertz in the band. */
    fun best(b: Band, mode: Mode, lineRate: Double): Double? {
        val r = b.range(mode)?.takeIf { it.start <= it.endInclusive } ?: b.lo..b.hi
        return generateSequence(Math.ceil(r.start / 1000) * 1000) { it + 1000 }.takeWhile { it <= r.endInclusive }
            .filter { abs(Planner.nearest(it, mode, lineRate).rfHz - it) < 1 }.maxByOrNull { Planner.strengthDb(it, lineRate) }
    }
}
