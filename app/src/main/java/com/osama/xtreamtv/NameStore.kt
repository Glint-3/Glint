package com.osama.xtreamtv

import java.io.File
import java.util.zip.CRC32

/**
 * The cleaned names of a playlist's movies and series, kept between starts (owner's idea, 2 Dec): a start cleans only
 * the titles that are new or renamed. What is kept is each name's cleaned form and nothing else: which titles are one
 * work is worked out from the whole list every time it changes ([Works.index]), so a new copy still joins its work.
 *
 * One small file per playlist and kind, in the cache folder (it can always be made again). Made by another version of
 * Glint (its rules may differ), cut short or damaged, it is not used.
 */
internal object NameStore {
    private const val FORM = "names1"

    /** The folder; set by the tests. */
    @Volatile var dirForTests: File? = null

    private fun dir(): File? = dirForTests ?: runCatching { File(XtreamApp.context.cacheDir, "names") }.getOrNull()

    fun file(playlist: String, type: ContentType): File? =
        dir()?.let { File(it, "names_" + playlist.replace(Regex("[^A-Za-z0-9_-]"), "_") + "_" + type.name + ".tsv") }

    /** The kept names (what was asked, and its answer), or null when there is nothing that can be trusted. */
    fun read(f: File, version: Int): HashMap<String, String>? {
        if (!f.exists()) return null
        return runCatching { f.bufferedReader().use { r -> parse(r, version) } }.getOrNull()
    }

    private fun parse(r: java.io.BufferedReader, version: Int): HashMap<String, String>? {
        val head = r.readLine()?.split('\t') ?: return null
        if (head.size < 4 || head[0] != FORM || head[1] != version.toString()) return null
        val count = head[2].toInt()
        val out = HashMap<String, String>(count * 4 / 3 + 16)
        val crc = CRC32()
        while (true) {
            val line = r.readLine() ?: break
            crc.update(line.toByteArray(Charsets.UTF_8))
            val at = line.indexOf('\t')
            if (at < 0) return null
            out[line.substring(0, at)] = line.substring(at + 1)
        }
        return out.takeIf { it.size == count && crc.value == head[3].toLong() }
    }

    /** Written beside and renamed when whole: a write cut short never leaves half a file that reads as one. */
    fun write(f: File, version: Int, names: Map<String, String>): Boolean = runCatching {
        val lines = names.entries.mapNotNull { (k, v) -> if (bad(k) || bad(v)) null else "$k\t$v" }
        val crc = CRC32()
        for (l in lines) crc.update(l.toByteArray(Charsets.UTF_8))
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.bufferedWriter().use { w ->
            w.write("$FORM\t$version\t${lines.size}\t${crc.value}\n")
            for (l in lines) { w.write(l); w.write("\n") }
        }
        if (tmp.renameTo(f)) true else { f.delete(); tmp.renameTo(f) }
    }.getOrDefault(false)

    /** A name with a tab or a line end in it is cleaned each time, not kept (the file is one line per name). */
    fun bad(s: String) = s.any { it == '\t' || it == '\n' || it == '\r' }

    /** A playlist was removed: its names go too. */
    fun forget(playlist: String) { for (t in ContentType.values()) runCatching { file(playlist, t)?.delete() } }
}
