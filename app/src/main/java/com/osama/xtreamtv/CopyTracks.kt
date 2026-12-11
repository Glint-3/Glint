package com.osama.xtreamtv

import android.content.Context
import java.util.Locale

/**
 * What is really inside a copy of a film (owner, 20 Nov: "Unknown" and "Several languages" say
 * nothing): its sound languages and its picture height, read from the start of the file itself,
 * not from the provider's words. Read once per copy, kept in the one library (store
 * `copy_tracks`, by playlist, type and id), and used by the title page's quick choices.
 *
 * Reading opens the copy like the player does, only for its track list (the first seconds of
 * the file, a few hundred KB), so it counts as one connection to the provider for that moment:
 * the title page reads one copy at a time, only while it is on screen (never during playback).
 */
object CopyTracks {

    /**
     * [audio]: its sound tracks' languages; [subtitles]: its subtitle tracks' languages, as shown.
     * [confirmed]: what a subtitle track's own words showed, by the name the file gave it (see
     * [confirmSubtitle]): it outlives every later reading of the file.
     */
    class Tracks(val height: Int, val audio: List<String>, val subtitles: List<String> = emptyList(), val confirmed: Map<String, String> = emptyMap(),
        /**
         * False for a reading kept by an earlier reader (it could not see every kind of subtitle).
         * Such a reading is still USED everywhere; only the title's own page reads its copies once
         * more, behind what it already shows. Throwing old readings away emptied the hero's
         * language and quality chips and made every screen read files again (the TV, 21 Nov).
         */
        val current: Boolean = true,
        /**
         * True when this came from the provider's own details, not from the file (22 Nov: on the
         * providers that give them, details named the height for 9 titles in 10 and agreed with
         * the file every time). They name one sound and never the subtitles: [subtitles] is then
         * "not known", not "none", and the file is not opened for the height and sound again.
         */
        val fromDetails: Boolean = false)

    /** Details given by a provider this run, and answers that were empty: a provider that gives none is not asked again. */
    @Volatile private var detailsGiven = 0
    @Volatile private var detailsEmpty = 0
    private var detailsFor: String? = null

    /**
     * Files that did not open this run, and when: not opened again for [RETRY_READ_MS] (review,
     * 22 Nov: a copy whose file gave nothing was opened again on every visit, about 2 MB each
     * time on the provider that only its files describe).
     */
    private val readFailedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    const val RETRY_READ_MS = 30 * 60_000L
    /** At most this many files are opened for one visit of a title's page: the copy about to play first. */
    const val FILES_PER_VISIT = 2

    fun readFailed(context: Context, item: StreamItem, now: Long = System.currentTimeMillis()) { readFailedAt[key(context, item)] = now }

    fun mayRead(context: Context, item: StreamItem, now: Long = System.currentTimeMillis()): Boolean =
        readFailedAt[key(context, item)]?.let { now - it >= RETRY_READ_MS } ?: true

    /**
     * The files to open on one visit, in order ([ids]: the copies not known yet, [play]: the copy
     * about to play): that copy first, then the others, [FILES_PER_VISIT] in all. Rules only.
     */
    fun readOrder(ids: List<String>, play: String?, limit: Int = FILES_PER_VISIT): List<String> =
        (listOfNotNull(play?.takeIf { it in ids }) + ids.filter { it != play }).take(limit)

    /** False once a playlist's provider has answered several times with nothing about the picture. */
    fun detailsWorthAsking(context: Context): Boolean {
        val pl = Prefs(context).activeId
        if (pl != detailsFor) { detailsFor = pl; detailsGiven = 0; detailsEmpty = 0 }
        return detailsGiven > 0 || detailsEmpty < 3
    }

    /**
     * What the provider's details said of this copy. Kept only where the file itself has not been
     * read: a file's own answer is never replaced by it. Returns true when it said anything.
     */
    fun saveDetails(context: Context, item: StreamItem, height: Int, sound: String?): Boolean {
        detailsWorthAsking(context)
        if (height <= 0 && sound == null) { detailsEmpty++; return false }
        detailsGiven++
        val before = known(context, item)
        if (before != null && !before.fromDetails) return true
        store(context, item, Tracks(height, listOfNotNull(sound), fromDetails = true))
        return true
    }

