package com.wimwave.dsp

/**
 * Robot 36, a slow-scan television format: a 320 by 240 color picture in 36 seconds. Brightness is pitch, from 1500 Hz
 * for black to 2300 Hz for white. Each line carries its own brightness, and pairs of lines share their color.
 */
object Sstv {
    const val WIDTH = 320
    const val HEIGHT = 240
    private const val VIS = 8

    /** [pixels] is 0xRRGGBB, row by row. */
    fun tones(pixels: IntArray) = ToneList().apply {
        require(pixels.size == WIDTH * HEIGHT)
        // The call that tells a receiver which format is coming.
        add(1900.0, 0.3); add(1200.0, 0.01); add(1900.0, 0.3); add(1200.0, 0.03)
        for (b in 0 until 7) add(if (VIS shr b and 1 == 1) 1100.0 else 1300.0, 0.03)
        add(if (Integer.bitCount(VIS) % 2 == 1) 1100.0 else 1300.0, 0.03)
        add(1200.0, 0.03)
        for (y in 0 until HEIGHT) {
            val even = y % 2 == 0
            add(1200.0, 0.009); add(1500.0, 0.003)
            for (x in 0 until WIDTH) add(pitch(luma(pixels[y * WIDTH + x])), 0.088 / WIDTH)
            add(if (even) 1500.0 else 2300.0, 0.0045); add(1900.0, 0.0015)
            // Color is sent at half the sharpness: red on even lines and blue on odd, averaged over the pair.
            for (x in 0 until WIDTH step 2) {
                val row = y / 2 * 2
                var c = 0.0
                for (k in 0 until 4) c += pixels[(row + k / 2) * WIDTH + x + k % 2].let { if (even) red(it) else blue(it) }
                add(pitch(c / 4), 0.044 / (WIDTH / 2))
            }
        }
        add(1500.0, 0.05)
    }

    private fun pitch(level: Double) = 1500 + 800 * level.coerceIn(0.0, 255.0) / 255
    private fun mix(p: Int, r: Double, g: Double, b: Double) = (r * (p shr 16 and 255) + g * (p shr 8 and 255) + b * (p and 255)) / 256
    private fun luma(p: Int) = 16 + mix(p, 65.738, 129.057, 25.064)
    private fun red(p: Int) = 128 + mix(p, 112.439, -94.154, -18.285)
    private fun blue(p: Int) = 128 + mix(p, -37.945, -74.494, 112.439)
}
