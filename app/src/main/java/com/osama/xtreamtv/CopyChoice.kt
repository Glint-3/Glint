package com.osama.xtreamtv

/**
 * What a viewer chooses for a title that the playlist holds as several copies, and which copy then
 * plays. Rules only: no screen, no Android (approved 22 Nov after the catalogue of both playlists:
 * one title in six has several copies, most of them alike by name, almost none says its quality).
 *
 * The viewer answers two questions, what to hear and what to read; the copy is the app's business.
 *  1. A FACT beats a HINT. What a copy's file says (its sound tracks, its subtitle tracks, its
 *     picture height) is a fact; what its name and category say is a hint, shown as "not checked
 *     yet" until the file is read.
 *  2. The sound starts in the work's own language; subtitles start in Arabic when the sound is
 *     not Arabic and the copy has them (owner, 22 Nov).
 *  3. A sound that only comes at a lower quality says so on its line, before it is picked.
 *  4. Copies that offer the same thing are spares: hidden, tried when the one chosen fails.
 *  5. A cinema recording plays only when nothing else has that sound.
 *  6. Quality is offered only when two real (read) qualities exist for the sound chosen.
 *
 * The panel of 23 Nov (owner, 22 Nov night, after "Chernobyl": one copy English with no subtitles,
 * one French and English with French subtitles; the Subtitles list came and went with the copy):
 *  7. The Subtitles list is every subtitle ANY copy gives for the sound chosen, as the Sound list is.
 *     It never appears or disappears because of a pick.
 *  8. "Off" plays the copy the page opened on. Some providers print Arabic on the picture of a copy;
 *     the app cannot see that, so Off must give back the copy the viewer started with.
 *  9. The copies are shown as VERSIONS, named by what makes them different, whenever two of them
 *     offer the same sound: the viewer sees which one plays and can pick it. A version picked plays
 *     until a sound or subtitles are picked that it does not have. Quality is read and picked there.
 * 10. A copy the viewer marked as having subtitles on its picture says so, and counts as having them.
 * 11. What the viewer picks on title after title is their habit: a new title opens with it.
 * 12. A DOUBTFUL copy (the provider dressed it as something else: its own year is far from the
 *     work's) is never picked while another copy gives the same thing, and what its name says is not
 *     believed (owner, 23 Nov: "Game of Thrones" entry 1 carried the 2021 reunion special's year and
 *     pictures, was the default English copy, and every fault of the day came from it). It stays as
 *     the last spare, and the viewer can still pick it in the Version list.
 */
object CopyChoice {
    const val OFF = "Off"
    /** A subtitle track whose file names no language: on, until its words say what it is ([CopyTracks.UNNAMED]). */
    const val UNNAMED = "Subtitles"

    /**
     * One copy as the rules see it. [hintSounds] / [hintSubs] / [hintHeight]: read from its name and
     * category (0 = says nothing). [fileSounds] / [fileSubs] / [fileHeight]: read from its file, null /
     * 0 while it has not been read. A dub in a dialect is its own sound: "Arabic (Egyptian)".
     */
    class Copy(
        val id: String,
        val hintSounds: List<String> = emptyList(),
        val hintSubs: List<String> = emptyList(),
        val hintHeight: Int = 0,
        val fileSounds: List<String>? = null,
        val fileSubs: List<String>? = null,
        val fileHeight: Int = 0,
        val cam: Boolean = false,
        val edition: String = "Standard",
        val failed: Boolean = false,
        /** The language printed on this copy's picture, as the viewer marked it ("Arabic"); null: not marked. */
        val onPicture: String? = null,
        /** The provider's details for this copy look wrong (rule 12). */
        val doubtful: Boolean = false,
    ) {
        val read get() = fileSounds != null
        val height get() = if (fileHeight > 0) fileHeight else hintHeight
    }

    /** One line of a list: the value it picks, what it says, a quiet word on its right, and whether it is a fact. */
    class Line(
        val value: String, val label: String, val note: String? = null, val checked: Boolean = true,
        /** A version's quality, shown as a badge on its right ("1080p"); [dim]: this TV cannot play it. */
        val badge: String? = null, val dim: Boolean = false,
    )

