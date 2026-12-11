package com.osama.xtreamtv

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupMergeTest {
    private fun fav(id: String) = JSONObject().put("id", id)
    private fun place(key: String, updated: Long, position: Long) = JSONObject().put("key", key).put("updated", updated).put("position", position)

    @Test fun favouritesAreOnlyAdded() {
        val have = JSONArray(listOf(fav("1"), fav("2")))
        assertEquals(1, BackupMerge.favourites(have, JSONArray(listOf(fav("2"), fav("3"), fav("3")))))
        assertEquals(listOf("1", "2", "3"), (0 until have.length()).map { have.getJSONObject(it).getString("id") })
    }

    @Test fun theNewestPlaceWinsAndNothingIsLost() {
        val have = JSONArray(listOf(place("a", 10, 100), place("b", 50, 200)))
        val (all, taken) = BackupMerge.places(have, JSONArray(listOf(place("a", 20, 900), place("b", 40, 1), place("c", 1, 5))))
        assertEquals(mapOf("a" to 900L, "c" to 5L), taken)
        val by = (0 until all.length()).map { all.getJSONObject(it) }.associate { it.getString("key") to it.getLong("position") }
        assertEquals(mapOf("a" to 900L, "b" to 200L, "c" to 5L), by)
    }

    @Test fun theSameTimeKeepsThisTvs() {
        val (_, taken) = BackupMerge.places(JSONArray(listOf(place("a", 10, 100))), JSONArray(listOf(place("a", 10, 5))))
        assertTrue(taken.isEmpty())
    }
}
