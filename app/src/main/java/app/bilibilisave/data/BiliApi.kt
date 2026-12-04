package app.bilibilisave.data

import app.bilibilisave.core.model.AppFeedEnvelope
import app.bilibilisave.core.model.AppFeedPage
import app.bilibilisave.core.model.Comment
import app.bilibilisave.core.model.CommentFeed
import app.bilibilisave.core.model.CommentPageInfo
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.model.HistoryData
import app.bilibilisave.core.model.NavData
import app.bilibilisave.core.model.PlayInfo
import app.bilibilisave.core.model.QrGenerateData
import app.bilibilisave.core.model.QrPollData
import app.bilibilisave.core.model.SpaceArchiveData
import app.bilibilisave.core.model.SpaceStat
import app.bilibilisave.core.model.SpaceVideo
import app.bilibilisave.core.model.VideoDetail
import app.bilibilisave.core.net.ApiResponse
import app.bilibilisave.core.net.BiliApiException
import app.bilibilisave.core.net.BiliConstants
import app.bilibilisave.core.net.BiliCookieJar
import app.bilibilisave.core.net.BiliCrypto
import app.bilibilisave.core.net.BiliJson
import app.bilibilisave.core.net.WbiSigner
import app.bilibilisave.core.net.await
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Thin typed wrapper over the REST endpoints the app needs.
 *
 * The feed + playurl endpoints go through WBI signing; a handful of endpoints
 * (`finger/spi`) are unsigned.
 */
