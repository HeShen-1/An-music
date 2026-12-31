package com.anmusic.player.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.anmusic.player.data.AudioPreferenceEngine.StatsMediaScope
import com.anmusic.player.ui.components.HairlineDivider
import com.anmusic.player.ui.screens.AppLockScreen
import com.anmusic.player.ui.screens.LibraryScreen
import com.anmusic.player.ui.screens.MixerScreen
import com.anmusic.player.ui.screens.SettingsScreen
import com.anmusic.player.ui.screens.StatsScreen
import com.anmusic.player.ui.screens.VideoScreen
import com.anmusic.player.ui.theme.AnMusicColors
import com.anmusic.player.viewmodel.AnMusicViewModel
import com.anmusic.player.viewmodel.MainDestination
import com.anmusic.player.viewmodel.SystemAuthPurpose
import com.anmusic.player.viewmodel.UserFeedbackEvent
import com.anmusic.player.viewmodel.failureMessage
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

internal const val SHORT_SNACKBAR_TIMEOUT_MS = 1_500L
internal const val UNDO_SNACKBAR_TIMEOUT_MS = 3_000L

internal fun snackbarDurationFor(event: UserFeedbackEvent): SnackbarDuration =
    if (event.undoLabel != null) SnackbarDuration.Long else SnackbarDuration.Short

internal fun snackbarTimeoutMs(
    event: UserFeedbackEvent,
    calculateRecommendedTimeout: (
        originalTimeoutMillis: Long,
        containsIcons: Boolean,
        containsText: Boolean,
        containsControls: Boolean
    ) -> Long = { ms, _, _, _ -> ms }
): Long {
    val base = if (event.undoLabel != null) UNDO_SNACKBAR_TIMEOUT_MS else SHORT_SNACKBAR_TIMEOUT_MS
    val hasAction = event.undoLabel != null
    return calculateRecommendedTimeout(base, hasAction, true, hasAction)
}

internal fun shouldPreemptFeedback(
    current: UserFeedbackEvent,
    queue: List<UserFeedbackEvent>
): Boolean = queue.firstOrNull() !== current || queue.size > 1

internal fun shouldConsumeFeedbackOnCancel(event: UserFeedbackEvent): Boolean =
    event.undoLabel == null

