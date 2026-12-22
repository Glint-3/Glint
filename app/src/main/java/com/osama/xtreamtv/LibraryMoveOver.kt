package com.osama.xtreamtv

import android.database.sqlite.SQLiteDatabase

/**
 * Step 5 of the new library (7 Dec): a TV that holds the complete packed list no longer needs the old partial
 * library rows in name_clue / poster_clue. Almost all of them are marked src = 0 (they came in before the mark
 * existed: emulator 7 Dec, 990,288 of 990,764 name rows and 917,934 of 917,942 poster rows), so they cannot be told
 * apart by the mark. Instead:
 * - name rows: those of films on none of this TV's playlists go (first version, a row only when the list repeats it,
 *   took 19 min on the emulator and kept 755,599 of 990,766 rows: the list leaves out many old other-language names).
 *   The rows of films on the playlists stay: Search's word index is filled from them and they keep today's answers.
 * - a poster row goes when the list (with its changes layer) gives its first 8 letters to that film and no other.
 *   titles.db gives the room back by itself (Android's auto_vacuum).
 *
 * In small steps, at most [batch] rows a transaction; what a stop left is found again the next time.
 * Done once per list version; again after a restore ([forget]). 22 Dec: the poster rows once more ([POSTERS_AGAIN]):
 * the details read ahead had saved every poster of every film again (owner's TV: 550,009 rows, 23 MB, a week after the
 * first clean-up); [Clues.postersToKeep] now leaves out what the list holds.
 */
object LibraryMoveOver {
    /** The mark of the second poster clean-up. */
    private const val POSTERS_AGAIN = "moveover_posters"

    private fun meta(db: SQLiteDatabase, k: String): String? =
        db.rawQuery("SELECT v FROM meta WHERE k = ?", arrayOf(k)).use { c -> if (c.moveToFirst()) c.getString(0) else null }
    private fun setMeta(db: SQLiteDatabase, k: String, v: String) = db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES (?, ?)", arrayOf(k, v))

    /** A whole list is in and its version was not moved over yet. */
    fun due(db: SQLiteDatabase): Boolean = runCatching {
        Format2Store.ready(db) && (wholeDue(db) || meta(db, POSTERS_AGAIN) == null)
    }.getOrDefault(false)

    private fun wholeDue(db: SQLiteDatabase) = meta(db, "moveover_done") != Format2Store.version(db).toString()

    /** Run again (after a restore brought old rows back). */
    fun forget(db: SQLiteDatabase) = runCatching { db.execSQL("DELETE FROM meta WHERE k IN ('moveover_done', 'moveover_next')") }

    class Result(val done: Boolean, val names: Int, val posters: Int, val fileBefore: Long, val fileAfter: Long, val ms: Long, val namesMs: Long = 0) {
        override fun toString() = (if (done) "done" else "stopped half way") +
            ": $names name rows and $posters poster rows the list already holds removed; titles.db ${fileBefore / 1_048_576} -> ${fileAfter / 1_048_576} MB, $ms ms (names $namesMs ms)"
    }

