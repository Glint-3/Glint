package com.osama.xtreamtv

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.Inflater

/**
 * The library's complete packed name list, format 2 (keeper/FORMAT.md "Format 2", frozen 6 Dec 2026).
 *
 * Every library film's name keys, poster codes and facts, in 4096 groups per part. A group is one zlib blob of
 * sorted lines; the TV keeps each blob as it came and unpacks only the group a question needs (a small cache
 * keeps the last ones). Where the blobs come from is the caller's: shard files in the tests, a table of
 * titles.db on the TV.
 */
object Format2 {
    const val GROUPS = 4096
    const val SHARDS = 16
    const val FORMAT = 2

    enum class Part(val letter: Char) { NAMES('N'), POSTERS('P'), FACTS('F'), PLAIN('T') }

    private val WORDS = object : ThreadLocal<IntArray>() { override fun initialValue() = IntArray(80) }

    /**
     * The first 4 bytes of SHA-1 of [text]. Worked out here: a library day asks for some 300,000 of them, each a few letters
     * long, and the system's own takes several calls out of the app for each (25 Dec).
     */
    internal fun sha1Start(text: ByteArray): Int {
        val w = WORDS.get()!!
        var h0 = 0x67452301; var h1 = 0xEFCDAB89.toInt(); var h2 = 0x98BADCFE.toInt(); var h3 = 0x10325476; var h4 = 0xC3D2E1F0.toInt()
        val n = text.size
        val blocks = (n + 8) / 64 + 1
        for (b in 0 until blocks) {
            for (i in 0 until 16) {
                var x = 0
                for (j in 0 until 4) {
                    val at = b * 64 + i * 4 + j
                    x = (x shl 8) or (if (at < n) text[at].toInt() and 0xFF else if (at == n) 0x80 else 0)
                }
                w[i] = x
            }
            if (b == blocks - 1) { w[14] = n ushr 29; w[15] = n shl 3 }
            for (i in 16 until 80) w[i] = (w[i - 3] xor w[i - 8] xor w[i - 14] xor w[i - 16]).rotateLeft(1)
            var a = h0; var bb = h1; var c = h2; var d = h3; var e = h4
            for (i in 0 until 80) {
                val f = if (i < 20) ((bb and c) or (bb.inv() and d)) + 0x5A827999
                    else if (i < 40) (bb xor c xor d) + 0x6ED9EBA1
                    else if (i < 60) ((bb and c) or (bb and d) or (c and d)) + 0x8F1BBCDC.toInt()
                    else (bb xor c xor d) + 0xCA62C1D6.toInt()
                val t = a.rotateLeft(5) + f + e + w[i]
                e = d; d = c; c = bb.rotateLeft(30); bb = a; a = t
            }
            h0 += a; h1 += bb; h2 += c; h3 += d; h4 += e
        }
        return h0
    }

    /** sha1(text), first 4 bytes big-endian unsigned, mod 4096. Text: the full name key ("MOVIE|dune"), a poster code or a film id. */
    fun group(text: String): Int = ((sha1Start(text.toByteArray(Charsets.UTF_8)).toLong() and 0xFFFFFFFFL) % GROUPS).toInt()

    /** The groups of one shard file: group -> its zlib bytes. Refuses a file of another part or format. */
    fun readShard(bytes: ByteArray, part: Part): Map<Int, ByteArray> {
        require(bytes.size >= 6 && String(bytes, 0, 4, Charsets.US_ASCII) == "GLX2") { "not a format 2 file" }
        require(bytes[4].toInt().toChar() == part.letter) { "part ${bytes[4].toInt().toChar()}, wanted ${part.letter}" }
        require(bytes[5].toInt() == FORMAT) { "format ${bytes[5]}" }
        val out = HashMap<Int, ByteArray>()
        var i = 6
        while (i < bytes.size) {
            require(i + 6 <= bytes.size) { "cut record at $i" }
            val g = ((bytes[i].toInt() and 0xFF) shl 8) or (bytes[i + 1].toInt() and 0xFF)
            val len = ((bytes[i + 2].toLong() and 0xFF) shl 24) or ((bytes[i + 3].toLong() and 0xFF) shl 16) or
                ((bytes[i + 4].toLong() and 0xFF) shl 8) or (bytes[i + 5].toLong() and 0xFF)
            i += 6
            require(g < GROUPS && len >= 0 && i + len <= bytes.size) { "bad record at ${i - 6}" }
            out[g] = bytes.copyOfRange(i, i + len.toInt())
            i += len.toInt()
        }
        return out
    }

