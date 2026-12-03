package com.osama.xtreamtv

/**
 * The title page's shape, as approved on 2026-11-18 (title-page-plan.md), apart from the screen so
 * it is unit tested: which buttons show and in what order, the quick choices line, and which rows
 * stand under the page. An empty row is never shown.
 */
object TitlePlan {

    enum class Button { MAIN, ANOTHER_ONE, TRAILER, MY_LIST, WATCH_FOR_IT, MORE }
    enum class RowKind { EPISODES, TRAILERS, CAST, COLLECTION, MORE_LIKE_THIS, SIMILAR_IN_PLAYLIST }

    class Facts(
        val isSeries: Boolean,
        /** False for a title opened from Trending that the playlist does not have. */
        val inPlaylist: Boolean = true,
        val fromSurprise: Boolean = false,
        val hasTrailer: Boolean = false,
        val videos: Int = 0,
        val people: Int = 0,
        /** Films of the same film series (with this one); fewer than two is no collection. */
        val collection: Int = 0,
        val moreLikeThis: Int = 0,
        val hasEpisodes: Boolean = false,
    )

    /**
     * The buttons, left to right; the highlight opens on the first. In the playlist: the main
     * button (Play / Continue), "Another one" right beside it when Surprise me opened the page,
     * Trailer when there is one, My list, More. Not in the playlist: Trailer is the main (Royal)
     * button when there is one, then Watch for it; nothing to play.
     */
    fun buttons(f: Facts): List<Button> = if (!f.inPlaylist) {
        listOfNotNull(Button.TRAILER.takeIf { f.hasTrailer }, Button.WATCH_FOR_IT)
    } else {
        listOfNotNull(Button.MAIN, Button.ANOTHER_ONE.takeIf { f.fromSurprise }, Button.TRAILER.takeIf { f.hasTrailer }, Button.MY_LIST, Button.MORE)
    }

    /** The Royal (main action) button of the page. */
    fun royal(f: Facts): Button = buttons(f).first()

    /**
     * The rows under the buttons, top to bottom. Series: Episodes, Trailers & extras, Cast & crew,
     * More like this. Movie: Trailers & extras, Cast & crew, Collection, More like this. Not in the
     * playlist: Trailers & extras, Cast & crew, "Similar, in your playlist now".
     */
    fun rows(f: Facts): List<RowKind> = listOfNotNull(
        RowKind.EPISODES.takeIf { f.isSeries && f.inPlaylist && f.hasEpisodes },
        RowKind.TRAILERS.takeIf { f.videos > 0 },
        RowKind.CAST.takeIf { f.people > 0 },
        RowKind.COLLECTION.takeIf { !f.isSeries && f.inPlaylist && f.collection >= 2 },
        (if (f.inPlaylist) RowKind.MORE_LIKE_THIS else RowKind.SIMILAR_IN_PLAYLIST).takeIf { f.moreLikeThis > 0 },
    )

    fun rowTitle(kind: RowKind, count: Int): Pair<String, String?> = when (kind) {
        RowKind.EPISODES -> "Episodes" to null
        RowKind.TRAILERS -> "Trailers & extras" to (if (count == 1) "1 video" else "$count videos")
        RowKind.CAST -> "Cast & crew" to (if (count == 1) "1 person" else "$count people")
        RowKind.COLLECTION -> "Collection" to TextRules.counted(count, "movie") + ", in story order"
        RowKind.MORE_LIKE_THIS -> "More like this" to (if (count == 1) "1 title" else "$count titles")
        RowKind.SIMILAR_IN_PLAYLIST -> "Similar, in your playlist now" to (if (count == 1) "1 title" else "$count titles")
    }

    /**
     * The quiet line under the buttons: only when there is a real choice. [copies]: the labels of the
     * copies in the order they are chosen ("4K · English", "1080p · Arabic dubbed"); the first is
     * the one Play starts. [subtitles]: subtitle choices when the provider says so.
     * Null with one copy and no subtitle choice.
     */
    fun quickChoices(copies: List<String>, subtitles: List<String> = emptyList()): List<String>? {
        val out = ArrayList<String>()
        val distinct = copies.distinct()
        if (distinct.size > 1) out.add(distinct.first())
        if (subtitles.size > 1) out.add(subtitles.first())
        return out.takeIf { it.isNotEmpty() }
    }

    /** The More menu: Start over only when partly watched; Find this title only when scores are known. */
    fun moreMenu(partlyWatched: Boolean, watched: Boolean, canCorrect: Boolean): List<String> = listOfNotNull(
        "Start over".takeIf { partlyWatched },
        if (watched) "Mark not watched" else "Mark watched",
        "Find this title".takeIf { canCorrect },
        "Problem with this title",
    )
}
