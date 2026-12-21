package com.osama.xtreamtv

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * The backup file itself (fd15, 2026-11-18): how it is locked and laid out, with nothing from
 * Android, so the computer's unit tests can make and read one.
 *
 * Two layouts, both starting "XTVB2" and a header line:
 * - **v2** (2.5 and 3.0 without the library): the whole backup packed and locked in one piece. 2.5
 *   reads it; the stores 3.0 added are extra entries 2.5 skips.
 * - **v3** (3.0 with the library): locked in pieces of 1 MB, so a TV never holds a 40 MB library in
 *   memory to lock or open it. Its header says `"lock":"v3"`, which 2.5 does not know: 2.5 answers
 *   "This backup is from a newer version of the app" and changes nothing.
 *   Inside: the settings (packed JSON, its length first), then the library file as it is (already packed).
 */
object BackupFormat {

    val MAGIC = "XTVB2\n".toByteArray()
    const val APP = "xtream-tv-player"
    private const val APP_SECRET = "xtream-tv-player/backup/v2"
    /** Each locked piece of a v3 file holds this much. */
    const val CHUNK = 1 shl 20

    /**
     * Free room a backup with the library data needs while it is made: a scrubbed copy of the library
     * (its full size), then its packed form beside it (about half at worst), and a margin so the TV is
     * never filled to the last byte (11 Dec: a 260 MB library filled a TV with 300 MB free and failed).
     */
    fun roomForLibrary(libraryBytes: Long): Long = if (libraryBytes <= 0) 0 else libraryBytes + libraryBytes / 2 + 50L * 1_048_576
    /** No O/0 or I/1: nothing to mix up when typing the code. */
    private const val CODE_LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    class WrongSecret : IOException("Wrong code or password")

    // ---- What goes into a backup ----

    /** The settings file and each playlist's file are always in it ("xtream", "playlist_<id>"). */
    const val GLOBAL = "xtream"
    val PLAYLIST_FILE = Regex("^playlist_[A-Za-z0-9_-]+$")

    /**
     * Stores 3.0 added that belong to the person, not to this TV: which episode of which series an
     * episode is (watched by work, fd4) and what "new episodes" were already seen. 2.5 skips them.
     * Not here on purpose: the keys ("ratings"), the fill's progress, caches (Top 10, Picked for you,
     * dubbed copies, old picture store), and this TV's own phone and start-up notes.
     */
    val EXTRA_STORES = listOf("episode_works", "new_episodes", "taste_picks")

    /** Those of [EXTRA_STORES] whose entries each belong to one playlist. */
    val PER_PLAYLIST_STORES = setOf("episode_works", "new_episodes")

    /**
     * Whether an entry of one of [EXTRA_STORES] belongs to one of the playlists [ids]: a backup of
     * chosen playlists carries nothing of the others (their series' names would be in it). Entries
     * are keyed "<playlist>:<episode>" (episode_works) and "list_<playlist>", "at_<playlist>",
     * "known_<playlist>_<series>", "first_<playlist>_<series>" (new_episodes).
     */
    fun extraBelongs(key: String, ids: Set<String>): Boolean = ids.any { id ->
        key.startsWith("$id:") || key == "list_$id" || key == "at_$id" || key.startsWith("known_${id}_") || key.startsWith("first_${id}_")
    }

    /**
     * Never in a backup: problem report notes, this TV's home screen entries and its PIN (fd26, 9 Dec: the PIN came
     * with "Use the backup's settings" or Replace, and could lock a family out of another TV). They belong to this TV.
     */
    val NEVER = Regex("^(diag_|watch_next_|settings_pinned_for|pin_|family_switches).*")

    fun carried(store: String): Boolean = store == GLOBAL || PLAYLIST_FILE.matches(store) || store in EXTRA_STORES

    fun keepKey(key: String): Boolean = !NEVER.matches(key)

    // ---- Codes and keys ----

    fun newCode(random: SecureRandom = SecureRandom()): String = (1..9).map { CODE_LETTERS[random.nextInt(CODE_LETTERS.length)] }.joinToString("")

