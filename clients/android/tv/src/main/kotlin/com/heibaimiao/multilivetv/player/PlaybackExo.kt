package com.heibaimiao.multilivetv.player

import android.content.Context
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.heibaimiao.multilivetv.net.HttpClient
import com.heibaimiao.multilivetv.net.NetworkConfig

object PlaybackExo {
    fun mediaSourceFactory(headers: Map<String, String>): DefaultMediaSourceFactory {
        val resolved = headers.ifEmpty { mapOf("User-Agent" to NetworkConfig.USER_AGENT) }
        val httpFactory = OkHttpDataSource.Factory(HttpClient.mediaOkHttp)
            .setUserAgent(resolved["User-Agent"] ?: NetworkConfig.USER_AGENT)
            .setDefaultRequestProperties(resolved)
        return DefaultMediaSourceFactory(httpFactory)
    }

    fun build(
        context: Context,
        headers: Map<String, String> = emptyMap(),
        loadControl: LoadControl? = null,
    ): ExoPlayer {
        val trackSelector = DefaultTrackSelector(context).apply {
            setParameters(
                buildUponParameters()
                    .setPreferredVideoMimeTypes(MimeTypes.VIDEO_H264, MimeTypes.VIDEO_H265),
            )
        }
        val builder = ExoPlayer.Builder(context)
            .setRenderersFactory(
                DefaultRenderersFactory(context)
                    .setEnableDecoderFallback(true)
                    .setMediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                        MediaCodecSelector.DEFAULT
                            .getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder)
                            .sortedBy { PlaybackCodecRank.sortKey(it.name, it.hardwareAccelerated) }
                    },
            )
            .setTrackSelector(trackSelector)
            .setMediaSourceFactory(mediaSourceFactory(headers))
        if (loadControl != null) builder.setLoadControl(loadControl)
        return builder.build()
    }
}
