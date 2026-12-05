package app.bilibilisave.media.cache

import android.content.Context
import android.util.Log
import app.bilibilisave.core.net.BiliJson
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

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
    /**
     * Exact byte length of each track as reported by the CDN probe.
     *
     * Without them "is this cached?" could only ask "are there *any* bytes under this key", which
     * is true for a half-written track too: a download killed mid-flight, a span the evictor
     * removed from the middle, or a copy interrupted by a crash all left a row that claimed to be
     * playable and then failed at `prepare()`. `0` means "unknown" (rows written before these
     * fields existed) and falls back to the old, weaker check.
     */
    val videoLength: Long = 0,
    val audioLength: Long = 0,
    val savedAt: Long = 0,
    /**
     * Last time this video was observed in the recommendation feed (or played).
     *
     * The cache exists to serve the *current* feed: a video that slid off the feed is very
     * unlikely to be opened from there again, so its value decays with time since [lastSeenAt]
     * rather than with its download age.
     */
    val lastSeenAt: Long = 0,
    /** Consecutive feed refreshes in which this video did not appear. */
    val missStreak: Int = 0,
    /**
     * Version of the persisted layout this row was written with.
     *
     * Every field above has a default, so adding one is *usually* backward compatible — but
     * "usually" was the whole problem: a change that alters the meaning of an existing field (the
     * `lastSeenAt` case, where `0` had to be reinterpreted as "never seen" rather than "very
     * stale") can only be handled by guessing. With a version tag the migration in
     * [CachedMetaStore.init] can branch on the number instead. Rows written before this field
     * existed decode as `0`, which is exactly the pre-versioning layout.
     */
    val schemaVersion: Int = 0,
)

/**
 * Durable index of cached videos.
 *
 * Stored as one JSON file (`files/cached_meta.json`) instead of a `SharedPreferences` string:
 * the index is written on every prefetch finish and comment backfill, and a multi-hundred-entry
 * blob in prefs was rewritten in full and applied asynchronously with no ordering guarantee
 * against process death. Writes here go through a single writer thread and land atomically
 * (`tmp` + rename), so a crash can never leave a truncated index.
 */
object CachedMetaStore {

    /**
     * Layout version written into new rows.
     *
     * Bump this whenever the *meaning* of a persisted field changes, not merely when one is added
     * (added fields have defaults and old rows decode fine). The migration below branches on it,
     * so a future change can rewrite old rows instead of guessing what a default meant. See
     * `docs/VERSIONING.md` §6.
     */
    const val CURRENT_SCHEMA = 1

    private const val FILE_NAME = "cached_meta.json"
    private const val CORRUPT_NAME = "cached_meta.corrupt.json"
    /**
     * Marker file recording that the index was lost while the byte cache survived.
     *
     * The in-memory [indexIncomplete] flag alone is not enough: `quarantine()` installs a fresh
     * empty index, so on the *next* launch the file is present, parses fine and holds zero rows —
     * indistinguishable from "the user really has nothing cached". Without this marker the guard
     * would protect the library for exactly one process and then delete it on the following start,
     * which is the same bug one launch later. The marker is written when the index is quarantined
     * and removed only by an explicit [allowOrphanSweep].
     */
    private const val LOST_MARKER = "cached_meta.lost"
    private const val LEGACY_PREFS = "bili_cache_meta"
    private const val LEGACY_KEY = "cached_meta_v1"
    private const val TAG = "CachedMetaStore"

    @Volatile
    private var file: File? = null

    /**
     * True when the persisted index existed but could not be parsed.
     *
     * In that state the in-memory map is empty while the disk cache still holds gigabytes. Any
     * garbage collection that trusts this empty map would wipe every cached video, so callers
     * must treat the index as unknown rather than as "no entries".
     */
    @Volatile
    var loadFailed: Boolean = false
        private set

    /**
     * True when the index file existed when [init] ran.
     *
     * A *missing* index next to a full byte cache is much more likely to be a lost file than
     * "nothing is cached". [VodCache.reconcile] uses this to refuse the mass deletion that would
     * otherwise throw away the only copy of every offline video.
     */
    @Volatile
    var filePresent: Boolean = false
        private set

    /**
     * True when a previous index was lost and the one in memory is a fresh start.
     *
     * The bytes under [VodCache] are the only copy of the user's offline library, so an unreadable
     * index must never be treated as "nothing is referenced". [init] moves the broken file aside,
     * records that here, and starts a new index; [VodCache.reconcile] then skips the sweep of
     * unreferenced keys for the rest of this process.
     *
     * The bytes are not lost work even though their rows are gone: cache keys are stable
     * (`v_{bvid}_{cid}_{qn}`), so re-prefetching the same video reuses every byte already on disk
     * and only fills the gaps. Reclaiming them by deleting instead would be the one irreversible
     * option, which is exactly what this flag exists to prevent.
     */
    @Volatile
    var indexIncomplete: Boolean = false
        private set

