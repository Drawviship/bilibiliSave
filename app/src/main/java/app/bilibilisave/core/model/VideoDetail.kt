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
    /**
     * This account's own vote, as reported by the server: `0` none, `1` liked (`2` = disliked on
     * the web client). It is a bit flag, so "liked" is `action and 1`, not `action == 1`.
     *
     * Comes back as `0` when logged out, which is why the UI must not treat it as "known to be
     * not liked" and disable itself — the tap is what asks the server.
     */
    val action: Int = 0,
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
    /** Pictures attached to the comment (image comments), already URL-normalised. */
    val pictures: List<CommentPicture> get() = content?.pictures.orEmpty()
    val timeText: String get() = replyControl?.timeDesc.orEmpty()
    val level: Int get() = member?.levelInfo?.currentLevel ?: 0
    val isUpLiked: Boolean get() = upAction?.like == true
    /** True when *this* account already liked the comment. */
    val isLiked: Boolean get() = action and 1 != 0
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
    /**
     * Image comments. `/x/v2/reply` returns the picture list inside `content`, alongside the text;
     * a picture-only comment has an empty `message` (older payloads send the literal `[图片]`).
     *
     * Entries are plain URLs, so a cached comment page keeps the picture *references* — never the
     * bytes. The image itself is fetched when it is shown, not by the prefetcher.
     */
    val pictures: List<CommentPicture> = emptyList(),
)

/** One picture inside a comment (`content.pictures[]`). */
@Serializable
data class CommentPicture(
    @SerialName("img_src") val imgSrc: String = "",
    @SerialName("img_width") val width: Int = 0,
    @SerialName("img_height") val height: Int = 0,
) {
    /** Absolute https URL; null for an entry the server sent without a source. */
    val url: String?
        get() = imgSrc.takeIf { it.isNotBlank() }?.let(::normalizeImageUrl)

    /**
     * Display aspect ratio (width / height).
     *
     * Clamped because the reported size is untrusted: a 1×2000 panorama would otherwise be laid
     * out as a one-pixel column, and a 5000×10 strip as a full-width sliver. The thumbnails crop
     * (`ContentScale.Crop`), so clamping costs nothing visually.
     */
    val aspectRatio: Float
        get() = if (width > 0 && height > 0) {
            (width.toFloat() / height).coerceIn(0.5f, 2.5f)
        } else {
            4f / 3f
        }
}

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
