package com.osama.xtreamtv

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Test

/** The "OK to undo" message (3 Dec): OK undoes, the volume leaves it, any other button closes it. */
class UndoKeyTest {
    @Test
    fun keys() {
        assertEquals(MessagePill.UndoKey.UNDO, MessagePill.undoKey(true, KeyEvent.KEYCODE_DPAD_CENTER))
        for (c in listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MENU)) assertEquals(MessagePill.UndoKey.CLOSE, MessagePill.undoKey(false, c))
        for (c in listOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE)) assertEquals(MessagePill.UndoKey.IGNORE, MessagePill.undoKey(false, c))
    }
}
