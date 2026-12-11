package com.osama.xtreamtv

import android.content.Context

/**
 * The words shown when something could not be loaded: one place, plain, and never the raw error
 * (2 Dec: Movies showed "Failed to connect to" with the provider's address under it). The raw error
 * still goes to the problem report, where [Redact] cleans it.
 */
object Problem {

    /** What a screen says when the provider's data could not be had. */
    fun words(context: Context, e: Throwable): String = words(e, Net.online(context))

    /** The same in two parts, for a page's problem shape: what is wrong, then what to do. */
    fun state(context: Context, e: Throwable): Pair<String, String> = state(e, Net.online(context))

    internal fun state(e: Throwable, online: Boolean): Pair<String, String> {
        val m = e.message.orEmpty()
        return when {
            !online -> "No internet on this TV" to "Check the Wi-Fi. What is saved on this TV still works."
            m.contains("Access denied") || m.contains("Wrong username or password") -> "The provider refused this playlist" to "Check your account with them."
            e is org.json.JSONException || m.contains("invalid response") -> "The provider's answer couldn't be read" to "Try again in a moment."
            e is java.io.IOException -> "The provider isn't answering" to "What is saved on this TV still works. Try again in a moment."
            else -> "Something went wrong" to "Try again in a moment."
        }
    }

    internal fun words(e: Throwable, online: Boolean): String {
        val m = e.message.orEmpty()
        return when {
            !online -> "No internet on this TV. Check the Wi-Fi."
            m.contains("Access denied") || m.contains("Wrong username or password") -> "The provider refused this playlist. Check your account with them."
            e is org.json.JSONException || m.contains("invalid response") -> "The provider's answer couldn't be read. Try again in a moment."
            e is java.io.IOException -> "The provider isn't answering. Try again in a moment."
            else -> "Something went wrong. Try again."
        }
    }

    /**
     * For places whose errors are mostly Glint's own sentences (Backup, the library): the sentence when
     * it is clean, else [fallback]. Network errors and anything with an address in it are never shown.
     */
    fun own(e: Throwable, fallback: String): String {
        if (noRoom(e)) return NO_ROOM
        val m = e.message?.trim().orEmpty()
        val network = e is java.net.SocketException || e is java.net.UnknownHostException || e is java.net.SocketTimeoutException || e is javax.net.ssl.SSLException
        return if (m.isEmpty() || network || ADDRESS.containsMatchIn(m)) fallback else m
    }

    const val NO_ROOM = "There is not enough room on this TV. Free some room in the TV's storage settings, then try again."

    /** The TV's storage filled up: said by the database ("database or disk is full") or by the file system (ENOSPC), anywhere in the chain. */
    fun noRoom(e: Throwable): Boolean {
        var t: Throwable? = e
        var depth = 0
        while (t != null && depth++ < 8) {
            val m = t.message.orEmpty()
            if (t.javaClass.simpleName == "SQLiteFullException" || FULL.containsMatchIn(m)) return true
            t = t.cause
        }
        return false
    }

    private val FULL = Regex("""disk is full|SQLITE_FULL|ENOSPC|No space left""", RegexOption.IGNORE_CASE)

    // An address: with ://, an IP number, a port, a folder of the TV's storage, or a name like server.example.
    private val ADDRESS = Regex("""://|\d{1,3}(\.\d{1,3}){3}|:\d{2,5}\b|/(data|storage|sdcard)/|\b[\w-]+\.[a-z]{2,}\b""", RegexOption.IGNORE_CASE)
}
