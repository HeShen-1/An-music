package com.anmusic.player.viewmodel

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.anmusic.player.AnMusicApp
import com.anmusic.player.audio.PlaybackGate
import com.anmusic.player.audio.isAllowed
import com.anmusic.player.audio.MixerMath
import com.anmusic.player.audio.MultiTrackPlaybackEngine
import com.anmusic.player.data.AppPersistenceRepository.PersistedState
import com.anmusic.player.data.DirectoryListing
import com.anmusic.player.data.LanDiscoveryManager
import com.anmusic.player.data.LanPairing
import com.anmusic.player.data.RemoteImageLoader
import com.anmusic.player.data.LocalMediaScanner
import com.anmusic.player.data.MediaAutoClassifier
import com.anmusic.player.data.hiddenEntries
import com.anmusic.player.data.hideItems
import com.anmusic.player.data.reconcileScan
import com.anmusic.player.data.restoreHidden
import com.anmusic.player.data.visibleTo
import com.anmusic.player.data.StatsRecommender
import com.anmusic.player.data.WebDavClient
import com.anmusic.player.model.AppSettings
import com.anmusic.player.model.AutoCategoryGroup
import com.anmusic.player.model.ExternalAudioFocusPolicy
import com.anmusic.player.model.HiddenItemEntry
import com.anmusic.player.model.ImportedFolder
import com.anmusic.player.model.LanDiscoveredPeer
import com.anmusic.player.model.LibrarySortMode
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.MediaFolder
import com.anmusic.player.model.MediaKind
import com.anmusic.player.model.MediaStat
import com.anmusic.player.model.MixPreset
import com.anmusic.player.model.MixerUiState
import com.anmusic.player.model.Playlist
import com.anmusic.player.model.SpeakerGuardMode
import com.anmusic.player.model.ThemeMode
import com.anmusic.player.model.TimestampBookmark
import com.anmusic.player.model.WebDavEntry
import com.anmusic.player.model.WebDavSource
import com.anmusic.player.security.AuthResult
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class LibraryTab(val label: String) {
    ALL("全部"),
    AUDIO("音频"),
    VIDEO("视频"),
    CATEGORIES("分类"),
    FOLDERS("文件夹"),
    PLAYLISTS("歌单"),
    WEBDAV("远程")
}

enum class MainDestination(val label: String) {
    LIBRARY("曲库"),
    MIXER("混音"),
    VIDEO("视频")
}

data class UserFeedbackEvent(
    val message: String,
    val undoLabel: String? = null,
    val onUndo: (() -> Unit)? = null
)

enum class SystemAuthPurpose { UNLOCK, LOCK_RECOVERY, SETTINGS_RECOVERY }

data class SystemAuthOperation(val id: Long, val purpose: SystemAuthPurpose)
data class SystemAuthOutcome(val operation: SystemAuthOperation, val result: AuthResult? = null, val error: String? = null)

data class LibraryPlayback(
    val primaryUri: String? = null,
    val overlayUris: Set<String> = emptySet(),
    val playingUris: Set<String> = emptySet(),
    val activeTrackCount: Int = 0,
    val audioTrackCount: Int = 0,
    val overlayCounts: Map<String, Int> = emptyMap(),
    val overlayTrackCount: Int = 0
)

fun PlaybackGate.failureMessage(): String? = when (this) {
    PlaybackGate.BlockedHeadphonesOnly -> "仅耳机模式已开启，请连接有线耳机或蓝牙耳机"
    PlaybackGate.ForegroundUnavailable -> "无法启动后台播放服务，请返回应用后重试"
    PlaybackGate.FocusDenied -> "系统未授予音频焦点，请稍后重试"
    PlaybackGate.OverlayLimitReached -> "混音台已达上限（最多 ${MixerMath.MAX_OVERLAY_TRACKS} 条叠音），请先移除部分音轨"
    PlaybackGate.OverlayCreationFailed -> "无法创建音轨，请先移除部分音轨或稍后重试"
    else -> null
}

data class RecommendationState(
    val item: LocalMediaItem,
    val scopeQueue: List<LocalMediaItem>,
    val scopeLabel: String,
    val preferAudio: Boolean,
    val browserGeneration: Long?
)

data class AppUiState(
    val destination: MainDestination = MainDestination.LIBRARY,
    val libraryTab: LibraryTab = LibraryTab.ALL,
    val searchQuery: String = "",
    val sortMode: LibrarySortMode = LibrarySortMode.RECENT_ADDED,
    val favoritesOnly: Boolean = false,
    val selectedTag: String? = null,
    val selectedFolderPath: String? = null,
    val selectedCategoryId: String? = null,
    val selectedPlaylistId: String? = null,
    val isScanning: Boolean = false,
    val hasAudioPermission: Boolean = false,
    val hasVideoPermission: Boolean = false,
    val sourceStatus: Map<String, LocalMediaScanner.SourceStatus> = emptyMap(),
    val revokedSafFolders: Set<String> = emptySet(),
    val aliases: Map<String, String> = emptyMap(),
    val folderMembers: Map<String, Set<String>> = emptyMap(),
    val allMedia: List<LocalMediaItem> = emptyList(),
    val autoCategories: List<AutoCategoryGroup> = emptyList(),
    val hiddenMediaUris: Set<String> = emptySet(),
    val hiddenFolderPaths: Set<String> = emptySet(),
    val hiddenEntries: List<HiddenItemEntry> = emptyList(),
    val folders: List<MediaFolder> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val mixPresets: List<MixPreset> = emptyList(),
    val importedFolders: List<ImportedFolder> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val showSettingsSheet: Boolean = false,
    val isInPictureInPicture: Boolean = false,
    // Lock & Privacy
    val isAppLocked: Boolean = true,
    val lockEntryId: Long = 0L,
    val loaded: Boolean = false,
    val hasSelectedVideoAccess: Boolean = false,
    // Stats, Favorites, Tags, Bookmarks, Recommendations
    val mediaStats: Map<String, MediaStat> = emptyMap(),
    val bookmarksByUri: Map<String, List<TimestampBookmark>> = emptyMap(),
    val favoriteUris: Set<String> = emptySet(),
    val tagsByUri: Map<String, List<String>> = emptyMap(),
    val excludedRecommendUris: Set<String> = emptySet(),
    val excludedRecommendFolders: Set<String> = emptySet(),
    val activeRecommendation: RecommendationState? = null,
    val recommendationStatus: String? = null,
    // WebDAV Cloud Browser & LAN PC Share
    val webDavSources: List<WebDavSource> = emptyList(),
    val activeWebDavSourceId: String? = null,
    val webDavPathStack: List<String> = emptyList(),
    val directoryListing: DirectoryListing = DirectoryListing(),
    val remoteMedia: Map<String, LocalMediaItem> = emptyMap(),
    val discoveredLanPeers: List<LanDiscoveredPeer> = emptyList(),
    val isDiscoveringLanPeers: Boolean = false
) {
    private val listingMatchesPath: Boolean
        get() = activeWebDavSourceId != null && directoryListing.sourceId == activeWebDavSourceId &&
            directoryListing.path == webDavPathStack.lastOrNull()
    val webDavEntries: List<WebDavEntry>
        get() = if (listingMatchesPath && !directoryListing.loading) directoryListing.entries else emptyList()
    val isWebDavLoading: Boolean
        get() = activeWebDavSourceId != null && (!listingMatchesPath || directoryListing.loading)
    val webDavError: String? get() = directoryListing.error.takeIf { listingMatchesPath }
}

internal fun libraryPlaybackOf(mixer: MixerUiState): LibraryPlayback {
    val audio = mixer.allAudioTracks
    val overlayCounts = mixer.overlayTracks.groupingBy { it.media.uri }.eachCount()
    return LibraryPlayback(
        primaryUri = mixer.primaryTrack?.media?.uri,
        overlayUris = overlayCounts.keys,
        playingUris = audio.filter { it.isPlaying }.mapTo(hashSetOf()) { it.media.uri }.apply {
            if (mixer.videoTrack.isPlaying) mixer.videoTrack.media?.let { add(it.uri) }
        },
        activeTrackCount = mixer.activeTrackCount,
        audioTrackCount = audio.size,
        overlayCounts = overlayCounts,
        overlayTrackCount = mixer.overlayTracks.size
    )
}

internal fun AppUiState.withDiscoveredLanPeers(peers: List<LanDiscoveredPeer>) = copy(discoveredLanPeers = peers)

internal fun List<WebDavSource>.matchingLanSource(existingId: String?, deviceId: String?, baseUrl: String): WebDavSource? {
    if (existingId != null) return find { it.id == existingId }
    if (!deviceId.isNullOrBlank()) find { it.isLanPc && it.deviceId.equals(deviceId, ignoreCase = true) }?.let { return it }
    return find {
        it.isLanPc && !it.endpointSuperseded &&
            (deviceId.isNullOrBlank() || it.deviceId.isNullOrBlank() || it.deviceId.equals(deviceId, ignoreCase = true)) &&
            it.baseUrl.trimEnd('/').equals(baseUrl.trimEnd('/'), ignoreCase = true)
    }
}

internal fun resolveWebDavTestTarget(
    source: WebDavSource,
    old: WebDavSource?,
    discoveredPeers: List<LanDiscoveredPeer>
): Result<WebDavSource> {
    if (LanPairing.isSupersededAddress(old, source.baseUrl)) {
        return Result.failure(java.io.IOException(LanPairing.SUPERSEDED_MESSAGE))
    }
    val target = if (old?.isLanPc == true && source.deviceId == null) {
        source.copy(deviceId = old.deviceId)
    } else source
    if (old != null && LanPairing.findConflictingPeer(target, discoveredPeers) != null) {
        return Result.failure(java.io.IOException(LanPairing.SUPERSEDED_MESSAGE))
    }
    return Result.success(target)
}

private fun connectionError(message: String?): String =
    message?.takeIf { it.contains("HTTP 401") || it.contains("HTTP 429") ||
        it == LanPairing.SUPERSEDED_MESSAGE || it == "电脑设备标识无效" || it == "电脑设备标识不匹配，请重新确认地址" }
        ?: "无法连接，请检查服务器地址、网络和共享目录"

