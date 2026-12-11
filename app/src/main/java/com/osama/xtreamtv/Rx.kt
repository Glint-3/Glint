package com.osama.xtreamtv

import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * A text pattern used over whole playlists (the name rules). The same as [Regex], with one difference: each thread
 * keeps ONE worker for the pattern and uses it again for the next text. On Android every new worker takes native
 * memory that goes only with a later clean-up: 28,000 names through 30 patterns each held 300 to 450 MB of it at every
 * start (memory hunt, 2 Dec).
 *
 * Inside the function given to [replace], the same pattern must not be used again (its worker is busy).
 * The replacement words are taken as they are ("$" and "\" mean themselves).
 */
internal class Rx(pattern: String) {
    private val p: Pattern = Pattern.compile(pattern)
    private val worker = ThreadLocal<Matcher>()

    private fun on(s: CharSequence): Matcher {
        val m = worker.get()
        if (m != null) return m.reset(s)
        return p.matcher(s).also { worker.set(it) }
    }

    /** A match, copied out of the worker. Groups as in [Regex]: a group that took no part is "" / null. */
    class Found(private val texts: Array<String?>, private val from: IntArray, private val to: IntArray) {
        val value: String get() = texts[0].orEmpty()
        val range: IntRange get() = from[0] until to[0]
        val groupValues: List<String> get() = texts.map { it.orEmpty() }
        val groups: Groups get() = Groups()

        inner class Groups {
            operator fun get(i: Int): Group? = if (texts[i] == null) null else Group(texts[i]!!, from[i] until to[i])
        }
    }

    class Group(val value: String, val range: IntRange)

    private fun copy(m: Matcher): Found {
        val n = m.groupCount() + 1
        return Found(Array(n) { m.group(it) }, IntArray(n) { m.start(it) }, IntArray(n) { m.end(it) })
    }

    fun find(s: CharSequence): Found? { val m = on(s); return if (m.find()) copy(m) else null }

    fun containsMatchIn(s: CharSequence): Boolean = on(s).find()

    fun matches(s: CharSequence): Boolean = on(s).matches()

    /** How many times it is found, one after another. */
    fun count(s: CharSequence): Int { val m = on(s); var n = 0; while (m.find()) n++; return n }

    fun replace(s: String, with: String): String = replaced(s, false) { with }

    fun replace(s: String, with: (Found) -> String): String = replaced(s, true, with)

    /** [stopAtEnd]: as [Regex.replace] with a function does, nothing is looked for once the text's end is reached. */
    private fun replaced(s: String, stopAtEnd: Boolean, with: (Found) -> String): String {
        val m = on(s)
        if (!m.find()) return s
        val out = StringBuilder(s.length + 8)
        var at = 0
        do {
            val start = m.start(); val end = m.end()
            out.append(s, at, start).append(with(copy(m)))
            at = end
        } while (!(stopAtEnd && at >= s.length) && m.find())
        return out.append(s, at, s.length).toString()
    }
}

internal fun String.replace(rx: Rx, with: String): String = rx.replace(this, with)
