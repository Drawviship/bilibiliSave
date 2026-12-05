package app.bilibilisave.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `GET /x/player/wbi/playurl` response with `fnval=4048` (DASH).
 *
 * Bilibili returns split audio/video streams; the player has to merge them. Both
 * `baseUrl` and `base_url` spellings are present in responses, so both are accepted.
 */
@Serializable
data class PlayInfo(
    val quality: Int = 0,
    val format: String? = null,
    val timelength: Long = 0,
    @SerialName("accept_quality") val acceptQuality: List<Int> = emptyList(),
    @SerialName("accept_description") val acceptDescription: List<String> = emptyList(),
    val dash: Dash? = null,
    val durl: List<Durl> = emptyList(),
)

@Serializable
data class Dash(
    val duration: Long = 0,
    val video: List<DashVideo> = emptyList(),
    val audio: List<DashAudio> = emptyList(),
)

@Serializable
data class DashVideo(
    val id: Int = 0,
    @SerialName("baseUrl") val baseUrlCamel: String = "",
    @SerialName("base_url") val baseUrlSnake: String = "",
    @SerialName("backupUrl") val backupUrlCamel: List<String> = emptyList(),
    @SerialName("backup_url") val backupUrlSnake: List<String> = emptyList(),
    val bandwidth: Long = 0,
    val codecid: Int = 0,
    val codecs: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    @SerialName("frame_rate") val frameRate: String = "",
) {
    val url: String get() = baseUrlCamel.ifBlank { baseUrlSnake }
    val backups: List<String> get() = backupUrlCamel.ifEmpty { backupUrlSnake }

    /** See [preferredCdnUrl]. */
    val preferredUrl: String get() = preferredCdnUrl(url, backups)
}

@Serializable
data class DashAudio(
    val id: Int = 0,
    @SerialName("baseUrl") val baseUrlCamel: String = "",
    @SerialName("base_url") val baseUrlSnake: String = "",
    @SerialName("backupUrl") val backupUrlCamel: List<String> = emptyList(),
    @SerialName("backup_url") val backupUrlSnake: List<String> = emptyList(),
    val bandwidth: Long = 0,
    val codecid: Int = 0,
    val codecs: String? = null,
) {
    val url: String get() = baseUrlCamel.ifBlank { baseUrlSnake }
    val backups: List<String> get() = backupUrlCamel.ifEmpty { backupUrlSnake }

    /** See [preferredCdnUrl]. */
    val preferredUrl: String get() = preferredCdnUrl(url, backups)
}

@Serializable
data class Durl(
    val order: Int = 0,
    val length: Long = 0,
    val size: Long = 0,
    val url: String = "",
    @SerialName("backup_url") val backupUrl: List<String> = emptyList(),
)

/**
 * Picks the playable DASH video track.
 *
 * Order of preference:
 *  1. the rendition the manifest says is playing (`info.quality`), so a quality switch actually
 *     switches instead of silently replaying the tallest track;
 *  2. the tallest height that [isPlayable] accepts;
 *  3. AVC over HEVC/AV1 at that height (widest decoder support);
 *  4. a regular CDN `baseUrl` over a P2P one — P2P nodes are refused on some networks.
 *
 * [isPlayable] exists because the manifest lists renditions the *account* may have but the
 * *device* cannot decode (Dolby Vision, 8K HEVC, AV1 on older chips). Selecting one of those made
 * ExoPlayer fail at decoder init and left the screen black, which is the "some videos never load"
 * report. Callers pass [app.bilibilisave.media.CodecSupport] here.
 */
fun pickDashVideo(
    info: PlayInfo,
    isPlayable: (DashVideo) -> Boolean = { true },
    requestedQuality: Int = 0,
): DashVideo? {
    val videos = info.dash?.video.orEmpty().filter { it.url.isNotBlank() }
    if (videos.isEmpty()) return null
    // The quality the caller asked for wins over the one the server echoed back: a switch to 480P
    // that the server answers with `quality` still describing the previous rendition used to keep
    // playing the tallest track, which looked exactly like "switching quality does nothing".
    val wanted = requestedQuality.takeIf { it > 0 && it != QN_BEST } ?: info.quality
    if (wanted > 0) {
        videos.firstOrNull { it.id == wanted && isPlayable(it) }?.let { return it }
    }
    val playable = videos.filter(isPlayable).ifEmpty { videos }
    // Falling back to the whole list is deliberate: an older codec classification must never make
    // a video unopenable. It only ever costs us the "best" choice, not playback itself.
    val tallestHeight = playable.maxOf { it.height }
    val tallest = playable.filter { it.height == tallestHeight }
    val candidates = tallest.filter { it.codecid == DASH_CODEC_AVC }.ifEmpty { tallest }
    return candidates.firstOrNull { it.preferredUrl == it.url } ?: candidates.first()
}

/** `qn=127` means "the best rendition this account may watch", not a specific track id. */
const val QN_BEST = 127

private const val DASH_CODEC_AVC = 7

/**
 * Picks the audio track: Bilibili lists one per quality, and the highest id is the best one —
 * *except* when that id is a Dolby/FLAC track this device cannot decode. Those are the highest ids
 * in some responses, so "take the max" preferentially selected the one that fails to open.
 */
fun pickDashAudio(
    info: PlayInfo,
    isPlayable: (DashAudio) -> Boolean = { true },
): DashAudio? {
    val audio = info.dash?.audio.orEmpty().filter { it.url.isNotBlank() }
    if (audio.isEmpty()) return null
    return audio.filter(isPlayable).ifEmpty { audio }.maxByOrNull { it.id }
}

/**
 * `.mcdn.bilivideo.` marks Bilibili's P2P CDN. Those nodes are unreachable on some networks
 * (the connect is refused, or it hangs for the full 15s timeout), which reads exactly like
 * "this video takes forever to load".
 */
private const val P2P_CDN_MARKER = ".mcdn.bilivideo."

/**
 * Picks the host to actually request.
 *
 * `playurl` returns several equivalent URLs per track (`baseUrl` + `backupUrl`), and the order it
 * gives them is not a reliability order: one request can put a P2P node
 * (`xy58x144x119x145xy.mcdn.bilivideo.cn:8082`) first, another a new edge host
 * (`*.edge.mountaintoys.cn:4483`) that also refuses connections on some networks. The classic
 * `*.bilivideo.com` CDN is tried first, other hosts second, and P2P last.
 */
private fun preferredCdnUrl(url: String, backups: List<String>): String =
    (listOf(url) + backups)
        .filter { it.isNotBlank() }
        .distinct()
        .minByOrNull { it.cdnRank() }
        ?: url

/** Lower rank = tried earlier; see [preferredCdnUrl]. */
private fun String.cdnRank(): Int = when {
    contains(P2P_CDN_MARKER) -> 2
    contains(".bilivideo.com") -> 0
    else -> 1
}
