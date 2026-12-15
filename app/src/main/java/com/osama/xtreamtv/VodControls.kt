package com.osama.xtreamtv

import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.Player
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Movie / episode controls (view_vod_controls.xml): titles top-left, clock top-right,
 * light shade, timeline and a centred button row. Fades in and out, hides itself
 * 5 s after the last key press, and can show just the title when a video starts.
 */
class VodControls(private val root: View, private val host: Host) {

    interface Host {
        val player: Player?
        /** Playback position, or where a seek still in progress is going. */
        fun positionMs(): Long = player?.currentPosition ?: 0
        fun seekBy(deltaMs: Long)
        fun togglePlay()
        fun previousEpisode()
        fun nextEpisode()
        fun openEpisodes()
        fun openTracks()
        fun openSettings()
        /** The title's other copies (quality and language). */
        fun openVersions() {}
        /** The sound heard and the subtitles shown now (null: not known; subtitles "Off" shows no chip). */
        fun soundNow(): String? = null
        fun subtitlesNow(): String? = null
        /** Controls went away: give focus back to the video. */
        fun onControlsHidden()
        /** The buttons and timeline are on the screen, or no longer: the subtitles step over them. */
        fun onBottomShown(shown: Boolean) {}
        /** A toolbar button was pressed (close an open panel first). */
        fun beforeAction() {}
    }

    companion object {
        private const val FADE_MS = GlintMotion.CONTROLS_FADE
        private const val TITLE_ONLY_MS = 3_000L
        private const val TIMELINE_STEP_MS = 10_000L
        private val CLOCK get() = Clock.fmt()
    }

    private val shadeBottom: View = root.findViewById(R.id.vc_shade_bottom)
    private val bottom: View = root.findViewById(R.id.vc_bottom)
    private val title: TextView = root.findViewById(R.id.vc_title)
    private val episode: TextView = root.findViewById(R.id.vc_episode)
    private val logo: ImageView = root.findViewById(R.id.vc_logo)
    private val chips: android.widget.LinearLayout = root.findViewById(R.id.vc_chips)
    private val hint: TextView = root.findViewById(R.id.vc_hint)
    private val tracks: TextView = root.findViewById(R.id.vc_tracks)
    private val clock: TextView = root.findViewById(R.id.vc_clock)
    private val ends: TextView = root.findViewById(R.id.vc_ends)
    private val meta: TextView = root.findViewById(R.id.vc_meta)
    private val upNext: View = root.findViewById(R.id.vc_upnext)
    private val upNextTitle: TextView = root.findViewById(R.id.vc_upnext_title)
    private val position: TextView = root.findViewById(R.id.vc_position)
    private val remaining: TextView = root.findViewById(R.id.vc_remaining)
    private val timeline: View = root.findViewById(R.id.vc_timeline)
    private val buffered: View = root.findViewById(R.id.vc_buffered)
    private val played: View = root.findViewById(R.id.vc_played)
    private val thumb: View = root.findViewById(R.id.vc_thumb)
    private val ahead: View = root.findViewById(R.id.vc_ahead)
    private val ghost: View = root.findViewById(R.id.vc_ghost)
    private val bubble: TextView = root.findViewById(R.id.vc_bubble)
    private val row: View = root.findViewById(R.id.vc_row)
    private val play: ImageView = root.findViewById(R.id.vc_play)
    private val prev: View = root.findViewById(R.id.vc_prev)
    private val next: View = root.findViewById(R.id.vc_next)
    private val episodesButton: View = root.findViewById(R.id.vc_episodes)
    private val back: View = root.findViewById(R.id.vc_back)
    private val forward: View = root.findViewById(R.id.vc_forward)

    /** Settings > Player: how long the controls stay up. */
    private val prefs = Prefs(root.context)

    /** Back and forward buttons: 10 seconds a press, the same both ways (owner, 23 Nov). */
    private fun jump(sign: Int) {
        host.seekBy(sign * SeekSteps.step(0) * 1000L)
    }
    private val autoHideMs get() = prefs.controlsHideSeconds * 1000L

