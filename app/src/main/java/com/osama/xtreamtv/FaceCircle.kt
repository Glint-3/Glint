package com.osama.xtreamtv

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import coil.size.Size
import coil.transform.Transformation

/**
 * Every round picture of a person (cast, crew, the person page, search, names; owner, 27 Nov): the circle is
 * cut from the TOP of a tall portrait, not its middle. TMDB's photos are about 2:3, head and shoulders, with
 * the face in the upper part: a middle square cut the top of the head off and filled the circle with shoulders.
 * A wide or square picture is still cut from its middle.
 */
class FaceCircle : Transformation {

    override val cacheKey: String = "face-circle-1"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val side = minOf(input.width, input.height)
        // Tall: a little below the very top (room above the hair); wide: the middle.
        val left = (input.width - side) / 2f
        val top = if (input.height > input.width) (input.height - side) * TOP_SHARE else (input.height - side) / 2f
        val out = Bitmap.createBitmap(side, side, input.config ?: Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.shader = BitmapShader(input, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setTranslate(-left, -top) })
        }
        Canvas(out).drawCircle(side / 2f, side / 2f, side / 2f, paint)
        return out
    }

    override fun equals(other: Any?) = other is FaceCircle
    override fun hashCode() = cacheKey.hashCode()

    companion object {
        /** How far down the extra height the square starts (0: the very top, 0.5: the middle). */
        const val TOP_SHARE = 0.12f
    }
}
