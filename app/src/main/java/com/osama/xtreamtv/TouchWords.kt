package com.osama.xtreamtv

/**
 * The TV's words on a tablet or a phone: "this TV" is "this tablet", "Hold OK" is "Press and hold", "Press OK" is
 * "Tap". One rule for every screen ([TouchUi.screen] applies it to the texts a screen shows), so no text is written
 * twice. Names stay as they are: "Live TV", "TV guide", "Android TV", another TV in the family.
 */
object TouchWords {
    private val tv = Regex("\\b(this|This|your|Your|the) TV\\b(?!'s remote| guide| channel| app| box| series| show| film| movie| station| set\\b| network| programme| program| drama| version| special| star| host| news| studio| crew| presenter)")
    private val rules = listOf(
        Regex("\\bHold OK on\\b") to "Press and hold",
        Regex("\\bhold OK on\\b") to "press and hold",
        Regex("\\bHold OK\\b") to "Press and hold",
        Regex("\\bhold OK\\b") to "press and hold",
        Regex("\\bPress OK on\\b") to "Tap",
        Regex("\\bpress OK on\\b") to "tap",
        Regex("\\bPress OK\\b") to "Tap",
        Regex("\\bpress OK\\b") to "tap",
        Regex("\\(OK undoes\\)") to "(tap to undo)",
        Regex("\\bUp / Down: next channel\\b") to "Swipe sideways: next channel",
        Regex("\\bMove, OK, Back and end of row\\b") to "Taps, Back and end of row",
        // (Only where a line starts or after a dot between facts: Glint's own hints, never a sentence of a story.)
        Regex("(^|·\\s{1,3})OK to\\b") to "$1Tap to",
        Regex("\\bOK (picks|goes|types|opens)\\b") to "a tap $1",
        Regex("\\bRemote: arrows pick a letter, a tap types it, Back deletes\\b") to "Tap a letter to type it",
        Regex("\\bPress Back again\\b") to "Go back again",
        Regex("\\bPress Back\\b") to "Go back",
        Regex("\\bpress Back\\b") to "go back",
        Regex("\\bNumber keys on the remote work too\\b") to "",
        Regex("\\b[Tt]ype (it|them) with the remote\\b") to "Type $1 here",
        Regex("\\bor pick the letters with the remote\\b") to "or tap the letters",
        Regex("\\bor type them with the remote\\b") to "or type them here",
        Regex("\\bwhile you use the remote\\b") to "while you use the screen",
        Regex("\\bwhile the remote rests\\b") to "while the screen rests",
    )

    /** True when [text] may hold one of the TV's words (a quick look before the rules). */
    /** Glint's own lines are short; a story or a programme's description is left as it was written. */
    private const val MAX = 260

    fun mayApply(text: CharSequence): Boolean = text.length <= MAX && (text.contains("TV") || text.contains("OK") || text.contains("remote") || text.contains("Back") || text.contains("Up / Down"))

    /**
     * The changes that turn [text] into what a [device] says, as (start, end, new words) from the last to the first,
     * so a text with marks in it (a coloured word, a symbol) keeps them: each stretch is replaced where it stands.
     */
    fun changes(text: String, device: String): List<Triple<Int, Int, String>> {
        val out = ArrayList<Triple<Int, Int, String>>()
        val taken = ArrayList<IntRange>()
        fun add(range: IntRange, to: String) {
            if (taken.any { it.first <= range.last && range.first <= it.last }) return
            taken.add(range); out.add(Triple(range.first, range.last + 1, to))
        }
        tv.findAll(text).forEach { add(it.range, "${it.groupValues[1]} $device") }
        for ((rule, to) in rules) rule.findAll(text).forEach { m -> add(m.range, rule.replace(m.value, to)) }
        return out.sortedByDescending { it.first }
    }

    /** [text] as a [device] says it ("tablet" or "phone"). */
    fun say(text: String, device: String): String {
        var out = tv.replace(text) { "${it.groupValues[1]} $device" }
        for ((rule, to) in rules) out = rule.replace(out, to)
        return out
    }
}
