package com.osama.xtreamtv

import android.os.SystemClock
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.Calendar
import java.util.TimeZone
import java.util.zip.GZIPInputStream

/**
 * Taking in the shared library (plan y17 stage two, slice B; keeper/FORMAT.md "Match layer").
 *
 * The TV never copies the library's 138,000 cards. It reads the match layer once against ITS playlist
 * and keeps only what its own titles can hit: the name keys and poster files they could match, the
 * films those clues point at, their facts, pictures and scores. Then the app's own fill matches every
 * title through Harvest.decide (sure and likely tiers, the check against the provider's number), as a
 * restored library file does (Library.import). There is no second matching rule.
 *
 * - The keys a title can be asked under: Harvest.nameKey of its cleaned name and of every other
 *   reading Harvest.decide tries (Versions.otherReadings); its poster as an 8-letter code.
 * - A film is taken when one of its title / translation keys or poster codes matches; every film
 *   sharing a matched key is taken, so "several films of one name" stays visible to decide.
 *   Alternative titles (`na`) are not used: the bench (24 Nov) measured them as more wrong than right.
 * - A library made with another name rule: its name keys are skipped (posters and facts only).
 * - All writes go to the TV's one writer (Ratings.saver), in large transactions.
 * - Waits while a video starts or buffers ([paused]).
 * Logs counts and times only: never a name, a code or an address.
 */
internal object LibraryImport {

    class Keys(
        /** 'm' / 's' -> the cleaned names (without "KIND|") the playlist's titles can be asked under. */
        val names: Map<Char, Set<String>>,
        /** 'm' / 's' -> poster code (8 letters) -> the playlist's full poster files with that code. */
        val posters: Map<Char, Map<String, List<String>>>,
    ) {
        /**
         * The writing systems (Unicode blocks of the first letter) of the playlist's keys. A daily card's translated
         * title in a script the playlist has none of can never match, so its key is not made (TV check 28 Nov: the
         * daily plans took 41 s of processor time, mostly making keys of other languages' titles).
         */
        val blocks: Set<Character.UnicodeBlock> by lazy {
            val out = HashSet<Character.UnicodeBlock>()
            for (set in names.values) for (k in set) blockOf(k)?.let { out.add(it) }
            out
        }
    }

    /** The Unicode block of a text's first letter (null when it has none). Plain. */
    fun blockOf(s: String): Character.UnicodeBlock? {
        for (c in s) if (Character.isLetter(c)) return Character.UnicodeBlock.of(c)
        return null
    }

    fun kindOf(t: ContentType) = if (t == ContentType.MOVIE) 'm' else 's'
    fun kindName(k: Char) = if (k == 'm') "MOVIE" else "SERIES"

    /** "m603" -> "tmdb/movie/603", "s1399" -> "tmdb/show/1399". */
    fun refOf(id: String): String = (if (id[0] == 'm') "tmdb/movie/" else "tmdb/show/") + id.substring(1)

    /** What the playlist's titles can be matched under (plain; unit tested). */
    /**
     * The playlist's name keys and poster codes. TV check 28 Nov: 102 s on one core of an Android 10 TV for 29,434
     * titles, so the titles are split over the TV's cores (at most 4), each part kept on its own and joined at the
     * end (the name rules only read shared tables). [counted] gets (done, all) about every 1,000 titles.
     */
    /** Where the playlist's keys are kept, in the library's folder (removed with it). */
    const val KEYS_FILE = "playlist-keys2.gz"
    /** Test builds only (the LIBRARY broadcast's heap_stages): the live heap after each import step, in the log. */
    @Volatile var heapPerStageForTests = false

