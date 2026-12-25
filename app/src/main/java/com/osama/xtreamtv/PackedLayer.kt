package com.osama.xtreamtv

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStreamReader
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream

/**
 * The changes layer beside the complete packed list (owner's choice A, 6 Dec night; rules in keeper/FORMAT.md "Keeping
 * format 2 fresh: the TV merges"). The keeper never rebuilds the list: this TV reads each signed day file after the
 * list's base day and keeps beside the list only what is DIFFERENT from it; the matching reads the two together
 * ([PackedClues] with a [Layer]), and each day a few pieces of the layer are folded into the TV's own copy of the list.
 *
 * Only the differences since 25 Dec: of 16,089 changed films 98% of the names and posters were the list's own (a changed
 * card is mostly a new score), and whole lines were kept for each: 16 MB for what is 0.8 MB of differences, nearly all
 * 12,288 rows written again every day, and a fold of the whole list once a week (90 s on the owner's TV).
 *
 * A changed film answers with exactly its new card's lines, as the laptop build would give them (index2.build_from); a
 * gone film has none.
 */
object PackedLayer {
    const val SURE_MAIN = RatingsDb.CLUE_TMDB            // 3: a key of `n`, or a non-Latin key of `nt`
    const val SURE_TRANSLATED = RatingsDb.CLUE_PROVIDER_SURE   // 2: a Latin key of `nt` only
    /** The layer's pieces: [WIDE] groups of one part each, one row a piece. */
    private const val WIDE = 64
    private const val PIECES = 3 * (Format2.GROUPS / WIDE)
    /** Pieces folded into the list a day: each comes round in about a month, a small write a day. */
    const val FOLD_A_DAY = 6

    sealed class Change {
        /** [names]: full key ("MOVIE|dune") -> sure. [rating] null: the card has no `v` (written before 7 Dec): the list's stays. */
        class Card(val id: String, val year: Int, val rating: Int?, val minutes: Int, val check: String,
                   val names: Map<String, Int>, val posters: List<String>) : Change()
        class Gone(val id: String, val to: String?) : Change()
    }

    /** The letters the library keeps in a key: Latin (below U+0250 and U+1E00-1EFF) and Arabic (MatchBenchTest.pack). */
    fun keptKey(bare: String): Boolean = bare.isNotEmpty() && bare.all { it.code < 0x250 || it in '؀'..'ۿ' || it in 'Ḁ'..'ỿ' }

    /**
     * A name with a letter of a writing system the library never keeps (Greek, Cyrillic, Chinese...) gives no kept key:
     * left out before the name rule runs (emulator, 6 Dec: the rule on every translated title of 113,406 lines took
     * 13 minutes of processor). Arabic's presentation forms are let through (the rule may turn them into Arabic).
     */
    fun mayKeep(name: String): Boolean = name.none { c ->
        c.code >= 0x370 && Character.isLetter(c) && c !in '؀'..'ۿ' && c !in 'Ḁ'..'ỿ' && c !in 'ﭐ'..'﷿' && c !in 'ﹰ'..'﻿'
    }

    private fun isId(s: String) = s.length > 1 && (s[0] == 'm' || s[0] == 's') && s.drop(1).all(Char::isDigit)

