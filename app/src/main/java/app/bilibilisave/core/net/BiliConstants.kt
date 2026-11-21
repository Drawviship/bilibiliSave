package app.bilibilisave.core.net

/**
 * Central place for Bilibili endpoint/UA constants.
 *
 * Only endpoints that are needed by the app are listed here. Everything is plain
 * REST; no gRPC is used in the first iteration.
 */
object BiliConstants {
    const val API_HOST = "https://api.bilibili.com"
    const val APP_HOST = "https://app.bilibili.com"
    const val PASSPORT_HOST = "https://passport.bilibili.com"
    const val PASSPORT_APP_HOST = "https://passport.bilibili.com"

    const val REFERER = "https://www.bilibili.com/"
    const val ORIGIN = "https://www.bilibili.com"

    /** Desktop UA: required by most web endpoints and by the CDN. */
    const val UA_WEB =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    /** App UA: required by app.* endpoints (feed / story). */
    const val UA_APP =
        "Mozilla/5.0 BiliDroid/8.76.0 (bbcallen@gmail.com) os/android model/Mi10Pro " +
            "osVer/13 sdk/33 network/wifi"

    /** Android app key/secret pair used by the legacy app-sign endpoints. */
    const val APP_KEY_ANDROID = "1d8b6e7d45233436"
    const val APP_SECRET_ANDROID = "560c52ccd288fed045859ed18bffd973"

    const val WEB_LOCATION_RCMD = "1430650"
}
