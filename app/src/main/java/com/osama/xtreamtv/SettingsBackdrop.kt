package com.osama.xtreamtv

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import coil.load
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The background of Settings and of every page opened from it (owner, 27 Nov: "any page inside Settings shall follow
 * the Settings background"): only the colours of a film's wide picture as a soft wash (read tiny, drawn large), a fade
 * that keeps the left and the bottom dark, and Glint's dim glow. The film watched last, else one a day from the
 * playlist; a bright picture is laid on more lightly. On a weak TV (Performance Light) the glow alone.
 */
object SettingsBackdrop {

    /** Puts the three layers at the back of [root] (a page's outer frame) and starts the picture. */
    /** [strength]: the playlists page shows the picture more (30 Nov: almost invisible on the TV); [sideFade]: Settings' side fade. */
    fun attach(a: AppCompatActivity, root: FrameLayout, strength: Float = 1f, sideFade: Boolean = true) {
        val img = ImageView(a).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val fade = View(a).apply { setBackgroundResource(R.drawable.bg_g_settings_fade); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val glow = View(a).apply { setBackgroundResource(R.drawable.bg_g_settings_glow); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val all = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        // pp9 (TV, 9 Dec): the picture, the fade and the glow are each the whole screen, all laid on again at every
        // frame (the TV's graphics took 20-30 ms a frame on Settings, a third of the frames late). Together in one
        // layer they are drawn once and laid on as one picture; the layer is drawn again only when they change.
        val back = FrameLayout(a).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            isFocusable = false
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
        }
        root.addView(back, 0, all)
        back.addView(img, FrameLayout.LayoutParams(all))
        // The playlists page: the mock-up's shade, dark at the bottom where the pills sit, lighter in the middle.
        val shade = View(a).apply {
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xEB07080B.toInt(), 0x4007080B, 0x7307080B))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        back.addView(if (sideFade) fade else shade, FrameLayout.LayoutParams(all))
        back.addView(glow, FrameLayout.LayoutParams(all))
        if (Look.isLightDevice(a)) return
        a.lifecycleScope.launch {
            val url = withContext(Dispatchers.IO) { pick(a) } ?: return@launch
            img.load(url) {
                // Read small and drawn large: a soft blur, never a film you can make out (owner, 27 Nov), but enough
                // shape to be seen as a picture (owner, 28 Nov: on the TV it was almost invisible).
                // 30 Nov: blurred for real (SoftBlur), not stretched from 32 x 18 (the owner saw blocks).
                size(320, 180)
                transformations(SoftBlur())
                crossfade(false)
                allowHardware(false)
                listener(onSuccess = { _, result ->
                    // How bright the picture is (0 dark to 1 white): a bright one is laid on more lightly.
                    val bmp = (result.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                    var light = 0.3f
                    if (bmp != null) {
                        var sum = 0f; var n = 0
                        for (x in 0 until bmp.width) for (y in 0 until bmp.height) {
                            val c = bmp.getPixel(x, y)
                            sum += (0.2126f * android.graphics.Color.red(c) + 0.7152f * android.graphics.Color.green(c) + 0.0722f * android.graphics.Color.blue(c)) / 255f
                            n++
                        }
                        if (n > 0) light = sum / n
                    }
                    // Dark films more (Breaking Bad vanished at 0.35 on the TV), bright ones less.
                    img.animate().alpha(((0.55f - (light - 0.2f).coerceAtLeast(0f) * 0.7f).coerceIn(0.26f, 0.55f) * strength).coerceAtMost(0.85f)).setDuration(GlintMotion.SETTINGS_BACKDROP_IN).start()
                })
            }
        }
    }

    /** The wide picture: the film or series watched last, else one a day from the titles opened and the playlist. */
    private fun pick(a: AppCompatActivity): String? {
        val prefs = Prefs(a)
        val last = (prefs.continueWatching(ContentType.MOVIE) + prefs.continueWatching(ContentType.SERIES)).maxByOrNull { it.updated }
        last?.let { e ->
            TitleArt.knownArt(a, StreamItem(e.type, e.seriesId ?: e.id, e.title, e.image, null, e.ext, null, null, ratingId = e.seriesId ?: e.id))?.backdropUrl
        }?.let { return it }
        val pool = (prefs.searchViewed() + Session.streamCache["MOVIE:__all__"].orEmpty().take(400) + Session.streamCache["SERIES:__all__"].orEmpty().take(200))
            .filter { it.type != ContentType.LIVE }.distinctBy { "${it.type}:${it.id}" }
        val found = ArrayList<String>()
        for (item in pool) {
            TitleArt.knownArt(a, item)?.backdropUrl?.let { found += it }
            if (found.size >= 12) break
        }
        return found.getOrNull(((System.currentTimeMillis() / 86_400_000L) % found.size.coerceAtLeast(1)).toInt())
    }
}