class BiliApi(
    private val client: OkHttpClient,
    private val wbi: WbiSigner,
    private val cookieJar: BiliCookieJar,
) {

    @Serializable
    private data class FingerData(
        @SerialName("b_3") val buvid3: String? = null,
        @SerialName("b_4") val buvid4: String? = null,
    )

    @Serializable
    private data class RcmdData(
        val item: List<FeedItem> = emptyList(),
    )

    @Serializable
    private data class TicketData(
        val ticket: String? = null,
        val created_at: Long = 0,
        val ttl: Long = 0,
    )

    /**
     * Best-effort "act like a coherent web client" setup.
     *
     * Everything here is what Bilibili's own front-end does: fetch `buvid3/4`, mint a stable
     * `_uuid`, and obtain a `bili_ticket`. It lowers the chance of tripping risk control, it is
     * not an attempt to defeat it — a real challenge still surfaces as an error to the user.
     */
    suspend fun ensureAuth() {
        ensureBuvid()
        ensureUuid()
        ensureTicket()
    }

    /** Fetches and stores `buvid3`/`buvid4` once per install. */
    suspend fun ensureBuvid() {
        if (cookieJar.has("buvid3")) return
        val request = Request.Builder()
            .url("${BiliConstants.API_HOST}/x/frontend/finger/spi")
            .get()
            .build()
        val body = client.newCall(request).await().use { response ->
            if (!response.isSuccessful) return
            response.body.string()
        }
        val parsed = runCatching {
            BiliJson.decodeFromString<ApiResponse<FingerData>>(body)
        }.getOrNull() ?: return
        val data = parsed.data ?: return
        val values = buildMap {
            data.buvid3?.takeIf { it.isNotBlank() }?.let { put("buvid3", it) }
            data.buvid4?.takeIf { it.isNotBlank() }?.let { put("buvid4", it) }
        }
        if (values.isNotEmpty()) cookieJar.putAll(values)
    }

    /** Stable `_uuid` cookie, same shape the web client keeps. Generated once per install. */
    private fun ensureUuid() {
        if (cookieJar.has("_uuid")) return
        val uuid = java.util.UUID.randomUUID().toString().uppercase()
        val suffix = (System.currentTimeMillis() % 100000).toString().padStart(5, '0')
        cookieJar.put("_uuid", "$uuid$suffix" + "infoc")
    }

    /**
     * Mints a `bili_ticket` (3-day token) which measurably reduces `-352` risk.
     * Requires a logged-in cookie (`bili_jct`); silently skipped otherwise.
     *
     * The guard used to be `if (has("bili_ticket")) return`, which never re-minted: three days
     * after login every request carried an expired ticket. Worse, the expiry was persisted as
     * the *cookie* `bili_ticket_expires`, so it was also sent in the Cookie header. The expiry
     * now lives in the jar's metadata, is checked, and is never serialized as a cookie.
     */
    private suspend fun ensureTicket() {
        val now = System.currentTimeMillis() / 1000
        // Migrate the legacy cookie-encoded expiry: it must not be sent as a header any more.
        val legacyExpiry = cookieJar[COOKIE_TICKET_EXPIRES]?.toLongOrNull()
        if (legacyExpiry != null) cookieJar.remove(COOKIE_TICKET_EXPIRES)
        val expiresAt = cookieJar.getMeta(COOKIE_TICKET_EXPIRES)?.toLongOrNull() ?: legacyExpiry
        val hasFreshTicket = cookieJar.has(COOKIE_TICKET) &&
            expiresAt != null &&
            expiresAt > now + TICKET_SKEW_SECONDS
        if (hasFreshTicket) return

        val csrf = cookieJar["bili_jct"]?.takeIf { it.isNotBlank() }
        if (csrf == null) {
            // Not logged in: an expired ticket is dead weight. Drop it so nothing sends it.
            cookieJar.remove(COOKIE_TICKET)
            return
        }
        val ts = System.currentTimeMillis() / 1000
        val hexsign = BiliCrypto.hmacSha256Hex(TICKET_HMAC_KEY, "ts$ts")
        val form = FormBody.Builder()
            .add("key_id", "ec02")
            .add("hexsign", hexsign)
            .add("context[ts]", ts.toString())
            .add("csrf", csrf)
            .build()
        val request = Request.Builder()
            .url("${BiliConstants.API_HOST}/bapis/bilibili.api.ticket.v1.Ticket/GenWebTicket")
            .post(form)
            .build()
        val body = runCatching {
            client.newCall(request).await().use { it.body.string() }
        }.getOrNull() ?: return
        val parsed = runCatching {
            BiliJson.decodeFromString<ApiResponse<TicketData>>(body)
        }.getOrNull() ?: return
        if (parsed.code != 0) return
        val data = parsed.data ?: return
        val ticket = data.ticket?.takeIf { it.isNotBlank() } ?: return
        cookieJar.put(COOKIE_TICKET, ticket)
        val ttl = data.ttl.takeIf { it > 0 } ?: DEFAULT_TICKET_TTL_SECONDS
        cookieJar.putMeta(COOKIE_TICKET_EXPIRES, (ts + ttl).toString())
    }

    /**
     * Runs one WBI-signed request, re-signing once if the server answers with risk control.
     *
     * Bilibili rotates the mixin key on its own schedule. Before this, a rotated key kept every
     * signed endpoint answering `-352` until the (previously six-hour) TTL expired, which looked
     * like the whole app had been blocked. One retry only: a genuine rate limit must surface to
     * the user, not turn into a retry storm.
     */
    private suspend fun <T> withFreshWbi(block: suspend () -> T): T = try {
        block()
    } catch (e: BiliApiException) {
        if (!e.isRiskControlled) throw e
        wbi.invalidate()
        block()
    }

    /**
     * Home recommendation feed. [freshIdx] acts as the page cursor: increment it for every
     * "load more" request so the server returns a fresh batch instead of repeats.
     */
    suspend fun recommendPc(freshIdx: Int, pageSize: Int = 12): List<FeedItem> = withFreshWbi {
        val params = mapOf(
            "web_location" to BiliConstants.WEB_LOCATION_RCMD,
            "feed_version" to "V8",
            "ps" to pageSize.toString(),
            "fresh_type" to "4",
            "fresh_idx" to freshIdx.toString(),
            "fresh_idx_1h" to freshIdx.toString(),
            "brush" to "0",
            "y_num" to "0",
            "last_y_num" to "0",
            "homepage_ver" to "1",
            "screen" to "1920-1080",
            "seo_info" to "",
        )
        val query = wbi.signQuery(params)
        val url = "${BiliConstants.API_HOST}/x/web-interface/wbi/index/top/feed/rcmd?$query"
        val parsed = get<ApiResponse<RcmdData>>(url)
        // Risk control answers with -352 and an empty body, *not* an error status. Treating that
        // as "no more videos" emptied the feed and made the prefetcher reset its cursor.
        if (parsed.code != 0) throw BiliApiException(parsed.code, parsed.message)
        parsed.data?.item.orEmpty().filter { it.isVideo }
    }

    /**
     * Resolves a DASH playback manifest.
     *
     * [qn] 127 asks for the best available; the server downgrades when the account is not
     * entitled. `fnval=4048` == DASH + HDR + 4K + Dolby audio + Dolby vision + 8K + AV1 flags.
     */
    suspend fun playUrl(videoKey: String, cid: Long, qn: Int = 127): PlayInfo = withFreshWbi {
        val params = buildMap {
            if (videoKey.startsWith("av")) {
                put("avid", videoKey.removePrefix("av"))
            } else {
                put("bvid", videoKey)
            }
            put("cid", cid.toString())
            put("qn", qn.toString())
            put("fnval", "4048")
            put("fnver", "0")
            put("fourk", "1")
            put("otype", "json")
        }
        val query = wbi.signQuery(params)
        val url = "${BiliConstants.API_HOST}/x/player/wbi/playurl?$query"
        val parsed = get<ApiResponse<PlayInfo>>(url)
        if (parsed.code != 0) {
            throw BiliApiException(parsed.code, parsed.message)
        }
        parsed.data ?: throw BiliApiException(-1, "playurl returned no data")
    }

    /**
     * Reports "not interested" to Bilibili itself (`POST /x/web-interface/feedback/dislike`),
     * the same call the PC web client makes. `reasonId=2` is "不想看此UP主", which is what
     * actually suppresses *similar* recommendations server-side.
     *
     * Best effort: a failure here must never undo the local block.
     */
    suspend fun feedbackDislike(
        aid: Long,
        mid: Long,
        trackId: String?,
        reasonId: Int = REASON_UPLOADER,
    ): Boolean {
        val csrf = cookieJar["bili_jct"] ?: return false
        if (aid <= 0) return false
        val form = FormBody.Builder()
            .add("app_id", "100")
            .add("platform", "5")
            .add("spmid", "333.1007.0.0")
            .add("from_spmid", "")
            .add("goto", "video")
            .add("id", aid.toString())
            .add("mid", if (mid > 0) mid.toString() else "0")
            .add("track_id", trackId.orEmpty())
            .add("feedback_page", "1")
            .add("reason_id", reasonId.toString())
            .add("csrf", csrf)
            .build()
        val request = Request.Builder()
            .url("${BiliConstants.API_HOST}/x/web-interface/feedback/dislike")
            .post(form)
            .build()
        return runCatching {
            val body = client.newCall(request).await().use { it.body.string() }
            BiliJson.decodeFromString<ApiResponse<kotlinx.serialization.json.JsonElement>>(body).code == 0
        }.getOrDefault(false)
    }

    // ---------------------------------------------------------------------------------------
    // QR-code login
    // ---------------------------------------------------------------------------------------

    /** Requests a fresh login QR code. Valid for ~180 seconds. */
    suspend fun qrGenerate(): QrGenerateData {
        val url = "${BiliConstants.PASSPORT_HOST}/x/passport-login/web/qrcode/generate"
        val parsed = get<ApiResponse<QrGenerateData>>(url)
        return parsed.data?.takeIf { it.qrcodeKey.isNotBlank() && it.url.isNotBlank() }
            ?: throw BiliApiException(
                parsed.code,
                parsed.message?.ifBlank { "二维码获取失败" } ?: "二维码获取失败",
            )
    }

    /**
     * Polls the QR login status. The caller loops on this until [QrPollData.code] is
     * [QrPollData.SUCCESS], [QrPollData.EXPIRED] or an error.
     *
     * Deliberately *not* WBI-signed: this is a plain passport endpoint (the browser calls it
     * with just `qrcode_key`), and adding `wts`/`w_rid` only introduces a second failure mode
     * (a failed mixin-key fetch) to a flow that must not break.
     */
    suspend fun qrPoll(qrcodeKey: String): QrPollData {
        val url = "${BiliConstants.PASSPORT_HOST}/x/passport-login/web/qrcode/poll" +
            "?qrcode_key=$qrcodeKey&source=main-fe-header"
        val parsed = get<ApiResponse<QrPollData>>(url)
        return parsed.data ?: QrPollData(
            code = if (parsed.code != 0) parsed.code else -1,
            message = parsed.message.orEmpty(),
        )
    }

    /**
     * Converts a successful poll response into session cookies.
     *
     * The `url` returned by the poll endpoint is the same one the browser is redirected to. Its
     * query string carries `SESSDATA` / `bili_jct` / `DedeUserID` / `sid`, and because its host
     * (`passport.biligame.com`) is not under `.bilibili.com`, `Set-Cookie` from that hop is
     * unusable to us — extracting the parameters is the only reliable path.
     *
     * @return true if a usable `SESSDATA` was found and stored.
     */
    /**
     * Extracts session cookies from the poll redirect URL, and drops the now-stale ticket.
     *
     * This is a *supplement*, not the primary path: the poll response itself also carries
     * `Set-Cookie`, which OkHttp's cookie jar stores automatically. Newer server versions return
     * a `crossDomain` URL that no longer repeats `SESSDATA` in its query string, so a `false`
     * here does not mean the login failed — [navInfo] is the authority.
     *
     * @return true if a usable `SESSDATA` was found in the URL and stored.
     */
    fun applyLoginCookies(url: String): Boolean {
        // The bili_ticket is bound to the session, so it must be re-minted after login.
        cookieJar.remove(COOKIE_TICKET)
        cookieJar.remove(COOKIE_TICKET_EXPIRES)
        cookieJar.removeMeta(COOKIE_TICKET_EXPIRES)
        val parsed = url.toHttpUrlOrNull() ?: return false
        val values = LOGIN_COOKIE_KEYS.mapNotNull { name ->
            parsed.queryParameter(name)?.takeIf { it.isNotBlank() }?.let { name to it }
        }.toMap()
        if (values["SESSDATA"].isNullOrBlank()) return false
        cookieJar.putAll(values)
        return true
    }

    /**
     * `/x/web-interface/nav` — authoritative login state + profile.
     *
     * Returns null on transport failure, but a *deserialization* failure is logged loudly: it is
     * indistinguishable from "not logged in" to the caller, and has silently broken login before.
     */
    suspend fun navInfo(): NavData? = navInfoChecked()?.second

    /**
     * `/x/web-interface/nav` with the envelope code preserved.
     *
     * [navInfo] hides the code because the profile is usually all the caller needs. Callers
     * that *act* on "not logged in" (dropping the session cookies) must only do so when the
     * server actually accepted the request (`code == 0`): a risk-control blip can answer with
     * `data.isLogin == false` too, and treating that as "the session died" would sign the user
     * out on a transient error.
     *
     * @return null on transport/decode failure; otherwise `code to data`.
     */
    suspend fun navInfoChecked(): Pair<Int, NavData?>? {
        val body = runCatching {
            rawGet("${BiliConstants.API_HOST}/x/web-interface/nav")
        }.onFailure { android.util.Log.w(NAV_TAG, "nav request failed", it) }.getOrNull()
            ?: return null
        return runCatching {
            val parsed = BiliJson.decodeFromString<ApiResponse<NavData>>(body)
            if (parsed.code != 0) {
                android.util.Log.w(NAV_TAG, "nav code=${parsed.code} msg=${parsed.message}")
            }
            parsed.code to parsed.data
        }.onFailure {
            android.util.Log.w(NAV_TAG, "nav parse failed: ${body.take(400)}", it)
        }.getOrNull()
    }

    /** Server-side logout (`SESSDATA` invalidation). Cookies are cleared regardless. */
    suspend fun logout(): Boolean {
        val csrf = cookieJar["bili_jct"] ?: return false
        val form = FormBody.Builder().add("biliCSRF", csrf).build()
        val request = Request.Builder()
            .url("${BiliConstants.PASSPORT_HOST}/login/exit/v2")
            .post(form)
            .build()
        return runCatching {
            val body = client.newCall(request).await().use { it.body.string() }
            BiliJson.decodeFromString<ApiResponse<kotlinx.serialization.json.JsonElement>>(body).code == 0
        }.getOrDefault(false)
    }

    // ---------------------------------------------------------------------------------------
    // Danmaku
    // ---------------------------------------------------------------------------------------

    /**
     * One 6-minute danmaku segment (`/x/v2/dm/wbi/web/seg.so`).
     *
     * Returns the raw protobuf bytes; decoding lives in [app.bilibilisave.core.model.DanmakuParser]
     * so the network layer stays serialization-free.
     */
    suspend fun danmakuSegment(cid: Long, avid: Long, segmentIndex: Int): ByteArray {
        val params = wbi.signQuery(
            mapOf(
                "type" to "1",
                "oid" to cid.toString(),
                "pid" to avid.toString(),
                "segment_index" to segmentIndex.toString(),
            ),
        )
        val url = "${BiliConstants.API_HOST}/x/v2/dm/wbi/web/seg.so?$params"
        return rawGetBytes(url)
    }

    // ---------------------------------------------------------------------------------------
    // Video detail + comments
    // ---------------------------------------------------------------------------------------

    /** `GET /x/web-interface/wbi/view` — title, description, publish time, stats, page list. */
    suspend fun videoDetail(videoKey: String): VideoDetail = withFreshWbi {
        val params = buildMap {
            if (videoKey.startsWith("av")) {
                put("aid", videoKey.removePrefix("av"))
            } else {
                put("bvid", videoKey)
            }
        }
        val query = wbi.signQuery(params)
        val parsed = get<ApiResponse<VideoDetail>>(
            "${BiliConstants.API_HOST}/x/web-interface/wbi/view?$query",
        )
        if (parsed.code != 0) {
            throw BiliApiException(parsed.code, parsed.message)
        }
        parsed.data ?: throw BiliApiException(-1, "view returned no data")
    }

    /**
     * Root-level comments (`/x/v2/reply`, the classic unsigned endpoint — it is the most
     * tolerant of the three comment APIs and needs no WBI signature).
     *
     * [sort] 0 = newest first, 2 = by popularity (what the app shows by default).
     */
    suspend fun comments(
        oid: Long,
        page: Int = 1,
        pageSize: Int = 20,
        sort: Int = COMMENT_SORT_HOT,
    ): CommentFeed {
        val url = buildString {
            append("${BiliConstants.API_HOST}/x/v2/reply")
            append("?type=1&oid=$oid&pn=$page&ps=$pageSize&sort=$sort")
        }
        val parsed = get<ApiResponse<CommentPageData>>(url)
        if (parsed.code != 0) {
            throw BiliApiException(parsed.code, parsed.message)
        }
        val data = parsed.data ?: return CommentFeed(page = page)
        val pinned = data.upper?.top
        val threads = data.replies
        // The pinned comment is a normal thread that the server also returns in `replies` in
        // some responses; de-duplicate so it does not show twice.
        val merged = if (pinned != null && threads.none { it.rpid == pinned.rpid }) {
            listOf(pinned) + threads
        } else {
            threads
        }
        return CommentFeed(
            comments = merged,
            total = data.page?.count ?: merged.size,
            page = page,
        )
    }

    /**
     * Replies inside one thread (`/x/v2/reply/reply`).
     *
     * [pageSize] defaults to 20 to match the rest of the app: the prefetcher always cached whole
     * 20-reply pages while the player's first open asked for the server default (10) and stored
     * that as page 1 — replies 11-20 then had no home and were missing forever.
     */
    suspend fun commentReplies(
        oid: Long,
        root: Long,
        page: Int = 1,
        pageSize: Int = 20,
    ): CommentFeed {
        val url = "${BiliConstants.API_HOST}/x/v2/reply/reply" +
            "?type=1&oid=$oid&root=$root&pn=$page&ps=$pageSize"
        val parsed = get<ApiResponse<CommentPageData>>(url)
        if (parsed.code != 0) {
            throw BiliApiException(parsed.code, parsed.message)
        }
        val data = parsed.data ?: return CommentFeed(page = page)
        return CommentFeed(
            comments = data.replies,
            total = data.page?.count ?: data.replies.size,
            page = page,
        )
    }

    /** An uploader's video list (`/x/space/wbi/arc/search`). */
    suspend fun spaceVideos(mid: Long, page: Int = 1, pageSize: Int = 25): List<SpaceVideo> =
        withFreshWbi {
            val params = mapOf(
                "mid" to mid.toString(),
                "ps" to pageSize.toString(),
                "pn" to page.toString(),
                "order" to "pubdate",
                "platform" to "web",
                "web_location" to "1550101",
            )
            val query = wbi.signQuery(params)
            val url = "${BiliConstants.API_HOST}/x/space/wbi/arc/search?$query"
            val parsed = get<ApiResponse<SpaceArchiveData>>(url)
            if (parsed.code != 0) {
                throw BiliApiException(parsed.code, parsed.message)
            }
            parsed.data?.list?.vlist.orEmpty()
        }

    /** Follower count for the space header. Best-effort: the list is useful without it. */
    suspend fun spaceStat(mid: Long): SpaceStat? = runCatching {
        get<ApiResponse<SpaceStat>>("${BiliConstants.API_HOST}/x/relation/stat?vmid=$mid").data
    }.getOrNull()

    /** One page of the account's watch history, newest first. */
    suspend fun remoteHistory(
        max: Long = 0,
        viewAt: Long = 0,
        pageSize: Int = 20,
    ): HistoryData = withFreshWbi {
        val params = mapOf(
            "max" to max.toString(),
            "view_at" to viewAt.toString(),
            "business" to "",
            "ps" to pageSize.toString(),
            "web_location" to "333.1387",
        )
        val query = wbi.signQuery(params)
        val parsed = get<ApiResponse<HistoryData>>(
            "${BiliConstants.API_HOST}/x/web-interface/history/cursor?$query",
        )
        if (parsed.code != 0) throw BiliApiException(parsed.code, parsed.message)
        parsed.data ?: HistoryData()
    }

    /**
     * Reports playback progress to Bilibili (`/x/click-interface/web/heartbeat`).
     *
     * This is what makes the video appear in the account's 历史记录 with the right resume point,
     * the same call the web player makes every ~15s. Best effort: never let a failed report
     * disturb playback.
     */
    suspend fun reportProgress(
        aid: Long,
        bvid: String?,
        cid: Long,
        playedSeconds: Long,
        startTsSeconds: Long,
    ): Boolean {
        val csrf = cookieJar["bili_jct"] ?: return false
        if (cid <= 0 || (aid <= 0 && bvid.isNullOrBlank())) return false
        val form = FormBody.Builder()
            .apply {
                if (aid > 0) add("aid", aid.toString())
                if (!bvid.isNullOrBlank()) add("bvid", bvid)
                add("cid", cid.toString())
                add("type", "3")
                add("sub_type", "0")
                add("play_type", "0")
                add("played_time", playedSeconds.coerceAtLeast(0).toString())
                add("realtime", playedSeconds.coerceAtLeast(0).toString())
                add("real_interrupt_count", "0")
                add("start_ts", startTsSeconds.toString())
                add("csrf", csrf)
            }
            .build()
        val request = Request.Builder()
            .url("${BiliConstants.API_HOST}/x/click-interface/web/heartbeat")
            .post(form)
            .build()
        return runCatching {
            val body = client.newCall(request).await().use { it.body.string() }
            BiliJson.decodeFromString<ApiResponse<kotlinx.serialization.json.JsonElement>>(body).code == 0
        }.onFailure {
            android.util.Log.w("BiliHistory", "heartbeat failed", it)
        }.getOrDefault(false)
    }

    /** Downloads an avatar image (uploader faces are cached for offline viewing). */
    suspend fun downloadImage(url: String): ByteArray? = runCatching {
        rawGetBytes(url)
    }.getOrNull()

    @Serializable
    private data class CommentPageData(
        val page: CommentPageInfo? = null,
        val replies: List<Comment> = emptyList(),
        val upper: CommentUpper? = null,
    )

    @Serializable
    private data class CommentUpper(
        val top: Comment? = null,
    )

    /**
     * App-side recommendation feed (`app.bilibili.com/x/v2/feed/index`), signed with the legacy
     * appkey scheme.
     *
     * [idx] is an exclusive upper bound, not a page number: the server answers with the ten cards
     * directly below it (`idx-1` … `idx-10`), and `idx <= 0` means "the newest cards" (the first
     * card carries a timestamp-like idx). Verified against the live endpoint: `idx=0` returns
     * `…674 …665`, `idx=1` returns `0 … -9`, `idx=1796401665` returns `…664 …655`. Incrementing
     * the cursor by one therefore walks back into the *start* of the feed instead of forward.
     */
    suspend fun recommendApp(idx: Int): AppFeedPage {
        val params = LinkedHashMap<String, String>()
        params["appkey"] = BiliConstants.APP_KEY_ANDROID
        params["build"] = "8760000"
        params["mobi_app"] = "android"
        params["platform"] = "android"
        params["device"] = "android"
        params["idx"] = idx.toString()
        params["flush"] = "0"
        params["column"] = "2"
        params["pull"] = "0"
        params["ts"] = (System.currentTimeMillis() / 1000).toString()
        val query = BiliCrypto.appSignedQuery(
            params = params,
            appKey = BiliConstants.APP_KEY_ANDROID,
            appSecret = BiliConstants.APP_SECRET_ANDROID,
        )
        val url = "${BiliConstants.APP_HOST}/x/v2/feed/index?$query"
        val body = rawGet(url)
        val parsed = runCatching {
            BiliJson.decodeFromString<AppFeedEnvelope>(body)
        }.getOrNull() ?: throw BiliApiException(0, "推荐流响应解析失败")
        // Same trap as the web feed: -352 arrives as `code != 0` with an empty `data`. Returning
        // `emptyList()` silently cleared the feed and stopped the prefetcher from advancing.
        if (parsed.code != 0) throw BiliApiException(parsed.code, parsed.message)
        val cards = parsed.data?.items.orEmpty()
        // The cursor comes from the *last raw card* — filtering non-video cards first would skip
        // the ads/banners that still occupy a slot, and the next page would overlap this one.
        val next = cards.lastOrNull { it.idx != null }
            ?.idx
            ?.coerceIn(0L, Int.MAX_VALUE.toLong())
            ?.toInt()
        return AppFeedPage(
            items = cards.filter { it.isVideo }.mapNotNull { it.toFeedItem() },
            nextIdx = next,
        )
    }

    private suspend inline fun <reified T> get(url: String): T {
        return BiliJson.decodeFromString<T>(rawGet(url))
    }

    private suspend fun rawGet(url: String): String {
        val request = Request.Builder().url(url).get().build()
        return client.newCall(request).await().use { response ->
            if (!response.isSuccessful) {
                throw BiliApiException(response.code, "http ${response.code}")
            }
            response.body.string()
        }
    }

    private suspend fun rawGetBytes(url: String): ByteArray {
        val request = Request.Builder().url(url).get().build()
        return client.newCall(request).await().use { response ->
            if (!response.isSuccessful) {
                throw BiliApiException(response.code, "http ${response.code}")
            }
            response.body.bytes()
        }
    }

    private companion object {
        const val TICKET_HMAC_KEY = "XgwSnGZ1p"

        /** `reason_id` values used by the PC web "not interested" dialog. */
        const val REASON_CONTENT = 1
        const val REASON_UPLOADER = 2

        const val COOKIE_TICKET = "bili_ticket"

        /**
         * Expiry, persisted in [BiliCookieJar]'s metadata — **never** as a cookie. It was once
         * stored as a cookie, which meant it was sent in the `Cookie` header on every request.
         */
        const val COOKIE_TICKET_EXPIRES = "bili_ticket_expires"

        /** Re-mint a little early instead of racing the exact expiry second. */
        const val TICKET_SKEW_SECONDS = 60L

        /** Fallback when the server omits `ttl` (the web client sees ~3 days). */
        const val DEFAULT_TICKET_TTL_SECONDS = 259200L

        const val NAV_TAG = "BiliNav"

        /** `sort` for `/x/v2/reply`: 0 = newest, 2 = hottest. */
        const val COMMENT_SORT_TIME = 0
        const val COMMENT_SORT_HOT = 2

        /** Session cookies carried as query parameters on the QR poll redirect URL. */
        val LOGIN_COOKIE_KEYS = listOf(
            "SESSDATA",
            "bili_jct",
            "DedeUserID",
            "DedeUserID__ckMd5",
            "sid",
            "buvid3",
            "b_nut",
        )
    }
}
