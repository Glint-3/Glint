package com.osama.xtreamtv

/**
 * pe3: never more video connections to the provider than the account allows (its max_connections;
 * owner's plan, 23 Nov). Each opener asks for a place first: the player, the film opened ahead on
 * the title page, the live preview, and the readers of a copy's languages. When the account is full,
 * a lower kind does not open (a reader keeps its guess, the film is not opened ahead); the player
 * never waits: the lower kinds let go when it starts (pe2).
 */
object Streams {
    enum class Kind { PLAYER, WARM, PREVIEW, READER }

    private val open = IntArray(Kind.values().size)

    /** The account's limit; 1 when the provider does not say (the safe guess). */
    fun limit(): Int = limitOf(Session.userInfo?.maxConnections)

    fun limitOf(maxConnections: String?): Int = maxConnections?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: 1

    /** A place for [kind]; false when the account is full (the player always gets one). */
    @Synchronized
    fun tryOpen(kind: Kind, limit: Int = limit()): Boolean {
        if (kind != Kind.PLAYER && open.sum() >= limit) return false
        open[kind.ordinal]++
        return true
    }

    @Synchronized
    fun close(kind: Kind) {
        if (open[kind.ordinal] > 0) open[kind.ordinal]--
    }

    /** Places in use now, for the problem report and the checks. */
    @Synchronized
    /** The player has a video open. */
    fun playing(): Boolean = open[Kind.PLAYER.ordinal] > 0

    fun inUse(): String = Kind.values().filter { open[it.ordinal] > 0 }.joinToString(", ") { "${it.name.lowercase()} ${open[it.ordinal]}" }.ifEmpty { "none" }

    /** Tests only. */
    @Synchronized
    fun resetForTests() = open.fill(0)
}
