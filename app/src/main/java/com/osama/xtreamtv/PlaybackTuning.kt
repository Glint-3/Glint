package com.osama.xtreamtv

import android.app.Activity
import android.content.Context
import android.os.Build
import android.view.Display
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.common.C
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/**
 * Settings > Player: decoder choice, buffer size, and matching the TV's refresh rate to the
 * video (smooth motion, no judder on 24/25 fps content).
 */
@UnstableApi
object PlaybackTuning {

    /**
     * The server sends each stream on to one of several stream servers, and some of them may not
     * answer. When a connection cannot be opened, ask again at once (the server usually picks
     * another one) instead of waiting seconds between tries, up to [openRetries] times, then give up; other
     * errors keep [minRetries].
     */
    class QuickRetry(private val minRetries: Int, private val openRetries: Int = 2) : DefaultLoadErrorHandlingPolicy(minRetries) {
        private fun cannotConnect(info: LoadErrorHandlingPolicy.LoadErrorInfo): Boolean {
            val e = info.exception
            return e is HttpDataSource.HttpDataSourceException && e.type == HttpDataSource.HttpDataSourceException.TYPE_OPEN &&
                e !is HttpDataSource.InvalidResponseCodeException
        }

        override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            if (cannotConnect(info)) return if (info.errorCount <= openRetries) 100 else C.TIME_UNSET
            val delay = super.getRetryDelayMsFor(info)
            return if (delay == C.TIME_UNSET) delay else minOf(delay, 1_000)
        }

