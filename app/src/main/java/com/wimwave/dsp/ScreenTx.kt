package com.wimwave.dsp

import kotlin.math.roundToInt

/**
 * The display as a transmitter. A panel writes one line at a time, and every column wire in it swings to the
 * new line's level at once. A picture made of plain horizontal lines is therefore a waveform, sent at one
 * sample per line, and it radiates at the wanted frequency and its images around each multiple of the line rate.
 */
object ScreenTiming {
    /**
     * Lines per frame including the blank ones. The Pixel 11 (cubs) has two panels in Google's kernel source:
     * 2424 + 8 + 2 + 16 = 2450 and 2424 + 12 + 4 + 15 = 2455. Other phones get a typical blanking interval.
     */
    fun defaultLines(device: String, height: Int): Int = if (device == "cubs") 2450 else height + 26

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
    /**
     * Whether the right half of the screen should mirror the left, bright for dark. Driven all together, the currents
     * in the panel run up the screen and straight back beneath it, and from a distance they cancel. Driven in
     * opposition, they have to cross from one half to the other, which makes a loop that reaches further.
     */
    val halves: Boolean get() = false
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
class BeaconAndSend(private val beacon: FrameSource, private val send: FrameSource, sending: Boolean, override val halves: Boolean = false) : FrameSource {
    override val baseRate = send.baseRate
    @Volatile var sending = sending
    override fun render(out: ByteArray, next: () -> Float) = (if (sending) send else beacon).render(out, next)
}

/**
 * Plays the beacon with the screen whole and then in halves, over and over, so the two can be compared by ear: one
 * beep or two to say which it is, then a steady tone to listen for.
 */
class LayoutTest(private val lines: Int, private val height: Int, private val refresh: Double) : FrameSource {
    override val baseRate = (lines * refresh).roundToInt()
    private val turn = (refresh * TURN_MS / 1000).roundToInt()
    private var frame = 0
    @Volatile override var halves = false; private set
    private val key = KeyShaper(baseRate)
    private val tone = Nco(700.0, baseRate)
    private var n = 0L

    override fun render(out: ByteArray, next: () -> Float) {
        val at = frame % turn
        halves = frame++ / turn % 2 == 1
        for (y in 0 until lines) {
            tone.next()
            val ms = ((at + y / lines.toDouble()) * 1000 / refresh).toInt()
            val beep = key.next(ms % 300 < 150 && ms / 300 < (if (halves) 2 else 1) || ms in 900 until 2700)
            val v = (if (n++ % 2 == 0L) 1 else -1) * Modulator.BEACON * (1 + Modulator.AM_DEPTH * beep * tone.c)
            if (y < height) out[y] = (127.5 + 127.5 * v).roundToInt().coerceIn(0, 255).toByte()
        }
    }

    companion object { const val TURN_MS = 3200 }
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
