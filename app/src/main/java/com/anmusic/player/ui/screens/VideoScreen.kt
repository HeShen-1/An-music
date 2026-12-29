package com.anmusic.player.ui.screens

import android.app.Activity
import android.content.Context
import android.provider.Settings
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.anmusic.player.audio.PlaybackGate
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.VideoTrackState
import com.anmusic.player.model.MediaKind
import com.anmusic.player.model.MixerUiState
import com.anmusic.player.model.TrackState
import com.anmusic.player.ui.components.AccessibleThinSlider
import com.anmusic.player.ui.components.HairlineDivider
import com.anmusic.player.ui.components.MinimalActionChip
import com.anmusic.player.ui.components.MinimalEmptyState
import com.anmusic.player.ui.components.MinimalIconButton
import com.anmusic.player.ui.components.MinimalTextControl
import com.anmusic.player.ui.components.SpeedSelectorDialog
import com.anmusic.player.ui.components.TimelineSlider
import com.anmusic.player.ui.components.formatDurationMs
import com.anmusic.player.ui.components.formatSpeed
import com.anmusic.player.ui.theme.AnMusicColors
import com.anmusic.player.ui.components.playbackStateLabel
import com.anmusic.player.viewmodel.failureMessage
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

private val VideoControlsBackground = Color(0xEB111111)

