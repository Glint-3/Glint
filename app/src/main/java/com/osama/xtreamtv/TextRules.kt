package com.osama.xtreamtv

import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/**
 * One place for how text is compared, sorted and searched (Foundations fd12), so a name behaves the
 * same on every screen. English, Arabic and Turkish are the languages it is tuned for; other
 * languages get lower case and no accents.
 *
 * - [fold]: the form two texts are compared in ("İstanbul", "ISTANBUL" and "istanbul" are one).
 * - [sortKey], [compare], [sorted]: A to Z ("The", "A", "An" and "ال" in front not counted; 2 before 10).
 * - [letterOf]: the letter a name is filed under in the letters strip.
 * - [matches], [score], [search]: the search rule and the order of its results.
 *
 * Give it the clean name ([Versions.clean] or [Versions.shownName]): a provider's "[4K]" or "EN - "
 * in front is not removed here.
 *
 * No Android classes: the unit tests run it on any computer (`TextRulesTest`).
 */
object TextRules {
    /** "1 movie", "1,204 movies". */
    fun counted(n: Int, one: String, many: String = one + "s"): String = "%,d %s".format(n, if (n == 1) one else many)


    // ---- Direction ------------------------------------------------------------------------------

    /**
     * One line of facts in a fixed left to right order. An Arabic name keeps its own direction inside
     * it and cannot pull the numbers beside it around ("16:00 – 18:00" turned over next to an Arabic
     * name). Lines with no right-to-left letter come back exactly as they were.
     */
    fun line(parts: List<String>): String {
        val plain = parts.joinToString("  ·  ")
        if (!rightToLeft(plain)) return plain
        return "‎" + parts.joinToString("  ·  ") { own(it) } + "‎"
    }

    /** [part] with its own direction, for a place inside a left to right line. */
    fun own(part: String): String = if (rightToLeft(part)) "⁨$part⁩" else part

    private fun rightToLeft(s: String) = s.any { it in '֐'..'ࣿ' || it in 'יִ'..'﷿' || it in 'ﹰ'..'ﻼ' }

    // ---- Comparing ------------------------------------------------------------------------------

    /**
     * [text] as it is compared and searched: lower case, accents removed (é -> e, ş -> s, ğ -> g),
     * the Turkish İ and ı as i, Arabic without its small marks and stretch line, every alef as ا,
     * ى as ي, ة as ه, Arabic digits as 0 to 9, "&" as "and", apostrophes dropped ("Ocean's" ->
     * "oceans"), every other sign a single space. Never shown on screen.
     */
    fun fold(text: String): String {
        folds[text]?.let { return it }
        val folded = foldNow(text)
        if (folds.size >= cacheLimit) folds.clear()
        folds[text] = folded
        return folded
    }

    /** True when two texts are the same once folded ("Amélie" and "AMELIE"). */
    fun same(a: String, b: String): Boolean = a == b || fold(a) == fold(b)

    // ---- Sorting --------------------------------------------------------------------------------

    /**
     * What a name is ordered by in "A to Z". The plain order of these keys is the app's order:
     * numbers first and by value (2, 10, 101), then A to Z, then the Arabic names. "The ", "A ",
     * "An " and "ال" in front are not counted. A name with Arabic in it is ordered by its Arabic
     * part ("Bayoumi Afandi بيومي افندي" stands under ب), as the letters strip did before.
     */
    fun sortKey(name: String): String {
        keys[name]?.let { return it }
        val key = sortKeyNow(folds[name] ?: foldNow(name))
        if (keys.size >= cacheLimit) keys.clear()
        keys[name] = key
        return key
    }

    /** A to Z for two names; the same key falls back to the names themselves, so the order never changes between runs. */
    fun compare(a: String, b: String): Int {
        val c = sortKey(a).compareTo(sortKey(b))
        return if (c != 0) c else a.compareTo(b)
    }

    /** [items] in A to Z by [name]. Each key is worked out once, whatever the list's length. */
    inline fun <T> sorted(items: List<T>, name: (T) -> String): List<T> {
        val keyed = ArrayList<Keyed<T>>(items.size)
        for (item in items) { val n = name(item); keyed.add(Keyed(sortKey(n), n, item)) }
        keyed.sort()
        return keyed.map { it.item }
    }

    class Keyed<T>(val key: String, val name: String, val item: T) : Comparable<Keyed<T>> {
        override fun compareTo(other: Keyed<T>): Int {
            val c = key.compareTo(other.key)
            return if (c != 0) c else name.compareTo(other.name)
        }
    }

