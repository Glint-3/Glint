package com.osama.xtreamtv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One saved Xtream login. Each playlist keeps its own favorites, progress and settings. */
data class Playlist(val id: String, val name: String, val base: String, val username: String, val password: String) {
    fun toAccount() = Account(base, username, password)

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("base", base).put("user", username).put("pass", password)
}

fun playlistFromJson(o: JSONObject): Playlist? {
    val id = o.str("id") ?: return null
    val base = o.str("base") ?: return null
    val user = o.str("user") ?: return null
    return Playlist(id, o.str("name") ?: base.substringAfter("://"), base, user, o.optString("pass", ""))
}

class Prefs(context: Context) {
    private val app = context.applicationContext
    private val global = app.getSharedPreferences("xtream", Context.MODE_PRIVATE)

    companion object {
        /**
         * The Movies and Series pages' rows that can be shown, hidden and moved (plan m13, owner 27 Nov: "arrange
         * series and movies"), in their first order. "new" is "New and well rated" on Movies, "New episodes" on Series.
         */
        val CATALOG_ROWS_MOVIE = listOf("continue", "my_list", "new", "top", "genres", "languages", "collections", "awards", "fresh", "gems", "categories")
        val CATALOG_ROWS_SERIES = listOf("new_episodes", "continue", "my_list", "new", "top", "genres", "languages", "awards", "fresh", "gems", "categories")
        fun catalogRowName(key: String, series: Boolean): String = when (key) {
            "new_episodes" -> "New episodes of your series"
            "continue" -> "Continue watching"
            "my_list" -> "My list"
            "new" -> if (series) "New episodes" else "New and well rated"
            "top" -> "Top 10 this week"
            "genres" -> "Browse by genre"
            "languages" -> "Browse by language"
            "collections" -> "Collections"
            "awards" -> "Award winners"
            "fresh" -> "Certified fresh"
            "gems" -> "Hidden gems"
            "categories" -> "Your categories"
            else -> key
        }

        /** Home rows that can be shown, hidden and moved, in their first order. */
        val HOME_ROWS = listOf("new", "fresh", "continue", "picked", "trending", "favorites", "top_movies", "top_series", "channels", "recent_movies", "recent_series")
        val HOME_ROW_NAMES = mapOf(
            "new" to "New episodes of your series",
            "fresh" to "New since your last visit",
            "continue" to "Continue watching",
            "picked" to "Picked for you",
            "trending" to "Top 10 this week",
            "favorites" to "My list",
            "top_movies" to "Top rated movies",
            "top_series" to "Top rated series",
            "channels" to "Favourite channels",
            "recent_movies" to "Recently added movies",
            "recent_series" to "Recently added series",
        )
        // The single login from before playlists existed keeps its data in the original file.
        private const val LEGACY_ID = "legacy"
        private val DATA_PREFIXES = listOf("favorites_", "continue", "pos_", "vod_hls", "formats")
        /**
         * The watched set is read, changed and written whole: the work-key backfill (a background
         * thread) and a mark made on screen take turns, so neither writes back an old copy (fd15:
         * a mark made or removed while the backfill ran could be lost).
         */
        private val WATCHED_LOCK = Any()

        /** (Starts with "continue": it moves, backs up and is cleared with the watching history.) */
        private const val WATCHED_SERIES = "continue_series"
        private const val WATCHED_SERIES_MAX = 60

        /** [list] with [s] noted: one line per series, the newest time wins, the newest [WATCHED_SERIES_MAX] stay. Plain; unit tested. */
        internal fun watchedSeriesWith(list: List<WatchedSeries>, s: WatchedSeries): List<WatchedSeries> {
            val old = list.firstOrNull { it.seriesId == s.seriesId }
            val now = if (old != null && old.at > s.at) old else s
            return (list.filter { it.seriesId != s.seriesId } + now).sortedByDescending { it.at }.take(WATCHED_SERIES_MAX)
        }

        // Read at every card that is drawn (the open playlist, the poster rule, the glow): kept in memory and
        // forgotten when the setting changes. Each look made a new Prefs and read the settings file's lock,
        // 8 to 12 times a card (code audit, 17 Dec).
        private val QUICK_LOCK = Any()
        @Volatile private var quickFile: android.content.SharedPreferences? = null
        @Volatile private var activeKnown = false
        @Volatile private var activeQuick: String? = null
        @Volatile private var officialQuick: Boolean? = null
        @Volatile private var glowQuick: Boolean? = null
        private val quickListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            synchronized(QUICK_LOCK) {
                if (key == null || key == "active") activeKnown = false
                if (key == null || key == "official_posters") officialQuick = null
                if (key == null || key == "poster_glow") glowQuick = null
            }
        }

        private fun quick(context: Context): android.content.SharedPreferences = quickFile ?: synchronized(QUICK_LOCK) {
            quickFile ?: context.applicationContext.getSharedPreferences("xtream", Context.MODE_PRIVATE).also {
                it.registerOnSharedPreferenceChangeListener(quickListener)
                quickFile = it
            }
        }

        /** The open playlist's id, without a new Prefs or a look at the settings file. */
        fun activeIdNow(context: Context): String? {
            if (activeKnown) return activeQuick
            val file = quick(context)
            synchronized(QUICK_LOCK) {
                val v = file.getString("active", null)
                activeQuick = v
                activeKnown = true
                return v
            }
        }

        /** Settings > Posters, as [officialPosters], kept in memory. */
        fun officialPostersNow(context: Context): Boolean {
            officialQuick?.let { return it }
            val file = quick(context)
            synchronized(QUICK_LOCK) { return file.getBoolean("official_posters", true).also { officialQuick = it } }
        }

        /** Settings > Look > Highlighted poster, as [posterGlow], kept in memory. */
        fun posterGlowNow(context: Context): Boolean {
            glowQuick?.let { return it }
            val file = quick(context)
            val light = Look.isLightDevice(context.applicationContext)
            synchronized(QUICK_LOCK) { return file.getBoolean("poster_glow", !light).also { glowQuick = it } }
        }

        private fun forgetQuick() = synchronized(QUICK_LOCK) { activeKnown = false; officialQuick = null; glowQuick = null }

