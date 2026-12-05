package app.bilibilisave.media.cache

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import app.bilibilisave.core.model.DashAudio
import app.bilibilisave.core.model.DashVideo
import app.bilibilisave.core.model.PlayInfo
import app.bilibilisave.core.model.pickDashAudio
import app.bilibilisave.core.model.pickDashVideo
import app.bilibilisave.core.net.BiliConstants
import app.bilibilisave.media.CodecSupport
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap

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
    private const val TAG = "VodCache"

/** Shared with `PlaySourceBuilder`: one tag for "which CDN is this video playing from". */
private const val PLAY_TAG = "PlaySource"

    /** Used only before [CacheSettings] is available; the real quota comes from [init]. */
    private val DEFAULT_MAX_BYTES = 3L * 1024 * 1024 * 1024

    @Volatile
    private var initialized = false

    lateinit var cache: SimpleCache
        private set

    /**
     * Live quota, read by [AdaptiveEvictor] on every decision so changes apply immediately.
     */
    @Volatile
    private var maxBytesLimit: Long = DEFAULT_MAX_BYTES

    private lateinit var evictor: AdaptiveEvictor

    fun init(context: Context, maxBytes: Long = DEFAULT_MAX_BYTES) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            maxBytesLimit = maxBytes
            val dir = File(context.filesDir, DIR_NAME)
            if (!dir.exists()) dir.mkdirs()
            evictor = AdaptiveEvictor(
                maxBytesProvider = { maxBytesLimit },
                isProtected = { key -> activeKeys.contains(key) },
            )
            cache = SimpleCache(
                dir,
                evictor,
                StandaloneDatabaseProvider(context),
            )
            initialized = true
        }
        // A cache that was filled under a larger quota must shrink when the app restarts with a
        // smaller one; nothing else triggers the evictor until the next write. Shrinking can walk
        // the whole cache and this runs from Application.onCreate, so it must not hold the main
        // thread — the first prefetch write would otherwise land behind a multi-second delete
        // sweep and the launcher would show a blank frame.
        Thread(
            {
                runCatching { evictor.trim(cache) }
                    .onFailure { Log.w(TAG, "startup trim failed: ${it.message}") }
            },
            "vod-cache-trim",
        ).start()
    }

    /**
     * Applies a new disk quota without restarting.
     *
     * Blocking: shrinking a full 10 GB cache evicts entries one by one, so call this off the main
     * thread.
     */
    fun updateQuota(maxBytes: Long) {
        if (!initialized) return
        maxBytesLimit = maxBytes
        evictor.trim(cache)
        Log.i(TAG, "quota applied: ${maxBytes / 1024 / 1024}MB, now ${sizeBytes() / 1024 / 1024}MB")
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
     * `CachedMeta` is only written after both tracks finished downloading, so its presence
     * already implies a complete download — **but only if the row carries the track lengths**. For
     * rows that do, the byte count is compared against the real length, which is what catches the
     * half-written track that used to be classified as playable ("there are some bytes under this
     * key"). Rows written before [CachedMeta.videoLength] existed fall back to the weaker check.
     */
    fun isFullyCached(meta: CachedMeta): Boolean =
        trackComplete(meta.videoKey, meta.videoLength) &&
            (meta.audioKey == null || trackComplete(meta.audioKey, meta.audioLength))

    /**
     * True when [key] holds at least [expected] bytes (or, when [expected] is unknown, any bytes).
     *
     * Contiguous prefix only: a hole in the middle means playback would have to fetch it from the
     * network, and the signed URL in a persisted `CachedMeta` is long expired by then.
     */
    private fun trackComplete(key: String, expected: Long): Boolean {
        val bytes = cachedBytes(key)
        return if (expected > 0) bytes >= expected else bytes > 0
    }


    /** Bytes already on disk for one track key. */
    fun cachedBytes(key: String): Long =
        if (!initialized) 0L
        else runCatching { cache.getCachedBytes(key, 0, Long.MAX_VALUE) }.getOrDefault(0L)

    /**
     * Every byte on disk for [key], including spans after a hole.
     *
     * [cachedBytes] stops at the first missing range, which is what playback needs. A partially
     * downloaded track written by [TrackDownloader] can have several committed ranges separated by
     * holes; progress and resume calculations need all of them.
     */
    fun cachedSpanBytes(key: String): Long =
        if (!initialized) 0L
        else runCatching { cache.getCachedSpans(key).sumOf { it.length } }.getOrDefault(0L)

    /** Total on-disk size of one cached video (both tracks). */
    fun metaSizeBytes(meta: CachedMeta): Long =
        cachedBytes(meta.videoKey) + (meta.audioKey?.let { cachedBytes(it) } ?: 0L)

    /** Deletes a single cached video and its metadata. */
    fun removeCached(meta: CachedMeta) {
        listOfNotNull(meta.videoKey, meta.audioKey).forEach { remove(it) }
        // Danmaku and comments are part of "the video" for the user, so they go with it.
        forgetEntry(meta)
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
     * Data source used by the player: reads from cache, falls back to the network when a range is
     * missing. It never writes.
     *
     * Playback used to fill the same `SimpleCache` while streaming. Those bytes had no metadata,
     * so the cache screen could neither show nor delete them, yet they counted against the quota
     * and pushed out real prefetched videos — 2.75 GB of the 10 GB cache was unaccounted for.
     * The prefetcher is now the only writer, which keeps "what is on disk" equal to "what the
     * cache page lists".
     */
    fun playingDataSourceFactory(
        client: OkHttpClient,
        cdnCandidates: List<String> = emptyList(),
    ): CacheDataSource.Factory {
        val network: DataSource.Factory = upstreamFactory(client)
        val upstream = if (cdnCandidates.size > 1) {
            CdnFallbackDataSourceFactory(network, cdnCandidates)
        } else {
            network
        }
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /**
     * Builds the playable source, routing both tracks through the cache.
     *
     * [metadata] is attached to the items so the media notification (and the lock screen) can show
     * the title/uploader instead of an empty "未知" row while playback continues in the background.
     */
    fun buildMediaSource(
        info: PlayInfo,
        client: OkHttpClient,
        bvid: String,
        cid: Long,
        metadata: MediaMetadata? = null,
        /** Quality the caller asked for (`qn`); `0` means "whatever the manifest says". */
        requestedQuality: Int = 0,
    ): MediaSource? {
        val dataSource = playingDataSourceFactory(client)
        val video = pickVideo(info, requestedQuality)
        if (video != null) {
            // Logged without the signed query: which CDN a video resolved to is the first thing
            // to check when one specific video takes 15s to start while others are instant.
            Log.i(PLAY_TAG, "video host=${video.preferredUrl.substringBefore('?').take(120)}")
            val videoItem = MediaItem.Builder()
                .setUri(video.preferredUrl)
                .setCustomCacheKey(videoKey(bvid, cid, video.id))
                .apply { if (metadata != null) setMediaMetadata(metadata) }
                .build()
            val videoSource = ProgressiveMediaSource.Factory(
                playingDataSourceFactory(client, video.cdnCandidates()),
            ).createMediaSource(videoItem)
            val audio = pickAudio(info)
            return if (audio != null) {
                val audioItem = MediaItem.Builder()
                    .setUri(audio.preferredUrl)
                    .setCustomCacheKey(audioKey(bvid, cid, audio.id))
                    .apply { if (metadata != null) setMediaMetadata(metadata) }
                    .build()
                val audioSource = ProgressiveMediaSource.Factory(
                    playingDataSourceFactory(client, audio.cdnCandidates()),
                ).createMediaSource(audioItem)
                MergingMediaSource(videoSource, audioSource)
            } else {
                videoSource
            }
        }
        val durl = info.durl.firstOrNull { it.url.isNotBlank() } ?: return null
        return ProgressiveMediaSource.Factory(dataSource).createMediaSource(MediaItem.fromUri(durl.url))
    }

    /** Builds a source purely from persisted metadata, for offline playback. */
    fun buildMediaSourceFromMeta(
        meta: CachedMeta,
        client: OkHttpClient,
        metadata: MediaMetadata? = null,
    ): MediaSource? {
        if (meta.videoUrl.isBlank()) return null
        val dataSource = playingDataSourceFactory(client)
        val videoItem = MediaItem.Builder()
            .setUri(meta.videoUrl)
            .setCustomCacheKey(meta.videoKey)
            .apply { if (metadata != null) setMediaMetadata(metadata) }
            .build()
        val videoSource = ProgressiveMediaSource.Factory(dataSource).createMediaSource(videoItem)
        val audioUrl = meta.audioUrl
        val audioKey = meta.audioKey
        return if (!audioUrl.isNullOrBlank() && !audioKey.isNullOrBlank()) {
            val audioItem = MediaItem.Builder()
                .setUri(audioUrl)
                .setCustomCacheKey(audioKey)
                .apply { if (metadata != null) setMediaMetadata(metadata) }
                .build()
            val audioSource = ProgressiveMediaSource.Factory(dataSource).createMediaSource(audioItem)
            MergingMediaSource(videoSource, audioSource)
        } else {
            videoSource
        }
    }

    /**
     * Marks [key] as belonging to an in-flight prefetch job.
     *
     * Protection has to span the *whole* job, not one track: after the video track finishes and
     * before its metadata row is written, the key is still unreferenced. A concurrent [reconcile]
     * would classify those bytes as an orphan and delete them mid-job.
     */
    fun protectKey(key: String) {
        activeKeys.add(key)
    }

    fun releaseKeys(keys: Collection<String>) {
        activeKeys.removeAll(keys.toSet())
    }

    /**
     * Keys currently being written by [TrackDownloader]. Never garbage-collected by [reconcile].
     */
    private val activeKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Result of one consistency pass. `removedEntries` counts metadata rows that lost their bytes,
     * `removedKeys` counts cache keys no metadata row points at.
     */
    data class Maintenance(
        val removedEntries: Int = 0,
        val removedKeys: Int = 0,
        val freedBytes: Long = 0,
    ) {
        val changed: Boolean get() = removedEntries > 0 || removedKeys > 0
    }

    /**
     * Brings the byte cache and [CachedMetaStore] back into agreement.
     *
     * The evictor ([AdaptiveEvictor]) deletes bytes without telling anyone, and an interrupted
     * download leaves partial tracks behind. Both leave data the cache page can never show or
     * free: metadata whose tracks are gone, and whole tracks no metadata references. This pass
     * removes both, and with them the danmaku/comment sidecars of dead entries, so the number on
     * the cache screen matches what is actually on disk.
     *
     * Safe to call repeatedly; cheap enough for app start and a periodic UI refresh. Never touches
     * a key that is being downloaded right now.
     */
    fun reconcile(): Maintenance {
        if (!initialized) return Maintenance()
        // An unparsable index looks exactly like "nothing is cached", so deleting unreferenced
        // keys here would throw away every byte on disk. Leave the data alone instead.
        if (CachedMetaStore.loadFailed) {
            Log.w(TAG, "reconcile skipped: cached metadata index is unreadable")
            return Maintenance()
        }

        var removedEntries = 0
        var removedKeys = 0
        var freed = 0L

        // 1. Metadata whose bytes are incomplete (evicted, or an aborted download that left only
        //    one of the two tracks behind). "Both tracks present" is the same test the player uses
        //    to decide whether the video can be opened offline; a half-cached entry would sit in
        //    the cache page as an unplayable row.
        //    The sidecars go with the entry, otherwise danmaku/comment files outlive the video
        //    forever — their directories have no other owner-based cleanup.
        for (meta in CachedMetaStore.all()) {
            if (!isFullyCached(meta)) {
                forgetEntry(meta)
                removedEntries++
            }
        }

        // 2. Keys no surviving metadata row references — an interrupted download, or bytes written
        //    by a build that cached during playback.
        //
        //    Guarded twice, because deleting bytes is the only irreversible thing this method does:
        //
        //    a) the index file was *missing* — the in-memory map is empty while the byte cache may
        //       hold gigabytes. Treating that as "nothing is referenced" would delete every offline
        //       video in one pass, so the keys are left alone; cache keys are stable, so a later
        //       prefetch of the same video reuses the bytes.
        //
        //    b) the index was *unreadable* and has been moved aside. This is the case the old guard
        //       missed: `quarantine()` used to set `filePresent = true` with an empty map, which
        //       passed check (a) and let the sweep delete the entire library. [indexIncomplete]
        //       now records "the index is gone but the bytes are still ours", so the sweep stays
        //       off instead of emptying the disk.
        if (CachedMetaStore.indexIncomplete) {
            Log.w(
                TAG,
                "reconcile: index was lost, keeping ${cache.cacheSpace / 1024 / 1024}MB " +
                    "(re-prefetch reuses these bytes)",
            )
            return Maintenance(removedEntries, 0, 0)
        }
        if (!CachedMetaStore.filePresent && CachedMetaStore.size() == 0) {
            Log.w(TAG, "reconcile: index file missing, keeping ${cache.cacheSpace / 1024 / 1024}MB")
            return Maintenance(removedEntries, 0, 0)
        }
        val referenced = CachedMetaStore.all()
            .flatMap { listOfNotNull(it.videoKey, it.audioKey) }
            .toSet() + activeKeys
        val keys = runCatching { cache.keys.toList() }.getOrDefault(emptyList())
        for (key in keys) {
            if (key in referenced) continue
            freed += cachedBytes(key)
            remove(key)
            removedKeys++
        }

        if (removedEntries > 0 || removedKeys > 0) {
            Log.i(
                TAG,
                "reconcile: entries=$removedEntries keys=$removedKeys freed=${freed / 1024 / 1024}MB",
            )
        }
        return Maintenance(removedEntries, removedKeys, freed)
    }

    /** Drops one entry's metadata and every sidecar file keyed off it. */
    private fun forgetEntry(meta: CachedMeta) {
        CachedMetaStore.remove(meta.bvid)
        DanmakuStore.removeFor(meta.cid)
        CommentStore.removeFor(meta.bvid)
    }

    /**
     * Drops data that no longer belongs to a cache entry.
     *
     * Unlike [reconcile], this is an explicit user action from the cache screen ("清理"), so it is
     * also the escape hatch for a lost index: after the index was quarantined, the orphan sweep
     * stays off for the whole process to protect bytes that are still the user's offline library.
     * Pressing the button means "I accept that unreferenced bytes go", which is the only way to get
     * that space back short of clearing everything.
     *
     * @return (entries removed, bytes freed by key deletion)
     */
    fun purgeOrphans(): Pair<Int, Long> {
        CachedMetaStore.allowOrphanSweep()
        val result = reconcile()
        return (result.removedEntries + result.removedKeys) to result.freedBytes
    }

    /**
     * Bytes [reconcile] would free right now.
     *
     * The cache page used to subtract the metadata sizes from [sizeBytes], which counts the
     * partial bytes of a download in flight and offered to "free" data that is protected and
     * therefore not removable — the number only ever looked wrong. This walks the real keys.
     */
    fun reclaimableBytes(): Long {
        if (!initialized) return 0
        val referenced = CachedMetaStore.all()
            .flatMap { listOfNotNull(it.videoKey, it.audioKey) }
            .toSet() + activeKeys
        val keys = runCatching { cache.keys.toList() }.getOrDefault(emptyList())
        var bytes = 0L
        for (key in keys) {
            if (key in referenced) continue
            bytes += cachedBytes(key)
        }
        return bytes
    }

    fun pickVideo(info: PlayInfo, requestedQuality: Int = 0): DashVideo? =
        pickDashVideo(
            info,
            isPlayable = {
                CodecSupport.supportsVideoCodecId(it.codecid) && !CodecSupport.isDolbyVision(it.codecs)
            },
            requestedQuality = requestedQuality,
        )

    fun pickAudio(info: PlayInfo): DashAudio? =
        pickDashAudio(info) { CodecSupport.supportsAudioCodecId(it.codecid, it.codecs) }
}

/**
 * Every URL offered for this track, best host first. The fallback data source walks this list
 * when the first candidate refuses to connect (see [CdnFallbackDataSourceFactory]).
 */
private fun DashVideo.cdnCandidates(): List<String> =
    (listOf(preferredUrl, url) + backups).filter { it.isNotBlank() }.distinct()

private fun DashAudio.cdnCandidates(): List<String> =
    (listOf(preferredUrl, url) + backups).filter { it.isNotBlank() }.distinct()
