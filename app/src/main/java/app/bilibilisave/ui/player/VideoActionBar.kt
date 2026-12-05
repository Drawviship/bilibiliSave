package app.bilibilisave.ui.player

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bilibilisave.core.model.FavFolder
import app.bilibilisave.core.model.FeedItem
import app.bilibilisave.core.model.VideoDetail
import app.bilibilisave.core.model.formatCount
import app.bilibilisave.core.net.BiliApiException
import app.bilibilisave.data.AccountStore
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.media.cache.LikeStore
import app.bilibilisave.ui.components.BiliIcons
import app.bilibilisave.ui.components.ClockIcon
import app.bilibilisave.ui.components.CoinIcon
import app.bilibilisave.ui.components.FavouriteIcon
import app.bilibilisave.ui.components.VecIcon
import app.bilibilisave.ui.motion.BouncingDots
import app.bilibilisave.ui.motion.pressScale
import kotlinx.coroutines.launch

/**
 * The state of the 点赞 button.
 *
 * Three states instead of a `Boolean`, because "we have not heard back yet" is genuinely different
 * from "not liked": the button must be able to show a pending look and must not treat an unknown
 * state as `false` when computing the next tap. Collapsing `UNKNOWN` into `false` is what produced
 * the "cannot cancel" bug — every tap computed `!false = true` and re-sent a like.
 */
private enum class LikeState { UNKNOWN, LIKED, NOT_LIKED }

/**
 * 点赞 / 投币 / 收藏 / 稍后再看 for the open video.
 *
 * Laid out in two parts, because these four are not the same kind of action:
 *
 *  - **赞 / 币 / 收藏** are *counters*: everyone's total, changed by my one vote. They share one
 *    evenly-spaced row of icon + number, which is what makes them readable at a glance and
 *    comparable to each other.
 *  - **稍后再看** is a *toggle*: it belongs to me alone and has no public count. It gets the clock
 *    glyph and a state word instead of a number, so it reads as a switch beside three statistics.
 *
 * 关注 is deliberately absent: that is a relation to the *uploader*, not an action on the video,
 * and it lives on the uploader row instead ([FollowButton]).
 *
 * Everything is a csrf-protected POST. Hidden entirely when logged out.
 */