internal suspend fun StateFlow<AppUiState>.testAndSave(
    source: WebDavSource,
    old: WebDavSource?,
    openRoot: Boolean,
    save: suspend (WebDavSource, WebDavSource?, Boolean) -> String?
): String? {
    try {
        WebDavClient.validateSource(source)
    } catch (_: IllegalArgumentException) {
        return "服务器地址或共享目录无效"
    }
    if (LanPairing.isSupersededAddress(old, source.baseUrl)) return LanPairing.SUPERSEDED_MESSAGE
    if (old != null && LanPairing.findConflictingPeer(source, value.discoveredLanPeers) != null) {
        return LanPairing.SUPERSEDED_MESSAGE
    }
    val result = WebDavClient.listDirectory(source, source.rootPath)
    result.errorMessage?.let { return connectionError(it) }
    if (source.isLanPc && source.deviceId != null &&
        (result.deviceId == null || !source.deviceId.equals(result.deviceId, ignoreCase = true))
    ) {
        return "电脑设备标识不匹配，请重新确认地址"
    }
    val id = source.deviceId ?: result.deviceId
    val existing = if (openRoot && source.isLanPc && old == null) {
        // Resolve the identity after probing, including manual connections with no advertised ID.
        value.webDavSources.matchingLanSource(null, id, source.baseUrl)
    } else old
    val bound = source.copy(
        id = existing?.id ?: source.id,
        deviceId = id ?: existing?.deviceId,
        endpointSuperseded = false
    )
    return save(bound, existing, openRoot)
}

internal class PlaybackNavigation(private val state: MutableStateFlow<AppUiState>) {
    private data class VideoReturnOrigin(
        val destination: MainDestination,
        val tab: LibraryTab,
        val folder: String?,
        val category: String?,
        val playlist: String?,
        val sourceId: String?,
        val stack: List<String>
    )

    private var videoReturnOrigin: VideoReturnOrigin? = null

    fun openingVideo() {
        val ui = state.value
        videoReturnOrigin = if (ui.destination == MainDestination.VIDEO) null else VideoReturnOrigin(
            destination = ui.destination,
            tab = ui.libraryTab,
            folder = ui.selectedFolderPath.takeIf { ui.libraryTab == LibraryTab.FOLDERS },
            category = ui.selectedCategoryId.takeIf { ui.libraryTab == LibraryTab.CATEGORIES },
            playlist = ui.selectedPlaylistId.takeIf { ui.libraryTab == LibraryTab.PLAYLISTS },
            sourceId = ui.activeWebDavSourceId.takeIf { ui.libraryTab == LibraryTab.WEBDAV },
            stack = if (ui.libraryTab == LibraryTab.WEBDAV) ui.webDavPathStack else emptyList()
        )
    }

    fun setDestination(dest: MainDestination) {
        state.update { it.copy(destination = dest) }
    }

    fun setLibraryTab(tab: LibraryTab) {
        state.update {
            it.copy(
                libraryTab = tab,
                selectedCategoryId = it.selectedCategoryId.takeIf { tab == LibraryTab.CATEGORIES },
                selectedFolderPath = it.selectedFolderPath.takeIf { tab == LibraryTab.FOLDERS },
                selectedPlaylistId = it.selectedPlaylistId.takeIf { tab == LibraryTab.PLAYLISTS }
            )
        }
    }

    fun clearVideoOrigin() {
        videoReturnOrigin = null
    }

    fun closeVideoAndReturn(close: () -> Unit, navigate: (WebDavSource, List<String>) -> Unit) {
        val origin = videoReturnOrigin
        clearVideoOrigin()
        close()
        if (origin == null) return
        if (origin.destination != MainDestination.LIBRARY) return setDestination(origin.destination)
        state.update { current ->
            val validFolder = origin.folder?.takeIf { path -> current.folders.isEmpty() || current.folders.any { it.path == path } }
            val validPlaylist = origin.playlist?.takeIf { id -> current.playlists.isEmpty() || current.playlists.any { it.id == id } }
            current.copy(
                destination = origin.destination,
                libraryTab = origin.tab,
                selectedFolderPath = if (origin.tab == LibraryTab.FOLDERS) validFolder else null,
                selectedCategoryId = if (origin.tab == LibraryTab.CATEGORIES) origin.category else null,
                selectedPlaylistId = if (origin.tab == LibraryTab.PLAYLISTS) validPlaylist else null
            )
        }
        if (origin.tab != LibraryTab.WEBDAV || origin.sourceId == null) return
        val ui = state.value
        val source = ui.webDavSources.find { it.id == origin.sourceId } ?: return
        // Keep the live listing (including in-flight results) unless the browser actually moved.
        if (origin.stack.isNotEmpty() && (ui.activeWebDavSourceId != source.id || ui.webDavPathStack != origin.stack ||
                ui.directoryListing.sourceId != source.id || ui.directoryListing.path != origin.stack.last())) {
            navigate(source, origin.stack)
        }
    }
}

internal fun addSingleOverlay(
    item: LocalMediaItem,
    mixer: StateFlow<MixerUiState>,
    add: (List<LocalMediaItem>, Int) -> PlaybackGate,
    feedback: (String) -> Unit
) {
    val gate = add(listOf(item), 0)
    val current = mixer.value
    val total = current.audioTrackCount
    val message = when (gate) {
        PlaybackGate.Allowed -> {
            val count = current.overlayTracks.count { it.media.uri == item.uri }
            if (count > 1) "已加入混音台（${item.title} ×$count，共 $total 轨）" else "已加入混音台（共 $total 轨）"
        }
        is PlaybackGate.AllowedAutoMuted -> "已加入混音台（共 $total 轨，外放已自动静音，前往混音台可开声）"
        else -> gate.failureMessage()
    }
    message?.let(feedback)
}

internal fun MixerUiState.addOverlayBatch(
    items: List<LocalMediaItem>,
    add: (LocalMediaItem) -> PlaybackGate,
    present: (PlaybackGate) -> Unit
): String? {
    if (items.isEmpty()) return null
    val slots = MixerMath.remainingOverlaySlots(overlayTracks.size)
    if (slots == 0) return PlaybackGate.OverlayLimitReached.failureMessage()
    var added = 0
    var autoMuted = false
    for (item in items.take(slots)) {
        val gate = add(item)
        if (!gate.isAllowed) {
            present(gate)
            break
        }
        if (gate is PlaybackGate.AllowedAutoMuted && gate.trackIds.isNotEmpty()) autoMuted = true
        added++
    }
    val summary = when {
        added == slots && items.size > slots ->
            "已加入 $added 条叠音（最多同时支持 ${MixerMath.MAX_OVERLAY_TRACKS} 条叠音，其余已跳过）"
        added > 0 -> "已叠加 $added 条音轨"
        else -> return null
    }
    return if (autoMuted) "$summary，外放已自动静音，前往混音台可开声" else summary
}

internal fun AppUiState.folderItems(paths: List<String>): List<LocalMediaItem> {
    val selected = paths.toSet()
    val byUri = allMedia.associateBy { aliases[it.uri] ?: it.uri }
    fun stat(item: LocalMediaItem) = mediaStats[aliases[item.uri] ?: item.uri]
    return folders.filter { it.path in selected }.flatMap { folder ->
        val items = folderMembers[folder.path].orEmpty().mapNotNull { byUri[aliases[it] ?: it] }
        when (sortMode) {
            LibrarySortMode.RECENT_ADDED -> items.sortedByDescending { it.dateModifiedSec }
            LibrarySortMode.LEAST_PLAYED -> items.sortedWith(compareBy(
                { stat(it)?.playCount ?: 0 }, { stat(it)?.totalListenMs ?: 0L }, { it.title.lowercase(Locale.getDefault()) }
            ))
            LibrarySortMode.MOST_PLAYED -> items.sortedWith(compareByDescending<LocalMediaItem> { stat(it)?.playCount ?: 0 }
                .thenByDescending { stat(it)?.totalListenMs ?: 0L })
            LibrarySortMode.RECENT_PLAYED -> items.sortedByDescending { stat(it)?.lastPlayedAtMs ?: 0L }
        }
    }.distinctBy { aliases[it.uri] ?: it.uri }
}

