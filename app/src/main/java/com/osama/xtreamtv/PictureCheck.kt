package com.osama.xtreamtv

/**
 * Picture check (approved 3 Dec): small test videos, one question each, and what to change on the TV. Glint never
 * changes the TV or the video; the lines it can set are its own ([Own]). No HDR check (3.1).
 */
object PictureCheck {
    /** Glint's own settings, set inside a check. */
    enum class Own { SOUND, FRAME_RATE, SIZE, NIGHT, SUBTITLES }

    /** [full]: the video fills the screen. [sound]: the TV's sound settings are the ones to open. */
    enum class Check(val key: String, val title: String, val question: String, val answers: List<String>, val note: String,
                     val own: Own? = null, val full: Boolean = false, val sound: Boolean = false) {
        MODE("mode", "Picture mode", "Which picture mode is your TV on?",
            listOf("Film, Cinema or Filmmaker", "Standard or Normal", "Vivid, Dynamic or Sport", "I don't know"),
            "The name is in your TV's picture settings.\nWatch the white ball too: it moves at a film's speed.", Own.FRAME_RATE),
        BLACK("black", "Black level", "Which is the darkest bar you can see?",
            listOf("Bar 1", "Bar 2", "Bar 3", "Bar 4", "Only bar 5, or none"),
            "Look at the dark side of the picture from your sofa.\nThe bars are played like a film, so they show what films show."),
        WHITE("white", "White level", "Which is the first bar you can see?",
            listOf("Bar 1", "Bar 2", "Bar 3", "Bar 4", "Only bar 5, or none"),
            "Look at the bright side of the picture from your sofa.\nBar 1 is almost white, bar 5 is the easiest to see."),
        FIT("fit", "Screen fit", "Do you see the white frame on all four sides?",
            listOf("Yes, and the circle is round", "A side is cut", "There is black around it", "The circle is not round"), "", Own.SIZE, full = true),
        COLOUR("colour", "Colour and skin", "How do the skin tones look?",
            listOf("Natural", "Too red or orange", "Too pale", "Too blue or cold", "Too green or pink"),
            "Compare them with the people around you.\nThe grey steps under them should have no colour."),
        SHARP("sharp", "Sharpness", "Do the dark lines have a pale edge?",
            listOf("No, they are clean", "Yes, a pale edge", "No, but they look blurred"), "", full = true),
        SOUND("sound", "Sound in step", "Does the beep come when the ball touches the line?",
            listOf("Yes, together", "The beep is late", "The beep is early"),
            "Watch the ball and listen. Your answer moves the sound by 0.05 s;\nthe line under the answers does the same, with Left and Right.", Own.SOUND, sound = true),
        SPEAKERS("speakers", "Left and right speaker", "Does the sound come from the side that lights up?",
            listOf("Yes", "From the other side", "From both sides at once", "One side is silent"),
            "First the left one, then the right one, again and again.", sound = true),
        NIGHT("night", "Night comfort", "How should films look at night?", emptyList(),
            "Left and Right change each line. It lies over the video only; Off gives the film as it is.", Own.NIGHT),
        SUBTITLES("subtitles", "Subtitle look", "How should subtitles look?", emptyList(),
            "Left and Right change each line. Subtitles in the player look like this one.", Own.SUBTITLES);

        val settingOnly get() = answers.isEmpty()
    }

    val QUICK = listOf(Check.MODE, Check.BLACK, Check.WHITE, Check.FIT)
    val MORE = listOf(Check.COLOUR, Check.SHARP, Check.SOUND, Check.SPEAKERS)

    /** What an answer says. **Bold** parts are the names to look for on the TV. [good]: nothing to change. */
    data class Verdict(val head: String, val text: String, val good: Boolean)

    private fun good(head: String, text: String = "Nothing to change.") = Verdict(head, text, true)
    private fun change(head: String, text: String) = Verdict(head, text, false)

