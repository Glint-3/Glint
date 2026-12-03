package com.osama.xtreamtv

/** The colours windows and cards are written with, in one place (docs/DESIGN.md). */
internal object GlintInk {
    const val TEXT = 0xFFF2F4F8.toInt()
    const val SUB = 0xFF9AA3B5.toInt()
    /** Removing and errors, on dark; and on the white highlight. */
    const val DANGER = 0xFFFF8A8D.toInt()
    const val DANGER_ON_WHITE = 0xFFC2343A.toInt()
    /** A state's small dot: waiting, and good again. And a thin line between two pieces. */
    const val WAIT = 0xFFE0A44A.toInt()
    const val GOOD = 0xFF6EBE8C.toInt()
    const val DIVIDER = 0xFF3A404A.toInt()
    /** A window's card over the dimmed page. */
    const val CARD = 0xF2141822.toInt()
    const val CARD_SOLID = 0xF5141822.toInt()
}
