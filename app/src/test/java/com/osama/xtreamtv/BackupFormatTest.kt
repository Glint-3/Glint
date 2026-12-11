package com.osama.xtreamtv

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Random
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Moving to 3.0 (fd15): the backup file. Everything here is made up: playlists, logins, codes and
 * the "library" bytes are invented for the test and never come from a real backup.
 */
class BackupFormatTest {

    private val code = "K7P29QM4X"

    /** A made-up backup: one playlist, a favourite, a watched mark by copy and by work, and a 3.0 store. */
    private fun files(): JSONObject {
        val playlists = JSONArray().put(JSONObject().put("id", "p1").put("name", "Demo list").put("base", "http://demo.invalid:8000").put("user", "demoUser").put("pass", "demoPass"))
        val global = JSONObject()
            .put("playlists", JSONObject().put("t", "s").put("v", playlists.toString()))
            .put("glint_look", JSONObject().put("t", "i").put("v", 2))
        val pl = JSONObject()
            .put("favorites_MOVIE", JSONObject().put("t", "s").put("v", JSONArray().put(JSONObject().put("id", "101").put("name", "Made Up Film")).toString()))
            .put("watched", JSONObject().put("t", "set").put("v", JSONArray().put("movie_101").put("w:tmdb/movie/1")))
            .put("pos_movie_101", JSONObject().put("t", "l").put("v", 61000))
        val episodes = JSONObject().put("9001", JSONObject().put("t", "s").put("v", "w:tmdb/show/7:s1:e2"))
        return JSONObject().put("xtream", global).put("playlist_p1", pl).put("episode_works", episodes)
    }

    private fun fakeLibrary(size: Int): ByteArray {
        val b = ByteArray(size)
        Random(42).nextBytes(b)
        b[0] = 0x1f; b[1] = 0x8b.toByte() // packed, like a real 3.0 library file
        return b
    }

    // ---- What goes into a backup ----

    @Test fun aBackupOfChosenPlaylistsCarriesNothingOfTheOthers() {
        val ids = setOf("p1")
        for (k in listOf("p1:1005", "list_p1", "at_p1", "known_p1_77", "first_p1_77")) assertTrue(k, BackupFormat.extraBelongs(k, ids))
        for (k in listOf("p2:1005", "list_p2", "at_p2", "known_p2_77", "first_p2_77", "1005", "list_p10", "known_p10_77")) assertFalse(k, BackupFormat.extraBelongs(k, ids))
    }

    @Test fun storesCarried() {
        assertTrue(BackupFormat.carried("xtream"))
        assertTrue(BackupFormat.carried("playlist_abc123"))
        assertTrue(BackupFormat.carried("episode_works"))
        assertTrue(BackupFormat.carried("new_episodes"))
        // The person's taste goes with the playlist backup (owner, 2026-11-18), never in a library file.
        assertTrue(BackupFormat.carried("taste_picks"))
        // Keys, the fill's progress, caches and this TV's own notes stay on the TV.
        for (s in listOf("ratings", "ratings_fill", "trending", "glint_dubbed_refs", "glint_art_v7", "phone_panel", "start_speed", "ambient")) {
            assertFalse(s, BackupFormat.carried(s))
        }
    }

    @Test fun keysNeverCarried() {
        assertFalse(BackupFormat.keepKey("diag_notes"))
        assertFalse(BackupFormat.keepKey("watch_next_p1"))
        assertFalse(BackupFormat.keepKey("settings_pinned_for"))
        assertTrue(BackupFormat.keepKey("glint_look"))
        assertTrue(BackupFormat.keepKey("favorites_MOVIE"))
    }

    // ---- Base64 must be the same text Android writes ----

    @Test fun base64LikeAndroid() {
        val r = Random(1)
        for (n in 0..40) {
            val b = ByteArray(n).also { r.nextBytes(it) }
            val expected = java.util.Base64.getEncoder().encodeToString(b)
            assertEquals(expected, BackupFormat.b64(b))
            assertArrayEquals(b, BackupFormat.unb64(expected))
        }
    }

    // ---- v2 (2.5 and 3.0 without the library) ----

    @Test fun v2RoundTripEveryLock() {
        val plain = BackupFormat.rootJson(files(), 1L)
        for ((lock, secret) in listOf(Backup.Lock.NONE to null, Backup.Lock.CODE to code, Backup.Lock.PASSWORD to "made-up pass", Backup.Lock.TRANSFER to "123456")) {
            val sealed = BackupFormat.sealV2(plain, lock, secret)
            assertEquals(lock, BackupFormat.lockOf(sealed))
            assertFalse(BackupFormat.isV3(sealed))
            assertArrayEquals(plain, BackupFormat.openV2(sealed, secret))
        }
    }

