package com.osama.xtreamtv

/**
 * The title page's season row, as approved on 2026-11-18 (title-page-plan.md): the rules, apart from
 * the screen so they are unit tested.
 * - One card per episode of the season that is out, plus one "Coming" card for the next episode
 *   when TMDB gives its date.
 * - Card rule: an episode with its own picture gets the wide picture card; one without gets the
 *   numbered glass card. A season is drawn in one style: pictures only when most episodes have one.
 * - Marks: watched (dimmed, a tick), started (a Royal line and the time left), "Up next" on the one
 *   after the last watched or started, new (a white dot).
 * - A long season turns a whole set of five at a time, never a card cut at the edge; the counter
 *   says "6 – 10 of 30" (episodes that are out only).
 * - The row opens on the set holding the episode to continue.
 * - Seasons: one season shows a label ("Season 1 · 10 episodes"), no tabs and no panel; more show
 *   tabs ("Season 3": its year is said beside the episodes count, owner 21 Nov: a year on every
 *   tab was noise, and on the shown tab alone it made the row shift), whole tabs only, the last
 *   chip "All 12 seasons" when they do not fit.
 */
object EpisodeRow {

    const val SET = 5

    enum class Style { PICTURES, NUMBERS }
    enum class Mark { NONE, WATCHED, STARTED, UP_NEXT, NEW, COMING }

    /** What the row needs to know about one episode. */
    class In(
        val number: Int,
        val name: String?,
        /** Its own picture (the provider's or TMDB's), or null. */
        val picture: String?,
        val minutes: Int,
        val watched: Boolean,
        /** Minutes left when started and not finished; 0 otherwise. */
        val minutesLeft: Int,
        val isNew: Boolean,
    )

    class Card(val number: Int, val title: String, val picture: String?, val mark: Mark, val line: String?)

    class Row(val style: Style, val cards: List<Card>, val outCount: Int, val focus: Int) {
        /** The set (0-based) that holds the card the row opens on. */
        val firstSet get() = focus / SET
        fun set(index: Int): List<Card> = cards.drop(index * SET).take(SET)
        val sets get() = (cards.size + SET - 1) / SET
        /** "6 – 10 of 30" for a set; null when the whole season fits in one set. */
        fun counter(index: Int): String? {
            if (cards.size <= SET) return null
            val from = index * SET + 1
            val to = minOf((index + 1) * SET, outCount)
            return if (from > outCount) "Coming" else "Episodes $from – $to of $outCount"
        }
    }

    /** A real name, not "Episode 5", "E05", "S01.E05" or "الحلقة 5". */
    private val PLAIN = Regex("(?i)^\\s*(episode|ep|e|الحلقة|حلقة|bölüm|s\\d{1,2}\\s*[.\\- ]?\\s*e)\\s*\\.?\\s*\\d{1,4}\\s*$")

    /** A file name rather than an episode's name: "|FR| Game of Thrones s01e01", "Show.S02E05.720p". */
    private val FILE_LIKE = Regex("""(?i)(^|[^a-z])s\d{1,2}\s*[.\- ]?\s*e\d{1,4}([^a-z0-9]|$)|^\s*[|\[(][a-z]{2,3}[|\])]""")

    private val TAG = Regex("""^\s*[|\[(]?\s*(EN|ENG|FR|FRE|AR|ARA|TR|TUR|DE|GER|IT|ITA|ES|SPA|RU|RUS|PT|POR|NL)\s*[|\])]?\s*[-:|]?\s+""", RegexOption.IGNORE_CASE)
    private val TAGS = mapOf("EN" to "English", "ENG" to "English", "FR" to "French", "FRE" to "French", "AR" to "Arabic", "ARA" to "Arabic",
        "TR" to "Turkish", "TUR" to "Turkish", "DE" to "German", "GER" to "German", "IT" to "Italian", "ITA" to "Italian", "ES" to "Spanish",
        "SPA" to "Spanish", "RU" to "Russian", "RUS" to "Russian", "PT" to "Portuguese", "POR" to "Portuguese", "NL" to "Dutch")