    // ---- The letters strip ----------------------------------------------------------------------

    /** The strip's sets, in order. */
    val LATIN_LETTERS: List<String> = ('A'..'Z').map { it.toString() }
    val ARABIC_LETTERS: List<String> =
        "ابتثجحخدذرزسشصضطظعغفقكلمنهوي".map { it.toString() }
    const val OTHER_LETTER = "#"

    /**
     * The letter [name] is filed under: A to Z, one of the 28 Arabic letters, or "#" for numbers,
     * signs and other alphabets. Always the first letter of [sortKey], so the strip and the A to Z
     * order can never disagree ("The Godfather" is under G, "Çukur" under C, "الرسالة" under ر).
     */
    fun letterOf(name: String): String {
        val key = sortKey(name)
        if (key.isEmpty()) return OTHER_LETTER
        val c = key[0]
        if (c in 'a'..'z') return LATIN_LETTERS[c - 'a']
        if (c < '؀') return OTHER_LETTER
        // The hamza forms and the Persian letters, under the letter they are read as.
        val filed = when (c) {
            'ء' -> 'ا'; 'ؤ' -> 'و'; 'ئ' -> 'ي'
            'گ' -> 'ك'; 'پ' -> 'ب'; 'چ' -> 'ج'; 'ژ' -> 'ز'
            else -> c
        }
        val at = ARABIC_ORDER.indexOf(filed)
        return if (at >= 0) ARABIC_LETTERS[at] else OTHER_LETTER
    }

    // ---- Searching ------------------------------------------------------------------------------

    /** How well a name answers a search, best first. [NONE] is no match. */
    const val NONE = 0
    /** The typed text is somewhere inside the name ("father" in "The Godfather", "spiderman" in "Spider-Man"). */
    const val INSIDE = 1
    /** Every typed word starts a word of the name, in any order ("way spider" in "Spider-Man: No Way Home"). */
    const val WORD = 2
    /** The name starts with the typed text ("godf" for "The Godfather": the article is not counted). */
    const val STARTS = 3
    /** The name is the typed text. */
    const val EXACT = 4

    /** What was typed, folded once: make it once per search, not once per name. */
    class Query internal constructor(
        /** The typed text, folded. */
        val text: String,
        val words: List<String>,
        internal val squeezed: List<String>,
    ) {
        val isEmpty: Boolean get() = words.isEmpty()
    }

    fun query(typed: String): Query {
        val text = foldNow(typed)
        val words = if (text.isEmpty()) emptyList() else text.split(' ')
        // (For the "inside" level: "s w a t" in a name answers "swat", "spider man" answers "spiderman".)
        return Query(text, words, words.filter { it.length >= 3 })
    }

    /** The search rule: every word of [query] starts a word of [name], in any order. */
    fun matches(query: Query, name: String): Boolean = !query.isEmpty && wordStarts(query, fold(name))

    fun matches(query: String, name: String): Boolean = matches(lastQuery(query), name)

    /** [EXACT], [STARTS], [WORD], [INSIDE] or [NONE]: order the results by it, highest first. */
    fun score(query: Query, name: String): Int = scoreFolded(query, fold(name))

    /** [score] for a name folded already ([fold]): Search's names, folded once when Search opens. */
    fun scoreFolded(query: Query, f: String): Int {
        if (query.isEmpty) return NONE
        if (f.isEmpty()) return NONE
        val q = query.text
        val bare = articleEnd(f, 0)
        if (f.startsWith(q)) return if (f.length == q.length) EXACT else STARTS
        if (bare > 0 && f.startsWith(q, bare)) return if (f.length - bare == q.length) EXACT else STARTS
        if (wordStarts(query, f)) return WORD
        var squeezed: String? = null
        for (w in query.words) {
            if (f.contains(w)) continue
            if (w.length < 3) return NONE
            val s = squeezed ?: f.replace(" ", "").also { squeezed = it }
            if (!s.contains(w)) return NONE
        }
        return INSIDE
    }

    fun score(query: String, name: String): Int = score(lastQuery(query), name)

    /** The better of a title's two names (the provider's and the official one). */
    fun score(query: Query, name: String, otherName: String?): Int {
        val a = score(query, name)
        if (a == EXACT || otherName == null || otherName == name) return a
        return maxOf(a, score(query, otherName))
    }

