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
import com.anmusic.player.data.AppPersistenceRepository
import com.anmusic.player.data.AppPersistenceRepository.PersistedState
import com.anmusic.player.data.AudioPreferenceEngine
import com.anmusic.player.data.DavTransport
import com.anmusic.player.data.DirectoryListing
import com.anmusic.player.data.JavVideoMetadata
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
import com.anmusic.player.subtitle.OnlineSubtitleCandidate
import com.anmusic.player.subtitle.PcShareSubtitleClient
import com.anmusic.player.subtitle.SrtParser
import com.anmusic.player.subtitle.SubtitleCatScraper
import com.anmusic.player.subtitle.SubtitleCue
import kotlinx.coroutines.flow.distinctUntilChangedBy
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
    val isPrimaryTrackUndo: Boolean = false,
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
    val showStatsScreen: Boolean = false,
    val statsScope: AudioPreferenceEngine.StatsMediaScope = AudioPreferenceEngine.StatsMediaScope.AUDIO,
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
    val remoteAudioCatalog: Map<String, LocalMediaItem> = emptyMap(),
    val isSyncingRemoteCatalog: Boolean = false,
    val javMetadataByCode: Map<String, JavVideoMetadata> = emptyMap(),
    val isScrapingJavMetadata: Boolean = false,
    val javScrapeProgress: String? = null,
    val customPreferenceKeywords: List<String> = emptyList(),
    val blockedPreferenceKeywords: Set<String> = emptySet(),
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
        it == LanPairing.SUPERSEDED_MESSAGE || it == DavTransport.LEGACY_PC_SHARE_MESSAGE ||
        it == "电脑设备标识无效" || it == "电脑设备标识不匹配，请重新确认地址" }
        ?: "无法连接，请检查服务器地址、网络和共享目录"