    /**
     * What the page shows. [pill] is null when there is nothing to choose. [soundNow],
     * [subtitlesNow], [qualityNow]: the line ticked in each list (the screen works none of this out
     * itself: review of 22 Nov, the same decision was written three times and drifted apart).
     */
    class Panel(
        val pill: String?, val sound: List<Line>, val subtitles: List<Line>, val quality: List<Line>, val play: Copy, val spares: List<Copy>,
        val soundNow: String? = null, val subtitlesNow: String = OFF, val qualityNow: String? = null,
        /** The copies as versions (empty when the two lists already say everything), and the one playing. */
        val versions: List<Line> = emptyList(), val versionNow: String? = null,
    )

    /**
     * What the viewer picked before for this title; null = not picked. [habitSound] / [habitSubtitles]:
     * what they pick on title after title, used where this title has no pick of its own.
     */
    class Picked(
        val sound: String? = null, val subtitles: String? = null, val quality: String? = null, val copy: String? = null,
        val habitSound: String? = null, val habitSubtitles: String? = null,
    ) {
        fun with(sound: String? = this.sound, subtitles: String? = this.subtitles, copy: String? = this.copy) =
            Picked(sound, subtitles, quality, copy, habitSound, habitSubtitles)
    }

    /** The Subtitles line of a language printed on a copy's picture. */
    fun onPictureValue(language: String) = "$language (on the picture)"

    /** True when [c] gives the subtitles [want]: as a track, or printed on its picture. */
    private fun gives(c: Copy, want: String): Boolean =
        want in subsOf(c) || c.onPicture?.let { it == want || onPictureValue(it) == want } == true

    /**
     * The sounds a copy is heard in. Its file decides, with one exception: a file with a single
     * sound track naming a language nothing else supports (a wrong label) gives way to the copy's
     * own name ("Icelandic" on a copy named French, 21 Nov). A copy that says nothing is taken to
     * be in the work's own language.
     */
    fun sounds(c: Copy, original: String?): List<String> {
        val file = c.fileSounds
        if (file != null && file.isNotEmpty()) {
            val odd = file.size == 1 && c.hintSounds.size == 1 && file[0] != c.hintSounds[0] && file[0] != original && base(file[0]) != base(c.hintSounds[0])
            return if (odd) c.hintSounds else file
        }
        return c.hintSounds.ifEmpty { listOfNotNull(original) }
    }

    /** True when [sound] of [c] comes from its file as read, not from its name. */
    private fun checked(c: Copy, sound: String, original: String?): Boolean =
        c.fileSounds?.contains(sound) == true && sound in sounds(c, original)

    /** "Arabic (Egyptian)" is Arabic for the rules about Arabic subtitles. */
    fun base(sound: String) = sound.substringBefore(" (").trim()

    private fun usable(copies: List<Copy>): List<Copy> = copies.filter { !it.failed }.ifEmpty { copies }

    /** The copies offering [sound], the best first: not a cinema recording, the subtitles wanted, the highest picture, read before unread. */
    fun ranked(copies: List<Copy>, sound: String, original: String?, wantSubs: String? = null, quality: String? = null, canPlay: (Int) -> Boolean = { true }): List<Copy> {
        val with = usable(copies).filter { sound in sounds(it, original) }
        val pool = with.filter { quality == null || Versions.qualityLabel(it.height) == quality }.ifEmpty { with }
        val wants = wantSubs != null && wantSubs != OFF
        // Rule 12: a copy whose label looks wrong loses only while another copy gives the same thing
        // (review 24 Nov: subtitles only a doubtful copy had could not be picked). A cinema recording
        // always comes after.
        val othersGive = wants && pool.any { !it.doubtful && !it.cam && gives(it, wantSubs!!) }
        return pool.sortedWith(
            // A picture this TV cannot play comes last (review, 22 Nov: a 4K copy could be picked for a TV that cannot show it).
            compareBy<Copy>({ !canPlay(it.height) }, { it.cam }, { it.doubtful && (othersGive || !wants) }, { wants && !gives(it, wantSubs!!) }, { it.doubtful }, { -it.height }, { !it.read }, { it.edition != "Standard" }),
        )
    }

    private fun subsOf(c: Copy): List<String> = c.fileSubs ?: c.hintSubs

