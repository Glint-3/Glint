package com.osama.xtreamtv

import org.json.JSONObject

/**
 * Kept between starts (Foundations fd9): has a saved list changed at the provider?
 *
 * A list checked behind the screen (XtreamApi.refreshInBackground) used to be downloaded whole as
 * text and compared with the saved file read whole as text: two copies of a 20,000-title list in
 * memory at once on a TV with 300 MB. Now:
 * - The provider is asked "only if changed" when it gave something to compare last time (an ETag
 *   or a Last-Modified date). Most Xtream panels give neither for player_api.php; those that do
 *   answer 304 and nothing is downloaded.
 * - Otherwise the answer goes straight into a file while its fingerprint (SHA-1) is taken, and that
 *   fingerprint is compared with the saved list's, kept next to it (the ".meta" file). Same
 *   fingerprint: the saved list stays as it is and counts as fresh again.
 * A list's size or count alone is never trusted: one changed date in a list keeps its size.
 *
 * Pure logic here (unit tested); the files and the network are in XtreamApi.
 */
object ListCheck {

    /** What is known about a saved list: the provider's validators, and the list's fingerprint and size. */
    data class Saved(val etag: String?, val lastModified: String?, val sha1: String?, val length: Long)

    enum class Answer {
        /** The provider said "not modified", or the same list came again: keep the saved one, fresh again. */
        UNCHANGED,
        /** A different list came: it replaces the saved one. */
        CHANGED,
        /** An empty answer: keep the saved list as it is (not counted as fresh; it is checked again later). */
        KEEP_OLD,
    }

    /** Headers asking the provider to answer 304 when nothing changed (only what it gave last time). */
    fun askHeaders(saved: Saved?): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        saved?.etag?.takeIf { it.isNotBlank() }?.let { out["If-None-Match"] = it }
        saved?.lastModified?.takeIf { it.isNotBlank() }?.let { out["If-Modified-Since"] = it }
        return out
    }

    /**
     * [code]: the provider's answer code. [oldSha1]: the saved list's fingerprint (null when unknown:
     * then any list that came counts as changed, as before). [newSha1]/[hasContent]: what came.
     */
    fun decide(code: Int, oldSha1: String?, newSha1: String?, hasContent: Boolean): Answer = when {
        code == 304 -> Answer.UNCHANGED
        !hasContent || newSha1 == null -> Answer.KEEP_OLD
        oldSha1 != null && oldSha1.equals(newSha1, ignoreCase = true) -> Answer.UNCHANGED
        else -> Answer.CHANGED
    }

    /**
     * Is this answer something that is not a list at all? (21 Dec: a provider's "login refused", an error page or the
     * account's facts replaced the saved playlist, and Glint was empty until the next check.) [head]: how the answer
     * begins. For a list that is already saved: anything of this kind keeps the saved one.
     */
    fun notAList(head: String): Boolean {
        val t = head.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        return t.isNotEmpty() && t[0] != '[' && (t[0] != '{' || t.contains("\"user_info\""))
    }

    /**
     * An answer that must never be saved or shown as an empty playlist: a refused login, or a web page. (The account's
     * facts with the login accepted are some panels' answer to a kind they do not have, such as series: that is empty.)
     */
    fun refused(head: String): Boolean {
        val t = head.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        return t.startsWith("<") || (t.startsWith("{") && t.contains("\"user_info\"") && REFUSED.containsMatchIn(t))
    }
    private val REFUSED = Regex("\"auth\"\\s*:\\s*\"?(0|false)\\b")
    /** How much of an answer [notAList] and [refused] look at. */
    const val HEAD = 2048

    /** A byte that is not blank (a list made only of spaces and line ends is an empty answer). */
    fun isContent(b: Int): Boolean = b != ' '.code && b != '\n'.code && b != '\r'.code && b != '\t'.code

    fun encode(s: Saved): String = JSONObject()
        .put("etag", s.etag ?: JSONObject.NULL)
        .put("last_modified", s.lastModified ?: JSONObject.NULL)
        .put("sha1", s.sha1 ?: JSONObject.NULL)
        .put("length", s.length)
        .toString()

    /** Null when the text is not a saved record (a missing or broken file: the list is fingerprinted again). */
    fun decode(text: String?): Saved? = runCatching {
        if (text.isNullOrBlank()) return null
        val o = JSONObject(text)
        fun str(k: String) = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotEmpty() }
        Saved(str("etag"), str("last_modified"), str("sha1"), o.optLong("length", -1))
    }.getOrNull()

    /** Hex of a digest. */
    fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return sb.toString()
    }

    private val HEX = "0123456789abcdef".toCharArray()
}
