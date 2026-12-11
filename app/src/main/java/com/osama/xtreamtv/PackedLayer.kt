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
 * list's base day into three small tables, the matching reads the list and the layer together ([PackedClues] with a
 * [Layer]), and about once a week the layer is folded into the TV's own copy of the list ([fold]) and emptied.
 *
 * A film in the layer replaces the list's lines of that film (names, posters, facts); a gone film has none. The lines
 * the layer gives are those the laptop build would give from the same card (index2.build_from).
 */
object PackedLayer {
    const val SURE_MAIN = RatingsDb.CLUE_TMDB            // 3: a key of `n`, or a non-Latin key of `nt`
    const val SURE_TRANSLATED = RatingsDb.CLUE_PROVIDER_SURE   // 2: a Latin key of `nt` only
    private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000
    /** A layer this big is folded before its week is out (rows on a small TV). */
    const val FOLD_AT_FILMS = 60_000
    private val PARTS = listOf(Format2.Part.NAMES, Format2.Part.POSTERS, Format2.Part.FACTS)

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

    // ---- the tables (in titles.db, beside the list) ----
    // layer_groups: one row per group of the list (id = part * 4096 + group) holding ONLY the layer's lines of that group,
    // in the list's own line shapes (a facts line with an empty rating: the list's stays). layer_films: every film the
    // layer holds (its lines replace the list's), with the slots its lines are in. Rows written per group, not per line
    // (emulator, 6 Dec: a row per name line was over half a million rows and 149 s of writes for 10 days).

    fun ensureTables(db: SQLiteDatabase) {
        Format2Store.ensureTable(db)
        // (row-per-line tables of test builds 387-389)
        db.execSQL("DROP TABLE IF EXISTS layer_film"); db.execSQL("DROP TABLE IF EXISTS layer_name"); db.execSQL("DROP TABLE IF EXISTS layer_poster")
        db.execSQL("CREATE TABLE IF NOT EXISTS layer_films (id TEXT PRIMARY KEY, slots TEXT NOT NULL, rating INTEGER, gone INTEGER NOT NULL, to_id TEXT)")
        db.execSQL("CREATE TABLE IF NOT EXISTS layer_groups (id INTEGER PRIMARY KEY, txt TEXT NOT NULL)")
    }

    private fun meta(db: SQLiteDatabase, k: String): String? =
        db.rawQuery("SELECT v FROM meta WHERE k = ?", arrayOf(k)).use { c -> if (c.moveToFirst()) c.getString(0) else null }
    private fun setMeta(db: SQLiteDatabase, k: String, v: String) = db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES (?, ?)", arrayOf(k, v))
    private fun count(db: SQLiteDatabase, sql: String, vararg a: String) = db.rawQuery(sql, a).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    /** The last day file read into the layer (or folded through), "yyyy-MM-dd"; null: none since the list's base day. */
    fun day(db: SQLiteDatabase): String? = runCatching { meta(db, "layer_day") }.getOrNull()
    fun setDay(db: SQLiteDatabase, day: String) { ensureTables(db); setMeta(db, "layer_day", day) }

    fun films(db: SQLiteDatabase): Int = runCatching { count(db, "SELECT count(*) FROM layer_films") }.getOrDefault(0)

    /** Empties the layer and forgets its day (a new list is in, or the list goes). */
    fun reset(db: SQLiteDatabase) {
        ensureTables(db)
        db.execSQL("DELETE FROM layer_films"); db.execSQL("DELETE FROM layer_groups")
        db.execSQL("DELETE FROM meta WHERE k IN ('layer_day', 'layer_since', 'layer_fold_next')")
    }

    private fun slot(part: Format2.Part, g: Int) = part.ordinal * Format2.GROUPS + g
    private fun partOf(slot: Int) = Format2.Part.values()[slot / Format2.GROUPS]

    /** The film id of one line of [part] (names "key\tid\tsure", posters "code\tid", facts "id\t..."). */
    private fun idOf(part: Format2.Part, ln: String): String =
        if (part == Format2.Part.FACTS) ln.substringBefore('\t') else ln.substringAfter('\t').substringBefore('\t')

