package com.osama.xtreamtv

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.SpannableString
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.addCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.osama.xtreamtv.PictureCheck.Check
import com.osama.xtreamtv.PictureCheck.Own
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Picture check (approved pictures 4c, 4d, 4e of 3 Dec). The test pictures are small real videos in the app
 * (scripts/make_picture_check.py), played by the player's own renderers, so they show what films show.
 * Opened from the player's settings (Picture check) and from Settings > Player.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PictureCheckActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(Look.wrap(newBase))

    private companion object {
        const val TEXT = 0xFFF2F4F8.toInt()
        const val DIM = 0xFF9AA3B5.toInt()
        const val SOFT = 0xFFC9CFDB.toInt()
        const val FILM_FPS = 24f
    }

    private lateinit var prefs: Prefs
    private lateinit var root: FrameLayout
    private lateinit var video: PlayerView
    private lateinit var sheet: NightComfort.Sheet
    private lateinit var corners: View
    private lateinit var page: FrameLayout
    private var player: ExoPlayer? = null
    private var playing: Check? = null

    /** Null: the start page. */
    private var check: Check? = null
    private var quick = false
    /** The answer given; -1 while asked. */
    private var answer = -1
    /** Where the start page's highlight goes back to. */
    private var backTo: Check? = null
    private var facts: PictureCheck.Facts? = null
    private var factsView: LinearLayout? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun today() = System.currentTimeMillis().let { (it + java.util.TimeZone.getDefault().getOffset(it)) / 86_400_000L }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Appearance.apply(this)
        prefs = Prefs(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        root = FrameLayout(this)
        video = layoutInflater.inflate(R.layout.view_check_video, root, false) as PlayerView
        sheet = NightComfort.Sheet(this)
        corners = Corners(this)
        page = FrameLayout(this)
        for (v in listOf(video, sheet, corners, page)) root.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        savedInstanceState?.let {
            check = Check.entries.firstOrNull { c -> c.key == it.getString("check") }
            quick = it.getBoolean("quick")
            answer = it.getInt("answer", -1)
        }
        onBackPressedDispatcher.addCallback(this) { back() }
        // The video's box changes with the page: the picture size follows it.
        video.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (r - l != or - ol || b - t != ob - ot) video.post { size() } }
        show()
        lifecycleScope.launch {
            facts = withContext(Dispatchers.IO) { runCatching { TvFacts.read(this@PictureCheckActivity) }.getOrNull() }
            fillFacts()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        check?.let { outState.putString("check", it.key) }
        outState.putBoolean("quick", quick)
        outState.putInt("answer", answer)
    }

    override fun onStart() {
        super.onStart()
        SoundStep.offsetUs = prefs.soundOffsetMs * 1000L
        play()
    }

    override fun onStop() {
        super.onStop()
        stop()
        PlaybackTuning.restoreFrameRate(this)
    }

    // ---- The test video ----

    private fun source(c: Check) = when (c) {
        Check.BLACK -> R.raw.check_black
        Check.WHITE -> R.raw.check_white
        Check.FIT -> R.raw.check_fit
        Check.COLOUR -> R.raw.check_colour
        Check.SHARP -> R.raw.check_sharp
        Check.SOUND -> R.raw.check_sync
        Check.SPEAKERS -> R.raw.check_speakers
        Check.MODE, Check.NIGHT, Check.SUBTITLES -> R.raw.check_mode
    }

    private fun play() {
        val c = check ?: return stop()
        if (playing == c && player != null) return
        val p = player ?: ExoPlayer.Builder(this, PlaybackTuning.renderers(this, prefs.decoderMode == 1)).build().also {
            it.setAudioAttributes(androidx.media3.common.AudioAttributes.Builder().setUsage(androidx.media3.common.C.USAGE_MEDIA)
                .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            it.repeatMode = Player.REPEAT_MODE_ONE
            it.addListener(object : Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    Diag.log("check", "the test video did not play: ${error.errorCodeName}")
                    showToast(this@PictureCheckActivity, "The test video could not be played on this TV", android.widget.Toast.LENGTH_LONG)
                }
            })
            video.player = it
            player = it
        }
        playing = c
        p.setMediaItem(MediaItem.fromUri(Uri.parse("android.resource://$packageName/${source(c)}")))
        p.prepare()
        p.playWhenReady = true
        frameRate()
    }

    private fun frameRate() {
        if (check == Check.MODE && prefs.matchFrameRate) PlaybackTuning.matchFrameRate(this, FILM_FPS) else PlaybackTuning.restoreFrameRate(this)
    }

    private fun stop() {
        video.player = null
        player?.release()
        player = null
        playing = null
    }

    /** Screen fit shows Glint's own picture size; every other check the picture as it is. */
    private fun size() {
        val index = if (check == Check.FIT) prefs.pictureSize.coerceIn(0, PlayerActivity.PICTURE_SIZES.size - 1) else 0
        val frame = video.findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame) ?: return
        video.resizeMode = PlayerActivity.PICTURE_SIZES[index].second
        val (w, h) = PlayerActivity.pictureBox(index, video.width, video.height, 16f / 9f)
        val lp = frame.layoutParams as FrameLayout.LayoutParams
        if (lp.width != w || lp.height != h || lp.gravity != Gravity.CENTER) {
            lp.width = w
            lp.height = h
            lp.gravity = Gravity.CENTER
            frame.layoutParams = lp
        }
    }

    // ---- Moving through it ----

    private fun open(c: Check, inQuick: Boolean) {
        backTo = if (inQuick) null else c
        quick = inQuick
        check = c
        answer = -1
        show()
    }

    private fun back() {
        val c = check ?: return finish()
        if (answer >= 0) {
            answer = -1
            return show()
        }
        toOrStart(PictureCheck.before(c, quick))
    }

    private fun next() {
        val c = check ?: return
        prefs.setCheckDay(c.key, today())
        toOrStart(PictureCheck.after(c, quick))
    }

    private fun toOrStart(c: Check?) {
        if (c != null) return open(c, true)
        check = null
        answer = -1
        show()
    }

    private fun answered(i: Int) {
        // Sound in step: heard at once, and the question stays until the two come together.
        val d = if (check == Check.SOUND) PictureCheck.soundMove(i) else 0
        if (d != 0) return sound(d)
        answer = i
        show()
    }

    private fun sound(d: Int) {
        prefs.soundOffsetMs = SoundStep.next(prefs.soundOffsetMs, d)
        SoundStep.offsetUs = prefs.soundOffsetMs * 1000L
        refresh()
    }

    // ---- The pages ----

    private fun show() {
        lines.clear()
        page.removeAllViews()
        factsView = null
        val c = check
        video.visibility = if (c == null) View.GONE else View.VISIBLE
        corners.visibility = if (c == null || c.full) View.GONE else View.VISIBLE
        sheet.visibility = View.GONE
        video.subtitleView?.setCues(emptyList())
        if (c == null) {
            root.background = obtainStyledAttributes(intArrayOf(R.attr.appBackground)).let { a -> a.getDrawable(0).also { a.recycle() } }
            PlaybackTuning.restoreFrameRate(this)
            stop()
            startPage()
            return
        }
        root.setBackgroundColor(0xFF000000.toInt())
        for (view in listOf<View>(video, sheet, corners)) view.layoutParams =
            if (c.full) FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            else FrameLayout.LayoutParams(dp(706), dp(397)).apply { leftMargin = dp(49); topMargin = dp(113) }
        size()
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) play()
        stepPage(c)
        own()
    }

    private fun startPage() {
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        fun at(v: View, x: Int, y: Int, w: Int = wrap, h: Int = wrap) =
            page.addView(v, FrameLayout.LayoutParams(w, h).apply { leftMargin = dp(x); topMargin = dp(y) })
        at(text("Picture check", 27f, TEXT, light = true), 49, 30)
        at(text("Do it in the evening, with the light you usually watch in", 14.5f, DIM), 49, 70)
        val start = Glint.pill(this, "Start", R.drawable.ic_g_play_fill).apply { setOnClickListener { open(PictureCheck.QUICK.first(), true) } }
        at(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(18), dp(24), dp(12))
            background = GradientDrawable(GradientDrawable.Orientation.BL_TR, intArrayOf(0xFF111419.toInt(), 0xFF111419.toInt(), 0xFF162346.toInt())).apply {
                cornerRadius = dp(17).toFloat()
                setStroke(dp(1), 0x1FFFFFFF)
            }
            addView(text("Quick check", 21f, TEXT, light = true))
            addView(text("4 steps, about 2 minutes", 14.5f, DIM).apply { setPadding(0, dp(4), 0, dp(12)) })
            addView(start, LinearLayout.LayoutParams(wrap, wrap))
        }, 49, 104, dp(512), dp(150))
        val rows = LinkedHashMap<Check, View>()
        fun add(c: Check, x: Int, y: Int, w: Int, number: String?, symbol: Int, value: String? = null) { rows[c] = row(c, number, symbol, value).also { at(it, x, y, dp(w), dp(40)) } }
        PictureCheck.QUICK.forEachIndexed { i, c -> add(c, 49, 268 + i * 45, 512, "${i + 1}", 0) }
        at(text("Glint's own look", 17.5f, TEXT, light = true), 49, 456)
        add(Check.NIGHT, 49, 489, 512, null, R.drawable.ic_g_moon, NightComfort.NAMES[NightComfort.active(prefs)])
        add(Check.SUBTITLES, 49, 534, 512, null, R.drawable.ic_g_subtitles, if (prefs.subtitleBackground) "Soft box" else "No box")
        at(text("More checks, when you want them", 17.5f, TEXT, light = true), 625, 118)
        val symbols = listOf(R.drawable.ic_g_eye, R.drawable.ic_g_gem, R.drawable.ic_g_audio, R.drawable.ic_g_audio)
        PictureCheck.MORE.forEachIndexed { i, c -> add(c, 625, 156 + i * 45, 526, null, symbols[i]) }
        factsView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(23), dp(18), dp(23), dp(18))
            background = GradientDrawable().apply { cornerRadius = dp(17).toFloat(); setColor(0xFF111419.toInt()); setStroke(dp(1), 0x1FFFFFFF) }
        }.also { at(it, 625, 369, dp(526), dp(150)) }
        fillFacts()
        at(text("Glint never changes your TV. What it sets here is its own: sound in step, frame rate, picture size, night comfort and subtitles.", 14f, DIM), 49, 596)
        // Two columns: Right from Start opens the first of "More checks"; a column's last line is its end.
        val more = PictureCheck.MORE.mapNotNull { rows[it] }
        for (v in rows.values) if (v.id == View.NO_ID) v.id = View.generateViewId()
        more.firstOrNull()?.let { start.nextFocusRightId = it.id }
        more.lastOrNull()?.let { it.nextFocusDownId = it.id }
        rows[Check.SUBTITLES]?.let { it.nextFocusDownId = it.id }
        val focus = backTo?.let { rows[it] } ?: start
        focus.post { focus.requestFocus() }
    }

    private fun fillFacts() {
        val box = factsView ?: return
        box.removeAllViews()
        box.addView(text("What this TV can show", 13f, DIM).apply { setPadding(0, 0, 0, dp(9)) })
        val f = facts ?: return
        box.addView(text(PictureCheck.screenWords(f), 16.5f, TEXT))
        box.addView(text(PictureCheck.soundWords(f), 16.5f, TEXT).apply { setPadding(0, dp(5), 0, 0) })
        box.addView(text(PictureCheck.bestWords(f), 14f, DIM).apply { setPadding(0, dp(9), 0, 0) })
    }

    private fun symbol(id: Int) = ImageView(this).apply {
        setImageResource(id)
        imageTintList = ink()
        isDuplicateParentStateEnabled = true
    }

    private fun row(c: Check, number: String?, symbol: Int, value: String?): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(19), 0, dp(19), 0)
        background = pillFill(0x0AFFFFFF)
        makeFocusable(this)
        contentDescription = c.title
        if (number != null) addView(tinted(text(number, 16.5f, DIM)), LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT))
        else addView(symbol(symbol), LinearLayout.LayoutParams(dp(17), dp(17)).apply { rightMargin = dp(15) })
        addView(tinted(text(c.title, 16.5f, TEXT)), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val done = if (c.settingOnly) null else PictureCheck.doneWords(prefs.checkDay(c.key), today())
        (value ?: done)?.let { addView(tinted(text(it, 14f, DIM))) }
        if (done != null) addView(symbol(R.drawable.ic_g_check), LinearLayout.LayoutParams(dp(16), dp(16)).apply { leftMargin = dp(9) })
        setOnClickListener { open(c, false) }
    }

    private fun stepPage(c: Check) {
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val place = if (quick) "Quick check  ·  ${PictureCheck.QUICK.indexOf(c) + 1} of ${PictureCheck.QUICK.size}" else if (c.settingOnly) "Glint's own setting" else "Picture check"
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (c.full) {
            // Over the video: in the circle (Screen fit) or at the right (Sharpness).
            panel.setPadding(dp(22), dp(16), dp(22), dp(16))
            panel.background = GradientDrawable().apply { cornerRadius = dp(17).toFloat(); setColor(0xFF0B0D11.toInt()) }
            panel.addView(text("${c.title}  ·  $place", 13f, DIM).apply { setPadding(0, 0, 0, dp(8)) })
            page.addView(panel, FrameLayout.LayoutParams(dp(364), wrap, if (c == Check.FIT) Gravity.CENTER else Gravity.CENTER_VERTICAL or Gravity.END).apply { if (c != Check.FIT) rightMargin = dp(49) })
        } else {
            page.addView(text(c.title, 27f, TEXT, light = true), FrameLayout.LayoutParams(wrap, wrap).apply { leftMargin = dp(49); topMargin = dp(30) })
            page.addView(text(place, 14f, DIM), FrameLayout.LayoutParams(wrap, wrap).apply { leftMargin = dp(49); topMargin = dp(70) })
            page.addView(text(c.note, 15.5f, SOFT).apply { setLineSpacing(0f, 1.3f) }, FrameLayout.LayoutParams(dp(706), wrap).apply { leftMargin = dp(49); topMargin = dp(526) })
            page.addView(panel, FrameLayout.LayoutParams(dp(357), wrap).apply { leftMargin = dp(794); topMargin = dp(113) })
        }
        val focus = if (answer < 0) question(panel, c) else verdict(panel, c)
        focus.post { focus.requestFocus() }
    }

    private fun question(panel: LinearLayout, c: Check): View {
        panel.addView(text(c.question, 21f, TEXT, light = true).apply { setLineSpacing(0f, 1.15f); setPadding(0, 0, 0, dp(12)) })
        val made = c.answers.mapIndexed { i, a -> line(panel, a) { answered(i) } }
        if (c.own != null) ownLines(panel, c)
        if (c.settingOnly) panel.addView(Glint.pill(this, "Done", R.drawable.ic_g_check).apply { setOnClickListener { next() } }, pillSpace().apply { topMargin = dp(16) })
        if (!c.full) panel.addView(text(if (PictureCheck.before(c, quick) != null) "Back goes to the step before" else "Back leaves this check", 14f, DIM).apply { setPadding(0, dp(16), 0, 0) })
        return made.firstOrNull() ?: lines.first().first
    }

    private fun verdict(panel: LinearLayout, c: Check): View {
        val v = PictureCheck.verdict(c, answer)
        panel.addView(text(v.head, 21f, TEXT, light = true))
        val (plain, bold) = PictureCheck.bold(v.text)
        panel.addView(text(SpannableString(plain).apply { bold.forEach { setSpan(StyleSpan(android.graphics.Typeface.BOLD), it.first, it.last + 1, 0) } }, 16.5f, 0xFFDDE2EA.toInt()).apply {
            setLineSpacing(0f, 1.25f)
            setPadding(0, dp(12), 0, dp(18))
        })
        val last = PictureCheck.after(c, quick) == null
        val pills = ArrayList<View>()
        fun pill(words: String, symbol: Int, act: () -> Unit) { pills += Glint.pill(this, words, symbol).apply { setOnClickListener { act() } } }
        if (v.good) pill(if (last) "Done" else "Next", if (last) R.drawable.ic_g_check else R.drawable.ic_g_arrow_right) { next() }
        pill("Look again", R.drawable.ic_g_refresh) { answer = -1; show() }
        if (!v.good) {
            tvSettings(c)?.let { i ->
                pill("Open TV settings", R.drawable.ic_g_settings) {
                    if (runCatching { startActivity(i) }.isFailure) showToast(this, "This TV does not let Glint open its settings", android.widget.Toast.LENGTH_SHORT)
                }
            }
            pill(if (last) "Leave it" else "Leave it, next", R.drawable.ic_g_arrow_right) { next() }
        }
        pills.forEach { panel.addView(it, pillSpace()) }
        if (c.own != null && c != Check.SOUND) ownLines(panel, c)
        return pills.first()
    }

    private fun pillSpace() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }

    /** The TV's own page for it, or null when it has none Glint may open. */
    private fun tvSettings(c: Check): Intent? =
        Intent(if (c.sound) Settings.ACTION_SOUND_SETTINGS else Settings.ACTION_DISPLAY_SETTINGS).takeIf { it.resolveActivity(packageManager) != null }

    // ---- Glint's own settings ----

    /** A line and what fills its value. */
    private val lines = ArrayList<Pair<View, () -> Unit>>()
    private fun refresh() = lines.forEach { it.second() }

    private fun ownLines(panel: LinearLayout, c: Check) {
        if (!c.settingOnly) panel.addView(text("Glint's own setting", 13f, DIM).apply { setPadding(dp(14), dp(10), 0, dp(2)) })
        when (c.own) {
            Own.SOUND -> setting(panel, "Sound in step", { SoundStep.words(prefs.soundOffsetMs) }) { sound(it) }
            Own.FRAME_RATE -> setting(panel, "Match frame rate", { if (prefs.matchFrameRate) "On" else "Off" }) { prefs.matchFrameRate = !prefs.matchFrameRate; frameRate() }
            Own.SIZE -> setting(panel, "Picture size", { PlayerActivity.PICTURE_SIZES[prefs.pictureSize.coerceIn(0, PlayerActivity.PICTURE_SIZES.size - 1)].first }) {
                val n = PlayerActivity.PICTURE_SIZES.size
                prefs.pictureSize = (prefs.pictureSize.coerceIn(0, n - 1) + it + n) % n
                size()
            }
            Own.NIGHT -> {
                setting(panel, "Comfort", { NightComfort.NAMES[NightComfort.active(prefs)] }) { NightComfort.pick(prefs, (NightComfort.active(prefs) + it + 4) % 4) }
                setting(panel, "Strength", { NightComfort.STRENGTHS[prefs.nightStrength.coerceIn(0, 2)] }) { prefs.nightStrength = (prefs.nightStrength.coerceIn(0, 2) + it + 3) % 3 }
                setting(panel, "By itself", { NightComfort.fromWords(prefs.nightState.from) }) { d ->
                    val hours = NightComfort.HOURS
                    prefs.nightState = prefs.nightState.let { it.copy(from = hours[(hours.indexOf(it.from).coerceAtLeast(0) + d + hours.size) % hours.size], skip = NightComfort.NONE) }
                }
            }
            Own.SUBTITLES -> {
                setting(panel, "Size", { PlayerActivity.SUBTITLE_SIZES[prefs.subtitleSize.coerceIn(0, 3)].first }) { prefs.subtitleSize = (prefs.subtitleSize.coerceIn(0, 3) + it + 4) % 4 }
                setting(panel, "Background", { if (prefs.subtitleBackground) "Soft box" else "None" }) { prefs.subtitleBackground = !prefs.subtitleBackground }
                setting(panel, "Position", { if (prefs.subtitlePosition == 1) "Higher" else "Normal" }) { prefs.subtitlePosition = 1 - prefs.subtitlePosition.coerceIn(0, 1) }
                setting(panel, "Colour", { if (prefs.subtitleColour == 1) "Yellow" else "White" }) { prefs.subtitleColour = 1 - prefs.subtitleColour.coerceIn(0, 1) }
            }
            null -> {}
        }
    }

    /** What Night comfort and Subtitle look change on the picture now. */
    private fun own() {
        if (check == Check.NIGHT) sheet.set(NightComfort.active(prefs), prefs.nightStrength)
        if (check == Check.SUBTITLES) video.subtitleView?.let {
            PlayerActivity.subtitleStyle(it, prefs)
            it.setCues(listOf(androidx.media3.common.text.Cue.Builder().setText("This is how the subtitles look").build()))
        }
    }

    private fun setting(panel: LinearLayout, name: String, value: () -> String, change: (Int) -> Unit) {
        val words = tinted(text("", 14f, DIM))
        val set = { d: Int -> change(d); own(); refresh() }
        val v = line(panel, name, words) { set(1) }
        v.setOnKeyListener { _, code, e ->
            val d = when (code) { KeyEvent.KEYCODE_DPAD_LEFT -> -1; KeyEvent.KEYCODE_DPAD_RIGHT -> 1; else -> 0 }
            if (d != 0 && e.action == KeyEvent.ACTION_DOWN) set(d)
            d != 0
        }
        val fill = { words.text = "‹  ${value()}  ›"; v.contentDescription = "$name, ${value()}" }
        fill()
        lines += v to fill
    }

    private fun line(panel: LinearLayout, name: String, value: TextView? = null, onClick: () -> Unit): View {
        val v = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), 0, dp(14), 0)
            background = pillFill(0)
            makeFocusable(this)
            contentDescription = name
            addView(tinted(text(name, 16f, TEXT)), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            value?.let { addView(it) }
            setOnClickListener { onClick() }
        }
        panel.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)))
        return v
    }

    // ---- Small pieces ----

    private fun makeFocusable(v: View) {
        v.isFocusable = true
        v.isFocusableInTouchMode = false
        v.isClickable = true
        v.setTag(R.id.focus_fx, true)
    }

    private fun ink(): ColorStateList = ContextCompat.getColorStateList(this, R.color.g_pill_text)!!

    /** Dark words while its line is white. */
    private fun tinted(t: TextView): TextView = t.apply {
        val on = intArrayOf(android.R.attr.state_focused)
        val dark = ink().getColorForState(intArrayOf(android.R.attr.state_focused, android.R.attr.state_enabled), 0xFF0B0D11.toInt())
        setTextColor(ColorStateList(arrayOf(on, intArrayOf()), intArrayOf(dark, currentTextColor)))
        isDuplicateParentStateEnabled = true
    }

    private fun pillFill(rest: Int) = StateListDrawable().apply {
        fun fill(c: Int) = GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(c) }
        addState(intArrayOf(android.R.attr.state_focused), fill(0xF7FFFFFF.toInt()))
        addState(intArrayOf(), fill(rest))
    }

    private fun text(s: CharSequence, sp: Float, color: Int, light: Boolean = false) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        typeface = ResourcesCompat.getFont(this@PictureCheckActivity, if (light) R.font.glint_sans_light else R.font.glint_sans_regular)
        setTextColor(color)
    }

    /** Round corners over the video's box (the page behind it is black). */
    private class Corners(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF000000.toInt() }
        private val path = Path()
        init { isFocusable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            val r = 14 * resources.displayMetrics.density
            path.reset()
            path.fillType = Path.FillType.EVEN_ODD
            path.addRect(0f, 0f, w.toFloat(), h.toFloat(), Path.Direction.CW)
            path.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), r, r, Path.Direction.CW)
        }
        override fun onDraw(canvas: Canvas) = canvas.drawPath(path, paint)
    }
}

