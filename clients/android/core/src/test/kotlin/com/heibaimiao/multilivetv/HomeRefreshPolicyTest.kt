package com.heibaimiao.multilivetv

import com.heibaimiao.multilivetv.ui.HomeRefreshPolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HomeRefreshPolicyTest {
    @Test
    fun categorySwitchWithCacheDoesNotBlockGrid() {
        val flags = HomeRefreshPolicy.flags(HomeRefreshPolicy.FetchKind.CategorySelect, poolIsEmpty = false)
        assertFalse(flags.loading)
        assertFalse(flags.loadingMore)
        assertFalse(flags.refreshing)
    }

    @Test
    fun categorySwitchWithoutCacheUsesFullScreenLoader() {
        val flags = HomeRefreshPolicy.flags(HomeRefreshPolicy.FetchKind.CategorySelect, poolIsEmpty = true)
        assertTrue(flags.loading)
        assertFalse(flags.refreshing)
        assertFalse(flags.loadingMore)
    }

    @Test
    fun pullToRefreshShowsOverlayWhenPostersAlreadyVisible() {
        val flags = HomeRefreshPolicy.flags(HomeRefreshPolicy.FetchKind.PullToRefresh, poolIsEmpty = false)
        assertTrue(flags.refreshing)
        assertFalse(flags.loading)
        assertFalse(flags.loadingMore)
    }

    @Test
    fun paginationOnlySetsLoadingMore() {
        val withPool = HomeRefreshPolicy.flags(HomeRefreshPolicy.FetchKind.Page, poolIsEmpty = false)
        val empty = HomeRefreshPolicy.flags(HomeRefreshPolicy.FetchKind.Page, poolIsEmpty = true)
        assertEquals(withPool, empty)
        assertTrue(withPool.loadingMore)
        assertFalse(withPool.loading)
        assertFalse(withPool.refreshing)
    }
}
