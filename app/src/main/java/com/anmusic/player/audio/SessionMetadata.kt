package com.anmusic.player.audio

import com.anmusic.player.model.MixerUiState
import com.anmusic.player.model.TrackState

internal fun representativeTitle(ui: MixerUiState, audio: List<TrackState> = ui.allAudioTracks): String {
    return audio.firstOrNull { it.isAudible }?.media?.title
        ?: ui.videoTrack.takeIf { it.isAudible }?.media?.title
        ?: audio.firstOrNull { it.isPlaying }?.media?.title
        ?: ui.videoTrack.takeIf { it.isPlaying }?.media?.title
        ?: ui.primaryTrack?.media?.title ?: ui.videoTrack.media?.title ?: audio.firstOrNull()?.media?.title ?: "AnMusic"
}

internal data class SessionSnapshot(
    val activeTrackCount: Int,
    val audibleAudioCount: Int,
    val anyMediaPlaying: Boolean,
    val hasPlayIntent: Boolean,
    val representativeTitle: String,
    val videoAudible: Boolean,
    val videoBuffering: Boolean,
    val hasHealthyVideo: Boolean,
    val audioBuffering: Boolean,
    val hasHealthyAudio: Boolean,
    val canSkipPrimary: Boolean = false
)

internal fun MixerUiState.sessionSnapshot(): SessionSnapshot {
    val audio = allAudioTracks
    return SessionSnapshot(
        activeTrackCount, audibleAudioCount, anyMediaPlaying, hasPlayIntent, representativeTitle(this, audio),
        videoTrack.isAudible, videoTrack.isBuffering, videoTrack.media != null && videoTrack.errorMessage == null,
        audio.any { it.isBuffering }, audio.any { it.errorMessage == null },
        canSkipPrimary = (primaryTrack?.queue?.size ?: 0) > 1
    )
}
