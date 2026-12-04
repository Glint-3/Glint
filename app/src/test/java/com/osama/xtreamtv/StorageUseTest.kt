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
}
