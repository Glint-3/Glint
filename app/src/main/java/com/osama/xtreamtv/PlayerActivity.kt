package com.osama.xtreamtv

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Button
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.DefaultTrackNameProvider
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.json.JSONObject

class PlayerActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(Look.wrap(newBase))

    companion object {
        private const val EXTRA_LIVE = "live"
        private const val EXTRA_INDEX = "index"
        private const val EXTRA_URL = "url"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_KEY = "key"
        private const val EXTRA_START = "start"
        private const val OVERLAY_TIMEOUT_MS = 6_000L
        private const val TAG = "XtreamPlayer"

        fun liveIntent(context: Context, index: Int): Intent =
            Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_LIVE, true)
                .putExtra(EXTRA_INDEX, index)

        /** [askResume]: with a saved position, ask "Resume or start over" before playing. */
        fun vodIntent(
            context: Context, url: String, title: String, key: String, startMs: Long, entry: WatchEntry?,
            askResume: Boolean = true,
        ): Intent =
            Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_LIVE, false)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_KEY, key)
                .putExtra(EXTRA_START, startMs)
                .putExtra(EXTRA_ASK_RESUME, askResume)
                .apply { if (entry != null) putExtra(EXTRA_WATCH, entry.toJson().toString()) }

        /** A past programme from the TV guide (server timeshift). */
        fun catchupIntent(context: Context, url: String, title: String): Intent =
            Intent(context, PlayerActivity::class.java)
                .putExtra(EXTRA_LIVE, false)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_KEY, "catchup")
                .putExtra(EXTRA_CATCHUP, true)
                .putExtra(EXTRA_ASK_RESUME, false)

        private const val EXTRA_WATCH = "watch"
        /** Only "come back to full screen": never a new player of its own. */
        private const val EXTRA_EXPAND = "expand"
        private const val EXTRA_ASK_RESUME = "ask_resume"
        /** The sound and subtitles picked on the title page ("French", "Arabic", "Off"): this title only. */
        const val EXTRA_AUDIO = "audio_lang"
        const val EXTRA_SUBS = "subs_lang"
        /** The title page's own title, under which the sound, subtitles and version picked are kept. */
        const val EXTRA_PICK_ID = "pick_id"
        const val EXTRA_PICK_RATING = "pick_rating"
        /** The copies that did not play, when the player moved on to another by itself. */
        const val EXTRA_TRIED = "tried_copies"
        /** After a pick that changed the version: the Sound panel opens again on this line (its column and value). */
        const val EXTRA_PANEL_FOCUS = "panel_focus"

        /** "French" -> "fr"; null when not a language name. */
        /** A film's or episode's kind as the player decides it: this copy's own answer, else the provider's usual. */
        fun vodMime(prefs: Prefs, key: String): String? =
            if (prefs.streamIsHls(key) ?: prefs.vodIsHls) MimeTypes.APPLICATION_M3U8 else null

        fun isoOf(name: String?): String? {
            val n = name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return java.util.Locale.getAvailableLocales().firstOrNull { it.getDisplayLanguage(java.util.Locale.ENGLISH).equals(n, ignoreCase = true) }?.language
        }
        private const val EXTRA_CATCHUP = "catchup"
        val SUBTITLE_SIZES = listOf("Small" to 0.8f, "Medium" to 1.0f, "Large" to 1.3f, "Extra large" to 1.6f)
        // On a 16:9 video and a 16:9 TV the first three look the same, which is why the setting seemed
        // broken; the last two change the picture on every video.
        val PICTURE_SIZES = listOf(
            "Fit" to AspectRatioFrameLayout.RESIZE_MODE_FIT,
            "Fill (crop)" to AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            "Stretch" to AspectRatioFrameLayout.RESIZE_MODE_FILL,
            "4:3" to AspectRatioFrameLayout.RESIZE_MODE_FILL,
            "Zoom 125%" to AspectRatioFrameLayout.RESIZE_MODE_FILL,
        )
        private const val SEEK_HOLD_MS = 800L
        private const val SEEK_REPEAT_MS = 250L
        private const val SEEK_DOUBLE_MS = 80L
        private const val PICTURE_4_3 = 3
        private const val PICTURE_ZOOM = 4

        /** The picture's box for [index] of [PICTURE_SIZES] in a view of [width] by [height]: MATCH_PARENT when the view itself. */
        fun pictureBox(index: Int, width: Int, height: Int, ratio: Float): Pair<Int, Int> {
            var w = android.view.ViewGroup.LayoutParams.MATCH_PARENT
            var h = android.view.ViewGroup.LayoutParams.MATCH_PARENT
            if (width > 0 && height > 0) when (index) {
                PICTURE_4_3 -> {
                    w = minOf(width, height * 4 / 3)
                    h = w * 3 / 4
                }
                PICTURE_ZOOM -> {
                    // The Fit picture, 25% bigger; what goes past the screen edges is cut.
                    val fits = width.toFloat() / height > ratio
                    w = ((if (fits) height * ratio else width.toFloat()) * 1.25f).toInt()
                    h = ((if (fits) height.toFloat() else width / ratio) * 1.25f).toInt()
                }
            }
            return w to h
        }

        /** The subtitles' look, as chosen (the player and the Picture check). */
        fun subtitleStyle(sv: SubtitleView, prefs: Prefs) {
            sv.setApplyEmbeddedFontSizes(false)
            sv.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * SUBTITLE_SIZES[prefs.subtitleSize.coerceIn(0, 3)].second)
            // Normal sits where every player puts subtitles; Higher lifts them above words printed at the foot
            // of a copy's picture (approved 24 Nov).
            sv.setBottomPaddingFraction(if (prefs.subtitlePosition == 1) 0.2f else SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION)
            sv.setStyle(
                CaptionStyleCompat(
                    if (prefs.subtitleColour == 1) 0xFFFFE14D.toInt() else Color.WHITE,
                    if (prefs.subtitleBackground) SUBTITLE_BOX else Color.TRANSPARENT,
                    Color.TRANSPARENT,
                    CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                    Color.BLACK,
                    // Glint's own letters; Arabic ones come from the TV's, as everywhere.
                    runCatching { androidx.core.content.res.ResourcesCompat.getFont(sv.context, R.font.glint_sans_medium) }.getOrNull(),
                ),
            )
        }

        /** Resume Watching only changes after this much real playback (not from opening an item). */
        private const val WATCHED_MS = 30_000L
        private val SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)
        /** The soft box behind the words (approved 3 Dec): half black, with the outline round each letter. */
        const val SUBTITLE_BOX = 0x80000000.toInt()
        const val SUBTITLES_OFF = "off"
        /** The player on screen (full or mini); a new video closes the old one first. */
        private var current: java.lang.ref.WeakReference<PlayerActivity>? = null

        /** Test builds (STUCKTEST): make the open player read its video as frozen. */
        fun testStuck(): Boolean {
            val p = current?.get() ?: return false
            p.stuckTest = true
            return true
        }

        /** What the mini player is playing, or null when there is no mini player. */
        fun miniTitle(): String? {
            val p = current?.get() ?: return null
            if (!p.wasMini || p.isFinishing) return null
            return if (p.isLive) p.currentChannel?.name ?: "Live TV" else p.vodTitle
        }

        /**
         * Mini player back to full screen: the corner player starts itself again (brought to the
         * front of its own task), which the TV answers by expanding it.
         */
        @Suppress("UNUSED_PARAMETER")
        fun expandMini(context: Context) {
            val p = current?.get()?.takeIf { it.wasMini } ?: return
            p.startActivity(
                Intent(p, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT).putExtra(EXTRA_EXPAND, true),
            )
        }

        fun closeMini() {
            current?.get()?.takeIf { it.wasMini }?.finish()
        }
        private const val VOD_RETRIES = 5
        private const val LIVE_RETRIES = 4
        private const val STILL_WATCHING_AFTER = 3
        private val PARSE_ERRORS = setOf(
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
        )
    }

    private lateinit var api: XtreamApi
    private lateinit var prefs: Prefs
    private lateinit var playerView: PlayerView
    private lateinit var progress: View
    private lateinit var errorView: TextView
    private lateinit var overlay: View
    private lateinit var controls: VodControls
    /** The start-up title has been shown for the current video. */
    private var titleShown = false
    private lateinit var menuPanel: View
    private lateinit var menuItems: android.widget.LinearLayout
    private lateinit var channelsPanel: View
    private lateinit var channelsTitle: TextView
    private lateinit var channelsList: RecyclerView
    private lateinit var channelAdapter: PlayerChannels
    private lateinit var playFlash: TextView
    private lateinit var seekForward: View
    private lateinit var seekBack: View
    private lateinit var seekForwardText: TextView
    private lateinit var seekBackText: TextView
    private lateinit var seekForwardTime: TextView
    private lateinit var seekBackTime: TextView
    private lateinit var numberEntry: TextView

    // Resume prompt, catch-up, sleep timer, speed.
    private var askResume = true
    private var resumeAsked = false
    private var isCatchup = false
    private var sleepAtEnd = false
    private var sleepAt = 0L
    private var speed = 1f
    private val sleepNow = Runnable {
        player?.playWhenReady = false
        showToast(this, "Sleep timer: playback stopped", Toast.LENGTH_LONG)
        finish()
    }

    // Live: channel number entry, last channel, pause.
    private var numberBuffer = ""
    private val commitNumber = Runnable { commitChannelNumber() }
    private var currentChannel: StreamItem? = null
    private var currentList: List<StreamItem> = emptyList()
    private var currentListTitle: String? = null
    private var lastChannel: Triple<List<StreamItem>, StreamItem, String?>? = null
    private var liveResumedAt = 0L

    /** Back hid the prompt for this episode: don't show it again (it still moves on at the end). */
    private var nextDismissed = false
    private var swallowOkRelease = false
    private val ticker = object : Runnable {
        override fun run() {
            updateEpisodePrompts()
            playerView.postDelayed(this, 500)
        }
    }

    private var player: ExoPlayer? = null
    /** The quick menu's sleep timer ended: the film stops where it is (its place is saved as usual). */
    private val sleepTimerEnded = { runOnUiThread { player?.pause() } }
    private var isLive = false
    private var currentUrl = ""
    private var probed = false
    /** Movies / episodes: reconnect attempts after a network or server error (reset once playing). */
    private var vodRetries = 0
    /** Live: tries for the current channel after the server refused it (connection still counted). */
    private var liveRetries = 0
    private val retryLive = Runnable { playChannel(channelIndex, banner = false, retry = true) }
    /** Live TV's "Recently watched": a channel counts once it has played for [RECENT_AFTER_MS] (not while zapping past). */
    private val noteRecent = Runnable { currentChannel?.let { if (player?.isPlaying == true) prefs.noteRecentChannel(it) } }

    /**
     * After the quick retries: the channel is tried again every 10 s for as long as its error is on
     * screen, so a Wi-Fi drop longer than a few seconds ends by itself when the connection returns
     * (weekly QA 2026-11-11: the channel stayed on the error until a key was pressed).
     */
    private val keepTryingLive = Runnable {
        if (isLive && player != null && !isFinishing && errorView.visibility == View.VISIBLE) {
            Diag.log("play", "live: trying the channel again after a lost connection")
            playChannel(channelIndex, banner = false, retry = true)
        }
    }
    /** Episodes started on their own (no key pressed since): ask "Still watching?" at [STILL_WATCHING_AFTER]. */
    private var autoEpisodes = 0
    /** The unnamed subtitle track's language, read from its first words and kept for this copy; again for each video. */
    private var lettersLearned = false
    /** The last key pressed: "Play now" pressed is not the ring moving on by itself. */
    private var lastKeyAt = 0L
    /**
     * pe6 stuck detection: the video should be playing, but its place has not moved for 10 s and no
     * error came (a provider that holds the connection without sending): reconnect at the same place,
     * as for a lost connection.
     */
    private val showRing = Runnable { if (player?.playbackState == Player.STATE_BUFFERING) progress.visibility = View.VISIBLE }

    private var stuckPos = -1L
    /** When we reconnected ourselves (pe6): its loading is not a stop of the provider's (pe5). */
    private var reconnectAt = 0L
    /** Test builds: pretend the video froze (the STUCKTEST broadcast), to check the reconnect. */
    var stuckTest = false
    private var stuckAt = 0L
    private val stuckCheck = object : Runnable {
        override fun run() {
            val p = player ?: return
            playerView.postDelayed(this, STUCK_CHECK_MS)
            // Only once it has played (a slow first start is not a hang), and only when neither the place
            // nor the loaded part moves (data still arriving is a slow line, not a hang).
            val shouldMove = hadReady && p.playWhenReady && (p.playbackState == Player.STATE_BUFFERING || p.playbackState == Player.STATE_READY) &&
                errorView.visibility != View.VISIBLE && endScreen == null && !isInPictureInPictureModeCompat()
            noteLine(p)
            val pos = p.currentPosition
            // Test builds: F8-free way to see the reconnect run (STUCKTEST broadcast): the place reads as frozen.
            val mark = if (BuildConfig.GLINT_TEST && stuckTest) stuckPos else pos * 31 + p.bufferedPosition
            if (!shouldMove || mark != stuckPos) { stuckPos = mark; stuckAt = SystemClock.uptimeMillis(); return }
            if (SystemClock.uptimeMillis() - stuckAt < STUCK_AFTER_MS) return
            stuckAt = SystemClock.uptimeMillis()
            Diag.log("stuck", "no movement for ${STUCK_AFTER_MS / 1000} s at ${formatDuration(pos)} (state ${p.playbackState}): reconnecting")
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "stuck: no movement for ${STUCK_AFTER_MS / 1000} s at ${pos / 1000} s, reconnecting")
            notePill.show("Connection lost", "Reconnecting\u2026", 1, 1)
            progress.visibility = View.VISIBLE
            stuckTest = false
            reconnectAt = SystemClock.uptimeMillis()
            p.stop()
            if (pos > 0) p.seekTo(pos)
            p.prepare()
            p.playWhenReady = true
        }
    }

    private val retryVod = Runnable {
        player?.let {
            reconnectAt = SystemClock.uptimeMillis()
            it.prepare()
            // Not behind the "Continue watching" card: the video waits there until the viewer answers or the ring closes.
            it.playWhenReady = playCard.what != "Continue watching"
        }
    }
    private var vodMimeType: String? = null

    // Live state
    private var channelIndex = 0
    private var fallbackUrl: String? = null
    private var triedFallback = false

    /** pe9: still no first picture and no error: the channel's other form, once. */
    private val liveNeverStarted = Runnable {
        if (!isLive || diagPlayStart == 0L || errorView.visibility == View.VISIBLE) return@Runnable
        val fallback = fallbackUrl
        Diag.log("play", "live: no picture after ${LIVE_START_MS / 1000} s${if (!triedFallback && fallback != null) ", trying it as MPEG-TS" else ""}")
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "live: never started after ${LIVE_START_MS / 1000} s")
        if (!triedFallback && fallback != null) { triedFallback = true; playUrl(fallback) }
    }
    private var epgJob: Job? = null
    private val hideOverlay = Runnable { if (BuildConfig.GLINT_TEST) Log.i("GlintData", "live panel: hidden (time)"); overlay.visibility = View.GONE; if (::playerView.isInitialized) playerView.requestFocus() }
    /** Live TV's panel (Glint, approved 26 Nov: lt-live-zap). */
    private var liveOverlay: LiveOverlay? = null
    /** The panel was opened with OK (Down then reaches its pills); shown by a channel change it is only news (Down changes channel). */
    private var panelByOk = false

    // Save progress regularly too, so a crash or power cut doesn't lose the place.
    private val autoSave = object : Runnable {
        override fun run() {
            val p = player
            if (p != null && !isLive && p.isPlaying) saveVodPosition(p)
            playerView.postDelayed(this, 30_000)
        }
    }

    private fun controlsShown() = ::controls.isInitialized && controls.isShown
    private var hoverX = 0f
    private var hoverY = 0f
    private var lastMouseClick = 0L

    // VOD state
    private var vodUrl = ""
    private var vodTitle = ""
    private var resumeKey = ""
    private var startPosition = 0L
    private var watchEntry: WatchEntry? = null

    // Episode queue (series only): enables next/previous and the episode list.
    private var episodes: List<Episode> = emptyList()
    private var episodeIndex = -1
    private var seriesId: String? = null
    private var seriesName = ""
    private var seriesCover: String? = null
    private val hasNextEpisode get() = episodes.isNotEmpty() && episodeIndex < episodes.size - 1 && nextNotAired == null

    /**
     * "Mon 9 Nov" when the next episode in the list hasn't aired yet (MDBList's date): an empty
     * placeholder the provider lists early. The player doesn't move on to it (it only retried
     * "reconnect 1/5", 2026-11-07); null otherwise.
     */
    private val nextNotAired: String?
        get() = episodes.getOrNull(episodeIndex + 1)?.let { airsOn(it) }

    /** "Mon 9 Nov" when this listed episode hasn't aired yet (MDBList's date); null otherwise. */
    private fun airsOn(ep: Episode): String? {
        val sid = seriesId ?: return null
        val n = RatingsExtras.saved(ContentType.SERIES, sid)?.next ?: return null
        if (n.season != ep.season || n.number != ep.number || n.airAt <= System.currentTimeMillis()) return null
        return java.text.SimpleDateFormat(if (n.airAt - System.currentTimeMillis() <= 30L * 86_400_000) "EEE d MMM" else "MMMM yyyy", java.util.Locale.getDefault())
            .format(java.util.Date(n.airAt))
    }

    private val hasPreviousEpisode get() = episodes.isNotEmpty() && episodeIndex > 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A "full screen" request that didn't reach the corner player: leave that one alone.
        if (intent.getBooleanExtra(EXTRA_EXPAND, false)) return finish()
        api = Session.api(this) ?: return goToLogin()
        prefs = Prefs(this)
        // A mini player still running elsewhere: close it (one stream at a time).
        current?.get()?.takeIf { it !== this }?.finish()
        current = java.lang.ref.WeakReference(this)
        originTaskId = taskId
        Appearance.apply(this)
        setContentView(R.layout.activity_player)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        playerView = findViewById(R.id.player_view)
        // The video never takes the Lift highlight: it can be focused before the screen has its size (so the
        // full-screen guard in FocusFx misses it), and a raised video covered the live panel (26 Nov).
        playerView.setTag(R.id.focus_fx, true)
        progress = findViewById(R.id.progress)
        errorView = findViewById(R.id.error)
        overlay = findViewById(R.id.overlay)
        controls = VodControls(findViewById(R.id.vod_controls), controlsHost)
        menuPanel = findViewById(R.id.player_menu)
        window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { _, now ->
            if (now == null) return@addOnGlobalFocusChangeListener
            fun inside(panel: View): Boolean {
                var v: View? = now
                while (v != null) {
                    if (v === panel) return true
                    v = v.parent as? View
                }
                return false
            }
            if (menuPanel.visibility == View.VISIBLE && !inside(menuPanel)) closeMenu(refocus = false)
        }
        menuItems = findViewById(R.id.player_menu_items)
        placeMenuPanel()
        channelsPanel = findViewById(R.id.channels_panel)
        channelsTitle = findViewById(R.id.channels_title)
        channelsList = findViewById(R.id.channels_list)
        playFlash = findViewById(R.id.play_flash)
        seekForward = findViewById(R.id.seek_forward)
        seekBack = findViewById(R.id.seek_back)
        styleSeekBubbles()
        seekForwardText = findViewById(R.id.seek_forward_text)
        seekBackText = findViewById(R.id.seek_back_text)
        seekForwardTime = findViewById(R.id.seek_forward_time)
        seekBackTime = findViewById(R.id.seek_back_time)
        numberEntry = findViewById(R.id.number_entry)
        applySubtitleStyle()
        applyPictureSize()
        playerView.addOnLayoutChangeListener { v, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) v.post { applyPictureSize() }
        }

        isLive = intent.getBooleanExtra(EXTRA_LIVE, false)
        if (isLive) {
            if (Session.zapList.isEmpty()) return finish()
            channelIndex = (savedInstanceState?.getInt(EXTRA_INDEX) ?: intent.getIntExtra(EXTRA_INDEX, 0))
                .coerceIn(0, Session.zapList.size - 1)
            playerView.useController = false
            setupChannelPanel()
            liveOverlay = LiveOverlay(this, overlay as android.widget.FrameLayout, object : LiveOverlay.Host {
                override fun channels() { overlay.visibility = View.GONE; openChannels() }
                override fun guide() { overlay.visibility = View.GONE; openGuide() }
                override fun favourite(): Boolean = currentChannel?.let { prefs.toggleFavorite(it) } ?: false
                // (The three-column Sound panel for live channels is the next part of step 3.)
                override fun sound() { overlay.visibility = View.GONE; openLiveSoundPanel() }
            })
        } else {
            vodUrl = intent.getStringExtra(EXTRA_URL) ?: return finish()
            vodTitle = intent.getStringExtra(EXTRA_TITLE) ?: ""
            resumeKey = intent.getStringExtra(EXTRA_KEY) ?: vodUrl
            startPosition = intent.getLongExtra(EXTRA_START, 0L)
            watchEntry = intent.getStringExtra(EXTRA_WATCH)?.let {
                try { watchEntryFromJson(JSONObject(it)) } catch (e: Exception) { null }
            }
            isCatchup = intent.getBooleanExtra(EXTRA_CATCHUP, false)
            askResume = intent.getBooleanExtra(EXTRA_ASK_RESUME, true)
            if (!isCatchup) loadVersions()
            // Catch-up streams are plain MPEG-TS; the HLS guess only applies to movies/episodes.
            // This copy's own answer when it was played before; else the provider's usual kind.
            val known = if (isCatchup) false else prefs.streamIsHls(resumeKey)
            if (known ?: (prefs.vodIsHls && !isCatchup)) vodMimeType = MimeTypes.APPLICATION_M3U8
            // Settings > Player: movies and episodes in another player app.
            if (!isCatchup && prefs.vodPlayer != 0) {
                if (ExternalPlayer.open(this, prefs.vodPlayer, vodUrl, vodTitle, startPosition)) {
                    watchEntry?.let { prefs.saveProgress(it.copy(position = startPosition, updated = System.currentTimeMillis())) }
                    finish()
                    return
                }
                showToast(this, "${ExternalPlayer.PLAYERS.getOrNull(prefs.vodPlayer)?.first ?: "That player"} isn't installed. Playing here.", Toast.LENGTH_LONG)
            }
            // Our own controls (VodControls) replace the standard ones.
            playerView.useController = false
            // After using the mouse, the first remote key only leaves touch mode and focuses the
            // video; with the controls open, pass that focus on to Pause.
            playerView.setOnFocusChangeListener { _, hasFocus -> if (hasFocus && controlsShown()) controls.show() }
            // Mouse click on the video shows / hides them (PlayerView ignores clicks without its controller).
            playerView.setOnTouchListener { v, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_UP) {
                    v.performClick()
                    lastMouseClick = SystemClock.uptimeMillis()
                    hoverX = ev.x
                    hoverY = ev.y
                    when {
                        menuPanel.visibility == View.VISIBLE -> closeMenu()
                        controlsShown() -> controls.hide()
                        else -> controls.show()
                    }
                }
                true
            }
            playerView.requestFocus()
            setupVodChrome()
            resetEpisodePrompts()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    menuPanel.visibility == View.VISIBLE -> closeMenu()
                    channelsPanel.visibility == View.VISIBLE -> closeChannels()
                    isLive && overlay.visibility == View.VISIBLE -> overlay.visibility = View.GONE
                    !isLive && controlsShown() -> controls.hide()
                    // Back from the corner to full screen: close and show the app underneath.
                    restoredFromMini -> closeToApp()
                    else -> finish()
                }
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(EXTRA_INDEX, channelIndex)
    }

    override fun onStart() {
        super.onStart()
        GlintIdle.onSleepTimer = sleepTimerEnded
        if (!::playerView.isInitialized) return
        // Back from the TV guide with a channel picked.
        Session.pendingChannel?.let { index ->
            Session.pendingChannel = null
            if (isLive) channelIndex = index.coerceIn(0, (Session.zapList.size - 1).coerceAtLeast(0))
        }
        initPlayer()
        playerView.removeCallbacks(nightTick)
        nightTick.run()
        if (!isLive) {
            playerView.postDelayed(autoSave, 30_000)
            playerView.post(ticker)
        }
    }

    override fun onPause() {
        super.onPause()
        // Save here, not only in onStop: the previous screen resumes before this one stops.
        val p = player
        if (p != null && !isLive) { saveVodPosition(p); keepPlayed(p) }
    }

    override fun onStop() {
        super.onStop()
        if (::playerView.isInitialized) playerView.removeCallbacks(nightTick)
        if (GlintIdle.onSleepTimer === sleepTimerEnded) GlintIdle.onSleepTimer = null
        RatingsFill.player(false, false, false)
        // The mini player was closed (or the TV went to its home screen): stop for good.
        if (wasMini) {
            wasMini = false
            finish()
        }
        if (::playerView.isInitialized) {
            playerView.removeCallbacks(autoSave)
            playerView.removeCallbacks(ticker)
        }
        releasePlayer()
    }

    private fun initPlayer() {
        if (player != null) return
        // The film opened ahead while Play was highlighted (PlayerWarm), when it is this very one;
        // else a player built now. Both are built by the same rules.
        val warm = if (!isLive && !isCatchup && startedWarm.not()) PlayerWarm.take(vodUrl, vodMimeType) else null
        startedWarm = true
        warmed = warm != null
        val p = warm ?: PlayerWarm.build(this, prefs, isLive).first
        p.addListener(playerListener)
        p.addListener(diagPlayer)
        p.addAnalyticsListener(diagVideo)
        applyTrackPreferences(p)
        SoundStep.offsetUs = prefs.soundOffsetMs * 1000L
        loadWordsStep()
        // pe3: the player's own place (it never waits; the lower kinds let go when it starts).
        if (!holdsStream) { Streams.tryOpen(Streams.Kind.PLAYER); holdsStream = true }
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "connections: account allows ${Streams.limit()}, in use ${Streams.inUse()}")
        // Jumps land on the exact second asked (owner, 23 Nov: +10 s must be +10 s; the 2-second
        // tolerance tried for pe7 made jumps land a little before or after).
        if (!isLive) p.setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
        seekMode.reset()
        player = p
        stuckAt = 0L; stuckPos = -1L
        playerView.removeCallbacks(stuckCheck)
        if (!isLive) playerView.postDelayed(stuckCheck, STUCK_CHECK_MS)
        mediaSession = try {
            // A mini player may still be closing: each player gets its own session id.
            androidx.media3.session.MediaSession.Builder(this, p).setId("player-${System.identityHashCode(this)}").build()
        } catch (e: Exception) {
            null
        }
        playerView.player = if (isLive) p else EpisodeAwarePlayer(p)

        if (isLive) playChannel(channelIndex) else startVod()
    }

    /** Only the screen's first player may be the one opened ahead; a rebuilt one (another copy, a retry) starts itself. */
    private var startedWarm = false
    private var warmed = false

    private fun startVod() {
        val p = player ?: return
        cancelPendingSeek()
        // pe5: each video (another episode, another copy) counts its own stops.
        writeHealth()
        if (seekMode.fast) player?.setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
        seekMode.reset()
        stalls = 0
        stallAt = 0
        // Review 24 Nov: each video has its own first start (a slow open of the next episode is not a
        // hang), and a jump asked during the last video is not this one's.
        hadReady = false
        watchedBefore = prefs.isWatched(resumeKey)
        seekAskedAt = 0
        stuckAt = 0L; stuckPos = -1L
        slowOffered = false
        autoSubsDone = false
        lettersLearned = false
        slowWindows = 0
        slowHintShown = false
        lineFrom = 0L
        currentUrl = vodUrl
        // Settings > Player > "Start from the beginning" (an explicit Resume button still resumes).
        if (askResume && !resumeAsked && startPosition > 5_000 && prefs.resumeMode == 2) startPosition = 0
        val ahead = warmed
        warmed = false
        if (!ahead) p.setMediaItem(mediaItem(vodUrl, vodMimeType))
        diagPlayStart = SystemClock.elapsedRealtime()
        if (ahead) {
            // Already open and holding its first seconds: only the place, when it is not the one asked.
            if (kotlin.math.abs(p.currentPosition - startPosition) > 2_000) p.seekTo(startPosition)
            // What it reported before this screen was listening.
            if (p.currentTracks.groups.isNotEmpty()) diagPlayer.onTracksChanged(p.currentTracks)
        } else {
            if (startPosition > 0) p.seekTo(startPosition)
            p.prepare()
        }
        p.setPlaybackSpeed(speed)
        if (askResume && !resumeAsked && startPosition > 5_000 && prefs.resumeMode == 0) {
            resumeAsked = true
            p.playWhenReady = false
            showResumeCard()
        } else {
            // Back after Home or standby: a paused film stays paused, and nothing plays behind the end screen
            // (review 10 Dec: a finished film began again from 0:00 with sound under "You finished").
            p.playWhenReady = !pausedAtStop
        }
        pausedAtStop = false
        // Once per video (review 10 Dec: with "From the start" every return to the player began at 0:00 again,
        // and a film begun at 0 showed the Continue card after Picture check).
        resumeAsked = true
        // Opened ahead and already playable: it said READY before this screen was listening, so the
        // start is marked now (review 24 Nov: else stuck detection and the stop count stayed off).
        if (ahead && p.playbackState == Player.STATE_READY) playerListener.onPlaybackStateChanged(Player.STATE_READY)
    }

    // ---- The player's cards (approved pictures player-12 and player-22; owner, 23 Nov) ----

    private val playCard by lazy { PlayCard(this, findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.widget.FrameLayout) }

    /** An episode's still from the library, for a card's picture; null when it has none. */
    private suspend fun episodeArt(e: Episode): TitleExtras.Episode? {
        val item = titleItem() ?: return null
        val number = e.number ?: return null
        return runCatching { TitlePageData.season(item, e.season) }.getOrDefault(emptyList()).firstOrNull { it.number == number }
    }

    private fun stillUrl(t: TitleExtras.Episode?) = t?.still?.let { "https://image.tmdb.org/t/p/w300$it" }

    /**
     * "Continue watching": shown when a started title is opened from outside its own page (Home's
     * row, the quick menu); the page's own Continue button already says where it stopped. The ring
     * round Continue closes in 8 seconds and the video then goes on by itself. Back leaves the player.
     */
    private fun showResumeCard() {
        val pos = startPosition
        val total = watchEntry?.duration?.takeIf { it > 0 }
        val ep = episodes.getOrNull(episodeIndex)
        val left = total?.let { ((it - pos).coerceAtLeast(0) + 59_999) / 60_000 }
        val line = "Stopped at ${formatDuration(pos)}" + (left?.let { "  ·  $it min left" } ?: "")
        val name = if (ep != null) TextRules.line(listOfNotNull(ep.number?.toString(), EpisodeRow.realName(ep.title))).ifEmpty { vodTitle } else vodTitle
        if (::controls.isInitialized) controls.showTitleOnly()
        playCard.show(PlayCard.Content(
            what = "Continue watching", name = name, line = line,
            picture = titleItem()?.let { GlintArt.known(this, it)?.backdropUrl } ?: watchEntry?.image,
            watched = total?.let { pos.toFloat() / it },
            main = "Continue", second = "Start over", secondSymbol = R.drawable.ic_g_replay, ringMs = 8_000,
            onMain = { player?.playWhenReady = true },
            onSecond = { player?.let { it.seekTo(0); startPosition = 0; it.playWhenReady = true } },
            onBack = { finish() },
        ))
        // An episode's own picture and name, when the library has them.
        if (ep != null) lifecycleScope.launch {
            val t = episodeArt(ep) ?: return@launch
            if (playCard.what != "Continue watching") return@launch
            playCard.picture(stillUrl(t))
            // Its real name from the library: "2 · Please Remain Calm", not the number alone.
            EpisodeRow.realName(t.name)?.let { playCard.words("${t.number}  ·  $it", null) }
        }
    }

    /**
     * "Next episode", in an episode's last seconds: the ring round Play now closes in 10 seconds and
     * the next episode then starts by itself. "Watch credits" and Back only put the card away: the
     * video runs to its very end and the next episode starts then (the app cannot know where the
     * credits begin, so it never cuts them off).
     */
    private fun showNextCard(next: Episode) {
        if (playCard.what == "Next episode") return
        countAsWatched()
        val number = next.number
        playCard.show(PlayCard.Content(
            what = "Next episode",
            name = TextRules.line(listOfNotNull(number?.toString(), EpisodeRow.realName(next.title))).ifEmpty { next.label() },
            line = null, picture = next.image, watched = null,
            main = "Play now", second = "Watch credits", secondSymbol = 0, ringMs = 10_000,
            onMain = {
                // The ring moving on by itself counts towards "Still watching?" like an episode's end (review
                // 24 Nov: with the ring nothing reached the end, and a series played on all night).
                if (SystemClock.uptimeMillis() - lastKeyAt > 1_500) autoEpisodes++
                if (autoEpisodes >= STILL_WATCHING_AFTER) { playCard.hide(); player?.playWhenReady = false; askStillWatching() }
                else if (hasNextEpisode) playEpisodeAt(episodeIndex + 1)
            },
            onSecond = { nextDismissed = true },
            onBack = { nextDismissed = true },
        ))
        lifecycleScope.launch {
            val t = episodeArt(next) ?: return@launch
            if (playCard.what != "Next episode") return@launch
            // Its real name, length and picture from the library, the ring going on from where it is.
            // TMDB's still first, as on the title page.
            stillUrl(t)?.let { playCard.picture(it) }
            val real = EpisodeRow.realName(t.name) ?: EpisodeRow.realName(next.title)
            playCard.words(real?.let { "${t.number}  ·  $it" }, lengthText(t.minutes, long = true))
        }
    }

    /** With the title, which the TV shows for the mini player ("now playing"). */
    private fun mediaItem(url: String, mimeType: String?): MediaItem =
        MediaItem.Builder().setUri(url)
            .apply { if (mimeType != null) setMimeType(mimeType) }
            .setMediaMetadata(
                androidx.media3.common.MediaMetadata.Builder()
                    .setTitle(if (isLive) currentChannel?.name ?: "" else vodTitle)
                    .setDisplayTitle(if (isLive) currentChannel?.name ?: "" else vodTitle)
                    .build(),
            )
            .build()

    /** Tells the TV what is playing (title in the mini player's corner box). */
    private var mediaSession: androidx.media3.session.MediaSession? = null

    /** Settings > Player > Match frame rate: once per stream, when the frame rate is known. */
    private var frameRateFor: String? = null

    /** Frame rate measured from the decoded frames (streams that don't state it). */
    private var measuredFps = 0f
    private var fpsProbe: androidx.media3.exoplayer.video.VideoFrameMetadataListener? = null

    private fun applyFrameRate() {
        if (!prefs.matchFrameRate) return
        val p = player as? ExoPlayer ?: return
        if (frameRateFor == currentUrl) return
        val stated = p.videoFormat?.frameRate?.takeIf { it > 1f }
        if (stated == null) {
            measureFrameRate(p)
            return
        }
        switchFrameRate(stated)
    }

    private fun switchFrameRate(fps: Float) {
        if (frameRateFor == currentUrl) return
        frameRateFor = currentUrl
        val matched = PlaybackTuning.matchFrameRate(this, fps)
        Diag.log("framerate", "${"%.3f".format(java.util.Locale.US, fps)} fps video: the TV ${if (matched) "switched to it" else "did not switch"}")
        if (matched) {
            showToast(this, "Matching ${"%.3f".format(java.util.Locale.US, fps).trimEnd('0').trimEnd('.')} fps", Toast.LENGTH_SHORT)
        }
    }

    /** Time ~40 frames, take the typical gap, and snap it to a standard rate (23.976 … 60). */
    private fun measureFrameRate(p: ExoPlayer) {
        if (fpsProbe != null) return
        val times = ArrayList<Long>()
        val url = currentUrl
        val probe = androidx.media3.exoplayer.video.VideoFrameMetadataListener { presentationTimeUs, _, _, _ ->
            synchronized(times) {
                if (times.size >= 41) return@VideoFrameMetadataListener
                times += presentationTimeUs
                if (times.size == 41) {
                    val gaps = times.sorted().zipWithNext { a, b -> b - a }.filter { it > 0 }.sorted()
                    val gap = gaps.getOrNull(gaps.size / 2) ?: return@VideoFrameMetadataListener
                    val raw = 1_000_000f / gap
                    val fps = listOf(23.976f, 24f, 25f, 29.97f, 30f, 50f, 59.94f, 60f).minByOrNull { Math.abs(it - raw) }!!
                    runOnUiThread {
                        fpsProbe?.let { (player as? ExoPlayer)?.clearVideoFrameMetadataListener(it) }
                        fpsProbe = null
                        measuredFps = fps
                        if (url == currentUrl && Math.abs(fps - raw) < 1.5f) switchFrameRate(fps)
                    }
                }
            }
        }
        fpsProbe = probe
        p.setVideoFrameMetadataListener(probe)
    }

    private var holdsStream = false

    /** The viewer had paused, or the video had ended, when the screen went away (Home, standby): it comes back paused. */
    private var pausedAtStop = false

    private fun releasePlayer() {
        if (::playerView.isInitialized) { playerView.removeCallbacks(stuckCheck); playerView.removeCallbacks(liveNeverStarted); playerView.removeCallbacks(retryVod) }
        if (holdsStream) { Streams.close(Streams.Kind.PLAYER); holdsStream = false }
        writeHealth()
        val p = player ?: return
        pausedAtStop = !isLive && (!p.playWhenReady || p.playbackState == Player.STATE_ENDED)
        if (diagDropped > 0) Diag.log("video", "dropped $diagDropped frames while playing")
        diagDropped = 0
        // A jump still waiting: save the place it was going to.
        if (seekTarget >= 0) p.seekTo(seekTarget)
        cancelPendingSeek()
        fpsProbe?.let { (p as? ExoPlayer)?.clearVideoFrameMetadataListener(it) }
        fpsProbe = null
        if (!isLive) {
            saveVodPosition(p)
            val watched = playedSoFar()
            Diag.log(
                "resume",
                if (watched >= WATCHED_MS) "Resume Watching set at ${formatDuration(p.currentPosition)}"
                else "Resume Watching unchanged: watched only ${watched / 1000} s",
            )
        }
        // This player is going away, and it won't report that it stopped.
        if (playingSince > 0) {
            playedMs += android.os.SystemClock.elapsedRealtime() - playingSince
            playingSince = 0
        }
        p.removeListener(playerListener)
        // Test builds: how long closing takes, part by part (the TV froze for seconds on Back, 21 Nov).
        val t0 = SystemClock.elapsedRealtime()
        mediaSession?.release()
        mediaSession = null
        val t1 = SystemClock.elapsedRealtime()
        p.release()
        val t2 = SystemClock.elapsedRealtime()
        player = null
        playerView.player = null
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "close: session ${t1 - t0} ms, player ${t2 - t1} ms, view ${SystemClock.elapsedRealtime() - t2} ms")
    }

    private var playedMs = 0L
    private var playingSince = 0L
    private var okPressedAt = 0L

    // pe10: one health line per video in the problem report: how it started, how often and how long it
    // stopped, frames dropped, and for how long it played.
    private var healthStartMs = -1L
    private var healthStops = 0
    private var healthStoppedMs = 0L
    private var healthDroppedFrom = 0

    private fun writeHealth() {
        if (isLive || healthStartMs < 0) return
        val kind = if (episodes.isNotEmpty()) "episode" else "movie"
        val played = playedSoFar() / 60_000
        val line = "$kind · start ${diagSecs(healthStartMs)} s · $healthStops stops ${diagSecs(healthStoppedMs)} s · " +
            "${diagDropped - healthDroppedFrom} frames dropped in $played min${Diag.title(vodTitle)}"
        Diag.log("health", line)
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "health: $line")
        healthStartMs = -1L; healthStops = 0; healthStoppedMs = 0L; healthDroppedFrom = diagDropped
    }

    private fun playedSoFar() = playedMs + if (playingSince > 0) android.os.SystemClock.elapsedRealtime() - playingSince else 0

    /** Another version is opening with this one's place: this copy is not saved behind it (review 10 Dec: it came back into Continue watching). */
    private var switching = false

    private fun saveVodPosition(p: Player) {
        if (isCatchup || switching) return
        val pos = p.currentPosition
        val duration = p.duration
        // "Finished" (owner, 23 Nov: choice A): the Next episode card or the end screen has come, or 95% is
        // played, or the last minute (last 5% for short videos). Leaving during the credits counts.
        val finished = duration != C.TIME_UNSET && duration > 0 &&
            (countedWatched || pos >= duration / 100 * 95 || pos > duration - minOf(60_000L, duration / 20))
        if (finished) {
            // Watched to the end: start from the beginning next time and drop it from Continue watching.
            markFinished()
            startPosition = 0
        } else if (pos > 5_000) {
            startPosition = pos
            // Opening an item and leaving soon after must not replace what was really being watched.
            if (playedSoFar() >= WATCHED_MS) {
                prefs.savePosition(resumeKey, pos)
                watchEntry?.let { e ->
                    val dur = if (duration != C.TIME_UNSET && duration > 0) duration else 0L
                    prefs.saveProgress(e.copy(position = pos, duration = dur, updated = System.currentTimeMillis()))
                }
            } else if (duration != C.TIME_UNSET && duration > 0) {
                // Left soon: its card keeps its place, but takes this copy's real length.
                watchEntry?.let { prefs.fixProgressLength(it.key, duration) }
            }
        }
    }

    /** Watched before this video started (a film seen again): going back from the end does not unmark it. */
    private var watchedBefore = false

    /**
     * A video is finished: out of Continue watching, marked watched, the next episode queued. The
     * other copies of the same work go too (review 24 Nov: a finished film came back at the older
     * copy's place, hidden behind this one until now).
     */
    private fun markFinished() {
        prefs.removeProgress(resumeKey)
        prefs.setWatched(resumeKey, true)
        watchEntry?.let { me ->
            val mine = ContinueRow.workOf(me)
            prefs.continueWatching(me.type).filter { it.key != resumeKey && ContinueRow.same(ContinueRow.workOf(it), mine) }
                .forEach { prefs.removeProgress(it.key) }
        }
        queueNextEpisode()
    }

    /**
     * Back from the end (Watch again, Start over, a jump back): it no longer counts as watched (review
     * 24 Nov: the film was saved as finished after 40 more minutes). Its place is saved as usual from here.
     */
    private fun uncountIfBack(p: Player) {
        if (!countedWatched || p.duration == C.TIME_UNSET || p.duration <= 0) return
        val zone = maxOf(prefs.nextCountdownSeconds * 1000L, 60_000L, p.duration / 20) + 5_000
        if (p.duration - p.currentPosition <= zone) return
        countedWatched = false
        if (!watchedBefore) prefs.setWatched(resumeKey, false)
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "no longer counted as watched: $resumeKey")
    }

    /** The Next episode card or the end screen came: this video counts as watched from now (choice A, 23 Nov). */
    private var countedWatched = false

    private fun countAsWatched() {
        if (countedWatched || isCatchup || isLive) return
        countedWatched = true
        markFinished()
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "counted as watched: $resumeKey")
    }

    /** The whole-playlist ratings fill slows down while a video plays and waits while it buffers or starts. */
    private fun fillNote() {
        val p = player
        if (p == null) RatingsFill.player(false, false, false)
        else RatingsFill.player(true, p.isPlaying, p.playbackState == Player.STATE_BUFFERING || (p.playWhenReady && p.playbackState == Player.STATE_IDLE))
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (isPlaying) {
                playingSince = now
            } else if (playingSince > 0) {
                playedMs += now - playingSince
                playingSince = 0
            }
            fillNote()
            if (BuildConfig.DEBUG && okPressedAt > 0) {
                android.util.Log.d("PlayerOk", "ok-to-state ${now - okPressedAt} ms playing=$isPlaying")
                okPressedAt = 0
            }
            scheduleScreensaver()
        }

        override fun onPlaybackStateChanged(state: Int) {
            // Test builds: every stop and start with what was loaded ahead (24 Nov root-cause hunt).
            if (BuildConfig.GLINT_TEST && !isLive) player?.let { pl ->
                val now = SystemClock.uptimeMillis()
                if (state == Player.STATE_BUFFERING) { probeStopAt = now; android.util.Log.i("GlintPlayer", "stop: at ${pl.currentPosition / 1000} s, loaded ahead ${(pl.bufferedPosition - pl.currentPosition) / 1000.0} s, playing ${pl.playWhenReady}") }
                if (state == Player.STATE_READY && probeStopAt > 0) { android.util.Log.i("GlintPlayer", "go: after ${now - probeStopAt} ms, loaded ahead ${(pl.bufferedPosition - pl.currentPosition) / 1000.0} s"); probeStopAt = 0 }
            }
            // The ring only after 1 s of loading (owner, 23 Nov): short loads never flash it. A jump keeps its
            // last picture as it is (the dimmed picture with the time was tried and removed, owner 24 Nov).
            playerView.removeCallbacks(showRing)
            if (state == Player.STATE_BUFFERING && !isInPictureInPictureModeCompat()) playerView.postDelayed(showRing, RING_AFTER_MS)
            else progress.visibility = View.GONE
            fillNote()
            // The video stopped to load while playing (not after a jump): counted for "Slow connection".
            // pe5: not after a jump or a reconnect of ours (3 s), only the video running dry on its own.
            val ours = SystemClock.uptimeMillis() - maxOf(lastSeekAt, reconnectAt) < 3_000
            if (state == Player.STATE_BUFFERING && !isLive && hadReady && player?.playWhenReady == true && diagSeek == null && !ours) {
                stallAt = SystemClock.uptimeMillis()
            }
            // Only a stop of 1 s or more counts (23 Nov: blips no one sees brought the card after the start).
            if (state == Player.STATE_READY && stallAt > 0) {
                if (SystemClock.uptimeMillis() - stallAt >= 1_000) {
                    stalls++
                    if (stalls >= 3) offerLowerCopy()
                }
                stallAt = 0
            }
            if (state == Player.STATE_READY) {
                if (seekAskedAt > 0) {
                    val readyMs = SystemClock.uptimeMillis() - seekAskedAt
                    if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "seek ready in $readyMs ms, asked ${seekAskedTo} ms, landed ${player?.currentPosition} ms")
                    seekAskedAt = 0
                    // Exact jumps, or fast ones while the provider is slow (SeekMode, owner 23 Nov).
                    if (!isLive && seekMode.jumped(readyMs)) {
                        player?.setSeekParameters(if (seekMode.fast) androidx.media3.exoplayer.SeekParameters(SeekMode.FAST_TOLERANCE_US, SeekMode.FAST_TOLERANCE_US)
                            else androidx.media3.exoplayer.SeekParameters.EXACT)
                        Diag.log("seek", "jumps now ${if (seekMode.fast) "fast (the provider is slow)" else "exact again"}")
                        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "seek mode: ${if (seekMode.fast) "fast" else "exact"}")
                    }
                }
                if (!isLive && episodes.isEmpty() && !filmFactsShown) showFilmFacts()
                errorView.visibility = View.GONE
                notePill.hide()
                hadReady = true
                vodRetries = 0
                if (!isLive) reopenPanelAfterSwitch()
                // Show what's playing for a few seconds when a movie or episode starts.
                if (!isLive && !titleShown && !isInPictureInPictureModeCompat()) {
                    titleShown = true
                    controls.showTitleOnly()
                }
            }
            if (state == Player.STATE_ENDED && !isLive) {
                if (!isCatchup) markFinished()
                // Series: carry on with the next episode, like a TV binge (unless the sleep timer says stop).
                if (prefs.autoNext && hasNextEpisode && !sleepAtEnd) {
                    autoEpisodes++
                    if (autoEpisodes >= STILL_WATCHING_AFTER) askStillWatching() else playEpisodeAt(episodeIndex + 1)
                } else if (sleepAtEnd || isCatchup) {
                    finish()
                } else {
                    // A film, or the last episode there is: the end screen, not a closing player (approved
                    // pictures player-19, owner 23 Nov: also the last episode of the last season).
                    showEndScreen()
                }
            }
        }

        override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
            if (isLive) showLiveQuality()
            applyFrameRate()
            applyPictureSize()
        }

        override fun onPlayerError(error: PlaybackException) {
            val p = player ?: return
            // Test builds: what the provider answered and where in the file it was asked (never the address).
            if (BuildConfig.GLINT_TEST) {
                val http = error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
                android.util.Log.i("GlintPlayer", "error ${error.errorCodeName}: ${error.cause?.javaClass?.simpleName}" +
                    (http?.let { " code ${it.responseCode}, asked from byte ${it.dataSpec.position}, the file is ${it.headerFields["Content-Range"]?.firstOrNull() ?: "of unknown size"}" } ?: "") +
                    " | at ${p.currentPosition / 1000} s of ${p.duration / 1000} s, start ${startPosition / 1000} s, playing ${p.playWhenReady}, card ${playCard.what}, retries $vodRetries")
            }
            // A live stream paused for a while often drops its connection: tune in again instead of failing.
            if (isLive && liveResumedAt > 0 && SystemClock.uptimeMillis() - liveResumedAt < 60_000) {
                liveResumedAt = 0
                playChannel(channelIndex)
                return
            }
            if (isLive && error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                p.seekToDefaultPosition()
                p.prepare()
                return
            }
            if (!probed && error.errorCode in PARSE_ERRORS) {
                // The file extension lies about the content: look at what the server really sends.
                probed = true
                probeAndRetry(currentUrl, error)
                return
            }
            // Movies / episodes: a dropped or refused connection (often the provider still holding
            // the previous stream) is retried up to 5 times from the same spot before giving up.
            if (!isLive && vodRetries < VOD_RETRIES && error.errorCode.let { it in 2000..2999 || it == PlaybackException.ERROR_CODE_TIMEOUT }) {
                vodRetries++
                Diag.log("retry", "connection lost (${error.errorCodeName}), reconnecting $vodRetries of $VOD_RETRIES")
                val position = p.currentPosition
                // The first try again is quiet: a provider often refuses the very first connection for a
                // moment (it is still holding the last one), and the second goes through (owner, 23 Nov:
                // "Connection lost" stood over the Continue watching card, then the video played normally).
                // Said from the second failure on.
                if (vodRetries >= 2) notePill.show("Connection lost", "Reconnecting\u2026", vodRetries, VOD_RETRIES)
                progress.visibility = View.VISIBLE
                if (position > 0) p.seekTo(position)
                playerView.removeCallbacks(retryVod)
                playerView.postDelayed(retryVod, 2_000L * vodRetries)
                return
            }
            // Live: a 1-connection account is refused for a few seconds after changing channels
            // (the server still counts the old one). Try again a few times before showing an error.
            if (isLive && liveRetries < LIVE_RETRIES && (error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
            ) {
                liveRetries++
                p.stop()
                errorView.text = "Connecting…"
                errorView.visibility = View.VISIBLE
                progress.visibility = View.VISIBLE
                playerView.removeCallbacks(retryLive)
                playerView.postDelayed(retryLive, 1_500L * liveRetries)
                return
            }
            val fallback = fallbackUrl
            if (isLive && !triedFallback && fallback != null) {
                // Some servers don't serve HLS: retry the channel once as MPEG-TS.
                triedFallback = true
                playUrl(fallback)
                return
            }
            if (!isLive && !isCatchup) {
                if (tryAnotherCopy()) return
                showNothingPlaysWithAccount(error)
                return
            }
            val lostConnection = isLive && (error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
            // A copy the provider refuses (404, 403): the channel's next copy first (review 10 Dec: it stayed on the dead one).
            if (isLive && error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS && tryNextCopy()) return
            showPlaybackError(describe(error), retrying = lostConnection)
            // x3: a refused channel may be the account (expired, or every connection in use): say so in words.
            if (error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) lifecycleScope.launch {
                accountWords()?.let { if (errorView.visibility == View.VISIBLE) showPlaybackError(it, retrying = lostConnection) }
            }
            if (lostConnection) {
                playerView.removeCallbacks(keepTryingLive)
                playerView.postDelayed(keepTryingLive, 10_000)
            }
        }
    }

    private fun probeAndRetry(url: String, error: PlaybackException) {
        progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            val probe = probeStream(url)
            Log.w(TAG, "Unrecognized stream format; probe: ${probe?.summary() ?: "failed"}")
            // The viewer moved on while it was asked (up to 15 s): not played under another channel's name (review 10 Dec).
            if (url != currentUrl || isFinishing) return@launch
            when {
                probe != null && probe.isHls -> {
                    if (isLive) {
                        playUrl(url, MimeTypes.APPLICATION_M3U8)
                    } else {
                        // Remember it so the next movie/episode starts as HLS straight away.
                        prefs.vodIsHls = true
                        prefs.setStreamIsHls(resumeKey, true)
                        vodMimeType = MimeTypes.APPLICATION_M3U8
                        startVod()
                    }
                }
                probe != null && probe.code in 200..299 && !isLive && vodMimeType != null -> {
                    // We assumed HLS but this one is a real file: play it as-is.
                    prefs.vodIsHls = false
                    prefs.setStreamIsHls(resumeKey, false)
                    vodMimeType = null
                    startVod()
                }
                probe != null && probe.isHtml ->
                    showPlaybackError("The provider sent a web page instead of the video (HTTP ${probe.code}).")
                probe != null && probe.code !in 200..299 ->
                    showPlaybackError("The provider refused the stream (HTTP ${probe.code}).")
                else -> {
                    val fallback = fallbackUrl
                    if (isLive && !triedFallback && fallback != null) {
                        triedFallback = true
                        playUrl(fallback)
                    } else {
                        showPlaybackError(describe(error))
                    }
                }
            }
        }
    }

    private val LIVE_LANGUAGES = mapOf("AR" to "Arabic", "EN" to "English", "UK" to "English", "US" to "English", "FR" to "French", "TR" to "Turkish",
        "DE" to "German", "ES" to "Spanish", "IT" to "Italian", "PT" to "Portuguese", "NL" to "Dutch", "RU" to "Russian")

    /** Copies of the channel on screen tried since it was chosen (LIVE-DATA.md row 8). */
    private val copiesTried = HashSet<String>()
    private var playingCopy: String? = null

    /**
     * A copy failed: the next copy of the same channel is tried by itself before any error is shown
     * (owner, 18 Nov answer 4; approved again 26 Nov). True when one was started.
     */
    private fun tryNextCopy(): Boolean {
        val ch = currentChannel ?: return false
        copiesTried += playingCopy ?: ch.id
        val next = LiveChannels.copiesOf(ch.id).firstOrNull { it.id !in copiesTried } ?: return false
        copiesTried += next.id
        playingCopy = next.id
        liveRetries = 0
        playerView.removeCallbacks(retryLive)
        playerView.removeCallbacks(keepTryingLive)
        errorView.visibility = View.GONE
        showToast(this, "Trying another copy of ${LiveOverlay.displayName(ch.name)}…", Toast.LENGTH_SHORT, name = LiveOverlay.displayName(ch.name))
        Diag.log("play", "live: a copy failed, the next copy is tried")
        val hls = hlsAllowed()
        fallbackUrl = if (hls) api.liveUrl(next.id, "ts") else null
        triedFallback = false
        playUrl(api.liveUrl(next.id, if (hls) "m3u8" else "ts"))
        return true
    }

    private fun showPlaybackError(reason: String, retrying: Boolean = false) {
        if (isLive && !retrying && tryNextCopy()) return
        progress.visibility = View.GONE
        if (!retrying) FamilyReports.count(if (isLive) "live_failed" else "video_failed")
        val what = if (isLive) "This channel can't be played right now." else "This video can't be played."
        val hint = (if (retrying) "\nTrying again every 10 seconds." else "") + if (isLive) "\n\nPress Up/Down to change channel." else ""
        errorView.text = "$what\n$reason$hint" + if (Diag.enabled) "\n\nPress OK to add this to the problem report." else ""
        errorView.visibility = View.VISIBLE
        if (!isLive) controls.hide()
    }

    private fun describe(error: PlaybackException): String {
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "The provider refused the stream."
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> if (Net.online(this)) "The provider isn't answering." else "No internet on this TV. Check the Wi-Fi."
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> "The stream format isn't supported."
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> "This TV can't decode the video format."
            else -> "Something went wrong while playing it."
        }
    }

    // ---- Live TV ----

    private fun hlsAllowed(): Boolean = prefs.useHls()

    /** Jump sizes from Settings > Player. */
    // Back and forward are the same size: 10 seconds, growing with quick presses ([SeekSteps]; owner, 23 Nov).
    private val SHELF_IDLE_MS = 15_000L
    private fun forwardMs() = SeekSteps.step(0) * 1000L
    private fun backMs() = SeekSteps.step(0) * 1000L

    /** Up / Down zapping: the banner follows every press, the stream starts once you stop. */
    private val startZap = Runnable { playChannel(channelIndex, banner = false) }

    private fun zapBy(step: Int) {
        val list = Session.zapList
        if (list.isEmpty()) return finish()
        channelIndex = Math.floorMod(channelIndex + step, list.size)
        playerView.removeCallbacks(retryLive)
        playerView.removeCallbacks(keepTryingLive)
        // Drop the old stream now (one connection), so the next one can start straight away.
        player?.stop()
        errorView.visibility = View.GONE
        showOverlay(list[channelIndex])
        playerView.removeCallbacks(startZap)
        playerView.postDelayed(startZap, 350)
    }

    private fun playChannel(index: Int, banner: Boolean = true, retry: Boolean = false) {
        playerView.removeCallbacks(startZap)
        playerView.removeCallbacks(retryLive)
        playerView.removeCallbacks(keepTryingLive)
        if (!retry) liveRetries = 0
        diagPlayStart = SystemClock.elapsedRealtime()
        val list = Session.zapList
        if (list.isEmpty()) return finish()
        channelIndex = ((index % list.size) + list.size) % list.size
        val channel = list[channelIndex]
        // Remember where we came from for "Last channel".
        val previous = currentChannel
        if (previous != null && previous.id != channel.id) lastChannel = Triple(currentList, previous, currentListTitle)
        currentChannel = channel
        if (!retry) { copiesTried.clear(); playingCopy = channel.id }
        // Live TV opens again on the channel watched last (approved 26 Nov: Back returns to that channel).
        // Said at every channel: the page underneath comes back before this one is gone.
        Session.lastLiveId = channel.id
        currentList = list
        currentListTitle = Session.zapTitle
        playFlash.visibility = View.GONE
        // A retry plays the copy that was playing (review 27 Nov: it went back to copy 1, undoing a pick or a next copy).
        val copy = if (retry) playingCopy ?: channel.id else channel.id
        val hls = hlsAllowed()
        fallbackUrl = if (hls) api.liveUrl(copy, "ts") else null
        triedFallback = false
        probed = false
        errorView.visibility = View.GONE
        playUrl(api.liveUrl(copy, if (hls) "m3u8" else "ts"))
        // pe9: a channel with no picture after 12 s and no error tries its other form (.ts) once.
        playerView.removeCallbacks(liveNeverStarted)
        playerView.postDelayed(liveNeverStarted, LIVE_START_MS)
        if (banner) showOverlay(channel)
        playerView.removeCallbacks(noteRecent)
        playerView.postDelayed(noteRecent, RECENT_AFTER_MS)
    }

    private fun playUrl(url: String, mimeType: String? = null) {
        val p = player ?: return
        // A new channel gets a fresh video decoder: TV decoders (MediaTek) reused across a
        // picture-size change keep playing sound but show a black picture.
        if (isLive) p.stop()
        currentUrl = url
        p.setMediaItem(mediaItem(url, mimeType))
        p.prepare()
        p.playWhenReady = true
    }

    private fun showOverlay(channel: StreamItem) {
        liveOverlay?.let { o -> return showLivePanel(o, channel) }
        // (the 2.x overlay went with the Live TV step: live always has its Glint panel)
    }

    /**
     * Live TV's panel: the channel at once, then what is on now and after from the guide kept for every
     * playlist (GuideStore), asked from the server only when stale (LIVE-DATA.md row 6).
     */
    private fun showLivePanel(o: LiveOverlay, channel: StreamItem) {
        if (BuildConfig.GLINT_TEST) Log.i("GlintData", "live panel: shown")
        panelByOk = false
        o.show(channel, LiveOverlay.displayName(channel.name), prefs.isFavorite(channel), qualityLabel())
        overlay.visibility = View.VISIBLE
        overlay.removeCallbacks(hideOverlay)
        overlay.postDelayed(hideOverlay, OVERLAY_TIMEOUT_MS)
        epgJob?.cancel()
        epgJob = lifecycleScope.launch {
            try {
                kotlinx.coroutines.delay(300)
                val store = GuideStore.get(this@PlayerActivity)
                val gid = Channels.group(listOf(Channels.source(channel))) { _, _ -> true }.firstOrNull()?.guideId ?: return@launch
                val (on, after) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    if (!GuideSources.owns(this@PlayerActivity, gid) && store.needsFetch(gid, 1)) {
                        val got = runCatching { api.shortEpg(channel.id) }.getOrDefault(emptyList())
                        store.put(gid, got.mapNotNull { e -> if (e.start != null && e.end != null) Guide.Programme(e.start, e.end, e.title, e.description) else null })
                    }
                    val now = Guide.now()
                    val list = store.listing(gid, now - 6 * 3600, now + 12 * 3600)
                    list.firstOrNull { it.start <= now && it.end > now } to list.filter { it.start >= now }.take(3)
                }
                // The channel the panel shows (while zapping, the one playing changes only when the keys rest).
                if (Session.zapList.getOrNull(channelIndex)?.id == channel.id) o.guide(on, after)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                o.guide(null, emptyList())
            }
        }
    }

    private fun qualityLabel(): String? = (player?.videoSize?.height ?: 0).takeIf { it > 0 }?.let { Versions.liveQualityLabel(it) ?: "${it}p" }   // live panel

    /** Glass "1080p" tag next to the channel name. */
    private fun showLiveQuality() {
        liveOverlay?.setQuality(qualityLabel())
    }

    private fun toggleOverlay() {
        if (BuildConfig.GLINT_TEST) Log.i("GlintData", "live panel: OK, was ${if (overlay.visibility == View.VISIBLE) "shown" else "hidden"}")
        if (overlay.visibility == View.VISIBLE) {
            overlay.removeCallbacks(hideOverlay)
            overlay.visibility = View.GONE
        } else {
            Session.zapList.getOrNull(channelIndex)?.let { showOverlay(it) }
            panelByOk = true
        }
    }

    /**
     * Several episodes in a row with nobody pressing a key (approved picture player-20): the card. Keep
     * watching plays the next one; with no key for a minute the player stops and keeps the place.
     */
    private fun askStillWatching() {
        if (::controls.isInitialized) controls.hide()
        val logo = titleItem()?.let { GlintArt.known(this, it)?.logoUrl }
        noteCard.show("still watching", 0, "Still watching?", "$STILL_WATCHING_AFTER episodes have played with no key pressed.", listOf(
            NoteCard.Button("Keep watching", main = true) { autoEpisodes = 0; if (hasNextEpisode) playEpisodeAt(episodeIndex + 1) else player?.playWhenReady = true },
            NoteCard.Button("Stop here", main = false, ringMs = 60_000) { finish() },
        ), logo = logo, note = "Stops by itself in a minute; your place is kept.", onBack = { finish() })
    }

    // ---- The player's notes (approved pictures player-13, 14, 15, 17, 18; owner, 23 Nov) ----

    private fun rootFrame() = findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.widget.FrameLayout
    private val notePill by lazy { NotePill(this, rootFrame()) }
    private val noteCard by lazy { NoteCard(this, rootFrame()) }

    /** The copies of this title that did not play in this go (carried to the next player when it moves on by itself). */
    private val triedCopies by lazy { HashSet(intent.getStringExtra(EXTRA_TRIED)?.split(',')?.filter { it.isNotBlank() }.orEmpty()) }

    /**
     * This copy did not play after its tries: the rules pick another version that has not been tried,
     * with the sound and subtitles chosen, and it starts from the same second. False: none is left.
     */
    private fun tryAnotherCopy(): Boolean {
        val (_, id) = currentCopy() ?: return false
        triedCopies += id
        val set = versions ?: return false
        val (copies, own) = panelCopies()
        val left = copies.filter { it.id !in triedCopies }
        if (left.isEmpty()) return false
        val item = pickItem() ?: return false
        val sound = prefs.chosenAudio(item)
        val subs = prefs.chosenSubtitles(item)
        val next = CopyChoice.panel(left, own, CopyChoice.Picked(sound = sound, subtitles = subs), Versions::playable).play
        val copy = set.copies.firstOrNull { it.item.id == next.id } ?: return false
        val line = CopyChoice.versionLines(copies, own).firstOrNull { it.value == next.id }?.let { listOfNotNull(it.label, it.badge).joinToString("  \u00b7  ") }
            ?: Versions.qualityLabel(next.height)
        progress.visibility = View.GONE
        notePill.show("This version didn't play", "Trying " + (line ?: "another version") + "\u2026")
        Diag.log("play", "a copy did not play; trying another (${triedCopies.size} tried)")
        playerView.postDelayed({ if (!isFinishing) switchTo(copy, sound, subs, auto = true) }, 1_200)
        return true
    }

    /**
     * x3 (added 18 Nov: play always works): when the provider refuses, ask the account why, so the words say
     * "expired" or "too many connections" instead of "isn't answering". Null when the account is fine or silent.
     */
    private suspend fun accountWords(): String? = try {
        val info = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { kotlinx.coroutines.withTimeoutOrNull(6_000) { api.userInfo() } }
        when {
            info == null -> null
            accountProblem(info) != null -> accountProblem(info) + ". Your provider can renew it."
            else -> {
                val max = info.maxConnections?.trim()?.toIntOrNull() ?: 0
                val active = info.activeCons?.trim()?.toIntOrNull() ?: 0
                if (max in 1..active) "Too many screens are watching on this account ($active of $max). Stop one, then try again." else null
            }
        }
    } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    private fun showNothingPlaysWithAccount(error: PlaybackException) {
        if (error.errorCode != PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) { showNothingPlays(plainReason(error)); return }
        lifecycleScope.launch { showNothingPlays(accountWords() ?: plainReason(error)) }
    }

    private fun plainReason(error: PlaybackException): String = when (error.errorCode) {
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, PlaybackException.ERROR_CODE_TIMEOUT -> "The provider isn't answering."
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> "The player can't read this file."
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> "This TV can't play this file's picture."
        else -> "Something went wrong while playing it."
    }

    /** Nothing plays (approved picture player-18): Try again asks every version once more; Back leaves. */
    private fun showNothingPlays(reason: String) {
        progress.visibility = View.GONE
        notePill.hide()
        errorView.visibility = View.GONE
        if (::controls.isInitialized) controls.hide()
        val kind = if (episodes.isNotEmpty()) "This episode" else "This movie"
        val line = if (triedCopies.size > 1) "Every version was tried. $reason" else reason
        val buttons = mutableListOf(
            NoteCard.Button("Try again", main = true) {
                triedCopies.clear()
                vodRetries = 0
                player?.let { it.prepare(); it.playWhenReady = true }
            },
            NoteCard.Button("Back", main = false) { finish() },
        )
        if (Diag.enabled) buttons += NoteCard.Button("Report", main = false) { DiagUi.mark("the error screen", this, "error: $reason"); finish() }
        noteCard.show("nothing plays", R.drawable.ic_g_wifi_off, "$kind can't be played right now", line, buttons, onBack = { finish() })
    }

    // Slow connection (approved picture player-15): after three stops to load, a lower version with the
    // same sound and subtitles is offered, only when one really exists; "Keep" holds for this viewing.
    private var stalls = 0
    private var probeStopAt = 0L
    /** When the video began to load on its own (pe5); 0 when it is not loading. */
    private var stallAt = 0L
    private var hadReady = false
    private var slowOffered = false
    private var keepQuality = false

    private fun offerLowerCopy(force: Boolean = false) {
        if (!force && (slowOffered || keepQuality)) return
        if (noteCard.isShown || playCard.isOpen || endScreen != null) return
        val (copies, own) = panelCopies()
        val (_, id) = currentCopy() ?: return
        val now = copies.firstOrNull { it.id == id } ?: return
        val sound = liveSound() ?: return
        val subs = liveSubtitles()
        val h = now.height.takeIf { it > 0 } ?: return
        val nowLabel = Versions.qualityLabel(h) ?: return
        val lower = copies.filter { c ->
            c.id != id && !c.cam && c.height in 1 until h && Versions.qualityLabel(c.height) != nowLabel && sound in CopyChoice.sounds(c, own) &&
                (subs == CopyChoice.OFF || (c.fileSubs ?: c.hintSubs).contains(subs) || c.onPicture?.let { CopyChoice.onPictureValue(it) } == subs)
        }.maxByOrNull { it.height }
        // pe5 (approved picture, 23 Nov): with none of the same sound and subtitles, another copy with the
        // same sound and other subtitles, the card saying in amber what changes.
        val other = if (lower != null) null else copies.filter { c ->
            c.id != id && !c.cam && !c.failed && sound in CopyChoice.sounds(c, own) && (c.height <= 0 || c.height <= h)
        }.maxByOrNull { it.height }
        val pick = lower ?: other
        if (pick == null) {
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "slow connection: no other version with the same sound")
            // y2: say it once, so the stops are not a mystery.
            slowOffered = true
            notePill.show(if (episodes.isNotEmpty()) "No lower quality for this episode" else "No lower quality for this film", "It keeps playing as soon as it can.", busy = false)
            playerView.postDelayed({ notePill.hide() }, 5_000)
            return
        }
        val lowLabel = Versions.qualityLabel(pick.height) ?: "another version"
        // The other copy may be the same quality (only its server differs): the words must not say "720p" twice.
        val sameQuality = pick.height <= 0 || Versions.qualityLabel(pick.height) == nowLabel
        val copy = versions?.copies?.firstOrNull { it.item.id == pick.id } ?: return
        slowOffered = true
        val line: CharSequence = if (lower != null) "The video stopped three times." else {
            val lost = if (subs == CopyChoice.OFF) null else "no $subs subtitles"
            val facts = listOfNotNull(Versions.qualityLabel(pick.height), sound).joinToString("  \u00b7  ")
            val text = "The provider sends this version too slowly. Another version may play smoothly.\n$facts" + (lost?.let { "  \u00b7  $it" } ?: "")
            android.text.SpannableString(text).apply {
                lost?.let { setSpan(android.text.style.ForegroundColorSpan(0xFFF0C37A.toInt()), text.length - it.length, text.length, 0) }
            }
        }
        noteCard.show("slow connection", R.drawable.ic_g_wifi_off, "Slow connection", line, listOf(
            NoteCard.Button(if (sameQuality) "Switch version" else "Switch to $lowLabel", main = true) {
                triedCopies.clear(); switchTo(copy, sound, if (lower != null) subs else null)
            },
            NoteCard.Button(if (sameQuality) "Keep this version" else "Keep $nowLabel", main = false, ringMs = 20_000) { keepQuality = true },
        ), atFoot = true, onBack = { keepQuality = true })
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "slow connection: offered ${if (lower != null) "a lower copy" else "a copy with other subtitles"}")
    }

    // ---- Mini player (picture-in-picture) ----

    private var wasMini = false

    /** The remote's Home button while a video plays: keep it playing in a corner (Settings > Player). */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!isFinishing && !leavingForApp) enterMiniPlayer()
    }

    /** This player is opening the app's own screens (not the user leaving): no corner. */
    private var leavingForApp = false

    /** Into the corner (Settings > Player). False if not possible. */
    private fun enterMiniPlayer(): Boolean {
        if (!prefs.miniPlayer || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        if (!packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
        // Playing, or about to (buffering counts): not when paused.
        if (player?.playWhenReady != true) return false
        // Clear the picture first so the shrink shows only the video.
        clearForMini()
        return try {
            enterPictureInPictureMode(miniParams())
        } catch (e: Exception) {
            false
        }
    }

    /** The corner window takes the video's shape, and the shrink starts from where the picture is. */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.O)
    private fun miniParams(): android.app.PictureInPictureParams {
        val size = player?.videoSize
        // Android allows 1:2.39 to 2.39:1.
        val ratio = if (size != null && size.width > 0 && size.height > 0) {
            val r = size.width * size.pixelWidthHeightRatio / size.height
            android.util.Rational((r.coerceIn(1f / 2.39f, 2.39f) * 1000).toInt(), 1000)
        } else {
            android.util.Rational(16, 9)
        }
        val hint = android.graphics.Rect()
        playerView.videoSurfaceView?.getGlobalVisibleRect(hint)
        return android.app.PictureInPictureParams.Builder()
            .setAspectRatio(ratio)
            .apply { if (!hint.isEmpty) setSourceRectHint(hint) }
            .build()
    }

    /** Everything over the video goes, at once (no fades running during the shrink). */
    private fun clearForMini() {
        if (::controls.isInitialized && !isLive) controls.hideNow()
        closePanels(refocus = false)
        if (::overlay.isInitialized) overlay.visibility = View.GONE
        hideScreensaver()
        channelsPanel.visibility = View.GONE
        progress.visibility = View.GONE
        playFlash.visibility = View.GONE
        seekForward.visibility = View.GONE
        seekBack.visibility = View.GONE
        numberEntry.visibility = View.GONE
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        Diag.log("mini", if (isInPictureInPictureMode) "went to the mini player" else "left the mini player")
        if (isInPictureInPictureMode) {
            wasMini = true
            // Only the picture in the corner.
            clearForMini()
            // The app itself came up underneath (not the TV's home screen): no corner inside the
            // app, back to full screen.
            playerView.postDelayed({
                val screen = MiniPlayerBar.appScreen?.get()
                if (wasMini && !isFinishing && screen != null && !screen.isFinishing) expandMini(screen)
            }, 300)
        } else {
            wasMini = false
            if (!isFinishing) restoredFromMini = true
            playerView.requestFocus()
        }
    }

    /** The task this player was opened in (before the corner window moved it to its own). */
    private var originTaskId = -1

    /** Opened again from the corner (the app icon or the corner itself): Back now closes it. */
    private var restoredFromMini = false

    /**
     * The mini player lives in its own task, so finishing it alone would land on the TV's home
     * screen. Bring the app's own screens (the details page underneath) back instead.
     */
    private fun closeToApp() {
        leavingForApp = true
        val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        // The task the video started in (page, list, Home underneath): it leaves that task
        // when it goes into the corner, so go back to it by its id.
        if (originTaskId != -1 && originTaskId != taskId) {
            try {
                am.moveTaskToFront(originTaskId, 0)
                finish()
                return
            } catch (e: Exception) {
                // Gone (the app was closed meanwhile): open the app normally below.
            }
        }
        // No such task any more: open the app normally.
        val launch = packageManager.getLeanbackLaunchIntentForPackage(packageName)
            ?: packageManager.getLaunchIntentForPackage(packageName)
        launch?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        try {
            if (launch != null) startActivity(launch)
        } catch (e: Exception) {
            // Nothing to bring back: just close.
        }
        finish()
    }

    // ---- Screensaver when paused ----

    private var screensaver: View? = null
    private val showScreensaver = Runnable { showScreensaverNow() }

    /** Movies / episodes paused for a minute: poster, title and clock instead of a still frame. */
    private fun scheduleScreensaver() {
        if (!::playerView.isInitialized) return
        playerView.removeCallbacks(showScreensaver)
        val p = player ?: return
        if (isLive || !prefs.pauseScreensaver || p.isPlaying || p.playbackState != Player.STATE_READY) {
            if (p.isPlaying) hideScreensaver()
            return
        }
        playerView.postDelayed(showScreensaver, 60_000)
    }

    /**
     * Paused for a minute (approved picture player-13): the picture dimmed (TMDB's still for an episode,
     * dimmed, when TMDB has one), "Paused", the logo or name, the episode's line and two lines of its
     * story, where it stopped, a large clock and the date, "OK to continue".
     */
    private fun showScreensaverNow() {
        val p = player ?: return
        if (p.isPlaying || isInPictureInPictureModeCompat()) return
        // Not over something the viewer is using (review 24 Nov: OK pressed a hidden "Start over"):
        // it waits another minute instead.
        if (settingsOpen || soundPanel.isOpen || shelfOpen || endScreen != null || noteCard.isShown || playCard.isOpen) {
            scheduleScreensaver()
            return
        }
        closePanels(refocus = false)
        if (::controls.isInitialized) controls.hide()
        screensaver?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val edge = resources.getDimensionPixelSize(R.dimen.g_edge)
        val view = android.widget.FrameLayout(this).apply { setBackgroundColor(0x9905060A.toInt()) }
        val still = android.widget.ImageView(this).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP; alpha = 0.5f; visibility = View.GONE }
        view.addView(still, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT))
        view.addView(View(this).apply { background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xF005060A.toInt(), 0x0005060A)) },
            android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, dp(360), android.view.Gravity.BOTTOM))
        val clock = TextView(this).apply { androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Display); setTextColor(0xFFFFFFFF.toInt()) }
        val date = TextView(this).apply { androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label); setTextColor(0xCCFFFFFF.toInt()) }
        val corner = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; gravity = android.view.Gravity.END; addView(clock); addView(date) }
        view.addView(corner, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.TOP or android.view.Gravity.END).apply { rightMargin = edge; topMargin = dp(36) })
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        box.addView(TextView(this).apply { androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label); setTextColor(0xCCFFFFFF.toInt()); text = "You're watching" })
        val logo = android.widget.ImageView(this).apply { adjustViewBounds = true; maxHeight = dp(64); maxWidth = dp(280); scaleType = android.widget.ImageView.ScaleType.FIT_START; visibility = View.GONE }
        box.addView(logo, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        val name = TextView(this).apply { androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Title); setTextColor(0xFFFFFFFF.toInt()); text = if (episodes.isNotEmpty()) seriesName.ifEmpty { vodTitle } else vodTitle; setPadding(0, dp(8), 0, 0) }
        box.addView(name)
        val ep = episodes.getOrNull(episodeIndex)
        val line = TextView(this).apply { androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Body); setTextColor(0xFFFFFFFF.toInt()); setPadding(0, dp(8), 0, 0)
            text = ep?.let { e -> listOfNotNull("S${e.season}", e.number?.let { "E$it" }, EpisodeRow.realName(e.title)).joinToString("  \u00b7  ") } ?: ""; visibility = if (ep == null) View.GONE else View.VISIBLE }
        box.addView(line)
        val story = TextView(this).apply { androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label); setTextColor(0xD9FFFFFF.toInt()); maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; maxWidth = dp(560); setPadding(0, dp(8), 0, 0); visibility = View.GONE; ArabicLines.follow(this) }
        // Its own width, half the screen as in the approved picture player-13 (owner, 24 Nov: the block is only as
        // wide as the logo, so two lines held a few words).
        box.addView(story, android.widget.LinearLayout.LayoutParams(resources.displayMetrics.widthPixels / 2, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        val total = p.duration.takeIf { it > 0 }
        val left = total?.let { ((it - p.currentPosition).coerceAtLeast(0) + 59_999) / 60_000 }
        // Where you are (approved 24 Nov): a thin Royal line, like the title page's Continue bar, before the time.
        val where = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, 0) }
        if (total != null) {
            val track = android.widget.FrameLayout(this).apply { setBackgroundResource(R.drawable.bg_g_progress_track) }
            track.addView(View(this).apply { setBackgroundResource(R.drawable.bg_g_progress_fill) },
                android.widget.FrameLayout.LayoutParams((dp(100) * (p.currentPosition.toFloat() / total).coerceIn(0.03f, 1f)).toInt(), android.view.ViewGroup.LayoutParams.MATCH_PARENT))
            where.addView(track, android.widget.LinearLayout.LayoutParams(dp(100), dp(3)).apply { rightMargin = dp(12) })
        }
        where.addView(TextView(this).apply { androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label); setTextColor(0xD9FFFFFF.toInt()); fontFeatureSettings = "tnum"
            text = formatDuration(p.currentPosition) + (total?.let { " of ${formatDuration(it)}" } ?: "") + (left?.let { "  \u00b7  $it min left" } ?: "") })
        box.addView(where)
        view.addView(box, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM or android.view.Gravity.START).apply { leftMargin = edge; bottomMargin = dp(44) })
        view.addView(TextView(this).apply { androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label); setTextColor(0xCCFFFFFF.toInt()); text = "OK to continue" },
            android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM or android.view.Gravity.END).apply { rightMargin = edge; bottomMargin = dp(44) })
        rootFrame().addView(view, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT))
        screensaver = view
        fun tick() {
            clock.text = Clock.fmt().format(java.util.Date())
            date.text = java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault()).format(java.util.Date())
        }
        tick()
        view.postDelayed(object : Runnable { override fun run() { if (view.visibility != View.VISIBLE) return; tick(); view.postDelayed(this, 30_000) } }, 30_000)
        // The logo, the story and the picture from the library.
        titleItem()?.let { item -> lifecycleScope.launch {
            val art = GlintArt.known(this@PlayerActivity, item) ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { GlintArt.find(this@PlayerActivity, item) }.getOrNull() }
            art?.logoUrl?.let { url -> logo.load(url) { listener(onSuccess = { _, _ -> logo.visibility = View.VISIBLE; name.visibility = View.GONE }) } }
            val t = if (ep != null && ep.number != null) runCatching { TitlePageData.season(item, ep.season) }.getOrDefault(emptyList()).firstOrNull { it.number == ep.number } else null
            val words = (t?.story ?: if (ep == null) art?.story else null)?.trim()?.takeIf { it.length > 20 }
            if (words != null) { story.text = words; story.visibility = View.VISIBLE }
            if (ep != null) EpisodeRow.realName(t?.name)?.let { line.text = "S${ep.season}  ·  E${ep.number}  ·  $it" }
            // The paused frame is where you are (approved 24 Nov): the episode's still only when that frame is black.
            t?.still?.let { url -> if (pausedFrameIsBlack()) still.load("https://image.tmdb.org/t/p/w780$url") { listener(onSuccess = { _, _ -> still.visibility = View.VISIBLE }) } }
        } }
        view.alpha = 0f
        view.visibility = View.VISIBLE
        view.animate().alpha(1f).setDuration(GlintMotion.VIDEO_IN).start()
    }

    /** True when the paused picture is (nearly) black: between scenes or in dark credits. False when it cannot be read. */
    private suspend fun pausedFrameIsBlack(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val surface = playerView.videoSurfaceView as? android.view.SurfaceView ?: return false
        if (surface.width <= 0 || surface.height <= 0) return false
        val bmp = android.graphics.Bitmap.createBitmap(48, 27, android.graphics.Bitmap.Config.ARGB_8888)
        val ok = kotlinx.coroutines.suspendCancellableCoroutine<Boolean> { cont ->
            runCatching {
                android.view.PixelCopy.request(surface, bmp, { result -> if (cont.isActive) cont.resumeWith(Result.success(result == android.view.PixelCopy.SUCCESS)) }, android.os.Handler(mainLooper))
            }.onFailure { if (cont.isActive) cont.resumeWith(Result.success(false)) }
        }
        if (!ok) return false
        var sum = 0L
        for (y in 0 until bmp.height) for (x in 0 until bmp.width) {
            val c = bmp.getPixel(x, y)
            sum += (android.graphics.Color.red(c) * 299 + android.graphics.Color.green(c) * 587 + android.graphics.Color.blue(c) * 114) / 1000
        }
        val average = sum / (bmp.width * bmp.height)
        bmp.recycle()
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "paused frame brightness $average (black below 14)")
        return average < 14
    }

    private fun hideScreensaver(): Boolean {
        val view = screensaver ?: return false
        if (view.visibility != View.VISIBLE) return false
        view.visibility = View.GONE
        return true
    }

    private fun isInPictureInPictureModeCompat() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode

    private fun isOkKey(keyCode: Int) =
        keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // The sleep timer's black curtain is down: the first key only lifts it.
        if (GlintIdle.asleep) {
            if (event.action == KeyEvent.ACTION_DOWN) GlintIdle.onKey(this)
            return true
        }
        // Test builds say where the highlight is: the player's screen cannot be read while a video plays.
        if (BuildConfig.GLINT_TEST && event.action == KeyEvent.ACTION_UP) window.decorView.post {
            val f = currentFocus
            fun firstWords(v: View?): CharSequence? = when (v) {
                is android.widget.TextView -> v.text?.takeIf { it.isNotBlank() }
                is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { firstWords(v.getChildAt(it)) }
                else -> null
            }
            val words = (f as? android.widget.TextView)?.text ?: f?.contentDescription ?: firstWords(f) ?: f?.let { runCatching { resources.getResourceEntryName(it.id) }.getOrNull() }
            android.util.Log.i("GlintPlayer", "highlight: $words | panel open ${soundPanel.isOpen}")
        }
        // The panel of sound, subtitles and versions is open: the arrows and Back are its own, OK presses its line.
        if (soundPanel.isOpen) return if (soundPanel.key(event)) true else super.dispatchKeyEvent(event)
        // The Episodes shelf is open: every key is its own.
        if (shelfOpen) return shelfKey(event)
        // Test builds: two keys no remote has, for the checks (F9: to the last 25 seconds, where the
        // next-episode card comes; F10: the "Continue watching" card as it would open from Home).
        if (BuildConfig.GLINT_TEST && event.action == KeyEvent.ACTION_DOWN && !isLive) when (event.keyCode) {
            KeyEvent.KEYCODE_F9 -> { player?.let { p -> if (p.duration > 30_000) p.seekTo(p.duration - 25_000) }; return true }
            // F12: to 70 seconds before the end, to see the card come at its own time (1 minute by default).
            KeyEvent.KEYCODE_F12 -> { player?.let { p -> if (p.duration > 90_000) { lastSeekAt = SystemClock.uptimeMillis(); requestSeek(p.duration - 70_000) } }; return true }
            KeyEvent.KEYCODE_F10 -> { player?.let { p -> startPosition = p.currentPosition; p.playWhenReady = false; showResumeCard() }; return true }
            KeyEvent.KEYCODE_F11 -> { player?.playWhenReady = false; showEndScreen(); return true }
        }
        // The settings list is open: every key is its own.
        if (settingsOpen) return settingsKey(event)
        // The end screen is up: every key is its own.
        if (endScreen != null) return endKey(event)
        // A note card is up (nothing plays, still watching, slow connection): every key is its own.
        if (noteCard.isShown) return noteCard.key(event) { super.dispatchKeyEvent(it) }
        // Test builds: the small screens on demand (F5 slow connection, F6 connection lost, F7 still watching, F8 nothing plays, F4 paused screen).
        if (BuildConfig.GLINT_TEST && event.action == KeyEvent.ACTION_DOWN && !isLive) when (event.keyCode) {
            KeyEvent.KEYCODE_F4 -> { player?.playWhenReady = false; playerView.postDelayed({ showScreensaverNow() }, 600); return true }
            KeyEvent.KEYCODE_F5 -> { offerLowerCopy(force = true); return true }
            KeyEvent.KEYCODE_F6 -> { notePill.show("Connection lost", "Reconnecting\u2026", 2, VOD_RETRIES); playerView.postDelayed({ notePill.hide() }, 4_000); return true }
            KeyEvent.KEYCODE_F7 -> { player?.playWhenReady = false; askStillWatching(); return true }
            KeyEvent.KEYCODE_F8 -> { player?.playWhenReady = false; showNothingPlays("The provider isn't answering."); return true }
        }
        // A card is up (next episode, continue watching): every key is its own.
        if (playCard.isOpen) return playCard.key(event) { super.dispatchKeyEvent(it) }
        // An error on screen: OK marks it for the diagnostics report, with the error attached.
        if (Diag.enabled && ::errorView.isInitialized && errorView.visibility == View.VISIBLE && isOkKey(event.keyCode)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                DiagUi.mark("the error screen", this, "error: ${errorView.text.toString().substringBefore("\n\nPress OK").replace('\n', ' ')}")
            }
            return true
        }
        // Screensaver up: OK takes it away and plays, in one press.
        if (screensaver?.visibility == View.VISIBLE && isOkKey(event.keyCode)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                swallowOkRelease = true
                hideScreensaver()
                player?.playWhenReady = true
                showPlayPauseFlash(true)
            }
            return true
        }
        // Any other key just takes it away (and the minute starts again).
        if (screensaver?.visibility == View.VISIBLE) {
            if (event.action == KeyEvent.ACTION_UP) {
                hideScreensaver()
                scheduleScreensaver()
            }
            return true
        }
        // Somebody is there: start counting episodes again.
        if (event.action == KeyEvent.ACTION_DOWN) { autoEpisodes = 0; lastKeyAt = SystemClock.uptimeMillis() }
        // Menu open: plain D-pad navigation; Back (remote or mouse) closes it.
        if (::menuPanel.isInitialized && menuPanel.visibility == View.VISIBLE) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                if (event.action == KeyEvent.ACTION_UP) closeMenu()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        if (!isLive) {
            // Some TVs deliver the mouse back button as a Back key from the mouse: treat it as −5 s.
            if (::playerView.isInitialized && event.keyCode == KeyEvent.KEYCODE_BACK &&
                event.isFromSource(InputDevice.SOURCE_MOUSE)
            ) {
                if (event.action == KeyEvent.ACTION_DOWN) quickSeek(-backMs())
                return true
            }
            if (!::playerView.isInitialized || event.keyCode == KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
            // The OK that answered a prompt must not also "click" play/pause when it is released.
            if (swallowOkRelease && isOkKey(event.keyCode)) {
                if (event.action == KeyEvent.ACTION_UP) swallowOkRelease = false
                return true
            }
            // The episode list is a normal focusable list: plain D-pad navigation.
            // Remote play/pause acts on the first press; with the controls hidden a small icon shows.
            val playKey = event.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || event.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY ||
                event.keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE || event.keyCode == KeyEvent.KEYCODE_SPACE
            if (playKey) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    player?.let { p ->
                        p.playWhenReady = when (event.keyCode) {
                            KeyEvent.KEYCODE_MEDIA_PLAY -> true
                            KeyEvent.KEYCODE_MEDIA_PAUSE -> false
                            else -> !p.playWhenReady
                        }
                        if (controlsShown()) {
                            controls.poke()
                            controls.refresh()
                        } else {
                            showPlayPauseFlash(p.playWhenReady)
                        }
                    }
                }
                return true
            }
            // Remote ⏩/⏪ buttons (remotes send different codes for them) always seek.
            val mediaSeek = when (event.keyCode) {
                KeyEvent.KEYCODE_FORWARD, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, KeyEvent.KEYCODE_MEDIA_STEP_FORWARD -> forwardMs()
                KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
                KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD -> -backMs()
                else -> 0L
            }
            if (mediaSeek != 0L) {
                if (event.action == KeyEvent.ACTION_DOWN && acceptSeekKey(event)) {
                    if (controlsShown()) {
                        seekVod(mediaSeek)
                        controls.poke()
                        controls.refresh()
                    } else {
                        quickSeek(mediaSeek)
                    }
                }
                return true
            }
            if (episodes.isNotEmpty() && event.action == KeyEvent.ACTION_DOWN) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> {
                        if (hasNextEpisode) playEpisodeAt(episodeIndex + 1)
                        return true
                    }
                    KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                        if (hasPreviousEpisode) playEpisodeAt(episodeIndex - 1)
                        return true
                    }
                    KeyEvent.KEYCODE_GUIDE -> {
                        openEpisodes()
                        return true
                    }
                }
            }
            if (event.keyCode == KeyEvent.KEYCODE_MENU) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    if (episodes.isNotEmpty()) openEpisodes() else showSettings()
                }
                return true
            }
            // Controls open: normal D-pad navigation between the buttons; every key restarts the 5 s.
            if (controlsShown()) {
                controls.poke()
                // Opened with the mouse: nothing has focus yet, so the first key lands on Pause.
                if (!controls.hasFocus) {
                    if (event.action == KeyEvent.ACTION_DOWN) controls.show()
                    return true
                }
                // OK on Play/Pause acts when pressed, not when released, and holding it doesn't repeat.
                if (isOkKey(event.keyCode) && controls.playFocused) {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        okPressedAt = android.os.SystemClock.elapsedRealtime()
                        swallowOkRelease = true
                        controls.pressPlay()
                    }
                    return true
                }
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (event.action == KeyEvent.ACTION_DOWN && controls.moveFocus(event.keyCode)) return true
                    if (event.action == KeyEvent.ACTION_UP) return true
                }
                return super.dispatchKeyEvent(event)
            }
            // Controls hidden: Right and Left seek without opening them (10 s a press; holding doubles the step).
            val seekDelta = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> forwardMs()
                KeyEvent.KEYCODE_DPAD_LEFT -> -backMs()
                else -> 0L
            }
            if (seekDelta != 0L) {
                if (event.action == KeyEvent.ACTION_DOWN && acceptSeekKey(event)) quickSeek(seekDelta)
                return true
            }
            val isOk = isOkKey(event.keyCode)
            // Every OK plays or pauses, and shows the controls with focus on Play/Pause (the release must
            // not press it again). Up and Down only show them.
            // Down with the controls hidden goes straight to the Episodes shelf of a series (owner, 23 Nov).
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && !isLive && (episodes.isNotEmpty() || moreLike.size >= SHELF_MIN)) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) openShelf()
                return true
            }
            if (isOk || event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    controls.show()
                    if (isOk) {
                        okPressedAt = android.os.SystemClock.elapsedRealtime()
                        swallowOkRelease = true
                        controls.pressPlay()
                    }
                }
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        if (channelsPanel.visibility == View.VISIBLE) return super.dispatchKeyEvent(event)
        // Number keys: type a channel number.
        val digit = when (event.keyCode) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> event.keyCode - KeyEvent.KEYCODE_0
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> event.keyCode - KeyEvent.KEYCODE_NUMPAD_0
            else -> -1
        }
        if (digit >= 0) {
            if (event.action == KeyEvent.ACTION_DOWN) typeChannelDigit(digit)
            return true
        }
        // Live TV's panel (approved 26 Nov): Down reaches its pills; on them Left, Right and OK are theirs,
        // Up leaves them. Up and Down change channel otherwise.
        liveOverlay?.let { o ->
            if (BuildConfig.GLINT_TEST && event.action == KeyEvent.ACTION_DOWN) Log.i("GlintData", "live key ${event.keyCode}: panel ${if (overlay.visibility == View.VISIBLE) "shown" else "hidden"}, by OK $panelByOk, on pills ${o.inPills(currentFocus)}, focus ${currentFocus?.javaClass?.simpleName}")
            if (overlay.visibility == View.VISIBLE) {
                if (o.inPills(currentFocus)) {
                    overlay.removeCallbacks(hideOverlay)
                    overlay.postDelayed(hideOverlay, OVERLAY_TIMEOUT_MS * 2)
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_DPAD_UP -> { if (event.action == KeyEvent.ACTION_DOWN) playerView.requestFocus(); return true }
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> return super.dispatchKeyEvent(event)
                        KeyEvent.KEYCODE_DPAD_DOWN -> return true
                    }
                } else if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && panelByOk) {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        o.focusPills()
                        overlay.removeCallbacks(hideOverlay)
                        overlay.postDelayed(hideOverlay, OVERLAY_TIMEOUT_MS * 2)
                    }
                    return true
                }
            }
        }
        when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_SPACE -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) toggleLivePause(event.keyCode)
                return true
            }
            // Right and Info: the same panel as OK (owner, 27 Nov: one look); Menu: the "More" list.
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_INFO -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && overlay.visibility != View.VISIBLE) toggleOverlay()
                return true
            }
            KeyEvent.KEYCODE_MENU -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) showLiveOptions()
                return true
            }
            KeyEvent.KEYCODE_LAST_CHANNEL, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) switchToLastChannel()
                return true
            }
            KeyEvent.KEYCODE_GUIDE -> {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) openGuide()
                return true
            }
        }
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
            if (event.action == KeyEvent.ACTION_DOWN) openChannels()
            return true
        }
        val handled = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP,
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN,
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> true
            else -> false
        }
        if (!handled) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> zapBy(1)
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> zapBy(-1)
                else -> if (event.repeatCount == 0) toggleOverlay()
            }
        }
        return true
    }

    // ---- Movies & episodes: controls, next/previous, episode list ----

    private val controlsHost = object : VodControls.Host {
        override val player: Player? get() = this@PlayerActivity.player
        override fun positionMs() = seekPosition()
        override fun seekBy(deltaMs: Long) = seekVod(deltaMs)
        override fun togglePlay() {
            player?.let { it.playWhenReady = !it.playWhenReady }
        }
        override fun previousEpisode() {
            if (hasPreviousEpisode) playEpisodeAt(episodeIndex - 1)
        }
        override fun nextEpisode() {
            if (hasNextEpisode) playEpisodeAt(episodeIndex + 1)
        }
        override fun openEpisodes() {
            this@PlayerActivity.openEpisodes()
        }
        override fun openTracks() {
            closePanels(refocus = false)
            openSoundPanel()
        }
        // The chip says what the panel says: the sound track's own language, else the rules' answer
        // for this copy (owner, 23 Nov: the chip read "Arabic dubbed" beside a panel that said English).
        override fun soundNow() = liveSound() ?: chipSound()
        override fun subtitlesNow() = liveSubtitles()
        override fun openSettings() {
            if (!isLive) { if (settingsOpen) closeSettingsList() else openSettingsList(); return }
            if (menuPanel.visibility == View.VISIBLE) closeMenu() else showSettings()
        }
        override fun openVersions() {
            closePanels(refocus = false)
            openSoundPanel()
        }
        override fun beforeAction() = closePanels(refocus = false)
        override fun onControlsHidden() {
            playerView.requestFocus()
        }
        override fun onBottomShown(shown: Boolean) {
            // Words over words (3 Dec): the lines stand above the timeline while it shows; Higher already does.
            val sv = playerView.subtitleView ?: return
            val up = if (shown && prefs.subtitlePosition != 1) -playerView.height * 0.2f else 0f
            sv.animate().translationY(up).setDuration(GlintMotion.PILL_OUT).start()
        }
    }

    private fun seekVod(deltaMs: Long) {
        val p = player ?: return
        val duration = p.duration
        val max = if (duration != C.TIME_UNSET && duration > 0) duration - 1_000 else Long.MAX_VALUE
        val before = seekPosition()
        val target = (before + deltaMs).coerceIn(0, max)
        requestSeek(target)
        diagSeek(deltaMs, before, target, toolbar = true, bubble = false)
    }

    /** Key code of the last seek key (diagnostics: some remotes send other codes for Left/Right). */
    private var diagSeekKey = 0
    private var diagSeekSeq = 0

    /**
     * Diagnostics (review 1.1I and the bubble with the toolbar hidden): every seek with the key that
     * asked for it, whether the toolbar was open, from where to where, whether the bubble showed,
     * and where the video really was a moment later (a jump further than asked shows up here).
     */
    private fun diagSeek(deltaMs: Long, before: Long, target: Long, toolbar: Boolean, bubble: Boolean) {
        if (!Diag.enabled) return
        // From the controls (timeline or the jump buttons) no seek key is involved: say so, not a stale key.
        val key = if (toolbar) "controls" else KeyEvent.keyCodeToString(diagSeekKey).removePrefix("KEYCODE_")
        val where = if (toolbar) "toolbar open" else "toolbar hidden"
        Diag.log("seek", "$key ${if (deltaMs > 0) "+" else "−"}${kotlin.math.abs(deltaMs) / 1000} s, $where: " +
            "${formatDuration(before)} → ${formatDuration(target)}${if (toolbar) "" else if (bubble) ", bubble shown" else ", bubble NOT shown"}" +
            if (toolbar || diagSeekHow.isEmpty()) "" else " · $diagSeekHow")
        val seq = ++diagSeekSeq
        playerView.postDelayed({
            if (seq != diagSeekSeq) return@postDelayed   // Pressed again since: that seek moved it, not this one.
            val now = player?.currentPosition ?: return@postDelayed
            val off = now - target
            // Playing on for 2.5 s moves it about that much; more than 4 s off means it went elsewhere.
            if (off > 4_000 || off < -1_500) Diag.log("seek", "landed at ${formatDuration(now)}, asked for ${formatDuration(target)} (${if (off > 0) "+" else "−"}${kotlin.math.abs(off) / 1000} s off)")
        }, 2_500)
    }

    /**
     * Holding a seek key: every seek on a network stream starts a new download, so the presses
     * add up and the player jumps once you let go (a single press still seeks at once).
     */
    private var seekTarget = -1L
    private var lastSeekAt = 0L
    private val commitSeek = Runnable {
        val target = seekTarget
        seekTarget = -1
        if (target >= 0) { seekAskedAt = SystemClock.uptimeMillis(); seekAskedTo = target; player?.seekTo(target) }
    }

    /** Test builds: when the last jump was asked, to say how long its picture took (pe7). */
    private var seekAskedAt = 0L
    private var seekAskedTo = -1L
    private val seekMode = SeekMode()

    /** Where playback is, or where it is about to jump to. */
    private fun seekPosition(): Long = if (seekTarget >= 0) seekTarget else player?.currentPosition ?: 0

    /** Test builds: where the player really is, every 300 ms for 6 s after a seek ("SeekProbe" in the log). */
    private fun probeSeek(target: Long) {
        if (!BuildConfig.DEBUG) return
        val started = SystemClock.uptimeMillis()
        val tick = object : Runnable {
            override fun run() {
                val p = player ?: return
                val t = SystemClock.uptimeMillis() - started
                android.util.Log.d("SeekProbe", "t=${t}ms target=${target / 1000.0} pos=${p.currentPosition / 1000.0} buffered=${p.bufferedPosition / 1000.0} state=${p.playbackState} playing=${p.isPlaying} pendingTarget=${seekTarget / 1000.0}")
                if (t < 6000) playerView.postDelayed(this, 300)
            }
        }
        playerView.post(tick)
    }

    private fun requestSeek(target: Long) {
        probeSeek(target)
        // For the report: where a run of presses started, where it asked to go, and when.
        diagSeek = longArrayOf(diagSeek?.get(0) ?: (player?.currentPosition ?: 0), target, SystemClock.elapsedRealtime())
        diagSeekCount++
        val now = SystemClock.uptimeMillis()
        val burst = seekTarget >= 0 || now - lastSeekAt < 500
        lastSeekAt = now
        playerView.removeCallbacks(commitSeek)
        if (burst) {
            seekTarget = target
            playerView.postDelayed(commitSeek, 400)
        } else {
            seekTarget = -1
            seekAskedAt = SystemClock.uptimeMillis()
            seekAskedTo = target
            player?.seekTo(target)
        }
    }

    private fun cancelPendingSeek() {
        seekTarget = -1
        if (::playerView.isInitialized) playerView.removeCallbacks(commitSeek)
    }

    private fun setupVodChrome() {
        updateEpisodeButtons()
        loadEpisodeQueue()
    }

    // ---- Versions: the title's other copies (package 2, item 2, approved 2026-11-12) ----

    private var versions: Versions.CopySet? = null

    /** The copy playing: its type and list id (the movie, or the episode's series). */
    /**
     * What the copy playing really holds (its picture height, sound and subtitle languages), kept for
     * its title's page and this panel (CopyTracks): a copy played once is never "not known" again.
     */
    private fun keepTracks(tracks: androidx.media3.common.Tracks) {
        val (type, id) = currentCopy() ?: return
        if (type != ContentType.MOVIE) return
        var height = player?.videoSize?.let { Versions.pictureHeight(it.width, it.height) } ?: 0
        val audio = ArrayList<String>()
        val subs = ArrayList<String>()
        for (g in tracks.groups) for (i in 0 until g.length) {
            val f = g.getTrackFormat(i)
            when (g.type) {
                androidx.media3.common.C.TRACK_TYPE_VIDEO -> Versions.pictureHeight(f.width, f.height).let { if (it > height) height = it }
                androidx.media3.common.C.TRACK_TYPE_AUDIO -> CopyTracks.languageName(f.language)?.let { if (it !in audio) audio.add(it) }
                androidx.media3.common.C.TRACK_TYPE_TEXT -> CopyTracks.subtitleName(f)?.let { if (it !in subs) subs.add(it) }
            }
        }
        if (height <= 0 && audio.isEmpty()) return
        val item = StreamItem(type, id, watchEntry?.title ?: "", null, null, watchEntry?.ext, null, null)
        CopyTracks.save(this, item, CopyTracks.Tracks(height, audio, subs))
    }

    private fun currentCopy(): Pair<ContentType, String>? {
        val e = watchEntry ?: return null
        return if (e.type == ContentType.SERIES) e.seriesId?.let { ContentType.SERIES to it } else ContentType.MOVIE to e.id
    }

    private fun loadVersions() {
        val (type, id) = currentCopy() ?: return
        lifecycleScope.launch {
            val item = StreamItem(type, id, watchEntry?.title ?: "", watchEntry?.image, null, watchEntry?.ext, null, null)
            val set = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Versions.of(this@PlayerActivity, api, item) }.getOrNull() }
                ?: return@launch
            versions = set
            val many = set.copies.size > 1
            val mine = set.copies.firstOrNull { it.item.id == id }
            // The sound chip comes from the rules (chipSound), not from the copy's name: a name's guess
            // ("Arabic dubbed" for a copy that plays in English) is not shown as a fact.
            controls.language = null
        }
    }

    // ---- The panel of sound, subtitles and versions: the same piece as the title page's ([SoundPanel]) ----

    private val soundPanel by lazy { SoundPanel(this, findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.widget.FrameLayout) }

    /** The title playing, as its page knows it: the film's copy, or the series' copy (every episode of it). */
    private fun titleItem(): StreamItem? {
        val (type, id) = currentCopy() ?: return null
        return StreamItem(type, id, watchEntry?.title ?: "", watchEntry?.image, null, watchEntry?.ext, null, null)
    }

    /**
     * The title the picks are kept under: the title page's own when it opened the player, else the copy
     * playing (review 24 Nov: for a title not matched, the page and the player kept them apart).
     */
    private fun pickItem(): StreamItem? {
        val t = titleItem() ?: return null
        val id = intent.getStringExtra(EXTRA_PICK_ID) ?: return t
        return t.copy(id = id, ratingId = intent.getStringExtra(EXTRA_PICK_RATING))
    }

    /** A subtitle track's name as the panel shows it: what its words showed, when they were seen (review 24 Nov). */
    private fun shownSubtitleName(f: androidx.media3.common.Format, confirmed: Map<String, String>): String {
        val name = CopyTracks.subtitleName(f) ?: CopyChoice.UNNAMED
        return confirmed[name] ?: name
    }

    private fun confirmedNames(): Map<String, String> = titleItem()?.let { CopyTracks.known(this, it)?.confirmed }.orEmpty()

    /** What the file playing really holds, as the player has it in front of it. */
    private fun liveTracks(): CopyTracks.Tracks? {
        val p = player ?: return null
        var height = p.videoSize.let { Versions.pictureHeight(it.width, it.height) }
        val audio = ArrayList<String>(); val subs = ArrayList<String>()
        val confirmed = confirmedNames()
        for (g in p.currentTracks.groups) for (i in 0 until g.length) {
            if (!g.isTrackSupported(i)) continue
            val f = g.getTrackFormat(i)
            when (g.type) {
                C.TRACK_TYPE_VIDEO -> Versions.pictureHeight(f.width, f.height).let { if (it > height) height = it }
                C.TRACK_TYPE_AUDIO -> CopyTracks.languageName(f.language)?.let { if (it !in audio) audio.add(it) }
                C.TRACK_TYPE_TEXT -> if (!isEmptyCaptions(f)) CopyTracks.subtitleName(f)?.let { confirmed[it] ?: it }?.let { if (it !in subs) subs.add(it) }
            }
        }
        return CopyTracks.Tracks(height, audio, subs, confirmed)
    }

    /** The sound heard now, and the subtitles shown now (Off when none): the truth, not what was saved. */
    private fun liveSound(): String? {
        val p = player ?: return null
        for (g in p.currentTracks.groups) if (g.type == C.TRACK_TYPE_AUDIO) for (i in 0 until g.length)
            if (g.isTrackSelected(i)) return CopyTracks.languageName(g.getTrackFormat(i).language)
        return null
    }

    private fun liveSubtitles(): String {
        val p = player ?: return CopyChoice.OFF
        if (C.TRACK_TYPE_TEXT in p.trackSelectionParameters.disabledTrackTypes) return CopyChoice.OFF
        for (g in p.currentTracks.groups) if (g.type == C.TRACK_TYPE_TEXT) for (i in 0 until g.length)
            if (g.isTrackSelected(i) && !isEmptyCaptions(g.getTrackFormat(i))) return shownSubtitleName(g.getTrackFormat(i), confirmedNames())
        return CopyChoice.OFF
    }

    /** The panel's sound for the copy playing, kept until the tracks or the copies change (the chips ask twice a second). */
    private var chipSoundKept: String? = null
    private var chipSoundFor: String? = null

    private fun chipSound(): String? {
        val key = "${currentCopy()?.second}:${versions?.copies?.size}:${player?.currentTracks?.groups?.size}"
        if (chipSoundFor != key) { chipSoundFor = key; chipSoundKept = runCatching { playerPanel()?.soundNow }.getOrNull() }
        return chipSoundKept
    }

    /** The title's copies as the rules see them: the one playing with what the player has in front of it. */
    private fun panelCopies(): Pair<List<CopyChoice.Copy>, String?> {
        val (_, id) = currentCopy() ?: return emptyList<CopyChoice.Copy>() to null
        val live = liveTracks()
        val set = versions
        if (set != null && set.copies.any { it.item.id == id })
            return set.copies.map { ChoiceSource.copy(this, it, set, if (it.item.id == id) live else null) } to ChoiceSource.own(this, set)
        return listOf(CopyChoice.Copy(id, fileSounds = live?.audio?.takeIf { it.isNotEmpty() }, fileSubs = live?.subtitles, fileHeight = live?.height ?: 0,
            onPicture = titleItem()?.let { CopyTracks.onPicture(this, it) })) to null
    }

    /** What is chosen now, as the rules' picks: the copy playing, with its sound and its subtitles as they are. */
    private fun pickedLive() = CopyChoice.Picked(sound = liveSound(), subtitles = liveSubtitles(), copy = currentCopy()?.second)

    private fun playerPanel(): CopyChoice.Panel? {
        val (copies, own) = panelCopies()
        if (copies.isEmpty()) return null
        return CopyChoice.panel(copies, own, pickedLive(), Versions::playable)
    }

    /**
     * The Sound panel stays with the viewer through a change of version, as on the title page (owner,
     * 24 Nov: after a version change the panel was gone, and the subtitles had to be found again):
     * the new version's screen opens it again on the line that was picked, once it plays.
     */
    private fun reopenPanelAfterSwitch() {
        val focus = intent.getStringExtra(EXTRA_PANEL_FOCUS) ?: return
        intent.removeExtra(EXTRA_PANEL_FOCUS)
        titleShown = true
        playerView.postDelayed({
            if (isFinishing || endScreen != null || soundPanel.isOpen || isInPictureInPictureModeCompat()) return@postDelayed
            controls.show()
            playerView.post { openSoundPanel(focus) }
        }, 300)
    }

    private fun openSoundPanel(focusOn: String? = null) {
        if (isLive) { openLiveSoundPanel(); return }
        val model = playerPanel()
        if (model == null || (model.sound.size < 2 && model.subtitles.isEmpty() && model.versions.isEmpty())) {
            showToast(this, "This title has one sound and no subtitles", Toast.LENGTH_SHORT)
            return
        }
        val root = findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
        val anchor = findViewById<View?>(R.id.vc_tracks)
        val at = IntArray(2); anchor?.getLocationInWindow(at)
        val rootAt = IntArray(2).also { root.getLocationInWindow(it) }
        val dp = resources.displayMetrics.density
        if (controlsShown()) controls.hold(true)
        soundPanel.onClosed = {
            controls.hold(false)
            anchor?.requestFocus()
        }
        // Its foot just above the timeline and its line of times (owner's picture, 23 Nov: it covered half
        // the timeline), over the middle of the button it opened from; it grows upward.
        val line = findViewById<View?>(R.id.vc_meta)?.takeIf { it.isShown } ?: findViewById<View?>(R.id.vc_timeline)?.takeIf { it.isShown }
        val lineAt = IntArray(2); line?.getLocationInWindow(lineAt)
        val foot = (if (line != null) lineAt[1] - rootAt[1] else root.height - (190 * dp).toInt()) - (10 * dp).toInt()
        soundPanel.open(top = (72 * dp).toInt(), left = (48 * dp).toInt(), focusOn = focusOn,
            model = ::playerPanel, extra = ::pictureLine, bottom = foot, dim = true,
            centerOn = if (anchor != null && anchor.isShown) at[0] - rootAt[0] + anchor.width / 2 else null, onPick = ::pickedInPlayer)
    }

    // ---- Live: Sound, Subtitles and Version (the channel's copies) in the same panel as films (approved 26 Nov, answer 8) ----

    private fun trackName(f: androidx.media3.common.Format, n: Int, kind: String): String =
        CopyTracks.languageName(f.language) ?: f.label?.takeIf { it.isNotBlank() } ?: "$kind $n"

    /** The panel's lists for the channel playing: its sounds and subtitles as the stream has them, its copies as versions. */
    private fun livePanel(): CopyChoice.Panel? {
        val p = player ?: return null
        val ch = currentChannel ?: return null
        val sounds = ArrayList<CopyChoice.Line>(); var soundNow: String? = null
        val subs = ArrayList<CopyChoice.Line>(); var subsNow = CopyChoice.OFF
        var a = 0; var t = 0
        p.currentTracks.groups.forEachIndexed { gi, g ->
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val f = g.getTrackFormat(i)
                when (g.type) {
                    C.TRACK_TYPE_AUDIO -> {
                        val name = trackName(f, ++a, "Sound")
                        val label = if (sounds.any { it.label == name }) "$name ${sounds.count { it.label.startsWith(name) } + 1}" else name
                        sounds += CopyChoice.Line("a:$gi:$i", label)
                        if (g.isTrackSelected(i)) soundNow = "a:$gi:$i"
                    }
                    C.TRACK_TYPE_TEXT -> if (!isEmptyCaptions(f)) {
                        subs += CopyChoice.Line("s:$gi:$i", trackName(f, ++t, "Subtitles"))
                        if (g.isTrackSelected(i)) subsNow = "s:$gi:$i"
                    }
                }
            }
        }
        if (subs.isNotEmpty()) subs.add(0, CopyChoice.Line(CopyChoice.OFF, "Off"))
        val copies = LiveChannels.copiesOf(ch.id)
        val now = playingCopy ?: ch.id
        val versions = if (copies.size < 2) emptyList() else copies.mapIndexed { i, c ->
            val f = c.facts
            val note = listOfNotNull(f.region?.let { LIVE_LANGUAGES[it] ?: it }, if (f.backup) "backup" else null, if (f.hevc) "HEVC" else null).joinToString("  ·  ").ifEmpty { null }
            CopyChoice.Line(c.id, if (i == 0) "Copy 1 (best)" else "Copy ${i + 1}", note, badge = f.quality)
        }
        if (sounds.size < 2 && subs.isEmpty() && versions.isEmpty()) return null
        return CopyChoice.Panel(null, if (sounds.size >= 2) sounds else emptyList(), subs, emptyList(), CopyChoice.Copy(now), emptyList(),
            soundNow = soundNow, subtitlesNow = subsNow, versions = versions, versionNow = now)
    }

    private fun openLiveSoundPanel() {
        val model = livePanel()
        if (model == null) {
            showToast(this, "This channel has one sound, no subtitles and one copy", Toast.LENGTH_SHORT)
            return
        }
        // The highlight starts on the sound in use, or (one sound) on the copy playing.
        val focusOn = if (model.sound.isEmpty() && model.versionNow != null) SoundPanel.VERSION + model.versionNow else null
        val root = findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0)
        val dp = resources.displayMetrics.density
        soundPanel.onClosed = { playerView.requestFocus() }
        soundPanel.open(top = (72 * dp).toInt(), left = (48 * dp).toInt(), focusOn = focusOn, model = ::livePanel,
            bottom = root.height - (48 * dp).toInt(), dim = true, onPick = ::pickedLive)
    }

    private fun pickedLive(column: String, value: String) {
        val p = player ?: return
        when (column) {
            SoundPanel.SOUND, SoundPanel.SUBTITLES -> {
                if (value == CopyChoice.OFF) {
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                } else {
                    val (gi, i) = value.substring(2).split(':').map { it.toInt() }
                    val g = p.currentTracks.groups.getOrNull(gi) ?: return
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(g.type, false)
                        .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
                    if (g.type == C.TRACK_TYPE_AUDIO) g.getTrackFormat(i).language?.let { prefs.audioLanguage = it }
                }
                window.decorView.postDelayed({ if (soundPanel.isOpen) soundPanel.refill(column + value) }, 350)
            }
            else -> {
                if (value == (playingCopy ?: currentChannel?.id)) return
                // The viewer's pick: this copy now, the automatic tries start again from it.
                soundPanel.close()
                copiesTried.clear(); copiesTried += value
                playingCopy = value
                liveRetries = 0
                playerView.removeCallbacks(retryLive)
                playerView.removeCallbacks(keepTryingLive)
                errorView.visibility = View.GONE
                val hls = hlsAllowed()
                fallbackUrl = if (hls) api.liveUrl(value, "ts") else null
                triedFallback = false
                showToast(this, "Changing copy", Toast.LENGTH_SHORT)
                playUrl(api.liveUrl(value, if (hls) "m3u8" else "ts"))
            }
        }
    }

    /**
     * "On the picture already" (owner, 22 Nov): the app cannot see subtitles printed on a copy's
     * picture; the viewer says it once. Offered until it is said, smaller on a copy that has subtitle
     * tracks of its own; never shown again for that version afterwards (undone under "Problem with
     * this title"). The language is taken to be Arabic, the one such providers print.
     */
    private fun pictureLine(): SoundPanel.Extra? {
        val item = titleItem() ?: return null
        if (CopyTracks.onPicture(this, item) != null) return null
        val own = liveTracks()?.subtitles?.isNotEmpty() == true
        return SoundPanel.Extra("On the picture already", null, small = own) {
            CopyTracks.markOnPicture(this, item, "Arabic")
            Diag.log("play", "marked: this version has Arabic on its picture")
            showToast(this, "Saved. This version now says: Arabic on the picture.", Toast.LENGTH_SHORT)
            soundPanel.refill(SoundPanel.SUBTITLES + CopyChoice.onPictureValue("Arabic"))
        }
    }

    /**
     * A line of the panel was pressed in the player. What the file playing has is done at once, with
     * no restart; what only another copy has restarts in that copy from the same second. Every pick is
     * kept for this title with the title page's own three choices, so its pill agrees afterwards.
     */
    private fun pickedInPlayer(column: String, value: String) {
        val p = player ?: return
        val (type, id) = currentCopy() ?: return
        val item = titleItem() ?: return
        val pick = pickItem() ?: item
        val live = liveTracks()
        when (column) {
            SoundPanel.SOUND -> {
                if (live?.audio?.contains(value) == true) {
                    selectTrack(p, C.TRACK_TYPE_AUDIO) { CopyTracks.languageName(it.language) == value }
                    prefs.setChosenAudio(pick, value)
                    // The next episode opens with it too (review 24 Nov: it went back to the old sound).
                    intent.putExtra(EXTRA_AUDIO, CopyChoice.base(value))
                } else return moveByRules(CopyChoice.pickSound(pickedLive(), value), column + value)
            }
            SoundPanel.SUBTITLES -> when {
                value == CopyChoice.OFF -> {
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                    prefs.setChosenSubtitles(pick, CopyChoice.OFF)
                    intent.putExtra(EXTRA_SUBS, CopyChoice.OFF)
                }
                value.endsWith("(on the picture)") && CopyTracks.onPicture(this, item) != null -> {}
                live?.subtitles?.contains(value) == true -> {
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
                    val confirmed = confirmedNames()
                    selectTrack(p, C.TRACK_TYPE_TEXT) { !isEmptyCaptions(it) && shownSubtitleName(it, confirmed) == value }
                    prefs.setChosenSubtitles(pick, value)
                    intent.putExtra(EXTRA_SUBS, value)
                }
                else -> return moveByRules(CopyChoice.pickSubtitles(pickedLive(), value), column + value)
            }
            else -> {
                if (value == id) return
                // Picked by the viewer: a version resting after a failure is tried again at once, as on the
                // title page (review 24 Nov: another version played instead).
                CopyHealth.markOk(ChoiceSource.healthKey(this, type, value))
                val (copies, own) = panelCopies()
                return moveByRules(CopyChoice.pickVersion(copies, own, pickedLive(), value), column + value)
            }
        }
        // The tracks change a moment after they are asked for: the ticks are drawn again then.
        window.decorView.postDelayed({ if (soundPanel.isOpen) soundPanel.refill(column + value) }, 350)
    }

    private fun selectTrack(p: ExoPlayer, type: Int, which: (androidx.media3.common.Format) -> Boolean) {
        for (g in p.currentTracks.groups) if (g.type == type) for (i in 0 until g.length)
            if (g.isTrackSupported(i) && which(g.getTrackFormat(i))) {
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
                return
            }
    }

    /** The pick needs another copy: the rules say which; it starts from the same second with the sound and subtitles picked. */
    private fun moveByRules(next: CopyChoice.Picked, panelFocus: String? = null) {
        val (copies, own) = panelCopies()
        val item = pickItem() ?: return
        val set = versions ?: return
        val play = CopyChoice.panel(copies, own, next, Versions::playable).play.id
        val copy = set.copies.firstOrNull { it.item.id == play } ?: return
        prefs.setChosenAudio(item, next.sound)
        prefs.setChosenSubtitles(item, next.subtitles)
        prefs.setChosenCopy(item, play)
        next.sound?.let { intent.putExtra(EXTRA_AUDIO, CopyChoice.base(it)) }
        next.subtitles?.let { intent.putExtra(EXTRA_SUBS, it) }
        if (play == currentCopy()?.second) { soundPanel.refill(panelFocus); return }
        soundPanel.close()
        // The viewer's own pick: the copies that failed before are not carried over.
        triedCopies.clear()
        showToast(this, "Changing version. It continues from the same second.", Toast.LENGTH_SHORT)
        switchTo(copy, next.sound, next.subtitles, panelFocus)
    }

    /** Another copy of the same title, from the same minute. Its place in Continue watching replaces this one's. */
    private fun switchTo(copy: Versions.Copy, sound: String? = null, subtitles: String? = null, panelFocus: String? = null, auto: Boolean = false) {
        // Tried by itself after a failure and this copy can't be opened: the next one, or the error card
        // (review 10 Dec: the "Trying…" pill stayed for ever).
        fun notThisOne() {
            triedCopies += copy.item.id
            if (!tryAnotherCopy()) showNothingPlays("No other version of it could be opened.")
        }
        fun Intent.picks() = apply {
            if (sound != null) putExtra(EXTRA_AUDIO, sound); if (subtitles != null) putExtra(EXTRA_SUBS, subtitles)
            if (panelFocus != null) putExtra(EXTRA_PANEL_FOCUS, panelFocus)
            if (triedCopies.isNotEmpty()) putExtra(EXTRA_TRIED, triedCopies.joinToString(","))
        }
        val p = player ?: return
        val pos = p.currentPosition.coerceAtLeast(0)
        // The other copy's own length isn't known until it plays (a dubbed copy can be cut into
        // shorter episodes): its card says how far in, not "N min left" from this copy's length
        // (owner, 2026-11-15: a 2 h 26 min episode showed "25 min left").
        val dur = 0L
        val old = watchEntry ?: return
        val title = old.title
        Diag.log("play", "another version chosen: ${Versions.languageLabel(copy.lang, null)} · ${Versions.qualityLabel(copy.height) ?: "unknown quality"}")
        if (copy.item.type == ContentType.MOVIE) {
            val key = "movie_${copy.item.id}"
            val entry = WatchEntry(key, ContentType.MOVIE, copy.item.id, copy.item.ext, title, null, old.image)
            prefs.removeProgress(old.key)
            prefs.saveProgress(entry.copy(position = pos, duration = dur, updated = System.currentTimeMillis()))
            switching = true
            val url = api.movieUrl(copy.item.id, copy.item.ext)
            lifecycleScope.launch {
                learnKind(key, url)
                startActivity(vodIntent(this@PlayerActivity, url, title, key, pos, entry, askResume = false).picks().addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION))
            }
            return
        }
        // A series: the same season and episode in the other copy.
        val ep = episodes.getOrNull(episodeIndex) ?: return if (auto) notThisOne() else Unit
        lifecycleScope.launch {
            val info = runCatching { api.seriesInfo(copy.item.id) }.getOrNull()
            val list = info?.playOrder().orEmpty()
            val same = list.firstOrNull { it.season == ep.season && it.number == ep.number }
            if (same == null) {
                if (auto) notThisOne() else showToast(this@PlayerActivity, "This episode is not in that version", Toast.LENGTH_SHORT)
                return@launch
            }
            Session.seriesQueue = SeriesQueue(copy.item.id, title, old.image ?: info?.cover, list)
            val key = "ep_${same.id}"
            val entry = WatchEntry(key, ContentType.SERIES, same.id, same.ext, title, same.label(), old.image, seriesId = copy.item.id)
            prefs.removeProgress(old.key)
            prefs.saveProgress(entry.copy(position = pos, duration = dur, updated = System.currentTimeMillis()))
            switching = true
            val url = api.episodeUrl(same.id, same.ext)
            learnKind(key, url)
            startActivity(vodIntent(this@PlayerActivity, url, "$title  ·  ${same.label()}", key, pos, entry, askResume = false).picks().addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION))
        }
    }

    /**
     * A copy never played before: one quick look at what the server sends (playlist or file), so the
     * switch starts the right way at once (it failed once on every switch, report 2026-11-13).
     */
    private suspend fun learnKind(key: String, url: String) {
        if (prefs.streamIsHls(key) != null) return
        val probe = runCatching { probeStream(url) }.getOrNull() ?: return
        if (probe.code in 200..299 && !probe.isHtml) prefs.setStreamIsHls(key, probe.isHls)
    }

    /** Episodes started from the series page bring the list along; Continue watching loads it. */
    private fun loadEpisodeQueue() {
        val entry = watchEntry ?: return
        val sid = entry.seriesId ?: return
        val queue = Session.seriesQueue
        if (queue != null && queue.seriesId == sid) {
            applyQueue(queue, entry.id)
            return
        }
        lifecycleScope.launch {
            try {
                val info = api.seriesInfo(sid)
                val q = SeriesQueue(sid, entry.title, entry.image ?: info.cover, info.playOrder())
                Session.seriesQueue = q
                applyQueue(q, entry.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // No list: the episode still plays, just without next/previous.
            }
        }
    }

    private fun applyQueue(queue: SeriesQueue, currentEpisodeId: String) {
        val index = queue.episodes.indexOfFirst { it.id == currentEpisodeId }
        if (index < 0) return
        episodes = queue.episodes
        episodeIndex = index
        seriesId = queue.seriesId
        seriesName = queue.name
        seriesCover = queue.cover
        updateEpisodeButtons()
    }

    /** Titles and episode buttons on the controls (series name + episode, or the movie name). */
    private fun updateEpisodeButtons() {
        val entry = watchEntry
        val isEpisode = entry?.type == ContentType.SERIES
        val titleText = when {
            isCatchup -> vodTitle
            isEpisode -> seriesName.ifEmpty { entry?.title ?: vodTitle }
            else -> vodTitle
        }
        // "S1 · E1 · Winter Is Coming": the episode's own name only when the provider gives a real one,
        // never its file's name ("Chernobyl s01e01" on the emulator, 23 Nov).
        val episodeText = if (isEpisode) episodes.getOrNull(episodeIndex)?.let { e ->
            TextRules.line(listOfNotNull("S${e.season}", e.number?.let { "E$it" }, EpisodeRow.realName(e.title)))
        } ?: entry?.subtitle else null
        val upNext = if (hasNextEpisode) episodes[episodeIndex + 1].label() else null
        controls.bind(titleText, episodeText, episodes.isNotEmpty(), hasPreviousEpisode, hasNextEpisode, upNext)
        showTitleLogo()
        if (isEpisode) showEpisodeName()
    }

    /**
     * The episode's real name from the library when the provider gives only a file's name (owner,
     * 23 Nov: the line said "S1 · E1" with no name). The same names the title page shows.
     */
    private fun showEpisodeName() {
        val e = episodes.getOrNull(episodeIndex) ?: return
        val number = e.number ?: return
        // TMDB's name first: it replaces the provider's as soon as it is known (owner, 23 Nov).
        val item = titleItem() ?: return
        val index = episodeIndex
        lifecycleScope.launch {
            val name = runCatching { TitlePageData.season(item, e.season) }.getOrDefault(emptyList()).firstOrNull { it.number == number }?.name
                ?.let { EpisodeRow.realName(it) } ?: return@launch
            if (episodeIndex == index) controls.showEpisodeLine("S${e.season}  ·  E$number  ·  $name")
        }
    }

    private var logoFor: String? = null

    // ---- "More like this" (approved pictures player-11 and player-19; owner, 23 Nov) ----

    private val SHELF_MIN = 3

    private var filmFactsShown = false

    /** A film's line under its logo: its year and its length ("2014  ·  2 h 49 min"). */
    private fun showFilmFacts() {
        val p = player ?: return
        val minutes = (p.duration.takeIf { it > 0 } ?: return) / 60_000
        filmFactsShown = true
        val length = lengthText(minutes.toInt(), long = true) ?: return
        val item = titleItem()
        lifecycleScope.launch {
            val saved = item?.let { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Ratings.db.saved(Ratings.keyOf(it.type, it.ratingId ?: it.id)) }.getOrNull() } }
            val year = saved?.year?.takeIf { it > 1900 }
            // Year, length and the first genre: the title page's facts (approved picture B, 23 Nov).
            val genre = saved?.genres?.split(',', '/', '|')?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }
            val words = listOfNotNull(year?.toString(), length, genre).joinToString("  ·  ")
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "film line: '$words' controls=${::controls.isInitialized}")
            if (::controls.isInitialized) controls.showFacts(words)
        }
    }
    /** The title page's own list for this title (Taste.moreLikeThis), from the viewer's playlist. */
    private var moreLike: List<StreamItem> = emptyList()
    private var moreLikeFor: String? = null

    private fun loadMoreLike() {
        if (isLive || isCatchup) return
        val item = titleItem() ?: return
        if (moreLikeFor == "${item.type}:${item.id}") return
        moreLikeFor = "${item.type}:${item.id}"
        lifecycleScope.launch {
            val all = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Session.all(api, item.type) }.getOrDefault(emptyList()) }
            if (all.isEmpty()) return@launch
            val recs = runCatching { TitlePageData.recommended(this@PlayerActivity, item) }.getOrDefault(emptyList())
            val keys = prefs.watchedKeys()
            val series = item.type == ContentType.SERIES
            val list = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                runCatching { Taste.moreLikeThis(this@PlayerActivity, item, all, emptySet(), { s -> WorkKeys.watched(keys, (if (series) "ep_" else "movie_") + s.id) }, recommendedRefs = recs) }.getOrDefault(emptyList())
            }
            moreLike = list.filter { it.id != item.id }
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "more like this: ${moreLike.size} titles")
            if (!series && ::controls.isInitialized) controls.setFilmShelf(if (moreLike.size >= SHELF_MIN) "More like this" else null)
        }
    }

    /** A row of posters with their names: OK keeps this place and opens that title's page. */
    private fun posterRow(list: List<StreamItem>): androidx.recyclerview.widget.RecyclerView {
        val d = resources.displayMetrics.density
        val rv = androidx.recyclerview.widget.RecyclerView(this).apply {
            layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this@PlayerActivity, androidx.recyclerview.widget.LinearLayoutManager.HORIZONTAL, false)
            setPadding(0, 0, resources.getDimensionPixelSize(R.dimen.g_edge), (6 * d).toInt())
            itemAnimator = null
        }
        // Room for the highlighted poster to grow, the app's one way (FocusBox), not clipping turned off by hand.
        FocusBox.usePadding(rv)
        val adapter = ItemAdapter(grid = true, onClick = { _, s -> openFromRow(s) }, onLongClick = null, layout = R.layout.item_g_poster_named)
        rv.adapter = adapter
        adapter.submit(list)
        return rv
    }

    private fun rowTitle(): View = android.widget.LinearLayout(this).apply {
        orientation = android.widget.LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.BOTTOM
        addView(TextView(this@PlayerActivity).apply { androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Title); setTextColor(0xFFFFFFFF.toInt()); text = "More like this" })
        addView(TextView(this@PlayerActivity).apply {
            androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label); text = "from your playlist"
            setPadding((14 * resources.displayMetrics.density).toInt(), 0, 0, (3 * resources.displayMetrics.density).toInt())
        })
    }

    private fun openFromRow(s: StreamItem) {
        // This title's place is kept first; Back from that page goes where this one was opened from.
        player?.let { saveVodPosition(it) }
        startActivity(TitlePages.intent(this, s, "${vodTitle}  \u203a  More like this"))
        finish()
    }

    /** The row's ends hold the highlight: Left on the first poster and Right on the last go nowhere. */
    private fun rowKey(rv: androidx.recyclerview.widget.RecyclerView, event: KeyEvent): Boolean? {
        if (event.keyCode != KeyEvent.KEYCODE_DPAD_LEFT && event.keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) return null
        val f = rv.findFocus() ?: return null
        val card = rv.findContainingItemView(f) ?: return null
        val at = rv.getChildAdapterPosition(card)
        val last = (rv.adapter?.itemCount ?: 1) - 1
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && at <= 0 || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && at >= last) return true
        return super.dispatchKeyEvent(event)
    }

    private fun focusFirstPoster(rv: androidx.recyclerview.widget.RecyclerView, tries: Int = 0) {
        val v = rv.getChildAt(0)
        if (v != null) v.requestFocus() else if (tries < 30) rv.postDelayed({ focusFirstPoster(rv, tries + 1) }, 100)
    }

    /** The film's shelf: Down while watching a film; it behaves as the Episodes shelf does. */
    private var shelfRow: androidx.recyclerview.widget.RecyclerView? = null

    private fun openFilmShelf() {
        if (moreLike.size < SHELF_MIN) return
        val root = findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.widget.FrameLayout
        val d = resources.displayMetrics.density
        closeMenu(refocus = false)
        if (::controls.isInitialized) controls.hide()
        var holder = shelf
        val key = "film:${titleItem()?.id}"
        if (holder == null || shelfFor != key) {
            holder?.let { root.removeView(it) }
            holder = android.widget.FrameLayout(this).apply {
                background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                    intArrayOf(0xF505060A.toInt(), 0xE605060A.toInt(), 0xA805060A.toInt(), 0x0005060A))
                setPadding(resources.getDimensionPixelSize(R.dimen.g_edge), (56 * d).toInt(), 0, (24 * d).toInt())
            }
            val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
            box.addView(rowTitle())
            val rv = posterRow(moreLike)
            box.addView(rv, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
            holder.addView(box, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
            root.addView(holder, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM))
            shelf = holder
            shelfFor = key
            shelfSeries = null
            shelfRow = rv
        }
        shelfOpen = true
        holder.animate().cancel()
        holder.visibility = View.VISIBLE
        holder.alpha = 0f
        holder.translationY = 20 * d
        holder.animate().alpha(1f).translationY(0f).setDuration(GlintMotion.PANEL_IN).withLayer().start()
        shelfRow?.let { focusFirstPoster(it) }
        holder.removeCallbacks(closeShelfLater)
        holder.postDelayed(closeShelfLater, SHELF_IDLE_MS)
    }

    // ---- The end screen (approved picture player-19; owner, 23 Nov) ----
    //
    // A film ended, or the last episode there is: "You finished", the logo, "Watch again", and "More
    // like this" under them. When the season is still running, the next episode's card, dimmed (not a
    // button), with the day it airs, or "not in your playlist yet" when it has aired.

    private var endScreen: View? = null
    private var endRow: androidx.recyclerview.widget.RecyclerView? = null
    private var endAgain: View? = null
    /**
     * The end screen came in the last seconds while the video still plays, small in the corner
     * (approved picture, owner 23 Nov): Back and Watch credits grow it back; at its real end it goes.
     */
    private var endEarly = false
    /** Back or Watch credits put the early end screen away: it returns only at the video's real end. */
    private var endDismissed = false
    private var endVideoBox: View? = null
    private var endLeft: TextView? = null
    private var endCredits: View? = null
    /**
     * The early end screen built a few seconds ahead, hidden under the video, so that at its moment
     * only the video moves (measured 23 Nov: building it during the shrink made 95% of frames late).
     */
    private var endPrepared: View? = null

    private fun showEndScreen(early: Boolean = false, prepare: Boolean = false) {
        // One thing at a time (review 24 Nov: the list stayed above "You finished" and took every key).
        if (!prepare && settingsOpen) closeSettingsList()
        if (endScreen != null) {
            // The video ended under the early end screen: the small video goes, Watch credits with it.
            if (!early && endEarly) endVideoEnded()
            return
        }
        if (!early) dropPreparedEnd()
        if (early && !prepare && endPrepared != null) { revealEndScreen(); return }
        if (prepare && endPrepared != null) return
        endEarly = early
        val root = findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.widget.FrameLayout
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        if (!prepare) {
            closePanels(refocus = false)
            if (shelfOpen) closeShelf()
            if (::controls.isInitialized) controls.hideNow()
            playCard.hide(animate = false)
        }
        val screen = android.widget.FrameLayout(this).apply {
            // Early: a plain dark page under the video, which shrinks into the corner above it.
            background = if (early) android.graphics.drawable.ColorDrawable(0xFF05060A.toInt()) else android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xF005060A.toInt(), 0xB305060A.toInt(), 0x8005060A.toInt()))
            isClickable = true
        }
        val edge = resources.getDimensionPixelSize(R.dimen.g_edge)
        val top = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        top.addView(TextView(this).apply { androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label); setTextColor(0xD9FFFFFF.toInt()); text = "You finished" })
        val name = TextView(this).apply { androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Title); setTextColor(0xFFFFFFFF.toInt()); text = if (episodes.isNotEmpty()) seriesName.ifEmpty { vodTitle } else vodTitle; setPadding(0, dp(8), 0, 0) }
        val logo = android.widget.ImageView(this).apply { adjustViewBounds = true; maxHeight = dp(56); maxWidth = dp(260); scaleType = android.widget.ImageView.ScaleType.FIT_START; visibility = View.GONE }
        top.addView(logo, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        top.addView(name)
        screen.addView(top, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = edge; topMargin = dp(36) })
        // Watch again, top right.
        val again = Glint.pill(this, "Watch again", R.drawable.ic_g_replay, on = Glint.On.VIDEO).apply {
            setOnClickListener { endDismissed = false; hideEndScreen(); player?.let { p -> p.seekTo(0); p.playWhenReady = true } }
        }
        endAgain = again
        if (early) {
            // The small video's place, its time left, and its two buttons under it (approved picture, 23 Nov).
            val boxW = (root.width * END_VIDEO_SHARE).toInt()
            val boxH = (root.height * END_VIDEO_SHARE).toInt()
            val box = View(this).apply { background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 10 * d; setStroke(dp(1), 0x33FFFFFF) } }
            endVideoBox = box
            screen.addView(box, android.widget.FrameLayout.LayoutParams(boxW, boxH, android.view.Gravity.TOP or android.view.Gravity.END).apply { rightMargin = edge; topMargin = dp(36) })
            val left = TextView(this).apply { androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label); setTextColor(0xE6FFFFFF.toInt()) }
            endLeft = left
            screen.addView(left, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.TOP or android.view.Gravity.END).apply { rightMargin = edge; topMargin = dp(36) + boxH + dp(8) })
            val credits = Glint.pill(this, "Watch credits", R.drawable.ic_g_expand, on = Glint.On.VIDEO).apply {
                setOnClickListener { endBackToVideo() }
            }
            endCredits = credits
            val buttons = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
            buttons.addView(credits)
            buttons.addView(again, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(12) })
            screen.addView(buttons, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.TOP or android.view.Gravity.END).apply { rightMargin = edge; topMargin = dp(36) + boxH + dp(40) })
        } else {
            screen.addView(again, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.TOP or android.view.Gravity.END).apply { rightMargin = edge; topMargin = dp(36) })
        }
        // The next episode, still to come: dimmed, not a button, with its day.
        val bottom = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        nextToCome()?.let { (head, line, number, season) ->
            val card = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 20 * d; setColor(0xE6111419.toInt()); setStroke(dp(1), 0x1FFFFFFF) }
                setPadding(dp(12), dp(12), dp(20), dp(12))
                isFocusable = false
            }
            val still = android.widget.ImageView(this).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP; alpha = 0.45f; clipToOutline = true
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 10 * d; setColor(0xFF1B1F27.toInt()) } }
            card.addView(still, android.widget.LinearLayout.LayoutParams(dp(176), dp(99)))
            val words = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(dp(16), 0, 0, 0) }
            words.addView(TextView(this).apply { androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label); text = head })
            val title = TextView(this).apply { androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Body); setTextColor(0x99FFFFFF.toInt()); text = "Episode $number"; setPadding(0, dp(4), 0, dp(4)) }
            words.addView(title)
            if (line != null) words.addView(TextView(this).apply { androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Body); setTextColor(0xE6FFFFFF.toInt()); text = line })
            card.addView(words)
            bottom.addView(card, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(28) })
            // Its name and picture from TMDB when TMDB has them already.
            titleItem()?.let { item -> lifecycleScope.launch {
                val t = runCatching { TitlePageData.season(item, season) }.getOrDefault(emptyList()).firstOrNull { it.number == number } ?: return@launch
                EpisodeRow.realName(t.name)?.let { title.text = "$number  \u00b7  $it" }
                t.still?.let { still.load("https://image.tmdb.org/t/p/w300$it") }
            } }
        }
        if (moreLike.isNotEmpty()) {
            bottom.addView(rowTitle())
            val rv = posterRow(moreLike)
            endRow = rv
            bottom.addView(rv, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        screen.addView(bottom, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM).apply { leftMargin = edge; bottomMargin = dp(24) })
        // Early: under the video, so the video shows above it in the corner; otherwise on top.
        if (early) root.addView(screen, root.indexOfChild(playerView).coerceAtLeast(0), android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT))
        else root.addView(screen, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT))
        screen.alpha = 0f
        if (prepare) {
            // Built now, shown at its moment: hidden under the video, no highlight, no keys.
            screen.visibility = View.INVISIBLE
            endPrepared = screen
        } else {
            endScreen = screen
            if (early) countAsWatched()
            // Early: the video slides into the corner first; the words and posters come in once it has
            // landed (the slide, chosen by the owner on the TV, 24 Nov).
            screen.animate().alpha(1f).setStartDelay(if (early) 520 else 0).setDuration(if (early) 300 else 200).withLayer().start()
            if (early) videoToCorner(true)
        }
        // The logo in place of the name, when the library has one.
        titleItem()?.let { item -> lifecycleScope.launch {
            val url = (GlintArt.known(this@PlayerActivity, item) ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { GlintArt.find(this@PlayerActivity, item) }.getOrNull() })?.logoUrl ?: return@launch
            logo.load(url) { listener(onSuccess = { _, _ -> logo.visibility = View.VISIBLE; name.visibility = View.GONE }) }
        } }
        if (prepare) {
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "end screen: prepared ahead")
            return
        }
        // The highlight on the first poster; with no row, on Watch again.
        endRow?.let { focusFirstPoster(it) } ?: again.post { again.requestFocus() }
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "end screen: ${if (episodes.isNotEmpty()) "series" else "film"}, ${moreLike.size} like it, next to come ${nextToCome()?.first}")
    }

    /** The next episode when the playlist does not have it yet: its line ("Next episode · not out yet"), its day, its number and season. */
    private fun nextToCome(): Quad? {
        if (episodes.isEmpty()) return null
        val item = titleItem() ?: return null
        val n = TitlePageData.known(item)?.next ?: return null
        if (episodes.any { it.season == n.season && it.number == n.episode }) return null
        val date = runCatching { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(n.airDate ?: "") }.getOrNull()
        val day = date?.let { java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.getDefault()).format(it) }
        return when {
            date == null -> Quad("Next episode  \u00b7  not out yet", null, n.episode, n.season)
            date.time > System.currentTimeMillis() -> Quad("Next episode  \u00b7  not out yet", "Airs $day", n.episode, n.season)
            // Aired, but the provider has not added it yet: never a guessed day for that.
            else -> Quad("Next episode  \u00b7  not in your playlist yet", "Aired $day", n.episode, n.season)
        }
    }

    private data class Quad(val first: String, val second: String?, val third: Int, val fourth: Int)

    /** The prepared end screen at its moment: only the video moves, then the words and posters fade in. */
    private fun revealEndScreen() {
        val screen = endPrepared ?: return
        endPrepared = null
        closePanels(refocus = false)
        if (shelfOpen) closeShelf()
        if (::controls.isInitialized) controls.hideNow()
        playCard.hide(animate = false)
        endEarly = true
        endScreen = screen
        countAsWatched()
        screen.visibility = View.VISIBLE
        videoToCorner(true)
        screen.animate().alpha(1f).setStartDelay(GlintMotion.END_WAIT).setDuration(GlintMotion.END_IN).withLayer().start()
        endRow?.let { focusFirstPoster(it) } ?: endAgain?.post { endAgain?.requestFocus() }
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "end screen: ${if (episodes.isNotEmpty()) "series" else "film"} (prepared), ${moreLike.size} like it, next to come ${nextToCome()?.first}")
    }

    /** A prepared end screen no longer wanted (the viewer went back, another episode, the real end). */
    private fun dropPreparedEnd() {
        val screen = endPrepared ?: return
        endPrepared = null
        if (endScreen == null) { endRow = null; endAgain = null; endVideoBox = null; endLeft = null; endCredits = null }
        (screen.parent as? android.view.ViewGroup)?.removeView(screen)
    }

    /** The video into the corner (true) or back to full screen (false), moving, never in one jump. */
    private fun videoToCorner(small: Boolean) {
        val edge = resources.getDimensionPixelSize(R.dimen.g_edge).toFloat()
        VideoCorner.move(playerView, small, END_VIDEO_SHARE, edge, 36 * resources.displayMetrics.density)
    }

    /** Back or Watch credits on the early end screen: the video full screen again; the end screen returns at its real end. */
    private fun endBackToVideo() {
        endDismissed = true
        hideEndScreen()
    }

    /** The video ended under the early end screen: no small video left, no Watch credits; Back now leaves. */
    private fun endVideoEnded() {
        endEarly = false
        playerView.animate().cancel()
        playerView.animate().alpha(0f).setDuration(GlintMotion.END_VIDEO_OUT).start()
        endVideoBox?.visibility = View.GONE
        endLeft?.visibility = View.GONE
        val credits = endCredits
        val hadFocus = credits?.isFocused == true
        credits?.visibility = View.GONE
        if (hadFocus) endAgain?.requestFocus()
    }

    private fun hideEndScreen() {
        val screen = endScreen ?: return
        endScreen = null
        endRow = null
        endAgain = null
        endVideoBox = null
        endLeft = null
        endCredits = null
        val wasEarly = endEarly
        val moved = endEarly || playerView.scaleX != 1f || playerView.alpha != 1f
        endEarly = false
        screen.animate().cancel()
        if (moved) videoToCorner(false)
        // Early: the page lies under the video, which covers it as it grows; it goes once the video is full,
        // so nothing else is drawn while the video moves (measured 23 Nov).
        if (wasEarly) screen.postDelayed({ (screen.parent as? android.view.ViewGroup)?.removeView(screen) }, 480)
        else screen.animate().alpha(0f).setDuration(GlintMotion.PANEL_OUT).withLayer().withEndAction { (screen.parent as? android.view.ViewGroup)?.removeView(screen) }.start()
        playerView.requestFocus()
    }

    private fun endKey(event: KeyEvent): Boolean {
        val screen = endScreen ?: return false
        if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            // While the video still plays small: back to it, full screen. After its end: leave.
            if (event.action == KeyEvent.ACTION_UP) { if (endEarly) endBackToVideo() else finish() }
            return true
        }
        val row = endRow
        val again = endAgain
        val credits = endCredits?.takeIf { it.visibility == View.VISIBLE }
        val f = screen.findFocus()
        if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> { if (row != null && f != null && row.findContainingItemView(f) != null) (credits ?: again)?.requestFocus(); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { if ((f === again || f === credits) && row != null) focusFirstPoster(row); return true }
            KeyEvent.KEYCODE_DPAD_LEFT -> if (f === again && credits != null) { credits.requestFocus(); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (f === credits) { again?.requestFocus(); return true }
        }
        if (row != null && f != null && row.findContainingItemView(f) != null) rowKey(row, event)?.let { return it }
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) return true
        return super.dispatchKeyEvent(event)
    }

    /** The title's logo in place of its name (approved picture player-01), from the library's art; its name stays when there is none. */
    private fun showTitleLogo() {
        if (isLive || isCatchup) return
        val item = titleItem() ?: return
        val key = "${item.type}:${item.id}"
        if (logoFor == key) return
        logoFor = key
        controls.showLogo(null)
        loadMoreLike()
        lifecycleScope.launch {
            val art = GlintArt.known(this@PlayerActivity, item) ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { GlintArt.find(this@PlayerActivity, item) }.getOrNull() }
            val url = art?.logoUrl ?: return@launch
            val d = runCatching { coil.Coil.imageLoader(this@PlayerActivity).execute(coil.request.ImageRequest.Builder(this@PlayerActivity).data(url).build()).drawable }.getOrNull()
            if (d != null && logoFor == key) controls.showLogo(d)
        }
    }

    /**
     * Package 4, item 3 (approved 2026-11-13): a finished episode's place in Continue watching goes to the
     * next one (the next season's first after a season's last), at the front, ready to start. The last
     * episode the provider has: nothing (New episodes shows the series when another one comes).
     */
    private fun queueNextEpisode() {
        if (isCatchup || episodes.isEmpty() || seriesId == null) return
        val next = episodes.getOrNull(episodeIndex + 1) ?: return
        if (nextNotAired != null) return
        val entry = WatchEntry("ep_${next.id}", ContentType.SERIES, next.id, next.ext, seriesName, next.label(), seriesCover, seriesId = seriesId)
        prefs.saveProgress(entry.copy(position = 0, duration = 0, updated = System.currentTimeMillis()))
        Diag.log("resume", "Continue watching moved to the next episode")
    }

    private fun playEpisodeAt(index: Int) {
        val ep = episodes.getOrNull(index) ?: return
        airsOn(ep)?.let { showToast(this, "Airs $it · not available yet", Toast.LENGTH_SHORT); return }
        player?.let { saveVodPosition(it); keepPlayed(it) }
        playedMs = 0
        if (playingSince > 0) playingSince = android.os.SystemClock.elapsedRealtime()
        vodRetries = 0
        playerView.removeCallbacks(retryVod)
        episodeIndex = index
        val label = ep.label()
        resumeKey = "ep_${ep.id}"
        vodUrl = api.episodeUrl(ep.id, ep.ext)
        loadWordsStep()
        vodTitle = "$seriesName  ·  $label"
        titleShown = false
        watchEntry = WatchEntry(resumeKey, ContentType.SERIES, ep.id, ep.ext, seriesName, label, seriesCover, seriesId = seriesId)
        startPosition = prefs.position(resumeKey)
        askResume = true
        resumeAsked = false
        probed = false
        errorView.visibility = View.GONE
        updateEpisodeButtons()
        resetEpisodePrompts()
        player?.let { it.trackSelectionParameters = it.trackSelectionParameters.buildUpon().clearOverrides().build(); (it as? ExoPlayer)?.let(::applyTrackPreferences) }
        startVod()
    }

    // ---- The Episodes shelf (approved picture player-10, owner 23 Nov) ----
    //
    // Down opens it along the bottom: the title page's own episode row (season tabs as plain words,
    // five pictures at a time, the year and the count on the right), with the highlight on the
    // episode playing. The video goes on behind it. Back, Up from its top, OK on the episode playing
    // or 15 seconds with no key close it; OK on another episode plays that one. It comes in with a
    // short rise and fade and goes out a little quicker.

    private var shelf: android.widget.FrameLayout? = null
    private var shelfSeries: TitleSeries? = null
    private var shelfFor: String? = null
    private var shelfOpen = false
    private val closeShelfLater = Runnable { closeShelf() }

    private fun openShelf() {
        val item = titleItem() ?: return
        if (item.type != ContentType.SERIES) return openFilmShelf()
        val root = findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.widget.FrameLayout
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        closeMenu(refocus = false)
        if (::controls.isInitialized) controls.hide()
        var holder = shelf
        if (holder == null || shelfFor != item.id) {
            holder?.let { root.removeView(it) }
            // Darker towards the foot, so the words read on any picture; the video goes on behind.
            holder = android.widget.FrameLayout(this).apply {
                background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                    intArrayOf(0xF505060A.toInt(), 0xE605060A.toInt(), 0xA805060A.toInt(), 0x0005060A))
                setPadding(resources.getDimensionPixelSize(R.dimen.g_edge), dp(56), 0, dp(34))
            }
            val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
            holder.addView(box, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
            root.addView(holder, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM))
            shelf = holder
            shelfFor = item.id
            var first = true
            val series = TitleSeries(this, api, prefs, item, box, { null }) {
                // Its episodes came: the highlight onto the one playing, once.
                if (first && shelfSeries?.loaded == true) { first = false; shelfSeries?.focusEpisode(episodes.getOrNull(episodeIndex)?.id ?: "") }
            }
            series.playerMode = true
            shelfRow = null
            series.playingId = { episodes.getOrNull(episodeIndex)?.id }
            series.onPick = { ep ->
                val index = episodes.indexOfFirst { it.id == ep.id }
                closeShelf()
                if (index >= 0 && index != episodeIndex) playEpisodeAt(index)
                true
            }
            shelfSeries = series
            holder.post { series.load() }
            // The highlight goes onto the episode playing as soon as the episodes are drawn (owner,
            // 23 Nov: the shelf opened with no highlight at all; the row's own signal did not come).
            var tries = 0
            val place = object : Runnable {
                override fun run() {
                    if (!shelfOpen || shelf !== holder) return
                    if (series.loaded && holder.findFocus() == null) series.focusEpisode(episodes.getOrNull(episodeIndex)?.id ?: "")
                    if (holder.findFocus() == null && ++tries < 60) holder.postDelayed(this, 150)
                }
            }
            holder.postDelayed(place, 150)
        } else {
            shelfSeries?.refresh()
            shelfSeries?.focusEpisode(episodes.getOrNull(episodeIndex)?.id ?: "")
        }
        shelfOpen = true
        holder.animate().cancel()
        holder.visibility = View.VISIBLE
        holder.alpha = 0f
        holder.translationY = dp(20).toFloat()
        // Drawn once and then only moved and faded as one piece: light for a weak TV.
        holder.animate().alpha(1f).translationY(0f).setDuration(GlintMotion.PANEL_IN).withLayer().start()
        holder.removeCallbacks(closeShelfLater)
        holder.postDelayed(closeShelfLater, SHELF_IDLE_MS)
    }

    private fun closeShelf() {
        val holder = shelf ?: return
        if (!shelfOpen) return
        shelfOpen = false
        holder.removeCallbacks(closeShelfLater)
        holder.animate().cancel()
        holder.animate().alpha(0f).translationY((20 * resources.displayMetrics.density)).setDuration(GlintMotion.PANEL_OUT).withLayer().withEndAction {
            if (!shelfOpen) holder.visibility = View.GONE
        }.start()
        // Back on the video, the controls hidden: the shelf was for finding an episode.
        playerView.requestFocus()
    }

    private fun shelfKey(event: KeyEvent): Boolean {
        val holder = shelf ?: return false
        if (event.action == KeyEvent.ACTION_DOWN) { holder.removeCallbacks(closeShelfLater); holder.postDelayed(closeShelfLater, SHELF_IDLE_MS) }
        if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == KeyEvent.ACTION_UP) closeShelf()
            return true
        }
        val dir = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            else -> 0
        }
        // OK and the rest go to the card or tab that has the highlight.
        if (dir == 0) return super.dispatchKeyEvent(event)
        if (event.action != KeyEvent.ACTION_DOWN) return true
        val f = holder.findFocus()
        if (f == null) { shelfSeries?.focusEpisode(episodes.getOrNull(episodeIndex)?.id ?: ""); return true }
        // The row's own rules first: five at a time, and its ends hold the highlight.
        if (shelfSeries?.onKey(event) == true) return true
        // A film's row of posters: its ends hold the highlight; Up closes the shelf.
        shelfRow?.let { rv -> rowKey(rv, event)?.let { return it } }
        val next = runCatching { android.view.FocusFinder.getInstance().findNextFocus(holder, f, dir) }.getOrNull()
        when {
            next != null -> next.requestFocus()
            // Up from the shelf's top line closes it (it was opened with Down).
            dir == View.FOCUS_UP -> closeShelf()
        }
        return true
    }

    /** Down: the Episodes shelf of a series, or More like this for a film (the old side panel went, r13). */
    private fun openEpisodes() {
        if (isLive || episodes.isEmpty() && moreLike.size < SHELF_MIN) return
        if (shelfOpen) closeShelf() else openShelf()
    }

    /** The settings pop-up closes for another action (the old episodes panel went, r13). */
    private fun closePanels(refocus: Boolean) {
        closeMenu(refocus)
    }

    /** Lets the standard controller (and remote media keys) step through the episode list. */
    private inner class EpisodeAwarePlayer(player: Player) : ForwardingPlayer(player) {
        private val episodeCommands = intArrayOf(
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        )

        override fun isCommandAvailable(command: Int): Boolean = when (command) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM ->
                if (episodes.isNotEmpty()) hasNextEpisode else super.isCommandAvailable(command)
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM ->
                if (episodes.isNotEmpty()) hasPreviousEpisode else super.isCommandAvailable(command)
            else -> super.isCommandAvailable(command)
        }

        override fun getAvailableCommands(): Player.Commands {
            val builder = super.getAvailableCommands().buildUpon()
            for (c in episodeCommands) if (isCommandAvailable(c)) builder.add(c) else builder.remove(c)
            return builder.build()
        }

        override fun hasNextMediaItem(): Boolean = if (episodes.isNotEmpty()) hasNextEpisode else super.hasNextMediaItem()

        override fun hasPreviousMediaItem(): Boolean = if (episodes.isNotEmpty()) hasPreviousEpisode else super.hasPreviousMediaItem()

        override fun seekToNext() {
            if (episodes.isEmpty()) super.seekToNext() else if (hasNextEpisode) playEpisodeAt(episodeIndex + 1)
        }

        override fun seekToNextMediaItem() = seekToNext()

        override fun seekToPrevious() {
            if (episodes.isEmpty()) super.seekToPrevious() else if (hasPreviousEpisode) playEpisodeAt(episodeIndex - 1)
        }

        override fun seekToPreviousMediaItem() = seekToPrevious()
    }

    // ---- Audio & subtitles ----

    /**
     * A film or episode opened without its title page (Continue watching, the phone) starts as the page
     * says it will: the same rules, from what was picked for this title and the viewer's habit (3 Dec, on
     * the TV: the page said French with subtitles off, Continue played English with English subtitles).
     */
    private fun picksOfTitle() {
        if (isLive || isCatchup || intent.hasExtra(EXTRA_AUDIO)) return
        val item = pickItem() ?: return
        val picked = CopyChoice.Picked(
            sound = prefs.chosenAudio(item), subtitles = prefs.chosenSubtitles(item),
            habitSound = prefs.habit("sound"), habitSubtitles = prefs.habit("subs"),
        )
        val known = titleItem()?.let { CopyTracks.known(this, it) }
        val own = runCatching { Ratings.refOf(item.type, item.ratingId ?: item.id)?.let { Ratings.db.originalLanguage(it) } }.getOrNull()?.let(Versions::languageName)
        val copy = CopyChoice.Copy(item.id, fileSounds = known?.audio?.distinct()?.takeIf { it.isNotEmpty() },
            fileSubs = known?.takeIf { !it.fromDetails }?.subtitles?.distinct(), onPicture = titleItem()?.let { CopyTracks.onPicture(this, it) })
        val sound = if (copy.fileSounds != null) CopyChoice.soundOf(listOf(copy), own, picked) else picked.sound ?: picked.habitSound
        sound?.let { intent.putExtra(EXTRA_AUDIO, CopyChoice.base(it)) }
        if (intent.hasExtra(EXTRA_SUBS)) return
        // Not read yet: only what was picked is asked of the file; the rest is left to [autoSubtitles].
        val subs = if (!copy.fileSubs.isNullOrEmpty()) CopyChoice.subtitlesOf(copy, sound, picked) else picked.subtitles
        subs?.let { intent.putExtra(EXTRA_SUBS, it) }
    }

    /** The sound and subtitles of this playing become the title's ([CopyChoice.afterPlaying]): its page and Continue follow them. */
    private fun keepPlayed(p: Player) {
        // A copy moved to because others failed says nothing about what the viewer wants.
        if (isLive || isCatchup || triedCopies.isNotEmpty() || p.playbackState != Player.STATE_READY || p.currentTracks.isEmpty) return
        val item = pickItem() ?: return
        val live = liveTracks() ?: return
        val picked = CopyChoice.Picked(
            sound = prefs.chosenAudio(item), subtitles = prefs.chosenSubtitles(item),
            habitSound = prefs.habit("sound"), habitSubtitles = prefs.habit("subs"),
        )
        val own = versions?.let { ChoiceSource.own(this, it) } ?: runCatching { Ratings.refOf(item.type, item.ratingId ?: item.id)?.let { Ratings.db.originalLanguage(it) } }.getOrNull()?.let(Versions::languageName)
        val copy = CopyChoice.Copy(item.id, fileSounds = live.audio.takeIf { it.isNotEmpty() }, fileSubs = live.subtitles,
            onPicture = titleItem()?.let { CopyTracks.onPicture(this, it) })
        val next = CopyChoice.afterPlaying(copy, panelCopies().first.ifEmpty { listOf(copy) }, own, picked, liveSound(), liveSubtitles())
        if (next.sound != picked.sound) prefs.setChosenAudio(item, next.sound)
        if (next.subtitles != picked.subtitles) prefs.setChosenSubtitles(item, next.subtitles)
    }

    private fun applyTrackPreferences(p: ExoPlayer) {
        picksOfTitle()
        val builder = p.trackSelectionParameters.buildUpon()
        prefs.audioLanguage?.let { builder.setPreferredAudioLanguage(it) }
        // What the title page picked for this title comes first (owner, 21 Nov: French chosen, English heard).
        isoOf(intent.getStringExtra(EXTRA_AUDIO))?.let { builder.setPreferredAudioLanguage(it) }
        when (val picked = intent.getStringExtra(EXTRA_SUBS)) {
            null -> {}
            "Off" -> builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            // A track with no language named is taken when none carries the language picked: the
            // file's one unnamed track is often the very one wanted (CopyTracks.UNNAMED).
            CopyTracks.UNNAMED, CopyTracks.OTHER -> builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setSelectUndeterminedTextLanguage(true)
            // Words printed on the picture: no file subtitles on top of them (review 24 Nov).
            else -> if (picked.endsWith("(on the picture)")) builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                else isoOf(picked)?.let { builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setPreferredTextLanguage(it).setSelectUndeterminedTextLanguage(true) }
        }
        if (intent.hasExtra(EXTRA_SUBS)) { p.trackSelectionParameters = builder.build(); return }
        when (val sub = prefs.subtitleLanguage) {
            null -> {}
            SUBTITLES_OFF -> builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            else -> builder.setPreferredTextLanguage(sub)
        }
        p.trackSelectionParameters = builder.build()
    }

    /**
     * The player adds a closed-caption track to every TS video in case captions are inside. With no name
     * or language, it is almost always empty: listing it made streams with no subtitles look broken.
     */
    private fun isEmptyCaptions(format: androidx.media3.common.Format) =
        (format.sampleMimeType == MimeTypes.APPLICATION_CEA608 || format.sampleMimeType == MimeTypes.APPLICATION_CEA708) &&
            format.language == null && format.label == null

    // ---- Quick seek: arrows / mouse side buttons, with a small pill instead of the full controls ----

    private val hidePlayFlash = Runnable {
        playFlash.animate().alpha(0f).setDuration(GlintMotion.SIGN_OUT).withLayer().withEndAction {
            playFlash.visibility = View.GONE
            redrawWholeScreen()
        }.start()
    }

    /**
     * Showing or hiding a sign over the video redraws the whole screen. (Tried for signs missing on
     * a Skyworth TV; the real cause was the Lift highlight raising the video area, see FocusFx.)
     */
    private fun redrawWholeScreen() {
        window.decorView.invalidate()
        window.decorView.postOnAnimation { window.decorView.invalidate() }
    }

    /** A small sign over the video: a quick fade in on its own layer, with the whole screen redrawn. */
    private fun showOverVideo(v: View) {
        v.animate().cancel()
        if (v.visibility != View.VISIBLE) v.alpha = 0f
        v.visibility = View.VISIBLE
        v.animate().alpha(1f).setDuration(GlintMotion.SIGN_IN).withLayer().start()
        redrawWholeScreen()
    }

    /** Brief ▶ / ❚❚ in the middle of the screen; fades out either way so nothing stays on the picture. */
    private fun showPlayPauseFlash(playing: Boolean) {
        // Our play and pause symbols, not ▶ / ❚❚ (design rule b9, 29 Nov).
        playFlash.text = Glint.symbolText(this, if (playing) R.drawable.ic_g_play_fill else R.drawable.ic_g_pause, "", (playFlash.textSize * 1.1f).toInt(), playFlash.currentTextColor)
        showOverVideo(playFlash)
        playFlash.removeCallbacks(hidePlayFlash)
        playFlash.postDelayed(hidePlayFlash, 800)
    }

    private var seekTotal = 0L
    private val hideSeekRipple = Runnable {
        for (v in listOf(seekForward, seekBack)) {
            if (v.visibility == View.VISIBLE) v.animate().alpha(0f).setDuration(GlintMotion.SIGN_OUT).withLayer().withEndAction {
                v.visibility = View.GONE
                redrawWholeScreen()
            }.start()
        }
        seekTotal = 0
    }

    private var lastSeekKey = 0
    private var lastSeekKeyAt = 0L

    /**
     * One press is one seek. A remote sends repeats as soon as a press lasts a little long, and each one
     * counted as a whole seek: that was the "jumps more than the setting". Repeats now count only when the
     * key is really being held, at a steady pace; a press some remotes deliver twice counts once.
     */
    /**
     * The seek bubble's colours follow the look: Default a navy bubble edged with its colour, and Glass a dark bubble tinted from the chosen background (Midnight is the reference).
     * The ▶ / ❚❚ sign (the remote's play/pause button) uses the same colours.
     */
    private fun styleSeekBubbles() {
        // The seek pills and the play / pause sign are Glint's own now (approved picture player-04):
        // one look, no colours taken from the 2.x looks.
        if (true) return
        fun mix(a: Int, b: Int, t: Float) = android.graphics.Color.rgb(
            (android.graphics.Color.red(a) * (1 - t) + android.graphics.Color.red(b) * t).toInt(),
            (android.graphics.Color.green(a) * (1 - t) + android.graphics.Color.green(b) * t).toInt(),
            (android.graphics.Color.blue(a) * (1 - t) + android.graphics.Color.blue(b) * t).toInt(),
        )
        fun alpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)
        val black = android.graphics.Color.BLACK
        val white = android.graphics.Color.WHITE
        // Fill, border (0 = none), main text, time text.
        val colors: IntArray = when (prefs.themeIndex) {
            Appearance.THEME_GLASS -> {
                val scene = prefs.glassScene.coerceIn(0, Appearance.SCENE_SWATCHES.size - 1)
                val swatch = Appearance.SCENE_SWATCHES[scene]
                when (Appearance.SCENE_NAMES[scene]) {
                    "Midnight" -> intArrayOf(0xE6101418.toInt(), 0x59FFFFFF, white, 0xFFC9CED6.toInt())
                    // The light background gets a light bubble with dark text.
                    "Daylight" -> intArrayOf(0xEBF7F7F3.toInt(), alpha(swatch[2], 0xCC), 0xFF1B232B.toInt(), 0xFF4A5560.toInt())
                    else -> intArrayOf(alpha(mix(swatch[1], black, 0.35f), 0xE6), alpha(swatch[0], 0x8C), white, mix(swatch[0], white, 0.55f))
                }
            }
            // Default: its navy, edged with the chosen colour.
            else -> intArrayOf(0xE60F1B2E.toInt(), alpha(themeColor(R.attr.appAccent), 0x99), white, 0xFFB9C6D8.toInt())
        }
        for (bubble in listOf(seekForward, seekBack)) {
            (bubble.background.mutate() as? android.graphics.drawable.GradientDrawable)?.apply {
                setColor(colors[0])
                setStroke(if (colors[1] == 0) 0 else (resources.displayMetrics.density).toInt().coerceAtLeast(1), colors[1])
            }
            val group = bubble as android.view.ViewGroup
            for (i in 0 until group.childCount) (group.getChildAt(i) as? TextView)?.setTextColor(if (i == group.childCount - 1) colors[3] else colors[2])
        }
        (playFlash.background.mutate() as? android.graphics.drawable.GradientDrawable)?.apply {
            setColor(colors[0])
            setStroke(if (colors[1] == 0) 0 else (resources.displayMetrics.density).toInt().coerceAtLeast(1), colors[1])
        }
        playFlash.setTextColor(colors[2])
    }

    // ---- Diagnostics (Settings > About): what playback really did, for the report ----

    private var diagPlayStart = 0L
    /** The parts of a start, as times after [diagPlayStart] (0 = not reached): the file opened and read, the decoder ready. */
    private var diagOpenedAt = 0L
    private var diagDecoderAt = 0L
    private var diagBufferAt = 0L
    private var diagSeek: LongArray? = null
    private var diagSeekCount = 0
    private var diagDropped = 0
    private var diagTracks = ""
    private var diagPicture = -1

    private fun diagSecs(ms: Long) = "%.1f".format(java.util.Locale.US, ms / 1000.0)

    /**
     * What is playing, for a family problem report (part F): the file's kind and formats, its size and position,
     * never its address or (here) its name. Kept as a copy, since a freeze report is written while this thread is stuck.
     * The title is given only for films and episodes, and sent only with "Include titles"; a channel's name never.
     */
    private fun noteVideoForReport(error: String? = null) {
        val p = player ?: return
        runCatching {
            val v = p.videoFormat
            val a = p.audioFormat
            fun short(m: String?) = m?.substringAfter('/')?.removePrefix("x-")?.take(16)
            FamilyReports.video(FamilyReports.Video(
                kind = if (isLive) "live" else if (episodes.isNotEmpty()) "episode" else "movie",
                container = currentUrl.substringBefore('?').substringAfterLast('.', "").take(6).lowercase().takeIf { it.isNotEmpty() && it.all(Char::isLetterOrDigit) },
                codec = short(v?.sampleMimeType), audio = short(a?.sampleMimeType),
                w = v?.width?.takeIf { it > 0 }, h = v?.height?.takeIf { it > 0 }, fps = v?.frameRate?.takeIf { it > 0 }?.toDouble(),
                kbps = (v?.bitrate?.takeIf { it > 0 } ?: v?.averageBitrate?.takeIf { it > 0 })?.div(1000),
                posS = if (isLive) null else p.currentPosition / 1000, error = error?.take(60),
            ))
            FamilyReports.title("Player", if (isLive) null else vodTitle)
        }
    }

    private val diagPlayer = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            // It played: this copy's kind is known for next time (switching versions starts right).
            if (!isLive && !isCatchup) prefs.setStreamIsHls(resumeKey, vodMimeType == MimeTypes.APPLICATION_M3U8)
            // A film opened ahead on the title page is already ready when taken: its "ready" moment
            // never comes here, so its line ("2014 · 2 h 49 min") is drawn at the first picture too.
            if (!isLive && episodes.isEmpty() && !filmFactsShown) showFilmFacts()
            if (diagPlayStart == 0L) return
            val kind = if (isLive) "live" else if (episodes.isNotEmpty()) "episode" else "movie"
            // Where the wait went (plan: engine 1): reaching the provider and reading the file's
            // start, then the decoder, then the first picture.
            val total = SystemClock.elapsedRealtime() - diagPlayStart
            val opened = if (diagOpenedAt > 0) diagOpenedAt - diagPlayStart else -1L
            val decoder = if (diagDecoderAt > 0) diagDecoderAt - diagPlayStart else -1L
            val parts = "file opened ${if (opened >= 0) diagSecs(opened) else "?"} s, decoder ready ${if (decoder >= 0) diagSecs(decoder) else "?"} s, first picture ${diagSecs(total)} s" +
                (if (startPosition > 0) ", resumed at ${formatDuration(startPosition)}" else "")
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "start: $parts")
            Diag.log("start", "$kind · $parts")
            healthStartMs = total
            diagOpenedAt = 0
            diagDecoderAt = 0
            Diag.log(
                "play",
                "$kind · file type ${currentUrl.substringAfterLast('.', "?").take(5)} · started after " +
                    "${diagSecs(SystemClock.elapsedRealtime() - diagPlayStart)} s · decoder ${prefs.decoderMode}, buffer ${prefs.bufferSize}, " +
                    "frame-rate matching ${if (prefs.matchFrameRate) "on" else "off"}${Diag.title(if (isLive) currentChannel?.name else vodTitle)}",
            )
            diagPlayStart = 0
        }

        override fun onPlaybackStateChanged(state: Int) {
            val p = player ?: return
            val now = SystemClock.elapsedRealtime()
            noteVideoForReport()
            if (state == Player.STATE_BUFFERING && diagSeek == null && diagPlayStart == 0L) diagBufferAt = now
            if (state != Player.STATE_READY) return
            if (diagBufferAt > 0) {
                if (now - diagBufferAt >= 500) Diag.log("buffering", "${diagSecs(now - diagBufferAt)} s at ${formatDuration(p.currentPosition)}")
                if (now - diagBufferAt >= 500) { healthStops++; healthStoppedMs += now - diagBufferAt }
                diagBufferAt = 0
            }
            val seek = diagSeek ?: return
            diagSeek = null
            val landed = p.currentPosition
            val readyAt = now
            val count = diagSeekCount
            // Three seconds on, playback should be about three seconds further: more means it jumped.
            playerView.postDelayed({
                val q = player ?: return@postDelayed
                if (count != diagSeekCount) return@postDelayed
                val expected = landed + if (q.isPlaying) SystemClock.elapsedRealtime() - readyAt else 0
                val off = q.currentPosition - expected
                val jumped = when {
                    off > 2000 -> " · then jumped forward ${off / 1000} s ←"
                    off < -2000 && q.isPlaying -> " · then jumped back ${-off / 1000} s ←"
                    else -> ""
                }
                val distance = kotlin.math.abs(seek[1] - seek[0]) / 1000
                Diag.log(
                    "seek",
                    "${if (seek[1] >= seek[0]) "forward" else "back"} $distance s · asked ${formatDuration(seek[1])} · " +
                        "landed ${formatDuration(landed)} · loading ${diagSecs(readyAt - seek[2])} s$jumped",
                )
            }, 3000)
        }

        override fun onPlayerError(error: PlaybackException) {
            val cause = error.cause
            noteVideoForReport(error.errorCodeName)
            Diag.log("error", "${error.errorCodeName} · ${cause?.javaClass?.simpleName ?: ""} ${cause?.message ?: error.message ?: ""}")
        }

        private var cuesLogged = 0
        override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
            // Test builds: the first few groups of lines as the file gives them (two of the same line
            // were drawn over each other on the emulator, 21 Nov).
            if (BuildConfig.GLINT_TEST && cueGroup.cues.isNotEmpty() && cuesLogged < 6) {
                cuesLogged++
                // The shape of each line only (letters as x, line breaks as /), never its words.
                fun shape(t: CharSequence?) = t?.map { c -> if (c == '\n') '/' else if (c.isLetter()) 'x' else if (c.isWhitespace()) ' ' else c }?.joinToString("")
                android.util.Log.i("GlintPlayer", "lines on screen: ${cueGroup.cues.size} · " + cueGroup.cues.joinToString(" | ") { "[${shape(it.text)}] size ${it.textSize} bitmap ${it.bitmap != null}" })
            }
            if (lettersLearned || cueGroup.cues.isEmpty()) return
            val p = player ?: return
            // The track on screen, when its file names no language for it: its name is only a first
            // answer, its words are the one kept.
            val name = p.currentTracks.groups.firstNotNullOfOrNull { g ->
                if (g.type != C.TRACK_TYPE_TEXT) null
                else (0 until g.length).firstOrNull { g.isTrackSelected(it) && CopyTracks.languageName(g.getTrackFormat(it).language) == null }?.let { CopyTracks.subtitleName(g.getTrackFormat(it)) }
            } ?: return
            val words = cueGroup.cues.joinToString(" ") { it.text ?: "" }
            val byLetters = CopyTracks.languageByLetters(words) ?: return
            lettersLearned = true
            // Letters that name no language for sure (Latin: English or French?) only undo a name the
            // words contradict: a track named after a language told by its letters, written otherwise.
            val answer = when {
                byLetters.isNotEmpty() -> byLetters
                name == CopyTracks.UNNAMED || name in CopyTracks.BY_LETTERS -> CopyTracks.OTHER
                else -> return
            }
            val (type, id) = currentCopy() ?: return
            CopyTracks.confirmSubtitle(this@PlayerActivity, StreamItem(type, id, watchEntry?.title ?: "", null, null, watchEntry?.ext, null, null), name, answer)
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "subtitle named $name by its file is $answer by its words")
        }

        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            if (diagPlayStart != 0L && diagOpenedAt == 0L && tracks.groups.isNotEmpty()) diagOpenedAt = SystemClock.elapsedRealtime()
            keepTracks(tracks)
            autoSubtitles(tracks)
            // Test builds: each subtitle track the player finds in the file (21 Nov: the newer player
            // reads kinds the old one could not).
            if (BuildConfig.GLINT_TEST) for (g in tracks.groups) if (g.type == C.TRACK_TYPE_TEXT) for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                android.util.Log.i("GlintPlayer", "subtitle ${f.language} name=${f.label} ${f.sampleMimeType ?: f.codecs} supported=${g.isTrackSupported(i)} selected=${g.isTrackSelected(i)}")
            }
            // Test builds: each picture track's format, colours (HDR or not) and depth (24 Nov: green frames on the TV).
            if (BuildConfig.GLINT_TEST) for (g in tracks.groups) if (g.type == C.TRACK_TYPE_VIDEO) for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                val ci = f.colorInfo
                android.util.Log.i("GlintPlayer", "video ${f.sampleMimeType} codecs=${f.codecs} ${f.width}x${f.height} ${f.frameRate} fps" +
                    " colour space=${ci?.colorSpace} range=${ci?.colorRange} transfer=${ci?.colorTransfer} (6 = HDR10, 7 = HLG)" +
                    " bits luma=${ci?.lumaBitdepth} chroma=${ci?.chromaBitdepth} supported=${g.isTrackSupported(i)} selected=${g.isTrackSelected(i)}")
            }
            // Test builds: each sound track, its format, whether this device can play it, and the one chosen.
            if (BuildConfig.GLINT_TEST) for (g in tracks.groups) if (g.type == C.TRACK_TYPE_AUDIO) for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                android.util.Log.i("GlintPlayer", "audio ${f.language} ${f.sampleMimeType} ${f.channelCount}ch supported=${g.isTrackSupported(i)} selected=${g.isTrackSelected(i)}")
            }
            noteVideoForReport()
            val summary = trackSummary()
            if (summary != diagTracks) {
                diagTracks = summary
                Diag.log("tracks", summary)
            }
        }
    }

    /** pe8 looks once per video, when its tracks are first known. */
    private var autoSubsDone = false

    /**
     * pe8: subtitles turn on by themselves when the sound heard is not in the viewer's language
     * (Arabic) and the file has a subtitle in it, or one with no language named. Also when the video
     * came without the title page's choice (Continue watching, the next episode, a copy never read).
     * Never against a choice: the title page's, the viewer's Off in Settings, or a pick in the panel.
     */
    private fun autoSubtitles(tracks: androidx.media3.common.Tracks) {
        if (autoSubsDone || isLive || tracks.groups.isEmpty() || !prefs.autoSubtitles) return
        val audio = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected } ?: return
        autoSubsDone = true
        if (intent.hasExtra(EXTRA_SUBS) || prefs.subtitleLanguage == SUBTITLES_OFF) return
        if (tracks.groups.any { it.type == C.TRACK_TYPE_TEXT && it.isSelected }) return
        val heard = (0 until audio.length).firstOrNull { audio.isTrackSelected(it) }?.let { CopyTracks.languageName(audio.getTrackFormat(it).language) }
        if (heard == null || heard == VIEWER_LANGUAGE) return
        // Subtitles already printed on this copy's picture: a track on top would show them twice.
        val (copies, _) = panelCopies()
        val id = currentCopy()?.second
        if (copies.firstOrNull { it.id == id }?.onPicture == VIEWER_LANGUAGE) return
        val texts = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }.flatMap { g -> (0 until g.length).map { g.getTrackFormat(it) } }
            .filterNot { isEmptyCaptions(it) }
        val named = texts.any { CopyTracks.languageName(it.language) == VIEWER_LANGUAGE }
        val unnamed = texts.any { it.language == null || it.language == "und" }
        if (!named && !unnamed) return
        val p = player ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setPreferredTextLanguage(isoOf(VIEWER_LANGUAGE))
            .setSelectUndeterminedTextLanguage(!named)
            .build()
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "subtitles on by themselves: sound $heard, ${if (named) VIEWER_LANGUAGE else "the unnamed track"}")
    }

    // Test builds: what the line delivers against what the copy needs, every 5 s (owner, 23 Nov:
    // "the video loads too much, I don't think it is the internet"). Also the start of pe5.
    private var lineBytes = 0L
    private var lineMeterFrom = 0L
    /** pe5: 5-second windows in a row where the provider sent less than the copy needs; the early note, once per video. */
    private var slowWindows = 0
    private var slowHintShown = false
    private var lineFrom = 0L
    private var lineBufferedFrom = -1L
    private var lineDroppedFrom = 0

    private fun noteLine(p: Player) {
        val now = SystemClock.elapsedRealtime()
        val meter = PlaybackTuning.LineMeter.bytes.get()
        if (lineFrom == 0L) { lineFrom = now; lineBufferedFrom = p.bufferedPosition; lineDroppedFrom = diagDropped; lineMeterFrom = meter; return }
        if (now - lineFrom < 5_000) return
        lineBytes = meter - lineMeterFrom
        lineMeterFrom = meter
        val secs = (now - lineFrom) / 1000.0
        val gives = lineBytes * 8 / secs / 1_000_000
        val mediaSecs = (p.bufferedPosition - lineBufferedFrom) / 1000.0
        val needs = if (mediaSecs > 0.5) lineBytes * 8 / mediaSecs / 1_000_000 else -1.0
        val ahead = (p.bufferedPosition - p.currentPosition) / 1000
        // pe5 (approved picture, 23 Nov): the provider sends less than the copy needs, for about 20 s,
        // with little loaded ahead: say so once, quietly, before the picture stops.
        if (!isLive && needs > 0 && gives < needs && ahead < 15 && p.playWhenReady) slowWindows++ else slowWindows = 0
        if (slowWindows >= 4 && !slowHintShown && !noteCard.isShown && !playCard.isOpen && endScreen == null) {
            slowHintShown = true
            notePill.showCorner("Slow from the provider \u00b7 loading ahead", R.drawable.ic_g_wifi)
            Diag.log("slow", "the provider sends %.1f Mbit/s, this copy needs %.1f".format(java.util.Locale.US, gives, needs))
        }
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "line: gives ${"%.1f".format(java.util.Locale.US, gives)} Mbit/s, copy needs " +
            (if (needs > 0) "%.1f".format(java.util.Locale.US, needs) else "?") + " Mbit/s, ${ahead} s loaded ahead, state ${p.playbackState}, dropped frames ${diagDropped - lineDroppedFrom}")
        lineFrom = now; lineBufferedFrom = p.bufferedPosition; lineDroppedFrom = diagDropped; lineBytes = 0
    }

    private val diagVideo = object : androidx.media3.exoplayer.analytics.AnalyticsListener {
        override fun onBandwidthEstimate(
            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
            totalLoadTimeMs: Int,
            totalBytesLoaded: Long,
            bitrateEstimate: Long,
        ) {
            // pe5 reads PlaybackTuning.LineMeter every 2 s instead (a film is one long download).
        }

        override fun onVideoInputFormatChanged(
            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
            format: androidx.media3.common.Format,
            decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?,
        ) {
            val fps = if (format.frameRate > 0) " · ${"%.3f".format(java.util.Locale.US, format.frameRate)} fps" else ""
            Diag.log("video", "${format.width}x${format.height} · ${format.sampleMimeType?.substringAfter('/') ?: "?"}$fps")
            // What this copy really is (its name may say "HD" for 1080p, or nothing): kept for its title's page and cards.
            // Counted by its width too, like everywhere else (owner, 4 Dec: a 1280 x 640 film the player calls 720p read "576p" on its page).
            currentCopy()?.let { (t, id) -> Versions.noteHeight(this@PlayerActivity, t, id, Versions.pictureHeight(format.width, format.height)) }
        }

        override fun onVideoDecoderInitialized(
            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            if (diagPlayStart != 0L && diagDecoderAt == 0L) diagDecoderAt = SystemClock.elapsedRealtime()
            val software = decoderName.startsWith("c2.android") || decoderName.startsWith("OMX.google")
            Diag.log("decoder", "$decoderName (${if (software) "the app's own decoder" else "the TV's video chip"})")
        }

        // Test builds: the sound running dry (a short freeze that is not loading), 24 Nov root-cause hunt.
        override fun onAudioUnderrun(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "audio underrun: sound buffer ${bufferSizeMs} ms, last fed ${elapsedSinceLastFeedMs} ms ago, at ${player?.currentPosition?.div(1000)} s")
        }

        override fun onDroppedVideoFrames(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
            diagDropped += droppedFrames
        }
    }

    private fun acceptSeekKey(event: KeyEvent): Boolean {
        diagSeekKey = event.keyCode
        val now = event.eventTime
        val sameKey = event.keyCode == lastSeekKey
        val accept = if (event.repeatCount == 0) {
            !sameKey || now - lastSeekKeyAt >= SEEK_DOUBLE_MS
        } else {
            now - event.downTime >= SEEK_HOLD_MS && now - lastSeekKeyAt >= SEEK_REPEAT_MS
        }
        // For the report: how this press came (a new press and how long after the last one, or a held
        // key), and the copies set aside, so the next report shows what the remote really sends.
        diagSeekHow = when {
            event.repeatCount > 0 -> "held ${(now - event.downTime) / 100 / 10.0} s"
            sameKey && lastSeekKeyAt > 0 -> "new press, ${now - lastSeekKeyAt} ms after the last"
            else -> "new press"
        }
        if (!accept && event.repeatCount == 0) {
            diagSeekIgnored++
            if (Diag.enabled) Diag.log("seek", "${KeyEvent.keyCodeToString(event.keyCode).removePrefix("KEYCODE_")} again after ${now - lastSeekKeyAt} ms: taken as the same press")
        }
        if (accept) {
            lastSeekKey = event.keyCode
            lastSeekKeyAt = now
            seekHeld = if (event.repeatCount == 0) 0 else seekHeld + 1
        }
        return accept
    }

    /** How the last seek key came, for the report line. */
    private var diagSeekHow = ""
    private var diagSeekIgnored = 0

    /** 0 for a press; 1, 2, 3… for each repeat of a held key (the step doubles with them). */
    private var seekHeld = 0

    private fun quickSeek(deltaMs: Long) {
        val p = player ?: return
        val duration = p.duration
        val max = if (duration != C.TIME_UNSET && duration > 0) duration - 1_000 else Long.MAX_VALUE
        val before = seekPosition()
        val forward = deltaMs > 0
        val shown = if (forward) seekForward else seekBack
        val other = if (forward) seekBack else seekForward
        // Each press is 10 s and the pill adds them up; holding the key doubles the step at each repeat
        // (owner, 23 Nov). Changing direction starts the total again.
        val running = shown.visibility == View.VISIBLE && (seekTotal > 0) == forward && seekTotal != 0L
        val step = SeekSteps.step(seekHeld) * 1000L
        val target = (before + if (forward) step else -step).coerceIn(0, max)
        requestSeek(target)
        // What really moved: near the start or end of a video that is less than one step. The pill says the total.
        val moved = target - before
        seekTotal = if (running) seekTotal + moved else moved
        val total = kotlin.math.abs(seekTotal) / 1000
        val words = if (total < 60) "$total s" else "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
        (if (forward) seekForwardText else seekBackText).text = (if (forward) "+" else "\u2212") + words
        // The slim timeline alone, so the place the video is going to can be seen (picture player-04).
        if (!isLive && ::controls.isInitialized) controls.showSeekLine()
        other.animate().cancel()
        other.visibility = View.GONE
        // A very short fade on its own layer, with the whole screen redrawn (see redrawWholeScreen).
        showOverVideo(shown)
        seekForward.removeCallbacks(hideSeekRipple)
        seekForward.postDelayed(hideSeekRipple, 1_500)
        diagSeek(deltaMs, before, target, toolbar = false, bubble = shown.isShown)
    }

    /**
     * Mouse: moving it shows the controls (and keeps them up); side buttons back = −5 s,
     * forward = +10 s (handled before Android turns "back" into Back).
     */
    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        // Menu open: the mouse back button closes it; moving the mouse doesn't touch the toolbar.
        if (::menuPanel.isInitialized && menuPanel.visibility == View.VISIBLE) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && ev.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
                ev.actionButton == MotionEvent.BUTTON_BACK
            ) {
                closeMenu()
                return true
            }
            if (ev.actionMasked == MotionEvent.ACTION_BUTTON_PRESS || ev.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE) return true
            return super.dispatchGenericMotionEvent(ev)
        }
        if (!isLive && ::controls.isInitialized && ev.actionMasked == MotionEvent.ACTION_HOVER_MOVE) {
            // Only a real move counts: a click also sends a hover at the same spot, which
            // would bring back the controls the click just hid.
            val moved = Math.abs(ev.x - hoverX) + Math.abs(ev.y - hoverY) > 12f
            hoverX = ev.x
            hoverY = ev.y
            if (moved && SystemClock.uptimeMillis() - lastMouseClick > 600) {
                if (controlsShown()) controls.poke() else controls.show()
            }
        }
        if (!isLive && ::playerView.isInitialized && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            (ev.actionMasked == MotionEvent.ACTION_BUTTON_PRESS || ev.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE)
        ) {
            val delta = when (ev.actionButton) {
                MotionEvent.BUTTON_BACK -> -backMs()
                MotionEvent.BUTTON_FORWARD -> forwardMs()
                else -> 0L
            }
            if (delta != 0L) {
                if (ev.actionMasked == MotionEvent.ACTION_BUTTON_PRESS) quickSeek(delta)
                return true
            }
        }
        return super.dispatchGenericMotionEvent(ev)
    }


    // ---- Next episode prompt ----

    private fun resetEpisodePrompts() {
        nextDismissed = false
        endDismissed = false
        countedWatched = false
        dropPreparedEnd()
    }

    private var promptNoteAt = 0L

    private fun updateEpisodePrompts() {
        val p = player
        // Test builds: in the last 35 s, say once every 5 s what stops the Next episode card (owner 23 Nov: never seen).
        if (BuildConfig.GLINT_TEST && p != null && p.duration > 0 && p.duration - p.currentPosition in 0..75_000 &&
            SystemClock.elapsedRealtime() - promptNoteAt > 5_000) {
            promptNoteAt = SystemClock.elapsedRealtime()
            android.util.Log.i("GlintPlayer", "next card: left ${(p.duration - p.currentPosition) / 1000} s, type ${watchEntry?.type}, " +
                "error ${errorView.visibility == View.VISIBLE}, auto ${prefs.autoNext}, " +
                "episodes ${episodes.size} at $episodeIndex, notAired $nextNotAired, dismissed $nextDismissed, sleep $sleepAtEnd, " +
                "state ${p.playbackState}, shelf $shelfOpen, panel ${soundPanel.isOpen}, card ${playCard.what}, seconds ${prefs.nextCountdownSeconds}")
        }
        if (p != null) { updateEarlyEnd(p); uncountIfBack(p) }
        if (p == null || watchEntry?.type != ContentType.SERIES || errorView.visibility == View.VISIBLE || isInPictureInPictureModeCompat()) {
            return
        }
        val pos = p.currentPosition
        val duration = p.duration
        val remaining = if (duration != C.TIME_UNSET && duration > 0) duration - pos else Long.MAX_VALUE
        // Once up, the card stays through a short load near the end: the stream often stops to load
        // there, and the card used to vanish and come back with its ring from zero (owner, 23 Nov:
        // "the next episode card is never shown"). It first opens only while the video plays.
        val cardUp = playCard.what == "Next episode"
        // Not while paused (review 24 Nov: the ring ran on and the next episode started by itself).
        val playing = p.playWhenReady && (p.playbackState == Player.STATE_READY || cardUp && p.playbackState == Player.STATE_BUFFERING)
        if (prefs.autoNext && hasNextEpisode && !nextDismissed && !sleepAtEnd && remaining <= prefs.nextCountdownSeconds * 1000L && playing) {
            // Not over the Episodes shelf or the panel: one thing at a time.
            if (!shelfOpen && !soundPanel.isOpen && !settingsOpen) showNextCard(episodes[episodeIndex + 1])
        } else {
            if (playCard.what == "Next episode") playCard.hide()
        }
    }

    /**
     * A film, or the last episode there is: the end screen comes at the same moment as the Next
     * episode card would (the card's seconds, 30 by default), the video going on small in the corner.
     */
    private fun updateEarlyEnd(p: Player) {
        endLeft?.let { v ->
            val left = (p.duration - p.currentPosition).coerceAtLeast(0) / 1000
            v.text = "${left / 60}:${(left % 60).toString().padStart(2, '0')} left"
        }
        if (endScreen != null || endDismissed || isLive || isCatchup || sleepAtEnd) return
        if (episodes.isNotEmpty() && hasNextEpisode) return
        if (errorView.visibility == View.VISIBLE || isInPictureInPictureModeCompat() || shelfOpen || soundPanel.isOpen || settingsOpen) return
        val duration = p.duration
        if (duration == C.TIME_UNSET || duration <= 60_000) return
        val remaining = duration - p.currentPosition
        val at = prefs.nextCountdownSeconds * 1000L
        // Built 5 s ahead, hidden; dropped again if the viewer goes back well before it.
        if (endPrepared == null && remaining in (at + 1)..(at + 5_000)) showEndScreen(early = true, prepare = true)
        if (endPrepared != null && remaining > at + 15_000) dropPreparedEnd()
        if (remaining in 1..at && p.playbackState == Player.STATE_READY && p.playWhenReady) showEndScreen(early = true)
    }

    // ---- Live: channel list ----

    private fun setupChannelPanel() {
        // Lines as on the Live TV page (owner, 27 Nov): logo with number, name, what is on now.
        channelAdapter = PlayerChannels(this, lifecycleScope, api) { index ->
            closeChannels()
            if (index != channelIndex) playChannel(index)
        }
        channelsList.layoutManager = RowLayoutManager(this, LinearLayoutManager.VERTICAL, center = true)
        channelsList.adapter = channelAdapter
    }

    private fun openChannels() {
        val list = Session.zapList
        if (list.isEmpty()) return
        overlay.removeCallbacks(hideOverlay)
        overlay.visibility = View.GONE
        channelsTitle.text = android.text.SpannableStringBuilder(Session.zapTitle ?: "Channels").apply {
            append("  ")
            val at = length
            append(TextRules.counted(list.size, "channel"))
            setSpan(android.text.style.ForegroundColorSpan(themeColor(R.attr.appTextSecondary)), at, length, 0)
            setSpan(android.text.style.AbsoluteSizeSpan(resources.getDimensionPixelSize(R.dimen.g_text_label)), at, length, 0)
        }
        channelAdapter.submit(list, channelIndex)
        channelsPanel.visibility = View.VISIBLE
        (channelsList.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(channelIndex, 200)
        channelsList.post { channelsList.findViewHolderForAdapterPosition(channelIndex)?.itemView?.requestFocus() }
    }

    private fun closeChannels() {
        channelsPanel.visibility = View.GONE
        playerView.requestFocus()
    }

    // ---- Settings menu (movies/episodes) and options menu (live) ----

    /**
     * Glass menu (Settings > Player > Player menu): a small pop-up above the buttons or a side
     * panel. "Name:  value" items show the value on the right; [selected] marks a choice with ✓.
     */
    private fun showMenu(title: String, items: List<Pair<String, () -> Unit>>, selected: Int = -1) {
        cardsOpen = false
        findViewById<View>(R.id.player_menu_grip).visibility = View.GONE
        findViewById<View>(R.id.player_menu_eyebrow).visibility = View.GONE
        placeMenuPanel()
        findViewById<TextView>(R.id.player_menu_title).apply {
            text = title
            textSize = if (prefs.playerMenuStyle == 0) 16f else 19f
        }
        val pad = ((if (prefs.playerMenuStyle == 0) 10 else 14) * resources.displayMetrics.density).toInt()
        menuPanel.setPadding(pad, pad, pad, pad)
        menuItems.removeAllViews()
        items.forEachIndexed { i, (text, action) ->
            val row = layoutInflater.inflate(R.layout.item_settings_option, menuItems, false)
            val name = text.substringBefore(":  ")
            val value = if (text.contains(":  ")) text.substringAfter(":  ") else ""
            row.findViewById<TextView>(R.id.title).text = name
            row.findViewById<TextView>(R.id.subtitle).let { sub ->
                sub.text = value
                // b9: the chosen line shows the check symbol, not the text "✓".
                if (value.isEmpty() && i == selected) sub.setCompoundDrawablesRelative(null, null,
                    androidx.core.content.ContextCompat.getDrawable(this, R.drawable.ic_g_check)?.mutate()?.apply { setTint(sub.currentTextColor); val px = (18 * resources.displayMetrics.density).toInt(); setBounds(0, 0, px, px) }, null)
            }
            if (prefs.playerMenuStyle == 0) {
                // Compact rows in the pop-up.
                val d = resources.displayMetrics.density
                row.layoutParams = (row.layoutParams as android.view.ViewGroup.MarginLayoutParams).apply {
                    height = (38 * d).toInt()
                    bottomMargin = (3 * d).toInt()
                }
                row.setPadding((12 * d).toInt(), 0, (12 * d).toInt(), 0)
                row.findViewById<TextView>(R.id.title).textSize = 14f
                row.findViewById<TextView>(R.id.subtitle).textSize = 13f
            }
            row.setOnClickListener {
                closeMenu()
                action()
            }
            menuItems.addView(row)
        }
        menuPanel.visibility = View.VISIBLE
        // Opened from the controls: keep the toolbar up underneath while the menu is open.
        if (!isLive && controlsShown()) controls.hold(true)
        val focus = if (selected in items.indices) selected else 0
        menuItems.post { menuItems.getChildAt(focus)?.requestFocus() }
    }

    /** One of [labels] to pick, the current one ticked. */
    private fun showChoices(title: String, labels: List<String>, selected: Int, pick: (Int) -> Unit) =
        showMenu(title, labels.mapIndexed { i, label -> label to { pick(i) } }, selected)

    private fun closeMenu(refocus: Boolean = true) {
        if (menuPanel.visibility != View.VISIBLE) return
        menuPanel.visibility = View.GONE
        if (!isLive && controlsShown()) {
            controls.hold(false)
            if (refocus) findViewById<View>(R.id.vc_settings).requestFocus()
        } else if (refocus) {
            playerView.requestFocus()
        }
    }

    /**
     * Pop-up: on the right, just above the toolbar when the controls are up, otherwise in the
     * bottom-right corner. Side panel: full height on the right.
     */
    private fun placeMenuPanel() {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        if (cardsOpen) {
            menuPanel.layoutParams = (menuPanel.layoutParams as android.widget.FrameLayout.LayoutParams).apply {
                width = dp(860)
                height = android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
                // Under the title, above the toolbar when it is up.
                gravity = android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL
                setMargins(dp(20), dp(if (isLive) 40 else 64), dp(20), dp(20))
            }
            return
        }
        val side = prefs.playerMenuStyle == 1
        val width = if (side) dp(460) else dp(360)
        var right = dp(40)
        var bottom = dp(40)
        val gear = findViewById<View>(R.id.vc_settings)
        val root = window.decorView
        if (!side && !isLive && controlsShown() && gear.isShown && root.width > 0) {
            val loc = IntArray(2)
            gear.getLocationInWindow(loc)
            // Right-hand side, just above the toolbar.
            bottom = root.height - loc[1] + dp(14)
        }
        menuPanel.layoutParams = (menuPanel.layoutParams as android.widget.FrameLayout.LayoutParams).apply {
            this.width = width
            height = if (side) android.widget.FrameLayout.LayoutParams.MATCH_PARENT else android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
            gravity = if (side) android.view.Gravity.END else android.view.Gravity.BOTTOM or android.view.Gravity.END
            if (side) setMargins(dp(20), dp(20), dp(20), dp(20)) else setMargins(dp(20), dp(24), right, bottom)
        }
    }

    /** Settings > Player > Player menu = Cards: a centred sheet; every tile applies straight away. */
    private var cardsOpen = false
    private var sleepChoice = 0

    private fun showCards(focusTag: String? = null) {
        cardsOpen = true
        placeMenuPanel()
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        findViewById<View>(R.id.player_menu_grip).visibility = View.VISIBLE
        val eyebrow = findViewById<TextView>(R.id.player_menu_eyebrow)
        eyebrow.visibility = View.VISIBLE
        eyebrow.text = if (isLive) currentChannel?.name ?: "" else findViewById<TextView>(R.id.vc_title).text
        findViewById<TextView>(R.id.player_menu_title).apply {
            text = "Settings"
            textSize = 22f
        }
        val pad = dp(18)
        menuPanel.setPadding(pad, dp(10), pad, pad)
        menuItems.removeAllViews()
        val iconTint = androidx.core.content.ContextCompat.getColorStateList(this, R.color.on_focus_icon)
        val textTint = androidx.core.content.ContextCompat.getColorStateList(this, R.color.on_focus_text)
        fun refresh(tag: String) = showCards(tag)
        fun tile(label: String, icon: Int?, tag: String, selected: Boolean, weight: Float = 1f, action: () -> Unit) = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            setBackgroundResource(R.drawable.bg_glass_choice)
            isFocusable = true
            isClickable = true
            isActivated = selected
            this.tag = tag
            setPadding(dp(6), dp(4), dp(6), dp(4))
            minimumHeight = dp(52) // Grows with its text; the others in the row match it.
            layoutParams = android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.MATCH_PARENT, weight).apply { rightMargin = dp(6) }
            if (icon != null) addView(android.widget.ImageView(context).apply {
                setImageResource(icon)
                imageTintList = iconTint
                isDuplicateParentStateEnabled = true
                layoutParams = android.widget.LinearLayout.LayoutParams(dp(18), dp(18))
            })
            addView(TextView(context).apply {
                text = label
                textSize = 13f
                gravity = android.view.Gravity.CENTER
                maxLines = 2
                isDuplicateParentStateEnabled = true
                setTextColor(textTint)
                setPadding(0, dp(3), 0, 0)
            })
            setOnClickListener { action() }
        }
        fun card(title: String, subtitle: String, icon: Int, tiles: List<View>, onHeader: (() -> Unit)? = null) = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            FocusBox.open(this)
            setBackgroundResource(R.drawable.bg_inner_card)
            setPadding(dp(10), dp(8), dp(4), dp(10))
            layoutParams = android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
            val header = android.widget.LinearLayout(context).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(4), dp(2), dp(4), dp(2))
                layoutParams = android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6); rightMargin = dp(6) }
                addView(android.widget.ImageView(context).apply {
                    setImageResource(icon)
                    imageTintList = iconTint
                    isDuplicateParentStateEnabled = true
                    layoutParams = android.widget.LinearLayout.LayoutParams(dp(20), dp(20)).apply { rightMargin = dp(8) }
                })
                addView(android.widget.LinearLayout(context).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    isDuplicateParentStateEnabled = true
                    addView(TextView(context).apply {
                        text = title
                        textSize = 14f
                        isDuplicateParentStateEnabled = true
                        setTextColor(textTint)
                    })
                    addView(TextView(context).apply {
                        text = subtitle
                        textSize = 13f
                        isDuplicateParentStateEnabled = true
                        setTextColor(androidx.core.content.ContextCompat.getColorStateList(context, R.color.on_focus_secondary))
                    })
                })
                if (onHeader != null) {
                    setBackgroundResource(R.drawable.bg_glass_item)
                    isFocusable = true
                    isClickable = true
                    tag = "header_$title"
                    setOnClickListener { onHeader() }
                }
            }
            addView(header)
            addView(android.widget.LinearLayout(context).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                isBaselineAligned = false; tiles.forEach { addView(it) }
            })
        }
        fun row(vararg cards: View) = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            cards.forEach { addView(it) }
        }
        val pictureIndex = prefs.pictureSize.coerceIn(0, PICTURE_SIZES.size - 1)
        val pictureCard = card("Picture size", pictureLabel(), R.drawable.ic_glass_picture, PICTURE_SIZES.mapIndexed { i, size ->
            tile(size.first, R.drawable.ic_glass_picture, "picture$i", i == pictureIndex) {
                prefs.pictureSize = i
                applyPictureSize()
                refresh("picture$i")
            }
        })
        val sleepOptions = ArrayList<Triple<String, Boolean, () -> Unit>>()
        sleepOptions += Triple("Off", !sleepAtEnd && sleepAt == 0L) { setSleepTimer(0); sleepChoice = 0 }
        for (m in listOf(30, 60)) sleepOptions += Triple("$m minutes", !sleepAtEnd && sleepAt > 0 && sleepChoice == m) { setSleepTimer(m); sleepChoice = m }
        if (!isLive) sleepOptions += Triple(if (episodes.isNotEmpty()) "End of this episode" else "End of this video", sleepAtEnd) {
            setSleepTimer(0)
            sleepAtEnd = true
            sleepChoice = 0
            showToast(this, "Playback will stop at the end", Toast.LENGTH_SHORT)
        }
        val sleepCard = card("Sleep timer", sleepLabel(), R.drawable.ic_glass_moon, sleepOptions.mapIndexed { i, (label, selected, action) ->
            tile(label, R.drawable.ic_glass_moon, "sleep$i", selected) {
                action()
                refresh("sleep$i")
            }
        })
        // Live only now: films and episodes use the Glint settings list (their cards went, r13).
        val actions = ArrayList<View>()
        actions += tile("TV guide", R.drawable.ic_glass_guide, "guide", false) { closeMenu(); openGuide() }
        lastChannel?.let { last ->
            actions += tile("Last channel", R.drawable.ic_glass_refresh, "last", false) { closeMenu(); switchToLastChannel() }
        }
        actions += tile("Jump to live", R.drawable.ic_glass_tv, "jump", false) { closeMenu(); playChannel(channelIndex) }
        actions += tile("Stream info", R.drawable.ic_glass_list, "info", false) { closeMenu(); showStreamInfo() }
        menuItems.addView(row(card(currentChannel?.name ?: "Options", currentListTitle ?: "", R.drawable.ic_glass_tv, actions)))
        menuItems.addView(row(pictureCard, sleepCard))
        menuPanel.visibility = View.VISIBLE
        if (!isLive && controlsShown()) controls.hold(true)
        menuItems.post {
            val focus = focusTag?.let { menuItems.findViewWithTag<View>(it) } ?: firstFocusableIn(menuItems)
            focus?.requestFocus()
        }
    }

    /** "Audio: ar  ·  Subtitles: Off": what is playing now. */
    private fun trackSummary(): String {
        fun selected(type: Int): String? {
            for (group in player?.currentTracks?.groups.orEmpty()) {
                if (group.type != type) continue
                for (i in 0 until group.length) if (group.isTrackSelected(i)) {
                    val format = group.getTrackFormat(i)
                    return format.label ?: format.language ?: "On"
                }
            }
            return null
        }
        fun present(type: Int) = player?.currentTracks?.groups.orEmpty().any { g ->
            g.type == type && (0 until g.length).any { !isEmptyCaptions(g.getTrackFormat(it)) }
        }
        val audio = selected(androidx.media3.common.C.TRACK_TYPE_AUDIO) ?: if (present(androidx.media3.common.C.TRACK_TYPE_AUDIO)) "Default" else "Not available"
        val text = selected(androidx.media3.common.C.TRACK_TYPE_TEXT) ?: if (present(androidx.media3.common.C.TRACK_TYPE_TEXT)) "Off" else "Not available"
        // How many picture qualities the stream itself offers (one for a plain file; several for an
        // adaptive stream): for deciding whether a quality choice in the player is possible (2026-11-12).
        val heights = player?.currentTracks?.groups.orEmpty().filter { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO }
            .flatMap { g -> (0 until g.length).map { g.getTrackFormat(it).height } }.filter { it > 0 }.distinct().sortedDescending()
        val video = when {
            heights.isEmpty() -> ""
            heights.size == 1 -> "  ·  Picture: one quality (${heights[0]}p)"
            else -> "  ·  Picture: ${heights.size} qualities (${heights.joinToString(", ") { "${it}p" }})"
        }
        return "Sound: $audio  ·  Subtitles: $text$video"
    }

    private fun firstFocusableIn(v: View): View? {
        if (v.isFocusable) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) firstFocusableIn(v.getChildAt(i))?.let { return it }
        return null
    }

    // ---- The player's settings as one list (approved picture player-09; owner, 23 Nov) ----
    //
    // Start over, Speed, Picture, Subtitle style, Sleep timer, then "Problem with this video". A
    // line's value sits quietly on its right and changes in place when the line is pressed; the list
    // stays open. It stands above the timeline over the settings button, and fades in and out.

    private var settingsHolder: View? = null
    private var settingsColumn: android.widget.LinearLayout? = null
    /** 0: the list itself; 1: the subtitle style lines; 2: night comfort. */
    private var settingsPage = 0
    private val settingsOpen get() = settingsHolder != null

    private class Line(val symbol: Int, val name: String, val value: String?, val act: (Int) -> Unit)

    /** Words early or late, for the copy playing: its own value, or in step. A key that is an address is never kept. */
    private var wordsMs = 0

    private fun loadWordsStep() {
        wordsMs = if (isLive || isCatchup || resumeKey.isEmpty() || resumeKey == vodUrl) 0 else prefs.wordsOffsetMs(resumeKey)
        WordsStep.offsetUs = wordsMs * 1000L
    }

    private fun moveWords(direction: Int) {
        wordsMs = WordsStep.next(wordsMs, if (direction == 0) 1 else direction)
        WordsStep.offsetUs = wordsMs * 1000L
        if (!isCatchup && resumeKey.isNotEmpty() && resumeKey != vodUrl) prefs.setWordsOffsetMs(resumeKey, wordsMs)
        // The real words in place of the sample: they are what is being matched.
        playerView.subtitleView?.setCues(player?.currentCues?.cues ?: emptyList())
    }

    // ---- Night comfort ----

    private var nightSheet: NightComfort.Sheet? = null
    private val nightTick = object : Runnable { override fun run() { showNight(); playerView.postDelayed(this, 30_000) } }

    /** The sheet over the video (under every control and panel) and the moon beside the clock. */
    private fun showNight() {
        val sheet = nightSheet ?: NightComfort.Sheet(this).also { s ->
            val root = playerView.parent as android.view.ViewGroup
            root.addView(s, root.indexOfChild(playerView) + 1, android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT))
            nightSheet = s
        }
        val on = sheet.set(NightComfort.active(prefs), prefs.nightStrength)
        findViewById<TextView?>(R.id.vc_clock)?.let { Glint.moon(it, on) }
        liveOverlay?.moon(on)
    }

    /** The Picture check (approved 3 Dec): the video stops and goes on from its place after it. */
    private fun checkLine() = Line(R.drawable.ic_g_sparkle, "Picture check", null) { _ ->
        closeSettingsList()
        // Not "the viewer left": no corner video over the test pictures (review 10 Dec).
        startActivity(Intent(this, PictureCheckActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION))
    }

    private fun nightLine() = Line(R.drawable.ic_g_moon, "Night comfort", NightComfort.NAMES[NightComfort.active(prefs)]) { _ -> settingsPage = 2; fillSettings(0) }

    private fun nightLines(): List<Line> = listOf(
        Line(R.drawable.ic_g_moon, "Comfort", NightComfort.NAMES[NightComfort.active(prefs)]) { d ->
            NightComfort.pick(prefs, (NightComfort.active(prefs) + d + 4) % 4); showNight() },
        Line(R.drawable.ic_g_sparkle, "Strength", NightComfort.STRENGTHS[prefs.nightStrength.coerceIn(0, 2)]) { d ->
            prefs.nightStrength = (prefs.nightStrength.coerceIn(0, 2) + d + 3) % 3; showNight() },
        Line(R.drawable.ic_g_clock, "By itself", NightComfort.fromWords(prefs.nightState.from)) { d ->
            val hours = NightComfort.HOURS
            prefs.nightState = prefs.nightState.let { it.copy(from = hours[(hours.indexOf(it.from).coerceAtLeast(0) + d + hours.size) % hours.size], skip = NightComfort.NONE) }
            showNight() },
    )

    private fun settingsLines(): List<Line> = if (settingsPage == 2) nightLines() else if (settingsPage == 1) listOfNotNull(
        Line(R.drawable.ic_g_subtitles, "Size", SUBTITLE_SIZES[prefs.subtitleSize.coerceIn(0, 3)].first) { d ->
            prefs.subtitleSize = (prefs.subtitleSize.coerceIn(0, 3) + d + 4) % 4; applySubtitleStyle(); showSubtitleSample() },
        Line(R.drawable.ic_g_eye, "Background", if (prefs.subtitleBackground) "Soft box" else "None") { _ ->
            prefs.subtitleBackground = !prefs.subtitleBackground; applySubtitleStyle(); showSubtitleSample() },
        // Approved 24 Nov: Position (Normal / Higher) and Colour (White / Yellow).
        Line(R.drawable.ic_g_position, "Position", if (prefs.subtitlePosition == 1) "Higher" else "Normal") { _ ->
            prefs.subtitlePosition = 1 - prefs.subtitlePosition.coerceIn(0, 1); applySubtitleStyle(); showSubtitleSample() },
        Line(R.drawable.ic_g_colour, "Colour", if (prefs.subtitleColour == 1) "Yellow" else "White") { _ ->
            prefs.subtitleColour = 1 - prefs.subtitleColour.coerceIn(0, 1); applySubtitleStyle(); showSubtitleSample() },
        // Approved 3 Dec: Left and Right move this copy's words by 0.25 s.
        if (!isLive) Line(R.drawable.ic_g_clock, "Words early or late", WordsStep.words(wordsMs)) { d -> moveWords(d) } else null,
    ) else if (isLive) listOfNotNull(
        lastChannel?.let { last -> Line(R.drawable.ic_g_replay, "Last channel", LiveOverlay.displayName(last.second.name)) { _ -> closeSettingsList(); switchToLastChannel() } },
        Line(R.drawable.ic_g_play_fill, "Jump to live", "now") { _ -> closeSettingsList(); playChannel(channelIndex) },
        Line(R.drawable.ic_g_eye, "Picture", pictureWords()) { d ->
            val offered = pictureChoices()
            val at = offered.indexOf(prefs.pictureSize.coerceIn(0, PICTURE_SIZES.size - 1)).coerceAtLeast(0)
            prefs.pictureSize = offered[(at + d + offered.size) % offered.size]
            applyPictureSize() },
        checkLine(),
        Line(R.drawable.ic_g_audio, "Sound in step", SoundStep.words(prefs.soundOffsetMs)) { d ->
            prefs.soundOffsetMs = SoundStep.next(prefs.soundOffsetMs, if (d == 0) 1 else d)
            SoundStep.offsetUs = prefs.soundOffsetMs * 1000L },
        Line(R.drawable.ic_g_subtitles, "Subtitle style", SUBTITLE_SIZES[prefs.subtitleSize.coerceIn(0, 3)].first) { _ ->
            settingsPage = 1; fillSettings(0); showSubtitleSample() },
        Line(R.drawable.ic_g_clock, "Sleep timer", sleepLabel()) { d ->
            // Off, 30, 60, 90, 120 minutes (a channel has no end to stop at).
            val steps = listOf(0, 30, 60, 90, 120)
            val now = if (sleepAt > 0) ((sleepAt - SystemClock.uptimeMillis()) / 60_000 / 30 + 1).toInt().coerceIn(1, 4) else 0
            sleepAtEnd = false
            setSleepTimer(steps[(now + d + steps.size) % steps.size]) },
        nightLine(),
        Line(R.drawable.ic_g_info, "Stream info", null) { _ -> closeSettingsList(); showStreamInfo() },
        if (Diag.enabled) Line(R.drawable.ic_g_flag, "Problem with this channel", null) { _ -> closeSettingsList(); DiagUi.mark("the player menu", this) } else null,
    ) else listOfNotNull(
        Line(R.drawable.ic_g_replay, "Start over", "from the beginning") { _ -> closeSettingsList(); player?.seekTo(0) },
        Line(R.drawable.ic_g_speed, "Speed", if (speed == 1f) "Normal" else speedLabel(speed)) { d ->
            val i = (SPEEDS.indexOf(speed).coerceAtLeast(0) + d + SPEEDS.size) % SPEEDS.size
            speed = SPEEDS[i]; player?.setPlaybackSpeed(speed) },
        // Approved 24 Nov: Left and Right move the sound by 0.05 s, heard at once.
        Line(R.drawable.ic_g_audio, "Sound in step", SoundStep.words(prefs.soundOffsetMs)) { d ->
            prefs.soundOffsetMs = SoundStep.next(prefs.soundOffsetMs, if (d == 0) 1 else d)
            SoundStep.offsetUs = prefs.soundOffsetMs * 1000L
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "sound in step: ${prefs.soundOffsetMs} ms") },
        Line(R.drawable.ic_g_eye, "Picture", pictureWords()) { d ->
            // Only the choices that change this video's picture (owner, 23 Nov: on a video that already
            // fits the screen, Fit, Fill and Stretch are the same picture, and the setting looked broken).
            val offered = pictureChoices()
            val at = offered.indexOf(prefs.pictureSize.coerceIn(0, PICTURE_SIZES.size - 1)).coerceAtLeast(0)
            prefs.pictureSize = offered[(at + d + offered.size) % offered.size]
            applyPictureSize() },
        checkLine(),
        Line(R.drawable.ic_g_subtitles, "Subtitle style", listOfNotNull(SUBTITLE_SIZES[prefs.subtitleSize.coerceIn(0, 3)].first,
                if (prefs.subtitleBackground) "soft box" else null, if (prefs.subtitlePosition == 1) "higher" else null,
                if (prefs.subtitleColour == 1) "yellow" else null).joinToString("  \u00b7  ")) { _ ->
            settingsPage = 1; fillSettings(0); showSubtitleSample() },
        Line(R.drawable.ic_g_clock, "Sleep timer", sleepLabel()) { d ->
            // Off, 30, 60, 90, 120 minutes, then the end of this episode or film.
            val steps = listOf(0, 30, 60, 90, 120, -1)
            val now = when { sleepAtEnd -> 5; sleepAt > 0 -> ((sleepAt - SystemClock.uptimeMillis()) / 60_000 / 30 + 1).toInt().coerceIn(1, 4); else -> 0 }
            when (val next = steps[(now + d + steps.size) % steps.size]) {
                -1 -> { setSleepTimer(0); sleepAtEnd = true }
                else -> setSleepTimer(next)
            } },
        nightLine(),
        if (Diag.enabled) Line(R.drawable.ic_g_flag, "Problem with this video", null) { _ -> closeSettingsList(); DiagUi.mark("the player menu", this) } else null,
    )

    private fun openSettingsList() {
        val root = findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.widget.FrameLayout
        val d = resources.displayMetrics.density
        closePanels(refocus = false)
        if (controlsShown()) controls.hold(true)
        val column = GlintList.column(this).apply { minimumWidth = (300 * d).toInt() }
        val holder = android.widget.FrameLayout(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 20 * d; setColor(0xFF111419.toInt()); setStroke(d.toInt().coerceAtLeast(1), 0x1FFFFFFF) }
            clipToOutline = true
            elevation = 16 * d
            addView(column)
        }
        // Its foot just above the timeline's line of times, at the screen's right margin, over the settings button.
        val line = findViewById<View?>(R.id.vc_meta)?.takeIf { it.isShown } ?: findViewById<View?>(R.id.vc_timeline)?.takeIf { it.isShown }
        val at = IntArray(2); line?.getLocationInWindow(at)
        val rootAt = IntArray(2).also { root.getLocationInWindow(it) }
        val foot = if (line != null) root.height - (at[1] - rootAt[1]) + (10 * d).toInt() else (190 * d).toInt()
        root.addView(holder, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.BOTTOM or android.view.Gravity.END).apply {
            rightMargin = resources.getDimensionPixelSize(R.dimen.g_edge); bottomMargin = foot
        })
        settingsHolder = holder
        settingsColumn = column
        settingsPage = 0
        fillSettings(0)
        holder.alpha = 0f
        holder.animate().alpha(1f).setDuration(GlintMotion.PANEL_IN).withLayer().start()
    }

    /** The lines drawn again where they are, the highlight on line [focusAt]: a value changed in place. */
    private fun fillSettings(focusAt: Int) {
        val column = settingsColumn ?: return
        column.removeAllViews()
        column.addView(TextView(this).apply {
            androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label)
            text = if (settingsPage == 2) "Night comfort" else if (settingsPage == 1) "Subtitle style" else if (isLive) "More" else "Player settings"
            val p = (14 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 4, 0, p / 2)
        })
        settingsLines().forEachIndexed { i, l ->
            // A press that changed the page (into the subtitle style) has drawn its own lines already.
            val line = GlintList.line(this, l.name, l.value, symbol = l.symbol) { val page = settingsPage; l.act(1); if (settingsOpen && settingsPage == page) fillSettings(i) }
            line.tag = l
            GlintList.add(column, line)
            if (i == focusAt) line.post { line.requestFocus() }
        }
        if (settingsPage == 2) column.addView(TextView(this).apply {
            androidx.core.widget.TextViewCompat.setTextAppearance(this, R.style.GText_Label)
            text = "It changes the picture's colours." + System.lineSeparator() + "Off gives the film as it is."
            setLineSpacing(0f, 1.2f)
            val p = (14 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, p / 2)
        })
    }

    private fun closeSettingsList() {
        val holder = settingsHolder ?: return
        settingsHolder = null
        settingsColumn = null
        playerView.subtitleView?.setCues(emptyList())
        applySubtitleStyle()
        holder.animate().cancel()
        holder.animate().alpha(0f).setDuration(GlintMotion.PANEL_OUT).withLayer().withEndAction { (holder.parent as? android.view.ViewGroup)?.removeView(holder) }.start()
        controls.hold(false)
        if (controlsShown()) findViewById<View?>(R.id.vc_settings)?.requestFocus() else playerView.requestFocus()
    }

    /** A sample line on the video while the subtitle style is being chosen, so a change is seen at once. */
    private fun showSubtitleSample() {
        val sv = playerView.subtitleView ?: return
        // Above the open controls (24 Nov: it was drawn over the timeline), higher still for "Higher".
        sv.setBottomPaddingFraction(if (prefs.subtitlePosition == 1) 0.36f else 0.26f)
        sv.setCues(listOf(androidx.media3.common.text.Cue.Builder().setText("This is how the subtitles look").build()))
    }

    private fun settingsKey(event: KeyEvent): Boolean {
        val column = settingsColumn ?: return false
        if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == KeyEvent.ACTION_UP) {
                // Back from the subtitle style goes to the list, on its own line; Back from the list closes it.
                if (settingsPage == 2) { settingsPage = 0; fillSettings(settingsLines().indexOfFirst { it.name == "Night comfort" }.coerceAtLeast(0)) }
                else if (settingsPage == 1) { settingsPage = 0; playerView.subtitleView?.setCues(emptyList()); applySubtitleStyle(); fillSettings(settingsLines().indexOfFirst { it.name == "Subtitle style" }.coerceAtLeast(0)) } else closeSettingsList()
            }
            return true
        }
        val f = column.findFocus()
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN && f != null)
                    runCatching { android.view.FocusFinder.getInstance().findNextFocus(column, f, if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) View.FOCUS_UP else View.FOCUS_DOWN) }.getOrNull()?.requestFocus()
                return true
            }
            // Left and Right change the value of the line highlighted, back and forward.
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val l = f?.tag as? Line
                if (event.action == KeyEvent.ACTION_DOWN && l != null && l.value != null && l.name != "Start over" && l.name != "Subtitle style" && l.name != "Night comfort") {
                    l.act(if (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1)
                    if (settingsOpen) fillSettings(column.indexOfChild(f) - 1)
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun showSettings() {
        // Films and episodes: the Glint settings list. Live has its own options menu (the old list went, r13).
        if (isLive) { showLiveOptions(); return }
        if (settingsOpen) closeSettingsList() else openSettingsList()
    }

    /**
     * Live's "More" (owner, 27 Nov: the old options list went): what the panel's four pills do not hold, in the
     * same list as the films' player settings. Sound and subtitles, and the TV guide, are on the panel.
     */
    private fun showLiveOptions() {
        overlay.removeCallbacks(hideOverlay)
        overlay.visibility = View.GONE
        if (settingsOpen) closeSettingsList() else openSettingsList()
    }

    private fun applySubtitleStyle() {
        playerView.subtitleView?.let { subtitleStyle(it, prefs) }
    }

    private fun speedLabel(s: Float): String {
        val text = if (s % 1f == 0f) s.toInt().toString() else s.toString()
        return if (s == 1f) "${text}× (normal)" else "$text×"
    }

    /** True when the video's shape is the screen's own (within 2 %): Fit, Fill and Stretch then show the same picture. */
    private fun pictureFits(): Boolean {
        val v = player?.videoSize ?: return false
        if (v.width <= 0 || v.height <= 0 || playerView.width <= 0 || playerView.height <= 0) return false
        val video = v.width * v.pixelWidthHeightRatio / v.height
        val screen = playerView.width.toFloat() / playerView.height
        return kotlin.math.abs(video - screen) / screen < 0.02f
    }

    /** The picture sizes worth offering for the video playing: all five, or Fit, 4:3 and Zoom when it already fits the screen. */
    private fun pictureChoices(): List<Int> = if (pictureFits()) listOf(0, PICTURE_4_3, PICTURE_ZOOM) else PICTURE_SIZES.indices.toList()

    /** The Picture line's quiet words: "Fits the screen" when Fit, Fill and Stretch are all the same picture here. */
    private fun pictureWords(): String =
        if (pictureFits() && prefs.pictureSize.coerceIn(0, PICTURE_SIZES.size - 1) !in listOf(PICTURE_4_3, PICTURE_ZOOM)) "Fits the screen" else pictureLabel()

    private fun pictureLabel() = PICTURE_SIZES[prefs.pictureSize.coerceIn(0, PICTURE_SIZES.size - 1)].first

    private fun pickPictureSize() {
        showChoices("Picture size", PICTURE_SIZES.map { it.first }, prefs.pictureSize.coerceIn(0, PICTURE_SIZES.size - 1)) { which ->
            prefs.pictureSize = which
            applyPictureSize()
        }
    }

    /** The one place the picture size is applied: at the start, when picked, and when the video or window changes. */
    private fun applyPictureSize() {
        val index = if (isInPictureInPictureModeCompat()) 0 else prefs.pictureSize.coerceIn(0, PICTURE_SIZES.size - 1)
        if (index != diagPicture) {
            diagPicture = index
            Diag.log("picture", "size ${PICTURE_SIZES[index].first}")
        }
        playerView.resizeMode = PICTURE_SIZES[index].second
        val frame = playerView.findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame) ?: return
        val width = playerView.width
        val height = playerView.height
        val video = player?.videoSize
        val ratio = if (video != null && video.width > 0 && video.height > 0) video.width * video.pixelWidthHeightRatio / video.height else 16f / 9f
        val (w, h) = pictureBox(index, width, height, ratio)
        val lp = frame.layoutParams as android.widget.FrameLayout.LayoutParams
        if (lp.width != w || lp.height != h || lp.gravity != android.view.Gravity.CENTER) {
            lp.width = w
            lp.height = h
            lp.gravity = android.view.Gravity.CENTER
            frame.layoutParams = lp
        }
    }

    private fun sleepLabel(): String = when {
        sleepAtEnd -> if (episodes.isNotEmpty()) "End of this episode" else "End of this video"
        sleepAt > 0 -> "${((sleepAt - SystemClock.uptimeMillis()) / 60_000 + 1).coerceAtLeast(1)} min left"
        else -> "Off"
    }

    private fun pickSleepTimer() {
        val options = ArrayList<Pair<String, () -> Unit>>()
        options += "Off" to { setSleepTimer(0) }
        for (m in listOf(30, 60, 90, 120)) options += "$m minutes" to { setSleepTimer(m) }
        if (!isLive) {
            options += (if (episodes.isNotEmpty()) "End of this episode" else "End of this video") to {
                setSleepTimer(0)
                sleepAtEnd = true
                showToast(this, "Playback will stop at the end", Toast.LENGTH_SHORT)
            }
        }
        showMenu("Sleep timer", options)
    }

    private fun setSleepTimer(minutes: Int) {
        playerView.removeCallbacks(sleepNow)
        sleepAtEnd = false
        sleepAt = 0
        if (minutes > 0) {
            sleepAt = SystemClock.uptimeMillis() + minutes * 60_000L
            playerView.postDelayed(sleepNow, minutes * 60_000L)
            showToast(this, "Playback will stop in $minutes minutes", Toast.LENGTH_SHORT)
        } else {
            showToast(this, "Sleep timer off", Toast.LENGTH_SHORT)
        }
    }

    /** Resolution, codecs and bitrate: handy when a channel stutters. Never shows the URL (it has the login in it). */
    private fun showStreamInfo() {
        val p = player ?: return
        val v = p.videoFormat
        val a = p.audioFormat
        val size = p.videoSize
        val lines = ArrayList<String>()
        if (size.width > 0) {
            val fps = (v?.frameRate?.takeIf { it > 0 } ?: measuredFps.takeIf { it > 0 })
                ?.let { "  ·  ${"%.3f".format(java.util.Locale.US, it).trimEnd('0').trimEnd('.')} fps" } ?: ""
            lines += "Resolution:  ${size.width} × ${size.height}$fps"
        }
        // The TV's current refresh rate (Match frame rate changes it).
        window.decorView.display?.let { d -> lines += "TV refresh rate:  ${"%.2f".format(java.util.Locale.US, d.refreshRate).trimEnd('0').trimEnd('.')} Hz" }
        v?.let { f ->
            val codec = f.codecs ?: f.sampleMimeType?.substringAfter('/') ?: "unknown"
            val rate = listOf(f.bitrate, f.averageBitrate, f.peakBitrate).firstOrNull { it > 0 }
            lines += "Video:  $codec" + (rate?.let { "  ·  ${it / 1000} kbps" } ?: "")
        }
        a?.let { f ->
            val codec = f.codecs ?: f.sampleMimeType?.substringAfter('/') ?: "unknown"
            val parts = listOfNotNull(
                codec,
                f.channelCount.takeIf { it > 0 }?.let { "$it channels" },
                f.sampleRate.takeIf { it > 0 }?.let { "${it / 1000} kHz" },
                f.language,
            )
            lines += "Sound:  " + parts.joinToString("  ·  ")
        }
        val format = when {
            currentUrl.contains(".m3u8") || vodMimeType == MimeTypes.APPLICATION_M3U8 -> "HLS"
            currentUrl.endsWith(".ts") -> "MPEG-TS"
            else -> currentUrl.substringAfterLast('.', "").uppercase().ifEmpty { "unknown" }
        }
        lines += "Stream:  $format"
        lines += "Buffered:  ${p.totalBufferedDuration / 1000} s ahead"
        AlertDialog.Builder(this)
            .setTitle("Stream info")
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton("Close", null)
            .show()
    }

    // ---- Live: pause, channel numbers, last channel, guide ----

    private fun toggleLivePause(keyCode: Int) {
        val p = player ?: return
        val play = when (keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY -> true
            KeyEvent.KEYCODE_MEDIA_PAUSE -> false
            else -> !p.playWhenReady
        }
        p.playWhenReady = play
        if (play) liveResumedAt = SystemClock.uptimeMillis()
        showPlayPauseFlash(play)
    }

    private fun typeChannelDigit(digit: Int) {
        numberBuffer = (numberBuffer + digit).takeLast(4)
        numberEntry.text = numberBuffer
        numberEntry.visibility = View.VISIBLE
        numberEntry.removeCallbacks(commitNumber)
        numberEntry.postDelayed(commitNumber, 2_000)
    }

    private fun commitChannelNumber() {
        val typed = numberBuffer
        numberBuffer = ""
        numberEntry.visibility = View.GONE
        if (typed.isEmpty()) return
        val target = typed.trimStart('0').ifEmpty { "0" }
        val matches = { list: List<StreamItem> -> list.indexOfFirst { it.num?.trimStart('0') == target } }
        val here = matches(Session.zapList)
        if (here >= 0) {
            playChannel(here)
            return
        }
        // Not in this category: look through all channels.
        lifecycleScope.launch {
            val all = Session.streamCache["LIVE:__all__"] ?: try {
                api.streams(ContentType.LIVE, null).also { Session.streamCache["LIVE:__all__"] = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            val index = all?.let(matches) ?: -1
            if (all != null && index >= 0) {
                Session.zapList = all
                Session.zapTitle = "All channels"
                playChannel(index)
            } else {
                showToast(this@PlayerActivity, "There's no channel $typed", Toast.LENGTH_SHORT)
            }
        }
    }

    private fun switchToLastChannel() {
        val (list, channel, title) = lastChannel ?: run {
            showToast(this, "No previous channel yet", Toast.LENGTH_SHORT)
            return
        }
        val index = list.indexOfFirst { it.id == channel.id }
        if (index < 0) return
        Session.zapList = list
        Session.zapTitle = title
        playChannel(index)
    }

    private fun openGuide() {
        // Our own screen, not the user leaving: no mini player for this.
        startActivity(GuideActivity.intent(this, channelIndex, fromPlayer = true).addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION))
    }

    override fun onDestroy() {
        PlaybackTuning.restoreFrameRate(this)
        FamilyReports.video(null)
        if (current?.get() === this) current = null
        wasMini = false
        if (::playerView.isInitialized) playerView.removeCallbacks(showScreensaver)
        if (::overlay.isInitialized) overlay.removeCallbacks(hideOverlay)
        if (::controls.isInitialized) controls.release()
        if (::playerView.isInitialized) playerView.removeCallbacks(sleepNow)
        if (::playerView.isInitialized) playerView.removeCallbacks(retryVod)
        if (::playerView.isInitialized) playerView.removeCallbacks(startZap)
        if (::playerView.isInitialized) { playerView.removeCallbacks(retryLive); playerView.removeCallbacks(keepTryingLive) }
        if (::numberEntry.isInitialized) numberEntry.removeCallbacks(commitNumber)
        super.onDestroy()
    }
}

/** The small video's share of the screen on the early end screen (approved picture, owner 23 Nov). */
private const val END_VIDEO_SHARE = 0.3f

/** pe6: how often the stuck watch looks, and after how long without movement it reconnects. */
private const val STUCK_CHECK_MS = 2_000L
private const val STUCK_AFTER_MS = 10_000L

/** pe8: the viewer's language, for subtitles that turn on by themselves (Settings will set it later). */
private const val VIEWER_LANGUAGE = "Arabic"

/** pe9: how long a channel may take to show its first picture before its other form is tried. */
private const val LIVE_START_MS = 12_000L
/** A live channel counts as watched (Live TV's "Recently watched") after this long on it. */
private const val RECENT_AFTER_MS = 20_000L

/** The loading ring only after this long (short loads never flash it). */
private const val RING_AFTER_MS = 1_000L