        // Favourites and Continue watching, read from their saved text once and kept until the text changes:
        // pages asked for them again and again and each time the whole text was read anew (17 Dec).
        private val parsedLists = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Any>>()
    }

    /** Per-playlist storage for the active playlist. */
    private val sp get() = dataFile(activeId)

    private fun dataFile(id: String?) =
        if (id == null || id == LEGACY_ID) global else Stores.open(app, "playlist_$id")

    fun playlists(): List<Playlist> {
        migrateLegacyLogin()
        val text = global.getString("playlists", null) ?: return emptyList()
        return try {
            val arr = JSONArray(text)
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::playlistFromJson) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun savePlaylist(p: Playlist) {
        val list = playlists().toMutableList()
        val i = list.indexOfFirst { it.id == p.id }
        if (i >= 0) list[i] = p else list.add(p)
        writePlaylists(list)
    }

    fun deletePlaylist(id: String) {
        writePlaylists(playlists().filter { it.id != id })
        NameStore.forget(id)
        if (activeId == id) activeId = null
        if (global.getString("default_playlist", null) == id) defaultPlaylistId = null
        if (id == LEGACY_ID) {
            val e = global.edit()
            global.all.keys.filter { k -> DATA_PREFIXES.any { k.startsWith(it) } }.forEach { e.remove(it) }
            e.apply()
        } else {
            dataFile(id).edit().clear().apply()
        }
    }

    /** Playlist that opens straight away at start when there are several (null: ask). */
    var defaultPlaylistId: String?
        get() = global.getString("default_playlist", null)?.takeIf { id -> playlists().any { it.id == id } }
        set(value) = global.edit().putString("default_playlist", value).apply()

    /** The last good account check of a playlist, so it can open at once (checked again behind Home). */
    fun savedInfo(id: String): UserInfo? = runCatching {
        val o = org.json.JSONObject(global.getString("last_info_$id", null) ?: return null)
        val f = o.optJSONArray("formats")
        UserInfo(
            o.optBoolean("auth"), o.optString("status").ifEmpty { null }, o.optLong("exp").takeIf { it > 0 },
            o.optString("max").ifEmpty { null }, o.optString("active").ifEmpty { null },
            (0 until (f?.length() ?: 0)).map { f!!.optString(it) },
        )
    }.getOrNull()

    fun saveInfo(id: String, info: UserInfo) {
        val o = org.json.JSONObject().put("auth", info.auth).put("status", info.status.orEmpty()).put("exp", info.expDate ?: 0L)
            .put("max", info.maxConnections.orEmpty()).put("active", info.activeCons.orEmpty()).put("formats", org.json.JSONArray(info.formats))
        global.edit().putString("last_info_$id", o.toString()).apply()
    }

    var activeId: String?
        get() = activeIdNow(app)
        set(value) { global.edit().putString("active", value).apply(); forgetQuick() }

    val activePlaylist: Playlist? get() = activeId?.let { id -> playlists().firstOrNull { it.id == id } }

    val account: Account? get() = activePlaylist?.toAccount()

    private fun writePlaylists(list: List<Playlist>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        global.edit().putString("playlists", arr.toString()).apply()
    }

    private fun migrateLegacyLogin() {
        if (global.contains("playlists")) return
        val base = global.getString("base", null)
        val user = global.getString("user", null)
        val pass = global.getString("pass", null)
        if (base == null || user == null || pass == null) return
        writePlaylists(listOf(Playlist(LEGACY_ID, base.substringAfter("://"), base, user, pass)))
        global.edit().putString("active", LEGACY_ID).remove("base").remove("user").remove("pass").apply()
        forgetQuick()
    }

    /**
     * After an update: write down every setting's current value, so a later version that changes
     * a default can never change what this user already has. Runs once per app version.
     */
    fun pinSettings(versionCode: Int) {
        // 3.0: the Next episode card comes 1 minute before the end (owner, 23 Nov). Once, the old
        // pinned 30 seconds moves to 60; a value chosen later in Settings stays as chosen.
        if (!global.getBoolean("next_countdown_3", false)) {
            val m = global.edit()
            if (global.getInt("next_countdown", 30) == 30) m.putInt("next_countdown", 60)
            m.putBoolean("next_countdown_3", true).apply()
        }
        // 3.0: the soft box behind the words is everyone's default (owner, 3 Dec). Once, the pinned "off" moves
        // to the soft box; one turned off later stays off.
        if (!global.getBoolean("sub_bg_3", false)) global.edit().putBoolean("sub_bg", true).putBoolean("sub_bg_3", true).apply()
        if (global.getInt("settings_pinned_for", -1) == versionCode) return
        val e = global.edit()
        if (!global.contains("home_style")) e.putInt("home_style", Appearance.HOME_TILES)
        if (!global.contains("browse_style")) e.putInt("browse_style", Appearance.BROWSE_SIDEBAR)
        if (!global.contains("accent")) e.putInt("accent", 0)
        if (!global.contains("sub_size")) e.putInt("sub_size", 1)
        if (!global.contains("sub_bg")) e.putBoolean("sub_bg", true)
        if (!global.contains("resume_mode")) e.putInt("resume_mode", 0)
        if (!global.contains("auto_next")) e.putBoolean("auto_next", true)
        if (!global.contains("next_countdown")) e.putInt("next_countdown", 60)
        if (!global.contains("controls_hide")) e.putInt("controls_hide", 5)
        if (!global.contains("channel_preview")) e.putBoolean("channel_preview", true)
        if (!global.contains("vod_player")) e.putInt("vod_player", 0)
        if (!global.contains("mini_player")) e.putBoolean("mini_player", true)
        if (!global.contains("pause_screensaver")) e.putBoolean("pause_screensaver", true)
        if (!global.contains("match_frame_rate")) e.putBoolean("match_frame_rate", false)
        if (!global.contains("decoder_mode")) e.putInt("decoder_mode", 0)
        if (!global.contains("buffer_size")) e.putInt("buffer_size", 1)
        if (!global.contains("palette")) e.putInt("palette", 0)
        if (!global.contains("background_style")) e.putInt("background_style", 0)
        if (!global.contains("backdrop_follows")) e.putBoolean("backdrop_follows", false)
        if (!global.contains("poster_glow")) e.putBoolean("poster_glow", !Look.isLightDevice(app))
        if (!global.contains("featured_banner")) e.putBoolean("featured_banner", false)
        if (!global.contains("stream_type")) e.putInt("stream_type", 0)
        if (!global.contains("picture_size")) e.putInt("picture_size", 0)
        if (!global.contains("theme")) e.putInt("theme", 0)
        if (!global.contains("glass_scene")) e.putInt("glass_scene", 0)
        if (!global.contains("glass_style")) e.putInt("glass_style", 0)
        if (!global.contains("focus_style")) e.putInt("focus_style", 0)
        if (!global.contains("moving_background")) e.putBoolean("moving_background", false)
        if (!global.contains("home_menu_button")) e.putInt("home_menu_button", 0)
        e.putInt("settings_pinned_for", versionCode)
        e.apply()
    }

    /** Comma-separated allowed_output_formats from the last login. */
    var formats: String
        get() = sp.getString("formats", "") ?: ""
        set(value) = sp.edit().putString("formats", value).apply()

    /** Audio language picked last time (ISO code), applied to the next videos. */
    // Settings > appearance (whole app, all playlists).
    var homeStyle: Int
        // Glint has one Home (code check fd31: a 2.x layout kept from before still changed it).
        get() = Appearance.HOME_TILES
        set(value) = global.edit().putInt("home_style", value).apply()

    var browseStyle: Int
        get() = global.getInt("browse_style", Appearance.BROWSE_SIDEBAR)
        set(value) = global.edit().putInt("browse_style", value).apply()

    var accentIndex: Int
        get() = global.getInt("accent", 0)
        set(value) = global.edit().putInt("accent", value).apply()

    /** Playlist avatar: an emoji, or null for the first letter of the name. */
    fun avatar(playlistId: String): String? = global.getString("avatar_$playlistId", null)

    /** Index into [Appearance.ACCENT_COLORS] for the avatar circle, or -1 for the automatic colour. */
    fun avatarColor(playlistId: String): Int = global.getInt("avatar_color_$playlistId", -1)

    fun setAvatar(playlistId: String, emoji: String?, colorIndex: Int) {
        val e = global.edit()
        if (emoji == null) e.remove("avatar_$playlistId") else e.putString("avatar_$playlistId", emoji)
        if (colorIndex < 0) e.remove("avatar_color_$playlistId") else e.putInt("avatar_color_$playlistId", colorIndex)
        e.apply()
    }

    var audioLanguage: String?
        get() = global.getString("audio_lang", null)
        set(value) = global.edit().putString("audio_lang", value).apply()

    /** Subtitle language picked last time, or SUBTITLES_OFF. */
    var subtitleLanguage: String?
        get() = global.getString("sub_lang", null)
        set(value) = global.edit().putString("sub_lang", value).apply()

    /** Subtitle size index: 0 small, 1 medium, 2 large, 3 extra large. */
    var subtitleSize: Int
        get() = global.getInt("sub_size", 1)
        set(value) = global.edit().putInt("sub_size", value).apply()

    /** A soft box behind subtitles, with the outline round the words (approved 3 Dec). */
    var subtitleBackground: Boolean
        get() = global.getBoolean("sub_bg", true)
        set(value) = global.edit().putBoolean("sub_bg", value).apply()

    /** Subtitle position: 0 normal, 1 higher (above words printed at the foot of a copy's picture). Approved 24 Nov. */
    var subtitlePosition: Int
        get() = global.getInt("sub_pos", 0)
        set(value) = global.edit().putInt("sub_pos", value).apply()

    /** Night comfort (Player settings, approved 3 Dec): off as it comes. */
    var nightState: NightComfort.State
        get() = NightComfort.State(global.getInt("night_mode", NightComfort.OFF), global.getInt("night_last", NightComfort.BOTH), global.getInt("night_from", -1), global.getLong("night_skip", NightComfort.NONE))
        set(v) = global.edit().putInt("night_mode", v.mode).putInt("night_last", v.last).putInt("night_from", v.from).putLong("night_skip", v.skip).apply()
    var nightStrength: Int
        get() = global.getInt("night_strength", 1)
        set(value) = global.edit().putInt("night_strength", value).apply()

    /** Sound in step, in milliseconds: positive moves the sound later (Player settings, approved 24 Nov). */
    var soundOffsetMs: Int
        get() = global.getInt("sound_offset_ms", 0)
        set(value) = global.edit().putInt("sound_offset_ms", value).apply()

    /** Subtitle colour: 0 white, 1 yellow. Approved 24 Nov. */
    var subtitleColour: Int
        get() = global.getInt("sub_colour", 0)
        set(value) = global.edit().putInt("sub_colour", value).apply()

    /** With a saved position: 0 ask, 1 resume, 2 start over. */
    var resumeMode: Int
        get() = global.getInt("resume_mode", 0)
        set(value) = global.edit().putInt("resume_mode", value).apply()

    /** Series: carry on with the next episode (prompt [nextCountdownSeconds] before the end). */
    var autoNext: Boolean
        get() = global.getBoolean("auto_next", true)
        set(value) = global.edit().putBoolean("auto_next", value).apply()

    /**
     * pe8: subtitles in the viewer's language turn on by themselves when the sound is not in it. Off by
     * default (owner, 23 Nov: providers differ, some print subtitles on the picture); a line in
     * Settings > Player will turn it on.
     */
    var autoSubtitles: Boolean
        get() = global.getBoolean("auto_subtitles", false)
        set(value) = global.edit().putBoolean("auto_subtitles", value).apply()

    var nextCountdownSeconds: Int
        // 1 minute before the end by default (owner, 23 Nov); Settings > Player will offer 30 s, 1, 1.5 or 2 min.
        get() = global.getInt("next_countdown", 60)
        set(value) = global.edit().putInt("next_countdown", value).apply()

    /** Player controls hide after this many seconds without a key. */
    var controlsHideSeconds: Int
        get() = global.getInt("controls_hide", 5)
        set(value) = global.edit().putInt("controls_hide", value).apply()

    /** Live TV list: muted preview of the highlighted channel. */
    var channelPreview: Boolean
        get() = global.getBoolean("channel_preview", true)
        set(value) = global.edit().putBoolean("channel_preview", value).apply()

    /** Movies and episodes play in: 0 this app, otherwise an installed player from [ExternalPlayer.PLAYERS]. */
    var vodPlayer: Int
        get() = global.getInt("vod_player", 0)
        set(value) = global.edit().putInt("vod_player", value).apply()

    /** The remote's Home button keeps a video playing in a corner (picture-in-picture). */
    var miniPlayer: Boolean
        get() = global.getBoolean("mini_player", true)
        set(value) = global.edit().putBoolean("mini_player", value).apply()

    /** Poster, title and clock after a minute paused. */
    var pauseScreensaver: Boolean
        get() = global.getBoolean("pause_screensaver", true)
        set(value) = global.edit().putBoolean("pause_screensaver", value).apply()

    /** Switch the TV's refresh rate to the video's frame rate (smoother motion). */
    var matchFrameRate: Boolean
        get() = global.getBoolean("match_frame_rate", false)
        set(value) = global.edit().putBoolean("match_frame_rate", value).apply()

    /** 0 automatic (hardware decoder first), 1 prefer software decoders. */
    var decoderMode: Int
        get() = global.getInt("decoder_mode", 0)
        set(value) = global.edit().putInt("decoder_mode", value).apply()

    /** 0 small, 1 normal, 2 large. */
    var bufferSize: Int
        get() = global.getInt("buffer_size", 1)
        set(value) = global.edit().putInt("buffer_size", value).apply()

    // Settings > Look.
    /** Settings > Look > Theme: stored value from Appearance.THEMES. */
    /**
     * Glint (3.0) has one design, built on what used to be the Glass theme: this always answers
     * Glass. The value saved by 2.x stays in "theme" and is read once by [moveToGlint].
     */
    var themeIndex: Int
        get() = Appearance.THEME_GLASS
        set(value) {}

    /** Settings > Look: 0 = A black and glass, 1 = B pure black, 2 = C coloured scene ([glassScene]). */
    var look: Int
        get() = Appearance.LOOK_A
        set(value) = global.edit().putInt("glint_look", value).apply()

    /** Glint's own remote sounds: off by default. Volume 0 quiet, 1 normal, 2 louder. */
    var glintSounds: Boolean
        // Off by default (owner, 2026-11-14: the made-up tones sounded cheap on the TV).
        get() = global.getBoolean("glint_sounds", false)
        set(value) = global.edit().putBoolean("glint_sounds", value).apply()

    /** 0 Glass (default), 1 Soft, 2 Crisp. */
    var glintSoundStyle: Int
        get() = global.getInt("glint_sound_style", 0)
        set(value) = global.edit().putInt("glint_sound_style", value).apply()

    var glintSoundVolume: Int
        get() = global.getInt("glint_sound_volume", 1)
        set(value) = global.edit().putInt("glint_sound_volume", value).apply()

    /** Muted trailer previews after a rest on Home, Movies, Series and title pages: on by default. */
    var trailerPreviews: Boolean
        get() = global.getBoolean("trailer_previews", true)
        set(value) = global.edit().putBoolean("trailer_previews", value).apply()

    /** Seconds without a key before a preview starts: 10, 20, 30 (default), 60 or 120. */
    var previewDelay: Int
        get() = global.getInt("preview_delay", 30)
        set(value) = global.edit().putInt("preview_delay", value).apply()

    /** The ambient picture frame after two quiet minutes: on by default. */
    var ambientMode: Boolean
        get() = global.getBoolean("ambient_mode", true)
        set(value) = global.edit().putBoolean("ambient_mode", value).apply()

    /** Hours without a key before the screen fades to black and the TV may sleep: 1, 2 (default) or 4. */
    var sleepHours: Int
        get() = global.getInt("sleep_hours", 2)
        set(value) = global.edit().putInt("sleep_hours", value).apply()

    /** The Movies or Series page's rows in the viewer's order: saved ones first, new ones where they belong. */
    fun catalogRowOrder(type: ContentType): List<String> {
        val all = if (type == ContentType.SERIES) CATALOG_ROWS_SERIES else CATALOG_ROWS_MOVIE
        val saved = global.getString("catalog_rows_${type.name}", null)?.split(',')?.filter { it in all }?.distinct()?.toMutableList() ?: return all
        for ((i, k) in all.withIndex()) if (k !in saved) {
            val before = all.take(i).lastOrNull { it in saved }
            saved.add(if (before == null) 0 else saved.indexOf(before) + 1, k)
        }
        return saved
    }
    fun setCatalogRowOrder(type: ContentType, order: List<String>) = global.edit().putString("catalog_rows_${type.name}", order.joinToString(",")).apply()
    fun catalogRowHidden(type: ContentType): Set<String> = global.getString("catalog_hidden_${type.name}", null)?.split(',')?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()
    fun setCatalogRowHidden(type: ContentType, hidden: Set<String>) = global.edit().putString("catalog_hidden_${type.name}", hidden.joinToString(",")).apply()

    /** Home's Top 10 row: the Movies / Series switch (default) or one mixed list of both (Settings, agreed 15 Nov). */
    var trendingMixed: Boolean
        get() = global.getBoolean("trending_mixed", false)
        set(value) = global.edit().putBoolean("trending_mixed", value).apply()

    /** Home's Favourites row: the Movies / Series switch (default) or both together (Settings, agreed 16 Nov). */
    var favoritesMixed: Boolean
        get() = global.getBoolean("favorites_mixed", false)
        set(value) = global.edit().putBoolean("favorites_mixed", value).apply()

    /** Accent dot from [Appearance.ACCENT_COLORS], or -1 for Royal (the signature colour). */
    val glintAccent: Int
        get() = accentOfPlaylist ?: accentOfAll
    var accentOfAll: Int
        get() = global.getInt("glint_accent", -1)
        set(value) = global.edit().putInt("glint_accent", value).apply()
    /** This playlist's own colour (approved 3 Dec); null: the one of all playlists. */
    var accentOfPlaylist: Int?
        get() = if (sp.contains("own_accent")) sp.getInt("own_accent", -1) else null
        set(value) = sp.edit().apply { if (value == null) remove("own_accent") else putInt("own_accent", value) }.apply()

    /** The top bar's capsule: frosted glass (default) or solid (Settings > Look, owner 27 Nov). */
    var solidBar: Boolean
        get() = global.getBoolean("solid_bar", false)
        set(value) = global.edit().putBoolean("solid_bar", value).apply()

    /** The clock in 24 hours (default) or 12 hours (Settings > Look, agreed 18 Nov). */
    var clock24: Boolean
        get() = global.getBoolean("clock_24", true)
        set(value) { global.edit().putBoolean("clock_24", value).apply(); Clock.is24 = value }

    /** Performance (Settings > Look): 0 Auto (Light on a weak TV), 1 Full, 2 Light. */
    var performance: Int
        get() = global.getInt("performance", 0)
        set(value) { global.edit().putInt("performance", value).apply(); Look.performanceChanged() }

    /**
     * First start of 3.0: the old theme becomes the nearest look, once. Glass with a coloured
     * scene = look C with that scene; everything else (Default, Glass Midnight, Glass Daylight)
     * = look A. Nothing else is touched.
     */
    fun moveToGlint() {
        if (global.contains("glint_look")) return
        val scene = global.getInt("glass_scene", 0)
        val coloured = global.getInt("theme", 0) == Appearance.THEME_GLASS &&
            scene != Appearance.SCENE_MIDNIGHT && scene != Appearance.SCENE_DAYLIGHT
        look = if (coloured) Appearance.LOOK_C else Appearance.LOOK_A
    }

    // Glass theme (THEME.md).
    var glassScene: Int
        get() = global.getInt("glass_scene", 0)
        set(value) = global.edit().putInt("glass_scene", value).apply()

    var glassStyle: Int
        get() = global.getInt("glass_style", 0)
        set(value) = global.edit().putInt("glass_style", value).apply()

    var focusStyle: Int
        get() = global.getInt("focus_style", 0)
        set(value) = global.edit().putInt("focus_style", value).apply()

    var movingBackground: Boolean
        get() = global.getBoolean("moving_background", false)
        set(value) = global.edit().putBoolean("moving_background", value).apply()

    /** Menu key on Home: 0 opens the quick drawer, 1 does nothing. */
    var homeMenuButton: Int
        get() = global.getInt("home_menu_button", 0)
        set(value) = global.edit().putInt("home_menu_button", value).apply()

    /** Whole-app palette: 0 Default (theme colour + background apply), 1 Coastal, 2 Coconut. */
    var paletteIndex: Int
        get() = global.getInt("palette", 0)
        set(value) = global.edit().putInt("palette", value).apply()

    /** Home rows (Settings > Home layout > Arrange rows), top to bottom. Rows added later join at the end. */
    var homeRowOrder: List<String>
        get() {
            // Saved before the split: one "top" row became Top rated movies and Top rated series.
            val raw = global.getString("home_rows", null)?.split(',') ?: emptyList()
            val saved = raw.flatMap { if (it == "top") listOf("top_movies", "top_series") else listOf(it) }.filter { it in HOME_ROWS }.distinct().toMutableList()
            // A row added later joins right after the row before it in the first order (Picked for you
            // and Trending: after Continue watching), or at the end.
            for ((i, k) in HOME_ROWS.withIndex()) if (k !in saved) {
                val before = HOME_ROWS.take(i).lastOrNull { it in saved }
                saved.add(if (before == null) 0 else saved.indexOf(before) + 1, k)
            }
            return saved
        }
        set(value) = global.edit().putString("home_rows", value.joinToString(",")).apply()

    /** The quick menu's options in order (Settings > Quick menu). Options added later join at the end. */
    var quickMenuOrder: List<String>
        get() {
            val saved = (global.getString("quick_menu", null)?.split(',') ?: emptyList()).filter { it in QuickMenu.KEYS }.distinct()
            return saved + QuickMenu.KEYS.filter { it !in saved }
        }
        set(value) = global.edit().putString("quick_menu", value.joinToString(",")).apply()

    /** Options not in the quick menu. */
    var quickMenuHidden: Set<String>
        get() = global.getStringSet("quick_menu_hidden", null) ?: QuickMenu.OFF_AT_FIRST
        set(value) = global.edit().putStringSet("quick_menu_hidden", value).apply()

    /** Home rows switched off; until first arranged, the old "Most recent" switches decide. */
    var homeRowHidden: Set<String>
        get() = global.getStringSet("home_rows_hidden", null)?.flatMap { if (it == "top") listOf("top_movies", "top_series") else listOf(it) }?.toSet() ?: buildSet {
            if (homeRecentMovies == 0) add("recent_movies")
            if (homeRecentSeries == 0) add("recent_series")
        }
        set(value) = global.edit().putStringSet("home_rows_hidden", value).apply()

    /** Home's Favorites row: "MOVIE" or "SERIES" (1.1A, the switch in the row's title). */
    var homeFavoritesKind: String
        get() = global.getString("home_fav_kind", "MOVIE") ?: "MOVIE"
        set(value) = global.edit().putString("home_fav_kind", value).apply()

    /** Settings > Posters: the official (TMDB) poster for titles that are matched, instead of the provider's. */
    var officialPosters: Boolean
        // TMDB's poster first for every title TMDB knows (owner, 2026-11-17: one rule, "I don't want
        // to get confused every time"); the provider's only for titles TMDB does not know.
        get() = officialPostersNow(app)
        set(value) { global.edit().putBoolean("official_posters", value).apply(); forgetQuick() }

    /** Picked for You and Trending (Package 3): 0 one mixed row, 1 one row with a Movies / Series switch. */
    var suggestRowsKind: Int
        get() = global.getInt("suggest_rows_kind", 0)
        set(value) = global.edit().putInt("suggest_rows_kind", value).apply()

    /** The switch's choice in Picked for You ("MOVIE" / "SERIES"). */
    var pickedKind: String
        get() = global.getString("picked_kind", "MOVIE") ?: "MOVIE"
        set(value) = global.edit().putString("picked_kind", value).apply()

    /** The switch's choice in Trending ("MOVIE" / "SERIES"). */
    var trendingKind: String
        get() = global.getString("trending_kind", "MOVIE") ?: "MOVIE"
        set(value) = global.edit().putString("trending_kind", value).apply()

    /** Picked for You says why a title was picked (on the highlighted card). */
    var pickedWhy: Boolean
        get() = global.getBoolean("picked_why", true)
        set(value) = global.edit().putBoolean("picked_why", value).apply()

    /** "TYPE:id" the owner said "Not interested" to in Picked for You (this playlist). */
    fun notInterested(): Set<String> = HashSet(sp.getStringSet("not_interested", emptySet()) ?: emptySet())

    fun addNotInterested(key: String) {
        val set = notInterested().toMutableSet()
        set.add(key)
        sp.edit().putStringSet("not_interested", set).apply()
    }

    /** Undo of [addNotInterested]. */
    fun removeNotInterested(key: String) {
        val set = notInterested().toMutableSet()
        if (set.remove(key)) sp.edit().putStringSet("not_interested", set).apply()
    }

    /** Home's "Recently added" rows (Settings > Home layout): 1 shown, 0 hidden. Both off: no section. */
    var homeRecentMovies: Int
        get() = global.getInt("home_recent_movies", 1)
        set(value) = global.edit().putInt("home_recent_movies", value).apply()

    var homeRecentSeries: Int
        get() = global.getInt("home_recent_series", 1)
        set(value) = global.edit().putInt("home_recent_series", value).apply()

    var backgroundStyle: Int
        get() = global.getInt("background_style", 0)
        set(value) = global.edit().putInt("background_style", value).apply()

    /** Background takes the colours of the highlighted poster. */
    var backdropFollows: Boolean
        get() = global.getBoolean("backdrop_follows", false)
        set(value) = global.edit().putBoolean("backdrop_follows", value).apply()

    /** Highlighted poster rises with a glow, the others dim. */
    var posterGlow: Boolean
        get() = posterGlowNow(app)
        set(value) { global.edit().putBoolean("poster_glow", value).apply(); forgetQuick() }

    /** Rotating banner at the top of Home. */
    var featuredBanner: Boolean
        get() = global.getBoolean("featured_banner", false)
        set(value) = global.edit().putBoolean("featured_banner", value).apply()

    /** Live stream type: 0 automatic (what the server offers), 1 HLS (m3u8), 2 MPEG-TS. */
    var streamType: Int
        get() = global.getInt("stream_type", 0)
        set(value) = global.edit().putInt("stream_type", value).apply()

    /** Live channels as HLS (m3u8) rather than TS, from Settings or the server's formats. */
    fun useHls(): Boolean = when (streamType) {
        1 -> true
        2 -> false
        else -> formats.split(',').map { it.trim() }.filter { it.isNotEmpty() }.let { it.isEmpty() || it.contains("m3u8") }
    }

    /** The day a Picture check was last done (days since 1970, this place's); 0: never. */
    fun checkDay(key: String): Long = global.getLong("picture_check_$key", 0)
    fun setCheckDay(key: String, day: Long) = global.edit().putLong("picture_check_$key", day).apply()

    /** Picture size index: 0 fit, 1 zoom, 2 stretch. */
    var pictureSize: Int
        get() = global.getInt("picture_size", 0)
        set(value) = global.edit().putInt("picture_size", value).apply()

    // Watched and progress: under the copy's key and its work's (Foundations fd4, WorkKeys).
    fun isWatched(key: String): Boolean = WorkKeys.watched(watchedNow(), key)

    /** The watched marks as they are kept, for reading only: a series page asks several times for every episode, and each look copied the whole set (17 Dec). */
    private fun watchedNow(): Set<String> {
        val file = sp
        return (file as? LibraryPrefs)?.stringSetView("watched") ?: file.getStringSet("watched", emptySet()) ?: emptySet()
    }

    /** Every key marked watched (for the filter's "Not watched yet": one read for a whole list). */
    fun watchedKeys(): Set<String> = HashSet(sp.getStringSet("watched", emptySet()) ?: emptySet())

    fun setWatched(key: String, watched: Boolean) {
        val work = WorkKeys.of(key)
        synchronized(WATCHED_LOCK) {
            val set = HashSet(sp.getStringSet("watched", emptySet()) ?: emptySet())
            if (watched) { set.add(key); work?.let { set.add(it) } } else { set.remove(key); work?.let { set.remove(it) } }
            sp.edit().putStringSet("watched", set).apply()
        }
    }

    /** Many episodes at once (a season), in one write. What these keys held before is returned, for [restoreWatched]. */
    fun setWatchedAll(keys: Collection<String>, watched: Boolean): WatchedMarks.Before {
        val all = keys.flatMap { listOfNotNull(it, WorkKeys.of(it)) }
        synchronized(WATCHED_LOCK) {
            val set = sp.getStringSet("watched", emptySet()) ?: emptySet()
            val before = WatchedMarks.before(set, all)
            sp.edit().putStringSet("watched", HashSet(WatchedMarks.mark(set, all, watched))).apply()
            return before
        }
    }

    fun restoreWatched(before: WatchedMarks.Before) = synchronized(WATCHED_LOCK) {
        val set = sp.getStringSet("watched", emptySet()) ?: emptySet()
        sp.edit().putStringSet("watched", HashSet(WatchedMarks.back(set, before))).apply()
    }

    /** What was played in this playlist: Continue watching, the watched marks and where each title stopped. */
    class History(val continueText: String?, val watched: Set<String>, val places: Map<String, Long>, val seriesText: String? = null)

    /** Clears this playlist's watching history; what it held is returned, for [restoreHistory]. */
    fun clearHistory(): History = synchronized(WATCHED_LOCK) {
        val places = HashMap<String, Long>()
        for ((k, v) in sp.all) if (WatchedMarks.isPlace(k) && v is Long) places[k] = v
        val kept = History(sp.getString("continue", null), HashSet(sp.getStringSet("watched", emptySet()) ?: emptySet()), places, sp.getString(WATCHED_SERIES, null))
        val entries = readList("continue").mapNotNull { watchEntryFromJson(it) }
        sp.edit().apply { remove("continue"); remove(WATCHED_SERIES); remove("watched"); places.keys.forEach { remove(it) } }.apply()
        entries.forEach { WatchNext.remove(app, activeId ?: LEGACY_ID, it.key) }
        kept
    }

    /** Undo: everything as it was, and whatever was watched since stays too. */
    fun restoreHistory(h: History) = synchronized(WATCHED_LOCK) {
        sp.edit().apply {
            if (h.continueText != null && !sp.contains("continue")) putString("continue", h.continueText)
            if (h.seriesText != null && !sp.contains(WATCHED_SERIES)) putString(WATCHED_SERIES, h.seriesText)
            putStringSet("watched", HashSet((sp.getStringSet("watched", emptySet()) ?: emptySet()) + h.watched))
            for ((k, v) in h.places) if (!sp.contains(k)) putLong(k, v)
        }.apply()
        (continueWatching(ContentType.MOVIE) + continueWatching(ContentType.SERIES)).forEach { WatchNext.update(app, activeId ?: LEGACY_ID, it) }
    }

    /**
     * Learned per copy (2026-11-13): this movie or episode ("movie_123", "ep_456") is an HLS playlist
     * (true) or a plain file (false); null when not played yet. A provider can mix both, and one guess
     * for all of them failed on every switch between versions.
     */
    fun streamIsHls(key: String): Boolean? {
        val sp2 = sp
        return when {
            sp2.getStringSet("vod_hls_keys", emptySet())?.contains(key) == true -> true
            sp2.getStringSet("vod_plain_keys", emptySet())?.contains(key) == true -> false
            else -> null
        }
    }

    /** Words early or late: how far this copy's subtitles are moved (ms), 0 for in step. */
    fun wordsOffsetMs(key: String): Int = sp.getInt("words_step_$key", 0)

    fun setWordsOffsetMs(key: String, ms: Int) =
        sp.edit().apply { if (ms == 0) remove("words_step_$key") else putInt("words_step_$key", ms) }.apply()

    fun setStreamIsHls(key: String, hls: Boolean) {
        val add = if (hls) "vod_hls_keys" else "vod_plain_keys"
        val drop = if (hls) "vod_plain_keys" else "vod_hls_keys"
        val a = HashSet(sp.getStringSet(add, emptySet()) ?: emptySet())
        val d = HashSet(sp.getStringSet(drop, emptySet()) ?: emptySet())
        if (a.contains(key) && !d.contains(key)) return
        a.add(key); d.remove(key)
        // Kept small: the newest 2,000 of each.
        while (a.size > 2000) a.remove(a.first())
        sp.edit().putStringSet(add, a).putStringSet(drop, d).apply()
    }

    /** Learned per provider: movies/episodes are HLS playlists despite their .mkv/.mp4 names. */
    var vodIsHls: Boolean
        get() = sp.getBoolean("vod_hls", false)
        set(value) = sp.edit().putBoolean("vod_hls", value).apply()

    // Favorites keep the whole item so the list shows without downloading the full catalogue.
    fun favorites(type: ContentType): List<StreamItem> =
        kept("favorites_${type.name}", "") { list -> java.util.Collections.unmodifiableList(list.mapNotNull { streamItemFromJson(it) }) }

    /** When the user last looked at a followed series (provider "last_modified" seconds). */
    fun seriesSeen(seriesId: String): Long? = sp.getLong("series_seen_$seriesId", -1L).takeIf { it >= 0 }

    /** Series in favorites or Continue watching. */
    fun followedSeriesIds(): Set<String> =
        favoriteIds(ContentType.SERIES) + continueWatching(ContentType.SERIES).mapNotNull { it.seriesId } + watchedSeries().map { it.seriesId }

    /**
     * The favourites' ids, and their works' keys (Foundations fd4): a star on one copy of a film
     * shows on every copy ([WorkKeys.favourite]).
     */
    fun favoriteIds(type: ContentType): Set<String> =
        // (Made again when the matches change: a favourite's work key comes from its match.)
        kept("favorites_${type.name}", "ids:${Ratings.version}") { _ ->
            java.util.Collections.unmodifiableSet(favorites(type).flatMapTo(HashSet()) { listOfNotNull(it.id, WorkKeys.workOf(it)) })
        }

    fun isFavorite(item: StreamItem): Boolean = WorkKeys.favourite(favoriteIds(item.type), item)

    /** Returns true when the item is now a favorite. (Another copy of the same work counts as the same favourite.) */
    fun toggleFavorite(item: StreamItem): Boolean {
        val list = favorites(item.type).toMutableList()
        val work = WorkKeys.workOf(item)
        val existing = list.indexOfFirst { it.id == item.id || (work != null && WorkKeys.workOf(it) == work) }
        val added = existing < 0
        if (added) list.add(0, item.copy(note = null)) else list.removeAt(existing)
        writeList("favorites_${item.type.name}", list.map { it.toJson() })
        return added
    }

    /** The whole list as it was before a change (Undo after Hold OK). */
    fun restoreFavorites(type: ContentType, before: List<StreamItem>) = writeList("favorites_${type.name}", before.map { it.toJson() })

    /** Categories moved by the user (ids, first = top); the others follow in the server's order. */
    fun categoryOrder(type: ContentType): List<String> =
        sp.getString("cat_order_${type.name}", null)?.split('\n')?.filter { it.isNotEmpty() } ?: emptyList()

    /** Categories the user pinned (ids, the first pinned first): they lead the Movies and Series pages' lists. */
    fun pinnedCategories(type: ContentType): List<String> =
        sp.getString("cat_pinned_${type.name}", null)?.split('\n')?.filter { it.isNotEmpty() } ?: emptyList()

    fun setPinnedCategories(type: ContentType, ids: List<String>) =
        sp.edit().putString("cat_pinned_${type.name}", ids.joinToString("\n")).apply()

    /**
     * Glint 3.0 hides no category: 2.x could, and a TV restored from a 2.x backup kept them hidden with no
     * screen to show them again (owner, 11 Dec). The old choice stays saved, unread.
     */
    @Suppress("UNUSED_PARAMETER")
    fun hiddenCategories(type: ContentType): Set<String> = emptySet()

    fun continueWatching(type: ContentType): List<WatchEntry> =
        kept("continue", "") { list -> list.mapNotNull { watchEntryFromJson(it) } }.filter { it.type == type }.sortedByDescending { it.updated }

    /** The card [key] in Continue watching takes its video's real length (nothing else about it changes). */
    fun fixProgressLength(key: String, duration: Long) {
        val all = readList("continue").mapNotNull { watchEntryFromJson(it) }
        val at = all.indexOfFirst { it.key == key }
        if (at < 0 || all[at].duration == duration) return
        writeList("continue", all.toMutableList().also { it[at] = it[at].copy(duration = duration) }.map { it.toJson() })
    }

    /**
     * A series this viewer watches, kept also after its last episode is finished: Continue watching lets it go
     * then, and with it "New episodes" forgot the series, or showed My list's copy instead of the version watched
     * (owner, 21 Dec). [at]: when it was last watched (ms).
     */
    class WatchedSeries(val seriesId: String, val title: String, val image: String?, val at: Long)

    /** The series watched here, the one watched last first. */
    fun watchedSeries(): List<WatchedSeries> = readList(WATCHED_SERIES).mapNotNull { o ->
        val id = o.optString("series").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        WatchedSeries(id, o.optString("title"), o.optString("image").ifEmpty { null }, o.optLong("at"))
    }.sortedByDescending { it.at }

    fun noteWatchedSeries(s: WatchedSeries) = writeWatchedSeries(watchedSeriesWith(watchedSeries(), s))

    /** The viewer took the series off Continue watching by hand: its new episodes are not looked for any more. */
    fun forgetWatchedSeries(seriesId: String) {
        val all = watchedSeries()
        if (all.any { it.seriesId == seriesId }) writeWatchedSeries(all.filter { it.seriesId != seriesId })
    }

    private fun writeWatchedSeries(list: List<WatchedSeries>) = writeList(WATCHED_SERIES, list.map {
        JSONObject().put("series", it.seriesId).put("title", it.title).put("image", it.image ?: "").put("at", it.at)
    })

    /** Taken off by hand: its place goes, and the series is no longer followed for new episodes. */
    fun removeByHand(key: String) {
        (continueWatching(ContentType.SERIES).firstOrNull { it.key == key })?.seriesId?.let { forgetWatchedSeries(it) }
        removeProgress(key)
    }

    fun saveProgress(entry: WatchEntry) {
        entry.seriesId?.let { noteWatchedSeries(WatchedSeries(it, entry.title, entry.image, entry.updated)) }
        // One entry per series: the episode watched last replaces the others.
        val before = readList("continue").mapNotNull { watchEntryFromJson(it) }
        val all = before.filter { it.key != entry.key && (entry.seriesId == null || it.seriesId != entry.seriesId) }
        val kept = (listOf(entry) + all).take(40)
        writeList("continue", kept.map { it.toJson() })
        // Same list on the TV home screen ("Play next").
        val playlist = activeId ?: LEGACY_ID
        before.filter { old -> kept.none { it.key == old.key } }.forEach { WatchNext.remove(app, playlist, it.key) }
        WatchNext.update(app, playlist, entry)
    }

    fun removeProgress(key: String) {
        val all = readList("continue").mapNotNull { watchEntryFromJson(it) }.filter { it.key != key }
        writeList("continue", all.map { it.toJson() })
        savePosition(key, 0)
        WatchNext.remove(app, activeId ?: LEGACY_ID, key)
    }

    /**
     * Live TV: the channels watched lately, newest first, one per channel (any copy of it counts as the
     * same: [WorkKeys.channelOf]); at most [RECENT_CHANNELS]. Written by the player once a channel has
     * played for a while, so channels passed while zapping do not fill it.
     */
    fun recentChannels(): List<StreamItem> = readList("recent_LIVE").mapNotNull { streamItemFromJson(it) }

    fun noteRecentChannel(item: StreamItem) {
        if (item.type != ContentType.LIVE) return
        val key = WorkKeys.channelOf(item.name) ?: item.id
        val list = recentChannels().filter { (WorkKeys.channelOf(it.name) ?: it.id) != key }.toMutableList()
        list.add(0, item.copy(note = null, progress = -1f))
        writeList("recent_LIVE", list.take(RECENT_CHANNELS).map { it.toJson() })
    }

    // ---- Search (approved 27 Nov): recent searches and titles opened from Search ----

    /** Words searched lately, newest first, one per spelling (any case); at most 8. */
    fun recentSearches(): List<String> = readList("search_recent").mapNotNull { it.optString("q").takeIf { q -> q.isNotBlank() } }

    fun noteSearch(words: String) {
        val q = words.trim().takeIf { it.length >= 2 } ?: return
        val list = recentSearches().filter { !it.equals(q, ignoreCase = true) }.toMutableList()
        list.add(0, q)
        writeList("search_recent", list.take(8).map { JSONObject().put("q", it) })
    }

    fun forgetSearch(words: String?) {
        writeList("search_recent", if (words == null) emptyList() else recentSearches().filter { !it.equals(words, ignoreCase = true) }.map { JSONObject().put("q", it) })
    }

    /** Titles and channels opened from Search, newest first; at most 20. */
    fun searchViewed(): List<StreamItem> = readList("search_viewed").mapNotNull { streamItemFromJson(it) }

    fun noteSearchViewed(item: StreamItem) {
        val list = searchViewed().filter { !(it.id == item.id && it.type == item.type) }.toMutableList()
        list.add(0, item.copy(note = null))
        writeList("search_viewed", list.take(20).map { it.toJson() })
    }

    private fun readList(key: String): List<JSONObject> {
        val text = sp.getString(key, null) ?: return emptyList()
        return try {
            val arr = JSONArray(text)
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * What [make] makes of the saved list [key], kept while the saved text (and [mark]) stays the same.
     * The text is compared, so a change by any way (a restore, Undo, another screen) is seen at the next look.
     */
    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> kept(key: String, mark: String, make: (List<JSONObject>) -> T): T {
        val text = sp.getString(key, null) ?: return make(emptyList())
        val slot = "${activeId ?: LEGACY_ID}|$key|${mark.substringBefore(':')}"
        val stamp = if (mark.isEmpty()) text else "$mark\n$text"
        parsedLists[slot]?.let { (was, value) -> if (was == stamp) return value as T }
        val list = try {
            val arr = JSONArray(text)
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
        } catch (e: Exception) {
            emptyList()
        }
        return make(list).also { parsedLists[slot] = stamp to it }
    }

    private fun writeList(key: String, items: List<JSONObject>) {
        val arr = JSONArray()
        items.forEach { arr.put(it) }
        sp.edit().putString(key, arr.toString()).apply()
    }

    /**
     * What was watched before the works rule (fd4) gets its work keys too, once the matches are
     * known: run in the background now and then; only adds, never removes. Returns how many were added.
     */
    fun backfillWorkKeys(): Int {
        var added = 0
        val file = sp
        // The work keys are looked up first (slow), then added to the set as it is now, under the lock.
        val before = HashSet(file.getStringSet("watched", emptySet()) ?: emptySet())
        val works = before.filter { !it.startsWith("w:") }.mapNotNull { k -> WorkKeys.of(k)?.let { k to it } }
        synchronized(WATCHED_LOCK) {
            val watched = HashSet(file.getStringSet("watched", emptySet()) ?: emptySet())
            for ((k, w) in works) if (k in watched && watched.add(w)) added++
            if (added > 0) file.edit().putStringSet("watched", watched).apply()
        }
        val sp = file
        val e = sp.edit()
        for ((k, v) in sp.all) {
            if (!k.startsWith("pos_") || k.startsWith("pos_w:") || v !is Long || v <= 0) continue
            val w = WorkKeys.of(k.removePrefix("pos_")) ?: continue
            if (sp.getLong("pos_$w", 0L) < v) { e.putLong("pos_$w", v); added++ }
        }
        e.apply()
        return added
    }

    /**
     * The copy chosen on a title's page for a film (its id), kept per work so it holds whichever copy
     * the page was opened from (approved 18 Nov, answer 12: the quick choice is remembered per title).
     */
    val HABIT_TITLES get() = 2

    fun chosenCopy(item: StreamItem): String? = sp.getString("copy_${WorkKeys.workOf(item) ?: item.id}", null)

    fun setChosenCopy(item: StreamItem, copyId: String?) {
        val k = "copy_${WorkKeys.workOf(item) ?: item.id}"
        sp.edit().apply { if (copyId == null) remove(k) else putString(k, copyId) }.apply()
    }

    /** The sound picked on a film's page ("French"), kept per work; the player uses it (Player step). */
    fun chosenAudio(item: StreamItem): String? = sp.getString("audio_${WorkKeys.workOf(item) ?: item.id}", null)

    fun setChosenAudio(item: StreamItem, lang: String?) {
        val k = "audio_${WorkKeys.workOf(item) ?: item.id}"
        sp.edit().apply { if (lang == null) remove(k) else putString(k, lang) }.apply()
    }

    /** The subtitles picked on a film's page ("Arabic" or "Off"), kept per work. */
    fun chosenSubtitles(item: StreamItem): String? = sp.getString("subs_${WorkKeys.workOf(item) ?: item.id}", null)

    /**
     * What the viewer picks on title after title (rule 11 of [CopyChoice]): the same sound or the
     * same subtitles picked on [HABIT_TITLES] different titles running is their habit, and a new
     * title opens with it. [kind]: "sound" or "subs".
     */
    fun habit(kind: String): String? = sp.getString("habit_${kind}_v", null)?.takeIf { sp.getInt("habit_${kind}_n", 0) >= HABIT_TITLES }

    fun noteHabit(kind: String, value: String, item: StreamItem) {
        val title = WorkKeys.workOf(item) ?: item.id
        val same = sp.getString("habit_${kind}_v", null) == value
        if (same && sp.getString("habit_${kind}_t", null) == title) return
        sp.edit().putString("habit_${kind}_v", value).putString("habit_${kind}_t", title)
            .putInt("habit_${kind}_n", if (same) sp.getInt("habit_${kind}_n", 0) + 1 else 1).apply()
    }

    fun setChosenQuality(item: StreamItem, quality: String?) {
        val k = "quality_${WorkKeys.workOf(item) ?: item.id}"
        sp.edit().apply { if (quality == null) remove(k) else putString(k, quality) }.apply()
    }

    fun setChosenSubtitles(item: StreamItem, lang: String?) {
        val k = "subs_${WorkKeys.workOf(item) ?: item.id}"
        sp.edit().apply { if (lang == null) remove(k) else putString(k, lang) }.apply()
    }

    fun position(key: String): Long = sp.getLong("pos_$key", 0L).takeIf { it > 0 }
        ?: WorkKeys.of(key)?.let { sp.getLong("pos_$it", 0L) } ?: 0L

    fun savePosition(key: String, positionMs: Long) {
        val e = sp.edit()
        val work = WorkKeys.of(key)
        for (k in listOfNotNull(key, work)) if (positionMs > 0) e.putLong("pos_$k", positionMs) else e.remove("pos_$k")
        e.apply()
    }
}

/** A partly watched movie (type MOVIE) or episode (type SERIES) for "Continue watching". */
data class WatchEntry(
    val key: String,
    val type: ContentType,
    val id: String,
    val ext: String?,
    val title: String,
    val subtitle: String?,
    val image: String?,
    val position: Long = 0,
    val duration: Long = 0,
    val updated: Long = 0,
    /** For episodes: lets the player offer next/previous and the episode list. */
    val seriesId: String? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("key", key).put("type", type.name).put("id", id).put("ext", ext)
        .put("title", title).put("subtitle", subtitle).put("image", image)
        .put("position", position).put("duration", duration).put("updated", updated)
        .put("series", seriesId)

    /** Short enough for a poster: "21 min left" (the bar on the poster shows how far in). */
    fun progressText(): String {
        // The next episode, queued when the one before was finished (not started yet).
        if (duration <= 0 && position <= 0 && type == ContentType.SERIES) return "Next"
        if (duration <= 0) return "▶ ${formatDuration(position)}"
        val minutesLeft = ((duration - position).coerceAtLeast(0) + 59_999) / 60_000
        return when {
            minutesLeft < 1 -> "Almost done"
            minutesLeft < 60 -> "$minutesLeft min left"
            else -> lengthText(minutesLeft.toInt(), long = true) + " left"
        }
    }

    /** 0..1 watched, or -1 when the length is unknown. */
    fun progressFraction(): Float = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else -1f
}

fun watchEntryFromJson(o: JSONObject): WatchEntry? {
    val type = try { ContentType.valueOf(o.str("type") ?: return null) } catch (e: IllegalArgumentException) { return null }
    return WatchEntry(
        key = o.str("key") ?: return null,
        type = type,
        id = o.str("id") ?: return null,
        ext = o.str("ext"),
        title = o.str("title") ?: "",
        subtitle = o.str("subtitle"),
        image = o.str("image"),
        position = o.long("position") ?: 0,
        duration = o.long("duration") ?: 0,
        updated = o.long("updated") ?: 0,
        seriesId = o.str("series"),
    )
}

fun StreamItem.toJson(): JSONObject = JSONObject()
    .put("type", type.name).put("id", id).put("name", name).put("image", image)
    .put("cat", categoryId).put("ext", ext).put("num", num).put("rating", rating).put("arch", archiveDays).put("epg", epgId)

fun streamItemFromJson(o: JSONObject): StreamItem? {
    val type = try { ContentType.valueOf(o.str("type") ?: return null) } catch (e: IllegalArgumentException) { return null }
    val id = o.str("id") ?: return null
    return StreamItem(
        type, id, o.str("name") ?: id, o.str("image"), o.str("cat"), o.str("ext"), o.str("num"), o.str("rating"),
        archiveDays = o.int("arch") ?: 0,
        epgId = o.str("epg"),
    )
}

/** How many channels Live TV's "Recently watched" keeps. */
private const val RECENT_CHANNELS = 20

/** In-memory state shared between screens; rebuilt from Prefs after process death. */
/** All episodes of a series in play order, handed from the details screen to the player. */
data class SeriesQueue(val seriesId: String, val name: String, val cover: String?, val episodes: List<Episode>)

private val EPISODE_TAG = Regex("""(?i)\bS\d+\s*E\d+|\bE\d+\b""")

/** Many panels already put "S01 E02" in the title. */
fun Episode.hasNumberInTitle(): Boolean = EPISODE_TAG.containsMatchIn(title)

fun Episode.label(): String = if (hasNumberInTitle()) title else "S$season E${number ?: "?"}  $title"

fun SeriesInfo.playOrder(): List<Episode> = seasons.values.flatten()

object Session {
    private var api: XtreamApi? = null
    var userInfo: UserInfo? = null
    var zapList: List<StreamItem> = emptyList()
    var zapTitle: String? = null
    /** The live channel the player showed last: Live TV puts the highlight on it when it comes back. */
    var lastLiveId: String? = null
    var seriesQueue: SeriesQueue? = null
    /** Set by the TV guide when opened from the live player: channel index to switch to. */
    var pendingChannel: Int? = null
    /** Lists already downloaded. Used from several threads, and emptied on a memory warning. */
    val streamCache = java.util.concurrent.ConcurrentHashMap<String, List<StreamItem>>()
    val categoryCache = HashMap<ContentType, List<Category>>()

    /**
     * Get a section ready before it is opened (from Home): its categories, its full list, and that
     * list sorted into every category, all in the background, so opening it is instant.
     */
    suspend fun prepare(api: XtreamApi, type: ContentType) {
        if (categoryCache[type] == null) categoryCache[type] = api.categories(type)
        val all = all(api, type)
        val byCategory = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val lists = HashMap<String, ArrayList<StreamItem>>()
            for (item in all) for (id in item.categoryIds) lists.getOrPut(id) { ArrayList() }.add(item)
            lists
        }
        for ((id, list) in byCategory) streamCache.getOrPut("${type.name}:$id") { list }
    }

    // ---- One read of each whole list, shared by every screen that asks ----

    private val loading = HashMap<String, kotlinx.coroutines.Deferred<List<StreamItem>>>()
    private val loadScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)

    /**
     * The whole list of one type. Screens asking at the same moment wait for the same read: Home's
     * tile count and the quiet preparing of Movies each read the 21,000-movie list on the TV, 8 s
     * apiece (2026-11-12). One more try when the first fails: big lists sometimes do.
     */
    suspend fun all(api: XtreamApi, type: ContentType): List<StreamItem> {
        val key = "${type.name}:__all__"
        streamCache[key]?.let { return it }
        val job = synchronized(loading) {
            loading[key]?.takeIf { it.isActive } ?: loadScope.async {
                val began = android.os.SystemClock.uptimeMillis()
                val version = typeVersion.get(type.ordinal)
                val list = try {
                    api.streams(type, null)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    api.streams(type, null)
                }
                // Another playlist was chosen meanwhile: its lists must not be mixed with these.
                // Or a newer copy of this list arrived while this one was being read: that one is kept.
                if (this@Session.api === api && typeVersion.get(type.ordinal) == version) streamCache[key] = list
                // fd9: when each whole list is in memory, on the start's time line.
                android.util.Log.i("GlintSpeed", "start list ${type.name.lowercase()} ready at ${StartSpeed.sinceStart()} ms (${list.size} titles, ${android.os.SystemClock.uptimeMillis() - began} ms)")
                // Live TV: its channels are grouped behind the screen now, so its page opens at once (26 Nov).
                if (type == ContentType.LIVE) LiveChannels.warm(list)
                list
            }.also { loading[key] = it }
        }
        return job.await()
    }

    // ---- A newer list arrived from the server behind the screen ----

    /** Goes up each time a saved list was replaced by a newer one. */
    @Volatile var listsVersion = 0
        private set
    /** Screens that show lists and want the newer ones (called on the main thread). */
    val listWatchers = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val typeVersion = java.util.concurrent.atomic.AtomicIntegerArray(ContentType.values().size)

    /** From [XtreamApi.onListChanged], on any thread. */
    fun listChanged(from: XtreamApi, action: String) {
        val type = when (action) {
            "get_live_streams", "get_live_categories" -> ContentType.LIVE
            "get_vod_streams", "get_vod_categories" -> ContentType.MOVIE
            "get_series", "get_series_categories" -> ContentType.SERIES
            else -> return
        }
        mainHandler.post {
            if (from !== api) return@post
            // The old copy goes first, then the new one is read: never two big lists together.
            typeVersion.incrementAndGet(type.ordinal)
            synchronized(loading) { loading.remove("${type.name}:__all__") }
            streamCache.keys.removeAll { it.startsWith("${type.name}:") }
            categoryCache.remove(type)
            listsVersion++
            for (w in listWatchers) w()
        }
    }

    fun api(context: Context): XtreamApi? {
        api?.let { return it }
        val account = Prefs(context).account ?: return null
        return XtreamApi(account, context.applicationContext.cacheDir).also { api = it }
    }

    /** True for the account of the playlist that is open now. */
    fun isOpen(account: Account): Boolean = api?.account == account

    fun start(newApi: XtreamApi, info: UserInfo) {
        clear()
        api = newApi
        userInfo = info
    }

    fun clear() {
        api = null
        userInfo = null
        zapList = emptyList()
        seriesQueue = null
        synchronized(loading) { loading.clear() }
        streamCache.clear()
        categoryCache.clear()
        // "Not answering" marks belong to one playlist's copies (ids repeat between providers).
        CopyHealth.clear()
        ProviderNote.switched()
        CatalogActivity.forgetNames()
    }
}

