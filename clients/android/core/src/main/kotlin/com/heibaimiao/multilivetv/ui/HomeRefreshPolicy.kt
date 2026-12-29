package com.heibaimiao.multilivetv.ui

data class HomeFetchFlags(
    val loading: Boolean,
    val loadingMore: Boolean,
    val refreshing: Boolean,
)

object HomeRefreshPolicy {
    enum class FetchKind {
        CategorySelect,
        PullToRefresh,
        Page,
    }

    fun flags(kind: FetchKind, poolIsEmpty: Boolean): HomeFetchFlags = when (kind) {
        FetchKind.CategorySelect -> HomeFetchFlags(
            loading = poolIsEmpty,
            loadingMore = false,
            refreshing = false,
        )
        FetchKind.PullToRefresh -> HomeFetchFlags(
            loading = poolIsEmpty,
            loadingMore = false,
            refreshing = !poolIsEmpty,
        )
        FetchKind.Page -> HomeFetchFlags(
            loading = false,
            loadingMore = true,
            refreshing = false,
        )
    }
}
