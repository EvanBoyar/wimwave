package com.wimwave.dsp

import kotlin.math.PI
import kotlin.math.sin

/** Sound made from a list of tones, with an end that is known in advance. */
interface TonePlayer {
    val finished: Boolean
    /** Seconds until the sound starts. */
    val untilStart: Double get() = 0.0
    /** Seconds of sound left. */
    val left: Double
    fun next(): Float
}

/** Tones one after another with no break in the wave. Times are kept as running totals, so rounding never adds up. */
class ToneList {
    private var hz = FloatArray(1024)
    private var ends = DoubleArray(1024)
    var size = 0; private set
    val seconds get() = if (size == 0) 0.0 else ends[size - 1]

    fun add(hertz: Double, seconds: Double) {
        if (size == hz.size) { hz = hz.copyOf(size * 2); ends = ends.copyOf(size * 2) }
        ends[size] = this.seconds + seconds
        hz[size++] = hertz.toFloat()
    }

    fun player(rate: Int, repeat: Boolean = false): TonePlayer = object : TonePlayer {
        private val total = Math.round(seconds * rate)
        @Volatile private var n = 0L
        private var at = 0
        private var phase = 0.0
        override val finished get() = !repeat && n >= total
        override val left get() = (total - n).coerceAtLeast(0).toDouble() / rate
        override fun next(): Float {
            if (n >= total) { if (!repeat || total == 0L) return 0f; n = 0; at = 0 }
            val t = n++ / rate.toDouble()
            while (at < size - 1 && t >= ends[at]) at++
            phase = (phase + hz[at] / rate) % 1.0
            return (0.3 * sin(2 * PI * phase)).toFloat()
        }
    }
}