    private const val STORE = "copy_tracks"

    /**
     * A subtitle track whose file does not say its language (21 Nov: Game of Thrones 1080p carries
     * Arabic subtitles this way). Offered under this word until its first words show the language.
     */
    const val UNNAMED = "Subtitles"

    /**
     * An unnamed track whose words turned out to be in letters that name no language for sure
     * (Latin, Cyrillic): still offered, no longer turned on by itself for an Arabic household.
     */
    const val OTHER = "Other language"

    /** What the lists and the pill say for a subtitle name: an unnamed track reads "On" until its words name it. */
    fun shown(name: String) = if (name == UNNAMED) "On" else name

    /** The languages [languageByLetters] can tell for sure. */
    val BY_LETTERS = setOf("Arabic", "Hebrew", "Greek", "Thai", "Korean", "Japanese")

    /** A text track the player adds to TS video "in case": empty almost always, never offered. */
    private fun emptyCaptions(f: androidx.media3.common.Format) =
        (f.sampleMimeType == androidx.media3.common.MimeTypes.APPLICATION_CEA608 || f.sampleMimeType == androidx.media3.common.MimeTypes.APPLICATION_CEA708) &&
            f.language == null && f.label == null

    /**
     * The name a subtitle track goes by before a word of it is seen: its language, else what its own
     * name says ("Arabic", "عربي"), else [UNNAMED]; null for the empty captions track. The first
     * answer only: the track's words decide ([confirmSubtitle]).
     */
    fun subtitleName(f: androidx.media3.common.Format): String? =
        languageName(f.language) ?: languageInLabel(f.label) ?: if (emptyCaptions(f)) null else UNNAMED

