package com.wimwave.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.wimwave.dsp.KeyShaper
import com.wimwave.dsp.MorsePlayer
import com.wimwave.dsp.TonePlayer
import com.wimwave.dsp.Wspr
import com.wimwave.dsp.WsprPlayer
import kotlin.math.PI
import kotlin.math.sin

/** Input samples for a transmitter that sets its own pace, such as the display. Never blocks. */
class SampleFeed(private val src: Source?, private val rate: Int, private val clock: () -> Long = System::currentTimeMillis) {
    @Volatile var keyDown = false
    private val shaper = KeyShaper(rate)
    private fun player() = (src as? Source.Text)?.let { MorsePlayer(it.text, it.wpm, rate, it.repeat) }
    @Volatile private var morse = player()
    @Volatile private var pos = 0
    private var t = 0

    private val ring = FloatArray(1 shl 14)
    @Volatile private var written = 0L
    private var readAt = -1.0
    @Volatile private var recording = false
    private var thread: Thread? = null

    /** Goes back to the start of a message or file. */
    fun rewind() { morse = player(); pos = 0; tones = null }

    /** The message or picture under way. Made when the first sample is wanted, since that is when WSPR's wait begins. */
    @Volatile var tones: TonePlayer? = null; private set

    val finished: Boolean get() = morse?.finished == true || tones?.finished == true || (src is Source.Recording && pos >= src.clip.size)

    fun next(): Float = when (src) {
        null -> 0f
        Source.Mic -> mic()
        Source.TwoTone -> { t = (t + 1) % rate; (0.15 * (sin(2 * PI * 700 * t / rate) + sin(2 * PI * 1900 * t / rate))).toFloat() }
        is Source.Recording -> if (pos < src.clip.size) src.clip[pos++] else 0f
        is Source.Text -> shaper.next(morse!!.next())
        Source.HandKey -> shaper.next(keyDown)
        is Source.Whisper -> (tones ?: WsprPlayer(src.tones, rate, Wspr.waitMs(clock()) / 1000.0).also { tones = it }).next()
        is Source.Tones -> (tones ?: src.list.player(rate, src.repeat).also { tones = it }).next()
    }

    private fun mic(): Float {
        val w = written
        // Stay about 40 ms behind the mic, and jump back there after an underrun or overrun.
        if (readAt < 0 || w - readAt < 2 || w - readAt > ring.size - 2048) readAt = (w - MIC_RATE * 0.04).coerceAtLeast(0.0)
        if (w < 4) return 0f
        val i = readAt.toLong()
        val a = ring[(i and MASK).toInt()]
        val b = ring[((i + 1) and MASK).toInt()]
        val y = a + (b - a) * (readAt - i).toFloat()
        readAt += MIC_RATE.toDouble() / rate
        return y
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (src != Source.Mic) return
        val min = AudioRecord.getMinBufferSize(MIC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val rec = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(MIC_RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
            .setBufferSizeInBytes(maxOf(min, MIC_RATE / 5 * 4)).build()
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); error("The microphone would not open") }
        recording = true
        rec.startRecording()
        thread = Thread({
            val b = FloatArray(240)
            while (recording) {
                val r = rec.read(b, 0, b.size, AudioRecord.READ_BLOCKING)
                if (r <= 0) break
                var w = written
                for (i in 0 until r) ring[(w++ and MASK).toInt()] = b[i]
                written = w
            }
            runCatching { rec.stop() }
            rec.release()
        }, "screen-mic").also { it.start() }
    }

    fun stop() { recording = false; thread?.join(500); thread = null }

    private companion object { const val MIC_RATE = 48000; const val MASK = (1L shl 14) - 1 }
}
