package com.osama.xtreamtv

import android.content.Context
import android.util.AttributeSet
import android.view.View

/**
 * The waiting sign on video (design rule b12, 29 Nov: loading shapes, never a round spinner): our sparkle,
 * breathing softly while it is shown. Still on weak TVs (simpler motion).
 */
class GlintPulse @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : androidx.appcompat.widget.AppCompatImageView(context, attrs) {
    private var pulse: android.animation.ObjectAnimator? = null

    init {
        setImageResource(R.drawable.ic_g_sparkle)
        setColorFilter(0xFFFFFFFF.toInt())
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isShown) start() else stop()
    }

    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }

    private fun start() {
        if (pulse != null) return
        if (Look.isLightDevice(context)) { alpha = 0.85f; return }
        pulse = android.animation.ObjectAnimator.ofPropertyValuesHolder(this,
            android.animation.PropertyValuesHolder.ofFloat(View.ALPHA, 0.35f, 1f),
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 0.86f, 1f),
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.86f, 1f)).apply {
            duration = GlintMotion.SPARKLE_BREATH
            repeatMode = android.animation.ValueAnimator.REVERSE
            repeatCount = android.animation.ValueAnimator.INFINITE
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            start()
        }
    }

    private fun stop() { pulse?.cancel(); pulse = null }
}
