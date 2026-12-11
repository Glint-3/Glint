package com.osama.xtreamtv

import java.io.Reader

/**
 * Reads an XMLTV guide file (the open format every public guide uses: `<channel id>` with
 * `<display-name>`, then `<programme start stop channel>` with `<title>`, `<desc>`, `<category>`)
 * as it arrives, never all in memory (TV guide plan, owner 27 Nov).
 *
 * A small reader of its own on purpose, with no Android classes (the unit tests run it anywhere):
 * - It never follows anything outside the file: no DOCTYPE, no entities of the file's own, no
 *   addresses. Only the five standard ones (&amp; &lt; &gt; &quot; &apos;) and numbered characters.
 * - It stops after [maxChars] characters, so a huge or endless file cannot fill the TV.
 * - Anything it does not understand is skipped; a broken file gives what was read before the break.
 */
object XmlTv {

    data class Channel(val id: String, val names: List<String>)

    data class Programme(
        val channel: String,
        val start: Long,
        val end: Long,
        val title: String,
        val description: String,
        val category: String?,
    )

    /** What a file held, for the status line in Settings and the test logs. */
    data class Counts(var channels: Int = 0, var programmes: Int = 0, var chars: Long = 0, var stoppedAtLimit: Boolean = false)

    /** Longest text kept for one title or description (a broken file cannot make one programme huge). */
    private const val MAX_TEXT = 4_000

    /**
     * Read [input] to the end (or [maxChars]): each channel to [onChannel], each programme with a
     * start, an end after it and a title to [onProgramme], in file order. Returns what was seen.
     */
    fun read(input: Reader, maxChars: Long, onChannel: (Channel) -> Unit, onProgramme: (Programme) -> Unit): Counts {
        val counts = Counts()
        val r = Scanner(input, maxChars)
        // The element being read and what it has gathered so far.
        var channelId: String? = null
        val names = ArrayList<String>()
        var progChannel: String? = null
        var progStart: Long? = null
        var progEnd: Long? = null
        var title: String? = null
        var desc: String? = null
        var category: String? = null
        var textOf: String? = null          // "display-name", "title", "desc" or "category" while inside one
        val text = StringBuilder()
        try {
            while (true) {
                when (val t = r.next() ?: break) {
                    Token.Skip -> {}
                    is Token.Text -> if (textOf != null && text.length < MAX_TEXT) text.append(t.text)
                    is Token.Open -> {
                        when (t.name) {
                            "channel" -> { channelId = t.attrs["id"]?.trim(); names.clear() }
                            "programme" -> {
                                progChannel = t.attrs["channel"]?.trim()
                                progStart = time(t.attrs["start"]); progEnd = time(t.attrs["stop"])
                                title = null; desc = null; category = null
                            }
                            "display-name", "title", "desc", "category" -> {
                                // The first title / description / category of a programme (the file may give one per language).
                                textOf = t.name; text.setLength(0)
                            }
                        }
                        if (t.selfClosing) {
                            if (t.name == "channel") channelId?.let { counts.channels++; onChannel(Channel(it, emptyList())) }
                            if (t.name in TEXT_TAGS) textOf = null
                        }
                    }
                    is Token.Close -> when (t.name) {
                        "display-name" -> { if (channelId != null) clean(text)?.let { names.add(it) }; textOf = null }
                        "title" -> { if (title == null) title = clean(text); textOf = null }
                        "desc" -> { if (desc == null) desc = clean(text); textOf = null }
                        "category" -> { if (category == null) category = clean(text); textOf = null }
                        "channel" -> {
                            channelId?.takeIf { it.isNotEmpty() }?.let { counts.channels++; onChannel(Channel(it, names.toList())) }
                            channelId = null
                        }
                        "programme" -> {
                            val c = progChannel; val s = progStart; val e = progEnd; val ti = title
                            if (!c.isNullOrEmpty() && s != null && e != null && e > s && !ti.isNullOrEmpty()) {
                                counts.programmes++
                                onProgramme(Programme(c, s, e, ti, desc.orEmpty(), category))
                            }
                            progChannel = null
                        }
                    }
                }
            }
        } catch (e: LimitReached) {
            counts.stoppedAtLimit = true
        }
        counts.chars = r.read
        return counts
    }

    private val TEXT_TAGS = setOf("display-name", "title", "desc", "category")
    private val SPACES = Regex("\\s+")

