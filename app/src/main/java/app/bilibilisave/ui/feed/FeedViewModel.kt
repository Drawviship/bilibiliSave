package app.bilibilisave.ui.feed

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.model.Owner
import app.bilibilisave.core.net.BiliApiException
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.media.cache.CachedMeta
import app.bilibilisave.media.cache.CachedMetaStore
import app.bilibilisave.media.cache.DislikeStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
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
)

class FeedViewModel : ViewModel() {

    private val api = ServiceLocator.api

    private val _state = MutableStateFlow(FeedUiState())
    val state: StateFlow<FeedUiState> = _state.asStateFlow()

    /** Cursor for the feed endpoint: starts at 1 and increments per page. */
    private var cursor = 1
    private var job: Job? = null

    init {
        refresh()
    }

    fun refresh() {
        job?.cancel()
        _state.update { it.copy(isRefreshing = it.items.isNotEmpty(), isLoading = it.items.isEmpty(), error = null) }
        cursor = 1
        job = viewModelScope.launch {
            runCatching {
                api.ensureAuth()
                api.recommend(freshIdx = cursor)
            }.onSuccess { items ->
                cursor = 2
                val visible = items.filterNot { DislikeStore.isBlocked(it.bvid, it.owner?.mid) }
                _state.update {
                    it.copy(
                        items = visible,
                        isLoading = false,
                        isRefreshing = false,
                        error = null,
                        endReached = visible.isEmpty(),
                    )
                }
                // Core feature: hand the head of the feed to WorkManager for background caching.
                ServiceLocator.submitPrefetch(visible)
            }.onFailure { error ->
                // Offline / API down: fall back to what is already on disk so cached videos
                // stay reachable instead of showing an empty error screen.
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
            runCatching { api.recommend(freshIdx = cursor) }
                .onSuccess { page ->
                    cursor += 1
                    val visible = page.filterNot { DislikeStore.isBlocked(it.bvid, it.owner?.mid) }
                    _state.update {
                        val merged = it.items + visible.filterNot { item ->
                            it.items.any { existing -> existing.bvid == item.bvid }
                        }
                        it.copy(
                            items = merged,
                            isLoadingMore = false,
                            endReached = visible.isEmpty(),
                        )
                    }
                    ServiceLocator.submitPrefetch(visible)
                }
                .onFailure { error ->
                    _state.update { it.copy(isLoadingMore = false, error = error.toUserMessage()) }
                }
        }
    }

    private fun Throwable.toUserMessage(): String = when {
        this is BiliApiException && isRiskControlled -> "请求被 B 站风控拦截（$code），稍后再试"
        this is BiliApiException && isLoginRequired -> "需要登录后使用"
        this is BiliApiException -> "接口错误 $code：${rawMessage ?: "未知"}"
        else -> message ?: "网络请求失败"
    }

    /**
     * "Not interested" with similar-content semantics: locally blocks the uploader, hides all of
     * their cards, and reports it to Bilibili so the server also stops recommending them.
     */
    fun blockSimilar(item: FeedItem) {
        val mid = item.owner?.mid ?: 0L
        item.bvid?.let { DislikeStore.blockVideo(it) }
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
