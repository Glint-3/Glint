package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The title page's small rules of 20-21 Nov: episode names, language tags, awards, characters. */
class TitleRulesTest {

    @Test fun `a file name is not an episode's name`() {
        assertNull(EpisodeRow.realName("|FR| Game of Thrones s01e01"))
        assertNull(EpisodeRow.realName("Show.S02E05.720p"))
        assertNull(EpisodeRow.realName("Episode 5"))
        assertEquals("Winter Is Coming", EpisodeRow.realName("Winter Is Coming"))
    }

    @Test fun `a language tag in front of an episode's name`() {
        assertEquals("French", EpisodeRow.languageTag("|FR| Game of Thrones s01e01"))
        assertEquals("English", EpisodeRow.languageTag("[EN] Show s01e01"))
        assertEquals("Arabic", EpisodeRow.languageTag("AR - Show s01e01"))
        assertNull(EpisodeRow.languageTag("France s01e01"))
        assertNull(EpisodeRow.languageTag("It Happened One Night"))
        assertNull(EpisodeRow.languageTag("Winter Is Coming"))
    }

    @Test fun `awards in one style`() {
        assertEquals("Won 1 Oscar  \u00b7  Visual Effects", TitleRows.awardsLine("Won: Best Achievement in Visual Effects (Oscars, 2015)"))
        assertEquals("Won 1 Golden Globe  \u00b7  Drama Series", TitleRows.awardsLine("Won: Best Television Series - Drama (Golden Globes, 2014)"))
        assertEquals("Won 1 BAFTA", TitleRows.awardsLine("Won: BAFTA, 2013"))
        assertEquals("Won 3 Oscars", TitleRows.awardsLine("Won 3 Oscars. Another 12 wins"))
        assertNull(TitleRows.awardsLine("Nominated: Outstanding Single-Camera Picture"))
        assertNull(TitleRows.awardsLine(null))
        // The award pill (2 Dec).
        assertEquals("Oscar  \u00b7  Best Visual Effects", TitleRows.awardPill("Won: Best Achievement in Visual Effects (Oscars, 2015)"))
        assertEquals("Golden Globe  \u00b7  Best Drama Series", TitleRows.awardPill("Won: Best Television Series - Drama (Golden Globes, 2014)"))
        assertEquals("BAFTA winner", TitleRows.awardPill("Won: BAFTA, 2013"))
        assertEquals("Winner of 3 Oscars", TitleRows.awardPill("Won 3 Oscars. Another 12 wins"))
        assertNull(TitleRows.awardPill("Nominated: Outstanding Single-Camera Picture"))
    }

    @Test fun `a character said short`() {
        assertEquals("Tyrion Lannister", TitleRows.characterShort("Tyrion 'The Halfman' Lannister"))
        assertEquals("Jaime Lannister (voice)", TitleRows.characterShort("Jaime Lannister (voice) / Soldier"))
        assertEquals("", TitleRows.characterShort(null))
    }

    @Test fun `one card per episode and five at a time`() {
        val eps = (1..12).map { EpisodeRow.In(it, "Name $it", null, 50, false, 0, false) }
        val row = EpisodeRow.build(eps)
        assertEquals(12, row.outCount)
        assertEquals("Episodes 6 \u2013 10 of 12", row.counter(1))
        assertEquals(3, row.sets)
    }

    @Test fun `a person's awards counted by family`() {
        assertEquals("Won 2 Oscars  \u00b7  1 Golden Globe", PersonAwards.line(listOf(
            "Academy Award for Best Actor", "Academy Award for Best Supporting Actor", "Golden Globe Award for Best Actor \u2013 Motion Picture Drama", "Saturn Award")))
        assertEquals("Won 1 Emmy  \u00b7  2 BAFTAs", PersonAwards.line(listOf("Primetime Emmy Award for Outstanding Lead Actor", "BAFTA Award for Best Film", "British Academy Television Award")))
        assertNull(PersonAwards.line(listOf("Saturn Award", "Academy Award nominations")))
        assertEquals("BAFTA", PersonAwards.family("British Academy Film Award for Best Direction"))
    }