@Composable
fun VideoScreen(
    mixerState: MixerUiState,
    allMedia: List<LocalMediaItem>,
    videoPlayer: ExoPlayer?,
    isFullscreen: Boolean,
    isInPip: Boolean,
    isTouchLocked: Boolean,
    onTouchLockChanged: (Boolean) -> Unit,
    onToggleFullscreen: () -> Unit,
    onEnterPip: (() -> Unit)?,
    onOpenVideo: (LocalMediaItem) -> Unit,
    onToggleVideoPlay: () -> Unit,
    onSeekVideo: (Long) -> Unit,
    onSeekVideoBackward15s: () -> Unit,
    onSeekVideoForward15s: () -> Unit,
    onSetVideoVolume: (Int) -> Unit,
    onSetVideoSpeed: (Float) -> Unit,
    onToggleVideoMute: () -> Unit,
    onSetVideoBackgroundAudio: (Boolean) -> Unit,
    onRetryVideo: () -> PlaybackGate,
    onCloseVideo: () -> Unit,
    onToggleAudioTrackPlay: (String) -> PlaybackGate,
    onSetAudioTrackVolume: (String, Int) -> Unit,
    onToggleAudioTrackMute: (String) -> Unit,
    onToggleAudioTrackSolo: (String) -> Unit,
    onGoToMixer: () -> Unit
) {
    val colors = AnMusicColors.current
    val context = LocalContext.current
    val window = (context as? Activity)?.window
    val videoState = mixerState.videoTrack
    val media = videoState.media
    val uri = media?.uri
    val portrait = !isFullscreen && !isInPip

    var controlsVisible by rememberSaveable(uri) { mutableStateOf(true) }
    var showInVideoMixer by rememberSaveable(uri) { mutableStateOf(false) }
    var showSpeedDialog by rememberSaveable(uri) { mutableStateOf(false) }
    var showVideoSettings by rememberSaveable(uri) { mutableStateOf(false) }
    var retryError by remember(uri, videoState.errorMessage) { mutableStateOf<String?>(null) }
    var pendingGesture by remember(uri) { mutableStateOf<Pair<Long, String>?>(null) }
    var brightness by remember(uri) { mutableStateOf<Float?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var controlsFocused by remember { mutableStateOf(false) }
    var headerFocused by remember { mutableStateOf(false) }
    var gestureHudText by remember(uri) { mutableStateOf<String?>(null) }
    var interaction by remember { mutableLongStateOf(0L) }
    val accessibilityEnabled = accessibilityKeepsControlsVisible()
    val systemBrightness = remember(context, uri) {
        runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f }.getOrNull()
    }
    fun setBrightness(override: Float?) {
        brightness = override
        if (window != null) window.attributes = window.attributes.apply {
            screenBrightness = override ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }
    DisposableEffect(window, uri, lifecycle, isInPip) {
        if (isInPip) setBrightness(null)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) setBrightness(null)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            setBrightness(null)
        }
    }
    LaunchedEffect(isInPip, uri) {
        if (isInPip || uri == null) {
            showInVideoMixer = false
            showVideoSettings = false
            showSpeedDialog = false
        }
        onTouchLockChanged(false)
    }

    BackHandler(enabled = !isInPip && (showSpeedDialog || showVideoSettings || showInVideoMixer || isTouchLocked || isFullscreen)) {
        when {
            showSpeedDialog -> showSpeedDialog = false
            showVideoSettings -> showVideoSettings = false
            showInVideoMixer -> showInVideoMixer = false
            isTouchLocked -> {
                onTouchLockChanged(false)
                controlsVisible = true
                interaction++
            }
            isFullscreen -> onToggleFullscreen()
        }
    }

    val playbackLabel = playbackStateLabel(videoState.isPlaying, videoState.isBuffering, videoState.playWhenReady)
    LaunchedEffect(pendingGesture, playbackLabel) {
        val pending = pendingGesture ?: return@LaunchedEffect
        if (playbackLabel != pending.second) {
            gestureHudText = "视频 · $playbackLabel"
            pendingGesture = null
        } else {
            delay(2500)
            pendingGesture = null
        }
    }

    // Auto-hide controls in fullscreen only (in portrait controls live cleanly below the video!)
    LaunchedEffect(
        portrait, controlsVisible, videoState.isPlaying, interaction, showInVideoMixer,
        isTouchLocked, accessibilityEnabled, controlsFocused, headerFocused, showSpeedDialog, showVideoSettings, isInPip
    ) {
        if (!portrait && controlsVisible && videoState.isPlaying && !showInVideoMixer && !isTouchLocked &&
            !accessibilityEnabled && !controlsFocused && !headerFocused && !showSpeedDialog && !showVideoSettings && !isInPip
        ) {
            delay(3500)
            controlsVisible = false
        }
    }

    LaunchedEffect(gestureHudText, interaction) {
        if (gestureHudText != null) {
            delay(1100)
            gestureHudText = null
        }
    }

    if (media == null || videoPlayer == null) {
        if (isInPip) Box(Modifier.fillMaxSize().background(Color.Black))
        else LocalVideoPicker(allMedia, onOpenVideo)
        return
    }

    val latestVideo by rememberUpdatedState(videoState)
    val seek by rememberUpdatedState(onSeekVideo)
    val seekBack by rememberUpdatedState(onSeekVideoBackward15s)
    val seekForward by rememberUpdatedState(onSeekVideoForward15s)
    val setVolume by rememberUpdatedState(onSetVideoVolume)
    val togglePlay by rememberUpdatedState(onToggleVideoPlay)
    val latestWindow by rememberUpdatedState(window)
    val updateBrightness by rememberUpdatedState<(Float?) -> Unit>(::setBrightness)
    val protected = isTouchLocked || showInVideoMixer

    val canvasGestures = if (isInPip) Modifier else Modifier
        .pointerInput(uri, isTouchLocked, showInVideoMixer, portrait) {
            if (isTouchLocked || showInVideoMixer) return@pointerInput
            detectTapGestures(
                onTap = {
                    interaction++
                    if (!portrait) controlsVisible = !controlsVisible
                },
                onDoubleTap = { offset ->
                    interaction++
                    when {
                        offset.x < size.width * 0.4f -> {
                            seekBack()
                            gestureHudText = "回退 15 秒"
                        }
                        offset.x > size.width * 0.6f -> {
                            seekForward()
                            gestureHudText = "快进 15 秒"
                        }
                        else -> {
                            val previous = latestVideo
                            pendingGesture = interaction to playbackStateLabel(previous.isPlaying, previous.isBuffering, previous.playWhenReady)
                            togglePlay()
                        }
                    }
                }
            )
        }
        .pointerInput(uri, isTouchLocked, showInVideoMixer) {
            if (isTouchLocked || showInVideoMixer) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val initial = latestVideo
                val windowAtStart = latestWindow
                val currentBrightness = windowAtStart?.attributes?.screenBrightness?.takeIf { it >= 0f } ?: systemBrightness
                var slop = Offset.Zero
                val start = awaitTouchSlopOrCancellation(down.id) { change, overSlop ->
                    slop = overSlop
                    change.consume()
                } ?: return@awaitEachGesture
                val horizontal = abs(start.position.x - down.position.x) > abs(start.position.y - down.position.y)
                val leftSide = down.position.x < size.width / 2f
                val width = size.width.coerceAtLeast(1).toFloat()
                val height = size.height.coerceAtLeast(1).toFloat()
                var movement = slop
                var seekTarget: Long? = null
                fun applyMovement() {
                    interaction++
                    when {
                        horizontal && initial.durationMs > 0 -> {
                            val target = (initial.positionMs + (movement.x / width * 90_000f).toLong())
                                .coerceIn(0L, initial.durationMs)
                            seekTarget = target
                            gestureHudText = formatDurationMs(target) + " / " + formatDurationMs(initial.durationMs)
                        }
                        horizontal -> Unit
                        leftSide && windowAtStart != null && currentBrightness != null -> {
                            val target = (currentBrightness - movement.y / (height * 0.85f)).coerceIn(0.05f, 1f)
                            updateBrightness(target)
                            gestureHudText = "屏幕亮度 " + (target * 100).roundToInt() + "%"
                        }
                        !leftSide -> {
                            val volume = (initial.volumePercent - movement.y / (height * 0.85f) * 200f)
                                .roundToInt().coerceIn(0, 200)
                            setVolume(volume)
                            gestureHudText = "视频音量 " + volumeLabel(volume)
                        }
                    }
                }
                applyMovement()
                val completed = drag(start.id) { change ->
                    movement += change.position - change.previousPosition
                    change.consume()
                    applyMovement()
                }
                if (completed) seekTarget?.let(seek)
            }
        }

    val controlsModifier = Modifier.onFocusChanged { controlsFocused = it.hasFocus }.focusGroup()

    // Clean, balanced 1-row transport bar (shared cleanly by portrait & fullscreen)
    val transport: @Composable (Boolean) -> Unit = { overVideo ->
        val foreground = if (overVideo) Color.White else colors.textPrimary
        val playBg = if (overVideo) Color.White else colors.accent
        val playFg = if (overVideo) Color.Black else colors.onAccent

        Column(
            Modifier
                .fillMaxWidth()
                .then(controlsModifier)
                .then(if (overVideo) Modifier.background(VideoControlsBackground) else Modifier)
                .padding(horizontal = 16.dp, vertical = 4.dp)
        ) {
            TimelineSlider(
                mediaUri = media.uri,
                positionMs = videoState.positionMs,
                durationMs = videoState.durationMs,
                onSeek = { interaction++; onSeekVideo(it) },
                label = "视频播放进度",
                color = if (overVideo) Color.White else colors.textSecondary,
                activeColor = if (overVideo) Color.White else colors.accent,
                inactiveColor = if (overVideo) Color(0xFF929292) else colors.sliderTrack
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                MinimalTextControl("−15", modifier = Modifier.size(48.dp), compactSlot = true, textColor = foreground,
                    accessibilityLabel = "视频回退 15 秒", onClick = { interaction++; onSeekVideoBackward15s() })
                MinimalIconButton(
                    icon = if (videoState.playWhenReady) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (videoState.playWhenReady) "暂停视频" else "播放视频",
                    stateDescriptionText = playbackLabel,
                    tint = playFg, containerColor = playBg, visualSize = 32.dp,
                    onClick = { interaction++; onToggleVideoPlay() }
                )
                MinimalTextControl("+15", modifier = Modifier.size(48.dp), compactSlot = true, textColor = foreground,
                    accessibilityLabel = "视频快进 15 秒", onClick = { interaction++; onSeekVideoForward15s() })
                if (overVideo) MinimalIconButton(Icons.Rounded.Tune, "视频音量、亮度与后台播放",
                    tint = foreground, onClick = { interaction++; showVideoSettings = true })
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                MinimalTextControl(formatSpeed(videoState.speed), textColor = foreground,
                    accessibilityLabel = "调整视频倍速", accessibilityState = formatSpeed(videoState.speed),
                    onClick = { interaction++; showSpeedDialog = true })
                MinimalIconButton(Icons.Rounded.Lock, "锁屏防误触", tint = foreground,
                    onClick = { onTouchLockChanged(true) })
                MinimalIconButton(
                    icon = if (isFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                    contentDescription = if (isFullscreen) "退出全屏" else "全屏播放",
                    tint = foreground, onClick = { interaction++; onToggleFullscreen() }
                )
            }
        }
    }

    val chrome: @Composable (Boolean) -> Unit = { overVideo ->
        val foreground = if (overVideo) Color.White else colors.textPrimary
        Row(
            Modifier
                .fillMaxWidth()
                .onFocusChanged { headerFocused = it.hasFocus }
                .focusGroup()
                .then(if (overVideo) Modifier.background(VideoControlsBackground) else Modifier)
                .padding(start = 18.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = media.title,
                style = MaterialTheme.typography.titleMedium,
                color = foreground,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!protected) {
                if (overVideo && !controlsVisible) {
                    MinimalIconButton(
                        icon = Icons.Rounded.MoreHoriz,
                        contentDescription = "显示视频控制栏",
                        tint = foreground,
                        onClick = { interaction++; controlsVisible = true }
                    )
                } else {
                    MinimalIconButton(
                        icon = Icons.Rounded.Tune,
                        contentDescription = "打开后台音频混音面板",
                        tint = foreground,
                        onClick = { interaction++; showInVideoMixer = true }
                    )
                    if (onEnterPip != null) {
                        MinimalIconButton(
                            icon = Icons.Rounded.PictureInPictureAlt,
                            contentDescription = "进入画中画模式",
                            tint = foreground,
                            onClick = onEnterPip
                        )
                    }
                    MinimalIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "关闭视频",
                        tint = foreground,
                        onClick = onCloseVideo
                    )
                    if (overVideo) {
                        MinimalIconButton(
                            icon = Icons.Rounded.MoreHoriz,
                            contentDescription = "隐藏视频控制栏",
                            tint = foreground,
                            onClick = { interaction++; controlsVisible = false }
                        )
                    }
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(if (portrait) colors.background else Color.Black)) {
        Column(
            Modifier
                .fillMaxSize()
                .then(if (portrait) Modifier.verticalScroll(rememberScrollState(), enabled = !protected) else Modifier)
        ) {
            if (portrait) chrome(false)

            // Video Frame (kept in the exact same view slot across portrait/fullscreen/PiP)
            Box(
                (if (portrait) {
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(14.dp))
                } else {
                    Modifier.fillMaxSize()
                })
                    .background(Color.Black)
                    .then(canvasGestures)
            ) {
                VideoSurface(videoPlayer, Modifier.fillMaxSize())

                if (!isInPip && !showInVideoMixer) {
                    gestureHudText?.let { hud ->
                        if (!isTouchLocked) {
                            Text(
                                text = hud,
                                color = Color.White,
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(VideoControlsBackground)
                                    .padding(horizontal = 14.dp, vertical = 8.dp)
                                    .semantics { liveRegion = LiveRegionMode.Polite }
                            )
                        }
                    }

                    if (isTouchLocked) {
                        MinimalActionChip(
                            label = "解除触控锁定",
                            selected = true,
                            modifier = Modifier.align(Alignment.Center),
                            onClick = {
                                onTouchLockChanged(false)
                                controlsVisible = true
                                interaction++
                            }
                        )
                    } else if (!portrait) {
                        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                            chrome(true)
                            Spacer(Modifier.weight(1f))
                            if (controlsVisible) transport(true)
                        }
                    }
                }
            }

            // Portrait controls neatly laid out below video
            if (portrait && !protected) {
                Spacer(Modifier.height(4.dp))
                transport(false)

                Column(Modifier.padding(horizontal = 16.dp)) {
                    HairlineDivider(Modifier.padding(top = 4.dp))

                    VideoAudioControls(videoState, onSetVideoVolume, onToggleVideoMute, onSetVideoBackgroundAudio)
                    HairlineDivider()

                    // Coexisting Background Audio Section Header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "同步后台音频 (${mixerState.allAudioTracks.size})",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary
                        )
                        MinimalTextControl(
                            label = "混音台 ›",
                            emphasized = true,
                            textColor = colors.textPrimary,
                            accessibilityLabel = "打开完整混音台",
                            onClick = onGoToMixer
                        )
                    }

                    if (mixerState.allAudioTracks.isEmpty()) {
                        Text(
                            text = "当前暂无后台音频，可前往曲库添加音频或叠音与视频同听。",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(vertical = 10.dp)
                        )
                    } else {
                        mixerState.allAudioTracks.forEach { track ->
                            key(track.trackId) {
                                HairlineDivider()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = track.media.title,
                                            color = colors.textPrimary,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = formatSpeed(track.speed) + " · " + volumeLabel(track.volumePercent) +
                                                if (track.isMuted) " · 已静音" else "",
                                            color = colors.textSecondary,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    MinimalActionChip(
                                        label = "独奏",
                                        selected = track.isSolo,
                                        compact = true,
                                        accessibilityLabel = "${track.media.title} 独奏开关",
                                        toggled = track.isSolo,
                                        onClick = { onToggleAudioTrackSolo(track.trackId) }
                                    )
                                    MinimalIconButton(
                                        icon = if (track.playWhenReady) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = (if (track.playWhenReady) "暂停 " else "播放 ") + track.media.title,
                                        stateDescriptionText = playbackStateLabel(track.isPlaying, track.isBuffering, track.playWhenReady),
                                        tint = colors.textPrimary,
                                        iconSize = 20.dp,
                                        onClick = { onToggleAudioTrackPlay(track.trackId) }
                                    )
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }

        if (!isInPip && !protected) {
            val error = videoState.errorMessage
            if (error != null && !videoState.isBuffering) {
                AlertDialog(
                    onDismissRequest = onCloseVideo,
                    containerColor = colors.background,
                    title = { Text("无法播放视频", color = colors.textPrimary) },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            Text(error, color = colors.textSecondary)
                            retryError?.let { Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { retryError = onRetryVideo().failureMessage() }) { Text("重试", color = colors.textPrimary, fontWeight = FontWeight.SemiBold) }
                    },
                    dismissButton = {
                        TextButton(onClick = onCloseVideo) { Text("关闭", color = colors.textSecondary) }
                    }
                )
            } else if (videoState.isBuffering) {
                Text(
                    text = "缓冲中",
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(8.dp))
                        .background(VideoControlsBackground)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }

        if (showInVideoMixer && !isInPip && !isTouchLocked) {
            VideoMixerDrawer(
                tracks = mixerState.allAudioTracks,
                onDismiss = { showInVideoMixer = false; interaction++ },
                onTogglePlay = onToggleAudioTrackPlay,
                onSetVolume = onSetAudioTrackVolume,
                onToggleMute = onToggleAudioTrackMute,
                onToggleSolo = onToggleAudioTrackSolo
            )
        }
    }

    if (showVideoSettings && !isInPip && !protected) {
        AlertDialog(
            onDismissRequest = { showVideoSettings = false },
            title = { Text("视频控制") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    VideoAudioControls(videoState, onSetVideoVolume, onToggleVideoMute, onSetVideoBackgroundAudio)
                    val availableBrightness = brightness ?: systemBrightness
                    if (availableBrightness != null) {
                        Text("屏幕亮度")
                        AccessibleThinSlider(
                            value = availableBrightness.coerceIn(0.05f, 1f), valueRange = 0.05f..1f,
                            onValueChange = { setBrightness(it) },
                            contentDescription = "屏幕亮度", valueTextDescription = { "${(it * 100).roundToInt()}%" }
                        )
                    }
                    if (brightness != null) TextButton(onClick = { setBrightness(null) }) { Text("恢复系统亮度") }
                }
            },
            confirmButton = { TextButton(onClick = { showVideoSettings = false }) { Text("完成") } }
        )
    }

    if (showSpeedDialog && !isInPip && !protected) {
        SpeedSelectorDialog(
            currentSpeed = videoState.speed,
            onSelectSpeed = onSetVideoSpeed,
            onDismiss = { showSpeedDialog = false; interaction++ }
        )
    }
}

@Composable
private fun VideoAudioControls(
    state: VideoTrackState,
    onSetVolume: (Int) -> Unit,
    onToggleMute: () -> Unit,
    onBackgroundAudio: (Boolean) -> Unit
) {
    val colors = AnMusicColors.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        MinimalIconButton(
            icon = if (state.isMuted || state.volumePercent == 0) Icons.AutoMirrored.Rounded.VolumeOff
                else Icons.AutoMirrored.Rounded.VolumeUp,
            contentDescription = "视频静音",
            toggled = state.isMuted,
            onClick = onToggleMute
        )
        AccessibleThinSlider(
            value = state.volumePercent.toFloat(),
            valueRange = 0f..200f,
            onValueChange = { onSetVolume(it.roundToInt()) },
            contentDescription = "视频独立音量",
            valueTextDescription = { volumeLabel(it.roundToInt()) },
            unityTickValue = 100f,
            modifier = Modifier.weight(1f)
        )
        Text(if (state.isMuted) "静音" else volumeLabel(state.volumePercent),
            style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 8.dp))
    }
    HairlineDivider()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
            value = state.isBackgroundAudioEnabled, role = Role.Switch, onValueChange = onBackgroundAudio
        ), verticalAlignment = Alignment.CenterVertically
    ) {
        Text("后台继续播放此视频的声音", modifier = Modifier.weight(1f).padding(end = 8.dp), color = colors.textPrimary)
        Switch(checked = state.isBackgroundAudioEnabled, onCheckedChange = null)
    }
}

