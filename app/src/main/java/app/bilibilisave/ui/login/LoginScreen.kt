package app.bilibilisave.ui.login

import android.graphics.Bitmap
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bilibilisave.core.model.QrLoginPhase
import app.bilibilisave.core.model.QrPollData
import app.bilibilisave.data.AccountStore
import app.bilibilisave.di.ServiceLocator
import app.bilibilisave.ui.motion.LocalMotion
import app.bilibilisave.ui.motion.Motion
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val POLL_INTERVAL_MS = 2000L

/** Consecutive poll failures tolerated before the screen reports an error. */
private const val MAX_POLL_FAILURES = 3

private const val TAG = "BiliLogin"

/**
 * Web QR-code login.
 *
 * The QR content is a plain `https://www.bilibili.com/...` URL, so the Bilibili mobile app can
 * scan it directly. Polling continues until the server reports success, expiry, or the user
 * leaves the screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoginScreen(
    onBack: () -> Unit,
    onLoggedIn: () -> Unit,
) {
    // Same reason as the space screen: keep the system back button inside the app.
    BackHandler(onBack = onBack)

    val api = ServiceLocator.api
    val motion = LocalMotion.current
    var phase by remember { mutableStateOf(QrLoginPhase.LOADING) }
    var qrBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var detail by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }

    LaunchedEffect(attempt) {
        phase = QrLoginPhase.LOADING
        qrBitmap = null
        detail = ""

        val generated = runCatching { api.qrGenerate() }.getOrElse { error ->
            phase = QrLoginPhase.ERROR
            detail = error.message ?: "网络异常"
            return@LaunchedEffect
        }

        qrBitmap = withContext(Dispatchers.Default) { generateQrBitmap(generated.url, 640) }
        if (qrBitmap == null) {
            phase = QrLoginPhase.ERROR
            detail = "二维码生成失败"
            return@LaunchedEffect
        }
        phase = QrLoginPhase.WAITING

        var failures = 0
        while (true) {
            delay(POLL_INTERVAL_MS)
            val poll = runCatching { api.qrPoll(generated.qrcodeKey) }.getOrElse { error ->
                // A single network hiccup must not kill the QR code, but a persistent failure
                // has to surface instead of waiting forever.
                Log.w(TAG, "poll failed", error)
                failures++
                detail = error.message.orEmpty()
                if (failures >= MAX_POLL_FAILURES) {
                    phase = QrLoginPhase.ERROR
                    detail = "轮询登录状态失败：${error.message ?: "网络异常"}"
                    return@LaunchedEffect
                }
                null
            } ?: continue

            failures = 0
            Log.i(TAG, "poll code=${poll.code} msg=${poll.message} urlLen=${poll.url.length}")

            when (poll.code) {
                QrPollData.SUCCESS -> {
                    // Cookies arrive as query parameters on the redirect URL; `saveFromResponse`
                    // cannot help because that hop is on `passport.biligame.com`. `nav` is the
                    // authoritative check, so a bare "we stored something" is not enough.
                    val applied = api.applyLoginCookies(poll.url)
                    api.ensureAuth()
                    var nav = api.navInfo()
                    if (nav?.isLogin != true) {
                        // The session cookie may land a beat after the poll reports success.
                        delay(900)
                        nav = api.navInfo()
                    }
                    if (nav?.isLogin == true) {
                        AccountStore.updateFromNav(nav)
                        phase = QrLoginPhase.SUCCESS
                        detail = nav.uname
                        onLoggedIn()
                    } else {
                        phase = QrLoginPhase.ERROR
                        detail = if (applied) {
                            "已拿到 Cookie，但服务器未确认登录，请重试"
                        } else {
                            "未能获取登录 Cookie"
                        }
                        Log.w(
                            TAG,
                            "login not confirmed: applied=$applied navLogin=${nav?.isLogin} " +
                                "cookies=${ServiceLocator.cookieJar.snapshot().keys}",
                        )
                    }
                    return@LaunchedEffect
                }

                QrPollData.SCANNED_NOT_CONFIRMED -> {
                    phase = QrLoginPhase.SCANNED
                    detail = ""
                }

                QrPollData.EXPIRED -> {
                    phase = QrLoginPhase.EXPIRED
                    detail = ""
                    return@LaunchedEffect
                }

                QrPollData.NOT_SCANNED -> {
                    phase = QrLoginPhase.WAITING
                    detail = ""
                }

                else -> {
                    phase = QrLoginPhase.ERROR
                    detail = poll.message.ifBlank { "登录失败（${poll.code}）" }
                    return@LaunchedEffect
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("扫码登录", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Text("←", fontSize = 20.sp, color = MaterialTheme.colorScheme.onBackground)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(16.dp))
            Text(
                text = "使用「哔哩哔哩」App 扫描二维码",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = "扫码后请在手机上点击确认登录",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp),
            )

            Spacer(Modifier.height(24.dp))

            QrPanel(phase = phase, bitmap = qrBitmap)

            Spacer(Modifier.height(20.dp))

            StatusLine(phase = phase, detail = detail)

            Spacer(Modifier.height(24.dp))

            // Retry / "waiting for confirmation" swap with a size change, so both go through
            // AnimatedVisibility rather than a `when` that made the page jump a row.
            AnimatedVisibility(
                visible = phase == QrLoginPhase.EXPIRED || phase == QrLoginPhase.ERROR,
                enter = expandVertically(motion.tweenSpec(Motion.Expand)) + fadeIn(motion.tweenSpec(Motion.Standard)),
                exit = shrinkVertically(motion.tweenSpec(Motion.Standard)) + fadeOut(motion.tweenSpec(Motion.Quick)),
            ) {
                Button(onClick = { attempt++ }) { Text("重新生成二维码") }
            }

            AnimatedVisibility(
                visible = phase == QrLoginPhase.SCANNED,
                enter = expandVertically(motion.tweenSpec(Motion.Expand)) + fadeIn(motion.tweenSpec(Motion.Standard)),
                exit = shrinkVertically(motion.tweenSpec(Motion.Standard)) + fadeOut(motion.tweenSpec(Motion.Quick)),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "已扫码，等待手机确认…",
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 12.sp,
                    )
                }
            }

            Spacer(Modifier.height(32.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                        shape = RoundedCornerShape(10.dp),
                    )
                    .padding(14.dp),
            ) {
                Text(
                    text = "登录后可以：",
                    color = MaterialTheme.colorScheme.onBackground,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
                listOf(
                    "1080P / 高码率清晰度（未登录只能拿到 480P 以下）",
                    "个性化推荐流与「不感兴趣」同步到账号",
                    "观看历史、收藏、弹幕发送（后续里程碑）",
                ).forEach { line ->
                    Text(
                        text = "· $line",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }

            Text(
                text = "登录凭据仅保存在本机（SharedPreferences），不上传任何服务器。",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 16.dp, bottom = 24.dp),
            )
        }
    }
}

private enum class QrPanelState { LOADING, QR, SUCCESS, ERROR }

/**
 * The white QR card. The four states cross-fade instead of swapping in place: fetching the code,
 * showing it, the expiry veil and the success tick are the same object changing, and a hard cut
 * made the card flash white between states.
 */
