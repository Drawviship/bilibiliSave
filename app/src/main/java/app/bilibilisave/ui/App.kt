package app.bilibilisave.ui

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.model.Owner
import app.bilibilisave.media.cache.CachedMeta
import app.bilibilisave.ui.cache.CacheManagerScreen
import app.bilibilisave.ui.download.DownloadScreen
import app.bilibilisave.ui.feed.FeedScreen
import app.bilibilisave.ui.history.HistoryScreen
import app.bilibilisave.ui.login.LoginScreen
import app.bilibilisave.ui.player.PlayerScreen
import app.bilibilisave.ui.space.SpaceScreen
import app.bilibilisave.ui.space.toFeedItem
import app.bilibilisave.ui.settings.SettingsScreen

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

    /** The download queue; pushed above the tabs so it keeps the cache page underneath. */
    object Downloads : Screen
}

@Composable
fun BiliSaveAppRoot() {
    var tab by remember { mutableIntStateOf(0) }
    var loggingIn by remember { mutableStateOf(false) }
    var feedRefreshKey by remember { mutableIntStateOf(0) }
    val backStack = remember { mutableStateListOf<Screen>() }
    // The tabs leave composition whenever a screen is pushed on top of them. Their `rememberSaveable`
    // state (the feed grid's scroll position, the cache page filters) has to survive that, otherwise
    // closing the player drops the user back at the top of the feed.
    val tabState = rememberSaveableStateHolder()

    val pop: () -> Unit = {
        if (backStack.isNotEmpty()) backStack.removeAt(backStack.lastIndex)
    }
    val push: (Screen) -> Unit = { screen ->
        // A quick double tap on a card used to push the same player twice. The duplicate looked
        // like a dead "back" button: it covered the first copy, and popping went to the other one.
        if (backStack.lastOrNull() != screen) backStack.add(screen)
    }

    if (loggingIn) {
        LoginScreen(
            onBack = { loggingIn = false },
            onLoggedIn = {
                loggingIn = false
                // The feed is personalised: force a reload with the new session.
                feedRefreshKey++
            },
        )
        return
    }

    when (val top = backStack.lastOrNull()) {
        is Screen.Space -> {
            SpaceScreen(
                mid = top.mid,
                name = top.name,
                faceUrl = top.face,
                onBack = pop,
                onOpenVideo = { push(Screen.Player(it.toFeedItem())) },
            )
            return
        }

        is Screen.Player -> {
            PlayerScreen(
                video = top.video,
                onBack = pop,
                onOpenSpace = { mid, name, face ->
                    if (mid > 0) push(Screen.Space(mid, name, face))
                },
            )
            return
        }

        Screen.Downloads -> {
            DownloadScreen(onBack = pop)
            return
        }

        null -> Unit
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f)) {
            tabState.SaveableStateProvider("tab_$tab") {
                when (tab) {
                    0 -> FeedScreen(refreshKey = feedRefreshKey, onItemClick = { push(Screen.Player(it)) })
                    1 -> CacheManagerScreen(
                        onOpenVideo = { meta -> push(Screen.Player(meta.toFeedItem())) },
                        onOpenDownloads = { push(Screen.Downloads) },
                    )
                    2 -> HistoryScreen(onOpenVideo = { push(Screen.Player(it)) })
                    else -> SettingsScreen(onOpenLogin = { loggingIn = true })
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
                    NavigationBarItem(
                        selected = tab == index,
                        onClick = { tab = index },
                        icon = { Text(glyph, fontWeight = FontWeight.Bold) },
                        label = { Text(label, fontSize = 11.sp) },
                        colors = colors,
                    )
                }
        }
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
