package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The title page's data (step 4 foundations): made-up TMDB answers, no device. */
class TitleExtrasTest {

    private val series = """
        {"status":"Returning Series","created_by":[{"name":"Ana Creator"}],
         "next_episode_to_air":{"season_number":3,"episode_number":11,"name":"The Bridge","air_date":"2026-11-22"},
         "seasons":[{"season_number":0,"episode_count":2,"air_date":"2024-01-01","name":"Specials"},
                    {"season_number":1,"episode_count":8,"air_date":"2024-03-01"},
                    {"season_number":2,"episode_count":10,"air_date":"2025-03-01"},
                    {"season_number":3,"episode_count":12,"air_date":"2026-09-01"}],
         "credits":{"crew":[{"job":"Director","name":"Dee Rector"},{"job":"Writer","name":"Not Me"}]},
         "videos":{"results":[
            {"site":"YouTube","key":"clip1","type":"Clip","official":true,"iso_639_1":"en","name":"A clip"},
            {"site":"Vimeo","key":"vim","type":"Trailer","official":true,"iso_639_1":"en","name":"Elsewhere"},
            {"site":"YouTube","key":"teaser","type":"Teaser","official":true,"iso_639_1":"en","name":"Teaser"},
            {"site":"YouTube","key":"trTr","type":"Trailer","official":true,"iso_639_1":"tr","name":"Fragman"},
            {"site":"YouTube","key":"trEn","type":"Trailer","official":false,"iso_639_1":"en","name":"Trailer"},
            {"site":"YouTube","key":"trEnOff","type":"Trailer","official":true,"iso_639_1":"en","name":"Official Trailer"},
            {"site":"YouTube","key":"bts","type":"Behind the Scenes","official":true,"iso_639_1":"en","name":"Making of"}]}}
    """.trimIndent()

    @Test
    fun seriesAnswer() {
        val x = TitleExtras.parse(series, isSeries = true, langs = listOf("en"), now = 1000L)
        assertEquals("Returning Series", x.status)
        assertEquals(listOf("Ana Creator", "Dee Rector"), x.directors)
        assertEquals(listOf(1, 2, 3), x.seasons.map { it.number }) // Specials left out
        assertEquals(2025, x.seasons[1].airYear)
        assertEquals(11, x.next?.episode)
        // Trailers first (English official, English, then the Turkish one), then teaser, behind the scenes, clip; Vimeo left out.
        assertEquals(listOf("trEnOff", "trEn", "trTr", "teaser", "bts", "clip1"), x.videos.map { it.key })
    }

    @Test
    fun turkishTitleWantsTurkishTrailerFirst() {
        val x = TitleExtras.parse(series, isSeries = true, langs = listOf("tr", "en"), now = 1000L)
        assertEquals("trTr", x.videos.first().key)
    }

    @Test
    fun statusChip() {
        val x = TitleExtras.parse(series, isSeries = true, langs = listOf("en"), now = 1000L)
        assertEquals("New episode Sunday", x.statusChip(LocalDate.parse("2026-11-18")))
        assertEquals("New episode today", x.statusChip(LocalDate.parse("2026-11-22")))
        assertEquals("New episode Sun 22 Nov", x.statusChip(LocalDate.parse("2026-11-10")))
        // After the date with no newer answer: just "Returning".
        assertEquals("Returning", x.statusChip(LocalDate.parse("2026-11-30")))
    }

    @Test
    fun movieAnswerHasNoSeriesFacts() {
        val x = TitleExtras.parse(series, isSeries = false, langs = listOf("en"), now = 1000L)
        assertNull(x.status); assertNull(x.next); assertTrue(x.seasons.isEmpty())
        assertEquals(listOf("Dee Rector"), x.directors)
    }

    @Test
    fun keptAndReadBack() {
        val x = TitleExtras.parse(series, isSeries = true, langs = listOf("en"), now = 1000L)
        val back = TitleExtras.fromJson(TitleExtras.toJson(x))!!
        assertEquals(x.videos.map { it.key to it.kind }, back.videos.map { it.key to it.kind })
        assertEquals(x.directors, back.directors)
        assertEquals(x.status, back.status)
        assertEquals(x.next?.airDate, back.next?.airDate)
        assertEquals(x.seasons.map { it.number to it.episodes }, back.seasons.map { it.number to it.episodes })
    }

    @Test
    fun seasonCutDownKeepsWhatThePageUses() {
        val body = """{"episodes":[
            {"episode_number":1,"name":"Pilot","overview":"It starts.","still_path":"/a.jpg","air_date":"2024-03-01","runtime":48,"guest_stars":[{"name":"x"}]},
            {"episode_number":2,"name":"","overview":"","still_path":null,"air_date":"","runtime":0}]}"""
        val eps = TitleExtras.parseSeason(TitleExtras.compactSeason(body), 1)
        assertEquals(2, eps.size)
        assertEquals("/a.jpg", eps[0].still); assertEquals("Pilot", eps[0].name); assertEquals(48, eps[0].minutes)
        assertNull(eps[1].still); assertNull(eps[1].name)
    }

    @Test
    fun freshness() {
        val running = TitleExtras.parse(series, isSeries = true, langs = listOf("en"), now = 0L)
        assertTrue(TitleExtras.fresh(running, 23L * 3600_000))
        assertTrue(!TitleExtras.fresh(running, 25L * 3600_000))
        val movie = TitleExtras.parse(series, isSeries = false, langs = listOf("en"), now = 0L)
        assertTrue(TitleExtras.fresh(movie, 13L * 24 * 3600_000))
    }
}
