package app.bilibilisave.ui.player

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.bilibilisave.core.model.CommentPicture
import app.bilibilisave.media.ImageSaver
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import kotlinx.coroutines.delay

/**
 * Thumbnails of the pictures attached to one comment.
 *
 * Three at most, in the shape Bilibili uses: a single picture keeps its own aspect ratio, while
 * two or three are cropped to squares so the row height never depends on the upload. A fourth
 * picture and beyond are announced with "+N" on the last thumbnail instead of a fourth box —
 * the strip is a hint that there is something to open, not the gallery itself.
 */
@Composable
fun CommentImageStrip(
    pictures: List<CommentPicture>,
    compact: Boolean,
    onOpen: (index: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (pictures.isEmpty()) return
    val visible = pictures.take(MAX_VISIBLE_THUMBNAILS)
    Row(
        modifier = modifier.padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        visible.forEachIndexed { index, picture ->
            CommentImageThumbnail(
                picture = picture,
                compact = compact,
                single = visible.size == 1,
                hiddenCount = if (index == visible.lastIndex) pictures.size - visible.size else 0,
                onClick = { onOpen(index) },
            )
        }
    }
}

@Composable
private fun CommentImageThumbnail(
    picture: CommentPicture,
    compact: Boolean,
    single: Boolean,
    hiddenCount: Int,
    onClick: () -> Unit,
) {
    // A lone picture is shown with its real shape (clamped by `aspectRatio`) and gets a taller box
    // when it is portrait — image comments are usually phone screenshots, and a 108dp-wide sliver
    // of one is unrecognisable. A row of two or three is cropped to squares so the row height
    // never depends on the upload. Fixed sizes keep the comment list from relaying out when
    // thumbnails arrive one by one.
    val aspect = picture.aspectRatio
    val height = when {
        single -> when {
            compact && aspect >= 1f -> 78.dp
            compact -> 116.dp
            aspect >= 1f -> 108.dp
            else -> 150.dp
        }

        compact -> 60.dp
        else -> 76.dp
    }
    val width = if (single) {
        (height * aspect).coerceIn(if (compact) 64.dp else 72.dp, if (compact) 200.dp else 220.dp)
    } else {
        height
    }
    val context = LocalContext.current
    // Offline (or a deleted upload) the thumbnail fails. Saying so is better than an empty grey
    // box: a cached comment page keeps the picture *reference* but not the bytes.
    var failed by remember(picture.imgSrc) { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .size(width, height)
            .clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
    ) {
        AsyncImage(
            model = ImageRequest.Builder(context).data(picture.url).build(),
            contentDescription = "评论图片",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
            onSuccess = { failed = false },
            onError = { failed = true },
        )
        if (failed) {
            Text(
                text = "图片未加载",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 9.sp,
                modifier = Modifier.align(Alignment.Center),
            )
        }
        if (hiddenCount > 0) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "+$hiddenCount",
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

/**
 * Full-screen picture viewer for a comment.
 *
 * A `Dialog` instead of a navigation entry: it is opened from a list row, and the player (plus its
 * audio) must stay exactly where it was underneath. [DialogProperties.usePlatformDefaultWidth] is
 * off so the black canvas covers the whole screen, and the dialog draws edge-to-edge — the top bar
 * adds the status bar inset itself.
 *
 * Two gestures are layered on purpose: pinching zooms (1×–[MAX_ZOOM]) and dragging pans the zoomed
 * picture, while a plain horizontal drag at 1× is left *unconsumed* so the pager still swipes
 * between pictures. A double tap toggles between 1× and [DOUBLE_TAP_ZOOM].
 */
@Composable
fun CommentImageViewer(
    pictures: List<CommentPicture>,
    initialIndex: Int,
    onDismiss: () -> Unit,
) {
    if (pictures.isEmpty()) return
    val context = LocalContext.current
    val pagerState = rememberPagerState(
        initialPage = initialIndex.coerceIn(0, pictures.lastIndex),
        pageCount = { pictures.size },
    )

    var saving by remember { mutableStateOf(false) }
    var savingToken by remember { mutableIntStateOf(0) }
    var savingTarget by remember { mutableStateOf<CommentPicture?>(null) }
    var awaitingPermission by remember { mutableStateOf<CommentPicture?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var messageIsError by remember { mutableStateOf(false) }

    // API 26–28 can only write to the gallery with WRITE_EXTERNAL_STORAGE. The request is made
    // lazily — i.e. when the user actually presses 保存 — not when the viewer opens.
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val picture = awaitingPermission
        awaitingPermission = null
        if (picture != null) {
            if (granted) {
                savingTarget = picture
                savingToken++
            } else {
                message = "没有存储权限，无法保存"
                messageIsError = true
            }
        }
    }

    // A separate effect (keyed by the token, not by the picture) so pressing 保存 twice cannot
    // cancel the first download mid-flight: while a save runs the control is disabled anyway.
    LaunchedEffect(savingToken) {
        if (savingToken == 0) return@LaunchedEffect
        val url = savingTarget?.url ?: return@LaunchedEffect
        saving = true
        val outcome = ImageSaver.save(context, url)
        saving = false
        when (outcome) {
            is ImageSaver.Outcome.Saved -> {
                message = "已保存到相册 · ${ImageSaver.ALBUM}"
                messageIsError = false
            }

            is ImageSaver.Outcome.Failed -> {
                message = outcome.reason
                messageIsError = true
            }
        }
    }

    LaunchedEffect(message) {
        if (message == null) return@LaunchedEffect
        delay(2600)
        message = null
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                ZoomableCommentImage(
                    url = pictures[page].url,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Black.copy(alpha = 0.65f), Color.Transparent),
                        ),
                    )
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "关闭",
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Text(
                    text = "${pagerState.currentPage + 1} / ${pictures.size}",
                    color = Color.White,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f),
                )
                val current = pictures.getOrNull(pagerState.currentPage)
                SavePictureAction(
                    saving = saving,
                    enabled = current?.url != null,
                    onClick = {
                        val picture = current
                        if (picture != null && !saving) {
                            if (ImageSaver.hasPermission(context)) {
                                savingTarget = picture
                                savingToken++
                            } else {
                                awaitingPermission = picture
                                permissionLauncher.launch(ImageSaver.permission())
                            }
                        }
                    },
                )
            }

            message?.let { text ->
                Text(
                    text = text,
                    color = Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(bottom = 32.dp)
                        .clip(RoundedCornerShape(50))
                        .background(
                            if (messageIsError) {
                                MaterialTheme.colorScheme.error.copy(alpha = 0.92f)
                            } else {
                                Color.Black.copy(alpha = 0.72f)
                            },
                        )
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun SavePictureAction(saving: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(50))
            .background(Color.White.copy(alpha = if (enabled && !saving) 0.18f else 0.08f))
            .clickable(enabled = enabled && !saving, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (saving) {
            CircularProgressIndicator(
                modifier = Modifier.size(12.dp),
                strokeWidth = 1.5.dp,
                color = Color.White,
            )
            Spacer(Modifier.width(6.dp))
            Text(text = "保存中", color = Color.White, fontSize = 12.sp)
        } else {
            Text(text = "保存", color = Color.White, fontSize = 12.sp)
        }
    }
}

private const val MAX_ZOOM = 4f
private const val DOUBLE_TAP_ZOOM = 2.5f
private const val MAX_VISIBLE_THUMBNAILS = 3

/**
 * One picture in the viewer: `ContentScale.Fit`, pinch/drag/double-tap as described on
 * [CommentImageViewer], with a spinner while it loads and an explicit sentence when it cannot
 * (offline, deleted upload).
 */
@Composable
private fun ZoomableCommentImage(url: String?, modifier: Modifier = Modifier) {
    var scale by remember(url) { mutableFloatStateOf(1f) }
    var offset by remember(url) { mutableStateOf(Offset.Zero) }
    var loading by remember(url) { mutableStateOf(url != null) }
    var failed by remember(url) { mutableStateOf(url == null) }

    Box(
        modifier = modifier
            .clipToBounds()
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.none { it.pressed }) break
                        val pinch = event.changes.count { it.pressed } > 1
                        val zoomChange = if (pinch) event.calculateZoom() else 1f
                        val panChange = event.calculatePan()
                        // Only claim the gesture when it is a real pinch, or a drag of an
                        // already-zoomed picture. Claiming a 1× horizontal drag here would make
                        // the pager underneath unreachable: it consumes the position changes and
                        // the viewer would be stuck on the first picture.
                        if (zoomChange == 1f && (scale <= 1f || panChange == Offset.Zero)) continue
                        event.changes.forEach { if (it.positionChanged()) it.consume() }

                        val next = (scale * zoomChange).coerceIn(1f, MAX_ZOOM)
                        scale = next
                        if (next > 1f) {
                            // Centre-anchored zoom (not centroid-anchored): the picture stays
                            // readable without the finger-exact anchoring that turns a pinch into
                            // a jump when the image is letterboxed.
                            val maxX = size.width * (next - 1f) / 2f
                            val maxY = size.height * (next - 1f) / 2f
                            offset = Offset(
                                x = (offset.x + panChange.x).coerceIn(-maxX, maxX),
                                y = (offset.y + panChange.y).coerceIn(-maxY, maxY),
                            )
                        } else {
                            offset = Offset.Zero
                        }
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            scale = DOUBLE_TAP_ZOOM
                        }
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = url?.let { ImageRequest.Builder(LocalContext.current).data(it).build() },
            contentDescription = "评论图片",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
            onLoading = {
                loading = true
                failed = false
            },
            onSuccess = {
                loading = false
                failed = false
            },
            onError = {
                loading = false
                failed = true
            },
        )
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp,
                color = Color.White.copy(alpha = 0.85f),
            )
        }
        if (failed) {
            Text(
                text = "图片加载失败（可能是离线，或图片已被删除）",
                color = Color.White.copy(alpha = 0.8f),
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 28.dp),
            )
        }
    }
}
