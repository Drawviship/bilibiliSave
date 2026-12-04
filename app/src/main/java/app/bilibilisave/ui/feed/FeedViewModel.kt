package app.bilibilisave.ui.feed

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.model.FeedSource
import app.bilibilisave.core.model.Owner
import app.bilibilisave.core.net.BiliApiException
import app.bilibilisave.core.net.NetworkMonitor
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.media.cache.CachedMeta
import app.bilibilisave.media.cache.CachedMetaStore
import app.bilibilisave.media.cache.DislikeStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class FeedUiState(
    val items: List<FeedItem> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val error: String? = null,
    val endReached: Boolean = false,
    val source: FeedSource = FeedSource.PC,
    /** True while the list being shown is the on-disk cache rather than the live feed. */
    val offlineMode: Boolean = false,
)

@OptIn(kotlinx.coroutines.FlowPreview::class)
class FeedViewModel : ViewModel() {

    private companion object {
        const val ONLINE_DEBOUNCE_MS = 3000L
    }

    private val api = ServiceLocator.api

    private val _state = MutableStateFlow(FeedUiState())
    val state: StateFlow<FeedUiState> = _state.asStateFlow()

    /** Web feed uses `fresh_idx`; the app feed uses an `idx` cursor. They advance separately. */
    private var pcCursor = 1
    private var appCursor = 1

    private var activeSource: FeedSource = ServiceLocator.settings.feedSource
    private var job: Job? = null

    init {
        refresh()
        // Both directions are handled here:
        //  - online -> offline: swap the live feed for the cached list immediately, instead of
        //    leaving a dead list of expired cover images on screen
        //  - offline -> online: reload, so the cached list is not a dead end
        viewModelScope.launch {
            // Debounce: connectivity can oscillate for a few seconds while a VPN renegotiates,
            // and every flip otherwise costs a full feed reload (visible as a flashing list).
            NetworkMonitor.online.debounce(ONLINE_DEBOUNCE_MS).collect { online ->
                if (!online) {
                    switchToOffline()
                } else if (_state.value.offlineMode) {
                    // Only recover when we were actually in offline mode. Keying this off
                    // `error != null` was self-triggering: switching to offline sets `error`,
                    // so every online blip re-ran a refresh.
                    refresh()
                }
            }
        }
    }

    /** Shows whatever is on disk, with no network request at all. */
    private fun switchToOffline() {
        if (_state.value.offlineMode) return
        val cached = CachedMetaStore.all().map { it.toFeedItem() }
        job?.cancel()
        _state.update {
            it.copy(
                items = cached,
                isLoading = false,
                isRefreshing = false,
                isLoadingMore = false,
                endReached = true,
                offlineMode = true,
                error = if (cached.isEmpty()) {
                    "当前离线，还没有缓存任何视频"
                } else {
                    "离线模式：显示已缓存的 ${cached.size} 条内容"
                },
            )
        }
    }

    /** Called when the feed tab becomes visible again, so a settings change takes effect. */
    fun refreshIfSourceChanged() {
        val current = ServiceLocator.settings.feedSource
        if (current == activeSource) return
        activeSource = current
        pcCursor = 1
        appCursor = 1
        _state.update { it.copy(items = emptyList(), source = current, endReached = false) }
        refresh()
    }

