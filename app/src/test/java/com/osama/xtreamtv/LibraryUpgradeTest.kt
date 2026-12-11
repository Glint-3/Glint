package com.osama.xtreamtv

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * The jump every user makes: a library as 2.5.2 left it (version 8) opened by today's app.
 * (2026-11-20: the format changed seven times between 2.5.2 and 3.0, three of them in one day, and
 * each step had only been tried from the one before.) A version 8 library is built with the very
 * statements 2.5.2 used (copied from the `main` branch), filled with made-up titles, and opened:
 * nothing 2.5.2 saved may change, everything newer must be there, a second opening must change
 * nothing, and an upgraded library must have the same tables and columns as a new one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class LibraryUpgradeTest {

    private lateinit var context: Context

    /** The library of 2.5.2, statement by statement (RatingsDb on `main`: create, versions 3 to 8, and what it made on opening). */
    private val version8 = listOf(
        "CREATE TABLE titles (pl TEXT NOT NULL, type TEXT NOT NULL, id TEXT NOT NULL, ref TEXT, how TEXT, at INTEGER NOT NULL DEFAULT 0, state INTEGER NOT NULL DEFAULT 0, seen INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (pl, type, id))",
        "CREATE INDEX titles_ref ON titles (ref)",
        "CREATE TABLE works (ref TEXT PRIMARY KEY, imdb TEXT, rt INTEGER, at INTEGER NOT NULL DEFAULT 0, year INTEGER NOT NULL DEFAULT 0, minutes INTEGER NOT NULL DEFAULT 0, trailer TEXT, trailer_ok INTEGER NOT NULL DEFAULT 0, award TEXT, award_ok INTEGER NOT NULL DEFAULT 0, poster TEXT, poster_ok INTEGER NOT NULL DEFAULT 0)",
        "CREATE TABLE people (pid INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)",
        "CREATE TABLE work_people (ref TEXT NOT NULL, pid INTEGER NOT NULL, role INTEGER NOT NULL, PRIMARY KEY (ref, pid, role))",
        "CREATE INDEX work_people_pid ON work_people (pid)",
        "CREATE TABLE genres (gid INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)",
        "CREATE TABLE work_genres (ref TEXT NOT NULL, gid INTEGER NOT NULL, PRIMARY KEY (ref, gid))",
        "CREATE INDEX work_genres_gid ON work_genres (gid)",
        "CREATE TABLE playlists (pl TEXT PRIMARY KEY, fp TEXT)",
        // 3
        "ALTER TABLE works ADD COLUMN plot TEXT",
        "ALTER TABLE works ADD COLUMN full INTEGER NOT NULL DEFAULT 0",
        "CREATE TABLE IF NOT EXISTS keywords (kid INTEGER PRIMARY KEY, name TEXT NOT NULL UNIQUE)",
        "CREATE TABLE IF NOT EXISTS work_keywords (ref TEXT NOT NULL, kid INTEGER NOT NULL, PRIMARY KEY (ref, kid))",
        "CREATE INDEX IF NOT EXISTS work_keywords_kid ON work_keywords (kid)",
        "CREATE TABLE IF NOT EXISTS work_seasons (ref TEXT NOT NULL, season INTEGER NOT NULL, year INTEGER NOT NULL, PRIMARY KEY (ref, season))",
        // 4
        "ALTER TABLE works ADD COLUMN lang TEXT",
        "ALTER TABLE titles ADD COLUMN height INTEGER NOT NULL DEFAULT 0",
        // 5
        "ALTER TABLE people ADD COLUMN photo TEXT",
        // 6
        "ALTER TABLE titles ADD COLUMN sure INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE titles ADD COLUMN orig_ref TEXT",
        // 7
        "ALTER TABLE works ADD COLUMN coll INTEGER",
        // 8
        "ALTER TABLE works ADD COLUMN name TEXT",
        // made on opening
        "CREATE TABLE IF NOT EXISTS person_works (name TEXT NOT NULL, ref TEXT NOT NULL, role INTEGER NOT NULL, PRIMARY KEY (name, ref, role))",
        "CREATE INDEX IF NOT EXISTS person_works_ref ON person_works (ref)",
        "CREATE TABLE IF NOT EXISTS person_asked (name TEXT PRIMARY KEY, at INTEGER NOT NULL, photo TEXT)",
    )

    private val oldTables = listOf("titles", "works", "people", "work_people", "genres", "work_genres", "playlists", "keywords", "work_keywords", "work_seasons", "person_works", "person_asked")

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        val file = context.getDatabasePath("titles.db")
        file.parentFile?.mkdirs()
        for (f in listOf(file, File(file.path + "-journal"), File(file.path + "-wal"), File(file.path + "-shm"))) f.delete()
        context.filesDir.listFiles()?.filter { it.name.startsWith("titles-before-v") }?.forEach { it.delete() }
    }

    /** A 2.5.2 library with two playlists, 240 titles (matched, not matched, a wrong id), their films, people, genres, keywords and seasons. */
    private fun makeVersion8(): File {
        val file = context.getDatabasePath("titles.db")
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        db.beginTransaction()
        for (sql in version8) db.execSQL(sql)
        db.execSQL("INSERT INTO playlists (pl, fp) VALUES ('p1', 'fp:aaaa'), ('p2', 'fp:bbbb')")
        for (g in 1..6) db.execSQL("INSERT INTO genres (gid, name) VALUES (?, ?)", arrayOf<Any>(g, "Genre $g"))
        for (k in 1..20) db.execSQL("INSERT INTO keywords (kid, name) VALUES (?, ?)", arrayOf<Any>(k, "keyword $k"))
        for (p in 1..40) db.execSQL("INSERT INTO people (pid, name, photo) VALUES (?, ?, ?)", arrayOf<Any?>(p, "Person $p", if (p % 3 == 0) "/photo$p.jpg" else null))
        for (i in 1..120) {
            val movie = i % 3 != 0
            val ref = if (movie) "tmdb/movie/$i" else "tmdb/show/$i"
            db.execSQL(
                "INSERT INTO works (ref, imdb, rt, at, year, minutes, trailer, trailer_ok, award, award_ok, poster, poster_ok, plot, full, lang, coll, name) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(ref, "tt%07d".format(i), 40 + i % 60, 1_700_000_000_000L + i, 1980 + i % 45, 80 + i % 70, if (i % 4 == 0) "trailer$i" else null, i % 2,
                    if (i % 10 == 0) "Award $i" else null, i % 2, "/poster$i.jpg", 1, "The story of title $i.", i % 2, if (i % 5 == 0) "ar" else "en", if (i % 7 == 0) i else null, "Made-up Title $i"),
            )
            db.execSQL("INSERT INTO work_people (ref, pid, role) VALUES (?, ?, 0), (?, ?, 1)", arrayOf<Any>(ref, 1 + i % 40, ref, 1 + (i * 7) % 40))
            db.execSQL("INSERT INTO work_genres (ref, gid) VALUES (?, ?)", arrayOf<Any>(ref, 1 + i % 6))
            db.execSQL("INSERT INTO work_keywords (ref, kid) VALUES (?, ?)", arrayOf<Any>(ref, 1 + i % 20))
            if (!movie) for (s in 1..3) db.execSQL("INSERT INTO work_seasons (ref, season, year) VALUES (?, ?, ?)", arrayOf<Any>(ref, s, 2000 + s + i % 20))
        }
        for (pl in listOf("p1", "p2")) for (i in 1..120) {
            val movie = i % 3 != 0
            val ref = when {
                i % 11 == 0 -> null                                     // not matched
                i % 13 == 0 -> "local/$pl/${if (movie) "MOVIE" else "SERIES"}/$i"   // the provider's own details, no film number
                else -> if (movie) "tmdb/movie/$i" else "tmdb/show/$i"
            }
            db.execSQL(
                "INSERT INTO titles (pl, type, id, ref, how, at, state, seen, height, sure, orig_ref) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(pl, if (movie) "MOVIE" else "SERIES", (1000 + i).toString(), ref, if (ref == null) "NONE" else if (i % 4 == 0) "TMDB" else "ID", 1_700_000_000_000L + i,
                    if (i % 11 == 0) 1 else if (i % 17 == 0) 2 else 0, 1, if (i % 6 == 0) 1080 else 0, if (i % 4 == 0) 1 else 0, if (i % 29 == 0) "tmdb/movie/9999" else null),
            )
        }
        db.execSQL("INSERT INTO person_works (name, ref, role) VALUES ('Person 1', 'tmdb/movie/1', 0), ('Person 1', 'tmdb/movie/2', 1)")
        db.execSQL("INSERT INTO person_asked (name, at, photo) VALUES ('Person 1', 1700000000000, '/photo1.jpg')")
        db.setTransactionSuccessful()
        db.endTransaction()
        db.version = 8
        db.close()
        return file
    }

    /** Every row of [table] as text, in a fixed order; of [columns] when given, else of all. */
    private fun rows(db: SQLiteDatabase, table: String, columns: List<String>? = null): List<String> {
        val cols = columns ?: columnsOf(db, table)
        val out = ArrayList<String>()
        db.rawQuery("SELECT ${cols.joinToString()} FROM $table", null).use { c ->
            while (c.moveToNext()) out.add((0 until c.columnCount).joinToString("|") { if (c.isNull(it)) "NULL" else c.getString(it) })
        }
        return out.sorted()
    }

    private fun columnsOf(db: SQLiteDatabase, table: String): List<String> {
        val out = ArrayList<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { c -> while (c.moveToNext()) out.add(c.getString(1)) }
        return out
    }

    private fun layout(db: SQLiteDatabase): Map<String, List<String>> {
        val tables = ArrayList<String>()
        db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name != 'android_metadata'", null).use { c -> while (c.moveToNext()) tables.add(c.getString(0)) }
        return tables.sorted().associateWith { columnsOf(db, it).sorted() }
    }

    @Test fun nothingOf252IsChangedAndEverythingNewerIsThere() {
        val file = makeVersion8()
        val before = HashMap<String, List<String>>()
        val oldColumns = HashMap<String, List<String>>()
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            for (t in oldTables) { oldColumns[t] = columnsOf(db, t); before[t] = rows(db, t) }
        }
        assertEquals(240, before.getValue("titles").size)
        assertEquals(120, before.getValue("works").size)

        RatingsDb.keepCopyBeforeUpgrade(context)
        val helper = RatingsDb(context)
        val db = helper.writableDatabase
        assertEquals(RatingsDb.VERSION, db.version)

        // Every row 2.5.2 saved, in the columns it knew, exactly as it was.
        for (t in oldTables) assertEquals("the rows of $t as 2.5.2 saved them", before.getValue(t), rows(db, t, oldColumns.getValue(t)))

        // Everything newer.
        val now = layout(db)
        for (t in listOf("art", "episodes", "picture_health", "meta", "extras", "season_episodes", "store", "page_extras", "name_clue", "poster_clue")) assertTrue("table $t", t in now)
        assertFalse("the first form of the clue tables is gone", "name_clues" in now || "poster_clues" in now)
        for (c in listOf("name_key", "lang", "cam", "fails")) assertTrue("titles.$c", c in now.getValue("titles"))
        for (c in listOf("status", "seasons", "episodes", "next_air", "last_air", "en_name", "all_at", "all_v")) assertTrue("works.$c", c in now.getValue("works"))
        for (c in listOf("k", "ref", "year", "sure", "rating")) assertTrue("name_clue.$c", c in now.getValue("name_clue"))
        val marks = rows(db, "meta", listOf("k")).toSet()
        for (v in 9..RatingsDb.VERSION) assertTrue("the mark of version $v", "upgraded_to_$v" in marks)
        // What the newer versions add starts empty or at its plain value: nothing invented.
        assertEquals(0, rows(db, "name_clue").size)
        assertEquals(0, rows(db, "store").size)
        assertEquals(setOf("0"), rows(db, "titles", listOf("cam")).toSet())
        assertEquals(setOf("0"), rows(db, "works", listOf("all_v")).toSet())
        helper.close()

        // Opened once more: nothing changes.
        val again = RatingsDb(context)
        val db2 = again.writableDatabase
        assertEquals(RatingsDb.VERSION, db2.version)
        for (t in oldTables) assertEquals("after a second opening, $t", before.getValue(t), rows(db2, t, oldColumns.getValue(t)))
        assertEquals(now, layout(db2))
        again.close()
    }

    @Test fun anUpgradedLibraryHasTheLayoutOfANewOne() {
        makeVersion8()
        val upgraded = RatingsDb(context).let { h -> layout(h.writableDatabase).also { h.close() } }
        setUp()
        val fresh = RatingsDb(context).let { h -> layout(h.writableDatabase).also { h.close() } }
        assertEquals(fresh.keys, upgraded.keys)
        for (t in fresh.keys) assertEquals("the columns of $t", fresh.getValue(t), upgraded.getValue(t))
    }

    @Test fun oneCopyIsKeptBeforeTheUpgradeAndTheOlderOnesGo() {
        val file = makeVersion8()
        val older = File(context.filesDir, "titles-before-v9.db").apply { writeText("an older copy") }
        RatingsDb.keepCopyBeforeUpgrade(context)
        val copies = context.filesDir.listFiles { f -> f.name.startsWith("titles-before-v") && f.name.endsWith(".db") }.orEmpty()
        assertFalse("the copy of an earlier upgrade is removed", older.exists())
        assertEquals(listOf("titles-before-v${RatingsDb.VERSION}.db"), copies.map { it.name })
        assertEquals("the copy is the whole library", file.length(), copies[0].length())
        // A second call (the upgrade not done yet) keeps that one copy as it is.
        RatingsDb.keepCopyBeforeUpgrade(context)
        assertEquals(1, context.filesDir.listFiles { f -> f.name.startsWith("titles-before-v") && f.name.endsWith(".db") }.orEmpty().size)
    }
}
