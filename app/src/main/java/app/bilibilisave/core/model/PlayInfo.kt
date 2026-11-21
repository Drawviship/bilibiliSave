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
}

@Serializable
data class Durl(
    val order: Int = 0,
    val length: Long = 0,
    val size: Long = 0,
    val url: String = "",
    @SerialName("backup_url") val backupUrl: List<String> = emptyList(),
)