    fun keysOf(items: Collection<StreamItem>, counted: (Int, Int) -> Unit = { _, _ -> }): Keys {
        val list = items.filter { it.type != ContentType.LIVE }
        val cores = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 2)   // one core left for the screen (page, wall); 2: fewer short-lived scraps at once
        if (cores == 1 || list.size < 2_000) {
            val names = hashMapOf<Char, MutableSet<String>>('m' to HashSet(), 's' to HashSet())
            val posters = hashMapOf<Char, MutableMap<String, MutableList<String>>>('m' to HashMap(), 's' to HashMap())
            keysPart(list, null, list.size, counted, names, posters)
            return Keys(names, posters)
        }
        // TV check 28 Nov (heap peak 150 MB): the parts write into the same shared sets, never four copies joined later.
        val names = hashMapOf<Char, MutableSet<String>>('m' to java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>()), 's' to java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>()))
        val posters = hashMapOf<Char, MutableMap<String, MutableList<String>>>('m' to java.util.concurrent.ConcurrentHashMap(), 's' to java.util.concurrent.ConcurrentHashMap())
        val done = java.util.concurrent.atomic.AtomicInteger()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(cores)
        try {
            list.chunked((list.size + cores - 1) / cores).map { part ->
                pool.submit {
                    runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                    keysPart(part, done, list.size, counted, names, posters)
                }
            }.forEach { f -> try { f.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e } }
            return Keys(names, posters)
        } finally { pool.shutdownNow() }
    }

    /**
     * The playlist's keys, remembered per title on the TV (TV check 28 Nov: 63 s for 29,434 titles on an Android 10 TV,
     * and the provider adds titles every day, so a whole-list key would mean all of it again daily). Each title's
     * keys are kept under a hash of what they depend on (type, id, name, year, picture); only titles new or changed
     * since are made, on up to 2 background threads, and titles gone from the playlist drop out of the file.
     */
    fun keysCached(file: File, items: Collection<StreamItem>, threads: Int = 2, counted: (Int, Int) -> Unit = { _, _ -> }): Keys {
        // TV build 91: ~40 MB live during this step (a map of entries, a list of the missing ones, a second map of the
        // made ones, then the sets). Now nothing is held twice: each title's keys go straight into the shared sets and
        // into the new file as they are found or made; only the old file's entries are held.
        val old = loadKeyCache(file)
        val names = hashMapOf<Char, MutableSet<String>>('m' to java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>()), 's' to java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>()))
        val posters = hashMapOf<Char, MutableMap<String, MutableList<String>>>('m' to java.util.concurrent.ConcurrentHashMap(), 's' to java.util.concurrent.ConcurrentHashMap())
        val all = items.count { it.type != ContentType.LIVE }
        val done = java.util.concurrent.atomic.AtomicInteger()
        val made = java.util.concurrent.atomic.AtomicInteger()
        val part = File(file.path + ".part")
        val writer = runCatching {
            val w = java.util.zip.GZIPOutputStream(part.outputStream().buffered(64 * 1024)).bufferedWriter(Charsets.UTF_8)
            w.write(CACHE_HEAD); w.newLine(); w
        }.getOrNull()
        fun take(h: Long, e: KeyEntry) {
            names.getValue(e.kind).addAll(e.keys)
            e.poster?.let { f ->
                val l = posters.getValue(e.kind).let { m -> (m as java.util.concurrent.ConcurrentHashMap).computeIfAbsent(f.take(8)) { java.util.Collections.synchronizedList(ArrayList(1)) } }
                synchronized(l) { if (f !in l) l.add(f) }
            }
            if (writer != null) synchronized(writer) {
                writer.write(h.toString()); writer.write("\t"); writer.write(e.kind.toString()); writer.write("\t")
                writer.write(e.keys.joinToString("\u001f")); writer.write("\t"); writer.write(e.poster ?: ""); writer.newLine()
            }
        }
        fun one(item: StreamItem) {
            if (item.type == ContentType.LIVE) return
            val h = itemHash(item)
            val e = old?.get(h)
            take(h, e ?: entryOf(item).also { made.incrementAndGet() })
            if (done.incrementAndGet() % 1_000 == 0) counted(done.get(), all)
        }
        val list = items as? List<StreamItem> ?: items.toList()
        val n = threads.coerceAtLeast(1)
        if (n == 1 || list.size < 2_000) {
            for (item in list) one(item)
        } else {
            val pool = java.util.concurrent.Executors.newFixedThreadPool(n)
            try {
                list.chunked((list.size + n - 1) / n).map { chunk ->
                    pool.submit {
                        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                        for (item in chunk) one(item)
                    }
                }.forEach { f -> try { f.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e } }
            } finally { pool.shutdownNow() }
        }
        runCatching { writer?.close() }
        // The file is replaced only when something changed (a title made, or titles gone from the playlist).
        if (writer != null && (made.get() > 0 || old == null || old.size != done.get())) { file.delete(); if (!part.renameTo(file)) part.delete() } else part.delete()
        return Keys(names, posters)
    }

    /** One title's keys: its kind, the name keys it can be asked under, its TMDB-shaped poster file. */
    class KeyEntry(val kind: Char, val keys: List<String>, val poster: String?)

    /** What a title's keys depend on, as one number. Plain. */
    fun itemHash(it: StreamItem): Long {
        var h = 1125899906842597L
        for (s in arrayOf(it.type.name, it.id, it.name, it.year ?: "", it.image ?: "")) { for (c in s) h = 31 * h + c.code; h = 31 * h + 7 }
        return h
    }

    /** The keys of one title (the same rules as [keysOf]). Plain. */
    fun entryOf(item: StreamItem): KeyEntry {
        val k = kindOf(item.type)
        val kind = kindName(k)
        val out = LinkedHashSet<String>()
        fun add(n: String) { Harvest.nameKey(kind, n)?.let { out.add(it.substringAfter('|')) } }
        val (clean, _) = Versions.cleaned(item.name, item.year)
        add(clean)
        for ((n, _) in Versions.otherReadings(clean)) add(n)
        return KeyEntry(k, out.toList(), Harvest.posterFileOf(item.image)?.takeIf { it.length >= 8 })
    }

    fun keysFromEntries(entries: Collection<KeyEntry>): Keys {
        val names = hashMapOf<Char, MutableSet<String>>('m' to HashSet(), 's' to HashSet())
        val posters = hashMapOf<Char, MutableMap<String, MutableList<String>>>('m' to HashMap(), 's' to HashMap())
        for (e in entries) {
            names.getValue(e.kind).addAll(e.keys)
            e.poster?.let { f -> posters.getValue(e.kind).getOrPut(f.take(8)) { ArrayList(1) }.let { l -> if (f !in l) l.add(f) } }
        }
        return Keys(names, posters)
    }

    private val CACHE_HEAD get() = "keys-v2-${Harvest.NAME_RULE_VERSION}"

    /** gzip lines: the head, then "hash<TAB>kind<TAB>key<US>key...<TAB>poster". */
    fun saveKeyCache(file: File, map: Map<Long, KeyEntry>) = runCatching {
        val part = File(file.path + ".part")
        java.util.zip.GZIPOutputStream(part.outputStream().buffered(64 * 1024)).bufferedWriter(Charsets.UTF_8).use { w ->
            w.write(CACHE_HEAD); w.write("\n")
            for ((h, e) in map) { w.write("$h\t${e.kind}\t${e.keys.joinToString("\u001f")}\t${e.poster ?: ""}\n") }
        }
        file.delete()
        if (!part.renameTo(file)) { part.delete(); error("keys not kept") }
    }.isSuccess

    fun loadKeyCache(file: File): HashMap<Long, KeyEntry>? = runCatching {
        if (!file.isFile) return null
        java.util.zip.GZIPInputStream(file.inputStream().buffered(64 * 1024)).bufferedReader(Charsets.UTF_8).use { r ->
            if (r.readLine() != CACHE_HEAD) return null
            val out = HashMap<Long, KeyEntry>()
            while (true) {
                val ln = r.readLine() ?: break
                val p = ln.split('\t')
                if (p.size < 4 || p[1].length != 1) continue
                val h = p[0].toLongOrNull() ?: continue
                val c = p[1][0].takeIf { it == 'm' || it == 's' } ?: continue
                out[h] = KeyEntry(c, if (p[2].isEmpty()) emptyList() else p[2].split('\u001f'), p[3].ifEmpty { null })
            }
            out
        }
    }.getOrNull()

    private fun keysPart(items: List<StreamItem>, done: java.util.concurrent.atomic.AtomicInteger?, all: Int, counted: (Int, Int) -> Unit,
                         names: Map<Char, MutableSet<String>>, posters: Map<Char, MutableMap<String, MutableList<String>>>) {
        var mine = 0
        for (item in items) {
            if (++mine % 1_000 == 0) counted(done?.addAndGet(1_000) ?: mine, all)
            if (item.type == ContentType.LIVE) continue
            val k = kindOf(item.type)
            val kind = kindName(k)
            val set = names.getValue(k)
            fun add(n: String) { Harvest.nameKey(kind, n)?.let { set.add(it.substringAfter('|')) } }
            val (clean, _) = Versions.cleaned(item.name, item.year)
            add(clean)
            for ((n, _) in Versions.otherReadings(clean)) add(n)
            Harvest.posterFileOf(item.image)?.let { f -> if (f.length >= 8) {
                val map = posters.getValue(k)
                val l = if (map is java.util.concurrent.ConcurrentHashMap) map.computeIfAbsent(f.take(8)) { java.util.Collections.synchronizedList(ArrayList(1)) } else map.getOrPut(f.take(8)) { ArrayList(1) }
                synchronized(l) { if (f !in l) l.add(f) }
            } }
        }
    }

    class MatchLine(val id: String, val year: Int, val n: List<String>, val nt: List<String>, val na: List<String>, val posters: List<String>)

    /** One line of a match file (FORMAT.md): id, year, n, nt, na (U+001F between keys), poster codes (commas). */
    fun parseMatch(line: String): MatchLine? {
        val p = line.split('\t')
        if (p.size < 6 || p[0].length < 2 || (p[0][0] != 'm' && p[0][0] != 's')) return null
        fun keys(s: String) = if (s.isEmpty()) emptyList() else s.split('\u001f').filter { it.isNotEmpty() }
        return MatchLine(p[0], p[1].toIntOrNull() ?: 0, keys(p[2]), keys(p[3]), keys(p[4]), if (p[5].isEmpty()) emptyList() else p[5].split(','))
    }

    class Found {
        val names = ArrayList<RatingsDb.LibraryName>()
        val posters = ArrayList<Pair<String, String>>()
        val ids = LinkedHashSet<String>()
        val years = HashMap<String, Int>()
    }

    /** No Arabic letters: a translated title in Latin letters (Arabic ones decide alone well: bench 25 Nov). */
    fun latinOnly(key: String) = key.none { it in '\u0600'..'\u06FF' }

    /** Adds what one match line brings for this playlist to [into] (plain; unit tested). */
    fun scan(line: MatchLine, keys: Keys, useNames: Boolean, into: Found) {
        val k = line.id[0]
        val ref = refOf(line.id)
        var taken = false
        if (useNames) {
            val set = keys.names[k].orEmpty()
            for (key in line.n) if (key in set) {
                into.names.add(RatingsDb.LibraryName("${kindName(k)}|$key", ref, line.year, 0))
                taken = true
            }
            // A translated title in Latin letters (a French or Spanish title of another film) is wrong one
            // time in three when it decides alone (bench 25 Nov, hold-out agreed): it helps with a year only.
            for (key in line.nt) if (key in set && key !in line.n) {
                into.names.add(RatingsDb.LibraryName("${kindName(k)}|$key", ref, line.year, 0, if (latinOnly(key)) RatingsDb.CLUE_PROVIDER_SURE else RatingsDb.CLUE_TMDB))
                taken = true
            }
        }
        val codes = keys.posters[k].orEmpty()
        for (code in line.posters) codes[code]?.let { files -> for (f in files) into.posters.add(f to ref); taken = true }
        if (taken) { into.ids.add(line.id); into.years[line.id] = line.year }
    }

    /** "2026-12-01" -> that day at 00:00 UTC in ms; null when it is not a date (no java.time on Android 6). */
    fun dayMs(s: String?): Long? {
        if (s == null || s.length < 10) return null
        val y = s.substring(0, 4).toIntOrNull() ?: return null
        val m = s.substring(5, 7).toIntOrNull() ?: return null
        val d = s.substring(8, 10).toIntOrNull() ?: return null
        return Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { clear(); set(y, m - 1, d) }.timeInMillis
    }

    private fun str(o: JSONObject, k: String): String? = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotEmpty() && it != "null" }

    /**
     * The art rows of a card, by the app's rules (Harvest.choose, the logo language rule, owner 17 Nov):
     * logo in Arabic for an Arabic title, Turkish for a Turkish one, English for every other (its own
     * language last); the Arabic row prefers Arabic. Stories come with the title page (slice 3).
     */
    fun artOf(card: JSONObject): Pair<RatingsDb.ArtRow, RatingsDb.ArtRow> {
        val own = str(card, "l") ?: ""
        val logos = card.optJSONObject("g")
        val posters = card.optJSONObject("p")
        val main = str(card, "pm")
        val backdrop = str(card, "b")?.let { "/$it.jpg" }
        fun logo(wanted: List<String>) = wanted.firstNotNullOfOrNull { w -> logos?.let { str(it, w) } }?.let { "/$it.png" }
        fun poster(wanted: List<String>): String? {
            val first = wanted.first()
            val inLang = posters?.optJSONArray(first)?.optString(0)?.takeIf { it.isNotEmpty() && it != "null" }
            return (if (first == "en") main ?: inLang else inLang ?: main)?.let { "/$it.jpg" }
        }
        val ordinary = when (own) { "ar" -> listOf("ar", "en"); "tr" -> listOf("tr", "en"); else -> listOfNotNull("en", own.takeIf { it.isNotEmpty() && it != "en" }) }
        val arabic = listOf("ar", "en")
        return RatingsDb.ArtRow(backdrop, logo(ordinary), poster(ordinary), null, GlintArt.RULES) to
            RatingsDb.ArtRow(backdrop, logo(arabic), poster(arabic), null, GlintArt.RULES)
    }

    /** A card's facts (without scores) as the TV keeps them. */
    fun workOf(card: JSONObject, ref: String): RatingsDb.LibraryWork {
        val names = card.optJSONArray("n")
        return RatingsDb.LibraryWork(
            ref, card.optInt("y"), card.optInt("r"), str(card, "l"), names?.optString(0)?.takeIf { it.isNotEmpty() && it != "null" },
            str(card, "st"), card.optInt("ss"), card.optInt("ep"), dayMs(str(card, "na_d")), dayMs(str(card, "la_d")), card.optInt("col"),
            null, null, 0L,
            str(card, "yt")?.takeIf { it.length == 11 }?.let { "https://www.youtube.com/watch?v=$it" },
        )
    }

    /** The id a show or scores line starts with ({"id":"m603",...}), read without parsing the line. */
    fun idOfLine(line: String): String? {
        if (!line.startsWith("{\"id\":\"")) return null
        val end = line.indexOf('"', 7)
        return if (end > 7) line.substring(7, end) else null
    }

    /** A file's lines, each to [each]; the file is closed even when [each] throws. */
    private inline fun forLines(f: File, each: (String) -> Unit) {
        BufferedReader(InputStreamReader(GZIPInputStream(f.inputStream().buffered(64 * 1024), 64 * 1024), Charsets.UTF_8), 64 * 1024).use { r ->
            while (true) { val ln = r.readLine() ?: break; if (ln.isNotEmpty()) each(ln) }
        }
    }

    class Result(val titles: Int, val films: Int, val nameClues: Int, val posterClues: Int, val scores: Int, val ms: Map<String, Long>, val nameRuleDiffers: Boolean)

    /**
     * Takes in a downloaded library for the playlist's [items]. Off the screen's thread. [progress] gets
     * (step, done, of) for the screen; [paused] is asked often (a video playing).
     */
    fun run(
        dir: File, m: LibraryFetch.Manifest, items: Collection<StreamItem>,
        paused: () -> Boolean = { RatingsFill.videoBusy() },
        progress: (String, Int, Int, Int) -> Unit = { _, _, _, _ -> },
        /** Each taken film's poster (its picture path), most popular first: the page shows the first few. */
        poster: (String) -> Unit = {},
    ): Result {
        // Its writes wait for the TV's one writer: started on that thread, it would wait for itself forever.
        check(Thread.currentThread().name != SAVER_NAME) { "LibraryImport.run on the writer thread" }
        check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) { "LibraryImport.run on the screen thread" }
        fun waitWhilePaused() { while (paused()) Thread.sleep(500) }
        val ms = LinkedHashMap<String, Long>()
        var t = SystemClock.uptimeMillis()
        fun lap(name: String) {
            val now = SystemClock.uptimeMillis(); ms[name] = now - t
            // Test builds, on request: what each step leaves held (a collection first; not counted in the step's time).
            if (heapPerStageForTests) {
                val rt = Runtime.getRuntime(); repeat(2) { System.gc(); Thread.sleep(200) }
                android.util.Log.i("GlintLibrary", "heap after $name: ${(rt.totalMemory() - rt.freeMemory()) / 1_048_576} MB")
            }
            t = SystemClock.uptimeMillis()
        }
        if (heapPerStageForTests) lap("start")

        // One helper thread: the library page is on screen and must stay smooth (TV build 91: "the page lagging").
        var keys: Keys? = keysCached(File(dir, KEYS_FILE), items, threads = 1) { done, all -> progress("keys", done, all, 0) }
        lap("keys")
        val useNames = m.nameRule == Harvest.NAME_RULE_VERSION
        if (!useNames) Diag.log("library", "name rule differs: library ${m.nameRule}, app ${Harvest.NAME_RULE_VERSION}; name clues skipped")

        val found = Found()
        m.match.forEachIndexed { i, path ->
            var n = 0
            forLines(File(dir, path)) { ln ->
                parseMatch(ln)?.let { scan(it, keys!!, useNames, found) }
                if (++n % 4000 == 0) { waitWhilePaused(); progress("match", found.ids.size, 0, found.ids.size) }
            }
            progress("match", found.ids.size, 0, found.ids.size)
        }
        lap("match")
        keys = null   // the playlist's keys are done with (kept on the TV for the daily update): out of memory now

        // L1 (TV check 28 Nov: heap peak 146 of 192 MB on an Android 10 TV): the scores are read first, the name and
        // poster clues written and let go, then the show files are read and their works written in pieces of 2,000,
        // so the matched films and their pictures are never all held at once.
        val ratingOf = HashMap<String, Int>()
        class Score(val imdb: String?, val rt: Int?, val at: Long)
        val scoreOf = HashMap<String, Score>()
        m.scores?.let { path ->
            forLines(File(dir, path)) { ln ->
                val id = idOfLine(ln)
                if (id != null && id in found.ids) runCatching {
                    val o = JSONObject(ln)
                    o.optInt("v").takeIf { it > 0 }?.let { ratingOf[refOf(id)] = it }
                    if (m.scoresPublished) {
                        val imdb = if (o.isNull("imdb")) null else o.optDouble("imdb", Double.NaN).takeIf { !it.isNaN() && it > 0 }?.let { "%.1f".format(java.util.Locale.US, it) }
                        val rt = if (o.isNull("rt")) null else o.optInt("rt", -1).takeIf { it in 0..100 }
                        // Dated by the critics' date or the library's own date, the older of the two; never
                        // "now", so a score of unknown age never beats the TV's own reads (independent review).
                        val rtd = o.optLong("rtd", 0L) * 1000
                        val at = listOf(rtd, m.madeMs).filter { it > 0 }.minOrNull() ?: 0L
                        if (imdb != null || rt != null) scoreOf[id] = Score(imdb, rt, at)
                    }
                }
            }
        }
        lap("scores")


        // Owner, 28 Nov (the poster wall stayed grey until the end): the show files are read right after the scores, so
        // the most popular matched titles' posters reach the page within seconds of the matching; the clues after.
        val db = Ratings.db
        var scored = 0
        val seen = HashSet<String>(found.ids.size * 2)
        // As Restore and Undo: no swap of the library while these pieces are written (independent review).
        RatingsFill.exclusive {
            val works = ArrayList<RatingsDb.LibraryWork>(2000)
            val art = ArrayList<Pair<String, RatingsDb.ArtRow>>(4000)
            fun flush() {
                if (works.isEmpty()) return
                waitWhilePaused()
                val w = ArrayList(works); val a = ArrayList(art)
                Ratings.saver.submit { db.putLibraryWorks(w, a) }.get()
                works.clear(); art.clear()
            }
            m.show.forEachIndexed { i, path ->
                var n = 0
                forLines(File(dir, path)) { ln ->
                    val id = idOfLine(ln)
                    if (id != null && id in found.ids && seen.add(id)) runCatching {
                        val card = JSONObject(ln)
                        val ref = refOf(id)
                        var w = workOf(card, ref)
                        scoreOf[id]?.let { sc -> w = RatingsDb.LibraryWork(w.ref, w.year, w.minutes, w.lang, w.name, w.status, w.seasons, w.episodes, w.nextAir, w.lastAir, w.coll, sc.imdb, sc.rt, sc.at, w.trailer); scored++ }
                        works.add(w)
                        val (plain, ar) = artOf(card)
                        art.add(ref to plain); art.add("$ref|ar" to ar)
                        plain.poster?.let(poster)
                        if (works.size >= 2000) { flush(); progress("write", seen.size, found.ids.size, found.ids.size) }
                    }
                    if (++n % 4000 == 0) waitWhilePaused()
                }
                progress("write", seen.size, found.ids.size, found.ids.size)
            }
            flush()
        }
        scoreOf.clear()
        lap("show and write")

        // The TV's one writer, in large pieces (a video starting waits between them).
        var cluesDone = 0
        for (part in found.names.chunked(5000)) {
            progress("clues", cluesDone, found.names.size, found.ids.size); cluesDone += part.size
            waitWhilePaused()
            val withRating = part.map { n -> ratingOf[n.ref]?.let { RatingsDb.LibraryName(n.key, n.ref, n.year, it, n.sure) } ?: n }
            Ratings.saver.submit { db.putLibraryClues(withRating, emptyList()) }.get()
        }
        Ratings.saver.submit { db.putLibraryClues(emptyList(), found.posters) }.get()
        val nameClues = found.names.size
        val posterClues = found.posters.size
        found.names.clear(); found.posters.clear(); ratingOf.clear()
        lap("clues")

        // Read again on the one writer: every answer waiting to be written is written first (independent review).
        Ratings.saver.submit { Ratings.reload() }.get()
        runCatching { GlintArt.forget() }
        RatingsFill.rebuild()
        lap("refresh")
        val r = Result(items.count { it.type != ContentType.LIVE }, found.ids.size, nameClues, posterClues, scored, ms, !useNames)
        Diag.log("library", "taken in: ${r.films} films for ${r.titles} titles, ${r.nameClues} name and ${r.posterClues} poster clues, ${r.scores} with scores; " +
            ms.entries.joinToString(", ") { "${it.key} ${it.value} ms" })
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "taken in: ${r.films} films for ${r.titles} titles, ${r.nameClues} name and ${r.posterClues} poster clues, ${r.scores} with scores; " +
            ms.entries.joinToString(", ") { "${it.key} ${it.value} ms" })
        return r
    }
}
