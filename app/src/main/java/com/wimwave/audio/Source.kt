package com.wimwave.audio

import com.wimwave.dsp.ToneList

sealed interface Source {
    data object Mic : Source
    /** 700 Hz and 1900 Hz, the usual two-tone SSB test. */
    data object TwoTone : Source
    data class Clip(val samples: FloatArray) : Source
    data class Text(val text: String, val wpm: Int, val repeat: Boolean) : Source
    data object HandKey : Source
    /** Teletype or a picture, ready made. */
    class Tones(val list: ToneList, val repeat: Boolean = false) : Source
    /** Tone numbers for one WSPR message, sent at the next even minute. */
    data class Whisper(val tones: IntArray) : Source
}
