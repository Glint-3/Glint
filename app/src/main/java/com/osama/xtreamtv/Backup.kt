package com.osama.xtreamtv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Backup (Package 6, approved 2026-11-13): every saved setting for each playlist (playlists with their
 * logins, favorites, Continue watching, watched marks, where you stopped, hidden categories, Not
 * interested) and the app's settings, optionally with the library data.
 *
 * The file is always locked (AES-GCM): with a code the TV makes, the owner's own password, or, with no
 * protection, a key built into the app (that only stops a casual look: the app's code is public). The
 * MDBList and TMDB keys and the problem reports are never in it (they live in other files).
 *
 * 3.0 (fd15, 2026-11-18): also the stores 3.0 added ([BackupFormat.EXTRA_STORES]); with the library
 * the file is written and read in pieces ([BackupFormat], v3), the library packed, so a TV never holds
 * it whole in memory. Without the library the file is as 2.5 makes it, and 2.5 can restore it.
 *
 * Restoring merges by default (only adds; the newest place in a title wins) or replaces; either way
 * this TV's state is saved first for "Undo last restore".
 */
object Backup {

    /** The old plain file (2.4 and before): still restored once. */
    const val OLD_FILE_NAME = "xtream-tv-backup.json"
    private const val GLOBAL = BackupFormat.GLOBAL
    private const val LEGACY_ID = "legacy"
    private val PLAYLIST_FILE = BackupFormat.PLAYLIST_FILE
    /** The app's own state in the settings file, not settings to ask about. */
    private val GLOBAL_STATE = setOf("playlists", "active", "default_playlist")
    /** A playlist's saved data (also found in the settings file for the oldest single login). */
    private val DATA_KEY = Regex("^(favorites_|continue|pos_|watched|not_interested|cat_hidden_|cat_order_|cat_pinned_|series_seen_|vod_hls|vod_plain|formats).*")

    /** Never in a backup: problem report notes and this TV's home screen entries (they belong to this TV). */
    private val NEVER = BackupFormat.NEVER
    /** Added when missing, never asked about: playlist avatars. */
    private val QUIET = Regex("^avatar_.*")

    enum class Lock { NONE, CODE, PASSWORD, TRANSFER }

    // ---- Files ----

    /** "xtream-tv-backup-2026-11-13.xtb". */
    fun fileName(): String = "xtream-tv-backup-" + java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()) + ".xtb"

    private fun folder(context: Context): File = context.getExternalFilesDir(null) ?: context.filesDir

    /** Used when the TV has no file picker: the app's own folder (no permission needed). */
    fun fallbackFile(context: Context): File = File(folder(context), fileName())

    /** The newest backup in the app's folder (a new locked one, or an old plain one). */
    fun newestFallback(context: Context): File? = folder(context).listFiles()
        ?.filter { it.isFile && (it.name.endsWith(".xtb") || it.name == OLD_FILE_NAME) }
        ?.maxByOrNull { it.lastModified() }

    // ---- Codes ----

    /** A new 9-character code, shown as K7P-29Q-M4X. */
    fun newCode(): String = BackupFormat.newCode()

    /** Typed any way (small letters, spaces, dashes): the code's characters. */
    fun cleanCode(typed: String): String = BackupFormat.cleanCode(typed)

    fun showCode(code: String): String = code.chunked(3).joinToString("-")

    // ---- Lock ----

    /** [plain] packed and locked in one piece (v2, readable by 2.5); [secret] is the code, password or transfer code. */
    fun seal(plain: ByteArray, lock: Lock, secret: String?): ByteArray = BackupFormat.sealV2(plain, lock, secret)

    private fun head(file: File): ByteArray = file.inputStream().use { i ->
        val b = ByteArray(8192)
        var n = 0
        while (n < b.size) { val k = i.read(b, n, b.size - n); if (k < 0) break; n += k }
        b.copyOf(n)
    }

    /** How a file is locked; null for an old plain backup. Throws when it isn't a backup at all. */
    fun lockOf(file: File): Lock? {
        BackupFormat.lockOf(head(file))?.let { return it }
        if (file.length() < 64L * 1024 * 1024 && BackupFormat.isOldPlain(file.readBytes())) return null
        throw IOException("This isn't a Glint backup file")
    }

    // ---- What's in a backup ----

    /** A backup's contents: the settings files, and the library data (a file on this TV) when it was included. */
    class Incoming(val files: JSONObject, val libraryFile: File?, val created: Long) {
        val hasLibrary: Boolean get() = libraryFile != null
        val playlists: List<Playlist> get() = playlistsIn(files)
        val favourites: Int get() = playlistDataSources(files).sumOf { (_, data) ->
            data.keys().asSequence().filter { it.startsWith("favorites_") }.sumOf { k -> runCatching { JSONArray(data.getJSONObject(k).optString("v")).length() }.getOrDefault(0) }
        }
        /** A playlist's favourites and Continue watching titles in this backup. */
        fun counts(p: Playlist): Pair<Int, Int> {
            val data = playlistDataSources(files).firstOrNull { it.first.id == p.id }?.second ?: return 0 to 0
            fun len(k: String) = runCatching { JSONArray(data.getJSONObject(k).optString("v")).length() }.getOrDefault(0)
            return data.keys().asSequence().filter { it.startsWith("favorites_") }.sumOf { len(it) } to (if (data.has("continue")) len("continue") else 0)
        }

        /** Only the chosen playlists (and what was watched in them), with the settings. */
        fun only(ids: Set<String>): Incoming = Incoming(filesOnly(files, ids), libraryFile, created)

        /** "3 playlists · 41 favourites · settings". */
        fun describe(): String = listOfNotNull(
            playlists.size.let { "$it playlist${if (it == 1) "" else "s"}" },
            favourites.let { "$it favourite${if (it == 1) "" else "s"}" },
            "settings",
            if (hasLibrary) "library data" else null,
        ).joinToString(" · ")
    }

    /** Where a backup's library waits on this TV until it is added (one at a time). */
    private fun incomingLibrary(context: Context) = File(context.cacheDir, "backup-in.xtlib")

    /** The work files of backups, restores and sends (tens of MB): kept while in use, never left behind. */
    private val WORK_FILES = listOf("backup-in.xtlib", "library-in.xtlib", "backup-out.xtlib", "library-out.xtlib", "backup-out.xtb",
        "backup-received.xtb", "backup-picked.xtb", "library-export.xtlib", "library-import.db", "library-pack.db")

    /** fd26 (9 Dec): at each start, work files more than an hour old go (a cancelled restore left its file behind). */
    fun tidy(context: Context) {
        val old = System.currentTimeMillis() - 3_600_000L
        for (n in WORK_FILES) File(context.cacheDir, n).takeIf { it.isFile && it.lastModified() < old }?.delete()
    }

    /**
     * The backup in [file] (v3 in pieces, v2, or an old plain one). Throws [BackupFormat.WrongSecret]
     * when the code or password doesn't open it. Call off the screen's thread: a library takes seconds.
     */
    fun openFile(context: Context, file: File, secret: String?): Incoming {
        if (BackupFormat.isV3(head(file))) {
            val lib = incomingLibrary(context)
            lib.delete()
            val (json, hasLib) = file.inputStream().buffered(64 * 1024).use { i -> BackupFormat.readV3(i, secret) { lib.outputStream().buffered(64 * 1024) } }
            if (json == null) { lib.delete(); throw IOException("This is library data, not a backup: restore it in Settings, Library data") }
            val root = BackupFormat.parseRoot(json)
            return Incoming(root.files, lib.takeIf { hasLib }, root.created)
        }
        val bytes = file.readBytes()
        val plain = if (BackupFormat.header(bytes) == null) bytes else BackupFormat.openV2(bytes, secret)
        val root = BackupFormat.parseRoot(plain)
        // A 2.5 backup with the library: the database inside it, as it was.
        val lib = root.library?.let { b -> incomingLibrary(context).also { it.writeBytes(b) } }
        return Incoming(root.files, lib, root.created)
    }

    /**
     * Library data sent from another TV ([file], locked with [secret]): the library file, ready for
     * [Library.import]. A 2.5 TV sends it in one piece, 3.0 in pieces.
     */
    fun openLibrary(context: Context, file: File, secret: String?): File {
        val out = File(context.cacheDir, "library-in.xtlib")
        out.delete()
        if (BackupFormat.isV3(head(file))) {
            val (_, has) = file.inputStream().buffered(64 * 1024).use { i -> BackupFormat.readV3(i, secret) { out.outputStream().buffered(64 * 1024) } }
            if (!has) throw IOException("That wasn't library data.")
        } else out.writeBytes(BackupFormat.openV2(file.readBytes(), secret))
        if (!Library.looksLikeLibrary(out)) { out.delete(); throw IOException("That wasn't library data.") }
        return out
    }

    private fun playlistsIn(files: JSONObject): List<Playlist> {
        val text = files.optJSONObject(GLOBAL)?.optJSONObject("playlists")?.optString("v") ?: return emptyList()
        return runCatching { JSONArray(text) }.getOrNull()?.let { arr -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::playlistFromJson) } } ?: emptyList()
    }

    /** Each playlist's data in a backup: its own file, or (the oldest single login) the data keys of the settings file. */
    private fun playlistDataSources(files: JSONObject): List<Pair<Playlist, JSONObject>> = playlistsIn(files).mapNotNull { p ->
        if (p.id == LEGACY_ID) files.optJSONObject(GLOBAL)?.let { g -> p to filtered(g) { DATA_KEY.matches(it) } }
        else files.optJSONObject("playlist_${p.id}")?.let { p to it }
    }

    private fun filesOnly(files: JSONObject, ids: Set<String>): JSONObject {
        val chosen = playlistsIn(files).filter { it.id in ids }
        val g = JSONObject((files.optJSONObject(GLOBAL) ?: JSONObject()).toString())
        g.put("playlists", JSONObject().put("t", "s").put("v", JSONArray().also { arr -> chosen.forEach { arr.put(it.toJson()) } }.toString()))
        if (LEGACY_ID !in ids) for (k in g.keys().asSequence().toList()) if (DATA_KEY.matches(k)) g.remove(k)
        val out = JSONObject().put(GLOBAL, g)
        for (p in chosen) if (p.id != LEGACY_ID) files.optJSONObject("playlist_${p.id}")?.let { out.put("playlist_${p.id}", it) }
        // The stores 3.0 added: only the chosen playlists' entries.
        for (name in BackupFormat.EXTRA_STORES) files.optJSONObject(name)?.let { out.put(name, if (name in BackupFormat.PER_PLAYLIST_STORES) filtered(it) { k -> BackupFormat.extraBelongs(k, ids) } else it) }
        return out
    }

    private fun filtered(o: JSONObject, keep: (String) -> Boolean): JSONObject {
        val out = JSONObject()
        for (k in o.keys()) if (keep(k)) out.put(k, o.get(k))
        return out
    }

    // ---- Making a backup ----

    private fun typedFile(context: Context, name: String): JSONObject {
        val entries = JSONObject()
        for ((key, value) in Stores.open(context, name).all) {
            if (!BackupFormat.keepKey(key)) continue
            val typed = when (value) {
                is String -> JSONObject().put("t", "s").put("v", value)
                is Boolean -> JSONObject().put("t", "b").put("v", value)
                is Int -> JSONObject().put("t", "i").put("v", value)
                is Long -> JSONObject().put("t", "l").put("v", value)
                is Float -> JSONObject().put("t", "f").put("v", value.toDouble())
                is Set<*> -> JSONObject().put("t", "set").put("v", JSONArray(value.map { it.toString() }))
                else -> null
            }
            if (typed != null) entries.put(key, typed)
        }
        return entries
    }

    private fun currentFiles(context: Context): JSONObject {
        val files = JSONObject()
        for (name in listOf(GLOBAL) + Prefs(context).playlists().filter { it.id != LEGACY_ID }.map { "playlist_${it.id}" } + BackupFormat.EXTRA_STORES) {
            files.put(name, typedFile(context, name))
        }
        return files
    }

    /** This TV's backup settings, unlocked (the library is not in here: [write] adds it). */
    fun make(context: Context, ids: Set<String>? = null): ByteArray =
        BackupFormat.rootJson(currentFiles(context).let { if (ids == null) it else filesOnly(it, ids) }, System.currentTimeMillis())

    /**
     * This TV's backup, locked, into [out]. Without the library: one piece (2.5 can read it). With
     * it: in pieces, the library packed (about a third of its size on the TV). Call off the screen's thread.
     */
    fun write(context: Context, out: File, includeLibrary: Boolean, ids: Set<String>?, lock: Lock, secret: String?) {
        val json = make(context, ids)
        if (!includeLibrary) { out.writeBytes(seal(json, lock, secret)); return }
        val lib = File(context.cacheDir, "backup-out.xtlib")
        try {
            Library.writePacked(context, lib)
            out.outputStream().buffered(64 * 1024).use { o -> lib.inputStream().buffered(64 * 1024).use { i -> BackupFormat.writeV3(o, lock, secret, json, i) } }
        } finally {
            lib.delete()
        }
    }

    /** This TV's library data alone, locked (a transfer code for another TV), into [out]. */
    fun writeLibrary(context: Context, out: File, lock: Lock, secret: String?) {
        val lib = File(context.cacheDir, "library-out.xtlib")
        try {
            Library.writePacked(context, lib)
            out.outputStream().buffered(64 * 1024).use { o -> lib.inputStream().buffered(64 * 1024).use { i -> BackupFormat.writeV3(o, lock, secret, null, i) } }
        } finally {
            lib.delete()
        }
    }

    /** This TV as a backup would hold it, for the Backup window. */
    fun current(context: Context): Incoming = Incoming(currentFiles(context), null, 0)

    // ---- Restoring ----

    /** What restoring asks first: the settings question, and playlists whose login differs on each side. */
    class Questions(val settingsDiffer: Boolean, val loginConflicts: List<Pair<Playlist, Playlist>>)

    class Result(
        val replaced: Boolean,
        val playlistsAdded: Int = 0,
        val favouritesAdded: Int = 0,
        val watchedAdded: Int = 0,
        val placesUpdated: Int = 0,
        val settingsUsed: Boolean = false,
        val playlists: Int = 0,
    ) {
        fun lines(): List<String> = if (replaced) listOf("This TV now matches the backup", "$playlists playlist${if (playlists == 1) "" else "s"}") else listOfNotNull(
            "+$playlistsAdded playlist${if (playlistsAdded == 1) "" else "s"}".takeIf { playlistsAdded > 0 },
            "+$favouritesAdded favourite${if (favouritesAdded == 1) "" else "s"}".takeIf { favouritesAdded > 0 },
            "+$watchedAdded watched mark${if (watchedAdded == 1) "" else "s"}".takeIf { watchedAdded > 0 },
            "$placesUpdated place${if (placesUpdated == 1) "" else "s"} in titles updated (newer)".takeIf { placesUpdated > 0 },
            "Settings from the backup".takeIf { settingsUsed },
        ).ifEmpty { listOf("Nothing new: this TV already had everything in the backup") }
    }

    private fun sameLogin(a: Playlist, b: Playlist) = a.base.trimEnd('/').equals(b.base.trimEnd('/'), true) && a.username == b.username

    /** The playlist on this TV that a backup's playlist is: the same id, or the same server and username. */
    private fun match(tv: List<Playlist>, b: Playlist): Playlist? = tv.firstOrNull { it.id == b.id } ?: tv.firstOrNull { sameLogin(it, b) }

    private fun settingsOf(files: JSONObject): JSONObject = filtered(files.optJSONObject(GLOBAL) ?: JSONObject()) { it !in GLOBAL_STATE && !DATA_KEY.matches(it) && !NEVER.matches(it) && !QUIET.matches(it) }

    fun questions(context: Context, inc: Incoming): Questions {
        val tvSettings = settingsOf(currentFiles(context))
        val bk = settingsOf(inc.files)
        val differ = bk.keys().asSequence().any { k -> tvSettings.optJSONObject(k)?.toString() != bk.optJSONObject(k)?.toString() }
        val tv = Prefs(context).playlists()
        val conflicts = inc.playlists.mapNotNull { b ->
            match(tv, b)?.takeIf { t -> t.base != b.base || t.username != b.username || t.password != b.password }?.let { it to b }
        }
        return Questions(differ, conflicts)
    }

    /** Throws when the store did not take it (a library that could not be written): the restore stops, and says so. */
    private fun writeTyped(context: Context, name: String, entries: JSONObject, clear: Boolean) {
        val editor = Stores.open(context, name).edit()
        if (clear) editor.clear()
        for (key in entries.keys()) putTyped(editor, key, entries.optJSONObject(key) ?: continue)
        if (!editor.commit()) throw IOException(NOT_SAVED)
    }

    private const val NOT_SAVED = "Part of the backup couldn't be saved. Choose Undo restore to go back, then try again."

    /**
     * fd26 (9 Dec): nothing is restored, and no "before" copy is kept, while Glint's library can't be read: the copy
     * would hold empty favourites and progress, and Undo would later put those back over the real ones.
     */
    private fun requireReadable(context: Context) {
        val names = Prefs(context).playlists().filter { it.id != LEGACY_ID }.map { "playlist_${it.id}" } + BackupFormat.EXTRA_STORES
        if (!Stores.readable(context, names)) throw IOException("Glint's library couldn't be read just now. Nothing was changed. Try again in a moment.")
    }

    private fun putTyped(editor: android.content.SharedPreferences.Editor, key: String, typed: JSONObject) {
        when (typed.optString("t")) {
            "s" -> editor.putString(key, typed.optString("v"))
            "b" -> editor.putBoolean(key, typed.optBoolean("v"))
            "i" -> editor.putInt(key, typed.optInt("v"))
            "l" -> editor.putLong(key, typed.optLong("v"))
            "f" -> editor.putFloat(key, typed.optDouble("v").toFloat())
            "set" -> {
                val arr = typed.optJSONArray("v") ?: JSONArray()
                editor.putStringSet(key, (0 until arr.length()).map { arr.optString(it) }.toSet())
            }
        }
    }

    /** Replace: this TV becomes the backup (after saving how it was, for Undo). */
    fun replace(context: Context, inc: Incoming): Result {
        requireReadable(context)
        saveUndo(context, inc.hasLibrary)
        replaceFiles(context, inc.files)
        return Result(replaced = true, playlists = Prefs(context).playlists().size)
    }

    private fun replaceFiles(context: Context, files: JSONObject) {
        for (p in Prefs(context).playlists()) {
            if (p.id != LEGACY_ID && !Stores.open(context, "playlist_${p.id}").edit().clear().commit()) throw IOException(NOT_SAVED)
        }
        // This TV's own entries (report notes, home screen entries, the PIN) stay; an older backup's are not taken.
        val own = context.getSharedPreferences(GLOBAL, Context.MODE_PRIVATE).all.filterKeys { NEVER.matches(it) }
        for (name in files.keys().asSequence().filter { it == GLOBAL || PLAYLIST_FILE.matches(it) }.toList()) {
            val entries = files.optJSONObject(name) ?: continue
            writeTyped(context, name, if (name == GLOBAL) filtered(entries) { !NEVER.matches(it) } else entries, clear = true)
        }
        addExtras(context, files)
        context.getSharedPreferences(GLOBAL, Context.MODE_PRIVATE).edit().apply {
            for ((k, v) in own) when (v) {
                is String -> putString(k, v); is Boolean -> putBoolean(k, v); is Int -> putInt(k, v)
                is Long -> putLong(k, v); is Float -> putFloat(k, v)
                is Set<*> -> putStringSet(k, v.map { it.toString() }.toSet())
            }
        }.commit()
        Session.clear()
    }

    /**
     * Merge: only adds. Favourites, watched marks, hidden categories and Not interested from both; for each
     * title the newest place wins (this TV's when no time was saved); missing playlists are added.
     * [useBackupSettings]: the answer to the settings question; [useBackupLogin]: backup playlist ids whose login wins.
     */
    fun merge(context: Context, inc: Incoming, useBackupSettings: Boolean, useBackupLogin: Set<String>): Result {
        requireReadable(context)
        saveUndo(context, inc.hasLibrary)
        val prefs = Prefs(context)
        val tvList = prefs.playlists().toMutableList()
        var added = 0
        var fav = 0
        var watched = 0
        var places = 0
        for ((b, data) in playlistDataSources(inc.files) + inc.playlists.filter { p -> playlistDataSources(inc.files).none { it.first.id == p.id } }.map { it to JSONObject() }) {
            val t = match(tvList, b)
            val targetId: String
            if (t == null) {
                targetId = if (tvList.any { it.id == b.id } || b.id == LEGACY_ID) System.currentTimeMillis().toString(36) + added else b.id
                tvList.add(b.copy(id = targetId))
                added++
            } else {
                targetId = t.id
                if (b.id in useBackupLogin) {
                    val i = tvList.indexOfFirst { it.id == t.id }
                    tvList[i] = t.copy(base = b.base, username = b.username, password = b.password)
                }
            }
            val name = if (targetId == LEGACY_ID) GLOBAL else "playlist_$targetId"
            val counts = mergeData(context, name, data)
            fav += counts[0]; watched += counts[1]; places += counts[2]
        }
        // The playlists list itself (kept in the settings file).
        val arr = JSONArray()
        tvList.forEach { arr.put(it.toJson()) }
        context.getSharedPreferences(GLOBAL, Context.MODE_PRIVATE).edit().putString("playlists", arr.toString()).commit()
        if (useBackupSettings) writeTyped(context, GLOBAL, settingsOf(inc.files), clear = false)
        // Avatars of playlists this TV didn't have.
        val tvGlobal = context.getSharedPreferences(GLOBAL, Context.MODE_PRIVATE)
        writeTyped(context, GLOBAL, filtered(inc.files.optJSONObject(GLOBAL) ?: JSONObject()) { QUIET.matches(it) && !tvGlobal.contains(it) && !NEVER.matches(it) }, clear = false)
        addExtras(context, inc.files)
        Session.clear()
        return Result(false, added, fav, watched, places, useBackupSettings)
    }

    /**
     * The stores 3.0 added ([BackupFormat.EXTRA_STORES]): what this TV lacks is added, nothing is
     * removed or changed (Merge, Replace and Undo alike: they are keyed by episode or playlist, and a
     * 2.5 backup has none of them).
     */
    private fun addExtras(context: Context, files: JSONObject) {
        for (name in BackupFormat.EXTRA_STORES) {
            val bk = files.optJSONObject(name) ?: continue
            val sp = Stores.open(context, name)
            writeTyped(context, name, filtered(bk) { !sp.contains(it) }, clear = false)
        }
    }

    /** One playlist's data from the backup into this TV's file. Returns [favourites added, watched added, places updated]. */
    private fun mergeData(context: Context, name: String, bk: JSONObject): IntArray {
        val sp = Stores.open(context, name)
        val tv = typedFile(context, name)
        val editor = sp.edit()
        var fav = 0
        var watched = 0
        var places = 0
        val winners = HashMap<String, Long>() // continue key -> position from the backup (it was newer)
        for (key in bk.keys()) {
            val b = bk.optJSONObject(key) ?: continue
            val t = tv.optJSONObject(key)
            when {
                key.startsWith("favorites_") -> {
                    val have = runCatching { JSONArray(t?.optString("v") ?: "[]") }.getOrDefault(JSONArray())
                    val incoming = runCatching { JSONArray(b.optString("v")) }.getOrDefault(JSONArray())
                    fav += BackupMerge.favourites(have, incoming)
                    editor.putString(key, have.toString())
                }
                key == "continue" -> {
                    val have = runCatching { JSONArray(t?.optString("v") ?: "[]") }.getOrDefault(JSONArray())
                    val incoming = runCatching { JSONArray(b.optString("v")) }.getOrDefault(JSONArray())
                    val (merged, newer) = BackupMerge.places(have, incoming)
                    winners.putAll(newer)
                    places += newer.size
                    editor.putString(key, merged.toString())
                }
                b.optString("t") == "set" -> {
                    val have = HashSet<String>()
                    t?.optJSONArray("v")?.let { a -> for (i in 0 until a.length()) have.add(a.optString(i)) }
                    val before = have.size
                    b.optJSONArray("v")?.let { a -> for (i in 0 until a.length()) have.add(a.optString(i)) }
                    if (key == "watched") watched += have.size - before
                    editor.putStringSet(key, have)
                }
                key.startsWith("series_seen_") -> if (t == null || b.optLong("v") > t.optLong("v")) editor.putLong(key, b.optLong("v"))
                key.startsWith("pos_") -> if (t == null) { putTyped(editor, key, b); places++ }
                else -> if (t == null) putTyped(editor, key, b)
            }
        }
        // The newer place in a title also moves its resume point.
        for ((k, pos) in winners) if (pos > 0) editor.putLong("pos_$k", pos)
        if (!editor.commit()) throw IOException(NOT_SAVED)
        return intArrayOf(fav, watched, places)
    }

    // ---- Undo last restore ----

    private fun undoFile(context: Context) = File(context.filesDir, "restore-undo.xtb")

    fun hasUndo(context: Context) = undoFile(context).exists()

    /** This TV as it was before a restore (locked with the app's key: it holds the logins). */
    private fun saveUndo(context: Context, libraryToo: Boolean) {
        val root = JSONObject().put("app", "xtream-tv-player").put("version", 2).put("created", System.currentTimeMillis())
            .put("files", currentFiles(context)).put("libraryUndo", libraryToo)
        undoFile(context).writeBytes(seal(root.toString().toByteArray(), Lock.NONE, null))
    }

    /** Puts this TV back as it was before the last restore. */
    fun undo(context: Context): Boolean {
        val f = undoFile(context)
        if (!f.exists()) return false
        val plain = BackupFormat.openV2(f.readBytes(), null)
        val inc = BackupFormat.parseRoot(plain)
        val root = runCatching { JSONObject(String(plain, Charsets.UTF_8)) }.getOrNull()
        val libraryToo = root?.optBoolean("libraryUndo") ?: false
        val madeAt = root?.optLong("created") ?: Long.MAX_VALUE
        requireReadable(context)
        // Playlists added by the restore go with their data.
        val keep = playlistsIn(inc.files).map { it.id }.toSet()
        for (p in Prefs(context).playlists()) if (p.id !in keep && p.id != LEGACY_ID) {
            if (!Stores.open(context, "playlist_${p.id}").edit().clear().commit()) throw IOException(NOT_SAVED)
        }
        replaceFiles(context, inc.files)
        // Only the library copy this restore made (fd26, 9 Dec: a daily update's copy would take the library back a day).
        if (libraryToo && Library.undoIsRestoreSince(context, madeAt)) runCatching { Library.undo(context) }
        f.delete()
        Diag.log("backup", "last restore undone")
        return true
    }
}