        override fun getMinimumLoadableRetryCount(dataType: Int) = maxOf(minRetries, openRetries)
    }

    /**
     * Video connections: IPv4 first. Some providers answer IPv6 with "blocked" while the same
     * server streams fine over IPv4, and TVs on an IPv6 network would otherwise always pick IPv6.
     * OkHttp falls back to the next address (IPv6 too) when one can't be reached.
     */
    private val ipv4First = object : okhttp3.Dns {
        override fun lookup(hostname: String): List<java.net.InetAddress> =
            okhttp3.Dns.SYSTEM.lookup(hostname).sortedBy { it is java.net.Inet6Address }
    }

    private val baseClient by lazy {
        // The shared connection pool and threads (Http, fd18).
        Http.client.newBuilder().dns(ipv4First).followRedirects(true).followSslRedirects(true).build()
    }

    /** For looking at what a stream URL really returns. */
    val probeClient: okhttp3.OkHttpClient by lazy {
        baseClient.newBuilder()
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    fun http(connectTimeoutMs: Long, readTimeoutMs: Long): androidx.media3.datasource.DataSource.Factory =
        androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(
            baseClient.newBuilder()
                .connectTimeout(connectTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                .readTimeout(readTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                .build(),
        ).setUserAgent(USER_AGENT).setTransferListener(LineMeter)

    /**
     * pe4/pe5: every byte of video as it arrives (23 Nov: the player reports a speed only when a download
     * ends, and a film is one long download, so nothing came while it played).
     */
    object LineMeter : androidx.media3.datasource.TransferListener {
        val bytes = java.util.concurrent.atomic.AtomicLong()
        override fun onTransferInitializing(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
        override fun onTransferStart(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
        override fun onBytesTransferred(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
            if (isNetwork) bytes.addAndGet(bytesTransferred.toLong())
        }
        override fun onTransferEnd(source: androidx.media3.datasource.DataSource, dataSpec: androidx.media3.datasource.DataSpec, isNetwork: Boolean) {}
    }

    val DECODER_NAMES = listOf("Automatic (hardware)", "Prefer software")
    val BUFFER_NAMES = listOf("Small (starts fastest)", "Normal", "Large (for unstable connections)")

    /** Hardware decoders first (with fallback to the next one), or software first when chosen. */
    fun renderers(context: Context, preferSoftware: Boolean): RenderersFactory {
        val selector = MediaCodecSelector { mimeType, secure, tunneling ->
            val all = MediaCodecSelector.DEFAULT.getDecoderInfos(mimeType, secure, tunneling)
            if (preferSoftware) all.sortedBy { !it.softwareOnly } else all
        }
        // Sound in step (approved 24 Nov): the sound renderer's clock carries the chosen shift, so every
        // picture is timed against it and the sound moves earlier or later, live.
        return object : DefaultRenderersFactory(context) {
            override fun buildAudioRenderers(
                context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
                audioSink: androidx.media3.exoplayer.audio.AudioSink, eventHandler: android.os.Handler,
                eventListener: androidx.media3.exoplayer.audio.AudioRendererEventListener, out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>,
            ) {
                super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out)
                val i = out.indexOfFirst { it.javaClass == androidx.media3.exoplayer.audio.MediaCodecAudioRenderer::class.java }
                if (i >= 0) out[i] = SoundStepRenderer(context, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, audioSink)
            }

            // Words early or late (approved 3 Dec): each words renderer draws the lines of a shifted moment.
            override fun buildTextRenderers(
                context: Context, output: androidx.media3.exoplayer.text.TextOutput, outputLooper: android.os.Looper,
                extensionRendererMode: Int, out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>,
            ) {
                val from = out.size
                super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, out)
                for (i in from until out.size) out[i] = WordsStepRenderer(out[i])
            }

            // Green frames (24 Nov): a video opened ahead and handed to the player's screen is started
            // again on that screen on chips that draw a moved video wrongly (SurfaceSafeVideoRenderer).
            override fun buildVideoRenderers(
                context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
                eventHandler: android.os.Handler, eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long, out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>,
            ) {
                super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
                val i = out.indexOfFirst { it.javaClass == androidx.media3.exoplayer.video.MediaCodecVideoRenderer::class.java }
                if (i >= 0) out[i] = SurfaceSafeVideoRenderer(context, mediaCodecSelector, allowedVideoJoiningTimeMs, enableDecoderFallback, eventHandler, eventListener, 50)
            }
        }
            .setMediaCodecSelector(selector)
            .setEnableDecoderFallback(true)
    }

    /** How much video is kept ready: small starts quickly, large rides out a shaky connection. */
    fun loadControl(size: Int): LoadControl = when (size) {
        0 -> DefaultLoadControl.Builder()
            .setBufferDurationsMs(10_000, 25_000, 1_000, 2_000)
            .build()
        2 -> DefaultLoadControl.Builder()
            .setBufferDurationsMs(60_000, 150_000, 3_000, 8_000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        else -> DefaultLoadControl.Builder().build()
    }

    /**
     * pe4: films and episodes keep a longer safety buffer, sized to this TV's memory (owner, 23 Nov).
     * Up to 2 minutes ahead (Large: 2.5), but never more bytes than a share of the app's memory
     * allowance, so a weak TV with a heavy file does not run out (one loader out-of-memory, 23 Nov).
     * After a stop it waits for 5 s of video (8 s on Large) before playing on: fewer, slightly longer
     * pauses instead of stopping again every second on a slow provider.
     */
    fun filmLoadControl(size: Int, memoryClassMb: Int): LoadControl {
        // An eighth (was a fifth): on a 192 MB TV the film then holds 24 MB, not 38, and the app stays under
        // the 3/4 mark where Android drops the pages behind the player (5 Dec, the TV: 150 MB while playing,
        // the title page and Home were built again on Back). Large keeps its third: chosen for a weak line.
        val share = if (size == 2) 3 else 8
        val capMb = (memoryClassMb / share).coerceIn(24, if (size == 2) 96 else 64)
        val (minMs, maxMs) = when (size) { 0 -> 15_000 to 40_000; 2 -> 60_000 to 150_000; else -> 30_000 to 120_000 }
        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(minMs, maxMs, 2_500, if (size == 2) 8_000 else 5_000)
            // The last 45 s watched stay in memory (owner, 23 Nov): a jump back lands at once and exactly,
            // without asking the provider. Inside the same memory ceiling as the part loaded ahead.
            .setBackBuffer(45_000, true)
            .setTargetBufferBytes(capMb * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
    }

    /** The app's memory allowance in MB (Android's memory class for this TV). */
    fun memoryClassMb(context: Context): Int =
        (context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager)?.memoryClass ?: 128

    // ---- Match frame rate ----

    /**
     * Switch the TV to the refresh rate that fits [fps] (24 → 24 Hz, 25 → 50 Hz, 30 → 60 Hz…),
     * keeping its resolution. Returns true when a different mode was requested.
     */
    fun matchFrameRate(activity: Activity, fps: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || fps <= 1f) return false
        val display = activity.window.decorView.display ?: return false
        val current = display.mode
        val candidates = display.supportedModes.filter {
            it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight
        }
        val best = pick(candidates, fps) ?: return false
        if (best.modeId == current.modeId) return false
        val attrs = activity.window.attributes
        attrs.preferredDisplayModeId = best.modeId
        activity.window.attributes = attrs
        return true
    }

    /** Lowest refresh rate that is a whole multiple of the frame rate (within 1 %), at least 23 Hz. */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.M)
    private fun pick(modes: List<Display.Mode>, fps: Float): Display.Mode? = modes
        .filter { it.refreshRate >= 23f }
        .mapNotNull { mode ->
            val ratio = mode.refreshRate / fps
            val whole = Math.round(ratio)
            if (whole >= 1 && Math.abs(ratio - whole) / whole < 0.01f) mode to whole else null
        }
        .minByOrNull { it.second }
        ?.first

    /** Back to the TV's own refresh rate when the player closes. */
    fun restoreFrameRate(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val attrs = activity.window.attributes
        if (attrs.preferredDisplayModeId == 0) return
        attrs.preferredDisplayModeId = 0
        activity.window.attributes = attrs
    }
}
