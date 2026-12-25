package com.osama.xtreamtv

import android.content.Context

/**
 * Foundations fd14: the data check. Counts what is wrong in the library (titles with no match, no
 * poster, no year, suspected duplicates, ...), so surprises are found by a test and not by the owner.
 * What each number means: DATA-CHECK.md.
 *
 * Two halves:
 * - [count] is plain counting over plain [Row]s: no Android, no database (unit tested, DataCheckTest).
 * - [collect] reads the lists and the library on the TV and makes the rows. Never on the screen's
 *   thread: the playlist can hold 27,000 titles.
 *
 * Reached three ways: the "Data check" block of the diagnostics report ([diagSection]), the test
 * app's broadcast ([listenForTests]) and scripts/uitest/glint_data_check.py, which sends it.
 */
object DataCheck {

    /** A picture the art rules keep (backdrop, logo): there, TMDB said there is none, or not asked yet. */
    enum class Pic { HAS, NONE, NOT_ASKED }

    /** How a title is matched: to a TMDB number, to something else (IMDb only), or not at all. */
    enum class Match { TMDB, OTHER, NONE }

    /** One provider title, as the counting needs it. [episodesRead] is null for movies. */
    class Row(
        val kind: String,
        val name: String,
        val work: String,
        /** The cleaned, folded name (with a season mark when the provider lists seasons apart), no year. */
        val folded: String,
        val year: Int?,
        val match: Match,
        val poster: Boolean,
        val backdrop: Pic,
        val logo: Pic,
        val score: Boolean,
        val episodesRead: Boolean? = null,
    )

    class Problem(val key: String, val label: String, val count: Int, val examples: List<String>, val notAsked: Int = -1)

    class Kind(
        val kind: String,
        val titles: Int,
        val works: Int,
        val tmdb: Int,
        val otherMatch: Int,
        val unmatched: Int,
        val multiCopyWorks: Int,
        /** The works with the most copies: an example name and how many copies. */
        val largest: List<Pair<String, Int>>,
        val problems: List<Problem>,
    ) {
        fun problem(key: String) = problems.firstOrNull { it.key == key }
    }

    class Report(
        val kinds: List<Kind>,
        val serversKnown: Int,
        val serversFailing: Int,
        val scoresOn: Boolean,
        var ms: Long = 0,
    ) {
        fun kind(k: String) = kinds.firstOrNull { it.kind == k }

        /** One line for the log (tag GlintData). */
        fun summaryLine(): String = kinds.joinToString(" · ") { k ->
            "${k.kind} ${k.titles} titles ${k.works} works, " + k.problems.filter { it.count > 0 }.joinToString(", ") { "${it.key} ${it.count}" }.ifEmpty { "nothing wrong" }
        } + " · picture servers failing $serversFailing of $serversKnown · ${ms} ms"

        /** The block for the diagnostics report: stable names ("  movies no poster: 12") so reports compare. */
        fun toText(names: Boolean): String {
            val out = StringBuilder("Data check (took ${"%.1f".format(java.util.Locale.US, ms / 1000.0)} s · scores ${if (scoresOn) "on" else "off"})\n")
            fun line(name: String, value: Any) { out.append("  $name: $value\n") }
            fun eg(list: List<String>) = if (!names || list.isEmpty()) "" else " · e.g. " + list.joinToString(", ") { "\"$it\"" }
            for (k in kinds) {
                line("${k.kind} titles", k.titles)
                line("${k.kind} works", k.works)
                line("${k.kind} matched to TMDB", k.tmdb)
                line("${k.kind} matched another way", k.otherMatch)
                line("${k.kind} works with more than one copy", "${k.multiCopyWorks}" +
                    if (names && k.largest.isNotEmpty()) " · largest: " + k.largest.joinToString(", ") { "\"${it.first}\" ${it.second}" } else "")
                for (p in k.problems) {
                    line("${k.kind} ${p.label}", "${p.count}" + (if (p.notAsked >= 0) " (${p.notAsked} not asked yet)" else "") + eg(p.examples))
                }
            }
            line("picture servers failing", "$serversFailing of $serversKnown remembered")
            return out.append("\n").toString()
        }

        /** The same as JSON, written by hand (org.json is not there in the unit tests). */
        fun toJson(): String {
            val sb = StringBuilder("{")
            sb.append("\"ms\":").append(ms).append(",\"scores_on\":").append(scoresOn)
            sb.append(",\"picture_servers_known\":").append(serversKnown).append(",\"picture_servers_failing\":").append(serversFailing)
            for (k in kinds) {
                sb.append(",").append(q(k.kind)).append(":{")
                sb.append("\"titles\":").append(k.titles).append(",\"works\":").append(k.works)
                sb.append(",\"tmdb\":").append(k.tmdb).append(",\"other_match\":").append(k.otherMatch)
                sb.append(",\"multi_copy_works\":").append(k.multiCopyWorks)
                sb.append(",\"largest\":[").append(k.largest.joinToString(",") { "{\"name\":${q(it.first)},\"copies\":${it.second}}" }).append("]")
                sb.append(",\"problems\":{")
                sb.append(k.problems.joinToString(",") { p ->
                    q(p.key) + ":{\"count\":${p.count}" + (if (p.notAsked >= 0) ",\"not_asked\":${p.notAsked}" else "") +
                        ",\"examples\":[" + p.examples.joinToString(",") { q(it) } + "]}"
                })
                sb.append("}}")
            }
            return sb.append("}").toString()
        }
    }