    /** The sounds on offer across the copies: the work's own first, then Arabic (its dialects after it), then the rest by name. */
    fun soundLines(copies: List<Copy>, original: String?, current: String?): List<Line> {
        val all = usable(copies).flatMap { sounds(it, original) }.distinct()
        val order = all.sortedWith(compareBy<String>({ it != original }, { base(it) != "Arabic" }, { it != "Arabic" }, { it }))
        val topNow = current?.let { cur -> ranked(copies, cur, original).firstOrNull()?.height } ?: 0
        return order.map { s ->
            val best = ranked(copies, s, original).firstOrNull()
            val isChecked = usable(copies).any { checked(it, s, original) }
            val onlyCam = best?.cam == true
            val lower = best != null && best.height in 1 until topNow && Versions.qualityLabel(best.height) != Versions.qualityLabel(topNow)
            val note = when {
                onlyCam -> "cinema recording"
                lower -> Versions.qualityLabel(best!!.height) ?: "lower quality"
                !isChecked -> "not checked yet"
                else -> null
            }
            Line(s, if (s == original) "$s (original)" else s, note, isChecked)
        }
    }

    /** The sound a title starts in: the one picked when it is still on offer, else the work's own, else the first. */
    fun soundOf(copies: List<Copy>, original: String?, picked: Picked): String? {
        val on = usable(copies).flatMap { sounds(it, original) }.distinct()
        return picked.sound?.takeIf { it in on } ?: picked.habitSound?.takeIf { it in on } ?: original?.takeIf { it in on } ?: soundLines(copies, original, null).firstOrNull()?.value
    }

    /**
     * The picks after a title was played: the page and Continue follow the last playing (owner, 3 Dec).
     * [c] is the file as the player saw it, [heard] and [shown] what played. Only what differs from what
     * the page would say ([copies]: every copy of the title) is kept, so a title left as it opens is not
     * pinned; and subtitles picked that this file does not have are kept for the copy that has them.
     */
    fun afterPlaying(c: Copy, copies: List<Copy>, original: String?, picked: Picked, heard: String?, shown: String): Picked {
        val has = c.fileSounds.orEmpty()
        val want = soundOf(copies, original, picked)
        // With no pick and the work's language not known, the first sound is only the rules' guess.
        val known = picked.sound != null || picked.habitSound != null || original in has
        val sound = if (heard == null || heard !in has || !known || want == null || base(want) == base(heard)) picked.sound else heard
        val subsHere = c.fileSubs.orEmpty()
        val lostSubs = picked.subtitles != null && picked.subtitles != OFF && picked.subtitles !in subsHere
        val wantSubs = subtitlesOf(c, heard ?: want, picked)
        val subs = if (subsHere.isEmpty() || c.onPicture != null || lostSubs || wantSubs == shown) picked.subtitles else shown
        return Picked(sound = sound, subtitles = subs, copy = picked.copy, habitSound = picked.habitSound, habitSubtitles = picked.habitSubtitles)
    }

    /** The subtitles Play starts with on [c]: the ones picked when it has them; else Arabic (or the unnamed track) under a sound that is not Arabic; else off. */
    fun subtitlesOf(c: Copy, sound: String?, picked: Picked): String {
        val subs = subsOf(c)
        val printed = c.onPicture?.let { onPictureValue(it) }
        picked.subtitles?.let { if (it in subs || it == printed) return it }
        // Printed on the picture: on whatever is picked, and said so.
        if (printed != null) return printed
        if (picked.subtitles == OFF) return OFF
        picked.habitSubtitles?.let { if (it == OFF || it in subs) return it }
        if (sound != null && base(sound) == "Arabic") return OFF
        return when {
            "Arabic" in subs -> "Arabic"
            UNNAMED in subs -> UNNAMED
            else -> OFF
        }
    }

    /**
     * Every subtitle any copy gives for [sound] (rule 7): the list is the same whichever copy plays.
     * A language is a fact when one copy's file has it.
     */
    fun subtitleLines(copies: List<Copy>, sound: String, original: String?): List<Line> {
        val with = usable(copies).filter { sound in sounds(it, original) }
        val all = with.flatMap { subsOf(it) }.distinct()
        val printed = with.mapNotNull { it.onPicture }.distinct()
        if (all.isEmpty() && printed.isEmpty()) return emptyList()
        val facts = with.flatMap { it.fileSubs.orEmpty() }.toSet()
        val order = all.filter { it != UNNAMED }.sortedWith(compareBy<String>({ it != "Arabic" }, { it != "English" }, { it != original }, { it }))
        return listOf(Line(OFF, OFF)) +
            printed.map { Line(onPictureValue(it), it, "on the picture") } +
            order.map { Line(it, it, if (it in facts) null else "not checked yet", it in facts) } +
            (if (UNNAMED in all) listOf(Line(UNNAMED, "On", "language not named")) else emptyList())
    }