    private fun clean(sb: StringBuilder): String? = sb.toString().replace(SPACES, " ").trim().takeIf { it.isNotEmpty() }

    /**
     * An XMLTV time: "20261127193000 +0300", "20261127193000" (no zone: UTC), with or without the
     * seconds ("202611271930 +0300"). Unix seconds, or null when it is not one.
     */
    fun time(s: String?): Long? {
        if (s == null) return null
        val v = s.trim()
        val digits = v.takeWhile { it.isDigit() }
        if (digits.length < 12) return null
        val year = digits.substring(0, 4).toInt()
        val month = digits.substring(4, 6).toInt()
        val day = digits.substring(6, 8).toInt()
        val hour = digits.substring(8, 10).toInt()
        val minute = digits.substring(10, 12).toInt()
        val second = if (digits.length >= 14) digits.substring(12, 14).toInt() else 0
        if (year < 1970 || month !in 1..12 || day !in 1..31 || hour > 23 || minute > 59 || second > 60) return null
        var offset = 0
        val zone = v.substring(digits.length).trim()
        if (zone.isNotEmpty()) {
            val m = ZONE.find(zone) ?: if (zone.startsWith("Z") || zone.uppercase().startsWith("UTC") || zone.uppercase().startsWith("GMT")) null else return null
            if (m != null) {
                val sign = if (m.groupValues[1] == "-") -1 else 1
                offset = sign * (m.groupValues[2].toInt() * 3600 + m.groupValues[3].toInt() * 60)
            }
        }
        return daysFromCivil(year, month, day) * 86_400L + hour * 3600L + minute * 60L + second - offset
    }

