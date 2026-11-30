package com.osama.xtreamtv

import android.graphics.Bitmap
import coil.size.Size
import coil.transform.Transformation

/**
 * A real soft blur for the pictures behind Settings and the playlists page (30 Nov: the owner saw blocks, "pixelled":
 * a 32 x 18 picture stretched to the whole TV). The picture is read at [w] x [h], blurred three times with a box of
 * [radius] (close to a gaussian, like the mock-up's blur), and the screen then stretches a smooth picture.
 * Android 12's own blur is not on the TVs we have (Android 11), so it is done here, once per picture, off the screen.
 */
class SoftBlur(private val w: Int = 160, private val h: Int = 90, private val radius: Int = 4) : Transformation {
    override val cacheKey: String = "soft-blur-$w-$h-$radius"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val small = Bitmap.createScaledBitmap(input, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        repeat(3) { boxH(px, tmp); boxV(tmp, px) }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        if (small !== input) small.recycle()
        return out
    }

    private fun boxH(src: IntArray, dst: IntArray) {
        val r = radius
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var a = 0; var rr = 0; var g = 0; var b = 0; var n = 0
                for (k in -r..r) {
                    val c = src[row + (x + k).coerceIn(0, w - 1)]
                    a += c ushr 24; rr += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF; n++
                }
                dst[row + x] = ((a / n) shl 24) or ((rr / n) shl 16) or ((g / n) shl 8) or (b / n)
            }
        }
    }

    private fun boxV(src: IntArray, dst: IntArray) {
        val r = radius
        for (x in 0 until w) {
            for (y in 0 until h) {
                var a = 0; var rr = 0; var g = 0; var b = 0; var n = 0
                for (k in -r..r) {
                    val c = src[(y + k).coerceIn(0, h - 1) * w + x]
                    a += c ushr 24; rr += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF; n++
                }
                dst[y * w + x] = ((a / n) shl 24) or ((rr / n) shl 16) or ((g / n) shl 8) or (b / n)
            }
        }
    }
}
