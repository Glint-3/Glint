package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The packed name list (format 2) read by the app's own reader gives exactly the answers the library's
 * reference reader (keeper/index2.py) wrote down: a tiny made-up list here, and the real list of every library
 * film when it is on this computer:
 *   GLINT_FORMAT2_DIR=<xtream-library>/.uitest/keeper/out/index2   (its golden.jsonl beside manifest2.json)
 */
class PackedCluesTest {
    private fun blobsOf(index: File): Map<Pair<Format2.Part, Int>, ByteArray> {
        val out = HashMap<Pair<Format2.Part, Int>, ByteArray>()
        val prefix = mapOf("names" to Format2.Part.NAMES, "posters" to Format2.Part.POSTERS, "facts" to Format2.Part.FACTS, "plain" to Format2.Part.PLAIN)
        for (f in index.listFiles().orEmpty()) {
            val part = prefix[f.name.substringBefore('-')] ?: continue
            val shard = f.name.substringAfter('-').take(2).toInt()
            for ((g, z) in Format2.readShard(f.readBytes(), part)) {
                assertEquals("group $g in shard $shard of ${f.name}", shard, g / (Format2.GROUPS / Format2.SHARDS))
                out[part to g] = z
            }
        }
        return out
    }

    internal fun tiny(): Pair<PackedClues, File> {
        val dir = File(javaClass.classLoader!!.getResource("format2-tiny/manifest2.json")!!.toURI()).parentFile
        val blobs = blobsOf(File(dir, "index"))
        return PackedClues({ p, g -> blobs[p to g] }) to File(dir, "golden.jsonl")
    }

    /** Every answer of a golden file, checked; returns how many. */
    internal fun checkGolden(clues: PackedClues, golden: File): Int {
        var n = 0
        for (ln in golden.readLines(Charsets.UTF_8)) {
            if (ln.isBlank()) continue
            val j = org.json.JSONObject(ln)
            n++
            when (j.getString("q")) {
                "name" -> {
                    val key = j.getString("key")
                    assertEquals("group of $key", j.getInt("group"), Format2.group(key))
                    val want = j.getJSONArray("hits").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
                        .map { "${it.getString("ref")} ${it.getInt("year")} ${it.getInt("sure")} ${it.getInt("rating")} ${it.getInt("minutes")}" }.sorted()
                    val got = clues.names(key).map { "${it.ref} ${it.year} ${it.sure} ${it.rating} ${clues.minutes(it.ref)}" }.sorted()
                    assertEquals("names of $key", want, got)
                }
                "poster" -> {
                    val code = j.getString("code")
                    assertEquals("group of $code", j.getInt("group"), Format2.group(code))
                    val want = if (j.isNull("ref")) null else j.getString("ref")
                    assertEquals("poster $code ${j.getString("kind")}", want, clues.posterOf(code, j.getString("kind")[0]))
                }
                "facts" -> {
                    val id = j.getString("id")
                    assertEquals("group of $id", j.getInt("group"), Format2.group(id))
                    val w = j.getJSONObject("facts")
                    val f = clues.facts(id)
                    assertEquals("facts of $id", "${w.getInt("year")} ${w.getInt("rating")} ${w.getInt("minutes")} ${w.getString("card")}",
                        f?.let { "${it.year} ${it.rating} ${it.minutes} ${it.card}" })
                }
                else -> error("unknown question ${j.getString("q")}")
            }
        }
        return n
    }

    @Test fun tinyListGivesTheLibrarysOwnAnswers() {
        val (clues, golden) = tiny()
        assertEquals(19, checkGolden(clues, golden))
    }

    @Test fun matchingWithTheTinyListNeverGuessesBetweenTwoDunes() {
        val (clues, _) = tiny()
        fun decide(name: String, year: String?, kind: ContentType = ContentType.MOVIE, poster: String? = null) =
            Harvest.decide(kind, name, year, poster, null, clues::poster, clues::names)
        assertNull("two films called Dune, no year", decide("Dune", null))
        assertEquals("tmdb/movie/1001" to "name and year", decide("Dune", "1984"))
        assertEquals("tmdb/movie/1002" to "name and year", decide("Dune", "2020"))   // one year off is allowed
        assertEquals("tmdb/movie/1002" to "name", decide("Dune: Part One", null))
        assertEquals("tmdb/show/2001" to "name", decide("Dune", null, ContentType.SERIES))
        // A poster of a series never decides a film; a poster code two titles share decides nothing.
        assertEquals("tmdb/show/2001" to "poster", decide("Anything", null, ContentType.SERIES, "CCCCCCC3abcdefghijklmnop"))
        assertNull(decide("Anything", null, ContentType.MOVIE, "CCCCCCC3abcdefghijklmnop"))
        assertNull(decide("Anything", null, ContentType.MOVIE, "SHARED01abcdefghijklmnop"))
        assertEquals(setOf("MOVIE|dune"), clues.shared(listOf("MOVIE|dune", "MOVIE|only one", "SERIES|dune")))
    }

    @Test fun anotherNameRuleAnswersPostersButNoNames() {
        val dir = File(javaClass.classLoader!!.getResource("format2-tiny/manifest2.json")!!.toURI()).parentFile
        val blobs = blobsOf(File(dir, "index"))
        val clues = PackedClues({ p, g -> blobs[p to g] }, nameRuleOk = false)
        assertTrue(clues.names("MOVIE|dune").isEmpty())
        assertEquals("tmdb/movie/1001", clues.posterOf("AAAAAAA1", 'm'))
        assertEquals(137, clues.minutes("tmdb/movie/1001"))
    }

    @Test fun refsAndIds() {
        assertEquals("tmdb/movie/603", Format2.refOf("m603"))
        assertEquals("tmdb/show/1399", Format2.refOf("s1399"))
        assertNull(Format2.refOf("x1")); assertNull(Format2.refOf("m")); assertNull(Format2.refOf("m12a"))
        assertEquals("m603", Format2.idOf("tmdb/movie/603"))
        assertNull(Format2.idOf("local/p/MOVIE/9")); assertNull(Format2.idOf("imdb/movie/tt1"))
    }

    @Test fun badFilesAreRefused() {
        val ok = byteArrayOf('G'.code.toByte(), 'L'.code.toByte(), 'X'.code.toByte(), '2'.code.toByte(), 'N'.code.toByte(), 2)
        assertTrue(Format2.readShard(ok, Format2.Part.NAMES).isEmpty())
        assertTrue(runCatching { Format2.readShard(ok, Format2.Part.FACTS) }.isFailure)
        assertTrue(runCatching { Format2.readShard(ok + byteArrayOf(0, 1, 0, 0, 0, 9, 1), Format2.Part.NAMES) }.isFailure)
        assertTrue(runCatching { Format2.readShard("XXXX".toByteArray(), Format2.Part.NAMES) }.isFailure)
    }

    @Test fun realListWhenPresent() {
        val dir = File(System.getenv("GLINT_FORMAT2_DIR") ?: return)
        val blobs = blobsOf(File(dir, "index"))
        val clues = PackedClues({ p, g -> blobs[p to g] })
        val golden = File(System.getenv("GLINT_FORMAT2_GOLDEN") ?: File(dir, "golden.jsonl").path)
        val n = checkGolden(clues, golden)
        println("FORMAT2 REAL: ${blobs.size} groups, $n answers agree")
        assertTrue(n >= 200)
    }
}
