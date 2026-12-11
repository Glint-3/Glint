package com.osama.xtreamtv

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.CopyOnWriteArraySet

/**
 * "Getting your new playlist ready" (owner approved 6 Dec 2026: mock-ups np-a..d): a playlist added on a TV that has a
 * family library code. The playlist is read, its titles decided here against the complete name list, and only the
 * films the TV does not hold yet are asked for by number ([LibraryCards]). Known titles never wait for the internet.
 *
 * One job at a time on its own background thread; the page watches [state] and the job goes on when the page is left.
 * Above [ASK_BYTES] it waits for "Download now" (the hotspot rule); "Later" leaves the rest to the daily update.
 * Logs counts only, never a playlist's name, the code or an address.
 */
object NewPlaylistJob {
    enum class Step { IDLE, READING, MATCHING, ASK, DOWNLOADING, HOME, READY, NO_INTERNET, NO_ROOM }

    class State(
        val step: Step,
        val titles: Int = 0,
        /** Titles whose film the TV already holds. */
        val known: Int = 0,
        /** Films to ask for (not held yet). */
        val newFilms: Int = 0,
        /** Titles the list could not decide (checked again every day). */
        val unknown: Int = 0,
        val bytesAll: Long = 0,
        val bytesDone: Long = 0,
        val posters: List<String> = emptyList(),
        /** Titles matched so far (the matching step's count). */
        val done: Int = 0,
    )

    /** About what one film's details weigh on the wire (6 Dec: 21,295 films in about 6 MB). */
    const val BYTES_PER_FILM = 300L
    /** Asks first above this (owner's hotspot rule). */
    const val ASK_BYTES = 5L * 1_048_576
    /** Frames on the page's wall. */
    private const val WALL = 15

    @Volatile var state = State(Step.IDLE)
        private set
    val watchers = CopyOnWriteArraySet<(State) -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var thread: Thread? = null
    @Volatile private var cancelled = false
    @Volatile private var toFetch: List<String> = emptyList()
    /** TEST: decide every title afresh (not its kept link) and compare each answer with the last such run (np_answers.txt). */
    @Volatile var freshForTest = false
    /** Test builds: titles whose name holds one of these words (lower case) log what the matching saw. */
    @Volatile var traceForTest: List<String>? = null

    private fun set(s: State) { state = s; main.post { for (w in watchers) w(s) } }

    /** A playlist was just added on a TV with a family code (and a library that can be reached): the page is shown. */
    fun wanted(context: Context): Boolean = LibraryCode.saved(context) != null && LibraryCode.server(context).isNotEmpty()

