package com.wimwave.dsp

import kotlin.math.roundToInt

/**
 * The display as a transmitter. A panel writes one line at a time, and every column wire in it swings to the
 * new line's level at once. A picture made of plain horizontal lines is therefore a waveform, sent at one
 * sample per line, and it radiates at the wanted frequency and its images around each multiple of the line rate.
 */
object ScreenTiming {
    /**
     * Lines per frame including the blank ones. A Pixel 11 (cubs) measured with an SSB radio draws 2472, which isn't
     * what its driver's timings add up to. Other phones get a typical blanking interval.
     */
    fun defaultLines(device: String, height: Int): Int = if (device == "cubs") 2472 else height + 26

    /** The same Pixel 11 refreshes a little slower than the 120 Hz it reports, and drifts about 0.02% either way. */
    fun defaultRefresh(device: String, reported: Double): Double = if (device == "cubs" && reported in 119.0..121.0) 119.85 else reported

    /** The highest frequency where SSB is worth trying, or null if there is no known limit. The Pixel 11's screen clock jitters, which smears a tone in proportion to the frequency squared. */
    fun ssbLimit(device: String): Double? = if (device == "cubs") 300e3 else null

    /** Leaves a little room below half the line rate, where a signal meets its own mirror image. */
    fun topHz(lineRate: Double) = lineRate * 0.485

    /** Beacon frequencies up to [maxHz]: odd multiples of half the line rate. */
    fun beaconSpots(lineRate: Double, maxHz: Double): List<Double> =
        generateSequence(1) { it + 2 }.map { it * lineRate / 2 }.takeWhile { it <= maxHz }.toList()
}

/** Something that fills one frame of line levels at a time. */
interface FrameSource {
    /** Rate at which [render] wants input samples. */
    val baseRate: Int
    fun render(out: ByteArray, next: () -> Float)
}

/**
 * Finds the panel's true line count using a station of known frequency. It aims a warbling tone at the station
 * while stepping through possible line counts. The tone only lands on the station when the count is right.
 */
class LineSweep(private val stationHz: Double, private val height: Int, private val refresh: Double) : FrameSource {
    override val baseRate = 48000
    private val coarse = (height..height * 23 / 20 step 8).toList()
    @Volatile var fine = false; private set
    @Volatile private var steps = coarse
    private val dwell get() = (refresh * if (fine) 1.2 else 0.8).roundToInt()
    @Volatile private var frame = 0
    private var phase = 0.0
    private var tone = 0.0

    /** Line count being tried right now. */
    val lines: Int get() = linesAt(frame)
    private fun linesAt(f: Int) = steps[(f / dwell) % steps.size]

    /**
     * Call when the listener hears the tone. The first call starts a slow pass around that spot and returns null.
     * The second returns the answer. Allows for about 0.35 s of reaction time.
     */
    fun heard(): Int? {
        val at = linesAt((frame - (refresh * 0.35).toInt()).coerceAtLeast(0))
        if (fine) return at
        steps = (at - 18..at + 18 step 2).filter { it >= height }
        fine = true
        frame = 0
        return null
    }

    override fun render(out: ByteArray, next: () -> Float) {
        val n = linesAt(frame)
        val perLine = stationHz / (n * refresh)
        // Two pitches, so it can't be mistaken for a whistle on the station.
        val pitch = (if ((frame / (refresh / 8)).toInt() % 2 == 0) 700.0 else 950.0) / (n * refresh)
        for (y in 0 until n) {
            val v = 0.5 * (1 + 0.95 * kotlin.math.sin(2 * Math.PI * tone)) * kotlin.math.cos(2 * Math.PI * phase)
            if (y < height) out[y] = (127.5 + 127.5 * v).roundToInt().coerceIn(0, 255).toByte()
            phase = (phase + perLine) % 1.0
            tone = (tone + pitch) % 1.0
        }
        frame++
    }
}

/** The beacon and a transmission on the same screen, one at a time, switched without a break. */
class BeaconAndSend(private val beacon: FrameSource, private val send: FrameSource, sending: Boolean) : FrameSource {
    override val baseRate = send.baseRate
    @Volatile var sending = sending
    override fun render(out: ByteArray, next: () -> Float) = (if (sending) send else beacon).render(out, next)
}

