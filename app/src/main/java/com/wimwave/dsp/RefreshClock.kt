package com.wimwave.dsp

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Works out how fast the display really refreshes from the times it gives for each picture. For the
 * first few seconds a phone can report the rate it expects instead of the real one, and then jump to correct itself. So
 * the start is ignored, only intervals close to a whole number of refreshes count, and only recent ones.
 */
class RefreshClock(expected: Double) {
    private val period = 1e9 / expected
    private val spans = DoubleArray(WINDOW)
    private val counts = IntArray(WINDOW)
    private var used = 0L
    private var span = 0.0
    private var count = 0
    private var last = 0L
    private var passed = 0L
    @Volatile var hz: Double? = null; private set

    /** Takes the next picture's time in nanoseconds. Returns how many refreshes have passed since the one before. */
    fun add(time: Long): Int {
        val was = last
        if (was == 0L) { last = time; return 1 }
        val d = (time - was).toDouble()
        val n = (d / period).roundToInt()
        if (n < 1) return 0
        last = time
        passed += n
        if (passed > SETTLING && abs(d - n * period) < period * 0.1) {
            val i = (used++ % WINDOW).toInt()
            span += d - spans[i]; count += n - counts[i]
            spans[i] = d; counts[i] = n
            if (used >= WINDOW / 2) hz = count * 1e9 / span
        }
        return n
    }

    companion object {
        const val WINDOW = 600
        const val SETTLING = 720
    }
}

/**
 * When to ask for a picture to be shown, given the refresh it is meant for. The display holds a picture back until the
 * first refresh after the time asked for. Asking for the refresh itself is a coin toss, because the times it gives are
 * only good to about 50 microseconds, so this asks for halfway through the refresh before.
 */
fun askFor(refreshAt: Long, period: Double): Long = refreshAt - (period / 2).toLong()

/**
 * Chooses which of the coming refreshes each picture is for. The first is about two ahead, which leaves time to draw
 * without holding many pictures in the queue, and the rest keep the same lead so that none is skipped or asked for twice.
 */
class SlotPicker(private val period: Double) {
    private var lead = 0L

    fun pick(now: Long, refreshes: LongArray): Long {
        if (refreshes.isEmpty()) return now + (2 * period).toLong()
        if (lead == 0L) lead = (refreshes.firstOrNull { it - now > 1.6 * period } ?: refreshes.last()) - now
        return refreshes.minBy { abs(it - now - lead) }
    }
}
