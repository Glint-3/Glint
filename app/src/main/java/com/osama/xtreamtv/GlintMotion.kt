package com.osama.xtreamtv

import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator

/**
 * Glint's motions in ONE place (owner, 25 Nov: one library for every animation of the app, so a motion
 * is found by searching for its name and fixed here once). Times in ms, distances in dp; the TV's own
 * animation speed (0.6 on the owner's TV) still applies to them. The remote always wins: a key during
 * a motion moves on at once (DESIGN.md "Motion").
 *
 * Started with the library page (library by code); the rest of the app's motions move here at Polish.
 */
object GlintMotion {
    // ---- Pages ----
    /** A page fades in over the one before. (res/anim/g_page_in.xml, g_page_out.xml and g_page_hold.xml hold the same
     *  numbers for now: XML cannot read these; at Polish they get @integer values with a test that they are equal.) */
    const val PAGE_IN = 220L
    const val PAGE_OUT = 180L
    /** The white highlight travels from the card left to the card reached (FocusGlide). */
    const val FOCUS_GLIDE = 220L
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

    /** The top bar going quieter deeper down a page and back (premium pass pp1). */
    const val TOP_BAR_QUIET_MS = 220L
    /** The top bar back to full at the first row (approved 18 Nov). */
    const val TOP_BAR_FULL_MS = 180L
}
