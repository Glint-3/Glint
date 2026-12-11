package com.osama.xtreamtv

import android.content.Context

/**
 * A playlist's copies as the rules see them ([CopyChoice.Copy]): what a copy's name and category
 * say (hints) and what its file said (facts). One place for the title page and the player (copies
 * plan, step 6: the title page built this itself and the player had its own, older idea of a copy).
 */
object ChoiceSource {
    private val VOST = Regex("(?i)(?<![a-z])vost(fr)?(?![a-z])")

    /** How far a copy's own year may be from its work's before its details are doubted (rule 12 of [CopyChoice]). */
    const val YEARS_APART = 3

    /** The work's year from the library, once per set of copies (the panel asks many times). */
    private val workYears = java.util.WeakHashMap<Versions.CopySet, Int>()

    private fun yearOf(text: String?): Int = text?.let { Regex("(19|20)\\d{2}").find(it)?.value?.toIntOrNull() } ?: 0

    fun workYear(set: Versions.CopySet): Int = synchronized(workYears) {
        workYears.getOrPut(set) {
            set.copies.firstNotNullOfOrNull { c ->
                runCatching { Ratings.db.saved(Ratings.keyOf(c.item.type, c.item.ratingId ?: c.item.id)) }.getOrNull()?.year?.takeIf { it > 0 }
            } ?: 0
        }
    }

    /** True when this copy's own year, as the provider gives it, is far from its work's: its details are not believed. */
    fun doubtful(c: Versions.Copy, set: Versions.CopySet): Boolean {
        if (set.copies.size < 2) return false
        val own = yearOf(c.item.year)
        val work = workYear(set)
        return own > 0 && work > 0 && kotlin.math.abs(own - work) >= YEARS_APART
    }

    /** A copy of this playlist, for [CopyHealth]. */
    fun healthKey(context: Context, type: ContentType, id: String) = "${Prefs(context).activeId ?: "legacy"}:${type.name}:$id"

    /** The work's own language: the library's, else what an original copy's file says. */
    fun own(context: Context, set: Versions.CopySet): String? = set.original ?: set.copies.firstNotNullOfOrNull { o ->
        if (o.lang == Versions.Lang.ORIGINAL) CopyTracks.known(context, o.item)?.audio?.singleOrNull() else null
    }

    /** What a copy's file says it is heard in, where the rules believe it ([CopyChoice.sounds]); nothing where they take its name's word. */
    fun believedAudio(context: Context, c: Versions.Copy, set: Versions.CopySet): List<String> {
        val cc = copy(context, c, set)
        val file = cc.fileSounds.orEmpty()
        return if (file.isNotEmpty() && CopyChoice.sounds(cc, own(context, set)) == file) file else emptyList()
    }

    /** [live]: what the player has in front of it for this copy now; it beats what was kept before. */
    fun copy(context: Context, c: Versions.Copy, set: Versions.CopySet, live: CopyTracks.Tracks? = null): CopyChoice.Copy {
        val own = own(context, set)
        val known = live ?: CopyTracks.known(context, c.item)
        val cam = c.height == 1
        val doubtful = doubtful(c, set)
        return CopyChoice.Copy(
            id = c.item.id,
            // A doubtful copy's name and category are not believed (rule 12): only what its file says counts.
            hintSounds = if (doubtful) emptyList() else when {
                c.lang == Versions.Lang.DUBBED -> listOf(c.dubIn ?: "Arabic")
                c.lang == Versions.Lang.MULTI -> listOfNotNull(own, c.dubIn)
                else -> emptyList()
            },
            // "VOSTFR" / "VOST": the original sound with French subtitles (22 Nov catalogue: read as Arabic).
            hintSubs = if (doubtful || c.lang != Versions.Lang.SUBTITLED) emptyList() else if (VOST.containsMatchIn(c.item.name)) listOf("French") else listOf("Arabic"),
            hintHeight = if (cam) 0 else Versions.height(c, set.learned),
            fileSounds = known?.audio?.distinct()?.takeIf { live == null || it.isNotEmpty() },
            // Details never name subtitles: not known, until the file is read.
            fileSubs = known?.takeIf { !it.fromDetails }?.subtitles?.distinct(),
            fileHeight = if (cam) 0 else known?.height ?: 0,
            cam = cam,
            edition = Versions.edition(c.item) ?: "Standard",
            failed = CopyHealth.isFailed(healthKey(context, c.item.type, c.item.id)),
            onPicture = CopyTracks.onPicture(context, c.item),
            doubtful = doubtful,
        )
    }
}
