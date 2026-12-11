package com.osama.xtreamtv

import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import coil.dispose
import coil.load
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Home's hero: the top of the screen shows the title the highlight is on. Its picture fills the
 * top and fades into the page; beside it the reason it is there, its logo (or name), chips, two
 * lines of story and its buttons.
 *
 * It follows the highlight after a short rest ([REST_MS]), so walking along a row doesn't load a
 * picture for every poster passed. Its height never changes with what it shows (DESIGN.md: a
 * steady hero), only between its two states: full, and compact once the highlight is deeper in
 * the rows.
 */
class HomeHero(
    private val activity: AppCompatActivity,
    /** The main button was pressed for this title. */
    private val onMain: (StreamItem) -> Unit,
    private val onDetails: (StreamItem) -> Unit,
    /** Favourite was toggled: true = added. */
    private val onFavourite: (StreamItem) -> Boolean,
    private val isFavourite: (StreamItem) -> Boolean,
) {

    /** What the hero shows for one title. */
    class Content(
        val item: StreamItem,
        /** The small line above the name: "Continue watching", "Because you watched Dune"… */
        val reason: String?,
        val mainLabel: String,
        val mainSymbol: Int = R.drawable.ic_g_play_fill,
        val details: Boolean = true,
        val favourite: Boolean = true,
    )

    companion object {
        /**
         * pp8 (to try on the TV, kept only if smooth): with Settings > Look > Moving backdrop on, Home's picture
         * grows very slowly and back, like a calm camera. One at a time; the idle preview stops it for its own drift.
         */
        private var drift: android.animation.ObjectAnimator? = null
        fun stopDrift() { drift?.cancel(); drift = null }

        /** Copies whose quality the provider was asked for while the app runs (asked once each). */
        private val qualityAsked: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())
        /** The hero rests this long on a film before its copies' quality is asked from the provider. */
        const val QUALITY_ASK_AFTER_MS = 700L
        /** At most this many copies are asked about for one film. */
        const val QUALITY_ASK_MAX = 4

        /** How long the highlight rests on a poster before the hero follows it. */
        const val REST_MS = 400L

        /**
         * Smoothness (TV, 4 Dec): with the hero still, 0.6% of frames were late moving along a row; with it changing
         * after each move, 12.7%. Owner approved 4 Dec: rest 400 ms (was 250) and [dip], one picture at a time
         * (old fades out, new fades in) instead of blending two big pictures. Test builds can still change both with
         * the SHADE broadcast.
         */
        @Volatile var restMs = REST_MS
        @Volatile var dip = true

        /**
         * Logos and wide pictures already shown or prepared, kept in memory so going back to a
         * title shows them at once (owner, 2026-11-14: each logo loaded again every time, the
         * name showing first). Small: logos are w500, pictures kept as 16-bit and only a few.
         */
        private val logos = android.util.LruCache<String, android.graphics.drawable.Drawable>(18)
        private val pictures = android.util.LruCache<String, android.graphics.drawable.Drawable>(7)

        /** The TV is short of memory: let them go (they come back from the disk cache). */
        fun trim() { logos.evictAll(); pictures.evictAll(); handoff = null }

        /**
         * Home's picture of the title being opened (t16), handed to the title page so its hero has
         * it at once (TV build 221: the page waited about 0.36 s for the same picture to load again,
         * with Home's still picture standing frozen over it).
         */
        private var handoff: Pair<String, android.graphics.drawable.Drawable>? = null
        private fun keyOf(item: StreamItem) = "${item.type}:${item.id}"

        /**
         * One fade for every change of picture (owner, 2026-11-14: a picture already in memory
         * swapped at once, a new one came through the blurred poster, so each move felt different).
         */
        private const val FADE_MS = GlintMotion.HERO_FADE.toInt()

        /** The words leaving, and coming in. */
        private const val TEXT_OUT_MS = GlintMotion.HERO_WORDS_OUT
        private const val TEXT_IN_MS = FADE_MS.toLong()
        /** Animation 1: each block of words arrives in 340 ms, 50 ms after the one above it. */
        private const val WORDS_IN_MS = GlintMotion.HERO_WORDS_IN
        private const val WORDS_STEP_MS = GlintMotion.HERO_WORDS_STEP
        /** Arrivals land softly (the curve every Glint arrival uses: cubic 0.2, 0, 0, 1). */
        private val ARRIVE = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)

        /** The sharp picture arriving after its title is shown: a slow, quiet glide over the blurred poster. */
        private const val GLIDE_MS = GlintMotion.HERO_GLIDE.toInt()

        /** How long the words, ready, wait for the picture so the two fade in together. */
        private const val TOGETHER_WAIT_MS = 180L

        /** How long the picture on screen waits for the new title's sharp one before its poster stands in. */
        private const val LATE_MS = 900L

        /** How long the name waits for a logo known to exist before it shows in text instead. */
        private const val LOGO_WAIT_MS = 700L
    }

    private var prepareJob: Job? = null

    /**
     * Prepares the hero for the next titles along the row, once the highlight has rested a moment:
     * finds their logo and wide picture (asking TMDB once per title, remembered), loads the logos
     * into memory and the next two pictures into the disk cache. Only a few at a time, so the
     * posters on screen always load first (2026-11-14: preparing every row at once held them back).
     */
    fun prepare(items: List<StreamItem>, behind: StreamItem? = null, near: List<StreamItem> = emptyList()) {
        val list = items.filter { it.type != ContentType.LIVE }.distinctBy { "${it.type}:${it.id}" }.take(6)
        // [near]: the title straight below and the one straight above (owner, 5 Dec): Down or Up finds its big picture ready too.
        val close = if (!nearOn) emptyList() else near.filter { it.type != ContentType.LIVE }.take(2)
        if (list.isEmpty() && close.isEmpty()) return
        prepareJob?.cancel()
        prepareJob = activity.lifecycleScope.launch {
            kotlinx.coroutines.delay(250)
            val loader = coil.Coil.imageLoader(activity)
            // The title just left first (going back is then instant too), then the ones ahead.
            val order = (close + listOfNotNull(behind?.takeIf { it.type != ContentType.LIVE }) + list).distinctBy { "${it.type}:${it.id}" }
            for ((n, item) in order.withIndex()) {
                val found = TitleArt.art(activity, item) ?: continue
                found.logoUrl?.takeIf { logos.get(it) == null }?.let { url ->
                    loader.enqueue(coil.request.ImageRequest.Builder(activity).data(url).size(coil.size.Size.ORIGINAL)
                        .target(onSuccess = { d ->
                            // The title shown waits for this very logo: in it comes.
                            logoIn(url, d) { shown?.let { c -> if (c.item.id == item.id && c.item.type == item.type && logo.visibility != View.VISIBLE) showLogo(d, c) } }
                        }).build())
                }
                // The nearest pictures ready in memory, at the hero's own size: moving to them is
                // then instant and the words and picture fade in together every time (owner,
                // 2026-11-14: sometimes fast, sometimes slow, from memory or from storage).
                if (n < 3 + close.size && art.width > 0) found.backdropUrl?.takeIf { pictures.get(it) == null }?.let { url ->
                    loader.enqueue(coil.request.ImageRequest.Builder(activity).data(url).allowRgb565(true)
                        // Kept at the picture's own size (1280 wide from TMDB), not blown up to the
                        // screen's: the same look, less than half the memory for each one.
                        .size(art.width, art.height).precision(coil.size.Precision.INEXACT)
                        .target(onSuccess = { d -> pictures.put(url, d) }).build())
                }
            }
        }
    }

    /** The hero shows its title complete: picture and logo in, or nothing more to wait for. */
    val settled: Boolean get() = shown != null && logoSettled && pictureSettled
    /** Test builds' speed line: which half of [settled] is in. */
    val logoIn: Boolean get() = shown != null && logoSettled
    val pictureIn: Boolean get() = shown != null && pictureSettled

    /** The languages chip of the title shown ("English · Arabic dubbed"), once its copies are known. */
    private var languages: String? = null

    /**
     * The best picture quality among the title's copies ("4K", "1080p", "720p", "CAM"), once they are
     * known. Names on cards are cleaned of quality words (owner, 2026-11-16: "I can't know if this
     * movie is good quality or bad; if it is CAM it is not worth seeing"), so the hero says it.
     */
    private var quality: String? = null

    private var logoSettled = false
    private var pictureSettled = false

    private val art: ImageView = activity.findViewById(R.id.hero_art)
    private val shade: View = activity.findViewById(R.id.hero_shade)
    private var shadeLayers: android.graphics.drawable.Drawable? = null
    private var shadeFlat: android.graphics.drawable.Drawable? = null
    // (Above the init below, which paints the shade: set after it, the TV closed at start, build 354.)
    private var shadeFine = true
    /** The shade with the deeper fades for bright pictures painted in: index 1 words, 2 bottom, 3 both (0 is [shadeFlat]). */
    private val shadeDeeper = arrayOfNulls<android.graphics.drawable.Drawable>(4)
    private var shadeShown = 0

    /** Glint test builds: the shade as one picture (the default) or as its three layers, to compare on a TV. */
    fun shadeAsOnePicture(one: Boolean) {
        val to = (if (one) shadeFlat else shadeLayers) ?: return
        if (!one) to.setBounds(0, 0, shade.width, shade.height)
        shade.background = to
    }

    init {
        // The shade is three gradients, each over the whole screen: drawn as they are, the TV blended
        // the screen three times on every frame (Home whole: 22 ms a frame, 17 without the shade).
        // Painted once into one small picture and shown stretched, it is one pass and looks the same.
        shade.background?.let { layers ->
            shadeLayers = layers
            paintShade(fine = true)
            // The three deeper shades painted ahead, one in each idle moment (painted when first needed, each took
            // about 12 ms in the middle of a picture change: TV, 5 Dec).
            var next = 1
            android.os.Looper.myQueue().addIdleHandler {
                if (newShade && shadeFlat != null && next in 1..3 && shadeDeeper[next] == null) shadeDeeper[next] = paintDeeper(next and 1 != 0, next and 2 != 0)
                ++next <= 3
            }
        }
    }

    /** Glint test builds (4 Dec, smoothness): the shade in plain 8-bit colour instead of fine steps, to time both on the TV. */
    fun shadeEightBit(on: Boolean) = paintShade(fine = !on)

    private fun paintShade(fine: Boolean) {
        shadeFine = fine
        shadeDeeper.fill(null)
        shadeShown = 0
        shadeFade?.cancel()
        shadeLayered = null
        wordsNow = 0f
        lowNow = 0f
        paintShadeWith()?.let { shadeFlat = it; shade.background = it }
    }

    /**
     * The shade as one small picture shown stretched (one pass on the screen), with the deeper fades for a bright
     * picture painted in when asked. (They were two more full-screen layers over it: on the TV, 5 Dec, build 352, they
     * were most of the Series row's late frames.)
     */
    private fun paintShadeWith(): android.graphics.drawable.Drawable? {
        return runCatching {
                val w = 480
                val h = 270
                // Fine steps of colour where the TV has them (in plain 8 bits the merged layers came
                // out one shade darker than drawn one over another: owner's TV, 2026-11-15).
                val config = if (shadeFine && android.os.Build.VERSION.SDK_INT >= 26) android.graphics.Bitmap.Config.RGBA_F16 else android.graphics.Bitmap.Config.ARGB_8888
                val flat = android.graphics.Bitmap.createBitmap(w, h, config)
                // Premium pass pp2 (approved 18 Nov): dark on the left (behind the words) and at the bottom (behind the
                // rows), the picture bright on the right and at the top right. Painted with exact stops (the three
                // drawable gradients darkened the whole picture, the right side too).
                val bg = activity.themeColor(R.attr.appBg)
                fun c(a: Float) = android.graphics.Color.argb((a * 255).toInt(), android.graphics.Color.red(bg), android.graphics.Color.green(bg), android.graphics.Color.blue(bg))
                val canvas = android.graphics.Canvas(flat)
                val paint = android.graphics.Paint(android.graphics.Paint.DITHER_FLAG)
                paint.shader = android.graphics.LinearGradient(0f, 0f, w.toFloat(), 0f, intArrayOf(c(0.96f), c(0.90f), c(0.35f), c(0f)), floatArrayOf(0f, 0.28f, 0.55f, 0.75f), android.graphics.Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
                paint.shader = android.graphics.LinearGradient(0f, h.toFloat(), 0f, 0f, intArrayOf(c(1f), c(0.85f), c(0.5f), c(0f)), floatArrayOf(0f, 0.16f, 0.36f, 0.55f), android.graphics.Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
                paint.shader = android.graphics.LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(c(0.45f), c(0f)), floatArrayOf(0f, 0.2f), android.graphics.Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
                android.graphics.drawable.BitmapDrawable(activity.resources, flat).apply { isFilterBitmap = true }
        }.getOrNull()
    }

    /** The deeper fades for a bright picture (DESIGN.md, Pictures), as the views over the shade drew them. */
    private val wordsFade = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xB807080B.toInt(), 0x7007080B, 0x00000000))
    private val lowFade = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0x9907080B.toInt(), 0x6607080B, 0x00000000))

    /**
     * The shade with the deeper fades painted in, so the screen draws one picture, not three. Mixed the way the screen
     * mixes them (in its own colour steps, not the shade's fine light-true ones: mixed those, 355 came out darker, owner
     * 5 Dec), so it looks the same as the fades drawn over the shade.
     */
    private fun paintDeeper(words: Boolean, low: Boolean): android.graphics.drawable.Drawable? = runCatching {
        val base = (shadeFlat as? android.graphics.drawable.BitmapDrawable)?.bitmap ?: return null
        val w = base.width
        val h = base.height
        val out = if (android.os.Build.VERSION.SDK_INT >= 26 && base.config == android.graphics.Bitmap.Config.RGBA_F16)
            android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.RGBA_F16, true, android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.EXTENDED_SRGB))
        else android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        canvas.drawBitmap(base, 0f, 0f, null)
        if (words) { wordsFade.setBounds(0, 0, w, h); wordsFade.alpha = 255; wordsFade.draw(canvas) }
        if (low) { lowFade.setBounds(0, 0, w, h); lowFade.alpha = 255; lowFade.draw(canvas) }
        // Kept in the shade's own colour steps: in the screen's steps the TV converted the picture on every frame
        // (build 360: 9% late frames, not 4.6%).
        val kept = if (out.config == android.graphics.Bitmap.Config.RGBA_F16 && base.colorSpace != out.colorSpace)
            android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.RGBA_F16).also { android.graphics.Canvas(it).drawBitmap(out, 0f, 0f, null); out.recycle() }
        else out
        android.graphics.drawable.BitmapDrawable(activity.resources, kept).apply { isFilterBitmap = true }
    }.getOrNull()
    private val reason: TextView = activity.findViewById(R.id.hero_reason)
    private val logo: ImageView = activity.findViewById(R.id.hero_logo)
    private val titleBox: View = activity.findViewById(R.id.hero_title_box)
    private val titleSmall: TextView = activity.findViewById(R.id.hero_title_small)
    private val title: TextView = activity.findViewById(R.id.hero_title)
    private val story: TextView = activity.findViewById(R.id.hero_story)
    private val chips = FlowRow(activity).also { activity.findViewById<ViewGroup>(R.id.hero_chips).addView(it) }
    private val buttons: LinearLayout = activity.findViewById(R.id.hero_buttons)
    init { ArabicLines.follow(story); ArabicLines.follow(title) }

    private val main = Glint.pill(activity, "Play", R.drawable.ic_g_play_fill, main = true)
    private val details = Glint.pill(activity, "Details", R.drawable.ic_g_info)
    private val favourite = Glint.pill(activity, "Favourite", R.drawable.ic_g_heart)

    private var shown: Content? = null
    private var waiting: Content? = null
    private var job: Job? = null
    private var compact = false
    private var expandedAt = 0L
    private val follow = Runnable { waiting?.let { change(it) } }

    /**
     * A story as one paragraph: at a line break the two lines stopped with no "…" ("every story takes an",
     * 4 Dec on the TV), as the second line ended where the text broke.
     */
    private fun oneParagraph(text: String?): String = text.orEmpty().trim().replace(Regex("""\s*[\r\n]+\s*"""), " ")

    /** The block of words: reason, name or logo, chips and story. */
    private val info: View = activity.findViewById(R.id.hero)
    private var pendingFill: Content? = null

    /**
     * Another title: the words fade out quickly, the new ones are put in and fade in once their
     * story and chips are ready (owner, 2026-11-14: they changed at once, a flick, before the picture).
     */
    /** When the hero began moving to the title shown (for the speed check). */
    private var changeAt = 0L

    private fun change(c: Content) {
        changeAt = android.os.SystemClock.uptimeMillis()
        // b26: the page behind this title is prepared while the highlight rests on it (Home, Movies and Series).
        if (activity is HomeActivity || activity is CatalogActivity) TitlePageData.warm(activity, c.item, activity.lifecycleScope)
        // The picture starts at once (it takes longest); the words fade beside it.
        if (pictureFor !== c) showPicture(c)
        if (shown == null || info.alpha < 0.05f) { info.animate().cancel(); info.alpha = 0f; fill(c); return }
        val fading = pendingFill != null
        pendingFill = c
        if (fading) return
        info.animate().cancel()
        info.animate().alpha(0f).setDuration(TEXT_OUT_MS).withEndAction {
            val next = pendingFill ?: return@withEndAction
            pendingFill = null
            fill(next)
        }.start()
    }

    private val fadeInText = Runnable { wordsReady() }

    /** A picture ready before its words: held until they are, so the two fade in together. */
    private var heldPicture: android.graphics.drawable.Drawable? = null
    private var heldFor: Content? = null
    /** The title whose words are ready (or already in). */
    private var wordsFor: Content? = null
    private val wordsAlone = Runnable { fadeInInfo() }

    /** The words of [shown] are ready: in together with a picture that waits, or after a short wait for it. */
    private fun wordsReady() {
        TitleOpen.mark("hero words ready (logo settled)")
        art.removeCallbacks(fadeInText)
        val c = shown ?: return
        if (wordsFor === c) return
        wordsFor = c
        val held = heldPicture?.takeIf { heldFor === c }
        if (held != null) {
            heldPicture = null; heldFor = null
            if (heldSharp) { sharpShown = c; sharpPicture = held } else blurShown = c
            fadeTo(held, 1f)
            fitShade(held, heldSharp)
            // pp8: a sharp picture that came before the words drifts too (the TV, 5 Dec: it never started
            // there, because the picture nearly always arrives first and was shown from here).
            if (heldSharp) startDrift()
            fadeInInfo()
        } else if (pictureSettled && pictureFor === c) {
            fadeInInfo()
        } else {
            // The picture is still on its way: a moment for it, then the words come in alone.
            art.removeCallbacks(wordsAlone)
            art.postDelayed(wordsAlone, TOGETHER_WAIT_MS)
        }
    }

    /** A picture for [c] is ready: with its words if they are ready, else held for them. */
    private fun offerPicture(d: android.graphics.drawable.Drawable, c: Content, sharp: Boolean = true) {
        TitleOpen.mark(if (sharp) "picture ready" else "blurred picture ready")
        if (pictureFor !== c) return
        // The blurred poster never replaces the sharp picture of the same title.
        if (!sharp && sharpShown === c) return
        if (wordsFor === c || (shown === c && pendingFill == null && info.alpha >= 1f)) {
            // Already shown: the sharp picture glides in over the blurred poster.
            val glide = sharp && blurShown === c
            if (sharp) { sharpShown = c; sharpPicture = d } else blurShown = c
            // The shade always lies over a picture. (Since the picture waits for the sharp one, the
            // first title of a page came in with no shade: the picture covered the whole screen,
            // bright behind the rows. Owner, 2026-11-17.)
            if (c.item.type != ContentType.LIVE) shade.visibility = View.VISIBLE
            fadeTo(d, 1f, if (glide) GLIDE_MS else FADE_MS)
            fitShade(d, sharp)
            if (sharp) startDrift()
            if (info.alpha < 1f && pendingFill == null && shown === c) { art.removeCallbacks(wordsAlone); fadeInInfo() }
        } else {
            // Waiting for the words: the sharp picture beats a blurred poster waiting.
            if (!sharp && heldFor === c && heldSharp) return
            heldPicture = d
            heldFor = c
            heldSharp = sharp
        }
    }

    /** pp8: the slow drift of Home's picture (see [drift]); runs on across title changes, stops when the page is left. */
    private fun startDrift() {
        if (activity !is HomeActivity || drift?.isRunning == true) return
        if (!Prefs(activity).movingBackground || Look.isLightDevice(activity)) return
        if (art.width == 0) return
        art.pivotX = art.width * 0.7f
        art.pivotY = art.height * 0.4f
        drift = android.animation.ObjectAnimator.ofPropertyValuesHolder(
            art,
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_X, art.scaleX, GlintMotion.HERO_DRIFT_SCALE),
            android.animation.PropertyValuesHolder.ofFloat(View.SCALE_Y, art.scaleY, GlintMotion.HERO_DRIFT_SCALE),
        ).apply {
            duration = GlintMotion.HERO_DRIFT
            repeatCount = android.animation.ValueAnimator.INFINITE
            repeatMode = android.animation.ValueAnimator.REVERSE
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            start()
        }
        if (!driftWatched) {
            driftWatched = true
            activity.lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, e ->
                if (e == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) drift?.pause()
                if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) drift?.resume()
                if (e == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) stopDrift()
            })
        }
    }
    private var driftWatched = false

    private var heldSharp = false
    /** The sharp picture on screen (for [handOff]). */
    private var sharpPicture: android.graphics.drawable.Drawable? = null

    /** This hero shows [item]'s words now. */
    fun shows(item: StreamItem) = shown?.item?.let { it.type == item.type && it.id == item.id } == true

    /** Opening [item]'s page: its sharp picture, when this hero shows it, goes with it. */
    fun handOff(item: StreamItem) {
        val c = sharpShown
        handoff = if (c != null && c.item.type == item.type && c.item.id == item.id) sharpPicture?.let { keyOf(item) to (it.constantState?.newDrawable(activity.resources) ?: it) } else null
    }
    /** The title whose sharp picture / blurred poster is on screen. */
    private var sharpShown: Content? = null
    private var blurShown: Content? = null

    /** A title page arriving under Home's still picture (t16): its words go in at once, with no motion of their own. */
    var atOnce = false
    /** Called once the words are in (the title page lifts Home's still picture then). */
    var onWordsIn: (() -> Unit)? = null

    private fun fadeInInfo() {
        art.removeCallbacks(fadeInText)
        art.removeCallbacks(wordsAlone)
        if (pendingFill != null || info.alpha >= 1f) return
        if (atOnce) {
            info.animate().cancel()
            info.alpha = 1f
            for (v in stagger.flatten()) { v.animate().cancel(); v.alpha = 1f; v.translationY = 0f }
            atOnce = false
            onWordsIn?.invoke()
            return
        }
        if (changeAt > 0) android.util.Log.i("GlintSpeed", "hero ${android.os.SystemClock.uptimeMillis() - changeAt + TEXT_IN_MS} ${if (sharpShown === shown) "sharp" else if (blurShown === shown) "blurred" else "words-first"}")
        info.animate().cancel()
        // Approved animation 1 (2026-11-18): the words arrive one after another, the name first, the
        // facts 50 ms later, the story 50 ms after that, each rising 18 dp onto its place. Smooth
        // (light) TVs keep the single fade. A key that changes the hero fades them all out at once.
        if (Look.isLightDevice(activity)) { info.animate().alpha(1f).setDuration(TEXT_IN_MS).start(); return }
        info.alpha = 1f
        val rise = dp(18).toFloat()
        stagger.forEachIndexed { i, group ->
            for (v in group) {
                v.animate().cancel()
                v.alpha = 0f
                v.translationY = rise
                val a = v.animate().alpha(1f).translationY(0f).setStartDelay(i * WORDS_STEP_MS).setDuration(WORDS_IN_MS).setInterpolator(ARRIVE)
                // No layer of its own for each word group (5 Dec): making the layers held the screen's thread at every
                // title change (TV: 4.3% late frames without them, 5.5% with), and the words fade the same without.
                if (wordLayer) a.withLayer()
                a.start()
            }
        }
    }

    /** The hero's words in the order they arrive: the name (with its reason line), the facts, the story. */
    private val stagger: List<List<View>> by lazy {
        listOf(listOf(reason, activity.findViewById<View>(R.id.hero_name)), listOf(activity.findViewById<View>(R.id.hero_chips)), listOf(story))
    }

    private fun dp(v: Int) = (v * activity.resources.displayMetrics.density).toInt()

    init {
        fun add(v: View) = buttons.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) })
        add(main); add(details); add(favourite)
        main.setOnClickListener { shown?.let { onMain(it.item) } }
        details.setOnClickListener { shown?.let { onDetails(it.item) } }
        favourite.setOnClickListener {
            val c = shown ?: return@setOnClickListener
            // The screen changes at once; the saving happens behind (DESIGN.md: instant actions).
            showFavourite(onFavourite(c.item))
        }
        // Home's hero is information only (owner, 2026-11-14): OK on a poster opens the title, so
        // the buttons only repeated it and cost a press. They stay built for screens that want them.
        buttons.visibility = View.GONE
        // Each story lines up the way its own language reads: English on the left, Arabic on the right.
        story.textAlignment = View.TEXT_ALIGNMENT_TEXT_START
    }

    /** The first button, for the page to send the highlight to. */
    val firstButton: View get() = main

    val buttonRow: View get() = buttons

    val current: StreamItem? get() = shown?.item

    /**
     * The title shown was just watched further (back on the page after the player): its resume line and bar
     * take the card's new time left and end time (TV 5 Dec: "20 min left" above a card saying 16).
     */
    fun refreshResume(fresh: StreamItem) {
        // Only a title already drawn, and [shown] is kept as it is: the picture and logo on their way check
        // they are still for that very Content (TV 5 Dec, build 350: replacing it left the hero empty).
        val c = shown ?: return
        if (c.item.id != fresh.id || c.item.type != fresh.type || waiting != null || pendingFill != null) return
        // The main button's words as Home words them for a title being watched ("Resume  ·  16 min left").
        if (c.mainLabel.startsWith("Resume")) main.text = fresh.note?.takeIf { it.isNotBlank() }?.let { "Resume  ·  $it" } ?: "Resume"
        showResume(fresh)
    }

    /** False on a title's page: its scores are written in words above the chips (approved 18 Nov). */
    var scoreChips = true
    /** The scores a row brought with the title itself (Top 10, not in the playlist): the ones its page shows. */
    var broughtScores: (StreamItem) -> RatingBadges.Scores? = { null }
    /** True on a title's page: every quality is said (elsewhere only 4K and CAM). The facts are words on every page (2 Dec). */
    var plainFacts = false
    /** True where the page itself says Movies or Series: the line does not say it again. */
    var kindSaid = false
    /** Chips a page adds after the kind chip ("New episode Friday", "8 seasons"), with the order they give way in (0 never). */
    var extraChips: List<Pair<String, Int>> = emptyList()

    private val notLoading = Runnable { loading(false) }

    /** The hero's own loading shapes, until its first title comes (or 20 s: nothing may be coming). */
    fun loading(on: Boolean) {
        val box = activity.findViewById<View>(R.id.hero) ?: return
        box.removeCallbacks(notLoading)
        if (on) {
            if (box.background !is SkeletonShapes) box.background = SkeletonShapes.hero(box.resources.displayMetrics.density)
            box.postDelayed(notLoading, 20_000)
        } else if (box.background is SkeletonShapes) box.background = null
    }

    /** Show [content], after the usual rest or [now]. Asking for what is already there does nothing. */
    /** Glint test builds (4 Dec, smoothness): the hero stays as it is while the rows move, to time the rows alone. */
    var frozenForTests = false

    fun show(content: Content, now: Boolean = false) {
        if (frozenForTests) return
        val same = (waiting ?: shown)?.let { it.item.type == content.item.type && it.item.id == content.item.id && it.reason == content.reason } == true
        if (same && !now) return
        waiting = content
        art.removeCallbacks(follow)
        // Just opened up again (the highlight came back to the first row): its buttons must belong
        // to the title under the remote at once, not to the one from the row below for a moment.
        val opened = android.os.SystemClock.uptimeMillis() - expandedAt < 150
        if (now || opened) change(content) else art.postDelayed(follow, restMs)
    }

    /** Full: with the story. Compact: name and chips only, so two rows with their titles fit below. */
    fun setCompact(value: Boolean) {
        // The hero never changes size (owner, 2026-11-14: "no need for the hero to jump"): one
        // steady block of reason, name and chips. Only the hand-over when the highlight comes
        // back up to the first row is kept, so the hero is on the right title at once.
        if (compact == value) return
        compact = value
        if (!value) {
            expandedAt = android.os.SystemClock.uptimeMillis()
            waiting?.let { art.removeCallbacks(follow); change(it) }
        }
    }

    private fun showFavourite(on: Boolean) {
        favourite.text = if (on) "In my list" else "My list"
        Glint.setSymbol(favourite, if (on) R.drawable.ic_g_heart_fill else R.drawable.ic_g_heart, favourite.textColors)
    }

    /** The name in text: never cut. "Name: subtitle" splits in two; a long line goes a size smaller. */
    private fun showName(name: String) {
        val split = name.indexOf(": ").takeIf { it in 2 until name.length - 3 }
        val big = if (split != null) name.substring(split + 2) else name
        titleSmall.text = if (split != null) name.substring(0, split) else ""
        titleSmall.visibility = if (split != null) View.VISIBLE else View.GONE
        title.text = big
        // With no logo the name itself stands in for one: heavier, a little spaced.
        title.typeface = androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.glint_sans_medium)
        title.letterSpacing = 0.02f
        val room = activity.findViewById<View>(R.id.hero_name).layoutParams.width.toFloat()
        val scale = activity.resources.displayMetrics.scaledDensity
        fun fits(sp: Float): Boolean {
            title.setTextSize(TypedValue.COMPLEX_UNIT_PX, sp * scale)
            return title.paint.measureText(big) <= room
        }
        // One line, a little smaller if needed; a really long name takes two lines instead of being cut.
        title.maxLines = 1
        val sizes = if (split != null) floatArrayOf(34f, 30f, 26f) else floatArrayOf(40f, 36f, 32f, 28f)
        if (sizes.none { fits(it) }) {
            title.maxLines = 2
            title.setTextSize(TypedValue.COMPLEX_UNIT_PX, (if (split != null) 20f else 23f) * scale)
        }
        fitNameBox()
    }

    /** Home, Movies and Series: the resume line of a title being watched (ContinueCard, one rule for the three pages). */
    private fun showResume(item: StreamItem) {
        val box = activity.findViewById<View?>(R.id.hero_resume) ?: return
        val line = ContinueCard.resumeLine(activity, item)
        box.visibility = if (line == null) View.GONE else View.VISIBLE
        if (line == null) return
        activity.findViewById<TextView>(R.id.hero_resume_text).text = line.first
        activity.findViewById<android.widget.ProgressBar>(R.id.hero_resume_bar).apply {
            visibility = if (line.second > 0f) View.VISIBLE else View.GONE
            progress = (line.second * 1000).toInt()
        }
    }

    /** Two lines of story when the title has one. The hero's height is fixed, so nothing moves either way. */
    private fun showStory() {
        story.visibility = if (story.text.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    /** The name's box keeps one height, enough for two lines, whatever the name. */
    private fun fitNameBox() {}

    private fun minutes(m: Int): String? = if (m <= 0) null else lengthText(m)!!

    private fun fill(c: Content) = SlowMark.time("hero fill") { fillNow(c) }

    private fun fillNow(c: Content) {
        TitleOpen.mark("hero words filled")
        loading(false)
        waiting = null
        shown = c
        job?.cancel()
        val item = c.item
        reason.text = c.reason.orEmpty()
        showName(Versions.shownName(item))
        logo.dispose()
        logo.animate().cancel()
        logo.alpha = 1f
        // What is already known about its logo and picture decides what shows at once: a logo in
        // memory shows straight away; a logo known to exist hides the name for a moment (no
        // name-then-logo flash); no logo known shows the name.
        val known = TitleArt.knownArt(activity, item)
        logoSettled = false
        // A logo in memory whose light-or-dark answer isn't known yet waits for it off the screen's thread (pp9).
        val readyLogo = known?.logoUrl?.let { logos.get(it) }?.takeIf { LogoLight.known(it) }
        if (readyLogo == null) known?.logoUrl?.let { url -> logos.get(url)?.let { d -> logoIn(url, d) { if (shown === c) showLogo(d, c) } } }
        when {
            readyLogo != null -> {
                logo.setImageDrawable(LogoLight.fix(activity.resources, readyLogo))
                logo.visibility = View.VISIBLE
                titleBox.visibility = View.INVISIBLE
                logoSettled = true
            }
            known?.logoUrl != null -> {
                logo.visibility = View.GONE
                titleBox.visibility = View.INVISIBLE
                art.postDelayed({ if (shown === c && logo.visibility != View.VISIBLE) { titleBox.visibility = View.VISIBLE; logoSettled = true } }, LOGO_WAIT_MS)
            }
            else -> {
                logo.visibility = View.GONE
                titleBox.visibility = View.VISIBLE
            }
        }
        main.text = c.mainLabel
        Glint.setSymbol(main, c.mainSymbol, main.textColors)
        details.visibility = if (c.details) View.VISIBLE else View.GONE
        favourite.visibility = if (c.favourite) View.VISIBLE else View.GONE
        if (c.favourite) showFavourite(isFavourite(item))
        story.text = ""
        showStory()
        showResume(item)
        languages = null
        quality = null
        showChips(item, null)
        if (pictureFor !== c) showPicture(c)
        wordsFor = null
        art.postDelayed(fadeInText, 120)
        if (item.type == ContentType.LIVE) { logoSettled = true; wordsReady(); return }
        job = activity.lifecycleScope.launch {
            try {
                // What the TV already knows about the title: nothing is asked for a hero.
                val saved = withContext(Dispatchers.IO) { runCatching { Ratings.db.saved(Ratings.keyOf(item.type, item.ratingId ?: item.id)) }.getOrNull() }
                if (shown !== c) return@launch
                if (saved != null) {
                    story.text = oneParagraph(saved.plot)
                    showStory()
                    showChips(item, saved)
                }
                wordsReady()
                // Every copy of the title in the playlist: which languages it has. Beside the pictures, not
                // before them (it reads the whole list: seconds on a cold start, 2026-11-14).
                launch {
                    val set = withContext(Dispatchers.IO) { runCatching { Session.api(activity)?.let { Versions.of(activity, it, item) } }.getOrNull() }
                    if (shown === c && set != null) {
                        // The same word as the Sound list: a file's label the rules do not believe is not said here either
                        // (TV 11 Dec: "Turkish, English" above a list of Turkish and Arabic).
                        val line = withContext(Dispatchers.IO) { runCatching { Versions.languagesLine(set) { cp -> ChoiceSource.believedAudio(activity, cp, set) } }.getOrNull() }
                        if (shown !== c) return@launch
                        languages = line
                        // What playing a copy has shown counts before what its name says.
                        val best = set.copies.maxOfOrNull { cp -> Versions.height(cp, set.learned) } ?: 0
                        quality = Versions.qualityLabel(best)
                        if (languages != null || quality != null) showChips(item, saved)
                        // The best quality is always worth showing (owner, 20 Nov: a CAM-only film must be
                        // seen before it is opened). Copies whose quality nobody knows yet: the provider's
                        // details are asked once (a list request, not a video), kept in the library.
                        // Each copy is asked once while the app runs: one whose provider gives no size is not
                        // asked again every time the hero rests on it (code review, 21 Nov).
                        if (item.type == ContentType.MOVIE && set.copies.any { Versions.height(it, set.learned) == 0 && it.item.id !in qualityAsked }) {
                            kotlinx.coroutines.delay(QUALITY_ASK_AFTER_MS)
                            var learned = set.learned
                            for (cp in set.copies.filter { Versions.height(it, set.learned) == 0 && it.item.id !in qualityAsked }.take(QUALITY_ASK_MAX)) {
                                if (shown !== c) return@launch
                                qualityAsked.add(cp.item.id)
                                val h = withContext(Dispatchers.IO) { runCatching { Session.api(activity)?.vodInfo(cp.item.id)?.height }.getOrNull() } ?: 0
                                if (h <= 0) continue
                                Versions.noteHeight(activity, item.type, cp.item.id, h)
                                learned = learned + ("${item.type.name}:${cp.item.id}" to h)
                            }
                            val now = set.copies.maxOfOrNull { cp -> Versions.height(cp, learned) } ?: 0
                            if (shown === c && now != best) { quality = Versions.qualityLabel(now); showChips(item, saved) }
                        }
                    }
                }
                val found = known ?: TitleArt.art(activity, item)
                if (shown !== c) return@launch
                // A dubbed-only copy: its story in Arabic, kept to the left like the rest of the hero.
                // An Arabic copy's story in Arabic; any title without a story gets TMDB's.
                found?.story?.takeIf { Versions.hasArabic(it) || story.text.isNullOrBlank() }?.let {
                    story.text = oneParagraph(it)
                    showStory()
                }
                // No story yet (a TV without its own TMDB key holds none: the library's files carry posters,
                // names and scores; borrowed-playlist run, 11 Dec): the family library's page for this one
                // title, asked once the highlight has rested on it, and kept.
                if (story.text.isNullOrBlank()) launch {
                    kotlinx.coroutines.delay(700)
                    val s = runCatching { TitlePageData.libraryStory(activity, item) }.getOrNull()
                    if (shown === c && !s.isNullOrBlank() && story.text.isNullOrBlank()) { story.text = oneParagraph(s); showStory() }
                }
                if (found == null) { logoSettled = true; return@launch }
                if (found.logoUrl == null) { logoSettled = true; titleBox.visibility = View.VISIBLE }
                // Ready in memory meanwhile (prepared just now): in it comes, also after the name was shown
                // in text while waiting (a logo arriving late was left out, 2026-11-14: The Odyssey).
                found.logoUrl?.let { logos.get(it) }?.let { d -> showLogo(d, c) }
                found.logoUrl?.takeIf { logos.get(it) == null }?.let { url ->
                    // The logo view is hidden until its picture arrives, so it can't tell the
                    // loader its size: the picture's own size is asked for (w500, small).
                    logo.load(url) {
                        size(coil.size.Size.ORIGINAL)
                        listener(
                            onSuccess = { _, r ->
                                logoIn(url, r.drawable) { showLogo(r.drawable, c) }
                            },
                            onError = { _, _ -> if (shown === c) { titleBox.visibility = View.VISIBLE; logoSettled = true } },
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The hero keeps the name in text and the blurred poster.
            }
        }
    }

    /** From the picture shown now to [next], with the one soft fade, and to [alpha]. */
    private var dipper: android.animation.ValueAnimator? = null

    /** Test builds only: `adb shell setprop debug.glint.<name> 1` turns one hero effect off, to measure what it costs (5 Dec). */
    private fun testOff(name: String): Boolean = BuildConfig.GLINT_TEST && runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.glint.$name") == "1"
    }.getOrDefault(false)
    private val noBright = testOff("nobright")
    private val wordLayer = testOff("wordlayer")
    // Off unless a test turns it on: on the TV (5 Dec, build 368, twice each way) it made the picture late 1 time in 40
    // instead of 6, but the first pass down a page had 16% late frames instead of 10% (its loading met the rows being built).
    private val nearOn = testOff("near")
    private val noCrossfade = testOff("nocrossfade")

    private fun fadeTo(next: android.graphics.drawable.Drawable?, alpha: Float, ms: Int = FADE_MS) {
        // Every picture lies under the shade, by whichever way it came in. (A picture held until
        // its words were ready came in without it and lit the whole page: owner, 2026-11-17.)
        if (next != null && pictureFor?.item?.type != ContentType.LIVE) shade.visibility = View.VISIBLE
        val from = art.drawable
        art.dispose()
        dipper?.cancel(); dipper = null
        dipWaiting = false; shadeAtDip = -1
        if (noCrossfade) { art.setImageDrawable(next); fadeAlpha(alpha); return }
        if (dip && from != null && next != null && ms == FADE_MS) {
            // (2) One picture at a time: the old one dims to the page, then the new one comes up from it. Drawn with the
            // picture's own strength (no layer), so the screen never holds two full pictures at once.
            val old = from.mutate()
            val new = next.mutate()
            dipWaiting = true
            dipper =android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = ms.toLong()
                interpolator = android.view.animation.LinearInterpolator()
                var swapped = false
                addUpdateListener { a ->
                    val t = a.animatedValue as Float
                    if (t < 0.5f) old.alpha = (255 * (1f - 2f * t)).toInt()
                    else {
                        if (!swapped) { swapped = true; new.alpha = 0; art.setImageDrawable(new); shadeAtMiddle() }
                        new.alpha = (255 * (2f * t - 1f)).toInt().coerceIn(0, 255)
                    }
                    art.invalidate()
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: android.animation.Animator) { new.alpha = 255; old.alpha = 255; dipWaiting = false; if (!swapped) art.setImageDrawable(new) }   // also on cancel: a kept picture never stays dim
                })
                start()
            }
            fadeAlpha(alpha)
            return
        }
        val drawn = if (from != null && next != null) coil.drawable.CrossfadeDrawable(from, next, coil.size.Scale.FILL, ms) else next
        art.setImageDrawable(drawn)
        (drawn as? android.graphics.drawable.Animatable)?.start()
        // Once the fade is over the new picture is shown on its own, as itself: [HeroArtView] then knows the screen is
        // covered. Only between two pictures of one size: the fade is drawn at the larger of the two, so a blurred
        // poster's fade leaves the picture a touch larger than it is alone, and swapping then would move it.
        if (drawn !== next && next != null && from != null && from.intrinsicWidth == next.intrinsicWidth && from.intrinsicHeight == next.intrinsicHeight) art.postDelayed({ if (art.drawable === drawn) art.setImageDrawable(next) }, ms + 100L)
        fadeAlpha(alpha)
    }

    /**
     * The picture is always shown at full strength: the blurred poster carries its own darkening
     * ([Darker]), so nothing changes brightness halfway through a fade (owner, 2026-11-14: the
     * fade looked unsteady while the view's strength moved between 75% and 100%).
     */
    @Suppress("UNUSED_PARAMETER")
    private fun fadeAlpha(alpha: Float) {
        art.animate().cancel()
        art.alpha = 1f
    }

    private var artRequest: coil.request.Disposable? = null

    /** How bright [bmp] is in the box (fractions of its width and height), 0..1; null if unknown. */
    private fun brightIn(bmp: android.graphics.Bitmap, x0: Double, x1: Double, y0: Double, y1: Double): Float? {
        if (bmp.width < 4 || bmp.height < 4) return null
        var sum = 0.0
        var n = 0
        for (gy in 0 until 10) for (gx in 0 until 12) {
            val x = (bmp.width * (x0 + (x1 - x0) * (gx + 0.5) / 12)).toInt()
            val y = (bmp.height * (y0 + (y1 - y0) * (gy + 0.5) / 10)).toInt()
            val p = runCatching { bmp.getPixel(x, y) }.getOrNull() ?: continue
            sum += (0.2126 * android.graphics.Color.red(p) + 0.7152 * android.graphics.Color.green(p) + 0.0722 * android.graphics.Color.blue(p)) / 255.0
            n++
        }
        return if (n == 0) null else (sum / n).toFloat()
    }

    private var brightJob: Job? = null
    /** Each picture's brightness, by the picture itself (forgotten with it when memory lets it go). */
    private val brightSeen = java.util.WeakHashMap<android.graphics.Bitmap, Pair<Float, Float>>()

    private fun fitShade(d: android.graphics.drawable.Drawable?, sharp: Boolean) {
        brightJob?.cancel()
        val bmp = (d as? android.graphics.drawable.BitmapDrawable)?.bitmap
        if (bmp == null || !sharp) { showBoosts(0f, 0f); return }
        // A picture already measured (the same picture comes back from memory when the remote goes back along a row):
        // its answer at once, without copying it back from the graphics chip again.
        brightSeen[bmp]?.let { (w, l) -> showBoosts(w, l); return }
        // A picture kept on the graphics chip cannot be read pixel by pixel (on the TV every hero picture is one, so
        // the rule never acted): a small software copy is made off the screen's thread, and read there.
        brightJob = activity.lifecycleScope.launch {
            val (words, low) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                runCatching {
                    val hw = android.os.Build.VERSION.SDK_INT >= 26 && bmp.config == android.graphics.Bitmap.Config.HARDWARE
                    val soft = if (hw) bmp.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else bmp
                    val small = android.graphics.Bitmap.createScaledBitmap(soft, 96, 54, true)
                    if (hw) soft.recycle()
                    (brightIn(small, 0.0, 0.5, 0.0, 0.7) ?: 0f) to (brightIn(small, 0.0, 1.0, 0.62, 0.95) ?: 0f)
                }.getOrDefault(0f to 0f)
            }
            brightSeen[bmp] = words to low
            showBoosts(words, low)
        }
    }

    /**
     * A deeper dark fade behind the words, shown only when the picture is bright where they sit
     * (DESIGN.md, Pictures): the story stays readable on a bright scene.
     */
    private val boost: View by lazy { boostView(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xB807080B.toInt(), 0x7007080B, 0x00000000)) }

    /**
     * A deeper dark fade at the bottom, behind the first row, shown only when the picture is bright there (the
     * lighter bottom fade, owner 28 Nov: the picture shows softly behind the first row; its title stays readable).
     */
    private val boostLow: View by lazy { boostView(android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0x9907080B.toInt(), 0x6607080B, 0x00000000)) }

    private fun boostView(o: android.graphics.drawable.GradientDrawable.Orientation, colors: IntArray): View = View(activity).also { b ->
        b.background = android.graphics.drawable.GradientDrawable(o, colors)
        b.alpha = 0f
        b.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        (shade.parent as ViewGroup).let { p -> p.addView(b, p.indexOfChild(shade) + 1, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) }
    }

    /** The deeper fades painted into the shade's own picture, changed at the middle of a picture change (5 Dec: the TV's
     *  Series row went from 4.3% late frames to 0.4%, the look the same). Test builds: `setprop debug.glint.oldshade 1`
     *  brings back the two layers over the shade, to compare. */
    private val newShade = !testOff("oldshade")

    /** The shade asked for while a picture change is under way (-1: none), put in at the change's middle. */
    private var shadeAtDip = -1
    /** A picture change is under way and its old picture has not yet gone. */
    private var dipWaiting = false

    /** The middle of a picture change, no picture showing: the shade that was asked for, at once. */
    private fun shadeAtMiddle() {
        dipWaiting = false
        val want = shadeAtDip
        shadeAtDip = -1
        if (want < 0 || want == shadeShown) return
        val flat = shadeFlat ?: return
        val to = (if (want == 0) flat else shadeDeeper[want] ?: paintDeeper(want and 1 != 0, want and 2 != 0)?.also { shadeDeeper[want] = it }) ?: return
        shadeFade?.cancel()
        shadeShown = want
        wordsNow = if (want and 1 != 0) 1f else 0f
        lowNow = if (want and 2 != 0) 1f else 0f
        shadeLayered = null
        shade.background = to
    }
    private val shadeSnap = testOff("shadesnap")

    private fun showBoosts(words: Float, low: Float) {
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintHero", "brightness words=%.2f low=%.2f".format(words, low))
        if (!newShade) {
            boost.animate().cancel(); boostLow.animate().cancel()
            if (noBright) { boost.alpha = 0f; boostLow.alpha = 0f; return }
            boost.animate().alpha(if (words > 0.42f) 1f else 0f).setDuration(FADE_MS.toLong()).start()
            boostLow.animate().alpha(if (low > 0.42f) 1f else 0f).setDuration(FADE_MS.toLong()).start()
            return
        }
        // A deeper dark fade behind the words and/or behind the first row, only when the picture is bright there
        // (DESIGN.md, Pictures; the lighter bottom fade, owner 28 Nov): painted into the shade's own picture.
        val want = if (noBright) 0 else (if (words > 0.42f) 1 else 0) + (if (low > 0.42f) 2 else 0)
        shadeAtDip = -1
        if (want == shadeShown) return
        val flat = shadeFlat ?: return
        // The picture is changing and the old one is still on its way out: the shade changes at the instant no
        // picture shows (the middle of the change), with no fade of its own. (The shade's own fade, three whole-screen
        // layers during the picture change, was the Series row's late frames: TV, 5 Dec, 4.3% with it, 0.5% without.)
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintHero", "shade to $want: ${if (dipWaiting) "at the middle" else "late, with its fade"}")
        if (dipWaiting && !shadeSnap) { shadeAtDip = want; return }
        shadeShown = want
        // While it changes: the shade and the two fades as layers, each fade's strength moving as the old views' did
        // (355 crossed two whole pictures, and the screen went lighter for a moment between them: owner 5 Dec).
        val wordsTo = if (want and 1 != 0) 1f else 0f
        val lowTo = if (want and 2 != 0) 1f else 0f
        val wordsFrom = wordsNow
        val lowFrom = lowNow
        shadeFade?.cancel()
        if (shadeSnap) {
            // Test: no fade, to learn what the fade itself costs on the TV.
            wordsNow = wordsTo; lowNow = lowTo; shadeLayered = null
            shade.background = if (want == 0) flat else shadeDeeper[want] ?: paintDeeper(want and 1 != 0, want and 2 != 0)?.also { shadeDeeper[want] = it } ?: return
            return
        }
        val layers = (shade.background as? android.graphics.drawable.LayerDrawable)?.takeIf { it === shadeLayered }
            ?: android.graphics.drawable.LayerDrawable(arrayOf(flat, lowLayer, wordsLayer)).also { shadeLayered = it; shade.background = it }
        fun show() {
            wordsLayer.alpha = (wordsNow * 255).toInt()
            lowLayer.alpha = (lowNow * 255).toInt()
            layers.invalidateSelf()
        }
        show()
        var cancelled = false
        shadeFade = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = FADE_MS.toLong()
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                wordsNow = wordsFrom + (wordsTo - wordsFrom) * t
                lowNow = lowFrom + (lowTo - lowFrom) * t
                show()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationCancel(a: android.animation.Animator) { cancelled = true }
                override fun onAnimationEnd(a: android.animation.Animator) {
                    if (cancelled || shade.background !== layers) return
                    // Settled: one picture again, the fades painted into it.
                    shadeLayered = null
                    shade.background = if (want == 0) flat else shadeDeeper[want] ?: paintDeeper(want and 1 != 0, want and 2 != 0)?.also { shadeDeeper[want] = it } ?: return
                }
            })
            start()
        }
    }

    private var shadeFade: android.animation.ValueAnimator? = null
    private var shadeLayered: android.graphics.drawable.LayerDrawable? = null
    private var wordsNow = 0f
    private var lowNow = 0f
    private val wordsLayer = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xB807080B.toInt(), 0x7007080B, 0x00000000))
    private val lowLayer = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0x9907080B.toInt(), 0x6607080B, 0x00000000))

    /** The title whose picture is shown or on its way (it moves ahead of [shown], the words). */
    private var pictureFor: Content? = null
    private var pictureJob: Job? = null

    /**
     * The title's picture: from memory at once, else the one shown stays until the new one fades in
     * (the blurred poster when no wide picture is known). Started as soon as the hero moves to the
     * title, beside the words' fade (owner, 2026-11-14: waiting for the words made it late).
     */
    private fun showPicture(c: Content) {
        pictureFor = c
        heldPicture = null
        heldFor = null
        heldSharp = false
        posterRequest?.dispose()
        pictureSettled = false
        pictureJob?.cancel()
        val item = c.item
        if (item.type == ContentType.LIVE) { showPoster(item, c); pictureSettled = true; return }
        val given = handoff?.takeIf { it.first == keyOf(item) }?.second
        handoff = null
        if (given != null) {
            shade.visibility = View.VISIBLE
            artRequest?.dispose()
            offerPicture(given, c)
            pictureSettled = true
            return
        }
        val known = TitleArt.knownArt(activity, item)
        val ready = known?.backdropUrl?.let { pictures.get(it) }
        if (ready != null) {
            shade.visibility = View.VISIBLE
            artRequest?.dispose()
            offerPicture(ready, c)
            pictureSettled = true
            return
        }
        // One change of picture (owner approved, 2026-11-17): the picture on screen stays until the
        // new title's own picture is ready, then one soft fade. (It went through the title's
        // blurred poster first: two changes for every move.) Only when the sharp picture is late
        // or there is none does the blurred poster, or a quiet backdrop, come in instead, so the
        // hero is never left on the picture of the title before.
        art.removeCallbacks(lateFallback)
        lateFor = c
        art.postDelayed(lateFallback, LATE_MS)
        pictureJob = activity.lifecycleScope.launch {
            val found = known ?: TitleArt.art(activity, item)
            if (pictureFor !== c) return@launch
            val url = found?.backdropUrl
            if (url == null) {
                pictureSettled = true
                art.removeCallbacks(lateFallback)
                showPoster(item, c)
                return@launch
            }
            pictures.get(url)?.let { d -> artRequest?.dispose(); pictureSettled = true; offerPicture(d, c); return@launch }
            loadArt(url, c, small = false) { d ->
                if (d != null) pictures.put(url, d)
                if (pictureFor === c) pictureSettled = true
                // The wide picture would not load: the title's poster, blurred, or the quiet backdrop.
                if (d == null && pictureFor === c && blurShown !== c) { art.removeCallbacks(lateFallback); showPoster(item, c) }
            }
        }
    }

    /**
     * Loads a hero picture and always fades to it: the picture loader skips its own fade when a
     * picture comes from memory, so going back to a title sometimes faded and sometimes swapped at
     * once (owner, 2026-11-14). [small]: the blurred poster (tiny, darker).
     */
    private var posterRequest: coil.request.Disposable? = null

    private fun loadArt(url: String, c: Content, small: Boolean, done: ((android.graphics.drawable.Drawable?) -> Unit)? = null) {
        if (small) posterRequest?.dispose() else artRequest?.dispose()
        val request = coil.request.ImageRequest.Builder(activity).data(url).allowRgb565(true)
            .apply { if (small) { size(48, 72); transformations(Darker()) } else { size(coil.size.ViewSizeResolver(art)); precision(coil.size.Precision.INEXACT) } }
            .target(
                onSuccess = { d -> offerPicture(d, c, sharp = !small); done?.invoke(d) },
                onError = { _ -> done?.invoke(null) },
            )
            .build()
        val running = coil.Coil.imageLoader(activity).enqueue(request)
        if (small) posterRequest = running else artRequest = running
    }

    /** A logo just loaded: kept, its light-or-dark answer worked out off the screen's thread ([LogoLight.known]), then [then]. */
    private fun logoIn(url: String, d: android.graphics.drawable.Drawable, then: () -> Unit) {
        logos.put(url, d)
        if (LogoLight.known(d)) { then(); return }
        activity.lifecycleScope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { LogoLight.fix(activity.resources, d) }
            then()
        }
    }

    /** The title's logo in place of its name; faded in when the words are already showing. */
    private fun showLogo(d: android.graphics.drawable.Drawable, c: Content) {
        if (shown !== c) return
        logoSettled = true
        val shownLogo = LogoLight.fix(activity.resources, d)   // b22: a dark logo gets a light glow
        if (logo.visibility == View.VISIBLE && logo.drawable === shownLogo) return
        logo.setImageDrawable(shownLogo)
        val wordsIn = info.alpha > 0.05f
        logo.animate().cancel()
        logo.alpha = if (wordsIn) 0f else 1f
        logo.visibility = View.VISIBLE
        titleBox.visibility = View.INVISIBLE
        if (wordsIn) logo.animate().alpha(1f).setDuration(TEXT_IN_MS).start()
    }

    /** The blurred poster a quarter darker, inside the picture itself. */
    private class Darker : coil.transform.Transformation {
        override val cacheKey = "glint-darker-25"
        override suspend fun transform(input: android.graphics.Bitmap, size: coil.size.Size): android.graphics.Bitmap {
            val out = input.copy(android.graphics.Bitmap.Config.ARGB_8888, true)
            android.graphics.Canvas(out).drawColor(0x40000000)
            return out
        }
    }

    /** Until (or instead of) a backdrop: the poster, tiny and stretched wide, which blurs it, and dimmed. */
    private var lateFor: Content? = null
    private val lateFallback = Runnable {
        val c = lateFor ?: return@Runnable
        if (pictureFor === c && sharpShown !== c && blurShown !== c) showPoster(c.item, c)
    }

    /** The backdrop of a title that has no picture: the page's dark, a little lifted towards one corner. */
    private fun quiet(c: Content) {
        if (pictureFor !== c || sharpShown === c) return
        val d = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TR_BL,
            intArrayOf(NamePoster.tone(Versions.shownName(c.item), 0.30f), 0xFF0B0C10.toInt(), 0xFF07080B.toInt()))
        offerPicture(d, c, sharp = false)
    }

    private fun showPoster(item: StreamItem, c: Content) {
        // The provider's poster, else TMDB's (a title whose own picture won't load kept an empty,
        // dark hero: "قوة الحب", 2026-11-14).
        val tmdbPoster = TitleArt.knownArt(activity, item)?.posterUrl
        val image = item.image?.takeIf { it.isNotBlank() } ?: tmdbPoster
        if (item.type == ContentType.LIVE) {
            artRequest?.dispose()
            art.dispose()
            art.setImageDrawable(null)
            shade.visibility = View.INVISIBLE
            return
        }
        shade.visibility = View.VISIBLE
        // No picture of any kind: a quiet backdrop of its own (the hero stayed on the picture of
        // the title the highlight was on before: owner, 2026-11-17).
        if (image.isNullOrBlank()) { quiet(c); return }
        loadArt(image, c, small = true) { d ->
            if (d == null && pictureFor === c) {
                if (tmdbPoster != null && tmdbPoster != image) loadArt(tmdbPoster, c, small = true) { d2 -> if (d2 == null && pictureFor === c) quiet(c) }
                else quiet(c)
            }
        }
    }

    /** The facts line's words, kept for the next title: a new one each time cost the screen's thread on every move (TV, 5 Dec). */
    private val spareWords = ArrayList<TextView>()
    private val wordFace by lazy { androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.glint_sans_regular) }

    private fun showChips(item: StreamItem, saved: RatingsDb.Saved?) {
        (chips.getChildAt(0) as? LinearLayout)?.let { old ->
            for (i in 0 until old.childCount) (old.getChildAt(i) as? TextView)?.takeIf { it.getTag(R.id.hero_chips) == true }?.let(spareWords::add)
            old.removeAllViews()
        }
        chips.removeAllViews()
        if (item.type == ContentType.LIVE) {
            chips.addView(Glint.chip(activity, "Live TV", bright = true), ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })
            return
        }
        val label = activity.resources.getDimension(R.dimen.g_text_label)
        fun word(s: String, color: Int = 0xFFC9CFDB.toInt(), size: Float = label * 1.1f) = (spareWords.removeLastOrNull() ?: TextView(activity).apply { setTag(R.id.hero_chips, true) }).apply {
            text = s
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size)
            typeface = wordFace
            includeFontPadding = false
            maxLines = 1
            setTextColor(color)
            // The badge's own height, so words and badge sit on one line.
            setPadding(0, dp(4), 0, dp(4))
        }
        fun widthOf(v: View): Int { v.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED); return v.measuredWidth }
        val line = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; isBaselineAligned = false }
        fun put(v: View, left: Int) = line.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = left })
        fun badgeOf(q: String) = if (q == "CAM") Glint.chip(activity, "CAM", color = 0xFFF5B73D.toInt()) else Glint.chip(activity, q, bright = q == "4K")

        // The scores first, in their colours (a title's page writes them larger, on their own line).
        val scores = if (scoreChips) broughtScores(item) ?: Ratings.known(item.type, item.ratingId ?: item.id) else null
        class Score(val number: TextView, val name: TextView, val width: Int)
        fun score(n: String, color: Int, name: String): Score {
            val a = word(n, color, label * 1.45f); val b = word(name, color, label)   // owner 4 Dec: the whole score in its colour
            return Score(a, b, widthOf(a) + dp(4) + widthOf(b) + dp(17))
        }
        val imdb = scores?.imdb?.let { score(it, androidx.core.content.ContextCompat.getColor(activity, R.color.g_imdb), "IMDb") }
        val critics = scores?.tomatoes?.let { score("$it%", androidx.core.content.ContextCompat.getColor(activity, if (it >= 60) R.color.g_fresh else R.color.g_rotten), "critics") }   // under 60%: rotten green, as before 2 Dec

        // In English like the rest of the line, whatever language the provider wrote it in ("دراما": Drama).
        val genre = saved?.genres?.split(',')?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let { g -> runCatching { CategoryMap.read(g, item.type).genres.firstOrNull() }.getOrNull() ?: g }
        // A film being watched: its running time is never shorter than the time left the line under it says, which is
        // read from the file itself (TV 4 Dec: "1h 45m" above "1 h 46 min left" on a film barely started).
        val running = if (item.type == ContentType.MOVIE) maxOf(saved?.minutes ?: 0, item.note?.let { ContinueCard.minutesLeft(it) } ?: 0) else saved?.minutes ?: 0
        val facts = HeroFacts.line(item.type == ContentType.SERIES, kindSaid, saved?.year?.takeIf { it > 0 }?.toString() ?: item.year, genre, languages, extraChips, minutes(running))
        val badge = HeroFacts.badge(quality, plainFacts)?.let { badgeOf(it) }
        val gap = dp(10)
        val dot = widthOf(word("\u00b7")) + gap * 2
        val views = facts.map { word(it.text) }
        // The line's room: its place on this page (620 dp on Home). The critics' score gives way after the year.
        val room = ((chips.parent as? View)?.layoutParams?.width?.takeIf { it > 0 } ?: (chips.parent as? View)?.width?.takeIf { it > 0 } ?: dp(620)) -
            (badge?.let { widthOf(it) + dp(14) } ?: 0) - (imdb?.width ?: 0) + dot
        val keep = HeroFacts.keep(facts.map { it.gives } + listOfNotNull(critics?.let { HeroFacts.CRITICS }), views.map { widthOf(it) + dot } + listOfNotNull(critics?.width), room)
        fun add(s: Score) { put(s.number, 0); put(s.name, dp(4)); (s.name.layoutParams as LinearLayout.LayoutParams).rightMargin = dp(17) }
        imdb?.let { add(it) }
        if (critics != null && facts.size in keep) add(critics)
        var first = true
        for (k in keep) if (k < facts.size) {
            if (!first) { put(word("\u00b7", 0xFF6F788A.toInt()), gap); put(views[k], gap) } else put(views[k], 0)
            first = false
        }
        badge?.let { put(it, if (first) 0 else dp(14)) }
        chips.addView(line, ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })
    }

    /** The title it showed is gone (removed from Continue watching): the page gives it another. */
    fun forget() {
        art.removeCallbacks(follow)
        job?.cancel()
        pictureJob?.cancel()
        waiting = null
        shown = null
        pictureFor = null
        pendingFill = null
    }

    /** The screen is in front again: a title the highlight had moved to just before it left (a quick OK) is shown (fd31). */
    fun resume() {
        if (waiting == null || pendingFill != null) return
        art.removeCallbacks(follow)
        art.postDelayed(follow, restMs)
    }

    /** The screen left the front: nothing is loaded for it any more. */
    fun stop() {
        art.removeCallbacks(follow)
        job?.cancel()
        pictureJob?.cancel()
        // A picture still on its way is asked for again next time.
        if (!pictureSettled) pictureFor = null
    }
}