fun accountProblem(info: UserInfo): String? {
    val exp = info.expDate
    return when {
        !info.auth -> "Wrong username or password"
        info.status != null && !info.status.equals("Active", ignoreCase = true) -> "Account status: ${info.status}"
        exp != null && exp * 1000 < System.currentTimeMillis() -> "Subscription expired on ${formatDate(exp)}"
        else -> null
    }
}

/** "5,537 channels", "1 movie", "2,105 series". */
fun countLabel(type: ContentType, n: Int): String {
    val number = java.text.NumberFormat.getIntegerInstance(Locale.US).format(n)
    val noun = when (type) {
        ContentType.LIVE -> if (n == 1) "channel" else "channels"
        ContentType.MOVIE -> if (n == 1) "movie" else "movies"
        ContentType.SERIES -> "series"
    }
    return "$number $noun"
}

/**
 * Continue watching: play from where it stopped, with the movie's (or series') page underneath,
 * so Back from the player lands there instead of on the screen the item was picked from.
 * [withList] is kept for its callers and no longer adds a screen: Back goes player → page → Home.
 */
fun Activity.resumeWatching(entry: WatchEntry, api: XtreamApi, withList: Boolean = false) {
    val url = if (entry.type == ContentType.MOVIE) api.movieUrl(entry.id, entry.ext) else api.episodeUrl(entry.id, entry.ext ?: "mp4")
    val title = listOfNotNull(entry.title, entry.subtitle).joinToString("  ·  ")
    val player = PlayerActivity.vodIntent(this, url, title, entry.key, entry.position, entry)
    val pageId = if (entry.type == ContentType.MOVIE) entry.id else entry.seriesId
    if (pageId == null) {
        startActivity(player)
        return
    }
    val page = TitlePages.intent(this, StreamItem(entry.type, pageId, entry.title, entry.image, null, entry.ext, null, null))
    // Back goes player -> the title's page -> where it was picked (Home). The old grid of all movies
    // or series is no longer put under the page (owner, 21 Nov: it showed the 2.x series grid).
    startActivities(arrayOf(page, player))
}

