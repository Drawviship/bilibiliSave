package app.bilibilisave.ui.feed

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.model.FeedSource
import app.bilibilisave.core.model.Owner
import app.bilibilisave.core.net.BiliApiException
import app.bilibilisave.core.net.NetworkMonitor
import app.bilibilisave.data.AccountStore
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.media.cache.CachedMeta
import app.bilibilisave.media.cache.CachedMetaStore
import app.bilibilisave.media.cache.DislikeStore
import kotlinx.coroutines.CancellationException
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
    /**
     * Bumped by [FeedViewModel.retryLoadMore]. The list only auto-triggers `loadMore()` from a
     * `LaunchedEffect` keyed on "scrolled to the bottom", and a failed page leaves that predicate
     * unchanged — so without a changing key the feed sat on the error row and never asked again.
     */
    val loadMoreAttempt: Int = 0,
)

@OptIn(kotlinx.coroutines.FlowPreview::class)
class FeedViewModel : ViewModel() {

    private companion object {
        const val ONLINE_DEBOUNCE_MS = 3000L
    }

    private val api = ServiceLocator.api

    private val _state = MutableStateFlow(FeedUiState())
    val state: StateFlow<FeedUiState> = _state.asStateFlow()

    /** Web feed uses `fresh_idx` (page, starts at 1); the app feed's `idx` starts at 0 = latest. */
    private var pcCursor = 1
    private var appCursor = 0

    private var activeSource: FeedSource = ServiceLocator.settings.feedSource
    private var job: Job? = null

    /**
     * Separate from [job]: `refresh()` cancelling [job] used to leave a `loadMore` in flight with
     * its own cursor, so both sides advanced the cursor and a whole page was skipped.
     */
    private var loadMoreJob: Job? = null

    /**
     * Bumped on every refresh. A response whose generation no longer matches is discarded, which
     * is what stops a slow `loadMore` from appending to a list that a newer refresh already
     * replaced.
     */
    private var generation = 0

    init {
        refresh()
        // Connectivity is no longer a refresh trigger:
        //  - going offline only swaps in the cached list when there is nothing on screen; a list
        //    the user is already browsing is kept as-is (replacing it reset the grid to the top
        //    when coming back from the player on the offline feed)
        //  - coming back online just clears the banner. Reloading here replaced the cached list
        //    with a fresh page — the other half of "offline feed returns to the top".
        // The user pulls to refresh when they actually want new recommendations.
        viewModelScope.launch {
            // Debounce: connectivity can oscillate for a few seconds while a VPN renegotiates,
            // and every flip otherwise costs a full feed reload (visible as a flashing list).
            NetworkMonitor.online.debounce(ONLINE_DEBOUNCE_MS).collect { online ->
                if (!online) {
                    if (_state.value.items.isEmpty()) switchToOffline()
                } else if (_state.value.offlineMode) {
                    if (_state.value.items.isEmpty()) {
                        _state.update { it.copy(offlineMode = false) }
                        refresh()
                    } else {
                        // Keep the cached list on screen; only the "离线模式" notice goes away.
                        _state.update { it.copy(offlineMode = false, error = null) }
                    }
                }
            }
        }
        // Signing in or out changes what the recommendation endpoint returns. The settings
        // screen had no channel back to this ViewModel: it bumped its own tick, the feed kept
        // showing the previous account's list until the tab was recreated.
        viewModelScope.launch {
            var lastMid = AccountStore.account.value.mid
            AccountStore.account.drop(1).collect { account ->
                if (account.mid == lastMid) return@collect
                lastMid = account.mid
                pcCursor = 1
                appCursor = 0
                _state.update { it.copy(items = emptyList(), endReached = false) }
                refresh()
            }
        }
    }

    /** Shows whatever is on disk, with no network request at all. */
    private fun switchToOffline() {
        if (_state.value.offlineMode) return
        val cached = CachedMetaStore.all().map { it.toFeedItem() }
        job?.cancel()
        loadMoreJob?.cancel()
        // The cached list replaces everything on screen; any page still in flight is stale.
        generation++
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
        appCursor = 0
        // Keep the old rows on screen while the new source loads: clearing them first showed a
        // full-screen spinner (and dropped the grid to the top) for a reload the user just
        // triggered from the settings page.
        _state.update { it.copy(source = current, endReached = false) }
        refresh()
    }

