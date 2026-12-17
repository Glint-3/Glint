package com.osama.xtreamtv

import android.os.SystemClock

/**
 * Low storage (owner, 7 Dec 2026; his TV: 214 MB free of 4.1 GB, Glint the biggest app). Below [LOW_MB] free,
 * only the background work that makes the library GROW pauses (the TMDB, MDBList and provider fill lanes); below
 * [CRITICAL_MB] also details fetched ahead of opening a page. It comes back above [BACK_MB] (a gap, so it does not
 * switch on and off). Never paused: watching, opening pages, Search, matching, a new film's details from the family
 * library, the daily library update, the clean-ups (they give room back). Pictures fetched ahead are not paused:
 * they go into the picture store, whose size is already capped (XtreamApp.posterStorageBytes), so they take no
 * more room. The free space is read at most every 30 s.
 */
object SpaceGuard {
    const val LOW_MB = 150L
    const val BACK_MB = 200L
    const val CRITICAL_MB = 50L
    private const val MB = 1024L * 1024

    enum class Level { OK, LOW, CRITICAL }

    @Volatile private var level = Level.OK
    @Volatile private var readAt = 0L
    @Volatile var lastFreeMb = -1L; private set
    /** Tests: a made-up free space in MB (null = the real one). */
    @Volatile internal var freeForTest: Long? = null

    /**
     * The next level from the last one and the free MB (the gap: LOW stays until [BACK_MB]). The room counted is what
     * is free ABOVE [reserveMb], the part Android keeps for itself and below which it refuses every install (owner's
     * TV, 17 Dec: 218 MB free with 210 MB kept by Android was still "ok" here, and the library went on growing).
     */
    internal fun next(was: Level, freeMb: Long, reserveMb: Long = 0): Level {
        if (freeMb < 0) return was
        val room = freeMb - reserveMb.coerceAtLeast(0)
        return when {
            room < CRITICAL_MB -> Level.CRITICAL
            room < LOW_MB -> Level.LOW
            was != Level.OK && room < BACK_MB -> Level.LOW
            else -> Level.OK
        }
    }

    fun level(): Level {
        val now = SystemClock.uptimeMillis()
        if (readAt == 0L || now - readAt > 30_000L || freeForTest != null) {
            readAt = now
            val free = freeForTest ?: runCatching { StorageUse.freeBytes(Ratings.appContext) / MB }.getOrDefault(-1L)
            lastFreeMb = free
            val was = level
            val reserve = if (freeForTest != null) 0L else runCatching { StorageUse.reserveBytes(Ratings.appContext) / MB }.getOrDefault(0L)
            level = next(was, free, reserve)
            if (level != was) Diag.log("storage", "low storage guard: ${was.name} -> ${level.name} ($free MB free, Android keeps $reserve MB)")
        }
        return level
    }

    /** Background growth (the fill lanes) waits. */
    fun low(): Boolean = level() != Level.OK
    /** Also details fetched ahead of a page wait. */
    fun critical(): Boolean = level() == Level.CRITICAL
}