    /** A language written in a track's name by hand: "Arabic", "ARA", "عربي", "English subs", "Français". */
    fun languageInLabel(label: String?): String? {
        val l = label?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            "arab" in l || "عرب" in l || Regex("(^|[^a-z])(ara|ar)([^a-z]|$)").containsMatchIn(l) -> "Arabic"
            "engl" in l || "نجليز" in l || Regex("(^|[^a-z])(eng|en)([^a-z]|$)").containsMatchIn(l) -> "English"
            "french" in l || "fran" in l || "فرنس" in l || Regex("(^|[^a-z])(fre|fra|fr)([^a-z]|$)").containsMatchIn(l) -> "French"
            else -> languageName(l)
        }
    }

    /**
     * The words of the subtitle track that goes by [name] were seen: [byWords] is what they are in,
     * and it is the answer kept from now on (owner, 21 Nov: the name first, the words make sure, the
     * words' answer is the saved one). A name the words contradict falls back to [UNNAMED].
     */
    fun confirmSubtitle(context: Context, item: StreamItem, name: String, byWords: String) {
        val t = known(context, item) ?: return
        val shown = t.confirmed[name] ?: name
        if (shown == byWords && t.confirmed[name] == byWords) return
        val subs = (if (shown in t.subtitles) t.subtitles.map { if (it == shown) byWords else it } else t.subtitles + byWords).distinct()
        store(context, item, Tracks(t.height, t.audio, subs, t.confirmed + (name to byWords)))
    }

    /**
     * The language [text] is written in, when its letters alone say so for sure: "Arabic", "Hebrew",
     * "Greek", "Thai", "Korean", "Japanese". "" when the letters are clearly another alphabet whose
     * language cannot be told (Latin: English or French?; Cyrillic; Arabic letters with Persian or
     * Urdu ones among them), null when there is too little to tell. Only these recognised languages
     * are ever learned from words (owner, 21 Nov); for the rest the file's name stays the answer.
     */
    fun languageByLetters(text: CharSequence): String? {
        var letters = 0
        var arabic = 0; var farsiUrdu = 0; var hebrew = 0; var greek = 0; var thai = 0; var hangul = 0; var kana = 0
        for (c in text) {
            if (!c.isLetter()) continue
            letters++
            val u = c.code
            when {
                // Letters Persian and Urdu add to the Arabic alphabet: with them it is not Arabic for sure.
                u == 0x067E || u == 0x0686 || u == 0x0698 || u == 0x06AF || u == 0x0679 || u == 0x0688 || u == 0x0691 || u == 0x06BA || u == 0x06D2 -> { arabic++; farsiUrdu++ }
                u in 0x0600..0x06FF || u in 0x0750..0x077F -> arabic++
                u in 0x0590..0x05FF -> hebrew++
                u in 0x0370..0x03FF -> greek++
                u in 0x0E00..0x0E7F -> thai++
                u in 0xAC00..0xD7AF || u in 0x1100..0x11FF -> hangul++
                u in 0x3040..0x30FF -> kana++
            }
        }
        if (letters < 3) return null
        fun most(n: Int) = n * 2 > letters
        return when {
            most(arabic) -> if (farsiUrdu == 0) "Arabic" else ""
            most(hebrew) -> "Hebrew"
            most(greek) -> "Greek"
            most(thai) -> "Thai"
            most(hangul) -> "Korean"
            kana >= 2 -> "Japanese"
            arabic + hebrew + greek + thai + hangul + kana == 0 -> ""
            else -> null
        }
    }

    private val memory = java.util.concurrent.ConcurrentHashMap<String, Tracks>()

    /**
     * The language printed on a copy's picture, as the viewer said it ("Arabic"), or null. The app
     * cannot see a picture's own subtitles; the viewer says it once and the copy keeps it. For a
     * series the copy is the whole series entry: every episode of it.
     */
    fun onPicture(context: Context, item: StreamItem): String? =
        runCatching { Stores.open(context.applicationContext, STORE).getString("pic:" + key(context, item), null) }.getOrNull()

    fun markOnPicture(context: Context, item: StreamItem, language: String?) {
        val k = "pic:" + key(context, item)
        runCatching { Stores.open(context.applicationContext, STORE).edit().apply { if (language == null) remove(k) else putString(k, language) }.apply() }
    }

    private fun key(context: Context, item: StreamItem) = "${Prefs(context).activeId ?: "legacy"}:${item.type.name}:${item.id}"

    /** A fourth part names the reader: "2" = Media3 1.10, which reads subtitle kinds the first could not. */
    private fun encode(t: Tracks) = "${t.height}|${t.audio.joinToString(",")}|${t.subtitles.joinToString(",")}|${if (t.fromDetails) "d" else "3"}|${t.confirmed.entries.joinToString(",") { "${it.key}=${it.value}" }}"

    private fun decode(s: String): Tracks? {
        val parts = s.split('|', limit = 5)
        if (parts.size < 2) return null
        val h = parts.getOrNull(0)?.toIntOrNull() ?: return null
        fun list(i: Int) = parts.getOrNull(i)?.split(',')?.filter { it.isNotBlank() }.orEmpty()
        val confirmed = list(4).mapNotNull { e -> e.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        // "3": the reader that also offers subtitle tracks with no language named.
        // "d": said by the provider's details, the file not opened.
        return Tracks(h, list(1), list(2), confirmed, current = parts.getOrNull(3) == "3", fromDetails = parts.getOrNull(3) == "d")
    }

    /** What was read for this copy before, or null. */
    fun known(context: Context, item: StreamItem): Tracks? {
        val k = key(context, item)
        memory[k]?.let { return it }
        val saved = runCatching { Stores.open(context, STORE).getString(k, null) }.getOrNull()?.let(::decode) ?: return null
        memory[k] = saved
        return saved
    }

    /**
     * What was read from this copy's file, or seen by the player that plays it. What its subtitles'
     * words showed before is kept over the names read again.
     */
    fun save(context: Context, item: StreamItem, t: Tracks) {
        val conf = known(context, item)?.confirmed.orEmpty() + t.confirmed
        val subs = t.subtitles.map { conf[it] ?: it }.distinct()
        store(context, item, Tracks(t.height, t.audio, subs, conf))
    }

    private fun store(context: Context, item: StreamItem, t: Tracks) {
        val app = context.applicationContext
        val k = key(app, item)
        if (memory[k]?.let { it.height == t.height && it.audio == t.audio && it.subtitles == t.subtitles && it.confirmed == t.confirmed && it.fromDetails == t.fromDetails } == true) return
        memory[k] = t
        runCatching { Stores.open(app, STORE).edit().putString(k, encode(t)).apply() }
        if (t.height > 0) Versions.noteHeight(app, item.type, item.id, t.height)
    }

    /** A language code from a file ("eng", "fr", "ara") as a name ("English"); null when it says nothing. */
    fun languageName(code: String?): String? {
        val c = code?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() && it != "und" && it != "unknown" && it != "mul" } ?: return null
        val name = Locale(c).getDisplayLanguage(Locale.ENGLISH)
        return name.takeIf { it.isNotBlank() && !it.equals(c, ignoreCase = true) }
    }

    /**
     * Reads a copy's tracks from its file ([url]) and keeps them; null when the file did not
     * answer in time. Call off the screen's thread; cancelling stops the reading.
     */
    suspend fun read(context: Context, item: StreamItem, url: String): Tracks? {
        val app = context.applicationContext
        // pe3: only when the account has a connection free; else the guess stays for now.
        if (!Streams.tryOpen(Streams.Kind.READER)) {
            if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintNet", "open file: skipped, connections in use (${Streams.inUse()})")
            return null
        }
        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintNet", "open file")
        val groups = try { kotlinx.coroutines.withTimeoutOrNull(15_000) {
            kotlinx.coroutines.suspendCancellableCoroutine<androidx.media3.exoplayer.source.TrackGroupArray?> { cont ->
                val factory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(PlaybackTuning.http(8_000, 8_000))
                // Media3 1.9 and later: the reader is its own piece (media3-inspector) and is closed when
                // done or cancelled, which lets go of the provider's connection at once.
                val reader = androidx.media3.inspector.MetadataRetriever.Builder(app, androidx.media3.common.MediaItem.fromUri(url)).setMediaSourceFactory(factory).build()
                val future = reader.retrieveTrackGroups()
                cont.invokeOnCancellation { future.cancel(true); runCatching { reader.close() } }
                future.addListener({
                    val got = runCatching { future.get() }.getOrNull()
                    runCatching { reader.close() }
                    cont.resumeWith(Result.success(got))
                }, Runnable::run)
            }
        } } finally { Streams.close(Streams.Kind.READER) } ?: return null
        var height = 0
        val audio = ArrayList<String>()
        val subtitles = ArrayList<String>()
        for (i in 0 until groups.length) {
            val group = groups[i]
            for (j in 0 until group.length) {
                val f = group.getFormat(j)
                val mime = f.sampleMimeType ?: f.containerMimeType
                when {
                    androidx.media3.common.MimeTypes.isVideo(mime) -> Versions.pictureHeight(f.width, f.height).let { if (it > height) height = it }
                    androidx.media3.common.MimeTypes.isAudio(mime) -> languageName(f.language)?.let { if (it !in audio) audio.add(it) }
                    androidx.media3.common.MimeTypes.getTrackType(mime) == androidx.media3.common.C.TRACK_TYPE_TEXT -> {
                        if (BuildConfig.GLINT_TEST) android.util.Log.i("GlintTitle", "file subtitle: language ${f.language}, name ${f.label}, kind ${f.codecs ?: mime}")
                        subtitleName(f)?.let { if (it !in subtitles) subtitles.add(it) }
                    }
                }
            }
        }
        // What an unnamed subtitle track's words showed before outlives this reading (review, 22 Nov:
        // a file read again dropped it and the track went back to "language not named").
        val conf = known(app, item)?.confirmed.orEmpty()
        val t = Tracks(height, audio, subtitles.map { conf[it] ?: it }.distinct(), conf)
        val k = key(app, item)
        memory[k] = t
        runCatching { Stores.open(app, STORE).edit().putString(k, encode(t)).apply() }
        if (height > 0) Versions.noteHeight(app, item.type, item.id, height)
        Diag.log("tracks", "a copy read: ${height}p, ${audio.size} sound languages")
        return t
    }
}