    fun inflate(z: ByteArray): String {
        val inf = Inflater()
        try {
            inf.setInput(z)
            val out = ByteArrayOutputStream(z.size * 4)
            val buf = ByteArray(16 * 1024)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) error("cut zlib data")
                out.write(buf, 0, n)
            }
            return out.toString("UTF-8")
        } finally { inf.end() }
    }

    /** A card's check value: the first 8 bytes of SHA-256 of the line as served, 16 hex letters. */
    fun cardCheck(line: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(line.toByteArray(Charsets.UTF_8))
        val out = CharArray(16)
        for (i in 0 until 8) { val v = d[i].toInt() and 0xFF; out[i * 2] = HEX[v ushr 4]; out[i * 2 + 1] = HEX[v and 15] }
        return String(out)
    }
    private const val HEX = "0123456789abcdef"

    /** "m603" -> "tmdb/movie/603", "s1399" -> "tmdb/show/1399"; null for anything else. */
    fun refOf(id: String): String? {
        val n = id.drop(1).takeIf { it.isNotEmpty() && it.all(Char::isDigit) } ?: return null
        return when (id[0]) { 'm' -> "tmdb/movie/$n"; 's' -> "tmdb/show/$n"; else -> null }
    }

    /** The reverse of [refOf]; null for a ref that is not one of TMDB's films or shows. */
    fun idOf(ref: String): String? = when {
        ref.startsWith("tmdb/movie/") -> "m" + ref.removePrefix("tmdb/movie/")
        ref.startsWith("tmdb/show/") -> "s" + ref.removePrefix("tmdb/show/")
        else -> null
    }?.takeIf { it.length > 1 && it.drop(1).all(Char::isDigit) }
}

/** One film's facts from the packed list. 0 = unknown. */
class PackedFacts(val year: Int, val rating: Int, val minutes: Int, val card: String)

/**
 * The packed list as a [ClueSource]. [blob] gives one group's zlib bytes, or null when that group is empty.
 * [nameRuleOk] false (the list was keyed with another name rule than this app's): names answer nothing,
 * posters and facts still do (manifest "name_rule").
 */
