package app.bilibilisave.media.cache

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import app.bilibilisave.core.net.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Downloads one DASH track into [VodCache], optionally in parallel byte ranges.
 *
 * A single `CacheDataSource.open()` for the whole track is limited by one TCP stream: Bilibili's
 * CDN gives roughly 1-2 MB/s per connection, so a 100 MB 1080P video took a minute even on a fast
 * link. Here the track is cut into [CHUNK_BYTES] ranges and each range is opened as its own
 * `DataSpec(position, length)`. `SimpleCache` locks and commits every range as an independent
 * span (media3 supports concurrent non-overlapping writers on one key), so the bytes on disk are
 * still one complete, playable track — just assembled by several connections.
 *
 * Range support is checked first. A CDN that ignores `Range` answers `200` with the whole file;
 * writing that response at a non-zero offset would corrupt the cache, so those sources fall back
 * to a single sequential stream.
 */
@OptIn(UnstableApi::class)
object TrackDownloader {

    private const val TAG = "TrackDownloader"

    /** 4 MiB per range: big enough to amortise a request, small enough to redo after a blip. */
    const val CHUNK_BYTES = 4L * 1024 * 1024

    /** Splitting a small file only adds round trips. */
    private const val MIN_PARALLEL_BYTES = CHUNK_BYTES * 2

    private const val BUFFER_BYTES = 64 * 1024

    /** How often a running range checks whether playback started and it should step aside. */
    private const val PLAYBACK_CHECK_BYTES = 512 * 1024

    data class Probe(val totalBytes: Long, val supportsRange: Boolean)

    /**
     * One `Range: bytes=0-0` request. A `206` answers both questions at once (size in
     * `Content-Range`, plus "this CDN honours Range"); a `200` means the server sent the whole
     * file and must be downloaded sequentially.
     */
    suspend fun probe(client: OkHttpClient, url: String): Probe? = withContext(Dispatchers.IO) {
        try {
            probeBlocking(client, url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "probe failed: ${e.message}")
            null
        }
    }

