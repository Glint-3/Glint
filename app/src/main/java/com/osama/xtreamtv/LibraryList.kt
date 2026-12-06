package com.osama.xtreamtv

import android.content.Context
import android.os.SystemClock
import java.io.File

/**
 * The complete name list (format 2) on this TV (6 Dec 2026, plan "the app is the worker", step 3).
 *
 * [ensure] fetches the signed manifest2.json beside the family library's manifest; when the TV holds no whole list,
 * or an older one, it downloads the list's files (names, posters, facts: about 35 MB) with the library's own
 * checked downloader, takes them into titles.db ([Format2Store.install]) and deletes the files. The matching
 * switches to the list by itself once it is whole ([Clues]). A list older than the one held is never taken
 * (no going back). Any failure leaves the TV as it was; the next daily update tries again.
 *
 * Logs sizes and times only, never the code, the folder or an address.
 */
object LibraryList {
    private const val TAG = "GlintLibrary"

    class Result(val took: Boolean, val version: Int, val bytes: Long = 0, val downloadMs: Long = 0, val takeInMs: Long = 0)

    fun dir(filesDir: File) = File(filesDir, "library-list")

    /** Room for the files plus about as much again inside titles.db (the blobs as they came), plus the room kept. */
    fun roomNeeded(m: Format2Store.Manifest): Long = m.firstBytes * 2

    @Synchronized
    fun ensure(
        app: Context, server: String, code: String,
        paused: () -> Boolean = { false }, cancelled: () -> Boolean = { false },
        progress: (Long, Long) -> Unit = { _, _ -> },
    ): Result {
        val db = Ratings.db.writableDatabase
        // Versions count per family folder: another family's list is replaced whatever its number (the code stays the
        // TV's own choice; a TV that lets go of its code keeps what it has, as the library does).
        val sp = app.getSharedPreferences("library", Context.MODE_PRIVATE)
        val folder = LibraryCode.folderOf(code)
        val have = if (sp.getString("list_folder", null) == folder) Format2Store.version(db) else 0
        val m = LibraryFetch.manifest2(server, code)
        if (m.version <= have) return Result(false, have)   // whole and current (or the address serves an older one)
        if (m.nameRule != Harvest.NAME_RULE_VERSION) {
            // Keys made with another name rule would not meet this app's keys: wait for the matching list.
            if (BuildConfig.GLINT_TEST) android.util.Log.i(TAG, "list v${m.version}: name rule ${m.nameRule}, this app ${Harvest.NAME_RULE_VERSION}; not taken")
            return Result(false, have)
        }
        val dir = dir(app.filesDir)
        if (!LibraryFetch.roomOk(dir, roomNeeded(m))) throw LibraryFetch.Problem(LibraryFetch.Problem.Kind.NO_ROOM, "list needs ${roomNeeded(m) / 1_048_576} MB")
        val t0 = SystemClock.uptimeMillis()
        LibraryFetch.downloadFiles(server, code, m.first, m.sizes, dir, paused, cancelled, progress)
        val t1 = SystemClock.uptimeMillis()
        try {
            HeavyGate.run("library list") { Format2Store.install(db, dir, m, keepGoing = { !cancelled() }) }
        } finally {
            // The files are done with either way: inside titles.db now, or taken again whole next time.
            dir.deleteRecursively()
        }
        sp.edit().putString("list_folder", folder).apply()
        val r = Result(true, m.version, m.firstBytes, t1 - t0, SystemClock.uptimeMillis() - t1)
        Diag.log("library", "name list v${r.version}: ${r.bytes / 1_048_576} MB in ${r.downloadMs / 1000} s, taken in ${r.takeInMs / 1000} s")
        if (BuildConfig.GLINT_TEST) android.util.Log.i(TAG, "name list v${r.version}: ${r.bytes / 1_048_576} MB in ${r.downloadMs} ms, taken in ${r.takeInMs} ms")
        return r
    }

    /** Test builds and Library.clear: the list goes. */
    fun forget(app: Context) {
        app.getSharedPreferences("library", Context.MODE_PRIVATE).edit().remove("list_folder").apply()
        runCatching { Format2Store.clear(Ratings.db.writableDatabase) }
        runCatching { dir(app.filesDir).deleteRecursively() }
    }
}
