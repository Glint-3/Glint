package com.osama.xtreamtv

import android.content.Context
import java.io.File

/**
 * What a cut-short backup, library file or update leaves in the cache folder, taken away a while after a start
 * (code check fd31: nothing removed them, and a backup holds logins). Only these names, only untouched for a day;
 * never an undo copy, and nothing that cannot be made or asked for again.
 */
internal object TempFiles {
    private const val DAY_MS = 86_400_000L
    private val MADE = Regex("^(backup-(out|in|received|picked)|library-(in|out|pack|share|export|import|from-test))\\.(xtb|xtlib|db)(\\.db|\\.part|-journal|-wal|-shm)*$")
    private val UPDATE_PART = Regex("^xtream-tv-player-\\d+\\.apk\\.part$")

    fun leftover(name: String, ageMs: Long) = ageMs > DAY_MS && (MADE.matches(name) || UPDATE_PART.matches(name))

    private val UPDATE_FILE = Regex("^xtream-tv-player-(\\d+)\\.apk$")

    /** An update's file whose build is the one running, or older: installed, so done with (owner's TV, 17 Dec: 12 MB left). */
    fun installedUpdate(name: String, runningBuild: Int): Boolean =
        UPDATE_FILE.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()?.let { it <= runningBuild } ?: false

    /** Little room: under this much free above what Android keeps for itself. */
    const val TIGHT_MB = 300L
    /** The trailer player's saved files are cleared at a start when they are over this and room is tight. */
    const val WEB_KEEP_MB = 8L

    fun tight(freeMb: Long, reserveMb: Long): Boolean = freeMb >= 0 && freeMb - reserveMb.coerceAtLeast(0) < TIGHT_MB

    /**
     * At a start, before any trailer player exists, off the screen's thread: on a TV with little room the trailer
     * player's saved files go when they have grown (owner's TV: 4 MB on 14 Dec, 14 MB on 17 Dec; they come again
     * as trailers play).
     */
    fun trimAtStart(app: Context) {
        val mb = 1024L * 1024
        val free = runCatching { StorageUse.freeBytes(app) / mb }.getOrDefault(-1L)
        val reserve = runCatching { StorageUse.reserveBytes(app) / mb }.getOrDefault(0L)
        if (!tight(free, reserve)) return
        val web = File(app.cacheDir ?: return, "WebView")
        val size = StorageUse.size(web)
        if (size > WEB_KEEP_MB * mb && web.deleteRecursively()) Diag.log("storage", "trailer player's saved files cleared: ${size / mb} MB (little room)")
    }

    /** The folders of saved lists no playlist on this TV uses any more. With no playlist known, none. */
    fun unusedLists(folders: Map<String, Long>, used: Set<String>): List<String> =
        if (used.isEmpty()) emptyList() else folders.filter { (name, age) -> name !in used && age > DAY_MS }.keys.toList()

    /** Off the screen's thread. */
    fun sweep(app: Context) {
        val now = System.currentTimeMillis()
        val cache = app.cacheDir ?: return
        val old = (cache.listFiles().orEmpty().toList() + File(cache, "updates").listFiles().orEmpty().toList())
            .filter { it.isFile && (leftover(it.name, now - it.lastModified()) || installedUpdate(it.name, BuildConfig.VERSION_CODE)) }
        val lists = File(cache, "lists")
        val used = Prefs(app).playlists().map { XtreamApi(it.toAccount()).listId }.toSet()
        val folders = lists.listFiles().orEmpty().filter { it.isDirectory }
            .associate { d -> d.name to now - ((d.listFiles().orEmpty().map { it.lastModified() } + d.lastModified()).maxOrNull() ?: now) }
        val gone = unusedLists(folders, used)
        old.forEach { it.delete() }
        gone.forEach { File(lists, it).deleteRecursively() }
        if (old.isNotEmpty() || gone.isNotEmpty()) Diag.log("storage", "left-over files removed: ${old.size}, unused list folders: ${gone.size}")
    }
}
