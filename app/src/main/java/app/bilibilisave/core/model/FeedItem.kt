package app.bilibilisave.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/**
 * One card in the home recommendation feed.
 *
 * The feed endpoint is a mixed bag: values such as [duration] come back either as seconds or
 * as `"MM:SS"` depending on the card type, hence the flexible serializers below.
 */
@Serializable
data class FeedItem(
    val id: Long = 0,
    val bvid: String? = null,
    val cid: Long = 0,
    val goto: String? = null,
    val uri: String? = null,
    val pic: String? = null,
    val title: String? = null,
    @Serializable(with = FlexibleLongSerializer::class)
    val duration: Long = 0,
    val pubdate: Long = 0,
    val owner: Owner? = null,
    val stat: Stat? = null,
    @SerialName("rcmd_reason") val rcmdReason: RcmdReason? = null,
    @SerialName("track_id") val trackId: String? = null,
) {
    @Transient
    val cover: String? = pic?.let(::normalizeImageUrl)

    /**
     * Stable identity across both feed sources. The App feed has no `bvid`, only `aid`, so every
     * cache/history/dislike key is built from this instead of `bvid`.
     */
    val videoKey: String get() = bvid?.takeIf { it.isNotBlank() } ?: "av$id"

    /**
     * Whether this card can be opened by the player.
     *
     * `goto` is the card's type: `av` (an archive, what we want), `live` (a live room — its `id`
     * is a *room id*, not an aid), `bangumi`, `article`, `cheese`, … The old check was
     * "has a bvid or a positive id", which is true for a live card too, so live rooms leaked into
     * the feed and the prefetch queue: tapping one failed with 缺少 cid, and prefetching one burned
     * request budget and quota on a stream that can never be cached.
     *
     * A blank `goto` still counts as a video: the App feed does not send the field, and rejecting
     * it there would empty the list.
     */
    val isVideo: Boolean
        get() {
            val kind = goto?.lowercase()
            if (kind != null && kind in NON_VIDEO_GOTO) return false
            return !bvid.isNullOrBlank() || id > 0
        }

    val durationSeconds: Long get() = duration

    private companion object {
        /** `goto` values that are not playable archives. */
        val NON_VIDEO_GOTO = setOf(
            "live",
            "bangumi",
            "pgc",
            "article",
            "cheese",
            "ogv",
            "special",
            "activity",
        )
    }
}

@Serializable
data class Owner(
    val mid: Long = 0,
    val name: String? = null,
    val face: String? = null,
)

/**
 * Engagement counters for one video.
 *
 * `coin` and `favorite` were added for the player's action bar: without them 投币/收藏 could only
 * show a state ("已收藏"), which reads as a status rather than a count and made those two buttons
 * look different from 点赞. The web `view` endpoint sends both; the feed cards simply ignore them.
 */
@Serializable
data class Stat(
    val view: Long = 0,
    val like: Long = 0,
    val danmaku: Long = 0,
    val reply: Long = 0,
    /** Coins given by everyone. */
    val coin: Long = 0,
    /** Times added to a favorite folder. */
    val favorite: Long = 0,
    /** Times shared (`share` on the web response). */
    val share: Long = 0,
)

@Serializable
data class RcmdReason(
    @SerialName("reason_type") val reasonType: Int = 0,
    val content: String? = null,
)

/** Handles both `123` and `"12:34"` for a field typed as seconds. */
object FlexibleLongSerializer : kotlinx.serialization.KSerializer<Long> {
    override val descriptor = kotlinx.serialization.descriptors.PrimitiveSerialDescriptor(
        "FlexibleLong",
        kotlinx.serialization.descriptors.PrimitiveKind.LONG,
    )

    override fun deserialize(decoder: kotlinx.serialization.encoding.Decoder): Long {
        val input = decoder as? kotlinx.serialization.json.JsonDecoder
            ?: return decoder.decodeLong()
        val element = input.decodeJsonElement()
        val primitive = element as? kotlinx.serialization.json.JsonPrimitive
            ?: return 0
        return primitive.content.toLongOrNull() ?: parseClock(primitive.content)
    }

    override fun serialize(encoder: kotlinx.serialization.encoding.Encoder, value: Long) {
        encoder.encodeLong(value)
    }

    private fun parseClock(raw: String): Long {
        val parts = raw.split(':')
        return when (parts.size) {
            1 -> parts[0].toLongOrNull() ?: 0
            2 -> (parts[0].toLongOrNull() ?: 0) * 60 + (parts[1].toLongOrNull() ?: 0)
            3 -> (parts[0].toLongOrNull() ?: 0) * 3600 +
                (parts[1].toLongOrNull() ?: 0) * 60 +
                (parts[2].toLongOrNull() ?: 0)
            else -> 0
        }
    }
}

/** Bilibili serves `//i0.hdslb.com/...`; Compose/Coil need an explicit scheme. */
fun normalizeImageUrl(url: String): String = when {
    url.startsWith("//") -> "https:$url"
    url.startsWith("http://") -> url.replaceFirst("http://", "https://")
    else -> url
}

fun formatDuration(seconds: Long): String {
    if (seconds <= 0) return ""
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

fun formatCount(count: Long): String = when {
    count >= 100_000_000 -> "%.1f亿".format(count / 100_000_000.0)
    count >= 10_000 -> "%.1f万".format(count / 10_000.0)
    else -> count.toString()
}
