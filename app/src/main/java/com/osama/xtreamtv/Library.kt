package com.osama.xtreamtv

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Library data (agreed with the owner 2026-11-10): a backup of what the app has looked up, so another
 * TV does not have to look it all up again. Only the titles database goes in the file: which title is
 * which movie or series, and each one's scores, cast, genres, year, length and poster link.
 *
 * Never in the file: playlist names, logins, server addresses, the MDBList or TMDB key, anything
 * watched. A playlist is written as a fingerprint (a one-way scramble of its server and username):
 * another TV with the same playlist recognises it, and nobody can read the name or address out of it.
 *
 * Restore only adds: nothing this TV already has is removed, the newer copy of a title's scores wins,
 * and a "wrong match" mark made here stays. A playlist that is not on this TV is kept for later and
 * used when that playlist is added. Before Restore or Clear changes anything, the database as it was
 * is copied aside (the last one only), for "Undo last change".
 *
 * 3.0 (fd15, 2026-11-18): the file also carries the library's newer parts (pictures chosen, each
 * series' episodes, a series' status and next episode, the owner's "Wrong title" choices, people's
 * film lists), and is packed (gzip): about a third of the database's size. Older unpacked files
 * (2.5) are still read. Picture-server health is not carried: it is about the last six hours, and
 * a provider's picture server may be its own address.
 */
object Library {
    private const val FILE_START = "xtream-tv-library"
    private const val FILE_END = ".xtlib"

