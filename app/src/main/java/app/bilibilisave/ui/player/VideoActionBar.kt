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

    // Coin dialog state.
    var showCoinDialog by remember { mutableStateOf(false) }
    var coinMultiply by remember { mutableIntStateOf(1) }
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
        // Coins need their own query: `archive/relation` does expose a `coin` field, but it is the
        // viewer's own count only on some responses. `archive/coins` is the documented endpoint for
        // exactly this question (`data.multiply`, 0 when not given), so it is authoritative here.
        val given = ServiceLocator.api.archiveCoins(videoKey)
        if (given != null) {
            myCoins = given
            android.util.Log.i("CoinAction", "already given=$given for key=$videoKey")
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
        showFavDialog = true
        favFoldersLoading = true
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
                    favInitial = ids
                    favSelected = ids
                }
                .onFailure { notice = describe(it) }
            favFoldersLoading = false
        }
    }

    /**
     * Applies the favorite dialog's selection.
     *
     * Also drives the count: a video counts once toward 收藏 no matter how many folders it sits
     * in, so only the empty↔non-empty transition moves the number.
     */
    fun confirmFav() {
        val add = (favSelected - favInitial).toList()
        val del = (favInitial - favSelected).toList()
        if (add.isEmpty() && del.isEmpty()) {
            showFavDialog = false
            return
        }
        val wasFavorite = favorited
        runAction {
            ServiceLocator.api.favDeal(aid, addIds = add, delIds = del)
            favInitial = favSelected
            favorited = favSelected.isNotEmpty()
            if (!wasFavorite && favorited) favCount += 1
            if (wasFavorite && !favorited) favCount = (favCount - 1).coerceAtLeast(0L)
            showFavDialog = false

        }
    }

    /** One-tap 取消收藏: removes the video from every folder without opening the dialog. */
    fun removeFromAllFolders() {
        val del = favInitial.toList()
        if (del.isEmpty()) {
            showFavDialog = false
            return
        }
        runAction {
            ServiceLocator.api.favDeal(aid, addIds = emptyList(), delIds = del)
            favInitial = emptySet()
            favSelected = emptySet()
            favorited = false
            favCount = (favCount - 1).coerceAtLeast(0L)
            showFavDialog = false

        }
    }

    /**
     * 投币.
     *
     * `multiply` is the **total** the user wants on the video, so the dialog shows what is left
     * rather than a blank 1/2 choice:
     *
     *  - 0 given → offer 1 or 2
     *  - 1 given → offer only 1 more (the total becomes 2) and say so
     *  - 2 given → the action is disabled and the dialog is not even opened
     *
     * Bilibili's own rule is one or two coins per video; a third is refused with `34005
     * 超过投币上限`, and re-sending `multiply=1` when one is already in does nothing while still
     * answering `code=0` — which is why the button used to look like it worked but the count never
     * moved.
     */
    fun openCoinDialog() {
        if (busy) return
        if (myCoins >= MAX_COINS_PER_VIDEO) {
            notice = "这个视频已经投过 ${MAX_COINS_PER_VIDEO} 枚硬币了"
            return
        }
        // Default to the smallest remaining gift; with one already in, only 1 is possible.
        coinMultiply = 1
        coinAlsoLike = likeState != LikeState.LIKED
        showCoinDialog = true
    }

    fun confirmCoin() {
        val requested = coinMultiply.coerceIn(1, MAX_COINS_PER_VIDEO)
        // Guard in the action too, not just in the dialog: the dialog state can be stale if the
        // read-back landed while it was open.
        if (myCoins >= MAX_COINS_PER_VIDEO) {
            showCoinDialog = false
            notice = "这个视频已经投过 ${MAX_COINS_PER_VIDEO} 枚硬币了"
            return
        }
        val newlyGiven = (requested - myCoins).coerceAtLeast(0)
        val willLike = coinAlsoLike && likeState != LikeState.LIKED
        runAction {
            runCatching {
                ServiceLocator.api.coinVideo(videoKey, multiply = requested, alsoLike = coinAlsoLike)
            }.onFailure { error ->
                // 34005 means the server already considers this video at the cap (for instance the
                // coins were given from another client). Adopt that instead of reporting a failure,
                // so the button settles on "已投满" rather than looking broken.
                if (error is BiliApiException && error.code == COIN_ALREADY_AT_LIMIT) {
                    myCoins = MAX_COINS_PER_VIDEO
                    showCoinDialog = false
                    notice = "这个视频已经投过 ${MAX_COINS_PER_VIDEO} 枚硬币了"
                    return@runAction
                }
                throw error
            }
            // Never increase the displayed total by more than actually got added.
            coinCount += newlyGiven
            myCoins = maxOf(myCoins, requested)
            if (willLike) {
                likeState = LikeState.LIKED
                LikeStore.setLiked(videoKey, true)
                likeCount += 1
            }
            showCoinDialog = false
            android.util.Log.i(
                "CoinAction",
                "coin ok requested=$requested newlyGiven=$newlyGiven myCoins=$myCoins",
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
            onDismissRequest = { showFavDialog = false },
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
                TextButton(onClick = { confirmFav() }) { Text("确定") }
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
                    TextButton(onClick = { showFavDialog = false }) { Text("关闭") }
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
                    // State the *total* rather than "投入几枚": with one coin already in the total
                    // is always 2, and offering a free 1/2 choice would let the user pick a value
                    // the server refuses.
                    Text(
                        text = when {
                            myCoins <= 0 -> "每个视频最多投 ${MAX_COINS_PER_VIDEO} 枚硬币"
                            else -> "已投过 $myCoins 枚，还可再投 " +
                                "${MAX_COINS_PER_VIDEO - myCoins} 枚（合计 $MAX_COINS_PER_VIDEO 枚）"
                        },
                        fontSize = 11.sp,
                    )
                    Row(
                        modifier = Modifier.padding(top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // Only totals that are still allowed: 1 coin means "1 枚 more" is the only
                        // legal choice.
                        val choices = (myCoins + 1..MAX_COINS_PER_VIDEO).toList()
                        choices.forEach { total ->
                            val label = if (myCoins > 0) "共 $total 枚" else "$total 枚"
                            Text(
                                text = label,
                                color = if (coinMultiply == total) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                fontSize = 13.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (coinMultiply == total) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.surfaceVariant
                                        },
                                    )
                                    .clickable { coinMultiply = total }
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