private fun volumeLabel(value: Int): String = "$value%" + if (value > 100) " 增益" else ""

@Composable
private fun accessibilityKeepsControlsVisible(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager }
    var enabled by remember(manager) { mutableStateOf(manager.isEnabled || manager.isTouchExplorationEnabled) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.AccessibilityStateChangeListener {
            enabled = manager.isEnabled || manager.isTouchExplorationEnabled
        }
        val touchListener = AccessibilityManager.TouchExplorationStateChangeListener {
            enabled = manager.isEnabled || manager.isTouchExplorationEnabled
        }
        manager.addAccessibilityStateChangeListener(listener)
        manager.addTouchExplorationStateChangeListener(touchListener)
        onDispose {
            manager.removeAccessibilityStateChangeListener(listener)
            manager.removeTouchExplorationStateChangeListener(touchListener)
        }
    }
    return enabled
}

@Composable
private fun LocalVideoPicker(allMedia: List<LocalMediaItem>, onOpenVideo: (LocalMediaItem) -> Unit) {
    val colors = AnMusicColors.current
    val videos = remember(allMedia) { allMedia.filter { it.kind == MediaKind.VIDEO } }
    Column(Modifier.fillMaxSize().background(colors.background)) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text(
                text = "视频",
                style = MaterialTheme.typography.headlineMedium,
                color = colors.textPrimary,
                modifier = Modifier.semantics { heading() }
            )
        }
        HairlineDivider()
        if (videos.isEmpty()) {
            MinimalEmptyState("暂无本地视频文件", "可以在曲库导入包含本地视频的文件夹。")
        } else {
            LazyColumn(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp)) {
                items(videos, key = { it.uri }) { item ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .clickable(role = Role.Button, onClickLabel = "播放视频") { onOpenVideo(item) }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(colors.surface),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = colors.textSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(item.title, color = colors.textPrimary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                listOf(item.formatLabel, item.folderName, formatDurationMs(item.durationMs)).joinToString(" · "),
                                color = colors.textSecondary,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    HairlineDivider()
                }
            }
        }
    }
}

