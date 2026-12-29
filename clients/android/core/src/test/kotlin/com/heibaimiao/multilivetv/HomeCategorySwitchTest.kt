package com.heibaimiao.multilivetv

import com.heibaimiao.multilivetv.category.CategoryTree
import com.heibaimiao.multilivetv.category.SlugCategory
import com.heibaimiao.multilivetv.home.HomeCategorySwitch
import com.heibaimiao.multilivetv.home.HomeFeedSnapshot
import com.heibaimiao.multilivetv.model.VodItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HomeCategorySwitchTest {
    private val tree = CategoryTree(
        all = listOf(
            SlugCategory("movie", "电影"),
            SlugCategory("movie-action", "动作片"),
            SlugCategory("movie-comedy", "喜剧片"),
            SlugCategory("tv", "剧集"),
        ),
        primary = listOf(SlugCategory("movie", "电影"), SlugCategory("tv", "剧集")),
        childrenByParent = mapOf(
            "movie" to listOf(
                SlugCategory("movie-action", "动作片"),
                SlugCategory("movie-comedy", "喜剧片"),
            ),
        ),
    )

    private val action = vod("a", "动作片甲", typeName = "动作片")
    private val comedy = vod("c", "喜剧片乙", typeName = "喜剧片")
    private val series = vod("t", "国产剧丙", typeName = "国产剧")
    private val movieSnap = snapshot(listOf(action, comedy, series))

    @Test
    fun sameSlugIsIgnored() {
        val decision = HomeCategorySwitch.decide(
            fromSlug = "movie",
            toSlug = "movie",
            tree = tree,
            cache = { movieSnap },
            errorRetry = false,
        )
        assertEquals(HomeCategorySwitch.Decision.Ignore, decision)
    }

    @Test
    fun childTabFiltersCachedParentPoolInstantly() {
        val decision = HomeCategorySwitch.decide(
            fromSlug = "movie",
            toSlug = "movie-action",
            tree = tree,
            cache = { slug -> if (slug == "movie") movieSnap else null },
            errorRetry = false,
        )
        val present = assertIs<HomeCategorySwitch.Decision.Present>(decision)
        assertEquals(listOf("动作片甲"), present.snapshot.pool.map { it.vodName })
        assertTrue(present.fetch)
    }

    @Test
    fun siblingTabFiltersFromParentNotFromCurrentLeaf() {
        val actionOnly = snapshot(listOf(action))
        val decision = HomeCategorySwitch.decide(
            fromSlug = "movie-action",
            toSlug = "movie-comedy",
            tree = tree,
            cache = { slug ->
                when (slug) {
                    "movie" -> movieSnap
                    "movie-action" -> actionOnly
                    else -> null
                }
            },
            errorRetry = false,
        )
        val present = assertIs<HomeCategorySwitch.Decision.Present>(decision)
        assertEquals(listOf("喜剧片乙"), present.snapshot.pool.map { it.vodName })
    }

    @Test
    fun parentAllRestoresParentCache() {
        val decision = HomeCategorySwitch.decide(
            fromSlug = "movie-action",
            toSlug = "movie",
            tree = tree,
            cache = { slug -> if (slug == "movie") movieSnap else null },
            errorRetry = false,
        )
        val present = assertIs<HomeCategorySwitch.Decision.Present>(decision)
        assertEquals(listOf("动作片甲", "喜剧片乙", "国产剧丙"), present.snapshot.pool.map { it.vodName })
    }

    @Test
    fun exactLeafCacheWinsOverParentFilter() {
        val leaf = snapshot(listOf(vod("extra", "更多动作", typeName = "动作片")))
        val decision = HomeCategorySwitch.decide(
            fromSlug = "movie",
            toSlug = "movie-action",
            tree = tree,
            cache = { slug ->
                when (slug) {
                    "movie" -> movieSnap
                    "movie-action" -> leaf
                    else -> null
                }
            },
            errorRetry = false,
        )
        val present = assertIs<HomeCategorySwitch.Decision.Present>(decision)
        assertEquals(listOf("更多动作"), present.snapshot.pool.map { it.vodName })
    }

    @Test
    fun otherPrimaryWithNoCacheLoadsNetwork() {
        val decision = HomeCategorySwitch.decide(
            fromSlug = "movie",
            toSlug = "tv",
            tree = tree,
            cache = { slug -> if (slug == "movie") movieSnap else null },
            errorRetry = false,
        )
        assertEquals(HomeCategorySwitch.Decision.LoadNetwork, decision)
    }

    @Test
    fun sameSlugWithErrorRetriesFromCache() {
        val decision = HomeCategorySwitch.decide(
            fromSlug = "movie",
            toSlug = "movie",
            tree = tree,
            cache = { movieSnap },
            errorRetry = true,
        )
        val present = assertIs<HomeCategorySwitch.Decision.Present>(decision)
        assertEquals(movieSnap, present.snapshot)
        assertTrue(present.fetch)
    }

    private fun vod(id: String, name: String, typeName: String? = null) =
        VodItem(id, name, "", typeName = typeName)

    private fun snapshot(pool: List<VodItem>) = HomeFeedSnapshot(pool, pool.size, 1, 4)
}
