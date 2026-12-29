package com.heibaimiao.multilivetv

import com.heibaimiao.multilivetv.live.LiveChannel
import com.heibaimiao.multilivetv.live.LiveGroup
import com.heibaimiao.multilivetv.live.LivePlayTimeout
import com.heibaimiao.multilivetv.live.LivePreviewPolicy
import com.heibaimiao.multilivetv.live.LiveSelectionSync
import com.heibaimiao.multilivetv.live.LiveSessionController
import com.heibaimiao.multilivetv.live.LiveStream
import com.heibaimiao.multilivetv.live.LiveStreamFailover
import com.heibaimiao.multilivetv.live.LiveStreamHealthStore
import com.heibaimiao.multilivetv.live.LiveUiMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveSessionControllerTest {
    private fun channel(name: String, group: String = "卫视", urls: List<String> = listOf("https://a.example/1.m3u8")) =
        LiveChannel(
            name = name,
            group = group,
            streams = urls.map { LiveStream(it) },
        )

    @Test
    fun previewDebounceIs600ms() {
        assertEquals(600L, LivePreviewPolicy.DEBOUNCE_MS)
    }

    @Test
    fun focusChangeBumpsGenerationAndCancelsStalePreview() {
        val ctrl = LiveSessionController()
        ctrl.markBrowseReady()
        val mode = ctrl.state.modeGeneration
        val a = channel("A")
        val b = channel("B")
        val c = channel("C")

        val genA = ctrl.onChannelFocused(a)
        val genB = ctrl.onChannelFocused(b)
        val genC = ctrl.onChannelFocused(c)

        assertTrue(genC > genB && genB > genA)
        assertFalse(ctrl.shouldApplyPreview(genA, a.id, mode))
        assertFalse(ctrl.shouldApplyPreview(genB, b.id, mode))
        assertTrue(ctrl.shouldApplyPreview(genC, c.id, mode))
        assertEquals(c.id, ctrl.state.focusedChannelId)
    }

    @Test
    fun enterWatchBumpsModeGenerationAndInvalidatesPendingPreview() {
        val ctrl = LiveSessionController()
        val ch = channel("东南卫视")
        val modeBefore = ctrl.state.modeGeneration
        val gen = ctrl.onChannelFocused(ch)
        ctrl.enterWatch()
        assertTrue(ctrl.state.modeGeneration > modeBefore)
        assertFalse(ctrl.shouldApplyPreview(gen, ch.id, modeBefore))
        assertEquals(LiveUiMode.WATCH, ctrl.state.uiMode)
        assertFalse(ctrl.state.chromeVisible)
    }

    @Test
    fun playingChannelCommitsOnlyAfterFirstFrame() {
        val ctrl = LiveSessionController()
        val ch = channel("东南卫视")
        ctrl.markBrowseReady()
        ctrl.onChannelFocused(ch)
        ctrl.beginSwitch(ch, streamIndex = 0)

        assertEquals(ch.id, ctrl.state.previewChannelId)
        assertNull(ctrl.state.playingChannelId)
        assertFalse(ctrl.state.firstFrameRendered)
        assertFalse(ctrl.alreadyShowing(ch.id, 0))

        ctrl.onFirstFrameRendered()
        assertEquals(ch.id, ctrl.state.playingChannelId)
        assertTrue(ctrl.state.firstFrameRendered)
        assertTrue(ctrl.alreadyShowing(ch.id, 0))
    }

    @Test
    fun watchKeysReturnToBrowseKeepsFocusOnPlayingChannel() {
        val ctrl = LiveSessionController()
        val ch = channel("东南卫视")
        ctrl.onChannelFocused(ch)
        ctrl.beginSwitch(ch, streamIndex = 0)
        ctrl.onFirstFrameRendered()
        ctrl.enterWatch()
        ctrl.revealBrowseFromWatch()

        assertEquals(LiveUiMode.BROWSE, ctrl.state.uiMode)
        assertTrue(ctrl.state.chromeVisible)
        assertEquals(1f, ctrl.state.volume)
        assertEquals(ch.id, ctrl.state.focusedChannelId)
        assertEquals(ch.id, ctrl.state.playingChannelId)
    }

    @Test
    fun selectionSyncResolvesGroupForPlayingChannel() {
        val groups = listOf(
            LiveGroup("央视频道", listOf(channel("CCTV-1", "央视频道"))),
            LiveGroup("港澳台", listOf(channel("台视新闻", "港澳台"))),
        )
        assertEquals("港澳台", LiveSelectionSync.groupNameForChannel(groups, "港澳台|台视新闻"))
        assertNull(LiveSelectionSync.groupNameForChannel(groups, "missing"))
    }

    @Test
    fun streamFailoverAdvancesUntilExhausted() {
        val urls = listOf("https://a/1", "https://a/2", "https://a/3")
        assertEquals(1, LiveStreamFailover.nextIndex(0, urls.size))
        assertEquals(2, LiveStreamFailover.nextIndex(1, urls.size))
        assertNull(LiveStreamFailover.nextIndex(2, urls.size))
        assertNull(LiveStreamFailover.nextIndex(0, 0))
    }

    @Test
    fun streamCooldownSkipsFailedUrlThenRetriesAfterHour() {
        val health = LiveStreamHealthStore()
        val t0 = 2_000_000L
        val urls = listOf("https://a/1.m3u8", "https://a/2.m3u8", "https://a/3.m3u8")
        health.recordFailure(urls[0], t0)
        assertEquals(1, LiveStreamFailover.preferredIndex(urls, health, t0))
        assertEquals(1, LiveStreamFailover.nextAvailableIndex(0, urls, health, t0))
        health.recordFailure(urls[1], t0)
        assertEquals(2, LiveStreamFailover.nextAvailableIndex(1, urls, health, t0))
        val later = t0 + LiveStreamHealthStore.COOLDOWN_MS
        assertTrue(health.shouldAttempt(urls[0], later))
        assertEquals(0, LiveStreamFailover.preferredIndex(urls, health, later))
        health.recordSuccess(urls[0])
        assertTrue(health.shouldAttempt(urls[0], t0))
    }

    @Test
    fun prepareTimeoutIs15sAndOnlyFiresWithoutFirstFrame() {
        assertEquals(15_000L, LivePlayTimeout.PREPARE_MS)
        assertFalse(LivePlayTimeout.isExpired(elapsedMs = 14_999L, firstFrameRendered = false))
        assertTrue(LivePlayTimeout.isExpired(elapsedMs = 15_000L, firstFrameRendered = false))
        assertFalse(LivePlayTimeout.isExpired(elapsedMs = 20_000L, firstFrameRendered = true))
    }

    @Test
    fun prepareTimeoutAdvancesToNextLineLikePlayerError() {
        val ctrl = LiveSessionController()
        val ch = channel("CCTV1", urls = listOf("https://a/1.m3u8", "https://a/2.m3u8"))
        ctrl.beginSwitch(ch, streamIndex = 0)
        val health = LiveStreamHealthStore()
        val next = ctrl.onPrepareTimedOut(ch.urls, health, atMillis = 1_000L)
        assertEquals(1, next)
        assertEquals(1, ctrl.state.streamIndex)
        assertFalse(health.shouldAttempt("https://a/1.m3u8", 1_000L))
        assertTrue(health.shouldAttempt("https://a/2.m3u8", 1_000L))
    }

    @Test
    fun lineLabelShowsIndexWhenChannelHasMultipleStreams() {
        assertEquals("", LiveStreamFailover.lineLabel(index = 0, streamCount = 1))
        assertEquals("", LiveStreamFailover.lineLabel(index = 0, streamCount = 0))
        assertEquals("线路 2/3", LiveStreamFailover.lineLabel(index = 1, streamCount = 3))
    }
}
