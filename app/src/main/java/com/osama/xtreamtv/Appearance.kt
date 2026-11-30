package com.osama.xtreamtv

import android.app.Activity
import android.content.res.ColorStateList
import android.widget.TextView

/** Settings > appearance: layouts, theme colour and playlist avatars. */
object Appearance {

    // Home layouts (Settings > Home layout).
    const val HOME_HERO = 0
    const val HOME_SIDE_MENU = 1
    const val HOME_TILES = 2
    const val HOME_TABS = 3
    const val HOME_DOCK = 4
    val HOME_NAMES = listOf("Hero", "Side menu", "Big tiles", "Top tabs", "Dock")

    // Movies and series layouts (Settings > Movies and series).
    const val BROWSE_SIDEBAR = 0
    const val BROWSE_FOLDING = 1
    const val BROWSE_CHIPS = 2
    const val BROWSE_PREVIEW = 3
    val BROWSE_NAMES = listOf("Sidebar", "Folding", "Chips", "Preview")

    /** Theme colours: name, colour, and the matching style in themes_accent.xml. */
    val ACCENT_NAMES = listOf("Blue", "Purple", "Teal", "Orange", "Pink", "Green", "Red", "Gold")
    val ACCENT_COLORS = intArrayOf(
        0xFF3D8BFD.toInt(), 0xFF8A5CF6.toInt(), 0xFF14B8A6.toInt(), 0xFFF97316.toInt(),
        0xFFEC4899.toInt(), 0xFF22C55E.toInt(), 0xFFE3262E.toInt(), 0xFFEAB308.toInt(),
    )
    private val ACCENT_STYLES = intArrayOf(
        R.style.Accent_Blue, R.style.Accent_Purple, R.style.Accent_Teal, R.style.Accent_Orange,
        R.style.Accent_Pink, R.style.Accent_Green, R.style.Accent_Red, R.style.Accent_Gold,
    )

    /** Avatar picker groups (A2). */
    // Step 6 (approved 29 Nov): cinematic silhouettes instead of emoji (Avatars).
    val AVATAR_GROUPS = listOf(
        "Legends" to listOf("g:ninja", "g:samurai", "g:oni", "g:dragon", "g:knight", "g:hooded"),
        "Sci-fi and horror" to listOf("g:astronaut", "g:alien", "g:robot", "g:ghost", "g:bat", "g:skullking"),
        "Cinema" to listOf("g:spy", "g:pirate", "g:clapper", "g:projector"),
    )

    /** Palettes offered with the theme colours in Settings > Look (0 = none: accent + background). */
    val PALETTE_NAMES = listOf("Default", "Coastal", "Coconut")
    private val PALETTE_STYLES = intArrayOf(0, R.style.Palette_Coastal, R.style.Palette_Coconut)
    /** Colour of each palette's dot in Settings > Look (its accent). */
    val PALETTE_DOTS = intArrayOf(0, 0xFF8FB0C4.toInt(), 0xFFC9A88A.toInt())

    /** Settings > Look > Theme: whole looks (colours, shapes, highlight, font, background art). */
    val THEMES = listOf(0 to "Default", 4 to "Glass")
    const val THEME_GLASS = 4

    /** Glass theme: Settings > Look > Background. */
    val SCENE_NAMES = listOf("Aurora", "Dusk", "Ember", "Midnight", "Coastal", "Coconut", "Ocean", "Sunset", "Daylight")
    const val SCENE_MIDNIGHT = 3
    const val SCENE_DAYLIGHT = 8
    private val SCENE_STYLES = intArrayOf(
        R.style.Scene_Aurora, R.style.Scene_Dusk, R.style.Scene_Ember, R.style.Scene_Midnight, R.style.Scene_Coastal,
        R.style.Scene_Coconut, R.style.Scene_Ocean, R.style.Scene_Sunset, R.style.Scene_Daylight,
    )
    /** Picker swatches: highlight, then the two colours of the gradient. */
    val SCENE_SWATCHES = arrayOf(
        intArrayOf(0xFF71A78A.toInt(), 0xFF273F45.toInt(), 0xFF274268.toInt()),
        intArrayOf(0xFFB481B8.toInt(), 0xFF50305F.toInt(), 0xFF2C4878.toInt()),
        intArrayOf(0xFFC39167.toInt(), 0xFF713D3A.toInt(), 0xFF4E3A61.toInt()),
        intArrayOf(0xFF45566E.toInt(), 0xFF0B1120.toInt(), 0xFF0B1120.toInt()),
        intArrayOf(0xFF718E9E.toInt(), 0xFF243641.toInt(), 0xFF4A3A2E.toInt()),
        intArrayOf(0xFFB59376.toInt(), 0xFF3D291D.toInt(), 0xFF4A4A33.toInt()),
        intArrayOf(0xFF3F8F9A.toInt(), 0xFF0F2027.toInt(), 0xFF2C5364.toInt()),
        intArrayOf(0xFFB0606E.toInt(), 0xFF3A1C4A.toInt(), 0xFF5A2A3A.toInt()),
        intArrayOf(0xFFCFE3D6.toInt(), 0xFFF1EFE8.toInt(), 0xFFD6E2F3.toInt()),
    )
    val GLASS_STYLE_NAMES = listOf("Clear", "Frosted", "Smoked")
    private val GLASS_STYLES = intArrayOf(R.style.Glass_Clear, R.style.Glass_Frosted, R.style.Glass_Smoked)
    val FOCUS_NAMES = listOf("Accent ring", "White border", "Solid colour", "Lift and glow")
    private val FOCUS_STYLES = intArrayOf(R.style.Focus_Ring, R.style.Focus_White, R.style.Focus_Solid, R.style.Focus_Lift)
    private val FOCUS_STYLES_DAYLIGHT = intArrayOf(R.style.Focus_DaylightRing, R.style.Focus_DaylightWhite, R.style.Focus_DaylightSolid, R.style.Focus_DaylightLift)

