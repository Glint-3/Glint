package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** [Rx] answers exactly as [Regex] does, on every kind of name, also from several threads at once. */
class RxTest {
    private val patterns = listOf("\\s+", "(19|20)\\d{2}", "(?i)(?<![a-z])multi(?![a-z])", "\\|\\s*((?:19|20)\\d{2})\\s*(?=\\||$)",
        "^(.*?\\S)([\\s\\-–:,]*)([\\[(]\\s*)?((?:19|20)\\d{2})(\\s*[\\])])?$", "(?<=\\S\\s)(VIII|VII|III|II|IV|VI|IX|V|X)(?=\\s*(:|$))", "[★☆⭐●♥✦•]+", "x*")
    private val names = listOf("", " ", "Long Tide 2024", "Long Tide (2024)", "4K | EN | Long Tide | 2024 | MULTI", "Rocky II", "Part III: The End", "★ النجم ★ 2020",
        "فيلم  مدبلج (2019) ج2", "Çok  Güzel 1999 - 2001", "a  b   c", "costs \$5 \\ 10", "1917", "xxaxx", "multi Multi MULTI multiply")

    @Test fun theSameAsRegex() {
        for (p in patterns) {
            val rx = Rx(p); val re = Regex(p)
            for (n in names) {
                val a = rx.find(n); val b = re.find(n)
                assertEquals("$p on $n", b?.groupValues, a?.groupValues)
                assertEquals("$p on $n", b?.range, a?.range)
                b?.groups?.forEachIndexed { i, g -> assertEquals("$p on $n, group $i", g?.range, a!!.groups[i]?.range) }
                assertEquals("$p on $n", re.containsMatchIn(n), rx.containsMatchIn(n))
                assertEquals("$p on $n", re.matches(n), rx.matches(n))
                assertEquals("$p on $n", re.findAll(n).count(), rx.count(n))
                assertEquals("$p on $n", re.replace(n, " "), n.replace(rx, " "))
                assertEquals("$p on $n", re.replace(n) { "<" + it.value + ">" }, rx.replace(n) { "<" + it.value + ">" })
            }
        }
    }

    @Test fun replacementWordsMeanThemselves() = assertEquals("\$1\\x", Rx("a").replace("a", "\$1\\x"))

    @Test fun aFoundMatchStaysAfterTheNextUse() {
        val rx = Rx("(\\d+)")
        val first = rx.find("a 12 b")!!
        assertNull(rx.find("none"))
        assertEquals("12", first.value); assertEquals(2..3, first.range)
    }

    @Test fun severalThreadsAtOnce() {
        val rx = Rx("(19|20)\\d{2}"); val wrong = AtomicInteger()
        (1..6).map { t -> thread { repeat(5_000) { i -> val y = 1900 + (i * t) % 200; if (rx.find("Name $y")?.value != y.toString().takeIf { y in 1900..2099 }) wrong.incrementAndGet() } } }.forEach { it.join() }
        assertTrue("${wrong.get()} wrong", wrong.get() == 0)
    }
}
