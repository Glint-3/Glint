package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Glint person page's data and rules (tp-person.png): made-up TMDB answers, no device. */
class PersonPageTest {

    private val body = """
        {"id":31,"name":"Ana Actor","profile_path":"/ana.jpg","known_for_department":"Acting",
         "birthday":"1956-07-09","deathday":null,"place_of_birth":"Concord, California, USA",
         "biography":"Ana Actor is an American actor and film-maker. She won two big prizes in a row. She also produced a war series.\n\nA second paragraph.",
         "combined_credits":{
           "cast":[
             {"media_type":"movie","id":13,"title":"Bench Story","release_date":"1994-07-06","character":"Forrest","vote_count":27000,"backdrop_path":"/bench.jpg"},
             {"media_type":"movie","id":497,"title":"The Long Mile","release_date":"1999-12-10","character":"Paul Edgecomb / Old Paul","vote_count":17000,"backdrop_path":null},
             {"media_type":"tv","id":900,"name":"Late Talk","first_air_date":"2000-01-01","character":"Self","vote_count":500},
             {"media_type":"tv","id":901,"name":"Evening News","first_air_date":"2000-01-01","character":"Guest","vote_count":800,"genre_ids":[10763]},
             {"media_type":"movie","id":555,"title":"Small One","release_date":"2010-01-01","character":"","vote_count":10}
           ],
           "crew":[
             {"media_type":"tv","id":4613,"name":"Band Series","first_air_date":"2001-09-09","job":"Executive Producer","vote_count":3000,"backdrop_path":"/band.jpg"},
             {"media_type":"tv","id":4613,"name":"Band Series","first_air_date":"2001-09-09","job":"Director","vote_count":3000,"backdrop_path":"/band.jpg"},
             {"media_type":"movie","id":13,"title":"Bench Story","release_date":"1994-07-06","job":"Producer","vote_count":27000},
             {"media_type":"movie","id":777,"title":"Their Own Film","release_date":"2016-01-01","job":"Producer","vote_count":900},
             {"media_type":"movie","id":778,"title":"Catering Job","release_date":"2016-01-01","job":"Caterer","vote_count":50}
           ]}}
    """.trimIndent()

    private fun person() = PersonPage.parse(body, now = 1000L)!!

    @Test
    fun readsOneCreditPerTitle() {
        val p = person()
        assertEquals("31", p.id)
        assertEquals("Ana Actor", p.name)
        assertEquals("/ana.jpg", p.photo)
        val refs = p.credits.map { it.ref }
        // Talk shows ("Self") and news are not their titles; a caterer's job is not shown.
        assertFalse("tmdb/show/900" in refs)
        assertFalse("tmdb/show/901" in refs)
        assertFalse("tmdb/movie/778" in refs)
        assertEquals(refs.distinct(), refs)
        // Acting wins over a job on the same title; the part before " / " only.
        val bench = p.credits.first { it.ref == "tmdb/movie/13" }
        assertTrue(bench.acting)
        assertEquals("Forrest", bench.part)
        assertEquals("Paul Edgecomb", p.credits.first { it.ref == "tmdb/movie/497" }.part)
        // Of two jobs on one title, the more important one.
        val band = p.credits.first { it.ref == "tmdb/show/4613" }
        assertEquals("Director", band.part)
        assertTrue(band.isSeries)
        assertEquals(2001, band.year)
    }

    @Test
    fun keptFormComesBackTheSame() {
        val p = person()
        val back = PersonPage.fromJson(PersonPage.toJson(p))!!
        assertEquals(p.name, back.name)
        assertEquals(p.bio, back.bio)
        assertEquals(p.place, back.place)
        assertEquals(p.at, back.at)
        assertEquals(p.credits.map { listOf(it.ref, it.title, it.year, it.part, it.acting, it.votes, it.backdrop) },
            back.credits.map { listOf(it.ref, it.title, it.year, it.part, it.acting, it.votes, it.backdrop) })
        assertNull(PersonPage.fromJson("not json"))
    }

    @Test
    fun freshForAMonth() {
        // A page kept before the Wikidata id was asked for is asked once more, whatever its age.
        assertFalse(PersonPage.fresh(person(), 1000L + 29L * 86_400_000L))
        val p = PersonPage.fromJson(org.json.JSONObject(PersonPage.toJson(person())).put("wd", "Q1").toString())!!
        assertTrue(PersonPage.fresh(p, 1000L + 29L * 86_400_000L))
        assertFalse(PersonPage.fresh(p, 1000L + 31L * 86_400_000L))
    }

    @Test
    fun worksForTheLibrary() {
        val w = PersonPage.works(person()).toMap()
        assertEquals(RatingsDb.Detail.ACTOR, w["tmdb/movie/13"])
        assertEquals(RatingsDb.Detail.DIRECTOR, w["tmdb/show/4613"])
        assertNull(w["tmdb/movie/777"]) // A producer is not in the cast-and-director list.
    }