    @Test fun `award ids and names read from Wikidata's answers`() {
        val entity = """{"entities":{"Q1":{"claims":{"P166":[{"mainsnak":{"datavalue":{"value":{"id":"Q103916"}}}},{"mainsnak":{"datavalue":{"value":{"id":"Q103916"}}}},{"mainsnak":{}}]}}}}"""
        assertEquals(listOf("Q103916", "Q103916"), PersonAwards.awardIds(entity, "Q1"))
        val names = """{"entities":{"Q103916":{"labels":{"en":{"value":"Academy Award for Best Actor"}}}}}"""
        assertEquals(mapOf("Q103916" to "Academy Award for Best Actor"), PersonAwards.labels(names))
    }

    @Test fun `a collection's film found by name and year, never a remake`() {
        assertEquals("the lord of the rings the two towers", TitleRows.plainName("The Lord of the Rings: The Two Towers"))
        assertEquals("", TitleRows.plainName("\u0633\u064a\u062f \u0627\u0644\u062e\u0648\u0627\u062a\u0645"))
        assertEquals(1, TitleRows.nameMatch(listOf(1978, 2002), 2002))
        assertEquals(0, TitleRows.nameMatch(listOf(2003), 2002))
        assertEquals(-1, TitleRows.nameMatch(listOf(1978), 2002))
        assertEquals(0, TitleRows.nameMatch(listOf(null, null), 2002))
        assertEquals(-1, TitleRows.nameMatch(listOf(null, 1978), 2002))
        assertEquals(-1, TitleRows.nameMatch(emptyList(), 2002))
    }

    @Test fun `the card after the playlist's last episode`() {
        val day = 86_400_000L
        val now = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse("2026-11-21")!!.time + 12 * 3_600_000L
        val tmdb = listOf(8 to "2026-11-06", 9 to "2026-11-13", 10 to "2026-11-27", 11 to "2026-12-04")
        // Out, not in the playlist yet.
        EpisodeRow.nextCard(8, tmdb, now)!!.let { assertEquals(9, it.number); assertEquals("Not in playlist yet", it.line); assertEquals(0L, it.airAt) }
        // Still to come: its day, one card only (the nearest).
        EpisodeRow.nextCard(9, tmdb, now)!!.let { assertEquals(10, it.number); assertEquals("Fri 27 Nov", it.line); assertEquals(true, it.airAt > now) }
        assertNull(EpisodeRow.nextCard(11, tmdb, now))
        assertEquals("Coming", EpisodeRow.nextCard(11, tmdb + (12 to null), now)!!.line)
        // The chip agrees with the card.
        val air = EpisodeRow.nextCard(9, tmdb, now)!!.airAt
        assertEquals("New episode Friday", EpisodeRow.statusLine(air, now))
        assertEquals("New episode 27 Nov", EpisodeRow.statusLine(air, now - 10 * day))
        assertNull(EpisodeRow.statusLine(0L, now))
        assertNull(EpisodeRow.statusLine(air, air + 2 * day))
    }

    @Test fun `running times say whole hours plainly`() {
        // TV 4 Dec: "2h 0m" on Street Fighter.
        assertEquals("2h", lengthText(120))
        assertEquals("1h 45m", lengthText(105))
        assertEquals("52m", lengthText(52))
        assertEquals("2 h", lengthText(120, long = true))
        assertEquals("1 h 5 min", lengthText(65, long = true))
        assertNull(lengthText(0))
        // The time left read back from a card's line, whole hours too.
        assertEquals(120, ContinueCard.minutesLeft("2 h left"))
        assertEquals(64, ContinueCard.minutesLeft("1 h 4 min left"))
    }

    @Test fun `a season the playlist does not have yet`() {
        // TV 4 Dec, Dexter: Resurrection: season 2 five episodes in, the playlist with season 1 only.
        assertEquals("Season 2 on now  ·  not in your playlist yet", EpisodeRow.notHereYet(2, 6, "New episode Sunday"))
        assertEquals("Season 2 starts Sunday  ·  not in your playlist yet", EpisodeRow.notHereYet(2, 1, "New episode Sunday"))
        assertEquals("Season 2 on now  ·  not in your playlist yet", EpisodeRow.notHereYet(2, 1, null))
    }

    @Test fun `an episode's number with its name`() {
        assertEquals("9  \u00b7  Nervous Breakdown", EpisodeRow.numbered(9, "Nervous Breakdown"))
        assertEquals("Episode 9", EpisodeRow.numbered(9, "Episode 9"))
    }
}