    /** SEEK: only the times and the slim timeline, while Left or Right seeks with the controls hidden (picture player-04). */
    private enum class Mode { HIDDEN, TITLE, FULL, SEEK }
    private var mode = Mode.HIDDEN

    /** Full controls (not just the start-up title) are on screen. */
    val isShown: Boolean get() = mode == Mode.FULL

    /** One of the controls has focus (false right after opening them with the mouse). */
    val hasFocus: Boolean get() = root.hasFocus()

    private val hideRunnable = Runnable { hide() }
    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            if (mode != Mode.HIDDEN) root.postDelayed(this, 500)
        }
    }
    private val hideBubble = Runnable {
        if (!timeline.isFocused) {
            bubble.visibility = View.INVISIBLE
            meta.alpha = 1f; position.alpha = 1f
        }
    }

    init {
        back.setOnClickListener { host.beforeAction(); jump(-1); poke(); refresh() }
        play.setOnClickListener { host.beforeAction(); host.togglePlay(); poke(); refresh() }
        forward.setOnClickListener { host.beforeAction(); jump(1); poke(); refresh() }
        next.setOnClickListener { host.beforeAction(); host.nextEpisode(); poke() }
        tracks.setOnClickListener { host.openTracks() }
        val settings = root.findViewById<View>(R.id.vc_settings)
        settings.setOnClickListener { host.openSettings() }
        // Glint's pills: their own white highlight, none of the app's general glow; their symbols in their words' colour.
        val buttons = listOf(tracks, back, play, forward, next, settings)
        for (b in buttons) b.setTag(R.id.focus_fx, true)
        // The timeline shows its highlight in its own dot and bubble: it does not grow.
        timeline.setTag(R.id.focus_fx, true)
        val ink = androidx.core.content.ContextCompat.getColorStateList(root.context, R.color.g_pill_text_video)
        Glint.setSymbol(tracks, R.drawable.ic_g_audio, ink)
        (next as? TextView)?.let { n ->
            val size = n.resources.getDimensionPixelSize(R.dimen.g_symbol)
            val d = androidx.core.content.ContextCompat.getDrawable(n.context, R.drawable.ic_g_next)?.mutate()
            d?.setBounds(0, 0, size, size)
            n.setCompoundDrawablesRelative(null, null, d, null)
            n.compoundDrawablePadding = (8 * n.resources.displayMetrics.density).toInt()
            androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(n, ink)
            n.setPadding((20 * n.resources.displayMetrics.density).toInt(), n.paddingTop, (16 * n.resources.displayMetrics.density).toInt(), n.paddingBottom)
        }

        // Timeline: focus highlight, Left/Right seek with a time bubble, Up/Down leave it.
        timeline.setOnFocusChangeListener { _, hasFocus ->
            thumb.scaleX = if (hasFocus) 1.6f else 1f
            thumb.scaleY = if (hasFocus) 1.6f else 1f
            if (hasFocus) {
                showBubble(host.positionMs())
            } else {
                endScrub()
                bubble.visibility = View.INVISIBLE
                meta.alpha = 1f; position.alpha = 1f
            }
        }
        // 16.3: on the timeline a press moves 1 minute and a hold grows the step (1, 2, then 5
        // minutes, never more than about a twentieth of the video). The marker and the time label
        // move at once; the video jumps once, on release, to the time shown (a weak TV would
        // reload the stream for every step otherwise). The normal skip elsewhere keeps Settings' jump.
        timeline.setOnKeyListener { _, keyCode, event ->
            val sign = when (keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                KeyEvent.KEYCODE_DPAD_LEFT -> -1
                else -> 0
            }
            if (sign == 0) return@setOnKeyListener false
            val p = host.player
            val duration = p?.duration?.takeIf { it != C.TIME_UNSET && it > 0 }
            if (p == null || duration == null) {
                // No known length: the old fixed step, at once.
                if (event.action == KeyEvent.ACTION_DOWN) {
                    host.seekBy(sign * TIMELINE_STEP_MS)
                    poke()
                    refresh()
                    showBubble(host.positionMs())
                }
                return@setOnKeyListener true
            }
            if (event.action == KeyEvent.ACTION_DOWN) {
                val now = android.os.SystemClock.uptimeMillis()
                // Held: four steps a second, however fast the remote repeats.
                if (event.repeatCount > 0 && now - scrubStepAt < 250) return@setOnKeyListener true
                scrubStepAt = now
                if (scrubTarget < 0) {
                    scrubFrom = p.currentPosition.coerceIn(0, duration)
                    scrubTarget = host.positionMs()
                }
                scrubTarget = (scrubTarget + sign * scrubStep(event.eventTime - event.downTime, duration)).coerceIn(0, duration - 1_000)
                poke()
                showScrub(duration)
            } else if (event.action == KeyEvent.ACTION_UP && scrubTarget >= 0) {
                val target = scrubTarget
                endScrub()
                host.seekBy(target - host.positionMs())
                poke()
                refresh()
                showBubble(target)
            }
            true
        }
        played.pivotX = 0f
        buffered.pivotX = 0f
        played.scaleX = 0f
        buffered.scaleX = 0f
        timeline.nextFocusDownId = R.id.vc_play
        for (b in buttons) b.nextFocusUpId = R.id.vc_timeline
        // The row's ends hold the highlight: Left on the first and Right on the last go nowhere.
        tracks.nextFocusLeftId = R.id.vc_tracks
        settings.nextFocusRightId = R.id.vc_settings
    }

    private var hasShelf = false

    /** Titles: series name + episode, or movie name. Episode buttons only for series. */
    fun bind(titleText: String, episodeText: String?, hasEpisodes: Boolean, hasPrevious: Boolean, hasNext: Boolean, upNextText: String?) {
        title.text = titleText
        episode.text = episodeText ?: ""
        episode.visibility = if (episodeText.isNullOrBlank()) View.GONE else View.VISIBLE
        lineStyle(film = false)
        // A film's line stays when the titles are bound again (it was cleared after it was set, 23 Nov).
        if (episodeText.isNullOrBlank() && !filmFacts.isNullOrBlank()) { episode.text = filmFacts; episode.visibility = View.VISIBLE; lineStyle(film = true) }
        // "Next episode" only where there is one; no "previous" button (the shelf reaches any episode).
        next.visibility = if (hasEpisodes && hasNext) View.VISIBLE else View.GONE
        next.contentDescription = if (upNextText.isNullOrBlank()) "Next episode" else "Next episode: $upNextText"
        // What Down opens, said in words under the row.
        this.hasEpisodes = hasEpisodes
        applyHint()
    }

    private var hasEpisodes = false
    /** A film's shelf ("More like this"), once its list is known; null: none. */
    private var filmShelf: String? = null

    fun setFilmShelf(words: String?) { filmShelf = words; applyHint() }

    private fun applyHint() {
        val words = if (hasEpisodes) "Episodes" else filmShelf
        hasShelf = words != null
        hint.text = words ?: ""
        hint.visibility = if (hasShelf && mode != Mode.SEEK) View.VISIBLE else View.INVISIBLE
        if (hint.compoundDrawablesRelative[2] == null) {
            val size = (12 * hint.resources.displayMetrics.density).toInt()
            val d = androidx.core.content.ContextCompat.getDrawable(hint.context, R.drawable.ic_g_arrow_down)?.mutate()
            d?.setBounds(0, 0, size, size); d?.alpha = 180
            hint.setCompoundDrawablesRelative(null, null, d, null)
            hint.compoundDrawablePadding = (6 * hint.resources.displayMetrics.density).toInt()
        }
    }

    /** The episode's line again, once its real name is known ("S1 · E1 · 1:23:45"). */
    fun showEpisodeLine(words: String) {
        if (words.isBlank()) return
        episode.text = words
        episode.visibility = View.VISIBLE
        lineStyle(film = false)
    }

    /**
     * An episode's line is bright (its name matters); a film's facts are small and dimmed, the title
     * page's facts style (approved picture B, 23 Nov), so the logo stays the main thing.
     */
    private fun lineStyle(film: Boolean) {
        androidx.core.widget.TextViewCompat.setTextAppearance(episode, if (film) R.style.GText_Label else R.style.GText_Body)
        episode.setTextColor(if (film) 0xFFA9ADB6.toInt() else 0xFFFFFFFF.toInt())
        (episode.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let {
            it.topMargin = (episode.resources.displayMetrics.density * (if (film) 4 else 6)).toInt(); episode.layoutParams = it
        }
    }

    /** The title's logo in place of its name, when the library has one. */
    fun showLogo(drawable: android.graphics.drawable.Drawable?) {
        if (drawable == null) { logo.visibility = View.GONE; title.visibility = View.VISIBLE; return }
        logo.setImageDrawable(drawable)
        logo.visibility = View.VISIBLE
        title.visibility = View.GONE
    }

    /** A film's line under its name ("2014 \u00b7 2 h 49 min"), where an episode has its own. */
    fun showFacts(words: String?) {
        filmFacts = words
        if (!words.isNullOrBlank() && (episode.text.isNullOrBlank() || episode.text == words)) { episode.text = words; episode.visibility = View.VISIBLE; lineStyle(film = true) }
    }

    private var filmFacts: String? = null

    /** Full controls with focus on Pause (or keep the current focus if already open). */
    val playFocused: Boolean get() = play.isFocused

    /** The same as pressing Play/Pause on screen. */
    fun pressPlay() {
        play.performClick()
    }

    fun show() {
        val wasShown = mode == Mode.FULL
        setMode(Mode.FULL)
        if (!wasShown || !row.hasFocus() && !timeline.hasFocus()) play.requestFocus()
        poke()
    }

    /** Up from the buttons goes to the timeline, Down from the timeline back to Pause. */
    fun moveFocus(keyCode: Int): Boolean {
        if (mode != Mode.FULL) return false
        return when {
            keyCode == KeyEvent.KEYCODE_DPAD_UP && row.hasFocus() -> timeline.requestFocus()
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN && timeline.hasFocus() -> play.requestFocus()
            keyCode == KeyEvent.KEYCODE_DPAD_UP && timeline.hasFocus() -> true
            // Down from the row opens what the hint under it names.
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN && row.hasFocus() -> { if (hasShelf) host.openEpisodes(); true }
            else -> false
        }
    }

    /** Only the title and clock, for a few seconds when a video starts. */
    fun showTitleOnly() {
        if (mode == Mode.FULL) return
        setMode(Mode.TITLE)
        root.removeCallbacks(hideRunnable)
        root.postDelayed(hideRunnable, TITLE_ONLY_MS)
    }

    /** At once, no fade (going into the mini player: nothing may be left over the picture). */
    fun hideNow() {
        hide()
        root.animate().cancel()
        root.alpha = 0f
        root.visibility = View.GONE
    }

    fun hide() {
        if (mode == Mode.HIDDEN) return
        val hadFocus = root.hasFocus()
        mode = Mode.HIDDEN
        host.onBottomShown(false)
        root.removeCallbacks(hideRunnable)
        root.removeCallbacks(ticker)
        bubble.visibility = View.INVISIBLE
        endScrub()
        meta.alpha = 1f; position.alpha = 1f
        root.animate().cancel()
        root.animate().alpha(0f).setDuration(FADE_MS).withLayer().withEndAction {
            if (mode == Mode.HIDDEN) root.visibility = View.GONE
        }.start()
        if (hadFocus) host.onControlsHidden()
    }

    /** While a pop-up from the controls is open (settings menu): don't hide. */
    private var held = false

    fun hold(on: Boolean) {
        held = on
        root.removeCallbacks(hideRunnable)
        if (!on) poke()
    }

    /** Any key while the controls are open: start the hide countdown again. */
    fun poke() {
        if (mode != Mode.FULL || held) return
        root.removeCallbacks(hideRunnable)
        root.postDelayed(hideRunnable, autoHideMs)
    }

    /** The slim timeline alone for a moment: a seek with the controls hidden shows where the video is going. */
    fun showSeekLine() {
        if (mode == Mode.FULL) return
        if (mode != Mode.SEEK) setMode(Mode.SEEK)
        refresh()
        root.removeCallbacks(hideRunnable)
        root.postDelayed(hideRunnable, 1_600)
    }

    private fun setMode(newMode: Mode) {
        mode = newMode
        val full = newMode == Mode.FULL
        val seek = newMode == Mode.SEEK
        bottom.visibility = if (full || seek) View.VISIBLE else View.GONE
        host.onBottomShown(full || seek)
        shadeBottom.visibility = if (full || seek) View.VISIBLE else View.GONE
        // The seek line shows nothing but the times and the timeline.
        val rest = if (seek) View.GONE else View.VISIBLE
        root.findViewById<View>(R.id.vc_top).visibility = rest
        root.findViewById<View>(R.id.vc_clock_box).visibility = rest
        root.findViewById<View>(R.id.vc_shade_top).visibility = rest
        root.findViewById<View>(R.id.vc_row_wrap).visibility = rest
        hint.visibility = if (seek) View.GONE else if (hasShelf) View.VISIBLE else View.INVISIBLE
        root.animate().cancel()
        if (root.visibility != View.VISIBLE) {
            root.alpha = 0f
            root.visibility = View.VISIBLE
        }
        root.animate().alpha(1f).setDuration(FADE_MS).withLayer().start()
        root.removeCallbacks(ticker)
        root.post(ticker)
    }

    // ---- Timeline scrubbing (16.3) ----

    /** Where the video will jump on release; -1 when no press or hold is in progress. */
    private var scrubTarget = -1L
    /** Where the video really was when the press or hold began. */
    private var scrubFrom = 0L
    private var scrubStepAt = 0L

    /** The step for a key held [heldMs]: 1 min, 2 min from 1.5 s, 5 min from 3 s; smaller for short videos. */
    private fun scrubStep(heldMs: Long, duration: Long): Long {
        val tier = when {
            heldMs < 1_500 -> 60_000L
            heldMs < 3_000 -> 120_000L
            else -> 300_000L
        }
        val cap = if (duration < 10 * 60_000L) (duration / 10).coerceAtLeast(5_000L) else maxOf(60_000L, duration / 20 / 30_000L * 30_000L)
        return minOf(tier, cap)
    }

    /** The marker, the lighter stretch and the label ("1:05:10  ·  +24 min") at the target. */
    private fun showScrub(duration: Long) {
        val width = timeline.width
        if (width <= 0) return
        val fromF = (scrubFrom.toFloat() / duration).coerceIn(0f, 1f)
        val toF = (scrubTarget.toFloat() / duration).coerceIn(0f, 1f)
        thumb.translationX = width * toF - thumb.width / 2f
        ahead.pivotX = 0f
        ahead.translationX = width * minOf(fromF, toF)
        ahead.scaleX = kotlin.math.abs(toF - fromF)
        ahead.visibility = View.VISIBLE
        ghost.translationX = width * fromF - ghost.width / 2f
        ghost.visibility = View.VISIBLE
        val diff = scrubTarget - scrubFrom
        val amount = kotlin.math.abs(diff).let { if (it < 60_000) "${it / 1000} s" else "${(it + 30_000) / 60_000} min" }
        bubble.text = "${formatDuration(scrubTarget)}  ·  ${if (diff >= 0) "+" else "−"}$amount"
        bubble.visibility = View.VISIBLE
        meta.alpha = 0f; position.alpha = 0f
        root.removeCallbacks(hideBubble)
        bubble.post {
            val x = width * toF
            bubble.translationX = (x - bubble.width / 2f).coerceIn(-bubble.width / 2f, width - bubble.width / 2f)
        }
    }

    /**
     * A finger drags the dot along the line (a tablet or a phone; owner, 14 Dec: drag and drop): the dot, the lighter
     * stretch and the time follow it at [fraction] of the line, and the video stays where it is until [drop].
     */
    fun drag(fraction: Float) {
        val p = host.player ?: return
        val duration = p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        if (scrubTarget < 0) scrubFrom = host.positionMs()
        scrubTarget = (fraction.coerceIn(0f, 1f) * duration).toLong().coerceIn(0, (duration - 1_000).coerceAtLeast(0))
        showScrub(duration)
    }

    /** The finger lets go: the video goes where the dot is ([go] false: the drag was called off). */
    fun drop(go: Boolean) {
        val target = scrubTarget
        val from = scrubFrom
        endScrub()
        root.removeCallbacks(hideBubble)
        root.postDelayed(hideBubble, 900)
        if (go && target >= 0) host.seekBy(target - from)
    }

    private fun endScrub() {
        scrubTarget = -1
        ahead.visibility = View.INVISIBLE
        ghost.visibility = View.INVISIBLE
    }

    private fun showBubble(positionMs: Long) {
        val p = host.player ?: return
        val duration = p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: return
        bubble.text = formatDuration(positionMs.coerceIn(0, duration))
        bubble.visibility = View.VISIBLE
        meta.alpha = 0f; position.alpha = 0f // the bubble sits where the "Ends at" line is
        bubble.post {
            val x = timeline.width * (positionMs.toFloat() / duration).coerceIn(0f, 1f)
            bubble.translationX = (x - bubble.width / 2f).coerceIn(-bubble.width / 2f, timeline.width - bubble.width / 2f)
        }
        root.removeCallbacks(hideBubble)
        root.postDelayed(hideBubble, 1_500)
    }

    private var shownPlaying: Boolean? = null
    private var shownFacts: List<String>? = null

    /** The copy's language, shown before the quality under the title; null when there is only one copy. */
    var language: String? = null


    /**
     * Clock, quality, times, timeline and the play/pause icon. Runs twice a second over the
     * video, so it only touches views whose content changed and never triggers a layout pass
     * for the bars (they scale instead of resizing), which would make the video stutter.
     */
    fun refresh() {
        setIfChanged(clock, CLOCK.format(Date()))
        val p = host.player ?: return
        // Three chips: the picture, the sound, the subtitles, as they really are now.
        val subs = host.subtitlesNow()?.takeIf { it != CopyChoice.OFF }
        val facts = listOfNotNull(
            Versions.qualityLabel(Versions.pictureHeight(p.videoSize.width, p.videoSize.height)),
            host.soundNow() ?: language,
            subs?.let { if (it == CopyChoice.UNNAMED) "Subtitles on" else "Subtitles: $it" },
        )
        if (facts != shownFacts) {
            shownFacts = facts
            chips.removeAllViews()
            for (f in facts) chips.addView(Glint.chip(root.context, f, bright = true),
                android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = (6 * root.resources.displayMetrics.density).toInt() })
        }
        if (mode != Mode.FULL && mode != Mode.SEEK) { setIfChanged(ends, ""); return }

        val pos = host.positionMs().coerceAtLeast(0)
        val duration = p.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        setIfChanged(position, formatDuration(pos))
        // The timeline's right end is the video's length; when it ends is a time of day, under the clock (owner, 23 Nov).
        setIfChanged(meta, if (duration != null) formatDuration(duration) else "")
        setIfChanged(ends, if (duration != null) {
            val speed = p.playbackParameters.speed.takeIf { it > 0f } ?: 1f
            "ends at " + CLOCK.format(Date(System.currentTimeMillis() + ((duration - pos) / speed).toLong()))
        } else "")
        val width = timeline.width
        if (width > 0 && duration != null) {
            val playedF = (pos.toFloat() / duration).coerceIn(0f, 1f)
            played.scaleX = playedF
            buffered.scaleX = (p.bufferedPosition.toFloat() / duration).coerceIn(0f, 1f)
            // While Left/Right is pressed or held, the marker shows the target (showScrub).
            if (scrubTarget < 0) thumb.translationX = width * playedF - thumb.width / 2f
        }
        val playing = p.playWhenReady
        if (playing != shownPlaying) {
            shownPlaying = playing
            play.setImageResource(if (playing) R.drawable.ic_g_pause else R.drawable.ic_g_play_fill)
            play.contentDescription = if (playing) "Pause" else "Play"
        }
    }

    private fun setIfChanged(view: TextView, text: String) {
        if (view.text.toString() != text) view.text = text
    }

    fun release() {
        root.removeCallbacks(hideRunnable)
        root.removeCallbacks(ticker)
        root.removeCallbacks(hideBubble)
    }
}