    fun cleanCode(typed: String): String = typed.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }

    fun secretFor(lock: Backup.Lock, secret: String?): String = when (lock) {
        Backup.Lock.NONE -> APP_SECRET
        Backup.Lock.CODE -> APP_SECRET + ":" + cleanCode(secret.orEmpty())
        Backup.Lock.PASSWORD -> APP_SECRET + ":p:" + secret.orEmpty()
        Backup.Lock.TRANSFER -> APP_SECRET + ":t:" + secret.orEmpty().filter { it.isDigit() }
    }

    private fun key(secret: String, salt: ByteArray, rounds: Int): SecretKeySpec {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
        return SecretKeySpec(f.generateSecret(PBEKeySpec(secret.toCharArray(), salt, rounds, 256)).encoded, "AES")
    }

    private fun rounds(lock: Backup.Lock) = if (lock == Backup.Lock.NONE) 1000 else 30000

    // ---- Base64 (the same text as Android's NO_WRAP; android.util.Base64 is not on the computer) ----

    private const val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun b64(b: ByteArray): String {
        val sb = StringBuilder((b.size + 2) / 3 * 4)
        var i = 0
        while (i < b.size) {
            val n = (b[i].toInt() and 0xFF shl 16) or ((if (i + 1 < b.size) b[i + 1].toInt() and 0xFF else 0) shl 8) or (if (i + 2 < b.size) b[i + 2].toInt() and 0xFF else 0)
            sb.append(B64[n shr 18 and 63]).append(B64[n shr 12 and 63])
            sb.append(if (i + 1 < b.size) B64[n shr 6 and 63] else '=')
            sb.append(if (i + 2 < b.size) B64[n and 63] else '=')
            i += 3
        }
        return sb.toString()
    }

    fun unb64(s: String): ByteArray {
        val out = ByteArrayOutputStream(s.length * 3 / 4)
        var acc = 0
        var bits = 0
        for (ch in s) {
            if (ch == '=') break
            val v = B64.indexOf(ch)
            if (v < 0) { if (ch.isWhitespace()) continue else throw IOException("Damaged backup") }
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) { bits -= 8; out.write(acc shr bits and 0xFF) }
        }
        return out.toByteArray()
    }

    // ---- Header ----

    /** The header line and where the locked part starts; null when [bytes] does not start like a backup. */
    fun header(bytes: ByteArray): Pair<JSONObject, Int>? {
        if (bytes.size < MAGIC.size || !bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return null
        var end = MAGIC.size
        while (end < bytes.size && bytes[end] != '\n'.code.toByte()) end++
        if (end >= bytes.size) return null
        return runCatching { JSONObject(String(bytes, MAGIC.size, end - MAGIC.size)) }.getOrNull()?.let { it to end + 1 }
    }

    /** Is this (the first bytes of a file is enough) a v3 backup? */
    fun isV3(head: ByteArray): Boolean = header(head)?.first?.optString("lock") == "v3"

    /** How a file is locked (the first bytes are enough for v2 and v3). Null: not a locked backup. Throws for a backup from a newer app. */
    fun lockOf(head: ByteArray): Backup.Lock? {
        val (h, _) = header(head) ?: return null
        val name = if (h.optString("lock") == "v3") h.optString("seal") else h.optString("lock")
        return runCatching { Backup.Lock.valueOf(name.uppercase()) }.getOrNull() ?: throw IOException("This backup is from a newer version of the app")
    }

    /** An old plain backup (2.4 and before): JSON with "app". */
    fun isOldPlain(bytes: ByteArray): Boolean =
        runCatching { JSONObject(String(bytes, Charsets.UTF_8)).optString("app") == APP }.getOrDefault(false)

    // ---- v2: one piece ----

    fun sealV2(plain: ByteArray, lock: Backup.Lock, secret: String?, random: SecureRandom = SecureRandom()): ByteArray {
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val r = rounds(lock)
        val packed = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(plain) } }.toByteArray()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(secretFor(lock, secret), salt, r), GCMParameterSpec(128, iv))
        val head = JSONObject().put("app", APP).put("v", 2).put("lock", lock.name.lowercase())
            .put("salt", b64(salt)).put("iv", b64(iv)).put("r", r).toString()
        return ByteArrayOutputStream().apply {
            write(MAGIC)
            write(head.toByteArray())
            write('\n'.code)
            write(cipher.doFinal(packed))
        }.toByteArray()
    }

    /** The unlocked contents of a v2 file. Throws [WrongSecret]. */
    fun openV2(bytes: ByteArray, secret: String?): ByteArray {
        val (h, start) = header(bytes) ?: throw IOException("This file isn't locked")
        if (h.optString("lock") == "v3") throw IOException("This file needs to be read in pieces")
        val lock = runCatching { Backup.Lock.valueOf(h.optString("lock").uppercase()) }.getOrNull() ?: throw IOException("This backup is from a newer version of the app")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(secretFor(lock, secret), unb64(h.getString("salt")), h.optInt("r", 30000)), GCMParameterSpec(128, unb64(h.getString("iv"))))
        val packed = try { cipher.doFinal(bytes, start, bytes.size - start) } catch (e: java.security.GeneralSecurityException) { throw WrongSecret() }
        return GZIPInputStream(ByteArrayInputStream(packed)).use { it.readBytes() }
    }

    // ---- v3: in pieces ----

    private fun chunkIv(base: ByteArray, n: Int): ByteArray = base.copyOf().also {
        it[8] = (it[8].toInt() xor (n ushr 24)).toByte(); it[9] = (it[9].toInt() xor (n ushr 16)).toByte()
        it[10] = (it[10].toInt() xor (n ushr 8)).toByte(); it[11] = (it[11].toInt() xor n).toByte()
    }

    /** Each piece is tied to its place and to "the last one", so pieces can't be swapped or cut off unnoticed. */
    private fun chunkAad(n: Int, last: Boolean) = byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte(), if (last) 1 else 0)

    /** Locks what is written to it, piece by piece, into [out]. */
    private class Sealer(private val out: OutputStream, private val key: SecretKeySpec, private val iv: ByteArray) : OutputStream() {
        private val buf = ByteArray(CHUNK)
        private var used = 0
        private var n = 0
        private var closed = false

        private fun emit(last: Boolean) {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, chunkIv(iv, n)))
            c.updateAAD(chunkAad(n, last))
            val sealed = c.doFinal(buf, 0, used)
            out.write(byteArrayOf((sealed.size ushr 24).toByte(), (sealed.size ushr 16).toByte(), (sealed.size ushr 8).toByte(), sealed.size.toByte()))
            out.write(sealed)
            used = 0
            n++
        }

        override fun write(b: Int) { if (used == CHUNK) emit(false); buf[used++] = b.toByte() }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var left = len
            while (left > 0) {
                if (used == CHUNK) emit(false)
                val k = minOf(left, CHUNK - used)
                System.arraycopy(b, o, buf, used, k)
                used += k; o += k; left -= k
            }
        }

        override fun close() {
            if (closed) return
            closed = true
            emit(true)
            out.flush()
        }
    }

    /** Opens the pieces read from [input]; the first piece that won't open means a wrong code, a later one a damaged file. */
    private class Opener(input: InputStream, private val key: SecretKeySpec, private val iv: ByteArray) : InputStream() {
        private val din = DataInputStream(input)
        private var buf = ByteArray(0)
        private var pos = 0
        private var n = 0
        private var done = false

        private fun next(): Boolean {
            if (done) return false
            val size = try { din.readInt() } catch (e: EOFException) { throw IOException("The backup file is cut short") }
            if (size < 16 || size > CHUNK + 16) throw IOException("The backup file is damaged")
            val sealed = ByteArray(size)
            try { din.readFully(sealed) } catch (e: EOFException) { throw IOException("The backup file is cut short") }
            // Try "a middle piece" first, then "the last piece".
            for (last in listOf(false, true)) {
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, chunkIv(iv, n)))
                c.updateAAD(chunkAad(n, last))
                val plain = try { c.doFinal(sealed) } catch (e: java.security.GeneralSecurityException) { null } ?: continue
                buf = plain; pos = 0; n++
                if (last) done = true
                return true
            }
            if (n == 0) throw WrongSecret()
            throw IOException("The backup file is damaged")
        }

        override fun read(): Int {
            while (pos >= buf.size) if (!next()) return -1
            return buf[pos++].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (pos >= buf.size) if (!next()) return -1
            val k = minOf(len, buf.size - pos)
            System.arraycopy(buf, pos, b, off, k)
            pos += k
            return k
        }
    }

    /**
     * A v3 file into [out]: the settings [json] (null for a library alone) and the library read from
     * [library] (null for none). [out] is not closed.
     */
    fun writeV3(out: OutputStream, lock: Backup.Lock, secret: String?, json: ByteArray?, library: InputStream?, random: SecureRandom = SecureRandom()) {
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val r = rounds(lock)
        val head = JSONObject().put("app", APP).put("v", 3).put("lock", "v3").put("seal", lock.name.lowercase())
            .put("salt", b64(salt)).put("iv", b64(iv)).put("r", r).put("settings", json != null).put("library", library != null).toString()
        out.write(MAGIC)
        out.write(head.toByteArray())
        out.write('\n'.code)
        val sealer = Sealer(out, key(secretFor(lock, secret), salt, r), iv)
        val packed = if (json == null) ByteArray(0) else ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(json) } }.toByteArray()
        sealer.write(byteArrayOf((packed.size ushr 24).toByte(), (packed.size ushr 16).toByte(), (packed.size ushr 8).toByte(), packed.size.toByte()))
        sealer.write(packed)
        library?.copyTo(sealer, 64 * 1024)
        sealer.close()
    }

    /**
     * Reads a v3 file from [input] (its header included): returns the settings JSON (null when there
     * were none) and writes the library, when there is one, into what [libraryOut] gives. Throws
     * [WrongSecret] for a wrong code or password, IOException for a damaged or cut-short file.
     */
    fun readV3(input: InputStream, secret: String?, libraryOut: () -> OutputStream): Pair<ByteArray?, Boolean> {
        val headBytes = ByteArrayOutputStream()
        for (i in MAGIC.indices) headBytes.write(input.read())
        if (!headBytes.toByteArray().contentEquals(MAGIC)) throw IOException("This isn't a Glint backup file")
        while (true) {
            val b = input.read()
            if (b < 0) throw IOException("This isn't a Glint backup file")
            headBytes.write(b)
            if (b == '\n'.code) break
            if (headBytes.size() > 4096) throw IOException("This isn't a Glint backup file")
        }
        val h = header(headBytes.toByteArray())?.first ?: throw IOException("This isn't a Glint backup file")
        if (h.optString("lock") != "v3") throw IOException("This file is not in pieces")
        val lock = runCatching { Backup.Lock.valueOf(h.optString("seal").uppercase()) }.getOrNull() ?: throw IOException("This backup is from a newer version of the app")
        val opener = Opener(input, key(secretFor(lock, secret), unb64(h.getString("salt")), h.optInt("r", 30000)), unb64(h.getString("iv")))
        val din = DataInputStream(opener)
        val len = din.readInt()
        if (len < 0 || len > 256 * 1024 * 1024) throw IOException("The backup file is damaged")
        val json = if (len == 0) null else ByteArray(len).also { din.readFully(it) }.let { p -> GZIPInputStream(ByteArrayInputStream(p)).use { it.readBytes() } }
        var hasLibrary = false
        if (h.optBoolean("library")) {
            libraryOut().use { o -> if (opener.copyTo(o, 64 * 1024) > 0) hasLibrary = true }
        } else if (opener.read() >= 0) throw IOException("The backup file is damaged")
        // Read to the end: the last piece must be there.
        while (opener.read() >= 0) { }
        return json to hasLibrary
    }

    // ---- What an unlocked part is ----

    enum class Kind { SQLITE, GZIP, JSON, OTHER }

    fun kindOf(head: ByteArray): Kind = when {
        head.size >= 16 && String(head, 0, 15, Charsets.ISO_8859_1) == "SQLite format 3" -> Kind.SQLITE
        head.size >= 2 && head[0] == 0x1f.toByte() && head[1] == 0x8b.toByte() -> Kind.GZIP
        head.isNotEmpty() && (head[0] == '{'.code.toByte() || head[0] == ' '.code.toByte() || head[0] == '\n'.code.toByte()) -> Kind.JSON
        else -> Kind.OTHER
    }

    /** A backup's JSON: its settings files, the library inside a 2.5-style backup (or null), and when it was made. */
    class Root(val files: JSONObject, val library: ByteArray?, val created: Long)

    fun parseRoot(plain: ByteArray): Root {
        val root = try { JSONObject(String(plain, Charsets.UTF_8)) } catch (e: Exception) { throw IOException("This isn't a Glint backup file") }
        if (root.optString("app") != APP) throw IOException("This isn't a Glint backup file")
        val files = root.optJSONObject("files") ?: throw IOException("The backup is empty")
        if (!files.has(GLOBAL)) throw IOException("The backup has no playlists")
        val library = root.optString("library", "").takeIf { it.isNotEmpty() }?.let { unb64(it) }
        return Root(files, library, root.optLong("created"))
    }

    /** The JSON of a backup: [files] as the app keeps them. Version 2 (the library, when included, travels beside it in v3). */
    fun rootJson(files: JSONObject, created: Long): ByteArray =
        JSONObject().put("app", APP).put("version", 2).put("created", created).put("files", files).toString().toByteArray()
}
