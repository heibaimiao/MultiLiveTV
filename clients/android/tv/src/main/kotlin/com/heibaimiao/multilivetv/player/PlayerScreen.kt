package com.heibaimiao.multilivetv.player

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import com.heibaimiao.multilivetv.R
import com.heibaimiao.multilivetv.history.VodPlaybackRequest
import com.heibaimiao.multilivetv.history.WatchHistoryDisplay
import com.heibaimiao.multilivetv.history.WatchHistoryProgress
import com.heibaimiao.multilivetv.history.WatchHistoryRecorder
import com.heibaimiao.multilivetv.history.WatchHistoryStore
import com.heibaimiao.multilivetv.live.LiveChannel
import com.heibaimiao.multilivetv.live.LiveChannelNav
import com.heibaimiao.multilivetv.live.LiveGroup
import com.heibaimiao.multilivetv.live.LiveOsdPolicy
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
import com.heibaimiao.multilivetv.ui.TvAction
import com.heibaimiao.multilivetv.vod.VodService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

data class LivePlaySession(
    val group: LiveGroup,
    val channel: LiveChannel,
)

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
        PlaybackExo.build(
            context,
            loadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    VodPlayerHud.MIN_BUFFER_MS,
                    VodPlayerHud.MAX_BUFFER_MS,
                    VodPlayerHud.PLAYBACK_BUFFER_MS,
                    VodPlayerHud.REBUFFER_MS,
                )
                .setPrioritizeTimeOverSizeThresholds(true)
                .build(),
        ).apply {
            if (!WatchHistoryDisplay.showPlayingOverlay) {
                trackSelectionParameters = trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    .build()
            }
        }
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

    PlayerStage(
        player = player,
        ready = ready,
        status = status,
        subtitle = LiveStreamFailover.lineLabel(index, candidates.size).ifEmpty { null },
        onClose = onClose,
        onSeekCommitted = { capture(true) },
        onRetry = if (terminalError != null) ::retryPlayback else null,
    )
}

