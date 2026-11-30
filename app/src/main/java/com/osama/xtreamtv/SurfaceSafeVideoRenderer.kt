package com.osama.xtreamtv

import android.content.Context
import android.os.Handler
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/**
 * The video renderer, with the player library's own "new screen surface" workaround switched on for
 * video chips that draw a moved video wrongly (owner's TV, 24 Nov: green and torn frames over the
 * whole screen when a 10-bit H.265 film opened ahead was handed to the player's screen; measured: 20%
 * green opened ahead and playing, 0% when the screen was there before decoding began).
 *
 * With the workaround the decoder is not moved to the new surface: it is started again on it. The
 * library does this already for a list of known devices; MStar's chips ("OMX.MS.") are added here.
 */
class SurfaceSafeVideoRenderer(
    context: Context, selector: MediaCodecSelector, allowedJoiningTimeMs: Long, enableDecoderFallback: Boolean,
    handler: Handler?, listener: VideoRendererEventListener?, maxDroppedFrames: Int,
) : MediaCodecVideoRenderer(context, selector, allowedJoiningTimeMs, enableDecoderFallback, handler, listener, maxDroppedFrames) {

    override fun codecNeedsSetOutputSurfaceWorkaround(name: String): Boolean =
        movesBadly(name) || super.codecNeedsSetOutputSurfaceWorkaround(name)

    companion object {
        /** Decoders known to draw a video wrongly after it moves to another surface. */
        fun movesBadly(name: String): Boolean = name.startsWith("OMX.MS.")
    }
}
