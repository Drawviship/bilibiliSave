package app.bilibilisave.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Web QR-code login.
 *
 * The flow is: [QrGenerateData] once, then poll [QrPollData] every ~2s until its `code` reaches
 * [QrPollData.SUCCESS]. On success the returned `url` carries the session cookies as query
 * parameters — that is how the browser gets them, because the redirect host
 * (`passport.biligame.com`) is outside `.bilibili.com` and therefore cannot set cookies for us.
 */
@Serializable
data class QrGenerateData(
    val url: String = "",
    @SerialName("qrcode_key") val qrcodeKey: String = "",
)

@Serializable
data class QrPollData(
    val url: String = "",
    @SerialName("refresh_token") val refreshToken: String = "",
    val timestamp: Long = 0,
    val code: Int = 0,
    val message: String = "",
) {
    companion object {
        const val SUCCESS = 0
        const val NOT_SCANNED = 86101
        const val SCANNED_NOT_CONFIRMED = 86090
        const val EXPIRED = 86038
    }
}

/** `/x/web-interface/nav` — the authoritative "am I logged in, and who am I" call. */
@Serializable
data class NavData(
    @SerialName("isLogin") val isLogin: Boolean = false,
    val mid: Long = 0,
    val uname: String = "",
    val face: String = "",
    @SerialName("level_info") val levelInfo: LevelInfo? = null,
    @SerialName("vipStatus") val vipStatus: Int = 0,
    /** B-coin balance — a *float* (`1097.6`). Typing it as Long breaks the whole response. */
    @SerialName("money") val money: Double = 0.0,
) {
    val level: Int get() = levelInfo?.currentLevel ?: 0
    val faceUrl: String? get() = face.takeIf { it.isNotBlank() }?.let(::normalizeImageUrl)
}

@Serializable
data class LevelInfo(
    @SerialName("current_level") val currentLevel: Int = 0,
    @SerialName("current_min") val currentMin: Long = 0,
    @SerialName("current_exp") val currentExp: Long = 0,
    /**
     * Deliberately a `String`: for Lv6 accounts Bilibili returns `"--"` here, and a numeric
     * field would make the whole `nav` response fail to deserialize (which then looks exactly
     * like "login did not work").
     */
    @SerialName("next_exp") val nextExp: String = "",
)

/** Locally persisted snapshot of the signed-in account. */
@Serializable
data class Account(
    val mid: Long = 0,
    val uname: String = "",
    val face: String = "",
    val level: Int = 0,
    val vip: Boolean = false,
    val loggedInAt: Long = 0,
) {
    val isLoggedIn: Boolean get() = mid > 0
    val faceUrl: String? get() = face.takeIf { it.isNotBlank() }?.let(::normalizeImageUrl)
}

/** UI state machine for the QR login screen. */
enum class QrLoginPhase {
    /** Fetching the QR code from the server. */
    LOADING,

    /** QR displayed, waiting for the user to scan. */
    WAITING,

    /** Scanned on the phone, waiting for "confirm" inside the Bilibili app. */
    SCANNED,

    /** Login done, cookies stored. */
    SUCCESS,

    /** QR expired (normally 180s) — needs a regenerate. */
    EXPIRED,

    /** Network / API error. */
    ERROR,
}
