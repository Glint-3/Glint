package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import com.osama.xtreamtv.TitlePlan.Button.*
import com.osama.xtreamtv.TitlePlan.RowKind.*

/** The title page's shape (approved 2026-11-18). */
class TitlePlanTest {

    @Test fun seriesRowsInOrder() {
        val f = TitlePlan.Facts(isSeries = true, hasTrailer = true, videos = 6, people = 8, moreLikeThis = 12, hasEpisodes = true)
        assertEquals(listOf(EPISODES, TRAILERS, CAST, MORE_LIKE_THIS), TitlePlan.rows(f))
        assertEquals(listOf(MAIN, TRAILER, MY_LIST, MORE), TitlePlan.buttons(f))
    }

    @Test fun movieRowsInOrderWithCollection() {
        val f = TitlePlan.Facts(isSeries = false, hasTrailer = true, videos = 5, people = 9, collection = 3, moreLikeThis = 10)
        assertEquals(listOf(TRAILERS, CAST, COLLECTION, MORE_LIKE_THIS), TitlePlan.rows(f))
        assertEquals("Trailers & extras" to "5 videos", TitlePlan.rowTitle(TRAILERS, 5))
    }

    @Test fun emptyRowsAreHidden() {
        // An Arabic title TMDB knows little about: no videos, no people, a film alone.
        val f = TitlePlan.Facts(isSeries = false, collection = 1, moreLikeThis = 4)
        assertEquals(listOf(MORE_LIKE_THIS), TitlePlan.rows(f))
        assertEquals(listOf(MAIN, MY_LIST, MORE), TitlePlan.buttons(f)) // no Trailer button without a trailer
    }

    @Test fun surpriseAddsAnotherOneBesidePlay() {
        val f = TitlePlan.Facts(isSeries = false, fromSurprise = true, hasTrailer = true)
        assertEquals(listOf(MAIN, ANOTHER_ONE, TRAILER, MY_LIST, MORE), TitlePlan.buttons(f))
    }

    @Test fun notInPlaylist() {
        val f = TitlePlan.Facts(isSeries = true, inPlaylist = false, hasTrailer = true, videos = 3, people = 6, moreLikeThis = 9, hasEpisodes = true)
        assertEquals(listOf(TRAILER, WATCH_FOR_IT), TitlePlan.buttons(f))
        assertEquals(TRAILER, TitlePlan.royal(f))
        assertEquals(listOf(TRAILERS, CAST, SIMILAR_IN_PLAYLIST), TitlePlan.rows(f))
        // No trailer: Watch for it is the main button.
        assertEquals(WATCH_FOR_IT, TitlePlan.royal(TitlePlan.Facts(isSeries = false, inPlaylist = false)))
    }

    @Test fun quickChoicesOnlyWhenThereIsAChoice() {
        assertNull(TitlePlan.quickChoices(listOf("1080p · Korean")))
        assertEquals(listOf("4K · English"), TitlePlan.quickChoices(listOf("4K · English", "1080p · Arabic dubbed")))
        assertEquals(listOf("4K · English", "Arabic subtitles"), TitlePlan.quickChoices(listOf("4K · English", "1080p · English"), listOf("Arabic subtitles", "Off")))
    }

    @Test fun moreMenu() {
        assertEquals(listOf("Start over", "Mark watched", "Find this title", "Problem with this title"), TitlePlan.moreMenu(true, false, true))
        assertEquals(listOf("Mark not watched", "Problem with this title"), TitlePlan.moreMenu(false, true, false))
    }
}
