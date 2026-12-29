package com.heibaimiao.multilivetv.player

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.heibaimiao.multilivetv.R
import com.heibaimiao.multilivetv.history.VodPlaybackRequest
import com.heibaimiao.multilivetv.history.WatchHistoryProgress
import com.heibaimiao.multilivetv.history.WatchHistoryRecorder
import com.heibaimiao.multilivetv.history.WatchHistoryStore
import com.heibaimiao.multilivetv.live.LiveChannel
import com.heibaimiao.multilivetv.live.LivePlayback
import com.heibaimiao.multilivetv.live.LivePlayTimeout
import com.heibaimiao.multilivetv.live.LiveSessionController
import com.heibaimiao.multilivetv.live.LiveStreamFailover
import com.heibaimiao.multilivetv.live.LiveStreamHealthStore
import com.heibaimiao.multilivetv.live.VodMediaProbe
import com.heibaimiao.multilivetv.net.NetworkConfig
import com.heibaimiao.multilivetv.parser.PlaybackCandidate
import com.heibaimiao.multilivetv.parser.PlaybackSupport
import com.heibaimiao.multilivetv.parser.VodPlaybackFailover
import com.heibaimiao.multilivetv.parser.VodPlaybackHealth
import com.heibaimiao.multilivetv.ui.AppTheme
import com.heibaimiao.multilivetv.vod.VodService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun PlayerScreen(
    request: VodPlaybackRequest,
    vod: VodService,
    history: WatchHistoryStore,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val candidates = request.candidates
    var index by remember { mutableIntStateOf(0) }
    var retryNonce by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("正在解析播放地址…") }
    var ready by remember { mutableStateOf(false) }
    var terminalError by remember { mutableStateOf<String?>(null) }
    var mediaUrl by remember { mutableStateOf<String?>(null) }
    var headers by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var firstFrameRendered by remember { mutableStateOf(false) }
    val attemptedUrls = remember { mutableListOf<String>() }
    val recorder = remember(history) { WatchHistoryRecorder(history) }
    val requestState = rememberUpdatedState(request)
    val indexState = rememberUpdatedState(index)
    val mediaUrlState = rememberUpdatedState(mediaUrl)
    val firstFrameState = rememberUpdatedState(firstFrameRendered)

    fun failCurrent(url: String, message: String, recordHealth: Boolean) {
        val currentIndex = indexState.value
        val candidate = candidates.getOrNull(currentIndex)
        if (recordHealth && candidate != null) {
            attemptedUrls += url
            VodPlaybackHealth.recordDirectFailure(url, candidate.sourceId)
        }
        val next = VodPlaybackFailover.nextIndex(currentIndex, candidates.size)
        if (next != null) {
            index = next
        } else {
            status = message
            terminalError = message
            ready = false
        }
    }

    val failCurrentState = rememberUpdatedState<(String, String, Boolean) -> Unit> { url, message, recordHealth ->
        failCurrent(url, message, recordHealth)
    }

    fun retryPlayback() {
        VodPlaybackHealth.clearRetry(candidates, attemptedUrls)
        attemptedUrls.clear()
        terminalError = null
        index = 0
        retryNonce += 1
    }

    val player = remember {
        PlaybackExo.build(context)
    }

    fun capture(force: Boolean) {
        val current = requestState.value
        val candidate = current.candidates.getOrNull(indexState.value) ?: return
        captureWatchHistory(recorder, current, candidate, player, force)
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                firstFrameRendered = true
            }

            override fun onPlayerError(error: PlaybackException) {
                val url = mediaUrlState.value.orEmpty()
                failCurrentState.value(url, PlaybackSupport.userFacingError(url, error.message), true)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) capture(true)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) capture(true)
                if (playbackState == Player.STATE_READY) {
                    val candidate = candidates.getOrNull(indexState.value) ?: return
                    val url = mediaUrlState.value ?: return
                    VodPlaybackHealth.recordDirectSuccess(url, candidate.sourceId)
                }
            }
        }
        player.addListener(listener)
        onDispose {
            capture(true)
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(player, ready) {
        if (!ready) return@LaunchedEffect
        while (true) {
            capture(false)
            delay(1_000)
        }
    }

    LaunchedEffect(index, candidates, retryNonce) {
        ready = false
        mediaUrl = null
        terminalError = null
        firstFrameRendered = false
        val candidate = candidates.getOrNull(index)
        if (candidate == null) {
            status = "没有可播放的线路"
            terminalError = status
            return@LaunchedEffect
        }
        status = if (candidates.size > 1) {
            "正在解析播放地址…（线路 ${index + 1}/${candidates.size}）"
        } else {
            "正在解析播放地址…"
        }
        val source = vod.source(candidate.sourceId)
        val parsed = runCatching { vod.parsePlay(candidate.sourceId, candidate.episode.url) }.getOrNull()
        val url = parsed?.url ?: candidate.episode.url
        if (!PlaybackSupport.isDirectMediaURL(url)) {
            failCurrent(url, PlaybackSupport.userFacingError(url, null), recordHealth = false)
            return@LaunchedEffect
        }
        val playHeaders = source?.let { PlaybackSupport.httpHeaders(it, url) } ?: mapOf("User-Agent" to NetworkConfig.USER_AGENT)
        val playable = withContext(Dispatchers.IO) { VodMediaProbe.isLikelyPlayable(url, playHeaders) }
        if (!playable) {
            failCurrent(url, "播放失败，请换线路重试", recordHealth = true)
            return@LaunchedEffect
        }
        headers = playHeaders
        mediaUrl = url
        status = candidate.episode.name
        ready = true
    }

    LaunchedEffect(mediaUrl, headers) {
        val url = mediaUrl ?: return@LaunchedEffect
        firstFrameRendered = false
        player.setMediaSource(
            PlaybackExo.mediaSourceFactory(headers).createMediaSource(MediaItem.fromUri(url)),
        )
        player.prepare()
        val resumeAt = request.resumePositionMs
        if (resumeAt > 0L) player.seekTo(resumeAt)
        player.playWhenReady = true
        capture(true)
        delay(LivePlayTimeout.PREPARE_MS)
        if (LivePlayTimeout.isExpired(LivePlayTimeout.PREPARE_MS, firstFrameState.value)) {
            failCurrent(url, PlaybackSupport.userFacingError(url, "播放超时"), recordHealth = true)
        }
    }

    val candidate = candidates.getOrNull(index)
    val title = candidate?.episode?.name?.ifBlank { status } ?: status
    val subtitle = LiveStreamFailover.lineLabel(index, candidates.size).ifEmpty { null }

    PlayerChrome(
        player = player,
        ready = ready,
        status = status,
        title = title,
        subtitle = subtitle,
        isLive = false,
        onClose = onClose,
        onRetry = if (terminalError != null) ::retryPlayback else null,
    )
}

