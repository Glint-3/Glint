package com.osama.xtreamtv

import android.view.KeyEvent

/**
 * x7 (added 18 Nov: remote and TV keys): outside the player, the remote's Play and Play/Pause keys do what
 * OK does on the highlight (open a poster, watch a channel). The title page plays its main button instead.
 */
object MediaKeys {
    fun isPlay(code: Int) = code == KeyEvent.KEYCODE_MEDIA_PLAY || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE

    /** The same key event as OK, or null when [event] is not a Play key. */
    fun asOk(event: KeyEvent): KeyEvent? {
        if (!isPlay(event.keyCode)) return null
        return KeyEvent(event.downTime, event.eventTime, event.action, KeyEvent.KEYCODE_DPAD_CENTER, event.repeatCount,
            event.metaState, event.deviceId, event.scanCode, event.flags, event.source)
    }
}
