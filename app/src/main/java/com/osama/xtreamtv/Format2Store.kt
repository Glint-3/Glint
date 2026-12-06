package com.osama.xtreamtv

import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.File

/**
 * The complete packed name list (format 2) kept inside titles.db (6 Dec 2026, plan "the app is the worker").
 *
 * Table `packed (id, z)`: one row per group as it came, id = part * 4096 + group (a rowid table: the library
 * session measured 40.9 MB for the whole list this way, 46.0 MB WITHOUT ROWID). Never unpacked to rows.
 *
 * Taking in a list is done shard by shard, each in its own short transaction (a shard is at most ~1.2 MB, so the
 * write-ahead log stays small on a full TV). Until every shard of the wanted parts is in, `packed_ready` is off and
 * the matching keeps reading the library's own rows: a stop at any point leaves the TV as it was, and the next
 * try starts again from the files.
 */
object Format2Store {
    class Manifest(
        val version: Int, val nameRule: Int, val baseDay: Int,
        /** Part -> its 16 shard paths, in shard order. */
        val index: Map<Format2.Part, List<String>>,
        /** Path -> (bytes, sha-256). */
        val sizes: Map<String, Pair<Long, String>>,
        /** Films a "cards by number" request may ask for (keeper: 50). */
        val cardsMax: Int = 50,
    ) {
        /** The files a TV downloads: names, posters and facts (never plain), shard order. */
        val first: List<String> get() = FIRST_PARTS.flatMap { index[it].orEmpty() }
        val firstBytes: Long get() = first.sumOf { sizes[it]?.first ?: 0L }
    }

    class Problem(msg: String) : Exception(msg)

    private val PART_NAMES = mapOf("names" to Format2.Part.NAMES, "posters" to Format2.Part.POSTERS, "facts" to Format2.Part.FACTS, "plain" to Format2.Part.PLAIN)

    /** The parts a TV keeps; `plain` only after a name-rule change. */
    val FIRST_PARTS = listOf(Format2.Part.NAMES, Format2.Part.POSTERS, Format2.Part.FACTS)

    /** Reads manifest2.json (its signature is checked by the caller). Refuses anything not exactly format 2's shape. */
    fun parseManifest(text: String): Manifest {
        val o = JSONObject(text)
        if (o.optInt("format", -1) != Format2.FORMAT) throw Problem("format ${o.opt("format")}")
        if (o.optInt("groups", -1) != Format2.GROUPS || o.optInt("shards", -1) != Format2.SHARDS) throw Problem("groups ${o.opt("groups")} shards ${o.opt("shards")}")
        val sizes = HashMap<String, Pair<Long, String>>()
        o.optJSONObject("sizes")?.let { s ->
            for (k in s.keys()) {
                val a = s.optJSONArray(k) ?: continue
                val n = a.optLong(0, -1); val h = a.optString(1)
                if (n >= 0 && h.length == 64) sizes[k] = n to h.lowercase()
            }
        }
        val index = HashMap<Format2.Part, List<String>>()
        val idx = o.optJSONObject("index") ?: throw Problem("no index")
        for (k in idx.keys()) {
            val part = PART_NAMES[k] ?: continue
            val a = idx.optJSONArray(k) ?: throw Problem("index $k")
            val paths = (0 until a.length()).map { a.getString(it) }
            if (paths.size != Format2.SHARDS) throw Problem("$k has ${paths.size} files")
            for ((s, p) in paths.withIndex()) {
                if (!LibraryFetch.safePath(p) || p !in sizes) throw Problem("unchecked file $p")
                if (!p.substringAfterLast('/').startsWith("$k-%02d.".format(s))) throw Problem("$p out of order")
            }
            index[part] = paths
        }
        for (p in FIRST_PARTS) if (p !in index) throw Problem("no ${p.name.lowercase()}")
        val rule = o.opt("name_rule")
        val cardsMax = o.optJSONObject("cards")?.optInt("max", 50)?.coerceIn(1, 200) ?: 50
        return Manifest(o.optInt("version"), (rule as? Number)?.toInt() ?: rule?.toString()?.toIntOrNull() ?: -1, o.optInt("base_day", 0), index, sizes, cardsMax)
    }

    fun ensureTable(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS packed (id INTEGER PRIMARY KEY, z BLOB NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT)")
    }

    private fun meta(db: SQLiteDatabase, k: String): String? =
        db.rawQuery("SELECT v FROM meta WHERE k = ?", arrayOf(k)).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    private fun setMeta(db: SQLiteDatabase, k: String, v: String) = db.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES (?, ?)", arrayOf(k, v))

