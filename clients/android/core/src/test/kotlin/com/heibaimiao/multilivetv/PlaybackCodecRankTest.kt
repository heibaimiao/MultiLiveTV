package com.heibaimiao.multilivetv

import com.heibaimiao.multilivetv.net.HttpClient
import com.heibaimiao.multilivetv.net.NetworkConfig
import com.heibaimiao.multilivetv.player.PlaybackCodecRank
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlaybackCodecRankTest {
    @Test
    fun goldfishHevcRanksBehindSoftwareAndRealHardware() {
        val goldfish = PlaybackCodecRank.sortKey("c2.goldfish.hevc.decoder", true)
        val ranchu = PlaybackCodecRank.sortKey("c2.ranchu.hevc.decoder", true)
        val software = PlaybackCodecRank.sortKey("c2.android.hevc.decoder", false)
        val hardware = PlaybackCodecRank.sortKey("c2.qti.hevc.decoder", true)
        assertTrue(hardware < software)
        assertTrue(software < goldfish)
        assertEquals(goldfish, ranchu)
    }

    @Test
    fun mediaHttpClientDoesNotCapWholeCallsAtCatalogTimeout() {
        assertEquals(0, HttpClient.mediaOkHttp.callTimeoutMillis)
        assertEquals(
            NetworkConfig.PLAYBACK_READ_TIMEOUT_SECONDS * 1000L,
            HttpClient.mediaOkHttp.readTimeoutMillis.toLong(),
        )
        assertEquals(NetworkConfig.REQUEST_TIMEOUT_SECONDS * 1000L, HttpClient.okHttp.callTimeoutMillis.toLong())
    }
}
