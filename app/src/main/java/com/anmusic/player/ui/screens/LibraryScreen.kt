package com.anmusic.player.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.anmusic.player.data.LanPairing
import com.anmusic.player.data.LocalMediaScanner.SourceStatus
import com.anmusic.player.audio.PlaybackGate
import com.anmusic.player.data.StatsRecommender
import com.anmusic.player.data.WebDavClient
import com.anmusic.player.model.AutoCategoryGroup
import com.anmusic.player.model.AutoCategoryKind
import com.anmusic.player.model.LanDiscoveredPeer
import com.anmusic.player.model.LanPairingInput
import com.anmusic.player.model.LibrarySortMode
import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.MediaKind
import com.anmusic.player.model.MediaStat
import com.anmusic.player.model.WebDavEntry
import com.anmusic.player.model.WebDavSource
import com.anmusic.player.model.Playlist
import com.anmusic.player.ui.components.HairlineDivider
import com.anmusic.player.ui.components.MAX_OVERLAY_TRACKS
import com.anmusic.player.ui.components.MinimalActionChip
import com.anmusic.player.ui.components.MinimalEmptyState
import com.anmusic.player.ui.components.MinimalIconButton
import com.anmusic.player.ui.components.MinimalTextControl
import com.anmusic.player.ui.components.OverlayCapacityDecision
import com.anmusic.player.ui.components.RemoteImageThumbnail
import com.anmusic.player.ui.components.RemoteImageViewer
import com.anmusic.player.ui.components.formatDurationMs
import com.anmusic.player.ui.components.isAuthErrorMessage
import com.anmusic.player.ui.components.isRateLimitErrorMessage
import com.anmusic.player.ui.components.planOverlayBatch
import com.anmusic.player.ui.theme.AnMusicColors
import com.anmusic.player.viewmodel.AppUiState
import com.anmusic.player.viewmodel.LibraryTab
import com.anmusic.player.viewmodel.LibraryPlayback
import com.anmusic.player.viewmodel.folderItems
import kotlinx.coroutines.launch
import java.util.Locale

enum class AudioQuickFilter(val label: String) {
    ALL("全部"),
    SHORT("<5分"),
    MEDIUM("5–30分"),
    LONG(">30分"),
    LOSSLESS("无损")
}

internal fun filterAudioByQuickFilter(
    items: List<LocalMediaItem>,
    filter: AudioQuickFilter
): List<LocalMediaItem> = when (filter) {
    AudioQuickFilter.ALL -> items
    AudioQuickFilter.SHORT -> items.filter { it.durationMs < 5 * 60_000L }
    AudioQuickFilter.MEDIUM -> items.filter { it.durationMs in (5 * 60_000L)..(30 * 60_000L) }
    AudioQuickFilter.LONG -> items.filter { it.durationMs > 30 * 60_000L }
    AudioQuickFilter.LOSSLESS -> items.filter { it.isLosslessAudio }
}

enum class RemoteContentFilter(val label: String) {
    ALL("全部"),
    MEDIA("音视频"),
    IMAGES("图片")
}

internal data class PartitionedRemoteSources(
    val lanPcs: List<WebDavSource>,
    val cloudDrives: List<WebDavSource>
)

internal fun partitionRemoteSources(sources: List<WebDavSource>): PartitionedRemoteSources {
    val (lanPcs, cloudDrives) = sources.partition { it.isLanPc }
    return PartitionedRemoteSources(lanPcs = lanPcs, cloudDrives = cloudDrives)
}

internal fun shouldAutoStartLanDiscovery(
    hasSavedLanPcs: Boolean,
    userRequestedScan: Boolean
): Boolean = !hasSavedLanPcs || userRequestedScan

internal class LanScanState {
    var userRequestedScan by mutableStateOf(false)
    var started by mutableStateOf(false)

    fun stop() {
        userRequestedScan = false
        started = false
    }
}

private fun normalizeDeviceId(deviceId: String?): String? =
    deviceId?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

internal fun findMatchingLanSource(
    peer: LanDiscoveredPeer,
    sources: List<WebDavSource>
): WebDavSource? {
    val lanSources = sources.filter { it.isLanPc }
    val peerDeviceId = normalizeDeviceId(peer.deviceId)
    if (peerDeviceId != null) {
        val byDeviceId = lanSources.firstOrNull { normalizeDeviceId(it.deviceId) == peerDeviceId }
        if (byDeviceId != null) return byDeviceId
    }
    val peerBase = peer.baseUrl.trimEnd('/').lowercase(Locale.ROOT)
    return lanSources.firstOrNull { src ->
        if (src.endpointSuperseded) return@firstOrNull false
        val srcDeviceId = normalizeDeviceId(src.deviceId)
        if (peerDeviceId != null && srcDeviceId != null && srcDeviceId != peerDeviceId) {
            false
        } else {
            src.baseUrl.trimEnd('/').lowercase(Locale.ROOT) == peerBase
        }
    }
}

internal data class LanEndpointChange(val source: WebDavSource, val peer: LanDiscoveredPeer)

internal fun lanEndpointChange(source: WebDavSource, peer: LanDiscoveredPeer): LanEndpointChange? {
    val id = normalizeDeviceId(source.deviceId) ?: return null
    if (!source.isLanPc || id != normalizeDeviceId(peer.deviceId) ||
        source.baseUrl.trimEnd('/').equals(peer.baseUrl, ignoreCase = true)) return null
    return LanEndpointChange(source, peer)
}

internal fun lanEndpointConflict(
    source: WebDavSource,
    discoveredPeers: List<LanDiscoveredPeer>
): LanDiscoveredPeer? = LanPairing.findConflictingPeer(source, discoveredPeers)

internal fun isLanSourceOnline(
    source: WebDavSource,
    discoveredPeers: List<LanDiscoveredPeer>
): Boolean {
    if (!source.isLanPc) return false
    val srcDeviceId = normalizeDeviceId(source.deviceId)
    if (srcDeviceId != null && discoveredPeers.any { normalizeDeviceId(it.deviceId) == srcDeviceId }) {
        return true
    }
    if (source.endpointSuperseded) return false
    val srcBase = source.baseUrl.trimEnd('/').lowercase(Locale.ROOT)
    return discoveredPeers.any { peer ->
        val peerDeviceId = normalizeDeviceId(peer.deviceId)
        if (srcDeviceId != null && peerDeviceId != null && srcDeviceId != peerDeviceId) {
            false
        } else {
            peer.baseUrl.trimEnd('/').lowercase(Locale.ROOT) == srcBase
        }
    }
}

internal fun filterRemoteImages(
    entries: List<WebDavEntry>,
    query: String
): List<WebDavEntry> {
    val q = query.trim().lowercase(Locale.getDefault())
    return entries
        .filter { it.isImage }
        .distinctBy { it.fullUrl }
        .filter { q.isEmpty() || it.name.lowercase(Locale.getDefault()).contains(q) }
}

internal data class RemoteDirectoryPartition(
    val directories: List<WebDavEntry>,
    val media: List<LocalMediaItem>,
    val images: List<WebDavEntry>
) {
    val isEmpty: Boolean get() = directories.isEmpty() && media.isEmpty() && images.isEmpty()
}

internal fun filterRemoteDirectoryContent(
    directories: List<WebDavEntry>,
    media: List<LocalMediaItem>,
    images: List<WebDavEntry>,
    filter: RemoteContentFilter
): RemoteDirectoryPartition = when (filter) {
    RemoteContentFilter.ALL -> RemoteDirectoryPartition(directories, media, images)
    RemoteContentFilter.MEDIA -> RemoteDirectoryPartition(emptyList(), media, emptyList())
    RemoteContentFilter.IMAGES -> RemoteDirectoryPartition(emptyList(), emptyList(), images)
}

internal fun formatFileSizeBytes(bytes: Long): String = when {
    bytes <= 0L -> ""
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

private data class LanKeyConnectTarget(
    val peerName: String,
    val baseUrl: String,
    val rootPath: String = "/",
    val existingSourceId: String? = null,
    val deviceId: String? = null
)

internal data class LanPairFormState(
    val pairingCode: String = "",
    val parsedFromCode: LanPairingInput? = null,
    val parseError: String? = null,
    val address: String = "",
    val pcName: String = "",
    val rootPath: String = "/",
    val accessKey: String = "",
    val deviceId: String? = null,
    val derivedFromCode: Boolean = false,
    val submitError: String? = null
) {
    val canSubmit: Boolean
        get() = parseError == null && address.isNotBlank() && accessKey.isNotBlank()
}

internal data class LanPairSubmission(
    val name: String,
    val baseUrl: String,
    val accessKey: String,
    val rootPath: String,
    val deviceId: String? = null
)

private fun canonicalLanEndpointKey(
    raw: String,
    parser: (String) -> Result<LanPairingInput>
): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val parsed = parser(trimmed).getOrNull()
    if (parsed != null) return parsed.baseUrl.trimEnd('/').lowercase(Locale.ROOT)
    return trimmed.trimEnd('/').lowercase(Locale.ROOT)
}

internal fun onLanPairingCodeChanged(
    state: LanPairFormState,
    raw: String,
    parser: (String) -> Result<LanPairingInput> = LanPairing::parse
): LanPairFormState {
    if (raw.isBlank()) {
        // Ignore stray whitespace typed into an already-scrubbed pairing field.
        if (state.derivedFromCode && state.pairingCode.isEmpty() && raw.isNotEmpty()) {
            return state
        }
        return if (state.derivedFromCode) {
            state.copy(
                pairingCode = raw,
                parsedFromCode = null,
                parseError = null,
                address = "",
                pcName = "",
                rootPath = "/",
                accessKey = "",
                deviceId = null,
                derivedFromCode = false,
                submitError = null
            )
        } else {
            state.copy(
                pairingCode = raw,
                parsedFromCode = null,
                parseError = null,
                submitError = null
            )
        }
    }
    return parser(raw).fold(
        onSuccess = { parsed ->
            val hasKey = parsed.key.isNotEmpty() || raw.contains("key=", ignoreCase = true)
            // Scrub the plaintext pairing link only when it contains a key so manual typing stays intact.
            state.copy(
                pairingCode = if (hasKey) "" else raw,
                parsedFromCode = parsed.copy(key = ""),
                parseError = null,
                address = parsed.baseUrl,
                pcName = parsed.name,
                rootPath = parsed.rootPath.ifBlank { "/" },
                accessKey = parsed.key,
                deviceId = parsed.deviceId?.trim()?.takeIf { it.isNotEmpty() },
                derivedFromCode = true,
                submitError = null
            )
        },
        onFailure = { ex ->
            val msg = ex.message?.takeIf { it.isNotBlank() } ?: "配对码格式无效，请检查后重试"
            val scrubbed = if (raw.contains("key=", ignoreCase = true)) "" else raw
            if (state.derivedFromCode) {
                state.copy(
                    pairingCode = scrubbed,
                    parsedFromCode = null,
                    parseError = msg,
                    address = "",
                    pcName = "",
                    rootPath = "/",
                    accessKey = "",
                    deviceId = null,
                    derivedFromCode = false,
                    submitError = null
                )
            } else {
                state.copy(
                    pairingCode = scrubbed,
                    parsedFromCode = null,
                    parseError = msg,
                    submitError = null
                )
            }
        }
    )
}

internal fun onLanManualAddressChanged(
    state: LanPairFormState,
    newAddress: String,
    parser: (String) -> Result<LanPairingInput> = LanPairing::parse
): LanPairFormState {
    val prevEndpoint = canonicalLanEndpointKey(state.address, parser)
    val nextEndpoint = canonicalLanEndpointKey(newAddress, parser)
    val endpointChanged = prevEndpoint != nextEndpoint
    val switchingFromCode = state.parsedFromCode != null || state.derivedFromCode
    return state.copy(
        pairingCode = if (switchingFromCode) "" else state.pairingCode,
        parsedFromCode = null,
        parseError = if (switchingFromCode) null else state.parseError,
        address = newAddress,
        pcName = if (switchingFromCode) "" else state.pcName,
        rootPath = "/",
        accessKey = if (endpointChanged) "" else state.accessKey,
        deviceId = if (endpointChanged || switchingFromCode) null else state.deviceId,
        derivedFromCode = false,
        submitError = null
    )
}

