package com.osama.xtreamtv

import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Foundations fd2: the golden set of title names (qa/golden/titles.json). For every case:
 * - [Versions.clean] must give the case's clean name;
 * - [Works.nameKey] must be the same for every case of one group (one work) and never the same
 *   for cases of two groups (two works).
 *
 * A case marked "known" is one the app gets wrong today (qa/golden/REPORT.md): it is listed, not
 * failed. The test fails when a case that is not marked goes wrong (a rule change broke a name
 * that worked). Every case's answer is written to app/build/golden/results.tsv
 * (python scripts/test.py golden reads it).
 */
class GoldenTitlesTest {

    private class Case(val id: String, val kind: String, val raw: String, val year: String?, val type: ContentType,
                       val clean: String, val group: String, val known: String?)

    private fun root(): File {
        var dir: File? = File(System.getProperty("user.dir")!!).absoluteFile
        while (dir != null && !File(dir, "qa/golden/titles.json").exists()) dir = dir.parentFile
        return dir ?: error("qa/golden/titles.json not found above ${System.getProperty("user.dir")}")
    }

    private fun load(file: File): List<Case> {
        val arr = JSONObject(file.readText(Charsets.UTF_8)).getJSONArray("cases")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Case(o.getString("id"), o.getString("kind"), o.getString("raw"), if (o.isNull("year")) null else o.getString("year"),
                ContentType.valueOf(o.getString("type")), o.getString("clean"), o.getString("group"),
                if (o.has("known") && !o.isNull("known")) o.getString("known") else null)
        }
    }

    @Test
    fun everyCase() {
        val root = root()
        val cases = load(File(root, "qa/golden/titles.json"))
        assertTrue("The golden set has ${cases.size} cases; at least 150 are expected", cases.size >= 150)
        assertTrue("Two cases share an id", cases.map { it.id }.toSet().size == cases.size)

        val cleaned = cases.associate { it.id to Versions.clean(it.raw, it.year) }
        val keys = cases.associate {
            it.id to Works.nameKey(StreamItem(type = it.type, id = it.id, name = it.raw, image = null, categoryId = null, ext = null, num = null, rating = null, year = it.year))
        }
        // The first case of a group is its plain form: the others must get its key.
        val first = LinkedHashMap<String, Case>()
        for (c in cases) first.putIfAbsent(c.group, c)
        val groupsOfKey = HashMap<String, MutableSet<String>>()
        for (c in cases) groupsOfKey.getOrPut(keys.getValue(c.id)) { LinkedHashSet() }.add(c.group)

        val lines = ArrayList<String>()
        lines.add(listOf("id", "result", "kind", "known", "raw", "year", "expected", "answered", "key", "problems").joinToString("\t"))
        val broken = ArrayList<String>()
        var fixed = 0
        for (c in cases) {
            val problems = ArrayList<String>()
            val got = cleaned.getValue(c.id)
            val key = keys.getValue(c.id)
            if (got != c.clean) problems.add("clean")
            val anchor = first.getValue(c.group)
            if (key != keys.getValue(anchor.id)) problems.add("split from ${anchor.id}")
            val others = groupsOfKey.getValue(key).filter { it != c.group }
            if (others.isNotEmpty()) problems.add("merged with ${others.joinToString(", ")}")
            val result = when {
                problems.isEmpty() && c.known == null -> "PASS"
                problems.isEmpty() -> { fixed++; "FIXED" }
                c.known != null -> "KNOWN"
                else -> "FAIL"
            }
            if (result == "FAIL") broken.add("${c.id} \"${c.raw}\" (${c.year ?: "no year"}): answered \"$got\", expected \"${c.clean}\"; key $key; ${problems.joinToString("; ")}")
            lines.add(listOf(c.id, result, c.kind, c.known.orEmpty(), c.raw, c.year ?: "-", c.clean, got, key, problems.joinToString("; ")).joinToString("\t") { it.replace('\t', ' ') })
        }
        val out = File(root, "app/build/golden/results.tsv")
        out.parentFile.mkdirs()
        out.writeText(lines.joinToString("\n") + "\n", Charsets.UTF_8)
        println("Golden titles: ${cases.size} cases, ${lines.count { it.contains("\tPASS\t") }} pass, ${lines.count { it.contains("\tKNOWN\t") }} known mistakes, $fixed fixed (remove their \"known\" mark), ${broken.size} newly wrong")
        assertTrue("${broken.size} golden title(s) that worked are now wrong:\n" + broken.joinToString("\n"), broken.isEmpty())
    }
}
