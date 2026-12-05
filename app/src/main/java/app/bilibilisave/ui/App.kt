package app.bilibilisave.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.model.Owner
import app.bilibilisave.core.net.BiliJson
import app.bilibilisave.media.cache.CachedMeta
import app.bilibilisave.ui.cache.CacheManagerScreen
import app.bilibilisave.ui.collection.FavoritesScreen
import app.bilibilisave.ui.collection.ToViewScreen
import app.bilibilisave.ui.download.DownloadScreen
import app.bilibilisave.ui.feed.FeedScreen
import app.bilibilisave.ui.history.HistoryScreen
import app.bilibilisave.ui.login.LoginScreen
import app.bilibilisave.ui.motion.LocalMotion
import app.bilibilisave.ui.motion.fadeThrough
import app.bilibilisave.ui.motion.popTransition
import app.bilibilisave.ui.motion.pushTransition
import app.bilibilisave.ui.player.PlayerScreen
import app.bilibilisave.ui.search.SearchScreen
import app.bilibilisave.ui.space.FollowingsScreen
import app.bilibilisave.ui.space.SpaceScreen
import app.bilibilisave.ui.space.toFeedItem
import app.bilibilisave.ui.settings.SettingsScreen
import androidx.compose.ui.Alignment

/**
 * Single-stack navigation: bottom tabs at the bottom of the stack, with the player and the
 * uploader space pushed on top of it.
 *
 * A real back stack (instead of a handful of nullable flags) is what makes
 * "space → video → back → space → back → video → back → tabs" behave: each screen only knows how
 * to pop itself, and whatever pushed it is still underneath.
 */
private sealed interface Screen {
    data class Player(val video: FeedItem) : Screen
    data class Space(val mid: Long, val name: String, val face: String?) : Screen

    /** QR login; pushed like any other screen so it slides in instead of cutting to a new page. */
    object Login : Screen

    /** The download queue; pushed above the tabs so it keeps the cache page underneath. */
    object Downloads : Screen

    /** Search — the only active content entry; pushed from the feed's app bar. */
    object Search : Screen

    /** Favorite folders and their contents. */
    object Favorites : Screen

    /** 稍后再看. */
    object ToView : Screen

    /** Uploaders this account follows. */
    object Followings : Screen
}

/**
 * Stack state paired with its depth.
 *
 * `AnimatedContent` needs to know whether the stack grew or shrank in order to pick a transition
 * direction, and the target state alone cannot express that ("tabs" is the target of both the first
 * launch and every back press). Bundling the depth makes the comparison a value comparison, which
 * is exactly what the transition spec gets.
 */
private data class Route(val screen: Screen?, val depth: Int)

/**
 * Persists the back stack across process death.
 *
 * `remember { mutableStateListOf<Screen>() }` survived recomposition and rotation (the Activity
 * declares `configChanges`, so rotation does not even recreate it), but not a process kill — which
 * Android does routinely to a backgrounded app. Coming back from that landed the user on the 推荐
 * tab with the player gone, and the video they were watching was only recoverable from history.
 *
 * [Screen.Player] holds a `FeedItem`, which is `@Serializable`, so the whole stack goes through
 * JSON: one `List<String>` of tagged records. Anything that fails to encode is dropped rather than
 * crashing the restore — losing a stack entry is a nuisance, refusing to start is not.
 */
private val BackStackSaver: Saver<SnapshotStateList<Screen>, ArrayList<String>> =
    Saver(
        save = { stack ->
            ArrayList(
                stack.mapNotNull { screen ->
                    runCatching {
                        when (screen) {
                            is Screen.Player -> "player\n" + BiliJson.encodeToString(screen.video)
                            is Screen.Space -> "space\n${screen.mid}\n${screen.name}\n" +
                                (screen.face ?: "")
                            Screen.Login -> "login"
                            Screen.Downloads -> "downloads"
                            Screen.Search -> "search"
                            Screen.Favorites -> "favorites"
                            Screen.ToView -> "toView"
                            Screen.Followings -> "followings"
                        }
                    }.getOrNull()
                },
            )
        },
        restore = { saved ->
            mutableStateListOf<Screen>().apply {
                saved.forEach { record ->
                    runCatching {
                        val parts = record.split('\n')
                        when (parts[0]) {
                            "player" -> add(
                                Screen.Player(BiliJson.decodeFromString<FeedItem>(parts[1])),
                            )
                            "space" -> add(
                                Screen.Space(
                                    mid = parts[1].toLong(),
                                    name = parts[2],
                                    face = parts[3].takeIf { it.isNotEmpty() },
                                ),
                            )
                            "login" -> add(Screen.Login)
                            "downloads" -> add(Screen.Downloads)
                            "search" -> add(Screen.Search)
                            "favorites" -> add(Screen.Favorites)
                            "toView" -> add(Screen.ToView)
                            "followings" -> add(Screen.Followings)
                        }
                    }
                }
            }
        },
    )