    /**
     * [items] that answer [typed], best first: the exact name, names starting with it, names with
     * every word at a word's start, then (when [inside]) names with the text inside. Inside one
     * level the list's own order is kept. [otherName] is a title's second name, if it has one.
     */
    inline fun <T> search(
        items: List<T>, typed: String, inside: Boolean = true,
        name: (T) -> String, otherName: (T) -> String? = { null },
    ): List<T> {
        val q = query(typed)
        if (q.isEmpty) return emptyList()
        val levels = arrayOfNulls<ArrayList<T>>(EXACT + 1)
        var found = 0
        for (item in items) {
            val s = score(q, name(item), otherName(item))
            if (s == NONE || (s == INSIDE && !inside)) continue
            (levels[s] ?: ArrayList<T>().also { levels[s] = it }).add(item)
            found++
        }
        val out = ArrayList<T>(found)
        for (s in EXACT downTo INSIDE) levels[s]?.let { out.addAll(it) }
        return out
    }

    // ---- Memory ---------------------------------------------------------------------------------

    /**
     * The most names kept folded, and the most kept with their sort key (two stores). A whole
     * library must fit (20,000+ movies and 7,000+ series, searched together), or every search
     * would fold every name again. A full store is emptied and fills again: nothing is ever wrong,
     * only slower once. About 5 MB each when full.
     */
    @Volatile var cacheLimit = 40_000

    /** Lets the memory go (the playlist changed, the TV is short of memory). */
    fun clearCache() { folds.clear(); keys.clear() }

    /** How many names are kept right now (for tests and the diagnostics report). */
    fun cached(): Int = maxOf(folds.size, keys.size)

    private val folds = ConcurrentHashMap<String, String>()
    private val keys = ConcurrentHashMap<String, String>()
    @Volatile private var last: Pair<String, Query>? = null

    private fun lastQuery(typed: String): Query {
        last?.let { if (it.first == typed) return it.second }
        return query(typed).also { last = typed to it }
    }

    // ---- How it is done -------------------------------------------------------------------------

    private const val ARABIC_ORDER = "ابتثجحخدذرزسشصضطظعغفقكلمنهوي"
    private const val ALEF = 'ا'
    private const val LAM = 'ل'

    /** Latin letters with accents (À to ɏ), each as the plain letters it folds to; null for a sign. Made once. */
    private val LATIN: Array<String?> = Array(0x250 - 0xC0) { i ->
        val c = (0xC0 + i).toChar()
        when {
            !Character.isLetter(c) -> null
            c == 'ı' -> "i"                              // ı, the Turkish dotless i
            c == 'ß' -> "ss"                             // ß
            c == 'Æ' || c == 'æ' -> "ae"
            c == 'Œ' || c == 'œ' -> "oe"
            c == 'Ø' || c == 'ø' -> "o"
            c == 'Đ' || c == 'đ' -> "d"
            c == 'Ł' || c == 'ł' -> "l"
            c == 'Ħ' || c == 'ħ' -> "h"
            else -> plainLetter(c)
        }
    }

    /** One letter without its accent, in lower case (İ -> i, Ş -> s). The slow way: only for the table and rare letters. */
    private fun plainLetter(c: Char): String {
        val parts = Normalizer.normalize(c.toString(), Normalizer.Form.NFD)
        val sb = StringBuilder(parts.length)
        for (p in parts) if (Character.getType(p) != Character.NON_SPACING_MARK.toInt()) sb.append(Character.toLowerCase(p))
        return sb.toString()
    }

    /** Where the folded text is written: signs become one space between words, never at either end. */
    private class Out(size: Int) {
        val sb = StringBuilder(size)
        var gap = false
        fun put(c: Char) {
            if (gap) { if (sb.isNotEmpty()) sb.append(' '); gap = false }
            sb.append(c)
        }
        fun put(s: String) { for (c in s) put(c) }
    }

    /** [fold] without the memory (the tests time this one). */
    internal fun foldNow(text: String): String {
        val out = Out(text.length + 2)
        for (c in text) foldChar(c, out)
        return out.sb.toString()
    }

    private fun foldChar(c: Char, out: Out) {
        when {
            c < '\u0080' -> when {
                c in 'a'..'z' || c in '0'..'9' -> out.put(c)
                c in 'A'..'Z' -> out.put(c + 32)
                c == '\'' || c == '`' -> {}
                c == '&' -> { out.gap = true; out.put("and"); out.gap = true }
                else -> out.gap = true
            }
            c < 'À' -> if (Character.isLetterOrDigit(c)) out.put(Character.toLowerCase(c)) else if (c != '­' && c != '´') out.gap = true
            c < 'ɐ' -> LATIN[c.code - 0xC0]?.let { out.put(it) } ?: run { out.gap = true }
            c in '؀'..'ۿ' -> when (c) {
                'آ', 'أ', 'إ', 'ٱ', 'ٲ', 'ٳ', 'ٵ' -> out.put(ALEF)   // آ أ إ ٱ
                'ى', 'ی' -> out.put('ي')                                                 // ى and the Persian ی as ي
                'ة' -> out.put('ه')                                                           // ة as ه
                'ک' -> out.put('ك')                                                           // the Persian ک as ك
                'ـ' -> {}                                                                          // the stretch line (tatweel)
                else -> foldOther(c, out)
            }
            else -> foldOther(c, out)
        }
    }