@Composable
private fun QrPanel(phase: QrLoginPhase, bitmap: ImageBitmap?) {
    val motion = LocalMotion.current
    val state = when {
        bitmap != null && phase != QrLoginPhase.SUCCESS -> QrPanelState.QR
        phase == QrLoginPhase.SUCCESS -> QrPanelState.SUCCESS
        phase == QrLoginPhase.ERROR -> QrPanelState.ERROR
        else -> QrPanelState.LOADING
    }
    // The bitmap is captured together with the state so an exit animation keeps drawing the code
    // that was on screen instead of the new (null) one.
    Crossfade(
        targetState = state to bitmap,
        animationSpec = motion.tweenSpec(Motion.Standard, easing = Motion.Eased),
        label = "qrPanel",
    ) { (current, code) ->
        Box(
            modifier = Modifier
                .size(240.dp)
                .background(Color.White, RoundedCornerShape(12.dp))
                .border(
                    1.dp,
                    MaterialTheme.colorScheme.outline.copy(alpha = 0.3f),
                    RoundedCornerShape(12.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            when (current) {
                QrPanelState.QR -> {
                    if (code != null) {
                        Image(
                            bitmap = code,
                            contentDescription = "登录二维码",
                            modifier = Modifier.fillMaxSize().padding(12.dp),
                            contentScale = ContentScale.Fit,
                        )
                    }
                    AnimatedVisibility(
                        visible = phase == QrLoginPhase.EXPIRED,
                        enter = fadeIn(motion.tweenSpec(Motion.Standard)),
                        exit = fadeOut(motion.tweenSpec(Motion.Quick)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.6f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("已失效", color = Color.White, fontSize = 14.sp)
                        }
                    }
                }

                QrPanelState.SUCCESS -> {
                    val pop = remember { androidx.compose.animation.core.Animatable(0.6f) }
                    LaunchedEffect(Unit) {
                        pop.animateTo(
                            targetValue = 1f,
                            animationSpec = androidx.compose.animation.core.spring(
                                dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy,
                                stiffness = androidx.compose.animation.core.Spring.StiffnessMedium,
                            ),
                        )
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .scale(pop.value)
                            .alpha(pop.value),
                    ) {
                        Text("✓", color = Color(0xFF00A1D6), fontSize = 40.sp)
                        Text("登录成功", color = Color(0xFF18191C), fontSize = 14.sp)
                    }
                }

                QrPanelState.ERROR -> {
                    Text("加载失败", color = Color(0xFF18191C), fontSize = 13.sp)
                }

                QrPanelState.LOADING -> {
                    CircularProgressIndicator(color = Color(0xFF00A1D6))
                }
            }
        }
    }
}

@Composable
private fun StatusLine(phase: QrLoginPhase, detail: String) {
    val motion = LocalMotion.current
    val (text, color) = when (phase) {
        QrLoginPhase.LOADING -> "正在获取二维码…" to MaterialTheme.colorScheme.onSurfaceVariant
        QrLoginPhase.WAITING -> "等待扫码" to MaterialTheme.colorScheme.onSurfaceVariant
        QrLoginPhase.SCANNED -> "已扫码，请在手机上确认" to MaterialTheme.colorScheme.primary
        QrLoginPhase.SUCCESS ->
            "登录成功${if (detail.isNotBlank()) "：$detail" else ""}" to MaterialTheme.colorScheme.primary
        QrLoginPhase.EXPIRED -> "二维码已过期，请重新生成" to MaterialTheme.colorScheme.error
        QrLoginPhase.ERROR -> (detail.ifBlank { "出错了，请重试" }) to MaterialTheme.colorScheme.error
    }
    AnimatedContent(
        targetState = text to color,
        transitionSpec = {
            fadeIn(motion.tweenSpec(Motion.Standard, easing = Motion.Eased))
                .togetherWith(fadeOut(motion.tweenSpec(Motion.Quick, easing = Motion.Eased)))
        },
        label = "qrStatus",
    ) { (message, tint) ->
        Text(text = message, color = tint, fontSize = 12.sp, textAlign = TextAlign.Center)
    }
}

/** Renders the QR content to a bitmap locally; no image round-trip to Bilibili. */
private fun generateQrBitmap(content: String, sizePx: Int): ImageBitmap? = runCatching {
    val hints = mapOf(
        EncodeHintType.CHARACTER_SET to "UTF-8",
        EncodeHintType.MARGIN to 1,
    )
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
    val pixels = IntArray(sizePx * sizePx)
    for (y in 0 until sizePx) {
        val rowOffset = y * sizePx
        for (x in 0 until sizePx) {
            pixels[rowOffset + x] = if (matrix.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
    }
    Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888).asImageBitmap()
}.getOrNull()
