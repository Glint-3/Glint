package com.osama.xtreamtv

import org.json.JSONArray
import org.json.JSONObject

/** How a backup's lists join this TV's (Backup.merge): only adds, and the newest place in a title wins. */
internal object BackupMerge {
    /** The backup's favourites this TV lacks are added to [have]; returns how many. */
    fun favourites(have: JSONArray, incoming: JSONArray): Int {
        val ids = (0 until have.length()).mapNotNull { have.optJSONObject(it)?.optString("id") }.toHashSet()
        var added = 0
        for (i in 0 until incoming.length()) {
            val o = incoming.optJSONObject(i) ?: continue
            if (ids.add(o.optString("id"))) { have.put(o); added++ }
        }
        return added
    }

    /** Continue watching of both, and the places taken from the backup (it was newer, or this TV had none). */
    fun places(have: JSONArray, incoming: JSONArray): Pair<JSONArray, Map<String, Long>> {
        val byKey = LinkedHashMap<String, JSONObject>()
        for (i in 0 until have.length()) have.optJSONObject(i)?.let { byKey[it.optString("key")] = it }
        val taken = LinkedHashMap<String, Long>()
        for (i in 0 until incoming.length()) {
            val o = incoming.optJSONObject(i) ?: continue
            val k = o.optString("key")
            val mine = byKey[k]
            if (mine == null || o.optLong("updated") > mine.optLong("updated")) {
                byKey[k] = o
                taken[k] = o.optLong("position")
            }
        }
        return JSONArray(byKey.values.toList()) to taken
    }
}
