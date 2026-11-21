package app.bilibilisave.core.net

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Bilibili's standard envelope: `{"code":0,"message":"0","ttl":1,"data":...}`. */
@Serializable
data class ApiResponse<T>(
    val code: Int = 0,
    val message: String? = null,
    val ttl: Int? = null,
    val data: T? = null,
)

val BiliJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
    coerceInputValues = true
    explicitNulls = false
    encodeDefaults = true
}

/** Thrown for `code != 0` responses or transport failures, so callers have one type to catch. */
class BiliApiException(
    val code: Int,
    val rawMessage: String?,
    cause: Throwable? = null,
) : Exception("code=$code message=$rawMessage", cause) {

    /** `-352` means the request hit Bilibili's risk-control gauntlet. */
    val isRiskControlled: Boolean get() = code == -352 || code == -412

    val isLoginRequired: Boolean get() = code == -101
}
