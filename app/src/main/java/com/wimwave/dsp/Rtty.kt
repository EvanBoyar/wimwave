package com.wimwave.dsp

/** Radioteletype: five-bit letters at 45.45 baud, as two tones 170 Hz apart. Mark is the lower one, as hams use it in LSB. */
object Rtty {
    const val MARK = 2125.0
    const val SPACE = 2295.0
    const val BIT = 0.022

    // US teletype code. Position in each string is the five-bit code. Zero is a code with nothing to print.
    private const val LETTERS = "\u0000E\nA SIU\rDRJNFCKTZLWHYPQOBG\u0000MXV\u0000"
    private const val FIGURES = "\u00003\n- \u000087\r$4',!:(5\")2#6019?&\u0000./;\u0000"
    private const val TO_FIGURES = 27
    private const val TO_LETTERS = 31

    /** What will be printed at the far end: capitals, with anything the code has no letter for left out. */
    fun clean(text: String): String = text.uppercase()
        .map { when (it) { '\u2018', '\u2019' -> '\''; '\u201C', '\u201D' -> '"'; '\u2013', '\u2014' -> '-'; '\t' -> ' '; else -> it } }
        .filter { it == '\n' || it == ' ' || it != '\r' && it.code != 0 && (it in LETTERS || it in FIGURES) }.joinToString("").trim()

    /** Five-bit codes, with the shifts between letters and figures filled in. */
    fun codes(text: String): IntArray {
        val out = ArrayList<Int>()
        fun newLine() { out += LETTERS.indexOf('\r'); out += LETTERS.indexOf('\n') }
        // Start on a fresh line, and give the far end something to lock on to.
        repeat(3) { out += TO_LETTERS }
        newLine()
        // Null means the far end could be on either set. Many receivers go back to letters after a space.
        var figures: Boolean? = false
        for (c in clean(text)) {
            if (c == '\n') { newLine(); continue }
            if (c == ' ') {
                out += LETTERS.indexOf(' ')
                if (figures == true) figures = null
                continue
            }
            val wantsFigures = c !in LETTERS
            if (wantsFigures != figures) { out += if (wantsFigures) TO_FIGURES else TO_LETTERS; figures = wantsFigures }
            out += (if (wantsFigures) FIGURES else LETTERS).indexOf(c)
        }
        if (figures != false) out += TO_LETTERS
        newLine()
        return out.toIntArray()
    }

    fun tones(text: String) = ToneList().apply {
        add(MARK, 0.6)
        for (code in codes(text)) {
            add(SPACE, BIT)
            for (b in 0 until 5) add(if (code shr b and 1 == 1) MARK else SPACE, BIT)
            add(MARK, 1.5 * BIT)
        }
        add(MARK, 0.4)
    }
}
