package com.osama.xtreamtv

import android.content.Context
import android.content.SharedPreferences

/**
 * The one library rule (owner, 2026-11-18): every piece of data the app collects and uses lives in
 * the library, so Backup, moving between TVs and the move to 3.0 carry it. Settings and this TV's
 * own state stay in the TV's settings files.
 *
 * The stores below were settings files; they now live in the library's table `store` (version 11)
 * behind the same interface, so the code that uses them did not change. The first time a store is
 * opened on a TV, what its old file held is copied into the library (the old file is left as it
 * was, for a 2.5 that would be put back).
 */
/** The library writer's thread name (Ratings.saver). */
const val SAVER_NAME = "library-writer"

object Stores {

    /** Stores of collected data, kept in the library. A playlist's own data ("playlist_<id>": favourites, progress, watched) too. */
    private val MOVED = setOf("new_episodes", "episode_works", "trending", "taste_picks", "ratings_fill", "glint_dubbed_refs", "copy_tracks", "title_collections", "title_recs", "person_awards", "critics_asked", MissingTitle.WATCH_STORE)

    fun inLibrary(name: String) = name in MOVED || name.startsWith("playlist_")

    private val open = HashMap<String, LibraryPrefs>()

    /** The store named [name]: from the library for collected data, else the TV's own settings file. */
    fun open(context: Context, name: String): SharedPreferences {
        if (!inLibrary(name)) return context.getSharedPreferences(name, Context.MODE_PRIVATE)
        synchronized(open) { return open.getOrPut(name) { LibraryPrefs(context.applicationContext, name) } }
    }

    /** True when every store in [names] that lives in the library can be read now (fd26: no restore over a store not read). */
    fun readable(context: Context, names: Collection<String>): Boolean =
        names.filter { inLibrary(it) }.all { (open(context, it) as LibraryPrefs).readable() }

    /** After the library file itself was replaced (Undo): every store reads it again. */
    fun reloadAll() = synchronized(open) { open.values.forEach { it.reload() } }
}

/**
 * A store kept in the library, read whole into memory the first time (like a settings file), each
 * change written to the library on its quiet writer ([commit] writes at once).
 */
class LibraryPrefs(private val context: Context, private val name: String) : SharedPreferences {

    private val lock = Any()
    @Volatile private var map: HashMap<String, Any?>? = null
    private val listeners = java.util.concurrent.CopyOnWriteArraySet<SharedPreferences.OnSharedPreferenceChangeListener>()

    private fun data(): HashMap<String, Any?> {
        map?.let { return it }
        synchronized(lock) {
            map?.let { return it }
            val loaded = HashMap<String, Any?>()
            val db = Ratings.db
            val rows = runCatching { db.storeRows(name) }.getOrNull()
            if (rows == null) {
                // The library could not be read this time: nothing is kept as "the store", so the
                // next look reads again, and no change is taken meanwhile (see Editor.toMemory): an
                // empty store written over would lose the favourites and watched marks.
                Diag.log("library", "store $name could not be read; tried again at the next look")
                return loaded
            }
            for ((k, t, v) in rows) decode(t, v)?.let { loaded[k] = it }
            // First time on this TV: what the old settings file held comes into the library. The
            // entries and the "moved" mark are written together or not at all: a move that failed
            // (the TV full) is done again at the next start.
            if (!runCatching { db.storeMoved(name) }.getOrDefault(true)) {
                val old = context.getSharedPreferences(name, Context.MODE_PRIVATE).all
                val add = old.filterKeys { it !in loaded }.filterValues { it != null }
                val moved = runCatching { db.storeMoveIn(name, add.mapValues { (_, v) -> encode(v) }) }.isSuccess
                loaded.putAll(add)
                Diag.log("library", if (moved) "store $name moved into the library (${add.size} entries)" else "store $name: the move into the library failed, tried again at the next start")
            }
            map = loaded
            return loaded
        }
    }

    fun reload() = synchronized(lock) { map = null }

    /** Read now (or already), not the empty stand-in of a library that could not be read. */
    fun readable(): Boolean = synchronized(lock) { data(); map != null }

