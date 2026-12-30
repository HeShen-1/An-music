package com.anmusic.player.model

import java.util.UUID

enum class MediaKind {
    AUDIO,
    VIDEO
}

enum class LoopMode {
    NONE,
    ONE,
    LIST;

    fun next(): LoopMode = when (this) {
        NONE -> ONE
        ONE -> LIST
        LIST -> NONE
    }

    fun labelZh(): String = when (this) {
        NONE -> "播完停止"
        ONE -> "单曲循环"
        LIST -> "列表循环"
    }
}

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK;

    fun labelZh(): String = when (this) {
        SYSTEM -> "跟随系统"
        LIGHT -> "纯净素白"
        DARK -> "静谧纯黑"
    }
}

enum class ExternalAudioFocusPolicy {
    AUTO_PAUSE,
    DUCK,
    IGNORE;

    fun labelZh(): String = when (this) {
        AUTO_PAUSE -> "自动暂停"
        DUCK -> "降低音量避让"
        IGNORE -> "忽略焦点（允许与外部 App 混播）"
    }
}

enum class SpeakerGuardMode {
    AUTO_MUTE,
    HEADPHONES_ONLY,
    OFF;

    fun labelZh(): String = when (this) {
        AUTO_MUTE -> "未连耳机自动静音"
        HEADPHONES_ONLY -> "仅耳机模式（禁止外放）"
        OFF -> "关闭"
    }
}

enum class VideoResizeMode {
    FIT,
    ZOOM,
    FILL;

    fun next(): VideoResizeMode = when (this) {
        FIT -> ZOOM
        ZOOM -> FILL
        FILL -> FIT
    }

    fun labelZh(): String = when (this) {
        FIT -> "适应"
        ZOOM -> "铺满"
        FILL -> "拉伸"
    }
}

enum class VideoSortMode(val label: String) {
    RECENT_MODIFIED("最新修改"),
    LONGEST_DURATION("时长最长"),
    LARGEST_SIZE("文件最大"),
    LEAST_PLAYED("最少看")
}

enum class AutoCategoryKind(val label: String) {
    DURATION("按时长"),
    SPEC("规格与来源"),
    AUTHOR_SERIES("作者与系列")
}

data class AutoCategoryGroup(
    val id: String,
    val kind: AutoCategoryKind,
    val title: String,
    val subtitle: String = "",
    val mediaUris: List<String> = emptyList()
)

data class HiddenItemEntry(
    val id: String,
    val displayName: String,
    val isFolder: Boolean
)

enum class LibrarySortMode(val label: String) {
    RECENT_ADDED("默认"),
    LEAST_PLAYED("最少听"),
    MOST_PLAYED("最常听"),
    RECENT_PLAYED("最近听")
}

data class LocalMediaItem(
    val id: String,
    val uri: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val genre: String = "",
    val folderName: String = "",
    val folderPath: String = "",
    val mimeType: String = "",
    val formatLabel: String = "",
    val durationMs: Long = 0L,
    val sizeBytes: Long = 0L,
    val dateModifiedSec: Long = 0L,
    val kind: MediaKind = MediaKind.AUDIO,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val videoRotation: Int = 0,
    val isFromSaf: Boolean = false,
    val isWebDav: Boolean = false,
    val webDavSourceId: String? = null,
    val webDavRemotePath: String? = null
) {
    val effectiveVideoWidth: Int
        get() = if (videoRotation % 180 != 0) videoHeight else videoWidth

    val effectiveVideoHeight: Int
        get() = if (videoRotation % 180 != 0) videoWidth else videoHeight

    val isPortraitVideo: Boolean
        get() = effectiveVideoWidth > 0 && effectiveVideoHeight > effectiveVideoWidth

    val isLandscapeVideo: Boolean
        get() = effectiveVideoWidth > 0 && effectiveVideoHeight > 0 && effectiveVideoWidth >= effectiveVideoHeight

    val resolutionLabel: String
        get() {
            val w = effectiveVideoWidth
            val h = effectiveVideoHeight
            if (w <= 0 || h <= 0) return ""
            val shortEdge = minOf(w, h)
            val longEdge = maxOf(w, h)
            return when {
                shortEdge >= 2160 || longEdge >= 3840 -> "4K"
                shortEdge >= 1440 -> "2K"
                shortEdge >= 1000 -> "1080P"
                shortEdge >= 700 -> "720P"
                shortEdge >= 440 -> "480P"
                else -> "${shortEdge}P"
            }
        }

    val isLosslessAudio: Boolean
        get() = kind == MediaKind.AUDIO && formatLabel.uppercase() in setOf("FLAC", "WAV", "ALAC", "APE", "DSD")
}

