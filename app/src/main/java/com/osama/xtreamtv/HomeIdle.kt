package com.osama.xtreamtv

import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.PowerManager
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.TextViewCompat
import androidx.lifecycle.lifecycleScope
import coil.load
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Home while nobody touches the remote (DESIGN.md: Trailers; owner's idle sequence):
 *
 *  1. After [Prefs.previewDelay] seconds: one muted trailer of the hero's title, in the hero's
 *     picture area. No trailer (or it refuses, or an ad comes first): the picture drifts slowly
 *     instead. One preview per quiet period.
 *  2. After [AMBIENT_AFTER_MS] (and once a trailer has ended): the ambient picture frame, pictures
 *     from the playlist crossfading with the clock. Dimmer, slower and with a drifting clock at night.
 *
 * Any key ends it. On a playing preview OK does what the highlight says; on the picture frame OK opens the
 * title shown. Never with a window or the quick menu open, with the screen off, or when Home is
 * not in front. Weak TVs (Performance) skip the trailer and keep the picture frame.
 */
class HomeIdle(
    private val activity: AppCompatActivity,
    private val trailer: TrailerView,
    private val art: ImageView,
    /** The rows: they step down while a trailer plays, so the trailer is seen whole. */
    private val rows: View,
    /** The dark shade over the hero picture: lighter while a trailer plays. */
    private val shade: View,
    /** The hero's title now, or null. */
    private val heroItem: () -> StreamItem?,
    /** Titles for the picture frame, best first. */
    private val ambientItems: () -> List<StreamItem>,
    /** Something is open over Home (quick menu, a window): nothing starts. */
    private val busy: () -> Boolean,
    private val open: (StreamItem) -> Unit,
) {

    companion object {
        const val AMBIENT_AFTER_MS = 120_000L
        private const val SLIDE_MS = 20_000L
        private const val SLIDE_NIGHT_MS = 40_000L
        /** How long YouTube shows the video's name over its start. */
        private const val OPENING_MS = 4_000L
        /** How far the rows step down during a trailer (the first row's posters still peek). */
        private const val ROWS_DOWN_DP = 96
        /** Past the black bars of a cinema trailer (see TrailerView.play). */
        private const val PREVIEW_ZOOM = 1.33f
        /** Videos tried for one preview before giving up (uploaders who block other apps). */
        private const val PREVIEW_TRIES = 3
        /** The picture's movement when there is no trailer. */
        private const val DRIFT_MS = GlintMotion.DRIFT
        /** The ambient frame's soft arrival, and how long it waits for its first picture at most. */
        private const val FRAME_FADE_MS = GlintMotion.FRAME_IN
        private const val FRAME_WAIT_MS = 4_000L
        /** The words stay readable; the trailer is seen. */
        private const val SHADE_OVER_TRAILER = 0.62f

        /** Debug builds: a YouTube id to preview whatever the hero shows (the trial playlist has no trailers). */
        @Volatile internal var trailerForTests: String? = null
    }

    private val prefs = Prefs(activity)
    private var running = false
    private var previewDone = false
    // i2: each title previews once per visit to the page; a new visit (the page back in front) starts afresh.
    private val previewed = HashSet<String>()
    private var previewing = false
    private var stalled = false
    private var lookup: Job? = null
    private var drift: ObjectAnimator? = null
    private var frame: FrameLayout? = null
    private var slides: List<StreamItem> = emptyList()
    private var slideAt = 0
    private var slideJob: Job? = null
    private var seenKeyAt = 0L

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            step()
            art.postDelayed(this, 1_000)
        }
    }

    fun start() {
        if (running) return
        running = true
        seenKeyAt = GlintIdle.lastKeyAt
        art.postDelayed(tick, 1_000)
    }

    /** Home left the front (another screen, the power button, the screen off): everything stops at once. */
    fun stop() {
        running = false
        art.removeCallbacks(tick)
        endPreview()
        closeFrame()
        previewDone = false
        previewed.clear()
    }

    /**
     * A trailer starts only while the highlight rests on a poster (a card in a row): never on the
     * top bar or a button, where the viewer went to do something else (owner, 21 Nov).
     */
    private fun onPoster(): Boolean {
        var v: android.view.View? = activity.currentFocus
        while (v != null) {
            if (v is androidx.recyclerview.widget.RecyclerView) return true
            v = v.parent as? android.view.View
        }
        return false
    }

    private fun canShow(): Boolean {
        val power = activity.getSystemService(Context.POWER_SERVICE) as PowerManager
        return activity.hasWindowFocus() && power.isInteractive && !busy() && !GlintIdle.asleep
    }

    private fun step() {
        // A key since the last look: a new quiet period (one preview each).
        if (GlintIdle.lastKeyAt != seenKeyAt) {
            seenKeyAt = GlintIdle.lastKeyAt
            previewDone = false
        }
        val quiet = SystemClock.uptimeMillis() - GlintIdle.lastKeyAt
        if (!canShow()) {
            if (previewing || frame != null) { endPreview(); closeFrame() }
            return
        }
        if (frame == null && !previewing && !previewDone && prefs.trailerPreviews && quiet >= prefs.previewDelay * 1000L && onPoster()) startPreview()
        if (frame == null && quiet >= AMBIENT_AFTER_MS && (!previewing || !trailer.isPlaying) && prefs.ambientMode) {
            // A trailer that is on screen plays to its end first; a moving picture is covered.
            if (!previewing) openFrame()
            else if (lookup?.isActive != true) {
                openFrame()
                if (frame != null) trailer.postDelayed({ endPreview() }, FRAME_WAIT_MS + FRAME_FADE_MS) else endPreview()
            }
        }
    }

    /** True when the key was used up here (it must not also act on Home). */
    fun onKey(event: KeyEvent): Boolean {
        val ok = event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER
        if (frame != null) {
            if (event.action == KeyEvent.ACTION_UP) {
                val item = slides.getOrNull(slideAt)
                closeFrame()
                if (ok && item != null) open(item)
            }
            return true
        }
        if (previewing && trailer.isPlaying) {
            // OK does what the highlight says (it opens the title, starts Surprise me): the preview
            // only stops, as for any other key (owner, 21 Nov: OK always does its own job; a trailer
            // with sound is on the title's page).
            if (event.action == KeyEvent.ACTION_DOWN) endPreview()
            return false
        }
        if (previewing && event.action == KeyEvent.ACTION_DOWN) endPreview()
        return false
    }

    // ---- 1. Trailer preview ----

    private fun startPreview() {
        val item = heroItem() ?: run { previewDone = true; return }
        if (!previewed.add("${item.type}:${item.id}")) { previewDone = true; return }
        previewing = true
        previewDone = true
        lookup = activity.lifecycleScope.launch {
            try {
                val ids = if (Look.isLightDevice(activity) || item.type == ContentType.LIVE) emptyList() else trailerIds(item)
                if (!previewing) return@launch
                if (ids.isEmpty()) { driftPicture(); return@launch }
                GlintSound.muted = true
                playPreview(ids, 0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (previewing) driftPicture()
            }
        }
    }

    /**
     * Plays [ids] from [at]. Many uploaders don't allow their video outside YouTube: the next one in
     * the list is tried (up to [PREVIEW_TRIES]) before the picture drifts instead.
     */
    private fun playPreview(ids: List<String>, at: Int) {
        if (!previewing) return
        val id = ids.getOrNull(at)
        if (id == null || at >= PREVIEW_TRIES) { hideTrailer(); driftPicture(); return }
        stalled = false
        trailer.visibility = View.VISIBLE
        trailer.alpha = 0f
        trailer.play(id, muted = true, zoom = PREVIEW_ZOOM, listener = object : TrailerView.Listener {
            override fun onPlaying() {
                // YouTube writes the video's name across the top for its first seconds:
                // the trailer comes into view once that has gone.
                // The wait is real time (a start delay on the animation was shortened by the TV's
                // animation speed, and YouTube's pause sign was still there: owner, 2026-11-15).
                trailer.postDelayed({
                    if (!previewing || !trailer.isPlaying || stalled) return@postDelayed
                    trailer.animate().alpha(1f).setStartDelay(0).setDuration(GlintMotion.PREVIEW_IN).start()
                    // The rows step down to the bottom of the screen: the trailer shows whole
                    // above them (it looked cut with the rows across its lower half).
                    rows.animate().translationY(rowsDown()).setStartDelay(0).setDuration(GlintMotion.PREVIEW_ROWS).start()
                    shade.animate().alpha(SHADE_OVER_TRAILER).setStartDelay(0).setDuration(GlintMotion.PREVIEW_IN).start()
                }, OPENING_MS)
                Diag.log("idle", "trailer preview playing")
            }
            override fun onEnded() = finishPreview()
            // Loading again: the picture shows softly until the trailer moves again.
            override fun onStall() {
                stalled = true
                trailer.animate().cancel()
                trailer.animate().alpha(0f).setStartDelay(0).setDuration(GlintMotion.PREVIEW_OUT).start()
            }
            override fun onResume() {
                stalled = false
                trailer.animate().cancel()
                trailer.animate().alpha(1f).setStartDelay(0).setDuration(GlintMotion.PREVIEW_ROWS).start()
                rows.animate().translationY(rowsDown()).setStartDelay(0).setDuration(GlintMotion.PREVIEW_ROWS).start()
                shade.animate().alpha(SHADE_OVER_TRAILER).setStartDelay(0).setDuration(GlintMotion.PREVIEW_IN).start()
            }
            override fun onFailed(reason: String) {
                Diag.log("idle", "trailer preview ${at + 1} gave up: $reason")
                // Too slow: the TV or the internet can't now; another video won't help.
                if (reason == "slow" || reason == "webview") { hideTrailer(); if (previewing) driftPicture() }
                else playPreview(ids, at + 1)
            }
        })
    }

    /**
     * How far the rows step down for a trailer or the moving picture: [ROWS_DOWN_DP], but never so
     * far that the highlighted row's cards are cut at the bottom of the screen (owner, 2026-11-15:
     * Continue watching cards, taller by their "time left" line, lost their lower edge).
     */
    private fun rowsDown(): Float {
        val most = dp(ROWS_DOWN_DP).toFloat()
        val focused = activity.currentFocus ?: return most
        // The row the highlight is in: the nearest list of cards above it.
        var row: View? = focused
        while (row != null && row !is androidx.recyclerview.widget.RecyclerView) row = row.parent as? View
        // The highlight on a button above the rows (Movies: "Surprise me"): the first row under it is
        // the one that must stay whole (21 Nov: its posters were cut at the bottom of the screen).
        if (row == null) {
            val column = (rows as? ViewGroup)?.getChildAt(0) as? ViewGroup
            var holder: View? = focused
            while (holder != null && holder.parent !== column) holder = holder.parent as? View
            val from = column?.indexOfChild(holder) ?: -1
            if (column != null && from >= 0) row = (from + 1 until column.childCount).map { column.getChildAt(it) }
                .firstOrNull { it is androidx.recyclerview.widget.RecyclerView && it.visibility == View.VISIBLE && it.height > 0 }
        }
        val bottomOf = row ?: focused
        val at = IntArray(2).also { bottomOf.getLocationOnScreen(it) }
        val bottom = at[1] - rows.translationY + bottomOf.height
        val room = activity.resources.displayMetrics.heightPixels - dp(20) - bottom
        hideBelow(row)
        return most.coerceAtMost(room.coerceAtLeast(0f))
    }

    /**
     * While the rows are stepped down, nothing shows under the highlighted row (the next row's
     * title peeked in at the bottom edge: owner, 2026-11-15). [showBelow] brings it back.
     */
    private val hiddenBelow = ArrayList<View>()

    private fun hideBelow(row: View?) {
        val column = (rows as? ViewGroup)?.getChildAt(0) as? ViewGroup ?: return
        val at = column.indexOfChild(row ?: return)
        if (at < 0) return
        for (i in at + 1 until column.childCount) column.getChildAt(i).takeIf { it.visibility == View.VISIBLE }?.let { v ->
            if (v !in hiddenBelow) hiddenBelow.add(v)
            v.animate().alpha(0f).setStartDelay(0).setDuration(GlintMotion.PREVIEW_BELOW).start()
        }
    }

    private fun showBelow() {
        for (v in hiddenBelow) v.animate().alpha(1f).setStartDelay(0).setDuration(GlintMotion.PREVIEW_BELOW).start()
        hiddenBelow.clear()
    }

    /** The title's trailer: TMDB's list first (official trailers first), then the saved link. */
    private suspend fun trailerIds(item: StreamItem): List<String> {
        if (BuildConfig.DEBUG) trailerForTests?.let { return listOfNotNull(TrailerView.youtubeId(it)) }
        val id = item.ratingId ?: item.id
        val ref = if (item.id.startsWith("tmdb:")) "tmdb/x/${item.id.removePrefix("tmdb:")}" else Ratings.refOf(item.type, id)
        val fromTmdb = ref?.takeIf { it.startsWith("tmdb/") }?.let { r ->
            withContext(Dispatchers.IO) { runCatching { Tmdb.trailers(item.type, r.substringAfterLast('/')) }.getOrNull() }
        }.orEmpty()
        return (fromTmdb + listOfNotNull(TrailerView.youtubeId(Ratings.trailer(item.type, id)))).distinct()
    }

    /**
     * No trailer to show: the picture moves instead, like a documentary camera (closer, drifting
     * sideways), and the rows step down as for a trailer, so it is clear something is happening
     * (owner, 2026-11-15). It ends where the frame takes over.
     */
    private fun driftPicture() {
        if (art.drawable == null) return
        HomeHero.stopDrift()   // pp8: the hero's calm drift gives way to this one
        drift?.cancel()
        rows.animate().cancel()
        rows.animate().translationY(rowsDown()).setStartDelay(0).setDuration(GlintMotion.DRIFT_ROWS)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        shade.animate().cancel()
        shade.animate().alpha(SHADE_OVER_TRAILER).setStartDelay(0).setDuration(GlintMotion.DRIFT_SHADE).start()
        val pan = art.width * 0.04f
        drift = ObjectAnimator.ofPropertyValuesHolder(
            art,
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, art.scaleX, 1.12f),
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, art.scaleY, 1.12f),
            android.animation.PropertyValuesHolder.ofFloat(View.TRANSLATION_X, 0f, -pan),
        ).apply {
            duration = DRIFT_MS
            interpolator = android.view.animation.LinearInterpolator()
            start()
        }
    }

    /**
     * The trailer reached its end (owner, 2026-11-15: YouTube's "watch next" showed, the rows jumped
     * up, then the picture frame came). When the frame is due it fades in over the trailer, which
     * stops underneath; otherwise the trailer fades out and the rows rise slowly.
     */
    private fun finishPreview() {
        if (!previewing) return
        // A trailer longer than the quiet time: the frame follows it at once. A shorter one: the
        // frame still waits for its own time (owner, 2026-11-15).
        val quiet = SystemClock.uptimeMillis() - GlintIdle.lastKeyAt
        if (prefs.ambientMode && quiet >= AMBIENT_AFTER_MS - 5_000 && canShow()) {
            openFrame()
            if (frame != null) {
                trailer.postDelayed({ endPreview() }, FRAME_WAIT_MS + FRAME_FADE_MS)
                return
            }
        }
        val soft = 800L
        rows.animate().cancel()
        rows.animate().translationY(0f).setStartDelay(0).setDuration(soft).start()
        showBelow()
        shade.animate().cancel()
        shade.animate().alpha(1f).setStartDelay(0).setDuration(soft).start()
        trailer.animate().cancel()
        trailer.animate().alpha(0f).setStartDelay(0).setDuration(soft).withEndAction { endPreview() }.start()
    }

    private fun hideTrailer() {
        rows.animate().cancel()
        rows.animate().translationY(0f).setStartDelay(0).setDuration(GlintMotion.PREVIEW_END).start()
        showBelow()
        shade.animate().cancel()
        shade.animate().alpha(1f).setStartDelay(0).setDuration(GlintMotion.PREVIEW_END).start()
        trailer.animate().cancel()
        trailer.stop()
        trailer.visibility = View.GONE
        if (frame == null) GlintSound.muted = false
    }

    private fun endPreview() {
        if (!previewing) return
        previewing = false
        lookup?.cancel()
        hideTrailer()
        drift?.cancel()
        drift = null
        art.setTag(R.id.g_skeleton, null)
        ObjectAnimator.ofPropertyValuesHolder(
            art,
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, 1f),
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f),
            android.animation.PropertyValuesHolder.ofFloat(View.TRANSLATION_X, 0f),
        ).apply { duration = GlintMotion.DRIFT_BACK; start() }
    }

    // ---- 2. Ambient picture frame ----

    private fun isNight(): Boolean = Calendar.getInstance().get(Calendar.HOUR_OF_DAY).let { it >= 23 || it < 6 }

    private fun openFrame() {
        // A new mix each time (owner, 2026-11-15: the same pictures every day): every title of the
        // rows it draws from, shuffled, the ones shown lately at the back.
        val recent = recentlyShown()
        slides = ambientItems().filter { it.type != ContentType.LIVE && !it.image.isNullOrBlank() }.distinctBy { it.type.name + it.id }
            .shuffled().sortedBy { if ("${it.type.name}:${it.id}" in recent) 1 else 0 }.take(40)
        if (slides.isEmpty()) return
        val root = activity.findViewById<ViewGroup>(android.R.id.content)
        val f = FrameLayout(activity).apply { setBackgroundColor(0xFF000000.toInt()); alpha = 0f }
        fun picture() = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }.also {
            f.addView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        val a = picture().apply { tag = "a" }
        picture().apply { tag = "b" }
        // Soft shade only where words sit: under the title and in the clock's corner.
        f.addView(View(activity).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xCC000000.toInt(), 0x00000000))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(190), Gravity.BOTTOM))
        f.addView(View(activity).apply {
            // Round and soft, centred on the corner: no edge to see.
            background = GradientDrawable().apply {
                gradientType = GradientDrawable.RADIAL_GRADIENT
                colors = intArrayOf(0xE0000000.toInt(), 0x99000000.toInt(), 0x00000000)
                setGradientCenter(1f, 0f)
                gradientRadius = dp(520).toFloat()
            }
        }, FrameLayout.LayoutParams(dp(560), dp(520), Gravity.TOP or Gravity.END))
        val edge = activity.resources.getDimensionPixelSize(R.dimen.g_edge)
        val words = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        words.addView(TextView(activity).apply { TextViewCompat.setTextAppearance(this, R.style.GText_Label); text = "From your playlist"; setTextColor(0xFFC9CFDA.toInt()) })
        words.addView(TextView(activity).apply { tag = "name"; TextViewCompat.setTextAppearance(this, R.style.GText_Title); setTextColor(0xFFFFFFFF.toInt()); includeFontPadding = false })
        // The title's logo when TMDB has one (owner, 2026-11-14), like the hero; else the name.
        words.addView(ImageView(activity).apply {
            tag = "logo"
            adjustViewBounds = true
            maxHeight = dp(110)
            maxWidth = dp(460)
            scaleType = ImageView.ScaleType.FIT_START
            visibility = View.GONE
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        // The title's scores under it (owner, 2026-11-15), the same chips as on Home.
        words.addView(LinearLayout(activity).apply { tag = "scores"; orientation = LinearLayout.HORIZONTAL },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
        f.addView(words, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { leftMargin = edge; bottomMargin = edge })
        val clock = LinearLayout(activity).apply { tag = "clock"; orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
        clock.addView(TextView(activity).apply { tag = "time"; TextViewCompat.setTextAppearance(this, R.style.GText_Display); setTextColor(0xFFFFFFFF.toInt()); includeFontPadding = false; setShadowLayer(dp(10).toFloat(), 0f, 0f, 0xCC000000.toInt()) })
        clock.addView(TextView(activity).apply { tag = "date"; TextViewCompat.setTextAppearance(this, R.style.GText_Body); setTextColor(0xFFDDE2EA.toInt()); setShadowLayer(dp(8).toFloat(), 0f, 0f, 0xCC000000.toInt()) })
        f.addView(clock, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { rightMargin = edge; topMargin = edge })
        // Night: a veil over everything.
        f.addView(View(activity).apply { tag = "veil"; setBackgroundColor(0xFF000000.toInt()); alpha = 0f },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(f, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // The frame comes in once its first picture is ready: picture, clock and title rise from Home
        // together in one slow fade (owner, 2026-11-15), never black first. A picture that doesn't
        // come still brings the frame in after a few seconds.
        f.postDelayed({ if (frame === f) fadeInFrame(f) }, FRAME_WAIT_MS)
        frame = f
        GlintSound.muted = true
        slideAt = -1
        a.alpha = 0f
        Diag.log("idle", "ambient picture frame, ${slides.size} titles${if (isNight()) ", night" else ""}")
        nextSlide()
    }

    private val advance = Runnable { nextSlide() }
    private var fadingIn = false

    private fun fadeInFrame(f: View) {
        if (fadingIn || f.alpha > 0f) return
        fadingIn = true
        f.animate().alpha(1f).setDuration(FRAME_FADE_MS).setInterpolator(android.view.animation.DecelerateInterpolator(1.5f))
            .withEndAction { fadingIn = false }.start()
    }

    private fun nextSlide() {
        val f = frame ?: return
        slideAt = (slideAt + 1) % slides.size
        val item = slides[slideAt]
        noteShown(item)
        val night = isNight()
        val showOn = f.findViewWithTag<ImageView>(if (slideAt % 2 == 0) "a" else "b")
        val hide = f.findViewWithTag<ImageView>(if (slideAt % 2 == 0) "b" else "a")
        val now = Date()
        f.findViewWithTag<TextView>("time").text = Clock.fmt().format(now)
        f.findViewWithTag<TextView>("date").text = SimpleDateFormat("EEEE d MMMM", Locale.getDefault()).format(now)
        f.findViewWithTag<View>("veil").animate().alpha(if (night) 0.55f else 0f).setDuration(GlintMotion.FRAME_NIGHT).start()
        // Night: the clock moves a little with every picture, so nothing sits in one place for hours.
        f.findViewWithTag<View>("clock").let { c ->
            c.translationX = if (night) -dp((slideAt % 5) * 14).toFloat() else 0f
            c.translationY = if (night) dp((slideAt % 4) * 12).toFloat() else 0f
        }
        slideJob?.cancel()
        slideJob = activity.lifecycleScope.launch {
            val found = TitleArt.art(activity, item)
            if (frame !== f) return@launch
            val wide = found?.backdropUrl
            showOn.load(wide ?: item.image) {
                // Without a wide picture: the poster, tiny and stretched, which blurs it.
                if (wide == null) size(48, 72)
                listener(onSuccess = { _, _ ->
                    if (frame !== f) return@listener
                    showTitle(f, item, found?.logoUrl)
                    val target = if (wide == null) 0.7f else 1f
                    if (f.alpha == 0f && !fadingIn) {
                        // The first picture: it is already in place when the whole frame fades in.
                        showOn.alpha = target
                        hide.alpha = 0f
                        fadeInFrame(f)
                    } else {
                        showOn.animate().alpha(target).setDuration(GlintMotion.FRAME_CROSS).start()
                        hide.animate().alpha(0f).setDuration(GlintMotion.FRAME_CROSS).start()
                    }
                }, onError = { _, _ -> if (frame === f) { f.removeCallbacks(advance); f.postDelayed(advance, 1_500) } })
            }
        }
        f.removeCallbacks(advance)
        f.postDelayed(advance, if (night) SLIDE_NIGHT_MS else SLIDE_MS)
    }

    /** The frame's title: the logo (faded in with the picture) or, without one, the name. */
    private fun showTitle(f: View, item: StreamItem, logoUrl: String?) {
        val name = f.findViewWithTag<TextView>("name")
        val logo = f.findViewWithTag<ImageView>("logo")
        val words = name.parent as View
        words.animate().cancel()
        words.alpha = 0f
        name.text = Versions.shownName(item)
        f.findViewWithTag<LinearLayout>("scores")?.let { row ->
            row.removeAllViews()
            val scores = Ratings.known(item.type, item.ratingId ?: item.id)
            fun add(v: View) = row.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(6) })
            scores?.imdb?.let { add(Glint.imdbChip(activity, it)) }
            scores?.tomatoes?.let { add(Glint.tomatoChip(activity, it)) }
            row.visibility = if (row.childCount > 0) View.VISIBLE else View.GONE
        }
        fun reveal() = words.animate().alpha(1f).setDuration(GlintMotion.FRAME_WORDS).start()
        if (logoUrl == null) {
            logo.visibility = View.GONE
            name.visibility = View.VISIBLE
            reveal()
            return
        }
        logo.load(logoUrl) {
            size(coil.size.Size.ORIGINAL)
            listener(
                onSuccess = { _, _ -> if (frame === f) { logo.visibility = View.VISIBLE; name.visibility = View.GONE; reveal() } },
                onError = { _, _ -> if (frame === f) { logo.visibility = View.GONE; name.visibility = View.VISIBLE; reveal() } },
            )
        }
    }

    private fun ambientStore() = activity.getSharedPreferences("ambient", android.content.Context.MODE_PRIVATE)

    /** The titles the frame showed lately (the last 80), so the next times show others first. */
    private fun recentlyShown(): Set<String> = ambientStore().getString("recent", "")!!.split('|').filter { it.isNotBlank() }.toSet()

    private fun noteShown(item: StreamItem) {
        val key = "${item.type.name}:${item.id}"
        val list = ambientStore().getString("recent", "")!!.split('|').filter { it.isNotBlank() && it != key } + key
        ambientStore().edit().putString("recent", list.takeLast(80).joinToString("|")).apply()
    }

    private fun closeFrame() {
        val f = frame ?: return
        frame = null
        endPreview()
        slideJob?.cancel()
        f.animate().cancel()
        fadingIn = false
        f.removeCallbacks(advance)
        (f.parent as? ViewGroup)?.removeView(f)
        GlintSound.muted = false
    }
}