    fun run(db: SQLiteDatabase, keepGoing: () -> Boolean = { true }, batch: Int = 2000): Result {
        val t0 = System.currentTimeMillis()
        val file = java.io.File(db.path)
        val before = file.length()
        if (!Format2Store.ready(db)) return Result(false, 0, 0, before, before, 0)
        val layer = runCatching { PackedLayer.view(db) }.getOrNull()
        val version = Format2Store.version(db).toString()
        // Names already done for this list: only the poster rows (Search's word list is then left as it is).
        val namesDone = !wholeDue(db) || meta(db, "moveover_next") == version
        var names = 0
        var posters = 0
        // Names: the rows of films on none of this TV's playlists go, in pieces of a few hundred films (the complete list
        // has every name the matching needs: emulator 7 Dec, with all old rows gone 27,475 known against 27,464). The rows
        // of films on the playlists stay: Search's word index is filled from them and they keep today's answers.
        var namesMs = 0L
        if (!namesDone) {
            val t1 = System.currentTimeMillis()
            // In stretches of about 20,000 rows along the table's own order (k), each one short write.
            val notHere = "ref NOT IN (SELECT ref FROM titles WHERE ref IS NOT NULL)"
            var from = ""
            while (true) {
                rest()
                if (!keepGoing()) return Result(false, names, posters, before, file.length(), System.currentTimeMillis() - t0)
                val to = db.rawQuery("SELECT k FROM name_clue WHERE k > ? ORDER BY k LIMIT 1 OFFSET 20000", arrayOf(from)).use { c -> if (c.moveToFirst()) c.getString(0) else null }
                db.beginTransaction()
                try {
                    names += if (to == null) db.compileStatement("DELETE FROM name_clue WHERE k > ? AND $notHere").use { it.bindString(1, from); it.executeUpdateDelete() }
                    else db.compileStatement("DELETE FROM name_clue WHERE k > ? AND k <= ? AND $notHere").use { it.bindString(1, from); it.bindString(2, to); it.executeUpdateDelete() }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
                runCatching { db.rawQuery("PRAGMA wal_checkpoint(PASSIVE)", null).use { it.moveToFirst() } }
                if (to == null) break
                from = to
            }
            namesMs = System.currentTimeMillis() - t1
            setMeta(db, "moveover_next", version)   // the names are done for this list
        }
        val rows = posterRows(db)
        markRepeated(db, layer, rows)
        // In the table's own order, a stretch of [batch] rows a write, so each write stays in one small part of the file
        // (22 Dec, emulator: by the list's order every write touched the whole table, 43 MB in the write-ahead file).
        // A stretch is taken out whole and the few rows that stay are put back in the same write (one by one: 5,000 a second).
        val clear = db.compileStatement("DELETE FROM poster_clue WHERE file >= ? AND file < ?")
        val back = db.compileStatement("INSERT INTO poster_clue (file, ref, sure, src) VALUES (?, ?, ?, ?)")
        var at = rows.repeated.nextSetBit(0)
        while (at >= 0) {
            rest()
            if (!keepGoing()) return Result(false, names, posters, before, file.length(), System.currentTimeMillis() - t0, namesMs)
            // Whole codes only ('~' sorts after letters, digits, '-' and '_': every file name that starts with the code).
            var end = minOf(at + batch, rows.codes.size) - 1
            while (end + 1 < rows.codes.size && rows.codes[end + 1] == rows.codes[end]) end++
            val range = arrayOf(letters(rows.codes[at]), letters(rows.codes[end]) + "~")
            db.beginTransaction()
            try {
                // Read inside the write: a row saved since the marks were made stays too.
                val stay = ArrayList<Array<Any>>()
                var gone = 0
                db.rawQuery("SELECT file, ref, sure, src FROM poster_clue WHERE file >= ? AND file < ?", range).use { c ->
                    while (c.moveToNext()) {
                        if (rows.isRepeated(c.getString(0), c.getString(1))) gone++
                        else stay.add(arrayOf(c.getString(0), c.getString(1), c.getLong(2), c.getLong(3)))
                    }
                }
                clear.bindString(1, range[0]); clear.bindString(2, range[1]); clear.executeUpdateDelete()
                for (r in stay) {
                    back.bindString(1, r[0] as String); back.bindString(2, r[1] as String); back.bindLong(3, r[2] as Long); back.bindLong(4, r[3] as Long)
                    back.executeInsert()
                }
                db.setTransactionSuccessful()
                posters += gone
            } finally { db.endTransaction() }
            at = rows.repeated.nextSetBit(end + 1)
            // The write-ahead file is copied back after each step (so it does not grow); emptied for good at the end.
            runCatching { db.rawQuery("PRAGMA wal_checkpoint(PASSIVE)", null).use { it.moveToFirst() } }
        }
        db.beginTransaction()
        try {
            setMeta(db, "moveover_done", version)
            setMeta(db, POSTERS_AGAIN, "1")
            db.execSQL("DELETE FROM meta WHERE k = 'moveover_next'")
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        // The dead copy of the name list (only the removed RatingsDb.searchNames made it): gone where it is.
        runCatching { db.execSQL("DROP INDEX IF EXISTS name_clue_ref") }
        runCatching { db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() } }
        return Result(true, names, posters, before, file.length(), System.currentTimeMillis() - t0, namesMs)
    }

    /**
     * The TV is in use: wait (TV 7 Dec, a slow and nearly full storage: the first version kept it busy for half an hour).
     * Between steps only; a step is short.
     */
    private fun rest() {
        var waited = 0
        while (waited < 600 && (keyJustPressed() || RatingsFill.videoBusy())) { Thread.sleep(500); waited++ }
    }

    /** No key pressed yet (0) counts as quiet: right after start, or in tests where the clock stands still. */
    private fun keyJustPressed(): Boolean {
        val at = Diag.lastKeyAt
        return at > 0L && android.os.SystemClock.uptimeMillis() - at < 3_000
    }

    /** The TV's poster rows in the table's order, small (12 bytes a row): the first 8 letters and the film. */
    private class PosterRows(val codes: LongArray, val films: IntArray, val repeated: java.util.BitSet) {
        /** The first place of [key] in [codes], or below 0. */
        fun first(key: Long): Int {
            var i = java.util.Arrays.binarySearch(codes, key)
            while (i > 0 && codes[i - 1] == key) i--
            return i
        }
        fun isRepeated(file: String, ref: String): Boolean {
            if (file.length < 8) return false
            val f = Format2.idOf(ref)?.let(::film) ?: return false
            val key = number(file)
            var i = first(key)
            while (i >= 0 && i < codes.size && codes[i] == key) { if (films[i] == f && repeated.get(i)) return true; i++ }
            return false
        }
    }

    /** 8 letters as a number that sorts as the letters do. */
    private fun number(code: String): Long { var n = 0L; for (i in 0 until 8) n = (n shl 7) or (code[i].code and 127).toLong(); return n }
    private fun letters(n: Long): String = String(CharArray(8) { i -> ((n shr (7 * (7 - i))) and 127).toInt().toChar() })
    /** A film's id ("m603", "s1399") as one number, a series below 0; 0 when it is neither. */
    private fun film(id: String): Int = (id.drop(1).toIntOrNull() ?: 0).let { n -> when (id.firstOrNull()) { 'm' -> n; 's' -> -n; else -> 0 } }

    private fun posterRows(db: SQLiteDatabase): PosterRows {
        var codes = LongArray(1 shl 16); var films = IntArray(1 shl 16); var n = 0
        db.rawQuery("SELECT substr(file, 1, 8), ref FROM poster_clue WHERE length(file) >= 8 ORDER BY file", null).use { c ->
            while (c.moveToNext()) {
                val f = Format2.idOf(c.getString(1))?.let(::film) ?: 0
                if (f == 0) continue
                if (n == codes.size) { codes = codes.copyOf(n * 2); films = films.copyOf(n * 2) }
                codes[n] = number(c.getString(0)); films[n] = f; n++
            }
        }
        return PosterRows(codes.copyOf(n), films.copyOf(n), java.util.BitSet(n))
    }

    /** Marks the rows that say what the list (with its changes layer) answers today. Reads only. */
    private fun markRepeated(db: SQLiteDatabase, layer: PackedLayer.Layer?, rows: PosterRows) {
        if (rows.codes.isEmpty()) return
        for (g in 0 until Format2.GROUPS) {
            val lines = PackedLayer.merge(Format2.Part.POSTERS, blob(db, Format2.Part.POSTERS, g).orEmpty(), layer?.lines(Format2.Part.POSTERS, g)) { layer?.has(it) == true }
            val owners = HashMap<String, HashSet<String>>()
            for (ln in lines) { val p = ln.split('\t'); if (p.size >= 2 && p[0].length == 8) owners.getOrPut(p[0]) { HashSet(2) }.add(p[1]) }
            for ((code, ids) in owners) {
                val f = film(ids.singleOrNull() ?: continue)
                val key = number(code)
                var i = rows.first(key)
                if (i < 0 || f == 0) continue
                while (i < rows.codes.size && rows.codes[i] == key) { if (rows.films[i] == f) rows.repeated.set(i); i++ }
            }
        }
    }

    private fun blob(db: SQLiteDatabase, part: Format2.Part, g: Int): String? =
        db.rawQuery("SELECT z FROM packed WHERE id = ?", arrayOf((part.ordinal * Format2.GROUPS + g).toString())).use { c -> if (c.moveToFirst()) c.getBlob(0) else null }
            ?.let(Format2::inflate)?.takeIf { it.isNotEmpty() }
}
