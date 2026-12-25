package com.osama.xtreamtv

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray

/**
 * What can always be fetched again is kept like a cache, not for ever (owner, 7 Dec 2026: "why keep on the library
 * what is not in use"). Once a day, quietly:
 * - a season's episodes not refreshed for [DAYS] days (a page opened again refreshes it after 7 days anyway);
 * - a title page's extras (trailers, the cast's characters, seasons) after [PAGE_DAYS] days: from then on they are asked
 *   for again anyway when the page is opened (TitleExtras.fresh), so keeping them saves nothing (25 Dec);
 * - a person's page not opened for [DAYS] days;
 * - everything about a film that left every playlist (details, picture addresses, trailers, cast links, genres,
 *   seasons) once it has been away [DAYS] days. It comes back with the film, like any new film's details.
 * Never: anything of a film in My list, Continue watching, a resume point or a watched mark, on any playlist.
 * With little room left (SpaceGuard) [LOW_DAYS] instead. Nothing here is shown on a screen that is open.
 */
object CacheExpiry {
    const val DAYS = 30
    const val LOW_DAYS = 7
    const val PAGE_DAYS = 14
    private const val DAY_MS = 86_400_000L
    private val REF = Regex("tmdb/(movie|show)/[0-9]+")

    class Result(val seasons: Int, val people: Int, val films: Int, val waiting: Int, val ms: Long, val pages: Int = 0) {
        override fun toString() = "$pages title pages, $seasons seasons, $people person pages, $films films that left the playlists removed; $waiting films away, waiting; $ms ms"
    }

    private fun meta(db: SQLiteDatabase, k: String): String? =
        db.rawQuery("SELECT v FROM meta WHERE k = ?", arrayOf(k)).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    /** Once a day (the day is remembered in the library). */
    fun runIfDue(db: SQLiteDatabase, now: Long = System.currentTimeMillis()): Result? {
        val day = (now / DAY_MS).toString()
        if (meta(db, "cache_expiry_day") == day) return null
        val r = run(db, now, if (SpaceGuard.low()) LOW_DAYS else DAYS, ::restForRemote, downloaded())
        db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('cache_expiry_day', ?)", arrayOf(day))
        return r
    }

    /** "TYPE:id" of what is downloaded on this TV or tablet: its page may be opened with no internet. */
    private fun downloaded(): Set<String> = runCatching {
        Downloads.all(XtreamApp.context).mapTo(HashSet()) { d -> d.entry.seriesId?.let { "SERIES:$it" } ?: "MOVIE:${d.entry.id}" }
    }.getOrDefault(emptySet())

    /** Between two pieces: the remote first, a few seconds at most. */
    private fun restForRemote() {
        val until = android.os.SystemClock.uptimeMillis() + 3_000
        while (android.os.SystemClock.uptimeMillis().let { it < until && it - Diag.lastKeyAt < 1_000 }) Thread.sleep(100)
    }

