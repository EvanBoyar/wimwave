package com.wimwave.audio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import com.wimwave.dsp.Sstv
import kotlin.math.max
import kotlin.math.min

/** Opens a picture at the size it is sent. */
object PictureLoader {
    /** With [whole], black bars make up the shape. Otherwise the middle of the picture fills it. */
    fun load(ctx: Context, uri: Uri, whole: Boolean): Bitmap = fit(open(ctx, uri), whole)

    private fun open(ctx: Context, uri: Uri): Bitmap {
        if (Build.VERSION.SDK_INT >= 28) return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            d.setTargetSampleSize(shrink(info.size.width, info.size.height))
        }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, o) }
        val real = BitmapFactory.Options().apply { inSampleSize = shrink(o.outWidth, o.outHeight) }
        return ctx.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, real) } ?: error("Not a picture")
    }

    /** Opens large photos at a fraction of their size, but no smaller than twice what is sent. */
    private fun shrink(w: Int, h: Int) = Integer.highestOneBit(max(1, min(w / (2 * Sstv.WIDTH), h / (2 * Sstv.HEIGHT))))

    fun fit(src: Bitmap, whole: Boolean): Bitmap {
        val w = Sstv.WIDTH; val h = Sstv.HEIGHT
        val x = w / src.width.toFloat(); val y = h / src.height.toFloat()
        val scale = if (whole) min(x, y) else max(x, y)
        // Halve until close, so fine detail is averaged and not skipped over.
        var small = src
        while (small.width > 1 && small.height > 1 && scale * src.width / small.width < 0.5f) small = Bitmap.createScaledBitmap(small, small.width / 2, small.height / 2, true)
        val dw = src.width * scale; val dh = src.height * scale
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply {
                drawColor(Color.BLACK)
                drawBitmap(small, null, RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
            }
        }
    }

    fun pixels(b: Bitmap) = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
}
