package com.osama.xtreamtv

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** The packed list kept inside titles.db: taken in whole or not at all, read back exactly as the library made it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class Format2StoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var db: RatingsDb
    private val tinyDir: File get() = File(javaClass.classLoader!!.getResource("format2-tiny/manifest2.json")!!.toURI()).parentFile

    @Before fun open() {
        val context: Context = RuntimeEnvironment.getApplication()
        context.deleteDatabase("titles.db")
        db = RatingsDb(context)
    }

    private fun manifest(dir: File = tinyDir) = Format2Store.parseManifest(File(dir, "manifest2.json").readText())

    @Test fun takenInWholeThenReadBackAsTheLibraryMadeIt() {
        val w = db.writableDatabase
        assertNull("nothing before", Format2Store.clues(w))
        val stored = Format2Store.install(w, tinyDir, manifest())
        assertTrue(stored > 0)
        assertTrue(Format2Store.ready(w))
        val clues = Format2Store.clues(w)!!
        assertEquals(19, PackedCluesTest().checkGolden(clues, File(tinyDir, "golden.jsonl")))
    }

    @Test fun aSecondListReplacesTheFirstGroupByGroup() {
        val w = db.writableDatabase
        Format2Store.install(w, tinyDir, manifest())
        val before = w.rawQuery("SELECT count(*) FROM packed", null).use { it.moveToFirst(); it.getInt(0) }
        // A group the newer list no longer has is gone after it.
        w.execSQL("INSERT INTO packed (id, z) VALUES (?, ?)", arrayOf<Any>(Format2.Part.NAMES.ordinal * Format2.GROUPS + 5, byteArrayOf(1)))
        Format2Store.install(w, tinyDir, manifest())
        val after = w.rawQuery("SELECT count(*) FROM packed", null).use { it.moveToFirst(); it.getInt(0) }
        assertEquals(before, after)
    }

    @Test fun aDamagedFileStopsItAndTheTvKeepsItsOwnRows() {
        val dir = tmp.newFolder("lib")
        tinyDir.copyRecursively(dir)
        val m = manifest(dir)
        val path = m.index.getValue(Format2.Part.POSTERS)[3]
        File(dir, path).appendBytes(byteArrayOf(0))
        val w = db.writableDatabase
        assertTrue(runCatching { Format2Store.install(w, dir, m) }.isFailure)
        assertFalse(Format2Store.ready(w))
        assertNull(Format2Store.clues(w))
    }

    @Test fun aStopHalfWayLeavesNoListInUse() {
        val w = db.writableDatabase
        Format2Store.install(w, tinyDir, manifest())
        var shards = 0
        assertTrue(runCatching { Format2Store.install(w, tinyDir, manifest()) { shards++ < 20 } }.isFailure)
        assertFalse(Format2Store.ready(w))
        Format2Store.install(w, tinyDir, manifest())
        assertTrue(Format2Store.ready(w))
    }

    @Test fun clearRemovesIt() {
        val w = db.writableDatabase
        Format2Store.install(w, tinyDir, manifest())
        Format2Store.clear(w)
        assertFalse(Format2Store.ready(w))
        assertEquals(0, w.rawQuery("SELECT count(*) FROM packed", null).use { it.moveToFirst(); it.getInt(0) })
    }

    @Test fun manifestsOfAnotherShapeAreRefused() {
        val ok = File(tinyDir, "manifest2.json").readText()
        for (bad in listOf(ok.replace("\"format\": 2", "\"format\": 1"), ok.replace("\"groups\": 4096", "\"groups\": 256"),
            ok.replace("index/names-03.", "index/names-04."), ok.replace("\"sizes\"", "\"sizes_x\""))) {
            assertTrue(bad != ok)
            assertTrue(runCatching { Format2Store.parseManifest(bad) }.isFailure)
        }
    }

    @Test fun realListWhenPresent() {
        val dir = File(System.getenv("GLINT_FORMAT2_DIR") ?: return)
        val w = db.writableDatabase
        val t0 = System.nanoTime()
        val stored = Format2Store.install(w, dir, manifest(dir))
        val ms = (System.nanoTime() - t0) / 1_000_000
        val bytes = w.rawQuery("SELECT sum(length(z)) FROM packed", null).use { it.moveToFirst(); it.getLong(0) }
        val golden = File(System.getenv("GLINT_FORMAT2_GOLDEN") ?: File(dir, "golden.jsonl").path)
        val n = PackedCluesTest().checkGolden(Format2Store.clues(w)!!, golden)
        println("FORMAT2 STORE REAL: $stored groups, ${bytes / 1_048_576} MB of blobs, taken in $ms ms, $n answers agree")
        assertTrue(n >= 200)
    }
}
