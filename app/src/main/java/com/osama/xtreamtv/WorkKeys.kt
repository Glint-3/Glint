package com.osama.xtreamtv

import android.content.Context

/**
 * Foundations fd4 (approved 2026-11-17): what you have watched belongs to the film or episode, not
 * to one provider copy. Progress and "watched" are saved under the copy's own key ("movie_123",
 * "ep_456") as before, and also under the work's key ("w:tmdb/movie/603", "w:tmdb/show/1399:s2:e6"),
 * so another copy of the same film (another quality, a dubbed one, a second playlist, the provider
 * renumbering its list) finds them too.
 */
object WorkKeys {
    @Volatile private var app: Context? = null

    fun init(context: Context) {
        app = context.applicationContext
        // Once: the keys saved before they carried their playlist ("1005" instead of "<playlist>:1005").
        Thread({
            runCatching {
                val store = episodes() ?: return@runCatching
                if (store.getBoolean("_keyed_by_playlist", false)) return@runCatching
                val old = store.all.keys.filter { ':' !in it && !it.startsWith("_") }
                store.edit().apply { old.forEach { remove(it) } }.putBoolean("_keyed_by_playlist", true).apply()
                if (old.isNotEmpty()) Diag.log("library", "episode keys without their playlist dropped: ${old.size}")
            }
        }, "work-keys-tidy").start()
    }

    private fun episodes() = app?.let { Stores.open(it, "episode_works") }

    /** An episode's place in the store: with its playlist, since two providers number their episodes alike. */
    private fun episodeKey(id: String) = "${app?.let { Prefs.activeIdNow(it) } ?: "legacy"}:$id"

    /** The work key of a copy key, when the copy's work is known. */
    fun of(key: String): String? = runCatching {
        when {
            key.startsWith("movie_") -> Ratings.refOf(ContentType.MOVIE, key.removePrefix("movie_"))?.let { "w:$it" }
            key.startsWith("ep_") -> episodes()?.getString(episodeKey(key.removePrefix("ep_")), null)
            else -> null
        }
    }.getOrNull()

    /** A series' episodes, when its list is read: each episode's work key, remembered. */
    fun rememberEpisodes(seriesId: String, seasons: Map<Int, List<Episode>>) {
        val ref = runCatching { Ratings.refOf(ContentType.SERIES, seriesId) }.getOrNull() ?: return
        val store = episodes() ?: return
        val e = store.edit()
        for ((season, list) in seasons) for (ep in list) {
            val n = ep.number ?: continue
            e.putString(episodeKey(ep.id), "w:$ref:s$season:e$n")
        }
        e.apply()
    }

    /**
     * The work key of a title ("w:tmdb/movie/603"), when its work is known. A live channel's is the
     * channel itself ("c:mbc 1": LIVE-DATA.md row 11), so every quality and backup of one channel
     * shares its favourite and its chosen sound, subtitles and copy.
     */
    fun workOf(item: StreamItem): String? = if (item.type == ContentType.LIVE) channelOf(item.name) else
        runCatching { Ratings.refOf(item.type, item.ratingId ?: item.id) }.getOrNull()?.let { "w:$it" }

    /**
     * "c:" + the channel's key; null for an empty name. The country is left out: one copy alone cannot
     * tell which country an untagged name joins ("AR: MBC 1" and "MBC 1" are one channel: owner,
     * 18 Nov), so "UK: Discovery" and "DE: Discovery" share a favourite here, a rare case, while the
     * Live TV list still shows them as two channels ([Channels.group]).
     */
    fun channelOf(name: String): String? {
        val f = Channels.read(name)
        if (f.key.isBlank()) return null
        return "c:" + f.key
    }

    /** Is [item] a favourite: itself, or another copy of the same work ([Prefs.favoriteIds] holds both kinds of key). */
    fun favourite(set: Set<String>, item: StreamItem): Boolean = item.id in set || workOf(item)?.let { it in set } == true

    /** Is [key] watched, by its own key or by its work's, in a set read once ([Prefs.watchedKeys]). */
    fun watched(set: Set<String>, key: String): Boolean = key in set || of(key)?.let { it in set } == true
}