    // Glint (3.0): Settings > Look. One layout, three colour sets.
    const val LOOK_A = 0
    const val LOOK_B = 1
    const val LOOK_C = 2
    val LOOK_NAMES = listOf("Black and glass", "Pure black", "Coloured scene")
    /** Royal, the signature colour (Accent.Royal). */
    const val ROYAL = 0xFF2F5BD8.toInt()

    /**
     * Call in onCreate before setContentView: the Glint design (DESIGN.md).
     * Order matters, later wins: base palette, shapes and type, the look's scene, glass,
     * the highlight, then the accent.
     */
    /**
     * Raised by Settings after a look change (accent, top bar, Performance): every page made before it draws itself
     * again when it comes back to the front (owner, 27 Nov: a new colour showed only after the app was closed).
     */
    @Volatile var lookVersion = 0

    fun apply(activity: Activity) {
        val prefs = Prefs(activity)
        prefs.moveToGlint()
        val theme = activity.theme
        theme.applyStyle(R.style.Palette_Glass, true)
        theme.applyStyle(R.style.Look_Glint, true)
        // Video stays on the default look: the player has no wallpaper to be coloured on.
        val look = if (activity is PlayerActivity) LOOK_A else prefs.look
        theme.applyStyle(
            when (look) {
                LOOK_B -> R.style.Scene_GlintBlack
                LOOK_C -> SCENE_STYLES[prefs.glassScene.coerceIn(0, SCENE_STYLES.size - 1).let { if (it == SCENE_DAYLIGHT) SCENE_MIDNIGHT else it }]
                else -> R.style.Scene_Glint
            },
            true,
        )
        // "Performance": no see-through panels on weak TVs.
        theme.applyStyle(if (Look.isLightDevice(activity)) R.style.Glass_GlintPerf else R.style.Glass_Glint, true)
        // The top bar stays frosted glass (owner, 27 Nov: the Solid choice removed).
        theme.applyStyle(R.style.Bar_Glass, true)
        theme.applyStyle(R.style.Focus_Glint, true)
        theme.applyStyle(ACCENT_STYLES.getOrElse(prefs.glintAccent) { R.style.Accent_Royal }, true)
        theme.applyStyle(R.style.Focus_GlintWhite, true)
        Look.applyBackground(activity)
    }

    /** A playlist's avatar circle: its emoji (or first letter) on its colour. */
    fun bindAvatar(view: TextView, prefs: Prefs, playlistId: String, name: String, letterSizeSp: Float, emojiSizeSp: Float) {
        // A silhouette (step 6) or the first letter; an old emoji avatar shows the letter (no emoji on Glint screens).
        val avatar = Avatars.of(prefs.avatar(playlistId))
        if (avatar != null) {
            view.text = Avatars.text(view.context, avatar, (letterSizeSp * view.resources.displayMetrics.scaledDensity * 1.25f).toInt())
        } else {
            view.text = name.trim().firstOrNull()?.uppercase() ?: "?"
            view.textSize = letterSizeSp
        }
        val colorIndex = prefs.avatarColor(playlistId)
        val color = if (colorIndex in ACCENT_COLORS.indices) ACCENT_COLORS[colorIndex] else avatar?.colour ?: avatarColor(playlistId)
        view.backgroundTintList = ColorStateList.valueOf(color)
    }
}
