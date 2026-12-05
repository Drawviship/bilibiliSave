package app.bilibilisave.ui.feed

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.shadow
import kotlin.math.sin
import androidx.compose.foundation.Canvas
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.model.FeedSource
import app.bilibilisave.core.model.formatCount
import app.bilibilisave.core.model.formatDuration
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.ui.DownloadSpeedBadge
import app.bilibilisave.ui.components.VecIcon
import app.bilibilisave.ui.components.VecPaths
import app.bilibilisave.ui.motion.BouncingDots
import app.bilibilisave.ui.motion.LocalMotion
import app.bilibilisave.ui.motion.Motion
import app.bilibilisave.ui.motion.ShimmerBlock
import app.bilibilisave.ui.motion.StaggeredEnter
import app.bilibilisave.ui.motion.pressScale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedScreen(
    viewModel: FeedViewModel = viewModel(),
    refreshKey: Int = 0,
    onItemClick: (FeedItem) -> Unit = {},
    onOpenSearch: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val gridState = rememberLazyGridState()
    val motion = LocalMotion.current
    var dislikeTarget by remember { mutableStateOf<FeedItem?>(null) }

    // Coming back from settings after switching PC/App: reload with the new source. This is the
    // *only* thing entering the tab does; a plain return keeps the list and its scroll position.
    LaunchedEffect(Unit) {
        viewModel.refreshIfSourceChanged()
        // Entering the tab no longer reloads the feed, so make sure the cache filler is alive:
        // it tops the download queue up from the remaining disk budget while the user browses.
        ServiceLocator.ensureCacheFiller()
    }

    // Bumped by the parent after login/logout, because the feed is personalised.
    //
    // `rememberSaveable` keeps the *handled* value across leaving the composition: without it
    // this effect re-ran on every return from the player and jumped the grid back to the top
    // (and reloaded the feed) once the key was non-zero — including on the offline list.
    var handledRefreshKey by rememberSaveable { mutableStateOf(refreshKey) }
    LaunchedEffect(refreshKey) {
        if (refreshKey != handledRefreshKey) {
            handledRefreshKey = refreshKey
            if (state.items.isNotEmpty()) gridState.scrollToItem(0)
            viewModel.refresh()
        }
    }

    val shouldLoadMore by remember {
        derivedStateOf {
            val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val total = gridState.layoutInfo.totalItemsCount
            total > 0 && lastVisible >= total - 4
        }
    }

    LaunchedEffect(shouldLoadMore) {
        if (shouldLoadMore) viewModel.loadMore()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("推荐", fontWeight = FontWeight.Bold)
                        Text(
                            text = if (state.source == FeedSource.PC) "PC" else "App",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 11.sp,
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .background(
                                    MaterialTheme.colorScheme.surfaceVariant,
                                    RoundedCornerShape(4.dp),
                                )
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        // The search field lives in the title row, right after the source tag.
                        //
                        // It used to be a full-width bar of its own *below* the app bar, which
                        // cost a whole extra row of vertical space on the feed and left it
                        // competing with the download-speed badge in `actions` for the right edge.
                        // Inline in the title it is where the eye already is, and the badge keeps
                        // the corner to itself.
                        SearchEntryBar(
                            onClick = onOpenSearch,
                            modifier = Modifier.weight(1f),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                ),
                actions = {
                    // Only visible while the prefetcher is actually writing bytes.
                    DownloadSpeedBadge(modifier = Modifier.padding(end = 12.dp))
                },
            )
        },
    ) { innerPadding ->
        val pullState = rememberPullToRefreshState()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // Captured so the skeleton overlay below can call the ColumnScope variant of
            // `AnimatedVisibility` explicitly: it sits inside a `Box`, where the implicit receiver
            // is BoxScope, and both scopes in one call site make the resolution ambiguous.
            val columnScope: ColumnScope = this
            PullToRefreshBox(
                isRefreshing = state.isRefreshing,
                onRefresh = viewModel::refresh,
                state = pullState,
                indicator = {
                    BiliRefreshIndicator(
                        state = pullState,
                        isRefreshing = state.isRefreshing,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
            when {
                state.items.isEmpty() && state.error != null && !state.isLoading -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(state.error ?: "", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(
                            onClick = viewModel::refresh,
                            modifier = Modifier.padding(top = 12.dp),
                        ) { Text("重试") }
                    }
                }

                else -> {
                    // The skeleton is an overlay that fades out over the real grid instead of a
                    // branch that is swapped for it: a `when` swap made the page flash empty for a
                    // couple of frames between the last shimmer and the first card.
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (state.items.isNotEmpty()) {
                            LazyVerticalGrid(
                                state = gridState,
                                columns = GridCells.Fixed(2),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                itemsIndexed(state.items, key = { _, item -> item.videoKey }) { index, item ->
                                    // Placement is animated by the grid (smooth reflow when an item
                                    // is blocked), while the entrance is owned by StaggeredEnter:
                                    // running both would fade the same card in twice as slowly.
                                    StaggeredEnter(
                                        index = index,
                                        modifier = Modifier.animateItem(
                                            fadeInSpec = null,
                                            fadeOutSpec = androidx.compose.animation.core.tween(140),
                                            placementSpec = androidx.compose.animation.core.spring(
                                                stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
                                            ),
                                        ),
                                    ) {
                                        FeedCard(
                                            item = item,
                                            onClick = { onItemClick(item) },
                                            onLongClick = { dislikeTarget = item },
                                        )
                                    }
                                }

                                if (state.isLoadingMore) {
                                    item(span = { GridItemSpan(maxLineSpan) }) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(16.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            BouncingDots()
                                        }
                                    }
                                }

                                if (state.error != null && state.items.isNotEmpty()) {
                                    item(span = { GridItemSpan(maxLineSpan) }) {
                                        // Tappable: a failed page is recoverable, but the "near
                                        // the bottom" trigger does not change when a request
                                        // fails, so a plain red line left the feed stuck there
                                        // until the user pulled to refresh (which threw away
                                        // everything already scrolled past).
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { viewModel.retryLoadMore() }
                                                .padding(vertical = 12.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                        ) {
                                            Text(
                                                text = state.error ?: "",
                                                color = MaterialTheme.colorScheme.error,
                                                fontSize = 12.sp,
                                            )
                                            Text(
                                                text = "点击重试",
                                                color = MaterialTheme.colorScheme.primary,
                                                fontSize = 11.sp,
                                                modifier = Modifier.padding(top = 4.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        columnScope.AnimatedVisibility(
                            visible = state.items.isEmpty() && state.isLoading,
                            // Appear instantly (there is nothing underneath to cover), leave on a
                            // fade that overlaps the first cards' own entrance.
                            enter = EnterTransition.None,
                            exit = fadeOut(motion.tweenSpec(220, easing = Motion.Eased)),
                        ) {
                            FeedSkeleton(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(MaterialTheme.colorScheme.background),
                            )
                        }

                        // "Loaded successfully, but there is nothing to show": every card was
                        // filtered out by the dislike list, or the endpoint returned an empty page.
                        // This used to fall through to an empty grid — a blank white screen with no
                        // text and no way to retry.
                        columnScope.AnimatedVisibility(
                            visible = state.items.isEmpty() && !state.isLoading && state.error == null,
                            enter = EnterTransition.None,
                            exit = fadeOut(motion.tweenSpec(160, easing = Motion.Eased)),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxSize(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    text = if (state.offlineMode) "离线模式下没有可显示的内容" else "暂时没有可推荐的内容",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 13.sp,
                                )
                                Button(
                                    onClick = viewModel::refresh,
                                    modifier = Modifier.padding(top = 12.dp),
                                ) { Text("重试") }
                            }
                        }
                    }
                }
            }
            }
        }
    }

    dislikeTarget?.let { target ->
        DislikeDialog(
            item = target,
            onDismiss = { dislikeTarget = null },
            onBlockSimilar = {
                viewModel.blockSimilar(target)
                dislikeTarget = null
            },
        )
    }
}

/**
 * The feed's search entry: a compact, tappable search field for the app bar.
 *
 * A plain "搜索" text button was the first attempt and it read as a filter chip, not as the app's
 * only way to find a specific video. A field-shaped capsule — leading magnifier, muted placeholder
 * — is what users recognise as search, and it also states what can be searched for.
 *
 * It is a *button*, not a text input: typing happens on the search screen, where the keyboard,
 * history and tabs live. Making it a real `TextField` here would mean two sources of truth for the
 * query and a keyboard over the feed.
 */
@Composable
private fun SearchEntryBar(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(17.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onClick,
            )
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VecIcon(
            pathData = VecPaths.SEARCH,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            size = 15.dp,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = "搜索视频、UP主",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Pull-to-refresh indicator: a ring that fills as the list is dragged down, then spins while the
 * request is in flight.
 *
 * Drawn by hand instead of using `PullToRefreshDefaults.Indicator` because the default is a
 * Material circle that does not match the pink accent, and because the drag distance has to drive
 * the ring's sweep angle smoothly.
 *
 * Both the drag fraction and the rotation angle are read inside `graphicsLayer` / the draw scope,
 * so dragging re-draws without recomposing the grid.
 */
/**
 * Pull-to-refresh indicator: three pink dots bouncing inside a soft capsule.
 *
 * A progress ring was the first attempt and it read as a generic Material spinner — wrong accent,
 * wrong weight, and its sweep angle had to be faked because `distanceFraction` is near zero for
 * the first centimetres of the drag. A tiny bouncing-dots capsule follows the drag, pops when the
 * gesture starts, and reads as "loading" without looking like every other app.
 */
@Composable
private fun BiliRefreshIndicator(
    state: PullToRefreshState,
    isRefreshing: Boolean,
    modifier: Modifier = Modifier,
) {
    val accent = MaterialTheme.colorScheme.primary
    var phase by remember { mutableFloatStateOf(0f) }

    // Nothing to show when the list is idle: without this the capsule is still composed (just
    // transparent) and any jitter in `distanceFraction` makes it flicker.
    if (!isRefreshing && state.distanceFraction <= 0.01f) return

    LaunchedEffect(isRefreshing) {
        if (!isRefreshing) {
            phase = 0f
            return@LaunchedEffect
        }
        while (true) {
            withFrameNanos { }
            phase = (phase + 0.18f) % TWO_PI
        }
    }

    Box(
        modifier = modifier
            .graphicsLayer {
                val fraction = if (isRefreshing) 1f else state.distanceFraction.coerceIn(0f, 1f)
                // Saturating curve so the capsule is visible from the very first pixel of drag.
                val shown = (fraction * 1.6f).coerceIn(0f, 1f)
                translationY = 18.dp.toPx() * shown
                scaleX = 0.72f + 0.28f * shown
                scaleY = 0.72f + 0.28f * shown
                alpha = shown
            }
            .shadow(6.dp, RoundedCornerShape(16.dp))
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface)
            .width(48.dp)
            .height(30.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            repeat(3) { index ->
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .graphicsLayer {
                            // Staggered phases make a wave; while merely dragging the dots only
                            // breathe, so the capsule reads as "ready" rather than "busy".
                            val amplitude = if (isRefreshing) 3.6f else 1.0f
                            translationY = sin(phase + index * 0.9f) * amplitude.dp.toPx()
                        }
                        .background(accent, CircleShape),
                )
            }
        }
    }
}

private const val TWO_PI = 6.2831855f

/**
 * Skeleton for the first load.
 *
 * The old centred spinner told the user nothing about what was coming and the grid popped in
 * afterwards. Grey cards in the real layout keep the page stable: the covers' 16:9 boxes are the
 * same size as the real ones, so nothing shifts when the data lands.
 */
@Composable
private fun FeedSkeleton(modifier: Modifier = Modifier) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier,
        userScrollEnabled = false,
    ) {
        items(6) {
            Column {
                ShimmerBlock(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f),
                )
                ShimmerBlock(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .height(12.dp),
                )
                ShimmerBlock(
                    modifier = Modifier
                        .fillMaxWidth(0.55f)
                        .padding(top = 6.dp)
                        .height(10.dp),
                )
            }
        }
    }
}

