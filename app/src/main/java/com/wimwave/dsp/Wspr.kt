package com.wimwave.dsp

import kotlin.math.PI
import kotlin.math.sin

/**
 * WSPR: a callsign, a four-character grid square and a power, sent as 162 very slow tones over 110.6 seconds, starting
 * one second into an even minute. The tones are spread around 1500 Hz above the receiver's dial.
 */
object Wspr {
    const val SYMBOLS = 162
    const val SYMBOL_SECONDS = 8192.0 / 12000
    const val SPACING = 12000.0 / 8192
    const val CENTRE = 1500.0
    /** The lowest power a WSPR message can state: 0 dBm, or 1 mW. A screen puts out far less. */
    private const val POWER_DBM = 0

    private const val CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ "
    private const val SYNC = "110000001000111000100101111000000010010100000010110011010001101000011010101010010010110001101010001000001001001110110011010001110000010100110000000110101100011000"
    private val CALL = Regex("[A-Z0-9]?[A-Z0-9][0-9][A-Z]{0,3}")
    private val GRID = Regex("[A-R]{2}[0-9]{2}([A-X]{2})?")

    fun callOk(call: String) = CALL.matches(call.trim().uppercase()) && call.any { it.isLetter() }
    fun gridOk(grid: String) = GRID.matches(grid.trim().uppercase())

    /** The 162 tone numbers, 0 to 3. */
    fun encode(call: String, grid: String): IntArray {
        require(callOk(call) && gridOk(grid))
        // The third character is always the call's digit, so short prefixes get a leading space.
        var c = call.trim().uppercase()
        if (c.length < 3 || !c[2].isDigit()) c = " $c"
        val v = c.padEnd(6).map { CHARS.indexOf(it).toLong() }
        val n = (((((v[0] * 36 + v[1]) * 10 + v[2]) * 27 + v[3] - 10) * 27 + v[4] - 10) * 27) + v[5] - 10
        val g = grid.trim().uppercase()
        val place = (179 - 10 * (g[0] - 'A') - (g[2] - '0')) * 180L + 10 * (g[1] - 'A') + (g[3] - '0')
        val message = (n shl 22) or (place * 128 + POWER_DBM + 64)        // 50 bits

        val coded = IntArray(SYMBOLS)
        var reg = 0
        for (i in 0 until SYMBOLS / 2) {
            reg = (reg shl 1) or (if (i < 50) (message shr (49 - i) and 1).toInt() else 0)
            coded[2 * i] = Integer.bitCount(reg and 0xF2D05351.toInt()) and 1
            coded[2 * i + 1] = Integer.bitCount(reg and 0xE4613C47.toInt()) and 1
        }
        // Neighbouring bits are spread across the message, so a fade can't wipe out a run of them.
        val out = IntArray(SYMBOLS) { SYNC[it] - '0' }
        var p = 0
        for (i in 0 until 256) {
            val j = Integer.reverse(i) ushr 24
            if (j < SYMBOLS) out[j] += 2 * coded[p++]
        }
        return out
    }

    /** Milliseconds from [now] (Unix time) until the next chance to start, leaving a few seconds to get ready. */
    fun waitMs(now: Long): Long = (120_000 - (now - 1000).mod(120_000L)).let { if (it < READY_MS) it + 120_000 else it }
    private const val READY_MS = 4000
}

/** Plays one WSPR message: silence for [waitSeconds], then the tones. */
class WsprPlayer(private val tones: IntArray, private val rate: Int, waitSeconds: Double) : TonePlayer {
    private val wait = Math.round(waitSeconds * rate)
    private val total = wait + Math.round(Wspr.SYMBOLS * Wspr.SYMBOL_SECONDS * rate)
    @Volatile private var n = 0L
    private var phase = 0.0

    override val finished get() = n >= total
    /** Seconds until the tones start, or zero once they have. */
    override val untilStart: Double get() = ((wait - n).coerceAtLeast(0)).toDouble() / rate
    /** Seconds of tones left. */
    override val left: Double get() = (total - n).coerceAtLeast(0).toDouble() / rate - untilStart

    override fun next(): Float {
        val at = n++ - wait
        if (at < 0) return 0f
        val k = (at / (Wspr.SYMBOL_SECONDS * rate)).toInt()
        if (k >= Wspr.SYMBOLS) return 0f
        phase = (phase + (Wspr.CENTRE + (tones[k] - 1.5) * Wspr.SPACING) / rate) % 1.0
        return (0.3 * sin(2 * PI * phase)).toFloat()
    }
}
