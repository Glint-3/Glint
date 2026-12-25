package com.osama.xtreamtv

/**
 * Home's Continue watching row: the rules, apart from the screen so they are unit tested
 * (owner on the TV, 2026-11-21: Game of Thrones twice, no season and episode, no progress line).
 * - One card per work: a series watched from two copies (1080p, 720p French) left two saved entries,
 *   one per copy. The one watched last is the card; the others stay saved, unseen.
 * - A series card says which episode: "S1 · E1  ·  57 min left".
 * - A file that gave no length borrows one the app already knows, for the card only (nothing saved
 *   is changed).
 */
object ContinueRow {

    // ---- One card per work ----

    /**
     * What is known about the work of one saved entry.
     * [kind]: "MOVIE" or "SERIES" (a film and a series are never one work).
     * [tmdb]: the library's TMDB reference ("tmdb/show/1399"), or null when not matched.
     * [group]: the library reference the copies are grouped by on every other screen (what the
     * screens hand to Versions.group: TMDB's, or IMDb's when that is all there is), or null.
     * [name]: the cleaned, folded name; [year]: when the name or the library says it.
     */
    class Work(val kind: String, val tmdb: String?, val group: String?, val name: String, val year: Int?, val updated: Long)

    /**
     * The same film or series? In this order of trust: TMDB's reference when both have one (it
     * alone decides then: a remake with the same name stays apart); else the reference the copies
     * are grouped by, when both have one of the same kind; else the name, and the year when both
     * have one. A name that is empty never joins anything.
     */
    fun same(a: Work, b: Work): Boolean {
        if (a.kind != b.kind) return false
        if (a.tmdb != null && b.tmdb != null) return a.tmdb == b.tmdb
        if (a.group != null && b.group != null && a.group.substringBefore('/') == b.group.substringBefore('/')) return a.group == b.group
        if (a.name.isBlank() || a.name != b.name) return false
        return a.year == null || b.year == null || a.year == b.year
    }

    /**
     * The work of one saved entry: the library's reference of its film or series (the one every other
     * screen groups copies by), an episode's remembered work key, and the cleaned name. [ask] false:
     * by name only (the library is not asked). Used by Home's row and by the player when a video is
     * finished (its other copies' entries go too, review 24 Nov).
     */
    fun workOf(e: WatchEntry, ask: Boolean = true, names: MutableMap<String, Pair<String, Int?>> = HashMap(), byName: Boolean = false): Work {
        val id = e.seriesId ?: e.id
        val ref = ((if (ask && !byName) runCatching { Ratings.refOf(e.type, id) }.getOrNull() else null)
            ?: (if (e.type == ContentType.SERIES) showRef(WorkKeys.of(e.key)) else null))
            ?.takeIf { !it.startsWith("local/") }
        val (name, written) = names.getOrPut(e.title) {
            val (clean, year) = Versions.cleaned(e.title, null)
            TextRules.fold(clean) to year
        }
        val year = written ?: if (byName) null else runCatching { Ratings.knownYear(e.type, id) }.getOrNull()
        return Work(e.type.name, ref?.takeIf { it.startsWith("tmdb/") }, ref, name, year, e.updated)
    }

    /** One card: the entry shown, and the older entries of the same work behind it. */
    class Card<T>(val shown: T, val hidden: List<T>)

    /**
     * One card per work, the entry watched last in front, the cards in the order they were watched
     * (the newest first). Entries watched at the same moment keep the order they came in.
     */
    fun <T> onePerWork(entries: List<T>, workOf: (T) -> Work): List<Card<T>> {
        val works = entries.map { it to workOf(it) }.sortedByDescending { it.second.updated }
        val kept = ArrayList<Pair<T, Work>>()
        val behind = ArrayList<ArrayList<T>>()
        for ((entry, work) in works) {
            val at = kept.indexOfFirst { same(it.second, work) }
            if (at >= 0) behind[at].add(entry) else { kept.add(entry to work); behind.add(ArrayList()) }
        }
        return kept.mapIndexed { i, k -> Card(k.first, behind[i]) }
    }

    // ---- Which episode ----

    class Place(val season: Int, val episode: Int)

