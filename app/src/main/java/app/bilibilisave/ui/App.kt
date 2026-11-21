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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.model.Owner
import app.bilibilisave.media.cache.CachedMeta
import app.bilibilisave.ui.cache.CacheManagerScreen
import app.bilibilisave.ui.feed.FeedScreen
import app.bilibilisave.ui.login.LoginScreen
import app.bilibilisave.ui.player.PlayerScreen
import app.bilibilisave.ui.space.SpaceScreen
import app.bilibilisave.ui.space.toFeedItem
import app.bilibilisave.ui.settings.SettingsScreen

/**
 * Temporary single-stack navigation: bottom tabs + a full-screen player that covers them.
 * Replaced by navigation-compose once more screens (search, space, comments) land.
 */
@Composable
fun BiliSaveAppRoot() {
    var tab by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf<FeedItem?>(null) }
    var loggingIn by remember { mutableStateOf(false) }
    var feedRefreshKey by remember { mutableIntStateOf(0) }
    // Uploader space. Kept separate from `playing` so backing out of the player returns here.
    var spaceTarget by remember { mutableStateOf<SpaceTarget?>(null) }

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

    // The space sits on top of the player: tapping the uploader name from a video opens it, and
    // backing out returns to that video. Opening a video from the space replaces it.
    val space = spaceTarget
    if (space != null) {
        SpaceScreen(
            mid = space.mid,
            name = space.name,
            faceUrl = space.face,
            onBack = { spaceTarget = null },
            onOpenVideo = { video ->
                spaceTarget = null
                playing = video.toFeedItem()
            },
        )
        return
    }

    val current = playing
    if (current != null) {
        PlayerScreen(
            video = current,
            onBack = { playing = null },
            onOpenSpace = { mid, name, face ->
                if (mid > 0) spaceTarget = SpaceTarget(mid, name, face)
            },
        )
        return
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f)) {
            when (tab) {
                0 -> FeedScreen(refreshKey = feedRefreshKey, onItemClick = { playing = it })
                1 -> CacheManagerScreen(onOpenVideo = { meta -> playing = meta.toFeedItem() })
                else -> SettingsScreen(onOpenLogin = { loggingIn = true })
            }
        }
        NavigationBar {
            val colors = NavigationBarItemDefaults.colors(
                selectedTextColor = MaterialTheme.colorScheme.primary,
                indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
            )
            listOf("推荐" to "荐", "缓存" to "存", "设置" to "设")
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

private data class SpaceTarget(val mid: Long, val name: String, val face: String?)

private fun CachedMeta.toFeedItem(): FeedItem {
    // Cache keys are `videoKey`, i.e. `BV...` or `av<aid>`. Recovering the aid matters because
    // the danmaku endpoint takes `pid` (the aid) alongside `cid`.
    val aid = bvid.removePrefix("av").toLongOrNull() ?: 0L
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
