package com.osama.xtreamtv

import android.content.Context
import android.os.Build
import java.io.File

/**
 * What Glint keeps on the TV, and making room for an update (approved 4 Dec, mock-ups storage v2).
 * Names only, never contents; long hex names (one folder per account) are shortened so nothing points at a playlist.
 */
object StorageUse {
    private const val MB = 1024L * 1024

    data class Part(val name: String, val bytes: Long)

    /** Glint's whole data folder (cache included). */
    private fun root(context: Context): File =
        if (Build.VERSION.SDK_INT >= 24) context.dataDir else context.filesDir.parentFile ?: context.filesDir

    fun size(f: File): Long = runCatching { if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() } }.getOrDefault(0L)

    internal fun shortName(name: String): String = name.replace(Regex("[0-9a-fA-F]{8,}"), "…")

    /** Every folder one level in (files/titles.db, cache/image_cache, app_webview/…), biggest first. */
    fun parts(context: Context): List<Part> {
        val out = mutableListOf<Part>()
        root(context).listFiles()?.forEach { top ->
            if (top.isFile) { out += Part(top.name, top.length()); return@forEach }
            val kids = top.listFiles().orEmpty()
            if (kids.isEmpty()) return@forEach
            kids.forEach { out += Part(top.name + "/" + shortName(it.name), size(it)) }
        }
        // Same shortened name (one folder per account): added together.
        return out.groupBy { it.name }.map { (n, l) -> Part(n, l.sumOf { it.bytes }) }.filter { it.bytes > 0 }.sortedByDescending { it.bytes }
    }

    fun freeBytes(context: Context): Long = runCatching { context.filesDir.usableSpace }.getOrDefault(-1L)

    /** The report's storage block: free space, Glint's total, then the parts of 1 MB or more with their share. */
    fun reportLines(context: Context): String {
        val parts = parts(context)
        val total = parts.sumOf { it.bytes }.coerceAtLeast(1)
        val out = StringBuilder()
        out.append("Storage use: TV free ${freeBytes(context) / MB} MB (Android keeps ${reserveBytes(context) / MB} MB) · Glint ${total / MB} MB\n")
        val big = parts.filter { it.bytes >= MB }.take(14)
        big.forEach { out.append("  ${it.name}: ${it.bytes / MB} MB (${it.bytes * 100 / total}%)\n") }
        val rest = total - big.sumOf { it.bytes }
        if (rest >= MB) out.append("  everything else: ${rest / MB} MB\n")
        prefs(context).getString(LAST_CHECK, null)?.let { out.append("  last update room check: $it\n") }
        prefs(context).getString(LIBRARY_PARTS, null)?.let { out.append(it) }
        return out.toString()
    }

    private const val LIBRARY_PARTS = "library_parts"
    private const val LIBRARY_PARTS_AT = "library_parts_at"
    private const val PARTS_EVERY_MS = 3L * 24 * 3_600_000

    /** One part of the library file for the report (plain; unit tested): names of tables only, never what is in them. */
    internal fun partsText(day: String, fileMb: Long, emptyMb: Long, exact: Boolean, parts: List<Triple<String, Long, Long>>): String {
        val out = StringBuilder("  library file on $day: $fileMb MB, $emptyMb MB of it empty pages" + (if (exact) "" else " (values only, indexes not counted)") + "\n")
        parts.filter { it.third >= MB }.sortedByDescending { it.third }.take(12)
            .forEach { (t, rows, bytes) -> out.append("    $t: ${bytes / MB} MB" + (if (rows >= 0) ", $rows rows" else "") + "\n") }
        return out.toString()
    }

    /**
     * What fills the library file, table by table, worked out every three days long after a start and kept for the
     * report (owner's TV, 17 Dec: the file grew from 168 to 225 MB in three days and the report could not say where).
     * Read-only, on its own connection, off the screen's thread; it reads the whole file once.
     */
    fun noteLibraryParts(context: Context) {
        val sp = prefs(context)
        val now = System.currentTimeMillis()
        if (now - sp.getLong(LIBRARY_PARTS_AT, 0L) < PARTS_EVERY_MS) return
        val file = context.getDatabasePath("titles.db")
        if (!file.exists()) return
        val text = runCatching {
            android.database.sqlite.SQLiteDatabase.openDatabase(file.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { db ->
                fun long(q: String) = db.rawQuery(q, null).use { if (it.moveToFirst()) it.getLong(0) else -1L }
                val page = long("PRAGMA page_size").coerceAtLeast(1)
                val empty = long("PRAGMA freelist_count").coerceAtLeast(0) * page / MB
                val exact = runCatching {
                    db.rawQuery("SELECT name, sum(pgsize) FROM dbstat GROUP BY name", null).use { c -> buildList { while (c.moveToNext()) add(Triple(c.getString(0), -1L, c.getLong(1))) } }
                }.getOrNull()?.takeIf { it.isNotEmpty() }
                val parts = exact ?: run {
                    val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                    tables.mapNotNull { t ->
                        runCatching {
                            val cols = db.rawQuery("PRAGMA table_info(\"$t\")", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(1)) } }
                            if (cols.isEmpty()) return@runCatching null
                            // A blob's length is its bytes; text is counted as bytes too (cast), not letters.
                            val sum = cols.joinToString(" + ") { "coalesce(length(CAST(\"$it\" AS BLOB)),0)" }
                            db.rawQuery("SELECT count(*), coalesce(sum($sum),0) FROM \"$t\"", null).use { c -> if (c.moveToFirst()) Triple(t, c.getLong(0), c.getLong(1)) else null }
                        }.getOrNull()
                    }
                }
                val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(now))
                partsText(day, file.length() / MB, empty, exact != null, parts)
            }
        }.getOrNull() ?: return
        sp.edit().putString(LIBRARY_PARTS, text).putLong(LIBRARY_PARTS_AT, now).apply()
    }

    const val LAST_CHECK = "update_room_check"
    fun prefs(context: Context) = context.applicationContext.getSharedPreferences("xtream", Context.MODE_PRIVATE)
    fun noteCheck(context: Context, text: String) { prefs(context).edit().putString(LAST_CHECK, text).apply(); Diag.log("update", "room check: $text") }

    /**
     * What Android keeps free for itself: below it, it refuses every install (TV 4 Dec: 227 MB free of 4.3 GB,
     * a 13 MB update refused). The TV's own setting, else Android's rule: 5% of the storage, at most 500 MB.
     */
    fun reserveBytes(context: Context): Long {
        val cr = context.contentResolver
        val total = runCatching { context.filesDir.totalSpace }.getOrDefault(0L)
        val pct = runCatching { android.provider.Settings.Global.getInt(cr, "sys_storage_threshold_percentage", 5) }.getOrDefault(5)
        val max = runCatching { android.provider.Settings.Global.getLong(cr, "sys_storage_threshold_max_bytes", 500 * MB) }.getOrDefault(500 * MB)
        return minOf(total * pct / 100, max)
    }

    /** Room an update needs: the download, the installer's copy and the installed app, with a margin. */
    fun neededFor(apkBytes: Long, alreadyDownloaded: Boolean): Long =
        (if (alreadyDownloaded) 2 * apkBytes else 3 * apkBytes) + 40 * MB

    /**
     * Frees Glint's own leftovers until [need] bytes are free: saved posters and finished backup files first,
     * then saved lists (they come back from the provider on the next start). Returns the bytes cleared.
     */
    fun makeRoom(context: Context, need: Long, keep: File?): Long {
        if (freeBytes(context) >= need) return 0
        var cleared = 0L
        fun drop(f: File) { if (keep != null && (f == keep || keep.startsWith(f) && f.isDirectory)) return; val s = size(f); if (f.deleteRecursively()) cleared += s }
        // 1. Spare copies of the library (undo, before an upgrade): as big as the library, rarely needed.
        cleared += runCatching { Library.dropSpareCopies(context) }.getOrDefault(0L)
        if (freeBytes(context) >= need) return cleared
        // 2. Posters (they download again when shown) and finished copies.
        runCatching {
            val disk = coil.Coil.imageLoader(context).diskCache
            val s = disk?.directory?.toFile()?.let { size(it) } ?: 0L
            disk?.clear(); cleared += s
        }
        context.cacheDir.listFiles()?.filter { it.isFile && Regex("""\.(xtlib|xtb|kept|db|part)$""").containsMatchIn(it.name) }?.forEach { drop(it) }
        File(context.cacheDir, "updates").listFiles()?.forEach { drop(it) }
        if (freeBytes(context) >= need) return cleared
        // 3. Saved lists and everything else in the cache (Android may clear it at any time too).
        context.cacheDir.listFiles()?.forEach { drop(it) }
        return cleared
    }

    /**
     * Test builds (4 Dec, "smaller library"): what fills titles.db, table by table, in the system log (tag GlintLibSize).
     * Exact page sizes when SQLite has "dbstat", else row counts and the bytes of the values. Read-only, its own connection.
     */
    fun logLibraryForTests(context: Context) {
        if (!BuildConfig.GLINT_TEST) return
        val file = context.getDatabasePath("titles.db")
        if (!file.exists()) return
        fun log(t: String) = android.util.Log.i("GlintLibSize", t)
        // The library's downloads folder, two levels in, biggest first (9 Dec: 42 MB on the owner's TV, what is it?).
        runCatching {
            val dir = LibraryFetch.dir(context.filesDir)
            val items = dir.listFiles().orEmpty().flatMap { top ->
                if (top.isFile) listOf(top.name to top.length())
                else listOf("${top.name}/ (${top.listFiles()?.size ?: 0} inside)" to size(top)) +
                    top.listFiles().orEmpty().map { "${top.name}/${shortName(it.name)}" to size(it) }
            }
            log("library-files ${size(dir) / MB} MB, ${dir.walkTopDown().count { it.isFile }} files")
            items.sortedByDescending { it.second }.take(40).forEach { (n, b) -> log("  lf $n: ${b / 1024} KB") }
        }
        runCatching {
            android.database.sqlite.SQLiteDatabase.openDatabase(file.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { db ->
                fun long(q: String) = db.rawQuery(q, null).use { if (it.moveToFirst()) it.getLong(0) else -1L }
                val page = long("PRAGMA page_size")
                log("file ${file.length() / MB} MB · pages ${long("PRAGMA page_count")} of ${page} B · empty pages ${long("PRAGMA freelist_count") * page / MB} MB")
                val exact = runCatching {
                    db.rawQuery("SELECT name, sum(pgsize) FROM dbstat GROUP BY name ORDER BY 2 DESC", null).use { c ->
                        while (c.moveToNext()) log("  ${c.getString(0)}: ${c.getLong(1) / 1024} KB")
                    }
                }.isSuccess
                // Who uses the space: rows, and how many belong to a title on this TV's playlists.
                val qs = listOf(
                    "titles: distinct refs" to "SELECT count(DISTINCT ref) FROM titles WHERE ref IS NOT NULL",
                    "works rows" to "SELECT count(*) FROM works",
                    "name_clue rows" to "SELECT count(*) FROM name_clue",
                    "name_clue refs" to "SELECT count(DISTINCT ref) FROM name_clue",
                    "name_clue rows of titles here" to "SELECT count(*) FROM name_clue WHERE ref IN (SELECT ref FROM titles)",
                    "poster_clue rows" to "SELECT count(*) FROM poster_clue",
                    "poster_clue rows of titles here" to "SELECT count(*) FROM poster_clue WHERE ref IN (SELECT ref FROM titles)",
                    "names_fts rows" to "SELECT count(*) FROM names_fts",
                    "names_fts rows expected" to "SELECT count(*) FROM name_clue WHERE ref IN (SELECT ref FROM names_fts_refs)",
                    "extras rows" to "SELECT count(*) FROM extras",
                    "extras rows of titles here" to "SELECT count(*) FROM extras WHERE ref IN (SELECT ref FROM titles)",
                    "extras KB of titles here" to "SELECT coalesce(sum(length(data)),0)/1024 FROM extras WHERE ref IN (SELECT ref FROM titles)",
                    "art rows" to "SELECT count(*) FROM art",
                    "work_people rows" to "SELECT count(*) FROM work_people",
                    "work_people rows of titles here" to "SELECT count(*) FROM work_people WHERE ref IN (SELECT ref FROM titles)",
                    "works rows of titles here" to "SELECT count(*) FROM works WHERE ref IN (SELECT ref FROM titles)",
                    // Step 5 of the new library (7 Dec): library rows (src 1) the complete list replaces, the TV's own rows (src 0).
                    "name_clue rows src 1" to "SELECT count(*) FROM name_clue WHERE src = 1",
                    "poster_clue rows src 1" to "SELECT count(*) FROM poster_clue WHERE src = 1",
                    "name_clue rows src 0" to "SELECT count(*) FROM name_clue WHERE src = 0",
                    "poster_clue rows src 0" to "SELECT count(*) FROM poster_clue WHERE src = 0",
                    "packed list KB" to "SELECT coalesce(sum(length(z)),0)/1024 FROM packed",
                    "layer films" to "SELECT coalesce(sum(n),0) FROM layer_diff",
                    "auto_vacuum" to "PRAGMA auto_vacuum",
                    "free KB on the disk" to "SELECT ${file.parentFile?.usableSpace?.div(1024) ?: -1}",
                )
                qs.forEach { (n, q) -> log("  count $n: ${runCatching { long(q) }.getOrDefault(-2)}") }
                // Both in one statement (one moment): a library update writing meanwhile cannot make them differ.
                runCatching { db.rawQuery("SELECT (SELECT count(*) FROM names_fts), (SELECT count(*) FROM name_clue WHERE ref IN (SELECT ref FROM names_fts_refs))", null).use { c -> if (c.moveToFirst()) log("  count names_fts rows now ${c.getLong(0)} of ${c.getLong(1)}") } }
                runCatching { db.rawQuery("SELECT k, ref, year, sure FROM name_clue LIMIT 3", null).use { c -> while (c.moveToNext()) log("  sample name_clue: ${c.getString(0).take(3)}… ${c.getString(1).take(9)} ${c.getLong(2)} ${c.getLong(3)}") } }
                runCatching { db.rawQuery("SELECT file FROM poster_clue LIMIT 2", null).use { c -> while (c.moveToNext()) log("  sample poster_clue file length ${c.getString(0).length}") } }
                // Smaller library checks (4 Dec): a packed title page row reads back as its text; a title is found by another of its names.
                runCatching {
                    val ref = db.rawQuery("SELECT ref FROM extras WHERE typeof(data) = 'blob' LIMIT 1 OFFSET 500", null).use { c -> if (c.moveToFirst()) c.getString(0) else null }
                    val e = ref?.let { Ratings.db.extras(it) }
                    log("check extras: ${if (e != null && e.first.trimStart().startsWith("{")) "read back, ${e.first.length} chars" else "FAILED"}; blob rows ${long("SELECT count(*) FROM extras WHERE typeof(data) = 'blob'")}, text rows ${long("SELECT count(*) FROM extras WHERE typeof(data) = 'text'")}")
                }.onFailure { log("check extras: FAILED ${it.javaClass.simpleName}") }
                runCatching {
                    // A name in another alphabet (a translation: Arabic, Turkish letters), as Search would be typed.
                    val row = db.rawQuery("SELECT name, ref FROM names_fts WHERE length(name) > 6 AND name GLOB '*[^ -~]*' LIMIT 1 OFFSET 300", null).use { c -> if (c.moveToFirst()) c.getString(0) to c.getString(1) else null }
                    if (row == null) log("check names: no other name found") else {
                        val words = row.first.split(' ').filter { it.length >= 2 }.take(2)
                        val hits = Ratings.db.findNames(words, 3000)
                        log("check names: ${words.size} words of another name -> ${hits.size} names, title ${if (hits.any { it.second == row.second }) "FOUND" else "NOT FOUND"}; works indexed ${long("SELECT count(*) FROM names_fts_refs")}, not on playlists ${long("SELECT count(*) FROM names_fts_refs WHERE ref NOT IN (SELECT ref FROM titles)")}")
                    }
                }.onFailure { log("check names: FAILED ${it.javaClass.simpleName} ${it.message?.take(80)}") }
                // The trigger: a name added for an indexed work is found at once (tried inside a transaction that is undone).
                runCatching {
                    val w = Ratings.db.writableDatabase
                    val ref = w.rawQuery("SELECT ref FROM names_fts_refs LIMIT 1", null).use { c -> if (c.moveToFirst()) c.getString(0) else null }
                    if (ref == null) log("check trigger: no indexed work") else {
                        w.beginTransaction()
                        try {
                            w.execSQL("INSERT INTO name_clue (k, ref, year, sure) VALUES ('MOVIE|zqxjtestname', ?, 0, 0)", arrayOf(ref))
                            val n = w.rawQuery("SELECT count(*) FROM names_fts WHERE names_fts MATCH 'zqxjtestname'", null).use { c -> if (c.moveToFirst()) c.getInt(0) else -1 }
                            log("check trigger: ${if (n == 1) "new name found at once" else "FAILED ($n)"}")
                        } finally { w.endTransaction() }
                    }
                }.onFailure { log("check trigger: FAILED ${it.javaClass.simpleName} ${it.message?.take(80)}") }
                if (exact) return@use
                log("  (no dbstat: rows and value bytes per table; indexes not counted)")
                val tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
                val rows = tables.mapNotNull { t ->
                    val cols = db.rawQuery("PRAGMA table_info(\"$t\")", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(1)) } }
                    if (cols.isEmpty()) return@mapNotNull null
                    val sum = cols.joinToString(" + ") { "coalesce(length(\"$it\"),0)" }
                    val n = long("SELECT count(*) FROM \"$t\"")
                    val bytes = long("SELECT coalesce(sum($sum),0) FROM \"$t\"")
                    Triple(t, n, bytes)
                }.sortedByDescending { it.third }
                rows.forEach { (t, n, b) -> log("  $t: $n rows, ${b / 1024} KB of values") }
                db.rawQuery("SELECT name, tbl_name FROM sqlite_master WHERE type='index'", null).use { c -> while (c.moveToNext()) log("  index ${c.getString(0)} on ${c.getString(1)}") }
            }
        }.onFailure { log("failed: ${it.javaClass.simpleName}") }
    }
}
