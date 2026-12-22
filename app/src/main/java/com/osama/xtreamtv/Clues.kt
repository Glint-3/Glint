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

/**
 * The complete packed list with the TV's own clues beside it (src = 0: what this TV learned itself, from its
 * own keys, a Wrong title or a provider's number). The packed list's facts win for a film both know; a film
 * only the TV knows still answers. The library's partial rows (src = 1) are not read: the list has them all.
 */
class CombinedClues(private val packed: PackedClues, private val own: OwnClues = RowOwnClues) : ClueSource {
    interface OwnClues {
        fun poster(file: String): String?; fun names(key: String): List<Harvest.NameHit>; fun minutes(ref: String): Int
        /** All of this TV's own poster rows in one read, or null when there are more than [max] (then one by one). */
        fun allPosters(max: Int): Map<String, String>? = null
    }

    /** The TV's own clue first: it holds the whole poster file, the list only its first 8 letters (6 Dec run: 15 of 15 differences were the list's code naming another film). */
    override fun poster(file: String): String? = own.poster(file) ?: packed.poster(file)

    /** Many at once (the new playlist's matching): the TV's own first, the rest from the list piece by piece. */
    fun posters(files: Collection<String>, progress: ((Float) -> Unit)? = null): Map<String, String?> {
        val out = HashMap<String, String?>(files.size * 2)
        val rest = ArrayList<String>()
        val all = files.distinct()
        // The TV's own rows in one read (emulator 7 Dec: 29,000 single look-ups took 6.9 s, more than the list's pieces),
        // one by one only when there are very many. Progress: own rows the first fifth, then the list's pieces.
        val mine = own.allPosters(300_000)
        for ((i, f) in all.withIndex()) {
            if (progress != null && i % 512 == 0) progress(0.2f * i / all.size)
            val o = if (mine != null) mine[f] else own.poster(f); if (o != null) out[f] = o else rest.add(f)
        }
        out.putAll(packed.posters(rest, progress?.let { p -> { x: Float -> p(0.2f + 0.8f * x) } }))
        return out
    }

    override fun names(key: String): List<Harvest.NameHit> {
        val fromList = packed.names(key)
        val mine = own.names(key)
        if (mine.isEmpty()) return fromList
        val byRef = LinkedHashMap<String, Harvest.NameHit>()
        for (h in fromList) byRef[h.ref] = h
        for (h in mine) {
            val p = byRef[h.ref]
            byRef[h.ref] = if (p == null) h else Harvest.NameHit(p.ref, if (p.year > 0) p.year else h.year, maxOf(p.sure, h.sure), if (p.rating > 0) p.rating else h.rating)
        }
        return byRef.values.toList()
    }

    /** The files the list does not already answer with [ref]. */
    fun notInList(ref: String, files: List<String>): List<String> {
        val said = packed.posters(files)
        return files.filter { said[it] != ref }
    }

    override fun shared(keys: Collection<String>): Set<String> =
        keys.distinct().sortedBy(Format2::group).filter { k -> names(k).map { it.ref }.distinct().size >= 2 }.toSet()

    override fun minutes(ref: String): Int = packed.minutes(ref).takeIf { it > 0 } ?: own.minutes(ref)
}

object RowOwnClues : CombinedClues.OwnClues {
    override fun poster(file: String): String? = Ratings.db.posterClueOwn(file)
    override fun allPosters(max: Int): Map<String, String>? = Ratings.db.posterCluesOwnAll(max)
    override fun names(key: String): List<Harvest.NameHit> = Ratings.db.nameCluesOwn(key)
    override fun minutes(ref: String): Int = Ratings.db.workMinutes(ref)
}

object Clues {
    @Volatile private var checked = false
    /** The source in use; tests set it directly. */
    @Volatile var source: ClueSource = RowClues
        internal set(v) { field = v; checked = true }

    /**
     * The complete packed list is used once a whole list is in (with the TV's own clues beside it). 6 Dec 2026 on the
     * owner's playlist (emulator, build 379): 24,245 of 24,253 films and 5,166 of 5,174 series the same answer as
     * today's rows, none lost, none different, 16 more answered. Off = today's rows always (a test switch).
     */
    @Volatile var packedOn = true

    init { Format2Store.changed = { refresh() } }

    fun refresh() {
        source = if (!packedOn) RowClues else runCatching { Format2Store.clues(Ratings.db.writableDatabase) }.getOrNull()?.let { CombinedClues(it) } ?: RowClues
    }

    private fun src(): ClueSource { if (!checked) refresh(); return source }

    val usingPacked: Boolean get() = src() is CombinedClues

    /**
     * Of a film's poster [files], the ones worth a row of this TV's own: with the complete list in, those it does not
     * already give to that film (22 Dec: every poster of every film read ahead was saved again, 550,009 rows on the
     * owner's TV). Everything when there is no list, or on a failure.
     */
    fun postersToKeep(ref: String, files: List<String>): List<String> {
        val c = src() as? CombinedClues ?: return files
        return runCatching { c.notInList(ref, files) }.getOrDefault(files)
    }

    /** Null on any failure: a title is then simply not decided now. */
    fun poster(file: String): String? = runCatching { src().poster(file) }.getOrNull()
    fun names(key: String): List<Harvest.NameHit> = runCatching { src().names(key) }.getOrDefault(emptyList())
    fun shared(keys: Collection<String>): Set<String> = runCatching { src().shared(keys) }.getOrDefault(emptySet())
    fun minutes(ref: String): Int = runCatching { src().minutes(ref) }.getOrDefault(0)
}
