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
        out.append("Storage use: TV free ${freeBytes(context) / MB} MB · Glint ${total / MB} MB\n")
        val big = parts.filter { it.bytes >= MB }.take(14)
        big.forEach { out.append("  ${it.name}: ${it.bytes / MB} MB (${it.bytes * 100 / total}%)\n") }
        val rest = total - big.sumOf { it.bytes }
        if (rest >= MB) out.append("  everything else: ${rest / MB} MB\n")
        prefs(context).getString(LAST_CHECK, null)?.let { out.append("  last update room check: $it\n") }
        return out.toString()
    }

    const val LAST_CHECK = "update_room_check"
    fun prefs(context: Context) = context.applicationContext.getSharedPreferences("xtream", Context.MODE_PRIVATE)
    fun noteCheck(context: Context, text: String) { prefs(context).edit().putString(LAST_CHECK, text).apply(); Diag.log("update", "room check: $text") }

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
}
