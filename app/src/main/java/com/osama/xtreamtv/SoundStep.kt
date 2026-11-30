package com.osama.xtreamtv

import android.content.Context
import android.os.Handler
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * Sound in step (Player settings, approved 24 Nov): voices that do not match the lips, often through a
 * soundbar. One value for the whole TV, from 0.50 s earlier to 0.50 s later in steps of 0.05 s.
 */
object SoundStep {
    const val STEP_MS = 50
    const val MAX_MS = 500

    /** The shift in use now, in microseconds: positive moves the sound later. */
    @Volatile var offsetUs = 0L

    fun next(ms: Int, direction: Int): Int = (ms + direction * STEP_MS).coerceIn(-MAX_MS, MAX_MS)

    /** "In step", "0.10 s later", "0.25 s earlier". */
    fun words(ms: Int): String = when {
        ms == 0 -> "In step"
        ms > 0 -> "%.2f s later".format(java.util.Locale.US, ms / 1000.0)
        else -> "%.2f s earlier".format(java.util.Locale.US, -ms / 1000.0)
    }
}

/**
 * The sound renderer whose clock is shifted by [SoundStep.offsetUs]: pictures are shown against this
 * clock, so a clock ahead shows them sooner, which is the sound coming later.
 */
class SoundStepRenderer(
    context: Context, selector: MediaCodecSelector, enableDecoderFallback: Boolean,
    handler: Handler?, listener: AudioRendererEventListener?, sink: AudioSink,
) : MediaCodecAudioRenderer(context, selector, enableDecoderFallback, handler, listener, sink) {
    override fun getPositionUs(): Long = super.getPositionUs() + SoundStep.offsetUs
}
