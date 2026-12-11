package com.osama.xtreamtv

/**
 * Exact jumps normally; fast jumps (nearest complete picture, at most 2 s off) only while the provider
 * is slow (owner, 23 Nov). Fast when 2 of the last 3 jumps each took 3 s or more to show the picture;
 * exact again after 3 jumps in a row under 1 s. Each video starts exact.
 */
class SeekMode {
    private val recent = ArrayDeque<Long>()
    var fast = false
        private set

    /** One jump took [readyMs] to show its picture; true when the mode changed. */
    fun jumped(readyMs: Long): Boolean {
        recent.addLast(readyMs)
        while (recent.size > 3) recent.removeFirst()
        val was = fast
        if (!fast && recent.count { it >= SLOW_MS } >= 2) fast = true
        else if (fast && recent.size == 3 && recent.all { it < QUICK_MS }) fast = false
        if (was != fast) recent.clear()
        return was != fast
    }

    fun reset() { recent.clear(); fast = false }

    companion object {
        const val SLOW_MS = 3_000L
        const val QUICK_MS = 1_000L
        /** How far a fast jump may land from the second asked. */
        const val FAST_TOLERANCE_US = 2_000_000L
    }
}