    /**
     * Takes the list in from [dir] (paths as in [m]); each file checked by size and SHA-256 before it is read.
     * [keepGoing] is asked between shards (false: stop now, `packed_ready` stays off). Returns groups stored.
     */
    fun install(db: SQLiteDatabase, dir: File, m: Manifest, parts: List<Format2.Part> = FIRST_PARTS, keepGoing: () -> Boolean = { true }): Int {
        ensureTable(db)
        setMeta(db, "packed_ready", "0")
        changed?.invoke()
        var stored = 0
        for (part in parts) {
            val paths = m.index[part] ?: throw Problem("no ${part.name.lowercase()}")
            for ((s, path) in paths.withIndex()) {
                if (!keepGoing()) throw Problem("stopped")
                val f = File(dir, path)
                val (size, sha) = m.sizes.getValue(path)
                if (!f.isFile || f.length() != size || LibraryFetch.sha256(f) != sha) throw Problem("$path is not whole")
                val groups = Format2.readShard(f.readBytes(), part)
                val first = part.ordinal * Format2.GROUPS + s * (Format2.GROUPS / Format2.SHARDS)
                val last = first + Format2.GROUPS / Format2.SHARDS - 1
                db.beginTransaction()
                try {
                    // The shard's whole range is replaced: a group a newer list leaves empty is gone too.
                    db.execSQL("DELETE FROM packed WHERE id BETWEEN ? AND ?", arrayOf<Any>(first, last))
                    db.compileStatement("INSERT INTO packed (id, z) VALUES (?, ?)").use { st ->
                        for ((g, z) in groups) {
                            if (g / (Format2.GROUPS / Format2.SHARDS) != s) throw Problem("group $g in shard $s of $path")
                            st.clearBindings(); st.bindLong(1, (part.ordinal * Format2.GROUPS + g).toLong()); st.bindBlob(2, z); st.executeInsert()
                        }
                    }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
                stored += groups.size
            }
        }
        db.beginTransaction()
        try {
            setMeta(db, "packed_version", m.version.toString())
            setMeta(db, "packed_base_day", m.baseDay.toString())
            setMeta(db, "packed_name_rule", m.nameRule.toString())
            setMeta(db, "packed_parts", parts.joinToString(",") { it.name })
            // A new list holds everything up to its base day: the changes layer of the old one goes.
            PackedLayer.reset(db)
            setMeta(db, "packed_ready", "1")
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        changed?.invoke()
        return stored
    }

    /** The version of the whole list in [db], 0 when none. */
    fun version(db: SQLiteDatabase): Int = if (!ready(db)) 0 else runCatching { meta(db, "packed_version")?.toIntOrNull() ?: 0 }.getOrDefault(0)

    /** True when a whole list is in. */
    fun ready(db: SQLiteDatabase): Boolean = runCatching { meta(db, "packed_ready") == "1" }.getOrDefault(false)

    /** The list kept in [db] as a [ClueSource], or null when no whole list is in. */
    fun clues(db: SQLiteDatabase, cacheGroups: Int = 96): PackedClues? {
        if (!ready(db)) return null
        val rule = meta(db, "packed_name_rule")?.toIntOrNull() ?: -1
        return PackedClues({ part, g ->
            db.rawQuery("SELECT z FROM packed WHERE id = ?", arrayOf((part.ordinal * Format2.GROUPS + g).toString())).use { c -> if (c.moveToFirst()) c.getBlob(0) else null }
        }, nameRuleOk = rule == Harvest.NAME_RULE_VERSION, cacheGroups = cacheGroups, layer = runCatching { PackedLayer.view(db) }.getOrNull())
    }

    /** The list's base day as "yyyy-MM-dd" (UTC), or null. The changes layer reads the day files after it. */
    fun baseDate(db: SQLiteDatabase): String? {
        val d = runCatching { meta(db, "packed_base_day")?.toLongOrNull() }.getOrNull()?.takeIf { it > 0 } ?: return null
        return java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(d * 86_400_000L))
    }

    /** Removes the list (Library.clear, or a family code that goes). */
    fun clear(db: SQLiteDatabase) {
        ensureTable(db)
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM packed")
            db.execSQL("DELETE FROM meta WHERE k IN ('packed_ready', 'packed_version', 'packed_base_day', 'packed_name_rule', 'packed_parts')")
            PackedLayer.reset(db)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        changed?.invoke()
    }

    /** Told when a list starts coming in, is whole, or goes ([Clues] then re-reads which source to use). */
    @Volatile var changed: (() -> Unit)? = null
}
