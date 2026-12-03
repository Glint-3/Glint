package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Search's top title is the one the old way chose, with far fewer names cleaned (3 Dec). */
class SearchTopTest {
    private data class T(val id: Int, val score: Int, val main: Int)

    private fun old(l: List<T>) = l.maxWithOrNull(compareBy<T> { it.score }.thenBy { it.main }.thenByDescending { l.indexOf(it) })

    @Test fun theSameTitleAsBefore() {
        val r = Random(3)
        repeat(5_000) {
            val l = List(r.nextInt(0, 40)) { T(it, r.nextInt(0, 4), r.nextInt(0, 4)) }
            assertEquals(old(l), bestOf(l, T::score, T::main))
        }
    }

    @Test fun equalTitlesTwiceInTheList() {
        val a = T(1, 2, 2)
        assertEquals(old(listOf(a, T(2, 2, 2), a)), bestOf(listOf(a, T(2, 2, 2), a), T::score, T::main))
        assertNull(bestOf(emptyList<T>(), T::score, T::main))
    }

    @Test fun aNameIsAskedOnceAndOnlyForTheLeaders() {
        var asked = 0
        val l = List(1_000) { T(it, if (it % 100 == 0) 9 else 1, it % 7) }
        bestOf(l, T::score) { asked++; it.main }
        assertTrue("asked $asked times", asked <= 10)
    }
}
