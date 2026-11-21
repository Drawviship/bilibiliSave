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