data class MediaFolder(
    val path: String,
    val name: String,
    val itemCount: Int,
    val isSaf: Boolean = false
)

data class Playlist(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val mediaUris: List<String> = emptyList(),
    val createdAtMs: Long = System.currentTimeMillis()
)

data class MixTrackSnapshot(
    val mediaUri: String,
    val fallbackTitle: String,
    val isPrimary: Boolean,
    val volumePercent: Int,
    val speed: Float,
    val loopMode: LoopMode,
    val muted: Boolean,
    val solo: Boolean,
    val positionMs: Long = 0L,
    val queueUris: List<String> = listOf(mediaUri),
    val queueIndex: Int = 0,
    val wasPlaying: Boolean = true,
    val abLoop: AbLoopRange? = null,
    val inPauseSnapshot: Boolean = false,
    val pausedBySolo: Boolean = false
)

data class MixPreset(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val tracks: List<MixTrackSnapshot>,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class ImportedFolder(
    val treeUri: String,
    val displayName: String
)

data class MediaStat(
    val mediaUri: String,
    val playCount: Int = 0,
    val totalListenMs: Long = 0L,
    val lastPlayedAtMs: Long = 0L,
    val openCount: Int = 0
) {
    val totalPlayCount: Int
        get() = maxOf(playCount, openCount)
}

data class FolderStatSummary(
    val folderPath: String,
    val folderName: String,
    val totalFiles: Int,
    val listenedFiles: Int,
    val totalPlays: Int,
    val totalListenMs: Long
)

data class TimestampBookmark(
    val id: String = UUID.randomUUID().toString(),
    val positionMs: Long,
    val label: String,
    val createdAtMs: Long = System.currentTimeMillis()
)

data class AbLoopRange(
    val startMs: Long,
    val endMs: Long? = null
) {
    val isActive: Boolean
        get() = endMs != null && startMs >= 0 && endMs - startMs >= 300L
}

data class WebDavSource(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val baseUrl: String,
    val username: String = "",
    val password: String = "",
    val rootPath: String = "/",
    val allowInsecureHttp: Boolean = false,
    val credentialRef: String? = null,
    val isLanPc: Boolean = false,
    val deviceId: String? = null,
    val endpointSuperseded: Boolean = false
) {
    override fun toString() = "WebDavSource(id=$id, name=$name)"
}

typealias WebDavSourceConfig = WebDavSource

data class WebDavEntry(
    val name: String,
    val path: String,
    val fullUrl: String,
    val isDirectory: Boolean,
    val sizeBytes: Long = 0L,
    val mimeType: String = "",
    val mediaItem: LocalMediaItem? = null,
    val isImage: Boolean = false
)

data class LanDiscoveredPeer(
    val name: String,
    val host: String,
    val port: Int,
    val rootPath: String = "/",
    val version: Int = 1,
    val keyRequired: Boolean = true,
    val deviceId: String? = null
) {
    val addressKey: String get() = "$host:$port"
    val baseUrl: String get() = "http://$host:$port"
}

data class LanPairingInput(
    val name: String,
    val baseUrl: String,
    val rootPath: String = "/",
    val key: String = "",
    val host: String = "",
    val port: Int = 9836,
    val deviceId: String? = null
)

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val audioFocusPolicy: ExternalAudioFocusPolicy = ExternalAudioFocusPolicy.AUTO_PAUSE,
    val keepVideoAudioInBackground: Boolean = true,
    val minAudioDurationSec: Int = 10,
    // Privacy & App Lock (4-digit PIN)
    val pinConfigured: Boolean = false,
    val pinHash: String = "",
    val pinSalt: String = "",
    val securityQuestion: String = "",
    val securityAnswerHash: String = "",
    val securityAnswerSalt: String = "",
    val relockTimeoutSec: Int = 0, // 0 = immediate, 60 = 1 min, 300 = 5 min
    val speakerGuardMode: SpeakerGuardMode = SpeakerGuardMode.AUTO_MUTE,
    val privacyMaskNotification: Boolean = true,
    val privacyMaskTitle: String = "专注白噪音",
    val flagSecureEnabled: Boolean = false,
    val recommendDirectPlay: Boolean = false
)

