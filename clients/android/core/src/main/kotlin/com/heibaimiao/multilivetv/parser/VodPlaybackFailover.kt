package com.heibaimiao.multilivetv.parser

import com.heibaimiao.multilivetv.live.LiveStreamHealthStore
import com.heibaimiao.multilivetv.model.Episode
import com.heibaimiao.multilivetv.model.PlaySource
import com.heibaimiao.multilivetv.source.VodPlayHealthStore

data class PlaybackCandidate(
    val sourceId: Int,
    val episode: Episode,
)

object VodPlaybackHealth {
    var urlStore: LiveStreamHealthStore = LiveStreamHealthStore.shared
    var playStore: VodPlayHealthStore = VodPlayHealthStore.shared

    fun recordDirectFailure(url: String, sourceId: Int, atMillis: Long = System.currentTimeMillis()) {
        if (!PlaybackSupport.isDirectMediaURL(url)) return
        urlStore.recordFailure(url, atMillis)
        playStore.recordFailure(sourceId, atMillis)
    }

    fun recordDirectSuccess(url: String, sourceId: Int) {
        if (!PlaybackSupport.isDirectMediaURL(url)) return
        urlStore.recordSuccess(url)
        playStore.recordSuccess(sourceId)
    }

    fun clearRetry(candidates: List<PlaybackCandidate>, extraUrls: Iterable<String> = emptyList()) {
        urlStore.clear(candidates.map { it.episode.url } + extraUrls)
    }
}

object VodPlaybackFailover {
    fun candidates(
        playSources: List<PlaySource>,
        selectedIndex: Int,
        episode: Episode,
        fallbackSourceId: Int,
        maxCandidates: Int = 4,
        urlHealth: LiveStreamHealthStore = VodPlaybackHealth.urlStore,
        atMillis: Long = System.currentTimeMillis(),
    ): List<PlaybackCandidate> {
        if (playSources.isEmpty()) {
            return listOf(PlaybackCandidate(fallbackSourceId, episode))
        }
        val selected = playSources[selectedIndex.coerceIn(0, playSources.lastIndex)]
        val episodeIndex = selected.episodes.indexOfFirst { it.url == episode.url && it.name == episode.name }
            .takeIf { it >= 0 }
            ?: selected.episodes.indexOfFirst { it.url == episode.url }.takeIf { it >= 0 }
            ?: selected.episodes.indexOfFirst { it.name == episode.name }.takeIf { it >= 0 }
            ?: 0

        val result = mutableListOf<PlaybackCandidate>()
        val seen = mutableSetOf<String>()

        fun append(source: PlaySource, ep: Episode, force: Boolean) {
            val sourceId = source.sourceId ?: fallbackSourceId
            val key = "$sourceId|${ep.url}"
            if (!seen.add(key)) return
            if (!force && PlaybackSupport.isDirectMediaURL(ep.url) && !urlHealth.shouldAttempt(ep.url, atMillis)) {
                return
            }
            result += PlaybackCandidate(sourceId, ep)
        }

        append(selected, episode, force = true)
        val ordered = playSources.sortedWith(
            compareByDescending<PlaySource> { livePlayScore(it) }
                .thenByDescending { playabilityScore(it) }
                .thenByDescending { it.episodes.size },
        )
        for (source in ordered) {
            if (source.key == selected.key) continue
            val ep = episodeMatching(source, episodeIndex, episode.name) ?: continue
            if (!PlaybackSupport.isDirectMediaURL(ep.url)) continue
            append(source, ep, force = false)
            if (result.size >= maxCandidates) break
        }
        return result
    }

    private fun livePlayScore(source: PlaySource): Int =
        PlayLineWeighting.effectivePlayScore(
            playFrom = source.playFrom ?: source.key,
            providerId = source.providerId,
            sourceId = source.sourceId,
            baseWeight = 0,
        )

    private fun playabilityScore(source: PlaySource): Int =
        source.episodes.count { PlaybackSupport.isDirectMediaURL(it.url) }

    fun nextIndex(after: Int, count: Int): Int? {
        val next = after + 1
        return if (next < count) next else null
    }

    private fun episodeMatching(source: PlaySource, episodeIndex: Int, preferredName: String): Episode? {
        source.episodes.getOrNull(episodeIndex)?.let {
            if (PlaybackSupport.isDirectMediaURL(it.url)) return it
        }
        source.episodes.firstOrNull { it.name == preferredName && PlaybackSupport.isDirectMediaURL(it.url) }?.let {
            return it
        }
        return source.episodes.firstOrNull { PlaybackSupport.isDirectMediaURL(it.url) }
    }
}
