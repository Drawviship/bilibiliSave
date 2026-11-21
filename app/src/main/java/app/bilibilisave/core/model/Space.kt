package app.bilibilisave.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `/x/space/wbi/arc/search` — an uploader's video list.
 *
 * `length` comes back as `"12:34"`, so it is kept as a string and parsed only for display.
 */
@Serializable
data class SpaceArchiveData(
    val list: SpaceArchiveList? = null,
    val page: CommentPageInfo? = null,
)

@Serializable
data class SpaceArchiveList(
    val vlist: List<SpaceVideo> = emptyList(),
)

@Serializable
data class SpaceVideo(
    val aid: Long = 0,
    val bvid: String = "",
    val title: String = "",
    val pic: String = "",
    val description: String = "",
    val created: Long = 0,
    val length: String = "",
    val play: Long = 0,
    val comment: Long = 0,
) {
    val videoKey: String get() = bvid.takeIf { it.isNotBlank() } ?: "av$aid"
    val cover: String? get() = pic.takeIf { it.isNotBlank() }?.let(::normalizeImageUrl)
    val createdSeconds: Long get() = created
}

/** `/x/relation/stat` — follower count for the space header. */
@Serializable
data class SpaceStat(
    val mid: Long = 0,
    val following: Long = 0,
    val follower: Long = 0,
) {
    val followerCount: Long get() = follower
}

/** Header payload for the UP space screen; also what gets cached for offline viewing. */
@Serializable
data class SpaceProfile(
    val mid: Long = 0,
    val name: String = "",
    val face: String = "",
    val follower: Long = 0,
    val videos: List<SpaceVideo> = emptyList(),
    val savedAt: Long = 0,
) {
    val faceUrl: String? get() = face.takeIf { it.isNotBlank() }?.let(::normalizeImageUrl)
}