/** Long-press on a Continue watching card: ask first, so a long OK press can't wipe progress by accident. */
fun confirmRemoveProgress(activity: Activity, prefs: Prefs, item: StreamItem, onRemoved: () -> Unit) {
    // Glint's own window (step 6): Keep is highlighted first; removing is soft red.
    GlintWindow.confirm(activity, "Remove from Continue watching?", runCatching { Versions.shownName(item.copy(name = item.name.substringBefore("  ·  "))) }.getOrDefault(item.name) + ". The saved place is deleted too.", "Remove", danger = true, keep = "Keep") {
        // Kept for Undo (approved picture 6-5): the entry and its place come back as they were.
        val kept = (prefs.continueWatching(ContentType.MOVIE) + prefs.continueWatching(ContentType.SERIES)).firstOrNull { it.key == item.id }
        prefs.removeByHand(item.id)
        onRemoved()
        if (kept != null) MessagePill.showWithUndo(activity, "Removed from Continue watching", R.drawable.ic_g_trash) {
            prefs.saveProgress(kept)
            prefs.savePosition(kept.key, kept.position)
            onRemoved()
        } else showToast(activity, "Removed from Continue watching", android.widget.Toast.LENGTH_SHORT)
    }
}

fun formatDate(unixSeconds: Long): String =
    SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(unixSeconds * 1000))

