package app.bilibilisave.core.net

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * WBI request signing.
 *
 * Flow: `GET /x/web-interface/nav` exposes two rotating image URLs; their file stems are
 * permuted into a 32-char `mixinKey` which is then used to MD5-sign the sorted query string.
 * Keys rotate daily, so the mixin key is cached for a few hours and refreshed on demand.
 */
class WbiSigner(
    private val client: OkHttpClient,
    private val baseUrl: String = BiliConstants.API_HOST,
) {

    @Serializable
    private data class NavEnvelope(
        val code: Int = 0,
        val data: NavData? = null,
    )

    @Serializable
    private data class NavData(
        @SerialName("wbi_img") val wbiImg: WbiImg? = null,
    )

    @Serializable
    private data class WbiImg(
        @SerialName("img_url") val imgUrl: String = "",
        @SerialName("sub_url") val subUrl: String = "",
    )

    private data class Cached(val mixinKey: String, val fetchedAtSeconds: Long)

    private val mutex = Mutex()

    @Volatile
    private var cached: Cached? = null

    /** Signs [params] and returns a ready-to-append query string (no leading `?`). */
    suspend fun signQuery(params: Map<String, String>): String {
        val mixin = mixinKey()
        return BiliCrypto.signedQuery(params, mixin, nowSeconds())
    }

    /** Returns the mixin key, refreshing it if it is missing or older than [TTL_SECONDS]. */
    suspend fun mixinKey(): String = mutex.withLock {
        val current = cached
        if (current != null && nowSeconds() - current.fetchedAtSeconds < TTL_SECONDS) {
            return current.mixinKey
        }
        val refreshed = fetchMixinKey()
        cached = Cached(refreshed, nowSeconds())
        refreshed
    }

    fun invalidate() {
        cached = null
    }

    private suspend fun fetchMixinKey(): String {
        val request = Request.Builder()
            .url("$baseUrl/x/web-interface/nav")
            .get()
            .build()
        val body = client.newCall(request).await().use { response ->
            if (!response.isSuccessful) {
                throw BiliApiException(response.code, "nav http ${response.code}")
            }
            response.body.string()
        }
        val nav = BiliJson.decodeFromString<NavEnvelope>(body)
        val img = nav.data?.wbiImg
        if (img == null || img.imgUrl.isBlank() || img.subUrl.isBlank()) {
            throw BiliApiException(nav.code, "nav did not return wbi_img")
        }
        val (imgKey, subKey) = BiliCrypto.wbiKeysFromUrls(img.imgUrl, img.subUrl)
        return BiliCrypto.mixinKey(imgKey, subKey)
    }

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000

    private companion object {
        /**
         * Bilibili rotates the `wbi_img`/`wbi_sub` keys on its own schedule (a day or less).
         * A long cache was pure downside: once the key rotated, every signed request answered
         * `-352` until the six-hour TTL expired. One hour keeps the extra `nav` request cheap
         * (only when signed calls are actually made) and, together with [invalidate] on a risk
         * response, keeps a rotated key from poisoning a whole session.
         */
        const val TTL_SECONDS = 3600L
    }
}