    /** One line of a day file as a change (plain; unit tested); null for lines the layer does not keep (scores, files). */
    fun changeOf(line: String): Change? {
        val o = runCatching { JSONObject(line) }.getOrNull() ?: return null
        o.optString("gone").takeIf(::isId)?.let { return Change.Gone(it, o.optString("to").takeIf(::isId)) }
        val c = o.optJSONObject("card") ?: return null
        val id = c.optString("id").takeIf(::isId) ?: return null
        val kind = LibraryImport.kindName(id[0])
        val names = LinkedHashMap<String, Int>()
        fun keyOf(n: String) = if (!mayKeep(n)) null else Harvest.nameKey(kind, n)?.takeIf { keptKey(it.substringAfter('|')) }
        c.optJSONArray("n")?.let { a -> for (i in 0 until a.length()) keyOf(a.optString(i))?.let { names[it] = SURE_MAIN } }
        c.optJSONArray("nt")?.let { a ->
            for (i in 0 until a.length()) keyOf(a.optString(i))?.let { k ->
                if (k !in names) names[k] = if (LibraryImport.latinOnly(k.substringAfter('|'))) SURE_TRANSLATED else SURE_MAIN
            }
        }
        val posters = ArrayList<String>()
        c.optJSONArray("ph")?.let { a -> for (i in 0 until a.length()) a.optString(i).takeIf { it.isNotEmpty() && it !in posters }?.let(posters::add) }
        val rating = if (c.has("v")) c.optInt("v").takeIf { it > 0 } else null
        return Change.Card(id, c.optInt("y").coerceAtLeast(0), rating, c.optInt("r").coerceAtLeast(0), Format2.cardCheck(line), names, posters)
    }

    // ---- the table (in titles.db, beside the list) ----
    // layer_diff: one row per piece (id = slot / WIDE, slot = part * 4096 + group), n = its films (facts pieces only), z =
    // zlib of lines "group\t+line" (the film has this line, the list lacks it) and "group\t-line" (the list has it, the film
    // no longer). A facts line stands for the whole film ("+id\t..."; an empty rating: the list's stays) or "-id": gone.
    // Before 25 Dec: layer_films and layer_groups (whole lines); still read until [convert] has taken them over.

    fun ensureTables(db: SQLiteDatabase) {
        Format2Store.ensureTable(db)
        db.execSQL("CREATE TABLE IF NOT EXISTS layer_diff (id INTEGER PRIMARY KEY, n INTEGER NOT NULL, z BLOB NOT NULL)")
    }

    private fun meta(db: SQLiteDatabase, k: String): String? =
        db.rawQuery("SELECT v FROM meta WHERE k = ?", arrayOf(k)).use { c -> if (c.moveToFirst()) c.getString(0) else null }
    private fun setMeta(db: SQLiteDatabase, k: String, v: String) = db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES (?, ?)", arrayOf(k, v))
    private fun count(db: SQLiteDatabase, sql: String, vararg a: String) = db.rawQuery(sql, a).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    /** The last day file read into the layer (or folded through), "yyyy-MM-dd"; null: none since the list's base day. */
    fun day(db: SQLiteDatabase): String? = runCatching { meta(db, "layer_day") }.getOrNull()
    fun setDay(db: SQLiteDatabase, day: String) { ensureTables(db); setMeta(db, "layer_day", day) }

    /** The changed films the layer holds. */
    fun films(db: SQLiteDatabase): Int = runCatching {
        if (oldLayer(db)) count(db, "SELECT count(*) FROM layer_films") else count(db, "SELECT coalesce(sum(n), 0) FROM layer_diff")
    }.getOrDefault(0)

    /** Empties the layer and forgets its day (a new list is in, or the list goes). */
    fun reset(db: SQLiteDatabase) {
        ensureTables(db)
        db.execSQL("DELETE FROM layer_diff")
        if (hasTable(db, "layer_films")) { db.execSQL("DELETE FROM layer_films"); db.execSQL("DELETE FROM layer_groups") }
        db.execSQL("DELETE FROM meta WHERE k IN ('layer_day', 'layer_since', 'layer_fold_next', 'layer_piece')")
    }

    private fun slot(part: Format2.Part, g: Int) = part.ordinal * Format2.GROUPS + g
    private fun partOf(slot: Int) = Format2.Part.values()[slot / Format2.GROUPS]

    /** The film id of one line of [part] (names "key\tid\tsure", posters "code\tid", facts "id\t..."). */
    private fun idOf(part: Format2.Part, ln: String): String =
        if (part == Format2.Part.FACTS) ln.substringBefore('\t') else ln.substringAfter('\t').substringBefore('\t')

