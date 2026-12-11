package com.osama.xtreamtv

/**
 * Scores are kept, never lost to a thinner answer (owner, 24 Nov: Interstellar's critics score came and
 * went). MDBList sometimes answers with the IMDb score and leaves the critics score empty; that answer
 * used to replace the saved one, so a known critics score vanished until a later answer brought it
 * back. And each copy of a film kept its own answer, so one version's page showed the critics score
 * and another's did not.
 *
 * - [keep]: a new answer for the same work keeps each score the old one had and the new one lacks.
 * - [best]: what all copies of one work know together (the newest of each score).
 *
 * No Android classes: the unit tests run it on any computer.
 */
object ScoreKeep {

    /** The scores to save: [newImdb] / [newCritics], each falling back to the old one for the same work. */
    fun keep(oldRef: String?, oldImdb: String?, oldCritics: Int?, newRef: String?, newImdb: String?, newCritics: Int?): Pair<String?, Int?> {
        if (oldRef == null || oldRef != newRef) return newImdb to newCritics
        return (newImdb ?: oldImdb) to (newCritics ?: oldCritics)
    }

    /** Scores by work, filled as answers come; a later answer's score wins, a missing one never erases. */
    class Best {
        // Read by the screen while a background thread notes: never a lock.
        private val byRef = java.util.concurrent.ConcurrentHashMap<String, Pair<String?, Int?>>()

        fun note(ref: String?, imdb: String?, critics: Int?) {
            if (ref == null || (imdb == null && critics == null)) return
            change(ref) { now -> (imdb ?: now?.first) to (critics ?: now?.second) }
        }

        /** As [note] for a saved answer that may be older than what is here: it only adds what is missing. */
        fun fill(ref: String?, imdb: String?, critics: Int?) {
            if (ref == null || (imdb == null && critics == null)) return
            change(ref) { now -> (now?.first ?: imdb) to (now?.second ?: critics) }
        }

        /** Tried again when another thread changed it meanwhile (compute() needs Android 7). */
        private inline fun change(ref: String, make: (Pair<String?, Int?>?) -> Pair<String?, Int?>) {
            while (true) {
                val now = byRef[ref]
                val next = make(now)
                if (next == now) return
                if (now == null) { if (byRef.putIfAbsent(ref, next) == null) return } else if (byRef.replace(ref, now, next)) return
            }
        }

        /** [imdb] and [critics] of one copy, completed from the others of the same work. */
        fun complete(ref: String?, imdb: String?, critics: Int?): Pair<String?, Int?> {
            if (ref == null || (imdb != null && critics != null)) return imdb to critics
            val all = byRef[ref] ?: return imdb to critics
            return (imdb ?: all.first) to (critics ?: all.second)
        }
    }
}
