package com.wimwave.audio

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.channels.FileChannel
import kotlin.math.roundToInt

/** Decoded sound, kept in a file and read as it plays, so a long one doesn't have to fit in memory. */
class Clip(private val sound: ShortBuffer) {
    val size get() = sound.limit()
    operator fun get(i: Int): Float = sound.get(i) / 32768f
}

/** Fills the file behind a [Clip], one sample at a time. */
class ClipWriter(file: File) : Closeable {
    private val out = RandomAccessFile(file, "rw").apply { setLength(0) }
    private val buf = ByteBuffer.allocate(1 shl 16).order(ByteOrder.LITTLE_ENDIAN)
    var size = 0L; private set

    fun add(x: Float) {
        if (!buf.hasRemaining()) flush()
        buf.putShort((x * 32768).roundToInt().coerceIn(-32768, 32767).toShort())
        size++
    }

    private fun flush() { out.write(buf.array(), 0, buf.position()); buf.clear() }

    fun finish(): Clip {
        flush()
        return Clip(out.channel.map(FileChannel.MapMode.READ_ONLY, 0, size * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer())
    }

    override fun close() = out.close()
}
