package com.osama.xtreamtv

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator

/**
 * Instant play (plan fd17): while Play is highlighted on a title's page, the film's file is opened
 * and its first seconds fetched, so OK starts the picture at once. Measured on the TV (22 Nov):
 * 5 to 8 s of a start went on reaching the provider and opening the file.
 *
 * One player at most, built exactly like the player's own ([build]); the player screen takes it
 * over ([take]). It holds one of the provider's connections, so it is let go after [HOLD_MS], when
 * the page is left, and when another copy is chosen. While it waits it fetches only [WARM_US] of
 * video (a few MB), never the full buffer: nobody may press Play.
 */
object PlayerWarm {
    private const val HOLD_MS = 60_000L
    private const val WARM_US = 4_000_000L

    /** The player's own buffer rule, held back to a few seconds while the film only waits. */
    class Load(private val inner: LoadControl) : LoadControl {
        @Volatile var warming = false
        override fun onPrepared(playerId: PlayerId) = inner.onPrepared(playerId)
        override fun onTracksSelected(parameters: LoadControl.Parameters, trackGroups: TrackGroupArray, trackSelections: Array<out ExoTrackSelection?>) =
            inner.onTracksSelected(parameters, trackGroups, trackSelections)
        override fun onStopped(playerId: PlayerId) = inner.onStopped(playerId)
        override fun onReleased(playerId: PlayerId) = inner.onReleased(playerId)
        override fun getAllocator(playerId: PlayerId): Allocator = inner.getAllocator(playerId)
        override fun getBackBufferDurationUs(playerId: PlayerId): Long = inner.getBackBufferDurationUs(playerId)
        override fun retainBackBufferFromKeyframe(playerId: PlayerId): Boolean = inner.retainBackBufferFromKeyframe(playerId)
        override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean =
            if (warming && parameters.bufferedDurationUs >= WARM_US) false else inner.shouldContinueLoading(parameters)
        override fun shouldContinuePreloading(playerId: PlayerId, timeline: Timeline, mediaPeriodId: MediaSource.MediaPeriodId, bufferedDurationUs: Long): Boolean =
            inner.shouldContinuePreloading(playerId, timeline, mediaPeriodId, bufferedDurationUs)
        override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean = inner.shouldStartPlayback(parameters)
    }

    private var player: ExoPlayer? = null
    private var load: Load? = null
    private var url: String? = null
    private var mime: String? = null
    private val main = Handler(Looper.getMainLooper())
    private val expire = Runnable { drop("held ${HOLD_MS / 1000} s") }

    /** A player as the player screen builds it: the same connection, retry, decoder and buffer rules. */
    fun build(context: Context, prefs: Prefs, live: Boolean): Pair<ExoPlayer, Load> {
        val net = PlaybackTuning.http(connectTimeoutMs = 4_000, readTimeoutMs = 30_000)
        // A tablet or a phone also plays a film kept on the device ([Downloads]); a TV keeps exactly the source it had.
        val http: androidx.media3.datasource.DataSource.Factory =
            if (Device.isTouch(context)) androidx.media3.datasource.DefaultDataSource.Factory(context, net) else net
        // Live: retry a failing URL only once so the .ts fallback / error shows quickly.
        // A stream server that does not answer is retried at once (see QuickRetry).
        // pe9: live MPEG-TS read tolerantly (streams that start on a frame that is not a key frame, or
        // without the markers the reader expects, used to never start).
        val extractors = androidx.media3.extractor.DefaultExtractorsFactory().apply {
            if (live) setTsExtractorFlags(androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS)
        }
        val sources = DefaultMediaSourceFactory(http, extractors).setLoadErrorHandlingPolicy(PlaybackTuning.QuickRetry(if (live) 1 else 3))
        // Live keeps the plain buffer (it must stay near the live edge); films get pe4's (23 Nov).
        val load = Load(if (live) PlaybackTuning.loadControl(prefs.bufferSize)
            else PlaybackTuning.filmLoadControl(prefs.bufferSize, PlaybackTuning.memoryClassMb(context)))
        // Settings > Player: decoder and buffer size.
        val p = ExoPlayer.Builder(context, PlaybackTuning.renderers(context, prefs.decoderMode == 1))
            .setMediaSourceFactory(sources)
            .setLoadControl(load)
            .build()
        focus(p)
        return p to load
    }

    /**
     * Glint's sound asks the TV for its turn (2 Dec): another app that starts playing pauses Glint, and
     * Glint's video quiets the app that played before. Asked only when the video really plays (a film
     * opened ahead waits without it). The muted previews never ask.
     */
    private fun focus(p: ExoPlayer) {
        val attributes = androidx.media3.common.AudioAttributes.Builder()
            .setUsage(androidx.media3.common.C.USAGE_MEDIA).setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE).build()
        p.setAudioAttributes(attributes, true)
        p.addListener(object : androidx.media3.common.Player.Listener {
            private var played = false
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) played = true }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (playWhenReady || reason != androidx.media3.common.Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) return
                Diag.log("play", if (played) "paused: another app took the sound" else "the TV refused the sound's turn: playing without it")
                // A TV that refuses the turn before anything played (odd boxes do): never a video that does not start.
                if (!played) main.post { if (p.playbackState != androidx.media3.common.Player.STATE_IDLE || p.mediaItemCount > 0) { p.setAudioAttributes(attributes, false); p.playWhenReady = true } }
            }
        })
    }

    fun item(url: String, mime: String?, title: String): MediaItem =
        MediaItem.Builder().setUri(url)
            .apply { if (mime != null) setMimeType(mime) }
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setDisplayTitle(title).build())
            .build()

    /** Opens [url] at [startMs] and waits, paused. The same film asked again only renews its hold. */
    fun warm(context: Context, url: String, mime: String?, title: String, startMs: Long) {
        // A tablet with a file on its way: opening the film ahead would be a second connection at the provider.
        if (Device.isTouch(context) && Downloads.busy()) return
        main.removeCallbacks(expire)
        if (this.url == url && this.mime == mime && player?.playerError == null && player != null) {
            main.postDelayed(expire, HOLD_MS)
            return
        }
        drop("another film")
        // pe3: opened ahead only when the account has a connection free.
        if (!Streams.tryOpen(Streams.Kind.WARM)) {
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "warm: skipped, connections in use (${Streams.inUse()})")
            return
        }
        val app = context.applicationContext
        val (p, l) = build(app, Prefs(app), live = false)
        l.warming = true
        p.playWhenReady = false
        p.setMediaItem(item(url, mime, title))
        if (startMs > 0) p.seekTo(startMs)
        p.prepare()
        player = p
        load = l
        this.url = url
        this.mime = mime
        main.postDelayed(expire, HOLD_MS)
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "warm: opening ahead, from ${startMs / 1000} s")
    }

    /** The film opened ahead, for the player screen; null when it is another film, failed, or was let go. */
    fun take(url: String, mime: String?): ExoPlayer? {
        val p = player ?: return null
        if (this.url != url || this.mime != mime || p.playerError != null) { drop("not the one asked"); return null }
        main.removeCallbacks(expire)
        load?.warming = false
        Streams.close(Streams.Kind.WARM)
        player = null
        load = null
        this.url = null
        this.mime = null
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "warm: taken, state ${p.playbackState}, ${p.totalBufferedDuration} ms ready")
        return p
    }

    fun drop(why: String = "left") {
        main.removeCallbacks(expire)
        val p = player ?: return
        Streams.close(Streams.Kind.WARM)
        player = null
        load = null
        url = null
        mime = null
        runCatching { p.release() }
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintPlayer", "warm: let go ($why)")
    }
}