@Composable
private fun DislikeDialog(

    item: FeedItem,
    onDismiss: () -> Unit,
    onBlockSimilar: () -> Unit,
) {
    val uploader = item.owner?.name.orEmpty().take(12)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("不感兴趣") },
        text = {
            Column {
                Text(
                    text = item.title.orEmpty(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "将减少「$uploader」及同类内容的推荐，并且不再对这类内容自动缓存。",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onBlockSimilar) { Text("不感兴趣") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FeedCard(
    item: FeedItem,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .pressScale(interaction)
            .combinedClickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onClick,
                onLongClick = onLongClick,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            AsyncImage(
                model = item.cover,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            // Visible entry for "not interested": long-press is undiscoverable.
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(26.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(onClick = onLongClick),
                contentAlignment = Alignment.Center,
            ) {
                Text("⋯", color = Color.White, fontSize = 15.sp)
            }
            val duration = formatDuration(item.durationSeconds)
            if (duration.isNotEmpty()) {
                Text(
                    text = duration,
                    color = Color.White,
                    fontSize = 11.sp,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
        }
        Text(
            text = item.title.orEmpty(),
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 13.sp,
            lineHeight = 17.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp),
        )
        Row(
            modifier = Modifier.padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = item.owner?.name.orEmpty(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            // The App feed carries no `stat`, so don't render a fake "0播放".
            val views = item.stat?.view ?: 0
            if (views > 0) {
                Text(
                    text = " · ${formatCount(views)}播放",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 11.sp,
                    maxLines = 1,
                )
            }
        }
    }
}