    fun refresh() {
        // Offline: don't start a request that will sit in the call timeout, just show the cache.
        // A manual pull still asks for a re-check: the async probe flips `online` when it really
        // works, and the collector above then reloads on its own.
        if (!NetworkMonitor.online.value) {
            NetworkMonitor.recheck()
            switchToOffline()
            return
        }
        job?.cancel()
        // A superseded loadMore must not append to the list this refresh is about to replace.
        loadMoreJob?.cancel()
        generation++
        val myGeneration = generation
        _state.update {
            it.copy(
                isRefreshing = it.items.isNotEmpty(),
                isLoading = it.items.isEmpty(),
                isLoadingMore = false,
                error = null,
                source = activeSource,
            )
        }
        if (activeSource == FeedSource.PC) pcCursor = 1 else appCursor = 0
        job = viewModelScope.launch {
            runCatching {
                api.ensureAuth()
                loadPage()
            }.onSuccess { page ->
                if (myGeneration != generation) return@onSuccess
                val visible = page.items.filterNot { DislikeStore.isBlocked(it.videoKey, it.owner?.mid) }
                // Cursor ownership: web feed = page number, app feed = last card's `idx`.
                advanceCursor(page.nextCursor)
                _state.update {
                    it.copy(
                        items = visible,
                        isLoading = false,
                        isRefreshing = false,
                        error = null,
                        offlineMode = false,
                        // `endReached` is about the raw page, not the filtered one. Judging it on
                        // `visible` meant that a page consisting entirely of blocked uploaders —
                        // easy once a few high-frequency UPs are blocked — set endReached and made
                        // loadMore return early forever, so nothing after that page was reachable.
                        endReached = page.items.isEmpty(),
                    )
                }
                ServiceLocator.observeFeedPage(visible)
            }.onFailure { error ->
                // A superseded refresh (job.cancel()) must not touch the UI: the newer job owns
                // it, and writing here replaced the fresh list with the offline one.
                if (error is CancellationException) throw error
                val cached = CachedMetaStore.all().map { it.toFeedItem() }
                val online = NetworkMonitor.online.value
                _state.update {
                    it.copy(
                        isLoading = false,
                        isRefreshing = false,
                        items = if (cached.isNotEmpty()) cached else it.items,
                        // The cached list is a fallback, not a diagnosis. Reporting every failure
                        // as "离线模式" hid real API errors (-352, -101) behind a network story,
                        // so the user had no way to know retrying would not help.
                        error = when {
                            cached.isEmpty() -> error.toUserMessage()
                            online -> "刷新失败：${error.toUserMessage()}（显示已缓存的 ${cached.size} 条）"
                            else -> "离线模式：显示已缓存的 ${cached.size} 条内容"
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
        val myGeneration = generation
        loadMoreJob = viewModelScope.launch {
            runCatching { loadPage() }
                .onSuccess { loaded ->
                    // Discard a page that belongs to a list a newer refresh already replaced: it
                    // would append stale rows and its cursor is no longer the right one.
                    if (myGeneration != generation) return@onSuccess
                    val visible = loaded.items.filterNot { DislikeStore.isBlocked(it.videoKey, it.owner?.mid) }
                    advanceCursor(loaded.nextCursor)
                    _state.update {
                        val merged = it.items + visible.filterNot { item ->
                            it.items.any { existing -> existing.videoKey == item.videoKey }
                        }
                        it.copy(
                            items = merged,
                            isLoadingMore = false,
                            // Raw page, not the filtered result — see refresh().
                            endReached = loaded.items.isEmpty(),
                            // A page that was filtered away entirely (or a short page) must not
                            // leave the grid empty with no explanation, and it must not stop the
                            // feed either: the caller keeps paging.
                            error = null,
                        )
                    }
                    ServiceLocator.observeFeedPage(visible)
                }
                .onFailure { error ->
                    if (error is CancellationException) {
                        _state.update { it.copy(isLoadingMore = false) }
                        return@onFailure
                    }
                    _state.update { it.copy(isLoadingMore = false, error = error.toUserMessage()) }
                }
        }
    }

    /** Manual retry for a page that failed: clears the error and asks for the same page again. */
    fun retryLoadMore() {
        if (_state.value.isLoadingMore) return
        _state.update { it.copy(error = null, loadMoreAttempt = it.loadMoreAttempt + 1) }
        loadMore()
    }

    private suspend fun loadPage(): LoadedPage = when (activeSource) {
        FeedSource.PC -> LoadedPage(api.recommendPc(pcCursor), pcCursor + 1)
        FeedSource.APP -> {
            val page = api.recommendApp(appCursor)
            // `null` means the response carried no `idx` at all; keeping the current cursor stops
            // the next request from silently restarting at the newest cards.
            LoadedPage(page.items, page.nextIdx ?: appCursor)
        }
    }

    /** One page plus the cursor that follows it (see [BiliApi.recommendApp] for the app feed). */
    private data class LoadedPage(val items: List<FeedItem>, val nextCursor: Int)

    private fun advanceCursor(next: Int) {
        when (activeSource) {
            FeedSource.PC -> pcCursor = next
            FeedSource.APP -> appCursor = next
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
            // An item without an uploader (the offline list is built from `CachedMeta`, which has
            // no mid) used to compare `0 == 0` and wipe the whole list. Only the tapped video can
            // be filtered out in that case.
            state.copy(
                items = state.items.filterNot {
                    it.videoKey == item.videoKey || (mid > 0 && it.owner?.mid == mid)
                },
            )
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
