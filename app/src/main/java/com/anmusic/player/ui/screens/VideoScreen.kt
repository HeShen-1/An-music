package com.anmusic.player.ui.screens

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.provider.Settings
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.anmusic.player.audio.PlaybackGate
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.LoopMode
import com.anmusic.player.model.MediaKind
import com.anmusic.player.model.MediaStat
import com.anmusic.player.model.MixerUiState
import com.anmusic.player.model.Playlist
import com.anmusic.player.model.TrackState
import com.anmusic.player.model.VideoResizeMode
import com.anmusic.player.model.VideoSortMode
import com.anmusic.player.model.VideoTrackState
import com.anmusic.player.subtitle.OnlineSubtitleCandidate
import com.anmusic.player.subtitle.SrtParser
import com.anmusic.player.ui.components.AccessibleThinSlider
import com.anmusic.player.ui.components.HairlineDivider
import com.anmusic.player.ui.components.MAX_OVERLAY_TRACKS
import com.anmusic.player.ui.components.MinimalActionChip
import com.anmusic.player.ui.components.MinimalEmptyState
import com.anmusic.player.ui.components.MinimalIconButton
import com.anmusic.player.ui.components.MinimalTextControl
import com.anmusic.player.ui.components.OverlayCapacityDecision
import com.anmusic.player.ui.components.SpeedSelectorDialog
import com.anmusic.player.ui.components.TimelineSlider
import com.anmusic.player.ui.components.VideoThumbnail
import com.anmusic.player.ui.components.formatDurationMs
import com.anmusic.player.ui.components.formatSpeed
import com.anmusic.player.ui.components.planOverlayBatch
import com.anmusic.player.ui.components.playbackStateLabel
import com.anmusic.player.ui.theme.AnMusicColors
import com.anmusic.player.viewmodel.VideoSubtitleUiState
import com.anmusic.player.viewmodel.failureMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private val VideoHudBackground = Color(0xD9111111)
private val VideoTopGradient = Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent))
private val VideoBottomGradient = Brush.verticalGradient(listOf(Color.Transparent, Color(0xD6000000)))
private val VideoBadgeBackground = Color(0xB3000000)

private const val DOUBLE_TAP_MIN_INTERVAL_MS = 40L

internal data class PendingTapRecord(
    val x: Float,
    val y: Float,
    val upTimeMs: Long
)

internal enum class CanvasGestureKind {
    NONE,
    HORIZONTAL_SEEK,
    VERTICAL_BRIGHTNESS,
    VERTICAL_VOLUME,
    LONG_PRESS_SPEED
}

internal fun isDoubleTapCandidate(
    previousTap: PendingTapRecord?,
    downX: Float,
    downY: Float,
    downTimeMs: Long,
    minIntervalMs: Long = DOUBLE_TAP_MIN_INTERVAL_MS,
    maxIntervalMs: Long = 300L,
    maxDistancePx: Float = 96f
): Boolean {
    val prev = previousTap ?: return false
    val dt = downTimeMs - prev.upTimeMs
    if (dt < minIntervalMs || dt > maxIntervalMs) return false
    val dx = downX - prev.x
    val dy = downY - prev.y
    return (dx * dx + dy * dy) <= (maxDistancePx * maxDistancePx)
}

internal fun classifyDragGesture(
    downX: Float,
    totalDx: Float,
    totalDy: Float,
    canvasWidth: Float,
    touchSlopPx: Float,
    pointerCount: Int
): CanvasGestureKind {
    if (pointerCount != 1) return CanvasGestureKind.NONE
    val distSq = totalDx * totalDx + totalDy * totalDy
    if (distSq <= touchSlopPx * touchSlopPx) return CanvasGestureKind.NONE
    return if (abs(totalDx) > abs(totalDy)) {
        CanvasGestureKind.HORIZONTAL_SEEK
    } else if (downX < canvasWidth / 2f) {
        CanvasGestureKind.VERTICAL_BRIGHTNESS
    } else {
        CanvasGestureKind.VERTICAL_VOLUME
    }
}

internal fun isCanvasOverlayToggleKey(key: Key): Boolean =
    key == Key.Enter || key == Key.NumPadEnter || key == Key.DirectionCenter || key == Key.Spacebar

/**
 * Normalizes a raw `Settings.System.SCREEN_BRIGHTNESS` reading against the device's configured
 * maximum brightness (`config_screenBrightnessSettingMaximum`, e.g. 255, 2047, 4095, or 10000).
 * Always returns a bounded value in `0.05f..1f`. Falls back to `0.5f` when the device reports a
 * raw brightness above 255 without a valid high-range maximum so brightness gestures never stall.
 */
internal fun normalizeSystemBrightness(raw: Int, configuredMax: Int): Float {
    if (raw <= 0) return 0.05f
    val knownMax = configuredMax.takeIf { it > 0 }
    if (knownMax == null) {
        return if (raw > 255) 0.5f else (raw.toFloat() / 255f).coerceIn(0.05f, 1f)
    }
    if (knownMax <= 255 && raw > 255) {
        return 0.5f
    }
    return (raw.toFloat() / knownMax.toFloat()).coerceIn(0.05f, 1f)
}

enum class VideoOrientationFilter(val label: String) {
    ALL("全部"),
    PORTRAIT("竖屏"),
    LANDSCAPE("横屏")
}

enum class VideoDurationFilter(val label: String) {
    ALL("全部时长"),
    SHORT("<3分"),
    MEDIUM("3–20分"),
    LONG(">20分")
}

internal fun filterAndSortVideos(
    videos: List<LocalMediaItem>,
    orientation: VideoOrientationFilter,
    duration: VideoDurationFilter,
    folderPath: String?,
    sortMode: VideoSortMode,
    playCountOf: (String) -> Int
): List<LocalMediaItem> {
    val filtered = videos.filter { item ->
        val matchOrientation = when (orientation) {
            VideoOrientationFilter.ALL -> true
            VideoOrientationFilter.PORTRAIT -> item.isPortraitVideo
            VideoOrientationFilter.LANDSCAPE -> item.isLandscapeVideo
        }
        val matchDuration = when (duration) {
            VideoDurationFilter.ALL -> true
            VideoDurationFilter.SHORT -> item.durationMs < 3 * 60_000L
            VideoDurationFilter.MEDIUM -> item.durationMs in (3 * 60_000L)..(20 * 60_000L)
            VideoDurationFilter.LONG -> item.durationMs > 20 * 60_000L
        }
        val matchFolder = folderPath == null || item.folderPath == folderPath
        matchOrientation && matchDuration && matchFolder
    }
    return when (sortMode) {
        VideoSortMode.RECENT_MODIFIED -> filtered.sortedByDescending { it.dateModifiedSec }
        VideoSortMode.LONGEST_DURATION -> filtered.sortedByDescending { it.durationMs }
        VideoSortMode.LARGEST_SIZE -> filtered.sortedByDescending { it.sizeBytes }
        VideoSortMode.LEAST_PLAYED -> filtered.sortedWith(
            compareBy<LocalMediaItem>(
                { playCountOf(it.uri) },
                { it.title.lowercase(Locale.getDefault()) }
            )
        )
    }
}

