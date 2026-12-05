package app.bilibilisave.media.cache

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import java.util.LinkedHashMap

/**
 * Cache evictor whose quota can change at runtime.
 *
 * Media3's [androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor] freezes its byte
 * limit when [androidx.media3.datasource.cache.SimpleCache] is constructed, so the settings screen
 * had to tell the user to restart the app. This variant reads the limit on every decision and
 * evicts oldest-touched keys until the cache fits, which makes a quota change take effect on the
 * spot.
 *
 * Keys of in-flight downloads are protected by the caller: evicting a half-written track would
 * only make the prefetcher download it again.
 */
@OptIn(UnstableApi::class)
class AdaptiveEvictor(
    private val maxBytesProvider: () -> Long,
    private val isProtected: (String) -> Boolean,
) : CacheEvictor {

    private val TAG = "AdaptiveEvictor"

    /** Access-ordered LRU. Guarded by [lock]; `onSpanTouched` fires on every cache read. */
    private val order = LinkedHashMap<String, Long>(128, 0.75f, true)
    private val lock = Any()

    override fun requiresCacheSpanTouches(): Boolean = true

    override fun onCacheInitialized() = Unit

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        touch(key)
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        touch(span.key)
        trim(cache)
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        synchronized(lock) { order.remove(span.key) }
    }

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        touch(newSpan.key)
    }

    private fun touch(key: String) {
        synchronized(lock) { order[key] = System.currentTimeMillis() }
    }

    /**
     * Drops least-recently-used keys until the cache fits [maxBytesProvider].
     *
     * Callable from outside (init, quota change): the evictor callbacks only fire on cache
     * activity, so shrinking the quota on an idle cache would otherwise wait for the next
     * download.
     */
    fun trim(cache: Cache) {
        val limit = maxBytesProvider()
        if (limit <= 0) return
        var removed = 0
        var freed = 0L
        while (cache.cacheSpace > limit) {
            val victim = pickVictim(cache) ?: break
            freed += runCatching { cache.getCachedBytes(victim, 0, Long.MAX_VALUE) }.getOrDefault(0L)
            runCatching { cache.removeResource(victim) }
            synchronized(lock) { order.remove(victim) }
            removed++
        }
        prune(cache)
        if (removed > 0) {
            Log.i(TAG, "trim: removed=$removed freed=${freed / 1024 / 1024}MB")
        }
    }

    /**
     * Drops keys whose bytes no longer exist from the LRU map.
     *
     * [onSpanRemoved] normally keeps the map in step with the cache, but it only fires for
     * removals media3 performs itself. A key can stop existing without that callback — the cache
     * being rebuilt, a removal through a path that does not report, or an entry that was only ever
     * touched but never written. Those keys used to stay in `order` for the life of the process,
     * so a long session slowly accumulated entries that could never become a victim (their byte
     * count is 0). This runs after every trim, which is the only time the map is walked anyway.
     */
    private fun prune(cache: Cache) {
        val gone = synchronized(lock) {
            order.keys.filter { key ->
                runCatching { cache.getCachedBytes(key, 0, Long.MAX_VALUE) <= 0 }
                    .getOrDefault(true)
            }
        }
        if (gone.isEmpty()) return
        synchronized(lock) { gone.forEach { order.remove(it) } }
        Log.i(TAG, "pruned ${gone.size} stale LRU entries")
    }

    private fun pickVictim(cache: Cache): String? {
        val ordered = synchronized(lock) { order.keys.toList() }
        ordered.firstOrNull { !isProtected(it) && cache.getCachedBytes(it, 0, Long.MAX_VALUE) > 0 }
            ?.let { return it }
        // Fallback for keys present before this evictor saw a callback (e.g. existing spans on
        // cold start): anything unprotected is fair game, oldest-in-index first.
        val known = runCatching { cache.keys.toList() }.getOrDefault(emptyList())
        val fallback = known.firstOrNull { !isProtected(it) && it !in ordered } ?: return null
        // Record it in the LRU map: otherwise every later pass rediscovers it through this O(n)
        // scan, and the map never learns about keys that only exist on disk.
        synchronized(lock) { order[fallback] = System.currentTimeMillis() }
        return fallback
    }
}
