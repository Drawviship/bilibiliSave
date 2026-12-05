package app.bilibilisave.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Favorites and watch-later models.
 *
 * These are the account's own lists, so every one of them is only reachable while logged in
 * (`-101` otherwise) — the screens show a login hint instead of an error in that case.
 */

/** One favorite folder from `/x/v3/fav/folder/created/list-all`. */
@Serializable
data class FavFolder(
    val id: Long = 0,
    val fid: Long = 0,
    val mid: Long = 0,
    val attr: Int = 0,
    val title: String = "",
    @SerialName("media_count") val mediaCount: Int = 0,
) {
    /** The folder the web client treats as default; the favorite dialog preselects it. */
    val isDefault: Boolean get() = attr == 0 && title == "默认收藏夹"
}

/** One video inside a favorite folder (`/x/v3/fav/resource/list`). */
@Serializable
data class FavMedia(
    val id: Long = 0,
    val type: Int = 0,
    val title: String = "",
    val cover: String? = null,
    @Serializable(with = FlexibleLongSerializer::class)
    val duration: Long = 0,
    val upper: Owner? = null,
    val bvid: String = "",
    @SerialName("fav_time") val favTime: Long = 0,
    @SerialName("pubtime") val pubTime: Long = 0,
    @SerialName("cnt_info") val counts: FavCounts? = null,
    val ugc: FavUgc? = null,
) {
    val videoKey: String get() = bvid.takeIf { it.isNotBlank() } ?: "av$id"
    val coverUrl: String? get() = cover?.takeIf { it.isNotBlank() }?.let(::normalizeImageUrl)

    /**
     * `ugc.first_cid` is the only cid the list endpoint exposes.
     *
     * It is absent for collections-with-multiple-parts and for OGV entries; those fall back to the
     * player's own lazy cid resolution (which costs one `view` request when opened).
     */
    val cid: Long get() = ugc?.firstCid ?: 0

    fun toFeedItem(): FeedItem = FeedItem(
        id = id,
        bvid = bvid.takeIf { it.isNotBlank() },
        cid = cid,
        title = title,
        pic = cover,
        duration = duration,
        pubdate = pubTime,
        owner = upper,
        stat = counts?.let { Stat(view = it.play, danmaku = it.danmaku) },
    )
}

@Serializable
data class FavCounts(
    val play: Long = 0,
    val danmaku: Long = 0,
    val collect: Long = 0,
)

@Serializable
data class FavUgc(
    @SerialName("first_cid") val firstCid: Long = 0,
)

/** One page of a favorite folder's contents. */
data class FavPage(
    val folderTitle: String = "",
    val medias: List<FavMedia> = emptyList(),
    val page: Int = 1,
    val hasMore: Boolean = false,
)

/** One entry of 稍后再看 (`/x/v2/history/toview`). */
@Serializable
data class ToViewItem(
    val aid: Long = 0,
    val bvid: String = "",
    val title: String = "",
    val pic: String? = null,
    /** Seconds watched so far; `-1` means "已看完". */
    val progress: Long = 0,
    @Serializable(with = FlexibleLongSerializer::class)
    val duration: Long = 0,
    @SerialName("add_at") val addAt: Long = 0,
    val pubdate: Long = 0,
    val owner: Owner? = null,
    val stat: Stat? = null,
) {
    val videoKey: String get() = bvid.takeIf { it.isNotBlank() } ?: "av$aid"
    val coverUrl: String? get() = pic?.takeIf { it.isNotBlank() }?.let(::normalizeImageUrl)

    fun toFeedItem(): FeedItem = FeedItem(
        id = aid,
        bvid = bvid.takeIf { it.isNotBlank() },
        title = title,
        pic = pic,
        duration = duration,
        pubdate = pubdate,
        owner = owner,
        stat = stat,
    )
}

data class ToViewPage(
    val items: List<ToViewItem> = emptyList(),
    val count: Int = 0,
    val page: Int = 1,
    val hasMore: Boolean = false,
)

/** One followed uploader (`/x/relation/followings`). */
@Serializable
data class FollowingUser(
    val mid: Long = 0,
    @SerialName("uname") val name: String = "",
    val face: String? = null,
    val sign: String = "",
    val attribute: Int = 0,
    val mtime: Long = 0,
) {
    val faceUrl: String? get() = face?.takeIf { it.isNotBlank() }?.let(::normalizeImageUrl)
}

data class FollowingPage(
    val users: List<FollowingUser> = emptyList(),
    val total: Int = 0,
    val page: Int = 1,
    val hasMore: Boolean = false,
)

/**
 * The viewer's own relation to one video (`/x/web-interface/archive/relation`).
 *
 * Used to paint the action bar's initial state; every field is best-effort because the endpoint
 * answers `-101` when logged out, in which case the bar shows plain counters and asks for login.
 */
@Serializable
data class ArchiveRelation(
    val like: Boolean = false,
    /** Number of coins already given (0, 1 or 2). */
    val coin: Int = 0,
    val favorite: Boolean = false,
    val attention: Boolean = false,
)
