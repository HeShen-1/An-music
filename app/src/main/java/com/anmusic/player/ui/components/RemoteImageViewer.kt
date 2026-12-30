package com.anmusic.player.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.anmusic.player.model.WebDavEntry
import com.anmusic.player.ui.theme.AnMusicColors
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.abs

const val REMOTE_IMAGE_MIN_SCALE = 1f
const val REMOTE_IMAGE_MAX_SCALE = 5f
const val REMOTE_IMAGE_DOUBLE_TAP_SCALE = 2.5f
private const val REMOTE_IMAGE_FULL_MAX_DIM_PX = 2048
private const val REMOTE_IMAGE_SNAP_THRESHOLD = 1.02f
private val AUTH_CODE_401_REGEX = Regex("\\b401\\b")
private val RATE_LIMIT_429_REGEX = Regex("\\b429\\b")

/**
 * Clamps pan translation inside the ContentScale.Fit-rendered bitmap bounds so letterboxed
 * images of any aspect ratio cannot be dragged off-screen.
 */
fun clampImagePan(
    bitmapWidth: Int,
    bitmapHeight: Int,
    viewportWidth: Float,
    viewportHeight: Float,
    scale: Float,
    pan: Offset
): Offset {
    if (!scale.isFinite() || !pan.x.isFinite() || !pan.y.isFinite() ||
        !viewportWidth.isFinite() || !viewportHeight.isFinite()
    ) {
        return Offset.Zero
    }
    if (bitmapWidth <= 0 || bitmapHeight <= 0 || viewportWidth <= 0f || viewportHeight <= 0f) {
        return Offset.Zero
    }
    val effectiveScale = scale.coerceIn(REMOTE_IMAGE_MIN_SCALE, REMOTE_IMAGE_MAX_SCALE)
    if (effectiveScale <= 1.001f) return Offset.Zero

    val fitFactor = minOf(viewportWidth / bitmapWidth.toFloat(), viewportHeight / bitmapHeight.toFloat())
    val fittedWidth = bitmapWidth * fitFactor
    val fittedHeight = bitmapHeight * fitFactor
    val maxX = ((fittedWidth * effectiveScale - viewportWidth) / 2f).coerceAtLeast(0f)
    val maxY = ((fittedHeight * effectiveScale - viewportHeight) / 2f).coerceAtLeast(0f)
    return Offset(
        x = if (maxX == 0f) 0f else pan.x.coerceIn(-maxX, maxX),
        y = if (maxY == 0f) 0f else pan.y.coerceIn(-maxY, maxY)
    )
}

/**
 * Accumulates incremental pinch zoom without premature snapping to unity.
 */
internal fun accumulatePinchScale(currentScale: Float, zoomDelta: Float): Float {
    val safeCurrent = if (currentScale.isFinite()) {
        currentScale.coerceIn(REMOTE_IMAGE_MIN_SCALE, REMOTE_IMAGE_MAX_SCALE)
    } else {
        REMOTE_IMAGE_MIN_SCALE
    }
    if (!zoomDelta.isFinite() || zoomDelta <= 0f) return safeCurrent
    return (safeCurrent * zoomDelta).coerceIn(REMOTE_IMAGE_MIN_SCALE, REMOTE_IMAGE_MAX_SCALE)
}

/**
 * Snaps near-unity zoom cleanly back to 1x only after a pinch gesture completes.
 */
internal fun finalizePinchScale(scale: Float): Float {
    if (!scale.isFinite() || scale < REMOTE_IMAGE_SNAP_THRESHOLD) return REMOTE_IMAGE_MIN_SCALE
    return scale.coerceIn(REMOTE_IMAGE_MIN_SCALE, REMOTE_IMAGE_MAX_SCALE)
}

/**
 * Computes the next zoom scale for a double-tap gesture (1x <-> 2.5x).
 */
