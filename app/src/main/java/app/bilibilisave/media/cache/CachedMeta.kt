package app.bilibilisave.media.cache

import android.content.Context
import android.content.SharedPreferences
import app.bilibilisave.core.net.BiliJson
import kotlinx.serialization.Serializable

/**
 * Playback metadata for an already-cached video.
 *
 * The CDN URLs expire after ~120 minutes, but the *bytes* in [VodCache] do not. Persisting the
 * URLs (even stale ones) lets us build a `MediaItem` offline: `CacheDataSource` finds the
 * complete cached range and never touches the network, so an expired URL is harmless.
 */
@Serializable
data class CachedMeta(
    val bvid: String,
    val cid: Long,
    /**
     * Numeric aid, when known. Cache keys are `BV…` for web-feed videos and those carry no aid,
     * which used to make the comment tab report "缺少 aid" — comments are addressed by aid.
     */
    val aid: Long = 0,
    val title: String? = null,
    val cover: String? = null,
    val upName: String? = null,
    val duration: Long = 0,
    val videoUrl: String,
    val videoKey: String,
    val audioUrl: String? = null,
    val audioKey: String? = null,
    val qualityId: Int = 0,
    val height: Int = 0,
    val savedAt: Long = 0,
)

object CachedMetaStore {

    private const val KEY = "cached_meta_v1"

    @Volatile
    private var prefs: SharedPreferences? = null

    private val cache = java.util.concurrent.ConcurrentHashMap<String, CachedMeta>()

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.getSharedPreferences("bili_cache_meta", Context.MODE_PRIVATE)
        prefs = p
        p.getString(KEY, null)?.let { raw ->
            runCatching {
                BiliJson.decodeFromString<Map<String, CachedMeta>>(raw)
            }.getOrNull()?.let(cache::putAll)
        }
    }

    fun save(meta: CachedMeta) {
        cache[meta.bvid] = meta
        persist()
    }

    fun get(bvid: String): CachedMeta? = cache[bvid]

    /** Backfills fields discovered after the initial save (currently the aid). */
    fun updateAid(bvid: String, aid: Long) {
        val existing = cache[bvid] ?: return
        if (aid <= 0 || existing.aid == aid) return
        cache[bvid] = existing.copy(aid = aid)
        persist()
    }

    fun all(): List<CachedMeta> = cache.values.sortedByDescending { it.savedAt }

    fun remove(bvid: String) {
        cache.remove(bvid)
        persist()
    }

    fun clear() {
        cache.clear()
        prefs?.edit()?.remove(KEY)?.apply()
    }

    fun totalBytes(): Long = VodCache.sizeBytes()

    private fun persist() {
        val p = prefs ?: return
        val raw = runCatching { BiliJson.encodeToString(cache.toMap()) }.getOrNull() ?: return
        p.edit().putString(KEY, raw).apply()
    }
}
