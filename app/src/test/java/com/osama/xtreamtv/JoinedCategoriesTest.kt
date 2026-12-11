package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Test

/** The provider's categories as cards: the ones that are one are joined, in the order given (made-up names). */
class JoinedCategoriesTest {

    private fun cats(vararg names: String) = names.mapIndexed { i, n -> Category((i + 1).toString(), n) }

    @Test fun qualityAndLanguageCodesJoin() {
        val joined = CategoryMap.joined(cats("Action HD", "Comedy", "Action 4K", "EN | Comedy", "Drama"), ContentType.MOVIE)
        assertEquals(listOf("1,3", "2,4", "5"), joined.map { it.first })
        assertEquals(listOf("Action", "Comedy", "Drama"), joined.map { it.second })
    }

    @Test fun aCardStandsWhereItsFirstCategoryStood() {
        val joined = CategoryMap.joined(cats("Drama", "Action 4K", "Thriller", "Action HD"), ContentType.MOVIE)
        assertEquals(listOf("1", "2,4", "3"), joined.map { it.first })
    }

    @Test fun dubbedAndSubtitledStayApart() {
        val joined = CategoryMap.joined(cats("تركية مدبلجة", "تركية مترجمة"), ContentType.SERIES)
        assertEquals(2, joined.size)
    }

    @Test fun aNameThatIsOnlyTagsKeepsItsOwnCard() {
        val joined = CategoryMap.joined(cats("4K", "HD", "Action"), ContentType.MOVIE)
        assertEquals(3, joined.size)
        assertEquals(listOf("1", "2", "3"), joined.map { it.first })
        assertEquals("4K", joined[0].second)
    }

    @Test fun oneCategoryAloneKeepsItsId() {
        assertEquals(listOf("7" to "Horror"), CategoryMap.joined(listOf(Category("7", "Horror")), ContentType.MOVIE))
    }
}