/**
 * A running time for chips: "2h", "1h 45m", "52m" (TV 4 Dec: "2h 0m" reads as a fault). [long] gives the
 * words form: "2 h", "1 h 45 min", "52 min". Null for 0 or less.
 */
fun lengthText(minutes: Int, long: Boolean = false): String? {
    if (minutes <= 0) return null
    val h = minutes / 60
    val m = minutes % 60
    val hs = if (long) "$h h" else "${h}h"
    val ms = if (long) "$m min" else "${m}m"
    return when { h == 0 -> ms; m == 0 -> hs; else -> "$hs $ms" }
}

/**
 * b25: every clock in the app follows Settings > Look > Clock (24 hours by default, or 12 hours).
 * The choice is read once and kept here, so the guide's drawing and the player's second-by-second clock
 * don't read the settings file each time.
 */
object Clock {
    @Volatile var is24: Boolean? = null
    private fun on24(): Boolean = is24 ?: runCatching { Prefs(XtreamApp.context).clock24 }.getOrDefault(true).also { is24 = it }
    fun pattern(): String = if (on24()) "HH:mm" else "h:mm a"
    fun fmt(): SimpleDateFormat = SimpleDateFormat(pattern(), Locale.getDefault())
}

fun formatDuration(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
}

fun Activity.goToLogin() {
    startActivity(Intent(this, PlaylistsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    finish()
}

private val AVATAR_COLORS = intArrayOf(
    0xFF3D8BFD.toInt(), 0xFF8A5CF6.toInt(), 0xFF14B8A6.toInt(),
    0xFFF97316.toInt(), 0xFFEC4899.toInt(), 0xFF22C55E.toInt(),
)

/** Colour of a playlist's initial circle (stable per playlist). */
fun avatarColor(playlistId: String): Int = AVATAR_COLORS[Math.floorMod(playlistId.hashCode(), AVATAR_COLORS.size)]

/**
 * The small trail a title's page shows under the mark (approved 18 Nov: "Movies  ›  Drama"): the
 * page it was opened from and the row the highlight was in, read from the row's own title.
 */
fun trailFrom(focus: View?, column: android.view.ViewGroup?, section: String): String {
    var p: View? = focus
    while (p != null && p.parent !== column) p = p.parent as? View
    val row = p ?: return section
    val i = column?.indexOfChild(row) ?: -1
    // The row's title: the view just before it in the column, or the first text inside its own box.
    fun firstText(v: View?): android.widget.TextView? = when (v) {
        is android.widget.TextView -> v.takeIf { it.visibility == View.VISIBLE && it.text.isNotBlank() }
        is android.view.ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { firstText(v.getChildAt(it)) }
        else -> null
    }
    // A row that is not a list of cards carries its own title; else the title stands just before it
    // (a line of its own, or a line with a switch beside the words).
    val title = (if (row !is androidx.recyclerview.widget.RecyclerView) firstText((row as? android.view.ViewGroup)?.getChildAt(0)) else null)
        ?: firstText(column?.getChildAt(i - 1))
    val words = title?.text?.toString()?.split("   ")?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() } ?: return section
    return "$section  ›  $words"
}

val scaleOnFocus = View.OnFocusChangeListener { v, hasFocus ->
    FocusFx.grow(v, hasFocus)
    val glow = Prefs.posterGlowNow(v.context)
    // In a row or grid: the others dim a little so the highlighted one stands out.
    val parent = v.parent as? androidx.recyclerview.widget.RecyclerView ?: return@OnFocusChangeListener
    if (!glow) return@OnFocusChangeListener
    if (hasFocus) {
        for (i in 0 until parent.childCount) {
            val c = parent.getChildAt(i)
            dimCard(c, c !== v)
        }
    } else {
        parent.post {
            if (!parent.hasFocus()) for (i in 0 until parent.childCount) dimCard(parent.getChildAt(i), false)
        }
    }
}

/**
 * Dims a card with a dark overlay rather than see-through alpha: a see-through card is drawn
 * twice (into its own layer, then onto the screen) on every frame while a grid scrolls, which
 * TV graphics chips can't keep up with. The overlay looks the same and costs nothing.
 */
fun dimCard(card: View, dim: Boolean) {
    // Only the poster picture fades (an image draws its own transparency directly, no extra layer),
    // so dimming costs nothing while the grid scrolls; the card's frame and text stay put.
    val image = card.findViewById<ImageView?>(R.id.image)
    if (image == null) {
        card.animate().alpha(if (dim) 0.72f else 1f).setDuration(GlintMotion.CARD_DIM).start()
        return
    }
    // Glint posters sit over the hero picture: darkened, never see-through.
    if (image is CleanPosterView) { image.dimmed = dim; return }
    val to = if (dim) 0.55f else 1f
    if (image.alpha == to) return
    image.animate().alpha(to).setDuration(GlintMotion.CARD_DIM).start()
}

/** A colour from the screen's theme (Settings > Look > Theme): text, surfaces, accent… */
fun Context.themeColor(attr: Int): Int {
    val value = android.util.TypedValue()
    theme.resolveAttribute(attr, value, true)
    return if (value.resourceId != 0) androidx.core.content.ContextCompat.getColor(this, value.resourceId) else value.data
}

/** Simple list of focusable rows with a title and optional subtitle. */
class TextAdapter<T>(
    private val layout: Int,
    private val bind: (VH, T) -> Unit,
    private val onClick: (Int, T) -> Unit,
    private val onLongClick: ((Int, T) -> Unit)? = null,
    /** Called when a row gets the highlight. */
    private val onFocus: ((Int, T) -> Unit)? = null,
) : RecyclerView.Adapter<TextAdapter.VH>() {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.title)
        val subtitle: TextView? = view.findViewById(R.id.subtitle)
    }

    var items: List<T> = emptyList()
        private set
    var activeIndex = -1
        set(value) {
            val old = field
            field = value
            // A payload rebinds in place: no fade that swaps the row and drops its focus.
            if (old in items.indices) notifyItemChanged(old, "active")
            if (value in items.indices) notifyItemChanged(value, "active")
        }

    fun submit(list: List<T>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(layout, parent, false))

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        bind(holder, items[position])
        holder.itemView.isActivated = position == activeIndex
        onFocus?.let { focus ->
            holder.itemView.setOnFocusChangeListener { _, hasFocus ->
                val p = holder.bindingAdapterPosition
                if (hasFocus && p != RecyclerView.NO_POSITION) focus(p, items[p])
            }
        }
        holder.itemView.setOnClickListener {
            val p = holder.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) onClick(p, items[p])
        }
        val longClick = onLongClick
        if (longClick != null) {
            holder.itemView.setOnLongClickListener {
                val p = holder.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) longClick(p, items[p])
                true
            }
        }
    }
}