    fun verdict(c: Check, answer: Int): Verdict = when (c) {
        Check.MODE -> {
            val motion = "\n\nIf films move like a live show, turn off **Motion smoothing** too."
            when (answer) {
                0 -> good("The best mode for films", "Nothing to change. If films move like a live show, turn off **Motion smoothing** on your TV.")
                1 -> change("A film mode is closer to the film", "On your TV, set **Picture mode** to Filmmaker, Cinema or Movie.$motion")
                2 -> change("Too strong for films", "On your TV, set **Picture mode** to Filmmaker, Cinema or Movie. It looks softer at first; give it an evening.$motion")
                else -> change("Look for it on your TV", "Press the settings button of your TV's remote and open **Picture**, then **Picture mode**. Pick Filmmaker, Cinema or Movie.$motion")
            }
        }
        Check.BLACK -> when (answer) {
            0, 1 -> good("Dark parts are right")
            2 -> change("Dark parts are a little lost", "On your TV, raise **Brightness** by 2, then look again.\n\nIt is sometimes called **Black level**.")
            3 -> change("Dark parts are lost", "On your TV, raise **Brightness** by 4, then look again.\n\nIt is sometimes called **Black level**.")
            else -> change("Most dark parts are lost", "On your TV, raise **Brightness** by 6, then look again.\n\nWith a box on HDMI, try **HDMI black level** too.")
        }
        Check.WHITE -> when (answer) {
            0, 1 -> good("Bright parts are right")
            2 -> change("Bright parts are a little lost", "On your TV, lower **Contrast** by 3, then look again.")
            3 -> change("Bright parts are lost", "On your TV, lower **Contrast** by 6, then look again.")
            else -> change("Most bright parts are lost", "On your TV, lower **Contrast** by 10, then look again.\n\nTurn off **Dynamic contrast** if your TV has it.")
        }
        Check.FIT -> when (answer) {
            0 -> good("The whole picture is there")
            1 -> change("The TV cuts the edges", "On your TV, set **Picture size** to Screen fit, Just scan, Full or 1:1.\n\nIf Glint's Picture size is Zoom, set it to Fit.")
            2 -> change("The picture is too small", "Set Glint's Picture size to Fit. If it stays, set your TV's **Picture size** to 16:9 or Full.")
            else -> change("The picture is stretched", "Set Glint's Picture size to Fit. If it stays, set your TV's **Picture size** to 16:9.")
        }
        Check.COLOUR -> when (answer) {
            0 -> good("Colours are right")
            1 -> change("Colours are too strong", "On your TV, lower **Colour** by 5, then look again.\n\nIt is sometimes called **Saturation**.")
            2 -> change("Colours are too weak", "On your TV, raise **Colour** by 5, then look again.\n\nIt is sometimes called **Saturation**.")
            3 -> change("The picture is too cold", "On your TV, set **Colour temperature** to Warm, then look again. It looks yellow for a few minutes only.")
            else -> change("The tint is off", "On your TV, set **Tint** back to the middle, then look again.\n\nIt is sometimes called **Hue**.")
        }
        Check.SHARP -> when (answer) {
            0 -> good("Sharpness is right")
            1 -> change("Sharpness is too high", "On your TV, lower **Sharpness** by 10, then look again. On many TVs the best value is 0 to 10.")
            else -> change("The picture is soft", "On your TV, raise **Sharpness** by 5, then look again.\n\nCheck Screen fit first: a picture the TV enlarges is always softer.")
        }
        Check.SOUND -> good("The sound is in step", "Films and channels in Glint use this too.")
        Check.SPEAKERS -> when (answer) {
            0 -> good("Both sides are right")
            1 -> change("Left and right are swapped", "Swap the two speaker cables, or the two speakers.")
            2 -> change("The sound is the same on both sides", "On your TV, set **Sound** to Stereo, and turn off **Mono** in its accessibility settings. A single speaker always does this.")
            else -> change("One side is silent", "Check **Balance** in your TV's sound settings, then the cable of the silent side.")
        }
        else -> good(c.title)
    }

    /** Sound in step's answers: which way the sound moves (late: earlier), 0 when it is in step. */
    fun soundMove(answer: Int) = when (answer) { 1 -> -1; 2 -> 1; else -> 0 }

    /** The step before and after [c] in the quick check; null at its ends or outside it. */
    fun before(c: Check, quick: Boolean): Check? = if (!quick) null else QUICK.getOrNull(QUICK.indexOf(c) - 1)
    fun after(c: Check, quick: Boolean): Check? = if (!quick) null else QUICK.getOrNull(QUICK.indexOf(c) + 1)

    /** "Done today", "Done yesterday", "Done 12 days ago"; null when never done. */
    fun doneWords(day: Long, today: Long): String? = when {
        day <= 0 -> null
        today <= day -> "Done today"
        today == day + 1 -> "Done yesterday"
        else -> "Done ${today - day} days ago"
    }

    /** The text without its bold marks, and where the bold parts are. */
    fun bold(s: String): Pair<String, List<IntRange>> {
        val out = StringBuilder()
        val spans = ArrayList<IntRange>()
        s.split("**").forEachIndexed { i, part ->
            if (i % 2 == 1) spans += out.length until out.length + part.length
            out.append(part)
        }
        return out.toString() to spans
    }

    /** What the screen and the sound say they can do. [hdr10] null: not reported. Unknown parts are left out, never guessed. */
    data class Facts(val width: Int, val height: Int, val hz: Int, val hdr10: Boolean?, val hdr10Plus: Boolean, val dolbyVision: Boolean, val hlg: Boolean,
                     val decodes4k: Boolean, val dolby: Boolean, val atmos: Boolean, val channels: Int)

    private fun shape(f: Facts) = when {
        f.width >= 7600 -> "8K"
        f.width >= 3800 -> "4K"
        f.width >= 1900 -> "Full HD"
        f.width >= 1270 -> "HD"
        f.width > 0 -> "${f.width} × ${f.height}"
        else -> null
    }

    fun screenWords(f: Facts): String = listOfNotNull(
        shape(f),
        if (f.dolbyVision) "Dolby Vision" else null,
        if (f.hdr10Plus) "HDR10+" else if (f.hdr10 == true) "HDR10" else if (f.hlg) "HLG" else if (f.hdr10 == false && !f.dolbyVision) "no HDR" else null,
        if (f.hz > 0) "${f.hz} pictures a second" else null,
    ).joinToString(" · ")

    fun soundWords(f: Facts): String {
        val shape = when { f.channels >= 8 -> " 7.1"; f.channels >= 6 -> " 5.1"; else -> "" }
        return when {
            f.atmos -> "Dolby Atmos sound"
            f.dolby -> "Dolby sound$shape"
            shape.isNotEmpty() -> "Sound$shape"
            else -> "Stereo sound"
        }
    }

    fun bestWords(f: Facts): String {
        val best = when {
            f.width >= 3800 && f.decodes4k -> "4K"
            f.width >= 1900 -> "Full HD"
            f.width > 0 -> "HD"
            else -> return ""
        }
        val hdr = f.hdr10 == true || f.dolbyVision || f.hdr10Plus || f.hlg
        return "Best copy to pick: $best." + when { hdr -> " An HDR copy plays in HDR by itself."; f.hdr10 == false -> " HDR copies are not shown in HDR here."; else -> "" }
    }
}
