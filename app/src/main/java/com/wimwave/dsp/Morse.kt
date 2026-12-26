package com.wimwave.dsp

import kotlin.math.PI
import kotlin.math.cos

object Morse {
    private val code = mapOf(
        'A' to ".-", 'B' to "-...", 'C' to "-.-.", 'D' to "-..", 'E' to ".", 'F' to "..-.", 'G' to "--.",
        'H' to "....", 'I' to "..", 'J' to ".---", 'K' to "-.-", 'L' to ".-..", 'M' to "--", 'N' to "-.",
        'O' to "---", 'P' to ".--.", 'Q' to "--.-", 'R' to ".-.", 'S' to "...", 'T' to "-", 'U' to "..-",
        'V' to "...-", 'W' to ".--", 'X' to "-..-", 'Y' to "-.--", 'Z' to "--..",
        '0' to "-----", '1' to ".----", '2' to "..---", '3' to "...--", '4' to "....-", '5' to ".....",
        '6' to "-....", '7' to "--...", '8' to "---..", '9' to "----.",
        '.' to ".-.-.-", ',' to "--..--", '?' to "..--..", '/' to "-..-.", '=' to "-...-", '+' to ".-.-.",
        '-' to "-....-", '@' to ".--.-.", ':' to "---...", '\'' to ".----.", '"' to ".-..-.",
        '(' to "-.--.", ')' to "-.--.-", '!' to "-.-.--",
    )

    /** Key timing in dot units: positive is key down, negative is key up. */
    fun units(text: String): IntArray {
        val out = ArrayList<Int>()
        val words = text.uppercase().split(Regex("\\s+")).map { w -> w.filter { it in code } }.filter { it.isNotEmpty() }
        words.forEachIndexed { wi, w ->
            if (wi > 0) out += -7
            w.forEachIndexed { ci, c ->
                if (ci > 0) out += -3
                code.getValue(c).forEachIndexed { i, e ->
                    if (i > 0) out += -1
                    out += if (e == '.') 1 else 3
                }
            }
        }
        return out.toIntArray()
    }
}

/** Plays Morse text as an on/off key. */
class MorsePlayer(text: String, wpm: Int, rate: Int, private val repeat: Boolean) {
    private val dot = (1.2 / wpm * rate).toInt()
    private val units = Morse.units(text)
    private var idx = 0
    private var left = if (units.isEmpty()) 0 else units[0] * dot
    private var tail = 0
    var finished = units.isEmpty(); private set

    fun next(): Boolean {
        if (finished) return false
        if (tail > 0) {
            if (--tail == 0) { if (repeat) { idx = 0; left = units[0] * dot } else finished = true }
            return false
        }
        val on = left > 0
        if (on) left-- else left++
        if (left == 0) {
            if (++idx < units.size) left = units[idx] * dot
            else tail = dot * if (repeat) 14 else 7
        }
        return on
    }
}

/** Raised-cosine keying, so CW doesn't click. */
class KeyShaper(rate: Int, riseSec: Double = 0.005) {
    private val step = (1.0 / (riseSec * rate)).toFloat()
    private var x = 0f
    fun next(down: Boolean): Float {
        x = if (down) minOf(1f, x + step) else maxOf(0f, x - step)
        return 0.5f - 0.5f * cos(PI.toFloat() * x)
    }
}