fun nextDoubleTapScale(
    currentScale: Float,
    zoomedScale: Float = REMOTE_IMAGE_DOUBLE_TAP_SCALE
): Float {
    if (!currentScale.isFinite()) return REMOTE_IMAGE_MIN_SCALE
    return if (currentScale > 1.05f) {
        REMOTE_IMAGE_MIN_SCALE
    } else {
        zoomedScale.coerceIn(REMOTE_IMAGE_MIN_SCALE, REMOTE_IMAGE_MAX_SCALE)
    }
}

/**
 * Returns true when a remote directory error indicates an HTTP 429 rate-limit / cooldown response
 * so the UI can instruct the user to wait briefly before retrying without falsely claiming their
 * access key or password is invalid.
 */
fun isRateLimitErrorMessage(errorMessage: String?): Boolean {
    if (errorMessage.isNullOrBlank()) return false
    val normalized = errorMessage.lowercase(Locale.ROOT)
    return RATE_LIMIT_429_REGEX.containsMatchIn(normalized) ||
        normalized.contains("too many requests") ||
        normalized.contains("尝试次数过多") ||
        normalized.contains("尝试过于频繁") ||
        normalized.contains("过于频繁") ||
        normalized.contains("稍后重试") ||
        normalized.contains("稍候重试") ||
        normalized.contains("暂时锁定")
}

/**
 * Returns true when a remote directory error indicates an authentication/key failure (HTTP 401),
 * key-related error, or missing stored credentials so users can immediately update the access key
 * or password inline without being stranded.
 * Rate-limit errors (HTTP 429), transient network errors, and unrelated HTTP errors (e.g. 404, 500)
 * return false.
 */
fun isAuthErrorMessage(errorMessage: String?): Boolean {
    if (errorMessage.isNullOrBlank()) return false
    if (isRateLimitErrorMessage(errorMessage)) return false
    val normalized = errorMessage.lowercase(Locale.ROOT)
    return AUTH_CODE_401_REGEX.containsMatchIn(normalized) ||
        normalized.contains("unauthorized") ||
        normalized.contains("未授权") ||
        normalized.contains("密钥") ||
        normalized.contains("密码错误") ||
        normalized.contains("请重新输入 webdav 密码") ||
        normalized.contains("请重新输入密码") ||
        normalized.contains("认证失败") ||
        normalized.contains("鉴权失败") ||
        normalized.contains("凭据")
}

/**
 * Lazily loads and renders an authenticated remote image thumbnail.
 * Automatically cancels in-flight loading when scrolled out of composition.
 */
