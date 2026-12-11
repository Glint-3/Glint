package com.osama.xtreamtv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The family TV guide list (TV guide plan, owner 27 Nov): the family library carries guide ADDRESSES (never the
 * guides), so every family TV has a guide with no setup. The owner approves the list on the dashboard
 * (keeper/daily/src/guides.js); each TV downloads the guides itself (main session's GuideSources reads
 * [addresses] in front of the TV's own ones).
 *
 * - Refreshed once a day inside the daily update (LibraryUpdate.run), signed with a DAILY key; the last good list
 *   stays when the keeper cannot be reached or the seal is wrong.
 * - A public address added on this TV can be offered to the family list ([offer]); it is sent with the next daily
 *   update and joins only when the owner approves. An address with a login or a key never leaves this TV.
 * - Without a family code: an empty list.
 */
object LibraryGuides {

    private const val PREFS = "library"
    private const val MAX = 30
    private const val MAX_OFFERS = 10
    private const val MAX_FIX_OUT = 100
    private const val MAX_FIXES = 3000

    class Guide(val url: String, val name: String)

    /**
     * A shared "Choose guide" fix: [k] = [keyOf] the channel's guide id (never its name); [url] + [id] = the guide
     * channel chosen, or both null = no guide for that channel. A TV's own fix wins over the family's.
     */
    class Fix(val k: String, val url: String?, val id: String?)

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The family list's addresses in the owner's order (earlier wins a channel two guides have). */
    fun addresses(c: Context): List<String> = guides(c).map { it.url }

    /** The family list as last verified (names for Settings: "epgshare01 · Arabic"). */
    fun guides(c: Context): List<Guide> {
        if (LibraryCode.saved(c) == null) return emptyList()
        return runCatching { parse(prefs(c).getString("family_guides", null) ?: return emptyList()) }.getOrDefault(emptyList())
    }

    /** The family's shared channel fixes as last verified (main session's GuideFixes.familyFixes reads them). */
    fun fixes(c: Context): List<Fix> {
        if (LibraryCode.saved(c) == null) return emptyList()
        return runCatching { parseFixes(prefs(c).getString("family_guides", null) ?: return emptyList()) }.getOrDefault(emptyList())
    }

    /**
     * Shares this TV's choice for one channel ([guideId], main's GuideFixes key) with the family: [url] + [id], or
     * both null for "no guide". Only public addresses; sent with the next daily update. False when not shared.
     */
    fun shareFix(c: Context, guideId: String, url: String?, id: String?): Boolean {
        val key = keyOf(c, guideId)
        if (key == null || guideId.isBlank()) return false
        val none = url == null || id == null
        if (!none && (!isPublic(url!!) || leaksAccount(c, url) || id!!.length > 200 || id.isBlank())) return false
        val o = JSONObject().put("k", key)
        if (none) o.put("none", true) else o.put("url", url).put("id", id)
        val k = o.getString("k")
        val list = pendingFixes(c).filterNot { it.optString("k") == k } + o
        prefs(c).edit().putString("guide_fix_out", JSONArray(list.takeLast(MAX_FIX_OUT)).toString()).apply()
        return true
    }

    /**
     * Offers [url] (added on this TV) to the family list. False when it is not public (a login or key in it), when
     * the family list already has it, or without a family code. Sent with the next daily update.
     */
    fun offer(c: Context, url: String): Boolean {
        val u = url.trim()
        if (LibraryCode.saved(c) == null || !isPublic(u) || leaksAccount(c, u) || u in addresses(c)) return false
        val list = pending(c)
        if (u in list) return true
        prefs(c).edit().putString("guide_offers", JSONArray((list + u).takeLast(MAX_OFFERS)).toString()).apply()
        return true
    }

    /**
     * The daily step (LibraryUpdate.run, after the days): the signed list again, then the waiting offers. Never
     * throws; a failure keeps the last good list and the offers for the next day.
     */
    fun refresh(c: Context, server: String, code: String, nick: String) {
        runCatching { LibraryFetch.guidesFile(server, code) }.onSuccess { text ->
            // Review 28 Nov: an old signed copy (served again) never brings back what the owner removed.
            val made = runCatching { JSONObject(text ?: "").optLong("made") }.getOrDefault(0L)
            val had = prefs(c).getLong("family_guides_made", 0L)
            if (text != null && made >= had && runCatching { parse(text) }.isSuccess) prefs(c).edit().putString("family_guides", text).putLong("family_guides_made", made).apply()
        }
        fun keep(status: Int) = status == 0 || status == 429 || status >= 500   // kept for the next day; 200 and 400 are done
        val waiting = pending(c)
        if (waiting.isNotEmpty()) {
            val left = waiting.filter { u -> keep(LibraryFetch.postGuideOffer(server, code, JSONObject().put("url", u).put("nick", nick).toString(), "guide-offer")) }
            prefs(c).edit().putString("guide_offers", JSONArray(left).toString()).apply()
        }
        val fixes = pendingFixes(c)
        if (fixes.isNotEmpty()) {
            val left = fixes.filter { f -> keep(LibraryFetch.postGuideOffer(server, code, JSONObject(f.toString()).put("nick", nick).toString(), "guide-fix")) }
            prefs(c).edit().putString("guide_fix_out", JSONArray(left).toString()).apply()
        }
    }

    fun forget(c: Context) = prefs(c).edit().remove("family_guides").remove("family_guides_made").remove("guide_offers").remove("guide_fix_out").apply()

    private fun pendingFixes(c: Context): List<JSONObject> =
        runCatching { JSONArray(prefs(c).getString("guide_fix_out", "[]")).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } }.getOrDefault(emptyList())

    private fun pending(c: Context): List<String> =
        runCatching { JSONArray(prefs(c).getString("guide_offers", "[]")).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())

    // ---- plain; unit tested ----

    /** The signed list's text: format 1, public http(s) addresses only, at most [MAX], duplicates dropped. */
    fun parse(text: String): List<Guide> {
        val o = JSONObject(text)
        require(o.optInt("format") == 1) { "unknown guide list" }
        val a = o.optJSONArray("guides") ?: return emptyList()
        val out = LinkedHashMap<String, Guide>()
        for (i in 0 until a.length()) {
            val g = a.optJSONObject(i) ?: continue
            val u = g.optString("url").trim()
            if (!isPublic(u) || u in out) continue
            out[u] = Guide(u, g.optString("name").take(60).ifBlank { u.substringAfter("://").substringBefore('/') })
            if (out.size >= MAX) break
        }
        return out.values.toList()
    }

    /**
     * The shared key of a channel's guide id: the first 16 hex of SHA-256 of the family's folder + the id (the name never
     * leaves the TV; R6, review 28 Nov: salted, so a dictionary of public guide ids cannot read it back). The salt comes
     * from the TV's own code every time (main's review: no hidden state); null without a family code.
     */
    fun keyOf(c: Context, guideId: String): String? = LibraryCode.saved(c)?.let { keyOf(LibraryCode.folderOf(it), guideId) }

    /** The same key from a given salt (the family's folder). Plain; unit tested. */
    fun keyOf(salt: String, guideId: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest((salt + "|" + guideId).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(16)

    /** The signed list's shared fixes: well-formed keys, public addresses, the newest first (as the keeper sends). */
    fun parseFixes(text: String): List<Fix> {
        val a = JSONObject(text).optJSONArray("fixes") ?: return emptyList()
        val out = LinkedHashMap<String, Fix>()
        val hex = Regex("^[0-9a-f]{16}$")
        for (i in 0 until a.length()) {
            val f = a.optJSONObject(i) ?: continue
            val k = f.optString("k")
            if (!hex.matches(k) || k in out) continue
            if (f.optBoolean("none")) { out[k] = Fix(k, null, null); continue }
            val u = f.optString("url"); val id = f.optString("id")
            if (!isPublic(u) || id.isBlank() || id.length > 200) continue
            out[k] = Fix(k, u, id)
            if (out.size >= MAX_FIXES) break
        }
        return out.values.toList()
    }

    /**
     * A public guide address: http(s) with a host, no username or password, no login or key in the query and not a
     * provider's xmltv.php (tied to its account). The keeper checks the same (guides.js publicAddress).
     */
    fun isPublic(u: String): Boolean {
        if (u.length > 400) return false
        val url = runCatching { java.net.URL(u) }.getOrNull() ?: return false
        if (url.protocol != "http" && url.protocol != "https") return false
        if (url.host.isNullOrBlank()) return false
        // One rule for a login in an address, the TV guide's own (main, at the merge of 27 Nov).
        if (GuideSources.hasLogin(u)) return false
        // Review 28 Nov: more shapes of a login: a provider's own pages, short login names, a secret-looking path part.
        val path = url.path.orEmpty()
        if (Regex("(xmltv|get|panel_api|player_api)\\.php", RegexOption.IGNORE_CASE).containsMatchIn(path)) return false
        if (Regex("(^|&)(u|p|pw|sig|signature|access_token|hash|code|session)=", RegexOption.IGNORE_CASE).containsMatchIn(url.query.orEmpty())) return false
        return path.split('/').none { it.length >= 20 && it.any(Char::isDigit) && it.any(Char::isLetter) && !it.contains('.') }
    }

    /** True when [u] carries this TV's playlist account (its server, username or password): it never leaves the TV. */
    private fun leaksAccount(c: Context, u: String): Boolean {
        val a = runCatching { Session.api(c)?.account }.getOrNull() ?: return false
        val host = runCatching { java.net.URL(a.base).host }.getOrNull()
        val h = runCatching { java.net.URL(u).host }.getOrNull()
        if (!host.isNullOrBlank() && host.equals(h, ignoreCase = true)) return true
        return listOf(a.username, a.password).any { it.length >= 3 && u.contains(it) }
    }
}