class PackedClues(
    private val blob: (Format2.Part, Int) -> ByteArray?,
    private val nameRuleOk: Boolean = true,
    cacheGroups: Int = 96,
    /** The day files read since the list's base day ([PackedLayer]): a film there replaces the list's lines of it. */
    private val layer: PackedLayer.Layer? = null,
) : ClueSource {
    private class NameLine(val id: String, val sure: Int)

    /** Measuring only: groups unpacked per part, and the time it took. */
    val misses = IntArray(Format2.Part.values().size)
    @Volatile var missNanos = 0L

    private val cache = object : LinkedHashMap<Int, Any>(cacheGroups, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Any>?) = size > cacheGroups
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> group(part: Format2.Part, g: Int, parse: (String) -> T): T {
        val key = part.ordinal * Format2.GROUPS + g
        synchronized(cache) { cache[key]?.let { return it as T } }
        val t0 = System.nanoTime()
        val base = blob(part, g)?.let(Format2::inflate) ?: ""
        val l = layer
        val parsed = parse(if (l == null) base else l.lines(part, g, base).joinToString("\n"))
        missNanos += System.nanoTime() - t0
        misses[part.ordinal]++
        synchronized(cache) { cache[key] = parsed as Any }
        return parsed
    }

    private fun lines(text: String) = if (text.isEmpty()) emptyList() else text.split('\n')

    /** Name lines of one group: key without its kind -> (film id, sure). */
    private fun namesOf(g: Int): Map<String, List<NameLine>> = group(Format2.Part.NAMES, g) { text ->
        val m = HashMap<String, ArrayList<NameLine>>()
        for (ln in lines(text)) {
            val p = ln.split('\t')
            if (p.size < 3) continue
            m.getOrPut(p[0]) { ArrayList(2) }.add(NameLine(p[1], p[2].toIntOrNull() ?: continue))
        }
        m
    }

    private fun postersOf(g: Int): Map<String, List<String>> = group(Format2.Part.POSTERS, g) { text ->
        val m = HashMap<String, ArrayList<String>>()
        for (ln in lines(text)) { val p = ln.split('\t'); if (p.size >= 2) m.getOrPut(p[0]) { ArrayList(1) }.add(p[1]) }
        m
    }

    private fun factsGroup(g: Int): Map<String, PackedFacts> = group(Format2.Part.FACTS, g) { text ->
        val m = HashMap<String, PackedFacts>()
        for (ln in lines(text)) {
            val p = ln.split('\t')
            if (p.size < 5) continue
            m[p[0]] = PackedFacts(p[1].toIntOrNull() ?: 0, p[2].toIntOrNull() ?: 0, p[3].toIntOrNull() ?: 0, p[4])
        }
        m
    }

    /** One film's facts by its id ("m603"), or null when the list has no such film (or it is gone since). */
    fun facts(id: String): PackedFacts? = factsGroup(Format2.group(id))[id]

    private fun posterOwners(code: String): List<String> = postersOf(Format2.group(code))[code].orEmpty().distinct()

    /** The film a poster code belongs to, kind checked: [kind] 'm' or 's'. */
    fun posterOf(code: String, kind: Char): String? =
        posterOwners(code).filter { it.firstOrNull() == kind }.singleOrNull()?.let(Format2::refOf)

    /** A poster FILE (TMDB's file name, as [Harvest.posterFileOf] gives it): the film its first 8 letters point at, of either kind. */
    override fun poster(file: String): String? {
        if (file.length < 8) return null
        return posterOwners(file.take(8)).singleOrNull()?.let(Format2::refOf)
    }

    /**
     * Many posters at once, the list's pieces read in their own order: each piece unpacked once (TV 7 Dec: title by
     * title in name order, the poster pieces were unpacked again and again, matching 72 s -> 205 s once the old poster
     * rows had gone). Same answers as [poster].
     */
    fun posters(files: Collection<String>, progress: ((Float) -> Unit)? = null): Map<String, String?> {
        val byCode = files.filter { it.length >= 8 }.groupBy { it.take(8) }
        val out = HashMap<String, String?>(files.size * 2)
        val codes = byCode.keys.sortedBy(Format2::group)
        for ((i, code) in codes.withIndex()) {
            if (progress != null && i % 256 == 0) progress(i.toFloat() / codes.size)
            val ref = posterOwners(code).singleOrNull()?.let(Format2::refOf)
            for (f in byCode.getValue(code)) out[f] = ref
        }
        return out
    }

    override fun names(key: String): List<Harvest.NameHit> {
        if (!nameRuleOk) return emptyList()
        val kind = when (key.substringBefore('|', "")) { "MOVIE" -> 'm'; "SERIES" -> 's'; else -> return emptyList() }
        val bare = key.substringAfter('|')
        val lines = namesOf(Format2.group(key))[bare] ?: return emptyList()
        val out = ArrayList<Harvest.NameHit>(lines.size)
        for (l in lines) {
            if (l.id.firstOrNull() != kind) continue
            val ref = Format2.refOf(l.id) ?: continue
            val f = facts(l.id)
            out.add(Harvest.NameHit(ref, f?.year ?: 0, l.sure, f?.rating ?: 0))
        }
        return out
    }

    override fun shared(keys: Collection<String>): Set<String> {
        val out = HashSet<String>()
        // Group by group, so each group is unpacked once however many keys share it.
        for (k in keys.distinct().sortedBy(Format2::group)) if (names(k).map { it.ref }.distinct().size >= 2) out.add(k)
        return out
    }

    override fun minutes(ref: String): Int = Format2.idOf(ref)?.let { facts(it)?.minutes } ?: 0
}
