package com.osama.xtreamtv

/**
 * The size of a jump back or forward (owner, 23 Nov, second rule): every separate press is 10 seconds
 * (two presses 20 s, three 30 s); holding the key doubles the step at each repeat (20, 40, 80, 160 s),
 * never more than 5 minutes a step.
 */
object SeekSteps {
    const val PRESS = 10
    const val MAX = 300

    /** The jump, in seconds: [held] is 0 for a press, then 1, 2, 3… for each repeat of a held key. */
    fun step(held: Int): Int = if (held <= 0) PRESS else minOf(PRESS shl held.coerceAtMost(10), MAX)
}