@Composable
fun BiliSaveAppRoot() {
    // Saveable: the tab and the back stack have to survive process death, not just rotation. See
    // [BackStackSaver] for why the stack needs a custom Saver instead of a plain `remember`.
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var feedRefreshKey by remember { mutableIntStateOf(0) }
    val backStack = rememberSaveable(saver = BackStackSaver) { mutableStateListOf<Screen>() }
    // The tabs leave composition whenever a screen is pushed on top of them. Their `rememberSaveable`
    // state (the feed grid's scroll position, the cache page filters) has to survive that, otherwise
    // closing the player drops the user back at the top of the feed.
    val tabState = rememberSaveableStateHolder()
    val motion = LocalMotion.current

    val pop: () -> Unit = {
        if (backStack.isNotEmpty()) backStack.removeAt(backStack.lastIndex)
    }
    val push: (Screen) -> Unit = { screen ->
        // A quick double tap on a card used to push the same player twice. The duplicate looked
        // like a dead "back" button: it covered the first copy, and popping went to the other one.
        if (backStack.lastOrNull() != screen) backStack.add(screen)
    }

    // The very first frame fades in instead of popping: the window background is black, so a
    // cross-fade from it reads as the app "opening" rather than the UI appearing late.
    var settled by remember { mutableStateOf(!motion.animated) }
    LaunchedEffect(Unit) { settled = true }
    val rootAlpha by animateFloatAsState(
        targetValue = if (settled) 1f else 0f,
        animationSpec = motion.tweenSpec(220),
        label = "rootAlpha",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            // The root paints the page background itself. Fade-through has a ~15ms window at the
            // hand-off where neither screen is fully opaque; without this the black window
            // background flashed through it.
            .background(MaterialTheme.colorScheme.background)
            .graphicsLayer { alpha = rootAlpha },
    ) {
        AnimatedContent(
            targetState = Route(backStack.lastOrNull(), backStack.size),
            transitionSpec = {
                val playerInvolved = initialState.screen is Screen.Player ||
                    targetState.screen is Screen.Player
                when {
                    // The video surface is a SurfaceView: it is composited by the system at a fixed
                    // window position and ignores Compose layer transforms, so sliding or scaling
                    // the player screen would leave the picture behind while the rest of the UI
                    // moved. Fade-through is the one transition that stays correct here.
                    playerInvolved -> fadeThrough(motion)
                    targetState.depth >= initialState.depth -> pushTransition(motion)
                    else -> popTransition(motion)
                }
            },
            label = "screen",
            // Screens slide in from outside the window; without clipping, the outgoing screen
            // keeps drawing over the status bar and the navigation bar strip.
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds(),
        ) { route ->
            when (val screen = route.screen) {
                is Screen.Space -> {
                    SpaceScreen(
                        mid = screen.mid,
                        name = screen.name,
                        faceUrl = screen.face,
                        onBack = pop,
                        onOpenVideo = { push(Screen.Player(it.toFeedItem())) },
                    )
                }

                is Screen.Player -> {
                    PlayerScreen(
                        video = screen.video,
                        onBack = pop,
                        onOpenSpace = { mid, name, face ->
                            if (mid > 0) push(Screen.Space(mid, name, face))
                        },
                        // The related list under the intro opens the tapped video on top of the
                        // current one, so back returns to the video that suggested it.
                        onOpenVideo = { push(Screen.Player(it)) },
                    )
                }

                Screen.Login -> {
                    LoginScreen(
                        onBack = pop,
                        onLoggedIn = {
                            pop()
                            // The feed is personalised: force a reload with the new session.
                            feedRefreshKey++
                        },
                    )
                }

                Screen.Downloads -> {
                    DownloadScreen(onBack = pop)
                }

                Screen.Search -> {
                    SearchScreen(
                        onBack = pop,
                        onOpenVideo = { push(Screen.Player(it)) },
                        onOpenSpace = { mid, name, face ->
                            if (mid > 0) push(Screen.Space(mid, name, face))
                        },
                    )
                }

                Screen.Favorites -> {
                    FavoritesScreen(
                        onBack = pop,
                        onOpenVideo = { push(Screen.Player(it)) },
                        onOpenLogin = { push(Screen.Login) },
                    )
                }

                Screen.ToView -> {
                    ToViewScreen(
                        onBack = pop,
                        onOpenVideo = { push(Screen.Player(it)) },
                        onOpenLogin = { push(Screen.Login) },
                    )
                }

                Screen.Followings -> {
                    FollowingsScreen(
                        onBack = pop,
                        onOpenSpace = { mid, name, face ->
                            if (mid > 0) push(Screen.Space(mid, name, face))
                        },
                        onOpenLogin = { push(Screen.Login) },
                    )
                }

                null -> {
                    Tabs(
                        tab = tab,
                        onTabSelected = { tab = it },
                        feedRefreshKey = feedRefreshKey,
                        tabState = tabState,
                        onPush = push,
                        motion = motion,
                    )
                }
            }
        }
    }
}