internal fun resolveLanPairSubmission(
    state: LanPairFormState,
    parser: (String) -> Result<LanPairingInput> = LanPairing::parse
): Result<LanPairSubmission> {
    state.parseError?.let { return Result.failure(IllegalArgumentException(it)) }
    val rawAddr = state.address.trim()
    if (rawAddr.isEmpty()) {
        return Result.failure(IllegalArgumentException("请粘贴配对码或输入电脑地址（如 192.168.1.10:9836）"))
    }
    if (state.accessKey.isBlank()) {
        return Result.failure(IllegalArgumentException("请输入访问密钥"))
    }
    val parsedFromCode = state.parsedFromCode
    if (parsedFromCode != null && rawAddr == parsedFromCode.baseUrl) {
        val resolvedName = state.pcName.trim().ifBlank { parsedFromCode.name }.ifBlank { "局域网电脑" }
        val resolvedRoot = parsedFromCode.rootPath.ifBlank { "/" }
        val resolvedDeviceId = state.deviceId?.trim()?.takeIf { it.isNotEmpty() }
            ?: parsedFromCode.deviceId?.trim()?.takeIf { it.isNotEmpty() }
        return Result.success(
            LanPairSubmission(
                name = resolvedName,
                baseUrl = parsedFromCode.baseUrl,
                accessKey = state.accessKey,
                rootPath = resolvedRoot,
                deviceId = resolvedDeviceId
            )
        )
    }
    return parser(rawAddr).fold(
        onSuccess = { manual ->
            val resolvedName = state.pcName.trim().ifBlank { manual.name }.ifBlank { "局域网电脑" }
            val resolvedRoot = manual.rootPath.ifBlank { "/" }
            val resolvedDeviceId = manual.deviceId?.trim()?.takeIf { it.isNotEmpty() }
                ?: state.deviceId?.trim()?.takeIf { it.isNotEmpty() }
            Result.success(
                LanPairSubmission(
                    name = resolvedName,
                    baseUrl = manual.baseUrl,
                    accessKey = state.accessKey,
                    rootPath = resolvedRoot,
                    deviceId = resolvedDeviceId
                )
            )
        },
        onFailure = { ex ->
            val msg = ex.message?.takeIf { it.isNotBlank() } ?: "电脑地址格式无效，请输入如 192.168.1.10:9836"
            Result.failure(IllegalArgumentException(msg))
        }
    )
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun LibraryScreen(
    appState: AppUiState,
    playback: LibraryPlayback,
    playbackError: String?,
    onRequestPermission: () -> Unit,
    onImportSafFolder: () -> Unit,
    onRescan: () -> Unit,
    onOpenSettings: () -> Unit,
    onSelectTab: (LibraryTab) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSelectSortMode: (LibrarySortMode) -> Unit,
    onToggleFavoritesOnly: () -> Unit,
    onSelectTag: (String?) -> Unit,
    onClearFacets: () -> Unit,
    onOpenFolder: (String?) -> Unit,
    onOpenCategory: (String?) -> Unit,
    onOpenPlaylist: (String?) -> Unit,
    onMediaClick: (LocalMediaItem, List<LocalMediaItem>) -> Unit,
    onPlayAsAudioPrimary: (LocalMediaItem, List<LocalMediaItem>) -> Unit,
    onAddOverlay: (LocalMediaItem, List<LocalMediaItem>) -> Unit,
    onAddOverlaysBatch: (List<LocalMediaItem>) -> Unit,
    onCreatePlaylist: suspend (String, List<String>) -> String?,
    onCreatePlaylistWithFolders: suspend (String, List<String>) -> String?,
    onRenamePlaylist: suspend (String, String) -> String?,
    onDeletePlaylist: (String) -> Unit,
    onAddMediaToPlaylist: (String, List<String>) -> Unit,
    onAddFoldersToPlaylist: (String, List<String>) -> Unit,
    onRemoveMediaFromPlaylist: (String, String) -> Unit,
    onRemoveMediaBatchFromPlaylist: (String, List<String>) -> Unit,
    resolvePlaylistItems: (Playlist) -> List<LocalMediaItem>,
    getStatFor: (String) -> MediaStat?,
    statsOverview: () -> StatsRecommender.Overview,
    onPlayRecommendation: (Boolean) -> PlaybackGate,
    onTriggerRecommendation: (List<LocalMediaItem>, String, Boolean) -> Unit,
    onRerollRecommendation: () -> Unit,
    onDismissRecommendation: () -> Unit,
    onToggleFavorite: (String) -> Unit,
    onSetFavoritesBatch: (List<String>, Boolean) -> Unit,
    onAddTag: (String, String) -> Unit,
    onAddTagBatch: (List<String>, String) -> Unit,
    onRemoveTag: (String, String) -> Unit,
    onRenameTag: (String, String) -> Unit,
    onToggleExcludeMedia: (String) -> Unit,
    onSetExcludeMediaBatch: (List<String>, Boolean) -> Unit,
    onToggleExcludeFolder: (String) -> Unit,
    onSetExcludeFoldersBatch: (List<String>, Boolean) -> Unit,
    onHideMediaItems: (List<String>) -> Unit,
    onHideFolders: (List<String>) -> Unit,
    onPlayFoldersAsQueue: (List<String>) -> Unit,
    onAddFoldersAsOverlay: (List<String>) -> Unit,
    onSaveWebDavSource: suspend (WebDavSource) -> String?,
    webDavCredentialNeedsEntry: suspend (WebDavSource) -> Boolean,
    onTestWebDavSource: suspend (WebDavSource) -> String,
    onNavigateWebDavAncestor: (Int) -> Unit,
    onDeleteWebDavSource: (String) -> Unit,
    onOpenWebDavSource: (String?) -> Unit,
    onOpenWebDavDirectory: (String) -> Unit,
    onNavigateWebDavUp: () -> Boolean,
    onRefreshWebDav: () -> Unit,
    onStartLanDiscovery: () -> Unit,
    onStopLanDiscovery: () -> Unit,
    onRefreshLanDiscovery: () -> Unit,
    onMigrateLanPcEndpoint: suspend (WebDavSource, LanDiscoveredPeer) -> String?,
    onConnectLanPc: suspend (String, String, String, String, String?, String?) -> String?,
    onUpdateWebDavPassword: suspend (String, String) -> String?,
    onLoadRemoteImage: suspend (String, String, Int) -> Bitmap?,
    remoteImageErrorHint: (String) -> String? = { null },
    modifier: Modifier = Modifier
) {
    val colors = AnMusicColors.current
    var showSearchBar by rememberSaveable { mutableStateOf(appState.searchQuery.isNotEmpty()) }
    var audioQuickFilter by rememberSaveable { mutableStateOf(AudioQuickFilter.ALL) }
    var remoteContentFilter by rememberSaveable { mutableStateOf(RemoteContentFilter.ALL) }
    var remoteImageGridMode by rememberSaveable { mutableStateOf(true) }
    var showCreatePlaylistDialog by remember { mutableStateOf(false) }
    var showStatsDialog by rememberSaveable { mutableStateOf(false) }
    var showWebDavEditor by remember { mutableStateOf(false) }
    var webDavToEdit by remember { mutableStateOf<WebDavSource?>(null) }
    var webDavToDelete by remember { mutableStateOf<WebDavSource?>(null) }
    var showLanPairDialog by remember { mutableStateOf(false) }
    var lanKeyConnectTarget by remember { mutableStateOf<LanKeyConnectTarget?>(null) }
    var updateKeySource by remember { mutableStateOf<WebDavSource?>(null) }
    var viewingImageIndex by remember { mutableStateOf<Int?>(null) }
    var playlistPickerUris by remember { mutableStateOf<List<String>?>(null) }
    var playlistPickerFolderPaths by remember { mutableStateOf<List<String>?>(null) }
    var tagEditorMedia by remember { mutableStateOf<LocalMediaItem?>(null) }
    var batchTagUris by remember { mutableStateOf<List<String>?>(null) }
    var pendingPlaylistMediaUris by remember { mutableStateOf<List<String>>(emptyList()) }
    var pendingPlaylistFolderPaths by remember { mutableStateOf<List<String>>(emptyList()) }
    var renamePlaylistId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedUris by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedFolderPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var batchMoreMenuExpanded by remember { mutableStateOf(false) }
    var folderBatchMoreExpanded by remember { mutableStateOf(false) }
    var overlayCapacityWarning by remember { mutableStateOf<Pair<OverlayCapacityDecision<LocalMediaItem>, Boolean>?>(null) }

    val haptic = LocalHapticFeedback.current
    val focusManager = LocalFocusManager.current
    fun closeSearch() {
        focusManager.clearFocus()
        showSearchBar = false
        onSearchQueryChange("")
    }

    LaunchedEffect(
        appState.libraryTab,
        appState.selectedFolderPath,
        appState.selectedCategoryId,
        appState.selectedPlaylistId,
        appState.activeWebDavSourceId,
        appState.webDavPathStack
    ) {
        selectedUris = emptySet()
        batchMoreMenuExpanded = false
        if (appState.libraryTab != LibraryTab.FOLDERS || appState.selectedFolderPath != null) {
            selectedFolderPaths = emptySet()
            folderBatchMoreExpanded = false
        }
    }

    LaunchedEffect(appState.activeWebDavSourceId, appState.webDavPathStack) {
        viewingImageIndex = null
        remoteContentFilter = RemoteContentFilter.ALL
    }

    val folderSelectionMode = appState.libraryTab == LibraryTab.FOLDERS &&
        appState.selectedFolderPath == null &&
        selectedFolderPaths.isNotEmpty()
    val selectionMode = selectedUris.isNotEmpty()
    val webDavCanGoBack = appState.libraryTab == LibraryTab.WEBDAV && appState.activeWebDavSourceId != null
    BackHandler(
        enabled = folderSelectionMode || selectionMode || webDavCanGoBack ||
            appState.selectedCategoryId != null || appState.selectedFolderPath != null ||
            appState.selectedPlaylistId != null || showSearchBar
    ) {
        when {
            folderSelectionMode -> selectedFolderPaths = emptySet()
            selectionMode -> selectedUris = emptySet()
            webDavCanGoBack -> onNavigateWebDavUp()
            appState.selectedCategoryId != null -> onOpenCategory(null)
            appState.selectedFolderPath != null -> onOpenFolder(null)
            appState.selectedPlaylistId != null -> onOpenPlaylist(null)
            else -> closeSearch()
        }
    }

    val primaryUri = playback.primaryUri
    val overlayCounts = playback.overlayCounts
    val allTags = remember(appState.tagsByUri) {
        appState.tagsByUri.values.flatten().distinct().sorted()
    }

    val query = appState.searchQuery.trim().lowercase(Locale.getDefault())
    @Composable
    fun filterAndSort(list: List<LocalMediaItem>): List<LocalMediaItem> = remember(
        list, query, appState.aliases, appState.tagsByUri, appState.favoriteUris,
        appState.favoritesOnly, appState.selectedTag, appState.sortMode, appState.mediaStats
    ) {
        val filtered = list.filter { item ->
            val canonical = appState.aliases[item.uri] ?: item.uri
            val matchesQuery = query.isEmpty() ||
                item.title.lowercase(Locale.getDefault()).contains(query) ||
                item.artist.lowercase(Locale.getDefault()).contains(query) ||
                item.folderName.lowercase(Locale.getDefault()).contains(query) ||
                item.formatLabel.lowercase(Locale.getDefault()).contains(query) ||
                appState.tagsByUri[canonical].orEmpty().any { it.lowercase(Locale.getDefault()).contains(query) }
            val matchesFav = !appState.favoritesOnly || canonical in appState.favoriteUris
            val matchesTag = appState.selectedTag == null ||
                appState.selectedTag in appState.tagsByUri[canonical].orEmpty()
            matchesQuery && matchesFav && matchesTag
        }
        when (appState.sortMode) {
            LibrarySortMode.RECENT_ADDED -> filtered
            LibrarySortMode.LEAST_PLAYED -> filtered.sortedWith(
                compareBy<LocalMediaItem>(
                    { getStatFor(it.uri)?.playCount ?: 0 },
                    { getStatFor(it.uri)?.totalListenMs ?: 0L },
                    { it.title.lowercase(Locale.getDefault()) }
                )
            )
            LibrarySortMode.MOST_PLAYED -> filtered.sortedWith(
                compareByDescending<LocalMediaItem> { getStatFor(it.uri)?.playCount ?: 0 }
                    .thenByDescending { getStatFor(it.uri)?.totalListenMs ?: 0L }
            )
            LibrarySortMode.RECENT_PLAYED -> filtered.sortedByDescending { getStatFor(it.uri)?.lastPlayedAtMs ?: 0L }
        }
    }

    val localItems = filterAndSort(appState.allMedia)
    val localAudioBase = remember(localItems) { localItems.filter { it.kind == MediaKind.AUDIO } }
    val localAudio = remember(localAudioBase, audioQuickFilter) {
        filterAudioByQuickFilter(localAudioBase, audioQuickFilter)
    }
    val localVideo = remember(localItems) { localItems.filter { it.kind == MediaKind.VIDEO } }
    val selectedCategory = appState.autoCategories.firstOrNull { it.id == appState.selectedCategoryId }
    val categoryItemsRaw = remember(selectedCategory, appState.allMedia, appState.aliases) {
        if (selectedCategory == null) emptyList()
        else {
            val uriSet = selectedCategory.mediaUris.toSet()
            appState.allMedia.filter { item ->
                item.uri in uriSet || (appState.aliases[item.uri] ?: item.uri) in uriSet
            }
        }
    }
    val categoryItems = filterAndSort(categoryItemsRaw)
    val selectedFolder = appState.folders.firstOrNull { it.path == appState.selectedFolderPath }
    val labeledFolderItems = remember(localItems, appState.folderMembers, selectedFolder) {
        val members = appState.folderMembers[selectedFolder?.path].orEmpty()
        localItems.filter { it.uri in members }
    }
    val selectedFolders = remember(appState.folders, selectedFolderPaths) {
        if (selectedFolderPaths.isEmpty()) emptyList()
        else appState.folders.filter { it.path in selectedFolderPaths }
    }
    LaunchedEffect(appState.folders, selectedFolderPaths) {
        if (selectedFolderPaths.isNotEmpty()) {
            val valid = appState.folders.mapTo(hashSetOf()) { it.path }
            val pruned = selectedFolderPaths.filterTo(linkedSetOf()) { it in valid }
            if (pruned.size != selectedFolderPaths.size) selectedFolderPaths = pruned
        }
    }
    val selectedPlaylist = appState.playlists.firstOrNull { it.id == appState.selectedPlaylistId }
    val resolvedPlaylist = remember(selectedPlaylist, appState.allMedia, appState.remoteMedia, appState.aliases) {
        selectedPlaylist?.let(resolvePlaylistItems).orEmpty()
    }
    val playlistItems = filterAndSort(resolvedPlaylist)
    val webDavEntries = appState.webDavEntries
    val webDavDirectories = remember(webDavEntries) {
        webDavEntries.filter { it.isDirectory }.distinctBy { it.path }
    }
    val unfilteredRemote = remember(webDavEntries) { webDavEntries.mapNotNull { it.mediaItem }.distinctBy { it.uri } }
    val webDavMedia = filterAndSort(unfilteredRemote)
    val allUnfilteredImagesCount = remember(webDavEntries) { webDavEntries.count { it.isImage } }
    val webDavImages = remember(webDavEntries, query) {
        filterRemoteImages(webDavEntries, query)
    }
    LaunchedEffect(webDavImages.size) {
        if (webDavImages.isEmpty()) {
            viewingImageIndex = null
        } else {
            val currentIdx = viewingImageIndex
            if (currentIdx != null && currentIdx >= webDavImages.size) {
                viewingImageIndex = webDavImages.lastIndex
            }
        }
    }
    val visibleWebDavMedia = remember(webDavMedia, remoteContentFilter) {
        if (remoteContentFilter == RemoteContentFilter.IMAGES) emptyList() else webDavMedia
    }
    val currentVisibleItems = when (appState.libraryTab) {
        LibraryTab.ALL -> localItems
        LibraryTab.AUDIO -> localAudio
        LibraryTab.VIDEO -> localVideo
        LibraryTab.CATEGORIES -> if (selectedCategory != null) categoryItems else emptyList()
        LibraryTab.FOLDERS -> if (selectedFolder != null) labeledFolderItems else emptyList()
        LibraryTab.PLAYLISTS -> if (selectedPlaylist != null) playlistItems else emptyList()
        LibraryTab.WEBDAV -> if (appState.activeWebDavSourceId != null) visibleWebDavMedia else emptyList()
    }
    val selectedItems = remember(currentVisibleItems, selectedUris) {
        if (selectedUris.isEmpty()) emptyList()
        else currentVisibleItems.filter { it.uri in selectedUris }
    }
    LaunchedEffect(currentVisibleItems, selectedUris) {
        if (selectedUris.isNotEmpty()) {
            val valid = currentVisibleItems.mapTo(hashSetOf()) { it.uri }
            val pruned = selectedUris.filterTo(linkedSetOf()) { it in valid }
            if (pruned.size != selectedUris.size) selectedUris = pruned
        }
    }
    fun toggleSelectUri(uri: String) {
        selectedUris = if (uri in selectedUris) selectedUris - uri else selectedUris + uri
    }
    fun startMultiSelect(uri: String) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        selectedUris = selectedUris + uri
    }
    fun toggleSelectFolder(path: String) {
        selectedFolderPaths = if (path in selectedFolderPaths) selectedFolderPaths - path else selectedFolderPaths + path
    }
    fun startFolderMultiSelect(path: String) {
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        selectedFolderPaths = selectedFolderPaths + path
    }
    val recommendationEnabled = appState.libraryTab != LibraryTab.WEBDAV ||
        (!appState.isWebDavLoading && appState.webDavError == null && appState.activeWebDavSourceId != null &&
            remoteContentFilter != RemoteContentFilter.IMAGES)
    fun recommend() {
        val (pool, label) = when (appState.libraryTab) {
            LibraryTab.VIDEO -> localVideo to "视频"
            LibraryTab.AUDIO -> localAudio to "音频"
            LibraryTab.CATEGORIES -> if (selectedCategory != null) categoryItems to selectedCategory.title else localItems to "自动分类"
            LibraryTab.FOLDERS -> if (selectedFolder != null) labeledFolderItems to selectedFolder.name else localItems to "全部本地媒体"
            LibraryTab.PLAYLISTS -> if (selectedPlaylist != null) playlistItems to "歌单：${selectedPlaylist.name}" else localItems to "全部本地媒体"
            LibraryTab.WEBDAV -> visibleWebDavMedia to "当前远程目录"
            LibraryTab.ALL -> localItems to "全部本地媒体"
        }
        if (recommendationEnabled) onTriggerRecommendation(pool, label, appState.libraryTab !in listOf(LibraryTab.VIDEO, LibraryTab.AUDIO))
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
    ) {
        if (folderSelectionMode) {
            val allFoldersSelected = appState.folders.isNotEmpty() && selectedFolders.size == appState.folders.size
            val totalFolderFiles = remember(selectedFolders, appState.folderMembers) {
                val distinctUris = linkedSetOf<String>()
                var fallbackCount = 0
                for (folder in selectedFolders) {
                    val members = appState.folderMembers[folder.path]
                    if (members != null) distinctUris.addAll(members)
                    else fallbackCount += folder.itemCount
                }
                distinctUris.size + fallbackCount
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 8.dp, top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MinimalIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "退出文件夹多选",
                    onClick = { selectedFolderPaths = emptySet() }
                )
                Text(
                    text = "已选 ${selectedFolders.size} 个文件夹 · 共 $totalFolderFiles 个文件",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp)
                        .semantics { heading() }
                )
                MinimalTextControl(
                    label = if (allFoldersSelected) "取消全选" else "全选",
                    emphasized = true,
                    onClick = {
                        selectedFolderPaths = if (allFoldersSelected) emptySet()
                        else appState.folders.mapTo(linkedSetOf()) { it.path }
                    }
                )
            }
        } else if (selectionMode) {
            val allSelected = currentVisibleItems.isNotEmpty() && selectedItems.size == currentVisibleItems.size
            val totalSelectedMs = remember(selectedItems) { selectedItems.sumOf { it.durationMs.coerceAtLeast(0L) } }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 8.dp, top = 6.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MinimalIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "退出多选",
                    onClick = { selectedUris = emptySet() }
                )
                Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(
                        text = "已选 ${selectedItems.size} / ${currentVisibleItems.size} 项",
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
                        else currentVisibleItems.mapTo(linkedSetOf()) { it.uri }
                    }
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                MinimalIconButton(
                    icon = Icons.Rounded.Casino,
                    contentDescription = "少听随机推荐",
                    tint = colors.textPrimary,
                    enabled = recommendationEnabled,
                    onClick = ::recommend
                )
                MinimalIconButton(
                    icon = Icons.Rounded.BarChart,
                    contentDescription = "收听统计概览",
                    onClick = { showStatsDialog = true }
                )
                MinimalIconButton(
                    icon = if (showSearchBar) Icons.Rounded.Close else Icons.Rounded.Search,
                    contentDescription = if (showSearchBar) "关闭搜索" else "搜索音视频或标签",
                    onClick = { if (showSearchBar) closeSearch() else showSearchBar = true }
                )
                MinimalIconButton(
                    icon = Icons.Rounded.CreateNewFolder,
                    contentDescription = "导入本地文件夹",
                    onClick = onImportSafFolder
                )
                MinimalIconButton(
                    icon = Icons.Rounded.Settings,
                    contentDescription = "打开设置",
                    onClick = onOpenSettings
                )
            }
        }

        if (showSearchBar) {
            OutlinedTextField(
                value = appState.searchQuery,
                onValueChange = onSearchQueryChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                placeholder = { Text("搜索文件名、文件夹、格式或标签") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp)
            )
        }

        // Underlined Clean Tabs (including 远程 LAN/WebDAV)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LibraryTab.entries.forEach { tab ->
                val isSelected = appState.libraryTab == tab
                Column(
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .selectable(selected = isSelected, role = Role.Tab) { onSelectTab(tab) }
                        .padding(top = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isSelected) colors.textPrimary else colors.textSecondary
                    )
                    Spacer(modifier = Modifier.height(7.dp))
                    Box(
                        modifier = Modifier
                            .width(22.dp)
                            .height(2.dp)
                            .background(if (isSelected) colors.accent else colors.background)
                    )
                }
            }
        }
        HairlineDivider()

        val hasMediaScope = appState.libraryTab in listOf(LibraryTab.ALL, LibraryTab.AUDIO, LibraryTab.VIDEO) ||
            selectedCategory != null || selectedFolder != null || selectedPlaylist != null || appState.activeWebDavSourceId != null
        val hasActiveFacet = appState.favoritesOnly || appState.selectedTag != null
        if (hasMediaScope || hasActiveFacet) {
            val activeTag = appState.selectedTag
            val unselectedTags = remember(allTags, activeTag) {
                allTags.filterNot { it == activeTag }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (hasActiveFacet) {
                    MinimalTextControl("清除", accessibilityLabel = "清除筛选", onClick = onClearFacets)
                }
                MinimalActionChip(
                    label = "收藏",
                    selected = appState.favoritesOnly,
                    compact = true,
                    toggled = appState.favoritesOnly,
                    onClick = onToggleFavoritesOnly
                )
                if (activeTag != null) {
                    MinimalActionChip(
                        label = "#$activeTag",
                        selected = true,
                        compact = true,
                        toggled = true,
                        onClick = { onSelectTag(activeTag) }
                    )
                }
                if (hasMediaScope) {
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 2.dp)
                            .width(1.dp)
                            .height(14.dp)
                            .background(colors.divider)
                    )
                    Row(
                        modifier = Modifier.selectableGroup(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        LibrarySortMode.entries.forEach { mode ->
                            MinimalActionChip(
                                label = mode.label,
                                selected = appState.sortMode == mode,
                                compact = true,
                                selectionRole = Role.RadioButton,
                                onClick = { onSelectSortMode(mode) }
                            )
                        }
                    }
                    unselectedTags.forEach { tag ->
                        MinimalActionChip(
                            label = "#$tag",
                            selected = false,
                            compact = true,
                            toggled = false,
                            onClick = { onSelectTag(tag) }
                        )
                    }
                }
            }
            HairlineDivider()
        }

        if (appState.isScanning || appState.isWebDavLoading) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = colors.accent,
                trackColor = colors.divider
            )
        }

        // Permission reminder (non-blocking)
        if (appState.libraryTab != LibraryTab.WEBDAV && (!appState.hasAudioPermission || !appState.hasVideoPermission)) {
            val missing = when {
                !appState.hasAudioPermission && !appState.hasVideoPermission -> "音频和视频"
                !appState.hasAudioPermission -> "音频"
                else -> "视频"
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surface)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(if (appState.hasSelectedVideoAccess) "已授权部分视频" else "授权扫描本地$missing", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
                    Text("也可通过右上角导入本地目录，或切换到「远程」连接局域网电脑或 WebDAV 网盘。", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                }
                Spacer(modifier = Modifier.width(8.dp))
                MinimalActionChip(label = if (appState.hasSelectedVideoAccess) "重选视频" else "去授权", selected = true, compact = true, onClick = onRequestPermission)
            }
            HairlineDivider()
        }

        val revoked = appState.importedFolders.filter { it.treeUri in appState.revokedSafFolders }
        val incomplete = appState.sourceStatus.values.any { it == SourceStatus.PARTIAL || it == SourceStatus.UNAVAILABLE }
        if (appState.libraryTab != LibraryTab.WEBDAV && (revoked.isNotEmpty() || incomplete)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (revoked.isNotEmpty()) "${revoked.size} 个目录需要重新授权。" else "部分来源未扫描完整。",
                    color = colors.textSecondary,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }
                )
                MinimalActionChip(
                    label = if (revoked.isNotEmpty()) "去设置" else "重扫",
                    compact = true,
                    onClick = if (revoked.isNotEmpty()) onOpenSettings else onRescan
                )
            }
        }

        // Body Content by Tab
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
        when (appState.libraryTab) {
            LibraryTab.ALL -> {
                val items = localItems
                MediaListContent(
                    items = items,
                    primaryUri = primaryUri,
                    overlayCounts = overlayCounts,
                    playingUris = playback.playingUris,
                    selectionMode = selectionMode,
                    selectedUris = selectedUris,
                    appState = appState,
                    getStatFor = getStatFor,
                    emptyTitle = "暂无匹配的音视频",
                    emptySubtitle = "可导入本地文件夹，或切换到「远程」连接局域网电脑或 WebDAV 网盘。",
                    emptyAction = "导入文件夹",
                    onEmptyAction = onImportSafFolder,
                    onMediaClick = { if (selectionMode) toggleSelectUri(it.uri) else onMediaClick(it, items) },
                    onMediaLongClick = { if (selectionMode) toggleSelectUri(it.uri) else startMultiSelect(it.uri) },
                    onPlayAsAudioPrimary = { onPlayAsAudioPrimary(it, items) },
                    onAddOverlay = { onAddOverlay(it, items) },
                    onAddToPlaylistRequest = { playlistPickerUris = listOf(it.uri) },
                    onToggleFavorite = onToggleFavorite,
                    onOpenTagEditor = { tagEditorMedia = it },
                    onToggleExcludeMedia = onToggleExcludeMedia,
                    onHideMedia = { onHideMediaItems(listOf(it.uri)) }
                )
            }

            LibraryTab.AUDIO -> {
                val items = localAudio
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 14.dp)
                            .selectableGroup(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AudioQuickFilter.entries.forEach { filter ->
                            MinimalActionChip(
                                label = filter.label,
                                selected = audioQuickFilter == filter,
                                compact = true,
                                selectionRole = Role.RadioButton,
                                onClick = { audioQuickFilter = filter }
                            )
                        }
                    }
                    HairlineDivider()
                    MediaListContent(
                        items = items,
                        primaryUri = primaryUri,
                        overlayCounts = overlayCounts,
                        playingUris = playback.playingUris,
                        selectionMode = selectionMode,
                        selectedUris = selectedUris,
                        appState = appState,
                        getStatFor = getStatFor,
                        emptyTitle = if (audioQuickFilter == AudioQuickFilter.ALL) "暂无本地音频" else "暂无符合「${audioQuickFilter.label}」条件的音频",
                        emptySubtitle = if (audioQuickFilter == AudioQuickFilter.ALL) {
                            "支持 mp3、m4a、ogg、flac、wav，也支持将 mp4/mov 当纯音频加入音轨。"
                        } else {
                            "可切换其它快捷筛选或清空搜索条件。"
                        },
                        emptyAction = if (audioQuickFilter != AudioQuickFilter.ALL) "查看全部音频" else null,
                        onEmptyAction = if (audioQuickFilter != AudioQuickFilter.ALL) ({ audioQuickFilter = AudioQuickFilter.ALL }) else null,
                        onMediaClick = { if (selectionMode) toggleSelectUri(it.uri) else onMediaClick(it, items) },
                        onMediaLongClick = { if (selectionMode) toggleSelectUri(it.uri) else startMultiSelect(it.uri) },
                        onPlayAsAudioPrimary = { onPlayAsAudioPrimary(it, items) },
                        onAddOverlay = { onAddOverlay(it, items) },
                        onAddToPlaylistRequest = { playlistPickerUris = listOf(it.uri) },
                        onToggleFavorite = onToggleFavorite,
                        onOpenTagEditor = { tagEditorMedia = it },
                        onToggleExcludeMedia = onToggleExcludeMedia,
                        onHideMedia = { onHideMediaItems(listOf(it.uri)) }
                    )
                }
            }

            LibraryTab.VIDEO -> {
                val items = localVideo
                MediaListContent(
                    items = items,
                    primaryUri = primaryUri,
                    overlayCounts = overlayCounts,
                    playingUris = playback.playingUris,
                    selectionMode = selectionMode,
                    selectedUris = selectedUris,
                    appState = appState,
                    getStatFor = getStatFor,
                    emptyTitle = "暂无本地视频",
                    emptySubtitle = "点视频可与后台音频同步播放，或点“+ 纯音”直接叠音。",
                    onMediaClick = { if (selectionMode) toggleSelectUri(it.uri) else onMediaClick(it, items) },
                    onMediaLongClick = { if (selectionMode) toggleSelectUri(it.uri) else startMultiSelect(it.uri) },
                    onPlayAsAudioPrimary = { onPlayAsAudioPrimary(it, items) },
                    onAddOverlay = { onAddOverlay(it, items) },
                    onAddToPlaylistRequest = { playlistPickerUris = listOf(it.uri) },
                    onToggleFavorite = onToggleFavorite,
                    onOpenTagEditor = { tagEditorMedia = it },
                    onToggleExcludeMedia = onToggleExcludeMedia,
                    onHideMedia = { onHideMediaItems(listOf(it.uri)) }
                )
            }

            LibraryTab.CATEGORIES -> {
                if (selectedCategory == null) {
                    if (appState.autoCategories.isEmpty()) {
                        MinimalEmptyState(
                            title = "暂无自动分类",
                            subtitle = "扫描到本地音频或视频后，将按时长、规格与来源、作者与系列自动归类。"
                        )
                    } else {
                        val grouped = remember(appState.autoCategories) {
                            AutoCategoryKind.entries.mapNotNull { kind ->
                                val groups = appState.autoCategories.filter { it.kind == kind && it.mediaUris.isNotEmpty() }
                                if (groups.isEmpty()) null else kind to groups
                            }
                        }
                        val useSingleColumn = LocalDensity.current.fontScale >= 1.4f
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            grouped.forEach { (kind, groups) ->
                                item(key = "cat_header_${kind.name}") {
                                    Text(
                                        text = kind.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.textSecondary,
                                        modifier = Modifier
                                            .padding(horizontal = 4.dp, vertical = 2.dp)
                                            .semantics { heading() }
                                    )
                                }
                                if (useSingleColumn) {
                                    items(groups, key = { "cat_card_${it.id}" }) { group ->
                                        AutoCategoryCard(
                                            group = group,
                                            onClick = { onOpenCategory(group.id) },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                } else {
                                    val rows = groups.chunked(2)
                                    items(rows, key = { row -> "cat_row_${row.joinToString("_") { it.id }}" }) { pair ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            AutoCategoryCard(
                                                group = pair[0],
                                                onClick = { onOpenCategory(pair[0].id) },
                                                modifier = Modifier.weight(1f)
                                            )
                                            if (pair.size > 1) {
                                                AutoCategoryCard(
                                                    group = pair[1],
                                                    onClick = { onOpenCategory(pair[1].id) },
                                                    modifier = Modifier.weight(1f)
                                                )
                                            } else {
                                                Spacer(modifier = Modifier.weight(1f))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MinimalIconButton(
                                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "返回自动分类列表",
                                onClick = { onOpenCategory(null) }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = selectedCategory.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.semantics { heading() }
                                )
                                Text(
                                    text = "${selectedCategory.kind.label} · ${categoryItems.size} 个文件",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (categoryItems.isNotEmpty()) {
                                MinimalTextControl(
                                    label = "少听推荐",
                                    emphasized = true,
                                    onClick = {
                                        onTriggerRecommendation(categoryItems, selectedCategory.title, true)
                                    }
                                )
                            }
                        }
                        HairlineDivider()
                        MediaListContent(
                            items = categoryItems,
                            primaryUri = primaryUri,
                            overlayCounts = overlayCounts,
                            playingUris = playback.playingUris,
                            selectionMode = selectionMode,
                            selectedUris = selectedUris,
                            appState = appState,
                            getStatFor = getStatFor,
                            emptyTitle = "该分类下暂无匹配文件",
                            emptySubtitle = "可尝试清空搜索词或筛选条件。",
                            onMediaClick = { if (selectionMode) toggleSelectUri(it.uri) else onMediaClick(it, categoryItems) },
                            onMediaLongClick = { if (selectionMode) toggleSelectUri(it.uri) else startMultiSelect(it.uri) },
                            onPlayAsAudioPrimary = { onPlayAsAudioPrimary(it, categoryItems) },
                            onAddOverlay = { onAddOverlay(it, categoryItems) },
                            onAddToPlaylistRequest = { playlistPickerUris = listOf(it.uri) },
                            onToggleFavorite = onToggleFavorite,
                            onOpenTagEditor = { tagEditorMedia = it },
                            onToggleExcludeMedia = onToggleExcludeMedia,
                            onHideMedia = { onHideMediaItems(listOf(it.uri)) }
                        )
                    }
                }
            }

            LibraryTab.FOLDERS -> {
                val activeFolder = appState.selectedFolderPath
                if (activeFolder == null) {
                    if (appState.folders.isEmpty()) {
                        MinimalEmptyState(
                            title = "暂无可浏览的文件夹",
                            subtitle = "点击导入手机里的任意音频/视频文件夹。",
                            actionLabel = "导入文件夹",
                            onAction = onImportSafFolder
                        )
                    } else {
                        val folderStats = remember(appState.allMedia, appState.remoteMedia, appState.mediaStats, appState.folderMembers, appState.folders) {
                            statsOverview().folders.associateBy { it.folderPath }
                        }
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp)
                        ) {
                            items(appState.folders, key = { it.path }) { folder ->
                                val st = folderStats[folder.path]
                                val isExcluded = folder.path in appState.excludedRecommendFolders
                                val isFolderSelected = folder.path in selectedFolderPaths
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(if (folderSelectionMode && isFolderSelected) colors.surface else colors.background)
                                        .semantics {
                                            if (folderSelectionMode) {
                                                stateDescription = if (isFolderSelected) "已选中" else "未选中"
                                            }
                                        }
                                        .combinedClickable(
                                            role = if (folderSelectionMode) Role.Checkbox else Role.Button,
                                            onClickLabel = if (folderSelectionMode) {
                                                if (isFolderSelected) "取消选中文件夹 ${folder.name}" else "选中文件夹 ${folder.name}"
                                            } else {
                                                "打开文件夹 ${folder.name}"
                                            },
                                            onLongClickLabel = "多选文件夹 ${folder.name}",
                                            onClick = {
                                                if (folderSelectionMode) toggleSelectFolder(folder.path)
                                                else onOpenFolder(folder.path)
                                            },
                                            onLongClick = {
                                                if (folderSelectionMode) toggleSelectFolder(folder.path)
                                                else startFolderMultiSelect(folder.path)
                                            }
                                        )
                                        .padding(vertical = 10.dp, horizontal = if (folderSelectionMode) 4.dp else 0.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (folderSelectionMode) {
                                        Box(
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(if (isFolderSelected) colors.accent else colors.background)
                                                .then(
                                                    if (!isFolderSelected) Modifier.border(BorderStroke(1.5.dp, colors.divider), RoundedCornerShape(10.dp))
                                                    else Modifier
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (isFolderSelected) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    tint = colors.onAccent,
                                                    modifier = Modifier.size(19.dp)
                                                )
                                            }
                                        }
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(colors.surface),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.Rounded.Folder, null, tint = colors.textSecondary, modifier = Modifier.size(20.dp))
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(folder.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val listenedInfo = if (st != null) " · 已听 ${st.listenedFiles}/${st.totalFiles}" else ""
                                        val exInfo = if (isExcluded) " · 不参与推荐" else ""
                                        Text("${folder.itemCount} 个文件$listenedInfo$exInfo", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    if (!folderSelectionMode) {
                                        MinimalTextControl(
                                            label = if (isExcluded) "恢复推荐" else "不推荐",
                                            textColor = colors.textSecondary,
                                            onClick = { onToggleExcludeFolder(folder.path) }
                                        )
                                    }
                                }
                                HairlineDivider()
                            }
                        }
                    }
                } else {
                    val folderItems = labeledFolderItems
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MinimalIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "返回文件夹列表", onClick = { onOpenFolder(null) })
                            Text(
                                text = appState.folders.firstOrNull { it.path == activeFolder }?.name ?: "文件夹",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (folderItems.isNotEmpty()) {
                                MinimalTextControl(
                                    label = "少听推荐",
                                    emphasized = true,
                                    onClick = {
                                        onTriggerRecommendation(
                                            folderItems,
                                            appState.folders.firstOrNull { it.path == activeFolder }?.name ?: "当前文件夹",
                                            true
                                        )
                                    }
                                )
                            }
                        }
                        HairlineDivider()
                        MediaListContent(
                            items = folderItems,
                            primaryUri = primaryUri,
                            overlayCounts = overlayCounts,
                            playingUris = playback.playingUris,
                            selectionMode = selectionMode,
                            selectedUris = selectedUris,
                            appState = appState,
                            getStatFor = getStatFor,
                            emptyTitle = "该文件夹下暂无匹配文件",
                            emptySubtitle = "可尝试清空搜索词或筛选条件。",
                            onMediaClick = { if (selectionMode) toggleSelectUri(it.uri) else onMediaClick(it, folderItems) },
                            onMediaLongClick = { if (selectionMode) toggleSelectUri(it.uri) else startMultiSelect(it.uri) },
                            onPlayAsAudioPrimary = { onPlayAsAudioPrimary(it, folderItems) },
                            onAddOverlay = { onAddOverlay(it, folderItems) },
                            onAddToPlaylistRequest = { playlistPickerUris = listOf(it.uri) },
                            onToggleFavorite = onToggleFavorite,
                            onOpenTagEditor = { tagEditorMedia = it },
                            onToggleExcludeMedia = onToggleExcludeMedia,
                            onHideMedia = { onHideMediaItems(listOf(it.uri)) }
                        )
                    }
                }
            }

            LibraryTab.PLAYLISTS -> {
                val selectedId = appState.selectedPlaylistId
                val selectedPlaylist = appState.playlists.firstOrNull { it.id == selectedId }
                if (selectedPlaylist == null) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("${appState.playlists.size} 个自建播放列表", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                            MinimalActionChip(label = "+ 新建歌单", selected = true, compact = true, onClick = { showCreatePlaylistDialog = true })
                        }
                        HairlineDivider()
                        if (appState.playlists.isEmpty()) {
                            MinimalEmptyState(
                                title = "还没有自定义歌单",
                                subtitle = "创建歌单后，可将本地或远程音声加入列表方便切换。",
                                actionLabel = "创建第一个歌单",
                                onAction = { showCreatePlaylistDialog = true }
                            )
                        } else {
                            LazyColumn(modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp)) {
                                items(appState.playlists, key = { it.id }) { pl ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpenPlaylist(pl.id) }.padding(vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(colors.surface),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.AutoMirrored.Rounded.QueueMusic, null, tint = colors.textSecondary, modifier = Modifier.size(20.dp))
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(pl.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = colors.textPrimary)
                                            Text("${pl.mediaUris.size} 首曲目", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                                        }
                                        MinimalIconButton(Icons.Rounded.Edit, "重命名歌单 ${pl.name}", onClick = { renamePlaylistId = pl.id })
                                        MinimalIconButton(Icons.Rounded.DeleteOutline, "删除歌单 ${pl.name}", onClick = { onDeletePlaylist(pl.id) })
                                    }
                                    HairlineDivider()
                                }
                            }
                        }
                    }
                } else {
                    val plItems = playlistItems
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            MinimalIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "返回歌单列表", onClick = { onOpenPlaylist(null) })
                            Column(modifier = Modifier.weight(1f)) {
                                Text(selectedPlaylist.name, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                                Text("${plItems.size} 个匹配文件" + (selectedPlaylist.mediaUris.size - resolvedPlaylist.size).coerceAtLeast(0).let { missing ->
                                    if (missing > 0) " · $missing 个文件或来源不可用" else ""
                                }, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                            }
                            if (plItems.isNotEmpty()) {
                                MinimalActionChip(label = "主轨全播", selected = true, compact = true, onClick = { onPlayAsAudioPrimary(plItems.first(), plItems) })
                            }
                        }
                        HairlineDivider()
                        MediaListContent(
                            items = plItems,
                            primaryUri = primaryUri,
                            overlayCounts = overlayCounts,
                            playingUris = playback.playingUris,
                            selectionMode = selectionMode,
                            selectedUris = selectedUris,
                            appState = appState,
                            getStatFor = getStatFor,
                            emptyTitle = "歌单里暂无曲目",
                            emptySubtitle = "在文件右侧更多菜单即可加入此歌单。",
                            onMediaClick = { if (selectionMode) toggleSelectUri(it.uri) else onMediaClick(it, plItems) },
                            onMediaLongClick = { if (selectionMode) toggleSelectUri(it.uri) else startMultiSelect(it.uri) },
                            onPlayAsAudioPrimary = { onPlayAsAudioPrimary(it, plItems) },
                            onAddOverlay = { onAddOverlay(it, plItems) },
                            onAddToPlaylistRequest = { playlistPickerUris = listOf(it.uri) },
                            onToggleFavorite = onToggleFavorite,
                            onOpenTagEditor = { tagEditorMedia = it },
                            onToggleExcludeMedia = onToggleExcludeMedia,
                            onHideMedia = { item -> if (!item.isWebDav) onHideMediaItems(listOf(item.uri)) },
                            onRemoveFromCurrentPlaylist = { onRemoveMediaFromPlaylist(selectedPlaylist.id, it.uri) }
                        )
                    }
                }
            }

            LibraryTab.WEBDAV -> {
                val activeSource = appState.webDavSources.firstOrNull { it.id == appState.activeWebDavSourceId }
                if (activeSource == null) {
                    RemoteSourceListContent(
                        sources = appState.webDavSources,
                        discoveredPeers = appState.discoveredLanPeers,
                        isDiscoveringPeers = appState.isDiscoveringLanPeers,
                        onStartLanDiscovery = onStartLanDiscovery,
                        onStopLanDiscovery = onStopLanDiscovery,
                        onRefreshLanDiscovery = onRefreshLanDiscovery,
                        onOpenSource = onOpenWebDavSource,
                        onMigrateLanPcEndpoint = onMigrateLanPcEndpoint,
                        onOpenLanPair = { showLanPairDialog = true },
                        onConnectDiscoveredPeer = { peer ->
                            lanKeyConnectTarget = LanKeyConnectTarget(
                                peerName = peer.name,
                                baseUrl = peer.baseUrl,
                                rootPath = peer.rootPath,
                                existingSourceId = null,
                                deviceId = peer.deviceId
                            )
                        },
                        onUpdateKey = { updateKeySource = it },
                        onAddCloudSource = { webDavToEdit = null; showWebDavEditor = true },
                        onEditSource = { webDavToEdit = it; showWebDavEditor = true },
                        onDeleteSource = { webDavToDelete = it }
                    )
                } else {
                    RemoteDirectoryBrowserContent(
                        activeSource = activeSource,
                        appState = appState,
                        playback = playback,
                        primaryUri = primaryUri,
                        overlayCounts = overlayCounts,
                        selectionMode = selectionMode,
                        selectedUris = selectedUris,
                        webDavDirectories = webDavDirectories,
                        unfilteredRemoteCount = unfilteredRemote.size,
                        webDavMedia = webDavMedia,
                        allUnfilteredImagesCount = allUnfilteredImagesCount,
                        webDavImages = webDavImages,
                        remoteContentFilter = remoteContentFilter,
                        remoteImageGridMode = remoteImageGridMode,
                        viewingImageIndex = viewingImageIndex,
                        getStatFor = getStatFor,
                        onSelectRemoteFilter = { remoteContentFilter = it },
                        onToggleImageGridMode = { remoteImageGridMode = !remoteImageGridMode },
                        onSetViewingImageIndex = { viewingImageIndex = it },
                        onNavigateWebDavUp = { onNavigateWebDavUp() },
                        onNavigateWebDavAncestor = onNavigateWebDavAncestor,
                        onOpenWebDavDirectory = onOpenWebDavDirectory,
                        onRefreshWebDav = onRefreshWebDav,
                        onUpdateKey = { updateKeySource = activeSource },
                        onEditSource = { webDavToEdit = activeSource; showWebDavEditor = true },
                        onLoadRemoteImage = onLoadRemoteImage,
                        remoteImageErrorHint = remoteImageErrorHint,
                        onMediaClick = { item -> if (selectionMode) toggleSelectUri(item.uri) else onMediaClick(item, webDavMedia) },
                        onMediaLongClick = { item -> if (selectionMode) toggleSelectUri(item.uri) else startMultiSelect(item.uri) },
                        onPlayAsAudioPrimary = { item -> onPlayAsAudioPrimary(item, webDavMedia) },
                        onAddOverlay = { item -> onAddOverlay(item, webDavMedia) },
                        onAddToPlaylist = { item -> playlistPickerUris = listOf(item.uri) },
                        onToggleFavorite = onToggleFavorite,
                        onOpenTagEditor = { item -> tagEditorMedia = item },
                        onToggleExclude = onToggleExcludeMedia
                    )
                }
            }
        }
        }

        if (folderSelectionMode && selectedFolders.isNotEmpty()) {
            val targetFolderPaths = remember(selectedFolders) { selectedFolders.map { it.path } }
            val allFoldersExcluded = remember(targetFolderPaths, appState.excludedRecommendFolders) {
                targetFolderPaths.all { it in appState.excludedRecommendFolders }
            }
            val largeFont = LocalDensity.current.fontScale >= 1.4f
            fun handleFolderBatchOverlay() {
                val folderMedia = appState.folderItems(targetFolderPaths)
                if (folderMedia.isEmpty()) {
                    onAddFoldersAsOverlay(targetFolderPaths)
                    selectedFolderPaths = emptySet()
                    return
                }
                val decision = planOverlayBatch(folderMedia, playback.overlayTrackCount, MAX_OVERLAY_TRACKS)
                if (decision.requiresWarning) {
                    overlayCapacityWarning = decision to true
                } else {
                    onAddOverlaysBatch(decision.accepted)
                    selectedFolderPaths = emptySet()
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
                val slotModifier = if (largeFont) Modifier.widthIn(min = 76.dp) else Modifier.weight(1f)
                BatchBarAction(
                    icon = Icons.Rounded.VisibilityOff,
                    label = "隐藏",
                    accessibilityLabel = "从列表隐藏所选文件夹",
                    modifier = slotModifier,
                    onClick = {
                        onHideFolders(targetFolderPaths)
                        selectedFolderPaths = emptySet()
                    }
                )
                BatchBarAction(
                    icon = Icons.Rounded.PlayArrow,
                    label = "播队列",
                    accessibilityLabel = "合并所选文件夹队列播放",
                    modifier = slotModifier,
                    onClick = {
                        onPlayFoldersAsQueue(targetFolderPaths)
                        selectedFolderPaths = emptySet()
                    }
                )
                BatchBarAction(
                    icon = Icons.Rounded.LibraryAdd,
                    label = "叠音",
                    accessibilityLabel = "将所选文件夹批量加入混音叠音",
                    modifier = slotModifier,
                    onClick = ::handleFolderBatchOverlay
                )
                Box(modifier = slotModifier, contentAlignment = Alignment.Center) {
                    BatchBarAction(
                        icon = Icons.Rounded.MoreVert,
                        label = "更多",
                        accessibilityLabel = "更多文件夹批量操作",
                        modifier = if (largeFont) Modifier.widthIn(min = 76.dp) else Modifier.fillMaxWidth(),
                        onClick = { folderBatchMoreExpanded = true }
                    )
                    DropdownMenu(
                        expanded = folderBatchMoreExpanded,
                        onDismissRequest = { folderBatchMoreExpanded = false },
                        containerColor = colors.background
                    ) {
                        DropdownMenuItem(
                            text = { Text("加入歌单（${selectedFolders.size} 个文件夹）", color = colors.textPrimary) },
                            onClick = {
                                folderBatchMoreExpanded = false
                                playlistPickerFolderPaths = targetFolderPaths
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (allFoldersExcluded) "恢复参与推荐（${selectedFolders.size}）"
                                    else "排除在推荐外（${selectedFolders.size}）",
                                    color = colors.textPrimary
                                )
                            },
                            onClick = {
                                folderBatchMoreExpanded = false
                                onSetExcludeFoldersBatch(targetFolderPaths, !allFoldersExcluded)
                                selectedFolderPaths = emptySet()
                            }
                        )
                    }
                }
            }
        } else if (selectionMode && selectedItems.isNotEmpty()) {
            val selectedCanonicals = remember(selectedItems, appState.aliases) {
                selectedItems.map { appState.aliases[it.uri] ?: it.uri }
            }
            val allFavorited = selectedCanonicals.all { it in appState.favoriteUris }
            val allExcluded = selectedCanonicals.all { it in appState.excludedRecommendUris }
            val batchUris = remember(selectedItems) { selectedItems.map { it.uri } }
            val activePlaylist = if (appState.libraryTab == LibraryTab.PLAYLISTS) selectedPlaylist else null
            val largeFont = LocalDensity.current.fontScale >= 1.4f
            fun handleMediaBatchOverlay() {
                if (selectedItems.isEmpty()) {
                    selectedUris = emptySet()
                    return
                }
                val decision = planOverlayBatch(selectedItems, playback.overlayTrackCount, MAX_OVERLAY_TRACKS)
                if (decision.requiresWarning) {
                    overlayCapacityWarning = decision to false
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
                val slotModifier = if (largeFont) Modifier.widthIn(min = 76.dp) else Modifier.weight(1f)
                BatchBarAction(
                    icon = Icons.Rounded.PlayArrow,
                    label = "播队列",
                    accessibilityLabel = "队列播放所选文件",
                    modifier = slotModifier,
                    onClick = {
                        onPlayAsAudioPrimary(selectedItems.first(), selectedItems)
                        selectedUris = emptySet()
                    }
                )
                BatchBarAction(
                    icon = Icons.Rounded.LibraryAdd,
                    label = "叠音",
                    accessibilityLabel = "同步混播所选文件",
                    modifier = slotModifier,
                    onClick = ::handleMediaBatchOverlay
                )
                BatchBarAction(
                    icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                    label = "歌单",
                    accessibilityLabel = "将所选文件加入歌单",
                    modifier = slotModifier,
                    onClick = { playlistPickerUris = batchUris }
                )
                Box(modifier = slotModifier, contentAlignment = Alignment.Center) {
                    BatchBarAction(
                        icon = Icons.Rounded.MoreVert,
                        label = "更多",
                        accessibilityLabel = "更多批量操作",
                        modifier = if (largeFont) Modifier.widthIn(min = 76.dp) else Modifier.fillMaxWidth(),
                        onClick = { batchMoreMenuExpanded = true }
                    )
                    DropdownMenu(
                        expanded = batchMoreMenuExpanded,
                        onDismissRequest = { batchMoreMenuExpanded = false },
                        containerColor = colors.background
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (allFavorited) "批量取消收藏（${selectedItems.size}）" else "批量加入收藏（${selectedItems.size}）",
                                    color = colors.textPrimary
                                )
                            },
                            onClick = {
                                batchMoreMenuExpanded = false
                                onSetFavoritesBatch(batchUris, !allFavorited)
                                selectedUris = emptySet()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("批量添加标签（${selectedItems.size}）", color = colors.textPrimary) },
                            onClick = {
                                batchMoreMenuExpanded = false
                                batchTagUris = batchUris
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (allExcluded) "批量恢复参与推荐（${selectedItems.size}）" else "批量排除在推荐外（${selectedItems.size}）",
                                    color = colors.textPrimary
                                )
                            },
                            onClick = {
                                batchMoreMenuExpanded = false
                                onSetExcludeMediaBatch(batchUris, !allExcluded)
                                selectedUris = emptySet()
                            }
                        )
                        if (appState.libraryTab != LibraryTab.WEBDAV) {
                            val localBatchUris = selectedItems.filterNot { it.isWebDav }.map { it.uri }
                            if (localBatchUris.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = { Text("从列表隐藏（${localBatchUris.size}）", color = colors.textPrimary) },
                                    onClick = {
                                        batchMoreMenuExpanded = false
                                        onHideMediaItems(localBatchUris)
                                        selectedUris = emptySet()
                                    }
                                )
                            }
                        }
                        if (activePlaylist != null) {
                            DropdownMenuItem(
                                text = { Text("从当前歌单移出（${selectedItems.size}）", color = colors.boostWarning) },
                                onClick = {
                                    batchMoreMenuExpanded = false
                                    onRemoveMediaBatchFromPlaylist(activePlaylist.id, batchUris)
                                    selectedUris = emptySet()
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    // Under-listened Random Recommendation Card Dialog
    appState.activeRecommendation?.let { rec ->
        val st = getStatFor(rec.item.uri)
        val playHint = if (st == null || st.playCount == 0) "从未听过" else "仅听过 ${st.playCount} 次 · 累计 ${formatDurationMs(st.totalListenMs)}"
        AlertDialog(
            onDismissRequest = onDismissRecommendation,
            containerColor = colors.background,
            title = { Text("为你推荐 · ${rec.scopeLabel}", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(rec.item.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = colors.textPrimary)
                    Text(
                        text = listOfNotNull(
                            rec.item.formatLabel.takeIf { it.isNotBlank() },
                            rec.item.folderName.takeIf { it.isNotBlank() },
                            rec.item.durationMs.takeIf { it > 0L }?.let(::formatDurationMs),
                            playHint
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                    (playbackError ?: appState.recommendationStatus)?.let {
                        Text(it, color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        MinimalActionChip(
                            label = if (rec.item.kind == MediaKind.VIDEO) "播放视频" else "主轨播放",
                            selected = true,
                            compact = true,
                            onClick = {
                                onPlayRecommendation(false)
                            }
                        )
                        MinimalActionChip(
                            label = "+ 叠加播放",
                            compact = true,
                            onClick = {
                                onPlayRecommendation(true)
                            }
                        )
                        MinimalActionChip(
                            label = "换一首",
                            compact = true,
                            onClick = onRerollRecommendation
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismissRecommendation) {
                    Text("关闭", color = colors.textSecondary)
                }
            }
        )
    }

    if (showStatsDialog) {
        val overview = remember(appState.allMedia, appState.remoteMedia, appState.mediaStats, appState.folderMembers, appState.folders) {
            statsOverview()
        }
        var statsTab by remember { mutableStateOf(0) }
        AlertDialog(
            onDismissRequest = { showStatsDialog = false },
            containerColor = colors.background,
            title = { Text("收听统计概览") },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Text("范围：当前可访问的本地文件和已收录的远程文件")
                        Text("${overview.totalFiles} 个文件 · ${overview.listenedFiles} 个曾计次")
                        Text("累计收听 ${formatDurationMs(overview.totalListenMs)} · 有效播放 ${overview.totalPlays} 次")
                        Text("有声音输出时累计收听时长。每次播放累计可听满 30 秒后计一次。")
                        FlowRow(Modifier.selectableGroup()) {
                            MinimalActionChip("单文件", selected = statsTab == 0, selectionRole = Role.Tab, onClick = { statsTab = 0 })
                            MinimalActionChip("文件夹", selected = statsTab == 1, selectionRole = Role.Tab, onClick = { statsTab = 1 })
                        }
                        HairlineDivider()
                    }
                    if (statsTab == 0) {
                        item { Text("按收听时长排名 · 前 15 个") }
                        if (overview.topMedia.isEmpty()) item { Text("暂无收听记录。") }
                        items(overview.topMedia.take(15), key = { it.uri }) { media ->
                            val stat = getStatFor(media.uri)
                            Text(media.title, fontWeight = FontWeight.Medium)
                            Text("有效播放 ${stat?.playCount ?: 0} 次 · ${formatDurationMs(stat?.totalListenMs ?: 0L)}")
                            HairlineDivider()
                        }
                    } else {
                        if (overview.folders.isEmpty()) item { Text("暂无可统计的文件夹。") }
                        items(overview.folders, key = { it.folderPath }) { folder ->
                            Text(folder.folderName, fontWeight = FontWeight.Medium)
                            Text("已计次文件 ${folder.listenedFiles}/${folder.totalFiles} · ${folder.totalPlays} 次 · ${formatDurationMs(folder.totalListenMs)}")
                            HairlineDivider()
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showStatsDialog = false }) { Text("关闭") } }
        )
    }

    if (showWebDavEditor) {
        WebDavSourceDialog(webDavToEdit, webDavCredentialNeedsEntry, onSaveWebDavSource, onTestWebDavSource) {
            showWebDavEditor = false
            webDavToEdit = null
        }
    }
    if (showLanPairDialog) {
        LanPairDialog(
            onConnect = onConnectLanPc,
            onDismiss = { showLanPairDialog = false }
        )
    }
    lanKeyConnectTarget?.let { target ->
        LanKeyConnectDialog(
            peerName = target.peerName,
            baseUrl = target.baseUrl,
            rootPath = target.rootPath,
            existingSourceId = target.existingSourceId,
            deviceId = target.deviceId,
            onConnect = onConnectLanPc,
            onDismiss = { lanKeyConnectTarget = null }
        )
    }
    updateKeySource?.let { source ->
        UpdateKeyDialog(
            source = source,
            onUpdatePassword = onUpdateWebDavPassword,
            onDismiss = { updateKeySource = null }
        )
    }
    webDavToDelete?.let { source ->
        AlertDialog(
            onDismissRequest = { webDavToDelete = null },
            containerColor = colors.background,
            title = { Text(if (source.isLanPc) "删除局域网电脑？" else "删除服务器？") },
            text = { Text("将移除「${source.name}」及其保存的凭据。引用此来源的曲目将不可用。") },
            confirmButton = { TextButton(onClick = { webDavToDelete = null; onDeleteWebDavSource(source.id) }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { webDavToDelete = null }) { Text("取消") } }
        )
    }

    val liveMediaUris = remember(appState.allMedia, appState.remoteMedia) {
        appState.allMedia.mapTo(hashSetOf()) { it.uri }.apply { addAll(appState.remoteMedia.keys) }
    }
    LaunchedEffect(liveMediaUris) {
        if (tagEditorMedia?.uri?.let { it !in liveMediaUris } == true) tagEditorMedia = null
        playlistPickerUris?.let { uris ->
            val kept = uris.filter { it in liveMediaUris }
            if (kept.isEmpty()) playlistPickerUris = null else if (kept.size != uris.size) playlistPickerUris = kept
        }
        batchTagUris?.let { uris ->
            val kept = uris.filter { it in liveMediaUris }
            if (kept.isEmpty()) batchTagUris = null else if (kept.size != uris.size) batchTagUris = kept
        }
    }
    tagEditorMedia?.takeIf { it.uri in liveMediaUris }?.let { media ->
        val canonical = appState.aliases[media.uri] ?: media.uri
        val currentTags = appState.tagsByUri[canonical].orEmpty()
        var newTag by remember(media.uri) { mutableStateOf("") }
        var renameTag by remember(media.uri) { mutableStateOf<String?>(null) }

        AlertDialog(
            modifier = Modifier.imePadding(),
            onDismissRequest = { tagEditorMedia = null },
            containerColor = colors.background,
            title = { Text("标签管理 · ${media.title}", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = newTag,
                            onValueChange = { newTag = it },
                            placeholder = { Text("如：声优名 / 耳语 / 助眠") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        MinimalActionChip(
                            label = if (renameTag == null) "添加" else "重命名",
                            selected = true,
                            compact = true,
                            onClick = {
                                if (newTag.isNotBlank()) {
                                    val old = renameTag
                                    if (old == null) onAddTag(media.uri, newTag) else onRenameTag(old, newTag)
                                    renameTag = null
                                    newTag = ""
                                }
                            }
                        )
                    }
                    if (currentTags.isNotEmpty()) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            currentTags.forEach { tag ->
                                MinimalTextControl("#$tag", accessibilityLabel = "重命名标签 $tag", onClick = {
                                    renameTag = tag
                                    newTag = tag
                                })
                                MinimalIconButton(Icons.Rounded.Close, "从当前文件移除标签 $tag", onClick = {
                                    if (renameTag == tag) { renameTag = null; newTag = "" }
                                    onRemoveTag(media.uri, tag)
                                })
                            }
                        }
                    } else {
                        Text("暂无标签，添加后可在曲库顶部一键按标签筛选。", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { tagEditorMedia = null }) {
                    Text("完成", color = colors.textPrimary)
                }
            }
        )
    }

    batchTagUris?.let { targetUris ->
        var tagInput by remember(targetUris) { mutableStateOf("") }
        AlertDialog(
            modifier = Modifier.imePadding(),
            onDismissRequest = { batchTagUris = null },
            containerColor = colors.background,
            title = { Text("批量添加标签（${targetUris.size} 项）", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = tagInput,
                        onValueChange = { tagInput = it },
                        placeholder = { Text("输入新标签，如：声优名 / 耳语 / 助眠") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (allTags.isNotEmpty()) {
                        Text("或点击已有标签快速添加", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            allTags.forEach { existing ->
                                MinimalActionChip(
                                    label = "#$existing",
                                    compact = true,
                                    onClick = {
                                        onAddTagBatch(targetUris, existing)
                                        batchTagUris = null
                                        selectedUris = emptySet()
                                    }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = tagInput.isNotBlank(),
                    onClick = {
                        onAddTagBatch(targetUris, tagInput)
                        batchTagUris = null
                        selectedUris = emptySet()
                    }
                ) {
                    Text("确定添加", color = colors.textPrimary)
                }
            },
            dismissButton = {
                TextButton(onClick = { batchTagUris = null }) {
                    Text("取消", color = colors.textSecondary)
                }
            }
        )
    }

    val playlistToRename = appState.playlists.firstOrNull { it.id == renamePlaylistId }
    if (playlistToRename != null) {
        PlaylistNameDialog(
            originalName = playlistToRename.name,
            onDismiss = { renamePlaylistId = null },
            onSave = { name -> onRenamePlaylist(playlistToRename.id, name) }
        )
    }

    if (showCreatePlaylistDialog) {
        PlaylistNameDialog(
            onDismiss = {
                showCreatePlaylistDialog = false
                pendingPlaylistMediaUris = emptyList()
                pendingPlaylistFolderPaths = emptyList()
            },
            onSave = { name ->
                val err = if (pendingPlaylistFolderPaths.isNotEmpty()) {
                    onCreatePlaylistWithFolders(name, pendingPlaylistFolderPaths)
                } else {
                    onCreatePlaylist(name, pendingPlaylistMediaUris)
                }
                if (err == null) {
                    selectedUris = emptySet()
                    selectedFolderPaths = emptySet()
                    pendingPlaylistMediaUris = emptyList()
                    pendingPlaylistFolderPaths = emptyList()
                }
                err
            }
        )
    }

    playlistPickerFolderPaths?.takeIf { it.isNotEmpty() }?.let { targetFolders ->
        AlertDialog(
            onDismissRequest = { playlistPickerFolderPaths = null },
            containerColor = colors.background,
            title = {
                Text(
                    "添加到歌单（已选 ${targetFolders.size} 个文件夹）",
                    color = colors.textPrimary
                )
            },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (appState.playlists.isEmpty()) item {
                        Text("暂无歌单，请先创建一个新歌单。", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                    } else items(appState.playlists, key = { it.id }) { pl ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .sizeIn(minHeight = 48.dp)
                                .clickable(role = Role.Button) {
                                    onAddFoldersToPlaylist(pl.id, targetFolders)
                                    playlistPickerFolderPaths = null
                                    selectedFolderPaths = emptySet()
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
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingPlaylistFolderPaths = targetFolders
                    pendingPlaylistMediaUris = emptyList()
                    playlistPickerFolderPaths = null
                    showCreatePlaylistDialog = true
                }) {
                    Text("新建歌单", color = colors.textPrimary)
                }
            },
            dismissButton = {
                TextButton(onClick = { playlistPickerFolderPaths = null }) {
                    Text("关闭", color = colors.textSecondary)
                }
            }
        )
    }

    playlistPickerUris?.takeIf { it.isNotEmpty() }?.let { targetUris ->
        AlertDialog(
            onDismissRequest = { playlistPickerUris = null },
            containerColor = colors.background,
            title = {
                Text(
                    if (targetUris.size > 1) "添加到歌单（已选 ${targetUris.size} 项）" else "添加到歌单",
                    color = colors.textPrimary
                )
            },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (appState.playlists.isEmpty()) item {
                        Text("暂无歌单，请先创建一个新歌单。", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                    } else items(appState.playlists, key = { it.id }) { pl ->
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
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingPlaylistMediaUris = targetUris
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

    overlayCapacityWarning?.let { (decision, fromFolders) ->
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
                        "混音台最多并行 $MAX_OVERLAY_TRACKS 条叠音轨，当前仅剩 ${decision.remainingSlots} 个空位（所选待加入 ${decision.candidates.size} 项）。是否仅将前 ${decision.remainingSlots} 项加入混音台？"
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
                        if (fromFolders) selectedFolderPaths = emptySet() else selectedUris = emptySet()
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
}

internal data class WebDavFormDraft(
    val baseUrl: String,
    val username: String,
    val password: String,
    val allowInsecureHttp: Boolean,
    val boundOrigin: String?
)

internal fun normalizeWebDavOrigin(rawUrl: String): String? =
    runCatching {
        val uri = java.net.URI(rawUrl.trim())
        val scheme = uri.scheme?.lowercase(Locale.ROOT)?.takeIf { it == "http" || it == "https" } ?: return null
        val host = uri.host?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        val port = if (uri.port != -1) uri.port else if (scheme == "https") 443 else 80
        "$scheme://$host:$port"
    }.getOrNull()

internal fun onWebDavBaseUrlChanged(draft: WebDavFormDraft, newUrl: String): WebDavFormDraft {
    val nextOrigin = normalizeWebDavOrigin(newUrl)
    val originChanged = nextOrigin != null && draft.boundOrigin != null && nextOrigin != draft.boundOrigin
    return draft.copy(
        baseUrl = newUrl,
        password = if (originChanged) "" else draft.password,
        allowInsecureHttp = if (originChanged) false else draft.allowInsecureHttp,
        boundOrigin = nextOrigin ?: draft.boundOrigin
    )
}

@Composable
private fun WebDavSourceDialog(
    original: WebDavSource?,
    credentialNeedsEntry: suspend (WebDavSource) -> Boolean,
    onSave: suspend (WebDavSource) -> String?,
    onTest: suspend (WebDavSource) -> String,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val draftId = remember(original?.id) { original?.id ?: java.util.UUID.randomUUID().toString() }
    var name by remember { mutableStateOf(original?.name.orEmpty()) }
    var baseUrl by remember { mutableStateOf(original?.baseUrl ?: "https://") }
    var username by remember { mutableStateOf(original?.username.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var rootPath by remember { mutableStateOf(original?.rootPath ?: "/") }
    var allowInsecure by remember { mutableStateOf(original?.allowInsecureHttp == true) }
    var boundOrigin by remember { mutableStateOf(original?.baseUrl?.let(::normalizeWebDavOrigin)) }
    var missingPassword by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var addressError by remember { mutableStateOf<String?>(null) }
    var pathError by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val usesHttp = baseUrl.trim().startsWith("http://", ignoreCase = true)

    LaunchedEffect(original) { missingPassword = original?.let { credentialNeedsEntry(it) } == true }

    fun validate(): WebDavSource? {
        val address = baseUrl.trim().trimEnd('/')
        val root = rootPath.trim().ifBlank { "/" }
        val draft = WebDavSource(draftId, name.trim().ifBlank { "WebDAV" }, address,
            username.trim(), password, root,
            allowInsecureHttp = usesHttp && allowInsecure, credentialRef = original?.credentialRef,
            isLanPc = original?.isLanPc == true,
            deviceId = original?.takeIf { it.baseUrl == address && it.rootPath == root }?.deviceId)
        addressError = if (usesHttp && !allowInsecure) "请明确允许 HTTP 后再继续"
            else runCatching { WebDavClient.validateSource(draft.copy(rootPath = "/")) }.exceptionOrNull()
                ?.let { "请输入有效的 WebDAV 地址（协议、主机、端口与路径）" }
        pathError = if (addressError == null) runCatching { WebDavClient.validateSource(draft) }.exceptionOrNull()
            ?.let { "请输入服务器根目录内的子目录路径" } else null
        message = null
        if (draft.password.isEmpty() && original?.credentialRef != null &&
            (missingPassword || draft.baseUrl != original.baseUrl || draft.username != original.username ||
                draft.rootPath != original.rootPath)
        ) message = "请重新输入 WebDAV 密码"
        return draft.takeIf { addressError == null && pathError == null && message == null }
    }

    fun submit(save: Boolean) {
        val draft = validate() ?: return
        boundOrigin = normalizeWebDavOrigin(draft.baseUrl) ?: boundOrigin
        busy = true
        scope.launch {
            try {
                if (save) {
                    message = onSave(draft)
                    if (message == null) { password = ""; onDismiss() }
                } else message = onTest(draft)
            } finally { busy = false }
        }
    }

    AlertDialog(
        modifier = Modifier.imePadding(),
        onDismissRequest = { if (!busy) { password = ""; onDismiss() } },
        title = { Text(if (original == null) "添加 WebDAV 服务器" else "编辑 WebDAV 服务器") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("名称") }, singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(baseUrl, { newUrl ->
                    val next = onWebDavBaseUrlChanged(
                        WebDavFormDraft(baseUrl, username, password, allowInsecure, boundOrigin),
                        newUrl
                    )
                    baseUrl = next.baseUrl
                    password = next.password
                    allowInsecure = next.allowInsecureHttp
                    boundOrigin = next.boundOrigin
                    addressError = null
                    message = null
                }, label = { Text("WebDAV 地址") },
                    isError = addressError != null, supportingText = addressError?.let { error -> { Text(error) } },
                    singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                if (usesHttp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(allowInsecure, {
                            allowInsecure = it
                            if (it) boundOrigin = normalizeWebDavOrigin(baseUrl) ?: boundOrigin
                            addressError = null
                        }, enabled = !busy)
                        Text("允许此服务器使用 HTTP")
                    }
                    Text("HTTP 会以明文传输账号、密码和文件。仅在信任的局域网启用。")
                }
                OutlinedTextField(username, { newUser ->
                    if (newUser.trim() != username.trim() && username.isNotBlank() && password.isNotEmpty()) {
                        password = ""
                    }
                    username = newUser
                }, label = { Text("账号（可选）") }, singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                SecureInput(password, {
                    password = it
                    if (it.isNotEmpty() && boundOrigin == null) boundOrigin = normalizeWebDavOrigin(baseUrl)
                    message = null
                }, when {
                    missingPassword -> "重新输入密码"
                    original?.credentialRef != null -> "密码（留空保留）"
                    else -> "密码（可选）"
                }, enabled = !busy)
                OutlinedTextField(rootPath, { rootPath = it; pathError = null }, label = { Text("子目录路径") },
                    isError = pathError != null, supportingText = pathError?.let { error -> { Text(error) } },
                    singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                if (busy) Text("正在处理…")
                message?.let { Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                TextButton(enabled = !busy, onClick = { submit(false) }) { Text("测试连接") }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = { submit(true) }) { Text("保存并连接") } },
        dismissButton = { TextButton(enabled = !busy, onClick = { password = ""; onDismiss() }) { Text("取消") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RemoteSourceListContent(
    sources: List<WebDavSource>,
    discoveredPeers: List<LanDiscoveredPeer>,
    isDiscoveringPeers: Boolean,
    onStartLanDiscovery: () -> Unit,
    onStopLanDiscovery: () -> Unit,
    onRefreshLanDiscovery: () -> Unit,
    onOpenSource: (String) -> Unit,
    onOpenLanPair: () -> Unit,
    onConnectDiscoveredPeer: (LanDiscoveredPeer) -> Unit,
    onMigrateLanPcEndpoint: suspend (WebDavSource, LanDiscoveredPeer) -> String?,
    onUpdateKey: (WebDavSource) -> Unit,
    onAddCloudSource: () -> Unit,
    onEditSource: (WebDavSource) -> Unit,
    onDeleteSource: (WebDavSource) -> Unit
) {
    val colors = AnMusicColors.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val partitionedSources = remember(sources) { partitionRemoteSources(sources) }
    val hasSavedLanPcs = partitionedSources.lanPcs.isNotEmpty()
    val scan = remember { LanScanState() }
    var pendingChange by remember { mutableStateOf<LanEndpointChange?>(null) }

    val latestStartDiscovery by rememberUpdatedState(onStartLanDiscovery)
    val latestStopDiscovery by rememberUpdatedState(onStopLanDiscovery)
    val latestHasSavedLanPcs by rememberUpdatedState(hasSavedLanPcs)

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    if (shouldAutoStartLanDiscovery(latestHasSavedLanPcs, scan.userRequestedScan)) {
                        latestStartDiscovery()
                        scan.started = true
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    latestStopDiscovery()
                    scan.stop()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            latestStopDiscovery()
            scan.stop()
        }
    }

    LaunchedEffect(hasSavedLanPcs) {
        if (!hasSavedLanPcs && !scan.started &&
            lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) {
            latestStartDiscovery()
            scan.started = true
        }
    }

    fun triggerManualScan() {
        scan.userRequestedScan = true
        if (scan.started) {
            onRefreshLanDiscovery()
        } else {
            onStartLanDiscovery()
            scan.started = true
        }
    }

    pendingChange?.let { change ->
        LanEndpointChangeDialog(change, onMigrateLanPcEndpoint) { pendingChange = null }
    }

    val showDiscoverySection = shouldAutoStartLanDiscovery(hasSavedLanPcs, scan.userRequestedScan)
    val largeFont = LocalDensity.current.fontScale >= 1.35f

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
    ) {
        // Section 1: 局域网电脑
        item(key = "lan_section_header") {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "局域网电脑",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { heading() }
                    )
                    if (!largeFont) {
                        MinimalActionChip(
                            label = "扫描局域网",
                            compact = true,
                            accessibilityLabel = "扫描同一 Wi-Fi 下的局域网电脑",
                            onClick = ::triggerManualScan
                        )
                        MinimalActionChip(
                            label = "+ 配对连接",
                            selected = true,
                            compact = true,
                            onClick = onOpenLanPair
                        )
                    }
                }
                if (largeFont) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MinimalActionChip(
                            label = "扫描局域网",
                            compact = true,
                            accessibilityLabel = "扫描同一 Wi-Fi 下的局域网电脑",
                            onClick = ::triggerManualScan
                        )
                        MinimalActionChip(
                            label = "+ 配对连接",
                            selected = true,
                            compact = true,
                            onClick = onOpenLanPair
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
            }
        }

        // Saved LAN PCs ALWAYS displayed first for immediate one-tap access without waiting for scan
        if (hasSavedLanPcs) {
            item(key = "lan_saved_subheader") {
                Text(
                    text = "已保存的电脑",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    modifier = Modifier
                        .padding(top = 4.dp, bottom = 2.dp)
                        .semantics { heading() }
                )
            }
            items(partitionedSources.lanPcs, key = { "lan_saved:${it.id}" }) { src ->
                val isOnline = showDiscoverySection && isLanSourceOnline(src, discoveredPeers)
                val change = if (isOnline) discoveredPeers.firstNotNullOfOrNull { lanEndpointChange(src, it) } else null
                val conflict = if (change == null) lanEndpointConflict(src, discoveredPeers) else null
                val endpointConflict = change == null && (src.endpointSuperseded || conflict != null)
                SavedLanPcRow(
                    source = src,
                    isOnline = isOnline,
                    addressChanged = change != null,
                    endpointConflict = endpointConflict,
                    onOpen = { if (change != null) pendingChange = change else onOpenSource(src.id) },
                    onUpdateKey = { onUpdateKey(src) },
                    onEdit = { onEditSource(src) },
                    onDelete = { onDeleteSource(src) }
                )
                HairlineDivider()
            }
        }

        // Discovery progress & discovered peers shown ONLY when zero saved PCs or after explicit user scan
        if (showDiscoverySection) {
            if (isDiscoveringPeers) {
                item(key = "lan_discovering_indicator") {
                    Column(modifier = Modifier.fillMaxWidth().padding(top = if (hasSavedLanPcs) 10.dp else 2.dp)) {
                        Text(
                            text = "正在扫描同一 Wi-Fi 下的电脑…",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(bottom = 6.dp)
                        )
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.dp),
                            color = colors.accent,
                            trackColor = colors.divider
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                }
            }

            if (discoveredPeers.isNotEmpty()) {
                if (hasSavedLanPcs) {
                    item(key = "lan_discovered_subheader") {
                        Text(
                            text = "扫描发现的电脑",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                            modifier = Modifier
                                .padding(top = 10.dp, bottom = 2.dp)
                                .semantics { heading() }
                        )
                    }
                }
                items(discoveredPeers, key = { "lan_peer:${it.addressKey}" }) { peer ->
                    val savedMatch = findMatchingLanSource(peer, partitionedSources.lanPcs)
                    val change = savedMatch?.let { lanEndpointChange(it, peer) }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .sizeIn(minHeight = 56.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(
                                role = Role.Button,
                                onClickLabel = when {
                                    change != null -> "确认更新电脑地址"
                                    savedMatch != null -> "打开局域网电脑 ${peer.name}"
                                    else -> "连接局域网电脑 ${peer.name}"
                                }
                            ) {
                                when {
                                    change != null -> pendingChange = change
                                    savedMatch != null -> onOpenSource(savedMatch.id)
                                    else -> onConnectDiscoveredPeer(peer)
                                }
                            }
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
                                imageVector = Icons.Rounded.Computer,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = peer.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${peer.host}:${peer.port}",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = when {
                                change != null -> "地址已变更"
                                savedMatch != null -> "已保存"
                                else -> "连接"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (savedMatch != null) FontWeight.Normal else FontWeight.SemiBold,
                            color = if (savedMatch != null) colors.textSecondary else colors.accent,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp)
                        )
                    }
                    HairlineDivider()
                }
            } else if (!isDiscoveringPeers) {
                item(key = "lan_empty_hint") {
                    Text(
                        text = if (hasSavedLanPcs) {
                            "未发现新的局域网电脑，请确认电脑已启动共享且在同一 Wi-Fi 下，或使用「+ 配对连接」。"
                        } else {
                            "同一 Wi-Fi 下在电脑运行 anmusic-share.exe 将自动显示，或点「+ 配对连接」粘贴配对码。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = if (hasSavedLanPcs) 8.dp else 0.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.surface)
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }
            }
        }

        // Section 2: WebDAV 网盘
        item(key = "cloud_section_divider") {
            Spacer(modifier = Modifier.height(16.dp))
            HairlineDivider()
            Spacer(modifier = Modifier.height(12.dp))
        }

        item(key = "cloud_section_header") {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "WebDAV 网盘",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() }
                        )
                        Text(
                            text = "配合 OpenList / AList、个人网盘或 NAS 浏览与流播",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (!largeFont) {
                        Spacer(modifier = Modifier.width(8.dp))
                        MinimalActionChip(
                            label = "+ 添加",
                            selected = true,
                            compact = true,
                            onClick = onAddCloudSource
                        )
                    }
                }
                if (largeFont) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MinimalActionChip(
                            label = "+ 添加",
                            selected = true,
                            compact = true,
                            onClick = onAddCloudSource
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
        }

        if (partitionedSources.cloudDrives.isEmpty()) {
            item(key = "cloud_empty") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(colors.surface)
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "尚未配置 WebDAV 网盘",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = colors.textPrimary
                    )
                    Text(
                        text = "填入 OpenList / AList 或个人 NAS 的 WebDAV 地址（如 https://nas.example/dav），即可在线多轨流播与浏览图片。",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                    MinimalActionChip(
                        label = "添加 WebDAV 服务器",
                        selected = true,
                        compact = true,
                        onClick = onAddCloudSource
                    )
                }
            }
        } else {
            items(partitionedSources.cloudDrives, key = { "cloud:${it.id}" }) { src ->
                CloudWebDavRow(
                    source = src,
                    compactMenu = largeFont,
                    onOpen = { onOpenSource(src.id) },
                    onUpdatePassword = { onUpdateKey(src) },
                    onEdit = { onEditSource(src) },
                    onDelete = { onDeleteSource(src) }
                )
                HairlineDivider()
            }
        }

        item(key = "remote_bottom_spacer") {
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RemoteDirectoryBrowserContent(
    activeSource: WebDavSource,
    appState: AppUiState,
    playback: LibraryPlayback,
    primaryUri: String?,
    overlayCounts: Map<String, Int>,
    selectionMode: Boolean,
    selectedUris: Set<String>,
    webDavDirectories: List<WebDavEntry>,
    unfilteredRemoteCount: Int,
    webDavMedia: List<LocalMediaItem>,
    allUnfilteredImagesCount: Int,
    webDavImages: List<WebDavEntry>,
    remoteContentFilter: RemoteContentFilter,
    remoteImageGridMode: Boolean,
    viewingImageIndex: Int?,
    getStatFor: (String) -> MediaStat?,
    onSelectRemoteFilter: (RemoteContentFilter) -> Unit,
    onToggleImageGridMode: () -> Unit,
    onSetViewingImageIndex: (Int?) -> Unit,
    onNavigateWebDavUp: () -> Unit,
    onNavigateWebDavAncestor: (Int) -> Unit,
    onOpenWebDavDirectory: (String) -> Unit,
    onRefreshWebDav: () -> Unit,
    onUpdateKey: () -> Unit,
    onEditSource: () -> Unit,
    onLoadRemoteImage: suspend (String, String, Int) -> Bitmap?,
    remoteImageErrorHint: (String) -> String? = { null },
    onMediaClick: (LocalMediaItem) -> Unit,
    onMediaLongClick: (LocalMediaItem) -> Unit,
    onPlayAsAudioPrimary: (LocalMediaItem) -> Unit,
    onAddOverlay: (LocalMediaItem) -> Unit,
    onAddToPlaylist: (LocalMediaItem) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onOpenTagEditor: (LocalMediaItem) -> Unit,
    onToggleExclude: (String) -> Unit
) {
    val colors = AnMusicColors.current
    val currentPath = appState.webDavPathStack.lastOrNull() ?: activeSource.rootPath
    val decodedPath = remember(currentPath) { currentPath.split('/').joinToString("/") { Uri.decode(it) } }
    val effectiveRemoteFilter = if (allUnfilteredImagesCount == 0) RemoteContentFilter.ALL else remoteContentFilter
    val remotePartition = remember(webDavDirectories, webDavMedia, webDavImages, effectiveRemoteFilter) {
        filterRemoteDirectoryContent(webDavDirectories, webDavMedia, webDavImages, effectiveRemoteFilter)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            MinimalIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "返回上一级远程目录", onClick = onNavigateWebDavUp)
            Text(
                text = activeSource.name,
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (activeSource.isLanPc) {
                MinimalIconButton(
                    icon = Icons.Rounded.Key,
                    contentDescription = "更新访问密钥",
                    onClick = onUpdateKey
                )
            } else {
                MinimalIconButton(
                    icon = Icons.Rounded.Edit,
                    contentDescription = "编辑服务器",
                    onClick = onEditSource
                )
            }
            MinimalIconButton(Icons.Rounded.Refresh, "刷新当前远程目录", onClick = onRefreshWebDav)
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            appState.webDavPathStack.forEachIndexed { index, path ->
                val label = if (index == 0) "根目录" else Uri.decode(path.trimEnd('/').substringAfterLast('/'))
                MinimalTextControl(
                    label = label,
                    accessibilityLabel = "祖先目录：$label",
                    emphasized = index == appState.webDavPathStack.lastIndex,
                    onClick = { onNavigateWebDavAncestor(index) }
                )
            }
        }
        Text(
            text = decodedPath.ifEmpty { "/" },
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 68.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp)
        )
        HairlineDivider()

        if (!appState.isWebDavLoading && appState.webDavError == null && allUnfilteredImagesCount > 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.selectableGroup(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    MinimalActionChip(
                        label = RemoteContentFilter.ALL.label,
                        selected = effectiveRemoteFilter == RemoteContentFilter.ALL,
                        compact = true,
                        selectionRole = Role.RadioButton,
                        onClick = { onSelectRemoteFilter(RemoteContentFilter.ALL) }
                    )
                    MinimalActionChip(
                        label = "${RemoteContentFilter.MEDIA.label} (${webDavMedia.size})",
                        selected = effectiveRemoteFilter == RemoteContentFilter.MEDIA,
                        compact = true,
                        selectionRole = Role.RadioButton,
                        onClick = { onSelectRemoteFilter(RemoteContentFilter.MEDIA) }
                    )
                    MinimalActionChip(
                        label = "${RemoteContentFilter.IMAGES.label} (${webDavImages.size})",
                        selected = effectiveRemoteFilter == RemoteContentFilter.IMAGES,
                        compact = true,
                        selectionRole = Role.RadioButton,
                        onClick = { onSelectRemoteFilter(RemoteContentFilter.IMAGES) }
                    )
                }
                if (effectiveRemoteFilter != RemoteContentFilter.MEDIA && webDavImages.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 2.dp)
                            .width(1.dp)
                            .height(14.dp)
                            .background(colors.divider)
                    )
                    MinimalIconButton(
                        icon = if (remoteImageGridMode) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                        contentDescription = if (remoteImageGridMode) "切换图片为列表视图" else "切换图片为网格视图",
                        onClick = onToggleImageGridMode
                    )
                }
            }
            HairlineDivider()
        }

        when {
            appState.isWebDavLoading -> Text("正在读取目录…", modifier = Modifier.padding(16.dp))
            appState.webDavError != null -> {
                val errorText = appState.webDavError.orEmpty()
                val isRateLimitErr = isRateLimitErrorMessage(errorText)
                val isAuthErr = !isRateLimitErr && isAuthErrorMessage(errorText)
                val showCredentialAction = isRateLimitErr || isAuthErr
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = when {
                            isRateLimitErr -> "请求过于频繁，请稍候重试"
                            isAuthErr && activeSource.isLanPc -> "访问密钥无效或已变更"
                            isAuthErr -> "凭据校验失败"
                            else -> "无法读取远程目录"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = when {
                            isRateLimitErr && activeSource.isLanPc ->
                                "尝试次数过多，请等待约 30 秒后再点重试；若电脑端已更换密钥，也可直接更新密钥。"
                            isRateLimitErr ->
                                "尝试次数过多，请等待约 30 秒后再点重试；若密码已变更，也可直接更新密码。"
                            else -> errorText
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (showCredentialAction) {
                            MinimalActionChip(
                                label = if (activeSource.isLanPc) "更新密钥" else "更新密码",
                                selected = isAuthErr,
                                onClick = onUpdateKey
                            )
                        }
                        MinimalActionChip(
                            label = "重试",
                            selected = !isAuthErr,
                            onClick = onRefreshWebDav
                        )
                    }
                }
            }
            remotePartition.isEmpty -> MinimalEmptyState(
                title = when {
                    unfilteredRemoteCount == 0 && allUnfilteredImagesCount == 0 && webDavDirectories.isEmpty() -> "当前目录为空"
                    effectiveRemoteFilter != RemoteContentFilter.ALL -> "暂无匹配的${effectiveRemoteFilter.label}"
                    else -> "暂无匹配文件"
                },
                subtitle = "可调整搜索或筛选，或返回上一级目录。",
                actionLabel = if (effectiveRemoteFilter != RemoteContentFilter.ALL) "查看全部" else null,
                onAction = if (effectiveRemoteFilter != RemoteContentFilter.ALL) ({ onSelectRemoteFilter(RemoteContentFilter.ALL) }) else null
            )
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 20.dp, end = 8.dp, bottom = 16.dp)
            ) {
                items(remotePartition.directories, key = { "directory:${activeSource.id}:${it.path}" }) { entry ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { onOpenWebDavDirectory(entry.path) }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Folder, null, tint = colors.textSecondary, modifier = Modifier.size(24.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(entry.name, style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary, modifier = Modifier.weight(1f))
                    }
                    HairlineDivider()
                }
                items(remotePartition.media, key = { "media:${activeSource.id}:${it.uri}" }) { item ->
                    val id = appState.aliases[item.uri] ?: item.uri
                    MediaListRow(
                        item = item,
                        isPrimary = item.uri == primaryUri,
                        overlayCount = overlayCounts[item.uri] ?: 0,
                        isPlaying = item.uri in playback.playingUris,
                        selectionMode = selectionMode,
                        isSelected = item.uri in selectedUris,
                        stat = getStatFor(item.uri),
                        isFavorite = id in appState.favoriteUris,
                        isExcludedFromRecommend = id in appState.excludedRecommendUris,
                        tags = appState.tagsByUri[id].orEmpty(),
                        onClick = { onMediaClick(item) },
                        onLongClick = { onMediaLongClick(item) },
                        onPlayAsAudioPrimary = { onPlayAsAudioPrimary(item) },
                        onAddOverlay = { onAddOverlay(item) },
                        onAddToPlaylist = { onAddToPlaylist(item) },
                        onToggleFavorite = { onToggleFavorite(item.uri) },
                        onOpenTagEditor = { onOpenTagEditor(item) },
                        onToggleExclude = { onToggleExclude(item.uri) },
                        onHideMedia = null,
                        onRemoveFromPlaylist = null
                    )
                    HairlineDivider()
                }
                if (remotePartition.images.isNotEmpty()) {
                    if (effectiveRemoteFilter == RemoteContentFilter.ALL) {
                        item(key = "images_section_header:${activeSource.id}") {
                            Text(
                                text = "图片 (${remotePartition.images.size})",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.textSecondary,
                                modifier = Modifier
                                    .padding(top = 12.dp, bottom = 8.dp)
                                    .semantics { heading() }
                            )
                        }
                    } else {
                        item(key = "images_top_spacer:${activeSource.id}") {
                            Spacer(modifier = Modifier.height(8.dp))
                        }
                    }

                    if (remoteImageGridMode) {
                        val imageRows = remotePartition.images.chunked(3)
                        itemsIndexed(
                            items = imageRows,
                            key = { rowIdx, row ->
                                "img_grid_row:${activeSource.id}:$rowIdx:${row.firstOrNull()?.fullUrl.orEmpty()}"
                            }
                        ) { rowIndex, rowEntries ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(end = 12.dp, bottom = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                for (colIndex in 0 until 3) {
                                    if (colIndex < rowEntries.size) {
                                        val entry = rowEntries[colIndex]
                                        val flatIndex = rowIndex * 3 + colIndex
                                        val tileShape = RoundedCornerShape(8.dp)
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .aspectRatio(1f)
                                                .clip(tileShape)
                                                .border(BorderStroke(1.dp, colors.divider), tileShape)
                                                .clickable(
                                                    role = Role.Button,
                                                    onClickLabel = "查看图片 ${entry.name}"
                                                ) {
                                                    onSetViewingImageIndex(flatIndex)
                                                }
                                        ) {
                                            RemoteImageThumbnail(
                                                sourceId = activeSource.id,
                                                entry = entry,
                                                loadImage = onLoadRemoteImage,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                        }
                                    } else {
                                        Spacer(modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    } else {
                        itemsIndexed(
                            items = remotePartition.images,
                            key = { _, entry -> "img_list:${activeSource.id}:${entry.fullUrl}" }
                        ) { idx, entry ->
                            val thumbShape = RoundedCornerShape(8.dp)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .sizeIn(minHeight = 60.dp)
                                    .clickable(
                                        role = Role.Button,
                                        onClickLabel = "查看图片 ${entry.name}"
                                    ) {
                                        onSetViewingImageIndex(idx)
                                    }
                                    .padding(top = 8.dp, bottom = 8.dp, end = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RemoteImageThumbnail(
                                    sourceId = activeSource.id,
                                    entry = entry,
                                    loadImage = onLoadRemoteImage,
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(thumbShape)
                                        .border(BorderStroke(1.dp, colors.divider), thumbShape)
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val sizeLabel = formatFileSizeBytes(entry.sizeBytes)
                                    Text(
                                        text = if (sizeLabel.isNotEmpty()) "图片 · $sizeLabel" else "图片",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            HairlineDivider(modifier = Modifier.padding(end = 12.dp))
                        }
                    }
                }
            }
        }
    }

    if (viewingImageIndex != null && webDavImages.isNotEmpty()) {
        RemoteImageViewer(
            sourceId = activeSource.id,
            images = webDavImages,
            initialIndex = viewingImageIndex.coerceIn(0, webDavImages.lastIndex),
            loadImage = onLoadRemoteImage,
            sourceErrorHint = remoteImageErrorHint,
            onDismiss = { onSetViewingImageIndex(null) }
        )
    }
}

@Composable
private fun LanEndpointChangeDialog(
    change: LanEndpointChange,
    onMigrate: suspend (WebDavSource, LanDiscoveredPeer) -> String?,
    onDismiss: () -> Unit
) {
    val (source, peer) = change
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("确认更新电脑地址") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("发现已保存电脑「${source.name}」的新局域网地址：\n原地址：${source.baseUrl}\n新地址：${peer.baseUrl}\n\n确认更新地址并沿用已保存密钥连接？")
                if (busy) Text("正在验证连接…")
                error?.let { Text(it, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = {
                busy = true
                error = null
                scope.launch {
                    try {
                        error = onMigrate(source, peer)
                        if (error == null) onDismiss()
                    } finally { busy = false }
                }
            }) { Text("确认更新并连接") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun SavedLanPcRow(
    source: WebDavSource,
    isOnline: Boolean,
    addressChanged: Boolean,
    endpointConflict: Boolean,
    onOpen: () -> Unit,
    onUpdateKey: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = AnMusicColors.current
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .sizeIn(minHeight = 56.dp)
            .clickable(role = Role.Button, onClickLabel = if (addressChanged) "确认更新电脑地址" else "打开局域网电脑 ${source.name}", onClick = onOpen)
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
                imageVector = Icons.Rounded.Computer,
                contentDescription = null,
                tint = if (isOnline) colors.accent else colors.textSecondary,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = source.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isOnline) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(colors.accent)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (addressChanged) "地址已变更 · 点此更新" else "在线",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textPrimary,
                        maxLines = 1
                    )
                }
            }
            if (endpointConflict) {
                Text(
                    text = "旧地址已被其他设备占用 · 请扫描更新地址",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary
                )
            }
            Text(
                text = source.baseUrl,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box {
            MinimalIconButton(
                icon = Icons.Rounded.MoreVert,
                contentDescription = "更多操作：${source.name}",
                onClick = { menuExpanded = true }
            )
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                containerColor = colors.background
            ) {
                DropdownMenuItem(
                    text = { Text("更新密钥", color = colors.textPrimary) },
                    onClick = { menuExpanded = false; onUpdateKey() }
                )
                DropdownMenuItem(
                    text = { Text("编辑", color = colors.textPrimary) },
                    onClick = { menuExpanded = false; onEdit() }
                )
                DropdownMenuItem(
                    text = { Text("删除", color = colors.boostWarning) },
                    onClick = { menuExpanded = false; onDelete() }
                )
            }
        }
    }
}

@Composable
private fun CloudWebDavRow(
    source: WebDavSource,
    compactMenu: Boolean,
    onOpen: () -> Unit,
    onUpdatePassword: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val colors = AnMusicColors.current
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .sizeIn(minHeight = 56.dp)
            .clickable(role = Role.Button, onClickLabel = "打开 WebDAV 服务器 ${source.name}", onClick = onOpen)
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
            Icon(Icons.Rounded.Cloud, null, tint = colors.textSecondary, modifier = Modifier.size(20.dp))
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = source.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${source.baseUrl} · ${source.rootPath}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (compactMenu) {
            Box {
                MinimalIconButton(
                    icon = Icons.Rounded.MoreVert,
                    contentDescription = "更多操作：${source.name}",
                    onClick = { menuExpanded = true }
                )
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = colors.background
                ) {
                    DropdownMenuItem(
                        text = { Text("更新密码", color = colors.textPrimary) },
                        onClick = { menuExpanded = false; onUpdatePassword() }
                    )
                    DropdownMenuItem(
                        text = { Text("编辑", color = colors.textPrimary) },
                        onClick = { menuExpanded = false; onEdit() }
                    )
                    DropdownMenuItem(
                        text = { Text("删除", color = colors.boostWarning) },
                        onClick = { menuExpanded = false; onDelete() }
                    )
                }
            }
        } else {
            MinimalIconButton(Icons.Rounded.Edit, "编辑 ${source.name}", onClick = onEdit)
            MinimalIconButton(Icons.Rounded.DeleteOutline, "删除 ${source.name}", onClick = onDelete)
        }
    }
}

@Composable
private fun AccessKeyField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    enabled: Boolean = true,
    placeholder: String? = null
) {
    val colors = AnMusicColors.current
    var visible by remember { mutableStateOf(false) }

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = placeholder?.let { hint -> { Text(hint) } },
        singleLine = true,
        enabled = enabled,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Done
        ),
        trailingIcon = {
            MinimalIconButton(
                icon = if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                contentDescription = if (visible) "隐藏密钥" else "显示密钥",
                tint = colors.textSecondary,
                enabled = enabled,
                onClick = { visible = !visible }
            )
        },
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun LanKeyConnectDialog(
    peerName: String,
    baseUrl: String,
    rootPath: String,
    existingSourceId: String?,
    deviceId: String?,
    onConnect: suspend (String, String, String, String, String?, String?) -> String?,
    onDismiss: () -> Unit
) {
    val colors = AnMusicColors.current
    val scope = rememberCoroutineScope()
    var accessKey by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        modifier = Modifier.imePadding(),
        onDismissRequest = { if (!busy) { accessKey = ""; onDismiss() } },
        containerColor = colors.background,
        title = { Text("连接局域网电脑", color = colors.textPrimary) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = peerName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = baseUrl,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                AccessKeyField(
                    value = accessKey,
                    onValueChange = { accessKey = it; error = null },
                    label = "访问密钥",
                    placeholder = "输入电脑终端显示的访问密钥",
                    enabled = !busy
                )
                if (busy) {
                    Text("正在验证密钥并连接…", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                }
                error?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && accessKey.isNotBlank(),
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            val err = onConnect(peerName, baseUrl, accessKey, rootPath, existingSourceId, deviceId)
                            if (err == null) {
                                accessKey = ""
                                onDismiss()
                            } else {
                                error = err
                            }
                        } finally {
                            busy = false
                        }
                    }
                }
            ) {
                Text("连接", color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = { accessKey = ""; onDismiss() }) {
                Text("取消", color = colors.textSecondary)
            }
        }
    )
}

@Composable
private fun LanPairDialog(
    onConnect: suspend (String, String, String, String, String?, String?) -> String?,
    onDismiss: () -> Unit
) {
    val colors = AnMusicColors.current
    val scope = rememberCoroutineScope()
    var form by remember { mutableStateOf(LanPairFormState()) }
    var busy by remember { mutableStateOf(false) }

    fun submit() {
        val resolved = resolveLanPairSubmission(form).getOrElse { ex ->
            form = form.copy(submitError = ex.message ?: "输入无效，请检查后重试")
            return
        }
        busy = true
        form = form.copy(submitError = null)
        scope.launch {
            try {
                val err = onConnect(
                    resolved.name,
                    resolved.baseUrl,
                    resolved.accessKey,
                    resolved.rootPath,
                    null,
                    resolved.deviceId
                )
                if (err == null) {
                    form = LanPairFormState()
                    onDismiss()
                } else {
                    form = form.copy(submitError = err)
                }
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        modifier = Modifier.imePadding(),
        onDismissRequest = { if (!busy) { form = LanPairFormState(); onDismiss() } },
        containerColor = colors.background,
        title = { Text("配对连接局域网电脑", color = colors.textPrimary) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = form.pairingCode,
                    onValueChange = { form = onLanPairingCodeChanged(form, it) },
                    label = { Text("配对码（粘贴自动填充）") },
                    placeholder = { Text("anmusic-lan://192.168.1.10:9836?...") },
                    isError = form.parseError != null,
                    supportingText = when {
                        form.parseError != null -> ({ Text(form.parseError!!) })
                        form.derivedFromCode && form.pairingCode.isEmpty() -> ({ Text("已自动填充，配对码原文已清除以防密钥泄露") })
                        else -> null
                    },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = form.address,
                    onValueChange = { form = onLanManualAddressChanged(form, it) },
                    label = { Text("电脑地址（IP:端口）") },
                    placeholder = { Text("192.168.1.10:9836") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = form.pcName,
                    onValueChange = { form = form.copy(pcName = it, submitError = null) },
                    label = { Text("电脑名称（可选）") },
                    placeholder = { Text("如：书房电脑") },
                    singleLine = true,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                )
                AccessKeyField(
                    value = form.accessKey,
                    onValueChange = { form = form.copy(accessKey = it, submitError = null) },
                    label = "访问密钥",
                    placeholder = "输入或由配对码自动填入",
                    enabled = !busy
                )
                if (busy) {
                    Text("正在连接…", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                }
                form.submitError?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && form.canSubmit, onClick = ::submit) {
                Text("连接", color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = { form = LanPairFormState(); onDismiss() }) {
                Text("取消", color = colors.textSecondary)
            }
        }
    )
}

@Composable
private fun UpdateKeyDialog(
    source: WebDavSource,
    onUpdatePassword: suspend (String, String) -> String?,
    onDismiss: () -> Unit
) {
    val colors = AnMusicColors.current
    val scope = rememberCoroutineScope()
    var newKey by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        modifier = Modifier.imePadding(),
        onDismissRequest = { if (!busy) { newKey = ""; onDismiss() } },
        containerColor = colors.background,
        title = { Text(if (source.isLanPc) "更新访问密钥" else "更新服务器密码", color = colors.textPrimary) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = source.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = source.baseUrl,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                AccessKeyField(
                    value = newKey,
                    onValueChange = { newKey = it; error = null },
                    label = if (source.isLanPc) "新访问密钥" else "新密码",
                    enabled = !busy
                )
                if (busy) {
                    Text("正在校验并保存…", style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
                }
                error?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && newKey.isNotBlank(),
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            val err = onUpdatePassword(source.id, newKey)
                            if (err == null) {
                                newKey = ""
                                onDismiss()
                            } else {
                                error = err
                            }
                        } finally {
                            busy = false
                        }
                    }
                }
            ) {
                Text("保存并重连", color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = { newKey = ""; onDismiss() }) {
                Text("取消", color = colors.textSecondary)
            }
        }
    )
}

@Composable
private fun PlaylistNameDialog(
    originalName: String? = null,
    onDismiss: () -> Unit,
    onSave: suspend (String) -> String?
) {
    val scope = rememberCoroutineScope()
    var name by remember(originalName) { mutableStateOf(originalName.orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        modifier = Modifier.imePadding(),
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(if (originalName == null) "新建歌单" else "重命名歌单") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, { name = it; error = null },
                    label = { Text("歌单名称") }, singleLine = true, enabled = !saving, modifier = Modifier.fillMaxWidth())
                (if (saving) "正在保存…" else error)?.let {
                    Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving && name.isNotBlank(), onClick = {
                saving = true
                scope.launch {
                    try {
                        error = onSave(name)
                        if (error == null) onDismiss()
                    } finally { saving = false }
                }
            }) { Text("保存") }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun BatchBarAction(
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
private fun MediaListContent(
    items: List<LocalMediaItem>,
    primaryUri: String?,
    overlayCounts: Map<String, Int>,
    playingUris: Set<String>,
    selectionMode: Boolean,
    selectedUris: Set<String>,
    appState: AppUiState,
    getStatFor: (String) -> MediaStat?,
    emptyTitle: String,
    emptySubtitle: String,
    emptyAction: String? = null,
    onEmptyAction: (() -> Unit)? = null,
    onMediaClick: (LocalMediaItem) -> Unit,
    onMediaLongClick: (LocalMediaItem) -> Unit,
    onPlayAsAudioPrimary: (LocalMediaItem) -> Unit,
    onAddOverlay: (LocalMediaItem) -> Unit,
    onAddToPlaylistRequest: (LocalMediaItem) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onOpenTagEditor: (LocalMediaItem) -> Unit,
    onToggleExcludeMedia: (String) -> Unit,
    onHideMedia: ((LocalMediaItem) -> Unit)? = null,
    onRemoveFromCurrentPlaylist: ((LocalMediaItem) -> Unit)? = null
) {
    if (items.isEmpty()) {
        MinimalEmptyState(
            title = emptyTitle,
            subtitle = emptySubtitle,
            actionLabel = emptyAction,
            onAction = onEmptyAction
        )
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 16.dp)
    ) {
        items(items, key = { it.id + "_" + it.uri }) { item ->
            val canonical = appState.aliases[item.uri] ?: item.uri
            MediaListRow(
                item = item,
                isPrimary = item.uri == primaryUri,
                overlayCount = overlayCounts[item.uri] ?: 0,
                isPlaying = item.uri in playingUris,
                selectionMode = selectionMode,
                isSelected = item.uri in selectedUris,
                stat = getStatFor(item.uri),
                isFavorite = canonical in appState.favoriteUris,
                isExcludedFromRecommend = canonical in appState.excludedRecommendUris,
                tags = appState.tagsByUri[canonical].orEmpty(),
                onClick = { onMediaClick(item) },
                onLongClick = { onMediaLongClick(item) },
                onPlayAsAudioPrimary = { onPlayAsAudioPrimary(item) },
                onAddOverlay = { onAddOverlay(item) },
                onAddToPlaylist = { onAddToPlaylistRequest(item) },
                onToggleFavorite = { onToggleFavorite(item.uri) },
                onOpenTagEditor = { onOpenTagEditor(item) },
                onToggleExclude = { onToggleExcludeMedia(item.uri) },
                onHideMedia = if (onHideMedia != null && !item.isWebDav) ({ onHideMedia(item) }) else null,
                onRemoveFromPlaylist = onRemoveFromCurrentPlaylist?.let { cb -> { cb(item) } }
            )
            HairlineDivider(modifier = Modifier.padding(end = 12.dp))
        }
    }
}

@Composable
private fun AutoCategoryCard(
    group: AutoCategoryGroup,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = AnMusicColors.current
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier = modifier
            .sizeIn(minHeight = 76.dp)
            .clip(shape)
            .background(colors.surface)
            .border(BorderStroke(1.dp, colors.divider), shape)
            .clickable(role = Role.Button, onClickLabel = "打开分类 ${group.title}", onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = group.title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(6.dp))
        val sub = buildString {
            append("${group.mediaUris.size} 个文件")
            if (group.subtitle.isNotBlank()) {
                append(" · ")
                append(group.subtitle)
            }
        }
        Text(
            text = sub,
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaListRow(
    item: LocalMediaItem,
    isPrimary: Boolean,
    overlayCount: Int,
    isPlaying: Boolean,
    selectionMode: Boolean,
    isSelected: Boolean,
    stat: MediaStat?,
    isFavorite: Boolean,
    isExcludedFromRecommend: Boolean,
    tags: List<String>,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onPlayAsAudioPrimary: () -> Unit,
    onAddOverlay: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenTagEditor: () -> Unit,
    onToggleExclude: () -> Unit,
    onHideMedia: (() -> Unit)?,
    onRemoveFromPlaylist: (() -> Unit)?
) {
    val colors = AnMusicColors.current
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selectionMode && isSelected) colors.surface else colors.background)
            .semantics {
                if (selectionMode) {
                    stateDescription = if (isSelected) "已选中" else "未选中"
                } else if (isPlaying) {
                    stateDescription = "播放中"
                }
            }
            .combinedClickable(
                role = if (selectionMode) Role.Checkbox else Role.Button,
                onClickLabel = when {
                    selectionMode -> if (isSelected) "取消选中 ${item.title}" else "选中 ${item.title}"
                    item.kind == MediaKind.VIDEO -> "播放视频 ${item.title}"
                    else -> "在主播放器播放 ${item.title}"
                },
                onLongClickLabel = "多选 ${item.title}",
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(vertical = 8.dp, horizontal = if (selectionMode) 4.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selectionMode) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isSelected) colors.accent else colors.background)
                    .then(
                        if (!isSelected) Modifier.border(BorderStroke(1.5.dp, colors.divider), RoundedCornerShape(10.dp))
                        else Modifier
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = colors.onAccent,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isPrimary) colors.accent else colors.surface),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (item.kind == MediaKind.VIDEO) Icons.Rounded.PlayArrow else Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = if (isPrimary) colors.onAccent else colors.textSecondary,
                    modifier = Modifier.size(19.dp)
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .semantics(mergeDescendants = true) {}
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (isFavorite) {
                    Icon(
                        imageVector = Icons.Rounded.Star,
                        contentDescription = "已收藏",
                        tint = colors.accent,
                        modifier = Modifier.size(13.dp).padding(end = 3.dp)
                    )
                }
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isPrimary) FontWeight.SemiBold else FontWeight.Medium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            val playBadge = when (val c = stat?.playCount ?: 0) {
                0 -> "未听"
                else -> "${c}次"
            }
            val parts = buildList {
                if (item.formatLabel.isNotBlank()) add(item.formatLabel)
                if (item.durationMs > 0L) add(formatDurationMs(item.durationMs))
                add(playBadge)
                if (tags.isNotEmpty()) add("#${tags.first()}")
            }
            Text(
                text = parts.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (!selectionMode) {
            val addOverlayDescription = if (item.kind == MediaKind.VIDEO) {
                "仅提取声音加入混音台同步播放：${item.title}"
            } else {
                "加入混音台同步播放：${item.title}"
            }
            if (overlayCount > 0) {
                Box(
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clickable(role = Role.Button, onClick = onAddOverlay)
                        .semantics {
                            contentDescription = addOverlayDescription
                            stateDescription = "已在混音台 $overlayCount 轨"
                        }
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(colors.accent)
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = colors.onAccent,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = "×$overlayCount",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = colors.onAccent,
                            maxLines = 1,
                            modifier = Modifier.clearAndSetSemantics {}
                        )
                    }
                }
            } else {
                MinimalIconButton(
                    icon = Icons.Rounded.Add,
                    contentDescription = addOverlayDescription,
                    tint = colors.textSecondary,
                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    onClick = onAddOverlay
                )
            }

            Box {
                MinimalIconButton(
                    icon = Icons.Rounded.MoreVert,
                    contentDescription = "更多操作：${item.title}",
                    onClick = { menuExpanded = true }
                )
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = colors.background
                ) {
                    if (item.kind == MediaKind.VIDEO) {
                        DropdownMenuItem(
                            text = { Text("播放视频（后台音频不停）", color = colors.textPrimary) },
                            onClick = { menuExpanded = false; onClick() }
                        )
                        DropdownMenuItem(
                            text = { Text("以纯音频加入主播放器", color = colors.textPrimary) },
                            onClick = { menuExpanded = false; onPlayAsAudioPrimary() }
                        )
                    } else {
                        DropdownMenuItem(
                            text = { Text("在主播放器播放", color = colors.textPrimary) },
                            onClick = { menuExpanded = false; onPlayAsAudioPrimary() }
                        )
                    }
                    DropdownMenuItem(
                        text = {
                            Text(
                                if (item.kind == MediaKind.VIDEO) "仅取声音加入混音台同步播放" else "加入混音台同步播放",
                                color = colors.textPrimary
                            )
                        },
                        onClick = { menuExpanded = false; onAddOverlay() }
                    )
                    DropdownMenuItem(
                        text = { Text(if (isFavorite) "取消收藏" else "加入收藏", color = colors.textPrimary) },
                        onClick = { menuExpanded = false; onToggleFavorite() }
                    )
                    DropdownMenuItem(
                        text = { Text("管理标签", color = colors.textPrimary) },
                        onClick = { menuExpanded = false; onOpenTagEditor() }
                    )
                    DropdownMenuItem(
                        text = { Text("添加到歌单", color = colors.textPrimary) },
                        onClick = { menuExpanded = false; onAddToPlaylist() }
                    )
                    DropdownMenuItem(
                        text = { Text(if (isExcludedFromRecommend) "恢复参与少听推荐" else "不参与少听推荐", color = colors.textPrimary) },
                        onClick = { menuExpanded = false; onToggleExclude() }
                    )
                    if (onHideMedia != null) {
                        DropdownMenuItem(
                            text = { Text("从列表隐藏（不删文件）", color = colors.textPrimary) },
                            onClick = { menuExpanded = false; onHideMedia() }
                        )
                    }
                    if (onRemoveFromPlaylist != null) {
                        DropdownMenuItem(
                            text = { Text("从当前歌单移除", color = colors.boostWarning) },
                            onClick = { menuExpanded = false; onRemoveFromPlaylist() }
                        )
                    }
                }
            }
        }
    }
}
