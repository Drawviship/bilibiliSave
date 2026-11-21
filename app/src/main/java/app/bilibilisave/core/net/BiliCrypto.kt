package app.bilibilisave.core.net

import java.net.URLEncoder
import java.security.MessageDigest

/**
 * Pure helpers for the two signing schemes Bilibili uses.
 *
 * Kept side-effect free so they can be unit tested on the JVM without Android.
 */
object BiliCrypto {

    /**
     * `mixinKeyEncTab` from the public WBI reverse engineering notes: the concatenation of
     * `img_key + sub_key` is permuted by this table, then truncated to 32 chars.
     */
    private val MIXIN_KEY_ENC_TAB = intArrayOf(
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
        27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
        37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
        22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52,
    )

    fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5")
        val bytes = digest.digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return sb.toString()
    }

    private val HEX = "0123456789abcdef".toCharArray()

    /** Extracts `imgKey`/`subKey` from the two `wbi_img` URLs. */
    fun wbiKeysFromUrls(imgUrl: String, subUrl: String): Pair<String, String> =
        fileStem(imgUrl) to fileStem(subUrl)

    private fun fileStem(url: String): String {
        val path = url.substringBefore('?')
        val name = path.substringAfterLast('/')
        return name.substringBeforeLast('.')
    }

    fun mixinKey(imgKey: String, subKey: String): String {
        val raw = imgKey + subKey
        val sb = StringBuilder(MIXIN_KEY_ENC_TAB.size)
        for (idx in MIXIN_KEY_ENC_TAB) {
            if (idx in raw.indices) sb.append(raw[idx])
        }
        return sb.toString().take(32)
    }

    /**
     * RFC3986 percent-encoding. Bilibili additionally strips `!'()*` from values before
     * hashing, which is done by [sanitize] before this call.
     */
    fun rfc3986Encode(value: String): String = buildString(value.length) {
        for (b in value.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch in "-._~") {
                append(ch)
            } else {
                append('%')
                append(HEX[c ushr 4].uppercaseChar())
                append(HEX[c and 0x0F].uppercaseChar())
            }
        }
    }

    fun sanitize(value: String): String = value.filterNot { it in "!'()*" }

    /**
     * Builds the full signed query string (`params + wts + w_rid`).
     */
    fun signedQuery(params: Map<String, String>, mixinKey: String, wts: Long): String {
        val all = LinkedHashMap<String, String>(params.size + 1)
        all.putAll(params)
        all["wts"] = wts.toString()
        val query = all.entries
            .sortedBy { it.key }
            .joinToString("&") { (k, v) -> "$k=${rfc3986Encode(sanitize(v))}" }
        val wRid = md5Hex(query + mixinKey)
        return "$query&w_rid=$wRid"
    }

    /**
     * Legacy app signature: sorted params -> urlencoded query -> md5(query + appSecret).
     */
    fun appSign(params: Map<String, String>, appSecret: String): String {
        val sorted = params.entries.sortedBy { it.key }
        val query = sorted.joinToString("&") { (k, v) ->
            "$k=${URLEncoder.encode(v, "UTF-8")}"
        }
        return md5Hex(query + appSecret)
    }

    /** Builds the signed query for legacy app endpoints. */
    fun appSignedQuery(params: Map<String, String>, appKey: String, appSecret: String): String {
        val withKey = LinkedHashMap<String, String>(params.size + 1)
        withKey.putAll(params)
        withKey["appkey"] = appKey
        val sorted = withKey.entries.sortedBy { it.key }
        val query = sorted.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        return "$query&sign=${md5Hex(query + appSecret)}"
    }

    /**
     * HMAC-SHA256 in lowercase hex — used by the `bili_ticket` endpoint
     * (`hexsign = hmac(key="XgwSnGZ1p", "ts" + ts)`), the same thing the web front-end computes.
     */
    fun hmacSha256Hex(key: String, message: String): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val bytes = mac.doFinal(message.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return sb.toString()
    }
}
