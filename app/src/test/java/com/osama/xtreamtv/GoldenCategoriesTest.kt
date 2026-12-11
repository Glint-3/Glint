package com.osama.xtreamtv

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Foundations fd10: the golden set of category names (qa/golden/categories.json). For every case:
 * - [CategoryMap.read] must give the case's name, genres, origin, dubbed, subtitled, kinds, year,
 *   service, adult and quality;
 * - [CategoryMap.sameCategory] must be true for two cases of one type and one group, and false
 *   for two cases of one type in different groups. A language code taken off does not count
 *   ("Comedy", "EN | Comedy" and "AR | Comedy" are one; owner, 2026-11-18).
 *
 * A case marked "known" is one the app gets wrong today: it is listed, not failed. Every case's
 * answer is written to app/build/golden/categories.tsv (python scripts/test.py golden reads it).
 */
class GoldenCategoriesTest {

    private class Case(val id: String, val type: ContentType, val raw: String, val expected: CategoryMap.Reading,
                       val group: String, val known: String?)

    private fun root(): File {
        var dir: File? = File(System.getProperty("user.dir")!!).absoluteFile
        while (dir != null && !File(dir, "qa/golden/categories.json").exists()) dir = dir.parentFile
        return dir ?: error("qa/golden/categories.json not found above ${System.getProperty("user.dir")}")
    }

    private fun strings(o: JSONObject, key: String): List<String> {
        val a: JSONArray = o.optJSONArray(key) ?: return emptyList()
        return (0 until a.length()).map { a.getString(it) }
    }

    private fun text(o: JSONObject, key: String): String? = if (o.has(key) && !o.isNull(key)) o.getString(key) else null

    private fun load(file: File): List<Case> {
        val arr = JSONObject(file.readText(Charsets.UTF_8)).getJSONArray("cases")
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val id = o.getString("id")
            val expected = CategoryMap.Reading(
                name = o.getString("name"),
                genres = strings(o, "genres"),
                origin = text(o, "origin"),
                dubbed = o.optBoolean("dubbed", false),
                subtitled = o.optBoolean("subtitled", false),
                kinds = strings(o, "kinds").map { CategoryMap.Kind.valueOf(it.uppercase()) }.toSet(),
                year = if (o.has("year") && !o.isNull("year")) o.getInt("year") else null,
                service = text(o, "service"),
                adult = o.optBoolean("adult", false),
                quality = text(o, "quality"),
            )
            Case(id, ContentType.valueOf(o.getString("type")), o.getString("raw"), expected, text(o, "group") ?: id, text(o, "known"))
        }
    }

    /** The fields of [got] that differ from [want], by name. */
    private fun differences(want: CategoryMap.Reading, got: CategoryMap.Reading): List<String> {
        val out = ArrayList<String>()
        if (want.name != got.name) out.add("name")
        if (want.genres != got.genres) out.add("genres")
        if (want.origin != got.origin) out.add("origin")
        if (want.dubbed != got.dubbed) out.add("dubbed")
        if (want.subtitled != got.subtitled) out.add("subtitled")
        if (want.kinds != got.kinds) out.add("kinds")
        if (want.year != got.year) out.add("year")
        if (want.service != got.service) out.add("service")
        if (want.adult != got.adult) out.add("adult")
        if (want.quality != got.quality) out.add("quality")
        return out
    }

    private fun show(r: CategoryMap.Reading): String = listOfNotNull(
        "name=${r.name}",
        r.genres.takeIf { it.isNotEmpty() }?.let { "genres=${it.joinToString(",")}" },
        r.origin?.let { "origin=$it" },
        "dubbed".takeIf { r.dubbed }, "subtitled".takeIf { r.subtitled },
        r.kinds.takeIf { it.isNotEmpty() }?.let { "kinds=${it.joinToString(",") { k -> k.name.lowercase() }}" },
        r.year?.let { "year=$it" }, r.service?.let { "service=$it" }, "adult".takeIf { r.adult }, r.quality?.let { "quality=$it" },
    ).joinToString(" ")

    @Test
    fun everyCase() {
        val root = root()
        val cases = load(File(root, "qa/golden/categories.json"))
        assertTrue("The golden set has ${cases.size} cases; at least 150 are expected", cases.size >= 150)
        assertTrue("Two cases share an id", cases.map { it.id }.toSet().size == cases.size)

        val got = cases.associate { it.id to CategoryMap.read(it.raw, it.type) }
        val lines = ArrayList<String>()
        lines.add(listOf("id", "result", "type", "known", "raw", "expected", "answered", "problems").joinToString("\t"))
        val broken = ArrayList<String>()
        var fixed = 0
        for (c in cases) {
            val answer = got.getValue(c.id)
            val problems = ArrayList(differences(c.expected, answer))
            for (other in cases) {
                if (other === c || other.type != c.type) continue
                val same = CategoryMap.sameCategory(c.raw, other.raw, c.type)
                if (other.group == c.group && !same) problems.add("not the same as ${other.id}")
                if (other.group != c.group && same) problems.add("the same as ${other.id}")
            }
            val result = when {
                problems.isEmpty() && c.known == null -> "PASS"
                problems.isEmpty() -> { fixed++; "FIXED" }
                c.known != null -> "KNOWN"
                else -> "FAIL"
            }
            if (result == "FAIL") broken.add("${c.id} ${c.type} \"${c.raw}\": answered [${show(answer)}], expected [${show(c.expected)}]; ${problems.joinToString("; ")}")
            lines.add(listOf(c.id, result, c.type.name, c.known.orEmpty(), c.raw, show(c.expected), show(answer), problems.joinToString("; "))
                .joinToString("\t") { it.replace('\t', ' ') })
        }
        val out = File(root, "app/build/golden/categories.tsv")
        out.parentFile.mkdirs()
        out.writeText(lines.joinToString("\n") + "\n", Charsets.UTF_8)
        println("Golden categories: ${cases.size} cases, ${lines.count { it.contains("\tPASS\t") }} pass, ${lines.count { it.contains("\tKNOWN\t") }} known mistakes, $fixed fixed (remove their \"known\" mark), ${broken.size} wrong")
        assertTrue("${broken.size} golden categor(ies) wrong:\n" + broken.joinToString("\n"), broken.isEmpty())
    }
}
