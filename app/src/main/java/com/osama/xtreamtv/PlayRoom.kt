package com.osama.xtreamtv

import android.os.SystemClock

/**
 * Is there room for Glint's own work while a video plays? (owner, 21 Dec: people open Glint and watch; its own work
 * must never need the app left open and idle). The player tells every 2 seconds how much is loaded ahead: with plenty
 * ahead, one small step of the family library at a time is taken; the moment it falls, or the picture stops, nothing is.
 * A live channel keeps little ahead: it allows downloading only, never writing.
 */
object PlayRoom {
    /** What the player last said. */
    internal class Seen(val live: Boolean, val ready: Boolean, val aheadMs: Long, val mostMs: Long, val at: Long, val stoppedAt: Long)

    @Volatile private var seen: Seen? = null

    /** Another video, or the player closed: nothing is known any more. */
    fun forget() { seen = null }

    fun note(live: Boolean, ready: Boolean, aheadMs: Long) {
        val now = SystemClock.elapsedRealtime()
        val before = seen
        val stopped = if (before?.ready == true && !ready) now else before?.stoppedAt ?: 0L
        seen = Seen(live, ready, aheadMs, maxOf(aheadMs, before?.mostMs ?: 0L), now, stopped)
    }

    fun mayLoad(): Boolean = room(seen, SystemClock.elapsedRealtime(), writing = false)
    fun mayWrite(): Boolean = room(seen, SystemClock.elapsedRealtime(), writing = true)

    /**
     * Plain; unit tested. Enough ahead is half a minute; a heavy film on a small TV never holds that much, so for it a
     * buffer near the fullest it has been counts, from 12 seconds up. After a stop of the picture: [REST_MS] of nothing.
     */
    internal fun room(s: Seen?, now: Long, writing: Boolean): Boolean {
        if (s == null || !s.ready || now - s.at > FRESH_MS) return false
        if (s.stoppedAt > 0 && now - s.stoppedAt < REST_MS) return false
        if (s.live) return !writing && s.aheadMs >= LIVE_AHEAD_MS && s.aheadMs >= s.mostMs * 7 / 10
        return s.aheadMs >= AHEAD_MS || (s.aheadMs >= SMALL_AHEAD_MS && s.aheadMs >= s.mostMs * 7 / 10)
    }

    private const val FRESH_MS = 6_000L
    private const val REST_MS = 120_000L
    private const val AHEAD_MS = 30_000L
    private const val SMALL_AHEAD_MS = 12_000L
    private const val LIVE_AHEAD_MS = 8_000L
}
