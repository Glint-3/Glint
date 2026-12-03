package com.osama.xtreamtv

import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer

/**
 * Words early or late (Subtitle style in the player, approved 3 Dec): subtitles that do not match the voices.
 * Kept for the copy it was set on only; every other copy stays in step.
 */
object WordsStep {
    const val STEP_MS = 250
    const val MAX_MS = 30_000

    /** The shift in use now, in microseconds: positive shows the words later. */
    @Volatile var offsetUs = 0L

    fun next(ms: Int, direction: Int): Int = (ms + direction * STEP_MS).coerceIn(-MAX_MS, MAX_MS)

    /** "In step", "0.5 s later", "1.25 s earlier". */
    fun words(ms: Int): String {
        if (ms == 0) return "In step"
        val s = "%.2f".format(java.util.Locale.US, kotlin.math.abs(ms) / 1000.0).trimEnd('0').trimEnd('.')
        return "$s s " + if (ms > 0) "later" else "earlier"
    }
}

/** The words' renderer, asked for the lines of a moment earlier (words later) or later (words earlier). */
class WordsStepRenderer(words: Renderer) : ForwardingRenderer(words) {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) =
        super.render(positionUs - WordsStep.offsetUs, elapsedRealtimeUs)

    // The video's end never waits for words moved past it.
    override fun isEnded(): Boolean = super.isEnded() || (WordsStep.offsetUs > 0 && hasReadStreamToEnd())
}
