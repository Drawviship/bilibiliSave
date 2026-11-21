package app.bilibilisave.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `GET /x/web-interface/wbi/view` — the video detail page payload.
 *
 * Only the fields the UI actually renders are modelled; the response carries a lot more
 * (staff, dimension, honor, bvid, copyright, …) and `ignoreUnknownKeys` drops the rest.
 */
@Serializable
data class VideoDetail(
    val aid: Long = 0,
    val bvid: String = "",
    val title: String = "",
    val desc: String = "",
    val pic: String = "",
    val pubdate: Long = 0,
    val duration: Long = 0,
    val owner: Owner? = null,
    val stat: Stat? = null,
    val pages: List<VideoPage> = emptyList(),
    /** Intrinsic pixel size — decides whether the player stage is portrait or landscape. */
    val dimension: Dimension? = null,
) {
    val coverUrl: String? get() = pic.takeIf { it.isNotBlank() }?.let(::normalizeImageUrl)
    val durationSeconds: Long get() = duration
}

@Serializable
data class Dimension(
    val width: Int = 0,
    val height: Int = 0,
    val rotate: Int = 0,
)

@Serializable
data class VideoPage(
    val cid: Long = 0,
    val page: Int = 0,
    val part: String = "",
    val duration: Long = 0,
)

/** `/x/v2/reply` page envelope. */
@Serializable
data class CommentPageInfo(
    val num: Int = 0,
    val size: Int = 0,
    val count: Int = 0,
)

/** One comment (thread root or a reply inside a thread). */
@Serializable
data class Comment(
    val rpid: Long = 0,
    val oid: Long = 0,
    val mid: Long = 0,
    val root: Long = 0,
    val parent: Long = 0,
    /** Total replies in this thread (0 for replies inside a thread). */
    val count: Int = 0,
    val like: Int = 0,
    /** Unix seconds. */
    val ctime: Long = 0,
    val member: CommentMember? = null,
    val content: CommentContent? = null,
    /** Inline preview of the first few replies of a thread. */
    val replies: List<Comment> = emptyList(),
    @SerialName("reply_control") val replyControl: ReplyControl? = null,
    @SerialName("up_action") val upAction: UpAction? = null,
) {
    val authorName: String get() = member?.uname.orEmpty()
    val authorAvatar: String? get() = member?.avatarUrl
    val message: String get() = content?.message.orEmpty()
    val timeText: String get() = replyControl?.timeDesc.orEmpty()
    val level: Int get() = member?.levelInfo?.currentLevel ?: 0
    val isUpLiked: Boolean get() = upAction?.like == true
    val threadEntryText: String get() = replyControl?.subReplyEntryText.orEmpty()
}

@Serializable
data class CommentMember(
    val mid: Long = 0,
    val uname: String = "",
    val avatar: String = "",
    @SerialName("level_info") val levelInfo: LevelInfo? = null,
) {
    val avatarUrl: String? get() = avatar.takeIf { it.isNotBlank() }?.let(::normalizeImageUrl)
}

@Serializable
data class CommentContent(
    val message: String = "",
)

@Serializable
data class ReplyControl(
    @SerialName("time_desc") val timeDesc: String = "",
    @SerialName("sub_reply_entry_text") val subReplyEntryText: String = "",
    @SerialName("location") val location: String = "",
)

@Serializable
data class UpAction(
    val like: Boolean = false,
    val reply: Boolean = false,
)

/** What a comment screen needs: the page of threads plus the server-reported total. */
data class CommentFeed(
    val comments: List<Comment> = emptyList(),
    val total: Int = 0,
    val page: Int = 1,
    val fromCache: Boolean = false,
)

/** Everything the "简介" tab shows, cached alongside the comments. */
@Serializable
data class VideoDetailBundle(
    val detail: VideoDetail? = null,
    val totalComments: Int = 0,
    val savedAt: Long = 0,
)
