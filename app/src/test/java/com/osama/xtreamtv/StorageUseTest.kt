package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Test

class StorageUseTest {
    @Test fun accountFoldersAreShortened() {
        assertEquals("cache/lists/…", "cache/lists/" + StorageUse.shortName("0cc175b9c0f1b6a831c399e269772661"))
        assertEquals("titles.db", StorageUse.shortName("titles.db"))
    }

    @Test fun roomForAnUpdate() {
        val mb = 1024L * 1024
        assertEquals(178 * mb, StorageUse.neededFor(46 * mb, alreadyDownloaded = false))
        assertEquals(132 * mb, StorageUse.neededFor(46 * mb, alreadyDownloaded = true))
    }
    @Test fun theLibrarysPartsAreListedBiggestFirstFromOneMegabyte() {
        val mb = 1024L * 1024
        val text = StorageUse.partsText("2026-12-17", 225, 3, false, listOf(Triple("meta", 12L, 900L), Triple("extras", 25_000L, 80 * mb), Triple("packed", 12_288L, 120 * mb)))
        assertEquals(
            "  library file on 2026-12-17: 225 MB, 3 MB of it empty pages (values only, indexes not counted)\n" +
                "    packed: 120 MB, 12288 rows\n" +
                "    extras: 80 MB, 25000 rows\n", text)
    }
}