    /** True when the copies are shown as versions: two of them offer the same sound, so the two lists alone do not say which plays. */
    fun versionsNeeded(copies: List<Copy>, original: String?): Boolean {
        // Every copy, the resting ones too: the list does not change because one copy did not answer.
        val u = copies
        return u.size > 1 && u.flatMap { sounds(it, original).distinct() }.groupingBy { it }.eachCount().any { it.value > 1 }
    }

    /**
     * The copies as versions (rule 9; design 2, owner 23 Nov). Each line says three things, each
     * always in the same place: its name is the SOUND (the work's own language first), the quiet
     * line under it the SUBTITLES, the badge on its right the QUALITY. The best picture comes first;
     * one this TV cannot play ([canPlay]) is dimmed and says so. Copies the app cannot tell apart
     * are "Version 1", "Version 2".
     */
    fun versionLines(copies: List<Copy>, original: String?, canPlay: (Int) -> Boolean = { true }): List<Line> {
        if (!versionsNeeded(copies, original)) return emptyList()
        // Every copy, a resting one (it did not answer) last and dimmed: never gone from the list (owner, 23 Nov).
        val u = copies.sortedWith(compareBy<Copy>({ it.failed }, { it.doubtful }, { it.cam }, { -it.height }, { original !in sounds(it, original) }))
        fun quality(c: Copy) = if (c.cam || c.height <= 0) null else Versions.qualityLabel(c.height) ?: "${c.height}p"
        fun subs(c: Copy): String {
            val named = subsOf(c).filter { it != UNNAMED }
            return when {
                c.onPicture != null -> "${c.onPicture} on the picture"
                c.cam -> "cinema recording"
                c.fileSubs == null && named.isEmpty() -> "not checked yet"
                subsOf(c).isEmpty() -> "no subtitles"
                named.isEmpty() -> "subtitles, language not named"
                named.size > 3 -> "${named.size} subtitles"
                else -> named.joinToString(", ") + " subtitles"
            }
        }
        fun name(c: Copy): String {
            val heard = sounds(c, original).sortedBy { it != original }.joinToString(" + ").ifEmpty { "Sound not named" }
            return listOfNotNull(heard, c.edition.takeIf { it != "Standard" }).joinToString("  \u00b7  ")
        }
        val same = u.groupBy { Triple(name(it), subs(it), quality(it)) }
        // One count for every numbered copy of the same name (owner, 27 Nov, Pulp Fiction: two read and
        // two unread English copies showed "Version 1, Version 2" twice).
        val numbered = u.filter { same.getValue(Triple(name(it), subs(it), quality(it))).size > 1 }.groupBy { name(it) }
        return u.map { c ->
            val twins = same.getValue(Triple(name(c), subs(c), quality(c)))
            val dim = c.failed || c.height > 0 && !canPlay(c.height)
            val note = if (c.failed) "not answering right now" else
                subs(c) + (if (c.height > 0 && !canPlay(c.height)) "  \u00b7  not on this TV" else "") + (if (c.doubtful) "  \u00b7  label looks wrong" else "")
            if (twins.size == 1) Line(c.id, name(c), note, c.read, quality(c), dim)
            else Line(c.id, "Version ${numbered.getValue(name(c)).indexOf(c) + 1}",name(c) + "  \u00b7  " + note, c.read, quality(c), dim)
        }
    }

    /** A sound was picked: the copy follows it. */
    fun pickSound(picked: Picked, sound: String) = picked.with(sound = sound, copy = null)

    /** Subtitles were picked: the copy follows them; Off gives back the copy the page opened on (rule 8). */
    fun pickSubtitles(picked: Picked, subtitles: String) = picked.with(subtitles = subtitles, copy = null)

    /** A version was picked: it plays, in the sound chosen when it has it, with the subtitles chosen when it gives them. */
    fun pickVersion(copies: List<Copy>, original: String?, picked: Picked, id: String): Picked {
        val c = copies.firstOrNull { it.id == id } ?: return picked
        val has = sounds(c, original)
        val now = soundOf(copies, original, picked)
        val sound = now?.takeIf { it in has } ?: original?.takeIf { it in has } ?: has.firstOrNull()
        val subs = picked.subtitles?.takeIf { it == OFF || gives(c, it) }
        return picked.with(sound = sound, subtitles = subs, copy = id)
    }