/**
 * Immutable UI snapshot of one active audio track (Primary or Overlay).
 */
data class TrackState(
    val trackId: String,
    val isPrimary: Boolean,
    val label: String,
    val media: LocalMediaItem,
    val queue: List<LocalMediaItem> = listOf(media),
    val queueIndex: Int = 0,
    val isPlaying: Boolean = false,
    val playWhenReady: Boolean = false,
    val isAudible: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = media.durationMs,
    val volumePercent: Int = 100, // 0..200
    val speed: Float = 1.0f,      // 0.25..3.0
    val loopMode: LoopMode = if (isPrimary) LoopMode.LIST else LoopMode.ONE,
    val isMuted: Boolean = false,
    val isAutoMutedByGuard: Boolean = false,
    val isSolo: Boolean = false,
    val isBuffering: Boolean = false,
    val errorMessage: String? = null,
    val abLoop: AbLoopRange? = null
)

/**
 * Immutable UI snapshot of the dedicated Video Player track.
 */
data class VideoTrackState(
    val isBuffering: Boolean = false,
    val media: LocalMediaItem? = null,
    val queue: List<LocalMediaItem> = media?.let(::listOf) ?: emptyList(),
    val queueIndex: Int = 0,
    val loopMode: LoopMode = LoopMode.NONE,
    val isPlaying: Boolean = false,
    val playWhenReady: Boolean = false,
    val isAudible: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volumePercent: Int = 100, // 0..200 independent from audio tracks
    val speed: Float = 1.0f,
    val isMuted: Boolean = false,
    val isAutoMutedByGuard: Boolean = false,
    val isBackgroundAudioEnabled: Boolean = true,
    val videoWidth: Int = media?.effectiveVideoWidth ?: 0,
    val videoHeight: Int = media?.effectiveVideoHeight ?: 0,
    val errorMessage: String? = null
)

data class MixerUiState(
    val primaryTrack: TrackState? = null,
    val overlayTracks: List<TrackState> = emptyList(),
    val videoTrack: VideoTrackState = VideoTrackState(),
    val anyAudioPlaying: Boolean = false,
    val anyMediaPlaying: Boolean = false,
    val audibleAudioCount: Int = 0,
    val activeTrackCount: Int = 0,
    val hasGlobalPauseSnapshot: Boolean = false,
    val showHighTrackCountWarning: Boolean = false,
    val monoDownmix: Boolean = false,
    val stereoBalance: Float = 0.0f, // -1.0 (left) .. 0.0 (center) .. +1.0 (right)
    val sleepTimerRemainingMs: Long? = null
) {
    val hasPlayIntent: Boolean
        get() = primaryTrack?.playWhenReady == true || overlayTracks.any { it.playWhenReady } || videoTrack.playWhenReady

    val allAudioTracks: List<TrackState>
        get() = listOfNotNull(primaryTrack) + overlayTracks

    val audioTrackCount: Int
        get() = allAudioTracks.size
}