    @Test
    fun knownForLine() {
        // Known for acting, and produced twice or more.
        val p = person()
        assertEquals("Actor", PersonPage.knownFor(p).substringBefore(" ·"))
        val twoProduced = PersonPage.parse(body.replace("\"job\":\"Caterer\"", "\"job\":\"Producer\""), 0L)!!
        assertEquals("Actor · Producer", PersonPage.knownFor(twoProduced))
        val noDepartment = PersonPage.parse(body.replace("\"known_for_department\":\"Acting\",", ""), 0L)!!
        assertEquals("Actor", PersonPage.knownFor(noDepartment).substringBefore(" ·"))
    }

    @Test
    fun bornAndDied() {
        assertEquals("Born 9 July 1956, Concord, California", PersonPage.born(person()))
        assertEquals("9 July 1956", PersonPage.date("1956-07-09"))
        assertEquals("July 1956", PersonPage.date("1956-07"))
        assertEquals("1956", PersonPage.date("1956"))
        assertNull(PersonPage.date("unknown"))
        assertEquals("Cairo, Egypt", PersonPage.place("Cairo, Egypt"))
        assertNull(PersonPage.died(person()))
        val gone = PersonPage.parse(body.replace("\"deathday\":null", "\"deathday\":\"2020-05-02\""), 0L)!!
        assertEquals("Died 2 May 2020", PersonPage.died(gone))
        val unknown = PersonPage.parse(body.replace("\"birthday\":\"1956-07-09\"", "\"birthday\":null").replace("\"place_of_birth\":\"Concord, California, USA\"", "\"place_of_birth\":null"), 0L)!!
        assertNull(PersonPage.born(unknown))
    }

    @Test
    fun shortBioFitsTwoLines() {
        val bio = PersonPage.shortBio(person().bio)!!
        assertTrue(bio.startsWith("Ana Actor is an American actor and film-maker."))
        assertFalse("second paragraph" in bio)
        assertTrue(bio.length <= 230)
        // A first sentence longer than the room is cut at a word, with "…".
        val long = PersonPage.shortBio("word ".repeat(100).trim() + ".", max = 50)!!
        assertTrue(long.endsWith("…"))
        assertTrue(long.length <= 51)
        assertFalse(long.contains("wor…"))
        assertNull(PersonPage.shortBio("  "))
        assertNull(PersonPage.shortBio(null))
        // Only whole sentences after the first.
        assertEquals("One. Two.", PersonPage.shortBio("One. Two. " + "Three is a long sentence that will not fit at all here.", max = 20))
    }

    @Test
    fun tabsOnlyForTheKindsTheyHave() {
        val both = PersonPage.tabs(2, 1)
        assertEquals(listOf("All", "Movies", "Series"), both.map { it.label })
        assertEquals(listOf(3, 2, 1), both.map { it.count })
        assertEquals(listOf<Boolean?>(null, false, true), both.map { it.series })
        assertEquals(listOf("Movies"), PersonPage.tabs(4, 0).map { it.label })
        assertEquals(listOf("Series"), PersonPage.tabs(0, 2).map { it.label })
        assertTrue(PersonPage.tabs(0, 0).isEmpty())
    }

    @Test
    fun onlyTitlesInThePlaylistBestKnownFirst() {
        val have = setOf("tmdb/show/4613", "tmdb/movie/497", "tmdb/movie/13", "tmdb/movie/99999")
        val list = PersonPage.inPlaylist(person(), have)
        assertEquals(listOf("tmdb/movie/13", "tmdb/movie/497", "tmdb/show/4613"), list.map { it.ref })
        assertEquals(listOf("Forrest", "Paul Edgecomb", "Director"), list.map { PersonPage.cardLine(it) })
    }

    @Test
    fun linesOfThePage() {
        assertEquals("1 title in your playlist", PersonPage.countLine(1))
        assertEquals("3 titles in your playlist", PersonPage.countLine(3))
        assertEquals("Bench Story  ›  Cast & crew", PersonPage.trail("Bench Story"))
        assertEquals("People", PersonPage.trail(null))
        assertEquals("/bench.jpg", PersonPage.bestKnownBackdrop(person()))
    }

    @Test
    fun picksThePersonOnTheCard() {
        val search = """{"results":[
            {"id":1,"name":"Sam Same","profile_path":"/famous.jpg"},
            {"id":2,"name":"Sam Same","profile_path":"/other.jpg"},
            {"id":3,"name":"Someone Else","profile_path":"/x.jpg"}]}"""
        // The same photo as the card wins; else the best known with the name.
        assertEquals("2", PersonPage.pickPerson(search, "Sam Same", "https://image.tmdb.org/t/p/w185/other.jpg"))
        assertEquals("1", PersonPage.pickPerson(search, "Sam Same", null))
        assertEquals("1", PersonPage.pickPerson(search, "SAM SAME", "/unknown.jpg"))
        assertNull(PersonPage.pickPerson(search, "Nobody", null))
        assertNull(PersonPage.pickPerson("oops", "Sam Same", null))
        assertNotNull(PersonPage.pickPerson(search, "Someone Else", null))
    }

    @Test
    fun selfIsNotAPart() {
        assertTrue(PersonPage.isSelf("Self"))
        assertTrue(PersonPage.isSelf("Himself - Host"))
        assertTrue(PersonPage.isSelf("Self (archive footage)"))
        assertFalse(PersonPage.isSelf("Selfridge"))
        assertFalse(PersonPage.isSelf(null))
        assertNull(PersonPage.parse("{}", 0L))
    }
}