    /** A film id as one small number (films even, series odd), -1 for anything else. */
    private fun num(id: String): Int {
        val n = id.drop(1).toIntOrNull() ?: return -1
        return if (n < 0 || n > 100_000_000) -1 else when (id[0]) { 'm' -> n * 2; 's' -> n * 2 + 1; else -> -1 }
    }

    // ---- reading and writing one piece ----

    private fun blobOf(db: SQLiteDatabase, sql: String, id: Int): ByteArray? =
        db.rawQuery(sql, arrayOf(id.toString())).use { c -> if (c.moveToFirst()) c.getBlob(0) else null }
    /** The list's groups of piece [id], unpacked: slot -> its bytes. */
    private fun baseOf(db: SQLiteDatabase, id: Int): HashMap<Int, ByteArray> {
        val out = HashMap<Int, ByteArray>(WIDE * 2)
        val inf = java.util.zip.Inflater()
        try {
            db.rawQuery("SELECT id, z FROM packed WHERE id BETWEEN ? AND ?", arrayOf((id * WIDE).toString(), (id * WIDE + WIDE - 1).toString())).use { c ->
                while (c.moveToNext()) { inf.reset(); out[c.getInt(0)] = inflateBytes(inf, c.getBlob(1)) }
            }
        } finally { inf.end() }
        return out
    }

    /** One piece: group -> its lines, each with its sign. */
    private fun piece(db: SQLiteDatabase, id: Int): HashMap<Int, ArrayList<String>> {
        val out = HashMap<Int, ArrayList<String>>()
        val text = blobOf(db, "SELECT z FROM layer_diff WHERE id = ?", id)?.let(Format2::inflate) ?: return out
        for (ln in text.split('\n')) {
            val t = ln.indexOf('\t'); if (t <= 0) continue
            out.getOrPut(ln.substring(0, t).toInt()) { ArrayList() }.add(ln.substring(t + 1))
        }
        return out
    }

    private fun putPiece(db: SQLiteDatabase, id: Int, lines: Map<Int, List<String>>) {
        val text = StringBuilder(); var n = 0
        for (g in lines.keys.sorted()) for (ln in lines.getValue(g)) { if (n++ > 0) text.append('\n'); text.append(g).append('\t').append(ln) }
        if (n == 0) db.execSQL("DELETE FROM layer_diff WHERE id = ?", arrayOf<Any>(id))
        else db.execSQL("INSERT OR REPLACE INTO layer_diff (id, n, z) VALUES (?, ?, ?)",
            arrayOf<Any>(id, if (partOf(id * WIDE) == Format2.Part.FACTS) n else 0, deflate(text.toString())))
    }

    /** The list's lines of the [changed] films in one group of names or posters (read as bytes: most lines are of other films). */
    private fun linesOf(base: ByteArray?, changed: java.util.BitSet): Set<String> {
        if (base == null || base.isEmpty()) return emptySet()
        var out: HashSet<String>? = null
        var start = 0
        while (start < base.size) {
            var i = start
            while (i < base.size && base[i] != TAB && base[i] != NL) i++
            var film = -1
            if (i + 1 < base.size && base[i] == TAB) {
                val kind = base[i + 1]; i += 2
                var n = 0
                while (i < base.size && base[i] in ZERO..NINE && n < 100_000_000) { n = n * 10 + (base[i] - ZERO); i++ }
                film = if (kind == FILM) n * 2 else if (kind == SHOW) n * 2 + 1 else -1
            }
            while (i < base.size && base[i] != NL) i++
            if (film >= 0 && changed.get(film)) (out ?: HashSet<String>().also { out = it }).add(String(base, start, i - start, Charsets.UTF_8))
            start = i + 1
        }
        return out ?: emptySet()
    }
    private const val TAB = 9.toByte(); private const val NL = 10.toByte(); private const val ZERO = 48.toByte(); private const val NINE = 57.toByte()
    private const val FILM = 109.toByte(); private const val SHOW = 115.toByte()   // 'm', 's'

