package com.osama.xtreamtv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** The kept names: a start cleans only new and renamed titles, and the merge is always worked out anew. */
class NameStoreTest {
    private val dir = File(System.getProperty("java.io.tmpdir"), "glint-names-" + System.nanoTime())

    @Before fun start() { NameStore.dirForTests = dir; Works.playlistForTests = "p1"; Works.forgetForTests() }
    @After fun end() { NameStore.dirForTests = null; Works.playlistForTests = null; Works.forgetForTests(); dir.deleteRecursively() }

    private fun movie(id: Int, name: String) = StreamItem(ContentType.MOVIE, id.toString(), name, null, null, null, null, null)
    private val many = (1..4_000).map { movie(it, "Tale Number $it (2001)") }
    private fun newStart() = Works.forgetForTests()
    private fun file() = NameStore.file("p1", ContentType.MOVIE)!!

    @Test fun theNextStartCleansNothing() {
        val first = Works.index(many, null)
        assertEquals(4_000, Works.cleanedNow.get())
        newStart()
        val again = Works.index(many, null)
        assertEquals(0, Works.cleanedNow.get())
        assertEquals(many.map { first.key(it) }, many.map { again.key(it) })
    }

    @Test fun onlyTheNewAndTheRenamedAreCleaned() {
        Works.index(many, null); newStart()
        val renamed = movie(10, "Tale Ten, Renamed (2001)")
        Works.index(many.map { if (it.id == "10") renamed else it } + movie(9_001, "Brand New Tale (2026)"), null)
        assertEquals(2, Works.cleanedNow.get())
    }

    @Test fun aNewCopyJoinsItsWork() {
        val before = Works.index(many, null).count; newStart()
        val copy = movie(9_002, "4K | Tale Number 7 (2001)"); val dubbed = movie(9_003, "Tale Number 7 (2001) مدبلج")
        val ix = Works.index(many + copy + dubbed, null)
        val old = many.first { it.id == "7" }
        assertEquals(ix.key(old), ix.key(copy)); assertEquals(ix.key(old), ix.key(dubbed))
        assertEquals(3, ix.copies.getValue(ix.key(old)).size)
        assertEquals("no new work for the two copies", before, ix.count)
    }

    @Test fun removedTitlesLeaveTheFile() {
        Works.index(many, null); newStart()
        Works.index(many.drop(500), null)
        assertEquals(3_500, NameStore.read(file(), BuildConfig.VERSION_CODE)!!.size)
    }

    @Test fun theYearTheProviderSendsIsPartOfTheQuestion() {
        val a = movie(1, "Tale"); val b = movie(2, "Tale").copy(note = "x")
        assertEquals(Works.nameKey(a), Works.nameKey(b))
        assertNotEquals(Works.nameKey(movie(3, "Tale (1990)")), Works.nameKey(movie(4, "Tale (2020)")))
    }

    @Test fun anotherVersionOfGlintStartsAgain() {
        Works.index(many, null)
        assertNull(NameStore.read(file(), BuildConfig.VERSION_CODE + 1))
    }

    @Test fun aDamagedFileIsNotUsed() {
        Works.index(many, null)
        val whole = file().readText()
        file().writeText(whole.dropLast(200)); assertNull(NameStore.read(file(), BuildConfig.VERSION_CODE))
        file().writeText(whole.replaceFirst("Tale Number", "Tall Number")); assertNull(NameStore.read(file(), BuildConfig.VERSION_CODE))
        file().writeText(""); assertNull(NameStore.read(file(), BuildConfig.VERSION_CODE))
        file().writeText("names1\t${BuildConfig.VERSION_CODE}\tx\ty\n"); assertNull(NameStore.read(file(), BuildConfig.VERSION_CODE))
        newStart()
        Works.index(many, null)
        assertEquals("cleaned as with no file", 4_000, Works.cleanedNow.get())
        assertEquals("and kept again", 4_000, NameStore.read(file(), BuildConfig.VERSION_CODE)!!.size)
    }

    @Test fun oddNamesAreCleanedButNotKept() {
        val odd = movie(9_004, "A\tTab\nName")
        Works.index(many + odd, null)
        assertEquals(4_000, NameStore.read(file(), BuildConfig.VERSION_CODE)!!.size)
        newStart(); Works.index(many + odd, null)
        assertEquals(1, Works.cleanedNow.get())
    }

    @Test fun twoPlaylistsKeepTheirOwn() {
        Works.index(many, null); newStart(); Works.playlistForTests = "p2"
        Works.index(many.take(3_200), null)
        assertEquals(4_000, NameStore.read(file(), BuildConfig.VERSION_CODE)!!.size)
        assertEquals(3_200, NameStore.read(NameStore.file("p2", ContentType.MOVIE)!!, BuildConfig.VERSION_CODE)!!.size)
        NameStore.forget("p1")
        assertFalse(file().exists()); assertTrue(NameStore.file("p2", ContentType.MOVIE)!!.exists())
    }
}
