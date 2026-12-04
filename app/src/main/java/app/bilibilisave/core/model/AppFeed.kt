package app.bilibilisave.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * App-side recommendation card (`app.bilibili.com/x/v2/feed/index`).
 *
 * The shape is very different from the web feed: `bvid` is absent, `cid` is buried inside the
 * `uri` deep-link, and `aid`/uploader live under `args`. Everything is normalised into
 * [FeedItem] before it reaches the rest of the app.
 */
@Serializable
data class AppFeedEnvelope(
    val code: Int = 0,
    val message: String? = null,
    val data: AppFeedData? = null,
)

@Serializable
data class AppFeedData(
    val items: List<AppCard> = emptyList(),
)

/**
 * One page of the app feed plus the cursor for the next one.
 *
 * `idx` is not a page number. The server treats it as an *exclusive upper bound* and answers with
 * the ten cards just below it (`idx-1` … `idx-10`); `idx <= 0` means "the newest cards". So the
 * next request has to send the last card's own `idx` — sending `idx + 1` re-requests a window that
 * starts at the beginning of the feed.
 */
@Serializable
data class AppFeedPage(
    val items: List<FeedItem> = emptyList(),
    /** `null` when the page carried no `idx` at all; the caller then keeps its cursor. */
    val nextIdx: Int? = null,
)

@Serializable
data class AppCard(
    @SerialName("card_type") val cardType: String? = null,
    @SerialName("card_goto") val cardGoto: String? = null,
    val goto: String? = null,
    val cover: String? = null,
    val title: String? = null,
    val uri: String? = null,
    val param: String? = null,
    val args: AppCardArgs? = null,
    @Serializable(with = FlexibleLongSerializer::class)
    val duration: Long = 0,
    /** The card's position in the feed; the cursor of the next page is the last card's value. */
    val idx: Long? = null,
) {
    val isVideo: Boolean get() = cardGoto == "av" || goto == "av"

    fun toFeedItem(): FeedItem? {
        val a = args ?: return null
        if (a.aid <= 0) return null
        val cid = CID_PATTERN.find(uri.orEmpty())?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
        return FeedItem(
            id = a.aid,
            bvid = null,
            cid = cid,
            goto = cardGoto ?: goto,
            pic = cover,
            title = title,
            duration = duration,
            owner = Owner(mid = a.upId, name = a.upName),
        )
    }

    private companion object {
        val CID_PATTERN = Regex("""[?&]cid=(\d+)""")
    }
}

@Serializable
data class AppCardArgs(
    val aid: Long = 0,
    @SerialName("up_id") val upId: Long = 0,
    @SerialName("up_name") val upName: String? = null,
    val tid: Long = 0,
    val tname: String? = null,
)
