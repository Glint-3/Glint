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
 * - a poster row goes when the list gives its first 8 letters to that film and no other; films in the changes layer
 *   are left alone until it is folded. titles.db gives the room back by itself (Android's auto_vacuum).
 *
 * In small steps, each remembered (a stop goes on from the next group), at most [batch] groups a transaction.
 * Done once per list version; again after a restore ([forget]).
 */
object LibraryMoveOver {
    private fun meta(db: SQLiteDatabase, k: String): String? =
        db.rawQuery("SELECT v FROM meta WHERE k = ?", arrayOf(k)).use { c -> if (c.moveToFirst()) c.getString(0) else null }
    private fun setMeta(db: SQLiteDatabase, k: String, v: String) = db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES (?, ?)", arrayOf(k, v))

    /** A whole list is in and its version was not moved over yet. */
    fun due(db: SQLiteDatabase): Boolean = runCatching {
        Format2Store.ready(db) && meta(db, "moveover_done") != Format2Store.version(db).toString()
    }.getOrDefault(false)

    /** Run again (after a restore brought old rows back). */
    fun forget(db: SQLiteDatabase) = runCatching { db.execSQL("DELETE FROM meta WHERE k IN ('moveover_done', 'moveover_next')") }

    class Result(val done: Boolean, val names: Int, val posters: Int, val fileBefore: Long, val fileAfter: Long, val ms: Long, val namesMs: Long = 0) {
        override fun toString() = (if (done) "done" else "stopped half way") +
            ": $names name rows and $posters poster rows the list already holds removed; titles.db ${fileBefore / 1_048_576} -> ${fileAfter / 1_048_576} MB, $ms ms (names $namesMs ms)"
    }

    fun run(db: SQLiteDatabase, keepGoing: () -> Boolean = { true }, batch: Int = 128): Result {
        val t0 = System.currentTimeMillis()
        val file = java.io.File(db.path)
        val before = file.length()
        if (!Format2Store.ready(db)) return Result(false, 0, 0, before, before, 0)
        val layer = runCatching { PackedLayer.view(db) }.getOrNull()
        val version = Format2Store.version(db).toString()
        // Slots 0..4095 names (done in one go below), 4096..8191 posters.
        val total = 2 * Format2.GROUPS
        var next = meta(db, "moveover_next")?.toIntOrNull()?.coerceIn(0, total) ?: 0
        var names = 0
        var posters = 0
        val delPoster = db.compileStatement("DELETE FROM poster_clue WHERE file >= ? AND file < ? AND ref = ?")
        // Names: the rows of films on none of this TV's playlists go, in pieces of a few hundred films (the complete list
        // has every name the matching needs: emulator 7 Dec, with all old rows gone 27,475 known against 27,464). The rows
        // of films on the playlists stay: Search's word index is filled from them and they keep today's answers.
        var namesMs = 0L
        if (next == 0) {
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
            next = Format2.GROUPS
            setMeta(db, "moveover_next", next.toString())
        }
        while (next < total) {
            rest()
            if (!keepGoing()) return Result(false, names, posters, before, file.length(), System.currentTimeMillis() - t0)
            val end = minOf(next + batch, total)
            db.beginTransaction()
            try {
                for (sl in next until end) {
                    val g = sl % Format2.GROUPS
                    if (sl < Format2.GROUPS) continue
                        val text = blob(db, Format2.Part.POSTERS, g) ?: continue
                        val owners = HashMap<String, HashSet<String>>()
                        for (ln in text.split('\n')) { val p = ln.split('\t'); if (p.size >= 2) owners.getOrPut(p[0]) { HashSet() }.add(p[1]) }
                        for ((code, ids) in owners) {
                            val id = ids.singleOrNull() ?: continue
                            if (layer?.has(id) == true) continue
                            val ref = Format2.refOf(id) ?: continue
                            delPoster.clearBindings()
                            // Every file name that starts with the code ('~' sorts after letters, digits, '-' and '_').
                            delPoster.bindString(1, code); delPoster.bindString(2, "$code~"); delPoster.bindString(3, ref)
                            posters += delPoster.executeUpdateDelete()
                        }
                }
                setMeta(db, "moveover_next", end.toString())
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            // The write-ahead file is copied back after each step (so it does not grow); emptied for good at the end.
            runCatching { db.rawQuery("PRAGMA wal_checkpoint(PASSIVE)", null).use { it.moveToFirst() } }
            next = end
        }
        db.beginTransaction()
        try {
            setMeta(db, "moveover_done", version)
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

    private fun blob(db: SQLiteDatabase, part: Format2.Part, g: Int): String? =
        db.rawQuery("SELECT z FROM packed WHERE id = ?", arrayOf((part.ordinal * Format2.GROUPS + g).toString())).use { c -> if (c.moveToFirst()) c.getBlob(0) else null }
            ?.let(Format2::inflate)?.takeIf { it.isNotEmpty() }
}