    private suspend fun probeBlocking(client: OkHttpClient, url: String): Probe? {
        val request = Request.Builder().url(url).header("Range", "bytes=0-0").build()
        // `await()` instead of `execute()`: a failed probe is also first-hand evidence that the
        // network is unusable, which is exactly what drives NetworkMonitor on this device.
        client.newCall(request).await().use { response ->
            if (response.code == 206) {
                val total = response.header("Content-Range")
                    ?.substringAfterLast('/')?.toLongOrNull() ?: -1L
                return if (total > 0) Probe(total, supportsRange = true) else null
            }
            if (response.code == 200) {
                // The body is the entire file; closing without reading it keeps us from pulling
                // hundreds of megabytes just to learn the size.
                val total = response.body.contentLength().takeIf { it > 0 }
                    ?: response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 }
                return total?.let { Probe(it, supportsRange = false) }
            }
            Log.w(TAG, "probe HTTP ${response.code}")
            return null
        }
    }

    /**
     * Downloads [url] under [key], splitting it across at most [parallelism] connections.
     *
     * Ranges already on disk are skipped, so an interrupted download resumes without re-fetching
     * the finished chunks. [onBytes] receives network bytes only (cache hits are not counted), and
     * is called from several threads, so it must be thread-safe.
     */
    suspend fun download(
        client: OkHttpClient,
        url: String,
        key: String,
        probe: Probe?,
        parallelism: Int,
        onBytes: ((Int) -> Unit)? = null,
    ) = withContext(Dispatchers.IO) {
        val split = probe?.takeIf { it.supportsRange && it.totalBytes >= MIN_PARALLEL_BYTES }
        if (split == null || parallelism <= 1) {
            downloadWhole(client, url, key, onBytes)
            // The whole-track path cannot tell "the server closed early" from "done", so verify
            // against the probed length before the caller records a cache row for it.
            probe?.let { verifyComplete(key, it.totalBytes) }
            return@withContext
        }

        val pending = chunkRanges(split.totalBytes)
            .filterNot { isRangeCached(key, it) }
        if (pending.isEmpty()) {
            Log.i(TAG, "$key already complete")
            verifyComplete(key, split.totalBytes)
            return@withContext
        }
        Log.i(
            TAG,
            "$key: ${pending.size} ranges x ${CHUNK_BYTES / 1024 / 1024}MB, " +
                "parallelism=$parallelism, total=${split.totalBytes / 1024 / 1024}MB",
        )

        val permits = Semaphore(parallelism)
        coroutineScope {
            pending.map { range ->
                async {
                    permits.withPermit {
                        currentCoroutineContext().ensureActive()
                        // Let playback win: a 4 MB range finishes quickly, but there is no reason
                        // to start a new one while the user is buffering.
                        if (PlaybackGuard.isActive) throw YieldToPlayback()
                        downloadRange(client, url, key, range, onBytes)
                    }
                }
            }.awaitAll()
        }
        verifyComplete(key, split.totalBytes)
    }

    /**
     * Fails the download when the bytes on disk do not cover [expected].
     *
     * Truncated responses and interrupted spans both used to be recorded as finished tracks: the
     * row then claimed a complete cache entry, the cache page listed it, and opening it played a
     * few seconds and stopped (or waited for a network hole to be filled from an expired URL).
     */
    private fun verifyComplete(key: String, expected: Long) {
        if (expected <= 0) return
        val actual = VodCache.cachedBytes(key)
        if (actual < expected) throw IncompleteTrack(key, expected, actual)
    }

    /** Whole-track sequential download, used when the CDN ignores `Range` or the file is small. */
    private fun downloadWhole(
        client: OkHttpClient,
        url: String,
        key: String,
        onBytes: ((Int) -> Unit)?,
    ) {
        val dataSource = openDataSource(client, key, onBytes)
        val spec = DataSpec.Builder()
            .setUri(url)
            .setKey(key)
            .build()
        try {
            dataSource.open(spec)
            copyToEnd(dataSource)
        } finally {
            runCatching { dataSource.close() }
        }
    }

    private fun downloadRange(
        client: OkHttpClient,
        url: String,
        key: String,
        range: Range,
        onBytes: ((Int) -> Unit)?,
    ) {
        val dataSource = openDataSource(client, key, onBytes)
        val spec = DataSpec.Builder()
            .setUri(url)
            .setKey(key)
            .setPosition(range.start)
            .setLength(range.length)
            .build()
        try {
            dataSource.open(spec)
            copyToEnd(dataSource)
        } finally {
            runCatching { dataSource.close() }
        }
    }

    private fun openDataSource(
        client: OkHttpClient,
        key: String,
        onBytes: ((Int) -> Unit)?,
    ): CacheDataSource {
        // No `setCacheWriteDataSinkFactory` override: `CacheDataSource.Factory` builds the default
        // `CacheDataSink` for this cache, which is exactly what commits every range as a span.
        val upstream = VodCache.upstreamFactory(client).apply {
            if (onBytes != null) setTransferListener(BytesListener(onBytes))
        }
        return CacheDataSource.Factory()
            .setCache(VodCache.cache)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
            .createDataSource()
    }

    private fun copyToEnd(dataSource: DataSource) {
        val buffer = ByteArray(BUFFER_BYTES)
        var sinceCheck = 0
        while (true) {
            val read = dataSource.read(buffer, 0, buffer.size)
            if (read == C.RESULT_END_OF_INPUT) break
            if (read <= 0) continue
            sinceCheck += read
            if (sinceCheck >= PLAYBACK_CHECK_BYTES) {
                sinceCheck = 0
                if (PlaybackGuard.isActive) throw YieldToPlayback()
            }
        }
    }

    private fun isRangeCached(key: String, range: Range): Boolean =
        runCatching {
            VodCache.cache.getCachedBytes(key, range.start, range.length) >= range.length
        }.getOrDefault(false)

    internal data class Range(val start: Long, val length: Long) {
        val end: Long get() = start + length
    }

    internal fun chunkRanges(total: Long): List<Range> {
        if (total <= 0) return emptyList()
        val ranges = ArrayList<Range>((total / CHUNK_BYTES).toInt() + 1)
        var start = 0L
        while (start < total) {
            val length = minOf(CHUNK_BYTES, total - start)
            ranges += Range(start, length)
            start += length
        }
        return ranges
    }

    /** Thrown when playback started mid-download; the job yields instead of competing for bandwidth. */
    class YieldToPlayback : Exception("playback started")

    /**
     * Thrown when a track finished downloading but the bytes on disk do not cover it.
     *
     * Called out separately from a network error because it is a *corruption* signal: the job must
     * not record metadata for it, otherwise the video looks cached and then fails at `prepare()`.
     * The partial bytes are kept (the next attempt resumes from them and only refetches the gap).
     */
    class IncompleteTrack(key: String, expected: Long, actual: Long) : Exception(
        "incomplete $key: expected ${expected}B, cached ${actual}B",
    )

    /**
     * Forwards only *network* bytes to the meter. Reading an already-cached span goes through a
     * different data source inside `CacheDataSource`, so a resumed range does not inflate the
     * displayed speed.
     */
    private class BytesListener(private val sink: (Int) -> Unit) : TransferListener {
        override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

        override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit

        override fun onBytesTransferred(
            source: DataSource,
            dataSpec: DataSpec,
            isNetwork: Boolean,
            bytesTransferred: Int,
        ) {
            if (bytesTransferred > 0) sink(bytesTransferred)
        }

        override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) = Unit
    }
}
