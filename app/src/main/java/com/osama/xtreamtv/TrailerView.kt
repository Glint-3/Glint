package com.osama.xtreamtv

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout

/**
 * A trailer inside Glint, through YouTube's official embedded player (the IFrame Player API in a
 * WebView). Nothing is taken out of YouTube and nothing is blocked: if a video can't be played
 * this way (the uploader forbids embedding, an ad comes first, the TV's WebView is too old or
 * too slow) [Listener.onFailed] says so and the caller moves on: the next video in the list,
 * then moving pictures for a preview, and only as the very last choice the YouTube app.
 *
 * Previews are muted and give up fast ([START_LIMIT_PREVIEW_MS]): an ad never plays while
 * browsing. A trailer the user asked for waits longer ([START_LIMIT_WATCH_MS]).
 *
 * [play]'s zoom is for previews behind a page (a zoom of 1.33 removes the bars of a 2.39:1 film
 * and trims the sides by a quarter); a trailer the user asked for is shown whole.
 *
 * The view never takes the highlight: the remote stays with the page's own buttons.
 */
class TrailerView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {

    interface Listener {
        /** The trailer itself is on screen and moving. */
        fun onPlaying() {}
        /** The video is about to end (or ended): YouTube's end cards and "watch next" never show. */
        fun onEnded() {}
        /** It stopped to load (YouTube shows its circle or pause sign then): hide it until it moves again. */
        fun onStall() {}
        fun onResume() {}
        /** Every second while it plays: seconds in and the video's length (the trailer view's line). */
        fun onTime(seconds: Float, length: Float) {}
        /** Why: "embed" (not allowed here), "slow" (didn't start in time, or an ad), "webview" (no usable WebView), "error N". */
        fun onFailed(reason: String) {}
    }

    companion object {
        @Volatile private var warmed = false

        /**
         * pp9 (TV, 10 Dec): the first web player of a run took 1.5 s to make, all on the screen's thread, so the
         * page froze when the first trailer preview began. The web engine is read in once, on a quiet thread,
         * a while after the start; the trailer then only makes its player. Only where previews are shown.
         */
        fun warm(activity: android.app.Activity) {
            if (warmed) return
            warmed = true
            val app = activity.applicationContext
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            Thread({
                val t0 = android.os.SystemClock.elapsedRealtime()
                runCatching { android.webkit.WebSettings.getDefaultUserAgent(app) }
                if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSpeed", "trailer: web engine read in ${android.os.SystemClock.elapsedRealtime() - t0} ms (quiet thread)")
                main.post { startEngine(activity, 0) }
            }, "web-warm").apply { priority = Thread.MIN_PRIORITY }.start()
        }

        /**
         * The engine's own start (0.2-0.4 s more) must run on the screen's thread: done once, while the page is in
         * front and the remote has rested 3 s, with a player made and let go at once (nothing is shown or loaded).
         */
        private fun startEngine(activity: android.app.Activity, tries: Int) {
            if (activity.isFinishing || activity.isDestroyed || tries > 40) return
            val quiet = android.os.SystemClock.uptimeMillis() - GlintIdle.lastKeyAt
            if (!activity.hasWindowFocus() || quiet < 3_000L) {
                activity.window.decorView.postDelayed({ startEngine(activity, tries + 1) }, 1_500L)
                return
            }
            val t0 = android.os.SystemClock.elapsedRealtime()
            runCatching { WebView(activity.applicationContext).destroy() }
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSpeed", "trailer: web engine started in ${android.os.SystemClock.elapsedRealtime() - t0} ms (remote resting)")
        }

        const val START_LIMIT_PREVIEW_MS = 15_000L
        const val START_LIMIT_WATCH_MS = 15_000L
        /** A preview whose picture hasn't moved for this long is closed: its page holds a lot of memory. */
        private const val STUCK_PREVIEW_MS = 20_000L

        /** YouTube asks an app's embedded player to name the app this way. */
        private const val ORIGIN = "https://com.osama.xtreamtv"

        /** A YouTube id from an id or any of its link forms; null if it isn't one. */
        fun youtubeId(value: String?): String? {
            val v = value?.trim().orEmpty()
            if (Regex("^[A-Za-z0-9_-]{11}$").matches(v)) return v
            return Regex("(?:v=|youtu\\.be/|embed/|shorts/)([A-Za-z0-9_-]{11})").find(v)?.groupValues?.get(1)
        }
    }

