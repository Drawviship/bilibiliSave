package app.bilibilisave.media.cache

/**
 * Throughput of the prefetcher, sampled from the bytes it actually wrote.
 *
 * The cache is filled by one background worker at a time, so a single global meter is enough:
 * [PrefetchEngine] reports every chunk it copies and the two screens that care (推荐 / 缓存) read
 * [bytesPerSecond]. Everything here is cheap enough to be polled once a second from the UI.
 */
object DownloadMeter {

    /** Speed is averaged over this window; shorter windows make the number jitter. */
    private const val WINDOW_MS = 2500L

    /** No byte for this long means the worker stopped (or is between jobs): report `0`. */
    private const val IDLE_MS = 2500L

    private val lock = Any()

    /** Cumulative bytes, sampled as `[timestampMillis, totalBytes]` pairs. */
    private val samples = ArrayDeque<LongArray>()

    private var cumulativeBytes = 0L
    private var lastByteAt = 0L

    @Volatile
    private var running = false

    @Volatile
    private var title: String? = null

    /** Size of both tracks, or `-1` until the probes answer. */
    private var totalBytes = -1L

    /** Cached bytes the job started from plus the network bytes written since. */
    private var doneBytes = 0L

    /** Progress of the current job, or null when there is nothing measurable to show. */
    data class Progress(val doneBytes: Long, val totalBytes: Long) {
        val fraction: Float
            get() = if (totalBytes <= 0L) 0f else (doneBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
    }

    /** True between [begin] and [end]: a prefetch job is downloading video/audio right now. */
    val isActive: Boolean
        get() = running

    /** Title of the video being cached, for the cache screen's "正在缓存" line. */
    val currentTitle: String?
        get() = title

    fun begin(videoTitle: String) {
        synchronized(lock) {
            running = true
            title = videoTitle
            totalBytes = -1L
            doneBytes = 0L
            // A new job starts from the current total, so the first sample of this job does not
            // include the bytes of the previous one.
            samples.clear()
            samples.addLast(longArrayOf(System.currentTimeMillis(), cumulativeBytes))
            lastByteAt = System.currentTimeMillis()
        }
    }

    fun end() {
        synchronized(lock) {
            running = false
            title = null
            lastByteAt = 0L
        }
    }

    /** Called once both track sizes are known; `-1`/`0` means "unknown, show no progress". */
    fun setTotal(bytes: Long) {
        synchronized(lock) {
            totalBytes = if (bytes > 0) bytes else -1L
        }
    }

    /**
     * Seeds the progress with bytes that were already on disk before this job started, so a
     * resumed download does not jump from 80% back to 0%.
     */
    fun setDone(bytes: Long) {
        synchronized(lock) {
            doneBytes = bytes.coerceAtLeast(0L)
        }
    }

    fun progress(): Progress? {
        synchronized(lock) {
            if (!running || totalBytes <= 0L) return null
            return Progress(doneBytes.coerceAtMost(totalBytes), totalBytes)
        }
    }

    /** Called from the download loop for every chunk copied out of the network. */
    fun onBytes(count: Int) {
        if (count <= 0) return
        synchronized(lock) {
            cumulativeBytes += count
            doneBytes += count
            val now = System.currentTimeMillis()
            lastByteAt = now
            samples.addLast(longArrayOf(now, cumulativeBytes))
            // Keep one sample older than the window: that is the reference point of the delta.
            while (samples.size > 2 && samples.first()[0] < now - WINDOW_MS) {
                samples.removeFirst()
            }
        }
    }

    fun bytesPerSecond(): Long {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            if (lastByteAt == 0L || now - lastByteAt > IDLE_MS) return 0L
            if (samples.size < 2) return 0L
            val first = samples.first()
            val last = samples.last()
            val elapsed = last[0] - first[0]
            if (elapsed <= 0L) return 0L
            return ((last[1] - first[1]) * 1000L / elapsed).coerceAtLeast(0L)
        }
    }

    /** Total bytes written since the process started; resets with it. */
    fun totalBytes(): Long = synchronized(lock) { cumulativeBytes }
}
