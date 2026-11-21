package app.bilibilisave.media.cache

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import app.bilibilisave.core.model.DashAudio
import app.bilibilisave.core.model.DashVideo
import app.bilibilisave.core.model.PlayInfo
import app.bilibilisave.core.net.BiliConstants
import okhttp3.OkHttpClient
import java.io.File

/**
 * Process-wide media cache.
 *
 * `SimpleCache` may only be constructed **once per directory per process** — a second
 * construction throws. Everything (playback and prefetch) therefore goes through this object.
 *
 * Cache keys are stable (`bvid+cid+track`) and never contain the signed CDN query string:
 * Bilibili's `baseUrl` expires after 120 minutes, so persisting the URL would make every
 * cache lookup miss. Only the bytes are stored.
 */
@OptIn(UnstableApi::class)
object VodCache {

    private const val DIR_NAME = "vod_cache"

    @Volatile
    private var initialized = false

    lateinit var cache: SimpleCache
        private set

    fun init(context: Context, maxBytes: Long = DEFAULT_MAX_BYTES) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val dir = File(context.filesDir, DIR_NAME)
            if (!dir.exists()) dir.mkdirs()
            cache = SimpleCache(
                dir,
                LeastRecentlyUsedCacheEvictor(maxBytes),
                StandaloneDatabaseProvider(context),
            )
            initialized = true
        }
    }

    fun isInitialized(): Boolean = initialized

    /** Current on-disk size of all cached bytes. */
    fun sizeBytes(): Long = if (initialized) cache.cacheSpace else 0L

    /** Removes every cached byte and associated index entries. */
    fun clearAll() {
        if (!initialized) return
        runCatching { cache.keys.toList().forEach { key -> cache.removeResource(key) } }
    }

    fun remove(key: String) {
        if (!initialized) return
        runCatching { cache.removeResource(key) }
    }

    /**
     * True when *any* bytes of this track are on disk.
     *
     * Deliberately not `cache.isCached(key, 0, Long.MAX_VALUE)`: that compares the cached byte
     * count against the *requested* length, and `Long.MAX_VALUE` can never be satisfied — it
     * silently answered `false` for every complete download.
     */
    fun hasKey(key: String): Boolean = cachedBytes(key) > 0

    /**
     * True when every byte of every track of [meta] is on disk.
     *
     * Playback uses this to skip the `playurl` round-trip entirely: a fully cached video needs no
     * network, and asking for a fresh manifest first is what made offline playback wait for a
     * connect timeout before falling back.
     *
     * `CachedMeta` is only written after [downloadTrack] returned successfully, so its presence
     * already implies a complete download; the byte check guards against a wiped cache directory.
     */
    fun isFullyCached(meta: CachedMeta): Boolean =
        cachedBytes(meta.videoKey) > 0 && (meta.audioKey == null || cachedBytes(meta.audioKey) > 0)

    /** Bytes already on disk for one track key. */
    fun cachedBytes(key: String): Long =
        if (!initialized) 0L
        else runCatching { cache.getCachedBytes(key, 0, Long.MAX_VALUE) }.getOrDefault(0L)

    /** Total on-disk size of one cached video (both tracks). */
    fun metaSizeBytes(meta: CachedMeta): Long =
        cachedBytes(meta.videoKey) + (meta.audioKey?.let { cachedBytes(it) } ?: 0L)

    /** Deletes a single cached video and its metadata. */
    fun removeCached(meta: CachedMeta) {
        listOfNotNull(meta.videoKey, meta.audioKey).forEach { remove(it) }
        CachedMetaStore.remove(meta.bvid)
        // Danmaku and comments are part of "the video" for the user, so they go with it.
        DanmakuStore.removeFor(meta.cid)
        CommentStore.removeFor(meta.bvid)
    }

    /** Deletes every cached byte and all metadata. */
    fun clearAllCached() {
        clearAll()
        CachedMetaStore.clear()
        DanmakuStore.clear()
        CommentStore.clear()
    }

    /** Stable cache key for a video track. */
    fun videoKey(bvid: String, cid: Long, qualityId: Int): String =
        "v_${bvid}_${cid}_$qualityId"

    /** Stable cache key for an audio track. */
    fun audioKey(bvid: String, cid: Long, audioId: Int): String =
        "a_${bvid}_${cid}_$audioId"

    fun upstreamFactory(client: OkHttpClient): OkHttpDataSource.Factory =
        OkHttpDataSource.Factory(client)
            .setDefaultRequestProperties(
                mapOf(
                    "Referer" to BiliConstants.REFERER,
                    "Origin" to BiliConstants.ORIGIN,
                    "User-Agent" to BiliConstants.UA_WEB,
                ),
            )

    /**
     * Data source used by the player: reads from cache, fills the cache while streaming and
     * falls back to the network when a range is missing.
     */
    fun playingDataSourceFactory(client: OkHttpClient): CacheDataSource.Factory =
        CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstreamFactory(client))
            .setCacheWriteDataSinkFactory(
                CacheDataSink.Factory()
                    .setCache(cache)
                    .setFragmentSize(CacheDataSink.DEFAULT_FRAGMENT_SIZE),
            )
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    /** Builds the playable source, routing both tracks through the cache. */
    fun buildMediaSource(info: PlayInfo, client: OkHttpClient, bvid: String, cid: Long): MediaSource? {
        val dataSource = playingDataSourceFactory(client)
        val video = pickVideo(info)
        if (video != null) {
            val videoItem = MediaItem.Builder()
                .setUri(video.url)
                .setCustomCacheKey(videoKey(bvid, cid, video.id))
                .build()
            val videoSource = ProgressiveMediaSource.Factory(dataSource).createMediaSource(videoItem)
            val audio = pickAudio(info)
            return if (audio != null) {
                val audioItem = MediaItem.Builder()
                    .setUri(audio.url)
                    .setCustomCacheKey(audioKey(bvid, cid, audio.id))
                    .build()
                val audioSource = ProgressiveMediaSource.Factory(dataSource).createMediaSource(audioItem)
                MergingMediaSource(videoSource, audioSource)
            } else {
                videoSource
            }
        }
        val durl = info.durl.firstOrNull { it.url.isNotBlank() } ?: return null
        return ProgressiveMediaSource.Factory(dataSource).createMediaSource(MediaItem.fromUri(durl.url))
    }

    /** Builds a source purely from persisted metadata, for offline playback. */
    fun buildMediaSourceFromMeta(meta: CachedMeta, client: OkHttpClient): MediaSource? {
        if (meta.videoUrl.isBlank()) return null
        val dataSource = playingDataSourceFactory(client)
        val videoItem = MediaItem.Builder()
            .setUri(meta.videoUrl)
            .setCustomCacheKey(meta.videoKey)
            .build()
        val videoSource = ProgressiveMediaSource.Factory(dataSource).createMediaSource(videoItem)
        val audioUrl = meta.audioUrl
        val audioKey = meta.audioKey
        return if (!audioUrl.isNullOrBlank() && !audioKey.isNullOrBlank()) {
            val audioItem = MediaItem.Builder()
                .setUri(audioUrl)
                .setCustomCacheKey(audioKey)
                .build()
            val audioSource = ProgressiveMediaSource.Factory(dataSource).createMediaSource(audioItem)
            MergingMediaSource(videoSource, audioSource)
        } else {
            videoSource
        }
    }

    /** Blocking full-track download used by the prefetcher. */
    fun downloadTrack(client: OkHttpClient, url: String, key: String) {
        val cacheDataSource = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstreamFactory(client))
            .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
            .createDataSource()
        val spec = androidx.media3.datasource.DataSpec.Builder()
            .setUri(url)
            .setKey(key)
            .build()
        CacheWriter(cacheDataSource, spec, ByteArray(64 * 1024), null).cache()
    }

    /**
     * Drops data that no longer belongs to a cache entry.
     *
     * Two kinds accumulate: cache keys whose metadata was removed (deleted from the manager
     * while the bytes were still being written), and metadata whose bytes the LRU evicted. Both
     * leave the cache page showing entries that no longer occupy disk while `cacheSpace` keeps
     * reporting gigabytes that can never be reclaimed from the UI.
     *
     * @return (entries removed, bytes freed by key deletion)
     */
    fun purgeOrphans(): Pair<Int, Long> {
        if (!initialized) return 0 to 0L
        var removed = 0
        var freed = 0L

        // 1. Metadata whose bytes are gone (evicted or removed behind our back).
        for (meta in CachedMetaStore.all()) {
            val videoBytes = cachedBytes(meta.videoKey)
            val audioBytes = meta.audioKey?.let { cachedBytes(it) } ?: 0L
            if (videoBytes == 0L && audioBytes == 0L) {
                CachedMetaStore.remove(meta.bvid)
                removed++
            }
        }

        // 2. Cache keys that no metadata points at any more.
        val referenced = CachedMetaStore.all()
            .flatMap { listOfNotNull(it.videoKey, it.audioKey) }
            .toSet()
        runCatching {
            cache.keys.filterNot { it in referenced }.forEach { key ->
                freed += cachedBytes(key)
                remove(key)
                removed++
            }
        }
        return removed to freed
    }

    fun pickVideo(info: PlayInfo): DashVideo? {
        val videos = info.dash?.video.orEmpty().filter { it.url.isNotBlank() }
        if (videos.isEmpty()) return null
        val maxHeight = videos.maxOf { it.height }
        val tallest = videos.filter { it.height == maxHeight }
        return tallest.firstOrNull { it.codecid == CODEC_AVC } ?: tallest.first()
    }

    fun pickAudio(info: PlayInfo): DashAudio? =
        info.dash?.audio.orEmpty().filter { it.url.isNotBlank() }.maxByOrNull { it.id }

    private const val CODEC_AVC = 7

    private val DEFAULT_MAX_BYTES = 3L * 1024 * 1024 * 1024
}