    fun subtitleLines(c: Copy, original: String?): List<Line> {
        val subs = subsOf(c).distinct()
        if (subs.isEmpty()) return emptyList()
        val isChecked = c.fileSubs != null
        val named = subs.filter { it != UNNAMED }
        val order = named.sortedWith(compareBy<String>({ it != "Arabic" }, { it != "English" }, { it != original }, { it }))
        return listOf(Line(OFF, OFF)) +
            order.map { Line(it, it, if (isChecked) null else "not checked yet", isChecked) } +
            (if (UNNAMED in subs) listOf(Line(UNNAMED, "On", "language not named")) else emptyList())
    }

    /**
     * The subtitles wanted when a copy is chosen: the ones picked, else the viewer's habit, else
     * Arabic under a sound that is not Arabic. Off wants what the page opened with (rule 8).
     */
    fun wantedSubtitles(sound: String?, picked: Picked): String? =
        picked.subtitles?.takeIf { it != OFF } ?: picked.habitSubtitles?.takeIf { it != OFF }
            ?: if (sound != null && base(sound) != "Arabic") "Arabic" else null

    /**
     * Offered only between pictures really read from files, for the sound chosen. A quality whose
     * copy has no subtitles says so before it is picked, where another quality has them.
     */
    fun qualityLines(copies: List<Copy>, sound: String, original: String?, wantSubs: String? = null): List<Line> {
        val real = usable(copies).filter { sound in sounds(it, original) && it.fileHeight > 0 && !it.cam }
            .map { (Versions.qualityLabel(it.fileHeight) ?: "${it.fileHeight}p") to it.fileHeight }.distinctBy { it.first }.sortedByDescending { it.second }
        if (real.size < 2) return emptyList()
        val bare = real.associate { (label, _) -> label to (ranked(copies, sound, original, wantSubs, label).firstOrNull()?.let { subtitleLines(it, original).isEmpty() } ?: false) }
        val someHave = bare.values.any { !it }
        return real.map { Line(it.first, it.first, if (someHave && bare[it.first] == true) "no subtitles" else null) }
    }

    /** Everything the page shows for a title, and the copy Play starts. */
    fun panel(copies: List<Copy>, original: String?, picked: Picked = Picked(), canPlay: (Int) -> Boolean = { true }): Panel {
        require(copies.isNotEmpty())
        val sound = soundOf(copies, original, picked)
        // A copy the viewer pinned for this title plays when it still offers the sound.
        val pinned = picked.copy?.let { id -> usable(copies).firstOrNull { it.id == id && (sound == null || sound in sounds(it, original)) } }
        val wantSubs = wantedSubtitles(sound, picked)
        val order = if (sound == null) usable(copies) else ranked(copies, sound, original, wantSubs, picked.quality, canPlay)
        val play = pinned ?: order.firstOrNull() ?: copies.first()
        val spares = order.filter { it !== play }
        val soundList = if (sound == null) emptyList() else soundLines(copies, original, sound)
        val subList = if (sound == null) subtitleLines(play, original) else subtitleLines(copies, sound, original)
        val qualityList = if (sound == null) emptyList() else qualityLines(copies, sound, original, wantSubs)
        val subs = subtitlesOf(play, sound, picked)
        val versions = versionLines(copies, original, canPlay)
        val nothing = soundList.size < 2 && subList.isEmpty() && qualityList.isEmpty() && versions.isEmpty()
        val pill = if (nothing || sound == null) null else {
            val said = soundList.firstOrNull { it.value == sound }?.value ?: sound
            when (subs) {
                OFF -> said
                play.onPicture?.let { onPictureValue(it) } -> "$said  \u00b7  ${play.onPicture} on the picture"
                UNNAMED -> "$said  ·  Subtitles"
                else -> "$said  ·  $subs subtitles"
            }
        }
        val qualityNow = (Versions.qualityLabel(play.fileHeight) ?: "${play.fileHeight}p").takeIf { q -> qualityList.any { it.value == q } }
        return Panel(pill, soundList, subList, qualityList, play, spares, sound, subs, qualityNow, versions, play.id.takeIf { id -> versions.any { it.value == id } })
    }
}
