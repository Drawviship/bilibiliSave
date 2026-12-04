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

    /**
     * Applies `Set-Cookie`.
     *
     * Deletion used to be ignored: `SESSDATA=; Max-Age=0` (logout, or the session being killed
     * server-side) was stored as an empty value, `has("SESSDATA")` stayed true, and every
     * request carried `SESSDATA=`. Now a tombstone removes the cookie instead of storing it.
     */
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val now = System.currentTimeMillis()
        var changed = false
        cookies.forEach { cookie ->
            if (isInternal(cookie.name)) return@forEach
            val deleted = cookie.value.isEmpty() || cookie.expiresAt <= now
            changed = if (deleted) {
                this.cookies.remove(cookie.name) != null || changed
            } else {
                this.cookies[cookie.name] = cookie.value
                true
            }
        }
        if (changed) persist()
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!isBilibiliHost(url.host)) return emptyList()
        val host = url.host
        return cookies.entries.mapNotNull { (name, value) ->
            // Internal bookkeeping (ticket expiry) and blank tombstones must never be sent.
            if (isInternal(name) || value.isBlank()) return@mapNotNull null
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

    private fun isInternal(name: String): Boolean = name in INTERNAL_KEYS

    operator fun get(name: String): String? = cookies[name]

    fun put(name: String, value: String) {
        if (value.isBlank()) {
            remove(name)
            return
        }
        cookies[name] = value
        persist()
    }

    fun putAll(values: Map<String, String>) {
        cookies.putAll(values.filterValues { it.isNotBlank() })
        persist()
    }

    fun remove(name: String) {
        if (cookies.remove(name) != null) persist()
    }

    // ---------------------------------------------------------------------------------------
    // App-internal metadata
    // ---------------------------------------------------------------------------------------

    /**
     * Stores app bookkeeping (e.g. the `bili_ticket` expiry) next to the jar.
     *
     * It shares the preferences file but lives under a separate prefix, so it can never leak
     * into [loadForRequest] / [cookieHeader] as a `Cookie` header.
     */
    fun putMeta(name: String, value: String) {
        prefs.edit().putString(META_PREFIX + name, value).apply()
    }

    fun getMeta(name: String): String? = prefs.getString(META_PREFIX + name, null)

    fun removeMeta(name: String) {
        prefs.edit().remove(META_PREFIX + name).apply()
    }

    /** Drops the session cookies but keeps the device identity (`buvid3` / `_uuid`). */
    fun clearSession() {
        SESSION_KEYS.forEach { cookies.remove(it) }
        removeMeta("bili_ticket_expires")
        persist()
    }

    fun has(name: String): Boolean = cookies.containsKey(name)

    /** Raw `k=v; k=v` header used by media3's data source (no CookieJar there). */
    fun cookieHeader(): String =
        cookies.entries
            .filter { (name, value) -> !isInternal(name) && value.isNotBlank() }
            .joinToString("; ") { "${it.key}=${it.value}" }

    fun snapshot(): Map<String, String> =
        cookies.filterKeys { !isInternal(it) }.let(::LinkedHashMap)

    fun clear() {
        cookies.clear()
        prefs.edit().remove(KEY_SERIALIZED).remove(META_PREFIX + "bili_ticket_expires").apply()
    }

    private companion object {
        const val KEY_SERIALIZED = "cookies_v1"
        const val META_PREFIX = "meta_"

        /** Stored in [cookies] by older builds, never a real cookie; never send it. */
        val INTERNAL_KEYS = setOf("bili_ticket_expires")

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