    private val cache = ConcurrentHashMap<String, CachedMeta>()

    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "cached-meta-writer").apply { isDaemon = true }
    }
    private val writeScheduled = AtomicBoolean(false)

    /** Set by every mutation; cleared by the writer once its snapshot is on disk. */
    private val dirty = AtomicBoolean(false)

    @Synchronized
    fun init(context: Context) {
        if (file != null) return
        val target = File(context.filesDir, FILE_NAME)
        file = target
        filePresent = target.exists()
        // A previous process lost the index but kept the bytes. Honour that before looking at the
        // (now empty, now valid-looking) index file.
        indexIncomplete = File(context.filesDir, LOST_MARKER).exists()

        val raw = if (target.exists()) {
            runCatching { target.readText() }.getOrNull()
        } else {
            null
        }

        if (raw == null && target.exists()) {
            // Exists but unreadable (0 bytes after a crash, or a permission problem).
            loadFailed = true
            Log.w(TAG, "cached metadata file unreadable: ${target.absolutePath}")
            quarantine(target)
        } else if (raw != null) {
            val decoded = runCatching {
                BiliJson.decodeFromString<Map<String, CachedMeta>>(raw)
            }
            decoded.onFailure {
                loadFailed = true
                Log.w(TAG, "cached metadata is corrupt; keeping it aside", it)
                quarantine(target)
            }
            decoded.getOrNull()?.let { cache.putAll(it) }
        } else {
            migrateLegacy(context)
        }

        // Rows written before `lastSeenAt` existed must not look infinitely stale.
        Log.i(
            TAG,
            "index loaded: ${cache.size} entries (filePresent=$filePresent, " +
                "loadFailed=$loadFailed, indexIncomplete=$indexIncomplete)",
        )
        var migrated = false
        cache.replaceAll { _, meta ->
            var row = meta
            // Version migrations. Rows from before `schemaVersion` existed decode as 0, which is
            // the 0.7.x layout: `lastSeenAt` was added in 0.2.3 and every row that predates it
            // carries 0 there, so seed it from `savedAt` rather than treating it as "never seen"
            // (which the retention sweep would then keep forever).
            if (row.schemaVersion < CURRENT_SCHEMA) {
                if (row.lastSeenAt <= 0L && row.savedAt > 0L) {
                    row = row.copy(lastSeenAt = row.savedAt)
                }
                row = row.copy(schemaVersion = CURRENT_SCHEMA)
                migrated = true
            }
            row
        }
        if (migrated) {
            Log.i(TAG, "index migrated to schema $CURRENT_SCHEMA")
            persistNow()
        }
    }

    private fun migrateLegacy(context: Context) {
        val prefs = context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(LEGACY_KEY, null) ?: return
        val decoded = runCatching {
            BiliJson.decodeFromString<Map<String, CachedMeta>>(raw)
        }.getOrNull()
        if (decoded == null) {
            loadFailed = true
            // Same rule as a corrupt index file: the bytes on disk are still the user's cache.
            indexIncomplete = true
            Log.w(TAG, "legacy metadata is corrupt; refusing to garbage-collect")
            return
        }
        cache.putAll(decoded)
        persistNow()
        if (file?.exists() == true) {
            prefs.edit().remove(LEGACY_KEY).apply()
        }
    }

    /**
     * Renames an unreadable index so nothing overwrites it before the user can salvage it.
     *
     * The rename alone used to leave the cache without an index file. On the next launch
     * [init] then saw "no file" (not "corrupt file"), the in-memory map was empty, and
     * [VodCache.reconcile]'s missing-file guard refused to reclaim the orphaned bytes forever —
     * they were unreachable but still counted against the quota.
     *
     * The fix is *not* to install an empty index and let the next reconcile clean up: that traded
     * "unreachable bytes" for "deleted offline library". `filePresent = true` on an empty map made
     * the missing-file guard pass, so the very next [VodCache.reconcile] treated every cached
     * track as unreferenced and deleted all of it in one pass — the corrupt file was never read
     * back, so the user's whole cache vanished at the next app start.
     *
     * Now the flag that gates the sweep is [indexIncomplete], which says "we lost the index, the
     * bytes are still ours". A fresh empty index is still written (the old file is unreadable, so
     * there is nothing to preserve), but the sweep stays off until the user explicitly asks for it
     * ([allowOrphanSweep]) — and [LOST_MARKER] carries that state across process restarts, because
     * the freshly installed empty index would otherwise look perfectly healthy next launch.
     */
    private fun quarantine(target: File): Boolean {
        val moved = runCatching {
            val broken = File(target.parentFile, CORRUPT_NAME)
            target.renameTo(broken)
        }.getOrDefault(false)
        indexIncomplete = true
        markIndexLost(target)
        if (moved) {
            persistNow()
            Log.w(TAG, "corrupt index moved aside to $CORRUPT_NAME; keeping the byte cache intact")
        } else {
            // Could not even move it: the next write would overwrite the evidence, so treat the
            // index as unknown and leave the bytes alone. Refusing to persist keeps whatever is
            // on disk readable by hand.
            Log.w(TAG, "corrupt index could not be moved aside; not overwriting it")
        }
        return moved
    }

    /** Records "the index was lost, the bytes survived" so the next process does not sweep them. */
    private fun markIndexLost(target: File) {
        runCatching {
            File(target.parentFile, LOST_MARKER).writeText(System.currentTimeMillis().toString())
        }.onFailure { Log.w(TAG, "could not write the lost-index marker", it) }
    }

    /**
     * Allows the orphan sweep for the rest of this process and clears the persisted marker.
     *
     * Called only from an explicit user action (the cache screen's 清理 button): deleting bytes
     * that no index row references is exactly what the guard exists to prevent, so the user has to
     * be the one who says the bytes are expendable.
     */
    @Synchronized
    fun allowOrphanSweep() {
        if (!indexIncomplete) return
        indexIncomplete = false
        file?.parentFile?.let { dir ->
            runCatching { File(dir, LOST_MARKER).delete() }
        }
        Log.w(TAG, "orphan sweep re-enabled by explicit request")
    }

    fun save(meta: CachedMeta) {
        cache[meta.bvid] = meta
        scheduleWrite()
    }

    fun get(bvid: String): CachedMeta? = cache[bvid]

    /**
     * Rewrites one row, e.g. to bump [CachedMeta.lastSeenAt] when the feed still contains it.
     *
     * No-op when the row is gone, so a concurrent delete always wins.
     */
    fun touch(bvid: String, transform: (CachedMeta) -> CachedMeta) {
        val existing = cache[bvid] ?: return
        val updated = transform(existing)
        if (updated == existing) return
        cache[bvid] = updated
        scheduleWrite()
    }

    /** Backfills fields discovered after the initial save (currently the aid). */
    fun updateAid(bvid: String, aid: Long) {
        if (aid <= 0) return
        touch(bvid) { it.copy(aid = aid) }
    }

    fun all(): List<CachedMeta> = cache.values.sortedByDescending { it.savedAt }

    fun size(): Int = cache.size

    fun remove(bvid: String) {
        if (cache.remove(bvid) != null) scheduleWrite()
    }

    fun clear() {
        cache.clear()
        scheduleWrite()
    }

    fun totalBytes(): Long = VodCache.sizeBytes()

    /**
     * Coalesces bursts of mutations into one file write.
     *
     * The worker prefetches several videos per run and each finish saves a row; without
     * coalescing that is one full-file rewrite (hundreds of KB) per video, all serialized.
     *
     * Coalescing alone used to lose the last mutation: a save arriving while the writer was
     * already inside [persistNow] saw `writeScheduled == true` and returned, so the snapshot
     * being written never contained it. The dirty flag makes the writer loop until no mutation
     * has arrived during the previous write.
     */
    private fun scheduleWrite() {
        dirty.set(true)
        if (!writeScheduled.compareAndSet(false, true)) return
        writer.execute {
            try {
                while (dirty.compareAndSet(true, false)) {
                    persistNow()
                }
            } finally {
                writeScheduled.set(false)
                // A mutation can land between the last read of `dirty` and the flag reset
                // above; its CAS in `scheduleWrite` saw `true`, so re-arm the writer here.
                if (dirty.get()) scheduleWrite()
            }
        }
    }

    /**
     * Writes the current index, replacing the old file atomically.
     *
     * `tmp` + rename is only atomic if the bytes are actually on the platter before the rename:
     * without the `fd.sync()` below, a power cut right after `renameTo` can leave a target file
     * with the new name and a *truncated* body. That is not hypothetical — it decodes as corrupt
     * on the next launch, which is the path that used to wipe the cache.
     *
     * The old fallback (`target.writeText(raw)` when rename fails) is gone: it truncates the live
     * index in place, so an interruption during that write destroys both the old and the new copy.
     * A failed rename now leaves the previous index untouched, which is the correct outcome —
     * losing the newest rows is recoverable, losing the file is not.
     */
    private fun persistNow() {
        val target = file ?: return
        val raw = runCatching { BiliJson.encodeToString(cache.toMap()) }.getOrNull() ?: return
        val tmp = File(target.parentFile, "$FILE_NAME.tmp")
        runCatching {
            FileOutputStream(tmp).use { out ->
                out.write(raw.toByteArray(Charsets.UTF_8))
                out.flush()
                // Durability before visibility: the rename must not expose a body that the
                // filesystem has not committed yet.
                out.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                Log.w(TAG, "index rename failed; keeping the previous index")
                tmp.delete()
            }
        }.onFailure { Log.w(TAG, "failed to persist cached metadata", it) }
    }
}
