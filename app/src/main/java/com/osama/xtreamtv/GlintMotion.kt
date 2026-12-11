package com.osama.xtreamtv

import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator

/**
 * Glint's motions in ONE place (owner, 25 Nov: one library for every animation of the app, so a motion
 * is found by searching for its name and fixed here once). Times in ms, distances in dp; the TV's own
 * animation speed (1.0 on the owner's TV when read on 5 Dec; it was 0.6 earlier) still applies to them. The remote always wins: a key during
 * a motion moves on at once (DESIGN.md "Motion").
 *
 * Every screen's motions are here since 3 Dec 2026 (pp12); GlintMotionTest finds a timing written anywhere else.
 */
object GlintMotion {
    // ---- Pages ----
    // A page fading in over the one before, and closing: res/values/g_motion.xml (the XML animations read it there).
    /** The page moves in one glide of its own (FocusScrollView.glideTo). */
    const val GLIDE = 260L

    // ---- Words and pictures ----
    const val WORDS_OUT = 140L
    const val WORDS_IN = 300L

    // ---- The library page (owner, 25 Nov) ----
    /** A poster arriving in the wall fades in and grows a little (owner, 26 Nov: calmer). */
    const val POSTER_IN = 450L
    /** Posters come one after another, this far apart, in a scattered order (owner, 26 Nov: not as a batch). */
    const val POSTER_STAGGER = 600L
    /** A poster grows from this size to its own as it fades in. */
    const val POSTER_GROW_FROM = 0.96f
    /** The empty boxes breathe while the library downloads (one breath, in and out). */
    const val WALL_BREATH = 1_600L
    /** The wall's empty tiles breathe down to this (owner, 28 Nov: they must read as loading). */
    const val WALL_BREATH_LOW = 0.4f
    /** A step without a count (the matching): one pass of the light along the progress bar. */
    const val BAR_SWEEP = 2_400L   // slower (TV build 91: the page lagged while everything moved at once)
    /** The light's length on the bar (dp). */
    const val BAR_SWEEP_DP = 120
    /** The step working now: its ring grows to this and dims to [STEP_PULSE_DIM], back and forth, in [STEP_PULSE]. */
    const val STEP_PULSE = WALL_BREATH / 2
    const val STEP_PULSE_GROW = 1.22f
    const val STEP_PULSE_DIM = 0.6f
    /** "Code found" and the size stay this long (its small line fills meanwhile), then the download starts. */
    const val FOUND_HOLD = 1_500L
    /** A number counting up to its new value (the library page's "Matched so far"). */
    const val COUNT_UP = 500L
    /** A step's mark (tick, ring) pops in softly when the step changes. */
    const val MARK_IN = 200L
    /** A step of the library page stays on screen at least this long, even when the work is quicker. */
    const val STEP_MIN = 1_200L
    /** "Your library is ready" shows this long, then Home opens by itself (owner, 25 Nov). */
    const val READY_HOLD = 2_000L

    // (Motions measured in real time, whatever the TV's animation speed, end in _REAL_MS, as the logo hand-off will.)

    // ---- Notes on a screen (the "Library ready" note on Home) ----
    /** Wait after the screen's first rows are drawn, so a note never shows over a half-built screen. */
    const val NOTE_AFTER = 500L
    const val NOTE_IN = 300L
    /** dp the note slides down while it fades in. */
    const val NOTE_SLIDE_DP = 12f
    const val NOTE_STAY = 5_000L
    const val NOTE_OUT = 200L
    /** A screen with no start-screen hand-off counts as settled this long after it opened. */
    const val NOTE_SETTLE_MIN = 1_500L
    /** A note never waits longer than this for its screen to settle. */
    const val NOTE_WAIT_MAX = 8_000L
    /** How often a waiting note looks again whether its screen has settled. */
    const val NOTE_LOOK_EVERY = 300L

    /** Gentle start, gentle landing. */
    val SOFT get() = PathInterpolator(0.2f, 0f, 0f, 1f)
    val SETTLE get() = DecelerateInterpolator(1.6f)

    // ---- The three curves (pp9 tuning, 5 Dec): the same kind of motion moves the same way everywhere ----
    /** Arriving, and answering a key: starts at once, lands softly. */
    val ARRIVE get() = DecelerateInterpolator(1.6f)
    /** Leaving: starts softly, goes quickly. */
    val LEAVE get() = AccelerateInterpolator(1.4f)
    /** Travelling across the screen: gentle start, gentle landing. */
    val TRAVEL get() = PathInterpolator(0.2f, 0f, 0f, 1f)