@OptIn(UnstableApi::class)
class AnMusicViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as AnMusicApp
    private val persistence = app.persistenceRepository
    private val scanner = app.mediaScanner
    private val engine: MultiTrackPlaybackEngine by lazy { app.playbackEngine }

    val mixerState: StateFlow<MixerUiState> get() = engine.uiState

    val lockStatus = persistence.security.status
    val playbackGate get() = engine.playbackGate
    val libraryPlayback by lazy { mixerState.map { mixer ->
        libraryPlaybackOf(mixer)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), LibraryPlayback()) }
    private val _uiState = MutableStateFlow(AppUiState())
    val uiState: StateFlow<AppUiState> = _uiState.asStateFlow()
    private val navigation = PlaybackNavigation(_uiState)

    private val remoteImageLoader by lazy {
        RemoteImageLoader(viewModelScope, { persistence.load().webDavSources }, persistence::sourceForAccess)
    }
    private var discoveryRequested = false
    private val discovery = lazy {
        LanDiscoveryManager(app, viewModelScope).also { manager ->
            viewModelScope.launch {
                manager.peers.collect { peers ->
                    persistence.updateDiscoveredLanPeers(peers)
                    _uiState.update { it.withDiscoveredLanPeers(peers) }
                }
            }
            viewModelScope.launch {
                manager.isDiscovering.collect { active -> _uiState.update { it.copy(isDiscoveringLanPeers = active) } }
            }
        }
    }

    override fun onCleared() {
        stopLanDiscovery()
        super.onCleared()
    }

    private val _feedback = MutableStateFlow<List<UserFeedbackEvent>>(emptyList())
    val feedback = _feedback.asStateFlow()

    private var scanJob: Job? = null
    // Keep all three unfiltered collections together so a restore never mixes two scans.
    private var rawScan: LocalMediaScanner.ScanResult? = null
    private var libraryGeneration = 0L
    private var mediaAccessInitialized = false
    private var backgroundedAtElapsedMs: Long? = null
    private var relockJob: Job? = null
    private var relockedDuringDeparture = false
    private var lastRecommendedUri: String? = null
    private var lockEntry = 0L
    private var attemptedAutoAuth = -1L
    private var authSerial = 0L
    private var recoveryInProgress = false
    private val _systemAuth = MutableStateFlow<SystemAuthOperation?>(null)
    val systemAuth = _systemAuth.asStateFlow()
    private val _systemAuthOutcome = MutableStateFlow<SystemAuthOutcome?>(null)
    val systemAuthOutcome = _systemAuthOutcome.asStateFlow()
    var safPickerInFlight = false
        private set
    // Only an active in-app BiometricPrompt exempts onStop; full-screen SAF pickers must still
    // run background lock timing and video background policies when the Activity stops.
    val hasExternalTransition get() = _systemAuth.value != null

    private data class RecommendationStart(val card: RecommendationState, val trackId: String?)
    private var startingRecommendation: RecommendationStart? = null

    init {
        viewModelScope.launch {
            persistence.mediaStats.collect { stats ->
                _uiState.update { it.copy(mediaStats = stats) }
            }
        }
        viewModelScope.launch {
            persistence.browser.listing.collect { listing ->
                if (listing.generation != persistence.browser.listing.value.generation) return@collect
                if (listing.sourceId != null && listing.sourceId == _uiState.value.activeWebDavSourceId &&
                    listing.path == _uiState.value.webDavPathStack.lastOrNull()
                ) {
                    persistence.awaitLoaded()
                    if (listing == persistence.browser.listing.value) {
                        publishPersisted(persistence.load())
                        _uiState.update { it.copy(directoryListing = listing) }
                    }
                }
            }
        }
    }

    suspend fun prepare() {
        if (_uiState.value.loaded) return
        val saved = persistence.awaitLoaded()
        publishPersisted(saved)
        refreshLibrary()
        _uiState.update { it.copy(loaded = true) }
        viewModelScope.launch {
            mixerState.collect { mixer ->
                val request = startingRecommendation ?: return@collect
                val started = if (request.trackId == null) {
                    mixer.videoTrack.media?.uri == request.card.item.uri && mixer.videoTrack.isPlaying
                } else {
                    mixer.allAudioTracks.any { it.trackId == request.trackId && it.media.uri == request.card.item.uri && it.isPlaying }
                }
                val mediaError = if (request.trackId == null) mixer.videoTrack.errorMessage
                    else mixer.allAudioTracks.firstOrNull { it.trackId == request.trackId }?.errorMessage
                if (mediaError != null) {
                    startingRecommendation = null
                    _uiState.update { it.copy(recommendationStatus = "无法开始播放，请重试或换一首") }
                } else if (started && _uiState.value.activeRecommendation == request.card) {
                    val showVideo = request.trackId == null
                    dismissRecommendation()
                    if (showVideo) setDestination(MainDestination.VIDEO)
                }
            }
        }
        viewModelScope.launch {
            playbackGate.collect { gate ->
                if (gate.failureMessage() != null) startingRecommendation = null
            }
        }
    }

    fun completeFeedback(event: UserFeedbackEvent, undo: Boolean) {
        if (_feedback.value.firstOrNull() !== event) return
        _feedback.update { it.drop(1) }
        if (undo) event.onUndo?.invoke()
    }

    private fun enqueueFeedback(event: UserFeedbackEvent) {
        _feedback.update { it + event }
    }

    private fun publishPersisted(saved: PersistedState) {
        _uiState.update {
            it.copy(
                playlists = saved.playlists,
                mixPresets = saved.mixPresets,
                importedFolders = saved.importedFolders,
                settings = saved.settings,
                mediaStats = persistence.mediaStats.value,
                bookmarksByUri = saved.bookmarksByUri,
                favoriteUris = saved.favoriteUris,
                tagsByUri = saved.tagsByUri,
                selectedTag = it.selectedTag?.takeIf { tag -> saved.tagsByUri.values.any { tags -> tag in tags } },
                excludedRecommendUris = saved.excludedRecommendUris,
                excludedRecommendFolders = saved.excludedRecommendFolders,
                webDavSources = saved.webDavSources,
                remoteMedia = if (saved.remoteMedia.isEmpty()) saved.currentBrowsedRemoteMedia
                    else saved.remoteMedia + saved.currentBrowsedRemoteMedia,
                aliases = saved.aliases
            )
        }
    }

    fun getVideoExoPlayer(): ExoPlayer? = engine.getVideoExoPlayer()

    suspend fun setupFourDigitPin(pin: String, question: String, answer: String): AuthResult =
        commitUnlock { persistence.security.enrollPin(pin, question, answer.trim()) }

    suspend fun verifyPinAndUnlock(pin: String): AuthResult =
        commitUnlock { persistence.security.verifyPin(pin) }

    suspend fun changePin(oldPin: String, newPin: String): AuthResult =
        persistence.security.changePin(oldPin, newPin)

    suspend fun verifySecurityAnswer(answer: String): AuthResult =
        persistence.security.verifyRecoveryAnswer(answer.trim())

    suspend fun resetFourDigitPin(token: String, newPin: String, unlock: Boolean): AuthResult =
        if (unlock) commitUnlock { persistence.security.resetPin(token, newPin) }
        else persistence.security.resetPin(token, newPin)

    private suspend fun commitUnlock(action: suspend () -> AuthResult): AuthResult {
        val entry = lockEntry
        val result = action()
        if (result == AuthResult.Committed && entry == lockEntry && backgroundedAtElapsedMs == null) unlockApp()
        return result
    }

    private fun unlockApp() {
        _uiState.update { it.copy(isAppLocked = false) }
    }

    fun beginSystemAuth(purpose: SystemAuthPurpose, auto: Boolean): SystemAuthOperation? {
        val state = _uiState.value
        if (!state.loaded || !lockStatus.value.configured || lockStatus.value.unavailable ||
            _systemAuth.value != null || recoveryInProgress || backgroundedAtElapsedMs != null ||
            state.isAppLocked != (purpose != SystemAuthPurpose.SETTINGS_RECOVERY)
        ) return null
        if (auto && attemptedAutoAuth == lockEntry) return null
        if (purpose == SystemAuthPurpose.UNLOCK) attemptedAutoAuth = lockEntry
        _systemAuthOutcome.value = null
        return SystemAuthOperation(++authSerial, purpose).also { _systemAuth.value = it }
    }

    fun completeSystemAuth(id: Long, success: Boolean, error: String? = null) {
        val operation = _systemAuth.value?.takeIf { it.id == id } ?: return
        if (recoveryInProgress) return
        if (!success) {
            _systemAuth.value = null
            _systemAuthOutcome.value = SystemAuthOutcome(operation, error = error)
            return
        }
        if (operation.purpose == SystemAuthPurpose.UNLOCK) {
            _systemAuth.value = null
            unlockApp()
            return
        }
        recoveryInProgress = true
        val entry = lockEntry
        viewModelScope.launch {
            try {
                val result = persistence.security.onSystemRecoveryAuthenticated()
                if (entry == lockEntry && _systemAuth.value?.id == operation.id) {
                    _systemAuthOutcome.value = SystemAuthOutcome(operation, result)
                }
            } finally {
                if (_systemAuth.value?.id == operation.id) _systemAuth.value = null
                recoveryInProgress = false
            }
        }
    }

    fun consumeSystemAuthOutcome(id: Long) {
        if (_systemAuthOutcome.value?.operation?.id == id) _systemAuthOutcome.value = null
    }

    fun beginSafPicker(): Boolean {
        if (safPickerInFlight) return false
        safPickerInFlight = true
        return true
    }

    fun finishSafPicker() { safPickerInFlight = false }

    fun onAppForegrounded() {
        engine.onAppForegrounded()
        val bgAt = backgroundedAtElapsedMs ?: return
        if (SystemClock.elapsedRealtime() - bgAt >= _uiState.value.settings.relockTimeoutSec * 1000L) relock()
        backgroundedAtElapsedMs = null
        relockJob?.cancel()
        if (discoveryRequested) discovery.value.start()
    }

    fun onActivityStopped(inPip: Boolean) {
        if (discovery.isInitialized()) discovery.value.stop()
        if (startingRecommendation != null) {
            startingRecommendation = null
            _uiState.update { it.copy(recommendationStatus = null) }
        }
        if (backgroundedAtElapsedMs == null) {
            backgroundedAtElapsedMs = SystemClock.elapsedRealtime()
            relockedDuringDeparture = false
            val timeout = _uiState.value.settings.relockTimeoutSec * 1000L
            if (timeout == 0L) relock() else relockJob = viewModelScope.launch {
                delay(timeout)
                relock()
            }
        }
        engine.onAppEnteredBackground(inPip && !_uiState.value.isAppLocked)
    }

    private fun relock() {
        if (relockedDuringDeparture) return
        relockedDuringDeparture = true
        lockEntry++
        if (_uiState.value.isInPictureInPicture) engine.onAppEnteredBackground(false)
        _systemAuth.value = null
        _systemAuthOutcome.value = null
        startingRecommendation = null
        _uiState.update { it.copy(isAppLocked = true, lockEntryId = lockEntry, showSettingsSheet = false, recommendationStatus = null) }
    }

    @Suppress("UNUSED_PARAMETER")
    fun confirmPendingSpeakerPlayback(id: Long) {}

    fun clearPlaybackFailure(gate: PlaybackGate) {
        if (playbackGate.value == gate && gate.failureMessage() != null) engine.dismissSpeakerRequest()
    }

    fun dismissPendingSpeakerPlayback() {}

    private fun presentPlayback(
        gate: PlaybackGate,
        showVideo: Boolean = false,
        recommendation: RecommendationState? = null
    ): PlaybackGate {
        if (gate is PlaybackGate.AllowedAutoMuted && gate.trackIds.isNotEmpty()) {
            emitFeedback("未检测到耳机，已默认静音播放")
        }
        if (gate.isAllowed && showVideo && recommendation == null) setDestination(MainDestination.VIDEO)
        if (gate.failureMessage() != null) startingRecommendation = null
        return gate
    }

    // ==================== MEDIA PERMISSIONS & SCANNING ====================

    fun setMediaPermissions(audio: Boolean, video: Boolean, refreshSelected: Boolean = false) {
        val selected = scanner.hasSelectedVideoAccess()
        val state = _uiState.value
        val changed = state.hasAudioPermission != audio || state.hasVideoPermission != video || state.hasSelectedVideoAccess != selected
        val firstCheck = !mediaAccessInitialized
        mediaAccessInitialized = true
        _uiState.update { it.copy(hasAudioPermission = audio, hasVideoPermission = video, hasSelectedVideoAccess = selected) }
        if (changed || (refreshSelected && selected) || (firstCheck && (audio || video || selected || state.importedFolders.isNotEmpty()))) {
            rescanLibrary()
        }
    }

    fun rescanLibrary() {
        scanJob?.cancel()
        _uiState.update { it.copy(isScanning = true) }
        val current = _uiState.value
        scanJob = viewModelScope.launch {
            try {
                val result = scanner.scanAll(current.importedFolders, current.settings.minAudioDurationSec)
                ensureActive()
                persistence.reconcileScan(result)
                ensureActive()
                rawScan = result
                publishPersisted(persistence.load())
                refreshLibrary()
                _uiState.update { it.copy(isScanning = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                _uiState.update { it.copy(isScanning = false) }
                emitFeedback("无法扫描本地媒体：${e.localizedMessage}")
            }
        }
    }

    private suspend fun refreshLibrary() {
        val generation = ++libraryGeneration
        val raw = rawScan
        val saved = persistence.load()
        val (visible, categories) = withContext(Dispatchers.Default) {
            val filtered = raw?.visibleTo(saved)
            filtered to MediaAutoClassifier.classify(filtered?.allMedia.orEmpty(), raw?.audioFileNames.orEmpty())
        }
        if (generation != libraryGeneration) return
        _uiState.update { state ->
            state.copy(
                allMedia = visible?.allMedia.orEmpty(),
                folders = visible?.folders.orEmpty(),
                folderMembers = visible?.folderMembers.orEmpty(),
                sourceStatus = visible?.sourceStatus.orEmpty(),
                revokedSafFolders = visible?.revokedSafFolders.orEmpty(),
                autoCategories = categories,
                selectedCategoryId = state.selectedCategoryId?.takeIf { id -> categories.any { it.id == id } },
                selectedFolderPath = state.selectedFolderPath?.takeIf { it in visible?.folderMembers.orEmpty() },
                hiddenMediaUris = saved.hiddenMediaUris,
                hiddenFolderPaths = saved.hiddenFolderPaths,
                hiddenEntries = saved.hiddenEntries()
            )
        }
    }

    // ==================== NAVIGATION, FILTER, SORT & STATS ====================

    fun setDestination(dest: MainDestination) {
        if (dest != MainDestination.LIBRARY && _uiState.value.activeRecommendation != null) dismissRecommendation()
        navigation.setDestination(dest)
    }

    fun setLibraryTab(tab: LibraryTab) {
        if (tab != LibraryTab.WEBDAV && _uiState.value.activeRecommendation?.browserGeneration != null) dismissRecommendation()
        navigation.setLibraryTab(tab)
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun setSortMode(mode: LibrarySortMode) {
        _uiState.update { it.copy(sortMode = mode) }
    }

    fun toggleFavoritesOnly() {
        _uiState.update { it.copy(favoritesOnly = !it.favoritesOnly) }
    }

    fun clearFacets() {
        _uiState.update { it.copy(favoritesOnly = false, selectedTag = null) }
    }

    fun setSelectedTag(tag: String?) {
        _uiState.update { it.copy(selectedTag = if (it.selectedTag == tag) null else tag) }
    }

    fun openFolder(folderPath: String?) {
        _uiState.update { it.copy(selectedFolderPath = folderPath) }
    }

    fun openPlaylist(playlistId: String?) {
        _uiState.update { it.copy(selectedPlaylistId = playlistId) }
    }

    fun setSettingsVisible(visible: Boolean) {
        _uiState.update { it.copy(showSettingsSheet = visible) }
    }

    fun setInPictureInPicture(inPip: Boolean) {
        _uiState.update { it.copy(isInPictureInPicture = inPip) }
    }

    fun getStatFor(uri: String): MediaStat? {
        val state = _uiState.value
        return state.mediaStats[state.aliases[uri] ?: uri]
    }

    fun statsOverview(): StatsRecommender.Overview {
        val ui = _uiState.value
        val state = persistence.load().copy(mediaStats = ui.mediaStats)
        return StatsRecommender.overview(ui.allMedia, state, ui.folderMembers, ui.folders.associate { it.path to it.name })
    }

    fun triggerUnderListenedRecommendation(candidates: List<LocalMediaItem>, scopeLabel: String, preferAudio: Boolean) {
        val state = _uiState.value
        if (state.libraryTab == LibraryTab.WEBDAV &&
            (state.activeWebDavSourceId == null || persistence.browser.listing.value.loading ||
                persistence.browser.listing.value.generation != state.directoryListing.generation)
        ) return
        val saved = persistence.load()
        val canonicalCandidates = candidates.map { it.copy(uri = saved.canonicalUri(it.uri)) }
        val canonicalFolderMembers = state.folderMembers.mapValues { (_, members) ->
            members.mapTo(hashSetOf(), saved::canonicalUri)
        }
        fun pick(pool: List<LocalMediaItem>) = StatsRecommender.pickUnderListened(
            candidates = pool,
            statsByUri = state.mediaStats,
            excludedUris = state.excludedRecommendUris,
            excludedFolders = state.excludedRecommendFolders,
            lastRecommendedUri = lastRecommendedUri,
            folderMembers = canonicalFolderMembers
        )
        val chosen = (if (preferAudio) pick(canonicalCandidates.filter { it.kind == MediaKind.AUDIO }) else null)
            ?: pick(canonicalCandidates)
        val picked = candidates.firstOrNull { saved.canonicalUri(it.uri) == chosen?.uri }
        if (picked == null) {
            dismissRecommendation()
            emitFeedback("当前范围暂无可推荐的媒体文件（可能全部已设为不参与推荐）")
            return
        }
        lastRecommendedUri = chosen?.uri
        val recommendation = RecommendationState(picked, candidates, scopeLabel, preferAudio,
            state.directoryListing.generation.takeIf { state.libraryTab == LibraryTab.WEBDAV })
        _uiState.update { it.copy(activeRecommendation = recommendation, recommendationStatus = null) }
        if (state.settings.recommendDirectPlay) playRecommendation(overlay = false)
    }

    fun playRecommendation(overlay: Boolean): PlaybackGate {
        val recommendation = _uiState.value.activeRecommendation ?: return PlaybackGate.Allowed
        if (recommendation.browserGeneration?.let { it != persistence.browser.listing.value.generation } == true) {
            dismissRecommendation()
            return PlaybackGate.Allowed
        }
        val item = recommendation.item
        val queue = recommendation.scopeQueue
        val video = !overlay && item.kind == MediaKind.VIDEO
        if (startingRecommendation?.card == recommendation) {
            val mixer = mixerState.value
            val previous = startingRecommendation?.trackId
            val previousError = if (previous == null) mixer.videoTrack.errorMessage
                else mixer.allAudioTracks.firstOrNull { it.trackId == previous }?.errorMessage
            if (previousError == null) return playbackGate.value
        }
        if (video) navigation.openingVideo()
        val overlayStart = if (overlay) engine.addOverlayTrack(item) else null
        if (overlayStart != null && overlayStart.trackId == null) return presentPlayback(overlayStart.gate)
        val gate = overlayStart?.gate ?: if (video) engine.openVideo(item, queue)
            else playPrimary(item, queue.filter { it.kind == MediaKind.AUDIO })
        val trackId = overlayStart?.trackId ?: if (video) null else mixerState.value.primaryTrack?.trackId
        startingRecommendation = RecommendationStart(recommendation, trackId)
        _uiState.update {
            it.copy(recommendationStatus = if (gate.isAllowed) "正在准备播放…" else null)
        }
        return presentPlayback(gate, video, recommendation)
    }

    fun rerollRecommendation() {
        val rec = _uiState.value.activeRecommendation ?: return
        dismissRecommendation()
        triggerUnderListenedRecommendation(rec.scopeQueue, rec.scopeLabel, rec.preferAudio)
    }

    fun dismissRecommendation() {
        startingRecommendation = null
        clearPlaybackFailure(playbackGate.value)
        _uiState.update { it.copy(activeRecommendation = null, recommendationStatus = null) }
    }

    // ==================== FAVORITES, TAGS & EXCLUSIONS ====================

    fun toggleFavorite(uri: String) = persist {
        var isFav = false
        val persisted = persistence.update { state ->
            val canonical = state.canonicalUri(uri)
            val updated = state.favoriteUris.toMutableSet()
            if (canonical in updated) {
                updated.remove(canonical)
                isFav = false
            } else {
                updated.add(canonical)
                isFav = true
            }
            state.copy(favoriteUris = updated)
        }
        _uiState.update { it.copy(favoriteUris = persisted.favoriteUris) }
        emitFeedback(if (isFav) "已加入收藏" else "已取消收藏")
    }

    fun setFavoritesBatch(uris: List<String>, favorite: Boolean) = persist {
        if (uris.isEmpty()) return@persist
        var count = 0
        val persisted = persistence.update { state ->
            val canonicals = uris.mapTo(linkedSetOf()) { state.canonicalUri(it) }
            count = canonicals.size
            val updated = state.favoriteUris.toMutableSet()
            if (favorite) updated.addAll(canonicals) else updated.removeAll(canonicals)
            state.copy(favoriteUris = updated)
        }
        _uiState.update { it.copy(favoriteUris = persisted.favoriteUris) }
        emitFeedback(if (favorite) "已将 $count 个文件加入收藏" else "已将 $count 个文件取消收藏")
    }

    fun addTagToMedia(uri: String, tag: String) = persist {
        val clean = tag.trim()
        if (clean.isEmpty()) return@persist
        val persisted = persistence.update { state ->
            val canonical = state.canonicalUri(uri)
            val current = state.tagsByUri[canonical].orEmpty()
            if (clean in current) state
            else state.copy(tagsByUri = state.tagsByUri + (canonical to (current + clean)))
        }
        publishPersisted(persisted)
    }

    fun addTagBatch(uris: List<String>, tag: String) = persist {
        val clean = tag.trim()
        if (clean.isEmpty() || uris.isEmpty()) return@persist
        var count = 0
        val persisted = persistence.update { state ->
            val canonicals = uris.mapTo(linkedSetOf()) { state.canonicalUri(it) }
            count = canonicals.size
            val updated = state.tagsByUri.toMutableMap()
            canonicals.forEach { canonical ->
                val current = updated[canonical].orEmpty()
                if (clean !in current) updated[canonical] = current + clean
            }
            state.copy(tagsByUri = updated)
        }
        publishPersisted(persisted)
        emitFeedback("已为 $count 个文件添加标签 #$clean")
    }

    fun removeTagFromMedia(uri: String, tag: String) = persist {
        val persisted = persistence.update { state ->
            val canonical = state.canonicalUri(uri)
            val next = state.tagsByUri[canonical].orEmpty().filterNot { it == tag }
            val updated = state.tagsByUri.toMutableMap()
            if (next.isEmpty()) updated.remove(canonical) else updated[canonical] = next
            state.copy(tagsByUri = updated)
        }
        publishPersisted(persisted)
    }

    fun renameTag(tag: String, newTag: String) = persist {
        val clean = newTag.trim()
        if (clean.isEmpty() || clean == tag) return@persist
        val saved = persistence.update { state ->
            state.copy(tagsByUri = state.tagsByUri.mapValues { (_, tags) ->
                tags.map { if (it == tag) clean else it }.distinct()
            })
        }
        _uiState.update { it.copy(selectedTag = if (it.selectedTag == tag) clean else it.selectedTag) }
        publishPersisted(saved)
    }

    fun toggleExcludeMediaFromRecommend(uri: String) = persist {
        var excluded = false
        val persisted = persistence.update { state ->
            val canonical = state.canonicalUri(uri)
            val updated = state.excludedRecommendUris.toMutableSet()
            if (canonical in updated) {
                updated.remove(canonical)
                excluded = false
            } else {
                updated.add(canonical)
                excluded = true
            }
            state.copy(excludedRecommendUris = updated)
        }
        _uiState.update { it.copy(excludedRecommendUris = persisted.excludedRecommendUris) }
        emitFeedback(if (excluded) "已将该文件排除在少听推荐外" else "已恢复参与少听推荐")
    }

    fun setExcludeMediaBatch(uris: List<String>, excluded: Boolean) = persist {
        if (uris.isEmpty()) return@persist
        var count = 0
        val persisted = persistence.update { state ->
            val canonicals = uris.mapTo(linkedSetOf()) { state.canonicalUri(it) }
            count = canonicals.size
            val updated = state.excludedRecommendUris.toMutableSet()
            if (excluded) updated.addAll(canonicals) else updated.removeAll(canonicals)
            state.copy(excludedRecommendUris = updated)
        }
        _uiState.update { it.copy(excludedRecommendUris = persisted.excludedRecommendUris) }
        emitFeedback(if (excluded) "已将 $count 个文件排除在推荐外" else "已将 $count 个文件恢复参与推荐")
    }

    fun toggleExcludeFolderFromRecommend(folderPath: String) = persist {
        var excluded = false
        val persisted = persistence.update { state ->
            val updated = state.excludedRecommendFolders.toMutableSet()
            if (folderPath in updated) {
                updated.remove(folderPath)
                excluded = false
            } else {
                updated.add(folderPath)
                excluded = true
            }
            state.copy(excludedRecommendFolders = updated)
        }
        _uiState.update { it.copy(excludedRecommendFolders = persisted.excludedRecommendFolders) }
        emitFeedback(if (excluded) "该目录将不参与随机推荐" else "该目录已恢复参与随机推荐")
    }

    // ==================== BOOKMARKS & A-B LOOP ====================

    suspend fun addBookmark(mediaUri: String, positionMs: Long, label: String): String? = saveFromForm {
        val saved = persistence.update { state ->
            val uri = state.canonicalUri(mediaUri)
            val bookmark = TimestampBookmark(
                label = label.trim().ifBlank { "时间点" },
                positionMs = positionMs
            )
            val bookmarks = (state.bookmarksByUri[uri].orEmpty() + bookmark).sortedBy { it.positionMs }
            state.copy(bookmarksByUri = state.bookmarksByUri + (uri to bookmarks))
        }
        _uiState.update { it.copy(bookmarksByUri = saved.bookmarksByUri) }
    }

    suspend fun deleteBookmark(mediaUri: String, bookmarkId: String): String? = saveFromForm {
        val saved = persistence.update { state ->
            val uri = state.canonicalUri(mediaUri)
            val bookmarks = state.bookmarksByUri[uri].orEmpty().filterNot { it.id == bookmarkId }
            state.copy(bookmarksByUri = if (bookmarks.isEmpty()) state.bookmarksByUri - uri
                else state.bookmarksByUri + (uri to bookmarks))
        }
        _uiState.update { it.copy(bookmarksByUri = saved.bookmarksByUri) }
    }

    fun setTrackAbStart(trackId: String, startMs: Long) = engine.setTrackAbStart(trackId, startMs)
    fun setTrackAbEnd(trackId: String, endMs: Long) = engine.setTrackAbEnd(trackId, endMs)
    fun clearTrackAbLoop(trackId: String) = engine.clearTrackAbLoop(trackId)

    // ==================== GLOBAL STEREO & SLEEP TIMER ====================

    fun setGlobalStereoConfig(mono: Boolean, balance: Float) = engine.setGlobalStereoConfig(mono, balance)

    fun startSleepTimer(minutes: Int): Int = engine.startSleepTimer(minutes)

    fun cancelSleepTimer() = engine.cancelSleepTimer()

    // ==================== WEBDAV CLOUD SOURCES (QUARK / OPENLIST / ALIST) ====================

    suspend fun webDavCredentialNeedsEntry(source: WebDavSource): Boolean =
        withContext(Dispatchers.IO) {
            source.credentialRef != null && runCatching { persistence.sourceForAccess(source) }.isFailure
        }

    suspend fun testWebDavSource(source: WebDavSource): String = withContext(Dispatchers.IO) {
        try {
            val old = persistence.load().webDavSources.find { it.id == source.id }
            val target = resolveWebDavTestTarget(source, old, _uiState.value.discoveredLanPeers)
                .getOrElse { return@withContext it.message ?: LanPairing.SUPERSEDED_MESSAGE }
            val access = if (target.password.isEmpty()) persistence.sourceForAccess(target) else target
            WebDavClient.testConnection(access).fold(
                onSuccess = { "连接成功，目录包含 $it 项" },
                onFailure = { connectionError(it.message) }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: java.io.IOException) {
            if (e.message == LanPairing.SUPERSEDED_MESSAGE) LanPairing.SUPERSEDED_MESSAGE
            else "无法读取已保存的凭据，请重新输入密码"
        } catch (_: Exception) {
            "无法读取已保存的凭据，请重新输入密码"
        }
    }

    suspend fun saveWebDavSource(source: WebDavSource): String? {
        val old = _uiState.value.webDavSources.find { it.id == source.id }
        if (LanPairing.isSupersededAddress(old, source.baseUrl)) return LanPairing.SUPERSEDED_MESSAGE
        if (old?.isLanPc == true && old.baseUrl != source.baseUrl) {
            if (old.credentialRef != null && source.password.isEmpty()) return "请重新输入 WebDAV 密码"
            return uiState.testAndSave(
                source.copy(deviceId = old.deviceId), old, openRoot = true,
                save = { bound, existing, openRoot -> saveWebDavSource(bound, existing, openRoot, verifiedLanOwner = true) }
            )
        }
        return saveWebDavSource(source, old, openRoot = true, verifiedLanOwner = false)
    }

    private suspend fun saveVerifiedLanWebDavSource(source: WebDavSource, old: WebDavSource?, openRoot: Boolean): String? =
        saveWebDavSource(source, old, openRoot, verifiedLanOwner = true)

    private suspend fun saveWebDavSource(
        source: WebDavSource,
        old: WebDavSource?,
        openRoot: Boolean,
        verifiedLanOwner: Boolean = false
    ): String? {
        try {
            WebDavClient.validateSource(source)
            if (source.password.isEmpty() && source.credentialRef != null &&
                (old == null || old.username != source.username || old.baseUrl != source.baseUrl ||
                    old.rootPath != source.rootPath || webDavCredentialNeedsEntry(old))
            ) return "请重新输入 WebDAV 密码"
            val saved = if (verifiedLanOwner && source.isLanPc && !source.deviceId.isNullOrBlank()) {
                persistence.saveVerifiedLanSource(source.id) { state ->
                    check(state.webDavSources.find { it.id == source.id } == old) { "服务器已删除或更改" }
                    val sources = if (old != null) state.webDavSources.map { if (it.id == source.id) source else it }
                        else state.webDavSources + source
                    state.copy(webDavSources = sources)
                }
            } else {
                persistence.update { state ->
                    check(state.webDavSources.find { it.id == source.id } == old) { "服务器已删除或更改" }
                    val sources = if (old != null) state.webDavSources.map { if (it.id == source.id) source else it }
                        else state.webDavSources + source
                    state.copy(webDavSources = sources)
                }
            }
            if (old != null && old != source) remoteImageLoader.evictSource(source.id)
            publishPersisted(saved)
            if (openRoot) openWebDavSource(source.id)
            else if (_uiState.value.activeWebDavSourceId == source.id) navigateWebDavAncestor(_uiState.value.webDavPathStack.lastIndex)
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return "无法保存服务器，请检查地址、密码与可用存储后重试"
        }
    }

    fun deleteWebDavSource(sourceId: String) = persist {
        val saved = persistence.update { state ->
            state.copy(webDavSources = state.webDavSources.filterNot { it.id == sourceId })
        }
        remoteImageLoader.evictSource(sourceId)
        if (_uiState.value.activeWebDavSourceId == sourceId) openWebDavSource(null)
        publishPersisted(saved)
        emitFeedback("已移除 WebDAV 配置")
    }

    fun openWebDavSource(sourceId: String?) {
        if (sourceId == null) {
            persistence.browser.clear()
            _uiState.update {
                it.copy(activeWebDavSourceId = null, webDavPathStack = emptyList(),
                    directoryListing = persistence.browser.listing.value,
                    activeRecommendation = it.activeRecommendation?.takeIf { card -> card.browserGeneration == null })
            }
            return
        }
        val source = _uiState.value.webDavSources.firstOrNull { it.id == sourceId } ?: return
        if (source.endpointSuperseded || LanPairing.findConflictingPeer(source, _uiState.value.discoveredLanPeers) != null) {
            emitFeedback(LanPairing.SUPERSEDED_MESSAGE)
            return
        }
        navigateWebDav(source, listOf(source.rootPath.ifBlank { "/" }))
    }

    fun openWebDavDirectory(path: String) {
        val ui = _uiState.value
        val source = ui.webDavSources.firstOrNull { it.id == ui.activeWebDavSourceId } ?: return
        val listing = persistence.browser.listing.value
        if (listing.loading || listing != ui.directoryListing ||
            listing.entries.none { it.isDirectory && it.path == path }
        ) return
        navigateWebDav(source, ui.webDavPathStack + path)
    }

    fun navigateWebDavAncestor(index: Int) {
        val ui = _uiState.value
        val source = ui.webDavSources.firstOrNull { it.id == ui.activeWebDavSourceId } ?: return
        if (index in ui.webDavPathStack.indices) navigateWebDav(source, ui.webDavPathStack.take(index + 1))
    }

    fun navigateWebDavUp(): Boolean {
        val stack = _uiState.value.webDavPathStack
        if (stack.size <= 1) openWebDavSource(null) else navigateWebDavAncestor(stack.lastIndex - 1)
        return true
    }

    fun refreshWebDavCurrent() {
        val ui = _uiState.value
        ui.activeWebDavSourceId?.let(remoteImageLoader::evictSource)
        navigateWebDavAncestor(ui.webDavPathStack.lastIndex)
    }

    // ==================== LAN PC DISCOVERY, PAIRING & REMOTE IMAGES (v4 CONTRACT) ====================

    fun startLanDiscovery() {
        discoveryRequested = true
        if (backgroundedAtElapsedMs == null) discovery.value.start()
    }

    fun stopLanDiscovery() {
        discoveryRequested = false
        if (discovery.isInitialized()) discovery.value.stop()
    }

    fun refreshLanDiscovery() {
        if (discoveryRequested && backgroundedAtElapsedMs == null) discovery.value.refresh()
    }

    suspend fun migrateLanPcEndpoint(original: WebDavSource, peer: LanDiscoveredPeer): String? {
        val saved = try {
            persistence.migrateLanPcEndpoint(original, peer)
        } catch (e: CancellationException) {
            throw e
        } catch (e: java.io.IOException) {
            return connectionError(e.message)
        } catch (_: Exception) {
            return "无法更新电脑地址，请检查已保存的电脑、密钥和共享目录"
        }
        remoteImageLoader.evictSource(original.id)
        publishPersisted(saved)
        openWebDavSource(original.id)
        return null
    }

    suspend fun connectLanPc(
        name: String,
        baseUrl: String,
        accessKey: String,
        rootPath: String = "/",
        existingSourceId: String? = null,
        deviceId: String? = null
    ): String? {
        if (accessKey.isBlank()) return "请输入访问密钥"
        val address = LanPairing.parse(baseUrl).getOrNull() ?: return "电脑地址或端口无效"
        val root = runCatching { LanPairing.checkedRoot(rootPath) }.getOrNull() ?: return "共享目录路径无效"
        val old = existingSourceId?.let { id ->
            _uiState.value.webDavSources.find { it.id == id } ?: return "服务器已删除"
        }
        val source = WebDavSource(
            id = existingSourceId ?: UUID.randomUUID().toString(),
            name = name.trim().ifBlank { address.name }, baseUrl = address.baseUrl,
            username = LanPairing.DEFAULT_USERNAME, password = accessKey, rootPath = root,
            allowInsecureHttp = true, isLanPc = true,
            deviceId = LanPairing.deviceId(deviceId) ?: address.deviceId ?: old?.deviceId
        )
        return uiState.testAndSave(source, old, openRoot = true, save = ::saveVerifiedLanWebDavSource)
    }

    suspend fun updateWebDavPassword(sourceId: String, newPassword: String): String? {
        val old = _uiState.value.webDavSources.find { it.id == sourceId } ?: return "服务器已删除"
        if (newPassword.isBlank()) return "请输入新的密钥或密码"
        return uiState.testAndSave(old.copy(password = newPassword), old, openRoot = false) { bound, existing, openRoot ->
            saveWebDavSource(bound, existing, openRoot, verifiedLanOwner = false)
        }
    }

    suspend fun loadRemoteImage(sourceId: String, fullUrl: String, maxDimensionPx: Int): Bitmap? =
        remoteImageLoader.load(sourceId, fullUrl, maxDimensionPx)

    fun remoteImageErrorHint(sourceId: String): String? = when (val reason = remoteImageLoader.blockReason(sourceId)) {
        RemoteImageLoader.BlockReason.AuthFailed -> "密钥或账号密码失效，请在列表更新密钥后重试"
        is RemoteImageLoader.BlockReason.RateLimited -> "请求过于频繁，请约 ${reason.remainingSec} 秒后重试"
        null -> null
    }

    private fun navigateWebDav(source: WebDavSource, stack: List<String>) {
        persistence.browser.navigate(viewModelScope, source, stack.last())
        _uiState.update {
            it.copy(activeWebDavSourceId = source.id, webDavPathStack = stack,
                directoryListing = persistence.browser.listing.value,
                activeRecommendation = it.activeRecommendation?.takeIf { card -> card.browserGeneration == null })
        }
    }

    // ==================== SAF FOLDER IMPORT ====================

    fun onSafFolderPicked(treeUri: Uri) = persist {
        val resolver = app.contentResolver
        val durable = withContext(Dispatchers.IO) {
            try {
                resolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                resolver.persistedUriPermissions.any { it.uri == treeUri && it.isReadPermission }
            } catch (_: SecurityException) {
                false
            }
        }
        if (!durable) {
            emitFeedback("无法长期访问此文件夹，请从文件选择器重新授权。")
            return@persist
        }
        val displayName = withContext(Dispatchers.IO) {
            runCatching { DocumentFile.fromTreeUri(app, treeUri)?.name }.getOrNull()
        }?.takeIf { it.isNotBlank() }
            ?: treeUri.lastPathSegment?.substringAfterLast(':')
            ?: "已导入文件夹"

        val persisted = persistence.update { state ->
            if (state.importedFolders.any { it.treeUri == treeUri.toString() }) {
                state
            } else {
                state.copy(
                    importedFolders = state.importedFolders + ImportedFolder(
                        treeUri = treeUri.toString(),
                        displayName = displayName
                    )
                )
            }
        }
        _uiState.update { it.copy(importedFolders = persisted.importedFolders) }
        emitFeedback("已导入文件夹：$displayName")
        rescanLibrary()
    }

    fun removeImportedFolder(treeUri: String) = persist {
        val persisted = persistence.update { state ->
            state.copy(importedFolders = state.importedFolders.filterNot { it.treeUri == treeUri })
        }
        _uiState.update { it.copy(importedFolders = persisted.importedFolders) }
        try {
            withContext(Dispatchers.IO) { scanner.releaseReadGrant(treeUri) }
            emitFeedback("已移除导入目录")
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            emitFeedback("已移除导入目录，但系统未能释放读取授权")
        }
        rescanLibrary()
    }

    // ==================== MEDIA OPENING SEMANTICS (WITH SPEAKER GUARD) ====================

    fun onMediaItemClicked(item: LocalMediaItem, contextQueue: List<LocalMediaItem>) {
        if (item.kind == MediaKind.VIDEO) openVideo(item, contextQueue)
        else presentPlayback(playPrimary(item, contextQueue.filter { it.kind == MediaKind.AUDIO }))
    }

    private fun playPrimary(item: LocalMediaItem, contextQueue: List<LocalMediaItem>): PlaybackGate {
        val queue = contextQueue.ifEmpty { listOf(item) }
        val start = queue.indexOfFirst { it.uri == item.uri }.coerceAtLeast(0)
        return engine.playPrimary(item, queue, start)
    }

    fun playAsAudioPrimary(item: LocalMediaItem, contextQueue: List<LocalMediaItem>) {
        presentPlayback(playPrimary(item, contextQueue))
    }

    @Suppress("UNUSED_PARAMETER") // Preserve the caller signature without retaining the library queue.
    fun addAsOverlayTrack(item: LocalMediaItem, contextQueue: List<LocalMediaItem>) {
        addSingleOverlay(item, mixerState, { queue, index -> engine.addOverlayTrack(item, queue, index).gate }, ::emitFeedback)
    }

    fun addMultipleOverlayTracks(items: List<LocalMediaItem>) {
        mixerState.value.addOverlayBatch(items,
            add = { engine.addOverlayTrack(it).gate },
            present = {
                presentPlayback(it)
                it.failureMessage()?.let(::emitFeedback)
            }
        )?.let(::emitFeedback)
    }

    fun toggleGlobalPauseResume() {
        if (mixerState.value.hasPlayIntent) engine.pauseAll()
        else presentPlayback(engine.resumeAll())
    }

    fun primaryNext() { presentPlayback(engine.primaryNext()) }
    fun primaryPrevious() { presentPlayback(engine.primaryPrevious()) }
    fun toggleTrackPlay(trackId: String): PlaybackGate = presentPlayback(engine.toggleTrackPlay(trackId))

    fun seekTrack(trackId: String, posMs: Long) = engine.seekTrack(trackId, posMs)
    fun seekTrackBackward15s(trackId: String) = engine.seekTrackBy(trackId, -MixerMath.SEEK_DELTA_MS)
    fun seekTrackForward15s(trackId: String) = engine.seekTrackBy(trackId, MixerMath.SEEK_DELTA_MS)
    fun setTrackVolume(trackId: String, percent: Int) = engine.setTrackVolume(trackId, percent)
    fun setTrackSpeed(trackId: String, speed: Float) = engine.setTrackSpeed(trackId, speed)
    fun cycleTrackLoop(trackId: String) = engine.cycleTrackLoop(trackId)
    fun toggleTrackMute(trackId: String) = engine.toggleTrackMute(trackId)
    fun toggleTrackSolo(trackId: String) { presentPlayback(engine.toggleTrackSolo(trackId)) }
    fun switchTrackMedia(trackId: String, item: LocalMediaItem, queue: List<LocalMediaItem>): PlaybackGate =
        presentPlayback(engine.switchTrackMedia(trackId, item, queue))

    fun switchTrackQueueIndex(trackId: String, index: Int): PlaybackGate =
        presentPlayback(engine.switchTrackQueueIndex(trackId, index))

    fun jumpToBookmark(trackId: String, positionMs: Long): PlaybackGate =
        presentPlayback(engine.jumpToBookmark(trackId, positionMs))

    fun removeOverlayTrack(trackId: String) {
        val memento = engine.removeOverlayTrack(trackId) ?: return
        enqueueFeedback(
            UserFeedbackEvent(
                message = "已移除音轨：${memento.media.title}",
                undoLabel = "撤销",
                onUndo = { presentPlayback(engine.restoreOverlayTrack(memento)) }
            )
        )
    }

    fun toggleVideoPlay() { presentPlayback(engine.toggleVideoPlay()) }

    fun seekVideo(posMs: Long) = engine.seekVideo(posMs)
    fun seekVideoBackward15s() = engine.seekVideoBy(-MixerMath.SEEK_DELTA_MS)
    fun seekVideoForward15s() = engine.seekVideoBy(MixerMath.SEEK_DELTA_MS)
    fun setVideoVolume(percent: Int) = engine.setVideoVolume(percent)
    fun setVideoSpeed(speed: Float) = engine.setVideoSpeed(speed)
    fun toggleVideoMute() = engine.toggleVideoMute()
    fun retryVideo(): PlaybackGate = presentPlayback(engine.retryVideo())
    fun setCurrentVideoBackgroundAudio(enabled: Boolean) = engine.setVideoBackgroundAudioEnabled(enabled)
    fun setDefaultVideoBackgroundAudio(enabled: Boolean) {
        updateSettings { it.copy(keepVideoAudioInBackground = enabled) }
    }
    fun reportPipFailure() = emitFeedback("无法进入画中画，请检查系统的画中画权限。")
    fun reportPipBlockedByImmediateLock() = emitFeedback("当前已开启立即应用锁，请先在设置中将重锁延迟设为非 0 秒后再使用画中画。")
    fun reportSafPickerFailure() = emitFeedback("设备上没有可用的文件夹选择器")
    fun closeVideo() {
        navigation.clearVideoOrigin()
        engine.closeVideo()
    }

    fun closeVideoAndReturn() {
        navigation.closeVideoAndReturn(engine::closeVideo, ::navigateWebDav)
    }

    fun openVideo(item: LocalMediaItem, contextQueue: List<LocalMediaItem> = listOf(item)) {
        navigation.openingVideo()
        presentPlayback(engine.openVideo(item, contextQueue), showVideo = true)
    }

    fun videoNext() { presentPlayback(engine.videoNext()) }

    fun videoPrevious() { presentPlayback(engine.videoPrevious()) }

    fun cycleVideoLoopMode() { engine.cycleVideoLoopMode() }

    fun setVideoTemporarySpeed(speed: Float?) { engine.setVideoTemporarySpeed(speed) }

    fun openCategory(categoryId: String?) {
        _uiState.update { it.copy(selectedCategoryId = categoryId) }
    }

    fun hideMediaItems(uris: List<String>) {
        val state = _uiState.value
        val media = state.allMedia.associateBy { it.uri } + state.remoteMedia
        hide(uris.associateWith { uri -> media[state.aliases[uri] ?: uri]?.title.orEmpty() }, folders = false)
    }

    fun hideFolders(folderPaths: List<String>) {
        val names = _uiState.value.folders.associate { it.path to it.name }
        hide(folderPaths.associateWith { names[it].orEmpty() }, folders = true)
    }

    private fun hide(names: Map<String, String>, folders: Boolean) = persist {
        if (names.isEmpty()) return@persist
        var added = emptySet<String>()
        persistence.update { state ->
            val next = state.hideItems(names, folders)
            added = if (folders) next.hiddenFolderPaths - state.hiddenFolderPaths
                else next.hiddenMediaUris - state.hiddenMediaUris
            next
        }
        if (added.isEmpty()) return@persist
        refreshLibrary()
        val type = if (folders) "文件夹" else "文件"
        enqueueFeedback(UserFeedbackEvent("已隐藏 ${added.size} 个$type", "撤销") {
            if (folders) restore(paths = added) else restore(uris = added)
        })
    }

    private fun restore(uris: Set<String> = emptySet(), paths: Set<String> = emptySet(), all: Boolean = false) = persist {
        persistence.update { if (all) it.restoreHidden() else it.restoreHidden(uris, paths) }
        refreshLibrary()
        if (rawScan == null) rescanLibrary()
    }

    fun unhideMediaItem(uri: String) { restore(uris = setOf(uri)) }

    fun unhideFolder(folderPath: String) { restore(paths = setOf(folderPath)) }

    fun restoreAllHidden() { restore(all = true) }

    private fun folderMedia(paths: List<String>): List<LocalMediaItem> {
        val media = _uiState.value.folderItems(paths)
        if (media.isEmpty()) emitFeedback("所选文件夹中没有可播放的媒体")
        return media
    }

    fun playFoldersAsQueue(folderPaths: List<String>) {
        val queue = folderMedia(folderPaths)
        queue.firstOrNull()?.let { presentPlayback(playPrimary(it, queue)) }
    }

    fun addFoldersAsOverlayTracks(folderPaths: List<String>) {
        addMultipleOverlayTracks(folderMedia(folderPaths))
    }

    fun addFoldersToPlaylist(playlistId: String, folderPaths: List<String>) {
        addMediaBatchToPlaylist(playlistId, _uiState.value.folderItems(folderPaths).map { it.uri })
    }

    suspend fun createPlaylistWithFolders(name: String, folderPaths: List<String>): String? =
        createPlaylistWithMedia(name, _uiState.value.folderItems(folderPaths).map { it.uri })

    fun setExcludeFoldersBatch(folderPaths: List<String>, excluded: Boolean) = persist {
        val paths = folderPaths.toSet()
        if (paths.isEmpty()) return@persist
        val saved = persistence.update { state ->
            val old = state.excludedRecommendFolders
            state.copy(excludedRecommendFolders = if (excluded) old + paths else old - paths)
        }
        _uiState.update { it.copy(excludedRecommendFolders = saved.excludedRecommendFolders) }
        emitFeedback(if (excluded) "已将 ${paths.size} 个文件夹排除在推荐外" else "已将 ${paths.size} 个文件夹恢复参与推荐")
    }

    // ==================== PLAYLISTS ====================

    suspend fun createPlaylist(name: String, mediaUri: String?): String? =
        createPlaylistWithMedia(name, listOfNotNull(mediaUri))

    suspend fun createPlaylistWithMedia(name: String, mediaUris: List<String>): String? {
        val clean = name.trim()
        if (clean.isEmpty()) return "请输入歌单名称"
        return saveFromForm {
            val saved = persistence.update { state ->
                val canonicals = mediaUris.map(state::canonicalUri).distinct()
                val playlist = Playlist(name = clean, mediaUris = canonicals)
                state.copy(playlists = state.playlists + playlist)
            }
            _uiState.update { it.copy(playlists = saved.playlists) }
            emitFeedback(
                if (mediaUris.size > 1) "已创建歌单：$clean（${mediaUris.size} 首）"
                else "已创建歌单：$clean"
            )
        }
    }

    suspend fun renamePlaylist(id: String, newName: String): String? {
        val clean = newName.trim()
        if (clean.isEmpty()) return "请输入歌单名称"
        return saveFromForm {
            val saved = persistence.update { state ->
                state.copy(playlists = state.playlists.map { if (it.id == id) it.copy(name = clean) else it })
            }
            _uiState.update { it.copy(playlists = saved.playlists) }
        }
    }

    fun deletePlaylist(playlistId: String) = persist {
        val target = _uiState.value.playlists.firstOrNull { it.id == playlistId } ?: return@persist
        val preState = persistence.load()
        val capturedRemote = target.mediaUris
            .map(preState::canonicalUri)
            .mapNotNull { uri -> (preState.remoteMedia[uri] ?: preState.currentBrowsedRemoteMedia[uri])?.let { uri to it } }
            .toMap()
        val persisted = persistence.update { state ->
            state.copy(playlists = state.playlists.filterNot { it.id == playlistId })
        }
        _uiState.update {
            it.copy(
                playlists = persisted.playlists,
                selectedPlaylistId = if (it.selectedPlaylistId == playlistId) null else it.selectedPlaylistId
            )
        }
        enqueueFeedback(
            UserFeedbackEvent(
                message = "已删除歌单：${target.name}",
                undoLabel = "撤销",
                onUndo = {
                    persist {
                        val restored = persistence.update { s ->
                            val activeSourceIds = s.webDavSources.mapTo(hashSetOf()) { it.id }
                            val validRemote = capturedRemote.filterValues {
                                it.webDavSourceId == null || it.webDavSourceId in activeSourceIds
                            }
                            s.copy(
                                playlists = if (s.playlists.any { it.id == target.id }) s.playlists else s.playlists + target,
                                remoteMedia = s.remoteMedia + validRemote
                            )
                        }
                        publishPersisted(restored)
                    }
                }
            )
        )
    }

    fun addMediaToPlaylist(playlistId: String, mediaUri: String) = persist {
        var added = false
        val persisted = persistence.update { state ->
            val canonicalUri = state.canonicalUri(mediaUri)
            state.copy(
                playlists = state.playlists.map { pl ->
                    if (pl.id == playlistId && pl.mediaUris.none { state.canonicalUri(it) == canonicalUri }) {
                        added = true
                        pl.copy(mediaUris = pl.mediaUris + canonicalUri)
                    } else pl
                }
            )
        }
        _uiState.update { it.copy(playlists = persisted.playlists) }
        emitFeedback(if (added) "已添加到歌单" else "该文件已在歌单中")
    }

    fun addMediaBatchToPlaylist(playlistId: String, mediaUris: List<String>) = persist {
        if (mediaUris.isEmpty()) return@persist
        var addedCount = 0
        val persisted = persistence.update { state ->
            val canonicals = mediaUris.map(state::canonicalUri).distinct()
            state.copy(
                playlists = state.playlists.map { pl ->
                    if (pl.id == playlistId) {
                        val existing = pl.mediaUris.mapTo(hashSetOf()) { state.canonicalUri(it) }
                        val toAdd = canonicals.filter { it !in existing }
                        addedCount = toAdd.size
                        if (toAdd.isEmpty()) pl else pl.copy(mediaUris = pl.mediaUris + toAdd)
                    } else pl
                }
            )
        }
        _uiState.update { it.copy(playlists = persisted.playlists) }
        emitFeedback(if (addedCount > 0) "已添加 $addedCount 个文件到歌单" else "所选文件均已在歌单中")
    }

    fun removeMediaFromPlaylist(playlistId: String, mediaUri: String) = persist {
        val persisted = persistence.update { state ->
            val canonicalUri = state.canonicalUri(mediaUri)
            state.copy(
                playlists = state.playlists.map { pl ->
                    if (pl.id == playlistId) {
                        pl.copy(mediaUris = pl.mediaUris.filterNot { state.canonicalUri(it) == canonicalUri })
                    } else pl
                }
            )
        }
        _uiState.update { it.copy(playlists = persisted.playlists) }
    }

    fun removeMediaBatchFromPlaylist(playlistId: String, mediaUris: List<String>) = persist {
        if (mediaUris.isEmpty()) return@persist
        var count = 0
        val persisted = persistence.update { state ->
            val canonicals = mediaUris.mapTo(hashSetOf()) { state.canonicalUri(it) }
            count = canonicals.size
            state.copy(
                playlists = state.playlists.map { pl ->
                    if (pl.id == playlistId) {
                        pl.copy(mediaUris = pl.mediaUris.filterNot { state.canonicalUri(it) in canonicals })
                    } else pl
                }
            )
        }
        _uiState.update { it.copy(playlists = persisted.playlists) }
        emitFeedback("已从歌单移出 $count 个文件")
    }

    fun resolvePlaylistItems(playlist: Playlist): List<LocalMediaItem> {
        val state = persistence.load()
        val byUri = state.mediaLookup(_uiState.value.allMedia)
        return playlist.mediaUris.mapNotNull { byUri[state.canonicalUri(it)] }.distinctBy { it.uri }
    }

    // ==================== MIX PRESETS ====================

    suspend fun saveCurrentMixPreset(name: String): String? {
        val (preset, remote) = engine.captureCurrentMixPresetWithMedia(name) ?: return "当前没有可保存的音轨"
        return saveFromForm {
            val saved = persistence.saveMixPreset(preset, remote)
            publishPersisted(saved)
            emitFeedback("已保存混音预设：${preset.name}")
        }
    }

    fun restoreMixPreset(preset: MixPreset) {
        val state = persistence.load()
        val result = engine.restoreMixPreset(preset, state.mediaLookup(_uiState.value.allMedia))
        presentPlayback(result.gate)
        if (result.gate == PlaybackGate.OverlayCreationFailed) return
        val message = when {
            result.restoredCount == 0 -> "预设中的文件均已失效、未扫描到或对应服务器不可用"
            result.missingCount > 0 -> "已恢复 ${result.restoredCount} 轨，${result.missingCount} 个文件不可用"
            else -> "已恢复混音预设：${preset.name}（${result.restoredCount} 轨）"
        }
        emitFeedback(if (result.skippedOverlays > 0) {
            "$message，最多支持 ${MixerMath.MAX_OVERLAY_TRACKS} 条叠音，已跳过 ${result.skippedOverlays} 条"
        } else message)
    }

    fun deleteMixPreset(presetId: String) = persist {
        val target = _uiState.value.mixPresets.firstOrNull { it.id == presetId } ?: return@persist
        val preState = persistence.load()
        val capturedRemote = target.tracks
            .flatMap { listOf(it.mediaUri) + it.queueUris }
            .map(preState::canonicalUri)
            .mapNotNull { uri -> (preState.remoteMedia[uri] ?: preState.currentBrowsedRemoteMedia[uri])?.let { uri to it } }
            .toMap()
        val persisted = persistence.update { state ->
            state.copy(mixPresets = state.mixPresets.filterNot { it.id == presetId })
        }
        _uiState.update { it.copy(mixPresets = persisted.mixPresets) }
        enqueueFeedback(
            UserFeedbackEvent(
                message = "已删除预设：${target.name}",
                undoLabel = "撤销",
                onUndo = {
                    persist {
                        val restored = persistence.update { s ->
                            val activeSourceIds = s.webDavSources.mapTo(hashSetOf()) { it.id }
                            val validRemote = capturedRemote.filterValues {
                                it.webDavSourceId == null || it.webDavSourceId in activeSourceIds
                            }
                            s.copy(
                                mixPresets = if (s.mixPresets.any { it.id == target.id }) s.mixPresets else listOf(target) + s.mixPresets,
                                remoteMedia = s.remoteMedia + validRemote
                            )
                        }
                        publishPersisted(restored)
                    }
                }
            )
        )
    }

    // ==================== SETTINGS ====================

    fun setThemeMode(mode: ThemeMode) = updateSettings { it.copy(themeMode = mode) }
    fun setAudioFocusPolicy(policy: ExternalAudioFocusPolicy) = updateSettings { it.copy(audioFocusPolicy = policy) }
    fun setMinAudioDurationSec(seconds: Int) = updateSettings { it.copy(minAudioDurationSec = seconds.coerceIn(0, 120)) }
    fun setRelockTimeoutSec(seconds: Int) = updateSettings { it.copy(relockTimeoutSec = seconds.coerceAtLeast(0)) }
    fun setSpeakerGuardMode(mode: SpeakerGuardMode) = updateSettings { it.copy(speakerGuardMode = mode) }
    fun setPrivacyMaskNotification(enabled: Boolean) = updateSettings { it.copy(privacyMaskNotification = enabled) }
    fun setPrivacyMaskTitle(title: String) = updateSettings { it.copy(privacyMaskTitle = title.trim().ifBlank { "专注白噪音" }) }
    fun setFlagSecureEnabled(enabled: Boolean, onCommitted: (Boolean) -> Unit) = persist {
        val saved = persistence.update { it.copy(settings = it.settings.copy(flagSecureEnabled = enabled)) }
        onCommitted(saved.settings.flagSecureEnabled)
        _uiState.update { it.copy(settings = saved.settings) }
    }
    fun setRecommendDirectPlay(enabled: Boolean) = updateSettings { it.copy(recommendDirectPlay = enabled) }

    private fun updateSettings(transform: (AppSettings) -> AppSettings) = persist {
        val persisted = persistence.update { state ->
            state.copy(settings = transform(state.settings))
        }
        val previous = _uiState.value.settings
        _uiState.update { it.copy(settings = persisted.settings) }
        if (previous.keepVideoAudioInBackground != persisted.settings.keepVideoAudioInBackground) {
            engine.updateDefaultVideoBackgroundAudio(persisted.settings.keepVideoAudioInBackground)
        }
        if (previous.speakerGuardMode != persisted.settings.speakerGuardMode) engine.checkActiveRoute()
        if (previous.audioFocusPolicy != persisted.settings.audioFocusPolicy) {
            engine.updateExternalFocusPolicy(persisted.settings.audioFocusPolicy)
        }
        if (previous.privacyMaskNotification != persisted.settings.privacyMaskNotification ||
            previous.privacyMaskTitle != persisted.settings.privacyMaskTitle
        ) {
            engine.notifyPrivacySettingsChanged()
        }
        if (previous.minAudioDurationSec != persisted.settings.minAudioDurationSec) rescanLibrary()
    }

    // Run form commits inside viewModelScope so dialog dismissal or Activity recreation cannot
    // cancel the post-write UI state publication after disk persistence already succeeded.
    private suspend fun saveFromForm(action: suspend () -> Unit): String? {
        val deferred = kotlinx.coroutines.CompletableDeferred<String?>()
        viewModelScope.launch {
            val result = try {
                action()
                null
            } catch (_: java.io.IOException) {
                "无法保存更改，请检查设备存储后重试"
            }
            deferred.complete(result)
        }
        return deferred.await()
    }

    private fun persist(action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (e: java.io.IOException) {
                emitFeedback("无法保存更改：${e.localizedMessage}")
            }
        }
    }

    private fun emitFeedback(message: String) {
        enqueueFeedback(UserFeedbackEvent(message = message))
    }
}