    internal fun q(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c == '\n' -> sb.append("\\n")
            c == '\r' -> sb.append("\\r")
            c == '\t' -> sb.append("\\t")
            c < ' ' -> sb.append("\\u%04x".format(c.code))
            else -> sb.append(c)
        }
        return sb.append('"').toString()
    }

    const val EXAMPLES = 5

    // ---- The counting (pure) ----

    /** Counts over the rows of each kind, in the order the kinds first appear. */
    fun count(rows: List<Row>, serversKnown: Int = 0, serversFailing: Int = 0, scoresOn: Boolean = true): Report {
        val kinds = rows.map { it.kind }.distinct().map { k -> countKind(k, rows.filter { it.kind == k }) }
        return Report(kinds, serversKnown, serversFailing, scoresOn)
    }

    private fun countKind(kind: String, rows: List<Row>): Kind {
        val byWork = LinkedHashMap<String, MutableList<Row>>()
        for (r in rows) byWork.getOrPut(r.work) { ArrayList(1) }.add(r)
        val multi = byWork.values.filter { it.size > 1 }
        val largest = multi.sortedWith(compareByDescending<List<Row>> { it.size }.thenBy { it.first().name }).take(EXAMPLES).map { it.first().name to it.size }

        fun problem(key: String, label: String, test: (Row) -> Boolean): Problem {
            val hit = rows.filter(test)
            return Problem(key, label, hit.size, hit.take(EXAMPLES).map { it.name })
        }
        fun picture(key: String, label: String, get: (Row) -> Pic): Problem {
            val hit = rows.filter { get(it) != Pic.HAS }
            return Problem(key, label, hit.size, hit.filter { get(it) == Pic.NONE }.ifEmpty { hit }.take(EXAMPLES).map { it.name },
                notAsked = hit.count { get(it) == Pic.NOT_ASKED })
        }

        val problems = ArrayList<Problem>()
        problems += problem("unmatched", "not matched") { it.match == Match.NONE }
        problems += duplicates(byWork)
        problems += problem("no_poster", "no poster after the whole chain") { !it.poster }
        problems += picture("no_backdrop", "no backdrop") { it.backdrop }
        problems += picture("no_logo", "no logo") { it.logo }
        problems += problem("no_score", "no score") { !it.score }
        problems += problem("no_year", "no year") { it.year == null }
        if (rows.any { it.episodesRead != null }) {
            // One line per series work, not per copy: a series with episodes read in any copy is read.
            val unread = byWork.values.filter { copies -> copies.none { it.episodesRead == true } }
            problems += Problem("no_episodes", "with no episodes read yet", unread.size, unread.take(EXAMPLES).map { it.first().name })
        }
        return Kind(
            kind, rows.size, byWork.size,
            tmdb = rows.count { it.match == Match.TMDB },
            otherMatch = rows.count { it.match == Match.OTHER },
            unmatched = rows.count { it.match == Match.NONE },
            multiCopyWorks = multi.size, largest = largest, problems = problems,
        )
    }

    /**
     * Two works that are probably one: their folded names are equal and their years equal or one
     * apart (or both unknown). The one rule (Works) keeps them apart, so a match or a year differs.
     * The count is of works caught in such a pair; the examples show the pairs.
     */
    private fun duplicates(byWork: Map<String, List<Row>>): Problem {
        class W(val key: String, val name: String, val folded: String, val year: Int?)
        val works = byWork.map { (k, copies) ->
            val first = copies.first()
            W(k, first.name, first.folded, copies.firstNotNullOfOrNull { it.year })
        }.filter { it.folded.isNotBlank() }
        val involved = LinkedHashSet<String>()
        val examples = ArrayList<String>()
        val twoMatches = HashSet<String>()
        val twoMatchExamples = ArrayList<String>()
        for (group in works.groupBy { it.folded }.values) {
            if (group.size < 2) continue
            val g = group.take(50)
            for (i in g.indices) for (j in i + 1 until g.size) {
                val a = g[i]; val b = g[j]
                val ya = a.year; val yb = b.year
                val close = if (ya == null || yb == null) ya == yb else kotlin.math.abs(ya - yb) <= 1
                if (!close) continue
                involved += a.key; involved += b.key
                val matchedA = !a.key.startsWith("name:"); val matchedB = !b.key.startsWith("name:")
                if (matchedA && matchedB) { twoMatches += a.key + "|" + b.key; if (twoMatchExamples.size < EXAMPLES) twoMatchExamples += "${a.name} (${a.year ?: "?"}) [${a.key}] / ${b.name} (${b.year ?: "?"}) [${b.key}]" }
                // With each work's key, so a wrong match can be told from two copies the provider numbered apart.
                if (examples.size < EXAMPLES) examples += "${a.name} (${a.year ?: "?"}) [${a.key}] / ${b.name} (${b.year ?: "?"}) [${b.key}]"
            }
        }
        // Two different matches for one name and year (a wrong match, or two films) come first in the examples.
        val pairs = examples.partition { !it.contains("[name:") }
        if (BuildConfig.GLINT_TEST) runCatching { android.util.Log.i("GlintData", "duplicates: ${twoMatches.size} with two different matches, ${involved.size} works in all") }
        return Problem("duplicates", "suspected duplicate works", involved.size, (twoMatchExamples + pairs.first + pairs.second).distinct().take(EXAMPLES))
    }

    // ---- On the TV ----

    /** The parts of a work's name key: "name:MOVIE:<folded name>[|sN]|<year>". */
    internal fun splitNameKey(key: String): Pair<String, Int?> {
        val body = key.removePrefix("name:").substringAfter(':')
        val year = body.substringAfterLast('|', "").toIntOrNull()
        return body.substringBeforeLast('|') to year
    }

    private fun host(url: String) = runCatching { java.net.URI(url).host }.getOrNull()

    /**
     * Reads everything and counts. Off the screen's thread only (it walks every title and reads the
     * library). Answers with the time it took.
     */
    fun collect(context: Context, movies: List<StreamItem>, series: List<StreamItem>): Report {
        check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) { "DataCheck.collect on the screen's thread" }
        val started = android.os.SystemClock.elapsedRealtime()
        val pl = Prefs(context).activeId
        val taste = pl?.let { runCatching { Taste.refs(it) }.getOrNull() }
        val art = runCatching { Ratings.db.allArt(GlintArt.RULES) }.getOrDefault(emptyMap())
        val bad = runCatching { Ratings.db.badHosts() }.getOrDefault(emptySet())
        val db = runCatching { Ratings.db.readableDatabase }.getOrNull()
        var known = 0
        var failing = 0
        val withEpisodes = HashSet<String>()
        runCatching {
            db?.rawQuery("SELECT COUNT(*), SUM(CASE WHEN fails > 0 AND last_fail > last_ok THEN 1 ELSE 0 END) FROM picture_health", null)?.use { c ->
                if (c.moveToFirst()) { known = c.getInt(0); failing = c.getInt(1) }
            }
            if (pl != null) db?.rawQuery("SELECT DISTINCT series FROM episodes WHERE pl = ?", arrayOf(pl))?.use { c ->
                while (c.moveToNext()) withEpisodes.add(c.getString(0))
            }
        }
        val rows = ArrayList<Row>(movies.size + series.size)
        for ((kindName, list) in listOf("movies" to movies, "series" to series)) {
            val ix = Works.index(list, taste)
            for (item in list) {
                val id = item.ratingId ?: item.id
                val ref = Taste.refOf(taste, item) ?: Ratings.refOf(item.type, id)
                val match = when {
                    ref == null || ref.startsWith("local/") -> Match.NONE
                    ref.startsWith("tmdb/") -> Match.TMDB
                    else -> Match.OTHER
                }
                val (folded, written) = splitNameKey(Works.nameKey(item))
                val year = written ?: Ratings.knownYear(item.type, id)
                val artRow = ref?.takeIf { it.startsWith("tmdb/") }?.let { art[it] ?: art["$it|ar"] }
                fun pic(value: String?) = when { artRow == null -> Pic.NOT_ASKED; value != null -> Pic.HAS; else -> Pic.NONE }
                // The poster chain as Posters.load walks it: the shown poster, the saved one, the
                // provider's, TMDB's; a picture server remembered as failing does not count.
                val tries = listOfNotNull(Ratings.shownPoster(item), Ratings.posterFor(item), item.image?.takeIf { it.isNotBlank() }, Tmdb.cardPosterUrl(artRow?.poster))
                val poster = tries.any { url -> host(url)?.let { it !in bad } ?: false }
                rows += Row(
                    kind = kindName, name = item.name, work = ix.key(item), folded = folded, year = year, match = match,
                    poster = poster, backdrop = pic(artRow?.backdrop), logo = pic(artRow?.logo),
                    score = Ratings.known(item.type, id) != null,
                    episodesRead = if (item.type == ContentType.SERIES) item.id in withEpisodes else null,
                )
            }
        }
        return count(rows, known, failing, Ratings.hasKey && Ratings.enabled).also { it.ms = android.os.SystemClock.elapsedRealtime() - started }
    }

    @Volatile private var last: Report? = null
    @Volatile private var lastAt = 0L

    /**
     * The "Data check" block of the diagnostics report. Uses the lists already read in this run (it
     * never downloads a playlist for a report); counted again when the last count is over 5 minutes old.
     */
    fun diagSection(context: Context, names: Boolean): String = runCatching {
        val movies = Session.streamCache["${ContentType.MOVIE.name}:__all__"]
        val series = Session.streamCache["${ContentType.SERIES.name}:__all__"]
        val now = System.currentTimeMillis()
        if (movies != null && series != null && (last == null || now - lastAt > 5 * 60_000L)) {
            last = collect(context, movies, series); lastAt = now
        }
        last?.toText(names) ?: "Data check: not run (the movie and series lists are not read yet in this run)\n\n"
    }.getOrElse { "Data check: failed (${it.javaClass.simpleName})\n\n" }

    const val TEST_ACTION = "com.osama.xtreamtv.glinttest.DATACHECK"
    const val TEST_FILE = "data_check.json"

    /**
     * Glint test builds only:
     *   adb shell am broadcast -a com.osama.xtreamtv.glinttest.DATACHECK
     * reads both lists (from the saved copies when there are), counts, writes the report as JSON to
     * files/data_check.json (and the app's external files folder, for builds run-as can't open) and
     * logs one line under GlintData: "done <summary>" or "failed <why>".
     */
    fun listenForTests(app: android.app.Application) {
        if (!BuildConfig.GLINT_TEST) return
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                Thread({
                    try {
                        val api = Session.api(app) ?: throw IllegalStateException("no playlist")
                        val (movies, series) = kotlinx.coroutines.runBlocking { Session.all(api, ContentType.MOVIE) to Session.all(api, ContentType.SERIES) }
                        val report = collect(app, movies, series)
                        last = report; lastAt = System.currentTimeMillis()
                        val json = report.toJson()
                        java.io.File(app.filesDir, TEST_FILE).writeText(json)
                        runCatching { app.getExternalFilesDir(null)?.let { java.io.File(it, TEST_FILE).writeText(json) } }
                        // Where the library fill stands (counts only), before "done" so a reader of "done" has it.
                        // The library's own size (one library for all playlists: it must stay small enough for a weak TV).
                        val size = runCatching {
                            val f = app.getDatabasePath("titles.db")
                            val mb = (f.length() + java.io.File(f.path + "-wal").length()) / 1_048_576
                            val c = Ratings.db.clueCounts()
                            " · library $mb MB on disk, ${c[0]} poster clues, ${c[1]} names"
                        }.getOrDefault("")
                        android.util.Log.i("GlintData", "fill ${RatingsFill.summaryLine() ?: "not started since the app started"}$size")
                        android.util.Log.i("GlintData", "done ${report.summaryLine()}")
                    } catch (e: Exception) {
                        android.util.Log.w("GlintData", "failed ${e.javaClass.simpleName}")
                    }
                }, "data-check").start()
            }
        }
        val filter = android.content.IntentFilter(TEST_ACTION)
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED) else app.registerReceiver(receiver, filter)
        val names = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) { Thread({ sampleOriginalNames(app) }, "data-names").start() }
        }
        val pages = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) { Thread({ samplePages(app) }, "data-pages").start() }
        }
        val fields = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) { Thread({ providerFields(app) }, "data-fields").start() }
        }
        val ff = android.content.IntentFilter("com.osama.xtreamtv.glinttest.FIELDS")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(fields, ff, Context.RECEIVER_EXPORTED) else app.registerReceiver(fields, ff)
        // Glint test builds only: what the provider's details and the files themselves say about copies.
        val copies = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                val details = i.getIntExtra("details", 200); val files = i.getIntExtra("files", 0)
                Thread({ sampleCopies(app, details, files) }, "data-copies").start()
            }
        }
        val cf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.COPIES")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(copies, cf, Context.RECEIVER_EXPORTED) else app.registerReceiver(copies, cf)
        // Glint test builds only: how many titles have one score and not the other, and one title looked at closely.
        val scores = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                val name = i.getStringExtra("name"); val again = i.getIntExtra("again", 0); val recent = i.getBooleanExtra("recent", false)
                Thread({ sampleScores(app, name, again, recent) }, "data-scores").start()
            }
        }
        val sf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.SCORES")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(scores, sf, Context.RECEIVER_EXPORTED) else app.registerReceiver(scores, sf)
        // Glint test builds only: can a file's size and length tell its quality without opening it.
        val sizes = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                val n = i.getIntExtra("n", 40)
                Thread({ sampleSizes(app, n) }, "data-sizes").start()
            }
        }
        val zf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.SIZES")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(sizes, zf, Context.RECEIVER_EXPORTED) else app.registerReceiver(sizes, zf)
        // Glint test builds only: does a category tell its titles' quality and sound (from what is already known, no network).
        val habits = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) { Thread({ sampleHabits(app) }, "data-habits").start() }
        }
        val hf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.HABITS")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(habits, hf, Context.RECEIVER_EXPORTED) else app.registerReceiver(habits, hf)
        // Glint test builds only: what the playlist's category names say about sound, in counts.
        val cats = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) { Thread({ sampleCategories(app) }, "data-cats").start() }
        }
        val kf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.CATS")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(cats, kf, Context.RECEIVER_EXPORTED) else app.registerReceiver(cats, kf)
        // Glint test builds only: the last crashes the app itself recorded, to the log.
        val crashes = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) { Diag.crashesForTests() }
        }
        val xf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.CRASHES")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(crashes, xf, Context.RECEIVER_EXPORTED) else app.registerReceiver(crashes, xf)
        // Glint test builds only: what is in the app's memory, written to the app's own outside folder
        // (files/glint.hprof) to be counted by class on the computer (scripts/heap_count.py). The file
        // holds everything in memory, names and logins too: it never leaves the computer and is removed after.
        val heap = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                Thread({
                    runCatching {
                        val out = java.io.File(app.getExternalFilesDir(null), "glint.hprof")
                        out.delete(); System.gc(); Thread.sleep(500); System.gc()
                        android.os.Debug.dumpHprofData(out.path)
                        android.util.Log.i("GlintData", "heap done ${out.length() / (1024 * 1024)} MB")
                    }.onFailure { android.util.Log.w("GlintData", "heap failed ${it.javaClass.simpleName}") }
                }, "heap-test").start()
            }
        }
        val hpf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.HEAP")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(heap, hpf, Context.RECEIVER_EXPORTED) else app.registerReceiver(heap, hpf)
        // Glint test builds only: the problem report's summary block, to the log (counts only).
        val sum = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) { Diag.summaryForTests() }
        }
        val smf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.REPORTSUM")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(sum, smf, Context.RECEIVER_EXPORTED) else app.registerReceiver(sum, smf)
        // Glint test builds only: does the provider give each copy of a series its episodes, asked several times.
        val eps = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) { val name = i.getStringExtra("name") ?: return; Thread({ sampleEpisodes(app, name) }, "data-episodes").start() }
        }
        // NEWEP: --es name 'Chernobyl' --ei season 1 --ei num 3 (or --ez clear true): one new episode, to see the rows.
        val newEp = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                android.util.Log.i("GlintData", "new episodes for tests: asked")
                Thread({ Session.api(app)?.let { NewEpisodes.forTests(app, it, i.getStringExtra("name") ?: "", i.getIntExtra("season", 1), i.getIntExtra("num", 1), i.getBooleanExtra("clear", false)) } }, "data-newep").start()
            }
        }
        // Glint test builds only: one name's copies in this playlist beside what the library saved,
        // and how many the other playlists hold for the same work (owner 23 Nov: are they mixed?).
        val versionsCheck = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                val name = i.getStringExtra("name") ?: return
                Thread({ runCatching { versionsReport(app, name) }.onFailure { android.util.Log.i("GlintData", "versions: failed ${it.javaClass.simpleName}") } }, "data-versions").start()
            }
        }
        // Glint test builds only: open one title's page straight away, without going through Search
        // (owner, 23 Nov: each check spent 10-15 s typing in Search). One check still goes through Search.
        val openTitle = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                val name = i.getStringExtra("name") ?: return
                val type = if (i.getStringExtra("kind") == "series") ContentType.SERIES else ContentType.MOVIE
                val nth = i.getIntExtra("nth", 0)
                Thread({
                    val api = Session.api(app) ?: return@Thread
                    val all = runCatching { kotlinx.coroutines.runBlocking { Session.all(api, type) } }.getOrDefault(emptyList())
                    // Letters and digits only: "Dexter: Resurrection" and "Dexter - Resurrection" are one name.
                    fun plain(t: String) = t.lowercase().filter { it.isLetterOrDigit() }
                    val want = plain(name)
                    fun shown(s: StreamItem) = runCatching { Versions.shownName(s) }.getOrDefault(s.name)
                    val exact = all.filter { plain(shown(it)) == want }
                    val pick = (exact.ifEmpty { all.filter { plain(Versions.clean(it.name)) == want } }).getOrNull(nth)
                    if (pick == null) { android.util.Log.i("GlintData", "open title: '$name' not found"); return@Thread }
                    android.util.Log.i("GlintData", "open title: '$name' id ${pick.id} (${exact.size} cards with that name)")
                    app.startActivity(TitleActivity.intent(app, pick).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }, "data-open-title").start()
            }
        }
        // Glint test builds only: make the open player read its video as frozen, to see pe6 reconnect.
        val stuck = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                val on = PlayerActivity.testStuck()
                android.util.Log.i("GlintData", "stuck test: ${if (on) "on" else "no player open"}")
            }
        }
        val stf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.STUCKTEST")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(stuck, stf, Context.RECEIVER_EXPORTED) else app.registerReceiver(stuck, stf)
        // Glint test builds only: which decoder the player prefers (0 the device's chip, 1 software), to compare.
        val decoder = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                Prefs(app).decoderMode = i.getIntExtra("mode", 0)
                android.util.Log.i("GlintData", "decoder mode: ${Prefs(app).decoderMode}")
            }
        }
        val df = android.content.IntentFilter("com.osama.xtreamtv.glinttest.DECODER")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(decoder, df, Context.RECEIVER_EXPORTED) else app.registerReceiver(decoder, df)
        val otf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.OPENTITLE")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(openTitle, otf, Context.RECEIVER_EXPORTED) else app.registerReceiver(openTitle, otf)
        // Glint test builds only: open the Movies page, the Series page or Search at once (--es kind movies|series|search);
        // with --ez forget true their saved pages are deleted first, to time a first opening.
        val openPage = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                if (i.getBooleanExtra("forget", false)) Prefs(app).activeId?.let { PageSnapshot.forget(app, it) }
                val to = when (i.getStringExtra("kind")) {
                    "movies" -> CatalogActivity.intent(app, ContentType.MOVIE)
                    "series" -> CatalogActivity.intent(app, ContentType.SERIES)
                    "search" -> android.content.Intent(app, SearchActivity::class.java)
                    else -> return
                }
                app.startActivity(to.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        val opf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.OPENPAGE")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(openPage, opf, Context.RECEIVER_EXPORTED) else app.registerReceiver(openPage, opf)
        val vf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.VERSIONS")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(versionsCheck, vf, Context.RECEIVER_EXPORTED) else app.registerReceiver(versionsCheck, vf)
        val newEpFilter = android.content.IntentFilter("com.osama.xtreamtv.glinttest.NEWEP")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(newEp, newEpFilter, Context.RECEIVER_EXPORTED) else app.registerReceiver(newEp, newEpFilter)
        val ef = android.content.IntentFilter("com.osama.xtreamtv.glinttest.EPISODES")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(eps, ef, Context.RECEIVER_EXPORTED) else app.registerReceiver(eps, ef)
        val pf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.PAGES")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(pages, pf, Context.RECEIVER_EXPORTED) else app.registerReceiver(pages, pf)
        // Glint test builds only: "Fill at full speed" switched on without walking Settings.
        val fast = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                Ratings.fillFast = true
                RatingsFill.burst = i.getIntExtra("burst", 0)
                android.util.Log.i("GlintData", "fill at full speed: on" + if (RatingsFill.burst > 0) ", burst ${RatingsFill.burst}" else "")
            }
        }
        val fastFilter = android.content.IntentFilter("com.osama.xtreamtv.glinttest.FILLFAST")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(fast, fastFilter, Context.RECEIVER_EXPORTED) else app.registerReceiver(fast, fastFilter)
        // Glint test builds only: a library backup file (no personal data) into the app's own files, to be copied off the TV.
        val lib = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                Thread({
                    try {
                        val out = java.io.File(app.getExternalFilesDir(null), "library-backup.glintlib")
                        Library.writePacked(app, out)
                        android.util.Log.i("GlintData", "library backup done ${out.length()} bytes")
                    } catch (e: Exception) {
                        android.util.Log.w("GlintData", "library backup failed ${e.javaClass.simpleName}")
                    }
                }, "data-library").start()
            }
        }
        val libFilter = android.content.IntentFilter("com.osama.xtreamtv.glinttest.LIBBACKUP")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(lib, libFilter, Context.RECEIVER_EXPORTED) else app.registerReceiver(lib, libFilter)
        val overlap = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) { Thread({ sampleOverlap(app) }, "data-overlap").start() }
        }
        val lists = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) { Thread({ sampleLists(app) }, "data-lists").start() }
        }
        val unknown = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) { Thread({ sampleUnknown(app) }, "data-unknown").start() }
        }
        val uf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.UNKNOWN")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(unknown, uf, Context.RECEIVER_EXPORTED) else app.registerReceiver(unknown, uf)
        val bench = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) { Thread({ exportForBench(app) }, "data-bench").start() }
        }
        val bf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.BENCH")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(bench, bf, Context.RECEIVER_EXPORTED) else app.registerReceiver(bench, bf)
        // Glint test builds only: a library file put into the app's own files is taken in (as Restore does).
        val take = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                Thread({
                    try {
                        val f = java.io.File(app.getExternalFilesDir(null), "library-to-add.glintlib")
                        val before = Ratings.db.clueCounts()
                        val started = android.os.SystemClock.elapsedRealtime()
                        Library.import(app, f, { _, _ -> }, { false })
                        val after = Ratings.db.clueCounts()
                        f.delete()
                        android.util.Log.i("GlintData", "library added in ${(android.os.SystemClock.elapsedRealtime() - started) / 1000} s: poster clues ${before[0]} -> ${after[0]}, names ${before[1]} -> ${after[1]}")
                    } catch (e: Exception) {
                        android.util.Log.w("GlintData", "library add failed ${e.javaClass.simpleName}: ${e.message?.take(80)}")
                    }
                }, "data-library-add").start()
            }
        }
        // Glint test builds only: Backup and Restore proven on the TV without changing anything (fd25).
        val backupCheck = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) { Thread({ backupRoundTrip(app) }, "data-backup").start() }
        }
        val bkf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.BACKUPCHECK")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(backupCheck, bkf, Context.RECEIVER_EXPORTED) else app.registerReceiver(backupCheck, bkf)
        val tf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.LIBADD")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(take, tf, Context.RECEIVER_EXPORTED) else app.registerReceiver(take, tf)
        val lf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.LISTS")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(lists, lf, Context.RECEIVER_EXPORTED) else app.registerReceiver(lists, lf)
        val of = android.content.IntentFilter("com.osama.xtreamtv.glinttest.OVERLAP")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(overlap, of, Context.RECEIVER_EXPORTED) else app.registerReceiver(overlap, of)
        val posters = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) { Thread({ samplePosters(app) }, "data-posters").start() }
        }
        val pf2 = android.content.IntentFilter("com.osama.xtreamtv.glinttest.POSTERS")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(posters, pf2, Context.RECEIVER_EXPORTED) else app.registerReceiver(posters, pf2)
        val nf = android.content.IntentFilter("com.osama.xtreamtv.glinttest.ONAMES")
        if (android.os.Build.VERSION.SDK_INT >= 33) app.registerReceiver(names, nf, Context.RECEIVER_EXPORTED) else app.registerReceiver(names, nf)
    }

    /** For the provider field report: how often each field is filled, with up to three safe examples. */
    private class Tally {
        val filled = HashMap<String, Int>(); val examples = HashMap<String, MutableList<String>>(); var n = 0
        private val unsafe = Regex("(?i)url|image|cover|backdrop|poster|path|link|source|icon|logo|direct")
        private fun safe(k: String, v: String) = v.isNotBlank() && v != "null" && !v.contains("http") && !v.contains("://") && !unsafe.containsMatchIn(k)
        fun add(o: org.json.JSONObject) { n++; walk(o, "", 0) }
        private fun walk(o: org.json.JSONObject, prefix: String, depth: Int) {
            for (k in o.keys()) {
                val v = o.opt(k)
                val key = prefix + k
                if (v is org.json.JSONObject && depth < 1) { walk(v, "$key.", depth + 1); continue }
                val text = when (v) {
                    null, org.json.JSONObject.NULL -> ""
                    is org.json.JSONArray -> if (v.length() == 0) "" else "[" + v.length() + " items]"
                    is org.json.JSONObject -> "{...}"
                    else -> v.toString().trim()
                }
                if (text.isNotEmpty() && text != "0" && text != "null") {
                    filled[key] = (filled[key] ?: 0) + 1
                    val ex = examples.getOrPut(key) { ArrayList() }
                    if (ex.size < 3 && safe(key, text) && text !in ex) ex.add(text.take(80))
                } else filled.putIfAbsent(key, 0)
            }
        }
        fun json(): org.json.JSONObject = org.json.JSONObject().put("count", n).put("fields", org.json.JSONObject().apply {
            for ((k, c) in filled.entries.sortedByDescending { it.value }) put(k, org.json.JSONObject().put("filled", c).put("examples", org.json.JSONArray(examples[k].orEmpty())))
        })
    }

    /**
     * Glint test builds only (2026-11-18, "what exactly the provider gives"): every field the provider
     * sends in its movie and series lists and in a sample of title details, how often each is filled,
     * for all titles and for the ones not matched yet, with up to three example values (never an
     * address). Written to provider_fields.json in the app's files; GlintData: "fields done".
     */
    private fun providerFields(app: android.app.Application) {
        try {
            val api = Session.api(app) ?: return
            val report = org.json.JSONObject()
            fun unmatched(type: ContentType, id: String) = Ratings.refOf(type, id) == null
            val lists = HashMap<String, org.json.JSONArray>()
            for ((action, type, idKey) in listOf(Triple("get_vod_streams", ContentType.MOVIE, "stream_id"), Triple("get_series", ContentType.SERIES, "series_id"))) {
                val arr = kotlinx.coroutines.runBlocking { api.rawForTests("action" to action) } as? org.json.JSONArray ?: continue
                lists[action] = arr
                val all = Tally(); val un = Tally()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    all.add(o)
                    if (unmatched(type, o.optString(idKey))) un.add(o)
                }
                report.put("$action (all)", all.json()); report.put("$action (not matched)", un.json())
            }
            fun ids(arr: org.json.JSONArray?, key: String, type: ContentType, notMatched: Boolean, n: Int): List<String> =
                (0 until (arr?.length() ?: 0)).mapNotNull { arr!!.optJSONObject(it)?.optString(key) }
                    .filter { it.isNotBlank() && unmatched(type, it) == notMatched }.shuffled().take(n)
            val movies = lists["get_vod_streams"]
            val series = lists["get_series"]
            for ((label, list) in listOf("get_vod_info (not matched)" to ids(movies, "stream_id", ContentType.MOVIE, true, 60),
                    "get_vod_info (matched)" to ids(movies, "stream_id", ContentType.MOVIE, false, 20))) {
                val t = Tally()
                for (id in list) {
                    (runCatching { kotlinx.coroutines.runBlocking { api.rawForTests("action" to "get_vod_info", "vod_id" to id) } }.getOrNull() as? org.json.JSONObject)?.let { t.add(it) }
                    Thread.sleep(500)
                }
                report.put(label, t.json())
            }
            for ((label, list) in listOf("get_series_info (not matched)" to ids(series, "series_id", ContentType.SERIES, true, 20),
                    "get_series_info (matched)" to ids(series, "series_id", ContentType.SERIES, false, 10))) {
                val t = Tally(); val ep = Tally()
                for (id in list) {
                    val o = runCatching { kotlinx.coroutines.runBlocking { api.rawForTests("action" to "get_series_info", "series_id" to id) } }.getOrNull() as? org.json.JSONObject ?: continue
                    o.optJSONObject("info")?.let { t.add(it) }
                    val eps = o.opt("episodes")
                    val first = when (eps) {
                        is org.json.JSONObject -> eps.keys().asSequence().firstOrNull()?.let { eps.optJSONArray(it) }
                        is org.json.JSONArray -> eps.optJSONArray(0)
                        else -> null
                    }
                    first?.optJSONObject(0)?.let { ep.add(it) }
                    Thread.sleep(500)
                }
                report.put(label, t.json()); report.put("$label: one episode", ep.json())
            }
            val text = report.toString(1)
            java.io.File(app.filesDir, "provider_fields.json").writeText(text)
            runCatching { app.getExternalFilesDir(null)?.let { java.io.File(it, "provider_fields.json").writeText(text) } }
            android.util.Log.i("GlintData", "fields done")
        } catch (e: Exception) {
            android.util.Log.w("GlintData", "fields failed " + e.javaClass.simpleName)
        }
    }

    /**
     * Glint test builds only (2026-11-22, owner: "the copy behind English may be the one that never
     * loads"): every series entry of the playlist named [name], asked for its episodes five times,
     * two seconds apart: how often the provider answers, how long it takes, and how many seasons and
     * episodes come back. With what the app holds each entry to be. GlintData: "episodes ...".
     */
    private fun sampleEpisodes(app: android.app.Application, name: String) {
        try {
            val api = Session.api(app) ?: return
            val series = kotlinx.coroutines.runBlocking { Session.all(api, ContentType.SERIES) }
            val hits = series.filter { Versions.shownName(it).equals(name, ignoreCase = true) || it.name.equals(name, ignoreCase = true) }.take(6)
            android.util.Log.i("GlintData", "episodes \"$name\": ${hits.size} entries")
            for ((n, m) in hits.withIndex()) {
                val c = Versions.copy(m)
                val kept = CopyTracks.known(app, m)
                android.util.Log.i("GlintData", "episodes entry ${n + 1}: the name says ${c.lang.name.lowercase()}, list year ${m.year ?: "-"}, matched as ${Ratings.refOf(m.type, m.ratingId ?: m.id) ?: "-"}, kept sound ${kept?.audio ?: "-"}")
                var ok = 0; var failed = 0; val took = ArrayList<Long>(); var last = ""
                for (attempt in 1..5) {
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    val r = runCatching { kotlinx.coroutines.runBlocking { api.seriesInfo(m.id) } }
                    took.add(android.os.SystemClock.elapsedRealtime() - t0)
                    val info = r.getOrNull()
                    val seasons = info?.seasons?.filterValues { it.isNotEmpty() }.orEmpty()
                    if (seasons.isNotEmpty()) { ok++; last = "${seasons.size} seasons, ${seasons.values.sumOf { it.size }} episodes" }
                    else { failed++; last = r.exceptionOrNull()?.javaClass?.simpleName ?: "answered with no episodes" }
                    Thread.sleep(2_000)
                }
                android.util.Log.i("GlintData", "episodes entry ${n + 1}: answered $ok of 5, failed $failed, ms ${took.joinToString("/")}, last: $last")
            }
            android.util.Log.i("GlintData", "episodes done")
        } catch (e: Exception) {
            android.util.Log.w("GlintData", "episodes failed " + e.javaClass.simpleName)
        }
    }

    /**
     * Glint test builds only (2026-11-22, "the provider's own words for a category's sound"): for
     * the playlist in use, how many categories and titles the category reader gives a language for,
     * how many it says carry several languages, by language; and the categories whose name holds a
     * short code-like word it still does not read. Counts and category names only. GlintData: "cats ...".
     */
    private fun sampleCategories(app: android.app.Application) {
        try {
            val api = Session.api(app) ?: return
            for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
                val cats = kotlinx.coroutines.runBlocking { api.categories(type) }
                val items = kotlinx.coroutines.runBlocking { Session.all(api, type) }
                val inCat = HashMap<String, Int>()
                for (m in items) for (c in m.categoryIds) inCat[c] = (inCat[c] ?: 0) + 1
                var withLang = 0; var titlesLang = 0; var multi = 0; var titlesMulti = 0
                val byLang = java.util.TreeMap<String, Int>()
                val unread = ArrayList<Pair<String, Int>>()
                for (c in cats) {
                    val r = CategoryMap.read(c.name, type)
                    val n = inCat[c.id] ?: 0
                    if (r.origin != null) { withLang++; titlesLang += n; byLang[r.origin] = (byLang[r.origin] ?: 0) + n }
                    if (r.multi) { multi++; titlesMulti += n }
                    if (r.origin == null && Regex("(?<![A-Za-z])[A-Z]{2,3}(?![A-Za-z])").containsMatchIn(c.name)) unread.add(c.name to n)
                }
                android.util.Log.i("GlintData", "cats ${type.name.lowercase()}: ${cats.size} categories, ${items.size} titles; a language read for $withLang categories ($titlesLang titles); several languages for $multi categories ($titlesMulti titles)")
                android.util.Log.i("GlintData", "cats ${type.name.lowercase()} by language: " + byLang.entries.sortedByDescending { it.value }.joinToString(", ") { "${it.key} ${it.value}" })
                for ((name, n) in unread.sortedByDescending { it.second }.take(14)) android.util.Log.i("GlintData", "cats ${type.name.lowercase()} not read ($n titles): $name")
            }
            android.util.Log.i("GlintData", "cats done")
        } catch (e: Exception) {
            android.util.Log.w("GlintData", "cats failed " + e.javaClass.simpleName)
        }
    }

    /**
     * Glint test builds only (2026-11-22, "learn a provider's habits"): from what the library already
     * holds for the playlist in use (heights seen by the player, a file or the provider's details;
     * sound languages read), with no request to anyone: inside one category, do the titles agree?
     * For each known title, the others of its category vote (at least [MIN_VOTES] of them, at least
     * [SURE] in a hundred agreeing): how often the vote is right, and how many titles of the whole
     * playlist such a vote would cover. GlintData: "habits ...", then "habits done".
     */
    private fun sampleHabits(app: android.app.Application) {
        val minVotes = 4; val sure = 80
        try {
            val api = Session.api(app) ?: return
            val movies = kotlinx.coroutines.runBlocking { Session.all(api, ContentType.MOVIE) }
            val learned = Versions.learned(app)
            fun cls(h: Int) = when { h >= 2000 -> "4K"; h >= 1000 -> "1080p"; h >= 700 -> "720p"; h > 1 -> "lower"; else -> null }
            for ((what, truth) in listOf<Pair<String, (StreamItem) -> String?>>(
                "quality" to { m -> learned["${m.type.name}:${m.id}"]?.let { cls(it) } },
                "sound" to { m -> CopyTracks.known(app, m)?.audio?.takeIf { it.size == 1 }?.first() },
            )) {
                val by = HashMap<String, MutableList<String>>()
                var known = 0
                for (m in movies) { val t = truth(m) ?: continue; known++; by.getOrPut(m.categoryId ?: "-") { ArrayList() }.add(t) }
                var asked = 0; var right = 0; var wrong = 0
                val sureCats = HashSet<String>()
                for ((cat, list) in by) {
                    val counts = list.groupingBy { it }.eachCount()
                    // The whole category's own vote: would it be offered to its unknown titles?
                    val top = counts.maxByOrNull { it.value }!!
                    if (list.size >= minVotes && top.value * 100 >= sure * list.size) sureCats.add(cat)
                    // Each known title judged by the others of its category.
                    for (t in list) {
                        val others = list.size - 1
                        if (others < minVotes) continue
                        val best = counts.entries.map { (k, v) -> k to (if (k == t) v - 1 else v) }.maxByOrNull { it.second }!!
                        if (best.second * 100 < sure * others) continue
                        asked++
                        if (best.first == t) right++ else wrong++
                    }
                }
                val covered = movies.count { (it.categoryId ?: "-") in sureCats && truth(it) == null }
                android.util.Log.i("GlintData", "habits $what: ${movies.size} films, known for $known in ${by.size} categories; a vote was possible for $asked of them: right $right, wrong $wrong" +
                    "; categories sure enough ${sureCats.size}; films not known yet that such a vote would cover $covered")
                // The spread inside the largest categories (how mixed a category really is).
                for ((n, e) in by.entries.sortedByDescending { it.value.size }.take(8).withIndex()) {
                    val c = e.value.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.joinToString(", ") { "${it.key} ${it.value}" }
                    android.util.Log.i("GlintData", "habits $what, category ${n + 1} (${e.value.size} known): $c")
                }
            }
            android.util.Log.i("GlintData", "habits done")
        } catch (e: Exception) {
            android.util.Log.w("GlintData", "habits failed " + e.javaClass.simpleName)
        }
    }

    /**
     * Glint test builds only (2026-11-22, "a free quality estimate"): for up to [n] films whose file
     * was read before (so their real height is known), asks the file's size without downloading it
     * (one byte asked) and the film's length from the provider's details; size over length is the
     * bitrate. One line per film: its real quality and its bitrate (never a name or an address),
     * then the range of bitrates per quality. GlintData: "size ...", then "size done".
     *   adb shell am broadcast -a com.osama.xtreamtv.glinttest.SIZES --ei n 40
     */
    private fun sampleSizes(app: android.app.Application, n: Int) {
        try {
            val api = Session.api(app) ?: return
            val movies = kotlinx.coroutines.runBlocking { Session.all(api, ContentType.MOVIE) }
            val read = movies.filter { m -> CopyTracks.known(app, m)?.let { !it.fromDetails && it.height > 0 } == true }.shuffled().take(n)
            android.util.Log.i("GlintData", "size: ${read.size} films with a file read before")
            val before = android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid())
            var noSize = 0; var noLength = 0
            val by = java.util.TreeMap<String, MutableList<Double>>()
            for (m in read) {
                val label = Versions.qualityLabel(CopyTracks.known(app, m)!!.height) ?: "low"
                val size = runCatching {
                    val conn = java.net.URL(api.movieUrl(m.id, m.ext)).openConnection() as java.net.HttpURLConnection
                    conn.connectTimeout = 8000; conn.readTimeout = 8000; conn.instanceFollowRedirects = true
                    conn.setRequestProperty("Range", "bytes=0-0")
                    try { conn.responseCode; conn.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: conn.getHeaderField("Content-Length")?.toLongOrNull()?.takeIf { it > 1_000_000 } } finally { conn.disconnect() }
                }.getOrNull() ?: 0L
                val info = (runCatching { kotlinx.coroutines.runBlocking { api.rawForTests("action" to "get_vod_info", "vod_id" to m.id) } }.getOrNull() as? org.json.JSONObject)?.optJSONObject("info")
                val secs = (info?.optString("duration_secs")?.toLongOrNull() ?: 0L).takeIf { it > 0 }
                    ?: info?.optString("duration")?.split(':')?.mapNotNull { it.toLongOrNull() }?.takeIf { it.size == 3 }?.let { it[0] * 3600 + it[1] * 60 + it[2] } ?: 0L
                when {
                    size <= 0 -> { noSize++; android.util.Log.i("GlintData", "size: $label file, size not given") }
                    secs < 600 -> { noLength++; android.util.Log.i("GlintData", "size: $label file, ${size / 1_048_576} MB, length not given") }
                    else -> {
                        val mbps = size * 8.0 / secs / 1_000_000
                        by.getOrPut(label) { ArrayList() }.add(mbps)
                        android.util.Log.i("GlintData", "size: $label file, ${"%.1f".format(java.util.Locale.US, mbps)} Mbps (${size / 1_048_576} MB, ${secs / 60} min)")
                    }
                }
                Thread.sleep(400)
            }
            for ((label, list) in by) {
                val v = list.sorted()
                android.util.Log.i("GlintData", "size range $label: ${v.size} films, lowest ${"%.1f".format(java.util.Locale.US, v.first())}, middle ${"%.1f".format(java.util.Locale.US, v[v.size / 2])}, highest ${"%.1f".format(java.util.Locale.US, v.last())} Mbps")
            }
            val kb = (android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid()) - before) / 1024
            android.util.Log.i("GlintData", "size: no size $noSize, no length $noLength, received $kb kB in all")
            android.util.Log.i("GlintData", "size done")
        } catch (e: Exception) {
            android.util.Log.w("GlintData", "size failed " + e.javaClass.simpleName)
        }
    }

    /**
     * Glint test builds only (2026-11-22, owner: "why IMDb and no critics score"): for the playlist
     * in use, how many titles hold both scores, IMDb only, the critics only, or none, and how old
     * the IMDb-only ones are; then, for a title named, what the library holds for each of its
     * entries and what the scores service answers when asked again now. GlintData: "scores ...".
     *   adb shell am broadcast -a com.osama.xtreamtv.glinttest.SCORES --es name "Interstellar"
     */
    private fun sampleScores(app: android.app.Application, name: String?, again: Int = 0, recent: Boolean = false) {
        try {
            val api = Session.api(app) ?: return
            val now = System.currentTimeMillis()
            val all = ArrayList<StreamItem>()
            for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
                val list = kotlinx.coroutines.runBlocking { Session.all(api, type) }
                all.addAll(list)
                var both = 0; var imdbOnly = 0; var criticsOnly = 0; var none = 0; var notAsked = 0; var oldDay = 0; var oldWeek = 0
                for (m in list) {
                    val e = Ratings.entryForTests(m.type, m.ratingId ?: m.id)
                    when {
                        e == null -> notAsked++
                        e.imdb != null && e.tomatoes != null -> both++
                        e.imdb != null -> { imdbOnly++; val age = now - e.at; if (age > 86_400_000L) oldDay++; if (age > 7 * 86_400_000L) oldWeek++ }
                        e.tomatoes != null -> criticsOnly++
                        else -> none++
                    }
                }
                android.util.Log.i("GlintData", "scores ${type.name.lowercase()}: ${list.size} titles, both $both, IMDb only $imdbOnly (kept over a day $oldDay, over a week $oldWeek), critics only $criticsOnly, asked and none $none, never asked $notAsked")
            }
            if (name != null) {
                val hits = all.filter { Versions.shownName(it).equals(name, ignoreCase = true) || it.name.equals(name, ignoreCase = true) }.take(8)
                android.util.Log.i("GlintData", "scores \"$name\": ${hits.size} entries in this playlist")
                for ((n, m) in hits.withIndex()) {
                    val e = Ratings.entryForTests(m.type, m.ratingId ?: m.id)
                    android.util.Log.i("GlintData", "scores entry ${n + 1} kept: IMDb ${e?.imdb ?: "-"}, critics ${e?.tomatoes ?: "-"}, how ${e?.how}, kept ${e?.let { (now - it.at) / 3_600_000 } ?: "-"} h ago, known by number ${e?.ref != null}")
                    // How it was matched, against what the provider itself says of it (a wrong match shows here).
                    android.util.Log.i("GlintData", "scores entry ${n + 1} (${m.type.name.lowercase()}) matched as ${e?.ref ?: "-"}, that title's year ${e?.year ?: 0}; the list's year ${m.year ?: "-"}, the provider's own number ${m.tmdb ?: "-"}")
                    if (m.type == ContentType.SERIES) runCatching { kotlinx.coroutines.runBlocking { api.seriesInfo(m.id) } }.getOrNull()?.let { info ->
                        android.util.Log.i("GlintData", "scores entry ${n + 1} the provider says: ${info.seasons.size} seasons, ${info.seasons.values.sumOf { it.size }} episodes, released ${info.releaseDate ?: "-"}, genre ${info.genre ?: "-"}")
                    }
                    val fresh = runCatching { kotlinx.coroutines.runBlocking { Ratings.lookup(Ratings.titleFor(api, m), onScreen = true, fresh = true) } }
                    val f = fresh.getOrNull()
                    android.util.Log.i("GlintData", "scores entry ${n + 1} asked now: " + if (fresh.isFailure) "failed ${fresh.exceptionOrNull()?.javaClass?.simpleName}" else "IMDb ${f?.imdb ?: "-"}, critics ${f?.tomatoes ?: "-"}")
                }
            }
            if (again > 0) {
                // Asked again now: how many of the films kept with IMDb only do have a critics score (a stale record), how many truly have none.
                val pick = all.filter { it.type == ContentType.MOVIE }.filter { m -> Ratings.entryForTests(m.type, m.ratingId ?: m.id)?.let { it.imdb != null && it.tomatoes == null } == true }.let { if (recent) it.sortedByDescending { m -> m.added } else it.shuffled() }.take(again)
                var gained = 0; var still = 0; var failed = 0
                for (m in pick) {
                    val f = runCatching { kotlinx.coroutines.runBlocking { Ratings.lookup(Ratings.titleFor(api, m), onScreen = true, fresh = true) } }
                    when { f.isFailure || f.getOrNull() == null -> failed++; f.getOrNull()?.tomatoes != null -> gained++; else -> still++ }
                    Thread.sleep(400)
                }
                android.util.Log.i("GlintData", "scores asked again (${if (recent) "the most recently added" else "at random"}): ${pick.size} films kept with IMDb only: now with a critics score $gained, still none $still, no answer $failed")
            }
            android.util.Log.i("GlintData", "scores done")
        } catch (e: Exception) {
            android.util.Log.w("GlintData", "scores failed " + e.javaClass.simpleName)
        }
    }

    /**
     * Glint test builds only (2026-11-22, "can a copy's sound and picture be known without opening
     * its file"): asks the provider's details for [nDetails] titles (three films to one series) and
     * counts how often they name the picture's height, the sound's language, the bitrate; then, when
     * [nFiles] > 0, opens that many of the same films' files and compares what is inside with what
     * the details said. Counts only (never a name or an address), written to copies_sample.json in
     * the app's files; GlintData: "copies ..." lines, then "copies done".
     *   adb shell am broadcast -a com.osama.xtreamtv.glinttest.COPIES --ei details 200 --ei files 40
     */
    private fun versionsReport(app: android.app.Application, name: String) {
        val api = Session.api(app) ?: return
        val pl = Prefs(app).activeId ?: return
        val facts = TitleFilter.facts(app)
        val db = Ratings.db.readableDatabase
        fun say(t: String) = android.util.Log.i("GlintData", "versions: $t")
        // Playlists numbered in the order the library first saw them (no names, no addresses).
        val pls = db.rawQuery("SELECT pl FROM titles GROUP BY pl ORDER BY MIN(rowid)", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        fun plName(p: String) = "playlist #" + (pls.indexOf(p) + 1).takeIf { it > 0 }.toString()
        say("on now: ${plName(pl)} of ${pls.size} the library knows")
        for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
            val all = kotlinx.coroutines.runBlocking { Session.all(api, type) }
            val hits = all.filter { it.name.contains(name, ignoreCase = true) }
            say("${type.name}: ${all.size} titles read, ${hits.size} names contain '$name'")
            val refs = LinkedHashSet<String>()
            for (h in hits.take(40)) {
                val ref = facts["${type.name}:${h.id}"]?.ref
                val how = db.rawQuery("SELECT how FROM titles WHERE pl=? AND type=? AND id=?", arrayOf(pl, type.name, h.id)).use { c -> if (c.moveToFirst()) c.getString(0) ?: "-" else "not in library" }
                val cp = Versions.copy(h)
                say("  id ${h.id} | ${h.name} | ${Versions.qualityLabel(cp.height) ?: "?"} ${cp.lang}${cp.dubIn?.let { " $it" } ?: ""} | work ${ref ?: "none"} ($how)")
                ref?.let { refs.add(it) }
            }
            for (ref in refs) {
                val year = db.rawQuery("SELECT year FROM works WHERE ref=?", arrayOf(ref)).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
                val here = all.count { facts["${type.name}:${it.id}"]?.ref == ref }
                say("  work $ref ($year): $here copies here, the player groups these together")
                db.rawQuery("SELECT pl, COUNT(*), GROUP_CONCAT(id) FROM titles WHERE ref=? AND type=? GROUP BY pl", arrayOf(ref, type.name)).use { c ->
                    while (c.moveToNext()) say("    library: ${plName(c.getString(0))}${if (c.getString(0) == pl) " (on now)" else ""} has ${c.getInt(1)}: ids ${c.getString(2)}")
                }
            }
        }
        say("done")
    }

    private fun sampleCopies(app: android.app.Application, nDetails: Int, nFiles: Int) {
        try {
            val api = Session.api(app) ?: return
            val report = org.json.JSONObject()
            fun bump(m: java.util.TreeMap<String, Int>, k: String) { m[k] = (m[k] ?: 0) + 1 }
            fun json(m: Map<String, Int>) = org.json.JSONObject().apply { for ((k, v) in m.entries.sortedByDescending { it.value }) put(k, v) }
            class Said(val item: StreamItem, val height: Int, val lang: String?)
            class Count {
                var asked = 0; var answered = 0; var video = 0; var height = 0; var audio = 0; var lang = 0; var bitrate = 0; var duration = 0; var subtitles = 0
                val heights = java.util.TreeMap<String, Int>(); val langs = java.util.TreeMap<String, Int>(); val codecs = java.util.TreeMap<String, Int>()
                fun add(info: org.json.JSONObject?): Pair<Int, String?> {
                    if (info == null) return 0 to null
                    answered++
                    val v = info.optJSONObject("video"); val a = info.optJSONObject("audio")
                    if (v != null && v.length() > 0) video++
                    val h = v?.optInt("height", 0) ?: 0
                    if (h > 0) { height++; bump(heights, Versions.qualityLabel(h) ?: "${h}p") }
                    if (a != null && a.length() > 0) { audio++; a.optString("codec_name").takeIf { it.isNotBlank() }?.let { bump(codecs, it) } }
                    val l = CopyTracks.languageName(a?.optJSONObject("tags")?.optString("language"))
                    if (l != null) { lang++; bump(langs, l) }
                    if ((info.optString("bitrate").toIntOrNull() ?: 0) > 0) bitrate++
                    if (info.optString("duration").let { it.isNotBlank() && it != "00:00:00" } || (info.optString("duration_secs").toIntOrNull() ?: 0) > 0) duration++
                    if (info.keys().asSequence().any { it.contains("sub", ignoreCase = true) }) subtitles++
                    return h to l
                }
                fun json() = org.json.JSONObject().put("asked", asked).put("answered with details", answered).put("has picture details", video).put("names the height", height)
                    .put("has sound details", audio).put("names the sound's language", lang).put("names the bitrate", bitrate).put("names the length", duration)
                    .put("mentions subtitles", subtitles).put("heights", json(heights)).put("languages", json(langs)).put("sound kinds", json(codecs))
            }
            val nSeries = nDetails / 4
            val movies = kotlinx.coroutines.runBlocking { Session.all(api, ContentType.MOVIE) }.shuffled().take(nDetails - nSeries)
            val series = kotlinx.coroutines.runBlocking { Session.all(api, ContentType.SERIES) }.shuffled().take(nSeries)
            val films = Count(); val episodes = Count(); val said = ArrayList<Said>()
            for (m in movies) {
                films.asked++
                val o = runCatching { kotlinx.coroutines.runBlocking { api.rawForTests("action" to "get_vod_info", "vod_id" to m.id) } }.getOrNull() as? org.json.JSONObject
                val (h, l) = films.add(o?.optJSONObject("info"))
                if (o != null) said.add(Said(m, h, l))
                if (films.asked % 25 == 0) android.util.Log.i("GlintData", "copies details: films ${films.asked}/${movies.size}")
                Thread.sleep(300)
            }
            for (sr in series) {
                episodes.asked++
                val o = runCatching { kotlinx.coroutines.runBlocking { api.rawForTests("action" to "get_series_info", "series_id" to sr.id) } }.getOrNull() as? org.json.JSONObject
                val eps = o?.opt("episodes")
                val first = when (eps) {
                    is org.json.JSONObject -> eps.keys().asSequence().firstOrNull()?.let { eps.optJSONArray(it) }
                    is org.json.JSONArray -> eps.optJSONArray(0)
                    else -> null
                }
                episodes.add(first?.optJSONObject(0)?.optJSONObject("info"))
                Thread.sleep(300)
            }
            report.put("films", films.json()).put("series (first episode)", episodes.json())
            android.util.Log.i("GlintData", "copies details: films ${films.answered}/${films.asked} answered, height named ${films.height}, language named ${films.lang}; episodes ${episodes.answered}/${episodes.asked}, height ${episodes.height}, language ${episodes.lang}")
            if (nFiles > 0) {
                // Half with a height in the details (to compare), half without (what only the file can tell).
                val withH = said.filter { it.height > 0 }.take(nFiles / 2)
                val pick = (withH + said.filter { it.height <= 0 }).take(nFiles).ifEmpty { said.take(nFiles) }
                var opened = 0; var failed = 0; var sameHeight = 0; var otherHeight = 0; var sameLang = 0; var otherLang = 0; var fileOnlyLang = 0
                var severalSounds = 0; var withSubs = 0; var arabicSubs = 0; var unnamedSubs = 0; var noSoundLang = 0; var ms = 0L
                val fileHeights = java.util.TreeMap<String, Int>(); val fileLangs = java.util.TreeMap<String, Int>(); val subLangs = java.util.TreeMap<String, Int>()
                val before = android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid())
                for ((n, c) in pick.withIndex()) {
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    val t = runCatching { kotlinx.coroutines.runBlocking { CopyTracks.read(app, c.item, api.movieUrl(c.item.id, c.item.ext)) } }.getOrNull()
                    ms += android.os.SystemClock.elapsedRealtime() - t0
                    if (t == null) failed++ else {
                        opened++
                        val label = Versions.qualityLabel(t.height) ?: "not known"
                        bump(fileHeights, label)
                        if (c.height > 0) { if (Versions.qualityLabel(c.height) == Versions.qualityLabel(t.height)) sameHeight++ else otherHeight++ }
                        if (t.audio.isEmpty()) noSoundLang++
                        for (a in t.audio.distinct()) bump(fileLangs, a)
                        if (t.audio.distinct().size > 1) severalSounds++
                        if (c.lang != null) { if (c.lang in t.audio) sameLang++ else otherLang++ } else if (t.audio.isNotEmpty()) fileOnlyLang++
                        if (t.subtitles.isNotEmpty()) withSubs++
                        if ("Arabic" in t.subtitles) arabicSubs++
                        if (CopyTracks.UNNAMED in t.subtitles) unnamedSubs++
                        for (sb in t.subtitles.distinct()) bump(subLangs, sb)
                    }
                    if ((n + 1) % 10 == 0) android.util.Log.i("GlintData", "copies files: ${n + 1}/${pick.size}")
                    Thread.sleep(1_500)
                }
                val mb = (android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid()) - before) / 1_048_576.0
                report.put("files", org.json.JSONObject().put("tried", pick.size).put("opened", opened).put("did not answer", failed)
                    .put("seconds each (average)", if (pick.isEmpty()) 0 else ms / pick.size / 100 / 10.0).put("MB received in all", Math.round(mb * 10) / 10.0)
                    .put("height: details and file agree", sameHeight).put("height: details and file differ", otherHeight)
                    .put("language: details and file agree", sameLang).put("language: details and file differ", otherLang)
                    .put("language: only the file names it", fileOnlyLang).put("file names no sound language", noSoundLang)
                    .put("several sound languages in one file", severalSounds).put("has subtitles", withSubs).put("has Arabic subtitles", arabicSubs)
                    .put("has a subtitle with no language named", unnamedSubs)
                    .put("heights", json(fileHeights)).put("sound languages", json(fileLangs)).put("subtitle languages", json(subLangs)))
                android.util.Log.i("GlintData", "copies files: opened $opened of ${pick.size}, height agree $sameHeight differ $otherHeight, language agree $sameLang differ $otherLang, with subtitles $withSubs")
            }
            val text = report.toString(1)
            java.io.File(app.filesDir, "copies_sample.json").writeText(text)
            runCatching { app.getExternalFilesDir(null)?.let { java.io.File(it, "copies_sample.json").writeText(text) } }
            android.util.Log.i("GlintData", "copies done")
        } catch (e: Exception) {
            android.util.Log.w("GlintData", "copies failed " + e.javaClass.simpleName)
        }
    }

    /**
     * Glint test builds only (2026-11-19, "series are matched by poster"): for the playlist in use,
     * how many titles show TMDB's own poster file (a TMDB picture address, or a file name in TMDB's
     * form), which the fill matches with no name at all; and of those, how many are matched already.
     * Counts only (never an address), GlintData: "posters ...".
     */
    private fun samplePosters(app: android.app.Application) {
        try {
            val api = Session.api(app) ?: return
            val out = StringBuilder("posters")
            val tmdbHost = Regex("(?i)image[.]tmdb[.]org|/t/p/(w[0-9]+|original)/")
            val tmdbFile = Regex("^[A-Za-z0-9]{27,32}$")
            for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
                val list = kotlinx.coroutines.runBlocking { Session.all(api, type) }
                var withPic = 0; var tmdbAddress = 0; var tmdbName = 0; var matchedOfThose = 0
                for (item in list) {
                    val url = item.image?.takeIf { it.isNotBlank() } ?: continue
                    withPic++
                    val file = url.substringBefore('?').substringAfterLast('/').substringBeforeLast('.')
                    val byHost = tmdbHost.containsMatchIn(url)
                    val byName = !byHost && tmdbFile.matches(file)
                    if (byHost) tmdbAddress++ else if (byName) tmdbName++
                    if ((byHost || byName) && Ratings.refOf(item.type, item.ratingId ?: item.id) != null) matchedOfThose++
                }
                // Already known: the same poster file as a work the library matched (on any playlist).
                val known = runCatching { Ratings.db.posterFiles() }.getOrDefault(emptyMap())
                val knownHere = list.count { item -> item.image?.substringBefore('?')?.substringAfterLast('/')?.substringBeforeLast('.')?.let { it in known } == true }
                // Poster or name: the two dictionaries together.
                val works = runCatching { Ratings.db.worksByName() }.getOrDefault(emptyList())
                val kind = type.name
                val byNameYear = HashSet<String>(); val byNameCount = HashMap<String, Int>()
                for ((ref, name, year) in works) {
                    if ((ref.startsWith("tmdb/movie/")) != (type == ContentType.MOVIE)) continue
                    val f = TextRules.fold(Versions.clean(name, null)); if (f.isBlank()) continue
                    if (year > 0) for (y in year - 1..year + 1) byNameYear.add("$f|$y")
                    byNameCount[f] = (byNameCount[f] ?: 0) + 1
                }
                val either = list.count { item ->
                    val byPoster = item.image?.substringBefore('?')?.substringAfterLast('/')?.substringBeforeLast('.')?.let { it in known } == true
                    val (clean, written) = Versions.cleaned(item.name, item.year)
                    val f = TextRules.fold(clean)
                    val byName = if (written != null) "$f|$written" in byNameYear else byNameCount[f] == 1
                    byPoster || byName
                }
                out.append(" [poster or name: $either of ${list.size}]")
                out.append(" · ${type.name.lowercase()} ${list.size}: with a picture $withPic, TMDB address $tmdbAddress, TMDB-style file name $tmdbName, of those matched $matchedOfThose, poster already known in the library $knownHere (library knows ${known.size} poster files)")
            }
            android.util.Log.i("GlintData", out.toString())
        } catch (e: Exception) {
            android.util.Log.w("GlintData", "posters failed " + e.javaClass.simpleName)
        }
    }

    /**
     * Glint test builds only (2026-11-20): what the matching test bench on the computer needs, into
     * the app's own files, to be copied off the TV by hand.
     * - "bench-library.db": the library as a library file has it ([Library.export]): no personal
     *   data, playlists named by their fingerprint only.
     * - "bench-lists.jsonl": every movie and series of every playlist, one line each: its fingerprint,
     *   type, id, name, year, rating, when added, its category's name, the film number the list
     *   itself gives, and of its picture only the file name when it is one of TMDB's (else 2 for
     *   "its own picture", 0 for none). Never a picture's address, a server, a login or a playlist's name.
     * GlintData: "bench ...".
     */
    /** Every entry of every store of a backup's files, as text: the same backup reads the same. */
    private fun entries(files: org.json.JSONObject): Map<String, String> {
        val out = HashMap<String, String>()
        for (store in files.keys()) {
            val o = files.optJSONObject(store) ?: continue
            for (k in o.keys()) out["$store/$k"] = o.opt(k).toString()
        }
        return out
    }

    private fun differences(a: Map<String, String>, b: Map<String, String>): List<String> =
        (a.keys + b.keys).filter { a[it] != b[it] }.sorted()

    /**
     * Glint test builds only (fd25, 20 Nov): this TV's backup is written locked with a new code, a
     * wrong code must be refused, the right one must open it and give back exactly what the TV holds,
     * and Restore (merge) of that same backup must add nothing and change nothing. The library part
     * is written and opened only when the TV has room for it (it is not taken in). Counts and store
     * names only in the log; the files are deleted. GlintData: "backup check ...".
     */
    private fun backupRoundTrip(app: android.app.Application) {
        val out = java.io.File(app.cacheDir, "backup-check.xtb")
        val outLib = java.io.File(app.cacheDir, "backup-check-lib.xtb")
        // Restore (merge) saves its own "Undo last restore": the person's is kept aside and put back.
        val undo = java.io.File(app.filesDir, "restore-undo.xtb")
        val undoAside = java.io.File(app.cacheDir, "restore-undo.kept")
        val hadUndo = undo.exists()
        if (hadUndo) undo.copyTo(undoAside, overwrite = true)
        fun say(t: String) = android.util.Log.i("GlintData", "backup check $t")
        try {
            val before = Backup.current(app)
            val was = entries(before.files)
            val code = Backup.newCode()
            var t0 = android.os.SystemClock.elapsedRealtime()
            Backup.write(app, out, false, null, Backup.Lock.CODE, code)
            say("written: ${out.length()} bytes in ${android.os.SystemClock.elapsedRealtime() - t0} ms, ${before.describe()}")
            val wrong = generateSequence { Backup.newCode() }.first { it != code }
            val refused = try { Backup.openFile(app, out, wrong); false } catch (e: BackupFormat.WrongSecret) { true }
            say("a wrong code refused: $refused")
            t0 = android.os.SystemClock.elapsedRealtime()
            val inc = Backup.openFile(app, out, code)
            val read = entries(inc.files)
            val diff = differences(was, read)
            say("opened with its code in ${android.os.SystemClock.elapsedRealtime() - t0} ms: ${read.size} entries, ${diff.size} differ from the TV${diff.take(3).joinToString { " [$it]" }}")
            for (p in inc.playlists) { val (fav, cont) = inc.counts(p); say("  a playlist: $fav favourites, $cont in Continue watching") }
            t0 = android.os.SystemClock.elapsedRealtime()
            val r = Backup.merge(app, inc, false, emptySet())
            val after = entries(Backup.current(app).files)
            val changed = differences(was, after)
            say("restore (merge) of the same backup in ${android.os.SystemClock.elapsedRealtime() - t0} ms: playlists added ${r.playlistsAdded}, favourites added ${r.favouritesAdded}, watched added ${r.watchedAdded}, places updated ${r.placesUpdated}; ${changed.size} entries changed${changed.take(3).joinToString { " [$it]" }}")
            // The library part, only with room: the copy, the packed copy and the backup side by side.
            val db = app.getDatabasePath("titles.db")
            val room = app.cacheDir.usableSpace
            if (room > db.length() * 2 + 150L * 1024 * 1024) {
                t0 = android.os.SystemClock.elapsedRealtime()
                Backup.write(app, outLib, true, null, Backup.Lock.CODE, code)
                val written = android.os.SystemClock.elapsedRealtime() - t0
                val incLib = Backup.openFile(app, outLib, code)
                val lib = incLib.libraryFile
                say("with the library: ${outLib.length() / 1_048_576} MB written in ${written / 1000} s; opened: library ${lib?.length()?.div(1_048_576)} MB, looks like a library: ${lib != null && Library.looksLikeLibrary(lib)}, settings differ: ${differences(was, entries(incLib.files)).size}")
                lib?.delete()
            } else say("with the library: skipped, room ${room / 1_048_576} MB for a library of ${db.length() / 1_048_576} MB")
            say("done")
        } catch (e: Exception) {
            say("failed ${e.javaClass.simpleName}: ${e.message?.take(80)}")
        } finally {
            if (hadUndo) { undoAside.copyTo(undo, overwrite = true); undoAside.delete() } else undo.delete()
            out.delete()
            outLib.delete()
            java.io.File(app.cacheDir, "backup-in.xtlib").delete()
        }
    }

    private fun exportForBench(app: android.app.Application) {
        try {
            val dir = app.getExternalFilesDir(null) ?: return
            val db = java.io.File(dir, "bench-library.db")
            db.delete()
            Library.export(app, db)
            val prefs = Prefs(app)
            val active = prefs.activeId
            var lines = 0
            java.io.File(dir, "bench-lists.jsonl").bufferedWriter(Charsets.UTF_8).use { w ->
                for (pl in prefs.playlists()) {
                    val fp = Library.fingerprint(pl)
                    val api = if (pl.id == active) Session.api(app) ?: continue else XtreamApi(pl.toAccount(), app.cacheDir)
                    for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
                        val list = if (pl.id == active) kotlinx.coroutines.runBlocking { Session.all(api, type) }
                            else api.savedList(type) ?: kotlinx.coroutines.runBlocking { api.streams(type, null) }
                        val cats = runCatching { kotlinx.coroutines.runBlocking { api.categories(type) } }.getOrDefault(emptyList()).associate { it.id to it.name }
                        for (item in list) {
                            val file = Harvest.posterFileOf(item.image)
                            val o = org.json.JSONObject()
                            o.put("pl", fp); o.put("t", type.name); o.put("id", item.id); o.put("name", item.name)
                            item.year?.let { o.put("year", it) }
                            item.rating?.let { o.put("rating", it) }
                            if (item.added > 0) o.put("added", item.added)
                            cats[item.categoryId ?: ""]?.let { o.put("cat", it) }
                            item.tmdb?.let { o.put("tmdb", it) }
                            if (file != null) o.put("pf", file)
                            o.put("img", if (file != null) 1 else if (item.image.isNullOrBlank()) 0 else 2)
                            w.write(o.toString()); w.write("\n")
                            lines++
                        }
                    }
                }
            }
            // What the categories of the open playlist say is read last, so it is theirs that stays noted.
            Session.api(app)?.let { a -> for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) runCatching { kotlinx.coroutines.runBlocking { a.categories(type) } } }
            android.util.Log.i("GlintData", "bench done: library ${db.length() / 1_048_576} MB, $lines titles of ${prefs.playlists().size} playlists")
        } catch (e: Exception) {
            runCatching { app.getExternalFilesDir(null)?.let { d -> java.io.File(d, "bench-library.db").delete(); java.io.File(d, "bench-lists.jsonl").delete() } }
            android.util.Log.w("GlintData", "bench failed " + e.javaClass.simpleName)
        }
    }

    /**
     * Glint test builds only (2026-11-20): what the titles are that nobody could identify. For the
     * playlist in use: the titles the provider and TMDB were both asked about and neither knew
     * ("given up"), and the ones not asked yet, counted by what their names and pictures look like
     * and by the provider's category; with a few example names (names only, never an address).
     * GlintData: "unknown ...".
     */
    private fun sampleUnknown(app: android.app.Application) {
        try {
            val api = Session.api(app) ?: return
            val pl = Prefs(app).activeId ?: return
            val year = Regex("(19|20)[0-9]{2}")
            for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
                val kind = type.name
                val list = kotlinx.coroutines.runBlocking { Session.all(api, type) }
                val cats = runCatching { kotlinx.coroutines.runBlocking { api.categories(type) } }.getOrDefault(emptyList()).associate { it.id to it.name }
                val details = Ratings.db.detailIds(pl, type)
                var known = 0; var givenUp = 0; var waiting = 0
                var gYear = 0; var gArabic = 0; var gTmdbPoster = 0; var gNoPoster = 0; var gOwnPoster = 0; var gShort = 0; var gNumbered = 0
                val perCat = HashMap<String, IntArray>()
                val examples = ArrayList<String>()
                val states = IntArray(6); val okExamples = ArrayList<String>()
                var seen = 0
                for (item in list) {
                    val d = details[item.id]
                    val cat = cats[item.categoryId ?: ""] ?: "(no category)"
                    val c = perCat.getOrPut(cat) { IntArray(2) }
                    c[1]++
                    if (d?.second != null || item.tmdb != null) { known++; continue }
                    if (d == null || d.first == RatingsDb.Detail.RETRY_TMDB || d.first == RatingsDb.Detail.TMDB_OWED) { waiting++; continue }
                    givenUp++; c[0]++
                    states[d.first.coerceIn(0, 5)]++
                    if (d.first == RatingsDb.Detail.OK && seen % 53 == 0 && okExamples.size < 12) okExamples.add(item.name.take(40))
                    val (clean, written) = Versions.cleaned(item.name, item.year)
                    if (written != null || item.year?.let { year.containsMatchIn(it) } == true) gYear++
                    if (item.name.any { it in '\u0600'..'\u06FF' }) gArabic++
                    val file = Harvest.posterFileOf(item.image)
                    when {
                        file != null -> gTmdbPoster++
                        item.image.isNullOrBlank() -> gNoPoster++
                        else -> gOwnPoster++
                    }
                    if (clean.count { it.isLetterOrDigit() } < 6) gShort++
                    if (Regex("[0-9]").containsMatchIn(clean)) gNumbered++
                    // Every 97th, so the examples come from the whole list.
                    if (seen++ % 97 == 0 && examples.size < 30) examples.add(item.name.take(48))
                }
                android.util.Log.i("GlintData", "unknown $kind: ${list.size} titles, identified $known, given up $givenUp, not asked yet $waiting" +
                    " · of the given up: with a year $gYear, Arabic letters $gArabic, TMDB poster file $gTmdbPoster, own poster $gOwnPoster, no poster $gNoPoster, very short name $gShort, a number in the name $gNumbered")
                val top = perCat.entries.filter { it.value[0] > 0 }.sortedByDescending { it.value[0] }.take(18)
                android.util.Log.i("GlintData", "unknown $kind categories (given up of all): " + top.joinToString(" | ") { "${it.key.take(28)} ${it.value[0]}/${it.value[1]}" })
                android.util.Log.i("GlintData", "unknown $kind examples: " + examples.joinToString(" | "))
                android.util.Log.i("GlintData", "unknown $kind states of the given up: answered with no film ${states[0]}, no id ${states[1]}, an id MDBList refused ${states[2]}, other ${states[3] + states[4] + states[5]} · examples of the first: " + okExamples.joinToString(" | "))
            }
        } catch (e: Exception) {
            android.util.Log.w("GlintData", "unknown failed " + e.javaClass.simpleName)
        }
    }

    /**
     * Glint test builds only (owner, 2026-11-20: "most of these titles shall be the same on both").
     * The two playlists' lists compared directly, title by title, with no library and no TMDB in
     * between: how many titles of the playlist in use have a title of the same cleaned name, or the
     * same poster file, on another playlist; and of those, how many are identified on each side.
     * The other playlist's list is read from the TV's copy, or fetched once from its provider.
     * Counts only, GlintData: "lists ...".
     */
    private fun sampleLists(app: android.app.Application) {
        try {
            val api = Session.api(app) ?: return
            val prefs = Prefs(app)
            val pl = prefs.activeId ?: return
            val others = prefs.playlists().filter { it.id != pl }
            if (others.isEmpty()) { android.util.Log.i("GlintData", "lists no other playlist"); return }
            val mine = Ratings.db.tasteRefs(pl).refOf
            val year = Regex("(19|20)[0-9]{2}")
            val out = StringBuilder("lists")
            for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
                val kind = type.name
                // The other playlists: name -> is one of its titles of that name identified; the same by poster file.
                val names = HashMap<String, Boolean>()
                val namesYear = HashMap<String, Boolean>()
                val posters = HashMap<String, Boolean>()
                var theirs = 0; var theirsKnown = 0
                for (o in others) {
                    val known = Ratings.db.tasteRefs(o.id).refOf
                    val other = XtreamApi(o.toAccount(), app.cacheDir)
                    val list = other.savedList(type) ?: kotlinx.coroutines.runBlocking { other.streams(type, null) }
                    for (item in list) {
                        theirs++
                        val k = known.containsKey("$kind:${item.id}") || item.tmdb != null
                        if (k) theirsKnown++
                        val (clean, written) = Versions.cleaned(item.name, item.year)
                        val folded = TextRules.fold(clean)
                        if (folded.count { it.isLetterOrDigit() } >= 2) {
                            names[folded] = (names[folded] ?: false) || k
                            val y = written ?: item.year?.let { year.find(it)?.value?.toInt() }
                            if (y != null) for (d in -1..1) { val ky = "$folded|${y + d}"; namesYear[ky] = (namesYear[ky] ?: false) || k }
                        }
                        Harvest.posterFileOf(item.image)?.let { posters[it] = (posters[it] ?: false) || k }
                    }
                }
                val list = kotlinx.coroutines.runBlocking { Session.all(api, type) }
                var samePoster = 0; var sameNameYear = 0; var sameName = 0; var either = 0
                var eitherMineKnown = 0; var eitherTheirsKnown = 0; var eitherNeither = 0; var eitherOnlyTheirs = 0; var eitherOnlyMine = 0
                var mineKnown = 0; var tmdbPosters = 0; var withYear = 0; var arabic = 0
                var whyPoster = 0; var whyPosterOther = 0; var whyNoName = 0; var whyShared = 0; var whyProviderName = 0; var whyOther = 0
                for (item in list) {
                    val iKnow = mine.containsKey("$kind:${item.id}") || item.tmdb != null
                    if (iKnow) mineKnown++
                    val (clean, written) = Versions.cleaned(item.name, item.year)
                    val folded = TextRules.fold(clean)
                    val y = written ?: item.year?.let { year.find(it)?.value?.toInt() }
                    if (y != null) withYear++
                    if (item.name.any { it in '\u0600'..'\u06FF' }) arabic++
                    val file = Harvest.posterFileOf(item.image)
                    if (file != null) tmdbPosters++
                    val p = file?.let { posters[it] }
                    val ny = y?.let { namesYear["$folded|$it"] }
                    val n = names[folded]
                    if (p != null) samePoster++
                    if (ny != null) sameNameYear++
                    if (n != null) sameName++
                    if (p != null || n != null) {
                        either++
                        val theyKnow = (p ?: false) || (n ?: false)
                        if (iKnow) eitherMineKnown++
                        if (theyKnow) eitherTheirsKnown++
                        when {
                            !iKnow && !theyKnow -> eitherNeither++
                            !iKnow && theyKnow -> {
                                eitherOnlyTheirs++
                                // Why the clues did not know it.
                                val rows = Harvest.nameKey(kind, clean)?.let { k -> Clues.names(k).let { h -> h.size to (h.maxOfOrNull { it.sure } ?: 0) } } ?: (0 to 0)
                                when {
                                    file != null && Clues.poster(file) == null -> whyPoster++
                                    file != null -> whyPosterOther++
                                    rows.first == 0 -> whyNoName++
                                    rows.first > 1 -> whyShared++
                                    rows.second < RatingsDb.CLUE_TMDB -> whyProviderName++
                                    else -> whyOther++
                                }
                            }
                            iKnow && !theyKnow -> eitherOnlyMine++
                        }
                    }
                }
                out.append(" · ${kind.lowercase()}: here ${list.size} (identified $mineKnown, with a year $withYear, TMDB poster file $tmdbPosters, Arabic letters in the name $arabic)")
                    .append(", other playlists $theirs (identified $theirsKnown)")
                    .append("; same poster file $samePoster, same name and year $sameNameYear, same name $sameName, poster or name $either")
                    .append("; of those $either: identified here $eitherMineKnown, identified there $eitherTheirsKnown, on neither $eitherNeither, only there $eitherOnlyTheirs, only here $eitherOnlyMine")
                    .append("; why the $eitherOnlyTheirs were not known here: a TMDB poster file the library does not hold $whyPoster, a poster held for another kind $whyPosterOther, own poster and the name is not in the library $whyNoName, own poster and several films share the name $whyShared, own poster and the name came only from a provider $whyProviderName, other $whyOther")
            }
            android.util.Log.i("GlintData", out.toString())
        } catch (e: Exception) {
            android.util.Log.w("GlintData", "lists failed " + e.javaClass.simpleName)
        }
    }

    /**
     * Glint test builds only (fd21, 2026-11-19): for the playlist in use, how many of its titles the
     * library could match at once from what it learned on the other playlists: by the provider's own
     * TMDB number in its list, or by the cleaned name and year against the matched works' TMDB names
     * (a name with no year only when one work has that name). Counts only, GlintData: "overlap ...".
     */
    private fun sampleOverlap(app: android.app.Application) {
        try {
            val api = Session.api(app) ?: return
            val pl = Prefs(app).activeId ?: return
            val works = Ratings.db.worksByName()
            val byNameYear = HashMap<String, String>()
            val byName = HashMap<String, MutableSet<String>>()
            for ((ref, name, year) in works) {
                val kind = if (ref.startsWith("tmdb/movie/")) "MOVIE" else "SERIES"
                val folded = TextRules.fold(Versions.clean(name, null))
                if (folded.isBlank()) continue
                if (year > 0) { byNameYear.putIfAbsent("$kind|$folded|$year", ref); byNameYear.putIfAbsent("$kind|$folded|${year - 1}", ref); byNameYear.putIfAbsent("$kind|$folded|${year + 1}", ref) }
                byName.getOrPut("$kind|$folded") { HashSet() }.add(ref)
            }
            val out = StringBuilder("overlap works known ${works.size}")
            for (type in listOf(ContentType.MOVIE, ContentType.SERIES)) {
                val list = kotlinx.coroutines.runBlocking { Session.all(api, type) }
                var byId = 0; var byYear = 0; var byNameOnly = 0; var none = 0
                val kind = type.name
                for (item in list) {
                    if (item.tmdb != null) { byId++; continue }
                    val (clean, written) = Versions.cleaned(item.name, item.year)
                    val folded = TextRules.fold(clean)
                    val year = written ?: item.year?.let { Regex("(19|20)[0-9]{2}").find(it)?.value?.toInt() }
                    when {
                        year != null && byNameYear.containsKey("$kind|$folded|$year") -> byYear++
                        year == null && byName["$kind|$folded"]?.size == 1 -> byNameOnly++
                        else -> none++
                    }
                }
                out.append(" · ${type.name.lowercase()} ${list.size}: provider number $byId, name and year $byYear, name alone (one work) $byNameOnly, not yet $none")
            }
            android.util.Log.i("GlintData", out.toString())
        } catch (e: Exception) {
            android.util.Log.w("GlintData", "overlap failed " + e.javaClass.simpleName)
        }
    }

    /**
     * Glint test builds only (title page step, 2026-11-18): for 30 matched series and 30 matched
     * movies, how many have trailers, extras and directors at TMDB, and how many series' first
     * season has episodes with their own pictures and names. Saves what it asks in the library.
     * Counts only, under GlintData: "pages ...".
     */
    private fun samplePages(app: android.app.Application) {
        try {
            val api = Session.api(app) ?: return
            val out = StringBuilder("pages")
            for (type in listOf(ContentType.SERIES, ContentType.MOVIE)) {
                val all = kotlinx.coroutines.runBlocking { Session.all(api, type) }
                val sample = all.filter { TitlePageData.refOf(it) != null }.distinctBy { TitlePageData.refOf(it) }.shuffled().take(30)
                var asked = 0; var trailer = 0; var extras = 0; var directors = 0; var status = 0; var seasons = 0; var withStills = 0; var withNames = 0; var episodes = 0; var stills = 0
                for (t in sample) {
                    val x = kotlinx.coroutines.runBlocking { TitlePageData.extras(app, t) } ?: continue
                    asked++
                    if (x.videos.any { it.kind == TitleExtras.Kind.TRAILER }) trailer++
                    if (x.videos.any { it.kind != TitleExtras.Kind.TRAILER }) extras++
                    if (x.directors.isNotEmpty()) directors++
                    if (type == ContentType.SERIES) {
                        if (x.status != null) status++
                        val first = x.seasons.firstOrNull()?.number ?: 1
                        val eps = kotlinx.coroutines.runBlocking { TitlePageData.season(t, first) }
                        if (eps.isNotEmpty()) seasons++
                        episodes += eps.size; stills += eps.count { it.still != null }
                        if (eps.isNotEmpty() && eps.count { it.still != null } * 2 >= eps.size) withStills++
                        if (eps.isNotEmpty() && eps.count { it.name != null && !it.name.matches(Regex("(?i)(episode|الحلقة)[ ]*[0-9]+")) } * 2 >= eps.size) withNames++
                    }
                    Thread.sleep(300)
                }
                out.append(" · ${type.name.lowercase()} answered $asked of ${sample.size}: trailer $trailer, extras $extras, directors $directors")
                if (type == ContentType.SERIES) out.append(", status $status, first season read $seasons, mostly with pictures $withStills, mostly with names $withNames, episode pictures $stills of $episodes")
            }
            android.util.Log.i("GlintData", out.toString())
        } catch (e: Exception) {
            android.util.Log.w("GlintData", "pages failed ${e.javaClass.simpleName}")
        }
    }

    /**
     * Glint test builds only (2026-11-18, why the fill matches so few movies): for 40 unmatched
     * movies, what the provider's details say (its TMDB id, an original name) and whether TMDB knows
     * that original name. Counts only, under GlintData: "onames ...".
     */
    private fun sampleOriginalNames(app: android.app.Application) {
        try {
            val api = Session.api(app) ?: return
            val movies = kotlinx.coroutines.runBlocking { Session.all(api, ContentType.MOVIE) }
            val sample = movies.filter { Ratings.refOf(it.type, it.ratingId ?: it.id) == null && it.tmdb == null }.shuffled().take(40)
            var asked = 0; var withId = 0; var withOname = 0; var latin = 0; var tmdbFound = 0; var tvFound = 0
            for (m in sample) {
                val info = runCatching { kotlinx.coroutines.runBlocking { api.vodInfo(m.id) } }.getOrNull()
                asked++
                if (info?.tmdb != null || info?.imdb != null) withId++
                val o = info?.originalName?.trim().orEmpty()
                if (o.isNotEmpty() && o != m.name.trim()) {
                    withOname++
                    if (o.count { it in 'A'..'Z' || it in 'a'..'z' } >= 3) latin++
                    val year = info?.releaseDate?.let { Regex("(19|20)[0-9]{2}").find(it)?.value }
                    if (Tmdb.lookup(ContentType.MOVIE, o, year ?: m.year, m.image).outcome == Tmdb.Outcome.FOUND) tmdbFound++
                }
                // Filed under movies but a series at TMDB ("جوزي طلع مليونير")?
                if (Tmdb.lookup(ContentType.SERIES, m.name, m.year, m.image).outcome == Tmdb.Outcome.FOUND) tvFound++
                Thread.sleep(400)
            }
            android.util.Log.i("GlintData", "onames asked $asked, provider id $withId, original name $withOname (latin $latin), TMDB found by original name $tmdbFound, found as a series $tvFound")
        } catch (e: Exception) {
            android.util.Log.w("GlintData", "onames failed ${e.javaClass.simpleName}")
        }
    }
}