internal fun videoSpecBadge(item: LocalMediaItem): String? {
    val orientationTag = when {
        item.isPortraitVideo -> "竖屏"
        item.isLandscapeVideo -> "横屏"
        else -> null
    }
    val resTag = item.resolutionLabel.takeIf { it.isNotBlank() }
    return listOfNotNull(orientationTag, resTag).takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

@OptIn(UnstableApi::class)
internal fun toPlayerResizeMode(mode: VideoResizeMode): Int = when (mode) {
    VideoResizeMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
    VideoResizeMode.ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    VideoResizeMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_FILL
}

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
fun VideoScreen(
    mixerState: MixerUiState,
    subtitleState: VideoSubtitleUiState = VideoSubtitleUiState(),
    allMedia: List<LocalMediaItem>,
    playlists: List<Playlist>,
    mediaStats: Map<String, MediaStat>,
    tagsByUri: Map<String, List<String>> = emptyMap(),
    aliases: Map<String, String> = emptyMap(),
    getStatFor: (String) -> MediaStat?,
    onOpenVideoStats: () -> Unit = {},
    videoPlayer: ExoPlayer?,
    isFullscreen: Boolean,
    isFullscreenLandscape: Boolean,
    isInPip: Boolean,
    isTouchLocked: Boolean,
    onTouchLockChanged: (Boolean) -> Unit,
    onToggleFullscreen: () -> Unit,
    onRotateFullscreenOrientation: () -> Unit,
    onEnterPip: (() -> Unit)?,
    onOpenVideo: (LocalMediaItem, List<LocalMediaItem>) -> Unit,
    onToggleVideoPlay: () -> Unit,
    onVideoPrevious: () -> Unit,
    onVideoNext: () -> Unit,
    onCycleVideoLoopMode: () -> Unit,
    onSeekVideo: (Long) -> Unit,
    onSeekVideoBackward15s: () -> Unit,
    onSeekVideoForward15s: () -> Unit,
    onSetVideoVolume: (Int) -> Unit,
    onSetVideoSpeed: (Float) -> Unit,
    onSetVideoTemporarySpeed: (Float?) -> Unit,
    onToggleVideoMute: () -> Unit,
    onSetVideoBackgroundAudio: (Boolean) -> Unit,
    onRetryVideo: () -> PlaybackGate,
    onCloseVideo: () -> Unit,
    onToggleAudioTrackPlay: (String) -> PlaybackGate,
    onSetAudioTrackVolume: (String, Int) -> Unit,
    onToggleAudioTrackMute: (String) -> Unit,
    onToggleAudioTrackSolo: (String) -> Unit,
    onHideMediaItems: (List<String>) -> Unit,
    onAddMediaToPlaylist: (String, List<String>) -> Unit,
    onCreatePlaylist: suspend (String, List<String>) -> String?,
    onAddOverlaysBatch: (List<LocalMediaItem>) -> Unit,
    onGoToMixer: () -> Unit,
    onSetSubtitleEnabled: (Boolean) -> Unit = {},
    onAdjustSubtitleOffset: (Long) -> Unit = {},
    onResetSubtitleOffset: () -> Unit = {},
    onSearchOnlineSubtitle: (String?) -> Unit = {},
    onSelectOnlineSubtitleCandidate: (OnlineSubtitleCandidate) -> Unit = {},
    onGenerateSubtitleOnPc: (String, Boolean) -> Unit = { _, _ -> },
    onImportSubtitleFile: () -> Unit = {},
    onClearSubtitle: () -> Unit = {}
) {
    val colors = AnMusicColors.current
    val context = LocalContext.current
    val density = LocalDensity.current
    val window = (context as? Activity)?.window
    val haptic = LocalHapticFeedback.current
    val videoState = mixerState.videoTrack
    val media = videoState.media
    val uri = media?.uri

    // Lifted grid filter, sort & scroll state so closing video preserves 100% of grid context
    var gridOrientationFilter by rememberSaveable { mutableStateOf(VideoOrientationFilter.ALL) }
    var gridDurationFilter by rememberSaveable { mutableStateOf(VideoDurationFilter.ALL) }
    var gridSelectedFolderPath by rememberSaveable { mutableStateOf<String?>(null) }
    var gridSelectedTag by rememberSaveable { mutableStateOf<String?>(null) }
    var gridSortMode by rememberSaveable { mutableStateOf(VideoSortMode.RECENT_MODIFIED) }
    val videoGridState = rememberLazyGridState()

    // Overlay starts hidden for a clean immersive video canvas
    var controlsVisible by rememberSaveable(uri) { mutableStateOf(false) }
    var resizeMode by rememberSaveable(uri) { mutableStateOf(VideoResizeMode.FIT) }
    var showInVideoMixer by rememberSaveable(uri) { mutableStateOf(false) }
    var showSpeedDialog by rememberSaveable(uri) { mutableStateOf(false) }
    var showVideoSettings by rememberSaveable(uri) { mutableStateOf(false) }
    var showSubtitleDialog by rememberSaveable(uri) { mutableStateOf(false) }
    var subtitleClockMs by remember(uri) { mutableLongStateOf(videoState.positionMs) }
    var isTempSpeedActive by remember(uri) { mutableStateOf(false) }
    var isScrubbing by remember(uri) { mutableStateOf(false) }
    var overlayControlPressed by remember(uri) { mutableStateOf(false) }
    var retryError by remember(uri, videoState.errorMessage) { mutableStateOf<String?>(null) }
    var errorDialogDismissed by remember(uri, videoState.errorMessage) { mutableStateOf(false) }
    var pendingGesture by remember(uri) { mutableStateOf<Pair<Long, String>?>(null) }
    var brightness by remember(uri) { mutableStateOf<Float?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var controlsFocused by remember { mutableStateOf(false) }
    var headerFocused by remember { mutableStateOf(false) }
    var gestureHudText by remember(uri) { mutableStateOf<String?>(null) }
    var interaction by remember { mutableLongStateOf(0L) }
    val accessibilityEnabled = accessibilityKeepsControlsVisible()
    val canvasFocusRequester = remember { FocusRequester() }
    val overlayFocusRequester = remember { FocusRequester() }
    var hadControlsVisible by remember(uri) { mutableStateOf(false) }
    val systemBrightness = remember(context, uri) {
        runCatching {
            val raw = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
            val maxResId = context.resources.getIdentifier(
                "config_screenBrightnessSettingMaximum",
                "integer",
                "android"
            )
            val configuredMax = if (maxResId != 0) {
                runCatching { context.resources.getInteger(maxResId) }.getOrDefault(0)
            } else {
                0
            }
            normalizeSystemBrightness(raw, configuredMax)
        }.getOrNull()
    }

    fun setBrightness(override: Float?) {
        brightness = override
        if (window != null) {
            window.attributes = window.attributes.apply {
                screenBrightness = override ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
        }
    }

    val latestSetTempSpeed by rememberUpdatedState(onSetVideoTemporarySpeed)
    DisposableEffect(window, uri, lifecycle, isInPip) {
        if (isInPip) setBrightness(null)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                setBrightness(null)
                if (isTempSpeedActive) {
                    isTempSpeedActive = false
                    latestSetTempSpeed(null)
                }
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            setBrightness(null)
            if (isTempSpeedActive) {
                isTempSpeedActive = false
                latestSetTempSpeed(null)
            }
        }
    }

    LaunchedEffect(isInPip, uri, isTouchLocked, videoState.errorMessage) {
        if (isInPip || uri == null) {
            showInVideoMixer = false
            showVideoSettings = false
            showSpeedDialog = false
            showSubtitleDialog = false
        }
        if (isInPip || uri == null || isTouchLocked || videoState.errorMessage != null) {
            isScrubbing = false
            overlayControlPressed = false
            if (isTempSpeedActive) {
                isTempSpeedActive = false
                latestSetTempSpeed(null)
            }
        }
        if (isInPip || uri == null) {
            onTouchLockChanged(false)
        }
    }

    LaunchedEffect(controlsVisible, uri, isInPip, isTouchLocked, showInVideoMixer) {
        if (!controlsVisible) {
            overlayControlPressed = false
            isScrubbing = false
            if (hadControlsVisible && uri != null && !isInPip && !isTouchLocked && !showInVideoMixer) {
                runCatching { canvasFocusRequester.requestFocus() }
            }
        } else if (!hadControlsVisible && uri != null && !isInPip && !isTouchLocked && !showInVideoMixer) {
            runCatching { overlayFocusRequester.requestFocus() }
        }
        hadControlsVisible = controlsVisible
    }

    // Strict Back priority while playing video (non-PiP):
    // Dialog/Drawer -> Touch Unlock -> Exit Fullscreen -> Close video back to grid
    BackHandler(enabled = !isInPip && media != null && videoPlayer != null) {
        when {
            showSpeedDialog -> showSpeedDialog = false
            showVideoSettings -> showVideoSettings = false
            showSubtitleDialog -> showSubtitleDialog = false
            showInVideoMixer -> showInVideoMixer = false
            isTouchLocked -> {
                onTouchLockChanged(false)
                controlsVisible = true
                interaction++
            }
            isFullscreen -> onToggleFullscreen()
            else -> onCloseVideo()
        }
    }

    val playbackLabel = playbackStateLabel(videoState.isPlaying, videoState.isBuffering, videoState.playWhenReady)
    LaunchedEffect(pendingGesture, playbackLabel) {
        val pending = pendingGesture ?: return@LaunchedEffect
        if (playbackLabel != pending.second) {
            gestureHudText = playbackLabel
            pendingGesture = null
        } else {
            delay(2000)
            pendingGesture = null
        }
    }

    // Auto-hide controls after 3.5s while playing (paused during scrubbing, dialogs, a11y, touch lock, or 2x hold)
    LaunchedEffect(
        controlsVisible, videoState.isPlaying, interaction, showInVideoMixer, isTouchLocked,
        accessibilityEnabled, controlsFocused, headerFocused, showSpeedDialog, showVideoSettings,
        showSubtitleDialog, isInPip, isTempSpeedActive, isScrubbing, overlayControlPressed
    ) {
        if (controlsVisible && videoState.isPlaying && !showInVideoMixer && !isTouchLocked &&
            !accessibilityEnabled && !controlsFocused && !headerFocused && !showSpeedDialog &&
            !showVideoSettings && !showSubtitleDialog && !isInPip && !isTempSpeedActive &&
            !isScrubbing && !overlayControlPressed
        ) {
            delay(3500)
            controlsVisible = false
        }
    }

    // High-precision subtitle clock (120ms tick only when subtitles are active & playing; falls back to videoState.positionMs)
    LaunchedEffect(videoState.positionMs) {
        subtitleClockMs = videoState.positionMs
    }
    LaunchedEffect(videoPlayer, videoState.isPlaying, subtitleState.enabled, subtitleState.cues.isNotEmpty(), isInPip) {
        if (videoPlayer != null && videoState.isPlaying && !isInPip &&
            subtitleState.enabled && subtitleState.cues.isNotEmpty()
        ) {
            while (true) {
                subtitleClockMs = videoPlayer.currentPosition.coerceAtLeast(0L)
                delay(120)
            }
        }
    }

    LaunchedEffect(gestureHudText, interaction) {
        if (gestureHudText != null) {
            delay(1100)
            gestureHudText = null
        }
    }

    if (media == null || videoPlayer == null) {
        if (isInPip) {
            Box(Modifier.fillMaxSize().background(Color.Black))
        } else {
            val existingOverlayCount = mixerState.overlayTracks.size
            LocalVideoGridScreen(
                allMedia = allMedia,
                playlists = playlists,
                mediaStats = mediaStats,
                tagsByUri = tagsByUri,
                aliases = aliases,
                existingOverlayCount = existingOverlayCount,
                orientationFilter = gridOrientationFilter,
                onOrientationFilterChange = { gridOrientationFilter = it },
                durationFilter = gridDurationFilter,
                onDurationFilterChange = { gridDurationFilter = it },
                selectedFolderPath = gridSelectedFolderPath,
                onSelectedFolderPathChange = { gridSelectedFolderPath = it },
                selectedTag = gridSelectedTag,
                onSelectedTagChange = { gridSelectedTag = it },
                sortMode = gridSortMode,
                onSortModeChange = { gridSortMode = it },
                gridState = videoGridState,
                getStatFor = getStatFor,
                onOpenVideoStats = onOpenVideoStats,
                onOpenVideo = onOpenVideo,
                onHideMediaItems = onHideMediaItems,
                onAddMediaToPlaylist = onAddMediaToPlaylist,
                onCreatePlaylist = onCreatePlaylist,
                onAddOverlaysBatch = onAddOverlaysBatch
            )
        }
        return
    }

    val latestVideo by rememberUpdatedState(videoState)
    val seek by rememberUpdatedState(onSeekVideo)
    val setVolume by rememberUpdatedState(onSetVideoVolume)
    val togglePlay by rememberUpdatedState(onToggleVideoPlay)
    val latestWindow by rememberUpdatedState(window)
    val updateBrightness by rememberUpdatedState<(Float?) -> Unit>(::setBrightness)
    val latestHaptic by rememberUpdatedState(haptic)
    val latestOverlayControlPressed by rememberUpdatedState(overlayControlPressed)
    val latestIsScrubbing by rememberUpdatedState(isScrubbing)
    val maxDoubleTapDistancePx = with(density) { 48.dp.toPx() }
    val gesturesBlocked = isInPip || isTouchLocked || showInVideoMixer || showVideoSettings || showSpeedDialog || showSubtitleDialog

    // Lightweight touch-claim applied ONLY to actual interactive buttons & TimelineSlider,
    // leaving static video title, gradient bars, and blank spacing transparent to canvas gestures.
    val interactiveOverlayModifier = Modifier.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            overlayControlPressed = true
            interaction++
            try {
                do {
                    val event = awaitPointerEvent()
                } while (event.changes.any { it.pressed })
            } finally {
                overlayControlPressed = false
                interaction++
            }
        }
    }

    // Unified conflict-free gesture state machine on the common parent container:
    // - Tracks first tap coordinates & up time; validates spatial threshold & interval before double-tap
    // - Pauses first-tap timer while 2nd finger is down, and flushes first tap independently if 2nd press becomes drag/long-press/multi-touch/distant
    // - Long-press activates 2.0x speed and ALWAYS restores via finally
    val canvasGestures = if (gesturesBlocked) Modifier else Modifier.pointerInput(uri, gesturesBlocked, maxDoubleTapDistancePx) {
        coroutineScope {
            var pendingTap: PendingTapRecord? = null
            var pendingSingleTapJob: Job? = null

            fun flushPendingSingleTap() {
                if (pendingTap != null) {
                    pendingSingleTapJob?.cancel()
                    pendingSingleTapJob = null
                    pendingTap = null
                    interaction++
                    controlsVisible = !controlsVisible
                }
            }

            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = true)
                if (latestOverlayControlPressed || latestIsScrubbing) return@awaitEachGesture

                val downPos = down.position
                val touchSlop = viewConfiguration.touchSlop
                val effectiveDoubleTapDistPx = max(maxDoubleTapDistancePx, touchSlop * 2f)
                val longPressTimeout = viewConfiguration.longPressTimeoutMillis
                val doubleTapTimeout = viewConfiguration.doubleTapTimeoutMillis
                val initial = latestVideo
                val windowAtStart = latestWindow
                val currentBrightness = windowAtStart?.attributes?.screenBrightness?.takeIf { it >= 0f }
                    ?: brightness
                    ?: systemBrightness
                    ?: 0.5f
                val width = size.width.coerceAtLeast(1).toFloat()
                val height = size.height.coerceAtLeast(1).toFloat()

                val isDoubleCandidate = isDoubleTapCandidate(
                    previousTap = pendingTap,
                    downX = downPos.x,
                    downY = downPos.y,
                    downTimeMs = down.uptimeMillis,
                    minIntervalMs = DOUBLE_TAP_MIN_INTERVAL_MS,
                    maxIntervalMs = doubleTapTimeout,
                    maxDistancePx = effectiveDoubleTapDistPx
                )
                if (isDoubleCandidate) {
                    // Hold first tap pending while 2nd finger is down so timer doesn't fire prematurely
                    pendingSingleTapJob?.cancel()
                    pendingSingleTapJob = null
                } else if (pendingTap != null) {
                    // Second press is too far or outside interval -> commit first tap independently
                    flushPendingSingleTap()
                }

                var activeGesture = CanvasGestureKind.NONE
                var multiTouchDetected = false
                var dragMovement = Offset.Zero
                var lastPos = downPos
                var seekTarget: Long? = null
                var deferredVolumeTarget: Int? = null

                val longPressJob = launch {
                    delay(longPressTimeout)
                    if (activeGesture == CanvasGestureKind.NONE && !multiTouchDetected) {
                        if (isDoubleCandidate) flushPendingSingleTap()
                        activeGesture = CanvasGestureKind.LONG_PRESS_SPEED
                        latestHaptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        isTempSpeedActive = true
                        latestSetTempSpeed(2.0f)
                        interaction++
                    }
                }

                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        val hasOtherPointer = event.changes.any { it.id != down.id && it.pressed }
                        if (pressedCount > 1 || hasOtherPointer) {
                            multiTouchDetected = true
                            longPressJob.cancel()
                            if (activeGesture == CanvasGestureKind.NONE && isDoubleCandidate) {
                                flushPendingSingleTap()
                            }
                            break
                        }

                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed || latestOverlayControlPressed || latestIsScrubbing) {
                            if (activeGesture == CanvasGestureKind.NONE && isDoubleCandidate) {
                                flushPendingSingleTap()
                            }
                            break
                        }

                        if (!change.pressed) {
                            val totalMovedFromDown = (change.position - downPos).getDistance()
                            change.consume()
                            when (activeGesture) {
                                CanvasGestureKind.HORIZONTAL_SEEK -> seekTarget?.let(seek)
                                CanvasGestureKind.VERTICAL_VOLUME -> deferredVolumeTarget?.let(setVolume)
                                CanvasGestureKind.NONE -> {
                                    if (!multiTouchDetected && totalMovedFromDown <= touchSlop) {
                                        if (isDoubleCandidate) {
                                            pendingTap = null
                                            pendingSingleTapJob?.cancel()
                                            pendingSingleTapJob = null
                                            interaction++
                                            val prev = latestVideo
                                            pendingGesture = interaction to playbackStateLabel(
                                                prev.isPlaying,
                                                prev.isBuffering,
                                                prev.playWhenReady
                                            )
                                            togglePlay()
                                        } else {
                                            pendingTap = PendingTapRecord(
                                                x = downPos.x,
                                                y = downPos.y,
                                                upTimeMs = change.uptimeMillis
                                            )
                                            pendingSingleTapJob = launch {
                                                delay(doubleTapTimeout)
                                                flushPendingSingleTap()
                                            }
                                        }
                                    } else if (isDoubleCandidate) {
                                        // 2nd press moved past touchSlop on release without becoming a drag -> settle 1st tap.
                                        flushPendingSingleTap()
                                    }
                                }
                                else -> Unit
                            }
                            break
                        }

                        if (activeGesture == CanvasGestureKind.LONG_PRESS_SPEED) {
                            change.consume()
                            continue
                        }

                        val totalDelta = change.position - downPos
                        if (activeGesture == CanvasGestureKind.NONE) {
                            val classified = classifyDragGesture(
                                downX = downPos.x,
                                totalDx = totalDelta.x,
                                totalDy = totalDelta.y,
                                canvasWidth = width,
                                touchSlopPx = touchSlop,
                                pointerCount = pressedCount
                            )
                            if (classified != CanvasGestureKind.NONE) {
                                longPressJob.cancel()
                                if (isDoubleCandidate) flushPendingSingleTap()
                                activeGesture = classified
                                dragMovement = totalDelta
                                lastPos = change.position
                                change.consume()
                            }
                        } else {
                            val step = change.position - lastPos
                            lastPos = change.position
                            dragMovement += step
                            change.consume()
                        }

                        when (activeGesture) {
                            CanvasGestureKind.HORIZONTAL_SEEK -> {
                                interaction++
                                if (initial.durationMs > 0L) {
                                    val deltaMs = (dragMovement.x / width * 90_000f).toLong()
                                    val target = (initial.positionMs + deltaMs).coerceIn(0L, initial.durationMs)
                                    seekTarget = target
                                    gestureHudText = "${formatDurationMs(target)} / ${formatDurationMs(initial.durationMs)}"
                                }
                            }
                            CanvasGestureKind.VERTICAL_BRIGHTNESS -> {
                                interaction++
                                if (windowAtStart != null) {
                                    val target = (currentBrightness - dragMovement.y / (height * 0.85f)).coerceIn(0.05f, 1f)
                                    updateBrightness(target)
                                    gestureHudText = "屏幕亮度 ${(target * 100).roundToInt()}%"
                                }
                            }
                            CanvasGestureKind.VERTICAL_VOLUME -> {
                                interaction++
                                val volume = (initial.volumePercent - dragMovement.y / (height * 0.85f) * 200f)
                                    .roundToInt().coerceIn(0, 200)
                                if (initial.isMuted) {
                                    deferredVolumeTarget = volume
                                    gestureHudText = "视频音量 ${volumeLabel(volume)}（静音）"
                                } else {
                                    setVolume(volume)
                                    gestureHudText = "视频音量 ${volumeLabel(volume)}"
                                }
                            }
                            else -> Unit
                        }
                    }
                } finally {
                    longPressJob.cancel()
                    if (activeGesture == CanvasGestureKind.LONG_PRESS_SPEED) {
                        isTempSpeedActive = false
                        latestSetTempSpeed(null)
                        interaction++
                    }
                }
            }
        }
    }

    val safeModifier = if (isFullscreen) Modifier.safeDrawingPadding() else Modifier

    @Composable
    fun AutoMuteGuardPill(pillModifier: Modifier = Modifier) {
        Row(
            modifier = pillModifier
                .then(interactiveOverlayModifier)
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clickable(role = Role.Button, onClickLabel = "解除自动静音") {
                    interaction++
                    onToggleVideoMute()
                },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(VideoHudBackground)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.VolumeOff,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = "外放已静音 · 点击开声",
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .then(canvasGestures)
    ) {
        VideoSurface(
            player = videoPlayer,
            resizeMode = resizeMode,
            keepScreenOn = videoState.isPlaying || (videoState.playWhenReady && videoState.isBuffering),
            modifier = Modifier.fillMaxSize()
        )

        // Pure-display subtitle overlay (never consumes touch gestures)
        if (!isInPip && !showInVideoMixer && subtitleState.enabled && subtitleState.cues.isNotEmpty()) {
            val activeSubtitleText = SrtParser.findActiveCueText(
                cues = subtitleState.cues,
                positionMs = subtitleClockMs,
                offsetMs = subtitleState.offsetMs
            )
            if (!activeSubtitleText.isNullOrBlank()) {
                val isLandscapeNow = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .then(safeModifier)
                        .padding(
                            start = if (isLandscapeNow) 48.dp else 18.dp,
                            end = if (isLandscapeNow) 48.dp else 18.dp,
                            bottom = when {
                                controlsVisible && !isTouchLocked -> if (isLandscapeNow) 142.dp else 168.dp
                                else -> if (isLandscapeNow) 22.dp else 30.dp
                            }
                        )
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xBD000000))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = activeSubtitleText,
                        color = Color.White,
                        fontSize = if (isLandscapeNow) 17.sp else 15.sp,
                        lineHeight = if (isLandscapeNow) 23.sp else 21.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        // Keyboard / D-pad / TalkBack focusable canvas target so controls can always be toggled from a clean screen
        Box(
            modifier = Modifier
                .fillMaxSize()
                .focusRequester(canvasFocusRequester)
                .then(
                    if (!gesturesBlocked) {
                        Modifier
                            .onKeyEvent { event ->
                                if (event.type == KeyEventType.KeyDown &&
                                    event.nativeKeyEvent.repeatCount == 0 &&
                                    isCanvasOverlayToggleKey(event.key)
                                ) {
                                    interaction++
                                    controlsVisible = !controlsVisible
                                    true
                                } else {
                                    false
                                }
                            }
                            .focusable(enabled = !controlsVisible)
                            .semantics {
                                contentDescription = if (controlsVisible) "视频画布，双击暂停或播放，单击隐藏控制栏" else "视频画布，点击或按确认键显示控制栏"
                                onClick(label = if (controlsVisible) "隐藏视频控制栏" else "显示视频控制栏") {
                                    interaction++
                                    controlsVisible = !controlsVisible
                                    true
                                }
                            }
                    } else {
                        Modifier
                    }
                )
        )

        if (!isInPip && !showInVideoMixer) {
            // Top-center 2.0x temporary speed badge
            if (isTempSpeedActive) {
                Text(
                    text = "2.0x 倍速播放中",
                    color = Color.White,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .then(safeModifier)
                        .padding(top = 18.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(VideoHudBackground)
                        .padding(horizontal = 16.dp, vertical = 7.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
            }

            // Center gesture HUD feedback
            gestureHudText?.let { hud ->
                if (!isTouchLocked && !isTempSpeedActive) {
                    Text(
                        text = hud,
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .clip(RoundedCornerShape(10.dp))
                            .background(VideoHudBackground)
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            }

            // Restrained auto-mute guard pill when overlay is hidden
            if (videoState.isAutoMutedByGuard && videoState.isMuted && !isTouchLocked && !controlsVisible) {
                AutoMuteGuardPill(
                    pillModifier = Modifier
                        .align(Alignment.BottomStart)
                        .then(safeModifier)
                        .padding(start = 14.dp, bottom = 14.dp)
                )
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
            } else if (controlsVisible) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(safeModifier)
                ) {
                    // Top translucent gradient bar (blank areas & static title pass touches through to canvas!)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(VideoTopGradient)
                            .onFocusChanged { headerFocused = it.hasFocus }
                            .focusGroup()
                            .padding(start = 4.dp, end = 6.dp, top = 4.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MinimalIconButton(
                            icon = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "关闭视频并返回列表",
                            tint = Color.White,
                            modifier = interactiveOverlayModifier.focusRequester(overlayFocusRequester),
                            onClick = onCloseVideo
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 4.dp)
                        ) {
                            Text(
                                text = media.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.semantics { heading() }
                            )
                            if (videoState.queue.size > 1) {
                                Text(
                                    text = "${videoState.queueIndex + 1}/${videoState.queue.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xCCFFFFFF),
                                    maxLines = 1
                                )
                            }
                        }
                        MinimalTextControl(
                            label = resizeMode.labelZh(),
                            textColor = Color.White,
                            accessibilityLabel = "切换画面比例，当前${resizeMode.labelZh()}",
                            modifier = interactiveOverlayModifier,
                            onClick = {
                                interaction++
                                resizeMode = resizeMode.next()
                                gestureHudText = "画面比例：${resizeMode.labelZh()}"
                            }
                        )
                        // Non-overlapping background audio mixer button (side-by-side icon + count pill when active)
                        if (mixerState.audioTrackCount > 0) {
                            Box(
                                modifier = Modifier
                                    .then(interactiveOverlayModifier)
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .clickable(
                                        role = Role.Button,
                                        onClickLabel = "打开后台音频混音抽屉"
                                    ) {
                                        interaction++
                                        showInVideoMixer = true
                                    }
                                    .semantics {
                                        contentDescription = "后台音频混音抽屉（${mixerState.audioTrackCount} 轨）"
                                    }
                                    .padding(horizontal = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(Color(0x33FFFFFF))
                                        .padding(horizontal = 9.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Tune,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(17.dp)
                                    )
                                    Text(
                                        text = "${mixerState.audioTrackCount}",
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1
                                    )
                                }
                            }
                        } else {
                            MinimalIconButton(
                                icon = Icons.Rounded.Tune,
                                contentDescription = "打开后台音频混音抽屉",
                                tint = Color.White,
                                modifier = interactiveOverlayModifier,
                                onClick = { interaction++; showInVideoMixer = true }
                            )
                        }
                        if (onEnterPip != null) {
                            MinimalIconButton(
                                icon = Icons.Rounded.PictureInPictureAlt,
                                contentDescription = "进入画中画模式",
                                tint = Color.White,
                                modifier = interactiveOverlayModifier,
                                onClick = onEnterPip
                            )
                        }
                    }

                    Spacer(modifier = Modifier.weight(1f))

                    if (videoState.isAutoMutedByGuard && videoState.isMuted) {
                        AutoMuteGuardPill(
                            pillModifier = Modifier.padding(start = 14.dp, bottom = 4.dp)
                        )
                    }

                    // Bottom translucent gradient bar (only actual buttons & slider capture touch; gaps pass to canvas)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(VideoBottomGradient)
                            .onFocusChanged { controlsFocused = it.hasFocus }
                            .focusGroup()
                            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 6.dp)
                    ) {
                        Box(modifier = Modifier.fillMaxWidth().then(interactiveOverlayModifier)) {
                            TimelineSlider(
                                mediaUri = media.uri,
                                positionMs = videoState.positionMs,
                                durationMs = videoState.durationMs,
                                onSeek = { interaction++; onSeekVideo(it) },
                                label = "视频播放进度",
                                color = Color.White,
                                activeColor = Color.White,
                                inactiveColor = Color(0x88FFFFFF),
                                onDraggingChanged = { dragging ->
                                    isScrubbing = dragging
                                    interaction++
                                }
                            )
                        }

                        // Primary transport row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MinimalIconButton(
                                icon = Icons.Rounded.SkipPrevious,
                                contentDescription = "上一集",
                                tint = Color.White,
                                enabled = videoState.queue.size > 1,
                                modifier = interactiveOverlayModifier,
                                onClick = { interaction++; onVideoPrevious() }
                            )
                            MinimalTextControl(
                                label = "−15",
                                modifier = Modifier.size(48.dp).then(interactiveOverlayModifier),
                                compactSlot = true,
                                textColor = Color.White,
                                accessibilityLabel = "视频回退 15 秒",
                                onClick = { interaction++; onSeekVideoBackward15s() }
                            )
                            MinimalIconButton(
                                icon = if (videoState.playWhenReady) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (videoState.playWhenReady) "暂停视频" else "播放视频",
                                stateDescriptionText = playbackLabel,
                                tint = Color.Black,
                                containerColor = Color.White,
                                visualSize = 36.dp,
                                modifier = interactiveOverlayModifier,
                                onClick = { interaction++; onToggleVideoPlay() }
                            )
                            MinimalTextControl(
                                label = "+15",
                                modifier = Modifier.size(48.dp).then(interactiveOverlayModifier),
                                compactSlot = true,
                                textColor = Color.White,
                                accessibilityLabel = "视频快进 15 秒",
                                onClick = { interaction++; onSeekVideoForward15s() }
                            )
                            MinimalIconButton(
                                icon = Icons.Rounded.SkipNext,
                                contentDescription = "下一集",
                                tint = Color.White,
                                enabled = videoState.queue.size > 1,
                                modifier = interactiveOverlayModifier,
                                onClick = { interaction++; onVideoNext() }
                            )
                        }

                        // Secondary utility row (wraps cleanly on narrow screens / large font)
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                            verticalArrangement = Arrangement.Center
                        ) {
                            MinimalTextControl(
                                label = formatSpeed(videoState.speed),
                                emphasized = abs(videoState.speed - 1f) > 0.01f,
                                textColor = Color.White,
                                accessibilityLabel = "调整视频倍速",
                                accessibilityState = formatSpeed(videoState.speed),
                                modifier = interactiveOverlayModifier,
                                onClick = { interaction++; showSpeedDialog = true }
                            )
                            MinimalIconButton(
                                icon = if (videoState.loopMode == LoopMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                                contentDescription = "切换视频循环模式",
                                stateDescriptionText = videoState.loopMode.labelZh(),
                                tint = if (videoState.loopMode == LoopMode.NONE) Color(0x99FFFFFF) else Color.White,
                                containerColor = if (videoState.loopMode != LoopMode.NONE) Color(0x33FFFFFF) else Color.Transparent,
                                visualSize = 32.dp,
                                modifier = interactiveOverlayModifier,
                                onClick = {
                                    interaction++
                                    onCycleVideoLoopMode()
                                    gestureHudText = videoState.loopMode.next().labelZh()
                                }
                            )
                            MinimalIconButton(
                                icon = if (videoState.isMuted || videoState.volumePercent == 0) {
                                    Icons.AutoMirrored.Rounded.VolumeOff
                                } else {
                                    Icons.AutoMirrored.Rounded.VolumeUp
                                },
                                contentDescription = "视频音量、静音、亮度与后台音频设置",
                                stateDescriptionText = if (videoState.isMuted) "已静音" else volumeLabel(videoState.volumePercent),
                                tint = Color.White,
                                modifier = interactiveOverlayModifier,
                                onClick = { interaction++; showVideoSettings = true }
                            )
                            val subtitleActive = subtitleState.enabled && subtitleState.cues.isNotEmpty()
                            MinimalIconButton(
                                icon = Icons.Rounded.Subtitles,
                                contentDescription = "字幕设置、搜索与时间轴微调",
                                stateDescriptionText = when {
                                    subtitleActive -> "已开启（${subtitleState.cues.size} 条）"
                                    subtitleState.cues.isNotEmpty() -> "已加载但已隐藏"
                                    else -> "未加载字幕"
                                },
                                tint = if (subtitleActive) Color.White else Color(0xBBFFFFFF),
                                containerColor = if (subtitleActive) Color(0x33FFFFFF) else Color.Transparent,
                                visualSize = 32.dp,
                                modifier = interactiveOverlayModifier,
                                onClick = { interaction++; showSubtitleDialog = true }
                            )
                            MinimalIconButton(
                                icon = Icons.Rounded.Lock,
                                contentDescription = "锁屏防误触",
                                tint = Color.White,
                                modifier = interactiveOverlayModifier,
                                onClick = { onTouchLockChanged(true) }
                            )
                            val actualLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
                            MinimalIconButton(
                                icon = Icons.Rounded.ScreenRotation,
                                contentDescription = if (actualLandscape) {
                                    "切换为竖屏显示"
                                } else {
                                    "切换为横屏显示"
                                },
                                tint = Color.White,
                                modifier = interactiveOverlayModifier,
                                onClick = {
                                    interaction++
                                    onRotateFullscreenOrientation()
                                }
                            )
                            MinimalIconButton(
                                icon = if (isFullscreen) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                                contentDescription = if (isFullscreen) "退出全屏" else "全屏播放",
                                tint = Color.White,
                                modifier = interactiveOverlayModifier,
                                onClick = { interaction++; onToggleFullscreen() }
                            )
                        }
                    }
                }
            }
        }

        // Error dialog & buffering badge
        if (!isInPip && !isTouchLocked && !showInVideoMixer) {
            val error = videoState.errorMessage
            if (error != null && !videoState.isBuffering && !errorDialogDismissed) {
                AlertDialog(
                    onDismissRequest = { errorDialogDismissed = true },
                    containerColor = colors.background,
                    title = { Text("无法播放视频", color = colors.textPrimary) },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            Text(error, color = colors.textSecondary)
                            retryError?.let {
                                Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { retryError = onRetryVideo().failureMessage() }) {
                            Text("重试", color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
                        }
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
                        .background(VideoHudBackground)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }

        if (showInVideoMixer && !isInPip && !isTouchLocked) {
            VideoMixerDrawer(
                tracks = mixerState.allAudioTracks,
                onDismiss = { showInVideoMixer = false; interaction++ },
                onGoToMixer = {
                    showInVideoMixer = false
                    onGoToMixer()
                },
                onTogglePlay = onToggleAudioTrackPlay,
                onSetVolume = onSetAudioTrackVolume,
                onToggleMute = onToggleAudioTrackMute,
                onToggleSolo = onToggleAudioTrackSolo
            )
        }
    }

    if (showVideoSettings && !isInPip && !isTouchLocked && !showInVideoMixer) {
        AlertDialog(
            onDismissRequest = { showVideoSettings = false },
            containerColor = colors.background,
            title = { Text("视频音量与设置", color = colors.textPrimary) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    VideoAudioControls(videoState, onSetVideoVolume, onToggleVideoMute, onSetVideoBackgroundAudio)
                    val availableBrightness = brightness ?: systemBrightness ?: if (window != null) 0.5f else null
                    if (availableBrightness != null) {
                        HairlineDivider()
                        Text("屏幕亮度", style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
                        AccessibleThinSlider(
                            value = availableBrightness.coerceIn(0.05f, 1f),
                            valueRange = 0.05f..1f,
                            onValueChange = { setBrightness(it) },
                            contentDescription = "屏幕亮度",
                            valueTextDescription = { "${(it * 100).roundToInt()}%" }
                        )
                    }
                    if (brightness != null) {
                        TextButton(onClick = { setBrightness(null) }) { Text("恢复系统亮度") }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showVideoSettings = false }) {
                    Text("完成", color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }

    if (showSpeedDialog && !isInPip && !isTouchLocked && !showInVideoMixer) {
        SpeedSelectorDialog(
            currentSpeed = videoState.speed,
            onSelectSpeed = onSetVideoSpeed,
            onDismiss = { showSpeedDialog = false; interaction++ }
        )
    }

    if (showSubtitleDialog && !isInPip && !isTouchLocked && !showInVideoMixer) {
        VideoSubtitleDialog(
            subtitleState = subtitleState,
            onSetEnabled = onSetSubtitleEnabled,
            onAdjustOffset = onAdjustSubtitleOffset,
            onResetOffset = onResetSubtitleOffset,
            onSearchOnline = onSearchOnlineSubtitle,
            onSelectCandidate = onSelectOnlineSubtitleCandidate,
            onGenerateOnPc = onGenerateSubtitleOnPc,
            onImportFile = onImportSubtitleFile,
            onClearSubtitle = onClearSubtitle,
            onDismiss = { showSubtitleDialog = false; interaction++ }
        )
    }
}

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LocalVideoGridScreen(
    allMedia: List<LocalMediaItem>,
    playlists: List<Playlist>,
    mediaStats: Map<String, MediaStat>,
    tagsByUri: Map<String, List<String>>,
    aliases: Map<String, String>,
    existingOverlayCount: Int,
    orientationFilter: VideoOrientationFilter,
    onOrientationFilterChange: (VideoOrientationFilter) -> Unit,
    durationFilter: VideoDurationFilter,
    onDurationFilterChange: (VideoDurationFilter) -> Unit,
    selectedFolderPath: String?,
    onSelectedFolderPathChange: (String?) -> Unit,
    selectedTag: String?,
    onSelectedTagChange: (String?) -> Unit,
    sortMode: VideoSortMode,
    onSortModeChange: (VideoSortMode) -> Unit,
    gridState: LazyGridState,
    getStatFor: (String) -> MediaStat?,
    onOpenVideoStats: () -> Unit,
    onOpenVideo: (LocalMediaItem, List<LocalMediaItem>) -> Unit,
    onHideMediaItems: (List<String>) -> Unit,
    onAddMediaToPlaylist: (String, List<String>) -> Unit,
    onCreatePlaylist: suspend (String, List<String>) -> String?,
    onAddOverlaysBatch: (List<LocalMediaItem>) -> Unit
) {
    val colors = AnMusicColors.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val largeFont = LocalDensity.current.fontScale >= 1.4f

    val allVideos = remember(allMedia) { allMedia.filter { it.kind == MediaKind.VIDEO } }
    val videoFolders = remember(allVideos) {
        allVideos
            .groupBy { it.folderPath }
            .map { (path, items) ->
                val displayName = items.firstOrNull()?.folderName?.ifBlank { path.substringAfterLast('/') } ?: path
                Triple(path, displayName, items.size)
            }
            .sortedBy { it.second.lowercase(Locale.getDefault()) }
    }

    var folderMenuExpanded by remember { mutableStateOf(false) }
    var sortMenuExpanded by remember { mutableStateOf(false) }

    var selectedUris by remember { mutableStateOf<Set<String>>(emptySet()) }
    var playlistPickerUris by remember { mutableStateOf<List<String>?>(null) }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var pendingNewPlaylistUris by remember { mutableStateOf<List<String>>(emptyList()) }
    var overlayCapacityWarning by remember { mutableStateOf<OverlayCapacityDecision<LocalMediaItem>?>(null) }

    LaunchedEffect(videoFolders, selectedFolderPath) {
        if (selectedFolderPath != null && videoFolders.none { it.first == selectedFolderPath }) {
            onSelectedFolderPathChange(null)
        }
    }

    val filteredSortedVideos = remember(
        allVideos, orientationFilter, selectedFolderPath, sortMode, mediaStats, getStatFor
    ) {
        filterAndSortVideos(
            videos = allVideos,
            orientation = orientationFilter,
            duration = VideoDurationFilter.ALL,
            folderPath = selectedFolderPath,
            sortMode = sortMode,
            playCountOf = { uri -> getStatFor(uri)?.totalPlayCount ?: 0 }
        )
    }

    val selectedVideos = remember(filteredSortedVideos, selectedUris) {
        if (selectedUris.isEmpty()) emptyList()
        else filteredSortedVideos.filter { it.uri in selectedUris }
    }
    LaunchedEffect(filteredSortedVideos, selectedUris) {
        if (selectedUris.isNotEmpty()) {
            val valid = filteredSortedVideos.mapTo(hashSetOf()) { it.uri }
            val pruned = selectedUris.filterTo(linkedSetOf()) { it in valid }
            if (pruned.size != selectedUris.size) selectedUris = pruned
        }
    }

    val selectionMode = selectedUris.isNotEmpty()
    BackHandler(enabled = selectionMode) {
        selectedUris = emptySet()
    }

    fun toggleSelect(uri: String) {
        selectedUris = if (uri in selectedUris) selectedUris - uri else selectedUris + uri
    }

    fun startSelect(uri: String) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        selectedUris = selectedUris + uri
    }

    val selectedFolderLabel = remember(selectedFolderPath, videoFolders) {
        if (selectedFolderPath == null) "全部文件夹"
        else videoFolders.firstOrNull { it.first == selectedFolderPath }?.second ?: "全部文件夹"
    }
    val hasActiveFilter = orientationFilter != VideoOrientationFilter.ALL ||
        selectedFolderPath != null

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
    ) {
        if (selectionMode) {
            val allSelected = filteredSortedVideos.isNotEmpty() && selectedVideos.size == filteredSortedVideos.size
            val totalSelectedMs = remember(selectedVideos) { selectedVideos.sumOf { it.durationMs.coerceAtLeast(0L) } }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 8.dp, top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MinimalIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "退出视频多选",
                    onClick = { selectedUris = emptySet() }
                )
                Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(
                        text = "已选 ${selectedVideos.size} / ${filteredSortedVideos.size} 项",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() }
                    )
                    if (totalSelectedMs > 0L) {
                        Text(
                            text = "总时长 ${formatDurationMs(totalSelectedMs)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                MinimalTextControl(
                    label = if (allSelected) "取消全选" else "全选",
                    emphasized = true,
                    onClick = {
                        selectedUris = if (allSelected) emptySet()
                        else filteredSortedVideos.mapTo(linkedSetOf()) { it.uri }
                    }
                )
            }
            HairlineDivider()
        } else {
            // Compact top filter & sort bar directly at top (with Video Stats entry)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                MinimalIconButton(
                    icon = Icons.Rounded.BarChart,
                    contentDescription = "打开视频统计与标签看板",
                    tint = colors.textPrimary,
                    onClick = onOpenVideoStats
                )
                Box(
                    modifier = Modifier
                        .padding(horizontal = 2.dp)
                        .width(1.dp)
                        .height(14.dp)
                        .background(colors.divider)
                )
                Row(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    VideoOrientationFilter.entries.forEach { filter ->
                        MinimalActionChip(
                            label = filter.label,
                            selected = orientationFilter == filter,
                            compact = true,
                            selectionRole = Role.RadioButton,
                            onClick = { onOrientationFilterChange(filter) }
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .padding(horizontal = 2.dp)
                        .width(1.dp)
                        .height(14.dp)
                        .background(colors.divider)
                )
                Box {
                    MinimalActionChip(
                        label = "$selectedFolderLabel ▾",
                        selected = selectedFolderPath != null,
                        compact = true,
                        accessibilityLabel = "按文件夹筛选视频，当前$selectedFolderLabel",
                        onClick = { folderMenuExpanded = true }
                    )
                    DropdownMenu(
                        expanded = folderMenuExpanded,
                        onDismissRequest = { folderMenuExpanded = false },
                        containerColor = colors.background
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "全部文件夹（${allVideos.size}）",
                                    fontWeight = if (selectedFolderPath == null) FontWeight.SemiBold else FontWeight.Normal,
                                    color = colors.textPrimary
                                )
                            },
                            onClick = {
                                onSelectedFolderPathChange(null)
                                folderMenuExpanded = false
                            }
                        )
                        videoFolders.forEach { (path, name, count) ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = "$name（$count）",
                                        fontWeight = if (selectedFolderPath == path) FontWeight.SemiBold else FontWeight.Normal,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                onClick = {
                                    onSelectedFolderPathChange(path)
                                    folderMenuExpanded = false
                                }
                            )
                        }
                    }
                }
                Box {
                    MinimalActionChip(
                        label = "${sortMode.label} ▾",
                        selected = sortMode != VideoSortMode.RECENT_MODIFIED,
                        compact = true,
                        accessibilityLabel = "视频排序方式，当前${sortMode.label}",
                        onClick = { sortMenuExpanded = true }
                    )
                    DropdownMenu(
                        expanded = sortMenuExpanded,
                        onDismissRequest = { sortMenuExpanded = false },
                        containerColor = colors.background
                    ) {
                        VideoSortMode.entries.forEach { mode ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = mode.label,
                                        fontWeight = if (sortMode == mode) FontWeight.SemiBold else FontWeight.Normal,
                                        color = colors.textPrimary
                                    )
                                },
                                onClick = {
                                    onSortModeChange(mode)
                                    sortMenuExpanded = false
                                }
                            )
                        }
                    }
                }
                if (hasActiveFilter) {
                    MinimalTextControl(
                        label = "重置",
                        accessibilityLabel = "重置视频筛选条件",
                        onClick = {
                            onOrientationFilterChange(VideoOrientationFilter.ALL)
                            onDurationFilterChange(VideoDurationFilter.ALL)
                            onSelectedFolderPathChange(null)
                            onSelectedTagChange(null)
                        }
                    )
                }
            }
            HairlineDivider()
        }

        // Main 2-column thumbnail grid (retaining lifted LazyGridState)
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                allVideos.isEmpty() -> MinimalEmptyState(
                    title = "暂无本地视频文件",
                    subtitle = "可以在曲库导入包含本地视频的文件夹。"
                )
                filteredSortedVideos.isEmpty() -> MinimalEmptyState(
                    title = "暂无符合筛选条件的视频",
                    subtitle = "可调整方向、时长、标签或文件夹筛选。",
                    actionLabel = "重置筛选",
                    onAction = {
                        onOrientationFilterChange(VideoOrientationFilter.ALL)
                        onDurationFilterChange(VideoDurationFilter.ALL)
                        onSelectedFolderPathChange(null)
                        onSelectedTagChange(null)
                    }
                )
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    state = gridState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(filteredSortedVideos, key = { it.id + "_" + it.uri }) { item ->
                        val isSelected = item.uri in selectedUris
                        val specBadge = remember(item.videoWidth, item.videoHeight, item.videoRotation) {
                            videoSpecBadge(item)
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (selectionMode && isSelected) colors.surface else colors.background)
                                .then(
                                    if (selectionMode && isSelected) {
                                        Modifier.border(BorderStroke(1.5.dp, colors.accent), RoundedCornerShape(12.dp))
                                    } else {
                                        Modifier
                                    }
                                )
                                .semantics {
                                    if (selectionMode) {
                                        stateDescription = if (isSelected) "已选中" else "未选中"
                                    }
                                }
                                .combinedClickable(
                                    role = if (selectionMode) Role.Checkbox else Role.Button,
                                    onClickLabel = if (selectionMode) {
                                        if (isSelected) "取消选中 ${item.title}" else "选中 ${item.title}"
                                    } else {
                                        "播放视频 ${item.title}"
                                    },
                                    onLongClickLabel = "多选视频 ${item.title}",
                                    onClick = {
                                        if (selectionMode) toggleSelect(item.uri)
                                        else onOpenVideo(item, filteredSortedVideos)
                                    },
                                    onLongClick = {
                                        if (selectionMode) toggleSelect(item.uri)
                                        else startSelect(item.uri)
                                    }
                                )
                                .padding(if (selectionMode && isSelected) 4.dp else 0.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 10f)
                                    .clip(RoundedCornerShape(10.dp))
                            ) {
                                VideoThumbnail(
                                    uri = item.uri,
                                    contentDescription = null,
                                    dateModifiedSec = item.dateModifiedSec,
                                    sizeBytes = item.sizeBytes,
                                    modifier = Modifier.fillMaxSize()
                                )

                                if (specBadge != null) {
                                    Text(
                                        text = specBadge,
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .padding(6.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(VideoBadgeBackground)
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }

                                if (selectionMode) {
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(6.dp)
                                            .size(22.dp)
                                            .clip(CircleShape)
                                            .background(if (isSelected) colors.accent else VideoBadgeBackground)
                                            .border(
                                                BorderStroke(1.5.dp, if (isSelected) colors.accent else Color.White),
                                                CircleShape
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (isSelected) {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = colors.onAccent,
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    }
                                }

                                if (item.durationMs > 0L) {
                                    Text(
                                        text = formatDurationMs(item.durationMs),
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(6.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(VideoBadgeBackground)
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(6.dp))

                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = colors.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 2.dp)
                            )
                            val itemTags = tagsByUri[aliases[item.uri] ?: item.uri].orEmpty()
                            val subtitleLine = if (itemTags.isNotEmpty()) {
                                itemTags.take(3).joinToString(" · ")
                            } else {
                                item.folderName
                            }
                            if (subtitleLine.isNotBlank()) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = subtitleLine,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 2.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Bottom multi-select batch bar (compact short labels + adaptive scroll at 200% font scale)
        if (selectionMode && selectedVideos.isNotEmpty()) {
            val batchUris = remember(selectedVideos) { selectedVideos.map { it.uri } }
            val slotModifier = if (largeFont) Modifier.widthIn(min = 96.dp) else Modifier.weight(1f)
            fun handleVideoBatchOverlay() {
                if (selectedVideos.isEmpty()) {
                    selectedUris = emptySet()
                    return
                }
                val decision = planOverlayBatch(selectedVideos, existingOverlayCount, MAX_OVERLAY_TRACKS)
                if (decision.requiresWarning) {
                    overlayCapacityWarning = decision
                } else {
                    onAddOverlaysBatch(decision.accepted)
                    selectedUris = emptySet()
                }
            }
            HairlineDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.background)
                    .then(if (largeFont) Modifier.horizontalScroll(rememberScrollState()) else Modifier)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                VideoBatchAction(
                    icon = Icons.Rounded.VisibilityOff,
                    label = "隐藏",
                    accessibilityLabel = "从列表隐藏所选视频",
                    modifier = slotModifier,
                    onClick = {
                        onHideMediaItems(batchUris)
                        selectedUris = emptySet()
                    }
                )
                VideoBatchAction(
                    icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                    label = "歌单",
                    accessibilityLabel = "将所选视频加入歌单",
                    modifier = slotModifier,
                    onClick = { playlistPickerUris = batchUris }
                )
                VideoBatchAction(
                    icon = Icons.Rounded.LibraryAdd,
                    label = "叠音",
                    accessibilityLabel = "提取纯音叠入混音台",
                    modifier = slotModifier,
                    onClick = ::handleVideoBatchOverlay
                )
            }
        }
    }

    // Overlay capacity warning dialog (P0-1)
    overlayCapacityWarning?.let { decision ->
        AlertDialog(
            onDismissRequest = { overlayCapacityWarning = null },
            containerColor = colors.background,
            title = {
                Text(
                    text = if (decision.isFull) "叠音已达上限（$MAX_OVERLAY_TRACKS 轨）" else "超出并行叠音上限",
                    color = colors.textPrimary
                )
            },
            text = {
                Text(
                    text = if (decision.isFull) {
                        "混音台最多同时并行 $MAX_OVERLAY_TRACKS 条叠音轨，请先前往混音台移除部分叠音后再添加。"
                    } else {
                        "混音台最多并行 $MAX_OVERLAY_TRACKS 条叠音轨，当前仅剩 ${decision.remainingSlots} 个空位（所选待加入 ${decision.candidates.size} 项）。是否仅将前 ${decision.remainingSlots} 项纯音叠入混音台？"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            },
            confirmButton = {
                if (decision.isFull) {
                    TextButton(onClick = { overlayCapacityWarning = null }) {
                        Text("知道了", color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    TextButton(onClick = {
                        onAddOverlaysBatch(decision.accepted)
                        overlayCapacityWarning = null
                        selectedUris = emptySet()
                    }) {
                        Text("仅加入前 ${decision.remainingSlots} 项", color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
                    }
                }
            },
            dismissButton = {
                if (!decision.isFull) {
                    TextButton(onClick = { overlayCapacityWarning = null }) {
                        Text("取消", color = colors.textSecondary)
                    }
                }
            }
        )
    }

    // Playlist picker dialog for video multi-select
    playlistPickerUris?.takeIf { it.isNotEmpty() }?.let { targetUris ->
        AlertDialog(
            onDismissRequest = { playlistPickerUris = null },
            containerColor = colors.background,
            title = { Text("添加到歌单（已选 ${targetUris.size} 项）", color = colors.textPrimary) },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (playlists.isEmpty()) {
                        item {
                            Text("暂无歌单，请先创建一个新歌单。", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                        }
                    } else {
                        items(playlists, key = { it.id }) { pl ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .sizeIn(minHeight = 48.dp)
                                    .clickable(role = Role.Button) {
                                        onAddMediaToPlaylist(pl.id, targetUris)
                                        playlistPickerUris = null
                                        selectedUris = emptySet()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Add, null, tint = colors.textSecondary, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(pl.name, style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingNewPlaylistUris = targetUris
                    playlistPickerUris = null
                    showCreatePlaylistDialog = true
                }) {
                    Text("新建歌单", color = colors.textPrimary)
                }
            },
            dismissButton = {
                TextButton(onClick = { playlistPickerUris = null }) {
                    Text("关闭", color = colors.textSecondary)
                }
            }
        )
    }

    if (showCreatePlaylistDialog) {
        var name by remember { mutableStateOf("") }
        var saving by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            modifier = Modifier.imePadding(),
            onDismissRequest = { if (!saving) showCreatePlaylistDialog = false },
            containerColor = colors.background,
            title = { Text("新建歌单", color = colors.textPrimary) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it; error = null },
                        label = { Text("歌单名称") },
                        singleLine = true,
                        enabled = !saving,
                        modifier = Modifier.fillMaxWidth()
                    )
                    (if (saving) "正在保存…" else error)?.let {
                        Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !saving && name.isNotBlank(),
                    onClick = {
                        saving = true
                        scope.launch {
                            try {
                                error = onCreatePlaylist(name, pendingNewPlaylistUris)
                                if (error == null) {
                                    showCreatePlaylistDialog = false
                                    pendingNewPlaylistUris = emptyList()
                                    selectedUris = emptySet()
                                }
                            } finally {
                                saving = false
                            }
                        }
                    }
                ) { Text("保存", color = colors.textPrimary, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                TextButton(enabled = !saving, onClick = { showCreatePlaylistDialog = false }) {
                    Text("取消", color = colors.textSecondary)
                }
            }
        )
    }
}

@Composable
private fun VideoBatchAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accessibilityLabel: String = label
) {
    val colors = AnMusicColors.current
    Column(
        modifier = modifier
            .sizeIn(minWidth = 48.dp, minHeight = 52.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClickLabel = accessibilityLabel, onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.textPrimary,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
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
    var volumePreview by remember { mutableStateOf<Int?>(null) }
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
            commitOnRelease = state.isMuted,
            onPreviewChange = { volumePreview = it?.roundToInt() },
            modifier = Modifier.weight(1f)
        )
        Text(
            text = volumePreview?.let { if (state.isMuted) "静音 (${volumeLabel(it)})" else volumeLabel(it) }
                ?: if (state.isMuted) "静音" else volumeLabel(state.volumePercent),
            style = MaterialTheme.typography.labelMedium,
            color = colors.textPrimary,
            modifier = Modifier.padding(start = 8.dp)
        )
    }
    HairlineDivider()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
            value = state.isBackgroundAudioEnabled, role = Role.Switch, onValueChange = onBackgroundAudio
        ),
        verticalAlignment = Alignment.CenterVertically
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
private fun VideoMixerDrawer(
    tracks: List<TrackState>,
    onDismiss: () -> Unit,
    onGoToMixer: () -> Unit,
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
                    label = "混音台 ›",
                    textColor = colors.textSecondary,
                    accessibilityLabel = "打开完整混音台",
                    onClick = onGoToMixer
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
                                var volumePreview by remember(track.trackId) { mutableStateOf<Int?>(null) }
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
                                    commitOnRelease = track.isMuted,
                                    onPreviewChange = { volumePreview = it?.roundToInt() },
                                    activeTrackColor = if (isBoost) colors.boostWarning else colors.accent,
                                    thumbColor = if (isBoost) colors.boostWarning else colors.accent,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = volumePreview?.let { if (track.isMuted) "静音 (${volumeLabel(it)})" else volumeLabel(it) }
                                        ?: if (track.isMuted) "静音" else volumeLabel(track.volumePercent),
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
private fun VideoSurface(
    player: ExoPlayer,
    resizeMode: VideoResizeMode,
    keepScreenOn: Boolean,
    modifier: Modifier = Modifier
) {
    val targetResizeMode = toPlayerResizeMode(resizeMode)
    AndroidView(
        modifier = modifier,
        factory = { context ->
            PlayerView(context).apply {
                useController = false
                this.keepScreenOn = keepScreenOn
                this.resizeMode = targetResizeMode
                setEnableComposeSurfaceSyncWorkaround(true)
            }
        },
        onRelease = {
            it.keepScreenOn = false
            it.player = null
        },
        update = { view ->
            if (view.player !== player) view.player = player
            if (view.resizeMode != targetResizeMode) view.resizeMode = targetResizeMode
            if (view.keepScreenOn != keepScreenOn) view.keepScreenOn = keepScreenOn
        }
    )
}

@kotlin.OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VideoSubtitleDialog(
    subtitleState: VideoSubtitleUiState,
    onSetEnabled: (Boolean) -> Unit,
    onAdjustOffset: (Long) -> Unit,
    onResetOffset: () -> Unit,
    onSearchOnline: (String?) -> Unit,
    onSelectCandidate: (OnlineSubtitleCandidate) -> Unit,
    onGenerateOnPc: (String, Boolean) -> Unit,
    onImportFile: () -> Unit,
    onClearSubtitle: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = AnMusicColors.current
    var searchText by rememberSaveable(subtitleState.mediaUri, subtitleState.detectedCode) {
        mutableStateOf(subtitleState.detectedCode.orEmpty())
    }
    var pcLangMode by rememberSaveable(subtitleState.mediaUri) { mutableStateOf("ja") }
    val hasCues = subtitleState.cues.isNotEmpty()
    val busy = subtitleState.isSearching || subtitleState.isGeneratingOnPc

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.background,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("字幕", color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
                if (hasCues) {
                    Switch(
                        checked = subtitleState.enabled,
                        onCheckedChange = onSetEnabled
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Current subtitle status
                if (hasCues) {
                    Text(
                        text = "${subtitleState.label ?: "已加载字幕"}（${subtitleState.cues.size} 条）",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    Text(
                        text = if (subtitleState.isLoading) "正在检测本地缓存字幕…" else "当前视频尚未加载字幕",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }

                subtitleState.statusMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textPrimary,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }

                // Time offset controls (shown whenever cues exist)
                if (hasCues) {
                    HairlineDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "时间轴微调",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = colors.textPrimary
                        )
                        Text(
                            text = SrtParser.formatOffsetLabel(subtitleState.offsetMs),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.textPrimary
                        )
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        MinimalActionChip(label = "-2s", selected = false, compact = true, onClick = { onAdjustOffset(-2000L) })
                        MinimalActionChip(label = "-0.5s", selected = false, compact = true, onClick = { onAdjustOffset(-500L) })
                        MinimalActionChip(
                            label = "重置",
                            selected = subtitleState.offsetMs == 0L,
                            compact = true,
                            onClick = onResetOffset
                        )
                        MinimalActionChip(label = "+0.5s", selected = false, compact = true, onClick = { onAdjustOffset(500L) })
                        MinimalActionChip(label = "+2s", selected = false, compact = true, onClick = { onAdjustOffset(2000L) })
                    }
                    Text(
                        text = "“+”让字幕延后出现，“-”让字幕提前出现（自动按视频记忆）",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textTertiary
                    )
                }

                HairlineDivider()

                // Online search section (SubtitleCat public source)
                Text(
                    text = "公开源按番号搜索中文字幕",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = colors.textPrimary
                )
                OutlinedTextField(
                    value = searchText,
                    onValueChange = { searchText = it },
                    singleLine = true,
                    placeholder = { Text("输入番号（如 SONE-340）", style = MaterialTheme.typography.bodySmall) },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    MinimalActionChip(
                        label = if (subtitleState.isSearching) "搜索中…" else "联网搜中字",
                        selected = true,
                        onClick = {
                            if (!busy) onSearchOnline(searchText)
                        }
                    )
                    MinimalActionChip(
                        label = "导入本地 .srt",
                        selected = false,
                        onClick = onImportFile
                    )
                }

                HairlineDivider()

                // LAN PC generation section (TinyASR + Ollama on pc-share)
                Text(
                    text = if (subtitleState.lanPcAvailable) {
                        "局域网电脑识别翻译（${subtitleState.lanPcName ?: "pc-share"}）"
                    } else {
                        "局域网电脑识别翻译（TinyASR + Ollama）"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = colors.textPrimary
                )
                if (subtitleState.lanPcAvailable) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        MinimalActionChip(
                            label = "日语→译中文",
                            selected = pcLangMode == "ja",
                            compact = true,
                            onClick = { pcLangMode = "ja" }
                        )
                        MinimalActionChip(
                            label = "中文直出",
                            selected = pcLangMode == "zh",
                            compact = true,
                            onClick = { pcLangMode = "zh" }
                        )
                        MinimalActionChip(
                            label = "自动判断",
                            selected = pcLangMode == "auto",
                            compact = true,
                            onClick = { pcLangMode = "auto" }
                        )
                    }
                    MinimalActionChip(
                        label = if (subtitleState.isGeneratingOnPc) {
                            val pct = ((subtitleState.pcProgress ?: 0f) * 100).roundToInt()
                            "电脑端生成中 ($pct%)…"
                        } else {
                            "电脑端生成中文字幕"
                        },
                        selected = subtitleState.isGeneratingOnPc,
                        onClick = {
                            if (!busy) {
                                onGenerateOnPc(pcLangMode, pcLangMode != "zh")
                            }
                        }
                    )
                } else {
                    Text(
                        text = "配对局域网电脑（pc-share）后，可直接由电脑跑 TinyASR + Ollama 生成字幕并缓存到手机。",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textTertiary
                    )
                }

                // Online candidate switcher (when multiple versions exist for the same code)
                if (subtitleState.candidates.size > 1) {
                    HairlineDivider()
                    Text(
                        text = "切换其他候选版本（若时间轴或译文不合适）",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textSecondary
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        subtitleState.candidates.take(5).forEach { cand ->
                            val ratingMark = when {
                                cand.rating > 0 -> "👍"
                                cand.rating < 0 -> "👎"
                                else -> ""
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .border(1.dp, colors.divider, RoundedCornerShape(8.dp))
                                    .clickable(enabled = !subtitleState.isSearching) { onSelectCandidate(cand) }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = cand.title,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = listOfNotNull(
                                            "原语:${cand.sourceLanguage}",
                                            cand.sizeLabel.takeIf { it.isNotBlank() },
                                            "${cand.downloads}次下载",
                                            ratingMark.takeIf { it.isNotEmpty() }
                                        ).joinToString(" · "),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.textTertiary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                if (hasCues) {
                    HairlineDivider()
                    TextButton(
                        onClick = onClearSubtitle,
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text("清除当前视频缓存字幕", color = colors.textSecondary)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("完成", color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
            }
        }
    )
}
