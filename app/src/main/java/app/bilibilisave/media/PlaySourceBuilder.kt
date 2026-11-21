package app.bilibilisave.media

import androidx.media3.common.MediaItem
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import app.bilibilisave.core.model.DashAudio
import app.bilibilisave.core.model.DashVideo
import app.bilibilisave.core.model.PlayInfo
import app.bilibilisave.core.net.BiliConstants
import okhttp3.OkHttpClient

/**
 * Turns a DASH [PlayInfo] into something ExoPlayer can play.
 *
 * Bilibili serves separate video/audio tracks without a full MPD manifest, so the two are
 * merged with [MergingMediaSource]. The CDN rejects requests missing `Referer`/desktop UA.
 */
object PlaySourceBuilder {

    fun dataSourceFactory(client: OkHttpClient): OkHttpDataSource.Factory =
        OkHttpDataSource.Factory(client)
            .setDefaultRequestProperties(
                mapOf(
                    "Referer" to BiliConstants.REFERER,
                    "Origin" to BiliConstants.ORIGIN,
                    "User-Agent" to BiliConstants.UA_WEB,
                ),
            )

    /** Prefers AVC (codecid 7) at the highest height, then falls back to the tallest track. */
    fun pickVideo(info: PlayInfo): DashVideo? {
        val videos = info.dash?.video.orEmpty().filter { it.url.isNotBlank() }
        if (videos.isEmpty()) return null
        val maxHeight = videos.maxOf { it.height }
        val tallest = videos.filter { it.height == maxHeight }
        return tallest.firstOrNull { it.codecid == CODEC_AVC } ?: tallest.first()
    }

    fun pickAudio(info: PlayInfo): DashAudio? =
        info.dash?.audio.orEmpty().filter { it.url.isNotBlank() }.maxByOrNull { it.id }

    fun build(info: PlayInfo, client: OkHttpClient): MediaSource? {
        val dataSource = dataSourceFactory(client)
        val video = pickVideo(info)
        if (video != null) {
            val videoSource = ProgressiveMediaSource.Factory(dataSource)
                .createMediaSource(MediaItem.fromUri(video.url))
            val audio = pickAudio(info)
            return if (audio != null) {
                val audioSource = ProgressiveMediaSource.Factory(dataSource)
                    .createMediaSource(MediaItem.fromUri(audio.url))
                MergingMediaSource(videoSource, audioSource)
            } else {
                videoSource
            }
        }
        // Fallback: progressive durl (MP4), e.g. for some PGC / legacy responses.
        val durl = info.durl.firstOrNull { it.url.isNotBlank() } ?: return null
        return ProgressiveMediaSource.Factory(dataSource)
            .createMediaSource(MediaItem.fromUri(durl.url))
    }

    private const val CODEC_AVC = 7
}