    fun refresh() {
        // Offline: don't start a request that will sit in the call timeout, just show the cache.
        if (!NetworkMonitor.online.value) {
            switchToOffline()
            return
        }
        job?.cancel()
        _state.update {
            it.copy(
                isRefreshing = it.items.isNotEmpty(),
                isLoading = it.items.isEmpty(),
                error = null,
                source = activeSource,
            )
        }
        if (activeSource == FeedSource.PC) pcCursor = 1 else appCursor = 1
        job = viewModelScope.launch {
            runCatching {
                api.ensureAuth()
                loadPage()
            }.onSuccess { items ->
                val visible = items.filterNot { DislikeStore.isBlocked(it.videoKey, it.owner?.mid) }
                // PC keeps a monotonically increasing cursor; app feed expects the last item's idx.
                advanceCursor(items, visible)
                _state.update {
                    it.copy(
                        items = visible,
                        isLoading = false,
                        isRefreshing = false,
                        error = null,
                        offlineMode = false,
                        endReached = visible.isEmpty(),
                    )
                }
                ServiceLocator.observeFeedPage(visible)
            }.onFailure { error ->
                val cached = CachedMetaStore.all().map { it.toFeedItem() }
                _state.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        items = if (cached.isNotEmpty()) cached else it.items,
                        error = if (cached.isNotEmpty()) {
                            "离线模式：显示已缓存的 ${cached.size} 条内容"
                        } else {
                            error.toUserMessage()
                        },
                        endReached = cached.isNotEmpty(),
                    )
                }
            }
        }
    }

    fun loadMore() {
        val current = _state.value
        if (current.isLoading || current.isLoadingMore || current.isRefreshing || current.endReached) return
        if (current.items.isEmpty()) return
        _state.update { it.copy(isLoadingMore = true, error = null) }
        viewModelScope.launch {
            runCatching { loadPage() }
                .onSuccess { page ->
                    val visible = page.filterNot { DislikeStore.isBlocked(it.videoKey, it.owner?.mid) }
                    advanceCursor(page, visible)
                    _state.update {
                        val merged = it.items + visible.filterNot { item ->
                            it.items.any { existing -> existing.videoKey == item.videoKey }
                        }
                        it.copy(
                            items = merged,
                            isLoadingMore = false,
                            endReached = visible.isEmpty(),
                        )
                    }
                    ServiceLocator.observeFeedPage(visible)
                }
                .onFailure { error ->
                    _state.update { it.copy(isLoadingMore = false, error = error.toUserMessage()) }
                }
        }
    }

    private suspend fun loadPage(): List<FeedItem> = when (activeSource) {
        FeedSource.PC -> api.recommendPc(pcCursor)
        FeedSource.APP -> api.recommendApp(appCursor)
    }

    private fun advanceCursor(raw: List<FeedItem>, visible: List<FeedItem>) {
        if (raw.isEmpty()) return
        when (activeSource) {
            FeedSource.PC -> pcCursor += 1
            FeedSource.APP -> appCursor += 1
        }
    }

    private fun Throwable.toUserMessage(): String = when {
        this is BiliApiException && isRiskControlled -> "请求被 B 站风控拦截（$code），稍后再试"
        this is BiliApiException && isLoginRequired -> "需要登录后使用"
        this is BiliApiException -> "接口错误 $code：${rawMessage ?: "未知"}"
        // Transport failures used to leak through as "connection closed" / "Failed to connect to
        // api.bilibili.com" — English, and meaningless to a user who just lost Wi-Fi.
        this is java.net.UnknownHostException -> "网络已断开，联网后会自动刷新"
        this is java.net.SocketException -> "网络连接被中断，联网后会自动刷新"
        this is java.net.SocketTimeoutException -> "网络超时，请稍后重试"
        this is java.io.InterruptedIOException -> "网络超时，请稍后重试"
        // Catch-all for transport errors. OkHttp surfaces most of them as a bare
        // `java.io.IOException("Connection closed")` rather than a typed SocketException, so the
        // branches above miss them and the raw English text used to reach the UI.
        this is java.io.IOException -> "网络连接失败，联网后会自动刷新"
        else -> message ?: "网络请求失败"
    }

    /**
     * "Not interested" with similar-content semantics: locally blocks the uploader, hides all of
     * their cards, and reports it to Bilibili so the server also stops recommending them.
     *
     * Reporting goes through the account-level `/x/web-interface/feedback/dislike`: the App feed
     * has no separate dislike endpoint (probed, all 404), and that endpoint does not care which
     * feed produced the item.
     */
    fun blockSimilar(item: FeedItem) {
        val mid = item.owner?.mid ?: 0L
        DislikeStore.blockVideo(item.videoKey)
        if (mid > 0) DislikeStore.blockUploader(mid)
        _state.update { state ->
            state.copy(items = state.items.filterNot { it.owner?.mid == mid })
        }
        viewModelScope.launch {
            runCatching { api.feedbackDislike(item.id, mid, item.trackId) }
        }
    }
}

/** Renders an on-disk cached entry as a feed card so the offline list looks the same. */
private fun CachedMeta.toFeedItem(): FeedItem = FeedItem(
    bvid = bvid,
    cid = cid,
    title = title,
    pic = cover,
    duration = duration,
    owner = upName?.let { Owner(name = it) },
)
