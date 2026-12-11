package com.osama.xtreamtv

import org.junit.Assert.*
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
}