@Composable
fun LivePlayerScreen(
    session: LivePlaySession,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val health = LiveStreamHealthStore.shared
    val controller = remember { LiveSessionController() }
    var current by remember { mutableStateOf(session.channel) }
    var streamIndex by remember {
        mutableIntStateOf(LiveStreamFailover.preferredIndex(session.channel.urls, health))
    }
    var retryNonce by remember { mutableIntStateOf(0) }
    var osd by remember { mutableStateOf(session.channel.name) }
    var failed by remember { mutableStateOf<String?>(null) }
    BackHandler(onBack = onClose)

    val stream = current.streams.getOrNull(streamIndex)
    val url = stream?.url.orEmpty()
    val urlState = rememberUpdatedState(url)
    val currentState = rememberUpdatedState(current)
    val lineLabel = LiveStreamFailover.lineLabel(streamIndex, current.streams.size)

    val player = remember {
        PlaybackExo.build(context)
    }

    fun failOverOrStop(message: String, timedOut: Boolean) {
        val channel = currentState.value
        val next = if (timedOut) {
            controller.onPrepareTimedOut(channel.urls, health)
        } else {
            controller.advanceStreamOrFail(channel.urls, health)
        }
        if (next != null) {
            streamIndex = next
        } else {
            failed = message
        }
    }

    fun retryPlayback() {
        val channel = currentState.value
        health.clear(channel.urls)
        streamIndex = LiveStreamFailover.preferredIndex(channel.urls, health)
        failed = null
        retryNonce += 1
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                controller.onFirstFrameRendered()
                health.recordSuccess(urlState.value)
            }

            override fun onPlayerError(error: PlaybackException) {
                failOverOrStop(
                    PlaybackSupport.userFacingError(urlState.value, error.message),
                    timedOut = false,
                )
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    LaunchedEffect(current.id, streamIndex, retryNonce) {
        failed = null
        val channel = current
        osd = LiveOsdPolicy.switchLabel(channel.name, lineLabel)
        val playStream = channel.streams.getOrNull(streamIndex)
        if (playStream == null || playStream.url.isEmpty()) {
            failed = "当前频道无法播放"
            return@LaunchedEffect
        }
        controller.beginSwitch(channel, streamIndex)
        val headers = playStream.headers.ifEmpty { mapOf("User-Agent" to NetworkConfig.USER_AGENT) }
        player.setMediaSource(
            PlaybackExo.mediaSourceFactory(headers).createMediaSource(liveMediaItem(playStream.url)),
        )
        player.prepare()
        player.playWhenReady = true
        delay(LivePlayTimeout.PREPARE_MS)
        if (LivePlayTimeout.isExpired(LivePlayTimeout.PREPARE_MS, controller.state.firstFrameRendered)) {
            failOverOrStop("无法播放", timedOut = true)
        }
    }

    LaunchedEffect(current.id, streamIndex, retryNonce) {
        val shown = LiveOsdPolicy.switchLabel(current.name, lineLabel)
        delay(LiveOsdPolicy.AUTO_HIDE_MS)
        if (LiveOsdPolicy.shouldHide(osd, shown)) {
            osd = LiveOsdPolicy.watchLabel()
        }
    }

    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val zap = when (event.key) {
                    Key.DirectionUp, Key.ChannelUp -> -1
                    Key.DirectionDown, Key.ChannelDown -> 1
                    else -> null
                }
                if (zap != null) {
                    LiveChannelNav.step(session.group, current, zap)?.let { next ->
                        current = next
                        streamIndex = LiveStreamFailover.preferredIndex(next.urls, health)
                        failed = null
                    }
                    true
                } else {
                    false
                }
            },
    ) {
        PlayerSurface(player, fillScreen = true)
        if (failed != null) {
            Column(
                Modifier
                    .align(Alignment.Center)
                    .padding(32.dp)
                    .background(Color.Black.copy(alpha = 0.7f))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(failed!!, color = Color.White)
                TvAction("重试", onClick = { retryPlayback() })
            }
        }
        if (WatchHistoryDisplay.showPlayingOverlay && osd.isNotEmpty()) {
            Text(
                osd,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(32.dp)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun PlayerStage(
    player: ExoPlayer,
    ready: Boolean,
    status: String,
    subtitle: String? = null,
    onClose: () -> Unit,
    onSeekCommitted: () -> Unit,
    onRetry: (() -> Unit)? = null,
) {
    val focus = remember { FocusRequester() }
    var hudVisible by remember { mutableStateOf(true) }
    var isPlaying by remember { mutableStateOf(player.isPlaying) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var bufferedMs by remember { mutableLongStateOf(0L) }
    var holdDir by remember { mutableIntStateOf(0) }
    val seeking = holdDir != 0
    val seekingState = rememberUpdatedState(seeking)
    val onSeekCommittedState = rememberUpdatedState(onSeekCommitted)

    fun applySeek(deltaMs: Long) {
        val duration = player.duration.let { if (it > 0L) it else 0L }
        val target = VodPlayerHud.seekBy(player.currentPosition, duration, deltaMs)
        player.seekTo(target)
        positionMs = target
        durationMs = duration
        hudVisible = true
        onSeekCommittedState.value()
    }

    fun togglePlay() {
        if (player.isPlaying) player.pause() else player.play()
        hudVisible = true
    }

    BackHandler {
        when (VodPlayerHud.onBack(hudVisible && ready)) {
            VodPlayerHud.BackAction.Hide -> hudVisible = false
            VodPlayerHud.BackAction.Exit -> onClose()
        }
    }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    LaunchedEffect(ready) {
        if (ready) hudVisible = true
    }

    LaunchedEffect(player, ready) {
        if (!ready) return@LaunchedEffect
        while (true) {
            if (!seekingState.value) {
                positionMs = player.currentPosition.coerceAtLeast(0L)
                val duration = player.duration
                durationMs = if (duration > 0L) duration else 0L
                val buffered = player.bufferedPosition
                bufferedMs = if (buffered > 0L) buffered else 0L
            }
            delay(250)
        }
    }

    LaunchedEffect(hudVisible, isPlaying, seeking, ready) {
        if (!ready || !VodPlayerHud.shouldAutoHide(hudVisible, isPlaying, seeking)) return@LaunchedEffect
        delay(VodPlayerHud.AUTO_HIDE_MS)
        hudVisible = false
    }

    LaunchedEffect(holdDir) {
        if (holdDir == 0) return@LaunchedEffect
        var elapsed = 0L
        while (true) {
            val interval = VodPlayerHud.holdIntervalMs(elapsed)
            delay(interval)
            elapsed += interval
            applySeek(holdDir * VodPlayerHud.holdStepMs(elapsed))
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focus)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (!ready) return@onPreviewKeyEvent false
                val key = event.key
                val isLeft = key == Key.DirectionLeft || key == Key.MediaRewind
                val isRight = key == Key.DirectionRight || key == Key.MediaFastForward
                if (event.type == KeyEventType.KeyUp) {
                    if (isLeft && holdDir == -1) holdDir = 0
                    if (isRight && holdDir == 1) holdDir = 0
                    return@onPreviewKeyEvent isLeft || isRight
                }
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when {
                    isLeft -> {
                        if (holdDir != -1) {
                            applySeek(-VodPlayerHud.STEP_MS)
                            holdDir = -1
                        }
                        true
                    }
                    isRight -> {
                        if (holdDir != 1) {
                            applySeek(VodPlayerHud.STEP_MS)
                            holdDir = 1
                        }
                        true
                    }
                    key == Key.DirectionUp || key == Key.DirectionDown -> {
                        hudVisible = true
                        true
                    }
                    key == Key.DirectionCenter ||
                        key == Key.Enter ||
                        key == Key.MediaPlayPause ||
                        key == Key.MediaPlay ||
                        key == Key.MediaPause -> {
                        togglePlay()
                        true
                    }
                    else -> false
                }
            },
    ) {
        if (ready) {
            PlayerSurface(player)
            TvVodHud(
                visible = hudVisible,
                playing = isPlaying,
                positionMs = positionMs,
                durationMs = durationMs,
                bufferedMs = bufferedMs,
                modifier = Modifier.fillMaxSize(),
            )
            if (WatchHistoryDisplay.showPlayingOverlay && status.isNotEmpty()) {
                Column(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(32.dp),
                ) {
                    Text(status, color = Color.White)
                    if (!subtitle.isNullOrEmpty()) {
                        Text(subtitle, color = Color.White.copy(alpha = 0.8f))
                    }
                }
            }
        } else {
            Column(
                Modifier.align(Alignment.Center),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(status, color = AppTheme.textSecondary)
                if (onRetry != null) {
                    TvAction("重试", onRetry)
                }
            }
        }
    }
}

@Composable
private fun PlayerSurface(player: ExoPlayer, fillScreen: Boolean = false) {
    val resizeMode = if (fillScreen) {
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    } else {
        AspectRatioFrameLayout.RESIZE_MODE_FIT
    }
    AndroidView(
        factory = { ctx ->
            (LayoutInflater.from(ctx).inflate(R.layout.player_surface, null) as PlayerView).apply {
                this.player = player
                keepScreenOn = true
                useController = false
                this.resizeMode = resizeMode
                if (!WatchHistoryDisplay.showPlayingOverlay) {
                    subtitleView?.visibility = android.view.View.GONE
                }
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
        },
        modifier = Modifier.fillMaxSize(),
        update = { view ->
            view.player = player
            view.resizeMode = resizeMode
        },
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
