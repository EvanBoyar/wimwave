package com.wimwave.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

/** Decodes an audio file to mono float at the requested rate, up to [maxSeconds]. */
object ClipLoader {
    fun load(ctx: Context, uri: Uri, rate: Int, maxSeconds: Int = 180): FloatArray {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(ctx, uri, null)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("No audio track in that file")
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            var srcRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var enc = AudioFormat.ENCODING_PCM_16BIT
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0)
            codec.start()

            val out = FloatArray(rate * maxSeconds)
            var n = 0
            var pos = 0.0        // position of the next output sample, in source samples since prev
            var prev = 0f
            fun push(s: Float) {
                val step = srcRate.toDouble() / rate
                while (pos < 1.0 && n < out.size) { out[n++] = prev + (s - prev) * pos.toFloat(); pos += step }
                pos -= 1.0
                prev = s
            }

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (n < out.size) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(5000)
                    if (i >= 0) {
                        val size = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true
                        } else { codec.queueInputBuffer(i, 0, size, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 5000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = codec.outputFormat
                    srcRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) enc = f.getInteger(MediaFormat.KEY_PCM_ENCODING)
                } else if (o >= 0) {
                    val b = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                    b.position(info.offset); b.limit(info.offset + info.size)
                    val isFloat = enc == AudioFormat.ENCODING_PCM_FLOAT
                    val frame = ch * if (isFloat) 4 else 2
                    while (b.remaining() >= frame) {
                        var s = 0f
                        repeat(ch) { s += if (isFloat) b.float else b.short / 32768f }
                        push(s / ch)
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            check(n > rate / 10) { "That file has no usable audio" }
            return out.copyOf(n)
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            ex.release()
        }
    }
}