    private fun hasTable(db: SQLiteDatabase, t: String) =
        db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(t)).use { it.moveToFirst() }

    /** The films the family uses: on a playlist now, or in My list, Continue watching, a resume point or a watched mark. */
    internal fun inUse(db: SQLiteDatabase): Set<String> {
        val keep = HashSet<String>()
        db.rawQuery("SELECT DISTINCT ref FROM titles WHERE ref LIKE 'tmdb/%'", null).use { c -> while (c.moveToNext()) keep.add(c.getString(0)) }
        keep.addAll(personal(db))
        return keep
    }

    /** The films somebody here chose: My list, Continue watching, a resume point or a watched mark. */
    internal fun personal(db: SQLiteDatabase, also: Set<String> = emptySet()): Set<String> {
        val keep = HashSet<String>()
        // "TYPE:id" of the playlists' own numbers, turned into films in ONE reading of the titles (each used to read them all).
        val byId = HashSet<String>(also)
        if (hasTable(db, "store")) db.rawQuery(
            "SELECT k, v FROM store WHERE name LIKE 'playlist_%' AND (k LIKE 'favorites_%' OR k = 'continue' OR k = 'continue_series' OR k = 'watched' OR k LIKE 'pos_w:%')", null,
        ).use { c ->
            while (c.moveToNext()) {
                val k = c.getString(0); val v = c.getString(1) ?: ""
                // Work keys ("w:tmdb/show/1399:s2:e6") in the key or the value.
                REF.findAll(k).forEach { keep.add(it.value) }
                REF.findAll(v).forEach { keep.add(it.value) }
                if (k == "continue" || k == "continue_series" || k.startsWith("favorites_")) runCatching {
                    val a = JSONArray(v)
                    for (i in 0 until a.length()) {
                        val o = a.optJSONObject(i) ?: continue
                        val series = o.optString("series").takeIf { it.isNotEmpty() && it != "null" }
                        byId.add(if (series != null) "SERIES:$series" else "${o.optString("type")}:${o.optString("id")}")
                    }
                }
            }
        }
        if (byId.isNotEmpty()) db.rawQuery("SELECT type, id, ref FROM titles WHERE ref LIKE 'tmdb/%'", null).use { c ->
            while (c.moveToNext()) if ("${c.getString(0)}:${c.getString(1)}" in byId) keep.add(c.getString(2))
        }
        return keep
    }

    fun run(db: SQLiteDatabase, now: Long = System.currentTimeMillis(), days: Int = DAYS, rest: () -> Unit = {}, downloaded: Set<String> = emptySet()): Result {
        val t0 = System.currentTimeMillis()
        val before = now - days * DAY_MS
        val keep = inUse(db)
        var seasons = 0; var people = 0; var films = 0
        db.execSQL("CREATE TABLE IF NOT EXISTS left_works (ref TEXT PRIMARY KEY, at INTEGER NOT NULL) WITHOUT ROWID")

        // Title pages past their two weeks, but for the family's own films (a page to show when nothing answers).
        var pages = 0
        if (hasTable(db, "extras")) {
            val mine = personal(db, downloaded)
            val old = ArrayList<Long>()
            db.rawQuery("SELECT rowid, ref FROM extras WHERE at < ? ORDER BY rowid", arrayOf((now - PAGE_DAYS * DAY_MS).toString())).use { c ->
                while (c.moveToNext()) if (c.getString(1) !in mine) old.add(c.getLong(0))
            }
            db.compileStatement("DELETE FROM extras WHERE rowid = ?").use { st -> inPieces(db, old, rest) { id -> st.bindLong(1, id); pages += st.executeUpdateDelete() } }
        }

        // Seasons: not refreshed for [days] days, of series nobody is watching.
        if (hasTable(db, "season_episodes")) {
            val old = ArrayList<Pair<String, Int>>()
            db.rawQuery("SELECT ref, season FROM season_episodes WHERE at < ?", arrayOf(before.toString())).use { c -> while (c.moveToNext()) old.add(c.getString(0) to c.getInt(1)) }
            inPieces(db, old.filter { it.first !in keep }, rest) { (ref, season) ->
                seasons += db.compileStatement("DELETE FROM season_episodes WHERE ref = ? AND season = ?").use { it.bindString(1, ref); it.bindLong(2, season.toLong()); it.executeUpdateDelete() }
            }
        }
        // People's pages not opened for [days] days (opened again, they are fetched again).
        if (hasTable(db, "person_page")) people = db.compileStatement("DELETE FROM person_page WHERE at < ?").use { it.bindLong(1, before); it.executeUpdateDelete() }

        // Films that left every playlist: noted the day they left, removed after [days] days away.
        val held = ArrayList<String>()
        db.rawQuery("SELECT ref FROM works", null).use { c -> while (c.moveToNext()) held.add(c.getString(0)) }
        val away = held.filter { it.startsWith("tmdb/") && it !in keep }
        db.beginTransaction()
        try {
            db.compileStatement("INSERT OR IGNORE INTO left_works (ref, at) VALUES (?, ?)").use { st -> for (r in away) { st.bindString(1, r); st.bindLong(2, now); st.executeInsert() } }
            // Back on a playlist (or in My list): no longer waiting.
            val back = ArrayList<String>()
            db.rawQuery("SELECT ref FROM left_works", null).use { c -> while (c.moveToNext()) c.getString(0).let { if (it in keep) back.add(it) } }
            db.compileStatement("DELETE FROM left_works WHERE ref = ?").use { st -> for (r in back) { st.bindString(1, r); st.executeUpdateDelete() } }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        val gone = ArrayList<String>()
        db.rawQuery("SELECT ref FROM left_works WHERE at < ?", arrayOf(before.toString())).use { c -> while (c.moveToNext()) gone.add(c.getString(0)) }
        val tables = listOf("works" to "ref", "extras" to "ref", "work_people" to "ref", "work_genres" to "ref", "work_keywords" to "ref",
            "work_seasons" to "ref", "season_episodes" to "ref", "art" to "key").filter { hasTable(db, it.first) }
        inPieces(db, gone, rest) { ref ->
            for ((t, col) in tables) db.compileStatement("DELETE FROM $t WHERE $col = ?").use { it.bindString(1, ref); it.executeUpdateDelete() }
            if (hasTable(db, "art")) db.compileStatement("DELETE FROM art WHERE key = ?").use { it.bindString(1, "$ref|ar"); it.executeUpdateDelete() }
            db.compileStatement("DELETE FROM left_works WHERE ref = ?").use { it.bindString(1, ref); it.executeUpdateDelete() }
            films++
        }
        runCatching { db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() } }
        val waiting = db.rawQuery("SELECT count(*) FROM left_works", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        return Result(seasons, people, films, waiting, System.currentTimeMillis() - t0, pages)
    }

    /** A few hundred at a time, each piece one short write (other writers get in between). */
    private fun <T> inPieces(db: SQLiteDatabase, list: List<T>, rest: () -> Unit, each: (T) -> Unit) {
        for (piece in list.chunked(300)) {
            rest()
            db.beginTransaction()
            try { piece.forEach(each); db.setTransactionSuccessful() } finally { db.endTransaction() }
        }
    }
}
