package com.osama.xtreamtv

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * The titles database (work list 3.4; arrangement agreed with the owner 2026-11-10).
 *
 * - `titles`: one small row per title in a playlist (playlist, type, the provider's id): which work it
 *   is, how it was matched, and marks that belong to that playlist only (a wrong match).
 * - `works`: one row per real movie or series, shared by every playlist: scores, award, trailer,
 *   poster, year, length. Its key is its MDBList reference ("tmdb/movie/603"); a title with details
 *   but no id gets a work of its own ("local/…"), never sent anywhere.
 * - `people` + `work_people`, `genres` + `work_genres`: cast, directors and genres, linked to works,
 *   so "everything with this actor" is a lookup, not a read of every title.
 * - `playlists`: for the library backup (a playlist's fingerprint, so another TV can recognise it).
 * - Version 3 (2026-11-12, "complete the notebook"): a work's story (`plot`), whether TMDB has been
 *   asked for everything about it (`full`), `keywords` + `work_keywords` (what the story is about:
 *   heist, time travel…), and `work_seasons` (the year each season came out).
 *
 * The same movie in two playlists is asked for once and saved once. Screens never read from here:
 * they read [Ratings]' copy in memory, so a write never holds a screen up.
 * Never stored here: keys, the server's address, logins, what was watched.
 */
internal class RatingsDb(context: Context) : SQLiteOpenHelper(context, "titles.db", null, VERSION) {

    init {
        // Readers side by side (20 Nov): with one way in, every quick look of the screen (the hero's
        // title, a card's scores) waited behind any long read or write of the fill or the pages:
        // 3-4 s for each change of the hero on the TV. With write-ahead logging, reading never waits
        // for another reader or for the writer. Every copy of the file folds the log in first
        // ([Library.copyDatabase], [keepCopyBeforeUpgrade]).
        setWriteAheadLoggingEnabled(true)
    }

    companion object {
        /** Search's names trigger: every new name of a work already in the index goes into it. */
        private const val NAMES_TRIGGER = "CREATE TRIGGER names_fts_add AFTER INSERT ON name_clue WHEN NEW.ref IN (SELECT ref FROM names_fts_refs) " +
            "BEGIN INSERT INTO names_fts (name, ref) VALUES (substr(NEW.k, instr(NEW.k, '|') + 1), NEW.ref); END"

        /**
         * [block] with Search's names trigger off, put back after (inside the caller's transaction). For an
         * INSERT OR REPLACE of a name already there: SQLite's REPLACE deletes then inserts, so the trigger
         * added the same name to Search a second time (library session, 4 Dec).
         */
        fun withoutNamesTrigger(db: SQLiteDatabase, block: () -> Unit) {
            val had = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'trigger' AND name = 'names_fts_add'", null).use { it.moveToFirst() }
            if (had) db.execSQL("DROP TRIGGER names_fts_add")
            try { block() } finally { if (had) db.execSQL(NAMES_TRIGGER) }
        }

        /** Rows read at a time where a whole table is read (well under one 2 MB read window). */
        const val LOAD_PAGE = 1000
        /** Version 9 (2026-11-17): the library upgrade, Foundations fd0. */
        const val VERSION = 19
        /** Where a clue comes from: TMDB itself (sure), a provider's title matched for sure, a name match. */
        const val CLUE_TMDB = 3
        const val CLUE_PROVIDER_SURE = 2
        const val CLUE_PROVIDER = 1

        /**
         * Before the database moves to a newer version, the file as it is is copied aside
         * ("titles-before-v9.db"), once: an upgrade can always be undone. Call before the first open.
         */
        fun keepCopyBeforeUpgrade(context: Context) {
            val old = { context.filesDir.listFiles { f -> f.name.startsWith("titles-before-v") && f.name.endsWith(".db") }.orEmpty() }
            fun drop(f: java.io.File) { f.delete(); for (side in listOf("-journal", "-wal", "-shm")) java.io.File(f.path + side).delete() }
            // Clean-up (r13; 4 Dec: 3 days, an emulator held 611 MB of spare copies): the copy kept before an upgrade
            // goes after [SPARE_DAYS] days (it is as big as the library). The undo copy follows the same rule.
            old().forEach { if (System.currentTimeMillis() - it.lastModified() > SPARE_DAYS * 86_400_000L) drop(it) }
            Library.dropOldUndo(context)
            val file = context.getDatabasePath("titles.db")
            if (!file.exists()) return
            val now = runCatching {
                SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { it.version }
            }.getOrNull() ?: return
            if (now >= VERSION) return
            val copy = java.io.File(context.filesDir, "titles-before-v$VERSION.db")
            // Only one copy is kept, the newest: the copies of earlier upgrades go first. (TV,
            // 2026-11-20: five upgrades in three days had left five copies, the TV's storage was full
            // and the upgrade to 14 could not run.)
            old().forEach { if (it.name != copy.name) drop(it) }
            // A copy that is not whole (the storage ran out while it was written) is no copy.
            if (copy.exists() && copy.length() != file.length()) drop(copy)
            // The upgrade itself needs room (it is undone as a whole when it cannot finish, so the
            // library is safe without a copy): with little room, the room goes to the upgrade.
            val room = context.filesDir.usableSpace
            if (!copy.exists() && room < file.length() * 2 + ROOM_KEPT) {
                Diag.log("library", "no copy kept before the upgrade from version $now: ${room / 1_048_576} MB free")
                return
            }
            if (copy.exists() && room < file.length() + ROOM_KEPT) {
                drop(copy)
                Diag.log("library", "the copy before the upgrade given up for room: ${room / 1_048_576} MB free")
                return
            }
            // With its journal: a write 2.5 left half done is finished or undone when the copy is opened.
            // And its write-ahead log: what was written last may still be there, not in the file.
            if (!copy.exists()) runCatching {
                file.copyTo(copy)
                for (side in listOf("-journal", "-wal")) java.io.File(file.path + side).takeIf { it.exists() }?.copyTo(java.io.File(copy.path + side), overwrite = true)
                foldIn(copy)
            }.onSuccess { Diag.log("library", "copy kept before the upgrade from version $now") }
                .onFailure { drop(copy) }
        }

        /**
         * A copied library made whole in one file: its write-ahead log (copied beside it) is folded
         * in and the file goes back to a plain journal, so it can be moved, packed or renamed alone.
         */
        fun foldIn(file: java.io.File) {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.rawQuery("PRAGMA journal_mode=DELETE", null).use { it.moveToFirst() }
            }
            for (side in listOf("-wal", "-shm")) java.io.File(file.path + side).delete()
        }

        /** Room always left to the TV by the library's own housekeeping. */
        private const val ROOM_KEPT = 100L * 1_048_576

        /** Days a spare copy of the library (before an upgrade, for undo) is kept. */
        const val SPARE_DAYS = 3
    }

    private val filesDir: java.io.File = context.applicationContext.filesDir

    /**
     * The facts for likeness, from a compact copy when it is under 12 hours old (reading them from
     * the tables took 8.5 s on the TV, 2026-11-14), else from the tables, and the copy is written.
     * The fill keeps adding facts; half a day behind only changes a few suggestions.
     */
    fun tasteDataQuick(playlist: String): TasteData {
        val file = java.io.File(filesDir, "taste_" + playlist.hashCode().toUInt().toString(16) + ".bin")
        if (file.exists() && System.currentTimeMillis() - file.lastModified() < 12 * 3_600_000L) {
            runCatching { readTaste(file) }.getOrNull()?.let { return it }
        }
        return tasteData(playlist).also { d -> runCatching { writeTaste(file, d) }.onFailure { file.delete() } }
    }

    private fun writeTaste(file: java.io.File, d: TasteData) {
        val tmp = java.io.File(file.path + ".tmp")
        java.io.DataOutputStream(java.io.BufferedOutputStream(java.io.FileOutputStream(tmp), 64 * 1024)).use { o ->
            fun ints(a: IntArray) { o.writeInt(a.size); for (v in a) o.writeInt(v) }
            o.writeInt(0x54535431) // "TST1"
            o.writeInt(d.refOf.size)
            for ((k, v) in d.refOf) { o.writeUTF(k); o.writeUTF(v) }
            o.writeInt(d.works.size)
            for ((ref, w) in d.works) {
                o.writeUTF(ref); ints(w.genres); ints(w.keywords); ints(w.directors); ints(w.cast)
                o.writeUTF(w.lang ?: ""); o.writeInt(w.year); o.writeInt(w.coll); o.writeFloat(w.imdb)
            }
            o.writeInt(d.keywordCounts.size)
            for ((k, v) in d.keywordCounts) { o.writeInt(k); o.writeInt(v) }
        }
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    private fun readTaste(file: java.io.File): TasteData? =
        java.io.DataInputStream(java.io.BufferedInputStream(java.io.FileInputStream(file), 64 * 1024)).use { i ->
            if (i.readInt() != 0x54535431) return null
            fun ints() = IntArray(i.readInt()) { i.readInt() }
            val refOf = HashMap<String, String>()
            repeat(i.readInt()) { refOf[i.readUTF()] = i.readUTF().shared() }
            val works = HashMap<String, WorkFacts>()
            repeat(i.readInt()) {
                val ref = i.readUTF()
                works[ref] = WorkFacts(ints(), ints(), ints(), ints(), i.readUTF().ifEmpty { null }, i.readInt(), i.readInt(), i.readFloat())
            }
            val counts = HashMap<Int, Int>()
            repeat(i.readInt()) { counts[i.readInt()] = i.readInt() }
            TasteData(refOf, works, counts)
        }

    override fun onCreate(db: SQLiteDatabase) = create(db)

    /**
     * A person's own film list, asked from TMDB the first time their name shows on a page (owner,
     * 2026-11-12): kept apart from work_people, which holds each title's own cast and director.
     * `person_asked` remembers when, so each person is asked once a month at most.
     */
    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        if (db.isReadOnly) return
        db.execSQL("CREATE TABLE IF NOT EXISTS person_works (name TEXT NOT NULL, ref TEXT NOT NULL, role INTEGER NOT NULL, PRIMARY KEY (name, ref, role))")
        db.execSQL("CREATE INDEX IF NOT EXISTS person_works_ref ON person_works (ref)")
        db.execSQL("CREATE TABLE IF NOT EXISTS person_asked (name TEXT PRIMARY KEY, at INTEGER NOT NULL, photo TEXT)")
        // The Glint person page (20 Nov): a person's details and credits from TMDB ([PersonPage]), by name.
        db.execSQL("CREATE TABLE IF NOT EXISTS person_page (name TEXT PRIMARY KEY, data TEXT NOT NULL, at INTEGER NOT NULL DEFAULT 0)")
    }

    /** A person's page as kept ([PersonPage.toJson]) and when TMDB was asked; null when never. */
    fun personPage(name: String): Pair<String, Long>? = readableDatabase.rawQuery("SELECT data, at FROM person_page WHERE name = ?", arrayOf(name)).use { c ->
        if (c.moveToFirst()) c.getString(0) to c.getLong(1) else null
    }

    /** Keeps a person's page, and their film list in `person_works` so counts elsewhere see it too. */
    fun putPersonPage(name: String, data: String, at: Long, photo: String?, works: Collection<Pair<String, Int>>) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO person_page (name, data, at) VALUES (?, ?, ?)", arrayOf<Any>(name, data, at))
        savePersonWorks(name, photo, works)
    }

    /** Of [refs], the titles of [playlist] matched to them: "TYPE:id" -> ref (wrong matches left out). */
    fun titlesOfRefs(playlist: String, refs: Collection<String>): Map<String, String> {
        if (refs.isEmpty()) return emptyMap()
        val out = HashMap<String, String>()
        for (chunk in refs.distinct().chunked(200)) {
            readableDatabase.rawQuery(
                "SELECT type, id, ref FROM titles WHERE pl = ? AND (how IS NULL OR how != 'WRONG') AND ref IN (${chunk.joinToString(",") { "?" }})",
                arrayOf(playlist) + chunk.toTypedArray(),
            ).use { c -> while (c.moveToNext()) out["${c.getString(0)}:${c.getString(1)}"] = c.getString(2) }
        }
        return out
    }

    /** Of [names], those whose film list was asked in the last 30 days. */
    fun personAsked(names: Collection<String>): Set<String> {
        if (names.isEmpty()) return emptySet()
        val since = System.currentTimeMillis() - 30L * 24 * 3600 * 1000
        val out = HashSet<String>()
        for (chunk in names.distinct().chunked(50)) {
            readableDatabase.rawQuery("SELECT name FROM person_asked WHERE at > ? AND name IN (${chunk.joinToString(",") { "?" }})",
                arrayOf(since.toString()) + chunk.toTypedArray()).use { c -> while (c.moveToNext()) out.add(c.getString(0)) }
        }
        return out
    }

    /** Saves a person's film list ([works]: ref to role); an empty list still counts as asked. */
    fun savePersonWorks(name: String, photo: String?, works: Collection<Pair<String, Int>>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM person_works WHERE name = ?", arrayOf(name))
            for ((ref, role) in works) db.execSQL("INSERT OR IGNORE INTO person_works (name, ref, role) VALUES (?, ?, ?)", arrayOf<Any>(name, ref, role))
            db.execSQL("INSERT OR REPLACE INTO person_asked (name, at, photo) VALUES (?, ?, ?)", arrayOf<Any?>(name, System.currentTimeMillis(), photo))
            if (photo != null) db.execSQL("UPDATE people SET photo = ? WHERE name = ? AND (photo IS NULL OR photo = '')", arrayOf(photo, name))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Photos TMDB gave with [names]' film lists. */
    fun personPhotos(names: Collection<String>): Map<String, String> {
        if (names.isEmpty()) return emptyMap()
        val out = HashMap<String, String>()
        for (chunk in names.distinct().chunked(50)) {
            readableDatabase.rawQuery("SELECT name, photo FROM person_asked WHERE photo IS NOT NULL AND photo != '' AND name IN (${chunk.joinToString(",") { "?" }})", chunk.toTypedArray())
                .use { c -> while (c.moveToNext()) out[c.getString(0)] = c.getString(1) }
        }
        return out
    }

    /** What Package 3 compares about a work: ids only (genre, keyword and person numbers), kept in memory. */
    class WorkFacts(
        val genres: IntArray, val keywords: IntArray, val directors: IntArray, val cast: IntArray,
        val lang: String?, val year: Int, val coll: Int, val imdb: Float,
    )

    /** For [Taste]: "TYPE:id" -> work of [playlist], every work's facts, and how many works have each keyword. */
    class TasteData(val refOf: Map<String, String>, val works: Map<String, WorkFacts>, val keywordCounts: Map<Int, Int>)

    /** Only which titles are the same work (the titles table: quick), for grouping copies on Home. */
    fun tasteRefs(playlist: String): TasteData {
        val refOf = HashMap<String, String>()
        readableDatabase.rawQuery("SELECT type, id, ref FROM titles WHERE pl = ? AND ref IS NOT NULL AND ref NOT LIKE 'local/%' AND (how IS NULL OR how != 'WRONG')", arrayOf(playlist))
            .use { c -> while (c.moveToNext()) refOf["${c.getString(0)}:${c.getString(1)}"] = c.getString(2).shared() }
        return TasteData(refOf, emptyMap(), emptyMap())
    }

    fun tasteData(playlist: String): TasteData {
        val db = readableDatabase
        val refOf = HashMap<String, String>()
        db.rawQuery("SELECT type, id, ref FROM titles WHERE pl = ? AND ref IS NOT NULL AND ref NOT LIKE 'local/%' AND (how IS NULL OR how != 'WRONG')", arrayOf(playlist))
            .use { c -> while (c.moveToNext()) refOf["${c.getString(0)}:${c.getString(1)}"] = c.getString(2) }
        fun lists(sql: String): HashMap<String, ArrayList<Int>> {
            val m = HashMap<String, ArrayList<Int>>()
            db.rawQuery(sql, null).use { c -> while (c.moveToNext()) m.getOrPut(c.getString(0)) { ArrayList() }.add(c.getInt(1)) }
            return m
        }
        val genres = lists("SELECT ref, gid FROM work_genres")
        val keywords = lists("SELECT ref, kid FROM work_keywords")
        val directors = lists("SELECT ref, pid FROM work_people WHERE role = ${Detail.DIRECTOR} ORDER BY rowid")
        val cast = lists("SELECT ref, pid FROM work_people WHERE role = ${Detail.ACTOR} ORDER BY rowid")
        val counts = HashMap<Int, Int>()
        for (k in keywords.values) for (id in k) counts[id] = (counts[id] ?: 0) + 1
        val works = HashMap<String, WorkFacts>()
        db.rawQuery("SELECT ref, lang, year, coll, imdb FROM works WHERE ref NOT LIKE 'local/%'", null).use { c ->
            while (c.moveToNext()) {
                val ref = c.getString(0)
                val g = genres[ref]; val k = keywords[ref]; val d = directors[ref]; val a = cast[ref]
                if (g == null && k == null && d == null && a == null) continue
                works[ref] = WorkFacts(
                    g?.toIntArray() ?: IntArray(0), k?.toIntArray() ?: IntArray(0), d?.toIntArray() ?: IntArray(0),
                    a?.take(5)?.toIntArray() ?: IntArray(0), c.getString(1)?.takeIf { it.isNotBlank() }, c.getInt(2),
                    if (c.isNull(3)) 0 else c.getInt(3), c.getString(4)?.toFloatOrNull() ?: 0f,
                )
            }
        }
        return TasteData(refOf, works, counts)
    }

    /** Whether TMDB has been asked everything about [ref] (a title's page asks itself when not). */
    fun isComplete(ref: String): Boolean = readableDatabase.rawQuery(
        "SELECT 1 FROM works WHERE ref = ? AND full = 1 AND lang IS NOT NULL AND name IS NOT NULL AND (coll IS NOT NULL OR ref NOT LIKE 'tmdb/movie/%')", arrayOf(ref),
    ).use { it.moveToFirst() }

    /** A work's TMDB name and original language, as saved. */
    fun workNameLang(ref: String): Pair<String?, String?> = readableDatabase.rawQuery("SELECT name, lang FROM works WHERE ref = ?", arrayOf(ref))
        .use { c -> if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } to c.getString(1) else null to null }

    /** "pl:TYPE:id" -> TMDB's name, for titles whose work isn't Arabic (shown instead of an Arabic provider name). */
    fun tmdbNames(): HashMap<String, String> {
        val map = HashMap<String, String>()
        readableDatabase.rawQuery(
            "SELECT t.pl, t.type, t.id, w.name FROM titles t JOIN works w ON w.ref = t.ref " +
                "WHERE w.name IS NOT NULL AND w.name != '' AND (w.lang IS NULL OR w.lang != 'ar') AND (t.how IS NULL OR t.how != 'WRONG')", null,
        ).use { c -> while (c.moveToNext()) map["${c.getString(0)}:${c.getString(1)}:${c.getString(2)}"] = c.getString(3).shared() }
        return map
    }

    /**
     * "pl:TYPE:id" of the titles made in a language other than Arabic, English or Turkish (German,
     * Korean, Spanish ...): they are shown under TMDB's English name (owner, 2026-11-16).
     */
    fun originalNames(): HashMap<String, String> {
        val map = HashMap<String, String>()
        readableDatabase.rawQuery(
            "SELECT t.pl, t.type, t.id, w.orig FROM titles t JOIN works w ON w.ref = t.ref " +
                "WHERE w.orig IS NOT NULL AND w.orig != '' AND w.lang IN ('ar', 'tr') AND (t.how IS NULL OR t.how != 'WRONG')", null,
        ).use { c -> while (c.moveToNext()) map["${c.getString(0)}:${c.getString(1)}:${c.getString(2)}"] = c.getString(3).shared() }
        return map
    }

    fun otherLanguageTitles(): HashSet<String> {
        val set = HashSet<String>()
        readableDatabase.rawQuery(
            "SELECT t.pl, t.type, t.id FROM titles t JOIN works w ON w.ref = t.ref " +
                "WHERE w.name IS NOT NULL AND w.name != '' AND w.lang IS NOT NULL AND w.lang NOT IN ('ar', 'en', 'tr') AND (t.how IS NULL OR t.how != 'WRONG')", null,
        ).use { c -> while (c.moveToNext()) set.add("${c.getString(0)}:${c.getString(1)}:${c.getString(2)}") }
        return set
    }

    /** Each of [names]' film list from TMDB (ref to role), as saved. */
    fun personWorks(names: Collection<String>): Map<String, Map<String, Int>> {
        if (names.isEmpty()) return emptyMap()
        val out = HashMap<String, HashMap<String, Int>>()
        for (chunk in names.distinct().chunked(50)) {
            readableDatabase.rawQuery("SELECT name, ref, role FROM person_works WHERE name IN (${chunk.joinToString(",") { "?" }})", chunk.toTypedArray())
                .use { c -> while (c.moveToNext()) out.getOrPut(c.getString(0)) { HashMap() }[c.getString(1)] = c.getInt(2) }
        }
        return out
    }

    private fun create(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE titles (pl TEXT NOT NULL, type TEXT NOT NULL, id TEXT NOT NULL, ref TEXT, how TEXT, at INTEGER NOT NULL DEFAULT 0, " +
                "state INTEGER NOT NULL DEFAULT 0, seen INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (pl, type, id))",
        )
        db.execSQL("CREATE INDEX titles_ref ON titles (ref)")
        db.execSQL(
            "CREATE TABLE works (ref TEXT PRIMARY KEY, imdb TEXT, rt INTEGER, at INTEGER NOT NULL DEFAULT 0, year INTEGER NOT NULL DEFAULT 0, " +
                "minutes INTEGER NOT NULL DEFAULT 0, trailer TEXT, trailer_ok INTEGER NOT NULL DEFAULT 0, award TEXT, award_ok INTEGER NOT NULL DEFAULT 0, " +
                "poster TEXT, poster_ok INTEGER NOT NULL DEFAULT 0)",
        )
        db.execSQL("CREATE TABLE people (pid INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)")
        db.execSQL("CREATE TABLE work_people (ref TEXT NOT NULL, pid INTEGER NOT NULL, role INTEGER NOT NULL, PRIMARY KEY (ref, pid, role))")
        db.execSQL("CREATE INDEX work_people_pid ON work_people (pid)")
        db.execSQL("CREATE TABLE genres (gid INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)")
        db.execSQL("CREATE TABLE work_genres (ref TEXT NOT NULL, gid INTEGER NOT NULL, PRIMARY KEY (ref, gid))")
        db.execSQL("CREATE INDEX work_genres_gid ON work_genres (gid)")
        db.execSQL("CREATE TABLE playlists (pl TEXT PRIMARY KEY, fp TEXT)")
        addVersion3(db)
    }

    /** Only adds: nothing saved by version 2 (released as 2.2.0) is changed or removed. */
    private fun addVersion3(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE works ADD COLUMN plot TEXT")
        db.execSQL("ALTER TABLE works ADD COLUMN full INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE TABLE IF NOT EXISTS keywords (kid INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)")
        db.execSQL("CREATE TABLE IF NOT EXISTS work_keywords (ref TEXT NOT NULL, kid INTEGER NOT NULL, PRIMARY KEY (ref, kid))")
        db.execSQL("CREATE INDEX IF NOT EXISTS work_keywords_kid ON work_keywords (kid)")
        db.execSQL("CREATE TABLE IF NOT EXISTS work_seasons (ref TEXT NOT NULL, season INTEGER NOT NULL, year INTEGER NOT NULL, PRIMARY KEY (ref, season))")
        addVersion4(db)
    }

    /**
     * Version 4 (2026-11-12, one card per title): a work's original language (TMDB's code), and the
     * picture height a copy showed when it played (its name can say "HD" for 1080p, or nothing for 720p).
     */
    private fun addVersion4(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE works ADD COLUMN lang TEXT")
        db.execSQL("ALTER TABLE titles ADD COLUMN height INTEGER NOT NULL DEFAULT 0")
        addVersion5(db)
    }

    /**
     * Version 5 (2026-11-12, names you can press): a person's photo (TMDB's picture path). Works
     * completed before are asked once more, for the photos.
     */
    private fun addVersion5(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE people ADD COLUMN photo TEXT")
        db.execSQL("UPDATE works SET full = 0")
        addVersion6(db)
    }

    /**
     * Version 6 (2026-11-12, Wrong title): whether a match is sure (TMDB's own poster matched), and the
     * match a title had before the owner chose another (so it can be chosen again).
     */
    private fun addVersion6(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE titles ADD COLUMN sure INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE titles ADD COLUMN orig_ref TEXT")
        addVersion7(db)
    }

    /**
     * Version 7 (2026-11-13, More like this): the film series a movie belongs to (TMDB's collection
     * id; 0 = none, NULL = not asked yet). Completed movies are asked once more, for it.
     */
    private fun addVersion7(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE works ADD COLUMN coll INTEGER")
        addVersion8(db)
    }

    /**
     * Version 8 (2026-11-13): the title's name at TMDB, shown instead of a provider's Arabic name for
     * shows that aren't Arabic. Completed works are asked once more, for it.
     */
    private fun addVersion8(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE works ADD COLUMN name TEXT")
        addVersion9(db)
    }

    /**
     * Version 9 (2026-11-17, the library upgrade, Foundations fd0). Only adds; nothing saved before is
     * changed or removed (a copy of the old file is kept aside first: [keepCopyBeforeUpgrade]).
     * - `art`: each work's pictures and story as the art rules chose them (fd3), with the rules'
     *   version, so a change of rule asks again by itself. (They were kept apart in the TV's settings.)
     * - `episodes`: each series' episodes as the provider lists them, and when each first appeared
     *   (fd4, fd7): which episode of which work a copy is, and what is new.
     * - `picture_health`: picture servers that fail, and since when (fd8).
     * - `titles.name_key`: a copy's cleaned name and year, so copies with no match still find each
     *   other (fd1); `titles.lang`, `titles.cam`, `titles.fails`: what a copy is and whether it plays (fd11).
     * - `works`: a series' status, seasons, episodes, next and last episode dates (fd5), its English name.
     * - `meta`: what the library knows about itself (when it was upgraded, how far the fill is).
     */
    private fun addVersion9(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS art (key TEXT PRIMARY KEY, backdrop TEXT, logo TEXT, poster TEXT, story TEXT, " +
            "rules INTEGER NOT NULL DEFAULT 0, at INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE IF NOT EXISTS episodes (pl TEXT NOT NULL, ep TEXT NOT NULL, series TEXT NOT NULL, season INTEGER NOT NULL, " +
            "number INTEGER, added INTEGER NOT NULL DEFAULT 0, first_seen INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (pl, ep))")
        db.execSQL("CREATE INDEX IF NOT EXISTS episodes_series ON episodes (pl, series)")
        db.execSQL("CREATE TABLE IF NOT EXISTS picture_health (host TEXT PRIMARY KEY, fails INTEGER NOT NULL DEFAULT 0, " +
            "last_fail INTEGER NOT NULL DEFAULT 0, last_ok INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT)")
        for (col in listOf("name_key TEXT", "lang TEXT", "cam INTEGER NOT NULL DEFAULT 0", "fails INTEGER NOT NULL DEFAULT 0")) {
            runCatching { db.execSQL("ALTER TABLE titles ADD COLUMN $col") }
        }
        db.execSQL("CREATE INDEX IF NOT EXISTS titles_name_key ON titles (pl, type, name_key)")
        for (col in listOf("status TEXT", "seasons INTEGER", "episodes INTEGER", "next_air INTEGER", "last_air INTEGER", "en_name TEXT")) {
            runCatching { db.execSQL("ALTER TABLE works ADD COLUMN $col") }
        }
        db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('upgraded_to_9', ?)", arrayOf(System.currentTimeMillis().toString()))
        addVersion10(db)
    }

    /**
     * Version 10 (2026-11-18, the title page's data, step 4 foundations). Only adds.
     * - `extras`: a work's trailers and extras, directors (a series: its creators), a series'
     *   status, next episode and seasons, as TMDB gave them ([TitleExtras], JSON), and when.
     * - `season_episodes`: one season's episodes with their own pictures, names, stories and dates.
     * In the one library, so Backup, moving between TVs and the move to 3.0 carry them.
     */
    private fun addVersion10(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS extras (ref TEXT PRIMARY KEY, data TEXT NOT NULL, at INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE TABLE IF NOT EXISTS season_episodes (ref TEXT NOT NULL, season INTEGER NOT NULL, data TEXT NOT NULL, " +
            "at INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (ref, season))")
        db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('upgraded_to_10', ?)", arrayOf(System.currentTimeMillis().toString()))
        addVersion11(db)
    }

    /**
     * Version 11 (2026-11-18, the one library rule): `store`, the stores of collected data that were
     * settings files (a playlist's favourites, progress and watched; new episodes; which episode is
     * which; Trending; taste picks; the fill's order; which copies are dubbed). See [Stores].
     */
    private fun addVersion11(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS store (name TEXT NOT NULL, k TEXT NOT NULL, t TEXT NOT NULL, v TEXT, PRIMARY KEY (name, k))")
        db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('upgraded_to_11', ?)", arrayOf(System.currentTimeMillis().toString()))
        addVersion12(db)
    }

    /**
     * Version 12 (2026-11-18, the one library rule): `page_extras`, what MDBList said for a title's
     * page (description, age rating, awards, status, next and last episode, similar titles), which
     * was one file beside the library ([RatingsExtras]).
     */
    private fun addVersion12(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS page_extras (k TEXT PRIMARY KEY, data TEXT NOT NULL, at INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('upgraded_to_12', ?)", arrayOf(System.currentTimeMillis().toString()))
        addVersion13(db)
    }

    /**
     * Version 13 (2026-11-19, one library for all playlists, stage one). Only adds.
     * Shelf B, the matching clues, the same for every playlist and every provider:
     * - `poster_clues`: a poster file name -> the film it belongs to (every poster TMDB has of a film,
     *   and the posters providers showed for titles matched for sure);
     * - `name_clues`: "KIND|cleaned name|year" (year empty when unknown) -> the film; `sure` says how
     *   it was learned, `n` how many times it was seen.
     * `works.all_at`: when everything about a film was last read from TMDB in one answer ([Harvest]);
     * `works.all_v`: under which version of the harvest.
     */
    private fun addVersion13(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS poster_clues (file TEXT PRIMARY KEY, ref TEXT NOT NULL, sure INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE INDEX IF NOT EXISTS poster_clues_ref ON poster_clues (ref)")
        db.execSQL("CREATE TABLE IF NOT EXISTS name_clues (k TEXT NOT NULL, ref TEXT NOT NULL, sure INTEGER NOT NULL DEFAULT 0, n INTEGER NOT NULL DEFAULT 1, PRIMARY KEY (k, ref))")
        for (col in listOf("all_at INTEGER NOT NULL DEFAULT 0", "all_v INTEGER NOT NULL DEFAULT 0")) runCatching { db.execSQL("ALTER TABLE works ADD COLUMN $col") }
        db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('upgraded_to_13', ?)", arrayOf(System.currentTimeMillis().toString()))
        addVersion14(db)
    }

    /**
     * Version 14 (2026-11-20). The clues, kept small. Measured on the TV: 9,300 films had made
     * 674,000 name rows and a library of 168 MB, because each name was stored four times (with no
     * year, and with the year before, the year itself and the year after).
     * - `name_clue`: one row per name and film: "KIND|cleaned name" -> the film, with the film's
     *   `year` beside it (0 when unknown). A title's year may be one off either way: the lookup allows
     *   it, the rows do not repeat it.
     * - `poster_clue`: as `poster_clues` was.
     * Both are kept in the order of their key, with no second copy of it (WITHOUT ROWID).
     * What version 13 collected is moved over, not asked again; the library is tidied once after
     * ([vacuumIfDue]).
     */
    private fun addVersion14(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS name_clue (k TEXT NOT NULL, ref TEXT NOT NULL, year INTEGER NOT NULL DEFAULT 0, sure INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (k, ref)) WITHOUT ROWID")
        db.execSQL("CREATE TABLE IF NOT EXISTS poster_clue (file TEXT PRIMARY KEY, ref TEXT NOT NULL, sure INTEGER NOT NULL DEFAULT 0) WITHOUT ROWID")
        // The old rows: "KIND|name|2023", "KIND|name|2022", "KIND|name|2024" and "KIND|name|" become
        // one "KIND|name" with the year in the middle.
        db.execSQL(
            "INSERT OR REPLACE INTO name_clue (k, ref, year, sure) " +
                "SELECT base, ref, COALESCE(CAST(ROUND(AVG(NULLIF(y, 0))) AS INTEGER), 0), MAX(sure) FROM (" +
                "SELECT CASE WHEN k GLOB '*|[12][0-9][0-9][0-9]' THEN substr(k, 1, length(k) - 5) ELSE rtrim(k, '|') END AS base, " +
                "CASE WHEN k GLOB '*|[12][0-9][0-9][0-9]' THEN CAST(substr(k, length(k) - 3) AS INTEGER) ELSE 0 END AS y, ref, sure FROM name_clues" +
                ") GROUP BY base, ref",
        )
        db.execSQL("INSERT OR REPLACE INTO poster_clue (file, ref, sure) SELECT file, ref, sure FROM poster_clues")
        db.execSQL("DROP TABLE IF EXISTS name_clues")
        db.execSQL("DROP INDEX IF EXISTS poster_clues_ref")
        db.execSQL("DROP TABLE IF EXISTS poster_clues")
        db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('upgraded_to_14', ?)", arrayOf(System.currentTimeMillis().toString()))
        db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('tidy_due', '1')")
        addVersion15(db)
    }

    /**
     * Version 15 (2026-11-20). Only adds: `name_clue.rating`, the film's average score at TMDB times
     * ten (0 when unknown). Some providers send a rating with each title that is a copy of it: it
     * tells two films of one name apart (bench: 469 right for 15 wrong on such a playlist).
     */
    private fun addVersion15(db: SQLiteDatabase) {
        val has = db.rawQuery("PRAGMA table_info(name_clue)", null).use { c ->
            var found = false
            while (c.moveToNext()) if (c.getString(1) == "rating") found = true
            found
        }
        if (!has) db.execSQL("ALTER TABLE name_clue ADD COLUMN rating INTEGER NOT NULL DEFAULT 0")
        db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('upgraded_to_15', ?)", arrayOf(System.currentTimeMillis().toString()))
        addVersion16(db)
    }

    /**
     * Version 16 (2026-11-27, daily library updates). Only adds `src` on name_clue and poster_clue: 1 = the row came
     * from the shared library, 0 = the TV's own. A title the library calls gone removes library rows only, never
     * the TV's own (main session's review). Rows written before 16 cannot be told apart and stay 0 (LEFTOVERS L12).
     */
    private fun addVersion16(db: SQLiteDatabase) {
        fun has(table: String) = db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            var found = false
            while (c.moveToNext()) if (c.getString(1) == "src") found = true
            found
        }
        if (!has("name_clue")) db.execSQL("ALTER TABLE name_clue ADD COLUMN src INTEGER NOT NULL DEFAULT 0")
        if (!has("poster_clue")) db.execSQL("ALTER TABLE poster_clue ADD COLUMN src INTEGER NOT NULL DEFAULT 0")
        db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('upgraded_to_16', ?)", arrayOf(System.currentTimeMillis().toString()))
        addVersion17(db)
    }

    /**
     * Version 17 (28 Nov, the owner's name rule): a work's name in its own language (TMDB's original title), shown
     * for Turkish and Arabic works whatever a copy is called. Turkish works completed before are asked once more,
     * for it (an Arabic-named dubbed copy of a Turkish series showed the English name).
     */
    private fun addVersion17(db: SQLiteDatabase) {
        val has = db.rawQuery("PRAGMA table_info(works)", null).use { c -> var f = false; while (c.moveToNext()) if (c.getString(1) == "orig") f = true; f }
        if (!has) db.execSQL("ALTER TABLE works ADD COLUMN orig TEXT")
        db.execSQL("UPDATE works SET full = 0 WHERE lang = 'tr' AND (orig IS NULL OR orig = '')")
        db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('upgraded_to_17', ?)", arrayOf(System.currentTimeMillis().toString()))
        addVersion18(db)
    }

    /**
     * Version 18 (28 Nov, Search): a word index of people's names (SQLite FTS4, on every Android), folded by the
     * app's own rules. A person's search took 0.4-0.7 s a letter on the TV ("contains" read every name) and held
     * the library meanwhile. Filled from the people table by [syncPeopleSearch], new names added as they come.
     */
    private fun addVersion18(db: SQLiteDatabase) {
        db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS people_fts USING fts4(name, prefix=\"2,3\")")
        db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('upgraded_to_18', ?)", arrayOf(System.currentTimeMillis().toString()))
        addVersion19(db)
    }

    /**
     * Version 19 (28 Nov, Search by any name): every name a work is known by (titles, original, translations,
     * alternative titles, folded as the clues are) in one word index (FTS4). Each letter asks it directly; before,
     * 204,000 names were read into memory at every start (7-8 s on the TV). Filled once by [syncNameSearch].
     */
    private fun addVersion19(db: SQLiteDatabase) {
        db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS names_fts USING fts4(name, ref, notindexed=ref, prefix=\"2,3\")")
        db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('upgraded_to_19', ?)", arrayOf(System.currentTimeMillis().toString()))
    }

    /**
     * The names' word index (4 Dec, smaller library B): only the works on this TV's playlists, not every work the
     * library knows (990,000 names, 91 MB, for about 115,000 works Search never shows). The first time it is rebuilt
     * that way; afterwards each call adds the names of works newly on the playlists. [names_fts_refs] lists the works
     * indexed. Off the screen's thread; Search and the fill both call it.
     */
    fun syncNameSearch(): Long {
        if (namesInTurn.get() == true) return syncNamesNow()
        // A rebuild or a big top-up is a big background job (TV 4 Dec: run 30 s after the start it met Home's loading and
        // the library update, pieces up to 9 s): it waits for its turn (HeavyGate) on its own thread; Search goes on
        // with the index as it is. A few new works are added at once.
        val big = needsNamesRebuild() || runCatching { readableDatabase.rawQuery(NAMES_TODO_COUNT, null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 } }.getOrDefault(Int.MAX_VALUE) > 2_000
        if (!big) return syncNamesNow()
        namesIndexed = true
        synchronized(namesLock) {
            if (namesJob?.isAlive != true) namesJob = Thread({
                runCatching { HeavyGate.run("names index") { namesInTurn.set(true); try { syncNamesNow() } finally { namesInTurn.set(false) } } }
            }, "names-index").apply { priority = Thread.MIN_PRIORITY + 1; start() }
        }
        return 0
    }

    private val namesInTurn = ThreadLocal<Boolean>()
    /**
     * The names index's own lock. Never this object's: Android's SQLiteOpenHelper takes `this` in every
     * readableDatabase / writableDatabase, so a rebuild holding it froze every library use, the screen's too
     * (TV 4 Dec: 31 s).
     */
    private val namesLock = Any()
    @Volatile private var namesJob: Thread? = null
    private val NAMES_TODO_COUNT = "SELECT count(DISTINCT ref) FROM titles WHERE ref LIKE 'tmdb/%' AND ref NOT IN (SELECT ref FROM names_fts_refs)"

    /** 'names_fts_add' (4 Dec): an index made before the trigger missed the names the library update brought: rebuilt once. */
    private fun needsNamesRebuild(): Boolean = (BuildConfig.GLINT_TEST && rebuildNamesForTests) || runCatching {
        val db = readableDatabase
        !db.rawQuery("SELECT v FROM meta WHERE k = 'names_fts_mine'", null).use { c -> c.moveToFirst() } ||
            // 9 Dec storage check: an index older than this kept 46,000 rows of names gone from the library and a size
            // table Search never reads; rebuilt once, and again after each move-over removes names ([rebuildNamesLater]).
            !db.rawQuery("SELECT v FROM meta WHERE k = 'names_fts_v2'", null).use { c -> c.moveToFirst() } ||
            !db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'trigger' AND name = 'names_fts_add'", null).use { it.moveToFirst() } ||
            !db.rawQuery("SELECT 1 FROM sqlite_master WHERE name = 'names_fts_refs'", null).use { it.moveToFirst() }
    }.getOrDefault(true)

    /** The names' word index is made again at its next turn (names left the library: their rows would stay in it). */
    fun rebuildNamesLater(db: SQLiteDatabase) = runCatching { db.execSQL("DELETE FROM meta WHERE k = 'names_fts_v2'") }

    private fun syncNamesNow(): Long = synchronized(namesLock) { syncNamesLocked() }

    private fun syncNamesLocked(): Long {
        val db = writableDatabase
        val t0 = android.os.SystemClock.elapsedRealtime()
        val mine = !needsNamesRebuild()
        rebuildNamesForTests = false
        if (!mine) {
            // Dropped, not emptied (removing 990,000 rows one by one takes minutes), in one short step. Marked at once:
            // a rebuild cut off (Glint closed) goes on from where it was, the works already done are listed.
            db.beginTransaction()
            try {
                db.execSQL("DROP TRIGGER IF EXISTS names_fts_add")
                db.execSQL("DROP TABLE IF EXISTS names_fts")
                // matchinfo=fts3 (9 Dec): no per-row size table (5 MB on the emulator); Search never ranks with it.
                db.execSQL("CREATE VIRTUAL TABLE names_fts USING fts4(name, ref, notindexed=ref, prefix=\"2,3\", matchinfo=fts3)")
                db.execSQL("DROP TABLE IF EXISTS names_fts_refs")
                db.execSQL("CREATE TABLE names_fts_refs (ref TEXT PRIMARY KEY) WITHOUT ROWID")
                // Every new name of a work already in the index goes in too, whoever adds it (the library update,
                // a restore, a match learned on this TV): one rule in the library instead of one in each of them.
                db.execSQL(NAMES_TRIGGER)
                db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('names_fts_mine', ?)", arrayOf(System.currentTimeMillis().toString()))
                db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('names_fts_v2', ?)", arrayOf(System.currentTimeMillis().toString()))
                db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('names_fts_merge', '1')")
                db.execSQL("DELETE FROM meta WHERE k = 'names_fts_filled'")
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
        db.execSQL("CREATE TABLE IF NOT EXISTS names_fts_refs (ref TEXT PRIMARY KEY) WITHOUT ROWID")
        namesIndexed = true
        // The works newly on the playlists, then their names a few hundred works at a time (TV 4 Dec: in one go the
        // library was held for 2 min 48 s; now each piece lets the other writers in).
        val todo = ArrayList<String>()
        db.rawQuery("SELECT DISTINCT ref FROM titles WHERE ref LIKE 'tmdb/%' AND ref NOT IN (SELECT ref FROM names_fts_refs)", null).use { c -> while (c.moveToNext()) todo.add(c.getString(0)) }
        var longest = 0L
        var longestWait = 0L
        // Not at background priority (TV 4 Dec: a low-priority piece was set aside with the library in hand, 13 s);
        // instead it stops between pieces while the remote is in use.
        for (piece in todo.chunked(namesPiece)) {
            while (android.os.SystemClock.uptimeMillis() - Diag.lastKeyAt < 3_000) Thread.sleep(500)
            val w0 = android.os.SystemClock.elapsedRealtime()
            db.beginTransaction()
            var p0 = w0
            try {
                // Waiting for another writer (the library update) is not this piece's own time.
                db.execSQL("UPDATE meta SET v = v WHERE k = 'names_fts_mine'")
                p0 = android.os.SystemClock.elapsedRealtime()
                longestWait = maxOf(longestWait, p0 - w0)
                val marks = piece.joinToString(",") { "?" }
                val args = piece.toTypedArray()
                db.execSQL("INSERT INTO names_fts (name, ref) SELECT substr(k, instr(k, '|') + 1), ref FROM name_clue WHERE ref IN ($marks)", args)
                for (ref in piece) db.execSQL("INSERT OR IGNORE INTO names_fts_refs (ref) VALUES (?)", arrayOf(ref))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            longest = maxOf(longest, android.os.SystemClock.elapsedRealtime() - p0)
            Thread.sleep(60)
        }
        if (BuildConfig.GLINT_TEST && todo.isNotEmpty()) android.util.Log.i("GlintSearch", "names index: ${todo.size} works in ${(todo.size + namesPiece - 1) / namesPiece} pieces, longest piece $longest ms, longest wait for the library $longestWait ms")
        // After a rebuild the index is tidied into fewer pieces, a small step at a time ('merge'), then the room is given back at the next tidying.
        val merge = db.rawQuery("SELECT 1 FROM meta WHERE k = 'names_fts_merge'", null).use { it.moveToFirst() }
        if (merge) {
            var steps = 0
            while (steps < 2000) {
                val before = db.rawQuery("SELECT total_changes()", null).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
                db.execSQL("INSERT INTO names_fts (names_fts) VALUES ('merge=300,8')")
                val after = db.rawQuery("SELECT total_changes()", null).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }
                steps++
                if (after - before < 2) break
                Thread.sleep(15)
            }
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintSearch", "names index: tidied in $steps steps")
            db.execSQL("DELETE FROM meta WHERE k = 'names_fts_merge'")
            db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('tidy_due', '1')")
        }
        if (!mine || todo.isNotEmpty()) Diag.log("library", "Search's names: ${if (mine) "${todo.size} works added" else "rebuilt for the ${todo.size} works on the playlists"}")
        return if (todo.isNotEmpty() || !mine) android.os.SystemClock.elapsedRealtime() - t0 else 0
    }

    /**
     * Works per piece of the names index (TV 4 Dec: 300 gave pieces up to 4.2 s and 2 s screen pauses while it ran;
     * a normal start had none). About 1,500 names a piece, with a breath between for the screen and the other writers.
     */
    private val namesPiece = 100

    /** Test builds: the next call rebuilds the index as from an old library (glint_names_rebuild). */
    @Volatile var rebuildNamesForTests = false

    @Volatile var namesIndexed = false

    /** Names in the word index that every word of [words] starts a word of: (folded name, work). */
    fun findNames(words: List<String>, limit: Int): List<Pair<String, String>> {
        if (!namesIndexed || words.isEmpty()) return emptyList()
        val match = words.joinToString(" ") { it.replace("\"", "") + "*" }
        val out = ArrayList<Pair<String, String>>()
        readableDatabase.rawQuery("SELECT name, ref FROM names_fts WHERE names_fts MATCH ? LIMIT $limit", arrayOf(match)).use { c ->
            while (c.moveToNext()) out.add(c.getString(0) to c.getString(1))
        }
        return out
    }

    /** People added since the last time go into the word index (folded); the first time, all of them. Off the screen's thread. */
    @Volatile var peopleIndexed = false

    fun syncPeopleSearch(): Int {
        val db = writableDatabase
        val from = runCatching { db.rawQuery("SELECT MAX(docid) FROM people_fts", null).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L } }.getOrElse { return -1 }
        val rows = ArrayList<Pair<Long, String>>()
        db.rawQuery("SELECT pid, name FROM people WHERE pid > ? ORDER BY pid", arrayOf(from.toString())).use { c -> while (c.moveToNext()) rows.add(c.getLong(0) to c.getString(1)) }
        if (rows.isEmpty()) { peopleIndexed = true; return 0 }
        db.beginTransaction()
        try {
            val st = db.compileStatement("INSERT OR REPLACE INTO people_fts (docid, name) VALUES (?, ?)")
            for ((pid, name) in rows) { st.clearBindings(); st.bindLong(1, pid); st.bindString(2, TextRules.foldNow(name)); st.executeInsert() }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        peopleIndexed = true
        return rows.size
    }

    /**
     * The room the old clue tables took is given back to the TV, once, after the upgrade to 14.
     * Not inside the upgrade (it cannot run there); the fill calls it from its own thread.
     */
    fun vacuumIfDue(): Boolean {
        val due = readableDatabase.rawQuery("SELECT v FROM meta WHERE k = 'tidy_due'", null).use { c -> c.moveToFirst() && c.getString(0) == "1" }
        if (!due) return false
        // Tidying writes the library once more beside itself: only with the room for it.
        val size = runCatching { java.io.File(readableDatabase.path).length() }.getOrDefault(0L)
        if (filesDir.usableSpace < size * 2 + 100L * 1_048_576) return false
        val db = writableDatabase
        // The mark goes only when the tidying worked: tried again another time otherwise.
        val done = runCatching { db.execSQL("VACUUM") }.isSuccess
        if (done) db.execSQL("DELETE FROM meta WHERE k = 'tidy_due'")
        return done
    }

    // ---- The matching clues (shelf B; version 13, kept small in version 14) ----

    /** What one matched title teaches: its poster file and its name's key ("KIND|cleaned name") with its year. */
    class Taught(val ref: String, val file: String?, val key: String?, val year: Int)

    /** A film's clues from one answer of TMDB, and the mark that everything about it was read. */
    fun putClues(ref: String, posterFiles: List<String>, nameKeys: List<String>, year: Int, sure: Int, harvest: Int, rating: Int = 0) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (f in posterFiles) {
                db.execSQL("INSERT OR IGNORE INTO poster_clue (file, ref, sure) VALUES (?, ?, ?)", arrayOf<Any>(f, ref, sure))
                // A surer source wins a file two films claim.
                db.execSQL("UPDATE poster_clue SET ref = ?, sure = ?, src = 0 WHERE file = ? AND sure < ?", arrayOf<Any>(ref, sure, f, sure))
                // The same film confirmed by the TV itself: its own clue now, never removed by a library "gone" (review 28 Nov).
                db.execSQL("UPDATE poster_clue SET src = 0 WHERE file = ? AND ref = ? AND sure <= ?", arrayOf<Any>(f, ref, sure))
            }
            for (k in nameKeys) {
                // A new name of a work goes into Search's word index by itself (trigger names_fts_add).
                db.execSQL("INSERT OR IGNORE INTO name_clue (k, ref, year, sure) VALUES (?, ?, ?, ?)", arrayOf<Any>(k, ref, year, sure))
                // The surer source's year stands (TMDB's over a provider's).
                db.execSQL("UPDATE name_clue SET sure = ?, src = 0, year = CASE WHEN ? > 0 THEN ? ELSE year END, rating = CASE WHEN ? > 0 THEN ? ELSE rating END WHERE k = ? AND ref = ? AND sure <= ?", arrayOf<Any>(sure, year, year, rating, rating, k, ref, sure))
            }
            if (harvest > 0) {
                db.execSQL("INSERT OR IGNORE INTO works (ref) VALUES (?)", arrayOf(ref))
                db.execSQL("UPDATE works SET all_at = ?, all_v = ? WHERE ref = ?", arrayOf<Any>(System.currentTimeMillis(), harvest, ref))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** What matched provider titles teach (their poster files and names), in one go. Never changes a surer clue. */
    fun putLearned(rows: List<Taught>, sure: Int) {
        if (rows.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (t in rows) {
                if (t.file != null) db.execSQL("INSERT OR IGNORE INTO poster_clue (file, ref, sure) VALUES (?, ?, ?)", arrayOf<Any>(t.file, t.ref, sure))
                if (t.key != null) {
                    db.execSQL("INSERT OR IGNORE INTO name_clue (k, ref, year, sure) VALUES (?, ?, ?, ?)", arrayOf<Any>(t.key, t.ref, t.year, sure))
                    // A year learned later fills an empty one.
                    if (t.year > 0) db.execSQL("UPDATE name_clue SET year = ? WHERE k = ? AND ref = ? AND year = 0", arrayOf<Any>(t.year, t.key, t.ref))
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Titles matched from the clues: their link to the film (shelf C), in one go. */
    fun putClueMatches(playlist: String, rows: List<Triple<String, String, String>>) {
        if (rows.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((type, id, ref) in rows) {
                db.execSQL("INSERT OR IGNORE INTO titles (pl, type, id) VALUES (?, ?, ?)", arrayOf(playlist, type, id))
                db.execSQL("UPDATE titles SET seen = 1, state = ${Detail.OK}, ref = ? WHERE pl=? AND type=? AND id=? AND (ref IS NULL OR ref LIKE 'local/%')", arrayOf(ref, playlist, type, id))
                db.execSQL("INSERT OR IGNORE INTO works (ref) VALUES (?)", arrayOf(ref))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // ---- The shared library (library by code, plan y17 stage two; keeper/FORMAT.md) ----

    /** A name clue from the shared library: the key ("KIND|cleaned name"), the film, its year, its TMDB score x10. */
    /** [sure]: CLUE_TMDB, or CLUE_PROVIDER_SURE for a translated title in Latin letters (enough with a year, never alone). */
    class LibraryName(val key: String, val ref: String, val year: Int, val rating: Int, val sure: Int = CLUE_TMDB)

    /** A film's facts from the shared library's card; only empty columns are filled (the TV's own stay). */
    class LibraryWork(
        val ref: String, val year: Int, val minutes: Int, val lang: String?, val name: String?,
        val status: String?, val seasons: Int, val episodes: Int, val nextAir: Long?, val lastAir: Long?, val coll: Int,
        /** IMDb "8.7" and critics 0-100 from the library, and when they were read (ms); null = not known. */
        val imdb: String?, val critics: Int?, val scoresAt: Long,
        /** The main trailer's YouTube link from the library (owner, 26 Nov: trailers with no keys); null = none. */
        val trailer: String? = null,
    )

    /**
     * The shared library's clues, in one transaction with prepared statements: never over the TV's own
     * rows (INSERT OR IGNORE; library clues are CLUE_TMDB). Called on Ratings.saver only (one writer).
     */
    fun putLibraryClues(names: List<LibraryName>, posters: List<Pair<String, String>>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.compileStatement("INSERT OR IGNORE INTO poster_clue (file, ref, sure, src) VALUES (?, ?, $CLUE_TMDB, 1)").use { st ->
                for ((file, ref) in posters) { st.clearBindings(); st.bindString(1, file); st.bindString(2, ref); st.executeInsert() }
            }
            // TV check 28 Nov (clues 40 s on an Android 10 TV): only a clue that was already there is updated after.
            val had = ArrayList<LibraryName>()
            db.compileStatement("INSERT OR IGNORE INTO name_clue (k, ref, year, sure, rating, src) VALUES (?, ?, ?, ?, ?, 1)").use { st ->
                for (n in names) {
                    st.clearBindings(); st.bindString(1, n.key); st.bindString(2, n.ref); st.bindLong(3, n.year.toLong()); st.bindLong(4, n.sure.toLong()); st.bindLong(5, n.rating.toLong())
                    if (st.executeInsert() == -1L) had.add(n)
                }
            }
            // A clue the TV already had from a provider (less sure): the library's year and score fill what it lacks.
            db.compileStatement("UPDATE name_clue SET year = CASE WHEN year = 0 THEN ? ELSE year END, rating = CASE WHEN rating = 0 THEN ? ELSE rating END WHERE k = ? AND ref = ?").use { st ->
                for (n in had) {
                    if (n.year <= 0 && n.rating <= 0) continue
                    st.clearBindings(); st.bindLong(1, n.year.toLong()); st.bindLong(2, n.rating.toLong()); st.bindString(3, n.key); st.bindString(4, n.ref)
                    st.executeUpdateDelete()
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * A daily update's facts (keeper/daily), in one transaction each, on Ratings.saver. Facts that move REPLACE when
     * the update has them: status, seasons and episodes (above 0), next and last episode dates; never an empty value
     * and never a date moved backwards (main session's review), except a "next episode" date already past (it aired).
     * The rest fill only, as the first import: year, minutes, language, name, film series, the trailer (a TV's own
     * answer is never replaced). Art as the import.
     */
    fun putLibraryDaily(works: List<LibraryWork>, art: List<Pair<String, ArtRow>>) {
        if (works.isEmpty() && art.isEmpty()) return
        putLibraryWorks(works, art)
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.compileStatement(
                "UPDATE works SET status = COALESCE(?1, status), " +
                    "seasons = CASE WHEN ?2 > 0 THEN ?2 ELSE seasons END, episodes = CASE WHEN ?3 > 0 THEN ?3 ELSE episodes END, " +
                    "next_air = CASE WHEN ?4 IS NOT NULL AND (next_air IS NULL OR ?4 >= next_air OR next_air < ?6) THEN ?4 ELSE next_air END, " +
                    "last_air = CASE WHEN ?5 IS NOT NULL AND (last_air IS NULL OR ?5 >= last_air) THEN ?5 ELSE last_air END WHERE ref = ?7",
            ).use { st ->
                val yesterday = System.currentTimeMillis() - 86_400_000L
                for (w in works) {
                    st.clearBindings()
                    if (w.status != null) st.bindString(1, w.status) else st.bindNull(1)
                    st.bindLong(2, w.seasons.toLong()); st.bindLong(3, w.episodes.toLong())
                    if (w.nextAir != null) st.bindLong(4, w.nextAir) else st.bindNull(4)
                    if (w.lastAir != null) st.bindLong(5, w.lastAir) else st.bindNull(5)
                    st.bindLong(6, yesterday); st.bindString(7, w.ref)
                    st.executeUpdateDelete()
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** A story from the family library's title page where the art row has none (a TV's own story is never replaced). */
    fun fillArtStory(key: String, story: String) {
        writableDatabase.execSQL("UPDATE art SET story = ? WHERE key = ? AND (story IS NULL OR story = '')", arrayOf(story.take(2000), key))
    }

    /** The shared library says a film is gone (TMDB 404 on two days): its LIBRARY clues go; the TV's own stay. */
    fun removeLibraryRef(refs: Collection<String>) {
        if (refs.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val indexed = db.rawQuery("SELECT 1 FROM sqlite_master WHERE name = 'names_fts_refs'", null).use { it.moveToFirst() }
            for (ref in refs) {
                // The names leaving go out of Search too (only an insert had a rule: library session, 4 Dec).
                // Found through the word index by name, not by ref (ref is not indexed: a whole-table read each).
                if (indexed && db.rawQuery("SELECT 1 FROM names_fts_refs WHERE ref = ?", arrayOf(ref)).use { it.moveToFirst() }) {
                    val names = ArrayList<String>()
                    db.rawQuery("SELECT substr(k, instr(k, '|') + 1) FROM name_clue WHERE ref = ? AND src = 1", arrayOf(ref)).use { c -> while (c.moveToNext()) names.add(c.getString(0)) }
                    for (name in names) runCatching {
                        db.execSQL("DELETE FROM names_fts WHERE rowid IN (SELECT rowid FROM names_fts WHERE names_fts MATCH ? AND name = ? AND ref = ?)",
                            arrayOf("name:\"${name.replace("\"", " ")}\"", name, ref))
                    }
                }
                db.execSQL("DELETE FROM name_clue WHERE ref = ? AND src = 1", arrayOf(ref))
                db.execSQL("DELETE FROM poster_clue WHERE ref = ? AND src = 1", arrayOf(ref))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Which of [refs] the TV already keeps as works (a daily update brings their new facts). */
    fun worksHeld(refs: Collection<String>): Set<String> {
        val out = HashSet<String>()
        for (part in refs.chunked(500)) {
            val marks = part.joinToString(",") { "?" }
            readableDatabase.rawQuery("SELECT ref FROM works WHERE ref IN ($marks)", part.toTypedArray()).use { c -> while (c.moveToNext()) out.add(c.getString(0)) }
        }
        return out
    }

    /** One playlist's titles of [type] matched to a film (a TMDB reference, not a local one), for the match report. */
    fun matchedCount(playlist: String, type: ContentType): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM titles WHERE pl = ? AND type = ? AND ref IS NOT NULL AND ref NOT LIKE 'local/%'", arrayOf(playlist, type.name))
            .use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    /**
     * The shared library's facts and pictures for films its clues may match, in one transaction.
     * Facts: only empty columns are filled. Scores (ScoreKeep, owner 24 Nov): a library score fills a
     * missing one and replaces an older one; an empty value never erases anything. Pictures: the art
     * rows are written only where the TV has none of the current rules.
     */
    /** A library poster path ("/abc.jpg") as the address a card loads. Plain. */
    fun cardPosterUrl(path: String): String? = path.takeIf { it.startsWith("/") && it.length > 5 }?.let { "https://image.tmdb.org/t/p/w342$it" }

    fun putLibraryWorks(works: List<LibraryWork>, art: List<Pair<String, ArtRow>>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            // TV check 28 Nov (show and write 52 s): a work new to the TV is written whole in one statement; only a work
            // the TV already has goes through the "fill what is missing" updates below.
            val full = db.compileStatement("INSERT OR IGNORE INTO works (ref, year, minutes, lang, name, status, seasons, episodes, next_air, last_air, coll, trailer, trailer_ok, imdb, rt, at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
            val facts = db.compileStatement(
                "UPDATE works SET year = CASE WHEN year = 0 THEN ? ELSE year END, minutes = CASE WHEN minutes = 0 THEN ? ELSE minutes END, " +
                    "lang = COALESCE(NULLIF(lang, ''), ?), name = COALESCE(NULLIF(name, ''), ?), status = COALESCE(status, ?), " +
                    "seasons = CASE WHEN seasons IS NULL OR seasons = 0 THEN ? ELSE seasons END, episodes = CASE WHEN episodes IS NULL OR episodes = 0 THEN ? ELSE episodes END, " +
                    "next_air = COALESCE(next_air, ?), last_air = COALESCE(last_air, ?), coll = CASE WHEN coll IS NULL OR coll = 0 THEN ? ELSE coll END WHERE ref = ?",
            )
            val trailerSt = db.compileStatement("UPDATE works SET trailer = ?, trailer_ok = 1 WHERE ref = ? AND (trailer IS NULL OR trailer = '')")
            val scores = db.compileStatement(
                // Newer than the TV's: the library's scores replace (an empty one keeps the TV's). Older: they only fill
                // what is missing (independent review, 25 Nov). SET reads the old "at" in every expression.
                "UPDATE works SET imdb = CASE WHEN at < ?3 THEN COALESCE(?1, imdb) ELSE COALESCE(imdb, ?1) END, " +
                    "rt = CASE WHEN at < ?3 THEN COALESCE(?2, rt) ELSE COALESCE(rt, ?2) END, at = MAX(at, ?3) " +
                    "WHERE ref = ?4 AND (at < ?3 OR (imdb IS NULL AND ?1 IS NOT NULL) OR (rt IS NULL AND ?2 IS NOT NULL))",
            )
            for (w in works) {
                full.clearBindings()
                full.bindString(1, w.ref); full.bindLong(2, w.year.toLong()); full.bindLong(3, w.minutes.toLong())
                if (w.lang != null) full.bindString(4, w.lang) else full.bindNull(4)
                if (w.name != null) full.bindString(5, w.name.take(200)) else full.bindNull(5)
                if (w.status != null) full.bindString(6, w.status) else full.bindNull(6)
                full.bindLong(7, w.seasons.toLong()); full.bindLong(8, w.episodes.toLong())
                if (w.nextAir != null) full.bindLong(9, w.nextAir) else full.bindNull(9)
                if (w.lastAir != null) full.bindLong(10, w.lastAir) else full.bindNull(10)
                full.bindLong(11, w.coll.toLong())
                if (w.trailer != null) { full.bindString(12, w.trailer); full.bindLong(13, 1) } else { full.bindNull(12); full.bindLong(13, 0) }
                if (w.imdb != null) full.bindString(14, w.imdb) else full.bindNull(14)
                if (w.critics != null) full.bindLong(15, w.critics.toLong()) else full.bindNull(15)
                full.bindLong(16, if (w.imdb != null || w.critics != null) w.scoresAt else 0L)
                if (full.executeInsert() != -1L) continue
                facts.clearBindings()
                facts.bindLong(1, w.year.toLong()); facts.bindLong(2, w.minutes.toLong())
                if (w.lang != null) facts.bindString(3, w.lang) else facts.bindNull(3)
                if (w.name != null) facts.bindString(4, w.name.take(200)) else facts.bindNull(4)
                if (w.status != null) facts.bindString(5, w.status) else facts.bindNull(5)
                facts.bindLong(6, w.seasons.toLong()); facts.bindLong(7, w.episodes.toLong())
                if (w.nextAir != null) facts.bindLong(8, w.nextAir) else facts.bindNull(8)
                if (w.lastAir != null) facts.bindLong(9, w.lastAir) else facts.bindNull(9)
                facts.bindLong(10, w.coll.toLong()); facts.bindString(11, w.ref)
                facts.executeUpdateDelete()
                // The library's trailer only where the work has none (a TV's own answer is never replaced).
                if (w.trailer != null) {
                    trailerSt.clearBindings(); trailerSt.bindString(1, w.trailer); trailerSt.bindString(2, w.ref)
                    trailerSt.executeUpdateDelete()
                }
                if (w.imdb != null || w.critics != null) {
                    scores.clearBindings()
                    if (w.imdb != null) scores.bindString(1, w.imdb) else scores.bindNull(1)
                    if (w.critics != null) scores.bindLong(2, w.critics.toLong()) else scores.bindNull(2)
                    scores.bindLong(3, w.scoresAt); scores.bindString(4, w.ref)
                    scores.executeUpdateDelete()
                }
            }
            full.close(); facts.close(); scores.close(); trailerSt.close()
            val artSt = db.compileStatement("INSERT OR REPLACE INTO art (key, backdrop, logo, poster, story, rules, at) " +
                "SELECT ?, ?, ?, ?, ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM art WHERE key = ? AND rules = ?)")
            // The cards' poster (works.poster, read by Ratings.posterFor): the library's, chosen by the owner's language
            // rule (English, Turkish, Arabic works their own; every other English). TV build 92: the library left it
            // empty, so a card fell back to the provider's picture (Game of Thrones showed a French one).
            val posterSt = db.compileStatement("UPDATE works SET poster = ?, poster_ok = 1 WHERE ref = ? AND (poster IS NULL OR poster != ?)")
            val now = System.currentTimeMillis()
            for ((key, row) in art) {
                if ('|' !in key) row.poster?.let { cardPosterUrl(it) }?.let { url ->
                    posterSt.clearBindings(); posterSt.bindString(1, url); posterSt.bindString(2, key); posterSt.bindString(3, url)
                    posterSt.executeUpdateDelete()
                }
                artSt.clearBindings()
                artSt.bindString(1, key)
                if (row.backdrop != null) artSt.bindString(2, row.backdrop) else artSt.bindNull(2)
                if (row.logo != null) artSt.bindString(3, row.logo) else artSt.bindNull(3)
                if (row.poster != null) artSt.bindString(4, row.poster) else artSt.bindNull(4)
                if (row.story != null) artSt.bindString(5, row.story) else artSt.bindNull(5)
                artSt.bindLong(6, row.rules.toLong()); artSt.bindLong(7, now); artSt.bindString(8, key); artSt.bindLong(9, row.rules.toLong())
                artSt.executeInsert()
            }
            artSt.close(); posterSt.close()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * The work's saved answer as a title's entry (scores, when read, trailer, award, poster), or null
     * when it has no score yet. Every field comes from the work's row, so writing the entry back
     * changes nothing (a trailer or award the work has is never erased).
     */
    fun workEntry(ref: String, how: Ratings.How): Ratings.Entry? =
        readableDatabase.rawQuery("SELECT imdb, rt, at, year, trailer, trailer_ok, award, award_ok, poster, poster_ok FROM works WHERE ref = ?", arrayOf(ref)).use { c ->
            if (!c.moveToFirst() || (c.isNull(0) && c.isNull(1))) null
            else Ratings.Entry(c.getString(0), if (c.isNull(1)) null else c.getInt(1), c.getLong(2), how, ref,
                c.getString(4), c.getInt(5) != 0, c.getInt(3), c.getString(6), c.getInt(7) != 0, c.getString(8), c.getInt(9) != 0)
        }

    /**
     * Poster clues a provider's title taught (not TMDB's own answer). Taken out once: until
     * 2026-11-20 any picture file with a name of 20 to 40 letters and digits was learned, a
     * provider's own placeholder picture too. They are taught again, from TMDB's addresses only.
     */
    fun dropTaughtPosters(): Int {
        val db = writableDatabase
        db.execSQL("DELETE FROM poster_clue WHERE sure < $CLUE_TMDB")
        return db.compileStatement("SELECT changes()").use { it.simpleQueryForLong().toInt() }
    }

    /** Everything one answer of TMDB brings, written in one go (four writes to the TV's storage were one each). */
    fun <T> inOneGo(block: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val r = block()
            db.setTransactionSuccessful()
            return r
        } finally {
            db.endTransaction()
        }
    }

    /** The TV's OWN clues only (src = 0: learned here, or a library row from before version 16), for use beside the packed list. */
    fun posterClueOwn(file: String): String? =
        readableDatabase.rawQuery("SELECT ref FROM poster_clue WHERE file = ? AND src = 0", arrayOf(file)).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    /** Every own poster row (src = 0), file to film; null when there are more than [max]. */
    fun posterCluesOwnAll(max: Int): Map<String, String>? =
        readableDatabase.rawQuery("SELECT file, ref FROM poster_clue WHERE src = 0 LIMIT ${max + 1}", null).use { c ->
            if (c.count > max) return@use null
            val out = HashMap<String, String>(c.count * 2)
            while (c.moveToNext()) out[c.getString(0)] = c.getString(1)
            out
        }

    fun nameCluesOwn(k: String): List<Harvest.NameHit> =
        readableDatabase.rawQuery("SELECT ref, year, sure, rating FROM name_clue WHERE k = ? AND src = 0", arrayOf(k)).use { c ->
            val out = ArrayList<Harvest.NameHit>(c.count)
            while (c.moveToNext()) out.add(Harvest.NameHit(c.getString(0), c.getInt(1), c.getInt(2), c.getInt(3)))
            out
        }

    /** The film one poster file belongs to, or null. */
    fun posterClue(file: String): String? =
        readableDatabase.rawQuery("SELECT ref FROM poster_clue WHERE file = ?", arrayOf(file)).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    /**
     * The film a name points at and how sure, when it points at one film only; else null.
     * With [year]: among the films of that year or one off either way. Without: among all of that name.
     */
    fun nameClueOne(k: String, year: Int?): Pair<String, Int>? {
        val sql = "SELECT MIN(ref), MAX(sure), COUNT(*) FROM name_clue WHERE k = ?" + if (year != null) " AND year BETWEEN ? AND ?" else ""
        val args = if (year != null) arrayOf(k, (year - 1).toString(), (year + 1).toString()) else arrayOf(k)
        return readableDatabase.rawQuery(sql, args).use { c -> if (c.moveToFirst() && c.getInt(2) == 1) c.getString(0) to c.getInt(1) else null }
    }

    /** A film's length in minutes (TMDB's, from the library or a details read); 0 when unknown. */
    fun workMinutes(ref: String): Int =
        readableDatabase.rawQuery("SELECT minutes FROM works WHERE ref = ?", arrayOf(ref)).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    /**
     * The provider's running time of each title of a playlist read so far with no film number (its
     * details are kept under a "local/" work): title id -> minutes. For the pick by running time.
     */
    fun localMinutes(playlist: String, type: ContentType): HashMap<String, Int> {
        val map = HashMap<String, Int>()
        readableDatabase.rawQuery("SELECT t.id, w.minutes FROM titles t JOIN works w ON w.ref = t.ref WHERE t.pl = ? AND t.type = ? AND t.ref LIKE 'local/%' AND w.minutes > 0",
            arrayOf(playlist, type.name)).use { c -> while (c.moveToNext()) map[c.getString(0)] = c.getInt(1) }
        return map
    }

    /** Titles of a playlist whose provider details are kept (a "local/" work), read for their running time or not. */
    fun localIds(playlist: String, type: ContentType): HashSet<String> {
        val set = HashSet<String>()
        readableDatabase.rawQuery("SELECT id FROM titles WHERE pl = ? AND type = ? AND ref LIKE 'local/%'", arrayOf(playlist, type.name)).use { c -> while (c.moveToNext()) set.add(c.getString(0)) }
        return set
    }

    /**
     * The provider's running time read for a title with no film number (the minutes read): kept under its
     * "local/" work, -1 when the provider gave none (so it is not asked again). Never over a film link.
     */
    fun putLocalMinutes(key: String, minutes: Int) {
        val p = parts(key) ?: return
        val local = "local/${p[0]}/${p[1]}/${p[2]}"
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("INSERT OR IGNORE INTO titles (pl, type, id) VALUES (?, ?, ?)", arrayOf(p[0], p[1], p[2]))
            db.execSQL("UPDATE titles SET seen = 1, ref = ? WHERE pl=? AND type=? AND id=? AND ref IS NULL", arrayOf(local, p[0], p[1], p[2]))
            db.execSQL("INSERT OR IGNORE INTO works (ref) VALUES (?)", arrayOf(local))
            db.execSQL("UPDATE works SET minutes = ? WHERE ref = ? AND minutes <= 0", arrayOf<Any>(if (minutes > 0) minutes else -1, local))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** Of these name keys, the ones two or more films have (one pass, in pieces of 500). */
    fun sharedNameKeys(keys: Collection<String>): Set<String> {
        val out = HashSet<String>()
        for (part in keys.distinct().chunked(500)) {
            val marks = part.joinToString(",") { "?" }
            readableDatabase.rawQuery("SELECT k FROM name_clue WHERE k IN ($marks) GROUP BY k HAVING COUNT(DISTINCT ref) >= 2", part.toTypedArray()).use { c ->
                while (c.moveToNext()) out.add(c.getString(0))
            }
        }
        return out
    }

    /** Every film a name points at, with its year and how sure the name is. */
    fun nameClues(k: String): List<Harvest.NameHit> =
        readableDatabase.rawQuery("SELECT ref, year, sure, rating FROM name_clue WHERE k = ?", arrayOf(k)).use { c ->
            val out = ArrayList<Harvest.NameHit>(c.count)
            while (c.moveToNext()) out.add(Harvest.NameHit(c.getString(0), c.getInt(1), c.getInt(2), c.getInt(3)))
            out
        }

    /** For the measurements: how many films a name points at, and the surest of them. */
    fun nameClueRows(k: String): Pair<Int, Int> =
        readableDatabase.rawQuery("SELECT COUNT(*), COALESCE(MAX(sure), 0) FROM name_clue WHERE k = ?", arrayOf(k)).use { c -> if (c.moveToFirst()) c.getInt(0) to c.getInt(1) else 0 to 0 }

    /** Names that two or more films share. Slow on a big library: for a report asked for by hand only. */
    fun sharedNames(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM (SELECT k FROM name_clue GROUP BY k HAVING COUNT(*) > 1)", null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    /** How many clues the library holds: poster files and names. (The third number is no longer filled.) */
    fun clueCounts(): IntArray {
        val out = IntArray(3)
        readableDatabase.rawQuery("SELECT COUNT(*) FROM poster_clue", null).use { c -> if (c.moveToFirst()) out[0] = c.getInt(0) }
        readableDatabase.rawQuery("SELECT COUNT(*) FROM name_clue", null).use { c -> if (c.moveToFirst()) out[1] = c.getInt(0) }
        // (Names two films share are counted by [sharedNames]: a pass over a million rows, asked for apart.)
        return out
    }

    /** Films of any playlist not read under this version of the harvest yet (they hold the clues the next playlist needs). */
    fun unharvestedRefs(version: Int): List<String> = readableDatabase.rawQuery(
        "SELECT ref FROM works WHERE all_v < ? AND ref LIKE 'tmdb/%' AND ref IN (SELECT ref FROM titles WHERE ref IS NOT NULL)", arrayOf(version.toString()),
    ).use { c -> val out = ArrayList<String>(c.count); while (c.moveToNext()) out.add(c.getString(0)); out }

    /** Films whose everything was read under this version of the harvest. */
    fun harvestedRefs(version: Int): HashSet<String> {
        val set = HashSet<String>()
        readableDatabase.rawQuery("SELECT ref FROM works WHERE all_v >= ?", arrayOf(version.toString())).use { c -> while (c.moveToNext()) set.add(c.getString(0)) }
        return set
    }

    // ---- Version 12: the title page's MDBList answers ----

    fun pageExtras(): List<Pair<String, String>> = readableDatabase.rawQuery("SELECT k, data FROM page_extras", null).use { c ->
        val out = ArrayList<Pair<String, String>>(c.count)
        while (c.moveToNext()) out.add(c.getString(0) to c.getString(1))
        out
    }

    fun putPageExtras(rows: List<Triple<String, String, Long>>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((k, data, at) in rows) db.execSQL("INSERT OR REPLACE INTO page_extras (k, data, at) VALUES (?, ?, ?)", arrayOf<Any>(k, data, at))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun clearPageExtras() { writableDatabase.execSQL("DELETE FROM page_extras") }

    /** Every matched work's TMDB name and year (test builds: how much another playlist could reuse). */
    fun worksByName(): List<Triple<String, String, Int>> = readableDatabase.rawQuery(
        "SELECT ref, name, year FROM works WHERE name IS NOT NULL AND name != '' AND ref LIKE 'tmdb/%'", null,
    ).use { c ->
        val out = ArrayList<Triple<String, String, Int>>(c.count)
        while (c.moveToNext()) out.add(Triple(c.getString(0), c.getString(1), c.getInt(2)))
        out
    }

    /** Every poster file name the library knows for a matched work (works and art), with its work. Test builds. */
    fun posterFiles(): Map<String, String> {
        val out = HashMap<String, String>()
        fun file(u: String?) = u?.substringBefore('?')?.substringAfterLast('/')?.substringBeforeLast('.')?.takeIf { it.length >= 16 }
        readableDatabase.rawQuery("SELECT ref, poster FROM works WHERE poster IS NOT NULL AND ref LIKE 'tmdb/%'", null).use { c -> while (c.moveToNext()) file(c.getString(1))?.let { out.putIfAbsent(it, c.getString(0)) } }
        readableDatabase.rawQuery("SELECT key, poster FROM art WHERE poster IS NOT NULL", null).use { c -> while (c.moveToNext()) file(c.getString(1))?.let { out.putIfAbsent(it, c.getString(0).substringBefore('|')) } }
        return out
    }

    /** Refs already matched in other playlists, by the provider's own title id (same id on two playlists of one provider). */
    fun otherPlaylistsRefs(playlist: String): Set<String> = readableDatabase.rawQuery(
        "SELECT DISTINCT ref FROM titles WHERE pl != ? AND ref LIKE 'tmdb/%'", arrayOf(playlist),
    ).use { c -> val out = HashSet<String>(); while (c.moveToNext()) out.add(c.getString(0)); out }

    // ---- Version 11: stores ----

    fun storeRows(name: String): List<Triple<String, String, String?>> =
        readableDatabase.rawQuery("SELECT k, t, v FROM store WHERE name = ?", arrayOf(name)).use { c ->
            val out = ArrayList<Triple<String, String, String?>>(c.count)
            while (c.moveToNext()) out.add(Triple(c.getString(0), c.getString(1), if (c.isNull(2)) null else c.getString(2)))
            out
        }

    fun storeWrite(name: String, puts: Map<String, Pair<String, String?>>, removes: Set<String>, clear: Boolean) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            if (clear) db.execSQL("DELETE FROM store WHERE name = ?", arrayOf(name))
            for (k in removes) db.execSQL("DELETE FROM store WHERE name = ? AND k = ?", arrayOf(name, k))
            for ((k, tv) in puts) db.execSQL("INSERT OR REPLACE INTO store (name, k, t, v) VALUES (?, ?, ?, ?)", arrayOf<Any?>(name, k, tv.first, tv.second))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun storeMoved(name: String): Boolean = readableDatabase.rawQuery("SELECT 1 FROM meta WHERE k = ?", arrayOf("store_moved:$name")).use { it.moveToFirst() }

    /** A store's old settings file comes into the library: its entries and the "moved" mark, together or not at all. */
    fun storeMoveIn(name: String, puts: Map<String, Pair<String, String?>>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((k, tv) in puts) db.execSQL("INSERT OR REPLACE INTO store (name, k, t, v) VALUES (?, ?, ?, ?)", arrayOf<Any?>(name, k, tv.first, tv.second))
            db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES (?, ?)", arrayOf("store_moved:$name", System.currentTimeMillis().toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Every row of every store (kept across an Undo of the library file: these are the person's own). */
    fun storeAll(): List<Array<String?>> = readableDatabase.rawQuery("SELECT name, k, t, v FROM store", null).use { c ->
        val out = ArrayList<Array<String?>>(c.count)
        while (c.moveToNext()) out.add(arrayOf(c.getString(0), c.getString(1), c.getString(2), if (c.isNull(3)) null else c.getString(3)))
        out
    }

    fun storePutAll(rows: List<Array<String?>>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM store")
            for (r in rows) db.execSQL("INSERT OR REPLACE INTO store (name, k, t, v) VALUES (?, ?, ?, ?)", r)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    // ---- Version 10: the title page's data ----

    /** A series' status as TMDB says it ("Ended", "Canceled", "Returning Series"), from the library; null when not known. */
    fun workStatus(ref: String): String? = runCatching {
        readableDatabase.rawQuery("SELECT status FROM works WHERE ref = ?", arrayOf(ref)).use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull()

    fun extras(ref: String): Pair<String, Long>? = readableDatabase.rawQuery("SELECT data, at FROM extras WHERE ref = ?", arrayOf(ref)).use { c ->
        if (c.moveToFirst()) unpack(c, 0) to c.getLong(1) else null
    }

    /**
     * The title page's data packed (4 Dec, smaller library A): about a quarter of its size. Older rows (and rows
     * that come in from another library or an older backup) are plain text: both read the same.
     */
    internal fun pack(text: String): ByteArray = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(text.toByteArray(Charsets.UTF_8)) } }.toByteArray()

    private fun unpack(c: android.database.Cursor, i: Int): String =
        if (c.getType(i) == android.database.Cursor.FIELD_TYPE_BLOB) java.util.zip.GZIPInputStream(c.getBlob(i).inputStream()).use { it.readBytes().toString(Charsets.UTF_8) }
        else c.getString(i)

    /** Packs the plain rows, a few hundred at a time; once all are packed the library is marked for tidying. Off the screen's thread. */
    fun packExtrasIfDue(): Int {
        val db = writableDatabase
        if (db.rawQuery("SELECT 1 FROM meta WHERE k = 'extras_packed'", null).use { it.moveToFirst() }) return 0
        var total = 0
        while (true) {
            val rows = ArrayList<Pair<String, String>>()
            db.rawQuery("SELECT ref, data FROM extras WHERE typeof(data) = 'text' LIMIT 300", null).use { c -> while (c.moveToNext()) rows.add(c.getString(0) to c.getString(1)) }
            if (rows.isEmpty()) break
            db.beginTransaction()
            try {
                for ((ref, data) in rows) db.execSQL("UPDATE extras SET data = ? WHERE ref = ?", arrayOf<Any>(pack(data), ref))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            total += rows.size
        }
        db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('extras_packed', ?)", arrayOf(System.currentTimeMillis().toString()))
        db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES ('tidy_due', '1')")
        Diag.log("library", "title page data packed: $total rows")
        return total
    }

    /** Saves a work's extras; a series' status and next episode date also go to its row in `works`. */
    fun putExtras(ref: String, data: String, at: Long, status: String?, nextAir: Long?, seasons: Int) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("INSERT OR REPLACE INTO extras (ref, data, at) VALUES (?, ?, ?)", arrayOf<Any>(ref, pack(data), at))
            if (status != null) db.execSQL("UPDATE works SET status = ?, next_air = ?, seasons = CASE WHEN ? > 0 THEN ? ELSE seasons END WHERE ref = ?",
                arrayOf<Any?>(status, nextAir, seasons, seasons, ref))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun seasonEpisodes(ref: String, season: Int): Pair<String, Long>? =
        readableDatabase.rawQuery("SELECT data, at FROM season_episodes WHERE ref = ? AND season = ?", arrayOf(ref, season.toString())).use { c ->
            if (c.moveToFirst()) c.getString(0) to c.getLong(1) else null
        }

    fun putSeasonEpisodes(ref: String, season: Int, data: String, at: Long) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO season_episodes (ref, season, data, at) VALUES (?, ?, ?, ?)", arrayOf<Any>(ref, season, data, at))
    }

    // ---- Version 9: art, picture health ----

    class ArtRow(val backdrop: String?, val logo: String?, val poster: String?, val story: String?, val rules: Int)

    fun art(key: String): ArtRow? = readableDatabase.rawQuery("SELECT backdrop, logo, poster, story, rules FROM art WHERE key = ?", arrayOf(key)).use { c ->
        if (c.moveToFirst()) ArtRow(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getInt(4)) else null
    }

    /** Every art row of the current rules, for the memory copy. */
    fun allArt(rules: Int): Map<String, ArtRow> {
        val out = HashMap<String, ArtRow>()
        readableDatabase.rawQuery("SELECT key, backdrop, logo, poster, story, rules FROM art WHERE rules >= ?", arrayOf(rules.toString())).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = ArtRow(c.getString(1), c.getString(2), c.getString(3), c.getString(4), c.getInt(5))
        }
        return out
    }

    fun putArt(key: String, row: ArtRow) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO art (key, backdrop, logo, poster, story, rules, at) VALUES (?, ?, ?, ?, ?, ?, ?)",
            arrayOf(key, row.backdrop, row.logo, row.poster, row.story, row.rules, System.currentTimeMillis()))
    }

    // (Two plain statements: the TV's Android 10 has no "ON CONFLICT ... DO UPDATE".)
    fun pictureFailed(host: String) {
        val now = System.currentTimeMillis()
        writableDatabase.execSQL("INSERT OR IGNORE INTO picture_health (host) VALUES (?)", arrayOf(host))
        writableDatabase.execSQL("UPDATE picture_health SET fails = fails + 1, last_fail = ? WHERE host = ?", arrayOf(now, host))
    }

    fun pictureOk(host: String) {
        val now = System.currentTimeMillis()
        writableDatabase.execSQL("INSERT OR IGNORE INTO picture_health (host) VALUES (?)", arrayOf(host))
        writableDatabase.execSQL("UPDATE picture_health SET fails = 0, last_ok = ? WHERE host = ?", arrayOf(now, host))
    }

    /** Hosts that failed again and again lately (and not loaded since). */
    fun badHosts(): Set<String> {
        val since = System.currentTimeMillis() - 6 * 3600_000L
        val out = HashSet<String>()
        readableDatabase.rawQuery("SELECT host FROM picture_health WHERE fails >= 5 AND last_fail > ? AND last_fail > last_ok", arrayOf(since.toString())).use { c ->
            while (c.moveToNext()) out.add(c.getString(0))
        }
        return out
    }

    /**
     * A database file put in place by Undo or kept from before may be of version 2: it is brought up
     * to date the next time it is opened, like any update.
     */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion == 2) { addVersion3(db); return }
        if (oldVersion == 3) { addVersion4(db); return }
        if (oldVersion == 4) { addVersion5(db); return }
        if (oldVersion == 5) { addVersion6(db); return }
        if (oldVersion == 6) { addVersion7(db); return }
        if (oldVersion == 7) { addVersion8(db); return }
        if (oldVersion == 8) { addVersion9(db); return }
        if (oldVersion == 9) { addVersion10(db); return }
        if (oldVersion == 10) { addVersion11(db); return }
        if (oldVersion == 11) { addVersion12(db); return }
        if (oldVersion == 12) { addVersion13(db); return }
        if (oldVersion == 13) { addVersion14(db); return }
        if (oldVersion == 14) { addVersion15(db); return }
        if (oldVersion == 15) { addVersion16(db); return }
        if (oldVersion == 16) { addVersion17(db); return }
        if (oldVersion == 17) { addVersion18(db); return }
        if (oldVersion == 18) { addVersion19(db); return }
        // Version 1 (never released; the owner's emulator only) kept one flat row per title: moved over.
        if (oldVersion != 1) return
        create(db)
        db.execSQL(
            "INSERT OR IGNORE INTO works (ref, imdb, rt, at, year, trailer, trailer_ok, award, award_ok, poster, poster_ok) " +
                "SELECT ref, imdb, rt, MAX(at), year, trailer, trailer_ok, award, award_ok, poster, poster_ok FROM ratings WHERE ref IS NOT NULL GROUP BY ref",
        )
        db.execSQL("INSERT OR IGNORE INTO titles (pl, type, id, ref, how, at) SELECT pl, type, id, ref, how, at FROM ratings")
        val old = ArrayList<Pair<String, Detail>>()
        db.rawQuery("SELECT pl, type, id, state, tmdb, imdb, actors, director, genre, year, minutes, src FROM details", null).use { c ->
            while (c.moveToNext()) {
                old.add("${c.getString(0)}:${c.getString(1)}:${c.getString(2)}" to
                    Detail(c.getInt(3), c.getString(4), c.getString(5), c.getString(6), c.getString(7), c.getString(8), c.getInt(9), c.getInt(10), c.getString(11) ?: ""))
            }
        }
        for ((key, d) in old) putDetail(db, key, d)
        db.execSQL("DROP TABLE ratings")
        db.execSQL("DROP TABLE details")
    }

    /** What the fill learns about a title on the way to its scores. */
    class Detail(
        val state: Int,
        val tmdb: String?, val imdb: String?,
        /** Names separated by commas, as the provider gives them. */
        val actors: String?, val director: String?, val genre: String?,
        val year: Int, val minutes: Int,
        /** Where it came from: "provider" or "tmdb". */
        val src: String,
        /** The story in a few lines (TMDB's). */
        val plot: String? = null,
        /** What the story is about, in TMDB's words: "heist", "time travel". */
        val keywords: List<String> = emptyList(),
        /** Season number -> the year it came out. */
        val seasons: Map<Int, Int> = emptyMap(),
        /** TMDB was asked for everything about this work: it is not asked again. */
        val full: Boolean = false,
        /** The language it was made in (TMDB's code: "en", "tr"). */
        val lang: String? = null,
        /** Person's name -> their photo's path at TMDB ("/abc.jpg"). */
        val photos: Map<String, String> = emptyMap(),
        /** The film series it belongs to (TMDB collection id), 0 for none. */
        val coll: Int = 0,
        /** Its name at TMDB. */
        val name: String? = null,
        /** Its name in its own language (TMDB's original title). */
        val orig: String? = null,
    ) {
        companion object {
            const val OK = 0
            /** Asked, and there is no id for this title. */
            const val NO_ID = 1
            /** Its id belongs to a title of another year: left to the title's page. */
            const val BAD_ID = 2
            /**
             * No id from the provider, waiting to be asked from TMDB once more with the library fill's
             * new name rules (fd5, 2026-11-18): not sent to the provider again.
             */
            const val RETRY_TMDB = 3
            /**
             * The provider had no id for it and TMDB is still to be asked by its name. Kept, so the
             * question is not lost when the app closes first. (TV, 2026-11-20: it was only in memory,
             * and 3,757 movies, "Eileen (2023)" and "J. Edgar (2011)" among them, were left as given up.)
             */
            const val TMDB_OWED = 4
            const val ACTOR = 0
            const val DIRECTOR = 1
        }
    }

    private fun parts(key: String): List<String>? = key.split(':', limit = 3).takeIf { it.size == 3 }

    private fun kind(type: String) = if (type == ContentType.MOVIE.name) "movie" else "show"

    // ---- Scores ([Ratings]' entries) ----

    /**
     * The card's poster (6 Dec): the one chosen by the owner's language rule (the `art` row: Turkish, Arabic and English
     * works their own, every other English) before the one saved with the scores. An answer from MDBList carries its
     * own poster, an English one, and saving it replaced the rule's choice (a Turkish series turned English once its
     * card was rested on).
     */
    private val RULE_POSTER = "COALESCE((SELECT 'https://image.tmdb.org/t/p/w342' || a.poster FROM art a WHERE a.key = t.ref AND a.poster LIKE '/%' AND length(a.poster) > 5), w.poster)"

    /** The poster the language rule chose for a work, when the TV knows it. */
    fun rulePoster(ref: String): String? = runCatching { art(ref)?.poster?.let { cardPosterUrl(it) } }.getOrNull()

    /** Every title with an answer, joined with its work: the copy [Ratings] keeps in memory. */
    fun loadRatings(): HashMap<String, Ratings.Entry> {
        val map = HashMap<String, Ratings.Entry>()
        // In pages of a few thousand rows, each from where the last ended (20 Nov): read in one go,
        // two playlists' answers overflow Android's 2 MB read window, and each refill steps through
        // every row again from the start (13 s on the TV for 48,000 titles).
        var after = 0L
        while (true) {
            var last = after
            var n = 0
            readableDatabase.rawQuery(
                "SELECT t.pl, t.type, t.id, t.how, t.at, t.ref, w.imdb, w.rt, w.at, w.year, w.trailer, w.trailer_ok, w.award, w.award_ok, $RULE_POSTER, w.poster_ok, t.rowid " +
                    "FROM titles t LEFT JOIN works w ON w.ref = t.ref WHERE t.rowid > ? AND t.how IS NOT NULL AND t.pl NOT LIKE 'fp:%' ORDER BY t.rowid LIMIT $LOAD_PAGE",
                arrayOf(after.toString()),
            ).use { c -> while (c.moveToNext()) {
                n++
                last = c.getLong(16)
                map["${c.getString(0)}:${c.getString(1)}:${c.getString(2)}"] = entryOf(c)
            } }
            if (n < LOAD_PAGE) break
            after = last
        }
        return map
    }

    /** One title's saved answer, read alone (before all of them are in memory: [Ratings.entry]). */
    fun loadOne(key: String): Ratings.Entry? {
        val p = parts(key) ?: return null
        return readableDatabase.rawQuery(
            "SELECT t.pl, t.type, t.id, t.how, t.at, t.ref, w.imdb, w.rt, w.at, w.year, w.trailer, w.trailer_ok, w.award, w.award_ok, $RULE_POSTER, w.poster_ok " +
                "FROM titles t LEFT JOIN works w ON w.ref = t.ref WHERE t.pl = ? AND t.type = ? AND t.id = ? AND t.how IS NOT NULL",
            arrayOf(p[0], p[1], p[2]),
        ).use { c -> if (c.moveToFirst()) entryOf(c) else null }
    }

    private fun entryOf(c: android.database.Cursor): Ratings.Entry {
        val how = runCatching { Ratings.How.valueOf(c.getString(3)) }.getOrDefault(Ratings.How.NONE)
        val ref = c.getString(5)?.takeIf { !it.startsWith("local/") }
        val shared = ref != null && how != Ratings.How.WRONG && !c.isNull(8)
        return if (!shared) {
            Ratings.Entry(null, null, c.getLong(4), how, ref?.shared())
        } else {
            // The work's own time: one refresh serves every playlist that has this title.
            // Memory (5 Dec): copies of one work, and one title in two playlists, repeat the same
            // score, trailer, award and poster texts: kept once and shared (String.intern).
            Ratings.Entry(
                c.getString(6)?.shared(), if (c.isNull(7)) null else c.getInt(7), if (c.getLong(8) > 0 || c.getLong(4) == 0L) c.getLong(8) else c.getLong(4), how, ref?.shared(),
                c.getString(10)?.shared(), c.getInt(11) != 0, c.getInt(9), c.getString(12)?.shared(), c.getInt(13) != 0, c.getString(14)?.shared(), c.getInt(15) != 0,
            )
        }
    }

    /** Saves (or, for a null entry, forgets the answer of) these titles, a few hundred to a transaction. */
    fun writeRatings(rows: Map<String, Ratings.Entry?>) {
        val db = writableDatabase
        for (chunk in rows.entries.chunked(250)) {
            db.beginTransaction()
            try {
                for ((key, e) in chunk) {
                    val p = parts(key) ?: continue
                    val who = arrayOf(p[0], p[1], p[2])
                    if (e == null) {
                        db.execSQL("UPDATE titles SET how = NULL, at = 0 WHERE pl=? AND type=? AND id=?", who)
                        continue
                    }
                    db.execSQL("INSERT OR IGNORE INTO titles (pl, type, id) VALUES (?, ?, ?)", who)
                    // A title's own work ("local/…") stays its work until a real id is known.
                    db.execSQL(
                        "UPDATE titles SET how = ?, at = ?, ref = CASE WHEN ? IS NOT NULL THEN ? WHEN ref LIKE 'local/%' THEN ref ELSE NULL END WHERE pl=? AND type=? AND id=?",
                        arrayOf<Any?>(e.how.name, e.at, e.ref, e.ref, p[0], p[1], p[2]),
                    )
                    val ref = e.ref ?: continue
                    if (e.how == Ratings.How.WRONG) continue
                    // Named by TMDB, no answer yet: the work's own row (another title may share it) is left alone.
                    if (e.at == 0L && e.imdb == null && e.tomatoes == null) continue
                    db.execSQL("INSERT OR IGNORE INTO works (ref) VALUES (?)", arrayOf(ref))
                    db.update("works", ContentValues().apply {
                        put("imdb", e.imdb); put("rt", e.tomatoes); put("at", e.at)
                        if (e.year > 0) put("year", e.year)
                        put("trailer", e.trailer); put("trailer_ok", if (e.trailerChecked) 1 else 0)
                        put("award", e.award); put("award_ok", if (e.awardChecked) 1 else 0)
                        put("poster", e.poster); put("poster_ok", if (e.posterChecked) 1 else 0)
                    }, "ref = ?", arrayOf(ref))
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    /** Refresh saved scores: every answer counts as old (matches are kept). */
    fun expireRatings() {
        val db = writableDatabase
        db.execSQL("UPDATE works SET at = 0")
        db.execSQL("UPDATE titles SET at = 0 WHERE how IS NOT NULL AND how != 'WRONG'")
    }

    /** A removed playlist: what the library knew of its titles goes (review 10 Dec: it stayed, was read at every start and kept its films from expiring). */
    fun forgetPlaylist(pl: String) {
        writableDatabase.execSQL("DELETE FROM titles WHERE pl = ?", arrayOf(pl))
    }

    /** Remove key: every saved score goes. Which title is which work, and what the provider said about it, stay. */
    fun clearRatings() {
        val db = writableDatabase
        db.execSQL("UPDATE works SET imdb = NULL, rt = NULL, at = 0, trailer = NULL, trailer_ok = 0, award = NULL, award_ok = 0, poster = NULL, poster_ok = 0")
        // The owner's own answers stay (review 10 Dec: "wrong title" marks and hand-picked matches were wiped too).
        db.execSQL("UPDATE titles SET how = NULL, at = 0 WHERE how IS NULL OR how NOT IN ('WRONG', 'CHOSEN')")
    }

    // ---- Details (ids, cast, director, genre, year, length) ----

    fun putDetail(key: String, d: Detail) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            putDetail(db, key, d)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun putDetail(db: SQLiteDatabase, key: String, d: Detail) {
        val p = parts(key) ?: return
        val real = d.tmdb?.let { "tmdb/${kind(p[1])}/$it" } ?: d.imdb?.let { "imdb/${kind(p[1])}/$it" }
        val hasMore = !d.actors.isNullOrBlank() || !d.director.isNullOrBlank() || !d.genre.isNullOrBlank() || d.year > 0 || d.minutes > 0
        val ref = if (d.state == Detail.BAD_ID) null else real ?: if (hasMore) "local/${p[0]}/${p[1]}/${p[2]}" else null
        db.execSQL("INSERT OR IGNORE INTO titles (pl, type, id) VALUES (?, ?, ?)", arrayOf(p[0], p[1], p[2]))
        // A work already chosen for this title (a name match) is kept.
        db.execSQL(
            // An answer with nothing in it never erases the provider's details kept before (its running time:
            // library session, 25 Nov: 2,738 titles had lost theirs to a later empty answer).
            "UPDATE titles SET state = ?, seen = 1, ref = CASE WHEN ? = 2 THEN NULL WHEN ref IS NULL THEN ? WHEN ref LIKE 'local/%' THEN COALESCE(?, ref) ELSE ref END WHERE pl=? AND type=? AND id=?",
            arrayOf<Any?>(d.state, d.state, ref, ref, p[0], p[1], p[2]),
        )
        if (ref == null) return
        putWork(db, ref, d)
    }

    /** What is known about a work itself (TMDB's answer for a title whose id was already known). */
    fun putWorkDetail(ref: String, d: Detail) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            putWork(db, ref, d)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Works TMDB has been asked everything about. */
    fun fullRefs(): HashSet<String> {
        val set = HashSet<String>()
        // Completed before the original language was kept (version 3): asked once more, for it.
        // Movies completed before the film series was kept (version 6): asked once more, for it.
        // (And read under today's harvest: a film read before it is asked once more, for its pictures, trailers and clues.)
        readableDatabase.rawQuery("SELECT ref FROM works WHERE full = 1 AND lang IS NOT NULL AND name IS NOT NULL AND (coll IS NOT NULL OR ref NOT LIKE 'tmdb/movie/%') AND (all_v >= ${Harvest.VERSION} OR ref NOT LIKE 'tmdb/%')", null).use { c -> while (c.moveToNext()) set.add(c.getString(0)) }
        return set
    }

    private fun putWork(db: SQLiteDatabase, ref: String, d: Detail) {
        db.execSQL("INSERT OR IGNORE INTO works (ref) VALUES (?)", arrayOf(ref))
        if (!d.plot.isNullOrBlank()) db.execSQL("UPDATE works SET plot = ? WHERE ref = ? AND (plot IS NULL OR plot = '')", arrayOf(d.plot.take(1200), ref))
        for (word in d.keywords.map { it.trim().lowercase() }.filter { it.length in 2..60 }.distinct().take(25)) {
            db.execSQL("INSERT OR IGNORE INTO keywords (name) VALUES (?)", arrayOf(word))
            db.execSQL("INSERT OR IGNORE INTO work_keywords (ref, kid) SELECT ?, kid FROM keywords WHERE name = ?", arrayOf(ref, word))
        }
        for ((season, year) in d.seasons) if (season in 0..200 && year in 1900..2100) {
            db.execSQL("INSERT OR REPLACE INTO work_seasons (ref, season, year) VALUES (?, ?, ?)", arrayOf<Any>(ref, season, year))
        }
        if (d.full) db.execSQL("UPDATE works SET full = 1, coll = ?, name = ?, orig = ? WHERE ref = ?", arrayOf<Any>(d.coll, d.name?.take(200) ?: "", d.orig?.take(200) ?: "", ref))
        if (!d.lang.isNullOrBlank()) db.execSQL("UPDATE works SET lang = ? WHERE ref = ?", arrayOf(d.lang.take(8), ref))
        // Asked, and TMDB said no language: "" (not NULL), so it is not asked again.
        else if (d.full) db.execSQL("UPDATE works SET lang = '' WHERE ref = ? AND lang IS NULL", arrayOf(ref))
        for ((name, path) in d.photos) if (path.startsWith("/") && path.length < 80) {
            db.execSQL("UPDATE people SET photo = ? WHERE name = ? AND (photo IS NULL OR photo = '')", arrayOf(path, name))
        }
        if (d.year > 0) db.execSQL("UPDATE works SET year = ? WHERE ref = ? AND year = 0", arrayOf<Any>(d.year, ref))
        if (d.minutes > 0) db.execSQL("UPDATE works SET minutes = ? WHERE ref = ? AND minutes = 0", arrayOf<Any>(d.minutes, ref))
        for ((names, role) in listOf(d.actors to Detail.ACTOR, d.director to Detail.DIRECTOR)) {
            for (name in split(names).take(12)) {
                db.execSQL("INSERT OR IGNORE INTO people (name) VALUES (?)", arrayOf(name))
                db.execSQL("INSERT OR IGNORE INTO work_people (ref, pid, role) SELECT ?, pid, ? FROM people WHERE name = ?", arrayOf<Any>(ref, role, name))
            }
        }
        for (name in split(d.genre?.replace('/', ',')).take(8)) {
            db.execSQL("INSERT OR IGNORE INTO genres (name) VALUES (?)", arrayOf(name))
            db.execSQL("INSERT OR IGNORE INTO work_genres (ref, gid) SELECT ?, gid FROM genres WHERE name = ?", arrayOf(ref, name))
        }
    }

    /**
     * For the Movies and Series filter: every title of [playlist] that knows its work, "TYPE:id" ->
     * year, length, scores, award and genres. A match marked wrong keeps nothing of that work.
     */
    fun filterFacts(playlist: String): Map<String, TitleFilter.Fact> {
        val db = readableDatabase
        val genres = HashMap<String, ArrayList<String>>()
        db.rawQuery("SELECT wg.ref, g.name FROM work_genres wg JOIN genres g ON g.gid = wg.gid", null).use { c ->
            while (c.moveToNext()) genres.getOrPut(c.getString(0)) { ArrayList() }.add(c.getString(1))
        }
        val norm = HashMap<String, List<String>>()
        val lists = HashMap<List<String>, List<String>>()
        val map = HashMap<String, TitleFilter.Fact>()
        db.rawQuery(
            "SELECT t.type, t.id, t.ref, w.year, w.minutes, w.imdb, w.rt, w.award FROM titles t JOIN works w ON w.ref = t.ref " +
                "WHERE t.pl = ? AND (t.how IS NULL OR t.how != 'WRONG')", arrayOf(playlist),
        ).use { c ->
            while (c.moveToNext()) {
                val ref = c.getString(2).shared()
                // Memory (5 Dec): thousands of works share the same few genre lines: one list for each.
                val g = norm.getOrPut(ref) { TitleFilter.normaliseGenres(genres[ref].orEmpty()).map { it.shared() }.let { l -> lists.getOrPut(l) { l } } }
                map["${c.getString(0)}:${c.getString(1)}"] = TitleFilter.Fact(
                    c.getInt(3), c.getInt(4), c.getString(5)?.toFloatOrNull() ?: Float.NaN,
                    if (c.isNull(6)) -1 else c.getInt(6), c.getString(7)?.takeIf { it.isNotBlank() }?.shared(), g, ref,
                )
            }
        }
        return map
    }

    /** A series' season years, from its work (season 0, the extras, has none). */
    fun seasonYears(key: String): Map<Int, Int> {
        val ref = refAny(key) ?: return emptyMap()
        val map = HashMap<Int, Int>()
        readableDatabase.rawQuery("SELECT season, year FROM work_seasons WHERE ref = ? AND season > 0", arrayOf(ref)).use { c ->
            while (c.moveToNext()) map[c.getInt(0)] = c.getInt(1)
        }
        return map
    }

    // ---- How sure a match is, and the owner's own choice (package 2, item 5) ----

    /** TMDB matched this title by its own poster: sure. */
    /**
     * Titles matched on their name alone, or by their name and their category's year ("likely"):
     * `sure` = -1 until the provider's own film number has confirmed or corrected them.
     */
    fun markLikely(playlist: String, rows: List<Pair<String, String>>) {
        if (rows.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((type, id) in rows) db.execSQL("UPDATE titles SET sure = -1 WHERE pl=? AND type=? AND id=? AND sure = 0", arrayOf(playlist, type, id))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** The ids of [type] still to be checked ([markLikely]). */
    fun likelyIds(playlist: String, type: ContentType): HashSet<String> {
        val set = HashSet<String>()
        readableDatabase.rawQuery("SELECT id FROM titles WHERE pl=? AND type=? AND sure = -1", arrayOf(playlist, type.name)).use { c -> while (c.moveToNext()) set.add(c.getString(0)) }
        return set
    }

    /** Checked, and the provider had nothing to say: it stays as it is, and is not asked again. */
    fun markChecked(key: String) {
        val p = parts(key) ?: return
        writableDatabase.execSQL("UPDATE titles SET sure = 0 WHERE pl=? AND type=? AND id=? AND sure = -1", arrayOf(p[0], p[1], p[2]))
    }

    fun markSure(key: String) {
        val p = parts(key) ?: return
        writableDatabase.execSQL("UPDATE titles SET sure = 1 WHERE pl=? AND type=? AND id=?", arrayOf(p[0], p[1], p[2]))
    }

    fun isSure(key: String): Boolean {
        val p = parts(key) ?: return false
        return readableDatabase.rawQuery("SELECT sure FROM titles WHERE pl=? AND type=? AND id=?", arrayOf(p[0], p[1], p[2])).use { c -> c.moveToFirst() && c.getInt(0) == 1 }
    }

    /** The owner chose which work this title is: it replaces the match (the first match is kept to choose again). */
    fun chooseRef(key: String, ref: String) {
        val p = parts(key) ?: return
        val db = writableDatabase
        db.execSQL("INSERT OR IGNORE INTO titles (pl, type, id) VALUES (?, ?, ?)", arrayOf(p[0], p[1], p[2]))
        db.execSQL("UPDATE titles SET orig_ref = ref WHERE pl=? AND type=? AND id=? AND orig_ref IS NULL AND ref IS NOT NULL AND ref NOT LIKE 'local/%'", arrayOf(p[0], p[1], p[2]))
        db.execSQL("UPDATE titles SET ref = ?, state = 0, sure = 1 WHERE pl=? AND type=? AND id=?", arrayOf(ref, p[0], p[1], p[2]))
        db.execSQL("INSERT OR IGNORE INTO works (ref) VALUES (?)", arrayOf(ref))
    }

    /** The match this title had before the owner chose another, or null. */
    fun origRef(key: String): String? {
        val p = parts(key) ?: return null
        return readableDatabase.rawQuery("SELECT orig_ref FROM titles WHERE pl=? AND type=? AND id=?", arrayOf(p[0], p[1], p[2])).use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }

    // ---- People (package 2, item 3) ----

    /** A person on a title: name, 0 actor / 1 director, photo path (or null). */
    class Person(val name: String, val role: Int, val photo: String?)

    /** The cast and directors saved for a title's work, in their saved order. */
    fun peopleOf(key: String): List<Person> {
        val ref = refAny(key) ?: return emptyList()
        val list = ArrayList<Person>()
        readableDatabase.rawQuery(
            "SELECT p.name, wp.role, p.photo FROM work_people wp JOIN people p ON p.pid = wp.pid WHERE wp.ref = ? ORDER BY wp.rowid", arrayOf(ref),
        ).use { c -> while (c.moveToNext()) list.add(Person(c.getString(0), c.getInt(1), c.getString(2)?.takeIf { it.isNotBlank() })) }
        return list
    }

    private fun refAny(key: String): String? {
        val p = parts(key) ?: return null
        return readableDatabase.rawQuery("SELECT ref FROM titles WHERE pl=? AND type=? AND id=? AND state != ${Detail.BAD_ID}", arrayOf(p[0], p[1], p[2])).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    /** How many different titles of [playlist] each of [names] is in. */
    /**
     * How many titles of [playlist] each of [names] is in: the titles' own cast lists, plus the
     * person's film list from TMDB matched to the notebook's titles and to [listRefs] (the
     * provider's own TMDB ids, "tmdb/movie/603", for titles the notebook hasn't reached yet).
     */
    fun titleCounts(playlist: String, names: Collection<String>, listRefs: Set<String> = emptySet()): Map<String, Int> {
        if (names.isEmpty()) return emptyMap()
        val refs = HashMap<String, HashSet<String>>()
        for (chunk in names.distinct().chunked(50)) {
            val marks = chunk.joinToString(",") { "?" }
            readableDatabase.rawQuery(
                "SELECT p.name, t.ref FROM people p JOIN work_people wp ON wp.pid = p.pid JOIN titles t ON t.ref = wp.ref " +
                    "WHERE t.pl = ? AND p.name IN ($marks) AND (t.how IS NULL OR t.how != 'WRONG')", arrayOf(playlist) + chunk.toTypedArray(),
            ).use { c -> while (c.moveToNext()) refs.getOrPut(c.getString(0)) { HashSet() }.add(c.getString(1)) }
            readableDatabase.rawQuery(
                "SELECT pw.name, t.ref FROM person_works pw JOIN titles t ON t.ref = pw.ref " +
                    "WHERE t.pl = ? AND pw.name IN ($marks) AND (t.how IS NULL OR t.how != 'WRONG')", arrayOf(playlist) + chunk.toTypedArray(),
            ).use { c -> while (c.moveToNext()) refs.getOrPut(c.getString(0)) { HashSet() }.add(c.getString(1)) }
        }
        if (listRefs.isNotEmpty()) for ((name, works) in personWorks(names)) {
            for (ref in works.keys) if (ref in listRefs) refs.getOrPut(name) { HashSet() }.add(ref)
        }
        return refs.mapValues { it.value.size }
    }

    /** One person: their photo, whether they act and/or direct, and every title of [playlist] they are in ("TYPE", id). */
    /** [films]: the person's film list from TMDB (ref to role), to match titles the notebook hasn't reached. */
    class PersonTitles(val photo: String?, val acts: Boolean, val directs: Boolean, val titles: List<Pair<String, String>>, val films: Map<String, Int> = emptyMap())

    fun personTitles(playlist: String, name: String): PersonTitles {
        val db = readableDatabase
        var photo: String? = null
        db.rawQuery("SELECT photo FROM people WHERE name = ?", arrayOf(name)).use { c -> if (c.moveToFirst()) photo = c.getString(0)?.takeIf { it.isNotBlank() } }
        if (photo == null) db.rawQuery("SELECT photo FROM person_asked WHERE name = ?", arrayOf(name)).use { c -> if (c.moveToFirst()) photo = c.getString(0)?.takeIf { it.isNotBlank() } }
        var acts = false; var directs = false
        val titles = ArrayList<Pair<String, String>>()
        for (sql in listOf(
            "SELECT t.type, t.id, wp.role FROM people p JOIN work_people wp ON wp.pid = p.pid JOIN titles t ON t.ref = wp.ref WHERE p.name = ? AND t.pl = ?",
            "SELECT t.type, t.id, pw.role FROM person_works pw JOIN titles t ON t.ref = pw.ref WHERE pw.name = ? AND t.pl = ?",
        )) db.rawQuery("$sql AND (t.how IS NULL OR t.how != 'WRONG')", arrayOf(name, playlist)).use { c ->
            while (c.moveToNext()) {
                titles.add(c.getString(0) to c.getString(1))
                if (c.getInt(2) == Detail.DIRECTOR) directs = true else acts = true
            }
        }
        return PersonTitles(photo, acts, directs, titles.distinct(), personWorks(listOf(name))[name].orEmpty())
    }

    /** A person found by Search: their name, how many titles of the playlist, photo, whether they act and/or direct. */
    class FoundPerson(val name: String, val titles: Int, val photo: String?, val acts: Boolean, val directs: Boolean)

    /** People whose name has a word starting with [query], with how many titles of [playlist] they are in. Most titles first. */
    fun searchPeople(playlist: String, query: String, limit: Int): List<FoundPerson> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        // The word index first: every typed word starts a word of the name, in any order (the same rule as titles).
        val words = TextRules.query(q).words.filter { it.isNotBlank() }
        if (words.isNotEmpty()) runCatching {
            val match = words.joinToString(" ") { it.replace("\"", "") + "*" }
            val found = ArrayList<FoundPerson>()
            readableDatabase.rawQuery(
                "SELECT p.name, COUNT(DISTINCT t.ref) n, p.photo, MIN(wp.role), MAX(wp.role) FROM people_fts f CROSS JOIN people p ON p.pid = f.docid " +
                    "CROSS JOIN work_people wp ON wp.pid = p.pid CROSS JOIN titles t ON t.ref = wp.ref " +
                    "WHERE people_fts MATCH ? AND t.pl = ? GROUP BY p.name ORDER BY n DESC, p.name LIMIT ?",
                arrayOf(match, playlist, limit.toString()),
            ).use { c ->
                while (c.moveToNext()) found.add(FoundPerson(c.getString(0), c.getInt(1), c.getString(2)?.takeIf { it.isNotBlank() },
                    c.getInt(3) == Detail.ACTOR, c.getInt(4) == Detail.DIRECTOR))
            }
            // Only when the index is filled (else the old way below).
            if (found.isNotEmpty() || peopleIndexed) return found
        }
        val list = ArrayList<FoundPerson>()
        readableDatabase.rawQuery(
            // The people whose names match come first, then their works, then this playlist's titles (CROSS JOIN keeps
            // that order in SQLite). The TV gate of 27 Nov measured 2.7 s a search when SQLite started from every title
            // of the playlist instead.
            "SELECT p.name, COUNT(DISTINCT t.ref) n, p.photo, MIN(wp.role), MAX(wp.role) FROM people p CROSS JOIN work_people wp ON wp.pid = p.pid CROSS JOIN titles t ON t.ref = wp.ref " +
                "WHERE (p.name LIKE ? OR p.name LIKE ?) AND t.pl = ? GROUP BY p.name ORDER BY n DESC, p.name LIMIT ?",
            arrayOf("$q%", "% $q%", playlist, limit.toString()),
        ).use { c ->
            while (c.moveToNext()) list.add(FoundPerson(c.getString(0), c.getInt(1), c.getString(2)?.takeIf { it.isNotBlank() },
                c.getInt(3) == Detail.ACTOR, c.getInt(4) == Detail.DIRECTOR))
        }
        return list
    }

    /** Picture heights copies showed when they played, "TYPE:id" -> height, for [playlist]. */
    fun learnedHeights(playlist: String): Map<String, Int> {
        val map = HashMap<String, Int>()
        readableDatabase.rawQuery("SELECT type, id, height FROM titles WHERE pl = ? AND height > 0", arrayOf(playlist)).use { c ->
            while (c.moveToNext()) map["${c.getString(0)}:${c.getString(1)}"] = c.getInt(2)
        }
        return map
    }

    /** Learned heights that are not a picture class (640, 800, 536…: a wide film saved by its height alone) are forgotten. */
    fun forgetOddHeights(): Int {
        val db = writableDatabase
        val odd = "height > 1 AND height NOT IN (2160, 1440, 1080, 720, 576, 480, 360, 240)"
        val n = android.database.DatabaseUtils.longForQuery(db, "SELECT COUNT(*) FROM titles WHERE $odd", null).toInt()
        if (n > 0) db.execSQL("UPDATE titles SET height = 0 WHERE $odd")
        Diag.log("data", "learned heights: $n odd ones forgotten (wide films saved by height alone)")
        return n
    }

    /** The player saw this copy's real picture height. */
    fun saveHeight(key: String, height: Int) {
        val p = parts(key) ?: return
        val db = writableDatabase
        db.execSQL("INSERT OR IGNORE INTO titles (pl, type, id) VALUES (?, ?, ?)", arrayOf(p[0], p[1], p[2]))
        db.execSQL("UPDATE titles SET height = ? WHERE pl = ? AND type = ? AND id = ?", arrayOf<Any>(height, p[0], p[1], p[2]))
    }

    /** For the Movies and Series page: each work's original language (TMDB's code) and film series (0: none). */
    fun langAndSeries(): Map<String, Pair<String?, Int>> {
        val out = HashMap<String, Pair<String?, Int>>()
        readableDatabase.rawQuery("SELECT ref, lang, coll FROM works WHERE lang IS NOT NULL OR coll > 0", null).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = (if (c.isNull(1)) null else c.getString(1)) to (if (c.isNull(2)) 0 else c.getInt(2))
        }
        return out
    }

    /** The language a work was made in (TMDB's code), or null. */
    fun originalLanguage(ref: String): String? =
        readableDatabase.rawQuery("SELECT lang FROM works WHERE ref = ?", arrayOf(ref)).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    /** What is saved about one title, for its page: shown at once, before the provider answers. */
    class Saved(val year: Int, val minutes: Int, val genres: String?, val director: String?, val cast: String?, val plot: String?)

    fun saved(key: String): Saved? {
        val p = parts(key) ?: return null
        val db = readableDatabase
        val ref = db.rawQuery("SELECT ref FROM titles WHERE pl=? AND type=? AND id=? AND state != ${Detail.BAD_ID}", arrayOf(p[0], p[1], p[2])).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: return null
        return savedWork(ref)
    }

    /**
     * What is saved about one work by its reference ("tmdb/show/84773"), also for a title the
     * playlist does not have (its page, opened from Top 10).
     */
    fun savedWork(ref: String): Saved? {
        val db = readableDatabase
        var year = 0
        var minutes = 0
        var plot: String? = null
        db.rawQuery("SELECT year, minutes, plot FROM works WHERE ref = ?", arrayOf(ref)).use { c ->
            if (c.moveToFirst()) { year = c.getInt(0); minutes = c.getInt(1); plot = c.getString(2)?.takeIf { it.isNotBlank() } }
        }
        fun names(sql: String): String? {
            val list = ArrayList<String>()
            db.rawQuery(sql, arrayOf(ref)).use { c -> while (c.moveToNext()) list.add(c.getString(0)) }
            return list.takeIf { it.isNotEmpty() }?.joinToString(", ")
        }
        // In the order they were saved: the provider and TMDB both list the main names first.
        val genres = names("SELECT g.name FROM work_genres w JOIN genres g ON g.gid = w.gid WHERE w.ref = ? ORDER BY w.rowid")
        val director = names("SELECT p.name FROM work_people w JOIN people p ON p.pid = w.pid WHERE w.ref = ? AND w.role = ${Detail.DIRECTOR} ORDER BY w.rowid")
        val cast = names("SELECT p.name FROM work_people w JOIN people p ON p.pid = w.pid WHERE w.ref = ? AND w.role = ${Detail.ACTOR} ORDER BY w.rowid")
        if (year == 0 && minutes == 0 && genres == null && director == null && cast == null && plot == null) return null
        return Saved(year, minutes, genres, director, cast, plot)
    }

    /** A work's IMDb score and critics score as saved (MDBList's), each null when not known. */
    fun workScores(ref: String): Pair<String?, Int?> = readableDatabase.rawQuery("SELECT imdb, rt FROM works WHERE ref = ?", arrayOf(ref))
        .use { c -> if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() && it != "null" } to (if (c.isNull(1)) null else c.getInt(1).takeIf { it > 0 }) else null to null }

    private fun split(names: String?): List<String> =
        names?.split(',')?.map { it.trim() }?.filter { it.length in 2..80 }?.distinct() ?: emptyList()

    /** One playlist's titles already asked about: id -> (state, its MDBList reference or null). For the fill's queue. */
    fun detailIds(playlist: String, type: ContentType): HashMap<String, Pair<Int, String?>> {
        val map = HashMap<String, Pair<Int, String?>>()
        readableDatabase.rawQuery("SELECT id, state, ref FROM titles WHERE pl=? AND type=? AND (seen = 1 OR state != 0)", arrayOf(playlist, type.name)).use { c ->
            while (c.moveToNext()) map[c.getString(0)] = c.getInt(1) to c.getString(2)?.takeIf { !it.startsWith("local/") }
        }
        return map
    }

    /** The MDBList reference already known for a title (from the fill, a restore, TMDB), or null. */
    fun refOf(key: String): String? {
        val p = parts(key) ?: return null
        readableDatabase.rawQuery("SELECT ref FROM titles WHERE pl=? AND type=? AND id=? AND state != ${Detail.BAD_ID}", arrayOf(p[0], p[1], p[2])).use { c ->
            return if (c.moveToFirst()) c.getString(0)?.takeIf { !it.startsWith("local/") } else null
        }
    }

    /** A title's saved id as the screens use it (not one marked wrong), read alone: one quick look. */
    fun refShown(key: String): String? {
        val p = parts(key) ?: return null
        readableDatabase.rawQuery("SELECT ref FROM titles WHERE pl=? AND type=? AND id=? AND state != ${Detail.BAD_ID} AND (how IS NULL OR how != 'WRONG')", arrayOf(p[0], p[1], p[2])).use { c ->
            return if (c.moveToFirst()) c.getString(0)?.takeIf { !it.startsWith("local/") } else null
        }
    }

    /** The id this title carried belongs to another title: never used for it again. */
    fun markBadId(key: String) {
        val p = parts(key) ?: return
        val db = writableDatabase
        db.execSQL("INSERT OR IGNORE INTO titles (pl, type, id) VALUES (?, ?, ?)", arrayOf(p[0], p[1], p[2]))
        db.execSQL("UPDATE titles SET state = ${Detail.BAD_ID}, seen = 1, ref = NULL WHERE pl=? AND type=? AND id=?", arrayOf(p[0], p[1], p[2]))
    }

    /**
     * The library fill's name rules changed (fd5): every title with no id is asked from TMDB once
     * more (never from the provider again). Returns how many.
     */
    fun retryWithNewRules(): Int {
        val db = writableDatabase
        db.execSQL("UPDATE titles SET state = ${Detail.RETRY_TMDB} WHERE state = ${Detail.NO_ID} AND (ref IS NULL OR ref LIKE 'local/%')")
        db.rawQuery("SELECT changes()", null).use { c -> return if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    /** A TMDB key was added: titles the provider had no id for are asked about again. */
    fun retryNoId() {
        writableDatabase.execSQL("UPDATE titles SET seen = 0, state = 0 WHERE state IN (${Detail.NO_ID}, ${Detail.TMDB_OWED}) AND (ref IS NULL OR ref LIKE 'local/%')")
    }

    /** The titles left as given up are asked from TMDB by their names once more (not from the provider again). */
    fun oweTmdbByName(): Int {
        val db = writableDatabase
        db.execSQL("UPDATE titles SET state = ${Detail.TMDB_OWED} WHERE state = ${Detail.NO_ID} AND (ref IS NULL OR ref LIKE 'local/%')")
        db.rawQuery("SELECT changes()", null).use { c -> return if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    /** Counts for checks and Settings: titles, works, people, genres. */
    fun counts(): IntArray {
        val out = IntArray(4)
        listOf("titles", "works", "people", "genres").forEachIndexed { i, t ->
            readableDatabase.rawQuery("SELECT COUNT(*) FROM $t", null).use { c -> if (c.moveToFirst()) out[i] = c.getInt(0) }
        }
        return out
    }
}