    private var web: WebView? = null
    private var listener: Listener? = null
    private val main = Handler(Looper.getMainLooper())
    private var token = 0
    private var started = false
    private val giveUp = Runnable { if (!started) fail("slow") }
    private val stuck = Runnable { if (started) fail("slow") }
    private var watchStuck = false
    private var lastSeconds = -1f

    val isPlaying: Boolean get() = started
    private var ended = false

    init {
        setBackgroundColor(Color.BLACK)
        isFocusable = false
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
    }

    /** Starts [id] (a YouTube id). [muted] = a preview. One video at a time: a new call replaces the old. */
    @SuppressLint("SetJavaScriptEnabled")
    fun play(id: String, muted: Boolean, listener: Listener?, zoom: Float = 1f) {
        stop()
        ended = false
        watchStuck = muted
        lastSeconds = -1f
        this.listener = listener
        val mine = ++token
        val t0 = android.os.SystemClock.elapsedRealtime()
        val view = try {
            WebView(context).also { if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSpeed", "trailer: web player made in ${android.os.SystemClock.elapsedRealtime() - t0} ms") }
        } catch (e: Throwable) {
            // No WebView on this TV, or it is being updated.
            fail("webview")
            return
        }
        web = view
        view.setBackgroundColor(Color.BLACK)
        view.isFocusable = false
        view.isFocusableInTouchMode = false
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
        }
        view.webChromeClient = WebChromeClient()
        view.webViewClient = object : WebViewClient() {
            // The web engine's own process died (a TV short of memory ends it): without this answer
            // Android closes the whole app with it.
            override fun onRenderProcessGone(gone: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (web === gone) fail("webview") else runCatching { gone.destroy() }
                return true
            }
        }
        view.addJavascriptInterface(
            object {
                @JavascriptInterface
                fun event(name: String, value: String) {
                    main.post { if (mine == token) onEvent(name, value) }
                }
            },
            "Glint",
        )
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        // Cinema trailers carry black bars above and below. Zoomed, the picture fills the area and
        // the bars (and a little of each side) fall outside it. This view cuts what sticks out.
        view.scaleX = zoom
        view.scaleY = zoom
        view.loadDataWithBaseURL(ORIGIN, page(id, muted), "text/html", "utf-8", null)
        main.postDelayed(giveUp, if (muted) START_LIMIT_PREVIEW_MS else START_LIMIT_WATCH_MS)
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSpeed", "trailer: play() took ${android.os.SystemClock.elapsedRealtime() - t0} ms")
    }

    private fun onEvent(name: String, value: String) {
        when (name) {
            // Moving, and it is our video's own time that moves (an ad doesn't advance it).
            "playing" -> if (!started) {
                started = true
                main.removeCallbacks(giveUp)
                armStuck()
                listener?.onPlaying()
            }
            "ended", "ending" -> if (!ended) { ended = true; listener?.onEnded() }
            "stall" -> if (started) listener?.onStall()
            "time" -> if (started) value.split('|').let { p -> p.getOrNull(0)?.toFloatOrNull()?.let { c -> moved(c); listener?.onTime(c, p.getOrNull(1)?.toFloatOrNull() ?: 0f) } }
            "resume" -> if (started) listener?.onResume()
            // 101 and 150: the uploader doesn't allow the video outside YouTube. 100: removed.
            "error" -> { failCode = value.take(6); fail(if (value == "101" || value == "150" || value == "152" || value == "153") "embed" else "error $value") }
        }
    }