    /**
     * Puts the [changed] films' lines in: [wanted] gives all the lines a slot must have of them, [gone] the films that have
     * none. Each piece is read, compared with the list and written by itself, in one short write; done twice it comes out
     * the same, so a stop half way ([keepGoing] false) is taken up by reading the same days again.
     */
    private fun put(db: SQLiteDatabase, changed: java.util.BitSet, gone: Collection<String>, wanted: (Int) -> List<String>, keepGoing: () -> Boolean) {
        val goneAt = gone.groupBy { slot(Format2.Part.FACTS, Format2.group(it)) }
        for (p in 0 until PIECES) {
            if (!keepGoing()) throw Format2Store.Problem("stopped")
            val part = partOf(p * WIDE)
            // Read before the write is opened, so that others wait for the write alone. (Only the library's daily work writes these rows.)
            val base = if (part == Format2.Part.FACTS) emptyMap<Int, ByteArray>() else baseOf(db, p)
            db.beginTransaction()
            try {
                val old = piece(db, p)
                val now = HashMap<Int, List<String>>()
                var differs = false
                for (sl in p * WIDE until (p + 1) * WIDE) {
                    val g = sl % Format2.GROUPS
                    val had = old[g].orEmpty()
                    val keep = had.filter { val f = num(idOf(part, it.substring(1))); f < 0 || !changed.get(f) }
                    val want = wanted(sl)
                    val mine = ArrayList<String>()
                    if (part == Format2.Part.FACTS) {
                        for (ln in want) {
                            // No `v` on this card: an earlier day's rating in the layer stays, else the list's (an empty rating).
                            val v = ln.split('\t')
                            val before = if (v.size >= 5 && v[2].isEmpty()) had.firstOrNull { it.startsWith("+${v[0]}\t") }?.split('\t')?.getOrNull(2).orEmpty() else ""
                            mine.add(if (before.isEmpty()) "+$ln" else "+${v[0]}\t${v[1]}\t$before\t${v[3]}\t${v[4]}")
                        }
                        goneAt[sl]?.forEach { mine.add("-$it") }
                    } else {
                        val list = linesOf(base[sl], changed)
                        val set = want.toHashSet()
                        for (ln in set) if (ln !in list) mine.add("+$ln")
                        for (ln in list) if (ln !in set) mine.add("-$ln")
                        mine.sort()
                    }
                    val all = keep + mine
                    if (all != had) differs = true
                    if (all.isNotEmpty()) now[g] = all
                }
                if (differs) putPiece(db, p, now)
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }

    /** Takes [changes] in (in order: a film's later change replaces its earlier one). */
    fun apply(db: SQLiteDatabase, changes: List<Change>, keepGoing: () -> Boolean = { true }) {
        if (changes.isEmpty()) return
        ensureTables(db)
        convert(db, keepGoing)
        val last = LinkedHashMap<String, Change>()
        for (ch in changes) { val id = when (ch) { is Change.Card -> ch.id; is Change.Gone -> ch.id }; last.remove(id); last[id] = ch }
        val changed = java.util.BitSet()
        val gone = ArrayList<String>()
        val add = HashMap<Int, ArrayList<String>>()
        for ((id, ch) in last) {
            val f = num(id); if (f < 0) continue
            changed.set(f)
            if (ch !is Change.Card) { gone.add(id); continue }
            for ((k, sure) in ch.names) add.getOrPut(slot(Format2.Part.NAMES, Format2.group(k))) { ArrayList() }.add("${k.substringAfter('|')}\t$id\t$sure")
            for (code in ch.posters) add.getOrPut(slot(Format2.Part.POSTERS, Format2.group(code))) { ArrayList() }.add("$code\t$id")
            add.getOrPut(slot(Format2.Part.FACTS, Format2.group(id))) { ArrayList() }.add("$id\t${ch.year}\t${ch.rating ?: ""}\t${ch.minutes}\t${ch.check}")
        }
        put(db, changed, gone, { add[it].orEmpty() }, keepGoing)
    }

    // ---- a layer kept before 25 Dec ----

    private fun hasTable(db: SQLiteDatabase, t: String) =
        db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(t)).use { it.moveToFirst() }
    private fun oldLayer(db: SQLiteDatabase) = hasTable(db, "layer_films") && meta(db, "layer_kind") != "diff" && count(db, "SELECT count(*) FROM (SELECT 1 FROM layer_films LIMIT 1)") > 0
    private fun oldText(db: SQLiteDatabase, slot: Int): String? =
        db.rawQuery("SELECT txt FROM layer_groups WHERE id = ?", arrayOf(slot.toString())).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    /** Takes an old layer over as differences, once; until all of it is in, the old one answers. Its rows go in small writes. */
    internal fun convert(db: SQLiteDatabase, keepGoing: () -> Boolean = { true }): Boolean {
        if (!hasTable(db, "layer_films")) return false
        val had = oldLayer(db)
        if (had) {
            val changed = java.util.BitSet(); val gone = ArrayList<String>()
            db.rawQuery("SELECT id, gone FROM layer_films", null).use { c ->
                while (c.moveToNext()) { val f = num(c.getString(0)); if (f >= 0) { changed.set(f); if (c.getInt(1) == 1) gone.add(c.getString(0)) } }
            }
            put(db, changed, gone, { sl -> oldText(db, sl)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty() }, keepGoing)
        }
        setMeta(db, "layer_kind", "diff")
        Format2Store.changed?.invoke()   // whoever still reads the old rows reads the new ones before those go
        for (from in 0 until PIECES * WIDE step 512) {
            if (!keepGoing()) throw Format2Store.Problem("stopped")
            db.execSQL("DELETE FROM layer_groups WHERE id BETWEEN ? AND ?", arrayOf<Any>(from, from + 511))
        }
        db.beginTransaction()
        try {
            db.execSQL("DROP TABLE IF EXISTS layer_groups"); db.execSQL("DROP TABLE layer_films")
            db.execSQL("DELETE FROM meta WHERE k IN ('layer_since', 'layer_fold_next', 'layer_kind')")
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return had
    }

    class FeedTimes { @Volatile var lines = 0; @Volatile var films = 0; @Volatile var parse = 0L; @Volatile var write = 0L
        override fun toString() = "$lines lines, $films films written; names ${parse / 1_000_000} ms (threads together), writes ${write / 1_000_000} ms" }
    @Volatile var lastFeed: FeedTimes? = null

    /**
     * Reads day or catch-up files (gzip, one line each, oldest first) into the layer. The name keys are worked out on up
     * to 2 threads; the writes go [window] films at a time, each film once as its last change in the window. Returns the
     * lines read. [keepGoing] false: stops (the days are read again next time: a change taken twice is the same change).
     */
    fun feed(db: SQLiteDatabase, files: List<File>, keepGoing: () -> Boolean = { true }, piece: Int = 2000, window: Int = 8000): Int {
        val t = FeedTimes()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors().coerceIn(1, 2))
        val pending = java.util.ArrayDeque<java.util.concurrent.Future<List<Change>>>()
        val last = LinkedHashMap<String, Change>()
        fun write() {
            if (last.isEmpty()) return
            if (!keepGoing()) throw Format2Store.Problem("stopped")
            val w0 = System.nanoTime()
            apply(db, ArrayList(last.values), keepGoing); t.films += last.size; last.clear()
            t.write += System.nanoTime() - w0
        }
        fun drain(keep: Int) {
            while (pending.size > keep) {
                val changes = try { pending.removeFirst().get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
                for (ch in changes) { val id = when (ch) { is Change.Card -> ch.id; is Change.Gone -> ch.id }; last.remove(id); last[id] = ch }
                if (last.size >= window) write()
            }
        }
        try {
            var batch = ArrayList<String>(piece)
            fun submit() {
                if (batch.isEmpty()) return
                val lines = batch; batch = ArrayList(piece)
                pending.addLast(pool.submit<List<Change>> {
                    runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                    val p0 = System.nanoTime()
                    val out = lines.mapNotNull(::changeOf)
                    synchronized(t) { t.parse += System.nanoTime() - p0 }
                    out
                })
                drain(4)
            }
            for (f in files) {
                BufferedReader(InputStreamReader(GZIPInputStream(f.inputStream().buffered(64 * 1024)), Charsets.UTF_8)).use { r ->
                    while (true) {
                        val ln = r.readLine() ?: break
                        if (ln.isEmpty()) continue
                        t.lines++
                        batch.add(ln)
                        if (batch.size >= piece) submit()
                    }
                }
            }
            submit()
            drain(0)
            write()
        } finally { pool.shutdownNow() }
        lastFeed = t
        return t.lines
    }

    // ---- reading: the list and the layer together ----

    /** What [PackedClues] asks the layer: the lines of one group, the list's ([base]) and the layer's together. */
    interface Layer { fun lines(part: Format2.Part, g: Int, base: String): List<String> }

    /** The layer in [db] as it is now, or null when empty (the last pieces read are kept in memory). */
    fun view(db: SQLiteDatabase): Layer? {
        if (films(db) == 0) return null
        if (oldLayer(db)) {
            val ids = HashSet<String>()
            db.rawQuery("SELECT id FROM layer_films", null).use { c -> while (c.moveToNext()) ids.add(c.getString(0)) }
            return object : Layer { override fun lines(part: Format2.Part, g: Int, base: String) = mergeOld(part, base, oldText(db, slot(part, g)), ids::contains) }
        }
        val pieces = object : LinkedHashMap<Int, Map<Int, List<String>>>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Map<Int, List<String>>>?) = size > 80   // all of facts, some of the others
        }
        return object : Layer {
            override fun lines(part: Format2.Part, g: Int, base: String): List<String> {
                val p = slot(part, g) / WIDE
                val mine = synchronized(pieces) { pieces[p] } ?: piece(db, p).also { synchronized(pieces) { pieces[p] = it } }
                return merge(part, base, mine[g].orEmpty())
            }
        }
    }

