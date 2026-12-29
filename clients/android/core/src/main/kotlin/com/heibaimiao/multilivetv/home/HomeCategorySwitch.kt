package com.heibaimiao.multilivetv.home

import com.heibaimiao.multilivetv.category.CategoryMatch
import com.heibaimiao.multilivetv.category.CategoryTree
import com.heibaimiao.multilivetv.category.CategoryTreeBuilder

object HomeCategorySwitch {
    sealed class Decision {
        data object Ignore : Decision()
        data class Present(val snapshot: HomeFeedSnapshot, val fetch: Boolean) : Decision()
        data object LoadNetwork : Decision()
    }

    fun decide(
        fromSlug: String?,
        toSlug: String?,
        tree: CategoryTree,
        cache: (String?) -> HomeFeedSnapshot?,
        errorRetry: Boolean = false,
    ): Decision {
        if (toSlug == fromSlug && !errorRetry) return Decision.Ignore
        cache(toSlug)?.let { return Decision.Present(it, fetch = true) }
        val toParent = CategoryTreeBuilder.parentSlug(tree, toSlug)
        if (toSlug != null && toParent != null && toSlug != toParent) {
            val parentSnap = cache(toParent) ?: return Decision.LoadNetwork
            val filtered = CategoryMatch.filter(parentSnap.pool, toSlug, tree)
            if (filtered.isEmpty()) return Decision.LoadNetwork
            val pool = HomeFeed.replaceFirstPage(filtered)
            return Decision.Present(
                HomeFeedSnapshot(
                    pool = pool,
                    displayCount = HomeFeed.initialDisplayCount(pool.size),
                    apiPage = 1,
                    pageCount = parentSnap.pageCount,
                ),
                fetch = true,
            )
        }
        return Decision.LoadNetwork
    }
}