    /** Days since 1970-01-01 for a calendar date (no time zones, no Android classes). */
    private fun daysFromCivil(y0: Int, m: Int, d: Int): Long {
        val y = if (m <= 2) y0 - 1 else y0
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val doy = (153 * (m + (if (m > 2) -3 else 9)) + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097L + doe - 719_468L
    }

    // ---- The scanner: tags and text, nothing more ----

    private val ZONE = Regex("""^([+-])(\d{2}):?(\d{2})""")

    private sealed class Token {
        class Text(val text: String) : Token()
        class Open(val name: String, val attrs: Map<String, String>, val selfClosing: Boolean) : Token()
        class Close(val name: String) : Token()
        /** A comment, `<?...?>` or declaration passed over (never handed out). */
        object Skip : Token()
    }

    private class LimitReached : RuntimeException()

    private class Scanner(private val input: Reader, private val maxChars: Long) {
        private val buf = CharArray(16_384)
        private var len = 0
        private var pos = 0
        var read = 0L
            private set
        private var peeked = -2

        private fun nextChar(): Int {
            if (peeked != -2) { val c = peeked; peeked = -2; return c }
            if (pos >= len) {
                len = input.read(buf, 0, buf.size)
                pos = 0
                if (len <= 0) { len = 0; return -1 }
            }
            read++
            if (read > maxChars) throw LimitReached()
            return buf[pos++].code
        }

        private fun peek(): Int { if (peeked == -2) peeked = nextChar(); return peeked }

        /** The next token; comments, `<?...?>` and declarations are passed over in a loop (thousands in a row never deepen the stack). */
        fun next(): Token? {
            while (true) {
                val t = step()
                if (t !== Token.Skip) return t
            }
        }

        private fun step(): Token? {
            val c = nextChar()
            if (c < 0) return null
            if (c != '<'.code) {
                val sb = StringBuilder()
                sb.append(c.toChar())
                while (true) {
                    val n = peek()
                    if (n < 0 || n == '<'.code) break
                    sb.append(nextChar().toChar())
                    if (sb.length > 65_536) break
                }
                return Token.Text(decode(sb.toString()))
            }
            // A tag, a comment, a declaration or CDATA.
            when (peek()) {
                '!'.code -> {
                    nextChar()
                    val start = StringBuilder()
                    while (start.length < 7) { val n = peek(); if (n < 0 || n == '>'.code) break; start.append(nextChar().toChar()); if (start.toString() == "--" || start.toString() == "[CDATA[") break }
                    return when (start.toString()) {
                        "--" -> { skipUntil("-->"); Token.Skip }
                        "[CDATA[" -> Token.Text(readUntil("]]>"))
                        else -> { skipDeclaration(); Token.Skip }      // DOCTYPE and the like: skipped, never read
                    }
                }
                '?'.code -> { skipUntil("?>"); return Token.Skip }
                '/'.code -> {
                    nextChar()
                    val name = readName()
                    skipUntil(">")
                    return Token.Close(name)
                }
            }
            val name = readName()
            val attrs = HashMap<String, String>()
            var selfClosing = false
            while (true) {
                skipSpaces()
                val n = peek()
                if (n < 0) break
                if (n == '>'.code) { nextChar(); break }
                if (n == '/'.code) { nextChar(); if (peek() == '>'.code) { nextChar(); selfClosing = true; break }; continue }
                val key = readName()
                if (key.isEmpty()) { nextChar(); continue }
                skipSpaces()
                if (peek() == '='.code) {
                    nextChar(); skipSpaces()
                    val q = peek()
                    val value = if (q == '"'.code || q == '\''.code) {
                        nextChar()
                        val sb = StringBuilder()
                        while (true) { val ch = nextChar(); if (ch < 0 || ch == q) break; if (sb.length < 4_096) sb.append(ch.toChar()) }
                        sb.toString()
                    } else readName()
                    if (attrs.size < 32) attrs[key] = decode(value)
                }
            }
            return Token.Open(name, attrs, selfClosing)
        }

        private fun readName(): String {
            val sb = StringBuilder()
            while (true) {
                val n = peek()
                if (n < 0 || n.toChar().isWhitespace() || n == '>'.code || n == '/'.code || n == '='.code || n == '<'.code) break
                sb.append(nextChar().toChar())
                if (sb.length > 64) break
            }
            return sb.toString().substringAfter(':').lowercase()
        }

        private fun skipSpaces() { while (true) { val n = peek(); if (n < 0 || !n.toChar().isWhitespace()) break; nextChar() } }

        /** How much of [end] is matched after [c] ([matched] before): the longest start of [end] ending here, so "--->" still closes a comment and "]]]>" a CDATA part. */
        private fun advance(end: String, matched: Int, c: Int): Int {
            if (c == end[matched].code) return matched + 1
            var k = matched
            while (k > 0) {
                k--
                if (c == end[k].code && end.regionMatches(0, end, matched - k, k)) return k + 1
            }
            return 0
        }

        private fun skipUntil(end: String) {
            var matched = 0
            while (true) {
                val c = nextChar()
                if (c < 0) return
                matched = advance(end, matched, c)
                if (matched == end.length) return
            }
        }

        private fun readUntil(end: String): String {
            val sb = StringBuilder()
            var matched = 0
            while (true) {
                val c = nextChar()
                if (c < 0) break
                if (sb.length < 65_536) sb.append(c.toChar())
                matched = advance(end, matched, c)
                if (matched == end.length) { sb.setLength(maxOf(0, sb.length - end.length)); break }
            }
            return sb.toString()
        }

        /** A `<!DOCTYPE ...>` (with its inner `[...]` part, if any) is skipped whole: nothing in it is ever used. */
        private fun skipDeclaration() {
            var depth = 0
            while (true) {
                val c = nextChar()
                if (c < 0) return
                if (c == '['.code) depth++
                else if (c == ']'.code) depth--
                else if (c == '>'.code && depth <= 0) return
            }
        }
    }

    /** The standard entities and numbered characters; anything else is left as it is (never looked up). */
    fun decode(s: String): String {
        if ('&' !in s) return s
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '&') { out.append(c); i++; continue }
            val end = s.indexOf(';', i)
            if (end < 0 || end - i > 10) { out.append(c); i++; continue }
            val name = s.substring(i + 1, end)
            val rep: String? = when {
                name == "amp" -> "&"
                name == "lt" -> "<"
                name == "gt" -> ">"
                name == "quot" -> "\""
                name == "apos" -> "'"
                name.startsWith("#x") || name.startsWith("#X") -> name.substring(2).toIntOrNull(16)?.let(::codePoint)
                name.startsWith("#") -> name.substring(1).toIntOrNull()?.let(::codePoint)
                else -> null
            }
            if (rep == null) { out.append(c); i++ } else { out.append(rep); i = end + 1 }
        }
        return out.toString()
    }

    private fun codePoint(cp: Int): String? =
        if (cp in 1..0x10FFFF && cp !in 0xD800..0xDFFF) String(Character.toChars(cp)) else null
}