    /**
     * One group's lines, the list's and the layer's [signed] lines together. A facts line replaces the list's line of that
     * film, and with an empty rating takes the list's. Plain; used when reading and folding. The same line twice (a piece
     * folded while an earlier view still reads) comes out once.
     */
    internal fun merge(part: Format2.Part, base: String, signed: List<String>): List<String> {
        val list = if (base.isEmpty()) emptyList() else base.split('\n')
        if (signed.isEmpty()) return list
        if (part == Format2.Part.FACTS) {
            val now = HashMap<String, String>(signed.size * 2)
            for (ln in signed) now[ln.substring(1).substringBefore('\t')] = ln
            val out = ArrayList<String>(list.size + signed.size)
            val rating = HashMap<String, String>()
            for (ln in list) {
                val id = ln.substringBefore('\t')
                if (id !in now) { if (ln.isNotEmpty()) out.add(ln) } else ln.split('\t').getOrNull(2)?.let { rating[id] = it }
            }
            for ((id, ln) in now) {
                if (ln[0] != '+') continue
                val v = ln.substring(1).split('\t')
                out.add(if (v.size >= 5 && v[2].isEmpty()) "$id\t${v[1]}\t${rating[id] ?: "0"}\t${v[3]}\t${v[4]}" else ln.substring(1))
            }
            return out
        }
        val off = HashSet<String>(); val out = LinkedHashSet<String>(list.size + signed.size)
        for (ln in signed) if (ln[0] == '-') off.add(ln.substring(1))
        for (ln in list) if (ln.isNotEmpty() && ln !in off) out.add(ln)
        for (ln in signed) if (ln[0] == '+') out.add(ln.substring(1))
        return out.toList()
    }