@Composable
fun AnMusicRoot(
    viewModel: AnMusicViewModel,
    isFullscreenVideo: Boolean,
    isFullscreenLandscape: Boolean,
    canUseSystemAuth: Boolean,
    onAuthenticateSystem: (SystemAuthPurpose, Boolean) -> Unit,
    onToggleFlagSecure: (Boolean) -> Unit,
    onToggleFullscreenVideo: () -> Unit,
    onRotateFullscreenOrientation: () -> Unit,
    onEnterPip: (() -> Unit)?,
    onRequestMediaPermissions: () -> Unit,
    onLaunchSafFolderPicker: () -> Unit,
    onLaunchSubtitlePicker: () -> Unit = {}
) {
    val appState by viewModel.uiState.collectAsStateWithLifecycle()
    val playback by viewModel.libraryPlayback.collectAsStateWithLifecycle()
    val gate by viewModel.playbackGate.collectAsStateWithLifecycle()
    val lockStatus by viewModel.lockStatus.collectAsStateWithLifecycle()
    val systemAuth by viewModel.systemAuth.collectAsStateWithLifecycle()
    val authOutcome by viewModel.systemAuthOutcome.collectAsStateWithLifecycle()
    var videoTouchLocked by androidx.compose.runtime.saveable.rememberSaveable(
        appState.destination,
        appState.isAppLocked,
        appState.isInPictureInPicture
    ) {
        mutableStateOf(false)
    }
    val snackbarHostState = remember { SnackbarHostState() }
    val colors = AnMusicColors.current

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val pip = appState.isInPictureInPicture
    val immersive = pip || (isFullscreenVideo && appState.destination == MainDestination.VIDEO)

    BackHandler(enabled = (appState.showSettingsSheet || appState.showStatsScreen) && !immersive && !appState.isAppLocked) {
        when {
            appState.showSettingsSheet -> viewModel.setSettingsVisible(false)
            appState.showStatsScreen -> viewModel.setStatsVisible(false)
        }
    }

    if (!appState.loaded || appState.isAppLocked) {
        if (pip || !appState.loaded) {
            Box(Modifier.fillMaxSize().background(colors.background), contentAlignment = Alignment.Center) {
                Text(if (appState.loaded) "AnMusic 已锁定" else "正在载入…")
            }
        } else {
            key(appState.lockEntryId) {
                AppLockScreen(
                    status = lockStatus,
                    canUseSystemAuth = canUseSystemAuth,
                    systemAuthPending = systemAuth != null,
                    systemAuthOutcome = authOutcome,
                    onAuthenticateSystem = onAuthenticateSystem,
                    onConsumeSystemAuthOutcome = viewModel::consumeSystemAuthOutcome,
                    onSetupComplete = viewModel::setupFourDigitPin,
                    onVerifyPin = viewModel::verifyPinAndUnlock,
                    onVerifySecurityAnswer = viewModel::verifySecurityAnswer,
                    onResetPin = { token, pin -> viewModel.resetFourDigitPin(token, pin, unlock = true) }
                )
            }
        }
        return
    }

    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val accessibilityManager = LocalAccessibilityManager.current
    val canShowFeedback = windowFocused && !pip && appState.activeRecommendation == null
    if (canShowFeedback) {
        LaunchedEffect(viewModel, lifecycle, snackbarHostState) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    val queue = viewModel.feedback.first { it.isNotEmpty() }
                    val event = queue.first()
                    if (shouldPreemptFeedback(event, queue)) {
                        viewModel.completeFeedback(event, undo = false)
                        continue
                    }
                    var completed = false
                    try {
                        val result = coroutineScope {
                            val preemptJob = launch {
                                viewModel.feedback.first { shouldPreemptFeedback(event, it) }
                                while (true) {
                                    val current = snackbarHostState.currentSnackbarData
                                    if (current != null) {
                                        current.dismiss()
                                        break
                                    }
                                    yield()
                                }
                            }
                            val timeoutMs = snackbarTimeoutMs(event) { ms, icons, text, controls ->
                                accessibilityManager?.calculateRecommendedTimeoutMillis(
                                    originalTimeoutMillis = ms,
                                    containsIcons = icons,
                                    containsText = text,
                                    containsControls = controls
                                ) ?: ms
                            }
                            val timeoutJob = launch {
                                delay(timeoutMs)
                                snackbarHostState.currentSnackbarData?.dismiss()
                            }
                            try {
                                snackbarHostState.showSnackbar(
                                    message = event.message,
                                    actionLabel = event.undoLabel,
                                    withDismissAction = event.undoLabel != null,
                                    duration = snackbarDurationFor(event)
                                )
                            } finally {
                                preemptJob.cancel()
                                timeoutJob.cancel()
                            }
                        }
                        completed = true
                        viewModel.completeFeedback(event, result == SnackbarResult.ActionPerformed)
                    } finally {
                        if (!completed) {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            if (shouldConsumeFeedbackOnCancel(event)) {
                                viewModel.completeFeedback(event, undo = false)
                            }
                        }
                    }
                }
            }
        }
    }
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .then(if (immersive) Modifier else Modifier.statusBarsPadding()),
        containerColor = colors.background,
        topBar = {
            if (!pip && appState.activeRecommendation == null) gate.failureMessage()?.let { message ->
                Row(
                    Modifier.fillMaxWidth().background(colors.surface).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(message, modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
                    TextButton(onClick = { viewModel.clearPlaybackFailure(gate) }) { Text("关闭") }
                }
            }
        },
        snackbarHost = { if (!pip) SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            if (!immersive && !appState.showSettingsSheet && !appState.showStatsScreen) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.background)
                        .navigationBarsPadding()
                ) {
                    HairlineDivider()

                    // Clean 3-tab Bottom Navigation (no redundant bottom mini-bar)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp).selectableGroup(),
                        horizontalArrangement = Arrangement.SpaceAround,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MainDestination.entries.forEach { dest ->
                            val isSelected = appState.destination == dest
                            val icon = when (dest) {
                                MainDestination.LIBRARY -> Icons.Rounded.LibraryMusic
                                MainDestination.MIXER -> Icons.Rounded.Tune
                                MainDestination.VIDEO -> Icons.Rounded.PlayCircleOutline
                            }
                            val label = if (dest == MainDestination.MIXER && playback.audioTrackCount > 0) {
                                "${dest.label} (${playback.audioTrackCount})"
                            } else {
                                dest.label
                            }
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .selectable(selected = isSelected, enabled = !videoTouchLocked, role = Role.Tab) {
                                        viewModel.setDestination(dest)
                                    }
                                    .padding(vertical = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = if (isSelected) colors.accent else colors.textTertiary,
                                    modifier = Modifier.size(21.dp)
                                )
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isSelected) colors.accent else colors.textTertiary
                                )
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when {
                appState.showSettingsSheet && !immersive -> {
                    val folderNamesByPath = remember(appState.folders, appState.importedFolders) {
                        buildMap {
                            appState.folders.forEach { folder ->
                                if (folder.name.isNotBlank()) put(folder.path, folder.name)
                            }
                            appState.importedFolders.forEach { folder ->
                                if (folder.displayName.isNotBlank()) put(folder.treeUri, folder.displayName)
                            }
                        }
                    }
                    SettingsScreen(
                        settings = appState.settings,
                        importedFolders = appState.importedFolders,
                        revokedSafFolders = appState.revokedSafFolders,
                        sourceStatus = appState.sourceStatus,
                        excludedRecommendFolders = appState.excludedRecommendFolders,
                        folderNamesByPath = folderNamesByPath,
                        hiddenEntries = appState.hiddenEntries,
                        canUseSystemAuth = canUseSystemAuth,
                        onAuthenticateSystem = onAuthenticateSystem,
                        lockStatus = lockStatus,
                        systemAuthPending = systemAuth?.purpose == SystemAuthPurpose.SETTINGS_RECOVERY,
                        systemAuthOutcome = authOutcome,
                        onConsumeSystemAuthOutcome = viewModel::consumeSystemAuthOutcome,
                        onResetPin = { token, pin -> viewModel.resetFourDigitPin(token, pin, unlock = false) },
                        onChangePin = viewModel::changePin,
                        onVerifySecurityAnswer = viewModel::verifySecurityAnswer,
                        onBack = { viewModel.setSettingsVisible(false) },
                        onSelectTheme = viewModel::setThemeMode,
                        onSelectFocusPolicy = viewModel::setAudioFocusPolicy,
                        onSelectRelockTimeout = viewModel::setRelockTimeoutSec,
                        onSelectSpeakerGuard = viewModel::setSpeakerGuardMode,
                        onTogglePrivacyMask = viewModel::setPrivacyMaskNotification,
                        onSetPrivacyMaskTitle = viewModel::setPrivacyMaskTitle,
                        onToggleFlagSecure = onToggleFlagSecure,
                        onToggleRecommendDirectPlay = viewModel::setRecommendDirectPlay,
                        onToggleExcludeFolder = viewModel::toggleExcludeFolderFromRecommend,
                        onToggleVideoBgAudio = viewModel::setDefaultVideoBackgroundAudio,
                        onSelectMinDuration = viewModel::setMinAudioDurationSec,
                        onImportSafFolder = onLaunchSafFolderPicker,
                        onRemoveImportedFolder = viewModel::removeImportedFolder,
                        onUnhideFolder = viewModel::unhideFolder,
                        onUnhideMediaItem = viewModel::unhideMediaItem,
                        onRestoreAllHidden = viewModel::restoreAllHidden
                    )
                }

                appState.showStatsScreen && !immersive -> {
                    StatsScreen(
                        appState = appState,
                        playback = playback,
                        buildDashboard = viewModel::buildAudioDashboard,
                        getStatFor = viewModel::getStatFor,
                        onSelectScope = viewModel::setStatsScope,
                        onPlayAudio = viewModel::onMediaItemClicked,
                        onAddOverlay = viewModel::addAsOverlayTrack,
                        onSyncRemoteCatalog = viewModel::syncRemoteAudioCatalog,
                        onScrapeJavMetadata = viewModel::scrapeJavVideoMetadata,
                        onAutoTagAllMedia = { viewModel.autoTagAllMedia(silent = false) },
                        onAddCustomKeyword = viewModel::addCustomPreferenceKeyword,
                        onRemoveCustomKeyword = viewModel::removeCustomPreferenceKeyword,
                        onToggleBlockedKeyword = viewModel::toggleBlockedPreferenceKeyword
                    )
                }

                !pip && appState.destination == MainDestination.LIBRARY -> LibraryScreen(
                    appState = appState,
                    playback = playback,
                    playbackError = gate.failureMessage(),
                    onRequestPermission = onRequestMediaPermissions,
                    onImportSafFolder = onLaunchSafFolderPicker,
                    onRescan = viewModel::rescanLibrary,
                    onOpenStats = { viewModel.setStatsVisible(true, StatsMediaScope.AUDIO) },
                    onOpenSettings = { viewModel.setSettingsVisible(true) },
                    onSelectTab = viewModel::setLibraryTab,
                    onSearchQueryChange = viewModel::setSearchQuery,
                    onSelectSortMode = viewModel::setSortMode,
                    onToggleFavoritesOnly = viewModel::toggleFavoritesOnly,
                    onSelectTag = viewModel::setSelectedTag,
                    onClearFacets = viewModel::clearFacets,
                    onOpenFolder = viewModel::openFolder,
                    onOpenCategory = viewModel::openCategory,
                    onOpenPlaylist = viewModel::openPlaylist,
                    onMediaClick = viewModel::onMediaItemClicked,
                    onPlayAsAudioPrimary = viewModel::playAsAudioPrimary,
                    onAddOverlay = viewModel::addAsOverlayTrack,
                    onAddOverlaysBatch = viewModel::addMultipleOverlayTracks,
                    onCreatePlaylist = viewModel::createPlaylistWithMedia,
                    onCreatePlaylistWithFolders = viewModel::createPlaylistWithFolders,
                    onRenamePlaylist = viewModel::renamePlaylist,
                    onDeletePlaylist = viewModel::deletePlaylist,
                    onAddMediaToPlaylist = viewModel::addMediaBatchToPlaylist,
                    onAddFoldersToPlaylist = viewModel::addFoldersToPlaylist,
                    onRemoveMediaFromPlaylist = viewModel::removeMediaFromPlaylist,
                    onRemoveMediaBatchFromPlaylist = viewModel::removeMediaBatchFromPlaylist,
                    resolvePlaylistItems = viewModel::resolvePlaylistItems,
                    getStatFor = viewModel::getStatFor,
                    statsOverview = viewModel::statsOverview,
                    onPlayRecommendation = viewModel::playRecommendation,
                    onTriggerRecommendation = viewModel::triggerUnderListenedRecommendation,
                    onRerollRecommendation = viewModel::rerollRecommendation,
                    onDismissRecommendation = viewModel::dismissRecommendation,
                    onToggleFavorite = viewModel::toggleFavorite,
                    onSetFavoritesBatch = viewModel::setFavoritesBatch,
                    onAddTag = viewModel::addTagToMedia,
                    onAddTagBatch = viewModel::addTagBatch,
                    onRemoveTag = viewModel::removeTagFromMedia,
                    onRenameTag = viewModel::renameTag,
                    onToggleExcludeMedia = viewModel::toggleExcludeMediaFromRecommend,
                    onSetExcludeMediaBatch = viewModel::setExcludeMediaBatch,
                    onToggleExcludeFolder = viewModel::toggleExcludeFolderFromRecommend,
                    onSetExcludeFoldersBatch = viewModel::setExcludeFoldersBatch,
                    onHideMediaItems = viewModel::hideMediaItems,
                    onHideFolders = viewModel::hideFolders,
                    onPlayFoldersAsQueue = viewModel::playFoldersAsQueue,
                    onAddFoldersAsOverlay = viewModel::addFoldersAsOverlayTracks,
                    onSaveWebDavSource = viewModel::saveWebDavSource,
                    webDavCredentialNeedsEntry = viewModel::webDavCredentialNeedsEntry,
                    onTestWebDavSource = viewModel::testWebDavSource,
                    onNavigateWebDavAncestor = viewModel::navigateWebDavAncestor,
                    onDeleteWebDavSource = viewModel::deleteWebDavSource,
                    onOpenWebDavSource = viewModel::openWebDavSource,
                    onOpenWebDavDirectory = viewModel::openWebDavDirectory,
                    onNavigateWebDavUp = viewModel::navigateWebDavUp,
                    onRefreshWebDav = viewModel::refreshWebDavCurrent,
                    onStartLanDiscovery = viewModel::startLanDiscovery,
                    onStopLanDiscovery = viewModel::stopLanDiscovery,
                    onRefreshLanDiscovery = viewModel::refreshLanDiscovery,
                    onConnectLanPc = viewModel::connectLanPc,
                    onMigrateLanPcEndpoint = viewModel::migrateLanPcEndpoint,
                    onUpdateWebDavPassword = viewModel::updateWebDavPassword,
                    onLoadRemoteImage = viewModel::loadRemoteImage,
                    remoteImageErrorHint = viewModel::remoteImageErrorHint
                )

                !pip && appState.destination == MainDestination.MIXER -> MixerScreen(
                    mixerState = viewModel.mixerState.collectAsStateWithLifecycle().value,
                    presets = appState.mixPresets,
                    playlists = appState.playlists,
                    allMedia = appState.allMedia,
                    bookmarksByUri = appState.bookmarksByUri,
                    aliases = appState.aliases,
                    resolvePlaylistItems = viewModel::resolvePlaylistItems,
                    onGoToLibrary = { viewModel.setDestination(MainDestination.LIBRARY) },
                    onToggleGlobalPauseResume = viewModel::toggleGlobalPauseResume,
                    onSetGlobalStereo = viewModel::setGlobalStereoConfig,
                    onStartSleepTimer = viewModel::startSleepTimer,
                    onCancelSleepTimer = viewModel::cancelSleepTimer,
                    onPrimaryPrevious = viewModel::primaryPrevious,
                    onPrimaryNext = viewModel::primaryNext,
                    onToggleTrackPlay = viewModel::toggleTrackPlay,
                    onSeekTrack = viewModel::seekTrack,
                    onJumpToBookmark = viewModel::jumpToBookmark,
                    onSeekTrackBackward15s = viewModel::seekTrackBackward15s,
                    onSeekTrackForward15s = viewModel::seekTrackForward15s,
                    onSetTrackVolume = viewModel::setTrackVolume,
                    onSetTrackSpeed = viewModel::setTrackSpeed,
                    onCycleTrackLoop = viewModel::cycleTrackLoop,
                    onToggleTrackMute = viewModel::toggleTrackMute,
                    onToggleTrackSolo = viewModel::toggleTrackSolo,
                    onAddBookmark = viewModel::addBookmark,
                    onDeleteBookmark = viewModel::deleteBookmark,
                    onSetTrackAbStart = viewModel::setTrackAbStart,
                    onSetTrackAbEnd = viewModel::setTrackAbEnd,
                    onClearTrackAbLoop = viewModel::clearTrackAbLoop,
                    onRemoveOverlay = viewModel::removeOverlayTrack,
                    onSwitchTrackMedia = viewModel::switchTrackMedia,
                    onSwitchTrackQueueIndex = viewModel::switchTrackQueueIndex,
                    onSavePreset = viewModel::saveCurrentMixPreset,
                    onRestorePreset = viewModel::restoreMixPreset,
                    onDeletePreset = viewModel::deleteMixPreset
                )

                else -> VideoScreen(
                    mixerState = viewModel.mixerState.collectAsStateWithLifecycle().value,
                    subtitleState = viewModel.videoSubtitleState.collectAsStateWithLifecycle().value,
                    allMedia = appState.allMedia,
                    playlists = appState.playlists,
                    mediaStats = appState.mediaStats,
                    tagsByUri = appState.tagsByUri,
                    aliases = appState.aliases,
                    getStatFor = viewModel::getStatFor,
                    onOpenVideoStats = { viewModel.setStatsVisible(true, StatsMediaScope.VIDEO) },
                    videoPlayer = viewModel.getVideoExoPlayer(),
                    isFullscreen = isFullscreenVideo,
                    isFullscreenLandscape = isFullscreenLandscape,
                    isInPip = pip,
                    isTouchLocked = videoTouchLocked,
                    onTouchLockChanged = { videoTouchLocked = it },
                    onToggleFullscreen = onToggleFullscreenVideo,
                    onRotateFullscreenOrientation = onRotateFullscreenOrientation,
                    onEnterPip = onEnterPip,
                    onOpenVideo = { item, queue -> viewModel.openVideo(item, queue) },
                    onToggleVideoPlay = viewModel::toggleVideoPlay,
                    onVideoPrevious = viewModel::videoPrevious,
                    onVideoNext = viewModel::videoNext,
                    onCycleVideoLoopMode = viewModel::cycleVideoLoopMode,
                    onSeekVideo = viewModel::seekVideo,
                    onSeekVideoBackward15s = viewModel::seekVideoBackward15s,
                    onSeekVideoForward15s = viewModel::seekVideoForward15s,
                    onSetVideoVolume = viewModel::setVideoVolume,
                    onSetVideoSpeed = viewModel::setVideoSpeed,
                    onSetVideoTemporarySpeed = viewModel::setVideoTemporarySpeed,
                    onToggleVideoMute = viewModel::toggleVideoMute,
                    onSetVideoBackgroundAudio = viewModel::setCurrentVideoBackgroundAudio,
                    onRetryVideo = viewModel::retryVideo,
                    onCloseVideo = {
                        if (isFullscreenVideo) onToggleFullscreenVideo()
                        viewModel.closeVideoAndReturn()
                    },
                    onToggleAudioTrackPlay = viewModel::toggleTrackPlay,
                    onSetAudioTrackVolume = viewModel::setTrackVolume,
                    onToggleAudioTrackMute = viewModel::toggleTrackMute,
                    onToggleAudioTrackSolo = viewModel::toggleTrackSolo,
                    onHideMediaItems = viewModel::hideMediaItems,
                    onAddMediaToPlaylist = viewModel::addMediaBatchToPlaylist,
                    onCreatePlaylist = viewModel::createPlaylistWithMedia,
                    onAddOverlaysBatch = viewModel::addMultipleOverlayTracks,
                    onGoToMixer = {
                        if (isFullscreenVideo) onToggleFullscreenVideo()
                        viewModel.setDestination(MainDestination.MIXER)
                    },
                    onSetSubtitleEnabled = viewModel::setVideoSubtitlesEnabled,
                    onAdjustSubtitleOffset = viewModel::adjustVideoSubtitleOffset,
                    onResetSubtitleOffset = viewModel::resetVideoSubtitleOffset,
                    onSearchOnlineSubtitle = viewModel::searchOnlineVideoSubtitle,
                    onSelectOnlineSubtitleCandidate = viewModel::selectOnlineSubtitleCandidate,
                    onGenerateSubtitleOnPc = viewModel::generateVideoSubtitleOnLanPc,
                    onImportSubtitleFile = onLaunchSubtitlePicker,
                    onClearSubtitle = viewModel::clearCurrentVideoSubtitle
                )
            }
        }
    }
}