internal fun pruneConflictingPeersForVerifiedSource(
    peers: List<LanDiscoveredPeer>,
    verified: WebDavSource
): List<LanDiscoveredPeer> {
    if (!verified.isLanPc) return peers
    val verifiedId = LanPairing.deviceId(verified.deviceId) ?: return peers
    val verifiedBase = LanPairing.normalizedBaseUrl(verified.baseUrl)
    return peers.filterNot { peer ->
        LanPairing.normalizedBaseUrl(peer.baseUrl) == verifiedBase &&
            LanPairing.deviceId(peer.deviceId)?.let { !it.equals(verifiedId, ignoreCase = true) } == true
    }
}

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
    if (source.isLanPc && source.deviceId == null && result.deviceId != null) {
        try {
            withContext(Dispatchers.IO) {
                DavTransport.verifyLanPreAuthDeviceId(source.baseUrl, result.deviceId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: java.io.IOException) {
            return connectionError(e.message)
        }
    }
    val id = source.deviceId ?: result.deviceId
    val existing = if (openRoot && source.isLanPc && old == null) {
        // Resolve the identity after probing, including manual connections with no advertised ID.
        // Never merge an unidentified peer (id == null) into an already deviceId-bound saved PC.
        value.webDavSources.matchingLanSource(null, id, source.baseUrl)
            ?.takeUnless { id.isNullOrBlank() && !it.deviceId.isNullOrBlank() }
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
        val stack: List<String>,
        val fromStats: Boolean = false
    )

    private var videoReturnOrigin: VideoReturnOrigin? = null

    fun openingVideo() {
        val ui = state.value
        videoReturnOrigin = if (ui.destination == MainDestination.VIDEO && !ui.showStatsScreen) null else VideoReturnOrigin(
            destination = ui.destination,
            tab = ui.libraryTab,
            folder = ui.selectedFolderPath.takeIf { ui.libraryTab == LibraryTab.FOLDERS },
            category = ui.selectedCategoryId.takeIf { ui.libraryTab == LibraryTab.CATEGORIES },
            playlist = ui.selectedPlaylistId.takeIf { ui.libraryTab == LibraryTab.PLAYLISTS },
            sourceId = ui.activeWebDavSourceId.takeIf { ui.libraryTab == LibraryTab.WEBDAV },
            stack = if (ui.libraryTab == LibraryTab.WEBDAV) ui.webDavPathStack else emptyList(),
            fromStats = ui.showStatsScreen
        )
    }

    fun setDestination(dest: MainDestination) {
        state.update {
            it.copy(
                destination = dest,
                showStatsScreen = false
            )
        }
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
        if (origin.destination != MainDestination.LIBRARY) {
            state.update { it.copy(destination = origin.destination, showStatsScreen = origin.fromStats) }
            return
        }
        state.update { current ->
            val validFolder = origin.folder?.takeIf { path -> current.folders.isEmpty() || current.folders.any { it.path == path } }
            val validPlaylist = origin.playlist?.takeIf { id -> current.playlists.isEmpty() || current.playlists.any { it.id == id } }
            current.copy(
                destination = origin.destination,
                showStatsScreen = origin.fromStats,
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

data class VideoSubtitleUiState(
    val mediaUri: String? = null,
    val enabled: Boolean = true,
    val cues: List<SubtitleCue> = emptyList(),
    val offsetMs: Long = 0L,
    val label: String? = null,
    val source: String? = null,
    val detectedCode: String? = null,
    val isLoading: Boolean = false,
    val isSearching: Boolean = false,
    val isGeneratingOnPc: Boolean = false,
    val pcProgress: Float? = null,
    val lanPcAvailable: Boolean = false,
    val lanPcSourceId: String? = null,
    val lanPcName: String? = null,
    val statusMessage: String? = null,
    val candidates: List<OnlineSubtitleCandidate> = emptyList()
)

@OptIn(UnstableApi::class)
class AnMusicViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as AnMusicApp
    private val persistence = app.persistenceRepository
    private val subtitles = app.subtitleRepository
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

    private val _videoSubtitleState = MutableStateFlow(VideoSubtitleUiState())
    val videoSubtitleState: StateFlow<VideoSubtitleUiState> = _videoSubtitleState.asStateFlow()
    private var subtitleLoadJob: Job? = null
    private var subtitleSearchJob: Job? = null
    private var subtitleOpSerial = 0L
    private var pendingSubtitleImportTarget: LocalMediaItem? = null

    private var scanJob: Job? = null
    private var remoteCatalogSyncJob: Job? = null
    private var javScrapeJob: Job? = null
    private var initialAutoTagAttempted = false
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
            persistence.remoteAudioCatalog.collect { catalog ->
                _uiState.update { it.copy(remoteAudioCatalog = catalog) }
            }
        }
        viewModelScope.launch {
            persistence.javMetadata.collect { meta ->
                _uiState.update { it.copy(javMetadataByCode = meta) }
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
        viewModelScope.launch {
            mixerState
                .map { it.videoTrack.media }
                .distinctUntilChangedBy { it?.uri }
                .collect { media ->
                    loadSubtitleForVideo(media)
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
                customPreferenceKeywords = saved.customPreferenceKeywords,
                blockedPreferenceKeywords = saved.blockedPreferenceKeywords,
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
        _uiState.update { it.copy(isAppLocked = true, lockEntryId = lockEntry, showSettingsSheet = false, showStatsScreen = false, recommendationStatus = null) }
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
        if (!initialAutoTagAttempted &&
            (saved.tagsByUri.isEmpty() || saved.autoTagVersion < AudioPreferenceEngine.CURRENT_AUTO_TAG_VERSION) &&
            visible?.allMedia.orEmpty().isNotEmpty()
        ) {
            initialAutoTagAttempted = true
            autoTagAllMedia(silent = true)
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
        val ui = _uiState.value
        val activeTag = ui.selectedTag ?: return
        val matchesNewTab = when (tab) {
            LibraryTab.AUDIO -> ui.allMedia.any { it.kind == MediaKind.AUDIO && activeTag in ui.tagsByUri[ui.aliases[it.uri] ?: it.uri].orEmpty() }
            LibraryTab.VIDEO -> ui.allMedia.any { it.kind == MediaKind.VIDEO && activeTag in ui.tagsByUri[ui.aliases[it.uri] ?: it.uri].orEmpty() }
            else -> true
        }
        if (!matchesNewTab) {
            _uiState.update { it.copy(selectedTag = null) }
        }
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
        _uiState.update {
            it.copy(
                showSettingsSheet = visible,
                showStatsScreen = if (visible) false else it.showStatsScreen
            )
        }
    }

    fun setStatsVisible(visible: Boolean, scope: AudioPreferenceEngine.StatsMediaScope? = null) {
        _uiState.update {
            it.copy(
                showStatsScreen = visible,
                statsScope = scope ?: it.statsScope,
                showSettingsSheet = if (visible) false else it.showSettingsSheet
            )
        }
    }

    fun setStatsScope(scope: AudioPreferenceEngine.StatsMediaScope) {
        _uiState.update { it.copy(statsScope = scope) }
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

    fun buildAudioDashboard(
        scope: AudioPreferenceEngine.StatsMediaScope,
        activeTagFilters: Map<AudioPreferenceEngine.PreferenceTagDimension, String>,
        activeAuthorFilter: String?,
        activeDurationFilter: AudioPreferenceEngine.StatsDurationBucket?,
        similarRefreshSeed: Int,
        unlistenedRefreshSeed: Int
    ): AudioPreferenceEngine.AudioDashboard {
        val ui = _uiState.value
        val hiddenUris = ui.hiddenMediaUris
        val hiddenFolders = ui.hiddenFolderPaths
        val mediaPool = buildList {
            addAll(ui.allMedia)
            ui.remoteMedia.values.forEach { if (it.uri !in hiddenUris && it.folderPath !in hiddenFolders) add(it) }
            ui.remoteAudioCatalog.values.forEach { if (it.uri !in hiddenUris && it.folderPath !in hiddenFolders) add(it) }
        }
        return AudioPreferenceEngine.buildDashboard(
            audioItems = mediaPool,
            statsByUri = ui.mediaStats,
            aliases = ui.aliases,
            favoriteUris = ui.favoriteUris,
            tagsByUri = ui.tagsByUri,
            playlists = ui.playlists,
            excludedUris = ui.excludedRecommendUris,
            excludedFolders = ui.excludedRecommendFolders,
            folderMembers = ui.folderMembers,
            audioFileNames = rawScan?.audioFileNames.orEmpty(),
            customKeywords = ui.customPreferenceKeywords,
            blockedKeywords = ui.blockedPreferenceKeywords,
            javMetadataByCode = ui.javMetadataByCode,
            scope = scope,
            activeTagFilters = activeTagFilters,
            activeAuthorFilter = activeAuthorFilter,
            activeDurationFilter = activeDurationFilter,
            similarRefreshSeed = similarRefreshSeed,
            unlistenedRefreshSeed = unlistenedRefreshSeed
        )
    }

    fun autoTagAllMedia(silent: Boolean = false) = persist {
        val ui = _uiState.value
        val fileNames = rawScan?.audioFileNames.orEmpty()
        val hiddenUris = ui.hiddenMediaUris
        val hiddenFolders = ui.hiddenFolderPaths
        val allItems = buildList {
            addAll(ui.allMedia)
            ui.remoteMedia.values.forEach { if (it.uri !in hiddenUris && it.folderPath !in hiddenFolders) add(it) }
            ui.remoteAudioCatalog.values.forEach { if (it.uri !in hiddenUris && it.folderPath !in hiddenFolders) add(it) }
        }.distinctBy { ui.aliases[it.uri] ?: it.uri }

        if (allItems.isEmpty()) {
            if (!silent) emitFeedback("暂无可打标的音视频")
            return@persist
        }

        val computedByUri = withContext(Dispatchers.Default) {
            allItems.associate { item ->
                val canonical = ui.aliases[item.uri] ?: item.uri
                canonical to AudioPreferenceEngine.computeAutoTagsForItem(
                    item = item,
                    fileName = fileNames[item.uri],
                    customKeywords = ui.customPreferenceKeywords,
                    blockedKeywords = ui.blockedPreferenceKeywords,
                    javMetadataByCode = ui.javMetadataByCode
                )
            }
        }
        val remoteByCanonical = allItems
            .filter { it.isWebDav }
            .associateBy { ui.aliases[it.uri] ?: it.uri }

        var taggedItemsCount = 0
        val managedLower = buildSet {
            AudioPreferenceEngine.managedAutoTags.forEach { add(it.lowercase(Locale.ROOT)) }
            ui.javMetadataByCode.values.forEach { meta ->
                meta.actresses.forEach { add(AudioPreferenceEngine.canonicalActressName(it).lowercase(Locale.ROOT)) }
            }
        }
        val saved = persistence.update { state ->
            val updatedTags = state.tagsByUri.toMutableMap()
            val validSources = state.webDavSources.mapTo(hashSetOf()) { it.id }
            val promotedRemote = state.remoteMedia.toMutableMap()

            for ((uri, autoTags) in computedByUri) {
                val key = state.canonicalUri(uri)
                val existing = updatedTags[key].orEmpty()
                // Preserve user's manual custom tags while cleanly refreshing engine-managed tags.
                val manualKept = existing.filterNot { it.lowercase(Locale.ROOT) in managedLower }
                val merged = (manualKept + autoTags).distinctBy { it.lowercase(Locale.ROOT) }
                if (merged != existing) {
                    if (merged.isEmpty()) updatedTags.remove(key) else updatedTags[key] = merged
                    taggedItemsCount++
                }
                remoteByCanonical[uri]?.let { remoteItem ->
                    if (remoteItem.webDavSourceId in validSources) {
                        promotedRemote.putIfAbsent(key, remoteItem)
                    }
                }
            }
            state.copy(
                tagsByUri = updatedTags,
                remoteMedia = promotedRemote,
                autoTagVersion = AudioPreferenceEngine.CURRENT_AUTO_TAG_VERSION
            )
        }
        publishPersisted(saved)
        if (!silent) {
            val msg = if (taggedItemsCount > 0) "已更新 $taggedItemsCount 个音视频的标签（共 ${allItems.size} 项）"
            else "全部 ${allItems.size} 个音视频均已是最新标签"
            emitFeedback(msg)
        }
    }

    fun syncRemoteAudioCatalog() {
        if (_uiState.value.isSyncingRemoteCatalog) return
        val sources = _uiState.value.webDavSources
        if (sources.isEmpty()) {
            emitFeedback("请先在曲库「远程」添加局域网电脑或 WebDAV")
            return
        }
        remoteCatalogSyncJob?.cancel()
        _uiState.update { it.copy(isSyncingRemoteCatalog = true) }
        remoteCatalogSyncJob = viewModelScope.launch {
            try {
                val res = persistence.syncRemoteAudioCatalog(sources)
                ensureActive()
                if (res.syncedSources > 0) {
                    autoTagAllMedia(silent = true)
                }
                val msg = when {
                    res.syncedSources > 0 && res.failedSources == 0 ->
                        "已同步 ${res.syncedSources} 个远程源，索引并打标 ${res.totalAudioCount} 项媒体"
                    res.syncedSources > 0 ->
                        "已同步 ${res.syncedSources} 个远程源（${res.failedSources} 个离线），共索引 ${res.totalAudioCount} 项"
                    else -> "远程源暂未连接，未能同步索引"
                }
                emitFeedback(msg)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emitFeedback("同步远程索引失败，请稍后重试")
            } finally {
                _uiState.update { it.copy(isSyncingRemoteCatalog = false) }
            }
        }
    }

    fun scrapeJavVideoMetadata() {
        if (_uiState.value.isScrapingJavMetadata) return
        val ui = _uiState.value
        val hiddenUris = ui.hiddenMediaUris
        val hiddenFolders = ui.hiddenFolderPaths
        val videos = buildList {
            addAll(ui.allMedia.filter { it.kind == MediaKind.VIDEO })
            ui.remoteMedia.values.forEach {
                if (it.kind == MediaKind.VIDEO && it.uri !in hiddenUris && it.folderPath !in hiddenFolders) add(it)
            }
            ui.remoteAudioCatalog.values.forEach {
                if (it.kind == MediaKind.VIDEO && it.uri !in hiddenUris && it.folderPath !in hiddenFolders) add(it)
            }
        }.distinctBy { ui.aliases[it.uri] ?: it.uri }

        val codes = videos.mapNotNull { AudioPreferenceEngine.extractJavCodeForMedia(it) }.distinct()
        if (codes.isEmpty()) {
            emitFeedback("当前视频库中没有检测到番号格式的视频")
            return
        }
        val missingCount = codes.count { it !in ui.javMetadataByCode }
        if (missingCount == 0) {
            autoTagAllMedia(silent = true)
            emitFeedback("全部 ${codes.size} 个番号均已缓存，已刷新女演员与标签")
            return
        }

        javScrapeJob?.cancel()
        _uiState.update {
            it.copy(
                isScrapingJavMetadata = true,
                javScrapeProgress = "正在补全视频信息 0 / $missingCount…"
            )
        }
        javScrapeJob = viewModelScope.launch {
            try {
                val summary = persistence.scrapeJavMetadata(codes) { done, total ->
                    _uiState.update { it.copy(javScrapeProgress = "正在补全视频信息 $done / $total…") }
                }
                ensureActive()
                if (summary.fetched > 0) {
                    autoTagAllMedia(silent = true)
                }
                val msg = when {
                    summary.fetched > 0 && summary.failed == 0 ->
                        "已补全 ${summary.fetched} 个视频的女演员与标签"
                    summary.fetched > 0 ->
                        "已补全 ${summary.fetched}/${summary.requested} 个视频信息，并已更新标签"
                    else -> "未能获取到视频信息，请检查网络连接后重试"
                }
                emitFeedback(msg)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emitFeedback("补全视频信息失败，请稍后重试")
            } finally {
                _uiState.update { it.copy(isScrapingJavMetadata = false, javScrapeProgress = null) }
            }
        }
    }

    fun addCustomPreferenceKeyword(raw: String) {
        val kw = raw.trim()
        if (kw.length < 2 || kw.length > 20) {
            emitFeedback("关键词长度需为 2–20 个字")
            return
        }
        persist {
            val saved = persistence.update { state ->
                val exists = state.customPreferenceKeywords.any { it.equals(kw, ignoreCase = true) }
                val updatedCustom = if (exists) state.customPreferenceKeywords else state.customPreferenceKeywords + kw
                val updatedBlocked = state.blockedPreferenceKeywords.filterNot { it.equals(kw, ignoreCase = true) }.toSet()
                state.copy(
                    customPreferenceKeywords = updatedCustom,
                    blockedPreferenceKeywords = updatedBlocked
                )
            }
            publishPersisted(saved)
        }
    }

    fun removeCustomPreferenceKeyword(keyword: String) = persist {
        val saved = persistence.update { state ->
            state.copy(
                customPreferenceKeywords = state.customPreferenceKeywords.filterNot { it.equals(keyword, ignoreCase = true) }
            )
        }
        publishPersisted(saved)
    }

    fun toggleBlockedPreferenceKeyword(raw: String) {
        val kw = raw.trim()
        if (kw.isEmpty()) return
        persist {
            val saved = persistence.update { state ->
                val alreadyBlocked = state.blockedPreferenceKeywords.any { it.equals(kw, ignoreCase = true) }
                val updatedBlocked = if (alreadyBlocked) {
                    state.blockedPreferenceKeywords.filterNot { it.equals(kw, ignoreCase = true) }.toSet()
                } else {
                    state.blockedPreferenceKeywords + kw
                }
                val updatedCustom = if (alreadyBlocked) {
                    state.customPreferenceKeywords
                } else {
                    state.customPreferenceKeywords.filterNot { it.equals(kw, ignoreCase = true) }
                }
                state.copy(
                    customPreferenceKeywords = updatedCustom,
                    blockedPreferenceKeywords = updatedBlocked
                )
            }
            publishPersisted(saved)
        }
    }

    private fun recordAudioPlayStart(item: LocalMediaItem) {
        if (item.isWebDav) persistence.promoteCatalogRemoteMedia(item)
        persistence.enqueueStatUpdates(
            mapOf(
                item.uri to AppPersistenceRepository.StatDelta(
                    playCountDelta = 0,
                    listenMsDelta = 0L,
                    playedAtMs = System.currentTimeMillis(),
                    openCountDelta = 1
                )
            )
        )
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
            if (verifiedLanOwner && source.isLanPc && !source.deviceId.isNullOrBlank()) {
                val pruned = pruneConflictingPeersForVerifiedSource(_uiState.value.discoveredLanPeers, source)
                if (pruned != _uiState.value.discoveredLanPeers) {
                    persistence.updateDiscoveredLanPeers(pruned)
                    _uiState.update { it.withDiscoveredLanPeers(pruned) }
                }
            }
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
        saved.webDavSources.firstOrNull { it.id == original.id }?.let { migrated ->
            val pruned = pruneConflictingPeersForVerifiedSource(_uiState.value.discoveredLanPeers, migrated)
            if (pruned != _uiState.value.discoveredLanPeers) {
                persistence.updateDiscoveredLanPeers(pruned)
                _uiState.update { it.withDiscoveredLanPeers(pruned) }
            }
        }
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
        dismissStalePrimaryTrackUndo()
        val queue = contextQueue.ifEmpty { listOf(item) }
        val start = queue.indexOfFirst { it.uri == item.uri }.coerceAtLeast(0)
        val gate = engine.playPrimary(item, queue, start)
        if (gate.isAllowed) recordAudioPlayStart(item)
        return gate
    }

    fun playAsAudioPrimary(item: LocalMediaItem, contextQueue: List<LocalMediaItem>) {
        presentPlayback(playPrimary(item, contextQueue))
    }

    @Suppress("UNUSED_PARAMETER") // Preserve the caller signature without retaining the library queue.
    fun addAsOverlayTrack(item: LocalMediaItem, contextQueue: List<LocalMediaItem>) {
        addSingleOverlay(item, mixerState, { queue, index ->
            engine.addOverlayTrack(item, queue, index).gate.also { gate ->
                if (gate.isAllowed) recordAudioPlayStart(item)
            }
        }, ::emitFeedback)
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

    fun removeAudioTrack(trackId: String) {
        val memento = engine.removeAudioTrack(trackId) ?: return
        enqueueFeedback(
            UserFeedbackEvent(
                message = "已移除音轨：${memento.media.title}",
                undoLabel = "撤销",
                onUndo = { presentPlayback(engine.restoreAudioTrack(memento)) },
                isPrimaryTrackUndo = memento.isPrimary
            )
        )
    }

    private fun dismissStalePrimaryTrackUndo() {
        _feedback.update { queue ->
            if (queue.any(UserFeedbackEvent::isPrimaryTrackUndo)) {
                queue.filterNot(UserFeedbackEvent::isPrimaryTrackUndo)
            } else queue
        }
    }

    fun removeOverlayTrack(trackId: String) = removeAudioTrack(trackId)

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
        val gate = engine.openVideo(item, contextQueue)
        if (gate.isAllowed) recordAudioPlayStart(item)
        presentPlayback(gate, showVideo = true)
    }

    fun videoNext() { presentPlayback(engine.videoNext()) }

    fun videoPrevious() { presentPlayback(engine.videoPrevious()) }

    fun cycleVideoLoopMode() { engine.cycleVideoLoopMode() }

    fun setVideoTemporarySpeed(speed: Float?) { engine.setVideoTemporarySpeed(speed) }

    // ==================== VIDEO SUBTITLES ====================

    private fun canonicalVideoUri(uri: String): String = _uiState.value.aliases[uri] ?: uri

    private fun detectCodeForVideo(item: LocalMediaItem): String? {
        AudioPreferenceEngine.extractJavCodeForMedia(item)?.let { return it }
        val fallback = Regex("""(?i)(?<![a-z0-9])([a-z]{2,5})-?(\d{3,4})(?=mp4|mkv|mov)""").find(item.title)
        if (fallback != null) {
            val prefix = fallback.groupValues[1].uppercase(Locale.ROOT)
            if (prefix.lowercase(Locale.ROOT) !in setOf("vid", "img", "h264", "h265", "x264", "x265", "part", "disc")) {
                return "$prefix-${fallback.groupValues[2]}"
            }
        }
        return null
    }

    private fun findLanPcSourceForVideo(media: LocalMediaItem?, preferredSourceId: String? = null): WebDavSource? {
        val sources = _uiState.value.webDavSources
        if (preferredSourceId != null) {
            sources.firstOrNull { it.id == preferredSourceId && it.isLanPc && !it.endpointSuperseded }?.let { return it }
        }
        if (media?.isWebDav == true && media.webDavSourceId != null) {
            sources.firstOrNull { it.id == media.webDavSourceId && it.isLanPc && !it.endpointSuperseded }?.let { return it }
        }
        return sources.firstOrNull { it.isLanPc && !it.endpointSuperseded }
    }

    private fun loadSubtitleForVideo(media: LocalMediaItem?) {
        subtitleLoadJob?.cancel()
        subtitleSearchJob?.cancel()
        subtitleOpSerial++
        if (media == null) {
            _videoSubtitleState.value = VideoSubtitleUiState()
            return
        }
        val uri = media.uri
        val canonical = canonicalVideoUri(uri)
        val detectedCode = detectCodeForVideo(media)
        val lanPc = findLanPcSourceForVideo(media)
        _videoSubtitleState.value = VideoSubtitleUiState(
            mediaUri = uri,
            detectedCode = detectedCode,
            lanPcAvailable = lanPc != null,
            lanPcSourceId = lanPc?.id,
            lanPcName = lanPc?.name,
            isLoading = true
        )
        subtitleLoadJob = viewModelScope.launch {
            val loaded = subtitles.loadOrDiscover(
                item = media,
                canonicalUri = canonical,
                javCode = detectedCode,
                contentResolver = app.contentResolver,
                safParentDocId = rawScan?.safParents?.get(uri)
            )
            if (_videoSubtitleState.value.mediaUri != uri) return@launch
            if (loaded != null) {
                _videoSubtitleState.value = VideoSubtitleUiState(
                    mediaUri = uri,
                    enabled = loaded.record.enabled,
                    cues = loaded.cues,
                    offsetMs = loaded.record.offsetMs,
                    label = loaded.record.label,
                    source = loaded.record.source,
                    detectedCode = loaded.record.javCode ?: detectedCode,
                    lanPcAvailable = lanPc != null,
                    lanPcSourceId = lanPc?.id,
                    lanPcName = lanPc?.name,
                    isLoading = false
                )
            } else {
                _videoSubtitleState.value = VideoSubtitleUiState(
                    mediaUri = uri,
                    detectedCode = detectedCode,
                    lanPcAvailable = lanPc != null,
                    lanPcSourceId = lanPc?.id,
                    lanPcName = lanPc?.name,
                    isLoading = false
                )
            }
        }
    }

    fun setVideoSubtitlesEnabled(enabled: Boolean) {
        val current = _videoSubtitleState.value
        val uri = current.mediaUri ?: return
        _videoSubtitleState.update { it.copy(enabled = enabled) }
        viewModelScope.launch(Dispatchers.IO) {
            subtitles.updateEnabled(canonicalVideoUri(uri), enabled)
        }
    }

    fun adjustVideoSubtitleOffset(deltaMs: Long) {
        val current = _videoSubtitleState.value
        val uri = current.mediaUri ?: return
        val next = (current.offsetMs + deltaMs).coerceIn(-600_000L, 600_000L)
        _videoSubtitleState.update { it.copy(offsetMs = next) }
        viewModelScope.launch(Dispatchers.IO) {
            subtitles.updateOffset(canonicalVideoUri(uri), next)
        }
    }

    fun resetVideoSubtitleOffset() {
        val current = _videoSubtitleState.value
        val uri = current.mediaUri ?: return
        _videoSubtitleState.update { it.copy(offsetMs = 0L) }
        viewModelScope.launch(Dispatchers.IO) {
            subtitles.updateOffset(canonicalVideoUri(uri), 0L)
        }
    }

    fun clearCurrentVideoSubtitle() {
        val current = _videoSubtitleState.value
        val uri = current.mediaUri ?: return
        subtitleSearchJob?.cancel()
        subtitleOpSerial++
        viewModelScope.launch(Dispatchers.IO) {
            subtitles.remove(canonicalVideoUri(uri))
        }
        _videoSubtitleState.value = VideoSubtitleUiState(
            mediaUri = uri,
            detectedCode = current.detectedCode,
            lanPcAvailable = current.lanPcAvailable,
            lanPcSourceId = current.lanPcSourceId,
            lanPcName = current.lanPcName,
            statusMessage = "已清除当前视频缓存字幕"
        )
    }

    /** Captures the active video before launching the system document picker so playback changes cannot misbind the import. */
    fun beginSubtitleImport(): Boolean {
        val media = engine.uiState.value.videoTrack.media ?: run {
            emitFeedback("请先打开要加载字幕的视频")
            return false
        }
        pendingSubtitleImportTarget = media
        return true
    }

    fun cancelPendingSubtitleImport() {
        pendingSubtitleImportTarget = null
    }

    fun importVideoSubtitleFromUri(documentUri: Uri) {
        val targetMedia = pendingSubtitleImportTarget ?: engine.uiState.value.videoTrack.media
        pendingSubtitleImportTarget = null
        if (targetMedia == null) {
            emitFeedback("请先打开要加载字幕的视频")
            return
        }
        val videoUri = targetMedia.uri
        val canonical = canonicalVideoUri(videoUri)
        val detectedCode = detectCodeForVideo(targetMedia)
        viewModelScope.launch(Dispatchers.IO) {
            val displayName = runCatching {
                DocumentFile.fromSingleUri(app, documentUri)?.name
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: "外挂字幕.srt"
            val bytes = runCatching {
                app.contentResolver.openInputStream(documentUri)?.use { input ->
                    SrtParser.readBoundedBytes(input, SrtParser.MAX_SUBTITLE_BYTES)
                }
            }.getOrNull()
            if (bytes == null || bytes.isEmpty()) {
                _videoSubtitleState.update {
                    if (it.mediaUri == videoUri) it.copy(statusMessage = "无法读取字幕文件或文件超过 8 MB") else it
                }
                emitFeedback("无法读取字幕文件")
                return@launch
            }
            val parsed = SrtParser.parseAndNormalize(SrtParser.decodeBytes(bytes))
            if (parsed.cues.isEmpty()) {
                _videoSubtitleState.update {
                    if (it.mediaUri == videoUri) it.copy(statusMessage = "未识别到有效的 SRT/VTT 字幕时间轴") else it
                }
                emitFeedback("字幕文件格式无效")
                return@launch
            }
            val saved = subtitles.saveNormalizedSubtitle(
                canonicalUri = canonical,
                javCode = detectedCode,
                label = "本地导入 · $displayName",
                source = "imported",
                normalizedSrt = parsed.normalizedSrt,
                durationMs = targetMedia.durationMs,
                fileSizeBytes = targetMedia.sizeBytes
            )
            if (saved == null) {
                _videoSubtitleState.update {
                    if (it.mediaUri == videoUri) it.copy(statusMessage = "保存字幕缓存失败，请检查存储空间") else it
                }
                emitFeedback("保存字幕失败")
                return@launch
            }
            _videoSubtitleState.update { current ->
                if (current.mediaUri != videoUri) current else current.copy(
                    enabled = true,
                    cues = parsed.cues,
                    offsetMs = saved.offsetMs,
                    label = saved.label,
                    source = saved.source,
                    statusMessage = "已导入 ${parsed.cues.size} 条字幕" +
                        if (parsed.fixedTimestampLines > 0) "（已自动修复 ${parsed.fixedTimestampLines} 行时间轴）" else ""
                )
            }
            emitFeedback("已导入字幕：${parsed.cues.size} 条")
        }
    }

    fun searchOnlineVideoSubtitle(customQuery: String? = null) {
        val media = engine.uiState.value.videoTrack.media ?: return
        val videoUri = media.uri
        val canonical = canonicalVideoUri(videoUri)
        val detectedCode = _videoSubtitleState.value.detectedCode ?: detectCodeForVideo(media)
        // Never leak raw private local filenames to public search engines when the user submits an empty query.
        val query = (if (customQuery != null) customQuery.trim() else detectedCode.orEmpty().trim())
        if (query.isEmpty()) {
            _videoSubtitleState.update {
                if (it.mediaUri == videoUri) it.copy(statusMessage = "请先输入番号或关键词再联网搜索") else it
            }
            return
        }
        val targetCode = Regex("""(?i)^[a-z]{2,5}-?\d{3,4}$""").find(query)?.value
            ?.let { raw ->
                if ('-' in raw) raw.uppercase(Locale.ROOT)
                else raw.replace(Regex("""(?i)^([a-z]{2,5})(\d{3,4})$"""), "$1-$2").uppercase(Locale.ROOT)
            } ?: detectedCode?.takeIf { query.equals(it, ignoreCase = true) }

        subtitleSearchJob?.cancel()
        val opId = ++subtitleOpSerial
        _videoSubtitleState.update {
            if (it.mediaUri == videoUri) it.copy(
                isSearching = true,
                isGeneratingOnPc = false,
                pcProgress = null,
                statusMessage = "正在公开源搜索「$query」中文字幕…"
            ) else it
        }
        subtitleSearchJob = viewModelScope.launch {
            try {
                val (candidates, result) = SubtitleCatScraper.searchAndDownloadBest(query, targetCode)
                if (_videoSubtitleState.value.mediaUri != videoUri || subtitleOpSerial != opId) return@launch
                if (result != null) {
                    val saved = withContext(Dispatchers.IO) {
                        subtitles.saveNormalizedSubtitle(
                            canonicalUri = canonical,
                            javCode = targetCode ?: detectedCode,
                            label = "SubtitleCat (${result.langTag}) · ${result.candidate.title}",
                            source = "online",
                            normalizedSrt = result.parsed.normalizedSrt,
                            durationMs = media.durationMs,
                            fileSizeBytes = media.sizeBytes
                        )
                    }
                    if (saved == null) {
                        _videoSubtitleState.update { cur ->
                            if (cur.mediaUri != videoUri || subtitleOpSerial != opId) cur
                            else cur.copy(statusMessage = "字幕已下载但写入本地缓存失败，请检查存储空间")
                        }
                        return@launch
                    }
                    _videoSubtitleState.update { current ->
                        if (current.mediaUri != videoUri || subtitleOpSerial != opId) current else current.copy(
                            enabled = true,
                            cues = result.parsed.cues,
                            offsetMs = saved.offsetMs,
                            label = saved.label,
                            source = saved.source,
                            detectedCode = targetCode ?: detectedCode,
                            candidates = candidates.take(8),
                            statusMessage = "已匹配并保存 ${result.parsed.cues.size} 条中文字幕" +
                                if (result.parsed.fixedTimestampLines > 0) "（已自动修复时间轴）" else ""
                        )
                    }
                    emitFeedback("已下载中文字幕（${result.parsed.cues.size} 条）")
                } else {
                    _videoSubtitleState.update { current ->
                        if (current.mediaUri != videoUri || subtitleOpSerial != opId) current else current.copy(
                            candidates = candidates.take(8),
                            statusMessage = if (candidates.isEmpty()) "未在公开源找到「$query」的中文字幕"
                                else "找到 ${candidates.size} 条记录但暂无可用中文 SRT，可尝试手动导入"
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _videoSubtitleState.update { current ->
                    if (current.mediaUri != videoUri || subtitleOpSerial != opId) current else current.copy(
                        statusMessage = "联网搜索失败，请检查网络后重试"
                    )
                }
            } finally {
                if (subtitleOpSerial == opId) {
                    _videoSubtitleState.update { cur ->
                        if (cur.mediaUri == videoUri) cur.copy(isSearching = false) else cur
                    }
                }
            }
        }
    }

    fun selectOnlineSubtitleCandidate(candidate: OnlineSubtitleCandidate) {
        val media = engine.uiState.value.videoTrack.media ?: return
        val videoUri = media.uri
        val canonical = canonicalVideoUri(videoUri)
        val detectedCode = _videoSubtitleState.value.detectedCode ?: detectCodeForVideo(media)
        subtitleSearchJob?.cancel()
        val opId = ++subtitleOpSerial
        _videoSubtitleState.update {
            if (it.mediaUri == videoUri) it.copy(
                isSearching = true,
                isGeneratingOnPc = false,
                pcProgress = null,
                statusMessage = "正在下载「${candidate.title}」…"
            ) else it
        }
        subtitleSearchJob = viewModelScope.launch {
            try {
                val result = SubtitleCatScraper.downloadChineseSrt(candidate)
                if (_videoSubtitleState.value.mediaUri != videoUri || subtitleOpSerial != opId) return@launch
                if (result != null) {
                    val saved = withContext(Dispatchers.IO) {
                        subtitles.saveNormalizedSubtitle(
                            canonicalUri = canonical,
                            javCode = detectedCode,
                            label = "SubtitleCat (${result.langTag}) · ${result.candidate.title}",
                            source = "online",
                            normalizedSrt = result.parsed.normalizedSrt,
                            durationMs = media.durationMs,
                            fileSizeBytes = media.sizeBytes
                        )
                    }
                    if (saved == null) {
                        _videoSubtitleState.update { cur ->
                            if (cur.mediaUri != videoUri || subtitleOpSerial != opId) cur
                            else cur.copy(statusMessage = "保存候选字幕失败，请检查存储空间")
                        }
                        return@launch
                    }
                    _videoSubtitleState.update { current ->
                        if (current.mediaUri != videoUri || subtitleOpSerial != opId) current else current.copy(
                            enabled = true,
                            cues = result.parsed.cues,
                            offsetMs = saved.offsetMs,
                            label = saved.label,
                            source = saved.source,
                            statusMessage = "已切换为 ${result.parsed.cues.size} 条中文字幕"
                        )
                    }
                    emitFeedback("已切换字幕（${result.parsed.cues.size} 条）")
                } else {
                    _videoSubtitleState.update { current ->
                        if (current.mediaUri != videoUri || subtitleOpSerial != opId) current else current.copy(
                            statusMessage = "该版本暂无可用中文字幕，请尝试其他候选"
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _videoSubtitleState.update { current ->
                    if (current.mediaUri != videoUri || subtitleOpSerial != opId) current else current.copy(
                        statusMessage = "下载候选字幕失败"
                    )
                }
            } finally {
                if (subtitleOpSerial == opId) {
                    _videoSubtitleState.update { cur ->
                        if (cur.mediaUri == videoUri) cur.copy(isSearching = false) else cur
                    }
                }
            }
        }
    }

    fun reportSubtitlePickerFailure() = emitFeedback("设备上没有可用的文件选择器")

    fun generateVideoSubtitleOnLanPc(lang: String = "auto", translateToZh: Boolean = true) {
        val media = engine.uiState.value.videoTrack.media ?: return
        val videoUri = media.uri
        val canonical = canonicalVideoUri(videoUri)
        val currentState = _videoSubtitleState.value
        val detectedCode = currentState.detectedCode ?: detectCodeForVideo(media)
        val lanSource = findLanPcSourceForVideo(media, preferredSourceId = currentState.lanPcSourceId)
        if (lanSource == null) {
            _videoSubtitleState.update {
                if (it.mediaUri == videoUri) it.copy(
                    lanPcAvailable = false,
                    lanPcSourceId = null,
                    lanPcName = null,
                    statusMessage = "请先在「曲库 → 远程」配对局域网电脑 (pc-share)"
                ) else it
            }
            return
        }

        subtitleSearchJob?.cancel()
        val opId = ++subtitleOpSerial
        _videoSubtitleState.update {
            if (it.mediaUri == videoUri) it.copy(
                isSearching = false,
                isGeneratingOnPc = true,
                pcProgress = 0.02f,
                lanPcAvailable = true,
                lanPcSourceId = lanSource.id,
                lanPcName = lanSource.name,
                statusMessage = "正在校验并连接局域网电脑「${lanSource.name}」…"
            ) else it
        }
        subtitleSearchJob = viewModelScope.launch {
            try {
                val resolved = withContext(Dispatchers.IO) { persistence.sourceForAccess(lanSource) }
                // Bind cacheKey to duration & size as well so different cuts of the same code never collide.
                val cacheKey = buildString {
                    if (!detectedCode.isNullOrBlank()) append(detectedCode).append('_')
                    else append(media.title).append('_')
                    append(media.durationMs / 1000L).append("s_").append(media.sizeBytes)
                }
                val onProg: (com.anmusic.player.subtitle.PcSubtitleJobStatus) -> Unit = { st ->
                    _videoSubtitleState.update { cur ->
                        if (cur.mediaUri != videoUri || subtitleOpSerial != opId) cur else cur.copy(
                            isGeneratingOnPc = true,
                            pcProgress = st.progress,
                            statusMessage = st.stage.ifBlank { "电脑端处理中…" }
                        )
                    }
                }
                val generated = if (media.isWebDav && media.webDavSourceId == resolved.id && !media.webDavRemotePath.isNullOrBlank()) {
                    PcShareSubtitleClient.generateFromDavPath(
                        baseUrl = resolved.baseUrl,
                        expectedDeviceId = resolved.deviceId,
                        username = resolved.username,
                        password = resolved.password,
                        davPath = media.webDavRemotePath,
                        lang = lang,
                        translateToZh = translateToZh,
                        cacheKey = cacheKey,
                        onProgress = onProg
                    )
                } else if (!media.isWebDav) {
                    PcShareSubtitleClient.generateFromLocalVideo(
                        context = app,
                        videoUri = Uri.parse(videoUri),
                        fileName = media.title,
                        baseUrl = resolved.baseUrl,
                        expectedDeviceId = resolved.deviceId,
                        username = resolved.username,
                        password = resolved.password,
                        lang = lang,
                        translateToZh = translateToZh,
                        cacheKey = cacheKey,
                        onProgress = onProg
                    )
                } else {
                    throw java.io.IOException("当前远程视频不在已配对的局域网电脑上，暂不支持直接发送")
                }

                if (_videoSubtitleState.value.mediaUri != videoUri || subtitleOpSerial != opId) return@launch
                val langHint = when {
                    generated.detectedLang == "ja" && translateToZh -> "日译中"
                    generated.detectedLang == "zh" -> "中文"
                    else -> "AI 字幕"
                }
                val saved = withContext(Dispatchers.IO) {
                    subtitles.saveNormalizedSubtitle(
                        canonicalUri = canonical,
                        javCode = detectedCode,
                        label = "电脑生成 ($langHint · ${resolved.name})",
                        source = "pc-share",
                        normalizedSrt = generated.parsed.normalizedSrt,
                        durationMs = media.durationMs,
                        fileSizeBytes = media.sizeBytes
                    )
                }
                if (saved == null) {
                    _videoSubtitleState.update { cur ->
                        if (cur.mediaUri != videoUri || subtitleOpSerial != opId) cur
                        else cur.copy(statusMessage = "字幕已生成但写入手机缓存失败，请检查存储空间")
                    }
                    return@launch
                }
                _videoSubtitleState.update { cur ->
                    if (cur.mediaUri != videoUri || subtitleOpSerial != opId) cur else cur.copy(
                        enabled = true,
                        cues = generated.parsed.cues,
                        offsetMs = saved.offsetMs,
                        label = saved.label,
                        source = saved.source,
                        statusMessage = if (generated.fromCache) "已复用电脑端缓存字幕（${generated.parsed.cues.size} 条）"
                            else "电脑端已生成并保存 ${generated.parsed.cues.size} 条中文字幕"
                    )
                }
                emitFeedback("已生成中文字幕（${generated.parsed.cues.size} 条）")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _videoSubtitleState.update { cur ->
                    if (cur.mediaUri != videoUri || subtitleOpSerial != opId) cur else cur.copy(
                        statusMessage = e.message ?: "电脑端生成字幕失败"
                    )
                }
            } finally {
                if (subtitleOpSerial == opId) {
                    _videoSubtitleState.update { cur ->
                        if (cur.mediaUri == videoUri) cur.copy(isGeneratingOnPc = false, pcProgress = null) else cur
                    }
                }
            }
        }
    }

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
        dismissStalePrimaryTrackUndo()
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
