package app.bilibilisave.core.net

import android.content.SharedPreferences
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap

/**
 * Cookie jar for the two fixed Bilibili hosts.
 *
 * Bilibili issues long-lived cookies on `.bilibili.com`, and the app never talks to arbitrary
 * hosts, so a single flat `name -> value` map is enough. Full cookie attributes are not
 * persisted on purpose: the raw value is what the API and the CDN actually need.
 */
class BiliCookieJar(
    private val prefs: SharedPreferences,
) : CookieJar {

    private val cookies = ConcurrentHashMap<String, String>()

    init {
        restore()
    }

    private fun restore() {
        prefs.getString(KEY_SERIALIZED, null)?.let { raw ->
            raw.split('\n').forEach { line ->
                val idx = line.indexOf('\t')
                if (idx > 0 && idx < line.length - 1) {
                    cookies[line.substring(0, idx)] = line.substring(idx + 1)
                }
            }
        }
    }

    private fun persist() {
        val raw = cookies.entries.joinToString("\n") { "${it.key}\t${it.value}" }
        prefs.edit().putString(KEY_SERIALIZED, raw).apply()
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        cookies.forEach { this.cookies[it.name] = it.value }
        persist()
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!isBilibiliHost(url.host)) return emptyList()
        val host = url.host
        return cookies.map { (name, value) ->
            Cookie.Builder()
                .name(name)
                .value(value)
                .domain(host)
                .path("/")
                .build()
        }
    }

    private fun isBilibiliHost(host: String): Boolean =
        host == "bilibili.com" || host.endsWith(".bilibili.com") || host.endsWith(".hdslb.com")

    operator fun get(name: String): String? = cookies[name]

    fun put(name: String, value: String) {
        cookies[name] = value
        persist()
    }

    fun putAll(values: Map<String, String>) {
        cookies.putAll(values)
        persist()
    }

    fun remove(name: String) {
        if (cookies.remove(name) != null) persist()
    }

    /** Drops the session cookies but keeps the device identity (`buvid3` / `_uuid`). */
    fun clearSession() {
        SESSION_KEYS.forEach { cookies.remove(it) }
        persist()
    }

    fun has(name: String): Boolean = cookies.containsKey(name)

    /** Raw `k=v; k=v` header used by media3's data source (no CookieJar there). */
    fun cookieHeader(): String =
        cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }

    fun snapshot(): Map<String, String> = LinkedHashMap(cookies)

    fun clear() {
        cookies.clear()
        prefs.edit().remove(KEY_SERIALIZED).apply()
    }

    private companion object {
        const val KEY_SERIALIZED = "cookies_v1"

        /** Cookies that only exist because someone logged in. */
        val SESSION_KEYS = listOf(
            "SESSDATA",
            "bili_jct",
            "DedeUserID",
            "DedeUserID__ckMd5",
            "sid",
            "bili_ticket",
            "bili_ticket_expires",
        )
    }
}
