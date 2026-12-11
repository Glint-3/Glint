package com.osama.xtreamtv

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Moving the filled library from the Glint test app into Glint on the same TV (fd15, 2026-11-18).
 *
 * The test app is a separate app (its own data), so at the 3.0 release its library would be left
 * behind. Each app has this small door: the released Glint asks the test app for its library file,
 * the test app makes it (as for a library backup: playlists as fingerprints, no logins, addresses or
 * keys) and hands it over, and Glint adds it with the usual Restore (only adds; Undo puts it back).
 *
 * Only an app signed with this app's own key may ask: the door checks who is asking on every request.
 * Nothing leaves the TV. Since 3.0 has its own key (10 Dec) this works only between builds signed alike;
 * otherwise the library moves with a library data file (Settings, Library data).
 */
class LibraryShare : ContentProvider() {

    companion object {
        /** The Glint test app's package (built with -PglintTest). */
        const val TEST_PACKAGE = "com.osama.xtreamtv.glinttest"
        private const val PATH = "/library"

        /** Set by the app once its library can be opened (a request may arrive while the app is still starting). */
        @Volatile var appReady = false

        private fun authority(pkg: String) = "$pkg.libraryshare"

        /** The released app on a TV that also has the Glint test app. */
        fun canBring(context: Context): Boolean = !BuildConfig.GLINT_TEST && runCatching {
            val pm = context.packageManager
            // And signed with this app's key: the door refuses anyone else. Glint 3.0 has its own key (10 Dec), so
            // beside a test app signed with the older one the line is not offered (it could only fail).
            pm.resolveContentProvider(authority(TEST_PACKAGE), 0) != null &&
                pm.checkSignatures(context.packageName, TEST_PACKAGE) == PackageManager.SIGNATURE_MATCH
        }.getOrDefault(false)

        /** Asks the Glint test app for its library and returns it as a file here. Off the screen's thread (it can take a minute). */
        fun bring(context: Context): File {
            val out = File(context.cacheDir, "library-from-test.xtlib")
            out.delete()
            val input = context.contentResolver.openInputStream(Uri.parse("content://${authority(TEST_PACKAGE)}$PATH"))
                ?: throw IOException("Glint test didn't answer. Open it once, then try again.")
            input.use { i -> out.outputStream().buffered(64 * 1024).use { i.copyTo(it, 64 * 1024) } }
            if (!Library.looksLikeLibrary(out)) { out.delete(); throw IOException("Glint test sent something that isn't library data.") }
            Diag.log("library", "library brought from the test app (${out.length() / (1024 * 1024)} MB packed)")
            return out
        }
    }

    override fun onCreate(): Boolean = true

    /** Only apps signed with this app's key. */
    private fun callerAllowed(): Boolean {
        val ctx = context ?: return false
        val uid = Binder.getCallingUid()
        if (uid == android.os.Process.myUid()) return true
        val pm = ctx.packageManager
        return runCatching { pm.checkSignatures(uid, android.os.Process.myUid()) == PackageManager.SIGNATURE_MATCH }.getOrDefault(false)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (!callerAllowed()) throw SecurityException("Not allowed")
        if (mode != "r" || uri.path != PATH) throw FileNotFoundException()
        val ctx = context ?: throw FileNotFoundException()
        // A request that started the app waits for it to finish starting (at most 20 s).
        val until = System.currentTimeMillis() + 20_000
        while (!appReady && System.currentTimeMillis() < until) Thread.sleep(100)
        if (!appReady) throw FileNotFoundException("Not ready")
        val out = File(ctx.cacheDir, "library-share.xtlib")
        synchronized(LibraryShare::class.java) {
            try {
                Library.writePacked(ctx, out)
            } catch (e: Exception) {
                out.delete()
                throw FileNotFoundException(e.message ?: "The library couldn't be made")
            }
        }
        Diag.log("library", "library handed to the other app")
        return ParcelFileDescriptor.open(out, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String = "application/octet-stream"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
