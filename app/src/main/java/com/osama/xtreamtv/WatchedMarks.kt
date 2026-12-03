package com.osama.xtreamtv

/** The watched marks as sets of keys: many marked at once, and put back exactly as they were (Undo). */
object WatchedMarks {
    /** Which of [keys] were marked before a change. */
    class Before(val keys: Set<String>, val marked: Set<String>)

    fun before(set: Set<String>, keys: Collection<String>) = Before(keys.toSet(), keys.filterTo(HashSet()) { it in set })

    fun mark(set: Set<String>, keys: Collection<String>, watched: Boolean): Set<String> = if (watched) set + keys else set - keys.toSet()

    /** Only the keys changed go back; marks made meanwhile stay. */
    fun back(set: Set<String>, before: Before): Set<String> = (set - before.keys) + before.marked

    /** The key of a saved place in a title ("pos_movie_123", "pos_w:tmdb/movie/603"). */
    fun isPlace(prefKey: String) = prefKey.startsWith("pos_")
}
