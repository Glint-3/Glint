package com.osama.xtreamtv

/**
 * The one place the matching rules read "which film has this name" and "which film has this poster"
 * (6 Dec 2026). Today the answers are rows of the library ([RowClues]); the complete packed name list
 * (plan "the app is the worker") comes in here as another [ClueSource], and nothing else changes:
 * [Harvest.lookup], the pick by running time, the minutes queue and the data check all ask [Clues].
 */
interface ClueSource {
    /** The film one poster file belongs to, or null. */
    fun poster(file: String): String?

    /** Every film a name key ("KIND|folded name") points at, with its year, how sure the name is and its rating. */
    fun names(key: String): List<Harvest.NameHit>

    /** Of these name keys, the ones two or more films have. */
    fun shared(keys: Collection<String>): Set<String>

    /** A film's length in minutes; 0 when unknown. */
    fun minutes(ref: String): Int
}

/** The library's own rows (tables name_clue, poster_clue, works). */
object RowClues : ClueSource {
    override fun poster(file: String): String? = Ratings.db.posterClue(file)
    override fun names(key: String): List<Harvest.NameHit> = Ratings.db.nameClues(key)
    override fun shared(keys: Collection<String>): Set<String> = Ratings.db.sharedNameKeys(keys)
    override fun minutes(ref: String): Int = Ratings.db.workMinutes(ref)
}

object Clues {
    @Volatile var source: ClueSource = RowClues

    /** Null on any failure: a title is then simply not decided now. */
    fun poster(file: String): String? = runCatching { source.poster(file) }.getOrNull()
    fun names(key: String): List<Harvest.NameHit> = runCatching { source.names(key) }.getOrDefault(emptyList())
    fun shared(keys: Collection<String>): Set<String> = runCatching { source.shared(keys) }.getOrDefault(emptySet())
    fun minutes(ref: String): Int = runCatching { source.minutes(ref) }.getOrDefault(0)
}
