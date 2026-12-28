package com.wimwave.audio

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/** Writes sound as a 16-bit WAV file, with [notes] in a chunk of its own that players skip over. */
object Wav {
    const val NOTES = "wimw"

    fun write(to: File, samples: FloatArray, rate: Int, notes: String) {
        val text = notes.toByteArray().let { if (it.size % 2 == 0) it else it + ' '.code.toByte() }
        val sound = samples.size * 2
        val b = ByteBuffer.allocate(44 + sound + 8 + text.size).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(t: String) = b.put(t.toByteArray())
        tag("RIFF"); b.putInt(b.capacity() - 8); tag("WAVE")
        tag("fmt "); b.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        tag("data"); b.putInt(sound)
        // Brought up to full level, since a phone's mic often records quietly.
        val gain = 32000 / samples.maxOf { abs(it) }.coerceAtLeast(1e-4f)
        for (x in samples) b.putShort((x * gain).roundToInt().coerceIn(-32768, 32767).toShort())
        tag(NOTES); b.putInt(text.size); b.put(text)
        to.parentFile?.mkdirs()
        to.writeBytes(b.array())
    }
}