    /** "xtream-tv-library-2026-11-11.xtlib": the date in the name, so a new backup doesn't replace an older one. */
    fun fileName(): String = FILE_START + "-" + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()) + FILE_END
    private const val SCHEMA = "2"

    /** Used when the TV has no file picker: the app's own folder (no permission needed). */
    fun fallbackFile(context: Context): File = File(context.getExternalFilesDir(null) ?: context.filesDir, fileName())

    /** Without a file picker: the newest library file in the app's own folder, or null. */
    fun newestFallback(context: Context): File? =
        (context.getExternalFilesDir(null) ?: context.filesDir).listFiles { f -> f.isFile && f.name.startsWith(FILE_START) && f.name.endsWith(FILE_END) }
            ?.maxByOrNull { it.lastModified() }

    private fun dbFile(context: Context) = context.getDatabasePath("titles.db")
    private fun undoFile(context: Context) = File(context.filesDir, "library-undo.db")
    private fun sp(context: Context) = Stores.open(context, "ratings_fill")

    class Cancelled : Exception()

    /** A playlist as the file knows it: "fp:" and 20 characters, the same on every TV that has this playlist. */
    fun fingerprint(p: Playlist): String {
        val text = "xtreamtv-library|" + p.base.trim().lowercase().trimEnd('/') + "|" + p.username
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return "fp:" + hash.joinToString("") { "%02x".format(it) }.take(20)
    }

    /** Android TV ships a placeholder file picker that only says "no app can do this": check for a real one. */
    fun hasFilePicker(context: Context, action: String): Boolean {
        val intent = Intent(action).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        val info = context.packageManager.resolveActivity(intent, 0)?.activityInfo ?: return false
        val pkg = info.packageName.lowercase()
        if ("stub" in pkg) return false
        val isTv = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        return !isTv || "documentsui" in pkg || pkg == "android"
    }

    /**
     * The database as it is now, copied whole while nothing writes to it: the file and its
     * write-ahead log together (the newest writes may be in the log only), then folded into one
     * plain file ([RatingsDb.foldIn]).
     */
    private fun copyDatabase(context: Context, to: File) {
        Ratings.flush()
        val db = Ratings.db.writableDatabase
        val live = dbFile(context)
        for (side in listOf("-journal", "-wal", "-shm")) File(to.path + side).delete()
        // R7 (review 28 Nov): on Android 11+ (SQLite 3.27+) VACUUM INTO copies from a read snapshot, so the TV's own
        // writes (watch progress, the daily update) never wait for the copy; older TVs copy the file as before.
        if (android.os.Build.VERSION.SDK_INT >= 30 && runCatching { to.delete(); db.execSQL("VACUUM INTO ?", arrayOf<Any>(to.path)); to.isFile && to.length() > 0 }.getOrDefault(false)) return
        db.beginTransaction()
        try {
            live.copyTo(to, overwrite = true)
            File(live.path + "-wal").takeIf { it.exists() }?.copyTo(File(to.path + "-wal"), overwrite = true)
        } finally {
            db.endTransaction()
        }
        RatingsDb.foldIn(to)
    }

    // ---- Back up ----

    /** Indexes the file doesn't need (Restore reads it from start to end): left out to keep it small. */
    private val SPARE_INDEXES = listOf("titles_ref", "titles_name_key", "work_people_pid", "work_genres_gid", "work_keywords_kid", "episodes_series", "person_works_ref")

    /** Free room needed to make a backup of the library now, and the room this TV has. */
    fun backupRoom(context: Context): Pair<Long, Long> =
        BackupFormat.roomForLibrary(runCatching { dbFile(context).length() }.getOrDefault(0L)) to runCatching { context.cacheDir.usableSpace }.getOrDefault(Long.MAX_VALUE)

    /** The backup, packed, into [out] (the library file of 3.0). Call off the screen's thread. */
    fun writePacked(context: Context, out: File) {
        val tmp = File(context.cacheDir, "library-pack.db")
        try {
            export(context, tmp)
            java.util.zip.GZIPOutputStream(out.outputStream().buffered(64 * 1024), 64 * 1024).use { o -> tmp.inputStream().buffered(64 * 1024).use { it.copyTo(o, 64 * 1024) } }
        } finally {
            tmp.delete()
            File(tmp.path + "-journal").delete()
        }
    }

    private fun head(file: File, n: Int = 16): ByteArray = file.inputStream().use { i ->
        val b = ByteArray(n)
        var got = 0
        while (got < n) { val k = i.read(b, got, n - got); if (k < 0) break; got += k }
        b.copyOf(got)
    }

    /** A library file: a database (2.5, or unpacked) or a packed one (3.0). The schema is checked on Restore. */
    fun looksLikeLibrary(file: File): Boolean = file.isFile && BackupFormat.kindOf(head(file)).let { it == BackupFormat.Kind.SQLITE || it == BackupFormat.Kind.GZIP }

    /** [file] as a database: unpacked next to it when it is packed (that copy is the caller's to delete). */
    private fun unpacked(file: File): File {
        if (BackupFormat.kindOf(head(file)) != BackupFormat.Kind.GZIP) return file
        val db = File(file.path + ".db")
        java.util.zip.GZIPInputStream(file.inputStream().buffered(64 * 1024), 64 * 1024).use { i -> db.outputStream().buffered(64 * 1024).use { i.copyTo(it, 64 * 1024) } }
        return db
    }

    /** Writes the backup into [out]. Call off the screen's thread. */
    fun export(context: Context, out: File) {
        // The copy starts as the whole library, personal data and all, and is scrubbed in place: it
        // only gets its real name when the scrubbing is done, and is deleted if anything fails
        // (code check, 2026-11-20: a failed export left the unscrubbed copy where it is meant to be
        // copied off the TV).
        val part = File(out.path + ".part")
        try {
            exportInto(context, part)
            out.delete()
            if (!part.renameTo(out)) { part.copyTo(out, overwrite = true); part.delete() }
        } catch (t: Throwable) {
            part.delete(); File(part.path + "-journal").delete()
            throw t
        }
    }

    private fun exportInto(context: Context, out: File) = RatingsFill.exclusive {
        copyDatabase(context, out)
        val x = SQLiteDatabase.openDatabase(out.path, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            // Playlists become fingerprints; this TV's own names for them never leave it.
            for (p in Prefs(context).playlists()) {
                val fp = fingerprint(p)
                x.execSQL("UPDATE OR REPLACE titles SET pl = ? WHERE pl = ?", arrayOf(fp, p.id))
                for (t in listOf("titles", "works", "work_people", "work_genres", "work_keywords", "work_seasons")) {
                    x.execSQL("UPDATE OR IGNORE $t SET ref = replace(ref, ?, ?) WHERE ref LIKE ?", arrayOf("local/${p.id}/", "local/$fp/", "local/${p.id}/%"))
                }
            }
            // Each series' episodes are kept per playlist too.
            if (hasTable(x, "main", "episodes")) for (p in Prefs(context).playlists()) {
                x.execSQL("UPDATE OR REPLACE episodes SET pl = ? WHERE pl = ?", arrayOf(fingerprint(p), p.id))
            }
            // Titles of playlists no longer on this TV (and not kept from a restore) are left out.
            x.execSQL("DELETE FROM titles WHERE pl NOT LIKE 'fp:%'")
            if (hasTable(x, "main", "episodes")) x.execSQL("DELETE FROM episodes WHERE pl NOT LIKE 'fp:%'")
            x.execSQL("DELETE FROM playlists")
            // The person's own data (favourites, progress, watched, taste, new episodes, what they open)
            // is not library data: it goes with the playlist backup (Backup), never in a library file
            // that may be given to a friend (owner, 2026-11-18). Trending and the dubbed sets are rebuilt by themselves.
            if (hasTable(x, "main", "store")) x.execSQL("DELETE FROM store")
            // Kept under this TV's own playlist names; each title's page asks again by itself.
            if (hasTable(x, "main", "page_extras")) x.execSQL("DELETE FROM page_extras")
            // Episode lists are fetched again when a series is opened (CacheExpiry, 7 Dec): not carried in a backup.
            if (hasTable(x, "main", "season_episodes")) x.execSQL("DELETE FROM season_episodes")
            // This TV's own notes: which picture servers failed lately (may name the provider's own server).
            if (hasTable(x, "main", "picture_health")) x.execSQL("DELETE FROM picture_health")
            for (i in SPARE_INDEXES) x.execSQL("DROP INDEX IF EXISTS $i")
            x.execSQL("CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT)")
            // Only what the file says about itself: never this TV's fill progress.
            x.execSQL("DELETE FROM meta")
            x.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('library', ?)", arrayOf(RatingsDb.VERSION.toString()))
            x.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('schema', ?)", arrayOf(SCHEMA))
            x.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('made_at', ?)", arrayOf(System.currentTimeMillis().toString()))
            x.execSQL("VACUUM")
        } finally {
            x.close()
        }
        File(out.path + "-journal").delete()
        Diag.log("ratings", "library data backed up")
    }

    // ---- Restore ----

    /** One playlist of the backup, as the Settings card shows it. [playlist]: this TV's id for it, or null when it is not on this TV. */
    class Section(val playlist: String?, val movies: Int, val moviesOf: Int, val series: Int, val seriesOf: Int, val titles: Int) {
        fun toJson() = JSONObject().put("p", playlist ?: "").put("m", movies).put("mo", moviesOf).put("s", series).put("so", seriesOf).put("t", titles)
    }

    class Summary(val at: Long, val backupAt: Long, val sections: List<Section>, val worksNew: Int, val worksHad: Int) {
        fun toJson() = JSONObject().put("a", at).put("b", backupAt).put("n", worksNew).put("h", worksHad).put("s", JSONArray(sections.map { it.toJson() }))
    }

    fun lastSummary(context: Context): Summary? = runCatching {
        val o = JSONObject(sp(context).getString("last_restore", null) ?: return null)
        val a = o.getJSONArray("s")
        Summary(o.optLong("a"), o.optLong("b"), (0 until a.length()).map { i ->
            val s = a.getJSONObject(i)
            Section(s.optString("p").takeIf { it.isNotEmpty() }, s.optInt("m"), s.optInt("mo"), s.optInt("s"), s.optInt("so"), s.optInt("t"))
        }, o.optInt("n"), o.optInt("h"))
    }.getOrNull()

    private fun count(db: SQLiteDatabase, sql: String, vararg args: String): Int =
        db.rawQuery(sql, args).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    private fun hasTable(db: SQLiteDatabase, schema: String, table: String): Boolean =
        count(db, "SELECT COUNT(*) FROM $schema.sqlite_master WHERE type = 'table' AND name = ?", table) > 0

    private fun columns(db: SQLiteDatabase, schema: String, table: String): List<String> {
        val out = ArrayList<String>()
        db.rawQuery("PRAGMA $schema.table_info($table)", null).use { c -> val i = c.getColumnIndex("name"); while (c.moveToNext()) out.add(c.getString(i)) }
        return out
    }

    /** The columns [table] has both here and in the file (a file from an older version has fewer). */
    private fun shared(db: SQLiteDatabase, table: String): List<String> {
        val b = columns(db, "b", table).toHashSet()
        return columns(db, "main", table).filter { it in b }
    }

    /**
     * Adds the backup in [file] to this TV's database. [onProgress]: 0..100 and what is being matched
     * (this TV's own playlist names only). [cancelled]: checked between steps; a cancelled restore
     * changes nothing. Call off the screen's thread.
     */
    fun import(context: Context, file: File, onProgress: (Int, String) -> Unit, cancelled: () -> Boolean): Summary = RatingsFill.exclusive {
        val db = try { unpacked(file) } catch (e: IOException) { throw IOException("This is not a library data file") }
        try {
            importDb(context, db, onProgress, cancelled)
        } finally {
            if (db != file) { db.delete(); File(db.path + "-journal").delete() }
        }
    }

    private fun importDb(context: Context, file: File, onProgress: (Int, String) -> Unit, cancelled: () -> Boolean): Summary {
        // Is it one of ours?
        val backupAt = try {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { b ->
                val schema = b.rawQuery("SELECT v FROM meta WHERE k = 'schema'", null).use { c -> if (c.moveToFirst()) c.getString(0) else null }
                if (schema != SCHEMA) throw IOException("This file is from another version of the app")
                b.rawQuery("SELECT v FROM meta WHERE k = 'made_at'", null).use { c -> if (c.moveToFirst()) c.getString(0).toLongOrNull() ?: 0L else 0L }
            }
        } catch (e: android.database.sqlite.SQLiteException) {
            throw IOException("This is not a library data file")
        }
        onProgress(2, "Saving a safety copy")
        // The copy that lets this be undone is as big as the library: it is made only when the TV
        // keeps room after it (TV, 2026-11-20: 4 GB in all; the copies had left too little to
        // install an update). The earlier copy goes first either way: it would be undoing an older state.
        keepUndo(context, UNDO_RESTORE)

        val prefs = Prefs(context)
        val mine = prefs.playlists().associate { fingerprint(it) to it }
        val db = Ratings.db.writableDatabase
        // Android switches write-ahead logging off for an attached file, and refuses while another
        // connection is in use: tried again for a few seconds (code check, 20 Nov).
        var attached = false
        for (attempt in 0 until 40) {
            try { db.execSQL("ATTACH DATABASE ? AS b", arrayOf(file.path)); attached = true; break } catch (e: IllegalStateException) { Thread.sleep(250) }
        }
        if (!attached) throw IOException("The library is busy: try again in a moment")
        val sections = ArrayList<Section>()
        var worksNew = 0
        var worksHad = 0
        try {
            db.beginTransaction()
            try {
                fun step(percent: Int, label: String) {
                    if (cancelled()) throw Cancelled()
                    onProgress(percent, label)
                }
                step(6, "Scores and details")
                // A file made before stories, keywords and season years were saved has none of them.
                val newer = count(db, "SELECT COUNT(*) FROM b.sqlite_master WHERE type = 'table' AND name = 'work_keywords'") > 0
                val inBackup = count(db, "SELECT COUNT(*) FROM b.works WHERE ref NOT LIKE 'local/%'")
                worksHad = count(db, "SELECT COUNT(*) FROM b.works bw JOIN works w ON w.ref = bw.ref WHERE bw.ref NOT LIKE 'local/%'")
                worksNew = inBackup - worksHad
                // Where both have a title, the newer scores win; a year or length this TV lacks is filled in.
                // (This TV's own story and "asked TMDB" mark stay with the row.)
                // (Everything else this TV knows about the work stays with the row: story, "asked TMDB", language, film series…)
                val workCols = shared(db, "works")
                val fromBackup = setOf("imdb", "rt", "at", "trailer", "trailer_ok", "award", "award_ok", "poster", "poster_ok")
                val mainCols = columns(db, "main", "works")
                db.execSQL(
                    "INSERT OR REPLACE INTO works (${mainCols.joinToString()}) SELECT " + mainCols.joinToString { c ->
                        when {
                            c == "ref" -> "bw.ref"
                            c in fromBackup && c in workCols -> "bw.$c"
                            (c == "year" || c == "minutes") && c in workCols -> "CASE WHEN bw.$c > 0 THEN bw.$c ELSE w.$c END"
                            else -> "w.$c"
                        }
                    } + " FROM b.works bw JOIN works w ON w.ref = bw.ref WHERE bw.at > w.at",
                )
                // New works come whole, with everything the file knows.
                db.execSQL("INSERT OR IGNORE INTO works (${workCols.joinToString()}) SELECT ${workCols.joinToString()} FROM b.works")
                // A work both have: what this TV lacks is filled in from the file (version 7 to 9 parts).
                for (c in listOf("coll", "name", "status", "seasons", "episodes", "next_air", "last_air", "en_name")) if (c in workCols) {
                    db.execSQL("UPDATE works SET $c = (SELECT bw.$c FROM b.works bw WHERE bw.ref = works.ref) WHERE $c IS NULL AND ref IN (SELECT ref FROM b.works WHERE $c IS NOT NULL)")
                }
                if (newer) {
                    db.execSQL("UPDATE works SET plot = (SELECT bw.plot FROM b.works bw WHERE bw.ref = works.ref) WHERE (plot IS NULL OR plot = '') AND ref IN (SELECT ref FROM b.works WHERE plot IS NOT NULL AND plot != '')")
                    db.execSQL("UPDATE works SET full = 1 WHERE full = 0 AND ref IN (SELECT ref FROM b.works WHERE full = 1)")
                    db.execSQL("INSERT OR IGNORE INTO keywords (name) SELECT name FROM b.keywords")
                    db.execSQL(
                        "INSERT OR IGNORE INTO work_keywords (ref, kid) SELECT bl.ref, k.kid FROM b.work_keywords bl " +
                            "JOIN b.keywords bk ON bk.kid = bl.kid JOIN keywords k ON k.name = bk.name",
                    )
                    db.execSQL("INSERT OR IGNORE INTO work_seasons (ref, season, year) SELECT ref, season, year FROM b.work_seasons")
                }
                // Version 4 files also say the language each work was made in.
                // Version 5 files carry people's photos; version 6, which matches are sure and the owner's own choices.
                if (runCatching { db.rawQuery("SELECT photo FROM b.people LIMIT 1", null).use { true } }.getOrDefault(false)) {
                    db.execSQL("UPDATE people SET photo = (SELECT bp.photo FROM b.people bp WHERE bp.name = people.name) WHERE (photo IS NULL OR photo = '') AND name IN (SELECT name FROM b.people WHERE photo IS NOT NULL AND photo != '')")
                }
                val hasLang = runCatching { db.rawQuery("SELECT lang FROM b.works LIMIT 1", null).use { true } }.getOrDefault(false)
                if (hasLang) {
                    db.execSQL("UPDATE works SET lang = (SELECT bw.lang FROM b.works bw WHERE bw.ref = works.ref) WHERE (lang IS NULL OR lang = '') AND ref IN (SELECT ref FROM b.works WHERE lang IS NOT NULL AND lang != '')")
                }
                db.execSQL("UPDATE works SET year = (SELECT bw.year FROM b.works bw WHERE bw.ref = works.ref) WHERE year = 0 AND ref IN (SELECT ref FROM b.works WHERE year > 0)")
                db.execSQL("UPDATE works SET minutes = (SELECT bw.minutes FROM b.works bw WHERE bw.ref = works.ref) WHERE minutes = 0 AND ref IN (SELECT ref FROM b.works WHERE minutes > 0)")
                step(22, "Cast and directors")
                db.execSQL("INSERT OR IGNORE INTO people (name) SELECT name FROM b.people")
                db.execSQL(
                    "INSERT OR IGNORE INTO work_people (ref, pid, role) SELECT bl.ref, p.pid, bl.role FROM b.work_people bl " +
                        "JOIN b.people bp ON bp.pid = bl.pid JOIN people p ON p.name = bp.name",
                )
                step(34, "Genres")
                db.execSQL("INSERT OR IGNORE INTO genres (name) SELECT name FROM b.genres")
                db.execSQL(
                    "INSERT OR IGNORE INTO work_genres (ref, gid) SELECT bl.ref, g.gid FROM b.work_genres bl " +
                        "JOIN b.genres bg ON bg.gid = bl.gid JOIN genres g ON g.name = bg.name",
                )
                // Version 9: the pictures chosen for each work (a newer art rule wins), and people's film lists.
                if (hasTable(db, "b", "art") && hasTable(db, "main", "art")) {
                    val ac = shared(db, "art").joinToString()
                    db.execSQL("INSERT OR REPLACE INTO art ($ac) SELECT ${shared(db, "art").joinToString { "ba.$it" }} FROM b.art ba JOIN art a ON a.key = ba.key WHERE ba.rules > a.rules")
                    db.execSQL("INSERT OR IGNORE INTO art ($ac) SELECT $ac FROM b.art")
                }
                // Version 11: a library file carries no person's own data (the `store` table is emptied when it is made).
                // Version 10: the title page's data (trailers, extras, directors, seasons, episodes): the newer answer wins.
                for (t in listOf("extras", "season_episodes")) if (hasTable(db, "b", t) && hasTable(db, "main", t)) {
                    val xc = shared(db, t).joinToString()
                    val keyCols = if (t == "extras") listOf("ref") else listOf("ref", "season")
                    db.execSQL("INSERT OR REPLACE INTO $t ($xc) SELECT ${shared(db, t).joinToString { "bx.$it" }} FROM b.$t bx JOIN $t x ON " +
                        keyCols.joinToString(" AND ") { "x.$it = bx.$it" } + " WHERE bx.at > x.at")
                    db.execSQL("INSERT OR IGNORE INTO $t ($xc) SELECT $xc FROM b.$t")
                }
                for (t in listOf("person_works", "person_asked")) if (hasTable(db, "b", t) && hasTable(db, "main", t)) {
                    val pc = shared(db, t).joinToString()
                    db.execSQL("INSERT OR IGNORE INTO $t ($pc) SELECT $pc FROM b.$t")
                }
                val episodes = hasTable(db, "b", "episodes") && hasTable(db, "main", "episodes")
                val episodeCols = if (episodes) shared(db, "episodes").filter { it != "pl" } else emptyList()
                val theirs = ArrayList<String>()
                db.rawQuery("SELECT DISTINCT pl FROM b.titles", null).use { c -> while (c.moveToNext()) theirs.add(c.getString(0)) }
                // Every part of a title row both versions know (match, how sure, the owner's "Wrong title" choice, quality…).
                val titleCols = shared(db, "titles").filter { it != "pl" }
                val tcols = (listOf("pl") + titleCols).joinToString()
                var other = 0
                theirs.forEachIndexed { index, fp ->
                    val here = mine[fp]
                    val target = here?.id ?: fp
                    val name = here?.name ?: "Another playlist${if (other++ > 0) " $other" else ""}"
                    val found = IntArray(2)
                    val of = IntArray(2)
                    for ((t, type) in listOf(ContentType.MOVIE, ContentType.SERIES).withIndex()) {
                        step(40 + (55 * (index * 2 + t)) / (theirs.size * 2), "$name · ${if (type == ContentType.MOVIE) "movies" else "series"}")
                        // A title this TV has not answered yet takes the backup's answer; an answered one is kept as it is.
                        db.execSQL(
                            "INSERT OR REPLACE INTO titles ($tcols) SELECT ?, ${titleCols.joinToString { "bt.$it" }} FROM b.titles bt " +
                                "JOIN titles t ON t.pl = ? AND t.type = bt.type AND t.id = bt.id " +
                                "WHERE bt.pl = ? AND bt.type = ? AND t.how IS NULL AND t.ref IS NULL AND (bt.how IS NOT NULL OR bt.ref IS NOT NULL)",
                            arrayOf(target, target, fp, type.name),
                        )
                        db.execSQL("INSERT OR IGNORE INTO titles ($tcols) SELECT ?, ${titleCols.joinToString()} FROM b.titles WHERE pl = ? AND type = ?", arrayOf(target, fp, type.name))
                        // Matched: of the titles this TV lists (when its list is loaded), how many now know their movie or series.
                        val list = if (here != null && here.id == prefs.activeId) Session.streamCache["${type.name}:__all__"] else null
                        if (list != null) {
                            val known = HashSet<String>()
                            db.rawQuery("SELECT id FROM titles WHERE pl = ? AND type = ? AND ref IS NOT NULL AND ref NOT LIKE 'local/%'", arrayOf(target, type.name)).use { c ->
                                while (c.moveToNext()) known.add(c.getString(0))
                            }
                            of[t] = list.size
                            found[t] = list.count { it.id in known }
                        } else {
                            found[t] = count(db, "SELECT COUNT(*) FROM b.titles WHERE pl = ? AND type = ? AND ref IS NOT NULL AND ref NOT LIKE 'local/%'", fp, type.name)
                        }
                    }
                    // Each series' episodes, as this playlist lists them (what this TV already has stays).
                    if (episodes) db.execSQL("INSERT OR IGNORE INTO episodes (pl, ${episodeCols.joinToString()}) SELECT ?, ${episodeCols.joinToString()} FROM b.episodes WHERE pl = ?", arrayOf(target, fp))
                    sections.add(Section(here?.id, found[0], of[0], found[1], of[1], count(db, "SELECT COUNT(*) FROM b.titles WHERE pl = ?", fp)))
                }
                // The matching clues (one library for all playlists): every poster and name the file
                // knows a film by. A surer name replaces a less sure one; nothing sure is lowered.
                if (hasTable(db, "b", "poster_clue") && hasTable(db, "main", "poster_clue")) {
                    step(95, "Adding what movies look like and are called")
                    // Every column both have (the mark `src` too: copied without it, library rows became the TV's own).
                    val pc = shared(db, "poster_clue")
                    val pcols = pc.joinToString()
                    db.execSQL("INSERT OR REPLACE INTO poster_clue ($pcols) SELECT ${pc.joinToString { "bp.$it" }} FROM b.poster_clue bp JOIN poster_clue p ON p.file = bp.file WHERE bp.sure > p.sure")
                    db.execSQL("INSERT OR IGNORE INTO poster_clue ($pcols) SELECT $pcols FROM b.poster_clue")
                    // An older backup brings the old library rows back: they go again at the next update.
                    LibraryMoveOver.forget(db)
                    val nc = shared(db, "name_clue")
                    val cols = nc.joinToString()
                    // Same name and work: Search already has it (the trigger would add it twice).
                    RatingsDb.withoutNamesTrigger(db) {
                        db.execSQL("INSERT OR REPLACE INTO name_clue ($cols) SELECT ${nc.joinToString { "bn.$it" }} FROM b.name_clue bn JOIN name_clue n ON n.k = bn.k AND n.ref = bn.ref WHERE bn.sure > n.sure")
                    }
                    db.execSQL("INSERT OR IGNORE INTO name_clue ($cols) SELECT $cols FROM b.name_clue")
                    // A film's average score the file knows and this TV does not.
                    if ("rating" in nc) db.execSQL("UPDATE name_clue SET rating = (SELECT bn.rating FROM b.name_clue bn WHERE bn.k = name_clue.k AND bn.ref = name_clue.ref) " +
                        "WHERE rating = 0 AND EXISTS (SELECT 1 FROM b.name_clue bn WHERE bn.k = name_clue.k AND bn.ref = name_clue.ref AND bn.rating > 0)")
                }
                step(97, "Finishing")
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } finally {
            runCatching { db.execSQL("DETACH DATABASE b") }
            // Opened afresh at the next look, with readers side by side again.
            runCatching { Ratings.db.close() }
        }
        val summary = Summary(System.currentTimeMillis(), backupAt, sections, worksNew, worksHad)
        sp(context).edit().putString("last_restore", summary.toJson().toString()).apply()
        Ratings.reload()
        runCatching { GlintArt.forget() }
        RatingsFill.rebuild()
        // Counts only: never names, ids or addresses.
        Diag.log("ratings", "library data restored: ${sections.size} playlists (${sections.count { it.playlist != null }} on this TV), $worksNew new titles' details, $worksHad already here")
        onProgress(100, "Done")
        return summary
    }

    /** A playlist added after a restore: the rows kept for it become its rows. True when there were any. */
    fun adoptKept(context: Context, playlist: Playlist): Boolean {
        val fp = fingerprint(playlist)
        val db = Ratings.db.writableDatabase
        if (count(db, "SELECT COUNT(*) FROM titles WHERE pl = ?", fp) == 0) return false
        db.beginTransaction()
        try {
            db.execSQL("UPDATE OR IGNORE titles SET pl = ? WHERE pl = ?", arrayOf(playlist.id, fp))
            db.execSQL("DELETE FROM titles WHERE pl = ?", arrayOf(fp))
            if (hasTable(db, "main", "episodes")) {
                db.execSQL("UPDATE OR IGNORE episodes SET pl = ? WHERE pl = ?", arrayOf(playlist.id, fp))
                db.execSQL("DELETE FROM episodes WHERE pl = ?", arrayOf(fp))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        Ratings.reload()
        Diag.log("ratings", "library data: a playlist's kept titles are now in use")
        return true
    }

    // ---- Clear, and Undo last change ----

    /** Empties the database (after a safety copy). Playlists, favourites, settings and keys are not touched. */
    /**
     * The copy that lets the next change be undone. The earlier copy goes first (it would undo to an
     * older state). Made only when the TV keeps room after it, and under another name until it is
     * whole: a copy cut short by a full disk must never be what Undo puts back.
     */
    /** A copy of the library kept for "Undo last change" (Restore, Clear, and the shared library's import). */
    /** True only when a copy was written (TV check 28 Nov: a skipped copy must never count as kept). */
    internal fun keepUndo(context: Context, reason: String = "change"): Boolean {
        undoNote(context).edit().clear().commit()
        val undo = undoFile(context)
        undo.delete(); File(undo.path + "-journal").delete()
        val part = File(undo.path + ".part")
        part.delete()
        if (context.filesDir.usableSpace <= dbFile(context).length() + 250L * 1_048_576) {
            Diag.log("library", "no copy kept for undo: ${context.filesDir.usableSpace / 1_048_576} MB free")
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "no undo copy: ${context.filesDir.usableSpace / 1_048_576} MB free, library ${dbFile(context).length() / 1_048_576} MB")
            return false
        }
        try {
            copyDatabase(context, part)
            if (!part.renameTo(undo)) { part.delete(); return false }
            if (undo.isFile) undoNote(context).edit().putString("for", reason).putLong("at", System.currentTimeMillis()).commit()
            return undo.isFile
        } catch (t: Throwable) {
            part.delete()
            Diag.log("library", "no copy kept for undo: ${t.javaClass.simpleName}")
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintLibrary", "no undo copy: ${t.javaClass.simpleName}")
            return false
        }
    }

    fun clear(context: Context) = RatingsFill.exclusive {
        keepUndo(context)
        val db = Ratings.db.writableDatabase
        db.beginTransaction()
        try {
            for (t in listOf("titles", "works", "people", "work_people", "genres", "work_genres", "keywords", "work_keywords", "work_seasons", "playlists", "person_works", "person_asked", "poster_clue", "name_clue", "art", "episodes", "picture_health", "extras", "season_episodes")) {
                if (hasTable(db, "main", t)) db.execSQL("DELETE FROM $t")
            }
            // The two search lists go with what they list (review 10 Dec: the people one stayed, and after the
            // library filled again a search for one actor showed another). Both are made again from what comes in.
            if (hasTable(db, "main", "people_fts")) db.execSQL("DELETE FROM people_fts")
            if (hasTable(db, "main", "meta")) db.execSQL("DELETE FROM meta WHERE k IN ('names_fts_mine', 'names_fts_v2')")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        Ratings.db.peopleIndexed = false
        sp(context).edit().remove("last_restore").apply()
        LibraryList.forget(context)   // the complete name list goes too (the next daily update takes it again)
        Ratings.reload()
        RatingsFill.rebuild()
        Diag.log("ratings", "library data cleared")
    }

    fun hasUndo(context: Context) = undoFile(context).exists()

    const val UNDO_RESTORE = "restore"

    /** What the undo copy was made for, kept beside it (not in the library it may replace). */
    private fun undoNote(context: Context) = context.getSharedPreferences("library_undo", Context.MODE_PRIVATE)

    /** fd26 (9 Dec): the undo copy is a restore's own, made at [since] or later (not the daily update's). */
    fun undoIsRestoreSince(context: Context, since: Long): Boolean =
        hasUndo(context) && undoNote(context).let { it.getString("for", null) == UNDO_RESTORE && it.getLong("at", 0L) >= since }

    /** The undo copy is as big as the library: it goes after [RatingsDb.SPARE_DAYS] days (4 Dec). */
    fun dropOldUndo(context: Context) {
        val undo = undoFile(context)
        if (undo.exists() && System.currentTimeMillis() - undo.lastModified() > RatingsDb.SPARE_DAYS * 86_400_000L) {
            val mb = undo.length() / 1_048_576
            if (undo.delete()) { File(undo.path + "-journal").delete(); Diag.log("library", "undo copy removed after ${RatingsDb.SPARE_DAYS} days ($mb MB)") }
        }
    }

    /**
     * Every spare copy of the library (the undo copy, the copy before an upgrade), when an update needs the room.
     * Returns the bytes freed. "Undo the last change" is gone afterwards.
     */
    fun dropSpareCopies(context: Context): Long {
        var freed = 0L
        val spares = listOf(undoFile(context)) + context.filesDir.listFiles { f -> f.name.startsWith("titles-before-v") && f.name.endsWith(".db") }.orEmpty()
        for (f in spares) for (side in listOf("", "-journal", "-wal", "-shm", ".part")) {
            val x = File(f.path + side)
            val n = x.length()
            if (x.isFile && x.delete()) freed += n
        }
        if (freed > 0) Diag.log("library", "spare library copies removed for an update (${freed / 1_048_576} MB)")
        return freed
    }

    /**
     * The undo copy takes the library's place. Write-ahead logging is switched off first: Android
     * refuses while any connection is in use, and then nothing is done (try again in a moment).
     * Without that, a connection still open on the old file could, on Android 5-7, delete the new
     * file's log when it closed (code check, 20 Nov).
     */
    private fun swapForUndo(context: Context, saved: File): Boolean {
        // Not read: the undo is not done (it would put the person's own data back to the old copy's).
        val own = runCatching { Ratings.db.storeAll() }.getOrNull() ?: return false
        val off = runCatching { Ratings.db.writableDatabase.disableWriteAheadLogging() }.isSuccess
        if (!off) { Diag.log("ratings", "undo: the library is busy, not undone"); return false }
        val live = dbFile(context)
        // The saved copy takes the library's place in one step (a rename: never a half-copied
        // library, whatever reads it meanwhile or if the TV is switched off; no extra room needed).
        val next = File(live.path + ".undo")
        next.delete()
        if (!saved.renameTo(next)) { saved.copyTo(next, overwrite = true); saved.delete() }
        Ratings.db.close()
        for (side in listOf("-journal", "-wal", "-shm")) File(live.path + side).delete()
        if (!next.renameTo(live)) { live.delete(); if (!next.renameTo(live)) return false }
        runCatching { Ratings.db.storePutAll(own) }.onFailure { Diag.log("ratings", "undo: the person's own data could not be written back (${it.javaClass.simpleName})") }
        return true
    }

    /** Puts back the database as it was before the last Restore or Clear. */
    fun undo(context: Context): Boolean = RatingsFill.exclusive {
        val saved = undoFile(context)
        if (!saved.exists()) return false
        Ratings.flush()
        // On the library writer: the person's own stores (favourites, progress, watched…) are
        // read, the file swapped and the stores written back with no store write in between.
        val done = runCatching { Ratings.saver.submit<Boolean> { swapForUndo(context, saved) }.get() }.getOrDefault(false)
        if (!done) return false
        Stores.reloadAll()
        sp(context).edit().remove("last_restore").apply()
        Ratings.reload()
        RatingsFill.rebuild()
        Diag.log("ratings", "library data: last change undone")
        true
    }

    /** For the Settings card: titles on this TV's playlists that know their movie or series, and movies and series with scores. */
    fun sizes(): Pair<Int, Int> {
        val db = Ratings.db.readableDatabase
        return count(db, "SELECT COUNT(*) FROM titles WHERE ref IS NOT NULL AND ref NOT LIKE 'local/%'") to
            count(db, "SELECT COUNT(*) FROM works WHERE imdb IS NOT NULL OR rt IS NOT NULL")
    }
}