@Composable
private fun VideoMixerDrawer(
    tracks: List<TrackState>,
    onDismiss: () -> Unit,
    onTogglePlay: (String) -> PlaybackGate,
    onSetVolume: (String, Int) -> Unit,
    onToggleMute: (String) -> Unit,
    onToggleSolo: (String) -> Unit
) {
    val colors = AnMusicColors.current
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(colors.background)
                .border(BorderStroke(1.dp, colors.divider), RoundedCornerShape(16.dp))
                .padding(16.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "后台音频快捷混音",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f).semantics { heading() }
                )
                MinimalTextControl(
                    label = "完成",
                    emphasized = true,
                    accessibilityLabel = "关闭页内混音抽屉",
                    onClick = onDismiss
                )
            }
            HairlineDivider(Modifier.padding(bottom = 10.dp))

            if (tracks.isEmpty()) {
                Text(
                    text = "当前没有后台音频轨。可在曲库播放音频或添加叠音。",
                    color = colors.textSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                LazyColumn(
                    Modifier.heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(tracks, key = { it.trackId }) { track ->
                        val isBoost = track.volumePercent > 100
                        var playbackError by remember(track.media.uri) { mutableStateOf<String?>(null) }
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(colors.surface)
                                .border(BorderStroke(1.dp, colors.divider), RoundedCornerShape(12.dp))
                                .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 4.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = track.media.title,
                                    color = colors.textPrimary,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                MinimalActionChip(
                                    label = "独奏",
                                    selected = track.isSolo,
                                    compact = true,
                                    accessibilityLabel = "${track.media.title} 独奏",
                                    toggled = track.isSolo,
                                    onClick = { onToggleSolo(track.trackId) }
                                )
                                MinimalIconButton(
                                    icon = if (track.playWhenReady) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = (if (track.playWhenReady) "暂停 " else "播放 ") + track.media.title,
                                    stateDescriptionText = playbackStateLabel(track.isPlaying, track.isBuffering, track.playWhenReady),
                                    tint = colors.textPrimary,
                                    iconSize = 19.dp,
                                    onClick = { playbackError = onTogglePlay(track.trackId).failureMessage() }
                                )
                            }
                            playbackError?.let {
                                Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                MinimalIconButton(
                                    icon = if (track.isMuted || track.volumePercent == 0) {
                                        Icons.AutoMirrored.Rounded.VolumeOff
                                    } else {
                                        Icons.AutoMirrored.Rounded.VolumeUp
                                    },
                                    contentDescription = (if (track.isMuted) "取消静音 " else "静音 ") + track.media.title,
                                    stateDescriptionText = if (track.isMuted) "已静音" else "未静音",
                                    tint = if (track.isMuted || isBoost) colors.boostWarning else colors.textSecondary,
                                    iconSize = 18.dp,
                                    toggled = track.isMuted,
                                    onClick = { onToggleMute(track.trackId) }
                                )
                                AccessibleThinSlider(
                                    value = track.volumePercent.toFloat(),
                                    valueRange = 0f..200f,
                                    onValueChange = { onSetVolume(track.trackId, it.roundToInt()) },
                                    contentDescription = track.media.title + " 音量",
                                    valueTextDescription = { volumeLabel(it.roundToInt()) },
                                    unityTickValue = 100f,
                                    activeTrackColor = if (isBoost) colors.boostWarning else colors.accent,
                                    thumbColor = if (isBoost) colors.boostWarning else colors.accent,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (track.isMuted) "静音" else volumeLabel(track.volumePercent),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isBoost) colors.boostWarning else colors.textSecondary,
                                    modifier = Modifier.padding(end = 6.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoSurface(player: ExoPlayer, modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            PlayerView(context).apply {
                useController = false
                keepScreenOn = true
                setEnableComposeSurfaceSyncWorkaround(true)
            }
        },
        onRelease = { it.player = null },
        update = { view -> if (view.player !== player) view.player = player }
    )
}