/** Test builds (5 Dec, Home start on the TV): main-thread time spent building and filling cards. */
/**
 * Speed markers (test builds only, 8 Dec, to remove at the clean-up r13): how long each part of a page took in one
 * frame. [frame] writes one line when the parts together took 8 ms or more.
 */
internal object SlowMark {
    private val ms = LinkedHashMap<String, Double>()
    private val n = HashMap<String, Int>()
    inline fun <T> time(tag: String, block: () -> T): T {
        if (!BuildConfig.GLINT_TEST) return block()
        val t = System.nanoTime()
        try { return block() } finally { add(tag, (System.nanoTime() - t) / 1e6) }
    }
    fun add(tag: String, v: Double) { ms[tag] = (ms[tag] ?: 0.0) + v; n[tag] = (n[tag] ?: 0) + 1 }
    private var b = 0; private var bMs = 0L; private var f = 0; private var fMs = 0L
    fun frame(where: String) {
        if (!BuildConfig.GLINT_TEST) return
        if (CardCost.builds != b) { add("cards built", (CardCost.buildMs - bMs).toDouble()); n["cards built"] = CardCost.builds - b }
        if (CardCost.fills != f) { add("cards filled", (CardCost.fillMs - fMs).toDouble()); n["cards filled"] = CardCost.fills - f }
        b = CardCost.builds; bMs = CardCost.buildMs; f = CardCost.fills; fMs = CardCost.fillMs
        val top = ms.filterKeys { !it.startsWith("page ") }.values.sum()
        val page = (ms["page measure"] ?: 0.0) + (ms["page layout"] ?: 0.0)
        if (page >= 8 || top >= 8) android.util.Log.i("GlintSlow", where + " " + ms.entries.joinToString(", ") { "%s %.1f ms x%d".format(it.key, it.value, n[it.key] ?: 0) })
        ms.clear(); n.clear()
    }
}

internal object CardCost {
    var builds = 0; var buildMs = 0L
    var fills = 0; var fillMs = 0L; var nameMs = 0L; var pictureMs = 0L
    fun line() = "cards built $builds in $buildMs ms, filled $fills in $fillMs ms (names $nameMs, pictures $pictureMs)"
}

/** How a picture is asked for a second time from a server that refused the app ("403"). */
private const val BROWSER_AGENT = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"

/** Poster / logo placeholder while loading: a faint flat tint (static, so nothing redraws). */
private val PLACEHOLDER_TINT = android.graphics.drawable.ColorDrawable(0x1FFFFFFF)

