package com.osama.xtreamtv

import android.view.View
import androidx.interpolator.view.animation.FastOutSlowInInterpolator

/**
 * The end screen's video sliding into the top-right corner and back (approved picture, owner 23 Nov;
 * the slide chosen over the dip on the TV, 24 Nov).
 * Not focus growth: the whole video shrinks so the end screen shows beside it, so it lives here,
 * outside FocusFx, and scripts/check_focus.py allows this one file.
 */
object VideoCorner {
    /** Into the corner ([small]) over 600 ms, back to full screen over 450 ms; never in one jump. */
    fun move(video: View, small: Boolean, share: Float, edge: Float, top: Float) {
        video.animate().cancel()
        if (small) {
            video.pivotX = video.width.toFloat(); video.pivotY = 0f
            // Slow enough for the eye to follow the picture into the corner (owner, 23 Nov: slower).
            video.animate().scaleX(share).scaleY(share).translationX(-edge).translationY(top)
                .alpha(1f).setDuration(GlintMotion.CORNER_IN).setInterpolator(FastOutSlowInInterpolator()).start()
        } else {
            // A little quicker back: the viewer asked for the video.
            video.animate().scaleX(1f).scaleY(1f).translationX(0f).translationY(0f).alpha(1f)
                .setDuration(GlintMotion.CORNER_OUT).setInterpolator(FastOutSlowInInterpolator()).start()
        }
    }
}
