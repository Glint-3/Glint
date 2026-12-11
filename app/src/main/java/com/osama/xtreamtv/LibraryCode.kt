package com.osama.xtreamtv

import android.content.Context
import java.security.MessageDigest

/**
 * The family library code (plan y17 stage two, keeper/FORMAT.md, keeper/libcode.py).
 *
 * A code is 8 letters from 32 (no 0, O, 1 or I, so nothing is misread), shown as "GLINT 7Q4K-M3XP".
 * It leads to a folder on the library's server whose name is a hash of the code, so the code itself
 * never appears in an address, a server log or the app's own logs. The keeper makes the same folder
 * (libcode.py `folder_of`); [folderOf] must stay equal to it (LibraryCodeTest).
 *
 * The code is a setting of this TV (SharedPreferences "library"), never part of the library data:
 * it is not in a library file, a backup, a diagnostics report or a log line.
 */
object LibraryCode {
    const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    const val LENGTH = 8

    /** "glint 7q4k-m3xp", "7Q4KM3XP" -> "7Q4KM3XP"; null when it is not a code. */
    fun normalize(text: String?): String? {
        val t = (text ?: return null).uppercase().replace("GLINT", "").filter { it != '-' && !it.isWhitespace() }
        return t.takeIf { it.length == LENGTH && it.all { c -> c in ALPHABET } }
    }

    /** The letter is one a code may hold (the letter grid and the phone page accept only these). */
    fun allowed(c: Char): Boolean = c.uppercaseChar() in ALPHABET

    /** The folder on the server: "l" + the first 24 letters of SHA-256("glint-library:" + code). */
    fun folderOf(code: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(("glint-library:$code").toByteArray(Charsets.US_ASCII))
        return "l" + d.joinToString("") { "%02x".format(it) }.take(24)
    }

    /** "7Q4KM3XP" -> "7Q4K-M3XP" (after "GLINT" on screen). */
    fun shown(code: String): String = code.take(4) + "-" + code.drop(4)

    private fun prefs(context: Context) = context.getSharedPreferences("library", Context.MODE_PRIVATE)

    /** This TV's code, or null when none was given. */
    fun saved(context: Context): String? = normalize(prefs(context).getString("code", null))

    fun save(context: Context, code: String) {
        val c = normalize(code) ?: return
        val sp = prefs(context)
        // When the code was given here (a new or changed code only; the daily report says it, so a TV removed on the
        // dashboard and given the code again is let back in).
        val before = normalize(sp.getString("code", null))
        if (before != null && before != c && before.let(::folderOf) != folderOf(c)) LibraryUpdate.tellLeaving(context.applicationContext, before)   // another family's library: the old dashboard is told
        if (before != c || sp.getLong("code_at", 0L) == 0L) sp.edit().putLong("code_at", System.currentTimeMillis()).apply()
        sp.edit().putString("code", c).apply()
    }

    /** When the code was given on this TV, 0 when not known. */
    fun givenAt(context: Context): Long = prefs(context).getLong("code_at", 0L)

    /** The code taken off this TV. [tell]: the library's dashboard is told (not after a removal made there). */
    fun forget(context: Context, tell: Boolean = true) {
        if (tell) saved(context)?.let { LibraryUpdate.tellLeaving(context.applicationContext, it) }
        prefs(context).edit().remove("code").remove("code_at").apply()
        LibraryUpdate.forget(context)
    }

    /**
     * The library's server, ending in "/". Empty until hosting exists (the page then says the
     * library cannot be reached). Test builds may point it at the laptop (keeper/serve.py:
     * "http://10.0.2.2:8787/") with the LIBRARY_SERVER broadcast.
     */
    fun server(context: Context): String {
        val test = if (BuildConfig.GLINT_TEST) prefs(context).getString("server", null) else null
        return (test ?: DEFAULT_SERVER).let { if (it.isEmpty() || it.endsWith("/")) it else "$it/" }
    }

    fun setServerForTests(context: Context, url: String?) {
        if (BuildConfig.GLINT_TEST) prefs(context).edit().putString("server", url).apply()
    }

    /** Set when the library is hosted (phase 6, Cloudflare Pages). */
    // The family library on Cloudflare Pages (keeper/host.py; owner, 26 Nov). The page and the Settings line
    // show from now on (they wait for a server).
    const val DEFAULT_SERVER = "https://glint-library.pages.dev/"
}