    private fun groupText(db: SQLiteDatabase, slot: Int): String? =
        db.rawQuery("SELECT txt FROM layer_groups WHERE id = ?", arrayOf(slot.toString())).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    /**
     * Takes [changes] in (in order: a film's later change replaces its earlier one), in one transaction: each group the
     * changes touch (new lines, or the films' earlier lines) is read once and written once.
     */
    fun apply(db: SQLiteDatabase, changes: List<Change>) {
        if (changes.isEmpty()) return
        ensureTables(db)
        val last = LinkedHashMap<String, Change>()
        for (ch in changes) { val id = when (ch) { is Change.Card -> ch.id; is Change.Gone -> ch.id }; last.remove(id); last[id] = ch }
        db.beginTransaction()
        try {
            if (count(db, "SELECT count(*) FROM layer_films") == 0) setMeta(db, "layer_since", System.currentTimeMillis().toString())
            // The films' earlier slots and ratings, 400 at a time (SQLite's limit on bound values).
            val oldSlots = HashMap<String, String>()
            val oldRating = HashMap<String, Int>()
            for (chunk in last.keys.chunked(400)) {
                db.rawQuery("SELECT id, slots, rating, gone FROM layer_films WHERE id IN (${chunk.joinToString(",") { "?" }})", chunk.toTypedArray()).use { c ->
                    while (c.moveToNext()) {
                        oldSlots[c.getString(0)] = c.getString(1)
                        if (!c.isNull(2) && c.getInt(3) == 0) oldRating[c.getString(0)] = c.getInt(2)
                    }
                }
            }
            val add = HashMap<Int, ArrayList<String>>()
            val slotsOf = HashMap<String, String>()
            val ratingOf = HashMap<String, Int?>()
            for ((id, ch) in last) {
                if (ch !is Change.Card) { slotsOf[id] = ""; continue }
                val mine = LinkedHashSet<Int>()
                for ((k, sure) in ch.names) { val sl = slot(Format2.Part.NAMES, Format2.group(k)); add.getOrPut(sl) { ArrayList() }.add("${k.substringAfter('|')}\t$id\t$sure"); mine.add(sl) }
                for (code in ch.posters) { val sl = slot(Format2.Part.POSTERS, Format2.group(code)); add.getOrPut(sl) { ArrayList() }.add("$code\t$id"); mine.add(sl) }
                // No `v` on this card: an earlier day's rating in the layer stays, else the list's (an empty rating).
                val rating = ch.rating ?: oldRating[id]
                ratingOf[id] = rating
                val fs = slot(Format2.Part.FACTS, Format2.group(id))
                add.getOrPut(fs) { ArrayList() }.add("$id\t${ch.year}\t${rating ?: ""}\t${ch.minutes}\t${ch.check}"); mine.add(fs)
                slotsOf[id] = mine.joinToString(",")
            }
            val touched = HashSet<Int>(add.keys)
            for (v in oldSlots.values) for (x in v.split(',')) x.toIntOrNull()?.let(touched::add)
            val ids = last.keys
            val put = db.compileStatement("INSERT OR REPLACE INTO layer_groups (id, txt) VALUES (?, ?)")
            for (sl in touched) {
                val part = partOf(sl)
                val keep = groupText(db, sl)?.split('\n')?.filter { it.isNotEmpty() && idOf(part, it) !in ids }.orEmpty()
                val lines = keep + add[sl].orEmpty()
                if (lines.isEmpty()) db.execSQL("DELETE FROM layer_groups WHERE id = ?", arrayOf<Any>(sl))
                else { put.clearBindings(); put.bindLong(1, sl.toLong()); put.bindString(2, lines.joinToString("\n")); put.executeInsert() }
            }
            val film = db.compileStatement("INSERT OR REPLACE INTO layer_films (id, slots, rating, gone, to_id) VALUES (?, ?, ?, ?, ?)")
            for ((id, ch) in last) {
                film.clearBindings()
                film.bindString(1, id); film.bindString(2, slotsOf[id] ?: "")
                ratingOf[id]?.let { film.bindLong(3, it.toLong()) } ?: film.bindNull(3)
                film.bindLong(4, if (ch is Change.Gone) 1 else 0)
                (ch as? Change.Gone)?.to?.let { film.bindString(5, it) } ?: film.bindNull(5)
                film.executeInsert()
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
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
            apply(db, ArrayList(last.values)); t.films += last.size; last.clear()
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

    /** What [PackedClues] asks the layer. */
    interface Layer {
        /** True when the film's lines come from the layer (the list's lines of it are left out). */
        fun has(id: String): Boolean
        /** The layer's lines of one group, or null. */
        fun lines(part: Format2.Part, g: Int): String?
    }

    /** The layer in [db] as it is now, or null when empty (film ids kept in memory, groups read when asked). */
    fun view(db: SQLiteDatabase): Layer? {
        if (films(db) == 0) return null
        val ids = HashSet<String>()
        db.rawQuery("SELECT id FROM layer_films", null).use { c -> while (c.moveToNext()) ids.add(c.getString(0)) }
        return object : Layer {
            override fun has(id: String) = id in ids
            override fun lines(part: Format2.Part, g: Int): String? = groupText(db, slot(part, g))
        }
    }

    /**
     * One group's lines, the list's and the layer's together: the list's lines of the layer's films are left out, and a
     * layer facts line with an empty rating takes the list's rating of that film. Plain; used when reading and folding.
     */
    fun merge(part: Format2.Part, base: String, layerText: String?, has: (String) -> Boolean): List<String> {
        val out = ArrayList<String>()
        val baseRating = HashMap<String, String>()
        if (base.isNotEmpty()) for (ln in base.split('\n')) {
            if (ln.isEmpty()) continue
            val id = idOf(part, ln)
            if (has(id)) { if (part == Format2.Part.FACTS) ln.split('\t').getOrNull(2)?.let { baseRating[id] = it } }
            else out.add(ln)
        }
        if (layerText != null) for (ln in layerText.split('\n')) {
            if (ln.isEmpty()) continue
            if (part == Format2.Part.FACTS) {
                val p = ln.split('\t')
                if (p.size >= 5 && p[2].isEmpty()) { out.add("${p[0]}\t${p[1]}\t${baseRating[p[0]] ?: "0"}\t${p[3]}\t${p[4]}"); continue }
            }
            out.add(ln)
        }
        return out
    }

    // ---- the weekly fold ----

    /** A fold left half way, a layer a week old, or a big one. */
    fun foldDue(db: SQLiteDatabase, now: Long): Boolean = runCatching {
        if (!Format2Store.ready(db)) return false
        if ((meta(db, "layer_fold_next")?.toIntOrNull() ?: 0) > 0) return true
        val n = films(db)
        if (n == 0) return false
        val since = meta(db, "layer_since")?.toLongOrNull() ?: now
        n >= FOLD_AT_FILMS || now - since >= WEEK_MS
    }.getOrDefault(false)

    class FoldResult(val done: Boolean, val groups: Int, val rewritten: Int, val films: Int, val ms: Long) {
        override fun toString() = (if (done) "folded" else "stopped half way") + ": $films films, $rewritten of $groups groups written again, $ms ms"
    }

    /**
     * Folds the layer into the TV's copy of the list, group by group, [batch] groups a transaction, then empties the layer.
     * Each step can be done again (a group already folded comes out the same), so a stop half way ([keepGoing] false)
     * goes on from the next group at the next fold; until then the layer still answers over the list. No day may be
     * read into the layer while a fold is half way ([foldDue] is true then: the daily update folds first).
     */
    fun fold(db: SQLiteDatabase, keepGoing: () -> Boolean = { true }, batch: Int = 128): FoldResult {
        val t0 = System.currentTimeMillis()
        ensureTables(db)
        val total = PARTS.size * Format2.GROUPS
        val films = films(db)
        val ids = HashSet<String>()
        db.rawQuery("SELECT id FROM layer_films", null).use { c -> while (c.moveToNext()) ids.add(c.getString(0)) }
        var next = meta(db, "layer_fold_next")?.toIntOrNull()?.coerceIn(0, total) ?: 0
        var rewritten = 0
        while (next < total) {
            if (!keepGoing()) return FoldResult(false, total, rewritten, films, System.currentTimeMillis() - t0)
            val end = minOf(next + batch, total)
            db.beginTransaction()
            try {
                for (sl in next until end) if (foldGroup(db, PARTS[sl / Format2.GROUPS], sl % Format2.GROUPS, ids)) rewritten++
                setMeta(db, "layer_fold_next", end.toString())
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            next = end
        }
        db.beginTransaction()
        try {
            val day = day(db)
            reset(db)
            day?.let { setMeta(db, "layer_day", it) }   // the list now holds every day up to it
            setMeta(db, "layer_folded_at", System.currentTimeMillis().toString())
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return FoldResult(true, total, rewritten, films, System.currentTimeMillis() - t0)
    }

    /** One group of one part, list and layer together; true when it was written again. */
    private fun foldGroup(db: SQLiteDatabase, part: Format2.Part, g: Int, ids: Set<String>): Boolean {
        val sl = slot(part, g)
        val z = db.rawQuery("SELECT z FROM packed WHERE id = ?", arrayOf(sl.toString())).use { c -> if (c.moveToFirst()) c.getBlob(0) else null }
        val base = z?.let(Format2::inflate) ?: ""
        val layerText = groupText(db, sl)
        val baseLines = if (base.isEmpty()) 0 else base.split('\n').count { it.isNotEmpty() }
        val merged = merge(part, base, layerText, ids::contains)
        if (layerText == null && merged.size == baseLines) return false
        var out = merged
        if (part == Format2.Part.POSTERS) {
            // A code two films hold answers nothing (the build drops it): dropped here too.
            val owners = HashMap<String, HashSet<String>>()
            for (ln in out) owners.getOrPut(ln.substringBefore('\t')) { HashSet() }.add(ln.substringAfter('\t'))
            out = out.filter { (owners[it.substringBefore('\t')]?.size ?: 0) <= 1 }
        }
        val lines = out.distinct().sorted()
        if (lines.isEmpty()) db.execSQL("DELETE FROM packed WHERE id = ?", arrayOf<Any>(sl))
        else db.execSQL("INSERT OR REPLACE INTO packed (id, z) VALUES (?, ?)", arrayOf<Any>(sl, deflate(lines.joinToString("\n"))))
        return true
    }

    private fun deflate(text: String): ByteArray {
        val d = Deflater(9)
        try {
            d.setInput(text.toByteArray(Charsets.UTF_8)); d.finish()
            val out = ByteArrayOutputStream(text.length / 3 + 64)
            val buf = ByteArray(16 * 1024)
            while (!d.finished()) { val n = d.deflate(buf); out.write(buf, 0, n) }
            return out.toByteArray()
        } finally { d.end() }
    }
}