    private fun decode(t: String, v: String?): Any? = when (t) {
        "s" -> v
        "b" -> v == "1"
        "i" -> v?.toIntOrNull()
        "l" -> v?.toLongOrNull()
        "f" -> v?.toFloatOrNull()
        "set" -> runCatching { org.json.JSONArray(v ?: "[]").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } }.getOrNull()
        else -> null
    }

    private fun encode(v: Any?): Pair<String, String?> = when (v) {
        is String -> "s" to v
        is Boolean -> "b" to (if (v) "1" else "0")
        is Int -> "i" to v.toString()
        is Long -> "l" to v.toString()
        is Float -> "f" to v.toString()
        is Set<*> -> "set" to org.json.JSONArray(v.map { it.toString() }).toString()
        else -> "s" to v?.toString()
    }

    override fun getAll(): MutableMap<String, *> = synchronized(lock) { HashMap(data()) }
    override fun getString(key: String, defValue: String?): String? = synchronized(lock) { data()[key] as? String ?: defValue }
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        synchronized(lock) { (data()[key] as? Set<String>)?.toMutableSet() ?: defValues }
    /** The saved set itself, not a copy: for reading only (it is never changed once kept; a change puts a new one). */
    @Suppress("UNCHECKED_CAST")
    fun stringSetView(key: String): Set<String>? = synchronized(lock) { data()[key] as? Set<String> }
    override fun getInt(key: String, defValue: Int): Int = synchronized(lock) { (data()[key] as? Number)?.toInt() ?: defValue }
    override fun getLong(key: String, defValue: Long): Long = synchronized(lock) { (data()[key] as? Number)?.toLong() ?: defValue }
    override fun getFloat(key: String, defValue: Float): Float = synchronized(lock) { (data()[key] as? Number)?.toFloat() ?: defValue }
    override fun getBoolean(key: String, defValue: Boolean): Boolean = synchronized(lock) { data()[key] as? Boolean ?: defValue }
    override fun contains(key: String): Boolean = synchronized(lock) { data().containsKey(key) }
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) { listeners.add(l) }
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener) { listeners.remove(l) }

    override fun edit(): SharedPreferences.Editor = Editor()

    private inner class Editor : SharedPreferences.Editor {
        private val puts = LinkedHashMap<String, Any?>()
        private val removes = HashSet<String>()
        private var clear = false
        override fun putString(key: String, value: String?) = apply { if (value == null) remove(key) else { puts[key] = value; removes.remove(key) } }
        override fun putStringSet(key: String, values: MutableSet<String>?) = apply { if (values == null) remove(key) else { puts[key] = values.toSet(); removes.remove(key) } }
        override fun putInt(key: String, value: Int) = apply { puts[key] = value; removes.remove(key) }
        override fun putLong(key: String, value: Long) = apply { puts[key] = value; removes.remove(key) }
        override fun putFloat(key: String, value: Float) = apply { puts[key] = value; removes.remove(key) }
        override fun putBoolean(key: String, value: Boolean) = apply { puts[key] = value; removes.remove(key) }
        override fun remove(key: String) = apply { removes.add(key); puts.remove(key) }
        override fun clear() = apply { clear = true }

        /** Into memory at once; returns what the library must be told. */
        private fun toMemory(): Triple<Map<String, Pair<String, String?>>, Set<String>, Boolean> {
            val changed = HashSet<String>()
            synchronized(lock) {
                val m = data()
                // Not read (the library failed): the change is not taken, in memory or in the library.
                if (map == null) return Triple(emptyMap(), emptySet(), false)
                if (clear) { changed.addAll(m.keys); m.clear() }
                for (k in removes) if (m.remove(k) != null) changed.add(k)
                for ((k, v) in puts) { if (m[k] != v) changed.add(k); m[k] = v }
            }
            if (changed.isNotEmpty() && listeners.isNotEmpty()) {
                val main = android.os.Handler(android.os.Looper.getMainLooper())
                for (k in changed) for (l in listeners) main.post { l.onSharedPreferenceChanged(this@LibraryPrefs, k) }
            }
            return Triple(puts.mapValues { (_, v) -> encode(v) }, removes.toSet(), clear)
        }

        override fun commit(): Boolean {
            // In turn behind earlier apply() writes, so an older one can never land after this one.
            if (Thread.currentThread().name == SAVER_NAME) {
                val (p, r, c) = toMemory()
                if (p.isEmpty() && r.isEmpty() && !c) return map != null
                return runCatching { Ratings.db.storeWrite(name, p, r, c) }.isSuccess
            }
            // Memory and the place in the writer's line are taken together, so two changes of one
            // key reach the library in the order memory took them.
            val wait = synchronized(lock) {
                val (p, r, c) = toMemory()
                if (p.isEmpty() && r.isEmpty() && !c) return map != null
                Ratings.saver.submit<Boolean> { Ratings.db.storeWrite(name, p, r, c); true }
            }
            return runCatching { wait.get(10, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(false)
        }

        override fun apply() {
            synchronized(lock) {
                val (p, r, c) = toMemory()
                if (p.isEmpty() && r.isEmpty() && !c) return
                Ratings.saver.execute { runCatching { Ratings.db.storeWrite(name, p, r, c) } }
            }
        }
    }
}