@Composable
fun LivePlayerScreen(channel: LiveChannel, onClose: () -> Unit) {
    val context = LocalContext.current
    val health = LiveStreamHealthStore.shared
    val controller = remember { LiveSessionController() }
    var streamIndex by remember {
        mutableIntStateOf(LiveStreamFailover.preferredIndex(channel.urls, health))
    }
    var retryNonce by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf<String?>(null) }
    var surfaceReady by remember { mutableStateOf(false) }
    val stream = channel.streams.getOrNull(streamIndex)
    val url = stream?.url.orEmpty()
    val urlState = rememberUpdatedState(url)
    val playHeaders = stream?.headers.orEmpty().ifEmpty { mapOf("User-Agent" to NetworkConfig.USER_AGENT) }
    val player = remember {
        PlaybackExo.build(context, playHeaders)
    }

    fun failOverOrStop(message: String, timedOut: Boolean) {
        val next = if (timedOut) {
            controller.onPrepareTimedOut(channel.urls, health)
        } else {
            controller.advanceStreamOrFail(channel.urls, health)
        }
        if (next != null) {
            streamIndex = next
        } else {
            failed = message
            surfaceReady = false
        }
    }

    fun retryPlayback() {
        health.clear(channel.urls)
        streamIndex = LiveStreamFailover.preferredIndex(channel.urls, health)
        failed = null
        surfaceReady = false
        retryNonce += 1
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                controller.onFirstFrameRendered()
                health.recordSuccess(urlState.value)
            }

            override fun onPlayerError(error: PlaybackException) {
                failOverOrStop(PlaybackSupport.userFacingError(urlState.value, error.message), timedOut = false)
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(player, streamIndex, retryNonce, surfaceReady) {
        if (!surfaceReady) return@LaunchedEffect
        if (stream == null || url.isEmpty()) {
            failed = "无法播放"
            return@LaunchedEffect
        }
        failed = null
        controller.beginSwitch(channel, streamIndex)
        player.setMediaSource(
            PlaybackExo.mediaSourceFactory(playHeaders).createMediaSource(liveMediaItem(url)),
        )
        player.prepare()
        player.playWhenReady = true
        delay(LivePlayTimeout.PREPARE_MS)
        if (LivePlayTimeout.isExpired(LivePlayTimeout.PREPARE_MS, controller.state.firstFrameRendered)) {
            failOverOrStop("无法播放", timedOut = true)
        }
    }
    if (failed != null) {
        PlayerChrome(
            player = player,
            ready = false,
            status = failed!!,
            title = channel.name.ifBlank { "直播" },
            subtitle = LiveStreamFailover.lineLabel(streamIndex, channel.streams.size).ifEmpty { null },
            isLive = true,
            onClose = onClose,
            onRetry = ::retryPlayback,
        )
    } else {
        PlayerChrome(
            player = player,
            ready = true,
            status = channel.name,
            title = channel.name.ifBlank { "直播" },
            subtitle = LiveStreamFailover.lineLabel(streamIndex, channel.streams.size).ifEmpty { null },
            isLive = true,
            onClose = onClose,
            onSurfaceReady = { surfaceReady = true },
        )
    }
}