    /** The top bar going quieter deeper down a page and back (premium pass pp1). */
    const val TOP_BAR_QUIET_MS = 220L
    /** The top bar back to full at the first row (approved 18 Nov). */
    const val TOP_BAR_FULL_MS = 180L

    // ---- Moved here at Polish (3 Dec, pp12): the values the screens already had ----
    // CatalogActivity
    const val ROWS_IN = 220L   // a page's rows fade in
    const val PAGE_SETTLE = 260L   // the page settles after a jump
    const val POSTERS_SETTLE = 360L   // posters settling as a page opens
    // CatalogActivity, FilterUi, TitleSeries
    const val SCRIM_IN = 200L   // the dimmed page behind a side panel
    // CatalogActivity
    const val BEST_IN = 250L   // the best titles in the categories panel
    const val PICTURE_OUT = 300L   // a panel's picture leaves
    const val PICTURE_IN = 350L   // a panel's picture comes
    // Common
    const val CARD_DIM = 140L   // a watched card dims or clears
    // FilterUi
    const val SIDE_OUT = 180L   // the Filter panel leaves
    const val FILTER_IN = 280L   // the Filter panel comes (pp9: every side panel in 280, out 180)
    // FocusFx
    const val GROW = 180L   // a card grows under the highlight (pp9: with the ring, RING_GLIDE, as one motion)
    const val BUTTON_GROW = 180L   // a button grows
    const val LINE_GROW = 150L   // a line or tile grows and returns
    const val JUMP_OUT = 110L   // a long jump: the rows fade out
    const val JUMP_IN = 220L   // and back in
    const val JUMP_WAIT = 30L   // with this wait between
    // FocusGlide
    const val RING_GLIDE = 180L   // the white ring travels to the next card
    // GlintIdle
    const val SLEEP_FADE = 3_000L   // fade to black before the TV sleeps
    // GlintList
    const val LIST_IN = 160L   // a list opening from a button
    // GlintPulse
    const val SPARKLE_BREATH = 700L   // the loading sparkle, one breath
    // HomeActivity
    const val PROVIDER_NOTE_IN = 250L   // the note beside the clock comes
    const val PROVIDER_NOTE_OUT = 300L   // and goes
    const val PROVIDER_NOTE_BACK = 2_000L   // "Connected again" stays this long
    const val BANNER_IN = 400L   // a banner card's picture
    // HomeIdle
    const val PREVIEW_IN = 700L   // a trailer preview fades in
    const val PREVIEW_ROWS = 500L   // the rows step down for it
    const val PREVIEW_OUT = 300L   // it fades out when it stalls
    const val PREVIEW_BELOW = 250L   // the rows below the highlighted one hide and return
    const val DRIFT_ROWS = 900L   // the rows step down for the moving picture
    const val DRIFT_SHADE = 1_200L   // the shade eases for it
    const val PREVIEW_END = 220L   // everything back when a preview ends
    const val DRIFT_BACK = 300L   // the picture back to its place
    const val FRAME_NIGHT = 1_500L   // the night veil of the picture frame
    const val FRAME_CROSS = 1_800L   // one picture of the frame into the next
    const val FRAME_WORDS = 900L   // its title and scores
    // KeyboardGuard
    const val KEYBOARD_LIFT = 160L   // a page lifts for the keyboard
    // LibraryLine, QuickMenu
    const val BAR_FILL = 600L   // a progress bar fills
    // LoginActivity
    const val FORM_LIFT = 180L   // the login form lifts for the keyboard
    // LookEffects
    const val BACKDROP_OUT = 150L   // a page's soft picture changes: out
    const val BACKDROP_IN = 350L   // and in
    const val SCENE_DRIFT = 3_000L   // a background scene, one way
    // MessagePill
    const val PILL_IN = 150L   // a message pill comes
    const val PILL_OUT = 200L   // and goes
    // MissingTitleActivity, TitleActivity
    const val FOLD = 220L   // a title page folds to its small top
    const val TITLE_PREVIEW_IN = 600L   // the preview on a title page
    const val TRAILER_COVER_OUT = 300L   // the cover over a trailer lifts
    // PinLock
    const val PIN_SHAKE_1 = 50L   // a wrong PIN shakes: three parts
    const val PIN_SHAKE_2 = 70L
    const val PIN_SHAKE_3 = 60L
    // PlayCard, PlayerActivity, PlayerNotes
    const val PANEL_IN = 200L   // a card or panel over the video comes
    const val PANEL_OUT = 150L   // and goes
    // PlayerActivity
    const val VIDEO_IN = 600L   // the video's first picture
    const val END_WAIT = 520L   // the end screen waits for the video to leave
    const val END_IN = 300L   // then comes
    const val END_VIDEO_OUT = 250L   // the video leaves
    const val SIGN_OUT = 200L   // and goes
    /** Chosen from the quick menu, the Filter panel waits at most this long for its numbers (pp9: one hand-over). */
    const val FILTER_WAIT_FROM_MENU = 180L
    const val FILTER_WAIT = 350L
    const val SIGN_IN = 80L   // a small sign over the video (pause, seek)
    // QuickMenu
    const val MENU_SCRIM_IN = 200L   // the page dims behind the quick menu
    const val MENU_IN = 280L   // the quick menu slides in
    const val MENU_LINE_IN = 240L   // pp8: each line of the quick menu fades in after the one above
    const val MENU_LINE_STEP = 35L   // this far apart
    const val MENU_LINE_DP = 14f   // sliding in this far from the right
    const val MENU_OUT = 180L   // and out
    const val MENU_BAR_WAIT = 300L   // its progress line waits, then fills
    // SearchActivity
    const val SEARCH_DIM = 150L   // old results dim while new ones are looked for
    // SettingsActivity
    const val SETTINGS_IN = 180L   // a Settings group's lines
    // SettingsBackdrop
    const val SETTINGS_BACKDROP_IN = 900L   // the picture behind Settings
    // TitleSeries
    const val EPISODES_IN = 180L   // episode cards of another season
    const val SEASONS_IN = 280L   // the seasons panel slides in
    // VideoCorner
    const val CORNER_IN = 600L   // the video shrinks to its corner
    const val CORNER_OUT = 450L   // and back
    // HomeHero
    const val HERO_FADE = 300L   // one hero picture into the next
    const val HERO_WORDS_OUT = 140L   // the hero's words leave
    const val HERO_WORDS_IN = 340L   // and arrive
    const val HERO_WORDS_STEP = 50L   // line by line, this far apart
    const val HERO_GLIDE = 600L   // the hero grows or shrinks
    // HomeActivity
    const val LOGO_GLIDE = 800L   // the start logo travels to its place
    // HomeIdle
    const val DRIFT = 40_000L   // the moving picture, one way
    const val HERO_DRIFT = 36_000L   // pp8: Home's picture grows this slowly to HERO_DRIFT_SCALE and back (Moving backdrop on)
    const val HERO_DRIFT_SCALE = 1.06f
    const val FRAME_IN = 2_200L   // the picture frame comes
    // PageFade
    const val TAB_CHANGE = 340L   // one page of the top bar into another
    // TitleOpen: opening a title (t16, approved 3 Dec, mock-up b_round/7_opening_a_title)
    const val TITLE_ROWS_OUT = 120L   // Home's rows go; the picture and the words stay
    const val TITLE_BUTTONS_IN = 250L   // the title page's buttons rise in under the words
    const val TITLE_BUTTONS_WAIT = 40L
    const val TITLE_ROWS_IN = 280L   // and its rows after them: the page is whole by 0.4 s
    const val TITLE_ROWS_WAIT = 120L
    const val TITLE_RISE_DP = 14f   // dp they rise from
    const val TITLE_WAIT_MAX = 1200L   // Home's still picture waits at most this long for the page to be ready
    const val TITLE_COVER_OUT = 200L   // Home's still picture fades off the ready page (t16 v2, 4 Dec)
    const val TITLE_WORDS_MOVE = 360L   // the words travel from Home's lines to the page's
    const val TITLE_BACK_OUT = 120L   // Back: the buttons and rows sink away first
    const val TITLE_HOME_ROWS_BACK = 250L   // then Home's rows come back
    const val TITLE_HOME_ROWS_WAIT = 80L
    // VodControls
    const val CONTROLS_FADE = 200L   // the player's controls

    /**
     * A held Up or Down on the Series and Movies pages moves one row at most this often (9 Dec, owner chose "steady
     * pace"): the remote repeats about every 50 ms, a row new to the screen takes 100-250 ms to fill on the TV, so the
     * page fell behind and about a third of its frames were late. About 7-8 rows a second, an even glide.
     */
    const val HELD_ROW_STEP_MS = 130L
}
