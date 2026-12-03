package com.osama.xtreamtv

/**
 * What the note beside the clock says (approved 3 Dec). Plain; unit tested. No host, user or address in it.
 * - Two failed requests in a row to the playlist's own server, with internet: the provider isn't answering.
 * - Any answer clears it (a refused login is an answer). No internet wins over it. Another playlist starts clean.
 */
class ProviderState {
    enum class Says { NOTHING, PROVIDER, INTERNET }
    /** What came back by a change, for "Connected again". */
    enum class Back { PROVIDER, INTERNET }

    private var fails = 0
    private var down = false
    private var offline = false

    val says: Says get() = when { offline -> Says.INTERNET; down -> Says.PROVIDER; else -> Says.NOTHING }

    /** [code] from the provider. A server error counts as a fail, everything else as an answer. */
    fun answered(code: Int): Back? = if (code >= 500) { failed(); null } else good()

    /** No answer at all (a timeout, no connection). Not counted without internet: it isn't the provider. */
    fun failed() {
        if (offline) return
        fails++
        if (fails >= FAILS) down = true
    }

    private fun good(): Back? {
        fails = 0
        val was = down
        down = false
        return if (was && !offline) Back.PROVIDER else null
    }

    fun online(now: Boolean): Back? {
        if (now == !offline) return null
        offline = !now
        // What failed around the break says nothing about the provider.
        fails = 0
        down = false
        return if (now) Back.INTERNET else null
    }

    /** Another playlist: nothing is known of its provider. */
    fun switched() {
        fails = 0
        down = false
    }

    companion object { const val FAILS = 2 }
}