    fun start(context: Context) {
        val app = context.applicationContext
        if (thread?.isAlive == true) return
        cancelled = false; shownForTest = false
        set(State(Step.READING))
        thread = Thread({ runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }; run(app) }, "new-playlist").apply { isDaemon = true; start() }
    }

    private fun run(app: Context) {
        val t0 = SystemClock.uptimeMillis()
        try {
            val api = Session.api(app) ?: return set(State(Step.NO_INTERNET))
            val items = kotlinx.coroutines.runBlocking { Session.all(api, ContentType.MOVIE) + Session.all(api, ContentType.SERIES) }
            val tRead = SystemClock.uptimeMillis()
            set(State(Step.MATCHING, titles = items.size))
            val code = LibraryCode.saved(app) ?: return set(State(Step.READY, titles = items.size))
            val server = LibraryCode.server(app)
            // The complete list first, when this TV does not hold it yet (a code given before the list existed).
            if (!Format2Store.ready(Ratings.db.writableDatabase)) runCatching { LibraryList.ensure(app, server, code, paused = { RatingsFill.videoBusy() }, cancelled = { cancelled }) }
            // Decided here, title by title, against what the matching uses now (the complete list once it is in).
            val pl = Prefs(app).activeId
            val refOf = HashMap<StreamItem, String>()
            // Faster than title by title in the playlist's order (emulator 6 Dec: 0.66 -> 0.23 ms a film): titles in
            // name-group order, through a reader of its own with a bigger cache, let go after this step.
            // The wall's first posters before anything is matched: films this TV already holds for its playlists.
            val wallStart = runCatching { postersOf(Ratings.db.readableDatabase.rawQuery("SELECT DISTINCT ref FROM titles WHERE ref LIKE 'tmdb/%' ORDER BY random() LIMIT 60", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }).take(WALL) }.getOrDefault(emptyList())
            set(State(Step.MATCHING, titles = items.size, posters = wallStart))
            val src: CombinedClues? = Format2Store.clues(Ratings.db.writableDatabase, 2048)?.let { CombinedClues(it) }
            // Each title's group worked out once: sortedBy would work it out again at every comparison
            // (about 900,000 times for 29,000 titles: 75 s on the emulator, 6 Dec).
            val tGroup = SystemClock.uptimeMillis()
            // The bar by measured time (emulator 7 Dec, build 403: groups 3.3 s, posters 11.3 s, titles 14.2 s; on the
            // TV the bar stood at 0% for 20 s): groups the first 15%, posters to 40%, the titles the rest.
            val n = items.size.coerceAtLeast(1)
            val atGroups = (n * 0.15).toInt(); val atPosters = (n * 0.4).toInt()
            val keyed = ArrayList<Pair<Int, StreamItem>>(items.size)
            for ((i, it) in items.withIndex()) {
                if (i % 1000 == 0 && !cancelled) set(State(Step.MATCHING, titles = items.size, done = (atGroups.toLong() * i / n).toInt(), posters = wallStart))
                // The name tidied as the matching tidies it (with the year): remembered, the matching does not do it again.
                keyed.add((Harvest.nameKey(it.type.name, Versions.cleaned(it.name, it.year).first)?.let(Format2::group) ?: -1) to it)
            }
            val sorted = keyed.sortedBy { it.first }.map { it.second }
            // Every poster answered first, the list's pieces in their own order (TV 7 Dec: one at a time, 72 s -> 205 s).
            val tSorted = SystemClock.uptimeMillis(); var tOwn = 0L
            val posterOf: Map<String, String?>? = src?.let { s -> s.posters(sorted.mapNotNull { Harvest.posterFileOf(it.image) }) { x ->
                if (tOwn == 0L && x >= 0.2f) tOwn = SystemClock.uptimeMillis()
                if (!cancelled) set(State(Step.MATCHING, titles = items.size, done = atGroups + ((atPosters - atGroups) * x).toInt(), posters = wallStart)) } }
            val groupMs = SystemClock.uptimeMillis() - tGroup
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "matching laps: sort ${tSorted - tGroup} ms, own posters ${if (tOwn > 0) tOwn - tSorted else -1} ms, list posters ${if (tOwn > 0) SystemClock.uptimeMillis() - tOwn else -1} ms")
            var kept = 0L; var decide = 0L
            // The wall fills while matching runs (TV 7 Dec: a minute of empty grey frames): posters of films this TV
            // already holds, from the answers found so far.
            val early = ArrayList<String>(wallStart); val tried = HashSet<String>()
            for ((i, item) in sorted.withIndex()) {
                if (cancelled) return
                if (i % 500 == 0) {
                    if (early.size < WALL) for (r in refOf.values) { if (early.size >= WALL || tried.size >= 400) break; if (tried.add(r)) postersOf(listOf(r)).firstOrNull()?.let { early.add(it) } }
                    set(State(Step.MATCHING, titles = items.size, done = atPosters + (i.toLong() * (n - atPosters) / n).toInt(), posters = early.toList()))
                }
                val k0 = System.nanoTime()
                val type = item.type
                val keptRef = if (BuildConfig.GLINT_TEST && freshForTest) null else pl?.let { Ratings.fillState("$it:${type.name}:${item.id}").second?.takeIf { r -> r.startsWith("tmdb/") } }
                val k1 = System.nanoTime(); kept += k1 - k0
                val ref = keptRef ?: if (type != ContentType.MOVIE && type != ContentType.SERIES) null else runCatching {
                    val hint = item.categoryIds.firstNotNullOfOrNull { Versions.categoryYearOf["${type.name}:$it"] }
                    val file = Harvest.posterFileOf(item.image)
                    val got = if (src != null) Harvest.decide(type, item.name, item.year, file, hint, { f -> if (posterOf != null && posterOf.containsKey(f)) posterOf[f] else src.poster(f) }, src::names, Harvest.providerRating(item.rating))
                    else Harvest.decide(type, item.name, item.year, file, hint, Clues::poster, Clues::names, Harvest.providerRating(item.rating))
                    if (BuildConfig.GLINT_TEST && src != null) traceForTest?.let { words -> if (words.any { item.name?.lowercase()?.contains(it) == true }) trace(type, item, file, hint, got, posterOf, src) }
                    got?.first
                }.getOrNull()
                decide += System.nanoTime() - k1
                ref?.let { refOf[item] = it }
            }
            set(State(Step.MATCHING, titles = items.size, done = items.size, posters = early.toList()))
            val tMatch = SystemClock.uptimeMillis()
            val refs = refOf.values.toSet()
            val held = Ratings.db.worksHeld(refs)
            val known = refOf.values.count { it in held }
            val newRefs = refs.filter { it !in held }
            val unknown = items.size - refOf.size
            val posters = (early + postersOf(held.filter { it !in tried }.take(80))).distinct()
            val bytes = newRefs.size * BYTES_PER_FILM
            val laps = "read ${tRead - t0} ms, match ${tMatch - tRead} ms (groups $groupMs, kept links ${kept / 1_000_000}, decide ${decide / 1_000_000}), held and posters ${SystemClock.uptimeMillis() - tMatch} ms"
            Diag.log("library", "new playlist: ${items.size} titles, $known known, ${newRefs.size} new films, $unknown not known yet; $laps")
            if (BuildConfig.GLINT_TEST && freshForTest) runCatching { compareAnswers(app, items, refOf) }
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "new playlist: ${items.size} titles, $known known, ${newRefs.size} new films, $unknown not known yet; $laps")
            val base = State(Step.MATCHING, items.size, known, newRefs.size, unknown, bytes, 0, posters)
            toFetch = newRefs
            when {
                newRefs.isEmpty() -> home(base)
                bytes > ASK_BYTES -> set(base.copy(Step.ASK))
                else -> download(app, base)
            }
        } catch (e: Exception) {
            Diag.log("library", "new playlist failed: ${e.javaClass.simpleName}")
            set(state.copy(Step.NO_INTERNET))
        }
    }

    /** TEST: the page shown in one state with the mock-ups' numbers and this TV's posters; nothing is matched or downloaded. */
    @Volatile private var shownForTest = false
    fun showForTest(which: String) {
        if (!BuildConfig.GLINT_TEST || thread?.isAlive == true) return
        val posters = runCatching { postersOf(Ratings.db.readableDatabase.rawQuery("SELECT DISTINCT ref FROM titles WHERE ref LIKE 'tmdb/%' ORDER BY random() LIMIT 60", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }) }.getOrDefault(emptyList())
        val mb = 1_048_576L
        shownForTest = true; toFetch = emptyList()
        set(when (which) {
            "ask" -> State(Step.ASK, 24_750, 15_210, 6_085, 3_455, 9 * mb, 0, posters.take(9))
            "nointernet" -> State(Step.NO_INTERNET, 24_750, 19_830, 1_465, 3_455, 2 * mb, 0, posters)
            "noroom" -> State(Step.NO_ROOM, 24_750, 19_830, 1_465, 3_455, 2 * mb, 0, posters)
            else -> State(Step.DOWNLOADING, 24_750, 19_830, 1_465, 3_455, 2 * mb + mb / 10, mb + mb / 5, posters.take(12))
        })
    }

    /** "Download now" on the ask (on the page's thread: the work goes to the job's thread). */
    fun downloadNow(context: Context) {
        val app = context.applicationContext
        val s = state
        if (shownForTest) { shownForTest = false; set(s.copy(Step.READY)); return }
        if (s.step != Step.ASK || thread?.isAlive == true) return
        thread = Thread({ download(app, s) }, "new-playlist").apply { isDaemon = true; start() }
    }

    /** "Later, on Wi-Fi" or leaving before the download: the matched titles work now, the rest at the daily update. */
    fun later() { if (state.step == Step.ASK) { cancelled = true; set(state.copy(Step.READY)) } }

    private fun download(app: Context, base: State) {
        val code = LibraryCode.saved(app) ?: return home(base)
        val server = LibraryCode.server(app)
        val packed = Format2Store.clues(Ratings.db.writableDatabase) ?: return home(base)
        if (!LibraryFetch.roomOk(app.filesDir, base.bytesAll * 4)) return set(base.copy(Step.NO_ROOM))
        set(base.copy(Step.DOWNLOADING))
        val per = runCatching { LibraryFetch.manifest2(server, code).cardsMax }.getOrDefault(50)
        val posters = ArrayList(base.posters)
        val r = LibraryCards.take(app, server, code, toFetch, packed, per, cancelled = { cancelled },
            progress = { done, all -> set(base.copy(Step.DOWNLOADING, bytesDone = base.bytesAll * done / all.coerceAtLeast(1), posters = ArrayList(posters))) },
            poster = { p -> if (posters.size < 40) posters.add(p) })
        if (r.taken == 0 && r.newer == 0 && r.gone == 0 && r.asked > 0) return set(base.copy(Step.NO_INTERNET, posters = posters))
        home(base.copy(Step.HOME, bytesDone = base.bytesAll, posters = posters))
    }

    private fun home(base: State) {
        set(base.copy(Step.HOME))
        RatingsFill.rebuild()
        set(base.copy(Step.READY, bytesDone = base.bytesAll))
    }

    /** Picture paths of films the TV holds, for the wall. */
    private fun postersOf(refs: Collection<String>): List<String> =
        refs.mapNotNull { ref -> runCatching { Ratings.db.art(ref)?.poster }.getOrNull()?.takeIf { it.startsWith("/") } }.take(40)

    private fun State.copy(step: Step, bytesDone: Long = this.bytesDone, posters: List<String> = this.posters) =
        State(step, titles, known, newFilms, unknown, bytesAll, bytesDone, posters, done)

    /** Test builds only: one title's evidence (no addresses: poster file names are the picture's own name). */
    private fun trace(type: ContentType, item: StreamItem, file: String?, hint: IntRange?, got: Pair<String, String>?, posterOf: Map<String, String?>?, src: CombinedClues) {
        val kind = if (type == ContentType.MOVIE) "MOVIE" else "SERIES"
        val clean = Versions.cleaned(item.name ?: "", item.year).first
        val hits = Harvest.nameKey(kind, clean)?.let { k -> src.names(k).joinToString(" ") { "${it.ref}/${it.year}/s${it.sure}/r${it.rating}" } }
        val own = file?.let { RowOwnClues.poster(it) }
        android.util.Log.i("GlintTrace", "'${item.name}' year=${item.year} hint=$hint file=${file?.take(12)} bulk=${file?.let { posterOf?.get(it) }} one=${file?.let { src.poster(it) }} own=$own -> $got; names[$clean]: $hits")
    }

    /** TEST: each title's answer (type:id -> film or -) against the last fresh run; only counts and film numbers are logged. */
    private fun compareAnswers(app: android.content.Context, items: List<StreamItem>, refOf: Map<StreamItem, String>) {
        val f = java.io.File(app.filesDir, "np_answers.txt")
        // Kept with each title's name: a provider may give an item number to another title between two runs (TV 7 Dec:
        // "Bee Movie" and "Bee Movie (1986)" swapped numbers and showed as a changed answer). Those are counted apart.
        val now = items.associate { "${it.type.name}:${it.id}" to ((refOf[it] ?: "-") to (it.name ?: "").replace('\t', ' ').replace('\n', ' ')) }
        val old = if (f.exists()) f.readLines().mapNotNull { l -> l.split('\t').takeIf { it.size >= 2 }?.let { it[0] to (it[1] to it.getOrNull(2)) } }.toMap() else emptyMap()
        if (old.isNotEmpty()) {
            var same = 0; var lost = 0; var gained = 0; var other = 0; var moved = 0; val ex = ArrayList<String>()
            for ((k, nv) in now) { val (v, name) = nv; val (o, oldName) = old[k] ?: continue
                if (oldName != null && oldName != name) { moved++; continue }
                when { o == v -> same++; v == "-" -> { lost++; if (ex.size < 8) ex.add("lost $o") }; o == "-" -> { gained++; if (ex.size < 8) ex.add("gained $v") }; else -> { other++; if (ex.size < 8) ex.add("$o -> $v") } } }
            android.util.Log.i("GlintLibrary", "answers against the last fresh run: $same same, $other a different film, $lost lost, $gained gained, $moved numbers now another title; ${ex.joinToString()}")
        } else android.util.Log.i("GlintLibrary", "answers saved (${now.size}); the next fresh run compares")
        f.writeText(now.entries.joinToString("\n") { "${it.key}\t${it.value.first}\t${it.value.second}" })
    }
}
