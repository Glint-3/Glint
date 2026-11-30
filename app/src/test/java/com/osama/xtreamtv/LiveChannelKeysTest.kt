package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Live TV (26 Nov): a live channel's work key, shared by every copy of it (LIVE-DATA.md row 11). */
class LiveChannelKeysTest {

    @Test fun everyCopyOfOneChannelSharesItsKey() {
        val k = WorkKeys.channelOf("MBC 1 HD")
        assertEquals(k, WorkKeys.channelOf("MBC 1 FHD"))
        assertEquals(k, WorkKeys.channelOf("MBC1 backup"))
        assertEquals(k, WorkKeys.channelOf("101 - MBC 1 HEVC"))
    }

    @Test fun differentChannelsKeepTheirOwnKeys() {
        assertNotEquals(WorkKeys.channelOf("MBC 1"), WorkKeys.channelOf("MBC Masr"))
        assertNotEquals(WorkKeys.channelOf("Film4"), WorkKeys.channelOf("Film4 +1"))
        // (The country is not in the key: "AR: MBC 1" and "MBC 1" must share it.)
        assertEquals(WorkKeys.channelOf("AR: MBC 1"), WorkKeys.channelOf("MBC 1"))
    }

    @Test fun theKeyIsAChannelKey() {
        assertEquals("c:", WorkKeys.channelOf("MBC 1 HD")!!.take(2))
        assertNull(WorkKeys.channelOf("   "))
    }

    @Test fun aLiveItemsWorkIsItsChannel() {
        val a = StreamItem(ContentType.LIVE, "1", "AR: MBC 1 HD", null, null, null, null, null)
        val b = StreamItem(ContentType.LIVE, "2", "MBC 1 FHD", null, null, null, null, null)
        assertEquals(WorkKeys.workOf(a), WorkKeys.workOf(b))
        assertEquals(true, WorkKeys.favourite(setOf(WorkKeys.workOf(a)!!), b))
    }
}
