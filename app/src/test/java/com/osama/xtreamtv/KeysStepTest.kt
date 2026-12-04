package com.osama.xtreamtv

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeysStepTest {
    @Test fun thePageIsSkippedOnlyWhenBothKeysAreIn() {
        assertTrue(KeysStep.needed(hasTmdb = false, hasMdbList = false))
        assertTrue(KeysStep.needed(hasTmdb = true, hasMdbList = false))
        assertTrue(KeysStep.needed(hasTmdb = false, hasMdbList = true))
        assertFalse(KeysStep.needed(hasTmdb = true, hasMdbList = true))
    }
}
