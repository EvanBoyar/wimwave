package com.wimwave.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder

/** Records the mic into memory, for the frequency measurement. Nothing is saved. */
class MicTap(am: AudioManager, seconds: Int) {
    private val buf = FloatArray(RATE * seconds)
    @Volatile private var size = 0
    @Volatile private var running = true
    private val thread: Thread

    init {
        val source = if (am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true")
            MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
        @SuppressLint("MissingPermission")
        val rec = AudioRecord.Builder().setAudioSource(source)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
            .setBufferSizeInBytes(RATE * 2).build()
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); error("The microphone would not open.") }
        rec.startRecording()
        thread = Thread({
            while (running && size < buf.size) {
                val r = rec.read(buf, size, minOf(960, buf.size - size), AudioRecord.READ_BLOCKING)
                if (r <= 0) break
                size += r
            }
            runCatching { rec.stop() }
            rec.release()
        }, "mic-tap").also { it.start() }
    }

    val seconds: Double get() = size.toDouble() / RATE
    fun copy(): FloatArray = buf.copyOf(size)
    fun stop() { running = false; thread.join(500) }

    companion object { const val RATE = 48000 }
}
