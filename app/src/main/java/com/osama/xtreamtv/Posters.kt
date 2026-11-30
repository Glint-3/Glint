package com.osama.xtreamtv

import android.widget.ImageView
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * One way to put a title's poster in a picture, for every place that is not a row card (the
 * Filter panel, the new-episodes cards): the poster the settings choose (the provider's, or the
 * official one), else the one saved with the scores, else TMDB's (asked once, remembered), else
 * the name card. (The Filter panel showed name cards when the provider's picture server was down,
 * "521", while the rows behind it fell back to TMDB: owner, 2026-11-17.) To become the rule for
 * every picture in the Foundations step (F3, F6).
 */
object Posters {
    fun load(view: ImageView, item: StreamItem, width: Int = 0, height: Int = 0) {
        val name = TitleArt.name(item)
        val tries = TitleArt.posterTries(item)
        fun tmdb() {
            val owner = view.context as? LifecycleOwner ?: return
            owner.lifecycleScope.launch {
                val url = TitleArt.art(view.context, item)?.posterUrl
                if (url != null && !tries.contains(url) && view.getTag(R.id.focus_box) === item) put(view, url, name, width, height) {}
            }
        }
        view.setTag(R.id.focus_box, item)
        fun next(i: Int) {
            if (view.getTag(R.id.focus_box) !== item) return
            val url = tries.getOrNull(i) ?: return tmdb()
            put(view, url, name, width, height) { next(i + 1) }
        }
        if (tries.isEmpty()) { view.setImageDrawable(NamePoster(view.context, name)); tmdb() } else next(0)
    }

    /** Picture servers that keep failing (fd8): skipped for a while, so the next picture is tried at once. */
    @Volatile private var bad: Set<String> = emptySet()
    @Volatile private var badAt = 0L
    private val lastOk = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val quiet = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "picture-health").apply { priority = Thread.MIN_PRIORITY } }

    private fun host(url: String) = runCatching { java.net.URI(url).host }.getOrNull()

    private fun skip(url: String): Boolean {
        val now = System.currentTimeMillis()
        if (now - badAt > 60_000) { badAt = now; quiet.execute { bad = runCatching { Ratings.db.badHosts() }.getOrDefault(emptySet()) } }
        return host(url)?.let { it in bad } == true
    }

    private fun note(url: String, ok: Boolean) {
        val h = host(url) ?: return
        if (h.endsWith("tmdb.org")) return
        // A success is written once a minute per server at most: posters load by the hundred.
        val now = System.currentTimeMillis()
        if (ok && now - (lastOk[h] ?: 0L) < 60_000) return
        if (ok) lastOk[h] = now
        quiet.execute { runCatching { if (ok) Ratings.db.pictureOk(h) else Ratings.db.pictureFailed(h) } }
    }

    private fun put(view: ImageView, url: String, name: String, width: Int, height: Int, failed: () -> Unit) {
        if (skip(url)) { failed(); return }
        val request = coil.request.ImageRequest.Builder(view.context).data(url).crossfade(120)
            .error(NamePoster(view.context, name))
            .apply { if (width > 0 && height > 0) size(width, height) }
            .listener(onSuccess = { _, _ -> note(url, true) }, onError = { _, _ -> note(url, false); failed() })
            .target(view).build()
        coil.Coil.imageLoader(view.context).enqueue(request)
    }
}
