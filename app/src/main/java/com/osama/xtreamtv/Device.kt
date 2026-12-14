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
        val television = (app.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        // The screen as Android reports it, not as Glint resizes it ([Look.wrap]).
        val dm = Resources.getSystem().displayMetrics
        val shortDp = if (dm.density > 0f) (minOf(dm.widthPixels, dm.heightPixels) / dm.density).toInt() else 0
        kindOf(television, pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK), pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN), shortDp)
            .also { known = it }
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
