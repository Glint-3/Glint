package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceTest {
    @Test fun aTvSaysSo() {
        assertEquals(Device.Kind.TV, Device.kindOf(television = true, leanback = true, touchScreen = false, shortSideDp = 540))
        assertEquals(Device.Kind.TV, Device.kindOf(television = false, leanback = true, touchScreen = false, shortSideDp = 540))
    }

    @Test fun aTvStaysATvEvenWithATouchScreen() {
        assertEquals(Device.Kind.TV, Device.kindOf(television = true, leanback = false, touchScreen = true, shortSideDp = 720))
    }

    @Test fun aBoxWithNoTouchScreenIsATv() {
        // A TV box running a tablet's Android: it does not call itself a TV.
        assertEquals(Device.Kind.TV, Device.kindOf(television = false, leanback = false, touchScreen = false, shortSideDp = 720))
        assertEquals(Device.Kind.TV, Device.kindOf(television = false, leanback = false, touchScreen = false, shortSideDp = 360))
    }

    @Test fun aTouchScreenIsATabletOrAPhoneByItsShortSide() {
        assertEquals(Device.Kind.TABLET, Device.kindOf(television = false, leanback = false, touchScreen = true, shortSideDp = 800))
        assertEquals(Device.Kind.TABLET, Device.kindOf(television = false, leanback = false, touchScreen = true, shortSideDp = 600))
        assertEquals(Device.Kind.PHONE, Device.kindOf(television = false, leanback = false, touchScreen = true, shortSideDp = 599))
        assertEquals(Device.Kind.PHONE, Device.kindOf(television = false, leanback = false, touchScreen = true, shortSideDp = 360))
    }

    @Test fun aBoxThatOnlyClaimsATouchScreenIsATv() {
        // What kind() passes for a box on a tablet's firmware: the claim is there, no panel is, so "touchScreen" is false.
        assertEquals(Device.Kind.TV, Device.kindOf(television = false, leanback = false, touchScreen = false, shortSideDp = 720))
    }
}
