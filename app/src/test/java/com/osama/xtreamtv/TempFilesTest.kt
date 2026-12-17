package com.osama.xtreamtv

import org.junit.Assert.*
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class TempFilesTest {
    private val old = 2 * 86_400_000L

    @Test fun leftoversGo() {
        for (n in listOf("backup-out.xtb", "backup-received.xtb", "backup-picked.xtb", "backup-in.xtlib", "library-in.xtlib", "library-out.xtlib.part",
            "library-export.xtlib.db", "library-pack.db", "library-pack.db-journal", "library-import.db", "xtream-tv-player-47.apk.part")) assertTrue(n, TempFiles.leftover(n, old))
    }

    @Test fun othersStay() {
        for (n in listOf("restore-undo.xtb", "restore-undo.kept", "library-undo.db", "ratings.db", "xtream-tv-player-47.apk", "names")) assertFalse(n, TempFiles.leftover(n, old))
        assertFalse("in use now", TempFiles.leftover("backup-out.xtb", 60_000))
    }

    @Test fun onlyListsOfPlaylistsThatWentAway() {
        val folders = mapOf("a" to old, "b" to old, "c" to 60_000L)
        assertEquals(listOf("b"), TempFiles.unusedLists(folders, setOf("a")))
        assertEquals(emptyList<String>(), TempFiles.unusedLists(folders, emptySet()))
    }

    @Test fun namesLeftOutOfAMessage() {
        assertEquals("Added [name] to My list", withoutName("Added Dune to My list", "Dune"))
        assertEquals("You have the latest version", withoutName("You have the latest version", null))
        assertEquals("Removed a", withoutName("Removed a", " "))
    }
    @Test fun anInstalledUpdatesFileIsDoneWith() {
        assertTrue(TempFiles.installedUpdate("xtream-tv-player-1005.apk", 1005))
        assertTrue(TempFiles.installedUpdate("xtream-tv-player-1004.apk", 1005))
        assertFalse(TempFiles.installedUpdate("xtream-tv-player-1006.apk", 1005))
        assertFalse(TempFiles.installedUpdate("xtream-tv-player-1006.apk.part", 1007))
        assertFalse(TempFiles.installedUpdate("from-file.apk", 1005))
    }

    @Test fun littleRoomIsCountedAboveAndroidsOwnShare() {
        assertTrue(TempFiles.tight(218, 210))
        assertTrue(TempFiles.tight(509, 210))
        assertFalse(TempFiles.tight(510, 210))
        assertFalse(TempFiles.tight(-1, 210))
    }
}
