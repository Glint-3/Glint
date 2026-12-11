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

    /** The next level from the last one and the free MB (the gap: LOW stays until [BACK_MB]). */
    internal fun next(was: Level, freeMb: Long): Level = when {
        freeMb < 0 -> was
        freeMb < CRITICAL_MB -> Level.CRITICAL
        freeMb < LOW_MB -> Level.LOW
        was != Level.OK && freeMb < BACK_MB -> Level.LOW
        else -> Level.OK
    }

    fun level(): Level {
        val now = SystemClock.uptimeMillis()
        if (readAt == 0L || now - readAt > 30_000L || freeForTest != null) {
            readAt = now
            val free = freeForTest ?: runCatching { StorageUse.freeBytes(Ratings.appContext) / MB }.getOrDefault(-1L)
            lastFreeMb = free
            val was = level
            level = next(was, free)
            if (level != was) Diag.log("storage", "low storage guard: ${was.name} -> ${level.name} ($free MB free)")
        }
        return level
    }

    /** Background growth (the fill lanes) waits. */
    fun low(): Boolean = level() != Level.OK
    /** Also details fetched ahead of a page wait. */
    fun critical(): Boolean = level() == Level.CRITICAL
}