@Composable
fun VideoActionBar(
    video: FeedItem,
    detail: VideoDetail?,
    modifier: Modifier = Modifier,
) {
    val account by AccountStore.account.collectAsState()
    val loggedIn = account.mid > 0
    if (!loggedIn || !video.isVideo) return

    val aid = video.id.takeIf { it > 0 }
        ?: video.bvid?.removePrefix("av")?.toLongOrNull()
        ?: 0L
    val videoKey = video.videoKey

    // 点赞 state.
    //
    // Seeded from [LikeStore] (a local mirror of the account's likes), *not* from a bare
    // `remember(false)`. The action bar is an item of a LazyColumn: Compose disposes and recreates
    // it whenever the intro pane scrolls it out of view, so `remember` loses the state. With a
    // `false` default the next tap computed `target = !false = true` and sent `like=1` again — the
    // icon lit up and never went out, which is precisely "点赞无法取消".
    //
    // The store survives recomposition *and* process death, and `archive/relation` still corrects it
    // whenever the server disagrees.
    var likeState by remember(videoKey) {
        mutableStateOf(
            if (LikeStore.isLiked(videoKey) == true) LikeState.LIKED else LikeState.UNKNOWN,
        )
    }
    /** True while a like/unlike request is in flight. Drives the button animation, not a lock. */
    var likeBusy by remember(videoKey) { mutableStateOf(false) }
    /** Swallows stale responses: only the newest tap may write the final state. */
    var likeSeq by remember(videoKey) { mutableIntStateOf(0) }

    var favorited by remember(videoKey) {
        mutableStateOf(LikeStore.isFavourited(videoKey))
    }
    /** Coins I have already given (0..2). Drives the button tint. */
    var myCoins by remember(videoKey) { mutableIntStateOf(0) }

    var inToView by remember(videoKey) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }

    // Counts start from the detail payload and move locally as the user acts, so a tap answers
    // immediately instead of waiting for a refresh.
    val initialStat = detail?.stat
    var likeCount by remember(videoKey, detail?.aid) {
        mutableStateOf(initialStat?.like ?: video.stat?.like ?: 0L)
    }
    var coinCount by remember(videoKey, detail?.aid) {
        mutableStateOf(initialStat?.coin ?: 0L)
    }
    var favCount by remember(videoKey, detail?.aid) {
        mutableStateOf(initialStat?.favorite ?: 0L)
    }

    // Favorite dialog state.
    var showFavDialog by remember { mutableStateOf(false) }
    var favFolders by remember { mutableStateOf<List<FavFolder>>(emptyList()) }
    var favFoldersLoading by remember { mutableStateOf(false) }
    var favSelected by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var favInitial by remember { mutableStateOf<Set<Long>>(emptySet()) }
    /**
     * True once [favInitial] reflects the server's answer for *this* opening.
     *
     * Guards the diff in [confirmFav]: before the load finishes (or when it fails) `favInitial` is
     * not a valid baseline, and diffing against it would send `add` for folders the video is
     * already in — or no `del` at all.
     */
    var favReady by remember { mutableStateOf(false) }

    // Coin dialog state.
    var showCoinDialog by remember { mutableStateOf(false) }
    var coinGift by remember { mutableIntStateOf(1) }
    var coinAlsoLike by remember { mutableStateOf(true) }

    val scope = rememberCoroutineScope()

    fun describe(throwable: Throwable): String = when {
        throwable is BiliApiException && throwable.isLoginRequired -> "登录已失效，请重新登录"
        throwable is BiliApiException && throwable.isRiskControlled ->
            "被风控拦截（${throwable.code}）"
        !ServiceLocator.isOnline() -> "离线，操作未提交"
        else -> "操作失败，请重试"
    }

    LaunchedEffect(videoKey, loggedIn) {
        if (!video.isVideo) return@LaunchedEffect
        val read = ServiceLocator.api.archiveRelation(videoKey)
        if (read != null) {
            // The server is the authority: adopt its answer and update the local mirror, unless a
            // tap is already running (it owns the state until it settles).
            if (!likeBusy) {
                likeState = if (read.like) LikeState.LIKED else LikeState.NOT_LIKED
                LikeStore.reconcile(videoKey, read.like)
            }
            myCoins = read.coin
            favorited = read.favorite
            LikeStore.setFavourited(videoKey, read.favorite)
        }
        // Coins get their own query. `archive/relation` does carry a `coin` field, but
        // `archive/coins` is the endpoint documented for exactly this question (`data.multiply`,
        // 0 when not given), so it wins whenever it answers. It must run *after* the relation read
        // or the coarser value would overwrite it.
        val given = ServiceLocator.api.archiveCoins(videoKey)
        if (given != null) {
            myCoins = given
            android.util.Log.i(
                "CoinAction",
                "already given=$given remaining=${MAX_COINS_PER_VIDEO - given} for key=$videoKey",
            )
        }
        if (aid > 0) {
            inToView = runCatching { ServiceLocator.api.toViewContains(aid) }.getOrDefault(false)
        }
    }

    fun runAction(block: suspend () -> Unit) {
        if (busy) return
        scope.launch {
            busy = true
            // Clear the previous failure: a stale error under a button that just worked is worse
            // than no message at all.
            notice = null
            runCatching { block() }
                .onFailure { notice = describe(it) }
            busy = false
        }
    }

    /**
     * 点赞 / 取消点赞 — a three-state machine, not a boolean.
     *
     * Why it kept failing before: the state lived in `remember { mutableStateOf(false) }` inside a
     * LazyColumn item. Scrolling the intro pane far enough disposes the item, and it came back with
     * `false` — so the next tap computed `!false = true` and sent `like=1` *again*. The icon lit up
     * and could never be put out. Two earlier attempts (post-only-on-success, then optimistic with
     * rollback) both kept the state in `remember`, so both reproduced the same bug.
     *
     * Now:
     *  1. The initial value comes from [LikeStore] (persisted, survives disposal and process death)
     *     and is corrected by `archive/relation` when it answers.
     *  2. Each tap bumps [likeSeq] and flips the icon immediately.
     *  3. The request sends the explicit target state (`like=0|1` — the endpoint is not a toggle).
     *  4. A response only writes the final state if it belongs to the newest tap; older ones are
     *     ignored, so rapid like→unlike settles on the last intent.
     *  5. On success the mirror is updated; on failure the newest tap rolls back and reports.
     */
    fun toggleLike() {
        val currentlyLiked = likeState == LikeState.LIKED
        val target = !currentlyLiked
        val seq = ++likeSeq

        // Optimistic: the icon answers the finger, not the network.
        likeState = if (target) LikeState.LIKED else LikeState.NOT_LIKED
        likeCount = (likeCount + if (target) 1L else -1L).coerceAtLeast(0L)
        likeBusy = true
        notice = null
        android.util.Log.i(
            "LikeAction",
            "tap seq=$seq key=$videoKey current=$currentlyLiked target=$target count=$likeCount",
        )

        scope.launch {
            val result = runCatching { ServiceLocator.api.likeVideo(videoKey, target) }
            // A newer tap owns the state now; it will settle everything.
            if (seq != likeSeq) {
                android.util.Log.i(
                    "LikeAction",
                    "stale response seq=$seq (latest=$likeSeq) target=$target ignored",
                )
                return@launch
            }

            likeBusy = false
            result.onSuccess {
                LikeStore.setLiked(videoKey, target)
                android.util.Log.i("LikeAction", "ok seq=$seq target=$target key=$videoKey")
            }.onFailure { error ->
                likeState = if (currentlyLiked) LikeState.LIKED else LikeState.NOT_LIKED
                likeCount = (likeCount + if (target) -1L else 1L).coerceAtLeast(0L)
                notice = describe(error)
                android.util.Log.w(
                    "LikeAction",
                    "failed seq=$seq target=$target key=$videoKey err=$error",
                )
            }
        }
    }

    fun toggleToView() {
        val target = !inToView
        runAction {
            if (target) ServiceLocator.api.toViewAdd(aid) else ServiceLocator.api.toViewRemove(aid)
            inToView = target
        }
    }

    fun openFavDialog() {
        if (busy) return
        // Reset the working selection to the last *confirmed* one before anything else.
        //
        // The dialog's contents are loaded asynchronously, but `showFavDialog` flips immediately.
        // Without this reset, an edit that was abandoned last time (dialog dismissed mid-way)
        // survived in `favSelected`, and a quick 确定 — or a confirm after a failed load — sent
        // that stale selection, computing add/del against an equally stale `favInitial`.
        favSelected = favInitial
        favReady = false
        favFoldersLoading = true
        showFavDialog = true
        scope.launch {
            runCatching { ServiceLocator.api.favFolders(account.mid) }
                .onSuccess { folders ->
                    favFolders = folders
                    val containing = runCatching {
                        if (aid > 0) {
                            ServiceLocator.api.favFoldersContaining(aid, account.mid)
                        } else {
                            emptyList()
                        }
                    }.getOrDefault(emptyList())
                    val ids = containing.map { it.id }.toSet()
                    // The server is authoritative for "which folders is this in": adopt it as the
                    // new baseline, and re-seed the working selection from it.
                    favInitial = ids
                    favSelected = ids
                    favorited = ids.isNotEmpty()
                    LikeStore.setFavourited(videoKey, ids.isNotEmpty())
                    // Only now may 确定 be pressed: before this the dialog has no valid baseline.
                    favReady = true
                }
                .onFailure { throwable ->
                    notice = describe(throwable)
                    // No baseline ⇒ nothing may be submitted. Clear both so a later confirm cannot
                    // diff against a value from a previous opening.
                    favInitial = emptySet()
                    favSelected = emptySet()
                    favReady = false
                }
            favFoldersLoading = false
        }
    }

    /**
     * Closes the favorite dialog, discarding unconfirmed edits.
     *
     * Every close path goes through here (cancel button, back/outside tap, and after a successful
     * submit) so `favSelected` never outlives the dialog in a state that disagrees with
     * `favInitial`.
     */
    fun closeFavDialog() {
        showFavDialog = false
        favSelected = favInitial
        favReady = false
    }

    /**
     * Applies the favorite dialog's selection.
     *
     * Also drives the count: a video counts once toward 收藏 no matter how many folders it sits
     * in, so only the empty↔non-empty transition moves the number.
     *
     * Refuses to run until the baseline is known ([favReady]): diffing against an empty or stale
     * `favInitial` would add the video to folders it is already in, or fail to remove it at all.
     */
    fun confirmFav() {
        if (!favReady) {
            // Nothing to submit yet (still loading, or the load failed). Keep the dialog open so
            // the user sees the reason rather than a silent no-op.
            if (!favFoldersLoading) notice = "收藏夹还没加载出来，稍等下再试"
            return
        }
        val add = (favSelected - favInitial).toList()
        val del = (favInitial - favSelected).toList()
        if (add.isEmpty() && del.isEmpty()) {
            closeFavDialog()
            return
        }
        val wasFavorite = favorited
        runAction {
            ServiceLocator.api.favDeal(aid, addIds = add, delIds = del)
            favInitial = favSelected
            favorited = favSelected.isNotEmpty()
            LikeStore.setFavourited(videoKey, favorited)
            if (!wasFavorite && favorited) favCount += 1
            if (wasFavorite && !favorited) favCount = (favCount - 1).coerceAtLeast(0L)
            closeFavDialog()
        }
    }

    /** One-tap 取消收藏: removes the video from every folder without opening the dialog. */
    fun removeFromAllFolders() {
        val del = favInitial.toList()
        if (del.isEmpty()) {
            closeFavDialog()
            return
        }
        runAction {
            ServiceLocator.api.favDeal(aid, addIds = emptyList(), delIds = del)
            favInitial = emptySet()
            favSelected = emptySet()
            favorited = false
            LikeStore.setFavourited(videoKey, false)
            favCount = (favCount - 1).coerceAtLeast(0L)
            closeFavDialog()
        }
    }

    /**
     * 投币.
     *
     * **`multiply` is how many coins this call adds, not the running total.** That distinction cost
     * several rounds: sending `multiply=1` twice really does put two coins on the video, and the
     * earlier code treated the value as a total — so after the second gift the local count stayed
     * at 1 while the account had 2, the button stayed enabled, and the third tap only found out by
     * hitting the server's `34005 超过投币上限`.
     *
     * The cap is two per video, so what can still be given is `2 - alreadyGiven`, and the dialog
     * only offers that.
     */
    fun openCoinDialog() {
        if (busy) return
        if (myCoins >= MAX_COINS_PER_VIDEO) {
            notice = "这个视频最多投 ${MAX_COINS_PER_VIDEO} 枚硬币，已经投满了"
            return
        }
        // Default to one coin — the common case — and never more than what is still allowed.
        coinGift = 1
        coinAlsoLike = likeState != LikeState.LIKED
        showCoinDialog = true
    }

    fun confirmCoin() {
        val remaining = (MAX_COINS_PER_VIDEO - myCoins).coerceAtLeast(0)
        if (remaining <= 0) {
            showCoinDialog = false
            notice = "这个视频最多投 ${MAX_COINS_PER_VIDEO} 枚硬币，已经投满了"
            return
        }
        // "how many to add now", clamped to what is still allowed
        val add = coinGift.coerceIn(1, remaining)
        val willLike = coinAlsoLike && likeState != LikeState.LIKED
        runAction {
            runCatching {
                ServiceLocator.api.coinVideo(videoKey, multiply = add, alsoLike = coinAlsoLike)
            }.onFailure { error ->
                // 34005 means the account already has the cap on this video — often because coins
                // were given from the official client. Adopt the cap instead of reporting a
                // failure, so the button settles on 已投满 rather than looking broken.
                if (error is BiliApiException && error.code == COIN_ALREADY_AT_LIMIT) {
                    myCoins = MAX_COINS_PER_VIDEO
                    showCoinDialog = false
                    notice = "这个视频最多投 ${MAX_COINS_PER_VIDEO} 枚硬币，已经投满了"
                    return@runAction
                }
                throw error
            }
            // The gift is additive, so both the total shown to the user and the account's own
            // count move by exactly `add`.
            coinCount += add
            myCoins = (myCoins + add).coerceAtMost(MAX_COINS_PER_VIDEO)
            if (willLike) {
                likeState = LikeState.LIKED
                LikeStore.setLiked(videoKey, true)
                likeCount += 1
            }
            showCoinDialog = false
            android.util.Log.i(
                "CoinAction",
                "coin ok add=$add now=$myCoins remaining=${MAX_COINS_PER_VIDEO - myCoins}",
            )
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        // Three counters, evenly spaced. 稍后再看 is not here on purpose — see the KDoc above.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
        val isLiked = likeState == LikeState.LIKED
        // Feedback animation: the thumb pops when it becomes liked and shrinks back when unliked.
        //
        // A bare icon swap is easy to miss on a tap that is already answering instantly — the
        // scale makes the *change* the event, which is what "适合的反馈动画" asks for. Animated in
        // graphicsLayer so it re-rasterises instead of recomposing the whole bar.
        val likePop by animateFloatAsState(
            targetValue = if (isLiked) 1f else 0f,
            animationSpec = if (isLiked) {
                // Overshoot only on the way in: liking feels like something gained.
                spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessMedium)
            } else {
                // Unliking settles without bouncing; a rebound there reads as a glitch.
                tween(durationMillis = 160)
            },
            label = "likePop",
        )
        ActionItem(
            icon = {
                VecIcon(
                    pathData = BiliIcons.LIKE,
                    tint = if (isLiked) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                    },
                    size = 22.dp,
                    viewBox = BiliIcons.LIKE_VIEWBOX,
                    modifier = Modifier.graphicsLayer {
                        // 0 → 1 maps to 1.0× → 1.22×; the spring overshoot naturally carries it
                        // a little past 1.22 and back, which is the "pop".
                        val scale = 1f + 0.22f * likePop
                        scaleX = scale
                        scaleY = scale
                    },
                )
            },
            label = countLabel(likeCount),
            active = isLiked,
            // Never disabled: 点赞 settles on its own coroutine, so an undo tap is never swallowed.
            enabled = true,
            onClick = { toggleLike() },
        )
            ActionItem(
                icon = {
                    CoinIcon(
                        tint = if (myCoins > 0) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        size = 22.dp,
                        filled = myCoins > 0,
                    )
                },
                label = if (myCoins >= MAX_COINS_PER_VIDEO) "已投满" else countLabel(coinCount),
                active = myCoins > 0,
                // Disabled at the cap: opening a dialog that can only offer nothing is worse than
                // a button that plainly reads 已投满.
                enabled = !busy && myCoins < MAX_COINS_PER_VIDEO,
                onClick = { openCoinDialog() },
            )
            ActionItem(
                icon = {
                    // Same pop as 点赞: 收藏 is the other "I meant this" action, and a bare icon
                    // swap was equally easy to miss.
                    val favPop by animateFloatAsState(
                        targetValue = if (favorited) 1f else 0f,
                        animationSpec = if (favorited) {
                            spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessMedium)
                        } else {
                            tween(durationMillis = 160)
                        },
                        label = "favPop",
                    )
                    FavouriteIcon(
                        tint = if (favorited) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        size = 22.dp,
                        filled = favorited,
                        modifier = Modifier.graphicsLayer {
                            val scale = 1f + 0.22f * favPop
                            scaleX = scale
                            scaleY = scale
                        },
                    )
                },
                label = countLabel(favCount),
                active = favorited,
                enabled = !busy,
                onClick = { openFavDialog() },
            )
            // 稍后再看 is a fourth counter-shaped slot: a private toggle with no public number.
            // It gets the clock glyph and text instead of a count, so it reads as a switch next to
            // three statistics rather than as a fourth statistic that failed to load.
            ActionItem(
                icon = {
                    ClockIcon(
                        tint = if (inToView) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        size = 22.dp,
                    )
                },
                label = if (inToView) "已加入" else "稍后",
                active = inToView,
                enabled = !busy,
                onClick = { toggleToView() },
            )
        }


        // Only failures get a line here.
        //
        // Every successful action used to print its own sentence ("已点赞 · 再点一次取消",
        // "已投 1 枚硬币", …) under the bar. That is noise: the icon and the count already changed,
        // and a permanent status line under four buttons made the whole intro pane feel like a
        // log. Errors are the only thing the user cannot see from the buttons themselves.
        notice?.let { text ->
            Text(
                text = text,
                color = MaterialTheme.colorScheme.error,
                fontSize = 11.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                textAlign = TextAlign.Center,
            )
        }
    }

    if (showFavDialog) {
        AlertDialog(
            // Outside tap / back: discard the edits, do not leave them for the next opening.
            onDismissRequest = { closeFavDialog() },
            title = { Text("收藏到", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
            text = {
                if (favFoldersLoading) {
                    BouncingDots()
                } else if (favFolders.isEmpty()) {
                    Text("没有可用的收藏夹", fontSize = 12.sp)
                } else {
                    Column {
                        favFolders.take(12).forEach { folder ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        favSelected = if (folder.id in favSelected) {
                                            favSelected - folder.id
                                        } else {
                                            favSelected + folder.id
                                        }
                                    }
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = folder.id in favSelected,
                                    onCheckedChange = { checked ->
                                        favSelected = if (checked) {
                                            favSelected + folder.id
                                        } else {
                                            favSelected - folder.id
                                        }
                                    },
                                )
                                Text(
                                    text = "${folder.title} (${folder.mediaCount})",
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { confirmFav() },
                    // Nothing can be submitted before the baseline is known: the diff would be
                    // computed against an empty or stale `favInitial`.
                    enabled = favReady,
                ) { Text("确定") }
            },
            dismissButton = {
                // 取消收藏 is a first-class action here, not a hidden long-press: having to untick
                // every folder one by one to undo a favorite is the kind of thing that makes a
                // feature feel read-only.
                if (favInitial.isNotEmpty()) {
                    TextButton(onClick = { removeFromAllFolders() }) {
                        Text("取消收藏", color = MaterialTheme.colorScheme.error)
                    }
                } else {
                    TextButton(onClick = { closeFavDialog() }) { Text("关闭") }
                }
            },
        )
    }

    if (showCoinDialog) {
        AlertDialog(
            onDismissRequest = { showCoinDialog = false },
            title = { Text("投币", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    // The choice is "how many to give now", because that is what `multiply` means.
                    // What is still allowed is `2 - alreadyGiven`, so a video with one coin in
                    // offers exactly one option.
                    val remaining = (MAX_COINS_PER_VIDEO - myCoins).coerceAtLeast(0)
                    Text(
                        text = when {
                            myCoins <= 0 -> "每个视频最多投 ${MAX_COINS_PER_VIDEO} 枚硬币"
                            else -> "已投过 $myCoins 枚，还能再投 $remaining 枚"
                        },
                        fontSize = 11.sp,
                    )
                    Row(
                        modifier = Modifier.padding(top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        (1..remaining).forEach { count ->
                            Text(
                                text = "$count 枚",
                                color = if (coinGift == count) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                fontSize = 13.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (coinGift == count) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant
                                        },
                                    )
                                    .clickable { coinGift = count }
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .clickable { coinAlsoLike = !coinAlsoLike },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = coinAlsoLike, onCheckedChange = { coinAlsoLike = it })
                        Text("同时点赞", fontSize = 13.sp)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { confirmCoin() }) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { showCoinDialog = false }) { Text("取消") }
            },
        )
    }
}

/**
 * One column of the counter row: icon, count underneath, tinted while active.
 *
 * The whole column is the tap target (not just the icon): the labels are small, and a 22dp icon
 * alone is below the comfortable touch size.
 */
@Composable
private fun ActionItem(
    icon: @Composable () -> Unit,
    label: String,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .pressScale(interaction)
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        icon()
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            color = if (active) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            fontSize = 10.sp,
            fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

/** `1.2万`-style count; an unknown (0) counter still renders, because 0 is a real value. */
private fun countLabel(count: Long): String = if (count <= 0) "0" else formatCount(count)

/** Bilibili's hard cap: at most two coins per video (a third is refused with `34005`). */
private const val MAX_COINS_PER_VIDEO = 2

/** `34005 超过投币上限` — the video already has the maximum coins from this account. */
private const val COIN_ALREADY_AT_LIMIT = 34005
