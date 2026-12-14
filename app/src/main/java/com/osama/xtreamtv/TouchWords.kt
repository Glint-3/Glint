package com.osama.xtreamtv

/**
 * The TV's words on a tablet or a phone: "this TV" is "this tablet", "Hold OK" is "Press and hold", "Press OK" is
 * "Tap". One rule for every screen ([TouchUi.screen] applies it to the texts a screen shows), so no text is written
 * twice. Names stay as they are: "Live TV", "TV guide", "Android TV", another TV in the family.
 */
object TouchWords {
    private val tv = Regex("\\b(this|This|your|Your|the) TV\\b(?!'s remote| guide| channel| app| box)")
    private val rules = listOf(
        Regex("\\bHold OK on\\b") to "Press and hold",
        Regex("\\bhold OK on\\b") to "press and hold",
        Regex("\\bHold OK\\b") to "Press and hold",
        Regex("\\bhold OK\\b") to "press and hold",
        Regex("\\bPress OK on\\b") to "Tap",
        Regex("\\bpress OK on\\b") to "tap",
        Regex("\\bPress OK\\b") to "Tap",
        Regex("\\bpress OK\\b") to "tap",
        Regex("\\b[Tt]ype (it|them) with the remote\\b") to "Type $1 here",
        Regex("\\bor pick the letters with the remote\\b") to "or tap the letters",
        Regex("\\bor type them with the remote\\b") to "or type them here",
        Regex("\\bwhile you use the remote\\b") to "while you use the screen",
        Regex("\\bwhile the remote rests\\b") to "while the screen rests",
    )

    /** True when [text] may hold one of the TV's words (a quick look before the rules). */
    fun mayApply(text: CharSequence): Boolean = text.contains("TV") || text.contains("OK") || text.contains("remote")

    /** [text] as a [device] says it ("tablet" or "phone"). */
    fun say(text: String, device: String): String {
        var out = tv.replace(text) { "${it.groupValues[1]} $device" }
        for ((rule, to) in rules) out = rule.replace(out, to)
        return out
    }
}