@Composable
private fun PlayerChrome(
    player: ExoPlayer,
    ready: Boolean,
    status: String,
    title: String,
    subtitle: String?,
    isLive: Boolean,
    onClose: () -> Unit,
    onRetry: (() -> Unit)? = null,
    onSurfaceReady: () -> Unit = {},
) {
    var playerView by remember { mutableStateOf<PlayerView?>(null) }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (ready) {
            PlayerSurface(player) {
                playerView = it
                onSurfaceReady()
            }
            CinemaPlayerOverlay(
                player = player,
                title = title,
                subtitle = subtitle,
                isLive = isLive,
                playerView = playerView,
                onClose = onClose,
            )
        } else {
            Column(
                Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (onRetry == null) {
                    CircularProgressIndicator(color = AppTheme.accent)
                }
                Text(status, color = AppTheme.textSecondary, modifier = Modifier.padding(16.dp))
                if (onRetry != null) {
                    Button(onClick = onRetry) { Text("重试") }
                }
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .statusBarsPadding()
                    .padding(4.dp),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "关闭",
                    tint = Color.White,
                )
            }
        }
    }
}

@Composable
private fun PlayerSurface(player: ExoPlayer, onView: (PlayerView) -> Unit) {
    AndroidView(
        factory = { ctx ->
            (LayoutInflater.from(ctx).inflate(R.layout.player_surface, null) as PlayerView).apply {
                this.player = player
                keepScreenOn = true
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                onView(this)
            }
        },
        modifier = Modifier.fillMaxSize(),
        update = { it.player = player },
    )
}

private fun captureWatchHistory(
    recorder: WatchHistoryRecorder,
    request: VodPlaybackRequest,
    candidate: PlaybackCandidate,
    player: ExoPlayer,
    force: Boolean,
) {
    val duration = player.duration
    recorder.save(
        WatchHistoryProgress.fromPlayback(
            item = request.item,
            episode = candidate.episode,
            episodeIndex = request.episodeIndex,
            sourceId = candidate.sourceId,
            sourceName = request.sourceName,
            positionMs = player.currentPosition,
            durationMs = if (duration > 0L) duration else 0L,
            now = System.currentTimeMillis(),
        ),
        force = force,
    )
}

private fun liveMediaItem(url: String): MediaItem =
    MediaItem.Builder()
        .setUri(url)
        .setMimeType(LivePlayback.mimeType(url))
        .build()