    /** As [merge], for a layer of whole lines (before 25 Dec): the list's lines of the layer's films are left out. */
    private fun mergeOld(part: Format2.Part, base: String, text: String?, has: (String) -> Boolean): List<String> {
        val mine = text?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()
        if (part == Format2.Part.FACTS) {
            val here = mine.map { "+$it" }
            val given = mine.mapTo(HashSet()) { it.substringBefore('\t') }
            return merge(part, base, here + base.split('\n').map { it.substringBefore('\t') }.filter { it.isNotEmpty() && has(it) && it !in given }.map { "-$it" })
        }
        return base.split('\n').filter { it.isNotEmpty() && !has(idOf(part, it)) } + mine
    }

    // ---- the fold: a few pieces a day ----

    class FoldResult(val done: Boolean, val groups: Int, val rewritten: Int, val films: Int, val ms: Long) {
        override fun toString() = "folded: $rewritten of $groups groups written again, $ms ms" + (if (done) ", nothing left beside the list" else ", $films films beside the list")
    }

    /**
     * Folds up to [pieces] of the layer's pieces into the TV's copy of the list, the next ones in turn. A piece is folded and
     * taken out of the layer in one write, so the answers are the same before, between and after, and days can be read
     * into the layer at any time. [FoldResult.done]: the layer is empty.
     */
    fun fold(db: SQLiteDatabase, keepGoing: () -> Boolean = { true }, pieces: Int = PIECES): FoldResult {
        val t0 = System.currentTimeMillis()
        ensureTables(db)
        convert(db, keepGoing)
        val held = ArrayList<Int>()
        db.rawQuery("SELECT id FROM layer_diff ORDER BY id", null).use { c -> while (c.moveToNext()) held.add(c.getInt(0)) }
        val from = meta(db, "layer_piece")?.toIntOrNull() ?: 0
        val turn = (held.filter { it >= from } + held.filter { it < from }).take(pieces)
        var rewritten = 0; var groups = 0
        for (p in turn) {
            if (!keepGoing()) break
            val part = partOf(p * WIDE)
            db.beginTransaction()
            try {
                val mine = piece(db, p)
                for (g in mine.keys.sorted()) {
                    val sl = slot(part, g)
                    val base = blobOf(db, "SELECT z FROM packed WHERE id = ?", sl)?.let(Format2::inflate) ?: ""
                    val lines = merge(part, base, mine.getValue(g)).distinct().sorted()
                    if (lines.isEmpty()) db.execSQL("DELETE FROM packed WHERE id = ?", arrayOf<Any>(sl))
                    else db.execSQL("INSERT OR REPLACE INTO packed (id, z) VALUES (?, ?)", arrayOf<Any>(sl, deflate(lines.joinToString("\n"))))
                    rewritten++
                }
                groups += WIDE
                db.execSQL("DELETE FROM layer_diff WHERE id = ?", arrayOf<Any>(p))
                setMeta(db, "layer_piece", ((p + 1) % PIECES).toString())
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
        val left = count(db, "SELECT count(*) FROM layer_diff")
        if (left == 0) setMeta(db, "layer_folded_at", System.currentTimeMillis().toString())
        return FoldResult(left == 0, groups, rewritten, films(db), System.currentTimeMillis() - t0)
    }

    private fun inflateBytes(inf: java.util.zip.Inflater, z: ByteArray): ByteArray {
        inf.setInput(z)
        var out = ByteArray(z.size * 3 + 64); var n = 0
        while (!inf.finished()) {
            if (n == out.size) out = out.copyOf(n * 2)
            val k = inf.inflate(out, n, out.size - n)
            if (k == 0 && (inf.needsInput() || inf.needsDictionary())) error("cut zlib data")
            n += k
        }
        return out.copyOf(n)
    }

    private fun deflate(text: String): ByteArray {
        val d = Deflater(6)   // 9 was no smaller (35.5 MB both on the whole list) and slower
        try {
            d.setInput(text.toByteArray(Charsets.UTF_8)); d.finish()
            val out = ByteArrayOutputStream(text.length / 3 + 64)
            val buf = ByteArray(16 * 1024)
            while (!d.finished()) { val n = d.deflate(buf); out.write(buf, 0, n) }
            return out.toByteArray()
        } finally { d.end() }
    }
}