    /** The language an episode's name is tagged with in front ("|FR| Show s01e01": French), or null. */
    fun languageTag(name: String?): String? {
        val n = name ?: return null
        val m = TAG.find(n) ?: return null
        // Only a tag set apart ("|FR|", "[FR]", "FR - ", "FR: "), never a word that starts the name.
        val raw = m.value.trim()
        if (raw.length == m.groupValues[1].length && !Regex("""^\S+\s*[-:]""").containsMatchIn(n)) return null
        return TAGS[m.groupValues[1].uppercase()]
    }

    fun realName(name: String?): String? = name?.trim()?.takeIf { it.isNotEmpty() && !PLAIN.matches(it) && !it.all(Char::isDigit) && !FILE_LIKE.containsMatchIn(it) }

    /**
     * The row for one season. [coming]: the next episode of this season that is not out yet (its
     * number and "Fri 20 Nov"), or null.
     */
    fun build(episodes: List<In>, coming: Pair<Int, String>? = null, comingName: String? = null, comingPicture: String? = null): Row {
        val out = episodes.sortedBy { it.number }
        val style = if (out.isNotEmpty() && out.count { it.picture != null } * 2 > out.size) Style.PICTURES else Style.NUMBERS
        // The episode to continue: a started one; else the one after the last watched; else the first.
        // A started one after the last watched (review 10 Dec: E1 left after 5 minutes and E2 to E8 watched said "Continue E1").
        val lastWatched = out.indexOfLast { it.watched }
        val started = (lastWatched + 1 until out.size).firstOrNull { out[it].minutesLeft > 0 && !out[it].watched } ?: -1
        val upNext = when {
            started >= 0 -> -1
            lastWatched >= 0 && lastWatched + 1 < out.size -> lastWatched + 1
            else -> -1
        }
        val focus = when {
            started >= 0 -> started
            upNext >= 0 -> upNext
            lastWatched == out.size - 1 && out.isNotEmpty() -> out.size - 1
            else -> 0
        }
        val cards = ArrayList<Card>(out.size + 1)
        out.forEachIndexed { i, e ->
            val mark = when {
                i == started -> Mark.STARTED
                e.watched -> Mark.WATCHED
                i == upNext -> Mark.UP_NEXT
                e.isNew -> Mark.NEW
                else -> Mark.NONE
            }
            val line = when (mark) {
                Mark.STARTED -> "${e.minutesLeft} min left"
                Mark.UP_NEXT -> "Up next"
                else -> e.minutes.takeIf { it > 0 }?.let { "$it min" }
            }
            cards.add(Card(e.number, realName(e.name) ?: "Episode ${e.number}", if (style == Style.PICTURES) e.picture else null, mark, line))
        }
        if (coming != null && out.none { it.number == coming.first }) cards.add(Card(coming.first, comingName ?: "Episode ${coming.first}", comingPicture, Mark.COMING, coming.second))
        return Row(style, cards, out.size, focus)
    }

    /** [at], or the first later season not wholly watched when [at] is; all watched: [at]. */
    fun seasonToPlay(at: Int, seasons: List<Int>, watched: (Int) -> Boolean): Int =
        if (!watched(at)) at else seasons.firstOrNull { it > at && !watched(it) } ?: at

    /** The card after the playlist's last episode: its number, its line, and its day when it is still to come (ms; 0 when out). */
    class Next(val number: Int, val line: String, val airAt: Long)

    /**
     * The one dimmed card after the playlist's last episode of a season (owner, 21 Nov): the next
     * episode TMDB lists for it ([tmdb]: number to air date "2026-11-27"). Out already: "Not in
     * playlist yet"; still to come: its day ("Fri 27 Nov"). Null when TMDB lists none after [last].
     */
    fun nextCard(last: Int, tmdb: List<Pair<Int, String?>>, nowMs: Long): Next? {
        val (number, air) = tmdb.filter { it.first > last }.minByOrNull { it.first } ?: return null
        val day = air?.takeIf { it.length >= 10 }?.let { runCatching { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(it) }.getOrNull() }
            ?: return Next(number, "Coming", 0L)
        // Out since the end of its day (a provider adds it some hours later).
        return if (day.time + 86_400_000L <= nowMs) Next(number, "Not in playlist yet", 0L)
        else Next(number, java.text.SimpleDateFormat("EEE d MMM", java.util.Locale.ENGLISH).format(day), day.time)
    }

