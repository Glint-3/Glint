package com.osama.xtreamtv

import android.app.Application
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** fd26 (9 Dec): restore, Undo and the PIN, on a pretend TV with the real library. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class BackupRestoreTest {
    private lateinit var ctx: Application

    private fun open() {
        ctx = RuntimeEnvironment.getApplication()
        Ratings::class.java.getDeclaredField("app").apply { isAccessible = true }.set(null, ctx)
    }

    private fun global() = ctx.getSharedPreferences("xtream", Context.MODE_PRIVATE)

    private fun favourites(id: String): Set<String> {
        val a = JSONArray(Stores.open(ctx, "playlist_$id").getString("favorites_MOVIE", "[]"))
        return (0 until a.length()).map { a.getJSONObject(it).getString("id") }.toSet()
    }

    /** This TV: one playlist with one favourite, and a PIN. */
    private fun tv(id: String) {
        global().edit().putString("playlists", JSONArray().put(Playlist(id, "Home", "http://example.test", "u", "p").toJson()).toString())
            .putString("pin_hash", "this-tv").putString("pin_salt", "salt").putBoolean("pin_settings", true).commit()
        assertTrue(Stores.open(ctx, "playlist_$id").edit().putString("favorites_MOVIE", JSONArray().put(JSONObject().put("id", "1")).toString()).commit())
    }

    /** A backup from another TV: the same playlist with another favourite, and that TV's PIN. */
    private fun other(id: String): Backup.Incoming {
        val files = JSONObject(String(Backup.make(ctx), Charsets.UTF_8)).getJSONObject("files")
        files.getJSONObject("playlist_$id").put("favorites_MOVIE", JSONObject().put("t", "s").put("v", JSONArray().put(JSONObject().put("id", "2")).toString()))
        files.getJSONObject("xtream").put("pin_hash", JSONObject().put("t", "s").put("v", "other-tv")).put("pin_locked", JSONObject().put("t", "set").put("v", JSONArray().put(id)))
        return Backup.Incoming(files, null, System.currentTimeMillis())
    }

    /**
     * One pretend TV for all of them: the library is shared by the whole app (one open file), so the
     * steps run in turn on it, each with its own playlist.
     */
    @Test fun restoreUndoAndPin() {
        open()
        thePinNeverTravelsInABackup()
        mergeWithTheBackupsSettingsKeepsThisTvsPin()
        replaceKeepsThisTvsPin()
        undoPutsFavouritesBackAsTheyWere()
        undoAfterReplaceToo()
        onlyARestoresOwnLibraryCopyIsUndone()
    }

    private fun thePinNeverTravelsInABackup() {
        tv("pin1")
        val made = String(Backup.make(ctx), Charsets.UTF_8)
        assertFalse(made, made.contains("pin_"))
    }

    private fun mergeWithTheBackupsSettingsKeepsThisTvsPin() {
        tv("m1")
        Backup.merge(ctx, other("m1"), useBackupSettings = true, useBackupLogin = emptySet())
        assertEquals(setOf("1", "2"), favourites("m1"))
        assertEquals("this-tv", global().getString("pin_hash", null))
        assertFalse(global().contains("pin_locked"))
    }

    private fun replaceKeepsThisTvsPin() {
        tv("r1")
        Backup.replace(ctx, other("r1"))
        assertEquals(setOf("2"), favourites("r1"))
        assertEquals("this-tv", global().getString("pin_hash", null))
        assertEquals("salt", global().getString("pin_salt", null))
    }

    private fun undoPutsFavouritesBackAsTheyWere() {
        tv("u1")
        Backup.merge(ctx, other("u1"), useBackupSettings = false, useBackupLogin = emptySet())
        assertEquals(setOf("1", "2"), favourites("u1"))
        assertTrue(Backup.undo(ctx))
        assertEquals(setOf("1"), favourites("u1"))
        assertEquals("this-tv", global().getString("pin_hash", null))
        assertFalse(Backup.hasUndo(ctx))
    }

    private fun undoAfterReplaceToo() {
        tv("u2")
        Backup.replace(ctx, other("u2"))
        assertTrue(Backup.undo(ctx))
        assertEquals(setOf("1"), favourites("u2"))
    }

    private fun onlyARestoresOwnLibraryCopyIsUndone() {
        // A copy the daily update made is not the restore's.
        assertTrue(Library.keepUndo(ctx))
        assertFalse(Library.undoIsRestoreSince(ctx, 0))
        // A restore's copy counts only from the restore on.
        val before = System.currentTimeMillis()
        assertTrue(Library.keepUndo(ctx, Library.UNDO_RESTORE))
        assertTrue(Library.undoIsRestoreSince(ctx, before))
        assertFalse(Library.undoIsRestoreSince(ctx, System.currentTimeMillis() + 60_000))
    }
}