    private fun foldOther(c: Char, out: Out) {
        val type = Character.getType(c)
        when {
            // Accents and Arabic marks written as their own sign, and the unseen direction marks.
            type == Character.NON_SPACING_MARK.toInt() || type == Character.ENCLOSING_MARK.toInt() || type == Character.FORMAT.toInt() -> {}
            Character.isDigit(c) -> out.put('0' + Character.digit(c, 10))
            c == '’' || c == '‘' || c == 'ʼ' || c == 'ʹ' -> {}                       // curly apostrophes
            !Character.isLetter(c) -> out.gap = true
            // Joined Arabic shapes and wide Latin letters: as the letters they stand for.
            c in 'ﬀ'..'﷿' || c in 'ﹰ'..'ﻼ' || c in 'Ａ'..'ｚ' -> {
                val plain = Normalizer.normalize(c.toString(), Normalizer.Form.NFKC)
                if (plain.length == 1 && plain[0] == c) out.put(Character.toLowerCase(c)) else for (p in plain) foldChar(p, out)
            }
            // Vietnamese and Greek letters with accents.
            c in 'Ḁ'..'῿' -> out.put(plainLetter(c))
            else -> out.put(Character.toLowerCase(c))
        }
    }

    private fun isArabicLetter(c: Char) = c in 'ء'..'ي' || c in 'ٮ'..'ۓ'

    /** How many letters of the folded text [f], from [at], are an article in front: "the ", "a ", "an ", or "ال" on a word of four letters or more. */
    private fun articleEnd(f: String, at: Int): Int {
        val left = f.length - at
        if (left < 3) return 0
        when (f[at]) {
            't' -> if (left > 4 && f.startsWith("the ", at)) return 4
            'a' -> {
                if (f[at + 1] == ' ') return 2
                if (left > 3 && f[at + 1] == 'n' && f[at + 2] == ' ') return 3
            }
            ALEF -> if (f[at + 1] == LAM) {
                val end = f.indexOf(' ', at).let { if (it < 0) f.length else it }
                if (end - at >= 4) return 2
            }
        }
        return 0
    }

    private fun sortKeyNow(f: String): String {
        var start = 0
        for (i in f.indices) if (isArabicLetter(f[i])) { start = i; break }
        start += articleEnd(f, start)
        val n = f.length
        val sb = StringBuilder(n - start + 4)
        var i = start
        while (i < n) {
            val c = f[i]
            if (c in '0'..'9') {
                // A number is ordered by its value: its length first (a sign that stands before
                // every letter and digit), then its digits, zeros in front dropped.
                var end = i
                while (end < n && f[end] in '0'..'9') end++
                var from = i
                while (from < end - 1 && f[from] == '0') from++
                sb.append((0x20 + minOf(end - from, 15)).toChar()).append(f, from, end)
                i = end
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    /** Every word of the query starts a word of [f] (folded). A word after "ال" counts as a start too: "رسالة" finds "الرسالة". */
    private fun wordStarts(query: Query, f: String): Boolean {
        for (w in query.words) {
            var i = f.indexOf(w)
            var found = false
            while (i >= 0) {
                if (i == 0 || f[i - 1] == ' ' || (i >= 2 && f[i - 1] == LAM && f[i - 2] == ALEF && (i == 2 || f[i - 3] == ' '))) { found = true; break }
                i = f.indexOf(w, i + 1)
            }
            if (!found) return false
        }
        return true
    }
}

/**
 * Search's top title: the highest [score], among those the highest [main], among those the first in the list. [main] cleans
 * names, so it is asked once, and only for the titles whose [score] is the highest.
 */
internal fun <T> bestOf(titles: List<T>, score: (T) -> Int, main: (T) -> Int): T? {
    val scores = titles.map(score)
    val high = scores.maxOrNull() ?: return null
    val led = titles.filterIndexed { i, _ -> scores[i] == high }
    return if (led.size == 1) led[0] else led.maxByOrNull(main)
}