    /** "New episode Friday" within a week, "New episode 27 Nov" later; null when [airAt] is not ahead. */
    fun statusLine(airAt: Long, nowMs: Long): String? {
        if (airAt <= 0L || airAt + 86_400_000L <= nowMs) return null
        val days = (airAt - nowMs) / 86_400_000.0
        val f = java.text.SimpleDateFormat(if (days < 7) "EEEE" else "d MMM", java.util.Locale.ENGLISH)
        return "New episode " + f.format(java.util.Date(airAt))
    }

    /**
     * A season TMDB has that the playlist does not yet: "Season 2 on now  ·  not in your playlist yet" once it has
     * begun, "Season 2 starts Sunday  ·  not in your playlist yet" before its first episode ([status]: statusLine's words).
     */
    fun notHereYet(season: Int, nextEpisode: Int, status: String?): String {
        val start = status?.removePrefix("New episode ")?.takeIf { nextEpisode <= 1 && it != status }
        return (if (start != null) "Season $season starts $start" else "Season $season on now") + "  ·  not in your playlist yet"
    }

    /** A picture card's title with its number: "9 · Nervous Breakdown"; "Episode 9" stays as it is. */
    fun numbered(number: Int, title: String): String = if (title == "Episode $number") title else "$number  ·  $title"

    /**
     * The main button's words: "Continue S3 · E9", "Play S3 · E10", "Play S1 · E1". The time left is
     * said under the button with its bar (approved picture C, owner 23 Nov: the long words broke).
     */
    fun mainButton(season: Int, row: Row): String {
        val c = row.cards.getOrNull(row.focus) ?: return "Play"
        return when (c.mark) {
            Mark.STARTED -> "Continue S$season · E${c.number}"
            else -> "Play S$season · E${c.number}"
        }
    }

    // ---- Seasons ----

    class SeasonIn(val number: Int, val episodes: Int, val year: Int, val finished: Boolean, val hasNew: Boolean)

    sealed class Seasons {
        /** One season: a label, no tabs, no panel; Left at the first card does nothing. */
        class Label(val text: String) : Seasons()
        /** Tabs, whole ones only; [more] is the last chip ("All 12 seasons") when they do not all fit. Left opens the panel. */
        class Tabs(val tabs: List<Pair<Int, String>>, val more: String?) : Seasons()
    }

    fun tabLabel(s: SeasonIn) = "Season ${s.number}"

    /** The line beside the tabs: the shown season's year, then where you are in it ("2011 · Episodes 1 – 5 of 10"). */
    fun counterLine(year: Int, counter: String) = when {
        year <= 0 -> counter
        counter.isEmpty() -> year.toString()
        else -> "$year  \u00b7  $counter"
    }

    /** The panel's line: "Season 3" and "10 episodes" on the right. */
    fun panelCount(s: SeasonIn) = if (s.episodes == 1) "1 episode" else "${s.episodes} episodes"

    /**
     * [fits]: how many tabs fit whole in the row's width (measured by the screen), counting the
     * "All N seasons" chip as one of them. The tabs shown always include [current].
     */
    fun seasons(all: List<SeasonIn>, current: Int, fits: Int): Seasons {
        val sorted = all.sortedBy { it.number }
        if (sorted.size <= 1) {
            val s = sorted.firstOrNull() ?: return Seasons.Label("Season 1")
            return Seasons.Label("Season ${s.number} · ${panelCount(s)}")
        }
        if (sorted.size <= fits) return Seasons.Tabs(sorted.map { it.number to tabLabel(it) }, null)
        val room = (fits - 1).coerceAtLeast(1)
        // A window of whole tabs around the current season.
        val at = sorted.indexOfFirst { it.number == current }.coerceAtLeast(0)
        val from = (at - room + 1).coerceAtLeast(0).coerceAtMost(sorted.size - room)
        return Seasons.Tabs(sorted.subList(from, from + room).map { it.number to tabLabel(it) }, "All ${sorted.size} seasons")
    }
}