@Composable
fun RemoteImageThumbnail(
    sourceId: String,
    entry: WebDavEntry,
    loadImage: suspend (String, String, Int) -> Bitmap?,
    modifier: Modifier = Modifier,
    maxDimensionPx: Int = 256,
    contentDescription: String? = entry.name
) {
    val colors = AnMusicColors.current
    val latestLoadImage by rememberUpdatedState(loadImage)
    var bitmap by remember(sourceId, entry.fullUrl, maxDimensionPx) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(sourceId, entry.fullUrl, maxDimensionPx) {
        bitmap = null
        bitmap = try {
            latestLoadImage(sourceId, entry.fullUrl, maxDimensionPx)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    Box(
        modifier = modifier.background(colors.surface),
        contentAlignment = Alignment.Center
    ) {
        val currentBitmap = bitmap
        if (currentBitmap != null && !currentBitmap.isRecycled) {
            Image(
                bitmap = currentBitmap.asImageBitmap(),
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.Image,
                contentDescription = contentDescription,
                tint = colors.textTertiary,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

private sealed interface RemoteImageLoadState {
    data object Loading : RemoteImageLoadState
    data class Ready(val bitmap: Bitmap) : RemoteImageLoadState
    data object Failed : RemoteImageLoadState
}

/**
 * Fullscreen monochrome remote image viewer overlay.
 * Uses a Compose Dialog covering system bars without altering Activity lifecycle or audio focus,
 * so background audio/mixer playback continues completely uninterrupted.
 */
@Composable
fun RemoteImageViewer(
    sourceId: String,
    images: List<WebDavEntry>,
    initialIndex: Int,
    loadImage: suspend (String, String, Int) -> Bitmap?,
    onDismiss: () -> Unit,
    sourceErrorHint: (String) -> String? = { null }
) {
    if (images.isEmpty()) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }

    val safeInitialIndex = initialIndex.coerceIn(0, images.lastIndex)
    val pagerState = rememberPagerState(initialPage = safeInitialIndex, pageCount = { images.size })
    val scope = rememberCoroutineScope()
    var showOverlay by remember { mutableStateOf(true) }
    var isCurrentPageZoomed by remember { mutableStateOf(false) }
    var isCurrentPageTransforming by remember { mutableStateOf(false) }

    LaunchedEffect(pagerState.currentPage) {
        isCurrentPageZoomed = false
        isCurrentPageTransforming = false
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 1,
                userScrollEnabled = !isCurrentPageZoomed && !isCurrentPageTransforming,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                val entry = images.getOrNull(page) ?: return@HorizontalPager
                ZoomableRemoteImagePage(
                    sourceId = sourceId,
                    entry = entry,
                    isCurrentPage = pagerState.currentPage == page,
                    loadImage = loadImage,
                    sourceErrorHint = sourceErrorHint,
                    onSingleTap = { showOverlay = !showOverlay },
                    onZoomStateChanged = { zoomed ->
                        if (pagerState.currentPage == page) {
                            isCurrentPageZoomed = zoomed
                        }
                    },
                    onTransformingChanged = { transforming ->
                        if (pagerState.currentPage == page) {
                            isCurrentPageTransforming = transforming
                        }
                    }
                )
            }

            // Top translucent monochrome bar
            AnimatedVisibility(
                visible = showOverlay,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.TopCenter)
            ) {
                val currentEntry = images[pagerState.currentPage.coerceIn(0, images.lastIndex)]
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.68f))
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MinimalIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "关闭图片查看器",
                        tint = Color.White,
                        onClick = onDismiss
                    )
                    Text(
                        text = currentEntry.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 6.dp)
                    )
                    Text(
                        text = "${pagerState.currentPage + 1} / ${images.size}",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.85f),
                        maxLines = 1,
                        modifier = Modifier.padding(end = 10.dp)
                    )
                }
            }

            // Bottom subtle prev / next controls for accessibility & one-handed navigation
            AnimatedVisibility(
                visible = showOverlay && images.size > 1,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.align(Alignment.BottomCenter)
            ) {
                val currentPage = pagerState.currentPage
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.56f))
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MinimalIconButton(
                        icon = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                        contentDescription = "上一张图片",
                        tint = Color.White,
                        iconSize = 26.dp,
                        visualSize = 38.dp,
                        containerColor = Color.White.copy(alpha = 0.12f),
                        enabled = currentPage > 0,
                        onClick = {
                            if (currentPage > 0) {
                                scope.launch { pagerState.animateScrollToPage(currentPage - 1) }
                            }
                        }
                    )
                    Text(
                        text = "${currentPage + 1} / ${images.size}",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.78f),
                        maxLines = 1
                    )
                    MinimalIconButton(
                        icon = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = "下一张图片",
                        tint = Color.White,
                        iconSize = 26.dp,
                        visualSize = 38.dp,
                        containerColor = Color.White.copy(alpha = 0.12f),
                        enabled = currentPage < images.lastIndex,
                        onClick = {
                            if (currentPage < images.lastIndex) {
                                scope.launch { pagerState.animateScrollToPage(currentPage + 1) }
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ZoomableRemoteImagePage(
    sourceId: String,
    entry: WebDavEntry,
    isCurrentPage: Boolean,
    loadImage: suspend (String, String, Int) -> Bitmap?,
    sourceErrorHint: (String) -> String?,
    onSingleTap: () -> Unit,
    onZoomStateChanged: (Boolean) -> Unit,
    onTransformingChanged: (Boolean) -> Unit
) {
    val latestLoadImage by rememberUpdatedState(loadImage)
    val latestErrorHint by rememberUpdatedState(sourceErrorHint)
    val latestSingleTap by rememberUpdatedState(onSingleTap)
    val latestZoomStateChanged by rememberUpdatedState(onZoomStateChanged)
    val latestTransformingChanged by rememberUpdatedState(onTransformingChanged)

    var loadAttempt by remember(sourceId, entry.fullUrl) { mutableIntStateOf(0) }
    var failureHint by remember(sourceId, entry.fullUrl) { mutableStateOf<String?>(null) }
    var loadState by remember(sourceId, entry.fullUrl) {
        mutableStateOf<RemoteImageLoadState>(RemoteImageLoadState.Loading)
    }
    var scale by remember(sourceId, entry.fullUrl) { mutableFloatStateOf(REMOTE_IMAGE_MIN_SCALE) }
    var pan by remember(sourceId, entry.fullUrl) { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }

    fun clampForCurrentBitmap(targetScale: Float, targetPan: Offset): Offset {
        val bmp = (loadState as? RemoteImageLoadState.Ready)?.bitmap?.takeUnless { it.isRecycled }
            ?: return Offset.Zero
        return clampImagePan(
            bitmapWidth = bmp.width,
            bitmapHeight = bmp.height,
            viewportWidth = containerSize.width.toFloat(),
            viewportHeight = containerSize.height.toFloat(),
            scale = targetScale,
            pan = targetPan
        )
    }

    LaunchedEffect(sourceId, entry.fullUrl, loadAttempt) {
        loadState = RemoteImageLoadState.Loading
        failureHint = null
        val decoded = try {
            latestLoadImage(sourceId, entry.fullUrl, REMOTE_IMAGE_FULL_MAX_DIM_PX)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        loadState = if (decoded != null && !decoded.isRecycled) {
            RemoteImageLoadState.Ready(decoded)
        } else {
            failureHint = latestErrorHint(sourceId)
            RemoteImageLoadState.Failed
        }
    }

    LaunchedEffect(isCurrentPage) {
        if (!isCurrentPage) {
            if (scale != REMOTE_IMAGE_MIN_SCALE || pan != Offset.Zero) {
                scale = REMOTE_IMAGE_MIN_SCALE
                pan = Offset.Zero
            }
            latestTransformingChanged(false)
        }
    }

    LaunchedEffect(isCurrentPage, scale) {
        if (isCurrentPage) {
            latestZoomStateChanged(scale > REMOTE_IMAGE_SNAP_THRESHOLD)
        }
    }

    LaunchedEffect(containerSize, loadState) {
        pan = if (scale <= 1.001f) {
            Offset.Zero
        } else {
            clampForCurrentBitmap(scale, pan)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
            // Outer tap detector runs AFTER inner transform detector on PointerEventPass.Main,
            // so any multipointer sequence consumed by the inner detector cancels tap recognition.
            .pointerInput(entry.fullUrl) {
                detectTapGestures(
                    onTap = { latestSingleTap() },
                    onDoubleTap = { tapOffset ->
                        if (loadState !is RemoteImageLoadState.Ready) return@detectTapGestures
                        val nextScale = nextDoubleTapScale(scale)
                        scale = nextScale
                        pan = if (nextScale <= 1.001f) {
                            Offset.Zero
                        } else {
                            val centerX = containerSize.width / 2f
                            val centerY = containerSize.height / 2f
                            val desired = Offset(
                                x = (centerX - tapOffset.x) * (nextScale - 1f),
                                y = (centerY - tapOffset.y) * (nextScale - 1f)
                            )
                            clampForCurrentBitmap(nextScale, desired)
                        }
                    }
                )
            }
            .pointerInput(entry.fullUrl) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var zoom = 1f
                    var panAccumulator = Offset.Zero
                    var pastTouchSlop = false
                    var sawMultiTouch = currentEvent.changes.count { it.pressed } > 1
                    var transformingActive = false
                    val touchSlop = viewConfiguration.touchSlop

                    if (sawMultiTouch) {
                        transformingActive = true
                        latestTransformingChanged(true)
                        currentEvent.changes.forEach { it.consume() }
                    }

                    try {
                        do {
                            val event = awaitPointerEvent()
                            val canceled = event.changes.any { it.isConsumed }
                            if (!canceled) {
                                val pointerCount = event.changes.count { it.pressed }
                                if (pointerCount > 1 && !sawMultiTouch) {
                                    sawMultiTouch = true
                                    pastTouchSlop = true
                                    if (!transformingActive) {
                                        transformingActive = true
                                        latestTransformingChanged(true)
                                    }
                                }

                                // Once multipointer ownership begins, consume all changes through release
                                // in every load state so two-finger touches never toggle the overlay or fight the pager.
                                if (sawMultiTouch) {
                                    if (loadState is RemoteImageLoadState.Ready) {
                                        val zoomChange = event.calculateZoom()
                                        val panChange = event.calculatePan()
                                        val newScale = accumulatePinchScale(scale, zoomChange)
                                        val newPan = if (newScale <= 1.001f) {
                                            Offset.Zero
                                        } else {
                                            clampForCurrentBitmap(newScale, pan + panChange)
                                        }
                                        scale = newScale
                                        pan = newPan
                                    }
                                    event.changes.forEach { it.consume() }
                                } else {
                                    val zoomChange = event.calculateZoom()
                                    val panChange = event.calculatePan()

                                    if (!pastTouchSlop) {
                                        zoom *= zoomChange
                                        panAccumulator += panChange
                                        val centroidSize = event.calculateCentroidSize(useCurrent = false)
                                        val zoomMotion = abs(1f - zoom) * centroidSize
                                        val panMotion = panAccumulator.getDistance()
                                        if (zoomMotion > touchSlop || (scale > REMOTE_IMAGE_SNAP_THRESHOLD && panMotion > touchSlop)) {
                                            pastTouchSlop = true
                                        }
                                    }

                                    if (pastTouchSlop && loadState is RemoteImageLoadState.Ready && scale > REMOTE_IMAGE_SNAP_THRESHOLD) {
                                        if (!transformingActive) {
                                            transformingActive = true
                                            latestTransformingChanged(true)
                                        }
                                        pan = clampForCurrentBitmap(scale, pan + panChange)
                                        event.changes.forEach { change ->
                                            if (change.positionChanged()) change.consume()
                                        }
                                    }
                                }
                            }
                        } while (!canceled && event.changes.any { it.pressed })
                    } finally {
                        if (sawMultiTouch) {
                            val finalized = finalizePinchScale(scale)
                            scale = finalized
                            pan = if (finalized <= REMOTE_IMAGE_MIN_SCALE) {
                                Offset.Zero
                            } else {
                                clampForCurrentBitmap(finalized, pan)
                            }
                        }
                        if (transformingActive) {
                            latestTransformingChanged(false)
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        when (val state = loadState) {
            RemoteImageLoadState.Loading -> {
                CircularProgressIndicator(
                    color = Color.White.copy(alpha = 0.85f),
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(32.dp)
                )
            }

            RemoteImageLoadState.Failed -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier.padding(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BrokenImage,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.size(36.dp)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = failureHint ?: "无法加载图片",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.85f)
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Box(
                        modifier = Modifier
                            .sizeIn(minWidth = 88.dp, minHeight = 48.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.14f))
                            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)), RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button) { loadAttempt++ }
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "重试",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White
                        )
                    }
                }
            }

            is RemoteImageLoadState.Ready -> {
                if (!state.bitmap.isRecycled) {
                    Image(
                        bitmap = state.bitmap.asImageBitmap(),
                        contentDescription = entry.name,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = pan.x
                                translationY = pan.y
                            }
                    )
                } else {
                    Spacer(modifier = Modifier.width(1.dp))
                }
            }
        }
    }
}