/** Channels as rows (grid=false) or movies/series as posters (grid=true). */
class ItemAdapter(
    private val grid: Boolean,
    private val onClick: (Int, StreamItem) -> Unit,
    private val onLongClick: ((Int, StreamItem) -> Unit)?,
    /** Optional row layout (Home rows); defaults to poster grid / channel list. */
    private val layout: Int? = null,
    /** Called when an item gets focus (the browse screen's info strip). */
    private val onFocusItem: ((StreamItem) -> Unit)? = null,
    /** Extra filling for a row (Live TV: what is on now). */
    private val onBindExtra: ((VH, StreamItem) -> Unit)? = null,
) : RecyclerView.Adapter<ItemAdapter.VH>() {

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        /** The picture on the card now, once it has loaded (a refresh of the card does not ask for it again). */
        var pictureOf: String? = null
        val image: ImageView = view.findViewById(R.id.image)
        val title: TextView = view.findViewById<TextView>(R.id.title).also { ArabicLines.follow(it) }
        val subtitle: TextView = view.findViewById(R.id.subtitle)
        val fav: TextView? = view.findViewById(R.id.fav)
        /** Poster grid: rating in a small badge on the picture. */
        val ratingBadge: TextView? = view.findViewById(R.id.rating)
        val watchProgress: android.widget.ProgressBar? = view.findViewById(R.id.watch_progress)
        val epgNow: TextView? = view.findViewById(R.id.epg_now)
        val epgBar: android.widget.ProgressBar? = view.findViewById(R.id.epg_bar)
    }

    var items: List<StreamItem> = emptyList()
        private set
    var favorites: Set<String> = emptySet()
    /** Series with new episodes ("NEW" badge on the poster). */
    var newIds: Set<String> = emptySet()

    /**
     * New items for the list. The highlight stays on the same title: the same titles in the same
     * order only refresh the cards in place; a changed list puts the highlight back on that title (or
     * the same place). Refilling a row with notifyDataSetChanged threw its cards away, so coming back
     * from a title's page moved the highlight to the row above (TV, 2026-11-07).
     */
    fun submit(list: List<StreamItem>) {
        if (BuildConfig.GLINT_TEST) SlowMark.add("row submitted", 0.0)
        val rv = recycler
        val focusedPos = rv?.takeIf { it.hasFocus() }?.focusedChild?.let { rv.getChildAdapterPosition(it) } ?: RecyclerView.NO_POSITION
        val focused = items.getOrNull(focusedPos)
        val sameTitles = list.size == items.size && list.indices.all { list[it].id == items[it].id && list[it].type == items[it].type }
        items = list
        if (sameTitles) {
            // With a payload the cards are refreshed in place (without one, a card can be swapped for
            // another during the change, and the highlight on it is lost).
            notifyItemRangeChanged(0, list.size, "refresh")
            return
        }
        notifyDataSetChanged()
        if (focused == null || rv == null || list.isEmpty()) return
        val at = list.indexOfFirst { it.id == focused.id && it.type == focused.type }.takeIf { it >= 0 } ?: focusedPos.coerceAtMost(list.size - 1)
        rv.scrollToPosition(at)
        rv.post { rv.layoutManager?.findViewByPosition(at)?.requestFocus() }
    }

    override fun getItemCount() = items.size

    private var recycler: RecyclerView? = null

    /**
     * A grid builds about 48 cards the first time it scrolls (a slow step: the first hold of a
     * direction stuttered). Build them while the screen has nothing else to do.
     */
    private fun prepareSpareCards(rv: RecyclerView) {
        var built = 0
        android.os.Looper.myQueue().addIdleHandler {
            if (!rv.isAttachedToWindow || rv.recycledViewPool.getRecycledViewCount(0) >= 24) return@addIdleHandler false
            // Not while an animation that must stay smooth runs (the start screen's hand-off: this
            // work took a third of its time on the TV): it goes on afterwards.
            if (android.os.SystemClock.uptimeMillis() < quietUntil) return@addIdleHandler true
            val before = rv.recycledViewPool.getRecycledViewCount(0)
            rv.recycledViewPool.putRecycledView(createViewHolder(rv, 0))
            // The store is full (five, unless the list asked for more): more cards would be built and thrown away
            // (every Home row built 24 and kept 5 at each start: 3 Dec).
            ++built < 24 && rv.recycledViewPool.getRecycledViewCount(0) > before
        }
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        recycler = recyclerView
        live.add(this)
        if (grid) prepareSpareCards(recyclerView)
        // 1.1E: posters on screen fill in their real scores.
        if (grid) Ratings.attachPosters(recyclerView, this)
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        if (recycler === recyclerView) recycler = null
    }

    companion object {
        /** No idle-time card building before this moment (uptime); see prepareSpareCards. */
        @Volatile var quietUntil = 0L
        private val live = java.util.Collections.newSetFromMap(java.util.WeakHashMap<ItemAdapter, Boolean>())

        /** The internet is back: every card whose picture failed meanwhile is drawn again (2026-11-13). */
        fun networkBack() {
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                for (a in live.toList()) a.retryOffline()
            }, 3000)
        }
    }

    private fun retryOffline() {
        if (failedOffline.isEmpty() || recycler == null) return
        val again = failedOffline.toSet()
        failedOffline.clear()
        items.forEachIndexed { i, it -> if (it in again) notifyItemChanged(i) }
    }

    /** Cards whose picture failed for lack of internet: drawn again when the connection is back. */
    private val failedOffline = java.util.Collections.newSetFromMap(java.util.WeakHashMap<StreamItem, Boolean>())

    /** Pictures already asked for (so scrolling back and forth doesn't ask again). */
    private val prefetched = HashSet<String>()

    /**
     * The card's picture: the provider's, or MDBList's poster when the provider has none or its
     * link is dead (known only for titles whose scores are saved).
     */
    private fun loadPoster(holder: VH, item: StreamItem) {
        if (item.id.startsWith("more:")) {
            holder.pictureOf = null
            holder.image.dispose()
            holder.image.setImageDrawable(SeeAllDrawable(holder.image.context, item.name))
            return
        }
        val own = Ratings.shownPoster(item)
        // The provider's poster, the saved one, or the one TMDB is already known to have for the title
        // (a title with a logo and a wide picture in the hero stood as a card with no poster: owner, 2026-11-17).
        val url = TitleArt.poster(holder.image.context, item)
        if (refreshing && url != null && holder.pictureOf == "${item.type}:${item.id}:$url") return
        holder.pictureOf = null
        if (url == null && item.type != ContentType.LIVE) (holder.itemView.context as? androidx.lifecycle.LifecycleOwner)?.lifecycleScope?.launch {
            // Not known yet: TMDB is asked once for the title (remembered), and the card takes its poster.
            val found = TitleArt.art(holder.itemView.context, item)?.posterUrl ?: return@launch
            if (items.getOrNull(holder.bindingAdapterPosition) === item) holder.image.load(found) {
                crossfade(120)
                error(NamePoster(holder.image.context, Versions.shownName(item)))
            }
        }
        if (BuildConfig.APPLICATION_ID.endsWith(".glinttest")) android.util.Log.i("GlintPoster", "card ${item.id}: provider picture ${if (item.image.isNullOrBlank()) "none" else "yes (" + item.image.substringAfterLast('.').take(5) + ", " + (if (item.image.startsWith("https")) "https" else "http") + ")"}, saved ${Ratings.posterFor(item) != null}, loading ${when { url == null -> "nothing"; url == item.image -> "the provider's"; else -> "TMDB's" }}")
        holder.image.load(url) {
            // Short fade over a still placeholder: a moving shimmer on every card still loading,
            // plus long fades, keep the whole grid redrawing while it scrolls.
            crossfade(120)
            placeholder(PLACEHOLDER_TINT)
            // No poster, or one that will not load: the title's name on a quiet card of its own
            // tone (the flat grey box "looked weird": owner, 2026-11-17).
            val named = NamePoster(holder.image.context, Versions.shownName(item))
            error(named)
            fallback(named)
            val arrived = { if (items.getOrNull(holder.bindingAdapterPosition) === item && url != null) holder.pictureOf = "${item.type}:${item.id}:$url" }
            listener(onSuccess = { _, _ -> arrived() }, onError = { _, result ->
                val t = result.throwable
                if (BuildConfig.APPLICATION_ID.endsWith(".glinttest")) android.util.Log.i("GlintPoster", "card ${item.id} failed: ${t.javaClass.simpleName} ${(t as? coil.network.HttpException)?.response?.code ?: ""}")
                if (t is java.net.UnknownHostException || t is java.net.ConnectException || t is java.net.SocketTimeoutException) failedOffline.add(item)
            })
            if (own != null) listener(onSuccess = { _, _ -> arrived() }, onError = { _, result ->
                val t = result.throwable
                if (BuildConfig.APPLICATION_ID.endsWith(".glinttest")) android.util.Log.i("GlintPoster", "card ${item.id} failed: ${t.javaClass.simpleName} ${(t as? coil.network.HttpException)?.response?.code ?: ""}")
                if (t is java.net.UnknownHostException || t is java.net.ConnectException || t is java.net.SocketTimeoutException) {
                    failedOffline.add(item)
                    // The TV is online: it is this picture server that is away, so the other places are tried (b24).
                    if (!Jobs.online) return@listener
                }
                fun retry(other: String) {
                    // Still the same title on this card (cards are reused while scrolling).
                    if (items.getOrNull(holder.bindingAdapterPosition) === item) holder.image.load(other) {
                        placeholder(PLACEHOLDER_TINT)
                        error(NamePoster(holder.image.context, Versions.shownName(item)))
                    }
                }
                fun elsewhere() {
                    val other = Ratings.posterFor(item)
                    if (other != null) { retry(other); return }
                    // No saved poster: TMDB's, when the title is known there (one question, remembered).
                    val owner = holder.itemView.context as? androidx.lifecycle.LifecycleOwner ?: return
                    owner.lifecycleScope.launch {
                        val art = TitleArt.art(holder.itemView.context, item)
                        art?.posterUrl?.let { retry(it) }
                    }
                }
                // "Forbidden": some picture servers turn away anything that does not say it is a
                // browser (new titles stood without their poster: owner, 2026-11-17). Asked once
                // more the way a browser asks; only then the other places.
                if ((t as? coil.network.HttpException)?.response?.code == 403 && items.getOrNull(holder.bindingAdapterPosition) === item) {
                    holder.image.load(own) {
                        addHeader("User-Agent", BROWSER_AGENT)
                        addHeader("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                        // (And as a picture on the server's own pages: some only serve those.)
                        runCatching { java.net.URL(own) }.getOrNull()?.let { u -> addHeader("Referer", u.protocol + "://" + u.host + "/") }
                        placeholder(PLACEHOLDER_TINT)
                        error(NamePoster(holder.image.context, Versions.shownName(item)))
                        listener(
                            onSuccess = { _, _ -> if (BuildConfig.APPLICATION_ID.endsWith(".glinttest")) android.util.Log.i("GlintPoster", "card ${item.id}: loaded when asked as a browser") },
                            onError = { _, again ->
                                if (BuildConfig.APPLICATION_ID.endsWith(".glinttest")) android.util.Log.i("GlintPoster", "card ${item.id}: refused as a browser too: ${again.throwable.javaClass.simpleName} ${(again.throwable as? coil.network.HttpException)?.response?.code ?: ""}")
                                elsewhere()
                            },
                        )
                    }
                    return@listener
                }
                elsewhere()
            })
        }
    }

    /** Start the picture two rows ahead now, at the size it will be shown. */
    private fun prefetchAhead(holder: VH, position: Int) {
        // Only while moving inside the list: a newly shown category loads its own posters first.
        if (recycler?.hasFocus() != true) return
        val w = holder.image.width
        val h = holder.image.height
        if (w <= 0 || h <= 0) return
        val ahead = if (grid) 12 else 8
        val url = items.getOrNull(position + ahead)?.let { Ratings.shownPoster(it) } ?: return
        if (url.isBlank() || !prefetched.add(url)) return
        val context = holder.image.context
        coil.Coil.imageLoader(context).enqueue(
            coil.request.ImageRequest.Builder(context).data(url).size(w, h).build(),
        )
    }

    /**
     * A card still animating (the highlight growing or shrinking) as it scrolls away counts as busy,
     * and Android would throw it away and build a new one, a slow step done many times a second while
     * a direction is held. Stop the animation and reuse the card instead.
     */
    override fun onFailedToRecycleView(holder: VH): Boolean {
        resetCard(holder.itemView)
        return true
    }

    override fun onViewRecycled(holder: VH) = resetCard(holder.itemView)

    private fun resetCard(v: View) {
        v.animate().cancel()
        v.scaleX = 1f
        v.scaleY = 1f
        v.translationY = 0f
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        if (BuildConfig.DEBUG) android.util.Log.v("ItemInflate", "new card")
        val t0 = if (BuildConfig.GLINT_TEST) android.os.SystemClock.uptimeMillis() else 0L
        val view = LayoutInflater.from(parent.context)
            .inflate(layout ?: if (grid) R.layout.item_poster else R.layout.item_channel, parent, false)
        if (grid) {
            view.onFocusChangeListener = scaleOnFocus
            FocusFx.markGrows(view)
        }
        return VH(view).also { if (BuildConfig.GLINT_TEST) { CardCost.builds++; CardCost.buildMs += android.os.SystemClock.uptimeMillis() - t0 } }
    }

    /**
     * A favourite added or removed (payload "fav"): only the card's favourite mark changes. The whole card was bound
     * again before, and every poster on screen faded back in (owner, 28 Nov: "the rest of the posters flashing").
     */
    override fun onBindViewHolder(holder: VH, position: Int, payloads: MutableList<Any>) {
        if (payloads.isNotEmpty() && payloads.all { it == "fav" }) {
            val item = items.getOrNull(position) ?: return
            holder.fav?.visibility = if (WorkKeys.favourite(favorites, item)) View.VISIBLE else View.GONE
            return
        }
        refreshing = true
        try { onBindViewHolder(holder, position) } finally { refreshing = false }
    }

    /** True while a card is only refreshed in place: its picture, when it is the same, stays. */
    private var refreshing = false

    override fun onBindViewHolder(holder: VH, position: Int) {
        if (!BuildConfig.GLINT_TEST) { fill(holder, position); return }
        val t0 = android.os.SystemClock.uptimeMillis()
        fill(holder, position)
        val t1 = android.os.SystemClock.uptimeMillis()
        CardCost.fills++; CardCost.fillMs += t1 - t0
    }

    private fun fill(holder: VH, position: Int) {
        val item = items[position]
        // Movies and series: the name without quality and language words (copies are one card).
        val n0 = if (BuildConfig.GLINT_TEST) android.os.SystemClock.uptimeMillis() else 0L
        holder.title.text = Versions.shownName(item)
        if (BuildConfig.GLINT_TEST) CardCost.nameMs += android.os.SystemClock.uptimeMillis() - n0
        val badge = holder.ratingBadge
        if (badge != null) {
            // The provider's own ★ rating is no longer shown (1.1E: only real IMDb / Rotten Tomatoes scores).
            badge.visibility = View.GONE
            holder.subtitle.text = item.note ?: ""
            holder.subtitle.visibility = if (item.note == null) View.GONE else View.VISIBLE
        } else {
            holder.subtitle.text = item.note ?: if (grid) "" else item.num ?: ""
        }
        // 1.1E: real scores (known ones only, never fetched for a list) replace the provider's ★.
        if (item.type != ContentType.LIVE && item.note == null) {
            val scores = Ratings.forPoster(holder.itemView.context, item)
            if (scores != null && !scores.isEmpty) {
                holder.ratingBadge?.visibility = View.GONE
                // Small cards (More like this) have room for IMDb only. Never "…": cutting the line
                // inside the drawn IMDb label turned it into boxes (2026-11-07).
                val narrow = (holder.itemView.layoutParams?.width ?: 0) in 1..(130 * holder.itemView.resources.displayMetrics.density).toInt()
                val shown = if (narrow && scores.imdb != null) RatingBadges.Scores(scores.imdb, null) else scores
                holder.subtitle.ellipsize = null
                holder.subtitle.text = RatingBadges.line(holder.itemView.context, shown, holder.itemView.context.themeColor(R.attr.appTextSecondary))
                holder.subtitle.visibility = View.VISIBLE
            }
        }
        (holder.image as? PosterImageView)?.award = Ratings.awardFor(item)
        holder.itemView.findViewById<TextView?>(R.id.score_chip)?.let { chip ->
            val scores = if (item.note != null && item.ratingId != null && item.type != ContentType.LIVE) Ratings.forPoster(chip.context, item) else null
            chip.text = scores?.let { RatingBadges.line(chip.context, it, 0xFFFFFFFF.toInt()) }
            chip.visibility = if (scores == null) View.GONE else View.VISIBLE
        }
        holder.watchProgress?.apply {
            visibility = if (item.progress >= 0f) View.VISIBLE else View.GONE
            progress = (item.progress.coerceAtLeast(0f) * 1000).toInt()
        }
        // Recycled rows may still be dimmed from the focus effect.
        if (!holder.itemView.hasFocus()) {
            holder.itemView.alpha = 1f
            // A poster scrolling into view while the grid has the highlight arrives already dimmed
            // (Settings > Look > Highlighted poster: glow), like the others around the highlight.
            holder.image.animate().cancel()
            val dim = grid && recycler?.hasFocus() == true && Prefs.posterGlowNow(holder.itemView.context)
            val clean = holder.image as? CleanPosterView
            if (clean != null) clean.dimmed = dim else holder.image.alpha = if (dim) 0.55f else 1f
        }
        holder.itemView.findViewById<View?>(R.id.new_badge)?.visibility = if (item.id in newIds) View.VISIBLE else View.GONE
        onBindExtra?.invoke(holder, item)
        val focusCallback = onFocusItem
        if (focusCallback != null) {
            holder.itemView.setOnFocusChangeListener { v, hasFocus ->
                // The new-episode card has its own white ring and no glow (as on the Series page).
                if (grid && layout != R.layout.item_g_new_episode) scaleOnFocus.onFocusChange(v, hasFocus)
                val p = holder.bindingAdapterPosition
                if (hasFocus && p != RecyclerView.NO_POSITION) focusCallback(items[p])
            }
        }
        holder.fav?.visibility = if (WorkKeys.favourite(favorites, item)) View.VISIBLE else View.GONE
        val p0 = if (BuildConfig.GLINT_TEST) android.os.SystemClock.uptimeMillis() else 0L
        loadPoster(holder, item)
        if (BuildConfig.GLINT_TEST) CardCost.pictureMs += android.os.SystemClock.uptimeMillis() - p0
        prefetchAhead(holder, position)
        holder.itemView.setOnClickListener {
            val p = holder.bindingAdapterPosition
            if (p != RecyclerView.NO_POSITION) onClick(p, items[p])
        }
        val longClick = onLongClick
        if (longClick != null) {
            holder.itemView.setOnLongClickListener {
                val p = holder.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) longClick(p, items[p])
                true
            }
        } else {
            holder.itemView.setOnLongClickListener(null)
        }
    }
}