/** Produces one frame of line levels at a time. With no modulator, it draws the beacon. */
class ScreenFrames(private val lines: Int, private val height: Int, private val modulator: Modulator?, refresh: Double) : FrameSource {
    override val baseRate: Int = modulator?.baseRate ?: (lines * refresh).roundToInt()
    private val factor = modulator?.factor ?: 1
    private val buf = FloatArray(factor)
    private var have = 0
    private var used = 0
    private val key = KeyShaper(baseRate)
    private val tone = Nco(700.0, baseRate)
    private var n = 0L

    /** Fills [out] with 0..255 levels. [next] supplies input samples and is ignored by the beacon. */
    override fun render(out: ByteArray, next: () -> Float) {
        for (y in 0 until lines) {
            val v = if (modulator != null) {
                if (used == have) { modulator.at(y, lines, height); modulator.push(next(), buf); have = factor; used = 0 }
                buf[used++]
            } else beacon()
            if (y < height) out[y] = level(v)
        }
    }

    /** Column voltage is close to linear in pixel code, so no gamma correction is wanted. */
    private fun level(v: Float) = (127.5f + 127.5f * v.coerceIn(-1f, 1f)).roundToInt().coerceIn(0, 255).toByte()

    /** Alternate black and white lines, the strongest pattern there is, carrying long-short-short beeps. */
    private fun beacon(): Float {
        tone.next()
        val ms = (n * 1000 / baseRate % 1500).toInt()
        val beep = key.next(ms < 500 || ms in 650..799 || ms in 950..1099)
        val sign = if (n++ % 2 == 0L) 1f else -1f
        return sign * Modulator.BEACON * (1 + Modulator.AM_DEPTH * beep * tone.c)
    }
}

/**
 * A steady whistle for setting the exact line count by ear, with a radio in LSB on [dialHz]. With the right count it is
 * one clean note. Each line of error breaks the wave at every frame, which makes it rough, and moves it off to one
 * side, until the radio can't hear it at all.
 */
class Whistle(private val dialHz: Double, private val height: Int, first: Int, private val refresh: () -> Double) : FrameSource {
    override val baseRate = 48000
    @Volatile var lines = first
    private var phase = 0.0

    override fun render(out: ByteArray, next: () -> Float) {
        val n = lines
        val perLine = (dialHz - PITCH) / (n * refresh())
        for (y in 0 until n) {
            if (y < height) out[y] = (127.5 + 127.5 * kotlin.math.cos(2 * Math.PI * phase)).roundToInt().coerceIn(0, 255).toByte()
            phase = (phase + perLine) % 1.0
        }
    }

    companion object {
        /** The middle of what an SSB radio passes, so a miss of one line is heard as rough and two or more as nothing. */
        const val PITCH = 1500.0

        /** Where to listen in the 160 m band: a place where a miss breaks the wave badly, clear of its mirror image. */
        fun dial(lines: Int, refresh: Double): Double = (181..198).map { it * 10e3 }.minBy { hz ->
            val turn = (hz - PITCH) / (lines * refresh)
            kotlin.math.abs(kotlin.math.abs(turn - Math.rint(turn)) - 0.4)
        }
    }
}

/**
 * The whistle again, stepping through every plausible line count by itself, for a recording to be studied later. It
 * starts with [QUIET] frames of nothing. A steady screen clock gives steady notes, and a wandering one makes them slide.
 */
class WhistleSteps(dialHz: Double, private val height: Int, refresh: Double) : FrameSource {
    override val baseRate = 48000
    private val whistle = Whistle(dialHz, height, FIRST) { refresh }
    private var frame = 0

    override fun render(out: ByteArray, next: () -> Float) {
        val step = (frame++ - QUIET).floorDiv(EACH)
        if (step !in 0..LAST - FIRST) { out.fill(127); return }
        whistle.lines = FIRST + step
        whistle.render(out, next)
    }

    companion object {
        const val QUIET = 120
        const val EACH = 96
        const val FIRST = 2430
        const val LAST = 2480
        const val FRAMES = QUIET + EACH * (LAST - FIRST + 1)
    }
}