    // "S1 E1  Winter Is Coming", "S01E05", "S01.E05", "|FR| Show s01e01", "Season 2 Episode 3".
    private val SEASON_EPISODE = Regex("""(?i)(?<![a-z0-9])s(?:eason)?\s*(\d{1,2})\s*[.\-_x·:, ]{0,3}\s*e(?:p(?:isode)?)?\s*\.?\s*(\d{1,4})(?![0-9])""")
    // "S1 E?  Pilot": the provider gave no episode number.
    private val SEASON_ONLY = Regex("""(?i)^\s*s(\d{1,2})\s+e\?""")
    // "E05 The Kingsroad": a name that carries only its episode number.
    private val EPISODE_ONLY = Regex("""(?i)(?<![a-z0-9])e(?:p(?:isode)?)?\s*\.?\s*(\d{1,4})(?![a-z0-9])""")
    // The episode's work key (WorkKeys): "w:tmdb/show/1399:s2:e6".
    private val WORK_KEY = Regex("""^w:(.+):s(\d{1,3}):e(\d{1,4})$""")

    /** The show's reference inside an episode's work key ("tmdb/show/1399"), or null. */
    fun showRef(workKey: String?): String? = workKey?.let { WORK_KEY.find(it) }?.groupValues?.get(1)

    /**
     * The season and episode of a saved entry: read from its line ([subtitle], as the pages write
     * it), else from the episode's work key; null when neither says both numbers.
     */
    fun place(subtitle: String?, workKey: String?): Place? {
        subtitle?.let { SEASON_EPISODE.find(it) }?.let { m ->
            val s = m.groupValues[1].toIntOrNull()
            val e = m.groupValues[2].toIntOrNull()
            if (s != null && e != null) return Place(s, e)
        }
        workKey?.let { WORK_KEY.find(it) }?.let { m ->
            val s = m.groupValues[2].toIntOrNull()
            val e = m.groupValues[3].toIntOrNull()
            if (s != null && e != null) return Place(s, e)
        }
        return null
    }

    /**
     * "S1 · E1" for a card. Only ever the numbers: the line itself can be a file's name
     * ("|FR| Game of Thrones s01e01"), which is never shown. "S1" when the provider gave no episode
     * number, "E5" when the name carries only that; null when nothing is known (the card then shows
     * the time alone, as before).
     */
    fun episodeShort(subtitle: String?, workKey: String?): String? {
        place(subtitle, workKey)?.let { return "S${it.season} · E${it.episode}" }
        val line = subtitle ?: return null
        SEASON_ONLY.find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { return "S$it" }
        EPISODE_ONLY.find(line)?.groupValues?.get(1)?.toIntOrNull()?.let { return "E$it" }
        return null
    }

    /**
     * The card's one line: "S1 · E1  ·  57 min left", "S1 · E2  ·  Next", "S1 · E1  ·  4:48" when the
     * length is not known; a film's line ([short] null) stays as it was.
     */
    fun line(short: String?, progress: String): String =
        if (short == null) progress else "$short  ·  ${progress.removePrefix("▶ ")}"

    /**
     * The same line in the forms a narrow card can take, the fullest first: the card shows the
     * first that fits whole (never a word cut by "…"): "S1 · E1  ·  57 min left", then with single
     * spaces, then the episode alone (the line on the poster still shows how far in).
     */
    fun shorter(line: String): List<String> {
        val at = line.indexOf("  ·  ")
        if (at <= 0) return listOf(line)
        val short = line.substring(0, at)
        return listOf(line, "$short · ${line.substring(at + 5)}", short)
    }

    // ---- A length for a file that gave none ----

    /** The provider's "01:02:03" or "57:10" as milliseconds; 0 when it says nothing usable. */
    fun lengthMs(text: String?): Long {
        val parts = text?.trim()?.split(':')?.map { it.trim().toLongOrNull() ?: return 0L } ?: return 0L
        val seconds = when (parts.size) {
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            2 -> parts[0] * 60 + parts[1]
            else -> 0L
        }
        return if (seconds > 0) seconds * 1000 else 0L
    }

    /**
     * The length the card counts with. The file's own ([saved]) when it gave one. Else [known], a
     * length from elsewhere (the library's runtime, the provider's own), but only for something
     * started and only when it is longer than what was watched: a queued next episode stays "Next",
     * and a runtime shorter than the place reached is plainly another cut, so it is not used.
     * 0: not known (no line on the poster, as before).
     */
    fun lengthToShow(position: Long, saved: Long, known: Long): Long = when {
        saved > 0 -> saved
        position > 0 && known > position -> known
        else -> 0L
    }
}