    @Test fun codeTypedAnyWay() {
        val sealed = BackupFormat.sealV2("{}".toByteArray(), Backup.Lock.CODE, code)
        assertArrayEquals("{}".toByteArray(), BackupFormat.openV2(sealed, "k7p-29q m4x"))
    }

    @Test(expected = BackupFormat.WrongSecret::class)
    fun v2WrongCode() {
        BackupFormat.openV2(BackupFormat.sealV2("{}".toByteArray(), Backup.Lock.CODE, code), "AAAAAAAAA")
    }

    /**
     * A backup as 2.5 writes it, made here with 2.5's own steps (written out again, with the
     * computer's Base64), opens in 3.0: the settings, and the library it carried.
     */
    @Test fun backupFrom25Opens() {
        val library = ByteArray(5000).also { Random(3).nextBytes(it) }
        "SQLite format 3\u0000".toByteArray(Charsets.ISO_8859_1).copyInto(library)
        val root = JSONObject().put("app", "xtream-tv-player").put("version", 2).put("created", 1731000000000L)
            .put("files", files()).put("library", java.util.Base64.getEncoder().encodeToString(library))
        val sealed = seal25(root.toString().toByteArray(), "xtream-tv-player/backup/v2:" + code)
        assertEquals(Backup.Lock.CODE, BackupFormat.lockOf(sealed))
        val r = BackupFormat.parseRoot(BackupFormat.openV2(sealed, code))
        assertEquals(1731000000000L, r.created)
        assertArrayEquals(library, r.library)
        assertEquals(BackupFormat.Kind.SQLITE, BackupFormat.kindOf(r.library!!))
        assertTrue(r.files.has("playlist_p1"))
    }