    private fun armStuck() {
        main.removeCallbacks(stuck)
        if (watchStuck) main.postDelayed(stuck, STUCK_PREVIEW_MS)
    }

    private fun moved(seconds: Float) {
        if (seconds == lastSeconds) return
        lastSeconds = seconds
        armStuck()
    }

    private var failCode: String? = null

    private fun fail(reason: String) {
        // In the problem report (r16): the reason only, never the title or the address.
        // With YouTube's own number when it gave one (101/150: the uploader's choice; 152/153: the player's set-up).
        Diag.log("trailer", "did not play: ${reason.take(80)}" + (failCode?.takeIf { reason == "embed" }?.let { " ($it)" } ?: ""))
        failCode = null
        val l = listener
        stop()
        l?.onFailed(reason)
    }

    fun pause() { web?.evaluateJavascript("player&&player.pauseVideo()", null) }

    fun resume() { web?.evaluateJavascript("player&&player.playVideo()", null) }

    /** Stops and frees everything. Always call it when the screen leaves the front. */
    fun stop() {
        token++
        started = false
        listener = null
        main.removeCallbacks(giveUp)
        main.removeCallbacks(stuck)
        web?.let {
            it.stopLoading()
            it.loadUrl("about:blank")
            removeView(it)
            it.destroy()
        }
        web = null
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    private fun page(id: String, muted: Boolean) = """<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body,#p{margin:0;width:100%;height:100%;background:#000;overflow:hidden}</style></head><body><div id="p"></div>
<script>
var player, ticks=0, told=false, near=false, stalled=false;
function say(n,v){try{Glint.event(n,String(v==null?'':v))}catch(e){}}
// YouTube turns its own captions on for a muted video (and on some TVs always): they sat over the
// time line of the trailer view (the TV check, 21 Nov). Ours is a preview: no captions.
function noCaptions(p){try{p.unloadModule('captions')}catch(e){}try{p.unloadModule('cc')}catch(e){}}
function onYouTubeIframeAPIReady(){
  player=new YT.Player('p',{width:'100%',height:'100%',videoId:'$id',
    playerVars:{autoplay:1,mute:${if (muted) 1 else 0},controls:0,rel:0,playsinline:1,fs:0,iv_load_policy:3,disablekb:1,cc_load_policy:0,origin:'$ORIGIN'},
    events:{
      onReady:function(e){noCaptions(e.target);${if (muted) "e.target.mute();" else ""}setTimeout(function(){var t=e.target.getPlayerState();if(t!==1&&t!==3)e.target.playVideo()},1500)},
      onApiChange:function(e){noCaptions(e.target)},
      onStateChange:function(e){if(e.data===1)noCaptions(e.target);if(e.data===0)say('ended')},
      onError:function(e){say('error',e.data)}
    }});
  // "Playing" only when this video's own clock is running: an ad or a spinner doesn't count.
  setInterval(function(){try{
    var st=player&&player.getPlayerState?player.getPlayerState():-1;
    if(!told&&st===1&&player.getCurrentTime()>0.4&&player.getVideoData().video_id==='$id'){
      var d=player.getDuration(),ahead=player.getVideoLoadedFraction()*d-player.getCurrentTime();
      if(ahead>=4||player.getVideoLoadedFraction()>=0.99){told=true;say('playing')}
    }
    if(told&&!near){if(st===3||st===2){if(!stalled){stalled=true;say('stall')}}else if(st===1&&stalled){stalled=false;say('resume')}}
    if(told&&!near){var d=player.getDuration(),c=player.getCurrentTime();if(d>0&&c>=d-(d>90?15:4)){near=true;say('ending')}}
    if(told&&(++ticks%4===0)){try{say('time',player.getCurrentTime().toFixed(1)+'|'+player.getDuration().toFixed(1))}catch(e){}}
  }catch(e){}},250);
}
</script><script src="https://www.youtube.com/iframe_api"></script></body></html>"""
}