/**
 * Vertical lists and grids on TV: keep the highlighted row a little above the middle and glide
 * there, instead of scrolling in jumps only when the highlight reaches the bottom edge (new rows
 * then also appear before they are needed).
 */
fun centerOnFocus(parent: RecyclerView, child: View, immediate: Boolean): Boolean {
    val dy = (child.top + child.height / 2) - (parent.height * 9 / 20)
    if (Math.abs(dy) < 4) return false
    // While a direction is held, straight to the next row: gliding animations would pile up.
    if (immediate || RemoteHold.active) parent.scrollBy(0, dy) else parent.smoothScrollBy(0, dy)
    return true
}

class CenterGridLayoutManager(context: Context, spanCount: Int) : androidx.recyclerview.widget.GridLayoutManager(context, spanCount) {
    /**
     * Up and Down stay in the grid (instead of jumping into the category list): Down on the last
     * row stays there; Down onto a shorter last row goes to its last poster; a row not drawn yet
     * (a held button outruns the drawing) is brought in first. Up from the first row leaves normally.
     */
    override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
        if (direction != View.FOCUS_DOWN && direction != View.FOCUS_UP) return null
        val item = findContainingItemView(focused) ?: return null
        // Count from a move still waiting for its row to appear, so quick presses all add up.
        val from = if (pending != RecyclerView.NO_POSITION) pending else getPosition(item)
        val lastRowStart = ((itemCount - 1) / spanCount) * spanCount
        val next = if (direction == View.FOCUS_DOWN) {
            if (from >= lastRowStart) return focused
            minOf(from + spanCount, itemCount - 1)
        } else {
            if (from < spanCount) return null
            from - spanCount
        }
        findViewByPosition(next)?.let { pending = RecyclerView.NO_POSITION; return it }
        pending = next
        scrollToPosition(next)
        focused.post {
            if (pending == next) {
                pending = RecyclerView.NO_POSITION
                findViewByPosition(next)?.requestFocus()
            }
        }
        return focused
    }

    private var pending = RecyclerView.NO_POSITION

    override fun requestChildRectangleOnScreen(
        parent: RecyclerView, child: View, rect: android.graphics.Rect, immediate: Boolean, focusedChildVisible: Boolean,
    ): Boolean = centerOnFocus(parent, child, immediate)

    override fun onAttachedToWindow(view: RecyclerView) {
        super.onAttachedToWindow(view)
        FocusBox.reserve(view)
    }

    /**
     * Keep the next row ready above and below the screen (built and its posters loading), so the
     * row sliding in is already drawn. Not on TVs short of memory.
     */
    private val light = Look.isLightDevice(context)

    override fun calculateExtraLayoutSpace(state: RecyclerView.State, extraLayoutSpace: IntArray) {
        if (light) return super.calculateExtraLayoutSpace(state, extraLayoutSpace)
        val extra = height / 3
        extraLayoutSpace[0] = extra
        extraLayoutSpace[1] = extra
    }
}

/**
 * Row (or list) for the remote: holding Left/Right (Up/Down for a list) keeps the highlight in
 * the row and scrolls it, instead of jumping out to whatever is nearest when the next item isn't
 * on screen yet. At the ends the highlight stays put.
 */
open class RowLayoutManager(context: android.content.Context, @RecyclerView.Orientation orientation: Int = HORIZONTAL, private val center: Boolean = false) :
    LinearLayoutManager(context, orientation, false) {

    override fun onLayoutChildren(recycler: RecyclerView.Recycler?, state: RecyclerView.State?) {
        val tag = (if (state?.isMeasuring == true) "row measure" else "row layout") + (if (childCount == 0) " (empty)" else "") + (if (state?.didStructureChange() == true) " (changed)" else "")
        SlowMark.time(tag) { super.onLayoutChildren(recycler, state) }
    }

    override fun requestChildRectangleOnScreen(
        parent: RecyclerView, child: View, rect: android.graphics.Rect, immediate: Boolean, focusedChildVisible: Boolean,
    ): Boolean {
        if (center && orientation == VERTICAL) return centerOnFocus(parent, child, immediate)
        // Stop with room around the focused item, not flush at the edge.
        val room = (FocusFx.ROOM_DP * parent.resources.displayMetrics.density).toInt()
        val wide = android.graphics.Rect(rect)
        if (orientation == HORIZONTAL) wide.inset(-room, 0) else wide.inset(0, -room)
        // While a direction is held (review 1.1F, episode rows), straight to the next card: a glide
        // started on every repeat piles up.
        return super.requestChildRectangleOnScreen(parent, child, wide, immediate || RemoteHold.active, focusedChildVisible)
    }

    override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
        val forward = if (orientation == HORIZONTAL) View.FOCUS_RIGHT else View.FOCUS_DOWN
        val backward = if (orientation == HORIZONTAL) View.FOCUS_LEFT else View.FOCUS_UP
        if (direction != forward && direction != backward) return null
        val item = findContainingItemView(focused) ?: return null
        // Count from a move still waiting for its row to appear, so quick presses all add up.
        val from = if (pending != RecyclerView.NO_POSITION) pending else getPosition(item)
        val next = from + if (direction == forward) 1 else -1
        // Ends: along a row, stay. A list's last item stays too (Down would jump to whatever is
        // nearest, often another list); Up from its first item leaves normally (search, tabs).
        if (next < 0 || next >= itemCount) return if (orientation == HORIZONTAL || next >= itemCount) focused else null
        findViewByPosition(next)?.let { pending = RecyclerView.NO_POSITION; return it }
        // Not drawn yet: bring it in, then move the highlight there once it is (the press isn't lost).
        pending = next
        scrollToPosition(next)
        focused.post {
            if (pending == next) {
                pending = RecyclerView.NO_POSITION
                findViewByPosition(next)?.requestFocus()
            }
        }
        return focused
    }

    private var pending = RecyclerView.NO_POSITION

    // Rows redrawn (highlight, counts, progress) while the list slides would glide over each
    // other for a moment: these remote-driven lists change in place, without row animations.
    override fun onAttachedToWindow(view: RecyclerView) {
        super.onAttachedToWindow(view)
        view.itemAnimator = null
        FocusBox.reserve(view)
    }
}

/**
 * Hold OK on a title already in Favourites (approved 28 Nov, the heart on its poster): the first hold only says so,
 * a second hold within a few seconds removes it, so a favourite is never removed by mistake. One rule for every page.
 */
object FavouriteHold {

    /** True: go on and toggle. False: it was a favourite and the person was told to hold OK again. */
    /**
     * Hold OK always acts at once (owner, 28 Nov: holding twice to remove was too much). The heart shows a title is
     * already in Favourites; a removal says how to put it back (hold OK again), so a mistake is one hold away.
     */
    @Suppress("UNUSED_PARAMETER")
    fun goOn(context: android.content.Context, prefs: Prefs, item: StreamItem): Boolean = true

    /**
     * The message after Hold OK on a title or channel (approved 3 Dec). Its card still on the screen: holding OK again
     * puts it back. [gone] (the card left the page with it): OK undoes, the list exactly as it was.
     */
    fun tell(activity: Activity, prefs: Prefs, type: ContentType, added: Boolean, before: List<StreamItem>, gone: Boolean = false, onUndone: () -> Unit) {
        val symbol = if (added) R.drawable.ic_g_heart_fill else R.drawable.ic_g_heart
        // b25 (owner, 4 Dec, mock-up 2b): every hold that changes something says so with Undo, card gone or not.
        MessagePill.showWithUndo(activity, words(type, added), symbol) { prefs.restoreFavorites(type, before); onUndone() }
    }

    fun words(type: ContentType, added: Boolean): String {
        val list = if (type == ContentType.LIVE) "favourite channels" else "My list"
        return if (added) "Added to $list" else "Removed from $list"
    }
}