    /** 2.5's Backup.seal, step by step (salt, iv, PBKDF2 30,000 rounds, gzip, AES-GCM, "XTVB2" header). */
    private fun seal25(plain: ByteArray, secret: String): ByteArray {
        val salt = ByteArray(16).also { Random(5).nextBytes(it) }
        val iv = ByteArray(12).also { Random(6).nextBytes(it) }
        val key = SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(PBEKeySpec(secret.toCharArray(), salt, 30000, 256)).encoded, "AES")
        val packed = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(plain) } }.toByteArray()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val enc = java.util.Base64.getEncoder()
        val head = JSONObject().put("app", "xtream-tv-player").put("v", 2).put("lock", "code").put("salt", enc.encodeToString(salt)).put("iv", enc.encodeToString(iv)).put("r", 30000).toString()
        return "XTVB2\n".toByteArray() + head.toByteArray() + "\n".toByteArray() + c.doFinal(packed)
    }

    /** What 2.5 does with a 3.0 backup that has the library: its lockOf refuses it ("newer version") before changing anything. */
    @Test fun v3RefusedBy25() {
        val out = ByteArrayOutputStream()
        BackupFormat.writeV3(out, Backup.Lock.CODE, code, BackupFormat.rootJson(files(), 1L), ByteArrayInputStream(fakeLibrary(1000)))
        val head = BackupFormat.header(out.toByteArray())!!.first
        // 2.5: runCatching { Lock.valueOf(h.optString("lock").uppercase()) }.getOrNull() ?: throw "newer version"
        assertTrue(Backup.Lock.values().none { it.name == head.optString("lock").uppercase() })
        assertEquals("v3", head.optString("lock"))
        // 3.0 knows the real lock.
        assertEquals(Backup.Lock.CODE, BackupFormat.lockOf(out.toByteArray()))
    }

    // ---- v3 (3.0 with the library, in pieces) ----

    private fun v3(json: ByteArray?, library: ByteArray?, lock: Backup.Lock = Backup.Lock.CODE, secret: String? = code): ByteArray =
        ByteArrayOutputStream().also { BackupFormat.writeV3(it, lock, secret, json, library?.let { b -> ByteArrayInputStream(b) }) }.toByteArray()

    private fun read(bytes: ByteArray, secret: String? = code): Triple<ByteArray?, Boolean, ByteArray> {
        val lib = ByteArrayOutputStream()
        val (json, has) = BackupFormat.readV3(ByteArrayInputStream(bytes), secret) { lib }
        return Triple(json, has, lib.toByteArray())
    }

    @Test fun v3SettingsAndLibrary() {
        val json = BackupFormat.rootJson(files(), 7L)
        val library = fakeLibrary(3 * BackupFormat.CHUNK + 12345) // several pieces
        val bytes = v3(json, library)
        assertTrue(BackupFormat.isV3(bytes))
        val (back, has, lib) = read(bytes)
        assertArrayEquals(json, back)
        assertTrue(has)
        assertArrayEquals(library, lib)
        // The settings are the same backup as ever (with the 3.0 store).
        val root = BackupFormat.parseRoot(back!!)
        assertTrue(root.files.has("episode_works"))
        assertNull(root.library)
    }

    @Test fun v3LibraryAlone() {
        val library = fakeLibrary(BackupFormat.CHUNK) // exactly one full piece
        val (json, has, lib) = read(v3(null, library, Backup.Lock.TRANSFER, "654321"), "654321")
        assertNull(json)
        assertTrue(has)
        assertArrayEquals(library, lib)
    }

    @Test fun v3NoProtection() {
        val json = BackupFormat.rootJson(files(), 1L)
        val (back, has, _) = read(v3(json, null, Backup.Lock.NONE, null), null)
        assertArrayEquals(json, back)
        assertFalse(has)
    }

    @Test(expected = BackupFormat.WrongSecret::class)
    fun v3WrongCode() {
        read(v3(BackupFormat.rootJson(files(), 1L), fakeLibrary(2000)), "AAAAAAAAA")
    }

    @Test fun v3CutShort() {
        val bytes = v3(BackupFormat.rootJson(files(), 1L), fakeLibrary(2 * BackupFormat.CHUNK + 10))
        // A copy that stopped early, inside the last piece: noticed, not taken as complete.
        val cut = bytes.copyOf(bytes.size - 30)
        try { read(cut); fail("a cut file was accepted") } catch (e: BackupFormat.WrongSecret) { fail("a cut file is not a wrong code") } catch (e: IOException) { }
        // Cut exactly at a piece boundary (the "last" piece missing).
        val boundary = boundaryBeforeLast(bytes)
        try { read(bytes.copyOf(boundary)); fail("a file without its last piece was accepted") } catch (e: BackupFormat.WrongSecret) { fail("not a wrong code") } catch (e: IOException) { }
    }

    /** Where the last piece starts. */
    private fun boundaryBeforeLast(bytes: ByteArray): Int {
        var pos = BackupFormat.header(bytes)!!.second
        var start = pos
        while (pos < bytes.size) {
            start = pos
            val n = ((bytes[pos].toInt() and 0xFF) shl 24) or ((bytes[pos + 1].toInt() and 0xFF) shl 16) or ((bytes[pos + 2].toInt() and 0xFF) shl 8) or (bytes[pos + 3].toInt() and 0xFF)
            pos += 4 + n
        }
        return start
    }

    @Test fun v3DamagedPiece() {
        val bytes = v3(BackupFormat.rootJson(files(), 1L), fakeLibrary(2 * BackupFormat.CHUNK))
        val bad = bytes.copyOf()
        bad[bad.size - 100] = (bad[bad.size - 100].toInt() xor 1).toByte()
        try { read(bad); fail("a damaged file was accepted") } catch (e: BackupFormat.WrongSecret) { fail("damage in a later piece is not a wrong code") } catch (e: IOException) { }
    }

    // ---- Reading what is inside ----

    @Test fun kinds() {
        assertEquals(BackupFormat.Kind.SQLITE, BackupFormat.kindOf("SQLite format 3\u0000xxxx".toByteArray(Charsets.ISO_8859_1)))
        assertEquals(BackupFormat.Kind.GZIP, BackupFormat.kindOf(byteArrayOf(0x1f, 0x8b.toByte(), 8, 0)))
        assertEquals(BackupFormat.Kind.JSON, BackupFormat.kindOf("{\"app\":1}".toByteArray()))
        assertEquals(BackupFormat.Kind.OTHER, BackupFormat.kindOf("hello".toByteArray()))
    }

    @Test fun oldPlainBackup() {
        val old = JSONObject().put("app", "xtream-tv-player").put("files", files()).toString().toByteArray()
        assertTrue(BackupFormat.isOldPlain(old))
        assertNull(BackupFormat.lockOf(old))
        assertTrue(BackupFormat.parseRoot(old).files.has("xtream"))
    }

    @Test fun notABackup() {
        for (bad in listOf("{\"app\":\"other\"}", "{\"app\":\"xtream-tv-player\"}", "{\"app\":\"xtream-tv-player\",\"files\":{}}", "not json")) {
            try { BackupFormat.parseRoot(bad.toByteArray()); fail("accepted: $bad") } catch (e: IOException) { }
        }
    }

    @Test fun newerLockRefused() {
        val head = "XTVB2\n{\"app\":\"xtream-tv-player\",\"v\":9,\"lock\":\"quantum\"}\n".toByteArray()
        try { BackupFormat.lockOf(head); fail("a lock from a newer app was accepted") } catch (e: IOException) { assertTrue(e.message!!.contains("newer")) }
    }
}
