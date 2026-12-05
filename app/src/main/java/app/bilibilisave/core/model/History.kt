package app.bilibilisave.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `/x/web-interface/history/cursor` — the account's watch history.
 *
 * `progress` is `-1` when the video was watched to the end, otherwise the resume point in
 * seconds. Pagination is a cursor (`max` + `view_at`), not a page number.
 */
@Serializable
data class HistoryData(
    val cursor: HistoryCursor? = null,
    val list: List<HistoryItem> = emptyList(),
)

@Serializable
data class HistoryCursor(
    val max: Long = 0,
    @SerialName("view_at") val viewAt: Long = 0,
)

@Serializable
data class HistoryItem(
    val title: String = "",
    val cover: String = "",
    val duration: Long = 0,
    /** Seconds watched; `-1` means finished. */
    val progress: Long = -1,
    @SerialName("view_at") val viewAt: Long = 0,
    @SerialName("author_name") val authorName: String = "",
    @SerialName("author_mid") val authorMid: Long = 0,
    /**
     * What kind of row this is: `archive` (a normal video), `live` (a live room), `pgc` (a
     * bangumi episode), `article`, `cheese`, … Only `archive` rows have an aid/bvid and can be
     * opened by the player. Before this field existed, `ignoreUnknownKeys` dropped it and every
     * row — a live room, a bangumi episode — was handed to the player as if its `oid` were an
     * archive aid, which either failed with 稿件不存在 or opened an unrelated video whose aid
     * happened to equal that number.
     */
    val business: String = "",
    val history: HistoryRef? = null,
) {
    /** Whether this row points at a video the player can actually resolve. */
    val playable: Boolean
        get() = business.isBlank() || business == "archive"

    /** Short label for rows the player cannot open, or null when the row is playable. */
    val unsupportedLabel: String?
        get() = when {
            playable -> null
            business == "live" -> "直播"
            business == "pgc" -> "番剧"
            business == "article" -> "专栏"
            business == "cheese" -> "课程"
            else -> "不支持"
        }

    val videoKey: String
        get() = history?.bvid?.takeIf { it.isNotBlank() }
            ?: history?.oid?.let { "av$it" }
            ?: ""

    val aid: Long get() = history?.oid ?: 0
    val bvid: String? get() = history?.bvid?.takeIf { it.isNotBlank() }
    val cid: Long get() = history?.cid ?: 0

    val coverUrl: String? get() = cover.takeIf { it.isNotBlank() }?.let(::normalizeImageUrl)

    /** 0..1, or 1 for a finished video. */
    val fraction: Float
        get() = when {
            progress < 0 -> 1f
            duration <= 0 -> 0f
            else -> (progress.toFloat() / duration).coerceIn(0f, 1f)
        }

    val progressSeconds: Long get() = progress.coerceAtLeast(0)
}

/** The `history` sub-object: which video archive this row points at. */
@Serializable
data class HistoryRef(
    val oid: Long = 0,
    val bvid: String = "",
    val cid: Long = 0,
    val page: Int = 0,
)