package com.osama.xtreamtv

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources

/**
 * What Glint is running on (owner, 14 Dec 2026: "the app will know what the device is", so the TV, the
 * tablet and the phone never mix). Asked once per start; everything that differs by device asks here,
 * never the screen's size on its own.
 */
object Device {

    enum class Kind { TV, TABLET, PHONE }

    /** A screen this many dp on its short side, or more, is a tablet (Android's own line). */
    const val TABLET_DP = 600

    @Volatile private var known: Kind? = null

    fun kind(context: Context): Kind = known ?: run {
        val app = context.applicationContext
        val pm = app.packageManager
        // A TV by any of its names: Android's TV mode, the television type, Amazon's Fire TV.
        val television = (app.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            pm.hasSystemFeature("android.hardware.type.television") || pm.hasSystemFeature("amazon.hardware.fire_tv")
        // A touch screen that is really there now, not only declared: many TV boxes run a tablet's firmware, which
        // says "touch screen" with no panel behind it (independent review, 14 Dec). Android works this one out from
        // the input devices present.
        val config = Resources.getSystem().configuration
        val touch = pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN) && config.touchscreen == Configuration.TOUCHSCREEN_FINGER
        // The short side as Android itself counts it (its own 600 dp line): the same whichever way the device is
        // held, and not as Glint resizes the screen ([Look.wrap]).
        val dm = Resources.getSystem().displayMetrics
        val shortDp = config.smallestScreenWidthDp.takeIf { it > 0 } ?: if (dm.density > 0f) (minOf(dm.widthPixels, dm.heightPixels) / dm.density).toInt() else 0
        (asked() ?: kindOf(television, pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK), touch, shortDp))
            .also { known = it }
    }

    /**
     * Test builds only: a check may ask for a kind (`adb shell setprop debug.glint.device tv`), so one pretend
     * device can show that a TV gets none of what a tablet gets. A released app never reads it.
     */
    private fun asked(): Kind? {
        if (!BuildConfig.GLINT_TEST) return null
        return try {
            val v = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.glint.device") as? String
            Kind.values().firstOrNull { it.name.equals(v, ignoreCase = true) }
        } catch (e: Exception) { null }
    }

    fun isTv(context: Context) = kind(context) == Kind.TV

    /** Fingers on the glass: a tablet or a phone. */
    fun isTouch(context: Context) = kind(context) != Kind.TV

    /**
     * The rule, apart from Android so it can be tested. A TV says so ([television] or [leanback]); a box with no
     * touch screen is a TV too, whatever it calls itself (many TV boxes run a tablet's Android). Only a
     * screen that can be touched is a tablet or a phone, by its short side.
     */
    internal fun kindOf(television: Boolean, leanback: Boolean, touchScreen: Boolean, shortSideDp: Int): Kind = when {
        television || leanback || !touchScreen -> Kind.TV
        shortSideDp >= TABLET_DP -> Kind.TABLET
        else -> Kind.PHONE
    }
}
