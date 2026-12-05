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
 * Tallest quality first, AVC preferred (widest decoder support). Among tracks that are otherwise
 * equal, one whose `baseUrl` is already a regular CDN wins over a P2P one: P2P nodes are refused
 * on some networks, and the server usually lists a sibling track at the same quality served from
 * a normal CDN.
 */
fun pickDashVideo(info: PlayInfo): DashVideo? {
    val videos = info.dash?.video.orEmpty().filter { it.url.isNotBlank() }
    if (videos.isEmpty()) return null
    val tallestHeight = videos.maxOf { it.height }
    val tallest = videos.filter { it.height == tallestHeight }
    val candidates = tallest.filter { it.codecid == DASH_CODEC_AVC }.ifEmpty { tallest }
    return candidates.firstOrNull { it.preferredUrl == it.url } ?: candidates.first()
}

private const val DASH_CODEC_AVC = 7

/** Picks the audio track: Bilibili lists one per quality, and the highest id is the best one. */
fun pickDashAudio(info: PlayInfo): DashAudio? =
    info.dash?.audio.orEmpty().filter { it.url.isNotBlank() }.maxByOrNull { it.id }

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