/**
 * Bottom-tab shell. Tabs share one `AnimatedContent` so switching feels like moving sideways
 * between peers, while pushed screens are handled by the outer transition.
 */
@Composable
private fun Tabs(
    tab: Int,
    onTabSelected: (Int) -> Unit,
    feedRefreshKey: Int,
    tabState: androidx.compose.runtime.saveable.SaveableStateHolder,
    onPush: (Screen) -> Unit,
    motion: app.bilibilisave.ui.motion.MotionSpec,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = tab,
            // Fade-through, not a sideways slide: the navigation bar below stays put, so moving
            // the page content sideways made the whole bottom half look like it was wobbling.
            transitionSpec = { fadeThrough(motion) },
            modifier = Modifier.weight(1f),
            label = "tab",
        ) { index ->
            tabState.SaveableStateProvider("tab_$index") {
                when (index) {
                    0 -> FeedScreen(
                        refreshKey = feedRefreshKey,
                        onItemClick = { onPush(Screen.Player(it)) },
                        onOpenSearch = { onPush(Screen.Search) },
                    )

                    1 -> CacheManagerScreen(
                        onOpenVideo = { meta -> onPush(Screen.Player(meta.toFeedItem())) },
                        onOpenDownloads = { onPush(Screen.Downloads) },
                    )

                    2 -> HistoryScreen(onOpenVideo = { onPush(Screen.Player(it)) })

                    else -> SettingsScreen(
                        onOpenLogin = { onPush(Screen.Login) },
                        onOpenFavorites = { onPush(Screen.Favorites) },
                        onOpenToView = { onPush(Screen.ToView) },
                        onOpenFollowings = { onPush(Screen.Followings) },
                    )
                }
            }
        }
        NavigationBar {
            val colors = NavigationBarItemDefaults.colors(
                selectedTextColor = MaterialTheme.colorScheme.primary,
                indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
            )
            listOf("推荐" to "荐", "缓存" to "存", "历史" to "历", "设置" to "设")
                .forEachIndexed { index, (label, glyph) ->
                    val selected = tab == index
                    NavigationBarItem(
                        selected = selected,
                        onClick = { onTabSelected(index) },
                        icon = { TabGlyph(glyph = glyph, selected = selected) },
                        label = { Text(label, fontSize = 11.sp) },
                        colors = colors,
                    )
                }
        }
    }
}

/**
 * The selected tab's glyph pops a little. The navigation bar's own indicator already slides, so
 * this is deliberately small: one spring on the icon, nothing else moving.
 */
@Composable
private fun TabGlyph(glyph: String, selected: Boolean) {
    val motion = LocalMotion.current
    val scale by animateFloatAsState(
        targetValue = if (selected) 1.12f else 1f,
        // No overshoot: the navigation bar's own indicator already slides, and a bouncing glyph on
        // top of that reads as a wobble rather than a selection.
        animationSpec = if (!motion.animated) {
            snap()
        } else {
            spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium)
        },
        label = "tabGlyph",
    )
    Box(contentAlignment = Alignment.Center) {
        Text(
            text = glyph,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        )
    }
}

private fun CachedMeta.toFeedItem(): FeedItem {
    // Cache keys are `videoKey`, i.e. `BV...` or `av<aid>`. Recovering the aid matters because
    // the danmaku endpoint takes `pid` (the aid) alongside `cid`.
    val aid = aid.takeIf { it > 0 } ?: bvid.removePrefix("av").toLongOrNull() ?: 0L
    return FeedItem(
        id = aid,
        bvid = bvid.takeIf { !it.startsWith("av") },
        cid = cid,
        title = title,
        pic = cover,
        duration = duration,
        owner = upName?.let { Owner(name = it) },
    )
}