/** What the screen and the sound report (never guessed). Read off the screen's thread. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private object TvFacts {
    @Suppress("DEPRECATION")
    fun read(a: PictureCheckActivity): PictureCheck.Facts {
        val display = a.windowManager.defaultDisplay
        val now = androidx.media3.common.util.Util.getCurrentDisplayModeSize(a)
        val modes = display.supportedModes.toList()
        val width = maxOf(now.x, modes.maxOfOrNull { it.physicalWidth } ?: 0)
        val height = maxOf(now.y, modes.maxOfOrNull { it.physicalHeight } ?: 0)
        val hz = Math.round(modes.maxOfOrNull { it.refreshRate } ?: display.refreshRate)
        // Display.HdrCapabilities: 1 Dolby Vision, 2 HDR10, 3 HLG, 4 HDR10+.
        val hdr = if (Build.VERSION.SDK_INT >= 24) runCatching { display.hdrCapabilities?.supportedHdrTypes?.toSet() }.getOrNull() else null
        val sound = androidx.media3.exoplayer.audio.AudioCapabilities.getCapabilities(a, androidx.media3.common.AudioAttributes.DEFAULT, null)
        fun plays(encoding: Int) = sound.supportsEncoding(encoding)
        val atmos = plays(androidx.media3.common.C.ENCODING_E_AC3_JOC)
        val dolby = atmos || plays(androidx.media3.common.C.ENCODING_E_AC3) || plays(androidx.media3.common.C.ENCODING_AC3)
        val fourK = listOf(androidx.media3.common.MimeTypes.VIDEO_H265, androidx.media3.common.MimeTypes.VIDEO_H264).any { mime ->
            runCatching {
                androidx.media3.exoplayer.mediacodec.MediaCodecUtil.getDecoderInfos(mime, false, false)
                    .any { it.hardwareAccelerated && it.isVideoSizeAndRateSupportedV21(3840, 2160, 24.0) }
            }.getOrDefault(false)
        }
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "check: $width x $height, $hz Hz, hdr $hdr, 4K $fourK, dolby $dolby, channels ${sound.maxChannelCount}")
        return PictureCheck.Facts(width, height, hz, hdr?.contains(2), hdr?.contains(4) == true, hdr?.contains(1) == true, hdr?.contains(3) == true, fourK, dolby, atmos, sound.maxChannelCount)
    }
}
